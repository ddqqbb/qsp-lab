package lab13;

import java.util.*;
import static lab13.Domain.*;

/** Pure stop-plan/trigger decisions. Trading still owns every request, cancel and reservation. */
public final class StopLoss {
    private StopLoss() {}
    public record Config(boolean enabled,Unit unit,Rational loss) {
        public Config {
            require((unit==null)==(loss==null),"Stop unit and loss must be supplied together");
            require(!enabled||unit!=null,"Enabled stop needs parameters");
            if(loss!=null) require(loss.signum()>0 && (unit!=Unit.PERCENT||loss.compareTo(Rational.HUNDRED)<0),
                    "Stop loss must be positive and percentage below 100");
        }
    }
    public record Plan(String id,Id owner,String economicRevision,Rational s,Rational loss,
            Economy basis,Config config,Solution established) {
        public Plan {
            text(id);Objects.requireNonNull(owner);text(economicRevision);Objects.requireNonNull(s);
            Objects.requireNonNull(loss);Objects.requireNonNull(basis);Objects.requireNonNull(config);
            Objects.requireNonNull(established);
            require(owner.equals(basis.owner()) && economicRevision.equals(basis.revision()),"Plan basis identity mismatch");
        }
    }
    public record Trigger(String id,String planId,Id owner,Context observedRound,
            Observation observation,Evidence authorization) {
        public Trigger {
            text(id);text(planId);Objects.requireNonNull(owner);Objects.requireNonNull(observedRound);
            Objects.requireNonNull(observation);Objects.requireNonNull(authorization);
        }
    }
    /** Known null means proved absent; unknown may retain the last record only as evidence. */
    public record State(boolean planKnown,Plan plan,boolean triggerKnown,Trigger trigger,boolean triggerEffective) {
        public State { require(trigger!=null||!triggerEffective,"Absent trigger cannot be effective"); }
        public static State empty() { return new State(true,null,true,null,false); }
        public static State unknown() { return new State(false,null,false,null,false); }
    }
    /** Applicability is a semantic public-owner conclusion, not a maximum revision comparison. */
    public record Input(Config config,State prior,Proof planApplicable,Proof triggerApplicable) {
        public Input {
            Objects.requireNonNull(config);Objects.requireNonNull(prior);
            Objects.requireNonNull(planApplicable);Objects.requireNonNull(triggerApplicable);
        }
    }
    public record Result(Truth condition,Truth priority,Truth eligibility,Advice advice,State next,
            List<String> effects,List<String> reasons,List<Object> basis) {
        public Result { effects=List.copyOf(effects);reasons=List.copyOf(reasons);basis=List.copyOf(basis); }
    }

