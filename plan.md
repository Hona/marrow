# Marrow v3 Architecture Cut: Plan

Status: **In progress**
Default branch: `main`
Legacy archive branch: `archive/legacy-multi-version` (pinned at `9b5f0c51`, preserving `1.7.10`, `1.21.1`, `26.1.2`, Java 8, and JNI)
Target Minecraft version: `26.4.1` (latest stable, unobfuscated, JDK 25)
Versioning & release policy: [`site/docs/specs/VERSIONING.md`](site/docs/specs/VERSIONING.md) (permanent 3-layer SemVer, `stable`/`beta`/`nightly` channels, `latest` + `lts` MC tracks, `MMET` v1, `pack.lock.json`, `MHS1`)

## Goal

Use the move to Minecraft `26.4.1` to remove five full problem classes before external modders lock onto the API:

1. Java 8, JNI, `MVMAP`, reflection, and hand-rolled JVM bytecode emitters on an unobfuscated JDK 25 game.
2. Dual SDKs (v1 and v2), 4-way hand-written opcode marshaling, and silent capability-denial failures.
3. Ambient global events, manual `std.hot` mod-state boilerplate, and singleplayer-only APIs coupled behind one global runtime lock.
4. Mod-specific hooks (JEI, Ender IO, Mekanism, Vessel, Bloodstream) and closed interop enums inside core.
5. Heavy SDK kernel dependencies and temp-copy workspace staging caused by upstream Blood limitations.

## Execution Rules

- Commit and push directly to `main` after each verified milestone.
- Fetch and rebase onto `origin/main` before every push so parallel sessions (including `26.4.1` support and issue fixes) merge cleanly.
- Keep `main` compiling and passing targeted checks at every commit. No stubs, no silent fallbacks, no em dashes, no hardcoded local paths.
- Use a private Blood `--db` directory per run.
- Keep `.github/workflows/*.yml`, `host/src/build-core.ps1`, and `host/src/build-core.sh` on LF line endings.

## Milestones

### Phase 0: Archive and Plan
- [x] **M0.1** Push `archive/legacy-multi-version` at `6bcfd4e1` so `1.7.10`, `1.21.1`, `26.1.2`, and Java 8/JNI remain preserved.
- [x] **M0.2** Commit `plan.md` to `main`.

### Phase 1: Thin JDK 25 Host for `26.4.1`
- [x] **M1.1 Drop Java 8, JNI, and legacy `1.7.10` / `1.21.1` adapters.**
  - Delete `MinecraftAdapter17`, `Mc17PatchPlan`, `WorldIdMap17`, `MinecraftAdapter21`, `Mc21PatchPlan`, `VanillaChunkEntityAttrib21`, `JniNativeBackend`, and their dedicated test suites (`MinecraftAdapter17Test`, `MinecraftAdapter21Test`, `VanillaChunkEntityAttrib21Test`).
  - Move `FfmNativeBackend` from `host/src/main/java25/` into `host/src/main/java/com/marrow/hostcore/`.
  - Switch `host/src/build-core.ps1` and `host/src/build-core.sh` to `--release 25` only (remove `Multi-Release: true`, `--jni-only`, Java 8 fallback, and `MARROW_JAVA8_HOME`).
  - Update `.github/workflows/ci.yml` `host-java` job to JDK 25 only (keep `host/probe` compatible with JDK 25).
  - Fix remaining references in `HostCoreAgent`, `HostCoreRuntime`, `NativeBackend`, `Mc26PatchPlan`, and host tests, plus any JDK 25 `-Xlint:all -Werror` findings.
  - Exit check: `host/src/build-core.ps1` builds and passes all remaining host suites and `--self-test` on JDK 25.
- [x] **M1.2 Add JDK 25 `java.lang.classfile` hooker.**
  - Implement `ClassFileHooker.java` using the standard `java.lang.classfile.ClassFile` API (automatic `StackMapTable` generation, zero manual constant-pool or offset rewriting) with unit tests verifying `ClassFile.verify`.
  - Migrate active `26.x` hooks onto `ClassFileHooker`, then delete `ClassFilePatcherV2` and `McptLowerer` once no callers remain.
  - Exit check: `ClassFileHookerTest` passes and all active hook plans produce verified classfiles.
