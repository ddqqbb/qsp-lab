package lab12;

import java.math.*;
import java.util.*;

/** Immutable, synthetic projection of the fixed Market/round public inputs; no I/O. */
public final class Inputs {
    private Inputs() {}
    public static final long STEP=900_000_000L;
    public static final MathContext DECIMAL_R01=new MathContext(34,RoundingMode.HALF_EVEN);
    public enum Tri { TRUE,FALSE,UNKNOWN }
    public enum Purpose { REAL,SHADOW,BACKTEST }
    public enum Field { OPEN,HIGH,LOW,CLOSE,QUOTE,TAKER_QUOTE }
    public enum Reason { INSUFFICIENT_RANGE,GAP,CONFLICT,INVALID_FIELD,CLOCK_UNCERTAIN,
        INCOMPATIBLE,CONTENT_GONE,RESOURCE_LIMIT,CALCULATION_ERROR,UNPROVED_STATE,ZERO_QUOTE_VOLUME }
    public record Scope(Purpose purpose,String run,String symbol) {
        public Scope { Objects.requireNonNull(purpose);text(run);text(symbol); }
    }
    public record Version(String component,String algorithm) {
        public Version { text(component);text(algorithm); }
    }
    public record Context(Scope scope,String round,String fixedConfig,long evaluationAt,long knownThrough,
            long allowedFrom,String sequence,String calculationEpoch,String cutoff,
            long executionEpoch,long controlGeneration,long applicationRevision) {
        public Context {
            Objects.requireNonNull(scope);text(round);text(fixedConfig);text(sequence);text(calculationEpoch);text(cutoff);
            require(knownThrough<=evaluationAt,"Known boundary cannot be in the future");
        }
    }
    public record Position(boolean forming,BigInteger offset) {
        public Position {
            require(forming?offset==null:offset!=null&&offset.signum()>=0,"Invalid position");
        }
        public static Position formingNow() { return new Position(true,null); }
        public static Position closed(long offset) { return new Position(false,BigInteger.valueOf(offset)); }
        public long openAt(Context c) {
            BigInteger open=BigInteger.valueOf(Math.floorDiv(c.evaluationAt,STEP)).multiply(BigInteger.valueOf(STEP));
            if(!forming) open=open.subtract(offset.add(BigInteger.ONE).multiply(BigInteger.valueOf(STEP)));
            return open.longValueExact();
        }
    }
    public record Candle(long openAt,boolean completed,long contentThrough,long knownAt,
            String contentId,long revision,String qualityRef,boolean covered,
            Map<Field,BigDecimal> values,Map<Field,Reason> unavailable) {
        public Candle {
            text(contentId);text(qualityRef);values=Map.copyOf(values);unavailable=Map.copyOf(unavailable);
            require(Math.floorMod(openAt,STEP)==0,"Candle is not on the exact grid");
            for(Field f:values.keySet()) require(!unavailable.containsKey(f),"Value and failure cannot coexist");
        }
    }
    public record Reading(long openAt,Candle candle,BigDecimal value,Reason reason) {
        public boolean known() { return reason==null; }
    }
    public record Market(Context context,NavigableMap<Long,Candle> candles) {
        public Market {
            Objects.requireNonNull(context);
            var copy=new TreeMap<Long,Candle>();
            for(var e:candles.entrySet()) {
                require(e.getKey()==e.getValue().openAt,"Mismatched candle identity");copy.put(e.getKey(),e.getValue());
            }
            candles=Collections.unmodifiableNavigableMap(copy);
        }
        public Reading read(long open,boolean forming,Field field) {
            if(open<context.allowedFrom) return new Reading(open,null,null,Reason.INSUFFICIENT_RANGE);
            Candle bar=candles.get(open);
            if(bar==null) return new Reading(open,null,null,Reason.GAP);
            long end;
            try { end=Math.addExact(open,STEP); }
            catch(ArithmeticException e) { return new Reading(open,bar,null,Reason.RESOURCE_LIMIT); }
            if(bar.knownAt>context.knownThrough || bar.contentThrough>context.knownThrough ||
                    bar.contentThrough>context.evaluationAt || bar.contentThrough<open)
                return new Reading(open,bar,null,Reason.CLOCK_UNCERTAIN);
            if(!bar.covered || (!forming && (!bar.completed || end>context.evaluationAt || bar.contentThrough<end))
                    || (forming && (open!=Math.floorDiv(context.evaluationAt,STEP)*STEP || bar.completed)))
                return new Reading(open,bar,null,Reason.GAP);
            if(bar.unavailable.containsKey(field)) return new Reading(open,bar,null,bar.unavailable.get(field));
            BigDecimal value=bar.values.get(field);
            if(value==null || (isPrice(field)?value.signum()<=0:value.signum()<0))
                return new Reading(open,bar,null,Reason.INVALID_FIELD);
            return new Reading(open,bar,value,null);
        }
        public Reading read(Position p,Field field) {
            try { return read(p.openAt(context),p.forming,field); }
            catch(ArithmeticException e) { return new Reading(0,null,null,Reason.RESOURCE_LIMIT); }
        }
    }
    public static boolean isPrice(Field f) { return f!=Field.QUOTE&&f!=Field.TAKER_QUOTE; }
    public static void require(boolean ok,String why) { if(!ok) throw new IllegalArgumentException(why); }
    public static void text(String value) { require(value!=null&&!value.isBlank(),"Missing identity"); }
    public static Tri and(Collection<Tri> xs) {
        if(xs.contains(Tri.FALSE)) return Tri.FALSE;
        return xs.contains(Tri.UNKNOWN)?Tri.UNKNOWN:Tri.TRUE;
    }
    public static Tri or(Collection<Tri> xs) {
        if(xs.contains(Tri.TRUE)) return Tri.TRUE;
        return xs.contains(Tri.UNKNOWN)?Tri.UNKNOWN:Tri.FALSE;
    }
}
