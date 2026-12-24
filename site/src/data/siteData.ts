import type { StatusTone } from "../components/StatusTag";
import type { CodeLang } from "../lib/highlight";

export interface CompareLook {
  id: string;
  name: string;
  short: string;
  src: string;
}

export const VANILLA_LOOK: CompareLook = {
  id: "vanilla",
  name: "Vanilla",
  short: "Vanilla",
  src: "/media/standalone-sunset-vanilla.webp",
};

// Built-in 28-float UBO post-process grading presets (plus a separate .zip PassGraph compiler in packages/core/glsl).
export const COMPARE_LOOKS: CompareLook[] = [
  { id: "comp", name: "Complementary Reimagined", short: "Complementary Reimagined", src: "/media/standalone-sunset-comp.webp" },
  { id: "unbound", name: "Complementary Unbound", short: "Complementary Unbound", src: "/media/standalone-sunset-unbound.webp" },
  { id: "bsl", name: "BSL", short: "BSL", src: "/media/standalone-sunset-bsl.webp" },
  { id: "solas", name: "Solas", short: "Solas", src: "/media/standalone-sunset-solas.webp" },
];

export const LOOK_BY_ID = Object.fromEntries(
  COMPARE_LOOKS.map((l) => [l.id, l])
) as Record<string, CompareLook>;

export interface HeroSlide {
  id: string;
  label: string;
  tag: string;
  src: string;
  videoSrc?: string;
  videoMp4Src?: string;
  alt: string;
  caption: string;
}

// Crisp standalone captures across 1.21.1 and 26.1.2 (Ender IO & JEI first for unmistakable mod proof and fast LCP).
export const HERO_SLIDES: readonly HeroSlide[] = [
  {
    id: "enderio-smelter",
    label: "Ender IO & JEI",
    tag: "1.21.1",
    src: "/media/mod-enderio-smelter.webp",
    alt: "Ender IO Alloy Smelter screen and JEI overlay on standalone vanilla 1.21.1",
    caption: "Alloy Smelter and JEI running standalone.",
  },
  {
    id: "rs2-grid",
    label: "Refined Storage 2",
    tag: "1.21.1",
    src: "/media/mod-rs2-grid.webp",
    alt: "Refined Storage 2 Grid screen with JEI overlay on standalone vanilla 1.21.1",
    caption: "Refined Storage 2 Grid and storage disks.",
  },
  {
    id: "mekanism-heatgen",
    label: "Mekanism",
    tag: "1.21.1",
    src: "/media/mod-mekanism-heatgen.webp",
    alt: "Mekanism Heat Generator screen with energy bar and JEI on standalone vanilla 1.21.1",
    caption: "Mekanism Heat Generator running standalone.",
  },
  {
    id: "laserio",
    label: "LaserIO beams",
    tag: "Clip",
    src: "/media/standalone-laserio-beams.webp",
    videoSrc: "/media/laserio-beams-loop.webm",
    videoMp4Src: "/media/laserio-beams-loop.mp4",
    alt: "Open-cage 3D Laser Nodes and depth-occluded dual-core beams",
    caption: "3D laser nodes and dual-core beams.",
  },
  {
    id: "native-ui",
    label: "Native pixel UI",
    tag: "26.1.2",
    src: "/media/standalone-showcase-dark.webp",
    alt: "Dark-slate Minecraft-native UI showcase on standalone vanilla 26.1.2",
    caption: "Integer-snapped panels on vanilla 26.1.2.",
  },
];

// Counts verified against cli/main.blood (registered_cli_subcommands), cli/cmd_new_check.blood (package_tier),
// packages/core/wire/lib.blood (HOOK_ACTIVE_COUNT), packages/sdk (13-service SDK v3 opcodes),
// packages/core/mappings/builtin.blood (MVMAP entries), packages/core/patch/spec.blood (MCPT1 targets),
// host/src/build-core.ps1 (host-core suites), CrossLangWireTest.java (wire checks),
// packages/core/pack/lib.blood (MAX_SECTIONS), and packages/game/datapack/c_tags.blood (C_TAG_COUNT).
export const SITE_COUNTS = {
  cliCommands: 41,
  workspacePackages: 67,
  workspaceEdges: 264,
  hooks: 45,
  sdkV2Opcodes: 169,
  mvmapEntries: 3339,
  mcptTargets: 34,
  hostCoreSuites: 13,
  crossLangWireChecks: 952,
  clotSections: 16,
  gradingPresets: 30,
  modPorts: 5,
  conventionalTags: 296,
} as const;

export interface ComingFromLink {
  label: string;
  slug: string;
}

export const COMING_FROM_LINKS: readonly ComingFromLink[] = [
  { label: "NeoForge", slug: "coming-from-neoforge" },
  { label: "Fabric", slug: "coming-from-fabric" },
  { label: "Forge 1.7.10", slug: "coming-from-forge-1710" },
  { label: "Mixin", slug: "coming-from-mixin" },
  { label: "Sodium & Iris", slug: "coming-from-sodium-iris" },
  { label: "ModularUI2", slug: "coming-from-modularui" },
  { label: "GeckoLib", slug: "coming-from-geckolib" },
];

export const SAMPLE_MOD_CODE = `namespace coords

/// Runs once per client tick.
pub fn on_client_tick() -> bool needs { marrow.Core } {
    let tick: u64 = marrow.Core.tick()
    if tick == 0u64 {
        return false
    }
    marrow.Core.log(marrow.LogLevel.Info, "coords: tick")
    true
}

/// Draws a sharp Minecraft-style HUD plate and label.
pub fn on_hud_2d() needs { marrow.Core, marrow.Ui } {
    let _tick: u64 = marrow.Core.tick()
    let panel: marrow.Rect = marrow.rect(16.0f32, 16.0f32, 160.0f32, 32.0f32)
    marrow.Ui.surface(panel, marrow.SurfaceStyle {
        mode: marrow.SURF_SOLID_RECT
        rgba0: 0x100A12D8u32
        rgba1: 0x100A12D8u32
        radius_px: 0u8
        border_half_px: 2u8
        uv: (0u16, 0u16, 0u16, 0u16)
        aux: (0u8, 0u8, 0u8, 0u8)
        flags: marrow.SURF_FLAG_BORDER
    })
    marrow.Ui.glyph_run("coords.lbl", "ready", 24.0f32, 26.0f32, 0u8, 1.0f32, 0xFAFAFAFFu32, marrow.GLYPH_FLAG_SHADOW)
}`;

