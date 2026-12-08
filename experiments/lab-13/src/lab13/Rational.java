package lab13;

import java.math.*;

/** Exact threshold arithmetic only; this is not a Portfolio profit/price solver. */
public record Rational(BigInteger numerator, BigInteger denominator) implements Comparable<Rational> {
    public static final Rational ZERO=of("0"), ONE=of("1"), HUNDRED=of("100");
    public Rational {
        if(denominator.signum()==0) throw new IllegalArgumentException("Zero denominator");
        if(denominator.signum()<0) { numerator=numerator.negate();denominator=denominator.negate(); }
        BigInteger gcd=numerator.gcd(denominator);
        numerator=numerator.divide(gcd);denominator=denominator.divide(gcd);
    }
    public static Rational of(String text) {
        BigDecimal d=new BigDecimal(text);
        return d.scale()<0?new Rational(d.unscaledValue().multiply(BigInteger.TEN.pow(-d.scale())),BigInteger.ONE):
                new Rational(d.unscaledValue(),BigInteger.TEN.pow(d.scale()));
    }
    public Rational add(Rational x) { return new Rational(numerator.multiply(x.denominator).add(x.numerator.multiply(denominator)),denominator.multiply(x.denominator)); }
    public Rational subtract(Rational x) { return add(x.negate()); }
    public Rational multiply(Rational x) { return new Rational(numerator.multiply(x.numerator),denominator.multiply(x.denominator)); }
    public Rational divide(Rational x) { return new Rational(numerator.multiply(x.denominator),denominator.multiply(x.numerator)); }
    public Rational negate() { return new Rational(numerator.negate(),denominator); }
    public int signum() { return numerator.signum(); }
    public int compareTo(Rational x) { return numerator.multiply(x.denominator).compareTo(x.numerator.multiply(denominator)); }
    public Rational max(Rational x) { return compareTo(x)>=0?this:x; }
    public String toString() { return denominator.equals(BigInteger.ONE)?numerator.toString():numerator+"/"+denominator; }
}
