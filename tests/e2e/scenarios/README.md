# Live-Running-Game E2E Scenarios

Deterministic JSON scenarios targeting unmodified vanilla Minecraft `26.4.1` over `packages/agent/agent`'s loopback HTTP/1.1 API.

The scenarios share fixed environment defaults matching `tests/e2e/parity_cases.json`:

- **Seed:** `0x6D6172726F77` (`120265299357559`)
- **Viewport:** `1280x720`, `gui_scale: 2`
- **Audio:** `ALSOFT_DRIVERS=null`, `tutorialStep:none`, `narrator:0`, `soundCategory_master:0`
- **World lock:** superflat, daylight cycle off at tick `6000`, weather locked `clear`, peaceful difficulty

## Scenarios

| File | Gates | Mods | Coverage |
|---|---|---|---|
| `hostcore_smoke.json` | `W5-P0-01..04` | `vitals` | Unauthed `401`, cross-origin `403`, `abi_schema_hash == 0x85489C13272F9C82`, cold PNG (`0` `503`s), top-left `vitals` HUD `d80 > 5000` (`0,0,340,64`), `DualSpscRing` key/mouse/char/place dispatch, `0` traps, `0` dropped commands, clean exit `0`. |

A mod keeps its own scenarios and parity cases in its repository: `marrow mc-driver --scenario <file>`, `marrow e2e --dir <folder>` and `marrow mod-parity --cases <file>` take them from there.

## Human-Like Playtest Suite (`playtest/`)

The `playtest/` subdirectory holds the 6-mod Minecraft `26.4.1` playtest suite (`strict_input: true`, `strict_logs: true`, snake_case `26.4.1` gamerules). Keeping it in a subdirectory prevents `marrow test-tiers` Tier 3 (which scans only top-level `tests/e2e/scenarios/*.json`) from running 6-mod scenarios against a `vitals`-only pack.

| File | Coverage |
|---|---|
| `playtest/01_creative_and_overlays.json` | Creative inventory (`E`) and mod-tab pagination (`>` to page 2 capturing `01_creative_page2.png`, `<` back to page 1 at `1280x720`, `gui_scale: 2`), JEI absent on `PauseScreen` and `ChatScreen`, Survival `InventoryScreen` JEI search box via `click_node` + real `type_text` (`iron`, `ender`, `Backspace`). |
| `playtest/02_placement_and_rotation.json` | 4-cardinal real right-click placement of `alloy_smelter`, `metallurgic_infuser`, `crafting_grid`, and `laser_node`; `props.facing`, `pixel_sanity`, `front != back`, `N == S`, and `E == W` `image_compare`. |
| `playtest/03_survival_basics.json` | Creative 0-consume (including `enderio:energy_conduit`), Survival 1-consume, diamond pickaxe hold-break exact 1 drop, shift+right-click placement without opening GUI, and vanilla Crafting Table `enderio:iron_gear` (`#c:ingots/iron`, `#c:nuggets/iron`). |
| `playtest/04_machine_gui_conservation.json` | `enderio:alloy_smelter` real slot clicks, relative `mouse_move` camera-lock check, right-click split, empty-backdrop click, `item_total_eq == 16`, and `Escape` carried-stack refund. |
| `playtest/05_mod_slices.json` | Ender IO (with `max_white_ratio` conduit ROI gate), Mekanism, RS2 (`disk_drive` + `1k_storage_disk` + `crafting_grid` search), LaserIO (`laser_wrench` link), `save_world` + `quit`, second-JVM `relaunch`, and `.msav` + block persistence. |
| `playtest/06_conservation_and_components.json` | Survival conservation and `MCP1` component checks: 2x `diamond_pickaxe`, 2x10 `ender_pearl`, damaged/enchanted/named pickaxe (`meta_id_preserved` with `require_nonzero_meta`) + `< 250 ms` double-click, Mekanism `mgs.mach.power`, Ender IO `farming_station` tool slot, RS2 `disk_drive` + `crafting_grid` matrix break, LaserIO `card_holder` insert/reopen/drain, 36/36 full-inventory `Escape` refund, break-while-open, and 2nd-JVM `relaunch` (`1k_storage_disk` persisted in `disk_drive`). |
| `playtest/07_pack_sync.json` | Single-client pack-sync health: `401`/`403` firewall, synced `enderio` + `laserio` blocks with client-only `bloodstream` retained, live `/marrow config reload` via `ChatScreen`, and log guards (multi-JVM dedicated-server orchestration noted in `description`). |
| `playtest/08_xray_timeline.json` | Factory X-Ray (`F8`, `Shift+F8`, `/marrow xray`, `POST /config` `marrow.xray.*`, `mod:marrow/xray.*`, `F1` hide/restore) behind a stone wall, plus `/marrow snapshot`, `/marrow forecast`, `0xFF02` `/marrow timeline` (`mod:marrow/tl.*`), and `/marrow rewind latest`. |
| `playtest/09_live_mod_workbench.json` | Live `/mod` Workbench (`0xFF01`, `-Dmarrow.dev=true`): `401`/`403` firewall, `/mod` via `ChatScreen` (1-tick deferred), `mod:marrow/wb.*` on `Mods` and `Build` tabs, `F1` modal visibility, `Allow Agent`, and `Escape` blur-then-close on `wb.prompt`. |

