# Wave 5 Master ABI & Workspace Lock (`WAVE5_MASTER_ABI.md`)

> **Status:** historical wave spec (superseded by `MARROW_ARCHITECTURE.md` and live code). For the live ABI schema (`0xDDF946659267068C`), `Tier 0..7` (`68` packages), unified multi-release `host-core`, and `packages/game/component` (`ComponentInternTable` / `"MCP1"`), see `MARROW_ARCHITECTURE.md` and `packages/core/wire/abi_schema.blood`.
> **Original Wave 5 Mandate (Zero Fallbacks):** Wave 5 ABI lock resolving colliding slot numbers, hook bits, opcodes, `HostFrame` offsets, GPU layouts, SDK signatures, and package tiers across `site/docs/specs/WAVE5_*.md`. Marrow is a **100% standalone mod loader** targeting **unmodified vanilla Minecraft only** (zero Forge, NeoForge, Fabric, Quilt, Sodium, Iris, Mixin, ASM, or LWJGL3ify hooks or fallbacks).

---

## 1. Canonical `.clot` Directory Slots `0..15` (`packages/core/pack`)

`HEADER_BYTES = 64` (`0x000..0x03F`) and `DIR_BYTES = 256` (`0x040..0x13F`, `16 × 16 B` `DirSlot`) remain `320 B` (`HEADER_AND_DIR_BYTES`). `verify_header` accepts `section_count in 10..=16` (preserving Wave 1–4 `.clot` compatibility). Variable-length UTF-8 strings, `.ogg` streams, normalized `MNBT` structure slices, and raw VBO/IBO buffers reside at `64 B`-aligned offsets in `SECT_DATA_ARENA` (`9`).

| Slot | Constant | Magic / Stride | Canonical Contents & Reconciliation |
|---:|---|---|---|
| `0` | `SECT_MOD_TABLE` | `32 B` `ModEntryView` | *(Unchanged)* Mod ID/version arena spans, `side`, `flags`, `caps_mask`, `hooks_mask`. |
| `1` | `SECT_TOPO_ORDER` | `u16` LE array | *(Unchanged)* Deterministic lexicographic Kahn topological execution order. |
| `2` | `SECT_HOOK_TABLES` | `64 × 8 B` + `u16[]` | *(Index unchanged; `HOOK_TABLE_COUNT` upgraded `20 -> 64`, `512 B` header)* Reader inspects `DirSlot.elem_count` (`20..=64`). |
| `3` | `SECT_CAP_BITMAP` | `u64` LE array | *(Unchanged)* Per-mod capability bitmasks verified against `Pack.allow_caps`. |
| `4` | `SECT_ASSET_VFS` | `32 B` SoA (`xxh64`) | *(Unchanged)* Sorted `(hash, path_off, path_len, data_off, data_len, flags)` for `.ogg`, `sounds.json`, `.ttf`, and synthesized vanilla datapack JSONs. |
| `5` | `SECT_BIN_TABLES` | Tagged `16 B` dir | *(Unchanged slot)* Legacy Wave-1 v1 compat (retired `packages/game/sim`, `BLK-012`) + `"MIDX"` (`u32` lexicographic permutation over `SECT_ASSET_VFS` paths for `PackResources.listResources`) + `"MSND"` sound-event table. |
| `6` | `SECT_CLASS_PATCHES` | `28 B` SoA (`xxh64`) | *(Unchanged)* Pre-patched vanilla JVM `.class` blobs + `orig_xxh64` verification digests. |
| `7` | `SECT_TEX_ATLAS` | `16 B` hdr + `u64[]` | *(Unchanged)* Shelf-packed RGBA8 block/item atlas (`4` mips, `1px` extruded bleed), `512×512` `uKitAtlas`, and Page-1 MSDF `uFontAtlas`. |
| `8` | `SECT_SHADER_CACHE` | `28 B` SoA (`xxh64`) | *(Unchanged)* Precompiled `#version 330 core` GLSL sources and driver program-binary blobs. |
| `9` | `SECT_DATA_ARENA` | `64 B`-padded pool | *(Unchanged)* Shared immutable byte pool referenced by sections `0..15`. |
| `10` | `SECT_CONTENT_DEFS` | `"MCDF"` `0x4644434D` | `32 B` hdr + `BlockDef` (`32 B`), `ItemDef` (`32 B`), `FluidDef` (`32 B`), `ChemicalDef` (`32 B`), `MaterialHint` (`16 B`), and sorted `TagDef` (`16 B`) + `tag_members: [u32]` CSR. |
| `11` | `SECT_RECIPE_GRAPH` | `"MRCP"` `0x5043524D` | `v2` `64 B` hdr + `RecipeNode` (`32 B`), `IngredientSlot` (`16 B`), `OutputSlot` (`16 B`), tag-expanded `csr_by_output` / `csr_by_input`, and frozen `text.TrigramIndex` (`packages/core/text`). |
| `12` | `SECT_MODELS_PACK` | `"MMDL"` `0x4C444D4D` | `ModelEntry` (`24 B`), static chunk `BakedQuad` (`32 B`), 47-tile `CTM` descriptors, `DynMeshSlice` (`16 B` -> `MeshVertex` + `u16` indices), `.bmesh` skeletal rigs, and `AnimStripRec` (`16 B`). |
| `13` | `SECT_LOCALIZATION` | `"MLOC"` `0x434F4C4D` | `16 B` hdr + `LocaleDir` (`16 B`) + per-locale sorted `key_hashes: [u64]` & `(arena_off: u32, len: u16, flags: u16)` UTF-8 spans. |
| `14` | `SECT_ENTITIES_COMBAT` | `"MECB"` `0x4243454D` | `8 × 16 B` sub-table directory: `MENT` (`EntityDef` `64 B` + `AiNode` `16 B`), `MITM` (`ToolStats`/`ArmorStats`), `MENC` (`EnchantmentDef`), `MEFF` (`EffectDef`), `MDMG` (`DamageTypeDef`), `MLOT` (`LootTableDef`/`LootInjectorDef`), `MADV` (`AdvancementDef`). |
| `15` | `SECT_WORLDGEN_DIMS` | `"MWGN"` `0x4E47574D` | Postfix `DensityOp` (`16 B`) tapes, `SurfaceRule` ops, `BiomeDef` + Kahn-merged `BiomePatch` CSR, `OreVeinDef`, `TreeDef`, `StructureDef` + `JigsawSocket` (`32 B`), `DimensionTypeDef`, `DimensionDef`, `PortalDef`, `DimensionEffectsDef`. |

---

## 2. Canonical `packages/core/wire` Constants & Locked 10-Function C ABI

- **10-Function `marrow_*` C ABI Locked (`0` New Exports, FFM-Only):** `marrow_abi_version`, `marrow_init`, `marrow_shutdown`, `marrow_dispatch`, `marrow_on_resize`, `marrow_poll_control`, `marrow_reload_mod`, `marrow_mmap_clot`, `marrow_query`, `marrow_set_config` (`packages/engine/sys` retires legacy C11 JNI forwarders). Background vanilla chunk workers pass their `256 KiB` `ChunkBuf` pointer directly to `marrow_dispatch(buf_addr, hook_bit)`, which lazily attaches Blood worker TLS via `mrt_ensure_thread_attached()` and branches on `*buf_addr == CHUNK_BUF_MAGIC` (`0x4D43484B` `"MCHK"` vs `0x4D525731` `"MRW1"`). Hot-reload `bmod_entry` adds `BMOD_OP_EXPORT_VTBL = 7u64` (`0..6` unchanged).
- **Capabilities (`CAP_*`, `0` New Bits):** Existing 10 engine bits (`RENDER=1<<0`, `WORLD_READ=1<<1`, `WORLD_WRITE=1<<2`, `INPUT=1<<3`, `HUD=1<<4`, `ASSETS=1<<5`, `NET=1<<6`, `GEN=1<<7`, `MACHINE=1<<8`, `HOST=1<<9`) and 3 root-pack-approved host bits (`FS=1<<16`, `NET_RAW=1<<17`, `PROCESS=1<<18`) remain unchanged.

### 2.1 `HOOK_*` (`u64 = 1u64 << bit`; `0..39` Active, `40..63` Reserved in 64-Slot `SECT_HOOK_TABLES`)

