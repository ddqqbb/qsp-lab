package lab13;

import java.util.*;
import static lab13.Domain.*;

/** One old EXIT calculation; all outputs remain uncommitted values with no execution capability. */
public final class SellEngine {
    private SellEngine() {}
    public enum Outcome { EXIT,HOLD,SKIP,UNKNOWN }
    public record NextShareState(TakeProfit.Tracking tracking,StopLoss.State stop) {}
    public record ProposedExit(String id,String subject,Context context,Advice advice) {}
    public record Decision(String subject,Fixed fixed,TakeProfit.Result profit,StopLoss.Result stop,
                           NextShareState next,ProposedExit proposed,Outcome outcome,List<String> reasons) {
        public Decision { reasons=List.copyOf(reasons); }
    }
    public static Decision evaluate(Fixed f,TakeProfit.Input profitInput,StopLoss.Input stopInput,Portfolio portfolio) {
        Objects.requireNonNull(portfolio);
        // Priority selects an action only. Neither routine overwrites the other's proposed fields.
        TakeProfit.Result profit=TakeProfit.evaluate(f,profitInput);
        StopLoss.Result stop=StopLoss.evaluate(f,stopInput,portfolio);
        var reasons=new ArrayList<String>();reasons.addAll(profit.reasons());reasons.addAll(stop.reasons());
        Advice selected=null;Outcome outcome;
        if(stop.priority()!=Truth.FALSE) {
            selected=stop.advice();
            outcome=selected!=null?Outcome.EXIT:stop.priority()==Truth.UNKNOWN||stop.eligibility()==Truth.UNKNOWN?
                    Outcome.UNKNOWN:Outcome.SKIP;
            reasons.add("Stop priority is "+stop.priority()+"; do not fall through to overlapping take-profit");
        } else {
            Truth permission=and(f.automaticSell(),f.gates().profitExecution().truth(),
                    not(f.responsibility().occupied()),f.fullQuantity());
            Truth ready=and(profit.condition(),permission);
            if(ready==Truth.TRUE) {
                Target target=new Target(SolveKind.PROFIT_FLOOR,profit.target(),null);
                Solution solved=portfolio.solve(f,target);
                Truth status=solutionStatus(f,target,solved);
                if(status==Truth.TRUE) selected=new Advice(profitInput.config() instanceof TakeProfit.FixedTarget?
                        ExitKind.FIXED:ExitKind.TRAILING,f.economy().sellQuantity(),solved.price(),profit.target(),
                        null,null,null,solved.actual());
                reasons.add("Portfolio profit-floor result="+status+"; Trading still sets and rechecks actual order price");
                outcome=selected!=null?Outcome.EXIT:status==Truth.UNKNOWN?Outcome.UNKNOWN:Outcome.SKIP;
            } else outcome=permission==Truth.FALSE?Outcome.SKIP:ready==Truth.UNKNOWN?Outcome.UNKNOWN:Outcome.HOLD;
            reasons.add("Take-profit condition="+profit.condition()+", independent action permission="+permission);
        }
        if(selected!=null) {
            require(f.fullQuantity()==Truth.TRUE,"Advice requires the proved complete sell quantity");
            require(selected.quantity().equals(f.economy().sellQuantity()),"Advice changed the full quantity");
        }
        String subject="EXIT("+f.id().share()+")";
        ProposedExit proposed=selected==null?null:new ProposedExit(f.context().round()+":"+subject,subject,f.context(),selected);
        return new Decision(subject,f,profit,stop,new NextShareState(profit.next(),stop.next()),proposed,outcome,reasons);
    }
}
