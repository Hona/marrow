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
