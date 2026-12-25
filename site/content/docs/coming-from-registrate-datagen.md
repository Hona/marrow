---
title: Coming from Registrate & datagen
description: Replace Registrate fluent chains and slow Gradle runData runs with content.ContentPackBuilder (MCNT + MSHP), pack.ClotBuilder, marrow import-assets, and sub-millisecond marrow fuse.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

Registrate hides Minecraft's JSON boilerplate behind chained Java builders, then boots an entire Gradle `runData` JVM for tens of seconds to spit thousands of files into `src/generated/resources`. Marrow compiles declarative Blood definitions straight into a single memory-mapped, BLAKE3-verified `.clot` image in **under a millisecond**.

## 1. Concept and API map {#reg-map}

| In Registrate / Gradle | In Marrow | Key difference |
|---|---|---|
| Registrate.object(...).block(...) | `content.ContentPackBuilder.add_block` / `add_block_with_shape` / `with_shape_box` | Packs fixed-stride `48 B` `BlockDef` rows into `MCNT` v1 (magic `0x4D434E54`, BLAKE3-256 digest) plus optional trailing `MSHP` pixel-space `BlockShapeBox` collision boxes. |
| .item().register() | `content.ContentPackBuilder.add_item` | Writes `88 B` `ItemDef` rows alongside blocks, fluids, chemicals, entities, enchantments, effects, sounds, particles, biomes, dimensions, tabs, keybinds, and advancements. |
| .blockstate(...) / .model(...) | `pack.ClotBuilder.add_asset` (`SECT_ASSET_VFS`) | Embeds textures, models, and blockstates directly into the `.clot` archive. `marrow import-assets` auto-synthesizes missing `26.4.1` `assets/<ns>/items/<id>.json` files. |
| .lang(...) | `text.parse_mc_lang_json` -> `pack.SECT_LOCALIZATION` (slot `13`) | Compiles language strings into binary `MLOC` for instant lookup, or packs `en_us.json` via `add_asset`. |
| .loot(...) | `content.LootTable` + `LootPool` + `LootEntry` + `roll_loot` | Built-in `LOOT_FLAG_FORTUNE_ORE`, `SILK_ONLY`, `NO_SILK`, `EXPLOSION_DECAY`, and `SMELT_IF_BURNING`. Test deterministically in `marrow test`. |
| .recipe(...) | `craft.RecipeIndex` -> `pack.SECT_RECIPE_GRAPH` (slot `11`) | Shared CSR graph consumed by crafting, JEI, and autocrafting with zero runtime JSON parsing. |
| Copying upstream assets | `marrow import-assets <mod-dir> <archive.zip> -o <out.clot> --extra-jar <jar>` | Imported `36,114` upstream entries across `5` pinned ZIPs in `~420 ms` (`420.34 ms` in `asset_import.json`, `0` failed PNGs, `56.1 MB` -> `28.3 MB`), with ZIP firewall, license/deny-list checks, compiled `MTAG`/`MRC2`/`MMDL`/`MLOC2` sections (default on with `--policy`), and automatic `26.4.1` `items/*.json` synthesis. |
| ./gradlew runData build | `marrow fuse --compile <mods-dir> -o <out.clot>` | Fuses a `200`-mod synthetic pack into `36,864 B` in `0.631 ms` median cold (`0.564 ms` best in `marrow_200mod.json`; `55.6 us` warm `mmap`, `12.26 ns` asset lookup). |

## 2. Defining a shaped block (MCNT + MSHP) {#reg-def}

Call `content.ContentPackBuilder.add_block_with_shape` to pair a `content.BlockDef` with a pixel-space `content.BlockShapeBox` (`0..=16`). Marrow sets `CONTENT_FLAG_BLOCK_SHAPES` and writes the aligned `MSHP` table automatically.

:::compare
```java label=Registrate
public static final BlockEntry<RelayBlock> EMBER_RELAY = REGISTRATE
    .object("ember_relay")
    .block(RelayBlock::new)
    .properties(p -> p.strength(1.5f, 4.0f).lightLevel(s -> 4)
        .requiresCorrectToolForDrops().noOcclusion())
    .blockstate((ctx, prov) -> prov.simpleBlock(ctx.get(),
        prov.models().getExistingFile(ctx.getId())))
    .item().model((ctx, prov) -> prov.withExistingParent(ctx.getName(),
        modLoc("block/ember_relay"))).build()
    .lang("Ember Relay")
    .register();
```

```blood label=Marrow
namespace ember

/// Registers ember:ember_relay with a 16x4x16 pixel MSHP collision box.
pub fn build_relay_mcnt() -> Vec<u8> {
    let b: content.ContentPackBuilder = content.ContentPackBuilder.new()
    let def: content.BlockDef = content.BlockDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        hardness: 1.5f32
        blast_res: 4.0f32
        light_level: 4u8
        min_tool_tier: 1u8
        tool_kind_mask: content.TOOL_PICKAXE
        render_layer: content.RENDER_CUTOUT
        flags: content.BLK_REQUIRES_TOOL
            | content.BLK_SUB_BOX_SHAPE
            | content.BLK_EMITS_REDSTONE
            | content.BLK_WATERLOGGABLE
        state_bits: content.STATE_POWERED | content.STATE_WATERLOGGED
        model_id: 1u32
        loot_table_id: 1u32
        map_color: 0x5E2832FFu32
    }
    let shape: content.BlockShapeBox = content.BlockShapeBox.new(
        0u8, 0u8, 0u8, 16u8, 4u8, 16u8,
    )
    content.ContentPackBuilder.add_block_with_shape(
        mut b, "ember", "ember_relay", def, shape,
    )
    content.ContentPackBuilder.finish(move b)
}
```
:::