- [x] **M1.3 Direct-compiled `26.4.1` typed host adapter and proxies.** *(`SymbolTable`, `TransformCache`, all 7 reflective bridges, `packages/core/mappings`, `packages/core/patch`, and `marrow mvmap` deleted; `marrow fuse --mc 26.4.1` enabled; `Mc264Adapter` implements typed `ServerCommandListener` for `CMD_EXEC` [with `CommandResultCallback` logging, `#65`], `CMD_CHAT`, `CMD_SET_BLOCK`, `CMD_APPLY_DAMAGE` [`#58`], `CMD_CHUNK_FORCE`, plus `blockStateIdForName`/`blockNameForStateId` [`#62`]; remaining live `EntityMirror` streaming and `MCNT` auto-registration continue as `26.4.1` feature work)*
  - Rebase on `origin/main` first and merge with any parallel `26.4.1` work if it landed.
  - Add `MC_26_4_1` to `packages/core/wire` and regenerate `HostAbi.java` via `marrow abi-gen`.
  - Cache the SHA-1-verified official Mojang `26.4.1` `client.jar` (`c51ee711a01fe08367403248f57ab6be85b372ac`) and compile-only libraries outside git (`host/build/mc-cache/26.4.1/` or `MARROW_MC_JAR`).
  - Build `com.marrow.mc264` with `javac --release 25` directly against `26.4.1`: plain typed `MarrowBlock`, `MarrowItem`, `MarrowBlockItem`, `MarrowPayload`, `Mc264Hooks` (via `ClassFileHooker`), and `Mc264Adapter`.
  - Retire `ProxyBlockFactory`, `ProxyItemFactory`, `ProxyEntityFactory`, `MinecraftAdapter26`, `SymbolTable`, and `MVMAP` once `Mc264Adapter` reaches parity with the active host contract.
  - Wire `CMD_APPLY_DAMAGE` and `EntityMirror` streaming (ref `#58`) and log `CMD_EXEC` failures via `CommandSource` / `CommandResultCallback` (ref `#65`) on `Mc264Adapter`.
  - Expose live registry block name <-> `u32` `BlockState` lookup and logical player action/pose state on `Mc264Adapter` for the SDK v3 additions in M2.3 (ref `#62`, `#23`).
  - Exit check: `com.marrow.mc264` compiles cleanly with zero reflection against `26.4.1`, passes `ClassFile.verify` on every hooked class in the real `26.4.1` JAR, and passes host tests.
- [x] **M1.4 Remove dead JNI exports from Blood and C shims.**
  - Remove `packages/runtime/jni_exports.blood` and unused `Java_com_marrow_*` C11 JNI bridge code.
  - Exit check: C11 strict syntax check passes and `runtime` checks/builds cleanly.

### Phase 2: SDK v3 (Single, Schema-Generated, Fail-Loud, Side-Split)
- [x] **M2.1 Delete SDK v1 and unify on one clean service surface.** *(SDK v1 deleted; `*V2` suffixes dropped; `SDK_VERSION = 3`; `Gpu.texture_delete` merged into `Gpu.tex_destroy`; `player_pos`/`player_dim`/`close_screen` require explicit `player_id: u32` with `LOCAL_PLAYER_ID = 0`; client-only `gui_screen_open`/`gui_screen_id`/`set_clipboard`/`send_chat` moved from `Core` to `Ui` and `camera_pose` moved to `Gpu` so `Core` is pure `Common` without adding a 12th service; `player_selected_slot` stays `u64` for generational `EntityId` and `Core.cfg_get_str` stays read-only for mods without `.Save` or `.WorldWrite`)*
  - Remove legacy `Host`, `Ui`, `Gpu`, `World`, and `Data` services from `packages/sdk/lib.blood` and legacy `SimHost` (retain shared value types).
  - Migrate `packages/runtime/layers.blood`, `examples/*`, `cli/cmd_new_check.blood`, and tests off SDK v1.
  - Remove additive duplicates and signature mismatches: merge `tex_destroy` / `texture_delete`, align `player_selected_slot` to `u32`, drop `Core.cfg_get_str` in favor of `Save.cfg_get`, move client-only calls (`camera_pose`, `gui_screen_open`, `set_clipboard`, `send_chat`) out of `Core` into a `Client` service, and require explicit `player_id` on `player_pos`, `player_dim`, and `close_screen`.
  - Rename `UiV2`, `GpuV2`, `DataV2`, and `SimHostV2` to `Ui`, `Gpu`, `Data`, and `SimHost`; bump `SDK_VERSION` to `3`.
  - Exit check: `blood test` passes on `marrow` (SDK), `runtime`, and `examples/*`.
