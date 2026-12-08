package lab13;

import java.util.*;
import static lab13.Domain.*;

/** Hand-calculated synthetic contract examples; no order, database or solver implementation. */
public final class Checks {
    private static final Id ID = new Id(Purpose.REAL,"run-13","SYNTH/USDT","share-1",
            "buy-1","buy-config-1","sell-config-1",7);
    private static final long NOW = 10_000_000L; // Microseconds; REAL price below three seconds old.
    private static final Context CONTEXT = new Context("round-13",NOW,NOW,NOW+1_000_000L,3,9,4);
    private static int groups;

    public static void main(String[] args) {
        profitThresholdsAndTracking();
        stopPlanAndRetainedTrigger();
        priorityKeepsObservation();
        replacementKeepsOriginalResponsibility();
        frozenTrackingAndNewStage();
        independentGatesAndFixedBoundary();
        System.out.println("LAB-13 pure calculation checks: "+groups+" business groups passed");
        System.out.println("Scope: synthetic fixed inputs and proposed state only; no database, submission or real Portfolio solver.");
    }

    private static Rational r(String value) { return Rational.of(value); }
    private static Evidence evidence(String source,String... entries) {
        if(entries.length%2!=0) throw new AssertionError("Evidence must be key/value pairs");
        Map<String,String> values=new LinkedHashMap<>();
        for(int i=0;i<entries.length;i+=2) values.put(entries[i],entries[i+1]);
        return new Evidence(source,values,List.of());
    }
    private static Proof proof(Truth value,String source,String... entries) {
        return new Proof(value,evidence(source,entries));
    }
    private static Proof yes(String source,String... entries) { return proof(Truth.TRUE,source,entries); }
    private static Proof no(String source,String... entries) { return proof(Truth.FALSE,source,entries); }
    private static Proof unknown(String source,String reason) {
        return new Proof(Truth.UNKNOWN,new Evidence(source,Map.of(),List.of(reason)));
    }
    private static Economy economy(String budget,String cost,String quantity) {
        return economy(budget,cost,quantity,"0");
    }
    private static Economy economy(String budget,String cost,String quantity,String feeRate) {
        return new Economy(ID,"pf-13",r(budget),r(cost),r(quantity),r(quantity),r("100"),
                yes("PF.economics","budget",budget,"cost",cost,"remainingQuantity",quantity,"revision","pf-13"),
                evidence("PF.fixed-economic-input","budget",budget,"cost",cost,"quantity",quantity,
                        "buyVwap","100","feeRate",feeRate,"revision","pf-13"));
    }
    private static Gates gates() {
        return new Gates(
                yes("Trading.observe","runState","RUNNING","controlRevision","9"),
                yes("Trading.autoSell","sellEnabled","true","bindingRevision","7"),
                yes("Trading.stateUpdate","executionEpoch","3","applicationRevision","4"),
                yes("Account.profitExecution","bid","110","freeBase","10","feePaymentAsset","QUOTE"),
                yes("Account.stopExecution","freeBase","10","feePaymentAsset","QUOTE","tick","0.01"),
                yes("Account.takeoverExecution","replacementControlRevision","9","availableAfterOwnRelease","10"),
                no("Trading.manualLock","locked","false"),Set.of());
    }
    private static Responsibility none() {
        return new Responsibility(yes("Trading.sellResponsibility","share","share-1","unresolvedCount","0"),
                ID,ResponsibilityKind.NONE,ResponsibilityPhase.NONE,null,null,null,
                yes("Trading.responsibilityClosed","unresolvedCount","0"),null,
                evidence("Trading.responsibility-scan","share","share-1","unresolvedCount","0"));
    }
    private static Price price(String value) {
        return new Price(ID,PriceUse.CURRENT_TRADE,r(value),NOW-500_000L,NOW-400_000L,NOW+1_000_000L,
                yes("Market.policy","source","synthetic-public-trade","ageMicros","500000"),
                evidence("Market.actual-trade","price",value,"businessAt",Long.toString(NOW-500_000L),"knownAt",Long.toString(NOW-400_000L)));
    }
    private static Fixed fixed(String reference,String profit) { return fixed(economy("1000","1000","10"),reference,profit); }
    private static Fixed stopFixed(String reference,String profit) {
        return fixed(economy("1000","1000","10","0.001"),reference,profit);
    }
    private static Fixed fixed(Economy economic,String reference,String profit) {
        return new Fixed(ID,CONTEXT,economic,
                new Observation(price(reference),r(profit),economic.revision(),
                        yes("PF.profitAtReference","profit",profit,"reference",reference,"economicRevision",economic.revision()),
                        evidence("PF.hand-calculated-quote","profit",profit,"reference",reference)),gates(),none());
    }
    private static Fixed withGates(Fixed f,Gates g) {
        return new Fixed(f.id(),f.context(),f.economy(),f.observation(),g,f.responsibility());
    }
    private static Fixed withResponsibility(Fixed f,Responsibility responsibility) {
        return new Fixed(f.id(),f.context(),f.economy(),f.observation(),f.gates(),responsibility);
    }
    private static Fixed withPrice(Fixed f,Price price) {
        Observation old=f.observation();
        return new Fixed(f.id(),f.context(),f.economy(),
                new Observation(price,old.profit(),old.economicRevision(),old.profitProof(),old.actual()),f.gates(),f.responsibility());
    }
    private static Fixed round(Fixed f,int round) {
        Context c=new Context("round-13-"+round,NOW+round*10_000L,NOW+round*10_000L,
                NOW+1_000_000L+round*10_000L,3,9,4);
        return new Fixed(f.id(),c,f.economy(),f.observation(),f.gates(),f.responsibility());
    }
    private static TakeProfit.TrailingTarget trailing() {
        return new TakeProfit.TrailingTarget(Unit.USDT,r("20"),r("5"),
                new TakeProfit.Drawdown(TakeProfit.DrawdownKind.AMOUNT,r("10")));
    }
    private static TakeProfit.Tracking tracking(Rational peak) {
        return tracking(peak,false);
    }
    private static TakeProfit.Tracking tracking(Rational peak,boolean feePaid) {
        TakeProfit.Mark old=null;
        if(peak!=null) {
            // These are two independent, declared historical quotes for H35, not a quote solver.
            Rational oldPrice=feePaid?r("103500").divide(r("999")):r("103.5");
            Context oldRound=new Context("historical-peak",NOW-1_000_000L,NOW-1_000_000L,NOW,3,9,4);
            Price oldTrade=new Price(ID,PriceUse.CURRENT_TRADE,oldPrice,NOW-1_500_000L,NOW-1_400_000L,NOW,
                    yes("Market.historicalPolicy","ageMicros","500000"),
                    evidence("Market.historicalTrade","price",oldPrice.toString(),"knownAt",Long.toString(NOW-1_400_000L)));
            Economy oldEconomy=economy("1000","1000","10",feePaid?"0.001":"0");
            Observation oldQuote=new Observation(oldTrade,peak,"pf-13",
                    yes("PF.historicalProfit","profit","35","quantity","10","cost","1000","feeRate",feePaid?"0.001":"0"),
                    evidence("PF.hand-calculated-historical-quote","profit","35","reference",oldPrice.toString()));
            old=new TakeProfit.Mark(oldRound,oldEconomy,oldQuote);
        }
        return new TakeProfit.Tracking(ID,"epoch-original",4,"pf-13","stage-origin",NOW-2_000_000L,
                peak==null?Truth.FALSE:Truth.TRUE,peak,old,old,old,
                yes("Strategy.tracking","epoch","epoch-original","revision","4","basis","pf-13"));
    }
    private static TakeProfit.Input profitInput(TakeProfit.Config config,TakeProfit.Tracking tracking) {
        return new TakeProfit.Input(config,tracking,tracking==null?null:keep(tracking),
                yes("Trading.profitBinding","sellRef","sell-config-1","bindingRevision","7"));
    }
    private static TakeProfit.Change keep(TakeProfit.Tracking tracking) {
        return new TakeProfit.Change(tracking.epoch(),tracking.revision(),tracking.basisRef(),"pf-13",
                no("PF.profitDefinitionChange","oldBasis",tracking.basisRef(),"newBasis","pf-13",
                        "remainingQuantity","10","cashCost","1000","feeInterpretation","unchanged"),
                unknown("Trading.settlement","No settlement requested for unchanged definition"),
                no("PF.fullyExited","remainingQuantity","10"),
                evidence("PF.same-profit-definition","quantity","10","cost","1000","substantiveChange","false"));
    }
    private static StopLoss.Config stopConfig() { return new StopLoss.Config(true,Unit.USDT,r("20")); }
    private static StopLoss.Input stopInput(StopLoss.State state) {
        return new StopLoss.Input(stopConfig(),state,
                yes("PF.planApplicability","economicRevision","pf-13","materialChange","false","feeRate","0.001"),
                yes("Trading.triggerApplicability","controlRevision","9","bindingRevision","7","executionEpoch","3"));
    }
    private static StopLoss.Input stopDisabled() {
        return new StopLoss.Input(new StopLoss.Config(false,Unit.USDT,r("20")),StopLoss.State.empty(),
                yes("PF.noPriorPlan","count","0"),yes("Trading.noPriorTrigger","count","0"));
    }
    private static StopLoss.State established(boolean triggered) {
        Fixed atCross=round(stopFixed("98.10","-19.981"),-10);
        PortfolioFixture solver=stopSolver();
        StopLoss.Plan p=new StopLoss.Plan("plan-original",ID,"pf-13",r("98.10"),r("20"),
                atCross.economy(),stopConfig(),solver.answer);
        StopLoss.Trigger t=triggered?new StopLoss.Trigger("trigger-original",p.id(),ID,atCross.context(),
                atCross.observation(),evidence("Trading.trigger-authorization","R","98.10","S","98.10",
                        "W","100","sellEnabled","true","controlRevision","9")):null;
        return new StopLoss.State(true,p,true,t,triggered);
    }

