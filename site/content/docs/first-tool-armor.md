---
title: Tools & armor
description: Add the Ember Pickaxe and an energy-shielded Ember Chestplate with marrow/combat, inspect attribute stacks and powered durability, test mining and shield math headlessly, tweak the shield ratio, and compare.
---

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

**Goal:** Add two items to `ember`: the **Ember Pickaxe** (`ember:ember_pickaxe`) with diamond harvest tier and `9.0` mining speed, and the **Ember Chestplate** (`ember:ember_chestplate`) with `8.0` armor, `2.0` toughness, and a `100,000 E` shield. Test mining and shield absorption headlessly on standalone vanilla Minecraft (`1.7.10` standalone live capture `10/10` cold-start `200 OK` with `fboEnable:true` and zero Forge, plus `1.21.1` and `26.1.2`), raise `SHIELD_RATIO` from `0.5` to `0.75`, and compare.

## 1. Where every file lives {#files}

Keep item definitions and combat helpers in `ember/gear.blood`, unit tests in `ember/gear_tests.blood`, and standard textures and models under `assets/ember/`. Identify items across mods with `content.CanonicalKey` (`(kind, id_hash)` using `xxh64("namespace:path", 0)`), and store durability, enchantments, lore, and `!removed` tombstones in `component.ComponentInternTable` (`MCP1` lossless patches with a `1.7.10` NBT bridge). See [Data components and legacy NBT](data-components-and-nbt.md).

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets]`)
  - `package.blood` Depends on `marrow`, `content`, and `combat`
  - `gear.blood` Pickaxe and chestplate `ItemDef` plus combat helpers
  - `gear_tests.blood` Mining, Unbreaking, and shield absorption tests
  - `assets/ember/` Packed into `SECT_ASSET_VFS` during fuse
    - `textures/item/ember_pickaxe.png` 16x16 pickaxe sprite
    - `textures/item/ember_chestplate.png` 16x16 chestplate icon
    - `textures/models/armor/ember_layer_1.png` 64x32 worn chestplate layer
    - `models/item/ember_pickaxe.json` Inherits `minecraft:item/handheld`
    - `models/item/ember_chestplate.json` Inherits `minecraft:item/generated`
    - `items/ember_pickaxe.json` Optional on 26.x; synthesized from `models/item/` when omitted
    - `items/ember_chestplate.json` Optional on 26.x; synthesized from `models/item/` when omitted
    - `lang/en_us.json` English item names
:::

On Minecraft 26.x, item rendering reads `assets/<ns>/items/<id>.json`. If omitted, `marrow fuse` (and `VirtualPackV2` at runtime) synthesizes a default definition from `models/item/<id>.json` (or `models/block/<id>.json` for registered items without an item model). Add an explicit `items/<id>.json` when you need custom selectors or tints; Marrow preserves it untouched.

## 2. Define the pickaxe and chestplate {#define}

Marrow stores every item in an 88-byte `content.ItemDef`. Leave `id_hash`, `name_off`, and `name_len` as `0`; `ContentPackBuilder` fills them when you finish the pack. Energy capacity uses canonical `1 E` integer units (note that `combat.mitigate_damage` uses `_fe` suffixes for the same `1 E` unit).

```blood title=ember/gear.blood
namespace ember

/// Share of post-armor damage absorbed by the chestplate shield (0.0..1.0).
pub const SHIELD_RATIO: f32 = 0.5f32

/// Energy spent per absorbed damage point (canonical 1 E units).
pub const SHIELD_E_PER_DMG: u64 = 250u64

/// Maximum energy stored inside the Ember Chestplate (100,000 E).
pub const CHEST_ENERGY_CAP: u64 = 100_000u64

/// Builds the 88-byte `ItemDef` for `ember:ember_pickaxe`.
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

/// Builds the 88-byte `ItemDef` for `ember:ember_chestplate`.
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

/// Auto-harvest entrypoint called by `marrow fuse --compile`.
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

