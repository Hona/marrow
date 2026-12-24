# Blood Syntax and Types Playbook (0.0.13)

Verified against the bundled Blood 0.0.13 compiler (`blood check` / `blood test`) and `docs/ref`. Everything here is copy-paste-ready. When this file disagrees with older prose in `references/language.md`, trust the **Verified 0.0.13** notes below.

## 1. Project manifests and files

### `package.blood`
A package manifest is one record literal. Minimal, complete form:

```blood
Package { name: "app" }
```

`blood new PATH` generates:

```blood
Package {
    name: "kb_new"
    version: "0.1.0"
    entry: "kb_new.main"
}
```

Optional fields: `name`, `version`, `entry` (the `pkg.fn` entry point), `trust`, `src`, `batches`, `unloaded`, `ffi`, `deps`, `test_deps`, `grants`, `caps`, `test_caps`.

- Omit `caps` unless narrowing authority; omitted means authority equals the closed `needs { .. }` graph. `caps: []` is pure.
- Dependencies: `deps: [Dep { name: "core" }]` (workspace member) or `Dep { name: "core", path: "pkg/core" }`. External deps are default-deny and need a `Dep { caps }` edge; `Dep { allow_ffi: true }` for FFI.
- C FFI requires `ffi: Ffi { symbols: ["..."] }` (exact or trailing `*`) plus optional platform `Link` blocks.
- `blood new` puts `main.blood` at the package root; `src/app.blood` is also valid (`entry: "app.main"`).

### `workspace.blood`
```blood
Workspace {
    members: ["std", "compiler", "pkg/*"]
    default: ["compiler"]
}
```

`members` is required; `default` is optional (`Vec<str>`, defaults to `[]`).

### Source file header
```blood
namespace shop.cart

// line comment
/// Doc comment directly above the item it documents.
pub struct Line {
    sku: str
    qty: u64 = 1
}
```

- `namespace` is dotted and applies until the next `namespace` or end of file. `;` is optional (house style omits it).
- No imports and no `use`: name a public definition with its qualified path `shop.cart.add(..)`, or bare within the same namespace.
- Prelude items resolve bare: `Vec`, `Box`, `Option`, `Result`, `Map`, `Set`, `Ordering`, `NotFound`, `Eq`, `Copy`, `Storable`.
- Paths use dots only: `std.u64.MAX`, `std.bytes.Bytes.new()`, `std.text.show(x)`. There is no `::`.
- Escaped identifier for a keyword: `r#ident` (for example `std.r#test`, `r#if`).
- Naming: UpperCamel for types, variants, traits, services; snake_case for functions, fields, locals, modules.

### Visibility: `pub` and `priv`
- `pub` exports an item, field, method, or variant. `priv` hides it.
- Today bare top-level items still parse as public, but the locked target rule makes bare items package-private. **Write `pub` for exports and `priv` for new local helpers/fields.**
- One qualified name per package: `p.helper` may be declared only once (whether `pub`, `priv`, or bare).
- Sibling files in the same package and same `namespace` can call each other's `priv fn helper`; a `priv` companion method such as `priv fn Line.total` stays file-local.
- A `priv` struct field keeps construction, struct update, patterns, writes, and `mut` borrows at home (same package, directly in `p` or on `p.Type`). Reading std/compiler private fields from application code is refused.
- Put `pub` on each field other files must construct or read.

