# C ABI exports (`--cdylib`), sizing probes, and zero-flag Java 21 binding

Blood 0.0.13 on macOS arm64 (Apple Silicon). Sources: `docs/ref/pkg_diff/{ffi.blood,package.blood,README.md}`, `docs/ref/blood-bindgen.md`, `docs/ref/references/{cookbook,std,perf,language}.md`, `docs/ref/SKILL.md`, `docs/ref/blood-defaults.md`, and live checks against `blood 0.0.13 (#a5e704d9)` and PrismLauncher's LWJGL 3.3.3 / JNA 5.14.0 jars. Claims marked **verified** were run with the 0.0.13 binary.

## 1. Exporting C ABI functions from Blood

### 1.1 Manifest: `ffi: Ffi { symbols: [...] }`

Any package that declares `@export`, `@c_fn`, an `extern service`, or `std.os.Libc` must declare its C symbols in `package.blood`:

```blood
Package {
    name: "kbffi"
    src: "."
    caps: []
    ffi: Ffi { symbols: ["kbffi_*"] }
}
```

- `symbols` entries are exact names or trailing-`*` prefix globs (for example `"blood_diff_*"`, `"kbffi_*"`).
- An empty or omitted `symbols` list fails the closed native-inputs gate for any `extern service`, `@export`, or `@c_fn` the package declares; it still grants `.Ffi` so the package can wire `std.os.Libc` or an imported `extern service` whose defining package declares its symbols. `.Some { value: Ffi { .. } }` is only the legacy accepted spelling.
- Optional `common` / `macos` / `linux` / `windows` `Link` blocks carry `libs`, `lib_dirs`, `frameworks`, `ld_flags`, `c_sources`, `include_dirs`, `c_flags`. A package that only exports symbols and lists no external libs can omit every `Link` block.
- `pkg_diff/package.blood` is the reference shape: `caps: []` (pure package) plus `ffi: Ffi { symbols: ["blood_diff_*", "blood_differ_*", "blood_edit_*"] }`.
- External (locked) dependencies receive FFI only over `Dep { allow_ffi: true }` or a root `Grant { via, pin, allow_ffi: true }`; a fetched dependency's `@export`/`@c_fn` must also be named in `allow_callbacks: ["exact_c_name"]` (default empty; requires `allow_ffi: true`). Local packages need none of this.
- File syntax: the module file starts with `namespace kbffi.lib` (not `package ...`); putting `package` at the top is rejected with `unsupported item` **verified**.

### 1.2 The `@export` attribute

```blood
namespace kbffi.lib

@export("kbffi_add")
pub fn c_add(a: i32, b: i32) -> i32 { a + b }

@export("kbffi_upper")
pub fn c_upper(input: [u8], mut out: [u8]) -> i64 {
    let total = input.len
    let n: u64 = if total < out.len { total } else { out.len }
    for i in 0..n {
        let c = input[i]
        out[i] = if c >= 97u8 && c <= 122u8 { c - 32u8 } else { c }
    }
    total.to_i64()
}
```

- Syntax is `@export("exact_c_symbol")` on a free `pub fn`; the exported symbol is the literal string, the Blood name is irrelevant. `@export` without a name also exists; use the string form when Java/C binds by name.
- `@export` rejects `signal_safe` (only `@c_fn`, used for callbacks into Blood) and rejects `@budget`, `provide` (arena or layer), and task scopes with `extern_signature`.
- `--cdylib` auto-roots every `@export`; a needs-free `@export` is a program root and may `provide` layers itself.
- `@derive(abi.C)` emits C11 declarations/out-sink helpers for `@export`/`extern service` items, but for a renamed `@export("NAME")` it currently spells the Blood function name, so use the build's `--emit-header` output as the source of truth.

### 1.3 C ABI type mapping (verified in emitted header)

