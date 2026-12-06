#!/usr/bin/env bash
set -euo pipefail
umask 077
LAB_PG_BIN=${LAB_PG_BIN:-/workspace/qsp-onboarding/postgres/prefix/usr/lib/postgresql/17/bin}
LAB_PG_SHARE=${LAB_PG_SHARE:-/workspace/qsp-onboarding/postgres/prefix/usr/share/postgresql/17}
LAB_SCRIPT=$(realpath -e -- "${BASH_SOURCE[0]}")
LAB_ACTION=${1:?usage: pg.sh new|start|stop|cleanup [OWNED_RUN_DIRECTORY]}
LAB_RUN=
fail() { echo "LAB07 lifecycle: $*" >&2; exit 1; }
verify_run() {
  [[ -n "${2:-}" && ! -L "$2" ]] || fail 'missing directory or symlink rejected'
  LAB_RUN=$(realpath -e -- "$2")
  [[ "$(dirname -- "$LAB_RUN")" == /tmp && "$(basename -- "$LAB_RUN")" =~ ^lab07\.[A-Za-z0-9]+$ && -O "$LAB_RUN" ]] || fail 'directory ownership/path rejected'
  [[ -f "$LAB_RUN/.lab07-owner" && ! -L "$LAB_RUN/.lab07-owner" && -O "$LAB_RUN/.lab07-owner" ]] || fail 'owner marker missing'
  [[ "$(cat "$LAB_RUN/.lab07-owner")" == "LAB07:$(id -u):$(basename -- "$LAB_RUN")" ]] || fail 'owner marker mismatch'
  [[ ! -L "$LAB_RUN/pgdata" && ! -L "$LAB_RUN/socket" ]] || fail 'data/socket symlink rejected'
}
verify_process() {
  [[ -f "$LAB_RUN/pgdata/postmaster.pid" ]] || fail 'owned postmaster PID file missing'
  python3 - "$LAB_RUN" "$LAB_PG_BIN/postgres" <<'PY'
import json,os,pathlib,sys
run=pathlib.Path(sys.argv[1]);data=run/'pgdata';lines=(data/'postmaster.pid').read_text().splitlines()
assert len(lines)>=4 and lines[0].isdigit(), 'invalid postmaster PID file'
pid=int(lines[0]);proc=pathlib.Path('/proc',str(pid))
assert pid>1 and proc.exists() and proc.stat().st_uid==os.getuid(), 'PID not owned/live'
assert pathlib.Path(lines[1]).resolve()==data.resolve(), 'PID file PGDATA mismatch'
args=(proc/'cmdline').read_bytes().split(b'\0')
assert str(data).encode() in args and b'-D' in args, 'process PGDATA argument mismatch'
assert (proc/'exe').resolve()==pathlib.Path(sys.argv[2]).resolve(), 'process executable mismatch'
ticks=(proc/'stat').read_text().rsplit(')',1)[1].split()[19]
identity=run/'process.json'
if identity.exists():
 saved=json.loads(identity.read_text())
 assert saved=={'pid':pid,'ticks':ticks,'pgdata':str(data)}, 'PID lifetime identity changed'
else:
 identity.write_text(json.dumps({'pid':pid,'ticks':ticks,'pgdata':str(data)}))
PY
}
load_connection() {
  [[ -f "$LAB_RUN/connection.env" && ! -L "$LAB_RUN/connection.env" && -O "$LAB_RUN/connection.env" ]] || fail 'connection descriptor rejected'
  # Generated in this marked private directory; contains paths/identities, no password.
  source "$LAB_RUN/connection.env"
  [[ "$PGHOST" == 127.0.0.1 && "$PGPORT" =~ ^[0-9]+$ && "$PGUSER" == lab07_owner && "$PGDATABASE" == postgres
     && "$PGPASSFILE" == "$LAB_RUN/.pgpass" && -O "$PGPASSFILE" && ! -L "$PGPASSFILE" ]] || fail 'connection descriptor mismatch'
  [[ "$(stat -c %a -- "$PGPASSFILE")" == 600 ]] || fail 'password file mode is not 0600'
  export PGCONNECT_TIMEOUT=3
}
start_run() {
  load_connection
  if [[ -e "$LAB_RUN/pgdata/postmaster.pid" ]]; then
    verify_process
  else
    rm -f -- "$LAB_RUN/process.json"
    timeout --kill-after=3s 22s "$LAB_PG_BIN/pg_ctl" -D "$LAB_RUN/pgdata" -l "$LAB_RUN/server.log" -w -t 18 start >&2
    verify_process
  fi
  timeout --kill-after=2s 6s "$LAB_PG_BIN/pg_isready" -q -t 3
  local identity
  identity=$(timeout --kill-after=2s 6s "$LAB_PG_BIN/psql" -X -At -v ON_ERROR_STOP=1 -c "SELECT current_database() || ':' || current_user")
  [[ "$identity" == postgres:lab07_owner ]] || fail 'server identity mismatch'
}
stop_run() {
  if [[ -e "$LAB_RUN/pgdata/postmaster.pid" ]]; then
    verify_process
    timeout --kill-after=2s 18s "$LAB_PG_BIN/pg_ctl" -D "$LAB_RUN/pgdata" -m fast -w -t 14 stop >&2
    [[ ! -e "$LAB_RUN/pgdata/postmaster.pid" ]] || fail 'postmaster PID still present'
  fi
  rm -f -- "$LAB_RUN/process.json"
}
case "$LAB_ACTION" in
  new)
    [[ "$(id -u)" != 0 ]] || fail 'PostgreSQL must run as non-root'
    [[ -x "$LAB_PG_BIN/initdb" && -x "$LAB_PG_BIN/pg_ctl" && -d "$LAB_PG_SHARE" ]] || fail 'configured PostgreSQL tools unavailable'
    LAB_RUN=$(mktemp -d /tmp/lab07.XXXXXXXX)
    printf 'LAB07:%s:%s\n' "$(id -u)" "$(basename -- "$LAB_RUN")" > "$LAB_RUN/.lab07-owner"
    trap 'code=$?; if ((code != 0)); then bash "$LAB_SCRIPT" cleanup "$LAB_RUN" >&2 || echo "Owned resource retained after cleanup refusal: $LAB_RUN" >&2; fi; exit "$code"' EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM
    mkdir -m 700 "$LAB_RUN/socket"
    python3 - "$LAB_RUN/password" <<'PY'
