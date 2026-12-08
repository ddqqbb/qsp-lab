package lab11;

import java.math.*;
import java.sql.*;
import java.util.*;

/** P owns the money, current attribution and the one original reservation. */
public final class Portfolio {
    private Portfolio() {}

    public record Basis(Map<String,String> cycle, List<Map<String,String>> assets,
            List<Map<String,String>> sources, List<Map<String,String>> reservations,
            List<Map<String,String>> shares, List<Map<String,String>> applied,
            List<Map<String,String>> impacts) {}

    public static Basis read(Connection c, String scope) throws SQLException {
        return new Basis(Db.one(c, "SELECT * FROM p_cycle WHERE scope=?", scope),
                Db.rows(c, "SELECT * FROM p_asset WHERE owner=? ORDER BY id", scope),
                Db.rows(c, "SELECT * FROM p_source WHERE origin_scope=? ORDER BY id", scope),
                Db.rows(c, "SELECT * FROM p_reservation WHERE origin_scope=? ORDER BY id", scope),
                Db.rows(c, "SELECT * FROM p_share WHERE scope=? ORDER BY id", scope),
                Db.rows(c, "SELECT * FROM p_applied WHERE origin_scope=? ORDER BY root", scope),
                Db.rows(c, "SELECT * FROM p_impact WHERE origin_scope=? ORDER BY id", scope));
    }

    public static Map<String,String> readActive(Connection c, String scope) throws SQLException {
        var key = Db.one(c, "SELECT account,symbol FROM p_cycle WHERE scope=?", scope);
        return Db.one(c, "SELECT * FROM p_active WHERE account=? AND symbol=?",
                key.get("account"), key.get("symbol"));
    }

    /** Canonical confirmation effects, not a persistent copy of the complete RR input. */
    public static Map<String,Object> confirmationSummary(Basis b) {
        var cycle = b.cycle();
        var assets = new TreeMap<String,List<Map<String,String>>>();
        for (var a : b.assets()) assets.computeIfAbsent(a.get("asset"), _ -> new ArrayList<>()).add(a);
        var assetTotals = new TreeMap<String,Object>();
        for (var e : assets.entrySet()) assetTotals.put(e.getKey(), aggregate(e.getValue(), "qty"));
        Set<String> logicalBuys = new TreeSet<>();
        boolean countKnown = true;
        for (var share : b.shares()) {
            BigDecimal q = decimal(share.get("qty"));
            if (q == null) countKnown = false;
            else if (q.signum() > 0) logicalBuys.add(share.get("logical_buy"));
        }
        return fields(
                "identity", fields("scope", cycle.get("scope"), "account", cycle.get("account"),
                        "symbol", cycle.get("symbol"), "entryOperation", cycle.get("entry_op"),
                        "state", cycle.get("state"), "revision", cycle.get("revision")),
                "time", fields("createdUs", cycle.get("created_us"), "startedUs", cycle.get("started_us"),
                        "enteredUs", cycle.get("entered_us")),
                "assetsToPublic", assetTotals,
                "economics", fields("initialCapital", cycle.get("initial_capital"),
                        "cashCapital", cycle.get("cash_capital"), "cashProfit", cycle.get("cash_profit"),
                        "realizedProfit", cycle.get("realized_profit"), "realizedKnownSubtotal", cycle.get("realized_subtotal"),
                        "recordedLiability", cycle.get("liability"), "bnbFees", cycle.get("bnb_qty"),
                        "bnbHistoricalValue", cycle.get("bnb_value"), "units", cycle.get("units"),
                        "high", Rat.of(cycle.get("high_num"),cycle.get("high_den")).value(),
                        "maxDrawdown", Rat.of(cycle.get("dd_num"),cycle.get("dd_den")).value(),
                        "flows", cycle.getOrDefault("flow_summary", "NOT_MODELLED_IN_THIS_SLICE"),
                        "flowEvidence", cycle.getOrDefault("flow_evidence", "NOT_MODELLED_IN_THIS_SLICE")),
                "remaining", fields("logicalBuyCount", countKnown ? logicalBuys.size() : null,
                        "knownLogicalBuyCount", logicalBuys.size(), "quantity", aggregate(b.shares(), "qty"),
                        "cashCost", aggregate(b.shares(), "cash_cost"), "economicCost", aggregate(b.shares(), "economic_cost")),
                "sources", b.sources().stream().map(s -> fields("ref", s.get("id"), "owner", s.get("owner"),
                        "category", s.get("category"), "remaining", s.get("remaining"),
                        "eligibilityBefore", s.get("eligibility"), "eligibilityAfter", endEligibility(s, cycle.get("scope")))).toList(),
                "responsibilities", b.reservations().stream().map(r -> fields("ref", r.get("id"),
                        "request", r.get("request_id"), "owner", r.get("owner"), "asset", r.get("asset"),
                        "fixedAmountAfter", r.get("remaining"), "source", r.get("source_id"), "evidence", r.get("evidence"),
                        "knowledge", r.get("remaining") == null ? "UNKNOWN_RESTRICT_DEPENDENT_ASSET" : "KNOWN")).toList(),
                "impacts", b.impacts().stream().map(i -> fields("ref", i.get("id"), "asset", i.get("asset"),
                        "owner", i.get("owner"), "reason", i.get("reason"), "ownerAfter", "PUBLIC")).toList(),
                "applicationRefs", b.applied().stream().map(a -> fields("root", a.get("root"), "revision", a.get("revision"))).toList(),
                "effect", "End old management; transfer all assets and retained responsibility; no order, sale, cancellation or new capital claim");
    }

