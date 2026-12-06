import java.math.*;
import java.util.*;

/** Pure synthetic PF-29 probe. No source/account/production capability is represented. */
public final class ExactExit {
    static final ThreadLocal<Meter> ACTIVE = new ThreadLocal<>();
    public record Q(BigInteger n, BigInteger d) implements Comparable<Q> {
        public Q {
            seen(n, d);
            if (d.signum() == 0) throw new ArithmeticException("zero denominator");
            if (d.signum() < 0) { n = n.negate(); d = d.negate(); }
            BigInteger g = n.gcd(d); n = n.divide(g); d = d.divide(g);
        }
        public static Q of(long v) { return of(BigInteger.valueOf(v)); }
        public static Q of(BigInteger v) { return new Q(v, BigInteger.ONE); }
        public static Q parse(String s) {
            // Bounded fixture grammar: no scientific exponent can allocate an unbounded TEN.pow.
            if (s.length() > 4096 || !s.matches("[+-]?[0-9]+(?:/[+-]?[0-9]+|\\.[0-9]+)?"))
                throw new IllegalArgumentException("bounded plain decimal or rational required");
            String[] p = s.split("/");
            if (p.length == 2) return new Q(new BigInteger(p[0]), new BigInteger(p[1]));
            BigDecimal x = new BigDecimal(s);
            return x.scale() >= 0 ? new Q(x.unscaledValue(), BigInteger.TEN.pow(x.scale()))
                    : of(x.unscaledValue().multiply(BigInteger.TEN.pow(-x.scale())));
        }
        static BigInteger product(BigInteger a, BigInteger b) {
            Meter m = ACTIVE.get();
            if (m != null && a.signum() != 0 && b.signum() != 0 && a.abs().bitLength() + b.abs().bitLength() - 1 > m.bitLimit)
                throw new Limit("INTEGER_LENGTH");
            BigInteger r = a.multiply(b); seen(r); return r;
        }
        public Q add(Q b) { return new Q(product(n,b.d).add(product(b.n,d)),product(d,b.d)); }
        public Q sub(Q b) { return add(b.neg()); }
        public Q neg() { return new Q(n.negate(),d); }
        public Q mul(Q b) { return new Q(product(n,b.n),product(d,b.d)); }
        public Q div(Q b) { return new Q(product(n,b.d),product(d,b.n)); }
        public int sign() { return n.signum(); }
        public int compareTo(Q b) { return product(n,b.d).compareTo(product(b.n,d)); }
        public BigInteger floor() {
            seen(n,d); BigInteger[] r=n.divideAndRemainder(d);
            return n.signum()<0 && r[1].signum()!=0 ? r[0].subtract(BigInteger.ONE) : r[0];
        }
        public BigInteger ceil() { return neg().floor().negate(); }
        public String toString() { return d.equals(BigInteger.ONE) ? n.toString() : n+"/"+d; }
    }
    static final Q ZERO=Q.of(0), ONE=Q.of(1);
    static void seen(BigInteger... integers) {
        Meter m=ACTIVE.get(); if(m==null)return;
        if(++m.arithmetic>m.arithmeticLimit)throw new Limit("ARITHMETIC_LIMIT");
        for(BigInteger x:integers){int b=x.abs().bitLength();m.maxBits=Math.max(m.maxBits,b);if(b>m.bitLimit)throw new Limit("INTEGER_LENGTH");}
        if((m.arithmetic&255)==0 && System.nanoTime()-m.deadline>=0)throw new Limit("DEADLINE");
    }
    static class Limit extends RuntimeException { Limit(String s){super(s);} }
    public static final class Meter {
        final long limit,arithmeticLimit,deadline; final int bitLimit;
        long work,arithmetic,scenarioValues,termValues,proofs,domainChecks,visited,alignedProofs,affineProofs;
        int maxBits; BigInteger excluded=BigInteger.ZERO;
        public Meter(long limit,int bits,long nanos){this.limit=limit;bitLimit=bits;deadline=System.nanoTime()+nanos;arithmeticLimit=10_000_000;}
        void charge(String kind){
            if(System.nanoTime()-deadline>=0)throw new Limit("DEADLINE");
            if(work>=limit)throw new Limit("WORK_LIMIT");
            work++;
            switch(kind){case "scenario"->scenarioValues++;case "term"->termValues++;case "proof"->proofs++;default->domainChecks++;}
        }
    }
    public record Term(Q a,Q b,Q h) {
        Q value(Q p,Meter m){m.charge("term");Q x=a.mul(p).add(b);return h.sign()==0?x:h.mul(Q.of(x.div(h).ceil()));}
    }
    public record Piece(BigInteger lo,BigInteger hi,List<Term> terms) { // null means unknown, not zero fee
        Q fee(Q p,Meter m){Q f=ZERO;for(Term t:terms)f=f.add(t.value(p,m));return f;}
        boolean nondecreasing(Meter m){
            if(terms==null)return false;
            for(Term t:terms){m.charge("proof");if(t.a.sign()<0)return false;}
            return true;
        }
    }
    public record Scenario(List<Piece> pieces) {
        Piece at(BigInteger k,BigInteger domainHi,Meter m){
            for(Piece p:pieces){m.charge("domain");if(k.compareTo(p.lo)<0)return new Piece(k,p.lo.subtract(BigInteger.ONE).min(domainHi),null);
                if(k.compareTo(p.hi)<=0)return p;}
            return new Piece(k,domainHi,null);
        }
    }
    public record Model(String id,String kind,Q origin,Q tick,Q lower,boolean lowerClosed,Q upper,boolean upperClosed,
                        Q quantity,Q cost,Q target,Q w,Q staticMin,Q staticMax,List<Scenario> fees) {
        Q price(BigInteger k){return origin.add(tick.mul(Q.of(k)));}
        BigInteger ceilGrid(Q p){return p.sub(origin).div(tick).ceil();}
        BigInteger floorGrid(Q p){return p.sub(origin).div(tick).floor();}
    }
    public enum Mode { SCAN,JUMP,STRUCTURED }
    public record Result(String status,Q price,String reason,Meter meter) {}
    record Domain(BigInteger lo,BigInteger hi) {}
    record Ineq(Q coefficient,Q rhs) {} // coefficient*k >= rhs, in tick INDEX space
    static Q max(Q a,Q b){return a.compareTo(b)>=0?a:b;}
    static Q min(Q a,Q b){return a.compareTo(b)<=0?a:b;}

