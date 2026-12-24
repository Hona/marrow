# Landing Page & Scriptable Launch Trailer Plan

Status: Draft for sign-off (2026-12-24)
Scope: `marrowmc.com` (`site/`), `site/trailer/`, `site/scripts/build_trailer.ts`, `site/worker.mjs`, `site/public/_headers`
Worktree: `C:\Users\Lukem\code\worktrees\site-landing-trailer`

## 1. Objective & Two Audiences

**Single job of `marrowmc.com/`:** Prove in 5 seconds, with real shader-lit gameplay, that Marrow is a real standalone Minecraft mod loader worth playing or building on. Then route the visitor straight to **Play** or **Build**.

There are only two audiences:

1. **Players (use it):** Want to download mods, run them on vanilla Minecraft with great shaders, and see why Marrow beats juggling Forge, NeoForge, or Fabric.
2. **Builders (build on it):** Want to see why Marrow and Blood beat Java, NeoForge, and Fabric, compare real code, and ship a first mod fast.

Everything on the homepage that does not serve one of those two decisions gets cut or moved to `/docs/`.

## 2. Audit of the Current Landing Page

1. **Dead hero carousel (`site/src/components/HeroComparator.tsx`):** Cycles 4 static screenshots and 1 short 3 s clip on a 4.5 s timer. One slide even shows `"Static sample timings shown in the inspector."` It creates no excitement and hides that the game is alive.
2. **12 bloated sections (`site/src/pages/HomePage.tsx`):** `hero`, `benchmarks`, `mods`, `shaders`, `native-ui`, `ember-3d`, `gameplay` (4 huge unrolled drag-wipes), `agents`, `eras`, `compare-code`, `details`, `install`. It reads like an internal feature changelog instead of a product page.
3. **Unshaded, poorly staged factory media:** `factory-cross-mod-poster.webp` sits on a bare floating stone-brick slab in an empty void, with no shaders, an empty hotbar, a visible player hand, and Christmas-present chests (vanilla renders `minecraft:chest` as a gift box Dec 24 to Dec 26). Meanwhile `shader-bsl-marrow.webp` proves standalone Marrow already renders real BSL v10.1.1 volumetric clouds, shadows, and sunlit water cleanly.
4. **Misplaced benchmark lead:** Commit `239ec87c` retracted the stale `3,935 FPS` headline and replaced it with honest unified `bench-probe.jar` numbers (already live on `marrowmc.com`). On OpenGL `1.21.1`, Marrow + Vessel beats Vanilla, but trails the Sodium stack and Iris. Putting that chart directly under the hero leads with our weakest metric instead of our strongest verified wins. We must stay 100% honest and keep the FPS table visible, just below our real strengths and paired with the Vulkan/Metal `Renderpearl` direction.
5. **Stale version framing:** `ErasBeat` (`"1.7.10 to 26.1.2. One codebase."`) and `site/index.html` (`"higher frame rates"`, `"across 1.7.10, 1.21.1, and 26.1.2"`) conflict with the `VLatest` policy (`26.4.1` target; `1.7.10` frozen; `1.21.1` and `26.1.2` minimal maintenance). Note: `host/src` currently implements `1.7.10`, `1.21.1`, and `26.1.2` (not `26.4.1` yet), so every capture must label its real running version accurately.
6. **Builder-only install flow:** The primary hero CTA is `Your first mod`, and `InstallMatrix.tsx` mixes `marrow install --prism` with `marrow new my-mod && marrow test my-mod` and `marrow fuse --compile`. Players immediately hit `"Requires git, Blood, and JDK 25"`. Also, `MarrowMC/marrow` currently has zero published GitHub releases.
7. **Video delivery gaps:**
   - `site/public/_headers` only caches `/fonts/*` and `/assets/*`, not `/media/*`.
   - `site/worker.mjs` sets `Cache-Control: public, max-age=86400` and buffers the entire file with `assetRes.arrayBuffer()` on every `Range` request.
   - `site/wrangler.jsonc` sets `run_worker_first: ["/media/*.webm", "/media/*.mp4"]` (must also cover `/media/trailer/*.webm` and `/media/trailer/*.mp4` if nested).
   - No AV1 (`libsvtav1`) tier, no 720p mobile tier, no content-hashed immutable video URLs, and no `<link rel="preload" as="image" fetchpriority="high">` on the hero poster.

