import type { DocBlock, DocPage } from "../docsTypes";

const CONTENT_GROUP = "Content" as const;

const HOST_BRIDGE_STATUS: DocBlock = {
  type: "callout",
  tone: "status",
  title: "Status",
  text: "Live on 1.7.10, 1.21.1, 26.1.2.",
};

export const CONTENT_EXTRA_GUIDES: DocPage[] = [
  // -------------------------------------------------------------------------
  // 1. Your first tool and armor
  // -------------------------------------------------------------------------
  {
    slug: "first-tool-armor",
    group: CONTENT_GROUP,
    title: "Tools & armor",
    short: "Tools & armor",
    readTime: "6 min",
    summary:
      "Add the Ember Pickaxe and an energy-shielded Ember Chestplate with marrow/combat, inspect attribute stacks and powered durability, test mining and shield math headlessly, tweak the shield ratio, and compare.",
    blocks: [
      HOST_BRIDGE_STATUS,
      {
        type: "p",
        text: "**Goal:** Add two items to `ember`: the **Ember Pickaxe** (`ember:ember_pickaxe`) with diamond harvest tier and `9.0` mining speed, and the **Ember Chestplate** (`ember:ember_chestplate`) with `8.0` armor, `2.0` toughness, and a `100,000 E` shield. Test mining and shield absorption headlessly on standalone vanilla Minecraft (`1.7.10` standalone live capture `10/10` cold-start `200 OK` with `fboEnable:true` and zero Forge, plus `1.21.1` and `26.1.2`), raise `SHIELD_RATIO` from `0.5` to `0.75`, and compare.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "Keep item definitions and combat helpers in `ember/gear.blood`, unit tests in `ember/gear_tests.blood`, and standard textures and models under `assets/ember/`. Identify items across mods with `content.CanonicalKey` (`(kind, id_hash)` using `xxh64(\"namespace:path\", 0)`), and store durability, enchantments, lore, and `!removed` tombstones in `component.ComponentInternTable` (`MCP1` lossless patches with a `1.7.10` NBT bridge). See [Data components and legacy NBT](/docs/data-components-and-nbt/).",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets]`)" },
          { path: "package.blood", note: "Depends on `marrow`, `content`, and `combat`" },
          { path: "gear.blood", note: "Pickaxe and chestplate `ItemDef` plus combat helpers" },
          { path: "gear_tests.blood", note: "Mining, Unbreaking, and shield absorption tests" },
          { path: "assets/ember/", dir: true, note: "Packed into `SECT_ASSET_VFS` during fuse" },
          { path: "textures/item/ember_pickaxe.png", depth: 1, note: "16x16 pickaxe sprite" },
          { path: "textures/item/ember_chestplate.png", depth: 1, note: "16x16 chestplate icon" },
          { path: "textures/models/armor/ember_layer_1.png", depth: 1, note: "64x32 worn chestplate layer" },
          { path: "models/item/ember_pickaxe.json", depth: 1, note: "Inherits `minecraft:item/handheld`" },
          { path: "models/item/ember_chestplate.json", depth: 1, note: "Inherits `minecraft:item/generated`" },
          { path: "items/ember_pickaxe.json", depth: 1, note: "Optional on 26.x; synthesized from `models/item/` when omitted" },
          { path: "items/ember_chestplate.json", depth: 1, note: "Optional on 26.x; synthesized from `models/item/` when omitted" },
          { path: "lang/en_us.json", depth: 1, note: "English item names" },
        ],
      },
      {
        type: "p",
        text: "On Minecraft 26.x, item rendering reads `assets/<ns>/items/<id>.json`. If omitted, `marrow fuse` (and `VirtualPackV2` at runtime) synthesizes a default definition from `models/item/<id>.json` (or `models/block/<id>.json` for registered items without an item model). Add an explicit `items/<id>.json` when you need custom selectors or tints; Marrow preserves it untouched.",
      },
      { type: "h2", id: "define", text: "2. Define the pickaxe and chestplate" },
      {
        type: "p",
        text: "Marrow stores every item in an 88-byte `content.ItemDef`. Leave `id_hash`, `name_off`, and `name_len` as `0`; `ContentPackBuilder` fills them when you finish the pack. Energy capacity uses canonical `1 E` integer units (note that `combat.mitigate_damage` uses `_fe` suffixes for the same `1 E` unit).",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/gear.blood",
        code: `namespace ember

/// Share of post-armor damage absorbed by the chestplate shield (0.0..1.0).
pub const SHIELD_RATIO: f32 = 0.5f32

/// Energy spent per absorbed damage point (canonical 1 E units).
pub const SHIELD_E_PER_DMG: u64 = 250u64

/// Maximum energy stored inside the Ember Chestplate (100,000 E).
pub const CHEST_ENERGY_CAP: u64 = 100_000u64

/// Builds the 88-byte \`ItemDef\` for \`ember:ember_pickaxe\`.
pub fn ember_pickaxe_def() -> content.ItemDef {
    content.ItemDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        max_stack: 1u16
        durability: 1800u32
        rarity: content.RARITY_RARE
        category: content.ITEM_TOOL
        attack_dmg: 5.0f32
        attack_speed: -2.8f32
        mining_speed: 9.0f32
        harvest_tier: combat.TIER_DIAMOND
        enchantability: 16u16
        armor_slot: content.ARMOR_NONE
        armor_pts: 0.0f32
        toughness: 0.0f32
        knockback_res: 0.0f32
        energy_cap: 0u64
        nutrition: 0u16
        saturation: 0.0f32
        flags: content.ITEM_FIREPROOF
        block_id: 0u32
        model_id: 12u32
        tab_id: 1u32
    }
}

/// Builds the 88-byte \`ItemDef\` for \`ember:ember_chestplate\`.
pub fn ember_chestplate_def() -> content.ItemDef {
    content.ItemDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        max_stack: 1u16
        durability: 2200u32
        rarity: content.RARITY_RARE
        category: content.ITEM_ARMOR
        attack_dmg: 0.0f32
        attack_speed: 0.0f32
        mining_speed: 0.0f32
        harvest_tier: 0u8
        enchantability: 16u16
        armor_slot: content.ARMOR_CHEST
        armor_pts: 8.0f32
        toughness: 2.0f32
        knockback_res: 0.05f32
        energy_cap: CHEST_ENERGY_CAP
        nutrition: 0u16
        saturation: 0.0f32
        flags: content.ITEM_FIREPROOF
        block_id: 0u32
        model_id: 13u32
        tab_id: 1u32
    }
}

/// Registers both gear items into a fused content pack.
pub fn register_gear(mut pack: content.ContentPackBuilder) {
    content.ContentPackBuilder.add_item(mut pack, "ember", "ember_pickaxe", ember_pickaxe_def())
    content.ContentPackBuilder.add_item(mut pack, "ember", "ember_chestplate", ember_chestplate_def())
}

/// Auto-harvest entrypoint called by \`marrow fuse --compile\`.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    register_gear(mut pack)
}

/// Returns ticks required to break a dry, grounded stone-class block with the pickaxe.
pub fn mine_ticks(hardness: f32, req_tier: u8, eff_lvl: u32) -> i32 {
    let ok: bool = combat.can_harvest(
        combat.TOOL_PICKAXE,
        combat.TIER_DIAMOND,
        combat.TOOL_PICKAXE,
        req_tier,
        true,
    )
    combat.break_ticks(hardness, 9.0f32, eff_lvl, 0u32, 0u32, ok, false, false, true)
}

/// Runs armor and energy-shield mitigation for a single hit using \`1 E\` battery charge.
@budget(max_heap_allocs: 0)
pub fn absorb_hit(raw_dmg: f32, stored_e: u64) -> combat.MitigationResult {
    combat.mitigate_damage(
        raw_dmg,
        8.0f32,
        2.0f32,
        0u32,
        0u32,
        stored_e,
        SHIELD_E_PER_DMG,
        SHIELD_RATIO,
        false,
        false,
        false,
    )
}

/// Computes deterministic pickaxe durability lost after applying vanilla Unbreaking.
pub fn pickaxe_wear(raw_cost: u32, unbreaking_lvl: u32, seed: u64) -> u32 {
    combat.durability_cost(raw_cost, unbreaking_lvl, false, seed)
}`,
        disclosureLabel: "Show attribute stack modifiers & powered durability (combat.AttributeStack)",
        disclosureCode: {
          lang: "blood",
          label: "ember/gear_attributes.blood",
          code: `namespace ember

/// Builds the resolved \`combat.AttributeStack\` for a blaze-forged Ember Pickaxe
/// with a \`+10%\` mining-speed grip bonus and pickaxe harvest capability.
pub fn ember_pickaxe_attributes() -> combat.AttributeStack {
    let stack: combat.AttributeStack = combat.AttributeStack.new()
    stack.attack_dmg = 5.0f32
    stack.attack_speed = -2.8f32
    stack.mining_speed = 9.0f32
    combat.AttributeStack.add_tool_bits(
        mut stack,
        combat.TIER_DIAMOND,
        combat.TOOL_PICKAXE.to_u16(),
    )
    // Blaze-forged grip: 9.0 * (1.0 + 0.1) = 9.9 mining speed.
    let _: bool = combat.AttributeStack.apply(
        mut stack,
        combat.AttrStat.MiningSpeed,
        combat.AttrOp.MultiplyBase,
        0.1f64,
    )
    combat.AttributeStack.resolve(stack)
}

/// Computes remaining pickaxe durability lost and energy spent after Unbreaking
/// and powered durability absorption (\`SHIELD_E_PER_DMG\` per absorbed point).
pub fn powered_pickaxe_wear(
    raw_cost: u32,
    unbreaking_lvl: u32,
    stored_e: u64,
    seed: u64,
) -> (u32, u64) {
    let clamped_e: u64 = if stored_e > CHEST_ENERGY_CAP {
        CHEST_ENERGY_CAP
    } else {
        stored_e
    }
    combat.absorb_powered_durability(
        raw_cost,
        unbreaking_lvl,
        false,
        clamped_e,
        SHIELD_E_PER_DMG,
        seed,
    )
}`,
        },
      },
      {
        type: "table",
        headers: ["Scenario", "Result", "Notes"],
        rows: [
          ["Emberite ore (hardness 3.0)", "`10` ticks", "Diamond tier (`3`), Efficiency `0`"],
          ["Obsidian (hardness 50.0)", "`167` ticks", "Drops to `43` ticks with Efficiency V"],
          ["10.0 raw hit, empty battery", "`8.4 HP`, `0 E`", "Armor (`8.0`) and toughness (`2.0`) only"],
          ["10.0 raw hit, ratio 0.50", "`4.2 HP`, `1,050 E`", "Shield absorbs half of post-armor damage"],
          ["10.0 raw hit, ratio 0.75", "`2.1 HP`, `1,576 E`", "Energy cost rounds up to whole `1 E`"],
        ],
      },
      { type: "h2", id: "test", text: "3. Test and fuse" },
      {
        type: "p",
        text: "Run your combat checks in memory first. `combat.mitigate_damage` and `combat.durability_cost` are pure and deterministic, so every assertion runs in milliseconds without starting Minecraft.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "ember/gear_tests.blood",
            lang: "blood",
            code: `namespace ember

test "pickaxe harvests obsidian and Unbreaking III saves durability" {
    assert combat.can_harvest(combat.TOOL_PICKAXE, combat.TIER_DIAMOND, combat.TOOL_PICKAXE, combat.TIER_DIAMOND, true)
    assert !combat.can_harvest(combat.TOOL_PICKAXE, combat.TIER_DIAMOND, combat.TOOL_PICKAXE, combat.TIER_NETHERITE, true)

    assert mine_ticks(3.0f32, combat.TIER_IRON, 0u32) == 10i32
    assert mine_ticks(50.0f32, combat.TIER_DIAMOND, 0u32) == 167i32
    assert mine_ticks(50.0f32, combat.TIER_DIAMOND, 5u32) == 43i32

    let plain: u32 = pickaxe_wear(400u32, 0u32, 0x6D6172726F77u64)
    let unb3: u32 = pickaxe_wear(400u32, 3u32, 0x6D6172726F77u64)
    let replay: u32 = pickaxe_wear(400u32, 3u32, 0x6D6172726F77u64)
    assert plain == 400u32
    assert unb3 < 150u32
    assert unb3 == replay
}

test "chestplate shield splits post-armor damage and falls back cleanly at 0 E" {
    let bare: combat.MitigationResult = absorb_hit(10.0f32, 0u64)
    assert bare.energy_consumed_fe == 0u64
    assert bare.final_hp_dmg > 8.39f32 && bare.final_hp_dmg < 8.41f32

    let charged: combat.MitigationResult = absorb_hit(10.0f32, CHEST_ENERGY_CAP)
    assert charged.final_hp_dmg < bare.final_hp_dmg
    assert charged.energy_consumed_fe > 0u64
    assert charged.energy_consumed_fe <= CHEST_ENERGY_CAP
}`,
          },
          {
            label: "ember/package.blood",
            lang: "blood",
            code: `Package {
    name: "ember"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "content", caps: [] },
        Dep { name: "combat", caps: [] }
    ]
}`,
          },
          {
            label: "ember/marrow.blood",
            lang: "blood",
            code: `Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["1.21.1", "26.1.2"]
    caps: [.Assets]
    hooks: [.Init]
    deps: []
}`,
          },
        ],
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json`,
      },
      { type: "h2", id: "drive", text: "4. Verify headlessly with CLI or MCP" },
      {
        type: "p",
        text: "Start standalone vanilla Minecraft with `--agent --headless --seed 0x6D6172726F77`. Equip both items, mine an obsidian block, spawn a zombie for one controlled hit, and save a frame.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "CLI (marrow drive)",
            lang: "shell",
            code: `marrow drive act '{"type":"cmd","text":"/give @p ember:ember_pickaxe 1"}'
