#!/usr/bin/env bash
set -euo pipefail

PROBE_DIR="$(cd "$(dirname "$0")" && pwd)"
HOST_DIR="$(cd "$PROBE_DIR/.." && pwd)"
BUILD_DIR="$HOST_DIR/build"
OS_NAME="$(uname -s)"

PRISM_ROOT="${MARROW_PRISM_DIR:-${PRISM_ROOT:-}}"
if [ -z "$PRISM_ROOT" ]; then
  if [ "$OS_NAME" = "Darwin" ]; then
    PRISM_ROOT="${HOME}/Library/Application Support/PrismLauncher"
  else
    PRISM_ROOT="${HOME}/.local/share/PrismLauncher"
  fi
fi

resolve_jdk_bin() {
  local candidates=()
  if [ "$OS_NAME" = "Darwin" ]; then
    candidates+=("$PRISM_ROOT/java/java-runtime-epsilon/jre.bundle/Contents/Home/bin")
    candidates+=("/opt/homebrew/opt/openjdk@25/bin")
    candidates+=("/usr/local/opt/openjdk@25/bin")
  else
    candidates+=("$PRISM_ROOT/java/java-runtime-epsilon/bin")
  fi
  if [ -n "${JAVA_HOME:-}" ]; then
    candidates+=("$JAVA_HOME/bin")
  fi
  for dir in "${candidates[@]}"; do
    if [ -x "$dir/javac" ] && [ -x "$dir/java" ] && [ -x "$dir/jar" ]; then
      printf '%s' "$dir"
      return 0
    fi
  done
  return 0
}

java_major() {
  local line="$1"
  local re_legacy='"1\.([0-9]+)'
  local re_modern='"([0-9]+)'
  if [[ "$line" =~ $re_legacy ]]; then
    printf '%s' "${BASH_REMATCH[1]}"
  elif [[ "$line" =~ $re_modern ]]; then
    printf '%s' "${BASH_REMATCH[1]}"
  else
    printf '0'
  fi
}

JDK_BIN="$(resolve_jdk_bin)"
JAVAC="${JDK_BIN:+$JDK_BIN/}javac"
JAVA="${JDK_BIN:+$JDK_BIN/}java"
JAR="${JDK_BIN:+$JDK_BIN/}jar"
JDK_MAJOR="$(java_major "$("$JAVA" -version 2>&1 | head -n 1)")"

PROBE_CLASSES="$BUILD_DIR/classes-probe"
OFFSCREEN_CLASSES="$BUILD_DIR/classes-offscreen"
TEST_CLASSES="$BUILD_DIR/classes-probe-test"
SMOKE_DIR="$BUILD_DIR/probe-smoke"
PROBE_JAR="$BUILD_DIR/bench-probe.jar"
OFFSCREEN_JAR="$BUILD_DIR/offscreen-surface.jar"
MANIFEST="$BUILD_DIR/PROBE-MANIFEST.MF"
OFFSCREEN_MANIFEST="$BUILD_DIR/OFFSCREEN-MANIFEST.MF"

rm -rf "$PROBE_CLASSES" "$OFFSCREEN_CLASSES" "$TEST_CLASSES" "$SMOKE_DIR" "$PROBE_JAR" "$OFFSCREEN_JAR"
mkdir -p "$PROBE_CLASSES" "$OFFSCREEN_CLASSES" "$TEST_CLASSES" "$SMOKE_DIR"

# 1. Informational LOC summary and zero em-dash check
AGENT_SRC="$PROBE_DIR/BenchProbeAgent.java"
OFFSCREEN_SRC="$PROBE_DIR/OffscreenSurfaceAgent.java"
LOC="$(wc -l < "$AGENT_SRC" | tr -d ' ')"
OFF_LOC="$(wc -l < "$OFFSCREEN_SRC" | tr -d ' ')"
printf "  %4d  BenchProbeAgent.java (informational)\n" "$LOC"
printf "  %4d  OffscreenSurfaceAgent.java (informational)\n" "$OFF_LOC"
for src in "$AGENT_SRC" "$OFFSCREEN_SRC" "$PROBE_DIR/BenchProbeSelfTest.java" "$0"; do
  if LC_ALL=C grep -q $'\xe2\x80\x94' "$src"; then
    echo "Em dash (U+2014) found in $src" >&2
    exit 1
  fi
done

# 2. Compile BenchProbeAgent.java (--release 8, runs on Java 8, 21, and 25 with zero preview flags)
"$JAVAC" --release 8 -Xlint:all,-options -Werror -d "$PROBE_CLASSES" "$AGENT_SRC"

cat > "$MANIFEST" <<'EOF'
Manifest-Version: 1.0
Premain-Class: com.marrow.probe.BenchProbeAgent
Agent-Class: com.marrow.probe.BenchProbeAgent
Can-Retransform-Classes: true

EOF
"$JAR" --create --file "$PROBE_JAR" --manifest "$MANIFEST" -C "$PROBE_CLASSES" .

