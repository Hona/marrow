# ModularUI2 Static Analysis and Marrow Modular UI Blueprint

**Status:** Historical clean-room architecture study (2026-12-22; superseded by `MARROW_ARCHITECTURE.md` and live code). The temporary `mui` package proposed below was later **deleted** in `5df8a51` and its layout/widget ergonomics folded into `packages/engine/layout` and `kits/vanilla`. The workspace now uses `Tier 0..7` (`69` packages), the ports other than `laserio` live in their own repositories, and `host/agent17` is superseded by unified multi-release `host-core`.
**Scope:** `GTNewHorizons/ModularUI2` (and upstream `CleanroomMC/ModularUI`) vs Marrow (`161bba4`)
**Policy:** Zero LGPL code, JSON themes, or texture assets copied. Zero changes made to the Marrow repository.

## Executive Summary

- **Recommendation (updated):** Adopt ModularUI2's proven authoring ergonomics directly inside `packages/engine/theme`, `packages/engine/layout`, `packages/game/net`, `packages/engine/ui`, and `kits/vanilla`. *(The originally proposed standalone `mui` package was deleted in `5df8a51` and folded into `layout` and `kit_vanilla`; code sketches below retain the original `mui.*` prototype names for historical context.)*
- **Do not port its internals:** ModularUI2 is `LGPL-3.0` (`511` library Java files + `134` vendored EvalEx files), requires `17` mixins plus an ASM coremod on `1.7.10` Forge, relies on deep CRTP inheritance and mutable multi-phase lifecycles, issues immediate-mode GL draw calls per quad/widget, and sends string-keyed `PacketBuffer` updates without revision checks.
- **Payoff for Marrow:** The five ported mods (`mekanism`, `refinedstorage`, `jei`, `enderio`, `laserio`) currently carry **`16,542` lines** of hand-positioned `gui.blood` (`939` `kit_vanilla.*` calls) plus **`7,018` lines** of `gui_atlas_map.blood`. A compact modular UI layer reuses Marrow's existing single-draw-call `40 B` instanced renderer, `LayoutTree` flat arena, `BitWriter`/`DirtyFields` net core, `expr` evaluator, and automatic `UiNode` tree so a full modded machine screen fits in ~30 lines of Blood while keeping `@budget(max_heap_allocs: 0)` and identical execution across `1.7.10`, `1.21.1`, and `26.1.2`.

---

## 1. License and Provenance Audit

### 1.1 Repository Snapshot

| Field | `GTNewHorizons/ModularUI2` | `CleanroomMC/ModularUI` (Upstream) |
|---|---|---|
| GitHub URL | `https://github.com/GTNewHorizons/ModularUI2` | `https://github.com/CleanroomMC/ModularUI` |
| Fork relation | Fork of `CleanroomMC/ModularUI` (`CleanroomMC/ModularUI2` returns **HTTP 404**) | Root upstream repository |
| Default branch | `master` (`719` commits) | `master` |
| Inspected commit | `0e5b7c45b95ff7c6c864fd8332dba58a87e5ed02` (2026-12-18) | `f2aa7210f42ffae4458c6777f723a55546a772bc` (2026-04-15) |
| Latest tags | `v2.5.0-rc4` (`b78f8664a6`), `v2.4.3` (`c06d3dafaa`) | `v3.1.6` (`f2aa7210f4`) |
| Mod ID / target | `modularui2` / MC `1.7.10`, Forge `10.13.4.1614` | `modularui` / MC `1.12.2`, Forge + MixinBooter |
| Tree size | `726` blobs, `645` Java files (`511` library + `134` vendored EvalEx), `2` unit tests, `6` functional tests | `603` Java files |
| `LICENSE` file | `LICENSE` (`7,651` bytes), blob SHA `65c5ca88a67c30becee01c5a8816d964b03862f9` | Identical blob SHA `65c5ca88a67c30becee01c5a8816d964b03862f9` |
| SPDX / License | `LGPL-3.0` (GNU Lesser General Public License v3.0, 29 June 2007) | `LGPL-3.0` (GNU Lesser General Public License v3.0, 29 June 2007) |
| License copyright | `Copyright (C) 2007 Free Software Foundation, Inc.` (verbatim FSF text; includes the standard "or any later version" proxy clause; inspected Java sources omit per-file SPDX headers) | Same verbatim FSF text |
| Authors (`mcmod.info`) | `brachy84`, `Rongmario`, `CleanroomMC`, `miozune (1.7.10 port)` | `brachy84`, `Rongmario`, `CleanroomMC` |

### 1.2 Historical Lineage

1. Originated inside **GTCE** (Archengius), then extended in **GTCEu** (Dec 2021, Kila Bash).
2. Rewritten in `CleanroomMC/ModularUI` starting Jan 2022 (Rongmario, brachy84; `v1.0.0` May 2022).
3. Ported to `1.7.10` by miozune (`GTNewHorizons/ModularUI`).
4. Large rewrite shipped as ModularUI `2.0.0` (Mar 2023, brachy84) on `CleanroomMC/ModularUI` (now `v3.1.6`).
5. Forked as `GTNewHorizons/ModularUI2` for `1.7.10` with selective backports and GTNH-specific patches (active branches include `release/2.9.x`, `fix-removal-ui-crash`, `fix-removal-ui-crash-2.9`, `nullable-panels-and-screens`, `scroll-margin-clamp`, `dragCoverChildren`).

### 1.3 Vendored Third-Party Code and Clean-Room Boundary

- **Vendored `com.ezylang.evalex` (`134` Java files):** Apache-2.0 (`Copyright 2012-2022 Udo Klimaschewski`), used only to evaluate math expressions in numeric text fields (plus Lombok `1.18.42` for compilation). Marrow already has Tier-0 `packages/core/expr`, so Marrow does not need EvalEx.
- **Clean-room rule:** `LGPL-3.0` is weak copyleft and incompatible with copying source lines, translated algorithms, JSON theme files, or PNG sprites into Marrow's native standalone codebase. This study derives only high-level API concepts, ergonomics, and failure modes from static inspection of untrusted text. Every Marrow type, solver, shader, codec, and texture is authored clean-room from first principles.

---

## 2. What ModularUI2 Gets Right (Worth Adopting)

### 2.1 Package Layout (`511` Library Java Files)