export const SAMPLE_PACKAGE_CODE = `Package {
    name: "coords"
    caps: []
    unloaded: ["marrow.blood"]
    deps: [
        Dep { name: "marrow", caps: [] },
    ]
}`;

export const SAMPLE_TEST_CODE = `namespace coords

test "draws coordinates" {
    let sim = marrow.sim_new()
    provide { marrow.SimHost(sim) } {
        on_hud_2d()
    }
    let ok: bool = std.sync.Shared.with_mutex<marrow.SimState, bool>(
        sim,
        |mut st: marrow.SimState| -> bool {
            st.surfaces.len() == 1u64 && st.tree.len() == 1u64
        },
    )
    assert ok
    marrow.sim_close(move sim)
}`;

export const SAMPLE_MCP_CODE = `# Start the stdio MCP server (7 JSON-RPC tools)
marrow mcp --game-dir .marrow/run

# Or drive a running instance via CLI (uses MARROW_GAME_DIR)
marrow drive state --json
marrow drive tree
marrow drive act click coords
marrow drive wait 5
marrow drive shot --stage final after.png
marrow diff-png before.png after.png`;

// Mirrors examples/ember/blade.blood using Blood 0.0.12 + 0.0.13 syntax.
export const SLASH_CODE_CRIMSON_LINES = [
  "namespace ember",
  "",
  "/// Default Ember Blade slash arc color (0xRRGGBBAA).",
  "pub const DEFAULT_SLASH_RGBA: u32 = 0xDC1F3AFFu32",
  "",
  "/// Returns the default blade configuration for swings.",
  "pub fn blade_config() -> BladeConfig {",
  "    BladeConfig {",
  "        slash_rgba: DEFAULT_SLASH_RGBA,",
  "    }",
  "}",
] as const;

export const SLASH_CODE_ICE_LINES = [
  "namespace ember",
  "",
  "/// Default Ember Blade slash arc color (0xRRGGBBAA).",
  "pub const DEFAULT_SLASH_RGBA: u32 = 0x38BDF8FFu32",
  "",
  "/// Returns the default blade configuration for swings.",
  "pub fn blade_config() -> BladeConfig {",
  "    BladeConfig {",
  "        slash_rgba: DEFAULT_SLASH_RGBA,",
  "    }",
  "}",
] as const;

export type McVersion = "1.7.10" | "1.21.1" | "26.1.2";
export type OsId = "win" | "mac" | "linux";

export function getInstallCommand(mc: McVersion, os: OsId): { cmd: string; label: string } {
  const bootstrap =
    os === "win"
      ? "irm https://marrowmc.com/install.ps1 | iex"
      : "curl -fsSL https://marrowmc.com/install.sh | sh";
  return {
    label: os === "win" ? "PowerShell" : os === "mac" ? "macOS" : "Linux",
    cmd: `${bootstrap}
marrow install --prism <dir> --mc ${mc}
marrow new my-mod && marrow test my-mod`,
  };
}

// Metadata consumed by /playground
export interface CapDef {
  id: string;
  bit: number;
  group: "engine" | "host";
  service: string;
  desc: string;
}

export const CAP_DEFS: CapDef[] = [
  { id: "Render", bit: 0, group: "engine", service: "marrow.Gpu", desc: "FOV, camera override, textures, instanced meshes, and lines." },
  { id: "WorldRead", bit: 1, group: "engine", service: "marrow.WorldRead, marrow.Data", desc: "Read block state IDs, entities, and packed data tables." },
  { id: "WorldWrite", bit: 2, group: "engine", service: "marrow.WorldWrite, marrow.Save", desc: "Mutate blocks, entities, inventories, and per-world save blobs." },
  { id: "Input", bit: 3, group: "engine", service: "marrow.Input", desc: "Read keys, logical player actions, view angles, pointer, scroll, and typed chars." },
  { id: "Hud", bit: 4, group: "engine", service: "marrow.Ui", desc: "Emit 2D HUD surfaces, glyph runs, controls, semantic UI tree nodes, and read the open client menu." },
  { id: "Assets", bit: 5, group: "engine", service: "marrow.Assets, marrow.Data", desc: "Read packaged mod assets, localization, and packed data tables." },
  { id: "Net", bit: 6, group: "engine", service: "marrow.Net", desc: "Send and receive framed packets over PacketArena / blood:raw." },
  { id: "Gen", bit: 7, group: "engine", service: "marrow.Data", desc: "Emit chunk column heights, biomes, and ores during generation." },
  { id: "Machine", bit: 8, group: "engine", service: "marrow.Data", desc: "Register data-driven machine pools, storage ports, and transport graphs." },
  { id: "Host", bit: 9, group: "engine", service: "marrow.Admin", desc: "Run server commands, broadcast chat, and adjust weather or time." },
  { id: "InputWrite", bit: 10, group: "engine", service: "marrow.InputWrite", desc: "Hold or click logical player actions and turn the local player view (client-only)." },
  { id: "MenuWrite", bit: 11, group: "engine", service: "marrow.MenuWrite", desc: "Click slots, buttons, recipes, and merchant trades in the open client container menu (client-only)." },
  { id: "Fs", bit: 16, group: "host", service: "std.sys.Fs", desc: "Direct filesystem access outside config/marrow.bcfg." },
  { id: "NetRaw", bit: 17, group: "host", service: "std.sys.Net", desc: "Arbitrary TCP/UDP sockets outside the game channel." },
  { id: "Process", bit: 18, group: "host", service: "std.sys.Process", desc: "Spawn external operating-system processes." },
];

