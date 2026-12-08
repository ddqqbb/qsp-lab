package lab12;

import java.math.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static lab12.Inputs.*;

/** Synthetic pure-computation experiments; expected values are hand-calculated business oracles. */
public final class Checks {
    private Checks() {}
    private static int groups;
    private static BigDecimal d(String value) { return new BigDecimal(value); }
    private static BigInteger n(long value) { return BigInteger.valueOf(value); }
    private static void eq(Object wanted,Object actual,String message) {
        if(!Objects.equals(wanted,actual)) throw new AssertionError(message+": expected="+wanted+", actual="+actual);
    }
    private static void dec(String wanted,BigDecimal actual,String message) {
        if(actual==null || d(wanted).compareTo(actual)!=0)
            throw new AssertionError(message+": expected="+wanted+", actual="+actual);
    }
    private static void yes(boolean value,String message) { if(!value) throw new AssertionError(message); }
    private static void rejects(Runnable action,String message) {
        try { action.run(); } catch(IllegalArgumentException expected) { return; }
        throw new AssertionError("Expected validation rejection: "+message);
    }
    private static void run(String name,Runnable test) {
        test.run();groups++;System.out.println("PASS "+name);
    }
    private static Context context(Purpose purpose,String run,long time) {
        return new Context(new Scope(purpose,run,"BTCUSDT"),"round:"+time,"fixed-1",time,time,
                0,"sequence-1","calculation-1","cutoff:"+time,4,5,6);
    }
    private static Context at(Context old,long time) {
        return context(old.scope().purpose(),old.scope().run(),time);
    }
    private static Candle candle(long open,boolean completed,long through,String close) {
        var fields=new EnumMap<Field,BigDecimal>(Field.class);
        for(Field f:List.of(Field.OPEN,Field.HIGH,Field.LOW,Field.CLOSE)) fields.put(f,d(close));
        return new Candle(open,completed,through,through,"content:"+open+":"+close+":"+completed,
                1,"quality-proven",true,fields,Map.of());
    }
    private static Market completed(String... closes) {
        var bars=new TreeMap<Long,Candle>();
        for(int i=0;i<closes.length;i++) bars.put(i*STEP,candle(i*STEP,true,(i+1)*STEP,closes[i]));
        return new Market(context(Purpose.REAL,"run-a",closes.length*STEP),bars);
    }
    private static Market forming(Market prefix,String value) {
        long open=prefix.context().evaluationAt(),now=open+1_000_000;
        var bars=new TreeMap<>(prefix.candles());bars.put(open,candle(open,false,now,value));
        return new Market(at(prefix.context(),now),bars);
    }
    private static Market without(Market original,long open) {
        var bars=new TreeMap<>(original.candles());bars.remove(open);return new Market(original.context(),bars);
    }
    private static Market fields(Market original,long open,Map<Field,BigDecimal> additions) {
        var bars=new TreeMap<>(original.candles());var old=bars.get(open);
        var values=new EnumMap<Field,BigDecimal>(Field.class);values.putAll(old.values());values.putAll(additions);
        bars.put(open,new Candle(open,old.completed(),old.contentThrough(),old.knownAt(),old.contentId()+":fields",
                old.revision()+1,old.qualityRef(),old.covered(),values,old.unavailable()));
        return new Market(original.context(),bars);
    }
    private static Indicators.Session session(Market market) { return new Indicators.Session(market,Map.of(),10000); }
    private static Indicators.Result indicator(Market market,Indicators.Spec spec,Position position) {
        return session(market).evaluate(spec,position);
    }
    private static Signals.Group group(Signals.Operator operator,Signals.Node... members) {
        return new Signals.Group("root",operator,null,true,null,List.of(members));
    }
    private static Signals.Leaf ma(String id,Indicators.Spec shortSpec,Indicators.Spec longSpec,Position p) {
        return new Signals.Leaf(id,true,null,Signals.MA_ABOVE,p,new Signals.MaAbove(shortSpec,longSpec));
    }
    private static Signals.Leaf previous(String id,Position p) {
        return new Signals.Leaf(id,true,null,Signals.PREVIOUS_CLOSE,p,new Signals.PreviousClose());
    }
    private static Signals.Leaf ratio(String id,String threshold) {
        return new Signals.Leaf(id,true,null,Signals.TAKER_RATIO,Position.closed(0),new Signals.TakerRatio(d(threshold)));
    }
    private static Signals.Result signals(Market market,Signals.Group group,Signals.Registry registry) {
        return Signals.evaluate(group,registry,market,session(market));
    }
    private record TestFlag(Tri state) implements Signals.Parameters {}
    private static final Version TEST_SIGNAL=new Version("TEST_ONLY_FLAG","test-only-r01");
    private static Signals.Definition flagDefinition(AtomicInteger calls) {
        return new Signals.Definition("TEST-SIG",TEST_SIGNAL,TestFlag.class,
                p->require(((TestFlag)p).state()!=null,"Test flag state missing"),leaf->List.of(),
                (leaf,market,indicators)->{
                    calls.incrementAndGet();Tri value=((TestFlag)leaf.params()).state();
                    return new Signals.Evaluation(value,value==Tri.UNKNOWN?List.of(Reason.GAP):List.of(),
                            List.of("test-only fixed tri-state; no new formal component"));
                });
    }
    private static Signals.Leaf flag(String id,Tri state,String weight) {
        return new Signals.Leaf(id,true,weight==null?null:d(weight),TEST_SIGNAL,Position.closed(0),new TestFlag(state));
    }
    private static Opportunities.Price opportunityPrice(Context c,String value) {
        return new Opportunities.Price(c.scope(),c.scope().purpose()==Purpose.REAL?
                Opportunities.PriceUse.REAL_ASK:Opportunities.PriceUse.SIMULATED_COMPLETED_SECOND,
                Opportunities.Ratio.of(value),c.evaluationAt()-1_000_000,c.evaluationAt()-500_000,
                c.evaluationAt()+1_000_000,true,"synthetic applicable execution reference");
    }
    private static Opportunities.Facts facts(Context c,List<Opportunities.FirstFill> fills,
            List<Opportunities.Pending> pending,List<Opportunities.PriceRef> refs,String price) {
        return new Opportunities.Facts(c.scope(),c.fixedConfig(),"facts-1","own",true,
                Opportunities.Coverage.complete(c.evaluationAt()),fills,pending,refs,
                price==null?null:opportunityPrice(c,price),List.of());
    }
    private static Opportunities.FirstFill fill(String id,long time) {
        return new Opportunities.FirstFill(id,Opportunities.Interval.at(time),"synthetic first fill");
    }
    private static Opportunities.Pending pending(String id) {
        return new Opportunities.Pending(id,Tri.TRUE,"synthetic effective and not first filled");
    }
    private static Opportunities.PriceRef ref(String logical,String id,Opportunities.RefKind kind,String price) {
        return new Opportunities.PriceRef(logical,id,kind,Tri.TRUE,
                price==null?null:Opportunities.Ratio.of(price),"synthetic applicable original reference");
    }
    private static Tri opportunity(Context c,Opportunities.Facts f,Opportunities.Rule... rules) {
        return Opportunities.evaluate(c,List.of(rules),f).aggregate();
    }
    private static Map<BuyEngine.Protection,BuyEngine.Proof> protections(Purpose purpose) {
        var result=new EnumMap<BuyEngine.Protection,BuyEngine.Proof>(BuyEngine.Protection.class);
        for(var p:BuyEngine.Protection.values()) {
            if(purpose!=Purpose.REAL && p==BuyEngine.Protection.PUBLIC_ACCOUNT) continue;
            if(purpose==Purpose.BACKTEST && p==BuyEngine.Protection.BUY_DIRECTION) continue;
            Map<String,String> values=switch(p) {
                case LIFECYCLE -> Map.of("lifecycle","STARTED","scopeState","RUNNING");
                case CONTROL -> Map.of("controlGeneration","5","executionEpoch","4","applicationRevision","6");
                case BUY_DIRECTION -> Map.of("buyEnabled","true");
                case RECOVERY -> Map.of("restoredStateRevision","state-1","unresolvedOriginalOperations","0");
                case CAPITAL_SOURCE -> Map.of("sourceCategory","PRINCIPAL","roundInitialUSDT","1000","pendingSourceImpacts","0");
                case CAPACITY -> Map.of("occupiedLogicalBuys","1","target","10");
                case RISK -> Map.of("independentNAV","1.2","latchedRisk","false");
                case EXECUTION_PRICE -> Map.of("value","100","quotePolicy","synthetic-proven-policy");
                case FACTS -> Map.of("projectionRevision","economic-1","pendingRequiredImpacts","0");
                case FEES -> Map.of("ordinaryBuyFeeAsset","BASE","ordinaryFeeRate","0.001","feeScenarioCoverage","complete synthetic path");
                case TRADING_RULES -> Map.of("tick","0.01","step","0.0001","minNotional","10","orderType","LIMIT_IOC");
                case PUBLIC_ACCOUNT -> Map.of("account","synthetic-account","actualUSDT","1000","externalLocked","0","coverage","synthetic complete");
            };
            result.put(p,new BuyEngine.Proof(Tri.TRUE,"synthetic authority:"+p,"finite fixture proof only",values));
        }
        return result;
    }
    private static BuyEngine.EconomicBasis economy(Context c,String budget,
            Map<BuyEngine.Protection,BuyEngine.Proof> proofs) {
        return new BuyEngine.EconomicBasis(c.scope(),c.round(),"economic-1",c.evaluationAt(),
                d("1000"),d(budget),n(1),n(10),d("100"),opportunityPrice(c,"100"),proofs);
    }
    private static BuyEngine.Decision buy(Market m,Signals.Group g,Signals.Registry registry,
            String budget,Map<BuyEngine.Protection,BuyEngine.Proof> proofs) {
        var config=new BuyEngine.Config(m.context().fixedConfig(),"strategy-config-r01",g,List.of());
        return BuyEngine.evaluate(config,m,Map.of(),facts(m.context(),List.of(),List.of(),List.of(),"100"),
                economy(m.context(),budget,proofs),registry,10000,
                m.context().scope().purpose()==Purpose.BACKTEST?null:m.context().evaluationAt()+15_000_000);
    }