/// Runs armor and energy-shield mitigation for a single hit using `1 E` battery charge.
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
}
```

:::details Show attribute stack modifiers & powered durability (combat.AttributeStack)
```blood title=ember/gear_attributes.blood
namespace ember

/// Builds the resolved `combat.AttributeStack` for a blaze-forged Ember Pickaxe
/// with a `+10%` mining-speed grip bonus and pickaxe harvest capability.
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
/// and powered durability absorption (`SHIELD_E_PER_DMG` per absorbed point).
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
}
```
:::

| Scenario | Result | Notes |
|---|---|---|
| Emberite ore (hardness 3.0) | `10` ticks | Diamond tier (`3`), Efficiency `0` |
| Obsidian (hardness 50.0) | `167` ticks | Drops to `43` ticks with Efficiency V |
| 10.0 raw hit, empty battery | `8.4 HP`, `0 E` | Armor (`8.0`) and toughness (`2.0`) only |
| 10.0 raw hit, ratio 0.50 | `4.2 HP`, `1,050 E` | Shield absorbs half of post-armor damage |
| 10.0 raw hit, ratio 0.75 | `2.1 HP`, `1,576 E` | Energy cost rounds up to whole `1 E` |

## 3. Test and fuse {#test}

Run your combat checks in memory first. `combat.mitigate_damage` and `combat.durability_cost` are pure and deterministic, so every assertion runs in milliseconds without starting Minecraft.

:::tabs
```blood label=ember/gear_tests.blood
namespace ember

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
}
```

```blood label=ember/package.blood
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
```

```blood label=ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["1.21.1", "26.1.2"]
    caps: [.Assets]
    hooks: [.Init]
    deps: []
}
```
:::

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json
```

## 4. Verify headlessly with CLI or MCP {#drive}

Start standalone vanilla Minecraft with `--agent --headless --seed 0x6D6172726F77`. Equip both items, mine an obsidian block, spawn a zombie for one controlled hit, and save a frame.

:::tabs
```sh label="CLI (marrow drive)"
marrow drive act '{"type":"cmd","text":"/give @p ember:ember_pickaxe 1"}'
marrow drive act '{"type":"cmd","text":"/item replace entity @p armor.chest with ember:ember_chestplate"}'
marrow drive cmd "/setblock 0 64 2 minecraft:obsidian"
marrow drive act '{"type":"dig","pos":[0,64,2],"face":"up"}'
marrow drive act '{"type":"cmd","text":"/summon minecraft:zombie 0 64 2"}'
marrow drive wait --frames 30
marrow drive state
marrow drive shot --stage final -o gear-shield-50.png
```

```json label="MCP (marrow mcp)"
[
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/item replace entity @p armor.chest with ember:ember_chestplate" } },
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/summon minecraft:zombie 0 64 2" } },
  { "tool": "mc_wait", "arguments": { "frames": 30 } },
  { "tool": "mc_state", "arguments": {} },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

## 5. Tweak the shield ratio and compare {#tweak}

Keep `marrow dev` watching your folder so edits reload in place without restarting Minecraft. Change `SHIELD_RATIO` from `0.5f32` to `0.75f32`, save, and replay the exact `--seed 0x6D6172726F77` test.

```blood title="ember/gear.blood (line 4)"
// Before:
// pub const SHIELD_RATIO: f32 = 0.5f32
// After:
pub const SHIELD_RATIO: f32 = 0.75f32
```

```sh title=Terminal
marrow dev ember --game-dir ./run
# After saving gear.blood, re-run the same hit at --seed 0x6D6172726F77:
marrow drive shot --stage final -o gear-shield-75.png
marrow diff-png gear-shield-50.png gear-shield-75.png --out-diff gear-shield-diff.png
```

:::compare
![Pickaxe only](/media/docs/first-tool-armor-compare-before.webp)

![Pickaxe & Chestplate](/media/docs/first-tool-armor-compare-after.webp)
:::

Custom 16x16 items from ember.clot: the pickaxe alone (left) and paired with the Ember Chestplate in the offhand and hotbar (right). The 0.50 to 0.75 shield ratio itself is verified in SimHost tests; 3D worn armor rendering is not wired yet.
