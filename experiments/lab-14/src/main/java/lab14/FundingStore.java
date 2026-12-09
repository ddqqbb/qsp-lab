package lab14;

import java.math.BigDecimal;
import java.sql.*;
import java.time.Clock;
import java.util.*;
import java.util.function.Consumer;

/** A bounded synthetic slice of existing P records. Caller owns the outer transaction.
 * Evidence columns stand in for trusted owner projections, never client-supplied permission.
 * All competing fixture writers use the same early scope/account locks. Production Account,
 * REAL_WRITE_INTERLOCK, lifecycle orchestration and unknown-result recovery are not implemented.
 */
public final class FundingStore {
    public enum Purpose { REAL, SHADOW, BACKTEST }
    public enum Action { INITIALIZE, ADD_PRINCIPAL, REDUCE_PRINCIPAL, REDUCE_RETAINED_PROFIT }
    public enum Stage { AFTER_SOURCES, AFTER_CAPITAL, AFTER_FLOW }
    public record Request(Purpose purpose, String scope, String account, String symbol,
                          Action action, BigDecimal amount) {
        public Request {
            Objects.requireNonNull(purpose); Objects.requireNonNull(action);
            id(scope); id(symbol); if (account != null) id(account);
            require((purpose == Purpose.REAL) == (account != null), "ACCOUNT_PURPOSE_MISMATCH");
            amount = Funding.decimal(amount);
            require(amount.signum() > 0, "AMOUNT_MUST_BE_POSITIVE");
        }
    }
    public record Account(String id, BigDecimal unallocated, BigDecimal actual,
                          BigDecimal occupied, boolean complete, long revision, String evidence) {
        BigDecimal available() { return actual.subtract(occupied); }
    }
    public record Run(String scope, Purpose purpose, String account, String symbol, String lifecycle,
                      BigDecimal principal, BigDecimal profit, BigDecimal pending,
                      BigDecimal principalOccupied, BigDecimal profitOccupied,
                      BigDecimal baseValue, BigDecimal liability, boolean noOtherResponsibility,
                      boolean complete, boolean navEvidence, long priceValidUntil,
                      Nav.State nav, Ratio limit, long revision, String evidence) {
        BigDecimal cash() { return principal.add(profit).add(pending); }
        Ratio equity() { return ratio(cash().add(baseValue).subtract(liability)); }
    }
    public record SourceRow(Funding.Source source, String originRoot, String originComponent,
                            long revision) {}
    public record Snapshot(Run run, Account account, List<SourceRow> sources) {
        public Snapshot { sources = List.copyOf(sources); }
    }
    /** Transient preview: no preview table, reservation or business write. */
    public record Preview(Request request, Snapshot snapshot, List<Funding.Claim> claims,
                          Funding.Category releaseCategory, Ratio equityBefore, Nav.State after) {
        public Preview { claims = List.copyOf(claims); }
    }
    public record Receipt(boolean replay, String detail) {}

    private final Clock clock;
    public FundingStore() { this(Clock.systemUTC()); }
    public FundingStore(Clock clock) { this.clock = clock; }

    /** Caller uses a short READ ONLY REPEATABLE READ transaction and then closes it. */
    public Preview preview(Connection c, Request request) throws SQLException {
        require(!c.getAutoCommit() && c.getTransactionIsolation() == Connection.TRANSACTION_REPEATABLE_READ,
                "PREVIEW_REQUIRES_REPEATABLE_READ");
        return plan(request, read(c, request));
    }

