---
title: Fluids & gas
description: Add Molten Ember fluid and Ash Steam chemical gas using 81,000 units per Bucket, store both in a tank with zero rounding drift, fill and drain headlessly, tweak the tint color, and compare.
---

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

**Goal:** Add **Molten Ember** (`ember:molten_ember`) as a fluid and **Ash Steam** (`ember:ash_steam`) as a chemical gas. Store both inside a 16-bucket `resource.Inventory` tank using `81,000` units per Bucket (`1 mB = 81`). Fill and drain headlessly, capture a tank-fill shot, tweak the fluid tint on save, and compare.

| Measure | Internal units (i64) | Why it stays exact |
|---|---|---|
| 1 Bucket (1 B) | `81,000` | Matches `1,000 mB` |
| 1 Bottle (1/3 B) | `27,000` | Three bottles equal one bucket exactly |
| 1 Ingot (1/9 B) | `9,000` | Nine ingots equal one bucket exactly |
| 1 Nugget (1/81 B) | `1,000` | Eighty-one nuggets leave zero remainder |
| 1 mB (1/1,000 B) | `81` | Clean integer millibucket step |

## 1. Where every file lives {#files}

Put the fluid and chemical definitions plus tank helpers in `ember/fluids.blood`, keyed with `content.CanonicalKey` (`RES_KIND_FLUID`, `RES_KIND_CHEMICAL`). Still and flowing textures sit under `assets/ember/textures/block/`. See [Resources & canonical units](resources-and-units.md) for the `81,000` units-per-bucket contract.

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets]`)
  - `package.blood` Depends on `marrow`, `content`, and `resource`
  - `fluids.blood` `FluidDef`, `ChemicalDef`, keys, and tank helpers
  - `fluids_tests.blood` Zero-drift split, dry-run, and overflow tests
  - `assets/ember/`
    - `textures/block/molten_ember_still.png` 16x16 animated still strip
    - `textures/block/molten_ember_flow.png` 32x32 animated flow strip
    - `textures/block/ash_steam_still.png` 16x16 pale steam strip
    - `textures/item/molten_ember_bucket.png` 16x16 bucket sprite
    - `lang/en_us.json` Display names for fluid and gas
:::

## 2. Define the fluid, chemical, and tank {#define}

Fluids live in `TBL_FLUID` (`content.FluidDef`, 56 bytes) and gases live in `TBL_CHEMICAL` (`content.ChemicalDef`, 48 bytes) with `content.CHEM_GAS`. Both share one `resource.Inventory` at runtime via `ResourceKind.Fluid` and `ResourceKind.Chemical`.

```blood title=ember/fluids.blood
namespace ember

/// Tint color for Molten Ember (0xRRGGBBAA). Edit this line to recolor.
pub const MOLTEN_TINT: u32 = 0xFF5A1FFFu32

/// Tint color for Ash Steam (0xRRGGBBAA).
pub const ASH_STEAM_TINT: u32 = 0xB8C0CCFFu32

/// Canonical fluid and chemical units per millibucket.
pub const UNITS_PER_MB: i64 = 81i64

/// Canonical fluid and chemical units per bucket (1,000 mB).
pub const UNITS_PER_BUCKET: i64 = 81_000i64

/// Capacity of each tank chamber (16 buckets = 1,296,000 units).
pub const TANK_CAP_UNITS: i64 = 16i64 * UNITS_PER_BUCKET

/// Tank slot index storing liquid Molten Ember.
pub const SLOT_LIQUID: u64 = 0u64

/// Tank slot index storing gaseous Ash Steam.
pub const SLOT_GAS: u64 = 1u64

/// Returns the canonical resource key for `ember:molten_ember`.
pub fn molten_ember_key() -> resource.ResourceKey {
    resource.key_new(resource.ResourceKind.Fluid, 1u32, 0u32)
}

/// Returns the canonical resource key for `ember:ash_steam`.
pub fn ash_steam_key() -> resource.ResourceKey {
    resource.key_new(resource.ResourceKind.Chemical, 1u32, 0u32)
}

/// Builds the 56-byte `FluidDef` for `ember:molten_ember` (1,300 K).
pub fn molten_ember_def() -> content.FluidDef {
    content.FluidDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        color_rgba: MOLTEN_TINT
        density: 3000i32
        viscosity: 4000u32
        temp_mk: 1_300_000u32
        luminosity: 15u8
        is_gas: false
        flags: 0u32
        block_id: 20u32
        bucket_id: 21u32
        tex_still_id: 20u32
        tex_flow_id: 21u32
    }
}

/// Builds the 48-byte `ChemicalDef` for `ember:ash_steam`.
pub fn ash_steam_def() -> content.ChemicalDef {
    content.ChemicalDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        color_rgba: ASH_STEAM_TINT
        kind: content.CHEM_GAS
        radioactivity_usv: 0.0f32
        fuel_burn_ticks: 0u32
        energy_per_mb: 0u64
        coolant_heat_cap: 1.85f32
        flags: 0u32
    }
}

/// Registers both definitions into a fused content pack.
pub fn register_fluids(mut pack: content.ContentPackBuilder) {
    content.ContentPackBuilder.add_fluid(mut pack, "ember", "molten_ember", molten_ember_def())
    content.ContentPackBuilder.add_chemical(mut pack, "ember", "ash_steam", ash_steam_def())
}