marrow drive act '{"type":"cmd","text":"/item replace entity @p armor.chest with ember:ember_chestplate"}'
marrow drive cmd "/setblock 0 64 2 minecraft:obsidian"
marrow drive act '{"type":"dig","pos":[0,64,2],"face":"up"}'
marrow drive act '{"type":"cmd","text":"/summon minecraft:zombie 0 64 2"}'
marrow drive wait --frames 30
marrow drive state
marrow drive shot --stage final -o gear-shield-50.png`,
          },
          {
            label: "MCP (marrow mcp)",
            lang: "json",
            code: `[
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/item replace entity @p armor.chest with ember:ember_chestplate" } },
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/summon minecraft:zombie 0 64 2" } },
  { "tool": "mc_wait", "arguments": { "frames": 30 } },
  { "tool": "mc_state", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]`,
          },
        ],
      },
      { type: "h2", id: "tweak", text: "5. Tweak the shield ratio and compare" },
      {
        type: "p",
        text: "Keep `marrow dev` watching your folder so edits reload in place without restarting Minecraft. Change `SHIELD_RATIO` from `0.5f32` to `0.75f32`, save, and replay the exact `--seed 0x6D6172726F77` test.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/gear.blood (line 4)",
        code: `// Before:
// pub const SHIELD_RATIO: f32 = 0.5f32
// After:
pub const SHIELD_RATIO: f32 = 0.75f32`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow dev ember --game-dir ./run
# After saving gear.blood, re-run the same hit at --seed 0x6D6172726F77:
marrow drive shot --stage final -o gear-shield-75.png
marrow diff-png gear-shield-50.png gear-shield-75.png --out-diff gear-shield-diff.png`,
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Ember Pickaxe and Ember Chestplate",
          badge: "seed 0x6D6172726F77 · identical camera",
          command:
            "marrow diff-png gear-shield-50.png gear-shield-75.png --out-diff gear-shield-diff.png",
          before: { label: "Pickaxe only", note: "main hand", src: "/media/docs/first-tool-armor-compare-before.webp" },
          after: { label: "Pickaxe & Chestplate", note: "offhand + hotbar", src: "/media/docs/first-tool-armor-compare-after.webp" },
          caption:
            "Custom 16x16 items from ember.clot: the pickaxe alone (left) and paired with the Ember Chestplate in the offhand and hotbar (right). The 0.50 to 0.75 shield ratio itself is verified in SimHost tests; 3D worn armor rendering is not wired yet.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 2. Your first fluid and gas
  // -------------------------------------------------------------------------
  {
    slug: "first-fluid-gas",
    group: CONTENT_GROUP,
    title: "Fluids & gas",
    short: "Fluids & gas",
    readTime: "5 min",
    summary:
      "Add Molten Ember fluid and Ash Steam chemical gas using 81,000 units per Bucket, store both in a tank with zero rounding drift, fill and drain headlessly, tweak the tint color, and compare.",
    blocks: [
      HOST_BRIDGE_STATUS,
      {
        type: "p",
        text: "**Goal:** Add **Molten Ember** (`ember:molten_ember`) as a fluid and **Ash Steam** (`ember:ash_steam`) as a chemical gas. Store both inside a 16-bucket `resource.Inventory` tank using `81,000` units per Bucket (`1 mB = 81`). Fill and drain headlessly, capture a tank-fill shot, tweak the fluid tint on save, and compare.",
      },
      {
        type: "table",
        headers: ["Measure", "Internal units (i64)", "Why it stays exact"],
        rows: [
          ["1 Bucket (1 B)", "`81,000`", "Matches `1,000 mB`"],
          ["1 Bottle (1/3 B)", "`27,000`", "Three bottles equal one bucket exactly"],
          ["1 Ingot (1/9 B)", "`9,000`", "Nine ingots equal one bucket exactly"],
          ["1 Nugget (1/81 B)", "`1,000`", "Eighty-one nuggets leave zero remainder"],
          ["1 mB (1/1,000 B)", "`81`", "Clean integer millibucket step"],
        ],
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "Put the fluid and chemical definitions plus tank helpers in `ember/fluids.blood`, keyed with `content.CanonicalKey` (`RES_KIND_FLUID`, `RES_KIND_CHEMICAL`). Still and flowing textures sit under `assets/ember/textures/block/`. See [Resources & canonical units](/docs/resources-and-units/) for the `81,000` units-per-bucket contract.",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets]`)" },
          { path: "package.blood", note: "Depends on `marrow`, `content`, and `resource`" },
          { path: "fluids.blood", note: "`FluidDef`, `ChemicalDef`, keys, and tank helpers" },
          { path: "fluids_tests.blood", note: "Zero-drift split, dry-run, and overflow tests" },
          { path: "assets/ember/", dir: true },
          { path: "textures/block/molten_ember_still.png", depth: 1, note: "16x16 animated still strip" },
          { path: "textures/block/molten_ember_flow.png", depth: 1, note: "32x32 animated flow strip" },
          { path: "textures/block/ash_steam_still.png", depth: 1, note: "16x16 pale steam strip" },
          { path: "textures/item/molten_ember_bucket.png", depth: 1, note: "16x16 bucket sprite" },
          { path: "lang/en_us.json", depth: 1, note: "Display names for fluid and gas" },
        ],
      },
      { type: "h2", id: "define", text: "2. Define the fluid, chemical, and tank" },
      {
        type: "p",
        text: "Fluids live in `TBL_FLUID` (`content.FluidDef`, 56 bytes) and gases live in `TBL_CHEMICAL` (`content.ChemicalDef`, 48 bytes) with `content.CHEM_GAS`. Both share one `resource.Inventory` at runtime via `ResourceKind.Fluid` and `ResourceKind.Chemical`.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/fluids.blood",
        code: `namespace ember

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

/// Returns the canonical resource key for \`ember:molten_ember\`.
pub fn molten_ember_key() -> resource.ResourceKey {
    resource.key_new(resource.ResourceKind.Fluid, 1u32, 0u32)
}

/// Returns the canonical resource key for \`ember:ash_steam\`.
pub fn ash_steam_key() -> resource.ResourceKey {
    resource.key_new(resource.ResourceKind.Chemical, 1u32, 0u32)
}

/// Builds the 56-byte \`FluidDef\` for \`ember:molten_ember\` (1,300 K).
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

/// Builds the 48-byte \`ChemicalDef\` for \`ember:ash_steam\`.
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

/// Auto-harvest entrypoint called by \`marrow fuse --compile\`.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    register_fluids(mut pack)
}

/// Allocates a 2-slot tank capped at 16 buckets per chamber.
pub fn new_ember_tank() -> resource.Inventory {
    resource.Inventory.new(2u64, TANK_CAP_UNITS)
}

/// Inserts up to \`units\` into \`slot\`. Pass \`simulate: true\` for a dry run.
pub fn fill_tank(
    mut tank: resource.Inventory,
    slot: u64,
    key: resource.ResourceKey,
    units: i64,
    simulate: bool,
) -> i64 {
    resource.Inventory.insert_at(mut tank, slot, key, units, simulate)
}

/// Drains up to \`units\` from \`slot\`. Pass \`simulate: true\` for a dry run.
pub fn drain_tank(
    mut tank: resource.Inventory,
    slot: u64,
    units: i64,
    simulate: bool,
) -> resource.ResourceStack {
    resource.Inventory.extract_at(mut tank, slot, units, simulate)
}`,
        disclosureLabel: "Show package.blood & lang/en_us.json",
        disclosureCode: {
          lang: "blood",
          label: "ember/package.blood & lang/en_us.json",
          code: `// ember/package.blood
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
// }`,
        },
      },
      { type: "h2", id: "test", text: "3. Test zero drift and fuse" },
      {
        type: "p",
        text: "Melt 81 nuggets into one bucket, drain three bottles, and confirm the tank lands on exact `0`. Also test `simulate: true` and overflow clamping.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/fluids_tests.blood",
        code: `namespace ember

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
}`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json`,
      },
      { type: "h2", id: "drive", text: "4. Fill, drain, and shoot headlessly" },
      {
        type: "p",
        text: "Place a tank at `0,64,2` in a `--seed 0x6D6172726F77` world, fill it with Molten Ember, capture the screenshot, and inspect the live unit count before and after draining.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "CLI (marrow drive)",
            lang: "shell",
            code: `marrow drive cmd "/setblock 0 64 2 ember:ember_tank"
marrow drive look 0 29
marrow drive act '{"type":"cmd","text":"/give @p ember:molten_ember_bucket 8"}'
marrow drive interact 0 64 2
marrow drive state
marrow drive wait --frames 6
marrow drive shot --stage final -o tank-orange.png`,
          },
          {
            label: "MCP (marrow mcp)",
            lang: "json",
            code: `[
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/give @p ember:molten_ember_bucket 8" } },
  { "tool": "mc_wait", "arguments": { "frames": 6 } },
  { "tool": "mc_state", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]`,
          },
        ],
      },
      {
        type: "demo",
        demo: {
          mode: "single",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Molten Ember tank fill",
          badge: "seed 0x6D6172726F77 · final stage",
          command:
            "marrow drive cmd '/setblock 0 64 2 ember:ember_tank' && marrow drive shot --stage final -o tank-orange.png",
          src: "/media/docs/first-fluid-gas-fill.webp",
          caption: "Molten Ember tank gauge filled to 70%.",
        },
      },
      { type: "h2", id: "tweak", text: "5. Tweak the tint color and compare" },
      {
        type: "p",
        text: "Run `marrow dev ember --game-dir ./run`. Swap `MOLTEN_TINT` from molten orange (`0xFF5A1FFFu32`) to soul cyan (`0x22D3EEFFu32`), save, and take a second shot from the same camera pose.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/fluids.blood (line 4)",
        code: `// Before:
// pub const MOLTEN_TINT: u32 = 0xFF5A1FFFu32
// After:
pub const MOLTEN_TINT: u32 = 0x22D3EEFFu32`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow drive wait --frames 6
marrow drive shot --stage final -o tank-cyan.png
marrow diff-png tank-orange.png tank-cyan.png --out-diff tank-diff.png`,
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Molten Ember: orange vs. soul cyan",
          badge: "seed 0x6D6172726F77 · identical camera",
          command:
            "marrow diff-png tank-orange.png tank-cyan.png --out-diff tank-diff.png",
          before: { label: "Before · Molten orange", note: "0xFF5A1FFF", src: "/media/docs/first-fluid-gas-compare-before.webp" },
          after: { label: "After · Soul cyan", note: "0x22D3EEFF", src: "/media/docs/first-fluid-gas-compare-after.webp" },
          caption: "Same tank, fill level, and camera. Only MOLTEN_TINT changed.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 3. Your first enchantment and status effect
  // -------------------------------------------------------------------------
  {
    slug: "first-enchant-effect",
    group: CONTENT_GROUP,
    title: "Enchants & effects",
    short: "Enchants & effects",
    readTime: "6 min",
    summary:
      "Add the Scorching enchantment and ticking Ashen Burn status effect with marrow/combat, attack a zombie at seed 0x6D6172726F77, record a fixed-step video, bump the amplifier on save, and compare side by side.",
    blocks: [
      HOST_BRIDGE_STATUS,
      {
        type: "p",
        text: "**Goal:** Add the **Scorching** enchantment (`ember:scorching`, levels I to III) and the ticking **Ashen Burn** status effect (`ember:ashen_burn`). Attack a zombie with an enchanted Ember Blade at `--seed 0x6D6172726F77`, record a fixed-step video, bump `BURN_AMPLIFIER` from `0` (level I) to `2` (level III) on save with `marrow dev`, and compare both clips side by side.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "Place the definitions, conflict rules, and tick logic in `ember/scorch.blood`. Add one 18x18 effect icon and the English strings under `assets/ember/`.",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets]`)" },
          { path: "package.blood", note: "Depends on `marrow`, `content`, and `combat`" },
          { path: "scorch.blood", note: "`EnchantmentDef`, `EffectDef`, conflict check, and tick step" },
          { path: "scorch_tests.blood", note: "Conflict, stacking, tick damage, and expiry tests" },
          { path: "assets/ember/", dir: true },
          { path: "textures/mob_effect/ashen_burn.png", depth: 1, note: "18x18 status effect icon" },
          { path: "lang/en_us.json", depth: 1, note: "Enchantment and effect display names" },
        ],
      },
      { type: "h2", id: "define", text: "2. Define Scorching and Ashen Burn" },
      {
        type: "p",
        text: "`combat.EnchantSet` packs up to 16 `(id << 12) | level` entries in sorted order with zero heap allocations. `combat.EffectMap` holds up to 24 `ActiveEffect` slots using zero-based `amplifier` (`0` = level I), and `combat.amp_to_level` turns it into a 1-based level for damage formulas. Use `EffectMap.apply_uncurable` instead of `apply` if you want an effect that milk cannot clear.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/scorch.blood",
        code: `namespace ember

/// Custom 20-bit runtime ID for \`ember:scorching\` (above vanilla 1..=20).
pub const ENCH_SCORCHING: u32 = 1001u32

/// Custom runtime ID for \`ember:ashen_burn\`.
pub const EFF_ASHEN_BURN: u16 = 1001u16

/// Zero-based Ashen Burn amplifier applied on hit (0 = level I, 2 = level III).
pub const BURN_AMPLIFIER: u8 = 0u8

/// Ticks between periodic Ashen Burn damage pulses (20 ticks = 1 second).
pub const BURN_TICK_INTERVAL: u32 = 20u32

/// Duration added per Scorching level (60 ticks = 3 seconds).
pub const BURN_DURATION_PER_LVL: i32 = 60i32

/// Builds the 40-byte \`EnchantmentDef\` for \`ember:scorching\`.
pub fn scorching_def() -> content.EnchantmentDef {
    content.EnchantmentDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        min_level: 1u8
        max_level: 3u8
        weight: 4u16
        min_cost_base: 12u16
        min_cost_per_lvl: 10u16
        max_cost_base: 32u16
        max_cost_per_lvl: 15u16
        anvil_cost: 4u16
        target_mask: content.TOOL_SWORD
        flags: 0u32
        exclusive_group: 1u32
    }
}

/// Builds the 32-byte \`EffectDef\` for \`ember:ashen_burn\`.
pub fn ashen_burn_def() -> content.EffectDef {
    content.EffectDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        color_rgba: 0xDC1F3AFFu32
        category: content.EFF_HARMFUL
        is_instant: false
        tick_interval: BURN_TICK_INTERVAL
        flags: 0u32
    }
}

/// Registers Scorching and Ashen Burn into a fused content pack.
pub fn register_scorch(mut pack: content.ContentPackBuilder) {
    content.ContentPackBuilder.add_enchantment(mut pack, "ember", "scorching", scorching_def())
    content.ContentPackBuilder.add_effect(mut pack, "ember", "ashen_burn", ashen_burn_def())
}

/// Auto-harvest entrypoint called by \`marrow fuse --compile\`.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    register_scorch(mut pack)
}

/// Returns custom mutual-exclusion pairs (Scorching cannot stack with Fire Aspect).
pub fn scorching_conflicts() -> [(u32, u32); 1] {
    [(ENCH_SCORCHING, combat.ENCH_FIRE_ASPECT)]
}

/// Creates an \`EnchantSet\` carrying \`ember:scorching\` at \`level\`.
pub fn enchant_blade(level: u32) -> combat.EnchantSet {
    let set: combat.EnchantSet = combat.EnchantSet.new()
    let _: bool = combat.EnchantSet.set_level(mut set, ENCH_SCORCHING, level)
    set
}

/// Applies Ashen Burn to \`target\` when the attacking blade carries Scorching.
@budget(max_heap_allocs: 0)
pub fn apply_scorch_on_hit(ench: combat.EnchantSet, mut target: combat.EffectMap) -> bool {
    let lvl: u32 = combat.EnchantSet.get_level(ench, ENCH_SCORCHING)
    if lvl == 0u32 {
        return false
    }
    let eff: combat.ActiveEffect = combat.ActiveEffect {
        id: EFF_ASHEN_BURN
        amplifier: BURN_AMPLIFIER
        duration_ticks: lvl.to_i32() * BURN_DURATION_PER_LVL
        ambient: false
        show_particles: true
    }
    combat.EffectMap.apply(mut target, eff)
}

/// Advances Ashen Burn by one tick and returns damage dealt on this tick.
@budget(max_heap_allocs: 0)
pub fn step_burn(mut target: combat.EffectMap, elapsed_ticks: u32) -> f32 {
    let lvl: u32 = combat.amp_to_level(combat.EffectMap.get_amp(target, EFF_ASHEN_BURN))
    let dealt: f32 = if lvl > 0u32 && (elapsed_ticks % BURN_TICK_INTERVAL) == 0u32 {
        1.5f32 * lvl.to_f32()
    } else {
        0.0f32
    }
    let _: u32 = combat.EffectMap.tick_step(mut target, 1i32)
    dealt
}`,
        disclosureLabel: "Show package.blood & lang/en_us.json",
        disclosureCode: {
          lang: "blood",
          label: "ember/package.blood & lang/en_us.json",
          code: `// ember/package.blood
Package {
    name: "ember"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "content", caps: [] },
        Dep { name: "combat", caps: [] }
    ]
}

// ember/assets/ember/lang/en_us.json
// {
//   "enchantment.ember.scorching": "Scorching",
//   "effect.ember.ashen_burn": "Ashen Burn"
// }`,
        },
      },
      { type: "h2", id: "test", text: "3. Test conflicts, ticking, and expiry" },
      {
        type: "p",
        text: "Verify that Scorching conflicts with Fire Aspect, pulses six times over 120 ticks for Scorching II (`9.0 HP` at level I), expires on tick 120, and clears via `clear_curable`.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/scorch_tests.blood",
        code: `namespace ember

test "scorching conflicts with Fire Aspect" {
    let blade: combat.EnchantSet = enchant_blade(2u32)
    let book: combat.EnchantSet = combat.EnchantSet.new()
    let _: bool = combat.EnchantSet.set_level(mut book, combat.ENCH_FIRE_ASPECT, 1u32)
    assert combat.EnchantSet.conflicts(blade, book, scorching_conflicts())
}

test "ashen burn pulses for 120 ticks and expires cleanly" {
    let blade: combat.EnchantSet = enchant_blade(2u32)
    let target: combat.EffectMap = combat.EffectMap.new()
    assert apply_scorch_on_hit(blade, mut target)
    assert combat.EffectMap.get_amp(target, EFF_ASHEN_BURN) == .Some(BURN_AMPLIFIER)

    let total: f32 = 0.0f32
    let t: u32 = 1u32
    while t <= 120u32 {
        total += step_burn(mut target, t)
        t += 1u32
    }
    let expected: f32 = 9.0f32 * (BURN_AMPLIFIER.to_u32() + 1u32).to_f32()
    assert std.f32.abs(total - expected) < 0.001f32
    assert combat.EffectMap.count(target) == 0u32

    assert apply_scorch_on_hit(blade, mut target)
    assert combat.EffectMap.clear_curable(mut target) == 1u32
}`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot`,
      },
      { type: "h2", id: "drive", text: "4. Attack a zombie and record headlessly" },
      {
        type: "p",
        text: "Spawn a zombie three blocks ahead at `--seed 0x6D6172726F77`, start recording via `POST /record/start` with `pace: \"fixed_step\"` and `fps: 60`, swing the enchanted blade, and wait 120 frames to capture the burn ticks.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "CLI (marrow drive)",
            lang: "shell",
            code: `# Read PORT and TOKEN from <gameDir>/.marrow/control.json
marrow drive act '{"type":"cmd","text":"/give @p ember:blade 1"}'
marrow drive act '{"type":"cmd","text":"/enchant @p ember:scorching 2"}'
marrow drive act '{"type":"cmd","text":"/summon minecraft:zombie 0 64 3"}'
marrow drive look 0 12
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"scorch-amp0.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 8
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 120
marrow drive shot --stage final -o scorch-amp0.png
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"`,
          },
          {
            label: "MCP (marrow mcp)",
            lang: "json",
            code: `[
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/enchant @p ember:scorching 2" } },
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/summon minecraft:zombie 0 64 3" } },
  { "tool": "mc_wait", "arguments": { "frames": 8 } },
  { "tool": "mc_logs", "arguments": { "since": 0 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]`,
          },
        ],
      },
      { type: "h2", id: "tweak", text: "5. Bump the amplifier on save and compare" },
      {
        type: "p",
        text: "With `marrow dev ember --game-dir ./run` running, change `BURN_AMPLIFIER` from `0u8` (`1.5 HP` per pulse) to `2u8` (`4.5 HP` per pulse) and save. Replay the same `--seed 0x6D6172726F77` clip and diff the final frames.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/scorch.blood (line 10)",
        code: `// Before:
// pub const BURN_AMPLIFIER: u8 = 0u8
// After:
pub const BURN_AMPLIFIER: u8 = 2u8`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `# Read PORT and TOKEN from <gameDir>/.marrow/control.json
curl -sf -X POST "http://127.0.0.1:\$PORT/record/start" -H "Authorization: Bearer \$TOKEN" -H "Content-Type: application/json" -d '{"path":"scorch-amp2.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 8
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 120
marrow drive shot --stage final -o scorch-amp2.png
curl -sf -X POST "http://127.0.0.1:\$PORT/record/stop" -H "Authorization: Bearer \$TOKEN"
marrow diff-png scorch-amp0.png scorch-amp2.png --out-diff scorch-diff.png`,
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "video",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Ashen Burn: level I vs. level III",
          badge: "seed 0x6D6172726F77 · fixed-step · 30 fps · 45 frames",
          command:
            "marrow drive act '{\"type\":\"attack\",\"target\":[0.0,65.0,3.0]}' && marrow drive wait --frames 120 && marrow drive shot --stage final -o scorch-amp2.png",
          before: { label: "Before · Level I (amp 0)", note: "16 embers", src: "/media/docs/first-enchant-effect-compare-before.webm", poster: "/media/docs/first-enchant-effect-compare-before-poster.webp" },
          after: { label: "After · Level III (amp 2)", note: "40 embers", src: "/media/docs/first-enchant-effect-compare-after.webm", poster: "/media/docs/first-enchant-effect-compare-after-poster.webp" },
          caption:
            "Identical seed, zombie pose, and swing frame. Only BURN_AMPLIFIER changed.",
        },
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 4. Your first recipe and loot table
  // -------------------------------------------------------------------------
  {
    slug: "first-recipe-loot",
    group: CONTENT_GROUP,
    title: "Recipes & loot",
    short: "Recipes & loot",
    readTime: "6 min",
    summary:
      "Add crafting, smelting, and #c:ingots tag recipes with marrow/craft plus a weighted LootTable with Fortune and Silk Touch, test 1,000 deterministic rolls, inspect in JEI with R and U, add a bonus drop on save, and compare.",
    blocks: [
      HOST_BRIDGE_STATUS,
      {
        type: "p",
        text: "**Goal:** Register three recipes (shaped crafting, furnace smelting, and a `#c:ingots` tag recipe) in `craft.RecipeIndex`, plus a weighted `content.LootTable` for `ember:emberite_ore` with Fortune and Silk Touch. Run `1,000` deterministic rolls in `marrow test`, inspect in-game with JEI `R` and `U`, add a bonus drop on save, and compare.",
      },
      { type: "h2", id: "files", text: "1. Where every file lives" },
      {
        type: "p",
        text: "Keep tags and recipes in `ember/recipes.blood`, ore drops in `ember/loot.blood`, and the 1,000-roll check in `ember/recipes_loot_tests.blood`.",
      },
      {
        type: "files",
        filesTitle: "ember/",
        files: [
          { path: "marrow.blood", note: "Mod manifest (`caps: [.Assets]`)" },
          { path: "package.blood", note: "Depends on `marrow`, `content`, `resource`, and `craft`" },
          { path: "recipes.blood", note: "`#c:ingots` tag store plus crafting and smelting recipes" },
          { path: "loot.blood", note: "Weighted `LootTable` with Fortune and Silk Touch pools" },
          { path: "recipes_loot_tests.blood", note: "Tag lookup and 1,000-roll deterministic loot tests" },
          { path: "assets/ember/", dir: true },
          { path: "textures/item/ember_dust.png", depth: 1, note: "16x16 dust sprite" },
          { path: "textures/item/ember_frame.png", depth: 1, note: "16x16 frame sprite" },
          { path: "textures/item/ember_core.png", depth: 1, note: "16x16 bonus drop sprite" },
          { path: "lang/en_us.json", depth: 1, note: "English display names" },
        ],
      },
      { type: "h2", id: "recipes", text: "2. Add crafting, smelting, and tag recipes" },
      {
        type: "p",
        text: "`craft.TagStore` flattens nested subtags into sorted CSR arrays with cycle safety. `craft.RecipeIndex` indexes every recipe for reverse lookup and trigram search. For compiled `.clot` packs, `packages/game/datapack` emits `MTAG` CSR tags into slot 10, `MRCP` v2 (`MRC2`) recipe graphs with `1.21.1 -> 26.1.2` ingredient normalization, `neoforge:conditions` evaluation, and reverse-CSR lookup into slot 11, `MMDL` v1 model/blockstate descriptors into slot 12, and `MLOC` v2 locales into slot 13. Alongside slot 10 `MCNT` tables, `packages/game/content` stores trailing `MSH2` multi-box voxel shapes and the `MBSP` `TBL_STATE_PROP` index pool. Marrow's unofficial JEI port queries these exact indexes when you press `R` (Recipes) or `U` (Uses).",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/recipes.blood",
        code: `namespace ember

/// Recipe ID for smelting \`ember:emberite_ore\` into \`ember:ingot\`.
pub const RECIPE_SMELT_ORE: u32 = 1u32

/// Recipe ID for crafting \`ember:ember_pickaxe\`.
pub const RECIPE_CRAFT_PICKAXE: u32 = 2u32

/// Recipe ID for crafting \`ember:ember_frame\` from any \`#c:ingots\` item.
pub const RECIPE_TAG_FRAME: u32 = 3u32

/// Canonical tag ID for \`#c:ingots\`.
pub fn tag_ingots_id() -> u64 {
    content.id_hash("c", "ingots")
}

/// Canonical tag ID for the nested \`#c:ingots/ember\` subtag.
pub fn tag_ember_ingots_id() -> u64 {
    content.id_hash("c", "ingots/ember")
}

/// Helper returning a plain item \`ResourceKey\` for a numeric item ID.
pub fn item_key(id: u32) -> resource.ResourceKey {
    resource.key_new(resource.ResourceKind.Item, id, 0u32)
}

/// Builds the tag store linking \`#c:ingots/ember\` and iron ingots under \`#c:ingots\`.
pub fn build_tags() -> craft.TagStore {
    let tags: craft.TagStore = craft.TagStore.new()
    craft.TagStore.add_member(mut tags, tag_ember_ingots_id(), item_key(2u32).bits)
    craft.TagStore.add_subtag(mut tags, tag_ingots_id(), tag_ember_ingots_id())
    craft.TagStore.add_member(mut tags, tag_ingots_id(), item_key(100u32).bits)
    craft.TagStore.build(mut tags)
    tags
}

/// Builds the indexed smelting, shaped, and \`#c:ingots\` tag recipes.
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
}`,
      },
      { type: "h2", id: "loot", text: "3. Build a weighted loot table" },
      {
        type: "p",
        text: "`content.LootTable` stores flat pools and entries rolled via SplitMix64 with zero heap allocations. Chances use basis points (`10000` = 100%). `LOOT_FLAG_FORTUNE_ORE` applies the vanilla ore multiplier when `silk` is `false`, while `LOOT_FLAG_SILK_ONLY` drops the intact ore block.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/loot.blood",
        code: `namespace ember

/// Bonus Ember Core drop chance in basis points (0 = off, 2500 = 25%).
pub const BONUS_CORE_CHANCE_BPS: u16 = 0u16

/// Builds the weighted loot table for \`ember:emberite_ore\`.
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
}`,
        disclosureLabel: "Show package.blood & lang/en_us.json",
        disclosureCode: {
          lang: "blood",
          label: "ember/package.blood & lang/en_us.json",
          code: `// ember/package.blood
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
// }`,
        },
      },
      { type: "h2", id: "test", text: "4. Run 1,000 deterministic rolls and fuse" },
      {
        type: "p",
        text: "Check reverse recipe lookups for both `R` and `U`, then roll the ore table 1,000 times with sequential seeds starting at `0x6D6172726F77`. Verify replay equality, Fortune III gain, and 100% Silk Touch accuracy.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/recipes_loot_tests.blood",
        code: `namespace ember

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
}`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow fuse --compile ember -o pack.clot`,
      },
      { type: "h2", id: "drive", text: "5. Inspect in-game with JEI R and U" },
      {
        type: "p",
        text: "Open your inventory, press `R` over `ember:ember_frame` to confirm the `#c:ingots` recipe, and press `U` over an iron ingot to see `Ember Frame` appear automatically. Then mine an ore block at `0,64,2` to save the baseline shot.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "CLI (marrow drive)",
            lang: "shell",
            code: `marrow drive act '{"type":"key","key":"E"}'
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
marrow drive shot --stage final -o loot-base.png`,
          },
          {
            label: "MCP (marrow mcp)",
            lang: "json",
            code: `[
  { "tool": "mc_act", "arguments": { "type": "key", "key": "E" } },
  { "tool": "mc_act", "arguments": { "type": "key", "key": "R" } },
  { "tool": "mc_wait", "arguments": { "frames": 4 } },
  { "tool": "mc_tree", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "ui" } }
]`,
          },
        ],
      },
      { type: "h2", id: "tweak", text: "6. Add a bonus drop on save and compare" },
      {
        type: "p",
        text: "With `marrow dev ember --game-dir ./run` running, change `BONUS_CORE_CHANCE_BPS` from `0u16` to `2500u16` (25% chance) and save. Re-run `marrow test ember`, replay the `--seed 0x6D6172726F77` break, and diff both shots.",
      },
      {
        type: "code",
        lang: "blood",
        label: "ember/loot.blood (line 4)",
        code: `// Before:
// pub const BONUS_CORE_CHANCE_BPS: u16 = 0u16
// After:
pub const BONUS_CORE_CHANCE_BPS: u16 = 2500u16`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Terminal",
        code: `marrow test ember
marrow drive cmd "/setblock 0 64 2 ember:emberite_ore"
marrow drive act '{"type":"dig","pos":[0,64,2],"face":"up"}'
marrow drive wait --frames 10
marrow drive shot --stage final -o loot-bonus.png
marrow diff-png loot-base.png loot-bonus.png --out-diff loot-diff.png`,
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Emberite Ore: base vs. 25% bonus core",
          badge: "seed 0x6D6172726F77 · identical camera",
          command:
            "marrow diff-png loot-base.png loot-bonus.png --out-diff loot-diff.png",
          before: { label: "Before · Base table", note: "1 ingot", src: "/media/docs/first-recipe-loot-compare-before.webp" },
          after: { label: "After · Bonus core (25%)", note: "2 ingots + bonus", src: "/media/docs/first-recipe-loot-compare-after.webp" },
          caption:
            "Same seed, pickaxe, and camera angle. Only BONUS_CORE_CHANCE_BPS changed.",
        },
      },
    ],
  },
];