import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** LAB-03 only: loopback HTTP/1.1 fixtures, synthetic bytes, no real endpoint. */
public final class TransportProbe {
    static final byte[] BODY = "id=synthetic-lab03&quantity=1".getBytes(StandardCharsets.US_ASCII);
    static final Duration TIMEOUT = Duration.ofMillis(900);
    enum Fault { OK, EOF, RESET, PARTIAL_RESPONSE, REDIRECT307, REDIRECT308, AUTH401,
        UNAVAILABLE503, TIMEOUT, REUSE_EOF, CLOSE_BEFORE_READ }
    record Observation(String outcome, int calls) {}

    public static void main(String[] args) throws Exception {
        System.out.println("TRANSPORT\tclient\tmethod\tfault\tapiCalls\tconnections\tfullRequests\tinjected\toutcome\toracle");
        for (String client : List.of("jdk", "url-default", "url-fixed", "raw")) {
            for (Fault fault : Fault.values()) {
                runCase(client, "POST", fault);
            }
        }
        for (Fault fault : List.of(Fault.EOF, Fault.RESET, Fault.REUSE_EOF)) {
            runCase("jdk", "DELETE", fault);
            runCase("jdk", "GET", fault); // diagnostic control; not a trade request
        }
        runCase("jdk-auth", "POST", Fault.AUTH401);
        try (FakePlatform platform = new FakePlatform(Fault.EOF)) {
            raw(platform.uri(), "POST");
            raw(platform.uri(), "POST"); // deliberately broken application retry control
            platform.check();
            check(platform.requests.get() == 2, "application retry counter must detect two requests");
            print("application-retry", "POST", Fault.EOF, 2, platform, "two-calls", "DETECTED_DUPLICATE_CONTROL");
        }
    }

    static void runCase(String client, String method, Fault fault) throws Exception {
        try (FakePlatform platform = new FakePlatform(fault)) {
            Observation result = switch (client) {
                case "jdk", "jdk-auth" -> jdk(platform, method, client.equals("jdk-auth"));
                case "url-default", "url-fixed" -> url(platform, method, client.equals("url-fixed"));
                case "raw" -> new Observation(raw(platform.uri(), method), 1);
                default -> throw new AssertionError(client);
            };
            platform.check();
            int requests = platform.requests.get();
            check(platform.injected.get() == 1, client + "/" + fault + " injection not hit");
            check(requests >= (fault == Fault.CLOSE_BEFORE_READ ? 0 : 1), "request not observed");
            if (client.equals("raw")) check(requests <= 1, "raw duplicate");
            if ((client.equals("jdk") && !method.equals("GET")) || client.equals("url-fixed")) {
                check(requests <= 1, client + " unexpectedly replayed processed " + method);
            }
            if (client.equals("url-default") && !System.getProperty("sun.net.http.retryPost", "true").equals("false")
                    && List.of(Fault.EOF, Fault.RESET, Fault.REUSE_EOF, Fault.REDIRECT307).contains(fault)) {
                check(requests == 2, "buffered HttpURLConnection negative control must detect duplicate");
            }
            if (client.startsWith("jdk") && System.getProperty("jdk.httpclient.disableRetryConnect", "false").equals("true")
                    && System.getProperty("jdk.httpclient.redirects.retrylimit", "5").equals("1")) {
                check(platform.connections.get() <= 1, "hardened profile opened another connection");
            }
            String oracle = requests > 1 ? "DETECTED_REPLAY" : "OBSERVED_LE_1";
            print(client, method, fault, result.calls, platform, result.outcome, oracle);
        }
    }