| Bit(s) | Constant(s) | Cap Gate | Trigger & Standalone Contract |
|---|---|---|---|
| `0..14` | `INIT(0)`, `SHUTDOWN(1)`, `CLIENT_TICK(2)`, `SERVER_TICK(3)`, `FRAME_BEGIN(4)`, `WORLD_POST(5)`, `HUD_2D(6)`, `FRAME_END(7)`, `INPUT(8)`, `RESIZE(9)`, `CHUNK_GEN(10)`, `PLAYER_JOIN(11)`, `PLAYER_LEAVE(12)`, `NET_C2S(13)`, `NET_S2C(14)` | *(Unchanged)* | Core lifecycle, ticks, post-process, HUD, input, and networking (`CHUNK_GEN=10` runs at tail of `HOOK_CHUNK_DECORATE`). |
| `15..18` | `HOOK_WORLD_SHADOW(15)`, `HOOK_WORLD_GBUFFER(16)`, `HOOK_WORLD_DEFERRED(17)`, `HOOK_WORLD_TRANSLUCENT(18)` | `CAP_RENDER` | First-party standalone Marrow shadow, MRT G-buffer, deferred lighting, and translucent water/glass passes on vanilla MC. |
| `19` | `HOOK_REGISTER_CONTENT` | `CAP_WORLD_WRITE` | Pre-freeze procedural override hook (`.clot` `SECT_CONTENT_DEFS` registers declaratively at `BuiltInRegistries.freeze`). |
| `20..22` | `HOOK_BLOCK_PLACE(20)`, `HOOK_BLOCK_BREAK(21)`, `HOOK_BLOCK_INTERACT(22)` | `WORLD_WRITE` (`20..21`), `WORLD_READ` (`22`) | Block placement, break, and right-click/wrench/container gate (`OUT_CANCEL_EVENT` vetoes). |
| `23..26` | `HOOK_CHUNK_LOAD(23)`, `HOOK_CHUNK_UNLOAD(24)`, `HOOK_WORLD_LOAD(25)`, `HOOK_WORLD_SAVE(26)` | `WORLD_READ` (`23..25`), `WORLD_WRITE` (`26`) | `ChunkMap` `awake` bit wake/sleep (`O(1)`), `.bin` `DefIdRemap` load, and `.wal` `CRC32C` atomic commit. |
| `27` | `HOOK_WORLD_RENDER_INSTANCED` | `CAP_RENDER` | Post-opaque 3D world pass for instanced meshes, skeletal rigs, beams/wireframes, and GPU particles. |
| `28..31` | `HOOK_CHUNK_NOISE(28)`, `HOOK_CHUNK_SURFACE(29)`, `HOOK_CHUNK_CARVE(30)`, `HOOK_CHUNK_DECORATE(31)` | `CAP_GEN` | Lock-free worker `ChunkBuf` (`"MCHK"`) stages 1–4 (`3×3` read-only chunk halo bound in Stage 4). |
| `32` | `HOOK_PORTAL_IGNITE` | `CAP_GEN` | Planar portal frame matcher and custom dimension transition gate. |
| `33..37` | `HOOK_ENTITY_TICK(33)`, `HOOK_COMBAT_DAMAGE(34)`, `HOOK_ITEM_ACTION(35)`, `HOOK_EFFECT_TICK(36)`, `HOOK_LOOT_MODIFY(37)` | `CAP_WORLD_WRITE` | `EntityWorld` AI/projectiles, 5-stage `DamagePipeline`, tool/bow/laser actions, status ticks, and `LootDropBuf` (`0x540` mailbox). |
| `38..39` | `HOOK_CONFIG_RELOAD(38)`, `HOOK_COMMAND_EXEC(39)` | `0` (`38`), `WORLD_READ` (`39`) | Live `.bcfg` / `.Server` config sync notification and Brigadier `CommandDef` execution callback. |

### 2.2 `EV_*`, `CMD_*`, `QUERY_*`, `OUT_*` & `HOST_FLAG_*`

- **Locked Baselines (`0..N` Unchanged):**
  - `EV_*` (`1..9`): `EV_KEY=1`, `EV_CHAR=2`, `EV_MOUSE_BTN=3`, `EV_SCROLL=4`, `EV_BLOCK_BREAK=5`, `EV_BLOCK_PLACE=6`, `EV_PLAYER_JOIN=7`, `EV_PLAYER_LEAVE=8`, `EV_CHUNK_LOAD=9`.
  - `CMD_*` (`1..7`, `0xFFFF`): `CMD_SET_BLOCK=1`, `CMD_CHAT=2`, `CMD_SOUND=3` *(upgraded to `32 B` payload: `sound_hash:u64, voice_id:u64, pos:[f32;3], vol_q8:u16, pitch_q8:u16`; flags `LOOP=1, UPDATE=2, STOP=4, UI_2D=8`)*, `CMD_TELEPORT=4`, `CMD_EXEC=5`, `CMD_CURSOR=6`, `CMD_NET_SEND=7`, `CMD_WRAP=0xFFFF`.
  - `QUERY_*` (`1..6`): `QUERY_BOOT_US=1`, `QUERY_LAST_ERROR=2`, `QUERY_MOD_LIST_JSON=3`, `QUERY_CLASS_PATCH=4`, `QUERY_ASSET_BYTES=5`, `QUERY_UI_TREE_JSON=6`.
  - `OUT_*` (`0..6`): `OUT_CANCEL_EVENT=1<<0`, `OUT_GRAB_CURSOR=1<<1`, `OUT_UNGRAB_CURSOR=1<<2`, `OUT_DIRTY_CHUNKS=1<<3`, `OUT_SCREENSHOT_READY=1<<4`, `OUT_QUIT=1<<5`, `OUT_CAMERA_OVERRIDE=1<<6`.
  - `HOST_FLAG_*` (`0..1, 3..5`): `HOST_FLAG_HEADLESS=1<<0`, `HOST_FLAG_AGENT=1<<1`, `HOST_FLAG_SERVER=1<<3`, `HOST_FLAG_MACOS=1<<4`, `HOST_FLAG_CORE_GL=1<<5`.