// Core hook subset displayed in /playground (45 active hooks total in packages/core/wire).
export const HOOK_DEFS = [
  { id: "HOOK_INIT", bit: 0, fn: "on_init", label: "Init" },
  { id: "HOOK_SHUTDOWN", bit: 1, fn: "on_shutdown", label: "Shutdown" },
  { id: "HOOK_CLIENT_TICK", bit: 2, fn: "on_client_tick", label: "Client tick" },
  { id: "HOOK_SERVER_TICK", bit: 3, fn: "on_server_tick", label: "Server tick" },
  { id: "HOOK_FRAME_BEGIN", bit: 4, fn: "on_frame_begin", label: "Frame begin" },
  { id: "HOOK_WORLD_POST", bit: 5, fn: "on_world_post", label: "World post" },
  { id: "HOOK_HUD_2D", bit: 6, fn: "on_hud_2d", label: "HUD 2D" },
  { id: "HOOK_INPUT", bit: 8, fn: "on_input", label: "Input" },
  { id: "HOOK_CHUNK_GEN", bit: 10, fn: "on_chunk_gen", label: "Chunk gen" },
  { id: "HOOK_NET_S2C", bit: 14, fn: "on_net_s2c", label: "Net S2C" },
];

export interface ClotSection {
  id: number;
  name: string;
  magic?: string;
  group: "core" | "content";
  lookup: string;
  offsetHex: string;
  bytes: number;
  elems: string;
  desc: string;
  record: string;
}

// All 16 aligned CLOTIMG1 sections from packages/core/pack/lib.blood (example 64-byte-aligned layout).
export const CLOT_SECTIONS: ClotSection[] = [
  {
    id: 0,
    name: "MOD_TABLE",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x000140",
    bytes: 6400,
    elems: "200 mods",
    desc: "Fixed 32-byte records storing ID span, side, version span, caps_mask, and hooks_mask.",
    record: "id_off: u32, id_len: u16, side: u8, tier_flags: u8, ver_off: u32, ver_len: u32, caps_mask: u64, hooks_mask: u64",
  },
  {
    id: 1,
    name: "TOPO_ORDER",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x001A40",
    bytes: 448,
    elems: "200 u16",
    desc: "Deterministic Kahn topological execution order computed once during marrow fuse.",
    record: "[u16; mod_count] padded to 64 B",
  },
  {
    id: 2,
    name: "HOOK_TABLES",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x001C00",
    bytes: 2048,
    elems: "64 hooks",
    desc: "Per-hook compact mod-index arrays so dispatch touches only subscribed slots.",
    record: "64 x (offset_bytes: u32, count: u32) + [u16] index lists",
  },
  {
    id: 3,
    name: "CAP_BITMAP",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x002400",
    bytes: 1600,
    elems: "200 u64",
    desc: "Engine (bits 0..9) and host (bits 16..18) capability masks per mod slot.",
    record: "[u64; mod_count]",
  },
  {
    id: 4,
    name: "ASSET_VFS",
    group: "core",
    lookup: "O(log N)",
    offsetHex: "0x002A40",
    bytes: 48128,
    elems: "1,718 files",
    desc: "SoA table sorted by xxh64(ns:path). Binary search returns a zero-alloc [u8] slice.",
    record: "hashes[N], path_offs[N], path_lens[N], data_offs[N], data_lens[N], flags[N]",
  },
  {
    id: 5,
    name: "BIN_TABLES",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x00E640",
    bytes: 184320,
    elems: "Registry blobs",
    desc: "Pre-serialized binary registry tables packed ahead of launch with zero JSON parsing.",
    record: "64-byte-aligned serialized binary registry directory",
  },
  {
    id: 6,
    name: "CLASS_PATCHES",
    group: "core",
    lookup: "O(log N)",
    offsetHex: "0x03B640",
    bytes: 61440,
    elems: "14 classes",
    desc: "AOT pre-patched .class blobs indexed by xxh64(jvm_name) for zero-transform warm boots.",
    record: "(hash: u64, off: u64, len: u32, orig_hash: u64)",
  },
  {
    id: 7,
    name: "TEX_ATLAS",
    group: "core",
    lookup: "O(log N)",
    offsetHex: "0x04A640",
    bytes: 262144,
    elems: "12 atlases",
    desc: "Packed 16-byte texture headers followed by u64 name hashes for direct GPU upload.",
    record: "TexHeader { w: u32, h: u32, channels: u32, data_off: u32 } + hashes[N]",
  },
  {
    id: 8,
    name: "SHADER_CACHE",
    group: "core",
    lookup: "O(log N)",
    offsetHex: "0x08A640",
    bytes: 98304,
    elems: "30 presets",
    desc: "SoA shader blob table sorted by xxh64(id) holding Bloodstream preset parameters and GLSL 330 templates.",
    record: "hashes[N] + PresetDesc[30] + template slices",
  },
  {
    id: 9,
    name: "DATA_ARENA",
    group: "core",
    lookup: "O(1)",
    offsetHex: "0x0A2640",
    bytes: 383488,
    elems: "Byte pool",
    desc: "Immutable 64-byte-padded byte pool referenced directly by offsets across sections 0..15.",
    record: "Raw immutable [u8] slice (0 heap copies)",
  },
  {
    id: 10,
    name: "CONTENT_DEFS",
    magic: "MCDF",
    group: "content",
    lookup: "O(1)",
    offsetHex: "0x100040",
    bytes: 49152,
    elems: "16 tables",
    desc: "Declarative blocks, items, tools, armor, fluids, and tags packed into fixed-stride tables.",
    record: "MCNT v1 header (0x4D434E54) + 16 fixed-stride tables + optional MSHP shapes",
  },
  {
    id: 11,
    name: "RECIPE_GRAPH",
    magic: "MRCP",
    group: "content",
    lookup: "O(1) trigram",
    offsetHex: "0x10C040",
    bytes: 131072,
    elems: "52,042 recipes",
    desc: "Recipe graph v2 (shaped, shapeless, and machine inputs) paired with a frozen trigram search index.",
    record: "MRC2 header (0x3243524D) + SoA recipes + inverted trigram postings",
  },
  {
    id: 12,
    name: "MODELS_PACK",
    magic: "MMDL",
    group: "content",
    lookup: "O(log N)",
    offsetHex: "0x12C040",
    bytes: 163840,
    elems: "3,644 models",
    desc: "Baked static block quads, 47-tile connected-texture rules, and multi-part skeletal rigs.",
    record: "MMDL header (0x4C444D4D) + Vertex32 quads + CTM masks + rig bones",
  },
  {
    id: 13,
    name: "LOCALIZATION",
    magic: "MLOC",
    group: "content",
    lookup: "O(log N)",
    offsetHex: "0x154040",
    bytes: 71232,
    elems: "384 langs",
    desc: "Per-locale sorted UTF-8 localization tables returning zero-copy string slices by xxh64 key.",
    record: "MLOC header (0x434F4C4D) + locale directory + sorted (hash: u64, off, len)",
  },
  {
    id: 14,
    name: "ENTITIES_COMBAT",
    magic: "MECB",
    group: "content",
    lookup: "O(1)",
    offsetHex: "0x165680",
    bytes: 40960,
    elems: "5 sub-tables",
    desc: "Entity archetypes, gear attributes, combat damage types, loot tables, and advancement nodes.",
    record: "MECB header (0x4243454D) + entity, gear, combat, loot, advancement slices",
  },
  {
    id: 15,
    name: "WORLDGEN_DIMS",
    magic: "MWGN",
    group: "content",
    lookup: "O(1)",
    offsetHex: "0x16F680",
    bytes: 65536,
    elems: "4 sub-tables",
    desc: "Density functions, biome palettes, structure pools, and custom dimension sky/fog descriptors.",
    record: "MWGN header (0x4E47574D) + density, biome, structure, dimension tables",
  },
];

