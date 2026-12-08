#!/usr/bin/env python3
"""Bounded independent literal-oracle runner. No production data or external endpoints."""
import argparse, hashlib, json, os, pathlib, random, subprocess, time, uuid

HERE = pathlib.Path(__file__).resolve().parent
ROOT = HERE.parents[1]
EXPECTED = (ROOT/'fixtures/lab-09/backtest.expected').read_text()
SCRIPT = HERE/'run.sh'


def wait_file(path, timeout=12):
    end = time.monotonic()+timeout
    while not path.exists():
        if time.monotonic()>end: raise AssertionError(f'no marker: {path.name}')
        time.sleep(.01)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('--out',type=pathlib.Path,required=True)
    args=parser.parse_args(); args.out.mkdir(parents=True,exist_ok=True)
    out=args.out
    # Fresh native cluster; never adopt or overwrite an existing database/schema.
    made=subprocess.run(['bash',str(SCRIPT),'new'],text=True,capture_output=True,check=True)
    run=pathlib.Path(made.stdout.strip().splitlines()[-1]); print('RUN',run,flush=True)
    log=[]; cases=[]; children=[]
    def shell(*xs):
        p=subprocess.run(['bash',str(SCRIPT),*map(str,xs)],text=True,capture_output=True,timeout=45)
        if p.returncode: raise AssertionError(p.stdout+p.stderr)
        return p.stdout+p.stderr
    def command(*xs): return ['bash',str(SCRIPT),'java',str(run),'PgLab',*map(str,xs)]
    def call(*xs,code=0):
        p=subprocess.run(command(*xs),text=True,capture_output=True,timeout=40)
        # Password is file-only; code emits no credentials or exception URL payloads.
        visible=(f'readback_rows={len(p.stdout.splitlines())}; readable states in case evidence\n' if xs[0]=='snapshot' else p.stdout)
        log.append('$ PgLab '+' '.join(map(str,xs))+'\n'+visible+f'exit={p.returncode}\n')
        assert p.returncode==code,(xs,p.returncode,p.stdout,p.stderr)
        return p.stdout
    def scope(label): return label+'-'+uuid.uuid4().hex[:12]
    def snap(s): return call('snapshot',s)
    def compare(s):
        actual=snap(s)
        assert actual==EXPECTED,(s,actual)
        return actual
    def ok(name,**detail):
        cases.append(dict(case=name,status='PASS',**detail)); print('PASS',name,flush=True)
    try:
        (out/'environment.txt').write_text(shell('check',run))
        shell('compile',run)
        kernel=shell('java',run,'KernelTest'); (out/'kernel.txt').write_text(kernel)
        call('schema')
        baseline=scope('baseline'); call('seed',baseline); call('resume',baseline)
        baseline_snapshot=compare(baseline); (out/'baseline.txt').write_text(baseline_snapshot)
        fixed_input=call('inputs',baseline)
        assert fixed_input=='INPUT|16000000|100|synthetic CLOSED coverage+trade body v1\nINPUT|17000000|99|synthetic CLOSED coverage+trade body v1\n'
        (out/'fixed-input.txt').write_text(fixed_input)
        ids=call('ids',baseline); call('resume',baseline); assert call('ids',baseline)==ids
        compare(baseline); ok('baseline_and_exact_identity_replay')

        # Each injected process is a fresh JVM; every snapshot is another connection/JVM.
        points=['BEFORE:ACCEPT:SEED','AFTER:ACCEPT:SEED','BEFORE:MERGE:A','AFTER:MERGE:A',
                'AFTER:ECON:A','AFTER:ACK:A','BEFORE:ROUND','AFTER:ROUND',
                'BEFORE:ACCEPT:C','AFTER:ACCEPT:C','BEFORE:CHECKPOINT:16','AFTER:CHECKPOINT:16']
        stages=[]
        for point in points:
            s=scope('crash')
            if 'ACCEPT:SEED' in point:
                hit=call('seed',s,'BACKTEST',point,code=70)
            else:
                call('seed',s); hit=call('resume',s,point,code=70)
            assert 'INJECTION_HIT '+point in hit
            before=snap(s); old_ids=call('ids',s)
            if point=='BEFORE:ACCEPT:SEED':
                assert before=='IDENTITY|0|0|0\nCONTENT|0\n'; call('seed',s)
            elif point=='BEFORE:MERGE:A': assert 'OBS|' not in before and 'DELIVERY|' not in before
            elif point=='AFTER:MERGE:A':
                assert 'OBS|A|16000000|FILLED' in before and 'FILL|A|' in before
                assert 'DELIVERY|A|1|FILL|t|f' in before and 'ECON|A|' not in before
            elif point=='AFTER:ECON:A': assert 'ECON|A|1|987.7|1.116|92.3|2' in before and 'DELIVERY|A|1|FILL|f|f' in before
            elif point=='AFTER:ROUND': assert 'ROUND|17000000|1082.7|0.116|12.3|1|A|C' in before and 'ORDER|C|' not in before
            stages.append('POINT '+point+'\n'+before)
            call('resume',s); compare(s)
            new_ids=call('ids',s).splitlines()
            assert all(x in new_ids for x in old_ids.splitlines())
            ok('process_failure_'+point)
        (out/'failure-stages.txt').write_text('\n'.join(stages))

        # Branches that must differ durably: normal IOC zero, GTC no change, unresolved source.
        zero=scope('ioc-zero'); call('seed',zero,'NO_MATCH'); call('resume',zero,'AFTER:ECON:A',code=70)
        zero_state=snap(zero)
        assert 'OBS|A|16000000|PRICE_NOT_MATCHED|0.123|0.123|' in zero_state
        assert 'FILL|' not in zero_state and 'DELIVERY|A|1|UNUSED|f|f' in zero_state
        assert 'CAP|1000|1|80|1' in zero_state and 'SHARE|A|0|0|-' in zero_state
        gtc=scope('gtc-wait'); call('seed',gtc,'GTC_WAIT'); call('resume',gtc)
        gtc_state=snap(gtc)
        assert 'OBS|B|16000000|PRICE_NOT_MATCHED' in gtc_state and 'OBS|B|17000000|PRICE_NOT_MATCHED' in gtc_state
        assert 'DELIVERY|B|' not in gtc_state and 'FILL|B|' not in gtc_state
        assert 'CAP|887.7|2.066|192.3|3' in gtc_state
        missing=scope('unresolved'); call('seed',missing,'MISSING'); blocked=call('try-step',missing)
        missing_state=snap(missing)
        assert 'BLOCKED unresolved target' in blocked and 'OBS|' not in missing_state
        assert 'HEAD|BACKTEST|1|16|' in missing_state and 'CAP|1000|1|80|2' in missing_state
        future_probe=call('future-read',missing)
        assert 'FUTURE_READ_REJECTED_BEFORE_SOURCE_QUERY' in future_probe and 'FIXED_INPUT_READ' not in future_probe
        (out/'no-fill-and-unresolved.txt').write_text('IOC_NORMAL_ZERO\n'+zero_state+'\nGTC_AT_CUTOFF\n'+gtc_state+'\nUNRESOLVED\n'+blocked+missing_state+future_probe)
        ok('pg_zero_without_fake_fill_gtc_continuity_and_unresolved_position')
        budget=scope('round-budget'); call('seed',budget); call('resume',budget,'AFTER:ROUND',code=70)
        gate=call('budget-probe',budget)
        assert 'fixed=1082.7 counterfactual_current=1582.7 B=1200 fixed_allows=false mutant_current_allows=true' in gate
        (out/'round-budget-counterexample.txt').write_text(gate+snap(budget))
        ok('fixed_round_budget_counterfactual_current_state_is_not_eligibility')

        # Applied receipt, not ACK, is the necessary economic predecessor.
        unacked=scope('ack-late'); call('seed',unacked); call('resume',unacked,'','false')
        unacked_snapshot=snap(unacked)
        assert unacked_snapshot==EXPECTED.replace('|FILL|f|t','|FILL|f|f')
        (out/'ack-late.txt').write_text(unacked_snapshot)
        ok('applied_receipts_allow_round_while_ack_late')

        # Actual lock-wait observation, not sleeps used as proof of contention.
        contended=scope('contention'); call('seed',contended)
        ready=run/'holder-ready'; release=run/'holder-release'
        holder=subprocess.Popen(command('hold',contended,ready,release),stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True)
        children.append(holder)
        wait_file(ready)
        waiter=subprocess.Popen(command('resume',contended,'','true','1'),stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True)
        children.append(waiter)
        n=0; deadline=time.monotonic()+2
        while time.monotonic()<deadline:
            n=int(call('lock-count').strip())
            if n: break
        assert n>=1; release.write_text('release\n')
        h=holder.communicate(timeout=10); w=waiter.communicate(timeout=10)
        assert holder.returncode==waiter.returncode==0,(h,w)
        log.append('ACTUAL_LOCK_WAIT count='+str(n)+'\n'+h[0]+w[0])
        # Three independent JVMs with bounded work chunks and fixed delay seed.
        rng=random.Random(909)
        for wave in range(5):
            workers=[]
            for i in range(3):
                workers.append(subprocess.Popen(command('resume',contended,'','true',rng.choice([1,2,3])),stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True))
                children.append(workers[-1])
                time.sleep(rng.choice([0,.003,.011]))
            for worker in workers:
                stdout,stderr=worker.communicate(timeout=15); assert worker.returncode==0,(stdout,stderr); log.append(stdout)
        call('resume',contended); compare(contended)
        assert call('ids',contended)!=ids
        ok('three_jvm_random_batches_stable_business_trace',seed=909,actual_lock_waiters=n)

        # Protocol failures exactly at observation transaction COMMIT.
        proxy_evidence=[]
        port_line=[x for x in (run/'connection.env').read_text().splitlines() if x.startswith('export PGPORT=')][0]
        pgport=int(port_line.split('=',1)[1])
        for mode in ['drop-request','drop-response']:
            s=scope(mode); call('seed',s)
            ready=run/(mode+'-ready.json'); ev=run/(mode+'-evidence.json')
            proxy=subprocess.Popen(['python3',str(HERE/'commit_proxy.py'),'--target-port',str(pgport),'--mode',mode,'--evidence',str(ev),'--ready',str(ready)],stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True)
            children.append(proxy)
            wait_file(ready); info=json.loads(ready.read_text())
            result=call('unknown',s,f'jdbc:postgresql://127.0.0.1:{info["port"]}/lab09')
            assert 'CALLER_COMMIT_UNKNOWN SQLSTATE=08006' in result
            po,pe=proxy.communicate(timeout=15); assert proxy.returncode==0,(po,pe)
            proof=json.loads(ev.read_text()); assert proof['injection_hit']
            state=snap(s)
            if mode=='drop-request': assert 'OBS|' not in state and 'FILL|' not in state and 'DELIVERY|' not in state
            else:
                assert 'OBS|A|16000000|FILLED' in state and 'FILL|A|' in state and 'DELIVERY|A|1|FILL|t|f' in state
                assert 'ECON|' not in state
            proxy_evidence.append(dict(mode=mode,caller=result.strip(),protocol=proof,independent_pg=state))
            call('resume',s); compare(s); ok('protocol_'+mode)
        (out/'commit-unknown.json').write_text(json.dumps(proxy_evidence,ensure_ascii=False,indent=2)+'\n')

        # Minimal scalar checkpoint counterexample: process continues from cursor while facts absent.
        bad=scope('bad-cursor'); call('seed',bad); call('bad-cursor',bad); call('resume',bad)
        broken=snap(bad); assert 'HEAD|BACKTEST|1|18|' in broken and 'OBS|' not in broken and broken!=EXPECTED
        (out/'cursor-counterexample.txt').write_text(broken)
        ok('scalar_cursor_counterexample_detected')

        # Pause an actually prepared fill, close actual past, then let old code arrive.
        shadow=None; shadow_snapshot=None
        for broken in [False,True]:
            s=scope('shadow-bad' if broken else 'shadow-good'); call('seed',s,'SHADOW')
            ready=run/(s+'-prepared'); release=run/(s+'-release')
            worker=subprocess.Popen(command('late',s,ready,release,str(broken).lower()),stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True)
            children.append(worker)
            wait_file(ready); assert 'prepared_result=FILLED' in ready.read_text()
            call('close',s); release.write_text('release\n')
            stdout,stderr=worker.communicate(timeout=15); assert worker.returncode==0,(stdout,stderr)
            log.append(ready.read_text()+stdout)
            state=snap(s)
            if broken:
                assert 'COMMITTED LATE_MERGE' in stdout and 'FILL|G|G/16000000' in state
                (out/'shadow-broken.txt').write_text(ready.read_text()+stdout+state)
                ok('late_worker_without_recheck_counterexample_detected')
            else:
                assert 'LATE_REJECTED STALE_EXECUTOR' in stdout and 'FILL|' not in state
                assert 'REPLAY_REJECTED CLOSED_PAST' in call('retry-closed',s)
                call('future',s); shadow_snapshot=snap(s); shadow=s
                assert 'OBS|G|16000000|RESTRICTED|1|1|17200000' in shadow_snapshot
                assert 'FILL|G|G/17000000|1|100|100|USDT|5|18180000' in shadow_snapshot
                assert 'CAP|1095|0|0|0' in shadow_snapshot
                assert 'ROUND|' not in shadow_snapshot and shadow_snapshot.splitlines()[0].endswith('|f')
                (out/'shadow-good.txt').write_text(ready.read_text()+stdout+shadow_snapshot)
                ok('durable_shadow_fence_new_epoch_replay_and_future_old_order')

        # Same-instance normal stop/start: explicitly not power loss or failover.
        shell('stop',run); shell('start',run)
        assert snap(baseline)==baseline_snapshot
        assert snap(unacked)==unacked_snapshot
        assert snap(shadow)==shadow_snapshot
        call('resume',baseline); compare(baseline)
        call('resume',unacked); compare(unacked)
        (out/'ack-recovered-after-cutoff.txt').write_text(snap(unacked))
        ok('normal_postgresql_restart_preserves_original_receipts_and_fence')
        ok('original_ack_recovery_after_history_cutoff')
        manifest={str(p.relative_to(ROOT)):hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(HERE.glob('*')) if p.is_file() and p.suffix in {'.java','.py','.sh'}}
        manifest['fixtures/lab-09/backtest.expected']=hashlib.sha256((ROOT/'fixtures/lab-09/backtest.expected').read_bytes()).hexdigest()
        (out/'source-sha256.json').write_text(json.dumps(manifest,indent=2)+'\n')
        (out/'summary.json').write_text(json.dumps(dict(status='PASS',cases=cases,scope='synthetic kernel + native PG reduced owner seams',not_verified=['production Market publication/capture','complete Portfolio/Strategy','power failure/failover','production control permission/clock proof','full P04 lifecycle']),ensure_ascii=False,indent=2)+'\n')
    finally:
        for child in children:
            if child.poll() is None:
                child.terminate()
                try: child.wait(timeout=3)
                except subprocess.TimeoutExpired: child.kill(); child.wait(timeout=3)
        (out/'execution.txt').write_text('\n'.join(log))
        shell('stop',run)
        print('OWNED_PG_STOPPED',run,flush=True)

if __name__=='__main__': main()
