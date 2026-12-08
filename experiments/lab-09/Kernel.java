import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Objects;

/**
 * LAB-09 pure projection of fixed TR-14/15/16/17 contracts; not an authorization API.
 * Frame/Context are synthetic owner-evidence adapters for this experiment. Production
 * source proof, currentness, atomic owner joins and persistence are not implemented here.
 * No wall clock, network, account, callback, mutable wallet or scheduling dependency.
 */
public final class Kernel {
    private Kernel() {}
    public static final long SECOND = 1_000_000L;
    public enum Purpose { BACKTEST, SHADOW }
    public enum Side { BUY, SELL }
    public enum Tif { IOC, GTC }
    public enum PriceKind { TRADE, CARRIED_CLOSE, UNAVAILABLE }
    public enum Completion { CLOSED, FORMING, UNKNOWN }
    public enum OrderState { OPEN, FILLED, CANCELLED, UNKNOWN }
    public enum Qualification { VERIFIED, UNKNOWN }
    public enum Outcome { WAIT, UNKNOWN, NO_TRADE, PRICE_NOT_MATCHED, FILLED, RESTRICTED, NOT_APPLICABLE }
    public enum RelativeOrder { OBSERVATION_FIRST, CONTROL_FIRST, SAME_BOUNDARY, UNPROVEN }
    public enum ActionOrder { OBSERVATION_THEN_CONTROL, CONTROL_ONLY, UNKNOWN }

    public record Interval(long from, long to) {
        public Interval {
            if (Math.floorMod(from, SECOND) != 0 || Math.subtractExact(to, from) != SECOND)
                throw new IllegalArgumentException("not an exact half-open second");
        }
    }
    public record Order(String key, Side side, Tif tif, long buildAtUs,
                        BigDecimal quantity, BigDecimal price) {
        public Order {
            Objects.requireNonNull(key); Objects.requireNonNull(side); Objects.requireNonNull(tif);
            if (key.isBlank() || quantity.signum() <= 0 || price.signum() <= 0)
                throw new IllegalArgumentException("invalid fixed order");
            firstTarget(buildAtUs); // fail closed on representational overflow
        }
    }
    public record Model(BigDecimal buyRate, BigDecimal sellRate,
                        BigDecimal baseFeeUnit, BigDecimal quoteFeeUnit) {
        public Model {
            validRate(buyRate); validRate(sellRate);
            if (baseFeeUnit == null || quoteFeeUnit == null || baseFeeUnit.signum() <= 0 || quoteFeeUnit.signum() <= 0)
                throw new IllegalArgumentException("missing/nonpositive fixed fee unit");
        }
    }
    public record Frame(Interval target, String contentId, Completion completion,
                        boolean covered, boolean semanticsProven, long tradeCount,
                        BigDecimal baseVolume, BigDecimal quoteVolume,
                        BigDecimal takerBaseVolume, BigDecimal takerQuoteVolume,
                        PriceKind priceKind, BigDecimal close,
                        long receivedAtUs, long acceptedAtUs, String inputEpoch, long acceptedSeq) {
        public Frame {
            Objects.requireNonNull(target); Objects.requireNonNull(completion); Objects.requireNonNull(priceKind);
        }
        public static Frame trade(long from, String close) {
            return new Frame(new Interval(from, Math.addExact(from, SECOND)), "synthetic-1s-" + from,
                Completion.CLOSED, true, true, 1, dec("2"), dec("200"), dec("1"), dec("100"),
                PriceKind.TRADE, dec(close), -1, -1, null, -1);
        }
        public Frame live(long received, long accepted, String epoch, long seq) {
            return new Frame(target, contentId, completion, covered, semanticsProven, tradeCount,
                baseVolume, quoteVolume, takerBaseVolume, takerQuoteVolume, priceKind, close,
                received, accepted, epoch, seq);
        }
    }
    /** A real synthetic capture, not a planned round time. Equal timestamps still need epoch/sequence. */
    public record LiveCutoff(long capturedAtUs, String inputEpoch, long acceptedSeq) {}
    /** Only already durable and independently justified closure evidence may construct this adapter. */
    public record Closure(long from, long to, long boundaryAtUs, String reason) {
        public Closure {
            if (from > to || to > boundaryAtUs || reason == null || reason.isBlank())
                throw new IllegalArgumentException("invalid closure evidence");
        }
        boolean covers(Interval t) { return from <= t.from && t.to <= to; }
    }
    /** Original durable per-order result; a scalar maximum cursor cannot construct equivalent evidence. */
    public record Prior(Interval target, Outcome outcome, String receipt) {}
    public record Context(Purpose purpose, long allowedFromUs, long knownThroughUs, long businessAtUs,
                          LiveCutoff liveCutoff, Closure closure, List<Prior> prior,
                          Qualification oldOrderQualification, OrderState orderState,
                          boolean protectionsProven) {
        public Context { prior = List.copyOf(prior); }
        public static Context history(long allowedFrom, long knownThrough, long businessAt) {
            return new Context(Purpose.BACKTEST, allowedFrom, knownThrough, businessAt, null, null,
                List.of(), Qualification.VERIFIED, OrderState.OPEN, true);
        }
    }
    public record Fill(BigDecimal quantity, BigDecimal price, BigDecimal quote,
                       String feeAsset, BigDecimal fee, BigDecimal netReceipt, long businessAtUs) {}
    public record Decision(Outcome outcome, String reason, Fill fill) {
        public Decision {
            if ((outcome == Outcome.FILLED) != (fill != null))
                throw new IllegalArgumentException("fill/result mismatch");
        }
    }

