import java.math.BigInteger;
import java.util.*;

/** PF-22 synthetic pure arithmetic. No source/ownership authority or asset units are inferred. */
public final class AllocationProbe {
    static final BigInteger Z=BigInteger.ZERO, O=BigInteger.ONE;
    static final ThreadLocal<Stats> ACTIVE=new ThreadLocal<>();
    static volatile int sink;
    static final class Stats {
        long trackedSteps, quotaDivisions, comparisons,lcmSteps; int maxBits,lcmBits;
        void see(BigInteger... xs) {
            trackedSteps++; // Instrumentation checkpoints, not all JVM/BigInteger operations.
            for(BigInteger x:xs){maxBits=Math.max(maxBits,x.abs().bitLength());
                if(x.abs().bitLength()>65536)throw new IllegalArgumentException("RESOURCE_LIMIT_BITS");}
        }
    }
    static void see(BigInteger... xs){Stats s=ACTIVE.get();if(s!=null)s.see(xs);}
    static BigInteger product(BigInteger a,BigInteger b){BigInteger v=a.multiply(b);see(v);return v;}
    record R(BigInteger n,BigInteger d) implements Comparable<R> {
        R {see(n,d);if(d.signum()==0)throw new IllegalArgumentException("zero denominator");
            if(d.signum()<0){n=n.negate();d=d.negate();}BigInteger g=n.gcd(d);n=n.divide(g);d=d.divide(g);}
        static R of(long n){return new R(BigInteger.valueOf(n),O);}
        static R of(long n,long d){return new R(BigInteger.valueOf(n),BigInteger.valueOf(d));}
        R add(R b){return new R(product(n,b.d).add(product(b.n,d)),product(d,b.d));}
        R sub(R b){return add(new R(b.n.negate(),b.d));}
        R mul(R b){return new R(product(n,b.n),product(d,b.d));}
        R div(R b){return new R(product(n,b.d),product(d,b.n));}
        R abs(){return new R(n.abs(),d);}
        BigInteger floor(){if(n.signum()<0)throw new IllegalArgumentException("nonnegative quota required");return n.divide(d);}
        public int compareTo(R b){BigInteger l=n.multiply(b.d),r=b.n.multiply(d);see(l,r);return l.compareTo(r);}
        public String toString(){return d.equals(O)?n.toString():n+"/"+d;}
    }
    record Member(String identity,int ordinal,R weight) {}
    enum Mode { RATIONAL,INTEGER }
    record Input(BigInteger magnitude,int sign,int positive) {}
    record Result(SortedMap<String,BigInteger> units,Stats stats) {}
    static void require(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static Input validate(List<Member> members,R amount,R unit,boolean refundAuthorized){
        if(members.isEmpty()||members.size()>2048)throw new IllegalArgumentException("UNKNOWN_SET_OR_RESOURCE_LIMIT");
        if(unit==null||unit.n.signum()<=0)throw new IllegalArgumentException("UNKNOWN_UNIT");
        if(amount.n.signum()<0&&!refundAuthorized)throw new IllegalArgumentException("UNPROVEN_REFUND");
        Set<String> ids=new HashSet<>();Set<Integer> ordinals=new HashSet<>();int positive=0;
        for(Member m:members){see(m.weight.n,m.weight.d);
            if(m.identity==null||!ids.add(m.identity)||!ordinals.add(m.ordinal)||m.weight.n.signum()<0)
                throw new IllegalArgumentException("UNKNOWN_IDENTITY_ORDINAL_WEIGHT");
            if(m.weight.n.signum()>0)positive++;}
        if(positive==0)throw new IllegalArgumentException("ZERO_TOTAL_WEIGHT");
        R number=amount.abs().div(unit);
        if(!number.d.equals(O))throw new IllegalArgumentException("NONINTEGRAL_ASSET_UNITS");
        return new Input(number.n,amount.n.signum(),positive);
    }
    static Result allocate(Mode mode,List<Member> members,R amount,R unit,boolean refundAuthorized){
        Stats stats=new Stats();ACTIVE.set(stats);
        try{
            Input in=validate(members,amount,unit,refundAuthorized);
            return new Result(mode==Mode.RATIONAL?reference(members,in,stats):integer(members,in,stats),stats);
        }finally{ACTIVE.remove();}
    }
    // Independent reference: form exact rational quotas, subtract their floors, compare ratios.
    static SortedMap<String,BigInteger> reference(List<Member> members,Input in,Stats stats){
        R sum=R.of(0);for(Member member:members)sum=sum.add(member.weight);
        int size=members.size();BigInteger[] base=new BigInteger[size];R[] remainder=new R[size];
        ArrayList<Integer> rank=new ArrayList<>();BigInteger floorSum=Z;
        for(int i=0;i<size;i++){
            R quota=new R(in.magnitude,O).mul(members.get(i).weight).div(sum);
            stats.quotaDivisions++;base[i]=quota.floor();remainder[i]=quota.sub(new R(base[i],O));
            floorSum=floorSum.add(base[i]);see(floorSum);if(members.get(i).weight.n.signum()>0)rank.add(i);
        }
        BigInteger residual=in.magnitude.subtract(floorSum);see(residual);
        require(residual.signum()>=0&&residual.compareTo(BigInteger.valueOf(in.positive))<0,"reference remainder count");
        rank.sort((i,j)->{stats.comparisons++;int c=remainder[j].compareTo(remainder[i]);
            return c!=0?c:Integer.compare(members.get(i).ordinal,members.get(j).ordinal);});
        for(int i=0;i<residual.intValueExact();i++)base[rank.get(i)]=base[rank.get(i)].add(O);
        TreeMap<String,BigInteger> out=new TreeMap<>();BigInteger total=Z;
        for(int i=0;i<size;i++){BigInteger v=base[i].multiply(BigInteger.valueOf(in.sign));out.put(members.get(i).identity,v);total=total.add(v);}
        require(total.equals(in.magnitude.multiply(BigInteger.valueOf(in.sign))),"reference conservation");return out;
    }
    // Candidate: common exact integer weights give a common remainder denominator, so no ratio sort.
    static SortedMap<String,BigInteger> integer(List<Member> members,Input in,Stats stats){
        BigInteger lcm=O;
        for(Member member:members){stats.lcmSteps++;lcm=lcm.divide(lcm.gcd(member.weight.d)).multiply(member.weight.d);see(lcm);}
        stats.lcmBits=lcm.bitLength();int size=members.size();BigInteger[] weight=new BigInteger[size];BigInteger sum=Z;
        for(int i=0;i<size;i++){R w=members.get(i).weight;weight[i]=w.n.multiply(lcm.divide(w.d));sum=sum.add(weight[i]);see(weight[i],sum);}
        BigInteger[] base=new BigInteger[size],remainder=new BigInteger[size];List<Integer> rank=new ArrayList<>();BigInteger floorSum=Z;
        for(int i=0;i<size;i++){
            BigInteger numerator=in.magnitude.multiply(weight[i]);see(numerator,sum);stats.quotaDivisions++;
            BigInteger[] qr=numerator.divideAndRemainder(sum);base[i]=qr[0];remainder[i]=qr[1];floorSum=floorSum.add(base[i]);see(qr[0],qr[1],floorSum);
            if(weight[i].signum()>0)rank.add(i);
        }
        BigInteger residual=in.magnitude.subtract(floorSum);see(residual);
        require(residual.signum()>=0&&residual.compareTo(BigInteger.valueOf(in.positive))<0,"integer remainder count");
        rank.sort((i,j)->{stats.comparisons++;int c=remainder[j].compareTo(remainder[i]);
            return c!=0?c:Integer.compare(members.get(i).ordinal,members.get(j).ordinal);});
        for(int i=0;i<residual.intValueExact();i++)base[rank.get(i)]=base[rank.get(i)].add(O);
        TreeMap<String,BigInteger> out=new TreeMap<>();BigInteger total=Z;
        for(int i=0;i<size;i++){BigInteger v=base[i].multiply(BigInteger.valueOf(in.sign));out.put(members.get(i).identity,v);total=total.add(v);}
        require(total.equals(in.magnitude.multiply(BigInteger.valueOf(in.sign))),"integer conservation");return out;
    }
    static List<Member> weights(long... weights){List<Member> out=new ArrayList<>();for(int i=0;i<weights.length;i++)out.add(new Member("m"+i,i,R.of(weights[i])));return List.copyOf(out);}
    static SortedMap<String,BigInteger> alloc(List<Member> m,long n){return allocate(Mode.INTEGER,m,R.of(n),R.of(1),false).units;}
    static void rejected(String label,Runnable action){boolean failed=false;try{action.run();}catch(IllegalArgumentException e){failed=true;}
        require(failed,"must reject "+label);}
    static void fixed(){
        List<Member> equal=weights(1,1,1);R unit=R.of(1,100000),amount=R.of(5,100000);
        var target=allocate(Mode.INTEGER,equal,amount,unit,false).units;
        require(target.equals(new TreeMap<>(Map.of("m0",BigInteger.TWO,"m1",BigInteger.TWO,"m2",O))),"PF22 equal tie");
        require(alloc(weights(0,1,0),5).get("m0").equals(Z),"zero weight never selected");
        require(alloc(equal,0).values().stream().allMatch(v->v.signum()==0),"zero total fee");
        rejected("missing unit",()->allocate(Mode.INTEGER,equal,amount,null,false));
        rejected("noninteger amount",()->allocate(Mode.INTEGER,equal,R.of(1,3),R.of(1,10),false));
        rejected("unproven refund",()->allocate(Mode.INTEGER,equal,R.of(-5),R.of(1),false));
        rejected("all zero weights",()->allocate(Mode.INTEGER,weights(0,0),R.of(5),R.of(1),false));
        rejected("duplicate ordinal",()->allocate(Mode.INTEGER,List.of(new Member("a",0,R.of(1)),new Member("b",0,R.of(1))),R.of(1),R.of(1),false));
        var refund=allocate(Mode.INTEGER,equal,R.of(-5),R.of(1),true).units;
        for(String id:target.keySet())require(refund.get(id).equals(target.get(id).negate()),"authorized proportional refund");
        R price=R.of(300),total=R.of(0);List<R> values=new ArrayList<>();
        for(BigInteger n:target.values()){R value=new R(n,O).mul(unit).mul(price);values.add(value);total=total.add(value);}
        require(total.equals(amount.mul(price)),"BNB quantity/value conservation");
        require(!values.get(0).equals(amount.mul(price).div(R.of(3))),"independently proportional value mismatches actual units");
        System.out.println("ALLOC_FIXED\tPASS\ttie=2,2,1;zero-weight=0;invalid-unit/ordinal/refund-rejected;BNB-values="+values);
    }
    static void properties(){
        Random random=new Random(0xA110CA7EL);int checks=0;
        for(int test=0;test<1000;test++){
            int size=1+random.nextInt(40);List<Member> members=new ArrayList<>();
            for(int i=0;i<size;i++)members.add(new Member("member-"+i,3*i+7,R.of(i==0?1+random.nextInt(100):random.nextInt(101),1+random.nextInt(97))));
            R unit=R.of(1,100000);int n=random.nextInt(200001);R amount=R.of(n,100000);
            var ref=allocate(Mode.RATIONAL,members,amount,unit,false).units;var candidate=allocate(Mode.INTEGER,members,amount,unit,false).units;
            require(ref.equals(candidate),"reference disagreement at seed case "+test);checks++;
            Collections.shuffle(members,random);require(candidate.equals(allocate(Mode.INTEGER,members,amount,unit,false).units),"arrival order");checks++;
            for(Member member:members)if(member.weight.n.signum()==0)require(candidate.get(member.identity).signum()==0,"zero target");
        }
        System.out.println("ALLOC_PROPERTY\tPASS\tseed=0xA110CA7E;cases=1000;algorithm/permutation-checks="+checks);
    }
    static void correction(){
        int searched=0;boolean found=false;
        outer:for(int a=1;a<=6;a++)for(int b=1;b<=6;b++)for(int c=1;c<=6;c++)for(int n=1;n<=12;n++){
            searched++;var members=weights(a,b,c);var before=alloc(members,n);var after=alloc(members,n+1);
            if(after.get("m0").compareTo(before.get("m0"))<0){
                var delta=new TreeMap<String,BigInteger>();for(String id:before.keySet())delta.put(id,after.get(id).subtract(before.get(id)));
                var wronglyAllocatedDelta=alloc(members,1);require(!delta.equals(wronglyAllocatedDelta),"delta counterexample");
                var updated=new TreeMap<String,BigInteger>();for(String id:before.keySet())updated.put(id,before.get(id).add(delta.get(id)));
                require(updated.equals(after),"full targets then difference");
                System.out.println("ALLOC_COUNTEREXAMPLE\tDETECTED\tweights="+a+":"+b+":"+c+";units="+n+"->"+(n+1)+";before="+before+";after="+after+";target-delta="+delta+";allocate-delta="+wronglyAllocatedDelta+";search-cases="+searched);
                found=true;break outer;
            }
        }
        require(found,"bounded Alabama counterexample not found");
    }
    static List<Member> benchmarkMembers(int count,boolean coprime){
        ArrayList<Member> out=new ArrayList<>();BigInteger prime=BigInteger.valueOf(1000000);
        for(int i=0;i<count;i++){
            BigInteger denominator=coprime?(prime=prime.nextProbablePrime()):BigInteger.TEN.pow(i%9);
            out.add(new Member("bench-"+i,i,new R(BigInteger.valueOf(1+i%101),denominator)));
        }
        return List.copyOf(out);
    }
    static void benchmarks(){
        System.out.println("ALLOC_BENCH\tcase\tmembers\tmode\tN_digits\ttrackedSteps\tquotaDivisions\tremainderComparisons\tmaxBits\tlcmBits\tlcmSteps\twarmups\tsamples\tmedianNs\tminNs\tmaxNs");
        for(boolean coprime:new boolean[]{false,true}){
            List<Member> members=benchmarkMembers(coprime?256:1024,coprime);R amount=new R(BigInteger.TEN.pow(80).add(BigInteger.valueOf(19)),O);
            var expected=allocate(Mode.RATIONAL,members,amount,R.of(1),false).units;
            for(Mode mode:Mode.values()){
                for(int i=0;i<2;i++)sink^=allocate(mode,members,amount,R.of(1),false).units.hashCode();
                long[] ns=new long[5];Stats stats=null;
                for(int i=0;i<ns.length;i++){
                    long start=System.nanoTime();var result=allocate(mode,members,amount,R.of(1),false);ns[i]=System.nanoTime()-start;
                    require(result.units.equals(expected),"benchmark mismatch");stats=result.stats;sink^=result.units.hashCode();
                }
                Arrays.sort(ns);System.out.printf(Locale.ROOT,"ALLOC_BENCH\t%s\t%d\t%s\t81\t%d\t%d\t%d\t%d\t%d\t%d\t2\t5\t%d\t%d\t%d%n",
                    coprime?"coprime-denominators":"decimal-weights",members.size(),mode,stats.trackedSteps,stats.quotaDivisions,stats.comparisons,stats.maxBits,stats.lcmBits,stats.lcmSteps,ns[2],ns[0],ns[4]);
            }
        }
    }
    public static void main(String[] args){fixed();properties();correction();benchmarks();}
}
