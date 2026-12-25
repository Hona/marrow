---
title: Coming from Cloth Config
description: Replace AutoConfig, ModConfigSpec, and ConfigBuilder with Marrow's UTF-8 BOM-safe bcfg parser, typed content.CfgSchema, BCFS server sync packets, POST /config live updates, and native UI kits.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

Cloth Config splits settings across Java annotations (`@Config`), reflection (`AutoConfig`), TOML or JSON5 parsers, a manual `ModMenuApi` entrypoint, and a separate server-sync packet. Marrow gives you one flat `key = value` format (`bcfg`), one typed schema (`content.CfgSchema`), built-in `BCFS` sync packets, and live updates through `POST /config` and `marrow dev`.

## 1. Concept and API map {#cfg-map}

| In Cloth Config / Forge | In Marrow | Key difference |
|---|---|---|
| @Config / AutoConfig | `content.CfgSchema` + `CfgField` + `CfgStore` | Explicit declaration order with `Bool`, `Int`, `Float`, `Str`, and `Enum` bounds. Zero reflection. |
| ModConfigSpec (TOML / JSON5) | `bcfg.BcfgDoc`, `bcfg.parse`, `bcfg.parse_strict`, `bcfg.parse_bytes`, `bcfg.encode` | Tier-1 pure Blood (`caps: []`). UTF-8 BOM safe, LF/CRLF, `key = value`, optional `[section]` flattened to `section.key`, `#`/`//`/`;` comments. Zero panics on malformed lines. |
| Schema-backed file codec | `content.encode_bcfg` / `content.decode_bcfg` | Clamps numeric ranges and falls back cleanly to `def_str` on missing or invalid entries. |
| ModConfig.Type (CLIENT / COMMON / SERVER) | `content.CfgScope` (`.Client`, `.Common`, `.Server`) + `marrow.blood` `client_config` | `CfgScope` governs `BCFS` sync packets. `client_config: [...]` keeps player-owned `Save.cfg_get`/`cfg_set` keys in `config/<mod_id>.bcfg` across remote servers for locally installed mods (and blocks `MCS1` server overrides). |
| Custom server sync packet | `content.encode_sync_packet` / `content.decode_sync_packet` (`BCFS`) | Magic `0x42434653` (`BCFS`). Serializes only `.Server` fields; the decoder refuses to overwrite `.Client`, `.Common`, or unknown keys. |
| ConfigBuilder / Mod Menu | `kit_studio` (`drawer`, `checkbox`, `bevel_button`, `search_field`) or `kit_vanilla` + `marrow.Ui` | Pixel-native settings panels in the same UI stack as the rest of your mod. No extra Mod Menu shim. |
| Host runtime lookup | `marrow.Save.cfg_get`, `marrow.Save.cfg_set`, `marrow.Save.cfg_flush` (SDK v3) | Read, store, and immediately flush string config values without `.Fs` (rate-limited to once per second per mod; returns `false` on failure or while rate-limited). On remote servers, server-pack mods use `.marrow/servers/<key>/config/<mod_id>.bcfg`, except `client_config` keys of locally installed mods, which stay in `config/<mod_id>.bcfg`. |
| Live edit / reload | `POST /config` + `marrow dev` | `POST /config` queues up to `256` validated `{"key":"...","value":"..."}` updates live (auth-protected). `marrow dev` watches `*.blood`, rebuilds, and hot-reloads via `/act`. |

## 2. Declaring a typed schema and scopes {#cfg-schema}

Register each option with `content.CfgSchema.add`. Mark visual preferences `.Client` so a multiplayer server can never override a player's theme, and mark gameplay multipliers `.Server` so joining a server pushes them automatically.

:::compare
```java label="Cloth Config"
@Config(name = "ember")
public class EmberConfig implements ConfigData {
    @ConfigEntry.Gui.Tooltip
    public boolean showHud = true;

    @ConfigEntry.BoundedDiscrete(min = 1, max = 10)
    public int kilnSpeed = 2;

    @ConfigEntry.Gui.EnumHandler
    public HudTheme theme = HudTheme.STONE;
}
```

```blood label=Marrow
namespace ember

/// Declares typed config fields with explicit bounds and sync scopes.
pub fn build_config_schema() -> content.CfgSchema {
    let s: content.CfgSchema = content.CfgSchema.new()
    s.add(content.CfgField {
        key: "client.show_hud",
        label: "Show HUD",
        comment: "Display the Ember status plate",
        scope: content.CfgScope.Client,
        kind: content.CfgKind.Bool,
        min_i: 0i64, max_i: 0i64,
        min_f: 0.0f64, max_f: 0.0f64,
        def_str: "true",
        choices: Vec.new<str>(),
    })
    s.add(content.CfgField {
        key: "server.kiln_speed",
        label: "Kiln Speed",
        comment: "Smelting multiplier (1..10)",
        scope: content.CfgScope.Server,
        kind: content.CfgKind.Int,
        min_i: 1i64, max_i: 10i64,
        min_f: 0.0f64, max_f: 0.0f64,
        def_str: "2",
        choices: Vec.new<str>(),
    })
    s
}
```
:::

## 3. Reading bcfg and sending BCFS sync packets {#cfg-bcfg}

