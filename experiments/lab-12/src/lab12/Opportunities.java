package lab12;

import java.math.*;
import java.util.*;
import static lab12.Inputs.*;

/** Six ordinary pure rules over one immutable P projection. No counters, timers or I/O. */
public final class Opportunities {
    private Opportunities() {}
    public enum Kind { COOLDOWN,BAR_INTERVAL,CURRENT_BUCKET_MAX,ROLLING_MAX,MIN_PRICE_GAP,NEARBY_MAX }
    public enum RefKind { VWAP,PENDING_QUOTE }
    public enum PriceUse { REAL_ASK,SIMULATED_COMPLETED_SECOND }
    public enum Domain { LATEST,HISTORY,PENDING,PRICE }

    /** value is seconds/minutes/gap/radius; count is bars/max, exactly as selected by kind. */
    public record Rule(Kind kind,boolean enabled,BigDecimal value,BigInteger count) {
        public Rule { Objects.requireNonNull(kind); }
        public Rule disabled() { return new Rule(kind,false,value,count); }
        public static Rule cooldown(BigDecimal seconds) { return new Rule(Kind.COOLDOWN,true,seconds,null); }
        public static Rule barInterval(BigInteger bars) { return new Rule(Kind.BAR_INTERVAL,true,null,bars); }
        public static Rule barInterval(long bars) { return barInterval(BigInteger.valueOf(bars)); }
        public static Rule currentBucket(BigInteger max) { return new Rule(Kind.CURRENT_BUCKET_MAX,true,null,max); }
        public static Rule currentBucket(long max) { return currentBucket(BigInteger.valueOf(max)); }
        public static Rule rolling(BigDecimal minutes,BigInteger max) { return new Rule(Kind.ROLLING_MAX,true,minutes,max); }
        public static Rule rolling(BigDecimal minutes,long max) { return rolling(minutes,BigInteger.valueOf(max)); }
        public static Rule gap(BigDecimal gap) { return new Rule(Kind.MIN_PRICE_GAP,true,gap,null); }
        public static Rule nearby(BigDecimal radius,BigInteger max) { return new Rule(Kind.NEARBY_MAX,true,radius,max); }
        public static Rule nearby(BigDecimal radius,long max) { return nearby(radius,BigInteger.valueOf(max)); }
    }
    public record Interval(long earliest,long latest) {
        public Interval { require(earliest<=latest,"Reversed time evidence"); }
        public static Interval at(long at) { return new Interval(at,at); }
    }
    public record FirstFill(String logicalBuyId,Interval at,String evidence) {
        public FirstFill { text(logicalBuyId);text(evidence); }
    }
    public record Pending(String logicalBuyId,Tri effectiveNotFirstFilled,String evidence) {
        public Pending { text(logicalBuyId);Objects.requireNonNull(effectiveNotFirstFilled);text(evidence); }
    }
    public record Ratio(BigInteger numerator,BigInteger denominator) implements Comparable<Ratio> {
        public Ratio {
            Objects.requireNonNull(numerator);Objects.requireNonNull(denominator);
            require(denominator.signum()>0,"Price denominator must be positive");
            BigInteger gcd=numerator.gcd(denominator); numerator=numerator.divide(gcd);denominator=denominator.divide(gcd);
        }
        public static Ratio of(String decimal) { return of(new BigDecimal(decimal)); }
        public static Ratio of(long n,long d) { return new Ratio(BigInteger.valueOf(n),BigInteger.valueOf(d)); }
        public static Ratio of(BigDecimal x) {
            return x.scale()<0 ? new Ratio(x.unscaledValue().multiply(BigInteger.TEN.pow(-x.scale())),BigInteger.ONE)
                    : new Ratio(x.unscaledValue(),BigInteger.TEN.pow(x.scale()));
        }
        public Ratio distance(Ratio other) { return new Ratio(numerator.multiply(other.denominator)
                .subtract(other.numerator.multiply(denominator)).abs(),denominator.multiply(other.denominator)); }
        public int compareTo(Ratio other) { return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator)); }
        public String toString() { return numerator+"/"+denominator; }
    }
    /** Applicability is the original owner's proved holding/pending evidence, not a display status. */
    public record PriceRef(String logicalBuyId,String referenceId,RefKind kind,Tri applicable,Ratio value,String evidence) {
        public PriceRef { text(logicalBuyId);text(referenceId);Objects.requireNonNull(kind);Objects.requireNonNull(applicable);text(evidence); }
    }
    /** validUntil is supplied by the actual price policy; this class invents no quote TTL. */
    public record Price(Scope scope,PriceUse use,Ratio value,long businessAt,long knownAt,long validUntil,
                        boolean policyProven,String evidence) {
        public Price { Objects.requireNonNull(scope);Objects.requireNonNull(use);text(evidence); }
        public boolean usableAt(Context c) {
            return value!=null&&value.numerator.signum()>0&&policyProven&&scope.equals(c.scope())&&
                    knownAt<=c.knownThrough()&&businessAt<=knownAt&&businessAt<=c.evaluationAt()&&
                    c.evaluationAt()<validUntil&&use==(c.scope().purpose()==Purpose.REAL?
                        PriceUse.REAL_ASK:PriceUse.SIMULATED_COMPLETED_SECOND);
        }
    }
    public record Coverage(boolean latestComplete,long historyFrom,long through,boolean historyComplete,
                           boolean pendingComplete,boolean refsComplete,String evidence) {
        public Coverage { text(evidence); }
        public static Coverage complete(long now) { return new Coverage(true,Long.MIN_VALUE,now,true,true,true,"synthetic complete scope projection"); }
    }
    public record Impact(Set<Domain> domains,String reason) {
        public Impact { domains=Set.copyOf(domains);text(reason); }
    }
    public record Facts(Scope scope,String fixedConfig,String revision,String ownKey,boolean ownProven,
                        Coverage coverage,List<FirstFill> firstFills,List<Pending> pending,List<PriceRef> refs,
                        Price price,List<Impact> impacts) {
        public Facts {
            Objects.requireNonNull(scope);text(fixedConfig);text(revision);Objects.requireNonNull(coverage);
            if(ownProven) text(ownKey);
            firstFills=List.copyOf(firstFills);pending=List.copyOf(pending);refs=List.copyOf(refs);impacts=List.copyOf(impacts);
        }
    }
    public record RuleResult(Kind kind,Tri triState,List<String> reasons,List<String> countedIds,Map<String,String> values) {
        public RuleResult { reasons=List.copyOf(reasons);countedIds=List.copyOf(countedIds);values=Map.copyOf(values); }
    }
    public record Result(Tri aggregate,List<RuleResult> results,Facts basis) {
        public Result { results=List.copyOf(results); }
    }

    public static void validate(List<Rule> rules) {
        var kinds=EnumSet.noneOf(Kind.class);
        for(Rule r:rules) {
            require(kinds.add(r.kind),"Duplicate opportunity kind");
            boolean counted=switch(r.kind) { case BAR_INTERVAL,CURRENT_BUCKET_MAX,ROLLING_MAX,NEARBY_MAX -> true;default -> false; };
            require(counted ? r.count!=null&&r.count.signum()>0 : r.count==null,"Invalid bars/max parameter");
            boolean valued=r.kind!=Kind.BAR_INTERVAL&&r.kind!=Kind.CURRENT_BUCKET_MAX;
            require(valued ? r.value!=null&&(r.kind==Kind.NEARBY_MAX?r.value.signum()>=0:r.value.signum()>0) : r.value==null,
                    "Invalid opportunity value parameter");
            if(r.kind==Kind.COOLDOWN||r.kind==Kind.ROLLING_MAX) {
                try { micros(r).toString(); }
                catch(ArithmeticException e) { throw new IllegalArgumentException("Time is not exactly representable in microseconds",e); }
            }
        }
    }

    public static Result evaluate(Context context,List<Rule> rules,Facts facts) {
        Objects.requireNonNull(context);validate(rules);
        List<Rule> enabled=rules.stream().filter(Rule::enabled).toList();
        if(enabled.isEmpty()) return new Result(Tri.TRUE,List.of(),facts); // No opportunity read is needed.
        if(facts==null||!context.scope().equals(facts.scope)||!context.fixedConfig().equals(facts.fixedConfig)||
                facts.coverage.through!=context.evaluationAt()) {
            var unknown=enabled.stream().map(r -> new RuleResult(r.kind,Tri.UNKNOWN,
                    List.of("Missing or mismatched scope/config/current fact boundary"),List.of(),Map.of())).toList();
            return new Result(Tri.UNKNOWN,unknown,facts);
        }
        var n=new Normalized(context,facts); // Same identity reconciliation and differences for every enabled rule.
        var results=new ArrayList<RuleResult>();
        for(Rule r:enabled) results.add(switch(r.kind) {
            case COOLDOWN,BAR_INTERVAL -> recent(context,facts,n,r);
            case CURRENT_BUCKET_MAX,ROLLING_MAX -> count(context,facts,n,r);
            case MIN_PRICE_GAP,NEARBY_MAX -> prices(context,facts,n,r);
        });
        return new Result(and(results.stream().map(RuleResult::triState).toList()),results,facts);
    }

    private static final class Normalized {
        final Map<String,FirstFill> fills=new TreeMap<>();
        final Map<String,Pending> pending=new TreeMap<>();
        final Map<RefKey,PriceRef> refs=new TreeMap<>();
        final Map<RefKey,Ratio> distances=new TreeMap<>();
        final Set<String> fillConflicts=new TreeSet<>(),pendingConflicts=new TreeSet<>();
        final Set<RefKey> refConflicts=new TreeSet<>();
        final List<String> timeReasons=new ArrayList<>(),pendingReasons=new ArrayList<>(),priceReasons=new ArrayList<>();
        final boolean legalPrice;
        Normalized(Context c,Facts f) {
            for(FirstFill x:f.firstFills) {
                FirstFill old=fills.putIfAbsent(x.logicalBuyId,x);
                if(old!=null&&!Objects.equals(old.at,x.at)) fillConflicts.add(x.logicalBuyId);
            }
            for(Pending x:f.pending) {
                Pending old=pending.putIfAbsent(x.logicalBuyId,x);
                if(old!=null&&old.effectiveNotFirstFilled!=x.effectiveNotFirstFilled) pendingConflicts.add(x.logicalBuyId);
                if(x.effectiveNotFirstFilled==Tri.TRUE&&fills.containsKey(x.logicalBuyId)) {
                    fillConflicts.add(x.logicalBuyId);pendingConflicts.add(x.logicalBuyId);
                }
            }
            for(String id:fillConflicts) { fills.remove(id);timeReasons.add("Conflicting first-fill identity: "+id); }
            for(String id:pendingConflicts) { pending.remove(id);pendingReasons.add("Conflicting pending identity: "+id); }
            for(var it=fills.entrySet().iterator();it.hasNext();) {
                FirstFill x=it.next().getValue();
                if(x.at==null||x.at.latest>c.evaluationAt()) {
                    timeReasons.add("Unknown/future first-fill time: "+x.logicalBuyId);it.remove();
                }
            }
            for(Pending x:pending.values()) if(x.effectiveNotFirstFilled==Tri.UNKNOWN&&
                    !(f.ownProven&&x.logicalBuyId.equals(f.ownKey)))
                pendingReasons.add("Unknown pending applicability: "+x.logicalBuyId);
            for(PriceRef x:f.refs) {
                RefKey key=refKey(x);
                PriceRef old=refs.putIfAbsent(key,x);
                if(old!=null&&(old.kind!=x.kind||old.applicable!=x.applicable||!Objects.equals(old.value,x.value))) refConflicts.add(key);
            }
            for(RefKey key:refConflicts) {
                PriceRef x=refs.get(key);
                refs.put(key,new PriceRef(x.logicalBuyId,x.referenceId,x.kind,Tri.UNKNOWN,null,x.evidence));
                priceReasons.add("Conflicting price reference: "+key);
            }
            Price p=f.price;
            legalPrice=p!=null&&p.usableAt(c);
            if(legalPrice) for(var e:refs.entrySet()) {
                PriceRef ref=e.getValue();
                if(ref.value!=null&&ref.value.numerator.signum()>0) distances.put(e.getKey(),p.value.distance(ref.value));
            }
        }
    }

    private static RuleResult recent(Context c,Facts f,Normalized n,Rule r) {
        var reasons=new ArrayList<String>();var values=base(c,f,r);var ids=new TreeSet<String>();
        boolean cooldown=r.kind==Kind.COOLDOWN;
        boolean latestAffected=affected(f,Domain.LATEST,reasons);
        boolean known=f.ownProven&&f.coverage.latestComplete&&n.timeReasons.isEmpty()&&!latestAffected;
        reasons.addAll(n.timeReasons);
        if(!f.ownProven) reasons.add("Unproved own mapping");
        if(cooldown) {
            reasons.addAll(n.pendingReasons);
            boolean pendingAffected=affected(f,Domain.PENDING,reasons);
            known&=f.coverage.pendingComplete&&n.pendingReasons.isEmpty()&&!pendingAffected;
            if(f.ownProven&&!pendingAffected) for(Pending p:n.pending.values())
                if(p.effectiveNotFirstFilled==Tri.TRUE&&!p.logicalBuyId.equals(f.ownKey)) ids.add(p.logicalBuyId);
            if(!ids.isEmpty()) return result(r,Tri.FALSE,reasons,"WAIT_FIRST_FILL",ids,values);
        }
        if(n.fills.isEmpty()||latestAffected) return result(r,known?Tri.TRUE:Tri.UNKNOWN,reasons,
                known?"Proved no first fill":"Latest first-fill coverage/time unproved",ids,values);
        long earliest=Long.MIN_VALUE,latest=Long.MIN_VALUE;
        for(FirstFill fill:n.fills.values()) { earliest=Math.max(earliest,fill.at.earliest);latest=Math.max(latest,fill.at.latest); }
        values.put("latestFirstFillEarliest",Long.toString(earliest));values.put("latestFirstFillLatest",Long.toString(latest));
        BigInteger minimum,maximum,threshold;
        if(cooldown) {
            minimum=bi(c.evaluationAt()).subtract(bi(latest));maximum=bi(c.evaluationAt()).subtract(bi(earliest));threshold=micros(r);
            values.put("durationUs",threshold.toString());
        } else {
            BigInteger nowBucket=bi(Math.floorDiv(c.evaluationAt(),STEP));
            minimum=nowBucket.subtract(bi(Math.floorDiv(latest,STEP)));maximum=nowBucket.subtract(bi(Math.floorDiv(earliest,STEP)));threshold=r.count;
            values.put("nowBucket",nowBucket.toString());
        }
        values.put("minimumElapsedOrBuckets",minimum.toString());values.put("maximumElapsedOrBuckets",maximum.toString());
        // A proved recent fill is a sufficient failure even if an additional, later fill is not yet covered.
        if(maximum.compareTo(threshold)<0) return result(r,Tri.FALSE,reasons,"Proved insufficient interval",ids,values);
        Tri answer=known&&minimum.compareTo(threshold)>=0?Tri.TRUE:Tri.UNKNOWN;
        return result(r,answer,reasons,answer==Tri.TRUE?"Interval satisfied":"Coverage/time interval cannot prove the comparison",ids,values);
    }

    private static RuleResult count(Context c,Facts f,Normalized n,Rule r) {
        var reasons=new ArrayList<String>();var values=base(c,f,r);var ids=new TreeSet<String>();
        BigInteger now=bi(c.evaluationAt());
        boolean rolling=r.kind==Kind.ROLLING_MAX;
        BigInteger left=rolling?now.subtract(micros(r)):bi(Math.floorDiv(c.evaluationAt(),STEP)).multiply(bi(STEP));
        values.put("left",left.toString());values.put("leftInclusive",Boolean.toString(!rolling));values.put("rightInclusive",now.toString());
        BigInteger firstIncluded=rolling?left.add(BigInteger.ONE):left;
        boolean known=f.ownProven&&f.coverage.through==c.evaluationAt()&&f.coverage.historyComplete&&
                bi(f.coverage.historyFrom).compareTo(firstIncluded)<=0&&f.coverage.pendingComplete&&
                n.timeReasons.isEmpty()&&n.pendingReasons.isEmpty();
        boolean historyAffected=affected(f,Domain.HISTORY,reasons),pendingAffected=affected(f,Domain.PENDING,reasons);
        known&=!historyAffected&&!pendingAffected;
        reasons.addAll(n.timeReasons);reasons.addAll(n.pendingReasons);
        if(!historyAffected) for(FirstFill fill:n.fills.values()) {
            if(bi(fill.at.earliest).compareTo(firstIncluded)>=0) ids.add(fill.logicalBuyId);
            else if(bi(fill.at.latest).compareTo(firstIncluded)>=0) { known=false;reasons.add("First-fill interval crosses window boundary: "+fill.logicalBuyId); }
        }
        if(!pendingAffected) for(Pending p:n.pending.values())
            if(p.effectiveNotFirstFilled==Tri.TRUE&&(!f.ownProven||!p.logicalBuyId.equals(f.ownKey))) ids.add(p.logicalBuyId);
        if(f.ownProven) ids.add(f.ownKey);else reasons.add("Unproved own mapping; own contributes no invented distinct lower bound");
        values.put("countLowerBound",Integer.toString(ids.size()));
        if(bi(ids.size()).compareTo(r.count)>0) return result(r,Tri.FALSE,reasons,"Proved distinct count exceeds maximum",ids,values);
        return result(r,known?Tri.TRUE:Tri.UNKNOWN,reasons,known?"Complete count within maximum":"Required count coverage/identity unproved",ids,values);
    }

    private static RuleResult prices(Context c,Facts f,Normalized n,Rule r) {
        var reasons=new ArrayList<String>();var values=base(c,f,r);var near=new TreeSet<String>();
        boolean gap=r.kind==Kind.MIN_PRICE_GAP;
        boolean priceAffected=affected(f,Domain.PRICE,reasons);
        boolean known=f.ownProven&&f.coverage.refsComplete&&!priceAffected;
        reasons.addAll(n.priceReasons);
        if(!n.legalPrice) return result(r,Tri.UNKNOWN,reasons,"Missing/invalid original-purpose reference price or policy evidence",near,values);
        if(priceAffected) return result(r,Tri.UNKNOWN,reasons,"Published price-fact impact invalidates this projection",near,values);
        values.put("proposedPrice",f.price.value.toString());
        Ratio threshold=Ratio.of(r.value);var uncertainIds=new TreeSet<String>();var violations=new TreeSet<String>();
        for(var entry:n.refs.entrySet()) {
            PriceRef ref=entry.getValue();
            if(f.ownProven&&ref.logicalBuyId.equals(f.ownKey)) continue;
            if(ref.applicable==Tri.FALSE) continue;
            Ratio distance=n.distances.get(entry.getKey());
            if(distance!=null) values.put("distance["+entry.getKey()+"]",distance.toString());
            if(ref.applicable==Tri.TRUE&&distance!=null) {
                if(gap&&distance.compareTo(threshold)<0) violations.add(ref.logicalBuyId);
                if(!gap&&distance.compareTo(threshold)<=0) near.add(ref.logicalBuyId);
            } else {
                // An uncertain applicability whose known price is outside the tested region cannot change this rule.
                boolean cannotAffect=distance!=null&&(gap?distance.compareTo(threshold)>=0:distance.compareTo(threshold)>0);
                reasons.add("Unproved reference applicability/value: "+entry.getKey()+
                        (cannotAffect?"; this comparison is invariant":"; retain original uncertainty"));
                if(!cannotAffect) uncertainIds.add(ref.logicalBuyId);
            }
        }
        if(gap) {
            if(f.ownProven&&!violations.isEmpty()) return result(r,Tri.FALSE,reasons,"Proved price gap violation",violations,values);
            known&=uncertainIds.isEmpty();
            if(!uncertainIds.isEmpty()) reasons.add("Unproved applicable price references: "+uncertainIds);
            return result(r,known?Tri.TRUE:Tri.UNKNOWN,reasons,known?"All applicable gaps satisfied":"Price reference/identity coverage unproved",violations,values);
        }
        uncertainIds.removeAll(near); // A second unknown quote cannot count the same already-near buy twice.
        if(!uncertainIds.isEmpty()) { known=false;reasons.add("Unknown nearby membership: "+uncertainIds); }
        if(f.ownProven) near.add(f.ownKey);else known=false;
        values.put("countLowerBound",Integer.toString(near.size()));
        if(bi(near.size()).compareTo(r.count)>0) return result(r,Tri.FALSE,reasons,"Proved distinct nearby count exceeds maximum",near,values);
        return result(r,known?Tri.TRUE:Tri.UNKNOWN,reasons,known?"Complete nearby count within maximum":"Nearby coverage/identity unproved",near,values);
    }

    private static boolean affected(Facts f,Domain domain,List<String> reasons) {
        boolean affected=false;
        for(Impact impact:f.impacts) if(impact.domains.contains(domain)) { affected=true;reasons.add(impact.reason); }
        return affected;
    }
    private static Map<String,String> base(Context c,Facts f,Rule r) {
        var values=new LinkedHashMap<String,String>();values.put("now",Long.toString(c.evaluationAt()));values.put("factRevision",f.revision);
        values.put("coverageEvidence",f.coverage.evidence);
        if(r.value!=null) values.put("parameter",r.value.toPlainString());if(r.count!=null) values.put("barsOrMax",r.count.toString());
        return values;
    }
    private static RuleResult result(Rule r,Tri tri,List<String> reasons,String reason,Collection<String> ids,Map<String,String> values) {
        var all=new ArrayList<>(reasons);all.add(reason);return new RuleResult(r.kind,tri,all,new ArrayList<>(ids),values);
    }
    private static BigInteger micros(Rule r) { return r.value.multiply(BigDecimal.valueOf(r.kind==Kind.COOLDOWN?1_000_000L:60_000_000L)).toBigIntegerExact(); }
    private static BigInteger bi(long n) { return BigInteger.valueOf(n); }
    private record RefKey(String buy,String reference) implements Comparable<RefKey> {
        public int compareTo(RefKey other) { int first=buy.compareTo(other.buy);return first!=0?first:reference.compareTo(other.reference); }
    }
    private static RefKey refKey(PriceRef r) { return new RefKey(r.logicalBuyId,r.referenceId); }
}
