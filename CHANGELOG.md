# Changelog

What changed in Marrow, newest first.

## 2026-12-26 v0.3.14

### Highlights

- **SDK v3 Grows from 758 to 764 Opcodes (Zero Breaking ABI Changes)**: `ABI_SCHEMA_HASH` stays `0x85489C13272F9C82` (`EXT_HOOK_COUNT = 19`), and `SDK_SCHEMA_HASH = 0x7F4F8C1AB3A125D2` keeps all `148` prior additive ABI v4 hashes compatible (`149` total, including `v0.3.13`). You can now inspect campfire slots and timers, villager professions and restock state, active effect categories and timing, mob egg/scute/sniff cooldowns, `ItemDisplay` stacks, and `BlockDisplay`/`FallingBlockEntity` block states through `marrow.WorldRead`. ([#1156](https://github.com/MarrowMC/marrow/pull/1156), [#1158](https://github.com/MarrowMC/marrow/pull/1158), [#1161](https://github.com/MarrowMC/marrow/pull/1161), [#1163](https://github.com/MarrowMC/marrow/pull/1163), [#1165](https://github.com/MarrowMC/marrow/pull/1165))
- **Creative `Search Items` Tab Works Again**: You can now search the vanilla creative inventory by item name or `#tag` again on Minecraft `26.4.1`, with zero mods or with custom mod creative tabs. Marrow now syncs `SessionSearchTrees` whenever it rebuilds `CreativeModeTabs`, without leaking operator-only items to non-operators. ([#1157](https://github.com/MarrowMC/marrow/pull/1157))
- **Safer PrismLauncher Installs**: `marrow install --prism` and `marrow play --prism` now stop before touching any file when an existing instance is unreadable, has a corrupt `mmc-pack.json`, has invalid UTF-8 in `instance.cfg`, or targets a different Minecraft version. Your existing instance settings stay intact instead of being overwritten or paired with a mismatched Marrow patch. ([#1166](https://github.com/MarrowMC/marrow/pull/1166))

### SDK

#### Improvements

- Mirror loaded `Display.ItemDisplay` stacks in slot `0` (`ENTITY_HAND_MAIN`) of `WorldRead.entity_item` and `entity_item_details` on client and server, and add common `WorldRead.entity_block_state` (`OP_WR_ENTITY_BLOCK_STATE = 0x07B9`, `.WorldRead`) for loaded `Display.BlockDisplay` and `FallingBlockEntity` instances (keeping `minecraft:air` as `.Some(0)` distinct from `.None`). Thanks [@dillyyss](https://github.com/dillyyss) for [#1162](https://github.com/MarrowMC/marrow/issues/1162). ([#1165](https://github.com/MarrowMC/marrow/pull/1165))
- Add server-only `WorldRead.entity_drop_timer(entity) -> Option<EntityDropTimer>` (`OP_WR_ENTITY_DROP_TIMER = 0x07B8`, `.WorldRead`) returning remaining `i64` ticks for loaded `Chicken` (`ENTITY_DROP_TIMER_EGG = 1`), `Armadillo` (`ENTITY_DROP_TIMER_SCUTE = 2`), and `Sniffer` (`ENTITY_DROP_TIMER_SNIFF = 3`) entities, keeping `0` ticks distinct from `.None`. Thanks [@dillyyss](https://github.com/dillyyss) for [#1160](https://github.com/MarrowMC/marrow/issues/1160). ([#1163](https://github.com/MarrowMC/marrow/pull/1163))
- Add server-only `WorldRead.entity_effects_ex` (`OP_WR_ENTITY_EFFECTS_EX = 0x07B7`, `.WorldRead`) with exact effect categories and monotonic elapsed milliseconds since application and latest accepted update (effects loaded from save data report unknown timing explicitly). Also add `ENTITY_EFFECT_FLAG_HARMFUL` (`1 << 4`), `ENTITY_EFFECT_FLAG_NEUTRAL` (`1 << 5`), `ENTITY_EFFECT_FLAG_CATEGORY_MASK`, `entity_effect_category_flag`, and `entity_effect_category_from_flags` on the unchanged 20-byte `EntityEffect` (backwards-compatible with older `.clot`s). Thanks [@dillyyss](https://github.com/dillyyss) for [#1159](https://github.com/MarrowMC/marrow/issues/1159). ([#1161](https://github.com/MarrowMC/marrow/pull/1161))
- Add common `WorldRead.villager_info` (`OP_WR_VILLAGER_INFO = 0x07B5`, `.WorldRead`) for a villager's or zombie villager's synced profession, biome type, merchant level, work-sound flag, plain name, and translation key, plus server-only `WorldRead.villager_restock` (`OP_WR_VILLAGER_RESTOCK = 0x07B6`, `.WorldRead`) to read restock state without lazily generating trades or exposing trade contents. Thanks [@dillyyss](https://github.com/dillyyss) for [#1154](https://github.com/MarrowMC/marrow/issues/1154). ([#1158](https://github.com/MarrowMC/marrow/pull/1158))
- Add server-only `WorldRead.campfire_info(dim, x, y, z) -> Option<CampfireInfo>` (`OP_WR_CAMPFIRE_INFO = 0x07B4`, `.WorldRead`) returning all four slots and per-slot `cooking_progress`/`cooking_time` timers (clamped `>= 0`, empty slots zeroed) for loaded normal and soul campfires. Thanks [@dillyyss](https://github.com/dillyyss) for [#1152](https://github.com/MarrowMC/marrow/issues/1152). ([#1156](https://github.com/MarrowMC/marrow/pull/1156))

### Host

#### Bug fixes

- Sync `SessionSearchTrees` (creative tooltips and tags) after every host-triggered `CreativeModeTabs.tryRebuildTabContents` call so the creative `Search Items` tab returns matching results for name and `#tag` queries, restoring `hasPermissions = false` before syncing for non-operators and resetting the tabs cache if a rebuild or sync throws. Thanks [@Dshoopy](https://github.com/Dshoopy) for [#1153](https://github.com/MarrowMC/marrow/issues/1153). ([#1157](https://github.com/MarrowMC/marrow/pull/1157))

### CLI & Installers

#### Bug fixes

- Validate existing PrismLauncher instances in a single upfront, fail-closed read during `marrow install --prism` and `marrow play --prism`, stopping before creating directories or writing files on unreadable files, dangling symlinks, non-directory `<prism-dir>/instances/<name>` paths (including `--dry-run`), invalid UTF-8 in `instance.cfg`, malformed `mmc-pack.json`, or a mismatched Minecraft version. Thanks [@GeneraalMartin](https://github.com/GeneraalMartin) for [#1164](https://github.com/MarrowMC/marrow/pull/1164). ([#1166](https://github.com/MarrowMC/marrow/pull/1166))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/v0.3.13...v0.3.14

## 2026-12-26 v0.3.13

### Highlights

- **SDK v3 Grows from 730 to 758 Opcodes (Zero Breaking `.bmod` ABI Changes)**: `ABI_SCHEMA_HASH` stays `0x85489C13272F9C82` (`EXT_HOOK_COUNT` grows from `18` to `19` with `.BlockInteractCommitted`), and `SDK_SCHEMA_HASH = 0xC887837B601BD2BC` keeps all `143` prior additive ABI v4 hashes compatible (`144` total, including `v0.3.12`). You can now batch block writes (`WorldWrite.set_blocks`), edit signs, trigger mob panic, use blocks as a player, read exact structures, respawn points, base attributes, client sound and entity event rings, and update live command suggestions with `Core.command_suggestions_set`. ([#1086](https://github.com/MarrowMC/marrow/pull/1086), [#1131](https://github.com/MarrowMC/marrow/pull/1131), [#1133](https://github.com/MarrowMC/marrow/pull/1133), [#1136](https://github.com/MarrowMC/marrow/pull/1136), [#1139](https://github.com/MarrowMC/marrow/pull/1139), [#1141](https://github.com/MarrowMC/marrow/pull/1141), [#1146](https://github.com/MarrowMC/marrow/pull/1146), [#1150](https://github.com/MarrowMC/marrow/pull/1150))
- **Data-Only `content.mcnt` and Optional Mod `data_packs`**: Community mods can now ship blocks, items, fluids, entities, sounds, and all other `MCNT` v1 tables under `marrow fuse --compile --no-export-content` via a statically validated `content.mcnt` generated by `marrow pack` or the new `marrow export-content` command (the 50th CLI command), without running mod code in CI. You can also ship optional, off-by-default data packs via `data_packs: [...]` in `marrow.blood`. ([#1111](https://github.com/MarrowMC/marrow/pull/1111), [#1114](https://github.com/MarrowMC/marrow/pull/1114))
- **Persistent Blood Stores, Single-Build Content Export, and Smaller Packs**: You no longer recompile the SDK on every `marrow test`, `build`, `check --blood`, or `fuse --compile` run thanks to persistent per-mod Blood stores, and `marrow fuse --compile` now exports mod content from the built `fused_pack` without a second `blood build`. `marrow pack` also shrinks `.png`, `.json`, and `.mcmeta` assets losslessly by default in pure Blood, and `marrow check` now follows own-namespace asset and data references. ([#1093](https://github.com/MarrowMC/marrow/pull/1093), [#1109](https://github.com/MarrowMC/marrow/pull/1109), [#1112](https://github.com/MarrowMC/marrow/pull/1112), [#1126](https://github.com/MarrowMC/marrow/pull/1126))
- **Sky Overrides, Held-Item Tints, First-Person Arms, and Animated Chests**: You can now override local sky time and weather (`Gpu.set_sky_override`), hide individual entities (`Gpu.set_entity_hidden_overrides`), tint held items (`Gpu.held_item_tint_set`), draw the local player's first-person arm (`Gpu.player_arm_draw`) and camera-locked items (`WORLD_ITEM_SPACE_CAMERA`), sample sprites as GPU textures (`Gpu.texture_from_sprite`), and opt instanced meshes into world fog (`MESH_FLAG_FOG`). You can also register custom single chests, double chests, and shulker boxes with animated lids driven by `WorldWrite.block_lid_set`. ([#1084](https://github.com/MarrowMC/marrow/pull/1084), [#1100](https://github.com/MarrowMC/marrow/pull/1100), [#1116](https://github.com/MarrowMC/marrow/pull/1116), [#1123](https://github.com/MarrowMC/marrow/pull/1123), [#1137](https://github.com/MarrowMC/marrow/pull/1137), [#1147](https://github.com/MarrowMC/marrow/pull/1147), [#1148](https://github.com/MarrowMC/marrow/pull/1148), [#1149](https://github.com/MarrowMC/marrow/pull/1149))
- **Schema-Driven Config Screens, Multi-Line Text Editing, and Full Slot Shortcuts**: You can now render a Minecraft-native settings screen from `CfgSchema` with one call to `kit_vanilla.config_screen`, build multi-line and unwrapped horizontally scrolling editors with `EDIT_FLAG_MULTILINE`, `EDIT_FLAG_NO_WRAP`, and `Ui.text_edit_scroll`, and suppress individual vanilla HUD bars with seven new `HUD_SUPPRESS_*` bits. `Ui.slot` and `Ui.slot_ex` also now report real hotbar swap, drop, middle-click clone, and multi-slot drag-split (`QuickCraft`) inputs. ([#1092](https://github.com/MarrowMC/marrow/pull/1092), [#1110](https://github.com/MarrowMC/marrow/pull/1110), [#1122](https://github.com/MarrowMC/marrow/pull/1122), [#1128](https://github.com/MarrowMC/marrow/pull/1128), [#1135](https://github.com/MarrowMC/marrow/pull/1135))

### Breaking changes

- **`Ui.hud_bars()` and `HUD_BAR_FLAG_BELOW_NAME` on older `.clot`s**: `HUD_BAR_FLAG_MASK` widened to `(1 << 15) - 1` for `HUD_BAR_FLAG_BELOW_NAME` (`1 << 14`). Older pre-built `.clot` binaries calling `Ui.hud_bars()` while a `BELOW_NAME` scoreboard objective is active fail the older mask check and return `.None` until rebuilt against `v0.3.13`. ([#1101](https://github.com/MarrowMC/marrow/pull/1101))
- **`marrow pack` defaults changed**: `marrow pack` now losslessly shrinks `.png`, `.json`, and `.mcmeta` files in the `assets` layer by default (pass `--no-shrink` to pack bytes verbatim) and auto-exports `content.mcnt` by default (pass `--no-export-content` to opt out). ([#1112](https://github.com/MarrowMC/marrow/pull/1112), [#1114](https://github.com/MarrowMC/marrow/pull/1114))
- **`marrow fuse --compile` `.bmod` size tradeoff**: Single-build content export keeps shared `content` encoder code reachable from `bmod_entry` when content export is enabled, adding about `1.0 MiB` (`+1,031,168 B` on `bench-reg` in `#1126`) to `--release` `.bmod` payloads (`0 B` delta with `--no-export-content`). ([#1126](https://github.com/MarrowMC/marrow/pull/1126))
- **`CRAFT_KIND_BREWING` reagent count**: `marrow:custom_brewing` now reports `amount == 1` for `slots[1]` (one active reagent per brew cycle) so copying `slots[1]` into `remainders[1]` cannot duplicate stacked reagents. ([#1087](https://github.com/MarrowMC/marrow/pull/1087))

### Core & Runtime

#### Improvements

- Expand `EXT_HOOK_COUNT` from `18` to `19` with the opt-in `.BlockInteractCommitted` hook (`on_block_interact_committed`), firing only after every `.BlockInteract` handler allows a right-click and vanilla accepts it, with `ABI_SCHEMA_HASH` unchanged at `0x85489C13272F9C82`. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1091](https://github.com/MarrowMC/marrow/issues/1091). ([#1131](https://github.com/MarrowMC/marrow/pull/1131))
- Add `Core.command_suggestions_set` for live runtime tab-completion lists and declarative `Arg` `suggest` sources (`.Items`, `.Entities`, `.Players`, `.Blocks`) in `marrow.blood`, served from the host cache with zero mod calls per key press. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1074](https://github.com/MarrowMC/marrow/issues/1074). ([#1141](https://github.com/MarrowMC/marrow/pull/1141))
- Add `BEV_OPEN_CHANGED` (`14`) for non-click door, trapdoor, and fence gate open/close changes (redstone, mobs, villagers, and wind charges). Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1089](https://github.com/MarrowMC/marrow/issues/1089). ([#1125](https://github.com/MarrowMC/marrow/pull/1125))

### SDK

#### Improvements

- Add `WorldRead.entity_attr_base_value` for unmodified base attribute values, `ED_FLAG_AGE_LOCKED` (`1 << 25`) and `ED_FLAG_IN_LOVE` (`1 << 26`) on `EntityDetails`, and remaining `Tadpole` growth ticks. Thanks [@dillyyss](https://github.com/dillyyss) for [#1145](https://github.com/MarrowMC/marrow/issues/1145). ([#1150](https://github.com/MarrowMC/marrow/pull/1150))
- Add `WorldRead.entity_age_ticks(entity) -> Option<i32>` (preserving valid negative ages such as `-1`, `-6000`, and `-32768`) and exact dropped-item age in server `EntityDetails`. Note: vanilla `26.4.1` does not sync `ItemEntity.age` to clients, so client values start at `0` on spawn while server values are exact. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1070](https://github.com/MarrowMC/marrow/issues/1070). ([#1148](https://github.com/MarrowMC/marrow/pull/1148))
- Add `WorldRead.entity_eye_height` (server and client), `WorldRead.entity_spawn_source` (exact monster or trial spawner block during `HOOK_ENTITY_SPAWN`), `WorldWrite.entity_panic` (vanilla panic AI with no damage or hurt hooks), `WorldWrite.entity_play_ambient_sound`, and `ENT_CTRL_INVISIBLE` (`1 << 4`) on `WorldWrite.entity_set_flags` for non-player entities. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1031](https://github.com/MarrowMC/marrow/issues/1031), [#1049](https://github.com/MarrowMC/marrow/issues/1049), [#1054](https://github.com/MarrowMC/marrow/issues/1054), [#1062](https://github.com/MarrowMC/marrow/issues/1062), and [#1096](https://github.com/MarrowMC/marrow/issues/1096). ([#1088](https://github.com/MarrowMC/marrow/pull/1088), [#1117](https://github.com/MarrowMC/marrow/pull/1117), [#1124](https://github.com/MarrowMC/marrow/pull/1124), [#1127](https://github.com/MarrowMC/marrow/pull/1127), [#1146](https://github.com/MarrowMC/marrow/pull/1146))
- Add `ENTITY_FLAG_JUMPING` (`1 << 22`), client-only `ENTITY_FLAG_INVISIBLE_TO_LOCAL` (`1 << 23`) and `ENTITY_FLAG_NAME_TAG_HIDDEN` (`1 << 24`), `ED_FLAG_LEASHED` (`1 << 23`), `ED_FLAG_SITTING` (`1 << 24`), and `HUD_BAR_FLAG_BELOW_NAME` (`1 << 14`) on `Ui.hud_bars`. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1051](https://github.com/MarrowMC/marrow/issues/1051), [#1058](https://github.com/MarrowMC/marrow/issues/1058), and [#1063](https://github.com/MarrowMC/marrow/issues/1063). ([#1099](https://github.com/MarrowMC/marrow/pull/1099), [#1101](https://github.com/MarrowMC/marrow/pull/1101), [#1121](https://github.com/MarrowMC/marrow/pull/1121))
- Add `WorldWrite.set_blocks` (returning the accepted prefix count when the command ring or `4,160 KiB` block-write budget fills), `WorldWrite.set_sign_text` (standing, wall, and hanging signs, including `.ChunkGen` and `.ChunkDecorate`), `WorldRead.block_state_with` (zero-allocation single-property update on server and client), `WorldRead.structures_at` (with optional `pieces: true` `StructurePiece` check), and `BLOCK_OPENS_BY_HAND` (`1 << 28`) on `WorldRead.block_facts`. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1026](https://github.com/MarrowMC/marrow/issues/1026), [#1027](https://github.com/MarrowMC/marrow/issues/1027), [#1090](https://github.com/MarrowMC/marrow/issues/1090), [#1097](https://github.com/MarrowMC/marrow/issues/1097), and [#1104](https://github.com/MarrowMC/marrow/issues/1104). ([#1086](https://github.com/MarrowMC/marrow/pull/1086), [#1129](https://github.com/MarrowMC/marrow/pull/1129), [#1132](https://github.com/MarrowMC/marrow/pull/1132), [#1133](https://github.com/MarrowMC/marrow/pull/1133), [#1139](https://github.com/MarrowMC/marrow/pull/1139))
- Add `WorldWrite.player_use_block(player_id, dim, x, y, z, face) -> bool` (running vanilla `useItemOn` with `ItemStack.EMPTY` and `MAIN_HAND`; nested `.BlockInteract` events are deferred until after the outer hook returns and cannot synchronously veto), `WorldWrite.player_set_game_mode`, `WorldRead.player_respawn`, and client-hook local-player `WorldRead.player_item_cooldown` reads (including on remote vanilla servers). Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1025](https://github.com/MarrowMC/marrow/issues/1025), [#1064](https://github.com/MarrowMC/marrow/issues/1064), [#1076](https://github.com/MarrowMC/marrow/issues/1076), and [#1080](https://github.com/MarrowMC/marrow/issues/1080). ([#1035](https://github.com/MarrowMC/marrow/pull/1035), [#1119](https://github.com/MarrowMC/marrow/pull/1119), [#1136](https://github.com/MarrowMC/marrow/pull/1136), [#1140](https://github.com/MarrowMC/marrow/pull/1140))
- Add `WorldRead.container_name` (plain-text custom name without copying items or unpacking unopened loot tables) and `CONTAINER_FLAG_IN_USE` (`1 << 5`) on `WorldRead.container_info`. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1030](https://github.com/MarrowMC/marrow/issues/1030) and [#1038](https://github.com/MarrowMC/marrow/issues/1038). ([#1036](https://github.com/MarrowMC/marrow/pull/1036), [#1130](https://github.com/MarrowMC/marrow/pull/1130))
- Add bounded client cursor rings `WorldRead.client_entity_events` (including `ENTITY_EVENT_TOTEM_USED = 35`) and `WorldRead.client_sound_events` (positioned and entity-bound server sounds). Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1072](https://github.com/MarrowMC/marrow/issues/1072) and [#1078](https://github.com/MarrowMC/marrow/issues/1078). ([#1134](https://github.com/MarrowMC/marrow/pull/1134), [#1138](https://github.com/MarrowMC/marrow/pull/1138))
- Add `MBLB` `BLOCK_BASE_CHEST` (`20`, with `BLOCK_BASE_CHEST_DOUBLE = 0x01`), `BLOCK_BASE_SHULKER_BOX` (`21`), and `WorldWrite.block_lid_set` for custom animated-lid chests and shulker boxes; `ContentPackBuilder.set_vanilla_block_light` (`0..=15`, highest value wins on overlap, reported by `marrow fuse` and `marrow doctor`); config-gated `MBAP` v2 ambient block particles (`set_block_anim_particle_if`); and optional `minecraft:dust` particle scale via `dust_particle_extra(rgba, scale)` in `WorldWrite.spawn_particle` and `Gpu.spawn_client_particle`. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1044](https://github.com/MarrowMC/marrow/issues/1044), [#1059](https://github.com/MarrowMC/marrow/issues/1059), [#1071](https://github.com/MarrowMC/marrow/issues/1071), and [#1095](https://github.com/MarrowMC/marrow/issues/1095). ([#1079](https://github.com/MarrowMC/marrow/pull/1079), [#1115](https://github.com/MarrowMC/marrow/pull/1115), [#1118](https://github.com/MarrowMC/marrow/pull/1118), [#1147](https://github.com/MarrowMC/marrow/pull/1147))
- Add `Input.chat_input`, `InputWrite.chat_input_set`, `InputWrite.drop_held(entire)`, `RawInputEvent.action_mask` (bitmask of bound `ACTION_*` `0..20`, defaulting to `0`), and `KEY_INSERT`, `KEY_HOME`, and `KEY_END`. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1040](https://github.com/MarrowMC/marrow/issues/1040), [#1061](https://github.com/MarrowMC/marrow/issues/1061), [#1098](https://github.com/MarrowMC/marrow/issues/1098), and PR [#1082](https://github.com/MarrowMC/marrow/pull/1082). ([#1082](https://github.com/MarrowMC/marrow/pull/1082), [#1102](https://github.com/MarrowMC/marrow/pull/1102), [#1142](https://github.com/MarrowMC/marrow/pull/1142), [#1144](https://github.com/MarrowMC/marrow/pull/1144))
- Add `kit_vanilla.config_screen` for `CfgSchema`/`CfgStore`, `EDIT_FLAG_MULTILINE` (`1 << 5`), `EDIT_FLAG_NO_WRAP` (`1 << 6`), and `Ui.text_edit_scroll`, `MSG_FLAG_JSON` support on `Ui.add_client_message` (validated fail-closed before queueing and on the host), `MENU_SCREEN_FLAG_TEXT_FOCUSED` (`menu_screen_text_focused`), and seven per-bar `HUD_SUPPRESS_*` bits (`HEALTH`, `ARMOR`, `FOOD`, `AIR`, `VEHICLE_HEALTH`, `XP`, `ATTACK_INDICATOR`). Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1029](https://github.com/MarrowMC/marrow/issues/1029), [#1043](https://github.com/MarrowMC/marrow/issues/1043), [#1068](https://github.com/MarrowMC/marrow/issues/1068), [#1073](https://github.com/MarrowMC/marrow/issues/1073), [#1103](https://github.com/MarrowMC/marrow/issues/1103), and [#1105](https://github.com/MarrowMC/marrow/issues/1105). ([#1060](https://github.com/MarrowMC/marrow/pull/1060), [#1092](https://github.com/MarrowMC/marrow/pull/1092), [#1110](https://github.com/MarrowMC/marrow/pull/1110), [#1120](https://github.com/MarrowMC/marrow/pull/1120), [#1122](https://github.com/MarrowMC/marrow/pull/1122), [#1135](https://github.com/MarrowMC/marrow/pull/1135))

#### Bug fixes

- Report real hotbar swap (`1`-`9` and offhand), drop (`Q`/`Ctrl+Q`), middle-click clone, and multi-slot drag-split (`QuickCraft`) inputs in `Ui.slot` and `Ui.slot_ex` using the player's actual key bindings (suppressed while typing in a focused text box). `PlaceAll` and `PlaceOne` remain synthetic-only (live left/right clicks keep emitting `PickupAll`/`PickupHalf`), and `QuickCraft` reports visited slots via `Ui.drag_slots`. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1094](https://github.com/MarrowMC/marrow/issues/1094). ([#1128](https://github.com/MarrowMC/marrow/pull/1128))
- Sync `WorldWrite.entity_set_target` into `WorldRead.entity_target` in `SimHost` to match live `26.4.1`. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1081](https://github.com/MarrowMC/marrow/issues/1081). ([#1108](https://github.com/MarrowMC/marrow/pull/1108))

### Host

#### Improvements

- Apply `WorldWrite.set_craft_output` `remainders` to `marrow:custom_brewing` reagents (preserving item components and passing `amount == 1` for `slots[1]`). Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1052](https://github.com/MarrowMC/marrow/issues/1052). ([#1087](https://github.com/MarrowMC/marrow/pull/1087))
- Pick matching vanilla wood `BlockSetType` and `WoodType` sounds (cherry, bamboo, crimson, warped) from a block's existing `BlockSound` for modded doors, trapdoors, buttons, pressure plates, and fence gates. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1048](https://github.com/MarrowMC/marrow/issues/1048). ([#1066](https://github.com/MarrowMC/marrow/pull/1066))

#### Bug fixes

- Forward `MBLX_ENTITY_INSIDE_EVENT` (`BEV_ENTITY_INSIDE`) across all `MarrowBlockBases` subclasses, matching plain `MarrowBlock`. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1067](https://github.com/MarrowMC/marrow/issues/1067). ([#1107](https://github.com/MarrowMC/marrow/pull/1107))
- Fix 18-JAR compile-only `MARROW_MC264_CP` test compilation and runtime-classpath gating in `Mc264DoubleHighItemTest` and `Mc264PillarHPr2Test`, a stale `Gpu` opcode-count test assertion, and `BLOOD_DB` isolation in CI smoke steps. ([#1143](https://github.com/MarrowMC/marrow/pull/1143), [#1151](https://github.com/MarrowMC/marrow/pull/1151))

### Renderer

#### Improvements

- Add `Gpu.set_sky_override(day_time, rain, thunder)` for client-only time and weather rendering, `Gpu.set_entity_hidden_overrides` to hide individual entities from rendering, and `Gpu.held_item_tint_set(entity, hand, rgba)` (including special models such as shields and tridents). Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1069](https://github.com/MarrowMC/marrow/issues/1069), [#1070](https://github.com/MarrowMC/marrow/issues/1070), and [#1077](https://github.com/MarrowMC/marrow/issues/1077). ([#1137](https://github.com/MarrowMC/marrow/pull/1137), [#1148](https://github.com/MarrowMC/marrow/pull/1148), [#1149](https://github.com/MarrowMC/marrow/pull/1149))
- Add `WORLD_ITEM_SPACE_CAMERA` (`3`) for `Gpu.world_item_draw` and `Gpu.player_arm_draw(main_hand, pos, quat, scale)` sharing the unscaled `hud_fov_deg` first-person projection and cleared 3D HUD depth buffer, plus `DetachedCameraSpec.roll` (degrees, defaulting to `0.0f32`; older 76-byte ABI v4 payloads still work). Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1037](https://github.com/MarrowMC/marrow/issues/1037), [#1041](https://github.com/MarrowMC/marrow/issues/1041), and [#1042](https://github.com/MarrowMC/marrow/issues/1042). ([#1084](https://github.com/MarrowMC/marrow/pull/1084), [#1113](https://github.com/MarrowMC/marrow/pull/1113), [#1123](https://github.com/MarrowMC/marrow/pull/1123))
- Add `Gpu.texture_from_sprite` to turn host-published GUI, mob-effect, or fluid sprites into RGBA8 GPU textures, opt-in `MESH_FLAG_FOG` (`1 << 8`) for `Gpu.mesh_draw_instanced`, and `Gpu.dropped_instances()` to read per-mod instances dropped from the last finished world frame. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1028](https://github.com/MarrowMC/marrow/issues/1028), [#1039](https://github.com/MarrowMC/marrow/issues/1039), and [#1050](https://github.com/MarrowMC/marrow/issues/1050). ([#1065](https://github.com/MarrowMC/marrow/pull/1065), [#1100](https://github.com/MarrowMC/marrow/pull/1100), [#1116](https://github.com/MarrowMC/marrow/pull/1116))

### CLI & Installers

#### Improvements

- Support data-only `content.mcnt` under `marrow fuse --compile --no-export-content` with strict fail-closed validation, add `marrow export-content` (with `--check`), auto-export `content.mcnt` in `marrow pack` (`--no-export-content` to opt out), and show `content.mcnt` tables and IDs in `marrow inspect`. Thanks [@ComplexOW](https://github.com/ComplexOW) for [#1034](https://github.com/MarrowMC/marrow/issues/1034). ([#1114](https://github.com/MarrowMC/marrow/pull/1114))
- Support optional, off-by-default mod `data_packs: [...]` in `marrow.blood` (stored under `resourcepacks/<name>/` with `pack.mcmeta` and offered separately to the server `PackRepository`). Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1053](https://github.com/MarrowMC/marrow/issues/1053). ([#1111](https://github.com/MarrowMC/marrow/pull/1111))
- Export mod content in `marrow fuse --compile` directly from the compiled `fused_pack` via an isolated child worker and CLI-only `bmod_entry` opcode `13` instead of running a second `blood build` (adds about `1.0 MiB` shared `content` code to `--release` `.bmod`s; `0 B` delta with `--no-export-content`). Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1085](https://github.com/MarrowMC/marrow/issues/1085). ([#1126](https://github.com/MarrowMC/marrow/pull/1126))
- Keep one locked, persistent per-mod Blood store under `<MARROW_HOME>/cache/blood-db/<key>/db/` across `marrow test`, `marrow build`, `marrow check --blood`, and `marrow fuse --compile`, respecting `--db`, `BLOOD_DB`, and `BLOOD_SLOT`, falling back to a temporary store on lock contention, pruning old unlocked stores, and adding `--clean`. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1057](https://github.com/MarrowMC/marrow/issues/1057). ([#1109](https://github.com/MarrowMC/marrow/pull/1109))
- Losslessly shrink `.png`, `.json`, and `.mcmeta` files inside `marrow pack`'s `assets` layer by default in pure Blood (leaving source files and `.marrow` code layers untouched; pass `--no-shrink` to opt out). Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1055](https://github.com/MarrowMC/marrow/issues/1055). ([#1112](https://github.com/MarrowMC/marrow/pull/1112))
- Follow own-namespace asset and data references in `marrow check` across blockstates, `26.4.1` item definitions, models, texture variables, `sounds.json`, recipes, loot tables, tags, and `lang/en_us.json`, and report unused assets. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1056](https://github.com/MarrowMC/marrow/issues/1056). ([#1093](https://github.com/MarrowMC/marrow/pull/1093))

#### Bug fixes

- Reject mod hooks in `marrow check`, `marrow test`, and `marrow fuse --compile` preflight when `needs { ... }` requests a `marrow.*` service disallowed on that hook's side, with a direct `file:line` diagnostic. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1075](https://github.com/MarrowMC/marrow/issues/1075). ([#1106](https://github.com/MarrowMC/marrow/pull/1106))
- Name the required capability when `marrow.blood` `caps` lists a service name such as `.Admin` (needs `.Host`), `.Ui`, `.Gpu`, or `.Data`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#1083](https://github.com/MarrowMC/marrow/pull/1083))

### Site & Docs

#### Improvements

- Clarify return values and edge cases for `light_at`, `redstone_get`, `heightmap_y`, `rng_seed`, and `chunk_force`, note that `.ChunkDecorate` runs on the live `26.4.1` host, document `state_key` packing for `set_block_shape_msh2_channel`, note that see-through world text draws last, and document that `.BlockPlace` also fires for commands, structures, and `set_block`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#1032](https://github.com/MarrowMC/marrow/pull/1032), [#1033](https://github.com/MarrowMC/marrow/pull/1033), [#1045](https://github.com/MarrowMC/marrow/pull/1045), [#1046](https://github.com/MarrowMC/marrow/pull/1046), [#1047](https://github.com/MarrowMC/marrow/pull/1047))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/v0.3.12...v0.3.13

## 2026-12-26 v0.3.12

### Highlights

- **Upgraded to Blood `0.0.23`**: Marrow now builds, checks, and ships releases with Blood `0.0.23` (`"blood": "0.0.23"` in `release.json`), bringing Blood `0.0.23`'s codegen and hardening fixes with zero changes to `.bmod` ABI v4. Mod authors building from source should upgrade to Blood `>= 0.0.23` (players running prebuilt releases do not need Blood). ([#1002](https://github.com/MarrowMC/marrow/pull/1002))
- **SDK v3 Grows from 725 to 730 Opcodes (Zero Breaking `.bmod` ABI Changes)**: `ABI_SCHEMA_HASH` stays `0x85489C13272F9C82` (`EXT_HOOK_COUNT = 18`), and `SDK_SCHEMA_HASH = 0x4318E46E5D79D369` keeps all `117` prior additive ABI v4 hashes compatible (`118` total, including `v0.3.11`). You can now preload chunks in the background with `WorldWrite.chunk_ticket`, change per-block biomes with `WorldWrite.set_biome`, set mob ages with `WorldWrite.entity_set_age`, and read server command results asynchronously with `Admin.exec_cmd_req` and `Admin.exec_cmd_take`. ([#1007](https://github.com/MarrowMC/marrow/pull/1007), [#1011](https://github.com/MarrowMC/marrow/pull/1011), [#1022](https://github.com/MarrowMC/marrow/pull/1022), [#1023](https://github.com/MarrowMC/marrow/pull/1023))
- **9.0x Faster Chunk Section Mirroring**: You now get much lower server and client chunk-copy overhead when using `WorldRead` mods on Minecraft `26.4.1`, because Marrow reads and encodes `PalettedContainer` palettes and packed bit storage in bulk instead of querying 4,096 blocks one by one. In `#1008`'s benchmark on real `26.4.1` `LevelChunkSection`s, a 24-section overworld column dropped from `691.80 us` to `76.97 us` median (`9.0x`, and `353.1x` on solid single-block sections) with `0.00 B/op` allocation and byte-identical `ChunkIngestRing` records. ([#1008](https://github.com/MarrowMC/marrow/pull/1008))
- **Declarative Keybinds Under `--no-export-content`**: You can now declare native Minecraft Controls keybinds statically under `keybinds: [...]` in `marrow.blood` and get real `MCNT` `TBL_KEYBIND` entries during `marrow fuse --compile --no-export-content`. Community registry builds keep their security boundary because no mod content exporter runs and no other `MCNT` tables are emitted from the manifest. ([#1010](https://github.com/MarrowMC/marrow/pull/1010))
- **World Items Behind Water and Glass, Plus View Bobbing Alignment**: You can now set `WORLD_ITEM_FLAG_ENTITY_PHASE` on `Gpu.world_item_draw` instances queued from `on_frame_begin` so in-world items stay visible under water and behind stained glass. Mod meshes, lines, beams, particles, decals, and world post passes also now stay locked to their blocks during View Bobbing and hurt tilt. ([#1018](https://github.com/MarrowMC/marrow/pull/1018), [#1019](https://github.com/MarrowMC/marrow/pull/1019))

### Breaking changes

- **Blood `0.0.23` required for source builds**: `marrow doctor` now requires Blood `>= 0.0.23` (rejecting `0.0.22`), and `release.json` pins `"blood": "0.0.23"`. Blood `0.0.23` moves default workspace stores to `<cache>/v1/ws/<key>/f36/` (set `BLOOD_CACHE_DIR` outside the checkout, `chmod 700` on POSIX, and clean up temporary caches when removing worktrees), raises `OLDEST_CHECKOUT_PIN` to `0.0.23` (raise older manifest pins or set `BLOOD_TOOLCHAIN=local` for trusted checkouts), and enforces scoped dot-calls (list sibling packages in `deps`, since `test_deps` remains rejected by Marrow's sandbox and registry checks). Existing compiled ABI v4 `.bmod`/`.clot` binaries keep loading unchanged, and players running prebuilt releases do not need Blood. ([#1002](https://github.com/MarrowMC/marrow/pull/1002))
- **`WorldWrite.place_block_as` now enforces Adventure and Spectator mode**: Spectators can no longer place blocks through `WorldWrite.place_block_as`, and Adventure players now get `false` unless they hold a stack of `item_hash` (in either hand) whose `can_place_on` matches at least one of the six adjacent blocks. `SimHost` refuses both Adventure and Spectator players without modeling `can_place_on`; mods that intentionally place blocks without player permission checks can still pass `player_id = 0`. ([#1000](https://github.com/MarrowMC/marrow/pull/1000))

### SDK

#### Improvements

- Add server-only `Admin.exec_cmd_req(text) -> u64` (`OP_ADMIN_EXEC_CMD_REQ = 0x0405`) and `Admin.exec_cmd_take(id) -> CmdResult` (`OP_ADMIN_EXEC_CMD_TAKE = 0x0406`, `.Host`) returning `CmdResult { status, value, successes }` with `CMD_RESULT_*` (`0..=6`) in FIFO order alongside `Admin.exec_cmd` without blocking the server thread. Thanks [@Jirhonet](https://github.com/Jirhonet) for [#1020](https://github.com/MarrowMC/marrow/issues/1020) and the API design in [#1021](https://github.com/MarrowMC/marrow/pull/1021). ([#1023](https://github.com/MarrowMC/marrow/pull/1023))
- Add server-only `WorldWrite.chunk_ticket(dim, cx, cz, radius, ticks) -> bool` (`OP_WW_CHUNK_TICKET = 0x08A8`, `.WorldWrite`) to preload `FULL` chunks in the background for a bounded duration (`radius` `0..=4`, `ticks` `1..=1200` to acquire or extend, `0` to release early, capped at `64` per slot and `256` global) without altering `chunk_force` or saved worlds. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#1006](https://github.com/MarrowMC/marrow/issues/1006). ([#1022](https://github.com/MarrowMC/marrow/pull/1022))
- Add server-only `WorldWrite.set_biome(dim, x, y, z, biome_hash) -> bool` (`OP_WW_SET_BIOME = 0x08A7`, `.WorldWrite`) with `SimHost` parity to update a single block's biome on Minecraft `26.4.1` (matching `/fillbiome`), failing closed on unknown biomes or unloaded chunks and coalescing dirty chunk resends to the end of the server tick. Thanks [@dab-ac](https://github.com/dab-ac) for [#997](https://github.com/MarrowMC/marrow/issues/997). ([#1011](https://github.com/MarrowMC/marrow/pull/1011))
- Add server-only `WorldWrite.entity_set_age(entity, age) -> bool` (`OP_WW_ENTITY_SET_AGE = 0x08A6`, `.WorldWrite`) with `SimHost` parity to set an `AgeableMob`'s growing or breeding age on the same signed tick scale as `EntityDetails.age`. Thanks [@dab-ac](https://github.com/dab-ac) for [#996](https://github.com/MarrowMC/marrow/issues/996). ([#1007](https://github.com/MarrowMC/marrow/pull/1007))
- Add `CLIENT_BLK_EV_PLACE_LOCAL` (`4`) to `WorldRead.client_block_events` (same 32-byte record layout) so client mods receive one event per locally placed item in the same frame as client prediction, reading back the placed state (including merged slabs and waterlogging). Thanks [@Jirhonet](https://github.com/Jirhonet) for [#1014](https://github.com/MarrowMC/marrow/issues/1014) and the PR. ([#1016](https://github.com/MarrowMC/marrow/pull/1016))
- Add `content.BLK_AXIS_FROM_LOOK` (`1 << 23` on `BlockDef.flags`) so `STATE_AXIS` blocks can orient along the player's nearest looking direction instead of the clicked face on both client prediction and server. Thanks [@Jirhonet](https://github.com/Jirhonet) for [#1015](https://github.com/MarrowMC/marrow/issues/1015) and the PR. ([#1017](https://github.com/MarrowMC/marrow/pull/1017))
- Report vanilla crafting outputs (and mod-registered vanilla-class items such as boats and signs) via `EV_FLAG_ITEM_CRAFTED` on `HOOK_ITEM_ACTION`, and decode the crafted output count into `EventContext.block_state_id` with the new `marrow.event_crafted_count(ev)` helper (`WorldWrite.item_crafted_set_meta` remains limited to Marrow item subclasses and returns `false` for vanilla items). Thanks [@dab-ac](https://github.com/dab-ac) for [#999](https://github.com/MarrowMC/marrow/issues/999). ([#1009](https://github.com/MarrowMC/marrow/pull/1009))
- Add `MBLB` `BLOCK_BASE_FALLING` (`19`), `BlockBase.falling()`, and `BlockBase.falling_colored(dust_color_rgb)` backed by vanilla `26.4.1` `ColoredFallingBlock` (encoding the optional 24-bit RGB dust color inline in the existing 16-byte `MBLB` v1 record). Thanks [@dab-ac](https://github.com/dab-ac) for [#994](https://github.com/MarrowMC/marrow/issues/994). ([#1004](https://github.com/MarrowMC/marrow/pull/1004))
- Add opt-in `content.MITX_FLAG_KEEP_CRAFT_REMAINDER_COMPONENTS` (`1 << 21`) so reusable crafting items return `copyWithCount(1)` with their data components preserved across vanilla shaped, shapeless, and transmute recipes, the Crafter, client `ResultSlot` prediction, `WorldRead.match_crafting`, and `marrow:custom_crafting` recipes without explicit per-slot remainders. Thanks [@dab-ac](https://github.com/dab-ac) for [#995](https://github.com/MarrowMC/marrow/issues/995). ([#1003](https://github.com/MarrowMC/marrow/pull/1003))

### Host

#### Improvements

- Copy and encode Minecraft `26.4.1` chunk sections in bulk via a zero-reflection `PalettedContainer` snapshot accessor, direct `SimpleBitStorage` `long[]` remapping, an `O(1)` `SingleValuePalette` fast path, `GlobalPalette` bulk unpacking, and fast-path biome copies. In `#1008`'s 7-round benchmark on real `26.4.1` `LevelChunkSection`s, `overworld_column_24` dropped from `691.80 us` to `76.97 us` median (`9.0x`) and `single_stone` dropped from `31.49 us` to `0.09 us` (`353.1x`), with `0.00 B/op` allocation and byte-identical `ChunkIngestRing` records. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#992](https://github.com/MarrowMC/marrow/issues/992). ([#1008](https://github.com/MarrowMC/marrow/pull/1008))

#### Bug fixes

- Check `Abilities.mayBuild` in `WorldWrite.place_block_as` (and `SimHost`), blocking Spectators and requiring a held `item_hash` stack with `can_place_on` matching an adjacent block for Adventure players (`player_id = 0` still skips player permission checks). Thanks [@GeneraalMartin](https://github.com/GeneraalMartin). ([#1000](https://github.com/MarrowMC/marrow/pull/1000))
- Raise the live `MRC2` recipe graph cap from `2.5 MiB` to `16 MiB` (`32 MiB` hex, readable in full through `Core.cfg_get_str`, while keeping `MTAG`, `VCAT`, and font caps at `2.5 MiB`), and latch permanent refusals so the host warns once instead of rebuilding `VCAT` and `MRC2` on every server tick until `/reload` or restart (transient re-entrant, unbound-backend, and mid-dispatch calls still retry). Thanks [@dab-ac](https://github.com/dab-ac) for [#998](https://github.com/MarrowMC/marrow/issues/998). ([#1005](https://github.com/MarrowMC/marrow/pull/1005))

### Renderer

#### Improvements

- Add opt-in `WORLD_ITEM_FLAG_ENTITY_PHASE` (`1 << 7`) on `WorldItemInstance.flags` for `Gpu.world_item_draw` so items queued from `on_frame_begin` submit right after vanilla entities and remain visible under water and behind stained glass (cannot combine with `WORLD_ITEM_FLAG_FLAT_LIGHT`; items queued late from `on_world_render_instanced` draw as before and log `WORLD_ITEM_ENTITY_PHASE_LATE` once). Thanks [@Jirhonet](https://github.com/Jirhonet) for [#1013](https://github.com/MarrowMC/marrow/issues/1013) and the PR. ([#1019](https://github.com/MarrowMC/marrow/pull/1019))

#### Bug fixes

- Feed vanilla's world-frame projection and view rotation matrices into `beginWorldPostFrame` and `writeFrameUbo` so mod meshes, lines, beams, particles, decals, and world post passes stay anchored to blocks during View Bobbing, hurt tilt, portal and nausea warp, `Gpu.set_fov` zoom, and `CameraOffset` rotation. Thanks [@Jirhonet](https://github.com/Jirhonet) for [#1012](https://github.com/MarrowMC/marrow/issues/1012) and the PR. ([#1018](https://github.com/MarrowMC/marrow/pull/1018))

### CLI & Installers

#### Improvements

- Upgrade the pinned Blood toolchain from `0.0.22` to `0.0.23` across CI, release workflows, `release.json`, `install.ps1`, and `marrow doctor` (now requiring `>= 0.0.23`), pass `--no-color` on remaining `blood` subprocess calls, check `.toolchain/blood/bin/blood` before `.toolchain/blood/blood` on Unix, and configure `BLOOD_CACHE_DIR` outside the checkout (`chmod 700` on POSIX) with `BLOOD_TOOLCHAIN=local` and `BLOOD_TOOLCHAIN_AUTO=0` in workflows. ([#1002](https://github.com/MarrowMC/marrow/pull/1002))
- Add optional declarative `keybinds: [Keybind { id, category, default_key, key_type, mods, context }]` in `marrow.blood` (validated fail-closed with zero heap allocations, up to `256` per mod and `4,096` per fused pack, rejecting reserved `minecraft`/`marrow` namespaces and `key.<ns>.<path>` collisions) so `marrow fuse --compile --no-export-content` emits `MCNT` `TBL_KEYBIND` entries without executing mod content exporters. Thanks [@dillyyss](https://github.com/dillyyss) for [#1001](https://github.com/MarrowMC/marrow/issues/1001). ([#1010](https://github.com/MarrowMC/marrow/pull/1010))

### Site & Docs

#### Improvements

- Update `marrowmc.com` docs, `marrowArchive.ts`, and specs for Blood `0.0.23` (including `BLOOD_CACHE_DIR` and `<cache>/v1/ws/<key>/f36/`), declarative `keybinds` in `marrow.blood`, and the new `v0.3.12` SDK v3 opcodes, while keeping historical `releases[]` entries pinned to their original Blood versions. ([#1002](https://github.com/MarrowMC/marrow/pull/1002), [#1010](https://github.com/MarrowMC/marrow/pull/1010), [#1023](https://github.com/MarrowMC/marrow/pull/1023))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/v0.3.11...v0.3.12

## 2026-12-26 v0.3.11

### Highlights

- **18.1x Faster Cold `marrow fuse` Asset Ingestion**: You can now fuse large modpacks much faster because `marrow fuse` walks, reads, scans, and hashes mod assets and data in one bounded-parallel pass with byte-identical `.clot` and lockfile output. On the 46-mod pack measured in `#953` (33,547 files, 34,176 assets, Windows 11), `assets_data` dropped from `185.7 s` to `10.2 s` cold (`18.1x`) and from `2,310.9 ms` to `462.4 ms` warm (`5.0x`). ([#953](https://github.com/MarrowMC/marrow/pull/953))
- **Per-Mod Screen Isolation**: Your mods can now pick any `u16` `screen_id` without colliding with another mod's `Ui.gui_screen_id()` checks or closing another mod's open screen across singleplayer, LAN, dedicated servers, and `SimHost`. Existing compiled ABI v4 mods keep loading unchanged, while multiplayer clients and servers should update together for `marrow:screen` `MSC1` v2. ([#956](https://github.com/MarrowMC/marrow/pull/956))
- **Live Block Reads and Real Rollback in `on_block_place`**: You can now read the newly placed block state with `WorldRead.get_block` and `WorldRead.get_blocks` inside `on_block_place` instead of seeing stale air. Calling `Core.cancel_event()` inside `on_block_place` now restores every changed block state on Minecraft `26.4.1`, keeps the player's held stack in Survival without duping in Creative, and resyncs the client. ([#957](https://github.com/MarrowMC/marrow/pull/957), [#968](https://github.com/MarrowMC/marrow/pull/968))
- **SDK v3 Grows from 721 to 725 Opcodes (Zero Breaking `.bmod` ABI Changes)**: `ABI_SCHEMA_HASH` stays `0x85489C13272F9C82` (`EXT_HOOK_COUNT = 18`), and `SDK_SCHEMA_HASH = 0x47C895948F105D80` keeps all `113` prior additive ABI v4 hashes compatible (`114` total, including `v0.3.10`). You can now query fluid textures and flags with `Data.fluid_texture` and `Data.fluid_flags`, persist config edits right away with `Save.cfg_flush`, and check live window focus with `Input.window_focused`. ([#967](https://github.com/MarrowMC/marrow/pull/967), [#971](https://github.com/MarrowMC/marrow/pull/971), [#987](https://github.com/MarrowMC/marrow/pull/987))
- **Conditional Recipes, Server `.clot` Updates, and Fail-Fast E2E Runs**: You can now gate vanilla and `marrow:*` recipes on populated item tags with `marrow:tag_not_empty`, and update dedicated-server `mods/<id>.clot` files directly with `marrow update --apply`. You can also stop E2E scenarios on the first failed prerequisite with `"required": true` or `--fail-fast` in `marrow e2e` and `marrow mc-driver`. ([#955](https://github.com/MarrowMC/marrow/pull/955), [#976](https://github.com/MarrowMC/marrow/pull/976), [#991](https://github.com/MarrowMC/marrow/pull/991))

### Breaking changes

- **`marrow:screen` `MSC1` bumped to v2 and `Ui.gui_screen_id()` scoped per owning mod**: `MSC1` frames are now `proto_ver = 2` (`36 B`, carrying `owner_mod_hash = xxh64(mod_id, 0)` on open) and reject legacy `28 B` v1 frames, so update both clients and servers to `v0.3.11` for remote mod screens and pair `marrow-agent-core.jar` with the `v0.3.11` native runtime (internal `SUB_SCREEN` and `MSN1_SERVER_SCREEN` widened from `24 B` to `32 B`). `Ui.gui_screen_id()` now returns `0` to non-owning mods (reserved `0xFF00..=0xFFFF` built-in screens stay visible to all mods, and `Ui.gui_screen_open()` still returns `true`); overlays that inspect another mod's slot-bearing `MarrowScreen` should match `(MenuInfo.menu_type_hash, container_id)`. `BMOD_ABI_VERSION` stays `4`, `NET_ABI_VERSION` stays `1`, and existing compiled ABI v4 `.bmod`/`.clot` binaries keep loading unchanged. ([#956](https://github.com/MarrowMC/marrow/pull/956))

### Core & Runtime

#### Bug fixes

- Scope `Ui.gui_screen_id()`, `Ui.close_local_screen()`, `WorldWrite.close_screen()`, screen stack entries, and `VirtualMenuState` to the owning mod slot and `xxh64(mod_id, 0)` hash (including `SimHost` parity), fail closed on unknown or zero remote owner hashes in `MSC1` v2, and prune or close orphaned screens when a mod unloads, reloads, disables, or enters quarantine. ([#956](https://github.com/MarrowMC/marrow/pull/956))
- Deduplicate passive `MarrowBlock` redstone mirror publishes (skipping unpowered and unchanged states), coalesce temporary full-ring bursts in a bounded 65,536-position queue instead of dropping updates with `REDSTONE_MIRROR_RING_FULL`, and drain the redstone mirror ring on every `HOOK_SERVER_TICK`. ([#965](https://github.com/MarrowMC/marrow/pull/965))

### SDK

#### Improvements

- Add client-only `Input.window_focused() -> bool` (`OP_INPUT_WINDOW_FOCUSED = 0x011B`, `.Input`) plus `SimHost` `sim_set_window_focused` (default `true`), carried in `HF_CURSOR_GRABBED` bit 1 and already `false` on the first `HOOK_INPUT`, frame, or `.ClientTick` that sees SDL3 focus-loss key or button releases. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#981](https://github.com/MarrowMC/marrow/issues/981). ([#987](https://github.com/MarrowMC/marrow/pull/987))
- Add `Save.cfg_flush() -> bool` (`OP_SAVE_CFG_FLUSH = 0x0906`) on client and server hooks to atomically write the calling mod's dirty `Save.cfg_set` bucket right away instead of waiting for the 2-second autosave debounce, with a 1-second per-mod rate limit and a zero-allocation `true` no-op when clean. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#963](https://github.com/MarrowMC/marrow/issues/963). ([#971](https://github.com/MarrowMC/marrow/pull/971))
- Add `Data.fluid_texture` (`OP_DATA_FLUID_TEXTURE = 0x0A11`) and `Data.fluid_flags` (`OP_DATA_FLUID_FLAGS = 0x0A12`) with `FLUID_FLAG_NO_TINT`, `FLUID_FLAG_TRANSLUCENT`, `FLUID_FLAG_INVERTED_FLOW`, vanilla water/lava defaults, and `SimHost` helpers (`sim_set_fluid_texture`, `sim_set_fluid_flags`) to expose `MFLX` `still_tex`, `flow_tex`, and flags without changing `FluidInfo` or `Data.fluid_tint`. ([#967](https://github.com/MarrowMC/marrow/pull/967))

#### Bug fixes

- Resolve live-shaped `player_entity(player_id)` and active `SPAWN_KIND_FINALIZE` handles to their backing entity across `SimHost` and offline runtime `entity_*` reads, writes, and `sim_set_entity_*` helpers (matching live `26.4.1`). Thanks [@G9Pedro](https://github.com/G9Pedro) for [#972](https://github.com/MarrowMC/marrow/issues/972). ([#980](https://github.com/MarrowMC/marrow/pull/980))
- Validate `minecraft:*` `MCP1` component payloads in `SimHost` and offline runtime mode (`sim_mcp1_payloads_valid`, zero-allocation), failing closed with `META_ID_INVALID` on payloads the live `26.4.1` host refuses such as unnamed-root `TAG_Compound` values. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#973](https://github.com/MarrowMC/marrow/issues/973). ([#979](https://github.com/MarrowMC/marrow/pull/979))

### Host

#### Improvements

- Add the standalone `marrow:tag_not_empty` recipe load condition inside root `"marrow:conditions"` for vanilla and `marrow:*` recipe JSON on Minecraft `26.4.1`, silently skipping recipes with missing or empty item tags (no empty-ingredient warnings or `unloaded_server_data` penalty) across startup, `/reload`, and stacked `marrow_layers/<k>`. ([#955](https://github.com/MarrowMC/marrow/pull/955))

#### Bug fixes

- Flush dirty server chunk sections (including queued face-adjacent sections and `u32` state IDs above `65535`) to `ChunkIngestRing` and drain them before subscribed block hooks run so `WorldRead.get_block` and `WorldRead.get_blocks` return the live placed block state inside `on_block_place`, and document the `EventContext.block_state_id` contract for mod-registered vs vanilla blocks. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#948](https://github.com/MarrowMC/marrow/issues/948). ([#957](https://github.com/MarrowMC/marrow/pull/957))
- Roll back `BlockItem.place` when `Core.cancel_event()` is called inside `on_block_place` on `26.4.1`, restoring replaced blocks, multi-block companion halves, and neighbor shape updates, keeping the player's held stack in Survival without duping in Creative, syncing the chunk mirror, and resyncing the client. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#954](https://github.com/MarrowMC/marrow/issues/954). ([#968](https://github.com/MarrowMC/marrow/pull/968))
- Keep `Audio.stream_open` streams opened on the title screen alive across the pre-load disconnect when joining a singleplayer or multiplayer world, and stop `clearComponentInterns` from wiping `MAM1_OP_RESET_ALL` so real disconnects reliably invalidate native stream handles. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#978](https://github.com/MarrowMC/marrow/issues/978). ([#986](https://github.com/MarrowMC/marrow/pull/986))
- Drain queued native mod logs on world save, server stop, disconnect, and shutdown, and order Log4j 2's shutdown hook after server shutdown so final `on_world_save` and `HOOK_SHUTDOWN` `Core.log` lines reach `logs/latest.log` and the console. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#944](https://github.com/MarrowMC/marrow/issues/944). ([#952](https://github.com/MarrowMC/marrow/pull/952))
- Isolate integrated-server `VCAT` item catalog builds from `Render thread` `CreativeModeTabs` rebuilds using an immutable, monotonically sequenced tab snapshot to prevent singleplayer join races. ([#966](https://github.com/MarrowMC/marrow/pull/966))
- Validate `MCRT` criterion trigger tables and `conditions` fields (`player`, `item`, `slot`, `tag`) fail-closed in `VirtualPackV2`, warn with slot/mod/file labels on malformed tables, and name the offending component or predicate key (and missing `MCRT` registration) in rejected advancement diagnostics. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#984](https://github.com/MarrowMC/marrow/issues/984). ([#990](https://github.com/MarrowMC/marrow/pull/990))
- Quietly skip `TBL_STATE_PROP` (`MBSP`) entries that exactly match a block's built-in `BlockDef.state_bits` property instead of logging `MCNT_STATE_PROP_SKIP`, while still warning on real conflicts with the conflicting `STATE_*` flag named. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#985](https://github.com/MarrowMC/marrow/issues/985). ([#989](https://github.com/MarrowMC/marrow/pull/989))
- Suppress the spurious `Requested post effect does not exist: minecraft:end_of_frame` warning on world join and resource reload when no pack provides `end_of_frame.json`, while keeping custom `end_of_frame.json` packs and all other post-effect warnings intact. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#983](https://github.com/MarrowMC/marrow/issues/983). ([#988](https://github.com/MarrowMC/marrow/pull/988))

### Renderer

#### Improvements

- Resolve nested `MFLX` sprite IDs directly in `Ui.sprite` and the MRHI fluid-icon rasterizer, and crop vertical animated fluid strips to frame 0 so custom-textured, untinted fluids render cleanly. ([#967](https://github.com/MarrowMC/marrow/pull/967))

### CLI & Installers

#### Improvements

- Parallelize and fuse `marrow fuse` asset, data, and built-in resource pack ingestion into one deterministic pass (reusing `DirEntry.kind`, streaming `--compile` lockfile BLAKE3 digests inline, narrowing recipe preflight and blockstate checks, and recording full phase timings). On the 46-mod pack in `#953` (33,547 files, 34,176 assets, Windows 11), `assets_data` fell from `185,717.1 ms` to `10,235.6 ms` cold (`18.1x`, wall `187,743.5 ms` to `11,930.1 ms`, `15.7x`) and from `2,310.9 ms` to `462.4 ms` warm median (`5.0x`, `n = 3`, wall `3,396.2 ms` to `624.1 ms`, `5.4x`) with byte-identical outputs. ([#953](https://github.com/MarrowMC/marrow/pull/953))
- Add optional boolean `"required"` metadata on E2E scenario steps and assertions (rejecting non-booleans at load time with exit code `2`) and `--fail-fast` to `marrow e2e` and `marrow mc-driver`, skipping remaining steps and relaunches on failure while still running the first authenticated shutdown `quit` step and reporting `skipped` and `aborted_at` in JSON output. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#982](https://github.com/MarrowMC/marrow/issues/982). ([#991](https://github.com/MarrowMC/marrow/pull/991))

#### Bug fixes

- Stage verified `mods/<id>.clot` files atomically on dedicated servers and standalone instances during `marrow update --apply` (plus `marrow add` and `marrow sync`), print the dependency-ordered `-Dmarrow.clot=` line, and detect and repair same-version locked mods missing a compatible `clot-<target>` layer instead of reporting `everything is up to date`. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#969](https://github.com/MarrowMC/marrow/issues/969) and [#970](https://github.com/MarrowMC/marrow/issues/970). ([#976](https://github.com/MarrowMC/marrow/pull/976))
- Skip the `java_stack_guard` warning in `marrow doctor` and `-XX:+AlwaysPreTouchStacks` in `marrow mc-driver` and `launcher` on Windows Microsoft Build of OpenJDK `25.0.5.1+` (including updated Mojang `java-runtime-epsilon` `25.0.5.1+`), where `JDK-8394484` is patched; keep failing closed on other or unverified Windows JDK 25 builds and keep the 256 KiB read-only stack probe in `marrow.dll` on all Windows JDKs. Thanks [@G9Pedro](https://github.com/G9Pedro) for [#975](https://github.com/MarrowMC/marrow/issues/975). ([#977](https://github.com/MarrowMC/marrow/pull/977))
- Merge colliding `assets/<ns>/atlases/*.json` `"sources"` arrays in deterministic load order (deduplicating exact canonical entries by keeping the last occurrence) across `marrow fuse`, `--merge-clot`, `--assets-dir`, and multi-slot `VirtualPackV2` instead of dropping later mods. ([#964](https://github.com/MarrowMC/marrow/pull/964))
- Drain `HOOK_LIVING_DEATH` slots via the `MSE1` server-event mailbox during fault-free `marrow fuzz` teardown so co-mounted wearable mods no longer trigger false-positive `void` failures while real voids, metadata loss, and dupes still fail. ([#974](https://github.com/MarrowMC/marrow/pull/974))

### Site & Docs

#### Bug fixes

- Sync the `Files` permission label on `marrowmc.com` to `Read mod config & read/write mod exports` (and update the `CAP_FILES` doc comment), and require a valid `.marrow` archive plus an allowed HTTPS release URL for the first version on `/submit` before copying JSON or opening a PR. ([#962](https://github.com/MarrowMC/marrow/pull/962))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/v0.3.10...v0.3.11

## 2026-12-26 v0.3.10

### Highlights

- **SDK v3 Grows from 661 to 721 Opcodes (Zero Breaking ABI Changes)**: `ABI_SCHEMA_HASH` stays `0x85489C13272F9C82` with zero new primary hook bits (extended hooks grow from `14` to `18`), and `SDK_SCHEMA_HASH = 0xAB1CF759741AB108` keeps all `110` prior additive ABI v4 hashes compatible, including `v0.3.9`. You can now build deeper automation, entity, and content mods with `entity_save_nbt`, `entity_shear`, `roll_loot_table`, `tick_block_entity`, `custom_smithing`, `match_brewing`, `match_stonecutting`, `.ExplosionDetonate`, `.EffectApply`, `MPOI`/`MVPR` villagers (including `MVPR` v2 hero gift loot tables), inverted fluids, `MPOT` potions, and custom boats and zombies. ([#840](https://github.com/MarrowMC/marrow/pull/840), [#884](https://github.com/MarrowMC/marrow/pull/884), [#885](https://github.com/MarrowMC/marrow/pull/885), [#891](https://github.com/MarrowMC/marrow/pull/891), [#893](https://github.com/MarrowMC/marrow/pull/893), [#904](https://github.com/MarrowMC/marrow/pull/904), [#909](https://github.com/MarrowMC/marrow/pull/909))
- **Composable Worldgen, Biome Regions, and Staged Chunk Decoration**: You can now add composable biome regions, material rules, biome modifiers, aquifer exclusions, repalettes, data overlays, worldgen removals and swaps, `concentric_rings`, and `marrow:feature` with `WorldWrite.place_feature`. Staged `HOOK_CHUNK_DECORATE`, `write_chunk_sections`, `sample_gen_columns`, `chunk_structure_refs`, `set_spawner_entity`, `set_world_spawn`, and `.WorldSpawn` support custom terrain and structure generation on `26.4.1`. ([#834](https://github.com/MarrowMC/marrow/pull/834), [#856](https://github.com/MarrowMC/marrow/pull/856), [#894](https://github.com/MarrowMC/marrow/pull/894), [#898](https://github.com/MarrowMC/marrow/pull/898))
- **Common-Side Sandboxed `Files`, Export Read-Back, and `CreateWorldScreen` Buttons**: `marrow.Files` now works on both client and server sides (`.png` export stays client-only), adding `Files.list_exports`, `Files.read_export`, and UTF-8 `.json`-only `Files.write_config_json` under `<gameDir>/config/<mod_id>/`. Mods can also place menu buttons in `CreateWorldScreen`'s `More` tab (`MENU_TARGET_CREATE_WORLD_MORE`) and react to `BEV_START_SLEEP`. ([#900](https://github.com/MarrowMC/marrow/pull/900), [#908](https://github.com/MarrowMC/marrow/pull/908))
- **Connected, Layered, and Fluid-Tank Models Plus In-World Entities**: You can render `marrow:layered_item`, `marrow:armor_layers`, `marrow:connected`, `connected_radius`, and `marrow:fluid_box`/`fluid_tank` models with HSB and per-layer block tints, draw in-world entities via `Gpu.world_entity_draw`, and set per-entity glow overrides. ([#826](https://github.com/MarrowMC/marrow/pull/826), [#834](https://github.com/MarrowMC/marrow/pull/834), [#840](https://github.com/MarrowMC/marrow/pull/840), [#845](https://github.com/MarrowMC/marrow/pull/845), [#885](https://github.com/MarrowMC/marrow/pull/885), [#898](https://github.com/MarrowMC/marrow/pull/898))
- **External Registry Dependencies, 256 MiB Asset Packs, and Quieter Catch-Up**: Fuse standalone single-mod `.clot` archives with `marrow fuse --allow-external-deps` and let `marrow add` and `marrow play` resolve required transitive `versions[].deps` automatically, allow `.Files` in sandbox checks with `--allow-files`, and ship companion `assets` `.zip` archives up to `256 MiB` unpacked. Singleplayer offline catch-up now triggers only when a world has recorded simulation activity or registered `PortBus` ports. ([#861](https://github.com/MarrowMC/marrow/pull/861), [#879](https://github.com/MarrowMC/marrow/pull/879), [#896](https://github.com/MarrowMC/marrow/pull/896), [#915](https://github.com/MarrowMC/marrow/pull/915))

### Core & Runtime

#### Improvements

- Only offer or run singleplayer offline catch-up when a world has at least one `HOOK_SERVER_TICK` mod and either persisted `has_sim_activity` (from `Core.note_sim_activity()` or `PortBus` ports in `timeline.bcfg`) or `PortBus` ports registered on load. ([#896](https://github.com/MarrowMC/marrow/pull/896))
- Promote `MBLX` offset `+28` to `flags_hi` for additional block-extra flags, and expand `EXT_HOOK_COUNT` from `14` to `18` (`FEATURE_PLACE`, `EXPLOSION_DETONATE`, `WORLD_SPAWN`, `EFFECT_APPLY`) with `ABI_SCHEMA_HASH` unchanged at `0x85489C13272F9C82`. ([#856](https://github.com/MarrowMC/marrow/pull/856), [#864](https://github.com/MarrowMC/marrow/pull/864), [#885](https://github.com/MarrowMC/marrow/pull/885), [#893](https://github.com/MarrowMC/marrow/pull/893), [#894](https://github.com/MarrowMC/marrow/pull/894))
- Widen `marrow.Files` (`SVC_FILES`) from client-only to common-side while keeping it excluded from remote-base and workbench masks. ([#908](https://github.com/MarrowMC/marrow/pull/908))

#### Bug fixes

- Probe 256 KiB of Windows thread stack headroom page-by-page (read-only 4 KiB volatile loads bounded above `DeallocationStack` and HotSpot's bottom guard zone) before every FFM upcall and on `marrow_dispatch` entry, keeping `PAGE_GUARD` and `TEB.StackLimit` intact against upstream `JDK-8394484` crashes without requiring `-XX:+AlwaysPreTouchStacks`. ([#935](https://github.com/MarrowMC/marrow/issues/935))
- Prevent same-frame click-through when popping a local screen stack during `HOOK_HUD_2D`. ([#942](https://github.com/MarrowMC/marrow/pull/942))
- Split `MOD_LOG` rate limiting by severity so noisy info/debug logs do not suppress warnings or errors. ([#947](https://github.com/MarrowMC/marrow/pull/947))
- Size the x-ray overlay budget by the real byte count of non-empty `Vertex32` mesh draws, including mixed-pass batches and pass headers. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#874](https://github.com/MarrowMC/marrow/pull/874))
- Flush pending wearable clears before resetting `is_server_hook`. ([#872](https://github.com/MarrowMC/marrow/pull/872))
- Fail closed on `POST /record/start` when unsupported, returning HTTP `501` for unimplemented codecs or missing live frame-readback backends (including `26.4.1` Renderpearl), HTTP `409` on dedicated servers, and actionable JSON messages on `400`/`403`. ([#871](https://github.com/MarrowMC/marrow/pull/871))
- Wait for teleport acknowledgment and client load before dispatching agent world clicks. ([#876](https://github.com/MarrowMC/marrow/pull/876))

### SDK

#### Improvements

- Add additive `MENU_SCREEN_FLAG_PAUSES`, `MENU_SCREEN_FLAG_NON_CONTAINER`, `MENU_SCREEN_FLAG_DISABLE_OVERLAYS`, `SCREEN_FLAG_NO_OVERLAYS`, and `SCREEN_REPLACE_NO_OVERLAYS` flags so overlays can distinguish non-container `MarrowScreen`s in `MenuScreenInfo`. ([#950](https://github.com/MarrowMC/marrow/pull/950))
- Add `TAG_KIND_STRUCTURE` for querying structure tags without changing `SDK_SCHEMA_HASH` or `ABI_SCHEMA_HASH`. ([#943](https://github.com/MarrowMC/marrow/pull/943))
- Add entity and item tag collision matchers plus per-block-type default collision policies. ([#934](https://github.com/MarrowMC/marrow/pull/934))
- Add `DMG_EX_SUPPRESS_DROPS` to `WorldWrite.apply_damage_ex` so synchronous lethal hits can suppress vanilla mob item drops and XP orbs without blocking death hooks or animations. ([#933](https://github.com/MarrowMC/marrow/pull/933))
- Support `16` to `64 KiB` entity SNBT payloads in `WorldWrite.spawn_entity_nbt`. ([#918](https://github.com/MarrowMC/marrow/pull/918))
- Allow `.AnvilEval` handlers to veto and clear vanilla anvil output. ([#917](https://github.com/MarrowMC/marrow/pull/917))
- Add `Files.list_exports` and `Files.read_export` for sandboxed `<gameDir>/exports/<mod_id>/` (`.png`, `.json`, `.txt`, `.csv`), plus `Files.write_config_json` for UTF-8 `.json` files under `<gameDir>/config/<mod_id>/` (up to `1 MiB` per file; `.png` export stays client-only). ([#900](https://github.com/MarrowMC/marrow/pull/900), [#908](https://github.com/MarrowMC/marrow/pull/908))
- Add `MENU_TARGET_CREATE_WORLD_MORE` menu buttons for `CreateWorldScreen`'s `More` tab and the `BEV_START_SLEEP` block event. ([#908](https://github.com/MarrowMC/marrow/pull/908))
- Add `WorldWrite.entity_shear`, `roll_loot_table`, `enchant_item_random`, `set_block_destroy_progress`, and `player_spin_attack`, plus `WorldRead.entity_xp_reward`, `match_brewing`, `item_potion_effects`, `biome_mobs_at`, `item_fireworks_info`, `MBLX_HI` sticky/fungus flags, and `MBX2` friction. ([#904](https://github.com/MarrowMC/marrow/pull/904))
- Add `WorldRead.entity_save_nbt`, `custom_smithing`, `WorldWrite.tick_block_entity`, `entity_set_flags`, `entity_set_target`, `entity_set_air_supply`, `player_set_break_speed_mult`, `TRAIT_PHASE_WALLS`, `TRAIT_NO_AIR_MINE_PENALTY`, dynamic fuel, `MITD` v2, and item-in-fluid events. ([#891](https://github.com/MarrowMC/marrow/pull/891))
- Add inverted fluids, `MPOT` potions, flower pots, `MBX2` sticky/dampen, `MENB`/`MENX` entity bases, piggyback sync, `WorldWrite.entity_set_size`, `.EffectApply` (`effect_apply_set_result`), and additional `TRAIT_STAT_*` scalars (`TRAIT_STAT_MAX = 21`). ([#893](https://github.com/MarrowMC/marrow/pull/893))
- Add `.ExplosionDetonate` (`explosion_targets`, `explosion_remove`), animal breeding (`animal_can_breed_with`, `animal_set_in_love`), `MPOI`/`MVPR` villager POIs and professions, optional `MVPR` v2 Hero of the Village gift loot tables, portable crafting menus, and zero-cost anvil pickup. ([#885](https://github.com/MarrowMC/marrow/pull/885), [#909](https://github.com/MarrowMC/marrow/pull/909))
- Add custom boats, zombies, `MSPN`, colored particles, and `MBX2` block polish. ([#884](https://github.com/MarrowMC/marrow/pull/884))
- Add staged `HOOK_CHUNK_DECORATE`, `WorldWrite.write_chunk_sections`, `set_spawner_entity`, `set_world_spawn`, `WorldRead.sample_gen_columns`, `chunk_structure_refs`, `.WorldSpawn`, `WorldWrite.place_feature`, `marrow:feature`, and Creaking heart binding (`WorldWrite.entity_bind_home`, `BEV_CREAKING_HURT`). ([#856](https://github.com/MarrowMC/marrow/pull/856), [#894](https://github.com/MarrowMC/marrow/pull/894), [#898](https://github.com/MarrowMC/marrow/pull/898))
- Add `WorldRead.block_entities`, server-authoritative `WorldWrite.entity_set_carrier`, and partial blockstate string resolution in `WorldRead.block_state_id`. ([#838](https://github.com/MarrowMC/marrow/pull/838), [#878](https://github.com/MarrowMC/marrow/pull/878), [#889](https://github.com/MarrowMC/marrow/pull/889))
- Add `WorldRead.entity_sounds`, `entity_container_slots`, `world_telemetry`, `item_meta_ex`, `item_destroy_speed`, `item_components_snbt`, `item_tooltip_lines_server`, `block_possible_props`, extra entity flags, `Ui.narrate`, and `Data.fluid_info`. ([#870](https://github.com/MarrowMC/marrow/pull/870))
- Add `MIT2` v2 rod, shears, and ranged scaling, `item_fuel_info`, `enchantment_check`, `item_craft_props`, `match_stonecutting`, `random_tick_block`, `apply_bonemeal_ex`, crop queries, and the item-break hook. ([#840](https://github.com/MarrowMC/marrow/pull/840))
- Add virtual redstone, `WorldRead.comparator_signal`, `WorldWrite.set_block_flag_override`, `BEV_NOTE_BLOCK_PLAY`, `BEV_FALL_ON`, `MBLX` flags, `MBAP`, sound/particle support, `MBLX_DYNAMIC_SHAPE`, `WorldWrite.set_block_shape`, and `MITX_FLAG_NO_BREAK_RESET`. ([#831](https://github.com/MarrowMC/marrow/pull/831), [#845](https://github.com/MarrowMC/marrow/pull/845))
- Add inventory effect suppression, recipe book toggle and exclusions, `Ui.creative_tab_stacks`, `Ui.component_intern_snbt_client`, and `Ui.menu_selectable_recipes` (stonecutter recipes). ([#825](https://github.com/MarrowMC/marrow/pull/825))

#### Bug fixes

- Stop `EventContext.meta_id` from falling back to `state_meta_12` on bare block events, and export `EV_FLAG_ITEM_META`, `EV_FLAG_COMMITTED`, and `EV_FLAG_CREATIVE` from `packages/sdk`. ([#921](https://github.com/MarrowMC/marrow/pull/921))
- Return `.Some` from `entity_player_id` only for real players. ([#873](https://github.com/MarrowMC/marrow/pull/873))
- Sync the backing entity on `SimHost` `player_teleport`, and enforce live `MCP1` parity (validation, normalization, deduplication, and `!key:{}` removal tombstones) in `SimHost` `component_intern_snbt`. ([#869](https://github.com/MarrowMC/marrow/pull/869), [#880](https://github.com/MarrowMC/marrow/pull/880))
- Add `SKULL_PRESET_SPIDER` and re-export `SOUND_*` flags. ([#841](https://github.com/MarrowMC/marrow/pull/841))

### Host

#### Improvements

- Add additive biome mob spawn injection (`add_spawns`) via `ChunkGenerator.getMobsAt` for Minecraft `26.4.1`. ([#924](https://github.com/MarrowMC/marrow/pull/924))
- Add composable biome regions, material rule additions, biome modifiers, aquifer exclusions, repalettes, data overlays, worldgen removals and swaps, and `concentric_rings` placement on `26.4.1`. ([#834](https://github.com/MarrowMC/marrow/pull/834), [#856](https://github.com/MarrowMC/marrow/pull/856), [#898](https://github.com/MarrowMC/marrow/pull/898))

#### Bug fixes

- Raise the internal `HC_MATCH_CRAFTING` (`WorldRead.match_crafting`) active `marrow:custom_crafting` recipe hash cap from `255` to `32,768`. ([#949](https://github.com/MarrowMC/marrow/pull/949))
- Align `BlockMiningOverride.min_tool_tier` (`0..=5`) with `BlockDef.min_tool_tier` and add shared `TOOL_TIER_*` constants. ([#946](https://github.com/MarrowMC/marrow/pull/946))
- Read `WorldRead.heightmap_y` and `biome_climate_at` from `activeChunkGenTarget` during `HOOK_CHUNK_GEN` instead of returning `None`. ([#930](https://github.com/MarrowMC/marrow/pull/930))
- Drain deferred post-dispatch tasks iteratively outside `eventContextLock` to avoid crashes on back-to-back `marrow:feature` placements. ([#929](https://github.com/MarrowMC/marrow/pull/929))
- Pass `javac` arguments via an argument file under `host/build` in `build-core.ps1` and `build-core.sh` to avoid Windows command-line length limits. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#863](https://github.com/MarrowMC/marrow/pull/863))
- Allow `marrow` placement modifiers in `26.4.1` inline placement lists. ([#899](https://github.com/MarrowMC/marrow/pull/899))
- Avoid reading unbound tags in `MarrowCustomRecipe`, and always clear `IN_SYNTH` and synthetic inventory in `hcSyntheticPlayerAct`. ([#881](https://github.com/MarrowMC/marrow/pull/881), [#882](https://github.com/MarrowMC/marrow/pull/882))
- Skip synthetic and re-entrant player mirror refreshes and defer ring publish. ([#866](https://github.com/MarrowMC/marrow/pull/866))
- Reset the anvil `EditBox` cursor before shrinking `maxLength`, and avoid stale prefixes or split UTF-16 surrogates. ([#858](https://github.com/MarrowMC/marrow/pull/858), [#868](https://github.com/MarrowMC/marrow/pull/868))
- Avoid a `HOOK_CHUNK_GEN` deadlock and treat missing targets as a no-op in `set_container_loot_table`. ([#835](https://github.com/MarrowMC/marrow/pull/835))
- Keep `> 1.0`-tall `IMITATE_COLLISION_SHAPE` blocks in `BlockCollisions`, respect `MBLX_LIGHT_DAMPEN_WHEN_ACTIVE` in `propagatesSkylightDown`, fix `LivingEntity` invulnerability time, and cancel ranged `onUseTick`. ([#836](https://github.com/MarrowMC/marrow/pull/836), [#841](https://github.com/MarrowMC/marrow/pull/841), [#842](https://github.com/MarrowMC/marrow/pull/842))

### Renderer

#### Improvements

- Add an optional top-level `when` predicate to `marrow:connected_radius` model specs. ([#925](https://github.com/MarrowMC/marrow/pull/925))
- Add the declarative `marrow:entity_item` `SpecialModelRenderer` for miniature captured-entity item icons. ([#922](https://github.com/MarrowMC/marrow/pull/922))
- Add `marrow:layered_item`, `marrow:armor_layers`, `marrow:connected`, `connected_radius`, and `marrow:fluid_box`/`fluid_tank` models, plus HSB block tints and `Gpu.set_block_tint_layer_batch`. ([#826](https://github.com/MarrowMC/marrow/pull/826), [#834](https://github.com/MarrowMC/marrow/pull/834), [#845](https://github.com/MarrowMC/marrow/pull/845), [#898](https://github.com/MarrowMC/marrow/pull/898))
- Add `Gpu.world_entity_draw` and `Gpu.set_entity_glow_overrides`. ([#840](https://github.com/MarrowMC/marrow/pull/840), [#885](https://github.com/MarrowMC/marrow/pull/885))

#### Bug fixes

- Align `Gpu.particles_draw` blend modes with `particle.BLEND_*`. ([#875](https://github.com/MarrowMC/marrow/pull/875))
- Keep block tints when clearing block mimics. ([#848](https://github.com/MarrowMC/marrow/pull/848))

### CLI & Installers

#### Improvements

- Add `marrow fuse --allow-external-deps` (preserving external dependencies in `MCAT` and `marrow.lock` while still failing closed on missing `marrow/*` deps, self-deps, cycles, invalid SemVer, and conflicts), and resolve required transitive `versions[].deps` in `marrow add` and `marrow play`. ([#879](https://github.com/MarrowMC/marrow/pull/879))
- Raise the companion `assets` `.zip` unpacked cap to `256 MiB` (`128 MiB` packed, `64 MiB` per file), print unpacked asset usage in `marrow check`, and warn at 80% of the limit in `marrow check` and `marrow fuse`. ([#915](https://github.com/MarrowMC/marrow/pull/915))
- Add `--allow-files` to `marrow check --sandbox` and `marrow fuse --sandbox` to opt in to `.Files`. ([#861](https://github.com/MarrowMC/marrow/pull/861))
- Support `normal`, `default`, and `deep_flat` `world.preset` values in `mc-driver`, and report exit code, lifetime, and last log line on early `mc-driver` exit. ([#834](https://github.com/MarrowMC/marrow/pull/834), [#837](https://github.com/MarrowMC/marrow/pull/837), [#857](https://github.com/MarrowMC/marrow/pull/857))

#### Bug fixes

- Pass `-XX:+UnlockDiagnosticVMOptions -XX:+AlwaysPreTouchStacks` on Windows in `marrow mc-driver` and `launcher` as defense-in-depth for `JDK-8394484`, and add a `java_stack_guard` warning in `marrow doctor` on Windows JDK 25 when the flag is not set in JVM options environment variables. ([#935](https://github.com/MarrowMC/marrow/issues/935))
- Align `CS_MAX_ZIP_ENTRIES` with `MAX_ASSETS_ARCHIVE_ENTRIES` (`32,768`) in CLI and launcher capture/archive handling. ([#928](https://github.com/MarrowMC/marrow/pull/928))
- Stage `world.difficulty` and make `/difficulty` idempotent on `26.4.1`. ([#888](https://github.com/MarrowMC/marrow/pull/888))

### Site & Docs

#### Improvements

- Clarify `spawn_entity` `def_id` and live-host bounds across SDK, CLI, and site docs. ([#926](https://github.com/MarrowMC/marrow/pull/926))
- Document `include_c_tags: true`, `marrow.pack_mesh_light`, the mandatory two-seed `marrow fuzz` conservation gate, `--allow-files`/`--allow-input-write`/`--allow-external-deps`, `POST /record/start` fail-closed behavior, and `MarrowMC/registry` oldest-first `versions` ordering and player-facing `versions[].notes` in `MOD_PORTING_PLAYBOOK.md`. ([#916](https://github.com/MarrowMC/marrow/pull/916))
- Document that `item_set_default_components_snbt` only affects new or reloaded stacks. ([#887](https://github.com/MarrowMC/marrow/pull/887))

#### Bug fixes

- Retry transient HTTP `429`, HTTP `5xx`, and network errors (up to 3 attempts with backoff, never retrying `404`) when mirroring registry media in `site/scripts/gen_registry.ts`. ([#916](https://github.com/MarrowMC/marrow/pull/916))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/v0.3.9...v0.3.10

## 2026-12-26 v0.3.9

### Highlights

- **Dedicated Servers Boot Cleanly Again**: Dedicated servers no longer crash at startup with `Tags not bound` (introduced in `v0.3.8`), and every release now runs a dedicated-server smoke test before publishing. Mod saves also flush when a signal stops the game, and server menus open for the right player. ([#671](https://github.com/MarrowMC/marrow/pull/671), [#711](https://github.com/MarrowMC/marrow/pull/711), [#715](https://github.com/MarrowMC/marrow/pull/715), [#775](https://github.com/MarrowMC/marrow/pull/775))
- **SDK v3 Grows from 567 to 661 Opcodes (Zero Breaking ABI Changes)**: `ABI_SCHEMA_HASH` stays `0x85489C13272F9C82` with zero new primary hook bits, and `SDK_SCHEMA_HASH = 0x4300B5E946B6B30F` keeps all 93 prior additive ABI v4 hashes compatible. You can now ship `RWE1` batched redstone wire evaluators, `MEXT` chained content extensions, `MarrowMobRenderer` and spawn eggs, extended wearable traits, custom projectiles and ranged item bases, `WorldWrite.explode`, `marrow:custom_brewing`, `.ItemPickup`, `.AnvilEval`, custom 3D skulls, block-entity NBT, 2 MiB clipboards, `roll_block_loot`, selective block collision, and block imitation/tints. ([#695](https://github.com/MarrowMC/marrow/pull/695), [#713](https://github.com/MarrowMC/marrow/pull/713), [#724](https://github.com/MarrowMC/marrow/pull/724), [#734](https://github.com/MarrowMC/marrow/pull/734), [#744](https://github.com/MarrowMC/marrow/pull/744), [#758](https://github.com/MarrowMC/marrow/pull/758), [#798](https://github.com/MarrowMC/marrow/pull/798), [#806](https://github.com/MarrowMC/marrow/pull/806), [#822](https://github.com/MarrowMC/marrow/pull/822))
- **Detached Camera, 3D Block Scenes, Weather Control, and HUD Transforms**: You can drive a live detached camera with input capture, fullbright, and overlay suppression, render translucent UV-clipped `BlockState` ghosts and retained 100k-block `block_scene`s (plus `Ui.block_scene` previews and grayscale holograms), suppress vanilla rain/snow/splashes/sound, and draw rotated HUD poses, player heads, scaled/tinted `Ui.item_ex`, and default mouse-button keybinds. ([#672](https://github.com/MarrowMC/marrow/pull/672), [#673](https://github.com/MarrowMC/marrow/pull/673), [#718](https://github.com/MarrowMC/marrow/pull/718), [#769](https://github.com/MarrowMC/marrow/pull/769))
- **In-Game Framebuffer Capture, Dynamic Canvases, Creative Variants, and Sandboxed Exports**: Mods can capture pre-HUD world or post-GUI cropped rectangles asynchronously, draw `Gpu` textures in UIs, tooltips, held map-style canvases, and item frames, export files safely via `Files.write_export` under `<gameDir>/exports/<mod_id>/`, place custom books on vanilla lecterns, populate component-bearing `CreativeModeTab` variants, and play looping/stoppable client sound voices. ([#753](https://github.com/MarrowMC/marrow/pull/753), [#779](https://github.com/MarrowMC/marrow/pull/779), [#809](https://github.com/MarrowMC/marrow/pull/809))
- **Faster Tooling, `include_c_tags`, Live `data/` Reload, and Signed Registry Sync**: Declare `include_c_tags: true` directly in `marrow.blood`, reload `data/` files live in `marrow dev`, verify Ed25519 registry snapshot signatures in `marrow sync`, and enjoy faster `marrow test` (skipping non-`.blood` assets) and Windows `mc-driver` runs (`msys_pid_is_alive`). ([#708](https://github.com/MarrowMC/marrow/pull/708), [#710](https://github.com/MarrowMC/marrow/pull/710), [#748](https://github.com/MarrowMC/marrow/pull/748), [#774](https://github.com/MarrowMC/marrow/pull/774), [#792](https://github.com/MarrowMC/marrow/pull/792))

### Core & Runtime

#### Improvements

- Add the `RWE1` batched off-heap redstone wire evaluator (`EXT_HOOK_ID_REDSTONE_WIRE = 10`) with deterministic orientation and automatic fallback to vanilla on disable or quarantine. ([#695](https://github.com/MarrowMC/marrow/pull/695))
- Add the `MEXT` chained `MCNT` extension directory, scoped `TBL_STATE_PROP` IDs (`ns:scope/name`), and `TBL_EFFECT`/`TBL_PARTICLE` support in `APPEND_ONLY` loads. ([#706](https://github.com/MarrowMC/marrow/pull/706), [#713](https://github.com/MarrowMC/marrow/pull/713), [#781](https://github.com/MarrowMC/marrow/pull/781))
- Add `Core.note_sim_activity` for fast-forward quiet windows, and log failing service IDs, opcodes, and `SVC_ERR_*` codes before `VtableInvoker` traps. ([#709](https://github.com/MarrowMC/marrow/pull/709), [#783](https://github.com/MarrowMC/marrow/pull/783))
- Replace `tasklist` and `ps` PID probes with native `msys_pid_is_alive`. ([#774](https://github.com/MarrowMC/marrow/pull/774))
- Add opt-in remote `.marrow` source-mod sync, and add `6` conventional `c:*` biome and block tags (`314` to `320`). ([#712](https://github.com/MarrowMC/marrow/pull/712), [#718](https://github.com/MarrowMC/marrow/pull/718))
- Wire `MCD1` `component_delta_ring` in the fuzzer and improve break, self-drop, and first-join grant checks. ([#704](https://github.com/MarrowMC/marrow/pull/704), [#793](https://github.com/MarrowMC/marrow/pull/793))

#### Bug fixes

- Keep mods with ports, crafting, audio, or services on one thread at a time. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#691](https://github.com/MarrowMC/marrow/pull/691))
- Open server menus in the right player's game, and harden remote `marrow:screen` handling. Thanks [@OneNoted](https://github.com/OneNoted) for `#775`. ([#775](https://github.com/MarrowMC/marrow/pull/775), [#790](https://github.com/MarrowMC/marrow/pull/790))
- Expand the entity ring to hold up to `120,000` entities. Thanks [@OneNoted](https://github.com/OneNoted). ([#749](https://github.com/MarrowMC/marrow/pull/749))
- Save mod data when a signal ends the game, and harden `ExitHook` registration, handoff, and thread execution. Thanks [@OneNoted](https://github.com/OneNoted) for `#711`. ([#711](https://github.com/MarrowMC/marrow/pull/711), [#717](https://github.com/MarrowMC/marrow/pull/717))
- Route host sync calls through the `SimCmdSink` guard, preserve `u32` `BlockState` IDs in `ChunkIngestRing`, and keep non-player `EV_BLOCK_PLACE` `player_id` at `0`. ([#702](https://github.com/MarrowMC/marrow/pull/702), [#707](https://github.com/MarrowMC/marrow/pull/707), [#811](https://github.com/MarrowMC/marrow/pull/811))
- Steer the agent bot from the player instead of a detached camera, and harden cached bot pose resets on disconnect. Thanks [@OneNoted](https://github.com/OneNoted) for `#738`. ([#738](https://github.com/MarrowMC/marrow/pull/738), [#746](https://github.com/MarrowMC/marrow/pull/746))
- Transfer `text_field` focus across mods on click, and clear stale Mod Workbench footers with per-revision trap badges. ([#700](https://github.com/MarrowMC/marrow/pull/700), [#705](https://github.com/MarrowMC/marrow/pull/705))
- Update stale `datapack` (`314` to `320` seeded `c:*` tags) and `content` (`MBLB` invalid-kind boundary after `BLOCK_BASE_WALL_SKULL = 17`) test assertions.

### SDK

#### Improvements

- Add `WorldRead.player_team`, `Ui.player_head`, `Ui.push_pose`/`pop_pose`, `Ui.item_ex`, `Gpu.camera_matrices`, `Net.send_system_message`, `TBL_KEYBIND` mouse-button defaults (`KEYTYPE_MOUSE`), and `RAYCAST_VISUAL` (up to `4,096` blocks). ([#672](https://github.com/MarrowMC/marrow/pull/672))
- Add live detached camera (`Gpu.set_camera` / `set_detached_camera`), `Gpu.set_lightmap_brightness`, submersion/overlay suppression, client input and look capture, and `Gpu.set_look_sensitivity_scale`. ([#673](https://github.com/MarrowMC/marrow/pull/673), [#779](https://github.com/MarrowMC/marrow/pull/779))
- Add `MarrowMobRenderer`, `SpawnEggItem`, `MarrowPlainEntity` hurt/AABB/pick/gravity ops, `WorldWrite.set_container_loot_table`, `WorldRead.match_cooking`, custom `GameEvent`s (`MGEV`), `SPAWN_KIND_FINALIZE`, `SLIM_ONLY`/`WIDE_ONLY` hand filters, `ItemEntity` pickup delay/thrower, and `PLAYER_FLAG_{ON_CLIMBABLE,USING_ITEM,SWINGING}`. ([#713](https://github.com/MarrowMC/marrow/pull/713))
- Add extended wearable `TRAIT_*` flags and `entity_set_trait_scalar` with S2C sync, `item_set_default_components_snbt`, upright spear/block-transform and indestructible-at-1 flags, and post-mitigation `.LivingDamaged`. ([#734](https://github.com/MarrowMC/marrow/pull/734))
- Add `WorldWrite.explode`, `MENB` v2 custom projectiles and `.ProjectileEvent`, `ArrowItem`/`ProjectileWeaponItem` bases, `marrow:custom_brewing`, and combat/`MITX` v2 extras. ([#744](https://github.com/MarrowMC/marrow/pull/744), [#758](https://github.com/MarrowMC/marrow/pull/758))
- Add `.ItemPickup`, `.AnvilEval`, `EFF_FLAG_PREVENT_TELEPORT`, `BLOCK_BASE_SKULL`/`BLOCK_BASE_WALL_SKULL` (`MSKL`), `ITEM_BASE_SMITHING_TEMPLATE` (`MSMT`), `marrow:tag_smelting`/`tag_blasting`, `WorldRead.local_player_use_state`, and `potion_list`/`potion_id`. ([#798](https://github.com/MarrowMC/marrow/pull/798))
- Add chunked `2 MiB` block-entity NBT read/write, `SET_BLOCK_SKIP_BE_SIDEEFFECTS`, gated `2 MiB` `Ui.get_clipboard`/`set_clipboard_large`, `block_can_survive` (with `WATER_EVAPORATES`), `block_state_transform`, `block_update_shape`, `roll_block_loot` (supporting `player_id = 0` and `tool_meta_id`), `item_set_enchant_filter`, `MBLX_FULL_SHADE_BRIGHTNESS`, Creative mining-mode flags, and runtime container-nesting flags. ([#724](https://github.com/MarrowMC/marrow/pull/724))
- Add `IMITATE_SHAPE`/`COLLISION_SHAPE`/`EMPTY_OUTLINE`, per-entity selective block collision, per-position blast resistance, batched `Gpu.set_block_tint_batch`, static `BlockTintSource` registration, and `MBLX` flags. ([#806](https://github.com/MarrowMC/marrow/pull/806))
- Add synthetic/fake-player server actions, `WorldWrite.apply_damage_ex` (player-attributed damage and Looting), atomic player Ender Chest transfer, arbitrary-stack tool checks, cross-dimension non-player `entity_teleport`, and in-world fluid/`BucketPickup` ops. ([#822](https://github.com/MarrowMC/marrow/pull/822))
- Add component-bearing `CreativeModeTab` variants (`Ui.creative_tab_set_stacks`), `MOVE_RESET_FLY_TICKS`, `MOVE_STOP_FALL_FLYING`, client `LocalPlayer` velocity prediction, looping/stoppable `Ui.play_client_sound_voice`, `MarrowCustomRecipe` `display_key`, and synchronous `component_intern`. ([#753](https://github.com/MarrowMC/marrow/pull/753))
- Add sandboxed `Files.write_export` (`KNOWN_FOLDER_MOD_EXPORTS`), `MITX_FLAG_LECTERN_BOOK` with `lectern_get`/`lectern_set`, `max_anvil_name_len` (`50..=200`), and `Ui.set_potion_color_override`. ([#809](https://github.com/MarrowMC/marrow/pull/809))
- Add `Net.peek`, `WorldRead.player_open_menu`, `Data.tag_entries` reverse lookup, `Audio.stream_category`, and full 64-bit hash and `meta_id` parity for `drop_item_ex`. ([#716](https://github.com/MarrowMC/marrow/pull/716), [#721](https://github.com/MarrowMC/marrow/pull/721), [#773](https://github.com/MarrowMC/marrow/pull/773), [#812](https://github.com/MarrowMC/marrow/pull/812))

#### Bug fixes

- Remove detached-camera traps, enforce coordinate bounds and parity, and keep `SimHost` detached-camera updates zero-allocation. Thanks [@OneNoted](https://github.com/OneNoted) for `#723`. ([#722](https://github.com/MarrowMC/marrow/pull/722), [#723](https://github.com/MarrowMC/marrow/pull/723), [#737](https://github.com/MarrowMC/marrow/pull/737))
- Honor `Ui.item_ex` flags and tint inside `on_hud_2d`, and resolve `SPAWN_KIND_FINALIZE` `spawn_event_entity_id` in `SimHost`. ([#771](https://github.com/MarrowMC/marrow/pull/771), [#801](https://github.com/MarrowMC/marrow/pull/801))
- Fix `BeamSegment.uv_flags` index and `rgba_le` doc comments. ([#754](https://github.com/MarrowMC/marrow/pull/754))

### Host

#### Improvements

- Add the `marrow:grid` worldgen density function with optional deflate compression. ([#817](https://github.com/MarrowMC/marrow/pull/817), [#819](https://github.com/MarrowMC/marrow/pull/819))
- Emit item-stack components on `GET /state`, and add a dedicated-server smoke test to `release.yml`. ([#701](https://github.com/MarrowMC/marrow/pull/701), [#715](https://github.com/MarrowMC/marrow/pull/715), [#720](https://github.com/MarrowMC/marrow/pull/720))

#### Bug fixes

- Fix dedicated-server startup crashing with `Tags not bound` before registries freeze. Thanks [@OneNoted](https://github.com/OneNoted). ([#671](https://github.com/MarrowMC/marrow/pull/671))
- Clear cached recipes of a local server when it stops. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#757](https://github.com/MarrowMC/marrow/pull/757))
- Treat mounted mod dimensions as stable, cascade advancement exclusions across `marrow_layers`, and ignore valid `MTAG` v1 in `VirtualPackV2` block tables while naming malformed `MCNT` sources. ([#696](https://github.com/MarrowMC/marrow/pull/696), [#736](https://github.com/MarrowMC/marrow/pull/736), [#741](https://github.com/MarrowMC/marrow/pull/741))
- Decode 9-byte tagged `marrow:energy` item bars, skip `LiquidBlock` in implicit same-ID item pairing, mark colliding `MBLX` `offset_type` blocks as `dynamicShape`, and allow `MCNT`-registered particles in `26.4.1` biome `ambient_particles`. ([#724](https://github.com/MarrowMC/marrow/pull/724), [#770](https://github.com/MarrowMC/marrow/pull/770), [#821](https://github.com/MarrowMC/marrow/pull/821), [#823](https://github.com/MarrowMC/marrow/pull/823))
- Remove the duplicate `appendModKeyMappings` hook, defer `creative_tab_set_stacks` `ItemStack` builds until components bind, sync `inventoryMenu` when `MarrowItem` handles `HOOK_ITEM_ACTION`, and treat `CMD_ENTITY_SYNC` for removed entities as a no-op. ([#735](https://github.com/MarrowMC/marrow/pull/735), [#795](https://github.com/MarrowMC/marrow/pull/795), [#800](https://github.com/MarrowMC/marrow/pull/800), [#804](https://github.com/MarrowMC/marrow/pull/804))
- Add the `-PI/4` offset to `UPRIGHT_SPEAR_X_ROT`, dispatch `HOOK_ITEM_TOOLTIP` during post-GUI `tooltip_show_item`, and hide the pack-consent progress bar and tooltips under overlays. ([#698](https://github.com/MarrowMC/marrow/pull/698), [#799](https://github.com/MarrowMC/marrow/pull/799), [#813](https://github.com/MarrowMC/marrow/pull/813))

### Renderer

#### Improvements

- Add `Gpu.set_weather_suppress`, `set_particle_tint_rule`, `set_client_particle_wind`, `set_client_particle_wind_field` (with `InterceptedParticle.flags`), `set_weather_lean`, `CLIENT_OPT_WEATHER_RADIUS`, `WORLD_ITEM_FLAG_BLOCK_STATE`, and `BlockMeta.map_color_id` helpers. ([#718](https://github.com/MarrowMC/marrow/pull/718), [#777](https://github.com/MarrowMC/marrow/pull/777), [#805](https://github.com/MarrowMC/marrow/pull/805))
- Add `Gpu.world_block_draw` (with `GROWUP`/`RISEUP` UV-preserving clipping), retained `Gpu.block_scene_{upsert,draw,free}` (with `yaw_deg` and Rec.601 grayscale), and `Ui.block_scene`. ([#769](https://github.com/MarrowMC/marrow/pull/769))
- Add async pre-HUD `Gpu.capture_world_request`/`poll`, post-GUI cropped `capture_world_request_rect`, `Ui.draw_gpu_tex`, `TOOLTIP_CMD_BLIT_GPU_TEX`, `HUD_SUPPRESS_{CROSSHAIR,HOTBAR,ALL_VANILLA}`, `Gpu.set_held_canvas`, and `Gpu.set_item_frame_canvas`, and flush world items/text/scenes before `post_pass`. ([#779](https://github.com/MarrowMC/marrow/pull/779), [#809](https://github.com/MarrowMC/marrow/pull/809))
- Add `Gpu.banner_cloth_set`, `Gpu.block_entity_pose_offset`, the pre-sample `marrow_terrain_uv` shader hook, and `gpu_bind_opaque_depth` for `post_pass_ex`. ([#764](https://github.com/MarrowMC/marrow/pull/764), [#776](https://github.com/MarrowMC/marrow/pull/776), [#797](https://github.com/MarrowMC/marrow/pull/797), [#810](https://github.com/MarrowMC/marrow/pull/810))
- GPU-instance `Vertex32` meshes and draw the valid prefix on overflow. ([#782](https://github.com/MarrowMC/marrow/pull/782))

#### Bug fixes

- Orient `MESH_FLAG_BILLBOARD` and `MESH_FLAG_BILLBOARD_Y` on `MRHI`, refresh the scene-color copy between post passes reading `u1`, and render `Ui.block_scene` and `Ui.entity` below elevated `ui48` layers. ([#740](https://github.com/MarrowMC/marrow/pull/740), [#767](https://github.com/MarrowMC/marrow/pull/767), [#808](https://github.com/MarrowMC/marrow/pull/808))

### CLI & Installers

#### Improvements

- Add `include_c_tags` opt-in in `marrow.blood`, live `data/` reload in `marrow dev`, Ed25519 registry snapshot signature verification in `marrow sync`, and extended-hook/`.AudioTick` display in `marrow fuse` and `marrow inspect`. ([#708](https://github.com/MarrowMC/marrow/pull/708), [#710](https://github.com/MarrowMC/marrow/pull/710), [#726](https://github.com/MarrowMC/marrow/pull/726), [#748](https://github.com/MarrowMC/marrow/pull/748))
- Skip non-`.blood` pack assets when staging mods for `marrow test` and `marrow check`. ([#792](https://github.com/MarrowMC/marrow/pull/792))

#### Bug fixes

- Report why a world failed to load in `mc-driver` instead of timing out, and abort promptly when the child JVM exits. Thanks [@G9Pedro](https://github.com/G9Pedro) for `#670`. ([#670](https://github.com/MarrowMC/marrow/pull/670), [#724](https://github.com/MarrowMC/marrow/pull/724))
- Allow `/record` routes and preserve `--audio-wav` across environment and relaunch. ([#747](https://github.com/MarrowMC/marrow/pull/747))
- Report exact pack asset errors, allow scoped `data/` and `mcfunction`, recognize `MEXT`/`MGEV` custom `GameEvent`s, and validate data-driven registry tags against staged VFS JSONs. ([#745](https://github.com/MarrowMC/marrow/pull/745), [#796](https://github.com/MarrowMC/marrow/pull/796), [#820](https://github.com/MarrowMC/marrow/pull/820))

### Site & Docs

#### Improvements

- Add multi-category and Minecraft version tag filters on `/mods`, include `upstream` metadata on port mods in `index.json`, and sync the community-only `CC-BY-NC-SA-4.0` license policy on `/submit`. ([#693](https://github.com/MarrowMC/marrow/pull/693), [#697](https://github.com/MarrowMC/marrow/pull/697), [#699](https://github.com/MarrowMC/marrow/pull/699))
- Ask contributors and agents to file GitHub issues for any Marrow feedback. ([#692](https://github.com/MarrowMC/marrow/pull/692))

#### Bug fixes

- Sync `marrow.blood` `Mod` fields in the site's `marrowArchive` parser. ([#760](https://github.com/MarrowMC/marrow/pull/760))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/v0.3.8...v0.3.9

## 2026-12-25 v0.3.8

### Highlights

- **SDK v3 Grows from 414 to 567 Opcodes**: You can now build full-featured standalone content, storage, utility, and client mods on Minecraft `26.4.1` with custom flowing fluids (`TBL_FLUID`/`MFLX`), 3D bone-attached wearables, live attributes and traits, `marrow:custom_crafting` with shaped recipe-book display, `MBLX` block extras, sign `BlockBase`s, `PortBus` hopper bridges, and cross-mod service IPC (`SDK_SCHEMA_HASH = 0xEFD215AE648041DD`, keeping 69 prior additive ABI v4 hashes compatible). ([#591](https://github.com/MarrowMC/marrow/pull/591), [#595](https://github.com/MarrowMC/marrow/pull/595), [#623](https://github.com/MarrowMC/marrow/pull/623), [#624](https://github.com/MarrowMC/marrow/pull/624), [#642](https://github.com/MarrowMC/marrow/pull/642), [#656](https://github.com/MarrowMC/marrow/pull/656))
- **Declarative Brigadier Commands, Mod Catalog, and Built-In Resource Packs**: You can declare server and client Brigadier command trees (`MCMD` v1), rich `MCAT` mod metadata with `has_config_screen` and menu buttons, and toggleable `resourcepacks/<pack_id>/` overlays (`optional`, `default_enabled`, or `always_enabled`, with `only_loaded_namespaces` for zero-warning cross-mod compat packs). ([#608](https://github.com/MarrowMC/marrow/pull/608), [#614](https://github.com/MarrowMC/marrow/pull/614), [#665](https://github.com/MarrowMC/marrow/pull/665))
- **Client Particles, Biome Climate, and Composable Terrain Shaders**: Client-only mods can now spawn and filter particles without `WorldWrite` (`Gpu.spawn_client_particle`, `Gpu.set_particle_filter`), query heightmaps, blended biome climate, and block tints, read bounded client damage and block-event rings, stream GPU texture and UBO updates with `post_pass_ex`, and hook terrain shaders with opt-in quad subdivision. ([#652](https://github.com/MarrowMC/marrow/pull/652), [#659](https://github.com/MarrowMC/marrow/pull/659), [#662](https://github.com/MarrowMC/marrow/pull/662), [#666](https://github.com/MarrowMC/marrow/pull/666))
- **Up to 1,024 Mods and Native Mod Workbench**: Packs can now load up to `1,024` mod and `.clot` slots (up from `256`), and you can iterate live with `marrow dev --workbench`, the native `0xFF01` Mod Workbench screen, `Core.dev_emit`, and `GET /dev-events`. ([#594](https://github.com/MarrowMC/marrow/pull/594), [#601](https://github.com/MarrowMC/marrow/pull/601), [#609](https://github.com/MarrowMC/marrow/pull/609), [#625](https://github.com/MarrowMC/marrow/pull/625))
- **Safer Deaths, Commands, and Container Ops**: Server hooks now apply every queued command, death-drop suppression prevents duplicate drops, `SYNC_OP` ranges are guarded against collisions, and `marrow add` and `marrow update` pick compatible `.clot` layers for your installed runtime. ([#612](https://github.com/MarrowMC/marrow/pull/612), [#626](https://github.com/MarrowMC/marrow/pull/626), [#651](https://github.com/MarrowMC/marrow/pull/651))

### Breaking changes

- **Host-runtime `ABI_SCHEMA_HASH` updated**: `ABI_SCHEMA_HASH` moved from `0xDB550342981E9415` to `0x85489C13272F9C82` for the new host-frame hooks. Always pair `marrow-agent-core.jar` and the native runtime library from `v0.3.8`. `BMOD_ABI_VERSION` remains `4`, and all 69 earlier additive ABI v4 `SDK_SCHEMA_HASH` values (including `v0.3.7`) remain accepted. ([#547](https://github.com/MarrowMC/marrow/pull/547), [#548](https://github.com/MarrowMC/marrow/pull/548), [#576](https://github.com/MarrowMC/marrow/pull/576), [#608](https://github.com/MarrowMC/marrow/pull/608))

### Core & Runtime

#### Improvements

- Raise the mod and `.clot` slot cap from `256` to `1,024`. ([#601](https://github.com/MarrowMC/marrow/pull/601))
- Add domain state handles, `Assets.read_asset_range`, and stateful `on_job` background workers. ([#620](https://github.com/MarrowMC/marrow/pull/620))
- Add the native `0xFF01` Mod Workbench screen, job toasts, same-pack config scope, timeline commands, and remote xray wiring. ([#593](https://github.com/MarrowMC/marrow/pull/593), [#594](https://github.com/MarrowMC/marrow/pull/594))
- Add a steady `.AudioTick` hook for audio-driven mods. ([#582](https://github.com/MarrowMC/marrow/pull/582))
- Keep declared `client_config` keys across servers. ([#661](https://github.com/MarrowMC/marrow/pull/661))
- Scale the chunk mirror cap, pool biome and opaque planes, and collapse repeated `CHUNK_MIRROR_FULL` diagnostics. ([#634](https://github.com/MarrowMC/marrow/pull/634))
- Support `§#RRGGBB` hex color codes alongside `§x` in text styling and measurement. ([#656](https://github.com/MarrowMC/marrow/pull/656))
- Stop planning graph routes once the output buffer is full. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#575](https://github.com/MarrowMC/marrow/pull/575))

#### Bug fixes

- Apply every server command emitted during a single hook dispatch, and bound chunk-generation drain on stop. Thanks [@OneNoted](https://github.com/OneNoted) for `#626`. ([#626](https://github.com/MarrowMC/marrow/pull/626), [#630](https://github.com/MarrowMC/marrow/pull/630))
- Resolve a `SYNC_OP` ID collision (guarded by `SyncOpRegistryTest`), fix a death-drop duplication path, and snapshot the tool before break durability runs for loot drops. ([#612](https://github.com/MarrowMC/marrow/pull/612))
- Propagate `Render` and `Net` capabilities in `compute_active_caps`, and include `HOOK_LIVING_DEATH` and `HOOK_ENTITY_INTERACT` in the server domain mask and `DomainCallCtx`. ([#611](https://github.com/MarrowMC/marrow/pull/611), [#627](https://github.com/MarrowMC/marrow/pull/627))
- Skip `HOOK_CONFIG_RELOAD` on startup font uploads (including `ui.mc_jar_path`), and guard 16-seat packing. ([#615](https://github.com/MarrowMC/marrow/pull/615), [#656](https://github.com/MarrowMC/marrow/pull/656))
- Handle valid `MTAG` v1 tables in slot 10 `SECT_CONTENT_DEFS`. ([#629](https://github.com/MarrowMC/marrow/pull/629))
- Deliver agent bot actions to the game on `26.4.1`, and detect `Act.dig` completion at the target block. Thanks [@G9Pedro](https://github.com/G9Pedro) for `#633`. ([#633](https://github.com/MarrowMC/marrow/pull/633), [#643](https://github.com/MarrowMC/marrow/pull/643))
- Probe empty filtered container slots before insert, and mirror transient entity ID aliases. ([#577](https://github.com/MarrowMC/marrow/pull/577), [#578](https://github.com/MarrowMC/marrow/pull/578))
- Isolate `/transfer` `world_dir` and clean up pack-sync, workbench, and disconnect state. ([#658](https://github.com/MarrowMC/marrow/pull/658))
- Wrap client command arguments, isolate built-in modals, and snapshot dropped items on rewind. ([#650](https://github.com/MarrowMC/marrow/pull/650))
- Preserve shaped `MRC2` cell counts in mixed merges and per-cell OR-slots, and require one item per cell from the compact recipe graph. Thanks [@rielreal](https://github.com/rielreal) for `#589`. ([#589](https://github.com/MarrowMC/marrow/pull/589), [#606](https://github.com/MarrowMC/marrow/pull/606))
- Allow beta Marrow builds to accept mods targeting their release, and allow fusing mods with beta versions. Thanks [@rielreal](https://github.com/rielreal). ([#568](https://github.com/MarrowMC/marrow/pull/568), [#586](https://github.com/MarrowMC/marrow/pull/586))
- Default campfire recipes without `cookingtime` to `100` ticks, and keep imported brewing and special recipes in the folder Minecraft reads. Thanks [@rielreal](https://github.com/rielreal). ([#567](https://github.com/MarrowMC/marrow/pull/567), [#571](https://github.com/MarrowMC/marrow/pull/571))
- Place Litematica entities from the first corner of their region, and end incoming Bedrock keyframe segments at `pre`. Thanks [@rielreal](https://github.com/rielreal). ([#569](https://github.com/MarrowMC/marrow/pull/569), [#570](https://github.com/MarrowMC/marrow/pull/570))

### SDK

#### Improvements

- Add cross-mod service IPC (`Core.service_call`), stacked data resources, vanilla-item `useItem` dispatch, entity tracking, and custom `GameRule` registration. ([#591](https://github.com/MarrowMC/marrow/pull/591))
- Add `marrow:custom_crafting` (with optional shaped `pattern`/`key`/`result` display for the recipe book and recipe viewers), `match_crafting`, `MBLX` block extras, `.BlockEvent`, dispenser hooks, mining overrides, and standing, wall, and hanging sign `BlockBase`s. ([#623](https://github.com/MarrowMC/marrow/pull/623), [#656](https://github.com/MarrowMC/marrow/pull/656))
- Add `TBL_FLUID` and `MFLX` custom flowing fluids, `MarrowPlainEntity` non-living entities, `ItemEntity` hurt events, `set_block_flags`, `level_event`, `set_block_imitate`, `TOOL_CHECK_FAST_TOOL`, `PLAYER_FLAG_LEFT_HANDED`, and `.ClientBlockBreak`. ([#642](https://github.com/MarrowMC/marrow/pull/642))
- Add 3D bone-attached wearables, cosmetic armor overrides, live `AttributeInstance` reads and modifiers, wearable traits (including Fortune and Looting bonuses), `MCRT` custom advancement triggers, mount-entity menus, and `.Dispense`. ([#624](https://github.com/MarrowMC/marrow/pull/624))
- Add block-entity inspection, atomic `storage_transfer_ex`, sided redstone, `BLK_HAS_COMPARATOR`, `.PortIo`, and the `PortBus` vanilla hopper bridge. ([#595](https://github.com/MarrowMC/marrow/pull/595))
- Add `WorldWrite.open_vanilla_menu` (Ender Chest), `WorldWrite.component_set_container` (native `minecraft:container`), `MITX_FLAG_NO_REEQUIP_ANIM`, `EQUIPPABLE` and fire-immunity toggles on `item_set_default_components`, and `marrow.event_is_plain_item_use`. ([#656](https://github.com/MarrowMC/marrow/pull/656))
- Add `HOOK_LIVING_DEATH`, `HOOK_ENTITY_INTERACT`, `HOOK_ENTITY_SPAWN`, `entity_type_categories`, `MENB` thrown items, `ATTACK_KNOCKBACK`, `fluid_tint`, `jigsaw_pool_add`, entity inspection, particles, `BlockSoundSet`, and `ItemEntity` ops. ([#547](https://github.com/MarrowMC/marrow/pull/547), [#576](https://github.com/MarrowMC/marrow/pull/576))
- Add `WorldRead.death_event_text`, `world_border`, SNBT spawn and component ops, item cooldowns, runtime item overrides, block shape overrides, and active/spawn-protection/End-platform block guards. ([#628](https://github.com/MarrowMC/marrow/pull/628))
- Add vanilla `HOOK_BLOCK_PLACE`, `block_state_prop`, `beehive_info`, mob navigation, and anger and bee ops. ([#618](https://github.com/MarrowMC/marrow/pull/618))
- Add `MCAT` mod catalog metadata, `HOOK_SCREEN_LIFECYCLE`, vanilla menu buttons, safe host actions, and declarative server and client Brigadier commands (`MCMD` v1). ([#608](https://github.com/MarrowMC/marrow/pull/608), [#614](https://github.com/MarrowMC/marrow/pull/614))
- Add F3 debug-screen integration (`DEBUG_SCREEN_ENTRY`, telemetry, target, `HOOK_DEBUG_KEY`), extended container menu metadata, creative ordering, server menu ops, and `HUD_PHASE_CONTAINER_WIDGETS`. ([#548](https://github.com/MarrowMC/marrow/pull/548), [#622](https://github.com/MarrowMC/marrow/pull/622))
- Add `WorldRead.heightmap_y`, `biome_climate_at`, `block_tint_at`, `entity_visual_meta`, `item_attribute_modifier`, `client_damage_events`, `client_block_events`, entity and block-fact flags, pause flags, and read-only `CLIENT_OPT_PARTICLES`, `CLIENT_OPT_BIOME_BLEND_RADIUS`, and `CLIENT_OPT_HIDE_LIGHTNING_FLASHES`. ([#656](https://github.com/MarrowMC/marrow/pull/656), [#666](https://github.com/MarrowMC/marrow/pull/666), [#667](https://github.com/MarrowMC/marrow/pull/667))
- Add `Tab` focus and `Enter`/`Space` activation for UI buttons, options, and slots. ([#655](https://github.com/MarrowMC/marrow/pull/655))
- Add `only`, `never`, and `drops` block-tag filters to `Act.dig`, `Core.dev_emit` with `GET /dev-events` (`stream=1` NDJSON), and `local_msg` on `POST /act`. ([#617](https://github.com/MarrowMC/marrow/pull/617), [#625](https://github.com/MarrowMC/marrow/pull/625), [#644](https://github.com/MarrowMC/marrow/pull/644))
- Add `BlockExtras.desc_key` for custom block description keys. ([#664](https://github.com/MarrowMC/marrow/pull/664))

#### Bug fixes

- Make `SimHost` ignore action keys and view turns while a screen is open. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#579](https://github.com/MarrowMC/marrow/pull/579))
- Render accented, Greek, and Cyrillic letters in mod UIs instead of question marks, keep obfuscated text at its measured width, and share flex grow and shrink space from the flex basis. Thanks [@rielreal](https://github.com/rielreal). ([#565](https://github.com/MarrowMC/marrow/pull/565), [#587](https://github.com/MarrowMC/marrow/pull/587), [#603](https://github.com/MarrowMC/marrow/pull/603))

### Host

#### Improvements

- Register built-in mod `resourcepacks/<pack_id>/` entries in `PackRepository` with `optional`, `default_enabled`, and `always_enabled` activation, `only_loaded_namespaces` filtering, persisted opt-out in `.marrow/seen-resourcepacks.txt`, and `Ui.sprite` cache invalidation on reload. ([#665](https://github.com/MarrowMC/marrow/pull/665))
- Invalidate cached client data resources on `F3+T` resource-pack reload and disconnect, and make `/time set` idempotent on `26.4.1`. ([#656](https://github.com/MarrowMC/marrow/pull/656))

#### Bug fixes

- Register standing, wall, and hanging sign items consistently on boot and hot-join, serve aliased sign GUI `.png` textures in `VirtualPackV2`, sync default sign text colors before opening `SignEditScreen`, and preserve `26.1+` object-form model textures (`force_translucent`). ([#660](https://github.com/MarrowMC/marrow/pull/660))
- Remap stacked worldgen layers and fix E2E host edge cases. ([#635](https://github.com/MarrowMC/marrow/pull/635))
- Keep riders seated in the mod-assigned seat on every client, deliver entity right-clicks once without disturbing the held item, and suppress off-hand entity interact with `PASS` before the hook-mask check. Thanks [@rielreal](https://github.com/rielreal) for `#583` and `#604`. ([#583](https://github.com/MarrowMC/marrow/pull/583), [#604](https://github.com/MarrowMC/marrow/pull/604), [#605](https://github.com/MarrowMC/marrow/pull/605))
- Preserve flags, durability bars, and hooks on door and double-high items. Thanks [@rielreal](https://github.com/rielreal). ([#584](https://github.com/MarrowMC/marrow/pull/584))
- Evict force-loaded chunks last from a full chunk mirror, and stop block events in two dimensions from canceling each other. Thanks [@rielreal](https://github.com/rielreal). ([#572](https://github.com/MarrowMC/marrow/pull/572), [#585](https://github.com/MarrowMC/marrow/pull/585))

### Renderer

#### Improvements

- Add client-only `Gpu.spawn_client_particle`, `Gpu.set_particle_filter`, `Gpu.poll_intercepted_particles`, `Gpu.particles_draw_textured`, `TBL_PARTICLE` render flags, and `minecraft:particle_type` registry lookup. ([#666](https://github.com/MarrowMC/marrow/pull/666))
- Add streaming GPU texture and UBO updates, `post_pass_ex`, and GPU resource sharing. ([#652](https://github.com/MarrowMC/marrow/pull/652))
- Add composable terrain shader hooks, terrain-pass bindings, opt-in sprite-aware terrain quad subdivision, and per-face material metadata in `packedData2.z`. ([#646](https://github.com/MarrowMC/marrow/pull/646), [#659](https://github.com/MarrowMC/marrow/pull/659), [#662](https://github.com/MarrowMC/marrow/pull/662))
- Add `Gpu.world_text_draw_outlined` and `POSE_PART_ROOT`. ([#613](https://github.com/MarrowMC/marrow/pull/613))

#### Bug fixes

- Keep lights without options working when the options shader is absent. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#574](https://github.com/MarrowMC/marrow/pull/574))

### CLI & Installers

#### Improvements

- Pack, sandbox-check, fuse, and merge built-in `resourcepacks/<pack_id>/` directories (skipping them during Blood compile staging), and add `"Missing block model:"` to E2E `--strict-logs`. ([#665](https://github.com/MarrowMC/marrow/pull/665))
- Add `marrow dev --workbench`, auto-load, and the `grapple` example mod, plus `local_msg` in `marrow drive` and `mod`/`all` filters on `mc_logs` in `marrow mcp`. ([#609](https://github.com/MarrowMC/marrow/pull/609), [#610](https://github.com/MarrowMC/marrow/pull/610), [#617](https://github.com/MarrowMC/marrow/pull/617))
- Reject unknown E2E step keys, add `hover_node`, preserve `mc-driver` crash diagnostics (`-XX:ErrorFile` and `stdout.log`), and rework the Marrow logo generator. ([#599](https://github.com/MarrowMC/marrow/pull/599), [#622](https://github.com/MarrowMC/marrow/pull/622), [#653](https://github.com/MarrowMC/marrow/pull/653))

#### Bug fixes

- Pick compatible `.clot` layers in `marrow add` and `marrow update`. ([#651](https://github.com/MarrowMC/marrow/pull/651))
- Merge colliding `lang/*.json` files during fuse, and skip spurious missing-`MCNT` warnings on `villager_trade` tags. ([#660](https://github.com/MarrowMC/marrow/pull/660), [#664](https://github.com/MarrowMC/marrow/pull/664))
- Fail `marrow install` when the agent JAR is missing. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#580](https://github.com/MarrowMC/marrow/pull/580))
- Print JSON errors for invalid flags with `--json` in six more commands, make `gen-pack` and `gen-200-mods` emit mods that fuse (with `>=0.1.0` dep req), and keep PNG textures that contain trailing bytes after `IEND`. Thanks [@rielreal](https://github.com/rielreal) for `#566`, `#588`, and `#590`. ([#566](https://github.com/MarrowMC/marrow/pull/566), [#588](https://github.com/MarrowMC/marrow/pull/588), [#590](https://github.com/MarrowMC/marrow/pull/590), [#607](https://github.com/MarrowMC/marrow/pull/607))

### Site & Docs

#### Improvements

- Clarify upstream-import versus registry licenses and validate SPDX identifiers on `/submit`. ([#621](https://github.com/MarrowMC/marrow/pull/621))
- Add playtest E2E scenarios `06` to `09` with `26.4.1` goldens and docs, and link the ecosystem and repository boundaries guide. ([#619](https://github.com/MarrowMC/marrow/pull/619), [#636](https://github.com/MarrowMC/marrow/pull/636))

#### Bug fixes

- Preserve shaders and unknown mods in shared pack links, and auto-reload once on stale lazy chunks after a deploy. ([#600](https://github.com/MarrowMC/marrow/pull/600), [#616](https://github.com/MarrowMC/marrow/pull/616))

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/v0.3.7...v0.3.8

## 2026-12-25 v0.3.7

### Highlights

- **Complete 11/11 Distant-Terrain SDK**: You can now build standalone distant-terrain and LOD mods up to `32,768` blocks out on Minecraft `26.4.1` with all 11 primitives of [#358](https://github.com/MarrowMC/marrow/issues/358) in place. This adds the persistent `Gpu.lod_*` renderer and `Gpu.memory_info`, far-clip, fog, cloud, and zero-lag seam-mask controls, `MCS1` bulk chunk snapshots, block appearance and biome tints, async saved-chunk reads and terrain previews, `terrain_preview` providers, the `Core.job_*` background worker pool, the async per-world `marrow.Cache` service, `WorldRead.world_identity`, and paced bulk `Net`. ([#381](https://github.com/MarrowMC/marrow/pull/381), [#383](https://github.com/MarrowMC/marrow/pull/383), [#384](https://github.com/MarrowMC/marrow/pull/384), [#385](https://github.com/MarrowMC/marrow/pull/385), [#387](https://github.com/MarrowMC/marrow/pull/387), [#388](https://github.com/MarrowMC/marrow/pull/388), [#392](https://github.com/MarrowMC/marrow/pull/392), [#397](https://github.com/MarrowMC/marrow/pull/397), [#407](https://github.com/MarrowMC/marrow/pull/407), [#446](https://github.com/MarrowMC/marrow/pull/446))
- **SDK v3 Expands to 17 Services, 414 Opcodes, and Extended Hooks**: Typed player commands now trigger `on_command_exec` with `CommandEvent.perm_level`, and you can now subscribe to `BMOD_OP_EXT_HOOK` lifecycle hooks (`on_player_death`, `on_player_respawn`, `on_entity_event`), `HOOK_XP_ORB`, `HOOK_BLOCK_ATTACK`, `on_client_command`, `.ScreenMouse`, and `HOOK_HUD_PHASE`. New APIs also cover `Gpu.entity_pose_offset`, `WorldRead.entity_target`, worn entity items, `Ui` player tab list reads, static `MTTP` and dynamic `Ui` item tooltips, `Act.noise`, all `138/138` `BlockSound` presets, `MCP1` item components, player vitals and Ender Chest reads, loot/crop/placement/tag-string ops, and optional lossy UDP on `Net`, while keeping existing ABI v4 `.clot` binaries compatible via `SDK1` (`SDK_SCHEMA_HASH = 0x0FDF12AB58B9DC26`, 49 compatible prior hashes). ([#337](https://github.com/MarrowMC/marrow/pull/337), [#339](https://github.com/MarrowMC/marrow/pull/339), [#420](https://github.com/MarrowMC/marrow/pull/420), [#447](https://github.com/MarrowMC/marrow/pull/447), [#465](https://github.com/MarrowMC/marrow/pull/465), [#471](https://github.com/MarrowMC/marrow/pull/471), [#473](https://github.com/MarrowMC/marrow/pull/473), [#495](https://github.com/MarrowMC/marrow/pull/495), [#498](https://github.com/MarrowMC/marrow/pull/498), [#499](https://github.com/MarrowMC/marrow/pull/499), [#501](https://github.com/MarrowMC/marrow/pull/501), [#509](https://github.com/MarrowMC/marrow/pull/509), [#510](https://github.com/MarrowMC/marrow/pull/510), [#524](https://github.com/MarrowMC/marrow/pull/524), [#531](https://github.com/MarrowMC/marrow/pull/531), [#539](https://github.com/MarrowMC/marrow/pull/539), [#540](https://github.com/MarrowMC/marrow/pull/540), [#543](https://github.com/MarrowMC/marrow/pull/543), [#496](https://github.com/MarrowMC/marrow/pull/496), [#532](https://github.com/MarrowMC/marrow/pull/532), [#544](https://github.com/MarrowMC/marrow/pull/544), [#546](https://github.com/MarrowMC/marrow/pull/546))
- **Zero-Install Server Pack Sync, Hot-Swap, 1,024 Players, and Factory X-Ray**: You can now join a modded `26.4.1` server through a native consent screen that syncs registry-attested mods, verified data-only `.clot` packs, and server config overlays in memory without restarting, then restores your local pack on disconnect. Servers also mirror up to `1,024` simultaneous players with `PLAYER_MIRROR_FULL` overflow warnings, and you can press `F8` to toggle the live `PortBus` Factory X-Ray overlay. ([#422](https://github.com/MarrowMC/marrow/pull/422), [#424](https://github.com/MarrowMC/marrow/pull/424), [#434](https://github.com/MarrowMC/marrow/pull/434), [#436](https://github.com/MarrowMC/marrow/pull/436), [#506](https://github.com/MarrowMC/marrow/pull/506), [#513](https://github.com/MarrowMC/marrow/pull/513))
- **Faster Dispatch, Mounting, Asset Reads, and Dev Reloads**: Singleplayer rendering no longer stalls behind slow server hooks thanks to split client/server domain locks (`51.298 ms` to `0.075 ms` p50 `FRAME_BEGIN + HUD_2D` during a 50 ms server hook), and `VirtualPackV2` now mounts native-verified `.clot` spans zero-copy (`295.71 ms` to `19.30 ms` median and `17.0 MiB` to `672 B` retained heap on a 16 MiB `.clot`). Plain-memory reads drop from `253 ns` to `11 ns` (8 B, 1 mapped file), `Assets.read_asset` drops from 4 copies to 2 (`3.21 ms` to `1.02 ms` at 1 MiB), hook dispatch uses a 64-slot CSR subscriber table, `marrow dev` switches to native OS file-watch events (`105.013 ms` to `39.690 ms` p50, `0` idle scans/s), and `marrow fuse` caches compiled mods across asset-only edits. ([#332](https://github.com/MarrowMC/marrow/pull/332), [#428](https://github.com/MarrowMC/marrow/pull/428), [#443](https://github.com/MarrowMC/marrow/pull/443), [#444](https://github.com/MarrowMC/marrow/pull/444), [#485](https://github.com/MarrowMC/marrow/pull/485), [#514](https://github.com/MarrowMC/marrow/pull/514), [#521](https://github.com/MarrowMC/marrow/pull/521))
- **Bloodstream Water/Glass Fixes, 3D Rendering, `marrow fuzz`, and Live Registry Feed**: Still water behind glass now stays clear with glass visible in Bloodstream, and a minimal `water_depth.frag` stops the NVIDIA `nvgpucomp64.dll` crash on `bs:water_depth`. You also get per-slot camera/FOV controls, in-world 3D items and text, `Ui.entity` previews, the `marrow fuzz` conservation fuzzer for catching item dupes and voids without launching Minecraft, and a live `/registry/v1/*` feed on `marrowmc.com` backed by `feed/v1`. ([#423](https://github.com/MarrowMC/marrow/pull/423), [#427](https://github.com/MarrowMC/marrow/pull/427), [#438](https://github.com/MarrowMC/marrow/pull/438), [#441](https://github.com/MarrowMC/marrow/pull/441), [#484](https://github.com/MarrowMC/marrow/pull/484), [#487](https://github.com/MarrowMC/marrow/pull/487))

### Core & Runtime

#### Improvements

- Split client/render and server/worldgen dispatch onto independent domain locks with zero-allocation `DomainCallCtx` swapping and a shared read lock for chunk-ingest drains, cutting `FRAME_BEGIN + HUD_2D` p50 from `51.298 ms` to `0.075 ms` during a 50 ms `HOOK_SERVER_TICK` on compiled `marrow.dll`. ([#521](https://github.com/MarrowMC/marrow/pull/521))
- Optimize the hook dispatch hot path with a compact per-hook CSR subscriber table (widened to 64 hook slots in `#543`), steady-state lock-free loader calls, and slice-only `HostFrame` copies, plus `marrow bench --runtime` and `--dispatch-iters` for `dispatch_200_mods_ns` (`195,700 ns` to `186,400 ns` p50 for 200 mods on `HOOK_SERVER_TICK`; `56,084 ns` to `50,543 ns` p50 for 50 mods on `HOOK_ENTITY_CULL`). ([#443](https://github.com/MarrowMC/marrow/pull/443), [#543](https://github.com/MarrowMC/marrow/pull/543))
- Read plain memory in `msys_mem_copy` without taking the mapped-file table lock or scanning 256 slots, cutting 8 B reads with 1 mapped file from `253 ns` to `11 ns` median. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#485](https://github.com/MarrowMC/marrow/pull/485))
- Copy mod assets twice instead of four times in `Assets.read_asset` using `msys_mmap_copy_to` and `std.slice.copy_bytes`, cutting warm live-game median reads from `0.126 ms` to `0.025 ms` (64 KiB), `3.21 ms` to `1.02 ms` (1 MiB), and `51.0 ms` to `17.85 ms` (16 MiB - 12 B). Thanks [@G9Pedro](https://github.com/G9Pedro). ([#514](https://github.com/MarrowMC/marrow/pull/514))
- Allocate the entity mirror drain buffer once at the exact record size instead of growing byte by byte (1 allocation instead of 13 for a 400-entity, 54,416 B record). Thanks [@G9Pedro](https://github.com/G9Pedro). ([#518](https://github.com/MarrowMC/marrow/pull/518))
- Report active `Audio`, `Mic`, and `MenuWrite` capability bits so the client skips audio ring publishing, microphone polling, and container-slot mirroring when no enabled mod uses them. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#527](https://github.com/MarrowMC/marrow/pull/527))
- Expand `MarrowServiceVtable` from `192 B` to `200 B` (append-only ABI v4) for `SVC_CACHE`, updating `SDK_SCHEMA_HASH` to `0x0FDF12AB58B9DC26` (17 services, 414 ops, 49 compatible prior ABI v4 hashes including `v0.3.6` `0xA4A286F2EE2BEE32`) and `ABI_SCHEMA_HASH` to `0xDB550342981E9415` (`HOOK_ACTIVE_COUNT = 51`, `EXT_HOOK_COUNT = 3`). ([#397](https://github.com/MarrowMC/marrow/pull/397), [#501](https://github.com/MarrowMC/marrow/pull/501), [#509](https://github.com/MarrowMC/marrow/pull/509), [#532](https://github.com/MarrowMC/marrow/pull/532), [#539](https://github.com/MarrowMC/marrow/pull/539), [#543](https://github.com/MarrowMC/marrow/pull/543))
- Add the unified `.clot` hot-swap engine and non-destructive server config overlay via `marrow.ctl.*` and query opcodes `22..24`, plus the runtime control router, built-in screen spine, and `cdylib` TLS/FLS budget tracking with a standalone C11 runtime loader shim. ([#393](https://github.com/MarrowMC/marrow/pull/393), [#399](https://github.com/MarrowMC/marrow/pull/399), [#434](https://github.com/MarrowMC/marrow/pull/434))
- Add `SimCmdSink`, time-sliced fast-forward (up to `576,000` ticks / 8 hours), non-mutating forecast, and in-memory snapshot timeline rewind in `runtime`, paired with the timeline sidecar, native `0xFF02` singleplayer catch-up screen, and `marrow bench --sim`. ([#433](https://github.com/MarrowMC/marrow/pull/433), [#538](https://github.com/MarrowMC/marrow/pull/538))
- Add the live `PortBus` Factory X-Ray (`F8` toggle, `Shift+F8` to cycle domains) with a two-pass through-wall 3D `MRHI` overlay, sharp HUD inspect plate, port iterators, and op-gated 4 Hz `marrow:xray` (`MXR1`) sync. ([#396](https://github.com/MarrowMC/marrow/pull/396), [#436](https://github.com/MarrowMC/marrow/pull/436))
- Add opt-in native-memory entity collision (`-Dmarrow.moves=true`, off by default) for `Entity.collide` and harden its bounds and edge cases (`491,033` matching moves, `0` mismatches in the PR's 800-mob test). Thanks [@CarsonJF](https://github.com/CarsonJF) for `#346`. ([#346](https://github.com/MarrowMC/marrow/pull/346), [#347](https://github.com/MarrowMC/marrow/pull/347))
- Grow the `UiContext.char_queue` per-frame buffer from `16` to `256` Unicode codepoints so fast typing and pasted item IDs are no longer truncated. ([#530](https://github.com/MarrowMC/marrow/pull/530))

#### Bug fixes

- Grow the player mirror cap from `256` to `1,024` simultaneous players (starting at `64` slots and growing on demand) and emit edge-triggered `PLAYER_MIRROR_FULL` warnings on overflow, new peaks, and recovery. ([#506](https://github.com/MarrowMC/marrow/pull/506))
- Release and evict unreferenced item `meta_id` entries (with drain-safe grace) so long-running servers no longer stall at `65,536` distinct items or `16 MiB`. ([#519](https://github.com/MarrowMC/marrow/pull/519))
- Preserve recipe slot alternatives (OR-slots) across compact `MRC2`, signed `MRCP`, mixed pack merges, recipe lookups, and `AutocraftSolver`. ([#523](https://github.com/MarrowMC/marrow/pull/523))
- Harden vanilla container storage transfers against unresolved IDs, 28-bit key collisions, and full command rings, reject malformed `SECT_BIN_TABLES` directories and duplicate FourCC tags, clear stale derived state on full pack swaps, and fix `ember:forge` conservation. ([#500](https://github.com/MarrowMC/marrow/pull/500))
- Fix three core isolation bugs in container clicking, virtual menu slot publishing, and world-load cleanup, and isolate `marrow fuzz` episodes symmetrically across multi-mod `--clot` mount orders. ([#528](https://github.com/MarrowMC/marrow/pull/528))
- Isolate `current_xp_orb_event` inside `DomainCallCtx` and return `.None` from `WorldRead.xp_orb_event` on live client hooks, plus add a 64-slot CSR high-hook test and fix `SenseLog` eviction and `UiContext.char_count` test bounds. ([#536](https://github.com/MarrowMC/marrow/pull/536))
- Pack already-staged Minecraft bitmap font sheets (`ascii.png`, `nonlatin_european.png`) before enabling the Unicode atlas so mods shipping `assets/minecraft/font/default.json` no longer blank out text. ([#505](https://github.com/MarrowMC/marrow/pull/505))
- Forward `Core.log` and host warnings to the game log, buffer pre-bootstrap logs, filter `log.level` before rate limiting, and log Blood-side `.zip` shaderpack errors to `stderr`. ([#345](https://github.com/MarrowMC/marrow/pull/345), [#373](https://github.com/MarrowMC/marrow/pull/373), [#442](https://github.com/MarrowMC/marrow/pull/442))
- Queue nothing when a `Net` send returns `false`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#335](https://github.com/MarrowMC/marrow/pull/335))
- Do not persist a Bloodstream Look that was set for a single launch. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#353](https://github.com/MarrowMC/marrow/pull/353))
- Stop reloading every mod's config when a world probe changes. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#467](https://github.com/MarrowMC/marrow/pull/467))
- Allow a full `marrow.Cache` store to replace a key it already holds. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#469](https://github.com/MarrowMC/marrow/pull/469))
- Fail closed in `Gpu.terrain_region_submit` when inactive. ([#374](https://github.com/MarrowMC/marrow/pull/374))
- Guard occupied-slot double-clicks, center text fields, add the storage conservation engine, and honor text-measure flags, borderless text edits, and chat-screen opening. ([#394](https://github.com/MarrowMC/marrow/pull/394), [#414](https://github.com/MarrowMC/marrow/pull/414))
- Bound `custom_data` SNBT nesting depth and UTF-8 byte length across `mc264`, `host`, and `world_mirror`. ([#437](https://github.com/MarrowMC/marrow/pull/437))

### SDK

#### Improvements

- Add `CommandEvent.perm_level` (`0..=4`) and run `on_command_exec` for commands typed by players in chat (not only console, command blocks, and `marrow drive cmd`). Thanks [@OneNoted](https://github.com/OneNoted). ([#337](https://github.com/MarrowMC/marrow/pull/337))
- Add the client-only `on_client_command` hook (`.ClientCommand`) for intercepting client-side slash commands. ([#339](https://github.com/MarrowMC/marrow/pull/339))
- Add the additive `BMOD_OP_EXT_HOOK` (`10`) channel with server-only `.PlayerDeath` (`on_player_death`), `.PlayerRespawn` (`on_player_respawn`), and `.EntityEvent` (`on_entity_event` for `MarrowEntity` hit/cancel/damage rewrite, death, removal, and load) without consuming canonical `HOOK_*` bits. ([#509](https://github.com/MarrowMC/marrow/pull/509), [#539](https://github.com/MarrowMC/marrow/pull/539))
- Add `HOOK_XP_ORB` (bit `48`, with `BMOD_DISPATCH_INDEX_TAG` for per-slot fused hooks `>= 48`), `WorldRead.xp_orb_event`, `xp_orb_get`, `entity_data_get`, and `WorldWrite.xp_orb_set`, `player_take_entity`, `player_set_xp_delay`, `player_absorb_xp_batch` (overflow-safe Mending repair), `entity_data_set` (mod-scoped persistent bytes), `player_add_xp_levels`, and `spawn_xp_orb`. ([#501](https://github.com/MarrowMC/marrow/pull/501))
- Add `HOOK_BLOCK_ATTACK` (bit `49`), `Core.event_hit`, `WorldRead.block_plant_info`, `block_meta`, `block_class_name`, `item_to_block`, `block_to_item`, `block_tool_check`, `break_progress`, `block_placement_state`, `WorldWrite.drop_block_loot`, `place_block_as`, `loot_info`, `loot_stacks`, `loot_edit`, and `Data.tag_ids`, `tag_name`, and `entry_tags` (`MTAG` UTF-8 strings). ([#543](https://github.com/MarrowMC/marrow/pull/543))
- Add the complete 11/11 distant-terrain SDK ([#358](https://github.com/MarrowMC/marrow/issues/358)): `WorldRead.world_identity` ([#381](https://github.com/MarrowMC/marrow/pull/381)), `Gpu.lod_upsert`/`lod_remove`/`lod_set_visible`/`lod_clear` and `Gpu.memory_info` ([#383](https://github.com/MarrowMC/marrow/pull/383)), paced cancellable bulk `Net` (`bulk_subscribe`, `peer_has_channel`, `bulk_send_player`, `bulk_send_server`, `bulk_cancel`, `bulk_poll`, `bulk_take`, `link_stats`, `bulk_policy`, `share_allowed`) ([#384](https://github.com/MarrowMC/marrow/pull/384)), `Core.job_submit`/`job_cancel`/`job_poll`/`job_take`/`job_stats` with `has_jobs: true` ([#385](https://github.com/MarrowMC/marrow/pull/385)), `WorldRead.appearance_epoch`/`block_appearance`/`biome_tints` ([#387](https://github.com/MarrowMC/marrow/pull/387)), `WorldRead.chunk_snapshot`/`chunk_events`/`loaded_chunks` (`MCS1` v1) ([#388](https://github.com/MarrowMC/marrow/pull/388)), `Gpu.set_far_plane`/`atmosphere_info`/`set_fog_override`/`set_cloud_range`/`rendered_sections` ([#392](https://github.com/MarrowMC/marrow/pull/392)), the common async per-world `marrow.Cache` service (`.Cache`, `get`/`put`/`delete`/`poll`/`take`/`stats`/`clear`/`flush`) ([#397](https://github.com/MarrowMC/marrow/pull/397)), server-only async saved-chunk reads and `MTS1`/`MCS1` terrain previews (`saved_regions_req`, `saved_region_mask_req`, `saved_chunk_req`, `world_query_*`, `terrain_sample_req`) ([#407](https://github.com/MarrowMC/marrow/pull/407)), and `terrain_preview: true` worldgen providers (`Core.terrain_preview_config`, `WorldRead.terrain_preview_info`) ([#446](https://github.com/MarrowMC/marrow/pull/446)).
- Add optional, encrypted, default-off (`marrow.net.udp.port=0`) lossy UDP messaging on `Net` (`send_lossy_server`, `send_lossy_player`, `recv_lossy`, `lossy_transport`) with automatic bounded drop-oldest TCP fallback when UDP is disabled or unreachable. ([#531](https://github.com/MarrowMC/marrow/pull/531))
- Add `WorldRead.entity_uuid`, `entity_custom_name`, `entity_item`, and `entity_item_details`, and extend `entity_item` and `entity_item_details` to read worn armor, head, animal body armor, and saddle slots. Thanks [@rielreal](https://github.com/rielreal) for `#540`. ([#334](https://github.com/MarrowMC/marrow/pull/334), [#540](https://github.com/MarrowMC/marrow/pull/540))
- Add server-only `WorldRead.entity_target(entity)` returning the active mob or `Brain` attack target (or `ai.ENTITY_NULL`), denied on live client hooks. ([#498](https://github.com/MarrowMC/marrow/pull/498))
- Add `Act.noise` so server mods can emit sounds that attract monsters, startle animals, and trigger sculk sensors and wardens. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#447](https://github.com/MarrowMC/marrow/pull/447))
- Add `ITEM_FLAG_GLINT` on `ItemDetails.flags` and `ITEM_TEXT_CUSTOM_DATA` SNBT reads on `player_item_text` and `menu_item_text`. Thanks [@Poligoning](https://github.com/Poligoning). ([#403](https://github.com/MarrowMC/marrow/pull/403), [#417](https://github.com/MarrowMC/marrow/pull/417))
- Add `MCP1` item data component read/export/merge ops, extended `ItemDetails` flags, `MITX` item extras, `MITD` custom 13 px item fill bars, dynamic glints, multi-tab anchored creative placements, `ITEM_NO_ANVIL`, `BLK_AIR`, and exact XP math. ([#473](https://github.com/MarrowMC/marrow/pull/473), [#530](https://github.com/MarrowMC/marrow/pull/530))
- Add additive `BlockSound` presets covering all `138/138` vanilla Minecraft `26.4.1` `BlockSoundSets` for mod blocks while keeping `BlockSound.Stone` (`0`) compatible with older `.clot` packs. ([#495](https://github.com/MarrowMC/marrow/pull/495))
- Add player vitals (hunger, exhaustion, health, fire, effects), per-dimension `GameRules`, `player_perm_level`, exact eye height, `canEat`, `mayInteract`, synchronous `hurtAndBreak` tool wear, arm swing, custom stats, private system/actionbar messages, advancement grants, and server-side Ender Chest reads. ([#465](https://github.com/MarrowMC/marrow/pull/465))
- Add container screen introspection, `.ScreenMouse` (`HOOK_SCREEN_MOUSE`) event interception/cancellation, quick-craft drag cancel, multi-step slot clicks, and bundle item selection past the 12-item tooltip cap. ([#420](https://github.com/MarrowMC/marrow/pull/420))
- Add `HOOK_HUD_PHASE` strata drawing, `Ui.hud_bars`, `Ui.set_hud_suppress`, `Ui.set_hud_inset`, `Ui.sprite_ex` (90-degree rotation and flip), `Ui.play_client_sound`, and `Ui.add_client_message`. ([#499](https://github.com/MarrowMC/marrow/pull/499))
- Add client-only player tab list reads (`Ui.player_tab_entry`, `Ui.player_tab_text`) matching vanilla `PlayerTabOverlay` order, names, ping, UUID, header, and footer. Thanks [@Poligoning](https://github.com/Poligoning). ([#471](https://github.com/MarrowMC/marrow/pull/471))
- Add static `MTTP` item tooltip translation keys and dynamic client-side `Ui.hovered_tooltip` and `Ui.add_tooltip_line` without mutating `minecraft:lore`, plus `HOOK_ITEM_TOOLTIP` (bit `50`), dynamic Marrow item display names, and server-side bundle-style slot stacking. ([#524](https://github.com/MarrowMC/marrow/pull/524), [#532](https://github.com/MarrowMC/marrow/pull/532))
- Add keybind catalog queries, rebinding, reset, and persistence for vanilla and Marrow `TBL_KEYBIND` entries, raw SDL3 scancode and mouse button `0..31` capture (including `Escape` inside `MarrowScreen`), and autocomplete-friendly `Ui.text_edit` caret control and inline syntax-highlight spans, plus E2E agent mouse buttons `3..7`. ([#496](https://github.com/MarrowMC/marrow/pull/496))
- Let vanilla hoppers, droppers, and comparators interact with mod-owned `MarrowBlock`s (including waterlogged blocks) via `WorldWrite.comparator_set`, `container_publish_slot`, `container_unpublish`, and `container_drain_deltas`. ([#546](https://github.com/MarrowMC/marrow/pull/546))
- Add dynamic block mimic, per-slot framed-block retexturing with live biome tinting and optional translucency baked into `SectionCompiler` chunk meshes, and the `marrow:retextured` item model for inventories, hotbars, and held items. ([#544](https://github.com/MarrowMC/marrow/pull/544))
- Add client-only per-frame additive `Gpu.entity_pose_offset` for rotating and offsetting head, body, arm, and leg model parts on top of vanilla animations. ([#510](https://github.com/MarrowMC/marrow/pull/510))
- Add `Gpu.camera_state`, `set_smooth_camera_override`, `set_hand_hidden`, `set_block_outline_hidden`, per-slot `Gpu.set_fov` composition, `BEAM_NO_DEPTH`, `MESH_FLAG_WORLD_LIT`, `Gpu.world_item_draw`, `Gpu.world_text_draw`, and `Ui.entity` 3D model previews. ([#441](https://github.com/MarrowMC/marrow/pull/441), [#487](https://github.com/MarrowMC/marrow/pull/487))
- Add calm, soft, contact, joined, and tapered `Gpu.light_draw` flags in `Light.flags` bits `10..23`. ([#415](https://github.com/MarrowMC/marrow/pull/415))
- Add shape-aware `WorldRead.raycast` and `WorldRead.raycast_shapes`, `WorldRead.block_acks`, and client screen text input for signs, books, and anvils (`sign_editor`, `sign_set_line`, `sign_done`, `book_editor`, `book_set_page`, `book_done`, `menu_rename`). ([#340](https://github.com/MarrowMC/marrow/pull/340), [#349](https://github.com/MarrowMC/marrow/pull/349), [#370](https://github.com/MarrowMC/marrow/pull/370))
- Add `player_entity` and `entity_player_id` helpers, `stack_is` and `stack_has_tag` (plus corrected `StackHandle.key` docs), and `SimHost` `sim_set_entity_flags` and `sim_add_entity`. ([#479](https://github.com/MarrowMC/marrow/pull/479), [#488](https://github.com/MarrowMC/marrow/pull/488), [#491](https://github.com/MarrowMC/marrow/pull/491))

#### Bug fixes

- Return a stack's real `meta_id` in `aux_val` from `WorldRead.port_slot_get` in `SimHost` instead of `0`, matching the live game. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#550](https://github.com/MarrowMC/marrow/pull/550))
- Refuse `Net.send_server` payloads larger than `32,751` bytes in `SimHost` to match the live `26.4.1` `32,767`-byte packet limit minus the 16-byte envelope. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#526](https://github.com/MarrowMC/marrow/pull/526))
- Pre-reserve `SimHost` camera override lists in `SimState.new` so a mod's first `Gpu.set_fov` or smooth-camera call does not allocate inside `@budget(max_heap_allocs: 0)` frames. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#529](https://github.com/MarrowMC/marrow/pull/529))
- Allow Minecraft `26.4.1` mods to depend on the `vanilla` and `studio` kits. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#429](https://github.com/MarrowMC/marrow/pull/429))

### Host

#### Improvements

- Add zero-install server pack sync (`MPS1`), a native consent and progress screen during the `26.4.1` configuration phase, and server config overlay sync (`MCS1`), restoring the player's local pack on disconnect. ([#513](https://github.com/MarrowMC/marrow/pull/513))
- Add the zero-reflection `26.4.1` registry hot-swap engine (full-rebuild for pack switching and fail-closed append-only for live singleplayer) plus hardened pack loading, C2S payload bounds, and sync wire codecs. ([#400](https://github.com/MarrowMC/marrow/pull/400), [#424](https://github.com/MarrowMC/marrow/pull/424))
- Mount native-verified, `mmap`'d `.clot` `SECT_ASSET_VFS`, `SECT_DATA_ARENA`, and `SECT_CONTENT_DEFS` spans zero-copy in `VirtualPackV2`, cutting 16 MiB `mountClots` median from `295.71 ms` to `19.30 ms` (`15.3x`), allocated heap from `186.9 MiB` to `5.3 KiB`, and retained heap from `17.0 MiB` to `672 B`. ([#444](https://github.com/MarrowMC/marrow/pull/444))
- Add additive jigsaw pool and processor-list injection, structure piece caps, and a structure `.nbt` allowlist, and accept vanilla `26.4.1` worldgen and datapack registries in `VirtualPackV2`. ([#421](https://github.com/MarrowMC/marrow/pull/421), [#426](https://github.com/MarrowMC/marrow/pull/426))

#### Bug fixes

- Skip same-thread re-entrant event dispatch in `HostCoreRuntime` before acquiring `eventContextLock` and `serverChunkGenLock` to prevent an AB-BA deadlock. ([#551](https://github.com/MarrowMC/marrow/pull/551))
- Mirror a joining player before dispatching `on_player_join` so mods immediately receive the real name, UUID, pose, vitals, and position. Thanks [@OneNoted](https://github.com/OneNoted). ([#401](https://github.com/MarrowMC/marrow/pull/401))
- Isolate the four `26.4.1` bytecode hook patch sets, report each failed `(patchSet, class)` to `stderr`, fail closed on missing required hooks, and report a missing `PackRepository` hook instead of skipping it. Thanks [@G9Pedro](https://github.com/G9Pedro) for `#474`. ([#474](https://github.com/MarrowMC/marrow/pull/474), [#492](https://github.com/MarrowMC/marrow/pull/492))
- Pass the player's block position in `.ItemAction` when an item is used in the air, held, released, or finished instead of `(0, 0, 0)`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#494](https://github.com/MarrowMC/marrow/pull/494), [#522](https://github.com/MarrowMC/marrow/pull/522))
- Pass the experience orb's block position as `event_context()` position during `on_xp_orb`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#533](https://github.com/MarrowMC/marrow/pull/533))
- Stop reporting a refused `entity_mount` as an unhandled command. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#493](https://github.com/MarrowMC/marrow/pull/493))
- Keep loot tables whose `conditions` field is not a list. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#486](https://github.com/MarrowMC/marrow/pull/486))
- Notify the container mirror on slot mutations that skip `setChanged` (such as furnaces). ([#350](https://github.com/MarrowMC/marrow/pull/350))
- Wire vanilla block interact, live XP, server sound, reload tags, `MBSP`, waterlogging, `MITM`, keybinds, `EV_FLAG_CAN_HARVEST`, redstone eviction, `TBL_EFFECT`, `HOOK_EFFECT_TICK`, `TBL_PARTICLE`, combat damage output, and `PortBus` safety on `26.4.1`. ([#408](https://github.com/MarrowMC/marrow/pull/408), [#435](https://github.com/MarrowMC/marrow/pull/435), [#457](https://github.com/MarrowMC/marrow/pull/457))
- Look for macOS PrismLauncher Java 25 inside `jre.bundle` when building host JARs. ([#379](https://github.com/MarrowMC/marrow/pull/379))

### Renderer

#### Improvements

- Add Hi-Z software occlusion, z-buffer reuse, and a motion-budget gate, lifting active flight (`fly_dxgi`) on RTX 3080 Ti Laptop (`1920x1080`) from `807.0` to `1,906.0` avg FPS (P1 `335.1` to `535.9`) and `pan_dxgi` from `1,703.3` to `1,955.7` avg FPS (P1 `471.0` to `594.4`). ([#355](https://github.com/MarrowMC/marrow/pull/355))
- Split `Gpu.light_draw` into a fast `draw` shader variant for plain lights and an extended `draw_ext` variant (`LIGHT_EXT=1`) so extended light flags from one mod no longer add register or GPU cost to plain lights. ([#561](https://github.com/MarrowMC/marrow/pull/561))
- Speed up `BSZP` v1 `.zip` shaderpacks on native Metal 3 TBDR with hardware mipmaps, lazy clear folding, pass merging, and a shadow batch cache (`13%` to `31%` faster in single-trial Apple M4 smoke runs with `233` to `344 MiB` lower GPU memory delta). ([#464](https://github.com/MarrowMC/marrow/pull/464))

#### Bug fixes

- Keep still water clear behind glass and keep glass walls, floors, and roofs visible in Bloodstream, and replace the full `water.frag` (`94,480 B` SPIR-V) in `bs:water_depth` with a minimal depth-only `water_depth.frag` (`968 B` SPIR-V) to stop the NVIDIA `nvgpucomp64.dll` pipeline-compile crash. ([#438](https://github.com/MarrowMC/marrow/pull/438), [#484](https://github.com/MarrowMC/marrow/pull/484))
- Fit `Gpu.vfx_draw` calls with more than `65,536` indices in the index buffer and refuse out-of-bounds buffer writes cleanly. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#517](https://github.com/MarrowMC/marrow/pull/517))
- Draw `BEAM_PIXEL_WIDTH` lines at the requested thickness and render occluded `BEAM_XRAY_DASH` segments dashed. Thanks [@Poligoning](https://github.com/Poligoning). ([#432](https://github.com/MarrowMC/marrow/pull/432), [#468](https://github.com/MarrowMC/marrow/pull/468))
- Map `PrimitiveTopology.LINES` to triangle list on native Metal 3. ([#377](https://github.com/MarrowMC/marrow/pull/377))
- Support every `smooth()` form plus `and`, `or`, `not`, and `log10` in `.zip` shaderpack custom uniforms, and populate hunger, air, armor, and camera uniforms. Thanks [@rielreal](https://github.com/rielreal). ([#553](https://github.com/MarrowMC/marrow/pull/553), [#554](https://github.com/MarrowMC/marrow/pull/554))
- Allocate `BloodstreamZipUniforms.eyeBlockScratch` lazily on first use instead of in the constructor. ([#555](https://github.com/MarrowMC/marrow/pull/555))
- Align `ui48` projection and serve vanilla sprites and the active locale. ([#404](https://github.com/MarrowMC/marrow/pull/404))

### CLI & Installers

#### Improvements

- Add `marrow fuzz` (headless conservation fuzzer with deterministic fault injection, 3-pass `ddmin` shrinking, and cold-worker `repro.json` verification) and a 9th `storage` suite in `marrow prop`, plus `marrow cache list|clear` (49 CLI commands total). ([#397](https://github.com/MarrowMC/marrow/pull/397), [#427](https://github.com/MarrowMC/marrow/pull/427))
- Add `marrow check --sandbox`, `marrow fuse --sandbox`, archive allowlists, and `marrow new --empty`, plus `marrow sync --server-manifest`, `marrow sync --verify-data-clot`, and PrismLauncher CLI staging. ([#398](https://github.com/MarrowMC/marrow/pull/398), [#422](https://github.com/MarrowMC/marrow/pull/422))
- Switch `marrow dev` to native OS file-watch events via Blood's `std.sys.pal_watch_*`, cutting save-to-detect p50 from `105.013 ms` (200 ms poll) to `39.690 ms` (25 ms debounce; `6.591 ms` raw) and idle scans from `5/s` to `0/s`. ([#428](https://github.com/MarrowMC/marrow/pull/428))
- Cache compiled `.bmod` and exported content in `marrow fuse --compile`, `marrow build`, and `marrow dev` when only assets or data files change, cutting `examples/ember` no-op rebuilds from `16.4 s` to `0.18 s` on Linux and `18.7 s` to `2.6 s` on Windows with byte-identical `.clot` output. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#332](https://github.com/MarrowMC/marrow/pull/332))
- Show the last screenshot and log lines when a `marrow mc-driver` scenario fails. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#391](https://github.com/MarrowMC/marrow/pull/391))

#### Bug fixes

- Replay `marrow dev` `assets/` edits made while the game was closed or before a restart, and report failed asset reloads. ([#343](https://github.com/MarrowMC/marrow/pull/343), [#520](https://github.com/MarrowMC/marrow/pull/520))
- Skip reloading the game in `marrow dev` when only a mod's test file changed, and keep reporting traps after the game restarts. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#416](https://github.com/MarrowMC/marrow/pull/416), [#483](https://github.com/MarrowMC/marrow/pull/483))
- Skip modpack releases built for another Minecraft version and refuse yanked ones in `marrow play`, report when a named mod is not installed in `marrow update`, remove nothing in `marrow gc` when an instance lock cannot be read, preserve quoted Java arguments in `marrow install --prism`, and include `NOTICE` and `COPYING` files in `marrow pack`. Thanks [@rielreal](https://github.com/rielreal). ([#556](https://github.com/MarrowMC/marrow/pull/556), [#557](https://github.com/MarrowMC/marrow/pull/557), [#558](https://github.com/MarrowMC/marrow/pull/558), [#559](https://github.com/MarrowMC/marrow/pull/559), [#560](https://github.com/MarrowMC/marrow/pull/560))
- Never install a yanked mod release or one built for another Minecraft version in `marrow add`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#507](https://github.com/MarrowMC/marrow/pull/507))
- Rewrite `batches` paths when staging a package dependency (such as `regex`) during `marrow build`. Thanks [@andresmarpz](https://github.com/andresmarpz). ([#512](https://github.com/MarrowMC/marrow/pull/512))
- Let `marrow test` find sibling mods beside the tested mod. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#497](https://github.com/MarrowMC/marrow/pull/497))
- Check `expect_json` on all eight JSON routes in `marrow e2e` scenarios, and refuse multi-scenario files in `marrow mc-driver`. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#508](https://github.com/MarrowMC/marrow/pull/508), [#542](https://github.com/MarrowMC/marrow/pull/542))
- Forward `--timeout-ms` to the game in `marrow drive wait`, and fail `marrow docs --verify` when no documentation files are found. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#439](https://github.com/MarrowMC/marrow/pull/439), [#458](https://github.com/MarrowMC/marrow/pull/458))
- Let strict E2E log checks pass the host's suppressed-warning summary line. Thanks [@B0redDev](https://github.com/B0redDev). ([#395](https://github.com/MarrowMC/marrow/pull/395))
- Apply scenario options and world settings in `marrow mc-driver`, accept the `drag` action verb in `mod-parity` manifests, and copy crash logs cleanly. ([#375](https://github.com/MarrowMC/marrow/pull/375), [#414](https://github.com/MarrowMC/marrow/pull/414), [#440](https://github.com/MarrowMC/marrow/pull/440))

### Site & Docs

#### Improvements

- Serve `/registry/v1/*` live from `MarrowMC/registry`'s `feed/v1` branch (with the bundled snapshot as fallback) and emit Bloodstream's 14 built-in Signature Shaders with `kind: "signature"`. ([#423](https://github.com/MarrowMC/marrow/pull/423))
- Publish 4-device Minecraft `26.4.1` Vessel receipts, RTX 5070 Ti Bloodstream v2 and `3440x1440` (`42/42`) receipts, and Apple M4 native Metal 3 shader receipts (`30/30` valid) and captures, and refresh `README.md` and the mod porting playbook. ([#352](https://github.com/MarrowMC/marrow/pull/352), [#382](https://github.com/MarrowMC/marrow/pull/382), [#386](https://github.com/MarrowMC/marrow/pull/386), [#472](https://github.com/MarrowMC/marrow/pull/472), [#537](https://github.com/MarrowMC/marrow/pull/537))
- Speed up `/docs` and `/api` navigation, subset Geist fonts, and inline Mojangles WOFF2 via binary `FontFace` before first paint to eliminate font-swap CLS. ([#413](https://github.com/MarrowMC/marrow/pull/413), [#425](https://github.com/MarrowMC/marrow/pull/425), [#459](https://github.com/MarrowMC/marrow/pull/459), [#475](https://github.com/MarrowMC/marrow/pull/475))
- Document how to ship data files with a mod, when `ItemAction` fires and which containers need a side, that `on_init` requires the `.Init` hook (fixing three outdated limits), and how a test overrides a single SDK op. Thanks [@G9Pedro](https://github.com/G9Pedro). ([#378](https://github.com/MarrowMC/marrow/pull/378), [#390](https://github.com/MarrowMC/marrow/pull/390), [#445](https://github.com/MarrowMC/marrow/pull/445), [#545](https://github.com/MarrowMC/marrow/pull/545))

#### Bug fixes

- Read `marrow.blood` on `/submit`, sync categories and capability labels, and accept mods that declare background jobs (`has_jobs`). Thanks [@G9Pedro](https://github.com/G9Pedro) for `#430`. ([#380](https://github.com/MarrowMC/marrow/pull/380), [#430](https://github.com/MarrowMC/marrow/pull/430))

### Thanks

- Thank you to the 7 community contributors who helped ship `v0.3.7`: [@G9Pedro](https://github.com/G9Pedro), [@Poligoning](https://github.com/Poligoning) (first contribution), [@OneNoted](https://github.com/OneNoted), [@andresmarpz](https://github.com/andresmarpz), [@B0redDev](https://github.com/B0redDev), [@CarsonJF](https://github.com/CarsonJF) (first contribution), and [@rielreal](https://github.com/rielreal) (first contribution).

**Full Changelog**: https://github.com/MarrowMC/marrow/compare/v0.3.6...v0.3.7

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