    private static void profitThresholdsAndTracking() {
        TakeProfit.FixedTarget config=new TakeProfit.FixedTarget(Unit.USDT,r("10"));
        Economy e=economy("1000","1003","10");
        TakeProfit.Result below=TakeProfit.evaluate(fixed(e,"101.3029","10.029"),profitInput(config,null));
        eq(r("10.03"),below.target(),"Fixed amount scales by current cost/original budget exactly");
        eq(Truth.FALSE,below.condition(),"One thousandth below fixed boundary must HOLD");
        TakeProfit.Result exact=TakeProfit.evaluate(fixed(e,"101.303","10.03"),profitInput(config,null));
        eq(Truth.TRUE,exact.condition(),"Exact fixed target is inclusive");
        eq(null,exact.next(),"FIXED has no artificial tracking state");
        eq(Truth.FALSE,TakeProfit.evaluate(fixed(e,"101.3029","10.029"),profitInput(config,null)).condition(),
                "A prior FIXED hit must not latch a later losing condition");

        TakeProfit.Tracking state=tracking(null);
        TakeProfit.Result inactive=TakeProfit.evaluate(round(fixed("101.9","19"),1),profitInput(trailing(),state));
        eq(Truth.FALSE,inactive.next().activated(),"Below A20 remains inactive");
        TakeProfit.Result activated=TakeProfit.evaluate(round(fixed("102","20"),2),profitInput(trailing(),inactive.next()));
        eq(Truth.TRUE,activated.next().activated(),"A20 activates inclusively");
        eq(r("20"),activated.next().peak(),"Activation records P20");
        TakeProfit.Result high=TakeProfit.evaluate(round(fixed("103.5","35"),3),profitInput(trailing(),activated.next()));
        eq(r("35"),high.next().peak(),"Qualified observation raises H to35");
        TakeProfit.Result same=TakeProfit.evaluate(round(fixed("103.5","35"),4),profitInput(trailing(),high.next()));
        eq(high.next().peakObservation(),same.next().peakObservation(),"Equal H does not overwrite peak evidence");
        TakeProfit.Result drawdown=TakeProfit.evaluate(round(fixed("102.5","25"),5),profitInput(trailing(),same.next()));
        eq(Truth.TRUE,drawdown.condition(),"H35 minus D10 hits at P25");
        eq(r("5"),drawdown.target(),"Trailing candidate protects floor5, not drawdown line25");
        TakeProfit.TrailingTarget percent=new TakeProfit.TrailingTarget(Unit.PERCENT,r("2"),r("1"),
                new TakeProfit.Drawdown(TakeProfit.DrawdownKind.RATE,r("20")));
        TakeProfit.Result rate=TakeProfit.evaluate(round(fixed("102.8","28"),6),profitInput(percent,tracking(r("35"))));
        eq(Truth.TRUE,rate.condition(),"H35 minus20 percent hits at28");
        eq(r("10"),rate.target(),"1 percent of cost1000 produces floor10");
        passed("exact FIXED boundary; TRAILING activation, peak evidence and amount/rate drawdown");
    }

