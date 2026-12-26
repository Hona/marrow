# Marrow Mod Porting Playbook

Standard operating procedure for `MarrowMC`-maintained unofficial ports of permissively licensed Minecraft mods to standalone Marrow in Blood for Minecraft `26.4.1`. Authors publishing their own mod (or an author-authorized or author-maintained port) from their own repo to `MarrowMC/registry` are not limited to this list; see [`MarrowMC/registry` allowed licenses](https://github.com/MarrowMC/registry#allowed-licenses).

## North Star: Core First, Zero Half-Measures

**The goal is the best mod loader, not the fastest shortcut port.**

Every ported mod is both a complete, faithful replacement for players and a stress test for Marrow itself.

- **100% functional parity:** Port every block, item, recipe, tag, loot table, advancement, worldgen feature, entity, effect, GUI, tooltip, HUD element, keybind, command, config option, texture, model, animation, particle, sound, and translation. No toy demos, no stubs, and no silently dropped features.
- **Fix Marrow, never hack the mod:** When a mod needs a missing SDK opcode, lifecycle hook, host event, renderer feature, audio path, input/keybind hook, or E2E primitive, do not work around it inside mod code. Do not fake gameplay with `Admin.exec_cmd`, polling loops, skipped features, or hidden shims. Design and add one clean, general, mod-agnostic primitive in `MarrowMC/marrow` (with explicit capability gating, `///` docs, `abi-gen`, `SimHost` support, `mc264` wiring, tests, and `site/` docs).
- **Standalone only:** Zero Forge, NeoForge, Fabric, Quilt, Sodium, Iris, Mixin, ASM, or reflection dependencies.
- **Clean-room Blood:** Write all `.blood` code from scratch following `site/docs/specs/MARROW_ARCHITECTURE.md` and `site/docs/specs/DESIGN_BIBLE.md`.

## Phase 0: License, Provenance, and Security Gate

Fail closed before copying a single file.

1. **Allowed upstream licenses only (`MarrowMC` imports and unofficial ports):** `MIT`, `BSD-2-Clause`, `BSD-3-Clause`, `Apache-2.0`, `CC0-1.0`, and `Unlicense`. Never rely on a Modrinth or CurseForge badge alone; inspect the actual upstream repository at a pinned commit SHA. (Copyleft mods under `MPL-2.0`, `LGPL-3.0-only`, `LGPL-3.0-or-later`, `GPL-3.0-only`, or `GPL-3.0-or-later`, plus non-commercial community-only `CC-BY-NC-SA-4.0` entries with `official: false` outside `github.com/MarrowMC/*`, are accepted in `MarrowMC/registry` when published from the author's own repo using the exact SPDX ID in `ALLOWED_LICENSES`.)
2. **Treat upstream as untrusted static data:** Never run upstream `gradlew`, build scripts, tests, Java code, binaries, or git hooks. Clone with hooks disabled (for example `git -c core.hooksPath=NUL clone --depth 1` on Windows or `/dev/null` on Unix) into an isolated scratch folder outside the mod repository.
3. **Audit nested and asset licenses:** Inspect root `LICENSE*`, `COPYING*`, `NOTICE*`, `THIRD_PARTY_NOTICES*`, `CREDITS*`, `README*`, and mod metadata (`neoforge.mods.toml`, `mods.toml`, `fabric.mod.json`). Recursively scan `src/` and `assets/` for nested license, readme, or credit files, especially:
   - `LICENSE.ASSETS` or `LICENSE_ASSETS` splits (code MIT, assets ARR or CC-BY-NC).
   - `sounds/_credits.txt`, music discs, and bundled fonts (often `CC-BY-3.0`, `CC-BY-NC`, or ARR).
   - `textures/gui/*.png` derived from vanilla Mojang container sheets (rebuild with Marrow's native `kit_vanilla` / `ui` 9-slice bevels instead of bundling Mojang art).
   - Leftover tutorial-template `LICENSE` files whose copyright holder does not match the mod author.
   - Missing `LICENSE` files in the repo tree.
4. **Handle mixed assets strictly:** If core art is non-permissive, stop and do not port the assets. If only isolated secondary files (such as a few `CC-BY-3.0` sound effects) fall outside the allowlist, exclude them, create clean-room `CC0`/`MIT` replacements, and record every exclusion in `THIRD_PARTY_NOTICES.md`.
5. **Preserve attribution:** Ship `LICENSE`, verbatim `LICENSE-UPSTREAM`, and `THIRD_PARTY_NOTICES.md` (pinned repo URL, branch/tag, commit SHA, license blob SHA, exclusions, and third-party credits). Label the mod clearly as an **unofficial Marrow port** (not made by, endorsed by, or affiliated with the upstream authors) in `marrow.blood`, `README.md`, and release notes.

## Phase 1: Exhaustive Parity Manifest (`PARITY.md`) and SDK Gap Audit

Before writing implementation code, inspect the pinned upstream version (prefer latest `26.x`, else latest `1.21.x`) and write `PARITY.md` in the mod repo with exact upstream counts and a status column (`todo`, `done`, `blocked:<issue>`) for every surface:

1. **Blocks:** ID, `BlockState` properties, `VoxelShape` (collision, outline, occlusion), hardness, blast resistance, tool tier and `requires_tool`, light emission and opacity, render layer (`solid`, `cutout`, `translucent`), sound group, flammability, waterlogging, placement/facing rule, redstone/comparator behavior, random ticks, and block entity state.
2. **Items:** ID, max stack, durability, rarity, creative tab, food values (nutrition, saturation, eat duration, effects, remainder container), tool/weapon/armor stats, enchantability, data components, `use` / `useOn` / `useOnEntity` / `finishUsing` / `leftClick` / `inventoryTick`, cooldowns, tinting, fuel burn time, and compost chance.
3. **Creative tabs:** ID, title translation key, icon item, and exact item list.
4. **Recipes:** Shaped, shapeless, special, transmute, smelting, blasting, smoking, campfire, stonecutting, smithing, and every custom mod recipe type, plus recipe-viewer visibility.
5. **Data and worldgen:** Tags (`minecraft:*`, `c:*`, and mod tags), loot tables, loot modifiers, advancements, enchantments, damage types, features, biomes, structures/jigsaws, dimensions, and villager trades/professions/POIs.
6. **Entities, effects, fluids, and particles:** Every registered type, hitbox, AI/physics, stats, drops, and renderer.
7. **GUIs, HUDs, and tooltips:** Every screen, slot, button, tab, toggle, slider, text field, scrollbar, progress bar, tooltip, HUD exclusion rect, and mouse/keyboard shortcut.
8. **Keybinds:** Every binding, default key, category, conflict context, hold vs toggle, and Controls-screen rebinding.
9. **Commands:** Every server and client command, subcommand, argument, permission level (`0..4`), and error message.
10. **Config:** Every option, type, default, min/max, side (client/server), reload behavior, and config screen.
11. **Networking:** Every C2S and S2C message, payload layout, size bounds, validation rules, and sync triggers (join, chunk load, state change, screen open).
12. **Visuals and rendering:** Blockstates, block models, item models, `26.4.1` `assets/<ns>/items/<id>.json` definitions, `.mcmeta` animations, biome/item tints, dynamic 3D/BER rendering, in-world item/text rendering, emissives, and particles.
13. **Audio:** Every `sounds.json` event, `.ogg` file, subtitle key, category, volume/pitch, trigger site, and license status.
14. **Localization:** Complete `en_us.json` plus valid upstream translations; zero raw translation keys visible in-game.
15. **Cross-mod interop:** `PortBus` (items, fluids, energy, chemicals), `JEI` (recipes, ingredients, exclusions, transfers), and vanilla hoppers, comparators, droppers, dispensers, and pistons.
16. **Security and conservation invariants:** Every dupe, desync, spoofed-packet, and permission edge case.

Map each row against the current Marrow SDK (`packages/sdk/opcodes_gen.blood`, `packages/sdk/services_v2.blood`, `packages/core/wire/lib.blood`, `packages/game/content/`). For every missing primitive, record a **Core Gap Spec** with:
- Exact player-facing behavior blocked and which other mods share the need.
- Exact unobfuscated Minecraft `26.4.1` class and method involved.
- Why existing SDK opcodes/hooks cannot express it cleanly.
- Minimal, general, capability-gated SDK opcode/hook/content-def proposal (including `SimHost` semantics and error/denial behavior).

File the gap (in `site/docs/ledgers/BLOCKERS.md` or a `MarrowMC/marrow` issue using `.github/ISSUE_TEMPLATE/*.yml`) and add it to Marrow core before marking the mod complete. Never cut a release with open `blocked` rows in `PARITY.md`.

## Phase 2: Repository Layout and Naming

- **Mod ID and repo name:** `MarrowMC/registry` enforces `/^[a-z][a-z0-9-]{1,62}$/` (no underscores). Use pure lowercase alphanumeric (`[a-z][a-z0-9]+`, such as `farmersdelight`, `storagedrawers`, `tomsstorage`) for `marrow.blood` `id`, `package.blood` `name`, Blood `namespace`, repo `MarrowMC/<id>`, and registry `mods/<id>.json`.
- **Minecraft resource namespace:** Keep the exact upstream namespace under `assets/<ns>/`, `data/<ns>/`, and `ContentPackBuilder` (for example `toms_storage`, `modern_industrialization`, `farmersdelight`). If a core tool assumes `ns == mod.id`, fix that assumption in Marrow core.
- **Required files:**
  - `.github/CODEOWNERS` and `.gitignore` (ignore `.blood/`, `.toolchain/`, `dist/`, `*.clot`, `*.bmod`, `marrow.lock`, `generated_dispatch.blood`)
  - `LICENSE`, `LICENSE-UPSTREAM`, `THIRD_PARTY_NOTICES.md`
  - `README.md`, `CHANGELOG.md`, `PARITY.md`
  - `marrow.blood` (declarative `Mod { ... }`, minimal `caps`, exact `hooks`, `mc: ["26.4.1"]`, `sdk: "^0.3.x"`; set `include_c_tags: true` whenever the mod references `#c:*` tags)
  - `package.blood` (`caps: []`, zero `ffi:`, `marrow.blood` listed in `unloaded`, minimal SDK/kit deps)
  - `assets/` and `data/` (verified permissive static resources, migrated to `26.4.1` layout)
  - Optional `resourcepacks/<pack_id>/` built-in client resource packs (`pack.mcmeta`, optional `pack.png`, and `assets/<ns>/...`; `<pack_id>` and `<ns>` must match `[a-z0-9_.-]+`, no `data/`). `marrow pack` includes them in `<id>-assets-<blake3>.zip`, `marrow fuse` stores them under `marrow_packs/<mod_id>/<pack_id>/` without copying them into Blood compile staging, synthesizing `items/*.json`, or claiming `MCAT` namespaces, and `MarrowPackResources` registers each pack as `<mod_id>:<pack_id>` in Options -> Resource Packs. Add an optional `"marrow"` object to `pack.mcmeta` with `"title"` (non-empty string, defaults to `<pack_id>`), `"activation"` (`"optional"` default, `"default_enabled"`, or `"always_enabled"`), and `"only_loaded_namespaces"` (boolean, default `false`; when `true`, exposes only `minecraft`, the owning `mod_id`, and namespaces present in `marrow:virtual` or `BuiltInRegistries.ITEM`). Newly seen `default_enabled` packs are placed above `marrow:virtual` (and below user packs) and recorded in `<gameDir>/.marrow/seen-resourcepacks.txt` so player opt-outs persist across restarts.
  - Optional `resourcepacks/<name>/` off-by-default server data packs declared in `marrow.blood` via `data_packs: ["<name>"]` (up to `32` per mod, `<name>` `1..=64` bytes matching `[a-z0-9_.-]+`, no leading/trailing `.`, `..`, or Windows reserved stems; rejected on `side: .Client` and reserved mod IDs `file`, `marrow`, `minecraft`). Each folder holds `pack.mcmeta` (JSON object with required `"pack"` object; optional `"marrow"` object supports `"title"` and `"activation": "optional"` only), optional `pack.png`, and `data/<ns>/...` (no `assets/`, symlinks, or junctions). `marrow fuse` stores them under `marrow_datapacks/<mod_id>/<name>/` without merging into always-on `data/`, `VirtualPackV2` applies the same `SERVER_DATA` filtering rules in isolation, and `MarrowPackResources` offers each pack to the server `PackRepository` (integrated and dedicated) as `<mod_id>/<name>` with `PackSelectionConfig(false, Pack.Position.TOP, false)` and `shouldAddAutomatically() == false`.
  - `tests/e2e/` (deterministic live scenarios, parity cases, golden PNG snapshots)
  - `docs/cover.webp` (real standalone `26.4.1` screenshot, WebP `q=86-90`, effort 6)

## Phase 3: Implementation Rules and Known Pitfalls

Every rule below comes directly from real `26.4.1` defects fixed across `Ender IO`, `LaserIO`, `Mekanism`, `Refined Storage 2`, and `JEI`.

1. **Box live state behind `std.Box<T>`:** Anchor mod state with SDK v3 `marrow.StateLease` (`packages/sdk/state.blood`) holding an 8-byte `std.Box<LiveState>`. Never place large structs directly in `std.hot` or hook stack frames. The Windows JVM render thread has a 1 MiB stack; keep peak hook stack frames well under 128 KiB.
2. **Link creative tabs by `id_hash`:** `TBL_CREATIVE_TAB` sorts by `id_hash` and shifts in multi-mod packs. Always use `add_creative_tab_with_icon` and `add_item_in_tab`, never raw integer tab or icon indices.
3. **Tag mod block states with `marrow.mod_block_state(def_idx)`:** Apply this for both runtime block placement and worldgen/chunk-gen writes.
4. **Preserve directional and dynamic blockstates:** Declare `facing`, `state_bits`, `BlockState` properties, and `BLK_FACE_CLICKED` (for 6-way face-attached blocks). Do not flatten directional blocks to a single default variant. Sync lit, active, open, age, and filled states back to the real world blockstate via `WorldRead.block_state_name` / `block_state_id` and `WorldWrite.set_block`.
5. **Point flat-icon blocks at `<ns>:item/<id>`:** In `assets/<ns>/items/<id>.json`, doors, trapdoors, bars, ladders, chains, panes, signs, seeds, crops, and heads must reference `<ns>:item/<id>` whenever an upstream item model exists, not a missing or awkward `block/<id>`.
6. **Cancel handled interaction events:** Call `marrow.Core.cancel_event()` in `on_block_interact` and `on_item_action` whenever the mod consumes the click. Otherwise right-clicks fall through to in-air `use()`, fire twice, or open a GUI behind a tool action. When a mod only reacts after other mods (such as claim protection) and vanilla accept a block click, subscribe to `.BlockInteractCommitted` (`on_block_interact_committed()`) instead of `.BlockInteract`.
7. **Keep UI state session-only (no ghost screens):** Never persist `active_screen` in `config/<id>.bcfg` or world save blobs. Prefix transient runtime keys with `__` (for example `<id>.__active_screen`). Clear open screens, focus, and carried cursor state on `on_world_load` (`.Loaded`, `.Absent`, and `.Failed`) and `on_shutdown`.
8. **Two-step `Escape` and safe cursor refunds:** First `Escape` blurs a focused text box; second `Escape` closes the screen. Closing a screen, disconnecting, shutting down, or breaking the backing block must refund any carried stack to the player inventory (preserving `meta_id` and components) and drop overflow in-world.
9. **Handle rapid clicks and pending inventory sync:** Handle `SlotAction.PickupAllMatching` on a second click within 250 ms without swallowing a rapid merge-then-pickup. Guard pending `set_player_slot` writes against stale host-mirror echoes.
10. **Keep dismantle and break drops atomic:** When dropping a custom or stateful item on wrench-dismantle or break, remove the block (`set_block(..., 0)`) or call `Core.suppress_vanilla_drops()` so the block is never duplicated, and preserve full `meta_id`/components on the dropped item.
11. **Keep `PortBus` outputs visible and render endpoint arms:** Never strand items, fluids, or energy in staged `PortBus` buffers when no neighbor endpoint exists; reclaim staged buffers when opening a GUI. Render pipe/cable/conduit arms into adjacent `PortBus` endpoints regardless of placement order.
12. **Publish HUD exclusion rectangles:** Call `Ui.exclusions` for every protruding tab, side drawer, and floating widget so `JEI` and other overlays never draw over them.
13. **Use SDK `batch3d` helpers:** Do not depend on the internal `gpu` package from a mod. Reuse and destroy GPU mesh/texture handles cleanly; never allocate unbounded GPU resources per frame. Pack `0..=15` block and sky light levels with `marrow.pack_mesh_light` (`0..=240`) for `MeshInstance.light_mat`; `WorldItemInstance` and `WorldTextCmd` (`Gpu.world_text_draw`) take raw `0..=15` light levels instead.
14. **Check `CommandEvent.perm_level` (`0..4`):** `on_command_exec` receives commands from non-op players too. Enforce `perm_level` on every privileged command and subcommand.
15. **Migrate assets and data to Minecraft `26.4.1`:**
    - Add `assets/<ns>/items/<id>.json` client item definitions for every item and block-item.
    - Use singular `data/<ns>/recipe/`, `loot_table/`, `advancement/`, `tags/item/`, `tags/block/`.
    - Ensure `.mcmeta` animation `frames` lists are non-empty when present and cooking recipes specify `cookingtime`.
    - Remove or replace broken `builtin/entity` models and orphan advancements.
    - Convert or cleanly handle loader-specific recipe serializers and conditions (`neoforge:conditions`, `fabric:load_conditions`, custom data-preserving recipes).
16. **Follow `blood 0.0.23` and `DESIGN_BIBLE.md`:**
    - No `let mut`, no `/* */`, no `as` casts, no `@derive(Clone)`, explicit `pub`/`priv` on top-level items and struct fields, `.len()`.
    - Bind local copies for nested `SaveReader` and decoded item structs.
    - Put `///` doc comments directly above every `pub` item with no blank line between them.
    - Guard hot tick and render paths with `@budget(max_heap_allocs: 0)`.
    - Snap all UI to the integer `gui_scale` pixel grid (`0px` radius, stepped 9-slice bevels, recessed inset wells, chunky pixel font with hard 1px shadow, zero rounded pills or web-style cards).
    - Log any Blood compiler/stdlib bug or gap in `site/docs/ledgers/BLOOD_FEEDBACK.md`.

## Phase 4: Anti-Exploit, Dupe, and Security Gate

Every mod must verify these invariants in both unit tests and live play:

- **Strict conservation:** Items, fluids, energy, and XP satisfy `before == after` (minus exact recipe/action cost) across LMB, RMB split, shift-click, double-click gather, drag-paint, number-key swap, drop, backdrop click, rapid `< 250 ms` clicks, `Escape` with carried stack, block break while GUI is open, concurrent players, concurrent hopper/`PortBus` transfer, chunk unload, and save/reload.
- **Server-authoritative `NetC2s`:** Never trust client-supplied stacks, counts, slot indices, costs, XP, coordinates, entity IDs, or permissions. Validate message length, active screen/`container_id`, player alive state, same dimension, reach distance (unless explicitly wireless), ownership, and rate limits. Reject `<= 0`, `> max_stack`, `NaN`/infinite floats, and integer overflow/underflow.
- **No self-nesting or open-bag dupes:** Backpacks, pouches, and item-backed containers cannot be inserted into themselves, and cannot be moved, swapped (including hotbar number keys and offhand `F`), or dropped while their own screen is open.
- **Atomic survival costs:** Creative consumes 0; Survival checks then deducts items, durability, or XP atomically (never grant a teleport, output, or unlock if deduction fails, and never deduct if the action fails).
- **Metadata preservation:** Enchantments, custom names, durability, potion data, nested containers, and mod components (`meta_id`) survive every transfer, sort, storage block, grave, backpack, break, and reload. Reject `META_ID_INVALID`, and persist canonical `MCP1` patches across world reload rather than raw session `meta_id` values.
- **Fail-closed parsing:** Malformed `NetC2s` packets, truncated or corrupt `.msav` blobs, and oversized rename/search/command strings fail cleanly with zero traps and bounded memory.
- **No GUI/input/GPU leaks:** While a mod screen is open, the mouse stays ungrabbed, camera yaw/pitch do not drift, clicks on the backdrop do not hit the 3D world, and overlays do not leak onto `TitleScreen`, `PauseScreen`, or `ChatScreen` unless explicitly part of the mod.

## Phase 5: Unit, Property, and Conservation Tests

Run `marrow test . --sdk <sdk-dir> --db <unique-temp-db>` covering:

- Every subsystem, recipe type, block/item behavior, command (op and non-op), keybind, and config option on `marrow.SimHost`.
- Malformed/spoofed `NetC2s` packets and out-of-reach, dead, or wrong-dimension callers.
- Save/load round-trips plus truncated/corrupt byte rejection.
- Seeded randomized inventory/GUI click-sequence conservation tests (zero dupe, zero void, metadata intact).
- `@budget(max_heap_allocs: 0)` checks on hot tick and render functions.

### Mandatory `marrow fuzz` conservation gate

Every mod that moves, stores, crafts, drops, or transforms items or stateful blocks must pass `marrow fuzz` against the compiled `.clot` and runtime library before release. Run the baseline pass:

```sh
marrow fuzz --clot <mod.clot> --dll <marrow-lib> \
  --seed 0x6D6172726F77 --runs 200 --steps 100 \
  --fault-rate 0.05 --timeout-sec 300 --out-dir <repro-dir> --json
```

Run a second pass with a different `--seed` and `--fault-rate 0.25` (keeping `--runs 200 --steps 100 --timeout-sec 300`). Fix every violation using these rules:

- **Cancellable breaks:** Cancel the break when a drop fails so neither the block nor its contents are lost.
- **Committed breaks:** Persist failed drops and retry them instead of voiding items.
- **Slot writes:** Roll back the matching mutation when a slot write fails so partial writes never dupe or void stacks.
- **Invalid metadata IDs:** Reject `META_ID_INVALID` before mutating state or spawning drops.
- **Reload-safe components:** Persist canonical `MCP1` patches across world reload rather than raw session `meta_id` values.

## Phase 6: Live Headless Minecraft `26.4.1` E2E, Audio, and Video Keyframe Gate

A port is **not done** until it passes against the real compiled `marrow.dll`/`.so`/`.dylib`, `marrow-agent-core.jar`, and fused `.clot` on unmodified vanilla Minecraft `26.4.1`.

- **Silent, non-intrusive launch:** Use `ALSOFT_DRIVERS=null`, `tutorialStep:none`, `narrator:0`, `soundCategory_master:0.0`, `javaw.exe` (hidden, no focus steal on Windows), `-Dmarrow.headless=true`, `-Dmarrow.mc=26.4.1`, isolated temp `--gameDir`, unique `--agent-port`, `--strict-input`, and `--strict-logs`. Never edit PrismLauncher profiles or saves.
- **Strict log hygiene:** Zero `VerifyError`, `WrongMethodTypeException`, `MC_FONT_NOT_LOADED`, `MC_FONT_MISSING`, `FileNotFoundException` for mod assets, missing texture/model/blockstate/item-def errors, recipe/tag/loot/advancement parse errors, missing sound errors, mod traps, `SDK_SCHEMA_HASH` mismatches, or `Can't keep up!` spikes. Clean exit code `0`.
- **Required live scenarios (real keys and raw physical mouse coordinates):**
  1. **Creative tab and icons:** Correct tab icon and localized title; every item renders with zero purple-black missing textures and correct flat vs 3D icons.
  2. **Placement, rotation, and states:** 4-cardinal (and 6-way where applicable) real right-click placement; verify `props.facing`, `front != back`, `N == S`, `E == W`, collision/outline shapes, lit/active/growth states, and 3D/BER rendering from multiple angles.
  3. **Full survival gameplay loop:** Exact 1-consume placement, crafting real recipes, exercising every block/item/tool/food mechanic, hold-break with right and wrong tool (exact drop and metadata), shift+right-click, every keybind, every command (op and non-op), and config changes.
  4. **Every GUI clicked end to end:** Real physical mouse clicks for LMB, RMB split, shift-click, rapid merge-then-pickup, scroll, text typing + `Backspace`, buttons/tabs/toggles, backdrop click (no world click-through, no camera drift, mouse ungrabbed), `Escape` with carried stack (exact refund), and overlay absence on `PauseScreen` and `ChatScreen`.
  5. **Persistence and reload:** Save, clean quit `0`, relaunch against the same `--gameDir`, verify all blocks, blockstates, inventories, metadata, and configs persisted, and verify no ghost screen reopens.
  6. **Dual-resolution check:** Verify both `1280x720` (`guiScale: 2`) and `3440x1440` (`guiScale: 3`) so HUD anchors, tooltips, and GUIs never clip, drift, or overlap on ultrawide displays.
  7. **Silent audio verification (when the mod has sounds):** Run a pass with `ALSOFT_DRIVERS=wave` and `ALSOFT_WAVE_OUT=<temp.wav>` (`soundCategory_master:1.0`, `soundCategory_music:0.0`), trigger the mod's sound events, and confirm non-silent output with `ffmpeg -i <temp.wav> -af volumedetect -f null -` plus zero missing-sound log errors.
  8. **Multi-mod interop:** Fuse and boot alongside `JEI` (plus `Refined Storage 2`, `LaserIO`, or `Mekanism` for storage/tech/`PortBus` mods) to confirm zero creative-tab drift, zero HUD overlap, and live cross-mod transfers.
- **Gameplay video and keyframe visual inspection (mandatory):**
  1. Record a real gameplay video (`.webm`, VP9, `< 25 MiB`, muxing Opus audio when the mod has sounds) showing the end-to-end player workflow in motion. `POST /record/start` fails closed when unsupported (HTTP `501` for unimplemented codecs or hosts without a live frame-readback backend, including `26.4.1` Renderpearl, and HTTP `409` on dedicated servers); encode gameplay videos from sequential `/screenshot` frames with `ffmpeg` when needed.
  2. Extract sequential full-resolution keyframes (and a contact sheet) directly from the recorded `.webm` with `ffmpeg`, plus zoomed crops of HUDs, tooltips, slot icons, text, and 3D block faces.
  3. Visually inspect **every** screenshot and extracted video keyframe. Check for missing textures, wrong icons, dark/inverted faces, Z-fighting, floating or clipped geometry, misaligned slots, blurry borders, clipped/overlapping text, raw translation keys, wrong tints, ghost screens, cursor desync, and broken animations or mechanics.
  4. Fix every defect found, rebuild, re-record, and re-inspect before declaring the port done.

## Phase 7: Packaging, Release, and Registry

1. **Sandbox check and fuse:** Run `marrow check . --sandbox` and fuse the release `.clot` with `marrow fuse`. Pass `--allow-files` (for `.Files`, supported on `marrow check` and `marrow fuse` only) or `--allow-input-write` (for `.InputWrite` and `.MenuWrite`) alongside `--sandbox` only when the mod declares those capabilities. When fusing a standalone `.clot` that depends on external non-`marrow/*` mods, pass `marrow fuse --allow-external-deps` so missing external dependencies stay recorded in `MCAT` while version conflicts, cycles, self-dependencies, and missing `marrow/*` dependencies still fail closed.
2. **Pack:** Run `marrow pack . -o <out-dir> --json` to produce `<id>-<ver>.marrow` and (when `assets/`, `data/`, or `resourcepacks/` exist) `<id>-assets-<blake3>.zip`.
3. **Pre-push hygiene scan:** Confirm zero em dashes (`U+2014`), zero hardcoded local user paths, zero tokens/secrets, zero AI model IDs or codenames, zero `TODO`/`TBD` stubs, and zero committed `.clot`/`.bmod`/`.blood/`/`.toolchain/` binaries.
4. **Repository protection:** Configure squash-only merges, `delete_branch_on_merge`, `protect-main`, and `protect-all-tags` rulesets.
5. **Release (only after 100% pass):** Write the curated `## YYYY-MM-DD v0.0.1` entry in `CHANGELOG.md` (following `site/docs/specs/VERSIONING.md` Section 9.1), tag `v0.0.1`, and publish a GitHub pre-release with `--notes-file`, attaching the `.marrow`, optional `assets-*.zip`, and demo `.webm`.
6. **Registry entry:** Validate `mods/<id>.json` with `MarrowMC/registry/scripts/validate.ts` (canonical `category` and `CAP_PERMISSIONS`, `upstream` block, pinned BLAKE3-256 hashes, `cover` URL). Keep the `versions` array **oldest-first** and append new versions at the end, because `latestNonYanked` reads backward from `versions.length - 1`. Write player-facing `versions[].notes` in 1 to 2 short, plain sentences with no commit SHAs, `snap-*` labels, `SDK_SCHEMA_HASH`, `0x...` hex values, or internal PR or gap IDs. Submit to `MarrowMC/registry` once the mod's required Marrow SDK version is published in `runtime.json`.