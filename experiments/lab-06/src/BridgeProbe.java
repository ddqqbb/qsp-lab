import java.nio.file.*;
import java.util.*;

/** Synthetic-source AC-06 checker. No network, persistence, real-source capability or freshness claim. */
public final class BridgeProbe {
    public record Balance(long free, long locked) {}
    public record Result(String status, String reason, String account, String environment, String boundaryId,
                         long requestStart, String epoch, Map<String, Balance> assetBalances,
                         Map<String, String> componentRevisions, Set<String> includedEvents) {
        public Result { assetBalances = Map.copyOf(assetBalances); componentRevisions = Map.copyOf(componentRevisions); includedEvents = Set.copyOf(includedEvents); }
    }
    record Context(String account, String environment, String version, String epoch, long requestStart) {}
    enum Kind { LOCK, CONSUME, UNLOCK, TRANSFER, ABSOLUTE }
    enum Feature { NATIVE_ATOMIC_BUNDLE, COMPLETE_INTERVAL_RECEIPT, CONTENT_BOUND_ALIAS }
    record Partition(String sourceKind, String asset, String symbol, String direction, String unit) {}
    record Capability(Context context, String proofId, Set<Feature> features, Set<Partition> partitions,
                      Set<String> assets, Set<String> orders, Map<String, Long> boundaries, String targetBoundary, String identityDomain) {
        Capability { features=Set.copyOf(features); partitions=Set.copyOf(partitions); assets=Set.copyOf(assets); orders=Set.copyOf(orders); boundaries=Map.copyOf(boundaries); }
    }
    record Identity(String domain, String id) { String key() { return domain + ":" + id; } }
    record Change(String revision, long position, Kind kind, String asset, long free, long locked,
                  String order, long held, Set<String> predecessors) {
        Change { predecessors=Set.copyOf(predecessors); }
    }
    record Observation(Identity identity, Change change) {}
    record Alias(Context context, String capabilityRef, Identity observed, Identity canonical, Change content) {}
    enum Completion { EXHAUSTED_RANGE, TRUNCATED }
    record Page(Context context, String capabilityRef, Partition partition, String fromBoundary, String toBoundary,
                long lo, long hi, Completion completion, List<Observation> events) { Page { events=List.copyOf(events); } }
    record Snapshot(Context context, String capabilityRef, String boundary, Set<Partition> partitions,
                    Map<String, Balance> balances, Map<String, Long> holds, Set<String> events, Map<String, String> revisions) {
        Snapshot { partitions=Set.copyOf(partitions); balances=Map.copyOf(balances); holds=Map.copyOf(holds); events=Set.copyOf(events); revisions=Map.copyOf(revisions); }
    }
    record LocalProjection(String boundary, Set<String> includedEvents, Map<String, String> revisions) {
        LocalProjection { includedEvents=Set.copyOf(includedEvents); revisions=Map.copyOf(revisions); }
    }
    record State(Map<String, Balance> balances, Map<String, Long> holds) {}
    record Ordered(String status, State state) {}
    static final class Rejected extends RuntimeException { Rejected(String reason) { super(reason); } }
    static void require(boolean condition, String reason) { if (!condition) throw new Rejected(reason); }

