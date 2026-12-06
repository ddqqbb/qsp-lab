import java.nio.file.*;
import java.util.*;

/** Directed probes plus independently handwritten fixture expectations.
 * Only LIVE uses RoundGate; BT rows are explicitly left to the owner's BT probe.
 */
public final class LogicProbe {
    private static int assertions;
    private static void check(boolean value,String why) { assertions++; if(!value) throw new AssertionError(why); }
    private static void row(String id,String detail) { System.out.println("LOGIC\t"+id+"\tPASS;"+detail); }
    private static RoundGate gate() { return new RoundGate("synthetic-scope","fixed-revision-1",0,15); }
    private static void directed() {
        RoundGate g=gate(); RoundGate.Context first=g.activate(0);
        check(first!=null && g.activate(15)==null,"scope overlap");
        check(g.finish(first,16,true,true)==RoundGate.Outcome.EXPIRED,"expired old round accepted");
        check(g.activate(16)==null && g.view().missedPoints()==1,"16 caught up missed15");
        check(g.activate(30).key().scheduledAt()==30,"next fixed point");
        row("crossed-window","00 remains open across15;close16;no catchup15;next30");

        g=gate(); RoundGate.Context delayed=g.activate(3);
        check(delayed.key().scheduledAt()==0 && delayed.evaluationAtUs()==3 && delayed.deadlineUs()==15,"delayed time distorted");
        check(g.finish(delayed,15,true,true)==RoundGate.Outcome.EXPIRED,"deadline equality accepted");
        row("actual-time","late-start retained evaluation=3;fixed expiry=15;equal expired");

        g=gate(); RoundGate.Context old=g.activate(0); g.changeControl(1);
        check(g.finish(old,2,true,true)==RoundGate.Outcome.CONTROL_CHANGED,"control generation ignored");
        check(g.activate(15)!=null,"direction change incorrectly stopped observation");
        RoundGate.Context current=g.view().active();
        check(g.finish(old,16,true,true)==RoundGate.Outcome.STALE_CONTEXT && g.view().active()==current,"old completion closed new key");
        check(g.finish(current,17,true,false)==RoundGate.Outcome.CLOSED_REJECTED,"final control check ignored");
        row("context-binding","old control rejected;future observations continue;old completion cannot close new key");

        g=gate(); old=g.activate(0);
        check(g.finish(old,1,false,true)==RoundGate.Outcome.RESULT_UNKNOWN,"unknown closed path");
        check(g.activate(15)==null && g.view().active()==old,"thread/Future cancellation inferred closure");
        g.fenceExecution(16);
        check(g.activate(17)==null,"epoch fence alone released path");
        check(g.finish(old,18,true,true)==RoundGate.Outcome.EXECUTION_FENCED,"old execution generation published");
        check(g.activate(18)==null && g.activate(30)!=null,"fence catchup");
        row("unknown-and-fence","unknown/cancel retains slot;epoch blocks commit but requires explicit closure");

        g=gate(); first=g.activate(0); g.finish(first,1,true,true); g.pause(10); g.resume(16);
        check(g.activate(16)==null && g.activate(30)!=null,"resume catchup missed15");
        g=gate(); first=g.activate(0); g.finish(first,1,true,true); g.pause(16); g.resume(17);
        check(g.activate(17)==null,"conservative mid-window pause interpretation");
        row("pause","pause10/resume16 misses15;mid-window pause explicitly conservative");

        g=gate(); check(g.activate(1_500_000_003L).key().scheduledAt()==1_500_000_000L,"long gap grid drift");
        check(g.view().missedPoints()==100_000_000L,"gap cursor count");
        check(g.anchorUs()==0 && g.intervalUs()==15,"fixed plan mutated");
        boolean backwards=false; try { g.activate(1); } catch(IllegalArgumentException expected) { backwards=true; }
        check(backwards,"clock regression silently accepted");
        boolean interval=false; try { new RoundGate("s","r",0,0); } catch(IllegalArgumentException expected) { interval=true; }
        boolean overflow=false; try { new RoundGate("s","r",Long.MAX_VALUE,1); } catch(ArithmeticException expected) { overflow=true; }
        check(interval && overflow,"invalid exact plan accepted");
        row("bounded-cursor","100000000 expired points represented by cursor/count;immutable plan;regression/overflow rejected");
    }
    private static String perform(RoundGate g,String event,RoundGate.Context[] last) {
        String[] parts=event.split("@",-1); if(parts.length!=2) throw new IllegalArgumentException(event);
        long now=Long.parseLong(parts[1]);
        return switch(parts[0]) {
            case "WAKE" -> {
                RoundGate.Context context=g.activate(now);
                if(context==null) yield "NONE";
                last[0]=context;
                yield "ADMIT:"+context.key().scheduledAt()+":"+context.evaluationAtUs()+":"+context.deadlineUs();
            }
            case "CLOSE" -> g.finish(last[0],now,true,true).name();
            case "UNKNOWN","EXIT" -> g.finish(last[0],now,false,true).name();
            case "PAUSE" -> { g.pause(now); yield "PAUSED"; }
            case "RESUME" -> { g.resume(now); yield "RESUMED"; }
            // Only the deadline predicate is requested here: this does not grant full eligibility.
            case "CANDIDATE" -> now<last[0].deadlineUs()?"VALID":"EXPIRED";
            default -> throw new IllegalArgumentException("unsupported fixture event "+event);
        };
    }
    private static void fixtures(Path path) throws Exception {
        int live=0,btDeferred=0;
        for(String line:Files.readAllLines(path)) {
            if(line.isBlank() || line.startsWith("#")) continue;
            String[] f=line.split("\t",-1); check(f.length==7,"fixture column count");
            if(f[1].equals("BT")) { btDeferred++; continue; }
            check(f[1].equals("LIVE"),"unknown fixture clock domain");
            RoundGate g=new RoundGate("fixture/"+f[0],"fixed-1",Long.parseLong(f[2]),Long.parseLong(f[3]));
            RoundGate.Context[] last={null}; List<String> actual=new ArrayList<>();
            for(String e:f[4].split(";")) actual.add(perform(g,e,last));
            String trace=String.join(";",actual);
            check(trace.equals(f[5]),f[0]+" trace expected="+f[5]+" actual="+trace);
            check(g.view().missedPoints()==Long.parseLong(f[6]),f[0]+" missed count");
            row("fixture/"+f[0],trace+";missed="+g.view().missedPoints()); live++;
        }
        System.out.println("LOGIC\tFIXTURES\tLIVE="+live+";BT_DEFERRED_TO_OWNER="+btDeferred+";not-counted-as-gate-PASS");
    }
    public static void main(String[] args) throws Exception {
        directed(); fixtures(Path.of(args.length==0?"fixtures/lab-08/expected.tsv":args[0]));
        System.out.println("LOGIC\tCOMPLETE\tassertions="+assertions+";model-only;no-durable-closure-claim");
    }
}