Use `bcfg.parse_bytes` (or `bcfg.parse` / `bcfg.parse_strict`) for raw UTF-8 BOM-safe `key = value` files and `bcfg.encode` to write them back. Use `content.encode_bcfg` / `content.decode_bcfg` when pairing with a `CfgSchema`, and `content.encode_sync_packet` to push `.Server` keys over the wire.

:::tabs
```java label="In Cloth Config you wrote"
AutoConfig.register(EmberConfig.class, Toml4jConfigSerializer::new);
EmberConfig cfg = AutoConfig.getConfigHolder(EmberConfig.class).getConfig();
int speed = cfg.kilnSpeed;
// Plus a custom FriendlyByteBuf packet to sync kilnSpeed on login.
```

```blood label="In Marrow you write"
namespace ember

/// Round-trips raw BOM-safe bytes via bcfg, then syncs only .Server fields.
pub fn load_and_sync(
    schema: content.CfgSchema,
    raw_bytes: [u8],
) -> (str, Vec<u8>) {
    // Low-level bcfg parser strips any leading UTF-8 BOM safely.
    let doc: bcfg.BcfgDoc = bcfg.parse_bytes(raw_bytes)
    let normalized: str = bcfg.encode(doc)

    // Schema-aware decode clamps ints/floats and keeps defaults on bad lines.
    let server_store: content.CfgStore = content.CfgStore.from_schema(schema)
    let _: u32 = content.decode_bcfg(mut server_store, schema, normalized)

    // Emits a BCFS binary packet containing ONLY .Server fields.
    let pkt: Vec<u8> = content.encode_sync_packet(schema, server_store)
    let saved_text: str = content.encode_bcfg(schema, server_store)
    (saved_text, pkt)
}
```

```toml label="Example ember.bcfg"
# Display the Ember status plate
client.show_hud = true

# Smelting multiplier (1..10)
server.kiln_speed = 2
```
:::

## 4. Settings panel and live updates {#cfg-ui}

Render settings inside a `kit_studio.drawer` (matching Bloodstream's dark inspector drawer) or a `kit_vanilla.container_panel` (classic Minecraft stone). During development or automated tests, push live key/value overrides with `POST /config` and keep `marrow dev` running for automatic hot reload on every `.blood` save.

:::tabs
```java label="In Cloth Config you wrote"
ConfigBuilder builder = ConfigBuilder.create()
    .setTitle(Component.literal("Ember Config"));
ConfigCategory general = builder.getOrCreateCategory(Component.literal("General"));
ConfigEntryBuilder eb = builder.entryBuilder();
general.addEntry(eb.startBooleanToggle(Component.literal("Show HUD"), cfg.showHud)
    .setSaveConsumer(v -> cfg.showHud = v)
    .build());
Screen screen = builder.build();
```

```blood label="In Marrow you write"
namespace ember

/// Draws a docked dark settings drawer using kit_studio.
pub fn draw_settings_drawer(
    mut ctx: ui.UiContext,
    screen_w: f32,
    screen_h: f32,
    mut show_hud: bool,
) -> bool {
    let th: kit_studio.StudioTheme = kit_studio.StudioTheme.dark()
    let body: layout.Rect = kit_studio.drawer(
        mut ctx, th, "ember.cfg", "Ember Settings",
        screen_w, screen_h, 200.0f32, true, 24.0f32,
    )
    show_hud = kit_studio.checkbox(
        mut ctx, th, "cfg.show_hud", show_hud,
        body.x + 8.0f32, body.y + 8.0f32,
    )
    let save_r: layout.Rect = layout.rect(body.x + 8.0f32, body.y + 38.0f32, 84.0f32, 20.0f32)
    let saved: bool = kit_studio.bevel_button(mut ctx, th, "cfg.save", "Save", save_r)
    saved
}
```

```sh label="Live update & dev loop"
# Push a live config update to a running --agent instance (POSIX shell; read port and token from <gameDir>/.marrow/control.json).
# Windows PowerShell: use curl.exe or Invoke-RestMethod with the same Bearer header and JSON body.
curl -sf -X POST "http://127.0.0.1:$PORT/config" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"key":"server.kiln_speed","value":"6"}'

# Watch, rebuild, and hot-reload *.blood changes:
marrow dev ./examples/ember --game-dir ./run
```
:::

## 5. Migration steps {#cfg-steps}

:::steps
1. **Convert @Config fields into CfgSchema**

   List every option with its exact `CfgKind`, numeric bounds or enum `choices`, `def_str`, and `CfgScope` (`.Client`, `.Common`, or `.Server`).

2. **Switch TOML/JSON5 files to .bcfg**

   Flat `key = value` (and `[section]` headers) parse cleanly with `bcfg.parse_bytes` and strip any Windows UTF-8 BOM without crashing on edits.

3. **Delete custom config sync packets**

   Send `content.encode_sync_packet` on player join and call `content.decode_sync_packet` on the client. `.Client` keys stay protected automatically.

4. **Drive changes with POST /config in tests**

   Test config updates live without restarting Minecraft, and remember the endpoint enforces token auth (`401`) and `Origin`/`Host` checks (`403`).
:::