    static Result nativeBoundary(Capability cap, Snapshot snapshot, LocalProjection local) {
        try {
            require(cap.features.contains(Feature.NATIVE_ATOMIC_BUNDLE), "NATIVE_CAPABILITY_MISSING");
            require(snapshot.boundary.equals(cap.targetBoundary), "WRONG_TARGET_BOUNDARY");
            checkSnapshot(cap, snapshot);
            checkLocal(snapshot, local);
            return proven(cap, snapshot);
        } catch (Rejected | ArithmeticException e) { return rejected(cap, snapshot.boundary, e instanceof ArithmeticException ? "OVERFLOW" : e.getMessage()); }
    }
    static Result bridge(Capability cap, Snapshot anchor, Snapshot target, List<Page> pages,
                         List<Alias> aliases, LocalProjection local, int eventBudget) {
        try {
            require(target.boundary.equals(cap.targetBoundary), "WRONG_TARGET_BOUNDARY");
            checkSnapshot(cap, anchor); checkSnapshot(cap, target);
            require(cap.features.contains(Feature.COMPLETE_INTERVAL_RECEIPT), "COVERAGE_CAPABILITY_MISSING");
            long lo=cap.boundaries.get(anchor.boundary), hi=cap.boundaries.get(target.boundary);
            require(lo < hi, "INVALID_BRIDGE_RANGE");
            for (Partition part : cap.partitions) {
                List<Page> slices=new ArrayList<>();
                for (Page p : pages) {
                    require(p.context.equals(cap.context) && p.capabilityRef.equals(cap.proofId), "PAGE_IDENTITY_OR_CAPABILITY");
                    require(cap.partitions.contains(p.partition), "WRONG_PARTITION");
                    require(p.fromBoundary.equals(anchor.boundary) && p.toBoundary.equals(target.boundary), "WRONG_BOUNDARY");
                    require(p.lo >= lo && p.hi <= hi && p.lo < p.hi, "INVALID_PAGE_RANGE");
                    require(p.completion == Completion.EXHAUSTED_RANGE, "TRUNCATED_PAGE");
                    if (part.equals(p.partition)) slices.add(p);
                }
                slices.sort(Comparator.comparingLong(Page::lo)); long covered=lo;
                for (Page p : slices) { require(p.lo <= covered, "MISSING_PAGE"); covered=Math.max(covered,p.hi); }
                require(covered == hi, "MISSING_PAGE");
            }
            Map<String,Change> changes=new TreeMap<>();
            for (Page page : pages) for (Observation observation : page.events) {
                Change c=observation.change;
                require(c.position >= page.lo && c.position < page.hi, "EVENT_OUTSIDE_PAGE");
                require(page.partition.asset.equals(c.asset), "EVENT_PARTITION_MISMATCH");
                Identity identity=observation.identity;
                if (!identity.domain.equals(cap.identityDomain)) {
                    require(cap.features.contains(Feature.CONTENT_BOUND_ALIAS), "ALIAS_CAPABILITY_MISSING");
                    List<Alias> matches=aliases.stream().filter(a -> a.observed.equals(observation.identity)).toList();
                    require(matches.size()==1, "UNPROVEN_ALIAS"); Alias a=matches.getFirst();
                    require(a.context.equals(cap.context) && a.capabilityRef.equals(cap.proofId)
                            && a.content.equals(c) && a.canonical.domain.equals(cap.identityDomain), "ALIAS_MISMATCH");
                    identity=a.canonical;
                }
                Change previous=changes.putIfAbsent(identity.key(),c);
                require(previous == null || previous.equals(c), "DUPLICATE_CONFLICT");
            }
            require(changes.size() <= eventBudget, "EVENT_BUDGET");
            // This minimal bridge has no correction-event adapter. An included root cannot silently change revision.
            for(String id:anchor.events) require(Objects.equals(anchor.revisions.get("event/"+id),target.revisions.get("event/"+id)),"ANCHOR_EVENT_REVISION_CHANGED");
            Set<String> expected=new HashSet<>(target.events); expected.removeAll(anchor.events);
            require(expected.equals(changes.keySet()) && target.events.containsAll(anchor.events), "EVENT_INCLUSION_UNPROVEN");
            for (var e : changes.entrySet()) require(e.getValue().revision.equals(target.revisions.get("event/"+e.getKey())), "EVENT_REVISION_MISMATCH");
            Map<String,Change> remainingDependencies=new TreeMap<>();
            for(var entry:changes.entrySet()) {
                Change c=entry.getValue(); Set<String> predecessors=new HashSet<>(c.predecessors); predecessors.removeAll(anchor.events);
                remainingDependencies.put(entry.getKey(),new Change(c.revision,c.position,c.kind,c.asset,c.free,c.locked,c.order,c.held,predecessors));
            }
            Ordered ordered=order(new State(anchor.balances,anchor.holds),remainingDependencies,eventBudget);
            require(ordered.status.equals("PROVEN"), ordered.status);
            require(ordered.state.balances.equals(target.balances) && ordered.state.holds.equals(target.holds), "ABSOLUTE_CHECKPOINT_MISMATCH");
            checkLocal(target,local);
            return proven(cap,target);
        } catch (Rejected | ArithmeticException e) { return rejected(cap,target.boundary,e instanceof ArithmeticException ? "OVERFLOW" : e.getMessage()); }
    }
    static void checkSnapshot(Capability cap, Snapshot s) {
        require(cap.assets.size()==1,"UNSUPPORTED_MULTI_ASSET_RESPONSIBILITY");
        require(s.context.equals(cap.context) && s.capabilityRef.equals(cap.proofId), "SNAPSHOT_IDENTITY_OR_CAPABILITY");
        require(cap.boundaries.containsKey(s.boundary), "WRONG_BOUNDARY");
        require(s.partitions.equals(cap.partitions) && s.balances.keySet().equals(cap.assets) && s.holds.keySet().equals(cap.orders), "MEMBERS_INCOMPLETE");
        require(s.balances.values().stream().allMatch(b -> b.free >= 0 && b.locked >= 0)
                && s.holds.values().stream().allMatch(v -> v >= 0), "NEGATIVE_SNAPSHOT");
        // Closed synthetic responsibility model: all declared locked units belong to the declared orders.
        long locked=0, held=0;
        for(Balance b:s.balances.values()) locked=Math.addExact(locked,b.locked);
        for(long amount:s.holds.values()) held=Math.addExact(held,amount);
        require(locked==held,"LOCKED_RESPONSIBILITY_MISMATCH");
        for (String asset:cap.assets) require(s.revisions.containsKey("asset/"+asset), "ASSET_REVISION_MISSING");
        for (String member:cap.orders) require(s.revisions.containsKey("order/"+member), "ORDER_REVISION_MISSING");
        for (String event:s.events) require(s.revisions.containsKey("event/"+event), "EVENT_REVISION_MISSING");
    }
    static void checkLocal(Snapshot target, LocalProjection local) {
        require(local.boundary.equals(target.boundary), "LOCAL_AFTER_OR_WRONG_BOUNDARY");
        require(target.events.containsAll(local.includedEvents), "LOCAL_EVENT_AFTER_TARGET");
        for (var e:local.revisions.entrySet()) require(e.getValue().equals(target.revisions.get(e.getKey())), "LOCAL_COMPONENT_REVISION_MISMATCH");
        for (String id:local.includedEvents) require(local.revisions.containsKey("event/"+id), "LOCAL_RECEIPT_MISSING");
    }
    static Result proven(Capability cap, Snapshot s) { return new Result("PROVEN","derived-from-coverage-and-input-proofs",cap.context.account,cap.context.environment,s.boundary,cap.context.requestStart,cap.context.epoch,s.balances,s.revisions,s.events); }
    static Result rejected(Capability cap,String boundary,String reason) { return new Result("BOUNDARY_UNPROVEN",reason,cap.context.account,cap.context.environment,boundary,cap.context.requestStart,cap.context.epoch,Map.of(),Map.of(),Set.of()); }

