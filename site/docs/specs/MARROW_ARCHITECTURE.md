# Marrow Architectural Contract

Marrow is a standalone native mod loader, capability-safe mod SDK, fused pack compiler, and headless test driver for unmodified vanilla Minecraft, written in **Blood**. One native core (`marrow.dll` / `libmarrow.dylib` / `libmarrow.so`) and one JDK 25 FFM Java host (`host-core` + `com.marrow.mc264`) target **Minecraft `26.4.1`** across Windows (`x86_64`), macOS (`arm64`), and Linux (`x86_64`), with zero Forge, NeoForge, Fabric, Quilt, Sodium, Iris, Mixin, ASM, or JNI.

Companion canonical specs:
- [`VERSIONING.md`](VERSIONING.md): three-layer SemVer, `stable`/`beta`/`nightly` channels, `latest` + `lts` tracks, `MMET` v1, `pack.lock.json`, `MHS1` handshake, and mandatory `CHANGELOG.md` releases.
- [`RENDERPEARL_RHI.md`](RENDERPEARL_RHI.md): `Renderpearl` / `MRHI` v1 renderer contract (Vulkan on Windows/Linux, native Metal 3 on macOS).
- [`DESIGN_BIBLE.md`](DESIGN_BIBLE.md): visual and interaction contract for in-game UI, `marrowmc.com`, and the Marrow launcher.

---

## 0. Builder Rules (`blood 0.0.23` Portability Contract)

Every Blood file in this repository must compile cleanly on **`blood 0.0.23`** across Windows (`x86_64`), macOS (`arm64`), and Linux (`x86_64`) (official archives from `anomalyco/blood`).

- **Toolchain:** `.toolchain\blood-win\bin\blood.exe` on Windows, `.toolchain/blood/bin/blood` on macOS/Linux, or `blood` on `PATH`. Set `BLOOD_STD_STORE=<toolchain>/share/blood/std-store` when using a local unpack.
- **Cross-package `priv` fields:** Reading another package's `priv` struct field fails with `sealed_field_read`. Expose a `pub fn` accessor instead.
- **Private `--db`:** Always pass a unique `--db` path under your temp directory on concurrent `blood` runs. Never share `--db` across concurrent processes or checkouts. Without `--db`, Blood `0.0.23` writes default stores under `<cache>/v1/ws/<key>/f36/` (override with `BLOOD_CACHE_DIR` outside the checkout, `chmod 700` on POSIX); clean up temp caches when deleting temporary worktrees.
- **Zero symlinks:** Never create symlinks or directory junctions inside the workspace; `blood` rejects symlinked workspace members.

| Forbidden (fails on `blood 0.0.23` or runtime) | Mandatory Idiom |
|---|---|
| `let mut x = 0` | `let x: u64 = 0` (`let` is mutable by default) |
| `/* block comments */` | `//` line comments and `///` doc comments directly above `pub` items (no blank line) |
| `x as u64`, `xs.len`, `self` parameter name | `x.to_u64()`, `xs.len()`, named receiver (`mut s: State`, `move h: Handle`) |
| Bare `Some(x)`, `None`, `Ok(x)`, `Err(e)` | `.Some(x)`, `.None` (or `Option<T>.None`), `.Ok(x)`, `.Err(e)` |
| `@derive(Clone)` | `@derive(Copy, Eq)` on value types; write explicit `.clone()` helper or `move` |
| `Vec.try_pop`, `Vec.try_remove`, `Vec.zeroed_u8` | `try { v.pop()? } catch { std.NotFound { .. } => ... }`; `Vec.filled<u8>(n, 0u8)` |
| `Vec.push_byte`, `Vec.push_str`, `Vec.push_u32_be` | `std.bytes.Bytes` (`b.push_byte(...)`, `b.push_str(...)`, `b.push_u32_be(...)`) |
| `Bytes.into_str`, `std.text.to_bytes` | `b.to_str()?` (returns owned `str`); `let raw: [u8] = s` (`str` borrows to `[u8]`) |
| `std.f32.clamp`, `std.f32.{HALF_PI,INV_PI,lerp,smoothstep,signum,rem_euclid}` | `std.num.clamp<f32>(x, lo, hi)` and `math` constants/helpers |
| Stored closures in structs; `@budget` on `@export` or hot leaves | Enum/tag dispatch or fn indices; put `@budget(max_heap_allocs: 0)` on a `priv` test wrapper |
| Bare `CatchErr` without `{ .. }` on struct error, or `{ .. }` on unit variant | Struct error: `MyErr { .. } => ...`; unit variant: `.Empty => ...` |
| `i32`/`u32` scalar args mixed with `[u8]` slices on `@export` | Use `u64` scalar args on slice-taking `@export` fns; `Option<std.ffi.MutPtr<T>>` for C pointers |
| Bare top-level items or bare struct fields | Explicit `pub` or `priv` on every top-level item and struct field |
| `provide { sys.SysC }` inside non-root helpers | Helpers declare `needs { sys.SysC }`; only roots (`main`, `test`, `@export`) `provide` it |
| `FreeLibrary` / `dlclose` on a Blood `--cdylib` | Crashes on next thread exit (`BLD-001`). Call `BMOD_OP_SHUTDOWN` + `bmod_thread_leave()`, leave mapped, bind with `Arena.global()` in Java FFM |