// Canonical 7 topological PassKind phases from packages/core/glsl/pass_graph.blood.
export interface GlslPipelinePhase {
  id: string;
  label: string;
  stage: string;
  role: string;
}

export const GLSL_PIPELINE_PHASES: readonly GlslPipelinePhase[] = [
  { id: "shadow", label: "Shadow", stage: "shadow", role: "Depth and shadowcolor geometry pass" },
  { id: "shadowcomp", label: "ShadowComp", stage: "shadowcomp*", role: "Post-shadow fullscreen compute/composite" },
  { id: "prepare", label: "Prepare", stage: "prepare*", role: "Pre-gbuffer fullscreen preparation" },
  { id: "gbuffers", label: "Gbuffers", stage: "gbuffers_*", role: "Terrain, entity, sky, and hand geometry" },
  { id: "deferred", label: "Deferred", stage: "deferred*", role: "Post-opaque fullscreen lighting" },
  { id: "composite", label: "Composite", stage: "composite*", role: "Post-translucent effects and ping-pong" },
  { id: "final", label: "Final", stage: "final", role: "Tonemap and present to host backbuffer" },
];

export interface GlslVerifiedPack {
  id: string;
  name: string;
  shadowResPx: number;
  summary: string;
  highlights: readonly string[];
  status: string;
}

// External OptiFine/Iris shaderpacks: 1,200/1,200 pass pairs (2,400/2,400 stages) pass
// glslangValidator -l across 5 packs x 3 dimensions at GLSL 330/410 Core. Live shaded
// benchmarks are recorded in M4_SHADED_BENCH (commit aada413c).
export const GLSL_VERIFIED_PACKS: readonly GlslVerifiedPack[] = [
  {
    id: "bsl",
    name: "BSL 10.1.1",
    shadowResPx: 2048,
    summary: "28 passes compiled and linked at GLSL 330/410 Core with 2048 px shadows and volumetric clouds on vanilla 1.21.1 (0 GL errors, 63.8 median FPS on Apple M4, MAE 0.0372 vs Iris).",
    highlights: [
      "28 passes linked with 0 GL/GLSL errors",
      "Volumetric clouds and 2048 px shadows match Iris (MAE 0.0372)",
      "#line-accurate #include expansion",
    ],
    status: "Live · 63.8 FPS (M4)",
  },
  {
    id: "comp-reimagined",
    name: "Complementary Reimagined 5.9.3",
    shadowResPx: 2048,
    summary: "All gbuffers_* and shadow stages run live on vanilla 1.21.1 with lit terrain, 3D voxel clouds, and water reflections (0 GL/GLSL errors).",
    highlights: [
      "0 GL/GLSL errors on vanilla 1.21.1",
      "Lit terrain side faces, water sheet, and 3D clouds",
      "Conditional DRAWBUFFERS and RENDERTARGETS",
    ],
    status: "Live on 1.21.1",
  },
  {
    id: "makeup-ultrafast",
    name: "MakeUp-UltraFast 9.6b",
    shadowResPx: 840,
    summary: "25 passes compiled and linked at GLSL 330/410 Core on vanilla 1.21.1 (0 GL errors, 82.7 median FPS on Apple M4, MAE 0.0424 vs Iris).",
    highlights: [
      "25 passes linked with 0 GL/GLSL errors",
      "Clouds, shadows, and waves match Iris (MAE 0.0424)",
      "Custom RPN uniform evaluation",
    ],
    status: "Live · 82.7 FPS (M4)",
  },
  {
    id: "bliss",
    name: "Bliss 2.1.2",
    shadowResPx: 2048,
    summary: "All gbuffers_* and shadow stages run live on vanilla 1.21.1 across both cold start and hot pack switches (0.0086 cold/hot MAE, 0 GL/GLSL errors).",
    highlights: [
      "0 GL/GLSL errors on vanilla 1.21.1",
      "Cold-start and hot-switch parity (MAE 0.0086)",
      "Phase-scoped texture overrides",
    ],
    status: "Live on 1.21.1",
  },
];

export interface GameplaySwipePair {
  id: string;
  label: string;
  leftSrc: string;
  leftLabel: string;
  leftAlt: string;
  rightSrc: string;
  rightLabel: string;
  rightAlt: string;
  caption: string;
  packages: readonly string[];
  guideSlug: string;
  guideLabel: string;
}

