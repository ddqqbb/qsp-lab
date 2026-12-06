import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Small real-thread counterexamples. Round closure is explicit in-memory evidence, never DB proof.
 * Latches establish ordering; no sleep duration is used to infer exclusion or successful cancellation.
 */
public final class RuntimeProbe {
    private int checks;
    private void check(boolean condition,String reason) {
        checks++; if(!condition) throw new AssertionError(reason);
    }
    private static void await(CountDownLatch latch) {
        try {
            if(!latch.await(5,TimeUnit.SECONDS)) throw new AssertionError("probe latch deadline");
        } catch(InterruptedException e) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("probe interrupted",e);
        }
    }
    private void drained(SharedPool pool,int accepted,AtomicInteger ran) throws InterruptedException {
        check(pool.awaitIdle(5_000),"accepted jobs did not drain");
        SharedPool.Snapshot s=pool.snapshot();
        check(s.accepted()==accepted && s.completed()==accepted && ran.get()==accepted,
                "accepted job lost, duplicated, or not run");
        check(s.failed()==0 && pool.failure().isEmpty(),"worker exception");
        check(s.active()==0 && s.queued()==0 && s.connections()==0 && s.bytes()==0,
                "resources retained after drain");
    }
    private void occupiedWorkers(SharedPool.Policy policy) throws Exception {
        CountDownLatch release=new CountDownLatch(1), started=new CountDownLatch(policy==SharedPool.Policy.FIFO?4:1);
        CountDownLatch essential=new CountDownLatch(1);
        AtomicInteger ran=new AtomicInteger();
        try(SharedPool pool=new SharedPool(policy,4,2,32,1_024)) {
            SharedPool.Snapshot occupied;
            try {
                for(int i=0;i<4;i++) check(pool.offer("blocked-bg-"+i,SharedPool.Kind.DISPLAY,0,16,
                        () -> { started.countDown(); await(release); ran.incrementAndGet(); }),"background rejected");
                await(started);
                check(pool.offer("fact",SharedPool.Kind.ESSENTIAL,0,16,
                        () -> { ran.incrementAndGet(); essential.countDown(); }),"essential rejected");
                if(policy==SharedPool.Policy.FIFO) {
                    occupied=pool.snapshot();
                    check(occupied.active()==4 && occupied.backgroundActive()==4 && occupied.queued()==1,
                            "FIFO did not retain essential behind four occupied workers");
                    check(essential.getCount()==1,"FIFO essential started while all workers were held");
                } else {
                    await(essential); occupied=pool.snapshot();
                    check(occupied.backgroundActive()==1 && occupied.peakBackgroundActive()==1,
                            "background concurrency reservation failed");
                    check(release.getCount()==1 && occupied.queued()==3,
                            "essential progress was not observed while background remained blocked");
                }
                check(occupied.connections()==0,"no-connection counterexample used a connection");
            } finally { release.countDown(); }
            await(essential); drained(pool,5,ran);
            System.out.println("RUNTIME\toccupied-workers/"+policy+"\tPASS;observedActive="+occupied.active()
                    +";observedQueued="+occupied.queued()+";backgroundLimit="+occupied.peakBackgroundActive()
                    +";essentialBeforeRelease="+(policy==SharedPool.Policy.RESERVED)
                    +";nonpreemptive;no-strict-latency-claim");
        }
    }
    private void cancellationIsNotClosure() throws Exception {
        long second=1_000_000;
        RoundGate gate=new RoundGate("cancelled-scope","fixed-1",0,15*second);
        RoundGate.Context original=gate.activate(0);
        check(original!=null,"initial round absent");
        CountDownLatch started=new CountDownLatch(1), release=new CountDownLatch(1), exited=new CountDownLatch(1);
        AtomicBoolean interrupted=new AtomicBoolean();
        FutureTask<Void> future=new FutureTask<>(() -> {
            started.countDown();
            try { release.await(); }
            catch(InterruptedException expected) { interrupted.set(true); Thread.currentThread().interrupt(); }
            finally { exited.countDown(); }
            return null;
        });
        Thread worker=Thread.ofPlatform().daemon(true).name("lab08-cancelled-round").start(future);
        try {
            await(started); check(future.cancel(true),"running Future did not accept cancellation");
            await(exited); worker.join(2_000);
            check(!worker.isAlive() && interrupted.get() && future.isCancelled(),"actual cancellation/exit missing");
            check(gate.view().active()==original,"thread exit released model authority");
            check(gate.finish(original,16*second,false,true)==RoundGate.Outcome.RESULT_UNKNOWN,
                    "unknown result turned into closure");
            check(gate.activate(16*second)==null && gate.view().active()==original,"unknown allowed same-scope overlap");

            RoundGate independent=new RoundGate("independent-scope","fixed-1",0,15*second);
            FutureTask<RoundGate.Outcome> other=new FutureTask<>(() -> {
                RoundGate.Context next=independent.activate(16*second);
                if(next==null || next.key().scheduledAt()!=15*second) throw new AssertionError("independent fixed point");
                return independent.finish(next,17*second,true,true);
            });
            Thread otherWorker=Thread.ofPlatform().daemon(true).name("lab08-independent-round").start(other);
            try {
                check(other.get(5,TimeUnit.SECONDS)==RoundGate.Outcome.COMMITTED,"unrelated scope could not progress");
            } finally {
                other.cancel(true); otherWorker.join(2_000);
                check(!otherWorker.isAlive(),"independent worker retained");
            }
            check(gate.view().active()==original,"independent progress cleared original unknown");
            check(gate.finish(original,16*second,true,true)==RoundGate.Outcome.EXPIRED,"explicit closure accepted late round");
            check(gate.view().active()==null && gate.activate(16*second)==null && gate.view().missedPoints()==1,
                    "closure replayed the already missed 15-second point");
            RoundGate.Context next=gate.activate(30*second);
            check(next!=null && next.key().scheduledAt()==30*second,"next original grid point missing");
            check(gate.finish(next,31*second,true,true)==RoundGate.Outcome.COMMITTED,"next admissible model round failed");
            System.out.println("RUNTIME\tcancel-not-closure\tPASS;realFutureCancel=true;realThreadExited=true"
                    +";unknownRetained=true;independentScopeRan=true;logicalGridUs=0/15000000/30000000"
                    +";missed15NotReplayed=true;closure=explicit-model-input;DBProof=NONE;logical-time-separate-from-wall-time");
        } finally {
            release.countDown(); future.cancel(true); worker.join(2_000);
            check(!worker.isAlive(),"cancelled worker retained");
        }
    }
    private void queueBound(SharedPool.Policy policy) throws Exception {
        CountDownLatch release=new CountDownLatch(1), started=new CountDownLatch(4);
        AtomicInteger ran=new AtomicInteger();
        try(SharedPool pool=new SharedPool(policy,4,2,32,1_024)) {
            try {
                for(int i=0;i<4;i++) check(pool.offer("held-"+i,SharedPool.Kind.ESSENTIAL,0,16,
                        () -> { started.countDown(); await(release); ran.incrementAndGet(); }),"held job rejected");
                await(started);
                int ordinary=policy==SharedPool.Policy.FIFO?32:24;
                for(int i=0;i<ordinary;i++) check(pool.offer("queued-display-"+i,SharedPool.Kind.DISPLAY,0,16,
                        ran::incrementAndGet),"within-budget ordinary job rejected");
                if(policy==SharedPool.Policy.RESERVED) {
                    check(!pool.offer("ordinary-reserve-overflow",SharedPool.Kind.DISPLAY,0,16,ran::incrementAndGet),
                            "ordinary work consumed reserved queue space");
                    for(int i=0;i<8;i++) check(pool.offer("queued-fact-"+i,SharedPool.Kind.ESSENTIAL,0,16,
                            ran::incrementAndGet),"reserved essential admission rejected");
                }
                check(!pool.offer("overflow",SharedPool.Kind.ESSENTIAL,0,16,ran::incrementAndGet),"queue overflow accepted");
                SharedPool.Snapshot full=pool.snapshot();
                check(full.queued()==32 && full.peakQueue()==32 && full.accepted()==36,"queue cap or accounting");
                check(full.rejected()==(policy==SharedPool.Policy.FIFO?1:2),"rejection accounting");
            } finally { release.countDown(); }
            drained(pool,36,ran);
            System.out.println("RUNTIME\tqueue-cap/"+policy+"\tPASS;peakQueue=32;accepted=36;completed=36;acceptedDropped=0");
        }
    }
    private void byteBound() throws Exception {
        CountDownLatch release=new CountDownLatch(1), started=new CountDownLatch(1);
        AtomicInteger ran=new AtomicInteger();
        try(SharedPool pool=new SharedPool(SharedPool.Policy.RESERVED,4,2,32,128)) {
            try {
                check(pool.offer("fills-byte-budget",SharedPool.Kind.ESSENTIAL,0,128,
                        () -> { started.countDown(); await(release); ran.incrementAndGet(); }),"budget-sized job rejected");
                await(started);
                check(pool.offer("wait-for-bytes",SharedPool.Kind.ESSENTIAL,0,64,ran::incrementAndGet),"bounded pending job rejected");
                check(!pool.offer("oversized",SharedPool.Kind.ESSENTIAL,0,129,ran::incrementAndGet),"oversized job accepted");
                SharedPool.Snapshot full=pool.snapshot();
                check(full.active()==1 && full.queued()==1 && full.bytes()==128 && full.peakBytes()==128,
                        "byte-starved job started or budget exceeded");
            } finally { release.countDown(); }
            drained(pool,2,ran); check(pool.snapshot().peakBytes()==128,"peak bytes exceeded on resumed job");
            System.out.println("RUNTIME\tbyte-cap\tPASS;peakJobBufferBytes=128;oversizedRejected=true"
                    +";acceptedDropped=0;not-total-JVM-or-callback-memory");
        }
    }
    private void connectionBound() throws Exception {
        CountDownLatch release=new CountDownLatch(1), started=new CountDownLatch(2);
        AtomicInteger ran=new AtomicInteger();
        try(SharedPool pool=new SharedPool(SharedPool.Policy.RESERVED,4,2,32,1_024)) {
            try {
                for(int i=0;i<4;i++) check(pool.offer("connection-"+i,SharedPool.Kind.ESSENTIAL,2,16,
                        () -> { started.countDown(); await(release); },ran::incrementAndGet),"connection job rejected");
                await(started); SharedPool.Snapshot held=pool.snapshot();
                check(held.connections()==2 && held.active()==2 && held.queued()==2,"connection resources not reserved at dispatch");
            } finally { release.countDown(); }
            drained(pool,4,ran); SharedPool.Snapshot s=pool.snapshot();
            check(s.peakConnections()==2 && s.peakActive()<=4,"shared resource limit exceeded");
            System.out.println("RUNTIME\tconnection-cap\tPASS;peakConnections="+s.peakConnections()
                    +";peakWorkers="+s.peakActive()+";syntheticFinitePhaseMs=2;real-DB=NOT_TESTED");
        }
    }
    public static int run() throws Exception {
        RuntimeProbe p=new RuntimeProbe();
        for(SharedPool.Policy policy:SharedPool.Policy.values()) p.occupiedWorkers(policy);
        p.cancellationIsNotClosure();
        for(SharedPool.Policy policy:SharedPool.Policy.values()) p.queueBound(policy);
        p.byteBound(); p.connectionBound();
        System.out.println("RUNTIME\tCOMPLETE\tassertions="+p.checks+";real-threads;closure-model-only;not-a-load-benchmark");
        return p.checks;
    }
    public static void main(String[] args) throws Exception { run(); }
}
