#!/usr/bin/env python3
"""Independent finite oracle: Python Fraction arithmetic, no Java solver reuse.

The generator fixes fee functions first. The oracle scans every allowed tick in
increasing order; it uses no affine inverse, binary search, or interval jumps.
"""
from __future__ import annotations

import argparse
from collections import Counter
from dataclasses import dataclass
from fractions import Fraction as F
from pathlib import Path
import random

SEED = 0x4E1F04
RANDOM_CASES = 500
ALIGNED_SEED = 0x4E1F041
ALIGNED_CASES = 100
HEADER = "#id kind o t lower lowerClosed upper upperClosed q C M W staticMin staticMax fees expectedStatus expectedPrice"


def ceil(x: F) -> int:
    return -((-x.numerator) // x.denominator)


def floor(x: F) -> int:
    return x.numerator // x.denominator


def text(x: F | int | None) -> str:
    return "-" if x is None else str(x)


@dataclass(frozen=True)
class Case:
    id: str
    kind: str
    o: F
    t: F
    lower: F
    lower_closed: bool
    upper: F
    upper_closed: bool
    q: F
    cost: F
    target: F
    w: F | None
    static_min: F | None
    static_max: F | None
    fees: str


def fee_value(spec: str, k: int, p: F) -> F | None:
    for piece in spec.split(";"):
        lo, hi, terms = piece.split("~")
        if int(lo) <= k <= int(hi):
            if terms == "?":
                return None
            total = F(0)
            for term in terms.split("&"):
                a, b, h = map(F, term.split(","))
                raw = a * p + b
                assert raw >= 0 and h >= 0, (spec, k, raw)
                total += raw if h == 0 else h * ceil(raw / h)
            return total
    return None


def oracle(c: Case) -> tuple[str, F | None, int]:
    assert c.t > 0 and c.q > 0 and c.cost > 0
    assert (c.kind == "PROFIT" and c.target > 0) or (
        c.kind == "STOP" and -c.cost < c.target < 0 and c.w is not None and c.w > 0)
    # Deliberately overshoot the finite enclosing grid by one tick on each side,
    # then apply every domain condition to each point independently.
    lo = floor((c.lower - c.o) / c.t) - 1
    hi = ceil((c.upper - c.o) / c.t) + 1
    assert hi - lo <= 320, (c.id, lo, hi)
    checked = 0
    for k in range(lo, hi + 1):
        p = c.o + k * c.t
        if p <= 0 or p < c.lower or p > c.upper:
            continue
        if (p == c.lower and not c.lower_closed) or (p == c.upper and not c.upper_closed):
            continue
        if c.kind == "STOP" and p >= c.w:
            continue
        static_ok = ((c.static_min is None or p >= c.static_min)
                     and (c.static_max is None or p <= c.static_max))
        if c.kind == "PROFIT" and not static_ok:
            continue
        checked += 1
        values = [fee_value(s, k, p) for s in c.fees.split("|")]
        if any(v is not None and c.q * p - c.cost - v < c.target for v in values):
            continue
        if any(v is None for v in values):
            return "UNKNOWN", None, checked
        return ("FOUND" if static_ok else "STATIC_REJECT"), p, checked
    return "NO_SOLUTION", None, checked


def fixed_cases() -> list[Case]:
    def c(name, kind="PROFIT", o=0, t=F(1, 100), lower=F(9990, 100), upper=F(10020, 100),
          lc=True, uc=True, q=1, cost=99, target=F(9, 10), w=None, smin=None, smax=None,
          fees="0~20000~1/1000,0,1/10"):
        return Case(name, kind, F(o), F(t), F(lower), lc, F(upper), uc, F(q), F(cost), F(target),
                    None if w is None else F(w), None if smin is None else F(smin),
                    None if smax is None else F(smax), fees)

    return [
        c("pf29_sawtooth"),
        c("pf29_gap_only", lower=F(10001, 100), upper=F(10009, 100)),
        c("pf29_equal_tick", lower=100, upper=100),
        c("pf29_open_lower", lower=100, lc=False),
        c("pf31_static_reject", kind="STOP", lower=97, upper=100, q=10, cost=1000,
          target=-20, w=100, smin=99, fees="0~20000~1/100,0,0"),
        c("pf31_found", kind="STOP", lower=97, upper=100, q=10, cost=1000,
          target=-20, w=100, fees="0~20000~1/100,0,0"),
        c("pf31_W_equal_excluded", kind="STOP", lower=97, upper=100, q=10, cost=1000,
          target=-20, w=F(981, 10), fees="0~20000~1/100,0,0"),
        c("profit_static_domain", lower=97, upper=100, q=10, cost=970,
          target=10, smin=99, fees="0~20000~1/100,0,0"),
        c("unknown_prefix", fees="9990~9999~?;10000~10020~0,0,0"),
        c("unknown_excluded_by_known", fees="9990~9999~?;10000~10020~0,0,0|0~20000~0,1/10,0"),
        c("unknown_hole", fees="9990~9995~0,1,0;10000~10020~0,0,0"),
        c("piecewise_fee_drop", fees="9990~10004~0,100,0;10005~10020~0,0,0"),
        c("sum_of_ceils", fees="0~20000~1/2000,0,1/10&1/2000,0,1/10"),
        c("mutually_exclusive_scenarios", fees="0~20000~0,1/10,0|0~20000~0,1/5,0"),
        c("negative_slope_fee", fees="0~20000~-1/100,2,0"),
        c("zero_profit_slope_false", fees="0~20000~1,0,0"),
        c("zero_profit_slope_true", cost=1, target=F(1, 10), fees="9990~10020~1,-2,0"),
        c("negative_profit_slope", cost=1, target=F(1, 10), fees="0~20000~2,0,0"),
        c("negative_profit_slope_true", cost=1, target=F(1, 10), fees="9990~10020~2,-150,0"),
        c("offset_negative_indices", o=10, t=F(2, 3), lower=F(7, 3), upper=F(19, 3),
          cost=3, target=F(1, 3), fees="-20~20~1/10,2,0"),
        c("zero_price_excluded", o=0, t=1, lower=-2, upper=2, cost=1,
          target=F(1, 10), fees="-2~2~0,0,0"),
        c("empty_strict_domain", lower=100, upper=100, lc=False, uc=False),
        c("integer_step_ceiling", o=F(1, 3), t=1, lower=1, upper=40,
          cost=10, target=F(1, 3), fees="0~50~2/3,1/7,1"),
        c("nonintegral_step_ceiling", o=F(1, 3), t=F(2, 3), lower=1, upper=40,
          cost=10, target=F(1, 3), fees="0~70~2/3,1/7,1"),
        c("high_precision_threshold", lower=100, upper=F(10001, 100), cost=99,
          target=1+F(1, 10**50), fees="0~20000~0,0,0"),
        c("stop_upper_static_reject", kind="STOP", lower=97, upper=100, q=10, cost=1000,
          target=-20, w=100, smax=98, fees="0~20000~1/100,0,0"),
    ]


def generated_cases() -> list[Case]:
    rng = random.Random(SEED)
    result = []
    for i in range(RANDOM_CASES):
        o = F(rng.randint(0, 10), rng.choice([1, 2, 3]))
        t = rng.choice([F(1, 10), F(1, 3), F(1, 2), F(2, 5), F(1), F(3, 2)])
        kl = rng.randint(-8, 5)
        kh = kl + rng.randint(12, 95)
        lower = o + (kl + rng.choice([F(0), F(1, 4), F(3, 4)])) * t
        upper = o + (kh + rng.choice([F(0), F(1, 4), F(3, 4)])) * t
        q = rng.choice([F(1), F(2), F(3, 2), F(1, 3)])
        kind = "STOP" if i % 4 == 0 else "PROFIT"
        cost = max(F(1, 10), q * max(F(1, 2), o + rng.randint(kl, kh) * t))
        target = -cost * rng.choice([F(1, 10), F(1, 3), F(1, 2), F(9, 10)]) if kind == "STOP" else F(rng.randint(1, 30), 10)
        w = max(F(1, 10), o + rng.randint(kl + 5, kh + 2) * t) if kind == "STOP" else None
        smin = max(F(1, 100), o + rng.randint(kl, kh) * t) if i % 7 == 0 else None
        smax = max(F(1, 100), o + rng.randint(kl, kh) * t) if i % 11 == 0 else None
        scenarios = []
        for s in range(rng.randint(1, 3)):
            cuts = [kl - 2, kh + 3]
            if i % 3 != 0:
                cuts.insert(1, rng.randint(kl + 1, kh - 1))
            pieces = []
            for j in range(len(cuts) - 1):
                aidx, bidx = cuts[j], cuts[j + 1] - 1
                # Unknown regions are explicit and can sometimes be independently
                # excluded by another known scenario; no blanket "unknown = false".
                if i % 13 == 0 and s == 0 and j == 0:
                    pieces.append(f"{aidx}~{bidx}~?")
                    continue
                terms = []
                for _ in range(2 if i % 5 == 0 else 1):
                    a = rng.choice([F(-3, 4), F(-1, 10), F(0), F(1, 100), F(1, 10), q, 2*q])
                    pa, pb = o + aidx*t, o + bidx*t
                    b = max(F(0), -min(a*pa, a*pb)) + F(rng.randint(0, 20), 10)
                    h = F(0) if i % 4 == 1 else rng.choice([F(0), F(1, 100), F(1, 10), F(1), F(3, 2)])
                    terms.append(f"{a},{b},{h}")
                pieces.append(f"{aidx}~{bidx}~" + "&".join(terms))
            scenarios.append(";".join(pieces))
        result.append(Case(f"random_{i:04d}", kind, o, t, lower, bool(rng.getrandbits(1)), upper,
                           bool(rng.getrandbits(1)), q, cost, target, w, smin, smax, "|".join(scenarios)))
    return result


def aligned_cases() -> list[Case]:
    """Targeted input construction, not a solver or a minimum-price formula.

    One ceil term plus affine terms has (q-a0)*tick/h equal to signed
    integer m. Oracle expectations still come only from the scan above.
    """
    rng = random.Random(ALIGNED_SEED)
    result = []
    for i in range(ALIGNED_CASES):
        o = F(100) + rng.choice([F(0), F(1, 3), F(2, 7)])
        t = rng.choice([F(1, 10), F(1, 3), F(2, 3), F(1)])
        kl = rng.randint(-24, -4)
        kh = kl + rng.randint(5, 24)
        plo, phi = o + kl*t, o + kh*t
        q = rng.choice([F(1, 3), F(1), F(3, 2), F(3)])
        h = t * rng.choice([F(1, 4), F(1, 3), F(2, 3), F(1), F(2)])
        m = [-3, -1, 0, 1, 3][i % 5]
        a0 = q - m*h/t
        b0 = -min(a0*plo, a0*phi) + F(i % 3, 7)
        v = F(m) + rng.choice([F(-3, 2), F(-1, 3), F(0), F(1, 3), F(3, 2)])
        a1 = v*h/t
        b1 = -min(a1*plo, a1*phi) + h*F(i % 7, 7)
        assert (q-a0)*t/h == m
        if i % 2:
            # Two affine pieces in the same fee sum, still only one ceil.
            terms = f"{a0/2},{b0/2},0&{a0/2},{b0/2},0&{a1},{b1},{h}"
        else:
            terms = f"{a0},{b0},0&{a1},{b1},{h}"
        lower = plo + (t/4 if i % 7 == 0 else 0)
        upper = phi - (t/4 if i % 11 == 0 else 0)
        # Some targets are exactly equal to the economics at an interior point.
        # That produces boundary cases without using an inverse or minimum search.
        pivot = o + rng.randint(kl, kh)*t
        net_at_pivot = q*pivot - (a0*pivot+b0) - h*ceil((a1*pivot+b1)/h)
        target = F(1, 10) if i % 3 else F(1, 3)
        cost = net_at_pivot-target if i % 2 == 0 and net_at_pivot > target else q*plo/4
        result.append(Case(f"aligned_{i:04d}_m{m}", "PROFIT", o, t, lower,
                           i % 4 != 0, upper, i % 6 != 0, q, cost, target,
                           None, None, None, f"{kl}~{kh}~{terms}"))
    return result


def render() -> tuple[str, Counter, int]:
    lines = [HEADER]
    counts = Counter()
    ticks = 0
    for c in fixed_cases() + generated_cases() + aligned_cases():
        status, price, checked = oracle(c)
        counts[status] += 1
        ticks += checked
        values = [c.id, c.kind, c.o, c.t, c.lower, int(c.lower_closed), c.upper, int(c.upper_closed),
                  c.q, c.cost, c.target, c.w, c.static_min, c.static_max, c.fees, status, price]
        lines.append("\t".join(text(x) if not isinstance(x, str) else x for x in values))
    return "\n".join(lines) + "\n", counts, ticks


def negative_controls() -> None:
    source = fixed_cases()[0]
    def predicate(k):
        p = source.o + k*source.t
        return source.q*p-source.cost-fee_value(source.fees, k, p) >= source.target
    # A tempting lower_bound binary search on a NON-monotone predicate.
    lo, hi = 9990, 10020
    while lo < hi:
        mid = (lo + hi) // 2
        if predicate(mid):
            hi = mid
        else:
            lo = mid + 1
    assert lo == 10010 and oracle(source)[1] == 100
    # Rounding two independently chargeable items jointly understates this fee.
    assert ceil(F(1, 10))+ceil(F(1, 10)) == 2
    assert ceil(F(1, 10)+F(1, 10)) == 1
    print("ORACLE_NEGATIVE_CONTROL\tnaive_binary=1001/10\ttrue_minimum=100\tsumceil=2\tceil_sum=1")


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="verify fixture bytes, do not rewrite")
    args = parser.parse_args()
    data, counts, ticks = render()
    destination = Path(__file__).with_name("cases.tsv")
    if args.check:
        assert destination.read_text() == data, "committed cases.tsv differs from deterministic oracle"
    else:
        destination.write_text(data)
    negative_controls()
    print(f"ORACLE\tseed={SEED}\taligned_seed={ALIGNED_SEED}\tcases={sum(counts.values())}\tfinite_tick_checks={ticks}\t" +
          "\t".join(f"{k}={v}" for k,v in sorted(counts.items())))


if __name__ == "__main__":
    main()
