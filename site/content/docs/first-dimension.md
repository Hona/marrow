---
title: Dimensions & portals
description: Define the Cinder Wastes floating-isles dimension with custom sky and fog colors, match and link a portal with marrow/portal, record the transition, and compare fog tints.
---

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

> [!WARNING] ChunkGen and PortalIgnite are SimHost-only on 1.21.1 and 26.1.2
> The `portal` frame-matching, coordinate-scaling, and `worldgen` helpers run today in `blood test` and `SimHost`. Live `.ChunkGen` and `.PortalIgnite` hook dispatch is not wired on the `1.21.1` or `26.1.2` hosts (planned for `VLatest`), and `marrow fuse` / `marrow check` warn when those hooks are declared for those targets.

**Goal:** Define the **Cinder Wastes** (`ember:cinder_wastes`) floating-isles dimension with custom sky and fog colors, then link it to the Overworld with an ignitable `marrow/portal` frame. Ignite and step through headlessly, tweak the fog tint on save, and compare both transition clips.

## 1. Where every file lives {#files}

Dimension bounds and coordinate scale live in `content.DimensionDef`. Sky and fog RGBA colors live in `content.BiomeDef`. Put the portal spec, terrain preset, and tests alongside `ember/assets/`:

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets, .Gen, .WorldRead, .WorldWrite]`)
  - `package.blood` Depends on `content`, `portal`, and `worldgen`
  - `cinder_wastes.blood` Dimension/biome defs, floating-isles config, and portal spec
  - `cinder_wastes_tests.blood` Tests frame matching, 4:1 coordinate scaling, and rider timer
  - `assets/ember/`
    - `textures/block/cinder_portal.png` 16x16 portal interior texture
    - `lang/en_us.json` Display name (`Cinder Wastes`)
:::

## 2. Define the dimension and portal {#define}

`worldgen.preset_floating_isles_demo` gives you a ready `0..128` floating-island `GenConfig`. `portal.PortalSpec` defines frame size, corner rules, coordinate scale (`1.0` to `4.0`), and charge ticks (`60` ticks = 3 seconds).

```blood title=ember/cinder_wastes.blood
namespace ember

/// Numeric Overworld dimension identifier.
pub const DIM_OVERWORLD: i32 = 0i32
/// Numeric Cinder Wastes dimension identifier.
pub const DIM_CINDER_WASTES: i32 = 42i32
/// Portal specification identifier linking Overworld and Cinder Wastes.
pub const PORTAL_ID_CINDER: u16 = 1u16

/// Deep ember sky tint (0xRRGGBBAA).
pub const CINDER_SKY_RGBA: u32 = 0x3A1610FFu32
/// Horizon fog tint (0xRRGGBBAA). Change this one line to shift the atmosphere.
pub const CINDER_FOG_RGBA: u32 = 0x8F2D1AFFu32

/// Builds the 48-byte DimensionDef for ember:cinder_wastes.
pub fn cinder_dimension_def() -> content.DimensionDef {
    content.DimensionDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        min_y: 0i32
        height: 128u32
        coord_scale: 4.0f64
        fixed_time: 18000i64
        flags: content.DIM_HAS_SKYLIGHT | content.DIM_ULTRAWARM | content.DIM_ANCHOR_WORKS
    }
}

/// Builds the 64-byte BiomeDef carrying Cinder Wastes sky and fog colors.
pub fn cinder_biome_def() -> content.BiomeDef {
    content.BiomeDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        temperature: 1.6f32
        humidity: 0.0f32
        continentalness: 0.0f32
        erosion: 0.4f32
        depth: 0.0f32
        weirdness: 0.2f32
        sky_rgba: CINDER_SKY_RGBA
        fog_rgba: CINDER_FOG_RGBA
        water_rgba: 0x6E2614FFu32
        foliage_rgba: 0x5C3A21FFu32
        grass_rgba: 0x5C3A21FFu32
        flags: 0u32
    }
}

