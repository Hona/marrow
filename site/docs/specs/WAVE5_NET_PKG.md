# Wave 5 Architecture Specification - Package Ecosystem, Multiplayer Networking, Commands, Configs & Diagnostics

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code).
> **Original scope:** Wave 5 design for Marrow's Blood-first package ecosystem (`marrow.blood` v2, `.marrow`, `marrow.lock` v2), `marrow:raw` multiplayer networking (`packages/game/net`), Brigadier commands (`packages/game/cmd`), keybinds, live configs + `Probe` editor (`kits/studio`), crash attribution (`crash-<ts>.json` + `marrow doctor`), and the Wave 6 parallel builder split. All code obeys `site/docs/specs/MARROW_ARCHITECTURE.md` Section 0 (`blood 0.0.12` + `0.0.13` portable subset, `caps: []` deny-by-default, zero JS/Bun).

---

## 0. Strict-DAG Tier Extensions (`Tier(dep) < Tier(pkg)`)

To preserve zero intra-tier cycles (`manifest.check_package_dag`), Wave 5 introduces four pure-Blood packages and promotes `packages/core/manifest` from Tier 0 to Tier 1 so it can depend directly on `packages/core/semver` without breaking any downstream consumer (`runtime`, `cli`, `probe` sit at Tiers `3..4`):

| Tier | Path | Package Name | `caps` | `deps` (`Tier < K`) | Responsibility |
|---|---|---|---|---|---|
| **0** | `packages/core/semver` | `semver` | `[]` | `[]` | SemVer `2.0.0` parser, total order, and `VersionReq` (`^`, `~`, `>=`, `<`, `*`, `,`) matcher |
| **0** | `packages/game/cmd` | `cmd` | `[]` | `[]` | Brigadier `CommandDef` AST, `0..4` permission gate, prefix tab-completer, binary wire codec |
| **1** | `packages/core/manifest` | `manifest` | `[]` | `semver` | `marrow.blood` v2 parser, capability firewall, Kahn + SemVer solver, `exports` codegen, `marrow.lock` v2 |
| **1** | `packages/game/net` | `net` | `[]` | `wire` | `BitWriter`/`BitReader`, `DeltaTracker`, `PacketRouter`, handshake, `RateLimiter`, `ScreenSession` |
| **2** | `packages/*` | `<lib>` | `[]` | Tier `0..1` | Shareable `kind: .Library` packages (pure codecs, math, simulation graphs; zero mod-slot cost) |
| **3** | `kits/studio` | `studio` | `[]` | `marrow`, `ui` | Shareable `kind: .Kit` auto-rendering `ConfigSchema`, `KeybindDef`, and mismatch views in `oc-2` tokens |
| **4** | `mods/*` | `<mod>` | `[]` | Tier `0..3` | `kind: .Mod` units (`probe` imports `studio` at Tier 3; mods never depend horizontally on Tier 4 mods) |

---

## 1. Shareable Package, Library & Kit Ecosystem

### 1.1 Extended `marrow.blood` Manifest (`Mod | Library | Kit | Pack`)

Existing 8-line `Mod { ... }` manifests remain 100% valid (all new fields default quietly). Top-level keywords `Mod`, `Library`, `Kit`, and `Pack` select `PkgKind`:

```blood
Mod {
    id: "siphon"
    name: "Siphon Logistics"
    version: "0.2.0"
    license: "MIT"
    authors: ["Hona"]
    repo: "https://github.com/MarrowMC/marrow"
    side: .Both
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Gen, .Machine, .Hud, .Net]
    hooks: [.Init, .ServerTick, .ClientTick, .Hud2d, .NetC2s, .NetS2c]
    provides: ["logistics.energy@1"]
    deps: [
        Dep { id: "studio", req: "^0.1.0" },
    ]
    optional_deps: [
        Dep { id: "vitals", req: ">=0.1.0, <0.3.0" },
    ]
    breaks: [
        Dep { id: "legacy_pipes", req: "<2.0.0" },
    ]
    exports: [
        Export { service: "siphon.EnergyGrid", module: "siphon_api" },
    ]
}
```

