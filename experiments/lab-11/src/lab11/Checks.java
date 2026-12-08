package lab11;

import java.math.BigDecimal;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static lab11.Db.*;

/** Independent, hand-calculated business expectations for the bounded synthetic slice. */
public final class Checks {
    private static final long NOW=10_000_000;
    private static String fixture;
    private static int cases;
    @FunctionalInterface interface Work { void run() throws Exception; }
    private static TradingEnd service() { return new TradingEnd(()->NOW,(s,c)->{}); }
    private static TradingEnd.Price price(String p) {
        return new TradingEnd.Price(new BigDecimal(p),NOW-1000,NOW-500,true);
    }
    private static TradingEnd.Command command(TradingEnd s,String op,TradingEnd.Price p) throws Exception {
        return new TradingEnd.Command(op,"old","entry-old","synthetic-confirmed-session",NOW+10_000_000,
                s.preview("old",p));
    }
    private static void reset() throws Exception {
        try(Connection c=Db.open(); Statement st=c.createStatement()) {
            st.execute("TRUNCATE t_operation,t_legacy,p_snapshot,p_applied,p_share,p_impact,p_reservation,"+
                    "p_source,p_asset,t_cancel,t_request,a_observation,a_head,s_runtime,p_active,p_cycle");
            st.execute(fixture); c.commit();
        }
    }
    private static void change(String sql) throws Exception {
        try(Connection c=Db.open()) { execute(c,sql); c.commit(); }
    }
    private static String value(String sql) throws Exception {
        try(Connection c=Db.open()) { return one(c,sql).get("v"); }
    }
    private static String frozen(String path) throws Exception {
        try(Connection c=Db.open()) {
            return one(c,"SELECT body #>> string_to_array(?,'.') AS v FROM p_snapshot WHERE scope='old'",path).get("v");
        }
    }
    private static void equal(Object expected,Object actual,String why) {
        if(!Objects.equals(expected,actual)) throw new AssertionError(why+": expected="+expected+", actual="+actual);
    }
    private static void decimal(String expected,String actual,String why) {
        if(actual==null || new BigDecimal(expected).compareTo(new BigDecimal(actual))!=0)
            throw new AssertionError(why+": expected="+expected+", actual="+actual);
    }
    private static void rejected(String reason,Work action) throws Exception {
        try { action.run(); }
        catch(IllegalStateException | SQLException e) {
            if(!e.getMessage().contains(reason)) throw new AssertionError("Unexpected rejection: "+e.getMessage(),e);
            return;
        }
        throw new AssertionError("Expected rejection containing: "+reason);
    }
    private static void run(String name,Work body) throws Exception {
        reset(); body.run(); cases++; System.out.println("PASS "+name);
    }
    private static void endingIntact() throws Exception {
        equal("ENDING",value("SELECT state AS v FROM p_cycle WHERE scope='old'"),"lifecycle");
        equal("ENDING",value("SELECT phase AS v FROM s_runtime WHERE scope='old'"),"strategy");
        equal("old",value("SELECT owner AS v FROM p_active"),"active ownership");
        equal("0",value("SELECT count(*) AS v FROM p_snapshot"),"no orphan snapshot");
        equal("0",value("SELECT count(*) AS v FROM t_legacy"),"no orphan legacy");
        equal("0",value("SELECT count(*) AS v FROM t_operation"),"no orphan receipt");
        equal("old",value("SELECT owner AS v FROM p_asset WHERE id='old-cash'"),"asset owner");
        equal("f",value("SELECT fixed_set AS v FROM p_reservation WHERE id='reserve-buy'"),"unmoved reserve");
    }
    private static BigDecimal late(long revision,String target,long expectedCycleRevision) throws Exception {
        TradingEnd.REAL_GATE.lock();
        try(Connection c=Db.open()) {
            BigDecimal delta=Portfolio.applyTarget(c,"fill-buy:USDT",revision,new BigDecimal(target),expectedCycleRevision);
            c.commit(); return delta;
        } finally { TradingEnd.REAL_GATE.unlock(); }
    }
    public static void main(String[] args) throws Exception {
        fixture=Files.readString(Path.of(args[0]));
        run("atomic handover preserves original objects and explicit unknowns",()->{
            var s=service(); var p=price("110"); var cmd=command(s,"end-main",p);
            endingIntact(); // Preview is read-only.
            s.finish(cmd,p);
            decimal("1700",value("SELECT sum(qty) AS v FROM p_asset WHERE owner='PUBLIC' AND asset='USDT'"),"public cash");
            decimal("300",value("SELECT qty AS v FROM p_asset WHERE id='other-cash'"),"unrelated run");
            decimal("4",value("SELECT qty AS v FROM p_asset WHERE id='public-bnb'"),"BNB not transferred");
            equal("5",value("SELECT count(*) AS v FROM p_asset"),"asset rows reused");
            equal("f",value("SELECT position('share-1' in command::text)>0 AS v FROM t_operation"),
                    "canonical command does not archive the RR share detail");
            equal("3",value("SELECT count(*) AS v FROM t_legacy"),"one legacy per original responsibility");
            equal("1",value("SELECT count(*) AS v FROM t_legacy WHERE request_id='buy'"),"two cancels share one target");
            equal("3",value("SELECT count(*) AS v FROM p_reservation"),"no second reservation");
            decimal("300",value("SELECT fixed AS v FROM p_reservation WHERE id='reserve-buy'"),"500 minus consumed 200");
            equal(null,value("SELECT fixed AS v FROM p_reservation WHERE id='reserve-unknown'"),"unknown not zero");
            equal("t",value("SELECT fixed_set AS v FROM p_reservation WHERE id='reserve-unknown'"),"unknown is nevertheless handed over");
            equal("PUBLIC",value("SELECT owner AS v FROM p_impact WHERE id='fee-gap'"),"unresolved fee retained");
            equal("NEW_ONLY",value("SELECT eligibility AS v FROM p_source WHERE id='prior-profit'"),"earlier public profit follows same origin");
            equal("NEW_ONLY",value("SELECT eligibility AS v FROM p_source WHERE id='profit'"),"remaining profit restricted to new cycle");
            equal("ACTIVE_OR_NEW",value("SELECT eligibility AS v FROM p_source WHERE id='principal'"),"principal source category retained");
            equal("BLOCKED",value("SELECT eligibility AS v FROM p_source WHERE id='unknown-source'"),"unclassified source remains blocked");
            equal("BLOCKED_ACTIVE_PROFIT",value("SELECT eligibility AS v FROM p_source WHERE id='other-profit'"),"other origin unaffected");
            decimal("-200",value("SELECT target AS v FROM p_applied"),"original applied base not reset");
            equal("1",frozen("remaining.logicalBuyCount"),"shares are not buy count");
            decimal("2",frozen("remaining.quantity.value"),"remaining Q");
            decimal("160",frozen("remaining.cashCost.value"),"cash cost");
            decimal("180",frozen("remaining.economicCost.value"),"economic cost");
            decimal("220",frozen("valuation.marketValue"),"2 times 110");
            decimal("40",frozen("valuation.unrealized"),"220 minus 180, no future fee");
            decimal("1200",frozen("nav.equityKnownSubtotal"),"1000 plus 220 minus 20, no reservation deduction");
            equal("UNKNOWN_CURRENT_KEEP_TRUSTED_ANCHORS",frozen("nav.status"),"real fee gap prevents complete NAV");
            equal("1",frozen("outstanding.unknownRequests"),"no fabricated order id");
            equal(null,value("SELECT owner AS v FROM p_active"),"active eligibility released");
            decimal("115",value("SELECT historical_h AS v FROM s_runtime"),"history preserved");
            System.out.println("OBSERVED publicUSDT=1700 otherUSDT=300 publicBNB=4 fixedBuy=300 unknownFixed=NULL legacy=3");
        });
        run("complete local economic example freezes before handover",()->{
            change("DELETE FROM p_impact");
            var s=service();var p=price("110");s.finish(command(s,"end-known",p),p);
            equal("KNOWN",frozen("nav.status"),"complete finite fixture");
            decimal("1200",frozen("nav.equity"),"pre-handover equity");
            equal("6",frozen("nav.value.numerator"),"NAV numerator"); equal("5",frozen("nav.value.denominator"),"NAV denominator");
            equal("3",frozen("nav.high.numerator"),"peak numerator"); equal("2",frozen("nav.high.denominator"),"peak denominator");
            equal("1",frozen("nav.maxDrawdown.numerator"),"max drawdown numerator");
            equal("5",frozen("nav.maxDrawdown.denominator"),"max drawdown denominator");
            equal("8000000",frozen("time.durationUs"),"elapsed time includes all pauses");
            rejected("Frozen snapshot cannot be updated",()->change("UPDATE p_snapshot SET body='{}'::jsonb"));
            System.out.println("OBSERVED E=1200 NAV=6/5 peak=3/2 maximumDrawdown=1/5 valuation=220 unrealized=40");
        });
        for(String stage:List.of("after_portfolio","after_legacy","before_commit")) {
            run("rollback at "+stage+" has no externally visible partial end",()->{
                AtomicBoolean hit=new AtomicBoolean();
                var s=new TradingEnd(()->NOW,(at,c)->{
                    if(stage.equals(at)) {
                        equal("ENDED",one(c,"SELECT state AS v FROM p_cycle WHERE scope='old'").get("v"),"writer has tentative effect");
                        endingIntact(); // Separate real PG connection, while writer's transaction is open.
                        hit.set(true); throw new IllegalStateException("injected "+stage);
                    }
                });
                var p=price("110"); var cmd=command(s,"end-fail",p);
                rejected("injected "+stage,()->s.finish(cmd,p));
                equal(true,hit.get(),"injection reached actual writes"); endingIntact();
            });
        }
        run("original result survives retries, later owner, and missing snapshot detail",()->{
            var s=service();var p=price("110");var cmd=command(s,"end-repeat",p);
            String original=s.finish(cmd,p);
            var expiredReader=new TradingEnd(()->NOW+99_000_000,(at,c)->{});
            equal(original,expiredReader.finish(cmd,null),"reliable result precedes expiry/current state");
            var changed=new TradingEnd.Command(cmd.operation(),cmd.scope(),cmd.entry(),"different-session",cmd.expiresUs(),cmd.confirmed());
            rejected("different complete command",()->s.finish(changed,p));
            change("UPDATE p_active SET owner='new-same-symbol',generation=generation+1");
            equal(original,s.finish(cmd,p),"old original result after new owner");
            equal("new-same-symbol",value("SELECT owner AS v FROM p_active"),"new owner not released");
            var other=new TradingEnd.Command("another-final",cmd.scope(),cmd.entry(),cmd.session(),cmd.expiresUs(),cmd.confirmed());
            rejected("Material change",()->s.finish(other,p));
            change("DELETE FROM p_snapshot"); // Simulate detail already unavailable; not a cleanup implementation.
            equal(original,s.finish(cmd,p),"original result remains authoritative");
            equal("0",value("SELECT count(*) AS v FROM p_snapshot"),"no replacement snapshot");
            equal("1",value("SELECT count(*) AS v FROM t_operation"),"no second result");
        });
        run("late root uses current public owner and preserved applied base",()->{
            var s=service();var p=price("110");s.finish(command(s,"end-late",p),p);
            String summary=value("SELECT body::text AS v FROM p_snapshot");
            rejected("Stale economic preparation",()->late(2,"-220",7));
            decimal("0",late(1,"-200",8).toPlainString(),"repeat original target");
            decimal("-20",late(2,"-220",8).toPlainString(),"only successor difference");
            decimal("0",late(1,"-200",8).toPlainString(),"ancestor cannot undo successor");
            decimal("1680",value("SELECT sum(qty) AS v FROM p_asset WHERE owner='PUBLIC' AND asset='USDT'"),"public delta only");
            decimal("300",value("SELECT fixed AS v FROM p_reservation WHERE id='reserve-buy'"),"fixed does not follow late consumption");
            decimal("800",value("SELECT cash_capital AS v FROM p_cycle WHERE scope='old'"),"no old investment recomputation");
            equal(summary,value("SELECT body::text AS v FROM p_snapshot"),"frozen summary unchanged");
            try(Connection c=Db.open()) {
                equal(false,Strategy.oldCallback(c,"old",9),"old callback fenced"); c.commit();
            }
            TradingEnd.attachOrderId("unknown","order-late");
            equal("legacy:unknown",value("SELECT id AS v FROM t_legacy WHERE request_id='unknown'"),"same legacy on alias arrival");
            equal("3",value("SELECT count(*) AS v FROM t_legacy"),"no duplicate alias todo");
            rejected("Conflicting alias",()->TradingEnd.attachOrderId("unknown","other-order"));
            System.out.println("OBSERVED lateTargets=-200,-220 deltas=0,-20 publicUSDT=1680 fixedBuy=300 frozen=unchanged");
        });
        run("negative control: discarding the applied base repeats an old deduction",()->{
            var s=service();var p=price("110");s.finish(command(s,"end-negative-control",p),p);
            TradingEnd.REAL_GATE.lock();
            try(Connection c=Db.open()) {
                // Deliberately wrong simplification: move responsibility but forget its applied base.
                execute(c,"UPDATE p_applied SET target=0 WHERE root='fill-buy:USDT'");
                Portfolio.applyTarget(c,"fill-buy:USDT",2,new BigDecimal("-200"),8);
                String observed=one(c,"SELECT sum(qty) AS v FROM p_asset WHERE owner='PUBLIC' AND asset='USDT'").get("v");
                boolean caught=false;
                try { decimal("1700",observed,"old effect must not be deducted twice"); }
                catch(AssertionError expected) { caught=true; }
                equal(true,caught,"independent conservation oracle rejects bad simplification");
                decimal("1500",observed,"actual duplicate deduction in negative control");
                c.rollback();
                System.out.println("NEGATIVE_CONTROL caught expectedPublicUSDT=1700 observed=1500 after applied-base reset; rolled back");
            } finally { TradingEnd.REAL_GATE.unlock(); }
            decimal("1700",value("SELECT sum(qty) AS v FROM p_asset WHERE owner='PUBLIC' AND asset='USDT'"),"negative control rolled back");
            decimal("-200",value("SELECT target AS v FROM p_applied"),"original base restored");
        });
        for(String edit:List.of("UPDATE a_head SET local_complete=false","UPDATE s_runtime SET closure_evidence=NULL")) {
            run("unproved local precondition blocks end: "+edit,()->{
                change(edit); var s=service();var p=price("110");var cmd=command(s,"end-local-gap",p);
                rejected(edit.contains("a_head")?"membership unproved":"closure unproved",()->s.finish(cmd,p)); endingIntact();
            });
        }
        for(String edit:List.of("UPDATE p_asset SET qty=999 WHERE id='old-cash'",
                "INSERT INTO t_cancel VALUES ('new-cancel','buy','UNKNOWN')",
                "INSERT INTO t_request SELECT 'new-request',scope,account,symbol,'new-client',NULL,side,status,possible_send,unresolved,requested,filled,fact_evidence FROM t_request WHERE id='unknown'")) {
            run("changed full confirmation basis requires another preview",()->{
                var s=service();var p=price("110");var cmd=command(s,"end-stale",p); change(edit);
                rejected("Material change",()->s.finish(cmd,p)); endingIntact();
            });
        }
        run("legal dynamic price changes preserve confirmed completeness",()->{
            var s=service();var cmd=command(s,"end-price",price("110"));s.finish(cmd,price("111"));
            decimal("222",frozen("valuation.marketValue"),"final valid price used");
        });
        run("price expiry changes known to unknown and requires confirmation",()->{
            var s=service();var cmd=command(s,"end-price-expired",price("110"));
            var expired=new TradingEnd.Price(new BigDecimal("110"),NOW-3_000_000,NOW-2_999_000,true);
            rejected("Material change",()->s.finish(cmd,expired)); endingIntact();
        });
        run("proved zero quantity does not depend on irrelevant price expiry",()->{
            change("UPDATE p_share SET qty=0,cash_cost=0,economic_cost=0");
            change("UPDATE p_asset SET qty=0 WHERE id='old-base'");
            var s=service();var cmd=command(s,"end-zero",price("110"));
            var expired=new TradingEnd.Price(new BigDecimal("110"),NOW-3_000_000,NOW-2_999_000,true);
            s.finish(cmd,expired);
            decimal("0",frozen("valuation.marketValue"),"zero quantity proves zero market value");
        });
        run("confirmed missing price is represented as unknown",()->{
            var s=service();s.finish(command(s,"end-no-price",null),null);
            equal(null,frozen("valuation.marketValue"),"no invented price/value");
            decimal("2",frozen("remaining.quantity.value"),"known base still transferred");
        });
        run("not-started has no invented duration or performance",()->{
            change("UPDATE p_cycle SET started_us=NULL");
            var s=service();var p=price("110");s.finish(command(s,"end-not-started",p),p);
            equal("NOT_APPLICABLE",frozen("time.durationStatus"),"no duration");
            equal(null,frozen("time.durationUs"),"null rather than zero");
            equal("NOT_APPLICABLE_NOT_STARTED",frozen("nav.status"),"no performance");
        });
        run("backward cutoff cannot fabricate elapsed time",()->{
            var s=new TradingEnd(()->2_500_000,(at,c)->{});var cmd=command(s,"end-clock",null);
            rejected("clock ordering",()->s.finish(cmd,null)); endingIntact();
        });
        System.out.println("RESULT PASS; "+cases+" bounded scenario groups; no network trading client; injected failures are ordinary rollback, not COMMIT-unknown proof");
    }
}