| Blood parameter / return | Emitted C type (header) |
| --- | --- |
| `i8`, `u8`, `i16`, `u16`, `i32`, `u32`, `i64`, `u64` | `int8_t`, `uint8_t`, `int16_t`, `uint16_t`, `int32_t`, `uint32_t`, `int64_t`, `uint64_t` |
| `bool` | `bool` |
| `f32`, `f64` | `float`, `double` |
| `[u8]` / `[T]` parameter | `const uint8_t *name_ptr, size_t name_len` (pointer + element count; `size_t` bytes for `[u8]`) |
| `mut out: [u8]` / `mut [T]` parameter | `uint8_t *out_ptr, size_t out_len` (writable pointer + current length) |
| `Option<std.ffi.Ptr<u8>>` parameter | `const uint8_t *p` (nullable single pointer, no length) |
| unit return | `void` |
| slices as return type | Not allowed (`c_abi_ret`); return a length/scalar or write through an out-pointer / `mut` slice |

Verified header lines from the test build:

```c
extern int32_t kbffi_add(int32_t a, int32_t b);
extern bool kbffi_is_pos(int32_t x);
extern uint64_t kbffi_ptr_addr(const uint8_t *p);
extern double kbffi_scale(double x, float k);
extern void kbffi_sink_free(uint64_t h);
extern uint64_t kbffi_sink_new(void);
extern uint32_t kbffi_trap(uint32_t i);
extern int64_t kbffi_upper(const uint8_t *input_ptr, size_t input_len, uint8_t *out_ptr, size_t out_len);
```

By-value `@repr(C)` structs/unions cross as C structs; `CFn<fn(..) -> R>` becomes its own C function-pointer typedef in `--emit-header`; `@export("NAME") const` holding one integer or bool literal becomes `#define NAME value`.

### 1.4 Build flags and macOS output

```sh
blood --db "$DB" build kbffi --cdylib -o out/libkbffi.dylib --emit-header out/kbffi.h
blood --db "$DB" build kbffi --cdylib --rt-prefix kbx -o out/libkbffi_pfx.dylib --emit-header out/kbffi_pfx.h
```

- `--cdylib` selects a C-ABI shared library. `-o OUT` is required (`build requires -o OUT` without it, **verified**); the output takes the exact filename you give (use `.dylib` on macOS, `.so` on ELF, `.wasm` with `--cdylib --target wasm32-unknown-unknown`).
- **verified** macOS arm64 output: `Mach-O 64-bit dynamically linked shared library arm64`, install name `@rpath/libkbffi.dylib`, `LC_BUILD_VERSION` minos 15.0, links only `/usr/lib/libSystem.B.dylib`. Exported symbols in `nm -gU`: `_kbffi_add`, `_kbffi_sink_free`, `_kbffi_sink_new`, `_kbffi_trap`, `_kbffi_upper`, plus the default runtime hooks `_blood_thread_enter`, `_blood_thread_leave`, `_blood_last_trap_code`, `_blood_last_trap_msg`, `_blood_cdylib_last_trap` (the Mach-O leading underscore is normal).
- `--emit-header PATH` writes a self-contained C11 header (generated by `--cdylib|--staticlib`): include guard derived from the header filename (`KBFFI_H`, `KBFFI_PFX_H`), `<stdbool.h>`, `<stddef.h>`, `<stdint.h>`, `extern "C"` wrapper, a pointer-aliasing contract comment, the exported prototypes, and the five embedding hooks. It is also valid for `--staticlib`.
- `--staticlib` publishes an Apple arm64 static archive with Apple's `libtool` instead of a dylib; same `@export` roots, same hidden runtime, same header, one arm64 slice per archive (macos-arm64, ios-arm64, ios-sim-arm64, maccatalyst-arm64, tvos-*, visionos-*, watchos-*).
- `--rt-prefix <name>` (valid with `--cdylib` or `--staticlib`; refused for executables, `--dylib`, `--export-rt`, `--emit-ir`) renames the declared and exported host hooks to `<name>_thread_enter`, `<name>_thread_leave`, `<name>_last_trap_code`, `<name>_last_trap_msg`, `<name>_cdylib_last_trap`. **verified**: with `--rt-prefix kbx`, `nm -gU` shows `_kbx_cdylib_last_trap`, `_kbx_last_trap_code`, `_kbx_last_trap_msg`, `_kbx_thread_enter`, `_kbx_thread_leave` and no `_blood_*` exports; the header declares the same `kbx_*` names.
- `--dev`/`--release`, `--opt`, `--lto`, `--target TRIPLE`, `--symbols` compose with `--cdylib`. `blood profile --cdylib` is not implemented yet.