| Package (`com.cleanroommc.modularui.*`) | Files | Role |
|---|---:|---|
| `api`, `api/{drawable,event,inventory,layout,value,value/sync,widget}` | 71 | Core widget, layout, theme, drawable, value, and sync contracts |
| `widget`, `widget/{scroll,sizer}` | 30 | Base widget classes, tree traversal/resize, scroll areas, constraint sizer |
| `widgets`, `widgets/{layout,menu,slot,textfield}` | 57 | Built-in controls, `Flow`, `Grid`, menus, item/fluid slots, text fields |
| `screen`, `screen/viewport` | 24 | `ModularScreen`, `ModularPanel`, `PanelManager`, `ModularContainer`, `ClientScreenHandler`, `RichTooltip`, viewport stack |
| `drawable`, `drawable/{graph,text}` | 54 | `UITexture`, `AdaptableUITexture`, `TiledUITexture`, `GuiTextures`, `GuiDraw`, `Stencil`, `RichText`, `IKey`, plots |
| `theme` | 18 | `ThemeAPI`, `ThemeManager`, `ThemeBuilder`, typed `WidgetTheme` entries, `/reloadThemes` |
| `value`, `value/sync` | 49 | Observable value wrappers, `ModularSyncManager`, `PanelSyncManager`, `SyncHandler` subclasses |
| `network`, `network/packets` | 12 | Active-screen map (`ModularNetworkSide`) and `PacketSyncHandler` / open-close packets |
| `factory`, `factory/inventory` | 22 | `UIFactory` implementations (tile, sided tile, entity, item, player inventory) |
| `overlay` | 7 | `OverlayManager`, `OverlayStack`, `DebugOverlay`, `DebugOptions` |
| `integration/{nei,recipeviewer}` | 12 | Ghost ingredient slots, ingredient providers, exclusion zones, NEI glue |
| `animation`, `config`, `holoui`, `test`, root | 38 | Interpolated animators, config GUI, 3D plane UI, test fixtures |
| `core`, `core/{mixinplugin,mixins/**,visitor}` | 24 | Mixin loader, `17` mixins, ASM `PacketByteBufferVisitor` |
| `utils`, `utils/{fakeworld,fluid,item,math,serialization}` | 93 | Colors, `GlStateManager` shim, fast lists, SI number format, `ByteBuf` adapters |

### 2.2 High-Value Subsystems to Adopt

1. **Windowed Screen and Panel Model (`ModularScreen`, `ModularPanel`, `PanelManager`, `SecondaryPanel`, `DraggablePanelWrapper`):**
   - One screen (`owner:name` key) owns a z-ordered stack of independent `ModularPanel` windows instead of a single monolithic `176x166` background.
   - Secondary popups (`SecondaryPanel` client-only, `PanelSyncHandler` synced) open via a handle, support `disablePanelsBelow` (modal dimming/blocking), `closeOnOutOfBoundsClick`, `draggable` (via `DraggablePanelWrapper`), and optional drag-resize (`IDragResizeable`).
   - `ModularScreen` also serves as an overlay (`constructOverlay`), unifying full screens and floating HUDs under one input/draw model.

2. **Relative Constraint Sizer (`Area`, `Box`, `Unit`, `DimensionSizer`, `StandardResizer`, `IPositioned`):**
   - Each axis stores at most two active constraints from `{START, END, SIZE}`, each using `Unit` (`PIXEL` or `RELATIVE` fraction of parent) plus `anchor` (`0.0..1.0` self-pivot, auto-derived from the chosen edge) and pixel `offset`.
   - Ergonomic helpers (`leftRel`, `right`, `center`, `sizeRel`, `coverChildren`, `coverChildrenHeight`, `expanded` inside a `Flow`, `relativeToScreen`) eliminate manual coordinate math.
   - `isDecoration()` marks borders/backgrounds so `coverChildren` ignores them when fitting a parent to its content.
   - `Area` embeds `Box` padding and margin cleanly alongside computed bounds.

3. **Layout and Scrolling (`Flow`, `Grid`, `ListWidget`, `PagedWidget`, `ScrollData`):**
   - `Flow` (`Row` / `Column`) adds `mainAxisAlignment`, `crossAxisAlignment`, `childPadding`, `collapseDisabledChild` (hidden children leave no dead gap), `reverseLayout`, and `wrap`.
   - `Grid` accepts a 2D `matrix(...)` or `mapTo(rowLength, items, fn)`, aligns column widths and row heights (`minColWidth`, `minRowHeight`, `minElementMargin`), and embeds optional scrollbars.
   - `ListWidget` provides a single-axis scrollable list with `maxSize` / `maxSizeRel` (shrink-to-fit up to a cap, then scroll).
   - `PagedWidget` pairs with an external `Controller` and `PageButton` so tabs can live anywhere in the panel and fire `onPageChange`.
   - `ScrollData` (`VerticalScrollData` / `HorizontalScrollData`) separates scroll state from widgets: smooth `animateTo`, configurable `scrollSpeed` (default `30` px), `cancelScrollEdge` (stop wheel events from leaking to outer scroll areas), and scrollbar hit-test/drag.

4. **Composable Drawables (`IDrawable`, `UITexture`, `AdaptableUITexture`, `TiledUITexture`, `GuiTextures`):**
   - Note: the catalog interface is plural `GuiTextures` (not `GuiTexture`).
   - Treating every visual (solid rect, texture slice, 9-slice, tiled repeat, item icon, fluid, stacked layers via `DrawableStack`, `TabTexture`, `RichText`) as an `IDrawable` lets buttons, panels, tooltips, and progress bars accept arbitrary visuals without subclassing.
   - `UITexture.Builder` supports `fullImage`, `subAreaXYWH`, `getSubArea` subdivision, `ColorType` theme tinting (so dark/colored themes re-tint textures automatically), `nonOpaque` blend control, and a named registry for JSON themes.
   - `AdaptableUITexture` unifies 9-slice (`bl/bt/br/bb`) with an optional `tiled` flag for crisp pixel-art edges instead of smeared stretched borders.

5. **Rich Tooltips and Inline Rich Text (`RichTooltip`, `RichText`, `IKey`):**
   - `RichTooltip` separates static content from `tooltipBuilder` (rebuilt when dirty) and `autoUpdate` (rebuilt on draw), adds a `showUpTimer` dwell delay and `titleMargin`, and provides `Pos` auto-placement (`NEXT_TO_MOUSE`, `ABOVE`, `BELOW`, `VERTICAL`, `HORIZONTAL`, `FIXED`) around a parent rect or the pointer.
   - `RichText` compiles inline `IKey` segments (literal, localized, dynamic, compound) mixed with inline `IDrawable` icons and `Spacer` elements on the same line.

6. **JSON Resource-Pack Theme System (`ITheme`, `ThemeAPI`, `ThemeBuilder`, `ThemeManager`, `WidgetTheme`, `/reloadThemes`):**
   - `ThemeManager` scans `assets/*/themes.json` on resource-pack reload (`IResourceManagerReloadListener`) and via `/reloadThemes`.
   - Themes form an inheritance DAG via `"parent"` (topologically sorted; circular ancestors are rejected cleanly without crashing).
   - A top-level `"screens": { "mod:screen": "theme_id" }` map lets modpacks reskin individual screens without editing mod code.
   - `WidgetThemeEntry` bundles default and hover `WidgetTheme` values per typed key (`SlotTheme`, `TextFieldTheme`, `SelectableTheme`), with `FALLBACK` inheritance.

7. **Declarative Sync and `SlotGroup` Shift-Click Routing (`PanelSyncManager`, `SyncHandler`, `SlotGroup`, `SlotGroupWidget`):**
   - One registration API covers scalars (`Boolean`, `Int`, `Long`, `Float`, `Double`, `String`, `Enum`), `ItemSlotSH` (item + enabled flag), `PhantomItemSlotSH`, `FluidSlotSyncHandler` (fill/drain permissions, bucket click, scroll amount adjust, phantom mode), and sub-panels (`PanelSyncHandler`).
   - `SyncHandler` uses `detectAndSendChanges(init)` for dirty-only S2C pushes, and GTNH added an opt-in `allowC2S` flag defaulting to `false`.
   - `SlotGroup` removes the notorious vanilla `transferStackInSlot` index arithmetic: each group declares `shiftClickPriority` (`PLAYER_INVENTORY_PRIO = 0`, `STORAGE_SLOT_PRIO = 100`), `allowShiftTransfer`, and `rowSize`; `ModularContainer` sorts destinations by priority and handles quick-move automatically.
   - `SlotGroupWidget.Builder` supports `playerInventory(...)` and an ASCII `matrix("XXX", "X X", "XXX")` + `key('X', i -> slot)` builder that makes slot grids readable at a glance.

