#!/usr/bin/env python3
"""Recompute reported measurements from actual events; does not rerun workload."""
import csv, collections, pathlib, statistics, sys

base=pathlib.Path(sys.argv[1])
with (base/'summary.csv').open() as f: summaries=list(csv.DictReader(f))
with (base/'events.csv').open() as f: events=list(csv.DictReader(f))
with (base/'scopes.csv').open() as f: scopes=list(csv.DictReader(f))
groups=collections.defaultdict(list)
for r in summaries:
    policy,phase_layout,sample=r['trial'].split('_')
    groups[policy,phase_layout,r['phase']].append(r)
print('policy,layout,phase,trials,fact_p95_ms_median,fact_p95_ms_min,fact_p95_ms_max,live_started,live_model_committed,expired,not_started,opportunities,min_scope_phase_starts,max_scope_phase_starts')
for key,rows in sorted(groups.items()):
    trial_names={r['trial'] for r in rows}
    by_scope=collections.Counter((e['trial'],e['key'].split('/')[0]) for e in events
        if e['trial'] in trial_names and e['phase']==key[2] and e['kind']=='LIVE')
    counts=[by_scope.get((s['trial'],s['scope']),0) for s in scopes if s['trial'] in trial_names]
    values=[int(r['fact_p95_us'])/1000 for r in rows]
    sums=[sum(int(r[c]) for r in rows) for c in ('started','model_committed','expired','not_started','opportunities')]
    print(','.join(map(str,(*key,len(rows),round(statistics.median(values),3),min(values),max(values),*sums,min(counts),max(counts)))))

# Accounting is reconstructed from raw terminal events, not copied from the printed summary.
for r in summaries:
    selected=[e for e in events if e['trial']==r['trial'] and e['phase']==r['phase']]
    live=[e for e in selected if e['kind']=='LIVE']
    assert len(live)==int(r['started'])
    assert sum(e['outcome']=='COMMITTED' for e in live)==int(r['model_committed'])
    assert int(r['opportunities'])==int(r['started'])+int(r['not_started'])
    facts=[e for e in selected if e['kind']=='FACT']
    assert len(facts)==int(r['facts'])
    for e in live:
        assert int(e['scheduled_us'])<=int(e['evaluation_us'])<int(e['scheduled_us'])+120000
        if e['outcome']=='COMMITTED': assert int(e['finish_us'])<int(e['scheduled_us'])+120000
for trial in {e['trial'] for e in events}:
    selected=[e for e in events if e['trial']==trial]
    assert len({(e['kind'],e['key']) for e in selected})==len(selected)
    assert {e['key'] for e in selected if e['kind']=='FACT'}=={f'fact/{i}' for i in range(200)}
    expected={(s,stage) for s in range(60) for stage in ['OBSERVE','POST','CHECKPOINT']+(['ROUND'] if s%15==0 else [])}
    actual={(int(e['key'].split('/')[0]),e['key'].split('/')[1]) for e in selected if e['kind']=='BT'}
    assert actual==expected
    ordered=[e['key'] for e in selected if e['kind']=='BT']
    expect_order=[f'{s}/{stage}' for s in range(60) for stage in ['OBSERVE']+(['ROUND'] if s%15==0 else [])+['POST','CHECKPOINT']]
    assert ordered==expect_order
print('AUDIT_PASS: raw events preserve fixed windows, unique keys, every fact and every ordered historical stage.',file=sys.stderr)
