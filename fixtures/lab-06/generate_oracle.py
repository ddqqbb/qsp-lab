#!/usr/bin/env python3
"""Independent, bounded AC-04/06 synthetic oracles; Python standard library only.

Coverage is evaluated by finite cells, never by candidate interval-union code.
Each cover is an already-certified synthetic C claim: this file does NOT certify
an actual source, page, capability, account, or logical boundary. Nonrange G is
explicit input and is never erased by interval completeness.

Order proof enumerates permutations (at most 5!); it does not use the Java
subset-DP. Its necessary result is free/locked/aggregate held, with every
source-permitted prefix legal. This deliberately small additive model cannot
prove per-flow provenance, actual source order, or full order responsibility.
"""

import argparse
import itertools
from pathlib import Path
import random


COVERAGE_SEED = 0x6C0A06
ORDER_SEED = 0x6E0A06
PART = ("acctA", "REAL", "TRADES", "USDT", "ms_v1")


def coverage_case(name, lo, hi, ranges=(), gaps=(), partition=PART):
    covers = tuple((*partition, start, end) for start, end in ranges)
    return (name, partition, lo, hi, covers, tuple(gaps))


def coverage_cases():
    cases = [
        coverage_case("empty_required", 5, 5),
        coverage_case("entire_gap", 0, 30),
        coverage_case("middle_page_missing", 0, 30, [(0, 10), (20, 30)]),
        coverage_case("overlap_repairs_middle", 0, 30, [(0, 10), (20, 30), (8, 22)]),
        coverage_case("adjacent_exact", 0, 30, [(0, 10), (10, 20), (20, 30)]),
        coverage_case("one_cell_gap", 0, 30, [(0, 19), (20, 30)]),
        coverage_case("clipped_overlap_duplicates", 0, 10, [(-5, 4), (3, 12), (3, 12)]),
        coverage_case("empty_claims_do_not_cover", 0, 1, [(0, 0), (1, 1)]),
        coverage_case("only_outside_required", 0, 10, [(-10, 0), (10, 20)]),
        coverage_case("negative_boundaries", -7, 4, [(-10, -2), (-2, 4)]),
        coverage_case("old_gap_recent_overlap", 0, 30, [(20, 30)]),
        coverage_case("coverage_revoked_middle", 0, 30, [(0, 8), (22, 30)]),
        coverage_case("saturated_bucket", 0, 1, (), ["SATURATED_BUCKET"]),
        coverage_case("full_ranges_unknown_members", 0, 30, [(0, 30)], ["UNKNOWN_MEMBERS"]),
        coverage_case("full_ranges_unknown_order", 0, 30, [(0, 30)], ["ORDER"]),
        coverage_case("full_ranges_unknown_boundary", 0, 30, [(0, 30)], ["BOUNDARY"]),
        coverage_case("empty_range_unknown_members", 0, 0, (), ["UNKNOWN_MEMBERS"]),
        coverage_case("all_nonrange_reasons", 0, 30, [(0, 30)],
                      ["UNKNOWN_MEMBERS", "ORDER", "BOUNDARY", "CAPABILITY"]),
    ]
    # Correct numeric ranges from another partition must never close this R.
    alternatives = ["acctB", "SIM", "TRANSFER", "BNB", "us_v1"]
    for position, value in enumerate(alternatives):
        wrong = list(PART)
        wrong[position] = value
        covers = ((*PART, 0, 10), (*wrong, 10, 30))
        cases.append((f"wrong_partition_{position}", PART, 0, 30, covers, ()))
    rng = random.Random(COVERAGE_SEED)
    reasons = ["UNKNOWN_MEMBERS", "ORDER", "BOUNDARY", "CAPABILITY", "SATURATED_BUCKET"]
    for i in range(180):
        lo = rng.randint(-8, 5)
        hi = lo + rng.randint(0, 28)
        covers = []
        for unused in range(rng.randint(0, 9)):
            start = rng.randint(lo - 5, hi + 5)
            end = rng.randint(start, hi + 8)
            part = list(PART)
            if rng.randrange(4) == 0:
                position = rng.randrange(len(PART))
                part[position] = alternatives[position]
            covers.append((*part, start, end))
        if i % 4 == 0:
            covers.append((*PART, lo, hi))
        if covers and i % 7 == 0:
            covers.append(covers[0])
        gaps = tuple(reason for reason in reasons if rng.randrange(13) == 0)
        cases.append((f"random_coverage_{i:03}", PART, lo, hi, tuple(covers), gaps))
    return cases