### Comments
```blood
// Line comment to end of line.
/// Doc comment. Must touch the item below it; a blank line between the doc and the item is
/// rejected with `syntax_error: this /// doc is not attached to anything`.
```
- Block comments `/* ... */` are **refused**.
- No trailing `;` needed on statements, items, or `namespace`; `;` is accepted but never required. One statement per line.
- Empty block `{}` parses as `{ () }`.

## 2. Primitive types

| Type | Width / meaning | Notes |
|---|---|---|
| `u8`, `u16`, `u32`, `u64` | unsigned integers | lengths, indices, counts are `u64` |
| `i8`, `i16`, `i32`, `i64` | signed, two's complement | `>>` is arithmetic |
| `f32`, `f64` | IEEE-754 floats | primary float types |
| `f16` | half float | exists for numeric conversion only (`std.f32.to_f16`, `std.f16.to_f32`) |
| `bool` | `true`, `false` | conditions must be `bool` |
| `str` | owned UTF-8 text, 24-byte value, up to 23 bytes inline | parameters borrow by default |
| `()` | unit type and value | empty block value; bare `return` / `break` yield `()` |
| `[T; N]` | fixed-size array, length is part of the type | `[1, 2, 3]`, `[0u8; 4]`, `b"AB"` |
| `[T]` | slice / view | borrows storage; cannot outlive lender |
| `Vec<T>` | growable owned array | `[]` typed by slot; `Vec.new()` |
| `(A, B, ...)` | tuple | `.0`, `.1`; destructure with `let (a, b) = t` |
| `Option<T>`, `Result<T, E>` | enum types | `.Some(x)`, `.None`, `.Ok(x)`, `.Err(e)` |
| `view T` | borrowed view type | `fn f() -> view str from { x }` |
| `Never` | diverging tail type | e.g. `-> Never` |

**There is no `char` type, no `usize`/`isize`, no `u128`/`i128`.** A single-quoted literal such as `'a'` is an ASCII code point that takes its integer type from its slot, operand, or expected type.

```blood
let c: u8 = 'a'          // 97
let w: u32 = 'a'         // 97
let gap: u8 = '?' - ' '
let nl: u8 = '\n'
```

- Character escapes: `'\n'`, `'\r'`, `'\t'`, `'\\'`, `'\''`, `'\0'`, `','`, `'"'`, `' '`. Values above 127 are rejected.
- There is no `b'x'` byte-char literal. With no slot (a method receiver such as `'a'.to_u64()`), a literal is `untyped_literal`; bind it to a typed local first.

## 3. Numeric literals, suffixes, and casts

### Literal forms
```blood
let dec: u64 = 1_000
let hex: u64 = 0xff_00
let bin: u8  = 0b1010_1010
let oct: u8  = 0o77
let neg: i8  = -2
let a: f32   = 1.5
let b: f64   = 2.5e-3
let c = 42u64           // suffix when nothing else types it
let d = 1.5f32
```

Valid suffixes: `u8`, `u16`, `u32`, `u64`, `i8`, `i16`, `i32`, `i64`, `f32`, `f64`.
`-` is unary negation, not part of the literal: `-2i8`, `-(1.5f64)`.

### Typing rule for literals
A literal takes its type from its slot, another operand, or the expected type. Omit suffixes when type flows; add a suffix or binding when the checker reports `untyped_literal`.

```blood
let x: u64 = 0                 // typed by slot
x += 1                         // typed by operand
for i in 0..64u64 * 16 { }     // suffix fixes an otherwise untyped bound
let xs = [0.0f32, 0.5, 1.0]    // first element fixes the rest
let y = 5; let z: u64 = y      // later use can fix the type; when in doubt annotate
```

### Casts: `.to_*()` methods - no `as` operator
There is **no `as` cast** and no `x as u64`. Use methods.

| Conversion | Syntax (verified methods) | Behaviour |
|---|---|---|
| int → int (distinct widths/signedness) | `x.to_u8()`, `.to_u16()`, `.to_u32()`, `.to_u64()`, `.to_i8()`, `.to_i16()`, `.to_i32()`, `.to_i64()` | unchecked; narrowing keeps low bits; equal width keeps bit pattern; widening sign-extends signed source, zero-extends unsigned source; never traps |
| int → float | `x.to_f32()`, `x.to_f64()` | defined on every integer type |
| float → int | `x.to_u8()` … `x.to_u64()`, `x.to_i8()` … `x.to_i64()` | truncates toward zero and saturates to destination range; NaN → `0`; infinities clamp to endpoints; negative float → unsigned clamps to `0`; never traps |
| float → float | `x.to_f32()`, `x.to_f64()`, `x.to_f16()` / `x.to_f32()` on `f16` | `f32`→`f64` exact; narrowing rounds |
| explicit saturating spellings | `x.to_i32_sat()`, `x.to_u32_sat()` on `f32`/`f64` | same saturation, makes intent explicit |
| float bitcast | `x.to_bits()` (`f32`→`u32`, `f64`→`u64`), `f32.from_bits(u32)`, `f64.from_bits(u64)` | exact IEEE bits, preserves NaN payload |
| int bit reinterpret | `x.cast_signed()`, `x.cast_unsigned()` | same-width sign reinterpretation |
| checked / wrapping big-int | `BigInt.to_i64_checked()`, `to_u64_wrapping()`, `to_f64()` | explicit overflow policy |

```blood
let a: u8 = 200
let b: u64 = a.to_u64()        // 200
let c: i32 = -7
let d: u64 = c.to_u64()        // two's-complement widening
let e: u32 = 300
let f: i8 = e.to_i8()          // low 8 bits (44)
let g: i64 = e.to_i8().to_i64() // sign-extend the low byte
let h: i64 = e.to_u8().to_i64() // zero-extend the low byte
let p: f32 = 1.5f32
let q: i32 = p.to_i32()        // truncates toward zero, saturates
let r: u64 = (-3.0f64).to_u64() // 0
let bits: u32 = p.to_bits()
let back: f32 = std.f32.from_bits(bits)
```

Integer limits live on companions: `std.u64.MAX`, `std.u64.MIN`, `std.i64.MAX`, `std.i64.MIN`, `std.i32.MIN`, `std.u8.MAX`, etc. (dot paths, not `u64::MAX`).

## 4. Operators, overflow, and assignment

Precedence, tightest first; all left-associative except right-associative `??` and `=`:

1. Unary: `-x`, `!x`, `~x`
2. `*`, `/`, `%`
3. `+`, `-`
4. `<<`, `>>`
5. `&`
6. `^`
7. `|`
8. `<`, `<=`, `>`, `>=`
9. `==`, `!=`
10. `is`
11. `&&`
12. `||`
13. `??`
14. `=` and compound assignment

Both operands of a binary operator must have the same type.

```blood
let n: u64 = 4
n += 1; n -= 1; n *= 2; n /= 2; n %= 7
n |= 1; n &= 7; n ^= 2; n <<= 1; n >>= 1
```

- `/` truncates toward zero; `%` takes the sign of the left operand (`-7i64 % 2 == -1`).
- `>>` is arithmetic on signed integers and logical on unsigned integers.
- `&&` and `||` short-circuit.
- `??` unwraps a failure/Option to a default and is right-associative: `a ?? b ?? c` is `a ?? (b ?? c)`.
- `==` / `!=` dispatch through `std.Eq`; `< <= > >=` dispatch through `std.Ord`. Built-in numbers, `bool`, and `str` compare directly. Structs and enums need `@derive(Eq)` / `@derive(Ord)` (or an impl) to use them.
- Arithmetic (`+ - * / %`, bitwise, logical, unary) is built-in and not overloadable.
- Overflow is **checked by default in every build mode** (including release): `+ - *`, unary `-`, `MIN / -1`, `MIN % -1`, division by zero, and shift count ≥ width trap.
- Opt into wrapping only for intentional hash/PRNG/modular math with `@overflow(wrap)` on the function (it wraps `+ - *`, unary `-`, and masks shift counts; division/remainder stay checked). Or use explicit `wrapping_add` / `wrapping_mul` / `wrapping_sub`, `saturating_add`, or `checked_add` (fails `std.Overflow`).
- `x.rotate_left(n)` / `x.rotate_right(n)` reduce `n` modulo bit width without trapping; `n` must have the same type as `x`.
- No `++` / `--`.
- A line starting with `|x| ..` or `-x` against the operand starts a new statement; put a space after a leading binary operator to continue a line.

## 5. Bindings, mutability, ownership syntax

```blood
let i: u64 = 0     // mutable by default
i += 1             // valid
let s: str = "hi"
let t = s          // moves or copies depending on type
```

- **`let` is mutable by default.** Blood `0.0.21+` removed `let mut` and rejects `let mut x = ..` with a compile error (no longer a legacy no-op); do not write it.
- Local variables may shadow top-level names.
- Parameters are **read borrows by default**. Add `mut` for an exclusive mutable borrow, `move` to take ownership:
  ```blood
  pub fn bump(mut n: u64) { n += 1 }
  pub fn consume(move v: Vec<u64>) -> u64 { v.len() }

  let n: u64 = 1
  bump(mut n)          // call site repeats mut
  consume(move v)      // call site repeats move
  ```
- Dot calls supply the receiver's `mut` automatically: `v.push(x)`, `v.retain(..)`, `g.counts.push(1)`. The receiver itself still needs to be an owned local or a `mut` parameter.
- Affine owners must be moved or cloned. `.clone()` duplicates an owner; `.to_owned()` turns a view into an owner. `@derive(Copy)` types copy bitwise and need no clone.
- A local's last use moves it for free. Do not clone a read-only view "just in case".
- Returning an owned value derived from a borrowed parameter requires `move` on the parameter, `.clone()`, or a view return:
  ```blood
  pub fn text_of(move e: Ev) -> str { match e { .Note { tag, .. } => tag, _ => "" } }
  // or: pub fn tag_of(e: Ev) -> view str from { e } { ... }
  ```
- `linear struct` / `linear enum` mark must-consume types; ordinary types are affine.
- `defer call(..)` runs at scope exit on every path; `errdefer call(..)` runs only on failure.

## 6. Structs and methods

```blood
@derive(Copy, Eq, Show)
pub struct Point {
    x: f32
    y: f32 = 0.0
}

