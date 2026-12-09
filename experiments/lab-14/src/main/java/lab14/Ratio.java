package lab14;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Objects;

/** Exact derived quantity. Database representation is a reduced numerator/denominator. */
public record Ratio(BigInteger n, BigInteger d) implements Comparable<Ratio> {
    public static final Ratio ZERO = of(0);
    public static final Ratio ONE = of(1);

    public Ratio {
        Objects.requireNonNull(n, "numerator");
        Objects.requireNonNull(d, "denominator");
        if (d.signum() == 0) throw new IllegalArgumentException("ZERO_DENOMINATOR");
        if (d.signum() < 0) {
            n = n.negate();
            d = d.negate();
        }
        BigInteger gcd = n.gcd(d);
        n = n.divide(gcd);
        d = d.divide(gcd);
    }

    public static Ratio of(long value) {
        return new Ratio(BigInteger.valueOf(value), BigInteger.ONE);
    }

    public static Ratio of(BigInteger numerator, BigInteger denominator) {
        return new Ratio(numerator, denominator);
    }

    /** Accepts a finite original decimal or a persisted exact ratio. No rounding. */
    public static Ratio parse(String text) {
        Objects.requireNonNull(text, "text");
        int slash = text.indexOf('/');
        if (slash >= 0) {
            return of(new BigInteger(text.substring(0, slash)),
                    new BigInteger(text.substring(slash + 1)));
        }
        BigDecimal decimal = new BigDecimal(text);
        if (decimal.scale() < 0) {
            return of(decimal.unscaledValue().multiply(BigInteger.TEN.pow(-decimal.scale())),
                    BigInteger.ONE);
        }
        return of(decimal.unscaledValue(), BigInteger.TEN.pow(decimal.scale()));
    }

    public Ratio add(Ratio other) {
        BigInteger gcd = d.gcd(other.d);
        BigInteger leftMultiplier = other.d.divide(gcd);
        BigInteger rightMultiplier = d.divide(gcd);
        return of(n.multiply(leftMultiplier).add(other.n.multiply(rightMultiplier)),
                d.multiply(leftMultiplier));
    }

    public Ratio subtract(Ratio other) {
        return add(other.negate());
    }

    public Ratio multiply(Ratio other) {
        // Cross cancellation avoids needless intermediate growth without losing precision.
        BigInteger g1 = n.gcd(other.d);
        BigInteger g2 = other.n.gcd(d);
        return of(n.divide(g1).multiply(other.n.divide(g2)),
                d.divide(g2).multiply(other.d.divide(g1)));
    }

    public Ratio divide(Ratio other) {
        if (other.signum() == 0) throw new IllegalArgumentException("DIVISION_BY_ZERO");
        return multiply(of(other.d, other.n));
    }

    public Ratio negate() {
        return of(n.negate(), d);
    }

    public int signum() {
        return n.signum();
    }

    public Ratio max(Ratio other) {
        return compareTo(other) >= 0 ? this : other;
    }

    @Override public int compareTo(Ratio other) {
        return n.multiply(other.d).compareTo(other.n.multiply(d));
    }

    @Override public String toString() {
        return n + "/" + d;
    }
}
