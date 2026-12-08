package lab13;

import java.util.*;
import static lab13.Domain.*;

/** Pure FIXED/TRAILING business calculation. Returned state is tentative until its original owner commits. */
public final class TakeProfit {
    private TakeProfit() {}
    public sealed interface Config permits FixedTarget,TrailingTarget {}
    public record FixedTarget(Unit unit,Rational target) implements Config {
        public FixedTarget { Objects.requireNonNull(unit);positive(target,"FIXED target"); }
    }
    public enum DrawdownKind { AMOUNT,RATE }
    public record Drawdown(DrawdownKind kind,Rational value) {
        public Drawdown {
            Objects.requireNonNull(kind);positive(value,"Drawdown");
            if(kind==DrawdownKind.RATE) require(value.compareTo(Rational.HUNDRED)<0,"Rate must be below 100 percent");
        }
    }
    public record TrailingTarget(Unit unit,Rational activation,Rational floor,Drawdown drawdown) implements Config {
        public TrailingTarget {
            Objects.requireNonNull(unit);Objects.requireNonNull(drawdown);
            positive(floor,"TRAILING floor");positive(activation,"TRAILING activation");
            require(floor.compareTo(activation)<0,"Require 0 < F < A");
        }
    }
    /** The actual old observation, including its economic and price proof; not a full P/H history. */
    public record Mark(Context context,Economy economy,Observation quote) {
        public Mark { Objects.requireNonNull(context);Objects.requireNonNull(economy);Objects.requireNonNull(quote); }
        public static Mark of(Fixed f) { return new Mark(f.context(),f.economy(),f.observation()); }
    }
    public record Tracking(Id owner,String epoch,long revision,String basisRef,String startedByRound,long startedAt,
                           Truth activated,Rational peak,Mark activation,Mark peakObservation,Mark lastObservation,Proof trusted) {
        public Tracking {
            Objects.requireNonNull(owner);text(epoch);text(basisRef);text(startedByRound);
            Objects.requireNonNull(activated);Objects.requireNonNull(trusted);
            if(trusted.truth()==Truth.TRUE) {
                require(activated!=Truth.UNKNOWN,"Trusted tracking cannot have unknown activation");
                if(activated==Truth.TRUE) {
                    positive(peak,"Trusted activated peak");
                    require(activation!=null&&peakObservation!=null,"Trusted peak/activation evidence missing");
                    require(owner.sameShare(activation.economy().owner())&&owner.sameShare(peakObservation.economy().owner()),
                            "Historical H evidence belongs to another share");
                    require(peak.equals(peakObservation.quote().profit()),"Peak differs from its actual observation");
                    require(activation.quote().profit()!=null&&activation.quote().profit().signum()>0&&
                            activation.quote().profit().compareTo(peak)<=0,"Activation profit cannot exceed the trusted peak");
                    require(activation.quote().economicRevision().equals(activation.economy().revision())&&
                            peakObservation.quote().economicRevision().equals(peakObservation.economy().revision()),
                            "Historical quote and economic basis disagree");
                } else require(peak==null&&activation==null&&peakObservation==null,"Unactivated state has no peak");
                if(lastObservation!=null) require(owner.sameShare(lastObservation.economy().owner()),"Wrong latest observation owner");
            }
        }
    }
    /**
     * Original public change evidence. materialChange FALSE means proved equivalent complete P definition;
     * TRUE means a real economic change or a historical correction proved to affect this old tracking.
     * It is deliberately not a caller-selected NEW_STAGE operation or a comparison of revision numbers.
     */
    public record Change(String expectedEpoch,long expectedRevision,String oldBasis,String newBasis,
                         Proof materialChange,Proof responsibilitiesClosed,Proof fullyExited,Evidence actual) {
        public Change {
            text(expectedEpoch);text(oldBasis);text(newBasis);Objects.requireNonNull(materialChange);
            Objects.requireNonNull(responsibilitiesClosed);Objects.requireNonNull(fullyExited);Objects.requireNonNull(actual);
        }
    }
    public record Input(Config config,Tracking tracking,Change change,Proof bindingApplicable) {
        public Input { Objects.requireNonNull(config);Objects.requireNonNull(bindingApplicable); }
    }
    /** Logical result only; there is no separate persistent transition state machine. */
    public enum Transition { NOT_APPLICABLE,KEEP,NEW_STAGE,END,RESTRICTED }
    public record Result(Truth condition,Rational target,Tracking next,Transition transition,
                         List<String> reasons,Map<String,String> actual) {
        public Result { reasons=List.copyOf(reasons);actual=Map.copyOf(actual); }
    }

