---
title: Your first block
description: Add a glowing Ember Pedestal with its texture, model, blockstate, and localization, fuse it into pack.clot, and compare day vs. night glow headlessly.
---

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

**Goal:** Add the **Ember Pedestal** (`ember:pedestal`). It emits warm light (`light_level: 12`), needs a pickaxe, and creates zero ticking Java `BlockEntity` objects. Then place it headlessly and check its glow at midnight.

## 1. Where every file lives {#files}

Marrow uses standard Minecraft asset folder paths under `assets/<namespace>/`. Put your Blood definition alongside the texture, model, blockstate, and English language file:

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets]`)
  - `package.blood` Depends on `marrow` and `content`
  - `lib.blood` Registers `content.BlockDef` and builds the pack
  - `assets/ember/` Packed directly into `SECT_ASSET_VFS`
    - `textures/block/pedestal.png` 16×16 pixel-art block texture
    - `models/block/pedestal.json` Cube model pointing at the texture
    - `items/pedestal.json` Optional on 26.x; synthesized from `models/block/pedestal.json` for registered items when omitted
    - `blockstates/pedestal.json` Maps default state to the model
    - `lang/en_us.json` Display name (`Ember Pedestal`)
:::

## 2. Define the Ember Pedestal in Blood {#define}

Pass a `content.BlockDef` to `ContentPackBuilder.add_block`. Leave `id_hash`, `name_off`, and `name_len` as `0`. The builder fills and sorts them when you call `.finish()`. `BLK_TICKLESS` gives zero per-tick overhead.

```blood title=ember/lib.blood
namespace ember

/// Light emitted by the Ember Pedestal (0..15).
pub const PEDESTAL_LIGHT: u8 = 12u8

/// Builds the 48-byte `BlockDef` for `ember:pedestal`.
pub fn pedestal_def() -> content.BlockDef {
    content.BlockDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        hardness: 3.5f32
        blast_res: 8.0f32
        light_level: PEDESTAL_LIGHT
        min_tool_tier: 1u8
        tool_kind_mask: content.TOOL_PICKAXE
        render_layer: content.RENDER_SOLID
        flags: content.BLK_REQUIRES_TOOL | content.BLK_OPAQUE | content.BLK_TICKLESS
        state_bits: content.STATE_LIT
        model_id: 1u32
        loot_table_id: 1u32
        map_color: 0xFFDC1F3Au32
    }
}

/// Registers `ember:pedestal` into a fused content table.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    content.ContentPackBuilder.add_block(mut pack, "ember", "pedestal", pedestal_def())
}
```

:::details Show manifest, package.blood, model, blockstate & lang JSON
```text title="ember/marrow.blood, package.blood & assets/ember/ JSON files"
// ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["1.21.1", "26.1.2"]
    caps: [.Assets]
    hooks: []
    deps: []
}

// ember/package.blood
Package {
    name: "ember"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "content", caps: [] },
    ]
}

// assets/ember/models/block/pedestal.json
{
  "parent": "minecraft:block/cube_all",
  "textures": {
    "all": "ember:block/pedestal"
  }
}

// assets/ember/blockstates/pedestal.json
{
  "variants": {
    "": { "model": "ember:block/pedestal" }
  }
}

// assets/ember/lang/en_us.json
{
  "block.ember.pedestal": "Ember Pedestal"
}
```
:::

## 3. Bundle into pack.clot {#bundle}

Run your tests, then fuse and compile `ember` (or a parent `mods/` folder) into `pack.clot` (for out-of-tree mods, run `marrow sdk install` once or pass `--sdk <dir>` / `MARROW_SDK`). `marrow fuse --compile` defaults to `--release`, auto-harvests `MCNT` into slot 10, supports `--assets-from` and `--merge-clot`, packs `assets/` into slot 4 (`SECT_ASSET_VFS`), embeds `MMAP` and `BWIN`/`BMAC`/`BLNX` (`BMOD` alias) in slot 5, embeds `MCPT` in slot 6, and writes `marrow.lock` v2 with `blake3_hex`. For `MCNT` definitions, define a top-level `pub fn register_content(mut pack: content.ContentPackBuilder)` or `pub fn register_<mod>_content(mut pack: content.ContentPackBuilder)` (no `pack` dependency needed in `package.blood`). For custom multi-section `.clot` output, `marrow fuse --compile` prefers `pub fn build_<mod>_mcnt_clot() -> Vec<u8>`, `build_<mod>_companion_clot`, `build_content_clot`, or `build_mod_clot` in that order. Slot 10 (`SECT_CONTENT_DEFS`, `MCNT`) supports 16 fixed-stride tables plus trailing `MSH2` multi-box voxel shapes (outline, collision, raycast channels) and the `MBSP` `TBL_STATE_PROP` index pool via `content.ContentPackBuilder`.

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json
```

## 4. Place and photograph headlessly {#place}

Start a flat world with `--seed 0x6D6172726F77`, place the pedestal at `0,64,2`, and take two shots from the same angle: noon (`time set 6000`) and midnight (`time set 18000`).

```sh title=Terminal
marrow drive goto 0 64 0
marrow drive look 0 29
marrow drive cmd "/setblock 0 64 2 ember:pedestal"
marrow drive act '{"type":"cmd","text":"/time set 6000"}'
marrow drive wait --frames 10
marrow drive shot --stage final -o pedestal-day.png
marrow drive act '{"type":"cmd","text":"/time set 18000"}'
marrow drive wait --frames 10
marrow drive shot --stage final -o pedestal-night.png
```

:::compare
![Daytime (6000)](/media/docs/first-block-compare-before.webp)

![Midnight (18000)](/media/docs/first-block-compare-after.webp)
:::

Same block, player pose, and seed. Only the time of day changes.
