#!/usr/bin/env bash
set -euo pipefail
umask 077
LAB11_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
# Reuse the reviewed environment; do not reinstall tools or touch an existing database.
if [[ -f /workspace/qsp-onboarding/java/activate.sh ]]; then
  source /workspace/qsp-onboarding/java/activate.sh
fi
LAB11_LIFECYCLE="${LAB11_PG_LIFECYCLE:-/workspace/qsp-onboarding/postgres/lifecycle.sh}"
if [[ -f /workspace/qsp-onboarding/postgres/env.sh ]]; then
  source /workspace/qsp-onboarding/postgres/env.sh
fi
LAB11_DRIVER="${LAB11_JDBC_JAR:-/workspace/qsp-onboarding/java/m2/org/postgresql/postgresql/42.7.8/postgresql-42.7.8.jar}"
[[ -f "$LAB11_DRIVER" && -x "$LAB11_LIFECYCLE" ]] || {
  echo 'Requires PostgreSQL 17 lifecycle helper and pgjdbc 42.7.8; see REPORT.md' >&2
  exit 2
}
LAB11_BUILD="$(mktemp -d /tmp/lab11-build.XXXXXXXX)"
LAB11_RUN=''
cleanup() {
  LAB11_EXIT=$?
  if [[ -n "$LAB11_RUN" ]]; then
    bash "$LAB11_LIFECYCLE" cleanup "$LAB11_RUN" || LAB11_EXIT=1
  fi
  rm -rf -- "$LAB11_BUILD"
  echo "LAB11_EXIT=$LAB11_EXIT"
  exit "$LAB11_EXIT"
}
trap cleanup EXIT
java -version
postgres --version
sha256sum "$LAB11_DRIVER"
javac -encoding UTF-8 -cp "$LAB11_DRIVER" -d "$LAB11_BUILD" "$LAB11_DIR"/src/lab11/*.java
LAB11_RUN="$(bash "$LAB11_LIFECYCLE" new)"
source "$LAB11_RUN/connection.env"
psql -X -q -v ON_ERROR_STOP=1 -f "$LAB11_DIR/sql/schema.sql"
timeout 90s java -cp "$LAB11_BUILD:$LAB11_DRIVER" lab11.Checks "$LAB11_DIR/sql/fixture.sql"