## 3. Why Marrow + Blood Beat Java, NeoForge, and Fabric

Every number below comes from `site/src/generated/receipts.ts`, `site/src/data/benchmarks.ts`, or `tests/bench/receipts/legacy_tax_audit.json`. Nothing is fabricated.

### For Players

| Problem on Java / NeoForge / Fabric | Marrow + Blood | Verified receipt / mechanism |
|---|---|---|
| Hundreds of loose and nested JARs, fragile Mixin stacks | One immutable, memory-mapped `.clot` modpack file | `Distantly Optimized`: 24 JARs, 179 nested JARs, 710 Mixin classes (40 configs). 5-mod NeoForge stack: 280 Mixin classes. Marrow: 0 Mixins, 1 `.clot` verified with BLAKE3-256 (`22.1 us`). |
| Slow pack assembly and bloated archives | Ahead-of-time packed `.clot` with fast lookup | 200-mod offline fuse: `0.631 ms`; warm boot/mmap: `56.1 us`; cold boot: `5.58 ms`; asset lookup: `12.26 ns`. 5-archive import (36,114 entries, 2,788 textures): `420.34 ms`, `56.1 MB` ZIP to `28.3 MB` `.clot`. |
| Any downloaded `.jar` can read your disk or network | Deny-by-default capability sandbox | Every mod starts with `caps: []`. Filesystem, network, world writes, and renderer access must be declared at compile time. |
| One buggy mod crashes the whole client or world | Automatic crash quarantine | A failing mod is isolated to its slot and quarantined after 3 traps in 60 seconds. |
| Late-game factory lag and GC stutter | Native machine code, zero-allocation SoA/CSR ticks | 10,000-machine transfer tick (7,500 edges): `35.56 us`, `0 B` allocated vs Java direct OOP `80.03 us` (`2.25x` slower) and Java HashMap `181.44 us` (`5.10x` slower, `180 KB/tick`). |
| Separate shader loader (Iris/OptiFine) and freeze-on-swap | Built-in Bloodstream shader engine on vanilla | Runs external GLSL packs (BSL, Bliss, MakeUp, Complementary) and 30 built-in presets from an unpaused in-game drawer (`B`) with zero Iris or Mixin. |
| Heavy loader footprint | Compact native core | `5.69 MiB` Win x64 core (`3.70 MiB` `marrow.dll` + JARs; `3.59 MiB` macOS `libmarrow.dylib`) vs NeoForge `14.84 MiB` (`2.61x` larger) and Fabric + API `6.10 MiB` (`1.07x`). |

### For Builders

| Pain on Java / NeoForge / Fabric | Marrow + Blood | Positioning guardrail |
|---|---|---|
| Gradle, Loom/ModDevGradle, ASM, Mixin, access wideners | One native `marrow` CLI and plain Blood packages | Zero Gradle, zero Mixin, zero ASM, zero reflection. |
| Slow edit-restart loop | `marrow dev` live code reload between frames | Frame as **built-in, editor-agnostic mod hot-reload with crash isolation** (do not claim Java cannot hot-reload; Java has IDE/JBR hotswap and `/reload`). New blocks/items still need a restart because vanilla registries freeze at startup. |
| Launching a full JVM and client just to test logic | JVM-free `marrow.SimHost` unit tests via `blood test` | Plus `@budget(max_heap_allocs: 0)` to guard hot paths at compile/test time. |
| Manual clicking to verify UI and gameplay | Built-in headless driver, MCP, and recorder | `marrow drive`, `marrow mcp`, `marrow record`, `marrow diff-png` work out of the box for CI and AI agents. |
| Fighting bespoke GUI libraries or raw GL | Native Minecraft-style pixel UI kits | `kit_vanilla` and `kit_studio`, integer-snapped to `gui_scale`, light stone and dark slate. |
| Hidden global state and split loader APIs | Explicit `needs { ... }` effects and strict DAG | One canonical SDK surface, standalone on unmodified vanilla Minecraft. |

