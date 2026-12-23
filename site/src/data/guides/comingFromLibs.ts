import type { DocGroup, DocPage } from "../docsTypes";

const COMING_FROM_GROUP: DocGroup = "Coming from";

export const COMING_FROM_LIBS: DocPage[] = [
  // -------------------------------------------------------------------------
  // 1. Coming from ModularUI2
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-modularui",
    group: COMING_FROM_GROUP,
    title: "Coming from ModularUI2",
    short: "Coming from ModularUI2",
    readTime: "6 min",
    summary:
      "Map ModularUI2 panels, constraints, flows, drawables, synced values, themes, and debug mode to Marrow's flat Blood UI stack: one instanced draw call, zero CRTP generics, and an automatic semantic UI tree.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from).",
      },
      {
        type: "p",
        text: "ModularUI2 builds screens from deep Java widget hierarchies (`Widget<W extends Widget<W>>`), mutable lifecycles, string-keyed sync maps, and per-quad GL flushes. Marrow keeps the same ergonomic ideas inside flat, integer-snapped Blood value structs (`@derive(Copy, Eq)`), rendered in **one instanced draw call** with **zero Mixins or ASM**.",
      },
      {
        type: "callout",
        tone: "status",
        title: "What ships today vs. actively finishing",
        text: "**Recommended long-term API:** build on `layout` (including `packages/engine/layout/constraint.blood` with `Constraint`, `solve_constraint`, `FlexSpec`, `GridSpec`, `ScrollState`, `DraggablePanel`, and `PagedState`), `ui` (`Drawable`, `DragPayload`, `ghost_drop_target`, `emit_debug_bounds_overlay`, `draw_sprite_subrect`, `draw_nine_slice`, `draw_tiled_rect`, `item_slot`, `begin_tooltip`, single instanced draw call over `40 B` `UiInstance` records, `5` Z-layers, `uClips[32]` scissor table, `4,096`-slot lazy multi-layer item icon atlas, zero-GL empty `HOOK_HUD_2D` frames, and automatic `UiNode` tree), and `kits/vanilla` (`kit_vanilla`) over `needs { marrow.UiV2 }` (part of the **11-service capability-split mod SDK v2**). Typed sync (`net.SyncSchema`, `SyncState`, `SyncBool`, `SyncI64`, `SyncF32`, `SyncStr`, `SyncStack`, `SyncAccess.ServerOnly` / `ClientWritable`), JSON theme inheritance (`theme.ThemeRegistry`), container routing (`storage.SlotGroupRule`, `apply_container_click`), `expr`, and `marrow fuse --compile` (with `marrow sdk install` for out-of-tree `.bmod` builds) all work today. The former temporary `mui` package has been consolidated into `layout` and `kits/vanilla`. **Actively finishing:** full live `marrow.World` host mirroring and live `/marrow reload themes` wiring.",
      },
      { type: "h2", id: "mui-map", text: "1. Concept and API map" },
      {
        type: "table",
        headers: ["In ModularUI2", "In Marrow", "Key difference"],
        rows: [
          [
            "ModularPanel / SecondaryPanel",
            "`kit_vanilla.container_panel`, `layout.DraggablePanel`, `layout.PagedState` (over `marrow.UiV2`)",
            "No mutable `CLOSED`/`WAIT_DISPOSING`/`DISPOSED` enum or `dispose()` double-free. Panels snap to the integer pixel grid.",
          ],
          [
            "resizer().leftRel().center().coverChildren()",
            "`layout.Constraint`, `layout.solve_constraint`, `layout.cover_children`, `layout.center_in`",
            "Single-pass deterministic `measure -> arrange -> emit` in `packages/engine/layout/constraint.blood`. No recursive `anotherResize` retries.",
          ],
          [
            "Flow.row() / Flow.column()",
            "`layout.FlexSpec`, `layout.solve_flex_row` / `solve_flex_col`, or `layout.LayoutTree` (`style_row` / `style_col`)",
            "Flat SoA arena reused across frames via `clear()`. Retains heap capacity with zero per-frame allocations.",
          ],
          [
            "Grid / ListWidget",
            "`layout.GridSpec` (`GridSpec.cell_rect`), `layout.compute_virtual_grid`, `grid_cell_rect`, `fit_columns`",
            "`O(1)` `f64` visible-range math handles 1M+ rows without building off-screen widgets.",
          ],
          [
            "ScrollData",
            "`layout.ScrollState`, `kit_vanilla.mc_scrollbar`, `layout.Spring`, `marrow.UiV2.push_clip`",
            "Clipping uses a `uClips[32]` shader table instead of clearing `GL_STENCIL_BUFFER_BIT`.",
          ],
          [
            "IDrawable / UITexture / GuiTextures",
            "`ui.Drawable` (`draw_drawable`, `draw_drawable_stack`), `ui.draw_sprite_subrect`, `ui.draw_nine_slice`, `ui.draw_tiled_rect`, `kit_vanilla`",
            "Value-type drawable enum (`None`, `Color`, `Border`, `NineSlice`, `Sprite`, `Item`). Procedural sprites live in one `256x256` atlas; imported mod sheets share the `2048x2048` `uItem` atlas.",
          ],
          [
            "RichTooltip / RichText",
            "`ui.draw_rich_text`, `ui.begin_tooltip` / `push_tooltip_line` / `end_tooltip`, `kit_vanilla.mc_tooltip`, `layout.place_tooltip`",
            "Renders unclipped on `LAYER_TOOLTIP` with screen-clamped placement.",
          ],
          [
            "IntSyncValue / ItemSlotSH / SlotGroup",
            "`net.SyncSchema`, `net.SyncState`, `storage.SlotGroupRule`, `storage.apply_container_click`, `kit_vanilla.mc_slot`",
            "No string sync keys on the wire. `SyncSchema` returns typed 2-byte handles (`SyncBool`, `SyncI64`, `SyncF32`, `SyncStr`, `SyncStack`), checks `schema_hash`, and tracks `screen_rev`.",
          ],
          [
            "ThemeAPI JSON overrides",
            "`theme.ThemeRegistry` (`register_json`, `resolve_screen`, `parse_theme_override`, `parse_theme_index`) + `theme.decode_theme_bcfg`",
            "Resolves `\"parent\"` DAG chains (depth limit 8), rejects cycles cleanly, and supports `tokens`, `widgets`, `sprites`, and per-screen `screens` maps.",
          ],
          [
            "RecipeViewerGhostIngredientSlot",
            "`marrow.UiV2.hovered_ingredient()`, `ui.register_exclusion`, `ui.DragPayload`, `ui.ghost_drop_target`",
            "Panels register exclusion rects so JEI carves around them. `ghost_drop_target` inspects `DragPayload` without mutating real inventory.",
          ],
          [
            "Debug mode (Ctrl+Shift+Alt+C)",
            "Semantic `UiNode` tree (`GET /tree`, `POST /act`, `marrow drive`, `marrow mcp`) + `ui.emit_debug_bounds_overlay`",
            "Every widget emits `id`, `role`, `label`, `value`, and `bounds` automatically with no manual `.name(...)` calls.",
          ],
        ],
      },
      { type: "h2", id: "mui-panel", text: "2. Panels, layout, and sprites" },
      {
        type: "p",
        text: "Compare a classic ModularUI2 builder pyramid and Marrow's reusable `layout.LayoutTree` paired with `kit_vanilla` and `ui.draw_sprite_subrect` (for anchor-based positioning, use `layout.Constraint` and `layout.solve_constraint` in `packages/engine/layout/constraint.blood`). Call `tree.clear()` each frame to keep heap allocations at zero.",
      },
      {
        kind: "code-compare",
        left: {
          label: "ModularUI2",
          filename: "Java",
          lang: "java",
          code: `ModularPanel panel = ModularPanel.defaultPanel("crusher", 176, 166)
    .center()
    .padding(7);

Flow top = Flow.row()
    .leftRel(0.0f).widthRel(1.0f).height(58)
    .childPadding(6)
    .child(new ItemSlot().slot(new ModularSlot(inv, 0)).size(18, 18))
    .child(new ProgressWidget()
        .texture(GuiTextures.PROGRESS_ARROW, 20)
        .size(24, 17))
    .child(new ItemSlot().slot(new ModularSlot(inv, 1)).size(26, 26));

panel.child(Flow.column().coverChildrenHeight().child(top));`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace my_mod

/// Draws a pixel-snapped Crusher screen using shipping layout and UI APIs.
pub fn draw_crusher(
    mut ctx: ui.UiContext,
    mut tree: layout.LayoutTree,
    screen_w: f32,
    screen_h: f32,
    atlas_key: u64,
    progress01: f32,
) {
    let th: kit_vanilla.VanillaTheme = kit_vanilla.VanillaTheme.light()
    let win: layout.Rect = layout.center_in(
        layout.rect(0.0f32, 0.0f32, screen_w, screen_h),
        176.0f32,
        166.0f32,
    )
    kit_vanilla.container_panel(
        mut ctx, th, "crusher", "Crusher",
        marrow.rect(win.x, win.y, win.w, win.h),
    )

    tree.clear()
    tree.set_snap_pixels(true)
    let row_st: layout.Style = layout.style_row()
    row_st.width = layout.len_px(162.0f32)
    row_st.height = layout.len_px(26.0f32)
    row_st.gap = 6.0f32

    let slot_st: layout.Style = layout.style_default()
    slot_st.width = layout.len_px(18.0f32)
    slot_st.height = layout.len_px(18.0f32)

    let root: u32 = tree.add_node(row_st)
    let in_n: u32 = tree.add_node(slot_st)
    tree.add_child(root, in_n)
    tree.compute(root, 162.0f32, 26.0f32)

    let r_in: layout.Rect = tree.rect_of(in_n)
    let _: ui.SlotEvent = kit_vanilla.mc_slot(
        mut ctx, th, "in_slot", 0u64, 0i64, 1.0f32, 0.0f32,
        marrow.rect(win.x + 7.0f32 + r_in.x, win.y + 34.0f32 + r_in.y, 18.0f32, 18.0f32),
    )
    kit_vanilla.mc_progress_arrow(mut ctx, "prog", progress01, win.x + 76.0f32, win.y + 35.0f32)

    // Blit an imported sprite sub-rectangle directly inside the same instanced pass.
    let _: bool = ui.draw_sprite_subrect(
        mut ctx, atlas_key, 0.0f32, 0.0f32, 16.0f32, 16.0f32,
        marrow.rect(win.x + 150.0f32, win.y + 8.0f32, 16.0f32, 16.0f32),
        0xFFFFFFFFu32,
    )
}`,
        },
      },
      { type: "h2", id: "mui-sync", text: "3. Typed sync instead of string keys" },
      {
        type: "p",
        text: "ModularUI2 sends two strings (`panel` and `key`) inside `PacketSyncHandler` on every update. `net.SyncSchema` and `net.SyncState` (`packages/game/net/ui_sync.blood`, up to `256` fields with a 256-bit dirty mask) pair an `xxh64` `schema_hash` with `screen_id` and monotonic `screen_rev`. Default `add_*` helpers enforce `SyncAccess.ServerOnly`; use `add_*_with(..., SyncAccess.ClientWritable)` for fields a client may modify (after `net.ScreenTable` validates `can_interact` and revision). Distinct 2-byte handles (`SyncBool`, `SyncI64`, `SyncF32`, `SyncStr`, `SyncStack`) prevent mixing field types at compile time.",
      },
      {
        kind: "code-compare",
        left: {
          label: "ModularUI2",
          filename: "Java",
          lang: "java",
          code: `// String-keyed sync handlers; typos drop silently at runtime.
syncManager.syncValue("progress", new FloatSyncValue(
    () -> tile.progress,
    v -> tile.progress = v
));
syncManager.syncValue("redstone", new IntSyncValue(
    () -> tile.redstoneMode,
    v -> tile.redstoneMode = v
));
syncManager.syncValue("filter", new PhantomItemSlotSH(filterInv, 0));`,
        },
        right: {
          label: "Marrow",
          filename: "packages/game/net/ui_sync.blood",
          lang: "blood",
          code: `namespace my_mod

/// Monomorphic 2-byte handles shared by client UI and server handler.
@derive(Copy, Eq)
pub struct CrusherKeys {
    pub active: net.SyncBool
    pub progress: net.SyncF32
    pub redstone: net.SyncI64
    pub label: net.SyncStr
    pub input_slot: net.SyncStack
}

/// Builds the schema once on both sides; default access is SyncAccess.ServerOnly.
pub fn build_crusher_schema() -> (net.SyncSchema, CrusherKeys) fails { net.SyncErr } {
    let s: net.SyncSchema = net.SyncSchema.new()
    let keys: CrusherKeys = CrusherKeys {
        active: net.SyncSchema.add_bool(mut s, "active")?
        progress: net.SyncSchema.add_f32(mut s, "progress")?
        redstone: net.SyncSchema.add_i64_with(mut s, "redstone", net.SyncAccess.ClientWritable)?
        label: net.SyncSchema.add_str(mut s, "label")?
        input_slot: net.SyncSchema.add_stack_with(mut s, "input_slot", net.SyncAccess.ClientWritable)?
    }
    (s, keys)
}

/// Allocates per-screen sync state (encode deltas with net.encode_s2c_delta).
pub fn open_crusher_state(schema: net.SyncSchema, screen_id: u32) -> net.SyncState {
    net.SyncState.new(schema, screen_id, 1u32)
}`,
        },
      },
      { type: "h2", id: "mui-theme", text: "4. Theme overrides and live inspection" },
      {
        type: "p",
        text: "`theme.resolve_theme` picks `Light`, `Dark`, or `HighContrast` across `Vanilla` and `Studio` kits, and `theme.decode_theme_bcfg` overrides individual `ThemeTokens`. For JSON skinning, `theme.ThemeRegistry` (`packages/engine/theme/json.blood`) parses `parent`, `tokens`, `widgets`, `sprites`, and per-screen `screens` maps via `register_json` and `resolve_screen`. For live debugging, pair `ui.emit_debug_bounds_overlay` with the `GET /tree` JSON endpoint.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "In ModularUI2 you wrote",
            lang: "text",
            code: `// assets/mypack/themes.json
{
  "vanilla_dark": "mypack:vanilla_dark",
  "screens": {
    "mymod:crusher": "mypack:vanilla_dark"
  }
}
// Reload in chat: /reloadThemes
// Debug overlay: Ctrl+Shift+Alt+C`,
          },
          {
            label: "In Marrow (ThemeRegistry JSON)",
            lang: "json",
            code: `{
  "parent": "marrow:vanilla_dark",
  "tokens": {
    "surface_bg": "#2B2420FF",
    "bevel_light": "#6E5242FF",
    "bevel_dark": "#191412FF",
    "accent": "#C86D3BFF"
  },
  "widgets": {
    "slot": { "idle_tint": "#D8C8BEFF", "hover_tint": "#FFE0C860" }
  }
}`,
          },
          {
            label: "Inspect tree today (CLI)",
            lang: "shell",
            code: `marrow drive tree --game-dir ./run
marrow drive act --game-dir ./run '{"type":"click","id":"in_slot"}'`,
          },
        ],
      },
      { type: "h2", id: "mui-why", text: "5. What changes in practice" },
      {
        type: "list",
        items: [
          "**One instanced draw call:** Every 9-slice panel, glyph, item icon, tiled fluid, and tooltip packs into `40 B` `UiInstance` records sorted across `5` Z-layers. `uClips[32]` replaces `GL_STENCIL_BUFFER_BIT` clears.",
          "**Zero CRTP or GC churn:** No `IWidget` -> `AbstractWidget` -> `Widget<W extends Widget<W>>` chain, no unchecked `getThis()` casts, and no `ArrayList` or `PacketBuffer` allocation per frame or update.",
          "**Zero Mixins or ASM:** Marrow attaches directly on vanilla `1.21.1` and `26.1.2`, and `1.7.10` is wired into unified `host-core` with standalone live capture verified (`10/10` cold-start `200 OK`, `fboEnable:true`, zero Forge; full mod parity continues expanding). The same Blood UI code runs across every version.",
          "**Native Minecraft look:** Keep `GL_NEAREST` pixel snapping, stepped 9-slice bevels, recessed inset wells, and hard `1px` drop shadows. Reserve rounded web cards for `marrowmc.com`, not inside the game.",
          "**Built-in automation:** `UiNode` emission powers `GET /tree`, `POST /act`, `marrow drive`, `marrow mcp`, and fast `< 10 ms` in-memory `SimHostV2` tests via `marrow test`.",
        ],
      },
      { type: "h2", id: "mui-steps", text: "6. Migration steps" },
      {
        type: "steps",
        steps: [
          {
            title: "Move layout math into a reused LayoutTree",
            text: "Replace nested `Flow.row()` / `Flow.column()` objects with one `layout.LayoutTree` stored in your screen state. Call `tree.clear()` and `tree.set_snap_pixels(true)` once per frame.",
          },
          {
            title: "Swap GuiTextures and slots for kit_vanilla",
            text: "Draw frames with `kit_vanilla.container_panel`, slots with `mc_slot`, player inventory with `mc_player_inventory`, and imported mod sheet slices with `ui.draw_sprite_subrect`.",
          },
          {
            title: "Replace string sync keys with binary deltas",
            text: "Define typed fields with `net.SyncSchema` and `net.SyncState` (default `SyncAccess.ServerOnly`, opting into `SyncAccess.ClientWritable` per field), encode deltas with `net.encode_s2c_delta`, and validate client clicks with `net.ScreenTable` (`bump_revision` + `validate_click`).",
          },
          {
            title: "Verify with SimHostV2 and marrow drive",
            text: "Assert `UiNode` IDs and bounds in `marrow test`, then capture a real frame headlessly with `marrow drive shot` instead of squinting at debug overlays.",
          },
        ],
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 2. Coming from GeckoLib
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-geckolib",
    group: COMING_FROM_GROUP,
    title: "Coming from GeckoLib",
    short: "Coming from GeckoLib",
    readTime: "5 min",
    summary:
      "Replace GeoEntity, GeoModel, AnimationController, and per-bone matrix stacks with Marrow's anim package (256 x 48 B BonePaletteUbo) and single-pass instanced gpu.MeshRenderer.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from).",
      },
      {
        type: "p",
        text: "GeckoLib binds Java marker interfaces (`GeoEntity`, `GeoBlockEntity`) to reflection-backed controllers and pushes matrix stacks per `GeoBone` every frame. Marrow keeps your **Bedrock `1.8.0` `*.animation.json` files and Molang curves**, evaluates them into a flat `anim.Pose`, solves `48 B` `anim.Mat3x4` bones, and draws every skinned instance in **one GPU pass** with **zero JVM GC allocation**.",
      },
      { type: "h2", id: "gecko-map", text: "1. Concept and API map" },
      {
        type: "table",
        headers: ["In GeckoLib", "In Marrow", "Key difference"],
        rows: [
          [
            "GeoEntity / GeoBlockEntity",
            "`anim.Skeleton` + `anim.AnimPlayer` + `anim.Pose`",
            "Plain Blood structs on your state. No `AnimatableInstanceCache` or `registerControllers` hook.",
          ],
          [
            "GeoModel (*.geo.json)",
            "Packed `32 B` `gpu.MeshVertex` + `gpu.MeshRenderer.upload_mesh` (or `marrow.GpuV2.mesh_upload_v32` / `mesh_unregister`)",
            "Oct-encoded normals/tangents (`[i16; 4]`), normalized UVs (`[u16; 2]`), `4` bone joints (`[u8; 4]`), and `4` weights (`[u8; 4]`).",
          ],
          [
            "*.animation.json",
            "`anim.parse_bedrock_animations(json)`",
            "Reads Bedrock `1.8.0` JSON directly into `Vec<anim.AnimClip>` (rotations in degrees, Catmull-Rom or linear).",
          ],
          [
            "Molang expressions",
            "`expr.Program` + `expr.VarBinding` + `expr.eval`",
            "Compiled once into bounded bytecode (`DEFAULT_MAX_STEPS`), never re-parsed per frame.",
          ],
          [
            "AnimationController",
            "`anim.AnimPlayer` (`new`, `play`, `advance`, `blend_alpha`)",
            "Integer clip index plus linear `crossfade_s` duration. No controller map allocation.",
          ],
          [
            "RawAnimation.begin().thenLoop() / PlayState",
            "`anim.AnimClip` + `anim.LoopMode` + `AnimPlayer.play`",
            "Explicit state machine in Blood: call `AnimPlayer.play(mut p, clip_id, 0.2f32)` when state changes.",
          ],
          [
            "GeoBone transforms",
            "`anim.Pose`, `anim.quat_from_euler_zyx`, `anim.quat_slerp`, `anim.blend_poses`",
            "Quaternion interpolation and pose blending write into caller-owned scratch buffers (`0` heap allocs).",
          ],
          [
            "GeoRenderer matrix stack",
            "`BonePaletteUbo` (`256 x 48 B` = `12,288 B`, slot `6`) + `gpu.MeshRenderer.flush`",
            "Single-pass instanced draw call using `64 B` `gpu.MeshInstance` records and an `8x1` palette or atlas texture.",
          ],
        ],
      },
      { type: "h2", id: "gecko-vertex", text: "2. Compact GPU layout" },
      {
        type: "p",
        text: "Every skinned vertex is exactly `32` bytes (`gpu.MESH_VERTEX_BYTES`), every instance fits in one `64`-byte cache line (`gpu.MESH_INSTANCE_BYTES`), and every bone matrix is a `48`-byte affine `3x4` (`3 x vec4`, implicit fourth row `[0, 0, 0, 1]`). `BonePaletteUbo` holds `256` bones (`12,288 B`) at uniform binding slot `6` (`gpu.BONE_PALETTE_UBO_SLOT`), and each `MeshInstance.meta[0]` stores its `bone_base` offset.",
      },
      { type: "h2", id: "gecko-ctrl", text: "3. Animation playback and bone blending" },
      {
        type: "p",
        text: "Instead of returning `PlayState.CONTINUE` from a callback registered on `AnimatableManager`, advance `anim.AnimPlayer` in your tick or render hook, sample into pre-allocated `Pose` buffers, blend layers with `anim.blend_poses` or `anim.quat_slerp`, and solve the world palette.",
      },
      {
        kind: "code-compare",
        left: {
          label: "GeckoLib",
          filename: "Java",
          lang: "java",
          code: `private static final RawAnimation IDLE =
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
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace my_mod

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
}`,
        },
      },
      { type: "h2", id: "gecko-draw", text: "4. Uploading bones and instanced drawing" },
      {
        type: "p",
        text: "Pack each solved `anim.Mat3x4` with `anim.mat3x4_write_le`, upload the palette once with `gpu.MeshRenderer.upload_bones`, queue one or many `gpu.MeshInstance` structs with `gpu.MESH_FLAG_SKINNED`, and flush once against your `8x1` palette or atlas texture. Marrow saves and restores vanilla GL state around the flush.",
      },
      {
        kind: "code-compare",
        left: {
          label: "GeckoLib",
          filename: "Java",
          lang: "java",
          code: `public class RelicRenderer extends GeoEntityRenderer<RelicEntity> {
    public RelicRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new RelicModel());
    }
}
// Every entity runs a separate recursive GeoBone pass and matrix push/pop.`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace my_mod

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
) needs { sys.SysC } {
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
}`,
        },
      },
      { type: "h2", id: "gecko-steps", text: "5. Migration steps" },
      {
        type: "steps",
        steps: [
          {
            title: "Keep your Bedrock 1.8.0 animation JSON",
            text: "Load `*.animation.json` directly with `anim.parse_bedrock_animations`. Compile any dynamic Molang bone curves once with `expr`.",
          },
          {
            title: "Bake geometry into 32 B MeshVertex buffers",
            text: "Store positions, oct-encoded normals, UVs, and up to 4 bone joints/weights per vertex. Upload once at init with `gpu.MeshRenderer.upload_mesh` (or pair with a compact `8x1` palette texture like `examples/ember/demo_scenes.blood`).",
          },
          {
            title: "Pre-allocate Pose, scratch, and Mat3x4 buffers",
            text: "Keep `pose`, `scratch`, and the `Mat3x4` output slice alive across frames. Guard your solver wrapper with `@budget(max_heap_allocs: 0)` in `marrow test`.",
          },
          {
            title: "Batch multiple instances per BonePaletteUbo",
            text: "Assign distinct `bone_base` offsets in `MeshInstance.meta[0]` when many mobs share one mesh, up to `256` bones per `12,288 B` palette upload.",
          },
        ],
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 3. Coming from JEI
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-jei",
    group: COMING_FROM_GROUP,
    title: "Coming from JEI",
    short: "Coming from JEI",
    readTime: "6 min",
    summary:
      "Map IModPlugin, recipe categories, catalysts, transfer handlers, and GUI exclusion areas to Marrow's craft.RecipeIndex, layout.ExclusionSet, atomic server-authoritative transfer, and JEIP01 bookmarks.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from).",
      },
      {
        type: "p",
        text: "In Java modding, JEI scans your classpath for `@JeiPlugin`, registers mutable category classes, and delegates `[+]` grid filling to per-mod `IRecipeTransferHandler` callbacks. In Marrow, [MarrowMC/jei](https://github.com/MarrowMC/jei) (an unofficial clean-room port inspired by `mezz/JustEnoughItems`, MIT) reads flat CSR data from `craft.RecipeIndex` and `jei.JeiCatalog`, avoids your screen via `layout.ExclusionSet`, and executes `[+]` transfers atomically on the server.",
      },
      { type: "h2", id: "jei-map", text: "1. Concept and API map" },
      {
        type: "table",
        headers: ["In JEI", "In Marrow", "Key difference"],
        rows: [
          [
            "IModPlugin (@JeiPlugin)",
            "`jei.JeiCatalog` + `craft.RecipeIndex` registration",
            "No classpath annotation scanning or reflection. Populate and call `build()` once.",
          ],
          [
            "IRecipeCategory<T>",
            "`craft.RecipeKind` + `machine_type: u32`",
            "Covers `Shaped`, `Shapeless`, `Smelting`, `Processing`, `Smithing`, `Brewing`, and `Custom`.",
          ],
          [
            "IRecipeLayoutBuilder",
            "`craft.Ingredient` + `craft.Output`",
            "Supports `.item`, `.tag`, `.catalyst`, `.tag_catalyst`, `.guaranteed`, and `.chance(key, count, chance_bps)`.",
          ],
          [
            "IRecipeRegistration",
            "`craft.RecipeIndex.add_recipe` / `add_simple` + `build()`",
            "Compiles flat CSR postings for `R` (`recipes_producing`) and `U` (`recipes_using`) lookups.",
          ],
          [
            "IRecipeCatalystRegistration",
            "`craft.Ingredient.catalyst` / `tag_catalyst` + `recipes_for_machine`",
            "Catalysts are non-consumed inputs indexed right alongside the recipe graph.",
          ],
          [
            "IRecipeTransferHandler",
            "`net.JeiTransferC2sV2` / `net.JeiTransferResultS2c` (`\"marrow:recipe_transfer\"`)",
            "Client sends a fixed `30 B` `net.JeiTransferC2sV2` (`PKT_JEI_TRANSFER_V2_C2S`) carrying player, `screen_id`, `screen_rev`, `recipe_id`, `category_hash`, `mode`, and `allow_partial_ghost`. Server validates reach and revision atomically and replies with a `48 B` `net.JeiTransferResultS2c` (`missing_mask`, `ghost_mask`, and `JeiTransferStatus`).",
          ],
          [
            "IGuiContainerHandler (exclusion areas)",
            "`marrow.UiV2.r#region(id, r, true)` + `layout.ExclusionSet`",
            "Zero-alloc fixed set of `64` rects. `layout.carve_right_panel` and `carve_left_panel` resize JEI around your open screen.",
          ],
          [
            "IIngredientFilter / search",
            "`text.TrigramIndex` + `jei.ExtQuery.parse` + `jei.ExtRegex`",
            "Case-insensitive 24-bit trigram index plus `@mod`, `#tag`, `$tooltip`, `^color`, `|`, `-`, quotes, and non-backtracking Thompson NFA `r/.../` regex (capped at `256` states, zero ReDoS).",
          ],
          [
            "jei-bookmarks.ini",
            "`jei.JeiProfile` (`JEIP01` binary bundle)",
            "Packs named collapsible bookmark groups (`JEIBMK02`), hidden subsets (`JEICFG01`), and inventory saves (`JEISAV01`) up to `4 MiB`, authenticated via `save.encode_blob`.",
          ],
        ],
      },
      { type: "h2", id: "jei-recipes", text: "2. Registering recipes and catalysts" },
      {
        type: "p",
        text: "Insert items, tags, catalysts, and outputs into `craft.RecipeIndex` (storing each definition as `craft.RecipeDef`), then call `build()`. The same index drives JEI's `R` (recipes) and `U` (uses) hotkeys and `craft.AutocraftSolver`.",
      },
      {
        kind: "code-compare",
        left: {
          label: "JEI",
          filename: "Java",
          lang: "java",
          code: `@JeiPlugin
public class MyJeiPlugin implements IModPlugin {
    @Override
    public void registerCategories(IRecipeCategoryRegistration reg) {
        reg.addRecipeCategories(new CrusherCategory(reg.getJeiHelpers().getGuiHelper()));
    }
    @Override
    public void registerRecipes(IRecipeRegistration reg) {
        reg.addRecipes(CRUSHER_TYPE, List.of(oreToDustRecipe));
    }
    @Override
    public void registerRecipeCatalysts(IRecipeCatalystRegistration reg) {
        reg.addRecipeCatalyst(new ItemStack(CRUSHER_BLOCK), CRUSHER_TYPE);
    }
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace my_mod

pub const MACHINE_CRUSHER: u32 = 1u32
pub const RECIPE_CRUSH_ORE: u32 = 100u32

/// Populates and freezes the CSR recipe index shared by JEI and autocrafting.
pub fn build_recipes(ore: u64, blade: u64, dust: u64) -> craft.RecipeIndex {
    let idx: craft.RecipeIndex = craft.RecipeIndex.new()

    // Non-consumed catalyst alongside the ore input.
    let ins: [craft.Ingredient; 2] = [
        craft.Ingredient.item(ore, 1i64),
        craft.Ingredient.catalyst(blade, 1i64),
    ]
    let outs: [craft.Output; 1] = [
        craft.Output.guaranteed(dust, 2i64),
    ]
    let _: u32 = craft.RecipeIndex.add_recipe(
        mut idx,
        RECIPE_CRUSH_ORE,
        craft.RecipeKind.Processing,
        MACHINE_CRUSHER,
        100u32,
        400i64,
        0i16,
        ins,
        outs,
        "Crushed Ore Dust",
    )
    idx.build()
    idx
}`,
        },
      },
      { type: "h2", id: "jei-exclusions", text: "3. GUI exclusion areas" },
      {
        type: "p",
        text: "Call `marrow.UiV2.r#region(id, r, true)` for any screen or side tab you want JEI to avoid (`r#region` uses a raw identifier because `region` is a keyword in Blood). `kit_vanilla.container_panel` calls `ui.register_exclusion` for you automatically.",
      },
      {
        kind: "code-compare",
        left: {
          label: "JEI",
          filename: "Java",
          lang: "java",
          code: `reg.addGuiContainerHandler(CrusherScreen.class, new IGuiContainerHandler<>() {
    @Override
    public List<Rect2i> getGuiExtraAreas(CrusherScreen screen) {
        return List.of(new Rect2i(screen.left + 176, screen.top + 8, 28, 84));
    }
});`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace my_mod

/// Registers a side-tab strip so JEI carves its ingredient list around it.
pub fn mark_side_tabs(left: f32, top: f32) needs { marrow.UiV2 } {
    let tab_strip: marrow.Rect = marrow.rect(left + 176.0f32, top + 8.0f32, 28.0f32, 84.0f32)
    marrow.UiV2.r#region("crusher.side_tabs", tab_strip, true)
}`,
        },
      },
      { type: "h2", id: "jei-transfer", text: "4. Atomic recipe transfer and JEIP01 search/bookmarks" },
      {
        type: "p",
        text: "Never trust client-computed slot move lists. On `[+]` click, the client sends a fixed `30 B` `net.JeiTransferC2sV2` (`net.PKT_JEI_TRANSFER_V2_C2S`) on `\"marrow:recipe_transfer\"` (`jei.RECIPE_TRANSFER_CHANNEL`). The server validates player reach, `screen_id`, and monotonic `screen_rev` (using `jei.plan_and_apply_recipe_transfer` for inventory and optional linked `StorageLedger` moves), leaves the grid untouched on failure, bumps `screen_rev` on `net.JeiTransferStatus.Ok` so replays return `StaleRevision`, and replies with a fixed `48 B` `net.JeiTransferResultS2c` (`net.PKT_JEI_TRANSFER_RESULT_S2C`) carrying `missing_mask` and `ghost_mask` bitfields.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "In JEI you wrote",
            lang: "java",
            code: `@Override
public IRecipeTransferError transferRecipe(
    CrusherMenu menu, Recipe r, IRecipeSlotsView slots,
    Player player, boolean maxTransfer, boolean doTransfer
) {
    // Manually scan player slots, validate counts, send custom packet.
    return null;
}`,
          },
          {
            label: "In Marrow you write",
            lang: "blood",
            code: `namespace my_mod

/// Validates a canonical 30-byte net.JeiTransferC2sV2 packet on "marrow:recipe_transfer"
/// and encodes the 48-byte net.JeiTransferResultS2c reply for the sender.
pub fn on_transfer_req(
    raw: [u8],
    expected_screen: u32,
    mut screen_rev: u32,
    can_reach: bool,
) -> Option<Vec<u8>> {
    let .Some(req) = jei.decode_jei_transfer_v2_packet(raw) else {
        return .None
    }
    let status: net.JeiTransferStatus = if !can_reach {
        .OutOfReach
    } else if req.screen_id != expected_screen {
        .InvalidTarget
    } else if req.screen_rev != screen_rev {
        .StaleRevision
    } else {
        screen_rev += 1u32
        .Ok
    }
    let reply: net.JeiTransferResultS2c = net.JeiTransferResultS2c {
        player_entity_id: req.player_entity_id
        screen_id: req.screen_id
        screen_rev: screen_rev
        recipe_id: req.recipe_id
        status: status
        mode: req.mode
        changed: status == .Ok
        craft_count: if status == .Ok { 1u32 } else { 0u32 }
        dirty_count: 0u32
        missing_mask: 0u64
        ghost_mask: 0u64
        missing_count: 0u8
    }
    .Some(jei.encode_jei_transfer_result_packet(reply))
}`,
          },
          {
            label: "Search & JEIP01 bookmarks",
            lang: "blood",
            code: `namespace my_mod

/// Parses an extended query with a linear-time Thompson NFA regex,
/// and encodes bookmarks into the authenticated JEIP01 profile bundle.
pub fn search_and_save_profile(
    cat: jei.JeiCatalog,
    colors: [str],
    mut hits: Vec<u32>,
    item_key: u64,
) -> Vec<u8> {
    // r/.../ compiles to a bounded Thompson NFA (max 256 states, zero ReDoS).
    let q: jei.ExtQuery = jei.ExtQuery.parse("@ember #ingots r/dust|ingot/")
    q.filter_catalog(cat, colors, mut hits)

    let profile: jei.JeiProfile = jei.JeiProfile.new()
    let _: bool = profile.bookmarks.add_entry(
        0u32,
        jei.BookmarkEntry.item(item_key, 1i64),
    )
    profile.encode()
}`,
          },
        ],
      },
      { type: "h2", id: "jei-steps", text: "5. Migration steps" },
      {
        type: "steps",
        steps: [
          {
            title: "Drop @JeiPlugin and populate RecipeIndex",
            text: "Add recipes with `craft.RecipeIndex.add_recipe` or `add_simple` and register items with `jei.JeiCatalog.add`. Call `build()` once on both client and server.",
          },
          {
            title: "Tag custom UI panels with r#region",
            text: "Pass `exclude_hud: true` to `marrow.UiV2.r#region` for extra side bars or popups. `kit_vanilla.container_panel` already registers itself.",
          },
          {
            title: "Handle marrow:recipe_transfer with JeiTransferC2sV2",
            text: "Receive canonical `net.JeiTransferC2sV2` packets on `\"marrow:recipe_transfer\"` (`jei.RECIPE_TRANSFER_CHANNEL`), apply moves with `jei.plan_and_apply_recipe_transfer`, and send back `net.JeiTransferResultS2c` (with `missing_mask` and `ghost_mask`) instead of writing bespoke slot-shuffling packets.",
          },
          {
            title: "Persist JEIP01 profiles through save",
            text: "Encode and decode user bookmarks, hidden subsets, and inventory saves with `jei.JeiProfile.encode` and `jei.decode_jei_profile`.",
          },
        ],
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 4. Coming from Sodium & Iris
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-sodium-iris",
    group: COMING_FROM_GROUP,
    title: "Coming from Sodium & Iris",
    short: "Coming from Sodium & Iris",
    readTime: "6 min",
    summary:
      "Where the Sodium, ImmediatelyFast, FerriteCore, ModernFix, Lithium, and Iris stack maps to: Vessel for performance (its own repository, not bundled with Marrow) and Bloodstream for shaders (30 built-in native grading presets plus a clean-room OptiFine/Iris .zip GLSL compiler in active build).",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from).",
      },
      {
        type: "p",
        text: "A typical Java performance setup chains six to ten separate Mixin mods across mismatched licenses, plus Iris compiling a fresh `.vsh`/`.fsh` shader pipeline every time you swap packs. Marrow splits that job cleanly into **Vessel** (performance mods, in [their own repository](https://github.com/MarrowMC/vessel)) and **Bloodstream** (`Off` plus `30` built-in native grading presets driven by a single `#version 330 core` pass graph, paired with the `packages/core/glsl` compiler for external packs summarized below).",
      },
      {
        type: "callout",
        tone: "status",
        title: "Honest current status",
        text: "**Vessel** is being rebuilt in [its own repository](https://github.com/MarrowMC/vessel) and is not a finished replacement yet; its page has the current state. **Bloodstream** renders `30` built-in LDR grading presets live today (plus `Off`). For external OptiFine/Iris shaderpacks, `packages/core/glsl` verifies `1,200/1,200` pass pairs (`2,400/2,400` stages, `0` failed at GLSL `330`/`410` Core) across 5 packs and 3 dimensions (including `BSL`, `Complementary Reimagined`, `MakeUp-UltraFast`, and `Bliss`) via `glslangValidator`; `v10` live runs (`4109d78`) on unmodified vanilla `1.21.1` exited `0` (`4/4`) with `0` GL/GLSL errors and `0` traps (`MakeUp-UltraFast` upper sky dome `26.37% -> 5.68%` black, `BSL` frame-1 `smooth_eye_sky` toggle MAE `30.50 -> 4.06`, and `Bliss` cold-start `6.84% -> 0.16%` fixed); follow-ups for `MakeUp -> Bliss` whiteout, `Complementary Reimagined` flat gray terrain and `v10` water-surface regression, `MakeUp` vertical dark faces, and `BSL` lower-horizon band stay active for `v11` (pre-water deferred + `depthtex1` copy `057bfc8`/`6a56c03`, shadow-space `Matrix4f` reuse `0ffc181`, and `oldLighting` flags `1f9aa007`/`cfc5057a` have since landed). Earlier Bloodstream `1.21.1` FPS numbers ran inside a legacy NeoForge harness alongside Sodium, ImmediatelyFast, FerriteCore, and ModernFix (`blood_bench`, render distance `12`), not standalone Marrow.",
      },
      { type: "h2", id: "si-map", text: "1. Performance stack to Vessel" },
      {
        type: "p",
        text: "Marrow bundles no performance mods. They live in [MarrowMC/vessel](https://github.com/MarrowMC/vessel), a normal mods folder: build one with `marrow fuse --compile <vessel>/mods/<mod> --sdk <marrow> -o perf.clot`.",
      },
      { type: "h2", id: "si-iris", text: "2. Iris shaderpacks to Bloodstream" },
      {
        type: "p",
        text: "**Bloodstream** ([MarrowMC/bloodstream](https://github.com/MarrowMC/bloodstream)) ships **`30` built-in native grading presets** (plus `0 = Off`, `31` entries total) over a **single `#version 330 core` pass graph**. Uniform block bindings and sampler units are set explicitly from Blood so the same shaders run on **macOS OpenGL 4.1 Core** as well as Windows and Linux OpenGL 4.6. External OptiFine/Iris `.zip` packs compile through the separate `packages/core/glsl` pipeline; see **Honest current status** above for current validation and live-wiring counts.",
      },
      {
        type: "table",
        headers: ["Axis", "Iris (.vsh/.fsh packs)", "Bloodstream"],
        rows: [
          [
            "Switching packs",
            "Reloads and recompiles GLSL programs (`1.1 s` to `5.8 s` measured on M4 Air; `2.96 s` mean across 15 working packs).",
            "Updates one `1,792 B` `std140` `BloodUbo` (`0.002 ms` mean swap, zero recompilation), with hover-dwell preview in the `B` drawer.",
          ],
          [
            "Apple Silicon OpenGL 4.1",
            "`15/30` ran on M4 Air (`2560x1664`, `10` failed, `5` native SIGSEGV crashes).",
            "`30/30` ran on M4 Air (`2560x1664`, NeoForge `1.21.1` harness) with zero crashes. Paired 15-pack mean: `62.52` vs. `33.34` FPS (`1.88x`), faster on `14/15` (Iris was faster on `Mellow`, `77.6` vs. `59.9` FPS).",
          ],
          [
            "Disk footprint",
            "`74.2 MiB` for top-30 shaderpack ZIPs; `10.53 MiB` (Fabric + API + Iris + Sodium) or `18.27 MiB` (NeoForge + Iris + Sodium).",
            "`58.7 KiB` for the Bloodstream 30-preset parameter bundle (parameter structs rather than 30 standalone GLSL shaderpack ZIPs). Measured runtime libraries: `3.70 MiB` Win x64 `marrow.dll` (`3,875,840 B`), `3.59 MiB` macOS ARM64 `libmarrow.dylib` (`3,760,704 B`, `blood 0.0.13`, `d006aaf`); `pack_clot` pending.",
          ],
          [
            "Custom external shaderpacks",
            "Loads arbitrary OptiFine/Iris `.zip` packs with custom `.fsh`/`.vsh` programs.",
            "Built-in LDR presets render live. External `.zip` packs compile via `packages/core/glsl` (`v10` live `4/4` exit `0` on vanilla `1.21.1`, `4109d78`, `0` GL/GLSL errors; `v11` follow-ups active). See **Honest current status** above for full validation counts.",
          ],
        ],
      },
      { type: "h2", id: "si-shader", text: "3. GLSL rules for Bloodstream" },
      {
        type: "p",
        text: "Bloodstream stays strictly inside `#version 330 core` so macOS OpenGL 4.1 Core never rejects a shader. Avoid OpenGL 4.2-only `layout(binding = ...)` qualifiers in GLSL; `gpu` binds UBOs and samplers explicitly from Blood.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Iris",
          filename: "composite.fsh",
          lang: "glsl",
          code: `// composite.fsh (Iris / OptiFine)
#version 450 compatibility
uniform sampler2D colortex0;
uniform sampler2D depthtex0;
layout(binding = 0) uniform MyParams { float exposure; };`,
        },
        right: {
          label: "Bloodstream",
          filename: "GLSL 330 core",
          lang: "glsl",
          code: `// Bloodstream fullscreen shader (GL 3.3 Core / macOS GL 4.1 safe)
#version 330 core
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uColor; // bound explicitly to unit 0 in Blood
uniform sampler2D uDepth; // bound explicitly to unit 1 in Blood
// BloodUbo (1,792 B std140) is bound via glUniformBlockBinding.`,
        },
      },
      { type: "h2", id: "si-steps", text: "4. Migration steps" },
      {
        type: "steps",
        steps: [
          {
            title: "Measure before you switch",
            text: "Fuse the performance mods you want into one `.clot` and compare it with vanilla: `marrow bench-ab --clot perf.clot`.",
          },
          {
            title: "Press B to pick a Bloodstream preset",
            text: "Hover any of the `31` presets (`Off` plus `30` looks) for `120 ms` to preview a live sweep transition over the unblurred world, then tune sliders in the `Knobs` and `FX` tabs.",
          },
          {
            title: "Keep third-party shader expectations clear",
            text: "Built-in Bloodstream LDR grading presets (`Off` plus `30`) render live today. For external OptiFine/Iris `.zip` packs, `v10` (`4109d78`) exited `0` (`4/4`) on vanilla `1.21.1` with `0` GL/GLSL errors, and follow-ups for the remaining visual defects remain active for `v11` (see **Honest current status** above for verified counts).",
          },
        ],
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 5. Coming from Cloth Config
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-cloth-config",
    group: COMING_FROM_GROUP,
    title: "Coming from Cloth Config",
    short: "Coming from Cloth Config",
    readTime: "5 min",
    summary:
      "Replace AutoConfig, ModConfigSpec, and ConfigBuilder with Marrow's UTF-8 BOM-safe bcfg parser, typed content.CfgSchema, BCFS server sync packets, POST /config live updates, and native UI kits.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from).",
      },
      {
        type: "p",
        text: "Cloth Config splits settings across Java annotations (`@Config`), reflection (`AutoConfig`), TOML or JSON5 parsers, a manual `ModMenuApi` entrypoint, and a separate server-sync packet. Marrow gives you one flat `key = value` format (`bcfg`), one typed schema (`content.CfgSchema`), built-in `BCFS` sync packets, and live updates through `POST /config` and `marrow dev`.",
      },
      { type: "h2", id: "cfg-map", text: "1. Concept and API map" },
      {
        type: "table",
        headers: ["In Cloth Config / Forge", "In Marrow", "Key difference"],
        rows: [
          [
            "@Config / AutoConfig",
            "`content.CfgSchema` + `CfgField` + `CfgStore`",
            "Explicit declaration order with `Bool`, `Int`, `Float`, `Str`, and `Enum` bounds. Zero reflection.",
          ],
          [
            "ModConfigSpec (TOML / JSON5)",
            "`bcfg.BcfgDoc`, `bcfg.parse`, `bcfg.parse_strict`, `bcfg.parse_bytes`, `bcfg.encode`",
            "Tier-1 pure Blood (`caps: []`). UTF-8 BOM safe, LF/CRLF, `key = value`, optional `[section]` flattened to `section.key`, `#`/`//`/`;` comments. Zero panics on malformed lines.",
          ],
          [
            "Schema-backed file codec",
            "`content.encode_bcfg` / `content.decode_bcfg`",
            "Clamps numeric ranges and falls back cleanly to `def_str` on missing or invalid entries.",
          ],
          [
            "ModConfig.Type (CLIENT / COMMON / SERVER)",
            "`content.CfgScope` (`.Client`, `.Common`, `.Server`)",
            "Same three scopes, enforced directly by the sync codec.",
          ],
          [
            "Custom server sync packet",
            "`content.encode_sync_packet` / `content.decode_sync_packet` (`BCFS`)",
            "Magic `0x42434653` (`BCFS`). Serializes only `.Server` fields; the decoder refuses to overwrite `.Client`, `.Common`, or unknown keys.",
          ],
          [
            "ConfigBuilder / Mod Menu",
            "`kit_studio` (`drawer`, `checkbox`, `bevel_button`, `search_field`) or `kit_vanilla` + `marrow.UiV2`",
            "Pixel-native settings panels in the same UI stack as the rest of your mod. No extra Mod Menu shim.",
          ],
          [
            "Host runtime lookup",
            "`marrow.Save.cfg_get`, `marrow.Save.cfg_set` (SDK v2)",
            "Read and store string config values directly through `marrow.Save` without requesting `.Fs` (parse typed values via `content.CfgStore` or `bcfg`).",
          ],
          [
            "Live edit / reload",
            "`POST /config` + `marrow dev`",
            "`POST /config` queues up to `256` validated `{\"key\":\"...\",\"value\":\"...\"}` updates live (auth-protected). `marrow dev` watches `*.blood`, rebuilds, and hot-reloads via `/act`.",
          ],
        ],
      },
      { type: "h2", id: "cfg-schema", text: "2. Declaring a typed schema and scopes" },
      {
        type: "p",
        text: "Register each option with `content.CfgSchema.add`. Mark visual preferences `.Client` so a multiplayer server can never override a player's theme, and mark gameplay multipliers `.Server` so joining a server pushes them automatically.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Cloth Config",
          filename: "Java",
          lang: "java",
          code: `@Config(name = "ember")
public class EmberConfig implements ConfigData {
    @ConfigEntry.Gui.Tooltip
    public boolean showHud = true;

    @ConfigEntry.BoundedDiscrete(min = 1, max = 10)
    public int kilnSpeed = 2;

    @ConfigEntry.Gui.EnumHandler
    public HudTheme theme = HudTheme.STONE;
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Declares typed config fields with explicit bounds and sync scopes.
pub fn build_config_schema() -> content.CfgSchema {
    let s: content.CfgSchema = content.CfgSchema.new()
    s.add(content.CfgField {
        key: "client.show_hud",
        label: "Show HUD",
        comment: "Display the Ember status plate",
        scope: content.CfgScope.Client,
        kind: content.CfgKind.Bool,
        min_i: 0i64, max_i: 0i64,
        min_f: 0.0f64, max_f: 0.0f64,
        def_str: "true",
        choices: Vec.new<str>(),
    })
    s.add(content.CfgField {
        key: "server.kiln_speed",
        label: "Kiln Speed",
        comment: "Smelting multiplier (1..10)",
        scope: content.CfgScope.Server,
        kind: content.CfgKind.Int,
        min_i: 1i64, max_i: 10i64,
        min_f: 0.0f64, max_f: 0.0f64,
        def_str: "2",
        choices: Vec.new<str>(),
    })
    s
}`,
        },
      },
      { type: "h2", id: "cfg-bcfg", text: "3. Reading bcfg and sending BCFS sync packets" },
      {
        type: "p",
        text: "Use `bcfg.parse_bytes` (or `bcfg.parse` / `bcfg.parse_strict`) for raw UTF-8 BOM-safe `key = value` files and `bcfg.encode` to write them back. Use `content.encode_bcfg` / `content.decode_bcfg` when pairing with a `CfgSchema`, and `content.encode_sync_packet` to push `.Server` keys over the wire.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "In Cloth Config you wrote",
            lang: "java",
            code: `AutoConfig.register(EmberConfig.class, Toml4jConfigSerializer::new);
EmberConfig cfg = AutoConfig.getConfigHolder(EmberConfig.class).getConfig();
int speed = cfg.kilnSpeed;
// Plus a custom FriendlyByteBuf packet to sync kilnSpeed on login.`,
          },
          {
            label: "In Marrow you write",
            lang: "blood",
            code: `namespace ember

/// Round-trips raw BOM-safe bytes via bcfg, then syncs only .Server fields.
pub fn load_and_sync(
    schema: content.CfgSchema,
    raw_bytes: [u8],
) -> (str, Vec<u8>) {
    // Low-level bcfg parser strips any leading UTF-8 BOM safely.
    let doc: bcfg.BcfgDoc = bcfg.parse_bytes(raw_bytes)
    let normalized: str = bcfg.encode(doc)

    // Schema-aware decode clamps ints/floats and keeps defaults on bad lines.
    let server_store: content.CfgStore = content.CfgStore.from_schema(schema)
    let _: u32 = content.decode_bcfg(mut server_store, schema, normalized)

    // Emits a BCFS binary packet containing ONLY .Server fields.
    let pkt: Vec<u8> = content.encode_sync_packet(schema, server_store)
    let saved_text: str = content.encode_bcfg(schema, server_store)
    (saved_text, pkt)
}`,
          },
          {
            label: "Example ember.bcfg",
            lang: "toml",
            code: `# Display the Ember status plate
client.show_hud = true

# Smelting multiplier (1..10)
server.kiln_speed = 2`,
          },
        ],
      },
      { type: "h2", id: "cfg-ui", text: "4. Settings panel and live updates" },
      {
        type: "p",
        text: "Render settings inside a `kit_studio.drawer` (matching Bloodstream's dark inspector drawer) or a `kit_vanilla.container_panel` (classic Minecraft stone). During development or automated tests, push live key/value overrides with `POST /config` and keep `marrow dev` running for automatic hot reload on every `.blood` save.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "In Cloth Config you wrote",
            lang: "java",
            code: `ConfigBuilder builder = ConfigBuilder.create()
    .setTitle(Component.literal("Ember Config"));
ConfigCategory general = builder.getOrCreateCategory(Component.literal("General"));
ConfigEntryBuilder eb = builder.entryBuilder();
general.addEntry(eb.startBooleanToggle(Component.literal("Show HUD"), cfg.showHud)
    .setSaveConsumer(v -> cfg.showHud = v)
    .build());
Screen screen = builder.build();`,
          },
          {
            label: "In Marrow you write",
            lang: "blood",
            code: `namespace ember

/// Draws a docked dark settings drawer using kit_studio.
pub fn draw_settings_drawer(
    mut ctx: ui.UiContext,
    screen_w: f32,
    screen_h: f32,
    mut show_hud: bool,
) -> bool {
    let th: kit_studio.StudioTheme = kit_studio.StudioTheme.dark()
    let body: layout.Rect = kit_studio.drawer(
        mut ctx, th, "ember.cfg", "Ember Settings",
        screen_w, screen_h, 200.0f32, true, 24.0f32,
    )
    show_hud = kit_studio.checkbox(
        mut ctx, th, "cfg.show_hud", show_hud,
        body.x + 8.0f32, body.y + 8.0f32,
    )
    let save_r: layout.Rect = layout.rect(body.x + 8.0f32, body.y + 38.0f32, 84.0f32, 20.0f32)
    let saved: bool = kit_studio.bevel_button(mut ctx, th, "cfg.save", "Save", save_r)
    saved
}`,
          },
          {
            label: "Live update & dev loop",
            lang: "shell",
            code: `# Push a live config update to a running --agent instance (Bearer token required):
curl -X POST http://127.0.0.1:40104/config \\
  -H "Authorization: Bearer $MARROW_TOKEN" \\
  -H "Content-Type: application/json" \\
  -d '{"key":"server.kiln_speed","value":"6"}'

# Watch, rebuild, and hot-reload *.blood changes:
marrow dev ./examples/ember --game-dir ./run`,
          },
        ],
      },
      { type: "h2", id: "cfg-steps", text: "5. Migration steps" },
      {
        type: "steps",
        steps: [
          {
            title: "Convert @Config fields into CfgSchema",
            text: "List every option with its exact `CfgKind`, numeric bounds or enum `choices`, `def_str`, and `CfgScope` (`.Client`, `.Common`, or `.Server`).",
          },
          {
            title: "Switch TOML/JSON5 files to .bcfg",
            text: "Flat `key = value` (and `[section]` headers) parse cleanly with `bcfg.parse_bytes` and strip any Windows UTF-8 BOM without crashing on edits.",
          },
          {
            title: "Delete custom config sync packets",
            text: "Send `content.encode_sync_packet` on player join and call `content.decode_sync_packet` on the client. `.Client` keys stay protected automatically.",
          },
          {
            title: "Drive changes with POST /config in tests",
            text: "Test config updates live without restarting Minecraft, and remember the endpoint enforces token auth (`401`) and `Origin`/`Host` checks (`403`).",
          },
        ],
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 6. Coming from Registrate & datagen
  // -------------------------------------------------------------------------
  {
    slug: "coming-from-registrate-datagen",
    group: COMING_FROM_GROUP,
    title: "Coming from Registrate & datagen",
    short: "Coming from Registrate & datagen",
    readTime: "5 min",
    summary:
      "Replace Registrate fluent chains and slow Gradle runData runs with content.ContentPackBuilder (MCNT + MSHP), pack.ClotBuilder, marrow import-assets, and sub-millisecond marrow fuse.",
    blocks: [
      {
        type: "p",
        text: "← **Coming from hub:** [compare all 16 ecosystems and search concepts](/docs/coming-from).",
      },
      {
        type: "p",
        text: "Registrate hides Minecraft's JSON boilerplate behind chained Java builders, then boots an entire Gradle `runData` JVM for tens of seconds to spit thousands of files into `src/generated/resources`. Marrow compiles declarative Blood definitions straight into a single memory-mapped, BLAKE3-verified `.clot` image in **under a millisecond**.",
      },
      { type: "h2", id: "reg-map", text: "1. Concept and API map" },
      {
        type: "table",
        headers: ["In Registrate / Gradle", "In Marrow", "Key difference"],
        rows: [
          [
            "Registrate.object(...).block(...)",
            "`content.ContentPackBuilder.add_block` / `add_block_with_shape` / `with_shape_box`",
            "Packs fixed-stride `48 B` `BlockDef` rows into `MCNT` v1 (magic `0x4D434E54`, BLAKE3-256 digest) plus optional trailing `MSHP` pixel-space `BlockShapeBox` collision boxes.",
          ],
          [
            ".item().register()",
            "`content.ContentPackBuilder.add_item`",
            "Writes `88 B` `ItemDef` rows alongside blocks, fluids, chemicals, entities, enchantments, effects, sounds, particles, biomes, dimensions, tabs, keybinds, and advancements.",
          ],
          [
            ".blockstate(...) / .model(...)",
            "`pack.ClotBuilder.add_asset` (`SECT_ASSET_VFS`)",
            "Embeds textures, models, and blockstates directly into the `.clot` archive. `marrow import-assets` auto-synthesizes missing `26.1` `assets/<ns>/items/<id>.json` files.",
          ],
          [
            ".lang(...)",
            "`text.parse_mc_lang_json` -> `pack.SECT_LOCALIZATION` (slot `13`)",
            "Compiles language strings into binary `MLOC` for instant lookup, or packs `en_us.json` via `add_asset`.",
          ],
          [
            ".loot(...)",
            "`content.LootTable` + `LootPool` + `LootEntry` + `roll_loot`",
            "Built-in `LOOT_FLAG_FORTUNE_ORE`, `SILK_ONLY`, `NO_SILK`, `EXPLOSION_DECAY`, and `SMELT_IF_BURNING`. Test deterministically in `marrow test`.",
          ],
          [
            ".recipe(...)",
            "`craft.RecipeIndex` -> `pack.SECT_RECIPE_GRAPH` (slot `11`)",
            "Shared CSR graph consumed by crafting, JEI, and autocrafting with zero runtime JSON parsing.",
          ],
          [
            "Copying upstream assets",
            "`marrow import-assets <mod-dir> <archive.zip> -o <out.clot> --extra-jar <jar>`",
            "Imported `36,114` upstream entries across `5` pinned ZIPs in `~420 ms` (`420.34 ms` in `asset_import.json`, `0` failed PNGs, `56.1 MB` -> `28.3 MB`), with ZIP firewall, license/deny-list checks, compiled `MTAG`/`MRC2`/`MMDL`/`MLOC2` sections (default on with `--policy`), and automatic `26.1` `items/*.json` synthesis.",
          ],
          [
            "./gradlew runData build",
            "`marrow fuse --compile <mods-dir> -o <out.clot>`",
            "Fuses a `200`-mod synthetic pack into `36,864 B` in `0.631 ms` median cold (`0.564 ms` best in `marrow_200mod.json`; `55.6 us` warm `mmap`, `12.26 ns` asset lookup).",
          ],
        ],
      },
      { type: "h2", id: "reg-def", text: "2. Defining a shaped block (MCNT + MSHP)" },
      {
        type: "p",
        text: "Call `content.ContentPackBuilder.add_block_with_shape` to pair a `content.BlockDef` with a pixel-space `content.BlockShapeBox` (`0..=16`). Marrow sets `CONTENT_FLAG_BLOCK_SHAPES` and writes the aligned `MSHP` table automatically.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Registrate",
          filename: "Java",
          lang: "java",
          code: `public static final BlockEntry<RelayBlock> EMBER_RELAY = REGISTRATE
    .object("ember_relay")
    .block(RelayBlock::new)
    .properties(p -> p.strength(1.5f, 4.0f).lightLevel(s -> 4)
        .requiresCorrectToolForDrops().noOcclusion())
    .blockstate((ctx, prov) -> prov.simpleBlock(ctx.get(),
        prov.models().getExistingFile(ctx.getId())))
    .item().model((ctx, prov) -> prov.withExistingParent(ctx.getName(),
        modLoc("block/ember_relay"))).build()
    .lang("Ember Relay")
    .register();`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Registers ember:ember_relay with a 16x4x16 pixel MSHP collision box.
pub fn build_relay_mcnt() -> Vec<u8> {
    let b: content.ContentPackBuilder = content.ContentPackBuilder.new()
    let def: content.BlockDef = content.BlockDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        hardness: 1.5f32
        blast_res: 4.0f32
        light_level: 4u8
        min_tool_tier: 1u8
        tool_kind_mask: content.TOOL_PICKAXE
        render_layer: content.RENDER_CUTOUT
        flags: content.BLK_REQUIRES_TOOL
            | content.BLK_SUB_BOX_SHAPE
            | content.BLK_EMITS_REDSTONE
            | content.BLK_WATERLOGGABLE
        state_bits: content.STATE_POWERED | content.STATE_WATERLOGGED
        model_id: 1u32
        loot_table_id: 1u32
        map_color: 0x5E2832FFu32
    }
    let shape: content.BlockShapeBox = content.BlockShapeBox.new(
        0u8, 0u8, 0u8, 16u8, 4u8, 16u8,
    )
    content.ContentPackBuilder.add_block_with_shape(
        mut b, "ember", "ember_relay", def, shape,
    )
    content.ContentPackBuilder.finish(move b)
}`,
        },
      },
      { type: "h2", id: "reg-clot", text: "3. Packing into a .clot image" },
      {
        type: "p",
        text: "Assemble the mod table, topological order, textures, JSON assets, and compiled binary sections (`SECT_CONTENT_DEFS = 10`, `SECT_LOCALIZATION = 13`) using `pack.ClotBuilder`. `finish()` writes the `64 B` header, `16`-slot directory, and integrity digest.",
      },
      {
        kind: "code-compare",
        left: {
          label: "Gradle datagen",
          filename: "Java",
          lang: "java",
          code: `@SubscribeEvent
public static void gatherData(GatherDataEvent event) {
    DataGenerator gen = event.getGenerator();
    PackOutput out = gen.getPackOutput();
    gen.addProvider(event.includeClient(), new ModBlockStateProvider(out, helper));
    gen.addProvider(event.includeClient(), new ModItemModelProvider(out, helper));
    gen.addProvider(event.includeClient(), new ModLangProvider(out, "en_us"));
    gen.addProvider(event.includeServer(), new ModRecipeProvider(out, lookup));
}`,
        },
        right: {
          label: "Marrow",
          filename: "Blood",
          lang: "blood",
          code: `namespace ember

/// Packs manifest metadata, JSON assets, and the MCNT blob into one .clot image.
pub fn build_pack_clot(
    mcmeta_json: [u8],
    relay_png: [u8],
    mcnt_blob: [u8],
    entry_count: u32,
) -> Vec<u8> {
    let clot: pack.ClotBuilder = pack.ClotBuilder.new()
    // side = 2u8 means Both (client and server).
    let _: u32 = clot.add_mod("ember", "0.1.0", 2u8, 0u64, 0u64)
    let topo: [u16; 1] = [0u16]
    clot.set_topo_order(topo)

    clot.add_asset("pack.mcmeta", mcmeta_json)
    clot.add_asset("assets/ember/textures/block/ember_relay.png", relay_png)
    clot.set_section_bytes(pack.SECT_CONTENT_DEFS, entry_count, mcnt_blob)
    clot.finish()
}`,
        },
      },
      { type: "h2", id: "reg-cli", text: "4. Importing upstream assets and fusing packs" },
      {
        type: "p",
        text: "When porting an MIT/BSD/Apache-2.0/CC0/Unlicense mod, `marrow import-assets` scans the archive through a ZIP firewall, applies the license and path rules in the mod's own `import.bcfg`, packs atlas PNGs plus standalone sprites, merges `lang`/`tags`/`data_maps`, and **automatically generates `assets/<ns>/items/<id>.json` for Minecraft `26.1.2`** whenever an upstream `1.21.1` archive omits it.",
      },
      {
        type: "code-compare",
        left: {
          label: "Gradle",
          filename: "Terminal",
          lang: "shell",
          code: `./gradlew runData
./gradlew build
# Often 30-90 s to boot Gradle, generate JSON, and zip the JAR.`,
        },
        right: {
          label: "Marrow",
          filename: "Terminal",
          lang: "shell",
          code: `# Import what ./mekanism/import.bcfg allows from the upstream jars:
marrow import-assets ./mekanism ./mekanism.jar -o ./mek-assets.clot --extra-jar ./mek-generators.jar

# Fuse and compile mods (defaults to --release, auto-harvests MCNT):
marrow fuse --compile ./mods -o ./pack.clot --assets-from ./jars --merge-clot ./mek-assets.clot

# Verify all 16 sections and the BLAKE3-256 digest:
marrow inspect ./pack.clot`,
        },
        disclosureLabel: "What 26.1 items/*.json synthesis emits",
        disclosureCode: {
          lang: "json",
          label: "assets/laserio/items/laser_node.json",
          code: `{
  "model": {
    "type": "minecraft:model",
    "model": "laserio:item/laser_node"
  }
}`,
        },
      },
      { type: "h2", id: "reg-steps", text: "5. Migration steps" },
      {
        type: "steps",
        steps: [
          {
            title: "Move block and item declarations into ContentPackBuilder",
            text: "Write plain `BlockDef`, `ItemDef`, and `BlockShapeBox` values in Blood. Keep generated `MCNT` blobs deterministic and check them in `marrow test`.",
          },
          {
            title: "Stop committing src/generated/resources",
            text: "Pack compiled `MCNT`, `MLOC`, and asset files directly into `.clot` with `pack.ClotBuilder` or `marrow fuse`. Keep only source assets in Git.",
          },
          {
            title: "Import permissive upstream assets with marrow import-assets",
            text: "Run with `--inspect` first to review included counts, excluded files, and `THIRD_PARTY_LICENSES.md` attribution before building the `.clot`.",
          },
          {
            title: "Let Minecraft 26.1 item defs generate automatically",
            text: "Rely on the importer's automatic `assets/<ns>/items/<id>.json` emission instead of maintaining duplicate client item wrappers per Minecraft release.",
          },
        ],
      },
    ],
  },
];
