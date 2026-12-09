package lab14;

import java.util.Objects;

/** PF-17/18 funding calculation; the caller supplies trusted actual equity/evidence. */
public final class Nav {
    private Nav() {}

    /** nav at legal zero size is the retained positive continuation anchor, not current 0/0. */
    public record State(Ratio units, Ratio nav, Ratio high, Ratio maxDrawdown,
                        boolean zeroAnchor, boolean riskLatched) {
        public State {
            Objects.requireNonNull(units, "units");
            Objects.requireNonNull(nav, "nav");
            Objects.requireNonNull(high, "high");
            Objects.requireNonNull(maxDrawdown, "maxDrawdown");
            require(units.signum() >= 0, "NEGATIVE_UNITS");
            require(high.signum() > 0, "NON_POSITIVE_HIGH");
            require(maxDrawdown.signum() >= 0, "NEGATIVE_MAX_DRAWDOWN");
            require(nav.compareTo(high) <= 0, "NAV_ABOVE_RECORDED_HIGH");
            require((units.signum() == 0) == zeroAnchor, "INVALID_ZERO_ANCHOR");
            require(!zeroAnchor || nav.signum() > 0, "NON_POSITIVE_ZERO_ANCHOR");
        }
    }

    public static State initial(Ratio amount) {
        require(amount.signum() > 0, "INITIAL_EQUITY_NOT_POSITIVE");
        return new State(amount, Ratio.ONE, Ratio.ONE, Ratio.ZERO, false, false);
    }

    /**
     * First observes the real pre-flow economic boundary, then applies only the neutral flow.
     * anchorEvidence includes the trusted asset/valuation, order, impact and chronological basis.
     * noNonCashAssetsOrResponsibilities proves base quantity, liabilities and relevant unsettled
     * orders/fees/other responsibility are all zero. Cash is checked through equity separately.
     * This pure function does not establish those proofs or perform risk recovery.
     */
    public static State flow(State before, Ratio realEquityBefore, Ratio signedFlow,
                             boolean anchorEvidence, boolean noNonCashAssetsOrResponsibilities,
                             Ratio drawdownLimit) {
        Objects.requireNonNull(before, "before");
        Objects.requireNonNull(realEquityBefore, "realEquityBefore");
        Objects.requireNonNull(signedFlow, "signedFlow");
        require(anchorEvidence, "MISSING_FLOW_ANCHOR_EVIDENCE");
        require(signedFlow.signum() != 0, "ZERO_FLOW");
        require(drawdownLimit.signum() > 0 && drawdownLimit.compareTo(Ratio.ONE) <= 0,
                "INVALID_DRAWDOWN_LIMIT");

        if (before.zeroAnchor()) {
            require(realEquityBefore.signum() == 0 && noNonCashAssetsOrResponsibilities,
                    "ZERO_SIZE_NOT_PROVEN_CLEAR");
            require(signedFlow.signum() > 0, "ZERO_SIZE_REQUIRES_POSITIVE_FLOW");
            Ratio dd = drawdown(before.nav(), before.high());
            return new State(signedFlow.divide(before.nav()), before.nav(), before.high(),
                    before.maxDrawdown().max(dd), false,
                    before.riskLatched() || dd.compareTo(drawdownLimit) >= 0);
        }

        require(realEquityBefore.signum() > 0, "NON_POSITIVE_FLOW_ANCHOR");
        Ratio actualNavBefore = realEquityBefore.divide(before.units());
        Ratio high = before.high().max(actualNavBefore);
        Ratio dd = drawdown(actualNavBefore, high);
        Ratio unitsAfter = before.units().add(signedFlow.divide(actualNavBefore));
        Ratio equityAfter = realEquityBefore.add(signedFlow);
        require(unitsAfter.signum() >= 0 && equityAfter.signum() >= 0, "OVERDRAW_NAV_UNITS");
        boolean zero = unitsAfter.signum() == 0;
        if (zero) {
            require(signedFlow.signum() < 0 && equityAfter.signum() == 0
                            && noNonCashAssetsOrResponsibilities,
                    "ZERO_SIZE_NOT_PROVEN_CLEAR");
        }
        return new State(unitsAfter, actualNavBefore, high, before.maxDrawdown().max(dd), zero,
                before.riskLatched() || dd.compareTo(drawdownLimit) >= 0);
    }

    public static Ratio drawdown(Ratio nav, Ratio high) {
        require(high.signum() > 0, "NON_POSITIVE_HIGH");
        return high.subtract(nav).divide(high).max(Ratio.ZERO);
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalArgumentException(reason);
    }
}