| New Constant | Value | Exact Wire Payload / Contract |
|---|---:|---|
| `EV_CHUNK_UNLOAD` | `10u16` | `a = cx: i32`, `b = cz: i32`, `c = dim_id: u32`. |
| `EV_BLOCK_INTERACT` | `11u16` | `a..b = pos64: u64`, `c = held_def_id:24 \| subvoxel:8`, `mods = player:8 \| face:3 \| hand:1 \| sneak:1 \| dim:3`. |
| `EV_NEIGHBOR_CHANGED` | `12u16` | `a..b = pos64: u64`, `c = redstone:4 \| face:4 \| neighbor_def_id:24`, `mods = dim_idx`. |
| `EV_INVENTORY_DELTA` | `13u16` | Doorbell for dirty vanilla `WorldlyContainerHolder` / hopper slots streamed on `SYS_CHAN_CONTROL` (`0`). |
| `EV_COMMAND_EXEC` / `EV_DIM_CHANGE` | `14..15u16` | `14`: `(a = player_id, b = cmd_id, c = arena_off)`; `15`: `(a = player_id, b = from_dim, c = to_dim)`. |
| `EV_ENTITY_SPAWN..EV_LOOT_ROLL` | `16..23u16` | `16=SPAWN, 17=DESPAWN, 18=INTERACT, 19=ATTACK, 20=DAMAGE, 21=ITEM_USE, 22=ITEM_MINE, 23=LOOT_ROLL`. |
| `CMD_BLOCK_BATCH` | `8u16` | `count: u32, flags: u32` (`0=set, 1=visual_state_light`) + `count × 16 B BlockEdit`. |
| `CMD_INVENTORY_DELTA` | `9u16` | `target: u8, dim_or_player: u8, count: u16, pad: u32, pos64: u64` + `count × 24 B (slot:u32, pad:u32, ResourceStack)`. |
| `CMD_DROP_ITEMS` / `CMD_OPEN_SCREEN` | `10..11u16` | `10`: `(dim:i16, count:u16, vel:u32, pos64:u64) + count×16 B ResourceStack`; `11`: `(player:u16, screen:u16, pad:u32, pos64:u64)`. |
| `CMD_PARTICLE_BATCH` / `CMD_DIRTY_CHUNK` | `12..13u16` | `12`: `(part_id:u32, count:u32) + count×16 B (x,y,z,rgba)`; `13`: `(dim:i32, x:i32, y:i32, z:i32)` section VBO re-bake. |
| `CMD_BAKE_ICON` / `CMD_CLIPBOARD` | `14..15u16` | `14`: `(cell:u16, kind:u8 [0=Item3D,1=Fluid], flags:u8, meta_id:u32, id_utf8...)` into `uItemSheet`; `15`: `(op:u8, pad:[u8;3], utf8...)`. |
| `CMD_ENTITY_SPAWN..CMD_ADD_STAT` | `16..23u16` | `16=SPAWN, 17=DESPAWN, 18=ENTITY_SYNC (2-lvl dirty mask), 19=APPLY_DAMAGE, 20=EFFECT_SYNC, 21=STACK_MUTATE, 22=GRANT_ADVANCEMENT, 23=ADD_STAT`. |
| `CMD_STORAGE_TRANSFER` | `24u16` | `28 B` header (`dim:i32, x:i32, y:i32, z:i32, face:u8, mode_flags:u8, id_len:u16, delta:i64`) + UTF-8 item ID; transfers items with a vanilla `Container` / `WorldlyContainer` (bit `0` of `mode_flags` or header `flags` = simulate only). |
| `CMD_SELECT_HOTBAR` | `25u16` | Selects local player hotbar slot `0..8`. Canonical payload is `4 B` LE `u32` slot (`[slot, 0, 0, 0]`); runtime mirrors `slot` in `CmdHeader.flags`. `ContentBridge.java` reads `le32(p, 0)` when `len >= 4`, else `p[0]` when `len >= 1`, else `flags & 0xFF`, ignoring values outside `0..8`. |
| `CMD_SET_PLAYER_SLOT..CMD_CHUNK_FORCE` | `26..37u16` | *(Post-Wave 5 additions in `packages/core/wire/{abi_schema,lib}.blood`)* `26..31` (`SET_PLAYER_SLOT..MARK_SECTION_DIRTY`), v2 `32..35` (`PLAY_SOUND_OGG`, `WORLD_MIRROR_SYNC`, `COMPONENT_INTERN`, `PORT_MIRROR_SYNC`), plus additive hash-preserving `36=CMD_SYNTH_MOUSE` (`16 B` LE) and `37=CMD_CHUNK_FORCE` (`16 B` LE); see `MARROW_ARCHITECTURE.md`. |
| `QUERY_CLOT_SECTION` / `BIN_SUBTABLE` | `7..8u64` | `7`: raw `.clot` section `arg` (`0..15`); `8`: tagged sub-table `arg = fourcc_u32` (`MENT/MITM/MENC/MEFF/MDMG/MLOT/MADV/MWGN/MIDX/MSND`). |
| `QUERY_ASSET_LIST` | `9u64` | NUL-delimited (`0x00`), lexicographically sorted UTF-8 asset paths from `SECT_ASSET_VFS` (no trailing NUL; 2-step `(NULL, 0)` sizing probe). `arg == 0` returns all paths; `arg != 0` filters to entries whose namespace (`assets/<ns>/...`, `data/<ns>/...`, or `<ns>:...`) matches `xxh64(ns, 0) == arg`. |
| `QUERY_MODEL_QUADS` | `10u64` | Raw pre-flattened `32 B`-stride `BakedQuad` bytes from `SECT_MODELS_PACK` (`"MMDL"` v1, `16 B` header, `24 B` `ModelEntry`, max `65,536` entries), keyed by `arg = (def_id << 16) \| variant`. Returns `0` on miss; uses 2-step `(NULL, 0)` sizing probe. |
| `QUERY_COLUMN_HEIGHT` / `CMD_TREE` | `11..12u64` | `11=COLUMN_HEIGHT` (`packed_dim_cx_cz`), `12=CMD_TREE`. |
| `QUERY_ABI_SCHEMA_HASH..SHADER_STAGE_FBOS` | `13..15u64` | *(Post-Wave 5 additions in `packages/core/wire/lib.blood`)* `13=ABI_SCHEMA_HASH` (8 B LE canonical XXH64); `14=SHADER_STATE` (`124 B` LE `ShaderStateWire`, `SHADER_STATE_STAGE_COUNT = 27`, `flags: u8` at offset `1`: `SHADER_STATE_FLAG_SHADOW = 1u8 << 0u8` [`1`], `SHADER_STATE_FLAG_GBUFFERS = 1u8 << 1u8` [`2`], `SHADER_STATE_FLAG_DEPTH_SNAPSHOT = 1u8 << 2u8` [`4`], `SHADER_STATE_FLAG_SUPPRESS_CLOUDS = 8u8` [`1u8 << 3u8`]); `15=SHADER_STAGE_FBOS` (`108 B` LE, `27` `u32` stage FBO handles). |
| `OUT_BAKE_ICONS..OUT_SET_ANGLES` | `1<<7..10` | `1<<7` `OUT_BAKE_ICONS` (pre-`FRAME_END` `uItemSheet` bake); `1<<8` `OUT_MOVEMENT_OVERRIDE` (`0x388`); `1<<9` `OUT_BREAK_SPEED_OVERRIDE` (`0x3B0`); `1<<10` `OUT_SET_ANGLES` (reads `HF_OUT_FREECAM_YAW_PITCH` at `0x380..0x387`, `[f32; 2]` LE `(yaw, pitch)` in degrees; `AdapterRegistry.applyPlayerAngles` skips non-finite floats, clamps `pitch` to `[-90, 90]`, sets `yaw`/`pitch`/`headYaw`, and clears the bit in `consumeFrameOut`; also triggered by `MOVE_SET_ANGLES = 1 << 13` inside `HF_OUT_MOVE_FLAGS`). |
| `OUT_CANCEL_INTERACT..OUT_SUPPRESS_VANILLA_DROPS` | `1<<11..12` | *(Post-Wave 5 additions in `packages/core/wire/lib.blood`)* `1<<11` `OUT_CANCEL_INTERACT`; additive hash-preserving `1<<12` `OUT_SUPPRESS_VANILLA_DROPS`. |
| `HOST_FLAG_SPLASH_DONE` | `1u32<<2` | Set by `host` once `Minecraft.getOverlay() == null` (Mojang splash finished; unblocks `BLK-007` title-screen `/screenshot`). |
| `HOST_FLAG_REDUCED_MOTION` / `HIGH_CONTRAST` | `1u32<<6..7` | `1<<6` snaps `layout.spring_step`; `1<<7` activates `.HighContrast` kit palette on explicit OS accessibility opt-in. |

### 2.3 `MarrowProxyBlock` `stateBits` Contract (`ContentBridge.java`)

`packages/game/content/defs.blood` encodes block-state property flags in `BlockDef.state_bits: u16` (`STATE_FACING = 1 << 0`, `STATE_LIT = 1 << 1`; `STATE_TIER = 1 << 2`, `STATE_AXIS = 1 << 3`, and `STATE_OPEN = 1 << 4` are defined on content defs for future expansion).

During registration, `ContentBridge.java` generates `com.marrow.host.MarrowProxyBlock` via Java 25 `java.lang.classfile.ClassFile` (implementing `WorldlyContainerHolder` with `marrowDefId: int`), passes `stateBits` through a thread-local (`pendingStateBits`) into `createBlockStateDefinition` -> `MarrowBridge.initBlockState`, and masks `STATE_FACING | STATE_LIT`:

| Bit | Constant | Value | Vanilla Property (`26.1.2` / `1.21.1`) | Default Value |
|---:|---|---:|---|---|
| `0` | `STATE_FACING` | `1` | `BlockStateProperties.HORIZONTAL_FACING` (`R` on `1.21.1`) | `Direction.NORTH` (`c`) |
| `1` | `STATE_LIT` | `2` | `BlockStateProperties.LIT` (`r` on `1.21.1`) | `Boolean.FALSE` |

Every state in `StateDefinition.getPossibleStates()` is registered into `Block.BLOCK_STATE_REGISTRY` so multi-state proxy blocks serialize and render cleanly without a `BlockEntity`.

---

## 3. Canonical `HostFrame` (`4,096 B` = `0x000..0xFFF`, `128 B` Aligned) Byte Map

Allocated once via `Arena.global().allocate(4096, 128)`. Every `u64`/`f64` sits on an `8 B` boundary; total = `4,096 B` with **zero** overlapping byte ranges:

| Byte Range | Size | Exact `HF_*` Constants & Little-Endian Field Offsets |
|---|---:|---|
| `0x000..0x07F` | `128 B` | **Granule 0:** `0x000` `HF_MAGIC` (`0x4D525731`), `0x004` `HF_ABI_VERSION` (`1`), `0x008` `HF_MC_VERSION_ID`, `0x00C` `HF_HOST_FLAGS`, `0x010` `HF_ACTIVE_HOOKS_MASK:u64`, `0x018` `HF_OUT_FLAGS`, `0x01C` `HF_TRAP_COUNT`, `0x020` `HF_FRAME_INDEX:u64`, `0x028` `HF_SERVER_TICK:u64`, `0x030` `HF_WALL_TIME_NS:u64`, `0x038` `HF_DT_SEC`, `0x03C` `HF_PARTIAL_TICK`, `0x040..0x04F` `HF_FB_WIDTH/HEIGHT/WIN_WIDTH/HEIGHT`, `0x050` `HF_GUI_SCALE`, `0x054` `HF_FOV_DEG`, `0x058..0x067` `HF_MAIN_FBO_ID/COLOR_TEX/DEPTH_TEX/DEPTH_IS_RBO`, `0x068` `HF_EVENT_RING_ADDR:u64`, `0x070` `HF_CMD_RING_ADDR:u64`, `0x078` `HF_PACKET_ARENA_ADDR:u64`. |
| `0x080..0x0FF` | `128 B` | **Granule 1:** `0x080..0x09F` first-party MRT handles (`HF_GBUFFER_FBO`, `HF_COLORTEX0..2`, `HF_DEPTHTEX1`, `HF_SHADOW_FBO`, `HF_SHADOW_TEX`, `HF_HDR_COPY_TEX`), `0x0A0` `HF_ACTIVE_PACK_IDX`, `0x0A4` `HF_DRAWER_OPEN`, **`0x0A8` `HF_ITEM_SHEET_TEX:u32`**, **`0x0AC` `HF_ITEM_SHEET_GEN:u32`**, **`0x0B0` `HF_LIGHTMAP_TEX_ID:u32`**, **`0x0B4` `HF_TERRAIN_ATLAS_TEX:u32`**, **`0x0B8..0x0C7` `HF_MC_CONTAINER_RECT:[i32;4]`**, **`0x0C8` `HF_MAIN_CHUNK_BUF_ADDR:u64`**, **`0x0D0` `HF_BAKE_ICON_COUNT:u16`**, **`0x0D2` `HF_BAKE_ICON_CAP:u16` (`256`)**, **`0x0D4` `HF_CFG_GENERATION:u32`**, `0x0D8..0x0FF` zero (`40 B`). |
| `0x100..0x1FF` | `256 B` | **Snapshot:** `0x100..0x1DF` unchanged (`HF_CAM_POS`..`HF_TARGET_BLOCK_ID`; `0x150` `HF_DIMENSION_ID` = `0/-1/1` vanilla or `xxh32("ns:dim")`), **`0x1E0` `HF_LOCAL_PLAYER_ENTITY:u64`**, **`0x1E8` `HF_TARGET_ENTITY_ID:u64`**, **`0x1F0` `HF_TARGET_BLOCK_FACE:u8`**, **`0x1F1` `HF_KEY_MODS_MASK:u8`**, **`0x1F2` `HF_PERM_LEVEL:u8` (`0..4`)**, `0x1F3..0x1FF` zero (`13 B`). |
| `0x200..0x3FF` | `512 B` | **Matrices & Overrides:** `0x200..0x35F` `HF_GBUFFER_MV..HF_FRUSTUM_PLANES`, `0x360..0x387` `HF_OUT_FOV_SCALE..HF_OUT_FREECAM_YAW_PITCH` (`0x380..0x387` `[f32; 2]` LE `(yaw, pitch)` also consumed by `OUT_SET_ANGLES = 1 << 10`), **`0x388..0x3AF` `HF_OUT_MOVE_BLOCK` (`40 B`: `flags:u32, fly_speed:f32, walk_mult:f32, step_h:f32, thrust:[f32;3], grav_mult:f32, pad:[u32;2]`)**, **`0x3B0` `HF_OUT_BREAK_SPEED:f32`**, **`0x3B4` `HF_HELD_SLOT_FLAGS:u32`**, **`0x3B8..0x3C7` `HF_HELD_STACK:StackHandle` (`16 B`, `8 B`-aligned)**, `0x3C8..0x3FF` zero (`56 B`). |
| `0x400..0x5FF` | `512 B` | **Telemetry & Mailbox:** `0x400..0x53F` unchanged (`HF_BOOT_US..HF_PER_MOD_US_TOP32`), **`0x540..0x5FF` `HF_COMBAT_LOOT_MAILBOX` (`192 B` exact):** `0x540..0x56F` `48 B` header (`actor:u64, target:u64, hash:u64, in_amt:f32, out_amt:f32, pos64:u64, looting:u8, fortune:u8, flags:u8, drop_count:u8 [0..9], ticks_held:u16, action_res:u16`) + `0x570..0x5FF` `9 × 16 B` inline `StackHandle` (`> 9` drops spill to `PacketArena` scratch). |
| `0x600..0xCFF` | `1,792 B` | **Embedded `BloodUbo` (`std140`):** `0x600..0xB7F` (`UBO 0x000..0x57F`) unchanged; `0xB80..0xC7F` `extra[0..15]` shader pack uniforms; **`0xC80..0xCBF` `extra[16..19]` `DimensionEffectsDef`** (`[16]=zenith_rgb+fog_density`, `[17]=horizon_rgb+cloud_h`, `[18]=sun_tint+stars`, `[19]=lightmap_tint+flags`); **`0xCC0..0xCFF` `extra[20..23]`** `uMatLut` size, `anim_tick_frac`, & zero pad. |
| `0xD00..0xFFF` | `768 B` | **Scratch Status Exchange:** `0xD00` `HF_STATUS_LEN:u32` (`<= 764`), `0xD04..0xFFF` `HF_STATUS_DATA` UTF-8 scratch (`764 B`). |

---

## 4. Canonical GPU & Worker Struct Layouts (`#version 330 core` Safe)

### 4.1 `UiInstance` (`40 B`, 1 `glDrawArraysInstanced` Call Across 5 Z-Layers `Bg..Tooltip`, 32 Clips)

- **3 Persistent Samplers:** `unit 0 = uFontAtlas` (`512×512`: Page 0 `y < 256` MC pixel/`ascii.png`, Page 1 `y >= 256` MSDF `Inter`/TTF), `unit 1 = uKitAtlas` (`512×512` `.clot` kit 9-slice/widget sheet), `unit 2 = uItemSheet` (`1024×1024`, `256 × 64×64` `2×` supersampled 3D item/fluid icons synced via `HF_ITEM_SHEET_TEX` + `CMD_BAKE_ICON` + `OUT_BAKE_ICONS`).
- **`msys_gl_create_ui_vao` Attributes (Stride `40`, Divisor `1`):**
  - `loc 0` (`0..16`, `4 × GL_FLOAT`, `GL_FALSE`): `x, y, w, h` (`f32` logical GUI px)
  - `loc 1` (`16..24`, `4 × GL_UNSIGNED_SHORT`, `GL_TRUE`): `u0, v0, u1, v1` (`0..65535` normalized UVs)
  - `loc 2` (`24..28`, `4 × GL_UNSIGNED_BYTE`, `GL_TRUE`): `rgba0: u32` (primary / top-left color LE)
  - `loc 3` (`28..32`, `4 × GL_UNSIGNED_BYTE`, `GL_TRUE`): `rgba1: u32` (secondary gradient / glint tint LE)
  - `loc 4` (`32..36`, `4 × GL_UNSIGNED_BYTE`, `GL_FALSE`): `radius_px: u8`, `border_half_px: u8`, `clip_idx: u8` (`0..31`), `flags: u8` (`flags & 7`: `0=SDF_RECT, 1=GLYPH, 2=SPRITE_9SLICE, 3=SPRITE_TILED, 4=ITEM_ICON, 5=SDF_SHADOW, 6=COOLDOWN_SWEEP`; upper bits: `BORDER|GLINT|GRAD_H|ITALIC|TILE_CENTER`)
  - `loc 5` (`36..40`, `4 × GL_UNSIGNED_BYTE`, `GL_FALSE`): `aux0, aux1, aux2, aux3` (`u8` 9-slice insets, tile scroll, shadow sigma, sweep)

### 4.2 3D World Pipeline (`BloodUbo` Slot `7`, `BonePaletteUbo` Slot `6`, Samplers `0=uAtlas, 1=uMatLut, 2=uLightmap`) & `ChunkBuf`