import pathlib,secrets,sys
pathlib.Path(sys.argv[1]).write_text(secrets.token_hex(24)+'\n')
PY
    chmod 600 "$LAB_RUN/password"
    timeout --kill-after=3s 30s "$LAB_PG_BIN/initdb" -D "$LAB_RUN/pgdata" -L "$LAB_PG_SHARE" \
      --username=lab07_owner --pwfile="$LAB_RUN/password" --auth-local=scram-sha-256 \
      --auth-host=scram-sha-256 --encoding=UTF8 --locale=C > "$LAB_RUN/initdb.log" 2>&1
    LAB_PORT=$(python3 - <<'PY'
import socket
reserved={22,8000,8001,8080,8081,8082,8083,8085,9222,31460,50002}
for _ in range(32):
 with socket.socket() as s:
  s.bind(('127.0.0.1',0));port=s.getsockname()[1]
  if port not in reserved:
   print(port);break
else: raise RuntimeError('no suitable ephemeral port')
PY
)
    cat >> "$LAB_RUN/pgdata/postgresql.conf" <<EOF
listen_addresses = '127.0.0.1'
port = $LAB_PORT
unix_socket_directories = '$LAB_RUN/socket'
unix_socket_permissions = 0700
password_encryption = 'scram-sha-256'
shared_buffers = '32MB'
work_mem = '2MB'
max_connections = 20
jit = off
fsync = on
synchronous_commit = on
log_statement = 'none'
log_min_error_statement = 'panic'
log_error_verbosity = 'terse'
log_line_prefix = '%m [%p] '
EOF
    python3 - "$LAB_RUN" "$LAB_PORT" <<'PY'
import pathlib,sys
run=pathlib.Path(sys.argv[1]);port=sys.argv[2]
secret=(run/'password').read_text().strip()
(run/'.pgpass').write_text(f'127.0.0.1:{port}:postgres:lab07_owner:{secret}\n')
(run/'password').unlink()
PY
    chmod 600 "$LAB_RUN/.pgpass"
    printf 'export PGHOST=127.0.0.1\nexport PGPORT=%q\nexport PGUSER=lab07_owner\nexport PGDATABASE=postgres\nexport PGPASSFILE=%q\n' \
      "$LAB_PORT" "$LAB_RUN/.pgpass" > "$LAB_RUN/connection.env"
    start_run
    printf '%s\n' "$LAB_RUN"
    trap - EXIT
    ;;
  start) verify_run "$@"; start_run ;;
  stop) verify_run "$@"; stop_run ;;
  cleanup)
    verify_run "$@"; stop_run
    # No global PG stop/prune; only the checked, marked task directory is removed.
    rm -rf -- "$LAB_RUN"
    ;;
  *) fail 'unknown action' ;;
esac
