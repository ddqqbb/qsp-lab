package lab12;

import java.math.BigDecimal;
import java.util.*;
import java.util.function.*;
import static lab12.Inputs.*;

/** Three pure signals and an ordinary two-level group walk. No signal or group state. */
public final class Signals {
    private Signals() {}
    private static final BigDecimal HUNDRED=new BigDecimal("100");
    public static final Version MA_ABOVE=new Version("MA_ABOVE","ma-above-r01");
    public static final Version PREVIOUS_CLOSE=new Version("PRICE_ABOVE_PREV_CLOSE","price-above-prev-close-r01");
    public static final Version TAKER_RATIO=new Version("TAKER_BUY_QUOTE_RATIO","taker-buy-quote-ratio-r01");
    public enum Operator { AND,OR,WEIGHTED }
    public enum NodeKind { ITEM,GROUP }
    public interface Parameters {}
    public record MaAbove(Indicators.Spec shortSpec,Indicators.Spec longSpec) implements Parameters {}
    public record PreviousClose() implements Parameters {}
    public record TakerRatio(BigDecimal threshold) implements Parameters {}
    public sealed interface Node permits Leaf,Group {
        boolean enabled();
        BigDecimal weight();
    }
    public record Leaf(String itemId,boolean enabled,BigDecimal weight,Version version,
            Position position,Parameters params) implements Node {}
    /** Root uses enabled=true and weight=null. Its children may be leaves or second-level groups. */
    public record Group(String groupId,Operator operator,BigDecimal threshold,boolean enabled,
            BigDecimal weight,List<Node> members) implements Node {
        public Group { members=List.copyOf(members); }
    }
    public record Requirement(Position position,Set<Field> fields,List<Indicators.Spec> indicators,
            boolean adjacentPredecessor) {
        public Requirement {
            Objects.requireNonNull(position);fields=Set.copyOf(fields);indicators=List.copyOf(indicators);
        }
    }
    public record Demand(String itemId,Version version,List<Requirement> requirements) {
        public Demand { requirements=List.copyOf(requirements); }
    }
    public record Comparison(String rule,BigDecimal left,BigDecimal right) {}
    public record Evaluation(Tri triState,List<Reason> reasons,List<Object> actualBasis) {
        public Evaluation {
            Objects.requireNonNull(triState);reasons=List.copyOf(reasons);actualBasis=List.copyOf(actualBasis);
        }
    }
    public record LeafResult(String itemId,Version version,Position position,Parameters parameters,
            Tri triState,List<Reason> reasons,List<Object> actualBasis) {
        public LeafResult { reasons=List.copyOf(reasons);actualBasis=List.copyOf(actualBasis); }
    }
    public record MemberResult(NodeKind nodeKind,String nodeId,Tri triState,
            BigDecimal weightPercent,Object resultRef) {}
    public record GroupResult(String groupId,Operator operator,Tri triState,List<MemberResult> members,
            BigDecimal thresholdPercent,BigDecimal lowerTrueWeight,BigDecimal upperTrueWeight) {
        public GroupResult { members=List.copyOf(members); }
    }
    public record Result(Context context,GroupResult root,Map<String,LeafResult> leaves,
            Map<String,GroupResult> groups,List<Demand> requirements) {
        public Result {
            leaves=Collections.unmodifiableMap(new LinkedHashMap<>(leaves));
            groups=Collections.unmodifiableMap(new LinkedHashMap<>(groups));
            requirements=List.copyOf(requirements);
        }
    }
    @FunctionalInterface public interface Evaluator {
        Evaluation evaluate(Leaf leaf,Market market,Indicators.Session indicators);
    }
    /** Ordinary in-process registration; unknown versions and duplicate registrations are errors. */
    public record Definition(String code,Version version,Class<? extends Parameters> parameterType,
            Consumer<Parameters> validator,Function<Leaf,List<Requirement>> requirements,Evaluator evaluator) {
        public Definition {
            text(code);Objects.requireNonNull(version);Objects.requireNonNull(parameterType);
            Objects.requireNonNull(validator);Objects.requireNonNull(requirements);Objects.requireNonNull(evaluator);
        }
        void validate(Leaf leaf) {
            require(parameterType.isInstance(leaf.params),"Wrong parameter type for "+version);
            validator.accept(leaf.params);
        }
    }
    public static final class Registry {
        private final Map<Version,Definition> definitions=new LinkedHashMap<>();
        private final Indicators.Registry indicators;
        public Registry() { this(Indicators.standard()); }
        public Registry(Indicators.Registry indicators) { this.indicators=Objects.requireNonNull(indicators); }
        public Indicators.Registry indicators() { return indicators; }
        public Registry register(Definition d) {
            Objects.requireNonNull(d);
            require(!definitions.containsKey(d.version),"Duplicate component/version registration");
            for(var old:definitions.values()) {
                require(!old.code.equals(d.code) || old.version.component().equals(d.version.component()),
                        "Display code belongs to another component");
                require(!old.version.component().equals(d.version.component()) || old.code.equals(d.code),
                        "One component must keep its stable display code");
            }
            definitions.put(d.version,d);return this;
        }
        public Definition definition(Version version) {
            Definition d=definitions.get(version);
            require(d!=null,"Unregistered signal component/version: "+version);return d;
        }
        public List<Definition> definitions() { return List.copyOf(definitions.values()); }
    }

