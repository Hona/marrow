---
title: Coming from GeckoLib
description: Replace GeoEntity, GeoModel, AnimationController, and per-bone matrix stacks with Marrow's anim package (256 x 48 B BonePaletteUbo) and single-pass instanced gpu.MeshRenderer.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

GeckoLib binds Java marker interfaces (`GeoEntity`, `GeoBlockEntity`) to reflection-backed controllers and pushes matrix stacks per `GeoBone` every frame. Marrow keeps your \*\*Bedrock `1.8.0` `*.animation.json` files and Molang curves**, evaluates them into a flat `anim.Pose`, solves `48 B` `anim.Mat3x4` bones, and draws every skinned instance in **one GPU pass** with **zero JVM GC allocation\*\*.

## 1. Concept and API map {#gecko-map}

| In GeckoLib | In Marrow | Key difference |
|---|---|---|
| GeoEntity / GeoBlockEntity | `anim.Skeleton` + `anim.AnimPlayer` + `anim.Pose` | Plain Blood structs on your state. No `AnimatableInstanceCache` or `registerControllers` hook. |
| GeoModel (\*.geo.json) | Packed `32 B` `gpu.MeshVertex` + `gpu.MeshRenderer.upload_mesh` (or `marrow.Gpu.mesh_upload_v32` / `mesh_unregister`) | Oct-encoded normals/tangents (`[i16; 4]`), normalized UVs (`[u16; 2]`), `4` bone joints (`[u8; 4]`), and `4` weights (`[u8; 4]`). |
| \*.animation.json | `anim.parse_bedrock_animations(json)` | Reads Bedrock `1.8.0` JSON directly into `Vec<anim.AnimClip>` (rotations in degrees, Catmull-Rom or linear). |
| Molang expressions | `expr.Program` + `expr.VarBinding` + `expr.eval` | Compiled once into bounded bytecode (`DEFAULT_MAX_STEPS`), never re-parsed per frame. |
| AnimationController | `anim.AnimPlayer` (`new`, `play`, `advance`, `blend_alpha`) | Integer clip index plus linear `crossfade_s` duration. No controller map allocation. |
| RawAnimation.begin().thenLoop() / PlayState | `anim.AnimClip` + `anim.LoopMode` + `AnimPlayer.play` | Explicit state machine in Blood: call `AnimPlayer.play(mut p, clip_id, 0.2f32)` when state changes. |
| GeoBone transforms | `anim.Pose`, `anim.quat_from_euler_zyx`, `anim.quat_slerp`, `anim.blend_poses` | Quaternion interpolation and pose blending write into caller-owned scratch buffers (`0` heap allocs). |
| GeoRenderer matrix stack | `BonePaletteUbo` (`256 x 48 B` = `12,288 B`, slot `6`) + `gpu.MeshRenderer.flush` | Single-pass instanced draw call using `64 B` `gpu.MeshInstance` records and an `8x1` palette or atlas texture. |

## 2. Compact GPU layout {#gecko-vertex}

Every skinned vertex is exactly `32` bytes (`gpu.MESH_VERTEX_BYTES`), every instance fits in one `64`-byte cache line (`gpu.MESH_INSTANCE_BYTES`), and every bone matrix is a `48`-byte affine `3x4` (`3 x vec4`, implicit fourth row `[0, 0, 0, 1]`). `BonePaletteUbo` holds `256` bones (`12,288 B`) at uniform binding slot `6` (`gpu.BONE_PALETTE_UBO_SLOT`), and each `MeshInstance.meta[0]` stores its `bone_base` offset.

## 3. Animation playback and bone blending {#gecko-ctrl}

Instead of returning `PlayState.CONTINUE` from a callback registered on `AnimatableManager`, advance `anim.AnimPlayer` in your tick or render hook, sample into pre-allocated `Pose` buffers, blend layers with `anim.blend_poses` or `anim.quat_slerp`, and solve the world palette.

:::compare
```java label=GeckoLib
private static final RawAnimation IDLE =
    RawAnimation.begin().thenLoop("animation.relic.idle");
private static final RawAnimation ACTIVE =
    RawAnimation.begin().thenLoop("animation.relic.active");

@Override
public void registerControllers(AnimatableManager.ControllerRegistrar regs) {
    regs.add(new AnimationController<>(this, "main", 4, state -> {
        if (this.isActive()) return state.setAndContinue(ACTIVE);
        return state.setAndContinue(IDLE);
    }));
}

@Override
public void setCustomAnimations(RelicEntity e, long id, AnimationState<RelicEntity> st) {
    GeoBone head = getAnimationProcessor().getBone("head");
    if (head != null) head.setRotY(headYawRad);
}
```