def coverage_oracle(case):
    unused_name, required, lo, hi, covers, gaps = case
    assert lo <= hi and hi - lo <= 40
    # Deliberately independent finite-cell reference, no endpoint sort/merge.
    missing = []
    for cell in range(lo, hi):
        covered = False
        for *partition, start, end in covers:
            assert start <= end
            if tuple(partition) == required and start <= cell < end:
                covered = True
                break
        if not covered:
            missing.append(cell)
    runs = []
    for cell in missing:
        if runs and runs[-1][1] == cell:
            runs[-1] = (runs[-1][0], cell + 1)
        else:
            runs.append((cell, cell + 1))
    return runs, not missing and not gaps


def coverage_tsv(cases):
    lines = ["# id\taccount\tenvironment\tsource\tasset\tsemantics\tlo\thi\tcovers\tnonRangeGaps\texpectedMissing\texpectedComplete"]
    for case in cases:
        name, partition, lo, hi, covers, gaps = case
        missing, complete = coverage_oracle(case)
        fields = [name, *partition, str(lo), str(hi),
                  "|".join(",".join(map(str, cover)) for cover in covers) or "-",
                  "|".join(sorted(gaps)) or "-",
                  "|".join(f"{a},{b}" for a, b in missing) or "-",
                  str(int(complete))]
        lines.append("\t".join(fields))
    return "\n".join(lines) + "\n"


def event(name, kind, amount):
    assert amount > 0
    return (name, {"L": "LOCK", "C": "CONSUME", "U": "UNLOCK"}[kind],
            *{"L": (-amount, amount, amount),
                          "C": (0, -amount, -amount),
                          "U": (amount, -amount, -amount)}[kind])


def order_cases():
    canonical = (event("L", "L", 500), event("C", "C", 200), event("U", "U", 300))
    edges = tuple(itertools.permutations(("L", "C", "U"), 2))
    cases = []
    for mask in range(1 << len(edges)):
        selected = tuple(edge for bit, edge in enumerate(edges) if mask & (1 << bit))
        cases.append((f"canonical_edges_{mask:02}", (2000, 0, 0), canonical, selected))
    # Same final balances cannot rescue an illegal responsibility prefix.
    cases.extend([
        ("held_is_not_locked", (2000, 500, 0), (event("C", "C", 200),), ()),
        ("free_insufficient_for_lock", (100, 0, 0), (event("L", "L", 500),), ()),
        ("empty_events", (2000, 0, 0), (), ()),
        ("five_independent_unlocks", (0, 50, 50), tuple(event(f"u{i}", "U", 10) for i in range(5)), ()),
        ("five_locks_one_unit_short", (49, 0, 0), tuple(event(f"l{i}", "L", 10) for i in range(5)), ()),
    ])
    rng = random.Random(ORDER_SEED)
    for i in range(80):
        size = rng.randint(1, 5)
        initial = (rng.randint(0, 60), rng.randint(0, 30), rng.randint(0, 30))
        events = tuple(event(f"e{j}", rng.choice("LCU"), rng.randint(1, 20)) for j in range(size))
        # Most generated edge sets are DAGs; some deliberately contain cycles.
        names = [e[0] for e in events]
        rng.shuffle(names)
        edges = [(names[a], names[b]) for a in range(size) for b in range(a + 1, size)
                 if rng.randrange(3) == 0]
        if i % 11 == 0 and size >= 2:
            edges.extend([(names[0], names[1]), (names[1], names[0])])
        cases.append((f"random_order_{i:03}", initial, events, tuple(sorted(set(edges)))))
    return cases