export const GAMEPLAY_SWIPE_PAIRS: readonly GameplaySwipePair[] = [
  {
    id: "cmd-particles",
    label: "Command & particles",
    leftSrc: "/media/ember-cmd-crimson.webp",
    leftLabel: "/ember color #DC1F3A",
    leftAlt: "Standalone vanilla 26.1.2 sunset courtyard after running /ember color #DC1F3A with crimson GPU particle slash arc",
    rightSrc: "/media/ember-cmd-ice.webp",
    rightLabel: "/ember color #38BDF8",
    rightAlt: "Standalone vanilla 26.1.2 sunset courtyard after running /ember color #38BDF8 with ice-blue GPU particle slash arc",
    caption: "Typed /ember color slash commands mutate live GPU particle slash-arc tints from crimson (#DC1F3A) to ice-blue (#38BDF8).",
    packages: ["packages/game/cmd", "packages/engine/particle"],
    guideSlug: "first-command",
    guideLabel: "First command guide",
  },
  {
    id: "multiblock",
    label: "3x3x3 multiblock",
    leftSrc: "/media/docs/first-multiblock-compare-before.webp",
    leftLabel: "Unformed shell",
    leftAlt: "Camera-locked superflat arena showing an unformed 3x3x3 brick structure before controller assembly",
    rightSrc: "/media/docs/first-multiblock-compare-after.webp",
    rightLabel: "Formed controller",
    rightAlt: "Camera-locked superflat arena showing the formed and lit Ember 3x3x3 multiblock controller",
    caption: "Identical-camera capture of a 3x3x3 brick shell snapping into a formed Ember multiblock controller.",
    packages: ["packages/game/content", "packages/game/world_pool"],
    guideSlug: "first-multiblock",
    guideLabel: "First multiblock guide",
  },
  {
    id: "dimension",
    label: "Custom dimension",
    leftSrc: "/media/docs/first-dimension-compare-before-poster.webp",
    leftLabel: "Crimson wastes",
    leftAlt: "Camera-locked custom dimension portal shrine with crimson wastes sky and fog",
    rightSrc: "/media/docs/first-dimension-compare-after-poster.webp",
    rightLabel: "Amethyst twilight",
    rightAlt: "Camera-locked custom dimension portal shrine shifted to amethyst twilight sky and fog",
    caption: "Custom dimension sky, fog, and atmosphere state switching cleanly across the same portal shrine.",
    packages: ["packages/game/portal", "packages/game/worldgen"],
    guideSlug: "first-dimension",
    guideLabel: "First dimension guide",
  },
  {
    id: "redstone",
    label: "Redstone logic",
    leftSrc: "/media/docs/first-redstone-compare-before.webp",
    leftLabel: "Unpowered ring",
    leftAlt: "Camera-locked redstone repeater and lamp logic ring in its unpowered state",
    rightSrc: "/media/docs/first-redstone-compare-after.webp",
    rightLabel: "Powered signal",
    rightAlt: "Camera-locked redstone repeater and lamp logic ring with repeaters and lamps lit",
    caption: "Redstone repeater and lamp logic ring toggling from unpowered idle to full lit signal propagation.",
    packages: ["packages/game/graph", "packages/engine/world_mirror"],
    guideSlug: "first-redstone",
    guideLabel: "First redstone guide",
  },
];

export interface ComingFromDiff {
  id: string;
  label: string;
  legacyTitle: string;
  legacyLang: CodeLang;
  legacyCode: string;
  bloodTitle: string;
  bloodCode: string;
  delta: string;
  summary: string;
  guideSlug: string;
}

