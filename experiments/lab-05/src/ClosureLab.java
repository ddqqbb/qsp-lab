import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** LAB-05: exact arithmetic only; no assets, orders, database, or authorization writes. */
public final class ClosureLab {
    static Metrics meter;
    static long assertions;
    static volatile Object sink;
    static final class Metrics {
        long arithmetic, divisions, gcds, rows;
        int numeratorBits, denominatorBits, rawBits;
        void observe(BigInteger n, BigInteger d) {
            numeratorBits = Math.max(numeratorBits, n.abs().bitLength());
            denominatorBits = Math.max(denominatorBits, d.bitLength());
        }
    }
    // Canonical after EVERY operation, including the sequential baseline.
    record R(BigInteger n, BigInteger d) implements Comparable<R> {
        static final R ZERO = of(0), ONE = of(1);
        R {
            if (d.signum() == 0) throw new ArithmeticException("zero denominator");
            if (d.signum() < 0) { n = n.negate(); d = d.negate(); }
            if (meter != null) {
                meter.rawBits = Math.max(meter.rawBits, Math.max(n.abs().bitLength(), d.bitLength()));
                meter.gcds++;
            }
            BigInteger g = n.gcd(d); n = n.divide(g); d = d.divide(g);
            if (meter != null) meter.observe(n, d);
        }
        static R of(long x) { return new R(BigInteger.valueOf(x), BigInteger.ONE); }
        static R parse(String x) {
            String[] p = x.split("/");
            return new R(new BigInteger(p[0]), p.length == 1 ? BigInteger.ONE : new BigInteger(p[1]));
        }
        R add(R b) { count(false); return new R(n.multiply(b.d).add(b.n.multiply(d)), d.multiply(b.d)); }
        R sub(R b) { count(false); return new R(n.multiply(b.d).subtract(b.n.multiply(d)), d.multiply(b.d)); }
        R mul(R b) { count(false); return new R(n.multiply(b.n), d.multiply(b.d)); }
        R div(R b) { count(true); return new R(n.multiply(b.d), d.multiply(b.n)); }
        static void count(boolean div) { if (meter != null) { meter.arithmetic++; if (div) meter.divisions++; } }
        public int compareTo(R b) { return n.multiply(b.d).compareTo(b.n.multiply(d)); }
        public String toString() { return d.equals(BigInteger.ONE) ? n.toString() : n + "/" + d; }
    }
    record Basis(R q, R cash, R econ) {}
    record Fill(String id, R d, R net, R sellValue) {}
    record Row(String id, R cash, R econ, R principal, R profit, R realized) {}
    record Result(List<Row> rows, Basis remainder) {}
    // Locally produced exact result bound to immutable inputs. Production must additionally bind
    // source/ownership revisions and recheck them in T-ECON; this is not that transaction contract.
    record Snapshot(Basis basis, List<Fill> fills, Result target) {
        Snapshot { fills = List.copyOf(fills); }
    }
    record Fixture(String id, Basis oldBasis, Basis newBasis, List<Fill> fills,
                   Result expectedOld, Result expectedNew) {}
    // A synthetic attestation, NOT a real source verifier. Fail closed outside its domain.
    record Proof(boolean completeMembers, boolean stableAllocation, boolean noPostStartInflow) {}
    static final Proof PROVEN = new Proof(true, true, true);
    static final class Pending extends RuntimeException { Pending(String why) { super(why); } }
    static void require(boolean yes, String why) { if (!yes) throw new Pending(why); }
    static void check(boolean yes, String why) { assertions++; if (!yes) throw new AssertionError(why); }
    static void equal(Object a, Object b, String why) { check(a.equals(b), why + " actual=" + a + " expected=" + b); }
    static void valid(Basis b, Proof p) {
        require(p.completeMembers && p.stableAllocation && p.noPostStartInflow, "unproved share domain");
        require(b.q.compareTo(R.ZERO) > 0 && b.cash.compareTo(R.ZERO) >= 0 && b.econ.compareTo(R.ZERO) >= 0,
                "normal basis unavailable");
    }
    static R consume(R q, Fill f) {
        require(f.d.compareTo(R.ZERO) > 0 && f.d.compareTo(q) <= 0, "actual deficit/invalid consumption");
        require(f.net.compareTo(R.ZERO) >= 0 && f.sellValue.compareTo(R.ZERO) >= 0, "abnormal fee/net domain");
        return q.sub(f.d);
    }
    static Row settle(Fill f, R cash, R econ) {
        if (meter != null) meter.rows++;
        R principal = f.net.compareTo(cash) < 0 ? f.net : cash;
        // PF-24 is per actual fill/allocation, not order-netted and not linear in C.
        return new Row(f.id, cash, econ, principal, f.net.sub(principal), f.net.sub(econ).sub(f.sellValue));
    }
    static Result sequential(Basis b, List<Fill> fs, Proof p) {
        valid(b, p);
        R q = b.q, cash = b.cash, econ = b.econ;
        List<Row> out = new ArrayList<>(fs.size());
        for (Fill f : fs) {
            R after = consume(q, f);
            R weight = f.d.div(q);
            R c = after.equals(R.ZERO) ? cash : cash.mul(weight);
            R e = after.equals(R.ZERO) ? econ : econ.mul(weight);
            out.add(settle(f, c, e));
            cash = cash.sub(c); econ = econ.sub(e); q = after;
        }
        return new Result(List.copyOf(out), new Basis(q, cash, econ));
    }
    static Result direct(Basis b, List<Fill> fs, Proof p) {
        valid(b, p);
        R cashDensity = b.cash.div(b.q), econDensity = b.econ.div(b.q), q = b.q;
        List<Row> out = new ArrayList<>(fs.size());
        for (Fill f : fs) {
            q = consume(q, f); // Preserve all actual-prefix/domain checks, even in the fast path.
            out.add(settle(f, cashDensity.mul(f.d), econDensity.mul(f.d)));
        }
        return new Result(List.copyOf(out), new Basis(q, cashDensity.mul(q), econDensity.mul(q)));
    }
    // Requires the exact same immutable fill/member set and a complete trusted old result.
    // Produces targets, not negative fee items or database mutations.
    static Result costDelta(Snapshot snapshot, Basis after, List<Fill> fs, Proof p) {
        Basis before = snapshot.basis; Result old = snapshot.target;
        valid(after, p);
        require(fs.equals(snapshot.fills), "changed actual fill content is not a pure cost correction");
        require(before.q.equals(after.q), "quantity correction needs new targets");
        require(old.rows.size() == fs.size(), "incomplete prior targets");
        R dc = after.cash.sub(before.cash).div(before.q);
        R de = after.econ.sub(before.econ).div(before.q);
        boolean cashChanged = !dc.equals(R.ZERO), econChanged = !de.equals(R.ZERO);
        List<Row> out = new ArrayList<>(fs.size()); R q = before.q;
        for (int i = 0; i < fs.size(); i++) {
            Fill f = fs.get(i); Row r = old.rows.get(i);
            require(f.id.equals(r.id), "stable child mismatch");
            q = consume(q, f);
            R c = cashChanged ? r.cash.add(dc.mul(f.d)) : r.cash;
            R e = econChanged ? r.econ.add(de.mul(f.d)) : r.econ;
            R principal = cashChanged ? (f.net.compareTo(c) < 0 ? f.net : c) : r.principal;
            R profit = cashChanged ? f.net.sub(principal) : r.profit;
            R realized = econChanged ? f.net.sub(e).sub(f.sellValue) : r.realized;
            if (meter != null) meter.rows++;
            out.add(new Row(r.id, c, e, principal, profit, realized));
        }
        return new Result(List.copyOf(out), new Basis(q,
                cashChanged ? old.remainder.cash.add(dc.mul(q)) : old.remainder.cash,
                econChanged ? old.remainder.econ.add(de.mul(q)) : old.remainder.econ));
    }
    // Stronger baseline: recompute only the NECESSARY economic-cost closure for a pure value change.
    // Both variants reuse independently unchanged cash targets. Direct is still a fresh target,
    // whereas costDelta above adds a rational increment to a previously applied exact target.
    static Result econOnly(Snapshot snapshot, Basis after, List<Fill> fs, Proof p, boolean direct) {
        valid(after, p); Basis before = snapshot.basis; Result old = snapshot.target;
        require(fs.equals(snapshot.fills) && before.q.equals(after.q) && before.cash.equals(after.cash),
                "not an isolated pure economic value correction");
        require(old.rows.size() == fs.size(), "incomplete prior targets");
        R q = after.q, remaining = after.econ, density = direct ? after.econ.div(after.q) : null;
        List<Row> out = new ArrayList<>(fs.size());
        for (int i = 0; i < fs.size(); i++) {
            Fill f = fs.get(i); Row prior = old.rows.get(i); R nextQ = consume(q, f);
            R e = direct ? density.mul(f.d) : (nextQ.equals(R.ZERO) ? remaining : remaining.mul(f.d.div(q)));
            if (!direct) remaining = remaining.sub(e);
            if (meter != null) meter.rows++;
            out.add(new Row(f.id, prior.cash, e, prior.principal, prior.profit, f.net.sub(e).sub(f.sellValue)));
            q = nextQ;
        }
        return new Result(List.copyOf(out), new Basis(q, old.remainder.cash, direct ? density.mul(q) : remaining));
    }
    static List<Fixture> read(Path path) throws Exception {
        List<Fixture> out = new ArrayList<>();
        for (String line : Files.readAllLines(path)) {
            if (line.startsWith("#") || line.isBlank()) continue;
            String[] a = line.split("\t", -1); if (a.length != 12) throw new IllegalArgumentException(line);
            Basis old = new Basis(R.parse(a[1]), R.parse(a[2]), R.parse(a[3]));
            Basis next = new Basis(R.parse(a[4]), R.parse(a[5]), R.parse(a[6]));
            List<Fill> fs = new ArrayList<>();
            if (!a[7].equals("-")) for (String f : a[7].split("\\|")) {
                R[] x = ratios(f); fs.add(new Fill(a[0] + "/fill-" + fs.size(), x[0], x[1], x[2]));
            }
            out.add(new Fixture(a[0], old, next, List.copyOf(fs), expected(a[8], a[9], fs), expected(a[10], a[11], fs)));
        }
        return out;
    }
    static R[] ratios(String s) { return Arrays.stream(s.split(":")).map(R::parse).toArray(R[]::new); }
    static Result expected(String s, String rem, List<Fill> fs) {
        List<Row> rows = new ArrayList<>();
        if (!s.equals("-")) for (String v : s.split("\\|")) {
            R[] x = ratios(v); rows.add(new Row(fs.get(rows.size()).id, x[0], x[1], x[2], x[3], x[4]));
        }
        R[] r = ratios(rem); return new Result(List.copyOf(rows), new Basis(r[0], r[1], r[2]));
    }
    static void conservation(Basis b, List<Fill> fs, Result r) {
        R cash = r.remainder.cash, econ = r.remainder.econ, q = r.remainder.q;
        for (int i = 0; i < fs.size(); i++) {
            Row x = r.rows.get(i); q = q.add(fs.get(i).d); cash = cash.add(x.cash); econ = econ.add(x.econ);
            equal(x.principal.add(x.profit), fs.get(i).net, "classification conservation");
        }
        equal(new Basis(q, cash, econ), b, "quantity and dual-cost conservation");
    }
    static void fixtures(Path path) throws Exception {
        List<Fixture> tests = read(path); int incremental = 0, exits = 0;
        for (Fixture f : tests) {
            Result seqOld = sequential(f.oldBasis, f.fills, PROVEN), seqNew = sequential(f.newBasis, f.fills, PROVEN);
            equal(seqOld, f.expectedOld, f.id + " old sequential vs Python");
            equal(seqNew, f.expectedNew, f.id + " new sequential vs Python");
            equal(direct(f.oldBasis, f.fills, PROVEN), f.expectedOld, f.id + " old direct vs Python");
            equal(direct(f.newBasis, f.fills, PROVEN), f.expectedNew, f.id + " new direct vs Python");
            if (f.oldBasis.q.equals(f.newBasis.q)) {
                equal(costDelta(new Snapshot(f.oldBasis, f.fills, seqOld), f.newBasis, f.fills, PROVEN), f.expectedNew, f.id + " delta vs Python");
                incremental++;
                if (f.oldBasis.cash.equals(f.newBasis.cash)) {
                    equal(econOnly(new Snapshot(f.oldBasis, f.fills, seqOld), f.newBasis, f.fills, PROVEN, false), f.expectedNew, f.id + " necessary sequential");
                    equal(econOnly(new Snapshot(f.oldBasis, f.fills, seqOld), f.newBasis, f.fills, PROVEN, true), f.expectedNew, f.id + " necessary direct");
                }
            }
            conservation(f.newBasis, f.fills, seqNew);
            if (!f.id.startsWith("random_") && !f.id.equals("tiny_exact_revision")) {
                System.out.printf("FIXTURE\t%s\tnew=%s\tremainder=%s%n", f.id, seqNew.rows, seqNew.remainder);
            }
            exits += f.fills.size();
        }
        System.out.printf("CROSSCHECK\tcases=%d\texits=%d\tcost_delta_cases=%d\tPython_Fraction=PASS%n", tests.size(), exits, incremental);
    }
    static void pending(Runnable body, String why) {
        try { body.run(); throw new AssertionError("accepted " + why); }
        catch (Pending expected) { assertions++; System.out.printf("PENDING\t%s\treason=%s%n", why, expected.getMessage()); }
    }
    static void controls() {
        Basis b = new Basis(R.of(10), R.of(1000), R.of(1003));
        List<Fill> fs = List.of(new Fill("fill-A", R.of(4), R.of(440), R.ZERO), new Fill("fill-B", R.of(3), R.of(330), R.ZERO));
        Result orig = direct(b, fs, PROVEN);
        List<Fill> modified = List.of(new Fill("fill-A", R.of(5), R.of(440), R.ZERO), fs.get(1));
        Result next = direct(b, modified, PROVEN);
        equal(next.rows.get(1), orig.rows.get(1), "later fixed consumption numerical target unchanged");
        check(!next.remainder.equals(orig.remainder), "remaining targets changed");
        pending(() -> costDelta(new Snapshot(b, fs, orig), b, modified, PROVEN), "same_child_changed_consumption");
        List<Fill> changedNet = List.of(new Fill("fill-A", R.of(4), R.of(441), R.ZERO), fs.get(1));
        pending(() -> costDelta(new Snapshot(b, fs, orig), b, changedNet, PROVEN), "same_child_changed_net");
        List<Fill> changedValue = List.of(new Fill("fill-A", R.of(4), R.of(440), R.ONE), fs.get(1));
        pending(() -> costDelta(new Snapshot(b, fs, orig), b, changedValue, PROVEN), "same_child_changed_sell_value");
        System.out.println("CONTROL\texitA_consumption=4->5\texitB_cost=300_unchanged\tremainder_cash=300->200\tpredecessor_evidence_still_required=true");
        List<Fill> permuted = List.of(fs.get(1), fs.get(0));
        Result reverse = direct(b, permuted, PROVEN);
        equal(reverse.rows.get(0), orig.rows.get(1), "per-identity cost order invariant in proven isolated domain");
        equal(reverse.remainder, orig.remainder, "final remainder order invariant");
        // Cost revision at the min/max kink: blindly shifting all principal by dC is wrong.
        Basis c0 = new Basis(R.of(10), R.of(1000), R.of(1000)), c1 = new Basis(R.of(10), R.of(1050), R.of(1050));
        List<Fill> ks = List.of(new Fill("k1", R.of(5), R.of(550), R.ZERO), new Fill("k2", R.of(5), R.of(450), R.ZERO));
        Result r0 = direct(c0, ks, PROVEN), r1 = direct(c1, ks, PROVEN);
        R dp = r1.rows.get(0).principal.add(r1.rows.get(1).principal).sub(r0.rows.get(0).principal.add(r0.rows.get(1).principal));
        equal(dp, R.of(25), "principal delta not total cost delta50");
        System.out.println("CONTROL\tcost=1000->1050\tprincipal=950->975\tprofit=50->25\tasset_delta=0\tlinear_principal_mutant=+50_WRONG");
        Basis full = new Basis(R.ONE, R.of(1000), R.of(1000));
        Row n900 = direct(full, List.of(new Fill("same-fill", R.ONE, R.of(900), R.ZERO)), PROVEN).rows.getFirst();
        Row n1010 = direct(full, List.of(new Fill("same-fill", R.ONE, R.of(1010), R.ZERO)), PROVEN).rows.getFirst();
        equal(n1010.principal.sub(n900.principal), R.of(100), "N correction principal");
        equal(n1010.profit.sub(n900.profit), R.of(10), "N correction profit");
        equal(n1010.realized.sub(n900.realized), R.of(110), "N correction realized");
        Row fee10 = direct(full, List.of(new Fill("same-fill", R.ONE, R.of(1090), R.ZERO)), PROVEN).rows.getFirst();
        Row fee5 = direct(full, List.of(new Fill("same-fill", R.ONE, R.of(1095), R.ZERO)), PROVEN).rows.getFirst();
        equal(fee5.cash, fee10.cash, "fee correction never spends buy cost again");
        equal(fee5.principal.sub(fee10.principal), R.ZERO, "fee correction principal delta");
        equal(fee5.profit.sub(fee10.profit), R.of(5), "fee correction profit delta");
        equal(fee5.realized.sub(fee10.realized), R.of(5), "fee correction realized delta");
        Row sellValue = direct(full, List.of(new Fill("same-fill", R.ONE, R.of(1095), R.of(3))), PROVEN).rows.getFirst();
        equal(sellValue.principal, fee5.principal, "historical sell value no cash reclassification");
        equal(sellValue.realized.sub(fee5.realized), R.of(-3), "historical sell value only realized target");
        System.out.println("CONTROL\tN=900->1010\tdelta(principal,profit,R)=100,10,110\tfee10->5_delta=0,5,5\tsell_value0->3_R_delta=-3");
        pending(() -> direct(new Basis(R.of(6), b.cash, b.econ), fs, PROVEN), "Qnew_below_actual_consumption");
        pending(() -> direct(b, fs, new Proof(false, true, true)), "missing_member_prefix");
        pending(() -> direct(b, fs, new Proof(true, false, true)), "unproved_original_allocation");
        pending(() -> direct(b, fs, new Proof(true, true, false)), "post_start_inflow_barrier");
        // Mathematical counterexample OUTSIDE PF-14 normal share domain, not a new product permission.
        R oldExit = R.of(1000).mul(R.of(5)).div(R.of(10));
        R afterInflowExit = R.of(1000).sub(oldExit).add(R.of(1000)).mul(R.of(5)).div(R.of(10));
        equal(afterInflowExit, R.of(750), "inflow breaks constant density");
        System.out.println("COUNTEREXAMPLE\toutside_domain_inflow_after_exit\tsecond_cost=750\tunguarded_constant_density=500_WRONG\tPF14_new_arrival_is_separate_share");
    }
    static long measured(java.util.function.Supplier<Result> work) {
        long t = System.nanoTime(); sink = work.get(); return System.nanoTime() - t;
    }
    static void benchmark() {
        System.out.println("BENCH_HEADER\tmethod\tfills\tcorrections\tarithmetic\tdivisions\tgcds\trows\tnum_bits\tden_bits\traw_bits\tmedian_ms\tmin_ms\tmax_ms");
        final int n = 3000, corrections = 12;
        Basis initial = new Basis(R.of(n + 1), R.parse("100000000000000000000000003/100"), R.parse("100000000000000000000000303/100"));
        List<Fill> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) fs.add(new Fill("bench-fill-" + i, R.ONE, R.of(1_000_000), R.parse("3/100")));
        fs = List.copyOf(fs); final List<Fill> immutable = fs;
        Result initialResult = sequential(initial, fs, PROVEN);
        for (String method : List.of("sequential_full", "direct_full", "sequential_econ", "direct_econ", "econ_delta")) {
            java.util.function.Supplier<Result> work = () -> {
                Basis prior = initial; Result value = initialResult;
                for (int j = 1; j <= corrections; j++) {
                    Basis b = new Basis(initial.q, initial.cash, initial.econ.add(R.parse(j + "/7")));
                    value = switch (method) {
                        case "sequential_full" -> sequential(b, immutable, PROVEN);
                        case "direct_full" -> direct(b, immutable, PROVEN);
                        case "sequential_econ" -> econOnly(new Snapshot(prior, immutable, value), b, immutable, PROVEN, false);
                        case "direct_econ" -> econOnly(new Snapshot(prior, immutable, value), b, immutable, PROVEN, true);
                        default -> costDelta(new Snapshot(prior, immutable, value), b, immutable, PROVEN);
                    };
                    prior = b;
                }
                return value;
            };
            Result expected = sequential(new Basis(initial.q, initial.cash, initial.econ.add(R.parse(corrections + "/7"))), immutable, PROVEN);
            equal(work.get(), expected, "benchmark full final targets " + method);
            meter = new Metrics(); sink = work.get(); Metrics m = meter; meter = null;
            for (int j = 0; j < 2; j++) sink = work.get();
            long[] times = new long[5]; for (int j = 0; j < times.length; j++) times[j] = measured(work);
            Arrays.sort(times);
            System.out.printf(Locale.ROOT, "BENCH\t%s\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%.3f\t%.3f\t%.3f%n",
                    method, n, corrections, m.arithmetic, m.divisions, m.gcds, m.rows, m.numeratorBits, m.denominatorBits,
                    m.rawBits, times[2]/1e6, times[0]/1e6, times[4]/1e6);
        }
        // Canonical denominator bound on the actual cost targets, for both algorithms.
        BigInteger bound = initial.cash.d.multiply(initial.q.n);
        for (Row r : initialResult.rows) check(bound.mod(r.cash.d).signum() == 0, "cost denominator divides r*q");
        check(bound.mod(initialResult.remainder.cash.d).signum() == 0, "remainder denominator bound");
        System.out.printf("BOUND\tq_units=%d\tcost_denominator_bound=%s\tcanonical_sequential_and_direct=true%n", n+1, bound);
    }
    public static void main(String[] args) throws Exception {
        fixtures(Path.of(args.length == 0 ? "fixtures/lab-05/cases.tsv" : args[0]));
        controls(); benchmark();
        System.out.printf("PASS\tClosureLab\tassertions=%d\tpersistent_transaction_tested=false%n", assertions);
    }
}
