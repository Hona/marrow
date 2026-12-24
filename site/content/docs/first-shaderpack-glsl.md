---
title: Your first shaderpack with glsl
description: Compile an OptiFine or Iris style shaderpack archive into a verified CompiledPassGraph with packages/core/glsl, and understand how it differs from Bloodstream's 14 Signature Shaders and 30 classic presets.
---

Marrow's clean-room shaderpack compiler lives in `packages/core/glsl` (Tier 2, `caps: []`, depending only on `zip` and `text`). It reads a shaderpack `.zip` or in-memory `SourceMap`, resolves `#include` trees, parses `shaders.properties` and `block.properties`, extracts configurable options and `const` directives, and emits a topologically ordered `CompiledPassGraph` with exact draw buffers and ping-pong flip masks.

> [!IMPORTANT] Status
> Targets Minecraft 26.4.1 (JDK 25, SDK v3).

| Component | Input format | Execution model | Current status |
|---|---|---|---|
| Bloodstream native shaders | `Off` (`0`), `30` classic presets (`1..30`), and `14` Signature Shaders (`31..44`) in `packages/engine/gpu/shader_presets.blood` and `shader_styles.blood` | Native 11-pass HDR `Renderpearl` SPIR-V pipeline driven by a `512 B` `BSV2` packet (instant swap, no recompile) | Live on `26.4.1` Vulkan; Metal 3 SPIR-V to MSL 3.0 validated (live macOS capture pending) |
| glsl PassGraph compiler | Multi-pass `.zip` archives under `shaders/` (`shaders.properties`, `block.properties`, `.vsh`/`.fsh`/`.gsh`) | Full `#include` expansion, option scanning, stage fallback resolution, `program.*.enabled`, and `CompiledPassGraph` | Live in `packages/core/glsl` |
| glsl Vulkan 450 & `BSZP` v1 | Paired VS/FS stages from `compat.blood` (`vulkan.blood`, `vulkan_terrain.blood`, `vulkan_bundle.blood`) | Packs `std140` UBOs, compacts `set = 0` samplers, lowers `sampler2DShadow` to 4-tap PCF, adds `UberGpuBuffer` vertex pulling, and serializes `BSZP` v1 | Compiler live; `26.4.1` host runner in progress |

## 1. Shaderpack archive layout and ZIP safety bounds {#glsl-layout}

Every `.zip` loaded through `glsl.SourceMap.from_zip` or `glsl.compile_shaderpack_zip` is unpacked inside strict `zip` bounds before any GLSL text is scanned. Archives with path traversal, absolute paths, backslashes, or symlinks fail with `GlslErr.UnsafeArchivePath`, and archives with no readable files under `shaders/` fail with `GlslErr.NoShadersFound`.

:::files
- `my-pack.zip`
  - `shaders/` Root directory scanned by `SourceMap.from_zip` (one wrapper folder is also supported)
    - `shaders.properties` Profiles, UI screen layouts, `sliders`, `blend.*`, `alphaTest.*`, and `flip.<pass>.colortexN`
    - `block.properties` Maps namespaced block IDs and state filters to `mc_Entity.x` integers
    - `lib/tonemap.glsl` Shared helper included via `#include "/lib/tonemap.glsl"` or a relative path
    - `gbuffers_terrain.vsh` Opaque and cutout world geometry vertex stage (paired with `.fsh`)
    - `gbuffers_terrain.fsh` Writes `colortex0` albedo and `colortex1` encoded normals
    - `composite.vsh` Fullscreen post-process vertex stage (paired with `composite.fsh`)
    - `composite.fsh` Reads `colortex0`/`colortex1`, runs lighting or bloom, and flips written targets
    - `final.vsh` Final present vertex stage (paired with `final.fsh`)
    - `final.fsh` Tonemaps into the host backbuffer (`flip_mask == 0`)
:::

