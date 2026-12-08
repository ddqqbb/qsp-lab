package lab12;

import java.math.*;
import java.util.*;
import static lab12.Inputs.*;

/** Ordinary pure indicator functions and a disposable cache owned by one fixed round. */
public final class Indicators {
    private Indicators() {}
    public static final Version EMA=new Version("EMA","ema-r01");
    public static final Version SMA=new Version("SMA","sma-r01");
    public record Spec(Version version,BigInteger n,Field field) {
        public Spec {
            Objects.requireNonNull(version);Objects.requireNonNull(n);Objects.requireNonNull(field);
            require(n.signum()>0,"Indicator n must be positive");require(isPrice(field),"MA requires an OHLC field");
        }
    }
    public static Spec ema(long n) { return new Spec(EMA,BigInteger.valueOf(n),Field.CLOSE); }
    public static Spec sma(long n) { return new Spec(SMA,BigInteger.valueOf(n),Field.CLOSE); }
    public record StateKey(Scope scope,Version version,BigInteger n,Field field,String sequence,
                           long allowedFrom,String calculationEpoch) {}
    public static StateKey key(Context c,Spec s) {
        return new StateKey(c.scope(),s.version(),s.n(),s.field(),c.sequence(),c.allowedFrom(),c.calculationEpoch());
    }
    /** A committed predecessor is a trust boundary, not a recursively copied audit history. */
    public record Predecessor(StateKey key,long lastCompleted,int seedCount,BigDecimal seedSum,
                              BigDecimal value,long revision,String round,String cutoff) {}
    /** Actual new input values and the exact predecessor values, never a hash-only provenance. */
    public record Evidence(Predecessor prior,List<Reading> additions,String round,String cutoff) {
        public Evidence { additions=List.copyOf(additions);text(round);text(cutoff); }
    }
    public record State(StateKey key,String format,long lastCompleted,int seedCount,BigDecimal seedSum,
                        BigDecimal value,List<Reading> window,Evidence evidence,long revision) {
        public State { window=List.copyOf(window);Objects.requireNonNull(key);Objects.requireNonNull(evidence); }
    }
    public record Basis(Context context,Spec spec,Position position,State prior,List<Reading> reads,
                        BigDecimal alpha,int samples) {
        public Basis { reads=List.copyOf(reads); }
    }
    public record Result(BigDecimal value,Reason reason,Basis basis) {
        public Result {
            require((value==null)==(reason!=null),"Indicator result must be a value or an explicit failure");
            Objects.requireNonNull(basis);
        }
        public boolean known() { return reason==null; }
    }
    public record Descriptor(String code,Version version,String description) {
        public Descriptor { text(code);Objects.requireNonNull(version);text(description); }
    }
    @FunctionalInterface public interface Evaluator { Result evaluate(Session session,Spec spec,Position position); }
    public record Algorithm(Descriptor descriptor,Evaluator evaluator) {
        public Algorithm { Objects.requireNonNull(descriptor);Objects.requireNonNull(evaluator); }
    }
    public static final class Registry {
        private final Map<Version,Algorithm> algorithms;
        public Registry(List<Algorithm> entries) {
            var byVersion=new LinkedHashMap<Version,Algorithm>();var byCode=new HashMap<String,String>();
            var componentCodes=new HashMap<String,String>();
            for(var a:entries) {
                Descriptor d=a.descriptor();
                require(byVersion.putIfAbsent(d.version(),a)==null,"Duplicate indicator version");
                String component=byCode.putIfAbsent(d.code(),d.version().component());
                require(component==null||component.equals(d.version().component()),"Indicator code reused by another component");
                String code=componentCodes.putIfAbsent(d.version().component(),d.code());
                require(code==null||code.equals(d.code()),"Versions of one component must retain their code");
            }
            algorithms=Collections.unmodifiableMap(byVersion);
        }
        public void validate(Spec s) { require(algorithms.containsKey(s.version()),"Unsupported indicator version: "+s.version()); }
        public List<Algorithm> algorithms() { return List.copyOf(algorithms.values()); }
        public List<Descriptor> descriptors() { return algorithms.values().stream().map(Algorithm::descriptor).toList(); }
    }
    public static Registry standard() {
        return new Registry(List.of(
                new Algorithm(new Descriptor("IND-01",EMA,"Exact seed; decimal-r01 EMA; completed-state only"),Session::ema),
                new Algorithm(new Descriptor("IND-02",SMA,"Exact consecutive window sum; one decimal-r01 division"),Session::sma)));
    }
    public static void validate(Spec s) { standard().validate(s); }