    public static Result evaluate(Fixed f,Input i) {
        Objects.requireNonNull(f);Objects.requireNonNull(i);
        var reasons=new ArrayList<String>();var actual=basis(f,i);
        reasons.addAll(i.bindingApplicable.evidence().reasons());
        if(i.config instanceof FixedTarget fixed) return fixed(f,i,fixed,reasons,actual);
        var config=(TrailingTarget)i.config;
        Rational a=effective(config.unit,config.activation,f.economy());
        Rational floor=effective(config.unit,config.floor,f.economy());
        Rational d=config.drawdown.kind==DrawdownKind.AMOUNT?effective(Unit.USDT,config.drawdown.value,f.economy()):null;
        Rational rate=config.drawdown.kind==DrawdownKind.RATE?config.drawdown.value.divide(Rational.HUNDRED):null;
        put(actual,"activationEffective",a);put(actual,"floorEffective",floor);put(actual,"drawdownEffective",d);put(actual,"drawdownRate",rate);
        Tracking prior=i.tracking;
        if(prior==null) return answer(Truth.UNKNOWN,floor,null,Transition.RESTRICTED,reasons,actual,"Missing prior is not an unactivated stage");
        require(f.id().sameShare(prior.owner),"Tracking belongs to another scope/share");
        actual.put("epoch",prior.epoch);actual.put("stateRevision",Long.toString(prior.revision));
        actual.put("priorActivated",prior.activated.name());put(actual,"priorPeak",prior.peak);
        if(prior.trusted.truth()!=Truth.TRUE||prior.activated==Truth.UNKNOWN||i.bindingApplicable.truth()!=Truth.TRUE)
            return answer(Truth.UNKNOWN,floor,prior,Transition.RESTRICTED,reasons,actual,"Prior state/binding applicability unproved; keep old evidence");
        Change change=i.change;
        if(change==null) return answer(Truth.UNKNOWN,floor,prior,Transition.RESTRICTED,reasons,actual,"No complete stage compatibility/change evidence");
        actual.put("changeSource",change.actual.source());actual.put("changeEvidence",change.actual.actual().toString());
        reasons.addAll(change.actual.reasons());reasons.addAll(change.materialChange.evidence().reasons());
        reasons.addAll(change.responsibilitiesClosed.evidence().reasons());reasons.addAll(change.fullyExited.evidence().reasons());
        if(!change.expectedEpoch.equals(prior.epoch)||change.expectedRevision!=prior.revision||
                !change.oldBasis.equals(prior.basisRef)||!change.newBasis.equals(f.economy().revision()))
            return answer(Truth.UNKNOWN,floor,prior,Transition.RESTRICTED,reasons,actual,"Stale old epoch/state or mixed new economic basis");
        if(f.gates().stateUpdate().truth()!=Truth.TRUE)
            return answer(f.gates().stateUpdate().truth()==Truth.FALSE?Truth.FALSE:Truth.UNKNOWN,floor,prior,
                    Transition.RESTRICTED,reasons,actual,"Original state-update path is not lawful/proved");

        // This may run on an already lawful application/recovery path while observation remains paused/locked.
        boolean closed=change.responsibilitiesClosed.truth()==Truth.TRUE&&f.responsibility().occupied()==Truth.FALSE;
        boolean complete=f.economy().complete().truth()==Truth.TRUE;
        Rational remaining=f.economy().quantity();
        if(change.fullyExited.truth()==Truth.TRUE) {
            if(closed&&complete&&remaining!=null&&remaining.signum()==0)
                return answer(Truth.FALSE,null,null,Transition.END,reasons,actual,"Proved full exit closes this stage; original evidence remains with the owner");
            return answer(Truth.UNKNOWN,floor,prior,Transition.RESTRICTED,reasons,actual,"Full exit lacks matching quantity or responsibility closure");
        }
        if(change.materialChange.truth()==Truth.UNKNOWN)
            return answer(Truth.UNKNOWN,floor,prior,Transition.RESTRICTED,reasons,actual,"Economic/historical impact unknown; current P alone cannot repair H");
        if(change.materialChange.truth()==Truth.TRUE) {
            if(!closed||!complete||remaining==null||remaining.signum()<=0||
                    f.economy().cost()==null||f.economy().cost().signum()<=0)
                return answer(Truth.UNKNOWN,floor,prior,Transition.RESTRICTED,reasons,actual,"Real change awaits related closure and trustworthy remaining basis");
            long revision=Math.incrementExact(prior.revision);
            // Proposed identity is local to the old share/epoch and original operation; no global transition ID.
            String epoch=f.context().round()+":"+f.id().share()+":tracking";
            Proof nextProof=new Proof(Truth.TRUE,new Evidence("proposed ST-41 result",Map.of(
                    "originalRound",f.context().round(),"oldEpoch",prior.epoch,"change",change.actual.source(),
                    "newBasis",change.newBasis,"reliability","only after original outer commit"),List.of()));
            Tracking next=new Tracking(f.id(),epoch,revision,change.newBasis,f.context().round(),f.context().observedAt(),
                    Truth.FALSE,null,null,null,null,nextProof);
            actual.put("newEpoch",epoch);
            return answer(Truth.FALSE,floor,next,Transition.NEW_STAGE,reasons,actual,
                    "New stage is unactivated without H; this round supplies no activation observation");
        }

        // Proved equivalent definition: ordinary quote/revision/compatible parameter changes keep the same stage.
        if(prior.startedByRound.equals(f.context().round()))
            return answer(Truth.FALSE,floor,prior,Transition.KEEP,reasons,actual,"Stage-created round cannot activate it");
        if(f.context().observedAt()<prior.startedAt)
            return answer(Truth.UNKNOWN,floor,prior,Transition.RESTRICTED,reasons,actual,"Observation precedes the actual stage boundary");
        if(prior.lastObservation!=null&&prior.lastObservation.context().round().equals(f.context().round()))
            return answer(Truth.UNKNOWN,floor,prior,Transition.RESTRICTED,reasons,actual,"Same original round already observed; owner must reuse its reliable result");
        Truth observation=f.observeProfit();
        actual.put("lawfulProfitObservation",observation.name());
        reasons.addAll(f.gates().observation().evidence().reasons());
        reasons.addAll(f.gates().manualLock().evidence().reasons());
        reasons.addAll(f.responsibility().actual().reasons());
        if(observation!=Truth.TRUE)
            return answer(observation==Truth.FALSE?Truth.FALSE:Truth.UNKNOWN,floor,prior,Transition.KEEP,reasons,actual,
                    "No current H observation: independent control, lock, original responsibility or missing P evidence");
        if(a==null||floor==null||(config.drawdown.kind==DrawdownKind.AMOUNT&&d==null))
            return answer(Truth.UNKNOWN,floor,prior,Transition.RESTRICTED,reasons,actual,"Necessary exact threshold evidence unavailable");

        Rational p=f.observation().profit(),h=prior.peak;
        Truth activated=prior.activated;Mark activation=prior.activation,peakMark=prior.peakObservation;
        Mark current=Mark.of(f);
        if(activated==Truth.FALSE&&p.compareTo(a)>=0) {
            activated=Truth.TRUE;h=p;activation=current;peakMark=current;
            reasons.add("Activated by this actual formal observation");
        } else if(activated==Truth.TRUE&&p.compareTo(h)>0) {
            h=p;peakMark=current;reasons.add("Strictly higher actual P updates H");
        }
        // Equality/lower P preserves the old actual peak and activation; latest observation is distinct.
        Tracking next=new Tracking(f.id(),prior.epoch,Math.incrementExact(prior.revision),change.newBasis,
                prior.startedByRound,prior.startedAt,activated,h,activation,peakMark,current,prior.trusted);
        actual.put("activated",activated.name());put(actual,"peak",h);
        if(activated==Truth.FALSE) return answer(Truth.FALSE,floor,next,Transition.KEEP,reasons,actual,"Not yet activated");
        Rational line=(config.drawdown.kind==DrawdownKind.AMOUNT?h.subtract(d):h.multiply(Rational.ONE.subtract(rate))).max(floor);
        put(actual,"line",line);
        Truth condition=p.compareTo(floor)>=0&&p.compareTo(line)<=0?Truth.TRUE:Truth.FALSE;
        return answer(condition,floor,next,Transition.KEEP,reasons,actual,
                condition==Truth.TRUE?"F <= P <= line; execution target is F only":"Current P is outside the inclusive retracement band");
    }

