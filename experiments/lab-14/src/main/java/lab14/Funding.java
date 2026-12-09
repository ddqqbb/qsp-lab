package lab14;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** PF-06/09 computation over existing, trustworthy economic and occupancy projections.
 * Evidence booleans are adapter preconditions, not a replacement for deriving those proofs.
 * No balance, reservation, claim or release is written by these methods.
 */
public final class Funding {
    private Funding() {}

    public enum Target { NEW_INITIALIZATION, ACTIVE_ADDITION }
    public enum Category {
        EXTERNAL, RELEASED_PRINCIPAL, ENDED_PROFIT, LEGACY_SALE, ACTIVE_PROFIT, UNKNOWN
    }
    public enum Action { REDUCE_PRINCIPAL, REDUCE_RETAINED_PROFIT }

    /** remaining is actual unclaimed quantity, not the original nominal source amount.
     * occupied is the already deduplicated PF-10 union mapped to this source.
     * Negative remaining values are preserved as deficits, never turned into new funds.
     */
    public record Source(String id, String asset, Category category, String restrictedRun,
                         BigDecimal remaining, BigDecimal occupied, boolean evidenceComplete) {
        public Source {
            requireText(id); requireText(asset); Objects.requireNonNull(category);
            remaining = decimal(remaining); occupied = nonnegative(occupied);
            if (category == Category.ACTIVE_PROFIT) requireText(restrictedRun);
        }
    }

    /** Complete actual unallocated USDT source projection and independent public resource check.
     * Mapping completeness includes all possibly consuming responsibilities at the same boundary.
     */
    public record Pool(BigDecimal unallocated, BigDecimal available, boolean mappingComplete,
                       List<Source> sources) {
        public Pool {
            unallocated = decimal(unallocated); available = decimal(available);
            sources = List.copyOf(sources);
        }
    }
    public record Claim(String sourceId, BigDecimal amount) {
        public Claim { requireText(sourceId); amount = positive(amount); }
    }
    public record Eligibility(boolean known, BigDecimal available,
                              Map<String, BigDecimal> signedRemainders, String reason) {
        public Eligibility { signedRemainders = Map.copyOf(signedRemainders); }
    }

    /** Same trusted boundary as owned cash; pending is deliberately not a reducible category. */
    public record Cash(BigDecimal principal, BigDecimal profit, BigDecimal pending,
                       BigDecimal principalOccupied, BigDecimal profitOccupied,
                       BigDecimal publicAvailable, boolean mappingComplete) {
        public Cash {
            principal = decimal(principal); profit = decimal(profit); pending = decimal(pending);
            principalOccupied = nonnegative(principalOccupied);
            profitOccupied = nonnegative(profitOccupied);
            publicAvailable = decimal(publicAvailable);
        }
    }

    public static boolean allowed(Category category, Target target) {
        Objects.requireNonNull(category); Objects.requireNonNull(target);
        return switch (category) {
            case EXTERNAL, RELEASED_PRINCIPAL -> true;
            case ENDED_PROFIT, LEGACY_SALE -> target == Target.NEW_INITIALIZATION;
            case ACTIVE_PROFIT, UNKNOWN -> false;
        };
    }