### Honest Current FPS (OpenGL 1.21.1, Preliminary Unified Probe)

- **RTX 3080 Ti Laptop (1080p, RD 12, GL 4.6):** Vanilla `368.1` FPS, Marrow bare `364.1` (`-1.1%`), Marrow + Vessel MDI `482.8` (`+31.2%` vs Vanilla, `-71.1%` vs Sodium stack `1,672.5`).
- **Apple M4 Air (720p, RD 12, GL 4.1):** Vanilla `502.2` FPS, Marrow bare `454.3` (`-9.5%`), Marrow + Vessel `552.0` (`+9.9%` vs Vanilla, `-23.8%` vs Sodium stack `724.0`).
- **Apple M4 Air shaded (3/3 trials):** BSL v10.1.1 `63.8` vs Iris `117.1` (`-45.5%`); MakeUp 9.6b `82.7` vs Iris `160.5` (`-48.5%`).
- **Rule:** Never claim Marrow beats Sodium or Iris on FPS today. Show the table honestly under the `Live FPS` tab, and state that the next renderer targets Vulkan and native Metal on Mojang's `Renderpearl` (`GpuBackend`) for `VLatest`.

## 4. Landing Page Redesign (12 Sections -> 5)

### Structural Options Considered

| Option | Simplicity | Progressive disclosure | Co-located controls | Fewest primitives | Hierarchy & restraint | Verdict |
|---|---|---|---|---|---|---|
| **A. Two-track editorial (5 sections)** | Pass | Pass | Pass | Pass | Pass | **Pick.** Serves both audiences in one clean scroll with zero hidden SEO content. |
| B. Global `Play / Build` page switch | Pass | Fail | Pass | Fail | Pass | Hides half the value; curious players miss the Blood story. |
| C. Keep 12 sections, swap hero only | Fail | Fail | Pass | Fail | Fail | Keeps the bloated changelog scroll and unshaded media. |

### Chosen Layout (Option A)

Keep the existing `tokens.css` obsidian aesthetic (`#070707` canvas, `#f2f2ef` warm bone ink, `#dc1f3a` single crimson accent, `Geist` + `Geist Mono`, `2/4/6/8px` sharp-editorial radii).

1. **Hero + Launch Trailer (`#hero`)**
   - Headline: `Minecraft mods, built native.` (or keep `One mod loader. Built in Blood.`; pick during sign-off. recommendation: `One mod loader. Built in Blood.` with subhead `Standalone on vanilla Minecraft. Real shaders, one-file modpacks, zero Forge, Fabric, or Mixin.`).
   - Two CTAs, one per audience: `Play` (primary, jumps to `#install` on the Play tab) and `Build a mod` (secondary, `/docs/first-mod/`).
   - **Launch Trailer player (`HeroTrailer.tsx`, replaces `HeroComparator.tsx`):**
     - 16:9, 100% scale, full-brightness frame-0 WebP poster (preloaded, zero black flash).
     - Autoplays muted, inline, looping (respects `prefers-reduced-motion` and `Save-Data` by holding on the poster with a Play button).
     - Quiet hover-revealed corner controls: Play/Pause, Mute/Unmute (shown only when audio is muxed), Fullscreen.
     - Crisp **DOM-rendered synced caption** (not burned into the web video, so text stays sharp at any DPI, saves bitrate, and edits in 1 second without re-encoding).
     - **5 clickable chapter markers** below the frame (`World`, `Mods`, `Shaders`, `Build`, `Marrow`) synced to `video.currentTime`, with a thin crimson progress line. Clicking seeks directly to a forced IDR keyframe in under 50 ms.
     - Remove the `Coming from` strip from the hero (move it into Section 3, where builders actually look).