    private static Result fixed(Fixed f,Input i,FixedTarget config,List<String> reasons,Map<String,String> actual) {
        Rational target=effective(config.unit,config.target,f.economy());put(actual,"targetEffective",target);
        if(i.bindingApplicable.truth()!=Truth.TRUE)
            return answer(Truth.UNKNOWN,target,null,Transition.NOT_APPLICABLE,reasons,actual,"Fixed binding applicability unproved");
        if(f.gates().observation().truth()!=Truth.TRUE)
            return answer(f.gates().observation().truth()==Truth.FALSE?Truth.FALSE:Truth.UNKNOWN,target,null,
                    Transition.NOT_APPLICABLE,reasons,actual,"No lawful formal observation");
        if(target==null||f.profitKnown()!=Truth.TRUE)
            return answer(Truth.UNKNOWN,target,null,Transition.NOT_APPLICABLE,reasons,actual,"Full P or exact threshold unavailable");
        Truth condition=f.observation().profit().compareTo(target)>=0?Truth.TRUE:Truth.FALSE;
        return answer(condition,target,null,Transition.NOT_APPLICABLE,reasons,actual,
                condition==Truth.TRUE?"P >= T; FIXED has no H or target latch":"Current P < T; no earlier target crossing is retained");
    }
    private static Map<String,String> basis(Fixed f,Input i) {
        var a=new LinkedHashMap<String,String>();
        a.put("configFormat","strategy-config-r01; already fixed typed parameters");
        a.put("mode",i.config instanceof FixedTarget?"FIXED":"TRAILING");
        a.put("scope",f.id().purpose()+":"+f.id().run());a.put("symbol",f.id().symbol());a.put("share",f.id().share());
        a.put("sellRef",f.id().sellRef());a.put("round",f.context().round());a.put("economicRevision",f.economy().revision());
        a.put("bindingProof",i.bindingApplicable.evidence().source());
        put(a,"B",f.economy().budget());put(a,"C",f.economy().cost());put(a,"Q",f.economy().quantity());put(a,"q",f.economy().sellQuantity());
        put(a,"P",f.observation()==null?null:f.observation().profit());
        if(f.observation()!=null) a.put("profitEvidence",f.observation().actual().source());
        return a;
    }
    private static Result answer(Truth condition,Rational target,Tracking next,Transition transition,
                                 List<String> reasons,Map<String,String> actual,String why) {
        var all=new ArrayList<>(reasons);all.add(why);
        return new Result(condition,target,next,transition,all,actual);
    }
    private static void put(Map<String,String> map,String key,Rational value) { map.put(key,value==null?"UNKNOWN":value.toString()); }
    private static void positive(Rational value,String name) { require(value!=null&&value.signum()>0,name+" must be positive"); }
}