    public static Result evaluate(Fixed f,Input input,Portfolio portfolio) {
        Objects.requireNonNull(f);Objects.requireNonNull(input);Objects.requireNonNull(portfolio);
        State old=input.prior();Config config=input.config();
        var effects=new ArrayList<String>();var reasons=new ArrayList<String>();
        var basis=new ArrayList<Object>();basis.add(f);basis.add(input);
        if(old.plan()!=null) require(f.id().sameShare(old.plan().owner()),"Plan belongs to another share or purpose");
        if(old.trigger()!=null) require(f.id().sameShare(old.trigger().owner()),"Trigger belongs to another share or purpose");
        if(old.triggerEffective() && old.plan()!=null && old.triggerKnown() && old.planKnown())
            require(old.trigger().planId().equals(old.plan().id()),"Effective trigger is bound to another plan");

        boolean invalidated=invalidates(f,config);
        boolean triggerKnown=old.triggerKnown();boolean effective=old.triggerEffective();
        Trigger trigger=old.trigger();
        if(invalidated) {
            if(trigger!=null||!triggerKnown) effects.add("INVALIDATE_TRIGGER_KEEP_ORIGINAL_RESPONSIBILITY");
            triggerKnown=true;effective=false;
            reasons.add("Actual H02 boundary closes the original trigger's future qualification");
        }
        if(!config.enabled()) {
            effects.add("STOP_DISABLED_NO_SOLVE");
            return result(Truth.FALSE,Truth.FALSE,Truth.FALSE,null,
                    new State(old.planKnown(),old.plan(),triggerKnown,trigger,false),effects,reasons,basis);
        }
        if(!triggerKnown && !invalidated) {
            reasons.add("Original trigger/associated operation knowledge is unknown; no replacement plan or trigger");
            return result(Truth.UNKNOWN,Truth.UNKNOWN,Truth.UNKNOWN,null,old,effects,reasons,basis);
        }

        Plan plan=old.plan();boolean planKnown=old.planKnown();Truth planStatus;
        if(!planKnown) {
            planStatus=Truth.UNKNOWN;reasons.add("Original plan read/identity unproved; do not replace it");
        } else if(plan!=null && input.planApplicable().truth()==Truth.TRUE) {
            require(plan.owner().equals(f.id()) && plan.config().equals(config),
                    "Applicable plan has a different binding or stop configuration");
            require(validOriginalPlan(plan),"Original fixed plan lacks its matching reliable establishment evidence");
            if(f.economy().complete().truth()==Truth.TRUE)
                require(sameEconomicAmounts(plan.basis(),f.economy()),"Applicability contradicts substantive economic change");
            planStatus=Truth.TRUE;effects.add("KEEP_FIXED_S");
            // Do not call solve, revalue old fee evidence, compare current P(S) with -L, or use bid.
        } else if(plan!=null && input.planApplicable().truth()==Truth.UNKNOWN) {
            planStatus=Truth.UNKNOWN;reasons.add("Original plan applicability unknown; no replacement plan");
        } else {
            if(plan!=null) {
                effective=false;triggerKnown=true;effects.add("INVALIDATE_TRIGGER_FOR_SUBSTANTIVE_PLAN_CHANGE");
            }
            Truth prepare=and(f.gates().observation().truth(),f.gates().stateUpdate().truth(),f.economy().complete().truth());
            planStatus=prepare;
            if(prepare==Truth.TRUE) {
                Economy e=f.economy();
                Rational loss=effective(config.unit(),config.loss(),e);
                if(!positive(e.budget())||!positive(e.cost())||!positive(e.quantity())||!positive(e.sellQuantity())||
                        e.sellQuantity().compareTo(e.quantity())>0||!positive(e.buyVwap())||loss==null||
                        loss.signum()<=0||loss.compareTo(e.cost())>=0) {
                    planStatus=Truth.FALSE;reasons.add("No meaningful full-quantity stop plan: require 0 < L < C and positive B/C/Q/q/W");
                } else {
                    Target target=new Target(SolveKind.STOP_PLAN,loss.negate(),e.buyVwap());
                    Solution solved=portfolio.solve(f,target);
                    if(solved!=null) basis.add(solved);
                    planStatus=solutionStatus(f,target,solved);
                    if(planStatus==Truth.TRUE && solved.price().compareTo(e.buyVwap())>=0) {
                        planStatus=Truth.FALSE;reasons.add("Stop price must be strictly below actual share buy VWAP");
                    }
                    if(planStatus==Truth.TRUE) {
                        plan=new Plan(f.context().round()+":"+f.id().share()+":stop-plan",f.id(),e.revision(),
                                solved.price(),loss,e,config,solved);
                        effects.add("PREPARE_NEW_FIXED_PLAN");
                    } else reasons.add("Portfolio did not prove the lowest legal S and static full-quantity order; no price/quantity adjustment");
                }
            } else reasons.add("Plan preparation requires a legal observation, state boundary and complete current economics");
        }

        if(triggerKnown && effective && !invalidated) {
            require(trigger!=null,"Effective trigger missing original evidence");
            if(!trigger.owner().equals(f.id())) {
                effective=false;effects.add("INVALIDATE_TRIGGER_FOR_BINDING_CHANGE");
            } else if(input.triggerApplicable().truth()==Truth.FALSE) {
                effective=false;effects.add("INVALIDATE_TRIGGER_FOR_PROVED_EVIDENCE_CHANGE");
            } else if(input.triggerApplicable().truth()==Truth.UNKNOWN||planStatus==Truth.UNKNOWN) {
                reasons.add("Original trigger may remain effective; unknown applicability blocks a conflicting take-profit action");
                return result(Truth.UNKNOWN,Truth.UNKNOWN,Truth.UNKNOWN,null,
                        new State(planKnown,plan,false,trigger,effective),effects,reasons,basis);
            } else if(planStatus!=Truth.TRUE) {
                effective=false;effects.add("INVALIDATE_TRIGGER_FOR_UNAVAILABLE_PLAN");
            } else {
                require(trigger.planId().equals(plan.id()),"Retained trigger must keep its original plan");
                effects.add("KEEP_TRIGGER_AND_ORIGINAL_OBSERVATION");
            }
        }
        if(!triggerKnown && !invalidated) {
            reasons.add("Original trigger/associated operation knowledge is unknown; no new trigger or conflicting take-profit");
            return result(Truth.UNKNOWN,Truth.UNKNOWN,Truth.UNKNOWN,null,
                    new State(planKnown,plan,false,trigger,effective),effects,reasons,basis);
        }
        Truth condition=effective?Truth.TRUE:Truth.UNKNOWN;
        if(!effective) {
            // An established stop request/order owns its existing responsibility; no second trigger for it.
            Responsibility r=f.responsibility();
            if(r.identity().truth()!=Truth.TRUE) {
                reasons.add("Associated sell responsibility is unproved; do not invent a new trigger or replace a possibly existing stop responsibility");
                return result(Truth.UNKNOWN,Truth.FALSE,Truth.UNKNOWN,null,
                        new State(planKnown,plan,true,trigger,false),effects,reasons,basis);
            }
            boolean establishedStop=r.identity().truth()==Truth.TRUE && r.kind()==ResponsibilityKind.AUTO_STOP &&
                    r.occupied()!=Truth.FALSE;
            boolean completedInThisObservation=trigger!=null && trigger.observedRound().round().equals(f.context().round()) &&
                    (f.gates().stopBoundaries().contains(Boundary.STOP_ORDER_ESTABLISHED)||
                     f.gates().stopBoundaries().contains(Boundary.STOP_ORDER_ENDED));
            Truth observe=and(planStatus,f.gates().observation().truth(),f.gates().stateUpdate().truth(),
                    f.economy().complete().truth(),automatic(f));
            if(establishedStop||completedInThisObservation) {
                reasons.add("Original stop responsibility or its same-round conclusion is not new-trigger permission");
                return result(Truth.FALSE,Truth.FALSE,Truth.FALSE,null,
                        new State(planKnown,plan,true,trigger,false),effects,reasons,basis);
            }
            if(observe!=Truth.TRUE) {
                reasons.add("No new trigger without an applicable plan and actual automatic-sell observation authority");
                return result(observe,Truth.FALSE,observe,null,
                        new State(planKnown,plan,true,trigger,false),effects,reasons,basis);
            }
            Truth priceStatus=f.lawfulPrice();
            if(priceStatus!=Truth.TRUE) {
                reasons.add("A new trigger needs a lawful current trade/simulation observation; no historical reconstruction");
                return result(Truth.UNKNOWN,Truth.FALSE,Truth.UNKNOWN,null,
                        new State(planKnown,plan,true,trigger,false),effects,reasons,basis);
            }
            Rational observed=f.observation().price().value();
            condition=observed.compareTo(plan.s())<=0 && observed.compareTo(plan.basis().buyVwap())<0?Truth.TRUE:Truth.FALSE;
            if(condition==Truth.TRUE) {
                trigger=new Trigger(f.context().round()+":"+f.id().share()+":stop-trigger",plan.id(),f.id(),
                        f.context(),f.observation(),f.gates().automaticSell().evidence());
                effective=true;effects.add("PREPARE_NEW_TRIGGER");
            } else reasons.add("Observed price does not satisfy R <= S and R < W");
        }
        State next=new State(planKnown,plan,true,trigger,effective);
        if(!effective) return result(condition,Truth.FALSE,Truth.FALSE,null,next,effects,reasons,basis);

        // The original observation may now be old or above S. Current action protections remain independent.
        Truth baseEligibility=and(planStatus,automatic(f),f.fullQuantity(),f.gates().stateUpdate().truth());
        Responsibility r=f.responsibility();
        Truth occupied=r.occupied();
        if(occupied==Truth.UNKNOWN) {
            reasons.add("Original sell responsibility is unknown; no overlapping stop or blind takeover");
            return result(Truth.TRUE,Truth.TRUE,Truth.UNKNOWN,null,next,effects,reasons,basis);
        }
        if(occupied==Truth.FALSE) {
            Truth eligible=and(baseEligibility,f.gates().stopExecution().truth());
            Advice advice=eligible==Truth.TRUE?advice(f,plan,trigger,null,"FULL_QUANTITY_FIXED_S_GTC"):null;
            if(advice==null) reasons.add("Effective trigger retained; current full-quantity execution protection is restricted or unknown");
            return result(Truth.TRUE,Truth.TRUE,eligible,advice,next,effects,reasons,basis);
        }
        if(!r.ownTakeProfit(f.id())) {
            reasons.add("Existing responsibility is not this share's QSP FIXED/TRAILING target; do not cancel or overlap it");
            return result(Truth.TRUE,Truth.TRUE,Truth.FALSE,null,next,effects,reasons,basis);
        }
        if(r.phase()!=ResponsibilityPhase.ACCEPTED_UNSENT && r.phase()!=ResponsibilityPhase.LIVE_ORDER) {
            reasons.add("Original request/cancel/terminal closure must be resolved by its owner; no new takeover operation");
            return result(Truth.TRUE,Truth.TRUE,r.phase()==ResponsibilityPhase.MAY_HAVE_SENT||
                    r.phase()==ResponsibilityPhase.TERMINAL_UNCLEARED?Truth.UNKNOWN:Truth.FALSE,
                    null,next,effects,reasons,basis);
        }
        if(r.cancel()!=null) {
            reasons.add("An original cancel operation already exists; retain it rather than create another");
            return result(Truth.TRUE,Truth.TRUE,Truth.UNKNOWN,null,next,effects,reasons,basis);
        }
        Replacement replacement=r.replacement();
        if(replacement==null) {
            reasons.add("No proved conditional replacement basis; do not blindly remove the original take-profit");
            return result(Truth.TRUE,Truth.TRUE,Truth.UNKNOWN,null,next,effects,reasons,basis);
        }
        require(Objects.equals(replacement.oldRequest(),r.request()) && replacement.planId().equals(plan.id()) &&
                replacement.economicRevision().equals(f.economy().revision()) &&
                Objects.equals(replacement.quantity(),f.economy().sellQuantity()) && Objects.equals(replacement.price(),plan.s()),
                "Conditional replacement belongs to another request/plan/economy/quantity/price");
        Truth eligible=and(baseEligibility,f.gates().takeoverExecution().truth(),replacement.feasible().truth());
        Advice advice=eligible==Truth.TRUE?advice(f,plan,trigger,r,r.phase()==ResponsibilityPhase.ACCEPTED_UNSENT?
                "CLOSE_ORIGINAL_UNSENT_PATH_NO_EXCHANGE_CANCEL":"SINGLE_ORIGINAL_TAKE_PROFIT_CANCEL_ADVICE"):null;
        if(advice==null) reasons.add("Conditional full-quantity replacement is restricted or unknown; original take-profit remains");
        else reasons.add("Conditional advice only: zero new reservation; reliable closure and a later lawful round precede any replacement sell");
        return result(Truth.TRUE,Truth.TRUE,eligible,advice,next,effects,reasons,basis);
    }