---

## 1. Public Vocabulary & Strict-DAG Workspace

### 1.1 Public Names
- **Marrow:** The mod loader, native CLI (`marrow`), public Blood SDK (`namespace marrow`), and 17-function C ABI (`marrow_*`).
- **Bloodstream:** The first-party shader mod ([MarrowMC/bloodstream](https://github.com/MarrowMC/bloodstream)), backed by `packages/core/glsl` and `packages/engine/gpu`.
- **`.clot`:** Immutable, BLAKE3-256-verified, `mmap`-mounted fused pack image (`pack.clot`). Single-mod source archive: `.marrow`; manifest: `marrow.blood` (listed in `package.blood` `unloaded`); lockfiles: `marrow.lock` / `marrow.lock.json` and `<world>/.marrow/pack.lock.json`.

### 1.2 Workspace DAG (`68` Packages, `270` Edges, `Tier 0..7`)
Enforced by `marrow check . --strict-wiring` (`package_tier` in `cli/cmd_new_check.blood`). `Tier(dep) < Tier(pkg)` holds across Tiers `0..5` and `7`; acyclic `Tier 6 -> Tier 6` mod dependencies are permitted.

| Tier | Count | Packages |
|---:|---:|---|
| `0` | 1 | `prim` (`caps: []`, `deps: []`, includes `FACE_*`) |
| `1` | 22 | `audio`, `bcfg`, `cmd`, `expr`, `font`, `gl_api`, `graph`, `http`, `image`, `input`, `math`, `nbt`, `pack`, `resource`, `rhi`, `semver`, `sys`, `text`, `theme`, `thermo`, `wire`, `zip` |
| `2` | 23 | `abi_vtable`, `ai`, `anim`, `chunk`, `collide`, `combat`, `component`, `content`, `craft`, `datapack`, `diag`, `glsl`, `launcher`, `layout`, `manifest`, `mesh`, `net`, `noise`, `particle`, `portal`, `save`, `schematic`, `video` |
| `3` | 9 | `bot`, `gpu`, `importer`, `marrow` (`packages/sdk`), `progress`, `storage`, `world_mirror`, `world_pool`, `worldgen` |
| `4` | 1 | `ui` (pure Blood, no `gl_api` or `sys` FFI) |
| `5` | 4 | `agent`, `cli`, `kit_studio`, `kit_vanilla` |
| `6` | 7 | `examples/*` (`ember`, `grapple`, `optic`, `probe`, `showcase`, `siphon`, `vitals`), plus all external mods |
| `7` | 1 | `runtime` (`packages/runtime`, `BUILTIN_MOD_COUNT = 0`) |

Top-level non-Blood exceptions are strictly `site/` (React + TypeScript + Vite SSR + Bloodline docs), `host/` (JDK 25 JVM host and probe), and `packages/engine/sys/c/*.{c,m}` (thin C11/ObjC OS and Metal shim).

External `MarrowMC/*` mod repositories live outside this repo: `bloodstream`, `vessel`, `echo`, `laserio`, `refinedstorage`, `enderio`, `mekanism`, and `jei`, plus `registry` and `launcher`.

---

## 2. Binary Wire ABI & 17-Function C ABI

`packages/core/wire/abi_schema.blood` is the single source of truth for the Java-to-Blood wire layout, checked with `marrow abi-gen --check`:
- `wire.ABI_VERSION = 1`
- `wire.ABI_SCHEMA_HASH = 0x85489C13272F9C82` (XXH64, verified against `HostAbi.ABI_SCHEMA_HASH` at startup via `QUERY_ABI_SCHEMA_HASH = 13`)
- `wire.FRAME_MAGIC = 0x4D525731` (`"MRW1"`), `wire.HOST_FRAME_BYTES = 4096` (128-byte aligned, allocated off-heap via `Arena.global()`)
- `wire.CHUNK_BUF_MAGIC = 0x4D43484B` (`"MCHK"`)
- `HOOK_*`: 56 canonical hooks (bits `0..55`) in the 64-bit `active_hooks_mask` at `HostFrame` `0x010`. When a bit is `0`, Java skips the FFM crossing.
- **5 disjoint `192 B` cache-line-padded SPSC rings** (`DualRingHeader`: `head` at `0`, `tail` at `64`, `cap` at `128`, `dropped` at `136`), anchored at `HostFrame` `0x3D0..0x3F0`: `clientEventRingAddr`, `serverEventRingAddr`, `clientCmdRingAddr`, `serverCmdRingAddr`, and `diagRingAddr`.
- **Server commands of one hook are applied together:** the server command ring holds 8 MiB. The drain after a hook applies everything the hook issued, in order. Of the commands that other hooks issue meanwhile it applies up to 1,024, and the rest wait for the next drain. Block writes stop once about 4 MiB of commands wait. That is enough for one `fill_box` of 262,144 blocks, the most one call places. All mods share that room. For `set_block` and `fill_box`, what is over is neither sent nor shown by `WorldRead`, counts as dropped in `GET /state`, and the log names the mod, the call, and how many blocks were lost. `set_blocks` stops at the first entry that does not fit and returns the queued prefix count instead, without marking the rest as dropped or lost. A chunk that a command generates gets its `HOOK_CHUNK_GEN` after the drain, usually at the end of the tick. A server that stops goes on with waiting commands and the chunk hooks they cause, before players and chunks go and again after the last `HOOK_WORLD_SAVE`. Each time it starts no new round after 65,536 commands, and bounds the trailing deferred chunk-gen pass to 65,536 more. It drops the rest with a warning. Ctrl-C and `SIGTERM` stop a dedicated server or an open singleplayer world the same way: Marrow cleans up after Minecraft's own JVM shutdown hook, which stops and saves the server. A mod that never returns from its hook blocks the exit.
- **17 exported C ABI entrypoints** (`packages/runtime/lib.blood` and `packages/runtime/moves.blood`): `marrow_abi_version`, `marrow_init`, `marrow_shutdown`, `marrow_dispatch`, `marrow_on_resize`, `marrow_poll_control`, `marrow_reload_mod`, `marrow_mmap_clot`, `marrow_query`, `marrow_set_config`, and the entity move world (`marrow_move_new`, `marrow_move_free`, `marrow_move_shape`, `marrow_move_section`, `marrow_move_block`, `marrow_move_drop`, `marrow_move`). (Internal runtime callbacks `mrt_svc_dispatch` and `mrt_vtp_mesh_worker` are also exported for `.bmod` vtables and worker threads.)
- **Additive `marrow_query` opcodes (`22..34`, `HostCoreRuntime.java`):** `QUERY_CDYLIB_BUDGET` (`22`), `QUERY_PACK_SWAP_STATUS_JSON` (`23`), `QUERY_CLOT_SLOT_MCNT` (`24`), `QUERY_XRAY_JSON` (`25`), `QUERY_XRAY_SNAP` (`26`), `QUERY_TIMELINE_JSON` (`27`), `QUERY_TIMELINE_ACTION` (`28`), `QUERY_AGENT_PACK_LOAD` (`29`), `QUERY_CLIENT_NOTICE` (`30`), and `QUERY_PORT_BUS_JSON` (`31`), followed by `QUERY_CLOT_SLOT_SPANS` (`32`), `QUERY_TOOLTIP_LINES` (`33`), and `QUERY_AGENT_DIG_TARGET` (`34`).
- **Host-only `marrow.ctl.*` control keys (`packages/runtime/ctl_router.blood`):** Routed through `marrow_set_config` without adding C exports: `dev_flags`, `session_state`, `fuzz_fault`, `ui.open_builtin`, `pack.{swap_begin,swap_commit,swap_abort,stage_single,commit_single,abort_single,rollback_single,unload_single,agent_result}`, `cfg.{set_remote_scope,server_apply,server_clear,reload_local}`, `mod.{quarantine,cmd}`, `xray.{snap_build,remote_apply}`, and `sim.{world_time_ms,snapshot,restore,run_forecast,start_ff,step_ff,cancel_ff,flush_step,skip_catchup}` (plus `host_query_fn` and `component_reset` in `item_comp_bridge.blood`, and `data_revision` in `service_bus_bridge.blood`).
- **Reserved binary network channels (`packages/core/wire/lib.blood`, `PackSyncCodec.java`):**
  - `marrow:pack_sync` (`MPS1`, magic `0x3153_504D`, `proto_ver = 1`): `CONFIGURATION`-phase server pack offer, consent/progress/ready/decline, and bounded `data_only` `.clot` chunk transfer (`512 KiB` chunk, `32 MiB` per entry, `64 MiB` total).
  - `marrow:cfg_sync` (`MCS1`, magic `0x3153_434D`, `proto_ver = 1`; Blood constants prefixed `MCS1_CFG_*` to avoid colliding with `mcs1.blood` chunk snapshots): server config-overlay `SNAPSHOT` (`<= 1 MiB`) and live `DELTA` (`<= 256 KiB`, `FIRE_RELOAD` flag).
  - `marrow:xray` (`MXR1`, magic `0x3152_584D`, `proto_ver = 1`): op-gated 4 Hz (every 5 server ticks) `SUBSCRIBE` / `SNAPSHOT` (up to `512` ports and `512` edges, `32,792 B` max, server radius clamped to `8..48`) / `DENIED` telemetry frames.
  - `marrow:screen` (`MSC1`, magic `0x3143_534D`, `proto_ver = 2`): one fixed `36 B` frame carrying `owner_mod_hash: u64` (`xxh64(mod_id, 0)` on open, `0` on close/hello) so screen ownership stays scoped to the owning mod even when server and client slot indices differ. The server opens or closes a mod screen in the game of one player (`WorldWrite.open_screen` / `close_screen`). The client answers with the token of a screen it closed, and with token `0` after a join to say that it can show mod screens.

---

## 3. `.clot` Image Format & Manifests

A `.clot` file is an immutable, 16-slot, BLAKE3-256-verified binary image (`packages/core/pack`), mapped directly with `mmap` (up to `1024` mounted `.clot` slots, failing closed on overflow).

| Slot | Constant | Purpose |
|---:|---|---|
| `0` | `SECT_MOD_TABLE` | Mod records (ID, version, side, masks) |
| `1` | `SECT_TOPO_ORDER` | Deterministic topological dispatch order |
| `2` | `SECT_HOOK_TABLES` | Per-hook subscriber lists (`0..63`) |
| `3` | `SECT_CAP_BITMAP` | Per-slot engine (`0..12`) and host (`16..18`) capability masks |
| `4` | `SECT_ASSET_VFS` | Read-only `assets/<ns>/`, `data/<ns>/`, `marrow_layers/<k>/data/`, `marrow_packs/<mod_id>/<pack_id>/`, and `marrow_datapacks/<mod_id>/<name>/` VFS |
| `5` | `SECT_BIN_TABLES` | FourCC subtables: `MMET` v1 metadata, `BWIN`/`BMAC`/`BLNX` (`BMOD` alias) |
| `6` | `SECT_CLASS_PATCHES` | Reserved (empty on unobfuscated `26.4.1`) |
| `7` | `SECT_TEX_ATLAS` | Packed texture atlas data |
| `8` | `SECT_SHADER_CACHE` | Cached shader artifacts |
| `9` | `SECT_DATA_ARENA` | String and metadata arena |
| `10` | `SECT_CONTENT_DEFS` | `MCNT` content tables, `MSH2` voxel shapes, `MBSP` state props |
| `11` | `SECT_RECIPE_GRAPH` | `MRC2` compiled recipe graph (reverse-CSR lookup) |
| `12` | `SECT_MODELS_PACK` | `MMDL` compiled models |
| `13` | `SECT_LOCALIZATION` | `MLOC2` sorted localization table |
| `14` | `SECT_ENTITIES_COMBAT` | Entity and combat definitions |
| `15` | `SECT_WORLDGEN_DIMS` | Worldgen and dimension definitions |

Every mod crosses two capability firewalls:
1. `package.blood` sets `caps: []` and `unloaded: ["marrow.blood"]` (blocks ambient OS syscalls at compile time).
2. `marrow.blood` declares `id`, `name`, `version`, `sdk` (SemVer range checked by `manifest.check_sdk_compat`), `side` (`.Client`, `.Server`, `.Both`), `mc`, `caps`, `hooks`, and `deps`. Host capabilities (`.Fs`, `.NetRaw`, `.Process`) are never inherited transitively.

`manifest.emit_fused_dispatch_v2` and `manifest.emit_bmod_entry_shim` wrap each hook in a strict lexical `provide { ... }` block gated by both `caps_mask` and `Client`/`Server` hook side scoping (`manifest.hook_allowed_svc_mask`), also enforced at runtime in `loader.blood`.

---

## 4. SDK v3 & Append-Only `.bmod` Vtable ABI v4

`packages/sdk` (`namespace marrow`, `SDK_VERSION = 3`) exposes **17** capability-split, side-scoped services and **745** opcodes generated from `packages/core/wire/sdk_schema.blood` into `packages/sdk/opcodes_gen.blood` (`SDK_SCHEMA_HASH = 0x44A96D16D03E532B`):

| ID | Service | Ops | Capability | Side |
|---:|---|---:|---|---|
| `0` | `Core` | 41 | Always granted | Common |
| `1` | `Input` | 27 | `.Input` | Client |
| `2` | `Assets` | 4 | `.Assets` | Common |
| `3` | `Net` | 22 | `.Net` | Common |
| `4` | `Admin` | 6 | `.Host` | Server |
| `5` | `Ui` | 134 | `.Hud` | Client |
| `6` | `Gpu` | 90 | `.Render` | Client |
| `7` | `WorldRead` | 174 | `.WorldRead` | Common |
| `8` | `WorldWrite` | 173 | `.WorldWrite` | Server |
| `9` | `Save` | 6 | `.Save` (or `.WorldWrite`) | Common |
| `10` | `Data` | 18 | `.WorldRead`, `.Assets`, `.Gen`, or `.Machine` | Common |
| `11` | `InputWrite` | 15 | `.InputWrite` | Client |
| `12` | `MenuWrite` | 8 | `.MenuWrite` | Client |
| `13` | `Audio` | 7 | `.Audio` | Client |
| `14` | `Mic` | 5 | `.Mic` | Client |
| `15` | `Files` | 6 | `.Files` | Common |
| `16` | `Cache` | 8 | `.Cache` | Common |

- **No silent defaults:** Service traits have no silent fallback bodies; denied or broken `.bmod` calls fail loudly via `VtableInvoker.on_error`.
- **In-memory testing:** `marrow.SimHost` implements all 17 services with zero JVM or GPU.
- **Background jobs (`Core` `18..22`, `38..39`, `has_jobs: true`):** Mods opt in with `has_jobs: true` in `marrow.blood` and define `pub fn on_job(kind: u32, input: [u8]) -> Vec<u8>` (optionally `needs { marrow.JobCtx, marrow.Core, marrow.Assets }`). `packages/engine/sys/c/job_pool.c` (`SLOT_JOB_POOL = 2`, distinct from Vessel's `SLOT_WORKER_POOL = 7`) runs `BMOD_OP_JOB = 8` on lazily spawned 4 MiB-stack worker threads (`clamp(cpus / 2, 1, 8)` default; `marrow.jobs.threads` `0` or `1..=32`; `marrow.jobs.mod.<id>.max_threads`) at below-normal/utility OS priority using deficit round-robin across mod slots and per-slot priority (`0` highest to `255` lowest). `JOB_FLAG_SERIAL` (`4`) runs at most one serial job per mod slot at a time while keeping non-serial jobs and other mods concurrent. On `BMOD_OP_JOB` worker threads (attached via `blood_thread_enter`/`blood_thread_leave`), only read-only `Assets` (`read_asset`, `localize`, `asset_exists`, `read_asset_range`, intersected with the slot's granted `.Assets` cap) and the slot's own `Core.job_state_take` / `Core.job_state_put` (wrapped by `marrow.job_state_claim` / `job_state_release` / `job_state_drop`) are permitted; all other 15 services, all other `Core` ops, cross-slot calls, and internal `BMOD_OP_TERRAIN_PREVIEW = 9` jobs return `SVC_ERR_DENIED` in both `mrt_svc_forward` and `mrt_svc_dispatch`. Persistent `job_state` handles live in `rt_slot.c` under strict leaf mutex `g_mrt_job_state_lock` (level 7, below `g_mrt_lock` and `job_pool.c`'s `p->lock`), using exclusive per-job leases and `(state_epoch, svc_epoch)` tags so concurrent workers never double-take a `std.hot` box, trapped workers release and clear their lease on exit, and world unload/change, reload, disable, quarantine, unload, and `rt_shutdown` clear the handle without deadlocking. Worker `Assets` reads acquire `g_mrt_lock` via `mrt_state_lock_for_job` (aborting immediately on purge/shutdown) and drop `g_mrt_lock` before `msys_mmap_copy_to` on mapped `.clot` hits. `dynload.c` splits `hook_refs` and `job_refs`, waiting up to `200 ms` on reload/retire (`1000 ms` on `rt_shutdown`) before detaching jobs that ignore cancellation while keeping the module mapped (`BLD-001`).
- **Domain-scoped mod state handles (`Core` `36..37`):** `Core.state_handle_get_domain` and `state_handle_set_domain` (`STATE_DOMAIN_SHARED = 0` aliasing `state_handle_get`/`set`, `STATE_DOMAIN_CLIENT = 1`, `STATE_DOMAIN_SERVER = 2`) plus `marrow.state_claim_client` / `state_claim_server` store separate heap-backed `Vec<u64>` slots sized by `MAX_MOD_SLOTS` on `HostBridge` (cleared on unload, quarantine, reload, and shutdown; existing `state_handle_get`/`set` semantics are unchanged). `CLIENT` is denied on server hooks and dedicated servers; `SERVER` is denied on client and `.AudioTick` hooks; exclusive lifecycle hooks (`on_init`, `on_shutdown`, `on_state_save`, `on_state_load`, `on_config_reload`) allow both (except `CLIENT` on dedicated servers). Note that `g_mrt_slot_locks[slot]` (`rt_slot_is_multi_domain`) continues to serialize same-slot multi-domain hooks so existing `.Both` mods sharing state stay race-free.
- **Terrain-preview providers (`Core` `23`, `WorldRead` `60`, `terrain_preview: true`):** `.Gen` mods opt in with `terrain_preview: true` in `marrow.blood` (requires `.Gen` at parse, preflight, codegen, and load time; `BMF1` bit `8`, `MRT_SLOT_FLAG_GEN_PREVIEW = 8`) and define `pub fn on_terrain_preview(req: marrow.TerrainPreviewReq, cfg: [u8], base: [u8]) -> Vec<u8>` (optionally `needs { marrow.JobCtx }`). `Core.terrain_preview_config` (server-only, up to `64` `replace_dims`, `16 KiB` `cfg`) updates a deterministic `config_hash` queried via `WorldRead.terrain_preview_info(dim)` (server-only). Completed `WQ_KIND_TERRAIN_SAMPLE` responses pipe asynchronously through active providers in `.clot` `SECT_TOPO_ORDER` via `BMOD_OP_TERRAIN_PREVIEW = 9` on the `#366` worker pool using runtime-owned internal jobs (`msys_jp_*_internal`, invisible to `Core.job_*`). `PREVIEW_CFG_FLAG_REPLACE_DIM` sends internal `MWQ1_TERRAIN_FLAG_SKIP_VANILLA` (`0x8000_0000`) to skip vanilla `ChunkGenerator` and passes an empty `base`; `seed` stays strictly server-side and never reaches `WorldQueryDone`, `world_query_take`, or clients.
- **Extended hooks (`BMOD_OP_EXT_HOOK = 10`, `.PlayerDeath`, `.PlayerRespawn`, `.EntityEvent`):** Mods declare `.PlayerDeath` and `.PlayerRespawn` inside `hooks: [...]` (server-only, requiring `.WorldRead` in solver, preflight, codegen, and `.bmod` load). They consume zero canonical `HOOK_*` bits (keeping `HOOK_ACTIVE_COUNT = 48`, `BMOD_DISPATCH_SLOT_SHIFT = 48`, `ABI_SCHEMA_HASH`, and `SDK_SCHEMA_HASH` unchanged, with full ABI v4 compatibility). Opted-in slots advertise `BMF1` bit `16` (`BMOD_SLOT_FEAT_EXT_HOOKS`) and answer `bmod_entry(0, 5, (word << 16) | slot_off)` with `BMH1` (`0x424D_4831_0000_0000 | mask_word`). The runtime sets `EXT_HOOK_ACTIVE_BIT` (`1 << 62`) in `HF_ACTIVE_HOOKS_MASK` when any slot subscribes; the host writes a 72-byte `MPL1` little-endian record into `HF_COMBAT_LOOT_MAILBOX` (saved and restored with zero allocation) and calls `marrow_dispatch(frame, EXT_HOOK_DISPATCH_TAG | ext_hook_id)`, which invokes `BMOD_OP_EXT_HOOK = 10` with server-scoped capabilities and passes decoded `marrow.PlayerDeathEvent` / `marrow.PlayerRespawnEvent` (`packages/sdk/player_life.blood`) directly to `on_player_death` / `on_player_respawn`. `.EntityEvent` (`EXT_HOOK_ID_ENTITY_EVENT = 3`, bit `2`, `EventContext.hook_id = 1003`, server-only, requires `.WorldWrite`) invokes 0-arg `on_entity_event()` for `MarrowEntity` hurt, death, permanent removal, and save/chunk load using `HF_COMBAT_LOOT_MAILBOX` (saved and restored in `finally`), puts the kind (`1..4`) in `EventContext.flags` bits `24..27`, defers queued commands until `MarrowEntity.hurtServer` finishes, and caps handler-queued `CMD_APPLY_DAMAGE` records at `16` per server command drain (`ENTITY_EVENT_DAMAGE_LIMIT`). `.BlockInteractCommitted` (`EXT_HOOK_ID_BLOCK_INTERACT_COMMITTED = 19`, bit `18`, `EventContext.hook_id = 1019`, server-only, requires `.WorldRead`) invokes 0-arg `on_block_interact_committed()` via a 64-byte `MBI1` (`0x3149_424D`) record in `HF_COMBAT_LOOT_MAILBOX` (saved and restored in `finally`) only after every `.BlockInteract` pre-hook allowed the click and `BlockState.useItemOn` or `BlockState.useWithoutItem` returned `consumesAction() == true` inside `ServerPlayerGameMode.useItemOn`; it marks a changed section dirty, synchronously flushes and drains `ChunkIngestRing` (even while `HOOK_TERRAIN_DRAW` is active), stages `Core.event_hit()`, sets `EV_FLAG_COMMITTED`, and treats `Core.cancel_event()` as a no-op.
- **Steady client audio tick (`BMOD_OP_AUDIO_TICK = 11`, `.AudioTick`):** Mods declare `.AudioTick` inside `hooks: [...]` (zero canonical `HOOK_*` bits, zero new top-level `Mod` fields, `ABI_SCHEMA_HASH` and `SDK_SCHEMA_HASH` unchanged) and define `pub fn on_audio_tick(dt_ms: u32)`. Opted-in slots advertise `BMF1` bit `32` (`BMOD_SLOT_FEAT_AUDIO_TICK`). On a connected client with at least one active, enabled, non-quarantined subscriber, the runtime sets `AUDIO_TICK_ACTIVE_BIT` (`1 << 61`) in `HF_ACTIVE_HOOKS_MASK` and runs a dedicated 4 MiB-stack C11 timer thread in `packages/runtime/c/rt_slot.c` (default `20` ms, configurable `10..=20` ms via `marrow.audio.tick_ms`; high-resolution waitable timer on Windows, monotonic `pthread_cond_timedwait` on Linux, `pthread_cond_timedwait_relative_np` on macOS). It runs under domain `2` (`g_mrt_domain_locks[2]`, acquired non-blocking) extending the strict total lock order `domain 0 -> domain 1 -> domain 2 -> g_mrt_slot_locks[slot] -> g_mrt_lock -> g_mrt_audio_ctl_lock`, never holds `g_mrt_lock` across `bmod_entry`, isolates `HostBridge` per-call fields via `parked_ctx: [DomainCallCtx; 3]`, enforces the strict `Core` (safe subset) / `Audio` / `Mic` / client `Net` allowlist in both `mrt_svc_forward` and `mrt_svc_dispatch`, flushes `MAU1` and drains `MAM1`/`MLN1` every tick, and stops/joins cleanly on disconnect, last-subscriber removal, reload, quarantine (3-in-60s), and `rt_shutdown`. On the JVM side, `HostCoreRuntime` spawns a zero-tax 10 ms `marrow-audio-pump` daemon thread only while `AUDIO_TICK_ACTIVE_BIT` is set and connected, pumping `MarrowOpenAlAudio.pumpOffThread()`, `Mc264LossyNet.pumpClientOffThread()`, and `flushClientC2sOffThread()` (serialized with `handleClientNetSendCommand` via `c2sDrainLock`, using render-thread-snapshotted `Connection` and category volumes without touching `Minecraft` off-thread).
- **State, events, and interop:** Typed `StateLease<T>`, `BlockEvent`, `CommandEvent`, `CombatEvent`, `EventOutcome`, `DamageOutcome`, and `CraftInput`/`CraftOutput` live in `packages/sdk/state.blood`. `PortBus` uses open namespaced `u64` domains (`marrow.port_domain_id`). Item metadata uses `packages/game/component` (`ComponentInternTable`, `MCP1`).
- **`.bmod` vtable ABI v4 (`packages/core/abi_vtable`):** `ABI_VTABLE_MAGIC = 0x4D56_5431` (`"MVT1"`), `ABI_VTABLE_VERSION = 4`, `BmodHeader = 88 B`, `MarrowServiceVtable = 200 B`. `fn_log_call` (`48`) and `fn_alloc_scratch` (`56`) sit in the fixed 64-byte header; service trampolines append at `64 + 8 * svc_id`. `loader.blood` validates `SDK_SCHEMA_HASH` with append-only `SDK1` prefix compatibility (see `VERSIONING.md` Section 2.4).

---

## 5. Runtime, CLI & JDK 25 FFM Host

- **Runtime (`packages/runtime`):** 1024-slot loader, 3-traps-in-60-seconds per-slot quarantine (preserving saved state across reload), `_Thread_local` 8-byte-aligned `g_mrt_scratch`, per-side `mrt_domain_try_enter`/`leave` locks and `MRT_SLOT_COUNT = 16` lazily boxed `std.Box<T>` handle slots in `rt_slot.c` (including `SLOT_CACHE_STORE = 8`, `SLOT_TIMELINE = 9`, `SLOT_PACK_SWAP = 10`, `SLOT_WORKBENCH = 11`, `SLOT_SIM_SINK = 12`, and `SLOT_PORT_TELEM = 13`, keeping stack frames bounded per `BLD-042`), 3-frame `12 MiB` (`3 x 4 MiB`) shared-memory `MRHI` arena (plus persistent `mrhi_scratch` buffer), and `MRHI` v1 command emission. No OpenGL linking.
  - **Pack swap & `cdylib` budget:** `dynload.c` tracks cumulative loaded Blood `--cdylib`s atomically (never unloaded, `BLD-001`; warn/hard/OS limits: macOS `192/320/512`, Linux `384/640/1024`, Windows `1024/2048/4080`). `pack_swap.blood` checks the budget before teardown, drives full-pack and single-mod swaps, keeps an 8-revision `ModRevRing` (`MOD_REV_RING_CAP = 8`) for rollback, and preserves existing `def_id`s on mid-world `APPEND_ONLY` `MCNT` loads via `AppendDefTable`. `cfg_overlay.blood` applies firewalled server config overlays without touching local `config/<mod>.bcfg`.
  - **`SimCmdSink` & timeline (`sim_sink.blood`, `timeline.blood`):** `HostBridge.sim_cmd_mode` switches between `SIM_CMD_LIVE` (`0`, zero-tax), `SIM_CMD_COALESCE` (`1`, folds outbound commands for up to `576,000`-tick catch-up/fast-forward and flushes at most `512` records / `48 KiB` per `flush_step` in dependency order), and `SIM_CMD_FORECAST` (`2`, suppresses egress and records undo entries for dry-run forecasts). `SnapshotStore` retains up to `32` in-memory snapshots (`64 MiB` cap), paired with `Mc264TimelineSidecar` and singleplayer `<world>/data/marrow/timeline.bcfg`.
  - **Built-in native UI (`builtin_ui.blood`):** Renders under `owner_mod = "marrow"` (`mod:marrow/*` in `GET /tree`): Factory X-Ray HUD (`xray.*`, hidden under `F1`), modal Mod Workbench `0xFF01` (`wb.*`, `/mod`), and modal Timeline / Catch-Up `0xFF02` (`tl.*`, `/marrow timeline`). Both modal screens stay visible under `F1` so the cursor is never trapped.
- **Headless agent (`packages/agent/agent`):** Loopback HTTP/1.1 server on `127.0.0.1` (optional fixed port via `-Dmarrow.agent.port` / `--agent-port`) with a per-run 256-bit Bearer token in `<gameDir>/.marrow/control.json`, `401`/`403` auth/origin firewall, `GET /state`, `GET /tree`, `GET /screenshot` (native `Renderpearl` PNG readback), `GET /xray`, `GET /timeline`, `POST /act`, `POST /config`, `POST /wait`, `POST /record/*`, `GET /trace/export`, `POST /mod/workbench/heartbeat`, `GET`/`POST /mod/jobs*`, `POST /pack/{load,rollback,unload}` (mutating workbench/pack routes require `dev_mode && local_singleplayer && !remote_session`, returning `403` otherwise), and stdio MCP via `marrow mcp`. Canonical deterministic seed: `0x6D6172726F77` (`120265299357559`, ASCII `"marrow"`).
- **CLI (`cli/`):** Single native binary exposing **50** subcommands (`registered_cli_subcommands()` in `cli/main.blood`), including `marrow fuzz` (headless `.clot` item-conservation fuzzer loading the runtime via `packages/engine/sys/c/rt_host.c` with subprocess recycling, fault injection, 3-pass `ddmin` shrinking, and cold-worker `--replay`), `marrow prop` (`9` suites including `storage`), `marrow sync --server-manifest` / `--verify-data-clot`, `marrow check --sandbox`, `marrow bench --sim`, and the `marrow dev --workbench` companion runner (keeping `.Process` and `.Env` out of `packages/runtime`).
- **Incremental fuse builds:** `marrow fuse --compile`, `marrow build`, and `marrow dev` cache the fused `.bmod` and auto-exported content `.clot` under `<cache>/fuse/v1/<key>` (OS cache directory, or `MARROW_CACHE_DIR`). When content export is enabled (default; skipped with `--no-export-content`), `fused_pack` exports each detected pure `register_content` / `build_*_clot` entry through additive CLI-only opcode `BMOD_OP_EXPORT_CONTENT = 13` (outside `AbiSchema.bmod_ops`, zero new exported C symbols, `caps: []`), and a short-lived `marrow fuse --export-content-worker` child process loads the already-built `.bmod` via `msys_dyn_load_slot_ex` (never calling `BMOD_OP_INIT`, `BMOD_OP_SHUTDOWN`, `FreeLibrary`, or `dlclose`) to harvest and wrap `MCNT` without a second `blood build`. `MARROW_FUSE_CACHE=0` disables the cache and `MARROW_FUSE_CACHE_MAX_BYTES` sets the LRU size limit (default 1 GiB). Keys hash every staged workspace file (sources, manifests, inner `.Path` deps, generated entry files, package C files), the resolved Blood binary and `std-store`, compiler arguments except `--db`/`-o` paths, `--allow-host-caps`, target platform/architecture, C toolchain and build-affecting environment variables (including `BLOOD_CC`, `CC`, `CFLAGS`, `LDFLAGS`, and `PATH`), `ABI_SCHEMA_HASH`, `SDK_SCHEMA_HASH`, `ABI_VTABLE_VERSION`, and CLI/wire version. Fuse staging copies all mod files except root `assets/`, `data/`, and `resourcepacks/` non-`.blood` files (`.blood` sources there are always kept), so editing a texture, model, recipe JSON, or built-in resource pack reuses Blood output while producing a byte-identical `.clot`. Blobs are stored content-addressed (`<blake3>`), written via `std.sys.Fs.write_atomic`, and checked on read (plus `.clot` header/digest checks for cached content exports); symlinks and non-key directories are never followed or evicted. Cache misses, missing/corrupt blobs, or write failures fall back to the normal uncached path and never fail a build; an unreadable staged file or unresolved Blood binary disables caching for that build, and the workspace tree is hashed once per build and reused for both phase keys. LRU eviction uses wall-clock timestamps and counts entries used by the current build toward the limit without removing them; if one entry alone exceeds the size limit it stays while active and is evicted by a later build.
- **Java host (`host/src/`):** Built with JDK 25 (`--release 25`) by `host/src/build-core.{sh,ps1}` into `marrow-agent-core.jar` and `marrow-bridge-core.jar` (**18** `*Test.java` suites). `FfmNativeBackend` binds `marrow_*` via `Arena.global()`. `ClassFileHooker` + `Mc264Hooks` apply verified `java.lang.classfile` hooks on unobfuscated Minecraft `26.4.1`. Direct-compiled typed classes in `host/src/mc264/` include `Mc264Adapter`, `MarrowBlock`, `MarrowItem`, `MarrowBlockItem`, `MarrowEntity`, `MarrowPayload`, `MarrowPackResources` (`VirtualPackV2`, `pack.mcmeta` format `129`), `RenderpearlWorldBridge`, `RenderpearlMrhiReplayer`, `RenderpearlBuiltinPipelines`, and `metal/*`. Generic atomic slot transfer lives in `ContainerTransfer`. `VersionPolicy` enforces `MMET` v1, `<world>/.marrow/pack.lock.json`, and `marrow:handshake` (`MHS1`, `200`-tick timeout).

---

## 6. Renderer & Site

- **Renderer:** `Renderpearl` / `MRHI` v1 (Vulkan on Windows/Linux, native Metal 3 `libmarrow_metal.dylib` on macOS), including the reserved `MRHI_HANDLE_PIPE_VFX_XRAY` (`0x4000_000B`, `RenderpearlWorldBridge.HANDLE_PIPE_VFX_XRAY`) pipeline for through-wall Factory X-Ray rendering. See [`RENDERPEARL_RHI.md`](RENDERPEARL_RHI.md).
- **Website (`site/`, `https://marrowmc.com`):** Deployed to Cloudflare Workers Assets (`marrowmc`) via manual `workflow_dispatch` on `.github/workflows/site.yml` (`@Hona` + `production` environment approval). Routes: `/`, `/download/`, `/changelog/` (rendered from root `CHANGELOG.md`), `/mods/`, `/packs/`, `/shaders/`, `/submit/`, `/playground/`, `/docs/` (Bloodline Markdown, `site/content/docs/`), `/api/`, `/llms.txt` (generated by `site/scripts/prerender.tsx`), and `/registry/v1/*.json` (generated from `MarrowMC/registry` by `site/scripts/gen_registry.ts`; served live by `site/worker.mjs` from `MarrowMC/registry`'s `feed/v1` branch with the bundled `dist` snapshot as fallback).