/// A companion function whose first parameter is the type is a method: p.len_sq().
pub fn Point.len_sq(p: Point) -> f32 { p.x * p.x + p.y * p.y }

pub fn Point.shifted(p: Point, d: f32) -> Point {
    Point { x: p.x + d, ..p }
}
```

- Fields may be separated by newlines or commas; trailing commas are allowed.
- A field may declare a default (`y: f32 = 0.0`) and be omitted in a literal. Variant fields may declare defaults too. Generic defaults must be valid for every instantiation (a generic field cannot default to `0`).
- Struct literal shorthand copies a matching local: `Row { n }` equals `Row { n: n }`.
- Struct update copies omitted fields from `old`: `Row { n: 6, ..old }`. **For non-`Copy` fields this moves them out of `old`**; after that, `old` is partially moved and cannot be used or returned. Use `@derive(Copy)` or clone fields before the update if you still need the old value.
- Generic struct literal: `Duo<u64> { a: 1, b: 2 }`.
- Methods are top-level companion functions `fn Type.method(first: Type, ...)`; there is no `self` keyword and no inherent `impl` block. The first parameter is written and passed normally; dot-call syntax passes it automatically.
- Mutating method: `pub fn Point.move_by(mut p: Point, d: f32) { p.x += d }`; call as `p.move_by(1.0)` (dot call auto-supplies `mut`).
- Associated constructors are called on the type name: `Vec.with_capacity<Row>(8)`, `Row { .. }`, `Map.new()`, `Box.new(x)`.
- Generic method:
  ```blood
  pub fn Pair.swap<A: std.Copy, B: std.Copy>(p: Pair<A, B>) -> Pair<B, A> {
      Pair { first: p.second, second: p.first }
  }
  ```
- A struct cannot contain itself inline (`struct T { next: T }` is `unsupported_type`). Break cycles with `Vec`, `Box<T>`, or a recursive enum whose cycle goes through storage such as `Vec`. Wrapping in `Option` alone is not enough for a struct cycle.

## 7. Enums, variants, and `.Variant` shorthand

```blood
@derive(Copy, Eq, Ord, Hash, Show)
pub enum Shape {
    Dot,
    Circle(f32),
    Rect { w: f32, h: f32 },
    Note { tag: str, score: i64 = 0 },
    Paid { at: u64 },
}
```

- **Unit variant:** no parens or braces. `Shape.Dot` or leading-dot `.Dot` when the expected type is known.
- **Tuple (positional) variant:** `Circle(f32)` or `Pair(u64, u64)`. Construct `Shape.Circle(2.0)` or `.Circle(2.0)`; pattern `.Circle(r)` or `Shape.Circle(r)`.
- **Single-field named variant (Rule P′):** a sole named field takes position 0 in calls and patterns: `.Paid(ts)`, `Status.Paid(ts)`, `Option.Some(x)`, `.Ok(x)`, `.Err(e)`. The named form `Option.Some { value: x }` still compiles and is equivalent.
- **Multi-field named variant:** braces only: `.Note { tag: "ok", score: 1 }`, pattern `.Note { tag, score }` or `.Note { tag, .. }`.
- **Defaults:** fields in named variants may have defaults: `Mode.Write { }` uses default `budget: u64 = 0`.
- **Expression qualifiers (verified):**
  - With an expected type, leading-dot shorthand works: `let p: Option<u64> = .None`, `let q: Option<u64> = .Some(42)`, `let s: Shape = .Circle(2.0)`, `let e: Step = .Root`.
  - Without an expected type, qualify by enum name: `Option<u64>.None`, `Option.Some(x)`, `Shape.Dot`, `Status.Paid(5)`.
  - **Bare `Some(x)`, `None`, `Ok(x)`, `Err(e)` are refused in expressions** (`unbound_name`).
  - In patterns (`match`, `is`, `let ... else`), leading-dot `.Some(v)`, qualified `Option.Some(v)`, and bare `Some(v)` all work.
- Enum declaration order is the derived `Ord` order: `@derive(Eq, Ord)` compares tags first, then payloads/declaration order.
- Recursive enums work when recursion goes through heap storage: `Node { value: T, kids: Vec<Tree<T>> }`.

### `@derive(...)`
```blood
@derive(Copy)
pub struct V2 { x: f32, y: f32 }

