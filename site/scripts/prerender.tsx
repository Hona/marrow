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
import { DOC_ALIASES, DOC_BY_SLUG, DOC_PAGES } from "../src/data/docsData";
import { HERO_SLIDES, SITE_COUNTS } from "../src/data/siteData";
import { API_MANIFEST, API_METADATA, WORKSPACE_PACKAGE_COUNT } from "../src/generated/apiManifest";
import { RECEIPT_SUMMARY } from "../src/generated/receipts";

const SITE_DIR = resolve(import.meta.dir, "..");
const SRC_DIR = join(SITE_DIR, "src");
const DIST_DIR = join(SITE_DIR, "dist");
const SSR_DIR = join(SITE_DIR, "dist-ssr");
const ORIGIN = "https://marrowmc.com";
const DEFAULT_OG_IMAGE = "/media/standalone-sunset-comp.webp";
const LCP_HERO_IMAGE = HERO_SLIDES[0]?.src ?? DEFAULT_OG_IMAGE;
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
  "abi-gen",
  "build-host",
  "build",
  "fuse",
  "inspect",
  "mvmap",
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
  "tree",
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
  canonicalPath?: string;
  noSitemap?: boolean;
}

const ROUTES: RouteSpec[] = [
  {
    url: "/",
    outFile: "index.html",
    title: "Marrow",
    description:
      "Standalone native mod loader for unmodified vanilla Minecraft 26.1.2 and 1.21.1 (1.7.10 standalone Java 8 host live). Built in Blood with capability-based mods.",
    ogImage: DEFAULT_OG_IMAGE,
  },
  {
    url: "/docs",
    outFile: "docs/index.html",
    title: "Docs | Marrow",
    description: "Build, test, and run Minecraft mods written in Blood.",
    ogImage: DEFAULT_OG_IMAGE,
  },
  ...DOC_PAGES.map((doc) => ({
    url: `/docs/${doc.slug}`,
    outFile: `docs/${doc.slug}/index.html`,
    title: `${doc.title} | Marrow Docs`,
    description: doc.summary,
    ogImage: DEFAULT_OG_IMAGE,
  })),
  ...Object.entries(DOC_ALIASES).map(([alias, target]) => {
    const doc = DOC_BY_SLUG[target] ?? DOC_PAGES[0];
    return {
      url: `/docs/${target}`,
      outFile: `docs/${alias}/index.html`,
      title: `${doc.title} | Marrow Docs`,
      description: doc.summary,
      ogImage: DEFAULT_OG_IMAGE,
      canonicalPath: `/docs/${target}`,
      noSitemap: true,
    };
  }),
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

> Standalone native mod loader for unmodified vanilla Minecraft 26.1.2 and 1.21.1 (1.7.10 standalone Java 8 host live). No Forge, Fabric, NeoForge, ASM, or Mixin required. Mods are written in Blood with deny-by-default capabilities, packed into BLAKE3-256 verified \`.clot\` images (integrity hash, not an asymmetric signature), and quarantined automatically after 3 traps in 60 seconds.

## Public SDK v2 (\`packages/sdk\`, package \`marrow\`)
11-service capability-split mod SDK v2 plus the \`marrow.SimHostV2\` test layer (legacy wrappers \`Host\`, \`Ui\`, \`Gpu\`, \`World\`, \`Data\` and \`marrow.SimHost\` remain while mods migrate):
1. \`marrow.Core\`: timing, Minecraft version, host capabilities, logging, mod metadata, and deterministic RNG seed queries.
2. \`marrow.Input\`: keyboard, pointer, buttons, scroll, typed characters, and active modifier keys.
3. \`marrow.Assets\`: read-only pack assets, localization lookup, and asset existence probes.
4. \`marrow.Net\`: framed channel messaging across server, player, and chunk-tracking scopes.
5. \`marrow.Admin\`: privileged host commands, weather, world time, and server broadcasts.
6. \`marrow.UiV2\`: immediate-mode kit primitives, clipping, layers, tooltips, and composition for Minecraft-native, integer-snapped UIs emitting a semantic UI tree.
7. \`marrow.GpuV2\`: meshes, skeletal bones, particles, camera overrides, FOV, textures, lines, and volumetric beams.
8. \`marrow.WorldRead\`: read-only dimension-aware blocks, chunk load state, raycasts, lighting, biomes, redstone, entities, players, and inventory slot reads.
9. \`marrow.WorldWrite\`: mutating blocks, fills, entities, damage, audio, player inventory, storage transfers, dirty chunk sections, and screens.
10. \`marrow.Save\`: per-world opaque blob persistence, dirty flags, and string config key/value storage.
11. \`marrow.DataV2\`: tag checks, recipe counts, definition IDs, and canonical hashes.
12. \`marrow.SimHostV2\`: deterministic in-memory test layer providing all 11 SDK v2 services without a JVM.

## Platform & Bundled Modules
- **Minecraft 1.21.1 and 26.1.2:** attach directly to unmodified vanilla via the unified multi-release host (\`host-core\`, \`marrow-agent-core.jar\` with Java 25 FFM overlay and \`marrow-bridge-core.jar\`; ${SITE_COUNTS.hostCoreSuites}/${SITE_COUNTS.hostCoreSuites} registered host-core suites, 0 unregistered, 0 warnings, including \`NativeShaderBridgeTest\` 315 checks, \`VesselLightSimTest\`, \`VesselServerAccelTest\`, and \`CrossLangWireTest\` ${SITE_COUNTS.crossLangWireChecks}/${SITE_COUNTS.crossLangWireChecks}; ${SITE_COUNTS.mvmapEntries.toLocaleString("en-US")} MVMAP entries (412,510 B) and ${SITE_COUNTS.mcptTargets} MCPT1 AOT targets: 25 client / 11 server on 1.21.1 and 26.1.2, 0 on 1.7.10).
- **Minecraft 1.7.10:** attaches via the unified multi-release host (\`host-core\`, \`marrow-agent-core.jar\` Java 8 base and \`marrow-bridge-core.jar\`; zero Forge or ASM). All 3 unmodified vanilla versions (\`1.7.10\`, \`1.21.1\`, \`26.1.2\`) enter a real world live with all 17 mods and 0 traps (0 tag/model load errors on \`1.21.1\`/\`26.1.2\`; \`1.7.10\` down from 666 to 0 missing-texture FileNotFoundException entries on v5; \`a1d67353\` resolved all 34/34 newly added Ender IO 1.7.10 block fallback textures (\`painted_*\`, \`silent_*_pressure_plate\`, \`resetting_lever_*\`) data-driven in VirtualPackV2 and filtered the 5 missing \`.ogg\` \`sounds.json\` entries, verified 34/34 ok against \`all17-v6-1.7.10.clot\`; live \`all18-v7\` re-verification is running alongside the \`8fb31cc9\` \`DefaultAttributes\` bootstrap fix; 176/176 JEI page-1 and page-2 icons filled; macOS arm64 live verification and full mod parity remain in progress).
- **CLI (\`cli\`, ${CLI_COMMAND_COUNT} commands):** ${CLI_COMMANDS.map((c) => `\`${c}\``).join(", ")}.
- **Bloodstream:** shader module with ${SITE_COUNTS.gradingPresets} built-in grading presets (\`Off\` plus ${SITE_COUNTS.gradingPresets} procedural parameter presets on a unified post-process pipeline) and instant live switching. The third-party \`.zip\` GLSL shaderpack compiler has 1,200/1,200 pass pairs (2,400/2,400 stages) verified by glslangValidator across 5 packs and 3 dimensions at GLSL 330/410 Core; 22/22 geometry stages compile behind opt-in bloodstream.gbuffers_enabled. In v10 live runs (\`4109d78\`, unmodified vanilla 1.21.1), 4/4 exited 0 with 0 GL/GLSL errors and 0 traps: MakeUp-UltraFast upper sky dome (26.37% -> 5.68% black), BSL frame-1 \`smooth_eye_sky\` (toggle MAE 30.50 -> 4.06, +2f vs +81f 0.93), and Bliss cold-start (6.84% -> 0.16%, fused vs solo 11.97 -> 3.934) are fixed; MakeUp -> Bliss whiteout, Complementary Reimagined flat gray terrain and v10 water-surface regression, MakeUp vertical dark faces, and BSL lower-horizon band remain active for v11 (pre-water deferred + \`depthtex1\` copy \`057bfc8\`/\`6a56c03\`, shadow-space \`Matrix4f\` reuse \`0ffc181\`, and \`oldLighting\` flags \`1f9aa007\`/\`cfc5057a\` have since landed).
- **Vessel:** 10-module performance suite (\`ferrite\`, \`dynamicfps\`, \`badopt\`, \`entitycull\`, \`hudcache\`, \`perf_terrain\`, \`perf_batch\`, \`perf_startup\`, \`perf_sim\`, \`c2me\`) backed by ${SITE_COUNTS.mcptTargets} MCPT1 AOT targets (7,670 B; 25 client / 11 server on 1.21.1 and 26.1.2, 0 on 1.7.10); live JVM/GL hookup and matched 3-trial idle \`bench-ab\` runs are in progress (pending receipts; ${vessel.measuredArmCount}/${vessel.armCount} cells measured).
- **Mod ports:** unofficial clean-room Blood ports of \`LaserIO\`, \`JEI\`, \`Refined Storage\`, \`Ender IO\`, and \`Mekanism\` in active development toward parity. They and \`Vessel\` live in their own repositories under https://github.com/MarrowMC, and no mod is linked into the runtime. 3D isometric item icon baking is in progress.

## Guides (${DOC_PAGES.length} guides across ${docGroups.length} groups: ${docGroups.join(", ")})
Guides use canonical seed \`0x6D6172726F77\` (\`120265299357559\`, ASCII "marrow").
${docsList}

## Workspace Packages (${pkgHeading})
Strict dependency DAG (Tier 0..7): ${SITE_COUNTS.workspacePackages} packages, ${SITE_COUNTS.workspaceEdges} dependency edges, 0 cycles, 0 upward deps.
${pkgList}

## Verified Measurements
Derived directly from \`tests/bench/receipts/*.json\`. Unmeasured fields remain \`pending\`.
- Native CLI (\`marrow.exe\`, Windows x64, \`--opt=2\`): ${fmtMiB(artifacts?.marrowExeBytes)} (${artifacts?.marrowExeBytes?.toLocaleString("en-US") ?? "pending"} B).
- Windows runtime core (\`marrow.dll\` ${fmtMiB(artifacts?.marrowDllBytes)} + \`marrow-bridge-core.jar\` ${fmtKiB(artifacts?.marrowBridgeJarBytes)} + \`marrow-agent-core.jar\` ${fmtMiB(artifacts?.marrowAgentJarBytes)}): ${fmtMiB(artifacts?.runtimeCoreWinBytes)} (${typeof artifacts?.runtimeCoreWinBytes === "number" ? `${artifacts.runtimeCoreWinBytes.toLocaleString("en-US")} B` : "pending"}) vs Fabric + API ${fmtMiB(loaders?.fabricPlusApiBytes)} (${fmtNum(comparisons?.fabricLoaderPlusApiOverMarrowCore, 2, "x")} smaller) vs NeoForge ${fmtMiB(loaders?.neoforgeBytes)} (${fmtNum(comparisons?.neoforgeLoaderOverMarrowCore, 2, "x")} smaller). macOS \`libmarrow.dylib\`: ${typeof artifacts?.libmarrowDylibBytes === "number" ? `${fmtMiB(artifacts.libmarrowDylibBytes)} (${artifacts.libmarrowDylibBytes.toLocaleString("en-US")} B)` : (artifacts?.libmarrowDylibStatus ?? "pending_build")}; fused \`pack.clot\`: ${artifacts?.packClotStatus ?? "pending_build"}.
- Offline 200-mod manifest fuse (\`marrow bench --mods 200\`): ${fmtNum(m200?.fuseColdMs, 3, " ms")} to ${fmtKiB(m200?.clotBytes)} \`.clot\` (packs manifests and assets only; does not compile Blood code or launch a JVM). Warm \`.clot\` \`mmap\` + header check: ${fmtNum(m200?.warmBootUs, 1, " us")} (+ ${fmtNum(m200?.clotVerifyBlake3Us, 1, " us")} BLAKE3-256 verify); asset lookup: ${fmtNum(m200?.assetLookupNs, 2, " ns/op")}.
- 10,000-node SoA factory tick (${siphon?.edgeCount?.toLocaleString("en-US") ?? "pending"} edges, ${siphon?.bytesAllocated ?? "pending"} B alloc): ${fmtNum(siphon?.avgUs, 2, " us/tick")} vs OpenJDK 25 \`HashMap<Long, BlockEntity>\` ${fmtNum(java10k?.avgUs, 2, " us/tick")} (${speedupHash} faster) and cached direct-ref OOP ${fmtNum(java10k?.directRefAvgUs, 2, " us/tick")} (${speedupDirect} faster), bit-exact checksum ${siphon?.checksum ?? "pending"}.
- End-to-end live reload (\`marrow dev\`): pending (no receipt records an end-to-end save-to-reload measurement; the incremental \`--dev\` DLL compile-only baseline is ${fmtNum(toolchain?.dllBuildIncrementalDevMs, 0, " ms")}, excluding file watching, shadow copy, and HTTP dispatch).
- Standalone Minecraft FPS and \`Vessel\` A/B parity: ${vessel.status} (prior NeoForge + Sodium + Iris shader FPS receipts are excluded from standalone Marrow claims).
- PrismLauncher startup reference logs (full JVM + OpenGL + modpack cold launch to title screen; not comparable to offline \`.clot\` fuse): 15.2 s (5 JARs, NeoForge 1.21.1) to 45.8 s (329 JARs, ATM10SKY 1.21.1) and 96.1 s (271 JARs, E2E 1.12.2).

## Routes
- ${ORIGIN}/
- ${ORIGIN}/docs/
- ${ORIGIN}/api/
- ${ORIGIN}/playground/
- ${ORIGIN}/llms.txt
`;
}

