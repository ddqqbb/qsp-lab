#!/usr/bin/env bash
# Fresh, bounded, synthetic LAB-10 only. No network, package install, git write or Docker.
set -euo pipefail
umask 077
ulimit -c 0
base=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
out=${1:?usage: run.sh ABSOLUTE_NEW_EVIDENCE_DIRECTORY}
[[ "$out" == /* && ! -e "$out" ]]
mkdir -m 700 "$out"
jdk=${LAB10_JDK:-/workspace/qsp-onboarding/java/tools/jdk}
jdbc=${LAB10_JDBC:-/workspace/qsp-onboarding/java/m2/org/postgresql/postgresql/42.7.8/postgresql-42.7.8.jar}
printf '%s  %s\n' 2a32a9dcbc42d67a50ad3a0de5efd102c8d2be46720045f2cbd6689f160ab7c7 "$jdbc" | sha256sum --check --status
run=$(mktemp -d /workspace/lab10-run.XXXXXXXX)
printf '%s\n' "lab10:$(id -u):$run" > "$run/owner"
mkdir -m 700 "$run/build"
started=false
finish() {
  rc=$?
  if [[ "$started" == true ]]; then
    bash "$base/pg.sh" stop "$run/pg" > "$out/pg-stop.txt" 2>&1 || rc=1
  fi
  printf 'suite_exit=%s\n' "$rc" > "$out/exit.txt"
  # Preserve private failed state for diagnosis. Disposal is test-resource cleanup,
  # never an orphan-recovery policy. Successful cleanup removes generated keys/PG credentials.
  if [[ "$rc" == 0 && $(cat "$run/owner") == "lab10:$(id -u):$run" && -O "$run" && ! -L "$run" ]]; then
    rm -rf -- "$run"
    printf 'owned_runtime_disposed=true\n' >> "$out/exit.txt"
  else
    printf 'Private failed runtime retained: %s\n' "$run" >&2
  fi
  exit "$rc"
}
trap finish EXIT
{
  date -u +%FT%TZ
  "$jdk/bin/java" -version 2>&1
  "$jdk/bin/javac" -version
  gcc --version | head -n 1
  getconf GNU_LIBC_VERSION
  uname -srmo
  cat /etc/os-release
  df -T "$run"
  stat -f -c 'fs_type=%T fs_id=%i block_size=%S' "$run"
  printf 'uid=%s\n' "$(id -u)"
  printf 'cgroup_memory_max='; cat /sys/fs/cgroup/memory.max
  printf 'cgroup_cpu_max='; cat /sys/fs/cgroup/cpu.max
  printf 'core_dump_limit='; ulimit -c
  sha256sum "$jdbc"
} > "$out/environment.txt"
(cd "$base" && sha256sum src/lab10/*.java native/*.c run.sh pg.sh) > "$out/source-sha256.txt"
gcc -std=c11 -Wall -Wextra -Werror -O2 -fPIC -shared -I"$jdk/include" -I"$jdk/include/linux" \
  "$base/native/safe_files.c" -o "$run/build/liblab10files.so"
"$jdk/bin/javac" -d "$run/build" "$base"/src/lab10/*.java
java=("$jdk/bin/java" -Xmx256m --enable-native-access=ALL-UNNAMED "-Djava.library.path=$run/build" -cp "$run/build:$jdbc")
timeout 90s "${java[@]}" lab10.CryptoProbe > "$out/crypto.txt" 2>&1
timeout 90s "${java[@]}" lab10.FileProbe "$run/files" > "$out/files.txt" 2>&1
bash "$base/pg.sh" start "$run/pg" > "$out/pg-start.txt" 2>&1
started=true
timeout 90s "${java[@]}" lab10.CrossStoreProbe "$run/pg/db.properties" "$run/seam" > "$out/cross-store.txt" 2>&1
timeout 90s "${java[@]}" lab10.FenceProbe "$run/pg/db.properties" "$run/fence" > "$out/fence.txt" 2>&1
printf 'compile_native=0\ncompile_java=0\ncrypto=0\nfiles=0\ncross_store=0\nfence=0\n' > "$out/commands.txt"
printf 'Safe evidence: %s\n' "$out"