    private static Advice advice(Fixed f,Plan plan,Trigger trigger,Responsibility takeover,String action) {
        return new Advice(ExitKind.STOP_LOSS,f.economy().sellQuantity(),plan.s(),plan.loss().negate(),plan.id(),trigger.id(),takeover,
                new Evidence("synthetic Strategy stop decision",Map.of("action",action,"plan",plan.id(),"trigger",trigger.id(),
                        "fixedS",plan.s().toString(),"q",f.economy().sellQuantity().toString(),"round",f.context().round()),List.of()));
    }
    private static boolean invalidates(Fixed f,Config config) {
        if(!config.enabled()) return true;
        for(Boundary boundary:f.gates().stopBoundaries())
            if(boundary!=Boundary.FULL_RESTART||f.id().purpose()!=Purpose.BACKTEST) return true;
        return false;
    }
    private static Truth automatic(Fixed f) {
        Set<Boundary> boundaries=f.gates().stopBoundaries();
        if(boundaries.contains(Boundary.PAUSED)||boundaries.contains(Boundary.SELL_OFF)||
                boundaries.contains(Boundary.MANUAL_LOCK)||boundaries.contains(Boundary.RUN_ENDED)) return Truth.FALSE;
        return f.automaticSell();
    }
    private static boolean positive(Rational x) { return x!=null&&x.signum()>0; }
    private static boolean validOriginalPlan(Plan p) {
        Solution original=p.established();Economy e=p.basis();
        return positive(p.s())&&positive(p.loss())&&positive(e.cost())&&positive(e.buyVwap())&&
                p.loss().compareTo(e.cost())<0&&p.s().compareTo(e.buyVwap())<0&&
                p.owner().equals(original.owner())&&p.economicRevision().equals(original.economicRevision())&&
                original.target().equals(new Target(SolveKind.STOP_PLAN,p.loss().negate(),e.buyVwap()))&&
                Objects.equals(p.s(),original.price())&&Objects.equals(e.sellQuantity(),original.quantity())&&
                original.lowestAndAllScenarios().truth()==Truth.TRUE&&original.staticOrder().truth()==Truth.TRUE;
    }
    private static boolean sameEconomicAmounts(Economy a,Economy b) {
        // Semantic applicability retains the complete original plan basis. An unrequested
        // historical B/W is not a material change; current actionable C/Q/q are checked separately.
        return noKnownChange(a.budget(),b.budget())&&noKnownChange(a.cost(),b.cost())&&
                noKnownChange(a.quantity(),b.quantity())&&noKnownChange(a.sellQuantity(),b.sellQuantity())&&
                noKnownChange(a.buyVwap(),b.buyVwap());
    }
    private static boolean noKnownChange(Rational old,Rational current) {
        return old==null||current==null||old.equals(current);
    }
    private static Result result(Truth condition,Truth priority,Truth eligible,Advice advice,State next,
            List<String> effects,List<String> reasons,List<Object> basis) {
        return new Result(condition,priority,eligible,advice,next,effects,reasons,basis);
    }
}
