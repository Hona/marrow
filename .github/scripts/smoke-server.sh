#!/usr/bin/env bash
# Smoke-test a built Marrow Linux release tarball and host JARs against an
# official, SHA-1-verified vanilla Minecraft dedicated server with no mods.
#
# Required environment variables:
#   RELEASE_TARBALL  Path to marrow-<tag>-linux-x86_64.tar.gz (bin/ + lib/)
#   AGENT_JAR        Path to marrow-agent-core.jar
#   BRIDGE_JAR       Path to marrow-bridge-core.jar
#
# Optional environment variables:
#   JAVA_BIN               Path to JDK 25 java binary (default: java)
#   MC_VERSION             Minecraft release ID (default: 26.4.1)
#   MC_CACHE_DIR           Cache directory for server.jar
#   SERVER_JAR             Pre-fetched server.jar path (skips Mojang download)
#   SMOKE_TIMEOUT_SECS     Max seconds to wait for Done (...)! (default: 180)
#   STOP_TIMEOUT_SECS      Max seconds to wait after 'stop' (default: 60)
#   BASELINE_TIMEOUT_SECS  Max seconds for no-agent retry on failure (default: 180)
#   JVM_XMX                Max JVM heap size (default: 2G)
#   PROC_ROOT              procfs root for <pid>/maps check (default: /proc)

set -euo pipefail

export ALSOFT_DRIVERS="null"

readonly MANIFEST_URL="https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
readonly DONE_RE='Done \([^)]+\)!'
readonly FATAL_SERVER_RE='Failed to start the minecraft server|Exception in server tick loop|Encountered an unexpected exception|This crash report has been saved to:|\*\*\*\* FAILED TO BIND TO PORT!'
readonly FATAL_MARROW_RE='HostCoreAgent\.premain failed|\[Marrow ERROR\]|\[Marrow\] ERROR:|\[Marrow\] FFM .* failed:|\[Marrow\] WARN: IGNORED_PROPERTY:|\[Marrow\] Adapter shutdown cleanup failed:|\[Marrow\] Shutdown hook failed:'
readonly LOG_TAIL_LINES=120

ACTIVE_PID=""
ACTIVE_FIFO_FD_OPEN=0
WORK_DIR=""
LAST_FAIL_REASON=""

die() {
  printf '::error::%s\n' "$*" >&2
  exit 1
}

require_pos_int() {
  local name="$1" val="$2"
  if [[ ! "$val" =~ ^[1-9][0-9]*$ ]]; then
    die "${name} must be a positive integer (got '${val}')"
  fi
}

require_nonempty_file() {
  local name="$1" path="$2"
  if [ -z "$path" ] || [ ! -f "$path" ] || [ ! -s "$path" ]; then
    die "${name} is missing or empty: '${path}'"
  fi
}

pid_is_alive() {
  local pid="$1"
  local stat_line rest state
  if [ -z "$pid" ] || ! kill -0 "$pid" 2>/dev/null; then
    return 1
  fi
  if [ -r "/proc/${pid}/stat" ] && { IFS= read -r stat_line < "/proc/${pid}/stat"; } 2>/dev/null; then
    rest="${stat_line##*) }"
    state="${rest%% *}"
    if [ "$state" = "Z" ] || [ "$state" = "X" ]; then
      return 1
    fi
  fi
  return 0
}

close_fifo_fd() {
  if [ "$ACTIVE_FIFO_FD_OPEN" -eq 1 ]; then
    exec 3>&- || true
    ACTIVE_FIFO_FD_OPEN=0
  fi
}

stop_active_pid() {
  local pid="$ACTIVE_PID"
  local i
  if [ -z "$pid" ]; then
    return 0
  fi
  if pid_is_alive "$pid"; then
    kill -TERM "$pid" 2>/dev/null || true
    for ((i = 0; i < 10; i++)); do
      if ! pid_is_alive "$pid"; then
        break
      fi
      sleep 0.5
    done
    if pid_is_alive "$pid"; then
      kill -KILL "$pid" 2>/dev/null || true
    fi
  fi
  wait "$pid" 2>/dev/null || true
  ACTIVE_PID=""
}

cleanup() {
  local rc=$?
  close_fifo_fd
  stop_active_pid
  if [ -n "$WORK_DIR" ] && [ -d "$WORK_DIR" ]; then
    rm -rf -- "$WORK_DIR"
  fi
  exit "$rc"
}

trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

