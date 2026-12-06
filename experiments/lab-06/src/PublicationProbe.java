import java.math.BigInteger;
import java.util.*;

/** AC-06/07 single-thread synthetic state machine, NOT a DB/transaction/lock proof.
 * Immutable copies model a common local cut; supplied millisecond clocks model freshness.
 * RECONCILED always means only the proved synthetic USDT scope, never trade permission.
 */
public final class PublicationProbe {
    static final String ACCOUNT="synthetic-account", ENV="LOCAL", ASSET="USDT", EPOCH="epoch-1";
    static final Set<String> ASSET_PART=Set.of("asset-total"), ORDER_PART=Set.of("order-responsibility");
    static BigInteger n(long x) { return BigInteger.valueOf(x); }
    record Source(String root, String revision, BigInteger cumulativeDelta, Set<String> required) {
        Source { required=Set.copyOf(required); }
    }
    record Fact(String root, String sourceRevision, String revision, String targetRevision,
                BigInteger cumulativeDelta, Set<String> known, Set<String> finals) {
        Fact { known=Set.copyOf(known); finals=Set.copyOf(finals); }
    }
    record Receipt(String root, String sourceRevision, String factRevision, String targetRevision,
                   String consumedRevision, BigInteger consumedDelta, Set<String> applied) {
        Receipt { applied=Set.copyOf(applied); }
    }
    record Baseline(String operation, BigInteger amount, String boundary, Set<String> coveredEvents) {
        Baseline { coveredEvents=Set.copyOf(coveredEvents); }
    }
    // Synthetic retained registration evidence, not inferred from an absent P row.
    // Real first-ever registration/history completeness and anti-rollback persistence remain unproved.
    record FirstUseProof(String account,String environment,String registrationRef,long historyHeadAtRegistration) {}
    record Cut(String account, String environment, Map<String,Source> sources, Map<String,Fact> facts,
               Map<String,Receipt> receipts, BigInteger amount, Baseline baseline,
               Set<String> members, Map<String,Long> dependencies, Map<String,Long> ownerCuts,
               Map<String,String> boundaryComponents, OccupationProbe.Result occupation,
               FirstUseProof firstUse,Set<String> baselineHistory,Set<String> managedHistory) {
        Cut { sources=Map.copyOf(sources); facts=Map.copyOf(facts); receipts=Map.copyOf(receipts);
            members=Set.copyOf(members); dependencies=Map.copyOf(dependencies); ownerCuts=Map.copyOf(ownerCuts);
            boundaryComponents=Map.copyOf(boundaryComponents); baselineHistory=Set.copyOf(baselineHistory);
            managedHistory=Set.copyOf(managedHistory); }
    }
    record Prepared(String status, String reason, Cut cut, BridgeProbe.Result boundary) {}
    record Published(String status, String applicability, Prepared input, Map<String,Long> dependencies,
                     Set<String> members, long revision, long commitTime) {
        Published { dependencies=Map.copyOf(dependencies); members=Set.copyOf(members); }
    }
    static final class State {
        final Map<String,Source> sources=new TreeMap<>(); final Map<String,Fact> facts=new TreeMap<>();
        final Map<String,Receipt> receipts=new TreeMap<>(); final Map<String,String> transportPending=new TreeMap<>();
        final Map<String,Long> heads=new TreeMap<>(); final Map<String,Set<String>> members=new TreeMap<>();
        final Map<String,String> boundaryComponents=new TreeMap<>();
        final Set<String> baselineReceipts=new HashSet<>(), historicalManaged=new HashSet<>();
        final Map<String,String> attemptFailures=new TreeMap<>();
        BigInteger amount; Baseline baseline; FirstUseProof firstUse; long sequence; Published latest;
        State() {
            for (String h : List.of("A.source/USDT","A.result/USDT","A.impact/USDT","T.fact/USDT",
                    "P.asset/USDT","P.receipt/USDT","P.member/USDT","A.history/USDT","A.globalUnknown")) heads.put(h,0L);
            members.put(ASSET,new TreeSet<>());
        }
        void bump(String head) { heads.merge(head,1L,Long::sum); sequence++; }
        void member(String asset,String id) { members.computeIfAbsent(asset,k->new TreeSet<>()).add(id); bump("P.member/"+asset); }
        // These Source records describe managed original executions; seeing one retains managed history.
        void observe(Source s) { if(historicalManaged.add(s.root)) bump("A.history/USDT");
            sources.put(s.root,s); transportPending.put(s.root,s.revision); bump("A.source/USDT"); member(ASSET,"source/"+s.root); }
        void merge(String root) {
            Source s=sources.get(root); facts.put(root,new Fact(root,s.revision,"fact/"+s.revision,
                    "target/"+s.revision,s.cumulativeDelta,s.required,s.required)); bump("T.fact/USDT");
        }
        void apply(String root) {
            Fact f=facts.get(root); Receipt old=receipts.get(root);
            if (old!=null && old.sourceRevision.equals(f.sourceRevision) && old.factRevision.equals(f.revision)
                    && old.targetRevision.equals(f.targetRevision) && old.consumedDelta.equals(f.cumulativeDelta)) return;
            BigInteger before=old==null?BigInteger.ZERO:old.consumedDelta;
            amount=amount.add(f.cumulativeDelta.subtract(before));
            receipts.put(root,new Receipt(root,f.sourceRevision,f.revision,f.targetRevision,f.targetRevision,
                    f.cumulativeDelta,ASSET_PART)); bump("P.asset/USDT"); bump("P.receipt/USDT");
        }
        void ack(String root,String sourceRevision) { transportPending.remove(root,sourceRevision); }
        Map<String,Long> deps() {
            Map<String,Long> selected=new TreeMap<>();
            heads.forEach((k,v)->{if(k.endsWith("/USDT") || k.equals("A.globalUnknown")) selected.put(k,v);});
            return Map.copyOf(selected);
        }
        Cut capture() {
            Set<String> explained=new TreeSet<>(); sources.keySet().forEach(root->explained.add("source/"+root));
            boolean pending=members.get(ASSET).contains("accepted-not-H/reservation-700");
            if(pending) explained.add("accepted-not-H/reservation-700");
            OccupationProbe.Result occupation=!explained.equals(members.get(ASSET))
                    ?new OccupationProbe.Result(false,null,"unknown responsibility member")
                    :pending?OccupationProbe.pendingAcceptedExample()
                    :new OccupationProbe.Result(true,BigInteger.ZERO,"complete synthetic empty reservation inventory");
            return new Cut(ACCOUNT,ENV,sources,facts,receipts,amount,baseline,members.get(ASSET),deps(),
                    Map.of("A",sequence,"T",sequence,"P",sequence),boundaryComponents,occupation,
                    firstUse,baselineReceipts,historicalManaged);
        }
    }
    static State firstRegistrationFixture() {
        State s=new State();
        // Explicit fixture premise: this identity has a retained first-ever binding registration.
        s.firstUse=new FirstUseProof(ACCOUNT,ENV,"synthetic-first-binding-registration",0); return s;
    }
    static State independentLedger() {
        State s=new State(); s.amount=n(2000);
        s.baseline=new Baseline("opening-history-2000",n(2000),"B0",Set.of());
        s.baselineReceipts.add(s.baseline.operation); s.historicalManaged.add("known-original-ledger");
        // Independently declared source meanings, NEVER derived by external balance subtraction.
        s.observe(new Source("ledger:L","r1",n(0),ORDER_PART)); s.merge("ledger:L");
        s.observe(new Source("ledger:C","r1",n(-200),ASSET_PART)); s.merge("ledger:C"); s.apply("ledger:C");
        s.observe(new Source("ledger:U","r1",n(0),ORDER_PART)); s.merge("ledger:U");
        s.boundaryComponents.putAll(Map.of("asset/USDT","B30","order/order-1","B30",
                "event/ledger:L","r1","event/ledger:C","r1","event/ledger:U","r1"));
        s.member(ASSET,"accepted-not-H/reservation-700"); return s;
    }
    static Prepared result(String status,String why,Cut c,BridgeProbe.Result b) { return new Prepared(status,why,c,b); }
    static Prepared compare(Cut c,BridgeProbe.Result b) {
        if (!b.status().equals("PROVEN")) return result("UNRESOLVED","BOUNDARY_UNPROVEN",c,b);
        if (!c.account.equals(b.account()) || !c.environment.equals(b.environment())) return result("UNRESOLVED","IDENTITY",c,b);
        if (new HashSet<>(c.ownerCuts.values()).size()!=1) return result("UNRESOLVED","INCONSISTENT_LOCAL_CUT",c,b);
        if (c.dependencies.get("A.globalUnknown")!=0) return result("UNRESOLVED","UNKNOWN_GLOBAL_IMPACT",c,b);
        if (!c.occupation.known()) return result("UNRESOLVED","OCCUPATION_UNPROVEN",c,b);
        if (c.baseline==null) {
            if(c.firstUse==null || !c.firstUse.account.equals(c.account) || !c.firstUse.environment.equals(c.environment)
                    || c.firstUse.registrationRef.isBlank()) return result("UNRESOLVED","FIRST_USE_UNPROVEN",c,b);
            if(!c.baselineHistory.isEmpty() || !c.managedHistory.isEmpty() || !c.sources.isEmpty() || !c.facts.isEmpty()
                    || !c.receipts.isEmpty() || c.amount!=null
                    || c.firstUse.historyHeadAtRegistration!=c.dependencies.get("A.history/USDT"))
                return result("UNRESOLVED","PREEXISTING_MANAGED_OR_BASELINE_HISTORY",c,b);
            return result("INITIAL_EVIDENCE","FIRST_REGISTRATION_AND_EMPTY_RETAINED_HISTORY_NOT_RECONCILED",c,b);
        }
        if (!c.boundaryComponents.equals(b.componentRevisions())) return result("UNRESOLVED","COMPONENT_BOUNDARY",c,b);
        Set<String> covered=new HashSet<>(c.baseline.coveredEvents); covered.addAll(c.sources.keySet());
        if (!covered.equals(b.includedEvents())) return result("UNRESOLVED","EVENT_INCLUSION",c,b);
        for (Source source:c.sources.values()) {
            Fact f=c.facts.get(source.root);
            if (!source.revision.equals(b.componentRevisions().get("event/"+source.root)) || f==null
                    || !f.root.equals(source.root) || !f.sourceRevision.equals(source.revision)
                    || !f.cumulativeDelta.equals(source.cumulativeDelta)
                    || !f.known.containsAll(source.required) || !f.finals.containsAll(source.required))
                return result("UNRESOLVED","SOURCE_OR_MERGE_CLOSURE",c,b);
            if (!source.required.contains("asset-total")) continue;
            Receipt r=c.receipts.get(source.root);
            if (r==null || !r.root.equals(source.root) || !r.sourceRevision.equals(source.revision)
                    || !r.factRevision.equals(f.revision) || !r.targetRevision.equals(f.targetRevision)
                    || !r.consumedRevision.equals(f.targetRevision) || !r.consumedDelta.equals(f.cumulativeDelta)
                    || !r.applied.containsAll(source.required)) return result("UNRESOLVED","APPLICATION_CLOSURE",c,b);
        }
        BridgeProbe.Balance observed=b.assetBalances().get(ASSET);
        if (observed==null || c.amount==null || !c.amount.equals(n(Math.addExact(observed.free(),observed.locked()))))
            return result("UNRESOLVED","ASSET_DIFFERENCE",c,b);
        return result("RECONCILED","USDT_MATCHED_AND_OCCUPATION_EXPLAINED_NOT_PERMISSION",c,b);
    }
    static boolean fresh(long requestStart,String epoch,long now,String currentEpoch,long uncertainty,long ttl) {
        if (!Objects.equals(epoch,currentEpoch) || uncertainty<0 || ttl<=0) return false;
        try { long age=Math.subtractExact(now,requestStart); return age>=0 && Math.addExact(age,uncertainty)<ttl; }
        catch(ArithmeticException overflow) { return false; }
    }
    static boolean fresh(Prepared p,long now) { return fresh(p.boundary.requestStart(),p.boundary.epoch(),now,EPOCH,0,5000); }
    static boolean current(State s,Published p,long now) {
        return p!=null && p.status.equals("RECONCILED") && p.applicability.equals("CURRENT")
                && now>=p.commitTime && fresh(p.input,now)
                && p.dependencies.equals(s.deps()) && p.members.equals(s.members.get(ASSET));
    }
    static String recheck(State s,Prepared p,long now) {
        if (!p.status.equals("RECONCILED")) return p.reason;
        if (!p.cut.members.equals(s.members.get(ASSET))) return "STALE_MEMBERS";
        if (!p.cut.dependencies.equals(s.deps())) return "STALE_DEPENDENCIES";
        return fresh(p,now)?"CURRENT":"EXPIRED";
    }
    static Published publish(State s,Prepared p,long checkTime,long commitTime,Runnable extraMutation) {
        if(commitTime<checkTime) return new Published("UNRESOLVED","INVALID_COMMIT_TIME_ORDER",p,Map.of(),Set.of(),-1,commitTime);
        String checked=recheck(s,p,checkTime);
        if (!checked.equals("CURRENT")) return new Published("UNRESOLVED",checked,p,Map.of(),Set.of(),-1,commitTime);
        Map<String,Long> exactSelf=new TreeMap<>(p.cut.dependencies);
        for(String h:List.of("A.result/USDT","A.impact/USDT")) { exactSelf.merge(h,1L,Long::sum); s.bump(h); }
        extraMutation.run(); // synthetic competing mutation: no transactional rollback is simulated
        if (!exactSelf.equals(s.deps()) || !p.cut.members.equals(s.members.get(ASSET)))
            return new Published("UNRESOLVED","UNEXPLAINED_POST_SELF_CHANGE",p,exactSelf,p.cut.members,-1,commitTime);
        Published published=new Published("RECONCILED",fresh(p,commitTime)?"CURRENT":"HISTORICAL_ONLY",
                p,exactSelf,p.cut.members,s.heads.get("A.result/USDT"),commitTime);
        s.latest=published; return published;
    }
    static boolean initialize(State s,Prepared p,long now) {
        if (!p.status.equals("INITIAL_EVIDENCE") || s.baseline!=null || !s.baselineReceipts.isEmpty()
                || !s.historicalManaged.isEmpty() || !p.cut.dependencies.equals(s.deps())
                || !p.cut.members.equals(s.members.get(ASSET)) || !Objects.equals(p.cut.firstUse,s.firstUse)
                || !compare(s.capture(),p.boundary).status.equals("INITIAL_EVIDENCE") || !fresh(p,now)) return false;
        BridgeProbe.Balance observed=p.boundary.assetBalances().get(ASSET);
        if(observed==null) return false;
        // This source-derived write is ONLY INITIAL_BASELINE, never a normal reconciliation repair.
        s.amount=n(Math.addExact(observed.free(),observed.locked()));
        s.baseline=new Baseline("initial-baseline/one",s.amount,p.boundary.boundaryId(),p.boundary.includedEvents());
        s.baselineReceipts.add(s.baseline.operation); s.bump("A.history/USDT");
        s.boundaryComponents.putAll(p.boundary.componentRevisions());
        s.bump("P.asset/USDT"); return true;
    }
    static void failureOnly(State s,String attempt,String reason) { s.attemptFailures.putIfAbsent(attempt,reason); }
    static void check(boolean x,String reason) { if(!x) throw new AssertionError(reason); }
    static void row(String id,String detail) { System.out.println("PUBLICATION\t"+id+"\tPASS;"+detail); }
    static void positiveAndBootstrap() {
        for(BridgeProbe.Result boundary:List.of(BridgeProbe.nativeExample(),BridgeProbe.bridgeExample())) {
            State s=independentLedger(); long before=s.sequence; s.apply("ledger:C");
            check(s.amount.equals(n(1800)) && s.sequence==before,"economic duplicate");
            Prepared p=compare(s.capture(),boundary); check(p.status.equals("RECONCILED"),p.reason);
            check(!s.transportPending.isEmpty(),"fixture must have pending ACK");
            Published pub=publish(s,p,2000,2100,()->{});
            check(current(s,pub,2100) && p.cut.occupation.occupied().equals(n(700)),"positive or reservation lost");
            check(!p.cut.dependencies.equals(s.deps()),"naive unchanged-head mutant not rejected");
        }
        row("source-to-publication","native+bridge;P=2000-200=1800-once;ACK-pending;R700-retained;self-heads-exact");
        State first=firstRegistrationFixture(); BridgeProbe.Result b=BridgeProbe.nativeExample();
        Prepared evidence=compare(first.capture(),b); check(evidence.status.equals("INITIAL_EVIDENCE"),"bootstrap deadlock");
        check(initialize(first,evidence,2000) && !initialize(first,evidence,2000),"baseline must initialize exactly once");
        Prepared next=compare(first.capture(),b); check(next.status.equals("RECONCILED"),next.reason);
        check(current(first,publish(first,next,2000,2100,()->{}),2100),"new cut after bootstrap");
        State blank=new State(); check(compare(blank.capture(),b).reason.equals("FIRST_USE_UNPROVEN"),"absence manufactured first-ever proof");
        State old=firstRegistrationFixture(); old.observe(new Source("old-managed","r1",n(-200),ASSET_PART)); old.merge("old-managed");
        Prepared denied=compare(old.capture(),b);
        check(denied.reason.equals("PREEXISTING_MANAGED_OR_BASELINE_HISTORY") && !initialize(old,denied,2000),"managed source history treated as first use");
        first.baseline=null; first.amount=null; // lost P baseline cannot erase retained original history
        check(!compare(first.capture(),b).status.equals("INITIAL_EVIDENCE"),"baseline loss treated as first use");
        State expired=firstRegistrationFixture(); check(!initialize(expired,compare(expired.capture(),b),6000),"expired bootstrap evidence");
        row("bootstrap","retained-first-registration=>INITIAL_EVIDENCE=>one-baseline=>new-cut;blank/lost-baseline/managed-history-blocked");
    }
    static void receiptAndSnapshotCases() {
        BridgeProbe.Result b=BridgeProbe.bridgeExample(); State s=independentLedger(); Cut cut=s.capture();
        Receipt r=s.receipts.get("ledger:C"); s.receipts.put(r.root,new Receipt(r.root,r.sourceRevision,r.factRevision,
                r.targetRevision,"old-consumed",r.consumedDelta,r.applied)); s.bump("P.receipt/USDT");
        check(compare(s.capture(),b).reason.equals("APPLICATION_CLOSURE"),"balance equal cannot hide mismatched receipt");
        check(compare(cut,b).status.equals("RECONCILED"),"cut mutated through shared maps");
        check(recheck(s,compare(cut,b),2000).equals("STALE_DEPENDENCIES"),"old immutable cut current");
        State incomplete=independentLedger(); Fact f=incomplete.facts.get("ledger:C");
        incomplete.facts.put(f.root,new Fact(f.root,f.sourceRevision,f.revision,f.targetRevision,f.cumulativeDelta,f.known,Set.of()));
        check(compare(incomplete.capture(),b).reason.equals("SOURCE_OR_MERGE_CLOSURE"),"missing final component ignored");
        s=independentLedger(); s.observe(new Source("ledger:C","r2",n(-200),ASSET_PART)); s.ack("ledger:C","r1");
        check(s.transportPending.get("ledger:C").equals("r2"),"old ACK cleared new source");
        check(!compare(s.capture(),b).status.equals("RECONCILED"),"new source hidden by unchanged amount");
        Cut c=independentLedger().capture(); Cut torn=new Cut(c.account,c.environment,c.sources,c.facts,c.receipts,c.amount,
                c.baseline,c.members,c.dependencies,Map.of("A",1L,"T",2L,"P",1L),c.boundaryComponents,c.occupation,
                c.firstUse,c.baselineHistory,c.managedHistory);
        check(compare(torn,b).reason.equals("INCONSISTENT_LOCAL_CUT"),"torn cut");
        row("closure-and-cut","same-amount-wrong-receipt-blocked;old-ACK-keeps-r2;immutable-content;torn-cut-blocked");
    }
    static void publicationCases() {
        BridgeProbe.Result b=BridgeProbe.nativeExample(); State s=independentLedger(); Prepared p=compare(s.capture(),b);
        Map<String,Fact> oldRows=Map.copyOf(s.facts); s.member(ASSET,"new-unseen-responsibility");
        check(oldRows.equals(s.facts) && recheck(s,p,2000).equals("STALE_MEMBERS"),"phantom member");
        s=independentLedger(); p=compare(s.capture(),b); s.member("BTC","independent-BTC-responsibility"); s.bump("P.asset/BTC");
        check(recheck(s,p,2000).equals("CURRENT"),"independent asset overfreeze");
        s.bump("A.globalUnknown"); check(recheck(s,p,2000).equals("STALE_DEPENDENCIES")
                && compare(s.capture(),b).reason.equals("UNKNOWN_GLOBAL_IMPACT"),"unscoped impact ignored");
        State during=independentLedger(); Prepared before=compare(during.capture(),b);
        Published rejected=publish(during,before,2000,2100,()->during.bump("T.fact/USDT"));
        check(rejected.applicability.equals("UNEXPLAINED_POST_SELF_CHANGE") && during.latest==null,"ignored all changed heads");
        State after=independentLedger(); Prepared ready=compare(after.capture(),b); Published pub=publish(after,ready,2000,2100,()->{});
        failureOnly(after,"older-attempt","STALE_INPUT"); check(after.latest==pub && current(after,pub,2200),"old failure overwrite");
        after.observe(new Source("ledger:C","r2",n(-200),ASSET_PART)); after.merge("ledger:C"); after.apply("ledger:C");
        check(after.amount.equals(n(1800)) && !current(after,pub,2200),"new matched fact must invalidate prior result");
        row("publication-recheck","new-member/related-head/global-unknown-block;BTC-independent;exact-self-only;old-failure-no-overwrite");
    }
    static void timeCases() {
        for(long ttl:new long[]{5000,60000,300000}) {
            check(fresh(1000,EPOCH,1000+ttl-1,EPOCH,0,ttl),"ttl just before");
            check(!fresh(1000,EPOCH,1000+ttl,EPOCH,0,ttl),"ttl equality");
        }
        check(!fresh(1000,EPOCH,999,EPOCH,0,5000) && !fresh(1000,EPOCH,2000,"epoch-2",0,5000),"clock identity/negative age");
        check(fresh(1000,EPOCH,5900,EPOCH,99,5000) && !fresh(1000,EPOCH,5900,EPOCH,100,5000),"worst uncertainty");
        check(!fresh(1000,EPOCH,2000,EPOCH,-1,5000) && !fresh(Long.MIN_VALUE,EPOCH,Long.MAX_VALUE,EPOCH,0,5000),"unknown/overflow time");
        State s=independentLedger(); Prepared p=compare(s.capture(),BridgeProbe.bridgeExample());
        check(recheck(s,p,5999).equals("CURRENT") && recheck(s,p,6000).equals("EXPIRED"),"requestStart not publication");
        Published historical=publish(s,p,5999,6000,()->{});
        check(historical.applicability.equals("HISTORICAL_ONLY") && !current(s,historical,6000),"commit at expiry current");
        State reversed=independentLedger(); Prepared valid=compare(reversed.capture(),BridgeProbe.nativeExample());
        check(publish(reversed,valid,2100,2000,()->{}).applicability.equals("INVALID_COMMIT_TIME_ORDER")
                && reversed.latest==null && reversed.heads.get("A.result/USDT")==0,"backwards commit time accepted");
        row("freshness","age4999-current/5000-expired;60s/5min-strict;epoch/negative/uncertainty;commit-deadline-history;backwards-commit-blocked");
    }
    public static void main(String[] args) { positiveAndBootstrap(); receiptAndSnapshotCases(); publicationCases(); timeCases(); }
}