export const COMING_FROM_DIFFS: readonly ComingFromDiff[] = [
  {
    id: "neoforge",
    label: "NeoForge",
    legacyTitle: "NeoForge (Java + TOML)",
    legacyLang: "c",
    legacyCode: `// neoforge.mods.toml + EmberMod.java + BlockEntity
@Mod("ember")
public class EmberMod {
    public static final DeferredRegister.Blocks BLOCKS =
        DeferredRegister.createBlocks("ember");
    public static final DeferredBlock<KilnBlock> KILN =
        BLOCKS.register("kiln", () -> new KilnBlock(props));

    public EmberMod(IEventBus bus) {
        BLOCKS.register(bus);
        bus.addListener(this::registerCaps);
    }

    private void registerCaps(RegisterCapabilitiesEvent e) {
        e.registerBlockEntity(Capabilities.ItemHandler.BLOCK,
            KILN_BE.get(), (be, side) -> be.items);
    }
}`,
    bloodTitle: "Marrow (Blood)",
    bloodCode: `// marrow.blood + lib.blood
Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["26.4.1"]
    caps: [.Assets, .Machine, .Hud]
    hooks: [.Init, .ServerTick, .Hud2d]
}

pub fn register_kiln(mut b: content.ContentPackBuilder, def: content.BlockDef) {
    b.add_block("ember", "kiln", def)
}`,
    delta: "Declarative manifest",
    summary: "Register blocks and items in a plain manifest and content builder instead of wiring DeferredRegister and an event bus.",
    guideSlug: "coming-from-neoforge",
  },
  {
    id: "fabric",
    label: "Fabric",
    legacyTitle: "Fabric (Java + JSON)",
    legacyLang: "c",
    legacyCode: `// fabric.mod.json + CompassClient.java
{
  "schemaVersion": 1,
  "id": "compass",
  "environment": "client",
  "entrypoints": { "client": ["dev.example.CompassClient"] }
}

public class CompassClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        HudRenderCallback.EVENT.register((ctx, delta) -> {
            ctx.drawText(client.textRenderer, "Compass", 16, 16, -1, true);
        });
    }
}`,
    bloodTitle: "Marrow (Blood)",
    bloodCode: `namespace compass

/// Draws the compass header directly in the Hud2d hook.
pub fn on_hud_2d() needs { marrow.Ui } {
    marrow.Ui.glyph_run("compass.title", "Compass", 16.0f32, 16.0f32, 0u8, 1.0f32, 0xF2F2EFFFu32, marrow.GLYPH_FLAG_SHADOW)
}

Mod {
    id: "compass"
    name: "Compass HUD"
    version: "0.1.0"
    side: .Client
    mc: ["26.4.1"]
    caps: [.Hud]
    hooks: [.Hud2d]
}`,
    delta: "Direct typed hook",
    summary: "Export a plain HUD function with explicit capabilities in package.blood.",
    guideSlug: "coming-from-fabric",
  },
  {
    id: "forge-1710",
    label: "Forge 1.7.10",
    legacyTitle: "Forge 1.7.10 (Java 8)",
    legacyLang: "c",
    legacyCode: `@Mod(modid = "ember", name = "Ember", version = "0.1.0")
public class EmberMod {
    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        GameRegistry.registerBlock(new BlockKiln(), "kiln");
        GameRegistry.registerTileEntity(TileKiln.class, "ember:kiln");
    }
}

public class BlockKiln extends Block {
    public BlockKiln() {
        super(Material.rock);
        setBlockName("ember.kiln");
        setHardness(3.5F);
    }
}`,
    bloodTitle: "Marrow (Blood)",
    bloodCode: `namespace ember

Mod {
    id: "ember"
    name: "Ember"
    version: "0.1.0"
    side: .Both
    mc: ["26.4.1"]
    caps: [.Assets, .Machine]
    hooks: []
}

/// Registers the kiln block into a ContentPackBuilder.
pub fn register_kiln(mut b: content.ContentPackBuilder) {
    let def: content.BlockDef = content.BlockDef {
        id_hash: 0u64
        name_off: 0u32
        name_len: 0u32
        hardness: 3.5f32
        blast_res: 6.0f32
        light_level: 0u8
        min_tool_tier: 1u8
        tool_kind_mask: content.TOOL_PICKAXE
        render_layer: content.RENDER_SOLID
        flags: content.BLK_REQUIRES_TOOL | content.BLK_OPAQUE | content.BLK_TICKLESS
        state_bits: 0u16
        model_id: 1u32
        loot_table_id: 1u32
        map_color: 0xFF707070u32
    }
    b.add_block("ember", "kiln", def)
}

/// Build-time exporter called by marrow fuse --compile to pack MCNT defs.
pub fn build_ember_mcnt_clot() -> Vec<u8> {
    let b: content.ContentPackBuilder = content.ContentPackBuilder.new()
    register_kiln(mut b)
    let mcnt: Vec<u8> = content.ContentPackBuilder.finish(move b)
    let clot: pack.ClotBuilder = pack.ClotBuilder.new()
    clot.set_section_bytes(pack.SECT_CONTENT_DEFS, 1u32, mcnt.view_of())
    pack.ClotBuilder.finish(move clot)
}`,
    delta: "Flat machine defs",
    summary: "Define blocks and machine state as plain data instead of subclassing Block and TileEntity.",
    guideSlug: "coming-from-forge-1710",
  },
  {
    id: "mixin",
    label: "Mixin",
    legacyTitle: "Mixin (Bytecode @Inject)",
    legacyLang: "c",
    legacyCode: `@Mixin(ServerPlayerGameMode.class)
public class ProtectMixin {
    @Inject(
        method = "destroyBlock(Lnet/minecraft/core/BlockPos;)Z",
        at = @At("HEAD"),
        cancellable = true
    )
    private void onBreak(BlockPos pos,
                         CallbackInfoReturnable<Boolean> cir) {
        if (pos.getY() < 0 && pos.getX() == 0 && pos.getZ() == 0) {
            cir.setReturnValue(false);
        }
    }
}`,
    bloodTitle: "Marrow (Blood)",
    bloodCode: `namespace protect

/// Returns true when the block coordinate is protected from breaking.
pub fn should_cancel_break(x: i32, y: i32, z: i32) -> bool {
    y < 0i32 && x == 0i32 && z == 0i32
}

/// Cancels protected breaks via the typed BlockBreak hook.
pub fn on_block_break(x: i32, y: i32, z: i32) -> u32 needs { marrow.Host } {
    if should_cancel_break(x, y, z) {
        marrow.Host.log(marrow.LogLevel.Warn, "blocked break")
        return wire.OUT_CANCEL_EVENT
    }
    0u32
}`,
    delta: "Typed, ordered hooks",
    summary: "Cancel an event by returning OUT_CANCEL_EVENT from a typed hook, ordered by each mod's declared dependencies.",
    guideSlug: "coming-from-mixin",
  },
  {
    id: "modularui",
    label: "ModularUI2",
    legacyTitle: "ModularUI2 (Widget Tree)",
    legacyLang: "c",
    legacyCode: `public ModularPanel buildUI(PlayerGuiData data, PanelSyncManager mgr) {
    ModularPanel panel = ModularPanel.defaultPanel("forge", 216, 192);
    panel.child(new TextWidget<>("Ember Forge").pos(8, 6))
        .child(new ButtonWidget<>()
            .pos(166, 6).size(42, 14)
            .overlay(IKey.dynamic(() -> dark ? "Dark" : "Light"))
            .onMousePressed(btn -> {
                dark = !dark;
                return true;
            }))
        .bindPlayerInventory();
    return panel;
}`,
    bloodTitle: "Marrow (Blood)",
    bloodCode: `namespace forge

/// Draws the Ember Forge panel on the integer pixel grid (called from on_hud_2d).
pub fn draw_forge_panel(mut dark: bool) -> bool needs { marrow.Ui } {
    let r: marrow.Rect = marrow.rect(90.0f32, 108.0f32, 216.0f32, 192.0f32)
    if marrow.Ui.panel("machine_panel", "Ember Forge", r) {
        let lbl: str = if dark { "Dark" } else { "Light" }
        let btn: marrow.Rect = marrow.rect(256.0f32, 114.0f32, 42.0f32, 14.0f32)
        if marrow.Ui.button("theme_toggle", lbl, btn) {
            return !dark
        }
    }
    dark
}`,
    delta: "Immediate-mode UI",
    summary: "Draw pixel-snapped panels directly in your render hook. Every control automatically shows up in the CLI and MCP UI tree.",
    guideSlug: "coming-from-modularui",
  },
];

export interface TierDagLayer {
  tier: number;
  name: string;
  role: string;
  ceiling: string;
  packages: readonly string[];
}