    public static Registry builtins() {
        return builtins(Indicators.standard());
    }
    public static Registry builtins(Indicators.Registry indicators) {
        return new Registry(indicators)
            .register(new Definition("SIG-01",MA_ABOVE,MaAbove.class,p->{
                MaAbove ma=(MaAbove)p;indicators.validate(ma.shortSpec);indicators.validate(ma.longSpec);
            },leaf->{
                MaAbove ma=(MaAbove)leaf.params;
                return List.of(new Requirement(leaf.position,Set.of(),List.of(ma.shortSpec,ma.longSpec),false));
            },Signals::maAbove))
            .register(new Definition("SIG-02",PREVIOUS_CLOSE,PreviousClose.class,p->{},leaf->
                List.of(new Requirement(leaf.position,Set.of(Field.CLOSE),List.of(),true)),Signals::previousClose))
            .register(new Definition("SIG-03",TAKER_RATIO,TakerRatio.class,p->{
                BigDecimal t=((TakerRatio)p).threshold;
                require(t!=null && t.signum()>=0 && t.compareTo(HUNDRED)<=0,"Ratio threshold must be in [0,100]");
            },leaf->List.of(new Requirement(leaf.position,Set.of(Field.QUOTE,Field.TAKER_QUOTE),List.of(),false)),
                Signals::takerRatio));
    }