    public static void main(String[] args) {
        run("EMA/SMA completed, forming and exact seed semantics",()->{
            Market base=completed("10","12","14","16","18");
            var e3=Indicators.ema(3);var e5=Indicators.ema(5);var s3=Indicators.sma(3);var s5=Indicators.sma(5);
            var state=session(base);
            for(var spec:List.of(e3,e5,s3,s5)) dec(spec.n().intValue()==3?"16":"14",
                    state.evaluate(spec,Position.closed(0)).value(),"completed value");
            var reliableFixture=state.nextStates();
            for(String form:List.of("20","14")) {
                var temporary=new Indicators.Session(forming(base,form),reliableFixture,10000);
                dec(form.equals("20")?"18":"15",temporary.evaluate(e3,Position.formingNow()).value(),"EMA3 from completed state");
                dec(form.equals("20")?"16":"14",temporary.evaluate(e5,Position.formingNow()).value(),"EMA5 from completed state");
                dec(form.equals("20")?"18":"16",temporary.evaluate(s3,Position.formingNow()).value(),"SMA3 temporary window");
                dec(form.equals("20")?"16":"14.8",temporary.evaluate(s5,Position.formingNow()).value(),"SMA5 temporary window");
                for(var next:temporary.nextStates().values()) yes(next.lastCompleted()<5*STEP,"forming cannot advance completed head");
            }
            Market finished=completed("10","12","14","16","18","14");
            var finish=new Indicators.Session(finished,reliableFixture,10000);
            dec("15",finish.evaluate(e3,Position.closed(0)).value(),"EMA completion once");
            var finishState=finish.nextStates();
            var again=new Indicators.Session(finished,finishState,10000);
            dec("15",again.evaluate(e3,Position.closed(0)).value(),"duplicate completion not replayed");
            for(var next:again.nextStates().values()) yes(next.lastCompleted()==5*STEP,"duplicate retains same completed position");
            Market two=completed("10","12");
            dec("12",indicator(forming(two,"14"),e3,Position.formingNow()).value(),"temporary seed 36/3");
            dec("14",indicator(forming(two,"20"),e3,Position.formingNow()).value(),"temporary seed 42/3");
            dec("12.66666666666666666666666666666667",indicator(completed("10","12","16"),e3,Position.closed(0)).value(),"actual seed 38/3");
            eq(Reason.INSUFFICIENT_RANGE,indicator(two,e3,Position.closed(0)).reason(),"legitimate seed insufficiency");
            System.out.println("OBSERVED EMA3 16 -> forming18/15 -> completed15; SMA5 forming16/14.8; seed38/3 projected once");
        });
        run("decimal-r01 alpha and single final rounding reject two tempting shortcuts",()->{
            String correct="2.666666666666666666666666666666666";
            String wrong="2.666666666666666666666666666666667";
            var value=indicator(completed("1","1","1","1","1","6"),Indicators.ema(5),Position.closed(0)).value();
            dec(correct,value,"independent 100-digit oracle for fixed 34-digit alpha");
            BigDecimal alpha=d("0.3333333333333333333333333333333333");
            BigDecimal roundedProducts=alpha.multiply(d("6"),DECIMAL_R01)
                    .add(BigDecimal.ONE.subtract(alpha).multiply(BigDecimal.ONE,DECIMAL_R01),DECIMAL_R01);
            BigDecimal exactAlphaShortcut=d("8").divide(d("3"),DECIMAL_R01);
            dec(wrong,roundedProducts,"negative control: round each product");
            dec(wrong,exactAlphaShortcut,"negative control: replace alpha by exact 1/3");
            yes(value.compareTo(roundedProducts)!=0 && value.compareTo(exactAlphaShortcut)!=0,"oracle catches both shortcuts");
            System.out.println("NEGATIVE_CONTROL EMA N5 [1,1,1,1,1,6] correct="+correct+"; both shortcuts="+wrong);
        });
        run("gaps, old offsets, independent state identities and round reuse",()->{
            Market full=completed("10","12","14","16","18");
            var e3=Indicators.ema(3);var s3=Indicators.sma(3);var s=session(full);
            dec("16",s.evaluate(e3,Position.closed(0)).value(),"latest EMA");
            int computed=s.computations();s.evaluate(e3,Position.closed(0));eq(computed,s.computations(),"same fixed request reused");
            var head=s.nextStates().get(Indicators.key(full.context(),e3));
            dec("12",s.evaluate(e3,Position.closed(2)).value(),"historical position rebuilt accurately");
            eq(head.lastCompleted(),s.nextStates().get(Indicators.key(full.context(),e3)).lastCompleted(),"old offset cannot rewind head");
            eq(Reason.GAP,indicator(without(full,STEP),e3,Position.closed(0)).reason(),"EMA cannot jump internal gap");
            dec("16",indicator(without(full,STEP),s3,Position.closed(0)).value(),"SMA does not need unrelated earlier root");
            eq(Reason.GAP,indicator(without(full,3*STEP),s3,Position.closed(0)).reason(),"SMA cannot fill window gap from older rows");
            var openSpec=new Indicators.Spec(Indicators.SMA,n(1),Field.OPEN);
            Market varied=fields(full,4*STEP,Map.of(Field.OPEN,d("99")));
            dec("99",indicator(varied,openSpec,Position.closed(0)).value(),"field identity not shared with close");
            Market other=new Market(context(Purpose.SHADOW,"run-b",full.context().evaluationAt()),full.candles());
            yes(!Indicators.key(full.context(),e3).equals(Indicators.key(other.context(),e3)),"scope/purpose independent state key");
            var separate=new Indicators.Session(other,s.nextStates(),10000);
            dec("16",separate.evaluate(e3,Position.closed(0)).value(),"other scope rebuilds its own evidence");
            yes(separate.nextStates().containsKey(Indicators.key(other.context(),e3)),"separate candidate state");
            rejects(()->indicator(full,new Indicators.Spec(new Version("EMA","unknown-r99"),n(3),Field.CLOSE),Position.closed(0)),"unknown algorithm version");
        });
        run("three signals preserve strict comparisons and exact ratio",()->{
            Market m=completed("10","12","14","16","18");
            var registry=Signals.builtins();
            var ma=signals(m,group(Signals.Operator.AND,ma("ma",Indicators.ema(3),Indicators.sma(5),Position.closed(0))),registry);
            eq(Tri.TRUE,ma.root().triState(),"16 > 14; no crossing history required");
            eq(Tri.FALSE,signals(m,group(Signals.Operator.AND,ma("equal",Indicators.sma(3),Indicators.ema(3),Position.closed(0))),registry).root().triState(),"equality false");
            eq(Tri.UNKNOWN,signals(m,group(Signals.Operator.AND,ma("missing",Indicators.ema(9),Indicators.sma(3),Position.closed(0))),registry).root().triState(),"one unavailable MA");
            eq(Tri.TRUE,signals(m,group(Signals.Operator.AND,previous("prev",Position.closed(0))),registry).root().triState(),"18 > exact previous 16");
            eq(Tri.UNKNOWN,signals(without(m,3*STEP),group(Signals.Operator.AND,previous("prev",Position.closed(0))),registry).root().triState(),"must not jump to earlier completed row");
            Market ratio=fields(m,4*STEP,Map.of(Field.QUOTE,d("120"),Field.TAKER_QUOTE,d("90")));
            eq(Tri.TRUE,signals(ratio,group(Signals.Operator.AND,ratio("ratio","75")),registry).root().triState(),"90/120 meets75");
            eq(Tri.FALSE,signals(ratio,group(Signals.Operator.AND,ratio("ratio","75.00000000000000000001")),registry).root().triState(),"display rounding cannot make threshold equal");
            Market zero=fields(m,4*STEP,Map.of(Field.QUOTE,BigDecimal.ZERO,Field.TAKER_QUOTE,BigDecimal.ZERO));
            eq(Tri.UNKNOWN,signals(zero,group(Signals.Operator.AND,ratio("ratio","0")),registry).root().triState(),"zero quote is unknown even at threshold0");
            Market invalid=fields(m,4*STEP,Map.of(Field.QUOTE,d("100"),Field.TAKER_QUOTE,d("101")));
            eq(Tri.UNKNOWN,signals(invalid,group(Signals.Operator.AND,ratio("ratio","100")),registry).root().triState(),"invalid amount not clipped");
        });
        run("a test-only indicator uses the ordinary registry without core changes",()->{
            Market m=completed("10","12","14");var calls=new AtomicInteger();
            Version version=new Version("TEST_ONLY_SELECTED_PRICE","test-only-r01");
            var algorithm=new Indicators.Algorithm(new Indicators.Descriptor("TEST-IND",version,
                    "synthetic registration seam only"),(s,spec,position)->{
                calls.incrementAndGet();Reading reading=s.market().read(position,spec.field());
                return new Indicators.Result(reading.value(),reading.reason(),new Indicators.Basis(
                        s.market().context(),spec,position,null,List.of(reading),null,1));
            });
            var entries=new ArrayList<>(Indicators.standard().algorithms());entries.add(algorithm);
            var registry=new Indicators.Registry(entries);
            var s=new Indicators.Session(m,Map.of(),10000,registry);
            var spec=new Indicators.Spec(version,n(1),Field.CLOSE);
            dec("14",s.evaluate(spec,Position.closed(0)).value(),"registered handler result");
            s.evaluate(spec,Position.closed(0));eq(1,calls.get(),"ordinary round cache also serves new handler");
            rejects(()->new Indicators.Registry(List.of(algorithm,algorithm)),"duplicate indicator version");
            var engine=buy(m,group(Signals.Operator.AND,ma("extension-ma",spec,Indicators.sma(3),Position.closed(0))),
                    Signals.builtins(registry),"1000",protections(Purpose.REAL));
            eq(BuyEngine.Outcome.BUY,engine.outcome(),"new indicator travels through ordinary MA signal and unchanged engine");
            eq(2,calls.get(),"BUY_SLOT actually dispatches registered indicator");
            Version brokenVersion=new Version("TEST_ONLY_BROKEN","test-only-r01");
            var broken=new Indicators.Algorithm(new Indicators.Descriptor("TEST-BROKEN",brokenVersion,
                    "synthetic unexpected evaluator defect"),(round,config,position)->{
                throw new ArithmeticException("synthetic evaluator defect");
            });
            var brokenEntries=new ArrayList<>(Indicators.standard().algorithms());brokenEntries.add(broken);
            var brokenRegistry=Signals.builtins(new Indicators.Registry(brokenEntries))
                    .register(flagDefinition(new AtomicInteger()));
            var brokenSpec=new Indicators.Spec(brokenVersion,n(1),Field.CLOSE);
            boolean escaped=false;
            try {
                buy(m,group(Signals.Operator.OR,flag("true-before-defect",Tri.TRUE,null),
                        ma("broken-ma",brokenSpec,Indicators.sma(3),Position.closed(0))),
                        brokenRegistry,"1000",protections(Purpose.REAL));
            } catch(ArithmeticException expected) {
                eq("synthetic evaluator defect",expected.getMessage(),"unexpected evaluator exception propagated");
                escaped=true;
            }
            yes(escaped,"unexpected evaluator defect must prevent any Decision, despite another OR leaf being TRUE");
        });
        run("two group levels, complete leaf evaluation and small signal registration",()->{
            var count=new AtomicInteger();var definition=flagDefinition(count);var registry=Signals.builtins().register(definition);
            Market m=completed("10","12","14");
            var or=signals(m,group(Signals.Operator.OR,flag("yes",Tri.TRUE,null),flag("unknown",Tri.UNKNOWN,null)),registry);
            eq(Tri.TRUE,or.root().triState(),"OR true with explicit unknown");eq(2,count.get(),"no leaf shortcut");
            eq(Tri.UNKNOWN,or.leaves().get("unknown").triState(),"real unknown basis retained");
            var weighted=new Signals.Group("root",Signals.Operator.WEIGHTED,d("60"),true,null,List.of(
                    flag("true40",Tri.TRUE,"40"),flag("unknown20",Tri.UNKNOWN,"20"),flag("false40",Tri.FALSE,"40")));
            var w=signals(m,weighted,registry);eq(Tri.UNKNOWN,w.root().triState(),"upper equals threshold is not false");
            dec("40",w.root().lowerTrueWeight(),"L");dec("60",w.root().upperTrueWeight(),"U");
            eq(Tri.TRUE,signals(m,new Signals.Group("root",Signals.Operator.WEIGHTED,d("40"),true,null,
                    weighted.members()),registry).root().triState(),"weighted lower bound equals threshold");
            eq(Tri.FALSE,signals(m,new Signals.Group("root",Signals.Operator.WEIGHTED,d("61"),true,null,
                    weighted.members()),registry).root().triState(),"weighted upper bound strictly below threshold");
            var child=new Signals.Group("child",Signals.Operator.AND,null,true,d("60"),List.of(
                    flag("childT",Tri.TRUE,null),flag("childU",Tri.UNKNOWN,null)));
            var parent=new Signals.Group("root",Signals.Operator.WEIGHTED,d("60"),true,null,List.of(child,flag("rootT",Tri.TRUE,"40")));
            var nested=signals(m,parent,registry);eq(Tri.UNKNOWN,nested.root().triState(),"child contributes its whole parent weight");
            dec("40",nested.root().lowerTrueWeight(),"child internal true leaf cannot leak weight to parent");
            var disabled=new Signals.Leaf("disabled",false,null,Signals.TAKER_RATIO,Position.closed(0),new Signals.TakerRatio(d("75")));
            var selected=signals(m,group(Signals.Operator.OR,flag("only",Tri.TRUE,null),disabled),registry);
            eq(Set.of("only"),selected.leaves().keySet(),"disabled leaf obtains no fields");
            eq(1,selected.requirements().size(),"disabled demand omitted");
            var badDisabled=new Signals.Leaf("bad",false,null,Signals.TAKER_RATIO,Position.closed(0),new Signals.TakerRatio(d("101")));
            rejects(()->Signals.validate(group(Signals.Operator.OR,flag("only",Tri.TRUE,null),badDisabled),registry),"disabled invalid params still rejected");
            rejects(()->registry.register(definition),"duplicate signal registration");
            var unknownDisabled=new Signals.Leaf("bad",false,null,new Version("TEST_ONLY_FLAG","unknown"),Position.closed(0),new TestFlag(Tri.TRUE));
            rejects(()->Signals.validate(group(Signals.Operator.OR,flag("only",Tri.TRUE,null),unknownDisabled),registry),"unknown disabled version");
            rejects(()->Signals.validate(group(Signals.Operator.OR,flag("same",Tri.TRUE,null),flag("same",Tri.FALSE,null)),registry),"duplicate item identity");
            var third=new Signals.Group("middle",Signals.Operator.AND,null,true,null,List.of(
                    new Signals.Group("third",Signals.Operator.AND,null,true,null,List.of(flag("deep",Tri.TRUE,null)))));
            rejects(()->Signals.validate(group(Signals.Operator.AND,third),registry),"third group level");
            System.out.println("OBSERVED weighted L=40 U=60 T=60 => UNKNOWN; OR still evaluated every active leaf");
        });
        opportunityChecks();
        buyChecks();
        System.out.println("RESULT PASS; "+groups+" bounded business groups; pure Java only; no database, publication, order acceptance, private API or trading capability tested");
    }