    private static String endEligibility(Map<String,String> source, String scope) {
        if (source.get("remaining") == null || "UNCLASSIFIED".equals(source.get("category"))) return "BLOCKED";
        if ("PROFIT".equals(source.get("category")) && decimal(source.get("remaining")).signum() > 0 &&
                (scope.equals(source.get("owner")) || "PUBLIC".equals(source.get("owner")))) return "NEW_ONLY";
        return source.get("eligibility");
    }

    public static void lockScope(Connection c, String scope) throws SQLException {
        // The common gate already protects membership, including absent keys.
        var key = Db.one(c, "SELECT account,symbol FROM p_cycle WHERE scope=?", scope);
        Db.one(c, "SELECT * FROM p_active WHERE account=? AND symbol=? FOR UPDATE NOWAIT",
                key.get("account"), key.get("symbol"));
        Db.one(c, "SELECT * FROM p_cycle WHERE scope=? FOR UPDATE NOWAIT", scope);
    }

    public static void lockCapital(Connection c, String scope) throws SQLException {
        // Bounded fixture only. Production replaces these scans with its protected heads/batches.
        Db.rows(c, "SELECT id FROM p_asset WHERE owner=? OR owner='PUBLIC' ORDER BY id FOR UPDATE NOWAIT", scope);
        Db.rows(c, "SELECT id FROM p_source WHERE origin_scope=? ORDER BY id FOR UPDATE NOWAIT", scope);
        Db.rows(c, "SELECT id FROM p_reservation WHERE origin_scope=? ORDER BY id FOR UPDATE NOWAIT", scope);
        Db.rows(c, "SELECT id FROM p_impact WHERE origin_scope=? ORDER BY id FOR UPDATE NOWAIT", scope);
        Db.rows(c, "SELECT id FROM p_share WHERE scope=? ORDER BY id FOR UPDATE NOWAIT", scope);
        Db.rows(c, "SELECT root FROM p_applied WHERE origin_scope=? ORDER BY root FOR UPDATE NOWAIT", scope);
    }