/// Auto-harvest entrypoint called by `marrow fuse --compile`.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    register_fluids(mut pack)
}

/// Allocates a 2-slot tank capped at 16 buckets per chamber.
pub fn new_ember_tank() -> resource.Inventory {
    resource.Inventory.new(2u64, TANK_CAP_UNITS)
}

/// Inserts up to `units` into `slot`. Pass `simulate: true` for a dry run.
pub fn fill_tank(
    mut tank: resource.Inventory,
    slot: u64,
    key: resource.ResourceKey,
    units: i64,
    simulate: bool,
) -> i64 {
    resource.Inventory.insert_at(mut tank, slot, key, units, simulate)
}

/// Drains up to `units` from `slot`. Pass `simulate: true` for a dry run.
pub fn drain_tank(
    mut tank: resource.Inventory,
    slot: u64,
    units: i64,
    simulate: bool,
) -> resource.ResourceStack {
    resource.Inventory.extract_at(mut tank, slot, units, simulate)
}
```

:::details Show package.blood & lang/en_us.json
```blood title="ember/package.blood & lang/en_us.json"
// ember/package.blood
Package {
    name: "ember"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "content", caps: [] },
        Dep { name: "resource", caps: [] }
    ]
}

// ember/assets/ember/lang/en_us.json
// {
//   "fluid.ember.molten_ember": "Molten Ember",
//   "chemical.ember.ash_steam": "Ash Steam",
//   "item.ember.molten_ember_bucket": "Molten Ember Bucket"
// }
```
:::

## 3. Test zero drift and fuse {#test}

Melt 81 nuggets into one bucket, drain three bottles, and confirm the tank lands on exact `0`. Also test `simulate: true` and overflow clamping.

```blood title=ember/fluids_tests.blood
namespace ember

test "81 nuggets minus 3 bottles leaves exact zero" {
    let tank: resource.Inventory = new_ember_tank()
    let molten: resource.ResourceKey = molten_ember_key()

    let i: u32 = 0u32
    while i < 81u32 {
        assert fill_tank(mut tank, SLOT_LIQUID, molten, 1_000i64, false) == 1_000i64
        i += 1u32
    }
    assert resource.Inventory.count_of(tank, molten, false) == UNITS_PER_BUCKET

    let b: u32 = 0u32
    while b < 3u32 {
        let out: resource.ResourceStack = drain_tank(mut tank, SLOT_LIQUID, 27_000i64, false)
        assert out.amount == 27_000i64
        b += 1u32
    }
    assert resource.Inventory.count_of(tank, molten, false) == 0i64
}

test "simulate does not mutate and fluid and gas stay isolated" {
    let tank: resource.Inventory = new_ember_tank()
    let steam: resource.ResourceKey = ash_steam_key()
    let twenty_buckets: i64 = 20i64 * UNITS_PER_BUCKET

    assert fill_tank(mut tank, SLOT_GAS, steam, twenty_buckets, true) == TANK_CAP_UNITS
    assert resource.Inventory.count_of(tank, steam, false) == 0i64

    assert fill_tank(mut tank, SLOT_GAS, steam, twenty_buckets, false) == TANK_CAP_UNITS
    assert resource.Inventory.count_of(tank, molten_ember_key(), false) == 0i64
}
```

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json
```

## 4. Fill, drain, and shoot headlessly {#drive}

Place a tank at `0,64,2` in a `--seed 0x6D6172726F77` world, fill it with Molten Ember, capture the screenshot, and inspect the live unit count before and after draining.

:::tabs
```sh label="CLI (marrow drive)"
marrow drive cmd "/setblock 0 64 2 ember:ember_tank"
marrow drive look 0 29
marrow drive act '{"type":"cmd","text":"/give @p ember:molten_ember_bucket 8"}'
marrow drive interact 0 64 2
marrow drive state
marrow drive wait --frames 6
marrow drive shot --stage final -o tank-orange.png
```

```json label="MCP (marrow mcp)"
[
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/give @p ember:molten_ember_bucket 8" } },
  { "tool": "mc_wait", "arguments": { "frames": 6 } },
  { "tool": "mc_state", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

![Molten Ember tank fill](/media/docs/first-fluid-gas-fill.webp)

Molten Ember tank gauge filled to 70%.

## 5. Tweak the tint color and compare {#tweak}

Run `marrow dev ember --game-dir ./run`. Swap `MOLTEN_TINT` from molten orange (`0xFF5A1FFFu32`) to soul cyan (`0x22D3EEFFu32`), save, and take a second shot from the same camera pose.

```blood title="ember/fluids.blood (line 4)"
// Before:
// pub const MOLTEN_TINT: u32 = 0xFF5A1FFFu32
// After:
pub const MOLTEN_TINT: u32 = 0x22D3EEFFu32
```

```sh title=Terminal
marrow drive wait --frames 6
marrow drive shot --stage final -o tank-cyan.png
marrow diff-png tank-orange.png tank-cyan.png --out-diff tank-diff.png
```

:::compare
![Before · Molten orange](/media/docs/first-fluid-gas-compare-before.webp)

![After · Soul cyan](/media/docs/first-fluid-gas-compare-after.webp)
:::

Same tank, fill level, and camera. Only MOLTEN_TINT changed.