| Struct / Buffer | Exact Size | Exact Byte Offsets, Fields & VAO / Memory Contract |
|---|---:|---|
| **`MeshVertex`** | `32 B` | Divisor `0`: `0..12` `loc 0` `pos:[f32;3]`; `12..20` `loc 1` norm `oct_norm_tan:[i16;4]`; `20..24` `loc 2` norm `uv:[u16;2]`; `24..28` `loc 3` `IPointer` `joints:[u8;4]`; `28..32` `loc 4` norm `weights:[u8;4]`. |
| **`MeshInstance`** | `64 B` | Divisor `1` (supersedes `InstanceTransform`): `0..16` `loc 5` `rel_pos_sx:[f32;4]` (`f64` `world - cam_pos` -> `f32` + `scale_x`); `16..32` `loc 6` `quat:[f32;4]`; `32..40` `loc 7` `scale_yz:[f32;2]`; `40..48` `loc 8` norm `uv_rect:[u16;4]`; `48..52` `loc 9` norm `rgba_le:u32`; `52..56` `loc 10` norm `light_mat:[u8;4]`; `56..64` `loc 11` `IPointer` `meta:[u16;4]` (`bone_base, mat_hint_id, skin_billboard_flags, pad`). |
| **`BonePaletteUbo`** | `12,288 B` | `std140` UBO binding `6`: `256` affine row-major `mat3x4` bones (`vec4 uBones[768]`, `<= 16 KiB` GL 3.3 Core floor; `256 B` range alignment). |
| **`BeamSegment`** | `48 B` | Divisor `1` (`4`-vert `GL_TRIANGLE_STRIP`, zero `glLineWidth`): `0..16` `rel_start:[f32;3], width:f32`; `16..32` `rel_end:[f32;3], glow_or_dash:f32`; `32..36` `rgba_start:u32`; `36..40` `rgba_end:u32`; `40..48` `uv_flags:[u16;4]` (`WORLD_WIDTH` lasers vs `1.5px` AA `PIXEL_WIDTH` wireframes). |
| **`MaterialHint`** | `16 B` | `256×16` `RGBA8` `uMatLut` (`0..4095`): `0..4` `emissive_rgba` (`Q3.5` HDR); `4..8` `[roughness, metallic, sss, flags_mat5]`; `8..12` `normal_uv_delta:[i16;2]`; `12..16` `light_color_f0:[u8;4]`. |
| **`ChunkBuf`** | `262,144 B` | Per-worker `128 B`-aligned (`0x4D43484B` `"MCHK"`): `0x00000..0x000FF` Header (`256 B`); `0x00100..0x020FF` Block Palette (`[u32;2048]`); `0x02100..0x024FF` Biome Palette (`[u32;256]`); `0x02500..0x02CFF` 4 Heightmaps (`2 KiB`); `0x02D00..0x038FF` Quart Biomes (`[u16;1536]`); `0x03900..0x338FF` 24 YZX Voxel Sections (`192 KiB`); `0x33900..0x398FF` `2,048×12 B` `OverflowVoxel`, `0x39900..0x3C8FF` `512×24 B` `BlockEntityStamp`, `0x3C900..0x3FFFF` `880×16 B` `SpawnStamp` (`50,944 B`). |

---

## 5. Canonical 5-Service `packages/sdk` Surface (`namespace marrow`, + `SimHost`)

- **`packages/sdk/package.blood` (`Tier 2`, `caps: []`):** `deps: [wire, pack, math, resource, graph, craft, save, layout, text, mesh, content, combat, net, cmd]`.
- **`SimHost`:** Single deterministic `< 10 ms` zero-JVM in-memory provider implementing `Host`, `Ui`, `Gpu`, `World`, and `Data` over `Shared<Mutex<SimState>>`.
- **Canonical Units (`resource.ResourceStack` `16 B`):** `Item = 1`; `Fluid` & `Chemical` = **`81,000` units/Bucket** (`81`/mB, `27,000`/Bottle, `11,664`/Ingot; zero fraction loss); `Energy` = `1 FE` (`= 1 µI`; `2.5 J/FE` UI label); `Heat` = `1 mK` (`i64`); `Redstone` = `def_id 0..15` dye channel, `amount 0..15`.
- **Core SDK Types:** `UiRole` (`Panel, Tab, Button, Slider, Toggle, Text, Input, Plot, Slot, Popover, Tooltip, Region`); `UiLayer` (`Bg, Base, Popover, Drag, Tooltip`); `SurfaceStyle { mode:u8, rgba0:u32, rgba1:u32, radius_px:u8, border_half_px:u8, uv:(u16,u16,u16,u16), aux:(u8,u8,u8,u8), flags:u8 }`; `ItemView { id:str, nbt_hash:u64, count:u32, max_damage:u32, damage:u32, cooldown01:f32, glint:bool, is_fluid:bool }`; `Interaction { hovered:bool, held:bool, clicked:bool, right_clicked:bool, double_clicked:bool, focused:bool, hover_ms:u32 }`; `SlotAction` (`None, PickupAll, PickupHalf, PlaceAll, PlaceOne, QuickMove, HotbarSwap{bar_slot:u8}, Drop{full_stack:bool}, Clone`); `BlockEdit { pos:u64, def_id:u32, state_meta:u16, light:u16 }`; `WorldEvent { pos:u64, kind:u16, mods:u16, payload:u32 }`.

| Service | Fns | Exact Locked Method Signatures (`///`-Documented in `packages/sdk`) |
|---|---:|---|
| **`Host`** | `26` | *(Unchanged from Wave 4 `packages/sdk/lib.blood`)* `mc_version() -> u32`, `frame() -> u64`, `dt() -> f32`, `time_ns() -> u64`, `world_time() -> i64`, `pos() -> Vec3d`, `angles() -> (f32, f32)`, `dim() -> i32`, `key(code: u32) -> bool`, `tapped(code: u32) -> bool`, `pointer() -> (f32, f32)`, `mouse_down(btn: u32) -> bool`, `scroll() -> f32`, `cursor(grabbed: bool)`, `cmd(text: str)`, `send(channel: u64, payload: [u8]) -> bool`, `recv(channel: u64, mut out: [u8]) -> Option<(u32, u32)>`, `asset(path_hash: u64, mut out: [u8]) -> i64`, `cfg(key: str, fallback: str) -> str`, `set_cfg(key: str, val: str)`, `log(level: LogLevel, msg: str)`, `mod_count() -> u32`, `mod_info(slot: u32) -> ModInfo`, `mod_id(slot: u32) -> str`, `mod_toggle(slot: u32, on: bool)`, `mod_reload(slot: u32) -> bool`. |
| **`Ui`** | `20` | **Starter (8):** `panel(id, title, r) -> bool`, `tab(id, label, active, r) -> bool`, `button(id, label, r) -> bool`, `slider(id, label, val, lo, hi, r) -> f32`, `toggle(id, label, on, r) -> bool`, `text(id, content, x, y, rgba)`, `input(id, val, r) -> str`, `plot(id, samples, r, rgba)`.<br>**Kit Primitives (12):** `surface(r, style: SurfaceStyle)`, `glyph_run(id, content, x, y, font_page: u8, scale: f32, rgba: u32, flags: u8)`, `item(id, stack: ItemView, r)`, `region(id, r, exclude_hud: bool)`, `push_layer(layer: UiLayer)`, `pop_layer()`, `push_clip(r)`, `pop_clip()`, `sense(id, role: UiRole, label, r) -> Interaction`, `slot(id, stack: ItemView, r) -> SlotAction`, `hovered_ingredient() -> Option<ItemView>`, `begin_tooltip(id, w: f32, h: f32) -> Rect`. |
| **`Gpu`** | `10` | **General Graphics (`set_pack`/`set_knob` removed from core `Gpu` -> `bloodstream` config/service):** `viewport() -> (i32, i32)`, `set_fov(scale: f32)`, `set_camera(active: bool, x: f64, y: f64, z: f64, yaw: f32, pitch: f32)`, `rain() -> f32`, `time01() -> f32`, `mesh_register(asset_hash: u64) -> u32`, `upload_bones(bones_3x4: [f32]) -> u16`, `draw_instanced(mesh_id: u32, instances: [mesh.MeshInstance])`, `draw_beams(segments: [mesh.BeamSegment], additive: bool)`, `register_material(target_hash: u64, hint: mesh.MaterialHint) -> u16`. |
| **`World`** | `40` | **Blocks & Chunks (`dim`-aware, replaces `Sim`):** `seed() -> u64`, `poll_event() -> Option<WorldEvent>`, `get_block(dim: i32, x: i32, y: i32, z: i32) -> u32`, `set_blocks(dim: i32, edits: [BlockEdit])`, `mark_chunk_dirty(dim: i32, x: i32, y: i32, z: i32)`, `drop_stack(dim: i32, pos: u64, stack: resource.ResourceStack)`, `open_screen(player: combat.EntityId, screen_id: u16, dim: i32, pos: u64)`; **Worldgen (`ChunkBuf`):** `chunk_bounds() -> (i32, i32, i32, u32)`, `chunk_set_voxel(lx: u32, y: i32, lz: u32, pal: u16)`, `chunk_fill_section(sec: u32, pal: u16)`, `chunk_set_quart_biome(qx: u32, qy: u32, qz: u32, pal: u16)`, `chunk_halo_block(dx: i32, y: i32, dz: i32) -> u16`, `chunk_stamp_nbt(x: i32, y: i32, z: i32, off: u32, len: u32, pal: u16)`, `chunk_add_spawn(def_id: u32, x: f32, y: f32, z: f32)`; **Storage:** `port_bind(dim: i32, pos: u64, faces: u8, kind: resource.ResourceKind, mode: u8, slots: u16, cap: i64, rate: i64) -> u32`, `slot_read(h: u32, slot: u16) -> resource.ResourceStack`, `slot_transfer(h: u32, slot: u16, delta: resource.ResourceStack, sim_only: bool) -> i64`; **Entities, Players & Combat:** `spawn_entity(type_hash: u64, dim: i32, pos: Vec3d, yaw: f32, meta_id: u32) -> combat.EntityId`, `despawn_entity(id: combat.EntityId) -> bool`, `entity_alive(id: combat.EntityId) -> bool`, `entity_pos(id: combat.EntityId) -> (i32, Vec3d)`, `set_kinematics(id: combat.EntityId, pos: Vec3d, vx: f32, vy: f32, vz: f32)`, `query_aabb(dim: i32, min_p: Vec3d, max_p: Vec3d, mut out: [combat.EntityId]) -> u32`, `raycast_entity(dim: i32, origin: Vec3d, dir: Vec3d, max_d: f32, ignore: combat.EntityId) -> Option<(combat.EntityId, Vec3d)>`, `entity_hp(id: combat.EntityId) -> (f32, f32)`, `damage(target: combat.EntityId, dmg_hash: u64, amt: f32, attacker: combat.EntityId) -> f32`, `apply_effect(target: combat.EntityId, eff_hash: u64, amp: u8, ticks: u32)`, `clear_effect(target: combat.EntityId, eff_hash: u64) -> bool`, `mount(rider: combat.EntityId, vehicle: combat.EntityId, seat: u8) -> bool` *(`ENTITY_NONE` dismounts)*, `set_tame(pet: combat.EntityId, owner: combat.EntityId, sitting: bool)`, `equipped_stack(ent: combat.EntityId, slot: u8) -> resource.StackHandle`, `set_equipped_state(ent: combat.EntityId, slot: u8, meta_id: u32, aux_val: u64)`, `set_movement(player: combat.EntityId, flags: u32, fly: f32, walk_mult: f32, step_h: f32, tx: f32, ty: f32, tz: f32)`, `grant_criterion(player: combat.EntityId, adv_hash: u64, crit: u8)`, `add_stat(player: combat.EntityId, stat_hash: u64, delta: u32)`; **Persistence, Audio & Particles:** `blob_read(mod_key: u64, mut out: [u8]) -> i64`, `blob_write(mod_key: u64, data: [u8]) -> bool`, `play_sound(sound_hash: u64, voice_id: u64, dim: i32, pos: Vec3d, vol: f32, pitch: f32, flags: u16)`, `stop_sound(voice_id: u64)`, `spawn_particles(part_hash: u64, dim: i32, pos: Vec3d, vel: Vec3d, count: u16, spread: f32, rgba: u32)`. |
| **`Data`** | `11` | **Read-Only `.clot` & Content-Addressed `ComponentInternTable` (`"MCP1"`, `packages/game/component`):** `def_id(kind: resource.ResourceKind, ns_id_hash: u64) -> u32`, `has_tag(tag_hash: u64, key: resource.ResourceKey) -> bool`, `recipe_search(query: str, cat_hash: u64, mut out_ids: [u32]) -> u32`, `recipes_for_output(key: resource.ResourceKey, mut out_ids: [u32]) -> u32`, `recipes_for_input(key: resource.ResourceKey, mut out_ids: [u32]) -> u32`, `recipe_node(id: u32) -> Option<craft.RecipeNode>`, `localize(key_hash: u64, mut out: [u8]) -> u32`, `intern_meta(patch_mcp1: [u8], bar_rgb: u32) -> u32` *(canonical `packages/game/component` `ComponentInternTable` / `"MCP1"`, replacing retired `packages/game/resource/meta.blood`)*, `meta_get(meta_id: u32, key: u16) -> Option<u64>`, `ench_level(stack: resource.StackHandle, ench_hash: u64) -> u8`, `roll_loot(table_hash: u64, seed: u64, looting: u8, fortune: u8, silk: bool, mut out_drops: [resource.StackHandle]) -> u32`. |

