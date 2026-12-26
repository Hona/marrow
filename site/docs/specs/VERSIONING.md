# Marrow Versioning, Release Channels, and Compatibility Spec

Status: **Canonical (permanent policy starting at `v0.3.1`)**
Applies to: `MarrowMC/marrow`, `MarrowMC/registry`, the Marrow launcher, `marrowmc.com`, and all `MarrowMC/*` and third-party mods and modpacks.

## 1. Core Principle: Three Independent Axes

Legacy Minecraft loaders break every mod on every Mojang release because mods compile directly against `net.minecraft.*`. Marrow mods compile only against `namespace marrow` (the capability-split Blood SDK).

Marrow therefore separates three things that change at different speeds:

| Layer | Artifacts | Version format | What bumps it |
|---|---|---|---|
| **Marrow Core & SDK** | `marrow` CLI, `marrow.dll`/`.dylib`/`.so`, `packages/sdk`, `marrow-bridge-core.jar`, `marrow-agent-core.jar` (core) | Strict SemVer (`0.3.1`, `1.0.0`), Git tag `vX.Y.Z` | Marrow features, bug fixes, or SDK/ABI breaks |
| **MC Host Adapter** | `com.marrow.mc<ver>` (`~2,800` LOC typed Java 25, `java.lang.classfile`) | `<mc>+<rev>` (for example `26.4.1+1`, `27.1+1`) | Mojang releases or host-hook fixes |
| **Instance / Modpack** | `marrow.lock.json` and `<world>/.marrow/pack.lock.json` | Exact pinned tuple (`mc`, `marrow`, `host`, `blood`, mod BLAKE3 digests) | Only an explicit user or pack-author update |

**Rule:** Never fork the 68-package Blood engine per Minecraft drop, and never silently upgrade an existing instance's Minecraft version or Marrow major/minor version.

## 2. Version Numbers and Immutability

### 2.1 Marrow Core & SDK (SemVer 2.0.0)
- **Single source of truth:** `wire.MARROW_VERSION` (in `packages/core/wire/lib.blood`), mirrored by `cli.CLI_VERSION` and `VersionPolicy.MARROW_VERSION`.
- **Git tags:** `vMAJOR.MINOR.PATCH` for stable releases, `vMAJOR.MINOR.PATCH-beta.N` (or `-rc.N`) for prereleases.
- **Immutability:** Once a tag is published as a GitHub Release, never move or overwrite it. Fix mistakes by shipping the next patch tag.
- **Early-stage patch-only rule (current `0.3.x` policy, hard rule):** While Marrow is in early development, **every** release is a patch bump (`v0.3.4`, `v0.3.5`, ...), including new features and SDK/ABI changes. Do not cut a minor (`v0.4.0`) or major (`v1.0.0`) release unless the repo owner explicitly approves one. Binary compatibility is still enforced by `ABI_VTABLE_VERSION` and `SDK_SCHEMA_HASH` (never silently load an incompatible `.bmod`).
- **Later pre-`1.0` (`0.x.y`, once the owner lifts the patch-only rule):**
  - `0.x.Z` (patch): bug fixes, security fixes, and non-breaking improvements. Never renumbers existing opcodes or breaks `marrow.blood` / `.clot` compatibility.
  - `0.X.0` (minor): may include breaking SDK or ABI changes; bumps `ABI_VTABLE_VERSION` whenever `.bmod` binary compatibility changes.
- **`1.0.0` and later:**
  - `X.y.Z` (patch): backwards-compatible bug, crash, dupe, and security fixes only. Never changes worldgen output.
  - `X.Y.0` (minor): backwards-compatible additions only. Opcodes are strictly append-only at the end of each service.
  - `X.0.0` (major): breaking SDK, ABI, `.clot`, or network protocol changes.

