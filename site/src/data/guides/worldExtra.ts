import type { DocBlock, DocPage } from "../docsTypes";

const WORLD_GROUP = "World" as const;

const CAPTURE_STATUS: DocBlock = {
  type: "callout",
  tone: "status",
  title: "Status",
  text: "Live on 1.7.10, 1.21.1, 26.1.2.",
};

export const WORLD_EXTRA_GUIDES: DocPage[] = [
  // -------------------------------------------------------------------------
  // 1. Your first structure
  // -------------------------------------------------------------------------
  {
    slug: "first-structure",
    group: WORLD_GROUP,
    title: "Structures",
    short: "Structures",
    readTime: "6 min",
    summary: "Load a ruined Ember Shrine from .schem or .nbt with marrow/schematic and marrow/worldgen, fit terrain, add a loot chest, rotate 90 degrees, and compare aerial shots at seed 0x6D6172726F77.",
    blocks: [
      CAPTURE_STATUS,
      {
        type: "callout",
        tone: "warn",
        title: "ChunkGen is SimHost-only on 1.21.1 and 26.1.2",
        text: "The `schematic` and `worldgen` placement helpers run today in `blood test` and `SimHost`, and structures can be placed via commands or `WorldWrite`. Live `.ChunkGen` dispatch is not wired on the `1.21.1` or `26.1.2` hosts (planned for `VLatest`), so `marrow fuse` and `marrow check` warn if you declare `.ChunkGen` for those targets.",
      },
      {
        type: "p",
        text: "**Goal:** Place a ruined **Ember Shrine** (`ember:ember_shrine`) from a `.schem` or `.nbt` file on top of terrain with a deterministic loot chest. Capture an aerial shot headlessly, then rotate the shrine 90 degrees and swap its lanterns to soul lanterns using `--seed 0x6D6172726F77`.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "Keep the shrine loader, palette map, and loot table in `ember/shrine.blood`. Store the structure template under standard `assets/ember/structures/` paths:",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets, .Gen]`, `hooks: [.Init, .ChunkGen]`; `.ChunkGen` is `SimHost`-only on `1.21.1` / `26.1.2`)" },
          { path: "package.blood", note: "Depends on `schematic`, `worldgen`, and `content`" },
          { path: "shrine.blood", note: "Decodes `.schem`/`.nbt`, rotates, anchors to terrain, and rolls loot" },
          { path: "shrine_tests.blood", note: "Tests round-trip decode, 90-degree rotation, halo overflow, and loot" },
          { path: "assets/ember/", dir: true, note: "Packed into `SECT_ASSET_VFS` (slot 4)" },
          { path: "structures/ember_shrine.schem", depth: 1, note: "Sponge `.schem` or vanilla `.nbt` template" },
        ],
      },
      {
        type: "table",
        headers: ["Format", "Decoder", "Encoder"],
        rows: [
          ["Sponge .schem (v2/v3)", "`schematic.decode_sponge`", "`schematic.encode_sponge_v2`"],
          ["Vanilla structure .nbt", "`schematic.decode_structure_nbt`", "`schematic.encode_structure_nbt`"],
          ["Litematica .litematic", "`schematic.decode_litematic`", "Read-only"],
        ],
      },
      { type: "h2", id: "define", text: "2. Load, rotate, and anchor the shrine" },
      {
        type: "p",
        text: "`schematic.decode_schematic_auto` reads Sponge `.schem`, vanilla `.nbt`, and `.litematic` files with a strict `max_voxels` cap. `worldgen.StructurePlacement` handles chunk spacing, terrain fitting (`anchor_surface: true`), and cross-chunk neighbor writes inside a `+-16`-block overflow halo.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/shrine.blood",
        code: `namespace ember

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
}`,
        disclosureLabel: "Show manifest, package.blood, and shrine_tests.blood",
        disclosureCode: {
          lang: "blood",
          label: "ember/marrow.blood, package.blood, and shrine_tests.blood",
          code: `// ember/marrow.blood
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
}`,
        },
      },
      { type: "h2", id: "bundle", text: "3. Test and bundle into pack.clot" },
      {
        type: "p",
        text: "Run the unit test, then fuse and compile `ember` into `pack.clot`. The `.schem` template packs into slot 4 (`SECT_ASSET_VFS`) and worldgen metadata packs into slot 15 (`SECT_WORLDGEN_DIMS`).",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json`,
      },
      { type: "h2", id: "capture", text: "4. Capture an aerial shot headlessly" },
      {
        type: "p",
        text: "Launch standalone vanilla Minecraft (`1.7.10` standalone live capture `10/10` cold-start `200 OK` with `fboEnable:true` and zero Forge, plus `1.21.1` and `26.1.2`; use `marrow launch-plan` to generate silent headless flags and `fboEnable:true` for `1.7.10`) with `--seed 0x6D6172726F77 --agent --headless`. Fly above the shrine, aim down at its center, and save `shrine-before.png` using either the CLI or `marrow mcp`.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "marrow drive",
            lang: "shell",
            code: `marrow drive act '{"type":"cmd","text":"/time set 14000"}'
marrow drive act '{"type":"cmd","text":"/place structure ember:ember_shrine 0 64 0"}'
marrow drive goto 12 80 12
marrow drive look 135 48
marrow drive wait --frames 10
marrow drive shot --stage final -o shrine-before.png`,
          },
          {
            label: "marrow mcp (stdio JSON-RPC)",
            lang: "json",
            code: `[
  { "name": "mc_act", "arguments": { "type": "cmd", "text": "/time set 14000" } },
  { "name": "mc_wait", "arguments": { "frames": 10 } },
  { "name": "mc_screenshot", "arguments": { "stage": "final" } }
]`,
          },
        ],
      },
      { type: "h2", id: "tweak", text: "5. Rotate 90 degrees and swap the lantern" },
      {
        type: "p",
        text: "Leave `marrow dev ember` running in a second terminal so saving reloads your mod automatically. Update two constants in `ember/shrine.blood` to rotate the shrine 90 degrees and swap warm lanterns for soul lanterns.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/shrine.blood",
        code: `// Before:
// pub const SHRINE_ROT_STEPS: i32 = 0i32
// pub const SHRINE_LANTERN_ID: u32 = STATE_LANTERN

// After:
pub const SHRINE_ROT_STEPS: i32 = 1i32
pub const SHRINE_LANTERN_ID: u32 = STATE_SOUL_LANTERN`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `# In one terminal, keep hot-reload active:
marrow dev ember

# Re-run the exact same capture at --seed 0x6D6172726F77:
marrow drive act '{"type":"cmd","text":"/place structure ember:ember_shrine 0 64 0"}'
marrow drive goto 12 80 12
marrow drive look 135 48
marrow drive wait --frames 10
marrow drive shot --stage final -o shrine-after.png
marrow diff-png shrine-before.png shrine-after.png --out-diff shrine-diff.png`,
      },
      { type: "h2", id: "compare", text: "6. Compare both shots side by side" },
      {
        type: "p",
        text: "Both runs share `--seed 0x6D6172726F77`, the same dusk sky, and the same camera pose. Only the shrine orientation and lantern glow change.",
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Ember Shrine: 0 deg lantern vs. 90 deg soul lantern",
          badge: "seed 0x6D6172726F77 · identical camera",
          command: "marrow diff-png shrine-before.png shrine-after.png --out-diff shrine-diff.png",
          before: {
            label: "Before · 0 deg · lantern",
            note: "SHRINE_ROT_STEPS = 0",
            command: "marrow drive shot --stage final -o shrine-before.png",
            pending: false,
            src: "/media/docs/first-structure-compare-before.webp",
          },
          after: {
            label: "After · 90 deg · soul lantern",
            note: "SHRINE_ROT_STEPS = 1",
            command: "marrow drive shot --stage final -o shrine-after.png",
            pending: false,
            src: "/media/docs/first-structure-compare-after.webp",
          },
          caption: "Ruined Ember Shrine before and after a 90-degree rotation and soul-lantern swap.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 2. Your first dimension and portal
  // -------------------------------------------------------------------------
  {
    slug: "first-dimension",
    group: WORLD_GROUP,
    title: "Dimensions & portals",
    short: "Dimensions & portals",
    readTime: "6 min",
    summary: "Define the Cinder Wastes floating-isles dimension with custom sky and fog colors, match and link a portal with marrow/portal, record the transition, and compare fog tints.",
    blocks: [
      CAPTURE_STATUS,
      {
        type: "callout",
        tone: "warn",
        title: "ChunkGen and PortalIgnite are SimHost-only on 1.21.1 and 26.1.2",
        text: "The `portal` frame-matching, coordinate-scaling, and `worldgen` helpers run today in `blood test` and `SimHost`. Live `.ChunkGen` and `.PortalIgnite` hook dispatch is not wired on the `1.21.1` or `26.1.2` hosts (planned for `VLatest`), and `marrow fuse` / `marrow check` warn when those hooks are declared for those targets.",
      },
      {
        type: "p",
        text: "**Goal:** Define the **Cinder Wastes** (`ember:cinder_wastes`) floating-isles dimension with custom sky and fog colors, then link it to the Overworld with an ignitable `marrow/portal` frame. Ignite and step through headlessly, tweak the fog tint on save, and compare both transition clips.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "Dimension bounds and coordinate scale live in `content.DimensionDef`. Sky and fog RGBA colors live in `content.BiomeDef`. Put the portal spec, terrain preset, and tests alongside `ember/assets/`:",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets, .Gen, .WorldRead, .WorldWrite]`)" },
          { path: "package.blood", note: "Depends on `content`, `portal`, and `worldgen`" },
          { path: "cinder_wastes.blood", note: "Dimension/biome defs, floating-isles config, and portal spec" },
          { path: "cinder_wastes_tests.blood", note: "Tests frame matching, 4:1 coordinate scaling, and rider timer" },
          { path: "assets/ember/", dir: true },
          { path: "textures/block/cinder_portal.png", depth: 1, note: "16x16 portal interior texture" },
          { path: "lang/en_us.json", depth: 1, note: "Display name (`Cinder Wastes`)" },
        ],
      },
      { type: "h2", id: "define", text: "2. Define the dimension and portal" },
      {
        type: "p",
        text: "`worldgen.preset_floating_isles_demo` gives you a ready `0..128` floating-island `GenConfig`. `portal.PortalSpec` defines frame size, corner rules, coordinate scale (`1.0` to `4.0`), and charge ticks (`60` ticks = 3 seconds).",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/cinder_wastes.blood",
        code: `namespace ember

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

/// Auto-harvest entrypoint called by \`marrow fuse --compile\`.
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
}`,
        disclosureLabel: "Show manifest, package.blood, and cinder_wastes_tests.blood",
        disclosureCode: {
          lang: "blood",
          label: "ember/marrow.blood, package.blood, and cinder_wastes_tests.blood",
          code: `// ember/marrow.blood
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
}`,
        },
      },
      {
        type: "callout",
        tone: "info",
        title: "Matching portals inside a chunk",
        text: "When you already have a `worldgen.ChunkWork`, call `worldgen.match_portal_in_chunk` to avoid copying the slice yourself. Use `portal.find_safe_pad` at the destination to locate a solid 3D landing spot with headroom.",
      },
      { type: "h2", id: "bundle", text: "3. Test and bundle into pack.clot" },
      {
        type: "p",
        text: "Verify frame matching, scaling, and the charge timer, then fuse and compile `ember` (or a parent `mods/` folder) into `pack.clot` with `marrow.lock` v2 (`blake3_hex`). For persistent cross-dimension block pools and per-face I/O across portals, use `world_pool.WorldPool` (`DimPos` + generational `WorldHandle`) and `world_pool.SidePortTable`.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json`,
      },
      { type: "h2", id: "capture", text: "4. Ignite and step through headlessly" },
      {
        type: "p",
        text: "Start standalone vanilla Minecraft (`1.21.1` or `26.1.2`) with `--seed 0x6D6172726F77 --agent --headless`. Build a 4x5 blackstone frame, ignite it, start a `fixed_step` clip via `POST /record/start`, and walk inside.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "marrow drive",
            lang: "shell",
            code: `# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
marrow drive act '{"type":"cmd","text":"/fill -1 64 4 2 68 4 minecraft:polished_blackstone hollow"}'
marrow drive goto 0 64 1
marrow drive look 0 -7
marrow drive interact 0 65 4
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"portal-rust.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive goto 0 64 4
marrow drive wait --frames 180
marrow drive shot --stage final -o portal-rust.png
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"`,
          },
          {
            label: "marrow mcp (stdio JSON-RPC)",
            lang: "json",
            code: `[
  { "name": "mc_act", "arguments": { "type": "cmd", "text": "/execute in ember:cinder_wastes run tp @p 0 72 0" } },
  { "name": "mc_wait", "arguments": { "frames": 30 } },
  { "name": "mc_screenshot", "arguments": { "stage": "final" } }
]`,
          },
        ],
      },
      { type: "h2", id: "tweak", text: "5. Shift the fog color on save" },
      {
        type: "p",
        text: "Keep `marrow dev ember` running. Change `CINDER_FOG_RGBA` from rust red (`0x8F2D1AFF`) to ash violet (`0x4B1D52FF`), save, and re-run the exact same script at `--seed 0x6D6172726F77`.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/cinder_wastes.blood",
        code: `// Before:
// pub const CINDER_FOG_RGBA: u32 = 0x8F2D1AFFu32

// After:
pub const CINDER_FOG_RGBA: u32 = 0x4B1D52FFu32`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"portal-violet.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive goto 0 64 4
marrow drive wait --frames 180
marrow drive shot --stage final -o portal-violet.png
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"
marrow diff-png portal-rust.png portal-violet.png --out-diff portal-diff.png`,
      },
      { type: "h2", id: "compare", text: "6. Compare both transition clips" },
      {
        type: "p",
        text: "Both clips share `--seed 0x6D6172726F77`, `fixed_step` pacing, and the exact same floating island layout. Only the Cinder Wastes fog tint changes.",
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "video",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Cinder Wastes portal: rust red vs. ash violet fog",
          badge: "seed 0x6D6172726F77 · fixed-step · 30 fps · 45 frames",
          command: "POST /record/start {\"path\":\"portal-violet.mp4\",\"pace\":\"fixed_step\",\"fps\":60} -> marrow drive goto 0 64 4 && marrow drive wait --frames 180 -> POST /record/stop",
          before: {
            label: "Before · Rust red fog",
            note: "0x8F2D1AFF",
            command: "POST /record/start {\"path\":\"portal-rust.mp4\",\"pace\":\"fixed_step\",\"fps\":60}",
            pending: false,
            src: "/media/docs/first-dimension-compare-before.webm",
            poster: "/media/docs/first-dimension-compare-before-poster.webp",
          },
          after: {
            label: "After · Ash violet fog",
            note: "0x4B1D52FF",
            command: "POST /record/start {\"path\":\"portal-violet.mp4\",\"pace\":\"fixed_step\",\"fps\":60}",
            pending: false,
            src: "/media/docs/first-dimension-compare-after.webm",
            poster: "/media/docs/first-dimension-compare-after-poster.webp",
          },
          caption: "Same portal transition with rust-red versus ash-violet Cinder Wastes fog.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 3. Your first animation
  // -------------------------------------------------------------------------
  {
    slug: "first-animation",
    group: WORLD_GROUP,
    title: "Animations",
    short: "Animations",
    readTime: "5 min",
    summary: "Build a spinning rune ring and bobbing wing rig with marrow/anim Bedrock JSON and a marrow/expr Molang expression, record a fixed-step loop, double the speed, and compare.",
    blocks: [
      CAPTURE_STATUS,
      {
        type: "p",
        text: "**Goal:** Animate an **Ember Relic** crest with a spinning `rune_ring` loaded from Bedrock `*.animation.json` and two wings driven by a live `marrow/expr` Molang curve (`math.sin(query.anim_time * 360) * 15`). Record a fixed-step 2-second loop, double the speed on save, and compare both loops.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "Place the Bedrock keyframe clip under `assets/ember/animations/`. Keep the 4-bone `anim.Skeleton`, compiled `expr.Program`, and pose solver in `ember/relic_anim.blood`:",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets, .Render]`, `hooks: [.Init, .ClientTick]`)" },
          { path: "package.blood", note: "Depends on `anim`, `expr`, and `math`" },
          { path: "relic_anim.blood", note: "4-bone skeleton, Bedrock clip player, and Molang wing curve" },
          { path: "relic_anim_tests.blood", note: "Tests skeleton order, JSON parse, Molang value, and 2x playback" },
          { path: "assets/ember/", dir: true },
          { path: "animations/ember_relic.animation.json", depth: 1, note: "Bedrock `1.8.0` animation clip (rotations in degrees)" },
        ],
      },
      { type: "h2", id: "define", text: "2. Combine Bedrock keyframes and Molang" },
      {
        type: "p",
        text: "`anim.parse_bedrock_animations` converts Bedrock degree rotations into radians on load. `expr.compile` compiles Molang text once into compact bytecode. Like Bedrock, `math.sin` in `marrow/expr` takes **degrees**, and `expr.eval` executes on a fixed 64-slot stack with zero heap allocations.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/relic_anim.blood",
        code: `namespace ember

/// Playback speed multiplier for the rune ring clip. Double to 2.0f32 for 2x spin.
pub const RING_SPEED: f32 = 1.0f32

/// Molang curve driving symmetrical wing roll in degrees (math.sin takes degrees).
pub const WING_EXPR_SRC: str = "math.sin(query.anim_time * 360) * 15"

/// Number of bones in the Ember Relic rig.
pub const RELIC_BONES: u64 = 4u64
/// Root bone index.
pub const BONE_ROOT: u64 = 0u64
/// Spinning rune ring bone index.
pub const BONE_RING: u64 = 1u64
/// Left wing bone index.
pub const BONE_WING_L: u64 = 2u64
/// Right wing bone index.
pub const BONE_WING_R: u64 = 3u64

/// Reusable runtime animation state for one Ember Relic instance.
pub struct RelicRig {
    /// Hierarchy where every parent index precedes its children.
    pub skel: anim.Skeleton
    /// Parsed Bedrock animation clips.
    pub clips: Vec<anim.AnimClip>
    /// Active clip playback cursor and speed multiplier.
    pub player: anim.AnimPlayer
    /// Scratch pose buffer used during crossfade blending.
    pub scratch: anim.Pose
    /// Evaluated local pose for the current frame.
    pub pose: anim.Pose
    /// Compiled Molang bytecode for the bobbing wing angle.
    pub wing_expr: expr.Program
}

/// Builds the 4-bone Ember Relic skeleton.
pub fn relic_skeleton() -> anim.Skeleton {
    let bones: Vec<anim.BoneDef> = Vec.with_capacity<anim.BoneDef>(RELIC_BONES)
    let id_q: anim.Quat = anim.quat_identity()
    let one: (f32, f32, f32) = (1.0f32, 1.0f32, 1.0f32)
    bones.push(anim.BoneDef {
        name_hash: anim.hash_name("root"), parent: -1i16
        pivot_x: 0.0f32, pivot_y: 0.5f32, pivot_z: 0.0f32
        bind_rot: id_q, bind_scale: one
    })
    bones.push(anim.BoneDef {
        name_hash: anim.hash_name("rune_ring"), parent: 0i16
        pivot_x: 0.0f32, pivot_y: 0.5f32, pivot_z: 0.0f32
        bind_rot: id_q, bind_scale: one
    })
    bones.push(anim.BoneDef {
        name_hash: anim.hash_name("wing_left"), parent: 0i16
        pivot_x: -0.35f32, pivot_y: 0.6f32, pivot_z: 0.0f32
        bind_rot: id_q, bind_scale: one
    })
    bones.push(anim.BoneDef {
        name_hash: anim.hash_name("wing_right"), parent: 0i16
        pivot_x: 0.35f32, pivot_y: 0.6f32, pivot_z: 0.0f32
        bind_rot: id_q, bind_scale: one
    })
    anim.Skeleton { bones: move bones }
}

/// Compiles the Molang wing curve once into reusable bytecode.
pub fn compile_wing_expr() -> expr.Program fails { expr.ExprError } {
    expr.compile(WING_EXPR_SRC)?
}

/// Parses the Bedrock JSON file and attaches a compiled Molang wing program.
pub fn create_relic_rig(
    anim_json: str,
    wing_expr: expr.Program,
) -> RelicRig fails { anim.AnimError } {
    let skel: anim.Skeleton = relic_skeleton()
    let clips: Vec<anim.AnimClip> = anim.parse_bedrock_animations(anim_json)?
    let player: anim.AnimPlayer = anim.AnimPlayer.new()
    player.speed = RING_SPEED
    anim.AnimPlayer.play(mut player, 0i32, 0.0f32)
    let scratch: anim.Pose = anim.pose_bind(skel)
    let pose: anim.Pose = anim.pose_bind(skel)
    RelicRig {
        skel: move skel
        clips: move clips
        player: move player
        scratch: move scratch
        pose: move pose
        wing_expr: move wing_expr
    }
}

/// Advances the rig by dt_s seconds and writes 4 affine bone matrices to out_mats.
pub fn step_relic_rig(
    mut rig: RelicRig,
    dt_s: f32,
    mut out_mats: [anim.Mat3x4],
) -> u32 fails { expr.ExprError } {
    anim.AnimPlayer.advance(mut rig.player, dt_s)
    anim.sample_player(
        rig.skel,
        rig.clips.view_of(),
        rig.player,
        mut rig.scratch,
        mut rig.pose,
    )
    let vars: [expr.VarBinding; 1] = [
        expr.VarBinding.new("query.anim_time", rig.player.cur_time.to_f64()),
    ]
    let deg: f64 = expr.eval(rig.wing_expr, vars, expr.DEFAULT_MAX_STEPS)?
    let rad: f32 = deg.to_f32() * math.DEG_TO_RAD
    rig.pose.rot[BONE_WING_L] = anim.quat_from_euler_zyx(0.0f32, 0.0f32, rad)
    rig.pose.rot[BONE_WING_R] = anim.quat_from_euler_zyx(0.0f32, 0.0f32, -rad)
    anim.solve_world_palette(rig.skel, rig.pose, mut out_mats)
}`,
        disclosureLabel: "Show ember_relic.animation.json",
        disclosureCode: {
          lang: "json",
          label: "assets/ember/animations/ember_relic.animation.json",
          code: `{
  "format_version": "1.8.0",
  "animations": {
    "animation.ember_relic.idle": {
      "loop": true,
      "animation_length": 2.0,
      "bones": {
        "root": {
          "position": {
            "0.0": { "post": [0, 0.0, 0], "lerp_mode": "catmullrom" },
            "1.0": { "post": [0, 0.18, 0], "lerp_mode": "catmullrom" },
            "2.0": [0, 0.0, 0]
          }
        },
        "rune_ring": {
          "rotation": {
            "0.0": [0, 0, 0],
            "0.5": [0, 90, 0],
            "1.0": [0, 180, 0],
            "1.5": [0, 270, 0],
            "2.0": [0, 360, 0]
          }
        }
      }
    }
  }
}`,
        },
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/relic_anim_tests.blood",
        code: `namespace ember

test "skeleton is valid and Molang peaks at +15 deg at t = 0.25 s" {
    let skel: anim.Skeleton = relic_skeleton()
    assert anim.skeleton_is_valid(skel)

    let peak: f64 = try {
        let prog: expr.Program = expr.compile(WING_EXPR_SRC)?
        let vars: [expr.VarBinding; 1] = [expr.VarBinding.new("query.anim_time", 0.25f64)]
        expr.eval(prog, vars, expr.DEFAULT_MAX_STEPS)?
    } catch {
        _ => { assert false; 0.0f64 },
    }
    assert std.f64.abs(peak - 15.0f64) < 0.0001f64

    let p: anim.AnimPlayer = anim.AnimPlayer.new()
    p.speed = 2.0f32
    anim.AnimPlayer.play(mut p, 0i32, 0.0f32)
    anim.AnimPlayer.advance(mut p, 0.5f32)
    assert std.f32.abs(p.cur_time - 1.0f32) < 0.0001f32
}`,
      },
      { type: "h2", id: "bundle", text: "3. Test and bundle into pack.clot" },
      {
        type: "p",
        text: "Run your animation test and fuse `ember`. The animation JSON packs into slot 4 (`SECT_ASSET_VFS`), and compiled model packs live in slot 12 (`SECT_MODELS_PACK`).",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json`,
      },
      { type: "h2", id: "capture", text: "4. Record a fixed-step 2-second loop" },
      {
        type: "p",
        text: "Spawn the relic on a flat world with `--seed 0x6D6172726F77 --agent --headless`. Record 120 frames at 60 fps via `POST /record/start` (`pace: \"fixed_step\"`) so one clip matches the exact 2.0-second cycle.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "marrow drive",
            lang: "shell",
            code: `# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
marrow drive act '{"type":"cmd","text":"/summon ember:ember_relic 0 65 3"}'
marrow drive goto 0 64 0
marrow drive look 0 2
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"relic-1x.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 30
marrow drive shot --stage final -o relic-1x-f30.png
marrow drive wait --frames 90
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"`,
          },
          {
            label: "marrow mcp (frame 30)",
            lang: "json",
            code: `[
  { "name": "mc_act", "arguments": { "type": "cmd", "text": "/summon ember:ember_relic 0 65 3" } },
  { "name": "mc_wait", "arguments": { "frames": 30 } },
  { "name": "mc_screenshot", "arguments": { "stage": "final" } }
]`,
          },
        ],
      },
      { type: "h2", id: "tweak", text: "5. Double the rotation speed on save" },
      {
        type: "p",
        text: "With `marrow dev ember` running, change `RING_SPEED` from `1.0f32` to `2.0f32` and save. Re-run the exact same 120-frame capture at `--seed 0x6D6172726F77`.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/relic_anim.blood",
        code: `// Before:
// pub const RING_SPEED: f32 = 1.0f32

// After:
pub const RING_SPEED: f32 = 2.0f32`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"relic-2x.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 30
marrow drive shot --stage final -o relic-2x-f30.png
marrow drive wait --frames 90
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"
marrow diff-png relic-1x-f30.png relic-2x-f30.png --out-diff relic-diff.png`,
      },
      { type: "h2", id: "compare", text: "6. Compare 1x vs. 2x side by side" },
      {
        type: "p",
        text: "Both loops start on the exact same tick with `--seed 0x6D6172726F77`. At frame 30 (0.5 s), the 1x ring reaches 90 degrees while the 2x ring reaches 180 degrees.",
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "video",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Ember Relic: 1.0x vs. 2.0x rotation speed",
          badge: "seed 0x6D6172726F77 · fixed-step · 30 fps · 60 frames",
          command: "POST /record/start {\"path\":\"relic-2x.mp4\",\"pace\":\"fixed_step\",\"fps\":60} -> marrow drive wait --frames 120 -> POST /record/stop",
          before: {
            label: "Before · 1.0x speed",
            note: "RING_SPEED = 1.0",
            command: "POST /record/start {\"path\":\"relic-1x.mp4\",\"pace\":\"fixed_step\",\"fps\":60}",
            pending: false,
            src: "/media/docs/first-animation-compare-before.webm",
            poster: "/media/docs/first-animation-compare-before-poster.webp",
          },
          after: {
            label: "After · 2.0x speed",
            note: "RING_SPEED = 2.0",
            command: "POST /record/start {\"path\":\"relic-2x.mp4\",\"pace\":\"fixed_step\",\"fps\":60}",
            pending: false,
            src: "/media/docs/first-animation-compare-after.webm",
            poster: "/media/docs/first-animation-compare-after-poster.webp",
          },
          caption: "One 2.0 s fixed-step loop comparing 1x and 2x rune-ring rotation speed.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 4. Your first particle and sound
  // -------------------------------------------------------------------------
  {
    slug: "first-effects",
    group: WORLD_GROUP,
    title: "Particles & sound",
    short: "Particles & sound",
    readTime: "6 min",
    summary: "Emit a glowing marrow/particle burst and synthesize a metallic clang and seamless looping ambient hum with marrow/audio using zero external audio files, then tweak color and pitch.",
    blocks: [
      CAPTURE_STATUS,
      {
        type: "p",
        text: "**Goal:** Emit a glowing additive spark burst with `marrow/particle`, plus a synthesized metallic anvil clang and a seamless looping forge hum with `marrow/audio`. You need **zero** external `.ogg` or `.wav` files. Tweak spark color and pitch on save, and compare both clips at `--seed 0x6D6172726F77`.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "All audio renders cleanly from deterministic Blood DSP math. Only the optional particle sprite lives under `assets/ember/`:",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets, .Render]`, `hooks: [.Init, .ClientTick]`)" },
          { path: "package.blood", note: "Depends on `particle`, `audio`, and `content`" },
          { path: "effects.blood", note: "Spark burst emitter, metallic clang synth, and ambient hum loop" },
          { path: "effects_tests.blood", note: "Tests burst count, 32-byte GPU pack, WAV header, and hum length" },
          { path: "assets/ember/", dir: true },
          { path: "textures/particle/ember_spark.png", depth: 1, note: "Optional 8x8 white spark sprite (tinted at runtime)" },
        ],
      },
      {
        type: "table",
        headers: ["Preset", "Signature", "Typical use"],
        rows: [
          ["synth_ui_click", "`(sr)`", "Crisp button press"],
          ["synth_wrench_click", "`(sr)`", "Two-stage metallic ratchet"],
          ["synth_machine_hum", "`(sr, dur_s, base_hz)`", "Seamless looping ambient hum"],
          ["synth_energy_zap", "`(sr)`", "High-voltage arc spark"],
          ["synth_teleport_whoosh", "`(sr)`", "Portal travel sweep"],
        ],
      },
      { type: "h2", id: "define", text: "2. Emit sparks and synthesize both sounds" },
      {
        type: "p",
        text: "`particle.ParticlePool` stores every attribute in flat SoA arrays, and `particle.pack_instances` writes tight 32-byte camera-relative GPU records. For audio, layer three inharmonic partials with a bandpass noise click for the clang, and call `audio.synth_machine_hum` for a loop that already snaps its pitch to whole cycles.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/effects.blood",
        code: `namespace ember

/// Spawn tint of each forge spark (0xRRGGBBAA). Change to recolor the burst.
pub const SPARK_COLOR_START: u32 = 0xFF6B2BFFu32
/// Fade-out tint at the end of a spark's life (0xRRGGBBAA).
pub const SPARK_COLOR_END: u32 = 0xFACC1500u32
/// Fundamental pitch of the metallic anvil clang in Hz.
pub const CLANG_BASE_HZ: f32 = 620.0f32
/// Fundamental pitch of the looping forge ambient hum in Hz.
pub const HUM_BASE_HZ: f32 = 60.0f32

/// Sample count for a 0.35 s clang at 22,050 Hz.
pub const CLANG_SAMPLES: u64 = 7_718u64

/// Emits 40 fullbright additive sparks from a rising ring at (x, y, z).
pub fn spawn_forge_burst(
    mut pool: particle.ParticlePool,
    x: f64,
    y: f64,
    z: f64,
    mut rng: u64,
) -> u32 {
    let def: particle.EmitterDef = particle.EmitterDef.default()
    def.shape = particle.EmitterShape.Ring
    def.radius = 0.45f32
    def.speed_min = 1.8f32
    def.speed_max = 3.6f32
    def.vel_y = 2.2f32
    def.gravity = 9.0f32
    def.drag = 1.2f32
    def.life_min = 0.30f32
    def.life_max = 0.65f32
    def.size_start = 0.18f32
    def.size_end = 0.02f32
    def.col_start = SPARK_COLOR_START
    def.col_end = SPARK_COLOR_END
    def.blend = particle.BlendKind.Additive
    def.emissive = 255u8
    particle.emit_burst(mut pool, def, x, y, z, 40u32, mut rng)
}

/// Synthesizes a clean-room metallic anvil clang with zero audio asset files.
pub fn synth_anvil_clang(base_hz: f32, seed: u64) -> audio.AudioClip {
    let sr: u32 = audio.DEFAULT_SAMPLE_RATE
    let sr_f: f32 = sr.to_f32()
    let samples: Vec<f32> = Vec.with_capacity<f32>(CLANG_SAMPLES)
    let rng: u64 = seed
    let bp: audio.Biquad = audio.Biquad.bandpass(sr_f, base_hz * 1.6f32, 2.8f32)
    let ring_env: audio.Adsr = audio.Adsr {
        attack_s: 0.001f32
        decay_s: 0.26f32
        sustain: 0.0f32
        release_s: 0.08f32
    }
    let hit_env: audio.Adsr = audio.Adsr {
        attack_s: 0.0005f32
        decay_s: 0.012f32
        sustain: 0.0f32
        release_s: 0.006f32
    }
    let i: u64 = 0u64
    while i < CLANG_SAMPLES {
        let t: f32 = i.to_f32() / sr_f
        let p0: f32 = t * base_hz
        let p1: f32 = t * base_hz * 1.49f32
        let p2: f32 = t * base_hz * 2.71f32
        let ring: f32 = audio.osc_sample(audio.OscKind.Sine, p0, mut rng) * 0.55f32
            + audio.osc_sample(audio.OscKind.Sine, p1, mut rng) * 0.30f32
            + audio.osc_sample(audio.OscKind.Triangle, p2, mut rng) * 0.18f32
        let noise: f32 = audio.osc_sample(audio.OscKind.Noise, 0.0f32, mut rng)
        let clack: f32 = audio.Biquad.process(mut bp, noise)
        let g_ring: f32 = audio.adsr_gain(ring_env, t, 0.27f32)
        let g_hit: f32 = audio.adsr_gain(hit_env, t, 0.012f32)
        samples.push(audio.soft_clip((ring * g_ring + clack * g_hit * 0.6f32) * 1.3f32))
        i += 1u64
    }
    let view: [f32] = samples.view_of_mut()
    audio.normalize_peak(mut view, 0.85f32)
    audio.AudioClip { sample_rate: sr, channels: 1u16, samples: move samples }
}

/// Synthesizes a seamless 2.0-second ambient forge hum loop.
pub fn synth_forge_hum(base_hz: f32) -> audio.AudioClip {
    audio.synth_machine_hum(audio.DEFAULT_SAMPLE_RATE, 2.0f32, base_hz)
}`,
        disclosureLabel: "Show ParticleDef/SoundDef registration and effects_tests.blood",
        disclosureCode: {
          lang: "blood",
          label: "ember/effects_tests.blood",
          code: `namespace ember

/// Registers the spark particle and sound event definitions into a content pack.
pub fn register_effects(mut pack: content.ContentPackBuilder) {
    let pdef: content.ParticleDef = content.ParticleDef {
        id_hash: 0u64, name_off: 0u32, name_len: 0u32
        color_rgba: SPARK_COLOR_START
        size: 0.18f32, gravity: 9.0f32
        lifetime_ticks: 13u16, tex_id: 1u32, flags: 1u32
    }
    let sdef: content.SoundDef = content.SoundDef {
        id_hash: 0u64, name_off: 0u32, name_len: 0u32
        subtitle_off: 0u32, subtitle_len: 0u32
        volume: 0.9f32, pitch: 1.0f32, range: 24.0f32, flags: 0u32
    }
    content.ContentPackBuilder.add_particle(mut pack, "ember", "forge_spark", pdef)
    content.ContentPackBuilder.add_sound(mut pack, "ember", "anvil_clang", "subtitles.ember.clang", sdef)
}

/// Auto-harvest entrypoint called by \`marrow fuse --compile\`.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    register_effects(mut pack)
}

test "burst packs 40 additive instances and clang encodes valid PCM16 WAV" {
    let pool: particle.ParticlePool = particle.ParticlePool.new(64u32)
    let rng: u64 = 0x6D6172726F77u64
    let n: u32 = spawn_forge_burst(mut pool, 0.0f64, 65.0f64, 2.0f64, mut rng)
    assert n == 40u32

    particle.ParticlePool.step(mut pool, 0.05f32)
    let gpu_buf: Vec<u8> = Vec.filled<u8>(64u64 * particle.PARTICLE_INSTANCE_BYTES, 0u8)
    let dst: [u8] = gpu_buf.view_of_mut()
    let packed: u32 = particle.pack_instances(
        pool, 0.0f64, 65.0f64, 0.0f64, particle.BLEND_ADDITIVE, mut dst,
    )
    assert packed == 40u32

    let clang: audio.AudioClip = synth_anvil_clang(CLANG_BASE_HZ, 0x6D6172726F77u64)
    let wav: Vec<u8> = audio.encode_wav_pcm16(clang)
    assert wav.len() == audio.WAV_HEADER_BYTES + CLANG_SAMPLES * 2u64
    let raw: [u8] = wav.view_of()
    assert raw[0] == 0x52u8 && raw[1] == 0x49u8 && raw[2] == 0x46u8 && raw[3] == 0x46u8

    let hum: audio.AudioClip = synth_forge_hum(HUM_BASE_HZ)
    assert hum.sample_rate == audio.DEFAULT_SAMPLE_RATE
    assert hum.samples.len() == 44_100u64
}`,
        },
      },
      {
        type: "callout",
        tone: "info",
        title: "Custom seamless loops",
        text: "If you write your own ambient loop from oscillators instead of calling `audio.synth_machine_hum`, pass its sample slice to `audio.fade_loop_seam` to remove clicks at the wrap boundary.",
      },
      { type: "h2", id: "bundle", text: "3. Test and bundle into pack.clot" },
      {
        type: "p",
        text: "Run your particle and WAV encoding tests, then fuse `ember` into `pack.clot`.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json`,
      },
      { type: "h2", id: "capture", text: "4. Record a fixed-step burst clip" },
      {
        type: "p",
        text: "Launch standalone vanilla Minecraft (`1.21.1` or `26.1.2`) with `--seed 0x6D6172726F77 --agent --headless`. Place the Ember Forge, trigger the burst and clang, and record 60 fixed-step frames.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "marrow drive",
            lang: "shell",
            code: `# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
marrow drive act '{"type":"cmd","text":"/time set 18000"}'
marrow drive cmd "/setblock 0 64 2 ember:forge"
marrow drive goto 0 64 0
marrow drive look 0 22
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"effects-amber.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive interact 0 64 2
marrow drive wait --frames 12
marrow drive shot --stage final -o effects-amber-f12.png
marrow drive wait --frames 48
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"`,
          },
          {
            label: "marrow mcp (frame 12)",
            lang: "json",
            code: `[
  { "name": "mc_act", "arguments": { "type": "cmd", "text": "/time set 18000" } },
  { "name": "mc_wait", "arguments": { "frames": 12 } },
  { "name": "mc_screenshot", "arguments": { "stage": "final" } }
]`,
          },
        ],
      },
      { type: "h2", id: "tweak", text: "5. Tweak spark color and pitch on save" },
      {
        type: "p",
        text: "With `marrow dev ember` active, switch the sparks from amber to jade and raise both audio frequencies. Save and re-run at `--seed 0x6D6172726F77`.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/effects.blood",
        code: `// Before:
// pub const SPARK_COLOR_START: u32 = 0xFF6B2BFFu32
// pub const SPARK_COLOR_END: u32 = 0xFACC1500u32
// pub const CLANG_BASE_HZ: f32 = 620.0f32
// pub const HUM_BASE_HZ: f32 = 60.0f32

// After:
pub const SPARK_COLOR_START: u32 = 0x4ADE80FFu32
pub const SPARK_COLOR_END: u32 = 0x16A34A00u32
pub const CLANG_BASE_HZ: f32 = 980.0f32
pub const HUM_BASE_HZ: f32 = 90.0f32`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"effects-jade.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive interact 0 64 2
marrow drive wait --frames 12
marrow drive shot --stage final -o effects-jade-f12.png
marrow drive wait --frames 48
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"
marrow diff-png effects-amber-f12.png effects-jade-f12.png --out-diff effects-diff.png`,
      },
      { type: "h2", id: "compare", text: "6. Compare amber vs. jade side by side" },
      {
        type: "p",
        text: "Because both runs share `--seed 0x6D6172726F77` and `fixed_step` pacing, every spark follows the exact same arc. Only the burst palette and synthesized clang and hum pitches change.",
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "video",
          seed: 0x6D6172726F77,
          pending: false,
          hasAudio: true,
          label: "Ember Forge burst: amber (620 Hz) vs. jade (980 Hz)",
          badge: "seed 0x6D6172726F77 · fixed-step · 30 fps · 45 frames",
          command: "POST /record/start {\"path\":\"effects-jade.mp4\",\"pace\":\"fixed_step\",\"fps\":60} -> marrow drive interact 0 64 2 && marrow drive wait --frames 60 -> POST /record/stop",
          before: {
            label: "Before · Amber · 620 Hz",
            note: "0xFF6B2BFF · hum 60 Hz",
            command: "POST /record/start {\"path\":\"effects-amber.mp4\",\"pace\":\"fixed_step\",\"fps\":60}",
            pending: false,
            src: "/media/docs/first-effects-compare-before.webm",
            poster: "/media/docs/first-effects-compare-before-poster.webp",
          },
          after: {
            label: "After · Jade · 980 Hz",
            note: "0x4ADE80FF · hum 90 Hz",
            command: "POST /record/start {\"path\":\"effects-jade.mp4\",\"pace\":\"fixed_step\",\"fps\":60}",
            pending: false,
            src: "/media/docs/first-effects-compare-after.webm",
            poster: "/media/docs/first-effects-compare-after-poster.webp",
          },
          caption: "45 fixed-step frames (30 fps) comparing amber and jade 40-spark bursts with synthesized 620 Hz versus 980 Hz Opus audio.",
        },
      },
    ],
  },
];