    public static String commitEnd(Connection c, Basis b, String operation, long cutoff,
            BigDecimal price, List<Map<String,String>> requests,
            List<Map<String,String>> observations, Map<String,String> priceEvidence) throws SQLException {
        var cycle = b.cycle();
        String scope = cycle.get("scope");
        Db.require("ENDING".equals(cycle.get("state")), "Cycle must be ENDING");
        Db.require(b.equals(read(c, scope)), "P basis changed; prepare and confirm again");
        long created = Long.parseLong(cycle.get("created_us"));
        long entered = Long.parseLong(cycle.get("entered_us"));
        Long started = cycle.get("started_us") == null ? null : Long.valueOf(cycle.get("started_us"));
        Db.require(created <= entered && entered <= cutoff &&
                (started == null || created <= started && started <= entered), "Unproved time order");
        for (var a : b.assets())
            Db.require(!"BNB".equals(a.get("asset")), "Public BNB cannot be cycle-owned or handed over");

        // Reservation values come only from P. T supplies identity/facts, never target amounts.
        Set<String> required = new TreeSet<>();
        for (var r : requests) if ("t".equals(r.get("unresolved"))) required.add(r.get("id"));
        Set<String> protectedRequests = new TreeSet<>();
        for (var r : b.reservations()) {
            Db.require(scope.equals(r.get("owner")) && !"t".equals(r.get("fixed_set")),
                    "Reservation is not the original unmoved responsibility");
            Db.require(!"BNB".equals(r.get("asset")), "No per-order BNB reservation");
            if (r.get("remaining") != null)
                Db.require(decimal(r.get("remaining")).signum() >= 0, "Negative remaining responsibility");
            protectedRequests.add(r.get("request_id"));
        }
        Db.require(required.equals(protectedRequests), "P/T responsibility mapping incomplete");
        // The narrow fixture contains one-asset reservation per request. Unknown amounts remain null.
        String snapshot = "snapshot:" + operation;
        var body = snapshot(b, operation, snapshot, cutoff, started, price, requests, observations, priceEvidence);
        Db.execute(c, "INSERT INTO p_snapshot VALUES (?,?,?,?::jsonb)", snapshot, scope, operation, Db.json(body));
        Db.execute(c, "UPDATE p_asset SET owner='PUBLIC' WHERE owner=?", scope);
        Db.execute(c, """
                UPDATE p_source SET
                    owner=CASE WHEN owner=? THEN 'PUBLIC' ELSE owner END,
                    eligibility=CASE
                        WHEN remaining IS NULL OR category='UNCLASSIFIED' THEN 'BLOCKED'
                        WHEN category='PROFIT' AND remaining>0 AND owner IN (?, 'PUBLIC') THEN 'NEW_ONLY'
                        ELSE eligibility END
                WHERE origin_scope=?
                """, scope, scope, scope);
        Db.execute(c, "UPDATE p_reservation SET owner='PUBLIC', fixed=remaining, fixed_set=true WHERE origin_scope=?", scope);
        Db.execute(c, "UPDATE p_impact SET owner='PUBLIC' WHERE origin_scope=?", scope);
        Db.execute(c, "UPDATE p_cycle SET state='ENDED',revision=revision+1,ended_us=?,final_op=?,snapshot_id=? WHERE scope=?",
                cutoff, operation, snapshot, scope);
        Db.require(Db.execute(c, "UPDATE p_active SET owner=NULL,generation=generation+1 WHERE account=? AND symbol=? AND owner=?",
                cycle.get("account"), cycle.get("symbol"), scope) == 1, "Wrong active owner");
        return snapshot; // Tentative until the caller commits S/P/T and its original result together.
    }

