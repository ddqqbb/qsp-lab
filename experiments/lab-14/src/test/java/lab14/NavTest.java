package lab14;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.*;

class NavTest {
    private static Ratio r(String value) { return Ratio.parse(value); }
    private static final Ratio LIMIT = r("0.2");

    @Test void exactRatiosRoundTripAndDoNotRoundRepeatingValues() {
        assertEquals("4/5", r("0.80000").toString());
        assertEquals("4/5", Ratio.of(BigInteger.valueOf(-8), BigInteger.valueOf(-10)).toString());
        assertEquals("0/1", r("0.000").toString());
        assertEquals(r("1000"), r("1E+3"));
        assertEquals(r("1/3"), r("1").divide(r("3")));
        assertEquals(r("1"), r("1/3").multiply(r("3")));
        assertEquals(r("1/6"), r("1/2").subtract(r("1/3")));
        assertEquals(r("4/5"), r(r("4/5").toString()));
        assertThrows(IllegalArgumentException.class, () -> r("1/0"));
        assertThrows(IllegalArgumentException.class, () -> r("1").divide(Ratio.ZERO));
    }

    @Test void actualPreFlowObservationControlsNeutralFlowAndLatchesAtExactThreshold() {
        Nav.State original = Nav.initial(r("10000"));
        Nav.State added = Nav.flow(original, r("8000"), r("4000"), true, false, LIMIT);
        assertEquals(r("15000"), added.units());
        assertEquals(r("4/5"), added.nav());
        assertEquals(r("1"), added.high());
        assertEquals(r("1/5"), added.maxDrawdown());
        assertTrue(added.riskLatched());
        Nav.State reduced = Nav.flow(added, r("12000"), r("-4000"), true, false, LIMIT);
        assertEquals(r("10000"), reduced.units());
        assertEquals(added.nav(), reduced.nav());
        assertEquals(added.maxDrawdown(), reduced.maxDrawdown());
        assertTrue(reduced.riskLatched());
    }

    @Test void feeBeforeFundingCannotBeReplacedByOldDisplayedNav() {
        Nav.State after = Nav.flow(Nav.initial(r("100")), r("99"), r("10"),
                true, false, LIMIT);
        assertEquals(r("10900/99"), after.units());
        assertEquals(r("99/100"), after.nav());
        assertEquals(r("1/100"), after.maxDrawdown());
        assertNotEquals(r("110"), after.units());
    }

    @Test void actualPreFlowGainUpdatesHighButFundingDoesNotCreateAnotherPeak() {
        Nav.State after = Nav.flow(Nav.initial(r("1000")), r("1200"), r("600"),
                true, false, LIMIT);
        assertEquals(r("1500"), after.units());
        assertEquals(r("6/5"), after.nav());
        assertEquals(r("6/5"), after.high());
        assertEquals(Ratio.ZERO, after.maxDrawdown());
    }

    @Test void legalZeroSizeContinuesOldAnchorAndPreservesRisk() {
        Nav.State before = new Nav.State(r("10000"), r("4/5"), r("1"), r("1/5"),
                false, true);
        Nav.State empty = Nav.flow(before, r("8000"), r("-8000"), true, true, LIMIT);
        assertEquals(Ratio.ZERO, empty.units());
        assertEquals(r("4/5"), empty.nav());
        assertTrue(empty.zeroAnchor());
        assertTrue(empty.riskLatched());
        Nav.State resumed = Nav.flow(empty, Ratio.ZERO, r("4000"), true, true, LIMIT);
        assertEquals(r("5000"), resumed.units());
        assertEquals(r("4/5"), resumed.nav());
        assertEquals(Ratio.ONE, resumed.high());
        assertEquals(r("1/5"), resumed.maxDrawdown());
        assertFalse(resumed.zeroAnchor());
        assertTrue(resumed.riskLatched());
        fails("ZERO_SIZE_NOT_PROVEN_CLEAR", () -> Nav.flow(empty, Ratio.ZERO, r("4000"),
                true, false, LIMIT));
        fails("ZERO_SIZE_NOT_PROVEN_CLEAR", () -> Nav.flow(empty, r("1"), r("4000"),
                true, true, LIMIT));
        fails("ZERO_SIZE_REQUIRES_POSITIVE_FLOW", () -> Nav.flow(empty, Ratio.ZERO, r("-1"),
                true, true, LIMIT));
    }

    @Test void zeroEquityTailAndMissingAnchorsCannotBeCapitalizedAway() {
        Nav.State before = Nav.initial(r("100"));
        fails("NON_POSITIVE_FLOW_ANCHOR", () -> Nav.flow(before, Ratio.ZERO, r("100"),
                true, true, LIMIT));
        fails("NON_POSITIVE_FLOW_ANCHOR", () -> Nav.flow(before, r("-20"), r("100"),
                true, true, LIMIT));
        assertEquals(r("6/5"), Nav.drawdown(r("-1/5"), Ratio.ONE));
        fails("MISSING_FLOW_ANCHOR_EVIDENCE", () -> Nav.flow(before, r("100"), r("10"),
                false, true, LIMIT));
        fails("ZERO_SIZE_NOT_PROVEN_CLEAR", () -> Nav.flow(before, r("100"), r("-100"),
                true, false, LIMIT));
        fails("OVERDRAW_NAV_UNITS", () -> Nav.flow(before, r("100"), r("-101"),
                true, true, LIMIT));
    }

    @Test void recoveredPriceAndFundingNeverClearExistingLatchOrMaximumDrawdown() {
        Nav.State latched = new Nav.State(r("100"), r("4/5"), Ratio.ONE, r("1/5"),
                false, true);
        Nav.State after = Nav.flow(latched, r("120"), r("12"), true, false, LIMIT);
        assertEquals(r("110"), after.units());
        assertEquals(r("6/5"), after.high());
        assertEquals(r("1/5"), after.maxDrawdown());
        assertTrue(after.riskLatched());
    }

    private static void fails(String reason, org.junit.jupiter.api.function.Executable action) {
        assertEquals(reason, assertThrows(IllegalArgumentException.class, action).getMessage());
    }
}