8. **Interactivity and Recipe-Viewer Contracts (`Interactable`, `ModernInteractable`, `IFocusedWidget`, `IDraggable`, `RecipeViewerGhostIngredientSlot`):**
   - `Interactable.Result` distinguishes four outcomes (`IGNORE`, `ACCEPT`, `STOP`, `SUCCESS`): accepting a press for a subsequent tap event is orthogonal to blocking propagation to widgets beneath it.
   - `ModernInteractable` splits physical `KeyEvent` from Unicode/IME `TextEvent`.
   - Note: the ghost-slot interface in GTNH ModularUI2 is `RecipeViewerGhostIngredientSlot<I>` (not `GhostIngredientSlot`), paired with `RecipeViewerIngredientProvider` and `RecipeViewerSettings` (exclusion zones) so recipe viewers stay decoupled from UI widgets.

9. **Practical Built-In Widgets:**
   - `ProgressWidget` supports `RIGHT`, `LEFT`, `UP`, `DOWN`, and `CIRCULAR_CW` (4-quadrant sweep), a single stacked empty-over-full texture helper (`getSubArea`), and `smoothProgressBar = false` by default (snapping fill to texture pixels for authentic Minecraft look).
   - `CycleButtonWidget` binds `int`, `boolean`, or `Enum` with per-state background, overlay, and tooltip; `ToggleButton` adds `invertSelected`.
   - `SliderWidget` supports `bounds` plus discrete `stopper` snap values/intervals and custom thumb/stopper textures.
   - `TextFieldWidget` supports numeric bounds, regex patterns, `escRestoreLastText`, and inline math expressions with SI prefixes (`64*3`, `2k`) plus a `mathFailMessage` hook.
   - **Verified absence of `SearchWidget`:** Neither `GTNewHorizons/ModularUI2` (`0e5b7c45`) nor `CleanroomMC/ModularUI` (`v3.1.6`) contains a `SearchWidget` class. Search boxes are built by pairing `TextFieldWidget` with a filtered `ListWidget` or `Grid`. (Marrow already provides `kit_studio.search_field` and `text.TrigramIndex`.)
   - Useful extras worth referencing later: `CategoryList`, `Expandable`, `SortableListWidget`, `ContextMenuButton` / `MenuPanel`, `ScrollingTextWidget`, `ColorPickerDialog`, `Dialog`.

10. **Overlays and Live Debug Inspector (`ClientScreenHandler`, `OverlayStack`, `DebugOverlay`, `DebugOptions`):**
    - `OverlayStack` runs independent `ModularScreen` overlays above any active screen, intercepting input before the main screen.
    - `Ctrl+Shift+Alt+C` toggles `DebugOverlay` and `drawDebugScreen`: outlines hovered widget and parent, prints relative/absolute position, size, widget theme, slot index, container slot number, shift-click priority, active theme ID, cursor pixel, and FPS, plus a "Print widget trees" button.

---

## 3. What Is Painful in ModularUI2 (Where Marrow Beats It)

