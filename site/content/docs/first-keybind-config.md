---
title: Keybinds & config
description: Register a conflict-checked hotkey with marrow/input and a typed .Client/.Server config schema with marrow/content and marrow/bcfg. Edit values live without restarting.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Register two hotkeys (`G` to toggle the Ember HUD, `Shift+G` to ping the nearest kiln) with conflict detection, plus a typed `.Client` and `.Server` config schema backed by `.bcfg` text. Edit a value live and verify the change with `marrow drive` without restarting Minecraft.

## 1. Where every file lives {#files}

:::files
- `ember/`
  - `marrow.blood` Include `.Input`, `.Hud`, and `.Save` in `caps`; hooks `.Init`, `.ClientTick`, `.Hud2d`
  - `package.blood` Add `input`, `content`, `bcfg`, and `marrow` deps (`caps: []`)
  - `config.blood` `KeybindRegistry`, `CfgSchema`, `CfgStore`, and `.bcfg` helpers
  - `config_tests.blood` Checks hotkey conflicts, clamping, and `.bcfg` round-trips
:::

## 2. Register hotkeys and the typed schema {#code}

`input.KeybindRegistry` checks overlapping contexts and modifiers via `find_conflicts`, so `G` never collides with `Shift+G`. `content.CfgSchema` marks each field `.Client`, `.Common`, or `.Server`. When syncing multiplayer servers, `content.encode_sync_packet` serializes only `.Server` fields, and `content.decode_sync_packet` refuses to overwrite `.Client` preferences.

```blood title=ember/config.blood
namespace ember

/// Default HUD theme name written into a fresh `ember.bcfg`.
pub const DEFAULT_HUD_THEME: str = "Stone"

/// Host config key holding the serialized Ember config document.
pub const EMBER_CFG_KEY: str = "ember.settings"

/// Host config key holding user keybind overrides.
pub const EMBER_KEYS_KEY: str = "ember.keys"

/// Holds registered hotkeys alongside the typed config schema and store.
pub struct EmberSettings {
    /// Active keybind registry with tap and conflict tracking.
    pub keys: input.KeybindRegistry
    /// Index of the `ember.toggle_hud` keybind.
    pub idx_hud: u32
    /// Index of the `ember.ping_kiln` keybind.
    pub idx_ping: u32
    /// Declared typed schema for `.Client` and `.Server` settings.
    pub schema: content.CfgSchema
    /// Current validated values matching `schema`.
    pub store: content.CfgStore
}

/// Builds the typed `.Client` and `.Server` config schema for Ember.
pub fn build_config_schema() -> content.CfgSchema {
    let s: content.CfgSchema = content.CfgSchema.new()
    s.add(content.CfgField {
        key: "client.show_hud",
        label: "Show HUD",
        comment: "Display the Ember status plate",
        scope: content.CfgScope.Client,
        kind: content.CfgKind.Bool,
        min_i: 0i64,
        max_i: 0i64,
        min_f: 0.0f64,
        max_f: 0.0f64,
        def_str: "true",
        choices: Vec.new<str>(),
    })
    s.add(content.CfgField {
        key: "client.hud_theme",
        label: "HUD Theme",
        comment: "Stone or Slate panel style",
        scope: content.CfgScope.Client,
        kind: content.CfgKind.Enum,
        min_i: 0i64,
        max_i: 0i64,
        min_f: 0.0f64,
        max_f: 0.0f64,
        def_str: DEFAULT_HUD_THEME,
        choices: ["Stone", "Slate"],
    })
    s.add(content.CfgField {
        key: "server.kiln_speed",
        label: "Kiln Speed",
        comment: "Smelting multiplier (1..10)",
        scope: content.CfgScope.Server,
        kind: content.CfgKind.Int,
        min_i: 1i64,
        max_i: 10i64,
        min_f: 0.0f64,
        max_f: 0.0f64,
        def_str: "2",
        choices: Vec.new<str>(),
    })
    s
}

/// Creates default keybinds and config values for Ember.
pub fn EmberSettings.new() -> EmberSettings {
    let keys: input.KeybindRegistry = input.KeybindRegistry.new()
    let idx_hud: u32 = input.KeybindRegistry.register(
        mut keys,
        "ember.toggle_hud",
        "Ember",
        input.KeyContext.InGame,
        input.KeyChord.from_key(input.KEY_G, input.MOD_NONE),
    )
    let idx_ping: u32 = input.KeybindRegistry.register(
        mut keys,
        "ember.ping_kiln",
        "Ember",
        input.KeyContext.InGame,
        input.KeyChord.from_key(input.KEY_G, input.MOD_SHIFT),
    )
    let schema: content.CfgSchema = build_config_schema()
    let store: content.CfgStore = content.CfgStore.from_schema(schema)
    EmberSettings {
        keys: move keys
        idx_hud: idx_hud
        idx_ping: idx_ping
        schema: move schema
        store: move store
    }
}

/// Reloads `.bcfg` settings and keybinds from host storage at runtime.
pub fn reload_settings(mut cfg: EmberSettings) needs { marrow.Save } {
    let raw_cfg: str = marrow.Save.cfg_get(EMBER_CFG_KEY, "")
    if raw_cfg.len() > 0u64 {
        let _: u32 = content.decode_bcfg(mut cfg.store, cfg.schema, raw_cfg)
    }
    let raw_keys: str = marrow.Save.cfg_get(EMBER_KEYS_KEY, "")
    if raw_keys.len() > 0u64 {
        let _: u32 = input.decode_bcfg(mut cfg.keys, raw_keys)
    }
}

/// Reads an optional extra note directly via `marrow/bcfg`.
pub fn read_custom_note(raw: str) -> str {
    let doc: bcfg.BcfgDoc = bcfg.parse(raw)
    bcfg.BcfgDoc.get_or(doc, "client.note", "Ready")
}
```

