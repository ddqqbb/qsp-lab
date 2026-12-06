import java.util.*;

/** PF-03/23/25 dependency membership probe only, not a production economic graph.
 * Native assets, cash classification and economic value have distinct keys.
 * The reverse index belongs to one immutable complete history snapshot. Reuse
 * after source/member/order changes requires rebuilding or verified maintenance;
 * the evidence flags here are fixture premises, not a production revision check.
 * No DB, transactions, funds eligibility/NAV/authorization closure is implemented.
 */
public final class DependencyProbe {
    enum C { BUY_Q, BUY_CASH, BUY_VALUE, INITIAL_Q, INITIAL_CC, INITIAL_CE,
        NATIVE_BUY_BASE, NATIVE_BUY_CASH, D, N, VSELL, NATIVE_SELL_BASE, NATIVE_SELL_CASH,
        COST_CC, COST_CE, REM_Q, REM_CC, REM_CE, PRINCIPAL, CASH_PROFIT, R }
    record Key(int buy, int fill, C component) {}
    record Node(Key key, List<Key> dependencies) {
        Node { dependencies = List.copyOf(dependencies); }
    }
    record Evidence(boolean memberListComplete, boolean businessOrderProven) {}
    record Result(String status, Set<Key> affected, long nodes, long edges, long work) {}
    static final class BudgetExceeded extends RuntimeException {}
    static final class Work {
        final long limit; long nodes, edges, used;
        Work(long limit) { if (limit < 0) throw new IllegalArgumentException(); this.limit = limit; }
        void charge() { if (used == limit) throw new BudgetExceeded(); used++; }
        void node() { charge(); nodes++; }
        void edge() { charge(); edges++; }
    }
    static final class Index {
        final List<Node> history;
        final Map<Key, List<Key>> users = new HashMap<>();
        final Set<Key> keys = new HashSet<>();
        final long buildNanos;
        long buildNodes, buildEdges;
        boolean predecessorComplete = true;
        Index(List<Node> history) {
            long start = System.nanoTime(); this.history = List.copyOf(history);
            for (Node node : history) {
                buildNodes++;
                if (!keys.add(node.key)) predecessorComplete = false;
                for (Key parent : node.dependencies) {
                    buildEdges++;
                    if (!keys.contains(parent) || parent.equals(node.key)) predecessorComplete = false;
                    users.computeIfAbsent(parent, ignored -> new ArrayList<>()).add(node.key);
                }
            }
            users.replaceAll((key, value) -> List.copyOf(value));
            buildNanos = System.nanoTime() - start;
        }
        Result closure(Key changed, Evidence evidence, long limit) {
            Work work = new Work(limit);
            if (!predecessorComplete || !evidence.memberListComplete || !evidence.businessOrderProven)
                return pending(work);
            if (!keys.contains(changed)) return pending(work);
            Set<Key> affected = new HashSet<>(); ArrayDeque<Key> queue = new ArrayDeque<>();
            affected.add(changed); queue.add(changed);
            try {
                while (!queue.isEmpty()) {
                    Key key = queue.remove(); work.node();
                    for (Key user : users.getOrDefault(key, List.of())) {
                        work.edge(); if (affected.add(user)) queue.add(user);
                    }
                }
                return new Result("COMPLETE", Set.copyOf(affected), work.nodes, work.edges, work.used);
            } catch (BudgetExceeded e) { return pending(work); }
        }
    }
    static Result pending(Work work) {
        // Never expose the discovered prefix as a complete closure or usable partial result.
        return new Result("PENDING", Set.of(), work.nodes, work.edges, work.used);
    }
    static Result fullScan(List<Node> history, Key changed) {
        // Independent algorithm: inspect EVERY original dependency in business topological order.
        // It never reads Index.users and does not terminate when an unrelated buy is encountered.
        Work work = new Work(Long.MAX_VALUE); Set<Key> affected = new HashSet<>();
        for (Node node : history) {
            work.node(); boolean hit = node.key.equals(changed);
            for (Key dependency : node.dependencies) { work.edge(); if (affected.contains(dependency)) hit = true; }
            if (hit) affected.add(node.key);
        }
        return new Result("COMPLETE", Set.copyOf(affected), work.nodes, work.edges, work.used);
    }
    static Key key(int buy, int fill, C c) { return new Key(buy, fill, c); }
    static void add(List<Node> h, int buy, int fill, C c, Key... parents) {
        h.add(new Node(key(buy, fill, c), List.of(parents)));
    }
    static List<Node> buildHistory(int buys, int fills) {
        List<Node> h = new ArrayList<>();
        for (int b = 0; b < buys; b++) {
            for (C c : List.of(C.BUY_Q, C.BUY_CASH, C.BUY_VALUE)) add(h, b, -1, c);
            add(h, b, -1, C.INITIAL_Q, key(b, -1, C.BUY_Q));
            add(h, b, -1, C.INITIAL_CC, key(b, -1, C.BUY_CASH));
            add(h, b, -1, C.INITIAL_CE, key(b, -1, C.BUY_CASH), key(b, -1, C.BUY_VALUE));
            add(h, b, -1, C.NATIVE_BUY_BASE, key(b, -1, C.BUY_Q));
            add(h, b, -1, C.NATIVE_BUY_CASH, key(b, -1, C.BUY_CASH));
            Key q = key(b, -1, C.INITIAL_Q), cc = key(b, -1, C.INITIAL_CC), ce = key(b, -1, C.INITIAL_CE);
            for (int f = 0; f < fills; f++) {
                for (C c : List.of(C.D, C.N, C.VSELL)) add(h, b, f, c);
                Key d = key(b, f, C.D), n = key(b, f, C.N), v = key(b, f, C.VSELL);
                add(h, b, f, C.NATIVE_SELL_BASE, d);
                add(h, b, f, C.NATIVE_SELL_CASH, n);
                add(h, b, f, C.COST_CC, q, cc, d);
                add(h, b, f, C.COST_CE, q, ce, d);
                add(h, b, f, C.REM_Q, q, d);
                add(h, b, f, C.REM_CC, cc, key(b, f, C.COST_CC));
                add(h, b, f, C.REM_CE, ce, key(b, f, C.COST_CE));
                add(h, b, f, C.PRINCIPAL, n, key(b, f, C.COST_CC));
                add(h, b, f, C.CASH_PROFIT, n, key(b, f, C.COST_CC));
                add(h, b, f, C.R, n, key(b, f, C.COST_CE), v);
                q = key(b, f, C.REM_Q); cc = key(b, f, C.REM_CC); ce = key(b, f, C.REM_CE);
            }
        }
        return List.copyOf(h);
    }
    static void check(boolean ok, String reason) { if (!ok) throw new AssertionError(reason); }
    static void row(String id, String details) { System.out.println("DEPENDENCY\t" + id + "\t" + details); }
    static final Evidence COMPLETE = new Evidence(true, true);
    static final Set<C> NATIVE_OR_CLASSIFICATION = Set.of(C.NATIVE_BUY_BASE, C.NATIVE_BUY_CASH,
            C.NATIVE_SELL_BASE, C.NATIVE_SELL_CASH, C.PRINCIPAL, C.CASH_PROFIT);