# 2b. Compile OffscreenSurfaceAgent.java (--release 25, zero Minecraft JAR dependency) when JDK >= 25
if [ "$JDK_MAJOR" -ge 25 ]; then
  "$JAVAC" --release 25 -Xlint:all -Werror -d "$OFFSCREEN_CLASSES" "$OFFSCREEN_SRC"
  cat > "$OFFSCREEN_MANIFEST" <<'EOF'
Manifest-Version: 1.0
Premain-Class: com.marrow.probe.OffscreenSurfaceAgent
Agent-Class: com.marrow.probe.OffscreenSurfaceAgent
Can-Retransform-Classes: true

EOF
  "$JAR" --create --file "$OFFSCREEN_JAR" --manifest "$OFFSCREEN_MANIFEST" -C "$OFFSCREEN_CLASSES" .
else
  echo "[build] skipping offscreen-surface.jar (requires JDK >= 25, found $JDK_MAJOR)"
fi

# 3. Compile and run BenchProbeSelfTest (Java 25 ClassFile.verify + zero-alloc + JSON + real JARs)
if [ "$JDK_MAJOR" -ge 25 ]; then
  TEST_SRC="$PROBE_DIR/BenchProbeSelfTest.java"
  "$JAVAC" --release 25 -Xlint:all -Werror -cp "$PROBE_JAR:$OFFSCREEN_JAR" -d "$TEST_CLASSES" "$TEST_SRC"
  "$JAVA" -ea --enable-native-access=ALL-UNNAMED -cp "$PROBE_JAR:$OFFSCREEN_JAR:$TEST_CLASSES" com.marrow.probe.BenchProbeSelfTest "$BUILD_DIR"
else
  echo "[build] skipping BenchProbeSelfTest (requires JDK >= 25, found $JDK_MAJOR)"
fi

# 4. Live -javaagent smoke test (Java 8 bytecode target) run on Java 25 and Java 21 (if installed)
SMOKE_SRC="$SMOKE_DIR/src"
SMOKE_CLS="$SMOKE_DIR/cls"
mkdir -p "$SMOKE_SRC/org/lwjgl/glfw" "$SMOKE_CLS"

cat > "$SMOKE_SRC/org/lwjgl/glfw/GLFW.java" <<'EOF'
package org.lwjgl.glfw;
public final class GLFW {
    public static int swaps;
    public static void glfwSwapBuffers(long window) { swaps++; }
    public static void glfwGetFramebufferSize(long window, int[] w, int[] h) { w[0] = 1920; h[0] = 1080; }
}
EOF

cat > "$SMOKE_SRC/ProbeSmoke.java" <<'EOF'
public final class ProbeSmoke {
    public static void main(String[] args) throws Exception {
        Class<?> hook = Class.forName("com.marrow.probe.BenchProbeAgent$Hook");
        if (hook.getClassLoader() != null) throw new AssertionError("Hook not on bootstrap classloader");
        for (int i = 0; i < 50; i++) org.lwjgl.glfw.GLFW.glfwSwapBuffers(42L);
        throw new AssertionError("Expected bench-probe.jar to exit via System.exit(0)");
    }
}
EOF

"$JAVAC" --release 8 -Xlint:all,-options -Werror -d "$SMOKE_CLS" \
  "$SMOKE_SRC/org/lwjgl/glfw/GLFW.java" "$SMOKE_SRC/ProbeSmoke.java"

verify_smoke_json() {
  local file="$1"
  local exp_w="$2"
  local exp_h="$3"
  local exp_frames="$4"
  if command -v python3 >/dev/null 2>&1; then
    python3 - "$file" "$exp_w" "$exp_h" "$exp_frames" <<'PY'
import json, sys
path, ew, eh, ef = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), int(sys.argv[4])
with open(path, "r", encoding="utf-8") as fh:
    data = json.load(fh)
assert data.get("gl_width") == ew, f"gl_width={data.get('gl_width')} != {ew}"
assert data.get("gl_height") == eh, f"gl_height={data.get('gl_height')} != {eh}"
frames = data.get("frame_ns")
assert isinstance(frames, list) and len(frames) == ef, f"frames={frames} != {ef}"
assert data.get("present_hook_kind") == 1, f"present_hook_kind={data.get('present_hook_kind')} != 1"
PY
  elif command -v bun >/dev/null 2>&1; then
    bun -e '
      const [p, ew, eh, ef] = process.argv.slice(1);
      const d = await Bun.file(p).json();
      if (d.gl_width !== Number(ew) || d.gl_height !== Number(eh) || !Array.isArray(d.frame_ns) || d.frame_ns.length !== Number(ef) || d.present_hook_kind !== 1) {
        console.error("Unexpected smoke JSON:", JSON.stringify(d));
        process.exit(1);
      }
    ' "$file" "$exp_w" "$exp_h" "$exp_frames"
  else
    grep -q "\"gl_width\"[[:space:]]*:[[:space:]]*${exp_w}" "$file"
    grep -q "\"gl_height\"[[:space:]]*:[[:space:]]*${exp_h}" "$file"
    grep -q "\"present_hook_kind\"[[:space:]]*:[[:space:]]*1" "$file"
  fi
}

