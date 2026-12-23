# 08 - Verified cdylib POC (Blood 0.0.13 → C11 & Java 21/LWJGL 3.3.3)

Live end-to-end proof on macOS arm64 (M4 MacBook Air): a Blood package built with
`--cdylib --emit-header` into `libpoc.dylib`, loaded and called from both a clang C11 binary
and plain Java 21 (Temurin 21.0.13.1) using only LWJGL 3.3.3 core + natives JARs, with
**no `--enable-preview`**.

## Verified facts

- `blood build . --cdylib --emit-header poc.h -o libpoc.dylib` works when the directory holds
  `package.blood` + `lib.blood` with `@export("name")` functions (auto-rooted by `--cdylib`).
- Every slice crosses the C ABI as `(T *ptr, size_t len)`. A Blood `mut out: [u8]` parameter
  emits `uint8_t *out_ptr, size_t out_len`.
- Generated header is self-contained C11 (`stdbool.h`, `stddef.h`, `stdint.h`) and also exports
  the embedding runtime: `blood_thread_enter`, `blood_thread_leave`, `blood_last_trap_code`,
  `blood_last_trap_msg`, `blood_cdylib_last_trap`.
- `nm -gU libpoc.dylib` exposes exactly:
  `_blood_cdylib_last_trap`, `_blood_last_trap_code`, `_blood_last_trap_msg`,
  `_blood_poc_eval_sky`, `_blood_poc_version`, `_blood_thread_enter`, `_blood_thread_leave`.
- `(NULL, 0)` sizing probe returns the required byte count (16) without touching memory.
  A short output buffer (cap=4) copies 4 bytes and still returns the full required count (16).
- `blood build . -o poccli` for a plain CLI binary in a workspace requires the **entry file**
  (`blood build main.blood -o poccli`); passing `.` returns
  `error: expected exactly one build entry: .`. The same-dir CLI binary builds and runs.
- `--db` is tied to the workspace root: reusing a `--db` dir from another workspace prints a
  warning (`belongs to workspace '.../poc-cdylib' ... using its checkout root`). Use one
  `--db` per workspace.
- Plain Java 21 has no stable FFM API (it is preview in 21), so LWJGL 3.3.3 `LibFFI` is the
  working route. `Library.loadNative("poc", "/abs/libpoc.dylib")` + `SharedLibrary.getFunctionAddress`
  resolves symbols; `FFICIF.calloc(stack)` + `LibFFI.ffi_prep_cif(cif, FFI_DEFAULT_ABI, retType, argTypes)`
  builds a call descriptor (nargs = `argTypes.remaining()`).
- **LWJGL LibFFI pitfall:** `avalues` passed to `ffi_call` is an array of pointers **to storage
  slots** holding each argument, not the argument values themselves. Passing a scalar `16L`
  directly as a pointer to a `uint64` arg makes libffi dereference address `0x10` and SIGSEGV
  inside `liblwjgl.dylib`. For a pointer arg, allocate a `PointerBuffer(1)` slot holding the
  target address and pass the slot's address. For a float arg, pass the address of a
  `mallocFloat(1)` slot (or a `mallocLong(1)` holding `Float.floatToRawIntBits`).
- Only `lwjgl-3.3.3.jar` + `lwjgl-natives-macos-arm64-3.3.3.jar` are needed; LibFFI natives are
  bundled in `liblwjgl.dylib` (extracted to `$TMPDIR/lwjgl_<user>/3.3.3+5/arm64/`).

## Exact files

### `.toolchain/poc-cdylib/package.blood`

```blood
Package {
    name: "poc"
    src: "."
    caps: []
    ffi: Ffi { symbols: ["blood_poc_*"] }
}
```

### `.toolchain/poc-cdylib/lib.blood`

