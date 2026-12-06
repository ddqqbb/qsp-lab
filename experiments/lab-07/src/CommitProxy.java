import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** LAB-07: one owned loopback PostgreSQL v3 connection; simple-query COMMIT fault injection only.
 * All authentication/startup/data payloads remain opaque and are never logged.
 * A hit is protocol evidence, not the independent database readback that the harness must also perform.
 */
public final class CommitProxy implements AutoCloseable {
    public enum Mode { DROP_AFTER_COMMIT, DROP_BEFORE_COMMIT }
    public record Evidence(long frontendCommitFrames, long backendCommitFrames,
                           long commitBytesForwarded, long commitResponseBytesForwarded,
                           long backendPid, boolean hit, String failure) {}
    private static final int MAX_FRAME_BYTES=1<<20;
    private static final int SSL_REQUEST=80877103, GSS_REQUEST=80877104, V3_STARTUP=196608;
    private static final byte[] COMMIT_TAG="COMMIT\0".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ROLLBACK_TAG="ROLLBACK\0".getBytes(StandardCharsets.US_ASCII);
    private final int targetPort, localPort;
    private final Mode mode;
    private final ServerSocket listener;
    private final CopyOnWriteArrayList<String> eventLog=new CopyOnWriteArrayList<>();
    public final List<String> events=Collections.unmodifiableList(eventLog);
    private final AtomicLong clientRead=new AtomicLong(), serverRead=new AtomicLong();
    private final AtomicLong clientToServer=new AtomicLong(), serverToClient=new AtomicLong();
    private final AtomicLong frontendCommits=new AtomicLong(), backendCommits=new AtomicLong();
    private final AtomicLong commitForwarded=new AtomicLong(), commitResponseForwarded=new AtomicLong();
    private final AtomicLong backendPid=new AtomicLong(-1);
    private final AtomicReference<String> failure=new AtomicReference<>("");
    private final AtomicBoolean stopping=new AtomicBoolean(), hit=new AtomicBoolean();
    private final CountDownLatch hitLatch=new CountDownLatch(1);
    private final Object commitForwardLock=new Object();
    private final long startedNanos=System.nanoTime();
    private final Thread acceptThread;
    private volatile Thread frontendThread, backendThread;
    private volatile Socket client, server;
    private boolean commitInFlight; // accessed under commitForwardLock

