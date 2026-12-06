#!/usr/bin/env bash
set -euo pipefail
LAB_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
LAB_ROOT=$(cd "$LAB_DIR/../.." && pwd)
LAB_JDK=${LAB_JAVA_HOME:-${JAVA_HOME:-/workspace/qsp-onboarding/java/tools/jdk}}
LAB_RUN=${1:-"$LAB_ROOT/evidence/lab-04/run-$(date -u +%Y%m%dT%H%M%SZ)"}
if [[ -e "$LAB_RUN" ]]; then echo "Refusing to overwrite evidence: $LAB_RUN" >&2; exit 2; fi
mkdir -p "$LAB_RUN"
LAB_RUN=$(cd "$LAB_RUN" && pwd)
LAB_BUILD=$(mktemp -d /tmp/lab04-build.XXXXXX)
trap 'rm -rf -- "$LAB_BUILD"' EXIT
"$LAB_JDK/bin/java" -version > "$LAB_RUN/java-version.txt" 2>&1
"$LAB_JDK/bin/java" -XshowSettings:properties -version > "$LAB_BUILD/settings" 2>&1
if ! grep -q 'java.specification.version = 25$' "$LAB_BUILD/settings"; then
  echo 'Java 25 required; set LAB_JAVA_HOME.' >&2; exit 2
fi
{
  date -u +%Y-%m-%dT%H:%M:%SZ
  uname -srmo
  git -C "$LAB_ROOT" rev-parse HEAD
  git -C "$LAB_ROOT" branch --show-current
  python3 --version
  cat /sys/fs/cgroup/cpu.max /sys/fs/cgroup/memory.max 2>/dev/null || true
} > "$LAB_RUN/environment.txt"
(cd "$LAB_ROOT" && sha256sum experiments/lab-04/src/*.java experiments/lab-04/run.sh fixtures/lab-04/*) > "$LAB_RUN/tested-files.sha256"
printf 'command\texit_code\n' > "$LAB_RUN/exits.tsv"
run() {
  local name=$1
  shift
  local first=1 argument
  for argument in "$@"; do
    if (( first )); then first=0; else printf ' ' >> "$LAB_RUN/commands.txt"; fi
    printf '%q' "$argument" >> "$LAB_RUN/commands.txt"
  done
  printf '\n' >> "$LAB_RUN/commands.txt"
  local code=0
  "$@" > "$LAB_RUN/$name.log" 2>&1 || code=$?
  printf '%s\t%s\n' "$name" "$code" >> "$LAB_RUN/exits.tsv"
  if (( code != 0 )); then cat "$LAB_RUN/$name.log" >&2; exit "$code"; fi
}
run oracle timeout --kill-after=2s 30s python3 "$LAB_ROOT/fixtures/lab-04/oracle.py" --check
run compile "$LAB_JDK/bin/javac" --release 25 -d "$LAB_BUILD" "$LAB_DIR"/src/*.java
run solver timeout --kill-after=2s 45s "$LAB_JDK/bin/java" -Xmx256m -cp "$LAB_BUILD" SolverProbe "$LAB_ROOT/fixtures/lab-04/cases.tsv"
run fees timeout --kill-after=2s 30s "$LAB_JDK/bin/java" -Xmx256m -cp "$LAB_BUILD" FeeBoundsProbe
echo "Evidence: $LAB_RUN"
cat "$LAB_RUN/exits.tsv"