    public static final class Session {
        private final Market market;
        private final Map<StateKey,State> prior;
        private final Registry registry;
        private final int budget;
        private int used,computations;
        private final Map<Request,Result> results=new HashMap<>();
        private final Map<ReadKey,Reading> reads=new HashMap<>();
        private final Map<StateKey,NavigableMap<Long,Point>> intermediate=new HashMap<>();
        private final Map<StateKey,State> next=new LinkedHashMap<>();
        private final Map<StateKey,Reason> priorChecked=new HashMap<>();
        private record Request(Spec spec,Position position) {}
        private record ReadKey(long open,boolean forming,Field field) {}
        /** Private mutable construction buffer; only frozen copies leave the session. */
        private static final class Trace {
            final State boundary;final List<Reading> additions=new ArrayList<>();
            Trace(State boundary) { this.boundary=boundary; }
        }
        private static final class Point {
            final long at;final int count;final BigDecimal sum,value;final Trace trace;final int end;
            State frozen;
            Point(long at,int count,BigDecimal sum,BigDecimal value,Trace trace,int end) {
                this.at=at;this.count=count;this.sum=sum;this.value=value;this.trace=trace;this.end=end;
            }
        }
        public Session(Market market,Map<StateKey,State> trustedPrior,int resourceBudget) {
            this(market,trustedPrior,resourceBudget,standard());
        }
        public Session(Market market,Map<StateKey,State> trustedPrior,int resourceBudget,Registry registry) {
            this.market=Objects.requireNonNull(market);prior=Map.copyOf(trustedPrior);this.registry=Objects.requireNonNull(registry);
            require(resourceBudget>0,"A positive per-round resource budget is required");budget=resourceBudget;
            for(var e:prior.entrySet()) require(e.getKey().equals(e.getValue().key()),"Mismatched prior identity");
        }
        public Market market() { return market; }
        public Registry registry() { return registry; }
        public int computations() { return computations; }
        public int readsPerformed() { return used; }
        public Map<StateKey,State> nextStates() { return Map.copyOf(next); }
        public Result evaluate(Spec spec,Position position) {
            registry.validate(spec);Objects.requireNonNull(position);
            return results.computeIfAbsent(new Request(spec,position), _ -> {
                computations++;
                // An unexpected extension exception aborts this evaluation; it is not an
                // ordinary UNKNOWN that another true OR member may override.
                return registry.algorithms.get(spec.version()).evaluator().evaluate(this,spec,position);
            });
        }
        private Result failure(Spec spec,Position pos,Reason why,List<Reading> actual,BigDecimal alpha,int count) {
            return new Result(null,why,new Basis(market.context(),spec,pos,basisState(spec,pos),actual,alpha,count));
        }
        private Result answer(Spec spec,Position pos,BigDecimal value,List<Reading> actual,BigDecimal alpha,int count) {
            return new Result(value,value==null?Reason.INSUFFICIENT_RANGE:null,
                    new Basis(market.context(),spec,pos,basisState(spec,pos),actual,alpha,count));
        }
        private State basisState(Spec spec,Position pos) {
            StateKey k=key(market.context(),spec);
            if(spec.version().equals(SMA)) return null; // The complete selected window is in Basis.reads.
            var points=intermediate.get(k);
            if(points!=null) try {
                long target=pos.openAt(market.context());
                var p=points.floorEntry(pos.forming()?Math.subtractExact(target,STEP):target);
                if(p!=null)return freeze(k,p.getValue());
            } catch(ArithmeticException ignored) { /* The original failure retains its original predecessor. */ }
            return prior.get(k);
        }
        private Reading read(long open,boolean forming,Field field) {
            ReadKey k=new ReadKey(open,forming,field);
            Reading existing=reads.get(k);if(existing!=null)return existing;
            if(used>=budget) return new Reading(open,null,null,Reason.RESOURCE_LIMIT);
            used++;Reading r=market.read(open,forming,field);reads.put(k,r);return r;
        }
        private long first() {
            BigInteger step=BigInteger.valueOf(STEP),from=BigInteger.valueOf(market.context().allowedFrom());
            BigInteger floor=BigInteger.valueOf(Math.floorDiv(market.context().allowedFrom(),STEP)).multiply(step);
            return (floor.equals(from)?floor:floor.add(step)).longValueExact();
        }
        private Reason verifyPrior(StateKey k,int n) {
            if(priorChecked.containsKey(k)) return priorChecked.get(k);
            State s=prior.get(k);Reason reason=null;
            if(s!=null) {
                if(!s.format().equals("ma-state-r01") || s.seedCount()<1 || s.seedCount()>n || s.seedSum()==null ||
                        Math.floorMod(s.lastCompleted(),STEP)!=0 || s.lastCompleted()<first() ||
                        s.lastCompleted()>=Math.floorDiv(market.context().evaluationAt(),STEP)*STEP ||
                        (s.seedCount()<n)!=(s.value()==null)) reason=Reason.UNPROVED_STATE;
                // Historical compatibility is certified by the trusted input boundary. Check
                // any currently visible head/window, without rescanning the old audit history.
                for(Reading old:s.window()) {
                    Candle now=market.candles().get(old.openAt());
                    if(now!=null&&!now.equals(old.candle())) { reason=Reason.CONFLICT;break; }
                }
            }
            priorChecked.put(k,reason);return reason;
        }
        private NavigableMap<Long,Point> states(StateKey k) {
            return intermediate.computeIfAbsent(k,_ -> {
                var map=new TreeMap<Long,Point>();State old=prior.get(k);
                if(old!=null) {
                    Point p=new Point(old.lastCompleted(),old.seedCount(),old.seedSum(),old.value(),new Trace(old),0);
                    p.frozen=old;map.put(p.at,p);
                }
                return map;
            });
        }
        private static Predecessor predecessor(State s) {
            return s==null?null:new Predecessor(s.key(),s.lastCompleted(),s.seedCount(),s.seedSum(),s.value(),
                    s.revision(),s.evidence().round(),s.evidence().cutoff());
        }
        private State state(StateKey k,long at,int count,BigDecimal sum,BigDecimal value,List<Reading> window,
                            State base,List<Reading> additions) {
            long revision=prior.containsKey(k)?Math.addExact(prior.get(k).revision(),1):1;
            return new State(k,"ma-state-r01",at,count,sum,value,window,
                    new Evidence(predecessor(base),additions,market.context().round(),market.context().cutoff()),revision);
        }
        private State freeze(StateKey k,Point p) {
            if(p.frozen==null) {
                var additions=p.trace.additions.subList(0,p.end);
                p.frozen=state(k,p.at,p.count,p.sum,p.value,List.of(additions.getLast()),p.trace.boundary,additions);
            }
            return p.frozen;
        }
        private void propose(StateKey k,Point p) {
            if(p!=null)propose(freeze(k,p));
        }
        private void propose(State s) {
            State old=prior.get(s.key());
            if(old!=null&&s.lastCompleted()<=old.lastCompleted()) return;
            State current=next.get(s.key());
            if(current==null||s.lastCompleted()>current.lastCompleted())next.put(s.key(),s);
            else if(s.lastCompleted()==current.lastCompleted())
                require(Objects.equals(s.value(),current.value())&&s.seedSum().compareTo(current.seedSum())==0,
                        "Conflicting proposed indicator state");
        }
        private int size(Spec spec) { return spec.n().intValueExact(); }
        private Result ema(Spec spec,Position pos) {
            final int n;final long target;
            try { n=size(spec);target=pos.openAt(market.context()); }
            catch(ArithmeticException e) { return failure(spec,pos,Reason.RESOURCE_LIMIT,List.of(),null,0); }
            StateKey k=key(market.context(),spec);Reason bad=verifyPrior(k,n);
            if(bad!=null)return failure(spec,pos,bad,List.of(),null,0);
            BigDecimal alpha=BigDecimal.valueOf(2).divide(new BigDecimal(spec.n().add(BigInteger.ONE)),DECIMAL_R01);
            long completed=pos.forming()?Math.subtractExact(target,STEP):target;
            var known=states(k);var floor=known.floorEntry(completed);Point current=floor==null?null:floor.getValue();
            Trace trace=current==null?new Trace(null):current.trace;
            long start=current==null?first():Math.addExact(current.at,STEP);
            var actual=new ArrayList<Reading>();
            for(long at=start;at<=completed;) {
                Reading r=read(at,false,spec.field());actual.add(r);
                if(!r.known()) {
                    propose(k,current);return failure(spec,pos,r.reason(),actual,alpha,current==null?0:current.count);
                }
                int count=current==null?0:current.count;BigDecimal sum=current==null?BigDecimal.ZERO:current.sum;
                BigDecimal value=current==null?null:current.value;
                if(count<n) {
                    count++;sum=sum.add(r.value());
                    if(count==n)value=sum.divide(new BigDecimal(spec.n()),DECIMAL_R01);
                } else value=alpha.multiply(r.value()).add(BigDecimal.ONE.subtract(alpha).multiply(value)).round(DECIMAL_R01);
                trace.additions.add(r);current=new Point(at,count,sum,value,trace,trace.additions.size());
                known.put(at,current);
                if(at==completed)break;at=Math.addExact(at,STEP);
            }
            propose(k,current);
            if(target<first())return failure(spec,pos,Reason.INSUFFICIENT_RANGE,actual,alpha,0);
            if(!pos.forming())return answer(spec,pos,current==null?null:current.value,actual,alpha,current==null?0:current.count);
            Reading forming=read(target,true,spec.field());actual.add(forming);
            if(!forming.known())return failure(spec,pos,forming.reason(),actual,alpha,current==null?0:current.count);
            int count=current==null?0:current.count;BigDecimal value=null;
            if(count==n)value=alpha.multiply(forming.value()).add(BigDecimal.ONE.subtract(alpha).multiply(current.value)).round(DECIMAL_R01);
            else if(count==n-1)value=(current==null?BigDecimal.ZERO:current.sum).add(forming.value())
                    .divide(new BigDecimal(spec.n()),DECIMAL_R01);
            return answer(spec,pos,value,actual,alpha,Math.min(n,count+1));
        }
        private Result sma(Spec spec,Position pos) {
            final int n;final long target;
            try { n=size(spec);target=pos.openAt(market.context()); }
            catch(ArithmeticException e) { return failure(spec,pos,Reason.RESOURCE_LIMIT,List.of(),null,0); }
            StateKey k=key(market.context(),spec);
            // SMA can reconstruct its selected exact window independently of unrelated old gaps.
            List<Reading> selected=window(spec,target,pos.forming(),n);
            if(!pos.forming()&&!selected.isEmpty()&&selected.stream().allMatch(Reading::known)) {
                BigDecimal sum=sum(selected);
                propose(state(k,target,selected.size(),sum,
                        selected.size()==n?sum.divide(new BigDecimal(spec.n()),DECIMAL_R01):null,
                        selected,null,selected));
            }
            for(Reading r:selected)if(!r.known())return failure(spec,pos,r.reason(),selected,null,selected.size());
            if(selected.size()!=n)return failure(spec,pos,Reason.INSUFFICIENT_RANGE,selected,null,selected.size());
            return answer(spec,pos,sum(selected).divide(new BigDecimal(spec.n()),DECIMAL_R01),selected,null,n);
        }
        private List<Reading> window(Spec spec,long target,boolean forming,int n) {
            var out=new ArrayList<Reading>();if(target<first())return out;
            BigInteger earliest=BigInteger.valueOf(target).subtract(spec.n().subtract(BigInteger.ONE).multiply(BigInteger.valueOf(STEP)));
            long start=earliest.max(BigInteger.valueOf(first())).longValueExact();
            for(long at=start;at<=target;) {
                Reading r=read(at,forming&&at==target,spec.field());out.add(r);
                if(!r.known()||at==target)break;at=Math.addExact(at,STEP);
            }
            return List.copyOf(out);
        }
        private static BigDecimal sum(List<Reading> xs) {
            BigDecimal total=BigDecimal.ZERO;for(Reading x:xs)total=total.add(x.value());return total;
        }
    }
}