```blood
namespace manifest

/// Shareable Marrow package classification.
@derive(Copy, Eq)
pub enum PkgKind {
    /// Stateful runtime mod assigned a slot (`0..255`) in `SECT_MOD_TABLE`.
    Mod
    /// Reusable Tier 2 logic/codec package with zero hook slot overhead.
    Library
    /// Composable Tier 3 UI/network/gameplay kit consumed by Tier 4 mods.
    Kit
    /// Root modpack manifest pinning dependencies and explicit capability grants.
    Pack
}

/// Typed cross-package Blood export replacing reflection and legacy string IMC.
pub struct ExportSpec {
    /// Fully qualified Blood `pub service` name (`""` when module-only).
    pub service: str
    /// Public Blood namespace exposed to direct dependents at compile time.
    pub module: str
}

/// Explicit host/escalated capability approval declared only in a root `Pack` manifest.
pub struct CapGrant {
    /// Target package identifier receiving the user-approved capability mask.
    pub id: str
    /// Approved capability bitmask (`CAP_*`).
    pub caps_mask: u64
}
```

- **Typed `exports` (Zero Reflection / Zero IMC):** At `marrow fuse`, `emit_fused_dispatch` wires each exported `pub service` directly into the `provide { ... }` lexical scope of dependents that declare the provider in `deps` or active `optional_deps`, and exposes `module` functions for static SIMD inlining. Under `marrow dev` hot-reload, service calls route through a typed `@repr(C)` function table queried via `BMOD_OP_EXPORT_VTBL = 7u64`, with zero dynamic classloading, boxing, or string-keyed IMC buses.
- **SemVer & Graph Rules (`packages/core/semver` + `solve_topo`):**
  - `deps` require a matching `id` (or `provides` token) satisfying `semver.matches(req, ver)`.
  - `optional_deps` add a topological edge (`provider -> consumer`) iff present; absent optional packages are skipped cleanly.
  - `breaks` fail resolution immediately with `ManifestError.Conflict { mod_idx: u32, conflict_idx: u32 }` when an active package matches `req`.
  - `license` validates against an embedded SPDX expression parser (`MIT`, `Apache-2.0`, `BSD-3-Clause`, `CC0-1.0`, `Unlicense`, compound `AND`/`OR`) before `marrow pack` / `marrow publish`.

### 1.2 Capability Inheritance Firewall

1. **Zero Transitive Escalation:** Every package defaults to `caps: []`. Capabilities are **non-transitive**: if Mod `A` (`caps: [.Hud]`) depends on Library `B` (`caps: [.WorldWrite]`) or `C` (`caps: [.Fs]`), `A`'s generated `provide` block still receives **only** `.Hud`.
2. **Pack-Root Approval for Privileged & Escalated Capabilities:** No `.Mod`, `.Library`, or `.Kit` can pull privileged host capabilities (`CAP_FS`, `CAP_NET_RAW`, `CAP_PROCESS`) into a pack, or silently widen its `caps_mask` during `marrow update`, unless the root `Pack` `marrow.blood` explicitly grants `allow_caps: [Grant { id: "backup_kit", caps: [.Fs] }]` (recorded via `marrow audit-caps --approve backup_kit:.Fs`). Unapproved grants fail `solve_topo` with `ManifestError.CapFirewallBlocked { mod_idx: u32, denied_mask: u64 }`.

### 1.3 `.marrow` Source Archive vs Fused `.clot` & `marrow.lock` v2

- **`.marrow` (Shareable Package Archive, `b"MRWPKG01"`):** Deterministic 64-byte-header archive (`magic: [u8; 8]`, `version: u32 = 1`, `entry_count: u32`, `total_bytes: u64`, `blake3_256: [u8; 32]`) bundling canonicalized UTF-8 Blood sources (`package.blood`, `marrow.blood`, `*.blood`), `LICENSE`, and `assets/*`. **Never** contains prebuilt `.dll`/`.so`/`.dylib` binaries; `marrow fuse` AOT-compiles all `.marrow` inputs under Blood's capability verifier into one trusted native runtime + `pack.clot`.
- **`.clot` (`pack.clot`):** Immutable runtime `mmap` image (`b"CLOTIMG1"`) fused from resolved `.marrow` packages in topological order (`< 1 ms` boot, `@budget(max_heap_allocs: 0)` lookups).
- **`marrow.lock` v2:** Extends `LockedMod` with `kind: .Mod`, `source: "registry:marrowmc.com/siphon@0.2.0"`, `archive_blake3: "<64-hex>"`, and `granted_caps_mask: 0x...u64`, plus top-level `pack_blake3`. `marrow fuse --locked` verifies every `.marrow` BLAKE3 digest before compiling.

