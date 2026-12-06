import java.math.BigInteger;
import java.util.*;

/** PF-03/PF-25 pure in-memory target-delta probe; no database, durability or production trust verifier. */
public final class EvidenceProbe {
    record Root(String domain, String scope, String id) {}
    record Key(Root root, String component) {}
    record Evidence(Key key, String id, String predecessor, Optional<BigInteger> target,
                    Map<String, String> dependencies, boolean finalEvidence) {
        Evidence { dependencies = Map.copyOf(dependencies); }
    }
    record View(String status, Optional<Evidence> head) {
        boolean known() { return status.equals("KNOWN"); }
        boolean finalKnown() { return known() && head.orElseThrow().finalEvidence(); }
    }
    record Applied(BigInteger value, String evidenceId, Map<String, String> dependencies, boolean finalKnown) {}
    record Plan(Map<Key, Applied> base, Map<Key, View> evidence, Map<Key, Applied> targets,
                Map<Key, BigInteger> deltas) {}
    record Preparation(String status, Optional<Plan> plan) {}
    record Result(String status, Map<Key, BigInteger> deltas) {}

    static final class Cell {
        String genesis;
        final Map<String, Evidence> trusted = new HashMap<>();
        final Map<String, Evidence> received = new HashMap<>();
        final Set<String> conflicts = new HashSet<>();
    }

    static final class Model {
        final Map<Key, Cell> cells = new HashMap<>();
        final Map<String, String> publishedDependencies = new HashMap<>();
        Map<Key, Applied> applied = Map.of();

        // Fixture-supplied verified proof. The real evidence verifier is expressly outside this probe.
        void trustGenesis(Evidence evidence) {
            check(evidence.predecessor() == null, "genesis cannot claim predecessor");
            Cell cell = cells.computeIfAbsent(evidence.key(), ignored -> new Cell());
            check(cell.genesis == null || cell.genesis.equals(evidence.id()), "stable genesis required");
            cell.genesis = evidence.id();
            trust(cell, evidence);
        }
        void trustSuccessor(Evidence evidence) {
            check(evidence.predecessor() != null, "successor needs an explicit predecessor");
            Cell cell = cells.computeIfAbsent(evidence.key(), ignored -> new Cell());
            trust(cell, evidence); // binds both the predecessor identity and full successor content
        }
        private void trust(Cell cell, Evidence evidence) {
            Evidence previous = cell.trusted.putIfAbsent(evidence.id(), evidence);
            check(previous == null || previous.equals(evidence), "proof cannot overwrite same identity");
        }
        void publish(String dependency, String value) { publishedDependencies.put(dependency, value); }
        String receive(Evidence evidence) {
            Cell cell = cells.computeIfAbsent(evidence.key(), ignored -> new Cell());
            Evidence existing = cell.received.putIfAbsent(evidence.id(), evidence);
            if (existing != null && !existing.equals(evidence)) {
                cell.conflicts.add(evidence.id());
                return "CONFLICT";
            }
            return existing == null ? "RECEIVED" : "DUPLICATE";
        }
        View view(Key key) {
            Cell cell = cells.get(key);
            if (cell == null || cell.genesis == null || !cell.received.containsKey(cell.genesis))
                return new View("MISSING_PREDECESSOR", Optional.empty());
            Evidence head = cell.received.get(cell.genesis);
            Set<String> path = new HashSet<>();
            while (true) {
                if (!path.add(head.id())) return new View("CYCLE", Optional.empty());
                if (!head.equals(cell.trusted.get(head.id()))) return new View("UNPROVEN", Optional.empty());
                if (cell.conflicts.contains(head.id())) return new View("CONFLICT", Optional.empty());
                List<Evidence> children = new ArrayList<>();
                for (Evidence e : cell.received.values()) if (head.id().equals(e.predecessor())) children.add(e);
                if (children.size() > 1) return new View("CONFLICT", Optional.empty());
                if (children.isEmpty()) break;
                head = children.getFirst();
            }
            if (path.size() != cell.received.size()) return new View("MISSING_PREDECESSOR", Optional.empty());
            if (head.target().isEmpty()) return new View("UNKNOWN", Optional.of(head));
            if (!dependenciesCurrent(head.dependencies())) return new View("STALE_DEPENDENCY", Optional.of(head));
            return new View("KNOWN", Optional.of(head));
        }
        boolean dependenciesCurrent(Map<String, String> dependencies) {
            return dependencies.entrySet().stream().allMatch(e -> e.getValue().equals(publishedDependencies.get(e.getKey())));
        }
        // Closure membership is supplied by the independent fixture. This does not discover a production
        // dependency graph; the budget bounds component count, not arbitrary source-chain traversal time.
        Preparation prepare(Set<Key> requiredClosure, int componentBudget) {
            if (requiredClosure.size() > componentBudget) return new Preparation("BUDGET", Optional.empty());
            Map<Key, View> views = new HashMap<>();
            Map<Key, Applied> targets = new HashMap<>();
            Map<Key, BigInteger> deltas = new HashMap<>();
            for (Key key : requiredClosure) {
                View current = view(key);
                if (!current.known()) return new Preparation("PENDING_" + current.status(), Optional.empty());
                Evidence e = current.head().orElseThrow();
                BigInteger target = e.target().orElseThrow();
                BigInteger old = applied.containsKey(key) ? applied.get(key).value() : BigInteger.ZERO;
                views.put(key, current);
                targets.put(key, new Applied(target, e.id(), e.dependencies(), current.finalKnown()));
                deltas.put(key, target.subtract(old));
            }
            return new Preparation("PREPARED", Optional.of(new Plan(applied, Map.copyOf(views), Map.copyOf(targets), Map.copyOf(deltas))));
        }
        Result apply(Plan plan) {
            for (var e : plan.evidence().entrySet())
                if (!e.getValue().equals(view(e.getKey()))) return new Result("STALE_INPUT", Map.of());
            if (!applied.equals(plan.base())) {
                boolean repeated = plan.targets().entrySet().stream().allMatch(e -> e.getValue().equals(applied.get(e.getKey())));
                return new Result(repeated ? "ALREADY_APPLIED" : "STALE_INPUT", Map.of());
            }
            Map<Key, Applied> staged = new HashMap<>(applied);
            staged.putAll(plan.targets());
            applied = Map.copyOf(staged); // single local publication, not a database transaction claim
            return new Result("APPLIED", plan.deltas());
        }
        // Zero here is the absent applied-effect baseline, never an unknown economic target.
        BigInteger value(Key key) { return applied.containsKey(key) ? applied.get(key).value() : BigInteger.ZERO; }
    }