---

## 6. Canonical Strict-DAG Workspace Tier Matrix (`Tier(dep) < Tier(pkg)`, `BLK-002` Closed)

*(Historical Wave 5 7-tier table below; live code now uses **`Tier 0..7`** across `68` packages with `packages/core/prim` at Tier 0 and `packages/game/component` at Tier 2 - see `MARROW_ARCHITECTURE.md` Section 1.3.)* Every `package.blood` in the original Wave 5 table obeyed strict integer `Tier(dep) < Tier(pkg)` with **zero** horizontal intra-tier imports:
- **`packages/game/sim` Retired (`BLK-012` Closed):** The legacy Wave-1 `packages/game/sim` prototype (and its planned Tier-2 wrapper) was deleted in favor of `packages/core/text` (`text.TrigramIndex` and `ascii_lower`, Tier 0), `packages/game/graph`, `packages/game/resource`, `packages/game/craft`, `packages/game/storage`, and `packages/game/noise`. The `10,000`-node / `7,500`-edge benchmark parity contract (closed `BLK-003`, checksum `62670352`) now runs on the domain-neutral CSR resource graph in `cli/cmd_bench_audit.blood`.
- **`bloodstream -> probe` Acyclic Resolution:** Shared inspector-list and drawer widgets live in Tier 3 `kits/studio` (`kit_studio`). Both `bloodstream` and `probe` sit at **Tier 5** with zero horizontal `package.blood` edge (`bloodstream` declares `optional_deps: ["probe"]` in `marrow.blood` only for Kahn `SECT_TOPO_ORDER`).

| Tier | Package(s) (`caps: []` unless noted) | Allowed `deps` (`< Tier`) | Core Responsibility |
|---:|---|---|---|
| **0** | `compiler/core` (`bshader_core`), `packages/core/{wire,pack,math,image}`, `packages/engine/sys` + **12 new leaves:** `packages/core/{nbt,semver,zip}`, `packages/engine/{layout,audio,font,anim}`, `packages/game/{resource,thermo,cmd,ai,noise}` | `[]` *(zero Blood deps)* | Wire/clot codecs, math/PNG, pure C11 `SysC` (`msys_*`), `ResourceStack`/`BlockPos` *(item metadata moved to `packages/game/component` `ComponentInternTable` / `"MCP1"`)*, `i64` mK `HeatSolver`, `MNBT`, flex/virtual/anchor layout, Brigadier AST, `AiNode` VM, `Xoroshiro128pp`/`DensityOp`, SemVer/SPDX, procedural OGG/PCM, TTF MSDF baker, TRS `slerp`, hardened ZIP/DEFLATE/CRC32C. |
| **1** | `packages/core/manifest` *(promoted `0 -> 1`)* + **8 new packages:** `packages/core/{save,text}`, `packages/engine/mesh`, `packages/game/{graph,craft,content,combat,net}` | Tier `0` (`manifest:[wire,semver]`, `graph:[resource]`, `craft:[resource]`, `save:[wire,resource,zip]`, `text:[font]`, `mesh:[math,image,anim]`, `content:[wire,pack,resource,noise,nbt]`, `combat:[wire,resource,ai]`, `net:[wire,resource]`) | `marrow.blood` v2 + cap firewall; `ChunkMap` + `StoragePool` + CSR `PortGraph`; `MRCP` v2 + `text.TrigramIndex` (`packages/core/text`) + flat-DAG `AutocraftSolver`; `.wal` `CRC32C` + `DefIdRemap`; `§`/UTF-8 wrap & editor; `.obj`/`.bmesh` + 47-tile CTM; worldgen/biomes/Jigsaw/dims; SoA `EntityWorld` + 5-stage `DamagePipeline`/loot; `marrow:raw` + `RateLimiter` + `ScreenSession`. |
| **2** | `packages/sdk` (`marrow`), `packages/engine/gpu` (`gpu`) | Tier `0..1` | 5-service Mod SDK + `< 10 ms` `SimHost`; `#version 330 core` post/MRT/instanced/beam/particle/icon GPU engine. *(Legacy `packages/game/sim` retired and deleted; `BLK-012`.)* |
| **3** | `packages/engine/ui` (`ui`), `kits/vanilla` (`kit_vanilla`), `kits/studio` (`kit_studio`) | Tier `0..2` (`kits` target `marrow.Ui` + `layout` + `text` only) | `40 B` `UiInstance` 5-layer single-draw-call GPU canvas; shareable `.Light`/`.Dark` MC 9-slice container kit & `oc-2` precision tooling/config/mismatch kit. |
| **4** | `packages/agent/agent` (`agent`, `test_caps: [.Fs,.Clock,.Random,.Net]`) | Tier `0..3` (`wire,marrow,gpu,ui,sys`) | Loopback HTTP/1.1 headless E2E driver, `VirtualClock`, 3-in-60 `TrapTracker`, `crash-<ts>.json` emitter. |
| **5** | `cli` (`cli`, OS `caps`) + **All Mods (`caps: []`):** `mods/{bloodstream,mekanism,enderio,refinedstorage,jei}`, `examples/{vitals,optic,probe,siphon,showcase}` | Tier `0..4` (mods use Tier `0..3` only; zero mod-to-mod `package.blood` edges) | Single native `marrow` CLI (`fuse`, `e2e`, `diff-png`, `launch`, `docs`, `import-assets`, `add..doctor`) and all flagship/sample mods. |
| **6** | `packages/runtime` (`runtime`, `[.Fs,.Clock,.Random]`, `--cdylib`) + `host/*` *(now Tier 7 in `Tier 0..7`)* | Lower tiers | Native `marrow.dll`/`.dylib`/`.so` fused + 256-slot hot-reload runtime; now paired with unified multi-release `host-core` (`host/src/`, `--release 8` base + `META-INF/versions/25` FFM overlay, `2,990` `MVMAP` entries (`650` `1.7.10` [`128/188/334`, `70,626 B`] + `1,123` `1.21.1` [`271/221/631`, `138,830 B`] + `1,217` `26.1.2` [`326/241/650`, `203,054 B`], `412,510 B` total, `2,990/2,990` verified against all 3 real Mojang client JARs with `0` JAR errors, `4a361d74`), `34` `MCPT1` targets (`7,670 B`, `25` client / `11` server active on `1.21.1` and `26.1.2`, `0` on `1.7.10`, `20/20` owner classes verified with `0` `VerifyError`s via JDK 25 `ClassFile.of().verify`, `c4f3765`)) across `1.7.10`, `1.21.1`, `26.1.2`, and dedicated server. |