Validate offline or run sequentially in a single JVM boot (writing `report.json` and a combined `contact_sheet.png`):

```text
marrow e2e --dir tests/e2e/scenarios/playtest --validate --strict-input
marrow mc-driver --mc 26.4.1 --clot <all6.clot> --scenario-dir tests/e2e/scenarios/playtest --out-dir <out> --strict-input --strict-logs
```

### Playtest Step, Assertion, and Gate Extensions

- `click_node`: fetches `GET /tree`, matches a visible node by `id`, `id_prefix`, or `id_suffix`, and sends a real `POST /act` `click` at `(x + w/2, y + h/2)` with `space: "gui"` (never `ui.inject_click` by `id`). Accepts `button` (`0|1|2` or `left|right|middle`), `action`, `mods`, `hold_ticks`, and `timeout_ms`.
- `hover_node`: fetches `GET /tree`, matches a visible node with the same `id`, `id_prefix`, and `id_suffix` rules and errors as `click_node`, and sends a real `POST /act` `mouse_move` to `(x + w/2, y + h/2)` with `space: "gui"` without pressing or releasing any mouse button. Accepts optional `timeout_ms`.
- `tree_absent`: asserts no visible `/tree` node matches `id`, `id_prefix`, `id_suffix`, or `owner_mod`.
- `wait_state`: polls `GET /state` until a dotted `field` (including numeric array indices and `null`) satisfies `op` (`==`, `!=`, `>=`, `<=`, `>`, `<`, `null`) within `timeout_ms` (default `5000`, `poll_ms` default `50`).
- `state_near`: asserts `|actual - expected| <= epsilon` on a numeric dotted `/state` field.
- `item_total_eq`: sums `item` (or `"*"`) across `server.player.inventory`, `server.player.carried`, `server.dropped_items`, and optional `include_tree_prefix` / `include_tree_ids` slot `value`s. Accepts an optional exact `meta_id` filter (entries omitting `meta_id` do not match; malformed `meta_id` values fail).
- `meta_id_preserved`: checks `/state` (`meta_items`, `items`, `inventories`, and `server.player.inventory`/`carried`/`server.dropped_items`) for matching `item`, optional `meta_id`, optional `damage`, optional `enchantments`, optional `custom_name`, and optional `require_nonzero_meta` (rejects `0`, `META_ID_INVALID`, and values `> 0xFFFFFFFF`). `meta_id` is optional when `damage`, non-empty `enchantments`, `custom_name`, or `require_nonzero_meta: true` is set.
- `pixel_sanity`: checks a screenshot (optional `roi`) for missing-texture magenta/black checkerboards (`max_checker_edges`, `max_magenta_px`), solid-white untextured meshes (`max_white_ratio`, `max_flat_neutral_ratio`), and blank/flat frames (`reject_blank`).
- `image_compare`: compares two screenshots (optional `roi`, `roi_a`, `roi_b`) using OKLab `Delta-E`, SSIM, and changed-pixel percentage, writing a `5x` diff PNG on failure when `--out-dir` is set.
- `strict_input` / `--strict-input`: rejects `click` by `id`, `text`, `type`/`type_text` with `id`, and `toggle`/`slider` by `id`.
- `strict_logs` / `--strict-logs`: scans `GET /logs?since=0`, `GET /state` `host_diag` and counters (`dropped_commands`, `failed_mods`, `quarantined_count`), `<gameDir>/logs/latest.log`, and `stdout.log`/`stderr.log` (plus relaunch logs), with optional `allow_log_patterns` and `max_unloaded_server_data`.
- `--contact-sheet <path>`: stitches captured keyframes into a labeled PNG with `2 px` pass/fail borders (auto-written to `<out-dir>/contact_sheet.png` when `--out-dir` is set and at least one screenshot is captured).