### 2.2 Release Channels
- **`stable` (default):** Latest non-prerelease `vX.Y.Z` GitHub Release. Used by `install.sh`, `install.ps1`, the Marrow launcher, `marrowmc.com/download`, `marrowmc.com/docs`, and `marrowmc.com/llms.txt`.
- **`beta` (opt-in):** Latest `vX.Y.Z-beta.N` / `-rc.N` prerelease for mod authors and testers ahead of a minor/major release.
- **`nightly` (opt-in):** Builds directly from `main` HEAD (`MARROW_CHANNEL=nightly` or `--channel nightly` / `-Channel nightly`). Never the default for players or setup guides.

### 2.3 Minecraft Support Tracks (Two-Track Policy)
Mojang ships multiple game drops per year. Marrow does not maintain a branch for every historical drop.
- **`latest` track:** Tracks the newest stable Minecraft Java Edition release (currently `26.4.1`, JDK 25, `DataVersion = 5141`, resource pack format `104`, data pack format `129`, LWJGL `3.4.3-mojang`). All new features land here.
- **`lts` track:** At most one designated anchor drop per year (the drop major modpacks settle on). When the next drop moves `main` forward, the anchor receives a `release/x.y` branch for crash, dupe, and security fixes only. No new features and no breaking changes.
- **Older drops:** A `com.marrow.mc<ver>` adapter may be maintained by the community against a compatible `HostAbi`. Pre-v3 `1.7.10`, `1.21.1`, and `26.1.2` (Java 8, JNI, `MVMAP`, `MCPT1`) remain frozen on `archive/legacy-multi-version`.
- **Adapter packaging:** While `26.4.1` is the sole active release, `com.marrow.mc264` is compiled and bundled straight into `marrow-agent-core.jar`. When `27.1` lands, split each adapter into its own `marrow-host-<mc>.jar` under `hosts/<mc>-<rev>/` speaking the same `HostAbi`.

### 2.4 Binary ABIs and Schema Fingerprints
- **Host ABI (Java <-> `marrow.dll`):** `wire.ABI_VERSION` (`1`) and `HostAbi.ABI_SCHEMA_HASH` (64-bit `xxh64` from `packages/core/wire/abi_schema.blood`). Verified on `HostCoreRuntime.init()`.
- **`.bmod` Vtable ABI (`marrow.dll` <-> `.bmod`):** `abi_vtable.ABI_VTABLE_VERSION` (`4`, matching `manifest` `BMOD_ABI_VERSION_CONST = 4` and `VersionPolicy.BMOD_ABI_VERSION = 4`). In ABI v4+, `fn_log_call` (`48`) and `fn_alloc_scratch` (`56`) sit in the fixed 64-byte header and service trampolines are strictly append-only at `64 + 8 * svc_id`, with `struct_size >= VTABLE_BYTES` (8-byte aligned), so appending a new service never shifts existing offsets.
- **SDK Schema Hash (append-only `SDK1` prefix compatibility):** `marrow.SDK_SCHEMA_HASH` (64-bit FNV-1a generated by `marrow abi-gen --out-sdk-opcodes` from `packages/core/wire/sdk_schema.blood`).
  - `loader.blood` queries `bmod_entry(BMOD_OP_ABI_VER, 1, 0)` for the 63-bit hash. On exact match it accepts immediately.
  - Otherwise it queries `a0 = 2` (tagged `0x5344_4B31_0000_0000 | SDK_SERVICE_COUNT`) and `a0 = 3, a1 = svc_id` (`op_count_for_service(svc_id)`), checks `mod_svcs <= host_svcs` and `mod_ops[s] <= host_ops[s]`, and verifies `wire.sdk_schema_hash_prefix(host_schema, mod_ops)` matches the module's 63-bit hash. Additive opcodes and new services keep older `.bmod`s loading cleanly; newer modules and any renamed, removed, reordered, or side-changed opcode fail closed. Bump `wire.SDK_WIRE_EPOCH` (or `ABI_VTABLE_VERSION`) whenever changing an existing opcode's payload encoding.
  - Registry `clot-*` selection (`cli/cmd_registry.blood`) also accepts verified historical ABI v4 snapshots via `marrow.is_compatible_sdk_schema_hash`, recomputed from `canonical_sdk_schema()` prefixes so mutating an older opcode invalidates its snapshot automatically.
