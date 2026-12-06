import java.io.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Bounded real-PG experiment; inputs are synthetic, independent expectations are TSV. */
public final class Lab07 {
    static EconStore store;
    static String user, password, directUrl;
    static int checks;
    static BigDecimal n(String x) { return new BigDecimal(x); }
    static void require(boolean ok, String why) { checks++; if (!ok) throw new AssertionError(why); }
    static void log(String kind, Object... fields) {
        System.out.print(kind);
        for (Object x : fields) System.out.print("\t" + String.valueOf(x).replace('\n',' ').replace('\t',' '));
        System.out.println(); System.out.flush();
    }
    static void configure() throws Exception {
        user=System.getenv("PGUSER");
        String[] pass=Files.readString(Path.of(System.getenv("PGPASSFILE"))).strip().split(":",5);
        password=pass[4];
        directUrl=url(Integer.parseInt(System.getenv("PGPORT")));
        store=new EconStore(directUrl,user,password);
    }
    static String url(int port) {
        return "jdbc:postgresql://127.0.0.1:"+port+"/"+System.getenv("PGDATABASE")
            +"?sslmode=disable&gssEncMode=disable&preferQueryMode=simple&connectTimeout=3&socketTimeout=12";
    }
    static String one(Connection c,String sql,Object... args) throws SQLException {
        try (PreparedStatement p=c.prepareStatement(sql)) {
            for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]);
            try(ResultSet r=p.executeQuery()){ return r.next()?r.getString(1):null; }
        }
    }
    static void execute(Connection c,String sql,Object...args) throws SQLException {
        try(PreparedStatement p=c.prepareStatement(sql)){
            for(int i=0;i<args.length;i++)p.setObject(i+1,args[i]);p.execute();
        }
    }
    static String read(String sql,Object... args) throws SQLException {
        try(Connection c=store.connect("independent-read")){return one(c,sql,args);}
    }
    static String state(String root) throws SQLException {
        return read("select row_to_json(a)::text from lab07.audit_state a where root=?",root);
    }
    static String atomicSnapshot(String root) throws SQLException {
        StringBuilder all=new StringBuilder();
        try(Connection c=store.connect("independent-atomic-readback")) {
            // No concurrent writer in these fault cases; read every member of the actual small atomic set.
            for(String table:List.of("application","projection","component_target","applied_component","economic_receipt","consumed","pending_impact","economic_delivery","trusted_fact"))
                all.append(table).append(':').append(one(c,"select coalesce(jsonb_agg(j order by j::text),'[]'::jsonb)::text from (select to_jsonb(t) j from "+table+" t where root=?) s",root)).append('\n');
        }
        return all.toString();
    }
    static BigDecimal balance(String root) throws SQLException {
        return n(read("select balance::text from lab07.audit_state where root=?",root));
    }
    static void fact(String root,String rev,String parent,String fee) throws Exception {
        try(Connection c=store.connect("synthetic-source-merge")) {
            store.publishFact(c,new EconStore.Fact(root,rev,parent,"source/"+root,rev,n("1100"),
                fee==null?null:n(fee),n("1000"),parent==null?"FIRST":"proof/"+parent+"/"+rev)); c.commit();
        }
    }
    static long register(String op,String root,String rev) throws Exception {
        return store.register(new EconStore.Command(op,root,rev,"source/"+root,rev));
    }
    static EconStore.Receipt apply(String op,long epoch) throws Exception {
        try(Connection c=store.connect("apply-"+op)) {
            EconStore.Receipt r=store.apply(c,op,epoch,"");c.commit();return r;
        }
    }
    static EconStore.Recovery recover(String op) throws Exception {
        try(Connection c=store.connect("recover-"+op)) {
            EconStore.Recovery r=store.recover(c,op);c.commit();return r;
        }
    }
    static void oracle(Path fixture) throws Exception {
        Map<String,String> prior=new HashMap<>();
        for(String line:Files.readAllLines(fixture)) {
            if(line.isBlank()||line.startsWith("#"))continue;
            String[] v=line.split("\t",-1);String root="oracle_"+v[0],rev=v[2],op=root+"/"+rev;
            if(v[3].equals("FIRST")||v[3].contains("SUCCESSOR")) {
                fact(root,rev,prior.get(root),v[5].equals("UNKNOWN")?null:v[5]); prior.put(root,rev);
            }
            BigDecimal before=balance(root);long epoch=register(op,root,rev);
            var receipt=apply(op,epoch);BigDecimal delta=balance(root).subtract(before);
            require(delta.compareTo(n(v[6]))==0,"oracle delta "+v[0]+"/"+v[1]);
            String[] columns={"balance","applied_gross","applied_fee","applied_pending","applied_principal",
                "applied_profit","current_pending","current_principal","current_profit","fee_unresolved","classification_trusted"};
            try(Connection c=store.connect("oracle-independent");PreparedStatement p=c.prepareStatement(
                    "select "+String.join(",",columns)+" from lab07.audit_state where root=?")) {
                p.setString(1,root);
                try(ResultSet r=p.executeQuery()) {
                    require(r.next(),"oracle root exists");
                    for(int k=0;k<columns.length;k++) {
                        String actual=r.getString(k+1),expected=v[k+7];
                        if(expected.equals("NONE")||expected.equals("UNKNOWN"))require(actual==null,columns[k]+" must null: "+actual);
                        else if(k>=9)require(r.getBoolean(k+1)==expected.equals("1"),columns[k]);
                        else require(actual!=null&&n(actual).compareTo(n(expected))==0,columns[k]+" expected="+expected+" actual="+actual);
                    }
                }
            }
            log("ORACLE",v[0],v[1],rev,delta.toPlainString(),state(root),receipt);
        }
    }
    static void atomicity() throws Exception {
        for(String stage:List.of("AFTER_TARGETS","AFTER_APPLIED","AFTER_PROJECTION","AFTER_RECEIPT")) {
            String root="atomic_"+stage,op=root+"/r2";
            fact(root,"r1",null,null);apply(root+"/r1",register(root+"/r1",root,"r1"));
            fact(root,"r2","r1","10");long token=register(op,root,"r2");String before=atomicSnapshot(root);
            boolean failed=false;
            try(Connection c=store.connect(stage)) {
                try{store.apply(c,op,token,stage);c.commit();}catch(SQLException e){failed="P0002".equals(e.getSQLState())&&("INJECTED:"+stage).equals(e.getMessage());c.rollback();log("INJECTED_ROLLBACK",stage,e.getSQLState(),e.getMessage());if(!failed)throw e;}
            }
            require(failed,"fault hit "+stage);require(before.equals(atomicSnapshot(root)),"atomic state changed "+stage);
            var r=recover(op);require(r.status().equals("ABSENT_FENCED"),"rollback recovery "+r);
            require(balance(root).compareTo(n("1100"))==0,"rollback retains gross");
            apply(op,r.epoch());require(balance(root).compareTo(n("1090"))==0,"same op resumed");
            log("ATOMIC",stage,"rollback-all; source fact retained; original op resumed",state(root));
        }
    }
    static void commitFault(CommitProxy.Mode mode) throws Exception {
        String root="fault_"+mode,op=root+"/r1";fact(root,"r1",null,null);long token=register(op,root,"r1");
        try(CommitProxy proxy=new CommitProxy(Integer.parseInt(System.getenv("PGPORT")),mode)) {
            EconStore proxied=new EconStore(url(proxy.port()),user,password);boolean unknown=false;
            try(Connection c=proxied.connect("commit-fault")) {
                store.apply(c,op,token,"");
                try{c.commit();}catch(SQLException e){unknown=true;log("CALLER_RESULT_UNKNOWN",mode,e.getSQLState(),e.getClass().getSimpleName());}
            }
            require(unknown,"commit must fail at caller");require(proxy.awaitHit(),"proxy fault not hit");
            var wire=proxy.evidence();
            require(wire.failure().isEmpty()&&wire.frontendCommitFrames()==1&&wire.commitResponseBytesForwarded()==0,"exact COMMIT wire evidence");
            require(mode==CommitProxy.Mode.DROP_AFTER_COMMIT?wire.backendCommitFrames()==1&&wire.commitBytesForwarded()>0:
                wire.backendCommitFrames()==0&&wire.commitBytesForwarded()==0,"distinct before/after fault boundary");
            waitBackendGone(wire.backendPid());
            for(String e:proxy.events)log("WIRE_FAULT",mode,e);
            log("WIRE_COUNTERS",mode,proxy.evidence());
            if(mode==CommitProxy.Mode.DROP_AFTER_COMMIT) {
                require(balance(root).compareTo(n("1100"))==0,"commit survived");
                require(recover(op).status().equals("FOUND"),"recover committed");
                apply(op,token);require(balance(root).compareTo(n("1100"))==0,"no duplicate after unknown");
            } else {
                var recovered=recover(op);require(recovered.status().equals("ABSENT_FENCED"),"precommit not committed");
                require(balance(root).signum()==0,"precommit no asset");
                apply(op,recovered.epoch());require(balance(root).compareTo(n("1100"))==0,"precommit same op continuation");
            }
            log("FAULT_RECOVERED",mode,state(root));
        }
    }
    static final class Child implements AutoCloseable {
        final Process process;final BlockingQueue<String> lines=new LinkedBlockingQueue<>();final int pid;
        Child(String mode,String op,long token) throws Exception {
            process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin/java").toString(),"-Xms16m","-Xmx96m","-cp",
                System.getProperty("java.class.path"),"Lab07","worker",mode,op,Long.toString(token)).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            Thread.ofVirtual().start(()->{try(var r=process.inputReader()){String s;while((s=r.readLine())!=null){lines.add(s);log("CHILD",process.pid(),s);}}catch(IOException e){lines.add("READ_FAILED");}});
            String ready=next();require(ready.startsWith("PID\t"),"worker ready: "+ready);pid=Integer.parseInt(ready.split("\t")[1]);
        }
        String next() throws Exception {String s=lines.poll(15,TimeUnit.SECONDS);if(s==null)throw new AssertionError("worker deadline "+process.pid());return s;}
        void release(String command) throws Exception {process.outputWriter().write(command+"\n");process.outputWriter().flush();}
        void done() throws Exception {require(process.waitFor(15,TimeUnit.SECONDS),"worker exit timeout");require(process.exitValue()==0,"worker failure");}
        public void close(){if(process.isAlive())process.destroyForcibly();}
    }
    static void waitLock(int waiter,int blocker) throws Exception {
        long deadline=System.nanoTime()+Duration.ofSeconds(8).toNanos();
        try(Connection c=store.connect("independent-lock-observer")) {
            c.setAutoCommit(true); // refresh statistics snapshots as well as ordinary RC row snapshots
            while(System.nanoTime()<deadline) {
                String found=one(c,"select wait_event_type||':'||wait_event||':'||pg_blocking_pids(pid)::text from pg_stat_activity where pid=? and ?=any(pg_blocking_pids(pid))",waiter,blocker);
                if(found!=null){require(found.startsWith("Lock:"),"actual lock wait");log("PG_WAIT",waiter,blocker,found);return;}
                Thread.sleep(10); // polling only; correctness requires the actual server wait relation above
            }
        }
        throw new AssertionError("no actual lock wait "+waiter+" -> "+blocker);
    }
    static void waitBackendGone(long pid) throws Exception {
        long deadline=System.nanoTime()+Duration.ofSeconds(5).toNanos();
        while(System.nanoTime()<deadline) {
            if(read("select count(*) from pg_stat_activity where pid=?",pid).equals("0")){log("BACKEND_GONE",pid);return;}
            Thread.sleep(10);
        }
        throw new AssertionError("owned fault backend still alive "+pid);
    }
    static void waitingRecovery(boolean commit) throws Exception {
        String root="waiting_"+commit,op=root+"/r1";fact(root,"r1",null,null);long token=register(op,root,"r1");
        try(Child old=new Child("hold",op,token)) {
            require(old.next().startsWith("APPLIED_UNCOMMITTED"),"old transaction holds changes");
            require(balance(root).signum()==0,"ordinary read sees no economic effect");
            log("ORDINARY_SELECT",op,"empty/unapplied while actual old transaction alive; remains UNKNOWN");
            try(Connection c=store.connect("recovery-lock-timeout")) {
                execute(c,"set local lock_timeout='150ms'");boolean timeout=false;
                try{store.recover(c,op);}catch(SQLException e){timeout="55P03".equals(e.getSQLState());log("RECOVERY_STILL_UNKNOWN",e.getSQLState());c.rollback();}
                require(timeout,"lock unavailable must not decide absent");
            }
            try(Child recovery=new Child("recover",op,token)) {
                waitLock(recovery.pid,old.pid);old.release(commit?"commit":"rollback");old.done();
                String result=recovery.next();require(result.contains(commit?"FOUND":"ABSENT_FENCED"),"wait recovery result "+result);recovery.done();
            }
        }
        require(balance(root).compareTo(n(commit?"1100":"0"))==0,"wait result amount");
        if(!commit){var r=recover(op);apply(op,r.epoch());}
        log("WAIT_RECOVERY",commit,state(root));
    }
    static void lateWorker() throws Exception {
        String root="late",op="late/r1";fact(root,"r1",null,null);long token=register(op,root,"r1");
        try(Child old=new Child("late",op,token)) {
            require(old.next().equals("PARKED_BEFORE_TRANSACTION"),"late gate");
            var r=recover(op);require(r.status().equals("ABSENT_FENCED")&&r.epoch()>token,"durable late fence");
            old.release("go");require(old.next().startsWith("FENCED"),"late stale worker rejected");old.done();
            require(balance(root).signum()==0,"stale worker no writes");apply(op,r.epoch());
            require(balance(root).compareTo(n("1100"))==0,"same original op after fence");
            log("LATE_FENCE",op,token,r.epoch(),state(root));
        }
    }
    static void absentWithoutFenceCounterexample() throws Exception {
        String root="naive_absence",op=root+"/r1";fact(root,"r1",null,null);long token=register(op,root,"r1");
        try(Child old=new Child("late",op,token)) {
            require(old.next().equals("PARKED_BEFORE_TRANSACTION"),"naive late gate");
            try(Connection c=store.connect("intentionally-wrong-recovery")) {
                one(c,"select op_id from economic_operation where op_id=? for update",op);
                for(String kind:List.of("SCOPE","A","T","P_CAPITAL","ROOT"))
                    one(c,"select identity from owner_lock where kind=? and identity=? for update",kind,kind.equals("A")?"synthetic-account":root);
                require(store.readReceipt(c,op)==null,"naive lookup really empty");c.commit();
            }
            log("COUNTEREXAMPLE",op,"all required row locks obtained; receipt absent; omitted durable epoch closure");
            old.release("go");require(old.next().startsWith("COMMITTED"),"old worker actually commits after absence");old.done();
            require(balance(root).compareTo(n("1100"))==0,"actual late effect after unsafe no-effect claim");
            log("UNSAFE_ABSENCE_REFUTED",state(root));
        }
    }
    static void resourceProtection() throws Exception {
        String root="resource_wait",op=root+"/r1";fact(root,"r1",null,null);register(op,root,"r1");
        try(Connection capital=store.connect("owned-capital-blocker")) {
            int pid=Integer.parseInt(one(capital,"select pg_backend_pid()"));
            one(capital,"select identity from owner_lock where kind='P_CAPITAL' and identity=? for update",root);
            try(Connection recovery=store.connect("resource-timeout")) {
                execute(recovery,"set local lock_timeout='150ms'");boolean unavailable=false;
                try{store.recover(recovery,op);}catch(SQLException e){unavailable="55P03".equals(e.getSQLState());recovery.rollback();}
                require(unavailable,"resource unavailable remains UNKNOWN");
                require(read("select epoch from economic_operation where op_id=?",op).equals("1"),"no fence without required resource protection");
            }
            try(Child recovery=new Child("recover",op,1)) {
                waitLock(recovery.pid,pid);capital.commit();
                require(recovery.next().contains("ABSENT_FENCED"),"resource exclusion completed");recovery.done();
            }
        }
        require(balance(root).signum()==0,"fence alone does not apply economy");
        log("RESOURCE_EXCLUSION",op,"lock unavailable => UNKNOWN; after actual wait => ABSENT_FENCED; original pending retained");
    }
    static void ackRecovery() throws Exception {
        String root="ack",op=root+"/r1";fact(root,"r1",null,null);
        var receipt=apply(op,register(op,root,"r1"));
        require(receipt.status().equals("PENDING_EVIDENCE"),"partial economy complete receipt");
        fact(root,"r2","r1","10");fact("other_ack_root","r1",null,null);
        String before=state(root);
        try(CommitProxy proxy=new CommitProxy(Integer.parseInt(System.getenv("PGPORT")),CommitProxy.Mode.DROP_AFTER_COMMIT)) {
            EconStore proxied=new EconStore(url(proxy.port()),user,password);boolean unknown=false;
            try(Connection c=proxied.connect("ack-commit-fault")) {
                store.ack(c,root,"r1",receipt.id());
                try{c.commit();}catch(SQLException e){unknown=true;log("ACK_RESULT_UNKNOWN",e.getSQLState());}
            }
            require(unknown&&proxy.awaitHit(),"ACK real commit fault");
            require(proxy.evidence().backendCommitFrames()==1&&proxy.evidence().commitResponseBytesForwarded()==0&&proxy.evidence().failure().isEmpty(),"ACK fault hit exact boundary");
            for(String e:proxy.events)log("ACK_WIRE_FAULT",e);
            log("ACK_WIRE_COUNTERS",proxy.evidence());
            // Fresh RC under exact original delivery exclusion: committed exact reference is the recovery result.
            try(Connection c=store.connect("ack-original-key-recovery")) {
                String found=one(c,"select ack_receipt from economic_delivery where root=? and revision='r1' for update",root);
                require(receipt.id().equals(found),"ACK original persisted result");c.commit();
            }
        }
        try(Connection c=store.connect("late-old-ack")){store.ack(c,root,"r1",receipt.id());c.commit();}
        require(before.equals(state(root)),"ACK has no economic mutation");
        require(read("select transport_pending::text from economic_delivery where root='ack' and revision='r1'").equals("false"),"exact old delivery ended");
        require(read("select transport_pending::text from economic_delivery where root='ack' and revision='r2'").equals("true"),"new revision retained");
        require(read("select transport_pending::text from economic_delivery where root='other_ack_root' and revision='r1'").equals("true"),"other root retained");
        try(Connection c=store.connect("partial-receipt-negative")) {
            // Deliberately fracture only this uncommitted negative-test view, then restore it by ROLLBACK.
            execute(c,"delete from consumed where root=? and revision='r1'",root);
            boolean refused=false;try{store.ack(c,root,"r1",receipt.id());}catch(SQLException e){refused=true;log("INCOMPLETE_RECEIPT_REFUSED",e.getSQLState());}
            require(refused,"receipt ID alone not sufficient");c.rollback();
        }
        boolean wrong=false;
        try(Connection c=store.connect("wrong-ack-scope")){try{store.ack(c,root,"r2",receipt.id());c.commit();}catch(SQLException e){wrong=true;c.rollback();}}
        require(wrong,"old receipt cannot clear new revision");
        log("ACK_RECOVERED","same receipt; zero economic change; new revision/other root/fee unresolved retained",state(root));
    }
    static void revisionCompetition() throws Exception {
        String root="revision";fact(root,"r1",null,null);
        apply(root+"/r1",register(root+"/r1",root,"r1"));
        fact(root,"r2","r1","10");fact(root,"r3","r2","5");
        long t2=register(root+"/r2",root,"r2"),t3=register(root+"/r3",root,"r3");
        try(Child newest=new Child("hold",root+"/r3",t3)) {
            require(newest.next().startsWith("APPLIED_UNCOMMITTED"),"new revision holds root");
            try(Child ancestor=new Child("apply",root+"/r2",t2)) {
                waitLock(ancestor.pid,newest.pid);newest.release("commit");newest.done();
                require(ancestor.next().contains("ALREADY_APPLIED"),"proven ancestor effect0");ancestor.done();
            }
        }
        require(balance(root).compareTo(n("1095"))==0,"revision competition balance");
        fact(root,"r4","r3","5");apply(root+"/r4",register(root+"/r4",root,"r4"));
        require(balance(root).compareTo(n("1095"))==0&&read("select current_revision from application where root=?",root).equals("r4"),"same value new reliable evidence advances exact dependency with zero delta");
        fact(root,"branch","r1","20");long bt=register(root+"/branch",root,"branch");
        String before=state(root);boolean conflict=false;
        try{apply(root+"/branch",bt);}catch(SQLException e){conflict=true;log("UNPROVEN_BRANCH_REJECTED",e.getSQLState());}
        require(conflict&&before.equals(state(root)),"branch cannot overwrite ancestry");
        log("REVISION_RACE",state(root));
    }
    static void concurrentDuplicate() throws Exception {
        String root="duplicate",op="duplicate/r1";fact(root,"r1",null,null);long token=register(op,root,"r1");
        try(Child first=new Child("hold",op,token)) {
            require(first.next().startsWith("APPLIED_UNCOMMITTED"),"duplicate first holds");
            try(Child second=new Child("apply",op,token)) {
                waitLock(second.pid,first.pid);first.release("commit");first.done();
                require(second.next().startsWith("COMMITTED"),"duplicate completed");second.done();
            }
        }
        require(balance(root).compareTo(n("1100"))==0,"concurrent duplicates no increment");
        fact("other_duplicate","r1",null,null);boolean conflict=false;
        try{store.register(new EconStore.Command(op,"other_duplicate","r1","source/other_duplicate","r1"));}
        catch(SQLException e){conflict="P0001".equals(e.getSQLState())&&"OP_IMMUTABLE_CONTENT_CONFLICT".equals(e.getMessage());log("SAME_KEY_DIFFERENT_CONTENT",e.getSQLState(),e.getMessage());if(!conflict)throw e;}
        require(conflict,"same key content conflict");log("DUPLICATE",state(root));
    }
    static void worker(String[] args) throws Exception {
        String mode=args[0],op=args[1];long token=Long.parseLong(args[2]);
        try(Connection c=store.connect("worker-"+mode)) {
            log("PID",one(c,"select pg_backend_pid()"));c.commit();
            if(mode.equals("late")){log("PARKED_BEFORE_TRANSACTION");new BufferedReader(new InputStreamReader(System.in)).readLine();}
            if(mode.equals("recover")){var r=store.recover(c,op);c.commit();log("RECOVERY",r);return;}
            try {
                var r=store.apply(c,op,token,"");
                if(mode.equals("hold")) {
                    log("APPLIED_UNCOMMITTED",r);
                    String command=new BufferedReader(new InputStreamReader(System.in)).readLine();
                    if(!"commit".equals(command)){c.rollback();log("ROLLED_BACK");return;}
                }
                c.commit();log("COMMITTED",r);
            }catch(SQLException e){c.rollback();if(mode.equals("late")&&e.getSQLState().equals("P0003")){log("FENCED",e.getSQLState());}else throw e;}
        }
    }
    public static void main(String[] args) throws Exception {
        configure();if(args.length>0&&args[0].equals("worker")){worker(Arrays.copyOfRange(args,1,args.length));return;}
        long start=System.nanoTime();
        try(Connection c=store.connect("schema")){execute(c,Files.readString(Path.of("experiments/lab-07/schema.sql")));c.commit();}
        log("DATABASE",read("select version()"),read("show synchronous_commit"),read("show fsync"));
        oracle(Path.of(args[0]));atomicity();commitFault(CommitProxy.Mode.DROP_AFTER_COMMIT);commitFault(CommitProxy.Mode.DROP_BEFORE_COMMIT);
        concurrentDuplicate();waitingRecovery(true);waitingRecovery(false);lateWorker();
        absentWithoutFenceCounterexample();resourceProtection();revisionCompetition();ackRecovery();
        CteSnapshotProbe.run(store);
        log("PASS",checks,"elapsed_ms="+(System.nanoTime()-start)/1_000_000);
    }
}
