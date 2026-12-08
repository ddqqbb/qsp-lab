package lab12;

import java.math.*;
import java.util.*;
import static lab12.Inputs.*;

/** The BUY_SLOT calculation only. It cannot accept, reserve, send or commit anything. */
public final class BuyEngine {
    private BuyEngine() {}
    public enum Protection { LIFECYCLE,CONTROL,BUY_DIRECTION,RECOVERY,CAPITAL_SOURCE,
        CAPACITY,RISK,EXECUTION_PRICE,FACTS,FEES,TRADING_RULES,PUBLIC_ACCOUNT }
    public enum Outcome { BUY,HOLD,SKIP,UNKNOWN }
    public record Proof(Tri state,String evidence,String reason,Map<String,String> actualValues) {
        public Proof {
            Objects.requireNonNull(state);text(evidence);Objects.requireNonNull(reason);
            actualValues=Map.copyOf(actualValues);
            require(state!=Tri.TRUE||!actualValues.isEmpty(),"A positive protection needs its actual public basis");
        }
    }
    public record Config(String fixedRef,String format,Signals.Group signals,List<Opportunities.Rule> opportunities) {
        public Config { text(fixedRef);require("strategy-config-r01".equals(format),"Unsupported config format");
            Objects.requireNonNull(signals);opportunities=List.copyOf(opportunities); }
    }
    /** Values are fixed before calculations; later proceeds have no field in this input. */
    public record EconomicBasis(Scope scope,String round,String revision,long frozenAt,
            BigDecimal initialCapital,BigDecimal budget,BigInteger occupied,BigInteger target,
            BigDecimal executionPrice,Opportunities.Price executionBasis,Map<Protection,Proof> protections) {
        public EconomicBasis {
            Objects.requireNonNull(scope);text(round);text(revision);protections=Map.copyOf(protections);
            require(initialCapital==null||initialCapital.signum()>=0,"Invalid initial capital");
            require(budget==null||budget.signum()>0,"Budget must be positive");
            require(occupied==null||occupied.signum()>=0,"Invalid occupied capacity");
            require(target==null||target.signum()>0,"Target must be positive");
        }
    }
    public record ProposedBuy(String id,Context context,String subject,BigDecimal budget,
            BigDecimal referencePrice,Long expiresBeforeScheduledAt,String economicRevision) {}
    public record Decision(String subject,Context context,Outcome outcome,Signals.Result signals,
            Opportunities.Result opportunities,Map<String,Proof> protections,EconomicBasis economicBasis,
            Map<Indicators.StateKey,Indicators.State> nextStates,ProposedBuy proposedBuy,
            Inputs.Market actualFixedInput) {
        public Decision { protections=Map.copyOf(protections);nextStates=Map.copyOf(nextStates); }
    }
    public static Decision evaluate(Config config,Market market,Map<Indicators.StateKey,Indicators.State> priors,
            Opportunities.Facts opportunityFacts,EconomicBasis economy,Signals.Registry registry,
            int calculationBudget,Long nextScheduledAt) {
        Context c=market.context();
        require(config.fixedRef.equals(c.fixedConfig()),"Wrong fixed config");
        require(economy.scope.equals(c.scope())&&economy.round.equals(c.round()),"Wrong economic scope/round");
        require(economy.frozenAt<=c.evaluationAt(),"Future economic basis");
        if(c.scope().purpose()!=Purpose.BACKTEST)
            require(nextScheduledAt!=null&&nextScheduledAt>c.evaluationAt(),"Missing next schedule boundary");
        else require(nextScheduledAt==null,"Historical calculation has no wall-clock candidate expiry");
        Signals.validate(config.signals,registry);
        Opportunities.validate(config.opportunities);
        // A missing required proof is not a fabricated all-ready basis.
        var required=EnumSet.allOf(Protection.class);
        if(c.scope().purpose()!=Purpose.REAL) required.remove(Protection.PUBLIC_ACCOUNT);
        if(c.scope().purpose()==Purpose.BACKTEST) required.remove(Protection.BUY_DIRECTION);
        for(var key:required) require(economy.protections.containsKey(key),"Missing protection evidence: "+key);
        if(c.scope().purpose()!=Purpose.REAL)
            require(!economy.protections.containsKey(Protection.PUBLIC_ACCOUNT),"Simulation cannot use real account proof");
        if(c.scope().purpose()==Purpose.BACKTEST)
            require(!economy.protections.containsKey(Protection.BUY_DIRECTION),"Backtest has no live buy switch");

        var indicators=new Indicators.Session(market,priors,calculationBudget,registry.indicators());
        // No short circuit on direction, signal FALSE or an existing exit recommendation.
        var signal=Signals.evaluate(config.signals,registry,market,indicators);
        var opportunities=Opportunities.evaluate(c,config.opportunities,opportunityFacts);
        var checks=new LinkedHashMap<String,Proof>();
        economy.protections.forEach((k,v)->checks.put(k.name(),v));
        boolean hasOpportunities=config.opportunities.stream().anyMatch(Opportunities.Rule::enabled);
        if(hasOpportunities) checks.put("SAME_FIXED_PORTFOLIO_BASIS",new Proof(
                opportunityFacts!=null&&economy.revision.equals(opportunityFacts.revision())?Tri.TRUE:Tri.UNKNOWN,
                economy.revision,"Both projections come from the fixed public portfolio basis",
                Map.of("economicRevision",economy.revision,"opportunityRevision",
                    opportunityFacts==null?"missing":opportunityFacts.revision())));
        boolean usesOpportunityPrice=config.opportunities.stream().anyMatch(r->r.enabled()&&
                (r.kind()==Opportunities.Kind.MIN_PRICE_GAP||r.kind()==Opportunities.Kind.NEARBY_MAX));
        if(usesOpportunityPrice) checks.put("SAME_EXECUTION_REFERENCE",new Proof(
                economy.executionPrice!=null&&opportunityFacts!=null&&opportunityFacts.price()!=null&&
                opportunityFacts.price().equals(economy.executionBasis)&&
                opportunityFacts.price().value()!=null&&Opportunities.Ratio.of(economy.executionPrice)
                    .compareTo(opportunityFacts.price().value())==0?Tri.TRUE:Tri.UNKNOWN,
                economy.revision,"The opportunities and proposed buy use the same exact price",
                Map.of("economicPrice",String.valueOf(economy.executionPrice),"opportunityPrice",
                    String.valueOf(opportunityFacts==null||opportunityFacts.price()==null?null:opportunityFacts.price().value()))));
        checks.put("ROUND_INITIAL_CAPITAL",new Proof(economy.initialCapital==null||economy.budget==null?
                Tri.UNKNOWN:economy.initialCapital.compareTo(economy.budget)>=0?Tri.TRUE:Tri.FALSE,
                economy.revision,"Only initial capital can cover the full budget",
                Map.of("initialCapital",String.valueOf(economy.initialCapital),"fullB",String.valueOf(economy.budget))));
        checks.put("NEW_LOGICAL_CAPACITY",new Proof(economy.occupied==null||economy.target==null?Tri.UNKNOWN:
                economy.occupied.compareTo(economy.target)<0?Tri.TRUE:Tri.FALSE,economy.revision,
                "A new logical buy needs capacity; candidate reserves nothing",
                Map.of("occupied",String.valueOf(economy.occupied),"target",String.valueOf(economy.target))));
        Opportunities.Price price=economy.executionBasis;
        boolean legalPrice=price!=null&&price.usableAt(c)&&
                economy.executionPrice!=null&&Opportunities.Ratio.of(economy.executionPrice).compareTo(price.value())==0;
        checks.put("EXECUTION_REFERENCE_VALUE",new Proof(legalPrice?Tri.TRUE:Tri.UNKNOWN,
                price==null?economy.revision:price.evidence(),"Fixed reference value, purpose, policy and time",
                Map.of("price",String.valueOf(economy.executionPrice),"actualPriceBasis",String.valueOf(price))));
        Tri common=and(checks.values().stream().map(Proof::state).toList());
        Tri combined=and(List.of(signal.root().triState(),opportunities.aggregate(),common));
        Outcome outcome=combined==Tri.TRUE?Outcome.BUY:common==Tri.FALSE?Outcome.SKIP:
                combined==Tri.FALSE?Outcome.HOLD:Outcome.UNKNOWN;
        ProposedBuy proposed=outcome==Outcome.BUY?new ProposedBuy(c.round()+":BUY_SLOT",c,"BUY_SLOT",
                economy.budget,economy.executionPrice,nextScheduledAt,economy.revision):null;
        // A caller must still perform original whole-round currentness/atomic publication.
        return new Decision("BUY_SLOT",c,outcome,signal,opportunities,checks,economy,
                indicators.nextStates(),proposed,market);
    }
}
