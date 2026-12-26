#!/usr/bin/env bun
/**
 * Prerenders static HTML routes from dist-ssr/entry-server.js into dist/,
 * emits dist/llms.txt and dist/sitemap.xml, cleans up dist-ssr/,
 * verifies all referenced /media/* assets exist with zero forbidden legacy files,
 * verifies dist/data/api/pkg/*.json and dist/data/api/search-index.json exist,
 * and enforces the Cloudflare Workers Assets < 25 MiB per-file limit.
 */
import { readdir, rm, stat } from "node:fs/promises";
import { basename, join, resolve } from "node:path";
import { transform as transformCss } from "lightningcss";
import { CATALOG_MODS, CATALOG_PACKS, CATALOG_SHADERS, SIGNATURE_SHADERS } from "../src/data/catalogData";
import { SITE_COUNTS } from "../src/data/siteData";
import { HERO_TRAILER } from "../src/data/trailer.generated";
import { API_MANIFEST, API_METADATA, WORKSPACE_PACKAGE_COUNT } from "../src/generated/apiManifest";
import { DOC_PAGES } from "../src/generated/docs";
import { RECEIPT_SUMMARY } from "../src/generated/receipts";

const SITE_DIR = resolve(import.meta.dir, "..");
const SRC_DIR = join(SITE_DIR, "src");
const DIST_DIR = join(SITE_DIR, "dist");
const SSR_DIR = join(SITE_DIR, "dist-ssr");
const ORIGIN = "https://marrowmc.com";
const DEFAULT_OG_IMAGE = "/media/bs-v2-solstice.webp";
const LCP_HERO_IMAGE = HERO_TRAILER.poster.src;
// React 19 renderToString hoists <link rel="preload" as="image"> for every eager <img>.
const IMAGE_PRELOAD_LINK_RE = /<link\b(?=[^>]*\brel=["']preload["'])(?=[^>]*\bas=["']image["'])[^>]*\/?>/gi;
const ROOT_PLACEHOLDER = '<div id="root"><!--app-html--></div>';
const API_PENDING_TIMEOUT_MS = 3000;
// Runs before <script type="module"> and <body> parse on /api/index.html so non-default deep links
// (?pkg=..., ?tier=..., or #otherPkg:...) keep <main> and <footer> hidden until ApiPage mounts,
// while always releasing on entry/chunk load failure or once API_PENDING_TIMEOUT_MS elapses.
const API_PENDING_BOOT_SCRIPT = [
  "(function(){var d=document.documentElement,k='__marrowApiPending',s=null;try{",
  "var p=new URLSearchParams(window.location.search);",
  "var g=p.get('pkg'),t=p.get('tier');",
  "var h=window.location.hash?window.location.hash.slice(1):'';",
  "if(h){try{h=decodeURIComponent(h);}catch(_e){}}",
  "var c=h.indexOf(':'),hp=c>0?h.slice(0,c):'';",
  "if((g!==null&&g.trim()!==''&&g!=='marrow')||(t!==null&&t.trim()!=='')||(hp!==''&&hp!=='marrow')){",
  "var disarm=function(){",
  "if(!s)return;",
  "if(s.timer){window.clearTimeout(s.timer);s.timer=0;}",
  "window.removeEventListener('error',onErr,true);",
  "window.removeEventListener('unhandledrejection',onFail);",
  "window.removeEventListener('vite:preloadError',onFail);",
  "window.removeEventListener('popstate',onFail);",
  "};",
  "var release=function(){",
  "if(!s||s.released)return;",
  "s.released=true;",
  "disarm();",
  "d.removeAttribute('data-api-pending');",
  "};",
  "var onFail=function(){release();};",
  "var onErr=function(e){",
  "var el=e&&e.target;",
  "if(!el||el===window){release();return;}",
  "var tag=el.tagName&&String(el.tagName).toUpperCase();",
  "if(tag==='SCRIPT'){release();return;}",
  "if(tag==='LINK'){",
  "var rel=((el.getAttribute&&el.getAttribute('rel'))||'').toLowerCase();",
  "if(/(?:^|\\s)(?:modulepreload|stylesheet)(?:\\s|$)/.test(rel)){release();}",
  "}",
  "};",
  "s={startedAt:Date.now(),released:false,timer:0,disarm:disarm,release:release};",
  "window.addEventListener('error',onErr,true);",
  "window.addEventListener('unhandledrejection',onFail);",
  "window.addEventListener('vite:preloadError',onFail);",
  "window.addEventListener('popstate',onFail);",
  `s.timer=window.setTimeout(release,${API_PENDING_TIMEOUT_MS});`,
  "window[k]=s;",
  "d.setAttribute('data-api-pending','1');",
  "}",
  "}catch(_e){try{if(s&&s.release)s.release();else d.removeAttribute('data-api-pending');}catch(_e2){}}})();",
].join("");
const MAX_CF_ASSET_BYTES = 25 * 1024 * 1024;
// Matches cli/main.blood print_usage() order and registered_cli_subcommands().
const CLI_COMMANDS = [
  "new",
  "check",
  "test",
  "prop",
  "fuzz",
  "abi-gen",
  "build-host",
  "build",
  "fuse",
  "inspect",
  "import-assets",
  "dev",
  "install",
  "drive",
  "mcp",
  "skill",
  "bench",
  "bench-ab",
  "bench-all",
  "audit-legacy",
  "audit-mods",
  "diff-png",
  "parity",
  "mod-parity",
  "snapshot",
  "sdk",
  "docs",
  "arena-init",
  "launch-plan",
  "capture-docs",
  "capture-site",
  "encode-web",
  "gen-pack",
  "gen-200-mods",
  "extract-baselines",
  "e2e",
  "record",
  "mc-driver",
  "test-tiers",
  "doctor",
  "pack",
  "add",
  "play",
  "sync",
  "update",
  "gc",
  "cache",
  "tree",
  "logo",
] as const;
const CLI_COMMAND_COUNT = CLI_COMMANDS.length;

const FORBIDDEN_MEDIA_NAMES = new Set(["bloodstream-demo.mp4", "bloodstream-poster.webp"]);
const FORBIDDEN_MEDIA_PATTERNS = [/^rtx-.*\.webp$/i, /^standalone-demo\./i];

// Matches comments (skipped) or literal strings / CSS url(...) tokens so JSDoc examples do not trigger false positives.
const SOURCE_TOKEN_RE =
  /\/\*[\s\S]*?\*\/|\/\/[^\n]*|"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`|url\(\s*(\/media\/[^)\s'"]+)\s*\)/g;

interface RouteSpec {
  url: string;
  outFile: string;
  title: string;
  description: string;
  ogImage?: string;
  noSitemap?: boolean;
}

const ROUTES: RouteSpec[] = [
  {
    url: "/",
    outFile: "index.html",
    title: "Marrow",
    description:
      "Marrow is a free, open-source Minecraft mod loader built from scratch in Blood. Mods compile to native code and pack into a single .clot file, with shaderpacks and live reload built in.",
    ogImage: HERO_TRAILER.poster.src,
  },
  {
    url: "/mods",
    outFile: "mods/index.html",
    title: "Mods | Marrow",
    description: "Browse Marrow mods, shaders, and shared libraries for Minecraft.",
    ogImage: DEFAULT_OG_IMAGE,
  },
  ...CATALOG_MODS.map((mod) => ({
    url: `/mods/${mod.id}`,
    outFile: `mods/${mod.id}/index.html`,
    title: `${mod.name} | Marrow`,
    description: mod.summary,
    ogImage: mod.cover?.src ?? DEFAULT_OG_IMAGE,
  })),
  {
    url: "/packs",
    outFile: "packs/index.html",
    title: "Packs | Marrow",
    description: "Ready-to-play Marrow modpacks. Shared mods are never downloaded twice.",
    ogImage: "/media/factory-cross-mod-poster.webp",
  },
  ...CATALOG_PACKS.map((pack) => ({
    url: `/packs/${pack.id}`,
    outFile: `packs/${pack.id}/index.html`,
    title: `${pack.name} | Marrow`,
    description: pack.summary,
    ogImage: pack.banner.src,
  })),
  {
    url: "/packs/shared",
    outFile: "packs/shared/index.html",
    title: "Shared Pack | Marrow",
    description: "Open a custom Marrow modpack shared by link.",
    ogImage: "/media/factory-cross-mod-poster.webp",
    noSitemap: true,
  },
  {
    url: "/shaders",
    outFile: "shaders/index.html",
    title: "Shaders | Marrow",
    description: "Bloodstream v2 on Minecraft 26.4.1: 14 built-in Signature Shaders, 30 classic presets, and installable community Looks.",
    ogImage: "/media/bs-v2-solstice.webp",
  },
  ...SIGNATURE_SHADERS.map((sh) => ({
    url: `/shaders/${sh.id}`,
    outFile: `shaders/${sh.id}/index.html`,
    title: `${sh.name} | Marrow`,
    description: sh.summary,
    ogImage: sh.afterSrc,
  })),
  ...CATALOG_SHADERS.map((sh) => ({
    url: `/shaders/${sh.id}`,
    outFile: `shaders/${sh.id}/index.html`,
    title: `${sh.name} | Marrow`,
    description: sh.summary,
    ogImage: sh.afterSrc ?? DEFAULT_OG_IMAGE,
  })),
  {
    url: "/shaders/shared",
    outFile: "shaders/shared/index.html",
    title: "Shared Look | Marrow",
    description: "Open a custom Bloodstream Look shared by link.",
    ogImage: DEFAULT_OG_IMAGE,
    noSitemap: true,
  },
  {
    url: "/changelog",
    outFile: "changelog/index.html",
    title: "Changelog | Marrow",
    description: "New releases and updates to Marrow, newest first.",
    ogImage: DEFAULT_OG_IMAGE,
  },
  {
    url: "/download",
    outFile: "download/index.html",
    title: "Download | Marrow",
    description: "Download Marrow for Minecraft 26.4.1. CLI and agent quickstart, launcher status, releases, changelog, and supported Minecraft versions.",
    ogImage: DEFAULT_OG_IMAGE,
  },
  {
    url: "/submit",
    outFile: "submit/index.html",
    title: "Submit | Marrow",
    description: "Submit a Marrow mod via GitHub PR or build and share a modpack.",
    ogImage: DEFAULT_OG_IMAGE,
  },
  {
    url: "/api",
    outFile: "api/index.html",
    title: "API Reference | Marrow",
    description: "Searchable API reference for Marrow's Blood SDK and workspace packages.",
    ogImage: "/media/standalone-drawer.webp",
  },
  {
    url: "/playground",
    outFile: "playground/index.html",
    title: "Playground | Marrow",
    description: "Inspect .clot sections and edit marrow.blood manifests.",
    ogImage: DEFAULT_OG_IMAGE,
  },
  {
    url: "/404",
    outFile: "404.html",
    title: "Not Found | Marrow",
    description: "Page not found.",
    ogImage: "/media/standalone-laserio-beams.webp",
  },
];

