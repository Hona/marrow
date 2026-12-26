---
title: Recipes & loot
description: Add crafting, smelting, and #c:ingots tag recipes with marrow/craft plus a weighted LootTable with Fortune and Silk Touch, test 1,000 deterministic rolls, inspect in JEI with R and U, add a bonus drop on save, and compare.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Register three recipes (shaped crafting, furnace smelting, and a `#c:ingots` tag recipe) in `craft.RecipeIndex`, plus a weighted `content.LootTable` for `ember:emberite_ore` with Fortune and Silk Touch. Run `1,000` deterministic rolls in `marrow test`, inspect in-game with JEI `R` and `U`, add a bonus drop on save, and compare.

## 1. Where every file lives {#files}

Keep tags and recipes in `ember/recipes.blood`, ore drops in `ember/loot.blood`, and the 1,000-roll check in `ember/recipes_loot_tests.blood`.

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets]`)
  - `package.blood` Depends on `marrow`, `content`, `resource`, and `craft`
  - `recipes.blood` `#c:ingots` tag store plus crafting and smelting recipes
  - `loot.blood` Weighted `LootTable` with Fortune and Silk Touch pools
  - `recipes_loot_tests.blood` Tag lookup and 1,000-roll deterministic loot tests
  - `assets/ember/`
    - `textures/item/ember_dust.png` 16x16 dust sprite
    - `textures/item/ember_frame.png` 16x16 frame sprite
    - `textures/item/ember_core.png` 16x16 bonus drop sprite
    - `lang/en_us.json` English display names
:::

## 2. Add crafting, smelting, and tag recipes {#recipes}

`craft.TagStore` flattens nested subtags into sorted CSR arrays with cycle safety. `craft.RecipeIndex` indexes every recipe for reverse lookup and trigram search. For compiled `.clot` packs, `packages/game/datapack` emits `MTAG` CSR tags into slot 10, `MRCP` v2 (`MRC2`) recipe graphs with `1.21.1 -> 26.1.2` ingredient normalization, `neoforge:conditions` evaluation, and reverse-CSR lookup into slot 11, `MMDL` v1 model/blockstate descriptors into slot 12, and `MLOC` v2 locales into slot 13. Alongside slot 10 `MCNT` tables, `packages/game/content` stores trailing `MSH2` multi-box voxel shapes and the `MBSP` `TBL_STATE_PROP` index pool. Marrow's unofficial JEI port queries these exact indexes when you press `R` (Recipes) or `U` (Uses).

```blood title=ember/recipes.blood
namespace ember

/// Recipe ID for smelting `ember:emberite_ore` into `ember:ingot`.
pub const RECIPE_SMELT_ORE: u32 = 1u32

/// Recipe ID for crafting `ember:ember_pickaxe`.
pub const RECIPE_CRAFT_PICKAXE: u32 = 2u32

/// Recipe ID for crafting `ember:ember_frame` from any `#c:ingots` item.
pub const RECIPE_TAG_FRAME: u32 = 3u32

/// Canonical tag ID for `#c:ingots`.
pub fn tag_ingots_id() -> u64 {
    content.id_hash("c", "ingots")
}

/// Canonical tag ID for the nested `#c:ingots/ember` subtag.
pub fn tag_ember_ingots_id() -> u64 {
    content.id_hash("c", "ingots/ember")
}

/// Helper returning a plain item `ResourceKey` for a numeric item ID.
pub fn item_key(id: u32) -> resource.ResourceKey {
    resource.key_new(resource.ResourceKind.Item, id, 0u32)
}

/// Builds the tag store linking `#c:ingots/ember` and iron ingots under `#c:ingots`.
pub fn build_tags() -> craft.TagStore {
    let tags: craft.TagStore = craft.TagStore.new()
    craft.TagStore.add_member(mut tags, tag_ember_ingots_id(), item_key(2u32).bits)
    craft.TagStore.add_subtag(mut tags, tag_ingots_id(), tag_ember_ingots_id())
    craft.TagStore.add_member(mut tags, tag_ingots_id(), item_key(100u32).bits)
    craft.TagStore.build(mut tags)
    tags
}

