#!/usr/bin/env bash
set -euo pipefail
repo=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$repo"
lab05_jdk=${LAB05_JAVA_HOME:-${JAVA_HOME:-/workspace/qsp-onboarding/java/tools/jdk}}
java_bin="$lab05_jdk/bin/java"
javac_bin="$lab05_jdk/bin/javac"
if [[ ! -x "$java_bin" || ! -x "$javac_bin" ]]; then
  echo 'Set LAB05_JAVA_HOME to an existing Java 25 JDK; this runner installs nothing.' >&2
  exit 2
fi
if ! "$java_bin" -version 2>&1 | head -1 | grep -Eq 'version "25[.\"]'; then
  echo 'Java 25 is required.' >&2
  exit 2
fi
lab05_out=${1:-$(mktemp -d /tmp/lab05-results.XXXXXX)}
mkdir -p "$lab05_out"
lab05_out=$(cd "$lab05_out" && pwd)
lab05_build=$(mktemp -d /tmp/lab05-build.XXXXXX)
trap 'rm -rf -- "$lab05_build"' EXIT
{
  date -u '+UTC %Y-%m-%dT%H:%M:%SZ'
  "$java_bin" -version 2>&1
  "$javac_bin" -version
  python3 --version
  uname -srm
  printf 'JVM flags: -Xms32m -Xmx256m\nPer-probe wall deadline: 60s\n'
  for file in /sys/fs/cgroup/cpu.max /sys/fs/cgroup/memory.max; do
    if [[ -r "$file" ]]; then printf '%s=' "$file"; cat "$file"; fi
  done
} > "$lab05_out/environment.txt"
sha256sum experiments/lab-05/src/*.java experiments/lab-05/run.sh \
  fixtures/lab-05/generate_oracle.py fixtures/lab-05/cases.tsv > "$lab05_out/source-sha256.txt"
python3 fixtures/lab-05/generate_oracle.py --check > "$lab05_out/oracle.tsv"
"$javac_bin" --release 25 -d "$lab05_build" experiments/lab-05/src/*.java
: > "$lab05_out/resources.txt"
for probe in ClosureLab AllocationProbe DependencyProbe EvidenceProbe; do
  python3 - "$java_bin" "$lab05_build" "$probe" "$lab05_out" <<'PY'
import pathlib, resource, subprocess, sys, time
java, build, probe, output = sys.argv[1:]
out = pathlib.Path(output)
start = time.perf_counter()
with (out / (probe + '.tsv')).open('w') as stdout, (out / (probe + '.stderr')).open('w') as stderr:
    try:
        result = subprocess.run([java, '-Xms32m', '-Xmx256m', '-cp', build, probe],
                                stdout=stdout, stderr=stderr, timeout=60)
        code = result.returncode
    except subprocess.TimeoutExpired:
        code = 124
        stderr.write('RESOURCE_LIMIT: 60-second process deadline; no completeness claim.\n')
usage = resource.getrusage(resource.RUSAGE_CHILDREN)  # This wrapper has exactly one child JVM.
with (out / 'resources.txt').open('a') as report:
    report.write(f'{probe} elapsed_s={time.perf_counter()-start:.3f} maxrss_kib={usage.ru_maxrss} exit={code}\n')
sys.exit(code)
PY
  if [[ ! -s "$lab05_out/$probe.stderr" ]]; then rm -- "$lab05_out/$probe.stderr"; fi
done
printf 'PASS: oracle byte regeneration, Java 25 compile, four probes exit 0.\n' > "$lab05_out/status.txt"
printf 'Evidence written to %s\n' "$lab05_out"