    // DP visits at most 2^8 subsets, not n! permutations. Additive state is a function of the subset.
    // Every source-permitted prefix must be legal; a single illegal prefix invalidates the proof.
    static Ordered order(State anchor, Map<String,Change> changes, int budget) {
        int n=changes.size(); if (n>Math.min(budget,8)) return new Ordered("ORDER_BUDGET",null);
        List<String> ids=new ArrayList<>(changes.keySet()); Collections.sort(ids); int[] predecessors=new int[n];
        for (int i=0;i<n;i++) for (String parent:changes.get(ids.get(i)).predecessors) {
            int j=ids.indexOf(parent); if(j<0) return new Ordered("MISSING_PREDECESSOR",null); predecessors[i]|=1<<j;
        }
        int full=(1<<n)-1, reachable=0;
        for(int k=0;k<n;k++) for(int i=0;i<n;i++) if((predecessors[i]&reachable)==predecessors[i]) reachable|=1<<i;
        if(reachable!=full) return new Ordered("CYCLE",null);
        State[] states=new State[1<<n]; states[0]=anchor;
        for(int mask=0;mask<=full;mask++) if(states[mask]!=null) for(int i=0;i<n;i++)
            if((mask&(1<<i))==0 && (predecessors[i]&mask)==predecessors[i]) {
                try {
                    State next=step(states[mask],changes.get(ids.get(i))); int nextMask=mask|(1<<i);
                    if(states[nextMask]!=null) require(states[nextMask].equals(next),"ORDER_DEPENDENT_RESULT");
                    states[nextMask]=next;
                } catch(Rejected | ArithmeticException e) { return new Ordered("ORDER_UNPROVEN",null); }
            }
        return new Ordered("PROVEN",states[full]);
    }
    static State step(State state, Change c) {
        require(c.kind!=Kind.ABSOLUTE,"ABSOLUTE_IS_NOT_A_DELTA");
        require(state.balances.containsKey(c.asset),"UNKNOWN_ASSET");
        switch(c.kind) {
            case LOCK -> require(c.free<0 && c.locked==-c.free && c.held==c.locked,"LOCK_SEMANTICS");
            case UNLOCK -> require(c.free>0 && c.locked==-c.free && c.held==c.locked,"UNLOCK_SEMANTICS");
            case CONSUME -> require(c.free==0 && c.locked<0 && c.held==c.locked,"CONSUME_SEMANTICS");
            case TRANSFER -> require(c.locked==0 && c.held==0,"TRANSFER_SEMANTICS");
            default -> throw new Rejected("UNSUPPORTED_KIND");
        }
        Balance b=state.balances.get(c.asset); Balance next=new Balance(Math.addExact(b.free,c.free),Math.addExact(b.locked,c.locked));
        require(next.free>=0 && next.locked>=0,"ILLEGAL_BALANCE_PREFIX");
        Map<String,Long> held=new HashMap<>(state.holds);
        if(c.held!=0) { require(held.containsKey(c.order),"UNKNOWN_ORDER"); long value=Math.addExact(held.get(c.order),c.held); require(value>=0,"ILLEGAL_ORDER_PREFIX"); held.put(c.order,value); }
        Map<String,Balance> balances=new HashMap<>(state.balances); balances.put(c.asset,next);
        return new State(Map.copyOf(balances),Map.copyOf(held));
    }