    static void typedEdges(Index index) {
        Result economic = index.closure(key(7, -1, C.BUY_VALUE), COMPLETE, 100_000);
        check(economic.status.equals("COMPLETE"), "economic closure");
        check(economic.affected.stream().noneMatch(k -> NATIVE_OR_CLASSIFICATION.contains(k.component)), "value touched cash/native");
        check(economic.affected.stream().allMatch(k -> k.buy == 7), "independent logicalBuy included");
        check(economic.affected.contains(key(7, 29, C.COST_CE)), "late successor missing");
        Result sell = index.closure(key(7, 11, C.VSELL), COMPLETE, 100_000);
        check(sell.affected.equals(Set.of(key(7, 11, C.VSELL), key(7, 11, C.R))), "sell value should affect only own R");
        Result quantity = index.closure(key(7, -1, C.BUY_Q), COMPLETE, 100_000);
        for (int f = 0; f < 30; f++) {
            check(quantity.affected.contains(key(7, f, C.COST_CC)), "Q missed cash cost");
            check(quantity.affected.contains(key(7, f, C.COST_CE)), "Q missed economic cost");
        }
        row("typed-closure", "PASS;economic-members=" + economic.affected.size() + ";nodes=" + economic.nodes
                + ";edges=" + economic.edges + ";sell-value-members=" + sell.affected.size()
                + ";quantity-members=" + quantity.affected.size() + ";unrelated-buys=0");
        // Same numeric input with new dependency evidence is still an affected membership.
        // This probe is deliberately NOT a numerical revaluation or revision-order engine.
        int previousValue = 3, newValue = 3;
        check(previousValue == newValue && !economic.affected.isEmpty(), "membership vs numeric change");
        row("same-value", "PASS;new-evidence-numeric-delta=0;affected-members=" + economic.affected.size()
                + ";membership-is-not-changed-value-set");
    }
    static void crossCheck(Index index) {
        long indexNodes = 0, indexEdges = 0, scanNodes = 0, scanEdges = 0, indexedNs = 0, scanNs = 0;
        int cases = 0;
        for (long seed : new long[]{0x5eedL, 0x2503L, 0x50125L}) {
            Random random = new Random(seed);
            for (int i = 0; i < 64; i++) {
                int buy = random.nextInt(100), fill = random.nextInt(30), type = random.nextInt(6);
                Key changed = switch (type) {
                    case 0 -> key(buy, -1, C.BUY_Q);
                    case 1 -> key(buy, -1, C.BUY_CASH);
                    case 2 -> key(buy, -1, C.BUY_VALUE);
                    case 3 -> key(buy, fill, C.D);
                    case 4 -> key(buy, fill, C.N);
                    default -> key(buy, fill, C.VSELL);
                };
                long started = System.nanoTime(); Result actual = index.closure(changed, COMPLETE, 100_000);
                indexedNs += System.nanoTime() - started;
                started = System.nanoTime(); Result oracle = fullScan(index.history, changed);
                scanNs += System.nanoTime() - started;
                check(actual.affected.equals(oracle.affected), "full-scan disagreement at seed=" + seed + ",case=" + i);
                indexNodes += actual.nodes; indexEdges += actual.edges; scanNodes += oracle.nodes; scanEdges += oracle.edges; cases++;
            }
        }
        row("oracle-comparison", "PASS;seeds=24301/9475/327973;cases=" + cases + ";index-nodes=" + indexNodes
                + ";index-edges=" + indexEdges + ";scan-nodes=" + scanNodes + ";scan-edges=" + scanEdges
                + ";index-query-ns=" + indexedNs + ";full-scan-ns=" + scanNs + ";warmup=0;build-cost-separate=true");
    }
    static void incompleteCases(Index index) {
        Key source = key(0, -1, C.BUY_Q);
        Result incomplete = index.closure(source, new Evidence(false, true), 100_000);
        Result order = index.closure(source, new Evidence(true, false), 100_000);
        Result limited = index.closure(source, COMPLETE, 10);
        List<Node> broken = new ArrayList<>(index.history);
        broken.removeIf(n -> n.key.equals(key(0, -1, C.INITIAL_Q)));
        Index bad = new Index(broken);
        Result missing = bad.closure(source, COMPLETE, 100_000);
        for (Result r : List.of(incomplete, order, limited, missing))
            check(r.status.equals("PENDING") && r.affected.isEmpty(), "partial closure escaped");
        check(limited.work == 10, "budget not accurately charged");
        row("incomplete", "PASS;list-incomplete/order-unproven/missing-predecessor/budget=>PENDING;published-members=0;budget-used=10");
        row("broken-index-build", "nodes=" + bad.buildNodes + ";edges=" + bad.buildEdges + ";elapsed-ns=" + bad.buildNanos);
    }
    static void orderCounterexample() {
        // Mathematical OUTSIDE-FASTPATH witness, not a lawful PF-14 same-share history:
        // after an accepted exit, new arrivals require a distinct share. When order
        // or allocation is unproved we cannot infer these facts belong to one chain.
        // Initial Q=2,C=2; incoming actual buy Q+=2,C+=6; exits F1:d=1,N=3 and F2:d=3,N=9.
        // Both arithmetically feasible orders end Q=C=0; their per-fill allocation differs.
        int aCost1 = 2 * 1 / 2, aCost2 = (2 - aCost1) + 6;
        int bCost1 = (2 + 6) * 1 / (2 + 2), bCost2 = 2 + 6 - bCost1;
        check(aCost1 == 1 && aCost2 == 7 && bCost1 == 2 && bCost2 == 6, "order witness costs");
        check((2 + 2 - 1 - 3) == 0 && (2 + 6 - aCost1 - aCost2) == 0
                && (2 + 6 - bCost1 - bCost2) == 0, "equal final remaining");
        int aPrincipal1 = Math.min(3, aCost1), bPrincipal1 = Math.min(3, bCost1);
        check(aPrincipal1 != bPrincipal1 && 3 - aPrincipal1 != 3 - bPrincipal1, "classification indistinguishable");
        row("unknown-order", "COUNTEREXAMPLE;mathematical-outside-fastpath;share-allocation-unproven;orders=F1-BUY-F2/BUY-F1-F2;final-Q=0;final-C=0;costs=1,7/2,6;F1-principal=1/2;F1-profit=2/1;PF14-new-arrivals-must-not-merge");
    }
    public static void main(String[] args) {
        long started = System.nanoTime(); List<Node> history = buildHistory(100, 30);
        long historyNanos = System.nanoTime() - started; Index index = new Index(history);
        check(index.predecessorComplete, "generated graph incomplete");
        row("index-build", "buys=100;fills-per-buy=30;nodes=" + index.buildNodes + ";edges=" + index.buildEdges
                + ";reverse-index-edge-references=" + index.buildEdges + ";buckets=" + index.users.size()
                + ";history-build-ns=" + historyNanos + ";index-build-ns=" + index.buildNanos
                + ";memory-proxy=records-and-references-not-heap-bytes");
        typedEdges(index); crossCheck(index); incompleteCases(index); orderCounterexample();
        row("scope", "PASS;finite-component-DAG-membership-only;immutable-snapshot-index;changed-snapshot=>rebuild-or-prove-maintenance;complete-production-dependencies-not-proven;no-economic-targets-published");
    }
}