/** Old guide addresses and where they moved. */
const DOC_ALIASES: Record<string, string> = {
  "worldgen-and-factories": "first-machine",
  start: "quickstart",
  "bloodstream-shaders": "first-shaderpack-glsl",
  "vessel-and-aot-patching": "architecture",
};

function escapeAttr(s: string): string {
  return s.replace(/&/g, "&amp;").replace(/"/g, "&quot;").replace(/</g, "&lt;").replace(/>/g, "&gt;");
}

function withTrailingSlash(path: string): string {
  if (path === "/" || path.endsWith("/")) return path;
  return `${path}/`;
}

function hasImagePreload(html: string, href: string): boolean {
  const escapedHref = href.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
  const hrefRe = new RegExp(`\\bhref=["']${escapedHref}["']`, "i");
  IMAGE_PRELOAD_LINK_RE.lastIndex = 0;
  let match: RegExpExecArray | null;
  while ((match = IMAGE_PRELOAD_LINK_RE.exec(html)) !== null) {
    if (hrefRe.test(match[0])) return true;
  }
  return false;
}

function fmtNum(value: number | null | undefined, digits: number, suffix: string): string {
  return typeof value === "number" ? `${value.toFixed(digits)}${suffix}` : "pending";
}

function fmtMiB(bytes: number | null | undefined): string {
  return typeof bytes === "number" ? `${(bytes / (1024 * 1024)).toFixed(2)} MiB` : "pending";
}

function fmtKiB(bytes: number | null | undefined): string {
  return typeof bytes === "number" ? `${(bytes / 1024).toFixed(1)} KiB` : "pending";
}

function buildLlmsTxt(): string {
  const docGroups = [...new Set(DOC_PAGES.map((d) => d.group))];
  const docsList = DOC_PAGES.map((d) => `- [${d.title}](${ORIGIN}/docs/${d.slug}/): ${d.summary}`).join("\n");
  const pkgList = API_MANIFEST.map((p) =>
    p.summary
      ? `- \`${p.path}\` (Tier ${p.tier}, ${p.itemCount} symbols): ${p.summary}`
      : `- \`${p.path}\` (Tier ${p.tier}, ${p.itemCount} symbols)`
  ).join("\n");

  const m200 = RECEIPT_SUMMARY.marrow200;
  const siphon = RECEIPT_SUMMARY.siphon10k;
  const java10k = RECEIPT_SUMMARY.java10k;
  const artifacts = RECEIPT_SUMMARY.marrowArtifacts;
  const comparisons = RECEIPT_SUMMARY.comparisons;
  const loaders = RECEIPT_SUMMARY.loaders;
  const toolchain = RECEIPT_SUMMARY.toolchainBaselines;
  const vessel = RECEIPT_SUMMARY.vesselParity;

  const speedupHash =
    typeof siphon?.avgUs === "number" && typeof java10k?.avgUs === "number" && siphon.avgUs > 0
      ? `${(java10k.avgUs / siphon.avgUs).toFixed(2)}x`
      : "pending";
  const speedupDirect =
    typeof siphon?.avgUs === "number" && typeof java10k?.directRefAvgUs === "number" && siphon.avgUs > 0
      ? `${(java10k.directRefAvgUs / siphon.avgUs).toFixed(2)}x`
      : "pending";

  const pkgHeading =
    API_METADATA.documentedPackageCount === WORKSPACE_PACKAGE_COUNT
      ? `${WORKSPACE_PACKAGE_COUNT} packages, ${API_METADATA.itemCount} documented items`
      : `${WORKSPACE_PACKAGE_COUNT} workspace packages, ${API_METADATA.documentedPackageCount} documented, ${API_METADATA.itemCount} documented items`;

  return `# Marrow (${ORIGIN})

> Standalone native mod loader for unmodified vanilla Minecraft 26.4.1 (JDK 25 FFM only). No Forge, Fabric, NeoForge, ASM, or Mixin required. Mods are written in Blood with deny-by-default capabilities, packed into BLAKE3-256 verified \`.clot\` images (integrity hash, not an asymmetric signature), and quarantined automatically after 3 traps in 60 seconds.

## Install (stable, SHA-256 verified)
- Windows (PowerShell): \`irm ${ORIGIN}/install.ps1 | iex\`
- macOS / Linux: \`curl -fsSL ${ORIGIN}/install.sh | sh\`
- Attach to PrismLauncher: \`marrow install --prism <instance-dir> --mc 26.4.1\`
- Verify & print agent skill guide: \`marrow doctor && marrow skill\`
- Pin a version with \`MARROW_VERSION=vX.Y.Z\`, or opt into source builds from \`main\` with \`MARROW_CHANNEL=nightly\`.
- Runtime metadata & release list: ${ORIGIN}/registry/v1/runtime.json

## Public SDK v3 (\`packages/sdk\`, package \`marrow\`)
17-service capability-split, side-scoped mod SDK v3 (772 opcodes, append-only \`.bmod\` ABI v4 with \`SDK1\` prefix compatibility; declare \`sdk: "^0.3.1"\` and \`mc: ["26.4.1"]\` in \`marrow.blood\`) plus the \`marrow.SimHost\` test layer:
1. \`marrow.Core\`: timing, Minecraft version, host capabilities, logging, mod metadata, dynamic command-argument tab completions (\`command_suggestions_set\`), and deterministic RNG seed queries.
2. \`marrow.Input\`: keyboard, pointer, buttons, scroll, typed characters, active modifier keys, window focus (\`window_focused\`), open chat box draft reads (\`chat_input\`), and typed open-screen mouse events (\`screen_mouse_event\`).
3. \`marrow.Assets\`: read-only pack assets, localization lookup, and asset existence probes.
4. \`marrow.Net\`: framed channel messaging across server, player, and chunk-tracking scopes, paced, cancellable, policy-gated bulk transfers over optional \`marrow:bulk\` and cooperative \`share_allowed\`, plus optional encrypted lossy datagrams with TCP fallback over \`marrow:udp\`.
5. \`marrow.Admin\`: privileged host commands and their results (\`exec_cmd_req\`, \`exec_cmd_take\`), weather, world time, and server broadcasts.
6. \`marrow.Ui\`: immediate-mode kit primitives, clipping, layers, tooltips, local screen close, clipboard, chat, connected server address, player tab list, hovered item tooltips (\`hovered_tooltip\`, \`add_tooltip_line\`), open sign/book editor queries, container screen introspection (\`menu_screen_info\`, \`menu_slot_meta\`, \`menu_title\`, \`menu_title_key\`, \`set_screen_menu_meta\`), HUD phase strata/bars/suppress/insets (\`hud_phase_context\`, \`hud_bars\`, \`set_hud_suppress\`, \`set_hud_inset\`), rotated sprites (\`sprite_ex\`), client-side sounds (\`play_client_sound\`), local client messages (\`add_client_message\`, including \`MSG_FLAG_JSON\` text components), and composition for Minecraft-native, integer-snapped UIs emitting a semantic UI tree.
7. \`marrow.Gpu\`: meshes and instanced draw overflow feedback (\`mesh_draw_instanced\`/\`dropped_instances\`), persistent 16-byte LOD terrain regions (\`lod_upsert\`/\`lod_remove\`/\`lod_set_visible\`/\`lod_clear\`), \`memory_info\`, far-clip/atmosphere/fog/cloud controls (\`set_far_plane\`/\`atmosphere_info\`/\`set_fog_override\`/\`set_cloud_range\`), vanilla weather suppression, rain/snow lean, and render-only time-of-day/weather overrides (\`set_weather_suppress\`/\`set_weather_lean\`/\`set_sky_override\`), \`rendered_sections\`, skeletal bones, particles (including \`set_client_particle_wind_field\`), VFX, camera overrides, FOV, \`camera_state\`, smooth-camera/hand/block-outline controls, retained held-item tinting (\`held_item_tint_set\`), in-world and camera-space 3D item, first-person player arm, and text rendering (\`world_item_draw\`/\`player_arm_draw\`/\`world_text_draw\`/\`world_text_draw_outlined\`), per-frame additive entity pose offsets (\`entity_pose_offset\`), per-slot entity glow and hidden render overrides (\`set_entity_glow_overrides\`/\`set_entity_hidden_overrides\`), per-frame placed banner cloth shaping (\`banner_cloth_set\`), per-frame block entity pose offsets (\`block_entity_pose_offset\`), dynamic block mimics and framed materials (\`set_block_mimic\`/\`set_block_materials\`/\`clear_block_mimics\`), opt-in sprite-aware foliage quad subdivision (\`set_terrain_subdivision\`), custom and host-sprite textures (\`texture_upload_rgba8\`/\`texture_from_sprite\`/\`texture_write_rgba8\`/\`tex_destroy\`), 3-frame ringed UBOs (\`ubo_create\`/\`ubo_write\`/\`ubo_destroy\`), fullscreen post passes (\`post_pass\`/\`post_pass_ex\`), read-only resource sharing (\`resource_share\`/\`resource_lookup\`), terrain-pass bindings (\`terrain_set_bindings\`), lines, and volumetric beams.
8. \`marrow.WorldRead\`: read-only dimension-aware blocks and block-state property queries (\`block_state_prop\`, \`block_state_with\`), client-only block-action confirmation sequences (\`block_acks\`), client-only bounded event rings (\`client_damage_events\`, \`client_block_events\`, \`client_entity_events\`, \`client_sound_events\`), client-only baked block appearance and biome tints (\`appearance_epoch\`, \`block_appearance\`, \`biome_tints\`), world info (time, weather, difficulty, height), world and dimension identity (\`world_identity\`, \`dimension_name\`, \`dimension_list\`), bulk \`MCS1\` chunk snapshots, events, and loaded-chunk and block-entity pagination (\`chunk_snapshot\`, \`chunk_events\`, \`loaded_chunks\`, \`block_entities\`), server-only async saved-chunk reads, region discovery, and ephemeral \`MTS1\`/\`MCS1\` terrain previews (\`saved_regions_req\`, \`saved_region_mask_req\`, \`saved_chunk_req\`, \`world_query_cancel\`, \`world_query_poll\`, \`world_query_take\`, \`terrain_sample_req\`, \`terrain_preview_info\`), server-only loaded-chunk structure queries (\`chunk_structure_refs\`, \`structures_at\`), sign text, server-only container custom names (\`container_name\`), campfire slot/timer snapshots (\`campfire_info\`), and remaining trial spawner cooldown ticks (\`trial_spawner_cooldown_ticks\`), chunk load state, shape-aware raycasts (\`raycast\`, \`raycast_shapes\`), lighting, biomes, redstone, entities (including eye height, UUID, custom name, held or dropped items, dropped-item age via \`entity_age_ticks\`, and server-only \`entity_spawn_event\`/\`entity_spawn_source\`), players (including server-only \`player_respawn\`), and inventory slot reads.
9. \`marrow.WorldWrite\`: mutating blocks, batched scattered block writes (\`set_blocks\`), chest and shulker-box lid control (\`block_lid_set\`), fills, per-block biomes (\`set_biome\`), plain-text sign lines (\`set_sign_text\`), entities, entity velocity, creature panic (\`entity_panic\`), damage, audio, player game mode (\`player_set_game_mode\`), using blocks as a player (\`player_use_block\`), player inventory, storage transfers, dirty chunk sections, temporary chunk tickets (\`chunk_ticket\`), and screens.
10. \`marrow.Save\`: per-world opaque blob persistence, dirty flags, and string config key/value storage.
11. \`marrow.Data\`: tag checks and reverse member lookups (\`tag_entries\`), recipe counts, definition IDs, canonical hashes, packed \`.clot\` sections, and registry ID listings.
12. \`marrow.InputWrite\` (client-only): logical player action holds/clicks, held-stack drops (\`drop_held\`), local view turning, death/sleeping screen button presses, vanilla sign/book editor text input, open chat box draft editing (\`chat_input_set\`, never submits), and keybind rebind/reset/save (\`keybind_set\`, \`keybind_reset\`, \`keybind_reset_all\`, \`keybind_save\`).
13. \`marrow.MenuWrite\` (client-only): queued open-menu slot clicks, buttons, recipe placement, merchant trade selection, anvil item renaming, quick-craft drag cancel, same-event continuation, and bundle item selection.
14. \`marrow.Audio\` (client-only): streamed 48 kHz mono i16 PCM playback scaled by vanilla Master and each stream's selected category slider (Voice/Speech by default).
15. \`marrow.Mic\` (client-only): 48 kHz mono i16 PCM microphone capture with per-mod holds and independent read cursors.
16. \`marrow.Files\` (client-only): stateless read-only listing and reading of player-edited files under \`<gameDir>/config/<mod_id>/\` (1 MiB file cap, 1,024-entry cap) plus sandboxed \`.png\`/\`.json\`/\`.txt\`/\`.csv\` export write, list, and read-back under \`<gameDir>/exports/<mod_id>/\` (4 MiB file cap, 1,024-entry list cap, no symlinks or junctions).
17. \`marrow.Cache\`: async, rebuildable, CRC-32-checked 256-shard \`MCH1\` per-world disk cache under \`<gameDir>/.marrow/mod-cache/<mod_id>/<world_key>/\` (4 MiB entry cap, 1 GiB per mod/world and 4 GiB total defaults, 2 GiB free-disk floor, no symlinks or junctions).
18. \`marrow.SimHost\`: deterministic in-memory test layer providing all 17 SDK v3 services without a JVM.

## Platform & Bundled Modules
- **Minecraft 26.4.1 only (JDK 25 FFM):** attach directly to unmodified vanilla via \`marrow-agent-core.jar\` (typed \`com.marrow.mc264\` + \`java.lang.classfile\` hooks, zero Forge, Fabric, Mixin, ASM, or JNI). Earlier multi-version support for 1.7.10, 1.21.1, and 26.1.2 (Java 8, JNI, MVMAP) is dropped and archived on \`archive/legacy-multi-version\`; Marrow does not load Forge, Fabric, or NeoForge JARs.
- **CLI (\`cli\`, ${CLI_COMMAND_COUNT} commands):** ${CLI_COMMANDS.map((c) => `\`${c}\``).join(", ")}.
- **Bloodstream ([MarrowMC/bloodstream](https://github.com/MarrowMC/bloodstream)):** native 11-pass Renderpearl v2 HDR shader engine (Vulkan and Metal 3 MSL 3.0) with ${SITE_COUNTS.signatureShaders} original Signature Shaders and ${SITE_COUNTS.gradingPresets} classic presets (${SITE_COUNTS.builtinShaders} built-in total), plus a live 26.4.1 \`BSZP\` v1 runner on Vulkan and Apple M4 native Metal 3 for external OptiFine and Iris \`.zip\` shaderpacks (4 verified packs, fail-closed vanilla fallback on unsupported packs; verified on RTX 5070 Ti Vulkan and Apple M4 Metal 3).
- **Vessel & Mod Ports:** performance modules ([MarrowMC/vessel](https://github.com/MarrowMC/vessel)) and five unofficial ports (\`LaserIO\`, \`JEI\`, \`Refined Storage 2\`, \`Ender IO\`, \`Mekanism\`) live under https://github.com/MarrowMC.

## Guides (${DOC_PAGES.length} guides across ${docGroups.length} groups: ${docGroups.join(", ")})
Guides use canonical seed \`0x6D6172726F77\` (\`120265299357559\`, ASCII "marrow").
${docsList}

## Workspace Packages (${pkgHeading})
Strict dependency DAG (Tier 0..7): ${SITE_COUNTS.workspacePackages} packages, ${SITE_COUNTS.workspaceEdges} dependency edges, 0 cycles, 0 upward deps.
${pkgList}

## Verified Measurements
Derived directly from \`tests/bench/receipts/*.json\`.
- Native CLI (\`marrow.exe\`, Windows x64, \`--opt=2\`): ${fmtMiB(artifacts?.marrowExeBytes)}.
- Windows runtime core (\`marrow.dll\` + \`marrow-bridge-core.jar\` + \`marrow-agent-core.jar\`): ${fmtMiB(artifacts?.runtimeCoreWinBytes)} vs Fabric + API ${fmtMiB(loaders?.fabricPlusApiBytes)} (${fmtNum(comparisons?.fabricLoaderPlusApiOverMarrowCore, 2, "x")} smaller) vs NeoForge ${fmtMiB(loaders?.neoforgeBytes)} (${fmtNum(comparisons?.neoforgeLoaderOverMarrowCore, 2, "x")} smaller). macOS \`libmarrow.dylib\`: ${fmtMiB(artifacts?.libmarrowDylibBytes)}.
- Offline 200-mod manifest fuse (\`marrow bench --mods 200\`): ${fmtNum(m200?.fuseColdMs, 3, " ms")} to ${fmtKiB(m200?.clotBytes)} \`.clot\`; warm \`mmap\` + header check: ${fmtNum(m200?.warmBootUs, 1, " us")}; asset lookup: ${fmtNum(m200?.assetLookupNs, 2, " ns/op")}.
- 10,000-node SoA factory tick (${siphon?.edgeCount?.toLocaleString("en-US") ?? "7,500"} edges, ${siphon?.bytesAllocated ?? 0} B alloc): ${fmtNum(siphon?.avgUs, 2, " us/tick")} vs OpenJDK 25 \`HashMap<Long, BlockEntity>\` ${fmtNum(java10k?.avgUs, 2, " us/tick")} (${speedupHash} faster) and direct-ref OOP ${fmtNum(java10k?.directRefAvgUs, 2, " us/tick")} (${speedupDirect} faster).
- Minecraft 26.4.1 unshaded Vessel receipts (\`marrow.mc264_receipt/2\`, commit \`d3f39e78\`, vessel \`2a18606\`, ${vessel.measuredArmCount}/${vessel.armCount} suite-arm slots measured, status \`${vessel.status}\`): RTX 5070 Ti 1080p RD 12 default VK ${fmtNum(RECEIPT_SUMMARY.mc264Unshaded.adais?.suites.s1_1080p_rd12_vk?.arms.marrow_vessel_vk?.avgFps, 1, " avg FPS")} vs Sodium 0.9.4 ${fmtNum(RECEIPT_SUMMARY.mc264Unshaded.adais?.suites.s1_1080p_rd12_vk?.arms.sodium_vk?.avgFps, 1, "")} (partial 29/94 clean; prior \`df001cf7\` 97/97 complete); RTX 3080 Ti Laptop 1080p RD 12 default VK ${fmtNum(RECEIPT_SUMMARY.mc264Unshaded.blade?.suites.S1_rd12_vk?.arms.marrow_vessel_vk?.avgFps, 1, " avg FPS")} vs Sodium ${fmtNum(RECEIPT_SUMMARY.mc264Unshaded.blade?.suites.S1_rd12_vk?.arms.sodium_vk?.avgFps, 1, "")} (99/99, 11/11 suites); Apple M4 720p RD 12 native Metal 3 ${fmtNum(RECEIPT_SUMMARY.mc264Unshaded.air?.suites.s1_720p_rd12_if2?.arms.marrow_vessel_metal?.avgFps, 1, " avg FPS")} vs Sodium MoltenVK ${fmtNum(RECEIPT_SUMMARY.mc264Unshaded.air?.suites.s1_720p_rd12_if2?.arms.sodium_vk?.avgFps, 1, "")} (71/71, 9 suites, CAMetalLayer capped at 120 Hz); 2-vCPU Linux VPS Mesa 25.0.7 software rendering (no GPU) 360p RD 6 ${fmtNum(RECEIPT_SUMMARY.mc264Unshaded.vps?.suites.s1_360p_rd6_static?.arms.marrow_vessel_vk?.avgFps, 1, " avg FPS")} vs Sodium Lavapipe ${fmtNum(RECEIPT_SUMMARY.mc264Unshaded.vps?.suites.s1_360p_rd6_static?.arms.sodium_vk?.avgFps, 1, "")} / llvmpipe GL ${fmtNum(RECEIPT_SUMMARY.mc264Unshaded.vps?.suites.s1_360p_rd6_static?.arms.sodium_gl?.avgFps, 1, "")} (52/52, 5/5 suites).
## Routes
- ${ORIGIN}/
- ${ORIGIN}/download/ (launcher status, CLI/agent quickstart, releases, and Minecraft compatibility)
- ${ORIGIN}/changelog/ (release notes)
- ${ORIGIN}/docs/ (all guides in one file: ${ORIGIN}/docs/llms-full.txt)
- ${ORIGIN}/api/
- ${ORIGIN}/playground/
- ${ORIGIN}/llms.txt
`;
}

function buildSitemap(): string {
  const urls = ROUTES.filter((r) => r.url !== "/404" && !r.noSitemap)
    .map((r) => `  <url><loc>${ORIGIN}${withTrailingSlash(r.url)}</loc></url>`)
    .join("\n");
  return `<?xml version="1.0" encoding="UTF-8"?>
<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
${urls}
</urlset>
`;
}

function normalizeMediaRef(raw: string): string | null {
  if (!raw.startsWith("/media/")) return null;
  if (raw.includes("${")) return null;
  const clean = raw.split(/[?#]/, 1)[0];
  if (clean === "/media/" || clean.length <= "/media/".length) return null;
  return clean;
}

function recordRef(refs: Map<string, Set<string>>, mediaPath: string, source: string): void {
  let set = refs.get(mediaPath);
  if (!set) {
    set = new Set<string>();
    refs.set(mediaPath, set);
  }
  set.add(source);
}

function isForbiddenMedia(filename: string): boolean {
  const lower = filename.toLowerCase();
  if (FORBIDDEN_MEDIA_NAMES.has(lower)) return true;
  return FORBIDDEN_MEDIA_PATTERNS.some((re) => re.test(lower));
}

async function dirExists(path: string): Promise<boolean> {
  try {
    return (await stat(path)).isDirectory();
  } catch {
    return false;
  }
}

async function verifyMediaIntegrity(): Promise<{ checkedRefs: number; distMediaFiles: number }> {
  const referenced = new Map<string, Set<string>>();

  recordRef(referenced, DEFAULT_OG_IMAGE, "scripts/prerender.tsx (DEFAULT_OG_IMAGE)");
  for (const route of ROUTES) {
    if (route.ogImage) {
      const normalized = normalizeMediaRef(route.ogImage);
      if (normalized) {
        recordRef(referenced, normalized, `scripts/prerender.tsx (route ${route.url})`);
      }
    }
  }

  const srcGlob = new Bun.Glob("**/*.{ts,tsx,css}");
  for await (const rel of srcGlob.scan({ cwd: SRC_DIR })) {
    const posixRel = rel.replace(/\\/g, "/");
    if (posixRel.startsWith("generated/")) continue;
    const content = await Bun.file(join(SRC_DIR, rel)).text();
    SOURCE_TOKEN_RE.lastIndex = 0;
    let match: RegExpExecArray | null;
    while ((match = SOURCE_TOKEN_RE.exec(content)) !== null) {
      const token = match[0];
      let candidate: string | null = null;
      if (token.startsWith("/*") || token.startsWith("//")) {
        continue;
      } else if (match[1]) {
        candidate = match[1];
      } else if (
        (token.startsWith('"') && token.endsWith('"')) ||
        (token.startsWith("'") && token.endsWith("'")) ||
        (token.startsWith("`") && token.endsWith("`"))
      ) {
        candidate = token.slice(1, -1);
      }
      if (!candidate) continue;
      const normalized = normalizeMediaRef(candidate);
      if (normalized) {
        recordRef(referenced, normalized, `src/${posixRel}`);
      }
    }
  }

  const missingRefs: string[] = [];
  for (const [mediaPath, sources] of [...referenced.entries()].sort((a, b) => a[0].localeCompare(b[0]))) {
    if (mediaPath.includes("..")) {
      missingRefs.push(`${mediaPath} (invalid path traversal, referenced by ${[...sources].sort().join(", ")})`);
      continue;
    }
    const relFromDist = mediaPath.slice(1);
    const target = join(DIST_DIR, relFromDist);
    if (!(await Bun.file(target).exists())) {
      missingRefs.push(`${mediaPath} (referenced by ${[...sources].sort().join(", ")})`);
    }
  }

  const distMediaDir = join(DIST_DIR, "media");
  const forbiddenFound: string[] = [];
  let distMediaFiles = 0;
  if (await dirExists(distMediaDir)) {
    const mediaGlob = new Bun.Glob("**/*");
    for await (const rel of mediaGlob.scan({ cwd: distMediaDir })) {
      const posixRel = rel.replace(/\\/g, "/");
      distMediaFiles++;
      if (isForbiddenMedia(basename(posixRel))) {
        forbiddenFound.push(`dist/media/${posixRel}`);
      }
    }
    forbiddenFound.sort();
  }

  if (missingRefs.length > 0 || forbiddenFound.length > 0) {
    const parts: string[] = ["Media integrity check failed:"];
    if (missingRefs.length > 0) {
      parts.push(`Missing referenced media files in dist/media/ (${missingRefs.length}):\n  - ${missingRefs.join("\n  - ")}`);
    }
    if (forbiddenFound.length > 0) {
      parts.push(`Forbidden legacy media files found in dist/media/ (${forbiddenFound.length}):\n  - ${forbiddenFound.join("\n  - ")}`);
    }
    throw new Error(parts.join("\n"));
  }

  return { checkedRefs: referenced.size, distMediaFiles };
}

async function verifyApiDataIntegrity(): Promise<{ pkgJsonCount: number; searchIndexBytes: number }> {
  const pkgDir = join(DIST_DIR, "data", "api", "pkg");
  if (!(await dirExists(pkgDir))) {
    throw new Error(`API data check failed: missing directory ${pkgDir}. Run \`bun run gen:docs\` before \`vite build\`.`);
  }

  const entries = (await readdir(pkgDir)).filter((f) => f.endsWith(".json"));
  if (entries.length < WORKSPACE_PACKAGE_COUNT) {
    throw new Error(
      `API data check failed: expected at least ${WORKSPACE_PACKAGE_COUNT} package JSON files in dist/data/api/pkg/, found ${entries.length}.`
    );
  }

  const missingPkgs: string[] = [];
  for (const pkg of API_MANIFEST) {
    if (!(await Bun.file(join(pkgDir, `${pkg.pkg}.json`)).exists())) {
      missingPkgs.push(pkg.pkg);
    }
  }
  if (missingPkgs.length > 0) {
    throw new Error(`API data check failed: missing JSON chunks for ${missingPkgs.length} manifest package(s): ${missingPkgs.join(", ")}`);
  }

  const searchIndexPath = join(DIST_DIR, "data", "api", "search-index.json");
  const searchFile = Bun.file(searchIndexPath);
  if (!(await searchFile.exists()) || searchFile.size === 0) {
    throw new Error(`API data check failed: missing or empty ${searchIndexPath}.`);
  }

  return { pkgJsonCount: entries.length, searchIndexBytes: searchFile.size };
}

function minifyCss(filename: string, raw: string): string {
  const res = transformCss({
    filename,
    code: Buffer.from(raw, "utf8"),
    minify: true,
    errorRecovery: true,
  });
  return Buffer.from(res.code).toString("utf8");
}

const APP_SPECULATION_RULES =
  '<script type="speculationrules">' +
  JSON.stringify({
    prerender: [{ where: { href_matches: "/docs/*" }, eagerness: "moderate" }],
  }) +
  "</script>";

const DOCS_SPECULATION_RULES =
  '<script type="speculationrules">' +
  JSON.stringify({
    prerender: [
      {
        where: {
          and: [
            { href_matches: "/*" },
            { not: { href_matches: "/docs/*" } },
            { not: { href_matches: "/*.md" } },
            { not: { href_matches: "/*.txt" } },
            { not: { href_matches: "/*.json" } },
            { not: { href_matches: "/*.xml" } },
            { not: { href_matches: "/*.sh" } },
            { not: { href_matches: "/*.ps1" } },
          ],
        },
        eagerness: "moderate",
      },
    ],
  }) +
  "</script>";

async function findLazyRouteHeadTags(template: string, jsPattern: RegExp, cssPattern: RegExp): Promise<string> {
  const assetsDir = join(DIST_DIR, "assets");
  if (!(await dirExists(assetsDir))) return "";
  const files = await readdir(assetsDir);
  const tags: string[] = [];
  for (const f of files.sort()) {
    const href = `/assets/${escapeAttr(f)}`;
    if (template.includes(href)) continue;
    if (cssPattern.test(f)) {
      const css = await Bun.file(join(assetsDir, f)).text();
      if (!/<\/style/i.test(css)) {
        tags.push(`<style>${css}</style>`);
      } else {
        tags.push(`<link rel="stylesheet" crossorigin href="${href}" />`);
      }
    } else if (jsPattern.test(f)) {
      tags.push(`<link fetchpriority="low" rel="modulepreload" crossorigin href="${href}" />`);
    }
  }
  return tags.join("\n    ");
}

function findApiRouteHeadTags(template: string): Promise<string> {
  return findLazyRouteHeadTags(
    template,
    /^(ApiPage|apiLoader|data-api-manifest|data-marrow-seed)-[^/]+\.js$/,
    /^ApiPage-[^/]+\.css$/
  );
}

async function findDocsRouteHeadTags(template: string): Promise<string> {
  const assetsDir = join(DIST_DIR, "assets");
  if (!(await dirExists(assetsDir))) return "";
  const files = await readdir(assetsDir);
  const tags: string[] = [];
  for (const f of files.sort()) {
    const href = `/assets/${escapeAttr(f)}`;
    if (template.includes(href)) continue;
    if (/^DocsPage-[^/]+\.css$/.test(f)) {
      tags.push(`<link rel="stylesheet" crossorigin href="${href}" />`);
    } else if (/^(DocsPage|data-docs)-[^/]+\.js$/.test(f)) {
      tags.push(`<link rel="modulepreload" crossorigin href="${href}" />`);
    }
  }
  return tags.join("\n    ");
}

const MOJANGLES_FACE_RE = /@font-face\s*\{[^}]*\/fonts\/minecraft\.otf[^}]*\}/g;
const MOJANGLES_PRELOAD_RE = /\s*<link\b(?=[^>]*\brel=["']preload["'])(?=[^>]*\bhref=["']\/fonts\/minecraft\.otf["'])[^>]*\/?>/gi;
const MOJANGLES_FALLBACK_FACE =
  '@font-face{font-family:"Mojangles";src:url("/fonts/minecraft-v1.woff2") format("woff2");font-weight:400;font-style:normal;font-display:swap}';

/**
 * Builds an inline <head> snippet that registers the 3.6 KB Mojangles WOFF2 as a
 * binary FontFace before <body> parses. Unlike a CSS data: URI (which Chromium
 * decodes lazily on first layout, causing a 1-frame fallback shift on /mods/ and
 * /playground/), passing a Uint8Array decodes synchronously before first paint.
 */
async function loadMojanglesBootHtml(): Promise<string | null> {
  const f = Bun.file(join(DIST_DIR, "fonts", "minecraft-v1.woff2"));
  if (!(await f.exists())) return null;
  const b64 = Buffer.from(await f.arrayBuffer()).toString("base64");
  return (
    `<script>(function(){try{var b=atob("${b64}"),n=b.length,u=new Uint8Array(n);for(var i=0;i<n;i++)u[i]=b.charCodeAt(i);` +
    `var f=new FontFace("Mojangles",u,{weight:"400",style:"normal",display:"swap"});document.fonts.add(f);f.load();}catch(_e){var s=document.createElement("style");s.textContent=${JSON.stringify(MOJANGLES_FALLBACK_FACE)};document.head.appendChild(s);}})();</script>` +
    `<noscript><style>${MOJANGLES_FALLBACK_FACE}</style></noscript>`
  );
}

const DOCS_FONT_PRELOADS =
  '<link rel="preload" href="/fonts/geist-latin-v1.woff2" as="font" type="font/woff2" crossorigin>';
const DOCS_MONO_PRELOAD =
  '<link rel="preload" href="/fonts/geist-mono-latin-v1.woff2" as="font" type="font/woff2" crossorigin>';
const DOCS_CARD_SIZES = "(min-width: 768px) 300px, calc(100vw - 68px)";

const DOCS_BAR_HTML =
  '<div class="bar">' +
  '<button class="bar-guides" type="button" data-do="menu" aria-label="Guides menu" aria-expanded="false">' +
  '<svg class="mc-px-icon bar-guides-open" width="12" height="12" viewBox="0 0 12 12" fill="currentColor" aria-hidden="true"><path d="M1 1h10v2H1zm0 4h10v2H1zm0 4h10v2H1z"/></svg>' +
  '<svg class="mc-px-icon bar-guides-close" width="10" height="10" viewBox="0 0 10 10" fill="currentColor" aria-hidden="true"><path d="M1 1h2v2H1zm6 0h2v2H7zM3 3h4v4H3zM1 7h2v2H1zm6 0h2v2H7z"/></svg>' +
  "<span>Guides</span>" +
  "</button>" +
  "</div>";

const DOCS_SIDE_COLLAPSE_BTN =
  '<button class="icon side-collapse" type="button" data-do="side" aria-label="Hide sidebar" title="Hide sidebar">' +
  '<svg class="ic" viewBox="0 0 24 24"><rect x="3" y="4" width="18" height="16" rx="0"/><path d="M9 4v16"/></svg>' +
  "</button>";

// Wires the shared TopNav mobile drawer, Mac shortcut label, bfcache guard, and instant
// outbound prefetch/prerender on static Bloodline pages. Bloodline's SPA router only swaps
// .page, so this header and its listeners stay mounted across /docs/* navigations.
const DOCS_TOPNAV_SCRIPT =
  "<script>(function(){" +
  // Bloodline calls history.replaceState inside pagehide, which makes Chromium evict /docs/
  // from bfcache (IgnoreEventAndEvict). scrollend and pushState already persist scrollY.
  "var hiding=false,origRS=history.replaceState;" +
  "addEventListener('pagehide',function(){hiding=true;setTimeout(function(){hiding=false;},0);},true);" +
  "addEventListener('pageshow',function(){hiding=false;},true);" +
  "history.replaceState=function(){if(hiding)return;return origRS.apply(this,arguments);};" +
  "var h=document.querySelector('.topnav');if(!h)return;" +
  "var k=h.querySelector('.nav-search-key'),sb=h.querySelector('.nav-search');" +
  "if(/Mac|iPhone|iPad|iPod/i.test(navigator.platform||navigator.userAgent)){" +
  "if(k)k.textContent='\\u2318 K';if(sb)sb.title='Search (\\u2318 K)';}" +
  // Prefetch/prerender main-site routes when leaving /docs/ so TopNav feels like one SPA.
  "var hasSR=typeof HTMLScriptElement!=='undefined'&&HTMLScriptElement.supports&&HTMLScriptElement.supports('speculationrules');" +
  "var pf=new Map(),inf=new Map(),pr=new Map(),warmedAt=0,ht=0,TTL=50000;" +
  "function okNet(strict){if(document.prerendering)return false;var c=navigator.connection;if(!c)return true;if(c.saveData)return false;var e=c.effectiveType;if(e==='slow-2g'||e==='2g')return false;return !strict||e!=='3g';}" +
  "function addPR(u){if(!hasSR||pr.has(u))return;if(pr.size>=2){var o=pr.keys().next().value,oe=pr.get(o);if(oe)oe.remove();pr.delete(o);}var s=document.createElement('script');s.type='speculationrules';s.textContent=JSON.stringify({prerender:[{urls:[u],eagerness:'immediate'}]});document.head.appendChild(s);pr.set(u,s);}" +
  "function outUrl(a){if(!a||a.target==='_blank'||a.origin!==location.origin)return null;var p=a.pathname;if(p.startsWith('/docs'))return null;return p+a.search;}" +
  "function warmFetch(u){var t=pf.get(u);if(t&&Date.now()-t<TTL)return Promise.resolve();var x=inf.get(u);if(x)return x;" +
  "var q=fetch(u,{credentials:'same-origin',priority:'low'}).then(function(r){return r.ok?r.arrayBuffer().then(function(){pf.set(u,Date.now());}):0;}).catch(function(){}).finally(function(){inf.delete(u);});inf.set(u,q);return q;}" +
  "function warmUrl(u,render){if(!u||!okNet(render))return;var q=warmFetch(u);if(render&&hasSR)q.then(function(){if(okNet(true))addPR(u);});}" +
  "h.addEventListener('pointerenter',function(){if(Date.now()-warmedAt<TTL||!okNet(true))return;warmedAt=Date.now();['/','/mods/','/packs/','/shaders/','/api/','/download/'].forEach(function(u){warmFetch(u);});},{passive:true});" +
  "h.addEventListener('pointerover',function(e){var a=e.target.closest&&e.target.closest('a'),u=outUrl(a);if(!u)return;warmUrl(u,false);if(ht)clearTimeout(ht);ht=setTimeout(function(){ht=0;warmUrl(u,true);},50);},{passive:true});" +
  "h.addEventListener('pointerout',function(e){if(ht&&e.target.closest&&e.target.closest('a')){clearTimeout(ht);ht=0;}},{passive:true});" +
  "['pointerdown','touchstart','focusin'].forEach(function(t){h.addEventListener(t,function(e){var a=e.target.closest&&e.target.closest('a'),u=outUrl(a);if(u)warmUrl(u,true);},{passive:true});});" +
  "var btn=h.querySelector('.nav-menu-btn'),nav=h.querySelector('#primary-nav');" +
  "if(!btn||!nav)return;" +
  "var openSvg=btn.innerHTML;" +
  "var closeSvg='<svg class=\"mc-px-icon\" width=\"10\" height=\"10\" viewBox=\"0 0 10 10\" fill=\"currentColor\" aria-hidden=\"true\"><path d=\"M1 1h2v2H1zm6 0h2v2H7zM3 3h4v4H3zM1 7h2v2H1zm6 0h2v2H7z\"/></svg>';" +
  "var scrim=null;" +
  "function set(on){" +
  "if(on){document.documentElement.classList.remove('nav-open');" +
  "var gm=document.querySelector('.bar [data-do=menu]');if(gm)gm.setAttribute('aria-expanded','false');" +
  "nav.setAttribute('data-open','true');h.setAttribute('data-menu-open','true');" +
  "if(!scrim){scrim=document.createElement('div');scrim.className='nav-menu-scrim';scrim.setAttribute('role','presentation');scrim.onclick=function(){set(false)};}" +
  "if(!scrim.isConnected)h.appendChild(scrim);" +
  "}else{nav.removeAttribute('data-open');h.removeAttribute('data-menu-open');if(scrim&&scrim.isConnected)scrim.remove();}" +
  "btn.setAttribute('aria-expanded',on?'true':'false');" +
  "btn.setAttribute('aria-label',on?'Close menu':'Open menu');" +
  "btn.innerHTML=on?closeSvg:openSvg;}" +
  "btn.addEventListener('click',function(){set(!nav.hasAttribute('data-open'));});" +
  "nav.addEventListener('click',function(e){if(e.target.closest('a'))set(false);});" +
  "if(sb)sb.addEventListener('click',function(){set(false);});" +
  "var gm=document.querySelector('.bar [data-do=menu]');if(gm)gm.addEventListener('click',function(){set(false);});" +
  "document.addEventListener('keydown',function(e){if(e.key==='Escape')set(false);});" +
  "})();</script>";

/**
 * Injects the site's exact SSR-rendered TopNav into every Bloodline-built /docs/ HTML page
 * so navigation links, logo, search, and mobile drawer stay identical across marrowmc.com.
 */
async function injectDocsTopNav(docsDir: string, renderTopNav: (url: string) => string): Promise<number> {
  if (!(await dirExists(docsDir))) return 0;
  const rootNav = renderTopNav("/docs/").replace(IMAGE_PRELOAD_LINK_RE, "");
  const subNav = renderTopNav("/docs/page/").replace(IMAGE_PRELOAD_LINK_RE, "");
  const barRe = /<header class="bar">[\s\S]*?<\/header>/;
  const themeBtn = '<button class="icon" type="button" data-do="theme" aria-label="Toggle theme">';
  const thumbs = new Set<string>();
  const thumbsDir = join(DIST_DIR, "media", "thumbs");
  if (await dirExists(thumbsDir)) {
    const tg = new Bun.Glob("**/*.webp");
    for await (const rel of tg.scan({ cwd: thumbsDir })) {
      thumbs.add(rel.replace(/\\/g, "/"));
    }
  }
  // Prepare minified inline CSS for Bloodline's app.*.css and marrow.css so /docs/* has
  // zero render-blocking stylesheet round trips (and zero max-age=0 revalidation on marrow.css).
  // A disabled marker <link rel="stylesheet"> keeps Bloodline's SPA version check intact without fetching.
  const mojanglesBoot = await loadMojanglesBootHtml();
  const marrowCssFile = Bun.file(join(docsDir, "marrow.css"));
  const marrowCssRawMin = (await marrowCssFile.exists())
    ? minifyCss("marrow.css", await marrowCssFile.text())
    : "";
  const marrowCssMin = mojanglesBoot
    ? marrowCssRawMin.replace(MOJANGLES_FACE_RE, "")
    : marrowCssRawMin;
  const appCssCache = new Map<string, { markerHref: string; inlineHtml: string }>();
  const getInlineDocsCss = async (appHref: string): Promise<{ markerHref: string; inlineHtml: string } | null> => {
    const cached = appCssCache.get(appHref);
    if (cached) return cached;
    if (!appHref.startsWith("/docs/") || appHref.includes("..")) return null;
    const appFile = Bun.file(join(DIST_DIR, appHref.slice(1)));
    if (!(await appFile.exists())) return null;
    const appCssMin = minifyCss(basename(appHref), await appFile.text());
    if (/<\/style/i.test(appCssMin) || /<\/style/i.test(marrowCssMin)) return null;
    const hasher = new Bun.CryptoHasher("sha256");
    hasher.update(appCssMin);
    hasher.update("\0");
    hasher.update(marrowCssMin);
    const v = hasher.digest("hex").slice(0, 8);
    const markerHref = `${appHref}?v=${v}`;
    const inlineHtml =
      `<link rel="stylesheet" href="${escapeAttr(markerHref)}" disabled>` +
      (mojanglesBoot ?? "") +
      `<style>${appCssMin}</style>` +
      (marrowCssMin ? `<style>${marrowCssMin}</style>` : "");
    const entry = { markerHref, inlineHtml };
    appCssCache.set(appHref, entry);
    return entry;
  };
  const appCssLinkRe = /<link rel="stylesheet" href="(\/docs\/_bl\/app\.[^"]+\.css)">/;
  const marrowCssLinkRe = /<link rel="stylesheet" href="\/docs\/marrow\.css">/;

  const glob = new Bun.Glob("**/*.html");
  let count = 0;
  let already = 0;

  for await (const rel of glob.scan({ cwd: docsDir })) {
    const filePath = join(docsDir, rel);
    const raw = await Bun.file(filePath).text();
    if (raw.includes('class="topnav"')) { already++; continue; }
    if (!barRe.test(raw)) continue;

    const norm = rel.replace(/\\/g, "/");
    const navHtml = norm === "index.html" ? rootNav : subNav;
    let headExtra = DOCS_FONT_PRELOADS;
    if (/<(?:code|pre)\b/i.test(raw)) {
      headExtra += DOCS_MONO_PRELOAD;
    }

    // Attach responsive 640w/1280w srcset to docs card thumbnails (keeping data-depth intact).
    let lcpCardPreload = "";
    let promotedFirst = false;
    const withThumbs = raw.replace(
      /(<div class="cards">\s*<ul>)([\s\S]*?)(<\/ul>\s*<\/div>)/g,
      (_all, open: string, inner: string, close: string) => {
        const updated = inner.replace(
          /<img src="\/media\/([^"]+\.webp)"([^>]*)>/g,
          (tag: string, mediaRel: string, rest: string) => {
            if (!thumbs.has(mediaRel) || rest.includes("srcset=")) return tag;
            const srcSet = `/media/thumbs/${mediaRel} 640w, /media/${mediaRel} 1280w`;
            let attrs = rest;
            if (norm === "index.html" && !promotedFirst) {
              promotedFirst = true;
              attrs = attrs
                .replace('loading="lazy"', 'loading="eager" fetchpriority="high"')
                .replace('decoding="async"', 'decoding="sync"');
              lcpCardPreload = `<link rel="preload" as="image" imagesrcset="${srcSet}" imagesizes="${DOCS_CARD_SIZES}" fetchpriority="high">`;
            }
            return `<img src="/media/thumbs/${mediaRel}" srcset="${srcSet}" sizes="${DOCS_CARD_SIZES}"${attrs}>`;
          }
        );
        return open + updated + close;
      }
    );
    if (lcpCardPreload) headExtra = lcpCardPreload + headExtra;

    let styled = withThumbs;
    const appCssMatch = appCssLinkRe.exec(styled);
    const inlined = appCssMatch ? await getInlineDocsCss(appCssMatch[1]) : null;
    if (appCssMatch && inlined) {
      // Place LCP image and font preloads ahead of inlined CSS/scripts for earliest discovery.
      styled = styled
        .replace(marrowCssLinkRe, "")
        .replace(appCssMatch[0], () => `${headExtra}${inlined.inlineHtml}`)
        .replace("</head>", () => `${DOCS_SPECULATION_RULES}</head>`);
    } else {
      styled = styled.replace("</head>", () => `${headExtra}${DOCS_SPECULATION_RULES}</head>`);
    }

    let next = styled
      .replace("<body>", '<body class="has-topnav">')
      .replace(barRe, () => `${navHtml}${DOCS_BAR_HTML}`)
      .replace(/<div class="side-head">[\s\S]*?<\/div>/, "")
      .replace("</body>", () => `${DOCS_TOPNAV_SCRIPT}</body>`);

    if (next.includes(themeBtn)) {
      next = next.replace(
        themeBtn,
        `${DOCS_SIDE_COLLAPSE_BTN}<button class="icon" type="button" data-do="theme" aria-label="Toggle theme" title="Toggle theme">`
      );
    }

    await Bun.write(filePath, next);
    count++;
  }

  if (count === 0 && already === 0) {
    throw new Error(`injectDocsTopNav found 0 Bloodline pages with <header class="bar"> in ${docsDir}.`);
  }
  return count;
}

async function main() {
  let template = await Bun.file(join(DIST_DIR, "index.html")).text();
  if (!template.includes(ROOT_PLACEHOLDER)) {
    throw new Error(`Prerender template is missing ${ROOT_PLACEHOLDER}.`);
  }
  // Inline the single main stylesheet (~16 KiB gzipped) to remove the render-blocking CSS round trip.
  // All React routes navigate client-side after first load, so visitors only pay it once.
  const mainCssMatch = /<link\b(?=[^>]*\brel=["']stylesheet["'])[^>]*\bhref=["'](\/assets\/index-[^"']+\.css)["'][^>]*>/i.exec(template);
  if (mainCssMatch) {
    const mainCssPath = join(DIST_DIR, mainCssMatch[1].slice(1));
    const mojanglesBoot = await loadMojanglesBootHtml();
    let mainCss = await Bun.file(mainCssPath).text();
    let strippedMojangles = false;
    if (mojanglesBoot && MOJANGLES_FACE_RE.test(mainCss)) {
      MOJANGLES_FACE_RE.lastIndex = 0;
      mainCss = mainCss.replace(MOJANGLES_FACE_RE, "");
      template = template.replace(MOJANGLES_PRELOAD_RE, "");
      strippedMojangles = true;
    }
    if (!/<\/style/i.test(mainCss)) {
      const boot = strippedMojangles && mojanglesBoot ? mojanglesBoot : "";
      template = template.replace(mainCssMatch[0], () => `${boot}<style>${mainCss}</style>`);
    }
  }
  const ssrEntry = await import(join(SSR_DIR, "entry-server.js"));
  const render: (url: string) => string = ssrEntry.render;
  const renderTopNav: (url: string) => string = ssrEntry.renderTopNav;
  const [apiHeadTags, changelogHeadTags, submitHeadTags, playgroundHeadTags, docsHeadTags] = await Promise.all([
    findApiRouteHeadTags(template),
    findLazyRouteHeadTags(template, /^ChangelogPage-[^/]+\.js$/, /^ChangelogPage-[^/]+\.css$/),
    findLazyRouteHeadTags(template, /^SubmitPage-[^/]+\.js$/, /^SubmitPage-[^/]+\.css$/),
    findLazyRouteHeadTags(template, /^PlaygroundPage-[^/]+\.js$/, /^PlaygroundPage-[^/]+\.css$/),
    findDocsRouteHeadTags(template),
  ]);

  const ssrErrors: string[] = [];
  let activeRoute = "<init>";
  const origConsoleError = console.error;
  console.error = (...args: unknown[]) => {
    const msg = args.map((a) => (a instanceof Error ? a.stack ?? a.message : String(a))).join(" ");
    ssrErrors.push(`console.error on ${activeRoute}: ${msg}`);
    origConsoleError(...args);
  };
  const onUnhandledRejection = (reason: unknown) => {
    const msg = reason instanceof Error ? reason.stack ?? reason.message : String(reason);
    ssrErrors.push(`unhandledRejection on ${activeRoute}: ${msg}`);
  };
  process.on("unhandledRejection", onUnhandledRejection);

  try {
    for (const route of ROUTES) {
      activeRoute = route.url;
      let appHtml = render(route.url);
      // Keep only the single fetchPriority="high" LCP image preload (hoisted into <head> before scripts)
      // and strip React 19's extra eager image preloads so secondary cards never race the LCP image.
      let hoistedLcpPreload = "";
      appHtml = appHtml.replace(IMAGE_PRELOAD_LINK_RE, (tag) => {
        if (!hoistedLcpPreload && /fetchpriority=["']high["']/i.test(tag)) {
          hoistedLcpPreload = tag
            .replace(/imageSrcSet=/g, "imagesrcset=")
            .replace(/imageSizes=/g, "imagesizes=")
            .replace(/fetchPriority=/g, "fetchpriority=");
        }
        return "";
      });
      const canonical =
        route.url === "/404"
          ? ORIGIN + "/"
          : ORIGIN + withTrailingSlash(route.url);
      const ogImg = ORIGIN + (route.ogImage ?? DEFAULT_OG_IMAGE);
      const metaTags = [
        `<link rel="canonical" href="${escapeAttr(canonical)}" />`,
        `<meta property="og:type" content="website" />`,
        `<meta property="og:site_name" content="Marrow" />`,
        `<meta property="og:title" content="${escapeAttr(route.title)}" />`,
        `<meta property="og:description" content="${escapeAttr(route.description)}" />`,
        `<meta property="og:url" content="${escapeAttr(canonical)}" />`,
        `<meta property="og:image" content="${escapeAttr(ogImg)}" />`,
        `<meta name="twitter:card" content="summary_large_image" />`,
        `<meta name="twitter:site" content="@usemarrow" />`,
        `<meta name="twitter:title" content="${escapeAttr(route.title)}" />`,
        `<meta name="twitter:description" content="${escapeAttr(route.description)}" />`,
        `<meta name="twitter:image" content="${escapeAttr(ogImg)}" />`,
      ].join("\n    ");

      const ssrPath = withTrailingSlash(route.url);
      let html = template
        .replace(/<!--title-->[\s\S]*?<!--\/title-->/, () => escapeAttr(route.title))
        .replace(
          /<meta name="description" content="[^"]*"\s*\/>/,
          () => `<meta name="description" content="${escapeAttr(route.description)}" />`
        )
        .replace("<!--meta-->", () => metaTags)
        .replace(ROOT_PLACEHOLDER, () => `<div id="root" data-ssr-path="${escapeAttr(ssrPath)}">${appHtml}</div>`);

      // Every route is fully SSR-prerendered, so let fonts and any LCP image finish before hydration JS.
      const entryOnError =
        "try{var k='marrow:chunk-reload',p=location.pathname+location.search,n=Date.now(),r=JSON.parse(sessionStorage.getItem(k)||'null');if((!r||r.path!==p||n-r.at>=15000)&&navigator.onLine!==false){sessionStorage.setItem(k,JSON.stringify({path:p,at:n}));location.reload();}}catch(_e){}";
      html = html
        .replace(
          /<script\b(?=[^>]*\btype=["']module["'])(?=[^>]*\bsrc=["']\/assets\/)(?![^>]*\bonerror=)/gi,
          `<script onerror="${entryOnError}"`
        )
        .replace(/<script\b(?=[^>]*\btype=["']module["'])(?![^>]*\bfetchpriority=)/gi, '<script fetchpriority="low"')
        .replace(/<link\b(?=[^>]*\brel=["']modulepreload["'])(?![^>]*\bfetchpriority=)/gi, '<link fetchpriority="low"');
      if (hoistedLcpPreload) {
        const anchorIdx = html.search(/<link\b[^>]*\bas=["']font["']|<script\b[^>]*\btype=["']module["']/i);
        if (anchorIdx >= 0) {
          html = html.slice(0, anchorIdx) + `${hoistedLcpPreload}\n    ` + html.slice(anchorIdx);
        } else {
          html = html.replace("</head>", () => `    ${hoistedLcpPreload}\n  </head>`);
        }
      } else if (route.url === "/" && !hasImagePreload(template, LCP_HERO_IMAGE)) {
        const lcpTag = `<link rel="preload" as="image" href="${escapeAttr(LCP_HERO_IMAGE)}" fetchpriority="high" />`;
        html = html.replace("</head>", () => `    ${lcpTag}\n  </head>`);
      }
      if (route.url === "/api") {
        const apiScriptTag = `<script>${API_PENDING_BOOT_SCRIPT}</script>`;
        const headEnd = html.indexOf("</head>");
        const headHtml = headEnd >= 0 ? html.slice(0, headEnd) : html;
        const moduleMatch = /<script\b[^>]*\btype=["']module["']/i.exec(headHtml);
        if (moduleMatch && moduleMatch.index >= 0) {
          html =
            html.slice(0, moduleMatch.index) +
            `${apiScriptTag}\n    ` +
            html.slice(moduleMatch.index);
        } else {
          html = html.replace("</head>", () => `    ${apiScriptTag}\n  </head>`);
        }
        const monoAnchor = html.search(/<link\b[^>]*\bhref=["']\/fonts\/geist-latin-v1\.woff2["'][^>]*>/i);
        if (monoAnchor >= 0) {
          html = html.slice(0, monoAnchor) + `${DOCS_MONO_PRELOAD}\n    ` + html.slice(monoAnchor);
        } else {
          html = html.replace("</head>", () => `    ${DOCS_MONO_PRELOAD}\n  </head>`);
        }
        if (apiHeadTags) {
          html = html.replace("</head>", () => `    ${apiHeadTags}\n  </head>`);
        }
      } else if (route.url === "/playground" || route.url === "/changelog") {
        const monoAnchor = html.search(/<link\b[^>]*\bhref=["']\/fonts\/geist-latin-v1\.woff2["'][^>]*>/i);
        if (monoAnchor >= 0) {
          html = html.slice(0, monoAnchor) + `${DOCS_MONO_PRELOAD}\n    ` + html.slice(monoAnchor);
        }
        const extra = route.url === "/changelog" ? changelogHeadTags : playgroundHeadTags;
        if (extra) {
          html = html.replace("</head>", () => `    ${extra}\n  </head>`);
        }
      } else if (route.url === "/submit" && submitHeadTags) {
        html = html.replace("</head>", () => `    ${submitHeadTags}\n  </head>`);
      } else if ((route.url === "/docs" || route.url.startsWith("/docs/")) && docsHeadTags) {
        html = html.replace("</head>", () => `    ${docsHeadTags}\n  </head>`);
      }
      html = html.replace("</head>", () => `    ${APP_SPECULATION_RULES}\n  </head>`);

      await Bun.write(join(DIST_DIR, route.outFile), html);
    }
    await Promise.resolve();
  } finally {
    console.error = origConsoleError;
    process.off("unhandledRejection", onUnhandledRejection);
  }

  if (ssrErrors.length > 0) {
    throw new Error(`Prerender captured ${ssrErrors.length} SSR error(s):\n  - ${ssrErrors.join("\n  - ")}`);
  }

  await Bun.write(join(DIST_DIR, "llms.txt"), buildLlmsTxt());
  await Bun.write(join(DIST_DIR, "sitemap.xml"), buildSitemap());
  const injectedDocs = await injectDocsTopNav(join(DIST_DIR, "docs"), renderTopNav);
  // Redirect legacy /docs/changelog/ to standalone /changelog/, preserving any #anchor.
  await Bun.write(
    join(DIST_DIR, "docs", "changelog", "index.html"),
    `<!doctype html><title>Moved</title><link rel="canonical" href="${ORIGIN}/changelog/"><meta http-equiv="refresh" content="0;url=/changelog/"><script>location.replace("/changelog/"+(location.hash||""))</script><a href="/changelog/">Changelog moved to /changelog/.</a>\n`
  );

  for (const [alias, slug] of Object.entries(DOC_ALIASES)) {
    const to = `/docs/${slug}/`;
    await Bun.write(
      join(DIST_DIR, "docs", alias, "index.html"),
      `<!doctype html><title>Moved</title><link rel="canonical" href="${ORIGIN}${to}"><meta http-equiv="refresh" content="0;url=${to}"><a href="${to}">This guide moved.</a>\n`
    );
  }

  await rm(SSR_DIR, { recursive: true, force: true });

  const [mediaStats, apiStats] = await Promise.all([verifyMediaIntegrity(), verifyApiDataIntegrity()]);

  let totalBytes = 0;
  let fileCount = 0;
  const oversized: string[] = [];
  const glob = new Bun.Glob("**/*");
  for await (const rel of glob.scan({ cwd: DIST_DIR })) {
    const f = Bun.file(join(DIST_DIR, rel));
    const size = f.size;
    totalBytes += size;
    fileCount++;
    if (size >= MAX_CF_ASSET_BYTES) {
      oversized.push(`${rel} (${(size / 1024 / 1024).toFixed(2)} MiB)`);
    }
  }

  if (oversized.length > 0) {
    throw new Error(`Cloudflare Workers Assets 25 MiB limit exceeded: ${oversized.join(", ")}`);
  }

  console.log(`[prerender] rendered ${ROUTES.length} routes + injected TopNav into ${injectedDocs} docs pages + llms.txt (${WORKSPACE_PACKAGE_COUNT} pkgs) + sitemap.xml.`);
  console.log(
    `[prerender] api data check passed: ${apiStats.pkgJsonCount} package chunks + search-index.json (${(apiStats.searchIndexBytes / 1024).toFixed(1)} KiB).`
  );
  console.log(`[prerender] media check passed: ${mediaStats.checkedRefs} referenced assets verified, 0 forbidden legacy files.`);
  console.log(`[prerender] dist/: ${fileCount} files, ${(totalBytes / 1024 / 1024).toFixed(2)} MiB total. All files < 25 MiB.`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