### 1.4 `marrow` CLI Package Commands (`cli`, Zero JS/Bun)

| Command | Behavior |
|---|---|
| `marrow add <id>[@<req>] [--optional] [--path <d>]` | Resolves SemVer from registry/path, verifies BLAKE3 + SPDX, runs capability firewall diff, updates `marrow.blood` + `marrow.lock`. |
| `marrow remove <id>` | Removes dependency, prunes orphaned transitive packages, and rewrites `marrow.lock`. |
| `marrow update [<id>] [--dry-run]` | Upgrades within SemVer ranges; aborts with exact diff if any updated package requests new capabilities. |
| `marrow pack [-o <out.marrow>]` | Checks SPDX `license`, runs `marrow check` + `blood check`, strips scratch files, emits deterministic `.marrow` + BLAKE3 digest. |
| `marrow publish [--dry-run]` | Packs `.marrow` and uploads to `https://marrowmc.com/api/v1/publish` using `~/.marrow/credentials` bearer token. |
| `marrow tree [--caps] [--json]` | Prints deterministic dependency + `exports` tree with inline capability badges. |
| `marrow audit-caps [--strict] [--approve <id:.Cap>]` | Audits direct/transitive `caps_mask` against `Pack.allow_caps`; exits `1` on unapproved host or escalated capabilities. |

---

## 2. Multiplayer Networking & Server-Authoritative Sync (`packages/game/net`)

### 2.1 Single `marrow:raw` Channel, `PacketArena` Framing & `LocalChannelRing`

All multiplayer traffic multiplexes over **one** Minecraft custom payload channel, **`marrow:raw`**, across `1.7.10` (`C17`/`S3F`), `1.21.1`, and `26.1.2`. `host` copies off-heap payload bytes straight into `wire.PacketArena` (`256 KiB` = `128 KiB` `c2s` + `128 KiB` `s2c`), preserving `wire.PACKET_HEADER_BYTES` (`16 B`: `channel_hash: u64`, `peer_or_target: u32`, `len: u32`):