---

## 7. Unified `packages/agent/agent` E2E HTTP Verb & Telemetry Contract

- **`GET /screenshot?stage=final|world|ui&region=<id>`:** Post-`HOOK_HUD_2D` PBO `RGBA8` readback (waits for `HOST_FLAG_SPLASH_DONE`), cropped to exact physical bounds when `region` is set.
- **`GET /state` (+ `POST /wait` `StateEq` keys):** Appends **`splash_done`** (`0|1` from `HOST_FLAG_SPLASH_DONE`), `dim_id`, `entity_count`, `last_spawned_entity`, `player_hp`, `player_shield_energy`, `active_effects_count`, `last_loot_count`, `advancements_granted`, `open_screen_id`, `hovered_item`.
- **`GET /bench?suite=frame|world|worldgen|storage|combat&ticks=N&warmup=W`:** Appends `tick_p50_us`, `tick_p95_us`, `tick_p99_us`, `tick_max_us`, `heap_allocs_per_tick`, `active_nodes`, `active_edges`, `active_entities`, `active_particles`, `instanced_batches`, `chunks_generated`, `ms_per_chunk_p50`, `ms_per_chunk_p99`.
- **Video Recording Endpoints (`POST /record/start`, `POST /record/stop`, `GET /record/status`):** Same loopback bearer-token and `Origin`/`Sec-Fetch-Site` firewall as all other endpoints (`405` on wrong method, `400` on invalid codec/fps/pace or leading-dash `out_path`). `POST /record/start` accepts `width`, `height`, `fps`, `pace` (`fixed_step` switches `clock_mode` to stepped), `codec` (`mvid` / `mvid_rle`, `webm` / `webm_vp9`, `png` / `png_seq`, etc.), `out_path`, `flip_y`, and `max_frames`.

### 7.1 `MVID1` PackBits RLE Video Format & Silent Audio Policy

`packages/agent/video/mvid.blood` defines a deterministic, lossless RGBA8 frame-stream format (`.mvid`) for zero-`ffmpeg` CI runs, runtime recording (`packages/runtime/bridge.blood`), and bit-exact diffing. `marrow encode-web` transcodes `.mvid` directly to WebP (`libwebp -quality 88 -compression_level 6`, optional `--frame <idx>`) or VP9 WebM (`libvpx-vp9 -crf 28 -b:v 0 -row-mt 1 -deadline good -pix_fmt yuv420p`).

- **Stream Header (`32 B`, little-endian, `MVID_HEADER_BYTES = 32`):**
  - `0x00..0x08`: `magic: [u8; 8]` = `"MVID1\0\0\0"`
  - `0x08..0x0C`: `width: u32` (`1..=MAX_DIM`, `MAX_DIM = 16384`)
  - `0x0C..0x10`: `height: u32` (`1..=MAX_DIM`; `width * height <= MAX_FRAME_PIXELS = 64,000,000`)
  - `0x10..0x14`: `fps: u32` (`1..=MAX_FPS`, `MAX_FPS = 1000`)
  - `0x14..0x18`: `flags: u32` (`MVID_FLAG_NONE = 0`, `MVID_FLAG_FLIP_Y = 1` bottom-up, `MVID_FLAG_RLE_RGBA8 = 2` PackBits RLE; unknown bits rejected)
  - `0x18..0x1C`: `frame_count: u32` (total recorded frames; patched at `0x18` on stream finalize)
  - `0x1C..0x20`: `reserved: u32` (`0`; non-zero rejected)
- **Per-Frame Header (`24 B`, little-endian, `MVID_FRAME_HEADER_BYTES = 24`):**
  - `0x00..0x08`: `frame_idx: u64` (monotonic source frame index)
  - `0x08..0x10`: `pts_us: u64` (presentation timestamp in microseconds)
  - `0x10..0x14`: `comp_len: u32` (byte length of following RLE payload)
  - `0x14..0x18`: `crc32: u32` (IEEE CRC-32 of `payload[0..comp_len]`)
- **RGBA32 PackBits RLE Payload (4-byte pixels):**
  - `tag in 0..=127`: literal run of `(tag + 1)` pixels (`1..=128`), followed by `count * 4` bytes.
  - `tag == 128`: reserved; rejected with `VideoError.BadRle`.
  - `tag in 129..=255`: repeat run of `(257 - tag)` pixels (`2..=128`), followed by `4` pixel bytes.
- **Safety Limits:** Runtime recorder (`MAX_MVID_BYTES`) and CLI decoder (`MVID_MAX_FILE_BYTES`) cap stream files at `536,870,912 B` (`512 MiB`). CLI decoding (`cli/cmd_capture.blood`, added in `834d186`) also caps streams at `36,000` frames (`MVID_MAX_FRAMES`, 10 min at 60 FPS) and `8,589,934,592 B` (`8 GiB`) total decoded RGBA8 bytes (`MVID_MAX_DECODED_BYTES`).
- **Silent Headless Audio Policy (Never Plays Through Host Speakers):**
  - **Silent default:** Launch headless Minecraft with `ALSOFT_DRIVERS=null` and `options.txt` containing `tutorialStep:none`, `narrator:0`, and `soundCategory_master:0.0` (plus `soundCategory_music:0.0`, `onboardAccessibility:false`, `pauseOnLostFocus:false` in `marrow arena-init`).
  - **Silent WAV capture:** When recording demo audio (`marrow mc-driver --audio-wav <path.wav>`), set `ALSOFT_DRIVERS=wave` and `ALSOFT_WAVE_OUT=<path.wav>` with `soundCategory_master:1.0` and `soundCategory_music:0.0`, then mux into WebM via `marrow encode-web --audio <path.wav>` (`-c:a libopus -b:a 96k -shortest`).

### 7.2 Canonical Deterministic Seed

Marrow uses one canonical 64-bit default seed across headless arenas, capture plans, and synthetic pack generation:

- **Hex:** `0x6D6172726F77` (ASCII `"marrow"`, 6 big-endian bytes `6D 61 72 72 6F 77`)
- **Decimal:** `120265299357559`
- **Consumers:** `DEFAULT_ARENA_SEED` (`packages/agent/launcher/flatworld.blood`), `DEFAULT_GEN_PACK_SEED` (`cli/cmd_gen_doctor.blood`), `cli/cmd_capture.blood`, `cli/cmd_arena.blood`, `tests/e2e/capture_plan.json`, and `examples/ember` (in `834d186`).

| Category | `POST /act` `type` Discriminants & Payload Fields (`27` Total) |
|---|---|
| **Core (12, unchanged)** | `key {code, action}`, `click {id}`, `slider {id, value}`, `text {id, value}`, `toggle {id, checked?}`, `pack {index, instant?}`, `knob {name, value}`, `cmd {text}`, `clock {mode?, steps?}`, `mod_reload {slot, path?}` (answers once the reload is done: `200 {ok, slot, message}` or `409 {ok, slot, error}`), `mod_toggle {slot, enabled}`, `quit {}` |
| **UI & Containers (3)** | `hover {id, hold_ms?}`, `slot_click {id, button, shift?, hotbar?}`, `scroll {id?, dx?, dy}` |
| **World & Portals (5)** | `place_block {dim?, x, y, z, id, facing?}`, `break_block {dim?, x, y, z, drop?}`, `interact_block {dim?, x, y, z, face, hand?, sneak?}`, `teleport {dim?, x, y, z, yaw?, pitch?}`, `ignite_portal {dim?, x, y, z, igniter?}` |
| **Gear, Entities & Combat (7)** | `give_item {id, count?, meta_id?, aux_val?}`, `equip_item {entity?, slot, id, count?, meta_id?, aux_val?}`, `spawn_entity {id, dim?, x, y, z, yaw?, meta_id?}`, `attack_entity {attacker?, target}`, `use_item {phase, hand?, ticks?}`, `damage_entity {target?, damage_type, amount, attacker?}`, `roll_loot {table, seed, looting?, fortune?, silk?}` |

