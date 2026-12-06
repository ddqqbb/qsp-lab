import java.math.BigInteger;
import java.util.Locale;

/** PF-27 synthetic arithmetic only: no fee-source or real-platform assertion. */
public final class FeeBoundsProbe {
    private static final BigInteger ZERO = BigInteger.ZERO, ONE = BigInteger.ONE;
    static long oracleAllocations, oracleRoundEvaluations, formulaCalls;
    static int maxBits;
    static volatile int sink;

    record Q(BigInteger n, BigInteger d) implements Comparable<Q> {
        Q {
            if (d.signum() == 0) throw new IllegalArgumentException("zero denominator");
            if (d.signum() < 0) { n = n.negate(); d = d.negate(); }
            BigInteger g = n.gcd(d); n = n.divide(g); d = d.divide(g);
            maxBits = Math.max(maxBits, Math.max(n.abs().bitLength(), d.bitLength()));
        }
        Q(long n) { this(BigInteger.valueOf(n), ONE); }
        static Q of(long n, long d) { return new Q(BigInteger.valueOf(n), BigInteger.valueOf(d)); }
        Q add(Q b) { return new Q(n.multiply(b.d).add(b.n.multiply(d)), d.multiply(b.d)); }
        Q sub(Q b) { return add(new Q(b.n.negate(), b.d)); }
        Q mul(Q b) { return new Q(n.multiply(b.n), d.multiply(b.d)); }
        Q div(Q b) { return new Q(n.multiply(b.d), d.multiply(b.n)); }
        BigInteger floor() {
            BigInteger[] a = n.divideAndRemainder(d);
            return a[1].signum() < 0 ? a[0].subtract(ONE) : a[0];
        }
        BigInteger ceil() { return new Q(n.negate(), d).floor().negate(); }
        public int compareTo(Q b) { return n.multiply(b.d).compareTo(b.n.multiply(d)); }
        public String toString() { return d.equals(ONE) ? n.toString() : n + "/" + d; }
    }

    static Q rounded(Q amount, Q unit) {
        require(amount.n.signum() >= 0 && unit.n.signum() > 0, "round domain");
        return unit.mul(new Q(amount.div(unit).ceil(), ONE));
    }
    // This is PF-27's already-present sharper bound, with the zero cases explicit.
    static Q continuousBound(Q a, int k, Q h) {
        formulaCalls++;
        require(a.n.signum() >= 0 && k >= 0 && h.n.signum() > 0, "bound domain");
        if (a.n.signum() == 0 || k == 0) return new Q(0);
        return h.mul(new Q(a.div(h).ceil().add(BigInteger.valueOf(k - 1L)), ONE));
    }
    // EXTRA ASSUMPTION: unrounded fees are multiples of delta, h = m*delta.
    // This unit is a fee input unit, never an inferred order LOT/quantity step.
    static Q latticeBound(Q a, int k, Q delta, int m) {
        formulaCalls++;
        require(a.n.signum() >= 0 && k >= 0 && delta.n.signum() > 0 && m > 0, "lattice domain");
        BigInteger n = a.div(delta).floor();
        BigInteger p = n.min(BigInteger.valueOf(k));
        if (p.signum() == 0) return new Q(0);
        BigInteger units = p.add(n.subtract(p).divide(BigInteger.valueOf(m)));
        return delta.mul(new Q(BigInteger.valueOf(m).multiply(units), ONE));
    }
    // Each fill rounds exactly one of the mutually exclusive assets, and their
    // combined unrounded USDT-valued fee is proved <= A. Extra concurrent fees
    // and conversion/valuation uncertainty require their own evidence.
    static Q mixedSharedBound(Q a, int k, Q hu, Q hb) {
        formulaCalls++;
        require(a.n.signum() >= 0 && k >= 0 && hu.n.signum() > 0 && hb.n.signum() > 0, "mixed domain");
        if (a.n.signum() == 0 || k == 0) return new Q(0);
        return a.add((hu.compareTo(hb) >= 0 ? hu : hb).mul(new Q(k)));
    }