// Exact 67 canonical packages and Tier 0..7 assignments verified against cli/cmd_new_check.blood (package_tier).
// Counts: 1, 21, 24, 9, 1, 4, 6, 1 (total = 67).
export const TIER_DAG_LAYERS: readonly TierDagLayer[] = [
  {
    tier: 0,
    name: "Bedrock",
    role: "Zero-allocation endian, UTF-8, hashing, sorting, and bounded slice helpers.",
    ceiling: "@budget(max_heap_allocs: 0) · pure",
    packages: ["prim"],
  },
  {
    tier: 1,
    name: "Core Codecs & OS",
    role: "Wire ABI, .clot packing, math, imaging, C11 sys shim, resources, graphs, NBT, text, ZIP, font, and GL dispatch.",
    ceiling: "Depends on Tier 0 only",
    packages: [
      "wire", "pack", "math", "image", "sys", "resource", "graph", "thermo", "nbt",
      "text", "cmd", "semver", "audio", "font", "zip", "input", "expr", "theme", "http", "bcfg", "gl_api",
    ],
  },
  {
    tier: 2,
    name: "Compilers & Domain",
    role: "GLSL PassGraph compiler, ABI vtable, MCP1 components, datapacks, meshes, combat, net, and chunks.",
    ceiling: "Depends on Tiers 0..1",
    packages: [
      "manifest", "save", "craft", "layout", "mesh", "content", "combat", "ai", "net",
      "noise", "anim", "schematic", "particle", "diag", "portal", "chunk", "video", "launcher",
      "abi_vtable", "glsl", "component", "datapack",
    ],
  },
  {
    tier: 3,
    name: "SDK & Engine Pools",
    role: "13-service capability-split mod SDK v3, GPU backend (HudFbo, IconBaker, MDI), world mirrors/pools, storage, worldgen, bot, and asset importer.",
    ceiling: "Depends on Tiers 0..2",
    packages: [
      "marrow", "storage", "progress", "worldgen", "bot", "importer", "gpu",
      "world_mirror", "world_pool",
    ],
  },
  {
    tier: 4,
    name: "Native Pixel UI",
    role: "Constraint, flex, grid, scroll, and 9-slice immediate-mode widget engine snapped to integer GUI scale, with a 4,096-slot lazy multi-layer item icon atlas.",
    ceiling: "Depends on Tiers 0..3",
    packages: ["ui"],
  },
  {
    tier: 5,
    name: "Tooling & Kits",
    role: `Single native CLI (${SITE_COUNTS.cliCommands} commands), headless agent/MCP driver, vanilla stone UI kit, and studio inspector kit.`,
    ceiling: "Depends on Tiers 0..4",
    packages: ["agent", "kit_studio", "kit_vanilla", "cli"],
  },
  {
    tier: 6,
    name: "Mods & Examples",
    role: "6 showcase and example mods, plus every mod from its own repository.",
    ceiling: "Sandboxed engine caps (host caps opt-in)",
    packages: ["vitals", "optic", "probe", "siphon", "ember", "showcase"],
  },
  {
    tier: 7,
    name: "Host Runtime",
    role: "Native C ABI shared library (marrow.dll, libmarrow.dylib, libmarrow.so) bridging the JVM host to fused mods.",
    ceiling: "Top-level orchestrator · 0 dependents",
    packages: ["runtime"],
  },
];

export interface AgentUiTreeNode {
  id: string;
  role: "panel" | "tab" | "button" | "gauge" | "slot" | "input" | "sparkline" | "overlay";
  label: string;
  value?: string;
  /** Physical pixel rect on the 1280x720 standalone-showcase-dark.webp capture (640x360 logical at 2x GUI scale). */
  rect: { x: number; y: number; w: number; h: number };
  /** Exact percentage rect relative to 1280x720 for responsive vector highlight boxes. */
  pct: { left: number; top: number; width: number; height: number };
  command: string;
}

// Computed from examples/showcase/lib.blood layout constants at 640x360 logical (2x scale = 1280x720).
export const AGENT_UI_TREE_NODES: readonly AgentUiTreeNode[] = [
  {
    id: "showcase.hover",
    role: "overlay",
    label: "Ember Forge probe",
    value: "1,280 / 1,600 E",
    rect: { x: 524, y: 12, w: 232, h: 96 },
    pct: { left: 40.94, top: 1.67, width: 18.13, height: 13.33 },
    command: "marrow drive tree --json",
  },
  {
    id: "machine_panel",
    role: "panel",
    label: "Ember Forge",
    rect: { x: 180, y: 216, w: 432, h: 384 },
    pct: { left: 14.06, top: 30.0, width: 33.75, height: 53.33 },
    command: "marrow drive tree --json",
  },
  {
    id: "tab_smelt",
    role: "tab",
    label: "Smelt",
    value: "active",
    rect: { x: 196, y: 178, w: 96, h: 42 },
    pct: { left: 15.31, top: 24.72, width: 7.5, height: 5.83 },
    command: "marrow drive act click tab_smelt",
  },
  {
    id: "theme_toggle",
    role: "button",
    label: "Dark",
    value: "theme=Dark",
    rect: { x: 512, y: 228, w: 84, h: 28 },
    pct: { left: 40.0, top: 31.67, width: 6.56, height: 3.89 },
    command: "marrow drive act click theme_toggle",
  },
  {
    id: "energy_bar",
    role: "gauge",
    label: "Energy",
    value: "1,280 / 1,600 E",
    rect: { x: 196, y: 264, w: 24, h: 128 },
    pct: { left: 15.31, top: 36.67, width: 1.88, height: 17.78 },
    command: "marrow drive tree --json",
  },
  {
    id: "slot_output",
    role: "slot",
    label: "ember:ember_ingot",
    value: "count=12",
    rect: { x: 378, y: 298, w: 52, h: 52 },
    pct: { left: 29.53, top: 41.39, width: 4.06, height: 7.22 },
    command: "marrow drive act click slot_output",
  },
  {
    id: "redstone_btn",
    role: "button",
    label: "Redstone mode",
    rect: { x: 556, y: 432, w: 40, h: 40 },
    pct: { left: 43.44, top: 60.0, width: 3.13, height: 5.56 },
    command: "marrow drive act click redstone_btn",
  },
  {
    id: "studio.drawer",
    role: "panel",
    label: "Marrow Inspector",
    rect: { x: 644, y: 152, w: 456, h: 512 },
    pct: { left: 50.31, top: 21.11, width: 35.63, height: 71.11 },
    command: "marrow drive tree --json",
  },
  {
    id: "studio.search",
    role: "input",
    label: "Filter mods...",
    rect: { x: 656, y: 278, w: 432, h: 36 },
    pct: { left: 51.25, top: 38.61, width: 33.75, height: 5.0 },
    command: "marrow drive act click studio.search",
  },
  {
    id: "studio.spark",
    role: "sparkline",
    label: "Frame time (ms)",
    value: "20 samples",
    rect: { x: 656, y: 548, w: 432, h: 56 },
    pct: { left: 51.25, top: 76.11, width: 33.75, height: 7.78 },
    command: "marrow drive tree --json",
  },
];

// Measured directly from `marrow diff-png` comparing standalone-showcase-dark.webp vs standalone-showcase-light.webp.
export const SHOWCASE_DIFF_RECEIPT = {
  baselineSrc: "/media/standalone-showcase-dark.webp",
  diffSrc: "/media/diff-showcase-5x.webp",
  width: 1280,
  height: 720,
  maePct: 6.80541,
  rmse: 48.349464,
  maxChannelDelta: 204,
  changedPixels: 701147,
  totalPixels: 921600,
  changedPixelPct: 76.079319,
  thresholdPct: 1.5,
} as const;

