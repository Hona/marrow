# Blood 0.0.13 reference: ownership, effects, failures, and package capabilities

Verified against the Blood 0.0.13 binary (`blood 0.0.13 (#a5e704d9)`) with `blood check`, `blood test`, and `blood lint` on macOS. Every positive example in this file compiled and passed; negative diagnostics are quoted from the checker or linter.

---

## 1. Ownership and parameter conventions

Blood uses **Zero-RC, strict ownership**. On 64-bit hosts, `buf<T>` is 24 bytes `{ ptr, len, cap }`, `str` is 24 bytes with up to 23 bytes inline (SSO), and `Vec`/`Box<T>` wrap one buffer. Heap data has one owner. There are no hidden reference counts or copy-on-write; `Shared<T>`, `Channel<T>`/`Sink<T>`, and recursive enum cells use explicit atomic counts.

### 1.1 Parameter modes (declaration and call site)

| Declaration | Meaning | Call site | Notes |
|---|---|---|---|
| `x: T` | read borrow (default) | `f(x)` | Cannot be written, returned as owner, stored, or moved out. |
| `mut x: T` | exclusive borrow | `f(mut x)` | Write `mut` at the declaration **and** at the call. Dot-call receivers supply `mut` automatically. |
| `move x: T` | ownership transfer | `f(move x)` | Write `move` at the declaration **and** at the call. Dot-call receivers supply `move` automatically. |

`let` is mutable by default: write `let n: u64 = 0`, then `n += 1`. Do not write `let mut` (Blood `0.0.21+` removed it and rejects it with a compile error; it is no longer a legacy no-op).

### 1.2 Bare read params (borrow)

```blood
pub struct Boxed { n: u64, label: str }

@derive(Copy)
pub struct Point { x: i64, y: i64 }

pub fn area(p: Point) -> i64 { p.x * p.y }                 // reads Copy fields
pub fn label_len(b: Boxed) -> u64 { b.label.len() }        // borrows b.label
pub fn owned_label(b: Boxed) -> str { b.label.clone() }    // clone to return an owner
pub fn owned_label2(move b: Boxed) -> str { b.label }      // or take b by move
```

Returning or storing an owned value from a read parameter requires `move` on the parameter or `.clone()`:

- `pub fn f(s: str) -> str { s }` → `moved_read_param`: *cannot move out of read parameter `s`; parameter 1 is a read borrow; its value is moved into an owned result here - write `move` on that parameter, or `.clone()` it*.
- `Boxed { n: 0, label: b.label }` from `b: Boxed` → `moved_read_param`.
- `pub fn f(n: u64) { n += 1 }` → `cannot_mutate_immutable_borrow`: *this parameter is a read borrow, so it cannot be written through: declare it `mut` in the signature (`mut x: T`) and pass `mut x` at every call site, or mutate an owned `x.clone()`*.
- `pub fn f(v: Vec<u64>) { v.push(1) }` → `cannot_mutate_immutable_borrow`: *this argument is a read borrow, so it cannot be passed `mut`: declare that parameter `mut p: T` in the signature, or pass an owned `p.clone()` here*.

### 1.3 `mut` at declaration and call site

```blood
pub fn bump(mut n: u64) { n += 1 }
pub fn push_one(mut v: Vec<u64>) { v.push(1) }

pub fn calls() -> u64 {
    let n: u64 = 41
    bump(mut n)                 // mut repeated at call site
    let v: Vec<u64> = []
    push_one(mut v)
    v.push(2)                   // dot-call supplies receiver mut automatically
    n
}
```

- `bump(n)` → `convention_mismatch`: *takes argument 1 by `mut`, but this argument is `view`; the callee writes it: write `mut` at the call*.
- The `mut` argument must be a place (local, field, or `v[i]`); a non-place gives `invalid_inout_argument`.
- Two arguments of one call that borrow the same `mut` root give `aliased_call_arguments`: *argument 2 uses the same place argument 1 lends `mut` - pass two disjoint places...*

### 1.4 `move` at declaration and call site

```blood
pub fn take_vec(move v: Vec<u64>) -> u64 { v.len() }

pub fn use_move() -> u64 {
    let v: Vec<u64> = [1, 2, 3]
    take_vec(move v)
}
```

- Using `v` after `take_vec(move v)` → `use_after_move`: *use of moved value `v` (moved at expr N) - `.clone()` `v` before moving it*.
- A local's **last use** moves it for free: `let a = take(v); a + v.len()` (without `move`) still moves `v` at the call and then rejects `v.len()` with `use_after_move`. Passing a field of a read parameter without `move` still requires the keyword: `take(s.v)` where `s: S` is a read param → `convention_mismatch`: *takes argument 1 by `move`, but this argument is `view`; the callee keeps this argument: write `move` on it, or `.clone()` it*.
- `take(move s.v)` on a local struct compiles.
- Indexed places cannot be moved: `move v[i]` is `move_from_index`. Use `std.Vec.take(mut v, i)` / `std.Vec.replace(mut v, i, move x)` or `std.mem.take`/`std.mem.replace`.