- **Inbound `c2s`:** `host-server` overwrites `peer_or_target` with the authenticated server `player_id: u32` (`1..0x7FFF_FFFE`). Client wire bytes can never spoof sender identity.
- **Outbound `s2c` (`NetTarget` encoding in `peer_or_target`):**
  - `0xFFFF_FFFFu32` -> `send_all(channel, payload)` (broadcast to all joined players).
  - `0x8000_0000u32` -> `send_tracking_chunk(dim, cx, cz, channel, payload)` (`payload[0..12]` prefixes `(dim: i32, cx: i32, cz: i32)` consumed by `host-server`'s chunk-watcher bitset; zero bytes sent to non-tracking players).
  - `1..0x7FFF_FFFEu32` -> `send_to(player_id, channel, payload)` (unicast).
- **Outbound `c2s`:** `send_to_server(channel, payload)` pushes with `peer_or_target = 0u32`.
- **Singleplayer `LocalChannelRing`:** When client and integrated server share one process, `runtime` routes `c2s`/`s2c` across two in-memory `128 KiB` SPSC rings (`@budget(max_heap_allocs: 0)`), bypassing JNI/FFM and Netty serialization while enforcing identical framing, rate limits, and `player_id = 1` authority.

### 2.2 `BitWriter`, `DeltaTracker` & `PacketRouter` Contracts

```blood
namespace net

/// Fixed-slice sub-byte writer (`@budget(max_heap_allocs: 0)`).
pub struct BitWriter {
    /// Destination byte buffer slice index cursor.
    pub byte_pos: u64
    /// Bit offset within current scratch byte (`0..7`).
    pub bit_off: u8
    /// Unflushed low bits for the current byte.
    pub scratch: u8
}

/// Fixed-slab 64-field dirty-bitmask state delta compressor.
pub struct DeltaTracker {
    /// Previous committed field hashes (`xxh64` or raw 64-bit lanes) per tracked object.
    pub baseline: Vec<u64>
    /// Dirty field bitmask (`1` = mutated since last baseline commit) per tracked object.
    pub dirty_masks: Vec<u64>
}

/// Queues a server-to-client frame for a single authenticated `player_id`.
pub fn send_to(player_id: u32, channel: u64, payload: [u8]) -> bool needs { marrow.Host }
/// Broadcasts a server-to-client frame to every joined player.
pub fn send_all(channel: u64, payload: [u8]) -> bool needs { marrow.Host }
/// Multicasts a server-to-client frame only to players tracking chunk `(cx, cz)` in `dim`.
pub fn send_tracking_chunk(dim: i32, cx: i32, cz: i32, channel: u64, payload: [u8]) -> bool needs { marrow.Host }
/// Queues a client-to-server frame from the local client to the authoritative server.
pub fn send_to_server(channel: u64, payload: [u8]) -> bool needs { marrow.Host }
```

- **`PacketRouter` Namespace Isolation:** Channels hash `"<mod_id>:<topic>"` via `xxh64(..., 0)`. `PacketRouter.register(slot, mod_id, topic, handler_id)` verifies that the registering `slot` owns `mod_id`, preventing cross-mod packet spoofing, and skips any mod lacking `CAP_NET`.

### 2.3 Login Handshake & Pack Mismatch Screen

Reserved control channel `SYS_CHAN_CONTROL = 0u64` runs during login before tick hooks:
1. **`S2C_HELLO` (`0x01`):** `[abi_ver: u16][mc_ver: u32][server_clot_blake3: [u8; 32]][strict_client: u8][mod_count: u16]` followed by `(id, version, schema_xxh64)` for every required `Side.Both` mod, plus `S2C_SERVER_CFG` (`0x03`) `.Server` config snapshot.
2. **`C2S_HELLO_ACK` (`0x02`):** Client checks local `pack.clot` against required `Side.Both` mods (`version` + `schema_xxh64`), returning `[client_clot_blake3: [u8; 32]][mod_count: u16]...`.
3. **Mismatch UX (`studio.render_mismatch_screen`):** On mismatch, server sends `S2C_MISMATCH` (`0x05`) containing structured diff rows (`Missing`, `Version`, `Extra`) before closing login. Marrow clients intercept the disconnect and render a clean `oc-2` panel (`#161616` canvas, `0.5px` `border-base`, tabular `Server` vs `Local` version columns, status dots, and one `Copy sync command` button, with zero truncated Netty exception strings).

### 2.4 Per-Player Rate Limits, Size Caps & `ScreenSession` Anti-Dupe

- **Hard Wire Limits (enforced in `host-server` + `net.RateLimiter` pre-dispatch):**
  - Max C2S packet payload: **`32,768 B` (`32 KiB`)**; max S2C payload: **`262,144 B` (`256 KiB`)** (chunked into `32 KiB` frames for login sync).
  - Per-player C2S token bucket: **`65,536 B/s` sustained** (`131,072 B` burst) and **`120 pkt/s`** (`24 pkt` burst). Drops over-limit or unknown-channel frames in O(1); disconnects peer after `16` violations inside `10 s`.
- **`ScreenSession` Container Validation (5 Invariants, Zero Dupe Races):**
  - Server issues `ScreenSession { pub session_id: u64, pub revision: u32, pub player_id: u32, pub dim: i32, pub pos: [i32; 3], pub block_id: u32, pub reach_sq: f32 }` on container open (`reach_sq = 36.0f32`).
  - Every C2S menu action carries `(session_id, expected_revision, slot_idx, button, count)` and must pass `ScreenSession.validate`: (1) `session_id` equals player's sole open session, (2) player alive in `dim` within `reach_sq`, (3) chunk loaded and world block at `pos` still equals `block_id`, (4) `slot_idx` and stack counts within bounds (zero negative/overflow), and (5) `expected_revision == revision` (increments `revision` on commit; mismatch rejects mutation and sends authoritative `S2C_SLOT_RESYNC`).

---

## 3. Commands, Keybinds & Live Configs

### 3.1 Brigadier-Style `CommandDef` (`packages/game/cmd`)

```blood
namespace cmd

/// Typed command argument kind synced to Minecraft's client command tree.
@derive(Copy, Eq)
pub enum ArgKind {
    Literal
    Bool
    I32 { min: i32, max: i32 }
    F32 { min: f32, max: f32 }
    Word
    GreedyStr
    Player
    BlockPos
    ResourceId
}

/// Declarative command tree node registered by a mod (`0..4` server permission level).
pub struct CommandDef {
    /// Root slash-command literal without leading `/` (for example `"siphon"`).
    pub root: str
    /// Required Minecraft permission level (`0` all players .. `4` server owner/console).
    pub perm_level: u8
    /// One-line plain summary for `/help` and tooltips.
    pub summary: str
    /// Flattened arena of child `ArgNode` entries.
    pub nodes: Vec<ArgNode>
}
```

- **Native Client Tab-Completion:** `runtime` exposes serialized `CommandDef` trees via `marrow_query(QUERY_CMD_TREE = 7, ...)`. On `1.21.1` and `26.1.2`, `host` registers native Brigadier `LiteralArgumentBuilder` / `RequiredArgumentBuilder` nodes so vanilla `ClientboundCommandsPacket` provides instant syntax coloring and client tab-completion; on `1.7.10`, `host-1.7.10` delegates `ICommand.addTabCompletionOptions` to `cmd.complete_prefix` (`@budget(max_heap_allocs: 0)` scan). Server always re-verifies `perm_level` (`0..4`) and argument bounds on execution.

### 3.2 `KeybindDef`, Contexts & Conflict Resolution

- **Schema:** `KeybindDef { pub id: str, pub category: str, pub label: str, pub default_key: u32, pub default_mods: u8, pub context: KeyContext }` with `@derive(Copy, Eq) pub enum KeyContext { InGame, Gui, Universal, Any }`.
  - `.InGame`: active only while `cursor_grabbed == 1 && mc_screen_open == 0`.
  - `.Gui`: active only while a Minecraft screen or Marrow drawer is open.
  - `.Universal`: active in both, suppressed automatically whenever a `UiRole.Input` or vanilla text field holds focus.
  - `.Any`: raw hardware chord regardless of focus (reserved for inspector/escape toggles such as `F8`).
- **Conflict Resolution & Storage:** More specific modifier chords (`Ctrl+Shift+K` > `Ctrl+K` > `K`) win and suppress narrower chords on that frame. Disjoint contexts (`.InGame` vs `.Gui`) never conflict. Overlapping bindings dispatch in `SECT_TOPO_ORDER` until consumed and show an amber `#F2CF76` dot in `Probe`. User rebinds persist atomically to `<gameDir>/.marrow/keybinds.bcfg` and mirror non-conflicting entries into `options.txt` (`key_marrow.<mod>.<id>`).

### 3.3 `ConfigSchema`, Server Sync, Live Reload & `Probe` Studio Editor

- **Scopes:**
  - `.Client` (`<gameDir>/.marrow/config/<mod>-client.bcfg`): local visual/UI settings.
  - `.Common` (`<gameDir>/.marrow/config/<mod>-common.bcfg`): shared boot defaults.
  - `.Server` (`<worldDir>/marrow-config/<mod>-server.bcfg`): server-authoritative gameplay/rate knobs; **auto-synced to clients on join** (`S2C_SERVER_CFG`) and live-broadcast (`SYS_OP_CFG_SYNC`) into an ephemeral client overlay that reverts cleanly on disconnect.
- **Atomic Writes & `< 50 us` Live Hot-Reload:** Mutations clamp to declared `ConfigField` bounds (`.Bool`, `.I64`, `.F32`, `.Enum`, `.Str`), write `<path>.tmp` + `fsync` + atomic rename (`msys_atomic_rename`), bump `cfg_generation: u32`, and fire `HOOK_CONFIG_RELOAD` (`1u64 << 38`) live without restarting Minecraft.
- **Automatic In-Game Editor in `Probe` (`kits/studio`, `anomaly-design` Rules):**
  - **Zero separate config modals or "Save/Cancel" dialog chrome:** Clicking a mod row in `Probe` (`F8`, `320pt` `oc-2` panel, `bg-base #161616`, `0.5px` `border-base`) opens an inline `surface-1 #242424` drawer (`28pt` rows, `4pt` grid, constant `13pt / 440` text for zero jitter) auto-generated from the mod's `ConfigSchema` and `KeybindDef` using `marrow.Ui`'s existing 8 primitives (`Toggle`, `Slider`, `Button`, `Input`).
  - **Co-located live controls:** Changes apply immediately (250 ms debounced atomic disk flush). Non-default rows display a quiet `6pt` accent dot in the single `18pt` trailing slot, crossfading on hover to an icon-only `Reset` trigger with tooltip. Non-op clients see `.Server` rows dimmed (`#808080`) with `"Synced from server"` tooltip.

---

## 4. Crash Diagnostics, Quarantine & `marrow doctor`

### 4.1 Per-Mod Attribution & 3-in-60 Quarantine

- `runtime` brackets every hook, `exports` call, `PacketRouter` callback, and `CommandDef` handler with a thread-local `ActiveCall { slot: i32, hook_bit: u64, phase: u8, start_ns: u64 }`.
- **Blood Traps & JVM Exceptions:** Native panics/budget traps caught by `blood_cdylib_last_trap()` and Java `Throwable`s caught in `host` (tagged by `CmdRing` emitter slot or `SECT_CLASS_PATCHES` owner slot) roll back pending command writes for that call and feed `agent.TrapTracker`.
- **3-in-60 Quarantine:** Hitting `3` traps within a rolling `60` seconds (`BMOD_TRAP_WINDOW_NS = 60_000_000_000u64`) quarantines only the culprit `slot`, clears unshared `active_hooks_mask` bits, and flags the mod `#F17471` in `Probe` with 1-click `Reload` recovery while Minecraft keeps running. Writing `<gameDir>/.marrow/crash-<ts>.json` (on quarantine or fatal shutdown) is planned; only the JSON codec (`encode_crash_json` in `packages/core/diag/crash.blood`) is implemented so far.
- **Zero Silent Telemetry:** Marrow sends zero background network telemetry (`0` phone-home packets).

### 4.2 Structured `<gameDir>/.marrow/crash-<ts>.json` & `marrow doctor`

> **Status:** The `.marrow/crash-<ts>.json` codec is implemented in `packages/core/diag/crash.blood` (`encode_crash_json`), and is not yet written to disk by `runtime` or inspected by `marrow doctor`.

- **Crash Receipt Schema (`crash-<ts>.json`, paths & tokens scrubbed):**
  `{ "schema_version": 1, "timestamp_utc": "...", "outcome": "quarantined|fatal", "culprit": { "slot": 4, "id": "siphon", "version": "0.2.0", "kind": "Mod", "hook": "ServerTick", "caps_mask": "0x1c0" }, "trap": { "source": "blood|jvm|gl", "code": 1, "message": "...", "frames": [...] }, "host": { "mc_version": "1.21.1", "os": "win32", "arch": "x86_64", "jvm": "21.0.6", "gl_renderer": "...", "gl_driver": "..." }, "pack": { "clot_blake3": "...", "lock_verified": true, "mods": [...] }, "recent_logs": [...] }`.
- **`marrow doctor [--game-dir <dir>] [--json]`:** Runs 6 pure-Blood diagnostics in `< 250 ms` with `[PASS]/[WARN]/[FAIL]` + exact fix command:
  1. **JDK & Native Access:** Verifies Java `8` (`1.7.10`), `21` (`1.21.1`), or `25` + `--enable-native-access=ALL-UNNAMED` (`26.1.2`).
  2. **OpenGL & Driver:** Verifies GL `>= 3.3` Core (`4.3` Tier B), program-binary cache, and flags software renderers (`GDI Generic`/`llvmpipe`).
  3. **Pack & SemVer Health:** Verifies `pack.clot` BLAKE3-256, `marrow.lock` v2 parity, SemVer/`breaks`, and recent `crash-*.json` quarantines (once disk persistence is wired; currently codec-only via `encode_crash_json`).
  4. **Capability Firewall:** Audits `SECT_CAP_BITMAP` against `Pack.allow_caps` for unapproved `.Fs`/`.NetRaw`/`.Process`.
  5. **Disk & Shadow Cleanup:** Verifies `>= 512 MiB` free space, atomic rename in `.marrow/`, and sweeps retired Windows `bmod_s*_g*.dll` files.
  6. **Duplicate JVM Classes:** Scans classpath & `mods/*.jar` ZIP Central Directories for duplicate class collisions or conflicting legacy agents.

---

## 5. Wave 6 Parallel Builder Split, Acceptance Criteria & Blood Wishlist

### 5.1 Five Disjoint Wave 6 Builder Tracks (Zero File Overlap)

| Track | Exclusive File Ownership | Deliverables |
|---|---|---|
| **6A: SemVer & Cmd** | `packages/core/semver/*`, `packages/game/cmd/*` | Tier 0 SemVer `2.0.0` range matcher; Brigadier `CommandDef` tree, `0..4` perm check, zero-alloc tab-completer + wire codec. |
| **6B: Manifest v2 & `.marrow`** | `packages/core/manifest/*`, `packages/core/pack/archive.blood` | Tier 1 `PkgKind`, `provides`/`optional_deps`/`breaks`/`license`/`exports` codegen, capability firewall, `marrow.lock` v2, `MRWPKG01` archive. |
| **6C: Net & Anti-Dupe** | `packages/game/net/*` | Tier 1 `BitWriter`/`BitReader`, `DeltaTracker`, `PacketRouter`, handshake codec, `NetTarget` framing, `RateLimiter`, `ScreenSession`. |
| **6D: Config, Keys & Studio** | `packages/sdk/config_keybind.blood`, `kits/studio/*`, `examples/probe/*` | `KeybindDef` contexts/conflicts, `ConfigSchema` (`.Client`/`.Common`/`.Server` sync + live reload), `Probe` inline `studio` editor + mismatch UI. |
| **6E: Runtime, Host & CLI** | `packages/runtime/*`, `packages/agent/agent/crash.blood`, `cli/*`, `host/*`, `workspace.blood` | Active-slot trap/JVM attribution, `crash-<ts>.json`, `marrow:raw` + Brigadier Java bridge (`1.7.10`/`1.21.1`/`26.1.2`/server), CLI `add..doctor`. |

### 5.2 Wave 6 Acceptance Criteria (Definition of Done)

1. **DAG & Zero-Alloc Gates:** `marrow check --blood` passes with `0` cycles and `Tier(dep) < Tier(pkg)` across all packages; `BitWriter`/`BitReader`, `DeltaTracker`, `PacketRouter.route`, `LocalChannelRing`, and `cmd.complete_prefix` pass `@budget(max_heap_allocs: 0)` unit + property tests (private `--db` per run).
2. **Capability Firewall Proofs:** Negative tests verify transitive `.Fs`/`.NetRaw`/`.Process` and SemVer capability escalations fail with `CapFirewallBlocked` until explicitly listed in `Pack.allow_caps`.
3. **Multiplayer & Anti-Dupe E2E:** Headless client + `host-server` E2E verifies `marrow:raw` handshake (happy path + mismatch screen golden PNG), `.Server` config auto-sync + disconnect revert, rate-limit drop/kick on `> 32 KiB` / flood C2S packets, and `ScreenSession` rejection of out-of-reach, broken-block, and stale-revision container clicks.
4. **Live UI & Quarantine E2E:** Keyframe snapshots across `1.7.10`, `1.21.1`, and `26.1.2` capture `Probe`'s inline `studio` config/keybind drawer (`F8`), Brigadier tab-completion, and a deliberate 3-in-60 faulting test mod quarantined into `crash-<ts>.json` (with zero leaked tokens) while Minecraft exits cleanly (`0`).

### 5.3 Blood Language & Toolchain Wishlist (`site/docs/ledgers/BLOOD_FEEDBACK.md` Candidates)

- **`BLD-W1` - Native `#[repr(packed)]` / Bitfield & Endian Wire Layout Macros:** Eliminate manual shift/mask boilerplate in `packages/core/wire` and `packages/game/net` packet headers with verified zero-copy LE wire views.
- **`BLD-W2` - First-Class Cross-`--cdylib` Typed `service` Vtable ABI:** Built-in compiler ABI for exporting/importing a Blood `pub service` across hot-reloaded child `--cdylib` modules without emitting custom `@repr(C)` fn-pointer tables in `manifest` codegen.
- **`BLD-W3` - Structured Trap Backtrace frames in `blood_cdylib_last_trap`:** Expose symbolicated `(file, line, fn_name)` ring slices across the `--cdylib` C boundary so `crash-<ts>.json` includes exact Blood source lines without external `pdb`/`dSYM` shelling.
- **`BLD-W4` - Native File-Watcher & Atomic-Rename Stdlib (`std.sys.Fs.rename_atomic`, `watch`):** Let `packages/runtime` and `marrow dev` drop `msys_atomic_rename` C11 shims in `packages/engine/sys`.
- **`BLD-W5` - Declarative Data-Literal Schema Verifier (`std.data`):** Native typed deserialization of Blood data literals (`Mod { ... }`, `Lock { ... }`) without `unloaded: [...]` workarounds (`BLD-007`) or hand-rolled recursive-descent parsers.