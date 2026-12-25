---
title: Coming from Sodium & Iris
description: Where the Sodium, ImmediatelyFast, FerriteCore, ModernFix, Lithium, and Iris stack maps to: Vessel for performance (its own repository, not bundled with Marrow) and Bloodstream for shaders (14 original Signature Shaders, 30 classic presets, and a live BSZP v1 Vulkan GLSL 450 runner for OptiFine/Iris .zip packs).
---

← **Coming from hub:** [compare all 16 ecosystems and search concepts](coming-from.md).

A typical Java performance setup chains several separate Mixin mods across mismatched licenses, plus Iris compiling a fresh `.vsh`/`.fsh` shader pipeline every time you swap packs. Marrow splits that job cleanly into **Vessel** (performance mods, in [their own repository](https://github.com/MarrowMC/vessel)) and **Bloodstream** (a native `Renderpearl` HDR shader engine with `Off`, `14` original Signature Shaders, and `30` classic presets, paired with the `packages/core/glsl` Vulkan GLSL 450 compiler for external `.zip` packs).

> [!IMPORTANT] Status
> Marrow targets Minecraft `26.4.1` on `Renderpearl` / `MRHI` (Vulkan on Windows/Linux, native Metal 3 on macOS). Bloodstream's native HDR engine (44 built-in shaders) and its `BSZP` v1 external `.zip` shaderpack runner (4 verified packs, fail-closed to vanilla on unsupported packs) run live on `26.4.1` Vulkan and Apple M4 native Metal 3 (see [Section 5](coming-from-sodium-iris.md#si-bench) for both receipts).

## 1. Performance stack to Vessel {#si-map}

Marrow bundles no performance mods. They live in [MarrowMC/vessel](https://github.com/MarrowMC/vessel), an 11-module performance suite for Minecraft `26.4.1` on Vulkan and native Metal 3 (see [Section 6](coming-from-sodium-iris.md#si-vessel-bench) for four-device `26.4.1` results): build it with `marrow fuse --compile <vessel>/mods --mc 26.4.1 --sdk <marrow> -o perf.clot`.

## 2. Iris shaderpacks to Bloodstream {#si-iris}

**Bloodstream** ([MarrowMC/bloodstream](https://github.com/MarrowMC/bloodstream)) ships **`44` built-in native shaders** (plus `0 = Off`, `45` entries total): **`14` original Signature Shaders** (`Solstice`, `Aetherblock`, `Sunlit Meadow`, `Neon Rain`, `Sumi-e`, `Borealis`, `Cathode 98`, `Ashen Hollow`, `Halcyon 35mm`, `Diorama`, `Comic Pop`, `Prism`, `Mirage`, and `Flashline`) and **`30` classic presets**, plus custom JSON Looks (`500..627`).

All 44 run on one precompiled `Renderpearl` SPIR-V HDR pipeline across five quality profiles (`Flash`, `Pulse`, `Artery`, `Crimson`, `Overdrive`): zero-remesh cascaded shadow maps (with PCSS, entity shadows, and colored translucent shadows), 4-MRT G-buffer with Auto-PBR, glowing ores, and waving foliage, Hillaire sky-view LUT, half-res VBSSGI + GTAO, volumetric clouds (blocky 3D voxel, Nubis cumulus, painterly, and storm) and god rays, wall-occluded `64x32x64` colored voxel blocklight plus dynamic handheld light, refracted/reflective water with caustics and SSR (`0` SSR steps on `Flash`), rain puddles with ripples, TAA + RCAS, 5-level HDR bloom (`2` bloom levels on `Flash`), auto-exposure, and 6 tonemappers (ACES, Reinhard-Jodie, Uncharted 2, AgX, AgX Punchy, Khronos PBR Neutral).

| Axis | Iris (`.vsh`/`.fsh` packs) | Bloodstream |
|---|---|---|
| Switching shaders | Reloads and recompiles pack pipelines when switching packs. | Updates one `512 B` `BSV2` state packet and `1,792 B` `std140` `BsFrame` UBO with zero recompilation, 6 live transitions, and 120 ms hover-dwell preview. |
| Graphics backend | Vulkan (Iris 1.12+) and OpenGL on Minecraft `26.4.1`. | Native `Renderpearl` SPIR-V on Minecraft `26.4.1` (Vulkan on Windows/Linux, native Metal 3 via SPIRV-Cross on macOS). |
| Live controls | Paused shader options screen; most toggles trigger a reload. | Unpaused `B` drawer (`Packs`, `Tune`, `FX`, `Photo`, `Perf`), `V` live split-screen wipe, `\` hold-to-peek vanilla, `[`/`]` quick-cycle, and live per-pass GPU timestamp bars. |
| Colored blocklight | Off by default in most packs; requires high-tier compute/voxel options. | Built-in `64x32x64` wall-occluded colored voxel blocklight, handheld light, and mod dynamic lights on both Vulkan and Metal 3. |
| External `.zip` shaderpacks | Loads OptiFine/Iris `.zip` packs directly. | Live on `26.4.1` Vulkan and Apple M4 native Metal 3 via `BSZP` v1 (4 verified packs: Complementary Reimagined `r5.10.1`, Complementary Unbound `r5.10.1`, BSL `v10.1.10`, MakeUp-UltraFast `9.6b`). Pick packs in the `B` drawer `Zip` filter or set `bloodstream.zip_pack`. Unsupported packs fail closed cleanly to vanilla with an exact diagnostic. |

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

## 5. Measured 26.4.1 Vulkan and Metal 3 shader results {#si-bench}

For the four-device unshaded Vessel `26.4.1` receipts (`d3f39e78`, Vulkan, native Metal 3, and Linux software rendering), jump to [Section 6](coming-from-sodium-iris.md#si-vessel-bench).

The RTX 5070 Ti Vulkan tables below come directly from five `marrow.mc264_receipt/1` JSON receipts in `tests/bench/receipts/` (`mc264_adais_*.json`); the [Apple M4 native Metal 3 subsection](coming-from-sodium-iris.md#si-bench-m4) below comes from `mc264_air_1080p_bloodstream_v2.json` (`30/30` valid). Hardware: NVIDIA GeForce RTX 5070 Ti (driver `617.42`), AMD Ryzen 9 9950X3D, Windows 11, JDK `25.0.1`, ZGC `4 GiB`. Protocol: Minecraft `26.4.1` Vulkan, world `scenic264` (seed `2641`), strictly interleaved snake order, strict idle gate (any trial with `concurrent_javaw_detected` excluded), VSync off, commit `ef6011b6` (binaries built from `af2c591b`, zero Windows/Vulkan diff). Values are the median of valid trials; VRAM is Windows PDH per-process dedicated GPU memory peak.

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

### Apple M4 native Metal 3 (`S1_water`, `1920x1080` physical, RD 12, 10 s, 30/30 valid) {#si-bench-m4}

Receipt: `tests/bench/receipts/mc264_air_1080p_bloodstream_v2.json` (`30/30` valid, `3/3` per arm across all 10 arms). Hardware: fanless MacBook Air, Apple M4 (10-core CPU, 10-core GPU, `24 GiB` unified memory), macOS `27.0.1` (`26A434`), AC power, OpenJDK `25.0.5.1`, G1GC `4 GiB`. Protocol: `1920x1080` physical (`960x540` logical), strictly interleaved snake order, `settle_ms=10000`, `60` warmup frames / `3.5 s`, `10 s` sample, commit `89f8c2e3` (built from `1a62a848`, PR `#464`; `#438` landed in between on native `BloodstreamEngine` only), paired with official registry `bloodstream@0.0.3` and `vessel@0.0.2` `macos-arm64` `.clot` layers. Iris is `1.12.5` + Sodium `0.9.4` (Fabric Loader `0.20.1`) on Vulkan `1.2.350` / MoltenVK `1.4.2`. Peak footprint is `/usr/bin/time -l` per-process peak memory footprint (includes the `4 GiB` JVM heap plus unified-memory GPU allocations); `IOAccelerator` GPU delta is system-wide `In use system memory` peak minus pre-trial baseline (noisier than footprint).

| Pack | Iris MoltenVK (avg / P1) | Marrow Metal 3 (avg / P1) | Delta | Peak footprint (Iris vs Marrow) | GPU delta (Iris vs Marrow) | Warm join (Iris vs Marrow) | MAE / PSNR / SSIM |
|---|---:|---:|---:|---:|---:|---:|---:|
| Complementary Reimagined r5.10.1 | 48.3 / 43.3 | 62.7 / 51.9 | +29.8% | 5.66 vs 4.23 GiB | 1791 vs 809 MiB | 6.9 vs 2.3 s | 0.0058 / 39.48 dB / 0.9597 |
| Complementary Unbound r5.10.1 | 44.5 / 40.3 | 64.8 / 52.8 | +45.4% | 5.69 vs 4.22 GiB | 1987 vs 825 MiB | 6.7 vs 2.2 s | 0.0400 / 24.17 dB / 0.8880 |
| BSL v10.1.10 | 59.3 / 49.0 | 60.0 / 46.1 | +1.1% | 5.40 vs 4.10 GiB | 1625 vs 713 MiB | 3.2 vs 1.3 s | 0.0426 / 24.77 dB / 0.9207 |
| MakeUp-UltraFast 9.6b | 82.3 / 70.8 | 118.6 / 94.4 | +44.1% | 5.29 vs 4.06 GiB | 1536 vs 739 MiB | 3.6 vs 1.2 s | 0.0340 / 25.94 dB / 0.7802 |

| Native HDR shader (Metal 3) | Avg / P1 FPS | Peak footprint | GPU delta | Warm join |
|---|---:|---:|---:|---:|
| Flashline Flash | 129.5 / 92.0 | 4.05 GiB (4143 MiB) | 737 MiB | 1.0 s |
| Solstice Crimson | 68.4 / 56.7 | 4.14 GiB (4238 MiB) | 841 MiB | 1.1 s |

**Protocol, thermal, and parity disclosures:**

- **Offscreen fence ring:** Both Iris (MoltenVK `1.4.2`) and Marrow (native Metal 3) ran identically under `host/probe/OffscreenSurfaceAgent.java` (`-Dbench.offscreen.inFlight=2`) to bypass macOS `27.0.1` WindowServer's `120 Hz` `CAMetalLayer.nextDrawable` cap while keeping full GPU rendering and fence-awaited completion.
- **Fanless thermal drift and trial spread:** Every trial started at `NSProcessInfo` thermal state `0:nominal` and reached `1:fair` during the `10 s` 100%-GPU run. Background `steam_osx` used roughly `1` of `10` CPU cores throughout. Intermittent non-compiler background load widened trial spread on `FSI_vk:MakeUp` (`74.31`, `82.30`, `96.23` avg FPS) and `MBS_mtl:flashline` (`140.56`, `110.98`, `129.50`). Earlier cold single-trial runs on the same scene measured MakeUp `106.47` vs `126.12` (`+18.5%`), BSL `62.76` vs `67.89` (`+8.2%`), Comp. Reimagined `55.56` vs `74.48` (`+34.0%`), and Comp. Unbound `51.72` vs `70.53` (`+36.4%`).
- **Outer-ring chunk settle:** Comp. Reimagined (`837` vs `837`) and Comp. Unbound (`835` to `837` vs `837`) matched loaded chunks. Faster-joining Marrow BSL (`759` to `772`), MakeUp (`733` to `759`), Solstice (`708` to `739`), and Flashline (`685` to `707`) had fewer outer-ring loaded chunks than Iris (`837`) after `minChunks=auto` + `settle_ms=10000`, while rendered sections matched (`394` to `396` on `.zip`, `398` to `408` on native, vs `408` on Iris).
- **Warm vs cold joins:** Table join times reflect a warm macOS Metal shader cache. Earlier cold single-trial `v0.3.6` joins were `5.3 s` Comp. Reimagined, `5.4 s` Comp. Unbound, and `3.3 s` BSL on Marrow Metal 3 vs `9.9 s`, `11.4 s`, and `7.9 s` on Iris MoltenVK.
- **Mod releases and `#464` TBDR optimizations:** `vessel@0.0.2` removed `0.0.1`'s 20 Hz client-tick stall by dropping `WorldRead`, `WorldWrite`, and per-frame dispatch hooks; `bloodstream@0.0.3` likewise dropped its unused `WorldRead` capability. PR `#464` (`89f8c2e3`) added hardware Metal mipmaps (`msys_mtl_generate_mipmaps` with lazy `ctScratchTex`), lazy on-tile `LoadOp.CLEAR` folding, merged `SOLID`+`CUTOUT` (and `skybasic`/`skytextured`) render passes, unused `depthtex1`/`shadowtex1` copy skipping, and `meshUploadEpoch`-keyed shadow batch caching. The same `BSZP` v1 caveats below apply (no entity shadows, no behind-camera uncompiled shadow sections, Complementary skips 5-MRT `gbuffers_entities_translucent`, and all 4 Iris packs default colored blocklight to **Off**).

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

## 6. Four-device unshaded 26.4.1 Vessel results {#si-vessel-bench}

All numbers below come directly from five `marrow.mc264_receipt/2` JSON receipts in `tests/bench/receipts/`: four pinned to `MarrowMC/marrow` `d3f39e78` (`marrow 0.3.6` plus `#355`) and `MarrowMC/vessel` `2a18606` (11 modules), plus the complete prior RTX 5070 Ti receipt at `df001cf7`. Commit `d3f39e78` (`#355`, Hi-Z software occlusion, z-buffer reuse, and motion-budget gate) landed on `main` after `v0.3.6` and ships in the next patch release.

### Protocol and fairness

- **Target and world:** Unmodified Minecraft `26.4.1` (`client.jar` SHA-1 `c51ee711a01fe08367403248f57ab6be85b372ac`), world `bench264` (seed `2641`), JDK 25, G1GC (`4 GiB` fixed on RTX 5070 Ti, RTX 3080 Ti Laptop, and Apple M4; `512` to `1,536 MiB` on the 2-vCPU VPS), VSync off, `ALSOFT_DRIVERS=null`.
- **Sampling and gating:** Unified `bench-probe.jar` (`present_hook_kind=4`), `10 s` sample after `300` warmup frames (`60` on the VPS), `waitChunks=true` and `chunks_settled=true`, interleaved trial order, locked `options.txt` audit, and strict idle/concurrency guards. Every value is the **median of strictly clean trials** (`median_of_n`); zero dirty trials are mixed into any clean aggregate.
- **Stock settings and black-box comparators:** Zero `-Dmarrow.accel.*` overrides on any timed run. Fabric comparators run unmodified as black boxes on Fabric Loader `0.20.1`: `sodium_vk` / `sodium_gl` = Sodium `0.9.4+mc26.4`; `sodium_stack_vk` adds Lithium `0.27.1+mc26.4`, FerriteCore `9.0.0`, ImmediatelyFast `1.18.0+26.4`, EntityCulling `1.12.3`, and Fabric API `0.170.1+26.4.1`.
- **Memory units:** `BenchProbeAgent` divides bytes by `1,048,576` (`MiB`). Apple M4 reports peak memory footprint from `/usr/bin/time -l` (`peak_footprint_mib_time_l`).

### RTX 3080 Ti Laptop (`blade`, Vulkan, `1920x1080`, `99/99` timed, complete)

Receipt: `mc264_blade_1080p.json` (`d3f39e78`, `99` timed / `110` kept runs). Razer Blade 15 (2022), i7-12800H (14C/20T), RTX 3080 Ti Laptop (16 GiB, NVIDIA `621.47`, Vulkan `1.4.357`), 31.69 GiB RAM, Windows 11 Pro, OpenJDK `25.0.1`. **11/11 sweep** vs `sodium_vk` on avg FPS, median FPS, P1 low, and peak private memory.

| Suite | n | `vanilla_vk` (avg / P1) | `sodium_vk` (avg / P1) | `marrow_vessel_vk` (avg / P1) | Avg vs Sod | Med vs Sod | P1 vs Sod | P0.1 vs Sod | Priv MiB vs Sod |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| S1 RD 12 default VK | 3x | 644.3 / 371.5 | 637.9 / 360.9 | 807.6 / 460.6 | +26.6% | +23.2% | +27.6% | +54.2% | -548.3 |
| S2 RD 12 DXGI flip | 3x | 1,597.3 / 539.9 | 1,664.3 / 671.9 | 2,302.3 / 702.0 | +38.3% | +41.0% | +4.5% | -20.0% | -530.5 |
| S3 RD 12 offscreen (`if=2`) | 3x | 3,095.6 / 1,040.5 | 3,296.1 / 1,272.8 | 5,772.7 / 2,411.4 | +75.1% | +81.0% | +89.5% | +14.1% | -557.3 |
| S4 flight DXGI (16 b/s) | 3x | 1,429.2 / 464.8 | 1,290.4 / 430.7 | 1,929.3 / 575.9 | +49.5% | +49.1% | +33.7% | +18.9% | -707.5 |
| S4 360° pan DXGI (36°/s) | 3x | 1,352.0 / 475.4 | 1,371.2 / 565.0 | 1,907.8 / 587.5 | +39.1% | +41.6% | +4.0% | -19.2% | -666.1 |
| S4 360° pan VK (36°/s) | 2x | 583.7 / 326.2 | 576.3 / 335.0 | 712.1 / 355.8 | +23.6% | +28.9% | +6.2% | +54.4% | -689.6 |
| S4 HUD + clouds VK | 2x | 582.6 / 338.0 | 577.9 / 337.4 | 766.3 / 454.0 | +32.6% | +29.6% | +34.6% | +41.7% | -664.6 |
| S4 HUD + clouds DXGI | 2x | 1,431.6 / 521.0 | 1,451.2 / 613.7 | 2,026.8 / 661.6 | +39.7% | +42.1% | +7.8% | -23.6% | -665.9 |
| S4 RD 24 default VK | 2x | 547.0 / 342.9 | 607.0 / 390.4 | 762.1 / 437.4 | +25.6% | +26.0% | +12.0% | +4.5% | -753.5 |
| S4 RD 24 DXGI flip | 2x | 1,173.0 / 499.0 | 1,402.0 / 607.2 | 2,061.5 / 801.3 | +47.0% | +39.4% | +32.0% | +27.3% | -734.5 |
| S4 RD 24 offscreen (`if=2`) | 2x | 1,897.0 / 690.4 | 2,466.0 / 880.6 | 3,990.4 / 1,441.5 | +61.8% | +67.7% | +63.7% | +12.3% | -755.3 |

- **Additional arms:** `S1` `sodium_stack_vk` (3x) `637.4` avg / `370.1` P1 (Vessel `+26.7%` avg, `+24.5%` P1), `marrow_bare_vk` (3x) `642.5` (`-0.3%` vs vanilla), `sodium_gl` (1x) `561.2` avg / `330.9` P1 (Vessel `+43.9%` avg). `S2` `sodium_stack_vk` (3x) `1,690.5` / `710.2` (Vessel `+36.2%` avg, `-1.2%` P1), `marrow_bare_vk` (3x) `1,559.7` (`-2.4%`). `S3` `marrow_bare_vk` (3x) `2,861.6` (`-7.6%`). `S4_hud_dxgi` `sodium_stack_vk` (2x) `1,505.3` / `673.9` (Vessel `+34.6%` avg, `-1.8%` P1).
- **App VRAM above idle** (separate 12 s `nvidia-smi` runs): `S1` (idle `249 MiB`) Vessel `275 MiB` (`524` total) vs `sodium_vk` `595 MiB` (`844`) and `vanilla_vk` `563 MiB` (`812`); `S2` (idle `249` to `258 MiB`) Vessel `275 MiB` (`533`) vs `sodium_vk` `467 MiB` (`725`) and `vanilla_vk` `572 MiB` (`821`).

### Apple M4 (`air`, native Metal 3 vs MoltenVK, `71/71` timed, complete)

Receipt: `mc264_air_720p.json` (`d3f39e78`, `71` timed / `78` kept runs; replaces the earlier skewed `inFlight=3` file). Fanless MacBook Air, Apple M4 (10-core CPU, 10-core GPU, 24 GiB unified RAM), macOS `27.0.1`, OpenJDK `25.0.5.1`. `vanilla_vk` and `sodium_vk` run on MoltenVK `1.4.2`; `marrow_vessel_metal` runs on Marrow's native Metal 3 backend. **27/27 sweep** across all 9 suites vs `sodium_vk` (8/8 uncapped won on avg, med, and P1; `S4e` tied/edged at the 120 Hz OS cap) and lowest peak memory footprint in 9/9 suites.

| Suite | n | `vanilla_vk` (avg / P1) | `sodium_vk` (avg / P1) | `marrow_vessel_metal` (avg / P1) | Avg vs Sod | Med vs Sod | P1 vs Sod | P0.1 vs Sod | Peak FP MiB vs Sod |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| S1 720p RD 12 (`if=2`) | 3x | 1,207.7 / 660.1 | 1,592.8 / 805.1 | 2,653.5 / 1,138.3 | +66.6% | +55.3% | +41.4% | +30.6% | -620.7 |
| S2 1080p RD 12 (`if=2`) | 3x | 985.6 / 367.1 | 1,272.0 / 642.3 | 2,138.0 / 871.8 | +68.1% | +44.6% | +35.7% | +16.9% | -584.0 |
| S3 720p RD 20 (`if=2`) | 3x | 650.6 / 450.1 | 1,110.6 / 654.3 | 1,268.5 / 697.5 | +14.2% | +9.4% | +6.6% | -6.7% | -705.5 |
| S4a 720p HUD + clouds (`if=2`) | 2x | 1,005.2 / 332.9 | 1,186.6 / 529.4 | 2,006.0 / 850.3 | +69.0% | +57.3% | +60.6% | +22.8% | -612.7 |
| S4b 720p 360° pan (`if=2`) | 2x | 978.8 / 336.1 | 1,210.0 / 503.1 | 2,126.8 / 859.0 | +75.8% | +79.3% | +70.8% | +13.4% | -693.0 |
| S4c 720p RD 12 (`if=1`) | 2x | 291.1 / 114.5 | 364.6 / 133.9 | 521.1 / 154.9 | +42.9% | +41.9% | +15.7% | -2.6% | -589.7 |
| S4d 720p RD 12 (`if=3`) | 1x | not run | 1,584.4 / 808.3 | 2,602.7 / 1,090.3 | +64.3% | +58.8% | +34.9% | +13.4% | -650.4 |
| S4e 720p `CAMetalLayer` (120 Hz cap) | 1x | 120.0 / 102.8 | 120.1 / 102.9 | 120.1 / 103.7 | +0.0% | +0.5% | +0.8% | +0.7% | -645.0 |
| S4f 720p flight (`if=2`, 16 b/s) | 2x | 987.2 / 483.2 | 1,282.2 / 551.4 | 1,647.0 / 734.6 | +28.5% | +22.6% | +33.2% | +41.6% | -579.5 |

- **Additional arms:** `S1` `marrow_vessel_vk` (MoltenVK, 2x) `2,505.4` avg / `1,102.7` P1, `sodium_stack_vk` (3x) `1,625.4` / `819.0`, `marrow_bare_metal` (3x) `1,470.7` / `751.0`, `sodium_gl` (1x) `410.2` / `312.9`. `S2` `marrow_bare_metal` (3x) `1,230.0` / `555.6`. `S3` `marrow_vessel_vk` (1x) `1,260.1` / `680.0`. `S4c` `sodium_gl` (2x) `375.9` / `178.8` (P0.1 `128.8`).

### 2-vCPU Linux VPS (`vps`, software rendering only, `52/52` timed, complete)

**Software rendering notice:** `vps` has **no hardware GPU**. Every trial ran under `Xvfb` on Mesa `25.0.7-2+deb13u1` (LLVM `19.1.7`, 256-bit): Lavapipe (Vulkan `1.4.305`) and `llvmpipe` (OpenGL `4.5`). Do not compare these FPS figures directly with hardware-GPU machines.

Receipt: `mc264_vps_360p.json` (`d3f39e78`, `52` timed / `54` kept runs). 2 vCPU (1C/2T) AMD EPYC-Rome (AVX2), 3.82 GiB RAM, Debian 13, Temurin OpenJDK `25.0.5.1`. **5/5 sweep** over both `sodium_vk` and `sodium_gl` on avg FPS, median FPS, P1 low, and `cold_startup_ms`.

| Suite (software rendering) | n (V/SV/SG/M) | `vanilla_vk` (avg / P1) | `sodium_vk` (avg / P1) | `sodium_gl` (avg / P1) | `marrow_vessel_vk` (avg / P1) | Avg vs Sod VK | Avg vs Sod GL | RSS MiB vs VK / GL |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| S1 640x360 RD 6 static | 3/3/3/3 | 24.9 / 16.0 | 36.5 / 23.9 | 37.3 / 25.0 | 46.8 / 30.4 | +28.2% | +25.5% | -64.7 / -9.1 |
| S2 640x360 RD 6 HUD + clouds | 2/3/3/3 | 20.4 / 15.6 | 26.0 / 17.7 | 28.5 / 20.5 | 34.4 / 23.7 | +32.3% | +20.6% | -85.4 / -11.6 |
| S3 640x360 RD 8 / SD 8 static | 2/3/3/3 | 20.1 / 14.3 | 25.8 / 17.4 | 28.5 / 20.7 | 31.4 / 22.6 | +21.9% | +10.3% | -121.3 / -89.4 |
| S4 854x480 RD 6 static | 1/2/2/2 | 21.3 / 15.7 | 27.7 / 17.8 | 29.3 / 19.2 | 36.6 / 22.9 | +32.0% | +24.8% | -39.7 / +23.5 |
| S5 640x360 RD 6 360° pan | 1/2/2/2 | 22.8 / 15.2 | 31.6 / 20.0 | 35.1 / 20.0 | 43.6 / 26.0 | +37.8% | +24.4% | -73.7 / -49.3 |

- **Additional `S1` arms:** `vanilla_gl` (1x) `29.7` avg / `22.5` P1; `marrow_bare_vk` (3x) `24.9` / `15.7`.

### RTX 5070 Ti (`adais`, Vulkan, `d3f39e78` partial `29/94` + `df001cf7` complete `97/97`)

Hardware: AMD Ryzen 9 9950X3D (16C/32T), RTX 5070 Ti (16,303 MiB, NVIDIA `617.42`, Vulkan `1.4.351`), 96 GiB DDR5-5600, Windows 11 Pro, OpenJDK `25.0.1`.

**Current `d3f39e78` receipt (`mc264_adais_1080p.json`, `status: "partial_host_contention"`, `29/94` clean):** `S1` is `13/15`, `S2` is `14/15`, and `S3` offscreen is `2/12` (`vanilla_vk` `1/3` `4,363.7` avg, `marrow_bare_vk` `1/3` `4,585.7` avg; `sodium_vk` and `marrow_vessel_vk` `0/3`). The remaining 11 suites (`0/52`) and ablation (`0/1`) await an idle window. VRAM is per-process WDDM dedicated GPU memory on `S1` `t1`.

| Suite | Arm | Clean n | Avg FPS | Med FPS | P1 low | P0.1 low | RSS pk / Priv (MiB) | WDDM VRAM | MAE /255 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| S1 Default VK (13/15) | `marrow_vessel_vk` | 3/3 | 2,117.8 | 2,339.2 | 787.0 | 571.9 | 4,193.7 / 5,974.8 | 265.2 MiB | 0.1147 |
| S1 Default VK (13/15) | `sodium_stack_vk` | 3/3 | 1,563.5 | 1,713.2 | 728.9 | 514.6 | 4,056.0 / 6,465.6 | - | 1.8784 |
| S1 Default VK (13/15) | `sodium_vk` | 3/3 | 1,538.9 | 1,676.2 | 677.7 | 525.8 | 4,040.2 / 6,331.3 | 457.2 MiB | 1.8787 |
| S1 Default VK (13/15) | `vanilla_vk` | 2/3 | 1,495.0 | 1,613.5 | 613.9 | 468.0 | 3,947.9 / 6,161.6 | 553.2 MiB | 0.1340 (self) |
| S1 Default VK (13/15) | `marrow_bare_vk` | 2/3 | 1,435.0 | 1,557.0 | 572.5 | 430.3 | 4,104.7 / 6,288.6 | - | 0.1100 |
| S2 DXGI flip (14/15) | `marrow_vessel_vk` | 2/3 | 3,451.6 | 3,977.2 | 873.2 | 435.3 | 4,132.2 / 6,020.1 | - | 0.4126 |
| S2 DXGI flip (14/15) | `sodium_stack_vk` | 3/3 | 2,518.0 | 2,842.5 | 902.9 | 398.3 | 4,145.2 / 6,556.3 | - | 1.9890 |
| S2 DXGI flip (14/15) | `sodium_vk` | 3/3 | 2,418.9 | 2,711.5 | 813.6 | 399.8 | 4,101.0 / 6,521.8 | - | 2.0266 |
| S2 DXGI flip (14/15) | `vanilla_vk` | 3/3 | 2,367.7 | 2,646.2 | 745.9 | 409.0 | 4,010.3 / 6,234.7 | - | 0.3329 (self) |
| S2 DXGI flip (14/15) | `marrow_bare_vk` | 3/3 | 2,300.8 | 2,506.9 | 717.5 | 404.8 | 4,214.7 / 6,315.9 | - | 0.2580 |

On `d3f39e78`, `marrow_vessel_vk` leads `sodium_vk` by `+37.6%` avg / `+16.1%` P1 on `S1` (`+35.5%` avg / `+8.0%` P1 vs `sodium_stack_vk`) and by `+42.7%` avg / `+7.3%` P1 on `S2` (`+37.1%` avg / `-3.3%` P1 vs `sodium_stack_vk`, `2/3` clean with `t3` pending).

**Complete prior `df001cf7` receipt (`mc264_adais_1080p_df001cf7.json`, `status: "complete"`, `97/97` clean across 14 suites + `1/1` ablation, pre-`#355`):** Stock `marrow_vessel_vk` won **12/13** Vulkan suites on avg, med, and P1 low (kept separate and never mixed into `d3f39e78`).

| Suite (`df001cf7`) | n | `vanilla_vk` (avg / P1) | `sodium_vk` (avg / P1) | `marrow_vessel_vk` (avg / P1) | Avg vs Sod | Med vs Sod | P1 vs Sod |
|---|---:|---:|---:|---:|---:|---:|---:|
| S1 1080p RD 12 VK | 3/3 | 1,477.9 / 598.5 | 1,510.5 / 661.5 | 2,051.1 / 787.0 | +35.8% | +38.2% | +19.0% |
| S2 1080p RD 12 DXGI | 3/3 | 2,480.3 / 785.2 | 2,536.0 / 932.1 | 3,636.2 / 1,089.7 | +43.4% | +44.8% | +16.9% |
| S3 1080p RD 12 offscreen (`if=2`) | 3/3 | 4,940.3 / 1,972.8 | 5,121.0 / 1,972.0 | 10,210.9 / 2,867.0 | +99.4% | +96.7% | +45.4% |
| 3440x1440 RD 12 VK | 2/2 | 960.1 / 461.0 | 998.0 / 511.8 | 1,249.4 / 558.9 | +25.2% | +26.9% | +9.2% |
| 3440x1440 RD 12 DXGI | 2/2 | 2,272.4 / 756.7 | 2,281.7 / 841.8 | 3,418.3 / 1,055.1 | +49.8% | +56.7% | +25.3% |
| 1080p RD 24 VK | 2/2 | 1,175.3 / 549.3 | 1,433.9 / 680.2 | 1,916.4 / 733.1 | +33.6% | +35.7% | +7.8% |
| 1080p RD 24 DXGI | 2/2 | 1,995.2 / 688.1 | 2,389.9 / 877.7 | 3,665.3 / 1,140.8 | +53.4% | +60.4% | +30.0% |
| 1080p RD 24 offscreen (`if=2`) | 1/1 | 3,434.0 / 1,346.6 | 4,206.0 / 1,748.9 | 9,299.4 / 2,801.1 | +121.1% | +142.5% | +60.2% |
| 1080p RD 12 HUD + clouds VK | 2/2 | 1,321.4 / 554.1 | 1,394.7 / 669.5 | 1,868.9 / 719.1 | +34.0% | +35.4% | +7.4% |
| 1080p RD 12 HUD + clouds DXGI | 1/1 | 2,229.7 / 681.8 | 2,204.9 / 809.2 | 3,125.4 / 934.8 | +41.7% | +46.7% | +15.5% |
| 1080p RD 12 360° pan VK | 2/2 | 1,353.2 / 571.9 | 1,420.1 / 635.9 | 1,762.1 / 661.2 | +24.1% | +34.0% | +4.0% |
| 1080p RD 12 360° pan DXGI | 2/2 | 2,288.7 / 716.1 | 2,347.3 / 818.1 | 3,027.0 / 867.6 | +29.0% | +43.2% | +6.0% |
| 1080p RD 12 flight DXGI (pre-#355) | 2/2 | 2,505.4 / 772.9 | 2,593.7 / 852.3 | 1,986.3 / 670.0 | -23.4% | -23.5% | -21.4% |

- **14th suite (`s1_1080p_rd12_gl`, 1/1):** `sodium_gl` scored `1,253.8` avg / `1,360.4` med / `601.3` P1 (stock `S1` `marrow_vessel_vk` is `+63.6%` avg). `sodium_stack_vk` (3/3): `S1` `1,542.9` / `723.1` (Vessel `+32.9%` avg), `S2` `2,614.3` / `977.3` (Vessel `+39.1%` avg). `S1` WDDM dedicated VRAM: `265.2 MiB` (Vessel) vs `585.5 MiB` (`sodium_vk`) and `553.2 MiB` (`vanilla_vk`).
- **Opt-in ablation (not a default row, 1/1):** `S1` default VK with `-Dmarrow.accel.async_present=true` reached `2,612.8` avg / `3,005.7` med / `1,221.8` P1 / `609.9` P0.1 (`+27.4%` avg vs stock Vessel, `+73.0%` avg vs `sodium_vk`, MAE `0.1221/255`).

### Visual parity vs Vanilla

Marrow + Vessel matches unmodified vanilla pixels within the ambient-entity (rabbit/animation) noise floor on static suites, while Sodium `0.9.4` defaults `pixel_filtering_mode: "NEAREST"` (Marrow preserves vanilla sub-texel anti-aliasing):

- **`blade` `S1` (`1920x1080`):** `marrow_vessel_vk` MAE `0.0209/255` full (`0.0001/255` upper half), below vanilla's own `t2`/`t3` vs `t1` self-diff (`0.0355` to `0.0654/255` full, `0.0321` to `0.0404/255` upper). `sodium_vk` is `1.7661/255` full (`0.7672/255` upper); `sodium_gl` is `2.0552/255`.
- **`air` (all 9 suites):** `marrow_vessel_metal` full-frame MAE `0.0100` to `0.2191/255` (upper half `0.0004` to `0.0537/255`; vanilla self-diff `0.1418/255` full, `0.0315/255` upper) vs `sodium_vk` `1.6697` to `2.4388/255`.
- **`vps` (static `S1`-`S4`):** `marrow_vessel_vk` `0.1074` to `0.4973/255` full (`0.0042` to `0.1099/255` upper; `S1` vanilla self-diff `0.3517/255`) vs `sodium_vk` `1.7003` to `1.9077/255` and `sodium_gl` `1.7141` to `2.6658/255`.
- **`adais` `d3f39e78` `S1` / `S2`:** `marrow_vessel_vk` `0.1147` / `0.4126/255` full (`0.0185` / `0.0146/255` upper; vanilla self-diff `0.1340` / `0.3329/255`) vs `sodium_vk` `1.8787` / `2.0266/255`.

### Honest caveats and trailing metrics

- **`blade` (RTX 3080 Ti Laptop):** `marrow_vessel_vk` trails on P0.1 low in 3 of 11 suites (all RD 12 DXGI): `S2` (`290.7` vs `363.2` `sodium_vk`, `-20.0%`; `-21.9%` vs `sodium_stack_vk` `372.1`), `S4_pan_dxgi` (`326.3` vs `403.6`, `-19.2%`), and `S4_hud_dxgi` (`292.9` vs `383.6`, `-23.6%`; `-27.8%` vs stack `405.6`); it wins P0.1 on the other 8/11 suites. Against `sodium_stack_vk`, P1 is `-1.2%` on `S2` (`702.0` vs `710.2`) and `-1.8%` on `S4_hud_dxgi` (`661.6` vs `673.9`). `cold_startup_ms` is `+4.0%` to `+9.6%` slower than `sodium_vk` (roughly matching `vanilla_vk`), while beating `sodium_stack_vk` by `-6.8%` to `-10.4%`. Peak RSS is lower than `sodium_vk` in 10/11 suites and `+0.1%` (`+3.3 MiB`) on `S3`.
- **`air` (Apple M4):** On macOS `27.0.1`, `WindowServer` caps `CAMetalLayer.nextDrawable` at `120 Hz` (hidden/unfocused) even with `enableVsync:false` and `displaySyncEnabled=NO`, so `S4e` is capped for all three arms (Vessel still saves `645.0 MiB` peak footprint vs `sodium_vk`). `sodium_vk` edges `marrow_vessel_metal` on P0.1 in `S3` (`608.4` vs `567.5`, `-6.7%`) and `S4c` (`119.8` vs `116.6`, `-2.6%`); Vessel wins P0.1 in the other 7/9 suites. In `S4c` (`inFlight=1`), `sodium_gl` has higher P1 (`178.8` vs `154.9`) at lower avg FPS (`375.9` vs `521.1`). During `S2`, `S4a`, `S4b`, and `S4c`, the display was awake and `WindowServer` sat at `~5-10%` CPU symmetrically across all interleaved arms, lowering P0.1 across every arm. In `S4f`, `sodium_vk` `t1` reported `650` loaded chunks (13 extra in-flight streaming chunks) vs `637` on all other `S4f` runs.
- **`vps` (2-vCPU Linux VPS):** Software rendering only (Mesa `25.0.7` Lavapipe/llvmpipe, no hardware GPU). On `S4` (`854x480`), `marrow_vessel_vk` peak RSS is `+23.5 MiB` above `sodium_gl` (`1,464.2` vs `1,440.7 MiB`, still `-39.7 MiB` below `sodium_vk`), and P0.1 is `15.6` vs `17.0` (`sodium_vk`) and `15.8` (`sodium_gl`).
- **`adais` (RTX 5070 Ti):** The `d3f39e78` receipt is partial (`29/94` clean) because sustained unrelated host builds blocked the strict idle gate; remaining suites are pending an idle window. On `S2`, `marrow_vessel_vk` P1 is `-3.3%` vs `sodium_stack_vk` (`873.2` vs `902.9`) with `t3` pending (`2/3` clean). Peak RSS on `S1`/`S2` is slightly above `sodium_vk` (`4,193.7` vs `4,040.2` and `4,132.2` vs `4,101.0 MiB`), while steady private memory is lower (`5,974.8` vs `6,331.3` and `6,020.1` vs `6,521.8 MiB`). On the complete prior `df001cf7` receipt, `fly_dxgi` trailed `sodium_vk` (`1,986.3` vs `2,593.7` avg, `-23.4%`; P1 `-21.4%`) before `#355` addressed synchronous per-frame `TerrainSwOccluder` rebuilds (and `pan_vk` P0.1 was `453.8` vs `456.7`, `-0.6%`); post-`#355` `fly_dxgi` on `adais` is pending the idle re-run, while `blade` (`+49.5%`) and `air` (`+28.5%`) are verified on `d3f39e78`.