    private static void opportunityChecks() {
        run("cooldown and bar interval have distinct exact boundaries",()->{
            Context c=context(Purpose.REAL,"run-a",5*STEP);
            var f=facts(c,List.of(fill("previous",c.evaluationAt()-30_000_000)),List.of(),List.of(),"100");
            eq(Tri.TRUE,opportunity(c,f,Opportunities.Rule.cooldown(d("30"))),"cooldown exact boundary");
            eq(Tri.FALSE,opportunity(c,f,Opportunities.Rule.cooldown(d("30.000001"))),"one microsecond short");
            var pending=facts(c,List.of(),List.of(pending("other")),List.of(),"100");
            eq(Tri.FALSE,opportunity(c,pending,Opportunities.Rule.cooldown(d("1"))),"other effective pending waits first fill");
            eq(Tri.TRUE,opportunity(c,facts(c,List.of(),List.of(pending("own")),List.of(),"100"),Opportunities.Rule.cooldown(d("1"))),"own does not block itself");
            var cross=facts(c,List.of(fill("previous",c.evaluationAt()-1)),List.of(pending("other")),List.of(),"100");
            eq(Tri.TRUE,opportunity(c,cross,Opportunities.Rule.barInterval(n(1))),"one microsecond across bucket is one bar");
            eq(Tri.FALSE,opportunity(c,cross,Opportunities.Rule.barInterval(n(2))),"not two bars");
            eq(Tri.TRUE,opportunity(c,pending,Opportunities.Rule.cooldown(d("1")).disabled()),"disabled cooldown adds no hidden pending gate");
        });
        run("bucket and rolling count original logical identities, including own once",()->{
            Context c=context(Purpose.REAL,"run-a",5*STEP+300_000_000);
            long now=c.evaluationAt();
            var bucket=facts(c,List.of(fill("filled",5*STEP)),List.of(pending("old-pending"),pending("own")),List.of(),"100");
            eq(Tri.FALSE,opportunity(c,bucket,Opportunities.Rule.currentBucket(n(2))),"three identities exceed two");
            eq(Tri.TRUE,opportunity(c,bucket,Opportunities.Rule.currentBucket(n(3))),"own pending union is counted once");
            var rolling=facts(c,List.of(fill("left",now-300_000_000),fill("inside",now-300_000_000+1),fill("now",now)),List.of(),List.of(),"100");
            eq(Tri.TRUE,opportunity(c,rolling,Opportunities.Rule.rolling(d("5"),n(3))),"left excluded, right included, plus own");
            eq(Tri.FALSE,opportunity(c,rolling,Opportunities.Rule.rolling(d("5"),n(2))),"three > two");
            var oldPending=facts(c,rolling.firstFills(),List.of(pending("older-than-window")),List.of(),"100");
            eq(Tri.FALSE,opportunity(c,oldPending,Opportunities.Rule.rolling(d("5"),n(3))),"pending must not be clipped to history window");
            var missing=new Opportunities.Facts(c.scope(),c.fixedConfig(),"facts-gap","own",true,
                    new Opportunities.Coverage(false,0,now,false,false,true,"synthetic missing history/pending"),
                    List.of(),List.of(),List.of(),opportunityPrice(c,"100"),List.of());
            eq(Tri.UNKNOWN,opportunity(c,missing,Opportunities.Rule.currentBucket(n(3))),"empty partial source is not zero count");
            var conflicting=facts(c,List.of(fill("same",5*STEP-1),fill("same",now)),List.of(),List.of(),"100");
            eq(Tri.UNKNOWN,opportunity(c,conflicting,Opportunities.Rule.currentBucket(n(2))),
                    "conflicting original first-fill times cannot select one convenient time");
            var partial=new Opportunities.Facts(c.scope(),c.fixedConfig(),"facts-partial","own",true,
                    missing.coverage(),List.of(fill("distinct-a",5*STEP),fill("distinct-b",now)),
                    List.of(),List.of(),opportunityPrice(c,"100"),List.of());
            var lowerBound=Opportunities.evaluate(c,List.of(Opportunities.Rule.currentBucket(n(2))),partial);
            eq(Tri.FALSE,lowerBound.aggregate(),"three proven distinct identities already exceed max despite incomplete coverage");
            yes(!lowerBound.results().getFirst().reasons().isEmpty(),"definite false retains the missing-coverage reasons");
            System.out.println("OBSERVED bucket own+firstFill+pending=3; rolling (left,now] counts2+own=3; old pending remains4th");
        });
        run("price gap and nearby use exact references with different quantifiers",()->{
            Context c=context(Purpose.REAL,"run-a",5*STEP);
            var refs=List.of(ref("other","vwap",Opportunities.RefKind.VWAP,"105"),
                    ref("other","pending",Opportunities.RefKind.PENDING_QUOTE,"120"));
            var f=facts(c,List.of(),List.of(),refs,"122");
            eq(Tri.FALSE,opportunity(c,f,Opportunities.Rule.gap(d("20"))),"all references must satisfy gap; diff2 fails");
            eq(Tri.TRUE,opportunity(c,f,Opportunities.Rule.nearby(d("20"),n(2))),"two refs still one other logical buy");
            eq(Tri.FALSE,opportunity(c,f,Opportunities.Rule.nearby(d("20"),n(1))),"other plus own exceeds one");
            var exact=new Opportunities.PriceRef("other","vwap-exact",Opportunities.RefKind.VWAP,Tri.TRUE,
                    Opportunities.Ratio.of(4,3),"exact original cumulative VWAP 4/3");
            var fraction=facts(c,List.of(),List.of(),List.of(exact),"1");
            eq(Tri.TRUE,opportunity(c,fraction,Opportunities.Rule.gap(d("0.3333333333333333333333333333333333"))),"exact1/3 larger than finite threshold");
            eq(Tri.FALSE,opportunity(c,fraction,Opportunities.Rule.gap(d("0.3333333333333333333333333333333334"))),"exact1/3 smaller than next threshold");
            eq(Tri.TRUE,opportunity(c,fraction,Opportunities.Rule.nearby(d("0.3333333333333333333333333333333333"),n(1))),"rounding VWAP would falsely put other inside");
            var unknown=facts(c,List.of(),List.of(),List.of(ref("other","unknown",Opportunities.RefKind.PENDING_QUOTE,null)),"100");
            eq(Tri.UNKNOWN,opportunity(c,unknown,Opportunities.Rule.gap(d("1"))),"unknown ref cannot be dropped");
            eq(Tri.UNKNOWN,opportunity(c,unknown,Opportunities.Rule.nearby(d("1"),n(2))),"unknown membership retained");
            var boundary=facts(c,List.of(),List.of(),List.of(ref("other","at-radius",Opportunities.RefKind.VWAP,"110")),"100");
            eq(Tri.TRUE,opportunity(c,boundary,Opportunities.Rule.gap(d("10"))),"gap equality allowed");
            eq(Tri.FALSE,opportunity(c,boundary,Opportunities.Rule.nearby(d("10"),n(1))),"nearby equality included");
            var impacted=new Opportunities.Facts(boundary.scope(),boundary.fixedConfig(),boundary.revision(),
                    boundary.ownKey(),boundary.ownProven(),boundary.coverage(),boundary.firstFills(),boundary.pending(),
                    boundary.refs(),boundary.price(),List.of(new Opportunities.Impact(Set.of(Opportunities.Domain.PRICE),
                    "synthetic newly published price-reference impact")));
            eq(Tri.UNKNOWN,opportunity(c,impacted,Opportunities.Rule.gap(d("20"))),"invalidated price cannot prove an apparent gap failure");
            eq(Tri.UNKNOWN,opportunity(c,impacted,Opportunities.Rule.nearby(d("10"),n(1))),"invalidated price cannot prove an apparent nearby count");
            var own=facts(c,List.of(),List.of(),List.of(ref("own","own-quote",Opportunities.RefKind.PENDING_QUOTE,"100")),"100");
            eq(Tri.TRUE,opportunity(c,own,Opportunities.Rule.gap(d("1")),Opportunities.Rule.nearby(BigDecimal.ZERO,n(1))),"original own excluded from other references");
            rejects(()->Opportunities.validate(List.of(Opportunities.Rule.gap(d("1")),Opportunities.Rule.gap(d("2")))),"one rule per kind");
            rejects(()->Opportunities.validate(List.of(Opportunities.Rule.cooldown(d("0.0000001")))),"cannot truncate submicrosecond duration");
            var sameBuyUnknown=facts(c,List.of(),List.of(),List.of(
                    ref("other","inside",Opportunities.RefKind.VWAP,"105"),
                    ref("other","unpriced",Opportunities.RefKind.PENDING_QUOTE,null)),"100");
            eq(Tri.TRUE,opportunity(c,sameBuyUnknown,Opportunities.Rule.nearby(d("10"),n(2))),"one known near identity not counted again for its unknown reference");
            eq(Tri.UNKNOWN,opportunity(c,sameBuyUnknown,Opportunities.Rule.gap(d("1"))),"all-reference gap still needs its unknown reference");
            System.out.println("OBSERVED p122 refs105/120: gap20 FALSE, nearby20/max2 TRUE; exact VWAP4/3 never display-rounded");
        });
    }

