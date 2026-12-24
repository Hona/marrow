---
title: Coming from Sodium & Iris
description: Where the Sodium, ImmediatelyFast, FerriteCore, ModernFix, Lithium, and Iris stack maps to: Vessel for performance (its own repository, not bundled with Marrow) and Bloodstream for shaders (14 original Signature Shaders, 30 classic presets, and a live BSZP v1 Vulkan GLSL 450 runner for OptiFine/Iris .zip packs).
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

A typical Java performance setup chains several separate Mixin mods across mismatched licenses, plus Iris compiling a fresh `.vsh`/`.fsh` shader pipeline every time you swap packs. Marrow splits that job cleanly into **Vessel** (performance mods, in [their own repository](https://github.com/MarrowMC/vessel)) and **Bloodstream** (a native `Renderpearl` HDR shader engine with `Off`, `14` original Signature Shaders, and `30` classic presets, paired with the `packages/core/glsl` Vulkan GLSL 450 compiler for external `.zip` packs).

> [!IMPORTANT] Status
> Marrow targets Minecraft `26.4.1` on `Renderpearl` / `MRHI` (Vulkan on Windows/Linux, native Metal 3 on macOS). Bloodstream's native HDR engine (44 built-in shaders) and its `BSZP` v1 external `.zip` shaderpack runner (4 verified packs, fail-closed to vanilla on unsupported packs) run live on `26.4.1` Vulkan. On macOS, Metal 3 `UNORM16` and `SNORM` pixel formats are supported via `#317`; live macOS Bloodstream capture is pending.

## 1. Performance stack to Vessel {#si-map}

Marrow bundles no performance mods. They live in [MarrowMC/vessel](https://github.com/MarrowMC/vessel), a normal mods folder: build it with `marrow fuse --compile <vessel>/mods --mc 26.4.1 --sdk <marrow> -o perf.clot`.

## 2. Iris shaderpacks to Bloodstream {#si-iris}

**Bloodstream** ([MarrowMC/bloodstream](https://github.com/MarrowMC/bloodstream)) ships **`44` built-in native shaders** (plus `0 = Off`, `45` entries total): **`14` original Signature Shaders** (`Solstice`, `Aetherblock`, `Sunlit Meadow`, `Neon Rain`, `Sumi-e`, `Borealis`, `Cathode 98`, `Ashen Hollow`, `Halcyon 35mm`, `Diorama`, `Comic Pop`, `Prism`, `Mirage`, and `Flashline`) and **`30` classic presets**, plus custom JSON Looks (`500..627`).

All 44 run on one precompiled `Renderpearl` SPIR-V HDR pipeline across five quality profiles (`Flash`, `Pulse`, `Artery`, `Crimson`, `Overdrive`): zero-remesh cascaded shadow maps (with PCSS, entity shadows, and colored translucent shadows), 4-MRT G-buffer with Auto-PBR, glowing ores, and waving foliage, Hillaire sky-view LUT, half-res VBSSGI + GTAO, volumetric clouds (blocky 3D voxel, Nubis cumulus, painterly, and storm) and god rays, wall-occluded `64x32x64` colored voxel blocklight plus dynamic handheld light, refracted/reflective water with caustics and SSR (`0` SSR steps on `Flash`), rain puddles with ripples, TAA + RCAS, 5-level HDR bloom (`2` bloom levels on `Flash`), auto-exposure, and 6 tonemappers (ACES, Reinhard-Jodie, Uncharted 2, AgX, AgX Punchy, Khronos PBR Neutral).

| Axis | Iris (`.vsh`/`.fsh` packs) | Bloodstream |
|---|---|---|
| Switching shaders | Reloads and recompiles pack pipelines when switching packs. | Updates one `512 B` `BSV2` state packet and `1,792 B` `std140` `BsFrame` UBO with zero recompilation, 6 live transitions, and 120 ms hover-dwell preview. |
| Graphics backend | Vulkan (Iris 1.12+) and OpenGL on Minecraft `26.4.1`. | Native `Renderpearl` SPIR-V on Minecraft `26.4.1` (Vulkan on Windows/Linux, native Metal 3 via SPIRV-Cross on macOS). |
| Live controls | Paused shader options screen; most toggles trigger a reload. | Unpaused `B` drawer (`Packs`, `Tune`, `FX`, `Photo`, `Perf`), `V` live split-screen wipe, `\` hold-to-peek vanilla, `[`/`]` quick-cycle, and live per-pass GPU timestamp bars. |
| Colored blocklight | Off by default in most packs; requires high-tier compute/voxel options. | Built-in `64x32x64` wall-occluded colored voxel blocklight, handheld light, and mod dynamic lights on both Vulkan and Metal 3. |
| External `.zip` shaderpacks | Loads OptiFine/Iris `.zip` packs directly. | Live on `26.4.1` Vulkan via `BSZP` v1 (4 verified packs: Complementary Reimagined `r5.10.1`, Complementary Unbound `r5.10.1`, BSL `v10.1.10`, MakeUp-UltraFast `9.6b`). Pick packs in the `B` drawer `Zip` filter or set `bloodstream.zip_pack`. Unsupported packs fail closed cleanly to vanilla with an exact diagnostic. |

Four external `.zip` shaderpacks are verified live on `26.4.1` Vulkan against Iris `1.12.5` + Sodium `0.9.4` on the same camera: **Complementary Reimagined `r5.10.1`** (`28/29` passes at 4-MRT, MAE `0.0111`, PSNR `33.1 dB`), **Complementary Unbound `r5.10.1`** (`28/29` passes at 4-MRT, MAE `0.0405`), **BSL `v10.1.10`** (`28/28` passes, SSIM `0.923`, MAE `0.0408`), and **MakeUp-UltraFast `9.6b`** (`25/25` passes, MAE `0.0344`, PSNR `25.0 dB`). Packs with unsupported features or failing core passes fail closed to unmodified vanilla with an exact error in `bloodstream.zip_error`: **Mellow `3.5.1`** (`sampler3D`), **Bliss `2.1.2`** (`highp` builtin overload), and **photon `v1.4`** (struct varyings).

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

   Open the unpaused `B` drawer to browse the `14` Signature Shaders, installed Looks, `30` classic presets, and external `.zip` shaderpacks from `<gameDir>/shaderpacks/` (via the `Zip` filter, or set `bloodstream.zip_pack`). Pick a quality profile (`Flash` through `Overdrive`), tune sliders in `Tune`, toggle features in `FX`, preview time/weather/DoF in `Photo`, or inspect per-pass GPU timings in `Perf`.

3. **Compare live in game**

   Press `V` for a live split-screen wipe against vanilla, hold `\` to peek unmodified vanilla, or press `[` and `]` to cycle Signature Shaders.
:::

## 5. Measured 26.4.1 Vulkan results {#si-bench}

All numbers below come directly from five `marrow.mc264_receipt/1` JSON receipts in `tests/bench/receipts/` (`mc264_adais_*.json`). Hardware: NVIDIA GeForce RTX 5070 Ti (driver `617.42`), AMD Ryzen 9 9950X3D, Windows 11, JDK `25.0.1`, ZGC `4 GiB`. Protocol: Minecraft `26.4.1` Vulkan, world `scenic264` (seed `2641`), strictly interleaved snake order, strict idle gate (any trial with `concurrent_javaw_detected` excluded), VSync off, commit `ef6011b6` (binaries built from `af2c591b`, zero Windows/Vulkan diff). Values are the median of valid trials; VRAM is Windows PDH per-process dedicated GPU memory peak. Live macOS Metal 3 shader benchmarks are pending.

### Unshaded baseline (`S1_water`, `1920x1080`, RD 12, 10 s, 3/3)

| Stack | Avg FPS | Median FPS | P1 low | Peak VRAM | FPS/W |
|---|---:|---:|---:|---:|---:|
| Marrow + Vessel | 2350.9 | 2657.4 | 1200.8 | 312 MiB | 19.81 |
| Fabric + Sodium `0.9.4` | 1502.7 | 1605.4 | 717.4 | 489 MiB | 14.96 |
| Vanilla `26.4.1` | 1338.9 | 1429.4 | 608.0 | 489 MiB | 12.48 |
| Marrow (bare) | 1278.2 | 1375.7 | 563.3 | 489 MiB | 12.22 |

### Same-pack `.zip` shaderpacks (`S1_water`, RD 12, 10 s)

`1920x1080` is `66/66` valid (`3/3` per arm). `3440x1440` is `42/42` valid (`3/3` per arm; 3 trials initially rejected for `concurrent_javaw_detected` were re-run under the strict idle gate). Iris is `1.12.5` + Sodium `0.9.4`; Marrow is Marrow + Vessel + Bloodstream `BSZP` v1.

| Pack | 1080p Iris (avg / P1) | 1080p Marrow (avg / P1) | 1080p delta | 1080p VRAM (MiB) | 3440x1440 avg (Iris vs Marrow) |
|---|---:|---:|---:|---:|---:|
| Complementary Reimagined r5.10.1 | 306.5 / 219.3 | 409.5 / 331.9 | +33.6% | 1088 vs 621 | 176.3 vs 214.1 (+21.4%) |
| Complementary Unbound r5.10.1 | 292.2 / 215.1 | 408.9 / 334.8 | +39.9% | 1088 vs 620 | 158.6 vs 207.3 (+30.7%) |
| BSL v10.1.10 | 328.2 / 214.7 | 405.8 / 313.3 | +23.6% | 986 vs 532 | 193.9 vs 207.4 (+7.0%) |
| MakeUp-UltraFast 9.6b | 450.0 / 279.1 | 638.0 / 491.6 | +41.8% | 898 vs 473 | 275.8 vs 330.6 (+19.9%) |

### Native HDR vs Iris default packs (`S1_water`, RD 12, 10 s)

Bloodstream rows include Vessel unless labeled `no Vessel`. Different shaders enable different defaults; read alongside the feature-parity table below.

| Shader / profile | Stack | 1080p avg / P1 | 1080p VRAM | 1080p FPS/W | 3440x1440 avg / P1 |
|---|---|---:|---:|---:|---:|
| Flashline Flash | Bloodstream v2 | 818.2 / 642.0 | 557 MiB | 4.44 | 425.0 / 357.9 |
| Mellow 3.5.1 (no shadows) | Iris 1.12.5 | 672.3 / 305.1 | 836 MiB | 6.68 | not run |
| Solstice Artery | Bloodstream v2 | 567.9 / 462.5 | 569 MiB | 2.65 | 272.9 / 242.4 |
| Aetherblock Crimson | Bloodstream v2 | 509.7 / 420.3 | 597 MiB | 2.39 | not run |
| Solstice Crimson | Bloodstream v2 | 502.3 / 419.7 | 597 MiB | 2.36 | 247.1 / 217.9 |
| Solstice Crimson (no shadow cache) | Bloodstream v2 | 450.4 / 313.0 | 597 MiB | 2.17 | 241.2 / 218.2 |
| MakeUp 9.6b | Iris 1.12.5 | 450.0 / 279.1 | 898 MiB | 3.29 | 275.8 / 198.8 |
| Solstice Overdrive | Bloodstream v2 | 435.8 / 338.8 | 629 MiB | 2.08 | not run |
| Solstice Crimson (no Vessel) | Bloodstream v2 | 365.4 / 244.5 | 661 MiB | 2.18 | 202.6 / 144.8 |
| BSL 10.1.10 | Iris 1.12.5 | 328.2 / 214.7 | 986 MiB | 1.96 | 193.9 / 144.9 |
| Comp. Reimagined r5.10.1 | Iris 1.12.5 | 306.5 / 219.3 | 1088 MiB | 1.79 | 176.3 / 128.2 |
| photon v1.4 | Iris 1.12.5 | 302.3 / 216.5 | 1196 MiB | 1.95 | not run |
| Comp. Unbound r5.10.1 | Iris 1.12.5 | 292.2 / 215.1 | 1088 MiB | 1.68 | 158.6 / 118.5 |
| Bliss 2.1.2 | Iris 1.12.5 | 288.3 / 181.4 | 1405 MiB | 1.77 | not run |

### Render distance 24 (`S1_water`, `1920x1080`, 10 s, 18/18 valid)

| Arm | Avg FPS | P1 low | Peak VRAM | FPS/W |
|---|---:|---:|---:|---:|
| Iris: Comp. Unbound r5.10.1 | 264.6 | 177.6 | 1088 MiB | 1.54 |
| Marrow + Vessel: Comp. Unbound r5.10.1 | 373.1 | 280.7 | 620 MiB | 1.87 |
| Iris: BSL v10.1.10 | 259.0 | 141.1 | 986 MiB | 1.60 |
| Marrow + Vessel: BSL v10.1.10 | 388.6 | 305.5 | 532 MiB | 1.94 |
| Bloodstream: Solstice Crimson (+ Vessel) | 495.6 | 412.7 | 597 MiB | 2.33 |
| Bloodstream: Solstice Artery (+ Vessel) | 558.5 | 454.9 | 569 MiB | 2.63 |

**Chunk-settle disclosure:** Iris and Marrow Complementary Unbound both settled at `1,305` to `1,448` loaded chunks (`580` vs `532` to `537` rendered sections). Iris BSL settled at `1,448` loaded chunks (`580` rendered sections), while faster-joining Marrow BSL and Solstice settled at `1,057` to `1,151` loaded chunks (`541` to `563` rendered sections) before `settle_ms=7000`.

### Additional scenes (`1920x1080`, RD 12, 8 s, 75/81 valid)

Each cell shows median `avg_fps` and exact `valid/total` trials (`S2_forest` `27/27`, `S3_village` `26/27`, `S4_rain_night` `22/27`; `6` trials excluded by `concurrent_javaw_detected`). Earlier rejected trials were re-run via `-Resume` under the strict idle gate. Moving-camera `F1_flight` is pending an idle GPU window.

| Arm | `S2_forest` | `S3_village` (dusk) | `S4_rain_night` |
|---|---:|---:|---:|
| Iris: Comp. Unbound r5.10.1 | 247.8 (3/3) | 291.6 (3/3) | 244.8 (2/3) |
| Marrow: Comp. Unbound r5.10.1 | 322.3 (3/3) | 430.5 (3/3) | 428.5 (2/3) |
| Iris: BSL v10.1.10 | 283.9 (3/3) | 308.8 (3/3) | 285.1 (1/3) |
| Marrow: BSL v10.1.10 | 337.5 (3/3) | 498.9 (3/3) | 377.0 (3/3) |
| Iris: MakeUp 9.6b | 303.2 (3/3) | 436.1 (3/3) | 351.6 (3/3) |
| Marrow: MakeUp 9.6b | 554.3 (3/3) | 686.1 (3/3) | 454.2 (2/3) |
| Bloodstream: Solstice Crimson | 528.5 (3/3) | 548.4 (3/3) | 494.6 (3/3) |
| Bloodstream: Solstice Artery | 572.9 (3/3) | 607.9 (3/3) | 524.8 (3/3) |
| Bloodstream: Flashline Flash | 812.0 (3/3) | 879.0 (2/3) | 653.5 (3/3) |

**`S3_village` dusk and variance disclosures:** At `time=12500`, an off-screen western ridge shadows the village in Iris (Complementary Unbound mean luma `36.3`), whereas `BloodstreamZipRunner` does not yet enqueue behind-camera uncompiled shadow sections (mean luma `72.3`). `S4_rain_night` matches closely (Complementary Unbound `29.4` vs `29.2`, BSL `26.6` vs `26.4`). In `S2_forest`, Iris MakeUp `9.6b` had wide trial-to-trial spread (`260.8` to `390.6` avg FPS, median `303.2`) compared with Marrow MakeUp (`533.0` to `559.5`, median `554.3`).

### Live shaderpack swap and load times

- **Iris `1.12.5` live swaps** (`mc264_adais_1080p_iris_swap.json`, `6/6` valid, median of 3): Complementary Unbound to BSL `1,218.0 ms` reload (`1,274.2 ms` total), return BSL to Complementary Unbound `273.2 ms` reload (`331.8 ms` total); BSL to MakeUp `1,229.8 ms` reload (`1,302.3 ms` total), return MakeUp to BSL `168.8 ms` reload (`198.2 ms` total).
- **Bloodstream `BSZP` v1 `.zip` cold loads** (0 SPIR-V cache hits, median of 3 from the `1080p` RD 12 run logs): MakeUp `397.3 ms`, BSL `459.7 ms`, Complementary Reimagined `2,436.5 ms`, Complementary Unbound `2,677.4 ms`. In the single-run `#316` capture session, warm SPIR-V disk-cache reloads were `133.3 ms` for BSL (`606.4 ms` cold) and `443.6 ms` for Complementary Unbound (`2,172.7 ms` cold).
- **Bloodstream native shaders (44 built-in):** Swapping writes a `512 B` `BSV2` packet and `1,792 B` UBO with zero shader recompilation (`0.49 ms` in the live `B` drawer capture; no separate 3-trial swap receipt).

### Default feature parity (out of the box, no overrides)

Iris pack defaults come from `feature_parity_iris` inside `mc264_adais_1080p_bloodstream_v2.json`; Bloodstream profiles come from `packages/engine/gpu/shader_styles.blood`. All 7 Iris packs default voxel/floodfill colored blocklight to **Off**.

| Shader (default profile) | Shadow res / dist | Colored blocklight | PBR | Rain puddles | Glowing ores | SSAO / GI | TAA | Clouds |
|---|---|---|---|---|---|---|---|---|
| Bloodstream Solstice (`Crimson`) | `4096x2048` 2-CSM / `192 m` (PCSS, colored) | On (`64x32x64`) | Auto-PBR | On | On | VBSSGI + GTAO | On (+ RCAS) | Nubis volumetric |
| Bloodstream Solstice (`Artery`) | `2048x2048` 4-CSM / `192 m` | On (`64x32x64`) | Auto-PBR | On | On | VBSSGI + GTAO | On (+ RCAS) | Nubis volumetric |
| Bloodstream Flashline (`Flash`) | `1024x1024` 1-CSM / `96 m` | On (`64x32x64`) | Auto-PBR | On | On | Off | Off | Blocky (6 steps) |
| Comp. Reimagined `r5.10.1` (`HIGH`) | `2048` / `192 m` (colored) | Off | Integrated PBR+ | Off | On | SSAO | On (+ FXAA) | Blocky volumetric |
| Comp. Unbound `r5.10.1` (`HIGH`) | `2048` / `192 m` (colored) | Off | Integrated PBR+ | Off | On | SSAO | On (+ FXAA) | Realistic volumetric |
| BSL `v10.1.10` (`HIGH`) | `2048` / `256 m` (colored) | Off | Off | On | Off | AO | On (+ FXAA) | Volumetric |
| MakeUp-UltraFast `9.6b` (`medium`) | `840` / `105 m` (colored) | Off | Subtle gloss | Off | Off | AO | On | Volumetric static |
| Mellow `3.5.1` (`FANCY`) | Off (`512` / `96 m` if enabled) | Off | RP only | On | Off | Off | Off | Flat |
| Bliss `2.1.2` (default) | `2048` / `128 m` | Off | SSS / emissive | On | Emissive | AO (SSGI off) | On | Volumetric 3-layer |
| photon `v1.4` (`high`) | `2048` / `128 m` (colored) | Off | Spec / emissive / SSS | On | Emissive | GTAO | On (+ FXAA + CAS) | Volumetric multi-layer |

**`BSZP` v1 `.zip` runner caveats:** The `26.4.1` `.zip` runner does not yet render entity shadows or enqueue behind-camera uncompiled shadow sections (unlike Bloodstream's native HDR engine on `Artery+`). Complementary Reimagined and Unbound skip the 5-MRT `gbuffers_entities_translucent` pass and fall back to `gbuffers_entities` (`28/29` passes at `Renderpearl`'s 4-MRT limit). Mellow `3.5.1`, Bliss `2.1.2`, and photon `v1.4` fail closed to vanilla as noted in Section 2.
