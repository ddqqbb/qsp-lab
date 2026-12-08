package lab11;

import java.math.BigDecimal;
import java.sql.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;
import static lab11.Db.*;

/** One ordinary synchronous business method, direct owner calls, one outer commit. */
public final class TradingEnd {
    public static final class ResultUnknown extends Exception {
        public ResultUnknown(String operation,SQLException cause) {
            super("COMMIT result unknown; retain original operation " + operation,cause);
        }
    }
    // Existing program-wide short gate represented locally; not an OS/H closure proof.
    public static final ReentrantLock REAL_GATE = new ReentrantLock(true);
    public record Price(BigDecimal value,long observedUs,long knownUs,boolean quality) {
        boolean valid(long at) {
            return value != null && value.signum()>0 && quality && observedUs<=knownUs && knownUs<=at
                    && at-observedUs>=0 && at-observedUs<3_000_000;
        }
    }
    public record Prepared(String scope, Portfolio.Basis portfolio, Map<String,String> active, Map<String,String> strategy,
            Account.Basis account,List<Map<String,String>> requests,List<Map<String,String>> cancels,
            boolean priceKnown) {
        String contents() {
            // Full content, not only a digest. Immutable RR rows; no persistent preview table.
            return json(List.of(scope,portfolio.cycle(),portfolio.assets(),portfolio.sources(),
                    portfolio.reservations(),portfolio.shares(),portfolio.applied(),portfolio.impacts(),
                    active,strategy,account.head(),account.observations(),requests,cancels,priceKnown));
        }
        String confirmation() {
            // Store the complete user-confirmed effect and evidence identities, not a second
            // permanent copy of the RR shares/application ledger used by the internal check.
            return json(Map.of("portfolio",Portfolio.confirmationSummary(portfolio),"active",active,
                    "strategyClosure",strategy,"accountHead",account.head(),
                    "accountObservationRefs",account.observations().stream().map(r->r.get("id")).toList(),
                    "orders",requests,"cancels",cancels,"priceKnown",priceKnown,
                    "effect","all remaining assets and responsibilities leave old management; no exchange action"));
        }
    }
    /** This internal command is created after the existing authenticated confirmation boundary.
     * HTTP/session/CSRF and signed preview transport are intentionally not implemented here. */
    public record Command(String operation,String scope,String entry,String session,long expiresUs,
                          Prepared confirmed) {
        String contents() { return json(List.of("END_FINALIZE",operation,scope,entry,session,expiresUs,
                confirmed.confirmation())); }
    }
    @FunctionalInterface public interface Checkpoint { void at(String stage,Connection c) throws Exception; }
    private final LongSupplier clock;
    private final Checkpoint checkpoint;
    public TradingEnd() { this(TradingEnd::utcMicros,(s,c)->{}); }
    public TradingEnd(LongSupplier clock,Checkpoint checkpoint) { this.clock=clock; this.checkpoint=checkpoint; }
    public static long utcMicros() {
        Instant t=Instant.now(); return Math.addExact(Math.multiplyExact(t.getEpochSecond(),1_000_000),t.getNano()/1000);
    }
    private static List<Map<String,String>> requests(Connection c,String scope) throws Exception {
        return rows(c,"SELECT * FROM t_request WHERE scope=? ORDER BY id",scope);
    }
    private static List<Map<String,String>> cancels(Connection c,String scope) throws Exception {
        return rows(c,"SELECT x.* FROM t_cancel x JOIN t_request r ON r.id=x.target WHERE r.scope=? ORDER BY x.id",scope);
    }
    private Prepared read(Connection c,String scope,Price price,long now) throws Exception {
        var p=Portfolio.read(c,scope);
        boolean needsPrice=p.shares().stream().anyMatch(r->r.get("qty")==null ||
                new BigDecimal(r.get("qty")).signum()!=0);
        return new Prepared(scope,p,Portfolio.readActive(c,scope),Strategy.read(c,scope),Account.read(c,p.cycle().get("account")),
                requests(c,scope),cancels(c,scope),needsPrice && price!=null && price.valid(now));
    }
    public Prepared preview(String scope,Price price) throws Exception {
        try (Connection c=Db.open()) {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); c.setReadOnly(true);
            Prepared b=read(c,scope,price,clock.getAsLong()); c.commit(); return b;
        }
    }
    private static void lockTrading(Connection c,String scope) throws Exception {
        // All candidate writers take REAL_GATE and the scope row before membership changes;
        // this protects missing legacy keys too, with UNIQUE as a second line of defence.
        rows(c,"SELECT id FROM t_request WHERE scope=? ORDER BY id FOR UPDATE NOWAIT",scope);
        rows(c,"SELECT x.id FROM t_cancel x JOIN t_request r ON r.id=x.target WHERE r.scope=? " +
                "ORDER BY x.id FOR UPDATE OF x NOWAIT",scope);
        rows(c,"SELECT l.id FROM t_legacy l JOIN t_request r ON r.id=l.request_id WHERE r.scope=? " +
                "ORDER BY l.id FOR UPDATE OF l NOWAIT",scope);
    }
    private static List<Map<String,String>> legacyPlan(Prepared b) {
        var needed=b.requests.stream().filter(r->"t".equals(r.get("unresolved"))).toList();
        var required=needed.stream().map(r->r.get("id")).collect(java.util.stream.Collectors.toSet());
        var protectedRequests=b.portfolio.reservations().stream().map(r->r.get("request_id"))
                .collect(java.util.stream.Collectors.toSet());
        require(required.equals(protectedRequests),"Unproved request/reservation mapping");
        // No-reservation external liabilities need a separate P impact mapping; this slice
        // refuses that unimplemented branch rather than inventing a reservation.
        for (var r: needed) require("t".equals(r.get("possible_send")),"Unresolved local pre-send work");
        return needed;
    }
    private String original(Connection c,Command command) throws Exception {
        var op=rows(c,"SELECT result::text, command=?::jsonb AS same FROM t_operation WHERE id=?",
                command.contents(),command.operation);
        if (op.isEmpty()) return null;
        require("t".equals(op.getFirst().get("same")),"Same operation, different complete command");
        var proof=rows(c,"SELECT p.scope FROM p_cycle p JOIN s_runtime s ON s.scope=p.scope " +
                "WHERE p.scope=? AND p.state='ENDED' AND p.final_op=? AND s.phase='ENDED' " +
                "AND s.final_op=p.final_op AND s.ended_us=p.ended_us",command.scope,command.operation);
        require(proof.size()==1,"Original atomic result not proved");
        // Receipt is immutable original evidence; current public quantities/legacy progress
        // and later snapshot availability do not redefine the original operation.
        return op.getFirst().get("result");
    }
    public String finish(Command command,Price currentPrice) throws Exception {
        REAL_GATE.lock();
        try (Connection c=Db.open()) {
            try {
                // Lock empty operation identity, then use a NEW RC statement for receipt read.
                require("t".equals(one(c,"SELECT pg_try_advisory_xact_lock(hashtextextended(?,11)) AS held",
                        command.operation).get("held")),"Original operation busy; result unknown");
                String prior=original(c,command);
                if (prior!=null) { c.commit(); return prior; }
                require(command.scope.equals(command.confirmed.scope),"Wrong confirmed scope");
                Portfolio.lockScope(c,command.scope);
                Strategy.lock(c,command.scope);
                Account.lock(c,command.confirmed.portfolio.cycle().get("account"));
                lockTrading(c,command.scope);
                Portfolio.lockCapital(c,command.scope);
                long cutoff=clock.getAsLong();
                Prepared current=read(c,command.scope,currentPrice,cutoff);
                require(current.contents().equals(command.confirmed.contents()),"Material change: preview again");
                var cycle=current.portfolio.cycle();
                require("ENDING".equals(cycle.get("state")),"Already ended or not ENDING");
                require(command.entry.equals(cycle.get("entry_op")),"Wrong original END_ENTRY");
                require(!command.session.isBlank() && cutoff<command.expiresUs,"Confirmation expired or absent");
                require(Long.parseLong(cycle.get("created_us"))<=Long.parseLong(cycle.get("entered_us"))
                        && Long.parseLong(cycle.get("entered_us"))<=cutoff,"Unproved clock ordering");
                if(cycle.get("started_us")!=null) require(Long.parseLong(cycle.get("created_us"))<=
                        Long.parseLong(cycle.get("started_us")) && Long.parseLong(cycle.get("started_us"))<=
                        Long.parseLong(cycle.get("entered_us")),"Invalid start time");
                Account.check(current.account); Strategy.check(current.strategy);
                var legacy=legacyPlan(current);
                Strategy.finish(c,command.scope,command.operation,cutoff);
                checkpoint.at("after_strategy",c);
                String snapshot=Portfolio.commitEnd(c,current.portfolio,command.operation,cutoff,
                        current.priceKnown?currentPrice.value:null,current.requests,current.account.observations(),
                        current.priceKnown?Map.of("source","synthetic local price fixture",
                                "observedUs",Long.toString(currentPrice.observedUs),
                                "knownUs",Long.toString(currentPrice.knownUs),"quality","verified in fixture",
                                "cutoffUs",Long.toString(cutoff)):Map.of());
                checkpoint.at("after_portfolio",c);
                var mappings=new ArrayList<Map<String,String>>();
                for(var request:legacy) {
                    var reservation=current.portfolio.reservations().stream().filter(r->r.get("request_id")
                            .equals(request.get("id"))).findFirst().orElseThrow();
                    String id="legacy:"+request.get("id");
                    execute(c,"INSERT INTO t_legacy VALUES (?,?,?,?,?)",id,request.get("id"),
                            reservation.get("id"),command.operation,cutoff);
                    mappings.add(Map.of("legacy",id,"request",request.get("id"),"reservation",reservation.get("id")));
                }
                checkpoint.at("after_legacy",c);
                String result=json(Map.of("scope",command.scope,"operation",command.operation,"entry",command.entry,
                        "endedUs",cutoff,"snapshotId",snapshot,"strategyGeneration",Long.parseLong(current.strategy.get("generation"))+1,
                        "handover","PUBLIC","legacy",mappings,"activeReleased",true));
                execute(c,"INSERT INTO t_operation VALUES (?,?,?::jsonb,?::jsonb)",command.operation,
                        command.scope,command.contents(),result);
                checkpoint.at("before_commit",c);
                String canonicalResult=one(c,"SELECT result::text FROM t_operation WHERE id=?",command.operation).get("result");
                try { c.commit(); } catch(SQLException unknown) { throw new ResultUnknown(command.operation,unknown); }
                // No in-memory authority to publish in this DB-only slice. A COMMIT exception
                // must be treated as UNKNOWN by an adapter; this method never retries it.
                return canonicalResult;
            } catch(Exception e) { try { c.rollback(); } catch(SQLException ignored) {} throw e; }
        } finally { REAL_GATE.unlock(); }
    }
    /** Synthetic late fact seam: enrich the same request/legacy identity, no new todo. */
    public static void attachOrderId(String request,String order) throws Exception {
        REAL_GATE.lock();
        try(Connection c=Db.open()) {
            String scope=one(c,"SELECT scope FROM t_request WHERE id=?",request).get("scope");
            Portfolio.lockScope(c,scope); Strategy.lock(c,scope); lockTrading(c,scope);
            require(execute(c,"UPDATE t_request SET order_id=? WHERE id=? AND (order_id IS NULL OR order_id=?)",
                    order,request,order)==1,"Conflicting alias"); c.commit();
        } finally { REAL_GATE.unlock(); }
    }
}
