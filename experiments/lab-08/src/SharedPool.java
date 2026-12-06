import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** LAB-08 non-preemptive platform-thread pool. Connection phase is synthetic; CPU callbacks are real.
 * The byte budget covers touched per-job buffers, not JVM overhead or memory captured by callbacks.
 * Active includes jobs dispatched to reserved worker slots but not yet physically started.
 */
public final class SharedPool implements AutoCloseable {
    public enum Kind { ESSENTIAL, LIVE, HISTORY, DISPLAY }
    public enum Policy { FIFO, RESERVED }
    public record Snapshot(int queued,int active,int connections,long bytes,int peakQueue,int peakActive,
                           int peakConnections,long peakBytes,long accepted,long completed,long rejected,
                           long bypass,long failed,int backgroundActive,int peakBackgroundActive) {}
    private static final class Job {
        final String key; final Kind kind; final int connectionMillis,bytes; final Runnable begin,body;
        volatile byte[] buffer;
        Job(String key,Kind kind,int connectionMillis,int bytes,Runnable begin,Runnable body) {
            this.key=key; this.kind=kind; this.connectionMillis=connectionMillis; this.bytes=bytes; this.begin=begin; this.body=body;
        }
        boolean background() { return kind==Kind.HISTORY || kind==Kind.DISPLAY; }
    }
    private record Dispatched(SharedPool owner,Job job) implements Runnable { public void run() { owner.execute(job); } }
    private final Object lock=new Object();
    private final Policy policy;
    private final int workerLimit,connectionLimit,queueCapacity,essentialReserve;
    private final long byteBudget;
    private final ArrayList<Job> queue=new ArrayList<>();
    private final Set<Job> running=new HashSet<>();
    private final ThreadPoolExecutor workers;
    private int active,connections,backgroundActive,backgroundConnections;
    private int peakQueue,peakActive,peakConnections,peakBackgroundActive;
    private long bytes,peakBytes,accepted,completed,rejected,bypass,failed;
    private boolean accepting=true,aborted;
    private Throwable firstFailure;
    private final List<String> abandonedKeys=new ArrayList<>();