    static Domain domain(Model b,Meter m){
        m.charge("domain");
        if(b.tick.sign()<=0||b.quantity.sign()<=0||b.cost.sign()<=0)throw new IllegalArgumentException("invalid basis");
        if(b.kind.equals("PROFIT") && b.target.sign()<=0)throw new IllegalArgumentException("invalid profit target");
        if(!b.kind.equals("PROFIT")&&!b.kind.equals("STOP"))throw new IllegalArgumentException("invalid purpose");
        if(b.kind.equals("STOP")&&(b.w==null||b.w.sign()<=0||b.target.sign()>=0||b.target.neg().compareTo(b.cost)>=0))
            throw new IllegalArgumentException("invalid stop basis");
        if(b.upper==null)throw new Limit("UNPROVEN_DOMAIN"); // no invented finite cap
        BigInteger lo=b.lowerClosed?b.ceilGrid(b.lower):b.floorGrid(b.lower).add(BigInteger.ONE);
        lo=lo.max(b.floorGrid(ZERO).add(BigInteger.ONE));
        BigInteger hi=b.upperClosed?b.floorGrid(b.upper):b.ceilGrid(b.upper).subtract(BigInteger.ONE);
        if(b.kind.equals("STOP"))hi=hi.min(b.ceilGrid(b.w).subtract(BigInteger.ONE));
        else{
            if(b.staticMin!=null)lo=lo.max(b.ceilGrid(b.staticMin));
            if(b.staticMax!=null)hi=hi.min(b.floorGrid(b.staticMax));
        }
        return new Domain(lo,hi);
    }
    // Validates all relevant piece boundaries, nonnegative term domains and complete coverage.
    // Every term/end point and piece is charged; this is not hidden preprocessing.
    static boolean validate(Model b,Domain d,Meter m){
        if(b.fees.isEmpty())return false;
        boolean full=true;
        for(Scenario s:b.fees){
            m.charge("domain");BigInteger previous=null,cursor=d.lo;
            for(Piece p:s.pieces){
                m.charge("domain");seen(p.lo,p.hi);
                if(p.lo.compareTo(p.hi)>0||previous!=null&&p.lo.compareTo(previous)<=0)throw new IllegalArgumentException("overlapping/unsorted pieces");
                previous=p.hi;
                BigInteger l=p.lo.max(d.lo),r=p.hi.min(d.hi);if(l.compareTo(r)>0)continue;
                if(l.compareTo(cursor)>0)full=false;
                cursor=r.add(BigInteger.ONE);
                if(p.terms==null){full=false;continue;}
                if(p.terms.isEmpty())throw new IllegalArgumentException("empty terms are not fee evidence");
                for(Term t:p.terms){
                    m.charge("proof");seen(t.a.n,t.a.d,t.b.n,t.b.d,t.h.n,t.h.d);
                    if(t.h.sign()<0||t.a.mul(b.price(l)).add(t.b).sign()<0||t.a.mul(b.price(r)).add(t.b).sign()<0)
                        throw new IllegalArgumentException("unproved nonnegative fee");
                }
            }
            if(cursor.compareTo(d.hi)<=0)full=false;
        }
        return full;
    }
    static Ineq linearize(Model b,Piece p,Meter m){
        if(p.terms==null)return null;
        Q a=ZERO,c=ZERO;Term ceil=null;
        for(Term t:p.terms){
            m.charge("proof");
            if(t.h.sign()==0){a=a.add(t.a);c=c.add(t.b);}
            else {if(ceil!=null)return null;ceil=t;}
        }
        Q net=b.quantity.sub(a),z=b.cost.add(b.target).add(c);
        if(ceil==null){m.affineProofs++;return new Ineq(net.mul(b.tick),z.sub(net.mul(b.origin)));}
        Q step=net.mul(b.tick).div(ceil.h);
        if(!step.d.equals(BigInteger.ONE))return null;
        // ceil(e+v*k) <= integerStep*k+floor(d), exact for positive/zero/negative integerStep.
        Q d=net.mul(b.origin).sub(z).div(ceil.h);
        Q e=ceil.a.mul(b.origin).add(ceil.b).div(ceil.h);
        m.alignedProofs++;
        return new Ineq(step.sub(ceil.a.mul(b.tick).div(ceil.h)),e.sub(Q.of(d.floor())));
    }
    static Result finish(Model b,BigInteger k,Meter m){
        Q p=b.price(k);
        Domain domain=domain(b,m);
        if(k.compareTo(domain.lo)<0||k.compareTo(domain.hi)>0)throw new AssertionError("candidate outside domain");
        // Independent final full-scenario recomputation is charged too.
        for(Scenario s:b.fees){Piece piece=s.at(k,k,m);m.charge("scenario");
            if(piece.terms==null)return new Result("UNKNOWN",null,"FINAL_COVERAGE",m);
            if(b.quantity.mul(p).sub(b.cost).sub(piece.fee(p,m)).compareTo(b.target)<0)
                throw new AssertionError("unverified candidate");
        }
        m.charge("domain");
        if(b.kind.equals("STOP")&&((b.staticMin!=null&&p.compareTo(b.staticMin)<0)||(b.staticMax!=null&&p.compareTo(b.staticMax)>0)))
            return new Result("STATIC_REJECT",p,"STOP_MINIMUM_NOT_MOVED",m);
        return new Result("FOUND",p,"PREFIX_PROVEN",m);
    }
    public static Result solve(Model b,Mode mode,Meter m){
        ACTIVE.set(m);
        try{
            Domain d=domain(b,m);if(d.lo.compareTo(d.hi)>0)return new Result("NO_SOLUTION",null,"EMPTY_DOMAIN",m);
            if(b.fees.isEmpty())return new Result("UNKNOWN",null,"EMPTY_COVERAGE",m);
            boolean nonnegative=validate(b,d,m);
            BigInteger k=d.lo;
            if(nonnegative){m.charge("proof");k=k.max(b.ceilGrid(b.cost.add(b.target).div(b.quantity))).min(d.hi.add(BigInteger.ONE));m.excluded=k.subtract(d.lo);}
            while(k.compareTo(d.hi)<=0){
                m.visited++;Q p=b.price(k);List<Piece> pieces=new ArrayList<>();BigInteger end=d.hi;
                for(Scenario s:b.fees){Piece piece=s.at(k,d.hi,m);pieces.add(piece);end=end.min(piece.hi);}
                if(mode==Mode.STRUCTURED){
                    List<Ineq> inequalities=new ArrayList<>();boolean eligible=true;
                    for(Piece piece:pieces){Ineq ineq=linearize(b,piece,m);if(ineq==null){eligible=false;break;}inequalities.add(ineq);}
                    if(eligible){
                        BigInteger l=k,r=end;
                        for(Ineq v:inequalities){m.charge("proof");int sign=v.coefficient.sign();
                            if(sign>0)l=l.max(v.rhs.div(v.coefficient).ceil());
                            else if(sign<0)r=r.min(v.rhs.div(v.coefficient).floor());
                            else if(v.rhs.sign()>0)r=l.subtract(BigInteger.ONE);
                        }
                        if(l.compareTo(r)<=0){m.excluded=m.excluded.add(l.subtract(k));return finish(b,l,m);}
                        BigInteger next=end.add(BigInteger.ONE);m.excluded=m.excluded.add(next.subtract(k));k=next;continue;
                    }
                }
                boolean unknown=false,failed=false;BigInteger next=k.add(BigInteger.ONE);
                for(Piece piece:pieces){
                    m.charge("scenario");if(piece.terms==null){unknown=true;continue;}
                    Q fee=piece.fee(p,m);
                    if(b.quantity.mul(p).sub(b.cost).sub(fee).compareTo(b.target)<0){
                        failed=true;
                        if(mode!=Mode.SCAN && piece.nondecreasing(m)){
                            // f(i)>=f(k) on this certified piece; discard only ticks strictly below the bound.
                            m.charge("proof");
                            BigInteger jump=b.ceilGrid(b.cost.add(b.target).add(fee).div(b.quantity));
                            next=next.max(jump.min(piece.hi.add(BigInteger.ONE)).min(d.hi.add(BigInteger.ONE)));
                        }
                    }
                }
                if(!failed){if(unknown)return new Result("UNKNOWN",null,"UNKNOWN_PREFIX",m);return finish(b,k,m);}
                m.excluded=m.excluded.add(next.subtract(k));k=next;
            }
            return new Result("NO_SOLUTION",null,"FINITE_DOMAIN_PROVEN",m);
        }catch(Limit e){return new Result(e.getMessage().equals("UNPROVEN_DOMAIN")?"UNKNOWN":"RESOURCE_LIMIT",null,e.getMessage(),m);}
        catch(IllegalArgumentException|ArithmeticException e){return new Result("UNKNOWN",null,e.getMessage(),m);}
        finally{ACTIVE.remove();}
    }
    public static Model parse(String[] x){
        if(x.length<15||Arrays.stream(x).mapToInt(String::length).sum()>65536)
            throw new IllegalArgumentException("bounded fixture row required");
        List<Scenario> scenarios=new ArrayList<>();
        if(!x[14].equals("EMPTY"))for(String scenario:x[14].split("\\|")){
            List<Piece> pieces=new ArrayList<>();
            for(String piece:scenario.split(";")){
                String[] v=piece.split("~");List<Term> terms=null;
                if(!v[2].equals("?")){terms=new ArrayList<>();for(String term:v[2].split("&")){String[] t=term.split(",");terms.add(new Term(Q.parse(t[0]),Q.parse(t[1]),Q.parse(t[2])));}terms=List.copyOf(terms);}
                Q lo=Q.parse(v[0]),hi=Q.parse(v[1]);
                if(!lo.d.equals(BigInteger.ONE)||!hi.d.equals(BigInteger.ONE))throw new IllegalArgumentException("integer piece index required");
                pieces.add(new Piece(lo.n,hi.n,terms));
            }
            scenarios.add(new Scenario(List.copyOf(pieces)));
        }
        return new Model(x[0],x[1],Q.parse(x[2]),Q.parse(x[3]),Q.parse(x[4]),x[5].equals("1"),optional(x[6]),x[7].equals("1"),
                Q.parse(x[8]),Q.parse(x[9]),Q.parse(x[10]),optional(x[11]),optional(x[12]),optional(x[13]),List.copyOf(scenarios));
    }
    static Q optional(String s){return s.equals("-")?null:Q.parse(s);}
    public static boolean quotePass(Model b,Q p,Meter m){
        ACTIVE.set(m);
        try{
            m.charge("domain");Q index=p.sub(b.origin).div(b.tick);
            if(!index.d.equals(BigInteger.ONE)||p.sign()<=0)return false;
            Domain d=domain(b,m);if(index.n.compareTo(d.lo)<0||index.n.compareTo(d.hi)>0)return false;
            if(b.fees.isEmpty())return false;
            for(Scenario s:b.fees){Piece piece=s.at(index.n,index.n,m);m.charge("scenario");
                if(piece.terms==null||b.quantity.mul(p).sub(b.cost).sub(piece.fee(p,m)).compareTo(b.target)<0)return false;}
            return true;
        }finally{ACTIVE.remove();}
    }
}
