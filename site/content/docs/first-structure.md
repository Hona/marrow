---
title: Structures
description: Load a ruined Ember Shrine from .schem or .nbt with marrow/schematic and marrow/worldgen, fit terrain, add a loot chest, rotate 90 degrees, and compare aerial shots at seed 0x6D6172726F77.
---

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

> [!WARNING] ChunkGen is SimHost-only on 1.21.1 and 26.1.2
> The `schematic` and `worldgen` placement helpers run today in `blood test` and `SimHost`, and structures can be placed via commands or `WorldWrite`. Live `.ChunkGen` dispatch is not wired on the `1.21.1` or `26.1.2` hosts (planned for `VLatest`), so `marrow fuse` and `marrow check` warn if you declare `.ChunkGen` for those targets.

**Goal:** Place a ruined **Ember Shrine** (`ember:ember_shrine`) from a `.schem` or `.nbt` file on top of terrain with a deterministic loot chest. Capture an aerial shot headlessly, then rotate the shrine 90 degrees and swap its lanterns to soul lanterns using `--seed 0x6D6172726F77`.

## 1. Where every file lives {#files}

Keep the shrine loader, palette map, and loot table in `ember/shrine.blood`. Store the structure template under standard `assets/ember/structures/` paths:

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets, .Gen]`, `hooks: [.Init, .ChunkGen]`; `.ChunkGen` is `SimHost`-only on `1.21.1` / `26.1.2`)
  - `package.blood` Depends on `schematic`, `worldgen`, and `content`
  - `shrine.blood` Decodes `.schem`/`.nbt`, rotates, anchors to terrain, and rolls loot
  - `shrine_tests.blood` Tests round-trip decode, 90-degree rotation, halo overflow, and loot
  - `assets/ember/` Packed into `SECT_ASSET_VFS` (slot 4)
    - `structures/ember_shrine.schem` Sponge `.schem` or vanilla `.nbt` template
:::

| Format | Decoder | Encoder |
|---|---|---|
| Sponge .schem (v2/v3) | `schematic.decode_sponge` | `schematic.encode_sponge_v2` |
| Vanilla structure .nbt | `schematic.decode_structure_nbt` | `schematic.encode_structure_nbt` |
| Litematica .litematic | `schematic.decode_litematic` | Read-only |

## 2. Load, rotate, and anchor the shrine {#define}

`schematic.decode_schematic_auto` reads Sponge `.schem`, vanilla `.nbt`, and `.litematic` files with a strict `max_voxels` cap. `worldgen.StructurePlacement` handles chunk spacing, terrain fitting (`anchor_surface: true`), and cross-chunk neighbor writes inside a `+-16`-block overflow halo.

```blood title=ember/shrine.blood
namespace ember

/// Quarter-turns around Y (0 = 0 deg, 1 = 90 deg, 2 = 180 deg, 3 = 270 deg).
pub const SHRINE_ROT_STEPS: i32 = 0i32
/// Runtime state ID for a standard lantern block.
pub const STATE_LANTERN: u32 = 100u32
/// Runtime state ID for a soul lantern block.
pub const STATE_SOUL_LANTERN: u32 = 101u32
/// Runtime state ID for the shrine loot chest.
pub const STATE_CHEST: u32 = 102u32
/// Active lantern placed on shrine pillars. Swap to STATE_SOUL_LANTERN to re-tint.
pub const SHRINE_LANTERN_ID: u32 = STATE_LANTERN

/// Maximum voxel count allowed when decoding a shrine schematic.
pub const SHRINE_MAX_VOXELS: u64 = 65_536u64
/// Item ID for an ember ingot in the shrine loot table.
pub const LOOT_EMBER_INGOT: u32 = 201u32
/// Item ID for emberite ore in the shrine loot table.
pub const LOOT_EMBERITE_ORE: u32 = 202u32

priv fn map_shrine_state(name: str) -> u32 {
    if name == schematic.AIR_STATE { return worldgen.STATE_AIR }
    if name == "minecraft:stone_bricks" { return worldgen.STATE_STONE }
    if name == "minecraft:lantern" { return SHRINE_LANTERN_ID }
    if name == "minecraft:chest" { return STATE_CHEST }
    worldgen.STATE_ISLE_STONE
}

