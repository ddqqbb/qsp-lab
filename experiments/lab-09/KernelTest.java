import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/** Hand-written expected outcomes/numbers from fixed contract examples; no expected value calls Kernel math. */
public final class KernelTest {
    static int assertions;
    static final Kernel.Model MODEL = new Kernel.Model(d(".05"), d(".05"), d(".001"), d(".01"));
    static BigDecimal d(String x) { return new BigDecimal(x); }
    static Kernel.Order buy(String q, long at) { return new Kernel.Order("original-buy", Kernel.Side.BUY, Kernel.Tif.IOC, at, d(q), d("100")); }
    static Kernel.Order sell() { return new Kernel.Order("original-sell", Kernel.Side.SELL, Kernel.Tif.GTC, 15_520_000L, d("1"), d("100")); }
    static void eq(Object expected, Object actual, String label) {
        assertions++;
        if (!expected.equals(actual)) throw new AssertionError(label + " expected=" + expected + " actual=" + actual);
    }
    static void num(String expected, BigDecimal actual, String label) {
        assertions++;
        if (d(expected).compareTo(actual) != 0) throw new AssertionError(label + " expected=" + expected + " actual=" + actual);
    }
    static void outcome(String label, Kernel.Outcome expected, Kernel.Order order, Kernel.Frame f, Kernel.Context c) {
        var result = Kernel.observe(order, f, c, MODEL);
        eq(expected, result.outcome(), label);
        System.out.println("KERNEL " + label + " => " + result.outcome() + "/" + result.reason());
    }
    static void throwsArithmetic(Runnable r, String label) {
        assertions++;
        try { r.run(); } catch (ArithmeticException e) { return; }
        throw new AssertionError(label + " did not reject overflow");
    }
    static void throwsIllegal(Runnable r, String label) {
        assertions++;
        try { r.run(); } catch (IllegalArgumentException e) { return; }
        throw new AssertionError(label + " did not reject invalid input");
    }
    static void killed(String label, Object expected, Object bad) {
        assertions++;
        if (expected.equals(bad)) throw new AssertionError("non-discriminating mutant fixture " + label);
        System.out.println("MUTANT " + label + " wrong=" + bad + " oracle=" + expected + " REJECTED");
    }
    // Deliberately broken input-driven candidates, isolated from the tested kernel.
    // They model the actual mistake instead of assigning an expected wrong result.
    static Kernel.Outcome badReceivedOnly(Kernel.Order order, Kernel.Frame frame, Kernel.Context c) {
        if (frame.target().to() > c.knownThroughUs()) return Kernel.Outcome.WAIT;
        long cutoff = c.closure() == null ? c.liveCutoff().capturedAtUs() : c.closure().boundaryAtUs();
        if (frame.receivedAtUs() > cutoff) return Kernel.Outcome.RESTRICTED;
        // BUG: receipt time substitutes for acceptance/publication/processing and closed-range proof.
        int cmp = frame.close().compareTo(order.price());
        return (order.side() == Kernel.Side.BUY ? cmp <= 0 : cmp >= 0)
            ? Kernel.Outcome.FILLED : Kernel.Outcome.PRICE_NOT_MATCHED;
    }
    static Kernel.ActionOrder badUnknownAsTie(Kernel.RelativeOrder relation, boolean legalObservation) {
        if (relation == Kernel.RelativeOrder.CONTROL_FIRST || !legalObservation)
            return Kernel.ActionOrder.CONTROL_ONLY;
        // BUG: absence of a proven order is folded into a proven common boundary.
        return switch (relation) {
            case OBSERVATION_FIRST, SAME_BOUNDARY, UNPROVEN -> Kernel.ActionOrder.OBSERVATION_THEN_CONTROL;
            case CONTROL_FIRST -> throw new AssertionError("already handled");
        };
    }
    static Kernel.Outcome badMaxCursorPrefix(Kernel.Order order, Kernel.Frame frame, long processedThrough) {
        if (order.tif() != Kernel.Tif.GTC || frame.target().from() < order.buildAtUs())
            return Kernel.Outcome.NOT_APPLICABLE;
        if (frame.target().to() > processedThrough) return Kernel.Outcome.WAIT;
        // BUG: maximum scalar position stands in for every original predecessor receipt.
        int cmp = frame.close().compareTo(order.price());
        return (order.side() == Kernel.Side.BUY ? cmp <= 0 : cmp >= 0)
            ? Kernel.Outcome.FILLED : Kernel.Outcome.PRICE_NOT_MATCHED;
    }
    static Kernel.Frame frame(Kernel.Completion completion, boolean covered, long count,
                              String b, String q, String tb, String tq, Kernel.PriceKind kind, String close) {
        return new Kernel.Frame(new Kernel.Interval(16_000_000, 17_000_000), "synthetic-evidence",
            completion, covered, true, count, d(b), d(q), d(tb), d(tq), kind, close == null ? null : d(close),
            -1, -1, null, -1);
    }
    static Kernel.Context shadow(long through, long at, Kernel.LiveCutoff cutoff, Kernel.Closure closure) {
        return new Kernel.Context(Kernel.Purpose.SHADOW, 16_000_000, through, at, cutoff, closure,
            List.of(), Kernel.Qualification.VERIFIED, Kernel.OrderState.OPEN, true);
    }
    public static void main(String[] args) {
        long[][] targetCases = {{15_520_000,16_000_000,17_000_000},{15_999_999,16_000_000,17_000_000},
            {16_000_000,16_000_000,17_000_000},{16_000_001,17_000_000,18_000_000},
            {-1,0,1_000_000},{-1_000_000,-1_000_000,0}};
        for (long[] tc : targetCases) {
            var actual = Kernel.firstTarget(tc[0]);
            eq(tc[1], actual.from(), "first-target-from"); eq(tc[2], actual.to(), "first-target-to");
        }
        throwsArithmetic(() -> Kernel.firstTarget(Long.MAX_VALUE), "first-target-overflow");
        throwsIllegal(() -> new Kernel.Interval(16_000_001,17_000_001), "non-grid");
        System.out.println("KERNEL first-target boundary fixtures and overflow PASS");

        var history = Kernel.Context.history(16_000_000,17_000_000,17_000_000);
        var trade100 = Kernel.Frame.trade(16_000_000,"100");
        var buy = buy(".123",15_520_000);
        outcome("buy-equality", Kernel.Outcome.FILLED, buy, trade100, history);
        outcome("buy-favorable-proxy", Kernel.Outcome.FILLED, buy, Kernel.Frame.trade(16_000_000,"99"), history);
        outcome("buy-unfavorable", Kernel.Outcome.PRICE_NOT_MATCHED, buy, Kernel.Frame.trade(16_000_000,"101"), history);
        outcome("sell-equality", Kernel.Outcome.FILLED, sell(), trade100, history);
        outcome("sell-unfavorable", Kernel.Outcome.PRICE_NOT_MATCHED, sell(), Kernel.Frame.trade(16_000_000,"99"), history);
        var actualBuy = Kernel.observe(buy, Kernel.Frame.trade(16_000_000,"99"), history, MODEL).fill();
        num("100", actualBuy.price(), "fixed-price-not-close"); num("12.3",actualBuy.quote(),"exact-quote");
        num(".007",actualBuy.fee(),"buy-ceil"); num(".116",actualBuy.netReceipt(),"net-base");
        eq("BASE",actualBuy.feeAsset(),"fee-asset"); eq(17_000_000L,actualBuy.businessAtUs(),"bt-businessAt");
        var fractionalSell = new Kernel.Order("fractional-sell",Kernel.Side.SELL,Kernel.Tif.GTC,15_520_000,d(".123"),d("100"));
        var actualSell = Kernel.fill(fractionalSell,MODEL,17_000_000);
        num(".62",actualSell.fee(),"sell-ceil"); num("11.68",actualSell.netReceipt(),"net-quote");
        num(".001",Kernel.ceilUnit(d(".001"),d(".001")),"exact-fee-unit");
        num("0",Kernel.ceilUnit(d("0"),d(".001")),"explicit-zero-fee");
        outcome("net-base-zero-protected",Kernel.Outcome.UNKNOWN,buy(".001",15_520_000),trade100,history);
        throwsIllegal(() -> new Kernel.Model(null,d(".05"),d(".001"),d(".01")),"missing-rate-not-zero");
        System.out.println("KERNEL exact fees BUY=.007/net=.116 SELL=.62/net=11.68 PASS");

        var zero = frame(Kernel.Completion.CLOSED,true,0,"0","0","0","0",Kernel.PriceKind.UNAVAILABLE,null);
        outcome("zero-trade-no-close",Kernel.Outcome.NO_TRADE,buy,zero,history);
        var carried = frame(Kernel.Completion.CLOSED,true,0,"0","0","0","0",Kernel.PriceKind.CARRIED_CLOSE,"99");
        outcome("carried-close-not-execution",Kernel.Outcome.NO_TRADE,buy,carried,history);
        outcome("zero-count-conflicts-new-trade-kind",Kernel.Outcome.UNKNOWN,buy,
            frame(Kernel.Completion.CLOSED,true,0,"0","0","0","0",Kernel.PriceKind.TRADE,"99"),history);
        var missing = new Kernel.Frame(zero.target(),null,Kernel.Completion.UNKNOWN,false,false,0,
            d("0"),d("0"),d("0"),d("0"),Kernel.PriceKind.UNAVAILABLE,null,-1,-1,null,-1);
        outcome("missing-row-not-zero",Kernel.Outcome.UNKNOWN,buy,missing,history);
        outcome("missing-coverage-not-zero",Kernel.Outcome.UNKNOWN,buy,
            frame(Kernel.Completion.CLOSED,false,0,"0","0","0","0",Kernel.PriceKind.UNAVAILABLE,null),history);
        outcome("single-zero-not-zero-trade",Kernel.Outcome.UNKNOWN,buy,
            frame(Kernel.Completion.CLOSED,true,1,"0","1","0","0",Kernel.PriceKind.TRADE,"99"),history);
        outcome("forming-not-final",Kernel.Outcome.WAIT,buy,
            frame(Kernel.Completion.FORMING,true,1,"1","100","0","0",Kernel.PriceKind.TRADE,"99"),history);
        outcome("future-second-no-lookahead",Kernel.Outcome.WAIT,buy,trade100,
            Kernel.Context.history(16_000_000,16_800_000,16_800_000));
        outcome("before-non-grid-start",Kernel.Outcome.UNKNOWN,buy,trade100,
            Kernel.Context.history(16_500_000,17_000_000,17_000_000));
        outcome("machine-clock-not-history-clock",Kernel.Outcome.UNKNOWN,buy,trade100,
            Kernel.Context.history(16_000_000,17_000_000,99_000_000));
        outcome("IOC-never-moves",Kernel.Outcome.NOT_APPLICABLE,buy,Kernel.Frame.trade(17_000_000,"99"),
            Kernel.Context.history(16_000_000,18_000_000,18_000_000));
        outcome("GTC-unproven-earlier-second",Kernel.Outcome.UNKNOWN,sell(),Kernel.Frame.trade(17_000_000,"101"),
            Kernel.Context.history(16_000_000,18_000_000,18_000_000));
        var provenFirst = List.of(new Kernel.Prior(new Kernel.Interval(16_000_000,17_000_000),Kernel.Outcome.NO_TRADE,"original-observation-16"));
        var later = new Kernel.Context(Kernel.Purpose.BACKTEST,16_000_000,18_000_000,18_000_000,null,null,
            provenFirst,Kernel.Qualification.VERIFIED,Kernel.OrderState.OPEN,true);
        outcome("GTC-proven-earlier-zero",Kernel.Outcome.FILLED,sell(),Kernel.Frame.trade(17_000_000,"101"),later);
        var alreadyFilled = new Kernel.Context(Kernel.Purpose.BACKTEST,16_000_000,18_000_000,18_000_000,null,null,
            provenFirst,Kernel.Qualification.VERIFIED,Kernel.OrderState.FILLED,true);
        outcome("whole-order-fill-terminal-not-new-target",Kernel.Outcome.NOT_APPLICABLE,sell(),
            Kernel.Frame.trade(17_000_000,"101"),alreadyFilled);

        var early = trade100.live(17_150_000,17_160_000,"publisher-1",5);
        var cut = new Kernel.LiveCutoff(17_180_000,"publisher-1",5);
        var live = shadow(17_000_000,17_180_000,cut,null);
        outcome("live-accepted-and-processed",Kernel.Outcome.FILLED,buy,early,live);
        eq(17_180_000L,Kernel.observe(buy,early,live,MODEL).fill().businessAtUs(),"live-not-target-end");
        var closed = new Kernel.Closure(16_000_000,17_000_000,17_200_000,"actual-fixed-input-F");
        outcome("late-after-actual-F",Kernel.Outcome.RESTRICTED,buy,
            trade100.live(17_250_000,17_260_000,"publisher-1",6),
            shadow(17_000_000,17_300_000,new Kernel.LiveCutoff(17_300_000,"publisher-1",6),closed));
        outcome("received-before-F-accepted-after-F",Kernel.Outcome.RESTRICTED,buy,
            trade100.live(17_150_000,17_210_000,"publisher-1",6),
            shadow(17_000_000,17_300_000,new Kernel.LiveCutoff(17_300_000,"publisher-1",6),closed));
        outcome("acceptedSeq-outside-capture",Kernel.Outcome.WAIT,buy,
            trade100.live(17_150_000,17_160_000,"publisher-1",6),live);
        outcome("epoch-mismatch-no-wallclock-proof",Kernel.Outcome.UNKNOWN,buy,
            trade100.live(17_150_000,17_160_000,"publisher-2",5),live);
        outcome("received-alone-insufficient",Kernel.Outcome.UNKNOWN,buy,
            trade100.live(17_150_000,-1,null,-1),live);
        outcome("failed-computation-does-not-reopen-F",Kernel.Outcome.RESTRICTED,buy,early,
            shadow(17_000_000,17_300_000,new Kernel.LiveCutoff(17_300_000,"publisher-1",6),closed));
        var earlierFence = new Kernel.Closure(15_000_000,16_000_000,16_800_000,"earlier-actual-F");
        outcome("F-before-end-does-not-close-future",Kernel.Outcome.FILLED,buy,
            trade100.live(17_250_000,17_260_000,"publisher-1",6),
            shadow(17_000_000,17_300_000,new Kernel.LiveCutoff(17_300_000,"publisher-1",6),earlierFence));
        outcome("paused-no-invented-F",Kernel.Outcome.FILLED,buy,
            trade100.live(17_250_000,17_260_000,"publisher-1",6),
            shadow(17_000_000,17_300_000,new Kernel.LiveCutoff(17_300_000,"publisher-1",6),null));
        eq(false,Kernel.newAutomaticAllowed(true,false,false,false),"new-auto-remains-blocked");
        var unknownOld = new Kernel.Context(Kernel.Purpose.SHADOW,16_000_000,17_000_000,17_180_000,cut,null,
            List.of(),Kernel.Qualification.UNKNOWN,Kernel.OrderState.OPEN,true);
        outcome("restart-does-not-prove-old-order",Kernel.Outcome.UNKNOWN,buy,early,unknownOld);

        eq(Kernel.ActionOrder.OBSERVATION_THEN_CONTROL,Kernel.orderAtBoundary(Kernel.RelativeOrder.SAME_BOUNDARY,true),"same-real-boundary");
        eq(Kernel.ActionOrder.CONTROL_ONLY,Kernel.orderAtBoundary(Kernel.RelativeOrder.SAME_BOUNDARY,false),"illegal-observation-does-not-win-tie");
        eq(Kernel.ActionOrder.UNKNOWN,Kernel.orderAtBoundary(Kernel.RelativeOrder.UNPROVEN,true),"unknown-boundary-not-tie");
        eq(Kernel.ActionOrder.CONTROL_ONLY,Kernel.orderAtBoundary(Kernel.RelativeOrder.CONTROL_FIRST,true),"known-cancel-first");
        System.out.println("KERNEL control precedence: same/legal=observe-first; unproven=UNKNOWN; cancel-first=no-fill PASS");

        // Executable deliberately wrong candidates, each defeated by an independent literal oracle.
        killed("millisecond-truncation",17_000_000L,((16_000_001L / 1000 + 999) / 1000) * 1_000_000L);
        killed("missing-row-is-zero",Kernel.Outcome.UNKNOWN,missing.tradeCount() == 0 ? Kernel.Outcome.NO_TRADE : Kernel.Outcome.UNKNOWN);
        var acceptedAfterF = trade100.live(17_150_000,17_210_000,"publisher-1",6);
        var afterClosedF = shadow(17_000_000,17_300_000,
            new Kernel.LiveCutoff(17_300_000,"publisher-1",6),closed);
        killed("received-only-live",Kernel.Outcome.RESTRICTED,badReceivedOnly(buy,acceptedAfterF,afterClosedF));
        eq(Kernel.Outcome.RESTRICTED,badReceivedOnly(buy,
            trade100.live(17_250_000,17_260_000,"publisher-1",6),afterClosedF),"bad-received-candidate-late-input-control");
        eq(Kernel.Outcome.PRICE_NOT_MATCHED,badReceivedOnly(buy,
            Kernel.Frame.trade(16_000_000,"101").live(17_150_000,17_210_000,"publisher-1",6),afterClosedF),
            "bad-received-candidate-price-input-control");
        killed("unknown-boundary-is-tie",Kernel.ActionOrder.UNKNOWN,badUnknownAsTie(Kernel.RelativeOrder.UNPROVEN,true));
        eq(Kernel.ActionOrder.CONTROL_ONLY,badUnknownAsTie(Kernel.RelativeOrder.CONTROL_FIRST,true),"bad-tie-candidate-order-input-control");
        eq(Kernel.ActionOrder.CONTROL_ONLY,badUnknownAsTie(Kernel.RelativeOrder.SAME_BOUNDARY,false),"bad-tie-candidate-legality-input-control");
        killed("improve-fill-price-with-close","100",Kernel.Frame.trade(16_000_000,"99").close().toPlainString());
        killed("truncate-fee",d(".007"),d(".123").multiply(d(".05")).divide(d(".001"),0,RoundingMode.FLOOR).multiply(d(".001")));
        killed("max-cursor-proves-GTC-prefix",Kernel.Outcome.UNKNOWN,
            badMaxCursorPrefix(sell(),Kernel.Frame.trade(17_000_000,"101"),18_000_000));
        eq(Kernel.Outcome.WAIT,badMaxCursorPrefix(sell(),Kernel.Frame.trade(17_000_000,"101"),17_000_000),
            "bad-cursor-candidate-position-input-control");
        eq(Kernel.Outcome.PRICE_NOT_MATCHED,badMaxCursorPrefix(sell(),Kernel.Frame.trade(17_000_000,"99"),18_000_000),
            "bad-cursor-candidate-price-input-control");
        System.out.println("KERNEL PASS assertions=" + assertions + " scope=pure-algorithm/synthetic-owner-evidence");
    }
}
