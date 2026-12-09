package lab14;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static lab14.Funding.*;
import static org.junit.jupiter.api.Assertions.*;

class FundingTest {
    private static BigDecimal n(String s) { return new BigDecimal(s); }
    private static Source source(String id, Category category, String amount, String occupied) {
        return new Source(id, "USDT", category,
                category == Category.ACTIVE_PROFIT ? "original-active-run" : null,
                n(amount), n(occupied), true);
    }
    private static void amount(String expected, BigDecimal actual) {
        assertEquals(0, n(expected).compareTo(actual));
    }

    @Test void originalMixedSourcesKeepInitializationAndActiveQualificationsSeparate() {
        var pool = new Pool(n("5500"), n("5500"), true, List.of(
                source("external", Category.EXTERNAL, "3000", "0"),
                source("principal-release", Category.RELEASED_PRINCIPAL, "1000", "0"),
                source("ended-profit", Category.ENDED_PROFIT, "500", "0"),
                source("legacy-sale", Category.LEGACY_SALE, "800", "0"),
                source("active-profit", Category.ACTIVE_PROFIT, "200", "0")));
        amount("4000", eligibility(Target.ACTIVE_ADDITION, pool).available());
        amount("5300", eligibility(Target.NEW_INITIALIZATION, pool).available());
        assertThrows(IllegalArgumentException.class, () -> add(Target.ACTIVE_ADDITION, n("4000.01"), pool));
        assertThrows(IllegalArgumentException.class, () -> add(Target.NEW_INITIALIZATION, n("5300.01"), pool));
        amount("5300", add(Target.NEW_INITIALIZATION, n("5300"), pool).stream()
                .map(Claim::amount).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    @Test void originalSourcesSupportPartialClaimsAndOneOperationCanClaimSeveralSources() {
        var pool = new Pool(n("1000"), n("1000"), true, List.of(
                source("b", Category.RELEASED_PRINCIPAL, "600", "0"),
                source("a", Category.EXTERNAL, "400", "0")));
        assertEquals(List.of(new Claim("a", n("400")), new Claim("b", n("350"))),
                add(Target.ACTIVE_ADDITION, n("750"), pool));
        // Trusted post-commit remaining source rows: no new wallet or replenishment of original amount.
        var after = new Pool(n("250"), n("250"), true, List.of(
                source("a", Category.EXTERNAL, "0", "0"),
                source("b", Category.RELEASED_PRINCIPAL, "250", "0")));
        assertEquals(List.of(new Claim("b", n("125"))), add(Target.ACTIVE_ADDITION, n("125"), after));
        assertThrows(IllegalArgumentException.class, () -> add(Target.ACTIVE_ADDITION, n("251"), after));
    }

    @Test void balanceMinimumCannotReplaceSourceResponsibilityMapping() {
        var mixed = List.of(source("eligible", Category.EXTERNAL, "100", "0"),
                source("restricted", Category.ACTIVE_PROFIT, "100", "0"));
        // Both scalar upper bounds admit 100; the 100 obligation might consume eligible cash.
        var ambiguous = new Pool(n("200"), n("100"), false, mixed);
        assertFalse(eligibility(Target.ACTIVE_ADDITION, ambiguous).known());
        assertNull(eligibility(Target.ACTIVE_ADDITION, ambiguous).available());
        assertThrows(IllegalArgumentException.class, () -> add(Target.ACTIVE_ADDITION, n("100"), ambiguous));
        var mapped = new Pool(n("200"), n("100"), true, List.of(
                source("eligible", Category.EXTERNAL, "100", "80"),
                source("restricted", Category.ACTIVE_PROFIT, "100", "20")));
        amount("20", eligibility(Target.ACTIVE_ADDITION, mapped).available());
        assertThrows(IllegalArgumentException.class, () -> add(Target.ACTIVE_ADDITION, n("21"), mapped));
        // A falsely asserted completeness flag alone cannot hide inconsistent arithmetic.
        assertFalse(eligibility(Target.ACTIVE_ADDITION, new Pool(n("200"), n("100"), true, mixed)).known());
    }

    @Test void classificationAndSignedShortfallsNeverBorrowOtherProfitOrPendingCash() {
        var cash = new Cash(n("600"), n("100"), n("50"), n("200"), n("30"), n("800"), true);
        assertEquals(Category.RELEASED_PRINCIPAL, reduce(Action.REDUCE_PRINCIPAL, n("400"), cash));
        assertEquals(Category.ACTIVE_PROFIT, reduce(Action.REDUCE_RETAINED_PROFIT, n("70"), cash));
        assertThrows(IllegalArgumentException.class, () -> reduce(Action.REDUCE_PRINCIPAL, n("401"), cash));
        assertThrows(IllegalArgumentException.class, () -> reduce(Action.REDUCE_RETAINED_PROFIT, n("71"), cash));
        var sourceDeficit = new Pool(n("90"), n("90"), true, List.of(
                source("corrected-source", Category.EXTERNAL, "-10", "0"),
                source("retained", Category.ACTIVE_PROFIT, "100", "0")));
        var result = eligibility(Target.ACTIVE_ADDITION, sourceDeficit);
        assertFalse(result.known());
        amount("-10", result.signedRemainders().get("corrected-source"));
        var cashDeficit = new Cash(n("-10"), n("100"), n("50"), n("0"), n("0"), n("140"), true);
        assertThrows(IllegalArgumentException.class, () -> reduce(Action.REDUCE_PRINCIPAL, n("1"), cashDeficit));
    }

    @Test void unknownSourcesNonUsdtAndActiveProfitAreNotInventedAsFreshExternalFunds() {
        var restricted = new Pool(n("200"), n("200"), true,
                List.of(source("profit-release", Category.ACTIVE_PROFIT, "200", "0")));
        amount("0", eligibility(Target.NEW_INITIALIZATION, restricted).available());
        amount("0", eligibility(Target.ACTIVE_ADDITION, restricted).available());
        var nonUsdt = new Pool(n("0"), n("0"), true, List.of(
                new Source("base", "BTC", Category.EXTERNAL, null, n("1"), n("0"), true)));
        amount("0", eligibility(Target.NEW_INITIALIZATION, nonUsdt).available());
        var unknown = new Pool(n("200"), n("200"), true,
                List.of(source("unverified-return", Category.UNKNOWN, "200", "0")));
        assertFalse(eligibility(Target.NEW_INITIALIZATION, unknown).known());
        assertThrows(IllegalArgumentException.class, () -> add(Target.NEW_INITIALIZATION, n("1"), unknown));
        var duplicate = new Pool(n("400"), n("400"), true,
                List.of(source("same-root", Category.EXTERNAL, "200", "0"),
                        source("same-root", Category.EXTERNAL, "200", "0")));
        assertThrows(IllegalArgumentException.class, () -> eligibility(Target.ACTIVE_ADDITION, duplicate));
    }
}
