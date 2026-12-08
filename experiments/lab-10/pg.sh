#!/usr/bin/env bash
# Only fresh LAB-10 owned clusters. Never attaches to a pre-existing server.
set -euo pipefail
umask 077
action=${1:?start|stop}
run=${2:?private absolute run directory}
pgbin=${LAB10_PGBIN:-/workspace/qsp-onboarding/postgres/prefix/usr/lib/postgresql/17/bin}
share=${LAB10_PGSHARE:-/workspace/qsp-onboarding/postgres/prefix/usr/share/postgresql/17}
[[ "$run" == /* && "$run" != / && ! -L "$run" && $(id -u) != 0 ]]
if [[ "$action" == start ]]; then
  mkdir -m 700 "$run"
  printf '%s\n' "lab10:$(id -u):$run" > "$run/owner"
  mkdir -m 700 "$run/socket"
  python3 - "$run" <<'PY'
import pathlib,secrets,socket,sys
r=pathlib.Path(sys.argv[1])
with socket.socket() as s:
 s.bind(('127.0.0.1',0)); port=s.getsockname()[1]
(r/'port').write_text(str(port))
(r/'password').write_text(secrets.token_urlsafe(32)+'\n')
PY
  "$pgbin/initdb" -D "$run/data" -L "$share" --username=lab10 --pwfile="$run/password" --auth-local=scram-sha-256 --auth-host=scram-sha-256 --encoding=UTF8 --locale=C > "$run/init.log" 2>&1
  port=$(cat "$run/port")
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
  python3 - "$run" <<'PY'
import pathlib,sys
r=pathlib.Path(sys.argv[1]);p=(r/'port').read_text();pw=(r/'password').read_text().strip()
(r/'db.properties').write_text(f'url=jdbc:postgresql://127.0.0.1:{p}/postgres?sslmode=disable&gssEncMode=disable&preferQueryMode=simple&socketTimeout=10\nuser=lab10\npassword={pw}\nport={p}\n')
(r/'password').unlink()
PY
  "$pgbin/pg_ctl" -D "$run/data" -l "$run/server.log" -w -t 20 start
elif [[ "$action" == stop ]]; then
  [[ -d "$run" && -O "$run" && $(cat "$run/owner") == "lab10:$(id -u):$run" ]]
  if [[ -f "$run/data/postmaster.pid" ]]; then
    python3 - "$run" <<'PY'
import pathlib,sys,os
r=pathlib.Path(sys.argv[1]);p=(r/'data/postmaster.pid').read_text().splitlines()
assert p[1]==str(r/'data')
proc=pathlib.Path('/proc')/p[0]
assert proc.stat().st_uid==os.getuid()
a=(proc/'cmdline').read_bytes().split(b'\0')
assert str(r/'data').encode() in a and any(x.endswith(b'/postgres') for x in a)
PY
    "$pgbin/pg_ctl" -D "$run/data" -m fast -w -t 20 stop
  fi
else
  exit 2
fi