/// Builds the indexed smelting, shaped, and `#c:ingots` tag recipes.
pub fn build_recipes() -> craft.RecipeIndex {
    let ore: u64 = item_key(1u32).bits
    let ingot: u64 = item_key(2u32).bits
    let stick: u64 = item_key(101u32).bits
    let dust: u64 = item_key(3u32).bits
    let pickaxe: u64 = item_key(12u32).bits
    let frame: u64 = item_key(14u32).bits

    let idx: craft.RecipeIndex = craft.RecipeIndex.new()

    let smelt_in: [craft.Ingredient; 1] = [craft.Ingredient.item(ore, 1i64)]
    let smelt_out: [craft.Output; 1] = [craft.Output.guaranteed(ingot, 1i64)]
    let _: u32 = craft.RecipeIndex.add_recipe(
        mut idx,
        RECIPE_SMELT_ORE,
        craft.RecipeKind.Smelting,
        0u32,
        200u32,
        0i64,
        0i16,
        smelt_in,
        smelt_out,
        "Emberite Ingot",
    )

    let pick_in: [craft.Ingredient; 2] = [
        craft.Ingredient.item(ingot, 3i64),
        craft.Ingredient.item(stick, 2i64),
    ]
    let pick_out: [craft.Output; 1] = [craft.Output.guaranteed(pickaxe, 1i64)]
    let _: u32 = craft.RecipeIndex.add_simple(
        mut idx,
        RECIPE_CRAFT_PICKAXE,
        craft.RecipeKind.Shaped,
        pick_in,
        pick_out,
        "Ember Pickaxe",
    )

    let frame_in: [craft.Ingredient; 2] = [
        craft.Ingredient.tag(tag_ingots_id(), 4i64),
        craft.Ingredient.item(dust, 1i64),
    ]
    let frame_out: [craft.Output; 1] = [craft.Output.guaranteed(frame, 1i64)]
    let _: u32 = craft.RecipeIndex.add_simple(
        mut idx,
        RECIPE_TAG_FRAME,
        craft.RecipeKind.Shaped,
        frame_in,
        frame_out,
        "Ember Frame",
    )

    craft.RecipeIndex.build(mut idx)
    idx
}
```

### Gate vanilla recipes on populated tags {#conditions}

For optional cross-mod datapack recipes under `data/<ns>/recipe/`, add a root `marrow:conditions` array with `marrow:tag_not_empty` (Minecraft `26.4.1+`). It works on any vanilla recipe type (`crafting_shaped`, `crafting_shapeless`, `smelting`, `blasting`, `stonecutting`, `smithing_transform`, and others) without converting the recipe to `marrow:custom_crafting`.

```json title=ember/data/ember/recipe/constantan_frame.json
{
  "type": "minecraft:crafting_shaped",
  "marrow:conditions": [
    { "type": "marrow:tag_not_empty", "tag": "c:ingots/constantan" }
  ],
  "category": "misc",
  "pattern": ["#", "|"],
  "key": {
    "#": "#c:ingots/constantan",
    "|": "minecraft:stick"
  },
  "result": { "id": "ember:ember_frame" }
}
```

- **Schema:** `marrow:conditions` takes 1 to 64 objects. Each object accepts only `type` (`"marrow:tag_not_empty"`) and `tag` (an explicit lowercase `ns:path`, with one optional leading `#`). Malformed entries, unknown condition types, unknown fields, and loader-namespaced IDs (`forge:`, `neoforge:`, `fabric:`, `quilt:`) fail closed in `marrow fuse`, `VirtualPackV2`, and server recipe loading.
- **When all tags are non-empty:** Marrow strips `marrow:conditions` and loads the normal vanilla recipe with zero FFM overhead, including across integrated servers, dedicated servers, stacked `marrow_layers/<k>`, and `/reload`.
- **When any tag is missing or empty:** Marrow silently replaces the recipe with an inactive special recipe (no `can't be placed due to empty ingredients` warning, no `unloaded_server_data` entry, and hidden from the recipe book and JEI). The recipe key stays bound in `minecraft:recipe`, so `minecraft:recipe_unlocked` advancements referencing it still load without errors when the tag file exists.

### Ship an optional data pack {#optional-data-packs}

To bundle alternate recipes, loot tables, tags, advancements, or functions that stay off until a player or server owner enables them, list each folder name in `marrow.blood` under `data_packs` and place its files in `resourcepacks/<name>/` with its own `pack.mcmeta`.

```blood title=ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["26.4.1"]
    caps: []
    hooks: []
    data_packs: ["hard"]
}
```

```json title=ember/resourcepacks/hard/pack.mcmeta
{
  "pack": {
    "min_format": 129,
    "max_format": 129,
    "description": "Harder Ember recipes"
  },
  "marrow": {
    "title": "Ember: Hard Recipes"
  }
}
```