| Axis | ModularUI2 (`GTNewHorizons/ModularUI2`) | Marrow (Blood Core) |
|---|---|---|
| **1. Type hierarchy and boilerplate** | `IWidget` (`388` lines, `53` methods) -> `AbstractWidget` (`350`) -> `Widget<W extends Widget<W>>` (`833`, implements `IPositioned<W>` `598`, `ITooltip<W>` `280`, `ISynced<W>` `151`) -> `AbstractParentWidget<I, W>` -> `ParentWidget<W>` -> `ModularPanel` (`1,060`). Same CRTP pattern on `SyncHandler<S>` -> `ValueSyncHandler<T, S>` -> `AbstractGenericSyncValue<T, S>`. Unchecked `getThis()` casts and `DelegatingWidget` workarounds. `511` library files + `134` vendored EvalEx files + Lombok. | Flat SoA arena with `WidgetId { pub idx: u32 }`, `@derive(Copy, Eq)` value structs, zero inheritance, enum/tag dispatch (no stored closures in structs). Tier-0 `packages/core/expr` replaces all `134` EvalEx files with bounded `MAX_DEPTH = 32`, `MAX_OPS = 512` bytecode. |
| **2. GC allocation and GL draw-call spam** | `InternalWidgetTree.drawTree` pushes/pops `GlStateManager` matrices and calls `color()` and `children.forEach(...)` per node. `GuiDraw` invokes `Platform.startDrawing(..., lambda)` flushing 1.7.10 `Tessellator.instance` per quad/texture. `AdaptableUITexture` emits up to 9 sub-quads (`19` draw references). `Stencil` (`40` GL calls) clears `GL_STENCIL_BUFFER_BIT` for clipped viewports. `InternalWidgetTree.resize` allocates `new ArrayList<>()` and `BitSet` per parent; `SyncHandler` allocates `new PacketBuffer(Unpooled.buffer())` per update. | Single instanced draw call (`msys_gl_draw_ui_instanced`) streaming packed `40 B` `UiInstance` records across 5 Z-layers (`LAYER_BG..LAYER_TOOLTIP`). Three bound atlases (`uFont`, `uKit` `256x256`, `uItem` `2048x2048` owned). Shader-side `uClips[32]` scissor table (zero stencil clear, zero draw breaks). One `msys_gl_save_state` / `restore_state` pair per frame. Hot paths guarded by `@budget(max_heap_allocs: 0)` `priv` test wrappers. |
| **3. Lifecycle footguns and runtime throws** | `ModularPanel` tracks mutable `State` (`CLOSED`, `OPEN`, `WAIT_DISPOSING`, `DISPOSED`), `cantCloseNow`, and `doSafe(Supplier)` deferral wrappers. `AbstractWidget` spans `initialise(parent, late)` -> `onInitInternal` -> `onInit` -> `afterInit` -> `onUpdate` -> `dispose`, throwing `IllegalStateException` on `getParent()`/`getContext()`/`getPanel()` when `!isValid()`. `DimensionSizer` tracks `posCalculated`, `sizeCalculated`, `marginPaddingApplied`, `canRelayout`; `WidgetTree.resizeInternal` runs a 2-pass recursive resize with `anotherResize` retries, `preApplyPos`/`applyPos`/`postFullResize`, runtime `verifyTree` cycle check, and prints a chat error on failure. `ModularSyncManager` adds its own 4-state enum (`INIT`, `OPEN`, `CLOSED`, `DISPOSED`) plus a lock-bypass flag. (Confirmed by GTNH branches `fix-removal-ui-crash`, `nullable-panels-and-screens`, `scroll-margin-clamp`.) | Deterministic iterative `measure -> arrange -> emit` arena (already proven in `LayoutTree.compute`), reset via `clear()` while retaining heap capacity. No `dispose()` double-free or dangling `parent` pointers. Explicit `move` ownership transfers on owning handles (note: Blood `0.0.12`/`0.0.13` uses `move` semantics rather than a `linear` keyword). |
| **4. String-keyed sync and weak wire checks** | `PanelSyncManager` stores handlers in a string map keyed by `name + ":" + id` (`makeSyncKey`). `PacketSyncHandler` sends **two strings** (`panel` <= 256, `key` <= 256) on every update, plus `networkId`, `action`, and raw `PacketBuffer`. Missing keys warn and silently drop; wrong types throw `IllegalStateException` at runtime. `receiveWidgetUpdate` does **not** re-check `canPlayerInteractWithUI` on receipt, and has **no** monotonic `screen_rev` replay token. `SyncedAction` accepts arbitrary client buffers without `allowC2S` when `executeServer` is set (though `SyncHandler.allowC2S` itself safely defaults to `false` in GTNH). | Compile-time typed `SyncSchema` + distinct typed 2-byte field handles (Section 5.2). Built on `packages/game/net` (`BitWriter`/`BitReader`, `DirtyFields` 256-bit mask, `PacketRouter` `RateBucket`). Zero strings on the wire during updates. `schema_hash` checked once on open; monotonic `screen_rev: u32` drops stale/replayed C2S packets; mandatory server-side `can_interact` + rate-limit + per-field `C2SPolicy` check before decoding any C2S write. |
| **5. Mixins, ASM, and backport drift** | Requires Forge `10.13.4.1614`, UniMixins, and `GTNHLib:0.12.12`. Ships **`17` mixins** (`10` early client, `5` early common, `2` late for Thaumcraft and NEI, with an exclusion hack for Salis Arcana) plus an ASM `IClassTransformer` (`ModularUITransformer` + `PacketByteBufferVisitor` with obfuscated-name workarounds) solely to encode stack counts as varints. Upstream `1.12.2` (`v3.1.6`, `603` files, 4 JEI mixins) diverged from GTNH `1.7.10` (`v2.5.0-rc4`, `645` files), forcing a `1.12`-style `BufferBuilder` shim, custom `GlStateManager`, and `jabel` bytecode downgrading. | Zero Forge, Mixin, ASM, or LWJGL3ify. Single generated `MarrowCursorScreen` (`host-core` in `host/src/`, superseding retired `host/agent`, extending `fod` on `1.21.1` and `Screen` on `26.1.2`) and the `1.7.10` cursor screen (originally `MarrowCursorScreen17` in legacy `host/agent17`, now superseded by unified `host-core` `MinecraftAdapter17`; `1.7.10` world-join parity tracked under `BLK-009`). `ui.begin_frame_logical` runs identical Blood UI code on all three versions. |
| **6. Nested builder pyramids** | `TestTile.java` is `423` lines (`buildUI` alone is `223` lines with `46` `.child(...)` calls and `12` `syncManager.*` calls). Real modded machines routinely span `200-300+` lines of nested lambdas and duplicate string sync keys across client and server. | Flat, idiomatic Blood helpers scoped under `needs { marrow.Ui }` (bound at roots via `provide { LiveUi(s) }` or `provide { SimHost(s) }`) with chained value helpers (`.left_rel()`, `.right()`, `.center()`, `.cover_children()`, `.row()`, `.col()`, `.grid()`, `.scroll()`, `.paged()`, `.popup()`, `.draggable()`, `.tooltip()`, `.slot_group()`). Full machine screen in ~30 lines (Section 5.4). |
| **7. No AI / E2E automation tree** | Only `DebugOverlay`'s log dump and `WidgetTree.findChildAt` (requiring manual `.name(...)` calls). No external protocol; only `6` functional tests exist in the repo. | Every widget automatically emits a semantic `UiNode` (`id`, `role`, `owner_mod`, `label`, `value`, `checked`, `enabled`, `focused`, `visible`, `bounds`), exported by `ui.encode_tree_json` (`QUERY_UI_TREE_JSON = 6`) to `GET /tree`, `POST /act`, `marrow drive`, and `marrow mcp`, plus `ui.inject_click`/`inject_slider`/`inject_text` and `< 10 ms` `SimHost` tests. |

---

## 4. Gap Analysis vs Existing Marrow (`161bba4`)

### 4.1 Current Inventory

Marrow already contains a strong, pure-Blood engine stack (`74` workspace members total in `workspace.blood`):

- **`packages/engine/theme` (Tier 0, `caps: []`, `2,110` impl lines):** `ThemeTokens` (`40` fields), `ThemeMode` (`Light`, `Dark`, `HighContrast`), `KitStyle` (`Vanilla`, `Studio`), 5 presets, `encode_theme_bcfg` / `decode_theme_bcfg`, `NineSlice` + `tessellate_nine_slice`, `48` procedural sprites packed into a `256x256` RGBA8 atlas (`SPRITE_COUNT = 48`).
- **`packages/engine/layout` (Tier 1, `caps: []`, `1,847` impl lines, `7` `@budget` tests):** `Rect` / `Edges` helpers (`split_*`, `center_in`, `clamp_inside`, `snap_rect`), `LayoutTree` (iterative flat-arena SoA Flexbox with `Dir`, `Justify`, `Align`, `wrap`, `LenMode.Auto/Px/Percent`, `min/max`, `grow/shrink`, `gap`, `padding`, `margin`, `snap_pixels`), `ExclusionSet` (`64` rects, zero alloc) + `place_anchored` / `place_tooltip` / `place_avoiding` / `carve_left_panel` / `carve_right_panel`, `compute_virtual_grid` (O(1), `f64` precision for 1M+ rows) + `grid_cell_rect` / `fit_columns` / `scrollbar_thumb`, `Spring` + 5 easing functions.
- **`packages/engine/ui` (Tier 3, `5,447` impl lines, `2` `@budget` tests):** `UiInstance` (`40 B`, `@repr(C)`), 5 Z-layers (`LAYER_BG..LAYER_TOOLTIP`), `MAX_CLIPS = 32`, 8 `FLAG_*` bits (`GLYPH`, `BORDER`, `KIT_TEX`, `ITEM_TEX`, `GRADIENT_V`, `SHADOW`, `TILED`, `COOLDOWN` radial sweep), GLSL 330 core single-pass instanced shader (`uFont`, `uKit`, `uItem`, `uClips[32]`), runtime Minecraft `ascii.png` and `nonlatin_european.png` ingestion (`117` glyphs, per-glyph advances), owned `2048x2048` `uItem` atlas (`256` fixed `64x64` icon slots in top-left `1024x1024` + dual shelf allocator `shelf_a`/`shelf_b` for sprites up to `2048x1024`), `draw_sprite_subrect`, `draw_nine_slice`, `draw_tiled_rect`, `draw_gradient_rect`, `draw_shadow`, `draw_rich_text`, `item_slot` (with `hovered_ingredient`), deferred `begin_tooltip`/`end_tooltip`, `begin_frame_logical`, `UiNode` + `encode_tree_json`, `LiveUi` layer implementing `marrow.Ui` (8 quick widgets + 12 primitives).
- **`kits/vanilla` (Tier 4, `caps: []`, `1,949` impl lines):** `VanillaTheme`, `container_panel` (auto-registers exclusion), `mc_button`, `mc_tab`, `mc_tab_side`, `mc_checkbox`, `mc_slot`, `mc_player_inventory`, `mc_progress_arrow`, `mc_burn_flame`, `mc_tank_gauge`, `mc_energy_bar`, `mc_side_config_cube`, `mc_redstone_button`, `mc_tooltip`, `mc_top_hover_bar`, `mc_scrollbar`, `mc_list_well`, `mc_list_row`.
- **`kits/studio` (Tier 4, `caps: []`, `1,993` impl lines):** `StudioTheme`, `recessed_well`, `checkbox`, `bevel_button`, `drawer`, `capsule`, `row_item`, `tab_bar`, `search_field`, `status_pill`, `sparkline_bars`, `share_bar`, `palette_modal`, `mod_list_view`, `keycap`.
- **Adjacent reusable packages:** `packages/core/text` (`TextEditor` with 32-step history/selection, `wrap_widths`, `parse_legacy`, `TrigramIndex`, `parse_mc_lang_json`), `packages/core/expr` (bounded math VM), `packages/game/net` (`BitWriter`, `BitReader` with `write_quant_f32`/`write_var_u32`/`write_str`, `DirtyFields` 256-bit mask, `PacketRouter` + `RateBucket`), and stdlib `std.json.Cursor` (already used in `packages/agent/launcher/meta.blood`).
- **Ported mod UI footprint (motivating the refactor):**