    /** Returns a transaction-local result; publish APPLIED only after the caller's reliable COMMIT.
     * After an ambiguous COMMIT do not blindly call this method for a missing receipt. The full
     * original-key/old-executor closure protocol belongs to the existing operation subsystem.
     */
    public Receipt confirm(Connection c, String operationId, Preview expected,
                           Consumer<Stage> failpoint) throws SQLException {
        require(!c.getAutoCommit() && c.getTransactionIsolation() == Connection.TRANSACTION_READ_COMMITTED,
                "CONFIRM_REQUIRES_NEW_READ_COMMITTED");
        id(operationId);
        Request request = expected.request();
        lock(c, "operation:" + request.scope() + ":" + operationId);
        // A separate new RC statement after acquiring the original-key lock, including empty keys.
        String canonical = expected.toString();
        try (PreparedStatement p = c.prepareStatement(
                "select canonical_request,receipt from funding_operation where scope=? and operation_id=?")) {
            p.setString(1, request.scope()); p.setString(2, operationId);
            try (ResultSet r = p.executeQuery()) {
                if (r.next()) {
                    require(r.getString(1).equals(canonical), "CONFLICT");
                    return new Receipt(true, r.getString(2));
                }
            }
        }
        lock(c, "scope:" + request.scope());
        if (request.purpose() == Purpose.REAL) {
            // Synthetic Account evidence gate; all public-source fixture writers obey this gate.
            try (PreparedStatement p = c.prepareStatement("select account from public_capital where account=? for update")) {
                p.setString(1, request.account());
                try (ResultSet r = p.executeQuery()) { require(r.next(), "ACCOUNT_NOT_FOUND"); }
            }
        }
        try (PreparedStatement p = c.prepareStatement("select scope from run_capital where scope=? for update")) {
            p.setString(1, request.scope());
            try (ResultSet r = p.executeQuery()) { require(r.next(), "SCOPE_NOT_FOUND"); }
        }
        Snapshot current = read(c, request);
        require(current.equals(expected.snapshot()), "STALE_INPUT");
        Preview actual = plan(request, current); // same computation; checks expiry even without a new revision
        require(actual.equals(expected), "STALE_CONFIRMATION");
        Run run = current.run();
        BigDecimal signed = signed(request);
        if (request.purpose() == Purpose.REAL) {
            if (!actual.claims().isEmpty()) {
                for (Funding.Claim claim : actual.claims()) {
                    update(c, "update funding_source set remaining=remaining-?,revision=revision+1 where source_id=?",
                            claim.amount(), claim.sourceId());
                    allocation(c, request.scope(), operationId, claim.sourceId(), claim.amount());
                }
            } else {
                String source = "release:" + request.scope() + ":" + operationId;
                update(c, "insert into funding_source values (?,?,?,?,?,?,?,?,?,?,?)",
                        source, request.account(), "authorization:" + request.scope() + ":" + operationId,
                        request.action().name(), request.scope(), "USDT", actual.releaseCategory().name(),
                        request.amount(), BigDecimal.ZERO, true, 0L);
                allocation(c, request.scope(), operationId, source, request.amount().negate());
            }
            update(c, "update public_capital set unallocated=unallocated-?,revision=revision+1 where account=?",
                    signed, request.account());
        }
        failpoint.accept(Stage.AFTER_SOURCES);
        BigDecimal principal = run.principal();
        BigDecimal profit = run.profit();
        if (request.action() == Action.REDUCE_RETAINED_PROFIT) profit = profit.subtract(request.amount());
        else principal = principal.add(signed);
        Nav.State nav = actual.after();
        update(c, "update run_capital set principal=?,profit=?,lifecycle=?,units=?,nav=?,high=?,max_dd=?,"
                        + "zero_anchor=?,risk_latched=?,revision=revision+1 where scope=?",
                principal, profit, request.action() == Action.INITIALIZE ? "PENDING_START" : run.lifecycle(),
                nav.units().toString(), nav.nav().toString(), nav.high().toString(), nav.maxDrawdown().toString(),
                nav.zeroAnchor(), nav.riskLatched(), request.scope());
        failpoint.accept(Stage.AFTER_CAPITAL);
        Ratio beforeUnits = run.nav() == null ? Ratio.ZERO : run.nav().units();
        // The first non-flow observation at this actual boundary is part of the flow's evidence.
        Ratio preNav = run.nav() == null ? Ratio.ONE : run.nav().zeroAnchor()
                ? run.nav().nav() : actual.equityBefore().divide(beforeUnits);
        Ratio preHigh = run.nav() == null ? Ratio.ONE : run.nav().high().max(preNav);
        String root = request.action() == Action.INITIALIZE ? "INITIAL_BASELINE" : "AUTHORIZATION_FLOW";
        String detail = root + " " + request.scope() + "/" + operationId + " F=" + signed.toPlainString()
                + " E=" + actual.equityBefore() + "->" + actual.equityBefore().add(ratio(signed))
                + " U=" + beforeUnits + "->" + nav.units() + " v=" + nav.nav()
                + " H=" + nav.high() + " risk=" + nav.riskLatched();
        update(c, "insert into funding_operation values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                request.scope(), operationId, canonical, root, signed,
                actual.equityBefore().toString(), actual.equityBefore().add(ratio(signed)).toString(),
                beforeUnits.toString(), nav.units().toString(), preNav.toString(), nav.nav().toString(),
                preHigh.toString(), nav.high().toString(), nav.maxDrawdown().toString(), nav.riskLatched(),
                "run=" + run.evidence() + ";account="
                        + (current.account() == null ? "SIMULATION_ONLY" : current.account().evidence()), detail);
        failpoint.accept(Stage.AFTER_FLOW);
        return new Receipt(false, detail);
    }