2. **Play: Real mods, shaders on (`#play`)**
   - Short lead: `Classic mods, rebuilt in Blood.` (Clearly labeled as unofficial MIT/CC0 ports, with real running MC version.)
   - Tight 2-column or 3-column grid of **6 shader-lit, 150%-zoomed cards** (Ender IO, Mekanism, Refined Storage 2, LaserIO, JEI, Bloodstream), reusing short lazy-loaded loops cut directly from the trailer's cached shots (zero duplicate capture work, zero floating void slabs, zero Christmas chests).
   - Below the grid: **3 crisp player outcomes** (no boxed card clutter, hairline-separated):
     - `One .clot file` (no nested JARs or Mixin conflicts, BLAKE3-verified)
     - `Safe by default` (`caps: []` sandbox, 3-in-60s crash quarantine)
     - `Shaders built in` (live unpaused drawer, no Iris)

3. **Build: Why Blood beats Java (`#build`)**
   - Short lead: `Less code. No Gradle. No Mixins.`
   - Interactive side-by-side code diff (`ComingFromCodeBeat.tsx`, tightened): `NeoForge`, `Fabric`, `Mixin` vs `Blood`.
   - Quiet inline `Coming from` migration links (`All 16 ->`) directly under the diff.
   - Below the diff: **4 crisp builder outcomes**:
     - `Live code reload` (`marrow dev`, editor-agnostic, state preserved)
     - `Tests without a JVM` (`marrow.SimHost` and `@budget(max_heap_allocs: 0)`)
     - `Native pixel UI` (`kit_vanilla` and `kit_studio`, snapped to `gui_scale`)
     - `Built for CI and agents` (`marrow drive`, `marrow mcp`, `marrow record`, `marrow diff-png`), with a single concise expandable or tabbed command preview instead of a separate giant section.

4. **Proof: Measured numbers (`#benchmarks`)**
   - Headline: `Measured, not guessed.`
   - Flat inline tab trigger (2 tabs, no stacked pill boxes):
     - `Simulation & pack` (default): 3-stat strip (`35.56 us` / `0 B` 10k-machine tick, `0.631 ms` 200-mod `.clot` pack, `0` Mixins vs `710`) + compact zero-library bar charts for the 10k-machine tick (Marrow vs Java OOP vs Java HashMap) and loader core size (Marrow vs Fabric + API vs NeoForge).
     - `Live FPS (1.21.1)`: existing honest `LiveBenchBeat` (unshaded RTX 3080 Ti and Apple M4, shaded BSL and MakeUp vs Iris) with a one-line note on preliminary unified-probe status and the Vulkan/Metal `Renderpearl` roadmap.

5. **Get started (`#install`)**
   - Split `InstallMatrix.tsx` into two clean audience tabs: **`Play`** and **`Build`**, plus OS auto-detect (`Windows`, `macOS`, `Linux`).
   - `Play` tab: only the install + Prism attach commands (no `marrow new`, no `marrow test`). Honest one-line note on current prerequisites until prebuilt GitHub releases ship.
   - `Build` tab: install -> `marrow new my-mod` -> `marrow test my-mod` -> `marrow dev`.
   - Drop `1.7.10` from the default homepage tab bar (keep it in `/docs/quickstart/` as frozen/legacy); default to the newest supported version with full mod/shader support, and flip to `26.4.1` once `host/src` lands it.

### What Gets Cut From `HomePage.tsx` (Moved/Kept in `/docs/`)