- **Network Handshake & Sync ABIs:** `NET_ABI_VERSION = 1` on `marrow:handshake` (`MHS1`), plus `proto_ver = 1` on `marrow:pack_sync` (`MPS1`, `0x3153_504D`), `marrow:cfg_sync` (`MCS1` / `MCS1_CFG_*`, `0x3153_434D`), and `marrow:xray` (`MXR1`, `0x3152_584D`), plus `proto_ver = 2` on `marrow:screen` (`MSC1`, `0x3143_534D`).
- **Blood Toolchain Pin:** Every Marrow release pins one exact Blood compiler version in `release.json` and `MarrowMC/registry/runtime.json` (currently `0.0.23` on `main`, after `0.0.22` for `v0.3.3` through `v0.3.11`, with official `linux-x86_64`, `macos-arm64`, and `windows-x86_64` archives). Players running prebuilt releases never need Blood, Clang, or Git installed.

## 3. Mod Manifests (`marrow.blood`)

Mods declare their own SemVer `version`, a Marrow SDK SemVer requirement `sdk`, and a Minecraft constraint `mc`:

```blood
Mod {
    id: "my_mod"
    name: "My Mod"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Both
    mc: ["26.4.1"]
    caps: [.WorldRead]
    hooks: [.Init, .ServerTick]
    deps: []
}
```

- **`sdk`:** SemVer requirement string parsed by `packages/core/semver` (for example `"^0.3.1"`, `">=0.3.1, <0.4.0"`, `"^1.0.0"`). Optional during the `0.3.x` transition (empty string skips the check); required by `marrow new` and `MarrowMC/registry` submissions. Checked by `manifest.check_sdk_compat` before compiling or fusing so an incompatible mod fails immediately with one clear message instead of dozens of compiler errors.
- **`mc`:** List of exact Minecraft versions or SemVer ranges (`["26.4.1"]`, `[">=26.4.1"]`, or `["*"]` for pure-SDK mods with no version-specific vanilla content, datapack format, or worldgen assumptions).
- **Modpacks (`kind: .Pack`):** Always pin exact `mc`, `marrow`, `host`, `blood`, and per-mod versions plus BLAKE3 digests in `marrow.lock.json`.

## 4. Side-by-Side On-Disk Layout (`rustup` Model)

A player must be able to run a `26.4.1` pack on Marrow `0.3.1` and a `27.3` pack on Marrow `1.4.0` on the same machine without either overwriting the other.

Root `$MARROW_HOME` (`%LOCALAPPDATA%\marrow` on Windows, `$HOME/.local/share/marrow` on macOS/Linux):

```text
$MARROW_HOME/
  runtimes/
    0.3.1/
      bin/marrow(.exe)
      lib/marrow.dll | libmarrow.dylib (+ libmarrow_metal.dylib) | libmarrow.so
      lib/marrow-agent-core.jar
      lib/marrow-bridge-core.jar
      sdk/                      # optional, for mod authors / source builds
      release.json              # version, mc, blood, bmod_abi, sdk_schema_hash, sdk_op_counts, compatible_sdk_schema_hashes
  hosts/
    26.4.1-1/                   # used once adapters split from agent-core at 27.1
  toolchains/
    blood-0.0.23/               # managed by launcher / source-build workflows
  cache/
    blood-db/                   # persistent per-mod Blood stores (14-day / 4 GiB LRU)
  store/                        # content-addressed BLAKE3 mod & asset layers
  lib/                          # active default stable runtime (copied from runtimes/<ver>/lib)
  sdk/                          # active default stable SDK (copied from runtimes/<ver>/sdk)
```

- `install.sh` and `install.ps1` always write into `runtimes/<version>/` first and then refresh the active default `bin/`, `lib/`, and `sdk/` (skipping the default swap when `MARROW_NO_DEFAULT=1`).
- Each launcher/Prism instance points `-javaagent:` and `-Dmarrow.dll=` at its pinned runtime (or its own `<instance>/marrow/` copy) and never mutates another instance.

