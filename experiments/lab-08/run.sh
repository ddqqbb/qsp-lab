#!/usr/bin/env bash
set -euo pipefail
LAB08_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
LAB08_REPO=$(cd "$LAB08_DIR/../.." && pwd)
LAB08_JDK=${LAB_JAVA_HOME:-/workspace/qsp-onboarding/java/tools/jdk}
LAB08_OUTPUT=${1:-$(mktemp -d /tmp/lab08-output.XXXXXXXX)}
LAB08_MODE=${2:-full}
mkdir -p "$LAB08_OUTPUT"
LAB08_OUTPUT=$(realpath -e "$LAB08_OUTPUT")
[[ -z "$(ls -A "$LAB08_OUTPUT")" ]] || { echo 'Output must be empty; preserve earlier evidence.' >&2; exit 2; }
LAB08_BUILD=$(mktemp -d /tmp/lab08-build.XXXXXXXX)
trap 'rm -rf -- "$LAB08_BUILD"' EXIT
cd "$LAB08_REPO"
"$LAB08_JDK/bin/java" -version > "$LAB08_OUTPUT/java-version.txt" 2>&1
[[ "$("$LAB08_JDK/bin/java" -XshowSettings:properties -version 2>&1 | sed -n 's/^[[:space:]]*java.specification.version = //p')" == 25 ]]
{
  date -u +%Y-%m-%dT%H:%M:%SZ
  uname -a
  git rev-parse HEAD
  git branch --show-current
  cat /sys/fs/cgroup/cpu.max /sys/fs/cgroup/memory.max
} > "$LAB08_OUTPUT/environment.txt"
python3 - <<'PY' > "$LAB08_OUTPUT/source-sha256.txt"
from pathlib import Path
from hashlib import sha256
for base in ('experiments/lab-08','fixtures/lab-08'):
 for p in sorted(Path(base).rglob('*')):
  if p.is_file() and p.suffix in ('.java','.sh','.tsv','.py'):
   print(sha256(p.read_bytes()).hexdigest()+'  '+str(p))
PY
"$LAB08_JDK/bin/javac" -J-Xmx256m --release 25 -d "$LAB08_BUILD" "$LAB08_DIR"/src/*.java
python3 - "$LAB08_JDK/bin/java" "$LAB08_BUILD" "$LAB08_OUTPUT" "$LAB08_MODE" <<'PY'
import pathlib,resource,subprocess,sys,time
java,build,out,mode=sys.argv[1:];out=pathlib.Path(out)
jobs=[('probes',25,['ProbeSuite','fixtures/lab-08/expected.tsv'])]
if mode=='full':jobs.append(('load',120,['LoadProbe',str(out),'3']))
elif mode!='probes':raise SystemExit('mode must be full or probes')
with (out/'resources.tsv').open('w') as result:
 result.write('process\texit\twall_s\tuser_s\tsystem_s\tmaxrss_kib\n')
 for name,timeout,args in jobs:
  before=resource.getrusage(resource.RUSAGE_CHILDREN);start=time.monotonic()
  with (out/(name+'.log')).open('w') as stdout,(out/(name+'.stderr')).open('w') as stderr:
   cmd=[java,'-Xms32m','-Xmx256m','-cp',build]+args
   try:code=subprocess.run(cmd,stdout=stdout,stderr=stderr,timeout=timeout).returncode
   except subprocess.TimeoutExpired:code=124
  after=resource.getrusage(resource.RUSAGE_CHILDREN)
  result.write(f'{name}\t{code}\t{time.monotonic()-start:.3f}\t{after.ru_utime-before.ru_utime:.3f}\t{after.ru_stime-before.ru_stime:.3f}\t{after.ru_maxrss}\n');result.flush()
  print(f'{name} exit={code}',flush=True)
  if code:raise SystemExit(code)
(out/'status.txt').write_text('PASS: requested Java 25 probes completed; scopes and limitations in REPORT.md.\n')
PY
