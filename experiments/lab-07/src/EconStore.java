import java.math.BigDecimal;
import java.sql.*;
import java.util.*;

/** LAB-07 durable synthetic PF-03 core. All other fees are proved zero and cost is
 * trusted fixture evidence. This is not source authentication, whole-product economic
 * closure, REAL authorization, or a replacement for the required common interlock.
 * apply/recover/ack return tentative values: caller MUST commit before reporting success.
 */
public final class EconStore {
    public record Fact(String root,String revision,String parentRevision,String sourceRef,String sourceRevision,
                       BigDecimal gross,BigDecimal fee,BigDecimal cost,String successorProof) {}
    public record Command(String opId,String root,String revision,String sourceRef,String sourceRevision) {}
    public record Receipt(String id,String opId,String root,String revision,String targetRevision,String status,
                          BigDecimal delta,String knownMask,String appliedMask,String unresolved) {}
    public record Recovery(String status,long epoch,Receipt receipt) {}
    private record Operation(Command command,String canonical,long epoch) {}
    private final String url,user,password;
    public EconStore(String url,String user,String password) { this.url=url; this.user=user; this.password=password; }
    public Connection connect(String applicationName) throws SQLException {
        Properties props=new Properties(); props.setProperty("user",user); props.setProperty("password",password);
        props.setProperty("ApplicationName",applicationName); props.setProperty("currentSchema","lab07");
        Connection c=DriverManager.getConnection(url,props);
        c.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED); c.setAutoCommit(false); return c;
    }
    private static SQLException conflict(String why) { return new SQLException(why,"P0001"); }
    private static String canonical(Object... xs) {
        StringBuilder b=new StringBuilder();
        for(Object x:xs) { if(x==null) { b.append("N;"); continue; }
            String s=x instanceof BigDecimal d?d.stripTrailingZeros().toPlainString():x.toString();
            b.append('V').append(s.length()).append(':').append(s); } return b.toString();
    }
    private static String factBody(Fact f) { return canonical(f.root,f.revision,f.parentRevision,f.sourceRef,f.sourceRevision,f.gross,f.fee,f.cost,f.successorProof); }
    private static String commandBody(Command x) { return canonical(x.root,x.revision,x.sourceRef,x.sourceRevision); }
    private static void execute(Connection c,String sql,Object... args) throws SQLException {
        try(PreparedStatement p=c.prepareStatement(sql)) { bind(p,args); p.executeUpdate(); }
    }
    private static void bind(PreparedStatement p,Object... args) throws SQLException {
        for(int i=0;i<args.length;i++) p.setObject(i+1,args[i]);
    }
    private static void resource(Connection c,String kind,String identity) throws SQLException {
        try(PreparedStatement p=c.prepareStatement("SELECT identity FROM owner_lock WHERE kind=? AND identity=? FOR UPDATE")) {
            bind(p,kind,identity); try(ResultSet r=p.executeQuery()) { if(!r.next()) throw conflict("MISSING_LOCK_RESOURCE:"+kind); }
        }
    }
    private static void resources(Connection c,String root) throws SQLException {
        resource(c,"SCOPE",root); resource(c,"A","synthetic-account"); resource(c,"T",root);
        resource(c,"P_CAPITAL",root); resource(c,"ROOT",root);
    }
    public void publishFact(Connection c,Fact f) throws SQLException {
        requireTransaction(c);
        if(f.root==null || f.revision==null || f.gross==null || f.cost==null || f.successorProof==null)
            throw conflict("INCOMPLETE_FACT");
        if(f.parentRevision!=null && f.successorProof.isBlank()) throw conflict("SUCCESSOR_PROOF_MISSING");
        for(String kind:List.of("SCOPE","A","T","P_CAPITAL","ROOT"))
            execute(c,"INSERT INTO owner_lock(kind,identity) VALUES (?,?) ON CONFLICT DO NOTHING",kind,kind.equals("A")?"synthetic-account":f.root);
        resources(c,f.root);
        if(f.parentRevision!=null) readFact(c,f.root,f.parentRevision); // exact persisted predecessor, not numerical ordering
        execute(c,"INSERT INTO trusted_fact VALUES (?,?,?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING",
                f.root,f.revision,f.parentRevision,f.sourceRef,f.sourceRevision,f.gross,f.fee,f.cost,f.successorProof,factBody(f));
        if(!factBody(readFact(c,f.root,f.revision)).equals(factBody(f))) throw conflict("FACT_IMMUTABLE_CONTENT_CONFLICT");
        execute(c,"INSERT INTO application(root) VALUES (?) ON CONFLICT DO NOTHING",f.root);
        execute(c,"INSERT INTO projection(root) VALUES (?) ON CONFLICT DO NOTHING",f.root);
        execute(c,"INSERT INTO economic_delivery(root,revision) VALUES (?,?) ON CONFLICT DO NOTHING",f.root,f.revision);
        execute(c,"INSERT INTO pending_impact(root,revision) VALUES (?,?) ON CONFLICT DO NOTHING",f.root,f.revision);
    }
    public long register(Command command) throws SQLException {
        try(Connection c=connect("lab07-register")) {
            Fact f=readFact(c,command.root,command.revision); verifyRefs(command,f);
            execute(c,"INSERT INTO economic_operation(op_id,root,revision,source_ref,source_revision,canonical) VALUES (?,?,?,?,?,?) ON CONFLICT DO NOTHING",
                    command.opId,command.root,command.revision,command.sourceRef,command.sourceRevision,commandBody(command));
            Operation op=operation(c,command.opId);
            if(!op.canonical.equals(commandBody(command))) throw conflict("OP_IMMUTABLE_CONTENT_CONFLICT");
            c.commit(); return op.epoch;
        }
    }
    private static Fact readFact(Connection c,String root,String revision) throws SQLException {
        try(PreparedStatement p=c.prepareStatement("SELECT * FROM trusted_fact WHERE root=? AND revision=?")) {
            bind(p,root,revision); try(ResultSet r=p.executeQuery()) {
                if(!r.next()) throw conflict("FACT_NOT_FOUND");
                return new Fact(root,revision,r.getString("parent_revision"),r.getString("source_ref"),r.getString("source_revision"),
                        r.getBigDecimal("gross"),r.getBigDecimal("fee"),r.getBigDecimal("cost"),r.getString("successor_proof"));
            }
        }
    }
    private static Operation operation(Connection c,String id) throws SQLException {
        try(PreparedStatement p=c.prepareStatement("SELECT * FROM economic_operation WHERE op_id=? FOR UPDATE")) {
            p.setString(1,id); try(ResultSet r=p.executeQuery()) {
                if(!r.next()) throw conflict("OPERATION_NOT_REGISTERED");
                return new Operation(new Command(id,r.getString("root"),r.getString("revision"),r.getString("source_ref"),r.getString("source_revision")),r.getString("canonical"),r.getLong("epoch"));
            }
        }
    }
    private static void verifyRefs(Command op,Fact f) throws SQLException {
        if(!op.root.equals(f.root) || !op.revision.equals(f.revision) || !op.sourceRef.equals(f.sourceRef)
                || !op.sourceRevision.equals(f.sourceRevision)) throw conflict("SOURCE_REFERENCE_CONFLICT");
    }
    private static Receipt receipt(Connection c,String opId) throws SQLException {
        try(PreparedStatement p=c.prepareStatement("SELECT * FROM economic_receipt WHERE op_id=?")) {
            p.setString(1,opId); try(ResultSet r=p.executeQuery()) {
                if(!r.next()) return null;
                return new Receipt(r.getString("id"),opId,r.getString("root"),r.getString("revision"),r.getString("target_revision"),r.getString("status"),
                        r.getBigDecimal("delta"),r.getString("known_mask"),r.getString("applied_mask"),r.getString("unresolved"));
            }
        }
    }
    public Receipt readReceipt(Connection c,String opId) throws SQLException { return receipt(c,opId); }
    private static boolean ancestor(Connection c,String root,String ancestor,String descendant) throws SQLException {
        Set<String> seen=new HashSet<>(); String at=descendant;
        while(at!=null) {
            if(at.equals(ancestor)) return true;
            if(!seen.add(at) || seen.size()>32) throw conflict("UNPROVEN_OR_EXCESSIVE_PREDECESSOR_CHAIN");
            Fact f=readFact(c,root,at);
            if(f.parentRevision!=null && f.successorProof.isBlank()) throw conflict("SUCCESSOR_PROOF_MISSING");
            at=f.parentRevision;
        } return false;
    }
    private static Map<String,BigDecimal> applied(Connection c,String root) throws SQLException {
        Map<String,BigDecimal> out=new TreeMap<>();
        try(PreparedStatement p=c.prepareStatement("SELECT component,value FROM applied_component WHERE root=?")) {
            p.setString(1,root); try(ResultSet r=p.executeQuery()) { while(r.next()) out.put(r.getString(1),r.getBigDecimal(2)); }
        } return out;
    }
    private static BigDecimal zero(BigDecimal n) { return n==null?BigDecimal.ZERO:n; }
    private static void fail(String stage,String requested) throws SQLException { if(stage.equals(requested)) throw new SQLException("INJECTED:"+stage,"P0002"); }
    private static void requireTransaction(Connection c) throws SQLException {
        if(c.getAutoCommit() || c.getTransactionIsolation()!=Connection.TRANSACTION_READ_COMMITTED) throw conflict("CALLER_MUST_USE_READ_COMMITTED_TRANSACTION");
    }
    public Receipt apply(Connection c,String opId,long epoch,String failStage) throws SQLException {
        requireTransaction(c); Operation op=operation(c,opId); // old workers must pass this lock before their epoch check
        if(op.epoch!=epoch) throw new SQLException("FENCED_OLD_EPOCH","P0003");
        Command cmd=op.command; resources(c,cmd.root); Receipt prior=receipt(c,opId); if(prior!=null) return prior;
        Fact f=readFact(c,cmd.root,cmd.revision); verifyRefs(cmd,f);
        String current,oldKnown,oldApplied,oldUnresolved;
        try(PreparedStatement p=c.prepareStatement("SELECT * FROM application WHERE root=? FOR UPDATE")) {
            p.setString(1,cmd.root); try(ResultSet r=p.executeQuery()) { if(!r.next()) throw conflict("ROOT_NOT_PREPARED");
                current=r.getString("current_revision"); oldKnown=r.getString("known_mask"); oldApplied=r.getString("applied_mask"); oldUnresolved=r.getString("unresolved"); }
        }
        boolean obsolete=current!=null && ancestor(c,cmd.root,cmd.revision,current);
        if(current!=null && !obsolete && !ancestor(c,cmd.root,current,cmd.revision)) throw conflict("UNPROVEN_SUCCESSOR_OR_BRANCH");
        BigDecimal delta=BigDecimal.ZERO; String known=oldKnown,appliedMask=oldApplied,unresolved=oldUnresolved;
        String targetRevision=obsolete?current:cmd.revision;
        if(!obsolete) {
            Map<String,BigDecimal> before=applied(c,cmd.root), targets=new TreeMap<>();
            targets.put("GROSS",f.gross); targets.put("COST",f.cost); targets.put("FEE",f.fee==null?null:f.fee.negate());
            if(f.fee!=null) {
                BigDecimal net=f.gross.subtract(f.fee), principal=net.min(f.cost).max(BigDecimal.ZERO);
                targets.put("PENDING",BigDecimal.ZERO); targets.put("PRINCIPAL",principal);
                targets.put("PROFIT",net.subtract(f.cost).max(BigDecimal.ZERO)); targets.put("NET_PROFIT",net.subtract(f.cost));
            } else {
                // A challenged fee retains applied history, including classifications; current masks become unknown.
                targets.put("PENDING",before.containsKey("FEE")?null:f.gross);
                targets.put("PRINCIPAL",null); targets.put("PROFIT",null); targets.put("NET_PROFIT",null);
            }
            List<String> knownParts=new ArrayList<>();
            for(var t:targets.entrySet()) {
                boolean k=t.getValue()!=null; if(k) knownParts.add(t.getKey());
                execute(c,"INSERT INTO component_target VALUES (?,?,?,?,?,?) ON CONFLICT(root,component) DO UPDATE SET value=EXCLUDED.value,known=EXCLUDED.known,final=EXCLUDED.final,revision=EXCLUDED.revision",
                        cmd.root,t.getKey(),t.getValue(),k,k,cmd.revision);
            }
            fail("AFTER_TARGETS",failStage);
            for(var t:targets.entrySet()) if(t.getValue()!=null) {
                if(t.getKey().equals("GROSS") || t.getKey().equals("FEE")) delta=delta.add(t.getValue().subtract(zero(before.get(t.getKey()))));
                execute(c,"INSERT INTO applied_component VALUES (?,?,?,?) ON CONFLICT(root,component) DO UPDATE SET value=EXCLUDED.value,revision=EXCLUDED.revision",
                        cmd.root,t.getKey(),t.getValue(),cmd.revision);
            }
            fail("AFTER_APPLIED",failStage); Map<String,BigDecimal> after=applied(c,cmd.root);
            execute(c,"UPDATE projection SET balance=balance+?,pending=?,principal=?,profit=?,net_profit=?,classification_trusted=? WHERE root=?",
                    delta,after.get("PENDING"),after.get("PRINCIPAL"),after.get("PROFIT"),after.get("NET_PROFIT"),f.fee!=null,cmd.root);
            fail("AFTER_PROJECTION",failStage);
            known=String.join(",",knownParts); appliedMask=String.join(",",after.keySet()); unresolved=f.fee==null?"FEE_AND_CLASSIFICATION_UNPROVEN":"";
            execute(c,"UPDATE application SET current_revision=?,known_mask=?,final_mask=?,applied_mask=?,unresolved=? WHERE root=?",cmd.revision,known,known,appliedMask,unresolved,cmd.root);
        }
        String status=obsolete?"ALREADY_APPLIED":unresolved.isEmpty()?"APPLIED":"PENDING_EVIDENCE";
        // A later delivery of an already consumed ancestor reuses that exact historical
        // consumption scope; it must not widen the old ACK to today's successor masks.
        if(obsolete) try(PreparedStatement p=c.prepareStatement("SELECT * FROM consumed WHERE root=? AND revision=?")) {
            bind(p,cmd.root,cmd.revision); try(ResultSet r=p.executeQuery()) { if(r.next()) {
                if(!r.getString("source_ref").equals(cmd.sourceRef) || !r.getString("source_revision").equals(cmd.sourceRevision))
                    throw conflict("CONSUMED_SOURCE_CONFLICT");
                targetRevision=r.getString("target_revision"); known=r.getString("known_mask");
                appliedMask=r.getString("applied_mask"); unresolved=r.getString("unresolved");
            } }
        }
        String id="receipt/"+opId;
        execute(c,"INSERT INTO consumed VALUES (?,?,?,?,?,?,?,?) ON CONFLICT(root,revision) DO NOTHING",cmd.root,cmd.revision,cmd.sourceRef,cmd.sourceRevision,targetRevision,known,appliedMask,unresolved);
        execute(c,"UPDATE pending_impact SET processed=true,unresolved=? WHERE root=? AND revision=?",unresolved,cmd.root,cmd.revision);
        execute(c,"INSERT INTO economic_receipt VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",id,opId,cmd.root,cmd.revision,targetRevision,cmd.sourceRef,cmd.sourceRevision,op.canonical,status,delta,known,known,appliedMask,unresolved);
        fail("AFTER_RECEIPT",failStage); return receipt(c,opId);
    }
    public Recovery recover(Connection c,String opId) throws SQLException {
        requireTransaction(c); Operation op=operation(c,opId); resources(c,op.command.root);
        Receipt r=receipt(c,opId); if(r!=null) return new Recovery("FOUND",op.epoch,r);
        long next=Math.addExact(op.epoch,1); execute(c,"UPDATE economic_operation SET epoch=? WHERE op_id=?",next,opId);
        return new Recovery("ABSENT_FENCED",next,null);
    }
    public void ack(Connection c,String root,String revision,String receiptId) throws SQLException {
        requireTransaction(c);
        // ACK's durable original operation exclusion is this exact T delivery row, not a P lock.
        String old;
        try(PreparedStatement p=c.prepareStatement("SELECT ack_receipt FROM economic_delivery WHERE root=? AND revision=? FOR UPDATE")) {
            bind(p,root,revision); try(ResultSet r=p.executeQuery()) { if(!r.next()) throw conflict("DELIVERY_NOT_FOUND"); old=r.getString(1); }
        }
        if(old!=null && !old.equals(receiptId)) throw conflict("ACK_IMMUTABLE_RECEIPT_CONFLICT");
        try(PreparedStatement p=c.prepareStatement("SELECT 1 FROM economic_receipt r JOIN consumed d ON d.root=r.root AND d.revision=r.revision AND d.source_ref=r.source_ref AND d.source_revision=r.source_revision AND d.target_revision=r.target_revision AND d.known_mask=r.known_mask AND d.applied_mask=r.applied_mask AND d.unresolved=r.unresolved JOIN pending_impact i ON i.root=r.root AND i.revision=r.revision AND i.processed AND i.unresolved=r.unresolved WHERE r.id=? AND r.root=? AND r.revision=?")) {
            bind(p,receiptId,root,revision); try(ResultSet r=p.executeQuery()) { if(!r.next()) throw conflict("ACK_RECEIPT_SCOPE_CONFLICT"); }
        }
        execute(c,"UPDATE economic_delivery SET transport_pending=false,ack_receipt=? WHERE root=? AND revision=?",receiptId,root,revision);
    }
}
