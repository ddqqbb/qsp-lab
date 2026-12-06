#!/usr/bin/env bash
set -euo pipefail
LAB_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
LAB_ROOT=$(cd "$LAB_DIR/../.." && pwd)
LAB_JDK=${LAB_JAVA_HOME:-${JAVA_HOME:-/workspace/qsp-onboarding/java/tools/jdk}}
LAB_RUN=${1:-"$LAB_ROOT/evidence/lab-03/run-$(date -u +%Y%m%dT%H%M%SZ)"}
if [[ -e "$LAB_RUN" ]]; then
  echo "Refusing to overwrite existing evidence: $LAB_RUN" >&2
  exit 2
fi
mkdir -p "$LAB_RUN"
LAB_RUN=$(cd "$LAB_RUN" && pwd)
LAB_BUILD=$(mktemp -d /tmp/lab03-build.XXXXXX)
trap 'rm -rf -- "$LAB_BUILD"' EXIT
"$LAB_JDK/bin/java" -version > "$LAB_RUN/java-version.txt" 2>&1
if ! "$LAB_JDK/bin/java" -XshowSettings:properties -version 2>&1 | grep -q 'java.specification.version = 25$'; then
  echo 'Java 25 is required; set LAB_JAVA_HOME to the JDK directory.' >&2
  exit 2
fi
{
  date -u +%Y-%m-%dT%H:%M:%SZ
  uname -a
  git -C "$LAB_ROOT" rev-parse HEAD
  git -C "$LAB_ROOT" branch --show-current
  getconf _NPROCESSORS_ONLN
  cat /sys/fs/cgroup/cpu.max /sys/fs/cgroup/memory.max 2>/dev/null || true
} > "$LAB_RUN/environment.txt"
(cd "$LAB_ROOT" && sha256sum experiments/lab-03/src/*.java experiments/lab-03/run.sh) > "$LAB_RUN/tested-files.sha256"
printf 'name\texit_code\n' > "$LAB_RUN/exits.tsv"
run() {
  local name=$1
  shift
  printf '%q ' "$@" >> "$LAB_RUN/commands.txt"
  printf '\n' >> "$LAB_RUN/commands.txt"
  local code=0
  "$@" > "$LAB_RUN/$name.log" 2>&1 || code=$?
  printf '%s\t%s\n' "$name" "$code" >> "$LAB_RUN/exits.tsv"
  if (( code != 0 )); then cat "$LAB_RUN/$name.log" >&2; exit "$code"; fi
}
run compile "$LAB_JDK/bin/javac" --release 25 -d "$LAB_BUILD" "$LAB_DIR"/src/*.java
run transport-default timeout --kill-after=2s 35s "$LAB_JDK/bin/java" -Xmx256m -cp "$LAB_BUILD" TransportProbe
run transport-disable-connect timeout --kill-after=2s 35s "$LAB_JDK/bin/java" -Xmx256m -Djdk.httpclient.disableRetryConnect=true -cp "$LAB_BUILD" TransportProbe
run transport-hardened timeout --kill-after=2s 35s "$LAB_JDK/bin/java" -Xmx256m -Djdk.httpclient.disableRetryConnect=true -Djdk.httpclient.redirects.retrylimit=1 -Djdk.httpclient.enableAllMethodRetry=false -cp "$LAB_BUILD" TransportProbe
run handoff timeout --kill-after=2s 25s "$LAB_JDK/bin/java" -Xmx256m -cp "$LAB_BUILD" HandoffProbe
run async-boundary timeout --kill-after=2s 25s "$LAB_JDK/bin/java" -Xmx256m -cp "$LAB_BUILD" AsyncBoundaryProbe
if [[ -f "$LAB_JDK/lib/src.zip" ]]; then
  python3 - "$LAB_JDK/lib/src.zip" > "$LAB_RUN/jdk-source.json" <<'PY'
import hashlib,json,sys,zipfile
paths={
 'java.net.http/module-info.java':['jdk.httpclient.disableRetryConnect','jdk.httpclient.redirects.retrylimit','jdk.httpclient.enableAllMethodRetry'],
 'java.net.http/jdk/internal/net/http/MultiExchange.java':['max_attempts =','attempts.incrementAndGet()','retryAsUnprocessed','RETRY_CONNECT ='],
 'java.net.http/jdk/internal/net/http/PlainHttpConnection.java':['canRetryConnect(Throwable','!MultiExchange.RETRY_CONNECT'],
 'java.net.http/jdk/internal/net/http/HttpClientImpl.java':['Executor exchangeExecutor','mex.responseAsync(executor)'],
 'java.base/sun/net/www/http/HttpClient.java':['retryPostProp','failedOnce','streaming']}
with zipfile.ZipFile(sys.argv[1]) as z:
 out={}
 for p,terms in paths.items():
  b=z.read(p);lines=b.decode().splitlines()
  out[p]={'sha256':hashlib.sha256(b).hexdigest(),'locations':[
   {'line':i,'text':s.strip()} for i,s in enumerate(lines,1) if any(t in s for t in terms)]}
 print(json.dumps(out,indent=2))
PY
fi
echo "Evidence: $LAB_RUN"
cat "$LAB_RUN/exits.tsv"