function buildSitemap(): string {
  const urls = ROUTES.filter((r) => r.url !== "/404" && !r.noSitemap)
    .map((r) => `  <url><loc>${ORIGIN}${withTrailingSlash(r.canonicalPath ?? r.url)}</loc></url>`)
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

async function findApiRouteHeadTags(template: string): Promise<string> {
  const assetsDir = join(DIST_DIR, "assets");
  if (!(await dirExists(assetsDir))) return "";
  const files = await readdir(assetsDir);
  const tags: string[] = [];
  for (const f of files.sort()) {
    const href = `/assets/${escapeAttr(f)}`;
    if (template.includes(href)) continue;
    if (/^ApiPage-[^/]+\.css$/.test(f)) {
      tags.push(`<link rel="stylesheet" crossorigin href="${href}" />`);
    } else if (/^(ApiPage|apiLoader|data-api-manifest)-[^/]+\.js$/.test(f)) {
      tags.push(`<link rel="modulepreload" crossorigin href="${href}" />`);
    }
  }
  return tags.join("\n    ");
}

async function main() {
  const template = await Bun.file(join(DIST_DIR, "index.html")).text();
  if (!template.includes(ROOT_PLACEHOLDER)) {
    throw new Error(`Prerender template is missing ${ROOT_PLACEHOLDER}.`);
  }
  const ssrEntry = await import(join(SSR_DIR, "entry-server.js"));
  const render: (url: string) => string = ssrEntry.render;
  const apiHeadTags = await findApiRouteHeadTags(template);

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
      if (route.url === "/") {
        // Strip below-the-fold eager image preloads hoisted by React 19; only the LCP hero frame is preloaded in <head>.
        appHtml = appHtml.replace(IMAGE_PRELOAD_LINK_RE, "");
      }
      const canonical =
        route.url === "/404"
          ? ORIGIN + "/"
          : ORIGIN + withTrailingSlash(route.canonicalPath ?? route.url);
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

      if (route.url === "/" && !hasImagePreload(template, LCP_HERO_IMAGE)) {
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
        if (apiHeadTags) {
          html = html.replace("</head>", () => `    ${apiHeadTags}\n  </head>`);
        }
      }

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

  console.log(`[prerender] rendered ${ROUTES.length} routes + llms.txt (${WORKSPACE_PACKAGE_COUNT} pkgs) + sitemap.xml.`);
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