:::details Show config_tests.blood (conflicts, .bcfg, server sync)
```blood title=ember/config_tests.blood
namespace ember

test "keybind conflict check, config round-trip, and server-only sync" {
    let cfg: EmberSettings = EmberSettings.new()

    // G and Shift+G do not conflict.
    let hits: [u32; 4] = [0u32; 4]
    assert input.KeybindRegistry.find_conflicts(cfg.keys, cfg.idx_hud, mut hits) == 0u32

    // Rebinding ping onto G produces a conflict.
    let same: input.KeyChord = input.KeyChord.from_key(input.KEY_G, input.MOD_NONE)
    assert input.KeybindRegistry.rebind(mut cfg.keys, cfg.idx_ping, same)
    assert input.KeybindRegistry.find_conflicts(cfg.keys, cfg.idx_hud, mut hits) == 1u32
    assert hits[0u64] == cfg.idx_ping

    // Update values and serialize with .bcfg.
    assert cfg.store.set_str(cfg.schema, "client.hud_theme", "Slate")
    assert cfg.store.set_str(cfg.schema, "server.kiln_speed", "6")
    let text: str = content.encode_bcfg(cfg.schema, cfg.store)

    let fresh: EmberSettings = EmberSettings.new()
    assert content.decode_bcfg(mut fresh.store, fresh.schema, text) == 3u32
    assert fresh.store.get_str(fresh.schema, "client.hud_theme") == .Some("Slate")
    assert fresh.store.get_int(fresh.schema, "server.kiln_speed") == .Some(6i64)

    // Sync packet carries only .Server fields.
    let pkt: Vec<u8> = content.encode_sync_packet(cfg.schema, cfg.store)
    let client_store: content.CfgStore = content.CfgStore.from_schema(cfg.schema)
    let synced: Result<u32, content.ContentError> = content.decode_sync_packet(
        mut client_store, cfg.schema, pkt.view_of(),
    )
    assert synced is .Ok(1u32)
    assert client_store.get_str(cfg.schema, "client.hud_theme") == .Some("Stone")
    assert client_store.get_int(cfg.schema, "server.kiln_speed") == .Some(6i64)
}
```
:::

## 2b. Keep player settings across remote servers {#client-config}

While a player is connected to a remote server, `marrow.Save.cfg_get` and `marrow.Save.cfg_set` isolate each mod in the server pack inside `<game_dir>/.marrow/servers/<key>/config/<mod_id>.bcfg`. This keeps server rules and server-pushed mods away from local files. Call `marrow.Save.cfg_flush()` after writing a setting that must survive an immediate crash (such as a photosensitivity toggle) instead of waiting for the 2-second autosave; it writes only the calling mod's dirty config using the same isolation rules, is capped at one disk attempt per second per mod, and returns `false` if the write fails, is rate-limited, or runs outside live play.