@derive(Copy, Eq, Ord, Hash, Show)
pub enum Axis { X, Y, Z }
```
Supported derive names include `Copy`, `Eq`, `Ord`, `Hash`, `Show`, `Default`, `std.Draw`, `bind.Pack`, `cli.Command`, `abi.C`, `abi.Metal`. `@derive` on a generic type writes one impl instantiated per use. Use `@derive(Copy)`, never `copy struct` / `copy enum`. Traits use `impl Trait for Type { fn op(..) { .. } }`.

## 8. Constants

```blood
pub const MAX_LINES: u64 = 100
pub const KEY: [u8; 3] = b":id"
pub const HEX: u64 = 0xFF_FF
```

- `const NAME: T = expr` at top level (with `pub` or `priv`). State facts once in a `const` table instead of repeating switch arms.
- Byte literal `b"AB\x00"` is a fixed `[u8; 3]` and can initialize a `const`, a `[u8; N]` local, or a `Vec<u8>`.
- `$` in `b"..."` is a literal byte; no interpolation in byte literals.

## 9. Control flow

### `if` / `else` (expressions)
```blood
let label = if n == 0 {
    "zero"
} else if n < 10 {
    "small"
} else {
    "big"
}
if done { return }
```
- `if` is an expression; there is no ternary `? :`.
- Conditions must be `bool`; no truthiness of integers or strings.
- Branches without `else` have type `()`.

### `match` (expressions, exhaustive)
```blood
let v = match shape {
    .Dot => 0.0,
    .Circle(r) => 3.0 * r * r,
    .Rect { w, h } => w * h,
    .Note { tag: "ok", .. } => 1.0,
    .Note { .. } => 0.5,
}

let kind = match n {
    0 => "zero",
    n if n % 2 == 0 && n > 0 => "even",
    _ => "odd",
}
```
- Patterns: variants (`.V`, `Type.V`, bare in match), tuple payloads `.Circle(r)`, named fields `.Rect { w, h }`, rest `..` on named variants, alternatives with `|`, literal patterns (`0 =>`), wildcard `_`, bindings (`o => o`), nested patterns.
- Every case must be covered; `_` or a binding covers the rest.
- Guards: `pat if cond => expr`. Guards must be pure and read-only: no assignment, mutation, `move`, `defer`, `fail`, or calls with `needs`, else `invalid_pattern_guard`.
- No range patterns (`0u8..=9u8`, `'a'..='z'`) and no slice patterns (`[a, b, ..rest]`). Use guards or `==`.
- A positional variant pattern must name every field; write `_` for skipped fields (`.Pair(_, _)`). `.Pair(..)` is a syntax error.
- `match move x` consumes `x`; required when matching a linear payload.

### `is` patterns
```blood
if o is .Some(v) && v > 0 { use(v) }
if k is .Left | .Down { }
let ok = root is .Root
if d is Door.Open { d.since } else { 0 }
```
- `is` tests an enum variant pattern and binds its payload in the true branch (and in the right side of `&&`). Keep `is` on the left of `&&`.
- **Verified 0.0.13:** `is` accepts **enum variant patterns only**. `x is 3` and `x is CONST` are rejected with an `invalid_operator` diagnostic that says `is` tests an enum variant pattern and to compare values with `==` (or match in `match`). (Older `language.md` prose mentions literal/const patterns; the 0.0.13 compiler rejects them.) Use `==` for value equality and `match` for literal dispatch.
- `is` binds tighter than `??`; write `(a ?? .None) is .Some(_)`.
- Negated `||` patterns that try to bind a payload are rejected.
- `if mut ... is ...` is unsupported.
- Linear payloads in `while ... is`, `let ... else`, or temporary `if ... is` are rejected; use `match move x`.

### `let ... else`
```blood
let .Some(v) = o else { return }
let .Some(v) = o else { 0 }   // else block must diverge: return / break / continue / fail
```
- Leading-dot `.Some(v)`, `.Note { score, .. }`, bare `Some(v)`, and qualified `Option.Some(v)` work.
- `if let` is **not supported**; use `if x is .Some(v)` or `let ... else`.

### `for`, ranges, `while`, `loop`
```blood
// half-open range: i = 0, 1, ..., n-1
for i in 0..n {
    if i == 3 { continue }
    if i == 10 { break }
}