## 3. Packing into a .clot image {#reg-clot}

Assemble the mod table, topological order, textures, JSON assets, and compiled binary sections (`SECT_CONTENT_DEFS = 10`, `SECT_LOCALIZATION = 13`) using `pack.ClotBuilder`. `finish()` writes the `64 B` header, `16`-slot directory, and integrity digest.

:::compare
```java label="Gradle datagen"
@SubscribeEvent
public static void gatherData(GatherDataEvent event) {
    DataGenerator gen = event.getGenerator();
    PackOutput out = gen.getPackOutput();
    gen.addProvider(event.includeClient(), new ModBlockStateProvider(out, helper));
    gen.addProvider(event.includeClient(), new ModItemModelProvider(out, helper));
    gen.addProvider(event.includeClient(), new ModLangProvider(out, "en_us"));
    gen.addProvider(event.includeServer(), new ModRecipeProvider(out, lookup));
}
```

```blood label=Marrow
namespace ember

/// Packs manifest metadata, JSON assets, and the MCNT blob into one .clot image.
pub fn build_pack_clot(
    mcmeta_json: [u8],
    relay_png: [u8],
    mcnt_blob: [u8],
    entry_count: u32,
) -> Vec<u8> {
    let clot: pack.ClotBuilder = pack.ClotBuilder.new()
    // side = 2u8 means Both (client and server).
    let _: u32 = clot.add_mod("ember", "0.1.0", 2u8, 0u64, 0u64)
    let topo: [u16; 1] = [0u16]
    clot.set_topo_order(topo)

    clot.add_asset("pack.mcmeta", mcmeta_json)
    clot.add_asset("assets/ember/textures/block/ember_relay.png", relay_png)
    clot.set_section_bytes(pack.SECT_CONTENT_DEFS, entry_count, mcnt_blob)
    clot.finish()
}
```
:::

## 4. Importing upstream assets and fusing packs {#reg-cli}

When porting a permissively licensed upstream mod (`MIT`, `BSD-2-Clause`, `BSD-3-Clause`, `Apache-2.0`, `CC0-1.0`, or `Unlicense` for `MarrowMC`-maintained unofficial ports; `import.bcfg` also accepts `ISC` and `Zlib`), `marrow import-assets` scans the archive through a ZIP firewall, applies the license and path rules in the mod's own `import.bcfg`, packs atlas PNGs plus standalone sprites, merges `lang`/`tags`/`data_maps`, and **automatically generates `assets/<ns>/items/<id>.json` for Minecraft `26.4.1`** whenever an upstream `1.21.1` archive omits it. If you publish your own mod (or a permitted community port) under a copyleft license (`MPL-2.0`, `LGPL-3.0-*`, or `GPL-3.0-*`) or community-only `CC-BY-NC-SA-4.0` from your own repo, place your `assets/` and `data/` directly in the mod folder instead of using `import.bcfg` and run `marrow pack`; see [Licenses and publishing](sharing-and-kits.md#licenses).

```text title=sample_tech/import.bcfg
# Required: mod_id and permissive SPDX license (other keys are optional).
mod_id = sample_tech
display_name = Sample Tech
license = MIT
upstream_repo = org/sample-tech
upstream_sha = 0123456789abcdef0123456789abcdef01234567
upstream_mc = 1.21.1
authors = "Sample Team"
allowed_asset_ns = sample_tech, sample_core
allowed_data_ns = sample_tech
denied_prefixes = assets/sample_tech/wip/, banner.png
denied_exts = .ogg, psd
include_c_tags = true
normalize_recipes_26 = true
synthesize_26_items = true
```

:::compare
```sh label=Gradle title=Terminal
./gradlew runData
./gradlew build
# Often 30-90 s to boot Gradle, generate JSON, and zip the JAR.
```

```sh label=Marrow title=Terminal
# Import what ./mekanism/import.bcfg allows from the upstream jars:
marrow import-assets ./mekanism ./mekanism.jar -o ./mek-assets.clot --extra-jar ./mek-generators.jar

# Fuse and compile mods (defaults to --release, auto-harvests MCNT):
marrow fuse --compile ./mods -o ./pack.clot --assets-from ./jars --merge-clot ./mek-assets.clot

# Verify all 16 sections and the BLAKE3-256 digest:
marrow inspect ./pack.clot
```
:::

:::details What 26.4.1 items/*.json synthesis emits
```json title=assets/laserio/items/laser_node.json
{
  "model": {
    "type": "minecraft:model",
    "model": "laserio:item/laser_node"
  }
}
```
:::

## 5. Migration steps {#reg-steps}

:::steps
1. **Move block and item declarations into ContentPackBuilder**

   Write plain `BlockDef`, `ItemDef`, and `BlockShapeBox` values in Blood. Keep generated `MCNT` blobs deterministic and check them in `marrow test`.

2. **Stop committing src/generated/resources**

   Pack compiled `MCNT`, `MLOC`, and asset files directly into `.clot` with `pack.ClotBuilder` or `marrow fuse`. Keep only source assets in Git.

3. **Import permissive upstream assets with marrow import-assets**

   Run with `--inspect` first to review included counts, excluded files, and `THIRD_PARTY_LICENSES.md` attribution before building the `.clot`.

4. **Let Minecraft 26.4.1 item defs generate automatically**

   Rely on the importer's automatic `assets/<ns>/items/<id>.json` emission instead of maintaining duplicate client item wrappers per Minecraft release.
:::