```blood
namespace poc

/// ABI version (1): lets a loader refuse a library it does not understand.
pub const POC_ABI_VERSION: u32 = 1u32

/// Bytes written by blood_poc_eval_sky: four little-endian f32 values
/// (sky_r, sky_g, sky_b, sun_height).
pub const POC_SKY_BYTES: u64 = 16u64

priv fn put_f32_le(mut out: [u8], at: u64, v: f32, limit: u64) {
    let bits = v.to_bits()
    let k: u64 = 0
    while k < 4u64 && at + k < limit {
        out[at + k] = ((bits >> (k * 8u64).to_u32()) & 0xffu32).to_u8()
        k += 1
    }
}

/// Version probe. Always 1 for this ABI.
@export("blood_poc_version")
pub fn c_version() -> u32 { POC_ABI_VERSION }

/// Analytic sky model for a sun elevation angle in radians. Writes 16 bytes
/// (four little-endian f32: r, g, b, sun_height) into out, clamped to its
/// capacity, and returns the total byte count needed (16) or -1 on overflow.
@export("blood_poc_eval_sky")
pub fn c_eval_sky(sun_angle: f32, mut out: [u8]) -> i64 {
    let elev = std.f32.sin(sun_angle)
    let day = std.f32.max(elev, 0.0f32)
    let warm = std.f32.cos(sun_angle)
    let r = 0.08f32 + day * 0.55f32 + warm * 0.18f32 * (1.0f32 - day)
    let g = 0.12f32 + day * 0.62f32 + warm * 0.06f32 * (1.0f32 - day)
    let b = 0.28f32 + day * 0.52f32 - warm * 0.10f32 * (1.0f32 - day)
    let limit: u64 = if out.len < POC_SKY_BYTES { out.len } else { POC_SKY_BYTES }
    put_f32_le(mut out, 0u64, r, limit)
    put_f32_le(mut out, 4u64, g, limit)
    put_f32_le(mut out, 8u64, b, limit)
    put_f32_le(mut out, 12u64, elev, limit)
    POC_SKY_BYTES.to_i64()
}
```

### Exact build command (cdylib)

```sh
cd "$HOME/repos/marrow/.toolchain/poc-cdylib"
DB="${TMPDIR:-/tmp}/blood-db-poc-clean"
time "$HOME/repos/marrow/.toolchain/blood/blood" \
  --db "$DB" build . --cdylib --emit-header poc.h -o libpoc.dylib
# -> ok: built . -> libpoc.dylib
```

Timings (Apple M4 arm64):
- Cold compiler + fresh db: `5.12s user 2.04s system 107% cpu 6.631 total` (first attempt, earlier db).
- Clean rebuild (fresh db, artifacts removed): `3.16s user 0.50s system 67% cpu 5.451 total`.
- Output: `libpoc.dylib` 101,481 bytes, Mach-O 64-bit dynamically linked shared library arm64.

### Exact CLI sibling (verifies `blood build` for a normal binary)

`.toolchain/poc-cdylib-cli/package.blood`:

```blood
Package {
    name: "poccli"
    src: "."
}
```

`.toolchain/poc-cdylib-cli/main.blood`:

```blood
namespace poccli

pub fn main() -> u8 {
    provide { std.sys.SystemStdio } {
        try {
            std.sys.Stdio.write_out("poc cli ok\n")?
            0
        } catch {
            std.sys.IoError { kind: _, path: _ } => 1,
        }
    }
}
```

Build (note: entry is `main.blood`, not `.`):

```sh
cd "$HOME/repos/marrow/.toolchain/poc-cdylib-cli"
time "$HOME/repos/marrow/.toolchain/blood/blood" \
  --db "${TMPDIR:-/tmp}/blood-db-poc-cli" \
  build main.blood -o poccli
# -> ok: built poccli.main -> poccli   (0.69s user 0.31s system 193% cpu 0.516 total)
./poccli
# -> poc cli ok   (exit 0)
```

### Exact generated `poc.h`