## 5. `.clot` Metadata Subtable (`MMET` v1)

Every fused `.clot` writes a canonical `MMET` subtable inside `SECT_BIN_TABLES` (slot `5`).

- **FourCC:** `MMET` (`0x5445_4D4D` little-endian).
- **Layout (48-byte little-endian header + UTF-8 version string):**

| Offset | Size | Field | Meaning |
|---:|---:|---|---|
| `0` | `4` | `magic` | `0x5445_4D4D` (`"MMET"`) |
| `4` | `4` | `format_version` | `1` |
| `8` | `4` | `mc_code` | Packed `major*10000 + minor*100 + patch` (for example `260401`); `0` = version-independent asset/tag-only pack |
| `12` | `4` | `bmod_abi_version` | `ABI_VTABLE_VERSION` (`4`) |
| `16` | `4` | `sdk_version` | `marrow.SDK_VERSION` (`3`) |
| `20` | `4` | `net_abi_version` | `1` |
| `24` | `8` | `sdk_schema_hash` | `marrow.SDK_SCHEMA_HASH` |
| `32` | `8` | `required_pack_hash` | Deterministic 64-bit hash over `.Both` mod `(id, version)` pairs (sorted) and `MCNT` bytes; excludes `.Client`-only and `.Server`-only mods |
| `40` | `4` | `world_data_version` | Minecraft `DataVersion` (`5141` for `26.4.1`; `0` if unknown/agnostic) |
| `44` | `4` | `marrow_ver_len` | Byte length of `marrow_version` (`0..=64`) |
| `48` | `N` | `marrow_version` | UTF-8 SemVer string (for example `"0.3.1"`) |

- `marrow fuse` emits `MMET` on every fused pack and strips any stale `MMET` when merging external `.clot` images.
- `marrow inspect` reads `MMET` to print `mc`, `marrow`, `bmod_abi`, `sdk_schema_hash`, and `required_pack_hash`.
- `HostCoreRuntime.mountClots` reads `MMET` before mounting and refuses any `.clot` whose non-zero `mc_code` does not match the running Minecraft version (or whose `bmod_abi_version` does not match when a `.bmod` is present).

## 6. World Saves, Worldgen, and Downgrade Protection

- **No numeric IDs in saves:** `MCNT` assigns `defId = baseDefIndex + i`, which shifts when mods are added or removed. Mid-world `APPEND_ONLY` loads (used by live `/mod` and `POST /pack/load`) preserve existing in-memory `defId`s via `AppendDefTable` for the current session, but mods and core MUST still persist `xxh64("ns:path")` and `save.SchemaPlan` versions, never raw `defId`, `mod_slot`, or numeric `BlockState` IDs.
- **Singleplayer timeline metadata (`<world>/data/marrow/timeline.bcfg`):** Written atomically (schema `1`) on singleplayer saves only, recording `last_saved_unix_ms`, `last_server_tick`, `last_world_time`, `pack_hash`, `catchup_mode`, `max_ticks`, and `has_sim_activity` (optional in older schema `1` files, defaulting to `false`). A changed `pack_hash` warns on load instead of silently auto-simulating.
- **Worldgen stability:** Patch releases (`x.y.Z`) of Marrow or a modpack MUST NOT alter noise, biome, or structure output for an existing seed. Breaking worldgen changes require a minor/major bump and must stay opt-in for existing worlds.
- **World lock snapshot (`<world>/.marrow/pack.lock.json`):** Written atomically (temp file + replace) on `HostCoreRuntime.onWorldSave`:
  ```json
  {
    "schema": 1,
    "mc": "26.4.1",
    "mc_code": 260401,
    "world_data_version": 5141,
    "marrow_version": "0.3.3",
    "host_abi": 1,
    "bmod_abi": 4,
    "required_pack_hash": "0x0000000000000000",
    "clots": ["pack.clot"]
  }
  ```