    static final Context CTX=new Context("synthetic-account","LOCAL","cap-v1","epoch-1",1000);
    static final Partition PART=new Partition("COMPOSITE_ACCOUNT_CHANGE","USDT","ALL","BOTH","opaque-source-position");
    static final Capability CAP=new Capability(CTX,"capability-receipt-1",Set.of(Feature.values()),Set.of(PART),Set.of("USDT"),Set.of("order-1"),Map.of("B0",0L,"B30",30L),"B30","ledger");
    static final Change LOCK=change(5,Kind.LOCK,-500,500,500,Set.of());
    // Source-declared actual USDT debit, not inferred from an order's nominal size.
    // Capability scope is this single asset and its one known order; no other fee/asset is assumed zero.
    static final Change CONSUME=change(15,Kind.CONSUME,0,-200,-200,Set.of("ledger:L"));
    static final Change UNLOCK=change(25,Kind.UNLOCK,300,-300,-300,Set.of("ledger:C"));
    static Change change(long position,Kind kind,long free,long locked,long held,Set<String> before) { return new Change("r1",position,kind,"USDT",free,locked,"order-1",held,before); }
    static Snapshot snapshot(String boundary,long free,long locked,Set<String> events) {
        Map<String,String> revisions=new HashMap<>(Map.of("asset/USDT",boundary,"order/order-1",boundary));
        events.forEach(id->revisions.put("event/"+id,"r1"));
        return new Snapshot(CTX,CAP.proofId,boundary,Set.of(PART),Map.of("USDT",new Balance(free,locked)),Map.of("order-1",0L),events,revisions);
    }
    static final Snapshot ANCHOR=snapshot("B0",2000,0,Set.of());
    static final Snapshot TARGET=snapshot("B30",1800,0,Set.of("ledger:L","ledger:C","ledger:U"));
    static LocalProjection local(Snapshot s) { return new LocalProjection(s.boundary,s.events,s.revisions); }
    static Page page(long lo,long hi,Observation... events) { return new Page(CTX,CAP.proofId,PART,"B0","B30",lo,hi,Completion.EXHAUSTED_RANGE,List.of(events)); }
    static List<Page> pages() { return List.of(page(0,10,new Observation(new Identity("ledger","L"),LOCK)),page(10,20,new Observation(new Identity("ledger","C"),CONSUME)),page(20,30,new Observation(new Identity("ledger","U"),UNLOCK))); }
    public static Result nativeExample() { return nativeBoundary(CAP,TARGET,local(TARGET)); }
    public static Result bridgeExample() { return bridge(CAP,ANCHOR,TARGET,pages(),List.of(),local(TARGET),8); }

