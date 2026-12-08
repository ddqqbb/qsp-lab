package lab10;

import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/** AC-08/15/16 seam experiment, NOT an Account implementation or a permission API.
 * One JVM owns the actual lifetime lock, one bounded storage mutex serializes file work,
 * and the gate publishes fail-closed immutable heads without waiting for file work.
 * The SQL schema is only the necessary subset of the original three record families.
 */
public final class FenceProbe {
    private static final int WAIT_SECONDS = 10;
    private static Properties db;
    private static String schemaName = "lab10_fence";
    private static final List<String> results = new ArrayList<>();
    record Head(long generation, boolean publish, String deleteOperation, boolean durableDisableProven) {}
    record Token(String store, String operation, String ref, long revision, long generation) {}
    record FileEvidence(Token token) {}
    record DeleteEvidence(String ref, long generation, String operation) {}
    record State(boolean disabled, long generation, String stage, String deletion,
                 int stagedCredentials, int retainedOperations) {}

    static Connection connection() throws SQLException {
        Connection c = DriverManager.getConnection(db.getProperty("url"), db.getProperty("user"),
                                                   db.getProperty("password"));
        c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        try (Statement s = c.createStatement()) {
            s.execute("SET search_path TO " + schemaName);
            s.execute("SET statement_timeout = '10s'");
            s.execute("SET lock_timeout = '5s'");
        }
        return c;
    }
    static void schema() throws Exception {
        try (Connection c = connection(); Statement s = c.createStatement()) {
            // CREATE, not DROP/replace: an unexpected prior run must be investigated.
            s.execute("CREATE SCHEMA " + schemaName);
            s.execute("CREATE TABLE account_secret_store (id text PRIMARY KEY, generation bigint NOT NULL, disabled boolean NOT NULL)");
            s.execute("CREATE TABLE account_operation (id text PRIMARY KEY, store_id text NOT NULL REFERENCES account_secret_store, ref text UNIQUE NOT NULL, revision bigint NOT NULL, execution_generation bigint NOT NULL, stage_state text NOT NULL, delete_operation text UNIQUE, delete_state text NOT NULL)");
            s.execute("CREATE TABLE account_credential (ref text PRIMARY KEY, store_id text NOT NULL REFERENCES account_secret_store, revision bigint NOT NULL, credential_state text NOT NULL, file_state text NOT NULL)");
        }
    }