- **Checks on `HostCoreRuntime.onWorldLoad`:**
  1. **Downgrade (`saved.mc_code > current.mc_code` or `saved.world_data_version > current.world_data_version`):** Refused with `WORLD_DOWNGRADE_REFUSED` (throws `IllegalStateException` and logs to `HostDiagRing`) unless `-Dmarrow.allowWorldDowngrade=true` is explicitly set.
  2. **Upgrade (`saved.mc_code < current.mc_code` or `saved.world_data_version < current.world_data_version`):** Logs `WORLD_UPGRADE_DETECTED` warning. The launcher must prompt for a backup before upgrading an instance's Minecraft version.
  3. **Pack change (`saved.required_pack_hash != current.required_pack_hash`, both non-zero):** Logs `WORLD_PACK_CHANGED` warning showing both hashes so removed or changed content mods are visible immediately.

## 7. Multiplayer Server-Join Handshake (`marrow:handshake` v1)

Players must be able to keep their own `.Client`-only mods (HUDs, shaders, zoom, performance, recipe viewers) while mismatched content or protocol versions fail cleanly with an actionable message.

- **Channel:** `marrow:handshake`
- **Frame (24 bytes, little-endian):**
  - `0..4`: `magic = 0x3153_484D` (`"MHS1"`)
  - `4..8`: `net_abi = 1`
  - `8..12`: `mc_code` (for example `260401`)
  - `12..16`: `bmod_abi` (for example `4`)
  - `16..24`: `required_pack_hash` (order-independent sorted mix of `required_pack_hash` across mounted `.clot`s; `0` when the server has no `.Both` content mods)