| Guard constant | Limit | Error returned when exceeded |
|---|---|---|
| MAX_ZIP_ENTRIES | `16,384` entries | `GlslErr.InvalidZip` |
| MAX_FILE_BYTES | `4,194,304` B (`4 MiB` per file) | `GlslErr.InvalidZip` |
| MAX_ZIP_TOTAL_BYTES | `134,217,728` B (`128 MiB` total uncompressed) | `GlslErr.InvalidZip` |
| MAX_ZIP_RATIO | `100` (100:1 deflate expansion ratio) | `GlslErr.InvalidZip` |
| MAX_SOURCE_MAP_BYTES | `67,108,864` B (`64 MiB` total loaded text) | `GlslErr.SourceMapTooLarge` |
| MAX_INCLUDE_DEPTH | `32` nested `#include` frames | `GlslErr.IncludeDepthExceeded` (cycles return `GlslErr.IncludeCycle`) |
| MAX_EXPANDED_BYTES | `16,777,216` B (`16 MiB` per expanded stage) | `GlslErr.OutputTooLarge` |

## 2. Properties, block IDs, and GLSL directives {#glsl-properties}

`glsl` handles `#include` paths with cycle and traversal guards, emits `#line` markers backed by `PreprocOutput.file_table` (and `ShaderPass.vertex_files` / `fragment_files`) so compiler errors map back to canonical pack paths, and scans `OptionKind.Toggle`, `OptionKind.Slider`, and `OptionKind.ConstSlider` declarations in deterministic sorted path order.

:::tabs
```text label=shaders.properties
# Profile inheritance and default overrides
profile.MEDIUM = BLOOM SHADOW_SAMPLES=4
profile.HIGH = profile.MEDIUM SHADOW_SAMPLES=8

# Override default ping-pong behavior on one target
flip.composite.colortex1 = false

# Render state and atmosphere flags
clouds = fancy
separateAo = true
```

```text label=block.properties
# Assign mc_Entity.x IDs with optional state filters
block.10008 = minecraft:water minecraft:kelp
block.10018 = minecraft:oak_leaves minecraft:spruce_leaves
block.10050 = minecraft:oak_slab:waterlogged=true
```

```text label=composite.fsh
#version 330 core
#define BLOOM
#define SHADOW_SAMPLES 4 // [2 4 8]
#include "/lib/tonemap.glsl"

const int colortex0Format = RGBA16F;
const int colortex1Format = R11F_G11F_B10F;

/* RENDERTARGETS: 0, 1 */
uniform sampler2D colortex0;
in vec2 v_uv;
layout(location = 0) out vec4 out_color;
layout(location = 1) out vec4 out_bloom;

void main() {
    vec3 c = texture(colortex0, v_uv).rgb;
    out_color = vec4(apply_tonemap(c), 1.0);
    out_bloom = vec4(max(c - vec3(1.0), vec3(0.0)), 1.0);
}
```
:::

When a fragment shader declares both `RENDERTARGETS` and legacy `DRAWBUFFERS`, `glsl.parse_draw_buffers` gives `RENDERTARGETS` precedence (supporting `colortex0..15` and `N` for disabled slots stored as `-1i8` in the 8-slot `draw_buffers: [i8; 8]` array). Buffer format constants such as `RGBA16F`, `RGBA8`, and `R11F_G11F_B10F` parse case-insensitively through `glsl.parse_colortex_format` into `FMT_RGBA16F` (`0x881Au16`), `FMT_RGBA8` (`0x8058u16`), and `FMT_R11F_G11F_B10F` (`0x8C3Au16`).

## 3. Compiling CompiledPassGraph, fallbacks, and ping-pong flip_mask {#glsl-pass-graph}

`compile_shaderpack_zip` (and `compile_shaderpack_map` for in-memory sources) collects every concrete `<stage>.vsh` and `<stage>.fsh` pair (preferring `shaders/world<dim_id>/` overrides when present) and orders them across seven `glsl.PassKind` phases: `Shadow`, `ShadowComp`, `Prepare`, `Gbuffers`, `Deferred`, `Composite`, and `Final`. Numbered stages (`shadowcomp1..99`, `prepare1..99`, `deferred1..99`, `composite1..99`) sort sequentially after their unnumbered base stage.