| Mod | `gui.blood` lines | `gui_atlas_map.blood` lines | `kit_vanilla.*` calls |
|---|---:|---:|---:|
| `mods/mekanism` | 3,847 | 1,449 | 250 |
| `mods/refinedstorage` | 3,721 | 1,674 | 212 |
| `mods/jei` | 3,590 | 2,409 | 170 |
| `mods/enderio` | 3,037 | 1,486 | 200 |
| `mods/laserio` | 2,347 | (none) | 107 |
| **Total** | **16,542** | **7,018** | **939** |

### 4.2 Feature Gap Matrix

| Capability | Existing Marrow | Missing / Concrete Gap |
|---|---|---|
| Flexbox + wrapping + snapping | `layout.LayoutTree` (complete) | None for core flex; needs `collapse_disabled` convenience and fluent wrapper |
| Relative edge constraints (`left_rel`, `right`, `anchor`, `cover_children`, `decoration`) | `layout.split_*`, `place_anchored` only | No `AxisConstraint` / `Constraint` solver in `layout` |
| 2D `Grid` (uniform and auto-sized) | `compute_virtual_grid`, `grid_cell_rect` | No heterogeneous-cell row/col sizing or ASCII matrix builder |
| Stateful `ScrollArea` (X/Y, spring, thumb drag) | `scrollbar_thumb`, `Spring`, `scroll_y` | No `ScrollState`, no `scroll_x` on `UiContext`, no wheel edge-cancel |
| `Paged` switcher | Manual `match page` + `mc_tab` | No reusable `Paged` helper or tab-strip binding |
| `Popup` stack + modal occlusion | `LAYER_POPOVER` resets clip to `0` | **Real gap in `ui/lib.blood`:** `is_hovered` only checks active clip, with **no previous-frame hit-blocker list**; clicks on `LAYER_BASE` still pass through beneath an open popup unless manually gated |
| `Draggable` panels and drag-and-drop | `LAYER_DRAG`, `active_id` | No `DragState` (panel dragging + viewport clamp) or `DragPayload` (item/fluid ghost drop) |
| Input completeness | `mouse_x/y`, `mouse_down`, `mouse_clicked`, `right/double`, `shift_down`, `scroll_y` | Missing `mouse_released`, `scroll_x`, `ctrl_down`, `alt_down`, and live key/char event ring (`Ui.input` currently updates only via `inject_text`, not live `text.TextEditor` typing) |
| Composable `Drawable` | Separate `draw_nine_slice`, `draw_sprite_subrect`, `draw_tiled_rect`, `SurfaceStyle` | No unified `@derive(Copy)` `Drawable` enum (`Color`, `NineSlice`, `Sprite`, `Tiled`, `Item`, `Fluid`, `Stack`) |
| `Progress` (linear + radial + pixel-stepped) | `mc_progress_arrow`, `mc_burn_flame`, `FLAG_COOLDOWN` in shader | No generic `Progress` widget for `Left`/`Right`/`Up`/`Down`/`CircularCw` with arbitrary sprite subrect |
| `RichTooltip` (dwell, auto-flip, inline icons) | `begin_tooltip` / `end_tooltip`, `layout.place_tooltip`, `hover_ms` | `begin_tooltip` anchors only to pointer and accepts text lines only (no parent-rect `Above`/`Below`/`Vertical`/`Horizontal` flip, no dwell timer check, no inline icon drawable) |
| `CycleButton`, `Slider` stoppers, math `TextField` | `mc_redstone_button` (hardcoded 3 states), `ui.slider` (continuous), `ui.input` | No generic `CycleButton`, discrete slider snap stoppers, or `TextField` wired to `text.TextEditor` + `expr` |
| `SlotGroup` shift-click router | `mc_slot`, `mc_player_inventory`, `SlotAction.QuickMove` | No shared priority-based quick-move router across slot groups |
| Typed UI sync + replay safety | `net.BitWriter`/`BitReader`, `DirtyFields`, `PacketRouter` | No `SyncSchema`, typed field handles, `schema_hash`, `screen_rev`, or `C2SPolicy` envelope |
| JSON theme overrides + inheritance | `decode_theme_bcfg` (flat tokens only) | No `std.json.Cursor` `themes.json` loader, `"parent"` DAG + cycle check, per-screen mapping, per-widget `WidgetThemeKey` overrides, or `theme_gen` reload trigger |
| `Rect` unification | Separate `marrow.Rect` and `layout.Rect` | Avoid adding a third `Rect`; add a 1-line `to_marrow` / `to_layout` adapter (or alias later) |
| `marrow.Ui` sprite parity | `draw_sprite_subrect` / `queue_sprite_rgba8` / `draw_rich_text` live on Tier-3 `ui` only | Mods must import both `marrow` and `ui` until optional `Ui` methods expose packed sprites |
| `F3+U` debug bounds overlay | `encode_tree_json` (`GET /tree`) | No in-game outline/constraint/slot-priority overlay or `POST /act` debug toggle |

### 4.3 Package Placement (Strict DAG: `Tier(dep) < Tier(pkg)`)

From `cli/cmd_new_check.blood::package_tier`:
- **Tier 0:** `theme`, `text`, `expr`, `wire`, `math`, `sys`, ...
- **Tier 1:** `layout`, `net`, ...
- **Tier 2:** `marrow`, `storage`, `gpu`, ...
- **Tier 3:** `ui`
- **Tier 4:** `kit_vanilla`, `kit_studio`, `agent`, `cli`
- **Tier 5:** `mods/*` (all 5 ported mods)

