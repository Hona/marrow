import type { DocBlock, DocPage } from "../docsTypes";

const CAPTURE_STATUS: DocBlock = {
  type: "callout",
  tone: "status",
  title: "Status",
  text: "Live on 1.7.10, 1.21.1, 26.1.2.",
};

export const BUILD_GUIDES: DocPage[] = [
  // -------------------------------------------------------------------------
  // 4. Your first block
  // -------------------------------------------------------------------------
  {
    slug: "first-block",
    group: "Tutorials",
    title: "Your first block",
    short: "Your first block",
    readTime: "4 min",
    summary: "Add a glowing Ember Pedestal with its texture, model, blockstate, and localization, fuse it into pack.clot, and compare day vs. night glow headlessly.",
    blocks: [
      CAPTURE_STATUS,
      {
        type: "p",
        text: "**Goal:** Add the **Ember Pedestal** (`ember:pedestal`). It emits warm light (`light_level: 12`), needs a pickaxe, and creates zero ticking Java `BlockEntity` objects. Then place it headlessly and check its glow at midnight.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "Marrow uses standard Minecraft asset folder paths under `assets/<namespace>/`. Put your Blood definition alongside the texture, model, blockstate, and English language file:",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets]`)" },
          { path: "package.blood", note: "Depends on `marrow` and `content`" },
          { path: "lib.blood", note: "Registers `content.BlockDef` and builds the pack" },
          { path: "assets/ember/", dir: true, note: "Packed directly into `SECT_ASSET_VFS`" },
          { path: "textures/block/pedestal.png", depth: 1, note: "16×16 pixel-art block texture" },
          { path: "models/block/pedestal.json", depth: 1, note: "Cube model pointing at the texture" },
          { path: "items/pedestal.json", depth: 1, note: "Optional on 26.x; synthesized from `models/block/pedestal.json` for registered items when omitted" },
          { path: "blockstates/pedestal.json", depth: 1, note: "Maps default state to the model" },
          { path: "lang/en_us.json", depth: 1, note: "Display name (`Ember Pedestal`)" },
        ],
      },
      { type: "h2", id: "define", text: "2. Define the Ember Pedestal in Blood" },
      {
        type: "p",
        text: "Pass a `content.BlockDef` to `ContentPackBuilder.add_block`. Leave `id_hash`, `name_off`, and `name_len` as `0`. The builder fills and sorts them when you call `.finish()`. `BLK_TICKLESS` gives zero per-tick overhead.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/lib.blood",
        code: `namespace ember

/// Light emitted by the Ember Pedestal (0..15).
pub const PEDESTAL_LIGHT: u8 = 12u8

/// Builds the 48-byte \`BlockDef\` for \`ember:pedestal\`.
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

/// Registers \`ember:pedestal\` into a fused content table.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    content.ContentPackBuilder.add_block(mut pack, "ember", "pedestal", pedestal_def())
}`,
        disclosureLabel: "Show manifest, package.blood, model, blockstate & lang JSON",
        disclosureCode: {
          lang: "text",
          label: "ember/marrow.blood, package.blood & assets/ember/ JSON files",
          code: `// ember/marrow.blood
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
}`,
        },
      },
      { type: "h2", id: "bundle", text: "3. Bundle into pack.clot" },
      {
        type: "p",
        text: "Run your tests, then fuse and compile `ember` (or a parent `mods/` folder) into `pack.clot` (for out-of-tree mods, run `marrow sdk install` once or pass `--sdk <dir>` / `MARROW_SDK`). `marrow fuse --compile` defaults to `--release`, auto-harvests `MCNT` into slot 10, supports `--assets-from` and `--merge-clot`, packs `assets/` into slot 4 (`SECT_ASSET_VFS`), embeds `MMAP` and `BWIN`/`BMAC`/`BLNX` (`BMOD` alias) in slot 5, embeds `MCPT` in slot 6, and writes `marrow.lock` v2 with `blake3_hex`. For `MCNT` definitions, define a top-level `pub fn register_content(mut pack: content.ContentPackBuilder)` or `pub fn register_<mod>_content(mut pack: content.ContentPackBuilder)` (no `pack` dependency needed in `package.blood`). For custom multi-section `.clot` output, `marrow fuse --compile` prefers `pub fn build_<mod>_mcnt_clot() -> Vec<u8>`, `build_<mod>_companion_clot`, `build_content_clot`, or `build_mod_clot` in that order. Slot 10 (`SECT_CONTENT_DEFS`, `MCNT`) supports 16 fixed-stride tables plus trailing `MSH2` multi-box voxel shapes (outline, collision, raycast channels) and the `MBSP` `TBL_STATE_PROP` index pool via `content.ContentPackBuilder`.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json`,
      },
      { type: "h2", id: "place", text: "4. Place and photograph headlessly" },
      {
        type: "p",
        text: "Start a flat world with `--seed 0x6D6172726F77`, place the pedestal at `0,64,2`, and take two shots from the same angle: noon (`time set 6000`) and midnight (`time set 18000`).",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow drive goto 0 64 0
marrow drive look 0 29
marrow drive cmd "/setblock 0 64 2 ember:pedestal"
marrow drive act '{"type":"cmd","text":"/time set 6000"}'
marrow drive wait --frames 10
marrow drive shot --stage final -o pedestal-day.png
marrow drive act '{"type":"cmd","text":"/time set 18000"}'
marrow drive wait --frames 10
marrow drive shot --stage final -o pedestal-night.png`,
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Ember Pedestal: day vs. night glow",
          badge: "seed 0x6D6172726F77 · identical camera",
          command: "marrow drive cmd '/setblock 0 64 2 ember:pedestal' && marrow drive shot -o pedestal-night.png",
          before: { label: "Daytime (6000)", note: "light_level: 12", src: "/media/docs/first-block-compare-before.webp" },
          after: { label: "Midnight (18000)", note: "warm radial glow", src: "/media/docs/first-block-compare-after.webp" },
          caption: "Same block, player pose, and seed. Only the time of day changes.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 5. Your first weapon (FLAGSHIP GUIDE)
  // -------------------------------------------------------------------------
  {
    slug: "first-weapon",
    group: "Tutorials",
    title: "Your first weapon",
    short: "Your first weapon",
    readTime: "6 min",
    summary: "Build the Ember Blade with custom damage and a crimson slash burst, record a headless combat clip against a zombie, swap one hex color to ice blue, and compare both frame-identical videos side by side.",
    blocks: [
      CAPTURE_STATUS,
      {
        type: "p",
        text: "**Goal:** Build the **Ember Blade** (`ember:blade`) with a crimson slash burst (`0xDC1F3AFF`). Test it headlessly against a zombie and watch the clip inline. Then change **one line** to ice blue (`0x38BDF8FF`), re-run with `--seed 0x6D6172726F77`, and compare both videos side by side with the exact same zombie pose and frame count.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "Drop the item texture and handheld model under `assets/ember/`, and keep the stats, combat formula, and slash burst in `lib.blood`:",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets, .Render]`)" },
          { path: "package.blood", note: "Depends on `marrow`, `content`, `combat`, `particle`" },
          { path: "lib.blood", note: "Blade `ItemDef`, slash color, and particle burst" },
          { path: "tests.blood", note: "Verifies damage curve and zero-alloc particle burst" },
          { path: "assets/ember/", dir: true },
          { path: "textures/item/ember_blade.png", depth: 1, note: "16×16 pixel-art sword sprite" },
          { path: "models/item/blade.json", depth: 1, note: "Inherits `minecraft:item/handheld`" },
          { path: "items/blade.json", depth: 1, note: "Optional on 26.x; synthesized from `models/item/blade.json` when omitted" },
          { path: "lang/en_us.json", depth: 1, note: "Display name (`Ember Blade`)" },
        ],
      },
      {
        type: "p",
        text: "Minecraft 26.x reads item models through `assets/<ns>/items/<id>.json`. When you omit it, `marrow fuse` (and `VirtualPackV2` at runtime) synthesizes a default entry pointing at `models/item/<id>.json`, or `models/block/<id>.json` for registered items without an item model. Explicit `items/<id>.json` files (for example custom selectors or tints) are kept untouched.",
      },
      { type: "h2", id: "code", text: "2. Define the blade and crimson slash" },
      {
        type: "p",
        text: "Put the slash tint in a single constant `SLASH_COLOR` (`0xRRGGBBAA`) so you can tweak it later without hunting through code. `particle.emit_burst` writes straight into a pre-allocated `ParticlePool` with zero heap allocations.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/lib.blood",
        code: `namespace ember

/// Primary slash particle color (0xRRGGBBAA). Change this one line to recolor.
pub const SLASH_COLOR: u32 = 0xDC1F3AFFu32
/// Fade-out color at the end of each spark's lifetime.
pub const SLASH_FADE: u32 = 0xFF8A3D00u32

/// Builds the 88-byte \`ItemDef\` for \`ember:blade\`.
pub fn ember_blade_def() -> content.ItemDef {
    content.ItemDef {
        id_hash: 0u64, name_off: 0u32, name_len: 0u32
        max_stack: 1u16, durability: 1800u32
        rarity: content.RARITY_RARE
        category: content.ITEM_WEAPON
        attack_dmg: 8.5f32, attack_speed: -2.2f32
        mining_speed: 1.5f32, harvest_tier: combat.TIER_DIAMOND
        enchantability: 18u16
        armor_slot: content.ARMOR_NONE
        armor_pts: 0.0f32, toughness: 0.0f32, knockback_res: 0.0f32
        energy_cap: 0u64, nutrition: 0u16, saturation: 0.0f32
        flags: content.ITEM_FIREPROOF | content.ITEM_GLINT
        block_id: 0u32, model_id: 2u32, tab_id: 1u32
    }
}

/// Computes melee damage using Marrow's vanilla-accurate cooldown and crit curve.
pub fn compute_hit(cooldown01: f32, is_crit: bool, sharpness_lvl: u32) -> f32 {
    let ench = combat.sharpness_bonus(sharpness_lvl)
    combat.attack_damage(8.5f32, cooldown01, is_crit, ench, 0u32, 0u32, false)
}

/// Emits a deterministic additive spark ring at the impact point \`(x, y, z)\`.
pub fn spawn_slash(
    mut pool: particle.ParticlePool,
    x: f64,
    y: f64,
    z: f64,
    mut rng: u64,
) -> u32 {
    let def = particle.EmitterDef.default()
    def.shape = particle.EmitterShape.Ring
    def.radius = 0.65f32
    def.speed_min = 2.4f32
    def.speed_max = 4.2f32
    def.life_min = 0.22f32
    def.life_max = 0.40f32
    def.size_start = 0.24f32
    def.size_end = 0.02f32
    def.col_start = SLASH_COLOR
    def.col_end = SLASH_FADE
    def.blend = particle.BlendKind.Additive
    def.emissive = 1u8
    particle.emit_burst(mut pool, def, x, y, z, 36u32, mut rng)
}

/// Registers \`ember:blade\` into a fused content table.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    content.ContentPackBuilder.add_item(mut pack, "ember", "blade", ember_blade_def())
}`,
        disclosureLabel: "Show handheld JSON, manifest, package.blood & unit test",
        disclosureCode: {
          lang: "blood",
          label: "ember/marrow.blood, package.blood & tests.blood",
          code: `// ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["1.21.1", "26.1.2"]
    caps: [.Assets, .Render]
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
        Dep { name: "combat", caps: [] },
        Dep { name: "particle", caps: [] },
    ]
}

// ember/assets/ember/models/item/blade.json:
// { "parent": "minecraft:item/handheld", "textures": { "layer0": "ember:item/ember_blade" } }
// ember/assets/ember/items/blade.json (optional on 26.x; synthesized when omitted):
// { "model": { "type": "minecraft:model", "model": "ember:item/blade" } }

// ember/tests.blood
test "crit deals 1.5x and burst spawns 36 deterministic sparks" {
    let normal = compute_hit(1.0f32, false, 0u32)
    let crit = compute_hit(1.0f32, true, 0u32)
    assert crit > normal * 1.49f32

    let pool = particle.ParticlePool.new(128u32)
    let seed: u64 = 0x6D6172726F77u64
    let n = spawn_slash(mut pool, 0.0f64, 65.0f64, 3.0f64, mut seed)
    assert n == 36u32
    assert pool.col_start[0u64] == SLASH_COLOR
}`,
        },
      },
      { type: "h2", id: "bundle", text: "3. Test and bundle" },
      {
        type: "p",
        text: "Run your in-memory unit tests first, then fuse the mod (and its texture/model) into `pack.clot`.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot`,
      },
      { type: "h2", id: "record", text: "4. Spawn a zombie and record headlessly" },
      {
        type: "p",
        text: "Launch the client headlessly with `--seed 0x6D6172726F77 --agent --headless`, give yourself the blade, spawn a zombie three blocks ahead, start recording via `POST /record/start` with `pace: \"fixed_step\"`, look at the zombie, and swing. Because `fixed_step` ties the simulation clock to the video frame counter, the clip is reproducible down to the exact tick.",
      },
      {
        type: "code",
        lang: "shell",
        label: "test-blade.sh",
        code: `# Launch headless client with fixed seed 0x6D6172726F77 (once per run)
# Read PORT and TOKEN from <gameDir>/.marrow/control.json
marrow drive act '{"type":"cmd","text":"/give @p ember:blade 1"}'
marrow drive act '{"type":"cmd","text":"/summon minecraft:zombie 0 64 3"}'
marrow drive look 0 12
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"slash-crimson.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 8
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 40
marrow drive shot --stage final -o impact-crimson.png
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"`,
      },
      { type: "h2", id: "watch-first", text: "5. Watch your first clip" },
      {
        type: "p",
        text: "Play the recorded impact right here. No manual aiming, screen recorder, or window switching.",
      },
      {
        type: "demo",
        demo: {
          mode: "single",
          kind: "video",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Ember Blade: crimson slash",
          badge: "seed 0x6D6172726F77 · fixed-step · 30 fps · 30 frames",
          command: "marrow drive look 0 12 && marrow drive act '{\"type\":\"attack\",\"target\":[0.0,65.0,3.0]}' && marrow drive shot --stage final -o impact-crimson.png",
          src: "/media/docs/first-weapon-crimson.webm",
          poster: "/media/docs/first-weapon-crimson-poster.webp",
          caption: "Fixed-step crimson slash burst recorded headlessly on vanilla 26.1.2.",
        },
      },
      { type: "h2", id: "tweak", text: "6. Change one line: crimson → ice blue" },
      {
        type: "p",
        text: "Suppose you want a frost variant instead of crimson. Edit line 4 of `ember/lib.blood`, press save to hot-reload via `marrow dev`, and re-run the exact same script with `--seed 0x6D6172726F77`:",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/lib.blood (line 4)",
        code: `// Before:
// pub const SLASH_COLOR: u32 = 0xDC1F3AFFu32
// After:
pub const SLASH_COLOR: u32 = 0x38BDF8FFu32`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `# Re-run the exact same sequence with --seed 0x6D6172726F77
# Read PORT and TOKEN from <gameDir>/.marrow/control.json
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"slash-ice.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 8
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 40
marrow drive shot --stage final -o impact-ice.png
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"

# Quantify the pixel diff and render a 5x highlight PNG
marrow diff-png impact-crimson.png impact-ice.png --out-diff impact-diff.png`,
      },
      { type: "h2", id: "compare", text: "7. Compare both videos side by side" },
      {
        type: "p",
        text: "Both runs used `--seed 0x6D6172726F77` and `--fixed-step`, so the zombie pose, knockback arc, grass pixels, and spark positions are **identical**. Only the slash color changed.",
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "video",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Ember Blade: crimson vs. ice blue",
          badge: "seed 0x6D6172726F77 · fixed-step · 30 fps · 30 frames",
          command: "marrow diff-png impact-crimson.png impact-ice.png --out-diff impact-diff.png",
          before: {
            label: "Before · Crimson",
            note: "0xDC1F3AFF",
            src: "/media/docs/first-weapon-compare-before.webm",
            poster: "/media/docs/first-weapon-compare-before-poster.webp",
          },
          after: {
            label: "After · Ice blue",
            note: "0x38BDF8FF",
            src: "/media/docs/first-weapon-compare-after.webm",
            poster: "/media/docs/first-weapon-compare-after-poster.webp",
          },
          caption: "Synced playback: identical seed, identical simulation frames, only SLASH_COLOR changed.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 6. Your first entity
  // -------------------------------------------------------------------------
  {
    slug: "first-entity",
    group: "Tutorials",
    title: "Your first entity",
    short: "Your first entity",
    readTime: "5 min",
    summary: "Build the Cinder Wisp, a floating companion using EntityDef, EntityWorld, GoalRunner, AStar3D, and a bobbing anim rig, then record it following you.",
    blocks: [
      CAPTURE_STATUS,
      {
        type: "p",
        text: "**Goal:** Build the **Cinder Wisp** (`ember:cinder_wisp`), a floating companion. It plans flight paths with `ai.AStar3D`, switches idle and follow goals with `ai.GoalRunner`, and bobs using `anim.AnimClip`. Spawn it headlessly, walk away, and watch it follow.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets, .WorldRead]`)" },
          { path: "package.blood", note: "Depends on `marrow`, `content`, `ai`, `anim`" },
          { path: "wisp.blood", note: "`EntityDef`, `GoalRunner`, `AStar3D`, and bobbing rig" },
          { path: "assets/ember/", dir: true },
          { path: "textures/entity/cinder_wisp.png", depth: 1, note: "32×32 wisp sprite sheet" },
          { path: "lang/en_us.json", depth: 1, note: "Display name (`Cinder Wisp`)" },
        ],
      },
      { type: "h2", id: "define", text: "2. Define the entity, goals, and bobbing rig" },
      {
        type: "p",
        text: "`ai.EntityWorld` stores positions, velocities, and HP in flat columns keyed by generational `EntityId` handles. `ai.GoalRunner` resolves exclusive goals (`GOAL_MOVE`, `GOAL_LOOK`) by priority bitmask with zero virtual dispatch.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/wisp.blood",
        code: `namespace ember

/// Vertical bob height in blocks (tweak to change how lively the wisp feels).
pub const WISP_BOB_HEIGHT: f32 = 0.18f32

/// Builds the 56-byte \`EntityDef\` for \`ember:cinder_wisp\`.
pub fn wisp_def() -> content.EntityDef {
    content.EntityDef {
        id_hash: 0u64, name_off: 0u32, name_len: 0u32
        width: 0.45f32, height: 0.45f32, eye_height: 0.25f32
        max_hp: 16.0f32, move_speed: 0.34f32
        attack_dmg: 0.0f32, armor: 0.0f32
        tracking_range: 48u16, update_interval: 2u8
        spawn_group: content.SPAWN_AMBIENT
        flags: content.ENT_FIRE_IMMUNE | content.ENT_SUMMONABLE | content.ENT_SAVEABLE
        model_id: 10u32
    }
}

/// Spawns one wisp into \`world\` and configures follow + wander goals.
pub fn spawn_wisp(mut world: ai.EntityWorld, x: f64, y: f64, z: f64) -> (ai.EntityId, ai.GoalRunner) {
    let id = world.spawn(10u32, 0i32, x, y, z, 0.225f32, 0.45f32, 16.0f32)
    let goals = ai.GoalRunner.new()
    let _g0 = goals.add(ai.goal_slot(1u16, 0u8, ai.GOAL_MOVE | ai.GOAL_LOOK)) // follow owner
    let _g1 = goals.add(ai.goal_slot(2u16, 1u8, ai.GOAL_MOVE))                // gentle hover
    (id, goals)
}

/// Plans a bounded 3D flying path from \`start\` to \`goal\` over a voxel passability grid.
pub fn plan_flight(
    mut solver: ai.AStar3D,
    solid: [u8],
    start: ai.BlockPos,
    goal: ai.BlockPos,
    mut out_path: Vec<ai.BlockPos>,
) -> ai.PathResult {
    solver.find_path_fly(0i32, 60i32, 0i32, 16u32, 16u32, 16u32, solid, start, goal, 512u32, mut out_path)
}`,
        disclosureLabel: "Show bobbing Skeleton & AnimClip snippet",
        disclosureCode: {
          lang: "blood",
          label: "ember/wisp_anim.blood",
          code: `namespace ember

/// Builds a single-bone skeleton and looping vertical bob clip for the wisp.
pub fn make_wisp_rig() -> (anim.Skeleton, anim.AnimClip) {
    let core = anim.BoneDef {
        name_hash: content.id_hash("ember", "core")
        parent: -1i16
        pivot_x: 0.0f32, pivot_y: 0.22f32, pivot_z: 0.0f32
        bind_rot: anim.quat_identity()
        bind_scale: (1.0f32, 1.0f32, 1.0f32)
    }
    let skel = anim.Skeleton { bones: [core] }
    let kfs = [
        anim.Keyframe { time_s: 0.0f32, x: 0.0f32, y: 0.0f32, z: 0.0f32, interp: anim.InterpMode.CatmullRom },
        anim.Keyframe { time_s: 0.8f32, x: 0.0f32, y: WISP_BOB_HEIGHT, z: 0.0f32, interp: anim.InterpMode.CatmullRom },
        anim.Keyframe { time_s: 1.6f32, x: 0.0f32, y: 0.0f32, z: 0.0f32, interp: anim.InterpMode.Linear },
    ]
    let track = anim.Track { bone_hash: core.name_hash, kind: anim.ChannelKind.Position, kf_off: 0u32, kf_len: 3u32 }
    let clip = anim.AnimClip {
        name_hash: content.id_hash("ember", "bob")
        length_s: 1.6f32
        loop_mode: anim.LoopMode.Loop
        tracks: [track]
        keyframes: kfs
    }
    (skel, clip)
}`,
        },
      },
      { type: "h2", id: "capture", text: "3. Spawn headlessly and walk away" },
      {
        type: "p",
        text: "Summon the wisp right behind you, start a `fixed_step` recording via `POST /record/start`, walk 10 blocks away with `marrow drive goto`, turn around with `marrow drive look`, and watch it glide along the `AStar3D` waypoints.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `# Read PORT and TOKEN from <gameDir>/.marrow/control.json
marrow drive act '{"type":"cmd","text":"/summon ember:cinder_wisp 0 65 1"}'
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"wisp-follow.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive goto 10 64 1
marrow drive look 90 6
marrow drive wait --frames 90
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"`,
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "video",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Cinder Wisp: warm ember vs. sky cyan",
          badge: "seed 0x6D6172726F77 · fixed-step · 30 fps · 60 frames",
          command: "marrow drive goto 10 64 1 && marrow drive look 90 6 && marrow drive wait --frames 90",
          before: { label: "Warm ember", note: "0xFF8A3DFF", src: "/media/docs/first-entity-compare-before.webm", poster: "/media/docs/first-entity-compare-before-poster.webp" },
          after: { label: "Sky cyan", note: "0x38BDF8FF", src: "/media/docs/first-entity-compare-after.webm", poster: "/media/docs/first-entity-compare-after-poster.webp" },
          caption: "2-bone animated Cinder Wisp mesh with orbiting shards and rising embers, comparing warm ember versus sky cyan tint. Bobbing height and AStar3D pathing are verified in SimHost tests.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 7. Your first machine & network
  // -------------------------------------------------------------------------
  {
    slug: "first-machine",
    group: "Tutorials",
    title: "Your first machine & network",
    short: "Your first machine",
    readTime: "5 min",
    summary: "Build the Ember Forge using marrow/resource, marrow/craft, and marrow/graph, with no hardcoded machine enums. Tune speed and compare.",
    blocks: [
      CAPTURE_STATUS,
      {
        type: "p",
        text: "**Goal:** Build the **Ember Forge**, a block that smelts raw iron into ember ingots using power, and link two blocks into a chunk-safe network. Marrow **never** hardcodes machine names or enums. Compose your own blocks from `marrow/resource`, `marrow/craft`, and `marrow/graph`.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets, .Machine]`)" },
          { path: "package.blood", note: "Depends on `marrow`, `resource`, `craft`, `graph`" },
          { path: "forge.blood", note: "Resource keys, recipe index, and `GridManager` link" },
          { path: "assets/ember/", dir: true },
          { path: "textures/block/forge_front_off.png", depth: 1, note: "16×16 front face texture" },
          { path: "models/block/forge.json", depth: 1, note: "Orientable block model" },
          { path: "blockstates/forge.json", depth: 1, note: "Facing + lit variants" },
        ],
      },
      { type: "h2", id: "code", text: "2. Register the recipe and connect two nodes" },
      {
        type: "p",
        text: "`graph.GridManager` stores every machine in flat chunk-bucketed arrays keyed by packed 64-bit coordinates. When a chunk unloads, its subgraph sleeps cleanly without losing inventory or splitting the network. For multi-dimension machines with per-face I/O, pair `world_pool.WorldPool` (generational sparse-set `WorldHandle` and `DimPos` index) with `world_pool.SidePortTable` (lockstep `[u8; 6]` transfer mode, kind mask, channel, separate `wrench_disabled` flag, and redstone mode). See [Saved world data](/docs/first-save-data) for `MTLV` v1 persistence and [Resources & canonical units](/docs/resources-and-units).",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/forge.blood",
        code: `namespace ember

/// Mod-defined numeric tag identifying our Ember Forge machine type.
pub const KIND_EMBER_FORGE: u32 = 1u32
/// Ticks required to smelt one ember ingot (change from 200 to 80 to overclock).
pub const FORGE_DURATION_TICKS: u32 = 200u32

/// Registers the Ember Forge recipe in a \`craft.RecipeIndex\`.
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

/// Connects an Ember Forge at \`(0, 64, 0)\` to a neighbor buffer at \`(1, 64, 0)\`.
pub fn wire_forge_pair() -> (graph.GridManager, u32, u32) {
    let grid = graph.GridManager.new(64u64)
    let p_forge = graph.pack_pos(0i32, 64i32, 0i32)
    let p_chest = graph.pack_pos(1i32, 64i32, 0i32)
    let n_forge = grid.add_node(0i32, p_forge, KIND_EMBER_FORGE)
    let n_chest = grid.add_node(0i32, p_chest, 2u32)
    let _linked = grid.add_edge(n_forge, n_chest, 1_000u32, 0u16)
    let _rebuilt = grid.rebuild_if_dirty()
    (grid, n_forge, n_chest)
}`,
        disclosureLabel: "Show unit test checking connectivity & inventory insert",
        disclosureCode: {
          lang: "blood",
          label: "ember/forge_tests.blood",
          code: `namespace ember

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
}`,
        },
      },
      { type: "h2", id: "drive", text: "3. Place, feed, and inspect headlessly" },
      {
        type: "p",
        text: "Fuse the mod, place both blocks side by side, feed raw iron into the forge, inspect the live state, and record 120 fixed-step frames.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `# Read PORT and TOKEN from <gameDir>/.marrow/control.json
marrow fuse --compile ember -o pack.clot
marrow drive cmd "/setblock 0 64 2 ember:forge"
marrow drive cmd "/setblock 1 64 2 minecraft:chest"
marrow drive interact 0 64 2
marrow drive state
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"forge-200t.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 120
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"`,
      },
      { type: "h2", id: "tweak", text: "4. Tweak processing speed and compare" },
      {
        type: "p",
        text: "Change `FORGE_DURATION_TICKS` from `200u32` (10 seconds) to `80u32` (4 seconds), save, and replay the exact same 120-frame capture with `--seed 0x6D6172726F77` to verify the progress bar and output transfer side by side.",
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "video",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Ember Forge: 200 ticks vs. 80 ticks",
          badge: "seed 0x6D6172726F77 · fixed-step · 30 fps · 60 frames",
          command: "marrow drive interact 0 64 2 && marrow drive state && marrow drive wait --frames 120",
          before: { label: "Before · 200 ticks", note: "10.0 s / ingot", src: "/media/docs/first-machine-compare-before.webm", poster: "/media/docs/first-machine-compare-before-poster.webp" },
          after: { label: "After · 80 ticks", note: "4.0 s / ingot", src: "/media/docs/first-machine-compare-after.webm", poster: "/media/docs/first-machine-compare-after-poster.webp" },
          caption: "Same seed, placement, and input stack. Only FORGE_DURATION_TICKS changed.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 8. Your first custom UI
  // -------------------------------------------------------------------------
  {
    slug: "first-ui",
    group: "Tutorials",
    title: "Your first custom UI",
    short: "Your first custom UI",
    readTime: "4 min",
    summary: "Compose a pixel-native Minecraft screen with marrow/layout, marrow/theme, and marrow/text, inspect its UI tree headlessly, and compare Light vs. Dark themes.",
    blocks: [
      CAPTURE_STATUS,
      {
        type: "p",
        text: "**Goal:** Build the **Ember Forge** control screen using `marrow/layout` (integer-snapped flex boxes), `marrow/theme` (declarative tokens), and `marrow/text` (compact unit badges). Open it headlessly with a keybind, inspect `/tree`, and switch `Light` ↔ `Dark` to compare both frames side by side.",
      },
      {
        type: "callout",
        tone: "info",
        title: "Keep in-game UI native to Minecraft",
        text: "In-game UI stays snapped to the pixel grid (`GL_NEAREST`). Use 9-slice beveled panels (`#C6C6C6` light stone or `#2B2D32` dark slate), recessed inset wells for slots and lists, sharp beveled buttons, and a hard 1px drop shadow on dark panels. Text renders directly from Minecraft's own `ascii.png`, `nonlatin_european.png`, and `default.json` loaded from the active `ResourceManager` or running JAR (zero fake embedded fallback font). Avoid rounded web cards and pill switches.",
      },
      { type: "h2", id: "kits", text: "1. Choose a kit style" },
      {
        type: "p",
        text: "Shareable UI kits build directly on `marrow/theme`'s `KitStyle` and `ThemeMode` tokens so your mod matches the rest of the player's screen automatically:",
      },
      {
        type: "table",
        headers: ["Kit package / style", "Look & feel", "Best for"],
        rows: [
          ["kit_vanilla (marrow/kits/vanilla)", "Classic Minecraft 9-slice beveled stone (`Light`) or dark slate (`Dark`), recessed wells, notched corners (`KitStyle.Vanilla`).", "Default for machines, inventories, crafting screens, and survival HUDs."],
          ["kit_studio (marrow/kits/studio)", "High-density dark charcoal palette with crisp edges and `HighContrast` option (`KitStyle.Studio`).", "Optional technical monitors and developer overlays."],
        ],
      },
      { type: "h2", id: "code", text: "2. Lay out the panel and resolve the theme" },
      {
        type: "p",
        text: "Call `tree.set_snap_pixels(true)` so every rectangle lands on an exact integer pixel at any `gui_scale`. Every widget emitted via `marrow.Ui` (or the legacy `marrow.Ui` wrapper below) is automatically exposed in `GET /tree`. For the minimal SDK v2 `marrow.Ui` HUD scaffold, see [Your first mod](/docs/first-mod) or browse the [ui package API](/api?pkg=ui).",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/ui.blood",
        code: `namespace ember

/// Computes pixel-snapped bounds for the forge header and energy readout.
pub fn compute_forge_layout() -> (layout.Rect, layout.Rect, layout.Rect) {
    let tree = layout.LayoutTree.new()
    tree.set_snap_pixels(true)

    let root_st = layout.style_col()
    root_st.width = layout.len_px(176.0f32)
    root_st.height = layout.len_px(96.0f32)
    root_st.padding = layout.edges_all(8.0f32)
    root_st.gap = 6.0f32

    let row_st = layout.style_row()
    row_st.height = layout.len_px(20.0f32)

    let root = tree.add_node(root_st)
    let row_a = tree.add_node(row_st)
    let row_b = tree.add_node(row_st)
    tree.add_child(root, row_a)
    tree.add_child(root, row_b)
    tree.compute(root, 176.0f32, 96.0f32)
    (tree.rect_of(root), tree.rect_of(row_a), tree.rect_of(row_b))
}

/// Draws the Ember Forge screen using either \`ThemeMode.Light\` or \`ThemeMode.Dark\`.
pub fn draw_forge_screen(dark: bool, stored_energy: i64) -> bool needs { marrow.Ui } {
    let mode = if dark { theme.ThemeMode.Dark } else { theme.ThemeMode.Light }
    let tok = theme.resolve_theme(theme.KitStyle.Vanilla, mode)
    let (panel_r, r_a, r_b) = compute_forge_layout()
    let box = marrow.rect(40.0f32, 40.0f32, panel_r.w, panel_r.h)

    let next_dark = dark
    if marrow.Ui.panel("ember:forge", "Ember Forge", box) {
        let energy_lbl = text.format_energy_fe(stored_energy)
        marrow.Ui.text("ember:energy", "Energy: \${energy_lbl}", 40.0f32 + r_a.x, 40.0f32 + r_a.y + 12.0f32, tok.text_primary)
        let tog_r = marrow.rect(40.0f32 + r_b.x, 40.0f32 + r_b.y + 16.0f32, 120.0f32, 18.0f32)
        next_dark = marrow.Ui.toggle("ember:dark", "Dark slate", dark, tog_r)
    }
    next_dark
}`,
      },
      { type: "h2", id: "inspect", text: "3. Toggle theme headlessly and inspect /tree" },
      {
        type: "p",
        text: "Press your keybind (`K`) via `marrow drive act`, print the semantic widget tree to confirm `ember:forge` and `ember:dark` exist, shoot the light stone frame, click the toggle by its stable ID, and shoot the dark slate frame.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow drive act '{"type":"key","key":"K"}'
marrow drive tree
marrow drive shot --stage ui -o forge-ui-light.png
marrow drive act '{"type":"click","id":"ember:dark"}'
marrow drive wait --frames 2
marrow drive shot --stage ui -o forge-ui-dark.png`,
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Ember Forge UI: Light vs. Dark slate",
          badge: "seed 0x6D6172726F77 · identical layout",
          command: "marrow drive act '{\"type\":\"click\",\"id\":\"ember:dark\"}' && marrow drive shot --stage ui -o forge-ui-dark.png",
          before: { label: "Light stone", note: "ThemeMode.Light", src: "/media/docs/first-ui-compare-before.webp" },
          after: { label: "Dark slate", note: "ThemeMode.Dark", src: "/media/docs/first-ui-compare-after.webp" },
          caption: "Same pixel-aligned Minecraft layout in light stone and dark slate.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 9. Your first command
  // -------------------------------------------------------------------------
  {
    slug: "first-command",
    group: "Tutorials",
    title: "Your first command",
    short: "Your first command",
    readTime: "4 min",
    summary: "Build /ember give @p blade and /ember color #38BDF8 with marrow/cmd: typed arguments, permissions, tab completion, and headless tests.",
    blocks: [
      CAPTURE_STATUS,
      {
        type: "p",
        text: "**Goal:** Register two slash commands inside one tree: `/ember give @p blade` (requires operator level `2`) and `/ember color #38BDF8` (updates the active slash color with tab-completed presets). Test both with `marrow test` and run them headlessly.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "package.blood", note: "Add `Dep { name: \"cmd\", caps: [] }`" },
          { path: "commands.blood", note: "`CmdTree`, permissions, and handler IDs" },
          { path: "commands_tests.blood", note: "Checks parsing, denial, and tab suggestions" },
        ],
      },
      { type: "h2", id: "code", text: "2. Build the command tree" },
      {
        type: "p",
        text: "`cmd.CmdTree` is a flat arena-backed Brigadier-style parser. Each node can be a `Literal`, `Selector` (`@p`, `@a`, `@s`, `@e`), `Enum`, `Word`, `Int`, `BlockPos`, or `Ident`, with a `min_perm` gate (`0..4`).",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/commands.blood",
        code: `namespace ember

/// Handler ID for \`/ember give <target> <item>\`.
pub const CMD_GIVE: u32 = 1u32
/// Handler ID for \`/ember color <hex>\`.
pub const CMD_COLOR: u32 = 2u32

/// Builds the \`/ember\` command tree with permissions and completions.
pub fn build_commands() -> cmd.CmdTree {
    let t = cmd.CmdTree.new()
    let root = t.add_literal("ember")
    t.add_child(cmd.ROOT_NODE, root)

    // /ember give @p <blade|pedestal|forge>  (perm 2)
    let give = t.add_literal("give")
    t.set_perm(give, 2u8)
    let target = t.add_arg("target", cmd.ArgKind.Selector)
    let item = t.add_arg("item", cmd.ArgKind.Enum)
    t.set_enum(item, ["blade", "pedestal", "forge"])
    t.set_exec(item, CMD_GIVE)
    t.add_child(root, give)
    t.add_child(give, target)
    t.add_child(target, item)

    // /ember color <#DC1F3A|#38BDF8|#6BD586> (perm 0)
    let color = t.add_literal("color")
    let hex = t.add_arg("hex", cmd.ArgKind.Word)
    t.set_exec(hex, CMD_COLOR)
    t.add_child(root, color)
    t.add_child(color, hex)
    t
}`,
        disclosureLabel: "Show unit test for parsing, permissions & tab completion",
        disclosureCode: {
          lang: "blood",
          label: "ember/commands_tests.blood",
          code: `namespace ember

test "parses /ember give, enforces perm, and suggests items" {
    let t = build_commands()

    let ok_res = cmd.parse(t, "ember give @p blade", 2u8)
    assert ok_res.ok
    assert ok_res.handler_id == CMD_GIVE

    let denied = cmd.parse(t, "ember give @p blade", 0u8)
    assert !denied.ok

    let color_res = cmd.parse(t, "ember color #38BDF8", 0u8)
    assert color_res.ok
    assert color_res.handler_id == CMD_COLOR

    let hints = cmd.suggest(t, "ember give @p ", 2u8)
    assert hints.len() == 3u64
}`,
        },
      },
      { type: "h2", id: "run", text: "3. Test locally and run via marrow drive" },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow drive cmd "/ember give @p blade"
marrow drive cmd "/ember color #38BDF8"
marrow drive logs --since 0`,
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Live recolor via /ember color",
          badge: "seed 0x6D6172726F77 · command dispatch",
          command: "marrow drive cmd \"/ember color #38BDF8\" && marrow drive shot -o cmd-recolor.png",
          before: { label: "Before · Crimson slash", note: "0xDC1F3AFF", src: "/media/docs/first-command-compare-before.webp" },
          after: { label: "After · Ice-blue slash", note: "0x38BDF8FF", src: "/media/docs/first-command-compare-after.webp" },
          caption: "Live command feedback plate paired with crimson versus ice-blue additive slash bursts.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 10. Your first biome & ore
  // -------------------------------------------------------------------------
  {
    slug: "first-worldgen",
    group: "World",
    title: "Biomes & ores",
    short: "Biomes & ores",
    readTime: "4 min",
    summary: "Generate an Emberite ore vein and biome height curve using Xoroshiro128pp, PerlinNoise, and DensityGraph, verify BLAKE3 determinism, and snapshot a cross-section.",
    blocks: [
      CAPTURE_STATUS,
      {
        type: "callout",
        tone: "warn",
        title: "Worldgen hooks are SimHost-only on 1.21.1 and 26.1.2",
        text: "The `marrow/noise` generators run today in `blood test` and `SimHost`. However, `.ChunkGen` (along with `.ChunkNoise`, `.ChunkSurface`, `.ChunkCarve`, and `.ChunkDecorate`) is not dispatched by the live `1.21.1` or `26.1.2` hosts yet and is planned for `VLatest`. `marrow fuse` and `marrow check` emit a non-fatal warning when a mod declares those hooks for `1.21.1` or `26.1.2`.",
      },
      {
        type: "p",
        text: "**Goal:** Add the **Emberite** ore vein and a rolling **Cinder Flats** biome height curve using `marrow/noise`. Every generator in `marrow/noise` is strictly deterministic and iterative (zero recursion), so the same seed produces the exact same blocks bit-for-bit on Windows, macOS, and Linux.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Add `.Gen` to `caps` (`.ChunkGen` runs in `SimHost` only on `1.21.1` / `26.1.2`)" },
          { path: "package.blood", note: "Add `Dep { name: \"noise\", caps: [] }`" },
          { path: "worldgen.blood", note: "Height curve, `DensityGraph`, and Emberite placement" },
        ],
      },
      { type: "h2", id: "code", text: "2. Write the height curve and ore check" },
      {
        type: "p",
        text: "Seed `noise.Xoroshiro128pp` from `marrow.Core.rng_seed()` (or a fixed `u64` seed in offline tests) for terrain. Evaluate a flat `DensityGraph` with a caller-owned scratch array for 3D ore pockets, with zero heap allocations per chunk. Do not rely on live `.ChunkGen` dispatch or legacy SDK v1 `marrow.World.emit_ore` in fused SDK v2 mods targeting `1.21.1` or `26.1.2`.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/worldgen.blood",
        code: `namespace ember

/// Numeric block ID used for Emberite ore in offline \`noise\` and \`SimHost\` tests.
pub const BLOCK_EMBERITE_ORE: u16 = 401u16
/// Density threshold (lower = larger, more frequent veins).
pub const VEIN_THRESHOLD: f64 = 0.62f64

/// Computes a deterministic surface height using \`Xoroshiro128pp\` + \`PerlinNoise\`.
pub fn cinder_height(seed: u64, wx: i32, wz: i32) -> i32 {
    let rng = noise.Xoroshiro128pp.from_seed(seed)
    let perlin = noise.PerlinNoise.new(mut rng)
    let n = perlin.sample2(wx.to_f64() * 0.008f64, wz.to_f64() * 0.008f64)
    66i32 + (n * 18.0f64).to_i32()
}

/// Builds a flat iterative 3D \`DensityGraph\` for Emberite ore veins (y = -48..24).
pub fn make_vein_graph(seed: u64) -> noise.DensityGraph {
    let g = noise.DensityGraph.new()
    let field = noise.NormalNoise.from_seed(seed ^ 0x454D_4252u64, -5i32, [1.0f64, 0.5f64])
    let nid = g.add_noise(move field)
    let n3 = g.op_noise3d(nid, 1.0f64, 1.0f64)
    let band = g.op_y_grad(-48.0f64, 24.0f64, 0.25f64, -0.25f64)
    let root = g.op_add(n3, band)
    g.set_root(root)
    g
}

/// Returns \`true\` when world block \`(x, y, z)\` should contain Emberite ore.
pub fn is_emberite(g: noise.DensityGraph, x: i32, y: i32, z: i32) -> bool {
    if y < -48i32 || y > 24i32 {
        return false
    }
    let scratch: [f64; 8] = [0.0f64; 8]
    g.eval_point(x.to_f64(), y.to_f64(), z.to_f64(), mut scratch) > VEIN_THRESHOLD
}`,
        disclosureLabel: "Show 6D BiomeIndex registration & determinism test",
        disclosureCode: {
          lang: "blood",
          label: "ember/worldgen_tests.blood",
          code: `namespace ember

/// Registers the warm, dry Cinder Flats biome in a 6D \`noise.BiomeIndex\`.
pub fn register_biome() -> noise.BiomeIndex {
    let idx = noise.BiomeIndex.new(0u16)
    let span = noise.ClimateSpan.from_f64(-1.0f64, 1.0f64)
    let range = noise.ClimateRange {
        temp: noise.ClimateSpan.from_f64(0.55f64, 1.0f64)
        humid: noise.ClimateSpan.from_f64(-1.0f64, -0.2f64)
        cont: span, erosion: span, depth: span, weird: span
        offset: 0i32
    }
    idx.add(range, 77u16)
    idx
}

test "vein graph matches bit-for-bit across two independent runs" {
    let a = make_vein_graph(0x6D6172726F77u64)
    let b = make_vein_graph(0x6D6172726F77u64)
    let x: i32 = 0i32
    while x < 16i32 {
        assert is_emberite(a, x, -12i32, x) == is_emberite(b, x, -12i32, x)
        x += 1i32
    }
}`,
        },
      },
      { type: "h2", id: "verify", text: "3. Verify bit-for-bit determinism and slice a chunk" },
      {
        type: "p",
        text: "Run your determinism test, verify the fused pack's BLAKE3-256 digest matches across two clean `marrow fuse` runs, then carve a headless cross-section at `y = -48..24` and compare `VEIN_THRESHOLD = 0.62` against a richer `0.48`.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o run1.clot && marrow fuse --compile ember -o run2.clot
marrow inspect run1.clot --json
marrow inspect run2.clot --json

# Carve a clean slice headlessly and snapshot it
marrow drive act '{"type":"cmd","text":"/fill 0 -48 0 15 24 0 minecraft:air"}'
marrow drive look 0 0
marrow drive shot --stage final -o ore-slice-062.png`,
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Emberite ore cross-section: default vs. rich",
          badge: "seed 0x6D6172726F77 · chunk (0, 0) · y = -48..24",
          command: "marrow drive act '{\"type\":\"cmd\",\"text\":\"/fill 0 -48 0 15 24 0 minecraft:air\"}' && marrow drive shot -o ore-slice.png",
          before: { label: "Before · threshold 0.62", note: "7 ore blocks", src: "/media/docs/first-worldgen-compare-before.webp" },
          after: { label: "After · threshold 0.48", note: "18 ore blocks", src: "/media/docs/first-worldgen-compare-after.webp" },
          caption: "Same chunk seed and slice. Lowering VEIN_THRESHOLD grows the same ore pockets.",
        },
      },
    ],
  },
];