    public static Eligibility eligibility(Target target, Pool pool) {
        Objects.requireNonNull(target); Objects.requireNonNull(pool);
        Map<String, BigDecimal> signed = new LinkedHashMap<>();
        BigDecimal accounted = BigDecimal.ZERO;
        BigDecimal free = BigDecimal.ZERO;
        BigDecimal eligible = BigDecimal.ZERO;
        String failure = pool.mappingComplete() ? null : "UNKNOWN_SOURCE_OCCUPANCY_MAPPING";
        for (Source s : pool.sources()) {
            if (signed.containsKey(s.id())) throw new IllegalArgumentException("DUPLICATE_SOURCE_ID");
            BigDecimal remainder = decimal(s.remaining().subtract(s.occupied()));
            signed.put(s.id(), remainder);
            if (!s.asset().equals("USDT")) continue; // valuation is never a funding source
            accounted = accounted.add(s.remaining());
            free = free.add(remainder.max(BigDecimal.ZERO));
            if (!s.evidenceComplete() || s.category() == Category.UNKNOWN)
                failure = "UNKNOWN_SOURCE_EVIDENCE";
            if (remainder.signum() < 0) failure = "SOURCE_DEFICIT";
            if (allowed(s.category(), target)) eligible = eligible.add(remainder.max(BigDecimal.ZERO));
        }
        if (accounted.compareTo(pool.unallocated()) != 0) failure = "SOURCE_ASSET_MISMATCH";
        // Under a complete mapping every free source must fit the public resource projection.
        // Merely min(eligible, publicAvailable) would conceal contradictory/missing mapping.
        if (free.compareTo(pool.available()) > 0) failure = "PUBLIC_SOURCE_RESOURCE_MISMATCH";
        if (failure != null) return new Eligibility(false, null, signed, failure);
        return new Eligibility(true, decimal(eligible), signed, "PROVEN");
    }

    /** Deterministic selection only after eligibility is proved; never shrinks the request. */
    public static List<Claim> add(Target target, BigDecimal amount, Pool pool) {
        amount = positive(amount);
        Eligibility eligible = eligibility(target, pool);
        if (!eligible.known()) throw new IllegalArgumentException(eligible.reason());
        if (eligible.available().compareTo(amount) < 0)
            throw new IllegalArgumentException("INSUFFICIENT_ELIGIBLE_SOURCE");
        BigDecimal left = amount;
        List<Claim> claims = new ArrayList<>();
        for (Source source : pool.sources().stream().sorted(Comparator.comparing(Source::id)).toList()) {
            if (!source.asset().equals("USDT") || !allowed(source.category(), target)) continue;
            BigDecimal part = eligible.signedRemainders().get(source.id()).max(BigDecimal.ZERO).min(left);
            if (part.signum() > 0) {
                claims.add(new Claim(source.id(), part));
                left = left.subtract(part);
            }
            if (left.signum() == 0) break;
        }
        if (left.signum() != 0) throw new IllegalStateException("INCOMPLETE_ALLOCATION");
        return List.copyOf(claims);
    }

    /** Release identity is the original authorization operation; retained-profit releases must
     * additionally keep the original run restriction. This returns only the proven category.
     */
    public static Category reduce(Action action, BigDecimal amount, Cash cash) {
        Objects.requireNonNull(action); Objects.requireNonNull(cash); amount = positive(amount);
        if (!cash.mappingComplete()) throw new IllegalArgumentException("UNKNOWN_CASH_MAPPING");
        BigDecimal selected = action == Action.REDUCE_PRINCIPAL
                ? cash.principal().subtract(cash.principalOccupied())
                : cash.profit().subtract(cash.profitOccupied());
        if (selected.compareTo(amount) < 0) throw new IllegalArgumentException("INSUFFICIENT_SELECTED_CASH");
        if (cash.publicAvailable().compareTo(amount) < 0)
            throw new IllegalArgumentException("INSUFFICIENT_PUBLIC_RESOURCE");
        return action == Action.REDUCE_PRINCIPAL ? Category.RELEASED_PRINCIPAL : Category.ACTIVE_PROFIT;
    }

    public static BigDecimal decimal(BigDecimal value) {
        return Objects.requireNonNull(value).stripTrailingZeros();
    }
    private static BigDecimal positive(BigDecimal value) {
        value = decimal(value);
        if (value.signum() <= 0) throw new IllegalArgumentException("AMOUNT_MUST_BE_POSITIVE");
        return value;
    }
    private static BigDecimal nonnegative(BigDecimal value) {
        value = decimal(value);
        if (value.signum() < 0) throw new IllegalArgumentException("NEGATIVE_OCCUPANCY");
        return value;
    }
    private static void requireText(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("MISSING_IDENTITY");
    }
}