    public static void validate(Group root,Registry registry) {
        Objects.requireNonNull(root);Objects.requireNonNull(registry);
        require(root.enabled && root.weight==null,"Root has no disabled state or parent weight");
        validateGroup(root,registry,true,1,new HashSet<>(),new HashSet<>(),new IdentityHashMap<>());
    }
    private static void validateGroup(Group group,Registry registry,boolean active,int depth,
            Set<String> groupIds,Set<String> itemIds,IdentityHashMap<Node,Boolean> identities) {
        require(depth<=2,"Only two group levels are allowed");
        require(identities.put(group,Boolean.TRUE)==null,"Shared/cyclic configuration node");
        text(group.groupId);require(groupIds.add(group.groupId),"Duplicate groupId");
        Objects.requireNonNull(group.operator);
        if(group.operator==Operator.WEIGHTED)
            require(group.threshold!=null && group.threshold.signum()>0 && group.threshold.compareTo(HUNDRED)<=0,
                    "Weighted threshold must be in (0,100]");
        else require(group.threshold==null,"Threshold is meaningless outside WEIGHTED");
        int activeCount=0;BigDecimal activeWeight=BigDecimal.ZERO;
        for(Node member:group.members) {
            boolean memberActive=active && member.enabled();
            BigDecimal weight=member.weight();
            if(group.operator==Operator.WEIGHTED) {
                require(!memberActive || weight!=null,"Active weighted member needs a weight");
                if(weight!=null) require(weight.signum()>0 && weight.compareTo(HUNDRED)<=0,"Invalid member weight");
            } else require(weight==null,"Parent is not WEIGHTED; member weight is meaningless");
            if(memberActive) {
                activeCount++;
                if(group.operator==Operator.WEIGHTED) activeWeight=activeWeight.add(weight);
            }
            switch(member) {
                case Leaf leaf -> {
                    require(identities.put(leaf,Boolean.TRUE)==null,"Shared configuration node");
                    text(leaf.itemId);require(itemIds.add(leaf.itemId),"Duplicate itemId");
                    Objects.requireNonNull(leaf.version);Objects.requireNonNull(leaf.position);
                    registry.definition(leaf.version).validate(leaf);
                }
                case Group child -> validateGroup(child,registry,memberActive,depth+1,groupIds,itemIds,identities);
            }
        }
        if(active) {
            require(activeCount>0,"Active group cannot be empty");
            if(group.operator==Operator.WEIGHTED)
                require(activeWeight.compareTo(HUNDRED)==0,"Active weights must sum exactly to 100");
        }
    }

    public static Result evaluate(Group root,Registry registry,Market market,Indicators.Session indicators) {
        validate(root,registry);
        Objects.requireNonNull(market);Objects.requireNonNull(indicators);
        require(market.equals(indicators.market()),"Signals and indicators must use the same fixed round input");
        var leaves=new LinkedHashMap<String,LeafResult>();
        var groups=new LinkedHashMap<String,GroupResult>();
        var demands=new ArrayList<Demand>();
        GroupResult result=evaluateGroup(root,registry,market,indicators,leaves,groups,demands);
        return new Result(market.context(),result,leaves,groups,demands);
    }
    private static GroupResult evaluateGroup(Group group,Registry registry,Market market,
            Indicators.Session indicators,Map<String,LeafResult> leaves,Map<String,GroupResult> groups,
            List<Demand> demands) {
        var members=new ArrayList<MemberResult>();
        for(Node node:group.members) {
            if(!node.enabled()) continue;
            // Do not short-circuit: each active leaf supplies its real result and necessary state/basis.
            switch(node) {
                case Leaf leaf -> {
                    Definition definition=registry.definition(leaf.version);
                    demands.add(new Demand(leaf.itemId,leaf.version,definition.requirements.apply(leaf)));
                    Evaluation evaluated=Objects.requireNonNull(definition.evaluator.evaluate(leaf,market,indicators));
                    var result=new LeafResult(leaf.itemId,leaf.version,leaf.position,leaf.params,
                            evaluated.triState,evaluated.reasons,evaluated.actualBasis);
                    leaves.put(leaf.itemId,result);
                    members.add(new MemberResult(NodeKind.ITEM,leaf.itemId,result.triState,leaf.weight,result));
                }
                case Group child -> {
                    GroupResult result=evaluateGroup(child,registry,market,indicators,leaves,groups,demands);
                    members.add(new MemberResult(NodeKind.GROUP,child.groupId,result.triState,child.weight,result));
                }
            }
        }
        Tri state;BigDecimal lower=null,upper=null;
        List<Tri> states=members.stream().map(MemberResult::triState).toList();
        switch(group.operator) {
            case AND -> state=Inputs.and(states);
            case OR -> state=Inputs.or(states);
            case WEIGHTED -> {
                lower=BigDecimal.ZERO;upper=BigDecimal.ZERO;
                for(MemberResult member:members) {
                    if(member.triState==Tri.TRUE) lower=lower.add(member.weightPercent);
                    if(member.triState!=Tri.FALSE) upper=upper.add(member.weightPercent);
                }
                state=lower.compareTo(group.threshold)>=0?Tri.TRUE:
                        upper.compareTo(group.threshold)<0?Tri.FALSE:Tri.UNKNOWN;
            }
            default -> throw new AssertionError("Unreachable operator");
        }
        var result=new GroupResult(group.groupId,group.operator,state,members,group.threshold,lower,upper);
        groups.put(group.groupId,result);return result;
    }