    static Observation jdk(FakePlatform platform, String method, boolean authenticate) throws Exception {
        HttpClient.Builder builder = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(TIMEOUT)
                .proxy(new ProxySelector() {
                    public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
                    public void connectFailed(URI u, SocketAddress a, IOException e) {}
                });
        if (authenticate) builder.authenticator(new Authenticator() {
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication("synthetic", "not-a-secret".toCharArray());
            }
        });
        try (HttpClient client = builder.build()) {
            if (platform.fault == Fault.REUSE_EOF) {
                var warm = HttpRequest.newBuilder(platform.warmUri()).timeout(TIMEOUT).GET().build();
                check(client.send(warm, HttpResponse.BodyHandlers.discarding()).statusCode() == 200, "warmup");
            }
            HttpRequest request = HttpRequest.newBuilder(platform.uri()).timeout(TIMEOUT)
                    .method(method, HttpRequest.BodyPublishers.ofByteArray(BODY)).build();
            try {
                return new Observation("HTTP_" + client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode(), 1);
            } catch (IOException e) { return new Observation(e.getClass().getSimpleName(), 1); }
        }
    }

    static Observation url(FakePlatform platform, String method, boolean fixed) throws Exception {
        if (platform.fault == Fault.REUSE_EOF) {
            HttpURLConnection warm = (HttpURLConnection) platform.warmUri().toURL().openConnection(Proxy.NO_PROXY);
            warm.setReadTimeout((int) TIMEOUT.toMillis());
            warm.setConnectTimeout((int) TIMEOUT.toMillis());
            try (InputStream in = warm.getInputStream()) { in.readAllBytes(); }
        }
        HttpURLConnection conn = (HttpURLConnection) platform.uri().toURL().openConnection(Proxy.NO_PROXY);
        conn.setConnectTimeout((int) TIMEOUT.toMillis());
        conn.setReadTimeout((int) TIMEOUT.toMillis());
        conn.setRequestMethod(method);
        conn.setDoOutput(true);
        if (fixed) { conn.setFixedLengthStreamingMode(BODY.length); conn.setInstanceFollowRedirects(false); }
        try {
            try (OutputStream out = conn.getOutputStream()) { out.write(BODY); }
            int status = conn.getResponseCode();
            InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in != null) try (in) { in.readAllBytes(); }
            return new Observation("HTTP_" + status, 1);
        } catch (IOException e) { return new Observation(e.getClass().getSimpleName(), 1); }
        finally { conn.disconnect(); }
    }

    // Fresh socket, one address/connect, one fixed serialization/write, no retry/redirect/auth machinery.
    // This is a test reference, NOT a production TLS/HTTP implementation.
    static String raw(URI uri, String method) {
        check(uri.getHost().equals("127.0.0.1"), "loopback only");
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", uri.getPort()), (int) TIMEOUT.toMillis());
            socket.setSoTimeout((int) TIMEOUT.toMillis());
            byte[] header = (method + " /write HTTP/1.1\r\nHost: 127.0.0.1:" + uri.getPort()
                    + "\r\nContent-Length: " + BODY.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            bytes.writeBytes(header); bytes.writeBytes(BODY);
            socket.getOutputStream().write(bytes.toByteArray());
            String response = new String(socket.getInputStream().readNBytes(4096), StandardCharsets.US_ASCII);
            if (response.isEmpty()) return "EOF";
            int split = response.indexOf("\r\n\r\n");
            if (split < 0) return "INCOMPLETE_HEADERS";
            int declared = -1;
            for (String line : response.substring(0, split).split("\r\n")) {
                if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) declared = Integer.parseInt(line.substring(15).trim());
            }
            if (declared < 0 || response.length() - split - 4 != declared) return "INCOMPLETE_RESPONSE";
            return "HTTP_" + response.split(" ")[1];
        } catch (IOException e) { return e.getClass().getSimpleName(); }
    }

    static final class FakePlatform implements AutoCloseable {
        final Fault fault;
        final ServerSocket server;
        final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
        final AtomicInteger connections = new AtomicInteger(), requests = new AtomicInteger(), injected = new AtomicInteger();
        final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final Thread acceptor;
        volatile boolean closed;
        FakePlatform(Fault fault) throws IOException {
            this.fault = fault;
            server = new ServerSocket();
            server.bind(new InetSocketAddress("127.0.0.1", 0));
            acceptor = Thread.ofPlatform().name("lab03-fake-platform").start(() -> {
                try {
                    while (!closed) {
                        Socket socket = server.accept();
                        int accepted = connections.incrementAndGet();
                        sockets.add(socket);
                        workers.submit(() -> handle(socket, accepted));
                    }
                } catch (IOException e) { if (!closed) failure.compareAndSet(null, e); }
            });
        }
        URI uri() { return URI.create("http://127.0.0.1:" + server.getLocalPort() + "/write"); }
        URI warmUri() { return URI.create("http://127.0.0.1:" + server.getLocalPort() + "/warm"); }
        void handle(Socket socket, int accepted) {
            try (socket) {
                socket.setSoTimeout(2000);
                if (fault == Fault.CLOSE_BEFORE_READ && accepted == 1) {
                    injected.incrementAndGet(); socket.setSoLinger(true, 0); return;
                }
                String request = readRequest(socket);
                if (request == null) return;
                if (request.split(" ")[1].equals("/warm")) {
                    respond(socket, 200, "", true);
                    request = readRequest(socket);
                    if (request == null) return;
                }
                int n = requests.incrementAndGet();
                if (n > 1 || fault == Fault.CLOSE_BEFORE_READ) { respond(socket, 200, "", false); return; }
                injected.incrementAndGet();
                switch (fault) {
                    case EOF, REUSE_EOF -> { }
                    case RESET -> socket.setSoLinger(true, 0);
                    case PARTIAL_RESPONSE -> socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nx".getBytes(StandardCharsets.US_ASCII));
                    case REDIRECT307, REDIRECT308 -> respond(socket, fault == Fault.REDIRECT307 ? 307 : 308,
                            "Location: http://127.0.0.1:" + server.getLocalPort() + "/redirected\r\n", false);
                    case AUTH401 -> respond(socket, 401, "WWW-Authenticate: Basic realm=\"lab03\"\r\n", false);
                    case UNAVAILABLE503 -> respond(socket, 503, "Retry-After: 0\r\n", false);
                    case TIMEOUT -> { Thread.sleep(1200); }
                    case OK -> respond(socket, 200, "", false);
                    default -> throw new AssertionError(fault);
                }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            catch (SocketException | EOFException e) { /* client closed during bounded fault */ }
            catch (Throwable e) { if (!closed) failure.compareAndSet(null, e); }
            finally { sockets.remove(socket); }
        }
        void check() {
            Throwable problem = failure.get();
            if (problem != null) throw new AssertionError("fake platform failure", problem);
        }
        public void close() throws Exception {
            closed = true; server.close();
            for (Socket socket : sockets) socket.close();
            workers.shutdownNow();
            TransportProbe.check(workers.awaitTermination(3, TimeUnit.SECONDS), "worker cleanup timed out");
            acceptor.join(3000);
            TransportProbe.check(!acceptor.isAlive(), "acceptor cleanup timed out");
            check();
        }
    }

    static String readRequest(Socket socket) throws IOException {
        InputStream in = socket.getInputStream();
        ByteArrayOutputStream header = new ByteArrayOutputStream();
        int state = 0;
        while (state < 4) {
            int b = in.read();
            if (b < 0) { if (header.size() == 0) return null; throw new EOFException("partial header"); }
            header.write(b);
            state = switch (state) { case 0 -> b == '\r' ? 1 : 0; case 1 -> b == '\n' ? 2 : 0;
                case 2 -> b == '\r' ? 3 : 0; case 3 -> b == '\n' ? 4 : 0; default -> 4; };
            if (header.size() > 16384) throw new IOException("oversized headers");
        }
        String text = header.toString(StandardCharsets.US_ASCII);
        int length = 0;
        for (String line : text.split("\r\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) length = Integer.parseInt(line.substring(15).trim());
            if (line.toLowerCase(Locale.ROOT).startsWith("transfer-encoding:")) throw new IOException("unsupported fixture encoding");
        }
        if (length > 4096) throw new IOException("oversized body");
        byte[] body = in.readNBytes(length);
        if (body.length != length) throw new EOFException("partial body");
        if (!text.split(" ")[1].equals("/warm") && !Arrays.equals(body, BODY)) throw new IOException("fixture body mismatch");
        return text;
    }
    static void respond(Socket socket, int status, String extra, boolean keepAlive) throws IOException {
        socket.getOutputStream().write(("HTTP/1.1 " + status + " Synthetic\r\nContent-Length: 2\r\n" + extra
                + "Connection: " + (keepAlive ? "keep-alive" : "close") + "\r\n\r\nOK").getBytes(StandardCharsets.US_ASCII));
    }
    static void print(String client, String method, Fault fault, int calls, FakePlatform platform, String outcome, String oracle) {
        System.out.printf("TRANSPORT\t%s\t%s\t%s\t%d\t%d\t%d\t%d\t%s\t%s%n", client, method, fault,
                calls, platform.connections.get(), platform.requests.get(), platform.injected.get(), outcome, oracle);
    }
    static void check(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
