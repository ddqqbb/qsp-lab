import java.sql.*;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** Incorrect organization counterexample: row-lock waiting does not refresh one SQL's snapshot.
 * The formal contract already requires fresh READ COMMITTED evidence; this is not a design bug.
 */
public final class CteSnapshotProbe {
    record WaitProof(String type,String event,String blockers,int observations) {}
    static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    static long scalar(Connection connection,String sql)throws SQLException{
        try(Statement statement=connection.createStatement();ResultSet rows=statement.executeQuery(sql)){
            require(rows.next(),"expected scalar row");long value=rows.getLong(1);
            require(!rows.wasNull()&&!rows.next(),"expected one nonnull scalar");return value;
        }
    }
    static void execute(Connection connection,String sql)throws SQLException{
        try(Statement statement=connection.createStatement()){statement.execute(sql);}
    }
    static long remaining(long deadline)throws TimeoutException{
        long nanos=deadline-System.nanoTime();if(nanos<=0)throw new TimeoutException("CTE probe deadline");return nanos;
    }
    static WaitProof observeWait(Connection observer,int ownerPid,int waiterPid,Future<Long> query,long deadline)throws Exception{
        String sql="SELECT wait_event_type,wait_event,pg_blocking_pids(pid)::text "
                +"FROM pg_stat_activity WHERE pid=? AND ?=ANY(pg_blocking_pids(pid))";
        try(PreparedStatement statement=observer.prepareStatement(sql)){
            statement.setInt(1,waiterPid);statement.setInt(2,ownerPid);int observations=0;
            while(true){
                remaining(deadline);
                if(query.isDone()){query.get();throw new AssertionError("CTE completed before a real lock wait was observed");}
                // Actual server wait evidence, never elapsed-time/sleep inference.
                execute(observer,"SELECT pg_stat_clear_snapshot()");
                observations++;
                try(ResultSet rows=statement.executeQuery()){
                    if(rows.next()){
                        String type=rows.getString(1),event=rows.getString(2),blockers=rows.getString(3);
                        if("Lock".equals(type))return new WaitProof(type,event,blockers,observations);
                    }
                }
            }
        }
    }
    static void rollbackQuietly(Connection connection){try{if(!connection.isClosed())connection.rollback();}catch(SQLException ignored){}}

    public static void run(EconStore store)throws Exception{
        // Per-run names are generated here, never supplied by callers or shared with business tables.
        String suffix=UUID.randomUUID().toString().replace("-","");
        String gate="lab07_cte_gate_"+suffix,result="lab07_cte_result_"+suffix;
        ExecutorService worker=Executors.newSingleThreadExecutor(Thread.ofPlatform().name("lab07-cte-waiter").daemon(true).factory());
        AtomicReference<Throwable> workerFailure=new AtomicReference<>();Future<Long> pending=null;
        try(Connection a=store.connect("lab07-cte-owner");Connection b=store.connect("lab07-cte-waiter");Connection c=store.connect("lab07-cte-observer")){
            require(!a.getAutoCommit()&&!b.getAutoCommit(),"owner/waiter require explicit transactions");
            require(a.getTransactionIsolation()==Connection.TRANSACTION_READ_COMMITTED
                    &&b.getTransactionIsolation()==Connection.TRANSACTION_READ_COMMITTED,"actual RC isolation required");
            c.setAutoCommit(true);
            execute(a,"SET statement_timeout='10s'");execute(b,"SET statement_timeout='10s'");execute(c,"SET statement_timeout='2s'");
            int ownerPid=(int)scalar(a,"SELECT pg_backend_pid()"),waiterPid=(int)scalar(b,"SELECT pg_backend_pid()"),observerPid=(int)scalar(c,"SELECT pg_backend_pid()");
            require(ownerPid!=waiterPid&&ownerPid!=observerPid&&waiterPid!=observerPid,"three distinct real PG backends");
            boolean created=false;
            try{
                execute(a,"CREATE TABLE "+gate+" (k integer PRIMARY KEY)");
                execute(a,"CREATE TABLE "+result+" (k integer PRIMARY KEY, receipt text NOT NULL)");
                execute(a,"INSERT INTO "+gate+" VALUES (1)");created=true;a.commit();b.commit();
                require(scalar(a,"SELECT k FROM "+gate+" WHERE k=1 FOR UPDATE")==1,"owner gate lock");
                execute(a,"INSERT INTO "+result+" VALUES (1,'synthetic-receipt')");
                require(scalar(c,"SELECT count(*) FROM "+result+" WHERE k=1")==0,"owner receipt must still be uncommitted");
                String sql="WITH gate AS MATERIALIZED (SELECT k FROM "+gate+" WHERE k=1 FOR UPDATE) "
                        +"SELECT (SELECT count(*) FROM "+result+" r WHERE r.k=gate.k) FROM gate";
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
                pending=worker.submit(()->{
                    try{return scalar(b,sql);}catch(Exception|Error failure){workerFailure.set(failure);throw failure;}
                });
                WaitProof wait=observeWait(c,ownerPid,waiterPid,pending,deadline);
                a.commit(); // Only after the separate observer has proved B is actually blocked by A.
                long sameStatement=pending.get(remaining(deadline),TimeUnit.NANOSECONDS);
                require(workerFailure.get()==null,"waiter thread failed");
                long nextStatement=scalar(b,"SELECT count(*) FROM "+result+" WHERE k=1");
                b.commit();
                require(sameStatement==0,"same SQL must retain its pre-commit snapshot");
                require(nextStatement==1,"next RC SQL must see the committed receipt");
                System.out.printf("CTE_SNAPSHOT\tCOUNTEREXAMPLE\townerPid=%d;waiterPid=%d;observerPid=%d;waitType=%s;waitEvent=%s;blockers=%s;observations=%d;sameSQL=%d;nextSQL=%d%n",
                        ownerPid,waiterPid,observerPid,wait.type,wait.event,wait.blockers,wait.observations,sameStatement,nextStatement);
            }finally{
                rollbackQuietly(a); // Unblock only this probe's waiter even if an assertion failed.
                if(pending!=null&&!pending.isDone()){
                    try{pending.get(2,TimeUnit.SECONDS);}catch(ExecutionException ignored){}
                    catch(TimeoutException timeout){b.close();pending.cancel(true);}
                    catch(InterruptedException interrupted){b.close();pending.cancel(true);Thread.currentThread().interrupt();}
                }
                rollbackQuietly(b);
                if(created){execute(a,"DROP TABLE IF EXISTS "+result+","+gate);a.commit();}
            }
        }finally{
            worker.shutdownNow();require(worker.awaitTermination(2,TimeUnit.SECONDS),"CTE waiter did not terminate");
        }
    }
}
