---
title: Coming from KubeJS & datapacks
description: Move from KubeJS scripts, JSON datapacks, and slow /reload stalls to typed Blood recipes, tags, loot tables, fast native reload via marrow dev, and in-memory marrow test checks.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

Modpack authors reach for KubeJS and datapacks because they want fast edits without setting up Gradle. Marrow gives you that same speed with compile-time checking and zero `/reload` freezes: edit a Blood recipe, tag, or loot table, hit save, use fast native reload via `marrow dev` (live E2E timing benchmark in progress), and verify 1,000 loot rolls or reverse recipe lookups with `marrow test` in milliseconds.

## At a glance

| In KubeJS / datapacks | In Marrow | Key difference |
|---|---|---|
| ServerEvents.recipes | `craft.RecipeIndex` | Type-checked; compiled with reverse lookups (`R`/`U`) and trigram search. |
| StartupEvents.registry | `content.ContentPackBuilder` | Packed into `MCNT` in `.clot` slot 10; no JS startup restart. |
| data/\<ns>/recipes/\*.json | `RecipeIndex.add_simple` / `add_recipe` | Supports shaped, shapeless, smelting, processing, smithing, and brewing. |
| data/\<ns>/tags/ & data/c/tags/ | `craft.TagStore` + `content.id_hash` | Cycle-safe nested subtags using the `#c:` convention; JSON also supported in `VirtualPack`. |
| data/\<ns>/loot_table/\*.json | `content.LootTable` + `LootEntry` | Deterministic SplitMix64 rolls with Fortune, Silk Touch, and basis-point chances. |
| Nested `interval_select` height/biome JSON | `marrow:grid` + `data/<ns>/marrow_worldgen/*.bin` | Compact, immutable `u8` / `i16_le` 2D density function; see [Biomes & ores](first-worldgen.md#grid). |
| /reload stalls | `marrow dev` (fast native reload) | Rebuilds and swaps only the changed mod without freezing the server. |
| Manual testing in-game | `marrow test` | Assert tags, recipes, and 1,000 deterministic loot rolls before launching. |

## 1. Recipes: ServerEvents.recipes and JSON to RecipeIndex {#recipes}

With KubeJS or JSON datapacks, a typo in an item key or field name only fails when you run `/reload`. In Marrow, `craft.RecipeIndex` builds an indexed table of recipes that compiles cleanly and powers instant reverse lookups (for example, `R` and `U` in Marrow's unofficial JEI port).

:::compare
```text label=KubeJS title=server_scripts/recipes.js
ServerEvents.recipes(event => {
  event.shaped("ember:ember_frame", [
    " I ",
    "IDI",
    " I "
  ], {
    I: "#c:ingots",
    D: "ember:ember_dust"
  });
  event.smelting("ember:ingot", "ember:emberite_ore");
});
```

```blood label=Marrow title=pack/recipes.blood
namespace mypack

/// Builds indexed smelting and #c:ingots crafting recipes.
pub fn build_pack_recipes() -> craft.RecipeIndex {
    let ore: u64 = resource.key_new(resource.ResourceKind.Item, 1u32, 0u32).bits
    let ingot: u64 = resource.key_new(resource.ResourceKind.Item, 2u32, 0u32).bits
    let dust: u64 = resource.key_new(resource.ResourceKind.Item, 3u32, 0u32).bits
    let frame: u64 = resource.key_new(resource.ResourceKind.Item, 14u32, 0u32).bits
    let tag_ingots: u64 = content.id_hash("c", "ingots")

    let idx: craft.RecipeIndex = craft.RecipeIndex.new()
    let _: u32 = craft.RecipeIndex.add_recipe(
        mut idx,
        1u32,
        craft.RecipeKind.Smelting,
        0u32,
        200u32,
        0i64,
        0i16,
        [craft.Ingredient.item(ore, 1i64)],
        [craft.Output.guaranteed(ingot, 1i64)],
        "Ember Ingot",
    )
    let _: u32 = craft.RecipeIndex.add_simple(
        mut idx,
        2u32,
        craft.RecipeKind.Shaped,
        [craft.Ingredient.tag(tag_ingots, 4i64), craft.Ingredient.item(dust, 1i64)],
        [craft.Output.guaranteed(frame, 1i64)],
        "Ember Frame",
    )
    craft.RecipeIndex.build(mut idx)
    idx
}
```
:::

:::details Show equivalent datapack JSON
```json title="In a datapack: data/ember/recipe/ingot_from_smelting.json"
{
  "type": "minecraft:smelting",
  "ingredient": { "item": "ember:emberite_ore" },
  "result": { "id": "ember:ingot" },
  "cookingtime": 200
}
```
:::

## 2. Custom items: StartupEvents.registry to ContentPackBuilder {#registry}

Need a glue item for a progression quest, like `mypack:alloy_plate`? Define an `ItemDef` in `content.ContentPackBuilder` instead of registering inside `startup_scripts/`.

:::compare
```text label=KubeJS title=startup_scripts/items.js
StartupEvents.registry("item", event => {
  event.create("mypack:alloy_plate").maxStackSize(64);
});
```

```blood label=Marrow title=pack/items.blood
namespace mypack

/// Registers a simple progression glue item into ContentPackBuilder.
pub fn register_pack_items(mut pack: content.ContentPackBuilder) {
    let plate: content.ItemDef = content.ItemDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        max_stack: 64u16
        durability: 0u32
        rarity: content.RARITY_COMMON
        category: content.ITEM_PLAIN
        attack_dmg: 0.0f32
        attack_speed: 0.0f32
        mining_speed: 0.0f32
        harvest_tier: 0u8
        enchantability: 0u16
        armor_slot: content.ARMOR_NONE
        armor_pts: 0.0f32
        toughness: 0.0f32
        knockback_res: 0.0f32
        energy_cap: 0u64
        nutrition: 0u16
        saturation: 0.0f32
        flags: 0u32
        block_id: 0u32
        model_id: 1u32
        tab_id: 0u32
    }
    content.ContentPackBuilder.add_item(mut pack, "mypack", "alloy_plate", plate)
}
```
:::

## 3. Tags and conventional data/c/tags/\*.json {#tags}

Marrow adopts the community `#c:` conventional tag namespace (`#c:ingots`, `#c:ingots/ember`, `#c:dusts`). `craft.TagStore` flattens nested subtags into sorted CSR arrays and safely ignores cycles.

:::compare
```json label=Datapack title=data/c/tags/item/ingots.json
{
  "replace": false,
  "values": [
    "minecraft:iron_ingot",
    "#c:ingots/ember"
  ]
}
```

```blood label=Marrow title=pack/tags.blood
namespace mypack

/// Builds the #c:ingots tag graph with a nested #c:ingots/ember subtag.
pub fn build_pack_tags() -> craft.TagStore {
    let tags: craft.TagStore = craft.TagStore.new()
    let ingots: u64 = content.id_hash("c", "ingots")
    let ember_ingots: u64 = content.id_hash("c", "ingots/ember")
    let iron: u64 = resource.key_new(resource.ResourceKind.Item, 100u32, 0u32).bits
    let ember: u64 = resource.key_new(resource.ResourceKind.Item, 2u32, 0u32).bits

    craft.TagStore.add_member(mut tags, ember_ingots, ember)
    craft.TagStore.add_subtag(mut tags, ingots, ember_ingots)
    craft.TagStore.add_member(mut tags, ingots, iron)
    craft.TagStore.build(mut tags)
    tags
}
```
:::

> [!NOTE] Using data/c/tags/*.json with VirtualPack
> `VirtualPack` inside the Marrow host serves both `assets/<ns>/...` and `data/<ns>/...` entries when present in `.clot` `SECT_ASSET_VFS`, so vanilla and datapack tag lookups follow standard `data/c/tags/*.json` paths. Today `marrow fuse` scans `assets/` automatically; declaring pack tags in `craft.TagStore` ensures `marrow test` and `RecipeIndex` verify them directly.

## 4. Loot tables: JSON to content.LootTable {#loot-tables}

Instead of deeply nested JSON conditions and functions, build a flat `content.LootTable`. Chances use integer basis points (`10000` = 100%, `2500` = 25%), and flags handle Fortune and Silk Touch cleanly with zero heap allocation during rolls.

:::compare
```json label=Datapack title=data/ember/loot_table/blocks/emberite_ore.json
{
  "type": "minecraft:block",
  "pools": [
    {
      "rolls": 1,
      "entries": [
        { "type": "minecraft:item", "name": "ember:raw_emberite", "weight": 80 },
        { "type": "minecraft:item", "name": "ember:ember_dust", "weight": 20 }
      ]
    }
  ]
}
```

```blood label=Marrow title=pack/loot.blood
namespace mypack

/// Builds a weighted ore loot table supporting Fortune and Silk Touch.
pub fn build_ore_loot() -> content.LootTable {
    let table: content.LootTable = content.LootTable.new()
    let normal: u32 = content.LOOT_FLAG_NO_SILK | content.LOOT_FLAG_FORTUNE_ORE
    let main_pool: [content.LootEntry; 2] = [
        content.LootEntry {
            item_id: 4u32
            weight: 80u32
            min_count: 1u32
            max_count: 1u32
            flags: normal
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
        content.LootEntry {
            item_id: 3u32
            weight: 20u32
            min_count: 1u32
            max_count: 2u32
            flags: normal
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
    ]
    let silk_pool: [content.LootEntry; 1] = [
        content.LootEntry {
            item_id: 1u32
            weight: 1u32
            min_count: 1u32
            max_count: 1u32
            flags: content.LOOT_FLAG_SILK_ONLY
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
    ]
    content.LootTable.add_pool(mut table, 1u32, 1u32, 0.0f32, main_pool)
    content.LootTable.add_pool(mut table, 1u32, 1u32, 0.0f32, silk_pool)
    table
}
```
:::

## 5. Skip /reload stalls with marrow dev and marrow test {#reload-and-test}

On a large modpack, `/reload` can freeze the server for several seconds while re-parsing thousands of JSON files and JS scripts. In Marrow, `marrow dev` provides fast native reload on save (live E2E timing benchmark in progress), and `marrow test` checks your tags, recipes, and deterministic loot tables in memory before you ever open Minecraft. `marrow fuse` merges overlapping `data/<ns>/tags/**/*.json` files additively and automatically embeds the `320` built-in `#c:` conventional tags from `datapack` (across block, item, entity type, fluid, and biome registries) when a mod's `marrow.blood` sets `include_c_tags: true`, its `import.bcfg` sets `include_c_tags = true`, or staged `data/` files reference `c:*` tags. Pass `--include-c-tags` to embed them even when no `c:*` reference is present.

```blood title="In Marrow: pack/tests.blood"
namespace mypack

test "tags, recipes, and Silk Touch loot match pack rules" {
    let tags: craft.TagStore = build_pack_tags()
    let idx: craft.RecipeIndex = build_pack_recipes()
    let ember: u64 = resource.key_new(resource.ResourceKind.Item, 2u32, 0u32).bits
    assert craft.TagStore.has(tags, content.id_hash("c", "ingots"), ember)

    let uses: Vec<u32> = Vec.new<u32>()
    assert craft.RecipeIndex.recipes_using(idx, ember, tags, mut uses) == 1u32

    let table: content.LootTable = build_ore_loot()
    let ids: [u32; 4] = [0u32; 4]
    let cnts: [u32; 4] = [0u32; 4]
    let seed: u64 = 0x6D6172726F77u64
    let n: u32 = content.roll_loot(table, seed, 0u8, true, 0.0f32, 0.0f32, mut ids, mut cnts)
    assert n == 1u32
    assert ids[0u64] == 1u32
}
```

```sh title=Terminal
marrow test pack
marrow dev pack --game-dir ./run
```

:::files
- `pack/ (self-contained modpack tuning mod)`
  - `marrow.blood` Declares id, side (.Both), versions, and caps (\[.Assets\])
  - `package.blood` Depends on marrow, content, resource, and craft
  - `items.blood` Custom progression glue items
  - `tags.blood` Conventional #c: tags and nested subtags
  - `recipes.blood` Indexed crafting, smelting, and machine recipes
  - `loot.blood` Weighted loot tables with Fortune and Silk Touch
  - `tests.blood` Fast in-memory assertions run via marrow test
:::