    private Preview plan(Request request, Snapshot s) {
        Run r = s.run();
        require(r.purpose() == request.purpose() && Objects.equals(r.account(), request.account())
                && r.symbol().equals(request.symbol()), "SCOPE_IDENTITY_MISMATCH");
        require(r.complete(), "INCOMPLETE_RUN_EVIDENCE");
        require(request.purpose() != Purpose.BACKTEST, "BACKTEST_FIXED_FUNDING");
        boolean init = request.action() == Action.INITIALIZE;
        if (init) {
            require(request.purpose() == Purpose.REAL && r.lifecycle().equals("NEW"), "NOT_NEW_REAL_SCOPE");
            require(r.principal().signum() == 0 && r.profit().signum() == 0 && r.pending().signum() == 0
                    && r.baseValue().signum() == 0 && r.liability().signum() == 0
                    && r.principalOccupied().signum() == 0 && r.profitOccupied().signum() == 0
                    && r.noOtherResponsibility() && r.navEvidence(), "INITIAL_SCOPE_NOT_PROVEN_EMPTY");
        } else {
            require(request.purpose() == Purpose.REAL
                            ? Set.of("PENDING_START", "STARTED").contains(r.lifecycle())
                            : r.lifecycle().equals("STARTED"), "LIFECYCLE_FORBIDS_FUNDING");
        }
        List<Funding.Claim> claims = List.of();
        Funding.Category release = null;
        // The mapped occupancy already includes unreflected D. Liability belongs in NAV E,
        // not in a second availability deduction. This slice's complete projection has no
        // additional unassigned cash responsibilities; otherwise complete must be false.
        BigDecimal publicAvailable = request.purpose() == Purpose.REAL ? s.account().available() :
                r.cash().subtract(r.principalOccupied()).subtract(r.profitOccupied());
        if (request.purpose() == Purpose.REAL) require(s.account().complete(), "INCOMPLETE_ACCOUNT_EVIDENCE");
        if (init || request.action() == Action.ADD_PRINCIPAL) {
            if (request.purpose() == Purpose.REAL) {
                Funding.Pool pool = new Funding.Pool(s.account().unallocated(), publicAvailable,
                        s.account().complete(), s.sources().stream().map(SourceRow::source).toList());
                claims = Funding.add(init ? Funding.Target.NEW_INITIALIZATION : Funding.Target.ACTIVE_ADDITION,
                        request.amount(), pool);
            }
        } else {
            release = Funding.reduce(Funding.Action.valueOf(request.action().name()), request.amount(),
                    new Funding.Cash(r.principal(), r.profit(), r.pending(), r.principalOccupied(),
                            r.profitOccupied(), publicAvailable, r.complete()));
        }
        Ratio equity = r.equity();
        boolean clear = r.noOtherResponsibility() && r.baseValue().signum() == 0 && r.liability().signum() == 0
                && r.principalOccupied().signum() == 0 && r.profitOccupied().signum() == 0
                && r.pending().signum() == 0 && r.principal().signum() >= 0 && r.profit().signum() >= 0;
        require(r.limit().signum() > 0 && r.limit().compareTo(Ratio.ONE) <= 0, "INVALID_DRAWDOWN_LIMIT");
        Nav.State after = init ? Nav.initial(ratio(request.amount())) : Nav.flow(r.nav(), equity,
                ratio(signed(request)), r.navEvidence() && clock.millis() < r.priceValidUntil(), clear, r.limit());
        return new Preview(request, s, claims, release, equity, after);
    }