/// Registers the Cinder Wastes dimension and biome into a fused content pack.
pub fn register_cinder_wastes(mut pack: content.ContentPackBuilder) {
    content.ContentPackBuilder.add_dimension(mut pack, "ember", "cinder_wastes", cinder_dimension_def())
    content.ContentPackBuilder.add_biome(mut pack, "ember", "cinder_wastes", cinder_biome_def())
}

/// Auto-harvest entrypoint called by `marrow fuse --compile`.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    register_cinder_wastes(mut pack)
}

/// Builds the deterministic floating-isles terrain generator for Cinder Wastes.
pub fn cinder_gen_config(seed: u64) -> worldgen.GenConfig {
    let cfg: worldgen.GenConfig = worldgen.preset_floating_isles_demo(seed)
    cfg.dim_hash = content.id_hash("ember", "cinder_wastes")
    cfg.trees.clear()
    cfg
}

/// Builds the portal rule connecting Overworld (1x) to Cinder Wastes (4x).
pub fn cinder_portal_spec() -> portal.PortalSpec {
    let spec: portal.PortalSpec = portal.PortalSpec.default(
        PORTAL_ID_CINDER,
        DIM_OVERWORLD,
        DIM_CINDER_WASTES,
    )
    spec.require_corners = true
    spec.src_scale = 1.0f64
    spec.dst_scale = 4.0f64
    spec.charge_ticks = 60u16
    spec.cooldown_ticks = 10u16
    spec
}

/// Converts an Overworld (x, z) position into its scaled Cinder Wastes target.
pub fn to_cinder_coords(x: f64, z: f64) -> (f64, f64) {
    let spec: portal.PortalSpec = cinder_portal_spec()
    portal.scale_coords(x, z, spec.src_scale, spec.dst_scale, portal.DEFAULT_BORDER_HALF)
}
```

:::details Show manifest, package.blood, and cinder_wastes_tests.blood
```blood title="ember/marrow.blood, package.blood, and cinder_wastes_tests.blood"
// ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["1.21.1", "26.1.2"]
    caps: [.Assets, .Gen, .WorldRead, .WorldWrite]
    // .ChunkGen runs in SimHost only on 1.21.1 / 26.1.2 (planned for VLatest).
    hooks: [.Init, .ChunkGen, .ServerTick]
    deps: []
}

// ember/package.blood
Package {
    name: "ember"
    caps: []
    unloaded: ["examples/ember/marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "content", caps: [] },
        Dep { name: "portal", caps: [] },
        Dep { name: "worldgen", caps: [] },
    ]
}

// ember/cinder_wastes_tests.blood
namespace ember

priv fn make_cinder_frame() -> Vec<u8> {
    // 4x5 slice enclosing a hollow 2x3 interior at u in 1..3, y in 1..4.
    let grid: Vec<u8> = Vec.filled<u8>(20u64, portal.CELL_AIR)
    let y: u32 = 0u32
    while y < 5u32 {
        let u: u32 = 0u32
        while u < 4u32 {
            if u == 0u32 || u == 3u32 || y == 0u32 || y == 4u32 {
                grid[portal.slice_index(u, y, 4u32)] = portal.CELL_FRAME
            }
            u += 1u32
        }
        y += 1u32
    }
    grid
}

