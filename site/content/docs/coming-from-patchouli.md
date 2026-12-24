---
title: Coming from Patchouli
description: Move from Patchouli book.json, entry JSON, and formatting macros to ui.draw_rich_text, layout.PagedState, layout.ScrollState, kit_vanilla.mc_tooltip, marrow.WorldRead multiblock checks, MLOC localization, and fast native reload via marrow dev.
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

Patchouli solves a real problem: players need in-game manuals, multiblock diagrams, and item references without leaving Minecraft. Its trade-off is a parallel JSON language (`book.json`, category folders, entry JSONs, custom `$(...)` macros, and hand-duplicated multiblock pattern arrays) that can silently drift away from your actual Java machine code or break when you rename an entry ID.

In Marrow, your guidebook is a normal pixel-native screen built from `ui.draw_rich_text`, `layout.PagedState`, `layout.ScrollState`, and `kit_vanilla.mc_tooltip`. Prose lives in standard `lang/en_us.json` compiled into `.clot` `MLOC` tables, multiblock validation runs against the **exact same** `marrow.WorldRead` + `graph.MultiblockSolver` code your machine uses, and `marrow docs` keeps your external API reference generated from `///` comments. Best of all, `marrow dev` reloads your edits quickly on save (fast native reload via `marrow dev`; live E2E timing benchmark in progress) instead of forcing a full client restart.

> [!NOTE] Keep guide screens crisp and Minecraft-native
> `kit_vanilla` renders every panel, tab, scrollbar, and tooltip on the integer pixel grid (`GL_NEAREST`, `radius_px = 0`) with 9-slice stone or slate bevels and hard 1px drop shadows. Avoid smooth rounded web cards inside the game.

## At a glance {#patchouli-map}