### 1.5 Loop ownership

Verified behavior for arrays, `[T]`, and `Vec<T>`:

- `for x in xs` borrows each element.
- `for x in mut xs` binds the element in place: `for x in mut v { x += 1 }` compiles. Mutating, reassigning, or passing `mut xs` inside the loop gives `aliased_loop_source`: *cannot mutate `v` while iterating over it (borrowed at expr N) - collect edits or iterate over a `.clone()`*. A read or `view` source gives `cannot_mutate_immutable_borrow`.
- `for x in move xs` consumes the `Vec` and transfers each item: `for x in move v { out.push(x + 1) }` compiles; using `v` after the loop gives `use_after_move`.

---

## 2. `from { a, b }` borrow bounds

A function that returns a borrowed view must name which parameters the result may borrow from:

```blood
pub fn pick(which: bool, a: str, b: str) -> view str from { a, b } {
    if which { a } else { b }
}
```

Verified:

- Compiles and `pick(true, "x", "y") == "x"`, `pick(false, "x", "y") == "y"`.
- Omitting a lender: `-> view str from { a }` returning `b` → `view_escapes`: *the result borrows param 2, which its `from` does not name*.
- `from {}` states that the result owns what it returns and borrows nothing. `pub fn pick(a: str) -> view str from {} { a }` → `view_escapes`: *the result borrows param 0, which its `from` does not name*.
- `from { a, c }` with no parameter `c` → `unbound_name: c`.
- When a visible borrow result has **one** borrowable input, the clause can be elided (it elides to that input). With several inputs, write `from { lender }` (see `gaps.md`). The checker does not unfold named result fields to infer lenders.
- A local cannot escape through `from`: `let b = a; take(move b); a.n` where `let b = a` made `b` a borrow of local `a` → `view_escapes`: *`b` borrows `a` here ... `b` holds a view of local `a` past its scope...*
- Views do not keep their lender alive. A `[T]` or borrowed `str` view used after a conflicting write or move traps `change_under_view` at runtime.

Closure types use the same clause to state what the callback result may borrow from, for example `fn twice<T>(x: T, f: |T| -> T from { f }) -> T { f(f(x)) }` (verified) and `std.sys.Fs.with_lock`'s `f: || -> R from { f } fails E`. `from {}` also appears on owned-result operations such as `std.url.parse(...) -> Url from {}`.

---

## 3. Copy vs `.clone()`

Ownership is declared once on the type:

| Type declaration | Behavior |
|---|---|
| `@derive(Copy)` (or `@derive(Copy, Eq)`) | Copies bitwise on assignment and by-value use. No `.clone()` needed. |
| `linear struct` / `linear enum` | Must be consumed exactly once; cannot be copied. |
| Any other struct/enum (including `str`, `Vec`, `Bytes`, `Map`) | Affine: one owner; duplicate with `.clone()`, or own a view with `.to_owned()`. |

```blood
@derive(Copy)
pub struct Point { x: i64, y: i64 }

pub fn copy_point(p: Point) -> Point {
    let q = p                                   // bitwise copy
    Point { x: p.x + q.x, y: q.y }
}

pub struct Boxed { n: u64, label: str }

pub fn clone_boxed(b: Boxed) -> Boxed {
    let c = b.clone()                           // independent second owner
    Boxed { n: b.n + c.n, label: c.label }
}
```

Verified diagnostics and behavior:

- `@derive(Copy)` on `pub struct BadCopy { s: str }` → `invalid_copy`: *field `s` holds text, which never copies: drop `Copy` from the type's `@derive(...)`, or change the field*.
- `.copy()` is retired (`dot_call`: write `.clone()`, `.to_owned()`, or drop it on `std.Copy`).
- `.clone()` on a linear type or a generic without `std.Clone` → `not_copyable`: *`.clone()` on a type parameter needs `std.Clone` in its bounds...*
- `let b = a` on a non-Copy local does not make an independent heap owner: the checker treats `b` as a borrow of `a` (diagnostic: *`b` borrows `a` here*) or a move, depending on later use. Verified: `let a: Vec<u64> = [1]; let b = a; b.len() + a.len()` compiles, but `b.push(2); ... a.len()` → `use_after_move`; `let b = a; a.label.push("y")` on a heap `str` → `live_view`: *cannot mutate or move `a` while view `b` borrows it (borrowed at expr N) - finish using `b` first or `.clone()` it*; `take(move b); a.n` → `view_escapes`. **Use `.clone()` when you need two owners.**
- Copy a `Copy` field into a `let` before moving the struct: `let n = item.count` then move `item`.
- `@interior_mut` is restricted to the `std`/compiler realms; application code uses `std.sync` types instead.

