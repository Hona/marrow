---
title: Enchants & effects
description: Add the Scorching enchantment and ticking Ashen Burn status effect with marrow/combat, attack a zombie at seed 0x6D6172726F77, record a fixed-step video, bump the amplifier on save, and compare side by side.
---

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

**Goal:** Add the **Scorching** enchantment (`ember:scorching`, levels I to III) and the ticking **Ashen Burn** status effect (`ember:ashen_burn`). Attack a zombie with an enchanted Ember Blade at `--seed 0x6D6172726F77`, record a fixed-step video, bump `BURN_AMPLIFIER` from `0` (level I) to `2` (level III) on save with `marrow dev`, and compare both clips side by side.

## 1. Where every file lives {#files}

Place the definitions, conflict rules, and tick logic in `ember/scorch.blood`. Add one 18x18 effect icon and the English strings under `assets/ember/`.

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets]`)
  - `package.blood` Depends on `marrow`, `content`, and `combat`
  - `scorch.blood` `EnchantmentDef`, `EffectDef`, conflict check, and tick step
  - `scorch_tests.blood` Conflict, stacking, tick damage, and expiry tests
  - `assets/ember/`
    - `textures/mob_effect/ashen_burn.png` 18x18 status effect icon
    - `lang/en_us.json` Enchantment and effect display names
:::

## 2. Define Scorching and Ashen Burn {#define}

`combat.EnchantSet` packs up to 16 `(id << 12) | level` entries in sorted order with zero heap allocations. `combat.EffectMap` holds up to 24 `ActiveEffect` slots using zero-based `amplifier` (`0` = level I), and `combat.amp_to_level` turns it into a 1-based level for damage formulas. Use `EffectMap.apply_uncurable` instead of `apply` if you want an effect that milk cannot clear.

```blood title=ember/scorch.blood
namespace ember

/// Custom 20-bit runtime ID for `ember:scorching` (above vanilla 1..=20).
pub const ENCH_SCORCHING: u32 = 1001u32

/// Custom runtime ID for `ember:ashen_burn`.
pub const EFF_ASHEN_BURN: u16 = 1001u16

/// Zero-based Ashen Burn amplifier applied on hit (0 = level I, 2 = level III).
pub const BURN_AMPLIFIER: u8 = 0u8

/// Ticks between periodic Ashen Burn damage pulses (20 ticks = 1 second).
pub const BURN_TICK_INTERVAL: u32 = 20u32

/// Duration added per Scorching level (60 ticks = 3 seconds).
pub const BURN_DURATION_PER_LVL: i32 = 60i32

/// Builds the 40-byte `EnchantmentDef` for `ember:scorching`.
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

/// Builds the 32-byte `EffectDef` for `ember:ashen_burn`.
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

/// Auto-harvest entrypoint called by `marrow fuse --compile`.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    register_scorch(mut pack)
}

/// Returns custom mutual-exclusion pairs (Scorching cannot stack with Fire Aspect).
pub fn scorching_conflicts() -> [(u32, u32); 1] {
    [(ENCH_SCORCHING, combat.ENCH_FIRE_ASPECT)]
}

/// Creates an `EnchantSet` carrying `ember:scorching` at `level`.
pub fn enchant_blade(level: u32) -> combat.EnchantSet {
    let set: combat.EnchantSet = combat.EnchantSet.new()
    let _: bool = combat.EnchantSet.set_level(mut set, ENCH_SCORCHING, level)
    set
}

/// Applies Ashen Burn to `target` when the attacking blade carries Scorching.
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
        Dep { name: "combat", caps: [] }
    ]
}

// ember/assets/ember/lang/en_us.json
// {
//   "enchantment.ember.scorching": "Scorching",
//   "effect.ember.ashen_burn": "Ashen Burn"
// }
```
:::

## 3. Test conflicts, ticking, and expiry {#test}

Verify that Scorching conflicts with Fire Aspect, pulses six times over 120 ticks for Scorching II (`9.0 HP` at level I), expires on tick 120, and clears via `clear_curable`.

```blood title=ember/scorch_tests.blood
namespace ember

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
}
```

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
```

## 4. Attack a zombie and record headlessly {#drive}

Spawn a zombie three blocks ahead at `--seed 0x6D6172726F77`, start recording via `POST /record/start` with `pace: "fixed_step"` and `fps: 60`, swing the enchanted blade, and wait 120 frames to capture the burn ticks.

:::tabs
```sh label="CLI (marrow drive)"
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
marrow drive act '{"type":"cmd","text":"/give @p ember:blade 1"}'
marrow drive act '{"type":"cmd","text":"/enchant @p ember:scorching 2"}'
marrow drive act '{"type":"cmd","text":"/summon minecraft:zombie 0 64 3"}'
marrow drive look 0 12
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"scorch-amp0.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 8
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 120
marrow drive shot --stage final -o scorch-amp0.png
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
```

```json label="MCP (marrow mcp)"
[
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/enchant @p ember:scorching 2" } },
  { "tool": "mc_act", "arguments": { "type": "cmd", "text": "/summon minecraft:zombie 0 64 3" } },
  { "tool": "mc_wait", "arguments": { "frames": 8 } },
  { "tool": "mc_logs", "arguments": { "since": 0 } },
  { "tool": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

## 5. Bump the amplifier on save and compare {#tweak}

With `marrow dev ember --game-dir ./run` running, change `BURN_AMPLIFIER` from `0u8` (`1.5 HP` per pulse) to `2u8` (`4.5 HP` per pulse) and save. Replay the same `--seed 0x6D6172726F77` clip and diff the final frames.

```blood title="ember/scorch.blood (line 10)"
// Before:
// pub const BURN_AMPLIFIER: u8 = 0u8
// After:
pub const BURN_AMPLIFIER: u8 = 2u8
```

```sh title=Terminal
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"scorch-amp2.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 8
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 120
marrow drive shot --stage final -o scorch-amp2.png
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
marrow diff-png scorch-amp0.png scorch-amp2.png --out-diff scorch-diff.png
```

:::compare
![Before · Level I (amp 0)](/media/docs/first-enchant-effect-compare-before.webm)

![After · Level III (amp 2)](/media/docs/first-enchant-effect-compare-after.webm)
:::

Identical seed, zombie pose, and swing frame. Only BURN_AMPLIFIER changed.