// inclusive range: 1, 2, ..., n (never computes n + 1)
for i in 1..=n { total += i }

// iterate an array, slice, Vec, or Map keys; x borrows each item
for x in xs { sum += x }

// mutate elements in place (source must be owned or a mut parameter)
for x in mut xs { x += 1 }

// consume a Vec and transfer each item
for x in move xs { take(x) }

// for ... else: else runs when the loop completes without break
let found: Option<u64> = for i in 0..xs.len() {
    if xs[i] == want { break .Some(i) }
} else {
    .None
}

// while and while-is
while i < n { i += 1 }
while it.next() is .Some(v) { use(v) }

// plain loop with break value
loop {
    if i >= n { break i }
    i += 1
}

// stateful loop: typed state passed to continue(...)
let total = loop (i: u64 = 0, acc: u64 = 0) {
    if i > n { break acc } else { continue(i + 1, acc + i) }
}
```
- Ranges: `a..b` half-open, `a..=b` inclusive. `..=` is valid in `for` loops only (never in match patterns).
- House style omits binder types: `for i in 0..n`, `for x in xs`. Typed binders parse but avoid.
- `break value` is the loop's value; bare `break` yields `()`. `continue` is bare in `for`/`while`/`loop`, and takes the next state tuple in stateful `loop (...) { continue(..) }`.
- In stateful `loop`, every path must end in `continue(..)` or `break`; it cannot fall through. A stateful loop with no `break`/`return` is refused (`infinite_loop_without_type`).
- `recur(..)` does not exist; use `continue(..)`.
- No C-style `for (init; cond; step)`.

### `return` and tail expressions
```blood
pub fn first_even(xs: [u64]) -> u64 {
    for i in 0..xs.len() {
        if xs[i] % 2 == 0 { return xs[i] }
    }
    0                    // implicit tail return
}

pub fn stop(n: u64) {
    if n == 0 { return } // bare return yields ()
}
```
- The final expression of a block is its value (tail return). No `return` keyword needed there.
- `return expr` works anywhere inside the function, including inside loops and `match` arms.
- Bare `return` and bare `break` yield `()`.

## 10. Tuples, arrays, slices, and indexing

```blood
// tuples
let p: (u64, str) = (3, "row")
let n: u64 = p.0
let (a, b) = p
let s = match p { (x, y) => y }

// fixed array
let arr: [u32; 4] = [1, 2, 3, 4]
let zeros: [u8; 4] = [0u8; 4]
let bytes: [u8; 3] = b"AB\x00"

// slice view of an array / slice / str / Vec
let sl: [u32] = arr[1..3]      // 2 elements
let head: [u32] = arr[..2]
let tail: [u32] = arr[1..]
let all: [u32] = arr[..]
let text_part: str = "hello"[1..]
```
- `[T; N]` is a fixed array; `[T]` is a slice/view; `Vec<T>` is owned growable storage.
- Slicing takes both bounds or either open end (`a[0..2]`, `a[..2]`, `a[1..]`, `a[..]`); an open end is the base's length. `str` slicing keeps the UTF-8 boundary check (a split scalar traps `utf8_boundary`).
- `v[i]` borrows and traps `bounds_check` when out of range. `v.get(i)?` clones or fails `NotFound`; `v.get_view(i)` returns `Option<view T>`; `v.get_cloned(i)` returns `Option<T>`.
- `arr`, `[T; N]`, `str`, `Vec<T>`, `std.bytes.Bytes`, and `const`s auto-borrow to read `[T]` / `[u8]` parameters with no `.view_of()`; `mut [T; N]` coerces to `mut [T]`.
- Length is a method: `s.len()`, `xs.len()`, `v.len()`, `m.len()`, `arr.len()`. (Older `.len` field form still parses on `str`, slices, arrays; use `.len()` in new code.)
- Empty `[]` builds an empty typed `Vec`, `Map`, or `Set` from its expected type: `let v: Vec<u64> = []`. `[:]` is refused.
- Slices allocated inside `provide { std.mem.Arena } { .. }` (such as `std.slice.new`) live only inside that block.

## 11. Strings and bytes

`str` is owned UTF-8 text. Build one in place with `push`, `push_u64`, `push_i64`, `push_char`.

```blood
let s: str = "hello"
s.push(", ")
s.push(name)
s.push_u64(n)                 // "hello, name42"

