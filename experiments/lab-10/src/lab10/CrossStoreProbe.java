package lab10;

import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import static lab10.Db.*;

/** Synthetic, serial cross-store experiment, not a credential service.
 * Race/lock ordering is exercised separately by FenceProbe. No business/network use exists.
 */
public final class CrossStoreProbe {
    private static final String S="lab10_seam.";
    private static final byte[] KEY="LAB10-SYNTHETIC-KEY".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private static final byte[] SECRET="LAB10-SYNTHETIC-SECRET".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    private final Db db;
    private final Path root;
    private byte[] master;
    private int encryptions;
    private record Token(String operation, String ref, long generation) {}
    private record FileEvidence(Token token, CredentialRecord.Identity identity) {}
    private CrossStoreProbe(Db db, Path root) { this.db=db;this.root=root; }

    static void check(boolean ok,String name) { if(!ok) throw new AssertionError(name); }
    static void pass(String text) { System.out.println("PASS "+text); }
    static void privateDir(Path p) throws IOException {
        Files.createDirectory(p,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        try(var ch=FileChannel.open(p.getParent(),StandardOpenOption.READ)) { ch.force(true); }
    }
    static FileChannel lockChannel(Path root) throws IOException {
        return FileChannel.open(root.resolve("real-egress.lock"),Set.of(StandardOpenOption.CREATE,
            StandardOpenOption.READ,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS),
            PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    }
    private CredentialRecord.Identity identity(Token t) {
        return new CredentialRecord.Identity("store-seam","installation-lab10",t.ref,1,t.operation,"SYNTHETIC","REAL");
    }
    private void schema() throws Exception {
        try(var c=db.open();var s=c.createStatement()) {
            s.execute("create schema lab10_seam");
            s.execute("create table "+S+"account_secret_store(store_id text primary key, key_id bytea, master_outcome text not null, publication_generation bigint not null, closed boolean not null)");
            s.execute("create table "+S+"account_operation(operation_domain text not null, operation_id text not null, kind text not null, store_id text not null references "+S+"account_secret_store, reserved_ref text unique, credential_revision bigint, execution_generation bigint not null, canonical_nonsecret_content text not null, result_knowledge text not null, receipt text, primary key(operation_domain,operation_id))");
            s.execute("create table "+S+"account_credential(credential_ref text primary key, stage_operation_id text unique not null, store_id text not null references "+S+"account_secret_store, credential_revision bigint not null, lifecycle text not null, file_state text not null, use_fence bigint not null)");
            s.execute("insert into "+S+"account_secret_store values('store-seam',null,'EMPTY',1,false)");
            System.out.println("PG version="+value(c,"show server_version")+" fsync="+value(c,"show fsync")+
                " synchronous_commit="+value(c,"show synchronous_commit")+" full_page_writes="+value(c,"show full_page_writes"));
        }
    }
    private void initialize() throws Exception {
        master=new byte[32];new SecureRandom().nextBytes(master);
        // Candidate generated without DB locks; expected keyId is registered before publication.
        try(var c=db.open()) {
            c.setAutoCommit(false);
            exec(c,"update "+S+"account_secret_store set key_id=?,master_outcome='EXPECTED' where store_id='store-seam'",CredentialRecord.keyId(master));
            exec(c,"insert into "+S+"account_operation values('OWNER','init','INIT','store-seam',null,null,1,'new-empty-installation','EXPECTED',null)");
            c.commit();
        }
        try(var files=new SafeFiles(root.resolve("secrets"))) {
            files.publishMaster(master);
            check(MessageDigest.isEqual(master,files.readMaster()),"master exact original readback");
        }
        // Exercise file-complete / DB-incomplete master recovery without generating a new master.
        try(var c=db.open()) { check("EXPECTED".equals(value(c,"select master_outcome from "+S+"account_secret_store")),"init reserved only"); }
        try(var files=new SafeFiles(root.resolve("secrets"))) {
            byte[] original=files.syncAndReadMaster();
            try(var c=db.open()) {
                c.setAutoCommit(false);
                check(Arrays.equals(CredentialRecord.keyId(original),keyIdFromDb(c)),"expected master identity");
                exec(c,"update "+S+"account_secret_store set master_outcome='READY' where store_id='store-seam'");
                exec(c,"update "+S+"account_operation set result_knowledge='APPLIED',receipt='MASTER_READY' where operation_id='init'");
                c.commit();
            } finally { Arrays.fill(original,(byte)0); }
            boolean blocked=false;
            try { files.publishMaster(new byte[32]); } catch(IOException e) { blocked=true; }
            check(blocked && Arrays.equals(master,files.readMaster()),"existing master no overwrite");
        }
        pass("master expected-keyId -> original file -> READY; interrupted receipt recovered; overwrite rejected");
    }
    private byte[] keyIdFromDb(Connection c) throws SQLException {
        try(var q=c.createStatement();var r=q.executeQuery("select key_id from "+S+"account_secret_store where store_id='store-seam'")) {r.next();return r.getBytes(1);}
    }
    private Token reserve(Connection c,String op) throws Exception {
        lockOperation(c,op);
        check(value(c,"select operation_id from "+S+"account_operation where operation_domain='OWNER' and operation_id=? for update",op)==null,"new original key");
        String g=value(c,"select publication_generation from "+S+"account_secret_store where store_id='store-seam' and not closed and master_outcome='READY' for update");
        check(g!=null,"store admission");
        Token t=new Token(op,"ref-"+op,Long.parseLong(g));
        exec(c,"insert into "+S+"account_operation values('OWNER',?,'STAGE','store-seam',?,1,?,'SYNTHETIC/REAL/no-binding-change','RESERVED',null)",op,t.ref,t.generation);
        return t;
    }
    private Token reserve(String op) throws Exception {
        try(var c=db.open()) {c.setAutoCommit(false);Token t=reserve(c,op);c.commit();return t;}
    }
    private FileEvidence publish(Token t) throws Exception {
        byte[] ciphertext=CredentialRecord.encrypt(master,identity(t),KEY,SECRET);encryptions++;
        try(var material=CredentialRecord.decrypt(master,identity(t),ciphertext)) {
            check(material.equivalent(KEY,SECRET),"prepublication complete authentication");
        }
        try(var f=new SafeFiles(root.resolve("secrets/items"))) {f.publish(t.ref,ciphertext);}
        return authenticate(t);
    }
    private FileEvidence authenticate(Token t) throws Exception {
        try(var f=new SafeFiles(root.resolve("secrets/items"));
            var material=CredentialRecord.decrypt(master,identity(t),f.syncAndRead(t.ref))) {
            check(material.equivalent(KEY,SECRET),"original exact synthetic content");
            return new FileEvidence(t,identity(t));
        }
    }
    private void finalizeStage(Connection c, FileEvidence e) throws Exception {
        Token t=e.token;
        lockOperation(c,t.operation);
        String knowledge=value(c,"select result_knowledge from "+S+"account_operation where operation_domain='OWNER' and operation_id=? and kind='STAGE' and reserved_ref=? and execution_generation=? and canonical_nonsecret_content='SYNTHETIC/REAL/no-binding-change' for update",t.operation,t.ref,t.generation);
        check(knowledge!=null,"original operation/ref/generation");
        String generation=value(c,"select publication_generation from "+S+"account_secret_store where store_id='store-seam' and not closed and master_outcome='READY' for update");
        check(Long.toString(t.generation).equals(generation),"durable publication fence");
        check(identity(t).equals(e.identity),"private evidence identity");
        if("APPLIED".equals(knowledge)) return;
        check("RESERVED".equals(knowledge),"original operation still open");
        exec(c,"insert into "+S+"account_credential values(?,?,'store-seam',1,'STAGED','PRESENT_PROVEN',?)",t.ref,t.operation,t.generation);
        exec(c,"update "+S+"account_operation set result_knowledge='APPLIED',receipt='STAGED' where operation_domain='OWNER' and operation_id=?",t.operation);
    }
    private void finalizeStage(FileEvidence e) throws Exception {
        try(var c=db.open()) { c.setAutoCommit(false);finalizeStage(c,e);c.commit(); }
    }
    private String result(Token t) throws Exception {
        try(var c=db.open()) { return value(c,"select result_knowledge from "+S+"account_operation where operation_id=?",t.operation); }
    }
    private void preserveOld() throws Exception {
        try(var c=db.open()) {
            check("CURRENT/PRESENT_PROVEN".equals(value(c,"select lifecycle||'/'||file_state from "+S+"account_credential where credential_ref='ref-old'")),"K1 preserved");
            check("1".equals(value(c,"select count(*) from "+S+"account_credential where lifecycle='CURRENT'")),"no silent replacement");
        }
    }
    private void unknownFinalization() throws Exception {
        for(var mode:PgCommitProxy.Mode.values()) {
            Token t=reserve(mode==PgCommitProxy.Mode.DROP_BEFORE_FORWARD?"before":"after");
            FileEvidence e=publish(t);int count=encryptions;
            byte[] original;
            try(var f=new SafeFiles(root.resolve("secrets/items"))) {original=f.read(t.ref);}
            int pid;
            try(var proxy=new PgCommitProxy(db.port(),mode)) {
                try(var c=db.through(proxy.localPort())) {
                    pid=Integer.parseInt(value(c,"select pg_backend_pid()"));
                    c.setAutoCommit(false);finalizeStage(c,e);
                    boolean unknown=false;
                    try {c.commit();} catch(SQLException ex) {check("08006".equals(ex.getSQLState()),"caller SQLSTATE");unknown=true;}
                    check(unknown,"caller did not receive COMMIT success");
                }
                check(proxy.awaitHit(Duration.ofSeconds(5)),"actual protocol hit");
                check(proxy.evidence().failure()==null,"proxy failure absent");
                System.out.println("PROTOCOL stage="+t.operation+" caller=08006 "+proxy.evidence());
            }
            backendEnded(pid);
            // Independent connection + original row exclusion, then a fresh RC statement.
            try(var c=db.open()) {
                c.setAutoCommit(false);
                value(c,"select operation_id from "+S+"account_operation where operation_id=? for update",t.operation);
                String got=value(c,"select result_knowledge from "+S+"account_operation where operation_id=?",t.operation);
                String want=mode==PgCommitProxy.Mode.DROP_BEFORE_FORWARD?"RESERVED":"APPLIED";
                check(want.equals(got),"independent committed result");
                System.out.println("READBACK stage="+t.operation+" expected="+want+" actual="+got+" oldBackendEnded=true");c.commit();
            }
            finalizeStage(authenticate(t)); // only register the original immutable file
            check("APPLIED".equals(result(t)),"recovered stage");
            try(var f=new SafeFiles(root.resolve("secrets/items"))) {check(Arrays.equals(original,f.read(t.ref)),"file unchanged");}
            check(count==encryptions,"no recovery encryption");preserveOld();
            pass("stage "+t.operation+" recovery same-ref/same-file/no-reencrypt K1=CURRENT");
        }
    }
    private void backendEnded(int pid) throws Exception {
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(System.nanoTime()<end) {
            try(var c=db.open()) {if("0".equals(value(c,"select count(*) from pg_stat_activity where pid=?",pid))) return;}
            Thread.sleep(10);
        }
        throw new AssertionError("old backend still present");
    }
    private static void lockOperation(Connection c,String op) throws SQLException {
        // Original-key exclusion also covers an absent operation row. A hash collision
        // only adds serialization; it cannot create a new logical key or bypass checks.
        value(c,"select pg_advisory_xact_lock(1010,hashtext(?))",op);
    }
    private void reserveUnknown() throws Exception {
        int pid;
        try(var proxy=new PgCommitProxy(db.port(),PgCommitProxy.Mode.DROP_AFTER_COMMIT_RESPONSE)) {
            try(var c=db.through(proxy.localPort())) {
                pid=Integer.parseInt(value(c,"select pg_backend_pid()"));c.setAutoCommit(false);reserve(c,"reserve-unknown");
                try {c.commit();throw new AssertionError("COMMIT should be unknown");} catch(SQLException e) {check("08006".equals(e.getSQLState()),"reserve unknown");}
            }
            check(proxy.awaitHit(Duration.ofSeconds(5)),"reserve hit");System.out.println("PROTOCOL reserve caller=08006 "+proxy.evidence());
        }
        backendEnded(pid);
        try(var f=new SafeFiles(root.resolve("secrets/items"))) {
            f.proveAbsent("ref-reserve-unknown");
        }
        try(var c=db.open()) {
            check("RESERVED".equals(value(c,"select result_knowledge from "+S+"account_operation where operation_id='reserve-unknown'")),"original reservation recovered");
            check("0".equals(value(c,"select count(*) from "+S+"account_credential where stage_operation_id='reserve-unknown'")),"reservation not STAGED");
            exec(c,"update "+S+"account_operation set result_knowledge='CLOSED_NO_INPUT',execution_generation=execution_generation+1 where operation_id='reserve-unknown'");
        }
        pass("reservation COMMIT response lost; independent original row found; no file/no STAGED; missing original input cannot resume");
    }
    private void retryAndOrphan() throws Exception {
        Token t=new Token("after","ref-after",1);int n=encryptions;
        try(var f=new SafeFiles(root.resolve("secrets/items"));var m=CredentialRecord.decrypt(master,identity(t),f.read(t.ref))) {
            check(m.equivalent(KEY,SECRET),"same input equivalence");
            check(!m.equivalent(KEY,"DIFFERENT-SYNTHETIC".getBytes(java.nio.charset.StandardCharsets.UTF_8)),"different input rejected");
        }
        finalizeStage(authenticate(t));check(encryptions==n,"idempotent no encrypt");
        Token foreign=new Token("unregistered-orphan","ref-orphan",1);publish(foreign);
        boolean refused=false;
        try {finalizeStage(authenticate(foreign));} catch(AssertionError ex) {refused=true;}
        check(refused,"orphan not adopted");
        Token wrong=new Token("wrong-operation",t.ref,1);
        try {authenticate(wrong);throw new AssertionError("wrong operation accepted");} catch(GeneralSecurityException expected) {}
        try(var f=new SafeFiles(root.resolve("secrets/items"))) {
            byte[] before=f.read(t.ref);boolean blocked=false;
            try {f.publish(t.ref,new byte[]{1,2,3});} catch(IOException expected) {blocked=true;}
            check(blocked && Arrays.equals(before,f.read(t.ref)),"existing target unchanged");
            check(f.read(foreign.ref).length>0,"orphan retained");
        }
        try(var c=db.open()) {check("0".equals(value(c,"select count(*) from "+S+"account_credential where credential_ref='ref-orphan'")),"no orphan credential");}
        preserveOld();pass("same-key same-content returns original; different-content/identity rejected; existing target untouched; orphan retained unregistered");
    }
    private void deleteUnknown() throws Exception {
        Token t=new Token("before","ref-before",1);
        try(var c=db.open()) {
            c.setAutoCommit(false);
            exec(c,"update "+S+"account_credential set lifecycle='DISABLED',file_state='DELETE_PENDING',use_fence=2 where credential_ref=?",t.ref);
            exec(c,"update "+S+"account_operation set execution_generation=2 where operation_id=?",t.operation);
            exec(c,"insert into "+S+"account_operation values('OWNER','delete-before','DELETE','store-seam',null,null,2,'ref-before','PENDING',null)");c.commit();
        }
        // Serial probe: all previous calls returned, proxy backend ended, sole process lock held.
        // Threaded drain and stale-token rejection are measured in FenceProbe.
        try(var f=new SafeFiles(root.resolve("secrets/items"))) {f.delete(t.ref);}
        int pid;
        try(var proxy=new PgCommitProxy(db.port(),PgCommitProxy.Mode.DROP_AFTER_COMMIT_RESPONSE)) {
            try(var c=db.through(proxy.localPort())) {
                pid=Integer.parseInt(value(c,"select pg_backend_pid()"));c.setAutoCommit(false);
                exec(c,"update "+S+"account_credential set file_state='DELETED_PROVEN' where credential_ref=? and lifecycle='DISABLED' and use_fence=2",t.ref);
                exec(c,"update "+S+"account_operation set result_knowledge='APPLIED',receipt='DELETED_PROVEN' where operation_id='delete-before'");
                try {c.commit();throw new AssertionError("delete COMMIT not lost");} catch(SQLException e) {check("08006".equals(e.getSQLState()),"delete caller unknown");}
            }
            check(proxy.awaitHit(Duration.ofSeconds(5)),"delete commit hit");System.out.println("PROTOCOL delete caller=08006 "+proxy.evidence());
        }
        backendEnded(pid);
        try(var c=db.open()) {
            check("DISABLED/DELETED_PROVEN".equals(value(c,"select lifecycle||'/'||file_state from "+S+"account_credential where credential_ref=?",t.ref)),"deletion independent readback");
            check("APPLIED".equals(value(c,"select result_knowledge from "+S+"account_operation where operation_id='delete-before'")),"original delete receipt");
            check("APPLIED".equals(value(c,"select result_knowledge from "+S+"account_operation where operation_id=?",t.operation)),"historical stage receipt retained");
        }
        boolean notProven=false;
        try {authenticate(t);} catch(IOException e) {notProven=true;}
        check(notProven,"deleted same-input not falsely proved");preserveOld();
        pass("actual unlink+directory sync; delete COMMIT response lost; independent original receipt recovered; old stage history retained; retry content NOT_PROVEN");
    }
    private byte[] loadRequiredMaster(Path directory,String store) throws Exception {
        byte[] expected;
        try(var c=db.open();var q=c.prepareStatement("select key_id,master_outcome from "+S+"account_secret_store where store_id=?")) {
            q.setString(1,store);
            try(var r=q.executeQuery()) {
                if(!r.next() || (expected=r.getBytes(1))==null || !Set.of("READY","EXPECTED").contains(r.getString(2)))
                    throw new GeneralSecurityException("master identity unavailable");
            }
        }
        // Required old identity never falls back to initialization; EXPECTED may only
        // recover that exact original file. Missing input is not a fresh master request.
        byte[] candidate;
        try(var f=new SafeFiles(directory)) {candidate=f.syncAndReadMaster();}
        if(candidate.length!=32 || !MessageDigest.isEqual(CredentialRecord.keyId(candidate),expected)) {
            Arrays.fill(candidate,(byte)0);throw new GeneralSecurityException("master identity unavailable");
        }
        return candidate;
    }
    private void requireLoadRejected(Path directory,String store) throws Exception {
        boolean rejected=false;
        try {byte[] loaded=loadRequiredMaster(directory,store);Arrays.fill(loaded,(byte)0);}
        catch(IOException|GeneralSecurityException expected) {rejected=true;}
        check(rejected,"startup master guard rejects without initializing");
    }
    private void masterFailures() throws Exception {
        Path absent=root.resolve("absent-master");privateDir(absent);
        // Real old DB reference is present, so absence cannot be interpreted as an empty store.
        try(var c=db.open()) {check(Integer.parseInt(value(c,"select count(*) from "+S+"account_credential"))>0,"old references exist");}
        try(var f=new SafeFiles(absent)) {
            boolean missing=false;try {f.readMaster();} catch(IOException e) {missing=true;}
            check(missing,"missing master unavailable");
        }
        requireLoadRejected(absent,"store-seam");
        Path lost=root.resolve("lost-init");privateDir(lost);
        try(var c=db.open()) {exec(c,"insert into "+S+"account_secret_store values('lost-init',?,'EXPECTED',1,false)",CredentialRecord.keyId(master));}
        try(var f=new SafeFiles(lost)) {
            boolean missing=false;try{f.readMaster();}catch(IOException e){missing=true;}
            check(missing,"lost expected candidate not replaced");
        }
        requireLoadRejected(lost,"lost-init");
        Path wrong=root.resolve("wrong-master");privateDir(wrong);
        byte[] other=new byte[32];new SecureRandom().nextBytes(other);
        try(var f=new SafeFiles(wrong)) {
            f.publishMaster(other);
            requireLoadRejected(wrong,"store-seam");
            check(Arrays.equals(other,f.readMaster()),"wrong master preserved not overwritten");
        }finally{Arrays.fill(other,(byte)0);}
        Path shortMaster=root.resolve("short-master");privateDir(shortMaster);
        Files.createFile(shortMaster.resolve("master.key"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.write(shortMaster.resolve("master.key"),new byte[31]);
        requireLoadRejected(shortMaster,"store-seam");
        try(var c=db.open()) {check("EXPECTED".equals(value(c,"select master_outcome from "+S+"account_secret_store where store_id='lost-init'")),"lost init remains unresolved");}
        pass("actual startup guard: old references+missing master, lost EXPECTED candidate, wrong keyId, 31-byte master all rejected; no file/DB replacement");
    }
    private void phases() throws Exception {
        for(int point=1;point<=4;point++) {
            String op="crash"+point;Token t;
            // Controller serially transfers ownership between probe processes. This is
            // fault orchestration, not a product JVM lifetime-lock implementation.
            try(var channel=lockChannel(root);var lock=channel.tryLock()) {check(lock!=null,"controller reservation ownership");t=reserve(op);}
            var command=new ArrayList<String>();command.add(Path.of(System.getProperty("java.home"),"bin/java").toString());
            command.add("--enable-native-access=ALL-UNNAMED");command.add("-Djava.library.path="+System.getProperty("java.library.path"));
            command.add("-cp");command.add(System.getProperty("java.class.path"));command.add(CrossStoreProbe.class.getName());
            command.add("child");command.add(root.toString());command.add(op);command.add(Integer.toString(point));
            Process p=new ProcessBuilder(command).redirectErrorStream(true).start();
            check(p.waitFor(15,TimeUnit.SECONDS),"child bounded exit");String output=new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            check(p.exitValue()==80+point && output.contains("FILE_PHASE_HIT phase="+point),"actual phase hit child halted");
            try(var channel=lockChannel(root);var lock=channel.tryLock()) {
                check(lock!=null,"controller ownership after actual worker JVM exit");
                boolean published=point>=3;
                if(published) {finalizeStage(authenticate(t));check("APPLIED".equals(result(t)),"original file recovered");}
                else {
                    try(var f=new SafeFiles(root.resolve("secrets/items"))) {f.proveAbsent(t.ref);}
                    Path temp=root.resolve("secrets/items/.pending-"+t.ref+".enc-"+p.pid()+"-1");
                    var a=Files.readAttributes(temp,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                    check(a.isRegularFile() && a.size()>0,"actual original pre-rename temp retained");
                    // Old JVM exited. Original sensitive invocation no longer survives. Do not use arbitrary reinput.
                    try(var c=db.open()) {exec(c,"update "+S+"account_operation set result_knowledge='CLOSED_NO_INPUT',execution_generation=2 where operation_id=?",op);}
                }
                preserveOld();
                System.out.println("PASS process_halt phase="+point+" hit=true exit="+(80+point)+" lockReacquired=true finalFile="+published+" result="+result(t)+" parentReencrypt=0 preRenameTempRetained="+!published);
            }
        }
    }
    private static void child(Path root,String op,int point) throws Exception {
        try(var ch=lockChannel(root);var lock=ch.tryLock()) {
            check(lock!=null,"child unique process lock");byte[] master;
            try(var f=new SafeFiles(root.resolve("secrets"))) {master=f.readMaster();}
            var id=new CredentialRecord.Identity("store-seam","installation-lab10","ref-"+op,1,op,"SYNTHETIC","REAL");
            byte[] bytes=CredentialRecord.encrypt(master,id,KEY,SECRET);
            try(var material=CredentialRecord.decrypt(master,id,bytes)) {check(material.equivalent(KEY,SECRET),"child prepublication authentication");}
            try(var f=new SafeFiles(root.resolve("secrets/items"))) {
                f.publish("ref-"+op,bytes,point);
            }finally{Arrays.fill(master,(byte)0);}
            throw new AssertionError("failpoint did not fire");
        }
    }
    public static void main(String[] args) throws Exception {
        if(args[0].equals("child")) {child(Path.of(args[1]),args[2],Integer.parseInt(args[3]));return;}
        Path root=Path.of(args[1]);privateDir(root);privateDir(root.resolve("secrets"));privateDir(root.resolve("secrets/items"));
        var probe=new CrossStoreProbe(new Db(Path.of(args[0])),root);
        try {
            try(var ch=lockChannel(root);var lock=ch.tryLock()) {
                check(lock!=null,"sole process");probe.schema();probe.initialize();
                var old=probe.reserve("old");probe.finalizeStage(probe.publish(old));
                try(var c=probe.db.open()){exec(c,"update "+S+"account_credential set lifecycle='CURRENT' where credential_ref='ref-old'");}
                probe.reserveUnknown();probe.unknownFinalization();probe.retryAndOrphan();probe.deleteUnknown();probe.masterFailures();
            }
            probe.phases();
            try(var c=probe.db.open();var q=c.createStatement();var r=q.executeQuery("select operation_id,result_knowledge,coalesce(receipt,'NONE') from "+S+"account_operation order by operation_id")) {
                while(r.next())System.out.println("FINAL operation="+r.getString(1)+" knowledge="+r.getString(2)+" receipt="+r.getString(3));
            }
            pass("cross-store seam complete; no power-loss/device claim; credential bytes absent from DB schema");
        }finally {if(probe.master!=null)Arrays.fill(probe.master,(byte)0);}
    }
}