test "cinder portal matches 2x3 frame, scales 4:1, and triggers after 60 ticks" {
    let spec: portal.PortalSpec = cinder_portal_spec()
    let grid: Vec<u8> = make_cinder_frame()
    let m: portal.PortalMatch = portal.match_frame_slice(
        grid.view_of(), 4u32, 5u32, 1u32, 1u32, spec, portal.Axis.X,
    )
    assert m.valid && m.width == 2u8 && m.height == 3u8

    // Overworld (800, -400) maps to Cinder Wastes (200, -100) at 1:4 scale.
    let (dx, dz) = to_cinder_coords(800.0f64, -400.0f64)
    assert std.f64.abs(dx - 200.0f64) < 0.001f64
    assert std.f64.abs(dz + 100.0f64) < 0.001f64

    // Register portal in spatial cache and step rider timer to ignition.
    let cache: portal.PortalCache = portal.PortalCache.new()
    let rec: portal.PortalRecord = portal.PortalRecord {
        id: 1u32, spec_id: PORTAL_ID_CINDER, dim: DIM_CINDER_WASTES
        axis: portal.Axis.X, x: 200i32, y: 64i32, z: -100i32
        width: 2u8, height: 3u8
    }
    assert portal.PortalCache.insert(mut cache, rec)

    let rider: portal.PortalRider = portal.PortalRider.new()
    let fired: bool = false
    let t: u32 = 0u32
    while t < 60u32 {
        fired = portal.step_rider(mut rider, true, PORTAL_ID_CINDER, 60u16, 10u16, false)
        t += 1u32
    }
    assert fired
}
```
:::

> [!NOTE] Matching portals inside a chunk
> When you already have a `worldgen.ChunkWork`, call `worldgen.match_portal_in_chunk` to avoid copying the slice yourself. Use `portal.find_safe_pad` at the destination to locate a solid 3D landing spot with headroom.

## 3. Test and bundle into pack.clot {#bundle}

Verify frame matching, scaling, and the charge timer, then fuse and compile `ember` (or a parent `mods/` folder) into `pack.clot` with `marrow.lock` v2 (`blake3_hex`). For persistent cross-dimension block pools and per-face I/O across portals, use `world_pool.WorldPool` (`DimPos` + generational `WorldHandle`) and `world_pool.SidePortTable`.

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json
```

## 4. Ignite and step through headlessly {#capture}

Start standalone vanilla Minecraft (`1.21.1` or `26.1.2`) with `--seed 0x6D6172726F77 --agent --headless`. Build a 4x5 blackstone frame, ignite it, start a `fixed_step` clip via `POST /record/start`, and walk inside.

:::tabs
```sh label="marrow drive"
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
marrow drive act '{"type":"cmd","text":"/fill -1 64 4 2 68 4 minecraft:polished_blackstone hollow"}'
marrow drive goto 0 64 1
marrow drive look 0 -7
marrow drive interact 0 65 4
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"portal-rust.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive goto 0 64 4
marrow drive wait --frames 180
marrow drive shot --stage final -o portal-rust.png
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
```

```json label="marrow mcp (stdio JSON-RPC)"
[
  { "name": "mc_act", "arguments": { "type": "cmd", "text": "/execute in ember:cinder_wastes run tp @p 0 72 0" } },
  { "name": "mc_wait", "arguments": { "frames": 30 } },
  { "name": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

## 5. Shift the fog color on save {#tweak}

Keep `marrow dev ember` running. Change `CINDER_FOG_RGBA` from rust red (`0x8F2D1AFF`) to ash violet (`0x4B1D52FF`), save, and re-run the exact same script at `--seed 0x6D6172726F77`.

```blood title=ember/cinder_wastes.blood
// Before:
// pub const CINDER_FOG_RGBA: u32 = 0x8F2D1AFFu32

// After:
pub const CINDER_FOG_RGBA: u32 = 0x4B1D52FFu32
```

```sh title=Terminal
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"portal-violet.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive goto 0 64 4
marrow drive wait --frames 180
marrow drive shot --stage final -o portal-violet.png
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
marrow diff-png portal-rust.png portal-violet.png --out-diff portal-diff.png
```

## 6. Compare both transition clips {#compare}

Both clips share `--seed 0x6D6172726F77`, `fixed_step` pacing, and the exact same floating island layout. Only the Cinder Wastes fog tint changes.

:::compare
![Before · Rust red fog](/media/docs/first-dimension-compare-before.webm)

![After · Ash violet fog](/media/docs/first-dimension-compare-after.webm)
:::

Same portal transition with rust-red versus ash-violet Cinder Wastes fog.