- **Layout and isolation:** Each declared `resourcepacks/<name>/` folder holds `pack.mcmeta`, an optional `pack.png`, and `data/<ns>/...` (no `assets/`, symlinks, or junctions). `marrow fuse` stores it under `marrow_datapacks/<mod>/<name>/` in `SECT_ASSET_VFS` and never merges it into always-on `data/`, `marrow_layers/`, or client `marrow_packs/`. Two mods can both declare `"hard"` without colliding.
- **Off by default on integrated and dedicated servers:** Marrow offers each pack to the server `PackRepository` as `<mod>/<name>` with `required = false`, default position `TOP`, and auto-enable disabled. It shows up in `/datapack list available` and the Create World Data Packs screen; enable it with `/datapack enable "ember/hard"` (or disable it with `/datapack disable "ember/hard"`).
- **Validation and metadata:** Declare up to `32` unique names per mod (`1..=64` bytes, lowercase `[a-z0-9_.-]+`, no leading or trailing `.`, no `..`, and no Windows reserved device-name stems). Non-empty `data_packs` is rejected on `side: .Client` and on reserved mod IDs (`file`, `marrow`, `minecraft`). In `pack.mcmeta`, `"pack"` must be a JSON object; the optional `"marrow"` object accepts only `"title"` (defaults to `<mod>/<name>`) and `"activation": "optional"`.
- **Same `SERVER_DATA` rules:** `VirtualPackV2` applies the same `SERVER_DATA` filtering to every optional data pack in isolation (blocking loader-only `forge`/`neoforge` and `c/data_maps` paths, custom non-vanilla registry/worldgen codecs, unresolved `placed_feature` references, unsupported recipes/loot/advancement triggers, cascaded child advancements, and `.mcfunction` files outside `data/<ns>/function/` or with invalid UTF-8) without affecting `marrow:virtual` or sibling packs.

## 3. Build a weighted loot table {#loot}

`content.LootTable` stores flat pools and entries rolled via SplitMix64 with zero heap allocations. Chances use basis points (`10000` = 100%). `LOOT_FLAG_FORTUNE_ORE` applies the vanilla ore multiplier when `silk` is `false`, while `LOOT_FLAG_SILK_ONLY` drops the intact ore block.

```blood title=ember/loot.blood
namespace ember

/// Bonus Ember Core drop chance in basis points (0 = off, 2500 = 25%).
pub const BONUS_CORE_CHANCE_BPS: u16 = 0u16

/// Builds the weighted loot table for `ember:emberite_ore`.
pub fn build_ore_loot() -> content.LootTable {
    let table: content.LootTable = content.LootTable.new()

    // Pool 0: normal mine (80% raw emberite, 20% ember dust), scaled by Fortune.
    let no_silk_fortune: u32 = content.LOOT_FLAG_NO_SILK | content.LOOT_FLAG_FORTUNE_ORE
    let main_entries: [content.LootEntry; 2] = [
        content.LootEntry {
            item_id: 4u32
            weight: 80u32
            min_count: 1u32
            max_count: 1u32
            flags: no_silk_fortune
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
        content.LootEntry {
            item_id: 3u32
            weight: 20u32
            min_count: 1u32
            max_count: 2u32
            flags: no_silk_fortune
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
    ]
    content.LootTable.add_pool(mut table, 1u32, 1u32, 0.0f32, main_entries)

    // Pool 1: Silk Touch returns the ore block itself.
    let silk_entries: [content.LootEntry; 1] = [
        content.LootEntry {
            item_id: 1u32
            weight: 1u32
            min_count: 1u32
            max_count: 1u32
            flags: content.LOOT_FLAG_SILK_ONLY
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
    ]
    content.LootTable.add_pool(mut table, 1u32, 1u32, 0.0f32, silk_entries)

    // Pool 2: optional bonus Ember Core drop (enabled by raising BONUS_CORE_CHANCE_BPS).
    if BONUS_CORE_CHANCE_BPS > 0u16 {
        let bonus_entries: [content.LootEntry; 1] = [
            content.LootEntry {
                item_id: 15u32
                weight: 1u32
                min_count: 1u32
                max_count: 1u32
                flags: content.LOOT_FLAG_NO_SILK
                chance_bps: BONUS_CORE_CHANCE_BPS
            },
        ]
        content.LootTable.add_pool(mut table, 1u32, 1u32, 0.0f32, bonus_entries)
    }

    table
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
        Dep { name: "resource", caps: [] },
        Dep { name: "craft", caps: [] }
    ]
}

// ember/assets/ember/lang/en_us.json
// {
//   "item.ember.ember_dust": "Ember Dust",
//   "item.ember.ember_frame": "Ember Frame",
//   "item.ember.ember_core": "Ember Core"
// }
```
:::

## 4. Run 1,000 deterministic rolls and fuse {#test}

Check reverse recipe lookups for both `R` and `U`, then roll the ore table 1,000 times with sequential seeds starting at `0x6D6172726F77`. Verify replay equality, Fortune III gain, and 100% Silk Touch accuracy.

