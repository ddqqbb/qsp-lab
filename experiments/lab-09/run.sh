#!/usr/bin/env bash
# LAB-09 only: reuse tools; own a fresh native PostgreSQL cluster under /tmp.
set -euo pipefail
umask 077
script_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
lab09_java=${LAB09_JAVA_HOME:-/workspace/qsp-onboarding/java/tools/jdk}
lab09_pg=${LAB09_PG_ROOT:-/workspace/qsp-onboarding/postgres/prefix/usr}
lab09_jdbc=${LAB09_JDBC_JAR:-/workspace/qsp-onboarding/java/m2/org/postgresql/postgresql/42.7.8/postgresql-42.7.8.jar}
export PATH="$lab09_java/bin:$lab09_pg/lib/postgresql/17/bin:$PATH"
export LAB09_JDBC_JAR="$lab09_jdbc"
action=${1:-help}

verify_run() {
  run=$(realpath -e -- "${2:?run directory required}")
  [[ "$run" == /tmp/lab09-pg.* && "$(dirname -- "$run")" == /tmp && -O "$run" && ! -L "$2" ]]
  [[ "$(cat "$run/.lab09-owner")" == "$(id -u):$(basename "$run")" ]]
  source "$run/connection.env"
}
verify_process() {
  [[ -f "$run/data/postmaster.pid" ]] || return 1
  local pid
  pid=$(head -n1 "$run/data/postmaster.pid")
  [[ "$pid" =~ ^[0-9]+$ && -d "/proc/$pid" ]]
  [[ "$(sed -n '2p' "$run/data/postmaster.pid")" == "$run/data" ]]
  [[ "$(stat -c %u "/proc/$pid")" == "$(id -u)" ]]
  python3 - "$pid" "$run/data" <<'PY'
import pathlib,sys
args=pathlib.Path('/proc',sys.argv[1],'cmdline').read_bytes().split(b'\0')
assert sys.argv[2].encode() in args and any(a.endswith(b'/postgres') for a in args)
PY
}
start_run() {
  if [[ -f "$run/data/postmaster.pid" ]]; then
    verify_process || { echo 'Unverified existing PID: refusing to act' >&2; exit 1; }
  else
    pg_ctl -D "$run/data" -l "$run/server.log" -w -t 20 start >&2
  fi
  pg_isready -q -t 2
  [[ "$(psql -X -At -v ON_ERROR_STOP=1 -c 'SELECT current_database()')" == lab09 ]]
}
stop_run() {
  if [[ -f "$run/data/postmaster.pid" ]]; then
    verify_process || { echo 'Unverified existing PID: refusing to stop' >&2; exit 1; }
    pg_ctl -D "$run/data" -m fast -w -t 20 stop >&2
  fi
}
case "$action" in
  new)
    [[ "$(id -u)" != 0 ]]
    [[ "$(javac -version 2>&1)" == 'javac 25'* ]]
    [[ -r "$lab09_jdbc" ]]
    run=$(mktemp -d /tmp/lab09-pg.XXXXXXXX)
    printf '%s:%s\n' "$(id -u)" "$(basename "$run")" > "$run/.lab09-owner"
    trap 'rc=$?; if ((rc != 0)); then stop_run || true; printf "Failed owned run retained for diagnosis: %s\n" "$run" >&2; fi; exit "$rc"' EXIT
    mkdir "$run/socket" "$run/classes"
    port=$(python3 - <<'PY'
import socket
with socket.socket() as s:
    s.bind(('127.0.0.1',0)); print(s.getsockname()[1])
PY
)
    python3 - "$run" "$port" <<'PY'
import pathlib,secrets,sys
r=pathlib.Path(sys.argv[1]); pw=secrets.token_urlsafe(32)
(r/'password').write_text(pw+'\n')
(r/'.pgpass').write_text(f'127.0.0.1:{sys.argv[2]}:*:lab09:{pw}\n')
PY
    initdb -D "$run/data" -L "$lab09_pg/share/postgresql/17" --username=lab09 --pwfile="$run/password" --auth-local=scram-sha-256 --auth-host=scram-sha-256 --encoding=UTF8 --locale=C > "$run/initdb.log" 2>&1
    cat >> "$run/data/postgresql.conf" <<EOF
listen_addresses = '127.0.0.1'
port = $port
unix_socket_directories = '$run/socket'
unix_socket_permissions = 0700
shared_buffers = '32MB'
max_connections = 20
jit = off
fsync = on
synchronous_commit = on
full_page_writes = on
EOF
    printf 'export PGHOST=127.0.0.1\nexport PGPORT=%q\nexport PGUSER=lab09\nexport PGDATABASE=postgres\nexport PGPASSFILE=%q\nexport LAB09_PASSWORD_FILE=%q\nexport LAB09_RUN=%q\nexport LAB09_JDBC_URL=%q\n' "$port" "$run/.pgpass" "$run/password" "$run" "jdbc:postgresql://127.0.0.1:$port/lab09" > "$run/connection.env"
    source "$run/connection.env"
    pg_ctl -D "$run/data" -l "$run/server.log" -w -t 20 start >&2
    createdb lab09
    printf 'export PGDATABASE=lab09\n' >> "$run/connection.env"
    source "$run/connection.env"
    start_run
    printf '%s\n' "$run"
    trap - EXIT
    ;;
  start) verify_run "$@"; start_run ;;
  stop) verify_run "$@"; stop_run ;;
  check)
    verify_run "$@"; verify_process
    java -version 2>&1
    javac -version
    postgres --version
    sha256sum "$lab09_jdbc"
    psql -X -At -v ON_ERROR_STOP=1 -c "SELECT current_database(),current_user,current_setting('server_version'),current_setting('data_directory'),current_setting('port'),current_setting('listen_addresses'),current_setting('fsync'),current_setting('synchronous_commit'),current_setting('full_page_writes'),0.1::numeric+0.2::numeric"
    ;;
  compile)
    verify_run "$@"
    mapfile -t sources < <(rg --files "$script_dir" -g '*.java' | sort)
    [[ ${#sources[@]} -gt 0 ]]
    javac --release 25 -cp "$lab09_jdbc" -d "$run/classes" "${sources[@]}"
    ;;
  java)
    verify_run "$@"; shift 2
    exec java -ea -cp "$run/classes:$lab09_jdbc" "$@"
    ;;
  *)
    echo 'Usage: bash run.sh new | start RUN | stop RUN | check RUN | compile RUN | java RUN MAIN [ARGS...]'
    echo 'Source RUN/connection.env before psql or Java; password remains only in private runtime files.'
    ;;
esac