/// Decodes a .schem or .nbt buffer and rotates it by SHRINE_ROT_STEPS.
pub fn load_shrine(raw: [u8]) -> schematic.Schematic fails { schematic.SchemError } {
    let base: schematic.Schematic = schematic.decode_schematic_auto(raw, SHRINE_MAX_VOXELS)?
    schematic.Schematic.rotate_y(base, SHRINE_ROT_STEPS)
}

/// Maps every schematic palette entry to a runtime u32 block state ID.
pub fn map_shrine_palette(palette: [str]) -> Vec<u32> {
    let out: Vec<u32> = Vec.with_capacity<u32>(palette.len())
    let i: u64 = 0u64
    while i < palette.len() {
        out.push(map_shrine_state(palette[i]))
        i += 1u64
    }
    out
}

/// Attaches the Ember Shrine placement rule to a worldgen GenConfig.
pub fn attach_shrine(
    mut cfg: worldgen.GenConfig,
    raw: [u8],
) fails { schematic.SchemError } {
    let schem: schematic.Schematic = load_shrine(raw)?
    let pmap: Vec<u32> = map_shrine_palette(schem.palette.view_of())
    cfg.structures.push(worldgen.StructurePlacement {
        schem: move schem
        palette_map: move pmap
        spacing_chunks: 8i32
        separation_chunks: 3i32
        biome_filter: -1i32
        y_offset: 0i16
        anchor_surface: true
        skip_air: true
        salt: 0xE3B3_0001u64
    })
}

/// Records the shrine chest block-entity stamp at (wx, wy, wz).
pub fn stamp_shrine_chest(
    mut work: worldgen.ChunkWork,
    wx: i32,
    wy: i32,
    wz: i32,
    nbt_off: u32,
    nbt_len: u32,
) {
    work.block_entities.push(worldgen.BlockEntityStamp {
        x: wx
        y: wy
        z: wz
        clot_nbt_off: nbt_off
        clot_nbt_len: nbt_len
        state_pal: STATE_CHEST.to_u16()
        pad: 0u16
    })
}

/// Builds the deterministic loot table rolled when opening the shrine chest.
pub fn shrine_loot_table() -> content.LootTable {
    let table: content.LootTable = content.LootTable.new()
    let entries: [content.LootEntry; 2] = [
        content.LootEntry {
            item_id: LOOT_EMBER_INGOT
            weight: 3u32
            min_count: 1u32
            max_count: 4u32
            flags: 0u32
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
        content.LootEntry {
            item_id: LOOT_EMBERITE_ORE
            weight: 5u32
            min_count: 2u32
            max_count: 6u32
            flags: 0u32
            chance_bps: content.LOOT_CHANCE_ALWAYS
        },
    ]
    content.LootTable.add_pool(mut table, 2u32, 3u32, 0.0f32, entries)
    table
}
```

:::details Show manifest, package.blood, and shrine_tests.blood
```blood title="ember/marrow.blood, package.blood, and shrine_tests.blood"
// ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["1.21.1", "26.1.2"]
    caps: [.Assets, .Gen]
    // .ChunkGen runs in SimHost only on 1.21.1 / 26.1.2 (planned for VLatest).
    hooks: [.Init, .ChunkGen]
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
        Dep { name: "schematic", caps: [] },
        Dep { name: "worldgen", caps: [] },
    ]
}

// ember/shrine_tests.blood
namespace ember

priv fn make_sample_shrine() -> schematic.Schematic fails { schematic.SchemError } {
    let s: schematic.Schematic = schematic.Schematic.new(5u16, 4u16, 3u16)?
    let brick: u16 = schematic.Schematic.intern_state(mut s, "minecraft:stone_bricks")?
    let lantern: u16 = schematic.Schematic.intern_state(mut s, "minecraft:lantern")?
    let chest: u16 = schematic.Schematic.intern_state(mut s, "minecraft:chest")?
    schematic.Schematic.set(mut s, 0u16, 0u16, 0u16, brick)
    schematic.Schematic.set(mut s, 0u16, 3u16, 0u16, lantern)
    schematic.Schematic.set(mut s, 2u16, 0u16, 1u16, chest)
    s
}

