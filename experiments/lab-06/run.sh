#!/usr/bin/env bash
set -euo pipefail
lab06_repo=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
cd "$lab06_repo"
lab06_jdk=${LAB06_JAVA_HOME:-${JAVA_HOME:-/workspace/qsp-onboarding/java/tools/jdk}}
if [[ ! -x "$lab06_jdk/bin/java" || ! -x "$lab06_jdk/bin/javac" ]]; then
  echo 'Set LAB06_JAVA_HOME to an existing Java 25 JDK; no installation is performed.' >&2
  exit 2
fi
lab06_version=$("$lab06_jdk/bin/javac" -version)
if [[ "$lab06_version" != javac\ 25* ]]; then echo 'Java 25 is required.' >&2; exit 2; fi
lab06_out=${1:-$(mktemp -d /tmp/lab06-results.XXXXXX)}
mkdir -p "$lab06_out"
lab06_out=$(cd "$lab06_out" && pwd)
lab06_build=$(mktemp -d /tmp/lab06-build.XXXXXX)
trap 'rm -rf -- "$lab06_build"' EXIT
{
  date -u '+UTC %Y-%m-%dT%H:%M:%SZ'
  "$lab06_jdk/bin/java" -version 2>&1
  "$lab06_jdk/bin/javac" -version
  python3 --version
  uname -srm
  printf 'JVM flags: -Xms32m -Xmx256m\nEach child JVM wall deadline: 60s\n'
  for lab06_resource in /sys/fs/cgroup/cpu.max /sys/fs/cgroup/memory.max; do
    if [[ -r "$lab06_resource" ]]; then printf '%s=' "$lab06_resource"; cat "$lab06_resource"; fi
  done
} > "$lab06_out/environment.txt"
sha256sum experiments/lab-06/src/*.java experiments/lab-06/run.sh \
  fixtures/lab-06/generate_oracle.py fixtures/lab-06/cases.tsv fixtures/lab-06/order-cases.tsv \
  > "$lab06_out/source-sha256.txt"
python3 fixtures/lab-06/generate_oracle.py --check > "$lab06_out/oracle.tsv"
"$lab06_jdk/bin/javac" --release 25 -d "$lab06_build" experiments/lab-06/src/*.java
: > "$lab06_out/resources.txt"
for lab06_probe in CoverageProbe BridgeProbe OccupationProbe PublicationProbe ScopeProbe OrderBoundProbe; do
  python3 - "$lab06_jdk/bin/java" "$lab06_build" "$lab06_probe" "$lab06_out" <<'PY'
import pathlib, resource, subprocess, sys, time
java, build, probe, output = sys.argv[1:]
out = pathlib.Path(output)
command = [java, '-Xms32m', '-Xmx256m', '-cp', build, probe]
if probe == 'BridgeProbe':
    command += ['fixtures/lab-06/order-cases.tsv']
started = time.perf_counter()
with (out / (probe + '.tsv')).open('w') as stdout, (out / (probe + '.stderr')).open('w') as stderr:
    try:
        code = subprocess.run(command, stdout=stdout, stderr=stderr, timeout=60).returncode
    except subprocess.TimeoutExpired:
        code = 124
        stderr.write('RESOURCE_LIMIT: process deadline; no completeness claim.\n')
usage = resource.getrusage(resource.RUSAGE_CHILDREN)  # Exactly one child JVM in this wrapper.
with (out / 'resources.txt').open('a') as report:
    report.write(f'{probe} elapsed_s={time.perf_counter()-started:.3f} maxrss_kib={usage.ru_maxrss} exit={code}\n')
sys.exit(code)
PY
  if [[ ! -s "$lab06_out/$lab06_probe.stderr" ]]; then rm -- "$lab06_out/$lab06_probe.stderr"; fi
done
printf 'PASS: independent fixture regeneration; Java 25 compilation; all six probes exit 0.\n' > "$lab06_out/status.txt"
printf 'Evidence written to %s\n' "$lab06_out"
