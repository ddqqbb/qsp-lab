#!/usr/bin/env bash
set -euo pipefail
umask 077
LAB12_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
if [[ -f /workspace/qsp-onboarding/java/activate.sh ]]; then
  source /workspace/qsp-onboarding/java/activate.sh
fi
LAB12_BUILD="$(mktemp -d /tmp/lab12-build.XXXXXXXX)"
trap 'rm -rf -- "$LAB12_BUILD"' EXIT
java -version
javac -encoding UTF-8 -d "$LAB12_BUILD" "$LAB12_DIR"/src/lab12/*.java
timeout 60s java -cp "$LAB12_BUILD" lab12.Checks
