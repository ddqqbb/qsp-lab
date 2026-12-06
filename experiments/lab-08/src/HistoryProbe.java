import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Independent fixture trace checks plus in-memory slot/unknown transition probes. */
public final class HistoryProbe {
    private int checks;
    private void check(boolean condition, String why) {
        checks++;
        if (!condition) throw new AssertionError(why);
    }
    private void rejects(Runnable operation, String why) {
        try { operation.run(); }
        catch (IllegalStateException expected) { checks++; return; }
        throw new AssertionError(why);
    }
    public static int run(Path fixture) throws Exception {
        HistoryProbe probe = new HistoryProbe();
        probe.fixtures(fixture);
        probe.unknownRetainsSlot();
        probe.committedRoundResumesPost();
        probe.twoCursorRace();
        System.out.println("history_probe\tPASS\t" + probe.checks);
        return probe.checks;
    }
    public static void main(String[] args) throws Exception {
        run(Path.of(args.length == 0 ? "fixtures/lab-08/expected.tsv" : args[0]));
    }
    private void fixtures(Path fixture) throws Exception {
        int cases = 0;
        for (String line : Files.readAllLines(fixture)) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] columns = line.split("\t", -1);
            if (columns.length < 2 || !columns[1].equals("BT")) continue;
            check(columns.length == 7, "BT fixture column count");
            check(columns[2].equals("0") && columns[3].equals("15000000"), "fixed fixture history plan");
            String[] events = columns[4].split(";");
            int maxSecond = 0;
            for (String event : events) {
                String[] time = event.substring(event.indexOf('@') + 1).split(":");
                long businessMicros = Long.parseLong(time[0]);
                check(time.length == 2 && businessMicros >= 0 && businessMicros % 1_000_000 == 0,
                        "history uses whole, nonnegative fixed seconds");
                Long.parseLong(time[1]); // Wall time is observed data, never a history-expiry input.
                maxSecond = Math.max(maxSecond, Math.toIntExact(businessMicros / 1_000_000));
            }
            BacktestCursor cursor = new BacktestCursor(new BacktestCursor.SharedSlot(), columns[0], maxSecond, 15);
            String owner = "fixture-owner";
            check(cursor.claim(owner), "claim fixture history");
            List<String> actualTrace = new ArrayList<>();
            List<Integer> roundSeconds = new ArrayList<>();
            BacktestCursor.Step observation = null;
            int completedSeconds = 0;
            for (String event : events) {
                String verb = event.substring(0, event.indexOf('@'));
                String[] time = event.substring(event.indexOf('@') + 1).split(":");
                long businessMicros = Long.parseLong(time[0]);
                int second = Math.toIntExact(businessMicros / 1_000_000);
                if (verb.equals("HISTORY")) {
                    check(observation == null, "previous second checkpoint must precede next observation");
                    observation = cursor.next(owner);
                    check(observation != null && observation.second() == second
                            && observation.stage() == BacktestCursor.Stage.OBSERVE, "no skipped history second");
                    check(cursor.next(owner) == null, "a dispatched stage cannot dispatch twice");
                    actualTrace.add("ADMIT:" + businessMicros);
                } else if (verb.equals("DONE")) {
                    check(observation != null && observation.second() == second, "DONE matches observed second");
                    List<BacktestCursor.Stage> stages = new ArrayList<>();
                    stages.add(observation.stage());
                    cursor.ack(owner, observation);
                    for (;;) {
                        BacktestCursor.Step step = cursor.next(owner);
                        check(step != null && step.second() == second, "stage stays at same historical second");
                        stages.add(step.stage());
                        if (step.stage() == BacktestCursor.Stage.ROUND) roundSeconds.add(second);
                        cursor.ack(owner, step);
                        if (step.stage() == BacktestCursor.Stage.CHECKPOINT) break;
                    }
                    List<BacktestCursor.Stage> expectedStages = second % 15 == 0
                            ? List.of(BacktestCursor.Stage.OBSERVE, BacktestCursor.Stage.ROUND,
                                      BacktestCursor.Stage.POST, BacktestCursor.Stage.CHECKPOINT)
                            : List.of(BacktestCursor.Stage.OBSERVE, BacktestCursor.Stage.POST, BacktestCursor.Stage.CHECKPOINT);
                    check(stages.equals(expectedStages), "exact necessary stage order");
                    check(cursor.snapshot().checkpointSecond() == second, "checkpoint before advancing second");
                    actualTrace.add("DONE:" + businessMicros); completedSeconds++; observation = null;
                } else throw new AssertionError("unsupported BT fixture verb: " + verb);
            }
            check(String.join(";", actualTrace).equals(columns[5]), "independent handwritten BT trace: " + columns[0]);
            check(columns[6].equals("0") && completedSeconds == maxSecond + 1, "no omitted historical seconds");
            check(observation == null && cursor.complete(), "history completes only after final checkpoint");
            // Explicit expectations for the two independently handwritten cases, not cursor-produced expectations.
            if (columns[0].equals("bt_wall_clock_late_does_not_expire")) {
                check(maxSecond == 2 && roundSeconds.equals(List.of(0))
                        && cursor.snapshot().acknowledgedStages() == 10, "three slow history seconds / ten stages");
            } else if (columns[0].equals("bt_every_history_second_and_fixed_point")) {
                check(maxSecond == 30 && roundSeconds.equals(List.of(0, 15, 30))
                        && cursor.snapshot().acknowledgedStages() == 96, "31 seconds / three rounds / 96 stages");
            } else throw new AssertionError("unexpected BT case: " + columns[0]);
            cursor.releaseCompleted(owner);
            System.out.println("history_fixture\t" + columns[0] + "\tPASS\tseconds=" + completedSeconds
                    + "\tstages=" + cursor.snapshot().acknowledgedStages() + "\trounds=" + roundSeconds);
            cases++;
        }
        check(cases == 2, "both independent BT fixtures were exercised");
    }
    private void unknownRetainsSlot() throws Exception {
        BacktestCursor.SharedSlot slot = new BacktestCursor.SharedSlot();
        BacktestCursor a = new BacktestCursor(slot, "BT-A", 1, 15);
        BacktestCursor b = new BacktestCursor(slot, "BT-B", 0, 15);
        check(a.claim("A") && !b.claim("B"), "different BT tasks compete for one program history slot");
        a.ack("A", a.next("A"));
        BacktestCursor.Step original = a.next("A");
        check(original.stage() == BacktestCursor.Stage.ROUND, "unknown original round");
        a.markUnknown("A", original);
        BacktestCursor.Snapshot pending = a.snapshot();
        a.threadExited("A"); a.futureCancelled("A");
        check(a.snapshot().equals(pending), "exit/cancel preserve owner, scope, stage and position");
        check(a.next("A") == null && !a.claim("B") && !b.claim("B"), "unknown blocks re-dispatch and takeover");
        rejects(() -> a.releaseCompleted("A"), "unknown cannot release history slot");
        rejects(() -> a.ack("A", original), "unknown cannot masquerade as ordinary ACK");
        AtomicInteger unrelatedWork = new AtomicInteger();
        CountDownLatch ran = new CountDownLatch(1);
        Thread independent = Thread.ofPlatform().start(() -> { unrelatedWork.incrementAndGet(); ran.countDown(); });
        check(ran.await(2, TimeUnit.SECONDS), "unknown BT does not hold an unrelated execution lock");
        independent.join();
        check(unrelatedWork.get() == 1 && a.snapshot().equals(pending), "unrelated work ran while BT remained unknown");
        a.resolveNotAppliedAndClosed("A", original);
        BacktestCursor.Step retry = a.next("A");
        check(retry.historicalKey().equals(original.historicalKey()) && retry.attempt() != original.attempt(),
                "proved no effect retries same historical key with new attempt");
        rejects(() -> a.ack("A", original), "closed old attempt cannot ACK newer attempt");
        a.ack("A", retry);
        BacktestCursor.Step post = a.next("A");
        check(post.stage() == BacktestCursor.Stage.POST, "successful round proceeds only to post");
        a.markUnknown("A", post); a.resolveCommittedAndClosed("A", post);
        check(a.snapshot().committedRounds() == 1 && a.snapshot().stage() == BacktestCursor.Stage.CHECKPOINT,
                "resolved post cannot recompute successful round");
        drain(a, "A");
        check(a.snapshot().checkpointSecond() == 1 && !b.claim("B"), "completion does not imply implicit slot transfer");
        a.releaseCompleted("A");
        check(b.claim("B"), "next task claims only after explicit reliable completion and release");
        drain(b, "B"); b.releaseCompleted("B");
        check(!slot.occupied(), "completed owners released program history slot");
        System.out.println("history_unknown\tPASS\tsame-key-retry;retained-cross-task-slot;independent-work");
    }
    private void committedRoundResumesPost() {
        BacktestCursor c = new BacktestCursor(new BacktestCursor.SharedSlot(), "BT-ACK-UNKNOWN", 0, 15);
        check(c.claim("C"), "claim committed-unknown case");
        c.ack("C", c.next("C"));
        BacktestCursor.Step round = c.next("C");
        c.markUnknown("C", round); c.resolveCommittedAndClosed("C", round);
        BacktestCursor.Step post = c.next("C");
        check(post.stage() == BacktestCursor.Stage.POST && c.snapshot().committedRounds() == 1,
                "confirmed successful round resumes unfinished POST only");
        rejects(() -> c.ack("C", round), "successful round token cannot succeed twice");
        rejects(() -> c.resolveNotAppliedAndClosed("C", round), "successful round cannot become retry");
        c.ack("C", post); drain(c, "C"); c.releaseCompleted("C");
    }
    private void twoCursorRace() throws Exception {
        BacktestCursor.SharedSlot slot = new BacktestCursor.SharedSlot();
        BacktestCursor a = new BacktestCursor(slot, "BT-RACE-A", 0, 15);
        BacktestCursor b = new BacktestCursor(slot, "BT-RACE-B", 0, 15);
        CountDownLatch start = new CountDownLatch(1);
        AtomicBoolean first = new AtomicBoolean(), second = new AtomicBoolean();
        Thread ta = Thread.ofPlatform().start(() -> { await(start); first.set(a.claim("A")); });
        Thread tb = Thread.ofPlatform().start(() -> { await(start); second.set(b.claim("B")); });
        start.countDown(); ta.join(2_000); tb.join(2_000);
        check(!ta.isAlive() && !tb.isAlive() && first.get() != second.get(), "simultaneous different cursors have one owner");
        BacktestCursor winner = first.get() ? a : b, loser = first.get() ? b : a;
        String winnerOwner = first.get() ? "A" : "B", loserOwner = first.get() ? "B" : "A";
        check(!loser.claim(loserOwner), "loser cannot steal the live slot");
        drain(winner, winnerOwner); winner.releaseCompleted(winnerOwner);
        check(loser.claim(loserOwner), "waiting different cursor can acquire after reliable release");
        drain(loser, loserOwner); loser.releaseCompleted(loserOwner);
        System.out.println("history_two_cursor_race\tPASS\tone-program-owner");
    }
    private void drain(BacktestCursor cursor, String owner) {
        int bound = 100;
        while (!cursor.complete()) {
            check(bound-- > 0, "bounded test drain");
            BacktestCursor.Step step = cursor.next(owner);
            check(step != null, "drain only at resolved reliable boundary");
            cursor.ack(owner, step);
        }
    }
    private static void await(CountDownLatch latch) {
        try { latch.await(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }
}