**Recommended layout (zero new tiers required):**
1. **Extend Tier-0 `packages/engine/theme` (`caps: []`):** add `json.blood` (`ThemeOverride`, `themes.json` loader via `std.json.Cursor`, parent DAG sort, `WidgetThemeKey`).
2. **Extend Tier-1 `packages/engine/layout` (`caps: []`):** add `constraint.blood` (`AxisConstraint`, `Constraint`, `resolve_constraint`) and `scroll.blood` (`ScrollState`, `GridMetrics`).
3. **Extend Tier-1 `packages/game/net` (`caps: []`):** add `ui_sync.blood` (`SyncSchema`, `SyncState`, typed field handles, delta codec, `screen_rev` check). Keeping sync at Tier 1 lets headless dedicated servers validate UI packets with zero GPU or UI dependency.
4. **Extend Tier-3 `packages/engine/ui`:** add minimal engine primitives only: previous-frame `hit_blockers: [marrow.Rect; 16]`, `scroll_x` / `mouse_released` / `ctrl_down` / `alt_down` + fixed key/char ring, `DragPayload`, and `debug.blood` overlay draw helper.
5. **Superseded (`5df8a51`):** The standalone `mui` package originally placed here was deleted and folded into `packages/engine/layout` (Tier 2 in the current `Tier 0..7` DAG) and `kits/vanilla` (Tier 5). *(Historical tier snapshot at `161bba4` above reflects the earlier 7-tier layout; see `MARROW_ARCHITECTURE.md` Section 1.3 for current `Tier 0..7` placement.)*

---

## 5. Concrete 3-Phase Blood API Blueprint

All new public items follow `site/docs/specs/MARROW_ARCHITECTURE.md` Section 0 (`blood 0.0.12` + `0.0.13` portability): no `let mut`, no `/* */`, no `as`, no `@derive(Clone)`, explicit `pub`/`priv` on every top-level item and struct field, no `self` receiver name, dot-prefixed enum variants, no stored closures in structs, and `@budget(max_heap_allocs: 0)` placed on `priv` test wrappers. All default in-game widgets keep `radius_px = 0`, integer pixel snapping, stepped 9-slice bevels, recessed inset wells, and hard `1px` drop shadows (no web-style rounded cards).

### 5.1 Phase 1: Layout, Drawables, Controls, and `SlotGroup` Router

**Packages:** `layout` (Tier 1), `ui` (Tier 3 minimal input/occlusion), `mui` (Tier 4, `caps: []`).

1. **`Constraint` (`packages/engine/layout/constraint.blood`):**
   - `pub struct AxisUnit { pub mode: LenMode, pub val: f32, pub anchor: f32, pub offset: f32 }`
   - `pub struct Constraint` holds `x_a`, `x_b`, `y_a`, `y_b` (`AxisSlot`: `None`, `Start`, `End`, `Size`), `min_w/max_w`, `min_h/max_h`, `cover_w/cover_h: bool`, `expanded: bool`, `decoration: bool`, `relative_to_screen: bool`.
   - Pure value-returning helpers: `.left(px)`, `.left_rel(f)`, `.right(px)`, `.right_rel(f)`, `.top(px)`, `.bottom(px)`, `.center()`, `.center_x()`, `.center_y()`, `.size(w, h)`, `.size_rel(fw, fh)`, `.cover_children()`, `.expanded()`, `.decoration()`, `.relative_to_screen()`.
   - Single-pass `resolve_constraint(c: Constraint, parent: Rect, screen: Rect, intrinsic_w: f32, intrinsic_h: f32) -> Rect` (0 heap allocations, deterministic pixel snap, zero retry loops).
2. **`Flex` and `Grid` (`mui/layout_ext.blood`):**
   - `row()`, `col()` thin builders backed by a reused `layout.LayoutTree` inside `mui.MuiFrame`, exposing `.gap(px)`, `.pad(e)`, `.justify(j)`, `.align(a)`, `.wrap(b)`, `.collapse_disabled(b)`.
   - `grid(cols)` and `virtual_grid(state, count, cell_w, cell_h, gap)` wrapping `layout.compute_virtual_grid` plus an ASCII `slot_matrix(rows, origin)` helper returning slot rects (no closures stored; returns slot index per key character).
3. **`ScrollArea`, `Paged`, `Popup`, `Draggable` (`mui/containers.blood`):**
   - `ScrollState` (`offset_x/y`, `target_x/y`, `spring_x/y`, `dragging_axis: u8`, `scroll_speed: f32`, `cancel_edge: bool`). Uses `ui.push_clip` / `ui.pop_clip` and `layout.scrollbar_thumb`.
   - `Paged` wraps caller-owned `page: u16` with `page_count: u16`; returns `bool` on page change.
   - `PopupState` (`open: bool`, `modal: bool`, `close_on_outside: bool`, `drag: DragState`) pushed onto `LAYER_POPOVER` (up to `8` stacked). Pushes its rect into `ui`'s next-frame `hit_blockers` (and full viewport when `modal == true`) so lower layers never receive ghost clicks; registers a HUD exclusion rect automatically; closes on `Escape`.
   - `DragState` (`dx: f32`, `dy: f32`, `dragging: bool`, `grab_x: f32`, `grab_y: f32`) clamped inside the screen rect on every frame.
4. **`Drawable` (`mui/drawable.blood`):**
   - `@derive(Copy, Eq)` value enum (`None`, `Color { rgba }`, `Border { rgba, px }`, `GradientV { top, bottom }`, `NineSlice { sprite_id, tint }`, `Sprite { key, sx, sy, sw, sh, tint }`, `Tiled { sprite_id, tile_w, tile_h, scroll_y, tint }`, `Item { key, count }`, `Fluid { sprite_id, tint, fill01 }`, `Stack { a_idx, b_idx, c_idx }` referencing a fixed frame-local scratch array of `Drawable` so stacking stays `Copy` with zero heap allocation).
5. **Controls and `Tooltip` (`mui/widgets.blood`):**
   - `cycle_button(id, val, count, icons, r) -> u8`, `toggle_button(id, on, invert, r) -> bool`, `slider(id, val, lo, hi, step, r) -> f32`.
   - `progress(id, frac01, dir, empty, full, step_px, r)` where `dir: ProgressDir` (`Right`, `Left`, `Up`, `Down`, `CircularCw`). Quantizes `frac01` to texture pixels when `step_px == true`; linear uses `ui.draw_sprite_subrect`; `CircularCw` uses `FLAG_COOLDOWN`.
   - `text_field(id, mut ed: text.TextEditor, r) -> bool` driven by `ui`'s live key/char ring; `number_field(id, mut ed, min, max, fallback, r) -> NumberResult` using `packages/core/expr` for bounded math expressions (`64*3`, `2k`).
   - `tooltip(parent_r, pos: TooltipPos, delay_ms: u32, title, lines, icon: Drawable)` honoring `Interaction.hover_ms >= delay_ms`, flipping via `layout.place_tooltip`, rendered on `LAYER_TOOLTIP`.
6. **`SlotGroup` Shift-Click Router (`mui/slot_group.blood`):**
   - `pub const PRIO_PLAYER: i16 = 0i16`, `pub const PRIO_MACHINE: i16 = 100i16`.
   - `@derive(Copy, Eq) pub struct SlotGroupDef { pub id: u8, pub start: u16, pub count: u16, pub cols: u8, pub priority: i16, pub allow_shift: bool, pub allow_insert: bool, pub allow_extract: bool }`.
   - `route_quick_move(groups: [SlotGroupDef], from_slot: u16, mut stacks: [SlotStack], max_stack: i64) -> QuickMoveResult`: verifies source `allow_shift && allow_extract`, skips source group, iterates destination groups sorted by descending `priority` (ascending `id` tie-break) in two passes (pass 1: merge into matching non-full stacks; pass 2: fill empty slots). Pure `caps: []`, `@budget(max_heap_allocs: 0)`.