- **Stage inheritance fallbacks:** Calling `CompiledPassGraph.resolve_stage_binding` (backed by `glsl.stage_fallback_name`) walks the standard 5-step chain: `gbuffers_terrain_solid` -> `gbuffers_terrain` -> `gbuffers_textured_lit` -> `gbuffers_textured` -> `gbuffers_basic`, and sets `StageBinding.is_fallback` to `true` when inherited. Shadow sub-stages (`shadow_solid`, `shadow_cutout`, `shadow_water`) fall back to `shadow`.
- **Ping-pong `flip_mask`:** Fullscreen phases `PassKind.Prepare`, `PassKind.Deferred`, and `PassKind.Composite` flip every `colortex` bit in `write_colortex_mask` by default (`Shadow`, `ShadowComp`, `Gbuffers`, and `Final` default to `0`). `flip.<pass>.colortexN = true|false` in `shaders.properties` sets or clears individual bits. Each `ShaderPass` records `flip_state_before` and `flip_state_after` (`flip_state_before ^ flip_mask`), and `CompiledPassGraph.any_flipped_mask` tells the renderer which buffers actually need an `alt` texture.
- **Resource usage masks:** Static sampler scanning populates `read_colortex_mask`, `write_colortex_mask`, `shadow_mask` (`SHADOW_TEX0_BIT`, `SHADOW_TEX1_BIT`, `SHADOW_COLOR0_BIT`, `SHADOW_COLOR1_BIT`), and `depth_mask` (`DEPTH_TEX0_BIT`, `DEPTH_TEX1_BIT`, `DEPTH_TEX2_BIT`) so unused shadow maps or depth copies are never allocated.

```blood title=compile_pack.blood
namespace my_pack_tools

/// Compiles a shaderpack .zip for the Overworld (dim_id = 0) with the HIGH profile
/// and one explicit option override, returning the resolved pass graph.
pub fn compile_overworld(zip_bytes: [u8]) -> Result<glsl.CompiledPassGraph, glsl.GlslErr> {
    let overrides: Vec<glsl.OptionOverride> = Vec.new<glsl.OptionOverride>()
    overrides.push(glsl.OptionOverride.enable("BLOOM"))
    overrides.push(glsl.OptionOverride.set("SHADOW_SAMPLES", "8"))
    glsl.compile_shaderpack_zip(zip_bytes, 0i32, "HIGH", overrides.view_of())
}

/// Inspects a compiled graph for stage bindings, block IDs, and ping-pong parity.
pub fn inspect_graph(g: glsl.CompiledPassGraph) {
    let count: u64 = glsl.CompiledPassGraph.pass_count(g)
    let has_shadow: bool = glsl.CompiledPassGraph.has_shadow_pass(g)

    let water_id: Option<i32> = glsl.BlockIdTable.lookup(g.blocks, "minecraft:water", [])
    if glsl.CompiledPassGraph.resolve_stage_binding(g, "gbuffers_terrain_solid") is .Some(b) {
        assert b.pass_index.to_u64() < count
        assert b.resolved_stage.len() > 0u64
    }

    if g.passes.len() > 0u64 {
        let last: glsl.ShaderPass = g.passes[g.passes.len() - 1u64]
        assert last.flip_state_after == (last.flip_state_before ^ last.flip_mask)
        if last.kind == .Final {
            assert last.flip_mask == 0u16
        }
    }
    let _ = has_shadow
    let _ = water_id
}
```

## 4. Verified shaderpack compile counts {#glsl-verified-packs}

External `.zip` shaderpacks compile and link through `packages/core/glsl` at GLSL `330` and `410` Core without redistributing third-party pack files.

| Shaderpack | Shadow map | Core 330 & 410 | Status |
|---|---|---|---|
| BSL | `2048 px` | Linked | `26.4.1` `MRHI` in progress |
| Complementary Reimagined | `2048 px` | Linked | `26.4.1` `MRHI` in progress |
| MakeUp-UltraFast | `840 px` | Linked | `26.4.1` `MRHI` in progress |
| Bliss | `2048 px` | Linked | `26.4.1` `MRHI` in progress |

