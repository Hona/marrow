---
title: Your first weapon
description: Build the Ember Blade with custom damage and a crimson slash burst, record a headless combat clip against a zombie, swap one hex color to ice blue, and compare both frame-identical videos side by side.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Build the **Ember Blade** (`ember:blade`) with a crimson slash burst (`0xDC1F3AFF`). Test it headlessly against a zombie and watch the clip inline. Then change **one line** to ice blue (`0x38BDF8FF`), re-run with `--seed 0x6D6172726F77`, and compare both videos side by side with the exact same zombie pose and frame count.

## 1. Where every file lives {#files}

Drop the item texture and handheld model under `assets/ember/`, and keep the stats, combat formula, and slash burst in `lib.blood`:

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets, .Render]`)
  - `package.blood` Depends on `marrow`, `content`, `combat`, `particle`
  - `lib.blood` Blade `ItemDef`, slash color, and particle burst
  - `tests.blood` Verifies damage curve and zero-alloc particle burst
  - `assets/ember/`
    - `textures/item/ember_blade.png` 16×16 pixel-art sword sprite
    - `models/item/blade.json` Inherits `minecraft:item/handheld`
    - `items/blade.json` Optional on 26.x; synthesized from `models/item/blade.json` when omitted
    - `lang/en_us.json` Display name (`Ember Blade`)
:::

Minecraft 26.x reads item models through `assets/<ns>/items/<id>.json`. When you omit it, `marrow fuse` (and `VirtualPackV2` at runtime) synthesizes a default entry pointing at `models/item/<id>.json`, or `models/block/<id>.json` for registered items without an item model. Explicit `items/<id>.json` files (for example custom selectors or tints) are kept untouched.

## 2. Define the blade and crimson slash {#code}

Put the slash tint in a single constant `SLASH_COLOR` (`0xRRGGBBAA`) so you can tweak it later without hunting through code. `particle.emit_burst` writes straight into a pre-allocated `ParticlePool` with zero heap allocations.

```blood title=ember/lib.blood
namespace ember

/// Primary slash particle color (0xRRGGBBAA). Change this one line to recolor.
pub const SLASH_COLOR: u32 = 0xDC1F3AFFu32
/// Fade-out color at the end of each spark's lifetime.
pub const SLASH_FADE: u32 = 0xFF8A3D00u32

/// Builds the 88-byte `ItemDef` for `ember:blade`.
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

/// Emits a deterministic additive spark ring at the impact point `(x, y, z)`.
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

/// Registers `ember:blade` into a fused content table.
pub fn register_content(mut pack: content.ContentPackBuilder) {
    content.ContentPackBuilder.add_item(mut pack, "ember", "blade", ember_blade_def())
}
```

:::details Show handheld JSON, manifest, package.blood & unit test
```blood title="ember/marrow.blood, package.blood & tests.blood"
// ember/marrow.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    sdk: "^0.3.1"
    side: .Both
    mc: ["26.4.1"]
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
}
```
:::

## 3. Test and bundle {#bundle}

Run your in-memory unit tests first, then fuse the mod (and its texture/model) into `pack.clot`.

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
```

## 4. Spawn a zombie and record headlessly {#record}

Launch the client headlessly with `--seed 0x6D6172726F77 --agent --headless`, give yourself the blade, spawn a zombie three blocks ahead, start recording via `POST /record/start` with `pace: "fixed_step"`, look at the zombie, and swing. Because `fixed_step` ties the simulation clock to the video frame counter, the clip is reproducible down to the exact tick.

```sh title=test-blade.sh
# Launch headless client with fixed seed 0x6D6172726F77 (once per run)
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
marrow drive act '{"type":"cmd","text":"/give @p ember:blade 1"}'
marrow drive act '{"type":"cmd","text":"/summon minecraft:zombie 0 64 3"}'
marrow drive look 0 12
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"slash-crimson.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 8
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 40
marrow drive shot --stage final -o impact-crimson.png
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
```

## 5. Watch your first clip {#watch-first}

Play the recorded impact right here. No manual aiming, screen recorder, or window switching.

![Ember Blade: crimson slash](/media/docs/first-weapon-crimson.webm)

Fixed-step crimson slash burst recorded headlessly on an earlier Marrow build (Minecraft 26.1.2; 26.4.1 recapture pending).

## 6. Change one line: crimson → ice blue {#tweak}

Suppose you want a frost variant instead of crimson. Edit line 4 of `ember/lib.blood`, press save to hot-reload via `marrow dev`, and re-run the exact same script with `--seed 0x6D6172726F77`:

```blood title="ember/lib.blood (line 4)"
// Before:
// pub const SLASH_COLOR: u32 = 0xDC1F3AFFu32
// After:
pub const SLASH_COLOR: u32 = 0x38BDF8FFu32
```

```sh title=Terminal
# Re-run the exact same sequence with --seed 0x6D6172726F77
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"slash-ice.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 8
marrow drive act '{"type":"attack","target":[0.0,65.0,3.0]}'
marrow drive wait --frames 40
marrow drive shot --stage final -o impact-ice.png
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"

# Quantify the pixel diff and render a 5x highlight PNG
marrow diff-png impact-crimson.png impact-ice.png --out-diff impact-diff.png
```

## 7. Compare both videos side by side {#compare}

Both runs used `--seed 0x6D6172726F77` and `pace: "fixed_step"`, so the zombie pose, knockback arc, grass pixels, and spark positions are **identical**. Only the slash color changed.

:::compare
![Before · Crimson](/media/docs/first-weapon-compare-before.webm)

![After · Ice blue](/media/docs/first-weapon-compare-after.webm)
:::

Synced playback: identical seed, identical simulation frames, only SLASH_COLOR changed.