RUNTIMES=("$JAVA")
JAVA21_CANDIDATES=()
if [ "$OS_NAME" = "Darwin" ]; then
  JAVA21_CANDIDATES+=("$PRISM_ROOT/java/java-runtime-delta/jre.bundle/Contents/Home/bin/java")
  JAVA21_CANDIDATES+=("/opt/homebrew/opt/openjdk@21/bin/java")
else
  JAVA21_CANDIDATES+=("$PRISM_ROOT/java/java-runtime-delta/bin/java")
fi
for j21 in "${JAVA21_CANDIDATES[@]}"; do
  if [ -x "$j21" ] && [ "$j21" != "$JAVA" ]; then
    RUNTIMES+=("$j21")
    break
  fi
done

idx=0
for rt in "${RUNTIMES[@]}"; do
  idx=$((idx + 1))
  ver="$("$rt" -version 2>&1 | head -n 1)"
  rt_major="$(java_major "$ver")"
  extra=()
  if [ "$rt_major" -ge 22 ]; then
    extra+=("--enable-native-access=ALL-UNNAMED")
  fi
  trial_out="$SMOKE_DIR/trial-${idx}.json"
  stdout="$("$rt" ${extra[@]+"${extra[@]}"} "-javaagent:$PROBE_JAR" -Dbench.probe.warmup=3 -Dbench.probe.frames=5 \
    -Dbench.probe.width=640 -Dbench.probe.height=480 "-Dbench.probe.out=$trial_out" \
    -Dbench.probe.quit=true -cp "$SMOKE_CLS" ProbeSmoke)"
  if ! printf '%s\n' "$stdout" | grep -q '\[BenchProbe\] splash_done'; then
    echo "Missing splash_done marker on $rt" >&2
    exit 1
  fi
  verify_smoke_json "$trial_out" 1920 1080 5
  echo "[build] smoke OK ($ver): res=1920x1080 frames=5"
done

# 5. Live named JPMS module smoke test (matches NeoForge ModuleClassLoader on Java 21/25)
MOD_SRC="$SMOKE_DIR/modsrc"
MOD_OUT="$SMOKE_DIR/mods"
mkdir -p "$MOD_SRC/org.lwjgl.glfw/org/lwjgl/glfw" "$MOD_OUT"
printf 'module org.lwjgl.glfw { exports org.lwjgl.glfw; }\n' > "$MOD_SRC/org.lwjgl.glfw/module-info.java"
cat > "$MOD_SRC/org.lwjgl.glfw/org/lwjgl/glfw/GLFW.java" <<'EOF'
package org.lwjgl.glfw;
public final class GLFW {
    public static void glfwSwapBuffers(long window) {}
    public static void glfwGetFramebufferSize(long window, int[] w, int[] h) { w[0] = 2560; h[0] = 1440; }
    public static void main(String[] args) { for (int i = 0; i < 20; i++) glfwSwapBuffers(7L); throw new AssertionError("expected exit"); }
}
EOF
"$JAVAC" --release 21 -d "$MOD_OUT/org.lwjgl.glfw" \
  "$MOD_SRC/org.lwjgl.glfw/module-info.java" \
  "$MOD_SRC/org.lwjgl.glfw/org/lwjgl/glfw/GLFW.java"

idx=0
for rt in "${RUNTIMES[@]}"; do
  idx=$((idx + 1))
  ver="$("$rt" -version 2>&1 | head -n 1)"
  rt_major="$(java_major "$ver")"
  extra=()
  if [ "$rt_major" -ge 22 ]; then
    extra+=("--enable-native-access=ALL-UNNAMED")
  fi
  mod_trial="$SMOKE_DIR/trial-jpms-${idx}.json"
  "$rt" ${extra[@]+"${extra[@]}"} "-javaagent:$PROBE_JAR" -Dbench.probe.warmup=1 -Dbench.probe.frames=3 \
    "-Dbench.probe.out=$mod_trial" -Dbench.probe.quit=true \
    --module-path "$MOD_OUT" -m org.lwjgl.glfw/org.lwjgl.glfw.GLFW >/dev/null
  verify_smoke_json "$mod_trial" 2560 1440 3
  echo "[build] JPMS named-module smoke OK ($ver): res=2560x1440 frames=3"
done

JAR_BYTES="$(wc -c < "$PROBE_JAR" | tr -d ' ')"
echo "[build] OK: $PROBE_JAR (${JAR_BYTES} B)"
if [ -f "$OFFSCREEN_JAR" ]; then
  OFF_BYTES="$(wc -c < "$OFFSCREEN_JAR" | tr -d ' ')"
  echo "[build] OK: $OFFSCREEN_JAR (${OFF_BYTES} B)"
fi
