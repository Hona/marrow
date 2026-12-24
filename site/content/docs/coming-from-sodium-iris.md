---
title: Coming from Sodium & Iris
description: Where the Sodium, ImmediatelyFast, FerriteCore, ModernFix, Lithium, and Iris stack maps to: Vessel for performance (its own repository, not bundled with Marrow) and Bloodstream for shaders (30 built-in native grading presets plus a clean-room OptiFine/Iris .zip GLSL compiler in active build).
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

A typical Java performance setup chains six to ten separate Mixin mods across mismatched licenses, plus Iris compiling a fresh `.vsh`/`.fsh` shader pipeline every time you swap packs. Marrow splits that job cleanly into **Vessel** (performance mods, in [their own repository](https://github.com/MarrowMC/vessel)) and **Bloodstream** (`Off` plus `30` built-in native grading presets driven by a single `#version 330 core` pass graph, paired with the `packages/core/glsl` compiler for external packs summarized below).

> [!IMPORTANT] Status
> Live on vanilla 1.21.1.

## 1. Performance stack to Vessel {#si-map}

Marrow bundles no performance mods. They live in [MarrowMC/vessel](https://github.com/MarrowMC/vessel), a normal mods folder: build one with `marrow fuse --compile <vessel>/mods/<mod> --sdk <marrow> -o perf.clot`.

## 2. Iris shaderpacks to Bloodstream {#si-iris}

**Bloodstream** ([MarrowMC/bloodstream](https://github.com/MarrowMC/bloodstream)) ships **`30` built-in native grading presets** (plus `0 = Off`, `31` entries total) over a **single `#version 330 core` pass graph**. Uniform block bindings and sampler units are set explicitly from Blood so the same shaders run on **macOS OpenGL 4.1 Core** as well as Windows and Linux OpenGL 4.6. External OptiFine/Iris `.zip` packs compile and run through `packages/core/glsl`.

| Axis | Iris (.vsh/.fsh packs) | Bloodstream |
|---|---|---|
| Switching packs | Reloads and recompiles GLSL programs (`1.1 s` to `5.8 s` measured on M4 Air; `2.96 s` mean across 15 working packs). | Updates one `1,792 B` `std140` `BloodUbo` (`0.002 ms` mean swap, zero recompilation), with hover-dwell preview in the `B` drawer. |
| Apple Silicon OpenGL 4.1 | `15/30` ran on M4 Air (`2560x1664`, `10` failed, `5` native SIGSEGV crashes). | `30/30` ran on M4 Air (`2560x1664`, NeoForge `1.21.1` harness) with zero crashes. Paired 15-pack mean: `62.52` vs. `33.34` FPS (`1.88x`), faster on `14/15` (Iris was faster on `Mellow`, `77.6` vs. `59.9` FPS). |
| Disk footprint | `74.2 MiB` for top-30 shaderpack ZIPs; `10.53 MiB` (Fabric + API + Iris + Sodium) or `18.27 MiB` (NeoForge + Iris + Sodium). | `58.7 KiB` for the 30-preset parameter bundle; `5.69 MiB` Marrow Windows runtime core (`marrow.dll` + host JARs). |
| Custom external shaderpacks | Loads arbitrary OptiFine/Iris `.zip` packs with custom `.fsh`/`.vsh` programs. | Built-in LDR presets and external `.zip` packs (BSL, Complementary Reimagined, MakeUp-UltraFast, Bliss) run live on vanilla `1.21.1`. |

## 3. GLSL rules for Bloodstream {#si-shader}

Bloodstream stays strictly inside `#version 330 core` so macOS OpenGL 4.1 Core never rejects a shader. Avoid OpenGL 4.2-only `layout(binding = ...)` qualifiers in GLSL; `gpu` binds UBOs and samplers explicitly from Blood.

:::compare
```glsl label=Iris title=composite.fsh
// composite.fsh (Iris / OptiFine)
#version 450 compatibility
uniform sampler2D colortex0;
uniform sampler2D depthtex0;
layout(binding = 0) uniform MyParams { float exposure; };
```

```glsl label=Bloodstream title="GLSL 330 core"
// Bloodstream fullscreen shader (GL 3.3 Core / macOS GL 4.1 safe)
#version 330 core
in vec2 vUv;
out vec4 fragColor;
uniform sampler2D uColor; // bound explicitly to unit 0 in Blood
uniform sampler2D uDepth; // bound explicitly to unit 1 in Blood
// BloodUbo (1,792 B std140) is bound via glUniformBlockBinding.
```
:::

## 4. Migration steps {#si-steps}

:::steps
1. **Measure before you switch**

   Fuse the performance mods you want into one `.clot` and compare it with vanilla: `marrow bench-ab --run --arms A,B --clot perf.clot --out perf-ab.json`.

2. **Press B to pick a Bloodstream preset**

   Hover any of the `31` presets (`Off` plus `30` looks) for `120 ms` to preview a live sweep transition over the unblurred world, then tune sliders in the `Knobs` and `FX` tabs.

3. **Drop external .zip packs into shaderpacks/**

   Drop BSL, Complementary Reimagined, MakeUp-UltraFast, or Bliss into `shaderpacks/` to run multi-pass G-buffer and shadow stages on vanilla `1.21.1`.
:::