- `HeroComparator` (replaced by `HeroTrailer`)
- `ShaderWipeBeat` + `GlslCompilerBeat` (shaders now shine in the hero trailer + Bloodstream card; interactive wipe stays in `/docs/`)
- `NativeUiBeat` (shown live in the trailer + 1 builder pillar; full showcase stays in `/docs/`)
- `Ember3dBeat` (shown live in the trailer)
- `GameplaySwipesBeat` (4 huge unrolled drag-wipes; already live in the `/docs/first-*` guides)
- `AgentTreeBeat` (folded into the `Built for CI and agents` builder pillar + `/docs/`)
- `ErasBeat` (conflicts with `VLatest` policy)
- Duplicate `CORE_PILLARS` + `home-stats` (merged cleanly into Sections 2, 3, and 4)

## 5. The 42-Second Launch Trailer Script

- **Rule 1:** Always shaders on. Real standalone Marrow gameplay on unmodified vanilla Minecraft. Zero mockups, zero fake UIs, zero static placeholder timings.
- **Rule 2:** Frame 0 is 100% brightness (no fade from black) so the WebP poster matches frame 0 seamlessly.
- **Rule 3:** Real overworld seed `0x6D6172726F77` (ASCII `"marrow"`), never a flatworld or floating slab.
- **Rule 4:** Script-built coastal timber-and-deepslate workshop overlooking forest and ocean, using `minecraft:barrel` and mod storage blocks instead of `minecraft:chest` (avoids the Dec 24 to Dec 26 Christmas-present texture).
- **Rule 5:** Clean `F1` camera on cinematic shots; real in-game UI only on interaction shots (`04`, `05`, `07`).
- **Primary shaderpack:** `BSL v10.1.1` (verified clean on `shader-bsl-marrow.webp`), with `Bliss v2.1.2` as secondary candidate. Verify both on a 1-frame contact sheet with all 5 mods placed before shooting the full cut.
- **Target MC version for v1:** `1.21.1` (where the full 5-mod `pack.clot` and BSL shaders run together today). Because every shot is scripted, re-shoot on `26.4.1` once `VLatest` lands.

### Shot List (8 Shots, 5 Chapters, 42.0 s @ 30 fps = 1,260 frames)

| # | Shot ID | Time | Dur | Chapter | Camera / Action | Synced Web Caption |
|---|---|---|---|---|---|---|
| 1 | `01-hook-coast` | `0:00-0:06` | 6.0 s | `World` | Golden-hour `camera_sweep` gliding over sunlit forest and BSL water, cresting the ridge to reveal the coastal workshop and spinning Mekanism Wind Generator. | Standalone on vanilla Minecraft. Shaders on. |
| 2 | `02-factory-orbit` | `0:06-0:11` | 5.0 s | `Mods` | Smooth `orbit` around the live 5-mod workshop: Mekanism Wind + Heat Generator, Ender IO Alloy Smelter + Conduits, RS2 Controller/Disk Drive/Grid, LaserIO nodes, Ember Forge. | Five classic mods, rebuilt in Blood. |
| 3 | `03-laserio-closeup` | `0:11-0:14.5` | 3.5 s | `Mods` | Low, tight `camera_sweep` past glowing LaserIO open-cage 3D nodes and dual-core beams linking machines in warm shader light. | Ender IO, Mekanism, Refined Storage 2, LaserIO, and JEI. |
| 4 | `04-machine-uis` | `0:14.5-0:18` | 3.5 s | `Mods` | Real interaction opening the Ender IO Alloy Smelter with JEI, then the Refined Storage 2 Grid, over the live shader-lit world. | Real screens. One shared runtime. |
| 5 | `05-shader-swap` | `0:18-0:26` | 8.0 s | `Shaders` | Dusk workshop. Open the Bloodstream drawer (`B`) over the unpaused world and switch live across shaded presets/packs (always shaders on, zero reload screen). | Switch shaders live. No Iris. No reload screen. |
| 6 | `06-ember-reload` | `0:26-0:31` | 5.0 s | `Build` | Ember courtyard with shaders on. Swing crimson Ember Blade, trigger live `marrow dev` reload (`0xDC1F3AFF` to `0x38BDF8FF`), swing ice slash without restarting. | Edit in Blood. Reload live without restarting. |
| 7 | `07-inspector-ui` | `0:31-0:35` | 4.0 s | `Build` | Open the native pixel-grid Ember Forge (dark/light toggle) and live Marrow Inspector (`F8`, real timings only; omit Inspector if any field is still static). | Native pixel UI. Isolated mods. Zero Mixins. |
| 8 | `08-finale-pullback` | `0:35-0:42` | 7.0 s | `Marrow` | Slow soaring `camera_sweep` pulling back and up from the glowing dusk workshop over the ocean horizon. Clean loop back to shot 1; `--social` cut adds the Marrow end card. | No Forge. No Fabric. No Mixin. One `.clot` file. |