    public CommitProxy(int targetPgPort, Mode mode) throws IOException {
        if(targetPgPort<1 || targetPgPort>65535) throw new IllegalArgumentException("invalid target port");
        this.targetPort=targetPgPort; this.mode=Objects.requireNonNull(mode);
        listener=new ServerSocket();
        listener.bind(new InetSocketAddress("127.0.0.1",0));
        listener.setSoTimeout(10_000);
        localPort=listener.getLocalPort();
        event("listening mode="+mode);
        acceptThread=Thread.ofPlatform().daemon(true).name("lab07-pg-accept").start(this::acceptOne);
    }
    public int port() { return localPort; }
    public boolean awaitHit() throws InterruptedException { return hitLatch.await(5,TimeUnit.SECONDS); }
    public Evidence evidence() {
        return new Evidence(frontendCommits.get(),backendCommits.get(),commitForwarded.get(),
                commitResponseForwarded.get(),backendPid.get(),hit.get(),failure.get());
    }
    private void acceptOne() {
        try {
            client=listener.accept(); listener.close();
            if(stopping.get()) { closeSocket(client); return; }
            server=new Socket();
            if(stopping.get()) { closeSocket(server); return; }
            server.connect(new InetSocketAddress("127.0.0.1",targetPort),3_000);
            if(stopping.get()) { closeSocket(server); return; }
            client.setTcpNoDelay(true); server.setTcpNoDelay(true);
            client.setSoTimeout(30_000); server.setSoTimeout(30_000);
            event("connection accepted");
            DataInputStream fromClient=new DataInputStream(new CountedInput(client.getInputStream(),clientRead));
            DataInputStream fromServer=new DataInputStream(new CountedInput(server.getInputStream(),serverRead));
            OutputStream toClient=client.getOutputStream(), toServer=server.getOutputStream();
            startup(fromClient,fromServer,toClient,toServer);
            if(stopping.get()) return;
            backendThread=Thread.ofPlatform().daemon(true).name("lab07-pg-backend").start(() -> backend(fromServer,toClient));
            frontendThread=Thread.ofPlatform().daemon(true).name("lab07-pg-frontend").start(() -> frontend(fromClient,toServer));
        } catch(IOException | RuntimeException e) { fail(e); }
        finally { if(stopping.get()) { closeSocket(client); closeSocket(server); } }
    }
    private void startup(DataInputStream in,DataInputStream backend,OutputStream out,OutputStream upstream) throws IOException {
        // SSL/GSS negotiation replies are one raw byte, not typed backend messages.
        for(int negotiations=0;negotiations<3;negotiations++) {
            int length=in.readInt(); checkLength(length,8);
            byte[] body=readExact(in,length-4); int code=ByteBuffer.wrap(body).getInt();
            if(code!=V3_STARTUP && code!=SSL_REQUEST && code!=GSS_REQUEST) throw new IOException("unsupported startup kind");
            byte[] packet=startupPacket(length,body);
            upstream.write(packet); upstream.flush(); clientToServer.addAndGet(packet.length);
            if(code==V3_STARTUP) { event("startup forwarded"); return; }
            int answer=backend.read(); if(answer<0) throw new EOFException("startup negotiation EOF");
            if(answer!='N') throw new IOException("encrypted transport unsupported");
            out.write(answer); out.flush(); serverToClient.incrementAndGet();
            event("unencrypted negotiation continued");
        }
        throw new IOException("too many startup negotiations");
    }
    private void frontend(DataInputStream in,OutputStream out) {
        try {
            while(!stopping.get()) {
                Frame frame=readFrame(in);
                if(frame==null) { shutdown("frontend EOF"); return; }
                // Do not mistake query text inside an INSERT, a batch, or a protocol body for COMMIT.
                boolean commit=frame.type=='Q' && standaloneCommit(frame.body);
                if(commit) {
                    frontendCommits.incrementAndGet(); event("frontend COMMIT observed frameBytes="+frame.bytes.length);
                    if(mode==Mode.DROP_BEFORE_COMMIT) {
                        event("COMMIT dropped beforeforward commitBytesForwarded=0");
                        inject("before COMMIT forwarding"); return;
                    }
                    synchronized(commitForwardLock) {
                        commitInFlight=true;
                        out.write(frame.bytes); out.flush();
                        clientToServer.addAndGet(frame.bytes.length); commitForwarded.addAndGet(frame.bytes.length);
                        event("frontend COMMIT forwarded frameBytes="+frame.bytes.length);
                    }
                } else {
                    out.write(frame.bytes); out.flush(); clientToServer.addAndGet(frame.bytes.length);
                }
                if(frame.type=='X') { shutdown("frontend Terminate"); return; }
            }
        } catch(IOException | RuntimeException e) { fail(e); }
    }
    private void backend(DataInputStream in,OutputStream out) {
        try {
            while(!stopping.get()) {
                Frame frame=readFrame(in);
                if(frame==null) { shutdown("backend EOF"); return; }
                if(frame.type=='K' && frame.body.length==8) {
                    backendPid.set(Integer.toUnsignedLong(ByteBuffer.wrap(frame.body).getInt()));
                    // The following four bytes are a cancellation secret: forwarded only, never recorded.
                    event("backend PID observed pid="+backendPid.get());
                }
                if(frame.type=='C' && Arrays.equals(frame.body,COMMIT_TAG)) {
                    synchronized(commitForwardLock) {
                        backendCommits.incrementAndGet();
                        event("backend CommandComplete COMMIT observed frameBytes="+frame.bytes.length);
                        if(commitInFlight && mode==Mode.DROP_AFTER_COMMIT) {
                            if(commitForwarded.get()==0) throw new IOException("commit forwarding evidence missing");
                            event("COMMIT response dropped frameBytes="+frame.bytes.length+" commitResponseBytesForwarded=0");
                            // Neither this CommandComplete frame nor the following ReadyForQuery is forwarded.
                            inject("after backend CommandComplete COMMIT"); return;
                        }
                    }
                }
                if(frame.type=='C' && Arrays.equals(frame.body,ROLLBACK_TAG)) event("backend CommandComplete ROLLBACK observed");
                out.write(frame.bytes); out.flush(); serverToClient.addAndGet(frame.bytes.length);
                if(frame.type=='C' && Arrays.equals(frame.body,COMMIT_TAG)) commitResponseForwarded.addAndGet(frame.bytes.length);
            }
        } catch(IOException | RuntimeException e) { fail(e); }
    }
    private void inject(String boundary) {
        hit.set(true); event("fault hit="+boundary);
        shutdown("injected disconnect");
        hitLatch.countDown(); // A successful await observes closed sockets, not merely an armed injection.
    }
    private void fail(Exception e) {
        if(!stopping.get()) {
            // Exception messages can originate from data-bearing protocol paths; keep only the class.
            failure.compareAndSet("",e.getClass().getSimpleName());
            event("proxy failure type="+e.getClass().getSimpleName());
            shutdown("proxy failure");
        }
    }
    private void shutdown(String reason) {
        if(stopping.compareAndSet(false,true)) {
            try { listener.close(); } catch(IOException ignored) {}
            closeSocket(client); closeSocket(server);
            event("closed reason="+reason+" frontendReadBytes="+clientRead.get()+" backendReadBytes="+serverRead.get()
                    +" upstreamBytes="+clientToServer.get()+" downstreamBytes="+serverToClient.get()
                    +" commitBytesForwarded="+commitForwarded.get()+" commitResponseBytesForwarded="+commitResponseForwarded.get());
        }
    }
    private void event(String value) { eventLog.add(Instant.now()+" elapsedNanos="+(System.nanoTime()-startedNanos)+" "+value); }
    private static boolean standaloneCommit(byte[] body) {
        if(body.length<1 || body[body.length-1]!=0) return false;
        String sql=new String(body,0,body.length-1,StandardCharsets.US_ASCII).strip();
        if(sql.endsWith(";")) sql=sql.substring(0,sql.length()-1).strip();
        return sql.equalsIgnoreCase("COMMIT");
    }
    private record Frame(int type,byte[] body,byte[] bytes) {}
    private static Frame readFrame(DataInputStream in) throws IOException {
        int type=in.read(); if(type<0) return null;
        int length=in.readInt(); checkLength(length,4);
        byte[] body=readExact(in,length-4);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream(length+1); DataOutputStream data=new DataOutputStream(bytes);
        data.writeByte(type); data.writeInt(length); data.write(body);
        return new Frame(type,body,bytes.toByteArray());
    }
    private static byte[] startupPacket(int length,byte[] body) throws IOException {
        ByteArrayOutputStream bytes=new ByteArrayOutputStream(length); DataOutputStream data=new DataOutputStream(bytes);
        data.writeInt(length); data.write(body); return bytes.toByteArray();
    }
    private static byte[] readExact(DataInputStream in,int length) throws IOException {
        byte[] bytes=in.readNBytes(length); if(bytes.length!=length) throw new EOFException("incomplete frame"); return bytes;
    }
    private static void checkLength(int length,int minimum) throws IOException {
        if(length<minimum || length>MAX_FRAME_BYTES) throw new IOException("invalid bounded frame length");
    }
    private static void closeSocket(Socket socket) { if(socket!=null) try { socket.close(); } catch(IOException ignored) {} }
    private static final class CountedInput extends FilterInputStream {
        private final AtomicLong count;
        CountedInput(InputStream in,AtomicLong count) { super(in); this.count=count; }
        @Override public int read() throws IOException { int result=in.read(); if(result>=0) count.incrementAndGet(); return result; }
        @Override public int read(byte[] bytes,int offset,int length) throws IOException {
            int n=in.read(bytes,offset,length); if(n>0) count.addAndGet(n); return n;
        }
    }
    @Override public void close() {
        shutdown("owner close");
        for(Thread thread:new Thread[]{acceptThread,frontendThread,backendThread}) if(thread!=null && thread!=Thread.currentThread()) {
            try { thread.join(2_000); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); return; }
            if(thread.isAlive()) failure.compareAndSet("","ThreadCleanupTimeout");
        }
    }
}