    private static void stopPlanAndRetainedTrigger() {
        PortfolioFixture pf=stopSolver();
        StopLoss.Result created=StopLoss.evaluate(stopFixed("98.10","-19.981"),stopInput(StopLoss.State.empty()),pf);
        eq(1,pf.calls,"Absent plan solved exactly once");
        eq(r("98.10"),created.next().plan().s(),"Lowest economically valid stop tick fixed at98.10");
        eq(Truth.TRUE,created.condition(),"R equals S triggers");
        eq(Truth.TRUE,created.priority(),"New valid stop trigger has priority");
        check(created.next().triggerEffective(),"New crossing must retain effective trigger");
        StopLoss.Result rebound=StopLoss.evaluate(stopFixed("105","48.95"),stopInput(established(true)),noSolve());
        eq(r("98.10"),rebound.advice().priceReference(),"Retained trigger uses original S after price rebound");
        eq("trigger-original",rebound.advice().triggerId(),"Rebound does not manufacture another trigger");
        eq(Truth.TRUE,rebound.priority(),"Retained valid trigger does not require crossing again");
        Fixed current=stopFixed("105","48.95");Economy e=current.economy();
        Economy onlyCurrentNeeds=new Economy(ID,e.revision(),null,e.cost(),e.quantity(),e.sellQuantity(),null,e.complete(),
                evidence("PF.current-action-only","cost","1000","quantity","10","budgetAndW","not requested; original plan retains them"));
        Fixed minimumCurrent=new Fixed(ID,CONTEXT,onlyCurrentNeeds,current.observation(),current.gates(),current.responsibility());
        StopLoss.Result noRedundantRequest=StopLoss.evaluate(minimumCurrent,stopInput(established(true)),noSolve());
        eq(r("98.10"),noRedundantRequest.advice().priceReference(),"Applicable plan retains original B/W without requiring redundant current reads");
        Responsibility unread=new Responsibility(unknown("Trading.sellResponsibility","Original responsibility query incomplete"),
                ID,ResponsibilityKind.NONE,ResponsibilityPhase.NONE,null,null,null,
                unknown("Trading.responsibilityClosed","Closure unproved"),null,evidence("Trading.incomplete-projection","share","share-1"));
        StopLoss.Result missingOwner=StopLoss.evaluate(withResponsibility(stopFixed("98.10","-19.981"),unread),
                stopInput(established(false)),noSolve());
        check(!missingOwner.next().triggerEffective(),"Unknown original responsibility is not permission to create a trigger");
        eq(null,missingOwner.next().trigger(),"Missing owner facts cannot manufacture trigger evidence");
        eq(Truth.UNKNOWN,missingOwner.eligibility(),"Missing original responsibility remains unknown");
        PortfolioFixture badStatic=new PortfolioFixture(SolveKind.STOP_PLAN,"-20","100","10","98.10",Truth.FALSE);
        StopLoss.Result restricted=StopLoss.evaluate(stopFixed("98.10","-19.981"),stopInput(StopLoss.State.empty()),badStatic);
        eq(null,restricted.advice(),"Minimum notional990 cannot raise S98.10 to99 or change q");
        eq(1,badStatic.calls,"Static failure cannot search an alternative economic plan");
        passed("lowest stop plan98.10, retained trigger through rebound, static failure without price alteration");
    }

