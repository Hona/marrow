import type { DocPage } from "../docsTypes";

export const ARCHITECTURE_EXTRA_GUIDES: DocPage[] = [
  // -------------------------------------------------------------------------
  // 1. Your first shaderpack with glsl
  // -------------------------------------------------------------------------
  {
    slug: "first-shaderpack-glsl",
    group: "Tutorials",
    title: "Your first shaderpack with glsl",
    short: "First shaderpack (glsl)",
    readTime: "6 min",
    summary:
      "Compile an OptiFine or Iris style shaderpack archive into a verified CompiledPassGraph with packages/core/glsl, and understand how it differs from Bloodstream's 30 built-in UBO grading presets.",
    blocks: [
      {
        type: "p",
        text: "Marrow's clean-room shaderpack compiler lives in `packages/core/glsl` (Tier 2, `caps: []`, depending only on `zip` and `text`). It reads a shaderpack `.zip` or in-memory `SourceMap`, resolves `#include` trees, parses `shaders.properties` and `block.properties`, extracts configurable options and `const` directives, and emits a topologically ordered `CompiledPassGraph` with exact draw buffers and ping-pong flip masks.",
      },
      {
        type: "callout",
        tone: "status",
        title: "Bloodstream presets vs. glsl Core-profile compiler",
        text: "[Bloodstream](https://github.com/MarrowMC/bloodstream), the shader mod, defaults to **Off** (`0`) and ships **30** built-in 28-float LDR grading presets (`31` catalog entries total) uploaded straight into `BloodUbo` for instant swapping with zero GLSL recompilation on standalone vanilla `1.21.1` and `26.1.2`. Those presets are original single-pass LDR grading approximations, not upstream third-party `.zip` shaderpacks. `packages/core/glsl` is the separate clean-room compiler for multi-pass OptiFine and Iris style `.zip` archives, including the GLSL `120` to `330` / `410` Core upgrader (`compat.blood`). Across 5 external packs x 3 dimensions, **1,200/1,200** pass pairs (**2,400/2,400** stages) pass `glslangValidator -l` at GLSL `330`/`410` Core over **101** `GlDispatch` ops; in `v10` live runs (`4109d78`) on unmodified vanilla `1.21.1`, **4/4** exited `0` with `0` GL/GLSL errors and `0` traps: `MakeUp-UltraFast` upper sky dome is fixed (`26.37% -> 5.68%` black, blue sky and clouds), `BSL` frame-1 `smooth_eye_sky` is fixed (toggle MAE `30.50 -> 4.06`, `+2f` vs `+81f` `0.93`, fused vs built-in `0.824`), and `Bliss` cold-start is fixed (`6.84% -> 0.16%`, fused `Bliss` vs solo `11.97 -> 3.934`). Follow-ups for `MakeUp -> Bliss` whiteout, `Complementary Reimagined` flat gray terrain and `v10` water-surface regression, `MakeUp` vertical dark faces, and `BSL` lower-horizon band remain active for `v11`; pre-water deferred + `depthtex1` copy (`057bfc8`/`6a56c03`), shadow-space `Matrix4f` reuse (`0ffc181`), and `oldLighting` flags (`1f9aa007`/`cfc5057a`) have since landed. Full 3-trial idle `bench-ab` FPS receipts remain in progress.",
      },
      {
        type: "table",
        headers: ["Component", "Input format", "Execution model", "Current status"],
        rows: [
          [
            "Bloodstream presets",
            "Default `Off` (`0`) plus `30` built-in `PackParams` entries (`pack_params` in `packages/engine/gpu/shader_presets.blood:281`)",
            "Single-pass LDR grading via a 28-float `BloodUbo` upload (instant swap, no recompile; not `.zip` packs)",
            "Live on standalone vanilla `1.21.1` and `26.1.2`",
          ],
          [
            "glsl PassGraph compiler",
            "Multi-pass `.zip` archives under `shaders/` (`shaders.properties`, `block.properties`, `.vsh`/`.fsh`/`.gsh`)",
            "Full `#include` expansion, option scanning, stage fallback resolution, and 7-phase `CompiledPassGraph`",
            "`v10` live `4/4` exit `0` on vanilla `1.21.1` (`4109d78`, `0` GL/GLSL errors, `0` traps); `v11` follow-ups active",
          ],
          [
            "glsl Core upgrader",
            "Legacy `#version 120`..`410 [compatibility]` `.vsh`, `.fsh`, `.gsh` stages (`packages/core/glsl/compat.blood`)",
            "Single token-aware pass to `#version 330 core` or `#version 410 core` (`strip_layout_binding` for macOS GL 4.1 Core)",
            "`1,200/1,200` pass pairs (`2,400/2,400` stages) pass `glslangValidator -l` across 5 packs x 3 dimensions at GLSL `330`/`410` Core",
          ],
        ],
      },
      {
        type: "h2",
        id: "glsl-layout",
        text: "1. Shaderpack archive layout and ZIP safety bounds",
      },
      {
        type: "p",
        text: "Every `.zip` loaded through `glsl.SourceMap.from_zip` or `glsl.compile_shaderpack_zip` is unpacked inside strict `zip` bounds before any GLSL text is scanned. Archives with path traversal, absolute paths, backslashes, or symlinks fail with `GlslErr.UnsafeArchivePath`, and archives with no readable files under `shaders/` fail with `GlslErr.NoShadersFound`.",
      },
      {
        type: "files",
        filesTitle: "my-pack.zip",
        files: [
          { path: "shaders/", dir: true, note: "Root directory scanned by `SourceMap.from_zip` (one wrapper folder is also supported)" },
          { path: "shaders.properties", depth: 1, note: "Profiles, UI screen layouts, `sliders`, `blend.*`, `alphaTest.*`, and `flip.<pass>.colortexN`" },
          { path: "block.properties", depth: 1, note: "Maps namespaced block IDs and state filters to `mc_Entity.x` integers" },
          { path: "lib/tonemap.glsl", depth: 1, note: "Shared helper included via `#include \"/lib/tonemap.glsl\"` or a relative path" },
          { path: "gbuffers_terrain.vsh", depth: 1, note: "Opaque and cutout world geometry vertex stage (paired with `.fsh`)" },
          { path: "gbuffers_terrain.fsh", depth: 1, note: "Writes `colortex0` albedo and `colortex1` encoded normals" },
          { path: "composite.vsh", depth: 1, note: "Fullscreen post-process vertex stage (paired with `composite.fsh`)" },
          { path: "composite.fsh", depth: 1, note: "Reads `colortex0`/`colortex1`, runs lighting or bloom, and flips written targets" },
          { path: "final.vsh", depth: 1, note: "Final present vertex stage (paired with `final.fsh`)" },
          { path: "final.fsh", depth: 1, note: "Tonemaps into the host backbuffer (`flip_mask == 0`)" },
        ],
      },
      {
        type: "table",
        headers: ["Guard constant", "Limit", "Error returned when exceeded"],
        rows: [
          ["MAX_ZIP_ENTRIES", "`16,384` entries", "`GlslErr.InvalidZip`"],
          ["MAX_FILE_BYTES", "`4,194,304` B (`4 MiB` per file)", "`GlslErr.InvalidZip`"],
          ["MAX_ZIP_TOTAL_BYTES", "`134,217,728` B (`128 MiB` total uncompressed)", "`GlslErr.InvalidZip`"],
          ["MAX_ZIP_RATIO", "`100` (100:1 deflate expansion ratio)", "`GlslErr.InvalidZip`"],
          ["MAX_SOURCE_MAP_BYTES", "`67,108,864` B (`64 MiB` total loaded text)", "`GlslErr.SourceMapTooLarge`"],
          ["MAX_INCLUDE_DEPTH", "`32` nested `#include` frames", "`GlslErr.IncludeDepthExceeded` (cycles return `GlslErr.IncludeCycle`)"],
          ["MAX_EXPANDED_BYTES", "`16,777,216` B (`16 MiB` per expanded stage)", "`GlslErr.OutputTooLarge`"],
        ],
      },
      {
        type: "h2",
        id: "glsl-properties",
        text: "2. Properties, block IDs, and GLSL directives",
      },
      {
        type: "p",
        text: "`glsl` handles `#include` paths with cycle and traversal guards, emits `#line` markers backed by `PreprocOutput.file_table` (and `ShaderPass.vertex_files` / `fragment_files`) so compiler errors map back to canonical pack paths, and scans `OptionKind.Toggle`, `OptionKind.Slider`, and `OptionKind.ConstSlider` declarations in deterministic sorted path order.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "shaders.properties",
            lang: "text",
            code: `# Profile inheritance and default overrides
profile.MEDIUM = BLOOM SHADOW_SAMPLES=4
profile.HIGH = profile.MEDIUM SHADOW_SAMPLES=8

# Override default ping-pong behavior on one target
flip.composite.colortex1 = false

# Render state and atmosphere flags
clouds = fancy
separateAo = true`,
          },
          {
            label: "block.properties",
            lang: "text",
            code: `# Assign mc_Entity.x IDs with optional state filters
block.10008 = minecraft:water minecraft:kelp
block.10018 = minecraft:oak_leaves minecraft:spruce_leaves
block.10050 = minecraft:oak_slab:waterlogged=true`,
          },
          {
            label: "composite.fsh",
            lang: "text",
            code: `#version 330 core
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
}`,
          },
        ],
      },
      {
        type: "p",
        text: "When a fragment shader declares both `RENDERTARGETS` and legacy `DRAWBUFFERS`, `glsl.parse_draw_buffers` gives `RENDERTARGETS` precedence (supporting `colortex0..15` and `N` for disabled slots stored as `-1i8` in the 8-slot `draw_buffers: [i8; 8]` array). Buffer format constants such as `RGBA16F`, `RGBA8`, and `R11F_G11F_B10F` parse case-insensitively through `glsl.parse_colortex_format` into `FMT_RGBA16F` (`0x881Au16`), `FMT_RGBA8` (`0x8058u16`), and `FMT_R11F_G11F_B10F` (`0x8C3Au16`).",
      },
      {
        type: "h2",
        id: "glsl-pass-graph",
        text: "3. Compiling CompiledPassGraph, fallbacks, and ping-pong flip_mask",
      },
      {
        type: "p",
        text: "`compile_shaderpack_zip` (and `compile_shaderpack_map` for in-memory sources) collects every concrete `<stage>.vsh` and `<stage>.fsh` pair (preferring `shaders/world<dim_id>/` overrides when present) and orders them across seven `glsl.PassKind` phases: `Shadow`, `ShadowComp`, `Prepare`, `Gbuffers`, `Deferred`, `Composite`, and `Final`. Numbered stages (`shadowcomp1..99`, `prepare1..99`, `deferred1..99`, `composite1..99`) sort sequentially after their unnumbered base stage.",
      },
      {
        type: "list",
        items: [
          "**Stage inheritance fallbacks:** Calling `CompiledPassGraph.resolve_stage_binding` (backed by `glsl.stage_fallback_name`) walks the standard 5-step chain: `gbuffers_terrain_solid` -> `gbuffers_terrain` -> `gbuffers_textured_lit` -> `gbuffers_textured` -> `gbuffers_basic`, and sets `StageBinding.is_fallback` to `true` when inherited. Shadow sub-stages (`shadow_solid`, `shadow_cutout`, `shadow_water`) fall back to `shadow`.",
          "**Ping-pong `flip_mask`:** Fullscreen phases `PassKind.Prepare`, `PassKind.Deferred`, and `PassKind.Composite` flip every `colortex` bit in `write_colortex_mask` by default (`Shadow`, `ShadowComp`, `Gbuffers`, and `Final` default to `0`). `flip.<pass>.colortexN = true|false` in `shaders.properties` sets or clears individual bits. Each `ShaderPass` records `flip_state_before` and `flip_state_after` (`flip_state_before ^ flip_mask`), and `CompiledPassGraph.any_flipped_mask` tells the renderer which buffers actually need an `alt` texture.",
          "**Resource usage masks:** Static sampler scanning populates `read_colortex_mask`, `write_colortex_mask`, `shadow_mask` (`SHADOW_TEX0_BIT`, `SHADOW_TEX1_BIT`, `SHADOW_COLOR0_BIT`, `SHADOW_COLOR1_BIT`), and `depth_mask` (`DEPTH_TEX0_BIT`, `DEPTH_TEX1_BIT`, `DEPTH_TEX2_BIT`) so unused shadow maps or depth copies are never allocated.",
        ],
      },
      {
        type: "code",
        lang: "blood",
        label: "compile_pack.blood",
        code: `namespace my_pack_tools

import glsl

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
}`,
      },
      {
        type: "h2",
        id: "glsl-verified-packs",
        text: "4. Verified shaderpack compile counts",
      },
      {
        type: "p",
        text: "These verified `compile_shaderpack_zip` results cover the clean-room `packages/core/glsl` frontend and Bloodstream runner (without redistributing third-party pack files in the repository). Uncontrolled dev-machine FPS numbers are omitted; standalone A/B receipts remain pending.",
      },
      {
        type: "table",
        headers: ["Shaderpack", "Shadow map config", "Core 330 & 410", "Runtime status"],
        rows: [
          ["BSL", "`2048 px`", "Compiles & links (100%)", "`v10` live (`4109d78`, `0` GL/GLSL errors); frame-1 `smooth_eye_sky` fixed (toggle MAE `30.50 -> 4.06`, `+2f` vs `+81f` `0.93`); lower-horizon band in `v11`"],
          ["Complementary Reimagined", "`2048 px`", "Compiles & links (100%)", "`v10` live (`4109d78`, `0` GL/GLSL errors); flat gray terrain and `v10` water-surface regression in `v11`"],
          ["MakeUp-UltraFast", "`840 px`", "Compiles & links (100%)", "`v10` live (`4109d78`, `0` GL/GLSL errors); upper sky dome fixed (`26.37% -> 5.68%` black); vertical dark faces in `v11`"],
          ["Bliss", "`2048 px`", "Compiles & links (100%)", "`v10` live (`4109d78`, `0` GL/GLSL errors); cold-start fixed (`6.84% -> 0.16%`, fused vs solo `11.97 -> 3.934`); `MakeUp -> Bliss` whiteout in `v11`"],
        ],
      },
      {
        type: "p",
        text: "Across 5 packs x 3 dimensions, `glsl.upgrade_to_core` (`packages/core/glsl/compat.blood`) passes **1,200/1,200** pass pairs (**2,400/2,400** stages) through `glslangValidator -l` from legacy GLSL `120` compatibility syntax to `#version 330 core` / `#version 410 core`. In `v10` live runs (`4109d78`) on unmodified vanilla `1.21.1`, **4/4** exited `0` with `0` GL/GLSL errors and `0` traps (`MakeUp-UltraFast` upper sky dome, `BSL` frame-1 `smooth_eye_sky`, and `Bliss` cold-start fixed); remaining defects (`MakeUp -> Bliss` whiteout, `Complementary Reimagined` flat gray terrain and `v10` water-surface regression, `MakeUp` vertical dark faces, and `BSL` lower-horizon band) are tracked for `v11`, with pre-water deferred + `depthtex1` copy (`057bfc8`/`6a56c03`), shadow-space `Matrix4f` reuse (`0ffc181`), and `oldLighting` flags (`1f9aa007`/`cfc5057a`) landed. Because macOS caps OpenGL at `4.1 Core` (where `layout(binding = N)` is rejected on samplers and UBOs), `glsl.UpgradeOpts.new(410u16)` enables `strip_layout_binding` automatically whenever `target_version <= 410` and returns the stripped `(uniform_name, binding)` pairs in `UpgradeResult.bindings` for `glUniform1i` and `glUniformBlockBinding`.",
      },
      {
        type: "code",
        lang: "blood",
        label: "upgrade_core_410.blood",
        code: `namespace my_pack_tools

import glsl

/// Upgrades a legacy GLSL 120 fragment stage for macOS OpenGL 4.1 Core.
pub fn upgrade_for_macos(legacy_fsh: str) -> glsl.UpgradeResult {
    // target_version <= 410 enables strip_layout_binding automatically.
    let opts: glsl.UpgradeOpts = glsl.UpgradeOpts.new(410u16)
    glsl.upgrade_to_core(legacy_fsh, .Fragment, opts)
}`,
      },
      {
        type: "h2",
        id: "glsl-visual",
        text: "5. Live Bloodstream preset comparison on vanilla 26.1.2",
      },
      {
        type: "p",
        text: "While live G-buffer and shadow frame wiring rolls out alongside live composite `BSL`, you can compare Marrow's live single-pass Bloodstream LDR grading presets right now on unmodified standalone vanilla Minecraft `26.1.2`. The capture below contrasts untouched vanilla (`Off`) against Bloodstream's built-in **Complementary Reimagined** LDR grading preset.",
      },
      {
        type: "demo",
        demo: {
          mode: "compare",
          kind: "image",
          seed: 0x6D6172726F77,
          pending: false,
          label: "Standalone vanilla 26.1.2: Off vs. Bloodstream built-in LDR preset",
          badge: "26.1.2 · standalone vanilla · Bloodstream LDR preset",
          command: "marrow drive cmd '/time set 12500' && marrow drive shot -o sunset-compare.png",
          before: {
            label: "Vanilla (Off)",
            note: "preset 0, untouched frame",
            src: "/media/standalone-sunset-vanilla.webp",
          },
          after: {
            label: "Bloodstream preset",
            note: "built-in single-pass LDR UBO grade (not a .zip pack)",
            src: "/media/standalone-sunset-comp.webp",
          },
          caption: "Captured directly on unmodified vanilla Minecraft 26.1.2 with standalone Marrow. This shows a built-in Bloodstream single-pass LDR grading preset, not an executed multi-pass .zip shaderpack.",
        },
      },
      {
        type: "h2",
        id: "glsl-test",
        text: "6. Testing a shaderpack and hot-path helpers",
      },
      {
        type: "p",
        text: "Use `SourceMap.new` and `SourceMap.insert` inside `blood test` to verify your pack without touching disk, and guard format or directive lookups with `@budget(max_heap_allocs: 0)`.",
      },
      {
        type: "code",
        lang: "blood",
        label: "shader_tests.blood",
        code: `@budget(max_heap_allocs: 0)
priv fn check_hdr_format(name: str) -> Option<u16> {
    glsl.parse_colortex_format(name)
}

test "minimal shaderpack resolves fallback and formats" {
    let files: glsl.SourceMap = glsl.SourceMap.new()
    let vsh: str = "#version 330 core\\nvoid main() { gl_Position = vec4(0.0); }\\n"
    let fsh: str = "#version 330 core\\nout vec4 c;\\nvoid main() { c = vec4(1.0); }\\n"
    let hdr_fsh: str = "#version 330 core\\nconst int colortex0Format = RGBA16F;\\nout vec4 c;\\nvoid main() { c = vec4(1.0); }\\n"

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
}`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Run the glsl test suite",
        code: `marrow test packages/core/glsl`,
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 2. Vessel and AOT bytecode patching
  // -------------------------------------------------------------------------
  {
    slug: "vessel-and-aot-patching",
    group: "Systems",
    title: "Vessel and AOT bytecode patching",
    short: "Vessel & AOT patching",
    readTime: "6 min",
    summary:
      "Why JVM-heap optimizations stay on the JVM via declarative AOT MCPT1 patches and MVMAP tables instead of per-call FFM bridges, while terrain meshing runs natively off-heap.",
    blocks: [
      {
        type: "p",
        text: "When optimizing Minecraft, the fastest path depends on **where the data lives**. Objects on the managed Java heap move under the garbage collector and are read millions of times per second by JIT-compiled vanilla bytecode. Crossing an FFM or JNI boundary on every call would copy or pin objects and block JIT inlining. Marrow splits the work along that exact memory boundary.",
      },
      {
        type: "callout",
        tone: "status",
        title: "Build and benchmark status",
        text: "`packages/core/patch` (`MCPT1`, `34` targets, `7,670 B`, `c4f3765`), and `packages/core/mappings` (`MVMAP`) compile and pass unit and property tests today, and `marrow fuse --compile` embeds `MCPT1` (`marrow/mcpt1`) directly into `.clot`. The unified multi-release `host-core` agent (`marrow-agent-core.jar`) passes all **41/41** registered `host-core` suites (`cfc5057a`, `0` warnings, `0` unregistered, registering `NativeShaderBridgeTest` `315` checks alongside `ProxyEntityFactoryTest`, `VesselLightSimTest`, `VesselServerAccelTest`, `VesselPerfBenchTest`, the prior 29-entry embedded `PatcherV2Test` golden (`ce20bb5`), `ShaderGbufferBridgeTest`, `ShaderShadowPassDriverTest`, and `VanillaPortBusBridgeTest`; 41 on JDK 25 with **0** `sun.misc.Unsafe` warnings, 3 repeated with forced JNI, 41 on JRE 8 when available) across all 3 Minecraft versions (`1.7.10`, `1.21.1`, `26.1.2`), backed by byte-exact `CrossLangWireTest` checks (**952/952** on JDK 25 FFM, forced JNI, and JRE 8) and **2,996** `javap`-verified `MVMAP` entries (`650` `1.7.10` + `1,129` `1.21.1` + `1,217` `26.1.2`, `413,273 B` total, `0` JAR errors, `412b72bb`). Full 3-trial idle `bench-ab` runs across all three machines are still in progress, so no FPS or RSS numbers are published yet.",
      },
      {
        type: "h2",
        id: "vessel-boundary",
        text: "1. Where each optimization runs: JVM AOT vs. native off-heap",
      },
      {
        type: "p",
        text: "Instead of running load-time Mixin and ASM bytecode weaving across hundreds of JARs, Marrow compiles declarative, mapping-neutral patch targets at fuse time into `.clot` section slot 6 (`pack.SECT_CLASS_PATCHES = 6u64`, key `marrow/mcpt1`). On cold launch, the unified multi-release `host-core` agent (`marrow-agent-core.jar`, `--release 8` base plus `META-INF/versions/25` FFM overlay, zero LOC cap) reads `MCPT1` plus `MVMAP`, injects minimal instructions using Java 25's built-in `java.lang.classfile.ClassFile` on `1.21.1` and `26.1.2` (or the zero-dependency `ClassFilePatcher` on Java 8 `1.7.10`), and saves transformed `.class` bytes to `.marrow/class-cache/` so warm boots skip rewriting. See [Architecture](/docs/architecture/) for the `host-core` and SPSC ring layout.",
      },
      {
        type: "table",
        headers: ["Workload", "Where data lives", "Marrow mechanism", "Why"],
        rows: [
          [
            "StateHolder neighbor tables (2 targets)",
            "JVM heap (`StateHolder`)",
            "`PatchKind.ReplaceFieldTable` into `VesselRuntime` (`populateNeighbours` `1.21.1`, `initializeNeighbors` `26.1.2`)",
            "Avoids copying GC-managed `BlockState` references across FFM on every `setValue` lookup",
          ],
          [
            "BakedQuad, VoxelShape & reload purge (6 targets)",
            "JVM heap (model reload)",
            "`PatchKind.DeduplicateReturn` on `FaceBakery.bakeQuad` (`1.21.1` and `26.1.2`), `Shapes.create`, and `VoxelShape.optimize`, plus `PatchKind.TailHook` on `ModelManager.apply` (`1.21.1` and `26.1.2` -> `VesselRuntime.endReload`)",
            "Canonicalizes identical Java instances once during reload (`PATCH_FLAG_RELOAD_SCOPED`) and purges reload pools when `ModelManager.apply` returns",
          ],
          [
            "DataFixers lazy init & optimize (3 targets)",
            "JVM heap (bootstrap)",
            "`PatchKind.LazyFieldInit` on `DataFixers.createFixerUpper` (`1.21.1`) and `DataFixers.DATA_FIXER` (`26.1.2`), plus `PatchKind.RedirectInvoke` on `DataFixers.optimize` (`1.21.1` and `26.1.2` -> `deferDataFixerOptimize`)",
            "Defers DFU graph construction and optimization until first access directly inside JVM bytecode",
          ],
          [
            "Entity & block-entity renderer cache (4 targets)",
            "JVM heap (render loop)",
            "`PatchKind.InjectCachedField` adding `marrow$cachedRenderer` on `EntityType` and `BlockEntityType`, plus `PatchKind.ReplaceFieldTable` on `EntityRenderDispatcher.getRenderer` and `BlockEntityRenderDispatcher.getRenderer` (`1.21.1` and `26.1.2` -> `getEntityRendererCached` / `getBlockEntityRendererCached`)",
            "Turns repeated hash-map lookups into a single JIT-inlined cached field read",
          ],
          [
            "Terrain meshing and batching (2 targets)",
            "Off-heap native memory",
            "Single `PatchKind.HeadVeto` per render layer (`LevelRenderer.renderSectionLayer` `1.21.1` / `ChunkSectionsToRender.renderGroup` `26.1.2`) into `MarrowBridge.onTerrainDraw`, backed by `chunk.BakedModelChunkMesher` + `TerrainRegionArena`",
            "Bulk flat-array meshing and `glMultiDrawElementsBaseVertex` submission amortize one boundary crossing over thousands of quads",
          ],
          [
            "Lightmap & entity render gating (3 targets)",
            "JVM heap (render loop)",
            "`PatchKind.HeadVeto` on `LightTexture.updateLightTexture` (`1.21.1`), `Lightmap.render` (`26.1.2`), and `EntityRenderDispatcher.shouldRender` (`1.21.1` and `26.1.2`) into `VesselRuntime` (`shouldSkipLightmapUpdate`, `shouldSkipLightmapRender`, `shouldSkipEntityRender`)",
            "Skips redundant lightmap updates and culled entity renders at method entry with zero-alloc fast paths",
          ],
        ],
      },
      {
        type: "h2",
        id: "vessel-mcpt1",
        text: "2. Building declarative MCPT1 patch tables",
      },
      {
        type: "p",
        text: "`packages/core/patch` (Tier 2, depending only on `wire`) defines the `MCPT1` binary IR: `MCPT_MAGIC` (`0x4D43_5054u32`), `MCPT_VERSION` (`1u32`), a `24 B` `MCPT_HEADER_BYTES` header, and fixed `64 B` `MCPT_ENTRY_BYTES` records pointing into a UTF-8 string pool. `PatchSetBuilder.finish` validates every field, sorts entries canonically by `(owner, member, desc, priority)`, rejects conflicting exclusive targets whose `[mc_min, mc_max]` version ranges overlap at the same priority (`PatchError.Conflict`), and seals the table with an IEEE CRC-32 checksum verified by `patch.mcpt_verify`.",
      },
      {
        type: "table",
        headers: ["PatchKind", "Exclusive?", "Effect on target method or class"],
        rows: [
          ["HeadHook", "No", "Invoke helper at method entry before original bytecode runs"],
          ["HeadVeto", "No", "Invoke helper at method entry and return early when it vetoes execution"],
          ["TailHook", "No", "Invoke helper immediately before every normal return"],
          ["DeduplicateReturn", "No", "Canonicalize a non-null return value through the helper"],
          ["ReplaceFieldTable", "Yes", "Replace a field-backed lookup table inside the target with a compact shared table"],
          ["LazyFieldInit", "Yes", "Defer eager field initialization until first access via the helper"],
          ["InjectCachedField", "Yes", "Inject a synthetic cached reference field declared by `member_mojang` and `desc_mojang`"],
          ["RedirectInvoke", "Yes", "Redirect matching invoke instructions inside the target to the helper"],
        ],
      },
      {
        type: "p",
        text: "`patch.vessel_aot_patch_set()` supplies all `34` built-in Vessel `MCPT1` targets (`7,670 B`, `25` client / `11` server active on `1.21.1` [`wire.MC_1_21_1 = 12101`] and `26.1.2` [`wire.MC_26_1_2 = 260102`], `0` on `1.7.10`, `20/20` owner classes verified with `0` `VerifyError`s via JDK 25 `ClassFile.of().verify`, `c4f3765`). Auxiliary flags such as `PATCH_FLAG_OPTIONAL`, `PATCH_FLAG_STATIC_TARGET`, `PATCH_FLAG_CLIENT_ONLY`, `PATCH_FLAG_SERVER_ONLY`, `PATCH_FLAG_PASS_THIS`, `PATCH_FLAG_PASS_ARGS`, and `PATCH_FLAG_RELOAD_SCOPED` are preserved verbatim in each 64-byte entry.",
      },
      {
        type: "code",
        lang: "blood",
        label: "build_mcpt.blood",
        code: `namespace my_patch_tool

import patch
import wire

/// Packs Vessel's 34 built-in AOT targets plus one optional custom hook into MCPT1 bytes.
pub fn build_patch_table() -> Vec<u8> fails { patch.PatchError } {
    let b: patch.PatchSetBuilder = patch.PatchSetBuilder.new()
    let builtin: Vec<patch.PatchTarget> = patch.vessel_aot_patch_set()
    patch.PatchSetBuilder.add_all(mut b, builtin.view_of())

    patch.PatchSetBuilder.add(mut b, patch.PatchTarget {
        owner_mojang: "net/minecraft/world/entity/EntityType",
        member_mojang: "marrow_custom_tag",
        desc_mojang: "Ljava/lang/Object;",
        mc_min: wire.MC_1_21_1,
        mc_max: wire.MC_26_1_2,
        priority: 200i16,
        kind: .InjectCachedField,
        helper_class: "com/marrow/bridge/VesselRuntime",
        helper_method: "resolveEntityRenderer",
        helper_desc: "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
        flags: patch.PATCH_FLAG_CLIENT_ONLY | patch.PATCH_FLAG_OPTIONAL,
    })

    let raw: Vec<u8> = patch.PatchSetBuilder.finish(move b)?
    assert patch.mcpt_verify(raw.view_of())
    assert patch.mcpt_count(raw.view_of()) == 35u32
    raw
}`,
      },
      {
        type: "h2",
        id: "vessel-mvmap",
        text: "3. Mapping resolution with MVMAP v1",
      },
      {
        type: "p",
        text: "`MCPT1` always records Mojang internal names (slash-separated, never `.`-separated). To rewrite obfuscated targets without shipping text parsers inside `marrow-agent-core.jar`, `packages/core/mappings` (`mvmap.blood`, Tier 2) compiles mappings into the compact `MVMAP` v1 binary table: an 8-byte magic header (`\"MVMAP\\0\\0\\1\"`), a `32 B` `MVMAP_HEADER_BYTES` header, `36 B` `MVMAP_ENTRY_BYTES` records sorted by `xxh64(canonical_key, 0)` for `O(log N)` binary search, a UTF-8 string pool, and a trailing `32 B` `MVMAP_CHECKSUM_BYTES` BLAKE3-256 digest. Built-in tables (`packages/core/mappings/builtin.blood`) ship **2,996** `javap`-verified entries across `1.7.10` (`650`, `70,626 B`), `1.21.1` (`1,129`, `139,593 B`), and `26.1.2` (`1,217`, `203,054 B`), `413,273 B` total, with `0` JAR errors (`412b72bb`).",
      },
      {
        type: "p",
        text: "Canonical keys separate segments with ASCII TAB (`0x09`), which cannot appear in JVM names or descriptors: `C\\t<class>`, `F\\t<owner>\\t<field>`, and `M\\t<owner>\\t<method>\\t<desc>`. On unobfuscated `26.1.2`, identity flags or direct names keep lookup trivial; on obfuscated `1.21.1` and `1.7.10`, the host resolves both the renamed symbol and its obfuscated descriptor with zero allocation.",
      },
      {
        type: "code",
        lang: "blood",
        label: "build_mvmap.blood",
        code: `namespace my_mapping_tool

import mappings
import wire

/// Builds and verifies a tiny MVMAP v1 lookup table for Minecraft 1.21.1.
pub fn demo_mvmap() -> Vec<u8> fails { mappings.MvmapError } {
    let b: mappings.MvmapBuilder = mappings.MvmapBuilder.new(wire.MC_1_21_1)
    let _ = mappings.MvmapBuilder.add_class(
        mut b,
        "net/minecraft/world/level/block/state/StateHolder",
        "dte",
    )
    let _ = mappings.MvmapBuilder.add_method(
        mut b,
        "net/minecraft/world/level/block/state/StateHolder",
        "populateNeighbours",
        "(Ljava/util/Map;)V",
        "a",
        "(Ljava/util/Map;)V",
    )

    let raw: Vec<u8> = mappings.MvmapBuilder.finish_checked(move b)?
    assert mappings.mvmap_verify(raw.view_of())
    assert mappings.mvmap_find_class(raw.view_of(), "net/minecraft/world/level/block/state/StateHolder") is .Some(_)
    raw
}`,
      },
      {
        type: "h2",
        id: "vessel-terrain",
        text: "4. Native off-heap terrain meshing",
      },
      {
        type: "p",
        text: "Once `HeadVeto` on `LevelRenderer.renderSectionLayer` (`1.21.1`) or `ChunkSectionsToRender.renderGroup` (`26.1.2`) hands a frame layer to `MarrowBridge.onTerrainDraw`, everything moves off the Java heap:",
      },
      {
        type: "steps",
        steps: [
          {
            title: "Mesh snapshots off-heap with BakedModelChunkMesher",
            text: "`chunk.BakedModelChunkMesher` (`chunk.baked_mesher_new` and `BakedModelChunkMesher.mesh_section` in `packages/engine/chunk/baked_mesher.blood`) reads an `18x18x18` `PaddedSection` against a flat CSR `BakedModelTable` and stitched `SpriteRect` table, writing packed vertices and indices into a reusable `BakedSectionMesh`.",
          },
          {
            title: "Pack 8x4x8 regions into shared VBO/EBO arenas",
            text: "`chunk.RegionOriginTable` and `gpu.TerrainRegionArena` group `256` chunk sections (`8x4x8`) into one contiguous region arena with `3 passes x 7 facing buckets = 21` `RegionBucketDraw` slices per slot. The `TerrainRegionArena` `#version 330 core` vertex shader (`packages/engine/gpu/shaders3d.blood`) pulls each section's origin by slot index instead of issuing per-section uniform updates.",
          },
          {
            title: "Submit via glMultiDrawElementsBaseVertex or MDI",
            text: "`chunk.MultiDrawBatch` (`counts`, `byte_offsets`, `base_vertices`) feeds `gpu.MdiTerrainPipeline` directly. `MdiBackend.Auto` picks `Indirect43` (`glMultiDrawArraysIndirect` with a triple-buffered `GL_DRAW_INDIRECT_BUFFER`) on GL 4.3+ or `ElementsBaseVertex32` (`sys.SysC.msys_gl_multi_draw_elements_base_vertex`) on GL 3.2 Core and macOS GL 4.1.",
          },
        ],
      },
      {
        type: "h2",
        id: "vessel-mods",
        text: "5. The performance mods",
      },
      {
        type: "p",
        text: "Marrow bundles no performance mods. They live in their own repository, [MarrowMC/vessel](https://github.com/MarrowMC/vessel). To measure any mods folder against vanilla or another loader, fuse it with `marrow fuse --compile <mods-dir> -o perf.clot` and pass it to `marrow bench-ab --clot perf.clot`.",
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 3. Multi-tier packages (Tier 0 to 7)
  // -------------------------------------------------------------------------
  {
    slug: "multi-tier-packages",
    group: "Systems",
    title: "Multi-tier packages (Tier 0 to 7)",
    short: "Multi-tier packages",
    readTime: "6 min",
    summary:
      "How Marrow's 67-package strict DAG (264 edges, Tier 0 prim through Tier 7 runtime), marrow check --strict-wiring, manifest v2 capability-scoped provide, and the MVT1 abi_vtable boundary keep builds acyclic and sandboxed.",
    blocks: [
      {
        type: "p",
        text: "Marrow organizes all **67** workspace members declared in `workspace.blood` (**264** dependency edges, **0** cycles, **0** upward deps, **0** refused tests, **0** strict-wiring violations) into **8** numbered tiers (`0` through `7`), enforced by `package_tier` and `find_workspace_dag_violation` in `cli/cmd_new_check.blood`. A strict upward-only graph stops circular imports, keeps OS and GPU symbols out of pure game math, and prevents every package from reinventing endian or hashing helpers.",
      },
      {
        type: "h2",
        id: "tiers-map",
        text: "1. The 67-package tier map (Tier 0 to 7)",
      },
      {
        type: "table",
        headers: ["Tier", "Count", "Role", "Packages"],
        rows: [
          [
            "Tier 0",
            "`1`",
            "Zero-dependency bedrock (`caps: []`, `deps: []`)",
            "`prim` (`bytes`, `json`, `math`, `mutf8`, `path`, `rng`, `sort`, `text`, `voxel`)",
          ],
          [
            "Tier 1",
            "`21`",
            "Core codecs, formats, and OS/GL leaf shims",
            "`wire`, `pack`, `math`, `image`, `sys`, `resource`, `graph`, `thermo`, `nbt`, `text`, `cmd`, `semver`, `audio`, `font`, `zip`, `input`, `expr`, `theme`, `http`, `bcfg`, `gl_api`",
          ],
          [
            "Tier 2",
            "`24`",
            "Higher-level engines, compilers, and ABI contracts",
            "`manifest`, `save`, `craft`, `layout`, `mesh`, `content`, `combat`, `ai`, `net`, `noise`, `anim`, `schematic`, `particle`, `diag`, `portal`, `chunk`, `video`, `launcher`, `mappings`, `abi_vtable`, `patch`, `glsl`, `component`, `datapack`",
          ],
          [
            "Tier 3",
            "`9`",
            "Mod SDK, storage, GPU renderer, and world runtime",
            "`marrow` (11-service capability-split mod SDK v2, 136 opcodes across `Core`, `Input`, `Assets`, `Net`, `Admin`, `UiV2`, `GpuV2`, `WorldRead`, `WorldWrite`, `Save`, `DataV2`, including `PortBus`, `Core.state_handle_{get,set}`, `Core.cfg_get_str`, `Core.event_context`, `Core.gui_screen_open/id`, `Core.camera_pose`, `WorldWrite.port_sync_state`, `WorldWrite.close_screen`, `DataV2.read_clot_section`, and `GpuV2.mesh_upload_v32/unregister`; plus deprecated v1 compatibility wrappers), `storage`, `progress`, `worldgen`, `bot`, `importer`, `gpu`, `world_mirror`, `world_pool`",
          ],
          [
            "Tier 4",
            "`1`",
            "Immediate-mode 2D pixel UI toolkit",
            "`ui`",
          ],
          [
            "Tier 5",
            "`4`",
            "Kits, headless test agent, and native CLI",
            "`agent`, `kit_studio`, `kit_vanilla`, `cli` (41 CLI commands)",
          ],
          [
            "Tier 6",
            "`6`",
            "Examples (`6`), plus all external mods",
            "Examples `vitals`, `optic`, `probe`, `siphon`, `ember`, `showcase`",
          ],
          [
            "Tier 7",
            "`1`",
            "Fused native `--cdylib` entrypoint",
            "`runtime`",
          ],
        ],
      },
      {
        type: "h2",
        id: "tiers-dag-rules",
        text: "2. Strict DAG rules and the Tier 6 mod rule",
      },
      {
        type: "list",
        items: [
          "**Strict inequality `Tier(dep) < Tier(pkg)`:** Applies to every dependency edge originating in Tiers `0..5` and `7`, and to every cross-tier edge out of Tier `6`. A Tier 2 package cannot depend on another Tier 2 package, and nothing in Tiers `0..6` may depend on `runtime`.",
          "**Intra-Tier-6 mod dependencies:** When both endpoints are Tier 6 mods (`is_mod == true`), `find_workspace_dag_violation` permits `Tier 6 -> Tier 6` edges (for example an addon mod depending on a library mod) and runs an iterative 3-color DFS (`0` unvisited, `1` visiting, `2` done) to reject self-loops and cycles with `DagViolation { pkg, dep, is_cycle: true }`.",
          "**Default tier for external mods:** Any unrecognized package with `is_mod == true` is assigned Tier `6` by `package_tier`; unrecognized workspace packages (`is_mod == false`) return `.None` and fail `marrow check`.",
        ],
      },
      {
        type: "h2",
        id: "tiers-strict-wiring",
        text: "3. Running marrow check --strict-wiring",
      },
      {
        type: "p",
        text: "`marrow check` always verifies the 8-tier DAG. Passing `--strict-wiring` runs `scan_strict_wiring` across the workspace and emits deterministic `WiringViolation` diagnostics for six repository-wide hygiene rules (add `--json` for CI scripts or `--blood` to include compiler checks). The workspace has **0** strict-wiring violations after moving all remaining harness scripts under `tests/` (`bench-ab`, `bench-all`, `mod-parity`, `capture-site`, `mc-driver`, and `test-tiers`, alongside mod auditing, 200-mod generation, baseline extraction, snapshot diffing, property suites, E2E runs, and recording) into the native `marrow` CLI.",
      },
      {
        type: "code",
        lang: "shell",
        label: "Verify DAG and wiring rules",
        code: `marrow check --strict-wiring
marrow check --strict-wiring --json`,
      },
      {
        type: "table",
        headers: ["Rule key", "What it catches", "Allowed exception"],
        rows: [
          ["endian_helper", "Duplicate local little-endian read/write helpers in `.blood` files", "Only `packages/core/prim/` and `packages/core/wire/`"],
          ["hex_nibble", "Duplicate local hex-nibble helpers in `.blood` files", "Only `packages/core/prim/` and `packages/core/wire/`"],
          ["clot_magic", "Manual quoted `CLOT` magic literals in `.blood` files", "Only `packages/core/pack/`"],
          ["non_blood_script", "Stray `.ts`, `.js`, `.mjs`, `.ps1`, `.sh`, or `.py` tooling scripts", "Browser frontend under `site/` and JVM scripts under `host/`"],
          ["hardcoded_user_path", "Hardcoded Windows user-profile paths in `.blood` source", "None"],
          ["em_dash", "Forbidden Unicode em dash (`U+2014`) in source", "None"],
        ],
      },
      {
        type: "table",
        headers: ["Verified check", "Result"],
        rows: [
          ["Workspace DAG", "`67` packages (`Tier 0..7`), `264` edges, `0` cycles, `0` upward deps, `0` strict-wiring violations"],
          ["Test suite & strict wiring", "`0` refused tests; `0` strict-wiring violations (all 6 legacy harness scripts retired); `8` `marrow prop` suites (`800/800` property checks)"],
          ["Single native CLI", "`41` CLI commands (including `mvmap`, `e2e`, `record`, `mc-driver`, `test-tiers`, `bench-ab`, `bench-all`, `mod-parity`, `capture-site`, `extract-baselines`, `prop`, `parity`, `snapshot`, `sdk install`, `audit-mods`, `gen-200-mods`)"],
          ["OpenGL dispatch & shaders", "`101` `GlDispatch` GL 3.3/4.1 Core ops; `4,096`-slot lazy multi-layer item icon atlas; zero-GL empty `HOOK_HUD_2D`; `1,200/1,200` pass pairs (`2,400/2,400` stages) pass `glslangValidator -l` across 5 packs x 3 dimensions at GLSL 330/410 Core; `100%` of live `gbuffers_*` + `shadow` stages compile and link (`22/22` geometry stages behind opt-in `bloodstream.gbuffers_enabled`; live G-buffer/shadow frame wiring in progress)"],
          ["MVMAP mappings", "`2,996` `javap`-verified entries across `1.7.10` (`650`: `128/188/334`, `70,626 B`), `1.21.1` (`1,129`: `273/223/633`, `139,593 B`), and `26.1.2` (`1,217`: `326/241/650`, `203,054 B`), `413,273 B` total, `0` JAR errors (`412b72bb`)"],
          ["Vanilla recipes & fonts", "`2,805/2,805` vanilla `1.21.1` + `26.1.2` recipes compiled (`0` dropped); active `ascii.png`, `nonlatin_european.png`, and `default.json` fonts from `ResourceManager` / JAR"],
          ["Host bridge & wire ABI", "`41/41` registered `host-core` suites (`marrow-agent-core.jar`, `0` unregistered, `0` warnings, `cfc5057a`, registering `NativeShaderBridgeTest` `315` checks alongside `ProxyEntityFactoryTest` `183/183`, `VesselLightSimTest` `260/260`, `VesselServerAccelTest` `583/583`, `VesselPerfBenchTest`, and `CrossLangWireTest` `952/952` on JDK 25 FFM, forced JNI, and JRE 8; 41 on JDK 25 with `0` `sun.misc.Unsafe` warnings, 3 repeated with forced JNI, 41 on JRE 8 when available) across all 3 MC versions (legacy `host/agent*` retired)"],
          ["Live 3-version world entry", "All `3/3` vanilla versions (`1.7.10`, `1.21.1`, `26.1.2`) enter a real world live with `17` mods (`0` traps); `0` tag/model load errors on `1.21.1`/`26.1.2`; `1.7.10` `a1d67353` resolved all `34/34` newly added Ender IO block fallback textures and filtered `5` missing `.ogg` `sounds.json` entries in `VirtualPackV2` (verified `34/34 ok` against `all17-v6-1.7.10.clot`); `176/176` JEI page-1 and page-2 icons filled (`all18-v5`; live `all18-v7` re-verification running alongside `8fb31cc9` `DefaultAttributes` fix)"],
          ["Native runtime sizes", "Win x64 `marrow.dll` `3.70 MiB` (`3,875,840 B`), `marrow-bridge-core.jar` `93,018 B`, `marrow-agent-core.jar` `1,994,483 B`, core total `5.69 MiB` (`5,963,341 B`; Fabric + API is `1.07x` and NeoForge is `2.61x` that size); macOS ARM64 `libmarrow.dylib` `3.59 MiB` (`3,760,704 B`, `blood 0.0.13`, `d006aaf`); `pack_clot` pending (`bundle_sizes.json`)"],
        ],
      },
      {
        type: "h2",
        id: "tiers-firewalls",
        text: "4. Two capability firewalls and manifest v2 provide",
      },
      {
        type: "p",
        text: "Every mod crosses **two** independent capability firewalls. First, `package.blood` sets `caps: []` and lists `marrow.blood` under `unloaded`, so the Blood compiler blocks ambient OS access (filesystem, sockets, processes) at compile time. Second, `marrow.blood` declares the engine capabilities and hooks the mod requests at fuse time.",
      },
      {
        type: "code",
        tabs: [
          {
            label: "package.blood (compiler firewall)",
            lang: "blood",
            code: `Package {
    name: "siphon"
    caps: []
    test_caps: [.Fs]
    unloaded: ["examples/siphon/marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
        Dep { name: "wire", caps: [] },
        Dep { name: "graph", caps: [] },
        Dep { name: "resource", caps: [] },
        Dep { name: "ui", caps: [] },
    ]
}`,
          },
          {
            label: "marrow.blood (engine firewall)",
            lang: "blood",
            code: `Mod {
    id: "siphon"
    name: "Siphon"
    version: "0.1.0"
    side: .Both
    mc: ["1.7.10", "1.21.1", "26.1.2"]
    caps: [.Gen, .Machine, .Hud, .Net]
    hooks: [.ServerTick, .ClientTick, .ChunkGen, .Hud2d, .NetS2c]
    deps: []
}`,
          },
          {
            label: "Generated v2 provide sandbox",
            lang: "blood",
            code: `// Emitted by manifest.emit_fused_dispatch_v2 for a mod with caps: [.Hud].
// Only the services granted by that mod's own caps_mask are in scope (non-transitive).
provide { marrow.Core = marrow.BmodCoreLayer(ctx), marrow.UiV2 = marrow.BmodUiLayer(ctx) } {
    vitals.on_hud_2d()
}`,
          },
        ],
      },
      {
        type: "p",
        text: "In `packages/core/manifest` v2, manifests can also declare `provides` virtual aliases (for example `\"logistics.energy@1\"`), `optional_deps`, `breaks`, and `exports`. If two compatible mods advertise the same virtual alias, the solver fails with `SolveError.AmbiguousProvides`. For privileged host capabilities (`CAP_FS`, `CAP_NET_RAW`, `CAP_PROCESS`), `solve_topo_with_allow_caps` ignores each manifest's own `allow_caps` field so neither a mod nor a pack can approve itself; only the caller's `root_allow_caps` grants them.",
      },
      {
        type: "p",
        text: "When generating dispatch code, `manifest.emit_fused_dispatch_v2` (and `manifest.emit_bmod_entry_shim` for dynamic `.bmod` mods) wraps each 0-argument hook invocation inside a strict lexical `provide { ... }` block that binds only the `marrow.*` layers unlocked by that mod's own `caps_mask` (`marrow.Core`, `Input`, `Assets`, `Net`, `Admin`, `UiV2`, `GpuV2`, `WorldRead`, `WorldWrite`, `Save`, `DataV2`). A helper dependency cannot silently widen its caller's grant: calling `marrow.Admin` without holding it fails compilation with `rejected service_wiring: this call needs marrow.Admin`. See [Your first mod](/docs/first-mod/) and [Architecture](/docs/architecture/) (which covers the unified multi-release `host-core` agent, `0xDDF946659267068C` ABI schema hash, and 5 disjoint `192 B` SPSC rings).",
      },
      {
        type: "h2",
        id: "tiers-abi-vtable",
        text: "5. The dynamic .bmod boundary (MVT1 abi_vtable)",
      },
      {
        type: "p",
        text: "External user-compiled `.bmod` libraries cannot link directly against Tier 7 `runtime` internals. Instead, `packages/core/abi_vtable` (Tier 2, depending only on `wire`) fixes a versioned `@repr(C)` C-ABI tagged with `ABI_VTABLE_MAGIC` (`0x4D56_5431u32`, `\"MVT1\"`) and `ABI_VTABLE_VERSION` (`1u32`). Every `.bmod` exports a single symbol named `BMOD_ENTRY_SYMBOL` (`\"bmod_entry\"`).",
      },
      {
        type: "table",
        headers: ["Struct", "Size and align", "Key fields", "Validation helpers"],
        rows: [
          [
            "BmodHeader",
            "`88 B` (`BMOD_HEADER_BYTES`), 8-byte aligned, zero implicit pad",
            "`magic`, `abi_version`, `struct_size`, `reserved`, `hooks_mask`, `caps_required`, `mod_id_hash`, plus `fn_init`, `fn_dispatch` (required non-zero), `fn_shutdown`, `fn_query`, `fn_save`, `fn_load`",
            "`check_bmod_load`, `bmod_header_encode`, `bmod_header_decode`, `bmod_header_validate_bytes`",
          ],
          [
            "MarrowServiceVtable",
            "`152 B` (`VTABLE_BYTES`), 8-byte aligned, zero implicit pad",
            "`magic`, `abi_version`, `struct_size`, `mod_slot` (`0..255`), `granted_caps`, `host_ctx`, `host_caps_mask`, `mc_code`, `reserved`, plus `VTABLE_FN_SLOT_COUNT` (`13`) `u64` trampolines (`SVC_COUNT = 11` services `SVC_CORE..=SVC_DATA`, `fn_log_call`, `fn_alloc_scratch`)",
            "`check_service_vtable`, `vtable_caps_check`, `vtable_checked_fn`, `vtable_validate_bytes`",
          ],
        ],
      },
      {
        type: "p",
        text: "Every service trampoline shares one signature (`SVC_TRAMPOLINE_SIG`: `(host_ctx: u64, mod_slot: u32, op: u32, in_ptr: u64, in_len: u32, out_ptr: u64, out_cap: u32) -> i32`) and returns `SVC_ERR_OK` (`0`) or a negative code (`SVC_ERR_DENIED`, `SVC_ERR_UNKNOWN_OP`, `SVC_ERR_BAD_ARG`, `SVC_ERR_TOO_SMALL`, `SVC_ERR_UNSUPPORTED`, `SVC_ERR_TRAP`). Because methods dispatch by `op` code over typed buffers, Marrow can add new SDK operations without shifting vtable offsets or changing the 152-byte struct size.",
      },
      {
        type: "code",
        lang: "blood",
        label: "check_bmod.blood",
        code: `namespace my_loader

import abi_vtable
import wire

/// Validates an external .bmod header against an approved capability and hook policy.
pub fn verify_hud_bmod(mod_id_hash: u64, fn_dispatch: u64) -> abi_vtable.VtableErr {
    let hdr: abi_vtable.BmodHeader = abi_vtable.BmodHeader {
        magic: abi_vtable.ABI_VTABLE_MAGIC
        abi_version: abi_vtable.ABI_VTABLE_VERSION
        struct_size: abi_vtable.BMOD_HEADER_BYTES.to_u32()
        reserved: 0u32
        hooks_mask: 1u64 << 2u32
        caps_required: abi_vtable.SVC_BIT_CORE | abi_vtable.SVC_BIT_UI
        mod_id_hash: mod_id_hash
        fn_init: 0u64
        fn_dispatch: fn_dispatch
        fn_shutdown: 0u64
        fn_query: 0u64
        fn_save: 0u64
        fn_load: 0u64
    }

    let allowed: u64 = abi_vtable.SVC_BIT_CORE | abi_vtable.SVC_BIT_UI
    let policy: abi_vtable.VtableCapsCheck = abi_vtable.vtable_caps_check(
        allowed,
        abi_vtable.VALID_HOOKS_MASK,
        allowed,
    )
    let _ = wire.MC_26_1_2
    abi_vtable.VtableCapsCheck.check_load(policy, hdr)
}`,
      },
      {
        type: "h2",
        id: "tiers-picking",
        text: "6. Picking the right tier for a new package",
      },
      {
        type: "steps",
        steps: [
          {
            title: "Start at the lowest tier that fits your dependencies",
            text: "List every workspace package your new package must import. Its tier must be strictly greater than `max(Tier(dep))` (unless it is a Tier 6 mod depending on another Tier 6 mod).",
          },
          {
            title: "Extend prim instead of adding another Tier 0",
            text: "Tier 0 contains only `prim`. Put pure, zero-allocation, zero-dependency helpers (endian reads, varints, hex, MUTF-8, math, sorting) in `prim` so every tier can share them.",
          },
          {
            title: "Keep pure formats in Tier 1 and compilers or rules in Tier 2",
            text: "Use Tier 1 for standalone codecs and leaf shims (`nbt`, `zip`, `bcfg`, `gl_api`). Use Tier 2 when you compose Tier 1 formats (`glsl` uses `zip` + `text`; `component` uses `wire` + `nbt`; `patch` uses `wire`).",
          },
          {
            title: "Place playable mods and examples in Tier 6",
            text: "Put every mod under `mods/<name>` (with `caps: []` and `unloaded: [\"mods/<name>/marrow.blood\"]`), then register the new workspace member in `workspace.blood` and `package_tier` in `cli/cmd_new_check.blood`, and run `marrow check --strict-wiring`.",
          },
        ],
      },
    ],
  },

  // -------------------------------------------------------------------------
  // 4. Data components and legacy NBT
  // -------------------------------------------------------------------------
  {
    slug: "data-components-and-nbt",
    group: "Content",
    title: "Data components and legacy NBT",
    short: "Components & NBT",
    readTime: "6 min",
    summary:
      "Preserve item durability, enchantments, lore, and custom NBT losslessly across 1.7.10, 1.21.1, and 26.1.2 using MCP1 component patches, MCD1 intern deltas, Java Modified UTF-8 in nbt, and meta_id checks in storage.",
    blocks: [
      {
        type: "p",
        text: "Minecraft `1.7.10` stores item metadata as a numeric `(damage, NBTTagCompound)` pair, while `1.21.1` and `26.1.2` use typed `DataComponentPatch` maps with explicit `!minecraft:...` removals. Marrow bridges both models through one canonical representation in `packages/game/component` (Tier 2, depending on `wire` and `nbt`), keeping hot inventory structs fixed-size and allocation-free.",
      },
      {
        type: "h2",
        id: "comp-model",
        text: "1. One compact item model across three versions",
      },
      {
        type: "p",
        text: "Plain items never allocate metadata. For cross-mod resource identity, `packages/game/content/reskey.blood` defines `content.CanonicalKey { kind: u8, id_hash: u64 }` where `id_hash = xxh64(\"namespace:path\", 0)` and bare names like `\"iron_ingot\"` normalize to `\"minecraft:iron_ingot\"` (`canonical_item_hash`, `canonical_parse_hash`). In `packages/game/resource`, an 8-byte `ResourceKey` packs a 4-bit `ResourceKind`, a 28-bit registry ID, and a 32-bit metadata identifier in bits `0..31` (`key_with_meta`, `key_meta_hash`, `key_base`), paired with `amount: i64` inside a 16-byte `ResourceStack`. Inside container transactions (`packages/game/storage/container_screen.blood`), `storage.SlotStack` carries `item_hash: u64`, `count: i32`, `max_stack: i32`, and `meta_id: u32`. See [Resources & canonical units](/docs/resources-and-units/).",
      },
      {
        type: "p",
        text: "In `packages/game/component`, `META_ID_EMPTY` (`0u32`) permanently maps to the canonical 12-byte empty `MCP1` patch and consumes zero arena bytes. Only items with non-empty component patches receive a non-zero `meta_id: u32` from `ComponentInternTable`.",
      },
      {
        type: "h2",
        id: "comp-mcp1",
        text: "2. Deterministic MCP1 component patches",
      },
      {
        type: "p",
        text: "`ComponentPatch` stores `ComponentEntry` records sorted ascending by `(key_hash, key_id)` where `key_hash = xxh64(key_id, 0)` (`component_key_hash`). Two patches with the same components added in different orders serialize to identical bytes, produce identical `patch_xxh64` and `patch_blake3` hashes, and always merge when stacked.",
      },
      {
        type: "table",
        headers: ["Constant", "Value", "Meaning"],
        rows: [
          ["PATCH_MAGIC", "`0x3150434Du32` (`\"MCP1\"`)", "Little-endian binary header magic for canonical patches"],
          ["PATCH_VERSION", "`1u16`", "Current `MCP1` wire version"],
          ["PATCH_HEADER_BYTES", "`12u64`", "Fixed patch header byte length (also the size of `empty_patch_bytes()`)"],
          ["PATCH_ENTRY_HEADER_BYTES", "`16u64`", "Fixed per-entry header length preceding each key and payload"],
          ["ENTRY_FLAG_REMOVED", "`1u8`", "Marks a `1.21+` `!minecraft:...` removal tombstone (payload must be empty)"],
          ["MAX_PATCH_BYTES", "`1,048,576u64` (`1 MiB`)", "Maximum total encoded patch size (`MAX_PATCH_ENTRIES = 1024`, `MAX_KEY_BYTES = 1024`)"],
          ["LEGACY_NBT_MAX_DEPTH", "`32u32`", "Maximum compound/list nesting accepted by `from_legacy_1710`"],
          ["LEGACY_NBT_MAX_NODES", "`4096u32`", "Maximum NBT nodes accepted by `from_legacy_1710`"],
        ],
      },
      {
        type: "p",
        text: "Built-in constants cover standard and Marrow components: `KEY_DAMAGE`, `KEY_MAX_DAMAGE`, `KEY_UNBREAKABLE`, `KEY_CUSTOM_NAME`, `KEY_ITEM_NAME`, `KEY_LORE`, `KEY_ENCHANTMENTS`, `KEY_STORED_ENCHANTMENTS`, `KEY_DYED_COLOR`, `KEY_TRIM`, `KEY_CUSTOM_DATA`, `KEY_BLOCK_ENTITY_DATA`, `KEY_CONTAINER`, `KEY_ENERGY` (`\"marrow:energy\"`), `KEY_FLUID` (`\"marrow:fluid\"`), `KEY_CUSTOM_MODEL_DATA`, `KEY_POTION_CONTENTS`, and `KEY_ATTRIBUTE_MODIFIERS`. Custom components use `ComponentId.RawNamed(str)` or `ComponentPatch.set_key`. Use `ComponentPatch.remove_key` or `ComponentPatch.remove` to emit an `ENTRY_FLAG_REMOVED` tombstone.",
      },
      {
        type: "code",
        lang: "blood",
        label: "build_patch.blood",
        code: `namespace my_items

import component

/// Builds a canonical MCP1 patch for a damaged, enchanted blade regardless of insert order.
pub fn make_blade_patch() -> component.ComponentPatch {
    let p: component.ComponentPatch = component.ComponentPatch.new()

    let dmg: Vec<u8> = component.encode_i32_payload(42i32)
    component.ComponentPatch.set_key(mut p, component.KEY_DAMAGE, dmg.view_of())

    let lore_lines: [str] = ["Forged in Marrow"]
    let lore: Vec<u8> = component.encode_lore_payload(lore_lines)
    component.ComponentPatch.set_key(mut p, component.KEY_LORE, lore.view_of())

    let ench: Vec<component.EnchantmentEntry> = Vec.new<component.EnchantmentEntry>()
    ench.push(component.EnchantmentEntry {
        id: .Named("minecraft:sharpness")
        level: 5i32
    })
    let ench_bytes: Vec<u8> = component.encode_enchantments_payload(ench.view_of())
    component.ComponentPatch.set_key(mut p, component.KEY_ENCHANTMENTS, ench_bytes.view_of())

    // Explicit 1.21+ removal tombstone (!minecraft:attribute_modifiers).
    component.ComponentPatch.remove_key(mut p, component.KEY_ATTRIBUTE_MODIFIERS)
    p
}`,
      },
      {
        type: "h2",
        id: "comp-intern-mcd1",
        text: "3. Reference-counted interning and MCD1 network deltas",
      },
      {
        type: "p",
        text: "`component.ComponentInternTable` (`packages/game/component/intern.blood`) maps validated canonical `MCP1` bytes to `meta_id: u32` inside a bounded arena with OOM DoS guards: `DEFAULT_MAX_ENTRIES` (`65,536`) and `DEFAULT_MAX_BYTES` (`16,777,216` B, `16 MiB`), customizable via `ComponentInternTable.with_limits`. Call `intern_patch` or `intern_canonical` to deduplicate and increment refcounts, `retain` and `release` as stacks are copied or destroyed, `compact` to reclaim dead arena bytes, and `can_stack` / `can_stack_items` for `O(1)` equality checks.",
      },
      {
        type: "p",
        text: "To sync newly interned patches across multiplayer without shipping full NBT on every slot update, `component` encodes zero-allocation `MCD1` frames (`DELTA_MAGIC = 0x3144434Du32`, `DELTA_VERSION = 1u16`, `DELTA_HEADER_BYTES = 24u64`) onto `INTERN_DELTA_CHANNEL` (`\"marrow:component_delta\"`) using `encode_intern_delta`, `decode_intern_delta`, and `ComponentInternTable.apply_intern_delta`.",
      },
      {
        type: "code",
        lang: "blood",
        label: "intern_and_sync.blood",
        code: `namespace my_sync

import component

test "intern deduplicates patches and roundtrips MCD1 delta" {
    let server: component.ComponentInternTable = component.ComponentInternTable.new()
    let client: component.ComponentInternTable = component.ComponentInternTable.new()

    let p: component.ComponentPatch = component.ComponentPatch.new()
    let dmg: Vec<u8> = component.encode_i32_payload(12i32)
    component.ComponentPatch.set_key(mut p, component.KEY_DAMAGE, dmg.view_of())

    let raw: Vec<u8> = component.encode_patch(p)
    let .Some(id1) = component.ComponentInternTable.intern_patch(mut server, p) else {
        assert false
        return
    }
    assert id1 != component.META_ID_EMPTY
    assert component.ComponentInternTable.refcount(server, id1) == 1u32

    let buf: Vec<u8> = Vec.filled<u8>(component.DELTA_HEADER_BYTES + raw.len(), 0u8)
    let written: u64 = component.encode_intern_delta(id1, raw.view_of(), mut buf.view_of_mut())
    assert written == component.DELTA_HEADER_BYTES + raw.len()

    let .Some(synced_id) = component.ComponentInternTable.apply_intern_delta(mut client, buf.view_of()) else {
        assert false
        return
    }
    assert synced_id == id1
    assert component.can_stack(id1, synced_id)
}`,
      },
      {
        type: "h2",
        id: "comp-legacy-1710",
        text: "4. Lossless 1.7.10 NBT bridge and flat-arena NbtDoc",
      },
      {
        type: "p",
        text: "`component.from_legacy_1710(damage, tag_nbt)` converts a `1.7.10` `ItemStack` (pass an empty slice when `stackTagCompound` is absent) into a canonical `ComponentPatch`. It maps `damage`, `Unbreakable`, `display.Name`, `display.Lore`, `display.color`, `ench`, `StoredEnchantments` (both numeric `EnchantId.Numeric` and string `EnchantId.Named`), `Energy`, `Fluid`, and `BlockEntityTag`. Every unrecognized key, including extra `display` sub-keys, is preserved verbatim inside canonically sorted `minecraft:custom_data`. `component.to_legacy_1710(patch)` reverses the conversion into `(damage, Vec<u8>)`.",
      },
      {
        type: "p",
        text: "For direct binary NBT, gzip/zlib streams, SNBT, and Anvil `.mca` region files, use `packages/core/nbt` (Tier 1, `caps: []`). `nbt.NbtDoc` stores tags (`TAG_END` through `TAG_LONG_ARRAY`) in flat `NbtNode` and `NbtChild` vectors with contiguous payload pools and iterative decoding (`decode_nbt`, `decode_nbt_rootless`, `decode_nbt_auto`, `encode_nbt`, `parse_snbt`, `to_snbt`, `mca_locate_chunk`, `mca_extract_chunk_nbt`).",
      },
      {
        type: "code",
        tabs: [
          {
            label: "1.7.10 round-trip (component)",
            lang: "blood",
            code: `namespace my_bridge

import component
import nbt

test "legacy 1.7.10 NBT roundtrips through ComponentPatch" {
    let doc: nbt.NbtDoc = nbt.NbtDoc.new()
    let _ = nbt.NbtDoc.put_byte(mut doc, doc.root, "Unbreakable", 1i8)
    let _ = nbt.NbtDoc.put_int(mut doc, doc.root, "CustomModFlag", 7i32)

    let raw_nbt: Vec<u8> = nbt.encode_nbt(doc)
    let .Some(patch) = component.from_legacy_1710(137i32, raw_nbt.view_of()) else {
        assert false
        return
    }
    assert component.ComponentPatch.has_key(patch, component.KEY_DAMAGE)
    assert component.ComponentPatch.has_key(patch, component.KEY_UNBREAKABLE)
    assert component.ComponentPatch.has_key(patch, component.KEY_CUSTOM_DATA)

    let back: (i32, Vec<u8>) = component.to_legacy_1710(patch)
    assert back.0 == 137i32
    assert back.1.len() > 0u64
}`,
          },
          {
            label: "Direct bounded NbtDoc (nbt)",
            lang: "blood",
            code: `namespace my_nbt

import nbt

/// Decodes raw, gzip, or zlib NBT with explicit size, depth, and node limits.
pub fn read_bounded(raw: [u8]) -> nbt.NbtDoc fails { nbt.NbtError } {
    nbt.decode_nbt_auto(raw, 1_048_576u64, 32u32, 4096u32)
}

/// Converts a single NBT document root into canonical SNBT text for diagnostics.
pub fn format_root(doc: nbt.NbtDoc) -> str {
    nbt.to_snbt(doc, doc.root)
}`,
          },
        ],
      },
      {
        type: "h2",
        id: "comp-mutf8",
        text: "5. Java Modified UTF-8 in nbt",
      },
      {
        type: "p",
        text: "Minecraft's binary NBT strings use Java's `DataInput`/`DataOutput` Modified UTF-8 rather than standard UTF-8. `packages/core/nbt/codec.blood` enforces strict Modified UTF-8 validation (matching `packages/core/prim/mutf8.blood` helpers `mutf8_validate`, `mutf8_decode_to_utf8`, and `utf8_encode_to_mutf8`) so names containing embedded NUL bytes or emoji outside the BMP round-trip cleanly across JVM saves instead of failing or corrupting bytes.",
      },
      {
        type: "table",
        headers: ["Byte sequence", "Code point range", "Handled by nbt codec"],
        rows: [
          ["0x01..=0x7F", "`U+0001..=U+007F` (ASCII)", "Accepted directly as 1 byte"],
          ["0xC0 0x80", "`U+0000` (embedded NUL)", "Accepted and decoded to `0x00`; raw `0x00` on the wire fails with `NbtError.BadUtf8`"],
          ["2-byte / 3-byte BMP", "`U+0080..=U+FFFF` (excluding surrogates)", "Accepted only in minimal (non-overlong) form"],
          ["6-byte CESU-8 pair", "`U+10000..=U+10FFFF` (supplementary, e.g. emoji)", "Accepted as paired high (`0xED 0xA0..0xAF 0x80..0xBF`) plus low (`0xED 0xB0..0xBF 0x80..0xBF`) surrogates; decoded to 4-byte UTF-8 inside `NbtDoc.strings`"],
          ["0xF0..=0xF4 or lone surrogates", "Invalid in Modified UTF-8", "Rejected with `NbtError.BadUtf8` (along with overlongs, reversed pairs, and truncated trails)"],
        ],
      },
      {
        type: "h2",
        id: "comp-storage-screen",
        text: "6. ContainerScreen meta_id preservation in storage",
      },
      {
        type: "p",
        text: "Interning alone is not enough if a click handler merges two stacks by item ID alone. The authoritative `ContainerScreen` and `SlotGroup` transaction engine in `packages/game/storage/container_screen.blood` (`storage.ContainerSession`, `storage.SlotStack`, `storage.apply_click`, `storage.route_quick_move`, and `storage.apply_jei_recipe_transfer`) preserves `meta_id: u32` across every slot movement, drag-split, quick-move, and recipe transfer.",
      },
      {
        type: "list",
        items: [
          "**Strict merge guard:** `storage.SlotStack.can_merge(a, b)` returns `true` only when both stacks are non-empty and match on **both** `item_hash` and `meta_id`. Shift-clicking a Sharpness V sword or damaged pickaxe never merges it into a plain stack.",
          "**Exact mass accounting:** `storage.compute_total_mass(session)` returns sorted `(item_hash, meta_id, total_count)` tuples across all real slots, and `storage.mass_of(totals, item_hash, meta_id)` / `storage.mass_totals_equal` let tests prove zero duplication and zero metadata wipe across `1.7.10`, `1.21.1`, and `26.1.2`.",
          "**Ghost slots stay zero-mass:** `SlotKind.GhostFilter` holds virtual filter templates without creating or destroying real items, and `SlotKind.MachineOutput` blocks inserting or swapping items back in.",
        ],
      },
      {
        type: "code",
        lang: "blood",
        label: "meta_id_guard.blood",
        code: `namespace my_storage_tests

import storage

test "distinct meta_id prevents enchantment or durability merge" {
    let sword_hash: u64 = 0x1122_3344_5566_7788u64
    let plain: storage.SlotStack = storage.SlotStack.new(sword_hash, 1i32, 64i32, 0u32)
    let enchanted: storage.SlotStack = storage.SlotStack.new(sword_hash, 1i32, 64i32, 7u32)
    let same_enchant: storage.SlotStack = storage.SlotStack.new(sword_hash, 1i32, 64i32, 7u32)

    assert !storage.SlotStack.can_merge(plain, enchanted)
    assert storage.SlotStack.can_merge(enchanted, same_enchant)

    let s: storage.ContainerSession = storage.ContainerSession.new(1u64, 1u32, 0i32, 0i32, 64i32, 0i32)
    let s0: u16 = storage.ContainerSession.add_slot(mut s, .PlayerMain, 0u8, 8i16, 84i16, 0i32, 0u64)
    let s1: u16 = storage.ContainerSession.add_slot(mut s, .PlayerMain, 0u8, 26i16, 84i16, 0i32, 0u64)
    let _ = storage.ContainerSession.set_slot(mut s, s0, plain)
    let _ = storage.ContainerSession.set_slot(mut s, s1, enchanted)

    let mass: Vec<(u64, u32, i64)> = storage.compute_total_mass(s)
    assert storage.mass_of(mass.view_of(), sword_hash, 0u32) == 1i64
    assert storage.mass_of(mass.view_of(), sword_hash, 7u32) == 1i64
}`,
      },
      {
        type: "code",
        lang: "shell",
        label: "Run component, nbt, and storage tests",
        code: `marrow test packages/game/component
marrow test packages/core/nbt
marrow test packages/game/storage`,
      },
    ],
  },
];