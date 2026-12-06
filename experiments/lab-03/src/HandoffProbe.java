import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.*;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.*;

/** LAB-03 local-only candidate, NOT a production N1 implementation.
 * No Claim, DB, credentials, TLS, proxy, OS exclusion or recovery is simulated.
 */
public final class HandoffProbe {
    static final InetAddress LOOP = InetAddress.getLoopbackAddress();
    static final long WAIT_SECONDS = 5;
    enum Knowledge { NOT_HANDED_OFF_PROVEN, MAY_HAVE_BEEN_SENT, ACCEPTED_PROVEN }
    record Result(Knowledge knowledge, String reason, long acceptedAt) {}

    // Private immutable bytes and endpoint: the continuation cannot reprice/rebuild the request.
    static final class Prepared {
        private final InetSocketAddress target;
        private final byte[] bytes;
        private final long deadline;
        Prepared(int port, long deadline) {
            target = new InetSocketAddress(LOOP, port);
            this.deadline = deadline;
            byte[] body = "synthetic-order=1&quantity=2&price=3".getBytes(StandardCharsets.US_ASCII);
            String header = "POST /fixed HTTP/1.1\r\nHost: localhost\r\nContent-Length: "
                    + body.length + "\r\nConnection: close\r\n\r\n";
            bytes = (header + new String(body, StandardCharsets.US_ASCII)).getBytes(StandardCharsets.US_ASCII);
        }
    }

    static final class Gate {
        final ReentrantLock lock = new ReentrantLock(true);
        boolean enabled = true;
        int remaining;
        Gate(int capacity) { remaining = capacity; }
        void disable() {
            lock.lock();
            try { enabled = false; } finally { lock.unlock(); }
        }
    }

    // The private constructor is exposed ONLY to this enclosing test harness.
    // A real constructor needs the same call's proven Claim commit, which this lab does not test.
    private static final class Permit {
        private final Thread owner = Thread.currentThread();
        private final Prepared prepared;
        private final AtomicBoolean consumed = new AtomicBoolean();
        private Permit(Prepared prepared) { this.prepared = prepared; }
        boolean consume(Prepared actual) {
            // An invalid attempt burns this object too; there is no reissue API.
            return consumed.compareAndSet(false, true)
                    && owner == Thread.currentThread() && prepared == actual;
        }
    }

    interface Hooks {
        default void afterFinalClockRead() throws Exception {}
        default void afterHOutsideGate() throws Exception {}
    }
    static final Hooks NONE = new Hooks() {};

    static final class DirectAdapter {
        final Gate gate;
        final AtomicInteger accepted = new AtomicInteger();
        final AtomicInteger networkAttempts = new AtomicInteger();
        DirectAdapter(Gate gate) { this.gate = gate; }

        Result execute(Prepared p, Permit permit, Hooks hooks) throws Exception {
            long h;
            gate.lock.lock();
            try {
                // Rejection of THIS invocation says nothing about an earlier use of the permit.
                if (!permit.consume(p)) return new Result(Knowledge.MAY_HAVE_BEEN_SENT, "permit-rejected", 0);
                if (!gate.enabled) return noH("control-disabled");
                if (gate.remaining == 0) return noH("budget-exhausted");
                long checkedAt = System.nanoTime();
                if (checkedAt - p.deadline >= 0) return noH("expired");
                hooks.afterFinalClockRead(); // deterministic injected descheduling window
                gate.remaining--;
                // CANDIDATE H: this private adapter irrevocably accepts the fixed attempt.
                // The permit CAS above is NOT H. No task, future, queue or cancel handle escapes.
                accepted.incrementAndGet();
                h = System.nanoTime(); // observation immediately AFTER acceptance, not persistence
            } finally { gate.lock.unlock(); }
            // The original caller continues on the SAME stack. All socket operations are outside gate.
            try {
                hooks.afterHOutsideGate();
                if (gate.lock.isHeldByCurrentThread()) throw new AssertionError("network under gate");
                networkAttempts.incrementAndGet();
                try (Socket socket = new Socket()) {
                    socket.connect(p.target, 1000);
                    socket.setSoTimeout(1000);
                    socket.getOutputStream().write(p.bytes);
                    String status = new BufferedReader(new InputStreamReader(socket.getInputStream(),
                            StandardCharsets.US_ASCII)).readLine();
                    if ("HTTP/1.1 200 OK".equals(status))
                        return new Result(Knowledge.ACCEPTED_PROVEN, "synthetic-200", h);
                    return new Result(Knowledge.MAY_HAVE_BEEN_SENT, "response-unproven", h);
                }
            } catch (Exception e) {
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                return new Result(Knowledge.MAY_HAVE_BEEN_SENT, e.getClass().getSimpleName(), h);
            }
        }
    }

