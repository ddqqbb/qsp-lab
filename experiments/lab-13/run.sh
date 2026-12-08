#!/usr/bin/env bash
set -euo pipefail
umask 077
LAB13_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
if [[ -f /workspace/qsp-onboarding/java/activate.sh ]]; then
  source /workspace/qsp-onboarding/java/activate.sh
fi
LAB13_BUILD=$(mktemp -d /tmp/lab13-build.XXXXXXXX)
trap 'rm -rf -- "$LAB13_BUILD"' EXIT
java -version
javac -encoding UTF-8 -d "$LAB13_BUILD" "$LAB13_DIR"/src/lab13/*.java
timeout 60s java -cp "$LAB13_BUILD" lab13.Checks