For a `side: .Both` mod, list player-owned unprefixed `.bcfg` keys (such as volume, mute, keybinds, or photosensitivity options) in `marrow.blood` under `client_config`:

```blood title=ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["26.4.1"]
    caps: [.Input, .Hud, .Save]
    hooks: [.Init, .ClientTick, .Hud2d]
    client_config: ["client.show_hud", "client.hud_theme", "keys"]
}
```

`marrow fuse` writes these keys into an optional `MCFG` v1 subtable in the `.clot` (omitted when empty, so existing `.clot` files stay unchanged).

- **Locally installed mods:** On a same-pack join, or a synced pack swap where the server's `.clot` matches a locally installed baseline `.clot` by exact BLAKE3 digest, `client_config` keys load eagerly from `<game_dir>/config/<mod_id>.bcfg` before `on_init` and before the first frame. Edits from the client domain merge back into `config/<mod_id>.bcfg` without wiping singleplayer non-`client_config` keys, and never leak into the per-server file.
- **All other keys:** Unlisted keys stay isolated in `<game_dir>/.marrow/servers/<key>/config/<mod_id>.bcfg` and never leak back into singleplayer or another server.
- **No server override:** Servers do not broadcast `client_config` keys in `marrow:cfg_sync` (`MCS1`), clients ignore any `MCS1` entry or per-server `.bcfg` copy of a `client_config` key, and server-side hooks cannot read or write them during a remote session.
- **Server-pushed mods:** A mod that is not installed locally (or whose `.clot` digest differs from the local copy) stays strictly isolated in the per-server `.bcfg` file, even for `client_config` keys, so a remote mod cannot read or overwrite local files.
- **Photosensitivity across all servers:** For flash reduction that also reaches server-pushed mods without reading a local `.bcfg` file, call `marrow.Ui.client_option_int_get(marrow.CLIENT_OPT_HIDE_LIGHTNING_FLASHES)` (requires `.Hud`, client-only). It reads Minecraft's Accessibility "Hide Lightning Flashes" option live (`0` = off, `1` = on), works during `on_init` and before the first frame, reflects changes in Accessibility Settings on the next read, and is strictly read-only (`client_option_int_set` always refuses it and returns `false`).
- **Hold-to-charge keys and focus loss:** When the player switches windows (for example with Alt+Tab), SDL3 releases held keys. Check `marrow.Input.window_focused()` (requires `.Input`, client-only) when handling `key_just_released` or a `key_down` drop to cancel instead of firing. It is already `false` on the first `HOOK_INPUT`, frame, or `.ClientTick` that sees those releases, and returns `false` on dedicated servers (use `marrow.sim_set_window_focused` in `SimHost` tests; defaults to `true`).
- **Taking over a bound vanilla action in `.Input`:** During `HOOK_INPUT`, `marrow.Input.raw_event()` and `raw_events()` return `RawInputEvent` values whose `action_mask: u32` (default `0u32`) sets bit `n` for every canonical `ACTION_*` (`0..20`) bound to that key or mouse button, including unmapped SDL3 scancodes and multiple actions sharing one key (`0` for `RAW_INPUT_CHAR` and `RAW_INPUT_SCROLL`). Calling `marrow.Core.cancel_event()` in `.Input` keeps the press from vanilla Minecraft (for example, preventing the arm swing, dig, or punch on a rebound `ACTION_ATTACK` key), while `marrow.Input.action_raw_down` still sees the physical hold in-world with no screen open (updated before `HOOK_INPUT` when no render hook is active, or on the next frame or `.ClientTick` otherwise).
- **Validation:** `client_config` rejects `side: .Server` (when non-empty), duplicate keys, `__`-prefixed session-only keys, shared ephemeral `jei.*` UI intent keys, and invalid `.bcfg` identifiers (up to 1024 keys per mod).

## 2c. Declare native Controls keybinds in marrow.blood {#declarative-keybinds}

