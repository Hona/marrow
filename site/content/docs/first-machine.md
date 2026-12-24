---
title: Your first machine & network
description: Build the Ember Forge using marrow/resource, marrow/craft, and marrow/graph, with no hardcoded machine enums. Tune speed and compare.
---

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

**Goal:** Build the **Ember Forge**, a block that smelts raw iron into ember ingots using power, and link two blocks into a chunk-safe network. Marrow **never** hardcodes machine names or enums. Compose your own blocks from `marrow/resource`, `marrow/craft`, and `marrow/graph`.

## 1. Where every file lives {#files}

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets, .Machine]`)
  - `package.blood` Depends on `marrow`, `resource`, `craft`, `graph`
  - `forge.blood` Resource keys, recipe index, and `GridManager` link
  - `assets/ember/`
    - `textures/block/forge_front_off.png` 16×16 front face texture
    - `models/block/forge.json` Orientable block model
    - `blockstates/forge.json` Facing + lit variants
:::

## 2. Register the recipe and connect two nodes {#code}

`graph.GridManager` stores every machine in flat chunk-bucketed arrays keyed by packed 64-bit coordinates. When a chunk unloads, its subgraph sleeps cleanly without losing inventory or splitting the network. For multi-dimension machines with per-face I/O, pair `world_pool.WorldPool` (generational sparse-set `WorldHandle` and `DimPos` index) with `world_pool.SidePortTable` (lockstep `[u8; 6]` transfer mode, kind mask, channel, separate `wrench_disabled` flag, and redstone mode). See [Saved world data](first-save-data.md) for `MTLV` v1 persistence and [Resources & canonical units](resources-and-units.md).

```blood title=ember/forge.blood
namespace ember

/// Mod-defined numeric tag identifying our Ember Forge machine type.
pub const KIND_EMBER_FORGE: u32 = 1u32
/// Ticks required to smelt one ember ingot (change from 200 to 80 to overclock).
pub const FORGE_DURATION_TICKS: u32 = 200u32

/// Registers the Ember Forge recipe in a `craft.RecipeIndex`.
pub fn build_recipes() -> craft.RecipeIndex {
    let raw_iron = resource.key_new(resource.ResourceKind.Item, 200u32, 0u32)
    let ember_ingot = resource.key_new(resource.ResourceKind.Item, 201u32, 0u32)

    let idx = craft.RecipeIndex.new()
    let _r = idx.add_recipe(
        1u32,
        craft.RecipeKind.Processing,
        KIND_EMBER_FORGE,
        FORGE_DURATION_TICKS,
        4_000i64,
        0i16,
        [craft.Ingredient.item(raw_iron.bits, 1i64)],
        [craft.Output.guaranteed(ember_ingot.bits, 1i64)],
        "Ember Ingot",
    )
    idx.build()
    idx
}

/// Connects an Ember Forge at `(0, 64, 0)` to a neighbor buffer at `(1, 64, 0)`.
pub fn wire_forge_pair() -> (graph.GridManager, u32, u32) {
    let grid = graph.GridManager.new(64u64)
    let p_forge = graph.pack_pos(0i32, 64i32, 0i32)
    let p_chest = graph.pack_pos(1i32, 64i32, 0i32)
    let n_forge = grid.add_node(0i32, p_forge, KIND_EMBER_FORGE)
    let n_chest = grid.add_node(0i32, p_chest, 2u32)
    let _linked = grid.add_edge(n_forge, n_chest, 1_000u32, 0u16)
    let _rebuilt = grid.rebuild_if_dirty()
    (grid, n_forge, n_chest)
}
```

:::details Show unit test checking connectivity & inventory insert
```blood title=ember/forge_tests.blood
namespace ember

test "forge connects to neighbor and accepts raw iron" {
    let (grid, a, b) = wire_forge_pair()
    assert grid.same_component(a, b)

    let inv = resource.Inventory.new(2u64, 64i64)
    let raw_iron = resource.key_new(resource.ResourceKind.Item, 200u32, 0u32)
    let added = inv.insert(raw_iron, 16i64, false)
    assert added == 16i64
    assert inv.count_of(raw_iron, false) == 16i64

    let recipes = build_recipes()
    assert recipes.recipe_count() == 1u32
}
```
:::

## 3. Place, feed, and inspect headlessly {#drive}

Fuse the mod, place both blocks side by side, feed raw iron into the forge, inspect the live state, and record 120 fixed-step frames.

```sh title=Terminal
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
marrow fuse --compile ember -o pack.clot
marrow drive cmd "/setblock 0 64 2 ember:forge"
marrow drive cmd "/setblock 1 64 2 minecraft:chest"
marrow drive interact 0 64 2
marrow drive state
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"forge-200t.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 120
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
```

## 4. Tweak processing speed and compare {#tweak}

Change `FORGE_DURATION_TICKS` from `200u32` (10 seconds) to `80u32` (4 seconds), save, and replay the exact same 120-frame capture with `--seed 0x6D6172726F77` to verify the progress bar and output transfer side by side.

:::compare
![Before · 200 ticks](/media/docs/first-machine-compare-before.webm)

![After · 80 ticks](/media/docs/first-machine-compare-after.webm)
:::

Same seed, placement, and input stack. Only FORGE_DURATION_TICKS changed.
