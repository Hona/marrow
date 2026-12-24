# Marrow Design Bible

Authoritative visual and interaction guide for everything Marrow: in-game UI, `marrowmc.com` product pages, and the Marrow launcher.

## 1. Core Philosophy

**Minecraft's tactile pixel-art grammar, edited with Anomaly Design restraint.**

- **Not a 2012 fan site:** No dirt-block wallpapers, no neon `#55ff55` glow, no spinning 3D renders, no cluttered badge soup.
- **Not a generic SaaS template:** No rounded `8px` cards, no frosted-glass `backdrop-filter: blur`, no soft drop shadows, no pill toggles, no smooth browser-default form widgets.
- **One goal per screen:** Start with the fewest controls possible and be forced to add more. Tuck secondary details (hashes, JSON, file splits, extra form fields) behind quiet triggers.
- **Real media leads:** Keep chrome 85 to 95% neutral deepslate so actual Minecraft screenshots and videos carry the color.

## 2. Scope by Surface

| Surface | Style | Notes |
|---|---|---|
| **In-game UI** (mods, HUDs, drawers, machines) | Strict Minecraft native | `GL_NEAREST`, snapped to integer `gui_scale`, classic `#C6C6C6` light stone or dark deepslate, Mojangles only. |
| **Web product pages** (`/`, `/download`, `/changelog`, `/mods`, `/packs`, `/shaders`, `/submit`, `/playground`, `/404`, `TopNav`, `Footer`, `CommandPalette`, `InstallModal`) | Minecraft deepslate x Anomaly restraint | Shared tokens in `site/src/styles/minecraft-theme.css` and `site/src/styles/catalog.css`. |
| **Docs** (`/docs`, Bloodline) | Minecraft deepslate (dark) & warm light stone (light) | Framed by the exact SSR-rendered `TopNav` (injected by `site/scripts/prerender.tsx`, `Docs` active, `Search` wired to Bloodline's search dialog) above the docked sidebar, aligned to the shared `1120px` spine. Styled via `site/content/docs/marrow.css`; keeps all Bloodline effects. |
| **API** (`/api`) | Minecraft deepslate x Anomaly restraint | Styled via `site/src/styles/api-v2.css` inside `.cat-shell`. Mojangles headings/chrome, `Geist` doc prose, `Geist Mono` signatures/paths, `0px` bevels, icon-only copy buttons, zero blur. |
| **Marrow Launcher** | Matches web product + in-game grammar | Same neutral deepslate palette, `0px` corners, `2px` bevels, Mojangles UI text, one crimson primary CTA. |

## 3. Color Palette (Neutral Deepslate + One Accent)

Keep every neutral **strictly achromatic** (no cool-blue slate tint; blue-grey clashes with `#0c0c0c` obsidian). Never put a pure `#000000` void inside a raised panel.

| Token | Hex | Role |
|---|---|---|
| `--mc-outline` | `#060606` | `2px` outer pixel border on every panel, button, tab, slot, and dialog |
| `--mc-bg` | `#0c0c0c` | Page canvas (with subtle `32px` grid at `rgba(255,255,255,0.02)`) |
| `--mc-well` | `#141414` | Recessed inset well (lists, slots, code, screenshots) |
| `--mc-well-lo` / `--mc-well-hi` | `#090909` / `#383838` | `2px` top-left shadow / bottom-right rim of a recessed well |
| `--mc-panel` | `#222222` | Primary raised deepslate panel |
| `--mc-panel-hi` / `--mc-panel-lo` | `#3e3e3e` / `#121212` | `2px` top-left highlight / bottom-right shadow of a raised panel |
| `--mc-btn` / `--mc-btn-hover` | `#343434` / `#444444` | Secondary beveled stone button (hover adds `#f2f2ef` outer border) |
| `--mc-btn-hi` / `--mc-btn-lo` | `#5c5c5c` / `#1a1a1a` | `2px` button bevels (flip on `:active` to depress) |
| `--mc-red` / `--mc-red-hover` | `#b81d34` / `#cf253e` | **Single brand accent:** primary CTA only (Install, Play, Open in Marrow) |
| `--mc-red-hi` / `--mc-red-lo` | `#ea5269` / `#610c19` | Primary button bevels (`text-shadow: 2px 2px 0 #3f060f`) |
| `--mc-ink` / `--mc-ink-2` / `--mc-ink-3` | `#f2f2ef` / `#b5b5b0` / `#80807c` | Primary, secondary, and muted warm-bone ink |
| `--mc-ok` / `--mc-warn` / `--mc-danger` | `#6bd586` / `#f2cf76` / `#f17471` | Calm semantic status (never neon `#55ff55`) |

Add a whisper-quiet `4px` checkerboard stone grain (`repeating-conic-gradient(rgba(255,255,255,0.014) 0% 25%, transparent 0% 50%) 0 0 / 4px 4px`) on raised panels and buttons so they feel like stone, not flat plastic.

## 4. Pixel Grid & Geometry

- **Zero border radius:** `border-radius: 0` on every box, button, input, tab, tag, tooltip, slider, image frame, and modal.
- **Pixel unit:** `2px` for outer outlines and 9-slice bevels.
- **Spacing grid:** Multiples of `4px` (`4`, `8`, `12`, `16`, `20`, `24`, `32`).
- **Icons:** Integer-grid pixel SVGs with `shape-rendering="crispEdges"` (see `site/src/components/PixelIcons.tsx`), scaled at integer multiples (for example `16x16` -> `64px`).
- **Separators:** Use a `4px x 4px` square pixel dot or `·` between metadata items. Never use `/` or `|` between unrelated concepts.
- **No blur:** Modal backdrops use a flat `rgba(0, 0, 0, 0.74)` dim, matching Minecraft's paused/menu screen.

## 5. Typography

- **UI & display font: `Mojangles` Regular (`400`) only.**
  - Source: `site/public/fonts/minecraft.otf` (clean-room rendition by Idrees Hassan, `IdreesInc/Minecraft-Font`, SIL OFL 1.1; license kept at `site/public/fonts/minecraft-OFL.txt`).
  - **Never use `Mojangles` Bold (`700`) and always set `font-synthesis: none`.** Doubling vertical pixel strokes closes the counters in `M`, `m`, `w`, and `n` (turning `Mods` into `Hods` and `New look` into `Neu look`).
  - **Never apply negative `letter-spacing` to `Mojangles`.** Use `0` to `0.02em` so pixel glyphs never collide.
  - **Sizes:** Stick to crisp even sizes: `32px` (page `h1`), `24px` (section `h2` / stat), `20px` (pack/modal title), `16px` (card title / primary button / brand), `14px` (tabs / inputs / small buttons / nav / sliders), `12px` (labels / meta / tags / footer).
  - **Hard pixel drop shadows:** `3px 3px 0 #060606` on `32px+` headings, `2px 2px 0 #060606` on `16-24px` titles and buttons, `1px 1px 0 #060606` on `12-14px` labels. Never blur a text shadow.
- **Reading prose: `Geist` (antialiased).** Use for multi-sentence descriptions, subtitles, and paragraphs where long-form scan speed matters.
- **Code & commands: `Geist Mono`.** Strictly for code blocks, CLI commands, hashes, and file paths.
- **Sentence case everywhere.** No `ALL CAPS MONO` section headers.

## 6. The Seven Primitives

Do not invent an eighth container when one of these fits:

1. **Beveled Panel (`.mc-panel`):** `2px` `#060606` border, `2px` top-left `#3e3e3e` highlight, `2px` bottom-right `#121212` shadow, subtle stone grain.
2. **Recessed Well (`.mc-well`):** `2px` `#060606` border, inverted bevel (`#090909` top-left, `#383838` bottom-right). Put scrollable lists inside **one** well with flat borderless rows and a sharp rectangular hover fill (`#242424`).
3. **Beveled Button (`.mc-btn`, `.mc-btn-primary`):** Stone for secondary, Marrow crimson for the single primary action per view/card. Hover switches the `2px` outer border to `#f2f2ef` (classic Minecraft Java focus). Active flips the bevel and shifts content down `2px`.
4. **Stone Tab Strip (`.mc-tabs`, `.mc-tab`, `.tab`, `.dl-inline-tab`, `.code-tab`, `.tablist button`):** One consistent tab primitive across the entire site (matching `TopNav`). Equal-height (`32px` standalone, `26-28px` inside code bars), flush-left, `gap: 4px`, sitting `8px` above an unbroken `.mc-panel` (never notched into the panel's top bevel with `::after`). Inactive tabs are transparent (`2px solid transparent`, `#b5b5b0` ink, `#222222` + `#4a4a4a` on hover); the active tab is raised stone (`#343434`, `#060606` border, `#5c5c5c`/`#1a1a1a` bevel, `#ffffff` ink, `#f2f2ef` border on hover).
5. **Recessed Input & Pixel Select (`.mc-input`, `.mc-select`):** `#101010` fill, `2px solid #4d4d4d` (`#f2f2ef` on focus), `inset 2px 2px 0 #060606`. Selects use `appearance: none` with a `crispEdges` pixel down-arrow.
6. **Minecraft Options Slider (`.mc-slider`):** `36px` recessed dark track, `16px` raised stone thumb (`#4a4a4a`, `#787878` top-left, `#242424` bottom-right), and `Label: value` centered inside with a crisp `1px` dark pixel outline so text stays readable directly over the thumb. Pair enum options with a cycling beveled button (for example `Tonemap: ACES`).
7. **Jade/F3 Plate & Dialog (`.stage-label`, `.mc-modal`, `.cmd-dialog`):** Sharp `0px` overlay plates (`rgba(16, 12, 20, 0.9)`, `2px` `#060606` border, `1px` subtle inner rim) and beveled dialogs over a flat `rgba(0, 0, 0, 0.74)` dim.

## 6b. The Depth Law & State Grammar

**Single light source: top-left.** Every raised edge is bright on top/left and dark on bottom/right. Every recessed edge is dark on top/left and bright on bottom/right. Never invert a bar (for example, `.topnav` has a light top edge and dark bottom edge, never a bright bottom edge).

- **Raised on the canvas:** Anything sitting directly on `#0c0c0c` (`.mc-panel`, `.pack-plate`, `.shader-card`, `.home-pillar`, `.home-stat`, `.code-wrap`, `.stage-frame`) **always pops out**. Never place a recessed well directly on `#0c0c0c`, or its bright bottom-right rim floats like a stray L-bracket.
- **Recessed only inside stone:** A recessed well (`.mc-well`, `.mod-card`, `.pack-plate-thumb`, `.shader-card-stage`, `.detail-stage`, `.mc-slider`, `.cmd-list`) is carved **into** a raised panel. Use the `2px` border itself as the bevel (`border-color: #090909 #383838 #383838 #090909; box-shadow: none;`) with **no** extra outer black ring, matching real Minecraft inventory slots and avoiding a 4px black trench.
- **Unified text-box border:** All inputs, selects, checkboxes, and the nav search box share one `#4a4a4a` `2px` border (`#787878` hover, `#f2f2ef` focus, no asymmetric inner shadow), matching Minecraft Java's `EditBox`.
- **Directional dialog shadow:** Modals and `Ctrl K` cast `6px 6px 0 rgba(0, 0, 0, 0.55)` (down-right, matching the top-left light source), never a centered `0 16px 0` bar.

| State | Visual rule |
|---|---|
| **Rest (button / toggle)** | Raised bevel, `#060606` outer border. |
| **Hover (any control / card)** | `#f2f2ef` `2px` outer border + slightly lifted face. **Never** flip bevel direction on hover. |
| **Selected toggle / active nav** | Brighter raised stone (`#323232`-`#383838`, `#585858`-`#646464` top-left), `#060606` border, `#ffffff` text. **No** white border at rest (white is reserved for hover/focus/hotbar). |
| **Pressed (`:active`)** | Flip bevel (dark top-left, bright bottom-right, keeping crimson bevels on crimson buttons) and shift text down `2px`. |
| **Active tab** | Equal-height raised stone (`#343434`, `#5c5c5c`/`#1a1a1a` bevel, `#060606` border, `#ffffff` text); sits `8px` above an unbroken panel bevel with no `::after` notch. |
| **Selected media slot** | Hotbar frame: `2px solid #f2f2ef` outer border + `2px solid #060606` inset outline (`outline-offset: -4px`). |
| **Nested hover** | Never double-highlight a card and a button inside it. Use `:has(a:hover):not(:has(.mc-btn:hover))`, and on sliders highlight only the thumb, not the track. |

## 7. Layout & Media Rules

- **Never nest three bevels deep:** Inside a raised `.mc-panel`, child cards are **flat recessed slots** (like items inside a Creative inventory), never raised mini-panels wrapping another bordered box.
- **Zero orphan grid holes:** Match column counts to natural content (`4x2` / `2x4` for 8 mods, `2x2` for 4 shaders, horizontal Select-World plates for packs so 3 or 300 packs always look balanced).
- **Never smear text over busy screenshots:** Keep titles, summaries, and buttons in the panel below or beside the image instead of over a muddy dark gradient scrim.
- **Match intrinsic aspect ratios:** Keep `SplitCompare` containers at exact `16 / 9` so no dead bar appears beneath the image.
- **Crop out HUD clutter:** Frame compact card screenshots tightly on the subject to remove player hands, hotbars, hearts, and FPS overlays.
- **Never fake a screenshot:** If a library has no in-game screenshot yet (like `Echo`), render a crisp pixel-art icon inside a subtle recessed slot.
- **Never truncate card descriptions mid-sentence:** Give descriptions full card width or write shorter copy instead of cutting off with `...`.
- **Keep live previews visible while editing:** On builders like `/submit/?type=shader`, place the live preview above the controls so dragging a slider shows the change without scrolling.

## 8. Copy & Writing Rules

- **No em dashes (U+2014).**
- **One word over three** for buttons, tabs, and headers (`Submit`, `Play`, `Install`, `Mods`, `Clear`).
- **Plain human language** for players: say `Stays inside Minecraft` instead of `caps: []` or `CAP_FS`.
- **No fake numbers:** Never invent download counts, file sizes, or benchmark results.
- **Always explicit consent:** Never auto-install or auto-update. Label browser-only shader previews honestly as `Approximate browser preview`.

## 9. Iteration Log

- **v1 (2026-12-24):** Established neutral deepslate palette (replacing cool-blue slate to match `#0c0c0c`), banned `Mojangles` Bold `700` after `M`/`m`/`w`/`n` counter collapse, added the `::after` fused-tab bevel-cover rule, flattened `/mods/` cards from 3 nested bevels to recessed inventory slots, switched `/packs/` from scrim-covered hero cards to Select-World horizontal plates, added Minecraft Options-style sliders on `/submit/?type=shader`, and unified `TopNav`, `Footer`, `CommandPalette`, `HomePage`, `PlaygroundPage`, and `NotFoundPage`.
- **v1.1 (2026-12-24):** Added two width and accent rules after visual review:
  - **Account for Mojangles width (~15% wider than Geist):** Collapse `.nav-search` to a `30x30` icon-only recessed button at `<= 960px` and hide duplicate social icons (already in the footer) at `<= 680px` so nav items never collide.
  - **Reserve crimson strictly for primary CTAs:** Active nav links use a depressed neutral deepslate slot (inverted bevel), and selected command-palette rows use a crisp `#f2f2ef` left pixel bar, never a red underline.
  - **Keep homepage grids compact at tablet widths:** `.home-pillars` stays `2x2` and `.home-stats` stays `3` columns down to `600px`.
- **v1.2 (2026-12-24):** Added the Depth Law and Unified State Grammar after inspecting real hover/focus/active screenshots: removed outer black trench on recessed wells (true 2px border-bevel slots), fixed backwards `.topnav` bottom bevel, converted standalone `.home-stat` and `.code-wrap` to raised panels, eliminated double white border when hovering `Play` inside `.pack-plate`, unified active nav and toggle tabs to raised stone (reserving `#f2f2ef` border strictly for hover/focus/hotbar), added missing crimson `:active` bevel on homepage primary buttons, and lifted `.code-bar` muted ink to `#a0a09a` for WCAG AA contrast.
- **v1.3 (2026-12-24):** Pinned the footer with a flex `#root` shell across all routes (fixing the floating footer on `/404`), added the `32px` pixel grid to `/404` and `/playground/`, flipped canvas-level `.mc-tag` from recessed to a raised mini-plate (Depth Law), added `10px` square beveled pixel scrollbars inside wells and code panes (no native OS arrows), squared the last 3 rounded elements on `/` and all `/playground/` toggles/segments, and swapped homepage arrows and copy icons to `PixelIcons.tsx`.
- **v1.4 (2026-12-24):** Aligned the Bloodline `/docs/` site (`site/content/docs/marrow.css`) to the Design Bible in both dark (neutral deepslate) and light (classic warm light stone, flat dark ink, no drop shadows) themes while preserving all Bloodline effects (WASM TOC drip, pixelated scroll-end burst with beveled `.wipe` button, sliding `2px` anchor tick, scroll-driven progress bar, and lightbox). Reordered `bloodline.md` sidebar links to match `TopNav` and added `Home | /`.
- **v1.5 (2026-12-24):** Replaced the distracting default OS page-level scrollbar across the entire site (including `/docs/` dark and light themes) with a quiet, `10px` square beveled stone scrollbar (`8px` inside nested wells/code panes, `#0c0c0c` track blending into the canvas, `#282828` resting thumb lifting to `#3d3d3d` on hover and `#525252` on drag, zero arrow buttons). Guarded Firefox's `scrollbar-width: thin` / `scrollbar-color` inside `@supports not selector(::-webkit-scrollbar)` so Chromium never falls back to the native OS bar.
- **v1.6 (2026-12-24):** Completed site-wide alignment and mobile cleanup: migrated `/api/` (`api-v2.css`, `ApiPage.tsx`) to neutral deepslate with `0px` bevels, `32px` pixel grid, `4x2` (`<= 960px`) / `2x4` (`<= 480px`) tier bar (ending mid-word clipping), zero blur on the mobile bar, flat tabular rail counts (no `999px` pills), icon-only copy buttons, neutral non-CTA tags, hidden redundant package tag inside single-package views, no orphan `+1 more` chip, and fixed `1 dep` pluralization. Collapsed `TopNav` into a beveled menu drawer at `<= 580px` (matching `/docs/` and fixing `390px` link collision and clipped `API` link), kept `.mc-tabs` on a single fused row at `<= 520px`, moved mobile hero trailer controls to top-right off the burned-in subtitles, fixed the squished `InstallModal` close button (`flex-shrink: 0`) and shortened its CTA to `Open in Marrow (preview)`, swapped `TopNav`/`CommandPalette`/`ApiPage` icons to `PixelIcons.tsx`, zeroed `--r-1..4` and removed cool-blue tints in `tokens.css`, fixed `.sharebar` radius and split-editor header alignment on `/playground/`, and reset `Mojangles` `font-weight: 400` on `.hero-trailer-btn` and `/docs/changelog/` `.entry > div > h3`.
- **v1.7 (2026-12-24):** Added the shared `TopNav` to every Bloodline `/docs/` page (SSR-rendered directly from `TopNav.tsx` via `entry-server.tsx` `renderTopNav` and injected in `prerender.tsx`, with `Docs` active, `Search Ctrl K` opening Bloodline's search dialog, and warm light-stone styling in light mode). Docked the docs sidebar cleanly below the `56px` header on the exact `1120px` spine (no logo straddling the sidebar border, `0px` header shift between `/mods/` and `/docs/`), removed duplicate sidebar logo, search box, and footer nav links (leaving a slim collapse + theme dock), and merged mobile `Guides` and `On this page` into one `42px` sticky sub-bar at `<= 767px`.
- **v1.8a (2026-12-24):** Replaced the notched, taller fused `.mc-tab` (whose `::after` strip and `border-bottom-color` miter created an asymmetric dark notch on the right corner of `.mc-panel` and a lopsided gap under the active label) with one unified Stone Tab Strip across the whole site (`.mc-tab`, `.home-root .tab`, `.dl-inline-tab`, `.home-root .code-tab`, `.pg-stack .whisper`, `.api-toolbar .tab`, `/docs/` `.tablist button`, and `TopNav`): equal height, flush-left, transparent inactive, raised `#343434` stone active, sitting `8px` above an unbroken panel bevel. Updated `.detail-rail.has-tabs-offset` from `34px` to `40px` to keep `/mods/<id>/` columns aligned.
- **v1.8 (2026-12-24):** Added the unified `/download/` page (`DownloadPage.tsx`, fed directly from `MarrowMC/registry/runtime.json` and `site/content/docs/changelog.md` highlights via `gen_registry.ts`): compact Select-World `Marrow Launcher` placeholder plate (`Coming soon`), fused-tab `Play` / `Build` / `Agent` quickstart with a recessed code well (Depth Law, no 3-deep bevels), one recessed-well expandable `Releases` list (latest expanded, single crimson CTA for the active OS, direct archives, `SHA256SUMS`, pinned install copy, inline highlights, and deep-links to `/docs/changelog/#...`), and a `Minecraft support` matrix. Added `Download` to `TopNav` (shifting collapse breakpoints to `1040px` / `780px` / `640px` in both `minecraft-theme.css` and `marrow.css`), plus `Download` and `Changelog` in `Footer` and `CommandPalette`.
- **v1.9 (2026-12-24):** Moved the changelog out of Bloodline `/docs/` into a standalone, spacious `/changelog/` page (`ChangelogPage.tsx`, backed by root `CHANGELOG.md` as the single source of truth for `/changelog/` and GitHub Releases, with `/docs/changelog/` redirecting and preserving `#hash`): `900px` centered two-column layout with sticky `180px` version/date rail, `640px` unboxed `Geist` reading column, `56px` entry spacing, muted PR/commit citations, and older releases' detailed sections folded behind `Show all N changes` (auto-expanded when linked by `#tag`). Ran a subtraction pass on `/download/`: centered `760px` spine, slimmed the `Marrow Launcher` plate to one line, moved flat `Windows / macOS / Linux` and `Prompt / MCP` tabs inside the recessed code bar (removing lead paragraphs and duplicate bevels), removed inline changelog walls/6-column headers/raw SDK hashes from `Versions`, collapsed the 3 archived Minecraft versions into one row, and kept muted ink at `>= #969690` for WCAG AA contrast.
- **v1.10 (2026-12-24):** Stripped `/download/` down to a `680px` spine with only the `Marrow Launcher` (`Coming soon`) plate, `CLI` / `Agent` quickstart box, flat unboxed hairline `Versions` rows (`Notes` and `Files`), and a one-line legacy-branch footnote (removed `ABI`/`JDK`/`Blood`/JAR/checksum clutter, `Build` tab, accordions, and the `Minecraft support` box).
- **v1.11 (2026-12-24):** Paired `scrollbar-gutter: stable` with `overflow-y: scroll` on `html` in both `site/src/styles/global.css` and `site/content/docs/marrow.css` (reset to `visible` in `@media print`). In Chromium with overlay scrollbars (including Helium 159), `scrollbar-gutter: stable` alone reserves `0px` on non-scrollable pages while `::-webkit-scrollbar { width: 10px }` forces a `10px` classic bar on scrollable pages, shifting centered layouts by `5px`. Also added `scrollbar-gutter: stable` and transparent inner tracks to `.api-rail`, `.cmd-list`, `.mc-modal-list`, `.agent-stage-nodes`, `.pg-textarea`, `.pg-stack .code-pre`, and `/docs/` `.search ul` / `.toc-mini ul`.
