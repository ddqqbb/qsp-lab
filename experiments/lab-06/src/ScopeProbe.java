import java.util.*;

/** AC-07 action-specific dependency organization, NOT a proof verifier or action authorization.
 * The graph is a fixed synthetic contract slice; production dependency completeness is unverified.
 * Source/application validity is exercised separately by BridgeProbe and PublicationProbe. */
public final class ScopeProbe {
    record Fact(long revision, String immutableContent) {}
    record Node(String key, Set<String> dependencies) {}
    record Closure(String status, Set<String> leaves, long nodes, long edges) {}
    record Prepared(String action, Map<String, Fact> evidence, Set<String> scopes, Map<String,Long> membershipRevisions) {}
    static final class Catalog {
        final Map<String,Node> nodes=new TreeMap<>();
        final Map<String,Fact> facts=new TreeMap<>();
        final Map<String,Set<String>> actionScopes=new HashMap<>();
        final Map<String,Long> memberHeads=new HashMap<>();
        final Set<String> assetScopes=Set.of("USDT","BTC");
        final Set<String> knownScopes=Set.of("USDT","BTC","order-A","run-A");
        final Set<String> unknownImpacts=new HashSet<>();
        long globalRevision;
        void leaf(String key,String content) {
            Fact old=facts.get(key); facts.put(key,new Fact(old==null?1:old.revision+1,content));
            nodes.put(key,new Node(key,Set.of()));globalRevision++;
        }
        void node(String key,String... deps) { nodes.put(key,new Node(key,Set.of(deps))); globalRevision++; }
        void newMember(String asset,String identity) {
            leaf("member:"+asset+":"+identity,"exact original responsibility "+identity);
            String members="members:"+asset;Set<String> deps=new HashSet<>(nodes.get(members).dependencies);
            deps.add("member:"+asset+":"+identity);nodes.put(members,new Node(members,Set.copyOf(deps)));
            memberHeads.merge(asset,1L,Long::sum);globalRevision++;
        }
    }
    static Catalog catalog() {
        Catalog c=new Catalog();
        for(String key:List.of("identity","read","trade","cancel-authorization","cancel-control","target:order-A",
                "fee:BUY","filters:BUY","quote:BUY","funding:run-A","control:run-A")) c.leaf(key,"immutable synthetic "+key);
        for(String asset:List.of("USDT","BTC")) {
            for(String part:List.of("balance","coverage","boundary","applied","occupancy")) c.leaf(part+":"+asset,"derived evidence reference "+part+":"+asset);
            c.node("members:"+asset);c.memberHeads.put(asset,0L);
            c.node("n3:"+asset,"identity","read","balance:"+asset,"coverage:"+asset,"boundary:"+asset,"applied:"+asset,"occupancy:"+asset,"members:"+asset);
        }
        c.node("cancel:order-A","identity","trade","cancel-authorization","cancel-control","target:order-A");
        c.node("buy:run-A","n3:USDT","trade","fee:BUY","filters:BUY","quote:BUY","funding:run-A","control:run-A");
        c.node("account:all","n3:USDT","n3:BTC");
        c.actionScopes.put("n3:USDT",Set.of("USDT"));c.actionScopes.put("cancel:order-A",Set.of("order-A"));
        c.actionScopes.put("buy:run-A",Set.of("USDT","run-A"));c.actionScopes.put("account:all",Set.of("USDT","BTC"));
        return c;
    }
    static Closure indexed(Catalog c,String action,int budget) {
        Set<String> seen=new HashSet<>(),leaves=new TreeSet<>();ArrayDeque<String> queue=new ArrayDeque<>();queue.add(action);
        long nodes=0,edges=0;int used=0;
        while(!queue.isEmpty()) {
            String key=queue.remove();if(!seen.add(key))continue;
            if(used++>=budget)return new Closure("PENDING_BUDGET",Set.of(),nodes,edges);
            nodes++;Node n=c.nodes.get(key);if(n==null)return new Closure("MISSING_DEPENDENCY",Set.of(),nodes,edges);
            if(c.facts.containsKey(key))leaves.add(key);
            for(String dep:n.dependencies) {
                if(used++>=budget)return new Closure("PENDING_BUDGET",Set.of(),nodes,edges);
                edges++;queue.add(dep);
            }
        }
        // Empty member nodes are proven empty only within this complete synthetic catalog.
        return new Closure("COMPLETE",Set.copyOf(leaves),nodes,edges);
    }
    static Set<String> scanOracle(Catalog c,String action) {
        // Independent fixed-point scan; no reverse/adjacency traversal work queue.
        Set<String> needed=new HashSet<>(Set.of(action));boolean changed;
        do {changed=false;for(Node n:c.nodes.values())if(needed.contains(n.key))for(String dep:n.dependencies)changed|=needed.add(dep);}while(changed);
        needed.retainAll(c.facts.keySet());return needed;
    }
    static Prepared prepare(Catalog c,String action) {
        Closure closure=indexed(c,action,10_000);check(closure.status.equals("COMPLETE"),"complete bounded graph");
        Map<String,Fact> evidence=new TreeMap<>();for(String leaf:closure.leaves)evidence.put(leaf,c.facts.get(leaf));
        Set<String> scopes=c.actionScopes.get(action);Map<String,Long> membership=new TreeMap<>();
        for(String scope:scopes)if(c.assetScopes.contains(scope))
            membership.put(scope,Objects.requireNonNull(c.memberHeads.get(scope),"required member evidence missing"));
        return new Prepared(action,Map.copyOf(evidence),scopes,Map.copyOf(membership));
    }
    static String current(Catalog c,Prepared p) {
        for(String impact:c.unknownImpacts) if(!c.knownScopes.contains(impact)||p.scopes.contains(impact))return "UNKNOWN_SHARED_IMPACT";
        Closure current=indexed(c,p.action,10_000);
        if(!current.status.equals("COMPLETE")||!current.leaves.equals(p.evidence.keySet()))return "STALE_MEMBERS";
        for(var e:p.membershipRevisions.entrySet()) {
            if(!c.memberHeads.containsKey(e.getKey()))return "UNKNOWN_MEMBERS";
            if(!e.getValue().equals(c.memberHeads.get(e.getKey())))return "STALE_MEMBERS";
        }
        for(var e:p.evidence.entrySet()) {
            Fact now=c.facts.get(e.getKey());if(!e.getValue().equals(now))return "STALE_INPUT";
            if(now.immutableContent==null)return "MISSING_EVIDENCE";
        }
        return "REQUIRED_DEPENDENCIES_CURRENT";
    }
    static int checks;
    static void check(boolean ok,String why) {checks++;if(!ok)throw new AssertionError(why);}
    public static void main(String[] args) {
        Catalog c=catalog();
        for(String action:List.of("n3:USDT","cancel:order-A","buy:run-A","account:all")) {
            Closure candidate=indexed(c,action,10_000);check(candidate.leaves.equals(scanOracle(c,action)),"independent closure "+action);
            System.out.println("SCOPE\t"+action+"\tnecessary_leaves="+new TreeSet<>(candidate.leaves));
        }
        c.leaf("fee:BUY",null);c.leaf("quote:BUY",null);c.leaf("balance:BTC",null);
        check(current(c,prepare(c,"cancel:order-A")).equals("REQUIRED_DEPENDENCIES_CURRENT"),"unrelated buy fields block cancel");
        check(current(c,prepare(c,"buy:run-A")).equals("MISSING_EVIDENCE"),"buy needs its fee and quote");
        check(current(c,prepare(c,"n3:USDT")).equals("REQUIRED_DEPENDENCIES_CURRENT"),"unrelated BTC blocks scoped USDT");
        check(current(c,prepare(c,"account:all")).equals("MISSING_EVIDENCE"),"partial is not entire account");
        System.out.println("SCOPE_CONTROL\tmissing_buy_fee_quote_and_BTC\tUSDT_scope=current\tcancel_dependencies=current\tbuy=missing\twhole_account=missing\tno_action_permission=true");
        Prepared p=prepare(c,"n3:USDT");long global=c.globalRevision;c.newMember("BTC","external-other");
        check(c.globalRevision!=global,"naive global counter would freeze");check(current(c,p).equals("REQUIRED_DEPENDENCIES_CURRENT"),"proved unrelated member changed");
        c.newMember("USDT","new-liability");check(current(c,p).equals("STALE_MEMBERS"),"new relevant member not in old row revisions");
        p=prepare(c,"n3:USDT");c.leaf("applied:USDT",c.facts.get("applied:USDT").immutableContent);
        check(current(c,p).equals("STALE_INPUT"),"same value new fact needs current dependency");
        p=prepare(c,"n3:USDT");c.unknownImpacts.add("BTC");check(current(c,p).equals("REQUIRED_DEPENDENCIES_CURRENT"),"proven unrelated impact");
        c.unknownImpacts.add("*");check(current(c,p).equals("UNKNOWN_SHARED_IMPACT"),"unknown shared scope cannot be narrowed");
        Catalog missingHead=catalog();Prepared beforeLoss=prepare(missingHead,"n3:USDT");missingHead.memberHeads.remove("USDT");
        check(current(missingHead,beforeLoss).equals("UNKNOWN_MEMBERS"),"missing member head must not become known zero");
        Catalog unmapped=catalog();Prepared beforeUnmapped=prepare(unmapped,"n3:USDT");unmapped.unknownImpacts.add("UNMAPPED_SCOPE");
        check(current(unmapped,beforeUnmapped).equals("UNKNOWN_SHARED_IMPACT"),"unresolved impact identity cannot be ignored");
        check(indexed(c,"buy:run-A",3).status.equals("PENDING_BUDGET"),"bounded closure no false completion");
        System.out.println("SCOPE_CONTROL\tglobal_counter_overfreeze=detected\tnew_USDT_member=stale\tsame_numeric_new_fact=stale\tmissing_head=unknown\tunmapped_impact=restricted\tunknown_shared=restricted\tbudget_exhausted=pending");
        // Finite topology variation: add actual members in relevant or proved-unrelated asset scopes.
        Random random=new Random(0x6AC07L);long nodes=0,edges=0;
        for(int i=0;i<128;i++) {
            Catalog r=catalog();int count=random.nextInt(20);
            for(int j=0;j<count;j++)r.newMember(random.nextBoolean()?"USDT":"BTC","r-"+i+"-"+j);
            for(String action:List.of("n3:USDT","cancel:order-A","buy:run-A","account:all")) {
                Closure got=indexed(r,action,10_000);check(got.leaves.equals(scanOracle(r,action)),"scope oracle variation");nodes+=got.nodes;edges+=got.edges;
            }
        }
        System.out.printf("SCOPE_SUMMARY\tPASS\tchecks=%d\tseed=0x6AC07\ttopology_cases=128\taction_queries=512\tvisited_nodes=%d\tvisited_edges=%d\tproduction_complete_graph=false%n",checks,nodes,edges);
    }
}