| In Patchouli | In Marrow | Key difference |
|---|---|---|
| book.json (name, landing_text, macros) | Screen struct + `marrow.blood` + `en_us.json` (`MLOC`) | No `book.json` schema version drift or custom macro tables. |
| categories/\*.json and entries/\*.json | Typed Blood structs + `layout.PagedState` | Entry IDs and page counts are integers checked at compile time. |
| Overflowing page splits by hand | `layout.ScrollState` + `ui.push_clip` + `kit_vanilla.mc_scrollbar` | Pure zero-allocation scroll state clamped against `NaN` and `Inf`. |
| Formatting macros ($(item), $(br), $(#HEX)) | `ui.draw_rich_text` (`§` and `§x§R§R§G§G§B§B`) | Parsed via `text.parse_legacy`; wrapped with `text.wrap_mono` / `wrap_widths`. |
| Internal links ($(l:category/entry)) | `kit_vanilla.mc_button` calling `layout.PagedState.set` | Broken links become compile errors instead of runtime red error text. |
| Hover text and recipe tooltips | `kit_vanilla.mc_tooltip` / `mc_tooltip_themed` | Automatically clamps inside all four viewport edges. |
| multiblock pattern JSON (mapping + pattern) | `marrow.WorldRead` + `graph.MultiblockSolver` | One validator drives both the live machine and the guide check. |
| Localized book copies + external wiki | `.clot` `MLOC` (section 13) + `marrow docs --json` | Sorted binary locale table (`marrow.Assets.localize`) plus extracted `///` docs. |
| /reload or full client restart | `marrow dev` (fast native reload on save) | Tweak layout, text, or colors and view them live without closing Minecraft. |

## 1. From nested JSON trees to Blood and MLOC {#patchouli-files}

Instead of mirroring every category and locale across `data/<mod>/patchouli_books/<book>/en_us/...`, put your screen code in one Blood file and keep every translatable string inside `assets/<mod>/lang/en_us.json` (which fuses into the sorted binary `MLOC` table in `.clot` section 13, `SECT_LOCALIZATION`).

:::files
- `ember_guide/`
  - `marrow.blood` `side: .Client` (or `.Both`), `caps: [.Hud, .Input, .Assets, .WorldRead]`
  - `package.blood` Depends on `marrow`, `ui`, `layout`, `text`, `graph`, and `kit_vanilla`
  - `guide.blood` `GuideState` (`PagedState`, `ScrollState`), `draw_rich_text`, tooltips
  - `assets/ember/lang/en_us.json` Standard Minecraft lang JSON compiled into `MLOC`
:::

:::compare
```json label=Patchouli title=book.json
{
  "name": "item.ember.guide_book",
  "landing_text": "Learn how to smelt alloys and build the $(thing)Ember Kiln$().",
  "version": 1,
  "use_resource_pack": true,
  "show_progress": false,
  "macros": {
    "$(heat)": "$(#FF7A2F)"
  }
}
```

```json label=Marrow title=en_us.json
{
  "guide.ember.title": "§6§lEmber Field Manual",
  "guide.ember.intro.heading": "§eGetting Started",
  "guide.ember.intro.body": "Build the §x§F§F§7§A§2§FEmber Kiln§r to smelt alloys with zero ticking block entities.",
  "guide.ember.kiln.heading": "§eEmber Kiln Frame",
  "guide.ember.kiln.tip": "3x3x3 to 18x18x18 hollow frame"
}
```
:::

## 2. Rich text, paging, scrolling, and tooltips {#patchouli-pages}

Patchouli forces you to split long prose manually across separate `patchouli:text` page objects and wire `$(l:...)` link strings. In Marrow, `layout.PagedState` tracks the active chapter page (`new`, `set`, `next`, `prev`, `clamp`), while `layout.ScrollState` scrolls arbitrarily long entries inside a clipped `ui.push_clip` / `ui.pop_clip` region with `kit_vanilla.mc_scrollbar`. Render colored, bold, and shadowed glyphs with `ui.draw_rich_text`, and anchor hover notes with `kit_vanilla.mc_tooltip`.

:::compare
```json label=Patchouli title="entry JSON"
{
  "name": "Getting Started",
  "icon": "ember:ember_brick",
  "category": "ember:basics",
  "pages": [
    {
      "type": "patchouli:text",
      "text": "Start by crafting $(item)Ember Bricks$().$(br2)See $(l:ember:basics/kiln)Ember Kiln$() for the frame layout."
    },
    {
      "type": "patchouli:text",
      "text": "Keep a valve on any wall face to transfer fluids and heat."
    }
  ]
}
```

```blood label=Marrow
namespace ember_guide

/// Page index constants checked at compile time.
pub const PAGE_INTRO: u32 = 0u32
/// Page index for the Ember Kiln entry.
pub const PAGE_KILN: u32 = 1u32
/// Total pages in the Ember Field Manual.
pub const PAGE_COUNT: u32 = 2u32

/// Mutable view state kept across frames for the open guide screen.
@derive(Copy)
pub struct GuideState {
    /// Current page and total page count.
    pub pager: layout.PagedState
    /// Vertical scroll state for the active page body.
    pub scroll: layout.ScrollState
}

/// Creates initial guide state positioned on the intro page.
pub fn GuideState.new(content_h: f32, view_h: f32) -> GuideState {
    GuideState {
        pager: layout.PagedState.new(PAGE_COUNT)
        scroll: layout.ScrollState.new(content_h, view_h, 12.0f32)
    }
}

/// Draws the scrolled guide body, cross-link button, and hover tooltip.
pub fn draw_guide_page(
    mut ctx: ui.UiContext,
    mut st: GuideState,
    body_rect: marrow.Rect,
    heading: str,
    body_rich: str,
    hover_kiln: bool,
) needs { marrow.Input } {
    let th: kit_vanilla.VanillaTheme = kit_vanilla.VanillaTheme.light()
    let wheel_delta: f32 = marrow.Input.scroll_delta()
    if wheel_delta != 0.0f32 {
        layout.ScrollState.wheel(mut st.scroll, -wheel_delta)
    }

    let inner: marrow.Rect = kit_vanilla.mc_list_well(mut ctx, th, "guide_body", body_rect)
    let _depth: u8 = ui.push_clip(mut ctx, inner)
    let y0: f32 = inner.y + 6.0f32 - st.scroll.offset_y
    ui.draw_rich_text(mut ctx, heading, inner.x + 6.0f32, y0, 1.0f32, text.COLOR_BLACK, false)
    ui.draw_rich_text(mut ctx, body_rich, inner.x + 6.0f32, y0 + 14.0f32, 1.0f32, text.COLOR_BLACK, false)
    ui.pop_clip(mut ctx)

    let track: marrow.Rect = marrow.rect(body_rect.x + body_rect.w - 6.0f32, body_rect.y + 2.0f32, 4.0f32, body_rect.h - 4.0f32)
    kit_vanilla.mc_scrollbar(mut ctx, th, track, st.scroll.viewport_h, st.scroll.content_h, st.scroll.offset_y)

    let link_r: marrow.Rect = marrow.rect(body_rect.x, body_rect.y + body_rect.h + 6.0f32, 96.0f32, 20.0f32)
    if kit_vanilla.mc_button(mut ctx, th, "goto_kiln", "Ember Kiln", st.pager.page != PAGE_KILN, link_r) {
        layout.PagedState.set(mut st.pager, PAGE_KILN)
        st.scroll.offset_y = 0.0f32
    }

    if hover_kiln {
        let lines: [str; 2] = [
            "§73x3x3 to 18x18x18 hollow frame",
            "§8Click to open kiln checklist",
        ]
        kit_vanilla.mc_tooltip(mut ctx, "§6Ember Kiln", lines)
    }
}
```
:::

## 3. Multiblock validation without duplicated JSON {#patchouli-multiblock}

A Patchouli `multiblock` page stores an ASCII pattern array that only exists inside the book. When you change a machine's valid frame or valve rule in Java, the book quietly shows the wrong diagram until someone edits the JSON by hand. In Marrow, call the same `graph.MbSpec` and `graph.MultiblockSolver` backed by `marrow.WorldRead.get_block`. When a block is missing or misplaced, `graph.MbResult` returns the exact `err_code` and `(err_x, err_y, err_z)` coordinates to display right inside your guide or highlight in-world.

:::compare
```json label=Patchouli title="multiblock JSON"
{
  "type": "patchouli:multiblock",
  "name": "Ember Kiln",
  "multiblock": {
    "mapping": {
      "B": "ember:ember_brick",
      "0": "ember:kiln_controller"
    },
    "pattern": [
      ["BBB", "BBB", "BBB"],
      ["BBB", "B B", "B0B"],
      ["BBB", "BBB", "BBB"]
    ]
  }
}
```

```blood label=Marrow
namespace ember_guide

/// Validates a 3x3x3 hollow kiln frame directly from the live world.
pub fn check_kiln_in_world(
    dim: i32,
    ox: i32,
    oy: i32,
    oz: i32,
    brick_id: u32,
    controller_id: u32,
) -> graph.MbResult needs { marrow.WorldRead } {
    let roles: [u8; 27] = [graph.ROLE_EMPTY; 27]
    let ly: u32 = 0u32
    while ly < 3u32 {
        let lz: u32 = 0u32
        while lz < 3u32 {
            let lx: u32 = 0u32
            while lx < 3u32 {
                let state_id: u32 = marrow.WorldRead.get_block(
                    dim,
                    ox + lx.to_i32(),
                    oy + ly.to_i32(),
                    oz + lz.to_i32(),
                )
                let idx: u64 = graph.mb_index(lx, ly, lz, 3u32, 3u32)
                if state_id == controller_id {
                    roles[idx] = graph.ROLE_CONTROLLER
                } else if state_id == brick_id {
                    roles[idx] = graph.ROLE_FRAME
                }
                lx += 1u32
            }
            lz += 1u32
        }
        ly += 1u32
    }

    let spec: graph.MbSpec = graph.MbSpec.hollow_framed(3u32, 18u32)
    let solver: graph.MultiblockSolver = graph.MultiblockSolver.new()
    graph.MultiblockSolver.validate(
        mut solver,
        spec,
        ox, oy, oz,
        3u32, 3u32, 3u32,
        roles,
        ox, oy, oz,
    )
}
```
:::

## 4. MLOC localization, marrow docs, and live reload {#patchouli-l10n-reload}

Use `text.parse_mc_lang_json` (for `en_us.json`) and `text.parse_mc_lang_17` (for `1.7.10` `en_US.lang`) with `pack.ClotBuilder` to compile translations into a deterministic, sorted binary `MLOC` table in `.clot` section 13 (today `marrow fuse` copies raw `assets/` into section 4; automated `MLOC` emission during `marrow fuse` is in progress). At runtime, read entries with `marrow.Assets.localize(key_hash, mut out)` or inspect raw `MLOC` blobs with `text.locale_get` and `text.format_template`. For external API docs, run `marrow docs` to extract `///` comments straight into plain text or JSON. While editing your guide UI or copy, keep `marrow dev` running for fast native reload on save (live E2E timing benchmark in progress).

```sh title=Terminal
# Live-reload your guide UI and copy on save (fast native reload via marrow dev)
marrow dev ./ember_guide --game-dir ./run

# Extract /// API docs for your website or wiki as plain text or JSON
marrow docs --root ./ember_guide --json --out guide-api.json
marrow docs --root packages --symbol layout.PagedState
```

## 5. Migration checklist {#patchouli-checklist}

:::steps
1. **Move prose into standard lang JSON**

   Extract text from Patchouli entry JSONs into `assets/<mod>/lang/en_us.json` so `text.parse_mc_lang_json` (or `marrow fuse` once wired) compiles a sorted `MLOC` table. Swap `$(l)`/`$(#HEX)` macros for `§` and `§x§R§R§G§G§B§B` codes.

2. **Replace page files with PagedState and ScrollState**

   Use `layout.PagedState` for integer page indices and `layout.ScrollState` with `ui.push_clip` / `ui.pop_clip` and `kit_vanilla.mc_scrollbar` for long entries.

3. **Delete duplicated multiblock JSON patterns**

   Share one `graph.MbSpec` and `graph.MultiblockSolver` between your machine and your guide, reading live blocks with `marrow.WorldRead.get_block`.

4. **Iterate live with marrow dev and generate web docs**

   Run `marrow dev` for fast native reloads on save instead of restarting Minecraft, and run `marrow docs --json` to publish matching API docs.
:::
