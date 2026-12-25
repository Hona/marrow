---
title: Your first custom UI
description: Compose a pixel-native Minecraft screen with marrow/layout, marrow/theme, and marrow/text, inspect its UI tree headlessly, and compare Light vs. Dark themes.
---

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

**Goal:** Build the **Ember Forge** control screen using `marrow/layout` (integer-snapped flex boxes), `marrow/theme` (declarative tokens), and `marrow/text` (compact unit badges). Open it headlessly with a keybind, inspect `/tree`, and switch `Light` ↔ `Dark` to compare both frames side by side.

> [!NOTE] Keep in-game UI native to Minecraft
> In-game UI stays snapped to the pixel grid (`GL_NEAREST`). Use 9-slice beveled panels (`#C6C6C6` light stone or `#2B2D32` dark slate), recessed inset wells for slots and lists, sharp beveled buttons, and a hard 1px drop shadow on dark panels. Text renders directly from Minecraft's own `ascii.png`, `nonlatin_european.png`, and `default.json` loaded from the active `ResourceManager` or running JAR (zero fake embedded fallback font). Avoid rounded web cards and pill switches.

## 1. Choose a kit style {#kits}

Shareable UI kits build directly on `marrow/theme`'s `KitStyle` and `ThemeMode` tokens so your mod matches the rest of the player's screen automatically:

| Kit package / style | Look & feel | Best for |
|---|---|---|
| kit_vanilla (marrow/kits/vanilla) | Classic Minecraft 9-slice beveled stone (`Light`) or dark slate (`Dark`), recessed wells, notched corners (`KitStyle.Vanilla`). | Default for machines, inventories, crafting screens, and survival HUDs. |
| kit_studio (marrow/kits/studio) | High-density dark charcoal palette with crisp edges and `HighContrast` option (`KitStyle.Studio`). | Optional technical monitors and developer overlays. |

## 2. Lay out the panel and resolve the theme {#code}

Call `tree.set_snap_pixels(true)` so every rectangle lands on an exact integer pixel at any `gui_scale`. Every widget emitted via `marrow.Ui` (or `kit_vanilla`'s `*_sdk` helpers below) is automatically exposed in `GET /tree`. For the minimal SDK v3 `marrow.Ui` HUD scaffold, see [Your first mod](first-mod.md) or browse the [ui package API](/api?pkg=ui).

```blood title=ember/ui.blood
namespace ember

/// Computes pixel-snapped bounds for the forge header and energy readout.
pub fn compute_forge_layout() -> (layout.Rect, layout.Rect, layout.Rect) {
    let tree = layout.LayoutTree.new()
    tree.set_snap_pixels(true)

    let root_st = layout.style_col()
    root_st.width = layout.len_px(176.0f32)
    root_st.height = layout.len_px(96.0f32)
    root_st.padding = layout.edges_all(8.0f32)
    root_st.gap = 6.0f32

    let row_st = layout.style_row()
    row_st.height = layout.len_px(20.0f32)

    let root = tree.add_node(root_st)
    let row_a = tree.add_node(row_st)
    let row_b = tree.add_node(row_st)
    tree.add_child(root, row_a)
    tree.add_child(root, row_b)
    tree.compute(root, 176.0f32, 96.0f32)
    (tree.rect_of(root), tree.rect_of(row_a), tree.rect_of(row_b))
}

/// Draws the Ember Forge screen using either `ThemeMode.Light` or `ThemeMode.Dark`.
pub fn draw_forge_screen(dark: bool, stored_energy: i64) -> bool needs { marrow.Ui } {
    let mode = if dark { theme.ThemeMode.Dark } else { theme.ThemeMode.Light }
    let tok = theme.resolve_theme(theme.KitStyle.Vanilla, mode)
    let th = kit_vanilla.VanillaTheme.from_mode(mode)
    let (panel_r, r_a, r_b) = compute_forge_layout()
    let box = marrow.rect(40.0f32, 40.0f32, panel_r.w, panel_r.h)

    kit_vanilla.container_panel_sdk(th, "ember:forge", "Ember Forge", box)
    let energy_lbl = text.format_energy_fe(stored_energy)
    let flags: u8 = if dark { marrow.GLYPH_FLAG_SHADOW } else { 0u8 }
    marrow.Ui.glyph_run("ember:energy", "Energy: ${energy_lbl}", 40.0f32 + r_a.x, 40.0f32 + r_a.y + 12.0f32, 0u8, 1.0f32, tok.text_primary, flags)
    let tog_r = marrow.rect(40.0f32 + r_b.x, 40.0f32 + r_b.y + 16.0f32, 120.0f32, 18.0f32)
    kit_vanilla.mc_toggle_sdk(th, "ember:dark", "Dark slate", dark, tog_r)
}
```

## 3. Toggle theme headlessly and inspect /tree {#inspect}

Press your keybind (`K`) via `marrow drive act`, print the semantic widget tree to confirm `ember:forge` and `ember:dark` exist, shoot the light stone frame, click the toggle by its stable ID, and shoot the dark slate frame.

```sh title=Terminal
marrow drive act '{"type":"key","key":"K"}'
marrow drive tree
marrow drive shot --stage ui -o forge-ui-light.png
marrow drive act '{"type":"click","id":"ember:dark"}'
marrow drive wait --frames 2
marrow drive shot --stage ui -o forge-ui-dark.png
```

:::compare
![Light stone](/media/docs/first-ui-compare-before.webp)

![Dark slate](/media/docs/first-ui-compare-after.webp)
:::

Same pixel-aligned Minecraft layout in light stone and dark slate.

## 4. Keyboard focus and Tab order {#focus}

While a screen is open, enabled buttons, toggles, checkboxes, cycle buttons, tabs, list rows, and slots automatically join the same draw-order `Tab` / `Shift+Tab` focus order as text fields.

- **Move focus:** `Tab` and `Shift+Tab` walk visible, enabled controls in draw order and wrap at both ends. Disabled controls, empty IDs, clipped-out rows, and drag/tooltip-layer widgets are skipped.
- **Activate:** `Enter`, keypad `Enter`, or `Space` presses the focused button, toggle, tab, or slot on the initial key press (held-key auto-repeats are ignored). Holding `Shift` while activating a focused slot emits `SlotAction.QuickMove`.
- **Focus outline:** The focused control draws a crisp, pixel-snapped `1px` (`0px` radius) outline using the active theme's `border_focus` token and reports `focused: true` in `GET /tree`. Mouse clicks do not attach focus outlines to non-text controls, and clicking outside clears focus.
- **Text fields:** Text fields keep their normal behavior (`Space` inserts a space, `Enter` submits, and the first `Escape` blurs the field).
- **Opt out or add custom widgets:** Direct `ui.UiContext` callers can pass `focusable: false` via `ui.button_ex`, `ui.toggle_ex`, `ui.tab_ex`, `ui.compact_button_ex`, `ui.list_row_styled_ex`, `ui.item_slot_ex`, `ui.slot_ex_focusable`, `ui.sense_ex`, `kit_vanilla.mc_button_ex` / `mc_checkbox_ex` / `mc_slot_ex`, or `kit_studio.bevel_button_ex` / `checkbox_ex`. Custom `UiContext` widgets can call `ui.step_focus` and `ui.draw_focus_outline`.