    static final Root ROOT = new Root("SYNTHETIC", "run-one", "fill-1");
    static final Key GROSS = new Key(ROOT, "USDT/gross"), FEE = new Key(ROOT, "USDT/fee"),
            VALUE = new Key(ROOT, "BNB/historical-value"), EXIT1 = new Key(ROOT, "exit-1/cost"),
            EXIT2 = new Key(ROOT, "exit-2/cost");
    static int tests;
    public static void main(String[] args) {
        feeCorrections();
        unknownAndZero();
        outOfOrderAndUnproven();
        conflictPreservesApplied();
        equalValueSuccessorAndDependencyRace();
        closureAtomicityAndIndependentNative();
        stableIdentityAndFork();
        System.out.println("EVIDENCE\tSUMMARY\tPASS\t" + tests + " scenarios; in-memory only");
    }

    static void feeCorrections() {
        Model m = new Model();
        Evidence gross = e(GROSS, "gross-1", null, 1100, "f1");
        addGenesis(m, gross);
        eq(delta(apply(m, Set.of(GROSS)), GROSS), 1100);
        Evidence fee10 = e(FEE, "revision-900", null, -10, "fee10");
        addGenesis(m, fee10);
        eq(delta(apply(m, Set.of(FEE)), FEE), -10);
        Evidence fee5 = e(FEE, "revision-1", fee10.id(), -5, "fee5"); // deliberately smaller label
        addSuccessor(m, fee5);
        eq(delta(apply(m, Set.of(FEE)), FEE), 5);
        check(m.receive(fee5).equals("DUPLICATE"), "duplicate evidence");
        eq(delta(apply(m, Set.of(FEE)), FEE), 0);
        m.receive(fee10); // old ancestor cannot roll target back
        eq(delta(apply(m, Set.of(FEE)), FEE), 0);
        eq(m.value(GROSS).add(m.value(FEE)), 1095);
        pass("fee-unknown-to-10-to-5-duplicate-ancestor", "cash deltas=+1100,-10,+5,0,0; final=1095");
    }
    static void unknownAndZero() {
        Model m = new Model();
        Evidence known = e(FEE, "known10", null, -10, "v1");
        addGenesis(m, known); apply(m, Set.of(FEE));
        Evidence unknown = new Evidence(FEE, "questioned", known.id(), Optional.empty(), Map.of(dependencyKey(FEE), "v2"), false);
        addSuccessor(m, unknown);
        check(!m.view(FEE).known() && !m.view(FEE).finalKnown(), "unknown masks");
        Map<Key, Applied> before = m.applied;
        check(m.prepare(Set.of(FEE), 1).plan().isEmpty(), "unknown cannot subtract");
        check(before.equals(m.applied), "unknown preserves application"); eq(m.value(FEE), -10);
        Evidence zero = e(FEE, "proven-zero", unknown.id(), 0, "v3");
        addSuccessor(m, zero); eq(delta(apply(m, Set.of(FEE)), FEE), 10);
        check(m.view(FEE).known() && m.view(FEE).finalKnown(), "proven zero masks");
        pass("unknown-is-not-zero", "questioned fee keeps -10; proven zero alone refunds +10");
    }
    static void outOfOrderAndUnproven() {
        Model m = new Model();
        Evidence first = e(FEE, "r1", null, -10, "p1"), second = e(FEE, "r2", "r1", -5, "p2");
        m.trustGenesis(first); m.trustSuccessor(second); m.publish(dependencyKey(FEE), "p2"); m.receive(second);
        check(m.view(FEE).status().equals("MISSING_PREDECESSOR"), "out-of-order must wait");
        check(m.prepare(Set.of(FEE), 1).plan().isEmpty() && m.applied.isEmpty(), "missing ancestor no effect");
        m.receive(first); eq(delta(apply(m, Set.of(FEE)), FEE), -5);
        Evidence unproven = e(FEE, "r999999", "r2", -1, "p3");
        m.publish(dependencyKey(FEE), "p3"); m.receive(unproven);
        check(m.view(FEE).status().equals("UNPROVEN"), "high label is not successor proof");
        check(m.prepare(Set.of(FEE), 1).plan().isEmpty(), "unproven must not apply"); eq(m.value(FEE), -5);
        pass("out-of-order-and-unproven-successor", "r2 waits for r1; unproved r999999 cannot replace -5");
    }
    static void conflictPreservesApplied() {
        Model m = new Model(); Evidence first = e(FEE, "same-id", null, -10, "source-a");
        addGenesis(m, first); apply(m, Set.of(FEE));
        Evidence conflicting = e(FEE, "same-id", null, -10, "source-b"); // equal number, incompatible dependency
        check(m.receive(conflicting).equals("CONFLICT"), "same identity dependency change conflicts");
        check(!m.view(FEE).known() && !m.view(FEE).finalKnown(), "conflict invalidates masks");
        check(m.prepare(Set.of(FEE), 1).plan().isEmpty(), "conflict no plan"); eq(m.value(FEE), -10);
        m.receive(first); check(!m.view(FEE).known(), "duplicate cannot erase conflict");
        pass("same-identity-conflicting-dependencies", "known/final cleared, applied -10 retained");
    }
    static void equalValueSuccessorAndDependencyRace() {
        Model m = new Model(); Evidence first = e(FEE, "a", null, -10, "dep-a");
        addGenesis(m, first); apply(m, Set.of(FEE));
        Plan stale = m.prepare(Set.of(FEE), 1).plan().orElseThrow();
        m.publish(dependencyKey(FEE), "dep-b");
        check(m.apply(stale).status().equals("STALE_INPUT"), "same evidence identity with changed dependency rejected");
        Evidence second = e(FEE, "b", "a", -10, "dep-b"); addSuccessor(m, second);
        Plan fresh = m.prepare(Set.of(FEE), 1).plan().orElseThrow();
        eq(delta(m.apply(fresh), FEE), 0);
        check(m.applied.get(FEE).evidenceId().equals("b"), "equal-valued successor updates dependency");
        check(m.apply(fresh).status().equals("ALREADY_APPLIED"), "exact completed plan repeat");
        eq(delta(apply(m, Set.of(FEE)), FEE), 0);
        pass("equal-value-successor-and-stale-dependency", "numeric delta=0, dependency moves a→b, stale plan rejected");
    }
    static void closureAtomicityAndIndependentNative() {
        Model m = new Model();
        addGenesis(m, e(FEE, "native", null, -10, "native-source"));
        addGenesis(m, costEvidence(EXIT1, "exit1-old", null, 400, "cost-old"));
        addGenesis(m, costEvidence(EXIT2, "exit2-old", null, 600, "cost-old"));
        apply(m, Set.of(EXIT1, EXIT2));
        Map<Key, Applied> before = m.applied;
        addSuccessor(m, costEvidence(EXIT1, "exit1-new", "exit1-old", 402, "cost-new"));
        check(m.prepare(Set.of(EXIT1, EXIT2), 2).plan().isEmpty(), "one stale closure member blocks all");
        check(m.applied.equals(before), "no partial first-exit mutation");
        // Independent native fee may be applied while the historical-cost closure remains pending.
        eq(delta(apply(m, Set.of(FEE)), FEE), -10);
        eq(m.value(EXIT1), 400); eq(m.value(EXIT2), 600);
        check(m.view(FEE).known(), "independent native component remains known while cost closure is pending");
        addSuccessor(m, costEvidence(EXIT2, "exit2-new", "exit2-old", 603, "cost-new"));
        check(m.prepare(Set.of(EXIT1, EXIT2), 2).plan().isPresent(), "existing members fully current");
        check(m.prepare(Set.of(EXIT1, EXIT2, VALUE), 3).status().equals("PENDING_MISSING_PREDECESSOR"),
                "missing member alone blocks otherwise complete closure");
        before = m.applied;
        check(m.prepare(Set.of(EXIT1, EXIT2), 1).status().equals("BUDGET"), "budget exhausted");
        check(m.applied.equals(before), "budget rejection no mutation");
        Plan ready = m.prepare(Set.of(EXIT1, EXIT2), 2).plan().orElseThrow();
        m.publish("cost-basis", "changed-after-prepare");
        check(m.apply(ready).status().equals("STALE_INPUT") && m.applied.equals(before), "final recheck all or nothing");
        m.publish("cost-basis", "cost-new");
        Result result = apply(m, Set.of(EXIT1, EXIT2));
        eq(delta(result, EXIT1), 2); eq(delta(result, EXIT2), 3);
        eq(m.value(EXIT1).add(m.value(EXIT2)), 1005);
        eq(delta(apply(m, Set.of(EXIT1, EXIT2)), EXIT1), 0);
        pass("closure-budget-missing-race-and-native-independence", "dependent closure unchanged until complete; native -10 independently applied");
    }
    static void stableIdentityAndFork() {
        Model m = new Model();
        Key other = new Key(new Root("SYNTHETIC", "run-two", ROOT.id()), FEE.component());
        addGenesis(m, e(FEE, "r", null, -10, "common")); addGenesis(m, e(other, "r", null, -7, "common"));
        apply(m, Set.of(FEE, other)); eq(m.value(FEE), -10); eq(m.value(other), -7);
        Evidence a = e(FEE, "branch-a", "r", -5, "common"), b = e(FEE, "branch-b", "r", -4, "common");
        addSuccessor(m, a); addSuccessor(m, b);
        check(m.view(FEE).status().equals("CONFLICT"), "two proven branches must not pick arrival or max label");
        check(m.prepare(Set.of(FEE), 1).plan().isEmpty(), "fork held pending"); eq(m.value(FEE), -10);
        check(m.view(other).known(), "separate root remains independent");
        pass("stable-root-isolation-and-fork", "same naked IDs separated by root; branches unresolved");
    }
    static Evidence e(Key key, String id, String parent, long target, String dependency) {
        return new Evidence(key, id, parent, Optional.of(BigInteger.valueOf(target)), Map.of(dependencyKey(key), dependency), true);
    }
    static String dependencyKey(Key key) { return key.root() + "/" + key.component(); }
    static Evidence costEvidence(Key key, String id, String parent, long target, String dependency) {
        return new Evidence(key, id, parent, Optional.of(BigInteger.valueOf(target)), Map.of("cost-basis", dependency), true);
    }
    static void addGenesis(Model m, Evidence e) { m.trustGenesis(e); publish(m, e); m.receive(e); }
    static void addSuccessor(Model m, Evidence e) { m.trustSuccessor(e); publish(m, e); m.receive(e); }
    static void publish(Model m, Evidence e) { e.dependencies().forEach(m::publish); }
    static Result apply(Model m, Set<Key> keys) { return m.apply(m.prepare(keys, keys.size()).plan().orElseThrow()); }
    static BigInteger delta(Result result, Key key) { check(result.status().equals("APPLIED"), "expected applied"); return result.deltas().get(key); }
    static void eq(BigInteger actual, long expected) { check(actual.equals(BigInteger.valueOf(expected)), "expected " + expected + ", got " + actual); }
    static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    static void pass(String name, String observation) { tests++; System.out.println("EVIDENCE\t" + name + "\tPASS\t" + observation); }
}
