# Marrow Architectural Contract

> **Authoritative Snapshot (synced against `e4dbcb47` / `cfc5057a`; `MVMAP` `4a361d74`; `MCPT1` `c4f3765`; DAG `e7092bd`; supersedes older inline Wave 1 identifiers below):**
> - **Domain:** `https://marrowmc.com` (Cloudflare Workers Assets, active zone; v38 deployed `8ccf88a3c4a14872a5441f315266e042`, `240` files, `26.31 MiB`, HTTP `200`).
> - **Standalone vanilla only (unified `host-core`):** Marrow targets unmodified vanilla Minecraft `1.7.10`, `1.21.1`, and `26.1.2` through the unified multi-release `host-core` agent (`host/src/`, building `marrow-bridge-core.jar` `--release 8` and `marrow-agent-core.jar` `Multi-Release: true` with a `--release 8` base for Java 8 JNI + LWJGL 2 and a `META-INF/versions/25` FFM overlay using `Linker.Option.critical(false)` strictly on `marrow_abi_version`, zero-alloc 8 KiB ASCII scratch (`7b8c36a`), and `Arena.global()` with `0` JDK 25 `sun.misc.Unsafe` warnings (`a0f372f`) and no Java LOC cap). `host-core` is driven by `2,990` `javap`-verified `MVMAP` entries (`650` `1.7.10` [`128/188/334`, `70,626 B`] + `1,123` `1.21.1` [`271/221/631`, `138,830 B`] + `1,217` `26.1.2` [`326/241/650`, `203,054 B`], `412,510 B` total, `packages/core/mappings`, `0` JAR errors, `4a361d74`) and `34` `MCPT1` targets (`7,670 B`, `25` client / `11` server active on `1.21.1` and `26.1.2`, `0` on `1.7.10`, `20/20` owner classes verified with `0` `VerifyError`s via JDK 25 `ClassFile.of().verify`, `packages/core/patch`, `8/8` `PatchKind` lowerings, `0` deferred, `c4f3765`), passing **`41/41`** registered `build-core` suites (`cfc5057a`, registering `NativeShaderBridgeTest` `315` checks, `0` warnings, `0` unregistered `*Test.java`, and `CrossLangWireTest --require-real` `952/952` with Contract 8 `MMD2` parity; 41 on JDK 25, 3 repeated with forced JNI, 41 on JRE 8 when available). `VirtualPackV2` includes the vanilla `SERVER_DATA` compatibility guard (`43` Mekanism custom-codec worldgen + `6` `neoforge` entries deferred, `9c644d7`; extended in `e0a219b` to defer loader-prefixed, custom-serializer, version-incompatible, and unregistered non-`minecraft:` recipe/advancement/loot entries, plus `1.7.10` legacy texture fallback resolving all `26/26` remaining lookups after `all17-v3` dropped `666 -> 26`, with live `all17-v4` at `34b5018` confirming `0` live `FileNotFoundException`, and `26.1.2` model post-passes) and soft-optional non-`minecraft:` imported tag entries (`b18ce05`, clearing `26.1.2` `enderio:painted_sand` Safe Mode); `VanillaJeiTransferBridge` (`dec5d9b`), `HostWorldActions` (`6002abd`), `ProxyBlockFactory.applyClientRenderLayer` (`3d694ea`), `VesselChunkRenderDriver` (`040ac3f`), and `ShaderGbufferBridge` + `ShaderShadowPassDriver` (`125c25a`) are wired into `host-core`. Legacy `host/agent`, `host/agent17`, `host/bridge`, `host/test`, and `host/build.{ps1,sh}` are retired and deleted (`-14,146 LOC`, `8cb914b`, `BLK-023`); only `host/src/` and `host/probe/` remain. macOS `arm64` JNI exports resolved in `BLK-021` (`e85fb88`); live runs verified `26.1.2` in-world (off and `BSL`), `1.7.10` `all17` load (`0` `VerifyError` / `0` traps; missing-texture `FileNotFoundException` count dropped `666 -> 26` in `all17-v3`, `e0a219b` resolved all `26/26` lookups in `VirtualPackV2`, and live `all17-v4` at `34b5018` confirmed `0` live `FileNotFoundException`, `0` `WARN` entries, `0` `ERROR` entries, and `25` total log lines), and `1.21.1` `all17` (`mod_count: 25`, `0` traps, `2.22 MiB` orbiting WebM, `8/19` blocks textured). Remaining `1.7.10` world-join parity is tracked under `BLK-009`. Zero Forge, NeoForge, Fabric, Quilt, Sodium, Iris, Mixin, ASM, or LWJGL3ify hooks or fallbacks exist in Marrow.
> - **Canonical ABI & schema hash:** `packages/core/wire/abi_schema.blood` is the single generated source of truth (via `marrow abi-gen`), locked by deterministic XXH64 hash **`0xDDF946659267068C`** (`wire.ABI_SCHEMA_HASH` and Java `HostAbi.ABI_SCHEMA_HASH`, checked at startup via `QUERY_ABI_SCHEMA_HASH = 13`), alongside `MarrowServiceVtable` (`152 B`, `MVT1`, `packages/core/abi_vtable/lib.blood`). Current wire ranges cover `.clot` slots `0..15`, `HOOK_*` `0..44` (`40..44` for Vessel), `CMD_*` `1..37` (`1..31` base, v2 `32..35` `CMD_PLAY_SOUND_OGG..CMD_PORT_MIRROR_SYNC` in `abi_schema.blood`, additive hash-preserving `36` `CMD_SYNTH_MOUSE` and `37` `CMD_CHUNK_FORCE` in `lib.blood`, plus `CMD_WRAP = 0xFFFF`), `QUERY_*` `1..15` (`1..12` schema, plus additive `13` `QUERY_ABI_SCHEMA_HASH`, `14` `QUERY_SHADER_STATE`, and `15` `QUERY_SHADER_STAGE_FBOS`), `HF_RENDER_DISTANCE = 0x1F8`, `HF_DEPTHTEX1_FBO = 0x3CC`, `OUT_*` bits `0..12` (including additive `OUT_SUPPRESS_VANILLA_DROPS = 1 << 12`; `W8-WIRE-CMDS`, `7e27896`; `CrossLangWireTest --require-real` `952/952` in `4c74fec`, including Contract 8 `MMD2` parity from `507b64c`), `MVID1` recording format, `ALSOFT_DRIVERS=null` / `wave` silent audio policy, and canonical seed `0x6D6172726F77` (`120265299357559`). `site/docs/specs/WAVE5_MASTER_ABI.md` is retained as a historical Wave 5 wave spec superseded by this file and live code.
> - **Companion specs:** `site/docs/specs/HOST_1_7_10_STANDALONE.md` (legacy `host/agent17` `1.7.10` spec, superseded by unified `host-core`), `site/docs/specs/MODULARUI2_ANALYSIS.md` (clean-room modular UI study; the temporary `mui` package was deleted in `5df8a51` and folded into `layout` and `kit_vanilla`), and `site/docs/specs/RENDERER_ANGELICA_SODIUM_IRIS.md` (unified `1.7.10`/`1.21.1`/`26.1.2` native renderer spec).
> - **Current workspace (Proposal A layout):** **`80` Blood packages** in root `workspace.blood`, **`Tier 0..7`**, `323` dependency edges (`BLK-022` Step 2 evicting all `9` Tier-5/Tier-6 mod dependencies from `packages/runtime` with `BUILTIN_MOD_COUNT = 0u32` and Tier-3 `RuntimeCore.shader_host: gpu.ShaderHostState`), **`0` cycles**, `0` upward deps, **`41` CLI commands** (`566241a` added `mvmap`; `BLK-006` closed in `cd0b28e` with `0` remaining non-Blood scripts outside `site/` and `host/`), **`0` CI `hygiene-gate` violations across all 9 rules**, **`0` strict-wiring violations**, and **`0` refused tests repo-wide** (`packages/game/sim` deleted in `BLK-012`; temporary `mui` package deleted in `5df8a51`; retired `packages/game/resource/meta.blood` replaced by canonical `packages/game/component` `ComponentInternTable` / `"MCP1"` in `d3eab27`).
> - **Top-level directories:** `packages/{core,game,engine,agent,sdk,runtime}`, `kits/{vanilla,studio}`, `cli`, `mods/*` (`bloodstream` and `laserio`; the other mods have their own repositories: [MarrowMC/refinedstorage](https://github.com/MarrowMC/refinedstorage), [MarrowMC/enderio](https://github.com/MarrowMC/enderio), [MarrowMC/mekanism](https://github.com/MarrowMC/mekanism), [MarrowMC/jei](https://github.com/MarrowMC/jei), and [MarrowMC/vessel](https://github.com/MarrowMC/vessel) for performance), `examples/*` (`ember`, `showcase`, `vitals`, `optic`, `probe`, `siphon`), `host` (`src` unified `host-core` and `probe`; legacy `agent*`, `bridge`, `test`, and `build.{ps1,sh}` deleted in `8cb914b`), `site` (`site/docs/specs/`, `site/docs/ledgers/`), and `tests` (`tests/e2e/`, `tests/bench/receipts/`).
> - **Public vocabulary:** `Marrow` (loader, CLI `marrow`, SDK `namespace marrow`, 10-function C ABI `marrow_*`), `Bloodstream` (first-party shader mod), `.marrow` (single mod), `.clot` (fused `mmap` pack image), `marrow.blood` (manifest), and `marrow.lock` (lockfile).
> - **SDK (`packages/sdk`, package `marrow`, `namespace marrow`):** Exposes the 11-service capability-split SDK v2 (`118` opcodes across `Core`, `Input`, `Assets`, `Net`, `Admin`, `UiV2`, `GpuV2`, `WorldRead`, `WorldWrite`, `Save`, `DataV2` in `services_v2.blood`, `cef95c5`) alongside the 5-service SDK (`Host`, `Ui`, `Gpu`, `World`, `Data`), plus `< 10 ms` zero-JVM `SimHost` / `SimHostV2`. Canonical item component metadata lives in `packages/game/component` (`ComponentInternTable` / `"MCP1"`); legacy Wave-1 `packages/game/sim` is deleted (`BLK-012`).
> - **Hard security rule:** Never mention internal model IDs, codenames, or early-access/embargoed model names in any file, comment, doc, or page.
> - **Media & receipts (`BLK-010`):** Public captures on `marrowmc.com` must come from standalone Marrow on unmodified vanilla Minecraft. `44/82` media files under `site/public/media/` are current post-Mojangles captures and `38/60` docs stills remain to recapture (`BLK-026`). Root media is specified in `tests/e2e/site_media_plan.json`, docs captures live in `tests/e2e/capture_plan.json`, and hardware receipts live in `tests/bench/receipts/`.
**Marrow** is a bare-metal, zero-pass-the-parcel Minecraft mod loader, capability-safe mod SDK, fused pack compiler, agent-first headless driver, and public documentation site written in **Blood**. One native core (`marrow.dll` / `libmarrow.dylib` / `libmarrow.so`) and one unified multi-release Java host (`host-core`, historically codenamed `graft`) run the exact same Blood mods across **Minecraft `1.7.10`, `1.21.1`, and `26.1.2`** on **Windows (`x86_64`), macOS (`arm64`), and Linux (`x86_64`)**.

---

## 0. Builder Rules Box (`blood 0.0.12` + `0.0.13` Portability Contract)

Every Blood file in this repository MUST compile cleanly without edits on both toolchains:

- **Windows (`x86_64`):** `.toolchain\blood-win\bin\blood.exe` (`blood 0.0.12`, store vintage `#6d46aeab`). Set `BLOOD_STD_STORE=<repo>\.toolchain\blood-win\share\blood\std-store`. Auto-discovers VS2022 `clang 19.1.5` (no `VsDevShell` needed).
- **macOS (`arm64`):** `<repo>/.toolchain/blood/blood` (`blood 0.0.13`, store vintage `#6d46aeab`).
- **Concurrent builder database isolation (MANDATORY):** Always pass a private `--db` per builder task (`blood --db %TEMP%\opencode\db-<pkg> test` on Windows; `/tmp/opencode-db-<pkg>` on POSIX). Never share `--db` across concurrent processes or checkout roots.
- **Zero symlinks/junctions:** Never create symlinks or directory junctions inside the workspace; `blood` rejects symlinked workspace members.

| Forbidden (fails on `0.0.12`, `0.0.13`, or runtime) | Mandatory Portable Idiom |
|---|---|
| `let mut x = 0` | `let x: u64 = 0` (`let` is mutable by default) |
| `/* block comments */` | `//` line comments and `///` attached doc comments (no blank line below `///`) |
| `x as u64`, `xs.len`, `self` parameter name | `x.to_u64()`, `xs.len()`, named receiver (`mut s: State`, `move h: Handle`) |
| Bare `Some(x)`, `None`, `Ok(x)`, `Err(e)` in expressions | `.Some(x)`, `.None` (or `Option<T>.None`), `.Ok(x)`, `.Err(e)` |
| `@derive(Clone)` | `@derive(Copy, Eq)` on value types; write explicit `.clone()` helper or move |
| `Vec.try_pop`, `Vec.try_remove`, `Vec.zeroed_u8` | `try { v.pop()? } catch { std.NotFound { .. } => ... }`; `Vec.filled<u8>(n, 0u8)` |
| `Vec.push_byte`, `Vec.push_str`, `Vec.push_u32_be` | `std.bytes.Bytes` (`b.push_byte(...)`, `b.push_str(...)`, `b.push_u32_be(...)`) |
| `Bytes.into_str`, `std.text.to_bytes` | `b.to_str()?` (returns owned `str`); `let raw: [u8] = s` (`str` auto-borrows to `[u8]`) |
| `std.f32.clamp`, `std.f32.{HALF_PI,INV_PI,lerp,smoothstep,signum,rem_euclid}` | `std.num.clamp<f32>(x, lo, hi)` and `ichor` math constants/helpers |
| Stored closures in structs; `@budget` on `@export` or hot leaves | Enum/tag dispatch or fn indices; put `@budget(max_heap_allocs: 0)` on a `priv` test wrapper |
| Bare `CatchErr` without `{ .. }` on struct error, or `{ .. }` on unit enum variant | Struct error: `MyErr { .. } => ...`; payloadless enum variant: `.Empty => ...` |
| `i32`/`u32` scalar args mixed with `[u8]` slices on `@export` | Use `u64` scalar args on slice-taking `@export` fns; `Option<std.ffi.MutPtr<T>>` for C pointers |
| Bare top-level items or bare struct fields | Explicit `pub` or `priv` on **every** top-level item and **every** struct field |
| `provide { sys.SysC }` inside non-root helpers | Helpers declare `needs { sys.SysC }`; only roots (`main`, `test`, `@export`) `provide` it |
| `FreeLibrary` / `dlclose` on a retired Blood `--cdylib` | **HARD CRASH on the next thread exit (`BLD-001`).** Call `BMOD_OP_SHUTDOWN` + `bmod_thread_leave()`, leave the image mapped, sweep stale shadow libraries on next boot |

---

## 1. Public Vocabulary & Strict-DAG Workspace Topology

### 1.1 Public Names (Three Concepts Only)
1. **`Marrow`**: The mod loader, native CLI (`marrow`), public Blood SDK (`namespace marrow`), and 10-function C ABI (`marrow_*`).
2. **`Bloodstream`**: The first-party shader mod (`mods/bloodstream`) running on standalone vanilla Minecraft (`1.7.10`, `1.21.1`, and `26.1.2`; `1.7.10` world-join parity tracked under `BLK-009`). Built-in presets are `Off` plus `30` post-process grading presets (no built-in shadow-map pass); third-party OptiFine/Iris `.zip` shaderpacks compile through `packages/core/glsl` and `PassGraphRuntime`.
3. **`.clot`**: Immutable, content-addressed, `mmap`-mounted fused pack image (`pack.clot`). Single-mod source/dev artifact: `.marrow`; mod manifest: `marrow.blood`; deterministic lockfile: `marrow.lock`.

### 1.2 Compiler-Verified Repository & Workspace Layout

Root `workspace.blood` explicitly enumerates **`80` Blood packages** under Proposal A layout (no `../` members and no Windows symlinks; legacy `packages/game/sim` deleted in `96d15ba` / `BLK-012`; temporary `mui` package deleted in `5df8a51`; retired `packages/game/resource/meta.blood` replaced by `packages/game/component` in `d3eab27`):

| Group | Count | Workspace Members |
|---|---:|---|
| `packages/core/*` | `19` | `abi_vtable`, `bcfg`, `diag`, `expr`, `glsl`, `http`, `image`, `manifest`, `mappings`, `math`, `nbt`, `pack`, `patch`, `prim`, `save`, `semver`, `text`, `wire`, `zip` |
| `packages/game/*` | `18` | `ai`, `cmd`, `combat`, `component`, `content`, `craft`, `datapack`, `graph`, `net`, `noise`, `portal`, `progress`, `resource`, `schematic`, `storage`, `thermo`, `world_pool`, `worldgen` |
| `packages/engine/*` | `14` | `anim`, `audio`, `chunk`, `font`, `gl_api`, `gpu`, `input`, `layout`, `mesh`, `particle`, `sys`, `theme`, `ui`, `world_mirror` |
| `packages/agent/*` | `5` | `agent`, `bot`, `importer`, `launcher`, `video` |
| `packages/sdk`, `packages/runtime` | `2` | `packages/sdk` (`marrow`), `packages/runtime` (`runtime`) |
| `kits/*` | `2` | `kits/vanilla` (`kit_vanilla`), `kits/studio` (`kit_studio`) |
| `cli` | `1` | `cli` (`marrow` / `marrow.exe`) |
| `mods/*` | `13` | `bloodstream`, `laserio`, and the `11` performance mods, which already live in [MarrowMC/vessel](https://github.com/MarrowMC/vessel) and leave here next |
| `examples/*` | `6` | `ember`, `showcase`, `vitals`, `optic`, `probe`, `siphon` |
| **Total** | **`80`** | **`323` edges, `0` cycles, `0` upward deps** |

Non-Blood directories sit alongside the Blood workspace: `host/` (`host/src/` unified multi-release `host-core` agent and bootstrap bridge, and `host/probe` benchmark probe agent; legacy `host/agent*`, `host/bridge`, `host/test`, and `host/build.{ps1,sh}` deleted in `8cb914b`), `site/` (React + TypeScript + Vite SSR frontend for `marrowmc.com`, plus `site/docs/`), and `tests/` (`tests/e2e/`, `tests/bench/`).

### 1.3 Strict-DAG Package Matrix (`Tier 0..7`, `Tier(dep) < Tier(pkg)`)

Under the earlier 7-tier layout, `20` peer packages sat at the bottom tier and could not import one another, causing duplicated endian, sort, hex, UTF-8, JSON, and PRNG helpers. The live **`Tier 0..7`** architecture extracts a single zero-dependency **`Tier 0: packages/core/prim`** (`caps: []`, `@budget(max_heap_allocs: 0)`) and places the remaining layers in **`Tier 1..7`** (landed in `5df8a51`).

`cli/cmd_new_check.blood::package_tier` enforces strict `Tier(dep) < Tier(pkg)` across non-mod tiers, forbids upward dependencies out of the mod tier and non-mod intra-mod-tier edges, and runs 3-color DFS over intra-mod-tier edges (`mods/bloodstream` dropped its `probe` dependency in `e7092bd`). Today: **`69` packages, `305` edges, `0` cycles, `0` upward deps, `0` refused tests repo-wide**.

| Tier | Role | Count | Packages (`package.blood` name; `caps: []` unless noted) |
|---:|---|---:|---|
| **0** | Universal Bedrock | `1` | `prim` (`packages/core/prim`, `@budget(max_heap_allocs: 0)`: LE/BE/VarInt, Modified UTF-8, ASCII/hex/UTF-8, RFC-8259 `JsonWriter`, path confinement, saturating math, `SplitMix64`, index sort/binary search, `Rect`, `BlockPos`/`ChunkPos`/`Face6`/`ToolMask`/`McRuleset`). |
| **1** | OS/FFI Shim, Core Codecs & Domain Algebra | `21` | `audio`, `bcfg`, `cmd`, `expr`, `font`, `gl_api` (GL dispatch interface + mock), `graph`, `http`, `image`, `input`, `math`, `nbt`, `pack`, `resource` (`ResourceKey`/`ResourceStack`/`Inventory`/`StorageLedger`), `semver`, `sys` (C11 `SysC` `msys_*`), `text` (`TrigramIndex` + `ascii_lower`), `theme`, `thermo`, `wire` (`abi_schema.blood`, `ABI_SCHEMA_HASH = 0xDDF946659267068C`), `zip`. |
| **2** | Engine, Compiler & Game Foundations | `24` | `abi_vtable`, `ai`, `anim`, `chunk`, `combat`, `component` (canonical `ComponentInternTable` / `"MCP1"`), `content`, `craft`, `datapack`, `diag`, `glsl` (OptiFine/Iris `.zip` loader + `PassGraph`), `launcher`, `layout`, `manifest`, `mappings` (`MVMAP`, `2,990` `javap`-verified entries, `412,510 B`, `4a361d74`), `mesh`, `net`, `noise`, `particle`, `patch` (`MCPT1`, `34` targets, `7,670 B`: `25` client / `11` server active on `1.21.1` and `26.1.2`, `0` on `1.7.10`, `20/20` owner classes verified, `c4f3765`), `portal`, `save`, `schematic`, `video`. |
| **3** | GPU Pipelines, World State, Spatial Engines & SDK | `9` | `bot`, `gpu`, `importer`, `marrow` (`packages/sdk`), `progress`, `storage`, `world_mirror`, `world_pool`, `worldgen`. |
| **4** | Immediate-Mode UI Kernel | `1` | `ui`. |
| **5** | Native Minecraft Widget Kits, Agent & Single CLI | `4` | `agent` (`test_caps`), `cli` (OS `caps`), `kit_studio`, `kit_vanilla`. *(The former `mui` package was deleted in `5df8a51` and folded into `layout` and `kit_vanilla`.)* |
| **6** | Standalone Mods & Examples | `8` | `mods/*`: `bloodstream`, `laserio`; `examples/*`: `ember`, `showcase`, `vitals`, `optic`, `probe`, `siphon`. |
| **7** | Generic Runtime Loader | `1` | `runtime` (`[.Fs, .Clock, .Random]`, `--cdylib` exporting `marrow_*`; dynamically loading fused `.clot` packs and `.marrow` mods via `abi_vtable` while retiring remaining static `mods/*`/`examples/*` deps and `SimState` under `BLK-022`/`BLK-024`). |
| **JVM / Web** | Host Adapters & Website | - | `host/` unified multi-release `host-core` (`host/src/`, `marrow-bridge-core.jar` + `marrow-agent-core.jar` `--release 8` base with `META-INF/versions/25` FFM overlay, `MVMAP` + `MCPT1`) and `host/probe` (legacy `host/agent*`, `host/bridge`, `host/test`, and `host/build.{ps1,sh}` retired in `8cb914b`); `site/` (Bun + Vite + React + TS SSR). |

> **Note on Blood `package.blood` `caps` vs `marrow.blood` engine `caps`:** Every Tier 6 mod sets `caps: []` in `package.blood` (with test-only `test_caps: [.Fs, .Env]` on `bloodstream` and `test_caps: [.Fs]` on `ember`, `showcase`, and `siphon`) and declares Minecraft engine capabilities (`[.Hud]`, `[.Machine, .Hud, .Net]`, etc.) in `marrow.blood`, enforced statically by `manifest` when generating `generated_dispatch.blood`.
>
> **Note on historical Sections 2-4 below:** Sections 2, 3, and 4 retain the original Wave 1 baseline wire/symbol notes (earlier names `plasma`, `clot`, `heme`, `ichor`, `sanguine`, `sinew`, `aorta`, `tissue`, `triage`, `valve`, `graft` map to `wire`, `pack`, `manifest`, `math`/`image`, deleted `sim`, `sys`, `gpu`, `ui`, `agent`, `runtime`, `host`; `TrigramIndex` moved to `packages/core/text`, `MachineWorld` was replaced by `graph`, `resource`, and `noise`, and item metadata moved to `packages/game/component` `ComponentInternTable` / `"MCP1"`). For authoritative current ABI constants (`0xDDF946659267068C`), inspect `packages/core/wire/abi_schema.blood` and `host/src/main/java/com/marrow/hostcore/HostAbi.java` (and see archived `site/docs/specs/WAVE5_MASTER_ABI.md` for Wave 5 layout history).

### 1.4 Parallel Swarm Working Rules

1. **Two-step wave protocol (widen canonical primitives before fan-out):** Never run parallel builders against missing lower-tier primitives or missing `package.blood` dependencies. Land a small **Step A (Foundation)** pass first to widen shared Tier 0-4 APIs and `package.blood` edges. **Step B (Parallel Fan-Out)** builders must not create `*_bridge.blood` FFM-copy shims, trailing save sidecars, bit-stuffed integer flags, or local `pack_builder` wrappers. When a shared primitive is missing, stop and log `BLK-XXX` in `site/docs/ledgers/BLOCKERS.md`.
2. **Mechanical zero-orphan and zero-duplication CI gate (`marrow check --strict-wiring`):** Fail `marrow check` in CI when: **(a)** any non-SDK `pub fn` or module in Tiers 4-7 has `0` production callers outside `*_tests.blood`; **(b)** any file outside `packages/core/prim` or `packages/core/wire` defines local endian (`read_u32_le`/`put_u32_le`), hex-nibble, JSON-escape, `SplitMix64`, or manual `CLOTIMG1` header writers; or **(c)** any `.ts`, `.js`, or `.ps1` script is added outside `site/` and `host/src/build-core.*`.
3. **Live vertical-slice definition of done (`SimHost` never counts as wired):** Do not mark a host hook, runtime bridge, UI widget, mod screen, or performance module done or advertise it in docs until an automated headless `marrow e2e` test boots unmodified vanilla Minecraft, drives the feature through real player inputs and world interactions (zero `/config` `demo.*` backdoors), saves and reloads the world when stateful, and verifies both `/state` invariants and a real `/screenshot` PNG.
4. **Single generated source of truth for ABIs, metadata, docs, and receipts:** Generate `wire`, `manifest/caps`, `diag`, and Java `HostAbi.java` from `wire/abi_schema.blood` (zero manual hex copies). Generate package/tier tables and `site/` counts from `workspace.blood` and `package.blood`. Run `marrow docs --verify` to compile every documented Blood snippet and CLI example on every commit. Import benchmark numbers in `site/` strictly from `receipts.ts` (`null` or `pending` until measured on standalone target hardware).
5. **No `--no-verify` merges to `main`, no source LOC caps, and zero silent `catch (Throwable)`:** Gate `main` on multi-OS `.github/workflows/ci.yml` (Windows `x86_64`, macOS `arm64`, Linux `x86_64`). Enforce `@budget(max_heap_allocs: 0)`, compiled binary size, and p99 frame time instead of arbitrary source line-count ceilings (no Java or Blood LOC cap is enforced). Replace silent `catch (Throwable ignored) {}` blocks with startup-verified `MethodHandle` binding and a rate-limited diagnostic ring whose newest warning or error per code (up to 16) is surfaced as `host_diag` in `GET /state`; errors also go to stderr once per code.

---

## 2. Binary Wire ABI (`plasma`) & 10-Function C ABI (`valve`)

### 2.1 `HostFrame` (`4,096 B`, 128-Byte Coherence-Granule Aligned)
Allocated once in off-heap native memory (`Arena.global().allocate(4096, 128)` on Java 25; `MemoryUtil.memAlignedAlloc(128, 4096)` on Java 8/21) and shared across every frame with zero marshaling copies.

| Byte Range | Size | Field(s) & Exact Offsets (Little-Endian) |
|---|---|---|
| `0x000..0x07F` | `128 B` | **Control Granule 0 (Host -> Blood & Fast Gate):**<br>`0x000` `magic: u32` (`0x4D525731` `"MRW1"`), `0x004` `abi_version: u32` (`1`), `0x008` `mc_version_id: u32` (`10710`, `12101`, `260102`), `0x00C` `host_flags: u32` (`1=HEADLESS`, `2=AGENT`, `4=SODIUM`, `8=SERVER`, `16=MACOS`, `32=CORE_GL`)<br>`0x010` `active_hooks_mask: u64` (written by `valve`; `graft` skips native crossing in `0.3 ns` when `(mask & bit) == 0`)<br>`0x018` `out_flags: u32` (`1=CANCEL_EVENT`, `2=GRAB_CURSOR`, `4=UNGRAB_CURSOR`, `8=DIRTY_CHUNKS`, `16=SCREENSHOT_READY`, `32=QUIT`, `64=CAMERA_OVERRIDE`; live bits `0..12` through `OUT_SUPPRESS_VANILLA_DROPS = 1 << 12`), `0x01C` `trap_count: u32`<br>`0x020` `frame_index: u64`, `0x028` `server_tick: u64`, `0x030` `wall_time_ns: u64`, `0x038` `dt_sec: f32`, `0x03C` `partial_tick: f32`<br>`0x040` `fb_width: i32`, `0x044` `fb_height: i32`, `0x048` `win_width: i32`, `0x04C` `win_height: i32`, `0x050` `gui_scale: f32`, `0x054` `fov_deg: f32`<br>`0x058` `main_fbo_id: u32`, `0x05C` `main_color_tex: u32`, `0x060` `main_depth_tex: u32`, `0x064` `depth_is_rbo: u32`<br>`0x068` `event_ring_addr: u64`, `0x070` `cmd_ring_addr: u64`, `0x078` `packet_arena_addr: u64` |
| `0x080..0x0FF` | `128 B` | **Control Granule 1 (Tier B Sodium & Pass Handles):**<br>`0x080` `sodium_gbuffer_fbo: u32`, `0x084` `sodium_colortex0: u32`, `0x088` `sodium_colortex1: u32`, `0x08C` `sodium_colortex2: u32`<br>`0x090` `sodium_depthtex1: u32`, `0x094` `sodium_shadow_fbo: u32`, `0x098` `sodium_shadow_tex: u32`, `0x09C` `sodium_hdr_copy_tex: u32`<br>`0x0A0` `active_pack_idx: u32`, `0x0A4` `drawer_open: u32`, `0x0A8..0x0FF` reserved zero |
| `0x100..0x1FF` | `256 B` | **World, Player & Input Snapshot:**<br>`0x100` `cam_pos: [f64; 3]`, `0x118` `prev_cam_pos: [f64; 3]`, `0x130` `cam_yaw: f32`, `0x134` `cam_pitch: f32`, `0x138` `cam_roll: f32`, `0x13C` `sun_angle_rad: f32`<br>`0x140` `world_time_ticks: i64`, `0x148` `rain_strength: f32`, `0x14C` `thunder_strength: f32`, `0x150` `dimension_id: i32`, `0x154` `eye_in_water: u32`, `0x158` `eye_block_light: u32`, `0x15C` `eye_sky_light: u32`<br>`0x160` `night_vision: f32`, `0x164` `held_light: f32`, `0x168` `player_health: f32`, `0x16C` `player_food: i32`<br>`0x170` `mouse_x: f32`, `0x174` `mouse_y: f32`, `0x178` `scroll_dx: f32`, `0x17C` `scroll_dy: f32`, `0x180` `mouse_buttons: u32`, `0x184` `cursor_grabbed: u32`, `0x188` `mc_screen_open: u32`, `0x18C` `chunk_dirty: u32`<br>`0x190..0x1CF` `key_bitmap: [u64; 8]`, `0x1D0..0x1FF` `player_block_pos: [i32; 3]` + `target_block_id: u32` + `0x1F8` `HF_RENDER_DISTANCE: f32` (blocks, additive slot, `e9dc63a`) + pad |
| `0x200..0x3FF` | `512 B` | **Matrices & Camera Overrides:**<br>`0x200` `gbuffer_mv: [f32; 16]`, `0x240` `gbuffer_proj: [f32; 16]`, `0x280` `gbuffer_mv_inv: [f32; 16]`, `0x2C0` `gbuffer_proj_inv: [f32; 16]`, `0x300` `frustum_planes: [f32; 24]`<br>`0x360` `out_fov_scale: f32` (`1.0` default; written by `optic`), `0x364` `out_freecam_active: u32`, `0x368` `out_freecam_pos: [f64; 3]`, `0x380` `out_freecam_yaw_pitch: [f32; 2]`, `0x3CC` `HF_DEPTHTEX1_FBO: u32` (`4 B` additive slot), remaining `0x388..0x3FF` pad |
| `0x400..0x5FF` | `512 B` | **Telemetry & Triage Control:**<br>`0x400` `boot_us: u64`, `0x408` `clot_mmap_us: u64`, `0x410` `dispatch_ns: u64`, `0x418` `gpu_pass_ns: u64`, `0x420` `mod_count: u32`, `0x424` `quarantined_count: u32`<br>`0x428` `clock_mode: u32` (`0=wall, 1=step`), `0x42C` `step_remaining: u32`, `0x430` `virtual_time_ns: u64`, `0x438` `control_port: u32`, `0x43C` `fps_ewma: f32`, `0x440..0x53F` `per_mod_us_top32: [u32; 64]`, `0x540..0x5FF` pad |
| `0x600..0xCFF` | `1,792 B` | **Embedded `BloodUbo` (`std140`, `448 x f32`):** Exact bit-for-bit `BloodUbo` layout from `docs/specs/BLOODSTREAM_V2_UBO.md` (`0x000..0x1FF` 8x `mat4`, `0x200..0x2FF` 16x `vec4` camera/sun/world/ctrl/split/trans/fx, `0x300..0x4FF` `frame[16]` + `prevFrame[16]`, `0x500..0x57F` `style[4]` + `prevStyle[4]`, `0x580..0x6FF` `extra[24]`) |
| `0xD00..0xFFF` | `768 B` | **Scratch Exchange:** `0xD00` `status_len: u32`, `0xD04..0xFFF` UTF-8 status/overlay scratch (`764 B`) |

### 2.2 Shared Rings, Hook Bits & Hot-Reload `bmod_entry` ABI (`plasma`)
- **`EventRing` (`64 KiB` = `65,536 B`):** `0..127` `write_seq: u64` (128B-padded), `128..255` `read_seq: u64` (128B-padded), `256..65535` `4,080 x 16 B` `EventRecord` (`kind: u16`, `mods: u16`, `a: i32`, `b: i32`, `c: u32`). `EV_KEY=1`, `EV_CHAR=2`, `EV_MOUSE_BTN=3`, `EV_SCROLL=4`, `EV_BLOCK_BREAK=5`, `EV_BLOCK_PLACE=6`, `EV_PLAYER_JOIN=7`, `EV_PLAYER_LEAVE=8`, `EV_CHUNK_LOAD=9`.
- **`CmdRing` (`64 KiB` = `65,536 B`):** `0..127` `write_off: u64`, `128..255` `read_off: u64`, `256..65535` `65,280 B` 8-byte-aligned command stream. `CmdHeader` (`8 B`): `opcode: u16`, `flags: u16`, `payload_len: u32` (`CMD_SET_BLOCK=1`, `CMD_CHAT=2`, `CMD_SOUND=3`, `CMD_TELEPORT=4`, `CMD_EXEC=5`, `CMD_CURSOR=6`, `CMD_NET_SEND=7`, ..., `CMD_MARK_SECTION_DIRTY=31`, `CMD_PLAY_SOUND_OGG=32`..`CMD_PORT_MIRROR_SYNC=35`, `CMD_SYNTH_MOUSE=36` (`16 B` LE), `CMD_CHUNK_FORCE=37` (`16 B` LE), `CMD_WRAP=0xFFFF`).
- **`PacketArena` (`256 KiB` = `262,144 B`):** Two `128 KiB` SPSC rings (`0..131071` `c2s`, `131072..262143` `s2c`), each with `128B` write cursor + `128B` read cursor + `130,816 B` framed packets (`channel_hash: u64`, `sender_id: u32`, `len: u32`, `payload[len]` padded to 8B). Singleplayer `Side.Both` mods exchange `@repr(C)` structs over `LocalChannelRing` with zero heap copy; multiplayer bridges over one `blood:raw` payload channel.
- **`u64` Hook Bits:**
  - `HOOK_INIT = 1u64 << 0` · `HOOK_SHUTDOWN = 1u64 << 1` · `HOOK_CLIENT_TICK = 1u64 << 2` · `HOOK_SERVER_TICK = 1u64 << 3`
  - `HOOK_FRAME_BEGIN = 1u64 << 4` · `HOOK_WORLD_POST = 1u64 << 5` · `HOOK_HUD_2D = 1u64 << 6` · `HOOK_FRAME_END = 1u64 << 7`
  - `HOOK_INPUT = 1u64 << 8` · `HOOK_RESIZE = 1u64 << 9` · `HOOK_CHUNK_GEN = 1u64 << 10` · `HOOK_PLAYER_JOIN = 1u64 << 11`
  - `HOOK_PLAYER_LEAVE = 1u64 << 12` · `HOOK_NET_C2S = 1u64 << 13` · `HOOK_NET_S2C = 1u64 << 14`
  - `HOOK_SODIUM_SHADOW = 1u64 << 15` · `HOOK_SODIUM_GBUFFER = 1u64 << 16` · `HOOK_SODIUM_DEFERRED = 1u64 << 17` · `HOOK_SODIUM_WATER = 1u64 << 18`
- **Hot-Reload Child `--cdylib --rt-prefix bmod` Contract (`bmod_entry(op: u64, a0: u64, a1: u64) -> i64`):**
  - `BMOD_OP_ABI_VER = 0` (returns `1`) · `BMOD_OP_INIT = 1` (`a0 = frame_addr`, `a1 = vtable_addr`) · `BMOD_OP_SHUTDOWN = 2`
  - `BMOD_OP_DISPATCH = 3` (`a0 = frame_addr`, `a1 = hook_bit`, returns `out_flags`) · `BMOD_OP_SERIALIZE = 4` (`a0 = buf_addr`, `a1 = cap`, returns written len)
  - `BMOD_OP_DESERIALIZE = 5` (`a0 = buf_addr`, `a1 = len`) · `BMOD_OP_HOOKS_MASK = 6` (returns mod's `u64` hook bitmask) · `BMOD_OP_EXPORT_VTBL = 7` (writes the 88-byte `BmodHeader`)
  - A reload goes through the same `install_module` in `packages/runtime/loader.blood` as the first load: check ABI and header, `SERIALIZE` the running module, then rehearse `INIT` and `DESERIALIZE` of the new one on a copy of the `HostBridge` and `UiContext`, without the ports of the pack, with the rings and OpenGL detached, and with a frame and a packet arena of its own. A failure up to here drops the copy and leaves the running module and everything it set up in place. After that the reload is a restart of the mod: `SHUTDOWN` the old module, then `INIT` and `DESERIALIZE` the new one on the real host. If that second start fails, the slot is quarantined and the serialized state waits for the next module that starts. Ports are the one resource with a tracked owner: a port that the old module leaves registered keeps its contents when the new one registers it again, and is removed when it does not. Meshes, textures and forced chunks have no owner, so a module must release them in `SHUTDOWN`. The new module must be built from the same mods and may not ask for services the pack was not granted.

### 2.3 Exact 10-Function `marrow_*` C ABI (`valve` + `sinew/c/jni_bridge.c`)

Every `@export` in `valve` is `needs`-free, arms Blood's automatic `--cdylib` trap boundary (`blood_cdylib_last_trap()`, `blood_last_trap_code()`, `blood_last_trap_msg()`, `blood_thread_enter()`, `blood_thread_leave()`), and is simultaneously callable via **Java 25 FFM** (`Linker.Option.critical(false)`), **Java 21 LWJGL `JNI.invoke*`**, and **Java 8/21 `JNIEXPORT`** stubs compiled directly into the same shared library via `sinew/c/jni_bridge.c`:

| # | Blood `@export` in `valve` | Emitted C11 Signature (`marrow.h`) | Java 25 FFM `FunctionDescriptor` | Java 8 / 21 `MarrowNative` JNI (`graft-bridge`) |
|---|---|---|---|---|
| 1 | `@export("marrow_abi_version")`<br>`pub fn c_abi_version() -> i32` | `int32_t marrow_abi_version(void);` *(returns `1`)* | `of(JAVA_INT)` | `static native int abiVersion();` (`JNI.invokeI`) |
| 2 | `@export("marrow_init")`<br>`pub fn c_init(frame: Option<MutPtr<HostFrame>>, gl_loader: u64) -> i32` | `int32_t marrow_init(wire_HostFrame *frame, uint64_t gl_loader);` | `of(JAVA_INT, ADDRESS, JAVA_LONG)` | `static native int init(long frameAddr, long glLoader);` (`JNI.invokePPI`) |
| 3 | `@export("marrow_shutdown")`<br>`pub fn c_shutdown()` | `void marrow_shutdown(void);` | `ofVoid()` | `static native void shutdown();` (`JNI.invokeV`) |
| 4 | `@export("marrow_dispatch")`<br>`pub fn c_dispatch(frame_addr: u64, hook_bit: u64) -> u32` | `uint32_t marrow_dispatch(uint64_t frame_addr, uint64_t hook_bit);` *(returns `out_flags`)* | `of(JAVA_INT, JAVA_LONG, JAVA_LONG)` + `critical(false)` | `static native int dispatch(long frameAddr, long hookBit);` (`JNI.invokeJJI`) |
| 5 | `@export("marrow_on_resize")`<br>`pub fn c_on_resize(frame: Option<MutPtr<HostFrame>>, w: i32, h: i32)` | `void marrow_on_resize(wire_HostFrame *frame, int32_t w, int32_t h);` | `ofVoid(ADDRESS, JAVA_INT, JAVA_INT)` | `static native void onResize(long frameAddr, int w, int h);` |
| 6 | `@export("marrow_poll_control")`<br>`pub fn c_poll_control(frame: Option<MutPtr<HostFrame>>) -> i32` | `int32_t marrow_poll_control(wire_HostFrame *frame);` | `of(JAVA_INT, ADDRESS)` | `static native int pollControl(long frameAddr);` (`JNI.invokePI`) |
| 7 | `@export("marrow_reload_mod")`<br>`pub fn c_reload_mod(slot: u64, dll: [u8], shadow_dir: [u8]) -> i32` | `int32_t marrow_reload_mod(uint64_t slot, const uint8_t *dll_ptr, size_t dll_len, const uint8_t *sd_ptr, size_t sd_len);` | `of(JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)` | `static native int reloadMod(long slot, String dllPath, String shadowDir);` |
| 8 | `@export("marrow_mmap_clot")`<br>`pub fn c_mmap_clot(slot: u64, path: [u8]) -> i64` | `int64_t marrow_mmap_clot(uint64_t slot, const uint8_t *p_ptr, size_t p_len);` | `of(JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG)` | `static native long mmapClot(long slot, String clotPath);` |
| 9 | `@export("marrow_query")`<br>`pub fn c_query(kind: u64, arg: u64, mut out: [u8]) -> i64` | `int64_t marrow_query(uint64_t kind, uint64_t arg, uint8_t *out_ptr, size_t out_len);` *(2-step `(NULL,0)` sizing probe)* | `of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG)` | `static native long query(long kind, long arg, long outAddr, long outCap);` |
| 10 | `@export("marrow_set_config")`<br>`pub fn c_set_config(flags: u64, key: [u8], val: [u8]) -> i32` | `int32_t marrow_set_config(uint64_t flags, const uint8_t *k_ptr, size_t k_len, const uint8_t *v_ptr, size_t v_len);` | `of(JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG)` | `static native int setConfig(long flags, String key, String val);` |

**`marrow_query` `kind` constants (`plasma`):** `QUERY_BOOT_US = 1`, `QUERY_LAST_ERROR = 2`, `QUERY_MOD_LIST_JSON = 3`, `QUERY_CLASS_PATCH = 4` (`arg` = XXH64 of internal JVM class name `net/minecraft/...`; copies pre-patched `.class` bytes from `.clot` `CLASS_PATCHES` section or returns `0` on miss), `QUERY_ASSET_BYTES = 5` (`arg` = XXH64 of `ns:path`), `QUERY_UI_TREE_JSON = 6`, ..., `QUERY_ABI_SCHEMA_HASH = 13`, `QUERY_SHADER_STATE = 14` (`124 B` LE `ShaderStateWire`, `7e27896`), `QUERY_SHADER_STAGE_FBOS = 15` (`108 B` LE, `27` `u32` stage FBO handles).
**`marrow_set_config` standard keys:** `"game_dir"` (`flags` bit 0 = `--headless`, bit 1 = `--agent`), `"clot_path"`, `"agent_port"`, `"pack"`, `"knob.<name>"`.

---

## 3. `.clot` Fused Pack Image Format (`clot`) & Manifest/Codegen (`heme`)

### 3.1 `.clot` Binary Layout (`64 B` Header + `256 B` Directory + `64 B`-Aligned Sections)
- **Header (`0x000..0x03F`, `64 B`):**
  - `0x00`: `magic: [u8; 8]` = `b"CLOTIMG1"`
  - `0x08`: `format_version: u32` (`1`), `0x0C`: `flags: u32` (`1` = little-endian, 64-byte section alignment)
  - `0x10`: `total_bytes: u64`
  - `0x18`: `mod_count: u32`, `0x1C`: `section_count: u32` (`10`)
  - `0x20..0x3F`: `blake3_256: [u8; 32]` = `std.hash.blake3` over `header[0..32]` concatenated with `image[64..total_bytes]`.
- **Section Directory (`0x040..0x13F`, `16 x 16 B` `SectionEntry`, indices `0..9` populated, `10..15` zeroed):**
  - `0x00`: `offset_granules: u32` (actual byte offset = `offset_granules.to_u64() << 6`, addressing up to **256 GiB** at 64-byte alignment)
  - `0x04`: `elem_count: u32`
  - `0x08`: `byte_len: u64`
- **10 Canonical Sections (`clot.SECT_*`):**
  - `0 MOD_TABLE` (`32 B` fixed records: `id_off: u32`, `id_len: u16`, `side: u8`, `tier_flags: u8`, `ver_off: u32`, `ver_len: u32`, `caps_mask: u64`, `hooks_mask: u64`)
  - `1 TOPO_ORDER` (`u16` mod indices in deterministic Kahn topological execution order)
  - `2 HOOK_TABLES` (`20` hook vectors of `u16` mod indices for O(active-mods) iteration)
  - `3 CAP_BITMAP` (`u64` engine + host capability masks per mod slot)
  - `4 ASSET_VFS` (SoA table sorted by `xxh64(ns_path)`: `hashes: [u64; N]`, `path_offs: [u32; N]`, `path_lens: [u32; N]`, `data_offs: [u64; N]`, `data_lens: [u32; N]`, `flags: [u32; N]` - O(log N) zero-alloc slice lookup!)
  - `5 BIN_TABLES` (serialized `sanguine` blocks, items, recipes + trigram index, tags, lang strings)
  - `6 CLASS_PATCHES` (sorted `xxh64(jvm_internal_name)` -> `(off: u64, len: u32, orig_xxh64: u64)` AOT pre-patched `.class` blobs)
  - `7 TEX_ATLAS` (packed `RGBA8`/`R8` noise & LUT textures with `16 B` `TexHeader { w: u32, h: u32, channels: u32, data_off: u32 }`)
  - `8 SHADER_CACHE` (pre-compiled `.blood` `640 B` pack binaries + preprocessed GLSL templates)
  - `9 DATA_ARENA` (immutable `64 B`-padded byte pool referenced by sections `0..8`)
- **Zero-Allocation Guarantee:** Every reader function on `raw: [u8]` (`verify_digest`, `section_slice`, `mod_count`, `mod_entry`, `lookup_asset_hash`, `lookup_class_patch_hash`) runs with **0 heap allocations**, verified by a `priv fn` `@budget(max_heap_allocs: 0)` unit test.

### 3.2 `marrow.blood` Manifest, Capability Bits & Static Fused Dispatch (`heme`)
Each mod root contains a canonical data-literal `marrow.blood` parsed by `heme.parse_manifest(src: str)`:

```blood
Mod {
    id: "siphon"
    name: "Siphon Logistics"
    version: "0.1.0"
    side: .Both
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Gen, .Machine, .Hud, .Net]
    deps: []
}
```

- **Capability Bitmask (`heme.CAP_*`, `caps: []` deny-by-default):**
  - Engine capabilities (bits `0..9`): `CAP_RENDER = 1<<0`, `CAP_WORLD_READ = 1<<1`, `CAP_WORLD_WRITE = 1<<2`, `CAP_INPUT = 1<<3`, `CAP_HUD = 1<<4`, `CAP_ASSETS = 1<<5`, `CAP_NET = 1<<6`, `CAP_GEN = 1<<7`, `CAP_MACHINE = 1<<8`, `CAP_HOST = 1<<9`.
  - Host capabilities (bits `16..18`, refused unless `--allow-host-caps` is explicitly granted at `marrow fuse`): `CAP_FS = 1<<16`, `CAP_NET_RAW = 1<<17`, `CAP_PROCESS = 1<<18`.
- **Static Fused Dispatch Emitter (`heme.emit_fused_dispatch`):**
  Generates `generated_dispatch.blood` for `marrow fuse` containing `pub const UNION_HOOKS_MASK: u64`, `pub const STATE_ARENA_BYTES: u64`, `pub const MOD_<i>_OFF: u64`, and direct branch-predicted `dispatch_hook(hook_bit: u64, ...)` functions that check the 256-slot hot-reload override table (`hot_slots[i]`) first and otherwise call `<mod_ns>.on_<hook>(...)` directly inside `provide { ... }` scoped strictly to that mod's declared `caps`!

---

## 4. Exact Package Symbol Contracts (Zero Cross-Wave Drift)

### 4.1 Tier 0 Contracts (`plasma`, `clot`, `heme`, `ichor`, `sanguine`)

```blood
// marrow/wire
namespace wire

pub const ABI_VERSION: i32 = 1i32
pub const FRAME_MAGIC: u32 = 0x4D525731u32
pub const HOST_FRAME_BYTES: u64 = 4096u64
pub const EVENT_RING_BYTES: u64 = 65536u64
pub const CMD_RING_BYTES: u64 = 65536u64
pub const PACKET_ARENA_BYTES: u64 = 262144u64
pub const UBO_OFFSET: u64 = 0x600u64
pub const UBO_BYTES: u64 = 1792u64

@repr(C) @derive(Copy) pub struct HostFrame { pub bytes: [u8; 4096] }

@repr(C) @derive(Copy, Eq) pub struct EventRecord { pub kind: u16, pub mods: u16, pub a: i32, pub b: i32, pub c: u32 }

@repr(C) @derive(Copy, Eq) pub struct CmdHeader { pub opcode: u16, pub flags: u16, pub payload_len: u32 }

pub fn get_u16_le(b: [u8], at: u64) -> u16
pub fn get_u32_le(b: [u8], at: u64) -> u32
pub fn get_u64_le(b: [u8], at: u64) -> u64
pub fn get_i32_le(b: [u8], at: u64) -> i32
pub fn get_f32_le(b: [u8], at: u64) -> f32
pub fn get_f64_le(b: [u8], at: u64) -> f64
pub fn put_u16_le(mut b: [u8], at: u64, v: u16)
pub fn put_u32_le(mut b: [u8], at: u64, v: u32)
pub fn put_u64_le(mut b: [u8], at: u64, v: u64)
pub fn put_i32_le(mut b: [u8], at: u64, v: i32)
pub fn put_f32_le(mut b: [u8], at: u64, v: f32)
pub fn put_f64_le(mut b: [u8], at: u64, v: f64)

pub fn event_push(mut ring: [u8], ev: EventRecord) -> bool
pub fn event_pop(mut ring: [u8]) -> Option<EventRecord>
pub fn cmd_push(mut ring: [u8], opcode: u16, flags: u16, payload: [u8]) -> bool
pub fn cmd_pop_into(mut ring: [u8], mut payload_out: [u8]) -> Option<CmdHeader>
pub fn packet_push(mut half_ring: [u8], chan_hash: u64, sender: u32, payload: [u8]) -> bool
pub fn packet_pop_into(mut half_ring: [u8], mut out: [u8]) -> Option<(u64, u32, u32)>
```

```blood
// marrow/pack
namespace pack

pub const SECT_MOD_TABLE: u64 = 0u64
pub const SECT_TOPO_ORDER: u64 = 1u64
pub const SECT_HOOK_TABLES: u64 = 2u64
pub const SECT_CAP_BITMAP: u64 = 3u64
pub const SECT_ASSET_VFS: u64 = 4u64
pub const SECT_BIN_TABLES: u64 = 5u64
pub const SECT_CLASS_PATCHES: u64 = 6u64
pub const SECT_TEX_ATLAS: u64 = 7u64
pub const SECT_SHADER_CACHE: u64 = 8u64
pub const SECT_DATA_ARENA: u64 = 9u64

@derive(Copy, Eq) pub enum ClotError { BadMagic, BadVersion, Truncated, DigestMismatch, SectionOutOfBounds }

@derive(Copy, Eq) pub struct ModEntryView { pub id_off: u32, pub id_len: u16, pub side: u8, pub flags: u8, pub caps_mask: u64, pub hooks_mask: u64 }

pub struct ClotBuilder
pub fn ClotBuilder.new() -> ClotBuilder
pub fn ClotBuilder.add_mod(mut b: ClotBuilder, id: str, ver: str, side: u8, caps: u64, hooks: u64) -> u32
pub fn ClotBuilder.add_asset(mut b: ClotBuilder, ns_path: str, data: [u8])
pub fn ClotBuilder.add_class_patch(mut b: ClotBuilder, jvm_name: str, orig_xxh64: u64, patched: [u8])
pub fn ClotBuilder.add_tex_rgba8(mut b: ClotBuilder, name: str, w: u32, h: u32, rgba: [u8])
pub fn ClotBuilder.add_shader_blob(mut b: ClotBuilder, id: str, blob: [u8])
pub fn ClotBuilder.set_topo_order(mut b: ClotBuilder, order: [u16])
pub fn ClotBuilder.set_bin_tables(mut b: ClotBuilder, data: [u8])
pub fn ClotBuilder.finish(move b: ClotBuilder) -> Vec<u8>

pub fn verify_digest(raw: [u8]) -> Result<(), ClotError>
pub fn section_slice(raw: [u8], sect_idx: u64) -> [u8]
pub fn mod_count(raw: [u8]) -> u32
pub fn mod_entry(raw: [u8], idx: u32) -> ModEntryView
pub fn lookup_asset_hash(raw: [u8], path_xxh64: u64) -> Option<[u8]>
pub fn lookup_class_patch_hash(raw: [u8], name_xxh64: u64) -> Option<[u8]>
```

```blood
// marrow/manifest
namespace manifest

@derive(Copy, Eq) pub enum Side { Client, Server, Both }

pub struct DepSpec { pub id: str, pub req: str }

pub struct ModManifest {
    pub id: str
    pub name: str
    pub version: str
    pub side: Side
    pub mc: Vec<str>
    pub caps_mask: u64
    pub hooks_mask: u64
    pub deps: Vec<DepSpec>
}

@derive(Copy, Eq) pub enum ManifestError {
    Syntax { line: u32 }
    UnknownCap { line: u32 }
    MissingDep { mod_idx: u32 }
    Cycle { mod_idx: u32 }
    HostCapDenied { mod_idx: u32 }
}

pub fn parse_manifest(src: str) -> ModManifest fails { ManifestError }
pub fn solve_topo(mods: Vec<ModManifest>, allow_host_caps: bool) -> Vec<u32> fails { ManifestError }
pub fn encode_lockfile(mods: Vec<ModManifest>, order: [u32]) -> str
pub fn emit_fused_dispatch(mods: Vec<ModManifest>, order: [u32]) -> str
```

```blood
// marrow/math + marrow/image
namespace ichor

pub const PI: f32 = 3.14159265f32
pub const HALF_PI: f32 = 1.57079633f32
pub const TAU: f32 = 6.28318531f32
pub const INV_PI: f32 = 0.31830989f32

@derive(Copy) pub struct V2 { pub x: f32, pub y: f32 }
@derive(Copy) pub struct V3 { pub x: f32, pub y: f32, pub z: f32 }
@derive(Copy) pub struct V4 { pub x: f32, pub y: f32, pub z: f32, pub w: f32 }
@derive(Copy) pub struct M4 { pub m: [f32; 16] }
@derive(Copy) pub struct Frustum { pub planes: [V4; 6] }
pub struct RgbaImage { pub width: u32, pub height: u32, pub pixels: Vec<u8> }

pub fn clamp_f32(x: f32, lo: f32, hi: f32) -> f32
pub fn lerp(a: f32, b: f32, t: f32) -> f32
pub fn smoothstep(e0: f32, e1: f32, x: f32) -> f32
pub fn signum_f32(x: f32) -> f32
pub fn rem_euclid_f32(a: f32, b: f32) -> f32
pub fn m4_identity() -> M4
pub fn m4_mul(a: M4, b: M4) -> M4
pub fn m4_ortho(l: f32, r: f32, b: f32, t: f32, n: f32, f: f32) -> M4
pub fn m4_perspective(fov_y_rad: f32, aspect: f32, z_near: f32, z_far: f32) -> M4
pub fn m4_look_at(eye: V3, target: V3, up: V3) -> M4
pub fn m4_invert(a: M4) -> M4
pub fn frustum_from_vp(vp: M4) -> Frustum
pub fn frustum_test_aabb(fr: Frustum, min_p: V3, max_p: V3) -> bool
pub fn srgb_to_linear(c: f32) -> f32
pub fn linear_to_srgb(c: f32) -> f32
pub fn aces_filmic(rgb: V3) -> V3
pub fn decode_png_rgba8(png: [u8]) -> RgbaImage fails { std.Malformed }
pub fn encode_png_rgba8(w: u32, h: u32, rgba: [u8], flip_y: bool) -> Vec<u8>
```

```blood
// marrow/sim
namespace sim

@derive(Copy, Eq) pub enum MachineKind { Extractor, Smelter, Conduit, Tank }

pub struct MachineWorld {
    pub kind: Vec<u8>, pub energy: Vec<u32>, pub cap: Vec<u32>, pub progress: Vec<u16>, pub rate: Vec<u16>,
    pub in_item: Vec<u16>, pub in_qty: Vec<u16>, pub out_item: Vec<u16>, pub out_qty: Vec<u16>,
    pub x: Vec<i32>, pub y: Vec<i32>, pub z: Vec<i32>,
    pub edge_src: Vec<u32>, pub edge_dst: Vec<u32>, pub edge_rate: Vec<u16>,
}

pub fn MachineWorld.new(cap_nodes: u64) -> MachineWorld
pub fn MachineWorld.add_node(mut w: MachineWorld, kind: MachineKind, x: i32, y: i32, z: i32, rate: u16) -> u32
pub fn MachineWorld.connect(mut w: MachineWorld, src: u32, dst: u32, rate: u16)
pub fn MachineWorld.tick_step(mut w: MachineWorld, ticks: u32) -> u64

pub struct TrigramIndex
pub fn TrigramIndex.build(entries: [str]) -> TrigramIndex
pub fn search_trigrams(idx: TrigramIndex, query: str, mut out_ids: Vec<u32>)

pub fn value_noise_2d(seed: u64, x: f32, z: f32) -> f32
pub fn simplex_2d(seed: u64, x: f32, z: f32) -> f32
pub fn simplex_3d(seed: u64, x: f32, y: f32, z: f32) -> f32
pub fn fbm_2d(seed: u64, x: f32, z: f32, octaves: u32) -> f32
pub fn eval_height_biome(seed: u64, bx: i32, bz: i32) -> (i32, u16)
pub fn eval_ore_vein(seed: u64, bx: i32, by: i32, bz: i32) -> u16
```

### 4.2 Tier 1 Contracts (`marrow` Public SDK & `sinew` C11 Platform Shim)

#### 4.2.1 SDK v2 (`11` Services, `118` Opcodes)

Current capability-split SDK v2 lives in `packages/sdk/services_v2.blood` (with zero-JVM `SimHostV2` and `Bmod*Layer` proxies in `packages/sdk/bmod_layers.blood`). Across the `--cdylib` boundary, `packages/core/abi_vtable/lib.blood` (`MVT1` `MarrowServiceVtable`, `ABI_VTABLE_VERSION = 1`, `152 B`) dispatches **`118` opcodes** through fixed typed-buffer trampolines (`cef95c5`) so additive methods never shift vtable offsets:

| Service | Opcodes | Role & Notable Additions |
|---|---:|---|
| `Core` | `15` | Frame timing, pose, dimension, logging, config, state handle (`cfg_get_str`, `state_handle_get`, `state_handle_set`), `event_context`, `gui_screen_open`/`id`, and `camera_pose`. |
| `Input` | `6` | Keyboard, pointer, scroll, text input, and cursor grab. |
| `Assets` | `3` | Read-only pack asset reads. |
| `Net` | `4` | Framed channel messaging (C2S/S2C). |
| `Admin` | `4` | Privileged host commands and mod-slot lifecycle control. |
| `UiV2` | `32` | Immediate-mode 2D widgets and composition primitives (`5/5` ported mods on `UiV2`). |
| `GpuV2` | `11` | Viewport, camera/FOV, textures, beams, and instanced `Vertex32` mesh streaming (`GpuV2.mesh_upload_v32`, `GpuV2.mesh_unregister`). |
| `WorldRead` | `14` | Read-only world, storage, entity, player (`WorldRead.player_pos`, `WorldRead.player_dim`), and `PortBus` queries (`port_slot_get`, `port_query_neighbor`). |
| `WorldWrite` | `19` | Mutating world, storage, screen (`close_screen`), sound/particle, player (`WorldWrite.player_effect`), and `PortBus` operations (`port_register`, `port_unregister`, `port_insert`, `port_extract`, `port_transfer`, `port_sync_state`). |
| `Save` | `5` | Per-world opaque blob persistence. |
| `DataV2` | `5` | Read-only `.clot` data tables, tags, recipes, canonical hashes, and `read_clot_section` (`32 MiB` `MCNT`/`MRC2`/`MMDL`/`MLOC2`). |

- **`PortBus` (cross-mod transport):** Backed by `packages/engine/world_mirror` with unified `PORT_KIND_ITEM = 0`, `PORT_KIND_FLUID = 1`, `PORT_KIND_ENERGY = 2`, and `PORT_KIND_CHEMICAL = 3` slots and `CMD_PORT_MIRROR_SYNC` (`35`) for host-side container mirroring.

*(The Wave 1 10-service sketch below is kept for historical provenance; live mods target SDK v2 above.)* Every public item in `packages/sdk/` MUST carry crisp `///` doc comments for `site/scripts/gen_docs.ts`:

```blood
// marrow/sdk
namespace marrow

@derive(Copy, Eq) pub enum Side { Client, Server, Both }

@derive(Copy, Eq) pub enum UiRole { Window, Panel, Tab, Button, Slider, Toggle, Text, Input }

@derive(Copy) pub struct Rect { pub x: f32, pub y: f32, pub w: f32, pub h: f32 }

@derive(Copy, Eq) pub struct ModInfo { pub slot: u32, pub caps_mask: u64, pub hooks_mask: u64, pub traps: u32, pub enabled: bool, pub last_us: u32 }

pub service ModHost {
    fn mc_version() -> u32
    fn frame_index() -> u64
    fn dt_sec() -> f32
    fn mod_count() -> u32
    fn mod_info(slot: u32) -> ModInfo
    fn mod_id(slot: u32) -> str
    fn set_mod_enabled(slot: u32, on: bool)
    fn trigger_reload(slot: u32) -> bool
}

pub service Render {
    fn viewport() -> (i32, i32)
    fn camera_pos() -> (f64, f64, f64)
    fn camera_angles() -> (f32, f32, f32)
    fn world_time01() -> f32
    fn rain_strength() -> f32
    fn dimension() -> i32
    fn set_fov_scale(scale: f32)
    fn set_freecam(active: bool, x: f64, y: f64, z: f64, yaw: f32, pitch: f32)
}

pub service World {
    fn get_block(x: i32, y: i32, z: i32) -> u32
    fn set_block(x: i32, y: i32, z: i32, state_id: u32)
    fn player_pos() -> (f64, f64, f64)
    fn player_health() -> f32
    fn send_chat(msg: str)
}

pub service Input {
    fn key_down(key: u32) -> bool
    fn key_pressed(key: u32) -> bool
    fn mouse_pos() -> (f32, f32)
    fn mouse_down(btn: u32) -> bool
    fn scroll_delta() -> (f32, f32)
    fn set_cursor_grabbed(grabbed: bool)
}

pub service Hud {
    fn panel(id: str, title: str, rect: Rect) -> bool
    fn tab(id: str, label: str, active: bool, rect: Rect) -> bool
    fn button(id: str, label: str, rect: Rect) -> bool
    fn slider(id: str, label: str, val: f32, lo: f32, hi: f32, rect: Rect) -> f32
    fn toggle(id: str, label: str, on: bool, rect: Rect) -> bool
    fn text(id: str, content: str, x: f32, y: f32, color_rgba: u32)
    fn sparkline(id: str, samples: [f32], rect: Rect, color_rgba: u32)
}

pub service Net {
    fn send_c2s(chan_hash: u64, payload: [u8]) -> bool
    fn send_s2c(chan_hash: u64, target_player: u32, payload: [u8]) -> bool
    fn poll_msg(chan_hash: u64, mut out: [u8]) -> Option<(u32, u32)>
}

pub service Config {
    fn get_str(key: str, fallback: str) -> str
    fn get_f32(key: str, fallback: f32) -> f32
    fn get_bool(key: str, fallback: bool) -> bool
    fn set_str(key: str, val: str)
    fn set_f32(key: str, val: f32)
    fn set_bool(key: str, val: bool)
}

pub service Log {
    fn info(mod_id: str, msg: str)
    fn warn(mod_id: str, msg: str)
    fn error(mod_id: str, msg: str)
}

pub service Gen {
    fn seed() -> u64
    fn emit_column_height(cx: i32, cz: i32, lx: u32, lz: u32, height: i32, biome_id: u16)
    fn emit_ore(bx: i32, by: i32, bz: i32, block_id: u16)
}

pub service Machine {
    fn add_machine(kind: sim.MachineKind, x: i32, y: i32, z: i32, rate: u16) -> u32
    fn connect_machines(src: u32, dst: u32, rate: u16)
    fn step_network(ticks: u32) -> u64
    fn node_count() -> u32
    fn node_energy(id: u32) -> u32
}
```

- **Deterministic `SimHost` (`marrow/sdk/sim.blood`):** Implements all 10 services in pure memory (`SimWorld` wrapped in `std.sync.Shared<std.sync.Mutex<SimState>>`), allowing any Tier 4 mod to run `blood test` in `< 10 ms` without launching a JVM or OpenGL context.
- **`namespace sys` (`marrow/sys/`):** Compiler-verified `package.blood`:
  ```blood
  Package {
      name: "sinew"
      caps: []
      deps: [Dep { name: "plasma", caps: [] }]
      ffi: Ffi {
          symbols: ["msys_*", "Java_com_marrow_*"]
          common: Link {
              c_sources: ["c/gl_dispatch.c", "c/dynload.c", "c/mmap_file.c", "c/ipc_win_posix.c", "c/jni_bridge.c"]
          }
          windows: Link { libs: ["opengl32", "ws2_32"] }
          macos: Link { frameworks: ["OpenGL"] }
          linux: Link { libs: ["GL", "dl"] }
      }
  }
  ```
  - **Locked `pub shareable extern service SysC` surface:**
    - GL init & state firewall (`c/gl_dispatch.c`): `msys_gl_init(loader_fn: u64) -> i32`, `msys_gl_save_state()`, `msys_gl_restore_state()`, `msys_gl_vendor_info(mut out: [u8]) -> i32`, `msys_gl_compile_program(vsh: [u8], fsh: [u8], mut err_out: [u8]) -> u32`, `msys_gl_get_prog_binary(prog: u32, mut fmt_out: [u8], mut bin_out: [u8]) -> i64`, `msys_gl_load_prog_binary(fmt: u32, bin: [u8]) -> u32`, `msys_gl_delete_program(prog: u32)`, `msys_gl_use_program(prog: u32)`, `msys_gl_bind_ubo_block(prog: u32, name: [u8], binding: u32)`, `msys_gl_create_buffer(size: u64, usage: u32) -> u32`, `msys_gl_update_buffer(buf: u32, target: u32, off: u64, data: [u8])`, `msys_gl_bind_ubo_base(binding: u32, buf: u32, off: u64, size: u64)`, `msys_gl_create_tex2d(w: i32, h: i32, internal_fmt: u32, fmt: u32, ty: u32, filter: i32, wrap: i32) -> u32`, `msys_gl_upload_tex2d(tex: u32, w: i32, h: i32, fmt: u32, ty: u32, pixels: [u8])`, `msys_gl_bind_tex_unit(unit: u32, tex: u32)`, `msys_gl_create_fbo(color0: u32, color1: u32, color2: u32, depth: u32) -> u32`, `msys_gl_bind_fbo(fbo: u32, w: i32, h: i32)`, `msys_gl_blit_depth(src_fbo: u32, dst_fbo: u32, w: i32, h: i32)`, `msys_gl_draw_fullscreen(vao: u32)`, `msys_gl_create_ui_vao(vbo: u32) -> u32`, `msys_gl_draw_ui_instanced(vao: u32, vbo: u32, instances: [u8], count: i32)`, `msys_gl_read_pbo_rgba8(fbo: u32, x: i32, y: i32, w: i32, h: i32, mut out: [u8]) -> i32`, `msys_gl_timer_begin()`, `msys_gl_timer_end_ns() -> u64`.
    - State firewall guarantees inside `c/gl_dispatch.c`: saves/restores exact 2D texture IDs on units `0..12` (never `0`!), saves & unbinds `GL_SAMPLER_BINDING[0..12]` to `0` (for MC `26.1.2` `GlCommandEncoder`), saves/restores indexed `GL_UNIFORM_BUFFER_BINDING[0..7]`, `VAO` (`VAO 0` + `GL_ARRAY_BUFFER` + `GL_ALPHA_TEST` `0x0BC0` for `1.7.10`), `GL_FRAMEBUFFER_SRGB`, `GL_PIXEL_UNPACK_BUFFER` (`0`) + all 6 `GL_UNPACK_*` params (NVIDIA `nvoglv64.dll` guard), and checks `GL_NUM_PROGRAM_BINARY_FORMATS > 0` before calling `glGetProgramBinary` (macOS 4.1 Core guard).
    - Dynamic hot-reload (`c/dynload.c`): `msys_dyn_sweep_stale(shadow_dir: [u8])`, `msys_dyn_load_slot(slot: u32, dll_path: [u8], shadow_dir: [u8]) -> i32`, `msys_dyn_call(slot: u32, op: u64, a0: u64, a1: u64, mut trap_out: [u8]) -> i64`, `msys_dyn_retire_slot(slot: u32)`, `msys_dyn_retire_slot_ex(slot: u32, mut trap_out: [u8])`. **Never unloads a library (`BLD-001`).**
    - Memory map (`c/mmap_file.c`): `msys_mmap_open(slot: u32, path: [u8]) -> i64` (returns mapped byte length or `< 0`), `msys_mmap_addr(slot: u32) -> u64`, `msys_mmap_close(slot: u32)`, `msys_mem_copy(src_addr: u64, mut dst: [u8])`, `msys_mem_write(dst_addr: u64, src: [u8])`.
    - Non-blocking loopback IPC (`c/ipc_win_posix.c`): `msys_ipc_listen(requested_port: u32) -> i32` (returns bound port on `127.0.0.1`), `msys_ipc_poll_req(mut client_id_out: [u8], mut req_out: [u8]) -> i32`, `msys_ipc_send_resp(client_id: i32, resp: [u8]) -> i32`, `msys_ipc_close()`.
    - JNI forwarders (`c/jni_bridge.c`): 25-line `Java_com_marrow_bridge_MarrowNative_*` stubs forwarding directly to `marrow_*`.

### 4.3 Tier 2 Contracts (`aorta`, `tissue`, `triage`)

```blood
// marrow/gpu
namespace gpu

pub struct GpuPipeline
pub struct TransitionState {
    pub active: bool
    pub elapsed: f32
    pub duration: f32
    pub mode: u32
    pub from_pack: u32
    pub to_pack: u32
}

pub fn init_gpu(gl_loader: u64, cache_dir: str) -> GpuPipeline needs { sys.SysC }
pub fn load_or_compile_program(mut gpu: GpuPipeline, cache_key_tag: str, vsh: str, fsh: str) -> u32 needs { sys.SysC, std.sys.Fs }
pub fn ensure_targets(mut gpu: GpuPipeline, w: i32, h: i32, main_fbo: u32, main_color: u32, main_depth: u32, depth_is_rbo: bool) needs { sys.SysC }
pub fn upload_blood_ubo(mut gpu: GpuPipeline, ubo_bytes: [u8]) needs { sys.SysC }
pub fn run_tier_a_composite(mut gpu: GpuPipeline, composite_prog: u32, bloom_down_prog: u32, bloom_up_prog: u32, final_prog: u32) -> u64 needs { sys.SysC }
pub fn step_transition(mut tr: TransitionState, target_pack: u32, dt_sec: f32, duration_sec: f32, mode: u32) -> f32
pub fn capture_png(mut gpu: GpuPipeline, stage_fbo: u32, rx: i32, ry: i32, rw: i32, rh: i32) -> Vec<u8> needs { sys.SysC }
```

```blood
// marrow/ui
namespace ui

pub const COLOR_CANVAS: u32 = 0x161616FFu32
pub const COLOR_SURF1: u32 = 0x242424FFu32
pub const COLOR_SURF2: u32 = 0x2E2E2EFFu32
pub const COLOR_BORDER: u32 = 0x3A3A3AFFu32
pub const COLOR_TEXT: u32 = 0xFAFAFAFFu32
pub const COLOR_TEXT_SEC: u32 = 0xAEAEAEFFu32
pub const COLOR_TEXT_MUTED: u32 = 0x808080FFu32
pub const COLOR_CRIMSON: u32 = 0xDC1F3AFFu32
pub const COLOR_INDIGO: u32 = 0x3B5CF6FFu32
pub const COLOR_HEALTHY: u32 = 0x6BD586FFu32
pub const COLOR_WARN: u32 = 0xF2CF76FFu32
pub const COLOR_TRAP: u32 = 0xF17471FFu32

@repr(C) @derive(Copy)
pub struct UiInstance {
    pub x: f32, pub y: f32, pub w: f32, pub h: f32,
    pub u0: u16, pub v0: u16, pub u1: u16, pub v1: u16,
    pub rgba: u32, pub radius_px: u8, pub border_px: u8, pub clip_idx: u8, pub flags: u8,
}

pub struct UiNode {
    pub id: str, pub role: marrow.UiRole, pub owner_mod: str, pub label: str,
    pub value: f32, pub checked: bool, pub enabled: bool, pub focused: bool, pub visible: bool, pub bounds: marrow.Rect,
}

pub struct UiContext
pub fn UiContext.new() -> UiContext
pub fn begin_frame(mut ui: UiContext, w: i32, h: i32, gui_scale: f32, mx: f32, my: f32, mdown: bool, scroll_y: f32)
pub fn set_owner_mod(mut ui: UiContext, mod_id: str)
pub fn panel(mut ui: UiContext, id: str, title: str, rect: marrow.Rect) -> bool
pub fn tab(mut ui: UiContext, id: str, label: str, active: bool, rect: marrow.Rect) -> bool
pub fn button(mut ui: UiContext, id: str, label: str, rect: marrow.Rect) -> bool
pub fn slider(mut ui: UiContext, id: str, label: str, val: f32, lo: f32, hi: f32, rect: marrow.Rect) -> f32
pub fn toggle(mut ui: UiContext, id: str, label: str, on: bool, rect: marrow.Rect) -> bool
pub fn text(mut ui: UiContext, id: str, content: str, x: f32, y: f32, rgba: u32)
pub fn input(mut ui: UiContext, id: str, val: str, rect: marrow.Rect) -> str
pub fn sparkline(mut ui: UiContext, id: str, samples: [f32], rect: marrow.Rect, rgba: u32)
pub fn flush_gpu(mut ui: UiContext) needs { sys.SysC }
pub fn encode_tree_json(ui: UiContext) -> str
```

- **Literal Minecraft Font Policy (Zero Embedded Fallback Fonts):**
  - `HostCoreRuntime.streamMinecraftFonts` (`10e661f`) streams Minecraft's active `ascii.png`, `nonlatin_european.png`, and `default.json` (plus `ui.mc_jar_path`) into the native runtime via `setConfig`, deduplicated by `Xxh64` (`MAX_FONT_PNG_BYTES = 2 MiB`, `MAX_FONT_JSON_BYTES = 512 KiB`). It reads from the active Minecraft `ResourceManager` first so user resource packs override vanilla glyphs, then falls back to the Minecraft classloader and running client JAR. Valid `398`-byte vanilla `1.20+` reference-only `default.json` descriptors are accepted while keeping `ascii.png` active (`a3ba086`).
  - **No fake bitmap fonts:** The legacy embedded `GLYPHS[117]` table and `2,707` LOC of non-Minecraft font code were deleted (`9fd1ef2`, `df84783`). Until real `ascii.png` (or paged Unicode `default.json` via `packages/engine/font` and `UiFontBridge`) loads, the `128x64` `GL_NEAREST` RGBA8 atlas (`packages/engine/ui/font.blood`) remains strictly all-zero transparent and legacy text emits blank slot-0 UVs so a fallback font can never render on screen.
- **Item Icon Atlas & Empty `HOOK_HUD_2D` Fast Path (`a3c48d3`):** `ui.ITEM_ATLAS_SLOTS` holds `4096` slots backed by a lazy 64-word `Vec<u64>` bitset (layer `0` keeps slots `0..256` alongside GUI sprite shelves; slots `256..4095` span lazily allocated `2048x2048` `GL_TEXTURE_2D_ARRAY` layers `1..=4`, with `ui_preload_icon_limit()` unlocked to `2048`). When `ui.has_pending_draws` and `ui.has_pending_gpu_work` are false, empty `HOOK_HUD_2D` frames skip `save_state`, `bind_fbo(0)`, `flush_gpu_gl`, and `restore_state` (`0` GL calls) while still clearing `ctx.nodes` for `GET /tree` and consuming agent mouse edges. Commit `49673fc` indexes `assets/<ns>/models/marrow_fallback/<rel>.json` ahead of canonical models (resolving the 10 missing Mekanism icons, taking modded item icon coverage to `1,082/1,083` and JEI page 2 from `175/176` to `176/176`), aliases direct `minecraft:item/` or `minecraft:block/` texture references to loaded vanilla icon slots, invalidates evicted slot aliases eagerly via `slot_gen`/`eviction_gen`, and defers owned-to-array atlas migration while `FLAG_ITEM_TEX` draws are queued.

```blood
// marrow/agent
namespace agent

@derive(Copy, Eq) pub enum ClockMode { Wall, Step }

pub struct AgentServer
pub fn start_server(game_dir: str, mc_ver: str, port_hint: u32) -> AgentServer needs { sys.SysC, std.sys.Fs, std.sys.Random, std.sys.Clock }
pub fn record_log(mut srv: AgentServer, level: u8, mod_id: str, msg: str, trap_msg: str)
pub fn record_mod_trap(mut srv: AgentServer, slot: u32, frame_idx: u64, mod_id: str, trap_msg: str) -> bool
pub fn poll_once(mut srv: AgentServer, mut frame: wire.HostFrame, ui: ui.UiContext, mut gpu: gpu.GpuPipeline) -> u32 needs { sys.SysC, std.sys.Clock }
```

- **`triage` 7 Canonical Endpoints & Security Rules:**
  - Writes `<gameDir>/.marrow/control.json` (`0600` on POSIX) with a 256-bit CSPRNG `token` and bound `port`. Every request requires `Authorization: Bearer <token>`, `Host: 127.0.0.1:<port>`, and **zero** `Origin` / `Sec-Fetch-Site` headers (`403` otherwise).
  - `GET /state`, `GET /tree`, `POST /act` (virtual cursor/input isolation - never warps OS cursor), `GET /screenshot?stage=final|world|ui&region=x,y,w,h` (`image/png`), `POST /wait`, `GET /bench` (emits `frame_min_us` and `frame_max_us` alongside `frame_p50_us`/`frame_p95_us`/`frame_p99_us`, `f4a6ffb`), `GET /logs?since=<seq>`.
  - Quarantines any mod trapping **3 times within 60 frames** (`enabled = false`, `quarantined_count += 1`) without crashing Minecraft.

---

## 5. Tier 7 Loader Runtime (`runtime`), CLI (`cli`) & Unified Java Host (`host-core`)

### 5.1 `runtime` (formerly `valve`: `marrow.dll` / `libmarrow.dylib` / `libmarrow.so`)
- Exports the exact 10 `marrow_*` C ABI functions.
- Mounts `pack.clot` via `msys_mmap_open(0, clot_path)`, loads `<gameDir>/config/marrow.bcfg`, initializes `gpu.GpuPipeline` and `ui.UiContext` lazily on the first GL-thread hook (`HOOK_FRAME_BEGIN` / `HOOK_WORLD_POST`), runs the shader host and the 256-slot pack module table (`BmodLoader`), wraps every per-mod step in trap inspection (`blood_cdylib_last_trap` / `msys_dyn_call`), and drains `agent.poll_once` once per frame when `HOST_AGENT` is active.
- Server event decoding (`rt_decode_server_event`, `9014b95`) resolves `ev.block_hash` (`ctx.block_hash`) for `EV_BLOCK_PLACE`, `EV_BLOCK_BREAK`, `EV_BLOCK_INTERACT`, and `EV_NEIGHBOR_CHANGED` from `b.sim.canonical_hashes` and a cached merged `def_id -> id_hash` table (`HostBridge.block_hash_by_def_id`, keeping `def_id == 0` mapped to `0`). The same commit gates `HF_GBUFFER_FBO`, `HF_SHADOW_FBO`, and `HF_DEPTHTEX1` publication on `gbuffers_enabled && gbuffer_ready`, validates `rtw_drop_item` keys/coordinates and despawned `player_teleport`, wraps `raw_packet_pop_channel` past implicit `< 16`-byte tail gaps, and rejects cyclic `default.json` font references.

### 5.2 `cli` (`marrow.exe` / `marrow`)

Single native Blood binary (`cli/`, `registered_cli_subcommands()` in `cli/main.blood`) exposing **`41` registered subcommands** (`566241a` added `mvmap`). `BLK-006` is closed (`cd0b28e`): all `6` legacy `tests/` scripts (`bench_ab.ts`, `run_all.ps1`, `mod_parity.ts`, `capture_site.ts`, `mc_driver.ts`, and `run.ts`) are ported into the CLI (`bench-ab`, `bench-all`, `mod-parity`, `capture-site`, `mc-driver`, and `test-tiers`) and deleted, leaving `0` remaining non-Blood scripts outside `site/` and `host/`. Global flags: `-V`, `--version`, `-h`, `--help`.

| Command | Synopsis & Purpose |
|---|---|
| `new` | `new <mod-id> [--dir <p>] [--ui\|--gpu\|--world]` - scaffold a starter Blood mod. |
| `check` | `check [workspace-root] [--blood] [--strict-wiring] [--json]` - verify strict `Tier(dep) < Tier(pkg)` DAG (`Tier 0..7`), mod acyclicity, and wiring rules. |
| `test` | `test [mod-dir] [--sdk <d>] [--db <d>] [args...]` - run `blood test` with an isolated `--db` (auto-stages SDK). |
| `prop` | `prop [--seed <N\|0xHEX>] [--cases <N>] [--json]` - run deterministic SplitMix64 property-based test suites (`pack`, `manifest`, `image`, `video`, `launcher`, `zip`; defaults: seed `0x6D6172726F77`, `100` cases/suite). |
| `abi-gen` | `abi-gen [--out-blood <p>] [--out-java <p>] [--out-manifest <p>] [--check]` - emit or verify generated Blood/Java ABI files (locks `ABI_SCHEMA_HASH = 0xDDF946659267068C`). |
| `build-host` | `build-host [--out-dir <path>]` - build standalone Java host JARs. |
| `build` | `build <mod-dir> [--dev\|--release] [-o <out>] [--sdk <d>]` - compile a mod, or a folder of mods, into the `.bmod` library that `fuse --compile` packs. |
| `fuse` | `fuse [--compile] <dir> -o <out.clot> [--mc <V>] [--assets-from <dir>]... [--merge-clot <path>]... [--no-vessel-patches] [--release\|--dev] [opts]` - pack or compile manifests, `MCPT1` patches, upstream JAR assets, and merged `.clot` images for one Minecraft version (`--mc`, else the newest one every mod lists in `mc:`, always printed; `--compile` defaults to `--release`; use `--dev` or `--opt=0` to opt out; `--no-vessel-patches` emits an empty 24-byte `MCPT1` table with `0` patches and reports `vessel_patches_embedded` in `--json`; `e4a3252`, `64f69f5`, `5278475`). |
| `inspect` | `inspect <file.clot> [--json]` - `mmap`, verify BLAKE3-256, and print the Minecraft version (from the `MMAP` symbol table), mods, and all 16 sections (`0..15`). |
| `mvmap` | `mvmap dump --mc <1.7.10\|1.21.1\|26.1.2\|all> (-o <path> \| --out-dir <dir>) [--json]` / `mvmap verify <path> [--json]` - dump or verify built-in `MVMAP` v1 mapping tables (`566241a`). |
| `import-assets` | `import-assets (<mod-dir> \| --policy <import.bcfg>) <archive.zip> -o <out.clot> [--extra-jar <path>]... [--inspect] [--json]` - import upstream assets under the rules in the mod's own `import.bcfg` (ZIP firewall, permissive license allow list, additive `lang`/`tags`/`data_maps` merge, DEFLATE-compressed atlas pages, `THIRD_PARTY_LICENSES.md`). |
| `dev` | `dev <mod-dir> [--game-dir <d>] [--sdk <d>] [--slot <n>]` - watch, rebuild, and hot-reload via `/act`. The slot is looked up by mod id in `GET /bench` unless `--slot` is given. |
| `install` | `install --prism <1.7.10\|1.21.1\|26.1.2\|dir> [--mc <V>] [--create] [--create-flatworld] [--build-pack <mods_dir>] [--assets-from <dir>]... [--merge-clot <path>]... [--shaderpacks <dir>] [--patch-jvm-args] [opts]` - write a single-`-javaagent:` PrismLauncher patch across all 3 MC versions with default `-Xss8m` (`PRISM_DEFAULT_STACK_ARG`), optionally creating an instance/flatworld or fusing a pack in one command (`20a8256`). |
| `drive` | `drive <state\|tree\|act\|wait\|shot\|bench\|logs>` - control a running `--agent` instance. |
| `mcp` | `mcp [--game-dir <dir>]` - JSON-RPC 2.0 stdio MCP server (`7` tools). |
| `skill` | `skill` - print self-contained `SKILL.md` for agents. |
| `bench` | `bench [--mods 200] [--nodes 10000] [--json]` - run native fuse, `mmap`, SoA factory, and trigram benchmark. |
| `bench-ab` | `bench-ab [--run\|--dry-run\|--list-arms\|--check-idle\|--summarize\|--init-receipt] [opts]` - run 3-machine A/B performance parity suite (`69ac428`, `a784c37`). |
| `bench-all` | `bench-all [--dry-run] [--out-dir <d>] [opts]` - run full cross-platform benchmark harness and validate `tests/bench/receipts/` (`fb83382`, `a784c37`). |
| `audit-legacy` | `audit-legacy <mods-dir> [--json]` - pure-Blood ZIP Central Directory JAR audit. |
| `audit-mods` | `audit-mods --dir <label>=<path> [--dir ...] [--out <file>] [--json]` - pure-Blood read-only mod JAR directory audit for loaders, mixins, and JiJ. |
| `diff-png` | `diff-png <a> <b> [--crop x,y,w,h] [--diff-out <p>] [--max-mae <f>] [--json]` - compare PNGs (MAE %, RMSE, 5x crimson diff). |
| `parity` | `parity [--cases <p>] [--mod <m>] [--strict]` - validate executable parity cases and diff PNGs. |
| `mod-parity` | `mod-parity --list\|--compare\|--check-missing\|--prepare-capture\|--compare-pack\|--self-test` - compare mod parity frames against golden refs (`0f38eef`, `a784c37`). |
| `snapshot` | `snapshot --actual <d> --golden <d> [--update]` - compare or update golden PNG snapshots. |
| `sdk` | `sdk <install\|path> [--dest <d>] [--from <d>]` - install or locate the Marrow SDK. |
| `docs` | `docs [--root <d>] [--symbol <s>] [--verify] [--json]` - extract `///` API docs or verify documented Blood snippets. |
| `arena-init` | `arena-init --version <1.7.10\|1.21.1\|26.1.2> --game-dir <dir> [--seed <N\|0xHEX>] [--name <world>] [--day-time <T>] [--write-options] [--json]` - create a deterministic superflat arena world (default seed `0x6D6172726F77`, default `marrow_arena`, silent `options.txt`). |
| `launch-plan` | `launch-plan --version <1.7.10\|1.21.1\|26.1.2> --game-dir <dir> [--prism-root <dir>] [--audio null\|wave] [--out-wav <path>] [--write-options] [--json]` - resolve PrismLauncher, LWJGL, and silent audio launch plan. |
| `capture-docs` | `capture-docs [--list] [--slug <name>] [--id <name>] [--requires <tier>] [--plan <path>] [--out <dir>] [--game-dir <dir>] [--encode-webp] [--audio <path.wav>] [--keep-raw] [--json]` - capture docs `DemoStage` media and encode for web. |
| `capture-site` | `capture-site [--all\|--only <ids>\|--list\|--verify-plan\|--dry-run\|--self-test]` - capture and encode site media plan assets from `tests/e2e/site_media_plan.json` (`0f38eef`, `a784c37`). |
| `encode-web` | `encode-web <in.png\|in.mp4\|in.mvid> -o <out.webp\|out.webm> [--audio <path.wav>] [--frame <idx>] [--json]` - encode stills/clips with Pareto WebP (`q=88`, level `6`) and VP9 (`crf=28`, optional Opus `96k` audio). |
| `gen-pack` | `gen-pack --count <N> -o <dir> [--seed <N>]` - generate a deterministic 4-layer acyclic pack (default seed `0x6D6172726F77`). |
| `gen-200-mods` | `gen-200-mods --out <dir> [--count 200] [opts]` - generate a heterogeneous 4-layer benchmark pack (`59ff97b`). |
| `extract-baselines` | `extract-baselines [--out <d>] [--prism <d>] [--root <d>] [--dll <path>] [--agent-jar <path>] [--bridge-jar <path>] [--preserve-marrow]` - extract read-only benchmark baseline receipts (`--dll`, `--agent-jar`, and `--bridge-jar` override `bundle_sizes.json` artifact paths for staged builds; `2636896`, `5278475`). |
| `e2e` | `e2e [--scenario <f>] [--dir <d>] [--validate\|--dry-run] [--json]` - run pure-Blood live E2E scenario specs (`2636896`). |
| `record` | `record --scenario <f> --out <v.webm> [--fps <N>] [--crf <N>] [--contact-sheet] [--json]` - record headless VP9 WebM gameplay video (`bc64a6a`). |
| `mc-driver` | `mc-driver [--mc <V>] [--versions <list>] [--scenario <f>] [--audio-wav <p>] [opts]` - launch and drive headless vanilla Minecraft against `packages/agent/agent` (`ff548a7`, `a784c37`). |
| `test-tiers` | `test-tiers [--tier <0\|1\|2\|3\|all>] [opts]` - run multi-tier verification suite and emit `tests/e2e/report.json` (`ff548a7`, `a784c37`). |
| `doctor` | `doctor [--game-dir <dir>] [--json]` - check `blood`, `java`, artifacts, and agent health. |
| `tree` | `tree [mods-dir] [--json]` - print resolved mod dependency tree. |

### 5.3 Unified Multi-Release Java Host (`host-core`, Zero ASM JAR, Zero Mixin, No LOC Cap)
Built from `host/src/` via `host/src/build-core.ps1` / `host/src/build-core.sh` (with `-Werror` and no source LOC cap). Legacy `host/agent`, `host/agent17`, `host/bridge`, `host/test`, and `host/build.{ps1,sh}` were retired and deleted in `8cb914b` (`-14,146 LOC`, `BLK-023`); only `host/src/` and `host/probe/` remain:

1. **`marrow-bridge-core.jar` (`--release 8`, `java.base` only):** Appended to the bootstrap classloader search via `inst.appendToBootstrapClassLoaderSearch`. Exposes `com.marrow.bridge.MarrowBridge` (fast inline `(activeHooksMask & hookBit) == 0L` skip, plus `MarrowBridge.Bridge26` with **`54` delegate methods** for Minecraft `26.1.2` hooks, `e2bbdd3`, `10e661f`), `com.marrow.bridge.MarrowNative` JNI declarations, and `com.marrow.bridge.VesselRuntime`.
2. **`marrow-agent-core.jar` (`Multi-Release: true`):** Ships a `--release 8` base (JRE 8 JNI backend `JniNativeBackend` with `0` JDK 25 `sun.misc.Unsafe` warnings via `VarHandle`/bulk `ByteBuffer`/`MemorySegment.ofBuffer()` in `a0f372f`, pure Java 8 `ClassFilePatcherV2`, `McptLowerer`, `SymbolTable`, `TransformCache`, `McComponentSerializers` for `"MCP1"`, `ProxyBlockFactory`/`ProxyItemFactory` with `applyClientRenderLayer` in `3d694ea`, `CreativeTabBridge`, `VanillaJeiTransferBridge` `dec5d9b`, `HostWorldActions` `6002abd`, `VirtualPackV2`, `ChunkIngestBridge`, `DualSpscRing`, `ShaderGbufferBridge`) plus a `META-INF/versions/25` JDK 25 FFM overlay (`FfmNativeBackend` binding `marrow.dll`/`.dylib`/`.so` in `Arena.global()` with `Linker.Option.critical(false)` strictly on `marrow_abi_version`, a shared `AllMemory.SEGMENT`, zero-alloc 8 KiB 7-bit ASCII scratch, and idempotent shutdown in `7b8c36a`).
   - **Startup ABI lock:** `HostCoreRuntime` checks `HostAbi.ABI_SCHEMA_HASH` (`0xDDF946659267068C`) against the native library via `QUERY_ABI_SCHEMA_HASH = 13`.
   - **Mapping-neutral AOT patching & warm boot:** Reads `2,990` `javap`-verified `MVMAP` entries (`650` `1.7.10` + `1,123` `1.21.1` + `1,217` `26.1.2`, `412,510 B`, `packages/core/mappings`, `0` JAR errors, `4a361d74`) and lowers all `34` `MCPT1` targets (`7,670 B`, `25` client / `11` server active on `1.21.1` and `26.1.2`, `0` on `1.7.10`, `20/20` owner classes verified with `0` `VerifyError`s via JDK 25 `ClassFile.of().verify`, `c4f3765`; `packages/core/patch`, key `marrow/mcpt1`, `8/8` `PatchKind`, `0` deferred; `c9e8044` added branchless `HEAD_FILTER_INT_ARG0` / `HEAD_FILTER_INT_ARG1_FROM_01` prologue hooks and ungated `26.1.2` `StateHolder.initializeNeighbors` from `0x003D` to `0x0031`; `marrow fuse --no-vessel-patches` emits an empty 24-byte table with `0` patches, `5278475`), caching transformed `.class` bytes under `<gameDir>/.marrow/class-cache/` so warm boots skip rewriting.
   - **`CreativeTabBridge`:** Populates registered mod items into Minecraft creative tabs across all `3` Minecraft versions (`d6fda63`, wired in `b2acd05`).
   - **`PackRepository` `VirtualPackV2` hook:** `Mc21PatchPlan` (`1.21.1`) and `Mc26PatchPlan` (`26.1.2`) wrap `PackRepository.<init>(RepositorySource...)` via bootstrap `MarrowBridge.wrapPackSources` (`10e661f`) so `VirtualPackV2` serves both client resources and server datapacks (`1.7.10` mounts `VirtualPackV2` via `HostCoreAgent` / `MinecraftAdapter17`), with a vanilla `SERVER_DATA` compatibility guard deferring `43` Mekanism custom-codec worldgen + `6` `neoforge` entries to unblock Safe Mode (`9c644d7`). Imported tag JSON also rewrites bare non-`minecraft:` entries to `{"id":"...","required":false}` (`b18ce05`), clearing the `26.1.2` `enderio:painted_sand` Safe Mode error. Commit `e0a219b` added `1.7.10` legacy clot/classpath texture fallback with source-isolated `.png.mcmeta` (resolving all `26/26` remaining lookups after `all17-v3` dropped missing textures `666 -> 26`; live `1.7.10` verification in `all17-v4` at `34b5018` confirmed `0` live `FileNotFoundException`, `0` `WARN` entries, `0` `ERROR` entries, and `25` total log lines), `SERVER_DATA` deferral for loader-prefixed, custom-serializer, version-incompatible, and unregistered non-`minecraft:` recipe/advancement/loot entries, and `26.1.2` model post-pass and prefilter fixes. After the `825`-block Ender IO expansion, `a1d67353` resolved all `34/34` newly added `1.7.10` block fallback textures (`painted_*`, `silent_*_pressure_plate`, `resetting_lever_*`) data-driven in `VirtualPackV2` and filtered the `5` missing `.ogg` `sounds.json` entries (verified `34/34 ok` against `all17-v6-1.7.10.clot`; live `all18-v7` re-verification running alongside `8fb31cc9` deferring `DefaultAttributes` bootstrap).
   - **`ShaderGbufferBridge` & `ShaderShadowPassDriver`:** Pure-Java-8 OptiFine/Iris bridge (`23` `STAGE_*` IDs: `STAGE_NONE`, `5` `shadow*`, `17` `gbuffers_*`; `45/45` `STD_OFF_*` offsets; `992 B` `MSFU` uniform packing; texel-snapped orthographic shadow matrices; pre-translucent `depthtex0 -> depthtex1` snapshot) and shadow driver (`125c25a`, `515/515`) wired into `MarrowBridge`, `HostCoreRuntime`, and `Mc17`/`Mc21`/`Mc26` patch plans. Paired with `QUERY_SHADER_STATE = 14` (`124 B` LE) and `HF_DEPTHTEX1_FBO = 0x3CC` (`7e27896`), `QUERY_SHADER_STAGE_FBOS = 15` (`108 B` LE), `shader.msfu_hex` (`c4a194f`), `gpu.parse_msfu_uniforms`, `pr_apply_msfu_bytes` (`5e80c8c`), `9ca2d9a` (`4/6` G-buffer wiring fixes: `PR_FLAG_*` bit alignment, sealed `bs_export_shader_state_wire`, `host_gbuffers_bound` gating + `on_world_shadow`/`on_world_gbuffer`, and live `POST /config bloodstream.gbuffers_enabled` toggle, `71/71`), `ebbf601` (flag gating, GL interceptors, shadow draw windows, and mid-frame disable unwind), and `a3ba086` (`GlDispatch` MDI/copy/`create_terrain_vertex20_vao` plus runtime `gbuffers_enabled && gbuffer_ready` gating; see `BLK-027`). Commit `68a7f93` wired live GL interceptors (volatile `gbufferInterceptActive` gate with fast-path `onGlUseProgram` and `onGlBindFramebuffer` trampolines plus `1.21.1` `HEAD_FILTER_INT_ARG0` / `HEAD_FILTER_INT_ARG1_FROM_01` hooks on uncached `GlStateManager`; `26.1.2` deferred due to cached state), `shouldSkipVanillaClouds()Z` `HEAD_VETO` hooks across `1.7.10`, `1.21.1`, and `26.1.2`, `1.21.1` `ModelManager.reload` -> `MarrowBridge.onModelReloadBegin()`, and edge-triggered synthetic `F1` (`GLFW_KEY_F1`) forwarding across all 3 adapters. Commit `9be8195` sets `u.far` (plus `u.fog_end` and `u.fog_start`) from `HF_RENDER_DISTANCE` (`0x1F8`) when finite and in `(max(0, u.near), 4096]`, sanitizes each 64-byte raw UBO `mat4` coherently as a whole unit, and saves/restores `glBlendEquation` while forcing `GL_FUNC_ADD` in `msys_gl_draw_fullscreen_blended`. Follow-ups for `v11` landed pre-water deferred + `depthtex1` copy (`057bfc8`/`6a56c03`), shadow-space `Matrix4f` reuse (`0ffc181`), and `oldLighting`/`separateAo` flag encode/decode (`1f9aa007`/`cfc5057a`).
   - **Verification:** **`41/41`** registered `build-core` suites pass (41 on JDK 25 default FFM, 3 repeated with forced `-Dmarrow.backend=jni`, 41 on JRE 8 when available; `0` warnings, `0` JDK 25 `sun.misc.Unsafe` warnings, `0` unregistered `*Test.java`; `cfc5057a`, registering `NativeShaderBridgeTest` `315` checks alongside `ProxyEntityFactoryTest` `183/183`, `VesselLightSimTest` `260/260`, `VesselServerAccelTest` `583/583`, `VesselPerfBenchTest` `205/205`, `VesselHudCacheBridgeTest`, `VesselSimIoBridgeTest`, `VesselMmdl2ExporterTest`, `VesselChunkRenderDriverTest` `040ac3f`, `VesselCullBridgeTest`, `VesselSuiteTest`, `VanillaJeiTransferBridgeTest`, `CreativeTabBridgeTest`, `HostCoreRuntimeTest`, `ShaderGbufferBridgeTest`, `ShaderShadowPassDriverTest`, `VesselPatchHooksTest`, `VesselConfigBridgeTest`, `VesselChunkIoTest`, `VesselStartupAccelTest`, `HostWorldActionsTest`, `CrossLangWireTest --require-real` `952/952` with Contract 8 `MMD2` parity, and the JDK 25 `v50` inference guard in `MinecraftAdapter17Test`).
3. **Version Adapters (Standalone Vanilla Only):**

| Adapter | Target Runtime | Wiring & Status |
|---|---|---|
| **`MinecraftAdapter26`** (`host-core`) | Unmodified vanilla MC `26.1.2` (Mojmap), JDK 25, GL 3.3 Core | `54` hooks via `Bridge26` (`54` delegates, `e2bbdd3`) across `18/18` verified classes (`0` `VerifyError`s, `899/899`, `157d4ee`), FFM backend via `META-INF/versions/25`, `PackRepository` `VirtualPackV2` hook, `CreativeTabBridge`, and proxy/component bridges. |
| **`MinecraftAdapter21`** (`host-core`) | Unmodified vanilla MC `1.21.1`, JDK 25, GL 3.3 Core | `41` hooks across `22/22` verified classes (`0` `VerifyError`s, `377/377`, `63378a4`), `MVMAP`-resolved obfuscated names, FFM backend, `PackRepository` `VirtualPackV2` hook, and `CreativeTabBridge`. Zero NeoForge/Fabric/Sodium shims. |
| **`MinecraftAdapter17`** (`host-core`) | Unmodified vanilla MC `1.7.10`, JRE 8 (major `52` / target major `50`), LWJGL 2 | Replaced retired `host/agent17` (`8cb914b`). `16/16` framed + frameless major=`50` classes verified, `650` `javap`-verified `1.7.10` `MVMAP` entries (`128/188/334`, `70,626 B`, out of `2,990` total [`412,510 B`], `0` JAR errors, `4a361d74`; up from `613` in `d744647`). Uses `JniNativeBackend` (`15` `@export` JNI shims in `packages/runtime/jni_exports.blood` forwarding to `packages/engine/sys/c/jni_bridge.c`) over compatibility-profile OpenGL, plus `CreativeTabBridge`. `10/10` cold-start `200 OK` PNG captures (`fboEnable:true`, `0` traps, exit `0` in `6.16 s`), `all17` load (`0` `VerifyError` / `0` traps), and missing-texture `FileNotFoundException` count dropped `666 -> 26` in `all17-v3`, `e0a219b` resolved all `26/26` `VirtualPackV2` lookups, and live `1.7.10` verification (`all17-v4` at `34b5018`) confirmed `0` live `FileNotFoundException`, `0` `WARN` entries, `0` `ERROR` entries, and `25` total log lines; see `site/docs/specs/HOST_1_7_10_STANDALONE.md` and `BLK-009`. |
| **`HOST_SERVER` mode** (`host-core`) | Dedicated unmodified vanilla server | Zero-GL mode wiring `HOOK_INIT`, `HOOK_SERVER_TICK`, `HOOK_PLAYER_JOIN`, `HOOK_PLAYER_LEAVE`, and `marrow:raw` networking (`HOOK_NET_C2S`/`S2C`). |

---

## 6. Tier 6 Mods, Examples, Public Website (`site/`) & Verified Receipts

### 6.1 Mods (`mods/*`) and Examples (`examples/*`)

**`mods/*` (`2` packages: the first-party flagship shader mod and the LaserIO port) and the ports with their own repository:**

1. **`mods/bloodstream` (`side: .Client`, `caps: [.Render, .WorldRead, .Input, .Hud]`):** First-party flagship shader mod targeting standalone vanilla `1.7.10` (world-join parity tracked under `BLK-009`), `1.21.1`, and `26.1.2`. Defaults to `Off` (`0`) with `30` built-in post-process grading presets (no built-in shadow-map pass), 6-level Karis Kawase bloom, hairline sweeps, and the `B` drawer, plus a clean-room OptiFine/Iris `.zip` shaderpack runner (`packages/core/glsl` + `PassGraphRuntime`, `shaderpack.txt` options, `Off` quarantine; `probe` dependency dropped in `e7092bd`; `5e80c8c` (`194/194`) fixed the `-2` slug recompile loop, hit `0/0/0` per-frame `QueryUniformLoc`/`Uniform1f`/`Uniform1i`, cut mipmaps by `67-75%`, wired `uniform_2iv` `eyeBrightness`, and added `colortex1` seeding).
2. **[`MarrowMC/mekanism`](https://github.com/MarrowMC/mekanism) (`side: .Both`, `caps: [.Machine, .Hud, .Net]`):** Unofficial Marrow port of `mekanism/Mekanism` (MIT). Pure-Blood engine covering chemicals, factories, transmitters, all `8` multiblocks (including fusion, SPS, induction matrix), QIO, digital miner, teleporter, assemblicator, robit, MekaSuit/MekaTool, upgrades, content defs, and Minecraft-native GUIs (Wave 8 vertical slice `216/216`, `380b819`).
3. **[`MarrowMC/enderio`](https://github.com/MarrowMC/enderio) (`side: .Both`, `caps: [.Machine, .Hud, .Net]`):** Unofficial Marrow port of `Team-EnderIO/EnderIO` (Unlicense OR CC0-1.0). Covers conduit bundles and networks, capacitors, capacitor banks, machines, obelisks, dark steel, transceivers, travel anchors/staff, MCNT content defs, and Minecraft-native GUIs (Wave 8 vertical slice `221/221`, `739669e`).
4. **[`MarrowMC/refinedstorage`](https://github.com/MarrowMC/refinedstorage) (`side: .Both`, `caps: [.Machine, .Hud, .Net]`):** Unofficial Marrow port of `refinedmods/refinedstorage2` (MIT). Covers storage nodes, grids, wireless, security, world interactions, extras, MCNT content defs, and Minecraft-native GUIs (Wave 8 vertical slice `172/172`, `89935dd`).
5. **[`MarrowMC/jei`](https://github.com/MarrowMC/jei) (`side: .Client`, `caps: [.Hud, .Input, .Net]`):** Unofficial Marrow port of `mezz/JustEnoughItems` (MIT), extended with GTNH NEI parity tracks 7A/7B/7C (`catalog`, `calc`, `dag_layout`, `favorites`, `groups_search`, `highlight`, `overlays`, `utility`, `state`, `gui`; Wave 8 vertical slice `159/159`, `1fc4f05`).
6. **`mods/laserio` (`side: .Both`, `caps: [.Machine, .Hud, .Net]`):** Unofficial Marrow port of `Direwolf20-MC/LaserIO` (MIT; see `site/docs/specs/WAVE7_LASERIO.md`). Covers `ids`, `cards`, `network` (`CsrGraph` / `ChannelRouter` / `RedstoneNet` / `MSRG` persistence), `shapes`, `beams` (`48 B` dual-core `BeamSegment`), `defs` (MCNT content pack), `gui` (5 `kits/vanilla` screen families; Wave 8 vertical slice `107/107`, `6410e24`).
The performance mods live in their own repository, [MarrowMC/vessel](https://github.com/MarrowMC/vessel). Idle 3-machine A/B runs remain under `BLK-020`.

**`examples/*` (`6` sample/showcase packages):**

- **`examples/showcase` (`side: .Client`, `caps: [.Hud]`):** Minecraft-native UI kit and widget showcase built on `kit_vanilla` and `kit_studio`. Renders a Jade/WAILA-style hover bar, a `216x192` switchable Light/Dark/HighContrast machine container (Smelt / I/O / Upgrades tabs, gauges, slots, side-config cube, 9x3 + 9x1 inventory), and a dark-slate studio inspector drawer, all on the integer pixel grid (`radius_px == 0`; `6` tests).
- **`examples/ember`:** Full SDK content and systems sample mod (blocks, blade, forge, wisp, kiln, recipes, fluids, gear, effects, enchants, dimensions, shrine, quests, redstone, relic, savedata, sync, config, procedural assets).
- **`examples/vitals` (`caps: [.Hud]`):** Top-left FPS telemetry strip, sparkline, and boot/mod timings (`F6`).
- **`examples/optic` (`caps: [.Render, .Input]`):** Scroll-adjustable zoom (`C`) and detached freecam (`F7`).
- **`examples/probe` (`caps: [.Host, .Hud, .Input]`):** Live mod inspector, capability badges, trap log, and hot-reload/toggle controls (`F8`).
- **`examples/siphon` (`caps: [.Gen, .Machine, .Hud, .Net]`, `side: .Both`):** Logistics and worldgen sample mod backed by `graph`, `resource`, and `noise` (migrated off deleted `sim` in `060870b`).

### 6.2 Public Website (`site/`)
- **Stack:** Standalone **Bun + Vite 8 + React 19 + TypeScript + vanilla CSS + static SSR prerender** (`site/scripts/prerender.tsx`). Zero Tailwind, zero chart libraries, zero router packages, custom Blood syntax highlighter. Palette: `#070707` obsidian canvas, `#161616`/`#242424` surfaces, `#dc1f3a` crimson accent, `Geist` + `Geist Mono`.
- **Interactive Surfaces & Routes:**
  - `/` (Landing): Hero WebGL2 voxel shader hairline comparator docked to an interactive **200-Mod Boot Race** (`pack.clot` `mmap` vs legacy JAR/Mixin scan), **Hot-Reload & 3-Strike Trap Firewall Toy**, **9-Hop Pass-the-Parcel vs 1-Beam Zero-Parcel Architecture Diagram**, **Capability Firewall Playground** (`caps: []` live checker), receipt-backed **`BenchPanel`** (reading real JSON receipts from `marrow/bench/receipts/`: RTX 5070 Ti + Apple M4 Air + 200-mod boot + `siphon` 10k-node SoA tick + bundle size vs Fabric/NeoForge), and **MC x OS x Mode Install Matrix** (`1.7.10` / `1.21.1` / `26.1.2` x `Win` / `macOS` / `Linux` x `Prism` / `CLI` / `Agent MCP`).
  - `/docs` (`28` guides backed by `25` demo stages; `44/82` site media files current, `38/60` docs stills remaining to recapture under `BLK-026`; v38 deployed `8ccf88a3c4a14872a5441f315266e042`, `240` files, `26.31 MiB`, HTTP `200`).
  - `/api` (Auto-generated SDK reference produced by `bun run site/scripts/gen_docs.ts` parsing `///` doc comments and `pub service`/`pub struct`/`pub fn` signatures directly from `marrow/sdk/*.blood`).
  - `/playground` (Interactive manifest/capability/dispatch explorer showing live `heme` fused `generated_dispatch.blood` codegen and `.clot` section inspector).

### 6.3 Verified Benchmark & 5-Mod Asset Import Receipts (`tests/bench/receipts/`)

**1:1 10,000-Node / 7,500-Edge Factory Tick (`marrow_200mod.json` & `java_blockentity_10k.json`):**
Exact same `build_demo_factory` topology (`10,000` nodes: `2,500` each extractor/conduit/smelter/tank; `7,500` edges; `200` warmup + `1,000` measured ticks; Windows 11 x64; OpenJDK `25.0.1`). All three runs match bit-exact checksum **`62670352`** (`62,970,000` transferred):

| Implementation | Avg (`us/tick`) | `p50` / `p95` / `p99` (`us`) | Alloc / tick | GC delta | Throughput (nodes/s) | vs Marrow |
|---|---:|---|---:|---|---:|---:|
| **Marrow SoA (`marrow bench`)** | **`29.48`** | `29.2` / `29.5` / `34.7` | **`0 B`** | `0` | `339,269,417` | `1.00x` |
| OpenJDK 25 `direct_ref_oop` | `80.03` | `75.7` / `115.0` / `123.0` | `0.8 B` | `0` (`0 ms`) | `124,957,827` | `2.71x` slower |
| OpenJDK 25 `HashMap<Long, BlockEntity>` | `181.44` | `174.8` / `196.6` / `301.8` | `180,000.8 B` | `4` (`3 ms`) | `55,115,884` | `6.15x` slower |

**200-Mod Synthetic Pack (`marrow_200mod.json`):** `0.573 ms` cold fuse, `36,864 B` `.clot`, `50.8 us` warm `mmap` (`4,053.4 us` cold), `0.4 us` header check, `21.3 us` BLAKE3-256 verify, `11.23 ns` asset lookup.

**Runtime Artifact Sizes (`bundle_sizes.json`, refreshed in `df58a56`):** Windows x64 core runtime `5,963,341 B` (`5.69 MiB` at `384b60c`: `marrow.dll` `3,875,840 B` / `3.70 MiB`, `marrow-bridge-core.jar` `93,018 B`, `marrow-agent-core.jar` `1,994,483 B` / `1.90 MiB`; Fabric 0.19.3 + API is `1.07x` and NeoForge 21.1.250 is `2.61x` that size); standalone CLI `marrow.exe` `9,234,432 B` (`8.81 MiB`); Apple M4 macOS `arm64` `libmarrow.dylib` `3,760,704 B` (`3.59 MiB`, `blood 0.0.13`, `d006aaf`); fused `pack.clot` remains `pending_build`.

**5-Mod Asset Import (`tests/bench/receipts/asset_import.json`, recorded in `834d186` against `85e14f9`):**
All `5` pinned upstream ZIP archives (`36,114` entries) compiled with `marrow import-assets`, `0` failed PNGs, `0` non-zero exit codes, and all `16` sections and BLAKE3-256 digests verified (`133.56 ms` inspect, `399.74 ms` import, `104.94 ms` `.clot` inspect; `1,660,283 B` DEFLATE-compressed atlas PNGs + `47` standalone PNGs totaling `431,422 B`):

| Mod | Upstream Repo (Pin) | License | ZIP Bytes | `.clot` Bytes | PNGs Decoded | Import (`ms`) |
|---|---|---|---:|---:|---:|---:|
| `jei` | `mezz/JustEnoughItems` (`80ccd3ea`) | MIT | `2,050,407` | `697,408` | `51/51` | `27.44` |
| `refinedstorage` | `refinedmods/refinedstorage2` (`2cc9de77`) | MIT | `27,225,947` | `3,463,616` | `721/721` | `72.64` |
| `enderio` | `Team-EnderIO/EnderIO` (`f13c8fb2`) | Unlicense OR CC0-1.0 | `7,421,069` | `4,027,328` | `634/634` | `140.81` |
| `mekanism` | `mekanism/Mekanism` (`e5545c9c`) | MIT | `18,185,189` | `19,882,304` | `1,317/1,317` | `135.35` |
| `laserio` | `Direwolf20-MC/LaserIO` (`4d278a63`) | MIT | `1,185,842` | `190,912` | `65/65` | `23.50` |
| **Total (5 mods)** | - | - | **`56,068,454` (`56.07 MB`)** | **`28,261,568` (`28.26 MB`)** | **`2,788/2,788`** | **`399.74`** |

*(Totals: `21,436` included assets including `3,644` models, `1,696` blockstates, `4,961` recipes, `384` lang files, `510` tags, and `60` sounds; `10,427` excluded; `4,242` skipped non-asset; `clot_to_zip_ratio = 0.50`. Note: at `85e14f9` itself, `asset_import.json` still held the earlier 4-archive `bc6079f` run before `834d186` committed this 5-mod receipt.)*

---

## 7. Phased Delivery & Disjoint Parallel Builder Plan

> **Note:** Historical Wave 1-4 rollout plan preserved for provenance; superseded by the Authoritative Snapshot and Sections 1-6 above (see live code for current host, package, and CLI layout).

**Zero-Overlap Law:** No two concurrent builder tracks within the same wave may create or edit the same file. Every function must be real, minimal end-to-end, and covered by `blood test` (zero stubs, zero `todo`, zero fake placeholders).

### Wave 1: Tier 0 Foundations, Tier 1 SDK/Shim, Benchmark Harness & Site Scaffold (9 Parallel Tracks)

| Track | Exclusive File Ownership (Disjoint) | Deliverable & Gate (`--db .../db-<track>`) |
|---|---|---|
| **W1-A (`plasma` + root workspace)** | `workspace.blood`, `marrow/wire/**` | Root `workspace.blood` + `HostFrame` (`4,096 B`), rings, `BloodUbo` offsets, `BMOD_OP_*`, LE helpers + unit tests |
| **W1-B (`clot`)** | `marrow/pack/**` | `.clot` deterministic builder (BLAKE3-256) + `@budget(max_heap_allocs: 0)` `view [u8]` reader + round-trip tests |
| **W1-C (`heme`)** | `marrow/manifest/**` | `marrow.blood` parser, capability masks, Kahn topo solver, `marrow.lock` codec, `generated_dispatch.blood` emitter + tests |
| **W1-D (`ichor`)** | `marrow/math + marrow/image/**` | `V2/V3/V4/M4`, frustum, tonemaps, 5-filter pure-Blood PNG decoder + stored-DEFLATE PNG encoder + PNG round-trip tests |
| **W1-E (`sanguine`)** | `marrow/sim/**` | Registries, trigram recipe search, pure-Blood worldgen noise/ores, `MachineWorld` 10k-node SoA kernel + perf/determinism tests |
| **W1-F (`marrow` SDK)** | `marrow/sdk/**` | All 10 `///`-documented `pub service`s, core types, and `< 10 ms` deterministic `SimHost` (`Shared<Mutex<SimState>>`) + tests |
| **W1-G (`sinew`)** | `marrow/sys/**` | `SysC` extern service + `gl_dispatch.c`, `dynload.c` (no Win32 `FreeLibrary`), `mmap_file.c`, `ipc_win_posix.c`, `jni_bridge.c` + tests |
| **W1-H (`bench` harness)** | `marrow/bench/**` | 200-mod synthetic pack generator + apples-to-apples NeoForge/Fabric JAR/Mixin/JSON baseline auditor & receipt schema |
| **W1-I (`site` scaffold)** | `site/**` | Vite 8 + React 19 + vanilla CSS + `gen_docs.ts` + WebGL2 hero comparator + interactive architecture toys + static SSR prerender |

### Wave 2: Tier 2 Domain Engines, Tier 3 CLI & `graft` Java Host Adapters (5 Parallel Tracks)

| Track | Exclusive File Ownership (Disjoint) | Deliverable & Gate |
|---|---|---|
| **W2-A (`aorta`)** | `marrow/gpu/**` | GL program compiler + `GL_ARB_get_program_binary` disk cache, FBO/MRT + `1.7.10` depth RBO blit, 6-mip Kawase bloom, UBO ring, PBO screenshot |
| **W2-B (`tissue`)** | `marrow/ui/**` | `oc-2` tokens, bitpacked `256x128` ASCII+icon font, 1-draw-call `32 B` `UiInstance` SDF renderer, 8 widgets, live semantic UI tree JSON + tests |
| **W2-C (`triage`)** | `marrow/agent/**` | Loopback HTTP/1.1 router, 256-bit CSPRNG `control.json`, `Origin`/`Host` firewall, all 7 endpoints, `VirtualClock`, 3-in-60 trap quarantine + tests |
| **W2-D (`cli`)** | `marrow/cli/**` | `marrow` native CLI (`new`, `check` [with Tier-DAG check], `test`, `build`, `fuse`, `dev`, `install --prism`, `drive`, `mcp`, `skill`, `bench`, `audit-legacy`) |
| **W2-E (`graft`)** | `marrow/host/**` | `< 1,200` LOC Java: `marrow-bridge.jar` (`java.base`), `marrow-agent.jar` (Java 25 `ClassFile` + FFM `critical(false)` + AOT class cache), `26.1.2`, `1.21.1` (Vanilla + NeoForge/Sodium), `1.7.10` (LWJGL3ify SDL3 + `"hand"` hook), `host-server` |

### Wave 3: Tier 3 `valve` Runtime, All 5 Tier 4 Mods & 200-Mod Pack Fusion (6 Parallel Tracks)

| Track | Exclusive File Ownership (Disjoint) | Deliverable & Gate |
|---|---|---|
| **W3-A (`valve`)** | `marrow/runtime/**` | 10-function `marrow_*` `--cdylib`, `.clot` `mmap` mount, fused + 256-slot hot-reload dispatch, `marrow.bcfg`, `triage` frame wire-up |
| **W3-B (`bloodstream`)** | `marrow/mods/bloodstream/**` | Tier A universal HDR composite + Kawase bloom + 30 `.blood` packs + `B` drawer (`120 ms` hover sweep + retargeting) + Tier B `1.21.1` Sodium Forward+ |
| **W3-C (`vitals`)** | `marrow/mods/vitals/**` | `caps: [.Hud]` FPS, frame-time sparkline, `boot_us` breakdown, per-mod telemetry (`SimHost` tested) |
| **W3-D (`optic`)** | `marrow/mods/optic/**` | `caps: [.Render, .Input]` smooth scroll zoom (`C`) + detached freecam (`F7`) (`SimHost` tested) |
| **W3-E (`probe`)** | `marrow/mods/probe/**` | `caps: [.Host, .Hud, .Input]` mod inspector, capability pills, trap log, 1-click hot-reload/toggle (`SimHost` tested) |
| **W3-F (`siphon`)** | `marrow/mods/siphon/**` | `caps: [.Gen, .Machine, .Hud, .Net]` 10,000+ node `MachineWorld` logistics + bloodstone/ichor worldgen + `Side.Both` `LocalChannelRing` sync (`SimHost` tested) |

### Wave 4: Live Multi-Version & Cross-Platform Verification (`adais` Windows + `air` macOS)
1. **Windows (`adais`, `blood 0.0.12`, RTX 5070 Ti):**
   - Full `blood test` pass across all Tier 0–4 packages + `marrow fuse` producing `marrow.dll` + `pack.clot` containing all 5 first-party mods.
   - Live boot & `marrow drive` / `triage` headless + windowed verification across **Minecraft `26.1.2`**, **`1.21.1`** (Vanilla + NeoForge/Sodium Tier B), and **`1.7.10`** (LWJGL3ify SDL3): verify `/state`, `/tree` (open `B` drawer, switch `Packs`/`Knobs`/`FX`/`Mods`, inspect `probe` capability badges), `/screenshot?stage=final|world|ui` (non-black, valid HDR composite + crisp `tissue` drawer), `marrow dev` `< 350 ms` live hot-reload, and deliberate trap injection proving 3-in-60 quarantine without crashing MC.
   - Run `marrow bench --mods 200` + `siphon` 10,000-node SoA tick benchmark + `marrow audit-legacy`, committing real hardware JSON receipts into `marrow/bench/receipts/`.
2. **macOS (`air`, `arm64`, `blood 0.0.13`, Apple M4 Air):**
   - Sync repo to `air`, compile all Blood packages + `libmarrow.dylib` + `marrow` CLI on `blood 0.0.13` (OpenGL 4.1 Core profile compliance: `#version 330 core`, explicit `glUniformBlockBinding`, `GL_NUM_PROGRAM_BINARY_FORMATS` guard), run full `blood test` + `marrow bench --mods 200`, and record M4 Air JSON receipts.
3. **Public Site Finalization (`site/`):**
   - Run `bun run gen:docs` + `bun run build` (static SSR prerender wired to real `adais` + `air` benchmark receipts) and verify zero console errors and crisp interactive rendering in headless browser capture.