- **Flow:**
  - Server sends `MHS1` to the joining `ServerPlayer` (or verifies the client's `MHS1` reply on `marrow:handshake`).
  - Client responds with its own `MHS1` (and checks the server's `MHS1` for clear client-side diagnostics).
  - If the server's `required_pack_hash == 0` (server-only mods), any client on the same `mc_code` and `net_abi` is allowed.
  - Otherwise, the server verifies `mc_code`, `net_abi`, and `required_pack_hash` and disconnects on mismatch with the exact message from Section 8.
  - While a player's `MHS1` reply is pending (when `required_pack_hash != 0`), the server drops any other incoming Marrow C2S custom payload from that player and disconnects the player with `NET_HANDSHAKE_TIMEOUT` if no valid reply arrives within `200` server ticks (10 s at 20 TPS; configurable via `-Dmarrow.handshakeTimeoutTicks`, clamped to `>= 20`). This cleanly rejects vanilla clients without Marrow.
- **`CONFIGURATION`-phase pack & config sync (`MPS1` / `MCS1`):** Before `PLAY`, `marrow:pack_sync` (`MPS1`, `proto_ver = 1`) lets a Marrow client match the server's pack without restarting the JVM. Registry-attested `.clot` entries (Path A) are planned and fetched through `marrow sync --server-manifest ... --strict-remote` (never from server-supplied URLs), verifying BLAKE3-256, `MMET` (`mc_code`, `bmod_abi`, `is_compatible_sdk_schema_hash`), capability policy, and zero `SECT_CLASS_PATCHES`. Data-only `.clot` entries (Path A.5) stream in bounded chunks and are verified with `marrow sync --verify-data-clot` (zero native `BMOD`/`BWIN`/`BMAC`/`BLNX` payloads and zero `SECT_CLASS_PATCHES`). After `READY`, `marrow:cfg_sync` (`MCS1`, `MCS1_CFG_*`) sends a firewalled config-overlay `SNAPSHOT` (and live `DELTA` frames on `/marrow config reload`) without modifying local `config/<mod>.bcfg`. Disconnecting restores the client's baseline pack.

## 8. Canonical Rejection Codes and Messages

Every version mismatch must fail closed with one plain, human-readable message stating **what was rejected, what you have, what is required, and how to fix it**:

| Code | Where | Message shape |
|---|---|---|
| `MOD_SDK_MISMATCH` | `marrow build` / `fuse` | `mod '<id>' requires Marrow SDK '<req>', but this SDK is <ver>. Update the mod or install Marrow matching '<req>'.` |
| `CLOT_MC_MISMATCH` | `HostCoreRuntime.mountClots` | `Refused <file>: pack was fused for Minecraft <pack_mc>, but this instance runs Minecraft <host_mc>. Re-fuse with 'marrow fuse --mc <host_mc>' or launch a <pack_mc> instance.` |
| `CLOT_ABI_MISMATCH` | `HostCoreRuntime.mountClots` | `Refused <file>: pack uses Marrow .bmod ABI v<pack_abi> (Marrow <pack_ver>), but this host expects ABI v<host_abi> (Marrow <host_ver>). Rebuild the pack or switch to Marrow <pack_ver>.` |
| `LOADER_ERR_ABI` | `runtime/loader.blood` | `bmod ABI version mismatch` or `bmod SDK schema hash mismatch: got <got>, expected <want>` |
| `ABI_SCHEMA_MISMATCH` | `HostCoreRuntime.init` | `Marrow ABI schema mismatch: java=<j> native=<n>` |
| `WORLD_DOWNGRADE_REFUSED` | `HostCoreRuntime.onWorldLoad` | `Refused to open world '<name>': saved on Minecraft <saved_mc> (DataVersion <saved_dv>), cannot downgrade to <cur_mc> (DataVersion <cur_dv>). Open it with a <saved_mc> instance (or pass -Dmarrow.allowWorldDowngrade=true after backing up).` |
| `NET_HANDSHAKE_MC` | `VersionPolicy.verifyHandshake` | `Incompatible Minecraft version: server is <srv_mc>, client is <cli_mc>.` |
| `NET_HANDSHAKE_ABI` | `VersionPolicy.verifyHandshake` | `Incompatible Marrow network protocol: server is v<srv_abi>, client is v<cli_abi>. Update Marrow to match the server.` |
| `NET_HANDSHAKE_PACK` | `VersionPolicy.verifyHandshake` | `Incompatible modpack: server requires pack <srv_hash>, client has <cli_hash>. Client-only mods are ignored; sync your instance to the server's modpack.` |
| `NET_HANDSHAKE_TIMEOUT` | `VersionPolicy.handshakeTimeoutVerdict` | `This server requires Marrow <ver> (Minecraft <srv_mc>) and modpack <srv_hash>. Install Marrow from https://marrowmc.com to join.` |

## 9. Atomic Release Pipeline (`.github/workflows/release.yml`)

Every `v*` tag push runs `.github/workflows/release.yml`:
1. **Verify version and changelog (fail-closed):** Confirms tag `vX.Y.Z` matches `wire.MARROW_VERSION` and `VersionPolicy.MARROW_VERSION`, and extracts and validates the mandatory `## YYYY-MM-DD vX.Y.Z` entry from `CHANGELOG.md` (Section 9.1). Fails fast if missing, empty, or malformed.
2. **Build host JARs (with `com.marrow.mc264` bundled):** Downloads the official Mojang `26.4.1` `client.jar` (verified against SHA-1 `c51ee711a01fe08367403248f57ab6be85b372ac`) and compile-only libraries from Mojang's version manifest into a scratch directory (never committed or redistributed), runs `host/src/build-core.sh` with `MARROW_MC264_CP`, validates both JARs, and confirms `com/marrow/mc264/Mc264Adapter.class` is inside `marrow-agent-core.jar`.
3. **Build native CLI + runtime (`--opt=2`):** Matrix across `linux-x86_64`, `macos-arm64`, and `windows-x86_64` using the pinned Blood toolchain (`0.0.23`). Packages `marrow-<tag>-<target>.{tar.gz,zip}` containing `bin/marrow(.exe)` and `lib/<runtime-lib>` (plus `lib/libmarrow_metal.dylib` on `macos-arm64`).
4. **Smoke-test dedicated server (fail-closed):** Runs `smoke-server` (inlined in `.github/workflows/release.yml`) on `ubuntu-latest` with `contents: read` permissions and zero secrets before `publish`. Unpacks the built `marrow-<tag>-linux-x86_64.tar.gz` alongside `marrow-agent-core.jar` and `marrow-bridge-core.jar`, fetches the official vanilla `26.4.1` `server.jar` from `piston-meta.mojang.com/mc/game/version_manifest_v2.json` with SHA-1 verification (cached, never committed), boots it on `127.0.0.1` (`server-port=0`, `nogui`, no mods, `ALSOFT_DRIVERS=null`), confirms `Done (...)!` with no fatal server or Marrow agent errors, verifies the unpacked `libmarrow.so` is mapped in `/proc/<pid>/maps`, and sends `stop` for a clean exit `0`. On failure, prints the log tails, runs a bounded no-agent vanilla baseline in a fresh directory to separate a Marrow fault from a runner fault, and still exits non-zero so `publish` and `publish-macos` do not run.
5. **Package SDK and metadata:** Produces `marrow-sdk-<tag>.tar.gz`, `marrow-sdk-<tag>.zip`, `marrow-agent-core.jar`, `marrow-bridge-core.jar`, `release.json` (including `bmod_abi`, `sdk_schema_hash`, `sdk_op_counts`, and `compatible_sdk_schema_hashes` extracted from `packages/sdk/opcodes_gen.blood`), and `SHA256SUMS`.
6. **Publish GitHub Release:** Uploads the extracted changelog entry via `--notes-file` on both `gh release create` and `gh release edit` (title `vX.Y.Z`). Marks tags containing `-` as prerelease; stable tags become `releases/latest`.
7. **Sync docs and registry:** Update `MarrowMC/registry/runtime.json` with the new release entry (copying `bmod_abi`, `sdk_schema_hash`, `sdk_op_counts`, and `compatible_sdk_schema_hashes` from `release.json`) and dispatch `site.yml` so `marrowmc.com/download`, `marrowmc.com/changelog`, `marrowmc.com/docs`, `install.{sh,ps1}`, and `llms.txt` match the exact same `stable` release.

### 9.1 Mandatory Release Changelogs (Hard Rule)

Every release (stable, beta, or rc) MUST have curated, human-readable changelog notes written in `CHANGELOG.md` before tagging and uploaded to the GitHub Release body. Never publish a release with empty notes, a one-line boilerplate string, or a raw `git log` dump.

Format (modeled on OpenCode's release changelogs; single source of truth for both `marrowmc.com/changelog` and GitHub Releases):
- **Heading in `CHANGELOG.md`:** `## YYYY-MM-DD vX.Y.Z` (newest first, rendered on standalone `/changelog/`).
- **Heading levels inside the entry:** Use `###` for `Highlights`, `Breaking changes`, and area sections, and `####` for `Improvements` and `Bug fixes`. Never use `#` or `##` inside the release body.
- **`### Highlights`:** 2 to 5 user-visible changes worth telling people about, ordered by user impact (omit if nothing qualifies; never pad). Write each bullet as `- **Title Case Title**: One or two plain sentences in second person about what you can now do and why it matters. ([#123](...))`. Name exact commands, flags, or APIs; avoid vague words like "better". Every highlight must also appear in a detailed section below.
- **Area sections (omit empty ones and purely internal/CI/test-only noise):** `### Breaking changes` (when applicable), `### Core & Runtime`, `### SDK`, `### Host`, `### Renderer`, `### CLI & Installers`, `### Site & Docs`. Group `#### Improvements` and `#### Bug fixes` separately inside each area.
- **Links and attribution:** Link every bullet to its PR (`[#123](...)`) or commit (`[\`abc1234\`](...)`). Thank external community contributors in the detailed sections (`Thanks [@handle](https://github.com/handle).`), never in `Highlights`, and never thank core maintainers or AI tools.
- **Style and hygiene:** Plain, concise prose, verified against actual diffs (not commit titles alone). No em dashes (U+2014), no `TODO`/`TBD` placeholders, and no model IDs or codenames. End with `**Full Changelog**: https://github.com/MarrowMC/marrow/compare/<prev>...<tag>`.
