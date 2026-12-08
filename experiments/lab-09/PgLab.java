import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.util.*;

/** Small executable persistence seam, not production owners or a new ledger.
 * Every table is a reduced projection of an existing owner responsibility.
 * Synthetic source/strategy/portfolio adapters are deliberately bounded to the fixture.
 */
public class PgLab {
    static final long S = 1_000_000L;
    static final Kernel.Model MODEL = new Kernel.Model(d(".05"),d(".05"),d(".001"),d(".01"));
    static String crash = "", urlOverride;
    static BigDecimal d(String x) { return new BigDecimal(x); }
    static Connection db() throws Exception {
        String url = urlOverride != null ? urlOverride : System.getenv("LAB09_JDBC_URL");
        if (url == null || !url.startsWith("jdbc:postgresql://127.0.0.1:")) throw new IllegalArgumentException("local PG only");
        Properties p = new Properties(); p.setProperty("user","lab09");
        p.setProperty("password",Files.readString(Path.of(System.getenv("LAB09_PASSWORD_FILE"))).strip());
        p.setProperty("sslmode","disable"); p.setProperty("preferQueryMode","simple");
        p.setProperty("ApplicationName","lab09-probe"); p.setProperty("socketTimeout","15");
        Connection c=DriverManager.getConnection(url,p);
        c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
        try (Statement s=c.createStatement()) { s.execute("SET search_path=lab09"); s.execute("SET lock_timeout='3s'"); }
        return c;
    }
    static PreparedStatement stmt(Connection c,String sql,Object... xs) throws SQLException {
        PreparedStatement p=c.prepareStatement(sql);
        for(int i=0;i<xs.length;i++) p.setObject(i+1,xs[i]); return p;
    }
    static int exec(Connection c,String sql,Object... xs) throws SQLException {
        try(var p=stmt(c,sql,xs)) { return p.executeUpdate(); }
    }
    static List<List<String>> rows(Connection c,String sql,Object... xs) throws SQLException {
        try(var p=stmt(c,sql,xs);var r=p.executeQuery()) {
            var out=new ArrayList<List<String>>(); int n=r.getMetaData().getColumnCount();
            while(r.next()) { var row=new ArrayList<String>(); for(int i=1;i<=n;i++) row.add(r.getString(i)); out.add(row); } return out;
        }
    }
    static String one(Connection c,String sql,Object... xs) throws SQLException {
        var r=rows(c,sql,xs); return r.isEmpty()?null:r.getFirst().getFirst();
    }
    static void require(boolean yes,String why) { if(!yes) throw new IllegalStateException(why); }
    static void lock(Connection c,String scope,long epoch) throws SQLException {
        // Separate RC statements: a statement that waited for a lock is not a fresh receipt read.
        require(one(c,"SELECT scope FROM run_head WHERE scope=? FOR UPDATE",scope)!=null,"scope missing");
        if(epoch>=0) require(Long.parseLong(one(c,"SELECT epoch FROM run_head WHERE scope=?",scope))==epoch,"STALE_EXECUTOR");
    }
    static void hit(String point) {
        if(crash.equals(point)) { System.out.println("INJECTION_HIT "+point+" process_halt=70"); System.out.flush(); Runtime.getRuntime().halt(70); }
    }
    static void commit(Connection c,String event) throws SQLException {
        hit("BEFORE:"+event); c.commit(); System.out.println("COMMITTED "+event); hit("AFTER:"+event);
    }
    static void schema() throws Exception {
        try(var c=db();var s=c.createStatement()) {
            // Never drops or replaces an existing schema/run.
            s.execute("CREATE SCHEMA lab09");
            s.execute("CREATE TABLE run_head(scope text PRIMARY KEY, purpose text NOT NULL, dataset text NOT NULL, epoch bigint NOT NULL, cursor_second int NOT NULL, closed_to bigint NOT NULL DEFAULT 0, closure_basis text, fence_at bigint, auto_enabled boolean NOT NULL DEFAULT true)");
            s.execute("CREATE TABLE capital(scope text PRIMARY KEY REFERENCES run_head, cash numeric NOT NULL, base numeric NOT NULL, cost numeric NOT NULL, capacity int NOT NULL CHECK(capacity>=0))");
            s.execute("CREATE TABLE orders(scope text REFERENCES run_head, original_key text, sim_id text NOT NULL UNIQUE, stable_source text NOT NULL, side text NOT NULL, tif text NOT NULL, build_at bigint NOT NULL, first_target bigint NOT NULL, next_target bigint NOT NULL, q numeric NOT NULL, price numeric NOT NULL, reservation numeric NOT NULL, state text NOT NULL, PRIMARY KEY(scope,original_key), UNIQUE(scope,stable_source))");
            s.execute("CREATE TABLE share(scope text, original_key text, q numeric NOT NULL, cost numeric NOT NULL, first_fill bigint, PRIMARY KEY(scope,original_key))");
            s.execute("CREATE TABLE market_content(scope text REFERENCES run_head, target bigint, close numeric NOT NULL, body text NOT NULL, PRIMARY KEY(scope,target))");
            s.execute("CREATE TABLE observation(scope text, original_key text, target bigint, result text NOT NULL, content_target bigint, before_q numeric NOT NULL, after_q numeric NOT NULL, business_at bigint NOT NULL, stable_source text NOT NULL, PRIMARY KEY(scope,original_key,target), FOREIGN KEY(scope,original_key) REFERENCES orders, FOREIGN KEY(scope,content_target) REFERENCES market_content)");
            s.execute("CREATE TABLE fill(scope text, original_key text, target bigint, root text NOT NULL, q numeric NOT NULL, price numeric NOT NULL, quote numeric NOT NULL, fee_asset text NOT NULL, fee numeric NOT NULL, business_at bigint NOT NULL, PRIMARY KEY(scope,original_key), UNIQUE(scope,root), FOREIGN KEY(scope,original_key,target) REFERENCES observation)");
            s.execute("CREATE TABLE delivery(scope text, original_key text, revision int NOT NULL, kind text NOT NULL, pending boolean NOT NULL, ack boolean NOT NULL, PRIMARY KEY(scope,original_key), FOREIGN KEY(scope,original_key) REFERENCES orders)");
            s.execute("CREATE TABLE economic_receipt(scope text, original_key text, revision int NOT NULL, cash_after numeric NOT NULL, base_after numeric NOT NULL, cost_after numeric NOT NULL, capacity_after int NOT NULL, PRIMARY KEY(scope,original_key), FOREIGN KEY(scope,original_key) REFERENCES delivery)");
            s.execute("CREATE TABLE formal_round(scope text, round_at bigint, cash_input numeric NOT NULL, base_input numeric NOT NULL, cost_input numeric NOT NULL, capacity_input int NOT NULL, objects_input text NOT NULL, candidate text NOT NULL, PRIMARY KEY(scope,round_at))");
        }
        System.out.println("SCHEMA_CREATED");
    }
    static void accept(Connection c,String scope,String key) throws Exception {
        var old=one(c,"SELECT original_key FROM orders WHERE scope=? AND original_key=?",scope,key);
        if(old!=null) return; // this experiment only ever supplies the exact fixed original source
        boolean sell=key.equals("B")||key.equals("G");
        BigDecimal q=key.equals("A")?d(".123"):d("1");
        long build=key.equals("C")?17*S:15_520_000L;
        long target=Kernel.firstTarget(build).from();
        String stable="round/000000/subject/"+key;
        exec(c,"INSERT INTO orders VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",scope,key,UUID.randomUUID().toString(),stable,sell?"SELL":"BUY",sell?"GTC":"IOC",build,target,target,q,d("100"),sell?q:key.equals("A")?d("13"):d("100"),"OPEN");
        if(!sell) {
            exec(c,"UPDATE capital SET capacity=capacity+1 WHERE scope=?",scope);
            exec(c,"INSERT INTO share VALUES(?,?,0,0,NULL)",scope,key);
        }
    }
    static void seed(String scope,String purpose) throws Exception {
        try(var c=db()) {
            c.setAutoCommit(false);
            exec(c,"INSERT INTO run_head(scope,purpose,dataset,epoch,cursor_second) VALUES(?,?,?,1,16)",scope,purpose.equals("SHADOW")?"SHADOW":"BACKTEST","lab09-fixed-v1/"+purpose);
            exec(c,"INSERT INTO capital VALUES(?,1000,1,80,1)",scope);
            exec(c,"INSERT INTO share VALUES(?,?,1,80,1000000)",scope,purpose.equals("SHADOW")?"G":"B");
            BigDecimal firstClose=purpose.equals("NO_MATCH")?d("101"):purpose.equals("GTC_WAIT")?d("99"):d("100");
            exec(c,"INSERT INTO market_content VALUES(?,16000000,?,?),(?,17000000,?,'synthetic CLOSED coverage+trade body v1')",scope,firstClose,purpose.equals("MISSING")?"synthetic missing coverage":"synthetic CLOSED coverage+trade body v1",scope,purpose.equals("SHADOW")?d("101"):d("99"));
            if(purpose.equals("SHADOW")) accept(c,scope,"G");
            else { accept(c,scope,"A"); accept(c,scope,"B"); }
            commit(c,"ACCEPT:SEED");
        }
    }
    static Kernel.Order readOrder(Connection c,String scope,String key) throws Exception {
        var x=rows(c,"SELECT side,tif,build_at,q,price FROM orders WHERE scope=? AND original_key=?",scope,key).getFirst();
        return new Kernel.Order(key,Kernel.Side.valueOf(x.get(0)),Kernel.Tif.valueOf(x.get(1)),Long.parseLong(x.get(2)),d(x.get(3)),d(x.get(4)));
    }
    static void merge(Connection c,String scope,String key,long target,boolean shadow,boolean brokenFence,long epoch) throws Exception {
        if(!brokenFence) {
            require(Long.parseLong(one(c,"SELECT epoch FROM run_head WHERE scope=?",scope))==epoch,"STALE_EXECUTOR");
            require(!shadow || Long.parseLong(one(c,"SELECT closed_to FROM run_head WHERE scope=?",scope))<target+S,"CLOSED_PAST");
        }
        if(one(c,"SELECT result FROM observation WHERE scope=? AND original_key=? AND target=?",scope,key,target)!=null) return;
        require("OPEN".equals(one(c,"SELECT state FROM orders WHERE scope=? AND original_key=?",scope,key)),"ORIGINAL_ORDER_TERMINAL");
        var order=readOrder(c,scope,key);
        if(!shadow) require(target>=16*S && target+S<=(Long.parseLong(one(c,"SELECT cursor_second FROM run_head WHERE scope=?",scope))+1)*S,"INPUT_OUTSIDE_HISTORY_BOUNDARY");
        // Guard BEFORE reading source terminal content, independently of the pure kernel's refusal.
        System.out.println("FIXED_INPUT_READ target="+target);
        var frame=Kernel.Frame.trade(target,one(c,"SELECT close FROM market_content WHERE scope=? AND target=?",scope,target));
        if("synthetic missing coverage".equals(one(c,"SELECT body FROM market_content WHERE scope=? AND target=?",scope,target)))
            frame=new Kernel.Frame(frame.target(),frame.contentId(),Kernel.Completion.UNKNOWN,false,false,frame.tradeCount(),frame.baseVolume(),frame.quoteVolume(),frame.takerBaseVolume(),frame.takerQuoteVolume(),frame.priceKind(),frame.close(),-1,-1,null,-1);
        List<Kernel.Prior> prior=new ArrayList<>();
        for(var x:rows(c,"SELECT target,result FROM observation WHERE scope=? AND original_key=? ORDER BY target",scope,key)) {
            long t=Long.parseLong(x.get(0)); prior.add(new Kernel.Prior(new Kernel.Interval(t,t+S),Kernel.Outcome.valueOf(x.get(1)),scope+":"+key+":"+t));
        }
        long business=shadow?target+S+180_000:target+S;
        Kernel.Context context;
        if(shadow) {
            frame=frame.live(target+S+100_000,target+S+150_000,"synthetic-epoch",target/S);
            context=new Kernel.Context(Kernel.Purpose.SHADOW,16*S,target+S,business,new Kernel.LiveCutoff(business,"synthetic-epoch",target/S),null,prior,Kernel.Qualification.VERIFIED,Kernel.OrderState.OPEN,true);
        } else context=new Kernel.Context(Kernel.Purpose.BACKTEST,16*S,target+S,business,null,null,prior,Kernel.Qualification.VERIFIED,Kernel.OrderState.OPEN,true);
        var decision=Kernel.observe(order,frame,context,MODEL);
        require(decision.outcome()==Kernel.Outcome.FILLED || decision.outcome()==Kernel.Outcome.NO_TRADE || decision.outcome()==Kernel.Outcome.PRICE_NOT_MATCHED,"unresolved target: "+decision);
        boolean full=decision.fill()!=null;
        exec(c,"INSERT INTO observation VALUES(?,?,?,?,?,?,?,?,?)",scope,key,target,decision.outcome().name(),target,order.quantity(),full?BigDecimal.ZERO:order.quantity(),business,"round/000000/subject/"+key);
        if(full) {
            var f=decision.fill();
            exec(c,"INSERT INTO fill VALUES(?,?,?,?,?,?,?,?,?,?)",scope,key,target,key+"/"+target,f.quantity(),f.price(),f.quote(),f.feeAsset(),f.fee(),f.businessAtUs());
            exec(c,"UPDATE orders SET state='FILLED',next_target=? WHERE scope=? AND original_key=?",target+S,scope,key);
        } else exec(c,"UPDATE orders SET state=?,next_target=? WHERE scope=? AND original_key=?",order.tif()==Kernel.Tif.IOC?"ENDED":"OPEN",target+S,scope,key);
        // P-owned pending impact and T delivery share this transaction; never an asynchronous gap.
        if(full||order.tif()==Kernel.Tif.IOC) exec(c,"INSERT INTO delivery VALUES(?,?,1,?,true,false)",scope,key,full?"FILL":"UNUSED");
    }
    static void apply(Connection c,String scope,String key) throws Exception {
        if(one(c,"SELECT original_key FROM economic_receipt WHERE scope=? AND original_key=?",scope,key)!=null) return;
        var kind=one(c,"SELECT kind FROM delivery WHERE scope=? AND original_key=?",scope,key);
        require(kind!=null,"missing original delivery");
        if(kind.equals("UNUSED")) {
            exec(c,"UPDATE capital SET capacity=capacity-1 WHERE scope=?",scope);
        } else {
            var f=rows(c,"SELECT q,quote,fee,business_at FROM fill WHERE scope=? AND original_key=?",scope,key).getFirst();
            BigDecimal q=d(f.get(0)),quote=d(f.get(1)),fee=d(f.get(2));
            boolean buy="BUY".equals(one(c,"SELECT side FROM orders WHERE scope=? AND original_key=?",scope,key));
            if(buy) {
                exec(c,"UPDATE capital SET cash=cash-?,base=base+?,cost=cost+? WHERE scope=?",quote,q.subtract(fee),quote,scope);
                exec(c,"UPDATE share SET q=?,cost=?,first_fill=? WHERE scope=? AND original_key=?",q.subtract(fee),quote,Long.parseLong(f.get(3)),scope,key);
            } else {
                var cost=d(one(c,"SELECT cost FROM share WHERE scope=? AND original_key=?",scope,key));
                // Fixture uses an exact full share: no general cost allocation claim.
                require(q.compareTo(d(one(c,"SELECT q FROM share WHERE scope=? AND original_key=?",scope,key)))==0,"fixture full share required");
                exec(c,"UPDATE capital SET cash=cash+?,base=base-?,cost=cost-?,capacity=capacity-1 WHERE scope=?",quote.subtract(fee),q,cost,scope);
                exec(c,"UPDATE share SET q=0,cost=0 WHERE scope=? AND original_key=?",scope,key);
            }
        }
        exec(c,"UPDATE orders SET reservation=0 WHERE scope=? AND original_key=?",scope,key);
        exec(c,"INSERT INTO economic_receipt SELECT scope,?,1,cash,base,cost,capacity FROM capital WHERE scope=?",key,scope);
        exec(c,"UPDATE delivery SET pending=false WHERE scope=? AND original_key=? AND revision=1",scope,key);
    }
    static boolean step(String scope,boolean withAck) throws Exception {
        try(var c=db()) {
            c.setAutoCommit(false); lock(c,scope,1);
            int sec=Integer.parseInt(one(c,"SELECT cursor_second FROM run_head WHERE scope=?",scope));
            // Complete the original earlier economic responsibility before any dependent later position.
            String key=one(c,"SELECT d.original_key FROM delivery d JOIN orders o USING(scope,original_key) WHERE d.scope=? AND d.pending ORDER BY o.build_at,o.stable_source COLLATE \"C\" LIMIT 1",scope);
            String event;
            if(key!=null) { apply(c,scope,key); event="ECON:"+key; }
            else if(withAck && (key=one(c,"SELECT original_key FROM delivery WHERE scope=? AND NOT pending AND NOT ack ORDER BY original_key COLLATE \"C\" LIMIT 1",scope))!=null) {
                exec(c,"UPDATE delivery SET ack=true WHERE scope=? AND original_key=? AND EXISTS(SELECT 1 FROM economic_receipt r WHERE r.scope=delivery.scope AND r.original_key=delivery.original_key AND r.revision=delivery.revision)",scope,key); event="ACK:"+key;
            } else if(sec>17) { c.rollback(); return false; }
            else if((key=one(c,"SELECT original_key FROM orders WHERE scope=? AND state='OPEN' AND next_target<=? ORDER BY next_target,build_at,stable_source COLLATE \"C\" LIMIT 1",scope,sec*S))!=null) {
                long target=Long.parseLong(one(c,"SELECT next_target FROM orders WHERE scope=? AND original_key=?",scope,key));
                merge(c,scope,key,target,false,false,1); event="MERGE:"+key;
            } else if(sec==16 && one(c,"SELECT candidate FROM formal_round WHERE scope=? AND round_at=17000000",scope)==null) {
                require(one(c,"SELECT original_key FROM delivery WHERE scope=? AND pending LIMIT 1",scope)==null,"pending predecessor");
                var objects=one(c,"SELECT coalesce(string_agg(original_key,',' ORDER BY original_key COLLATE \"C\"),'') FROM share WHERE scope=? AND q>0",scope);
                exec(c,"INSERT INTO formal_round SELECT scope,17000000,cash,base,cost,capacity,?,'C' FROM capital WHERE scope=?",objects,scope); event="ROUND";
            } else if(sec==16 && one(c,"SELECT original_key FROM orders WHERE scope=? AND original_key='C'",scope)==null) {
                require(d(one(c,"SELECT cash_input FROM formal_round WHERE scope=? AND round_at=17000000",scope)).compareTo(d("100"))>=0,"round initial budget");
                accept(c,scope,"C"); event="ACCEPT:C";
            } else {
                // Receipt/complete-set derived completion; scalar cursor is only a hint AFTER this proof.
                require(one(c,"SELECT original_key FROM orders WHERE scope=? AND state='OPEN' AND next_target<=? LIMIT 1",scope,sec*S)==null,"unobserved original order");
                require(one(c,"SELECT original_key FROM delivery WHERE scope=? AND pending LIMIT 1",scope)==null,"unapplied original responsibility");
                exec(c,"UPDATE run_head SET cursor_second=? WHERE scope=?",sec+1,scope); event="CHECKPOINT:"+sec;
            }
            commit(c,event); return true;
        }
    }
    static void resume(String scope,boolean ack,int maxSteps) throws Exception {
        for(int i=0;i<maxSteps;i++) if(!step(scope,ack)) return;
    }
    static String fmt(String s) {
        if(s==null) return "-";
        if(s.matches("-?[0-9]+(?:\\.[0-9]+)?")) return d(s).stripTrailingZeros().toPlainString();
        return s;
    }
    static void print(Connection c,String tag,String sql,String scope) throws Exception {
        for(var row:rows(c,sql,scope)) System.out.println(tag+"|"+String.join("|",row.stream().map(PgLab::fmt).toList()));
    }
    static void snapshot(String scope) throws Exception {
        // Independent connection and queries; no engine replay or kernel arithmetic in the readback.
        try(var c=db()) {
            c.setAutoCommit(false); c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            print(c,"HEAD","SELECT purpose,epoch,cursor_second,closed_to,coalesce(closure_basis,'NONE'),auto_enabled FROM run_head WHERE scope=?",scope);
            print(c,"CAP","SELECT cash,base,cost,capacity FROM capital WHERE scope=?",scope);
            print(c,"ORDER","SELECT original_key,stable_source,side,tif,build_at,first_target,next_target,q,price,reservation,state FROM orders WHERE scope=? ORDER BY original_key COLLATE \"C\"",scope);
            print(c,"OBS","SELECT original_key,target,result,before_q,after_q,business_at,stable_source FROM observation WHERE scope=? ORDER BY target,stable_source COLLATE \"C\"",scope);
            print(c,"FILL","SELECT original_key,root,q,price,quote,fee_asset,fee,business_at FROM fill WHERE scope=? ORDER BY business_at,original_key COLLATE \"C\"",scope);
            print(c,"DELIVERY","SELECT original_key,revision,kind,pending,ack FROM delivery WHERE scope=? ORDER BY original_key COLLATE \"C\"",scope);
            print(c,"ECON","SELECT original_key,revision,cash_after,base_after,cost_after,capacity_after FROM economic_receipt WHERE scope=? ORDER BY original_key COLLATE \"C\"",scope);
            print(c,"SHARE","SELECT original_key,q,cost,first_fill FROM share WHERE scope=? ORDER BY original_key COLLATE \"C\"",scope);
            print(c,"ROUND","SELECT round_at,cash_input,base_input,cost_input,capacity_input,objects_input,candidate FROM formal_round WHERE scope=? ORDER BY round_at",scope);
            print(c,"IDENTITY","SELECT count(*),count(DISTINCT sim_id),count(DISTINCT stable_source) FROM orders WHERE scope=?",scope);
            print(c,"CONTENT","SELECT count(*) FROM market_content WHERE scope=?",scope); c.rollback();
        }
    }
    static void shadowClose(String scope) throws Exception {
        try(var c=db()) { c.setAutoCommit(false); lock(c,scope,1);
            // Synthetic adapter supplies an actual first capture. Incomplete predecessor means
            // this round FAILS; its real past boundary must still survive. No successful round here.
            exec(c,"UPDATE run_head SET epoch=2,closed_to=17000000,fence_at=17200000,closure_basis='actual-capture:F17200000:failed-round',auto_enabled=false WHERE scope=?",scope);
            commit(c,"SHADOW_FENCE");
        }
    }
    static void lateWorker(String scope,Path ready,Path release,boolean broken) throws Exception {
        long epoch;
        try(var c=db()) {
            epoch=Long.parseLong(one(c,"SELECT epoch FROM run_head WHERE scope=?",scope));
            var prepared=Kernel.observe(readOrder(c,scope,"G"),Kernel.Frame.trade(16*S,"100").live(17_100_000,17_150_000,"synthetic-epoch",16),
                new Kernel.Context(Kernel.Purpose.SHADOW,16*S,17*S,17_180_000,new Kernel.LiveCutoff(17_180_000,"synthetic-epoch",16),null,List.of(),Kernel.Qualification.VERIFIED,Kernel.OrderState.OPEN,true),MODEL);
            require(prepared.outcome()==Kernel.Outcome.FILLED,"must actually prepare a fill before pausing");
        }
        // Preparation completed outside the transaction. No mutation follows without revalidation.
        var temporary=ready.resolveSibling(ready.getFileName()+".tmp");
        Files.writeString(temporary,"prepared_epoch="+epoch+" prepared_result=FILLED\n");
        Files.move(temporary,ready,StandardCopyOption.ATOMIC_MOVE);
        long until=System.nanoTime()+30_000_000_000L;
        while(!Files.exists(release)) { require(System.nanoTime()<until,"release timeout"); Thread.sleep(10); }
        try(var c=db()) { c.setAutoCommit(false); lock(c,scope,broken?-1:epoch);
            merge(c,scope,"G",16*S,true,broken,epoch); commit(c,"LATE_MERGE");
        } catch(IllegalStateException e) { System.out.println("LATE_REJECTED "+e.getMessage()); }
    }
    static void shadowFuture(String scope) throws Exception {
        try(var c=db()) { c.setAutoCommit(false); lock(c,scope,2);
            require("actual-capture:F17200000:failed-round".equals(one(c,"SELECT closure_basis FROM run_head WHERE scope=?",scope)),"closure basis missing");
            // Retain per-order gap independently of the compact scope closure range.
            exec(c,"INSERT INTO observation VALUES(?,'G',16000000,'RESTRICTED',NULL,1,1,17200000,'round/000000/subject/G')",scope);
            exec(c,"UPDATE orders SET next_target=17000000 WHERE scope=? AND original_key='G'",scope);
            commit(c,"SHADOW_GAP");
        }
        try(var c=db()) { c.setAutoCommit(false); lock(c,scope,2); merge(c,scope,"G",17*S,true,false,2); commit(c,"SHADOW_FUTURE"); }
        try(var c=db()) { c.setAutoCommit(false); lock(c,scope,2); apply(c,scope,"G"); commit(c,"SHADOW_ECON"); }
    }
    static void unknownMerge(String scope,String proxyUrl) throws Exception {
        urlOverride=proxyUrl;
        try(var c=db()) { c.setAutoCommit(false); lock(c,scope,1); merge(c,scope,"A",16*S,false,false,1);
            try { c.commit(); throw new IllegalStateException("injection missed"); }
            catch(SQLException e) { System.out.println("CALLER_COMMIT_UNKNOWN SQLSTATE="+e.getSQLState()); require("08006".equals(e.getSQLState()),"unexpected error"); }
        } finally { urlOverride=null; }
    }
    static void retryClosed(String scope) throws Exception {
        try(var c=db()) { c.setAutoCommit(false); lock(c,scope,2); merge(c,scope,"G",16*S,true,false,2);
            throw new IllegalStateException("CLOSED_TARGET_ACCEPTED");
        } catch(IllegalStateException e) {
            require(e.getMessage().equals("CLOSED_PAST"),e.getMessage()); System.out.println("REPLAY_REJECTED CLOSED_PAST new_epoch=2");
        }
    }
    static void futureReadProbe(String scope) throws Exception {
        try(var c=db()) { c.setAutoCommit(false); lock(c,scope,1); merge(c,scope,"B",17*S,false,false,1);
            throw new IllegalStateException("FUTURE_READ_ACCEPTED");
        } catch(IllegalStateException e) { require(e.getMessage().equals("INPUT_OUTSIDE_HISTORY_BOUNDARY"),e.getMessage()); System.out.println("FUTURE_READ_REJECTED_BEFORE_SOURCE_QUERY"); }
    }
    static void budgetProbe(String scope) throws Exception {
        try(var c=db()) { c.setAutoCommit(false); lock(c,scope,1);
            // Counterfactual current-state perturbation, rolled back. This is NOT a PF economic event.
            exec(c,"UPDATE capital SET cash=cash+500 WHERE scope=?",scope);
            var fixed=d(one(c,"SELECT cash_input FROM formal_round WHERE scope=? AND round_at=17000000",scope));
            var current=d(one(c,"SELECT cash FROM capital WHERE scope=?",scope));
            boolean good=fixed.compareTo(d("1200"))>=0, bad=current.compareTo(d("1200"))>=0;
            require(!good && bad,"counterexample must distinguish predicates");
            System.out.println("ROUND_BUDGET fixed="+fmt(fixed.toPlainString())+" counterfactual_current="+fmt(current.toPlainString())+" B=1200 fixed_allows="+good+" mutant_current_allows="+bad+" rolled_back=true"); c.rollback();
        }
    }
    static void badCursor(String scope) throws Exception {
        try(var c=db()) { c.setAutoCommit(false); lock(c,scope,1);
            exec(c,"UPDATE run_head SET cursor_second=18 WHERE scope=?",scope); commit(c,"BROKEN_CURSOR_AHEAD"); }
    }
    static void hold(String scope,Path ready,Path release) throws Exception {
        try(var c=db()) { c.setAutoCommit(false); lock(c,scope,1); Files.writeString(ready,"held\n");
            long until=System.nanoTime()+20_000_000_000L;
            while(!Files.exists(release)) { require(System.nanoTime()<until,"hold timeout"); Thread.sleep(10); }
            c.rollback(); System.out.println("HOLDER_RELEASED");
        }
    }
    public static void main(String[] args) throws Exception {
        String action=args[0], scope=args.length>1?args[1]:"";
        switch(action) {
            case "schema" -> schema();
            case "seed" -> { crash=args.length>3?args[3]:""; seed(scope,args.length>2?args[2]:"BACKTEST"); }
            case "resume" -> { crash=args.length>2?args[2]:""; resume(scope,args.length<4||Boolean.parseBoolean(args[3]),args.length<5?100:Integer.parseInt(args[4])); }
            case "snapshot" -> snapshot(scope);
            case "close" -> shadowClose(scope);
            case "late" -> lateWorker(scope,Path.of(args[2]),Path.of(args[3]),Boolean.parseBoolean(args[4]));
            case "future" -> shadowFuture(scope);
            case "retry-closed" -> retryClosed(scope);
            case "future-read" -> futureReadProbe(scope);
            case "budget-probe" -> budgetProbe(scope);
            case "try-step" -> { try { step(scope,true); } catch(IllegalStateException e) { System.out.println("BLOCKED "+e.getMessage()); } }
            case "inputs" -> { try(var c=db()) { print(c,"INPUT","SELECT target,close,body FROM market_content WHERE scope=? ORDER BY target",scope); } }
            case "unknown" -> unknownMerge(scope,args[2]);
            case "bad-cursor" -> badCursor(scope);
            case "hold" -> hold(scope,Path.of(args[2]),Path.of(args[3]));
            case "lock-count" -> { try(var c=db()) { System.out.println(one(c,"SELECT count(*) FROM pg_stat_activity WHERE application_name='lab09-probe' AND wait_event_type='Lock'")); } }
            case "ids" -> { try(var c=db()) { print(c,"ID","SELECT original_key,sim_id FROM orders WHERE scope=? ORDER BY original_key COLLATE \"C\"",scope); } }
            default -> throw new IllegalArgumentException(action);
        }
    }
}
