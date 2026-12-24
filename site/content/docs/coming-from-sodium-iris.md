---
title: Coming from Sodium & Iris
description: Where the Sodium, ImmediatelyFast, FerriteCore, ModernFix, Lithium, and Iris stack maps to: Vessel for performance (its own repository, not bundled with Marrow) and Bloodstream for shaders (14 original Signature Shaders, 30 classic presets, and a pure-Blood Vulkan GLSL 450 compiler for OptiFine/Iris .zip packs).
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

A typical Java performance setup chains several separate Mixin mods across mismatched licenses, plus Iris compiling a fresh `.vsh`/`.fsh` shader pipeline every time you swap packs. Marrow splits that job cleanly into **Vessel** (performance mods, in [their own repository](https://github.com/MarrowMC/vessel)) and **Bloodstream** (a native `Renderpearl` HDR shader engine with `Off`, `14` original Signature Shaders, and `30` classic presets, paired with the `packages/core/glsl` Vulkan GLSL 450 compiler for external `.zip` packs).

> [!IMPORTANT] Status
> Marrow targets Minecraft `26.4.1` on `Renderpearl` / `MRHI` (Vulkan on Windows/Linux, native Metal 3 on macOS). Bloodstream's native HDR engine and 44 built-in shaders run live on `26.4.1`; live external `.zip` pack execution on top of `BSZP` v1 is in progress.

## 1. Performance stack to Vessel {#si-map}

Marrow bundles no performance mods. They live in [MarrowMC/vessel](https://github.com/MarrowMC/vessel), a normal mods folder: build it with `marrow fuse --compile <vessel>/mods --mc 26.4.1 --sdk <marrow> -o perf.clot`.

## 2. Iris shaderpacks to Bloodstream {#si-iris}

**Bloodstream** ([MarrowMC/bloodstream](https://github.com/MarrowMC/bloodstream)) ships **`44` built-in native shaders** (plus `0 = Off`, `45` entries total): **`14` original Signature Shaders** (`Solstice`, `Aetherblock`, `Sunlit Meadow`, `Neon Rain`, `Sumi-e`, `Borealis`, `Cathode 98`, `Ashen Hollow`, `Halcyon 35mm`, `Diorama`, `Comic Pop`, `Prism`, `Mirage`, and `Flashline`) and **`30` classic presets**, plus custom JSON Looks (`500..627`).

All 44 run on one precompiled `Renderpearl` SPIR-V HDR pipeline across five quality profiles (`Flash`, `Pulse`, `Artery`, `Crimson`, `Overdrive`): zero-remesh cascaded shadow maps (with PCSS, entity shadows, and colored translucent shadows), 4-MRT G-buffer with Auto-PBR, glowing ores, and waving foliage, Hillaire sky-view LUT, half-res VBSSGI + GTAO, volumetric clouds (blocky 3D voxel, Nubis cumulus, painterly, and storm) and god rays, wall-occluded `64x32x64` colored voxel blocklight plus dynamic handheld light, refracted/reflective water with caustics and SSR, rain puddles with ripples, TAA + RCAS, 5-level HDR bloom, auto-exposure, and 6 tonemappers (ACES, Reinhard-Jodie, Uncharted 2, AgX, AgX Punchy, Khronos PBR Neutral).

| Axis | Iris (`.vsh`/`.fsh` packs) | Bloodstream |
|---|---|---|
| Switching shaders | Reloads and recompiles pack pipelines when switching packs. | Updates one `512 B` `BSV2` state packet and `1,792 B` `std140` `BsFrame` UBO with zero recompilation, 6 live transitions, and 120 ms hover-dwell preview. |
| Graphics backend | Vulkan (Iris 1.12+) and OpenGL on Minecraft `26.4.1`. | Native `Renderpearl` SPIR-V on Minecraft `26.4.1` (Vulkan on Windows/Linux, native Metal 3 via SPIRV-Cross on macOS). |
| Live controls | Paused shader options screen; most toggles trigger a reload. | Unpaused `B` drawer (`Packs`, `Tune`, `FX`, `Photo`, `Perf`), `V` live split-screen wipe, `\` hold-to-peek vanilla, `[`/`]` quick-cycle, and live per-pass GPU timestamp bars. |
| Colored blocklight | Off by default in most packs; requires high-tier compute/voxel options. | Built-in `64x32x64` wall-occluded colored voxel blocklight, handheld light, and mod dynamic lights on both Vulkan and Metal 3. |
| External `.zip` shaderpacks | Loads OptiFine/Iris `.zip` packs directly. | `packages/core/glsl` lowers `.zip` packs to Vulkan GLSL 450 and `BSZP` v1 bundles (with `UberGpuBuffer` vertex pulling); the live `26.4.1` `.zip` runner is in progress. |

## 3. GLSL rules for Bloodstream {#si-shader}

Bloodstream's `26.4.1` shaders target Vulkan GLSL `#version 450` on `set = 0` (bindings `0..15` for Metal 3 parity, single subpass, up to 4 color attachments, reversed-Z `D32_FLOAT` depth). For external OptiFine/Iris packs, `glsl.lower_program_vulkan450` packs loose uniforms into a `std140` UBO, compacts active samplers, and lowers `sampler2DShadow` to 4-tap bilinear PCF.

:::compare
```glsl label=Iris title=composite.fsh
// composite.fsh (Iris / OptiFine)
#version 450 compatibility
uniform sampler2D colortex0;
uniform sampler2D depthtex0;
uniform float frameTimeCounter;
```

```glsl label=Bloodstream title="Vulkan GLSL 450"
// Bloodstream Renderpearl shader (Vulkan + Metal 3 MSL 3.0 safe)
#version 450
layout(set = 0, binding = 0, std140) uniform BsFrame {
    mat4 viewMat;
    // 1,792 B total, 256 B aligned
} bs;
layout(set = 0, binding = 1) uniform sampler2D u1; // HDR scene color
layout(set = 0, binding = 2) uniform sampler2D u2; // reversed-Z D32_FLOAT depth
layout(location = 0) in vec2 vUv;
layout(location = 0) out vec4 outColor;
```
:::

## 4. Migration steps {#si-steps}

:::steps
1. **Fuse Bloodstream (and optionally Vessel)**

   Build `bloodstream.clot` with `marrow fuse --compile <bloodstream> --mc 26.4.1 --sdk <marrow> -o bloodstream.clot`.

2. **Press B to pick a shader and profile**

   Open the unpaused `B` drawer to browse the `14` Signature Shaders, installed Looks, and `30` classic presets. Pick a quality profile (`Flash` through `Overdrive`), tune sliders in `Tune`, toggle features in `FX`, preview time/weather/DoF in `Photo`, or inspect per-pass GPU timings in `Perf`.

3. **Compare live in game**

   Press `V` for a live split-screen wipe against vanilla, hold `\` to peek unmodified vanilla, or press `[` and `]` to cycle Signature Shaders.
:::