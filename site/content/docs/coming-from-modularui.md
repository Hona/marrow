---
title: Coming from ModularUI2
description: Map ModularUI2 panels, constraints, flows, drawables, synced values, themes, and debug mode to Marrow's flat Blood UI stack: one instanced draw call, zero CRTP generics, and an automatic semantic UI tree.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

ModularUI2 builds screens from deep Java widget hierarchies (`Widget<W extends Widget<W>>`), mutable lifecycles, string-keyed sync maps, and per-quad GL flushes. Marrow keeps the same ergonomic ideas inside flat, integer-snapped Blood value structs (`@derive(Copy, Eq)`), rendered in **one instanced draw call** with **zero Mixins or ASM**.

> [!IMPORTANT] Status
> Live in Marrow SDK v2.

## 1. Concept and API map {#mui-map}

| In ModularUI2 | In Marrow | Key difference |
|---|---|---|
| ModularPanel / SecondaryPanel | `kit_vanilla.container_panel`, `layout.DraggablePanel`, `layout.PagedState` (over `marrow.Ui`) | No mutable `CLOSED`/`WAIT_DISPOSING`/`DISPOSED` enum or `dispose()` double-free. Panels snap to the integer pixel grid. |
| resizer().leftRel().center().coverChildren() | `layout.Constraint`, `layout.solve_constraint`, `layout.cover_children`, `layout.center_in` | Single-pass deterministic `measure -> arrange -> emit` in `packages/engine/layout/constraint.blood`. No recursive `anotherResize` retries. |
| Flow.row() / Flow.column() | `layout.FlexSpec`, `layout.solve_flex_row` / `solve_flex_col`, or `layout.LayoutTree` (`style_row` / `style_col`) | Flat SoA arena reused across frames via `clear()`. Retains heap capacity with zero per-frame allocations. |
| Grid / ListWidget | `layout.GridSpec` (`GridSpec.cell_rect`), `layout.compute_virtual_grid`, `grid_cell_rect`, `fit_columns` | `O(1)` `f64` visible-range math handles 1M+ rows without building off-screen widgets. |
| ScrollData | `layout.ScrollState`, `kit_vanilla.mc_scrollbar`, `layout.Spring`, `marrow.Ui.push_clip` | Clipping uses a `uClips[32]` shader table instead of clearing `GL_STENCIL_BUFFER_BIT`. |
| IDrawable / UITexture / GuiTextures | `ui.Drawable` (`draw_drawable`, `draw_drawable_stack`), `ui.draw_sprite_subrect`, `ui.draw_nine_slice`, `ui.draw_tiled_rect`, `kit_vanilla` | Value-type drawable enum (`None`, `Color`, `Border`, `NineSlice`, `Sprite`, `Item`). Procedural sprites live in one `256x256` atlas; imported mod sheets share the `2048x2048` `uItem` atlas. |
| RichTooltip / RichText | `ui.draw_rich_text`, `ui.begin_tooltip` / `push_tooltip_line` / `end_tooltip`, `kit_vanilla.mc_tooltip`, `layout.place_tooltip` | Renders unclipped on `LAYER_TOOLTIP` with screen-clamped placement. |
| IntSyncValue / ItemSlotSH / SlotGroup | `net.SyncSchema`, `net.SyncState`, `storage.SlotGroupRule`, `storage.apply_container_click`, `kit_vanilla.mc_slot` | No string sync keys on the wire. `SyncSchema` returns typed 2-byte handles (`SyncBool`, `SyncI64`, `SyncF32`, `SyncStr`, `SyncStack`), checks `schema_hash`, and tracks `screen_rev`. |
| ThemeAPI JSON overrides | `theme.ThemeRegistry` (`register_json`, `resolve_screen`, `parse_theme_override`, `parse_theme_index`) + `theme.decode_theme_bcfg` | Resolves `"parent"` DAG chains (depth limit 8), rejects cycles cleanly, and supports `tokens`, `widgets`, `sprites`, and per-screen `screens` maps. |
| RecipeViewerGhostIngredientSlot | `marrow.Ui.hovered_ingredient()`, `ui.register_exclusion`, `ui.DragPayload`, `ui.ghost_drop_target` | Panels register exclusion rects so JEI carves around them. `ghost_drop_target` inspects `DragPayload` without mutating real inventory. |
| Debug mode (Ctrl+Shift+Alt+C) | Semantic `UiNode` tree (`GET /tree`, `POST /act`, `marrow drive`, `marrow mcp`) + `ui.emit_debug_bounds_overlay` | Every widget emits `id`, `role`, `label`, `value`, and `bounds` automatically with no manual `.name(...)` calls. |

## 2. Panels, layout, and sprites {#mui-panel}

Compare a classic ModularUI2 builder pyramid and Marrow's reusable `layout.LayoutTree` paired with `kit_vanilla` and `ui.draw_sprite_subrect` (for anchor-based positioning, use `layout.Constraint` and `layout.solve_constraint` in `packages/engine/layout/constraint.blood`). Call `tree.clear()` each frame to keep heap allocations at zero.

:::compare
```java label=ModularUI2
ModularPanel panel = ModularPanel.defaultPanel("crusher", 176, 166)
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

panel.child(Flow.column().coverChildrenHeight().child(top));
```

