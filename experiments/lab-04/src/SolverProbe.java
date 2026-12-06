import java.nio.file.*;
import java.math.BigInteger;
import java.util.*;

/** Java algorithms are checked against a separate Python Fraction exhaustive oracle. */
public final class SolverProbe {
    static volatile int sink;
    static void check(boolean ok,String why){if(!ok)throw new AssertionError(why);}
    static ExactExit.Q q(String s){return ExactExit.Q.parse(s);}
    static ExactExit.Meter meter(long limit){return new ExactExit.Meter(limit,16384,10_000_000_000L);}
    static ExactExit.Model model(String line){return ExactExit.parse(line.split("\\t"));}
    static String price(ExactExit.Result r){return r.price()==null?"-":r.price().toString();}
    static void fixtures(Path path)throws Exception{
        int cases=0,checks=0;long[] work=new long[3],visits=new long[3];int bits=0;
        for(String line:Files.readAllLines(path)){
            if(line.isBlank()||line.startsWith("#"))continue;
            String[] x=line.split("\\t");check(x.length==17,"TSV columns");var b=ExactExit.parse(x);cases++;
            for(var mode:ExactExit.Mode.values()){
                var r=ExactExit.solve(b,mode,meter(200_000));
                check(r.status().equals(x[15]),b.id()+" "+mode+" expected="+x[15]+" actual="+r.status()+" reason="+r.reason());
                String expected=x[16].equals("-")?"-":q(x[16]).toString();
                check(price(r).equals(expected),b.id()+" "+mode+" expected="+expected+" actual="+price(r));
                work[mode.ordinal()]+=r.meter().work;visits[mode.ordinal()]+=r.meter().visited;
                bits=Math.max(bits,r.meter().maxBits);checks++;
            }
        }
        System.out.println("ORACLE\tPASS\tcases="+cases+";algorithm-checks="+checks+";max-intermediate-bits="+bits);
        for(var mode:ExactExit.Mode.values())System.out.println("ORACLE_COST\t"+mode+"\twork="+work[mode.ordinal()]+";visited="+visits[mode.ordinal()]);
    }
    static ExactExit.Model saw(){return model("saw\tPROFIT\t0\t1/100\t999/10\t1\t501/5\t1\t1\t99\t9/10\t-\t-\t-\t0~20000~1/1000,0,1/10");}
    static void negativeControls(){
        var b=saw();var m=meter(4096);BigInteger lo=b.ceilGrid(b.lower()),hi=b.floorGrid(b.upper());
        while(lo.compareTo(hi)<0){BigInteger mid=lo.add(hi).shiftRight(1);
            if(ExactExit.quotePass(b,b.price(mid),m))hi=mid;else lo=mid.add(BigInteger.ONE);}
        var wrong=b.price(lo);var correct=ExactExit.solve(b,ExactExit.Mode.STRUCTURED,meter(4096));
        check(wrong.equals(q("1001/10"))&&correct.price().equals(q("100")),"blind binary negative control");
        check(!ExactExit.quotePass(b,b.price(lo.subtract(BigInteger.ONE)),m),"previous tick is false yet insufficient");
        System.out.println("COUNTEREXAMPLE\tblind-binary\tDETECTED\treturned=100.10;previous=100.09-fails;true-minimum=100");
        var bid=q("10001/100");var chosen=b.price(b.ceilGrid(ExactExit.max(correct.price(),bid)));
        check(chosen.equals(bid)&&!ExactExit.quotePass(b,chosen,meter(4096)),"final bid must be rechecked");
        System.out.println("QUOTE\tPASS\tminimum=100;bid=100.01;chosen=100.01;exact-result=BLOCKED;no-repricing");
    }
    static void limits(){
        var b=saw();
        var work=ExactExit.solve(b,ExactExit.Mode.STRUCTURED,meter(1));
        check(work.status().equals("RESOURCE_LIMIT")&&work.price()==null,"work exhaustion");
        var bits=ExactExit.solve(b,ExactExit.Mode.STRUCTURED,new ExactExit.Meter(4096,8,10_000_000_000L));
        check(bits.status().equals("RESOURCE_LIMIT")&&bits.reason().equals("INTEGER_LENGTH"),"bit exhaustion");
        var deadline=ExactExit.solve(b,ExactExit.Mode.STRUCTURED,new ExactExit.Meter(4096,16384,0));
        check(deadline.status().equals("RESOURCE_LIMIT")&&deadline.reason().equals("DEADLINE"),"deadline");
        var unbounded=model("unbounded\tPROFIT\t0\t1\t0\t0\t-\t0\t1\t1\t1\t-\t-\t-\t0~10000~0,0,0");
        var unknown=ExactExit.solve(unbounded,ExactExit.Mode.STRUCTURED,meter(4096));
        check(unknown.status().equals("UNKNOWN"),"no invented upper bound");
        boolean exponentRejected=false;
        try{q("1e100000000");}catch(IllegalArgumentException expected){exponentRejected=true;}
        check(exponentRejected,"exponent must be rejected before large allocation");
        System.out.println("LIMITS\tPASS\twork/bit/deadline=>RESOURCE_LIMIT;unproven-domain=>UNKNOWN;executable-price=none");
    }
    record Bench(String id,ExactExit.Model b,String expected){}
    static List<Bench> benches(){return List.of(
        new Bench("ordinary-quantized",model("ordinary\tPROFIT\t0\t1/10000\t1\t1\t1002\t1\t1\t999\t1\t-\t-\t-\t0~20000000~1/1000,0,1/10"),"10011/10"),
        new Bench("affine",model("affine\tPROFIT\t0\t1/10000\t1\t1\t1002\t1\t1\t999\t1\t-\t-\t-\t0~20000000~1/1000,0,0"),"10010011/10000"),
        new Bench("aligned-adversarial",model("aligned\tPROFIT\t0\t1\t1\t1\t10001\t1\t1\t1/2\t1/2\t-\t-\t-\t0~10001~9999/10000,0,1"),"10000"),
        new Bench("unaligned-resource",model("unaligned\tPROFIT\t0\t1/10\t1\t1\t1000000\t1\t1\t1/2\t1/2\t-\t-\t-\t0~10000000~999999/1000000,0,1"),"RESOURCE_LIMIT"),
        new Bench("wide-rational",model("wide\tPROFIT\t0\t1/100\t1\t1\t2000\t1\t1\t999\t100000000000000000000000000000000000000000000000001/100000000000000000000000000000000000000000000000000\t-\t-\t-\t0~200000~0,0,0"),"100001/100")
    );}
    static void benchmarks(){
        System.out.println("BENCH\tcase\tmode\tbudget\tstatus\tprice\twork\tscenarioValues\ttermValues\tproofs\tdomainChecks\tvisited\tarithmeticOps\tmaxBits\talignedProofs\twarmups\tsamples\tmedianNs\tminNs\tmaxNs");
        for(Bench bench:benches())for(var mode:ExactExit.Mode.values())for(long budget:new long[]{4096,200_000}){
            // This deliberately bounded stress case is never resumed with a fresh budget.
            if(bench.expected.equals("RESOURCE_LIMIT")&&budget!=4096)continue;
            int warmups=2,samples=7;
            for(int i=0;i<warmups;i++){var r=ExactExit.solve(bench.b,mode,meter(budget));sink^=r.status().hashCode();}
            long[] times=new long[samples];ExactExit.Result first=null;
            for(int i=0;i<samples;i++){
                long start=System.nanoTime();var r=ExactExit.solve(bench.b,mode,meter(budget));times[i]=System.nanoTime()-start;
                if(first==null)first=r;
                else check(r.status().equals(first.status())&&price(r).equals(price(first))&&r.meter().work==first.meter().work,"unstable deterministic budget");
                sink^=r.status().hashCode();
            }
            if(first.status().equals("FOUND"))check(price(first).equals(bench.expected),"benchmark exact answer "+bench.id);
            else check(first.status().equals("RESOURCE_LIMIT"),"benchmark unexpected result "+bench.id+" "+first.status());
            if(budget==200_000)check(first.status().equals("FOUND"),"finite comparison budget must finish");
            if(bench.expected.equals("RESOURCE_LIMIT"))check(first.status().equals("RESOURCE_LIMIT"),"stress must not invent minimum");
            Arrays.sort(times);var m=first.meter();
            System.out.printf(Locale.ROOT,"BENCH\t%s\t%s\t%d\t%s\t%s\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d%n",bench.id,mode,budget,
                first.status(),price(first),m.work,m.scenarioValues,m.termValues,m.proofs,m.domainChecks,m.visited,m.arithmetic,m.maxBits,m.alignedProofs,warmups,samples,times[samples/2],times[0],times[samples-1]);
        }
    }
    public static void main(String[] args)throws Exception{
        fixtures(Path.of(args.length==0?"fixtures/lab-04/cases.tsv":args[0]));negativeControls();limits();benchmarks();
    }
}
