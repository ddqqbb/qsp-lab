package lab13;

import java.util.*;

/** Fixed synthetic projections of original public contracts; no database or external capability. */
public final class Domain {
    private Domain() {}
    public enum Truth { TRUE,FALSE,UNKNOWN }
    public enum Purpose { REAL,SHADOW,BACKTEST }
    public enum Unit { USDT,PERCENT }
    public enum ExitKind { FIXED,TRAILING,STOP_LOSS }
    public enum PriceUse { CURRENT_TRADE,SIMULATION_REFERENCE }
    public enum Boundary { PAUSED,SELL_OFF,MANUAL_LOCK,SELL_BINDING_CHANGED,PLAN_CHANGED,
        TRIGGER_EVIDENCE_INVALID,FULL_RESTART,RUN_ENDED,STOP_ORDER_ESTABLISHED,STOP_ORDER_ENDED }
    public enum ResponsibilityKind { NONE,AUTO_FIXED,AUTO_TRAILING,AUTO_STOP,MANUAL,EXTERNAL }
    public enum ResponsibilityPhase { NONE,CANDIDATE,ACCEPTED_UNSENT,MAY_HAVE_SENT,LIVE_ORDER,
        CANCEL_PENDING,TERMINAL_UNCLEARED,CLOSED }
    public enum SolveKind { PROFIT_FLOOR,STOP_PLAN }
    public record Evidence(String source,Map<String,String> actual,List<String> reasons) {
        public Evidence { text(source);actual=Map.copyOf(actual);reasons=List.copyOf(reasons); }
    }
    public record Proof(Truth truth,Evidence evidence) {
        public Proof { Objects.requireNonNull(truth);Objects.requireNonNull(evidence);
            require(truth!=Truth.TRUE||!evidence.actual.isEmpty(),"Positive proof needs actual public input"); }
    }
    public record Id(Purpose purpose,String run,String symbol,String share,String logicalBuy,
                     String buyRef,String sellRef,long bindingRevision) {
        public Id { Objects.requireNonNull(purpose);text(run);text(symbol);text(share);text(logicalBuy);text(buyRef);text(sellRef); }
        public boolean sameShare(Id other) {
            return other!=null&&purpose==other.purpose&&run.equals(other.run)&&symbol.equals(other.symbol)&&
                    share.equals(other.share)&&logicalBuy.equals(other.logicalBuy);
        }
    }
    public record Context(String round,long observedAt,long knownThrough,Long nextScheduledAt,
                          long executionEpoch,long controlRevision,long applicationRevision) {
        public Context { text(round);require(knownThrough<=observedAt,"Future known boundary"); }
    }
    public record Economy(Id owner,String revision,Rational budget,Rational cost,Rational quantity,
                          Rational sellQuantity,Rational buyVwap,Proof complete,Evidence actual) {
        public Economy { Objects.requireNonNull(owner);text(revision);Objects.requireNonNull(complete);Objects.requireNonNull(actual); }
    }
    public record Price(Id owner,PriceUse use,Rational value,long businessAt,long knownAt,
                        long validBefore,Proof policy,Evidence actual) {
        public Price { Objects.requireNonNull(owner);Objects.requireNonNull(use);Objects.requireNonNull(policy);Objects.requireNonNull(actual); }
        public Truth usable(Fixed f) {
            if(!f.id.sameShare(owner)||value==null||value.signum()<=0||knownAt>f.context.knownThrough||
                    businessAt>knownAt||businessAt>f.context.observedAt||f.context.observedAt>=validBefore) return Truth.UNKNOWN;
            if(use!=(f.id.purpose==Purpose.REAL?PriceUse.CURRENT_TRADE:PriceUse.SIMULATION_REFERENCE)) return Truth.UNKNOWN;
            if(f.id.purpose==Purpose.REAL&&java.math.BigInteger.valueOf(f.context.observedAt)
                    .subtract(java.math.BigInteger.valueOf(businessAt)).compareTo(java.math.BigInteger.valueOf(3_000_000))>=0) return Truth.UNKNOWN;
            return policy.truth;
        }
    }
    public record Observation(Price price,Rational profit,String economicRevision,Proof profitProof,Evidence actual) {
        public Observation { text(economicRevision);Objects.requireNonNull(profitProof);Objects.requireNonNull(actual); }
    }
    /** Gates are independent public owner conclusions, with actual synthetic basis retained. */
    public record Gates(Proof observation,Proof automaticSell,Proof stateUpdate,
                        Proof profitExecution,Proof stopExecution,Proof takeoverExecution,
                        Proof manualLock,Set<Boundary> stopBoundaries) {
        public Gates { Objects.requireNonNull(observation);Objects.requireNonNull(automaticSell);Objects.requireNonNull(stateUpdate);
            Objects.requireNonNull(profitExecution);Objects.requireNonNull(stopExecution);Objects.requireNonNull(takeoverExecution);
            Objects.requireNonNull(manualLock);stopBoundaries=Set.copyOf(stopBoundaries); }
    }
    public record Replacement(String oldRequest,String planId,String economicRevision,Rational quantity,
                              Rational price,String ownReleaseRef,Proof feasible,Evidence actual) {
        public Replacement { text(oldRequest);text(planId);text(economicRevision);text(ownReleaseRef);
            Objects.requireNonNull(feasible);Objects.requireNonNull(actual); }
    }
    public record Responsibility(Proof identity,Id owner,ResponsibilityKind kind,ResponsibilityPhase phase,
                                 String request,String order,String cancel,Proof closed,
                                 Replacement replacement,Evidence actual) {
        public Responsibility { Objects.requireNonNull(identity);Objects.requireNonNull(kind);Objects.requireNonNull(phase);
            Objects.requireNonNull(closed);Objects.requireNonNull(actual); }
        public Truth occupied() {
            if(identity.truth!=Truth.TRUE) return Truth.UNKNOWN;
            if(kind==ResponsibilityKind.NONE||phase==ResponsibilityPhase.CANDIDATE||closed.truth==Truth.TRUE) return Truth.FALSE;
            return Truth.TRUE;
        }
        public boolean ownTakeProfit(Id id) {
            return identity.truth==Truth.TRUE&&id.sameShare(owner)&&
                    (kind==ResponsibilityKind.AUTO_FIXED||kind==ResponsibilityKind.AUTO_TRAILING);
        }
    }
    public record Fixed(Id id,Context context,Economy economy,Observation observation,
                        Gates gates,Responsibility responsibility) {
        public Fixed {
            Objects.requireNonNull(id);Objects.requireNonNull(context);Objects.requireNonNull(economy);
            Objects.requireNonNull(gates);Objects.requireNonNull(responsibility);
            require(id.equals(economy.owner),"Wrong share/binding economic input");
            if(responsibility.identity.truth==Truth.TRUE&&responsibility.kind!=ResponsibilityKind.NONE)
                require(id.sameShare(responsibility.owner),"Wrong share responsibility projection");
            if(observation!=null) require(economy.revision.equals(observation.economicRevision),"Mixed economic quote revision");
            require(id.purpose==Purpose.BACKTEST?context.nextScheduledAt==null:
                    context.nextScheduledAt!=null&&context.nextScheduledAt>context.observedAt,"Wrong candidate horizon");
        }
        public Truth lawfulPrice() { return observation==null||observation.price==null?Truth.UNKNOWN:observation.price.usable(this); }
        public Truth fullQuantity() {
            if(economy.complete.truth!=Truth.TRUE)return economy.complete.truth;
            if(economy.cost==null||economy.quantity==null||economy.sellQuantity==null)return Truth.UNKNOWN;
            return economy.cost.signum()>0&&economy.quantity.signum()>0&&economy.sellQuantity.signum()>0&&
                    economy.sellQuantity.compareTo(economy.quantity)<=0?Truth.TRUE:Truth.FALSE;
        }
        public Truth profitKnown() {
            return and(fullQuantity(),lawfulPrice(),observation==null||observation.profit==null?
                    Truth.UNKNOWN:observation.profitProof.truth);
        }
        public Truth observeProfit() {
            return and(gates.observation.truth,profitKnown(),not(gates.manualLock.truth),not(responsibility.occupied()));
        }
        public Truth automaticSell() { return and(gates.automaticSell.truth,not(gates.manualLock.truth)); }
    }
    public record Target(SolveKind kind,Rational minimumProfit,Rational upperExclusive) {}
    public record Solution(Id owner,String economicRevision,Target target,Rational quantity,Rational price,
                           Proof lowestAndAllScenarios,Proof staticOrder,Evidence actual) {}
    @FunctionalInterface public interface Portfolio { Solution solve(Fixed fixed,Target target); }
    public record Advice(ExitKind kind,Rational quantity,Rational priceReference,Rational protectionTarget,
                         String planId,String triggerId,Responsibility takeover,Evidence actual) {}
    public static Truth solutionStatus(Fixed fixed,Target target,Solution s) {
        if(s==null) return Truth.UNKNOWN;
        require(fixed.id.equals(s.owner)&&fixed.economy.revision.equals(s.economicRevision)&&target.equals(s.target)&&
                Objects.equals(fixed.economy.sellQuantity,s.quantity),"Solver response belongs to another fixed request");
        if(s.price==null||s.price.signum()<=0) return Truth.UNKNOWN;
        return and(s.lowestAndAllScenarios.truth,s.staticOrder.truth);
    }
    public static Rational effective(Unit unit,Rational value,Economy e) {
        require(value!=null&&value.signum()>0,"Positive configured threshold required");
        if(e.complete.truth!=Truth.TRUE||e.cost==null||e.cost.signum()<=0) return null;
        if(unit==Unit.PERCENT) return value.divide(Rational.HUNDRED).multiply(e.cost);
        return e.budget==null||e.budget.signum()<=0?null:value.multiply(e.cost).divide(e.budget);
    }
    public static Truth and(Truth... xs) {
        boolean unknown=false;for(Truth x:xs) { if(x==Truth.FALSE)return Truth.FALSE;unknown|=x==Truth.UNKNOWN; }
        return unknown?Truth.UNKNOWN:Truth.TRUE;
    }
    public static Truth not(Truth x) { return x==Truth.TRUE?Truth.FALSE:x==Truth.FALSE?Truth.TRUE:Truth.UNKNOWN; }
    public static void require(boolean ok,String why) { if(!ok)throw new IllegalArgumentException(why); }
    public static void text(String s) { require(s!=null&&!s.isBlank(),"Missing identity"); }
}