To register bindings directly in Minecraft's native Controls screen (with `options.txt` persistence, rebinding, and `marrow.Input.keybind_down` / `keybind_just_pressed`) without running build-time mod code, declare `keybinds` in `marrow.blood`. `marrow fuse` parses and validates this list statically and writes standard `MCNT` `TBL_KEYBIND` rows, including when `--no-export-content` is passed (such as community registry CI builds for `official: false` mods). `register_content` is never invoked under `--no-export-content`; to ship blocks, items, and other `MCNT` tables in community registry builds, include a pre-exported data-only `content.mcnt` generated by `marrow pack` or `marrow export-content` (see [Sharing and kits](sharing-and-kits.md#data-only-content)).

```blood title=ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Client
    mc: ["26.4.1"]
    caps: [.Input, .Hud]
    hooks: [.Init, .ClientTick, .Hud2d]
    keybinds: [
        Keybind { id: "ember:config", category: "key.category.ember.main", default_key: 320 },
        Keybind { id: "ember:overlay", category: "key.category.ember.main", default_key: 321 },
        Keybind { id: "ember:details", category: "key.category.ember.main", default_key: 340, context: .Universal },
        Keybind { id: "ember:profile_1", category: "key.category.ember.main" },
        Keybind { id: "ember:ping", category: "key.category.ember.main", key_type: .Mouse, default_key: 5, mods: [.Shift] },
    ]
}
```

