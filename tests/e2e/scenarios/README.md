# Live-Running-Game E2E Scenarios

Deterministic JSON scenarios targeting unmodified vanilla Minecraft `1.7.10`, `1.21.1`, and `26.1.2` over `packages/agent/agent`'s loopback HTTP/1.1 API.

The scenarios share fixed environment defaults matching `tests/e2e/parity_cases.json`:

- **Seed:** `0x6D6172726F77` (`120265299357559`)
- **Viewport:** `1280x720`, `gui_scale: 2`
- **Audio:** `ALSOFT_DRIVERS=null`, `tutorialStep:none`, `narrator:0`, `soundCategory_master:0`
- **World lock:** superflat, daylight cycle off at tick `6000`, weather locked `clear`, peaceful difficulty

## Scenarios

| File | Gates | Mods | Coverage |
|---|---|---|---|
| `hostcore_smoke.json` | `W5-P0-01..04` | `vitals` | Unauthed `401`, cross-origin `403`, `abi_schema_hash == 0xDDF946659267068C`, cold PNG (`0` `503`s), top-left `vitals` HUD `d80 > 5000` (`0,0,340,64`), `DualSpscRing` key/mouse/char/place dispatch, `0` traps, `0` dropped commands, clean exit `0`. |
| `laserio_jei_live_slice.json` | `W5-P0-01..04`, `W5-P1-07`, `W5-P1-08` | `laserio`, `jei`, `vitals` | 2x `laser_node` + chest + barrel, `laser_wrench` link, `card_item` with `filter_nbt` + enchanted pickaxe transfer preserving `meta_id`, hopper push/pull + private-slot guard, JEI `R`/`U`/`[+]`, save/quit `0`/reload `.msav`. |

A mod keeps its own scenarios and parity cases in its repository: `marrow mc-driver --scenario <file>`, `marrow e2e --dir <folder>` and `marrow mod-parity --cases <file>` take them from there. The JEI pack for `laserio_jei_live_slice.json` comes from [MarrowMC/jei](https://github.com/MarrowMC/jei).

## Schema & Protocol Contract

Every HTTP step in `preamble`, `steps`, and `reload_steps` follows the `tests/e2e/parity_cases.json` shape (`method`, `path`, optional `body`, `save`, `requires`) plus optional runner metadata (`phase`, `note`, `auth`, `headers`, `expect_status`, `expect_content_type`, `expect_json`, `max_503`, `expect_exit_code`, `max_exit_ms`).

- **Allowed `POST /act` verbs (38 total):** the 12 core verbs in `packages/agent/agent/lib.blood` (`parse_action_bytes`) plus the 26 bot/world verbs delegated to `packages/agent/agent/bot_media.blood` (`handle_bot_media_action` and `dispatch_world_act`).
  - Because the HTTP protocol exposes no literal `mouse` or `char` verb, `hostcore_smoke.json` exercises mouse input with `look` and `click`, and char/text input with `type_text`.
- **Command & SNBT safety:** every `cmd.text`, `snbt`, and `type_text` value passes `has_cmd_forbidden_bytes` in `packages/runtime/bridge.blood` (no `"`, `'`, `\`, `;`, `..`, ASCII control bytes, or C1 control bytes). Enchanted pickaxes use unquoted component brackets plus `/enchant`; entity spawns use unquoted SNBT (for example `{NoAI:1b,Tags:[marrow_probe]}`).
- **Session reload boundary:** `steps` ends with `save_world` and `quit` (`expect_exit_code: 0`). When `relaunch` is present, the runner checks `relaunch.expected_msav_files` on disk, relaunches the same isolated `--gameDir` and world, and executes `reload_steps`.
- **Runtime fields asserted by Wave 5 gates:** `hostcore_smoke.json` asserts `abi_schema_hash` and `dropped_commands` from `GET /state` per `W5-P0-01` (marked with `requires` until wired in `packages/agent/agent/lib.blood`).

## Notes

- Keep `PrismLauncher` profiles strictly read-only; run each scenario in an isolated temporary `--gameDir`.
- Do not add `.ts`, `.js`, `.ps1`, or `.py` files under this folder; runners belong in the native `marrow` CLI (`cli/`).