    private static Map<String,Object> snapshot(Basis b, String operation, String snapshot, long cutoff,
            Long started, BigDecimal price, List<Map<String,String>> requests,
            List<Map<String,String>> observations, Map<String,String> priceEvidence) {
        var cycle = b.cycle();
        var assets = new TreeMap<String,List<Map<String,String>>>();
        for (var a : b.assets()) assets.computeIfAbsent(a.get("asset"), _ -> new ArrayList<>()).add(a);
        var assetTotals = new TreeMap<String,Object>();
        for (var entry : assets.entrySet()) assetTotals.put(entry.getKey(), aggregate(entry.getValue(), "qty"));
        BigDecimal cash = sum(assets.getOrDefault("USDT", List.of()), "qty");
        BigDecimal quantity = sum(b.shares(), "qty");
        String symbol = cycle.get("symbol");
        Db.require(symbol.endsWith("USDT"), "This valuation slice needs an explicit USDT quote");
        String base = symbol.substring(0, symbol.length()-4);
        BigDecimal attributedBase = sum(assets.getOrDefault(base, List.of()), "qty");
        if (quantity == null || attributedBase == null) quantity = null;
        else Db.require(quantity.compareTo(attributedBase) == 0, "Share quantity and actual attribution disagree");
        BigDecimal economicCost = sum(b.shares(), "economic_cost");
        BigDecimal marketValue = quantity == null ? null : quantity.signum() == 0 ? BigDecimal.ZERO :
                price == null ? null : quantity.multiply(price);
        BigDecimal unrealized = marketValue == null || economicCost == null ? null : marketValue.subtract(economicCost);
        BigDecimal liability = decimal(cycle.get("liability"));
        BigDecimal equity = cash == null || marketValue == null || liability == null ? null : cash.add(marketValue).subtract(liability);
        Set<String> logicalBuys = new TreeSet<>();
        boolean quantityKnown = true;
        for (var share : b.shares()) {
            BigDecimal q = decimal(share.get("qty"));
            if (q == null) quantityKnown = false;
            else if (q.signum() > 0) logicalBuys.add(share.get("logical_buy"));
        }
        long buys = 0, sells = 0, unknownRequests = 0;
        for (var r : requests) if ("t".equals(r.get("unresolved"))) {
            if (r.get("order_id") == null) unknownRequests++;
            else if ("BUY".equals(r.get("side"))) buys++;
            else sells++;
        }
        var frozenReserve = new TreeMap<String,Object>();
        for (var r : b.reservations()) frozenReserve.put(r.get("id"), fields(
                "asset", r.get("asset"), "amount", r.get("remaining"),
                "knowledge", r.get("remaining") == null ? "UNKNOWN" : "KNOWN",
                "request", r.get("request_id"), "evidence", r.get("evidence")));

        var nav = fields("units", cycle.get("units"), "equityKnownSubtotal", text(equity),
                "lastTrustedHigh", Rat.of(cycle.get("high_num"), cycle.get("high_den")).value(),
                "lastTrustedMaxDrawdown", Rat.of(cycle.get("dd_num"), cycle.get("dd_den")).value());
        BigDecimal units = decimal(cycle.get("units"));
        Rat high = Rat.of(cycle.get("high_num"), cycle.get("high_den"));
        Rat oldDrawdown = Rat.of(cycle.get("dd_num"), cycle.get("dd_den"));
        if (started == null) nav.put("status", "NOT_APPLICABLE_NOT_STARTED");
        else if (equity == null || !b.impacts().isEmpty() || assets.keySet().stream().anyMatch(x -> !x.equals("USDT") && !x.equals(base)))
            nav.put("status", "UNKNOWN_CURRENT_KEEP_TRUSTED_ANCHORS");
        else if (units.signum() <= 0 || high.n.signum() <= 0) nav.put("status", "NO_CURRENT_RATIO_KEEP_TRUSTED_ANCHORS");
        else {
            Rat value = Rat.of(equity).divide(Rat.of(units));
            Rat newHigh = high.max(value);
            Rat drawdown = newHigh.subtract(value).divide(newHigh).max(Rat.ZERO);
            nav.put("status", "KNOWN");
            nav.put("equity", text(equity));
            nav.put("value", value.value());
            nav.put("return", value.subtract(Rat.ONE).value());
            nav.put("high", newHigh.value());
            nav.put("drawdown", drawdown.value());
            nav.put("maxDrawdown", oldDrawdown.max(drawdown).value());
        }
        return fields(
                "identity", fields("snapshot", snapshot, "scope", cycle.get("scope"),
                        "account", cycle.get("account"), "symbol", cycle.get("symbol"),
                        "environment", "LOCAL_SYNTHETIC", "entryOperation", cycle.get("entry_op"), "finalOperation", operation),
                "time", fields("createdUs", cycle.get("created_us"), "startedUs", cycle.get("started_us"),
                        "enteredUs", cycle.get("entered_us"), "endedUs", Long.toString(cutoff),
                        "durationUs", started == null ? null : Long.toString(cutoff-started),
                        "durationStatus", started == null ? "NOT_APPLICABLE" : "KNOWN"),
                "capital", fields("initialCapital", cycle.get("initial_capital"), "assets", assetTotals,
                        "cashCapital", cycle.get("cash_capital"), "cashProfit", cycle.get("cash_profit"),
                        "liabilityRecorded", cycle.get("liability"),
                        "flowSummary", cycle.getOrDefault("flow_summary", "NOT_MODELLED_IN_THIS_SLICE"),
                        "flowEvidence", cycle.getOrDefault("flow_evidence", "NOT_MODELLED_IN_THIS_SLICE"),
                        "sourceRefs", b.sources().stream().map(x -> x.get("id")).toList()),
                "realized", fields("completeProfit", cycle.get("bnb_value") == null ? null : cycle.get("realized_profit"),
                        "knownSubtotal", cycle.get("realized_subtotal"), "cashProfit", cycle.get("cash_profit"),
                        "status", cycle.get("bnb_value") == null || cycle.get("realized_profit") == null ? "PARTIAL" : "KNOWN"),
                "remaining", fields("logicalBuyCount", quantityKnown ? logicalBuys.size() : null,
                        "knownLogicalBuyCount", logicalBuys.size(), "quantity", aggregate(b.shares(), "qty"),
                        "cashCost", aggregate(b.shares(), "cash_cost"), "economicCost", aggregate(b.shares(), "economic_cost")),
                "valuation", fields("price", text(price), "marketValue", text(marketValue), "unrealized", text(unrealized),
                        "priceEvidence", priceEvidence,
                        "meaning", "valuation before handover; no sale or future sale fee"),
                "outstanding", fields("knownBuyOrders", buys, "knownSellOrders", sells, "unknownRequests", unknownRequests,
                        "reservationsAtCutoff", frozenReserve, "impactRefs", b.impacts().stream().map(x -> x.get("id")).toList()),
                "nav", nav,
                "bnb", fields("originalFeeQuantity", cycle.get("bnb_qty"), "historicalFeeValue", cycle.get("bnb_value"),
                        "historicalValueStatus", cycle.get("bnb_value") == null ? "UNKNOWN" : "KNOWN"),
                "accountReference", observations,
                "completeness", fields("localMembers", "PROTECTED_COMPLETE_FOR_SLICE", "remoteComplete", false,
                        "appliedRoots", b.applied().stream().map(x -> x.get("root")).toList(),
                        "impactRefs", b.impacts().stream().map(x -> x.get("id")).toList(),
                        "scope", "synthetic aggregates and source evidence; no production economics replay"));
    }

