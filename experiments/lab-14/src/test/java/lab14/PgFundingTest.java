package lab14;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static lab14.FundingStore.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real native PostgreSQL, one JVM and independent JDBC connections. Only synthetic inputs.
 * No COMMIT-response fault, external source acquisition or full lifecycle is claimed here.
 */
class PgFundingTest {
    private String schema;
    private String url;
    private Properties credentials;
    private FundingStore store;

    @BeforeEach
    void createOwnedSchema() throws Exception {
        url = Objects.requireNonNull(System.getenv("QSP_JDBC_URL"), "run via run.sh with owned local PG");
        assertTrue(url.startsWith("jdbc:postgresql://127.0.0.1:"), "local synthetic database only");
        String role = Objects.requireNonNull(System.getenv("PGUSER"));
        assertTrue(role.startsWith("lab_pg_"), "require lifecycle.sh synthetic role");
        String pass = Files.readString(Path.of(Objects.requireNonNull(System.getenv("PGPASSFILE")))).trim();
        credentials = new Properties();
        credentials.setProperty("user", role);
        credentials.setProperty("password", pass.split(":", 5)[4]);
        schema = "lab14_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection c = DriverManager.getConnection(url, credentials); Statement s = c.createStatement()) {
            s.execute("create schema " + schema);
        }
        credentials.setProperty("currentSchema", schema);
        try (Connection c = connect(); Statement s = c.createStatement()) {
            s.execute(new String(Objects.requireNonNull(getClass().getResourceAsStream("/schema.sql"))
                    .readAllBytes(), StandardCharsets.UTF_8));
        }
        store = new FundingStore();
    }

    @AfterEach
    void removeOwnedSchema() throws Exception {
        if (schema != null && credentials != null) {
            try (Connection c = connect(); Statement s = c.createStatement()) {
                s.execute("drop schema " + schema + " cascade");
            }
        }
    }

    @Test
    void initializationUsesEligibleSourcesOnceButWaitingToStartIsAlreadyActive() throws Exception {
        account("5500", "5500");
        source("a", "EXTERNAL", "3000", null);
        source("b", "RELEASED_PRINCIPAL", "1000", "old");
        source("c", "ENDED_PROFIT", "500", "ended");
        source("d", "LEGACY_SALE", "800", "ended");
        source("e", "ACTIVE_PROFIT", "200", "still_active");
        run("r1", Purpose.REAL, "NEW", "0", "0", "0");
        run("r2", Purpose.REAL, "NEW", "0", "0", "0");
        execute("update run_capital set principal=100,profit=-100 where scope='r1'");
        rejects("INITIAL_SCOPE_NOT_PROVEN_EMPTY", () -> preview(real("r1", Action.INITIALIZE, "3500")));
        execute("update run_capital set principal=0,profit=0 where scope='r1'");
        String before = databaseState();
        Preview first = preview(real("r1", Action.INITIALIZE, "3500"));
        assertEquals(before, databaseState(), "preview writes no business rows");
        assertEquals(List.of(new Funding.Claim("a", dec("3000")), new Funding.Claim("b", dec("500"))), first.claims());
        Receipt original = apply("init", first);
        assertFalse(original.replay());
        assertEquals("PENDING_START", value("select lifecycle from run_capital where scope='r1'"));
        assertEquals("INITIAL_BASELINE", value("select root_kind from funding_operation where scope='r1'"));
        assertEquals("3500/1", value("select units from run_capital where scope='r1'"));
        rejects("INSUFFICIENT_ELIGIBLE_SOURCE", () -> preview(real("r1", Action.ADD_PRINCIPAL, "501")));
        apply("add", preview(real("r1", Action.ADD_PRINCIPAL, "200")));
        Preview next = preview(real("r2", Action.INITIALIZE, "1000"));
        assertEquals(List.of(new Funding.Claim("b", dec("300")), new Funding.Claim("c", dec("500")),
                new Funding.Claim("d", dec("200"))), next.claims());
        apply("init", next);
        Receipt replay = apply("init", first);
        assertTrue(replay.replay());
        assertEquals(original.detail(), replay.detail(), "later state does not replace original effect");
        Preview different = new Preview(real("r1", Action.INITIALIZE, "3501"), first.snapshot(),
                first.claims(), first.releaseCategory(), first.equityBefore(), first.after());
        rejects("CONFLICT", () -> apply("init", different));
        rejects("NOT_NEW_REAL_SCOPE", () -> preview(real("r1", Action.INITIALIZE, "1")));
        assertEquals("600", value("select remaining::text from funding_source where source_id='d'"));
        assertEquals("200", value("select remaining::text from funding_source where source_id='e'"));
        assertEquals("5500", value("select unallocated+(select sum(principal+profit+pending) from run_capital) from public_capital"));
        System.out.println("PG initialization: multi-source partial claims; waiting-to-start stays active; original identity replay/conflict; actual total=5500");
    }

    @Test
    void categoryReleasePreservesProfitRestrictionAndCashConservation() throws Exception {
        account("0", "1200");
        run("r", Purpose.REAL, "STARTED", "1000", "200", "1000");
        run("fresh", Purpose.REAL, "NEW", "0", "0", "0");
        apply("profit", preview(real("r", Action.REDUCE_RETAINED_PROFIT, "100")));
        assertEquals("ACTIVE_PROFIT:r:100", value("select category||':'||origin_scope||':'||remaining::text from funding_source"));
        rejects("INSUFFICIENT_ELIGIBLE_SOURCE", () -> preview(real("r", Action.ADD_PRINCIPAL, "1")));
        rejects("INSUFFICIENT_ELIGIBLE_SOURCE", () -> preview(real("fresh", Action.INITIALIZE, "1")));
        rejects("INSUFFICIENT_SELECTED_CASH", () -> preview(real("r", Action.REDUCE_RETAINED_PROFIT, "101")));
        Preview reduction = preview(real("r", Action.REDUCE_PRINCIPAL, "300"));
        Receipt reduced = apply("principal", reduction);
        apply("return", preview(real("r", Action.ADD_PRINCIPAL, "300")));
        assertEquals("1000:100", value("select principal::text||':'||profit::text from run_capital where scope='r'"));
        assertEquals("100", value("select unallocated::text from public_capital"));
        assertEquals("1200", value("select unallocated+(select sum(principal+profit+pending) from run_capital where purpose='REAL') from public_capital"));
        assertEquals("1200", value("select actual_usdt::text from public_capital"));
        assertEquals("100", value("select remaining::text from funding_source where category='ACTIVE_PROFIT'"));
        assertEquals(reduced.detail(), apply("principal", reduction).detail());
        Preview tampered = new Preview(new Request(Purpose.REAL, "r", "acct", "rUSDT",
                Action.REDUCE_PRINCIPAL, dec("301")), reduction.snapshot(), reduction.claims(),
                reduction.releaseCategory(), reduction.equityBefore(), reduction.after());
        rejects("CONFLICT", () -> apply("principal", tampered));
        System.out.println("PG release: principal reusable; active profit remains restricted; actual total=1200; original receipt replayed");
    }

    @Test
    void everySelectedWriteBoundaryRollsBackClaimsCapitalNavAndReceiptTogether() throws Exception {
        account("1000", "1100"); source("external", "EXTERNAL", "1000", null);
        run("r", Purpose.REAL, "STARTED", "100", "0", "100");
        for (Action action : List.of(Action.ADD_PRINCIPAL, Action.REDUCE_PRINCIPAL)) {
            Preview preview = preview(real("r", action, "50"));
            String original = databaseState();
            for (Stage injection : Stage.values()) {
                AtomicInteger hit = new AtomicInteger();
                try (Connection c = transaction()) {
                    try {
                        store.confirm(c, "rollback", preview, stage -> {
                            if (stage == injection) { hit.incrementAndGet(); throw new Injected(); }
                        });
                        fail("injection must fire");
                    } catch (Injected expected) { c.rollback(); }
                }
                assertEquals(1, hit.get());
                assertEquals(original, databaseState(), action + " at " + injection);
                System.out.println("PG rollback: action=" + action + " hit=" + injection + " full-state unchanged");
            }
        }
    }

    @Test
    void twoConnectionsCannotPartiallyOrDoublyClaimTheSameSource() throws Exception {
        account("1000", "1200"); source("external", "EXTERNAL", "1000", null);
        run("a", Purpose.REAL, "STARTED", "100", "0", "100");
        run("b", Purpose.REAL, "STARTED", "100", "0", "100");
        Preview a = preview(real("a", Action.ADD_PRINCIPAL, "800"));
        Preview b = preview(real("b", Action.ADD_PRINCIPAL, "800"));
        try (Connection winner = transaction(); ExecutorService worker = Executors.newSingleThreadExecutor()) {
            store.confirm(winner, "claim", a, stage -> {});
            CompletableFuture<Integer> pid = new CompletableFuture<>();
            Future<String> loser = worker.submit(() -> blockedConfirmation("claim", b, pid));
            try {
                observeLockWait(pid.get(5, TimeUnit.SECONDS));
                winner.commit();
            } finally {
                if (!winner.getAutoCommit()) winner.rollback();
            }
            assertEquals("STALE_INPUT", loser.get(10, TimeUnit.SECONDS));
        }
        assertEquals("200", value("select remaining::text from funding_source"));
        assertEquals("900:100", value("select (select principal from run_capital where scope='a')::text||':'||(select principal from run_capital where scope='b')::text"));
        assertEquals("1:800", value("select count(*)::text||':'||sum(amount)::text from funding_allocation"));
        rejects("INSUFFICIENT_ELIGIBLE_SOURCE", () -> preview(real("b", Action.ADD_PRINCIPAL, "800")));
        assertEquals("1200", value("select unallocated+(select sum(principal) from run_capital) from public_capital"));
        System.out.println("PG concurrency: observed Lock; one full 800 claim; other STALE_INPUT; source remainder=200; total=1200");
    }

    @Test
    void aNewReservationMakesTheOldReductionConfirmationStale() throws Exception {
        account("0", "1000");
        run("r", Purpose.REAL, "STARTED", "1000", "0", "1000");
        Preview old = preview(real("r", Action.REDUCE_PRINCIPAL, "800"));
        try (Connection reservation = transaction(); ExecutorService worker = Executors.newSingleThreadExecutor()) {
            lock(reservation, "scope:r");
            sql(reservation, "select account from public_capital where account='acct' for update");
            sql(reservation, "select scope from run_capital where scope='r' for update");
            sql(reservation, "update run_capital set principal_occupied=300,no_non_cash_or_responsibility=false,revision=revision+1 where scope='r'");
            sql(reservation, "update public_capital set occupied=300,revision=revision+1 where account='acct'");
            CompletableFuture<Integer> pid = new CompletableFuture<>();
            Future<String> adjustment = worker.submit(() -> blockedConfirmation("reduce", old, pid));
            try {
                observeLockWait(pid.get(5, TimeUnit.SECONDS));
                reservation.commit();
            } finally { reservation.rollback(); }
            assertEquals("STALE_INPUT", adjustment.get(10, TimeUnit.SECONDS));
        }
        rejects("INSUFFICIENT_SELECTED_CASH", () -> preview(real("r", Action.REDUCE_PRINCIPAL, "800")));
        assertEquals("1000:300", value("select principal::text||':'||principal_occupied::text from run_capital"));
        assertEquals("0", value("select count(*) from funding_operation"));
        assertEquals("0", value("select count(*) from funding_source"));
        System.out.println("PG reservation: observed Lock; old reduction rejected; principal=1000, original occupancy=300 preserved");
    }

    @Test
    void actualPreFlowEquityAndNewRiskLatchAreSavedInTheSameFlow() throws Exception {
        account("10", "109"); source("external", "EXTERNAL", "10", null);
        run("r", Purpose.REAL, "STARTED", "99", "0", "100");
        execute("update run_capital set drawdown_limit='1/100' where scope='r'");
        apply("add", preview(real("r", Action.ADD_PRINCIPAL, "10")));
        assertEquals("10900/99:99/100:1/1:1/100:true", value("select units||':'||nav||':'||high||':'||max_dd||':'||risk_latched::text from run_capital"));
        assertEquals("99/1:109/1:100/1:10900/99:99/100:99/100:true", value("select e_before||':'||e_after||':'||u_before||':'||u_after||':'||v_before||':'||v_after||':'||risk_latched::text from funding_operation"));
        assertEquals("109", value("select principal::text from run_capital"));
        System.out.println("PG NAV: real E_before=99, stale displayed v=1 ignored; U_after=10900/99; v=99/100; risk latched at 1/100");
    }

    @Test
    void aLegalFullReductionAndReadditionKeepTheOriginalPositiveAnchorAndRisk() throws Exception {
        account("4000", "12000"); source("external", "EXTERNAL", "4000", null);
        run("r", Purpose.REAL, "STARTED", "8000", "0", "10000");
        execute("update run_capital set nav='4/5',high='1/1',max_dd='1/5',risk_latched=true where scope='r'");
        execute("update run_capital set no_non_cash_or_responsibility=false where scope='r'");
        rejects("ZERO_SIZE_NOT_PROVEN_CLEAR", () -> preview(real("r", Action.REDUCE_PRINCIPAL, "8000")));
        execute("update run_capital set no_non_cash_or_responsibility=true where scope='r'");
        apply("all_out", preview(real("r", Action.REDUCE_PRINCIPAL, "8000")));
        assertEquals("0:0/1:4/5:true:true", value("select principal::text||':'||units||':'||nav||':'||zero_anchor::text||':'||risk_latched::text from run_capital"));
        apply("back_in", preview(real("r", Action.ADD_PRINCIPAL, "4000")));
        assertEquals("4000:5000/1:4/5:1/1:1/5:false:true", value("select principal::text||':'||units||':'||nav||':'||high||':'||max_dd||':'||zero_anchor::text||':'||risk_latched::text from run_capital"));
        assertEquals("12000", value("select unallocated+(select principal from run_capital) from public_capital"));
        System.out.println("PG zero size: full clear proved; zero anchor 4/5 retained; +4000 => U5000; H1/maxDD1/5/risk preserved");
    }

    @Test
    void shadowUsesItsOwnCapitalAndBacktestAndUnstartedShadowCannotAdjust() throws Exception {
        account("1000", "1000"); source("external", "EXTERNAL", "1000", null);
        run("shadow", Purpose.SHADOW, "STARTED", "100", "0", "100");
        run("waiting", Purpose.SHADOW, "PENDING_START", "100", "0", "100");
        run("ending", Purpose.SHADOW, "ENDING", "100", "0", "100");
        run("backtest", Purpose.BACKTEST, "STARTED", "100", "0", "100");
        Preview virtual = preview(new Request(Purpose.SHADOW, "shadow", null, "shadowUSDT", Action.ADD_PRINCIPAL, dec("50")));
        try (Connection publicLock = transaction()) {
            sql(publicLock, "select account from public_capital where account='acct' for update");
            apply("virtual", virtual); // finite statement timeout; does not need the REAL account gate
            publicLock.rollback();
        }
        assertEquals("150:150/1", value("select principal::text||':'||units from run_capital where scope='shadow'"));
        assertEquals("1000:1000", value("select unallocated::text||':'||actual_usdt::text from public_capital"));
        assertEquals("1000", value("select remaining::text from funding_source"));
        assertEquals("0", value("select count(*) from funding_allocation"));
        // One proven unreflected liability is already part of principal_occupied, not a second deduction.
        execute("update run_capital set liability=10,principal_occupied=10,no_non_cash_or_responsibility=false where scope='shadow'");
        apply("virtual_out", preview(new Request(Purpose.SHADOW, "shadow", null, "shadowUSDT", Action.REDUCE_PRINCIPAL, dec("135"))));
        assertEquals("15:75/14", value("select principal::text||':'||units from run_capital where scope='shadow'"));
        rejects("LIFECYCLE_FORBIDS_FUNDING", () -> preview(new Request(Purpose.SHADOW, "waiting", null, "waitingUSDT", Action.ADD_PRINCIPAL, dec("1"))));
        rejects("LIFECYCLE_FORBIDS_FUNDING", () -> preview(new Request(Purpose.SHADOW, "ending", null, "endingUSDT", Action.ADD_PRINCIPAL, dec("1"))));
        rejects("BACKTEST_FIXED_FUNDING", () -> preview(new Request(Purpose.BACKTEST, "backtest", null, "backtestUSDT", Action.ADD_PRINCIPAL, dec("1"))));
        System.out.println("PG purpose: STARTED Shadow +50 independent of locked REAL pool; waiting/ending Shadow and Backtest rejected");
    }

    @Test
    void expiryWithoutRevisionChangeInvalidatesTheConfirmedFlowAnchor() throws Exception {
        account("10", "110"); source("external", "EXTERNAL", "10", null);
        run("r", Purpose.REAL, "STARTED", "100", "0", "200");
        execute("update run_capital set base_value=100,no_non_cash_or_responsibility=false,price_valid_until=1001 where scope='r'");
        MutableClock clock = new MutableClock(1000);
        store = new FundingStore(clock);
        Preview accepted = preview(real("r", Action.ADD_PRINCIPAL, "10"));
        String before = databaseState();
        clock.millis = 1001;
        rejects("MISSING_FLOW_ANCHOR_EVIDENCE", () -> apply("expired", accepted));
        assertEquals(before, databaseState());
        System.out.println("PG expiry: required valuation expired exactly at boundary; unchanged revisions did not authorize funding");
    }

    private Connection connect() throws SQLException {
        Connection c = DriverManager.getConnection(url, credentials);
        try (Statement s = c.createStatement()) { s.execute("set statement_timeout='8s'"); }
        return c;
    }
    private Connection transaction() throws SQLException {
        Connection c = connect(); c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED); c.setAutoCommit(false); return c;
    }
    private Preview preview(Request request) throws Exception {
        try (Connection c = connect()) {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setReadOnly(true); c.setAutoCommit(false);
            Preview p = store.preview(c, request); c.rollback(); return p;
        }
    }
    private Receipt apply(String operation, Preview preview) throws Exception {
        try (Connection c = transaction()) {
            try { Receipt result = store.confirm(c, operation, preview, stage -> {}); c.commit(); return result; }
            catch (Exception e) { c.rollback(); throw e; }
        }
    }
    private String blockedConfirmation(String operation, Preview p, CompletableFuture<Integer> pid) throws Exception {
        try (Connection c = transaction()) {
            try (Statement s = c.createStatement(); ResultSet r = s.executeQuery("select pg_backend_pid()")) { r.next(); pid.complete(r.getInt(1)); }
            try { store.confirm(c, operation, p, stage -> {}); c.commit(); return "APPLIED"; }
            catch (IllegalArgumentException e) { c.rollback(); return e.getMessage(); }
        }
    }
    private void observeLockWait(int pid) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        try (Connection c = connect(); PreparedStatement p = c.prepareStatement("select wait_event_type from pg_stat_activity where pid=?")) {
            p.setInt(1, pid);
            do {
                try (ResultSet r = p.executeQuery()) { if (r.next() && "Lock".equals(r.getString(1))) return; }
                Thread.sleep(10);
            } while (System.nanoTime() < deadline);
        }
        fail("independent PostgreSQL connection never observed waiting on Lock");
    }
    private static Request real(String scope, Action action, String amount) { return new Request(Purpose.REAL, scope, "acct", scope + "USDT", action, dec(amount)); }
    private void account(String unallocated, String actual) throws Exception {
        try (Connection c = connect()) { update(c, "insert into public_capital values (?,?,?,?,?,?,?)", "acct", dec(unallocated), dec(actual), dec("0"), true, 0L, "synthetic_same_boundary"); }
    }
    private void source(String id, String category, String remaining, String originScope) throws Exception {
        try (Connection c = connect()) { update(c, "insert into funding_source values (?,?,?,?,?,?,?,?,?,?,?)", id, "acct", "root_" + id, "cash", originScope, "USDT", category, dec(remaining), dec("0"), true, 0L); }
    }
    private void run(String scope, Purpose purpose, String lifecycle, String principal, String profit, String units) throws Exception {
        try (Connection c = connect()) {
            update(c, "insert into run_capital values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", scope, purpose.name(), purpose == Purpose.REAL ? "acct" : null,
                    scope + "USDT", lifecycle, dec(principal), dec(profit), dec("0"), dec("0"), dec("0"), dec("0"), dec("0"),
                    true, true, true, Long.MAX_VALUE, Ratio.parse(units).toString(), "1/1", "1/1", "0/1", false, false, "1/5", 0L, "synthetic_economy_occupancy_and_order_proof");
        }
    }
    private void execute(String sql) throws Exception { try (Connection c = connect()) { sql(c, sql); } }
    private static void sql(Connection c, String sql) throws SQLException { try (Statement s = c.createStatement()) { s.execute(sql); } }
    private String value(String sql) throws Exception {
        try (Connection c = connect(); Statement s = c.createStatement(); ResultSet r = s.executeQuery(sql)) { assertTrue(r.next()); return r.getString(1); }
    }
    private String databaseState() throws Exception {
        List<String> rows = new ArrayList<>();
        try (Connection c = connect(); Statement s = c.createStatement()) {
            for (String table : List.of("public_capital", "run_capital", "funding_source", "funding_operation", "funding_allocation")) {
                try (ResultSet r = s.executeQuery("select row_to_json(t)::text from " + table + " t order by row_to_json(t)::text")) {
                    while (r.next()) rows.add(table + ":" + r.getString(1));
                }
            }
        }
        return String.join("\n", rows);
    }
    private static BigDecimal dec(String n) { return Funding.decimal(new BigDecimal(n)); }
    private static void rejects(String reason, Throwing action) { assertEquals(reason, assertThrows(IllegalArgumentException.class, action::run).getMessage()); }
    @FunctionalInterface private interface Throwing { void run() throws Exception; }
    private static final class Injected extends RuntimeException {}
    private static final class MutableClock extends Clock {
        private long millis;
        MutableClock(long millis) { this.millis = millis; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(millis); }
        @Override public long millis() { return millis; }
    }
}