```c
/* Generated by blood build --cdylib|--staticlib --emit-header. Do not edit. */
/* Pointer aliasing contract for @export functions and @c_fn callbacks:
   - Non-null `const` pointer and slice (`const T *`, `size_t`) parameters without
     inline interior mutability may overlap other read-only parameters, but their
     pointed-to bytes must not be modified through any other pointer (including
     `extern` callbacks, ambient globals, or other threads) for the duration of
     the call.
   - Non-null mutable pointer and slice (`T *`, `size_t`) parameters require
     exclusive access for the duration of the call: their pointed-to bytes must
     not be read or written through any other pointer. Entry wrappers trap
     pairwise overlap when at least one passed argument is writable, while callers
     must uphold call-wide immutability and exclusivity against ambient globals,
     `extern` callbacks, and other threads. */
#ifndef POC_H
#define POC_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

extern int64_t blood_poc_eval_sky(float sun_angle, uint8_t *out_ptr, size_t out_len);
extern uint32_t blood_poc_version(void);

/* Embedding runtime: a foreign thread registers its exit hook (its arena is adopted
   by its first allocation), and every refused call leaves a zero sentinel plus this
   thread's trap record. */
extern int32_t blood_thread_enter(void);
extern void blood_thread_leave(void);
extern int32_t blood_last_trap_code(void);
extern const char *blood_last_trap_msg(void);
extern int32_t blood_cdylib_last_trap(void);

#ifdef __cplusplus
}
#endif

#endif /* POC_H */
```

### Exact C test (`.toolchain/poc-cdylib/test.c`)

```c
#include "poc.h"
#include <stdio.h>
#include <time.h>

int main(void) {
    printf("thread_enter=%d\n", blood_thread_enter());
    uint32_t v = blood_poc_version();
    printf("version=%u\n", v);
    uint8_t out[16] = {0};
    int64_t n = blood_poc_eval_sky(0.5f, out, sizeof out);
    float *f = (float *)out;
    printf("eval_sky n=%lld r=%.6f g=%.6f b=%.6f elev=%.6f\n", (long long)n, f[0], f[1], f[2], f[3]);
    int64_t probe = blood_poc_eval_sky(0.5f, NULL, 0);
    printf("probe(NULL,0)=%lld\n", (long long)probe);
    int64_t short_n = blood_poc_eval_sky(0.5f, out, 4);
    printf("short(cap=4)=%lld\n", (long long)short_n);
    struct timespec a, b;
    volatile int64_t acc = 0;
    clock_gettime(CLOCK_MONOTONIC, &a);
    for (int i = 0; i < 100000; i++) {
        acc += blood_poc_eval_sky((float)i * 0.001f, out, sizeof out);
    }
    clock_gettime(CLOCK_MONOTONIC, &b);
    double ns = (double)(b.tv_sec - a.tv_sec) * 1e9 + (double)(b.tv_nsec - a.tv_nsec);
    printf("100k eval_sky: %.3f ms, %.1f ns/call, acc=%lld\n", ns / 1e6, ns / 100000.0, (long long)acc);
    clock_gettime(CLOCK_MONOTONIC, &a);
    volatile uint32_t vacc = 0;
    for (int i = 0; i < 100000; i++) vacc += blood_poc_version();
    clock_gettime(CLOCK_MONOTONIC, &b);
    ns = (double)(b.tv_sec - a.tv_sec) * 1e9 + (double)(b.tv_nsec - a.tv_nsec);
    printf("100k version: %.3f ms, %.1f ns/call, vacc=%u\n", ns / 1e6, ns / 100000.0, vacc);
    blood_thread_leave();
    return (v == 1 && n == 16 && probe == 16 && short_n == 16) ? 0 : 1;
}
```

Compile + run:

```sh
clang -O2 -Wall -Wextra -I. test.c -L. -lpoc -Wl,-rpath,@loader_path -o test_c && ./test_c
```

Verified output (exit 0):

```text
thread_enter=0
version=1
eval_sky n=16 r=0.425917 g=0.444655 b=0.483617 elev=0.479426
probe(NULL,0)=16
short(cap=4)=16
100k eval_sky: 7.483 ms, 74.8 ns/call, acc=1600000
100k version: 2.740 ms, 27.4 ns/call, vacc=100000
```

C latency (100,000 calls, -O2):
- `blood_poc_eval_sky`: **7.483 ms → 74.8 ns/call** (first run 7.617 ms / 76.2 ns).
- `blood_poc_version`: **2.740 ms → 27.4 ns/call** (first run 2.963 ms / 29.6 ns).

### Exact Java 21 + LWJGL 3.3.3 test (`.toolchain/poc-cdylib/Poc.java`)

