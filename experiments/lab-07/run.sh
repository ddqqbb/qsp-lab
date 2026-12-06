#!/usr/bin/env bash
set -euo pipefail
umask 077
LAB_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
LAB_ROOT=$(cd "$LAB_DIR/../.." && pwd)
# 150 s work deadline + at most 25 s forced-cleanup grace; do not run unbounded.
if [[ "${LAB07_BOUNDED_CHILD:-}" != 1 ]]; then
  exec timeout --kill-after=25s 150s env LAB07_BOUNDED_CHILD=1 bash "$LAB_DIR/run.sh" "$@"
fi
LAB_JDK=${LAB_JAVA_HOME:-/workspace/qsp-onboarding/java/tools/jdk}
LAB_PG_BIN=${LAB_PG_BIN:-/workspace/qsp-onboarding/postgres/prefix/usr/lib/postgresql/17/bin}
LAB_JDBC=${LAB_JDBC_JAR:-/workspace/qsp-onboarding/java/m2/org/postgresql/postgresql/42.7.8/postgresql-42.7.8.jar}
LAB_EVIDENCE=${1:-"$LAB_ROOT/evidence/lab-07/run-$(date -u +%Y%m%dT%H%M%SZ)-$$"}
[[ ! -e "$LAB_EVIDENCE" ]] || { echo 'Refusing to overwrite evidence directory' >&2; exit 2; }
mkdir -p -- "$LAB_EVIDENCE"
LAB_EVIDENCE=$(realpath -e -- "$LAB_EVIDENCE")
LAB_CLUSTER=
LAB_BUILD=$(mktemp -d /tmp/lab07-build.XXXXXXXX)
cd "$LAB_ROOT"
printf 'command\texit_code\n' > "$LAB_EVIDENCE/exits.tsv"
capture() {
  local name=$1 output=$2 code=0
  shift 2
  python3 - "$LAB_EVIDENCE/commands.jsonl" "$name" "$@" <<'PY'
import json,pathlib,sys
with pathlib.Path(sys.argv[1]).open('a') as f: f.write(json.dumps({'name':sys.argv[2],'argv':sys.argv[3:]})+'\n')
PY
  "$@" > "$LAB_EVIDENCE/$output" 2> "$LAB_EVIDENCE/$name.stderr" || code=$?
  printf '%s\t%s\n' "$name" "$code" >> "$LAB_EVIDENCE/exits.tsv"
  return "$code"
}
finish() {
  local code=$? clean=0 stopped=0
  trap - EXIT INT TERM
  set +e
  if [[ -n "$LAB_CLUSTER" ]]; then
    bash "$LAB_DIR/pg.sh" stop "$LAB_CLUSTER" >> "$LAB_EVIDENCE/lifecycle.log" 2>&1 || { clean=$?; stopped=1; }
    # Keep only bounded, reviewed event classes; never copy PGDATA/auth config.
    python3 - "$LAB_CLUSTER" "$LAB_EVIDENCE" <<'PY'
import pathlib,sys
run,out=map(pathlib.Path,sys.argv[1:])
passfile=run/'.pgpass';secret=passfile.read_text().strip().rsplit(':',1)[-1] if passfile.exists() else ''
events=('database system is ready to accept connections','received fast shutdown request',
 'database system is shut down','database system was shut down at','aborting any active transactions',
 'unexpected EOF on client connection','could not receive data from client',
 'terminating connection due to administrator command')
log=run/'server.log'
lines=[s for s in log.read_text().splitlines() if any(e in s for e in events)] if log.exists() else []
(out/'server-events.log').write_text('\n'.join(lines[:100])+'\n')
if secret:
 for p in out.iterdir():
  if p.is_file():
   text=p.read_text()
   if secret in text: p.write_text(text.replace(secret,'[REDACTED_SYNTHETIC_PASSWORD]'))
PY
    local sanitize=$?
    if ((sanitize != 0)); then clean=$sanitize; fi
    if ((stopped == 0)); then
      bash "$LAB_DIR/pg.sh" cleanup "$LAB_CLUSTER" >> "$LAB_EVIDENCE/lifecycle.log" 2>&1 || clean=$?
    else
      printf 'RETAINED after failed stop: %s\n' "$LAB_CLUSTER" >> "$LAB_EVIDENCE/lifecycle.log"
    fi
    printf 'owned_cluster_cleanup\t%s\n' "$clean" >> "$LAB_EVIDENCE/exits.tsv"
  fi
  rm -rf -- "$LAB_BUILD"
  if ((code == 0 && clean != 0)); then code=$clean; fi
  printf 'suite\t%s\n' "$code" >> "$LAB_EVIDENCE/exits.tsv"
  echo "Evidence: $LAB_EVIDENCE"
  exit "$code"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
[[ -x "$LAB_JDK/bin/javac" && -x "$LAB_PG_BIN/psql" && -f "$LAB_JDBC" ]] || { echo 'Required existing JDK/PG/JDBC unavailable' >&2; exit 2; }
"$LAB_JDK/bin/java" -version > "$LAB_EVIDENCE/java-version.txt" 2>&1
"$LAB_PG_BIN/psql" --version > "$LAB_EVIDENCE/postgres-version.txt"
{
  date -u +%Y-%m-%dT%H:%M:%SZ
  uname -a
  git rev-parse HEAD
  git branch --show-current
  cat /sys/fs/cgroup/cpu.max /sys/fs/cgroup/memory.max 2>/dev/null || true
} > "$LAB_EVIDENCE/environment.txt"
sha256sum "$LAB_JDBC" > "$LAB_EVIDENCE/jdbc.sha256"
python3 - "$LAB_ROOT" > "$LAB_EVIDENCE/tested-files.sha256" <<'PY'
import hashlib,pathlib,sys
root=pathlib.Path(sys.argv[1]);paths=[]
for base in ('experiments/lab-07','fixtures/lab-07'):
 paths += [p for p in (root/base).rglob('*') if p.is_file() and p.suffix in ('.java','.sql','.tsv','.sh')]
for p in sorted(paths): print(hashlib.sha256(p.read_bytes()).hexdigest()+'  '+str(p.relative_to(root)))
PY
capture compile compile.log timeout --kill-after=3s 25s "$LAB_JDK/bin/javac" -J-Xmx256m --release 25 \
  -cp "$LAB_JDBC" -d "$LAB_BUILD" "$LAB_DIR"/src/*.java
LAB_CLUSTER=$(bash "$LAB_DIR/pg.sh" new 2> "$LAB_EVIDENCE/lifecycle.log")
printf 'owned_cluster_start\t0\n' >> "$LAB_EVIDENCE/exits.tsv"
source "$LAB_CLUSTER/connection.env"
export PGCONNECT_TIMEOUT=3
capture pg-settings pg-settings.tsv timeout --kill-after=2s 8s "$LAB_PG_BIN/psql" -X -At -F $'\t' -v ON_ERROR_STOP=1 \
  -c "SELECT name,setting FROM pg_settings WHERE name IN ('server_version','listen_addresses','port','shared_buffers','max_connections','fsync','synchronous_commit') ORDER BY name"
capture java run.tsv timeout --kill-after=5s 90s "$LAB_JDK/bin/java" -Xmx256m \
  -cp "$LAB_BUILD:$LAB_JDBC" Lab07 "$LAB_ROOT/fixtures/lab-07/expected.tsv"
capture readback db-readback.tsv timeout --kill-after=2s 10s "$LAB_PG_BIN/psql" -X -qAt -F $'\t' -v ON_ERROR_STOP=1 \
  -f "$LAB_DIR/sql/state-dump.sql"
bash "$LAB_DIR/pg.sh" stop "$LAB_CLUSTER" >> "$LAB_EVIDENCE/lifecycle.log" 2>&1
printf 'normal_stop\t0\n' >> "$LAB_EVIDENCE/exits.tsv"
bash "$LAB_DIR/pg.sh" start "$LAB_CLUSTER" >> "$LAB_EVIDENCE/lifecycle.log" 2>&1
printf 'normal_restart\t0\n' >> "$LAB_EVIDENCE/exits.tsv"
capture restart-readback db-readback-after-restart.tsv timeout --kill-after=2s 10s "$LAB_PG_BIN/psql" -X -qAt -F $'\t' -v ON_ERROR_STOP=1 \
  -f "$LAB_DIR/sql/state-dump.sql"
cmp -s "$LAB_EVIDENCE/db-readback.tsv" "$LAB_EVIDENCE/db-readback-after-restart.tsv"
printf 'restart_readback_equal\t0\n' >> "$LAB_EVIDENCE/exits.tsv"