- **`id` (required):** Lowercase `<ns>:<path>` (`ns` `1..=64` bytes, `[a-z0-9_.-]`, not `minecraft` or `marrow`; `path` `1..=128` bytes, `[a-z0-9_./-]`; no leading, trailing, or consecutive `.` or `/`). Maps to the translation key `key.<ns>.<path>` (`/` replaced with `.`) and lookup hash `xxh64("<ns>:<path>", 0)`.
- **`category` (required):** Lowercase category string (`1..=128` bytes) in `key.category.<ns>.<path>`, `key.category.<name>`, `key.categories.<name>`, `<ns>:<path>`, or bare `<name>` form (including vanilla categories such as `key.categories.misc` or `minecraft:misc`).
- **`key_type` (optional, default `.Keyboard`):** `.Keyboard` or `.Mouse`.
- **`default_key` (optional, default `0`):** For `.Keyboard`, `0` (unbound) or a supported GLFW keycode mapped to SDL3 on Minecraft `26.4.1` (for example `320` Numpad 0, `321` Numpad 1, `340` Left Shift; unmapped codes such as `161`, `162`, or `314` are rejected instead of silently becoming unbound). For `.Mouse`, a 1-based SDL3 mouse button in `1..=32`.
- **`mods` (optional, default `[]`):** Unique modifier list from `.Shift`, `.Ctrl`, `.Alt`, `.Super`. Rejected on unbound keys (`default_key: 0`).
- **`context` (optional, default `.InGame`):** `.InGame`, `.Gui`, `.Universal`, or `.Any`.
- **Bounds and side:** Up to `256` entries per mod (`4096` total across a fused pack). Non-empty `keybinds` is rejected on `side: .Server`; `keybinds: []` is allowed. Duplicate IDs and `key.<ns>.<path>` collisions (such as `ember:a/b` and `ember:a.b`) are rejected.
- **Merging with `register_content`, `content.mcnt`, and `--merge-clot`:** Disjoint `TBL_KEYBIND` entries merge cleanly, exact-match entries deduplicate to one row, and differing definitions (or duplicate declarations across two mods' manifests) fail the fuse with an error naming the keybind ID and source.

## 2d. Draw a settings screen from CfgSchema {#config-screen}

Call `kit_vanilla.config_screen` inside `on_hud_2d` (while your mod's local screen is open) to render a complete Minecraft-native settings screen directly from your `content.CfgSchema` and `content.CfgStore`. Add `Dep { name: "kit_vanilla", caps: [] }` to `package.blood` and include `.Hud`, `.Input`, and `.Assets` in `marrow.blood` `caps` (or call `kit_vanilla.config_screen_literal` when your mod omits `.Assets` and uses literal strings only).

```blood title=ember/settings_ui.blood
namespace ember

/// Renders Ember's schema-driven settings screen and persists on Done.
pub fn draw_config_screen(
    mut ui_state: kit_vanilla.ConfigScreenState,
    schema: content.CfgSchema,
    mut store: content.CfgStore,
) -> bool needs { marrow.Ui, marrow.Input, marrow.Assets, marrow.Save } {
    match kit_vanilla.config_screen(mut ui_state, schema, mut store) {
        .Saved => {
            marrow.Save.cfg_set(EMBER_CFG_KEY, content.encode_bcfg(schema, store))
            let _ = marrow.Ui.close_local_screen()
            false
        }
        .Closed => {
            let _ = marrow.Ui.close_local_screen()
            false
        }
        .Extra(id) => id == "hud_pos",
        .None => false,
    }
}
```

- **Controls per `CfgKind`:** `Bool` renders a beveled `ON`/`OFF` button, bounded `Int` (`span <= 1000`) and `Float` (`span <= 100.0`) render notched sliders, wider or unbounded numbers render validated `Ui.text_edit` boxes clamped to `[min, max]`, `Str` renders a `Ui.text_edit` box (default `256` UTF-8 bytes via `set_max_str_bytes`), and `Enum` renders a cycling beveled button (`Shift+click` or right-click steps backward).
- **Draft, reset, and save:** Edits live in an internal draft inside `ConfigScreenState`. **Done** commits valid unlocked edits and returns `.Saved`. **Cancel** (or `Escape` outside an active text box) discards the draft and returns `.Closed`. Each row has a **Reset** button (disabled at default), plus **Reset All** in the footer.
- **Translation keys and tooltips:** `title`, `label`, `comment`, enum choices, and standard button labels resolve via `marrow.Assets.localize` and fall back to the literal text when absent. `comment` renders as a sharp tooltip on hover or keyboard focus (hidden while dragging).
- **Keyboard, scrolling, and extra rows:** Rows sit inside one recessed inset well with mouse-wheel and chunky scrollbar scrolling. `Tab`/`Shift+Tab` and `Up`/`Down` move focus and scroll rows into view without stealing keys while typing in a text box. Register optional sub-screen rows with `ConfigScreenState.add_extra_row` (or pass custom `theme`, `bounds`, and `extra_rows` to `kit_vanilla.config_screen_ex`); activating one returns `.Extra(id)` and keeps the draft intact.
- **Remote server locking:** `CfgScope.Server` fields stay visible but locked whenever `marrow.Ui.server_address` reports a remote server (or `set_server_locked(true)` is set).

## 3. Test and fuse {#build}

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
```

## 4. Edit live without restarting {#tweak}

Change `client.hud_theme` and `server.kiln_speed` in your `.bcfg` file (or change `DEFAULT_HUD_THEME` in `ember/config.blood` while `marrow dev ember` is running). Call `reload_settings` to swap the theme and speed live with zero reboot. [Bloodstream](https://github.com/MarrowMC/bloodstream) uses this same `.bcfg` codec to persist its active preset (default `Off` plus 30 built-in LDR grading presets; see [Your first shaderpack with glsl](first-shaderpack-glsl.md) for the presets and the GLSL `120` to `330` / `410` Core upgrader).

```text title=config/ember.bcfg
# Before:
# client.hud_theme = Stone
# server.kiln_speed = 2

# After:
client.hud_theme = Slate
server.kiln_speed = 6
```

## 5. Verify live via marrow drive and MCP {#drive}

Press `G` to open the Ember HUD, capture the Stone theme, reload the edited config, check the updated node in `marrow drive tree`, and capture the Slate theme.

:::tabs
```sh label=CLI
marrow drive act key G
marrow drive tree
marrow drive shot --stage ui -o config-before.png
marrow drive act cmd "/ember reload"
marrow drive wait --frames 2
marrow drive shot --stage ui -o config-after.png
```

```json label=MCP
[
  { "tool": "mc_act", "arguments": { "type": "key", "key": "G" } },
  { "tool": "mc_tree", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "ui" } },
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/ember reload" } },
  { "tool": "mc_wait", "arguments": { "frames": 2 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "ui" } }
]
```
:::

:::compare
![Before · G](/media/docs/first-keybind-config-compare-before.webp)

![After · Shift+G](/media/docs/first-keybind-config-compare-after.webp)
:::

Both HUD plates use the same G hotkey and session. Only the .bcfg values changed.