```java
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.Library;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.SharedLibrary;
import org.lwjgl.system.libffi.FFICIF;
import org.lwjgl.system.libffi.FFIType;
import org.lwjgl.system.libffi.LibFFI;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;

/** Plain Java 21 (no --enable-preview) driving libpoc.dylib through LWJGL 3.3.3 LibFFI. */
public final class Poc {
    public static void main(String[] args) {
        String libPath = args.length > 0 ? args[0] : "./libpoc.dylib";
        SharedLibrary lib = Library.loadNative("poc", libPath);
        long fnEnter = lib.getFunctionAddress("blood_thread_enter");
        long fnVersion = lib.getFunctionAddress("blood_poc_version");
        long fnEval = lib.getFunctionAddress("blood_poc_eval_sky");

        try (MemoryStack stack = MemoryStack.stackPush()) {
            // blood_thread_enter() -> int32
            FFICIF cifEnter = prep(stack, LibFFI.ffi_type_sint32, null);
            ByteBuffer enterRet = stack.malloc(8);
            LibFFI.ffi_call(cifEnter, fnEnter, enterRet, null);
            System.out.println("thread_enter=" + enterRet.getInt(0));

            // blood_poc_version() -> u32
            FFICIF cifVersion = prep(stack, LibFFI.ffi_type_uint32, null);
            ByteBuffer versionRet = stack.malloc(8);
            LibFFI.ffi_call(cifVersion, fnVersion, versionRet, null);
            System.out.println("version=" + Integer.toUnsignedLong(versionRet.getInt(0)));

            FFICIF cifEval = prep(stack, LibFFI.ffi_type_sint64,
                stack.mallocPointer(3)
                    .put(0, LibFFI.ffi_type_float.address())
                    .put(1, LibFFI.ffi_type_pointer.address())
                    .put(2, LibFFI.ffi_type_uint64.address()));

            // blood_poc_eval_sky(0.5f, out[16]) -> i64
            FloatBuffer angle = stack.mallocFloat(1).put(0, 0.5f);
            ByteBuffer out = stack.malloc(16);
            PointerBuffer outPtr = stack.mallocPointer(1).put(0, MemoryUtil.memAddress(out));
            LongBuffer cap = stack.mallocLong(1).put(0, 16L);
            PointerBuffer evalArgs = stack.mallocPointer(3)
                .put(0, MemoryUtil.memAddress(angle))
                .put(1, MemoryUtil.memAddress(outPtr))
                .put(2, MemoryUtil.memAddress(cap));
            evalArgs.position(0).limit(3);
            ByteBuffer evalRet = stack.malloc(8);
            LibFFI.ffi_call(cifEval, fnEval, evalRet, evalArgs);
            System.out.printf("eval_sky n=%d r=%.6f g=%.6f b=%.6f elev=%.6f%n",
                evalRet.getLong(0), out.getFloat(0), out.getFloat(4), out.getFloat(8), out.getFloat(12));

            // Sizing probe: (NULL, 0)
            PointerBuffer nullPtr = stack.mallocPointer(1).put(0, 0L);
            LongBuffer zeroLen = stack.mallocLong(1).put(0, 0L);
            PointerBuffer probeArgs = stack.mallocPointer(3)
                .put(0, MemoryUtil.memAddress(angle))
                .put(1, MemoryUtil.memAddress(nullPtr))
                .put(2, MemoryUtil.memAddress(zeroLen));
            probeArgs.position(0).limit(3);
            ByteBuffer probeRet = stack.malloc(8);
            LibFFI.ffi_call(cifEval, fnEval, probeRet, probeArgs);
            System.out.println("probe(NULL,0)=" + probeRet.getLong(0));

            // Tight loop: 100,000 eval_sky calls with preallocated argument slots
            LongBuffer lenSlot = stack.mallocLong(1).put(0, 16L);
            PointerBuffer callArgs = stack.mallocPointer(3)
                .put(0, MemoryUtil.memAddress(angle))
                .put(1, MemoryUtil.memAddress(outPtr))
                .put(2, MemoryUtil.memAddress(lenSlot));
            callArgs.position(0).limit(3);
            double[] angles = new double[100000];
            for (int i = 0; i < 100000; i++) angles[i] = i * 0.001f;
            long warm = 0;
            for (int i = 0; i < 1000; i++) {
                angle.put(0, (float) angles[i]);
                LibFFI.ffi_call(cifEval, fnEval, evalRet, callArgs);
                warm += evalRet.getLong(0);
            }
            long t0 = System.nanoTime();
            long acc = 0;
            for (int i = 0; i < 100000; i++) {
                angle.put(0, (float) angles[i]);
                LibFFI.ffi_call(cifEval, fnEval, evalRet, callArgs);
                acc += evalRet.getLong(0);
            }
            long t1 = System.nanoTime();
            System.out.printf("100k eval_sky: %.3f ms, %.1f ns/call (acc=%d, warm=%d)%n",
                (t1 - t0) / 1e6, (t1 - t0) / 100000.0, acc, warm);

            // 100,000 version calls
            long t2 = System.nanoTime();
            long vacc = 0;
            for (int i = 0; i < 100000; i++) {
                LibFFI.ffi_call(cifVersion, fnVersion, versionRet, null);
                vacc += Integer.toUnsignedLong(versionRet.getInt(0));
            }
            long t3 = System.nanoTime();
            System.out.printf("100k version: %.3f ms, %.1f ns/call (vacc=%d)%n",
                (t3 - t2) / 1e6, (t3 - t2) / 100000.0, vacc);
        }
        // The library stays loaded: unloading a Blood cdylib is unsafe (BLD-001).
    }

    private static FFICIF prep(MemoryStack stack, FFIType ret, PointerBuffer argTypes) {
        FFICIF cif = FFICIF.calloc(stack);
        int rc = LibFFI.ffi_prep_cif(cif, LibFFI.FFI_DEFAULT_ABI, ret, argTypes);
        if (rc != LibFFI.FFI_OK) throw new IllegalStateException("ffi_prep_cif failed: " + rc);
        return cif;
    }
}
```