export interface NbtComponentSample {
  id: string;
  label: string;
  itemId: string;
  legacy1710: string;
  mcp1: string;
  modern2612: string;
  note: string;
}

export const NBT_COMPONENT_SAMPLES: readonly NbtComponentSample[] = [
  {
    id: "diamond-pickaxe",
    label: "Enchanted Diamond Pickaxe",
    itemId: "minecraft:diamond_pickaxe",
    legacy1710: `ItemStack (1.7.10)
id: "minecraft:diamond_pickaxe"
Count: 1b
Damage: 142s
tag: {
  display: { Name: "Quarry Breaker" },
  ench: [
    { id: 32s, lvl: 4s },
    { id: 34s, lvl: 3s }
  ]
}`,
    mcp1: `MCP1 Binary Patch (12 B hdr + 16 B/entry)
magic: 0x3150434D ("MCP1")  version: 1
order: sorted by (xxh64(key_id, 0), key_id)

[0] flags=0  "minecraft:custom_name"  -> "Quarry Breaker"
[1] flags=0  "minecraft:damage"       -> i32(142)
[2] flags=0  "minecraft:enchantments" -> {
      "minecraft:efficiency": 4,
      "minecraft:unbreaking": 3
    }`,
    modern2612: `DataComponentPatch (1.21.1 / 26.1.2)
item: "minecraft:diamond_pickaxe"
count: 1
components: {
  "minecraft:custom_name": "\\"Quarry Breaker\\"",
  "minecraft:damage": 142,
  "minecraft:enchantments": {
    levels: {
      "minecraft:efficiency": 4,
      "minecraft:unbreaking": 3
    }
  }
}`,
    note: "Damage, numeric 1.7.10 enchant IDs (32, 34), and display.Name round-trip deterministically into canonical MCP1 entries sorted by xxh64(key_id, 0).",
  },
  {
    id: "ember-fluid-cell",
    label: "Custom Fluid Cell",
    itemId: "ember:fluid_cell",
    legacy1710: `ItemStack (1.7.10)
id: "ember:fluid_cell"
Count: 1b
Damage: 0s
tag: {
  FluidName: "ember:molten_ember",
  Amount: 2500,
  Locked: 1b
}`,
    mcp1: `MCP1 Binary Patch (12 B hdr + 16 B/entry)
magic: 0x3150434D ("MCP1")  version: 1
order: sorted by (xxh64(key_id, 0), key_id)

[0] flags=0  "minecraft:custom_data" -> TLV {
      FluidName: "ember:molten_ember",
      Amount: 2500,
      Locked: true
    }`,
    modern2612: `DataComponentPatch (1.21.1 / 26.1.2)
item: "ember:fluid_cell"
count: 1
components: {
  "minecraft:custom_data": {
    FluidName: "ember:molten_ember",
    Amount: 2500,
    Locked: 1b
  }
}`,
    note: "Mod-specific legacy NBT keys are preserved untouched inside minecraft:custom_data with identical bytes regardless of insertion order.",
  },
  {
    id: "lore-removal",
    label: "Removal !minecraft:lore",
    itemId: "minecraft:iron_sword",
    legacy1710: `ItemStack (1.7.10)
id: "minecraft:iron_sword"
Count: 1b
Damage: 0s
tag: {
  display: {} // lore stripped
}`,
    mcp1: `MCP1 Binary Patch (12 B hdr + 16 B/entry)
magic: 0x3150434D ("MCP1")  version: 1
flags: ENTRY_FLAG_REMOVED = 1

[0] flags=1 (REMOVED)  "minecraft:lore"  len=0`,
    modern2612: `DataComponentPatch (1.21.1 / 26.1.2)
item: "minecraft:iron_sword"
count: 1
components: {
  "!minecraft:lore": {}
}`,
    note: "ENTRY_FLAG_REMOVED (bit 0) encodes Minecraft 1.21+ !minecraft:* component removals explicitly without carrying payload bytes.",
  },
];

export interface EraComparison {
  version: McVersion;
  label: string;
  runtime: string;
  adapter: string;
  status: string;
  tone: StatusTone;
  mappings: {
    classes: number;
    fields: number;
    methods: number;
  };
  imageSrc?: string;
  imageAlt?: string;
  note: string;
}

// MVMAP total is tracked in SITE_COUNTS.mvmapEntries (3,339 entries across all three eras).
export const ERA_COMPARISONS: readonly EraComparison[] = [
  {
    version: "1.7.10",
    label: "Minecraft 1.7.10 · Java 8",
    runtime: "Java 8 JNI + LWJGL 2",
    adapter: "host-core (--release 8)",
    status: "10/10 captures live",
    tone: "live",
    mappings: { classes: 128, fields: 188, methods: 334 },
    imageSrc: "/media/standalone-1710-title.webp",
    imageAlt: "Unmodified vanilla Minecraft 1.7.10 title screen running Marrow's Mojangles vitals HUD with zero Forge or LWJGL3ify",
    note: "Java 8 JNI base with zero Forge; enters a real world live with 18 mods and 0 traps.",
  },
  {
    version: "1.21.1",
    label: "Minecraft 1.21.1 · Java 25",
    runtime: "Java 25 FFM + LWJGL 3",
    adapter: "host-core (versions/25)",
    status: "Runtime live",
    tone: "live",
    mappings: { classes: 273, fields: 223, methods: 633 },
    note: "Java 25 ClassFile API + FFM bridge; enters a real world live with 18 mods and 0 traps.",
  },
  {
    version: "26.1.2",
    label: "Minecraft 26.1.2 · Java 25",
    runtime: "Java 25 FFM + LWJGL 3.4.1",
    adapter: "host-core (versions/25)",
    status: "Runtime live",
    tone: "live",
    mappings: { classes: 326, fields: 241, methods: 650 },
    imageSrc: "/media/docs/quickstart-title.webp",
    imageAlt: "Unmodified vanilla Minecraft 26.1.2 cherry-blossom title screen running Marrow's vitals HUD",
    note: "Unobfuscated vanilla host with native FFM fast-path; enters a real world live with 18 mods and 0 traps.",
  },
];
