package lab10;

import java.io.IOException;
import java.nio.file.Path;

/** Linux-only capability probe, not a standalone secret store or business authorization.
 * Callers own the one lifetime process FileLock, bounded storage mutex and admission fence.
 * Root must already exist with 0700 permissions; no implicit root/master initialization.
 */
public final class SafeFiles implements AutoCloseable {
    static { System.loadLibrary("lab10files"); }
    private long handle;
    // Deterministic adversarial probe only; unset during ordinary file/DB probes.
    static volatile Runnable readOpenProbeHook;
    static volatile java.util.function.IntConsumer publishPhaseProbeHook;
    private static void afterPublishPhaseForProbe(int phase) {
        var hook = publishPhaseProbeHook;
        if (hook != null) hook.accept(phase);
    }
    private static void afterReadOpenForProbe() {
        Runnable hook = readOpenProbeHook;
        if (hook != null) hook.run();
    }
    public SafeFiles(Path directory) throws IOException {
        handle = openRoot(directory.toAbsolutePath().toString());
    }
    private long live() throws IOException {
        if (handle == 0) throw new IOException("closed file store");
        return handle;
    }
    private static String filename(String ref) {
        if (ref == null || !ref.matches("[A-Za-z0-9_-]{1,128}"))
            throw new IllegalArgumentException("non-canonical opaque reference");
        return ref + ".enc";
    }
    /** Input must be a complete authenticated bounded record checked by the caller.
     * Native verifies actual temporary and published bytes equal this input. */
    public void publish(String ref, byte[] data) throws IOException { publish(ref, data, 0); }
    /** Child-process fault injection only: halt(81..85) after actual full temp write,
     * file fsync, rename, directory fsync, target readback respectively. Zero disables it. */
    public void publish(String ref, byte[] data, int haltAfterPhase) throws IOException {
        publish0(live(), filename(ref), data, haltAfterPhase);
    }
    public byte[] read(String ref) throws IOException { return read0(live(), filename(ref), false); }
    public byte[] syncAndRead(String ref) throws IOException { return read0(live(), filename(ref), true); }
    /** Includes safe already-absent recovery: fsync exact directory, verify ENOENT.
     * Logical deletion authorization and old-writer closure are the caller's responsibility. */
    public void delete(String ref) throws IOException { delete0(live(), filename(ref)); }
    /** No unlink: succeeds only for reliable ENOENT in the pinned, synced directory. */
    public void proveAbsent(String ref) throws IOException { absent0(live(), filename(ref)); }
    public void publishMaster(byte[] key) throws IOException {
        if (key == null || key.length != 32) throw new IllegalArgumentException("master length");
        publish0(live(), "master.key", key, 0);
    }
    public byte[] readMaster() throws IOException { return read0(live(), "master.key", false); }
    public byte[] syncAndReadMaster() throws IOException { return read0(live(), "master.key", true); }
    @Override public void close() { if (handle != 0) { close0(handle); handle = 0; } }
    private static native long openRoot(String directory) throws IOException;
    private static native void publish0(long handle, String name, byte[] data, int haltAfterPhase) throws IOException;
    private static native byte[] read0(long handle, String name, boolean sync) throws IOException;
    private static native void delete0(long handle, String name) throws IOException;
    private static native void absent0(long handle, String name) throws IOException;
    private static native void close0(long handle);
}
