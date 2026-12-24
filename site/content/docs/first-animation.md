---
title: Animations
description: Build a spinning rune ring and bobbing wing rig with marrow/anim Bedrock JSON and a marrow/expr Molang expression, record a fixed-step loop, double the speed, and compare.
---

> [!IMPORTANT] Status
> Live on 1.7.10, 1.21.1, 26.1.2.

**Goal:** Animate an **Ember Relic** crest with a spinning `rune_ring` loaded from Bedrock `*.animation.json` and two wings driven by a live `marrow/expr` Molang curve (`math.sin(query.anim_time * 360) * 15`). Record a fixed-step 2-second loop, double the speed on save, and compare both loops.

## 1. Where every file lives {#files}

Place the Bedrock keyframe clip under `assets/ember/animations/`. Keep the 4-bone `anim.Skeleton`, compiled `expr.Program`, and pose solver in `ember/relic_anim.blood`:

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets, .Render]`, `hooks: [.Init, .ClientTick]`)
  - `package.blood` Depends on `anim`, `expr`, and `math`
  - `relic_anim.blood` 4-bone skeleton, Bedrock clip player, and Molang wing curve
  - `relic_anim_tests.blood` Tests skeleton order, JSON parse, Molang value, and 2x playback
  - `assets/ember/`
    - `animations/ember_relic.animation.json` Bedrock `1.8.0` animation clip (rotations in degrees)
:::

## 2. Combine Bedrock keyframes and Molang {#define}

`anim.parse_bedrock_animations` converts Bedrock degree rotations into radians on load. `expr.compile` compiles Molang text once into compact bytecode. Like Bedrock, `math.sin` in `marrow/expr` takes **degrees**, and `expr.eval` executes on a fixed 64-slot stack with zero heap allocations.

```blood title=ember/relic_anim.blood
namespace ember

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
}
```

:::details Show ember_relic.animation.json
```json title=assets/ember/animations/ember_relic.animation.json
{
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
}
```
:::

```blood title=ember/relic_anim_tests.blood
namespace ember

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
}
```

## 3. Test and bundle into pack.clot {#bundle}

Run your animation test and fuse `ember`. The animation JSON packs into slot 4 (`SECT_ASSET_VFS`), and compiled model packs live in slot 12 (`SECT_MODELS_PACK`).

```sh title=Terminal
marrow test ember
marrow fuse --compile ember -o pack.clot
marrow inspect pack.clot --json
```

## 4. Record a fixed-step 2-second loop {#capture}

Spawn the relic on a flat world with `--seed 0x6D6172726F77 --agent --headless`. Record 120 frames at 60 fps via `POST /record/start` (`pace: "fixed_step"`) so one clip matches the exact 2.0-second cycle.

:::tabs
```sh label="marrow drive"
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
marrow drive act '{"type":"cmd","text":"/summon ember:ember_relic 0 65 3"}'
marrow drive goto 0 64 0
marrow drive look 0 2
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"relic-1x.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 30
marrow drive shot --stage final -o relic-1x-f30.png
marrow drive wait --frames 90
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
```

```json label="marrow mcp (frame 30)"
[
  { "name": "mc_act", "arguments": { "type": "cmd", "text": "/summon ember:ember_relic 0 65 3" } },
  { "name": "mc_wait", "arguments": { "frames": 30 } },
  { "name": "mc_screenshot", "arguments": { "stage": "final" } }
]
```
:::

## 5. Double the rotation speed on save {#tweak}

With `marrow dev ember` running, change `RING_SPEED` from `1.0f32` to `2.0f32` and save. Re-run the exact same 120-frame capture at `--seed 0x6D6172726F77`.

```blood title=ember/relic_anim.blood
// Before:
// pub const RING_SPEED: f32 = 1.0f32

// After:
pub const RING_SPEED: f32 = 2.0f32
```

```sh title=Terminal
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"relic-2x.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive wait --frames 30
marrow drive shot --stage final -o relic-2x-f30.png
marrow drive wait --frames 90
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
marrow diff-png relic-1x-f30.png relic-2x-f30.png --out-diff relic-diff.png
```

## 6. Compare 1x vs. 2x side by side {#compare}

Both loops start on the exact same tick with `--seed 0x6D6172726F77`. At frame 30 (0.5 s), the 1x ring reaches 90 degrees while the 2x ring reaches 180 degrees.

:::compare
![Before · 1.0x speed](/media/docs/first-animation-compare-before.webm)

![After · 2.0x speed](/media/docs/first-animation-compare-after.webm)
:::

One 2.0 s fixed-step loop comparing 1x and 2x rune-ring rotation speed.