## Schema & Protocol Contract

Every HTTP step in `preamble`, `steps`, and `reload_steps` follows the `tests/e2e/parity_cases.json` shape (`method`, `path`, optional `body`, `save`, `requires`) plus optional runner metadata (`phase`, `note`, `auth`, `headers`, `expect_status`, `expect_content_type`, `expect_json`, `max_503`, `expect_exit_code`, `max_exit_ms`). Allowed HTTP routes are `GET /state`, `GET /tree`, `GET /bench`, `GET /logs`, `GET /events`, `GET /record/status`, `GET /screenshot`, `POST /act`, `POST /config`, `POST /wait`, `POST /record/start` (requires a JSON object `body`; fails closed with HTTP `501` on live `26.4.1` until Renderpearl readback lands, and `400` with a `message` for invalid or non-relative `out_path`), and `POST /record/stop` (optional JSON object `body`, defaulting to `{}`). Status mismatches on `/record/*` include the response JSON `error` and `message` in the step `detail`. `expect_json` works on every route that replies with JSON; `/screenshot` rejects it.

Every step and assertion in `preamble`, `steps`, `reload_steps`, and `assertions` rejects unknown keys at load time with `unknown key '<key>'` (naming the step path and type). Common metadata keys `phase`, `note`, and `requires` are accepted on every step and assertion. `ring_counters` and `conduit_state` are dynamic property-map assertions whose extra keys are validated and checked against `/state` (or `/bench`), failing if missing; `POST /act`, `POST /config`, `POST /wait`, `POST /record/start`, and `POST /record/stop` `body` payloads keep their route-level validation.

- **Allowed `POST /act` verbs (43 total):** the 16 core verbs in `packages/agent/agent/lib.blood` (`parse_action_bytes`, including `local_msg` for strictly local client-only `system`/`debug`/`actionbar` messages that are never sent to the server) plus the 27 bot/world verbs (including the `type` alias for `type_text`) delegated to `packages/agent/agent/bot_media.blood` (`handle_bot_media_action` and `dispatch_world_act`), cross-checked by `mp_valid_act_verbs` in `cli/cmd_mod_parity.blood`.
  - Because the HTTP protocol exposes no literal `mouse` or `char` verb, `hostcore_smoke.json` exercises mouse input with `look` and `click`, and char/text input with `type_text`.