```blood label=Marrow
namespace my_mod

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
}
```
:::

## 3. Typed sync instead of string keys {#mui-sync}

ModularUI2 sends two strings (`panel` and `key`) inside `PacketSyncHandler` on every update. `net.SyncSchema` and `net.SyncState` (`packages/game/net/ui_sync.blood`, up to `256` fields with a 256-bit dirty mask) pair an `xxh64` `schema_hash` with `screen_id` and monotonic `screen_rev`. Default `add_*` helpers enforce `SyncAccess.ServerOnly`; use `add_*_with(..., SyncAccess.ClientWritable)` for fields a client may modify (after `net.ScreenTable` validates `can_interact` and revision). Distinct 2-byte handles (`SyncBool`, `SyncI64`, `SyncF32`, `SyncStr`, `SyncStack`) prevent mixing field types at compile time.

:::compare
```java label=ModularUI2
// String-keyed sync handlers; typos drop silently at runtime.
syncManager.syncValue("progress", new FloatSyncValue(
    () -> tile.progress,
    v -> tile.progress = v
));
syncManager.syncValue("redstone", new IntSyncValue(
    () -> tile.redstoneMode,
    v -> tile.redstoneMode = v
));
syncManager.syncValue("filter", new PhantomItemSlotSH(filterInv, 0));
```

```blood label=Marrow title=packages/game/net/ui_sync.blood
namespace my_mod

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
}
```
:::

## 4. Theme overrides and live inspection {#mui-theme}

`theme.resolve_theme` picks `Light`, `Dark`, or `HighContrast` across `Vanilla` and `Studio` kits, and `theme.decode_theme_bcfg` overrides individual `ThemeTokens`. For JSON skinning, `theme.ThemeRegistry` (`packages/engine/theme/json.blood`) parses `parent`, `tokens`, `widgets`, `sprites`, and per-screen `screens` maps via `register_json` and `resolve_screen`. For live debugging, pair `ui.emit_debug_bounds_overlay` with the `GET /tree` JSON endpoint.

:::tabs
```text label="In ModularUI2 you wrote"
// assets/mypack/themes.json
{
  "vanilla_dark": "mypack:vanilla_dark",
  "screens": {
    "mymod:crusher": "mypack:vanilla_dark"
  }
}
// Reload in chat: /reloadThemes
// Debug overlay: Ctrl+Shift+Alt+C
```

```json label="In Marrow (ThemeRegistry JSON)"
{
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
}
```

```sh label="Inspect tree today (CLI)"
marrow drive tree --game-dir ./run
marrow drive act --game-dir ./run '{"type":"click","id":"in_slot"}'
```
:::

## 5. What changes in practice {#mui-why}

- **One instanced draw call:** Every 9-slice panel, glyph, item icon, tiled fluid, and tooltip packs into `40 B` `UiInstance` records sorted across `5` Z-layers. `uClips[32]` replaces `GL_STENCIL_BUFFER_BIT` clears.
- **Zero CRTP or GC churn:** No `IWidget` -> `AbstractWidget` -> `Widget<W extends Widget<W>>` chain, no unchecked `getThis()` casts, and no `ArrayList` or `PacketBuffer` allocation per frame or update.
- **Zero Mixins or ASM:** Marrow attaches directly on vanilla `1.21.1` and `26.1.2`, and `1.7.10` is wired into unified `host-core` with standalone live capture verified (`10/10` cold-start `200 OK`, `fboEnable:true`, zero Forge; full mod parity continues expanding). The same Blood UI code runs across every version.
- **Native Minecraft look:** Keep `GL_NEAREST` pixel snapping, stepped 9-slice bevels, recessed inset wells, and hard `1px` drop shadows. Reserve rounded web cards for `marrowmc.com`, not inside the game.
- **Built-in automation:** `UiNode` emission powers `GET /tree`, `POST /act`, `marrow drive`, `marrow mcp`, and fast `< 10 ms` in-memory `SimHost` tests via `marrow test`.

## 6. Migration steps {#mui-steps}

:::steps
1. **Move layout math into a reused LayoutTree**

   Replace nested `Flow.row()` / `Flow.column()` objects with one `layout.LayoutTree` stored in your screen state. Call `tree.clear()` and `tree.set_snap_pixels(true)` once per frame.

2. **Swap GuiTextures and slots for kit_vanilla**

   Draw frames with `kit_vanilla.container_panel`, slots with `mc_slot`, player inventory with `mc_player_inventory`, and imported mod sheet slices with `ui.draw_sprite_subrect`.

3. **Replace string sync keys with binary deltas**

   Define typed fields with `net.SyncSchema` and `net.SyncState` (default `SyncAccess.ServerOnly`, opting into `SyncAccess.ClientWritable` per field), encode deltas with `net.encode_s2c_delta`, and validate client clicks with `net.ScreenTable` (`bump_revision` + `validate_click`).

4. **Verify with SimHost and marrow drive**

   Assert `UiNode` IDs and bounds in `marrow test`, then capture a real frame headlessly with `marrow drive shot` instead of squinting at debug overlays.
:::
