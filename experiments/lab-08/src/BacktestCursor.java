import java.util.Objects;

/** In-memory transition model, not durable checkpoint/closure evidence. No wall-clock expiry. */
public final class BacktestCursor {
    public enum Stage { OBSERVE, ROUND, POST, CHECKPOINT }
    public record HistoricalKey(String scope, int second, Stage stage) {}
    public record Step(String scope, int second, Stage stage, long attempt) {
        public HistoricalKey historicalKey() { return new HistoricalKey(scope, second, stage); }
    }
    public record Snapshot(String scope, String owner, int second, Stage stage,
                           boolean unknown, boolean inFlight, int checkpointSecond,
                           long acknowledgedStages, int committedRounds, boolean complete) {}

    /** Share one slot across the program, including different task/cursor instances. */
    public static final class SharedSlot {
        private BacktestCursor occupant;
        private String owner;
        private synchronized boolean acquire(BacktestCursor cursor, String requester) {
            if (occupant == null) { occupant = cursor; owner = requester; return true; }
            return occupant == cursor && owner.equals(requester);
        }
        private synchronized void release(BacktestCursor cursor, String requester) {
            if (occupant != cursor || !Objects.equals(owner, requester))
                throw new IllegalStateException("not this cursor's history slot");
            occupant = null; owner = null;
        }
        public synchronized boolean occupied() { return occupant != null; }
    }
    private static final SharedSlot PROGRAM_SLOT = new SharedSlot();
    private final SharedSlot slot;
    private final String scope;
    private final int maxSecond, interval;
    private String owner;
    private int second, checkpointSecond = -1, committedRounds;
    private Stage stage = Stage.OBSERVE;
    private Step active;
    private long attemptSequence, acknowledgedStages;
    private boolean unknown, complete;

    /** One fixed plan/input domain for this cursor's lifetime; scopes must be stable task IDs. */
    public BacktestCursor(String scope, int maxSecondInclusive, int intervalSeconds) {
        this(PROGRAM_SLOT, scope, maxSecondInclusive, intervalSeconds);
    }
    public BacktestCursor(SharedSlot slot, String scope, int maxSecondInclusive, int intervalSeconds) {
        this.slot = Objects.requireNonNull(slot);
        if (scope == null || scope.isBlank() || maxSecondInclusive < 0 || intervalSeconds <= 0)
            throw new IllegalArgumentException("invalid fixed history plan");
        this.scope = scope; this.maxSecond = maxSecondInclusive; this.interval = intervalSeconds;
    }
    public synchronized boolean claim(String requester) {
        if (requester == null || requester.isBlank()) throw new IllegalArgumentException("owner missing");
        if (complete || (owner != null && !owner.equals(requester))) return false;
        if (!slot.acquire(this, requester)) return false;
        owner = requester; return true;
    }
    /** Dispatch at most one stage. Waiting/unknown consumes no worker or connection here. */
    public synchronized Step next(String requester) {
        requireOwner(requester);
        if (unknown || complete || active != null) return null;
        active = new Step(scope, second, stage, Math.incrementExact(attemptSequence));
        attemptSequence = active.attempt();
        return active;
    }
    /** Caller models a reliable stage completion, not merely a returned/cancelled Future. */
    public synchronized void ack(String requester, Step step) {
        requireActive(requester, step);
        if (unknown) throw new IllegalStateException("unknown requires explicit resolution and closure");
        advance();
    }
    public synchronized void markUnknown(String requester, Step step) {
        requireActive(requester, step); unknown = true;
    }
    public synchronized void threadExited(String requester) {
        requireOwner(requester);
        if (active != null) unknown = true;
    }
    public synchronized void futureCancelled(String requester) { threadExited(requester); }
    /** Modeled proof: exact prior stage committed AND old execution/publication path closed. */
    public synchronized void resolveCommittedAndClosed(String requester, Step step) {
        requireUnknown(requester, step); unknown = false; advance();
    }
    /** Modeled proof: no prior effect, old path closed, same fixed input/key remains legal. */
    public synchronized void resolveNotAppliedAndClosed(String requester, Step step) {
        requireUnknown(requester, step); unknown = false; active = null;
    }
    /** Final checkpoint and complete prior paths are acknowledged before modeled slot release. */
    public synchronized void releaseCompleted(String requester) {
        requireOwner(requester);
        if (!complete || unknown || active != null) throw new IllegalStateException("history remains unresolved");
        slot.release(this, requester); owner = null;
    }
    public synchronized boolean complete() { return complete; }
    public synchronized Snapshot snapshot() {
        return new Snapshot(scope, owner, second, stage, unknown, active != null,
                checkpointSecond, acknowledgedStages, committedRounds, complete);
    }
    private void requireOwner(String requester) {
        if (owner == null || !owner.equals(requester)) throw new IllegalStateException("not the history owner");
    }
    private void requireActive(String requester, Step step) {
        requireOwner(requester);
        if (step == null || !step.equals(active)) throw new IllegalStateException("stale or foreign stage token");
    }
    private void requireUnknown(String requester, Step step) {
        requireActive(requester, step);
        if (!unknown) throw new IllegalStateException("stage is not unknown");
    }
    private void advance() {
        acknowledgedStages++;
        switch (stage) {
            case OBSERVE -> stage = second % interval == 0 ? Stage.ROUND : Stage.POST;
            case ROUND -> { committedRounds++; stage = Stage.POST; }
            case POST -> stage = Stage.CHECKPOINT;
            case CHECKPOINT -> {
                checkpointSecond = second;
                if (second == maxSecond) complete = true;
                else { second++; stage = Stage.OBSERVE; }
            }
        }
        active = null;
    }
}