    private static void priorityKeepsObservation() {
        Fixed f=stopFixed("105","48.95");
        SellEngine.Decision d=SellEngine.evaluate(f,profitInput(trailing(),tracking(r("35"),true)),
                stopInput(established(true)),noSolve());
        eq(r("48.95"),d.next().tracking().peak(),"Stop priority must not skip qualified H observation");
        eq(ExitKind.STOP_LOSS,d.proposed().advice().kind(),"One selected EXIT is stop loss");
        eq(r("98.10"),d.proposed().advice().priceReference(),"Original S remains stop reference");
        eq(f,d.fixed(),"Combined Decision retains whole fixed input");
        eq(SellEngine.Outcome.EXIT,d.outcome(),"Retained stop produces one proposal");
        TakeProfit.Tracking trusted=tracking(r("35"),true);
        TakeProfit.Tracking uncertainH=new TakeProfit.Tracking(trusted.owner(),trusted.epoch(),trusted.revision(),trusted.basisRef(),
                trusted.startedByRound(),trusted.startedAt(),trusted.activated(),trusted.peak(),trusted.activation(),
                trusted.peakObservation(),trusted.lastObservation(),unknown("Strategy.tracking","Historical H impact not resolved"));
        SellEngine.Decision independentStop=SellEngine.evaluate(f,profitInput(trailing(),uncertainH),
                stopInput(established(true)),noSolve());
        eq(Truth.UNKNOWN,independentStop.profit().condition(),"Unproved H stays unknown");
        eq(ExitKind.STOP_LOSS,independentStop.proposed().advice().kind(),"H-only restriction cannot block independently proved stop");
        SellEngine.Decision missingTrigger=SellEngine.evaluate(f,
                profitInput(new TakeProfit.FixedTarget(Unit.USDT,r("10")),null),stopInput(StopLoss.State.unknown()),noSolve());
        eq(Truth.TRUE,missingTrigger.profit().condition(),"Independent FIXED profit condition is true");
        eq(null,missingTrigger.proposed(),"Possibly effective old trigger must not be treated as absent and fall through to profit");
        passed("STOP priority preserves H35→48.95 and selects one original stop EXIT");
    }