fetch_server_jar() {
  local mc_ver="$1" cache_dir="$2"
  local manifest_json="$WORK_DIR/version_manifest_v2.json"
  local version_json="$WORK_DIR/${mc_ver}.json"
  local ver_url ver_sha1 server_url server_sha1 dst tmp_jar

  mkdir -p "$cache_dir"
  if ! curl -fsSL --proto '=https' --tlsv1.2 --retry 3 --retry-delay 2 --max-time 60 \
    -o "$manifest_json" "$MANIFEST_URL"; then
    die "Failed to download Mojang version manifest from ${MANIFEST_URL}"
  fi

  ver_url="$(jq -r --arg v "$mc_ver" '[.versions[] | select(.id == $v)][0].url // empty' "$manifest_json")" \
    || die "Failed to parse version URL from Mojang manifest"
  ver_sha1="$(jq -r --arg v "$mc_ver" '[.versions[] | select(.id == $v)][0].sha1 // empty' "$manifest_json")" \
    || die "Failed to parse version SHA-1 from Mojang manifest"
  if [[ -z "$ver_url" || "$ver_url" != https://piston-meta.mojang.com/* ]]; then
    die "Refusing unexpected version JSON URL for Minecraft ${mc_ver}: '${ver_url}'"
  fi
  if [[ ! "$ver_sha1" =~ ^[0-9a-f]{40}$ ]]; then
    die "Invalid SHA-1 for Minecraft ${mc_ver} version JSON: '${ver_sha1}'"
  fi

  if ! curl -fsSL --proto '=https' --tlsv1.2 --retry 3 --retry-delay 2 --max-time 60 \
    -o "$version_json" "$ver_url"; then
    die "Failed to download Minecraft ${mc_ver} version JSON from ${ver_url}"
  fi
  if ! printf '%s  %s\n' "$ver_sha1" "$version_json" | sha1sum -c - >&2; then
    die "SHA-1 verification failed for Minecraft ${mc_ver} version JSON (expected ${ver_sha1})"
  fi

  server_url="$(jq -r '.downloads.server.url // empty' "$version_json")" \
    || die "Failed to parse server.jar URL from ${mc_ver}.json"
  server_sha1="$(jq -r '.downloads.server.sha1 // empty' "$version_json")" \
    || die "Failed to parse server.jar SHA-1 from ${mc_ver}.json"
  if [[ -z "$server_url" || "$server_url" != https://piston-data.mojang.com/* ]]; then
    die "Refusing unexpected server.jar URL for Minecraft ${mc_ver}: '${server_url}'"
  fi
  if [[ ! "$server_sha1" =~ ^[0-9a-f]{40}$ ]]; then
    die "Invalid SHA-1 for Minecraft ${mc_ver} server.jar: '${server_sha1}'"
  fi

  dst="$cache_dir/server.jar"
  if [ -f "$dst" ] && printf '%s  %s\n' "$server_sha1" "$dst" | sha1sum -c - >/dev/null 2>&1; then
    printf 'server.jar: cached (SHA-1 OK: %s)\n' "$server_sha1"
  else
    tmp_jar="$WORK_DIR/server.jar.part"
    if ! curl -fsSL --proto '=https' --tlsv1.2 --retry 3 --retry-delay 2 --max-time 180 \
      -o "$tmp_jar" "$server_url"; then
      rm -f -- "$tmp_jar"
      die "Failed to download Minecraft ${mc_ver} server.jar from ${server_url}"
    fi
    if ! printf '%s  %s\n' "$server_sha1" "$tmp_jar" | sha1sum -c - >&2; then
      rm -f -- "$tmp_jar"
      die "SHA-1 verification failed for Minecraft ${mc_ver} server.jar (expected ${server_sha1})"
    fi
    mv -f -- "$tmp_jar" "$dst"
  fi
  FETCHED_SERVER_JAR="$dst"
}

prepare_server_dir() {
  local run_dir="$1"
  mkdir -p "$run_dir"
  printf 'eula=true\n' > "$run_dir/eula.txt"
  cat > "$run_dir/server.properties" <<'EOF'
server-ip=127.0.0.1
server-port=0
online-mode=false
level-type=minecraft\:flat
spawn-protection=0
view-distance=2
simulation-distance=2
enable-query=false
enable-rcon=false
management-server-enabled=false
pause-when-empty-seconds=0
EOF
}

first_log_match() {
  local pattern="$1"
  shift
  local f hit
  for f in "$@"; do
    if [ -f "$f" ]; then
      hit="$(grep -aE -m 1 -- "$pattern" "$f" 2>/dev/null || true)"
      if [ -n "$hit" ]; then
        printf '%s\n' "$hit"
        return 0
      fi
    fi
  done
  return 1
}

check_fatal_logs() {
  local mode="$1" console_log="$2" latest_log="$3"
  local hit
  if hit="$(first_log_match "$FATAL_SERVER_RE" "$latest_log" "$console_log")"; then
    LAST_FAIL_REASON="fatal server log line: ${hit}"
    return 1
  fi
  if [ "$mode" = "marrow" ] && hit="$(first_log_match "$FATAL_MARROW_RE" "$console_log" "$latest_log")"; then
    LAST_FAIL_REASON="Marrow agent error in log: ${hit}"
    return 1
  fi
  return 0
}

dump_logs() {
  local mode="$1" latest_log="$2" console_log="$3"
  printf -- '--- [%s] tail of logs/latest.log (last %d lines) ---\n' "$mode" "$LOG_TAIL_LINES" >&2
  if [ -f "$latest_log" ]; then
    tail -n "$LOG_TAIL_LINES" "$latest_log" >&2 || true
  else
    printf '(logs/latest.log not created)\n' >&2
  fi
  printf -- '--- [%s] tail of console output (last %d lines) ---\n' "$mode" "$LOG_TAIL_LINES" >&2
  if [ -f "$console_log" ]; then
    tail -n "$LOG_TAIL_LINES" "$console_log" >&2 || true
  else
    printf '(console log not created)\n' >&2
  fi
  printf -- '--- [%s] end of logs ---\n' "$mode" >&2
}

fail_run() {
  local mode="$1" latest_log="$2" console_log="$3" reason="$4"
  LAST_FAIL_REASON="$reason"
  close_fifo_fd
  stop_active_pid
  printf '[%s] FAILED: %s\n' "$mode" "$reason" >&2
  dump_logs "$mode" "$latest_log" "$console_log"
  return 1
}

run_server_once() {
  local mode="$1" run_dir="$2" start_timeout="$3"
  local fifo="$run_dir/stdin.fifo"
  local console_log="$run_dir/console.log"
  local latest_log="$run_dir/logs/latest.log"
  local -a jvm_args=("-Xms512M" "-Xmx${JVM_XMX}" "-Xss8m")
  local start_s stop_s elapsed exit_code done_line maps_file map_count

  LAST_FAIL_REASON=""
  if ! prepare_server_dir "$run_dir"; then
    LAST_FAIL_REASON="failed to prepare server directory ${run_dir}"
    return 1
  fi

  if [ "$mode" = "marrow" ]; then
    jvm_args+=(
      "--enable-native-access=ALL-UNNAMED"
      "-javaagent:${STAGED_AGENT}"
      "-Dmarrow.server=true"
      "-Dmarrow.headless=true"
      "-Dmarrow.mc=${MC_VERSION}"
      "-Dmarrow.dll=${LIB_SO}"
    )
  fi

  if ! mkfifo "$fifo" || ! exec 3<>"$fifo"; then
    LAST_FAIL_REASON="failed to open stdin FIFO ${fifo}"
    return 1
  fi
  ACTIVE_FIFO_FD_OPEN=1

  printf '[%s] Starting Minecraft %s dedicated server (timeout=%ss, no mods)...\n' \
    "$mode" "$MC_VERSION" "$start_timeout"
  start_s=$SECONDS
  (
    cd "$run_dir"
    exec "$JAVA_BIN" "${jvm_args[@]}" -jar "$RESOLVED_SERVER_JAR" nogui
  ) <"$fifo" >"$console_log" 2>&1 3>&- &
  ACTIVE_PID=$!

  done_line=""
  while true; do
    if ! check_fatal_logs "$mode" "$console_log" "$latest_log"; then
      fail_run "$mode" "$latest_log" "$console_log" "$LAST_FAIL_REASON"
      return 1
    fi

    if done_line="$(first_log_match "$DONE_RE" "$latest_log" "$console_log")"; then
      if ! check_fatal_logs "$mode" "$console_log" "$latest_log"; then
        fail_run "$mode" "$latest_log" "$console_log" "$LAST_FAIL_REASON"
        return 1
      fi
      break
    fi

    if ! pid_is_alive "$ACTIVE_PID"; then
      exit_code=0
      wait "$ACTIVE_PID" 2>/dev/null || exit_code=$?
      ACTIVE_PID=""
      if ! check_fatal_logs "$mode" "$console_log" "$latest_log"; then
        fail_run "$mode" "$latest_log" "$console_log" \
          "exited with code ${exit_code} before Done; ${LAST_FAIL_REASON}"
      else
        fail_run "$mode" "$latest_log" "$console_log" \
          "exited with code ${exit_code} before Done (...)! appeared in log"
      fi
      return 1
    fi

    if (( SECONDS - start_s >= start_timeout )); then
      fail_run "$mode" "$latest_log" "$console_log" \
        "timed out after ${start_timeout}s waiting for Done (...)!"
      return 1
    fi

    sleep 0.5
  done

  elapsed=$(( SECONDS - start_s ))
  printf '[%s] Ready in %ss: %s\n' "$mode" "$elapsed" "$done_line"

  if ! pid_is_alive "$ACTIVE_PID"; then
    exit_code=0
    wait "$ACTIVE_PID" 2>/dev/null || exit_code=$?
    ACTIVE_PID=""
    fail_run "$mode" "$latest_log" "$console_log" \
      "exited unexpectedly with code ${exit_code} immediately after Done"
    return 1
  fi

  if [ "$mode" = "marrow" ]; then
    maps_file="${PROC_ROOT}/${ACTIVE_PID}/maps"
    if [ ! -r "$maps_file" ]; then
      fail_run "$mode" "$latest_log" "$console_log" \
        "cannot read ${maps_file} to verify libmarrow.so is loaded"
      return 1
    fi
    map_count="$(grep -aFc -- "$LIB_SO" "$maps_file" 2>/dev/null || true)"
    if [ -z "$map_count" ] || [ "$map_count" -lt 1 ]; then
      fail_run "$mode" "$latest_log" "$console_log" \
        "libmarrow.so (${LIB_SO}) is not mapped in ${maps_file}"
      return 1
    fi
    printf '[%s] Verified %s mapped in %s (%s region(s))\n' \
      "$mode" "$LIB_SO" "$maps_file" "$map_count"

    if ! check_fatal_logs "$mode" "$console_log" "$latest_log"; then
      fail_run "$mode" "$latest_log" "$console_log" "$LAST_FAIL_REASON"
      return 1
    fi
  fi

  if ! pid_is_alive "$ACTIVE_PID"; then
    exit_code=0
    wait "$ACTIVE_PID" 2>/dev/null || exit_code=$?
    ACTIVE_PID=""
    fail_run "$mode" "$latest_log" "$console_log" \
      "exited unexpectedly with code ${exit_code} before 'stop' was sent"
    return 1
  fi

  printf '[%s] Sending stop (timeout=%ss)...\n' "$mode" "$STOP_TIMEOUT_SECS"
  stop_s=$SECONDS
  if ! printf 'stop\n' >&3; then
    fail_run "$mode" "$latest_log" "$console_log" "failed to write 'stop' to server stdin"
    return 1
  fi

  while pid_is_alive "$ACTIVE_PID"; do
    if (( SECONDS - stop_s >= STOP_TIMEOUT_SECS )); then
      fail_run "$mode" "$latest_log" "$console_log" \
        "did not exit within ${STOP_TIMEOUT_SECS}s after 'stop'"
      return 1
    fi
    sleep 0.5
  done

  exit_code=0
  wait "$ACTIVE_PID" 2>/dev/null || exit_code=$?
  ACTIVE_PID=""
  close_fifo_fd

  if [ "$exit_code" -ne 0 ]; then
    fail_run "$mode" "$latest_log" "$console_log" \
      "exited with non-zero code ${exit_code} after 'stop'"
    return 1
  fi

  if ! check_fatal_logs "$mode" "$console_log" "$latest_log"; then
    fail_run "$mode" "$latest_log" "$console_log" \
      "error logged during shutdown: ${LAST_FAIL_REASON}"
    return 1
  fi

  printf '[%s] Stopped cleanly (exit 0).\n' "$mode"
  return 0
}

main() {
  local tmp_base rt_dir cli_ver marrow_reason

  RELEASE_TARBALL="${RELEASE_TARBALL:-}"
  AGENT_JAR="${AGENT_JAR:-}"
  BRIDGE_JAR="${BRIDGE_JAR:-}"
  JAVA_BIN="${JAVA_BIN:-java}"
  MC_VERSION="${MC_VERSION:-26.4.1}"
  SMOKE_TIMEOUT_SECS="${SMOKE_TIMEOUT_SECS:-180}"
  STOP_TIMEOUT_SECS="${STOP_TIMEOUT_SECS:-60}"
  BASELINE_TIMEOUT_SECS="${BASELINE_TIMEOUT_SECS:-180}"
  JVM_XMX="${JVM_XMX:-2G}"
  PROC_ROOT="${PROC_ROOT:-/proc}"

  require_nonempty_file "RELEASE_TARBALL" "$RELEASE_TARBALL"
  require_nonempty_file "AGENT_JAR" "$AGENT_JAR"
  require_nonempty_file "BRIDGE_JAR" "$BRIDGE_JAR"
  require_pos_int "SMOKE_TIMEOUT_SECS" "$SMOKE_TIMEOUT_SECS"
  require_pos_int "STOP_TIMEOUT_SECS" "$STOP_TIMEOUT_SECS"
  require_pos_int "BASELINE_TIMEOUT_SECS" "$BASELINE_TIMEOUT_SECS"

  if [[ ! "$MC_VERSION" =~ ^[0-9A-Za-z._-]+$ ]]; then
    die "Invalid MC_VERSION: '${MC_VERSION}'"
  fi
  if [[ ! "$JVM_XMX" =~ ^[1-9][0-9]*[kKmMgG]$ ]]; then
    die "Invalid JVM_XMX: '${JVM_XMX}'"
  fi
  if ! command -v "$JAVA_BIN" >/dev/null 2>&1; then
    die "JAVA_BIN is not executable or not on PATH: '${JAVA_BIN}'"
  fi

  tmp_base="${RUNNER_TEMP:-${TMPDIR:-/tmp}}"
  MC_CACHE_DIR="${MC_CACHE_DIR:-${tmp_base}/mc-${MC_VERSION}-server}"
  WORK_DIR="$(mktemp -d "${tmp_base}/marrow-smoke.XXXXXX")"

  # Unpack the actual shipped Linux release tarball and stage host JARs beside
  # libmarrow.so, matching site/public/install.sh and Boot-Class-Path.
  rt_dir="$WORK_DIR/runtime"
  mkdir -p "$rt_dir"
  tar -xzf "$RELEASE_TARBALL" -C "$rt_dir"
  if [ ! -f "$rt_dir/bin/marrow" ] || [ ! -x "$rt_dir/bin/marrow" ]; then
    die "Unpacked release tarball is missing executable bin/marrow: ${RELEASE_TARBALL}"
  fi
  require_nonempty_file "unpacked lib/libmarrow.so" "$rt_dir/lib/libmarrow.so"
  cli_ver="$("$rt_dir/bin/marrow" --version)"
  printf 'Unpacked CLI: %s\n' "$cli_ver"

  cp -- "$AGENT_JAR" "$rt_dir/lib/marrow-agent-core.jar"
  cp -- "$BRIDGE_JAR" "$rt_dir/lib/marrow-bridge-core.jar"
  LIB_SO="$(readlink -f "$rt_dir/lib/libmarrow.so")"
  STAGED_AGENT="$(readlink -f "$rt_dir/lib/marrow-agent-core.jar")"
  require_nonempty_file "staged marrow-bridge-core.jar" "$rt_dir/lib/marrow-bridge-core.jar"

  if [ -n "${SERVER_JAR:-}" ]; then
    require_nonempty_file "SERVER_JAR" "$SERVER_JAR"
    RESOLVED_SERVER_JAR="$(readlink -f "$SERVER_JAR")"
  else
    FETCHED_SERVER_JAR=""
    fetch_server_jar "$MC_VERSION" "$MC_CACHE_DIR"
    RESOLVED_SERVER_JAR="$(readlink -f "$FETCHED_SERVER_JAR")"
  fi

  if run_server_once "marrow" "$WORK_DIR/server-marrow" "$SMOKE_TIMEOUT_SECS"; then
    printf 'Dedicated-server smoke test PASSED for Minecraft %s.\n' "$MC_VERSION"
    return 0
  fi

  marrow_reason="$LAST_FAIL_REASON"
  printf '::error::Marrow dedicated-server smoke test failed: %s\n' "$marrow_reason" >&2
  printf 'Running no-agent vanilla Minecraft %s baseline in a fresh directory to isolate Marrow vs runner...\n' \
    "$MC_VERSION" >&2
  if run_server_once "vanilla" "$WORK_DIR/server-vanilla" "$BASELINE_TIMEOUT_SECS"; then
    printf '::error::Diagnosis: vanilla %s started and stopped cleanly without Marrow; fault is in Marrow (not the runner).\n' \
      "$MC_VERSION" >&2
  else
    printf '::error::Diagnosis: vanilla %s also failed without Marrow (%s); inspect the runner, JDK, or server.jar.\n' \
      "$MC_VERSION" "$LAST_FAIL_REASON" >&2
  fi
  return 1
}

main "$@"