def order_oracle(case):
    unused_name, initial, events, edges = case
    assert len(events) <= 5 and all(value >= 0 for value in initial)
    names = [e[0] for e in events]
    assert len(names) == len(set(names))
    assert all(a in names and b in names for a, b in edges)
    valid, illegal = 0, 0
    necessary_results = set()
    for permutation in itertools.permutations(events):
        position = {e[0]: i for i, e in enumerate(permutation)}
        if any(position[a] >= position[b] for a, b in edges):
            continue
        free, locked, held = initial
        legal = True
        for unused_id, kind, delta_free, delta_locked, delta_held in permutation:
            # This is checked from primitive components, not a caller true flag.
            if kind == "LOCK":
                shape = delta_free < 0 and delta_locked == -delta_free and delta_held == delta_locked
            elif kind == "UNLOCK":
                shape = delta_free > 0 and delta_locked == -delta_free and delta_held == delta_locked
            elif kind == "CONSUME":
                shape = delta_free == 0 and delta_locked < 0 and delta_held == delta_locked
            else:
                shape = False
            free += delta_free
            locked += delta_locked
            held += delta_held
            if not shape or min(free, locked, held) < 0:
                legal = False
        if legal:
            valid += 1
            necessary_results.add((free, locked, held))
        else:
            illegal += 1
    if valid + illegal == 0:
        return "CYCLE", 0, 0, None
    # All sums commute, but ONLY legal prefixes may contribute a proof.
    final = tuple(initial[j] + sum(e[j + 2] for e in events) for j in range(3))
    status = "PROVEN" if illegal == 0 and len(necessary_results) == 1 else "ORDER_UNPROVEN"
    return status, valid, illegal, final


def orders_tsv(cases):
    lines = ["# id\tanchorFree\tanchorLocked\tanchorHeld\tevents\tedges\texpectedStatus\tvalidOrders\tillegalOrders\texpectedFinal"]
    for case in cases:
        name, initial, events, edges = case
        status, valid, illegal, final = order_oracle(case)
        lines.append("\t".join([name, *map(str, initial),
                    "|".join(",".join(map(str, e)) for e in events) or "-",
                    "|".join(f"{a}>{b}" for a, b in edges) or "-", status,
                    str(valid), str(illegal), ",".join(map(str, final)) if final is not None else "-"]))
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Regenerate and compare committed bytes; never overwrite")
    args = parser.parse_args()
    directory = Path(__file__).resolve().parent
    covers, orders = coverage_cases(), order_cases()
    for name, data in [("cases.tsv", coverage_tsv(covers)), ("order-cases.tsv", orders_tsv(orders))]:
        path = directory / name
        if args.check:
            assert path.read_bytes() == data.encode("utf-8"), f"fixture differs: {path}"
        else:
            path.write_bytes(data.encode("utf-8"))
    by_status = {}
    total_orders = 0
    for case in orders:
        status, valid, illegal, unused_final = order_oracle(case)
        by_status[status] = by_status.get(status, 0) + 1
        total_orders += valid + illegal
    statuses = ",".join(f"{k}:{v}" for k, v in sorted(by_status.items()))
    complete = sum(coverage_oracle(case)[1] for case in covers)
    # Negative controls must continue to demonstrate distinct failure modes.
    assert coverage_oracle(covers[2]) == ([(10, 20)], False)
    assert order_oracle(orders[0]) == ("ORDER_UNPROVEN", 2, 4, (1800, 0, 0))
    held = next(case for case in orders if case[0] == "held_is_not_locked")
    assert order_oracle(held) == ("ORDER_UNPROVEN", 0, 1, (2000, 300, -200))
    print(f"PASS coverage_cases={len(covers)} complete={complete} seed=0x{COVERAGE_SEED:X}")
    print(f"PASS order_cases={len(orders)} permitted_orders={total_orders} {statuses} seed=0x{ORDER_SEED:X}")
    print("NEGATIVE_CONTROLS max_cursor_misses_middle_gap; same_final_1800_0_0_has_4_illegal_orders; locked_is_not_held")
    print("LIMIT synthetic certified C inputs; aggregate-held additive bridge only; no actual capability/source/order proof")


if __name__ == "__main__":
    main()
