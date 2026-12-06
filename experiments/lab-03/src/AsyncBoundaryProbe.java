import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.concurrent.locks.ReentrantLock;

/** Synthetic scheduling probes of the public HttpClient API, not a production H. */
public final class AsyncBoundaryProbe {
    static void check(boolean condition, String why) {
        if (!condition) throw new AssertionError(why);
    }
    static void await(CountDownLatch latch) {
        try { check(latch.await(5, TimeUnit.SECONDS), "latch deadline"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }
    static void result(String name, String detail) {
        System.out.println("ASYNC\t" + name + "\tPASS\t" + detail);
    }
    static final class Platform implements AutoCloseable {
        final AtomicInteger requests = new AtomicInteger();
        final AtomicReference<String> body = new AtomicReference<>();
        final HttpServer server;
        final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        Platform() throws Exception {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(executor);
            server.createContext("/fixed", exchange -> {
                try (exchange) {
                    body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.US_ASCII));
                    requests.incrementAndGet();
                    exchange.sendResponseHeaders(200, 0);
                }
            });
            server.start();
        }
        URI uri() { return URI.create("http://localhost:" + server.getAddress().getPort() + "/fixed"); }
        public void close() { server.stop(0); executor.close(); }
    }
    // The first task cannot run until the test explicitly releases it. No timing guesses.
    static final class PausedExecutor implements Executor, AutoCloseable {
        final ExecutorService pool = Executors.newSingleThreadExecutor();
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger submissions = new AtomicInteger();
        PausedExecutor() { pool.execute(() -> await(release)); }
        public void execute(Runnable r) { submissions.incrementAndGet(); pool.execute(r); }
        public void close() { release.countDown(); pool.close(); }
    }
    static final class ProbeBody implements HttpRequest.BodyPublisher {
        final AtomicInteger subscriptions = new AtomicInteger();
        final AtomicReference<String> payload = new AtomicReference<>("before");
        public long contentLength() { return 6; }
        public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
            subscriptions.incrementAndGet();
            subscriber.onSubscribe(new Flow.Subscription() {
                final AtomicBoolean done = new AtomicBoolean();
                public void request(long n) {
                    if (n > 0 && done.compareAndSet(false, true)) {
                        subscriber.onNext(ByteBuffer.wrap(payload.get().getBytes(StandardCharsets.US_ASCII)));
                        subscriber.onComplete();
                    }
                }
                public void cancel() { done.set(true); }
            });
        }
    }
    static HttpRequest request(Platform platform, HttpRequest.BodyPublisher body) {
        return HttpRequest.newBuilder(platform.uri()).timeout(Duration.ofSeconds(4)).POST(body).build();
    }
    static HttpClient client(Executor executor) {
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(2))
            .proxy(new ProxySelector() {
                public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
                public void connectFailed(URI u, SocketAddress a, java.io.IOException e) {}
            }).executor(executor).build();
    }
    static void queuedAndMutableBody() throws Exception {
        try (var platform = new Platform(); var executor = new PausedExecutor(); var client = client(executor)) {
            var body = new ProbeBody();
            var future = client.sendAsync(request(platform, body), HttpResponse.BodyHandlers.discarding());
            check(executor.submissions.get() > 0 && body.subscriptions.get() == 0 && platform.requests.get() == 0,
                "sendAsync returned before dispatch/subscription");
            // An immutable HttpRequest does not freeze an arbitrary BodyPublisher.
            body.payload.set("after!");
            executor.release.countDown();
            check(future.get(5, TimeUnit.SECONDS).statusCode() == 200, "response");
            check(platform.requests.get() == 1 && platform.body.get().equals("after!"), "late mutable payload");
            result("returned_before_transport", "queued=1; subscriptions_at_return=0; requests_at_return=0; final_requests=1");
            result("request_does_not_freeze_publisher", "COUNTEREXAMPLE: before -> after! after sendAsync returned");
        }
    }
    static void cancellationBeforeExecution() throws Exception {
        try (var platform = new Platform(); var executor = new PausedExecutor(); var client = client(executor)) {
            var body = new ProbeBody();
            var future = client.sendAsync(request(platform, body), HttpResponse.BodyHandlers.discarding());
            check(future.cancel(true), "cancel accepted");
            executor.release.countDown();
            executor.pool.submit(() -> {}).get(5, TimeUnit.SECONDS);
            client.shutdownNow();
            check(client.awaitTermination(Duration.ofSeconds(5)), "client terminated");
            check(platform.requests.get() == 0 && body.subscriptions.get() == 0, "canceled before dispatch");
            result("future_cancel_before_dispatch", "cancel=true; subscriptions=0; requests=0; client_terminated=true");
        }
    }
    static void executorMayBlockCaller() throws Exception {
        var gate = new ReentrantLock(true);
        var enteredExecute = new CountDownLatch(1);
        var releaseExecute = new CountDownLatch(1);
        var observedHeld = new AtomicBoolean();
        var calls = new AtomicInteger();
        try (var platform = new Platform(); var pool = Executors.newCachedThreadPool()) {
            Executor executor = command -> {
                if (calls.incrementAndGet() == 1) {
                    observedHeld.set(gate.isHeldByCurrentThread());
                    enteredExecute.countDown();
                    await(releaseExecute);
                }
                pool.execute(command);
            };
            try (var client = client(executor); var caller = Executors.newSingleThreadExecutor()) {
                var task = caller.submit(() -> {
                    gate.lock();
                    try { return client.sendAsync(request(platform, HttpRequest.BodyPublishers.ofString("fixed!")),
                        HttpResponse.BodyHandlers.discarding()); }
                    finally { gate.unlock(); }
                });
                try {
                    await(enteredExecute);
                    check(observedHeld.get() && !task.isDone(), "execute runs synchronously in calling gate");
                    boolean acquired = gate.tryLock();
                    if (acquired) gate.unlock();
                    check(!acquired, "control must still wait for gate");
                } finally { releaseExecute.countDown(); }
                check(task.get(5, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS).statusCode() == 200, "response");
                result("async_api_can_block_gate", "executor.execute_on_caller=true; gate_held=true; control_cannot_acquire=true");
            }
        }
    }
    public static void main(String[] args) throws Exception {
        queuedAndMutableBody();
        cancellationBeforeExecution();
        executorMayBlockCaller();
    }
}