### 1.5 Trap firewall and embedding runtime contract

- In native `--cdylib`/`--staticlib` builds, every host-facing `@export`/`@c_fn` wrapper (except `signal_safe: true`) arms a per-call trap boundary (nested boundaries are saved/restored). A trap inside the wrapper stops at the boundary without unwinding across foreign C frames; recovery restores runtime-managed state (mutex poisoning, scopes, budgets, drop lists, arena scratch) and skips general user `defer` handlers.
- A trapping call answers its type's zero sentinel (`0`, `false`, NULL) and sets that thread's trap record. Read `blood_cdylib_last_trap()` (or `<prefix>_cdylib_last_trap()`) right after every call; a healthy call clears the record. `blood_last_trap_code()` and `blood_last_trap_msg()` give detail. **verified**: calling an out-of-bounds export returned sentinel `0`, `blood_cdylib_last_trap()` returned `1`, and `blood_last_trap_msg()` pointed to `trap: bounds_check in kbffi:kbffi.lib.c_trap at pkg/lib/lib.blood:30: index 99 out of bounds for len 3`; a subsequent healthy call cleared the trap code back to `0`.
- Because the sentinel can equal a valid result (for example a total length of `0`), always test `last_trap` after the call, not just the return value.
- Foreign threads (any thread not created by the Blood runtime, including JVM thread-pool threads that call in) register lazily on first allocation; call `blood_thread_enter()` (or `<prefix>_thread_enter()`, returns `0`) at thread start and `blood_thread_leave()` before the thread exits to release its arena block and flush its buffer cache immediately. The runtime installs no signal handler. **verified**: both hooks are exported, `blood_thread_enter()` returns `0`, and calls work before/after entering and leaving.
- Per-message `@export` crossings carry `_setjmp` + `std.hot` crossing overhead (the compiler's pain log records about 11.0M/s batched vs about 1.76M/s per-message). Batch work into one exported call when crossing a hot boundary.

## 2. Sizing-probe `(ptr, cap) -> total_len` convention

The `pkg/diff` C ABI (`ffi.blood`) defines the convention this repo uses for variable-length outputs:

```blood
/// Copies `src[0..min(src.len, cap)]` into the caller's `out` and returns `src.len`.
priv fn finish(src: [u8], mut out: [u8]) -> i64 {
    let total = src.len
    let ret = as_len(total)
    if ret < 0i64 { return ret }
    let copy_n: u64 = if total < out.len { total } else { out.len }
    for i in 0..copy_n { out[i] = src[i] }
    ret
}
```

Rules for the convention:

1. **Two-step sizing.** The writer returns the **total** byte count it needs (`src.len`), regardless of the buffer capacity supplied. It writes `min(total, cap)` bytes. A caller sizes a buffer with a `cap == 0` call, typically `(NULL, 0)`, then allocates `total` bytes and calls again.
2. **Output slices.** An output parameter is `mut out: [u8]` in Blood, which crosses as `(uint8_t *out_ptr, size_t out_len)`; `out_len` is the capacity the caller lends, and the return value is the full answer length. Never depend on the returned value being `<= cap`: a short buffer gets a truncated prefix and still receives `total`. On the second call check `returned == probed` before trusting the buffer.
3. **Error reporting in-band.** `pkg/diff` uses `i64` returns with `-1` (`BDIFF_ERR_OVERFLOW`) when the total cannot be stated in 64 bits and `-2` (`BDIFF_ERR_INVALID`) for a bad handle/flags, so a caller that gets a negative value never sees a wrapped or truncated length. A trap also surfaces as the zero sentinel (`0`), so check `last_trap` after every call.
4. **Pointer/length promise enforced at entry.** `(NULL, 0)` is the one legal null and is how a sizing probe asks for a length without lending a buffer. `(NULL, n)` with `n > 0`, lengths `>= 2^48` on 64-bit, elements-byte-count overflow, and address wraparound trap `assertion_failed` before the body runs. Nonempty regions must refer to live memory; output buffers must be **disjoint** from inputs and from each other whenever at least one slice is `mut` (entry wrappers trap pairwise overlap); read-only inputs may overlap.
5. **Pure prefix copy helper.** Copy available prefix bytes with `std.slice.copy_bytes(mut out, src)` (or the explicit loop above) and return the full `src.len()`, independently of the copied count. For fixed-layout binary answers (header + records), `pkg/diff`'s variadic helpers `put_u32_cap` / `put_u64_cap` write little-endian fields only while `at + width <= limit`, so a truncated buffer gets a truncated field and never a store past its end; `packed_total(header, count, record)` guards the multiplication with `count > (u64.MAX - header) / record` and returns `-1` on overflow.
6. **Optional chained lengths.** For a single allocation, a first call can return the output byte length, and a second reads or copies it; `pkg/diff`'s registry pattern (`blood_differ_new -> u64` handle via `std.hot.try_box_new_shared`, `blood_differ_lines`, `blood_differ_free` via `try_box_drop`) shows the stateful variant: the handle is an opaque 64-bit value, `0` means allocation failed, and the caller serializes free with updates.
7. **Java side.** Probe with `(0L, 0L)` pointer/length, allocate `MemoryUtil.memAlloc((int) total)` or `MemorySegment`-free JNA `Memory`, call again with the returned capacity, check `ret == total` and `last_trap == 0`, then read only `min(ret, cap)` bytes. Do not allocate the output inside Blood and return it without an explicit free contract.

## 3. Java 21 native calling without `--enable-preview`

### 3.1 Options present on PrismLauncher's library set

Checked under `$HOME/Library/Application Support/PrismLauncher/libraries` (read-only inspection with `javap`):

- **LWJGL 3.3.3** (already a Minecraft/PrismLauncher runtime dependency):
  - `org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3.jar` contains `org.lwjgl.system.Library`, `SharedLibrary`, `FunctionProvider`, `NativeResource`, `JNI`, `MemoryUtil`, `MemoryStack`, `Configuration`, `Callback`, `CallbackI`.
  - `org/lwjgl/lwjgl-natives-macos-arm64/3.3.3/lwjgl-natives-macos-arm64-3.3.3.jar` contains `macos/arm64/org/lwjgl/liblwjgl.dylib`. LWJGL's `Library` static initializer calls `loadSystem("org.lwjgl", JNI_LIBRARY_NAME)` and extracts/loads this native library from the classpath (or from `org.lwjgl.librarypath` / `java.library.path`); `MemoryUtil`'s static initializer calls `Library.initialize()`, and `JNI` has `static { Library.initialize(); }`.
- **JNA 5.14.0** is also present: `net/java/dev/jna/jna/5.14.0/jna-5.14.0.jar` and `jna-platform-5.14.0.jar`. This is a second zero-flag option with no LWJGL natives jar requirement (JNA carries its own native dispatch).
- **Java 21 Foreign Function & Memory API** (`java.lang.foreign`, JEP 442) is **preview** in Java 21: compiling or running it requires `--enable-preview` (and `--release 21`). It is therefore not a zero-flag option on stock Java 21; plain JNI via LWJGL 3.3.3 or JNA 5.14.0 is.
- A hand-written JNI C shim (`System.load(absPath)` + `native` methods + `clang -shared -fPIC` bridge with `-I$JAVA_HOME/include -I$JAVA_HOME/include/darwin`) works without flags but adds a build step; LWJGL removes it.

Installed JVM used for verification: Temurin `openjdk 21.0.13.1`; LWJGL 3.3.3 and JNA 5.14.0 tests compiled and ran with **no** preview/foreign/add-opens flags.

### 3.2 LWJGL 3.3.3 API facts (from `javap -public`)

```text
public final class org.lwjgl.system.Library {
  public static SharedLibrary loadNative(String module, String name);
  public static SharedLibrary loadNative(Class<?>, String module, String name);
  public static SharedLibrary loadNative(Class<?>, String module, String name, boolean bundledWithLWJGL);
  ...
}
public interface org.lwjgl.system.SharedLibrary extends FunctionProvider, NativeResource, Pointer {
  String getName(); String getPath();
  long getFunctionAddress(CharSequence symbol);   // inherited default from FunctionProvider
  long getFunctionAddress(ByteBuffer symbol);     // inherited abstract
  void free();                                    // inherited from NativeResource (AutoCloseable)
}
public interface org.lwjgl.system.FunctionProvider {
  default long getFunctionAddress(CharSequence symbol);
  long getFunctionAddress(ByteBuffer symbol);
}
```

- `Library.loadNative(module, name)`: when `name` is an **absolute path** (for example `/path/libkbffi.dylib`), LWJGL calls `dlopen` on it directly (verified in `Library` bytecode: `Paths.get(name).isAbsolute() -> apiCreateLibrary(name)`). The `module` argument may be `null` (or a label such as `"kbffi"`). A bare name instead searches classpath, `org.lwjgl.librarypath`, `java.library.path`, and system paths.
- `JNI` is a class of `static native` dispatchers whose final parameter is always `long __functionAddress`. Method names encode byte/short signedness and return type, and are **overloaded by parameter types**, not named per full signature (for example `invokeI(int, int, long)` calls `int f(int, int)`, `invokeI(int, long)` calls `int f(int)`, `invokePPPPP(long, long, long, long, long)` calls `long f(long, long, long, long)`). `J`/`N`/`P` all pass a 64-bit `long` on arm64 LP64, so pointers, `size_t`, `int64_t`, and `uint64_t` all use `long` arguments. Not every C signature exists (the class only carries what LWJGL's own bindings need); if a method is missing, use JNA or a JNI shim, or LWJGL's `libffi` module if present.
- Call the `JNI.invoke*` path only after the LWJGL JNI native library (`liblwjgl.dylib`) has been loaded: putting `lwjgl-3.3.3.jar` and `lwjgl-natives-macos-arm64-3.3.3.jar` on the classpath is enough (touching `Library`, `MemoryUtil`, or `JNI` triggers loading).

### 3.3 Exact zero-flag Java 21 binding (LWJGL 3.3.3) - **verified**

```java
import org.lwjgl.system.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

public class TestKb {
    static void check(boolean c, String m) { if (!c) throw new AssertionError(m); }

    public static void main(String[] args) {
        String path = args[0];                                   // absolute path to libkbffi.dylib
        SharedLibrary lib = Library.loadNative(null, path);      // absolute path -> dlopen directly

        long pAdd   = lib.getFunctionAddress("kbffi_add");
        long pNew   = lib.getFunctionAddress("kbffi_sink_new");
        long pFree  = lib.getFunctionAddress("kbffi_sink_free");
        long pUpper = lib.getFunctionAddress("kbffi_upper");
        long pTrap  = lib.getFunctionAddress("kbffi_trap");
        long pEnter = lib.getFunctionAddress("blood_thread_enter");
        long pLeave = lib.getFunctionAddress("blood_thread_leave");
        long pLastTrap = lib.getFunctionAddress("blood_cdylib_last_trap");
        long pTrapMsg  = lib.getFunctionAddress("blood_last_trap_msg");

        // Register this foreign (JVM) thread with the Blood runtime (optional; returns 0).
        int entered = JNI.invokeI(pEnter);

        // int32_t kbffi_add(int32_t, int32_t)
        int sum = JNI.invokeI(40, 2, pAdd);                      // 42

        // int64_t kbffi_upper(const uint8_t *in, size_t in_len, uint8_t *out, size_t out_len)
        byte[] input = "hello, blood".getBytes(StandardCharsets.UTF_8);
        ByteBuffer in = MemoryUtil.memAlloc(input.length);
        in.put(input).flip();

        // Sizing probe: (NULL, 0) returns total length without writing.
        long total = JNI.invokePPPPP(MemoryUtil.memAddress(in), input.length, 0L, 0L, pUpper); // 12
        check(total == (long) input.length, "probe");

        ByteBuffer out = MemoryUtil.memAlloc((int) total);
        long ret = JNI.invokePPPPP(MemoryUtil.memAddress(in), input.length,
                                   MemoryUtil.memAddress(out), total, pUpper);
        byte[] got = new byte[(int) ret];
        out.get(got);
        check(ret == total && new String(got, StandardCharsets.UTF_8).equals("HELLO, BLOOD"), "upper");

        // Short buffer: writes min(total, cap) = 5 bytes, still returns total = 12.
        int cap = 5;
        ByteBuffer small = MemoryUtil.memAlloc(cap);
        long ret2 = JNI.invokePPPPP(MemoryUtil.memAddress(in), input.length,
                                    MemoryUtil.memAddress(small), cap, pUpper);
        byte[] part = new byte[cap];
        small.get(part);
        check(ret2 == total && new String(part, StandardCharsets.UTF_8).equals("HELLO"), "short");

        // uint64_t kbffi_sink_new(void) / void kbffi_sink_free(uint64_t)
        long h = JNI.invokeJ(pNew);
        JNI.invokePV(h, pFree);
        check(h == 42L, "handle");

        // Trap firewall: out-of-range index traps; wrapper returns 0 sentinel and records the trap.
        int sentinel = JNI.invokeI(99, pTrap);
        int trapCode = JNI.invokeI(pLastTrap);
        long msgPtr  = JNI.invokeP(pTrapMsg);
        check(sentinel == 0 && trapCode != 0 && msgPtr != 0L, "trap");
        String msg = MemoryUtil.memUTF8(msgPtr);

        // A healthy call clears the trap record.
        int healthy = JNI.invokeI(1, 2, pAdd);
        check(healthy == 3 && JNI.invokeI(pLastTrap) == 0, "cleared");

        JNI.invokeV(pLeave);                                     // void blood_thread_leave(void)
        MemoryUtil.memFree(in);
        MemoryUtil.memFree(out);
        MemoryUtil.memFree(small);
        // No lib.free(): it calls dlclose, and this thread would later exit into unmapped code (BLD-001).
    }
}
```

Compile and run (no `--enable-preview`, no `-Djava.library.path`, no JNI shim):

```sh
BASE="$HOME/Library/Application Support/PrismLauncher/libraries"
LJ="$BASE/org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3.jar"
NJ="$BASE/org/lwjgl/lwjgl-natives-macos-arm64/3.3.3/lwjgl-natives-macos-arm64-3.3.3.jar"
javac -cp "$LJ" -d classes TestKb.java
java -cp "$LJ:$NJ:classes" TestKb /abs/path/libkbffi.dylib
```

Verified output:

```text
blood_thread_enter() = 0
kbffi_add(40, 2) = 42
kbffi_upper probe total = 12
kbffi_upper full = HELLO, BLOOD (ret=12)
kbffi_upper short cap=5 returned 12 prefix=HELLO
kbffi_sink handle = 42
kbffi_trap(99) sentinel = 0 last_trap=1 msg=trap: bounds_check in kbffi:kbffi.lib.c_trap at pkg/lib/lib.blood:30: index 99 out of bounds for len 3
after healthy call: kbffi_add(1, 2) = 3 last_trap=0
ALL OK
```

### 3.4 LWJGL JNI dispatcher cheat sheet

| C signature (Blood) | Java `JNI` call (function address always last) |
| --- | --- |
| `int32_t f(int32_t, int32_t)` | `JNI.invokeI(a, b, fn)` |
| `int32_t f(int32_t)` / `uint32_t f(uint32_t)` | `JNI.invokeI(x, fn)` (also `invokeI(boolean, long)` for bool parameter) |
| `int64_t f(const uint8_t *p, size_t n)` | `JNI.invokePPJ(p, n, fn)` |
| `int64_t f(uint8_t *out, size_t cap)` | `JNI.invokePPJ(out, cap, fn)` |
| `int64_t f(const uint8_t *in, size_t in_len, uint8_t *out, size_t out_len)` | `JNI.invokePPPPP(pIn, inLen, pOut, outLen, fn)` |
| `uint64_t f(void)` / `int64_t f(void)` | `JNI.invokeJ(fn)` |
| `void f(uint64_t h)` / `void f(void)` | `JNI.invokePV(h, fn)` / `JNI.invokeV(fn)` |
| `const char *f(void)` | `JNI.invokeP(fn)` |
| `double f(double, float)` | `JNI.invokeD(double, float, fn)` (see `JNI` overload list; verify with `javap`) |
| `bool f(int32_t)` | `JNI.invokeZ(int, long)`-family or `invokeI` for int-sized bool; check the `JNI` overloads first |

Look up any other combination with `javap -cp "$LJ" -public org.lwjgl.system.JNI` - the name only encodes byte/short signedness and the return type; the Java overload selected is the exact parameter list plus trailing `long __functionAddress`. For pointer arguments use `MemoryUtil.memAddress(ByteBuffer)` (or `MemoryStack`: `try (MemoryStack s = MemoryStack.stackPush()) { ByteBuffer b = s.malloc(n); ... }`); keep direct buffers alive until the call returns; `MemoryUtil.memAddressSafe` maps null to `0L`. `Library.loadNative(Class, module, name)` also works when loading from a specific class's classpath resources instead of an absolute file.

### 3.5 JNA 5.14.0 alternative (zero flags, no LWJGL natives jar) - **verified**

JNA is in PrismLauncher's libraries and needs only `jna-5.14.0.jar` on the classpath. It dispatches C ABI calls from Java with a declared `Library` interface:

```java
import com.sun.jna.*;
import java.nio.charset.StandardCharsets;

public class TestJna {
    public interface Kb extends Library {
        int kbffi_add(int a, int b);
        long kbffi_upper(Pointer in, long inLen, Pointer out, long outLen); // LP64: size_t == long
        long kbffi_sink_new();
        void kbffi_sink_free(long h);
        int blood_cdylib_last_trap();
    }

    public static void main(String[] args) {
        Kb kb = Native.load(args[0], Kb.class);                  // absolute .dylib path
        int sum = kb.kbffi_add(40, 2);                           // 42
        byte[] input = "hello, blood".getBytes(StandardCharsets.UTF_8);
        Memory in = new Memory(input.length);
        in.write(0, input, 0, input.length);
        long total = kb.kbffi_upper(in, input.length, Pointer.NULL, 0L);   // sizing probe
        Memory out = new Memory(total);
        long ret = kb.kbffi_upper(in, input.length, out, total);
        byte[] got = out.getByteArray(0, (int) ret);             // "HELLO, BLOOD"
        long h = kb.kbffi_sink_new();
        kb.kbffi_sink_free(h);
        int trap = kb.blood_cdylib_last_trap();                  // 0
    }
}
```

```sh
JNA="$BASE/net/java/dev/jna/jna/5.14.0/jna-5.14.0.jar"
javac -cp "$JNA" -d classes TestJna.java
java -cp "$JNA:classes" TestJna /abs/path/libkbffi.dylib
# -> jna add = 42, jna probe total = 12, jna upper = HELLO, BLOOD ret=12, jna handle = 42 last_trap=0
```

On LP64 platforms (macOS arm64, Linux x86-64/arm64) `size_t` is 8 bytes, so `long` maps `size_t` correctly; use `com.sun.jna.NativeLong` if a 32-bit target must be supported. `Pointer.NULL` is the `(NULL, 0)` probe. JNA automatically converts `boolean` to 32-bit C `int` (use `byte`/`int` explicitly if a C `bool` return matters), and Java `String` parameters map to NUL-terminated C strings (prefer `byte[]`/`Memory` for UTF-8 length-delimited slices).

### 3.6 Binding checklist (macOS arm64, Java 21, no flags)

1. In `package.blood`: `ffi: Ffi { symbols: ["<prefix>_*"] }`; `caps: []` is fine for a pure library.
2. In `.blood`: `namespace ...`, `@export("c_name")` on `pub fn`; use `[u8]` / `mut [u8]` for length-delimited buffers, scalar returns for sizing totals (`i64` with negative overflow sentinels), and 64-bit opaque handles from `std.hot.try_box_new_shared` for state.
3. Build: `blood --db <dir> build <pkg> --cdylib -o libfoo.dylib --emit-header foo.h` (optionally `--rt-prefix foo` when several Blood dylibs share one process).
4. Host: `Library.loadNative(null, absAbsPath)` (or JNA `Native.load`), bind symbols with `getFunctionAddress`, call through `JNI.invoke*` with the function address last; always check the `*_cdylib_last_trap()` hook after each call.
5. Buffer discipline: probe with `(0, 0)`, allocate the returned total, re-call with that capacity, assert `ret == total`, keep input/output buffers disjoint, free buffers via `MemoryUtil.memFree`. Never free the library itself (`BLD-001`).
6. Threads: call `blood_thread_enter()` at entry and `blood_thread_leave()` at exit for every JVM/foreign thread that calls into the dylib, and do not call Blood exports from a JVM signal handler.
