import java.math.BigInteger;
import java.util.*;

/** PF-10 / AC-06 synthetic occupancy comparison, not capital permission or DB proof.
 * A Cell is a proved disjoint portion of an original responsibility, NOT an amount
 * match. Partial overlap requires explicitly split, proved common cells. Fixture
 * proofs stand for missing real source/identity/partition evidence; booleans here
 * are not a production proof API. All arithmetic is exact integer smallest units.
 */
public final class OccupationProbe {
    public record Result(boolean known, BigInteger occupied, String why) {
        public Result {
            if (known != (occupied != null)) throw new IllegalArgumentException("knowledge/value mismatch");
        }
    }
    enum View { LOCAL_RESERVATION, EXTERNAL_LOCK, UNREFLECTED_BURDEN }
    record Origin(String account, String asset, String responsibility) {}
    record Cell(Origin origin, String component) {}
    record Fact(String id, View view, String projectionScope, BigInteger amount, boolean alreadyReflected) {}
    record Link(Cell cell, String originalResponsibilityProof) {}
    record Snapshot(String account, String asset, List<Fact> facts, Map<String, Link> links,
                    Set<String> capturedMembers, boolean completePartitionProof) {
        Snapshot { facts = List.copyOf(facts); links = Map.copyOf(links); capturedMembers = Set.copyOf(capturedMembers); }
    }
    record Calculation(Result result, BigInteger l, BigInteger r, BigInteger i, BigInteger d) {}
    record Atom(Cell cell, int unit) {}
    static final BigInteger ZERO = BigInteger.ZERO;
    static BigInteger amount(long n) { return BigInteger.valueOf(n); }
    static Cell cell(String request, String component) { return new Cell(new Origin("synthetic-account", "USDT", request), component); }
    static Fact fact(String id, View view, String scope, long n) { return new Fact(id, view, scope, amount(n), false); }
    static Snapshot snapshot(List<Fact> facts, Map<String, Link> links) {
        Set<String> members = new HashSet<>(); for (Fact f : facts) members.add(f.id);
        return new Snapshot("synthetic-account", "USDT", facts, links, members, true);
    }
    static void link(Map<String, Link> links, String fact, Cell cell) {
        links.put(fact, new Link(cell, "synthetic-same-original-and-disjoint-partition-proof"));
    }
    static Calculation unknown(String why) { return new Calculation(new Result(false, null, why), null, null, null, null); }
    static BigInteger sum(Map<Cell, BigInteger> amounts) {
        BigInteger n = ZERO; for (BigInteger a : amounts.values()) n = n.add(a); return n;
    }
    static Calculation calculate(Snapshot s) {
        if (!s.completePartitionProof) return unknown("UNKNOWN: responsibility partition or member coverage unproved");
        Set<String> members = new HashSet<>(); for (Fact f : s.facts) members.add(f.id);
        if (!members.equals(s.capturedMembers)) return unknown("STALE_INPUT: responsibility membership changed");
        Map<String, Fact> byId = new HashMap<>();
        EnumMap<View, Map<Cell, BigInteger>> groups = new EnumMap<>(View.class);
        for (View v : View.values()) groups.put(v, new HashMap<>());
        // One global quantity for each proved portion, regardless of projection.
        Map<Cell, BigInteger> amountByCell = new HashMap<>();
        for (Fact f : s.facts) {
            Link proof = s.links.get(f.id);
            if (proof == null || proof.originalResponsibilityProof.isBlank()) return unknown("UNKNOWN: missing original mapping " + f.id);
            if (!proof.cell.origin.account.equals(s.account) || !proof.cell.origin.asset.equals(s.asset))
                return unknown("CONFLICT: account/asset mismatch");
            if (f.amount == null || f.amount.signum() < 0) return unknown("UNKNOWN: invalid or missing responsibility amount");
            Fact previous = byId.putIfAbsent(f.id, f);
            if (previous != null && (previous.view != f.view || !previous.amount.equals(f.amount)
                    || previous.alreadyReflected != f.alreadyReflected)) return unknown("CONFLICT: duplicate stable fragment changed");
            // PUBLIC/run projections of the same fact are aliases, not new reservations.
            if (previous != null) continue;
            if (f.alreadyReflected && f.view != View.UNREFLECTED_BURDEN)
                return unknown("CONFLICT: reflected flag outside burden evidence");
            if (f.alreadyReflected) continue; // already in total assets: never charge it as D again
            BigInteger old = amountByCell.putIfAbsent(proof.cell, f.amount);
            if (old != null && !old.equals(f.amount))
                return unknown("UNKNOWN: partial overlap lacks a consistent proved split");
            groups.get(f.view).put(proof.cell, f.amount);
        }
        Map<Cell, BigInteger> locks = groups.get(View.EXTERNAL_LOCK), reserved = groups.get(View.LOCAL_RESERVATION);
        BigInteger l = sum(locks), r = sum(reserved), i = ZERO, d = ZERO;
        for (Map.Entry<Cell, BigInteger> entry : locks.entrySet())
            if (reserved.containsKey(entry.getKey())) i = i.add(entry.getValue());
        for (Map.Entry<Cell, BigInteger> entry : groups.get(View.UNREFLECTED_BURDEN).entrySet())
            if (!locks.containsKey(entry.getKey()) && !reserved.containsKey(entry.getKey())) d = d.add(entry.getValue());
        BigInteger occupied = l.add(r).subtract(i).add(d);
        return new Calculation(new Result(true, occupied, "EXPLAINED_OCCUPANCY: L=" + l + ",R=" + r + ",I=" + i + ",D=" + d), l, r, i, d);
    }
    // Independent small-units oracle. It enumerates actual identified responsibility
    // atoms and takes a set union, without calculating L/R/I/D or calling calculate.
    static BigInteger unionOracle(Snapshot s) {
        Set<Atom> occupied = new HashSet<>();
        for (Fact f : s.facts) {
            if (f.view == View.UNREFLECTED_BURDEN && f.alreadyReflected) continue;
            Cell cell = s.links.get(f.id).cell;
            for (int unit = 0; unit < f.amount.intValueExact(); unit++) occupied.add(new Atom(cell, unit));
        }
        return amount(occupied.size());
    }
    static Snapshot normalSnapshot() {
        List<Fact> facts = List.of(
                fact("reservation/shared", View.LOCAL_RESERVATION, "run-A", 300),
                fact("reservation/remaining", View.LOCAL_RESERVATION, "run-A", 400),
                fact("lock/known-order", View.EXTERNAL_LOCK, "PUBLIC", 300),
                fact("lock/independent-order", View.EXTERNAL_LOCK, "PUBLIC", 200),
                fact("fee/unreflected", View.UNREFLECTED_BURDEN, "run-B", 50));
        Map<String, Link> links = new HashMap<>();
        link(links, "reservation/shared", cell("request-A", "proved-shared-portion"));
        link(links, "reservation/remaining", cell("request-A", "local-only-portion"));
        link(links, "lock/known-order", cell("request-A", "proved-shared-portion"));
        link(links, "lock/independent-order", cell("external-independent-order", "whole"));
        link(links, "fee/unreflected", cell("independent-fee", "whole"));
        return snapshot(facts, links);
    }
    public static Result normalExample() { return calculate(normalSnapshot()).result; }
    public static Result pendingAcceptedExample() {
        Fact local = fact("accepted-not-H/reservation", View.LOCAL_RESERVATION, "run-A", 700);
        Map<String, Link> links = new HashMap<>(); link(links, local.id, cell("accepted-not-H", "whole"));
        return calculate(snapshot(List.of(local), links)).result;
    }
    static void check(boolean ok, String reason) { if (!ok) throw new AssertionError(reason); }
    static void row(String id, String detail) { System.out.println("OCCUPATION\t" + id + "\t" + detail); }
    static void fixedCases() {
        Snapshot normal = normalSnapshot(); Calculation c = calculate(normal);
        check(c.result.known && c.l.equals(amount(500)) && c.r.equals(amount(700)) && c.i.equals(amount(300))
                && c.d.equals(amount(50)) && c.result.occupied.equals(amount(950)), "fixed PF-10 amounts");
        check(c.result.occupied.equals(unionOracle(normal)), "normal union oracle");
        BigInteger headroom = amount(2000).subtract(c.result.occupied).max(ZERO);
        check(headroom.equals(amount(1050)), "resource upper bound");
        row("normal-known-order", "PASS;L=500;R=700;I=300;D=50;O=950;resource-upper-bound=1050;not-capital-permission");
        Result pending = pendingAcceptedExample();
        check(pending.known && pending.occupied.equals(amount(700)), "pending accepted must retain reservation");
        row("accepted-before-H", "PASS;RECONCILABLE_OCCUPANCY;external-orders=0;reservation-retained=700");
        List<Fact> projected = new ArrayList<>(normal.facts);
        Fact first = normal.facts.getFirst();
        projected.add(new Fact(first.id, first.view, "PUBLIC", first.amount, false));
        projected.add(new Fact(first.id, first.view, "run-A-mirror", first.amount, false));
        // A reported debt already covered by that same original lock/reservation is not D.
        projected.add(fact("covered-debt", View.UNREFLECTED_BURDEN, "PUBLIC", 300));
        projected.add(new Fact("reflected-fee", View.UNREFLECTED_BURDEN, "PUBLIC", amount(25), true));
        Map<String, Link> links = new HashMap<>(normal.links);
        link(links, "covered-debt", normal.links.get(first.id).cell);
        link(links, "reflected-fee", cell("old-fee", "already-in-assets"));
        Snapshot aliases = snapshot(projected, links);
        check(calculate(aliases).result.occupied.equals(amount(950)) && unionOracle(aliases).equals(amount(950)), "duplicate projection or fee double charge");
        row("one-original-reservation", "PASS;public/run-aliases-no-double-count;covered-debt-excluded;already-reflected-fee-excluded;O=950");
        links.remove("lock/known-order");
        Result missing = calculate(snapshot(normal.facts, links)).result;
        check(!missing.known && missing.occupied == null, "unknown mapping must not guess I");
        Map<String, Link> unsplitLinks = new HashMap<>(); Cell same = cell("one-original", "unsplit");
        link(unsplitLinks, "r", same); link(unsplitLinks, "l", same);
        Result unsplit = calculate(snapshot(List.of(fact("r", View.LOCAL_RESERVATION, "run", 700),
                fact("l", View.EXTERNAL_LOCK, "PUBLIC", 500)), unsplitLinks)).result;
        check(!unsplit.known, "same original alone does not prove overlap amount");
        List<Fact> changed = new ArrayList<>(normal.facts); changed.add(fact("new-member", View.LOCAL_RESERVATION, "run-B", 1));
        Map<String, Link> newLinks = new HashMap<>(normal.links); link(newLinks, "new-member", cell("new-request", "whole"));
        Result stale = calculate(new Snapshot(normal.account, normal.asset, changed, newLinks, normal.capturedMembers, true)).result;
        check(!stale.known && stale.why.startsWith("STALE_INPUT"), "new membership must invalidate");
        Result incomplete = calculate(new Snapshot(normal.account, normal.asset, normal.facts, normal.links, normal.capturedMembers, false)).result;
        check(!incomplete.known, "incomplete coverage");
        row("unknown-and-stale", "PASS;missing-mapping/unsplit-partial-overlap/incomplete-coverage=>UNKNOWN;new-member=>STALE_INPUT;no-zero-or-min-guess");
    }
    static void randomizedOracle() {
        Random random = new Random(0x6006L); long atoms = 0, fragments = 0;
        for (int trial = 0; trial < 200; trial++) {
            List<Fact> facts = new ArrayList<>(); Map<String, Link> links = new HashMap<>();
            for (int x = 0; x < 12; x++) {
                Cell cell = cell("original-" + (x / 3), "proved-disjoint-piece-" + x);
                long value = 1 + random.nextInt(8);
                for (View view : View.values()) if (random.nextBoolean()) {
                    String id = view + "/" + x;
                    boolean reflected = view == View.UNREFLECTED_BURDEN && random.nextInt(4) == 0;
                    Fact fact = new Fact(id, view, "run-" + random.nextInt(3), amount(value), reflected);
                    facts.add(fact); link(links, id, cell);
                    if (random.nextBoolean()) facts.add(new Fact(id, view, "PUBLIC", fact.amount, reflected));
                }
            }
            Snapshot s = snapshot(facts, links); Result actual = calculate(s).result;
            BigInteger expected = unionOracle(s);
            check(actual.known && actual.occupied.equals(expected), "union mismatch seed=24582,trial=" + trial);
            fragments += facts.size(); atoms += expected.longValueExact();
        }
        row("finite-unit-oracle", "PASS;seed=24582;cases=200;input-fragments-including-aliases=" + fragments
                + ";union-atoms=" + atoms + ";oracle=enumerated-set-union;exact-BigInteger-arithmetic");
    }
    public static void main(String[] args) { fixedCases(); randomizedOracle(); }
}
