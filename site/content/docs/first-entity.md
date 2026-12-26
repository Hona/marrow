---
title: Your first entity
description: Build the Cinder Wisp, a floating companion using EntityDef, EntityWorld, GoalRunner, AStar3D, and a bobbing anim rig, then record it following you.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Build the **Cinder Wisp** (`ember:cinder_wisp`), a floating companion. It plans flight paths with `ai.AStar3D`, switches idle and follow goals with `ai.GoalRunner`, and bobs using `anim.AnimClip`. Spawn it headlessly, walk away, and watch it follow.

## 1. Where every file lives {#files}

:::files
- `ember/`
  - `marrow.blood` Mod manifest (`caps: [.Assets, .WorldRead]`)
  - `package.blood` Depends on `marrow`, `content`, `ai`, `anim`
  - `wisp.blood` `EntityDef`, `GoalRunner`, `AStar3D`, and bobbing rig
  - `assets/ember/`
    - `textures/entity/cinder_wisp.png` 32×32 wisp sprite sheet
    - `lang/en_us.json` Display name (`Cinder Wisp`)
:::

## 2. Define the entity, goals, and bobbing rig {#define}

`ai.EntityWorld` stores positions, velocities, and HP in flat columns keyed by generational `EntityId` handles. `ai.GoalRunner` resolves exclusive goals (`GOAL_MOVE`, `GOAL_LOOK`) by priority bitmask with zero virtual dispatch.

```blood title=ember/wisp.blood
namespace ember

/// Vertical bob height in blocks (tweak to change how lively the wisp feels).
pub const WISP_BOB_HEIGHT: f32 = 0.18f32

/// Builds the 56-byte `EntityDef` for `ember:cinder_wisp`.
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

/// Spawns one wisp into `world` and configures follow + wander goals.
pub fn spawn_wisp(mut world: ai.EntityWorld, x: f64, y: f64, z: f64) -> (ai.EntityId, ai.GoalRunner) {
    let id = world.spawn(10u32, 0i32, x, y, z, 0.225f32, 0.45f32, 16.0f32)
    let goals = ai.GoalRunner.new()
    let _g0 = goals.add(ai.goal_slot(1u16, 0u8, ai.GOAL_MOVE | ai.GOAL_LOOK)) // follow owner
    let _g1 = goals.add(ai.goal_slot(2u16, 1u8, ai.GOAL_MOVE))                // gentle hover
    (id, goals)
}

/// Plans a bounded 3D flying path from `start` to `goal` over a voxel passability grid.
pub fn plan_flight(
    mut solver: ai.AStar3D,
    solid: [u8],
    start: ai.BlockPos,
    goal: ai.BlockPos,
    mut out_path: Vec<ai.BlockPos>,
) -> ai.PathResult {
    solver.find_path_fly(0i32, 60i32, 0i32, 16u32, 16u32, 16u32, solid, start, goal, 512u32, mut out_path)
}
```

`world.spawn` above inserts into a local `ai.EntityWorld`. To spawn a registered entity in a live Minecraft world from a server hook (requires `.WorldWrite`), use `marrow.WorldWrite.spawn_entity_nbt(dim, pos, type_hash, "")` for any summonable type (`content.ENT_SUMMONABLE` or vanilla) in a loaded chunk. If you call `marrow.WorldWrite.spawn_entity(def_id, dim, pos, half_w, height, max_hp)` instead (for example, for a non-summonable Marrow entity), resolve `def_id` at runtime with `marrow.Data.find_def_id(content.TBL_ENTITY.to_u8(), id_hash)`. That index counts the merged `TBL_ENTITY` table across all loaded mods, so a hardcoded index shifts when another mod registers entities (use `marrow.sim_register_def` with a non-zero ID to test this in `SimHost`). On a live host, `half_w`, `height`, and `max_hp` are ignored and apply only in `SimHost`; the spawned entity always uses the `width`, `height`, and `max_hp` from its registered `content.EntityDef`.

:::details Show bobbing Skeleton & AnimClip snippet
```blood title=ember/wisp_anim.blood
namespace ember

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
    let kfs: Vec<anim.Keyframe> = [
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
}
```
:::

## 3. Spawn headlessly and walk away {#capture}

Summon the wisp right behind you, start a `fixed_step` recording via `POST /record/start`, walk 10 blocks away with `marrow drive goto`, turn around with `marrow drive look`, and watch it glide along the `AStar3D` waypoints.

```sh title=Terminal
# POSIX shell; read port and token from <gameDir>/.marrow/control.json (Windows PowerShell: use curl.exe or Invoke-RestMethod, or run marrow record --scenario <script.json> --out <video.webm>)
marrow drive act '{"type":"cmd","text":"/summon ember:cinder_wisp 0 65 1"}'
curl -sf -X POST "http://127.0.0.1:$PORT/record/start" -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" -d '{"path":"wisp-follow.mp4","pace":"fixed_step","fps":60,"codec":"mp4"}'
marrow drive goto 10 64 1
marrow drive look 90 6
marrow drive wait --frames 90
curl -sf -X POST "http://127.0.0.1:$PORT/record/stop" -H "Authorization: Bearer $TOKEN"
```