    private static void buyChecks() {
        run("BUY_SLOT uses frozen initial capital and produces only a proposal",()->{
            Market m=completed("10","12","14","16","18");
            AtomicInteger executions=new AtomicInteger();var registry=Signals.builtins().register(flagDefinition(executions));
            var g=group(Signals.Operator.OR,flag("true",Tri.TRUE,null),flag("unknown",Tri.UNKNOWN,null));
            var blocked=buy(m,g,registry,"1200",protections(Purpose.REAL));
            eq(null,blocked.proposedBuy(),"1000 initial cannot fund B1200 using later500");
            eq(Tri.FALSE,blocked.protections().get("ROUND_INITIAL_CAPITAL").state(),"actual capital failure");
            var allowed=buy(m,g,registry,"1000",protections(Purpose.REAL));
            eq(BuyEngine.Outcome.BUY,allowed.outcome(),"equal budget and all independent proofs permit proposal");
            dec("1000",allowed.proposedBuy().budget(),"no reduced B");
            eq("BUY_SLOT",allowed.proposedBuy().subject(),"one buy subject");
            eq(m,allowed.actualFixedInput(),"original immutable market retained");
            eq(2,allowed.signals().leaves().size(),"legal unknown OR leaf is retained");
            var incomplete=protections(Purpose.REAL);
            incomplete.put(BuyEngine.Protection.FEES,new BuyEngine.Proof(Tri.UNKNOWN,"fee-gap","fee evidence unknown",Map.of("unknownFeeAsset","true")));
            var unknown=buy(m,g,registry,"1000",incomplete);
            eq(BuyEngine.Outcome.UNKNOWN,unknown.outcome(),"OR truth cannot bypass fee evidence");
            eq(null,unknown.proposedBuy(),"no proposal on independent unknown");
            var control=protections(Purpose.REAL);
            control.put(BuyEngine.Protection.BUY_DIRECTION,new BuyEngine.Proof(Tri.FALSE,"buy-off","direction closed",Map.of("buyEnabled","false")));
            var maGroup=group(Signals.Operator.AND,ma("ma",Indicators.ema(3),Indicators.sma(5),Position.closed(0)));
            var off=buy(m,maGroup,registry,"1000",control);
            eq(null,off.proposedBuy(),"buy off no proposal");yes(!off.nextStates().isEmpty(),"buy off still computes necessary continuous state");
            eq(n(1),allowed.economicBasis().occupied(),"proposal never mutates capacity");
            System.out.println("OBSERVED initialCapital1000/B1200 => no proposal; B1000+all proofs => one BUY_SLOT proposal; fees UNKNOWN => none");
        });
        run("same pure registry extension is usable without changing BUY_SLOT engine",()->{
            Market real=completed("10","12","14");
            AtomicInteger count=new AtomicInteger();var registry=Signals.builtins().register(flagDefinition(count));
            var g=group(Signals.Operator.AND,flag("new-handler",Tri.TRUE,null));
            var result=buy(real,g,registry,"1000",protections(Purpose.REAL));
            eq(BuyEngine.Outcome.BUY,result.outcome(),"new registered test-only handler dispatched");eq(1,count.get(),"actual registered evaluator ran once");
            Market historical=new Market(context(Purpose.BACKTEST,"history-run",real.context().evaluationAt()),real.candles());
            var historicalResult=buy(historical,g,registry,"1000",protections(Purpose.BACKTEST));
            eq(BuyEngine.Outcome.BUY,historicalResult.outcome(),"historical own fixed inputs");
            eq(null,historicalResult.proposedBuy().expiresBeforeScheduledAt(),"historical has no wall-clock expiry");
            var bad=protections(Purpose.BACKTEST);
            bad.put(BuyEngine.Protection.PUBLIC_ACCOUNT,new BuyEngine.Proof(Tri.TRUE,"wrong-real-proof","not admissible",Map.of("account","synthetic-real-account")));
            rejects(()->buy(historical,g,registry,"1000",bad),"simulation cannot read real account evidence");
        });
        run("BUY_SLOT joins six opportunities to the same economic and price basis",()->{
            Market m=completed("10","12","14");Context c=m.context();
            var registry=Signals.builtins().register(flagDefinition(new AtomicInteger()));
            var config=new BuyEngine.Config(c.fixedConfig(),"strategy-config-r01",
                    group(Signals.Operator.AND,flag("yes",Tri.TRUE,null)),List.of(
                    Opportunities.Rule.cooldown(d("30")),Opportunities.Rule.barInterval(n(1)),
                    Opportunities.Rule.currentBucket(n(1)),Opportunities.Rule.rolling(d("5"),n(1)),
                    Opportunities.Rule.gap(d("1")),Opportunities.Rule.nearby(BigDecimal.ZERO,n(1))));
            var e=economy(c,"1000",protections(Purpose.REAL));
            var raw=facts(c,List.of(),List.of(),List.of(),"100");
            var coherent=new Opportunities.Facts(raw.scope(),raw.fixedConfig(),e.revision(),raw.ownKey(),raw.ownProven(),
                    raw.coverage(),raw.firstFills(),raw.pending(),raw.refs(),raw.price(),raw.impacts());
            var allowed=BuyEngine.evaluate(config,m,Map.of(),coherent,e,registry,10000,c.evaluationAt()+15_000_000);
            eq(BuyEngine.Outcome.BUY,allowed.outcome(),"six independent empty-history/other sets permit one proposal");
            eq(6,allowed.opportunities().results().size(),"every enabled opportunity actually evaluated");
            var badRevision=BuyEngine.evaluate(config,m,Map.of(),raw,e,registry,10000,c.evaluationAt()+15_000_000);
            eq(null,badRevision.proposedBuy(),"cannot combine different PF fact revisions");
            var priceChanged=new Opportunities.Facts(coherent.scope(),coherent.fixedConfig(),coherent.revision(),coherent.ownKey(),
                    coherent.ownProven(),coherent.coverage(),coherent.firstFills(),coherent.pending(),coherent.refs(),
                    opportunityPrice(c,"101"),coherent.impacts());
            var badPrice=BuyEngine.evaluate(config,m,Map.of(),priceChanged,e,registry,10000,c.evaluationAt()+15_000_000);
            eq(null,badPrice.proposedBuy(),"price rules and candidate cannot use different prices");
            var p=coherent.price();
            var distinctPriceEvidence=new Opportunities.Price(p.scope(),p.use(),p.value(),p.businessAt(),p.knownAt(),
                    p.validUntil(),p.policyProven(),"different synthetic price evidence with same numeric value");
            var sameValueDifferentBasis=new Opportunities.Facts(coherent.scope(),coherent.fixedConfig(),coherent.revision(),
                    coherent.ownKey(),coherent.ownProven(),coherent.coverage(),coherent.firstFills(),coherent.pending(),
                    coherent.refs(),distinctPriceEvidence,coherent.impacts());
            var mismatchedBasis=BuyEngine.evaluate(config,m,Map.of(),sameValueDifferentBasis,e,registry,10000,c.evaluationAt()+15_000_000);
            eq(null,mismatchedBasis.proposedBuy(),"equal numeric prices cannot splice distinct actual evidence");
        });
        run("execution quote remains mandatory even with all opportunities absent",()->{
            Market m=completed("10","12","14");Context c=m.context();
            var registry=Signals.builtins().register(flagDefinition(new AtomicInteger()));
            var config=new BuyEngine.Config(c.fixedConfig(),"strategy-config-r01",
                    group(Signals.Operator.AND,flag("yes",Tri.TRUE,null)),List.of());
            var original=economy(c,"1000",protections(Purpose.REAL));long now=c.evaluationAt();
            var future=new Opportunities.Price(c.scope(),Opportunities.PriceUse.REAL_ASK,Opportunities.Ratio.of("100"),
                    now+1,now+1,now+2_000_000,true,"future synthetic quote");
            var expired=new Opportunities.Price(c.scope(),Opportunities.PriceUse.REAL_ASK,Opportunities.Ratio.of("100"),
                    now-1_000_000,now-500_000,now,true,"expired synthetic quote");
            var wrongUse=new Opportunities.Price(c.scope(),Opportunities.PriceUse.SIMULATED_COMPLETED_SECOND,
                    Opportunities.Ratio.of("100"),now-1_000_000,now-500_000,now+1_000_000,true,"wrong use for REAL");
            for(var price:List.of(future,expired,wrongUse)) {
                var bad=new BuyEngine.EconomicBasis(original.scope(),original.round(),original.revision(),original.frozenAt(),
                        original.initialCapital(),original.budget(),original.occupied(),original.target(),original.executionPrice(),
                        price,original.protections());
                var decision=BuyEngine.evaluate(config,m,Map.of(),null,bad,registry,10000,now+15_000_000);
                eq(null,decision.proposedBuy(),"invalid execution evidence cannot buy: "+price.evidence());
            }
            rejects(()->new BuyEngine.Proof(Tri.TRUE,"no-content","empty evidence",Map.of()),"affirmative proof needs actual fixture content");
        });
    }
}