    public SharedPool(Policy policy,int workerCount,int connectionCount,int queueCapacity,long memoryBudgetBytes) {
        if(workerCount<1 || connectionCount<1 || queueCapacity<1 || memoryBudgetBytes<1)
            throw new IllegalArgumentException("positive resource limits required");
        if(policy==Policy.RESERVED && (queueCapacity<=8 || connectionCount<2))
            throw new IllegalArgumentException("RESERVED needs queue>8 and at least two connections");
        this.policy=Objects.requireNonNull(policy); workerLimit=workerCount; connectionLimit=connectionCount;
        this.queueCapacity=queueCapacity; essentialReserve=policy==Policy.RESERVED?8:0; byteBudget=memoryBudgetBytes;
        AtomicInteger sequence=new AtomicInteger();
        workers=new ThreadPoolExecutor(workerCount,workerCount,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(workerCount),r -> {
            Thread t=Thread.ofPlatform().daemon(true).name("lab08-"+policy+"-"+sequence.incrementAndGet()).unstarted(r);
            t.setPriority(Thread.NORM_PRIORITY); return t;
        });
        workers.prestartAllCoreThreads();
    }
    public boolean offer(String key,Kind kind,int connectionMillis,int bytes,Runnable body) {
        return offer(key,kind,connectionMillis,bytes,() -> {},body);
    }
    public boolean offer(String key,Kind kind,int connectionMillis,int bytes,Runnable begin,Runnable body) {
        Objects.requireNonNull(key); Objects.requireNonNull(kind); Objects.requireNonNull(begin); Objects.requireNonNull(body);
        if(connectionMillis<0 || bytes<0) throw new IllegalArgumentException("negative work size");
        synchronized(lock) {
            long nonEssential=queue.stream().filter(j -> j.kind!=Kind.ESSENTIAL).count();
            if(!accepting || bytes>byteBudget || queue.size()>=queueCapacity
                    || (kind!=Kind.ESSENTIAL && nonEssential>=queueCapacity-essentialReserve)) { rejected++; return false; }
            queue.add(new Job(key,kind,connectionMillis,bytes,begin,body)); accepted++;
            peakQueue=Math.max(peakQueue,queue.size()); dispatch(); return true;
        }
    }
    private boolean eligible(Job j) {
        if(j.bytes>byteBudget-bytes || (j.connectionMillis>0 && connections>=connectionLimit)) return false;
        return policy!=Policy.RESERVED || !j.background() || (backgroundActive<1
                && (j.connectionMillis==0 || backgroundConnections<connectionLimit-1));
    }
    private int priority(Job j) { return j.kind==Kind.ESSENTIAL?0:j.kind==Kind.LIVE?1:2; }
    private void dispatch() { // caller owns lock; all resources are reserved before submitting to a worker
        while(!aborted && active<workerLimit && !queue.isEmpty()) {
            int selected=-1; boolean[] classHeadSeen=new boolean[3];
            for(int i=0;i<queue.size();i++) {
                Job candidate=queue.get(i); int rank=priority(candidate);
                if(policy==Policy.RESERVED && classHeadSeen[rank]) continue;
                classHeadSeen[rank]=true; // RESERVED keeps strict FIFO within each priority class.
                if(!eligible(candidate)) continue;
                if(selected<0 || (policy==Policy.RESERVED && rank<priority(queue.get(selected)))) selected=i;
                if(policy==Policy.FIFO) break;
            }
            if(selected<0) return;
            bypass+=selected; Job j=queue.remove(selected); active++; bytes+=j.bytes; running.add(j);
            if(j.background()) backgroundActive++;
            if(j.connectionMillis>0) { connections++; if(j.background()) backgroundConnections++; }
            peakActive=Math.max(peakActive,active); peakBytes=Math.max(peakBytes,bytes);
            peakConnections=Math.max(peakConnections,connections); peakBackgroundActive=Math.max(peakBackgroundActive,backgroundActive);
            workers.execute(new Dispatched(this,j));
        }
    }
    private void releaseConnection(Job j) {
        synchronized(lock) { connections--; if(j.background()) backgroundConnections--; dispatch(); lock.notifyAll(); }
    }
    private void execute(Job j) {
        boolean connectionHeld=j.connectionMillis>0;
        try {
            j.buffer=new byte[j.bytes];
            for(int i=0;i<j.buffer.length;i+=4096) j.buffer[i]=1;
            if(j.buffer.length>0) j.buffer[j.buffer.length-1]=1;
            j.begin.run(); // worker activation callback precedes the finite simulated connection phase
            if(connectionHeld) {
                Thread.sleep(j.connectionMillis);
                connectionHeld=false; releaseConnection(j);
            }
            j.body.run(); // connection has already been returned; CPU work is bounded by the shared worker count
        } catch(Throwable e) {
            synchronized(lock) { failed++; if(firstFailure==null) firstFailure=e; }
            if(e instanceof InterruptedException) Thread.currentThread().interrupt();
        } finally {
            if(connectionHeld) releaseConnection(j);
            synchronized(lock) {
                j.buffer=null; running.remove(j); bytes-=j.bytes; active--; if(j.background()) backgroundActive--;
                completed++; dispatch(); lock.notifyAll();
            }
        }
    }
    public Snapshot snapshot() {
        synchronized(lock) { return new Snapshot(queue.size(),active,connections,bytes,peakQueue,peakActive,peakConnections,
                peakBytes,accepted,completed,rejected,bypass,failed,backgroundActive,peakBackgroundActive); }
    }
    public Optional<Throwable> failure() { synchronized(lock) { return Optional.ofNullable(firstFailure); } }
    public List<String> abandonedKeys() { synchronized(lock) { return List.copyOf(abandonedKeys); } }
    private void abortWorkers() {
        synchronized(lock) { aborted=true; }
        List<Runnable> notStarted=workers.shutdownNow();
        synchronized(lock) {
            for(Runnable runnable:notStarted) {
                Job j=((Dispatched)runnable).job;
                running.remove(j); bytes-=j.bytes; active--; if(j.background()) backgroundActive--;
                if(j.connectionMillis>0) { connections--; if(j.background()) backgroundConnections--; }
                abandonedKeys.add(j.key); // accepted work never started: explicit identity, never counted completed
            }
            lock.notifyAll();
        }
        try { workers.awaitTermination(5,TimeUnit.SECONDS); }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); }
    }
    public boolean awaitIdle(long timeoutMillis) throws InterruptedException {
        if(timeoutMillis<0) throw new IllegalArgumentException("negative timeout");
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        synchronized(lock) {
            while(active!=0 || !queue.isEmpty()) {
                long remaining=deadline-System.nanoTime(); if(remaining<=0) return false;
                TimeUnit.NANOSECONDS.timedWait(lock,remaining);
            }
            return true;
        }
    }
    @Override public void close() {
        synchronized(lock) { accepting=false; }
        try {
            if(!awaitIdle(30_000)) {
                abortWorkers(); // pending queue remains visible: timeout is explicit, never reported as completed
                throw new IllegalStateException("pool close timed out with unfinished accepted work");
            }
            workers.shutdown();
            if(!workers.awaitTermination(5,TimeUnit.SECONDS)) throw new IllegalStateException("worker shutdown timed out");
        } catch(InterruptedException e) {
            abortWorkers(); Thread.currentThread().interrupt(); throw new IllegalStateException("pool close interrupted",e);
        }
    }
}