### Optional Voiceover Draft (Social Cut / Unmuted Web, ~38 s, ~95 words)

> Keep VO off until approved. Reuse ElevenLabs `Charlie` (`IKne3meq5aSn9XLyUdCD`) or a fresh pick only after confirming cost/script.

- `0:00` "This is unmodified vanilla Minecraft. No Forge. No Fabric. No Mixin. No Iris."
- `0:06` "This is Marrow, a standalone mod loader built in Blood. Ender IO, Mekanism, Refined Storage, LaserIO, and JEI, running natively in one verified file."
- `0:18` "Shaders are built in. Switch looks live over an unpaused world, with no reload screen."
- `0:26` "Building a mod? Skip Gradle. Write Blood, test without a JVM, and reload changes live. Every mod is sandboxed, so one crash never kills your world."
- `0:35` "Play it. Or build on it. Marrow."

## 6. Scriptable Trailer Pipeline

Follows Marrow's Blood-first rule: capture runs through the existing pure-Blood `marrow record` CLI (`cli/cmd_record.blood`), and the web-site orchestrator lives inside `site/` alongside `gen_docs.ts`, `prerender.tsx`, and `deploy.ts`.

```
site/trailer/manifest.json        # Timeline, chapters, captions, codec ladder, budgets
site/trailer/shots/01..08.json    # Pure `marrow record` scenario JSONs (validated by CLI)
site/scripts/build_trailer.ts     # Capture (cached) -> Edit -> Encode -> VMAF -> Manifest
site/trailer/.cache/              # Gitignored raw per-shot clips, hashes, contact sheets
site/public/media/trailer/        # Content-hashed web outputs + poster WebP
site/src/data/trailer.generated.ts     # Auto-generated TS metadata imported by HeroTrailer.tsx
```

### Everyday Iteration Commands

```powershell
# Validate manifest, every shot JSON (via marrow record --validate), and ffmpeg encoders
bun run --cwd site trailer:validate

# Preview the exact capture, edit, and encode plan without launching anything
bun run --cwd site trailer -- --dry-run

# Capture all missing/changed shots against a running headless Marrow instance, then encode
bun run --cwd site trailer -- --control <path-to-control.json>

# Re-shoot only one shot after tweaking its camera or adding a feature
bun run --cwd site trailer -- --control <path-to-control.json> --only 03-laserio-closeup --force

# Re-cut and re-encode from cached shots (no Minecraft launch needed)
bun run --cwd site trailer:edit

# Also export a standalone 1080p MP4 with burned-in captions for X / YouTube / Discord
bun run --cwd site trailer:social
```

### Capture Hygiene (Hard Rules)