    /** A narrow existing-root consumer, not a replacement for the complete PF-03 closure. */
    public static BigDecimal applyTarget(Connection c, String root, long revision, BigDecimal target,
            long expectedCycleRevision) throws SQLException {
        var original = Db.one(c, "SELECT * FROM p_applied WHERE root=?", root);
        String scope = original.get("origin_scope");
        lockScope(c, scope);
        lockCapital(c, scope);
        var cycle = Db.one(c, "SELECT * FROM p_cycle WHERE scope=?", scope);
        Db.require(Long.parseLong(cycle.get("revision")) == expectedCycleRevision,
                "Stale economic preparation: reread current attribution");
        var applied = Db.one(c, "SELECT * FROM p_applied WHERE root=?", root);
        var asset = Db.one(c, "SELECT * FROM p_asset WHERE id=?", applied.get("asset_id"));
        Db.require("ENDED".equals(cycle.get("state")) && "PUBLIC".equals(asset.get("owner")),
                "This consumer supports only the ended root's actual public attribution");
        long oldRevision = Long.parseLong(applied.get("revision"));
        if (revision < oldRevision) return BigDecimal.ZERO; // An ancestor cannot overwrite the successor.
        BigDecimal previous = decimal(applied.get("target"));
        if (revision == oldRevision) {
            Db.require(previous.compareTo(target) == 0, "Same root revision conflicts");
            return BigDecimal.ZERO;
        }
        Db.require(asset.get("qty") != null, "Unknown asset quantity remains restricted");
        BigDecimal delta = target.subtract(previous);
        Db.execute(c, "UPDATE p_asset SET qty=qty+? WHERE id=?", delta, asset.get("id"));
        Db.execute(c, "UPDATE p_applied SET revision=?,target=? WHERE root=?", revision, target, root);
        // Source classification is a separate retained impact, never silently authorised by this toy consumer.
        Db.execute(c, "INSERT INTO p_impact VALUES (?,?, 'PUBLIC',?,'late root delta: source/consumption review required') ON CONFLICT(id) DO NOTHING",
                "late:" + root, scope, asset.get("asset"));
        return delta;
    }