    public static Interval firstTarget(long buildAtUs) {
        long k = Math.floorDiv(buildAtUs, SECOND);
        if (Math.floorMod(buildAtUs, SECOND) != 0) k = Math.addExact(k, 1);
        long from = Math.multiplyExact(k, SECOND);
        return new Interval(from, Math.addExact(from, SECOND));
    }
    public static BigDecimal dec(String text) { return new BigDecimal(text); }
    private static void validRate(BigDecimal rate) {
        if (rate == null || rate.signum() < 0 || rate.compareTo(dec("0.05")) > 0)
            throw new IllegalArgumentException("missing/out-of-range fixed rate");
    }
    public static BigDecimal ceilUnit(BigDecimal amount, BigDecimal unit) {
        if (amount == null || unit == null || amount.signum() < 0 || unit.signum() <= 0)
            throw new IllegalArgumentException("invalid exact quantization");
        return amount.divide(unit, 0, RoundingMode.CEILING).multiply(unit);
    }
    public static Fill fill(Order order, Model model, long businessAtUs) {
        BigDecimal quote = order.quantity.multiply(order.price);
        boolean buy = order.side == Side.BUY;
        BigDecimal fee = ceilUnit((buy ? order.quantity : quote).multiply(buy ? model.buyRate : model.sellRate),
            buy ? model.baseFeeUnit : model.quoteFeeUnit);
        BigDecimal net = (buy ? order.quantity : quote).subtract(fee);
        if ((buy && net.signum() <= 0) || (!buy && net.signum() < 0))
            throw new IllegalArgumentException("fixed fees violate net-receipt protection");
        return new Fill(order.quantity, order.price, quote, buy ? "BASE" : "USDT", fee, net, businessAtUs);
    }
    private static Decision result(Outcome result, String reason) { return new Decision(result, reason, null); }
    private static boolean nonnegative(BigDecimal n) { return n != null && n.signum() >= 0; }
    private static boolean zero(BigDecimal n) { return n != null && n.signum() == 0; }
    private static boolean completePrior(Order order, Frame frame, Context context) {
        long next = firstTarget(order.buildAtUs).from;
        for (Prior p : context.prior) {
            if (p.target.from != next || p.target.to > frame.target.from || p.receipt == null || p.receipt.isBlank())
                return false;
            if (p.outcome != Outcome.NO_TRADE && p.outcome != Outcome.PRICE_NOT_MATCHED && p.outcome != Outcome.RESTRICTED)
                return false;
            next = p.target.to;
        }
        return next == frame.target.from;
    }

