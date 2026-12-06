import java.nio.file.*;
import java.util.*;

/** AC-04 interval organization. C inputs are already-certified synthetic claims;
 * this does not certify a real source, a response page, or a cross-source boundary. */
public final class CoverageProbe {
    record Partition(String account, String environment, String source, String asset, String semantics) {}
    record Range(long lo, long hi) {
        Range { if (lo > hi) throw new IllegalArgumentException("reversed half-open interval"); }
    }
    record Claim(Partition partition, Range range) {}
    record Result(List<Range> missing, Set<String> nonRangeGaps, long claimsRead, long comparisons) {
        boolean complete() { return missing.isEmpty() && nonRangeGaps.isEmpty(); }
    }
    static Result uncovered(Partition required, Range r, List<Claim> claims, Set<String> nonRangeGaps) {
        List<Range> usable = new ArrayList<>();
        for (Claim claim : claims) if (claim.partition.equals(required)) {
            long lo = Math.max(r.lo, claim.range.lo), hi = Math.min(r.hi, claim.range.hi);
            if (lo < hi) usable.add(new Range(lo, hi));
        }
        long[] comparisons = {0};
        usable.sort((a, b) -> { comparisons[0]++; int c = Long.compare(a.lo, b.lo); return c != 0 ? c : Long.compare(a.hi, b.hi); });
        List<Range> missing = new ArrayList<>(); long cursor = r.lo;
        for (Range c : usable) {
            if (c.lo > cursor) missing.add(new Range(cursor, c.lo));
            cursor = Math.max(cursor, c.hi);
        }
        if (cursor < r.hi) missing.add(new Range(cursor, r.hi));
        return new Result(List.copyOf(missing), Set.copyOf(nonRangeGaps), claims.size(), comparisons[0]);
    }
    static Partition part(String[] p, int offset) { return new Partition(p[offset], p[offset+1], p[offset+2], p[offset+3], p[offset+4]); }
    static Range range(String a, String b) { return new Range(Long.parseLong(a), Long.parseLong(b)); }
    static List<Range> ranges(String s) {
        if (s.equals("-")) return List.of();
        return Arrays.stream(s.split("\\|")).map(x -> { String[] p=x.split(","); return range(p[0],p[1]); }).toList();
    }
    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    public static void main(String[] args) throws Exception {
        Path file = Path.of(args.length == 0 ? "fixtures/lab-06/cases.tsv" : args[0]);
        int count=0, complete=0; long reads=0, comparisons=0;
        for (String line : Files.readAllLines(file)) {
            if (line.startsWith("#") || line.isBlank()) continue;
            String[] p=line.split("\t",-1); check(p.length==12,"schema");
            Partition required=part(p,1); List<Claim> claims=new ArrayList<>();
            if (!p[8].equals("-")) for(String token:p[8].split("\\|")) {
                String[] c=token.split(","); claims.add(new Claim(part(c,0),range(c[5],c[6])));
            }
            Set<String> gaps=p[9].equals("-")?Set.of():Set.of(p[9].split("\\|"));
            Result actual=uncovered(required,range(p[6],p[7]),claims,gaps);
            check(actual.missing.equals(ranges(p[10])),"independent cell oracle missing mismatch: "+p[0]);
            check(actual.complete()==p[11].equals("1"),"independent cell oracle completeness mismatch: "+p[0]);
            reads+=actual.claimsRead; comparisons+=actual.comparisons; count++; if(actual.complete())complete++;
            if(!p[0].startsWith("random")) System.out.println("COVERAGE\t"+p[0]+"\tmissing="+actual.missing+"\tnonRangeG="+new TreeSet<>(gaps)+"\tcomplete="+actual.complete());
        }
        Partition p=new Partition("a","LOCAL","balance-events","USDT","half-open-v1");
        Result large=uncovered(p,new Range(0,1_000_000_000_000L),List.of(
                new Claim(p,new Range(0,500_000_000_000L)),new Claim(p,new Range(500_000_000_000L,1_000_000_000_000L))),Set.of());
        check(large.complete() && large.claimsRead==2,"no per-unit traversal");
        System.out.printf("COVERAGE_SUMMARY\tPASS\tcases=%d\tcomplete=%d\tclaims_read=%d\tsort_comparisons=%d\tlarge_range=10^12\tlarge_range_claims=2\tC_is_not_N3=true%n",count,complete,reads,comparisons);
    }
}