- **Command & SNBT safety:** every `cmd.text`, `snbt`, and `type_text` value passes `has_cmd_forbidden_bytes` in `packages/runtime/bridge.blood` (no `"`, `'`, `\`, `;`, `..`, ASCII control bytes, or C1 control bytes). Enchanted pickaxes use unquoted component brackets plus `/enchant`; entity spawns use unquoted SNBT (for example `{NoAI:1b,Tags:[marrow_probe]}`).
- **Scenario `env` and `--audio-wav`:** `marrow mc-driver` validates optional `env` objects (string values; empty keys, `=` in keys, and ASCII control bytes are rejected). OpenAL Soft keys (`ALSOFT_DRIVERS`, `ALSOFT_WAVE_OUT`, `ALSOFT_CONF`, `MARROW_CAPTURE_AUDIO`) are always owned by `mc-driver` so host speakers stay silent: `--audio-wav <path>` forces `ALSOFT_DRIVERS=wave`, `ALSOFT_WAVE_OUT`, and `ALSOFT_CONF` (overriding a scenario's `ALSOFT_DRIVERS=null` with a warning on stderr), and omitting `--audio-wav` locks `ALSOFT_DRIVERS=null`. Other `env` keys are not forwarded and emit a warning on stderr.
- **Scenario `options`:** `marrow mc-driver` merges scalar `options` entries (string, boolean, number) into the isolated `options.txt` in place with no duplicate keys and appends new keys in sorted order. Empty keys, `:` in keys, and ASCII control bytes in keys or values are rejected. `fov` accepts degrees (`30..=110`, converted to `(deg - 70.0) / 40.0` for `26.4.1` `Options`) or normalized values (`-1.0..=1.0`). `renderClouds` accepts `"false"`, `"fast"`, `"true"`, or a boolean and writes a JSON-quoted string. `soundCategory_master` and `soundCategory_music` accept numbers in `0.0..=1.0` and format as decimal doubles. `narrator:0`, `tutorialStep:none`, and (unless `--audio-wav` is set) `soundCategory_master:0.0` stay locked with a warning on stderr when a scenario tries to change them. When `--audio-wav` is set, a scenario's silent `soundCategory_master: 0` is ignored with a warning so `soundCategory_master:1.0` is preserved (explicit non-zero values remain honored, and `soundCategory_music` defaults to `0.0`).
- **Scenario `world` and `seed_u64`:** `marrow mc-driver` auto-stages a `26.4.1` save (`level.dat` plus split `data/minecraft/*.dat`, `DataVersion` `5141`) when `world.name` is set and `--world` is omitted. `world.preset` accepts `superflat` (default; `1` bedrock + `2` dirt + `1` grass_block, spawn `y = -60`), `default` or `normal` (vanilla `minecraft:noise` overworld with `settings: "minecraft:overworld"` and `biome_source: { type: "minecraft:multi_noise", preset: "minecraft:overworld" }`, matching `world_preset/normal.json`, initial spawn `y = 64` with `initialized: 0`), and `deep_flat` (`1` bedrock + `130` stone + `3` dirt + `1` grass_block; `grass_block` at `y = 70`, spawn `y = 71`). All presets include standard `minecraft:the_nether` and `minecraft:the_end` stems so `WorldDimensions` stays `stable`; unknown `world.preset` values fail closed with exit code `2`. Staging also applies `world.seed` (signed 64-bit integer or string) or top-level `seed_u64` (unsigned 64-bit integer; `world.seed` wins with a warning if both differ; default `120265299357559` / `0x6D6172726F77`), `world.generate_structures` (boolean; defaults to `true` for `default`/`normal` and `false` for `superflat`/`deep_flat`; when `true` on flat presets, `structure_overrides` is omitted so registered `StructureSet`s generate), `world.mode` (`survival`, `creative`, `adventure`, `spectator`), `world.cheats` (boolean), and the first scenario's `world.difficulty` (`peaceful`, `easy`, `normal`, `hard`; written to `Data.Difficulty` and `Data.difficulty_settings.difficulty`, defaulting to `normal`). After entering the world and before `preamble` or `steps`, `mc-driver` runs `/time set`, `/weather`, and `/difficulty` for `world.time` (integer `0..=2147483647`, `day`, `noon`, `night`, `midnight`, or `sunrise`/`sunset` mapped to `23000`/`12000` ticks), `world.weather` (`clear`, `rain`, `thunder`), and `world.difficulty` (`peaceful`, `easy`, `normal`, `hard`). On initial entry of an auto-staged world, `mc-driver` skips `/difficulty` when it already matches the staged difficulty; on `--world` saves and later shared-JVM scenarios, the `26.4.1` host treats `/difficulty` as an idempotent no-op when the live world already matches so `--strict-logs` does not report `CMD_EXEC_FAIL`. Unrecognized `world.*` keys emit a warning on stderr.
- **Session reload boundary:** `steps` ends with `save_world` and `quit` (`expect_exit_code: 0`). When `relaunch` is present, the runner checks `relaunch.expected_msav_files` on disk, relaunches the same isolated `--gameDir` and world, and executes `reload_steps`. When `--audio-wav <path>` is also set, launch 2 writes its audio to `<stem>-relaunch1.<ext>` (with its own `alsoft-relaunch1.ini`) instead of overwriting launch 1's WAV.
- **Runtime fields asserted by Wave 5 gates:** `hostcore_smoke.json` asserts `abi_schema_hash` and `dropped_commands` from `GET /state` per `W5-P0-01` (marked with `requires` until wired in `packages/agent/agent/lib.blood`).

## Notes

- Keep `PrismLauncher` profiles strictly read-only; run each scenario in an isolated temporary `--gameDir`.
- Do not add `.ts`, `.js`, `.ps1`, or `.py` files under this folder; runners belong in the native `marrow` CLI (`cli/`).
