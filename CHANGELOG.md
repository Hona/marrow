# Changelog

What changed in Marrow, newest first.

## 2026-12-24 v0.3.5

### Highlights

- **All Five Ported Content Mods Playable Together on 26.4.1**: `JEI`, `LaserIO`, `Ender IO`, `Mekanism`, `Refined Storage 2`, and `Bloodstream` now fuse and boot together with their full upstream asset layers (`16,619` assets, `3,494` content defs, `3,324` mod recipes) on unmodified Minecraft `26.4.1`. Live fixes cover `26.4.1` `worldgen/feature` translation, empty animation `frames` lists, default `cookingtime`, and `1.21` advancements and blockstates. ([#220](https://github.com/MarrowMC/marrow/pull/220), [#235](https://github.com/MarrowMC/marrow/pull/235), [#236](https://github.com/MarrowMC/marrow/pull/236), [#242](https://github.com/MarrowMC/marrow/pull/242))
- **Vanilla GPU Item Icons, Tiled `ui48` Atlases, and Live JEI Recipes**: Mod UIs now render real 2D, 3D isometric, biome-tinted, block-entity, enchanted, and potion/tipped-arrow/book subtype icons plus custom 2D VFS sprites and 32-page Unicode fonts in one `PIPE_UI48` draw call on Vulkan and native Metal 3. The `26.4.1` host also publishes the full live `VCAT` registry catalog and `MRC2` recipe graph (zero reflection), expanding JEI to `1/90` pages and `1/1573` crafting pages with all six mods loaded. ([#206](https://github.com/MarrowMC/marrow/pull/206), [#225](https://github.com/MarrowMC/marrow/pull/225), [#242](https://github.com/MarrowMC/marrow/pull/242))
- **Live `.ChunkLoad`, `.ChunkUnload`, and `.ItemAction` Hooks**: Server-side chunk load/unload and held-item use (`useOn` and in-air `use`) now dispatch on Minecraft `26.4.1`, clearing all unwired-hook warnings on `JEI`, `LaserIO`, `Ender IO`, and `Refined Storage 2`. ([#242](https://github.com/MarrowMC/marrow/pull/242))
- **Client Audio and Microphone Services, `.Save`, and Richer Player APIs**: Mods can now stream 48 kHz mono PCM audio and capture microphone input via `marrow.Audio` and `marrow.Mic`, request `.Save` without `.WorldWrite`, read `WorldRead.player_name`, `player_vitals`, and `player_effects`, and trigger hotbar, drop, swap-hands, and inventory actions via `InputWrite`. ([#198](https://github.com/MarrowMC/marrow/pull/198), [#201](https://github.com/MarrowMC/marrow/pull/201), [#204](https://github.com/MarrowMC/marrow/pull/204), [#207](https://github.com/MarrowMC/marrow/pull/207), [#221](https://github.com/MarrowMC/marrow/pull/221))
- **Lower Frame Overhead and Full RD-32 `WorldRead`**: `MRHI` no longer issues mid-frame GPU queue submits, mirrors are gated on active mod capabilities, and `WorldRead` now uses paletted chunk sections capped at `131,072` sections with eviction and re-queueing (covering vanilla render distance 32). Existing `v0.3.4` ABI v4 `.clot` binaries remain compatible via `SDK1` (`SDK_SCHEMA_HASH = 0x57A83DF823EDF11F`, 15 services, 188 ops). ([#202](https://github.com/MarrowMC/marrow/pull/202), [#231](https://github.com/MarrowMC/marrow/pull/231), [#243](https://github.com/MarrowMC/marrow/pull/243))

### Core & Runtime

#### Improvements

- Add per-opcode 1-based `SdkOpSpec.wire_rev`, emit `SDK_OP_COUNTS_JSON` in `packages/sdk/opcodes_gen.blood`, and add `wire.sdk_schema_is_compat_abi_v4_prefix` (retaining `v0.3.4` 174-op compatibility while rejecting pre-v4 prefixes). ([#202](https://github.com/MarrowMC/marrow/pull/202))
- Add bidirectional `assets/<ns>/<rest>` and `<ns>:<rest>` path aliasing for `OP_UI_SPRITE` across standalone `ASSET_VFS` PNGs and `atlas_manifest.json`. ([#225](https://github.com/MarrowMC/marrow/pull/225))
- Switch `world_mirror` to paletted chunk sections, raise the section cap to `131,072` (covering render distance 32), and evict/re-queue cleanly instead of silently dropping chunks. ([#231](https://github.com/MarrowMC/marrow/pull/231))
- Gate chunk ingest, entity mirror streaming, redstone ring allocation, and per-frame `HostFrame` flushes on active capabilities and hooks, iterate compact `active_dyn_slots`, avoid duplicate `4 KiB` `HostFrame` copies, and add `.EntityCull`, `.HudCache`, and `.StateDedup` manifest hook aliases. ([#243](https://github.com/MarrowMC/marrow/pull/243))

#### Bug fixes

- Prevent one mod's unread `Net` message from blocking `Net.recv` for other mods, dropping stale unread messages with a warning. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#213](https://github.com/MarrowMC/marrow/pull/213))
- Set `EventContext.face = 255` for untargeted (in-air) `HOOK_ITEM_ACTION` dispatches when `HF_CLICKED_FACE < 0`. ([#242](https://github.com/MarrowMC/marrow/pull/242))

### SDK

#### Improvements

- Add a standalone `.Save` capability so mods (including client-only mods) can use `marrow.Save` without requesting `.WorldWrite`. ([#198](https://github.com/MarrowMC/marrow/pull/198))
- Add `WorldRead.player_name(player_id)` on both servers and remote clients. ([#201](https://github.com/MarrowMC/marrow/pull/201))
- Add capability-gated client-only `marrow.Audio` (48 kHz mono 16-bit PCM streaming) and `marrow.Mic` (microphone capture) services. ([#204](https://github.com/MarrowMC/marrow/pull/204))
- Add `WorldRead.entity_get` with `entity_pos`, `entity_look`, `entity_health`, and `entity_type`. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#227](https://github.com/MarrowMC/marrow/pull/227))
- Add `WorldRead.player_vitals` and `WorldRead.player_effects` for live health, food, air, armor, velocity, movement flags, game mode, vehicle, crosshair target, and active status effects. ([#207](https://github.com/MarrowMC/marrow/pull/207))
- Add `InputWrite` actions for selecting hotbar slots, dropping items, swapping hands, and opening the inventory through the player's bound keys. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#221](https://github.com/MarrowMC/marrow/pull/221))
- Expose pure-CPU `batch3d` constants, `MeshInstance`/`BeamSegment` codecs, `pack_rgba_le`, `encode_hdr_q3_5`, `WireframeBuilder`, and `push_line_box` directly in `packages/sdk/batch3d.blood` so mods do not need `packages/engine/gpu`. ([#226](https://github.com/MarrowMC/marrow/pull/226))

### Host

#### Improvements

- Deliver client-to-server mod `Net` payloads on arrival by waking the server thread instead of waiting up to a full 50 ms tick. ([#203](https://github.com/MarrowMC/marrow/pull/203))
- Publish the live Minecraft `26.4.1` item/fluid catalog (`VCAT` v1, `ui.vanilla_catalog_vcat_hex`) and `RecipeManager` recipe graph (`MRC2` v2, `ui.vanilla_recipes_mrc2_hex`, refreshed on `/reload`) using public `26.4.1` APIs with zero reflection. ([#225](https://github.com/MarrowMC/marrow/pull/225))
- Wire server-side `.ChunkLoad`, `.ChunkUnload`, and `.ItemAction` (`MarrowItem.useOn` and `use`) on Minecraft `26.4.1` and update `HostAbi.HOOK_WIRED_MASK`. ([#242](https://github.com/MarrowMC/marrow/pull/242))
- Resolve synthetic vanilla subtype icon hashes (potions, splash/lingering potions, tipped arrows, enchanted books, suspicious stews, colored shields, and fireworks) into real component-bearing `ItemStack`s. ([#242](https://github.com/MarrowMC/marrow/pull/242))

#### Bug fixes

- Wire server-side player inventory writes (`player_inv_transfer`, `WorldWrite.set_player_slot`, and `WorldWrite.set_carried`) to the live `ServerPlayer` and prevent item duplication. ([#205](https://github.com/MarrowMC/marrow/pull/205))
- Close open vanilla container screens (chest, inventory, furnace, villager, lectern) and notify the server from `Ui.close_local_screen`. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#209](https://github.com/MarrowMC/marrow/pull/209))
- Support `Audio` stream gain above `1.0`, recover across sound-device changes and lost microphones, and pull microphone samples every frame instead of every tick. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#215](https://github.com/MarrowMC/marrow/pull/215))
- Translate `1.21`-format advancements to `26.4+` and adapt imported blockstate JSONs whose properties are absent from the registered block. ([#220](https://github.com/MarrowMC/marrow/pull/220))
- Default missing `cookingtime` values (`200` for smelting, `100` for blasting, smoking, and campfire cooking) required by Minecraft `26.4.1`. Thanks [@B0redDev](https://github.com/B0redDev). ([#235](https://github.com/MarrowMC/marrow/pull/235))
- Drop empty `"frames": []` lists in `.png.mcmeta` animations on `26.4.1` so animated mod textures (such as Mekanism's) no longer abort resource-pack loading. Thanks [@B0redDev](https://github.com/B0redDev). ([#236](https://github.com/MarrowMC/marrow/pull/236))
- Serve pre-`26.4` `worldgen/configured_feature/*.json` entries as flattened `26.4.1` `worldgen/feature/*.json` (collapsing bare `{"Name": "ns:id"}` states) so Mekanism's 11 ore and salt features pass registry freeze. ([#242](https://github.com/MarrowMC/marrow/pull/242))

### Renderer

#### Improvements

- Add `RES_WRITE_TEXTURE_SUBRECT` and `texelFetch`-clamped tiled `sampler2D` mega-atlases in `PIPE_UI48` for 32-page Unicode fonts (`4096x2048`, `8x4` of `512x512`) and custom 2D sprites (`MRHI_HANDLE_TEX_UI_SPRITE`, `4096x4096`, `2x2` of `2048x2048`). ([#206](https://github.com/MarrowMC/marrow/pull/206))
- Add `RenderpearlItemIconBaker` (`RES_BAKE_ITEM_ICON`) baking up to 64 item/block icons per frame into a lazy `4096x4096` (`4,096`-slot) atlas via vanilla `ItemModelResolver`, `Lighting`, and `FeatureRenderDispatcher` with a `32 KiB` scratch target and zero CPU readback, skipping the legacy `client.jar` PNG scan. ([#206](https://github.com/MarrowMC/marrow/pull/206))
- Defer `CommandEncoder.submit()` in `RenderpearlWorldBridge`, `RenderpearlMrhiReplayer`, and `RenderpearlItemIconBaker` to Minecraft's single end-of-frame submit, and preserve `USAGE_UNIFORM_TEXEL_BUFFER` and `USAGE_INDIRECT_PARAMETERS` on `RES_CREATE_BUFFER`. ([#243](https://github.com/MarrowMC/marrow/pull/243))

#### Bug fixes

- Scale `BEAM_PIXEL_WIDTH` segments in `mrhi_append_beams` to screen pixels instead of treating pixel widths as world blocks. ([#233](https://github.com/MarrowMC/marrow/pull/233))

### CLI & Installers

#### Improvements

- Add optional `sdk_op_counts` and `bmod_abi` matching on registry `clot-*` layers (preferring exact schema matches over additive prefixes), emit `sdk_op_counts` in `release.json`, and derive `bmod_abi` from `abi_vtable.ABI_VTABLE_VERSION`. ([#202](https://github.com/MarrowMC/marrow/pull/202))
- Decouple `macos-arm64` release builds from initial release publishing so Linux, Windows, host JARs, and SDK archives publish immediately and `macos-arm64` attaches with refreshed `SHA256SUMS` once a macOS runner finishes. ([#238](https://github.com/MarrowMC/marrow/pull/238))

#### Bug fixes

- Find the installed default runtime in `$MARROW_HOME/lib` (and platform `marrow/lib` directories) during `marrow install --prism`. Thanks [@B0redDev](https://github.com/B0redDev). ([#234](https://github.com/MarrowMC/marrow/pull/234))
- Stop `marrow new` from overwriting files that already exist in the target directory. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#237](https://github.com/MarrowMC/marrow/pull/237))

### Site & Docs

#### Improvements

- Align the `26.4.1` hook status table (including newly wired `.ChunkLoad`, `.ChunkUnload`, and `.ItemAction`) and Vessel preview summary, and reserve scrollbar space on `marrowmc.com` to prevent layout shift. ([#210](https://github.com/MarrowMC/marrow/pull/210), [#216](https://github.com/MarrowMC/marrow/pull/216), [#242](https://github.com/MarrowMC/marrow/pull/242))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/v0.3.4...v0.3.5

## 2026-12-24 v0.3.4

### Highlights

- **Zero-OpenGL Core and 12 MiB Shared MRHI Arena**: The runtime, UI engine, and agent now run purely on Renderpearl (Vulkan and native Metal 3) with `gl_dispatch.c` and all OS OpenGL linking removed. A 3-frame shared-memory `MRHI` arena lifts world streams to `1 MiB`, UI batches to `16,384` instances, upload chunks to `2 MiB`, and custom SPIR-V shaders past `60 KiB`, while keeping mod rendering alive when `-Dmarrow.agent=false`. ([#129](https://github.com/MarrowMC/marrow/pull/129), [#132](https://github.com/MarrowMC/marrow/pull/132), [#144](https://github.com/MarrowMC/marrow/pull/144), [#184](https://github.com/MarrowMC/marrow/pull/184), [#196](https://github.com/MarrowMC/marrow/pull/196))
- **Windows Default-Stack Fix and 256-Slot Packs**: You can now run fused `.clot` mods on Windows with the default `1024 KiB` JVM stack without `-Xss`, after boxing runtime hot slots cut the peak `marrow.dll` stack frame from `682 KiB` to `112 KiB`. Packs can also mount up to `256` separate `.clot` files (up from `16`) and fail closed on overflow. ([#142](https://github.com/MarrowMC/marrow/pull/142), [#180](https://github.com/MarrowMC/marrow/pull/180))
- **Append-Only ABI v4 and Additive SDK Compatibility**: `MarrowServiceVtable` is now append-only at ABI v4 with `SDK1` per-service prefix hashing, so future additive SDK opcodes keep existing ABI v4 `.bmod` and `.clot` binaries loading without a rebuild. Pre-v4 binaries fail closed. ([#148](https://github.com/MarrowMC/marrow/pull/148))
- **Full Minecraft 26.4.1 World, Content, and Multiplayer Wiring**: Mods now get live chunk streaming into `WorldRead`, remote-server client mirroring, real S2C/C2S `Net` packets, `MBLB` vanilla block bases, `BlockDef.stateBits`, custom block shapes, sounds, creative tabs, rideable entities with up to 16 seats, and persistent `Save.cfg_set` configs. ([#131](https://github.com/MarrowMC/marrow/pull/131), [#175](https://github.com/MarrowMC/marrow/pull/175), [#176](https://github.com/MarrowMC/marrow/pull/176), [#181](https://github.com/MarrowMC/marrow/pull/181), [#183](https://github.com/MarrowMC/marrow/pull/183), [#186](https://github.com/MarrowMC/marrow/pull/186), [#188](https://github.com/MarrowMC/marrow/pull/188), [#191](https://github.com/MarrowMC/marrow/pull/191))
- **Bloodstream Looks and Crisp Metal 3 Item Icons**: Installed Bloodstream Looks now render on Minecraft `26.4.1` through a built-in Renderpearl fullscreen pass on Vulkan and Metal 3. Native Metal 3 also honors `RenderArea` viewport, scissor, and sub-rect clears so hotbar and toast item icons match Vulkan. ([#168](https://github.com/MarrowMC/marrow/pull/168), [#185](https://github.com/MarrowMC/marrow/pull/185))

### Breaking changes

- **`.bmod` vtable ABI bumped from 3 to 4 (`SDK_SCHEMA_HASH = 0xB0DCC11B2FC9317A`, 174 ops)**: `fn_log_call` and `fn_alloc_scratch` moved into a fixed 64-byte header so service slots are strictly append-only at `64 + 8 * svc_id`. Rebuild `v0.3.3` and earlier `.bmod`/`.clot` files with `marrow fuse --compile`; older ABI v3 binaries fail closed at load time. ([#148](https://github.com/MarrowMC/marrow/pull/148))

### Core & Runtime

#### Improvements

- Raise the mounted `.clot` slot limit from `16` to `256`, fail closed on overflow, and sort `requiredPackHash` deterministically. ([#142](https://github.com/MarrowMC/marrow/pull/142))
- Add append-only `MarrowServiceVtable` ABI v4 and `SDK1` per-service prefix-hash compatibility checks in the loader, and expose `active_mods` and `failed_mods` in `GET /state`. ([#148](https://github.com/MarrowMC/marrow/pull/148))
- Store 8-byte `std.Box<T>` handles in `std.hot` runtime slots (`RuntimeCore`, `HostBridge`, `ui.UiContext`, `RtGlAux`) and borrow in place, cutting peak `marrow.dll` `__chkstk` frames from `682 KiB` to `112 KiB` (`113.9 KiB` at release) and removing per-call `SVC_UI` struct copies. ([#180](https://github.com/MarrowMC/marrow/pull/180))
- Add schema-driven `26.4.1` host wiring status metadata across `wire`, `manifest`, `cli`, and `host`. ([#182](https://github.com/MarrowMC/marrow/pull/182))

#### Bug fixes

- Persist `marrow.Save.cfg_set` entries atomically per mod to `<game_dir>/config/<mod_id>.bcfg` and reload them before `on_init`. ([#175](https://github.com/MarrowMC/marrow/pull/175))
- Fix Windows `EXCEPTION_STACK_OVERFLOW` (`0xc00000fd`) when loading `.clot` mods on the default `1024 KiB` JVM stack. ([#180](https://github.com/MarrowMC/marrow/pull/180))
- Fix `ai.AStar3D` search expansion so goals across flat open ground finish within the default `max_expansions` budget (60 blocks along both x and z now finishes in 120 expansions instead of exhausting 4096). Thanks [@andresmarpz](https://github.com/andresmarpz). ([#167](https://github.com/MarrowMC/marrow/pull/167))
- Isolate `save_blob` writes on remote multiplayer servers so they never drop or leak into the last singleplayer world. ([#188](https://github.com/MarrowMC/marrow/pull/188))
- Keep `HOOK_FRAME_BEGIN` active for client render and HUD mods when `-Dmarrow.agent=false`, and drop retired GL shader hooks from `rt_compute_active_hooks`. ([#196](https://github.com/MarrowMC/marrow/pull/196))

### SDK

#### Improvements

- Add `Input` logical action and local view-angle reads plus a separate client-only `.InputWrite` capability to hold, click, and turn through vanilla input. ([#130](https://github.com/MarrowMC/marrow/pull/130))
- Add `Ui` open-menu inspection and a client-only `.MenuWrite` capability for container screens (chests, furnaces, crafting tables, enchanting tables, stonecutters, lecterns, and player inventory). ([#139](https://github.com/MarrowMC/marrow/pull/139))
- Add `Ui.menu_offers` and `MenuWrite.menu_select_trade` for villager and wandering-trader merchant menus. ([#146](https://github.com/MarrowMC/marrow/pull/146))
- Add additive `MBLB` vanilla block bases so a `BlockDef` can inherit stairs, slab, wall, fence, fence gate, pane, door, trapdoor, button, pressure plate, or pillar behavior. ([#176](https://github.com/MarrowMC/marrow/pull/176))
- Add rideable mod entities with up to 16 yaw-rotated passenger seats, mount/dismount, server-sampled driver input, and smooth movement. ([#181](https://github.com/MarrowMC/marrow/pull/181))

### Host

#### Improvements

- Wire all 9 `MCNT` `BlockDef.stateBits` flags, `LIT`-gated light levels, and placement states into `MarrowBlock`. ([#131](https://github.com/MarrowMC/marrow/pull/131))
- Allow selecting a fixed loopback agent HTTP port with `-Dmarrow.agent.port=<0..65535>`. ([#174](https://github.com/MarrowMC/marrow/pull/174))
- Stream live Minecraft `26.4.1` chunk loads, block edits, sky/block light, and biomes into `ChunkIngestRing` for `WorldRead`. ([#186](https://github.com/MarrowMC/marrow/pull/186))
- Register custom `MCNT` sounds, creative tabs (with a fallback `Marrow Mods` tab for unassigned mod items), and declared `MSHP`/`MSH2` block shapes. ([#191](https://github.com/MarrowMC/marrow/pull/191))

#### Bug fixes

- Redirect fatal SDL message boxes to stderr during headless `26.4.1` runs so no dialog pops up on the desktop. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#134](https://github.com/MarrowMC/marrow/pull/134))
- Translate physical SDL scancodes to SDK key codes at the host boundary and scope native text input to the visible HUD. Thanks [@AdityaVG13](https://github.com/AdityaVG13). ([#140](https://github.com/MarrowMC/marrow/pull/140))
- Deliver `Ui.send_chat` (including leading `/` commands) and clipboard writes to the live `26.4.1` client. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#177](https://github.com/MarrowMC/marrow/pull/177))
- Wire live `tag_has`, redstone, `mesh_register`, and `host_caps_mask` against real `26.4.1` host and `.clot` state. ([#178](https://github.com/MarrowMC/marrow/pull/178))
- Decode `MOD_BLOCK_STATE_BIT` in `WorldWrite.set_block` and `fill_box` (including `MBLB` blocks) and wire remaining `26.4.1` host commands. ([#179](https://github.com/MarrowMC/marrow/pull/179))
- Wire `CMD_NET_SEND` for live S2C/C2S `Net` messages (`send_player`, `send_all`, `send_tracking`, and `send_server`) between clients and dedicated servers. ([#183](https://github.com/MarrowMC/marrow/pull/183))
- Mirror remote-client inventory, nearby entities, feet position, pose, player list/UUIDs, selected hotbar slot, and XP into `WorldRead` when connected to a remote server. ([#188](https://github.com/MarrowMC/marrow/pull/188))
- Wire live `block_state` probes so agent scenarios can inspect and assert real block IDs and properties in-world. ([#189](https://github.com/MarrowMC/marrow/pull/189))
- Register a distinct entity renderer provider per mod entity type so mods with two or more entities no longer crash on duplicate registry values. ([#191](https://github.com/MarrowMC/marrow/pull/191))
- Guard pre-freeze `BuiltInRegistries.CREATIVE_MODE_TAB` reads with `Holder.Reference.isBound()` so content mods do not crash during `Bootstrap`. ([#196](https://github.com/MarrowMC/marrow/pull/196))

### Renderer

#### Improvements

- Remove `gl_api` from `packages/agent/agent` and `packages/engine/ui` (now zero-FFI pure Blood), delete `gl_dispatch.c`, and drop all OS OpenGL linking (`opengl32`, `OpenGL.framework`, `libGL`). ([#129](https://github.com/MarrowMC/marrow/pull/129), [#132](https://github.com/MarrowMC/marrow/pull/132), [#144](https://github.com/MarrowMC/marrow/pull/144))
- Add a 3-frame `12 MiB` (`3 x 4 MiB`) shared-memory `MRHI` arena using 16-byte `(slot, offset, len, reserved)` descriptors with zero raw pointers, lifting world streams to `1 MiB`, UI batches to `16,384` instances, and upload chunks to `2 MiB`. ([#184](https://github.com/MarrowMC/marrow/pull/184))
- Render Bloodstream Looks and built-in presets on Minecraft `26.4.1` through a Renderpearl fullscreen `MRHI` post-process pass on Vulkan and native Metal 3. ([#185](https://github.com/MarrowMC/marrow/pull/185))
- Add a 64-byte per-slab `host_drained_count[3]` watermark header, route custom SPIR-V `RES_CREATE_MATERIAL_VFX` and `RES_CREATE_POST_PASS` uploads through the shared arena, and give post-GUI UI a dedicated 3-frame `uiDynVboRing`. ([#196](https://github.com/MarrowMC/marrow/pull/196))

#### Bug fixes

- Honor `RenderArea` full-attachment viewport, clamped scissor, and sub-rect clears in native macOS `MetalBackend` so hotbar and recipe-toast item icons match Vulkan. ([#168](https://github.com/MarrowMC/marrow/pull/168))
- Reuse a thread-local direct scratch buffer in `RenderpearlMrhiReplayer` instead of allocating per call. ([#180](https://github.com/MarrowMC/marrow/pull/180))
- Rotate `MRHI` arena slabs on `frame_index` changes so mod HUDs and 3D draws no longer stop after slab 0 fills with `-Dmarrow.agent=false`, discard orphaned world streams on world exit, and count/log dropped submits instead of dropping silently. ([#196](https://github.com/MarrowMC/marrow/pull/196))

### CLI & Installers

#### Improvements

- Select only host- and schema-matched prebuilt `clot-<target>` registry layers in `marrow add`, `marrow play`, `marrow update`, and `marrow sync`. ([#143](https://github.com/MarrowMC/marrow/pull/143))
- Fail `marrow mc-driver` and `marrow e2e` when `failed_mods > 0`, and add `--agent-port <0..65535>` to `marrow mc-driver`. ([#148](https://github.com/MarrowMC/marrow/pull/148), [#174](https://github.com/MarrowMC/marrow/pull/174))
- Warn in `marrow check` and `marrow fuse` when a mod declares hooks that currently run only in `SimHost`. ([#182](https://github.com/MarrowMC/marrow/pull/182))
- Print exact filenames and reasons for skipped `SERVER_DATA` entries, check `26.4.1` recipes and tags during packing, and add `marrow fuse --timings` phase breakdowns. ([#187](https://github.com/MarrowMC/marrow/pull/187))

#### Bug fixes

- Target Minecraft `26.4.1` only in `mc-driver` and `test-tiers`. ([#133](https://github.com/MarrowMC/marrow/pull/133))

### Site & Docs

#### Improvements

- Add a unified `/download/` page and standalone `/changelog/` page, and update `llms.txt` and docs for Minecraft `26.4.1`, SDK v3, ABI v4, and the patch-only `0.3.x` release policy. ([`39813f4`](https://github.com/MarrowMC/marrow/commit/39813f4d), [`b4d2b2b`](https://github.com/MarrowMC/marrow/commit/b4d2b2b2), [#147](https://github.com/MarrowMC/marrow/pull/147), [`f0e4944`](https://github.com/MarrowMC/marrow/commit/f0e49441), [`1a2919f`](https://github.com/MarrowMC/marrow/commit/1a2919fc), [`17c07ac`](https://github.com/MarrowMC/marrow/commit/17c07ac4))
- Expose latest prebuilt `.clot` targets directly in `/registry/v1/index.json`. ([#190](https://github.com/MarrowMC/marrow/pull/190))
- Unify the stone tab strip and improve mobile/desktop Lighthouse performance (LCP, CLS, TBT, contrast, and metric-matched Geist fallback fonts) across `marrowmc.com`. ([#135](https://github.com/MarrowMC/marrow/pull/135), [#141](https://github.com/MarrowMC/marrow/pull/141), [#145](https://github.com/MarrowMC/marrow/pull/145), [#149](https://github.com/MarrowMC/marrow/pull/149), [#166](https://github.com/MarrowMC/marrow/pull/166))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/v0.3.3...v0.3.4

## 2026-12-24 v0.3.3

### Highlights

- **Working End-to-End Minecraft 26.4.1 Boot and Content**: Fixes the boot, join, HUD, and block-registration bugs in `v0.3.2`. Real fused Blood mods (`vitals`, `showcase`, `ember`) now boot, pass the `MHS1` handshake, mount `marrow:virtual` assets, place custom blocks, and render live `PIPE_UI48` HUDs on both macOS native Metal 3 and Windows Vulkan `1.4.357`. ([#117](https://github.com/MarrowMC/marrow/pull/117), [#127](https://github.com/MarrowMC/marrow/pull/127))
- **Native Renderpearl `GET /screenshot`**: The headless agent HTTP API now captures full and cropped PNG screenshots directly from `Renderpearl` on Vulkan and native Metal 3 using a zero-AWT, zero-OpenGL encoder, with atomic file handoff and strict `400`/`401` guards. ([#119](https://github.com/MarrowMC/marrow/pull/119))
- **Live Player Locomotion, Entity Mirror, and Custom Entities**: Wires live player locomotion, the `MEM1` entity mirror, and custom `26.4.1` entity registration across SDK, runtime, and `Mc264Adapter`. ([#111](https://github.com/MarrowMC/marrow/pull/111))

### Host and Minecraft 26.4.1

#### Improvements

- Bundle `lib/libmarrow_metal.dylib` inside `macos-arm64` release archives. ([#117](https://github.com/MarrowMC/marrow/pull/117))
- Add `MHS1` handshake timeout enforcement and mandatory release changelog validation in CI. ([`76347e5`](https://github.com/MarrowMC/marrow/commit/76347e50))
- Bump CI and release toolchain to Blood `0.0.22` for Windows build compatibility. ([`2d2f5de`](https://github.com/MarrowMC/marrow/commit/2d2f5de9))

#### Bug fixes

- Fix re-entrant `LinkageError` on `Mc264Hooks` by skipping `com/marrow/`, `java/`, `jdk/`, and `sun/` in `tx264` and initializing `Mc264Hooks` and `ClassFileHooker` before `addTransformer`. ([#117](https://github.com/MarrowMC/marrow/pull/117))
- Register `26.4.1` classfile transformers and `MetalBackendAgent` before loading `Mc264Adapter` so `ClientboundCustomPayloadPacket` is patched before `MHS1` join packets encode. ([#117](https://github.com/MarrowMC/marrow/pull/117))
- Initialize the native runtime in `Mc264Adapter.onClientInit`, sync viewport/DPI and mouse position into `InputDpiNormalizer`, and write clamped `HF_DT_SEC` in `HostCoreRuntime.onFrameBegin`. ([#117](https://github.com/MarrowMC/marrow/pull/117))
- Fix the inverted third argument (`renderGui`) on `Gui.extractRenderState` and gate mod HUDs on `renderLevel && !hudHidden` (or an open Marrow screen) so HUDs render in-world and stay hidden on `Loading terrain` and menu screens. ([#117](https://github.com/MarrowMC/marrow/pull/117), [#124](https://github.com/MarrowMC/marrow/pull/124))
- Register custom `BlockState`s in `Block.BLOCK_STATE_REGISTRY`, register block items in `Item.BY_BLOCK`, and call `runtime.installIntoBridge()` so `marrow:virtual` loads into `PackRepository` and placing custom blocks no longer disconnects players on `block_update`. ([#127](https://github.com/MarrowMC/marrow/pull/127))

### Runtime, Rendering, and Agent

#### Improvements

- Add async `Renderpearl` `GET /screenshot` readback (`RES_CAPTURE_SCREENSHOT`) with `?region=x,y,w,h` cropping, 5-second timeout, and pure-Java `Deflater`/`CRC32` PNG encoding. ([#119](https://github.com/MarrowMC/marrow/pull/119))
- Check `clientCmd` free space with `4 KiB` headroom before pushing resumable `MRHI` upload chunks so normal backpressure no longer increments `dropped_commands`. ([#119](https://github.com/MarrowMC/marrow/pull/119))
- Reuse a persistent `60 KiB` `mrhi_scratch` buffer on `HostBridge` across world, post-pass, and UI `MRHI` flushes instead of allocating every frame. ([#124](https://github.com/MarrowMC/marrow/pull/124))

#### Bug fixes

- Apply pending Minecraft `ascii.png` font uploads in `maybe_init_gl` when running on `26.4.1` without legacy OpenGL. ([#117](https://github.com/MarrowMC/marrow/pull/117))
- Map `Gpu.particles_draw` `blend == 1` to additive and keep `blend == 0` (alpha) and `blend == 2` (cutout) on `GPU_MAT_VFX_ALPHA`. ([#119](https://github.com/MarrowMC/marrow/pull/119), [#124](https://github.com/MarrowMC/marrow/pull/124))

### CLI, Docs, and Site

#### Improvements

- Add `marrow logo` with a deterministic 3D isometric ray-traced icon renderer. ([#113](https://github.com/MarrowMC/marrow/pull/113), [#125](https://github.com/MarrowMC/marrow/pull/125))
- Align `/docs`, `/api`, scrollbars, and the shared `TopNav` header with the Marrow Design Bible, and add structured GitHub issue forms, PR template, and `CONTRIBUTING.md`. ([#110](https://github.com/MarrowMC/marrow/pull/110), [#112](https://github.com/MarrowMC/marrow/pull/112), [#114](https://github.com/MarrowMC/marrow/pull/114), [#118](https://github.com/MarrowMC/marrow/pull/118), [#120](https://github.com/MarrowMC/marrow/pull/120), [#121](https://github.com/MarrowMC/marrow/pull/121))

## 2026-12-24 v0.3.2

### Highlights

- **Minecraft 26.4.1 on JDK 25 FFM**: Marrow now targets unobfuscated Minecraft `26.4.1` using JDK 25 FFM and `java.lang.classfile` hooks, with no JNI, reflection, or mapping files. Legacy `1.7.10`, `1.21.1`, and `26.1.2` stay preserved on the `archive/legacy-multi-version` branch. ([`27dafb0`](https://github.com/MarrowMC/marrow/commit/27dafb0b), [`3f2a0a4`](https://github.com/MarrowMC/marrow/commit/3f2a0a45), [`cda1732`](https://github.com/MarrowMC/marrow/commit/cda17328))
- **Prebuilt Stable Releases and Side-by-Side Runtimes**: Run `install.sh` or `install.ps1` to download a SHA-256-verified `stable` release into `runtimes/<version>/` with `26.4.1` host hooks already bundled, so players only need JDK 25. Pin a release with `MARROW_VERSION`, keep your current default with `MARROW_NO_DEFAULT=1`, or build `main` from source with `MARROW_CHANNEL=nightly`. ([`eb124db`](https://github.com/MarrowMC/marrow/commit/eb124dba), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))
- **Strict Versioning, World Protection, and Server Handshake**: Mods declare `sdk: "^0.3.1"` in `marrow.blood`, and fused `.clot` packs carry `MMET` v1 metadata so mismatched Minecraft, SDK, or ABI versions fail fast with clear fix messages. Worlds record `.marrow/pack.lock.json` to block accidental downgrades, and `marrow:handshake` checks required `.Both` mods while letting players keep their own client-only mods. ([`440f0d2`](https://github.com/MarrowMC/marrow/commit/440f0d25), [`f56eda2`](https://github.com/MarrowMC/marrow/commit/f56eda28), [`ec34a3f`](https://github.com/MarrowMC/marrow/commit/ec34a3f6), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))
- **Unified, Side-Scoped SDK v3**: One capability-split `namespace marrow` surface (153 ops, `.bmod` ABI v3) replaces SDK v1 and the `*V2` suffixes, with generated opcodes and `SDK_SCHEMA_HASH` checks on load. Client and server hook boundaries are enforced at both compile time and runtime, and denied calls fail loudly instead of returning silent defaults. ([`2f68072`](https://github.com/MarrowMC/marrow/commit/2f680728), [`b258250`](https://github.com/MarrowMC/marrow/commit/b2582508), [`0ce0dba`](https://github.com/MarrowMC/marrow/commit/0ce0dba0), [#104](https://github.com/MarrowMC/marrow/pull/104))
- **Renderpearl MRHI and Native macOS Metal**: Mods can draw 3D geometry, VFX, and 2D UI on `26.4.1` through the zero-allocation MRHI command stream, built-in SPIR-V pipelines, and `RenderpearlWorldBridge`, plus a native macOS Metal 3 backend on Apple silicon. ([#66](https://github.com/MarrowMC/marrow/pull/66), [#97](https://github.com/MarrowMC/marrow/pull/97), [#100](https://github.com/MarrowMC/marrow/pull/100), [#108](https://github.com/MarrowMC/marrow/pull/108), [#109](https://github.com/MarrowMC/marrow/pull/109))

### Breaking changes

- **Minecraft `26.4.1` and JDK 25 only**: Removed `1.7.10`, `1.21.1`, and `26.1.2` adapters, Java 8, JNI, `MVMAP`, `MCPT`, `SymbolTable`, reflective `Proxy*Factory` bridges, and `marrow mvmap`. Use `archive/legacy-multi-version` (`9b5f0c51`) for older versions. ([`27dafb0`](https://github.com/MarrowMC/marrow/commit/27dafb0b), [`227e494`](https://github.com/MarrowMC/marrow/commit/227e494c), [`4587d49`](https://github.com/MarrowMC/marrow/commit/4587d49b), [`6dca18b`](https://github.com/MarrowMC/marrow/commit/6dca18b8), [`cf29a22`](https://github.com/MarrowMC/marrow/commit/cf29a22b), [`cda1732`](https://github.com/MarrowMC/marrow/commit/cda17328))
- **SDK v3 and `.bmod` ABI v3**: Deleted SDK v1, dropped `V2` suffixes (`Ui`, `Gpu`, `Data`, `SimHost`), merged `Gpu.texture_delete` into `Gpu.tex_destroy`, and bumped `ABI_VTABLE_VERSION` and `BMOD_ABI_VERSION` to `3` with exact `SDK_SCHEMA_HASH` verification during `0.x`. Rebuild all `.bmod` and `.clot` packs against `0.3.2`. ([`890e072`](https://github.com/MarrowMC/marrow/commit/890e0728), [`2f68072`](https://github.com/MarrowMC/marrow/commit/2f680728), [`99155d7`](https://github.com/MarrowMC/marrow/commit/99155d79), [`b258250`](https://github.com/MarrowMC/marrow/commit/b2582508), [`0ce0dba`](https://github.com/MarrowMC/marrow/commit/0ce0dba0))
- **Pure-common `Core` and explicit `player_id`**: Moved client-only ops out of `Core` into `Ui` and `Gpu`, required explicit `player_id: u32` (`LOCAL_PLAYER_ID = 0`) on `player_pos`, `player_dim`, and `close_screen`, and added `Ui.close_local_screen()` for closing the local client GUI. ([`236b143`](https://github.com/MarrowMC/marrow/commit/236b143d), [`673c138`](https://github.com/MarrowMC/marrow/commit/673c1386), [`b258250`](https://github.com/MarrowMC/marrow/commit/b2582508))
- **Mod-neutral core and open `PortBus`**: Removed hardcoded mod-specific rules and embedded bridges (Ender IO, Mekanism, JEI, Vessel, Bloodstream shader drawer) in favor of generic `ContainerTransfer` and namespaced `u64` `PortBus` domains. Moved `FACE_*` to `prim` and dropped `math` and `mesh` from `packages/sdk`. ([`1b8c1d3`](https://github.com/MarrowMC/marrow/commit/1b8c1d34), [`6d3a431`](https://github.com/MarrowMC/marrow/commit/6d3a4315), [`4d5bfd9`](https://github.com/MarrowMC/marrow/commit/4d5bfd9b), [`f24a3e3`](https://github.com/MarrowMC/marrow/commit/f24a3e36), [`c5e6b12`](https://github.com/MarrowMC/marrow/commit/c5e6b12e), [`76de9c9`](https://github.com/MarrowMC/marrow/commit/76de9c9e))

### Core & Runtime

#### Improvements

- Establish the permanent three-layer versioning policy in `site/docs/specs/VERSIONING.md` and unify `wire.MARROW_VERSION`, `cli.CLI_VERSION`, and `VersionPolicy.MARROW_VERSION` at `0.3.2`. ([`440f0d2`](https://github.com/MarrowMC/marrow/commit/440f0d25), [`f56eda2`](https://github.com/MarrowMC/marrow/commit/f56eda28), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))
- Add `sdk:` SemVer requirement parsing and `MOD_SDK_MISMATCH` validation in `packages/core/manifest`, plus `26.4.1` support in `common_mc_versions`. ([`7b341c1`](https://github.com/MarrowMC/marrow/commit/7b341c1c), [`f56eda2`](https://github.com/MarrowMC/marrow/commit/f56eda28))
- Enforce `Client` and `Server` hook side scoping at compile time and runtime, bind `RuntimeWorldRead` directly in fused dispatch, and add `chunk_force` and `component_intern` on `RuntimeWorldWrite`. ([`4a0d189`](https://github.com/MarrowMC/marrow/commit/4a0d1896), [`2d4d97d`](https://github.com/MarrowMC/marrow/commit/2d4d97d2), [`956254f`](https://github.com/MarrowMC/marrow/commit/956254fc), [`5d0341e`](https://github.com/MarrowMC/marrow/commit/5d0341e1))
- Switch runtime scratch buffers to thread-local storage with per-side domain locks and zero-allocation fused calls. ([`a3766e1`](https://github.com/MarrowMC/marrow/commit/a3766e1f))
- Add `.bbmodel` and `.glb` mesh importers, SPIR-V material descriptors, springs, IK, camera rig, bone palette arena, and VFX primitives. ([#88](https://github.com/MarrowMC/marrow/pull/88), [#89](https://github.com/MarrowMC/marrow/pull/89))
- Derive `Eq` on `math.V3` and load custom shader looks in the runtime. ([`59cb703`](https://github.com/MarrowMC/marrow/commit/59cb7038), [#96](https://github.com/MarrowMC/marrow/pull/96))

#### Bug fixes

- Encode `BMOD_ABI_VERSION` (`3`) at offset `4` of `BMOD_HEADER_BYTES` instead of a stale `1`. ([`05d1cfc`](https://github.com/MarrowMC/marrow/commit/05d1cfc2))
- Fix `PacketArena` and `CmdRing` wrap deadlock for payloads larger than 64 KiB. ([#47](https://github.com/MarrowMC/marrow/pull/47))
- Fix storage disk limits, item stack sizes, and missing slot counts. Thanks [@AdityaVG13](https://github.com/AdityaVG13). ([#46](https://github.com/MarrowMC/marrow/pull/46))
- Keep saved mod state across trap quarantine on reload, isolate trapping fused pack slots, and sync `quarantined_count`. ([#78](https://github.com/MarrowMC/marrow/pull/78), [#83](https://github.com/MarrowMC/marrow/pull/83))
- Autosave dirty world save blobs within 2 seconds and scope `Save.cfg` keys per mod. ([#70](https://github.com/MarrowMC/marrow/pull/70), [#82](https://github.com/MarrowMC/marrow/pull/82))
- Route live `OP_WW_APPLY_DAMAGE` through `world_mirror` and warn when the entity mirror is empty. ([#69](https://github.com/MarrowMC/marrow/pull/69))

### SDK

#### Improvements

- Generate all 153 SDK v3 opcodes and `SDK_SCHEMA_HASH` (`0x8609CD4896C848AF`) from `packages/core/wire/sdk_schema.blood`, and reject mismatched `.bmod` binaries on load. ([`a8d1860`](https://github.com/MarrowMC/marrow/commit/a8d1860c), [`0ce0dba`](https://github.com/MarrowMC/marrow/commit/0ce0dba0), [#104](https://github.com/MarrowMC/marrow/pull/104))
- Fail loudly on denied or broken `.bmod` vtable calls and remove silent default bodies from SDK service traits. ([`7064dc1`](https://github.com/MarrowMC/marrow/commit/7064dc16), [`0ce0dba`](https://github.com/MarrowMC/marrow/commit/0ce0dba0))
- Add `Core.monotonic_ns`, typed `StateLease`, `EventOutcome`/`DamageOutcome`, typed events, `CraftInput`/`CraftOutput`, `Ui.close_local_screen`, 8 world ops (`player_pose`, `player_uuid`, `player_xp`, `player_add_xp`, `player_teleport`, `player_set_move`, `entity_despawn`, `redstone_set`), and 8 `Gpu` VFX and palette ops. ([#44](https://github.com/MarrowMC/marrow/pull/44), [`b0e57a6`](https://github.com/MarrowMC/marrow/commit/b0e57a67), [`ab9adb4`](https://github.com/MarrowMC/marrow/commit/ab9adb47), [`b258250`](https://github.com/MarrowMC/marrow/commit/b2582508), [#104](https://github.com/MarrowMC/marrow/pull/104))
- Migrate all 6 `examples/*` mods onto `marrow.state_*`, `mc: ["26.4.1"]`, and `sdk: "^0.3.1"`. ([`b813555`](https://github.com/MarrowMC/marrow/commit/b8135551), [`7b341c1`](https://github.com/MarrowMC/marrow/commit/7b341c1c), [`f56eda2`](https://github.com/MarrowMC/marrow/commit/f56eda28))

### Host

#### Improvements

- Add `ClassFileHooker` and direct-compiled `com.marrow.mc264` (`Mc264Hooks`, `Mc264Adapter`) targeting Minecraft `26.4.1` (`DataVersion` `5141`) with JDK 25 `java.lang.classfile`, defaulting `parseMcVersion` to `26.4.1`. ([`f26e9ac`](https://github.com/MarrowMC/marrow/commit/f26e9ac0), [`3f2a0a4`](https://github.com/MarrowMC/marrow/commit/3f2a0a45), [`76de9c9`](https://github.com/MarrowMC/marrow/commit/76de9c9e))
- Wire typed `ServerCommandListener` (commands, chat, `set_block`, damage, chunk force, teleport, entity despawn), live block-state lookup, and automatic `MCNT` block, item, and block-item registration before registry freeze. ([`da2d063`](https://github.com/MarrowMC/marrow/commit/da2d0636), [`9f8ac47`](https://github.com/MarrowMC/marrow/commit/9f8ac473))
- Serve `VirtualPackV2` through typed `MarrowPackResources` with canonical `26.4.1` `pack.mcmeta` (`max_format: 129`). ([`b20acd9`](https://github.com/MarrowMC/marrow/commit/b20acd9f), [`d0acd4c`](https://github.com/MarrowMC/marrow/commit/d0acd4c5))
- Enforce `MMET` v1 compatibility on `.clot` mount (`CLOT_MC_MISMATCH`, `CLOT_ABI_MISMATCH`) and write atomic `<world>/.marrow/pack.lock.json` snapshots on save, refusing downgrades (`WORLD_DOWNGRADE_REFUSED`, override `-Dmarrow.allowWorldDowngrade=true`) and warning on upgrades or pack changes. ([`ec34a3f`](https://github.com/MarrowMC/marrow/commit/ec34a3f6))
- Register `MarrowPayload` codecs on `ClientboundCustomPayloadPacket` and `ServerboundCustomPayloadPacket`, send `marrow:handshake` (`MHS1`) on player join, and disconnect mismatched clients with `NET_HANDSHAKE_MC`, `NET_HANDSHAKE_ABI`, or `NET_HANDSHAKE_PACK`. ([`ec34a3f`](https://github.com/MarrowMC/marrow/commit/ec34a3f6), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))

#### Bug fixes

- Close mod screens on Escape and populate player join and leave events on `26.4.1`. ([#79](https://github.com/MarrowMC/marrow/pull/79))
- Deduplicate passive anonymous follow-ups in `WorldEventGate`. ([#74](https://github.com/MarrowMC/marrow/pull/74))
- Synthesize missing `26.x` client item definitions for imported assets. ([#77](https://github.com/MarrowMC/marrow/pull/77))

### Renderer

#### Improvements

- Add the zero-allocation MRHI v1 command-stream encoder/replayer, `RenderpearlWorldBridge`, inline `CMD_MRHI_SUBMIT` and `CMD_MRHI_RESOURCE`, built-in SPIR-V pipelines, reverse-Z, and pre-hand hook for `26.4.1`. ([#48](https://github.com/MarrowMC/marrow/pull/48), [#50](https://github.com/MarrowMC/marrow/pull/50), [#63](https://github.com/MarrowMC/marrow/pull/63), [#97](https://github.com/MarrowMC/marrow/pull/97), [#98](https://github.com/MarrowMC/marrow/pull/98), [#100](https://github.com/MarrowMC/marrow/pull/100), [#104](https://github.com/MarrowMC/marrow/pull/104))
- Migrate chunked 3D drawing and 2D UI (`PIPE_UI48`) onto MRHI with cached post-pass scene copies, resumable uploads, and frame-begin camera rig stepping. ([#108](https://github.com/MarrowMC/marrow/pull/108), [#109](https://github.com/MarrowMC/marrow/pull/109))
- Add a native macOS Metal 3 backend (`MetalBackend`) via FFM and `lwjgl-spvc` with `MTLVertexDescriptor`, full blending, texel buffers, slab ring, mipmaps, MRT, `depthBias`, stencil test and clear, and GPU fault checks. ([#52](https://github.com/MarrowMC/marrow/pull/52), [#53](https://github.com/MarrowMC/marrow/pull/53), [#66](https://github.com/MarrowMC/marrow/pull/66), [#73](https://github.com/MarrowMC/marrow/pull/73), [#85](https://github.com/MarrowMC/marrow/pull/85), [#86](https://github.com/MarrowMC/marrow/pull/86), [#94](https://github.com/MarrowMC/marrow/pull/94), [#95](https://github.com/MarrowMC/marrow/pull/95))

#### Bug fixes

- Reset leaked GL depth, blend, and color state and skip legacy GL calls on `26.4.1` so world rendering stays intact when holding enchanted items. ([#107](https://github.com/MarrowMC/marrow/pull/107))
- Expand `TRIANGLE_FAN` topology on native `MetalBackend`. ([#87](https://github.com/MarrowMC/marrow/pull/87))

### CLI & Installers

#### Improvements

- Switch `install.sh` and `install.ps1` to SHA-256-verified `stable` GitHub Release downloads under `runtimes/<version>/`, with `MARROW_VERSION`, `MARROW_NO_DEFAULT=1`, and opt-in `MARROW_CHANNEL=nightly` source builds. ([`eb124db`](https://github.com/MarrowMC/marrow/commit/eb124dba))
- Emit `MMET` v1 in `marrow fuse`, print `mc`, `marrow`, `bmod_abi`, `sdk_schema_hash`, and `required_pack_hash` in `marrow inspect` (text and `--json`), and check `sdk:` compatibility before compiling in `marrow build`, `marrow dev`, `marrow fuse`, and `mod_preflight`. ([`f56eda2`](https://github.com/MarrowMC/marrow/commit/f56eda28), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))
- Add Minecraft `26.4.1` support to `marrow install --prism` (LWJGL `3.4.3-mojang`), `marrow arena-init` (`DataVersion` `5141`), `marrow new`, and `marrow skill`, and update `marrow doctor` to check JDK 25 only. ([`0c44b29`](https://github.com/MarrowMC/marrow/commit/0c44b294), [`59cb703`](https://github.com/MarrowMC/marrow/commit/59cb7038), [`091024f`](https://github.com/MarrowMC/marrow/commit/091024f0))
- Add the v1 registry feed, shared BLAKE3 layer store, native Bloodstream shader sync, and `26.4.1` `bench-probe` hooks (SDL3 hidden windows, `Renderpearl` `copyTextureToBuffer`). ([#49](https://github.com/MarrowMC/marrow/pull/49), [#68](https://github.com/MarrowMC/marrow/pull/68), [#84](https://github.com/MarrowMC/marrow/pull/84), [#90](https://github.com/MarrowMC/marrow/pull/90), [#93](https://github.com/MarrowMC/marrow/pull/93))

#### Bug fixes

- Name the offending field or hook in `marrow.blood` parse errors, warn on unwired host hooks in `fuse` and `check`, and tighten `drive`, `dev`, and `mcp` ergonomics. ([#43](https://github.com/MarrowMC/marrow/pull/43), [#76](https://github.com/MarrowMC/marrow/pull/76), [#81](https://github.com/MarrowMC/marrow/pull/81))

### Site & Docs

#### Improvements

- Build `marrowmc.com/docs` from Markdown with Bloodline, and update all setup guides, quickstart, and `llms.txt` for Minecraft `26.4.1`, SDK v3, and `stable` releases. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#92](https://github.com/MarrowMC/marrow/pull/92), [`091024f`](https://github.com/MarrowMC/marrow/commit/091024f0), [`eb124db`](https://github.com/MarrowMC/marrow/commit/eb124dba), [`bb899d9`](https://github.com/MarrowMC/marrow/commit/bb899d92))
- Launch the v1 mod, pack, and shader catalog with a unified Minecraft pixel-art UI, `DESIGN_BIBLE.md`, launch trailer, and honest CLI-first install modal copy while the standalone launcher is in progress. ([#67](https://github.com/MarrowMC/marrow/pull/67), [#72](https://github.com/MarrowMC/marrow/pull/72), [#90](https://github.com/MarrowMC/marrow/pull/90), [#99](https://github.com/MarrowMC/marrow/pull/99), [#102](https://github.com/MarrowMC/marrow/pull/102), [#103](https://github.com/MarrowMC/marrow/pull/103), [#106](https://github.com/MarrowMC/marrow/pull/106), [`eb124db`](https://github.com/MarrowMC/marrow/commit/eb124dba))

#### Bug fixes

- Inject `DocsPage` CSS and preloads on `/docs` SSR routes, and fix stale guide snippets verified by `marrow docs --verify`. ([#75](https://github.com/MarrowMC/marrow/pull/75), [#105](https://github.com/MarrowMC/marrow/pull/105))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/9b5f0c51...v0.3.2

## 2026-12-23 Closer to vanilla, faster to join

Terrain keeps its vanilla shading, 1.21.1 worlds load sooner, and the SDK gains focus, clipboard and chat.

### Added

- `marrow mvmap` dumps the version map and verifies it. [566241a](https://github.com/MarrowMC/marrow/commit/566241ab)
- SDK v2 calls for keyboard focus, key edges, the clipboard and chat. [3c1cbd1](https://github.com/MarrowMC/marrow/commit/3c1cbd1e)
- Custom RGBA textures on 3D batches, bound per mesh. [5861d5b](https://github.com/MarrowMC/marrow/commit/5861d5be)
- Mod keybinds show up in the vanilla Controls screen on 1.7.10, 1.21.1 and 26.1.2. [ffb5dbb](https://github.com/MarrowMC/marrow/commit/ffb5dbb6)
- The Ender IO port registers the full upstream block and item catalog on 1.21.1. [37d7a86](https://github.com/MarrowMC/marrow/commit/37d7a86e)

### Changed

- Singleplayer worlds on 1.21.1 put off work they do not need yet, so they open sooner. [3f7c27a](https://github.com/MarrowMC/marrow/commit/3f7c27af)

### Fixed

- Terrain has vanilla smooth lighting and shade again. [271eadd](https://github.com/MarrowMC/marrow/commit/271eadd7)
- World data that fails to save is kept and tried again, through config changes and reloads. [411ca43](https://github.com/MarrowMC/marrow/commit/411ca43d)
- Prism installs of 1.21.1 stay on LWJGL 3.3.3 and no longer repeat JVM arguments. [956996d](https://github.com/MarrowMC/marrow/commit/956996d8)

## 2026-12-22 Marrow

The shader loader grows into a mod loader: a CLI, an SDK, a host for vanilla Minecraft, and mods to prove them.

### Added

- The core packages, the SDK, the `marrow` CLI, the Java host and the first sample mods. [00fa157](https://github.com/MarrowMC/marrow/commit/00fa157e)
- An HTTP driver for agents, and Bloodstream as a Marrow mod. [6e3c6ce](https://github.com/MarrowMC/marrow/commit/6e3c6ce8)
- A terrain pipeline that builds and draws chunks natively. [90c62b2](https://github.com/MarrowMC/marrow/commit/90c62b24)
- CLI commands for benchmarks, site captures, parity checks and the test tiers. [a784c37](https://github.com/MarrowMC/marrow/commit/a784c37f)

### Removed

- The old Java hosts. One host core now covers every supported version. [8cb914b](https://github.com/MarrowMC/marrow/commit/8cb914b3)

## 2026-12-21 Bloodstream in HDR

HDR lighting with bloom, 3D clouds and cached shadows. [36e1139](https://github.com/MarrowMC/marrow/commit/36e11397)

## 2026-12-20 Bloodstream

The first commit: a shader mod loader and compiler for Minecraft 1.21.1, written in Blood. [b596b94](https://github.com/MarrowMC/marrow/commit/b596b947)