`str` / `Vec` / `Bytes` methods that already return an owned value do not need a trailing `.clone()` (for example `b.to_str()?`); `get_view`/`get_cloned` avoid clone-on-hit from `get`. (`traps.md` has the full silent-clone table.)

---

## 4. Linear handles

`linear struct` and `linear enum` values **must be consumed exactly once** on every exit path.

```blood
pub linear struct Handle { id: u64 }

pub fn Handle.close(move h: Handle) -> u64 {
    let Handle { id } = move h     // destructuring with move consumes h
    id
}

pub fn open_handle(id: u64) -> Handle { Handle { id } }

pub fn use_linear() -> u64 {
    let h = open_handle(7)
    h.close()                      // dot-call supplies receiver move automatically
}
```

Verified rules:

- Unused linear local `let h = Handle { id: 1 }` → `linear_not_consumed`: *linear value `h` must be consumed before scope exit; a `linear` value must be consumed exactly once: pass it on to the function that consumes it (`close(move x)`, `send(move x)`), or return it*.
- Passing to a read-borrow function `peek(h)` does not consume it → `linear_not_consumed`.
- Consuming twice → `use_after_move`.
- `let h2 = h; let a = close(move h); close(move h2)` → `live_view`: *cannot mutate or move `h` while view `h2` borrows it*. `let h2 = h` does not copy linear values.
- Returning a read-`linear` parameter by value: `pub fn take(h: Handle) -> Handle { h }` → `moved_read_param` (write `move h: Handle`).
- A function returning `Handle` transfers ownership; the caller must consume it.
- `match move t` consumes an Option of a linear value (`Option<H>` verified) and a user `linear enum` when its linear payloads are consumed in the arms (`linear enum Token { Empty, Value(H) }` with `.Value(h) => close(move h)` verified).
- **0.0.13 caveat:** a `linear enum` whose payloads are all Copy or absent (`linear enum Flag { On, Off }`, `Token(u64)`) is still reported `linear_not_consumed` after `match move f { ... }` or `let .Value(n) = move t else { ... }`. Give the enum a linear payload that each arm consumes, or return/pass the enum itself.
- `match move` is the supported consumption form for `Option<linear T>`; `if x is`, `let ... else`, and `while ... is` reject linear payloads (see `language.md`).
- Collections of linear items: `Vec.new_linear<T>()` returns a linear `Vec` that must itself be consumed (for example with `Vec.drain_with(move v, |move x| ...)`); use `push_linear` / `pop_linear`. A plain `Vec.new` `v` holding linear items leaks at scope exit with `linear_not_consumed` if `v` is not consumed.
- Standard linear handles: `std.os.Fd`, `std.os.DirFd`, `std.ReadMap`, `std.sys.AtomicFile`, `std.sync.Mutex<T>`, `std.sync.Shared<T>`, `std.tasks.Task<T, E>`. Release them with the owner's consuming method, for example `std.sys.Fs.close(move fd)`, `std.ReadMap.close(move map)`, `std.sync.Shared.release_mutex(move s)`, or `AtomicFile.commit(move f)?` / `AtomicFile.abort(move f)`.
- **0.0.13 caveat:** the docs write `close(move self)`, but `self` is a reserved keyword in this binary: `pub fn Handle.close(move self)` is `syntax_error`: *`self` is a keyword; use `r#self` to name it*. Write a named receiver `move h: Handle`; `h.close()` still works as a dot call (`h.close()` verified).
- Cleanup: use `defer` for unconditional LIFO teardown on every exit (return, `?`, `fail`, `break`, `continue`) and `errdefer` for failure-only cleanup. A jump out of a `defer` action (including `return`) is `jump_out_of_defer`: *`return` cannot leave a `defer` action*. A fallible `?` inside `defer { ... }` is allowed to propagate on normal exit (verified).

---

## 5. Effects: `needs { }` and `provide { Layer } { ... }`

Anything outside the program (files, stdio, clock, network, process, etc.) is a **service** named in `needs`. Signature order is always:

```blood
fn f(args) -> ReturnType needs { Services } fails { Errors }
```

Return type always comes before `needs` and `fails`.

```blood
pub struct TooBig { n: u64 }

pub fn f(path: str, n: u64) -> u64 needs { std.sys.Fs } fails { TooBig, std.sys.IoError, std.Malformed } {
    if n > 100 { fail TooBig { n } }
    let s: str = std.sys.Fs.read_text(path)?
    s.len() + n
}
```

Effects are supplied with `provide { Layer } { body }`:

```blood
pub fn save_demo(path: str) -> u8 needs { std.sys.Fs } {
    provide { std.sys.SystemFs } {
        try { std.sys.Fs.write(path, std.bytes.of_str("hi"))?; 0 } catch { std.sys.IoError { .. } => 1 }
    }
}

pub fn main() -> u8 {
    provide { std.sys.SystemStdio } {
        try { std.sys.Stdio.write_out("ok\n")?; 0 } catch { std.sys.IoError { .. } => 1 }
    }
}
```

Verified rules:

- **Roots** (`main`, `test`, a needs-free local-FFI `@export`, a needs-free non-`signal_safe` `@c_fn`) wire host layers directly. `main` gets the matching `std.sys.System*` layer automatically for services it lists in `needs` (also `std.sys.Host` and a service's declared `default` layer).
- **Helpers** need authority for the host service they provide: `fn helper() { provide { std.sys.SystemFs } { ... } }` → `service_wiring`: *cannot provide layer `std.sys.SystemFs` in a non-entry function without holding its service: declare `needs { std.sys.Fs }` on this function (naming the service, not the layer `std.sys.SystemFs`), or wire `provide { std.sys.SystemFs }` at `main` / `test`*. Name the **service** in `needs` and the **layer** in `provide` (`needs { std.sys.Fs }` + `provide { std.sys.SystemFs }` verified).
- A call that needs an unheld service gives `service_wiring`: *this call needs `std.sys.Clock`, which the enclosing definition does not hold - write `needs { std.sys.Clock }` on it, or provide it at the root*. For example `std.time.sleep(std.time.millis(1))` requires `needs { std.sys.Clock }`.
- `main` may also declare `fails { ... }`; an uncaught native failure prints `blood failure: ...` and a trace to stderr, then exits 1.
- Write single-service layers bare: `provide { std.sys.SystemFs }`, `provide { std.tasks.PoolTasks }`, `provide { std.sys.SystemStdio }`. Reserve `Service = Layer` for disambiguation. A multi-name list (`provide { std.sys.SystemFs, std.os.Libc }`) and bundles work.
- **`std.sys.Host` bundle:** supplies `SystemFs`, `SystemClock`, `SystemProcess`, `SystemNet`, `SystemUnix`, `SystemDns`, `SystemPoll`, `SystemSignals`, `SystemEnv`, `SystemStdio`, `SystemTty`, `SystemRandom`, `SystemTlsRoots`. It excludes `std.os.Libc` and `std.tasks.*`. **Charging is lazy per member demanded in the body:** verified with `caps: [.Clock]`, `provide { std.sys.Host } { let _ = std.sys.Clock.now(); 0 }` passes, while adding `std.sys.Fs.exists("/")` fails `service_wiring`: *cannot provide `std.sys.Fs`: package does not declare capability `.Fs`*. Only roots may provide `std.sys.Host` or a bundle wrapping it. Prefer the narrowest `std.sys.*` layer a function uses.
- **`needs { std.mem.Arena }` / `provide { std.mem.Arena } { ... }`:** arena-allocated slices (`std.slice.new`) live only inside the block. Returning one gives `region_escape_return` (`traps.md`); binding outside gives `region_escape_assign`. An empty `needs {}` and `fails {}` are valid explicit clauses (`pub fn f(x: u64) -> u64 needs {} fails {} { x + 1 }` verified).
- Stateful layers may take `view` or `move` constructor params (`mut` is refused as `layer_captures_borrow`), declare `fails { .. }`, bind `let` steps in order on the `provide` frame (dropped LIFO), and register `defer`/`errdefer` cleanup steps. Linear state rules: see `language.md#services`.

---

## 6. Failures: `fails { }`, `fail`, `?`, `??`, `try`/`catch`

### 6.1 Declaring and raising failures

The `fails { ... }` clause names the error types a function can propagate. Tests infer their failure rows and omit `fails`.

```blood
pub struct TooBig { n: u64 }
pub enum Bad { Empty, Overflow { n: u64 } }

pub fn checked(n: u64) -> u64 fails { TooBig } {
    if n > 100 { fail TooBig { n } } else { n }
}

pub fn with_enum(kind: bool) -> u64 fails { Bad } {
    if kind { fail .Empty }
    fail .Overflow { n: 0 }
}
```

- `fail TooBig { n }` works for a struct error; `fail Err.Empty` and `fail Err.Bad { code: 42 }` also compile.
- `fail .Overflow { n: 0 }` / `fail .Empty` shorten the failure only when the variant is unique in the `fails` row (an enum variant). On a **struct** error, `fail .TooBig { n }` is rejected: `unsupported_type`: *`.TooBig` is not a variant of any type in this function's `fails` row (`p1.TooBig`): write the full type, as `Type.TooBig`, or add the error type that declares it*. Write `fail TooBig { n }`.
- `fail` of a type not declared in `fails` gives `unhandled_failure`: *`t.TooBig` is not handled here - add `t.TooBig` to this function's `fails { ... }` clause ... or handle it with `try { ... } catch { ... }`*.
- A `fails` entry must name a struct or enum; otherwise `invalid_error_type`.
- Package error types are usually named `Error`; prefer a `@derive(Copy)` enum over bare bools.
- `needs` lists service wire errors explicitly: `std.sys.Fs.read_text(path)?` raises `std.sys.IoError` and `std.Malformed`, so both must be in `fails` or caught (verified).

### 6.2 `?` (propagate)

`?` passes a failure up to the caller and must be declared in `fails`.

```blood
pub fn propagate(n: u64) -> u64 fails { TooBig } { checked(n)? }
```

- On an `Option`- or `Result`-shaped value, `?` returns `.None` or `.Err(e)` early when the enclosing function returns the **same enum**:

```blood
pub fn opt_q(flag: bool) -> Option<u64> {
    let o: Option<u64> = if flag { .Some(5) } else { .None }
    let x = o?
    .Some(x + 1)
}

pub fn res_q(r: Result<u64, TooBig>) -> Result<u64, TooBig> {
    let x = r?
    .Ok(x + 1)
}
```

- Using `?` on an `Option` inside a function returning `Result` → `type_mismatch`: *`x?` returns the empty or error variant early, so the function must return the same enum*.
- A statement `checked(1)?` in a function without `fails` → `unhandled_failure`.

### 6.3 `??` (default)

`??` turns an `Option`'s `.None` or a failure from a direct call into a fallback value:

```blood
pub fn defaulted(n: u64) -> u64 { checked(n) ?? 0 }
pub fn opt_default(o: Option<u64>) -> u64 { o ?? 7 }
```

Verified limits in 0.0.13:

- `??` works on a direct call that has a `fails` row (`checked(n) ?? 0` drops every failure of `checked`) and on `Option<T>` (`o ?? 7`).
- `??` on a **`Result<T, E>` value** (including `try { ... }`) is rejected: `type_mismatch`: *`??` needs an `Option`-shaped enum: one variant with no fields and one with one*. Use `try { ... } catch { ... }` or `.ok() ?? default` for `Result` values.
- `??` is right-associative (`a ?? b ?? c` is `a ?? (b ?? c)`) and `is` binds tighter than `??`: write `(a ?? .None) is .Some(_)`.

### 6.4 `try { ... } catch { ... }`

```blood
pub fn caught(n: u64) -> u64 {
    try { checked(n)? } catch { TooBig { n: x } => x }
}
```

`try` catches errors raised by `?` in its body. Each arm names one error type (or `_`):

- Catch arms must be **exhaustive**: missing an arm for a possible failure gives `non_exhaustive_match`.
- An arm for a failure the body cannot raise gives `unreachable_catch_arm` (`TooBig { .. } => 0, _ => ?` when only `TooBig` is possible).
- One arm per error type; `A | B` across different error types is `unsupported_pattern`; `|` can combine variants of one error type.
- Re-propagating arm `_ => ?` works after at least one named arm in a multi-error function (verified: `try { two(n)? } catch { TooBig { n: x } => x, _ => ? }` in a function with `fails { Other }`).
- **0.0.13 caveat:** a lone `catch { _ => ? }` arm gives `internal_error: direct seal encode` (a compiler bug). Write each named error arm and let the final arm be `_ => ?`, or use `fail`/`??`.
- **0.0.13 caveat:** a catch arm with a guard such as `TooBig { n } if n > 200 => 1` is refused: `unsupported construct: guard`. Guards are documented for `match` and `catch`, but only `match` guards work in this binary.
- `try { ... }` without `catch` evaluates to `Result<T, E>` of the body's failures; verified: `pub fn try_result(n: u64) -> Result<u64, TooBig> { try { checked(n)? } }`.
- Catch arms can return any value matching the other branches of `try`.
- Linters (advice/warning, `blood lint`; `blood check` passes): `silent_catch` warns on a catch-all `_` arm that drops the failure: *catch-all arm drops the failure: it neither fails again, reports it, nor returns an error value*; `empty_catch_swallow` warns on arms returning `()` or `""`: *`catch` arm silently swallows failure by returning `()` ... propagate with `?`, re-fail, log/handle explicitly, or return a meaningful fallback*. `silent_try_discard` flags discarding a `try` expression's `Result`.

### 6.5 `Option` and `Result`

```blood
pub fn some_none(flag: bool) -> Option<u64> {
    if flag { .Some(42) } else { .None }
}

pub fn none_typed() -> Option<u64> { Option<u64>.None }   // no expected type: qualify

pub fn result_pair(flag: bool) -> Result<u64, TooBig> {
    if flag { .Ok(1) } else { .Err(TooBig { n: 2 }) }
}
```

- Expressions: use `.Some(x)`, `.None`, `.Ok(x)`, `.Err(e)` when the expected type is known; otherwise qualify `Option<u64>.None`, `Option.Some(x)`, `Result.Ok(x)`. A bare `Some(1)` in expression position is `unbound_name: Some`.
- Single-field named variants take positional syntax (Rule P′): `.Some(x)`, `.Ok(x)`, `.Err(e)`; the named form `Option.Some { value: x }` still parses. In `match`, `is`, and `let ... else` patterns, `.Some(v)`, `Option.Some(v)`, and bare `Some(v)` all work.
- `Option` has `.is_some()`, `.is_none()`, `.unwrap_or(move fb)`, `.map(...)`; `Result` has `.is_ok()`, `.is_err()`, `.ok() -> Option<T>`, `.err() -> Option<E>` (as listed by `blood guide std`).
- Pattern test with `is`: `if o is .Some(v) { v } else { 0 }`; fields bind in the true branch. `o == .Some(1)` works through `Eq`.
- `Result` does not implement `==` unless it derives/uses `Eq`; use `is .Ok(..)` / `match` (verified `try_res(500) is .Err(_)`).

### 6.6 Refutable bindings: `let ... else`

```blood
pub fn let_else(o: Option<u64>) -> u64 {
    let .Some(x) = o else { return 0 }
    x
}
```

- Without `else`: `let .Some(x) = o;` → `refutable_let`: *this `let` pattern can miss: add `else { .. }` (`let .Some(v) = x else { return }`), or use `match`*.
- The `else` block must diverge (end in `return`, `fail`, `break`, or `continue`): `let .Some(x) = o else { 0 };` → `let_else_falls_through`: *a `let .. else` block must diverge: end it in `fail`, `return`, `break` or `continue`*.
- Also works: `let .Some(x) = opt else { fail E { n: 0 } }`.
- Keep `match move x` for `Option<linear T>` payloads; linear payloads in `while ... is`, `let ... else`, or temporary `if ... is` are rejected.

---

## 7. Zero unsafe: memory safety and FFI boundaries

Blood has **no `unsafe` blocks or `unsafe` keyword**. `unsafe { }` fails to load with `unbound_name: unsafe`. Memory safety comes from ownership and the checker; raw-pointer access is a separate, explicitly gated FFI capability.

Verified rules in 0.0.13:

- `std.Unsafe` is a marker service with no ops (`std/copy.blood: pub service std.Unsafe`). Pointer ops that mint an address, dereference, write, or do pointer arithmetic require `needs { std.Unsafe }`:
  - `std.ffi.Ptr.from_raw<T>(addr) -> Ptr<T>`, `Ptr.read`, `Ptr.add`, `Ptr.byte_add`, `MutPtr.from_raw`, `MutPtr.read`, `MutPtr.read_at`, `MutPtr.write`, `MutPtr.write_at`, `MutPtr.add`, `MutPtr.byte_add`, `CFn.from_raw`.
  - Do **not** need `std.Unsafe`: `Ptr.raw`, `MutPtr.raw`, `null()`, `is_null()`, `Ptr.as_const`, `CFn.raw`, `CFn.is_null`, `CFn.null`.
- `std.Unsafe` is **not a package cap**; it cannot be added to `caps`. A package that declares no `ffi` can never hold it:
  - `needs { std.Unsafe }` without `ffi` → `service_wiring`: *`t.helper` needs `std.Unsafe` (`.Unsafe`), which a package that declares no `ffi` may never hold: only std, the compiler and a local package declaring `ffi: .Some { .. }` read raw memory through `Ptr`, `MutPtr` or `CFn.from_raw`*; `provide { std.Unsafe }` in `main` → `service_wiring: cannot provide `std.Unsafe`: package does not declare capability `.Unsafe``.
- A **local** package that declares `ffi: Ffi { symbols: [...] }` may declare helpers with `needs { std.Unsafe }` and open the capability only with explicit `provide { std.Unsafe }` at a root (`main`, `test`, needs-free `@export`, or needs-free non-`signal_safe` `@c_fn`). Verified compiling example with `Package { name: "t", ffi: Ffi { symbols: [] } }`:

```blood
fn read_word(addr: u64) -> u64 needs { std.Unsafe } {
    let p: std.ffi.Ptr<u64> = std.ffi.Ptr.from_raw<u64>(addr)
    p.read()
}

fn main() -> u8 {
    provide { std.Unsafe } {
        let x = read_word(0)
        0
    }
}
```

- External dependencies need `Dep { allow_ffi: true }` (or a root `Grant`); only a local `ffi` package may hold `std.Unsafe` (never pure packages or external deps). `allow_ffi: true` runs trusted native code, not a sandbox.
- **`std.os.Libc`** requires an `ffi` declaration too: `provide { std.os.Libc }` in a package without `ffi` → `service_wiring: cannot provide `std.os.Libc`: package does not declare capability `.Ffi``. With `ffi: Ffi { symbols: [] }`, `provide { std.os.Libc } { 0 }` compiles (empty `symbols` permits no foreign declarations of your own, but lets a root wire `std.os.Libc`). Using `extern service`, `@export`/`@c_fn`, or `std.os.Libc` requires `ffi: Ffi { symbols: ["..."] }` (exact names or trailing-`*` globs) plus optional `common`/`macos`/`linux`/`windows` `Link` blocks. A declared C symbol not matched by `symbols` fails the symbol gate; `allow_callbacks` on a `Dep`/`Grant` lists permitted `@export`/`@c_fn` callback names for fetched deps.
- Safe helpers available off the FFI path: `std.sys.Fs` (read/write/stat/lock/mmap), `std.sys.Net`, `std.sys.Process`, `std.bytes`, `std.hash`, `std.crypto`, and `std.Uuid` avoid hand-written pointer code. Convert target-width `std.ffi.CSize` (`size_t`) via `CSize.from_u64` / `to_u64`.

---

## 8. Package capabilities: `caps: [...]` and `test_caps: [...]`

`package.blood` uses Model B: `Package { name: "app" }` is complete. Optional fields include `caps`, `test_caps`, `ffi`, `deps`, `test_deps`, `grants`. The 10 host capability words are:

`.Fs`, `.Net`, `.Process`, `.Env`, `.Stdio`, `.Tty`, `.Clock`, `.Random`, `.Db`, `.Scheduler`

### 8.1 Defaults and narrowing

- **`caps` omitted:** authority equals the closed `needs {}` graph the package's own code declares. A root `main` may provide the `std.sys.System*` layers its `needs` name. `Package { name: "app", src: "." }` needs nothing more.
- **`caps: [...]` written:** the list pins a **ceiling** for the package; authority is still derived from `needs {}` inside that ceiling.
- **`caps: []`:** pure; grants no host capabilities. Any host service fails `service_wiring`.
- **`.Time`, `.Zone`, `.Sleep` are gone:** after v0.0.11 they merged into `.Clock`. `caps: [.Time]` fails to load: *'Time' is no longer a capability: it merged into 'Clock' after v0.0.11, so write .Clock in 'caps'*.

```blood
// package.blood
Package { name: "app", caps: [.Fs] }

// src/main.blood - OK
fn main() -> u8 needs { std.sys.Fs } { 0 }

// ERROR service_wiring: cannot provide `std.sys.Stdio`: package does not declare capability `.Stdio`
fn main() -> u8 needs { std.sys.Stdio } { 0 }
```

### 8.2 Which std services need which caps (verified by `blood check`)

| Capability word | Services / layers it authorizes | Examples from verified diagnostics |
|---|---|---|
| `.Fs` | `std.sys.Fs` (`SystemFs`), `std.sys.TlsRoots` (`SystemTlsRoots`), `std.sys.Poll` | `std.sys.Fs` → needs `.Fs`; `std.sys.TlsRoots` → *cannot provide `std.sys.TlsRoots`: package does not declare capability `.Fs`* |
| `.Net` | `std.sys.Net`, `std.sys.Unix`, `std.sys.Dns`, `std.sys.Poll` | `std.sys.Unix` → *needs capability `.Net`*; `std.sys.Dns` → *needs `.Net`* |
| `.Process` | `std.sys.Process`, `std.sys.Signals` (`SystemSignals` needs `std.sys.Process`), `std.sys.Poll` | `std.sys.Signals` → *the program root materializes `std.sys.SystemSignals`, whose `needs` ask for `std.sys.Process`, which the package's `caps` do not grant (`.Process`)* |
| `.Env` | `std.sys.Env` (`SystemEnv`) | `std.sys.Env` → `.Env` |
| `.Stdio` | `std.sys.Stdio` (`SystemStdio`) | `std.sys.Stdio` → `.Stdio` |
| `.Tty` | `std.sys.Tty` (`SystemTty`), `std.sys.Poll` | `std.sys.Tty` → `.Tty` |
| `.Clock` | `std.sys.Clock` (`SystemClock`; `now`, `wall`, `zone_offset`, `sleep`; `std.time.sleep` needs `std.sys.Clock`) | `std.sys.Clock` → `.Clock`; `caps: []` + `std.time.sleep` → `service_wiring: cannot provide `std.sys.Clock`: package does not declare capability `.Clock`` |
| `.Random` | `std.sys.Random` (`SystemRandom`) | `std.sys.Random` → `.Random` |
| `.Scheduler` | `std.tasks.Tasks` layers (`PoolTasks`, `BlockingTasks`, `DeterministicTasks`) | `provide { std.tasks.PoolTasks }` with `caps: []` → *cannot provide `std.tasks.PoolTasks`: package does not declare capability `.Scheduler`*; with `caps: [.Scheduler]` passes |
| `.Db` | the `pkg/sql` `Db` capability (`sql.query_as` etc. `needs { Db }`) | Accepted as a manifest word (`caps: [.Db]` parses); no `std/*` service in this binary requires it |

**Derived authorities (never separate manifest words):**

- `.Net`, `.Fs`, `.Process`, `.Tty`, or granted FFI authority also permits `std.sys.Poll`. Verified: `caps: [.Fs]` + `needs { std.sys.Poll }` passes; `caps: [.Stdio]` + `needs { std.sys.Poll }` fails: *cannot provide `std.sys.Poll`: package does not declare capability `.Net` (or `.Fs`, `.Process`, `.Tty`)*.
- `.Fs` also permits `std.sys.TlsRoots`. Verified: `caps: [.Fs]` + `std.sys.TlsRoots` passes.
- Neither derived authority widens back into a manifest word.
- `std.os.Libc` is **not** authorized by `caps`; it uses the `ffi: Ffi { symbols: [...] }` declaration (capability `.Ffi`). `std.Unsafe` is likewise not a `caps` word (see §7).

### 8.3 `test_caps` and `test_deps`

- Both `caps` and `test_caps` are optional. Local `test` items have ceiling `caps ∪ test_caps`.
- Omitted `test_caps` adds nothing. Verified: `caps: []` with a test that provides `SystemStdio` → `service_wiring: cannot provide `std.sys.SystemStdio`: package does not declare capability `.Stdio``; adding `test_caps: [.Stdio]` makes it pass.
- `test_caps: []` does **not** narrow `caps`. Verified: `caps: [.Stdio], test_caps: []` test providing `SystemStdio` passes.
- With `caps` omitted, the test ceiling is all 10 host caps (verified: `Package { name: "t" }` test providing `SystemStdio` passes).
- External deps never receive `test_caps`. `test_deps` accepts `Dep` records; names must be unique across `deps` and `test_deps`; fetched external packages' own `test_deps` are excluded.

### 8.4 Dependencies and grants

- External deps are default-deny: a direct dep gets authority only from its `Dep { caps: [...] }` edge (not from root `grants`); `caps` omitted on a `Dep` is `[]`. A dependency's own manifest can only narrow that grant.
- A transitive locked dep that requests capabilities or FFI needs a matching pinned `Grant { via, pin, caps }` in the checkout root's `grants` (`via` is the dependency chain, `pin` the locked tree; only root grants approve anything). FFI for external deps also needs `Dep { allow_ffi: true }` or a root `Grant`; `allow_callbacks` lists permitted C callback names and requires `allow_ffi: true`.
- Workspace deps (including `test_deps`): both the caller's `caps` ceiling (all 10 when omitted) and its `Dep.caps` edge must cover the dep's explicit `caps` and capabilities it grants onward in `deps`.
- `Dep { name: "core" }` resolves a workspace member by package name; `Dep { name: "core", path: "pkg/core" }` targets a checkout-confined member directory. `workspace.blood` accepts required `members` and optional `default: Vec<str>`.

---

## 9. Verified diagnostic quick reference (0.0.13)

| Code | Trigger (verified) |
|---|---|
| `moved_read_param` | Returning/storing a read param without `move` or `.clone()`; returning a read-`linear` param |
| `cannot_mutate_immutable_borrow` | Writing or `push`-ing through a read param; `for x in mut xs` over a read/`view` source |
| `convention_mismatch` | Missing `mut` at a `mut` call site; passing `move` for a read param; `take(s.v)` on a read param field |
| `use_after_move` | Using a local after `f(move v)`, `for x in move v`, or a second `move` |
| `aliased_call_arguments` | Two `mut` args reaching the same place |
| `aliased_loop_source` | Mutating the iterated collection inside `for x in mut v` |
| `live_view` | Mutating/moving an owner while a view borrows it (`let b = a`; linear reuse) |
| `view_escapes` | Result view borrows a param not named in `from { .. }`; view of a local escaping; `from {}` returning a borrow |
| `invalid_copy` | `@derive(Copy)` on a type with a `str` field |
| `not_copyable` | `.clone()` on a linear type or unconstrained type parameter |
| `linear_not_consumed` | Unconsumed linear local, read-borrowed linear param, all-Copy `linear enum` after `match move` |
| `move_from_index` | `move v[i]` |
| `service_wiring` | `provide` of a host layer without `needs`; service used without `needs`; cap not granted; `std.Unsafe` without `ffi`; `std.os.Libc` without `ffi` |
| `missing_provider` | Layer in `provide` needs a service nothing in scope provides |
| `invalid_error_type` | `fails` entry is not a struct or enum |
| `unhandled_failure` | Uncaught `fail`/`?` not in `fails` |
| `non_exhaustive_match` | `catch` missing an arm for a possible failure |
| `unreachable_catch_arm` | `catch` arm for a failure the body cannot raise |
| `unsupported_type` | `fail .StructError { .. }` shorthand (only enum variants shorten) |
| `refutable_let` | `let .Some(x) = o` with no `else` |
| `let_else_falls_through` | `else` block that does not diverge |
| `unbound_name` | Bare `Some(1)` in expression position; `from { c }` with no param `c`; `unsafe { }` |
| `type_mismatch` | `??` on a `Result` value; `?` on `Option` in a `Result` function |
| `jump_out_of_defer` | `return` inside `defer` |
| `internal_error` | 0.0.13 compiler bug: lone `catch { _ => ? }` arm (direct seal encode) |
| `unsupported construct: guard` | 0.0.13: guard on a `catch` arm |
| lint `silent_catch` | Catch-all `_` arm dropping the failure |
| lint `empty_catch_swallow` | Catch arm returning `()` or `""` |