```blood title=ember/recipes_loot_tests.blood
namespace ember

priv fn sum_rolls(table: content.LootTable, fortune: u8, silk: bool, target_id: u32) -> u64 {
    let ids: [u32; 8] = [0u32; 8]
    let cnts: [u32; 8] = [0u32; 8]
    let total: u64 = 0u64
    let i: u64 = 0u64
    while i < 1000u64 {
        let n: u32 = content.roll_loot(table, 0x6D6172726F77u64 + i, fortune, silk, 0.0f32, 0.0f32, mut ids, mut cnts)
        let j: u32 = 0u32
        while j < n {
            if target_id == 0u32 || ids[j.to_u64()] == target_id {
                total += cnts[j.to_u64()].to_u64()
            }
            j += 1u32
        }
        i += 1u64
    }
    total
}

test "tags and reverse recipe lookups match JEI R and U" {
    let tags: craft.TagStore = build_tags()
    let idx: craft.RecipeIndex = build_recipes()
    let out: Vec<u32> = Vec.new<u32>()

    assert craft.TagStore.has(tags, tag_ingots_id(), item_key(2u32).bits)
    assert craft.TagStore.has(tags, tag_ingots_id(), item_key(100u32).bits)

    assert craft.RecipeIndex.recipes_producing(idx, item_key(2u32).bits, mut out) == 1u32
    assert craft.RecipeIndex.recipes_using(idx, item_key(100u32).bits, tags, mut out) == 1u32
    assert craft.RecipeIndex.recipes_using(idx, item_key(2u32).bits, tags, mut out) == 2u32
}

test "1,000 loot rolls are deterministic with Fortune and Silk Touch" {
    let table: content.LootTable = build_ore_loot()
    let base: u64 = sum_rolls(table, 0u8, false, 0u32)
    let replay: u64 = sum_rolls(table, 0u8, false, 0u32)
    let fortune3: u64 = sum_rolls(table, 3u8, false, 0u32)
    let silk_ores: u64 = sum_rolls(table, 0u8, true, 1u32)

    assert base == replay
    assert base >= 1000u64
    assert fortune3 > base
    assert silk_ores == 1000u64
}
```

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
```

## 5. Inspect in-game with JEI R and U {#drive}

Open your inventory, press `R` over `ember:ember_frame` to confirm the `#c:ingots` recipe, and press `U` over an iron ingot to see `Ember Frame` appear automatically. Then mine an ore block at `0,64,2` to save the baseline shot.

:::tabs
```sh label="CLI (marrow drive)"
marrow drive act '{"type":"key","key":"E"}'
marrow drive act '{"type":"key","key":"R"}'
marrow drive tree
marrow drive wait --frames 4
marrow drive shot --stage ui -o jei-recipes.png
marrow drive act '{"type":"key","key":"U"}'
marrow drive wait --frames 4
marrow drive shot --stage ui -o jei-uses.png
marrow drive act '{"type":"key","key":"Escape"}'
marrow drive cmd "/setblock 0 64 2 ember:emberite_ore"
marrow drive act '{"type":"dig","pos":[0,64,2],"face":"up"}'
marrow drive wait --frames 10
marrow drive shot --stage final -o loot-base.png
```

```json label="MCP (marrow mcp)"
[
  { "tool": "mc_act", "arguments": { "type": "key", "key": "E" } },
  { "tool": "mc_act", "arguments": { "type": "key", "key": "R" } },
  { "tool": "mc_wait", "arguments": { "frames": 4 } },
  { "tool": "mc_tree", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "ui" } }
]
```
:::

## 6. Add a bonus drop on save and compare {#tweak}

With `marrow dev ember --game-dir ./run` running, change `BONUS_CORE_CHANCE_BPS` from `0u16` to `2500u16` (25% chance) and save. Re-run `marrow test ember`, replay the `--seed 0x6D6172726F77` break, and diff both shots.

```blood title="ember/loot.blood (line 4)"
// Before:
// pub const BONUS_CORE_CHANCE_BPS: u16 = 0u16
// After:
pub const BONUS_CORE_CHANCE_BPS: u16 = 2500u16
```

```sh title=Terminal
marrow test ember
marrow drive cmd "/setblock 0 64 2 ember:emberite_ore"
marrow drive act '{"type":"dig","pos":[0,64,2],"face":"up"}'
marrow drive wait --frames 10
marrow drive shot --stage final -o loot-bonus.png
marrow diff-png loot-base.png loot-bonus.png --out-diff loot-diff.png
```

:::compare
![Before · Base table](/media/docs/first-recipe-loot-compare-before.webp)

![After · Bonus core (25%)](/media/docs/first-recipe-loot-compare-after.webp)
:::

Same seed, pickaxe, and camera angle. Only BONUS_CORE_CHANCE_BPS changed.