**Phase 1 Exit Gate:** Unit + property tests in `layout`, `ui`, and `mui` (`@budget(max_heap_allocs: 0)` on `priv` wrappers for `resolve_constraint`, `route_quick_move`, `Drawable` emit, and `Popup` hit blocking); `SimHost` test verifying modal popup blocks underlying clicks and `UiNode` tree stays deterministic.

---

### 5.2 Phase 2: Typed `SyncSchema`, Delta Wire Protocol, and JEI Integration

**Packages:** `net` (Tier 1, `ui_sync.blood`), `ui` (Tier 3 `DragPayload`), `mui` (Tier 4 bindings).

1. **Monomorphic Typed Field Handles (`net/ui_sync.blood`):**
   - Because Marrow's Blood `0.0.12`/`0.0.13` codebase uses concrete structs (no generic user structs or `PhantomData`), conceptual `SyncId<T>` is realized as distinct, zero-cost, 2-byte `@derive(Copy, Eq)` handle structs: `BoolKey`, `I64Key`, `F32Key`, `StrKey`, `ItemKey`, `FluidKey`, `EnergyKey` (each `{ pub idx: u8 }`, up to `256` fields matching `net.DIRTY_FIELD_COUNT`). Passing a `BoolKey` where an `F32Key` is expected is a **compile-time type error**.
2. **`SyncSchema` and `C2SPolicy`:**
   - `pub enum C2SPolicy { ServerOnly, PlayerWrite, PhantomFilter, ContainerClick }` (defaults to `ServerOnly`).
   - `pub enum SyncFieldKind { Bool, I64, F32Quant, Str, ItemSlot, FluidSlot, EnergyBar }`.
   - `SyncSchema.new(screen_id: u16)` registers fields in a fixed order and computes `schema_hash: u64` (XXH64 over `screen_id` + `(kind, policy, max_bytes/quant)` sequence) via `finalize()`.
   - Both client and server call the exact same `build_schema()` function. On `S2C_OPEN`, the server sends `(screen_id, screen_rev, schema_hash, full_snapshot)`; if `schema_hash` differs, the client closes cleanly and logs a structured mismatch diagnostic.
3. **Wire Frame Format (`BitWriter` / `BitReader`):**
   - `S2C_DELTA`: `screen_id: u16` | `screen_rev: var_u32` | `word_mask: u4` (which of the 4 `u64` words of `net.DirtyFields` are non-zero) | active `u64` words | encoded values for set bits only (`Bool`: 1 bit, `I64`: `var_i64`, `F32Quant`: `write_quant_f32`, `Str`: `write_str(max_bytes)`, `ItemSlot`: `item_key + var_i64 + dur_u16`, `FluidSlot`: `fluid_id + var_i64 + var_i64 + phantom_bit`, `EnergyBar`: `stored + capacity + max_io`).
   - `C2S_WRITE`: `screen_id: u16` | `screen_rev: var_u32` | `field_idx: u8` | encoded payload (or `C2S_ACTION` with `action_id: u8` + compact typed arg).
   - **Mandatory server verification order (before decoding payload):**
     1. `net.PacketRouter.validate_inbound` (channel direction `DIR_C2S`, payload size, `RateBucket`).
     2. `session.active_screen_id == screen_id && session.active_screen_rev == screen_rev` (else drop stale/replayed packet).
     3. `can_interact` (player alive, dimension match, squared distance `<= max_range_sq`, chunk loaded, optional block-entity owner check).
     4. `field.policy != C2SPolicy.ServerOnly` (else drop and increment security counter).
     5. Decode with bounded `max_bytes` / range clamp; reject malformed `NetError` without panicking.
4. **JEI Ghost-Ingredient Drops and Exclusion Areas:**
   - `@derive(Copy, Eq) pub struct DragPayload { pub kind: u8, pub id: u64, pub amount: i64, pub ghost: bool }` (`kind`: `0` none, `1` item, `2` fluid).
   - `jei` starts a ghost drag from its ingredient grid; `ui` renders the payload on `LAYER_DRAG`.
   - `mui.ghost_slot(id, current_id, accept_mask, r) -> Option<DragPayload>` accepts drops on `mouse_released` and emits a typed `PhantomFilter` `C2S_WRITE` (never mutating real inventory).
   - Every `mui.Screen` and open `mui.Popup` calls `ui.register_exclusion` automatically so `jei` calls `layout.carve_right_panel` around them with zero per-mod boilerplate.

**Phase 2 Exit Gate:** Property/fuzz tests for `S2C_DELTA` / `C2S_WRITE` round-trips, truncated packets, wrong `schema_hash`, stale `screen_rev`, `ServerOnly` rejection, out-of-range rejection, and rate-bucket throttling. E2E test dragging a JEI ghost ingredient into a filter slot and confirming `GET /tree` updates without mutating server inventory.

---

### 5.3 Phase 3: Declarative `ThemeOverride` JSON, `F3+U` Debug Overlay, and Rollout

**Packages:** `theme` (Tier 0, `json.blood`), `ui` (Tier 3, `debug.blood`), `mui`, `agent`, `runtime`, `mods/*`.

1. **JSON Resource-Pack `ThemeOverride` (`packages/engine/theme/json.blood`):**
   - Parsed with `std.json.Cursor` (zero external deps; coexists with `decode_theme_bcfg`).
   - Discovery: `assets/<ns>/marrow_themes.json` loaded through `.clot` `ASSET_VFS` (`QUERY_ASSET_BYTES = 5`) and active resource-pack overlays.
   - Schema: theme name -> resource path (`"copper_dark": "mypack:copper_dark"`), `"screens"` map (`"mekanism:crusher": "copper_dark"`), per-theme file with `"parent"`, `"tokens"` (subset of `ThemeTokens`), `"widgets"` (per `WidgetThemeKey`: `panel`, `slot`, `button`, `tab`, `scrollbar`, `textfield`, `tooltip` with `idle`/`hover`/`disabled` tints and optional sprite IDs), and `"sprites"` (override paths uploaded via `queue_sprite_rgba8`).
   - Kahn topological sort resolves `"parent"` chains; cycles or missing parents emit a structured diagnostic and skip only the broken theme.
   - `theme_gen: u32` increments on resource-pack reload and `/marrow reload themes`.
2. **`F3+U` Live Widget-Bounds Debug Overlay (`packages/engine/ui/debug.blood`):**
   - Toggled in-game with `F3+U` (matching vanilla `F3+<key>` conventions instead of `Ctrl+Shift+Alt+C`) or remotely via `POST /act {"type":"debug_ui","enabled":true}`.
   - Emits crisp `1px` integer borders on `LAYER_TOOLTIP` inside the existing single instanced draw call (zero extra GL calls).
   - HUD readout shows: hovered `UiNode.id` and `role`, bounds `(x, y, w, h)`, parent bounds, active `Constraint` summary, resolved `WidgetThemeKey`, `SlotGroup` id + priority (when hovering a slot), `clip_idx`, `layer`, `inst_count` (per-layer split), and logical pointer `(x, y)`.