let a: str = "hi $name (${n + 1})"   // hole expression: ${...}
let b: str = "cost $$5"              // literal dollar: $$
let c: str = "quote \" backslash \\ tab \t newline \n nul \0"
let raw1: str = r"no \n escape and no $interp"
let raw2: str = r#"say "hi" and $name"#
let block: str = """
line one ${n}
line two
"""
```
- Interpolation in ordinary and `"""` strings: `$name` reads the longest identifier after `$`; `${expr}` (dollar-brace) interpolates an arbitrary expression and ends the name; `$$` produces a literal dollar. `$5` and `5$` are plain text. `\$` is **not** an escape; use `$$`.
- Reserved-word identifiers in holes: `${r#if}` names `if`; bare `"$if"` or `"$_"` is refused.
- Raw strings `r"..."` and `r#"..."#` are verbatim: no escapes, no interpolation.
- Block strings `"""` require a newline after the opener, strip the closing line's indentation, and still interpolate. Closing delimiter sits on its own line.
- There is **no `+` operator on `str`** and no string concat operator. Use interpolation or `push` / `std.text.join`.
- `b"AB\x00"` is `[u8; 3]`: fixed array of bytes, initializes `[u8; N]` or `Vec<u8>`; `$` is a literal byte inside `b"..."`.
- `std.bytes.Bytes` is the growable byte buffer: `push_byte`, `push_bytes`, `push_str`, `push_u64`, `to_str()`, `to_str_range`, `from_vec(move v)`, `into_vec(move b)`, `view_of()`, `view_span`, `view_range`, `consume`. Decode non-UTF-8 with `std.text.from_utf8_lossy(bytes)`.
- Validate bytes with `std.bytes.validate_utf8(d)?` (fails `std.Malformed { at }`) or `d.is_valid_utf8() -> bool`. `to_str()` already owns a new `str`; do not append `.clone()`.

## 12. Functions, failures, needs, and contracts

```blood
pub fn f<T: std.Ord + std.Copy>(
    a: T,
    mut b: u64,
    move c: Vec<T>,
) -> u64 needs { std.sys.Fs } fails { NotFound, TooBig } {
    // body; tail expression is the return value
}
```
- Order is fixed: parameters, `-> R`, then `needs { .. }`, then `fails { .. }`. Return type always precedes `needs` and `fails`.
- Omit `needs` when pure; omit `fails` when infallible. Tests infer their failure rows (omit `fails` there).
- `fail .NotFound`, `fail .Bad { code: 42 }`, `fail .Bad(42)`, `fail TooBig { n }`. Variant is typed by the unique matching variant in `fails`. Bare `fail Type.Variant` is not used.
- `?` propagates a failure; on `Option`/`Result` it returns `.None`/`.Err(e)` early when the enclosing return matches. `??` turns any failure or `.None` into a default.
- `try { .. } catch { E { .. } => v, E2(x) => v2, _ => ? }`: a `catch` must cover every failure the body raises, or end in `_ => ?` (re-propagate) or `_ => v` (default). One arm names one error type; `A | B` across different errors is unsupported (within one error type `|` combines variants).
- Prefer named arms plus `_ => ?`; silent catch-alls that drop failures warn (`SilentCatch`, `EmptyCatchSwallow`).
- `test` blocks are roots and may use `provide`; helpers need the host authority they use. `provide { std.sys.SystemFs } { .. }` supplies the layer; `needs { .. }` declares it.
- Optional runtime contracts on free functions, written after the return type:
  ```blood
  pub fn clamp(x: f32, lo: f32, hi: f32) -> f32 requires lo <= hi { .. }
  pub fn inc(x: u64) -> u64 ensures |r| r > x { x + 1 }
  ```
- Refined type alias: `type Percent = u64 where self <= 100`; `Percent(n)` traps at the constructor if broken, `Percent.check(n)` returns `Option`. `where` is for refined types, not generic bounds (put bounds on type parameters as `T: Bound`).

## 13. Generics

```blood
@derive(Eq, Show)
pub struct Duo<T> { a: T, b: T }

@derive(Eq, Show)
pub enum Maybe<T> { No, Yes { v: T } }

pub fn biggest<T: std.Ord + std.Copy>(move a: T, move b: T) -> T {
    match std.Ord.cmp(a, b) { .Less => b, _ => a }
}

pub fn twice<T>(x: T, f: |T| -> T from { f }) -> T { f(f(x)) }

pub fn demo() -> u64 {
    let d = Duo<u64> { a: 1, b: 2 }
    let m: Maybe<str> = .Yes("x")
    let b = biggest<u64>(3, 9)
    let t = twice(2u64, |x: u64| -> u64 { x * 3 })
    let cap = Vec.with_capacity<u64>(8)
    b + t
}
```
- Declaration: `struct Name<T: Bound + Bound> { .. }`, `enum Name<T> { .. }`, `fn name<T: Bound>(..) -> ..`, `fn Type.method<T: Bound>(..) -> ..`.
- Turbofish uses direct angle brackets after the path: `biggest<u64>(3, 9)`, `std.num.max<u64>(3, 4)`, `Vec.with_capacity<Row>(8)`. No `::<T>`.
- Type arguments infer from arguments and expected type; write explicit `<T>` only when inference is ambiguous (or the checker asks).
- Bounds commonly used: `std.Copy`, `std.Eq`, `std.Ord`, `std.Hash`, `std.Show`, `std.Clone`, `std.Default`, `std.Storable`.
- `@derive` works on generic structs/enums and instantiates per concrete use.

## 14. Closures (second-class)

```blood
// closure literal passed inline
let doubled = twice(3, |x: u64| -> u64 { x * 2 })

