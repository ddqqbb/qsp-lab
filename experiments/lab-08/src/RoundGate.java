import java.util.Objects;

/** ST-46 LIVE scheduling model: one scope, exact integer microseconds, fixed grid.
 * Process-local synchronization is NOT durable round authority or a DB closure proof.
 * observedClosed is explicit synthetic evidence supplied by the harness, never inferred
 * from elapsed time, thread exit, interrupt, Future.cancel or a missing row.
 * COMMITTED is the model's admissible completion outcome, not a real DB commit claim.
 */
public final class RoundGate {
    public record RoundKey(String scope,String scheduleRevision,long index,long scheduledAt) {}
    public record Context(RoundKey key,long evaluationAtUs,long deadlineUs,
                          long executionEpoch,long controlGeneration,long ticket) {}
    public enum Outcome { COMMITTED, EXPIRED, CONTROL_CHANGED, EXECUTION_FENCED,
        CLOSED_REJECTED, RESULT_UNKNOWN, STALE_CONTEXT }
    public record StateView(long nextIndex,long missedPoints,Context active,boolean paused,
                            long executionEpoch,long controlGeneration,long lastObservedUs) {}
    private final String scope,revision;
    private final long anchorUs,intervalUs;
    private long nextIndex,missedPoints,ticket,executionEpoch=1,controlGeneration=1;
    private long lastObservedUs=Long.MIN_VALUE;
    private Context active;
    private boolean paused;

    public RoundGate(String scope,String scheduleRevision,long anchorUs,long intervalUs) {
        if(scope==null || scope.isBlank() || scheduleRevision==null || scheduleRevision.isBlank())
            throw new IllegalArgumentException("scope and reliable schedule revision required");
        if(intervalUs<=0) throw new IllegalArgumentException("interval must be positive exact microseconds");
        Math.addExact(anchorUs,intervalUs); // even the first window must be representable
        this.scope=scope; revision=scheduleRevision; this.anchorUs=anchorUs; this.intervalUs=intervalUs;
    }
    public long anchorUs() { return anchorUs; }
    public long intervalUs() { return intervalUs; }
    private long currentIndex(long nowUs) {
        return nowUs<anchorUs?-1:Math.floorDiv(Math.subtractExact(nowUs,anchorUs),intervalUs);
    }
    private void discardBefore(long firstRemaining) {
        if(firstRemaining<=nextIndex) return;
        missedPoints=Math.addExact(missedPoints,Math.subtractExact(firstRemaining,nextIndex));
        nextIndex=firstRemaining;
    }
    private void discardThrough(long lastMissed) {
        if(lastMissed>=0) discardBefore(Math.addExact(lastMissed,1));
    }
    private long observe(long nowUs) {
        if(nowUs<lastObservedUs) throw new IllegalArgumentException("clock regression: qualification unknown");
        long current=currentIndex(nowUs);
        // No iteration and no per-point tasks: retain just a cursor and count.
        if(active!=null || paused) discardThrough(current);
        else if(current>=0) discardBefore(current); // idle windows already expired
        lastObservedUs=nowUs; return current;
    }
    public synchronized Context activate(long nowUs) {
        long index=observe(nowUs);
        if(paused || active!=null || index<0 || index<nextIndex) return null;
        long scheduled=Math.addExact(anchorUs,Math.multiplyExact(index,intervalUs));
        long deadline=Math.addExact(scheduled,intervalUs);
        long next=Math.addExact(index,1), newTicket=Math.addExact(ticket,1);
        active=new Context(new RoundKey(scope,revision,index,scheduled),nowUs,deadline,
                executionEpoch,controlGeneration,newTicket);
        nextIndex=next; ticket=newTicket; return active;
    }
    public synchronized Outcome finish(Context context,long nowUs,boolean observedClosed,boolean controlValid) {
        Objects.requireNonNull(context,"original context required");
        observe(nowUs); // IMPORTANT: mark points blocked by OLD active path before closing it.
        if(context!=active) return Outcome.STALE_CONTEXT;
        if(!observedClosed) return Outcome.RESULT_UNKNOWN;
        Outcome outcome;
        if(context.executionEpoch!=executionEpoch) outcome=Outcome.EXECUTION_FENCED;
        else if(context.controlGeneration!=controlGeneration || paused) outcome=Outcome.CONTROL_CHANGED;
        else if(!controlValid) outcome=Outcome.CLOSED_REJECTED;
        else if(nowUs>=context.deadlineUs) outcome=Outcome.EXPIRED;
        else outcome=Outcome.COMMITTED;
        active=null; // only explicit path-closure evidence releases this slot
        return outcome;
    }
    public synchronized void pause(long nowUs) {
        observe(nowUs);
        if(!paused) { paused=true; controlGeneration=Math.addExact(controlGeneration,1); }
        // Explicit conservative interpretation: entering PAUSED excludes the still
        // unadmitted current point, even when pause starts after that point's timestamp.
        discardThrough(currentIndex(nowUs));
    }
    public synchronized void resume(long nowUs) {
        observe(nowUs); // still paused: crossed/current blocked points remain missed
        if(paused) { paused=false; controlGeneration=Math.addExact(controlGeneration,1); }
    }
    public synchronized void changeControl(long nowUs) {
        observe(nowUs); controlGeneration=Math.addExact(controlGeneration,1);
        // Direction changes do not themselves pause future formal observations.
    }
    public synchronized void fenceExecution(long nowUs) {
        observe(nowUs); executionEpoch=Math.addExact(executionEpoch,1);
        // Fencing old publication is not proof that every old path has closed.
    }
    public synchronized StateView view() {
        return new StateView(nextIndex,missedPoints,active,paused,executionEpoch,controlGeneration,lastObservedUs);
    }
}