- [x] **M2.2 Fail loudly on denied or broken `.bmod` calls.**
  - Stop swallowing `SVC_ERR_DENIED`, `SVC_ERR_UNKNOWN_OP`, and `SVC_ERR_BAD_ARG` into `0` / `false` / `0.0` in `packages/sdk/bmod_layers.blood`.
  - Surface explicit error diagnostics / `SdkError` (trap or record and propagate on capability denial and ABI mismatch; return `Result` on recoverable host failures).
  - Exit check: SDK and loader tests prove denied and unknown opcodes fail loudly instead of returning silent defaults.
- [ ] **M2.3 Generate the entire SDK boundary from one schema.** *(in progress: `packages/core/wire/sdk_schema.blood` + `marrow abi-gen --out-sdk-opcodes` generates `packages/sdk/opcodes_gen.blood` for all 12 services / 160 opcodes; `FusedRuntimeInvoker` uses the thread-local 64 KiB scratch buffer; deprecated unsandboxed v1 `emit_fused_dispatch` is deleted; remaining: full codec/`bmod_layers`/`loader` dispatch codegen, and direct typed `provide`)*
  - Added read-only `Input` logical player action/view-angle queries (`ACTION_*`, `action_down`, `action_raw_down`, `action_just_pressed`, `view_angles`) and client-only `InputWrite` (`.InputWrite`, `action_set_held`, `action_click`, `turn_view`) with per-mod hold isolation and `Mc264Adapter` wiring (refs `#116`).
  - Extend `packages/core/wire/abi_schema.blood` and `marrow abi-gen` to declare all SDK services, methods, types, side (`Common`, `Client`, `Server`), and capability bits.
  - Generate `OP_*` tables, `vtable_proxy` codecs, `bmod_layers`, and `runtime` dispatch from the schema, enforced by `marrow abi-gen --check`.
  - Provide direct typed `provide` wiring for fused `.clot` packs (zero byte-marshaling) and keep the versioned vtable strictly for standalone `.bmod`s.
  - Add logical player action bindings on `Client`/`Input` (`jump`, `sneak`, `sprint`, `attack`, `use`, honoring the player's configured keybindings instead of raw GLFW codes) and server-side player movement/pose flags on `WorldRead` (`is_sneaking`, `is_jumping`, `on_ground`; shipped via `WorldRead.player_vitals` `PLAYER_FLAG_*` and `WorldRead.player_effects`, `#200`) for the M2.5 `Client`/`Server` split (ref `#62`).
  - Added client-only stateless read-only `marrow.Files` (`.Files`, `CAP_FILES = 1 << 15`, `SVC_FILES = 15`, 2 ops: `list`, `read`) confined to `<gameDir>/config/<mod_id>/` as an append-only ABI v4 service (16 services, 209 opcodes, `192 B` vtable), backed by symlink/junction-refusing `packages/engine/sys/c/files_ro.c` (`1 MiB` file cap, `1,024`-entry list cap, 64 KiB chunked `.bmod` transfer with stamp check) and in-memory `SimHost` helpers (ref `#262`).
  - Added `WorldWrite.entity_set_velocity` (`f32` velocity in blocks per tick, 16 services, 221 opcodes, `WorldWrite` 32 ops) with live `CMD_ENTITY_SYNC` velocity updates and `SimHost` `EntityWorld` storage (ref `#319`).
  - Added `WorldRead.entity_uuid`, `entity_custom_name`, `entity_item`, and `entity_item_details` (16 services, 225 opcodes, `WorldRead` 41 ops) backed by delta-tracked `EEX1` frames on `marrow.entity_mirror_ring` and `SimHost` helpers (ref `#329`).
  - Wired `WorldRead.raycast` to `MBF1` collision shapes, exported deduplicated per-state outline shapes (`MBF1_FLAG_HAS_OUTLINES`, `BlockStateBase.getShape`), and added `WorldRead.raycast_shapes` (`RAYCAST_COLLISION`, `RAYCAST_OUTLINE`, `RAYCAST_HIT_FLUIDS`, 16 services, 226 opcodes, `WorldRead` 42 ops) plus `SimHost` `sim_set_block_outline_boxes` (ref `#338`).
  - Added client-only vanilla screen text entry: `MenuWrite.menu_rename`, `Ui.sign_editor` / `Ui.book_editor`, and `InputWrite.sign_set_line` / `sign_done` / `book_set_page` / `book_done` (16 services, 233 opcodes, `Ui` 56 ops, `InputWrite` 9 ops, `MenuWrite` 5 ops; `ABI_SCHEMA_HASH` unchanged) with `MHD1_OP_SCREEN_EDITOR`, `MMA1_OP_RENAME`, `CMD_OPEN_SCREEN` bit 4, zero-reflection `Mc264ScreenText` hooks, and `SimHost` helpers (ref `#344`).
  - Added client-only `WorldRead.block_acks() -> (u32, u32)` (16 services, 234 opcodes, `WorldRead` 43 ops; `ABI_SCHEMA_HASH` unchanged) returning `(sent, confirmed)` from `BlockStatePredictionHandler` and `ClientLevel.handleBlockChangedAck` via `MWM1_OP_BLOCK_ACKS_SET` on `marrow.world_meta_ring` (gated on `CAP_WORLD_READ`, zero HUD ring usage, zero reflection, weak `ClientLevel` tracking, published after `drainClientChunkIngest`, denied on `.Server` hooks with `SVC_ERR_DENIED`) plus `SimHost` `sim_set_block_acks` (ref `#351`).
  - Added common `WorldRead.world_identity`, `dimension_name`, and `dimension_list` (16 services, 237 opcodes, `WorldRead` 46 ops; `ABI_SCHEMA_HASH` unchanged) with 56-byte `WorldIdentity`, `MWM1` ops `8..10` on `marrow.world_meta_ring` (also exposed internally via `rt_current_world_identity` for world-scoped caching), persistent `<worldDir>/.marrow/world_id` UUIDv4 with copy-vs-rename detection, optional 24-byte S2C `marrow:world_id` (`MWI1`, blocked from mod `Net`), BLAKE3 domain-separated remote/LAN/vanilla IDs (no raw seed, 40-tick `WORLD_ID_FLAG_HANDSHAKE_PENDING` window), `dimensionId` `-1/0/1` collision guard (`^ 0x4000_0000`), `ClientPacketListener.handleLogin`/`handleRespawn` tail hooks, and `SimHost` helpers (ref `#368`, `#358`).
  - Added client-only persistent distant-terrain LOD rendering and GPU memory reporting: `Gpu.lod_upsert`, `lod_remove`, `lod_set_visible`, `lod_clear`, and `memory_info` (16 services, 242 opcodes, `Gpu` 30 ops; `ABI_SCHEMA_HASH` unchanged; `OP_GPU_TERRAIN_REGION_SUBMIT` left untouched/fail-closed) with 80-byte `LodRegionDesc`, 84-byte `GpuMemoryInfo`, zero-alloc 16-byte `LodVertex16` pack/unpack and signed octahedral normal helpers, lazy 32 MiB `marrow.lod_cmd_ring` (`MLD1`, strict FIFO, `LOD_BUSY` backpressure, 8 KiB control reserve) and 64 KiB `marrow.gpu_meta_ring` (`MGM1` op `1`), `Mc264LodRenderer` (64 MiB `TlsfAllocator` heaps, 3-frame deferred-free ring, 16 MiB/frame upload budget, shared sequential `u32` quad IBO, `f64` camera-relative 32-byte instances, reversed-Z 6-plane CPU frustum cull, `drawIndexedIndirect`/`drawIndirect` with direct fallback, `LevelRenderer.lambda$addMainPass$0` hooks, precompiled `lod_v16.{vert,frag}` SPIR-V), throttled Vulkan VMA and optional Metal 3 `msys_mtl_memory_info` queries, and `SimHost` helpers (ref `#359`, `#358`, `#356`).
  - Added paced, cancellable, policy-gated bulk networking on `marrow.Net` (`bulk_subscribe`, `peer_has_channel`, `bulk_send_player`, `bulk_send_server`, `bulk_cancel`, `bulk_poll`, `bulk_take`, `link_stats`, `bulk_policy`, `share_allowed`; 16 services, 252 opcodes, `Net` 14 ops; `ABI_SCHEMA_HASH` unchanged) over optional `marrow:bulk` (`MBL1`, `32 KiB` S2C / `16 KiB` C2S auto-fragmentation, up to `4 MiB` S2C / `256 KiB` C2S, zero-reflection `Connection` writability hooks, token buckets, fair round-robin, priority, MSPT guard, C2S flood defense, hard-enforced `marrow.net.bulk.*`, cooperative `marrow.share.*`) and lazy `8 MiB` `marrow.bulk_net_{tx,rx}_ring` (`MBN1`) with isolated client/server state for LAN hosts and `SimHost` helpers (ref `#369`, `#358`).
  - Added `Common` background job pool on `Core` (`job_submit`, `job_cancel`, `job_poll`, `job_take`, `job_stats`, ops `18..22`; 16 services, 257 opcodes, `Core` 22 ops; `ABI_SCHEMA_HASH` unchanged) with `has_jobs: true` manifest opt-in (`BMOD_OP_JOB = 8`, `BMF1` per-slot feature query, `MRT_SLOT_FLAG_HAS_JOBS = 4`), in-module `marrow.JobCtx` (`cancelled`, `set_progress`), `SLOT_JOB_POOL = 2` (`job_pool.c`, 4 MiB stacks, below-normal/utility OS priority, DRR across mod slots, priority min-heap per slot, `1024` queued/mod, `16 MiB` max I/O, `128 MiB`/mod and `512 MiB` global budgets, `marrow.jobs.threads` and `marrow.jobs.mod.<id>.max_threads`), `_Thread_local g_mrt_in_job_worker` vtable denial, split `hook_refs`/`job_refs` in `dynload.c` with bounded wait and detach (`200 ms` reload/retire, `1000 ms` shutdown), dim/world auto-cancel, main-thread trap drain into 3-in-60 quarantine, and deterministic `SimHost` job helpers (ref `#366`, `#358`).
  - Added live registry block-state facts, collision boxes, sorted-property name <-> `u32` `BlockState` ID lookup, per-slot break ticks, and bulk box reads (`WorldRead.block_facts`, `block_boxes`, `block_state_name`, `block_state_id`, `block_break_ticks`, `get_blocks`, `15` services / `196` opcodes) backed by one-time off-heap `MBF1`/`MTL1` snapshots and `MEM1_FLAG_HAS_PLAYER_MINING` in `Mc264Adapter`, plus `ChunkMirror.set_state_fluid` wiring and remote-client vanilla tag publishing (ref `#228`, `#62`, `#23`).
  - Add `WorldRead.entity_get` (plus inline `entity_pos`, `entity_look`, `entity_health`, `entity_type`), `WorldRead.entity_raycast`, `WorldWrite.entity_set_velocity`, `WorldWrite.entity_set_fire`, and `WorldWrite.entity_set_mesh` alongside the next `SDK_SCHEMA_HASH` generation pass (ref `#101`).
  - Added additive `MCNT` `MSET` entity seats and `no_sneak_dismount` (`ENT_NO_SNEAK_DISMOUNT`), `MarrowEntity` yaw-rotated passenger attachment points and `Player.wantsToStopRiding` veto, append-only `WorldRead.entity_passengers` / `rider_input` and `WorldWrite.entity_mount` / `entity_dismount` / `entity_set_pose` (13 services, 174 opcodes), `MEM1` rider-input/passenger mirroring, `CMD_ENTITY_SYNC` riding/pose sub-flags, and cancellable `MarrowEntity.mobInteract` dispatch on `HOOK_ITEM_ACTION` with `EV_FLAG_ENTITY_INTERACT` (ref `#159`).
  - Added client open-menu reads on `marrow.Ui` (`menu_info`, `menu_slots`, `menu_carried`, `menu_data`, `menu_offers`) and client-only `marrow.MenuWrite` (`.MenuWrite`, `menu_click`, `menu_button`, `menu_place_recipe`, `menu_select_trade`) backed by `MMN1`/`MMA1` `DualSpscRing`s in `Mc264Adapter`, including `MerchantMenu` trade offers and selection (ref `#123`).
  - Added append-only item-stack detail reads on `marrow.WorldRead` (`player_item_details`, `player_item_enchantments`, `player_item_text`, Common) and `marrow.Ui` (`menu_item_details`, `menu_item_enchantments`, `menu_item_text`, Client) for durability, names, lore, enchantments (including `STORED_ENCHANTMENTS`), base potions, and written/writable books (`15` services / `206` opcodes), backed by lazy, capability-gated, change-tracked `MID1` v1 `DualSpscRing`s in `Mc264ItemDetails` (ref `#255`).
  - Added client-only 48 kHz mono `i16` PCM `marrow.Audio` (`.Audio`, `SVC_AUDIO = 13`, 5 ops) and `marrow.Mic` (`.Mic`, `SVC_MIC = 14`, 5 ops) as append-only ABI v4 services (15 services, 185 opcodes, `184 B` vtable), backed by `MAU1`/`MAM1` `DualSpscRing`s and direct-typed OpenAL/`ALC11` in `MarrowOpenAlAudio` with headless no-capture guards and optional `-Dmarrow.mic.wav` fixture playback (ref `#192`).
  - Exit check: `marrow abi-gen --check` passes with zero drift; SDK and runtime loader tests pass.
- [ ] **M2.4 Typed runtime-owned mod state and typed event arguments.** *(in progress: `packages/sdk/state.blood` provides `StateLease<T>`, `state_claim`/`state_try_claim`/`state_init`/`state_release`/`state_drop`, `EventOutcome`, `DamageOutcome`, `BlockEvent`, `CommandEvent`, and `CombatEvent`; all 6 `examples/*` are now migrated with zero `std.hot.*` calls in `v2.blood`; remaining: codegen-owned `State` and typed event hook args in `manifest/codegen.blood`)*
  - Update `packages/core/manifest/codegen.blood` and `packages/sdk` so the generated entrypoint shim owns each mod's `State` (removing per-mod `std.hot.try_box_*` and `state_handle_get`/`set` boilerplate).
  - Pass typed event structs into hooks and return `EventOutcome`, replacing ambient `Core.event_context()`, `Core.cancel_event()`, `Core.combat_info()`, and `WorldWrite.set_damage_out()`.
  - Migrate `examples/*` to the typed state and event contract.
  - Exit check: `manifest`, `sdk`, `runtime`, and `examples/*` tests pass; `marrow fuse` builds the examples cleanly.
- [ ] **M2.5 Split `Client` and `Server` runtime instances.** *(in progress: `g_mrt_scratch` is `_Thread_local`, per-side `mrt_domain_try_enter`/`leave` locks exist in `rt_slot.c`, and `manifest.hook_allowed_svc_mask` now enforces strict `Client`/`Server` side scoping both at compile time in all 3 `codegen.blood` emitters [schema-checked against `wire.canonical_abi_schema` and `wire.canonical_sdk_schema`] and at runtime around `BMOD_OP_DISPATCH` in `loader.blood`; all 6 `examples/*` including `ember` are now side-pure; splitting `RuntimeCore` into separate client/server instances is deferred until a shared `ContainerSession` C2S/S2C protocol replaces the `pending_srv_*` queues in the 5 ported mods and `ember`)*
  - Replace the single process-wide `g_mrt_lock` and global 64 KiB scratch buffer in `packages/runtime/c/rt_slot.c` with per-instance locks and buffers.
  - Run `Client` and `Server` as independent runtime instances even in singleplayer, communicating only through `Net`.
  - Exit check: C11 strict check and `runtime` concurrency/ring tests pass with independent client and server instances.

### Phase 3: Evict Mod-Specific Hooks and Open Generic Contracts
- [x] **M3.1 Remove mod-specific constants from `VirtualPackV2`.**
  - Delete hardcoded `enderio:*` and `mekanism:*` model/texture fallbacks from `VirtualPackV2.java`; move upstream-JAR asset normalization into `packages/agent/importer` at build time.
  - Exit check: `VirtualPackV2Test` and `importer` tests pass; zero mod namespaces remain in `VirtualPackV2.java`.
- [x] **M3.2 Replace `VanillaJeiTransferBridge` and add stateful recipe hook.** *(`VanillaJeiTransferBridge` deleted; generic `ContainerTransfer` + `ContainerTransferTest` and SDK `CraftInput`/`CraftOutput` landed; host-side `26.4.1` recipe-evaluator hook wiring tracks with `Mc264Adapter`)*
  - Replace JEI-specific `marrow:jei_utility` / `JUT1` / `JUT2` code in `hostcore` with a generic server-side container slot-transfer contract.
  - Add a first-class stateful / crafting-remainder recipe hook to the SDK so custom serializers do not stall in `VirtualPackV2.getRaw`.
  - Exit check: host and SDK tests pass; zero `jei` references remain in `host/src/main`.
- [x] **M3.3 Open `PortBus` to namespaced resource domains.**
  - Replace the closed 4-value `u8` `PORT_DOMAIN_*` enum with namespaced `u64` domain hashes, keeping well-known constants for `marrow:item`, `marrow:fluid`, `marrow:energy`, and `marrow:chemical`.
  - Exit check: `sdk`, `world_mirror`, `runtime`, and `VanillaPortBusBridgeTest` pass, including a custom third-party domain test.
- [ ] **M3.4 Evict `Vessel` and `Bloodstream` remnants from core.** *(in progress: `shader_drawer.blood`, `VesselMmdl2Exporter`, `VesselSectionCompileDelegate`, `VesselRuntime`, `ShaderGbufferBridge`, `ShaderShadowPassDriver`, and `NativeShaderBridge` are deleted; `HostCoreRuntime` is now free of `Vessel`/`Bloodstream` config keys and method names [`shader.old_lighting_disabled`, `terrain.shaded_mdi`, `isResourceReloadActive`, `isTerrainDrawActive` on `HOOK_TERRAIN_DRAW`]; remaining: `HOOK_VESSEL_*` legacy aliases in `wire`/`manifest`, `packages/core/glsl` [still imported by `packages/engine/gpu` and `MarrowMC/bloodstream`], and `RuntimeCore.shader_host`)*
  - Remove `packages/runtime/shader_drawer.blood` and the `bloodstream.host_drawer` string-flag IPC; replace `hud.hidden` config IPC with a typed `Client` call.
  - Move `VesselMmdl2Exporter`, `VesselSectionCompileDelegate`, `ShaderGbufferBridge`, `ShaderShadowPassDriver`, `NativeShaderBridge`, and `packages/core/glsl` out of core behind a minimal `Renderpearl`-aligned RHI / host-extension contract.
  - Bridge `Gpu.mesh_upload_v32`, `texture_upload_rgba8`, `mesh_set_texture`, and `mesh_draw_instanced` into `mrhi_emit.blood` and `RenderpearlWorldBridge` (`HANDLE_PIPE_V32_OPAQUE`) for `EntityDef.model_id` / `mesh_id` (ref `#101`).
  - Exit check: zero `bloodstream` or `vessel` coupling remains in `host/src/main` or `packages/runtime`; host and runtime tests pass.
- [ ] **M3.5 Shrink `packages/sdk` kernel and clarify `packages/game` surface.** *(in progress: dropped `math` and `mesh` deps from `packages/sdk` by moving `FACE_DOWN..FACE_NONE` into `prim`; external-repo audit confirmed `thermo` is used by `MarrowMC/mekanism` and `world_pool` by `mekanism`/`enderio`/`refinedstorage`/`laserio`, so both stay as opt-in libraries; remaining: `combat` and `ai.EntityWorld` are used only by `SimHost` inside `packages/sdk`, and `theme` [dep: `prim` only] provides `ThemeTokens` for `Ui.tokens()`)*
  - Move minimal shared IDs (such as `EntityId`) into `prim` and remove `combat`, `ai`, `theme`, and `mesh` from `packages/sdk/package.blood`.
  - Keep `packages/game/*` as opt-in libraries outside the core SDK ABI; audit zero-consumer packages (`thermo`, `world_pool`) against external `MarrowMC/*` repos before removing or relocating.
  - Exit check: `marrow check .` passes with zero DAG violations and a smaller `packages/sdk` dependency set.
- [ ] **M3.6 Player and First-Person Rendering Contract on `Renderpearl` `MRHI`.**
  - Expose `Gpu.player_rig_pose` (backed by `PlayerModel.setupAnim`) so mods can read and drive third-person player limb poses without bytecode patching (ref `#101`).
  - Expose `Gpu.set_player_render_mask` (backed by `AvatarRenderState` / `LivingEntityRenderer.submit`) to toggle vanilla body-part visibility cleanly (ref `#101`).
  - Expose `Gpu.set_first_person_arms` (backed by `FirstPersonHandsAndItemsRenderer` and a post-hand `MRHI` pass) for custom first-person sleeves, gauntlets, and held visuals (ref `#101`).
  - Exit check: `com.marrow.mc264` passes `ClassFile.verify` on the hooked renderer classes, and `marrow abi-gen --check` passes with zero drift.

### Phase 4: Upstream Blood Toolchain, E2E Probes, and Docs Sync
- [ ] **M4.1 External workspace dependencies in Blood (`BLD-006`).** *(checked upstream `docs/guide/packages.md`: Blood `0.0.21` supports `.Git { url, tag | branch | rev, path? }` + `blood pkg lock` with workspace siblings following the commit; `.Path` remains workspace-internal; switch external mod repos to `.Git` or add out-of-workspace `.Path` upstream once on `0.0.21+`)*
  - Open a PR on `anomalyco/blood` (or `anomalyco/blood-private`, whichever is canonical) to support external `path:` / package dependencies in `workspace.blood`.
  - Once released, retire `stage_sdk_and_mods_workspace` temp-copy staging in `cli/util.blood`.
- [ ] **M4.2 Safe `--cdylib` unload in Blood (`BLD-001`).** *(tracked upstream as `anomalyco/blood#2472` with full `compiler/llvm/ffi/cdylib_embed.blood` root cause; requires `blood 0.0.21+` bootstrap to build and test a fix PR)*
  - Open a PR upstream to unregister the runtime TLS destructor (`FlsFree` / `pthread_key_delete`) on library unload.
- [ ] **M4.3 Live world probes (`BLK-028`) and docs sync.** *(in progress: `agent.world_probe_json` + `Mc264Adapter.publishWorldProbe` wired; `AGENTS.md`, `MARROW_ARCHITECTURE.md`, `BLOCKERS.md`, `README.md` SDK v3 / JDK 25 sections, and `site/src/data/guides/{start,architectureExtra}.ts` synced; remaining: live `26.4.1` inventory/port probes and full `README.md` status-table / `site/` historical-copy pass)*
  - Expose blocks, inventories, and ports in `GET /state` for live E2E assertions.
  - Update `AGENTS.md`, `site/docs/specs/MARROW_ARCHITECTURE.md`, `README.md`, and `site/` guides to match JDK 25 `26.4.1` and SDK v3, then deploy `marrowmc.com`.
  - Follow-ups from `#157` (steps 4 and 5): surface a `test host only` badge in `site/src/pages/ApiPage.tsx` (via `marrow docs --site-schema` and `site/scripts/gen_docs.ts`) from `wire.HostStatus.SimOnly`, and add a live `mc-driver` smoke mod that calls every wired SDK function once on `26.4.1` and reads back the result.