    static Result noH(String reason) { return new Result(Knowledge.NOT_HANDED_OFF_PROVEN, reason, 0); }
    static long future() { return System.nanoTime() + TimeUnit.SECONDS.toNanos(10); }
    static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    static void await(CountDownLatch latch) throws InterruptedException {
        require(latch.await(WAIT_SECONDS, TimeUnit.SECONDS), "latch timeout");
    }
    static void row(String id, String status, String evidence) {
        System.out.println(id + "\t" + status + "\t" + evidence);
    }
    static Thread worker(Callable<?> call, AtomicReference<Throwable> error) {
        return Thread.ofPlatform().start(() -> {
            try { call.call(); } catch (Throwable e) { error.set(e); }
        });
    }
    static void join(Thread t, AtomicReference<Throwable> error) throws Exception {
        t.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        require(!t.isAlive(), "worker did not stop");
        if (error.get() != null) throw new AssertionError("worker failed", error.get());
    }

    static final class Platform implements AutoCloseable {
        final AtomicInteger requests = new AtomicInteger();
        final HttpServer server;
        Platform() throws IOException {
            server = HttpServer.create(new InetSocketAddress(LOOP, 0), 0);
            server.createContext("/fixed", ex -> {
                byte[] body = ex.getRequestBody().readAllBytes();
                if (new String(body, StandardCharsets.US_ASCII).equals("synthetic-order=1&quantity=2&price=3"))
                    requests.incrementAndGet();
                ex.sendResponseHeaders(200, 2);
                ex.getResponseBody().write("OK".getBytes(StandardCharsets.US_ASCII));
                ex.close();
            });
            server.start();
        }
        int port() { return server.getAddress().getPort(); }
        public void close() { server.stop(0); }
    }

    static void permitTests() throws Exception {
        try (Platform platform = new Platform()) {
            DirectAdapter a = new DirectAdapter(new Gate(2));
            Prepared p = new Prepared(platform.port(), future());
            Permit permit = new Permit(p);
            Result first = a.execute(p, permit, NONE), second = a.execute(p, permit, NONE);
            require(first.knowledge == Knowledge.ACCEPTED_PROVEN && second.acceptedAt == 0, "duplicate permit");
            require(second.knowledge != Knowledge.NOT_HANDED_OFF_PROVEN, "duplicate downgraded original knowledge");
            require(platform.requests.get() == 1 && a.networkAttempts.get() == 1, "duplicate wire request");
            row("H01", "PASS", "same-owner-twice;H=1;network=1;platform=1");
        }
        try (Platform platform = new Platform()) {
            DirectAdapter a = new DirectAdapter(new Gate(1));
            Prepared p = new Prepared(platform.port(), future());
            Permit permit = new Permit(p);
            CountDownLatch start = new CountDownLatch(1);
            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread[] ts = new Thread[64];
            for (int i = 0; i < ts.length; i++) ts[i] = worker(() -> {
                await(start);
                require(a.execute(p, permit, NONE).acceptedAt == 0, "non-owner accepted");
                return null;
            }, error);
            start.countDown();
            for (Thread t : ts) join(t, error);
            require(a.execute(p, permit, NONE).acceptedAt == 0, "burned permit reused");
            Prepared different = new Prepared(platform.port(), future());
            Permit wrongContext = new Permit(p);
            require(a.execute(different, wrongContext, NONE).acceptedAt == 0, "wrong context accepted");
            require(a.execute(p, wrongContext, NONE).acceptedAt == 0, "wrong-context permit reused");
            require(a.accepted.get() == 0 && platform.requests.get() == 0, "owner escape");
            row("H02", "PASS", "64-non-owner-contenders;wrong-context;permits-burned;H=0;platform=0");
        }
    }

    static void controlTests() throws Exception {
        try (Platform platform = new Platform()) {
            Gate g = new Gate(1); DirectAdapter a = new DirectAdapter(g);
            Prepared p = new Prepared(platform.port(), future());
            g.disable();
            Result r = a.execute(p, new Permit(p), NONE);
            require(r.acceptedAt == 0 && platform.requests.get() == 0 && g.remaining == 1, "control first");
            row("H03", "PASS", "control-before-H;H=0;budget=1;platform=0");
        }
        try (Platform platform = new Platform()) {
            Gate g = new Gate(1); DirectAdapter a = new DirectAdapter(g);
            Prepared p = new Prepared(platform.port(), future());
            CountDownLatch hAccepted = new CountDownLatch(1), proceed = new CountDownLatch(1);
            AtomicReference<Throwable> error = new AtomicReference<>();
            AtomicReference<Result> result = new AtomicReference<>();
            Thread t = worker(() -> {
                result.set(a.execute(p, new Permit(p), new Hooks() {
                    public void afterHOutsideGate() throws Exception { hAccepted.countDown(); await(proceed); }
                }));
                return null;
            }, error);
            try {
                await(hAccepted);
                require(platform.requests.get() == 0 && a.networkAttempts.get() == 0, "early bytes");
                g.disable(); // can complete while the accepted attempt has not touched a socket
            } finally { proceed.countDown(); }
            join(t, error);
            require(result.get().knowledge == Knowledge.ACCEPTED_PROVEN && platform.requests.get() == 1, "H first lost");
            row("H04", "PASS", "H-before-control-before-bytes;gate-released;platform=1;budget=0");
        }
    }