---

## 8. Deduplicated Blood Wishlist (`BLD-021..029` for `site/docs/ledgers/BLOOD_FEEDBACK.md`)

*(Existing `BLD-011` [`region`], `BLD-013` [`embed`], `BLD-014` [`std140`/`f32x4`], `BLD-016` [worker slab retention], `BLD-017` [`@bitfield`], `BLD-018` [`view_slice`/`@assert_size`], `BLD-019` [`@no_alloc`], and `BLD-020` [`crc32c`/SIMD set intersect] remain canonical and are omitted below.)*

| ID | Severity | Area | Version | Summary | Status |
|---|---|---|---|---|---|
| `BLD-021` | **Medium** | Types / Attributes | `0.0.12` | Add `@bitflags` on `u8`/`u16`/`u32`/`u64` enums for type-safe `\|`/`&`/`.has()` flag masks without manual `1u32 << N` constant boilerplate. | Open |
| `BLD-022` | **Medium** | Compile-time `const fn` | `0.0.12` | Support `const fn` evaluation including `std.hash.xxh64("ns:id", 0u64)` and LUT generation so `match` arms dispatch on registry hashes at zero startup cost. | Open |
| `BLD-023` | **Medium** | Types / Memory Layout | `0.0.12` | Add first-class `soa struct` sugar lowering one row schema into cache-aligned parallel `Vec<T>` columns with generated `swap_remove` and slice views. | Open |
| `BLD-024` | **Medium** | SIMD / Determinism | `0.0.12` | Add `@fp_strict` non-contracted IEEE-754 rounding on `f32x4`/`f32x8` (disabling auto-FMA contraction) for bit-identical `x86_64` vs `arm64` worldgen densities. | Open |
| `BLD-025` | **Low** | Stdlib / Intrinsics | `0.0.12` | Add hardware IEEE-754 `f16` pack/unpack intrinsics (`std.f32.to_f16_bits` / `from_f16_bits`) for compact GPU vertex and particle instance attributes. | Open |
| `BLD-026` | **Medium** | ABI / `--cdylib` | `0.0.12` | Provide a first-class cross-`--cdylib` typed `pub service` vtable ABI for hot-reloaded child modules without custom codegen fn-pointer tables. | Open |
| `BLD-027` | **Medium** | Runtime / Diagnostics | `0.0.12` | Expose symbolicated `(file, line, fn_name)` trap ring frames in `blood_cdylib_last_trap()` for zero-`pdb`/`dSYM` `crash-<ts>.json` attribution. | Open |
| `BLD-028` | **Low** | Stdlib / FS & Data | `0.0.12` | Add `std.fs.rename_atomic`, `std.fs.watch`, and typed `std.data` Blood literal deserialization (`Mod { ... }`) to retire C11 FS shims and custom parsers. | Open |
| `BLD-029` | **Low** | Stdlib / Fixed-Point | `0.0.12` | Add `i128` `mul_div` and saturating fixed-point helpers in `std.num` for overflow-proof milli-Kelvin thermal and `81,000`-unit fluid stoichiometry. | Open |

---

## 9. Recommended Wave 6 Execution Order (Disjoint Ownership, Private `--db` per Builder)

1. **Phase 6A: Standalone ABI, Tier-0/1 Foundation & SDK Lock:**
   - **6A-0 (15-min Header Gate):** Land `packages/core/wire` (§2–3, including `HOST_FLAG_SPLASH_DONE` and standalone `HOOK_WORLD_*`), `packages/core/pack` (§1, `SECT_*` `0..15`, `HOOK_TABLE_COUNT = 64`), and `packages/engine/sys` (`40 B` UI VAO, mesh VAO/draw/state/sub-tex helpers, lazy worker TLS attach, retiring C11 JNI forwarders).
   - **6A-1 (Parallel Foundation Swarm):** Build all 20 Tier-0/1 packages (`resource`, `thermo`, `nbt`, `layout`, `cmd`, `ai`, `noise`, `semver`, `audio`, `font`, `anim`, `zip` -> `manifest` v2, `graph`, `craft`, `save`, `text`, `mesh`, `content`, `combat`, `net`), plus `packages/game/storage`, each passing `@budget(max_heap_allocs: 0)` unit & property tests. *(The planned Tier-2 `packages/game/sim` facade was retired and deleted; `BLK-012`.)*
   - **6A-2 (SDK & DAG Lock):** Land 5-service `packages/sdk` (`Host`, `Ui`, `Gpu`, `World`, `Data` + `< 10 ms` `SimHost`) and the workspace `dag_check` (later upgraded to `Tier 0..7` in `5df8a51`).
2. **Phase 6B: Engines, UI Kits, Blood-First CLI & Standalone Vanilla Host Bridge (6 Parallel Tracks):**
   - **6B-1 (`packages/engine/ui` v2):** `40 B` `UiInstance`, 3 atlases, 5 Z-layers, 32 clips, container `SlotAction` gestures, `hovered_ingredient` bus, `?region=` tree.
   - **6B-2 (`packages/engine/gpu` v2):** `#version 330 core` instanced meshes, `BonePaletteUbo` (slot `6`), `BeamSegment`, `uMatLut` PBR, `131k` SoA GPU particles, `.mcmeta` ticker.
   - **6B-3 (`kits/{vanilla,studio}`):** `.Light`/`.Dark` 9-slice container kit + `oc-2` studio drawer/chart/inspector/config/mismatch kit.
   - **6B-4 (`cli` Blood-First Tooling, `BLK-006`):** Native `e2e`, `diff-png` (`5x` diff), `launch`, `docs --json`, `import-assets` (ZIP firewall + license/deny-list enforcement), `add/remove/update/pack/publish/tree/audit-caps/doctor` (`0` JS/Bun outside `site/`). *(`BLK-006` closed in `cd0b28e`: `40` CLI commands, `0` remaining non-Blood scripts outside `site/` and `host/`.)*
   - **6B-5 (`packages/runtime` + `packages/agent/agent` v2):** `.clot` `10..15` mount, `"MCHK"` `ChunkBuf` dispatch, `LocalChannelRing`, `crash-<ts>.json`, `splash_done` wait gate (`BLK-007`), 27 `/act` verbs, `/bench` suites.
   - **6B-6 (`host` Standalone Vanilla `26.1.2` · `1.21.1` · `host-server` on Java 25 FFM):** `HOST_FLAG_SPLASH_DONE` (`overlay == null`), fix `1.21.1` `fam` transform (`BLK-008`), `MarrowProxyBlock` (`WorldlyContainerHolder`, `0` `BlockEntity`s), 5 entity/gear/effect proxies, virtual `PackResources`, `MarrowChunkGenerator` + `BiomePatch` hooks, frame-0 `uItemSheet` `64×64` baker + `ascii.png` sync, `marrow:raw` Netty + Brigadier, and 64-voice OpenAL loop table *(vanilla `1.7.10` remains tracked under `BLK-009`)*.
3. **Phase 6C: Flagship Mods, Showcase & Live Vanilla Golden Snapshots (~21 Disjoint Parallel Builders):**
   - **`mekanism` (7 builders `B1..B7`)**, **`enderio` (6 builders `EIO-A..F`, excluding all 5 `.ogg` & non-`en_us` Crowdin)**, **`refinedstorage` + `jei` (6 builders `RS-A..F`, excluding `abego/` & `docs/assets/`)**, and **`showcase` + core mod upgrades (`bloodstream` `uMatLut` + `extra[16..19]`, `probe` `kit_studio` config drawer, `vitals`, `siphon`)** -> headless `marrow e2e` (`splash_done` wait, `401`/`403`, CRC rollback, 3-in-60 trap quarantine, exit `0`), real `/screenshot` golden PNGs (`5x` diff inspected) on standalone vanilla `26.1.2` & `1.21.1` (+ `1.7.10` once `BLK-009` lands), and hardware receipts (`null`/`pending` until measured).
## Canonical Resource Units (Zero Lossy Inter-Mod Conversions)

| Quantity | Internal Base Unit (`i64`) | Player Display Options (`packages/core/text`) |
|---|---|---|
| Energy | `1 E` (`1:1` modern FE/RF semantics) | `E`, `FE`, `RF`, `J` (`2.5×` display) with SI prefixes |
| Fluids & Chemicals | `81,000` units = `1 Bucket` (`1 mB = 81`, `1 bottle = 27,000`, `1 ingot = 9,000`, `1 nugget = 1,000`) | `mB`, `B`, `ingots` |
| Heat | `1 mK` (milli-Kelvin, `>= 0`, zero `NaN`) | `K`, `°C`, `°F` |
| Items | `1` item | exact / compact `K/M/B/T` |
| Redstone | `0..15` across 16 dye channels | numeric / color badge |