- Launch headless Minecraft with `javaw.exe` and `ProcessStartInfo { UseShellExecute = false, CreateNoWindow = true }`.
- Always pass `-Dmarrow.headless=true` and `-Dmarrow.mc=<ver>`.
- Silent audio: `ALSOFT_DRIVERS=null` by default, or `ALSOFT_DRIVERS=wave` + `ALSOFT_WAVE_OUT=<shot.wav>` when capturing real in-game SFX.
- Never edit PrismLauncher profiles or saves. Copy `pack.clot` / runtime files into an isolated temp `--gameDir` under `C:\Users\Lukem\AppData\Local\Temp\opencode\`.
- Note on `marrow record` vs `/record/start`: `marrow record` gives deterministic `camera_sweep` and `orbit` frames via `GET /screenshot`. If a shot needs smooth 60 fps real-time particle/UI motion faster than PNG readback, capture that shot via `POST /record/start` (or `marrow capture-site`) into the same `site/trailer/.cache/shots/<id>.mkv` slot and let `build_trailer.ts --edit-only` cut it in.

## 7. Web-Fast Encoding & Cloudflare Delivery

All encoders below are verified installed locally in FFmpeg 9.1 (`libsvtav1`, `libvpx-vp9`, `libx264`, `libopus`, `libwebp`, `libvmaf`).

| Asset | Codec / Format | Resolution | Key Flags | Target Size (42 s) | Hard Budget |
|---|---|---|---|---|---|
| Poster | WebP (`libwebp`) | `1280x720` | `q=88`, `compression_level=6`, frame 0 | `60-100 KB` | `180 KB` |
| Desktop primary | AV1 WebM (`libsvtav1`) | `1920x1080` | `crf=32`, `preset=5`, `yuv420p`, `fast-decode=1`, `film-grain=0` | `3.0-4.5 MiB` | `6.5 MiB` |
| Desktop fallback | VP9 WebM (`libvpx-vp9`) | `1920x1080` | `crf=31`, `b:v=0`, `row-mt=1`, `cpu-used=2`, `yuv420p` | `5.0-7.0 MiB` | `9.5 MiB` |
| Universal / Safari | H.264 MP4 (`libx264`) | `1920x1080` | `crf=23`, `preset=slow`, `high`, `yuv420p`, `-movflags +faststart` | `6.5-9.5 MiB` | `12.0 MiB` |
| Mobile primary | AV1 WebM (`libsvtav1`) | `1280x720` | `crf=34`, `preset=5`, `yuv420p`, `fast-decode=1` | `1.5-2.2 MiB` | `3.5 MiB` |
| Mobile fallback | H.264 MP4 (`libx264`) | `1280x720` | `crf=24`, `preset=slow`, `high`, `yuv420p`, `-movflags +faststart` | `3.0-4.0 MiB` | `5.5 MiB` |

Additional delivery optimizations:

- **Forced IDR keyframes at chapter starts:** `-force_key_frames` at every chapter boundary (`0, 6, 18, 26, 35`) for instant chapter seeking.
- **Audio:** Omit (`-an`) until real SFX/VO/music is attached. When attached, mux `libopus` `96k` (WebM) and `aac` `128k` (MP4).
- **Quality gate:** Optional `--vmaf` checks desktop encodes against the lossless master with `libvmaf` (target `>= 90`).
- **Content-hashed filenames + immutable caching:** Emit `trailer-<tier>.<sha8>.<ext>`, prune old hashes on rebuild, and serve `/media/trailer/*` with `Cache-Control: public, max-age=31536000, immutable` in `site/worker.mjs` and `site/public/_headers`.
- **Poster preload:** Inject `<link rel="preload" as="image" href="<poster>" fetchpriority="high" />` on `/` in `site/scripts/prerender.tsx`.
- **Cloudflare Worker routing & range requests:** Add `"/media/trailer/*.webm"` and `"/media/trailer/*.mp4"` to `run_worker_first` in `site/wrangler.jsonc` and `site/scripts/deploy.ts`. Stream full-body `bytes=0-` responses when possible instead of always calling `arrayBuffer()`, and verify `206 Partial Content` for Safari.
- **Cloudflare limit:** Every single file stays far below the `25 MiB` Workers Assets cap.

## 8. Prerequisites & Risks

1. **Split mod repos:** `bloodstream`, `vessel`, `laserio`, `enderio`, `mekanism`, `refinedstorage`, and `jei` live in separate `MarrowMC/*` repos and are not cloned locally. A ready `43.9 MB` `pack.clot` + `marrow.dll` + `marrow-agent-core.jar` exists in `PrismLauncher/instances/Marrow-1.21.1/minecraft/marrow/` (read-only; copy to a temp `--gameDir` for v1 capture). For reproducible rebuilds, add a staging step that clones/fuses from `MarrowMC/*`.
2. **Shader + custom-block parity (`BLK-027`):** BSL v10.1.1 is verified clean on vanilla terrain, and MakeUp 9.6b still has slightly dark vertical step faces. Run a 1-frame contact sheet of the 5-mod workshop under BSL v10.1.1 and Bliss v2.1.2 first; fix or log any visual defect before shooting.
3. **Dec 24 to Dec 26 chest texture:** Use `minecraft:barrel` and mod blocks instead of `minecraft:chest` in the workshop build script.
4. **Inspector sample timings:** Verify `F8` Inspector displays real live timings before keeping it in shot `07-inspector-ui`. If any row is still a static fixture, film the Ember Forge dark/light UI + live reload/quarantine instead.
5. **No prebuilt GitHub release yet:** `gh release list -R MarrowMC/marrow` is empty. Keep the `Play` install tab honest now, and ship a prebuilt release + demo `.clot` as a follow-up milestone so players do not need `git`, `blood`, and `JDK 25`.
6. **Shot coordinates are v1 baselines:** The 8 scenario files in `site/trailer/shots/` validate cleanly against `marrow record --validate`, and their exact `(x, y, z)` coordinates and UI click targets will be snapped once we scout the coastal ridge on seed `0x6D6172726F77` and place the scripted workshop.

## 9. Phased Execution Plan

- **Phase 1 (Done in this turn):** Scout, master plan, `site/trailer/manifest.json`, 8 validated `marrow record` shot scenarios, and `site/scripts/build_trailer.ts` with `--validate`, `--dry-run`, and `--self-test`.
- **Phase 2 (Set & shader check):** Boot isolated headless `1.21.1` from a copy of `Marrow-1.21.1`'s `pack.clot` on seed `0x6D6172726F77`, locate the coastal ridge, write the deterministic workshop `/fill` + `/setblock` setup scenario (zero chests, all 5 mods + Ember), and inspect a 1-frame contact sheet under BSL v10.1.1 and Bliss v2.1.2.
- **Phase 3 (Capture & cut v1 trailer):** Snap shot coordinates/cues, run `bun run --cwd site trailer -- --control ...`, inspect every shot's contact sheet, fix any visual bug, and encode the full AV1/VP9/H.264 + poster ladder (plus 6 tight 150%-zoomed mod-card loops cut from the same cached shots).
- **Phase 4 (Landing page rebuild):** Build `HeroTrailer.tsx`, collapse `HomePage.tsx` from 12 sections to 5, split `InstallMatrix.tsx` into `Play | Build`, update `site/index.html` + `prerender.tsx` (poster preload + `VLatest`-aligned meta), and update `worker.mjs` + `_headers` + `wrangler.jsonc` + `deploy.ts` for immutable hashed trailer caching.
- **Phase 5 (Verify & deploy):** Build and verify `site/` locally at `1440x900`, `1920x1080`, and `390x844` (including `206` range requests, poster LCP, chapter seeking, and `prefers-reduced-motion`), capture real before/after screenshots, deploy to `https://marrowmc.com`, and open/merge the PR.
- **Phase 6 (Optional polish):** Add real `ALSOFT_DRIVERS=wave` SFX, optional approved VO/music, `--social` cut for X/YouTube, and re-shoot on `26.4.1` once `VLatest` lands.