3. **3-Version Parity and 5-Mod Migration Order:**
   - **Versions:** `1.21.1`, `26.1.2`, and `1.7.10` share the exact same `ui`/`layout`/`kit_vanilla` code via `ui.begin_frame_logical` on unified multi-release `host-core` (superseding legacy `host/agent17`; `1.7.10` cold-start `10/10` PNG captures and `marrow install --prism 1.7.10` are verified, with remaining world-join parity under `BLK-009`; zero Forge/Mixin/LWJGL3ify shim added).
   - **Mod migration order** (preserving existing `1:1` `gui_atlas_map.blood` sprites via `Drawable.Sprite`):
     1. `mods/laserio` (`2,347` lines) - proves `SlotGroup`, `Paged`, `CycleButton`, `ghost_slot`.
     2. `mods/enderio` (`3,037` lines) - proves `SyncSchema`, `Popup`, `FluidSlot`, `EnergyBar`.
     3. `mods/mekanism` (`3,847` lines) - proves `Flex`, `Grid`, `ScrollArea`, `Progress` across 3/5/7/9-lane factories.
     4. `mods/refinedstorage` (`3,721` lines) - proves `virtual_grid`, `TextField` + `TrigramIndex` search, `Popup`.
     5. `mods/jei` (`3,590` lines) - proves `ExclusionSet`, `DragPayload` source, `Paged` recipes.
   - **Per-mod verification:** `blood --db <temp> test`, headless `tests/e2e` (`/tree`, `/act`, `401`/`403`, `/screenshot` golden PNG diffs across `1.21.1` and `26.1.2`, then `1.7.10` post-`BLK-009`), and keeping `marrowmc.com` docs updated in the same milestone.

---

### 5.4 Idiomatic Blood Snippets (`0.0.12` / `0.0.13`)

#### A. Shared Typed Sync Schema (Client and Server)

```blood
namespace example_crusher

/// Typed field handles shared by client UI and authoritative server handler.
@derive(Copy, Eq)
pub struct CrusherKeys {
    pub progress: net.F32Key
    pub redstone: net.I64Key
    pub energy: net.EnergyKey
    pub coolant: net.FluidKey
    pub filter_item: net.ItemKey
    pub input_slot: net.ItemKey
    pub output_slot: net.ItemKey
}

/// Builds the Crusher sync schema once; both sides verify `schema.hash` on open.
pub fn build_crusher_schema() -> (net.SyncSchema, CrusherKeys) {
    let s: net.SyncSchema = net.SyncSchema.new(0x0104u16)
    let keys: CrusherKeys = CrusherKeys {
        progress: s.f32_quant(0.0f32, 1.0f32, 10u8, net.C2SPolicy.ServerOnly)
        redstone: s.i64_field(net.C2SPolicy.PlayerWrite)
        energy: s.energy_bar(net.C2SPolicy.ServerOnly)
        coolant: s.fluid_slot(false, net.C2SPolicy.ContainerClick)
        filter_item: s.item_slot(true, net.C2SPolicy.PhantomFilter)
        input_slot: s.item_slot(false, net.C2SPolicy.ContainerClick)
        output_slot: s.item_slot(false, net.C2SPolicy.ContainerClick)
    }
    s.finalize()
    (s, keys)
}
```

#### B. Full Modded Machine Screen (~30 Lines vs ~223+ Lines in ModularUI2 Java)

```blood
/// Draws a draggable Crusher screen with synced gauges, popup filter,
/// priority slot routing, tooltip, and player inventory.
pub fn draw_crusher(
    mut m: mui.MuiFrame,
    mut st: CrusherView,
    k: CrusherKeys,
    mut sync: net.SyncState,
) needs { marrow.Ui } {
    let win: mui.Box = m.panel("crusher", "Crusher", mui.size(176.0f32, 166.0f32).center())
        .draggable(mut st.win_drag)
    let body: mui.Box = win.col().pad_all(7.0f32).gap(4.0f32)
    let top: mui.Box = m.row_in(body, mui.size_rel(1.0f32, 0.0f32).height(58.0f32)).gap(6.0f32)
    m.energy_bar("energy", sync.get_energy(k.energy), top.take_left(14.0f32))
    m.tooltip_last(mui.TooltipPos.Horizontal, 0u32, st.energy_label)
    m.fluid_slot("coolant", sync.get_fluid(k.coolant), top.take_left(18.0f32))
    let tools: mui.Box = m.col_in(top, mui.right(20.0f32).fill_y()).gap(4.0f32)
    let cur_rs: u8 = sync.get_i64(k.redstone).to_u8()
    let next_rs: u8 = m.cycle_button("redstone", cur_rs, 3u8, RS_ICONS, tools.take_top(20.0f32))
    m.tooltip_last(mui.TooltipPos.Horizontal, 250u32, "Redstone Mode")
    if next_rs != cur_rs { sync.write_i64(k.redstone, next_rs.to_i64()) }
    if m.icon_button("cfg", theme.SPR_GEAR, tools.take_top(20.0f32)) { st.cfg_popup.open = true }
    let mid: mui.Box = m.row_in(top, mui.expanded().center_y().height(26.0f32)).gap(6.0f32)
    m.slot("in", sync.get_item(k.input_slot), GRP_IN, 0u16, mid.take_left(18.0f32))
    m.progress("prog", sync.get_f32(k.progress), mui.ProgressDir.Right, SPR_ARROW, true, mid.take_left(24.0f32))
    m.slot("out", sync.get_item(k.output_slot), GRP_OUT, 1u16, mid.take_left(26.0f32))
    m.slot_group("player", GRP_PLAYER, mui.bottom(0.0f32).center_x(), st.inv)
    let pop: mui.Popup = m.popup("cfg_pop", "Filter", mui.size(96.0f32, 56.0f32).center(), mut st.cfg_popup)
    if pop.is_open() {
        let slot_r: layout.Rect = pop.center_rect(18.0f32, 18.0f32)
        if m.ghost_slot("filter", sync.get_item(k.filter_item), mui.ACCEPT_ITEM, slot_r) is .Some(drop) {
            sync.write_item(k.filter_item, drop.id, 1i64)
        }
        pop.end()
    }
    win.end()
}
```

#### C. Root Service Provision and Zero-Alloc Budget Test Wrapper

```blood
/// Root callers bind `marrow.Ui` once; `SimHost` runs the same screen headless in < 10 ms.
priv fn run_crusher_frame(
    ui_shared: std.sync.Shared<std.sync.Mutex<ui.UiContext>>,
    mut st: CrusherView,
) {
    provide { ui.LiveUi(ui_shared) } {
        let frame: mui.MuiFrame = mui.MuiFrame.begin(ui_shared)
        draw_crusher(mut frame, mut st, st.keys, mut st.sync)
    }
}

@budget(max_heap_allocs: 0)
priv fn bench_constraint_zero_alloc(parent: layout.Rect, screen: layout.Rect) -> layout.Rect {
    let c: layout.Constraint = layout.constraint().left_rel(0.5f32).offset_x(-88.0f32).size(176.0f32, 166.0f32)
    layout.resolve_constraint(c, parent, screen, 0.0f32, 0.0f32)
}
```

#### D. Resource-Pack `ThemeOverride` JSON Example

```json
{
  "copper_dark": "mypack:copper_dark",
  "screens": {
    "mekanism:crusher": "copper_dark"
  }
}
```

```json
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