:::compare
![Warm ember](/media/docs/first-entity-compare-before.webm)

![Sky cyan](/media/docs/first-entity-compare-after.webm)
:::

2-bone animated Cinder Wisp mesh with orbiting shards and rising embers, comparing warm ember versus sky cyan tint. Bobbing height and AStar3D pathing are verified in SimHost tests.

## 4. Test entities in SimHost {#simhost}

Use `marrow.sim_add_entity` to spawn a creature by its canonical name (without calling `sim_register_def` or editing `canonical_hashes`), and `marrow.sim_set_entity_flags` to set `ENTITY_FLAG_*` bits returned by `WorldRead.entity_get` (such as `ENTITY_FLAG_HOSTILE`, `ENTITY_FLAG_TAMED`, `ENTITY_FLAG_SNEAKING`, `ENTITY_FLAG_JUMPING`, `ENTITY_FLAG_HURT`, or `ENTITY_FLAG_DEAD`).

```blood title=entity_tests.blood
test "finds hostile zombie in SimHost" {
    let s = marrow.sim_new()
    defer marrow.sim_close(move s)

    let pos = marrow.Vec3d { x: 0.0f64, y: 64.0f64, z: 4.0f64 }
    let zombie = marrow.sim_add_entity(s, "minecraft:zombie", 0i32, pos, 0.3f32, 1.95f32, 20.0f32)
    marrow.sim_set_entity_flags(s, zombie, marrow.ENTITY_FLAG_HOSTILE | marrow.ENTITY_FLAG_ON_GROUND)

    provide { marrow.SimHost(s) } {
        let .Some(info) = marrow.WorldRead.entity_get(zombie) else { assert false; return }
        assert info.type_hash == prim.id_hash_full("minecraft:zombie")
        assert (info.flags & marrow.ENTITY_FLAG_HOSTILE) != 0u32
    }
}
```

On a live server, `ENTITY_FLAG_JUMPING` is set from `LivingEntity.isJumping()` (including mobs driven by `JumpControl`, such as slimes, magma cubes, and rabbits) plus held `ServerPlayer` jump input to match `PLAYER_FLAG_JUMPING`. The host samples it at the end of the server tick after movement, so `ENTITY_FLAG_ON_GROUND` may already be clear on the jump tick; vanilla does not sync it to clients for remote entities, and velocity-only leaps such as frog or goat long jumps do not set it. Player sleeping state is tracked separately on `PlayerVitals.flags` (`PLAYER_FLAG_SLEEPING`) via `marrow.sim_set_player_vitals`.

In client hooks, `EntityInfo.flags` also reports `ENTITY_FLAG_INVISIBLE_TO_LOCAL` (vanilla `Entity.isInvisibleTo` for the local player, so spectators and teammates with `seeFriendlyInvisibles` still see the entity) and `ENTITY_FLAG_NAME_TAG_HIDDEN` (vanilla `26.4.1` name tag visibility and `NAME_TAG_DISTANCE` rules). Both bits are always `0` in server hooks and on dedicated servers (and in `SimHost` when `SVC_BIT_UI` is cleared from `SimState.host_caps_mask`). To check whether a scoreboard objective occupies the `BELOW_NAME` slot, read `HUD_BAR_FLAG_BELOW_NAME` from `Ui.hud_bars()` (toggle it in `SimHost` with `marrow.sim_set_below_name` once `sim_set_hud_bars` has set a snapshot).

## 5. Read what an entity holds and wears {#worn}

`WorldRead.entity_item(entity, slot)` returns one item of a mob, player, or armor stand. `WorldRead.entity_item_details(entity, slot)` returns its damage, enchantment count, and flags. Both work in client and server hooks.

| Slot | What it reads |
| --- | --- |
| `ENTITY_HAND_MAIN`, `ENTITY_HAND_OFF` | Held items. The main hand slot is also the stack of a dropped item. |
| `ENTITY_ARMOR_FEET`, `ENTITY_ARMOR_LEGS`, `ENTITY_ARMOR_CHEST`, `ENTITY_ARMOR_HEAD` | Worn armor. The head slot also holds blocks and player heads. |
| `ENTITY_ARMOR_BODY` | Horse armor, wolf armor, a llama carpet, or a happy ghast harness. |
| `ENTITY_SADDLE` | A saddle. |

```blood title=worn.blood
namespace my_mod

/// Returns `true` when the helmet of `entity` has less than a tenth of its durability left.
pub fn helmet_almost_broken(entity: ai.EntityId) -> bool needs { marrow.WorldRead } {
    let .Some(d) = marrow.WorldRead.entity_item_details(entity, marrow.ENTITY_ARMOR_HEAD) else { return false }
    if d.max_damage == 0u32 { return false }
    let left: u64 = if d.damage >= d.max_damage { 0u64 } else { (d.max_damage - d.damage).to_u64() }
    left * 10u64 < d.max_damage.to_u64()
}
```

An empty slot returns `marrow.stack_handle_empty()` and `.None`. In SimHost tests, fill a slot with `marrow.sim_set_entity_item` and `marrow.sim_set_entity_item_details`.