```blood label=Marrow
namespace my_mod

pub const CLIP_IDLE: i32 = 0i32
pub const CLIP_ACTIVE: i32 = 1i32

/// Advances playback, blends an optional additive pose, and solves Mat3x4 bones.
pub fn step_relic_rig(
    skel: anim.Skeleton,
    clips: [anim.AnimClip],
    mut player: anim.AnimPlayer,
    mut scratch: anim.Pose,
    mut pose: anim.Pose,
    layer_pose: anim.Pose,
    mut blended: anim.Pose,
    head_bone: u64,
    target_yaw: anim.Quat,
    active: bool,
    dt_s: f32,
    mut out_mats: [anim.Mat3x4],
) -> u32 {
    let want: i32 = if active { CLIP_ACTIVE } else { CLIP_IDLE }
    if player.cur_clip != want {
        // 0.2 s linear crossfade (matches 4 ticks at 20 TPS).
        anim.AnimPlayer.play(mut player, want, 0.2f32)
    }
    anim.AnimPlayer.advance(mut player, dt_s)
    anim.sample_player(skel, clips, player, mut scratch, mut pose)

    // Smoothly turn a single bone without allocating.
    let cur: anim.Quat = pose.rot[head_bone]
    pose.rot[head_bone] = anim.quat_slerp(cur, target_yaw, 0.15f32)

    // Blend a secondary layer into a caller-owned output pose (zero allocs).
    anim.blend_poses(pose, layer_pose, 0.25f32, mut blended)

    anim.solve_world_palette(skel, blended, mut out_mats)
}
```
:::

## 4. Uploading bones and instanced drawing {#gecko-draw}

Pack each solved `anim.Mat3x4` with `anim.mat3x4_write_le`, upload the palette once with `gpu.MeshRenderer.upload_bones`, queue one or many `gpu.MeshInstance` structs with `gpu.MESH_FLAG_SKINNED`, and flush once against your `8x1` palette or atlas texture. Marrow saves and restores vanilla GL state around the flush.

:::compare
```java label=GeckoLib
public class RelicRenderer extends GeoEntityRenderer<RelicEntity> {
    public RelicRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new RelicModel());
    }
}
// Every entity runs a separate recursive GeoBone pass and matrix push/pop.
```

```blood label=Marrow
namespace my_mod

/// Packs solved bones into a byte slice, queues one skinned instance, and flushes.
pub fn draw_relic_batch(
    mut mr: gpu.MeshRenderer,
    mesh_id: u32,
    mats: [anim.Mat3x4],
    mut bone_bytes: [u8],
    world_pos: [f64; 3],
    cam_pos: [f64; 3],
    ubo_buf: u32,
    atlas_tex: u32,
    mat_lut_tex: u32,
    lightmap_tex: u32,
    main_fbo: u32,
    w: i32,
    h: i32,
) needs { sys.SysC, gl_api.GlDispatch } {
    let i: u64 = 0u64
    while i < mats.len() {
        anim.mat3x4_write_le(mats[i], mut bone_bytes, i * anim.BONE_MAT_BYTES)
        i += 1u64
    }
    mr.upload_bones(bone_bytes)

    let inst: gpu.MeshInstance = gpu.MeshInstance.identity()
    // meta = (bone_base, mat_hint_id, flags, pad)
    inst.meta = [0u16, 0u16, gpu.MESH_FLAG_SKINNED, 0u16]
    mr.push(mesh_id, inst, world_pos, cam_pos)

    // Draws all queued instances in one pass using an 8x1 palette or atlas texture.
    mr.flush(ubo_buf, 0u32, atlas_tex, mat_lut_tex, lightmap_tex, main_fbo, w, h)
}
```
:::

## 5. Migration steps {#gecko-steps}

:::steps
1. **Keep your Bedrock 1.8.0 animation JSON**

   Load `*.animation.json` directly with `anim.parse_bedrock_animations`. Compile any dynamic Molang bone curves once with `expr`.

2. **Bake geometry into 32 B MeshVertex buffers**

   Store positions, oct-encoded normals, UVs, and up to 4 bone joints/weights per vertex. Upload once at init with `gpu.MeshRenderer.upload_mesh` (or pair with a compact `8x1` palette texture like `examples/ember/demo_scenes.blood`).

3. **Pre-allocate Pose, scratch, and Mat3x4 buffers**

   Keep `pose`, `scratch`, and the `Mat3x4` output slice alive across frames. Guard your solver wrapper with `@budget(max_heap_allocs: 0)` in `marrow test`.

4. **Batch multiple instances per BonePaletteUbo**

   Assign distinct `bone_base` offsets in `MeshInstance.meta[0]` when many mobs share one mesh, up to `256` bones per `12,288 B` palette upload.
:::
