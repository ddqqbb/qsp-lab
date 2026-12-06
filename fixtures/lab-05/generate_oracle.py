#!/usr/bin/env python3
"""LAB-05 independent Fraction oracle for one isolated share's withdrawals.

Only the sequential PF-23 recurrence is used: each step reads the remaining
quantity and both remaining costs, allocates d / remainingQ, then subtracts.
No constant-density/direct candidate formula is used by the oracle.
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
from fractions import Fraction as F
from pathlib import Path
import random

SEED = 0x5EC025
RANDOM_CASES = 200
HEADER = "#id\tQold\tCcold\tCeold\tQnew\tCcnew\tCenew\twithdrawals(d:N:V)\texpectedOld(Cc:Ce:principal:profit:R)\tremainderOld(Q:Cc:Ce)\texpectedNew(Cc:Ce:principal:profit:R)\tremainderNew(Q:Cc:Ce)"


@dataclass(frozen=True)
class Basis:
    q: F
    cash: F
    econ: F


@dataclass(frozen=True)
class Case:
    name: str
    old: Basis
    new: Basis
    withdrawals: tuple[tuple[F, F, F], ...]


def basis(q, cash, econ=None) -> Basis:
    return Basis(F(q), F(cash), F(cash if econ is None else econ))


def withdrawals(*rows) -> tuple[tuple[F, F, F], ...]:
    return tuple(tuple(F(x) for x in row) for row in rows)


def sequential(start: Basis, rows: tuple[tuple[F, F, F], ...]):
    assert start.q > 0 and start.cash >= 0 and start.econ >= 0
    q, cash, econ = start.q, start.cash, start.econ
    results = []
    for d, net, sell_value in rows:
        assert 0 < d <= q and net >= 0 and sell_value >= 0
        cash_out = cash * (d / q)
        econ_out = econ * (d / q)
        principal = min(net, cash_out)
        profit = max(net - cash_out, F(0))
        realized = net - econ_out - sell_value
        q -= d
        cash -= cash_out
        econ -= econ_out
        assert q >= 0 and cash >= 0 and econ >= 0
        assert principal + profit == net
        results.append((cash_out, econ_out, principal, profit, realized))
    assert sum((r[0] for r in results), F(0)) + cash == start.cash
    assert sum((r[1] for r in results), F(0)) + econ == start.econ
    assert sum((r[0] for r in rows), F(0)) + q == start.q
    if q == 0:
        assert cash == econ == 0
    return tuple(results), (q, cash, econ)


def fixed_cases() -> list[Case]:
    return [
        Case("pf25_quantity_10_to_9", basis(10, 1000), basis(9, 1000),
             withdrawals((4, 440, 0), (3, 330, 0))),
        Case("pf25_bnb_value_full", basis(".010", 1000, 1003), basis(".010", 1000, 1005),
             withdrawals((".004", 440, "1.2"), (".006", 660, "1.8"))),
        Case("pf25_bnb_value_partial", basis(".010", 1000, 1003), basis(".010", 1000, 1005),
             withdrawals((".004", 440, "1.2"))),
        Case("pf24_fill_classification_kink", basis(10, 1000), basis(10, 1040),
             withdrawals((5, 510, 0), (5, 490, 0))),
        Case("pf24_no_order_netting", basis(10, 1000), basis(10, 1100),
             withdrawals((5, 550, 0), (5, 450, 0))),
        Case("pf25_cash_cost_revision", basis(10, 1000), basis(10, 1050),
             withdrawals((10, 1100, 0))),
        Case("thirds_exact_full", basis(3, 1, "4/3"), basis(3, "5/3", 2),
             withdrawals((1, "1/3", 0), (1, "2/3", "1/7"), (1, "1/2", 0))),
        Case("thirds_exact_partial", basis(3, 1), basis(3, 2),
             withdrawals((1, "1/3", 0), (1, "1/3", 0))),
        Case("zero_cost", basis(4, 0), basis(4, 0, 2),
             withdrawals((1, 0, 0), (1, 2, "1/2"), (2, 0, 0))),
        Case("zero_net", basis(2, 100, 103), basis(3, 99, 101),
             withdrawals((1, 0, 0), (1, 0, 1))),
        Case("new_full_old_partial", basis(10, 1000), basis(9, 900, 903),
             withdrawals((4, 450, "1/2"), (5, 500, "1/2"))),
        Case("old_full_new_partial", basis(9, 900, 903), basis(10, 1000, 1005),
             withdrawals((4, 450, "1/2"), (5, 500, "1/2"))),
        Case("unchanged_revision", basis(7, 13, 17), basis(7, 13, 17),
             withdrawals((2, 5, "1/3"), (3, 6, "2/3"))),
        Case("empty_exit_prefix", basis(10, 1000, 1003), basis(9, 1000, 1005), ()),
        Case("fractional_quantity", basis("7/3", "11/7", "13/7"), basis("8/3", "12/7", 2),
             withdrawals(("1/3", "1/7", "1/11"), ("2/3", "4/7", 0), (1, 1, "1/13"))),
        Case("tiny_exact_revision", basis(3, 1, 1), basis(3, F(1)+F(1, 10**40), F(1)+F(1, 10**35)),
             withdrawals((1, "1/3", 0), (1, "1/3", 0), (1, "1/3", 0))),
    ]


def random_cases() -> list[Case]:
    rng = random.Random(SEED)
    result = []
    for i in range(RANDOM_CASES):
        denominator = rng.choice([1, 10, 1000, 7])
        old_units = rng.randint(5, 70)
        new_units = max(2, old_units + rng.randint(-5, 5))
        if i % 5 == 0:
            new_units = old_units
        minimum = min(old_units, new_units)
        total = minimum if i % 3 == 0 else rng.randint(1, minimum)
        count = rng.randint(1, min(8, total))
        cuts = [0] + sorted(rng.sample(range(1, total), count-1)) + [total]
        amounts = [F(cuts[j+1]-cuts[j], denominator) for j in range(count)]
        old_cash = F(0) if i % 23 == 0 else F(rng.randint(1, 2000), rng.choice([1, 10, 3]))
        new_cash = old_cash if i % 4 == 0 else max(F(0), old_cash + F(rng.randint(-20, 30), rng.choice([1, 7])))
        old_econ = old_cash + F(rng.randint(0, 20), rng.choice([1, 10, 7]))
        new_econ = new_cash + F(rng.randint(0, 20), rng.choice([1, 10, 7]))
        old, new = basis(F(old_units, denominator), old_cash, old_econ), basis(F(new_units, denominator), new_cash, new_econ)
        remaining_q, remaining_cash = old.q, old.cash
        rows = []
        for j, d in enumerate(amounts):
            # Construct boundary inputs from the sequential old allocation, not
            # from a direct new-target formula; expected outputs are separate.
            allocation = remaining_cash*(d/remaining_q)
            if (i+j) % 4 == 0:
                net = allocation
            elif (i+j) % 4 == 1:
                net = max(F(0), allocation-F(1, rng.choice([3, 10, 1000])))
            elif (i+j) % 4 == 2:
                net = allocation+F(1, rng.choice([3, 10, 1000]))
            else:
                net = F(rng.randint(0, 1000), rng.choice([1, 10, 7]))
            sell = F(0) if j % 3 == 0 else F(rng.randint(0, 10), rng.choice([1, 10, 13]))
            rows.append((d, net, sell))
            remaining_q -= d
            remaining_cash -= allocation
        result.append(Case(f"random_{i:04d}", old, new, tuple(rows)))
    return result


def pack(values) -> str:
    return ":".join(map(str, values))


def render() -> tuple[str, int, int]:
    lines = [HEADER]
    count = total_exits = 0
    for case in fixed_cases() + random_cases():
        old, old_remaining = sequential(case.old, case.withdrawals)
        new, new_remaining = sequential(case.new, case.withdrawals)
        fields = [case.name, *map(str, (case.old.q, case.old.cash, case.old.econ, case.new.q, case.new.cash, case.new.econ)),
                  "|".join(map(pack, case.withdrawals)) or "-", "|".join(map(pack, old)) or "-", pack(old_remaining),
                  "|".join(map(pack, new)) or "-", pack(new_remaining)]
        assert len(fields) == 12
        lines.append("\t".join(fields))
        count += 1
        total_exits += len(case.withdrawals)
    return "\n".join(lines)+"\n", count, total_exits


def allocation_reference(units: int, weights, ordinals):
    """Independent small-set reference: repeatedly select the exact greatest
    remaining fractional entitlement, not a production sort implementation.
    """
    weights = tuple(map(F, weights))
    assert units >= 0 and all(w >= 0 for w in weights) and sum(weights) > 0
    assert len(weights) == len(ordinals) and len(set(ordinals)) == len(ordinals)
    quotas = [units*w/sum(weights) for w in weights]
    result = [v.numerator//v.denominator for v in quotas]
    remaining = units-sum(result)
    available = {i for i,w in enumerate(weights) if w > 0}
    assert 0 <= remaining < len(available)
    for _ in range(remaining):
        winner = max(available, key=lambda i: (quotas[i]-result[i], -ordinals[i]))
        result[winner] += 1
        available.remove(winner)
    assert sum(result) == units and all(result[i] == 0 for i,w in enumerate(weights) if not w)
    return tuple(result)


def controls() -> None:
    bnb = fixed_cases()[1]
    before, _ = sequential(bnb.old, bnb.withdrawals)
    after, _ = sequential(bnb.new, bnb.withdrawals)
    assert [after[i][1]-before[i][1] for i in range(2)] == [F(4, 5), F(6, 5)]
    assert sum(r[4] for r in before) == 94 and sum(r[4] for r in after) == 92
    kink = fixed_cases()[4]
    old, _ = sequential(kink.old, kink.withdrawals)
    assert sum(r[2] for r in old) == 950 and sum(r[3] for r in old) == 50
    assert min(sum(r[1] for r in kink.withdrawals), kink.old.cash) == 1000  # wrong order netting
    assert allocation_reference(5, [1,1,1], [0,1,2]) == (2,2,1)
    assert allocation_reference(5, [1,1,1], [2,0,1]) == (1,2,2)
    assert allocation_reference(10, [1,2,0], [0,1,2]) == (3,7,0)
    # A one-unit correction is NOT generally the allocation of one new unit.
    a5 = allocation_reference(5, [1,1,1], [0,1,2])
    a6 = allocation_reference(6, [1,1,1], [0,1,2])
    assert tuple(y-x for x,y in zip(a5,a6)) == (0,0,1)
    assert allocation_reference(1, [1,1,1], [0,1,2]) == (1,0,0)
    print("CONTROL\tper_fill_principal=950\torder_netting_mutant=1000\tBNB_R=94->92\tallocation_target_delta=0:0:1\tallocate_delta_mutant=1:0:0")
    print("ALLOC_ORACLE\tunits5_weights1:1:1_ord0:1:2=2:2:1\tunits5_ord2:0:1=1:2:2\tunits10_weights1:2:0=3:7:0")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="regenerate and verify existing TSV without changing it")
    args = parser.parse_args()
    data, cases, exits = render()
    path = Path(__file__).with_name("cases.tsv")
    if args.check:
        assert path.read_text() == data, "fixture bytes differ from deterministic oracle"
    else:
        path.write_text(data)
    controls()
    print(f"ORACLE\tseed={SEED}\tcases={cases}\tactual_exits={exits}\tsequential_old_new_steps={2*exits}")


if __name__ == "__main__":
    main()