    private Snapshot read(Connection c, Request request) throws SQLException {
        Run run;
        try (PreparedStatement p = c.prepareStatement("select * from run_capital where scope=?")) {
            p.setString(1, request.scope());
            try (ResultSet r = p.executeQuery()) {
                require(r.next(), "SCOPE_NOT_FOUND");
                Nav.State nav = r.getString("lifecycle").equals("NEW") ? null : new Nav.State(
                        ratio(r,"units"), ratio(r,"nav"), ratio(r,"high"), ratio(r,"max_dd"),
                        r.getBoolean("zero_anchor"), r.getBoolean("risk_latched"));
                run = new Run(r.getString("scope"), Purpose.valueOf(r.getString("purpose")),
                        r.getString("account"), r.getString("symbol"), r.getString("lifecycle"),
                        decimal(r,"principal"), decimal(r,"profit"), decimal(r,"pending"),
                        decimal(r,"principal_occupied"), decimal(r,"profit_occupied"), decimal(r,"base_value"),
                        decimal(r,"liability"), r.getBoolean("no_non_cash_or_responsibility"),
                        r.getBoolean("complete"), r.getBoolean("nav_evidence"), r.getLong("price_valid_until"),
                        nav, ratio(r,"drawdown_limit"), r.getLong("revision"), r.getString("evidence"));
            }
        }
        Account account = null;
        List<SourceRow> sources = new ArrayList<>();
        if (request.purpose() == Purpose.REAL) {
            try (PreparedStatement p = c.prepareStatement("select * from public_capital where account=?")) {
                p.setString(1, request.account());
                try (ResultSet r = p.executeQuery()) {
                    require(r.next(), "ACCOUNT_NOT_FOUND");
                    account = new Account(r.getString("account"), decimal(r,"unallocated"),
                            decimal(r,"actual_usdt"), decimal(r,"occupied"), r.getBoolean("complete"),
                            r.getLong("revision"), r.getString("evidence"));
                }
            }
            // This experiment uses a small complete set. Production must prepare bounded indexed
            // dependencies outside the short gate and verify the same protected membership within it.
            try (PreparedStatement p = c.prepareStatement("select * from funding_source where account=? order by source_id")) {
                p.setString(1, request.account());
                try (ResultSet r = p.executeQuery()) {
                    while (r.next()) sources.add(new SourceRow(new Funding.Source(r.getString("source_id"),
                            r.getString("asset"), Funding.Category.valueOf(r.getString("category")),
                            r.getString("origin_scope"), decimal(r,"remaining"), decimal(r,"occupied"),
                            r.getBoolean("complete")), r.getString("origin_root"),
                            r.getString("origin_component"), r.getLong("revision")));
                }
            }
        }
        return new Snapshot(run, account, sources);
    }

    public static void lock(Connection c, String key) throws SQLException {
        try (PreparedStatement p = c.prepareStatement("select pg_advisory_xact_lock(hashtextextended(?,0))")) {
            p.setString(1, key); p.execute();
        }
    }
    private static void allocation(Connection c, String scope, String operation, String source, BigDecimal amount)
            throws SQLException {
        update(c, "insert into funding_allocation values (?,?,?,?)", scope, operation, source, amount);
    }
    static void update(Connection c, String sql, Object... args) throws SQLException {
        try (PreparedStatement p = c.prepareStatement(sql)) {
            for (int i=0;i<args.length;i++) p.setObject(i+1,args[i]);
            require(p.executeUpdate() == 1, "UNEXPECTED_WRITE_COUNT");
        }
    }
    private static BigDecimal signed(Request r) {
        return r.action() == Action.REDUCE_PRINCIPAL || r.action() == Action.REDUCE_RETAINED_PROFIT
                ? r.amount().negate() : r.amount();
    }
    private static BigDecimal decimal(ResultSet r, String key) throws SQLException {
        return Funding.decimal(r.getBigDecimal(key));
    }
    private static Ratio ratio(ResultSet r, String key) throws SQLException { return Ratio.parse(r.getString(key)); }
    private static Ratio ratio(BigDecimal d) { return Ratio.parse(d.toPlainString()); }
    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalArgumentException(reason);
    }
    private static void id(String text) {
        require(text != null && text.matches("[A-Za-z0-9_-]+"), "INVALID_IDENTITY");
    }
}