    public static void main(String[] args) throws Exception {
        expect(nativeExample(),true,"native-complete"); expect(bridgeExample(),true,"bridge-lock-consume-unlock");
        List<Page> p=pages();
        expect(bridge(CAP,ANCHOR,TARGET,List.of(p.get(0),p.get(2)),List.of(),local(TARGET),8),false,"missing-middle-page");
        Observation alias=new Observation(new Identity("stream","42"),CONSUME);
        List<Page> dup=List.of(p.get(0),page(10,20,p.get(1).events.getFirst(),alias),p.get(2));
        expect(bridge(CAP,ANCHOR,TARGET,dup,List.of(),local(TARGET),8),false,"unproved-alias");
        Alias proof=new Alias(CTX,CAP.proofId,alias.identity,new Identity("ledger","C"),CONSUME);
        expect(bridge(CAP,ANCHOR,TARGET,dup,List.of(proof),local(TARGET),8),true,"content-bound-alias-deduplicated");
        Change conflict=change(15,Kind.CONSUME,0,-201,-201,CONSUME.predecessors);
        expect(bridge(CAP,ANCHOR,TARGET,List.of(p.get(0),page(10,20,p.get(1).events.getFirst(),new Observation(new Identity("ledger","C"),conflict)),p.get(2)),List.of(),local(TARGET),8),false,"duplicate-conflict");
        Change absolute=change(15,Kind.ABSOLUTE,1800,0,0,CONSUME.predecessors);
        expect(bridge(CAP,ANCHOR,TARGET,List.of(p.get(0),page(10,20,new Observation(new Identity("ledger","C"),absolute)),p.get(2)),List.of(),local(TARGET),8),false,"absolute-fragment-not-delta");
        Page wrong=new Page(CTX,CAP.proofId,PART,"B0","B29",10,20,Completion.EXHAUSTED_RANGE,p.get(1).events);
        expect(bridge(CAP,ANCHOR,TARGET,List.of(p.get(0),wrong,p.get(2)),List.of(),local(TARGET),8),false,"wrong-boundary");
        Change unordered=change(15,Kind.CONSUME,0,-200,-200,Set.of());
        expect(bridge(CAP,ANCHOR,TARGET,List.of(p.get(0),page(10,20,new Observation(new Identity("ledger","C"),unordered)),p.get(2)),List.of(),local(TARGET),8),false,"equal-final-illegal-prefix");
        expect(bridge(CAP,ANCHOR,TARGET,p,List.of(),new LocalProjection("B31",TARGET.events,TARGET.revisions),8),false,"local-after-target");
        expect(bridge(CAP,ANCHOR,TARGET,p,List.of(),local(TARGET),2),false,"bounded-budget");
        Snapshot missing=new Snapshot(CTX,CAP.proofId,"B30",Set.of(PART),TARGET.balances,Map.of(),TARGET.events,TARGET.revisions);
        expect(nativeBoundary(CAP,missing,local(TARGET)),false,"native-missing-order-member");
        Context changed=new Context(CTX.account,CTX.environment,"cap-v2",CTX.epoch,CTX.requestStart);
        Snapshot wrongCap=new Snapshot(changed,CAP.proofId,"B30",TARGET.partitions,TARGET.balances,TARGET.holds,TARGET.events,TARGET.revisions);
        expect(nativeBoundary(CAP,wrongCap,local(TARGET)),false,"native-wrong-capability-version");
        expect(nativeBoundary(CAP,ANCHOR,local(ANCHOR)),false,"native-historical-boundary-not-current");
        Context wrongAccount=new Context("different-account",CTX.environment,CTX.version,CTX.epoch,CTX.requestStart);
        Snapshot otherAccount=new Snapshot(wrongAccount,CAP.proofId,"B30",TARGET.partitions,TARGET.balances,TARGET.holds,TARGET.events,TARGET.revisions);
        expect(nativeBoundary(CAP,otherAccount,local(TARGET)),false,"native-wrong-account");
        Page truncated=new Page(CTX,CAP.proofId,PART,"B0","B30",10,20,Completion.TRUNCATED,p.get(1).events);
        expect(bridge(CAP,ANCHOR,TARGET,List.of(p.get(0),truncated,p.get(2)),List.of(),local(TARGET),8),false,"truncated-middle-page");
        Result gap=bridge(CAP,ANCHOR,TARGET,List.of(p.get(0),page(11,20,p.get(1).events.getFirst()),p.get(2)),List.of(),local(TARGET),8);
        expect(gap,false,"coverage-gap-with-all-events-present");
        require(gap.reason.equals("MISSING_PAGE"),"coverage test must fail specifically on its gap");
        Snapshot anchorOld=withOldEvent(ANCHOR,"r1"), targetOld=withOldEvent(TARGET,"r2");
        Result correction=bridge(CAP,anchorOld,targetOld,p,List.of(),local(targetOld),8);
        expect(correction,false,"retained-anchor-event-unproved-revision-change");
        require(correction.reason.equals("ANCHOR_EVENT_REVISION_CHANGED"),"revision test must reject unexplained successor");
        expect(bridge(CAP,anchorOld,withOldEvent(TARGET,"r1"),p,List.of(),local(withOldEvent(TARGET,"r1")),8),true,"retained-anchor-event-same-revision");
        if(args.length>0) checkOracle(Path.of(args[0]));
        System.out.println("BRIDGE\tdirected-summary\tPASS\tchecks="+directedTests);
    }
    static Snapshot withOldEvent(Snapshot s,String revision) {
        Set<String> ids=new HashSet<>(s.events); ids.add("ledger:old");
        Map<String,String> revisions=new HashMap<>(s.revisions); revisions.put("event/ledger:old",revision);
        return new Snapshot(s.context,s.capabilityRef,s.boundary,s.partitions,s.balances,s.holds,ids,revisions);
    }
    static int directedTests;
    static void expect(Result result,boolean success,String name) {
        directedTests++;
        if(result.status.equals("PROVEN")!=success) throw new AssertionError(name+":"+result);
        if(success && !result.assetBalances.equals(Map.of("USDT",new Balance(1800,0)))) throw new AssertionError("wrong balance");
        System.out.println("BRIDGE\t"+name+"\tPASS\t"+result.status+"\t"+result.reason);
    }
    static void checkOracle(Path file) throws Exception {
        int count=0;
        for(String line:Files.readAllLines(file)) {
            if(line.isBlank() || line.startsWith("#") || line.startsWith("id\t")) continue;
            String[] f=line.split("\t",-1); Map<String,Set<String>> predecessors=new HashMap<>();
            if(!f[5].equals("-")) for(String edge:f[5].split("\\|")) { String[] pair=edge.split(">"); predecessors.computeIfAbsent(pair[1],ignored->new HashSet<>()).add(pair[0]); }
            Map<String,Change> changes=new TreeMap<>();
            if(!f[4].equals("-")) for(String event:f[4].split("\\|")) { String[] e=event.split(","); changes.put(e[0],change(0,Kind.valueOf(e[1]),Long.parseLong(e[2]),Long.parseLong(e[3]),Long.parseLong(e[4]),predecessors.getOrDefault(e[0],Set.of()))); }
            Ordered result=order(new State(Map.of("USDT",new Balance(Long.parseLong(f[1]),Long.parseLong(f[2]))),Map.of("order-1",Long.parseLong(f[3]))),changes,8);
            if(!result.status.equals(f[6])) throw new AssertionError("oracle "+f[0]+" expected="+f[6]+" actual="+result.status);
            if(result.status.equals("PROVEN")) { String[] expected=f[9].split(","); Balance b=result.state.balances.get("USDT"); if(b.free!=Long.parseLong(expected[0]) || b.locked!=Long.parseLong(expected[1]) || result.state.holds.get("order-1")!=Long.parseLong(expected[2])) throw new AssertionError("oracle final "+f[0]); }
            count++;
        }
        System.out.println("BRIDGE\tindependent-order-oracle\tPASS\trows="+count);
    }
}