    private static BigDecimal decimal(String x) { return x == null ? null : new BigDecimal(x); }
    private static String text(BigDecimal x) { return x == null ? null : x.stripTrailingZeros().toPlainString(); }
    private static BigDecimal sum(List<Map<String,String>> rows, String field) {
        BigDecimal result = BigDecimal.ZERO;
        for (var row : rows) {
            if (row.get(field) == null) return null;
            result = result.add(decimal(row.get(field)));
        }
        return result;
    }
    private static Map<String,Object> aggregate(List<Map<String,String>> rows, String field) {
        BigDecimal total = sum(rows, field), known = BigDecimal.ZERO;
        for (var row : rows) if (row.get(field) != null) known = known.add(decimal(row.get(field)));
        return fields("value", text(total), "knownSubtotal", text(known), "status", total == null ? "PARTIAL" : "KNOWN");
    }
    private static Map<String,Object> fields(Object... values) {
        var result = new LinkedHashMap<String,Object>();
        for (int i = 0; i < values.length; i += 2) result.put((String)values[i], values[i+1]);
        return result;
    }
    private record Rat(BigInteger n, BigInteger d) implements Comparable<Rat> {
        static final Rat ZERO = new Rat(BigInteger.ZERO, BigInteger.ONE), ONE = new Rat(BigInteger.ONE, BigInteger.ONE);
        Rat {
            if (d.signum() == 0) throw new IllegalArgumentException("Zero denominator");
            if (d.signum() < 0) { n=n.negate(); d=d.negate(); }
            BigInteger gcd=n.gcd(d); n=n.divide(gcd); d=d.divide(gcd);
        }
        static Rat of(BigDecimal x) {
            return x.scale() < 0 ? new Rat(x.unscaledValue().multiply(BigInteger.TEN.pow(-x.scale())), BigInteger.ONE)
                    : new Rat(x.unscaledValue(), BigInteger.TEN.pow(x.scale()));
        }
        static Rat of(String n, String d) { return of(new BigDecimal(n)).divide(of(new BigDecimal(d))); }
        Rat subtract(Rat r) { return new Rat(n.multiply(r.d).subtract(r.n.multiply(d)),d.multiply(r.d)); }
        Rat divide(Rat r) { return new Rat(n.multiply(r.d),d.multiply(r.n)); }
        Rat max(Rat r) { return compareTo(r) >= 0 ? this : r; }
        public int compareTo(Rat r) { return n.multiply(r.d).compareTo(r.n.multiply(d)); }
        Map<String,Object> value() { return fields("numerator",n.toString(),"denominator",d.toString()); }
    }
}
