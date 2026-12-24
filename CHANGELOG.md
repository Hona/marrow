# Changelog

What changed in Marrow, newest first.

## 2026-12-25 v0.3.6

### Highlights

- **Native HDR Shaders and Live `.zip` Shaderpacks**: You can now run Bloodstream v2's 11-pass HDR shader engine (14 original Signature Shaders, 30 upgraded classic presets, and 5 quality profiles) on Renderpearl, or drop standard OptiFine/Iris `.zip` shaderpacks straight into `shaderpacks/` via the `BSZP` v1 runner. `Complementary Reimagined r5.10.1`, `Complementary Unbound r5.10.1`, `BSL v10.1.10`, and `MakeUp-UltraFast 9.6b` compile, cache, and swap live on Vulkan with zero chunk remesh, while unsupported packs fail closed to vanilla. ([#239](https://github.com/MarrowMC/marrow/pull/239), [#259](https://github.com/MarrowMC/marrow/pull/259), [#278](https://github.com/MarrowMC/marrow/pull/278), [#313](https://github.com/MarrowMC/marrow/pull/313), [#316](https://github.com/MarrowMC/marrow/pull/316))
- **Survival Gameplay, Multi-Mod Packs, and Dedicated Servers on 26.4.1**: You can now boot Marrow on dedicated `26.4.1` servers, keep LAN host and guest `Net` traffic separate, browse `9/9` paginated mod creative tabs, and mine, place, interact with, and save modded blocks and stateful items without duplicate drops or lost data components. Merged tags, `314` auto-emitted `c:*` tags, `5/5` per-namespace block atlases, and `26.4.1` loot, advancement, and model adapters cut `unloaded-server-data` from `1,014` to `73`, unloaded recipes from `858` to `0`, and `Missing texture` warnings from `28` to `0` (`2,301` advancements loaded, plus `449` promoted recipes in companion mod updates). ([#223](https://github.com/MarrowMC/marrow/pull/223), [#248](https://github.com/MarrowMC/marrow/pull/248), [#280](https://github.com/MarrowMC/marrow/pull/280), [#281](https://github.com/MarrowMC/marrow/pull/281), [#289](https://github.com/MarrowMC/marrow/pull/289), [#291](https://github.com/MarrowMC/marrow/pull/291), [#296](https://github.com/MarrowMC/marrow/pull/296), [#297](https://github.com/MarrowMC/marrow/pull/297), [#301](https://github.com/MarrowMC/marrow/pull/301))
- **Native Metal 3 Overhaul and Opt-In Renderpearl Accelerators**: On Apple Silicon, Marrow now auto-enables native Metal 3 when `libmarrow_metal.dylib` is staged, adding `multiDrawIndirect`, TBDR lossless compression, lock-free handle tables, sampler mip-filter parity, and fixes for the `CloudRenderer` crash and `IOAccelerator` memory leak. Subscribing `.Render` mods also unlock default-off Renderpearl accelerators on hooks `40..44`, covering Vulkan frame-graph dedup, 7-bucket and CPU software occlusion culling, entity and block-entity culling, and HUD mesh caching. ([#246](https://github.com/MarrowMC/marrow/pull/246), [#252](https://github.com/MarrowMC/marrow/pull/252), [#264](https://github.com/MarrowMC/marrow/pull/264), [#287](https://github.com/MarrowMC/marrow/pull/287), [#317](https://github.com/MarrowMC/marrow/pull/317), [#328](https://github.com/MarrowMC/marrow/pull/328))
- **SDK v3 Expands to 16 Services and 221 Opcodes**: You can now read player-edited files in `config/<mod_id>/` with the client-only `marrow.Files` service, light the world with `Gpu.light_draw`, call `WorldWrite.act` and `entity_set_velocity`, and read block facts, bulk `get_blocks`, item stack details, HUD messages, recipe books, `world_info`, `sign_text`, `server_address`, and `Data.registry_ids`. Existing `v0.3.4` and `v0.3.5` ABI v4 `.clot` binaries stay compatible via `SDK1` (`SDK_SCHEMA_HASH = 0xA4A286F2EE2BEE32`, 18 compatible prior hashes). ([#219](https://github.com/MarrowMC/marrow/pull/219), [#232](https://github.com/MarrowMC/marrow/pull/232), [#256](https://github.com/MarrowMC/marrow/pull/256), [#263](https://github.com/MarrowMC/marrow/pull/263), [#270](https://github.com/MarrowMC/marrow/pull/270), [#272](https://github.com/MarrowMC/marrow/pull/272), [#273](https://github.com/MarrowMC/marrow/pull/273), [#279](https://github.com/MarrowMC/marrow/pull/279), [#299](https://github.com/MarrowMC/marrow/pull/299), [#308](https://github.com/MarrowMC/marrow/pull/308), [#309](https://github.com/MarrowMC/marrow/pull/309), [#318](https://github.com/MarrowMC/marrow/pull/318), [#320](https://github.com/MarrowMC/marrow/pull/320))
- **Playable PrismLauncher Installs, Live Asset Reload, and Real-Input E2E**: You can now turn a registry modpack straight into a playable PrismLauncher `26.4.1` instance with `marrow play <pack> --prism`, load mods installed with `marrow add --instance`, and pick the newest compatible prebuilt `.clot` layer automatically. Mod authors also get live client `assets/` reload in `marrow dev`, standalone `marrow check`, `.Path` dependency staging, and real-input `marrow e2e` and `marrow mc-driver` playtests (`5/5` scenarios and `1,230/1,230` checks on Windows Vulkan; `3/3` scenarios and `399/399` steps on macOS Apple Silicon native Metal 3 with `MTL_DEBUG_LAYER=1` and `0` Metal validation errors, without `-Xss8m`). ([#230](https://github.com/MarrowMC/marrow/pull/230), [#250](https://github.com/MarrowMC/marrow/pull/250), [#288](https://github.com/MarrowMC/marrow/pull/288), [#290](https://github.com/MarrowMC/marrow/pull/290), [#292](https://github.com/MarrowMC/marrow/pull/292), [#302](https://github.com/MarrowMC/marrow/pull/302), [#304](https://github.com/MarrowMC/marrow/pull/304), [#315](https://github.com/MarrowMC/marrow/pull/315), [#325](https://github.com/MarrowMC/marrow/pull/325))

### Breaking changes

- **Mod entities now require `ENT_PUSHABLE` to be pushed**: `MarrowEntity.isPushable()` now reads `EntityDef.flags` instead of allowing every mod entity to be pushed by default. Add `content.ENT_PUSHABLE` to any existing mod entity that players, mobs, or minecarts should still move; existing ABI v4 `.bmod`/`.clot` binaries otherwise remain compatible via `SDK1`. ([#311](https://github.com/MarrowMC/marrow/pull/311))

### Core & Runtime

#### Improvements

- Cache merged `.clot` section lengths for sizing probes until a mounted slot changes, avoiding repeated per-frame merges across multi-mod packs with JEI. Thanks [@B0redDev](https://github.com/B0redDev). ([#275](https://github.com/MarrowMC/marrow/pull/275))
- Surface mod load, hot-reload, and SDK mismatch failures (`MOD_SDK_MISMATCH`, `MOD_LOAD_FAILED`) with the failing mod, reason, and fix in `host_diag`, `stderr` (even with `-Dmarrow.agent=false`), `marrow drive logs`, and local client chat. ([#260](https://github.com/MarrowMC/marrow/pull/260))
- Expand `MarrowServiceVtable` from `184 B` to `192 B` (append-only ABI v4) for `SVC_FILES`, updating `SDK_SCHEMA_HASH` to `0xA4A286F2EE2BEE32` (16 services, 221 ops) while keeping all 18 prior ABI v4 prefix hashes compatible. ([#279](https://github.com/MarrowMC/marrow/pull/279), [#320](https://github.com/MarrowMC/marrow/pull/320))
- Remove remaining per-frame Marrow and `ChunkIngest` overhead when only performance hooks (`40..44`) are active, and compact runtime heaps. ([#287](https://github.com/MarrowMC/marrow/pull/287))

#### Bug fixes

- Keep `Net` messages separate between a LAN host and its guests so host mods receive only their own packets and guests no longer miss messages. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#223](https://github.com/MarrowMC/marrow/pull/223))
- Stamp the first `Net.send_server` message of a singleplayer world with the real player ID instead of `0`, and return `false` when no local player exists. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#327](https://github.com/MarrowMC/marrow/pull/327))
- Return `-2` from `Save.load_blob` instead of `-1` (confirmed absent) before the host finishes reading a world's save files, preventing mods from overwriting saved data with empty defaults. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#326](https://github.com/MarrowMC/marrow/pull/326))
- Stop drawing a duplicate cursor-carried item stack from the Marrow HUD while a vanilla container screen is open. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#257](https://github.com/MarrowMC/marrow/pull/257))
- Return the client's own player state from `WorldRead.player_pos`, `player_pose`, and `player_vitals` inside client hooks in singleplayer and on LAN hosts instead of the lagging integrated-server copy. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#285](https://github.com/MarrowMC/marrow/pull/285))
- Report `key_just_pressed` and `key_just_released` once per frame hook and once per `ClientTick` instead of repeating presses or dropping releases. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#303](https://github.com/MarrowMC/marrow/pull/303))
- Evict chunks left behind after server teleports and drain the chunk ingest ring as fast as it fills. Thanks [@OneNoted](https://github.com/OneNoted). ([#258](https://github.com/MarrowMC/marrow/pull/258))
- Merge content definition lookups across multiple mounted `.clot` packs and track `screen_id == 0` and handheld item screens as open so they capture input and close cleanly on `Escape`. ([#282](https://github.com/MarrowMC/marrow/pull/282))
- Keep `__`-prefixed `Save.cfg_set` keys session-only so process-local handles and runtime IDs no longer persist into `config/<mod_id>.bcfg`. ([#312](https://github.com/MarrowMC/marrow/pull/312))
- Make `Ui.exclusions` independent of mod dispatch order and render real RGBA8 icons for fluid and chemical entries instead of blank slots. ([#321](https://github.com/MarrowMC/marrow/pull/321))
- Remove the deleted `minecraft:flowing_water` entry from `c:water` after auditing all `314` built-in `c:*` tags (`1,083` entries) against Minecraft `26.4.1`. ([#322](https://github.com/MarrowMC/marrow/pull/322))

### SDK

#### Improvements

- Add the client-only, read-only `marrow.Files` service (`.Files` capability) with `list` and `read` confined to `<gameDir>/config/<mod_id>/`, rejecting symlink and junction traversal, plus an in-memory `SimHost` backend. ([#279](https://github.com/MarrowMC/marrow/pull/279))
- Add `Ui.open_local_screen(screen_id)` so client mods can open their own screens without a server half or `.WorldWrite`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#219](https://github.com/MarrowMC/marrow/pull/219))
- Add `Gpu.light_draw` to cast colored, shadowed dynamic lights (orbs, beams, strokes, and rings) and refractive lenses onto the vanilla world. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#232](https://github.com/MarrowMC/marrow/pull/232))
- Add `WorldRead.block_facts`, `block_boxes`, `block_state_name`, `block_state_id`, `block_break_ticks`, and bulk `get_blocks`, plus fix `WorldRead.raycast` stopping on water and lava and publish vanilla tags on remote clients. ([#256](https://github.com/MarrowMC/marrow/pull/256))
- Add read-only client HUD reads (`Ui.client_message_next`, `Ui.boss_bar`, `Ui.sidebar_line`) for chat, system lines, actionbars, titles, subtitles, boss bars, and scoreboards, plus cursor-based `WorldRead.block_changes`. ([#263](https://github.com/MarrowMC/marrow/pull/263))
- Add `Audio.stream_spread(stream, degrees)` to control spatial width on audio streams up to 180 degrees via OpenAL `AL_EXT_SOURCE_RADIUS`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#270](https://github.com/MarrowMC/marrow/pull/270))
- Add server-side `WorldWrite.act` (`strike`, `dig`, `bolt`, `guard`, `nudge`, `blink`, `take`, and `slow`) and `WorldRead.senses` to inspect action outcomes. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#272](https://github.com/MarrowMC/marrow/pull/272))
- Add item stack detail reads (`WorldRead.player_item_details`, `player_item_enchantments`, `player_item_text` and `Ui.menu_item_details`, `menu_item_enchantments`, `menu_item_text`) covering max stack size, durability, names, lore, enchantments, potions, and book contents. ([#273](https://github.com/MarrowMC/marrow/pull/273))
- Add client recipe book reads (`Ui.recipes_revision`, `Ui.recipes`, `Ui.recipe_ingredient`) for the local player's unlocked recipes, including on unmodified remote servers. ([#299](https://github.com/MarrowMC/marrow/pull/299))
- Add `InputWrite.respawn` (including Spectate World in hardcore) and `InputWrite.leave_bed` to press the active death and sleeping screen buttons. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#308](https://github.com/MarrowMC/marrow/pull/308))
- Add `Data.registry_ids(registry_hash, mut out)` to list registry entries as `ns:path` lines in exact registry order, including registered Marrow mod content. ([#309](https://github.com/MarrowMC/marrow/pull/309))
- Add `WorldRead.world_info` (time, weather, difficulty, hardcore, build height), `WorldRead.sign_text` (standing, wall, and hanging signs), and `Ui.server_address`. ([#318](https://github.com/MarrowMC/marrow/pull/318))
- Add server-side `WorldWrite.entity_set_velocity(entity, vx, vy, vz)` in blocks per tick, synced to clients and driven by vanilla physics. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#320](https://github.com/MarrowMC/marrow/pull/320))
- Add `content.ENT_NO_GRAVITY` so mod entities can stay weightless from their definition flags. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#311](https://github.com/MarrowMC/marrow/pull/311))

### Host

#### Improvements

- Wire `.ChunkGen` (newly created chunks only, never re-running on disk loads), `.EntityTick`, and the real world seed (`Core.rng_seed()`) on Minecraft `26.4.1`. ([#283](https://github.com/MarrowMC/marrow/pull/283))
- Paginate mod creative tabs with native `<` and `>` buttons (`9/9` mod tabs visible without overlapping vanilla tabs), remap tab and icon links by canonical `id_hash`, and sort each tab's items by registry ID. ([#291](https://github.com/MarrowMC/marrow/pull/291), [#322](https://github.com/MarrowMC/marrow/pull/322))
- Drive real `26.4.1` keyboard, mouse, scroll, and typed-text input through vanilla `MouseHandler` and `KeyboardHandler`, publish live `client`, `server`, and `client.creative` telemetry in `GET /state`, and add tick-based `POST /wait` (`{"ticks": N}`). ([#288](https://github.com/MarrowMC/marrow/pull/288), [#307](https://github.com/MarrowMC/marrow/pull/307), [#322](https://github.com/MarrowMC/marrow/pull/322))

#### Bug fixes

- Start cleanly on dedicated Minecraft `26.4.1` servers (both `java -jar server.jar` and explicit classpaths), and keep client-only terrain classes registered in `DedicatedServerTest`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#248](https://github.com/MarrowMC/marrow/pull/248), [#271](https://github.com/MarrowMC/marrow/pull/271))
- Rotate flattened mod blockstates to face the player on placement, mount `MarrowScreen` so clicks inside mod GUIs do not re-grab the mouse or break blocks behind the UI, and pass the Creative-mode flag on item use. ([#267](https://github.com/MarrowMC/marrow/pull/267))
- Allow riding seated mod entities that omit `ENT_SAVEABLE` without persisting temporary vehicles to chunks or `RootVehicle`, dismounting players cleanly on disconnect and logging `ENTITY_MOUNT_FAIL` on rejected mounts. ([#276](https://github.com/MarrowMC/marrow/pull/276))
- Mirror vanilla container ports before transfers so the first `WorldRead.port_slot_get` and `WorldWrite.storage_transfer` call sees live container slots instead of returning `moved: 0`. ([#277](https://github.com/MarrowMC/marrow/pull/277))
- Merge tags across multiple mounted `.clot` slots, synthesize `mineable/*` tool tags, and adapt `26.4.1` loot tables, advancements, and wrapped item models (cutting `unloaded-server-data` from `1,014` to `73`, with `0` unloaded recipes, `0` unloaded loot tables, `2,301` advancements loaded, and `449` promoted recipes in companion mod updates). ([#289](https://github.com/MarrowMC/marrow/pull/289))
- Enforce survival block break, interaction, clicked-face directional placement, cursor-held item retention across disconnect or death, and a single clean save on world stop without duplicate drops or ghost blocks. ([#296](https://github.com/MarrowMC/marrow/pull/296))
- Add a `26.4.1` item stack serializer (preserving damage, enchantments, custom names, and modded state across mod GUIs and broken machines) and register real `26.4.1` data components for tools, weapons, armor, food, filled buckets, and glint items. ([#297](https://github.com/MarrowMC/marrow/pull/297))
- Restore typing, editing, and copy/paste inside mod text fields on vanilla container screens, hide overlays on pause, chat, options, and death screens, unwind `Escape` from front to back, and forward recipe-viewer intents. ([#293](https://github.com/MarrowMC/marrow/pull/293))
- Clamp vanilla `26.4.1` tooltips and right-anchored toasts clear of right-side mod overlays using `HF_OUT_RIGHT_EXCL_X`. ([#312](https://github.com/MarrowMC/marrow/pull/312), [#321](https://github.com/MarrowMC/marrow/pull/321))
- Restore strict FIFO `CMD_EXEC` command execution, prevent `PORT_MIRROR_QUEUE_FULL` overflows during world generation, and fix `save_world` on singleplayer `IntegratedServer`. ([#322](https://github.com/MarrowMC/marrow/pull/322))

### Renderer

#### Improvements

- Add the standalone Bloodstream v2 11-pass HDR shader engine on Renderpearl (Vulkan and Metal 3) with 14 original Signature Shaders, 30 upgraded classic presets, 5 quality profiles (`Flash` through `Overdrive`), 6 transitions, `V` split-screen, `\` vanilla peek, and per-pass GPU timestamp telemetry. ([#278](https://github.com/MarrowMC/marrow/pull/278))
- Cut Bloodstream v2 GPU pass cost and sharpen `CLOUD_NUBIS` cumulus clouds with self-shadowing and warm valley haze. ([#313](https://github.com/MarrowMC/marrow/pull/313))
- Add pure-Blood Vulkan GLSL 450 paired-stage lowering, a `26.4.1` `UberGpuBuffer` terrain-pull prologue, the `BSZP` v1 bundle codec, and a live `.zip` shaderpack runner with parallel `lwjgl-shaderc` compilation, SHA-256 disk caching, strict symlink/size containment, and fail-closed return to vanilla for unsupported packs. ([#239](https://github.com/MarrowMC/marrow/pull/239), [#259](https://github.com/MarrowMC/marrow/pull/259), [#316](https://github.com/MarrowMC/marrow/pull/316))
- Overhaul the native Metal 3 backend (`MetalBackend` and `libmarrow_metal.dylib`) on Apple Silicon with `multiDrawIndirect`, TBDR lossless compression, lock-free generational C slot arrays, 12 added `GpuFormat` mappings, and automatic activation when `libmarrow_metal.dylib` is staged (honoring `--graphicsBackend` and `-Dmarrow.metal=false`). ([#317](https://github.com/MarrowMC/marrow/pull/317))
- Add default-off, capability-gated Renderpearl accelerators on hooks `40..44`: Vulkan barrier/frame-graph dedup, entity and block-entity occlusion culling, HUD mesh caching, visible-only animated sprite uploads, fast `animateTick`, 7-bucket terrain culling, compact `BakedQuad`, fast `SectionCompiler`, `vkGetSemaphoreCounterValue` fence polling, fade-only terrain updates, and bounded async present (opt-in on Windows, on for POSIX with 2 or more CPUs). ([#246](https://github.com/MarrowMC/marrow/pull/246), [#252](https://github.com/MarrowMC/marrow/pull/252), [#264](https://github.com/MarrowMC/marrow/pull/264), [#287](https://github.com/MarrowMC/marrow/pull/287), [#328](https://github.com/MarrowMC/marrow/pull/328))
- Split hot Renderpearl terrain and frame-accelerator methods for JIT compilation, add conservative CPU software occlusion culling (`TerrainSwOccluder`) and 16-slab bucket trimming, pre-multiply terrain `MVP`, skip redundant `main` color clears and depth stores, and add an adaptive padded-frustum `uboOnlyHit` path. ([#328](https://github.com/MarrowMC/marrow/pull/328))

#### Bug fixes

- Honor `TEX_FLAG_LINEAR` and `TEX_FLAG_REPEAT` samplers for `Gpu.texture_upload_rgba8` in `Gpu.mesh_draw_instanced` and `Gpu.vfx_draw` on Vulkan and Metal 3. ([#274](https://github.com/MarrowMC/marrow/pull/274))
- Fix `MRHI` `Vertex32` `uv_rect` sampling, cutout/translucent/unshaded draw ordering, and texture-upload readiness, use the full `3 MiB` usable arena slab per frame, and cancel leftover queued upload chunks when a resource is deleted. ([#284](https://github.com/MarrowMC/marrow/pull/284))
- Switch the `4,096`-slot item-icon atlas to LRU eviction with a 64/frame bake cap that avoids flashing stale evicted icons, and sort GUI sprites tallest-first before shelf packing. ([#298](https://github.com/MarrowMC/marrow/pull/298))
- Fix a `LevelRenderer.compileSections` `NullPointerException` when teleporting with behind-camera shadow compilation active, and remove a 16-block tint seam on mixed water and ice/glass sections. ([#313](https://github.com/MarrowMC/marrow/pull/313))
- Fix Metal 3 sampler mip-filter parity, the `CloudRenderer` `setVertexBuffer(0, null)` crash, and the `IOAccelerator` memory leak. ([#317](https://github.com/MarrowMC/marrow/pull/317))

### CLI & Installers

#### Improvements

- Wire `marrow play <pack> --prism` to create playable PrismLauncher Minecraft `26.4.1` instances, failing closed when a mod lacks a compatible prebuilt `.clot` layer and skipping redundant `code` and `assets` downloads. ([#302](https://github.com/MarrowMC/marrow/pull/302))
- Pack deterministic per-namespace block texture atlases (`marrow/<ns>/atlas_main.png` and `atlas_manifest.json`) in `marrow fuse` (`5/5` atlases, `1,171` sprites plus `32` standalone, dropping `Missing texture` warnings from `28` to `0`). ([#281](https://github.com/MarrowMC/marrow/pull/281))
- Merge overlapping tag JSONs and auto-emit `314` `26.4.1` `c:*` conventional tags in `marrow fuse` (dropping unloaded recipes from `858` to `0` and growing `mineable/pickaxe.json` from `3` to `627` blocks on the 6-mod pack). ([#280](https://github.com/MarrowMC/marrow/pull/280))
- Live-reload changed client `assets/` in `marrow dev` without modifying the `.clot` on disk, watch `data/` with `needs_restart` reporting, and emit a `building` event when a compile starts. ([#304](https://github.com/MarrowMC/marrow/pull/304))
- Add real-input GUI node clicking, item-conservation assertions, pixel sanity checks, a four-source strict log gate, stitched contact-sheet PNGs, and five `26.4.1` playtest scenarios to `marrow e2e` and `marrow mc-driver`; live `26.4.1` runs at `9ef283d3` (no `-Xss8m`) passed `5/5` scenarios (`1,230/1,230` checks, including JVM relaunch and all 5 `.msav` files) on Windows Vulkan with `--strict-input --strict-logs` and `3/3` scenarios (`399/399` steps, `0` Metal validation errors) on macOS Apple Silicon native Metal 3 with `MTL_DEBUG_LAYER=1`. ([#292](https://github.com/MarrowMC/marrow/pull/292), [#322](https://github.com/MarrowMC/marrow/pull/322))
- Emit `compatible_sdk_schema_hashes` in `release.json` automatically from `packages/sdk/opcodes_gen.blood` during tagged releases. ([#253](https://github.com/MarrowMC/marrow/pull/253))

#### Bug fixes

- Stage local `.Path` package dependencies (direct and transitive) inside a mod directory during `marrow test` and `marrow fuse --compile`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#230](https://github.com/MarrowMC/marrow/pull/230))
- Support standalone mod directories outside a Marrow workspace in `marrow check`. ([#250](https://github.com/MarrowMC/marrow/pull/250))
- Search `$MARROW_LIB_DIR` for the installed runtime in `marrow install --prism` and `marrow doctor`. Thanks [@B0redDev](https://github.com/B0redDev). ([#261](https://github.com/MarrowMC/marrow/pull/261))
- Harden `marrow install --prism` for `26.4.1` with canonical artifact filenames, `libmarrow_metal.dylib` staging on macOS, and `instance.cfg` defaults that preserve existing user settings. ([#290](https://github.com/MarrowMC/marrow/pull/290))
- Detect traps and quarantines in `marrow dev` using structured `trap_msg` and `quarantined` fields instead of matching log words like `trapdoor`. ([#300](https://github.com/MarrowMC/marrow/pull/300))
- Enforce mod-repo asset override and promoted recipe precedence in `marrow fuse`, validate `crafting_transmute` recipes, and handle empty block-model parents. ([#301](https://github.com/MarrowMC/marrow/pull/301))
- Update PrismLauncher instances so mods installed with `marrow add <id> --instance` actually load when the game starts. Thanks [@B0redDev](https://github.com/B0redDev). ([#315](https://github.com/MarrowMC/marrow/pull/315))
- Pick the newest compatible prebuilt `.clot` layer in `marrow add`, `play`, `sync`, and `update` when no exact SDK schema match exists. Thanks [@B0redDev](https://github.com/B0redDev). ([#325](https://github.com/MarrowMC/marrow/pull/325))
- Fetch the state read by `mc-driver` assertions before the game quits, including after `relaunch`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#324](https://github.com/MarrowMC/marrow/pull/324))
- Fix consecutive `block_state` polling in `marrow e2e` and `mc-driver`. ([#322](https://github.com/MarrowMC/marrow/pull/322))

### Site & Docs

#### Improvements

- Clarify across `marrowmc.com`, `/docs/`, `llms.txt`, and `README.md` that Marrow targets Minecraft `26.4.1` only (no `1.7.10`, `1.21.1`, or `26.1.2`, and no Forge/Fabric/NeoForge JAR loading), and remove the last `1.7.10` screenshot from `README.md`. ([#251](https://github.com/MarrowMC/marrow/pull/251))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/v0.3.5...v0.3.6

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
