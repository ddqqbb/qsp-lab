package lab10;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * One-connection, loopback-only PostgreSQL v3 fault injector for synthetic LAB-10.
 * Requires JDBC sslmode=disable, gssEncMode=disable, preferQueryMode=simple.
 * It never logs frames: startup/SCRAM frames are relayed without interpretation.
 */
public final class PgCommitProxy implements AutoCloseable {
    public enum Mode { DROP_BEFORE_FORWARD, DROP_AFTER_COMMIT_RESPONSE }
    public record Evidence(Mode mode, boolean commitRequestSeen, boolean commitForwarded,
                           boolean commitCommandCompleteSeen, boolean idleReadySeen,
                           boolean injected, String failure) {}

    private static final byte[] COMMIT_QUERY = "COMMIT\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] COMMIT_COMMAND = "COMMIT\0".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_FRAME = 1024 * 1024;
    private final Mode mode;
    private final int targetPort;
    private final ServerSocket listener;
    private final Thread acceptThread;
    private final CountDownLatch hit = new CountDownLatch(1);
    private volatile Socket client;
    private volatile Socket upstream;
    private volatile Thread clientPump;
    private volatile Thread backendPump;
    private volatile boolean commitRequestSeen;
    private volatile boolean commitForwarded;
    private volatile boolean commitCommandCompleteSeen;
    private volatile boolean idleReadySeen;
    private volatile boolean injected;
    private volatile boolean closing;
    private volatile String failure;

    public PgCommitProxy(int targetPort, Mode mode) throws IOException {
        if (targetPort < 1 || targetPort > 65535 || mode == null)
            throw new IllegalArgumentException("invalid proxy parameters");
        this.targetPort = targetPort;
        this.mode = mode;
        listener = new ServerSocket();
        listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 1);
        listener.setSoTimeout(10_000);
        acceptThread = Thread.ofVirtual().name("lab10-pg-proxy-accept").start(this::accept);
    }

    public int localPort() { return listener.getLocalPort(); }

    /** False means no proven injection; a network error alone is never a hit. */
    public boolean awaitHit(Duration timeout) throws InterruptedException {
        if (timeout.isNegative() || timeout.compareTo(Duration.ofSeconds(30)) > 0)
            throw new IllegalArgumentException("bounded timeout required");
        return hit.await(timeout.toMillis(), TimeUnit.MILLISECONDS) && injected;
    }

    public Evidence evidence() {
        return new Evidence(mode, commitRequestSeen, commitForwarded,
                commitCommandCompleteSeen, idleReadySeen, injected, failure);
    }

    private void accept() {
        try {
            client = listener.accept();
            listener.close(); // Exactly one client; no unrelated connections are accepted.
            client.setSoTimeout(10_000);
            upstream = new Socket();
            upstream.connect(new InetSocketAddress("127.0.0.1", targetPort), 5_000);
            upstream.setSoTimeout(10_000);
            var clientIn = new DataInputStream(client.getInputStream());
            var serverOut = new DataOutputStream(upstream.getOutputStream());
            int length = clientIn.readInt();
            if (length < 8 || length > 10_000) throw new IOException("invalid startup length");
            byte[] startup = readExact(clientIn, length - 4);
            int protocol = ((startup[0] & 255) << 24) | ((startup[1] & 255) << 16)
                    | ((startup[2] & 255) << 8) | (startup[3] & 255);
            if (protocol != 196608) throw new IOException("only plain PostgreSQL v3 supported");
            serverOut.writeInt(length);
            serverOut.write(startup);
            serverOut.flush();
            Arrays.fill(startup, (byte) 0);
            clientPump = Thread.ofVirtual().name("lab10-pg-proxy-client").start(this::fromClient);
            backendPump = Thread.ofVirtual().name("lab10-pg-proxy-backend").start(this::fromBackend);
        } catch (IOException e) { failed("startup", e); }
    }

    private void fromClient() {
        try {
            var in = new DataInputStream(client.getInputStream());
            var out = new DataOutputStream(upstream.getOutputStream());
            while (!closing && !injected) {
                Frame frame = readFrame(in);
                boolean commit = frame.type == 'Q' && Arrays.equals(frame.body, COMMIT_QUERY);
                if (commit) {
                    if (commitRequestSeen) throw new IOException("second COMMIT outside probe scope");
                    commitRequestSeen = true;
                    if (mode == Mode.DROP_BEFORE_FORWARD) {
                        Arrays.fill(frame.body, (byte) 0);
                        inject();
                        return;
                    }
                    // Set before forwarding: the backend response can be immediate.
                    commitForwarded = true;
                }
                writeFrame(out, frame);
                Arrays.fill(frame.body, (byte) 0);
            }
        } catch (IOException e) { failed("client-relay", e); }
    }

    private void fromBackend() {
        try {
            var in = new DataInputStream(upstream.getInputStream());
            var out = new DataOutputStream(client.getOutputStream());
            while (!closing && !injected) {
                Frame frame = readFrame(in);
                if (commitForwarded && mode == Mode.DROP_AFTER_COMMIT_RESPONSE) {
                    // Suppress the entire COMMIT response, including CommandComplete.
                    if (frame.type == 'C' && Arrays.equals(frame.body, COMMIT_COMMAND))
                        commitCommandCompleteSeen = true;
                    if (frame.type == 'Z') {
                        idleReadySeen = frame.body.length == 1 && frame.body[0] == 'I';
                        Arrays.fill(frame.body, (byte) 0);
                        if (!commitCommandCompleteSeen || !idleReadySeen)
                            throw new IOException("COMMIT success response was not observed");
                        inject();
                        return;
                    }
                    Arrays.fill(frame.body, (byte) 0);
                } else {
                    writeFrame(out, frame);
                    Arrays.fill(frame.body, (byte) 0);
                }
            }
        } catch (IOException e) { failed("backend-relay", e); }
    }

    private record Frame(int type, byte[] body) {}
    private static Frame readFrame(DataInputStream in) throws IOException {
        int type = in.readUnsignedByte();
        int length = in.readInt();
        if (length < 4 || length > MAX_FRAME) throw new IOException("invalid frame length");
        return new Frame(type, readExact(in, length - 4));
    }
    private static byte[] readExact(DataInputStream in, int count) throws IOException {
        byte[] result = in.readNBytes(count);
        if (result.length != count) throw new EOFException("truncated frame");
        return result;
    }
    private static void writeFrame(DataOutputStream out, Frame frame) throws IOException {
        out.writeByte(frame.type);
        out.writeInt(frame.body.length + 4);
        out.write(frame.body);
        out.flush();
    }
    private void inject() {
        injected = true;
        closeSockets();
        hit.countDown();
    }
    private synchronized void failed(String phase, IOException error) {
        if (closing || injected) return;
        // Only exception type is retained; messages could contain connection data.
        if (failure == null) failure = phase + ":" + error.getClass().getSimpleName();
        closeSockets();
    }
    private void closeSockets() {
        closeQuietly(client);
        closeQuietly(upstream);
        closeQuietly(listener);
    }
    private static void closeQuietly(AutoCloseable value) {
        if (value != null) try { value.close(); } catch (Exception ignored) { }
    }
    @Override public void close() {
        closing = true;
        closeSockets();
        try {
            acceptThread.join(1_000);
            if (clientPump != null) clientPump.join(1_000);
            if (backendPump != null) backendPump.join(1_000);
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