    public static Decision observe(Order order, Frame frame, Context c, Model model) {
        if (c.oldOrderQualification != Qualification.VERIFIED || c.orderState == OrderState.UNKNOWN)
            return result(Outcome.UNKNOWN, "OLD_ORDER_QUALIFICATION");
        if (c.orderState != OrderState.OPEN) return result(Outcome.NOT_APPLICABLE, "ORIGINAL_TERMINAL_RESULT");
        Interval first = firstTarget(order.buildAtUs);
        if (frame.target.from < first.from || (order.tif == Tif.IOC && !frame.target.equals(first)))
            return result(Outcome.NOT_APPLICABLE, "ORIGINAL_TARGET_IMMUTABLE");
        if (frame.target.from < c.allowedFromUs) return result(Outcome.UNKNOWN, "BEFORE_ALLOWED_INPUT");
        // Never inspect terminal contents or label a future interval missing, even when a fence exists.
        if (frame.target.to > c.businessAtUs || frame.target.to > c.knownThroughUs)
            return result(Outcome.WAIT, "NOT_LEGALLY_COMPLETE_YET");
        if (order.tif == Tif.GTC && !completePrior(order, frame, c))
            return result(Outcome.UNKNOWN, "UNPROVEN_NECESSARY_PREDECESSOR");
        if (c.purpose == Purpose.SHADOW && c.closure != null && c.closure.covers(frame.target))
            return result(Outcome.RESTRICTED, "RELIABLY_CLOSED_PAST:" + c.closure.reason);
        if (c.purpose == Purpose.BACKTEST && c.businessAtUs != frame.target.to)
            return result(Outcome.UNKNOWN, "HISTORICAL_BUSINESS_BOUNDARY");
        if (c.purpose == Purpose.SHADOW) {
            LiveCutoff cut = c.liveCutoff;
            if (cut == null || cut.inputEpoch == null || frame.inputEpoch == null ||
                !cut.inputEpoch.equals(frame.inputEpoch) || frame.acceptedSeq < 0 || cut.acceptedSeq < 0 ||
                frame.receivedAtUs < frame.target.to || frame.acceptedAtUs < frame.receivedAtUs)
                return result(Outcome.UNKNOWN, "LIVE_PUBLICATION_ORDER_UNPROVEN");
            if (cut.capturedAtUs > c.businessAtUs)
                return result(Outcome.UNKNOWN, "CAPTURE_AFTER_BUSINESS_EFFECT");
            if (frame.acceptedAtUs > cut.capturedAtUs || frame.acceptedSeq > cut.acceptedSeq)
                return result(Outcome.WAIT, "NOT_KNOWN_AT_ACTUAL_CAPTURE");
        }
        if (frame.completion == Completion.FORMING) return result(Outcome.WAIT, "SOURCE_STILL_FORMING");
        if (frame.contentId == null || frame.contentId.isBlank() || frame.completion != Completion.CLOSED ||
            !frame.covered || !frame.semanticsProven)
            return result(Outcome.UNKNOWN, "MISSING_COMPLETION_OR_COVERAGE_PROOF");
        if (!nonnegative(frame.baseVolume) || !nonnegative(frame.quoteVolume) ||
            !nonnegative(frame.takerBaseVolume) || !nonnegative(frame.takerQuoteVolume) || frame.tradeCount < 0 ||
            frame.takerBaseVolume.compareTo(frame.baseVolume) > 0 || frame.takerQuoteVolume.compareTo(frame.quoteVolume) > 0)
            return result(Outcome.UNKNOWN, "CONTRADICTORY_FIELDS");
        boolean noTrade = frame.tradeCount == 0 && zero(frame.baseVolume) && zero(frame.quoteVolume) &&
            zero(frame.takerBaseVolume) && zero(frame.takerQuoteVolume);
        if (noTrade && frame.priceKind == PriceKind.TRADE)
            return result(Outcome.UNKNOWN, "ZERO_COUNT_WITH_NEW_TRADE_PRICE_KIND");
        if (!noTrade && (frame.tradeCount <= 0 || frame.baseVolume.signum() <= 0 || frame.quoteVolume.signum() <= 0 ||
            frame.priceKind != PriceKind.TRADE || frame.close == null || frame.close.signum() <= 0))
            return result(Outcome.UNKNOWN, "NO_VALID_NEW_TRADE_PRICE");
        if (!c.protectionsProven) return result(Outcome.UNKNOWN, "ORIGINAL_RESPONSIBILITY_PROTECTION");
        if (noTrade) return result(Outcome.NO_TRADE, "PROVEN_ZERO_TRADE_WITHOUT_PRICE_REQUIREMENT");
        int compare = frame.close.compareTo(order.price);
        if ((order.side == Side.BUY && compare > 0) || (order.side == Side.SELL && compare < 0))
            return result(Outcome.PRICE_NOT_MATCHED, "ORIGINAL_LIMIT_CLOSE_PROXY");
        try { return new Decision(Outcome.FILLED, "ORIGINAL_LIMIT_FULL_FILL", fill(order, model, c.businessAtUs)); }
        catch (IllegalArgumentException e) { return result(Outcome.UNKNOWN, "FIXED_FEE_PROTECTION"); }
    }

    public static ActionOrder orderAtBoundary(RelativeOrder order, boolean oldObservationOtherwiseLegal) {
        return switch (order) {
            case UNPROVEN -> ActionOrder.UNKNOWN;
            case CONTROL_FIRST -> ActionOrder.CONTROL_ONLY;
            case OBSERVATION_FIRST, SAME_BOUNDARY -> oldObservationOtherwiseLegal
                ? ActionOrder.OBSERVATION_THEN_CONTROL : ActionOrder.CONTROL_ONLY;
        };
    }
    /** New automatic authority is intentionally absent from observe(); old orders have their own proof. */
    public static boolean newAutomaticAllowed(boolean started, boolean resumedAfterRestart,
                                               boolean running, boolean directionOn) {
        return started && resumedAfterRestart && running && directionOn;
    }
}