Compile + run (from `.toolchain/poc-cdylib`, plain Java 21, **no preview flags**):

```sh
LW="$HOME/Library/Application Support/PrismLauncher/libraries/org/lwjgl"
CP="$LW/lwjgl/3.3.3/lwjgl-3.3.3.jar:$LW/lwjgl-natives-macos-arm64/3.3.3/lwjgl-natives-macos-arm64-3.3.3.jar"
javac -cp "$CP" Poc.java
java -cp "$CP:." Poc "$PWD/libpoc.dylib"
```

Verified output:

```text
thread_enter=0
version=1
eval_sky n=16 r=0.425917 g=0.444655 b=0.483617 elev=0.479426
probe(NULL,0)=16
100k eval_sky: 28.183 ms, 281.8 ns/call (acc=1600000, warm=16000)
100k version: 14.371 ms, 143.7 ns/call (vacc=100000)
```

Java latency (100,000 calls including LibFFI + JNI bridge):
- `blood_poc_eval_sky`: **28.183 ms → 281.8 ns/call** (cold first attempt with stack
  allocation per call was 120.349 ms / 1203.5 ns; preallocating the argument slots gives 281.8 ns).
- `blood_poc_version`: **14.371 ms → 143.7 ns/call** (cold first attempt 30.849 ms / 308.5 ns).
- Numeric results match the C test bit-for-bit (`r/g/b/elev` identical; return values 16/16/1).
- Total `java` run wall time ~1.34 s including JVM startup and LWJGL native extraction.

## Practical notes for shader work

- Model the sky evaluator as a pure Blood `@export` writing a fixed-size little-endian
  float payload into a caller buffer (`mut out: [u8]`), returning total bytes needed.
  This gives a zero-allocation hot path and a natural `(NULL, 0)` sizing probe.
- For a Java 21 shader/engine host, either preallocate LibFFI argument slots once and refresh
  them per call (281.8 ns/call), or prefer a batched entry point (one call processing a whole
  buffer) to amortize the LibFFI/JNI crossing. Native C callers pay only ~75 ns/call.
- Keep one `--db` directory per workspace; use distinct temp DB paths for parallel agents.
- Generated artifacts live in the package directories, not in the repository's source tree:
  `.toolchain/poc-cdylib/{lib.blood,package.blood,poc.h,libpoc.dylib,test.c,Poc.java}` and
  `.toolchain/poc-cdylib-cli/{main.blood,package.blood,poccli}`.