    private static Responsibility occupied(ResponsibilityKind kind,ResponsibilityPhase phase,Truth feasible) {
        Replacement replacement=new Replacement("request-original","plan-original","pf-13",r("10"),r("98.10"),
                "reservation-original",proof(feasible,"Trading.replaceFeasibility","ownRequest","request-original",
                        "ownReservedBase","10","unreservedBase","0","afterOwnReleaseBase","10"),
                evidence("Trading.conditional-replacement","ownReservation","reservation-original",
                        "sameShare","share-1","quantity","10","limitPrice","98.10"));
        return new Responsibility(yes("Trading.sellResponsibility","share","share-1","request","request-original"),
                ID,kind,phase,"request-original",phase==ResponsibilityPhase.ACCEPTED_UNSENT?null:"order-original",null,
                no("Trading.responsibilityClosed","unresolvedCount","1"),replacement,
                evidence("Trading.original-liability","request","request-original","reservedBase","10","share","share-1"));
    }
    private static void replacementKeepsOriginalResponsibility() {
        TakeProfit.Tracking old=tracking(r("35"),true);
        Responsibility original=occupied(ResponsibilityKind.AUTO_TRAILING,ResponsibilityPhase.LIVE_ORDER,Truth.UNKNOWN);
        Fixed f=withResponsibility(stopFixed("105","48.95"),original);
        SellEngine.Decision unknown=SellEngine.evaluate(f,profitInput(trailing(),old),stopInput(established(true)),noSolve());
        eq(null,unknown.proposed(),"Unknown replacement feasibility must not emit any fallback exit");
        eq(r("35"),unknown.next().tracking().peak(),"Accepted original sell freezes H even with higher quote");
        eq("trigger-original",unknown.next().stop().trigger().id(),"Unknown replacement keeps original trigger");
        check(unknown.next().stop().triggerEffective(),"Unresolved takeover does not clear effective trigger");

        Responsibility ready=occupied(ResponsibilityKind.AUTO_TRAILING,ResponsibilityPhase.LIVE_ORDER,Truth.TRUE);
        SellEngine.Decision takeover=SellEngine.evaluate(withResponsibility(stopFixed("105","48.95"),ready),
                profitInput(trailing(),old),stopInput(established(true)),noSolve());
        eq(ExitKind.STOP_LOSS,takeover.proposed().advice().kind(),"Replacement stays one STOP_LOSS proposal");
        eq(ready,takeover.proposed().advice().takeover(),"Proposal carries exact original responsibility, not a second cancel intent");
        eq(r("10"),takeover.proposed().advice().quantity(),"Conditional own reserve release must not double quantity");
        eq(r("35"),takeover.next().tracking().peak(),"Proposed replacement does not pretend old liability has settled");
        for(ResponsibilityKind kind:List.of(ResponsibilityKind.MANUAL,ResponsibilityKind.EXTERNAL,ResponsibilityKind.AUTO_STOP)) {
            SellEngine.Decision protectedOwner=SellEngine.evaluate(
                    withResponsibility(stopFixed("105","48.95"),occupied(kind,ResponsibilityPhase.LIVE_ORDER,Truth.TRUE)),
                    profitInput(trailing(),old),stopInput(established(true)),noSolve());
            eq(null,protectedOwner.proposed(),"Cannot take over "+kind+" responsibility");
        }
        passed("unresolved original sell freezes H; takeover preserves one exact original responsibility");
    }
    private static TakeProfit.Change changed(TakeProfit.Tracking old,Truth material,Truth closed) {
        return new TakeProfit.Change(old.epoch(),old.revision(),old.basisRef(),"pf-after-settlement",
                proof(material,"PF.profitDefinitionChange","oldQuantity","10","newQuantity","5","oldCost","1000","newCost","500"),
                proof(closed,"Trading.settlement","originalRequest","request-original","unresolvedCount",closed==Truth.TRUE?"0":"1"),
                no("PF.fullyExited","remainingQuantity","5"),
                evidence("PF.material-basis-change","quantity","10→5","cost","1000→500","feeBasis","settled"));
    }
    private static Fixed afterSettlement() {
        Economy e=new Economy(ID,"pf-after-settlement",r("1000"),r("500"),r("5"),r("5"),r("100"),
                yes("PF.remainingEconomics","quantity","5","cost","500","revision","pf-after-settlement"),
                evidence("PF.after-partial-sell","quantity","5","cost","500","feeRate","0"));
        return round(fixed(e,"110","50"),7);
    }
    private static void frozenTrackingAndNewStage() {
        TakeProfit.Tracking old=tracking(r("35"));
        Fixed pending=withResponsibility(afterSettlement(),occupied(ResponsibilityKind.AUTO_TRAILING,
                ResponsibilityPhase.TERMINAL_UNCLEARED,Truth.UNKNOWN));
        Proof binding=yes("Trading.profitBinding","sellRef","sell-config-1","bindingRevision","7");
        TakeProfit.Result unresolved=TakeProfit.evaluate(pending,
                new TakeProfit.Input(trailing(),old,changed(old,Truth.TRUE,Truth.FALSE),binding));
        eq(old,unresolved.next(),"Partial fill or terminal-but-uncleared sell must not invent new stage");
        TakeProfit.Result settled=TakeProfit.evaluate(afterSettlement(),
                new TakeProfit.Input(trailing(),old,changed(old,Truth.TRUE,Truth.TRUE),binding));
        eq(TakeProfit.Transition.NEW_STAGE,settled.transition(),"Reliable close plus material change starts next stage");
        check(!old.epoch().equals(settled.next().epoch()),"New stage has distinct identity");
        eq(Truth.FALSE,settled.next().activated(),"New stage begins inactive");
        eq(null,settled.next().peak(),"Same-round P50 must not seed new H");
        eq(Truth.FALSE,settled.condition(),"New stage must not produce same-round trailing exit");
        TakeProfit.Result uncertain=TakeProfit.evaluate(afterSettlement(),
                new TakeProfit.Input(trailing(),old,changed(old,Truth.UNKNOWN,Truth.TRUE),binding));
        eq(old,uncertain.next(),"Unknown material-change evidence cannot reset old H");
        eq(Truth.UNKNOWN,uncertain.condition(),"Unknown stage compatibility remains explicitly unknown");
        Responsibility candidate=occupied(ResponsibilityKind.AUTO_TRAILING,ResponsibilityPhase.CANDIDATE,Truth.TRUE);
        TakeProfit.Result merelyProposed=TakeProfit.evaluate(withResponsibility(fixed("104","40"),candidate),
                profitInput(trailing(),old));
        eq(r("40"),merelyProposed.next().peak(),"A candidate is not an accepted sell and must not freeze observation");
        passed("partial responsibility freezes stage; proven settlement starts inactive stage without same-round H seed");
    }
    private static Gates gateChanges(Gates g,Proof observe,Proof sell,Proof execution,Proof lock,Set<Boundary> boundaries) {
        return new Gates(observe,sell,g.stateUpdate(),execution,g.stopExecution(),g.takeoverExecution(),lock,boundaries);
    }
    private static void independentGatesAndFixedBoundary() {
        Fixed f=fixed("104","40");Gates g=f.gates();TakeProfit.Tracking old=tracking(r("35"));
        Gates sellOff=gateChanges(g,g.observation(),no("Trading.autoSell","sellEnabled","false"),
                g.profitExecution(),g.manualLock(),Set.of(Boundary.SELL_OFF));
        SellEngine.Decision off=SellEngine.evaluate(withGates(f,sellOff),profitInput(trailing(),old),
                stopInput(established(true)),noSolve());
        eq(r("40"),off.next().tracking().peak(),"Sell-off alone must not stop qualified H observation");
        eq(null,off.proposed(),"Sell-off must prevent new EXIT");
        check(!off.next().stop().triggerEffective(),"Sell-off invalidates retained stop trigger");
        StopLoss.Result reenabled=StopLoss.evaluate(stopFixed("105","48.95"),stopInput(off.next().stop()),noSolve());
        eq(null,reenabled.advice(),"Re-enabling after boundary cannot revive old trigger without a new crossing");
        check(!reenabled.next().triggerEffective(),"Invalidated original trigger remains inactive after rebound");
        TakeProfit.Result noBid=TakeProfit.evaluate(withGates(f,gateChanges(g,g.observation(),g.automaticSell(),
                unknown("Account.executionBid","Bid unavailable"),g.manualLock(),Set.of())),profitInput(trailing(),old));
        eq(r("40"),noBid.next().peak(),"Execution bid absence alone cannot prevent reference-price H observation");
        TakeProfit.Result locked=TakeProfit.evaluate(withGates(f,gateChanges(g,g.observation(),g.automaticSell(),
                g.profitExecution(),yes("Trading.manualLock","locked","true","lockOwner","human-1"),Set.of(Boundary.MANUAL_LOCK))),
                profitInput(trailing(),old));
        eq(old,locked.next(),"Manual logical-buy lock independently freezes observation");
        TakeProfit.Result paused=TakeProfit.evaluate(withGates(f,gateChanges(g,
                no("Trading.observe","runState","PAUSED"),no("Trading.autoSell","runState","PAUSED"),
                g.profitExecution(),g.manualLock(),Set.of(Boundary.PAUSED))),profitInput(trailing(),old));
        eq(old,paused.next(),"Pause prevents new H observation");

        Price current=f.observation().price();
        Price exactlyThreeSeconds=new Price(ID,current.use(),current.value(),NOW-3_000_000L,NOW-2_900_000L,
                NOW+1_000_000L,current.policy(),current.actual());
        TakeProfit.Result stale=TakeProfit.evaluate(withPrice(f,exactlyThreeSeconds),profitInput(trailing(),old));
        eq(Truth.UNKNOWN,stale.condition(),"REAL age exactly3s is outside strict freshness");
        eq(old,stale.next(),"Illegal quote cannot advance H");

        Fixed fixedHit=fixed("101","10");
        TakeProfit.Input fixedConfig=profitInput(new TakeProfit.FixedTarget(Unit.USDT,r("10")),null);
        PortfolioFixture solution=profitSolver("10","101");
        SellEngine.Decision candidate=SellEngine.evaluate(fixedHit,fixedConfig,stopDisabled(),solution);
        eq(ExitKind.FIXED,candidate.proposed().advice().kind(),"Exact fixed profit produces candidate");
        eq(r("10"),candidate.proposed().advice().protectionTarget(),"Candidate preserves requested floor");
        Id other=new Id(Purpose.REAL,"run-13","SYNTH/USDT","share-other","buy-other","buy-config-1","sell-config-1",7);
        Solution wrong=new Solution(other,solution.answer.economicRevision(),solution.answer.target(),solution.answer.quantity(),
                solution.answer.price(),solution.answer.lowestAndAllScenarios(),solution.answer.staticOrder(),solution.answer.actual());
        expect(IllegalArgumentException.class,()->SellEngine.evaluate(fixedHit,fixedConfig,stopDisabled(),(input,target)->wrong),
                "Equal revision/q/price cannot hide solver answer for another share");
        expect(ArithmeticException.class,()->SellEngine.evaluate(fixedHit,fixedConfig,stopDisabled(),
                (input,target)->{ throw new ArithmeticException("Synthetic owner failure"); }),
                "Unexpected owner failure cannot become a successful or UNKNOWN Decision");
        Responsibility foreign=occupied(ResponsibilityKind.AUTO_FIXED,ResponsibilityPhase.LIVE_ORDER,Truth.TRUE);
        Responsibility otherOwner=new Responsibility(foreign.identity(),other,foreign.kind(),foreign.phase(),foreign.request(),
                foreign.order(),foreign.cancel(),foreign.closed(),foreign.replacement(),foreign.actual());
        expect(IllegalArgumentException.class,()->withResponsibility(fixedHit,otherOwner),
                "Foreign share responsibility is not silently accepted as this share's freeze or takeover");
        passed("observation/action gates independent; strict REAL freshness, exact owner identity and exception boundary");
    }
    /** Deliberately only an owner-contract fixture: checks exact request, supplies one declared answer. */
    private static final class PortfolioFixture implements Portfolio {
        final Target expectedTarget;
        final Rational expectedQuantity;
        final Solution answer;
        int calls;
        PortfolioFixture(SolveKind kind,String target,String upper,String quantity,String answerPrice,Truth staticResult) {
            expectedTarget=new Target(kind,r(target),upper==null?null:r(upper));
            expectedQuantity=r(quantity);
            answer=new Solution(ID,"pf-13",expectedTarget,expectedQuantity,r(answerPrice),
                    yes("PF.synthetic-solver-proof","target",target,"quantity",quantity,"lowestPrice",answerPrice,
                            "tick","0.01","feeRate",kind==SolveKind.STOP_PLAN?"0.001":"0"),
                    proof(staticResult,"Market.staticOrder","quantity",quantity,"price",answerPrice,
                            "minimumNotional",staticResult==Truth.TRUE?"10":"990"),
                    evidence("PF.predeclared-solution","target",target,"quantity",quantity,"price",answerPrice));
        }
        public Solution solve(Fixed fixed,Target target) {
            eq(ID,fixed.id(),"PF request must retain exact share and binding");
            eq("pf-13",fixed.economy().revision(),"PF request must retain fixed economic revision");
            eq(expectedTarget,target,"PF request threshold/upper bound");
            eq(expectedQuantity,fixed.economy().sellQuantity(),"PF request whole remaining sell quantity");
            calls++;
            return answer;
        }
    }
    private static PortfolioFixture profitSolver(String target,String price) {
        return new PortfolioFixture(SolveKind.PROFIT_FLOOR,target,null,"10",price,Truth.TRUE);
    }
    private static PortfolioFixture stopSolver() {
        // q=10, C=1000, ordinary quote fee=.001: P(98.10)=-19.981;
        // preceding tick 98.09 gives -20.0809, so S=98.10 for loss allowance20.
        return new PortfolioFixture(SolveKind.STOP_PLAN,"-20","100","10","98.10",Truth.TRUE);
    }
    private static Portfolio noSolve() {
        return (fixed,target)->{ throw new AssertionError("Unexpected Portfolio solve: "+target); };
    }
    private static void eq(Object expected,Object actual,String why) {
        if(!Objects.equals(expected,actual)) throw new AssertionError(why+": expected "+expected+", got "+actual);
    }
    private static void check(boolean actual,String why) { if(!actual) throw new AssertionError(why); }
    private static void expect(Class<? extends Throwable> type,Runnable action,String why) {
        try { action.run(); } catch(Throwable failure) {
            if(type.isInstance(failure)) return;
            throw new AssertionError(why+": wrong failure",failure);
        }
        throw new AssertionError(why+": accepted invalid input");
    }
    private static void passed(String message) { groups++;System.out.println("PASS "+message); }
}
