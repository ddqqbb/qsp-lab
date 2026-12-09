#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$0")"
onboarding="${QSP_ONBOARDING_ROOT:-/workspace/qsp-onboarding}"
# Reuse the published toolchain and verified native-PG lifecycle; never install or attach to an old DB.
source "$onboarding/java/activate.sh"
source "$onboarding/postgres/env.sh"
life="$onboarding/postgres/lifecycle.sh"
lab14_run="$(bash "$life" new)"
finish() {
  local result=$?
  if bash "$life" cleanup "$lab14_run"; then
    echo 'owned PostgreSQL cleanup: PASS'
  else
    echo 'owned PostgreSQL cleanup: FAIL'
    result=1
  fi
  echo "LAB-14 exit=$result"
  exit "$result"
}
trap finish EXIT
source "$lab14_run/connection.env"
export QSP_JDBC_URL="jdbc:postgresql://127.0.0.1:$PGPORT/$PGDATABASE"
echo 'LAB-14: local synthetic data only; native PostgreSQL, one JVM with independent connections'
java -version
mvn -version
psql -X -At -v ON_ERROR_STOP=1 -c 'SELECT version(); SHOW fsync; SHOW synchronous_commit;'
echo 'COMMAND: mvn -o -B -ntp -s <published-settings> clean verify'
timeout --kill-after=5s 180s mvn -o -B -ntp -s "$onboarding/java/runtime/settings.xml" clean verify