    static final class Scenario implements AutoCloseable {
        final String name;
        final Path directory;
        final SafeFiles files;
        final ReentrantLock gate = new ReentrantLock(true);
        final ReentrantLock storage = new ReentrantLock(true);
        final Token token;
        final byte[] master = new byte[32];
        final AtomicLong sequence = new AtomicLong();
        final List<String> events = Collections.synchronizedList(new ArrayList<>());
        volatile Head head = new Head(1, true, null, false);
        Scenario(String name, Path root) throws Exception {
            this.name = name;
            directory = privateDirectory(root.resolve(name));
            files = new SafeFiles(directory);
            new SecureRandom().nextBytes(master);
            token = new Token(name, "stage-" + name, "ref-" + name, 1, 1);
            enterGate();
            try (Connection c = connection()) {
                c.setAutoCommit(false);
                update(c, "INSERT INTO account_secret_store VALUES (?,1,false)", name);
                update(c, "INSERT INTO account_operation VALUES (?,?,?,1,1,'RESERVED',NULL,'NONE')",
                        token.operation(), name, token.ref());
                c.commit(); event("RESERVATION_COMMITTED");
            } finally { gate.unlock(); }
        }
        void event(String value) { events.add(sequence.incrementAndGet() + ":" + value); }
        void enterGate() throws Exception {
            require(!storage.isHeldByCurrentThread(), "forbidden mutex -> gate/DB lock order");
            require(gate.tryLock(WAIT_SECONDS, TimeUnit.SECONDS), "gate budget exceeded");
        }
        void enterStorage() throws Exception {
            require(!gate.isHeldByCurrentThread(), "forbidden gate -> mutex/I/O lock order");
            require(storage.tryLock(WAIT_SECONDS, TimeUnit.SECONDS), "storage budget exceeded; remains pending");
        }
        boolean allowed(Token original) {
            Head h = head;
            return h != null && h.publish() && h.generation() == original.generation()
                    && token.equals(original); // stale caller cannot refresh its token from the head
        }
        CredentialRecord.Identity identity() {
            return new CredentialRecord.Identity(name, "synthetic-installation", token.ref(), 1,
                    token.operation(), "SYNTHETIC", "REAL");
        }
        FileEvidence publish(CountDownLatch admitted, CountDownLatch continueIo) throws Exception {
            enterStorage();
            try {
                if (!allowed(token)) { event("OLD_FILE_ADMISSION_REJECTED"); return null; }
                event("FILE_ADMITTED_INSIDE_MUTEX");
                byte[] key = "synthetic-api-key".getBytes(StandardCharsets.UTF_8);
                byte[] secret = "synthetic-api-secret".getBytes(StandardCharsets.UTF_8);
                byte[] encoded;
                try { encoded = CredentialRecord.encrypt(master, identity(), key, secret); }
                finally { Arrays.fill(key, (byte) 0); Arrays.fill(secret, (byte) 0); }
                // Native then compares actual temporary bytes to this fully authenticated buffer.
                try (CredentialRecord.Material ignored = CredentialRecord.decrypt(master, identity(), encoded)) {
                    event("PREPUBLICATION_BUFFER_AUTHENTICATED");
                }
                if (admitted != null) SafeFiles.publishPhaseProbeHook = phase -> {
                    if (phase == 2) {
                        event("ACTUAL_TEMP_WRITTEN_AND_FILE_FSYNC_COMPLETED");
                        admitted.countDown();
                        try { await(continueIo); }
                        catch (Exception failure) { throw new IllegalStateException("bounded I/O probe barrier failed", failure); }
                    }
                };
                try { files.publish(token.ref(), encoded); }
                finally { SafeFiles.publishPhaseProbeHook = null; }
                try (CredentialRecord.Material ignored = CredentialRecord.decrypt(master, identity(),
                        files.read(token.ref()))) { event("AUTHENTICATED_FILE_PUBLISHED"); }
                return new FileEvidence(token);
            } finally { storage.unlock(); }
        }
        boolean finish(FileEvidence evidence, boolean omitFenceMutant) throws Exception {
            if (evidence == null) return false;
            enterGate();
            try (Connection c = connection()) {
                c.setAutoCommit(false);
                boolean disabled;
                long generation;
                try (PreparedStatement p = c.prepareStatement("SELECT disabled,generation FROM account_secret_store WHERE id=? FOR UPDATE")) {
                    p.setString(1, name);
                    try (ResultSet r = p.executeQuery()) { require(r.next(), "missing store"); disabled = r.getBoolean(1); generation = r.getLong(2); }
                }
                boolean original;
                try (PreparedStatement p = c.prepareStatement("SELECT ref,revision,execution_generation,stage_state FROM account_operation WHERE id=? FOR UPDATE")) {
                    p.setString(1, token.operation());
                    try (ResultSet r = p.executeQuery()) {
                        require(r.next(), "missing operation");
                        original = r.getString(1).equals(token.ref()) && r.getLong(2) == token.revision()
                                && r.getLong(3) == token.generation() && r.getString(4).equals("RESERVED");
                    }
                }
                if (!omitFenceMutant && (disabled || generation != token.generation() || !original
                        || !allowed(token) || !evidence.token().equals(token))) {
                    c.rollback(); event("LATE_STAGED_REJECTED"); return false;
                }
                update(c, "INSERT INTO account_credential VALUES (?,?,1,'STAGED','PUBLISHED')", token.ref(), name);
                update(c, "UPDATE account_operation SET stage_state='STAGED' WHERE id=?", token.operation());
                c.commit(); event(omitFenceMutant ? "MUTANT_STAGED_WITHOUT_FENCE" : "STAGED_COMMITTED");
                return true;
            } finally { gate.unlock(); }
        }
        void disableForDelete() throws Exception {
            disableForDelete(false);
        }
        void disableForDelete(boolean rollbackAfterHead) throws Exception {
            enterGate();
            try (Connection c = connection()) {
                c.setAutoCommit(false);
                long next;
                try (PreparedStatement p = c.prepareStatement("SELECT generation FROM account_secret_store WHERE id=? FOR UPDATE")) {
                    p.setString(1, name);
                    try (ResultSet r = p.executeQuery()) { require(r.next(), "missing store"); next = r.getLong(1) + 1; }
                }
                // File admission does not take gate: close it BEFORE attempting COMMIT.
                // On COMMIT/publication uncertainty this deny stays; never auto-reopen.
                head = new Head(next, false, "delete-" + name, false);
                event("HEAD_CLOSED_BEFORE_DISABLE_COMMIT");
                update(c, "UPDATE account_secret_store SET disabled=true,generation=? WHERE id=?", next, name);
                update(c, "UPDATE account_operation SET execution_generation=?,stage_state=CASE WHEN stage_state='RESERVED' THEN 'CLOSED' ELSE stage_state END,delete_operation=?,delete_state='PENDING' WHERE id=?",
                        next, "delete-" + name, token.operation());
                update(c, "UPDATE account_credential SET credential_state='DISABLED' WHERE ref=?", token.ref());
                if (rollbackAfterHead) {
                    c.rollback(); event("INJECTED_DISABLE_ROLLBACK_AFTER_HEAD_CLOSE"); return;
                }
                c.commit();
                head = new Head(next, false, "delete-" + name, true);
                event("DISABLE_COMMITTED");
            } finally { gate.unlock(); }
        }
        DeleteEvidence deleteFile() throws Exception {
            enterStorage(); // proves earlier holder's I/O ended, not cancellation or timeout
            try {
                Head h = head;
                require(h != null && !h.publish() && h.durableDisableProven() && h.generation() > token.generation()
                        && ("delete-" + name).equals(h.deleteOperation()), "delete head not proved");
                event("DELETE_DRAINED_MUTEX");
                files.delete(token.ref()); // native relative unlink + directory fsync + proved absence
                event("DELETE_FILE_DURABLE_API_BOUNDARY");
                return new DeleteEvidence(token.ref(), h.generation(), h.deleteOperation());
            } finally { storage.unlock(); }
        }
        void receipt(DeleteEvidence evidence) throws Exception {
            enterGate();
            try (Connection c = connection()) {
                c.setAutoCommit(false);
                try (PreparedStatement p = c.prepareStatement("SELECT s.disabled,s.generation,o.delete_operation,o.ref,o.execution_generation FROM account_secret_store s JOIN account_operation o ON o.store_id=s.id WHERE s.id=? FOR UPDATE OF s,o")) {
                    p.setString(1, name);
                    try (ResultSet r = p.executeQuery()) {
                        require(r.next() && r.getBoolean(1) && r.getLong(2) == evidence.generation()
                                && r.getString(3).equals(evidence.operation()) && r.getString(4).equals(evidence.ref())
                                && r.getLong(5) == evidence.generation(), "delete receipt fence/identity mismatch");
                    }
                }
                require(head != null && !head.publish() && head.durableDisableProven() && head.generation() == evidence.generation(), "delete memory head mismatch");
                update(c, "UPDATE account_operation SET delete_state='DELETED' WHERE id=?", token.operation());
                update(c, "UPDATE account_credential SET file_state='DELETED' WHERE ref=?", token.ref());
                c.commit(); event("DELETE_RECEIPT_COMMITTED");
            } finally { gate.unlock(); }
        }
        State state() throws Exception {
            require(!storage.isHeldByCurrentThread(), "DB query within storage mutex");
            // New connection: independent committed-state observation, not cached local data.
            try (Connection c = connection(); PreparedStatement p = c.prepareStatement(
                    "SELECT s.disabled,s.generation,o.stage_state,o.delete_state,(SELECT count(*) FROM account_credential c WHERE c.store_id=s.id AND c.credential_state='STAGED'),(SELECT count(*) FROM account_operation x WHERE x.store_id=s.id) FROM account_secret_store s JOIN account_operation o ON o.store_id=s.id WHERE s.id=?")) {
                p.setString(1, name);
                try (ResultSet r = p.executeQuery()) {
                    require(r.next(), "missing independent state");
                    return new State(r.getBoolean(1), r.getLong(2), r.getString(3), r.getString(4), r.getInt(5), r.getInt(6));
                }
            }
        }
        void rebuildClosedHead() throws Exception {
            head = null; // no head is deny, never default-open
            require(!allowed(token), "missing head granted admission");
            enterGate();
            try (Connection c = connection(); PreparedStatement p = c.prepareStatement(
                    "SELECT s.disabled,s.generation,o.id,o.ref,o.revision,o.execution_generation,o.delete_operation,o.delete_state FROM account_secret_store s JOIN account_operation o ON o.store_id=s.id WHERE s.id=? AND o.id=?")) {
                p.setString(1, token.store());
                p.setString(2, token.operation());
                try (ResultSet r = p.executeQuery()) {
                    require(r.next(), "original deletion registration missing");
                    String actualDeleteOperation = r.getString(7);
                    String actualDeleteState = r.getString(8);
                    require(r.getBoolean(1) && r.getLong(2) > token.generation()
                            && token.operation().equals(r.getString(3))
                            && token.ref().equals(r.getString(4)) && token.revision() == r.getLong(5)
                            && r.getLong(6) == r.getLong(2)
                            && ("delete-" + name).equals(actualDeleteOperation)
                            && ("PENDING".equals(actualDeleteState) || "DELETED".equals(actualDeleteState)),
                            "original durable deletion identity/fence not proved");
                    head = new Head(r.getLong(2), false, actualDeleteOperation, true);
                    event("HEAD_RECONSTRUCTED_FROM_DURABLE_CLOSE");
                }
            } finally { gate.unlock(); }
        }
        void show() throws Exception {
            results.add(name + " independent_pg=" + state());
            results.add(name + " events=" + String.join(",", events));
        }
        @Override public void close() throws Exception { Arrays.fill(master, (byte) 0); files.close(); }
    }
    static void beforeMutex(Path root) throws Exception {
        try (Scenario s = new Scenario("before-mutex", root)) {
            CountDownLatch holding = new CountDownLatch(1), release = new CountDownLatch(1);
            FutureTask<Void> holder = task(() -> { s.enterStorage(); try { holding.countDown(); await(release); } finally { s.storage.unlock(); } return null; });
            Thread ht = start("storage-holder", holder); await(holding);
            FutureTask<FileEvidence> worker = task(() -> s.publish(null, null));
            Thread wt = start("queued-old-worker", worker);
            awaitQueue(s.storage, wt); s.event("WORKER_OBSERVED_QUEUED");
            s.disableForDelete();
            require(s.state().disabled(), "disable not independently committed");
            release.countDown(); get(holder); ht.join();
            require(get(worker) == null, "queued stale worker wrote after disable"); wt.join();
            s.receipt(s.deleteFile());
            s.rebuildClosedHead();
            require(s.publish(null, null) == null, "old token re-admitted after reconstruction");
            State state = s.state();
            require(state.stagedCredentials() == 0 && state.deletion().equals("DELETED") && state.retainedOperations() == 1, "wrong queued worker final DB state");
            results.add("PASS before-mutex: actual queued worker rejected after reliable disable; closed original ref retained; no STAGED; safe absent deletion receipt; reconstructed closed head rejects old token");
            s.show();
        }
    }
    static void inFlightIo(Path root) throws Exception {
        try (Scenario s = new Scenario("inflight-io", root)) {
            CountDownLatch admitted = new CountDownLatch(1), continueIo = new CountDownLatch(1);
            FutureTask<FileEvidence> worker = task(() -> s.publish(admitted, continueIo));
            Thread wt = start("inflight-publisher", worker); await(admitted);
            s.disableForDelete();
            require(s.state().disabled(), "disable must finish while I/O holder is blocked");
            FutureTask<DeleteEvidence> deleting = task(s::deleteFile);
            Thread dt = start("draining-deleter", deleting); awaitQueue(s.storage, dt);
            require(!deleting.isDone(), "deletion falsely finished with in-flight publisher");
            require(s.gate.tryLock(), "draining deleter held business gate"); s.gate.unlock();
            s.event("DELETER_OBSERVED_WAITING_WITH_GATE_FREE");
            continueIo.countDown();
            FileEvidence file = get(worker); wt.join();
            require(file != null, "already admitted I/O did not reach its real outcome");
            DeleteEvidence absence = get(deleting); dt.join(); s.receipt(absence);
            require(!s.finish(file, false), "late DB stage resurrected a deleted ref");
            require(s.publish(null, null) == null, "stale worker republished deleted ref");
            State state = s.state();
            require(state.disabled() && state.stagedCredentials() == 0 && state.deletion().equals("DELETED"), "inflight result not safely closed");
            results.add("PASS inflight-io: disable committed while old I/O held storage mutex; old authorized I/O completed; deletion demonstrably waited outside gate, drained it and synchronized absence; late STAGED and republish rejected");
            s.show();
        }
    }
    static void publishedBeforeCommit(Path root) throws Exception {
        try (Scenario s = new Scenario("published-before-commit", root)) {
            FileEvidence evidence = s.publish(null, null);
            s.disableForDelete();
            require(!s.finish(evidence, false), "published file revived disabled ref");
            require(s.state().deletion().equals("PENDING") && s.state().stagedCredentials() == 0, "failed stage replaced durable close");
            s.receipt(s.deleteFile());
            results.add("PASS published-before-commit: authenticated published file alone did not authorize STAGED after durable fence advanced");
            s.show();
        }
    }
    static void deleteRecovery(Path root) throws Exception {
        try (Scenario s = new Scenario("delete-recovery", root)) {
            require(s.finish(s.publish(null, null), false), "positive STAGED path failed");
            s.disableForDelete();
            s.deleteFile(); // file success, then interruption before any receipt transaction
            s.event("INJECTED_STOP_BEFORE_RECEIPT_TRANSACTION");
            State pending = s.state();
            require(pending.disabled() && pending.deletion().equals("PENDING") && pending.stagedCredentials() == 0, "missing receipt must remain pending/disabled");
            s.rebuildClosedHead();
            s.receipt(s.deleteFile()); // same identity, safe missing recheck/fsync; no new ref
            State done = s.state();
            require(done.deletion().equals("DELETED") && done.retainedOperations() == 1, "same deletion failed recovery");
            results.add("PASS delete-recovery: physical deletion before any receipt transaction left DISABLED/PENDING; original-key closed-path recovery re-proved absence and committed one receipt; ordinary injected interruption, NOT COMMIT unknown");
            s.show();
        }
    }
    static void unsafeObject(Path root) throws Exception {
        try (Scenario s = new Scenario("unsafe-object", root)) {
            require(s.finish(s.publish(null, null), false), "positive stage failed");
            s.disableForDelete();
            // Dedicated synthetic object only. No host path or real secret is involved.
            Files.setPosixFilePermissions(s.directory.resolve(s.token.ref() + ".enc"),
                    PosixFilePermissions.fromString("rw-r--r--"));
            boolean rejected = false;
            try { s.deleteFile(); } catch (java.io.IOException expected) { rejected = true; s.event("UNSAFE_OBJECT_DELETE_REJECTED"); }
            require(rejected, "unsafe object accepted as trustworthy deletion target");
            State state = s.state();
            require(state.disabled() && state.deletion().equals("PENDING"), "unproved deletion falsely complete");
            results.add("PASS unsafe-object: actual wrong target mode rejected; durable DISABLED/PENDING retained; no false delete receipt");
            s.show();
        }
    }
    static void unprovedDisable(Path root) throws Exception {
        try (Scenario s = new Scenario("unproved-disable", root)) {
            require(s.finish(s.publish(null, null), false), "positive stage failed");
            s.disableForDelete(true); // real rollback, deliberately NOT a COMMIT-unknown claim
            require(!s.allowed(s.token), "uncertain/failed disable reopened admission");
            boolean refused = false;
            try { s.deleteFile(); }
            catch (AssertionError expected) {
                require(expected.getMessage().equals("delete head not proved"), "unexpected assertion");
                refused = true; s.event("UNPROVED_DURABLE_DISABLE_BLOCKED_UNLINK");
            }
            State prior = s.state();
            require(refused && !prior.disabled() && prior.deletion().equals("NONE")
                    && s.files.read(s.token.ref()).length > 0, "fail-closed head was mistaken for proven disable/deletion authority");
            results.add("PASS unproved-disable: actual rollback after conservative head close retained deny; no reliable disable existed, so deletion was refused and actual original file plus prior DB state remained; ordinary rollback, NOT COMMIT unknown");
            s.show();
        }
    }
    static void mutantMissingFinalFence(Path root) throws Exception {
        try (Scenario s = new Scenario("mutant-no-final-fence", root)) {
            FileEvidence file = s.publish(null, null);
            s.disableForDelete();
            require(s.finish(file, true), "mutant did not execute");
            State forbidden = s.state();
            require(forbidden.disabled() && forbidden.stagedCredentials() == 1, "oracle missed expected resurrection counterexample");
            results.add("COUNTEREXAMPLE mutant-no-final-fence: file success + cached old token, with final durable fence deliberately omitted, committed STAGED while store disabled; independent PG oracle observed forbidden resurrection");
            s.show();
        }
    }
    static void mutantNoDrain(Path root) throws Exception {
        try (Scenario s = new Scenario("mutant-no-drain", root)) {
            CountDownLatch admitted = new CountDownLatch(1), continueIo = new CountDownLatch(1);
            FutureTask<FileEvidence> worker = task(() -> s.publish(admitted, continueIo));
            Thread wt = start("mutant-inflight", worker); await(admitted);
            s.disableForDelete();
            // Deliberate bug: bypass mutex/drain; a safe unlink primitive is insufficient.
            s.files.delete(s.token.ref());
            s.event("MUTANT_ABSENT_WITHOUT_IO_DRAIN");
            s.receipt(new DeleteEvidence(s.token.ref(), s.head.generation(), s.head.deleteOperation()));
            continueIo.countDown();
            FileEvidence file = get(worker); wt.join();
            require(file != null && s.files.read(s.token.ref()).length > 0 && s.state().deletion().equals("DELETED"),
                    "oracle missed post-receipt old publication");
            require(!s.finish(file, false), "durable fence should still block DB resurrection");
            results.add("COUNTEREXAMPLE mutant-no-drain: even after disable and synchronized absent lookup, deletion without actual I/O drain allowed previously admitted worker to publish after DELETED receipt; database final fence alone did not prove physical deletion");
            s.show();
        }
    }
    @FunctionalInterface interface CheckedCall<T> { T call() throws Exception; }
    static <T> FutureTask<T> task(CheckedCall<T> work) { return new FutureTask<>(work::call); }
    static Thread start(String name, FutureTask<?> task) { Thread t = new Thread(task, name); t.start(); return t; }
    static <T> T get(FutureTask<T> future) throws Exception { return future.get(WAIT_SECONDS + 5, TimeUnit.SECONDS); }
    static void await(CountDownLatch latch) throws Exception { require(latch.await(WAIT_SECONDS, TimeUnit.SECONDS), "synchronization point not reached"); }
    static void awaitQueue(ReentrantLock lock, Thread thread) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (!lock.hasQueuedThread(thread) && System.nanoTime() < deadline) Thread.sleep(2);
        require(lock.hasQueuedThread(thread), "actual lock wait not observed");
    }
    static void require(boolean ok, String reason) { if (!ok) throw new AssertionError(reason); }
    static Path privateDirectory(Path path) throws Exception {
        Files.createDirectory(path, PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rwx------")));
        try (FileChannel parent = FileChannel.open(path.getParent(), StandardOpenOption.READ)) { parent.force(true); }
        try (FileChannel directory = FileChannel.open(path, StandardOpenOption.READ)) { directory.force(true); }
        return path;
    }
    static void update(Connection c, String sql, Object... values) throws SQLException {
        try (PreparedStatement p = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) p.setObject(i + 1, values[i]);
            p.executeUpdate();
        }
    }
    public static void main(String[] args) throws Exception {
        require(args.length == 2 || args.length == 3, "usage: FenceProbe private-db.properties new-private-runtime-directory [new-schema]");
        if (args.length == 3) {
            require(args[2].matches("lab10_fence[0-9_]*"), "non-task schema rejected");
            schemaName = args[2];
        }
        db = new Properties();
        try (InputStream input = Files.newInputStream(Path.of(args[0]))) { db.load(input); }
        Path root = privateDirectory(Path.of(args[1]));
        // Fixed, never replaced during the lifetime; all scenarios run under this actual lock.
        try (FileChannel channel = FileChannel.open(root.resolve("real-egress.lock"),
                Set.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS), PosixFilePermissions.asFileAttribute(
                        PosixFilePermissions.fromString("rw-------")));
             FileLock lifetime = channel.tryLock()) {
            require(lifetime != null, "unique lifetime lock unavailable");
            schema();
            beforeMutex(root);
            inFlightIo(root);
            publishedBeforeCommit(root);
            deleteRecovery(root);
            unsafeObject(root);
            unprovedDisable(root);
            mutantMissingFinalFence(root);
            mutantNoDrain(root);
        }
        System.out.println("LAB-10 FenceProbe Java=" + System.getProperty("java.version") + " PostgreSQL=real JDBC; private schema=" + schemaName);
        for (String result : results) System.out.println(result);
        System.out.println("PASS bounded real-thread/PG/file seam assertions; 2 deliberately broken variants produced forbidden outcomes as expected");
        System.out.println("LIMITS: finite schedules; process FileLock contention tested separately; no actual power loss, remote use/revocation, physical erasure, full Account module or disable COMMIT-unknown protocol injection here; reconstruction is in-process, not claimed as JVM restart");
    }
}