    private static Evaluation maAbove(Leaf leaf,Market market,Indicators.Session indicators) {
        MaAbove ma=(MaAbove)leaf.params;
        var shorter=indicators.evaluate(ma.shortSpec,leaf.position);
        var longer=indicators.evaluate(ma.longSpec,leaf.position);
        var reasons=new ArrayList<Reason>();
        if(shorter.reason()!=null) reasons.add(shorter.reason());
        if(longer.reason()!=null) reasons.add(longer.reason());
        if(!reasons.isEmpty()) return new Evaluation(Tri.UNKNOWN,reasons,List.of(shorter,longer));
        return new Evaluation(shorter.value().compareTo(longer.value())>0?Tri.TRUE:Tri.FALSE,List.of(),
                List.of(shorter,longer,new Comparison("short > long",shorter.value(),longer.value())));
    }
    private static Evaluation previousClose(Leaf leaf,Market market,Indicators.Session indicators) {
        Reading selected=market.read(leaf.position,Field.CLOSE);
        long prior;
        try { prior=Math.subtractExact(leaf.position.openAt(market.context()),STEP); }
        catch(ArithmeticException limited) {
            return new Evaluation(Tri.UNKNOWN,List.of(Reason.RESOURCE_LIMIT),List.of(selected));
        }
        Reading previous=market.read(prior,false,Field.CLOSE);
        List<Reason> reasons=readingReasons(selected,previous);
        if(!reasons.isEmpty()) return new Evaluation(Tri.UNKNOWN,reasons,List.of(selected,previous));
        return new Evaluation(selected.value().compareTo(previous.value())>0?Tri.TRUE:Tri.FALSE,List.of(),
                List.of(selected,previous,new Comparison("selected close > exact previous completed close",
                        selected.value(),previous.value())));
    }
    private static Evaluation takerRatio(Leaf leaf,Market market,Indicators.Session indicators) {
        Reading quote=market.read(leaf.position,Field.QUOTE);
        Reading taker=market.read(leaf.position,Field.TAKER_QUOTE);
        List<Reason> reasons=readingReasons(quote,taker);
        if(!reasons.isEmpty()) return new Evaluation(Tri.UNKNOWN,reasons,List.of(quote,taker));
        if(taker.value().compareTo(quote.value())>0)
            return new Evaluation(Tri.UNKNOWN,List.of(Reason.INVALID_FIELD),List.of(quote,taker));
        if(quote.value().signum()==0)
            return new Evaluation(Tri.UNKNOWN,List.of(Reason.ZERO_QUOTE_VOLUME),List.of(quote,taker));
        try {
            BigDecimal left=taker.value().multiply(HUNDRED);
            BigDecimal right=quote.value().multiply(((TakerRatio)leaf.params).threshold);
            return new Evaluation(left.compareTo(right)>=0?Tri.TRUE:Tri.FALSE,List.of(),
                    List.of(quote,taker,new Comparison("100 * takerBuyQuote >= quoteVolume * thresholdPercent",left,right)));
        } catch(ArithmeticException invalid) {
            return new Evaluation(Tri.UNKNOWN,List.of(Reason.CALCULATION_ERROR),List.of(quote,taker));
        }
    }
    private static List<Reason> readingReasons(Reading... readings) {
        var reasons=new ArrayList<Reason>();
        for(Reading reading:readings) if(reading.reason()!=null) reasons.add(reading.reason());
        return reasons;
    }
}