// inferred parameter types (slot/parameter gives the type)
v.retain(|x| -> bool { x > 1 })

// trailing closure outside the call parentheses
v.sort_by() |a: Row, b: Row| -> Ordering { b.n.cmp(a.n) }

// closure type in a signature: |Args| -> Ret [from { names }]
pub fn each_u64(mut v: [u64], f: |mut u64| -> () from { f }) {
    for x in mut v { f(mut x) }
}
pub fn apply(x: u64, f: |u64| -> u64) -> u64 { f(x) }

// mutating and move parameters must be written explicitly
let t: u64 = 0
apply(3, |mut x: u64| -> u64 { x += 1; x + t })
```
- Closures are **second-class**: pass the literal directly as a call argument. They cannot be stored in a local, struct field, or returned.
- Closure parameters default to read borrows; write `|mut x: T|` or `|move x: T|` when the closure mutates or owns its parameter (`mut` is not inferred).
- A final closure argument may be written after the call parentheses (trailing closure).
- Closure type syntax: `|T| -> U`; append `from { callee }` when the callback carries the named function/service authority or effect (the common form for callbacks that call `f`). Closure literals cannot name a failure set; when the callee forwards `fails E`, the body may use `fail` and `?` directly.
- Do not use closures for stored callbacks or vtable-like dispatch; use a trait impl or service.

## 15. `@derive` and traits (type-level syntax)

- Operator `==` / `!=` use `std.Eq`; `< <= > >=` use `std.Ord`. Derive either to compare a struct/enum.
- `@derive(Copy, Eq, Ord, Hash, Show, Default)` on a type generates implementations; declaration order is enum order.
- Traits and impls exist for generic abstractions (for example UI message handlers):

```blood
impl ui.App<Msg> for Prefs {
    fn draw(s: Prefs, mut v: ui.View<Msg>) { .. }
    fn on(mut s: Prefs, msg: Msg, mut cmds: ui.Cmds<Msg>) { .. }
}
```
- Inherent methods on a type use companion functions `fn Type.method(first: Type, ..)`, not `impl Type { .. }`.

## 16. Test blocks

```blood
test "shapes" {
    let p = Point { x: 1.0, y: 2.0 }
    assert p.len_sq() == 5.0
    assert area(.Circle(2.0)) == 12.0
    assert try { checked(5)? } catch { TooBig { .. } => 0 } == 10
}
```
- Syntax: `test "what it checks" { assert <bool> }`. Every `assert` is one check; a failure prints concrete value diffs (including strings).
- Tests infer their failure rows; omit `fails { .. }`, and `?` works inside `test`.
- Tests are roots: they may write `provide { .. } { .. }` to wire host layers, or use `provide { Arena }` for arena slices.
- In manifest packages, prefer sibling `*_tests.blood` / `*_spec.blood` / `tests.blood` files over long inline tests (inline `test` blocks still work and `blood new` generates one). Sibling names alone do not exclude tests from builds.
- A test title starting with `Name.` can look like a child namespace and lose home access to private fields; start with the verb instead (`"checks Code.make"`).
- `dbg(expr)` prints `file:line: <value>` to stderr and returns the value unchanged.

## 17. Explicit differences from Rust and C (do not guess)

| Topic | Rust / C instinct | Blood 0.0.13 rule |
|---|---|---|
| Mutability | `let mut x` to mutate | `let x = 0` is mutable by default; Blood `0.0.21+` rejects `let mut` with a compile error (removed) |
| References | `&T`, `&mut T`, `*p`, lifetimes | No reference/deref syntax or lifetimes. Params borrow by default; `mut x: T` exclusive borrow with `f(mut x)`; `move x: T` ownership with `f(move x)`; dot calls auto-supply `mut`; `view T` for view returns |
| Paths | `std::u64::MAX`, `use` imports | Dot paths only: `std.u64.MAX`. No `use`/`mod`; per-file `namespace a.b`; no imports |
| Attributes | `#[derive(Copy)]` | `@derive(Copy, Eq, ...)`; item attributes use `@`; doc comments `///` directly above item |
| Casts | `x as u64` | No `as`. Use `x.to_u64()`, `x.to_f32()`, `x.to_i64()`, etc.; float→int saturates, NaN→0; int→int keeps low bits / extends by source signedness |
| Characters | `char` 4-byte Unicode scalar, `b'a'`, `b".."` types | **No `char` type.** `'a'` is an ASCII integer literal typed by its slot (`let c: u8 = 'a'`); no `b'x'`; `b"AB"` is `[u8; N]` |
| Strings | `String` + `&`, `s + t`, `format!` | `str` is an owned 24-byte UTF-8 value (SSO up to 23 bytes); no `+` on strings; build with `push`/`push_u64` or interpolate `"hi $name (${n + 1})"`; literal dollar `$$`; no `\$` escape |
| Option/Result constructors | `Some(x)`, `None`, `Ok(x)`, `Err(e)` | In expressions write `.Some(x)`, `.None`, `.Ok(x)`, `.Err(e)` when expected type is known, else `Option.Some(x)` / `Option<u64>.None`; bare forms are `unbound_name` in expressions (allowed in patterns). Single named field uses positional `.Some(x)` / `.Paid(ts)` (Rule P′) |
| `is` | Identity/type check | Pattern test for enum variants; binds payload; `x is 3` and `x is CONST` are rejected in 0.0.13 - use `==` or `match` |
| Conditionals | `if let`, ternary `?:` | No `if let` (use `if x is .Some(v)` or `let .Some(v) = x else { .. }`); `if`/`else` is an expression; no ternary |
| Loops | C `for (i=0; i<n; i++)`, Rust `iter()` | `for i in 0..n` (half-open) or `for i in 1..=n` (inclusive); `for x in xs` borrows, `for x in mut xs` mutates elements, `for x in move xs` consumes `Vec`; optional `for ... else`; `break value` yields loop value |
| Stateful loop | `recur(..)` or manual tail call | `loop (i: u64 = 0, acc: u64 = 0) { ... continue(i + 1, acc) }`; every path ends in `continue(..)` or `break` |
| `loop` / `break` | bare `break` only | Plain `loop { .. break value }` and stateful `loop (state) { .. break value }`; bare `break`/`return` yield `()` |
| Length | `s.len`, `xs.len()` mixed | `.len()` method everywhere in new code (`s.len()`, `xs.len()`, `v.len()`, `m.len()`). Field form still parses on `str`/slices/arrays only |
| Integer overflow | Wraps in release, traps in debug | Checked **always** (dev and release) for `+ - *`, unary `-`, division/remainder, shifts; opt in per function with `@overflow(wrap)` for hashing/PRNG math only; `wrapping_add`, `checked_add` (fails `std.Overflow`), `saturating_add` |
| Numeric suffixes | Usually required / type inference differs | Omit suffixes when slot/operand/expected type flows; add `u8..u64`, `i8..i64`, `f32`, `f64` when the checker reports `untyped_literal` |
| Integer types | `usize`, `isize`, `u128`, `i128` | Only `u8`–`u64`, `i8`–`i64`, `f32`, `f64` (plus `f16` for conversion); lengths/indices are `u64` |
| Module/visibility | `pub(crate)`, implicit private | `pub` exported, `priv` hidden; bare items currently parse public but target rule is package-private - write `pub` or `priv` explicitly |
| Methods | `impl Type { fn m(&self) }`, `self` | Top-level companion functions `fn Type.m(first: Type, ..)`, called `x.m()`; first parameter written explicitly, no `self` keyword |
| Struct update | `..old` copies or moves per field | `Type { x: 1, ..old }`; non-`Copy` fields are **moved** out of `old`, making `old` partially moved |
| Recursive types | `Box<T>` / `Option<Box<T>>` | No inline self-containment; use storage like `Vec<T>` or `Box<T>` even inside `Option` for structs |
| Match patterns | Ranges, slice patterns | Exhaustive `match`; literal, binding, wildcard, variant, `|`, guards; named-variant rest `..`; **no range patterns and no slice patterns**; tuple-variant patterns must name all fields (`_` to skip) |
| Exceptions/errors | `try/catch`, `Result` with `?` | `fails { E }` row; `fail .Variant { .. }`; `?` propagate; `??` default; `try { } catch { E { .. } => v, _ => ? }`; one error type per arm |
| Comments | `/* */` and `//` | `//` and attached `///` doc comments only; `/* */` refused |
| Semicolons | Required on statements | One statement per line; `;` accepted, never needed (including on `namespace`); empty block `{}` is `()` |
| Closures | Rust infers `FnMut`/`move` | Closure params default to read borrows; write `|mut x: T|` or `|move x: T|` explicitly; closures are second-class (call arguments only, never stored) |
| Tests | `#[test] fn` | Language-level `test "title" { assert expr }`; failure rows inferred; `assert` takes a `bool` |