When targeting GLSL `410 Core` (where `layout(binding = N)` is rejected on samplers and UBOs), `glsl.UpgradeOpts.new(410u16)` enables `strip_layout_binding` automatically whenever `target_version <= 410` and returns the stripped `(uniform_name, binding)` pairs in `UpgradeResult.bindings` for explicit host binding.

```blood title=upgrade_core_410.blood
namespace my_pack_tools

/// Upgrades a legacy GLSL 120 fragment stage to GLSL 410 Core.
pub fn upgrade_for_macos(legacy_fsh: str) -> glsl.UpgradeResult {
    // target_version <= 410 enables strip_layout_binding automatically.
    let opts: glsl.UpgradeOpts = glsl.UpgradeOpts.new(410u16)
    glsl.upgrade_to_core(legacy_fsh, .Fragment, opts)
}
```

## 5. Bloodstream preset comparison {#glsl-visual}

The comparison below shows Marrow's single-pass Bloodstream LDR grading preset (captured on unmodified vanilla Minecraft `26.1.2`; `26.4.1` `Renderpearl` / `MRHI` recapture pending). The capture below contrasts untouched vanilla (`Off`) against Bloodstream's built-in **Complementary Reimagined** LDR grading preset.

:::compare
![Vanilla (Off)](/media/standalone-sunset-vanilla.webp)

![Bloodstream preset](/media/standalone-sunset-comp.webp)
:::

Captured directly on unmodified vanilla Minecraft 26.1.2 with standalone Marrow. This shows a built-in Bloodstream single-pass LDR grading preset, not an executed multi-pass .zip shaderpack.

## 6. Testing a shaderpack and hot-path helpers {#glsl-test}

Use `SourceMap.new` and `SourceMap.insert` inside `blood test` to verify your pack without touching disk, and guard format or directive lookups with `@budget(max_heap_allocs: 0)`.

```blood title=shader_tests.blood
@budget(max_heap_allocs: 0)
priv fn check_hdr_format(name: str) -> Option<u16> {
    glsl.parse_colortex_format(name)
}

test "minimal shaderpack resolves fallback and formats" {
    let files: glsl.SourceMap = glsl.SourceMap.new()
    let vsh: str = "#version 330 core\nvoid main() { gl_Position = vec4(0.0); }\n"
    let fsh: str = "#version 330 core\nout vec4 c;\nvoid main() { c = vec4(1.0); }\n"
    let hdr_fsh: str = "#version 330 core\nconst int colortex0Format = RGBA16F;\nout vec4 c;\nvoid main() { c = vec4(1.0); }\n"

    glsl.SourceMap.insert(mut files, "shaders/gbuffers_basic.vsh", vsh)
    glsl.SourceMap.insert(mut files, "shaders/gbuffers_basic.fsh", fsh)
    glsl.SourceMap.insert(mut files, "shaders/final.vsh", vsh)
    glsl.SourceMap.insert(mut files, "shaders/final.fsh", hdr_fsh)

    let empty_ov: Vec<glsl.OptionOverride> = Vec.new<glsl.OptionOverride>()
    let g: glsl.CompiledPassGraph = match glsl.compile_shaderpack_map(files, 0i32, "", empty_ov.view_of()) {
        .Ok(graph) => move graph,
        .Err(_) => {
            assert false
            return
        },
    }

    assert glsl.CompiledPassGraph.pass_count(g) == 2u64
    assert !glsl.CompiledPassGraph.has_shadow_pass(g)
    assert g.colortex_formats[0u64] == glsl.FMT_RGBA16F
    assert check_hdr_format("r11f_g11f_b10f") == .Some(glsl.FMT_R11F_G11F_B10F)

    if glsl.CompiledPassGraph.resolve_stage_binding(g, "gbuffers_terrain_solid") is .Some(b) {
        assert b.resolved_stage == "gbuffers_basic"
        assert b.is_fallback
    } else {
        assert false
    }
}
```

```sh title="Run the glsl test suite"
marrow test packages/core/glsl
```