    // Independent finite oracle: integer buckets are counted by incrementing,
    // rather than calling the formula or its division/ceil helpers.
    static int bucketCount(int atoms, int atomsPerUnit) {
        oracleRoundEvaluations++;
        int count = 0, covered = 0;
        while (covered < atoms) { covered += atomsPerUnit; count++; }
        return count;
    }
    static int enumerateSingle(int remaining, int slots, int m, int sum) {
        if (slots == 0) { oracleAllocations++; return sum; }
        int best = 0;
        for (int x = 0; x <= remaining; x++)
            best = Math.max(best, enumerateSingle(remaining - x, slots - 1, m,
                    sum + bucketCount(x, m)));
        return best;
    }
    static void require(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    static void eq(Q a, Q b, String why) { require(a.compareTo(b) == 0, why + ": " + a + " != " + b); }
    static void row(String id, String fields) { System.out.println("FEE\t" + id + "\t" + fields); }

    static void uniformProofWitnesses() {
        int cases = 0;
        for (int denominator : new int[]{1, 3, 10, 97})
            for (int numerator : new int[]{0, 1, 7, 10, 29})
                for (int k = 0; k <= 5; k++)
                    for (Q h : new Q[]{Q.of(1, 10), new Q(1), Q.of(7, 3)}) {
                        Q a = Q.of(numerator, denominator);
                        Q bound = continuousBound(a, k, h), observed = new Q(0);
                        if (a.n.signum() != 0 && k != 0) {
                            Q previousGrid = h.mul(new Q(a.div(h).ceil().subtract(ONE), ONE));
                            Q epsilon = a.sub(previousGrid).div(new Q(2L * k));
                            Q remainder = a;
                            for (int i = 1; i < k; i++) {
                                require(epsilon.n.signum() > 0, "positive witness");
                                observed = observed.add(rounded(epsilon, h));
                                remainder = remainder.sub(epsilon);
                            }
                            observed = observed.add(rounded(remainder, h));
                        }
                        eq(observed, bound, "continuous upper bound is attained");
                        require(bound.compareTo(a.add(h.mul(new Q(k)))) <= 0, "loose bound order");
                        cases++;
                    }
        row("uniform-tight-witness", "PASS\tcases=" + cases + ";A=0-or-K=0=>0;positive-bound-already-tight");
    }
    static void latticeOracle() {
        int cases = 0, strict = 0;
        for (int n = 0; n <= 12; n++) for (int k = 0; k <= 4; k++) for (int m = 1; m <= 8; m++) {
            int actualUnits = enumerateSingle(n, k, m, 0);
            Q expected = new Q((long) actualUnits * m);
            Q derived = latticeBound(new Q(n), k, new Q(1), m);
            eq(derived, expected, "lattice exhaustive N=" + n + ",K=" + k + ",m=" + m);
            Q continuous = continuousBound(new Q(n), k, new Q(m));
            require(derived.compareTo(continuous) <= 0, "lattice not tighter");
            if (derived.compareTo(continuous) < 0) strict++;
            cases++;
        }
        row("lattice-oracle", "PASS\tcases=" + cases + ";strictly-tighter=" + strict
                + ";all-splits-at-most-K-enumerated=true");
        // Fee-lattice restriction is material: N=1, K=4, h=10 yields 10, not 40.
        eq(latticeBound(new Q(1), 4, new Q(1), 10), new Q(10), "granularity witness");
        eq(continuousBound(new Q(1), 4, new Q(10)), new Q(40), "continuous witness");
        row("additional-evidence-required", "PASS\tA=1,K=4,h=10,delta=1;lattice=10;continuous=40");
    }
    static void mixedOracle() {
        // Amount unit .01, A=7, two fills, valuation units 1 and .7.
        int total = 700;
        int[] units = {100, 70};
        int actualMax = 0;
        long before = oracleAllocations;
        for (int x = 0; x <= total; x++) for (int y = 0; y <= total - x; y++)
            for (int u : units) for (int v : units) {
                int actual = bucketCount(x, u) * u + bucketCount(y, v) * v;
                actualMax = Math.max(actualMax, actual);
                oracleAllocations++;
            }
        Q a = new Q(7), hu = new Q(1), hb = Q.of(7, 10);
        Q shared = mixedSharedBound(a, 2, hu, hb);
        Q pureMax = continuousBound(a, 2, hu);
        Q other = continuousBound(a, 2, hb);
        if (other.compareTo(pureMax) > 0) pureMax = other;
        Q witness = rounded(Q.of(201, 100), hu).add(rounded(Q.of(499, 100), hb));
        eq(witness, Q.of(actualMax, 100), "mixed exhaustive maximum");
        eq(witness, Q.of(43, 5), "mixed witness = 8.6");
        require(witness.compareTo(pureMax) > 0, "unsafe max-pure shortcut must be detected");
        require(witness.compareTo(shared) <= 0, "shared count bound");
        row("mixed-counterexample", "DETECTED\tA=7,K=2,Hu=1,Hb=0.7;x=2.01/4.99;actual=8.6;max-pure=8;shared=9"
                + ";oracle-allocations=" + (oracleAllocations - before));
        // Missing K permits arbitrarily many positive epsilon fees under the same A.
        Q smallA = new Q(1), unit = new Q(1);
        eq(rounded(Q.of(1, 100), unit).mul(new Q(100)), new Q(100), "unbounded-K witness");
        require(new Q(100).compareTo(smallA) > 0, "not implied by total A");
        row("missing-K", "PASS\tno-other-cap=>UNKNOWN;A=1,h=1,100-positive-parts=>100;zero-A=>0");
    }
    static void arithmeticBench() {
        // All calls and warmup are disclosed; no result is used to hide proof work.
        int warm = 200, measured = 1000;
        BigInteger large = BigInteger.TEN.pow(1000).add(BigInteger.valueOf(7));
        Q a = new Q(large, BigInteger.valueOf(97)), delta = Q.of(1, 10000);
        for (int i = 0; i < warm; i++) sink ^= latticeBound(a, 4096, delta, 100).n.hashCode();
        long start = System.nanoTime();
        for (int i = 0; i < measured; i++) sink ^= latticeBound(a, 4096, delta, 100).n.hashCode();
        long ns = System.nanoTime() - start;
        row("big-integer-bench", "PASS\twarmup=" + warm + ";calls=" + measured + ";elapsed-ns=" + ns
                + ";input-decimal-digits=1001;max-rational-bits=" + maxBits + ";formula=constant-in-K");
    }
    public static void main(String[] args) {
        Locale.setDefault(Locale.ROOT);
        long start = System.nanoTime();
        uniformProofWitnesses(); latticeOracle(); mixedOracle(); arithmeticBench();
        row("totals", "PASS\toracle-allocations=" + oracleAllocations + ";oracle-round-evaluations="
                + oracleRoundEvaluations + ";formula-calls=" + formulaCalls + ";elapsed-ns=" + (System.nanoTime() - start));
    }
}