    static void expiryTests() throws Exception {
        try (Platform platform = new Platform()) {
            Gate g = new Gate(1); DirectAdapter a = new DirectAdapter(g);
            Prepared p = new Prepared(platform.port(), System.nanoTime() - 1);
            require(a.execute(p, new Permit(p), NONE).reason.equals("expired"), "expiry not rejected");
            require(a.accepted.get() == 0 && platform.requests.get() == 0, "expiry sent");
            row("H05", "PASS", "expired-before-read;H=0;platform=0");
        }
        try (Platform platform = new Platform()) {
            Gate g = new Gate(1); DirectAdapter a = new DirectAdapter(g);
            Prepared p = new Prepared(platform.port(), System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500));
            CountDownLatch timeChecked = new CountDownLatch(1), continueH = new CountDownLatch(1);
            AtomicReference<Throwable> error = new AtomicReference<>();
            AtomicReference<Result> result = new AtomicReference<>();
            Thread t = worker(() -> {
                result.set(a.execute(p, new Permit(p), new Hooks() {
                    public void afterFinalClockRead() throws Exception { timeChecked.countDown(); await(continueH); }
                }));
                return null;
            }, error);
            try {
                await(timeChecked);
                while (System.nanoTime() - p.deadline <= 0) LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            } finally { continueH.countDown(); }
            join(t, error);
            Result r = result.get();
            require(r.acceptedAt - p.deadline > 0 && platform.requests.get() == 1, "counterexample did not hit");
            row("H06", "COUNTEREXAMPLE", "last-read-valid;paused-until-expired;actual-accept-after-deadline;platform=1");
        }
    }

    static void connectionAndBudget() throws Exception {
        // A bound but unconnected TCP socket owns this local port without a listening server.
        try (SocketChannel reserved = SocketChannel.open()) {
            reserved.bind(new InetSocketAddress(LOOP, 0));
            int port = ((InetSocketAddress) reserved.getLocalAddress()).getPort();
            Gate g = new Gate(1); DirectAdapter a = new DirectAdapter(g);
            Prepared p = new Prepared(port, future());
            Result r = a.execute(p, new Permit(p), NONE);
            require(r.reason.equals("ConnectException") && r.knowledge == Knowledge.MAY_HAVE_BEEN_SENT, "refusal not observed");
            Prepared second = new Prepared(port, future());
            require(a.execute(second, new Permit(second), NONE).reason.equals("budget-exhausted"), "refund/retry");
            require(g.remaining == 0 && a.accepted.get() == 1 && a.networkAttempts.get() == 1, "failed attempt repeated");
            row("H07", "PASS", "H-then-connect-refused;MAY_HAVE_BEEN_SENT;network=1;budget=0;next-H-rejected");
        }
    }

    static void mutant() throws Exception {
        try (Platform platform = new Platform()) {
            Gate g = new Gate(1);
            Prepared p = new Prepared(platform.port(), future());
            CountDownLatch checked = new CountDownLatch(1), proceed = new CountDownLatch(1);
            AtomicReference<Throwable> error = new AtomicReference<>();
            AtomicInteger invalidAccept = new AtomicInteger();
            Thread t = worker(() -> {
                g.lock.lock();
                try { require(g.enabled, "initial control"); } finally { g.lock.unlock(); }
                checked.countDown(); await(proceed); // BUG: gate discontinuity before H
                if (!g.enabled) invalidAccept.incrementAndGet();
                try (Socket socket = new Socket()) {
                    socket.connect(p.target, 1000); socket.setSoTimeout(1000);
                    socket.getOutputStream().write(p.bytes);
                    require(socket.getInputStream().read() >= 0, "mutant response");
                }
                return null;
            }, error);
            try { await(checked); g.disable(); } finally { proceed.countDown(); }
            join(t, error);
            require(invalidAccept.get() == 1 && platform.requests.get() == 1, "mutant undetected");
            row("H08", "COUNTEREXAMPLE", "mutant-unlock-before-H;control-first-but-platform=1");
        }
    }

    public static void main(String[] args) throws Exception {
        permitTests(); controlTests(); expiryTests(); connectionAndBudget(); mutant();
        row("HANDOFF_SUITE", "PASS", "8-oracles;2-required-counterexamples;candidate-contract-not-approved");
    }
}