## 18. Minimal verified program

```blood
package.blood:
Package { name: "probe" }

src/main.blood:
namespace probe.main

@derive(Copy, Eq, Show)
pub struct Point {
    x: f32
    y: f32 = 0.0
}

pub fn Point.len_sq(p: Point) -> f32 { p.x * p.x + p.y * p.y }

@derive(Copy, Eq)
pub enum Shape {
    Dot
    Circle(f32)
    Rect { w: f32, h: f32 }
}

pub fn area(s: Shape) -> f32 {
    match s {
        .Dot => 0.0
        .Circle(r) => 3.0 * r * r
        .Rect { w, h } => w * h
    }
}

pub fn casts(a: u8, b: i32, c: f64) -> (u64, f32, i64) {
    (a.to_u64(), a.to_f32(), b.to_i64() + c.to_i64())
}

pub fn generic<T: std.Copy + std.Eq>(a: T, b: T) -> bool { a == b }
pub fn apply(x: u64, f: |u64| -> u64) -> u64 { f(x) }

test "basics" {
    let p = Point { x: 3.0, y: 4.0 }
    assert p.len_sq() == 25.0
    assert area(.Circle(2.0)) == 12.0
    let (u, f, i) = casts(7, -2, 1.9)
    assert u == 7 && f == 7.0 && i == -1
    assert generic<u64>(1, 1)
    assert apply(3, |x: u64| -> u64 { x * 2 }) == 6
    let o: Option<u64> = .Some(5)
    let v = if o is .Some(x) { x } else { 0 }
    let .Some(y) = o else { return }
    assert v == 5 && y == 5
}
```