test "shrine rotates cleanly and rolls deterministic chest loot" {
    let orig: schematic.Schematic = try {
        make_sample_shrine()?
    } catch {
        _ => { assert false; return },
    }
    let bytes: Vec<u8> = schematic.encode_sponge_v2(orig)
    let rot: schematic.Schematic = try {
        let dec: schematic.Schematic = schematic.decode_schematic_auto(bytes.view_of(), SHRINE_MAX_VOXELS)?
        schematic.Schematic.rotate_y(dec, 1i32)
    } catch {
        _ => { assert false; return },
    }
    assert rot.width == 3u16 && rot.length == 5u16
    assert schematic.Schematic.non_air_count(rot) == 3u64

    let work: worldgen.ChunkWork = worldgen.ChunkWork.new(0i16, 128u16)
    let pmap: Vec<u32> = map_shrine_palette(rot.palette.view_of())
    let placed: u64 = worldgen.stamp_schematic(
        mut work, rot, pmap.view_of(), 14i32, 64i32, 6i32, true, worldgen.STATE_AIR,
    )
    assert placed == 3u64

    let table: content.LootTable = shrine_loot_table()
    let ids: [u32; 8] = [0u32; 8]
    let counts: [u32; 8] = [0u32; 8]
    let rolled: u32 = content.roll_loot(table, 0x6D6172726F77u64, 0u8, false, 0.0f32, 0.0f32, mut ids, mut counts)
    assert rolled >= 2u32
}
```
:::

## 3. Test and bundle into pack.clot {#bundle}

Run the unit test, then fuse and compile `ember` into `pack.clot`. The `.schem` template packs into slot 4 (`SECT_ASSET_VFS`) and worldgen metadata packs into slot 15 (`SECT_WORLDGEN_DIMS`).

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json
```

## 4. Capture an aerial shot headlessly {#capture}

Launch standalone vanilla Minecraft (`1.7.10` standalone live capture `10/10` cold-start `200 OK` with `fboEnable:true` and zero Forge, plus `1.21.1` and `26.1.2`; use `marrow launch-plan` to generate silent headless flags and `fboEnable:true` for `1.7.10`) with `--seed 0x6D6172726F77 --agent --headless`. Fly above the shrine, aim down at its center, and save `shrine-before.png` using either the CLI or `marrow mcp`.

:::tabs
```sh label="marrow drive"
marrow drive act '{"type":"cmd","text":"/time set 14000"}'
marrow drive act '{"type":"cmd","text":"/place structure ember:ember_shrine 0 64 0"}'
marrow drive goto 12 80 12
marrow drive look 135 48
marrow drive wait --frames 10
marrow drive shot --stage final -o shrine-before.png
```

```json label="marrow mcp (stdio JSON-RPC)"
[
  { "name": "mc_act", "arguments": { "type": "cmd", "text": "/time set 14000" } },
  { "name": "mc_wait", "arguments": { "frames": 10 } },
  { "name": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

## 5. Rotate 90 degrees and swap the lantern {#tweak}

Leave `marrow dev ember` running in a second terminal so saving reloads your mod automatically. Update two constants in `ember/shrine.blood` to rotate the shrine 90 degrees and swap warm lanterns for soul lanterns.

```blood title=ember/shrine.blood
// Before:
// pub const SHRINE_ROT_STEPS: i32 = 0i32
// pub const SHRINE_LANTERN_ID: u32 = STATE_LANTERN

// After:
pub const SHRINE_ROT_STEPS: i32 = 1i32
pub const SHRINE_LANTERN_ID: u32 = STATE_SOUL_LANTERN
```

```sh title=Terminal
# In one terminal, keep hot-reload active:
marrow dev ember

# Re-run the exact same capture at --seed 0x6D6172726F77:
marrow drive act '{"type":"cmd","text":"/place structure ember:ember_shrine 0 64 0"}'
marrow drive goto 12 80 12
marrow drive look 135 48
marrow drive wait --frames 10
marrow drive shot --stage final -o shrine-after.png
marrow diff-png shrine-before.png shrine-after.png --out-diff shrine-diff.png
```

## 6. Compare both shots side by side {#compare}

Both runs share `--seed 0x6D6172726F77`, the same dusk sky, and the same camera pose. Only the shrine orientation and lantern glow change.

:::compare
![Before · 0 deg · lantern](/media/docs/first-structure-compare-before.webp)

![After · 90 deg · soul lantern](/media/docs/first-structure-compare-after.webp)
:::

Ruined Ember Shrine before and after a 90-degree rotation and soul-lantern swap.
