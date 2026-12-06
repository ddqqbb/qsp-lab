import java.math.BigInteger;
import java.util.*;

/** AC-06 restricted arithmetic candidate: fixed independent additive vectors only.
 * Exact synthetic integer quantity units; no account, source, responsibility or flow proof.
 */
public final class OrderBoundProbe {
    static final BigInteger ZERO=BigInteger.ZERO;
    static volatile int sink;
    record Vector(BigInteger free,BigInteger locked) {
        static Vector of(long f,long l){return new Vector(BigInteger.valueOf(f),BigInteger.valueOf(l));}
        Vector add(Vector v){return new Vector(free.add(v.free),locked.add(v.locked));}
        boolean nonnegative(){return free.signum()>=0&&locked.signum()>=0;}
    }
    record Event(String identity,Vector delta) {}
    record Scope(boolean completeIdentity,boolean precedenceEdges,boolean responsibilitySensitive,boolean flowAnchorRequired) {}
    static final Scope QUANTITY_ONLY=new Scope(true,false,false,false);
    enum Status { QUANTITY_ONLY_PROVEN,POSSIBLE_ILLEGAL_ORDER,UNKNOWN,PENDING }
    record Result(Status status,Vector target,Vector minimum,long work,long identities,long coordinates,int maxBits,String reason) {}
    static final class Exhausted extends RuntimeException {}
    static final class Budget {
        final long maximum;long work,identities,coordinates;int maxBits;
        Budget(long maximum){this.maximum=maximum;}
        void take(){if(work>=maximum)throw new Exhausted();work++;}
        void observe(BigInteger... values){for(BigInteger v:values){maxBits=Math.max(maxBits,v.abs().bitLength());if(maxBits>8192)throw new Exhausted();}}
    }
    static Result answer(Status status,Vector target,Vector minimum,Budget b,String reason){
        return new Result(status,target,minimum,b.work,b.identities,b.coordinates,b.maxBits,reason);
    }
    /** Each coordinate's minimum over all prefixes/all permutations is x0+sum(min(delta,0)). */
    static Result analyze(Vector start,List<Event> events,Scope scope,long workBudget){
        Budget b=new Budget(workBudget);
        try{
            b.take();b.observe(start.free,start.locked);
            if(!scope.completeIdentity||scope.precedenceEdges||scope.responsibilitySensitive||scope.flowAnchorRequired)
                return answer(Status.UNKNOWN,null,null,b,"OUTSIDE_INDEPENDENT_QUANTITY_DOMAIN");
            if(events.size()>10000)return answer(Status.PENDING,null,null,b,"EVENT_RESOURCE_LIMIT");
            BigInteger free=start.free,locked=start.locked,minFree=free,minLocked=locked;Set<String> ids=new HashSet<>();
            for(Event event:events){
                b.take();b.identities++;
                if(event.identity==null||event.identity.isBlank()||!ids.add(event.identity))
                    return answer(Status.UNKNOWN,null,null,b,"UNPROVEN_OR_DUPLICATE_IDENTITY");
                b.take();b.coordinates++;b.observe(event.delta.free);
                free=free.add(event.delta.free);if(event.delta.free.signum()<0)minFree=minFree.add(event.delta.free);b.observe(free,minFree);
                b.take();b.coordinates++;b.observe(event.delta.locked);
                locked=locked.add(event.delta.locked);if(event.delta.locked.signum()<0)minLocked=minLocked.add(event.delta.locked);b.observe(locked,minLocked);
            }
            b.take();boolean validFree=minFree.signum()>=0;b.take();boolean validLocked=minLocked.signum()>=0;
            return answer(validFree&&validLocked?Status.QUANTITY_ONLY_PROVEN:Status.POSSIBLE_ILLEGAL_ORDER,
                    new Vector(free,locked),new Vector(minFree,minLocked),b,"ALL_PERMUTATIONS_QUANTITY_COMPONENTS_ONLY");
        }catch(Exhausted exhausted){return answer(Status.PENDING,null,null,b,"BUDGET_OR_BIT_LIMIT");}
    }
    // Independent reference visits every permutation prefix, including illegal ones; no pruning/bounds.
    static final class Oracle {
        long states,permutations;boolean allLegal=true;Vector target,minimum;
        void enumerate(List<Event> events,boolean[] used,int depth,Vector current){
            states++;allLegal&=current.nonnegative();
            minimum=minimum==null?current:new Vector(minimum.free.min(current.free),minimum.locked.min(current.locked));
            if(depth==events.size()){
                permutations++;if(target==null)target=current;else require(target.equals(current),"additive terminal mismatch");return;
            }
            for(int i=0;i<events.size();i++)if(!used[i]){used[i]=true;enumerate(events,used,depth+1,current.add(events.get(i).delta));used[i]=false;}
        }
    }
    static Oracle oracle(Vector start,List<Event> events){
        require(events.size()<=6,"oracle is deliberately bounded to six events");Oracle oracle=new Oracle();
        oracle.enumerate(events,new boolean[events.size()],0,start);return oracle;
    }
    static void require(boolean yes,String why){if(!yes)throw new AssertionError(why);}
    static List<Event> events(Vector... vectors){List<Event> events=new ArrayList<>();for(int i=0;i<vectors.length;i++)events.add(new Event("e"+i,vectors[i]));return List.copyOf(events);}
    static void fixed(){
        var independent=events(Vector.of(-3,1),Vector.of(2,-2));Vector start=Vector.of(10,5);
        var legal=analyze(start,independent,QUANTITY_ONLY,100);require(legal.status==Status.QUANTITY_ONLY_PROVEN,"commuting positive case");
        require(legal.minimum.equals(Vector.of(7,3))&&legal.target.equals(Vector.of(9,4)),"exact coordinate bounds");
        var bad=analyze(Vector.of(5,0),events(Vector.of(-6,0),Vector.of(6,0)),QUANTITY_ONLY,100);
        require(bad.status==Status.POSSIBLE_ILLEGAL_ORDER&&bad.target.equals(Vector.of(5,0))&&bad.minimum.free.equals(BigInteger.valueOf(-1)),"equal-final bad prefix");
        var anchors=events(Vector.of(1,0),Vector.of(-1,0));
        require(analyze(Vector.of(10,0),anchors,QUANTITY_ONLY,100).status==Status.QUANTITY_ONLY_PROVEN,"quantity only proof");
        for(Scope unsupported:List.of(new Scope(true,true,false,false),new Scope(true,false,true,false),
                new Scope(true,false,false,true),new Scope(false,false,false,false)))
            require(analyze(start,independent,unsupported,100).status==Status.UNKNOWN,"explicit domain rejection");
        var pending=analyze(start,independent,QUANTITY_ONLY,legal.work-1);
        require(pending.status==Status.PENDING&&pending.target==null&&pending.minimum==null,"budget must not publish partial proof");
        require(analyze(start,independent,QUANTITY_ONLY,legal.work).status==Status.QUANTITY_ONLY_PROVEN,"exact sufficient budget");
        require(analyze(start,List.of(independent.get(0),independent.get(0)),QUANTITY_ONLY,100).status==Status.UNKNOWN,"dedup is a prerequisite");
        System.out.println("ORDER_BOUND_FIXED\tPASS\tcommuting=(9,4);minimum=(7,3);equal-final-bad-prefix=-1;flow-anchor/responsibility/edges/identity=>UNKNOWN;exhaustion=>PENDING");
    }
    static void properties(){
        Random random=new Random(0xAC0606L);int safe=0,unsafe=0;long states=0,permutations=0,coordinates=0,work=0;
        for(int test=0;test<200;test++){
            int n=random.nextInt(7);List<Event> events=new ArrayList<>();
            for(int i=0;i<n;i++)events.add(new Event("case-"+test+"-event-"+i,Vector.of(random.nextInt(21)-10,random.nextInt(21)-10)));
            Vector start=Vector.of(random.nextInt(26),random.nextInt(26));Oracle expected=oracle(start,events);
            Result actual=analyze(start,events,QUANTITY_ONLY,10000);
            require((actual.status==Status.QUANTITY_ONLY_PROVEN)==expected.allLegal,"universal legality case "+test);
            require(actual.target.equals(expected.target)&&actual.minimum.equals(expected.minimum),"target/minimum oracle case "+test);
            require(actual.coordinates==2L*n&&actual.identities==n&&actual.work==3L*n+3,"linear accounting");
            if(expected.allLegal)safe++;else unsafe++;states+=expected.states;permutations+=expected.permutations;coordinates+=actual.coordinates;work+=actual.work;
        }
        require(safe>0&&unsafe>0,"both outcomes covered");
        System.out.printf(Locale.ROOT,"ORDER_BOUND_ORACLE\tPASS\tseed=0xAC0606;cases=200;safe=%d;unsafe=%d;prefix-states=%d;permutations=%d;linear-coordinate-updates=%d;total-linear-work=%d%n",safe,unsafe,states,permutations,coordinates,work);
    }
    static void benchmark(int n,boolean exhaustive){
        List<Event> events=new ArrayList<>();for(int i=0;i<n;i++)events.add(new Event("bench-"+i,Vector.of(i%2==0?-1:1,i%2==0?1:-1)));
        Vector start=Vector.of(n,n);int warmups=2,samples=7;long[] linear=new long[samples],brute=new long[samples];Result result=null;Oracle expected=null;
        for(int i=0;i<warmups;i++){sink^=analyze(start,events,QUANTITY_ONLY,10000).status.hashCode();if(exhaustive)sink^=(int)oracle(start,events).states;}
        for(int i=0;i<samples;i++){
            long began=System.nanoTime();result=analyze(start,events,QUANTITY_ONLY,10000);linear[i]=System.nanoTime()-began;
            require(result.status==Status.QUANTITY_ONLY_PROVEN,"benchmark quantity proof");sink^=result.target.hashCode();
            if(exhaustive){began=System.nanoTime();expected=oracle(start,events);brute[i]=System.nanoTime()-began;require(expected.allLegal&&result.minimum.equals(expected.minimum),"benchmark oracle");}
        }
        Arrays.sort(linear);Arrays.sort(brute);
        System.out.printf(Locale.ROOT,"ORDER_BOUND_BENCH\tn=%d;linear-work=%d;coordinate-updates=%d;maxBits=%d;oracle-prefix-states=%s;warmups=2;samples=7;linear-medianNs=%d;linear-minNs=%d;linear-maxNs=%d;oracle-medianNs=%s%n",
            n,result.work,result.coordinates,result.maxBits,exhaustive?Long.toString(expected.states):"NOT_RUN",linear[3],linear[0],linear[6],exhaustive?Long.toString(brute[3]):"NOT_RUN");
    }
    public static void main(String[] args){fixed();properties();benchmark(6,true);benchmark(1000,false);}
}
