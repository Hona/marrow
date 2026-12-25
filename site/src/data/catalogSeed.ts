export const MOD_CATEGORIES = [
  "tech",
  "visuals",
  "utility",
  "social",
  "world",
  "gameplay",
  "decoration",
  "library",
] as const;

export type ModCategory = (typeof MOD_CATEGORIES)[number];

/** Matches MAX_CATEGORIES in MarrowMC/registry scripts/validate.ts. */
export const MAX_MOD_CATEGORIES = 4;

export const MOD_CATEGORY_LABELS: Record<ModCategory, string> = {
  tech: "Tech",
  visuals: "Visuals",
  utility: "Utility",
  social: "Social",
  world: "World",
  gameplay: "Gameplay",
  decoration: "Decoration",
  library: "Library",
};

export function isModCategory(value: unknown): value is ModCategory {
  return typeof value === "string" && Object.hasOwn(MOD_CATEGORY_LABELS, value);
}

/**
 * Normalizes a mod's category list with the primary category first,
 * deduplicated and restricted to known MOD_CATEGORIES.
 */
export function normalizeModCategories(primary: unknown, extra?: unknown): ModCategory[] {
  const first: ModCategory = isModCategory(primary) ? primary : "utility";
  const out: ModCategory[] = [first];
  if (Array.isArray(extra)) {
    for (const item of extra) {
      if (isModCategory(item) && !out.includes(item)) {
        out.push(item);
      }
    }
  }
  return out;
}

function compareVersionPartsDesc(a: string, b: string): number {
  const pa = a.split(/[.-]/);
  const pb = b.split(/[.-]/);
  const len = Math.max(pa.length, pb.length);
  for (let i = 0; i < len; i++) {
    const sa = pa[i] ?? "0";
    const sb = pb[i] ?? "0";
    const na = /^\d+$/.test(sa) ? Number(sa) : NaN;
    const nb = /^\d+$/.test(sb) ? Number(sb) : NaN;
    if (!Number.isNaN(na) && !Number.isNaN(nb)) {
      if (na !== nb) return nb - na;
    } else if (sa !== sb) {
      return sa < sb ? 1 : -1;
    }
  }
  return pb.length - pa.length;
}

/** Sorts Minecraft version strings newest-first (releases before prereleases). */
export function compareMcVersionsDesc(a: string, b: string): number {
  if (a === b) return 0;
  const dashA = a.indexOf("-");
  const dashB = b.indexOf("-");
  const coreA = dashA >= 0 ? a.slice(0, dashA) : a;
  const coreB = dashB >= 0 ? b.slice(0, dashB) : b;
  const coreCmp = compareVersionPartsDesc(coreA, coreB);
  if (coreCmp !== 0) return coreCmp;
  const preA = dashA >= 0 ? a.slice(dashA + 1) : "";
  const preB = dashB >= 0 ? b.slice(dashB + 1) : "";
  if (!preA && preB) return -1;
  if (preA && !preB) return 1;
  const preCmp = compareVersionPartsDesc(preA, preB);
  if (preCmp !== 0) return preCmp;
  return a < b ? 1 : -1;
}

/**
 * Derives a deduplicated, newest-first list of Minecraft versions from
 * non-yanked release entries, falling back to fallbackMc when none exist.
 */
export function deriveModMcVersions(
  versions: readonly unknown[] | undefined,
  fallbackMc?: unknown
): string[] {
  const seen = new Set<string>();
  if (Array.isArray(versions)) {
    for (const entry of versions) {
      if (!entry || typeof entry !== "object") continue;
      const v = entry as { yanked?: unknown; mc?: unknown };
      if (v.yanked) continue;
      if (typeof v.mc === "string") {
        const trimmed = v.mc.trim();
        if (trimmed) seen.add(trimmed);
      }
    }
  }
  if (seen.size === 0 && typeof fallbackMc === "string" && fallbackMc.trim()) {
    return [fallbackMc.trim()];
  }
  return [...seen].sort(compareMcVersionsDesc);
}

/**
 * Resolves a mod's supported Minecraft versions from an explicit mc_versions
 * feed array, falling back to non-yanked versions[].mc and then fallbackMc.
 */
export function resolveModMcVersions(
  explicit: unknown,
  versions: readonly unknown[] | undefined,
  fallbackMc?: unknown
): string[] {
  if (Array.isArray(explicit)) {
    const seen = new Set<string>();
    for (const item of explicit) {
      if (typeof item === "string") {
        const trimmed = item.trim();
        if (trimmed) seen.add(trimmed);
      }
    }
    if (seen.size > 0) return [...seen].sort(compareMcVersionsDesc);
  }
  return deriveModMcVersions(versions, fallbackMc);
}

export type RegistryModSide = "both" | "client" | "server";
export type ModSide = "Client & server" | "Client only" | "Server only";

export const MOD_SIDE_LABELS: Record<RegistryModSide, ModSide> = {
  both: "Client & server",
  client: "Client only",
  server: "Server only",
};

export interface CatalogMedia {
  src: string;
  alt: string;
  caption?: string;
  videoWebm?: string;
  videoMp4?: string;
  /** Optional tight crop focus for compact grid cards. */
  focus?: string;
  /** Optional subtle zoom for compact grid cards (1.0 - 1.45). */
  zoom?: number;
}

export interface CatalogVersion {
  version: string;
  mc: string;
  released: string;
  notes: string;
  sourceUrl: string;
  /** Declared Marrow capability names when published in the registry. */
  caps?: readonly string[];
  /** Optional SDK schema hash for ready-built `.clot` layers attached to this version. */
  sdkSchemaHash?: string;
  /** Split into independent downloadable parts so unchanged art is never re-downloaded. */
  parts: readonly { label: string; kind: "code" | "assets" | "clot"; note: string }[];
}

export interface CatalogMod {
  id: string;
  name: string;
  summary: string;
  category: ModCategory;
  categoryLabel: string;
  /** All category tags for this mod, with the primary category first. */
  categories: readonly ModCategory[];
  /** Display labels matching categories in order. */
  categoryLabels: readonly string[];
  author: string;
  official: boolean;
  /** Present for unofficial ports of permissive upstream mods. */
  upstream?: {
    name: string;
    repo: string;
    url: string;
    license: string;
  };
  license: string;
  side: ModSide;
  version: string;
  mc: string;
  /** Distinct supported Minecraft versions across non-yanked releases, newest-first. */
  mcVersions: readonly string[];
  repoUrl: string;
  /** Declared Marrow capability names from the latest non-yanked version, when present. */
  caps?: readonly string[];
  /** Plain-English permissions shown to players instead of raw capability flags. */
  permissions: readonly string[];
  /** True only if the mod asks for filesystem, raw network, or OS process access. */
  needsPcAccess: boolean;
  /** Hero/card media; null when a library has no in-game screenshot yet. */
  cover: CatalogMedia | null;
  gallery: readonly CatalogMedia[];
  overview: readonly string[];
  highlights: readonly string[];
  versions: readonly CatalogVersion[];
}

export interface CatalogPack {
  id: string;
  name: string;
  summary: string;
  author: string;
  official: boolean;
  version: string;
  mc: string;
  banner: CatalogMedia;
  modIds: readonly string[];
  recommendedShader?: string;
  overview: readonly string[];
}

export const CATALOG_MC_VERSION = "26.4.1";

const THUMB_FILES = new Set([
  "bench-marrow-mdi.webp",
  "bench-vanilla.webp",
  "standalone-sunset-comp.webp",
  "standalone-sunset-vanilla.webp",
  "standalone-sunset-solas.webp",
  "standalone-sunset-unbound.webp",
  "standalone-sunset-bsl.webp",
  "standalone-drawer.webp",
  "bloodstream-drawer-loop-poster.webp",
  "standalone-laserio-beams.webp",
  "standalone-laserio-gui.webp",
  "laserio-beams-loop-poster.webp",
  "mod-mekanism-windgen.webp",
  "mod-mekanism-heatgen.webp",
  "mod-enderio-conduit.webp",
  "mod-enderio-smelter.webp",
  "mod-rs2-blocks.webp",
  "mod-rs2-grid.webp",
  "mod-jei-overlay.webp",
  "factory-cross-mod-poster.webp",
  "workshop-dolly-poster.webp",
  "standalone-showcase-light.webp",
  "standalone-showcase-dark.webp",
  "bs-v2-van-s1-day.webp",
  "bs-v2-van-s2-night.webp",
  "bs-v2-van-s5-night.webp",
  "bs-v2-van-s5-dusk.webp",
  "bs-v2-solstice.webp",
  "bs-v2-s5-solstice-dusk.webp",
  "bs-v2-aetherblock.webp",
  "bs-v2-sunlit-meadow.webp",
  "bs-v2-neon-rain.webp",
  "bs-v2-sumi-e.webp",
  "bs-v2-borealis.webp",
  "bs-v2-cathode-98.webp",
  "bs-v2-ashen-hollow.webp",
  "bs-v2-halcyon-35.webp",
  "bs-v2-diorama.webp",
  "bs-v2-comic-pop.webp",
  "bs-v2-prism.webp",
  "bs-v2-mirage.webp",
  "bs-v2-flashline.webp",
  "bs-v2-drawer-packs.webp",
  "bs-v2-drawer-perf.webp",
  "bs-v2-drawer-photo.webp",
  "bs-v2-drawer-zip.webp",
  "bs-v2-s5-glass-day.webp",
  "bs-264-compr-iris.webp",
  "bs-264-compr-marrow.webp",
  "bs-264-compu-iris.webp",
  "bs-264-compu-marrow.webp",
  "bs-264-bsl-iris.webp",
  "bs-264-bsl-marrow.webp",
  "bs-264-makeup-iris.webp",
  "bs-264-makeup-marrow.webp",
  "bs-m4-compr-iris.webp",
  "bs-m4-compr-marrow.webp",
  "bs-m4-compu-iris.webp",
  "bs-m4-compu-marrow.webp",
  "bs-m4-bsl-iris.webp",
  "bs-m4-bsl-marrow.webp",
  "bs-m4-makeup-iris.webp",
  "bs-m4-makeup-marrow.webp",
  "bs-m4-solstice.webp",
]);

/** Responsive sizes attribute for .detail-stage hero media (1032px desktop, 348px at 412px mobile). */
export const DETAIL_MEDIA_SIZES = "(min-width: 1120px) 1032px, calc(100vw - 64px)";

function hasMediaThumb(name: string): boolean {
  return name.startsWith("registry/") || THUMB_FILES.has(name);
}

/** Returns the 640x360 WebP thumbnail path when one exists, else the original src. */
export function mediaThumb(src: string): string {
  if (!src.startsWith("/media/")) return src;
  const name = src.slice("/media/".length);
  return hasMediaThumb(name) ? `/media/thumbs/${name}` : src;
}

/** Returns the 240x135 WebP micro-thumbnail path for gallery strips and compact rows. */
export function mediaMiniThumb(src: string): string {
  if (!src.startsWith("/media/")) return src;
  const name = src.slice("/media/".length);
  return hasMediaThumb(name) ? `/media/thumbs-sm/${name}` : src;
}

/** Returns a responsive 640w/1280w srcSet when a thumbnail exists, else undefined. */
export function mediaSrcSet(src: string): string | undefined {
  const thumb = mediaThumb(src);
  return thumb !== src ? `${thumb} 640w, ${src} 1280w` : undefined;
}
export const REGISTRY_REPO_URL = "https://github.com/MarrowMC/registry";

export const SEED_MODS: readonly CatalogMod[] = [
  {
    id: "bloodstream",
    name: "Bloodstream",
    summary: "Native HDR shader engine with 14 Signature Shaders, 30 classic presets, and a live B drawer.",
    category: "visuals",
    categoryLabel: "Visuals",
    categories: ["visuals"],
    categoryLabels: ["Visuals"],
    author: "MarrowMC",
    official: true,
    license: "MIT",
    side: "Client only",
    version: "0.0.3",
    mc: CATALOG_MC_VERSION,
    mcVersions: [CATALOG_MC_VERSION],
    repoUrl: "https://github.com/MarrowMC/bloodstream",
    permissions: ["Graphics & effects", "Keyboard & mouse input", "On-screen UI", "Save mod data"],
    needsPcAccess: false,
    cover: {
      src: "/media/bs-v2-solstice.webp",
      alt: "Solstice Signature Shader over a Minecraft 26.4.1 river valley on Bloodstream",
      caption: "Solstice running on standalone Minecraft 26.4.1 (Vulkan).",
      focus: "50% 50%",
    },
    gallery: [
      {
        src: "/media/bs-v2-solstice.webp",
        alt: "Solstice Signature Shader over a Minecraft 26.4.1 river valley in daylight",
        caption: "Solstice: photoreal HDR flagship on Minecraft 26.4.1 (Vulkan).",
      },
      {
        src: "/media/bs-v2-neon-rain.webp",
        alt: "Neon Rain Signature Shader with wet reflections and colored lighting at night on Minecraft 26.4.1",
        caption: "Neon Rain: colored voxel lighting and wet stone reflections at night.",
      },
      {
        src: "/media/bs-v2-sumi-e.webp",
        alt: "Sumi-e Signature Shader with ink outlines and woodblock waves on Minecraft 26.4.1",
        caption: "Sumi-e: ink outlines, paper grain, and woodblock water.",
      },
      {
        src: "/media/bs-v2-borealis.webp",
        alt: "Borealis Signature Shader with arctic aurora over a snowy forest at night on Minecraft 26.4.1",
        caption: "Borealis: arctic aurora curtains over a snowy taiga at night.",
      },
      {
        src: "/media/bs-v2-s5-solstice-dusk.webp",
        alt: "Solstice Signature Shader lighting a stained glass and lantern showcase courtyard at dusk on Minecraft 26.4.1",
        caption: "Solstice at dusk with stained glass, lanterns, and glowing ores.",
      },
      {
        src: "/media/bs-v2-drawer-zip.webp",
        alt: "Bloodstream in-game B drawer showing 14 Signature Shaders, the Zip filter, and 7 external .zip shaderpacks with Complementary Unbound r5.10.1 active on Minecraft 26.4.1",
        caption: "Live B drawer with Signature Shaders, the Zip filter, and Complementary Unbound r5.10.1 active.",
      },
      {
        src: "/media/bs-v2-drawer-packs.webp",
        alt: "Bloodstream in-game B drawer open on the Packs tab showing 14 Signature Shaders and 30 classic presets",
        caption: "Press B for the live drawer: Packs, Tune, FX, Photo, and Perf tabs.",
      },
      {
        src: "/media/bs-v2-drawer-perf.webp",
        alt: "Bloodstream in-game B drawer open on the Perf tab showing live per-pass GPU timings",
        caption: "Perf tab with live per-pass GPU timestamp timings sampled at 20 Hz.",
      },
      {
        src: "/media/bs-v2-drawer-photo.webp",
        alt: "Bloodstream in-game B drawer open on the Photo tab for Photo Mode controls",
        caption: "Built-in Photo Mode tab for framing and capturing screenshots.",
      },
    ],
    overview: [
      "Bloodstream v2 is a native 11-pass HDR shader engine built directly on Minecraft 26.4.1 Renderpearl for Vulkan and Metal 3 MSL 3.0, with no separate shader loader or restart when you switch shaders.",
      "It starts off by default. Press B in game to open the 5-tab drawer, swap across 14 original Signature Shaders, 30 classic presets, installable community Looks, and external .zip shaderpacks via the Zip filter, or press V for split-screen and \\ to peek at vanilla.",
    ],
    highlights: [
      "14 Signature Shaders and 30 classic presets with instant switching",
      "Live BSZP v1 .zip shaderpack runner on 26.4.1 Vulkan and Metal 3 (fails closed to vanilla on unsupported packs)",
      "11-pass native HDR Renderpearl engine on Vulkan and Metal 3 MSL 3.0",
      "5 quality profiles and a live B drawer with 5 tabs (Packs, Tune, FX, Photo, Perf)",
      "Built-in Photo Mode, V split-screen, and \\ vanilla peek",
      "20 Hz GPU profiler with per-pass timings; client only on any server",
    ],
    versions: [
      {
        version: "0.0.3",
        mc: CATALOG_MC_VERSION,
        released: "2026-12-25",
        notes: "Drops the unused WorldRead capability so the 26.4.1 host does not enable chunk-section ingestion or per-tick world-mirror drains on Bloodstream's behalf (matches vessel 0.0.2). Pairs with Marrow v0.3.6+.",
        sourceUrl: "https://github.com/MarrowMC/bloodstream",
        parts: [{ label: "Mod code", kind: "code", note: "Updated on bugfixes" }],
      },
      {
        version: "0.0.2",
        mc: CATALOG_MC_VERSION,
        released: "2026-12-25",
        notes: "Interactive 5-tab SDK v3 B drawer (Packs, Tune, FX, Photo, Perf), 14 Signature Shaders, 30 classic presets, Looks, and .zip packs, live split-screen and peek, Photo Mode, and 20 Hz GPU profiler. Adds Save capability for bloodstream.* config sync; pairs with Marrow v0.3.6+.",
        sourceUrl: "https://github.com/MarrowMC/bloodstream",
        parts: [
          { label: "Mod code", kind: "code", note: "Updated on bugfixes" },
        ],
      },
      {
        version: "0.0.1",
        mc: CATALOG_MC_VERSION,
        released: "2026-12-24",
        notes: "Initial preview release with 30 built-in presets and live B drawer.",
        sourceUrl: "https://github.com/MarrowMC/bloodstream",
        parts: [
          { label: "Mod code", kind: "code", note: "Updated on bugfixes" },
          { label: "Presets & LUTs", kind: "assets", note: "Reused when unchanged" },
        ],
      },
    ],
  },
  {
    id: "laserio",
    name: "LaserIO",
    summary: "Route items, fluids, energy, and redstone through compact laser nodes.",
    category: "tech",
    categoryLabel: "Tech",
    categories: ["tech"],
    categoryLabels: ["Tech"],
    author: "MarrowMC",
    official: true,
    upstream: {
      name: "LaserIO",
      repo: "Direwolf20-MC/LaserIO",
      url: "https://github.com/Direwolf20-MC/LaserIO",
      license: "MIT",
    },
    license: "MIT",
    side: "Client & server",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    mcVersions: [CATALOG_MC_VERSION],
    repoUrl: "https://github.com/MarrowMC/laserio",
    permissions: ["Machines & blocks", "Read & edit world", "Graphics & beams", "On-screen UI", "Multiplayer sync"],
    needsPcAccess: false,
    cover: {
      src: "/media/standalone-laserio-beams.webp",
      alt: "LaserIO nodes connected by glowing laser beams between machines",
      caption: "Laser nodes moving items and power across a compact setup.",
      videoWebm: "/media/laserio-beams-loop.webm",
      videoMp4: "/media/laserio-beams-loop.mp4",
      focus: "50% 52%",
      zoom: 1.25,
    },
    gallery: [
      {
        src: "/media/laserio-beams-loop-poster.webp",
        alt: "Animated LaserIO beams linking blocks",
        caption: "Live laser beam routing between connected nodes.",
        videoWebm: "/media/laserio-beams-loop.webm",
        videoMp4: "/media/laserio-beams-loop.mp4",
      },
      {
        src: "/media/standalone-laserio-beams.webp",
        alt: "LaserIO nodes and beams in world",
        caption: "Multi-channel node network.",
      },
      {
        src: "/media/standalone-laserio-gui.webp",
        alt: "LaserIO card configuration screen",
        caption: "Card and channel configuration screen.",
      },
    ],
    overview: [
      "An unofficial Marrow port of Direwolf20's LaserIO, written from scratch in Blood. Connect machines across a room with laser nodes instead of walls of pipes.",
      "Drop item, fluid, energy, or redstone cards into any face of a node, pick a colored channel, and add filters or overclockers to control speed.",
    ],
    highlights: [
      "Items, fluids, energy, and redstone on one block face",
      "Color-coded channels with insert, extract, and stock modes",
      "Works natively with Mekanism, Ender IO, and Refined Storage",
      "Native Minecraft-style card and filter screens",
    ],
    versions: [
      {
        version: "0.0.1",
        mc: CATALOG_MC_VERSION,
        released: "Dec 2026",
        notes: "Initial preview port with nodes, cards, beams, and 5 screen families.",
        sourceUrl: "https://github.com/MarrowMC/laserio",
        parts: [
          { label: "Mod code", kind: "code", note: "Updated on bugfixes" },
          { label: "Textures & models", kind: "assets", note: "Reused when unchanged" },
        ],
      },
    ],
  },
  {
    id: "mekanism",
    name: "Mekanism",
    summary: "Ore processing, factories, generators, and multiblock reactors.",
    category: "tech",
    categoryLabel: "Tech",
    categories: ["tech"],
    categoryLabels: ["Tech"],
    author: "MarrowMC",
    official: true,
    upstream: {
      name: "Mekanism",
      repo: "mekanism/Mekanism",
      url: "https://github.com/mekanism/Mekanism",
      license: "MIT",
    },
    license: "MIT",
    side: "Client & server",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    mcVersions: [CATALOG_MC_VERSION],
    repoUrl: "https://github.com/MarrowMC/mekanism",
    permissions: ["Machines & blocks", "Read & edit world", "Graphics & models", "On-screen UI", "Multiplayer sync"],
    needsPcAccess: false,
    cover: {
      src: "/media/mod-mekanism-windgen.webp",
      alt: "Mekanism wind generator placed in Minecraft",
      focus: "28% 32%",
      zoom: 1.5,
    },
    gallery: [
      {
        src: "/media/mod-mekanism-heatgen.webp",
        alt: "Mekanism heat generator in world",
        caption: "Early-game heat generator and machine line.",
      },
      {
        src: "/media/mod-mekanism-windgen.webp",
        alt: "Mekanism wind generator",
        caption: "Wind generator for passive power.",
      },
      {
        src: "/media/factory-cross-mod-poster.webp",
        alt: "Mekanism connected alongside other Marrow tech mods",
        caption: "Shared power and item routing with other tech mods.",
      },
    ],
    overview: [
      "An unofficial Marrow port of Mekanism and Mekanism Generators. Scale from a single heat generator up to tiered factories, digital miners, and fusion reactors.",
      "Every machine shares Marrow's unified item, fluid, energy, and chemical ports, so you can mix cables and pipes freely with other mods.",
    ],
    highlights: [
      "Tiered machines and parallel factories",
      "Heat, wind, solar, fission, and fusion power",
      "Chemicals, QIO storage, MekaSuit, and Meka-Tool",
      "Includes Generators in the same package",
    ],
    versions: [
      {
        version: "0.0.1",
        mc: CATALOG_MC_VERSION,
        released: "Dec 2026",
        notes: "Initial preview port covering core machines, chemicals, and generators.",
        sourceUrl: "https://github.com/MarrowMC/mekanism",
        parts: [
          { label: "Mod code", kind: "code", note: "Updated on bugfixes" },
          { label: "Textures, models & sounds", kind: "assets", note: "Reused when unchanged" },
        ],
      },
    ],
  },
  {
    id: "enderio",
    name: "Ender IO",
    summary: "Bundled conduits, alloy smelters, and compact automation machines.",
    category: "tech",
    categoryLabel: "Tech",
    categories: ["tech"],
    categoryLabels: ["Tech"],
    author: "MarrowMC",
    official: true,
    upstream: {
      name: "Ender IO",
      repo: "Team-EnderIO/EnderIO",
      url: "https://github.com/Team-EnderIO/EnderIO",
      license: "CC0-1.0",
    },
    license: "MIT / CC0",
    side: "Client & server",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    mcVersions: [CATALOG_MC_VERSION],
    repoUrl: "https://github.com/MarrowMC/enderio",
    permissions: ["Machines & blocks", "Read & edit world", "Graphics & models", "On-screen UI", "Multiplayer sync"],
    needsPcAccess: false,
    cover: {
      src: "/media/mod-enderio-conduit.webp",
      alt: "Ender IO conduits bundled inside a single block space",
      focus: "35% 30%",
      zoom: 1.52,
    },
    gallery: [
      {
        src: "/media/mod-enderio-conduit.webp",
        alt: "Ender IO conduits running between blocks",
        caption: "Multiple conduit types sharing one block space.",
      },
      {
        src: "/media/mod-enderio-smelter.webp",
        alt: "Ender IO alloy smelter",
        caption: "Alloy smelter running on Marrow.",
      },
    ],
    overview: [
      "An unofficial Marrow port of Ender IO. Run item, fluid, energy, and redstone conduits together inside a single block, then hide them behind painted facades.",
      "Pairs cleanly with alloy smelters, SAG mills, and capacitor upgrades for tidy bases.",
    ],
    highlights: [
      "Multiple conduit types in one block space",
      "Alloy smelters, SAG mills, and powered machines",
      "Capacitor upgrades for speed and efficiency",
      "Painted blocks and facades for clean builds",
    ],
    versions: [
      {
        version: "0.0.1",
        mc: CATALOG_MC_VERSION,
        released: "Dec 2026",
        notes: "Initial preview port of conduits, machines, and painted blocks.",
        sourceUrl: "https://github.com/MarrowMC/enderio",
        parts: [
          { label: "Mod code", kind: "code", note: "Updated on bugfixes" },
          { label: "Textures & models", kind: "assets", note: "Reused when unchanged" },
        ],
      },
    ],
  },
  {
    id: "refinedstorage",
    name: "Refined Storage",
    summary: "One searchable digital network for all your items and fluids.",
    category: "tech",
    categoryLabel: "Tech",
    categories: ["tech"],
    categoryLabels: ["Tech"],
    author: "MarrowMC",
    official: true,
    upstream: {
      name: "Refined Storage 2",
      repo: "refinedmods/refinedstorage2",
      url: "https://github.com/refinedmods/refinedstorage2",
      license: "MIT",
    },
    license: "MIT",
    side: "Client & server",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    mcVersions: [CATALOG_MC_VERSION],
    repoUrl: "https://github.com/MarrowMC/refinedstorage",
    permissions: ["Machines & blocks", "Read & edit world", "On-screen UI", "Multiplayer sync"],
    needsPcAccess: false,
    cover: {
      src: "/media/mod-rs2-blocks.webp",
      alt: "Refined Storage controller, disk drive, and grid blocks",
      focus: "28% 32%",
      zoom: 1.5,
    },
    gallery: [
      {
        src: "/media/mod-rs2-grid.webp",
        alt: "Refined Storage grid interface",
        caption: "Searchable storage grid.",
      },
      {
        src: "/media/mod-rs2-blocks.webp",
        alt: "Refined Storage controller, disk drive, and grid blocks",
        caption: "Controller, disk drive, and network blocks.",
      },
    ],
    overview: [
      "An unofficial Marrow port of Refined Storage 2. Replace chest rooms with a single network of storage disks, importers, exporters, and crafting grids.",
      "No channel limits to juggle. Connect a controller, drop in a disk, and start searching.",
    ],
    highlights: [
      "Unified item and fluid storage disks",
      "Instant search and crafting grids",
      "Importers, exporters, and external storage",
      "No channel micromanagement",
    ],
    versions: [
      {
        version: "0.0.1",
        mc: CATALOG_MC_VERSION,
        released: "Dec 2026",
        notes: "Initial preview port of controllers, disk drives, and grids.",
        sourceUrl: "https://github.com/MarrowMC/refinedstorage",
        parts: [
          { label: "Mod code", kind: "code", note: "Updated on bugfixes" },
          { label: "Textures & models", kind: "assets", note: "Reused when unchanged" },
        ],
      },
    ],
  },
  {
    id: "jei",
    name: "JEI",
    summary: "Look up every item, recipe, and use right beside your inventory.",
    category: "utility",
    categoryLabel: "Utility",
    categories: ["utility"],
    categoryLabels: ["Utility"],
    author: "MarrowMC",
    official: true,
    upstream: {
      name: "Just Enough Items",
      repo: "mezz/JustEnoughItems",
      url: "https://github.com/mezz/JustEnoughItems",
      license: "MIT",
    },
    license: "MIT",
    side: "Client & server",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    mcVersions: [CATALOG_MC_VERSION],
    repoUrl: "https://github.com/MarrowMC/jei",
    permissions: ["On-screen UI", "Keyboard shortcuts", "Read recipes"],
    needsPcAccess: false,
    cover: {
      src: "/media/mod-jei-overlay.webp",
      alt: "JEI item list and search bar open beside the Minecraft inventory",
      focus: "65% 50%",
      zoom: 1.2,
    },
    gallery: [
      {
        src: "/media/mod-jei-overlay.webp",
        alt: "JEI overlay showing modded and vanilla items",
        caption: "Item list and instant search beside your inventory.",
      },
    ],
    overview: [
      "An unofficial Marrow port of Just Enough Items. Open any inventory to browse items, press R for recipes, or press U to see what an item crafts into.",
      "Recipes are indexed ahead of time when a pack is installed, so searching stays instant even in big packs.",
    ],
    highlights: [
      "Instant search across vanilla and modded items",
      "R for recipes, U for uses, A to bookmark",
      "One-click recipe transfer into crafting grids",
      "Included in every official Marrow pack",
    ],
    versions: [
      {
        version: "0.0.1",
        mc: CATALOG_MC_VERSION,
        released: "Dec 2026",
        notes: "Initial preview port with item overlay, search, and recipe lookup.",
        sourceUrl: "https://github.com/MarrowMC/jei",
        parts: [
          { label: "Mod code", kind: "code", note: "Updated on bugfixes" },
          { label: "UI textures", kind: "assets", note: "Reused when unchanged" },
        ],
      },
    ],
  },
  {
    id: "vessel",
    name: "Vessel",
    summary: "Marrow's 11-module performance suite for Minecraft 26.4.1 on Vulkan and Metal 3, keeping vanilla visuals intact.",
    category: "utility",
    categoryLabel: "Utility",
    categories: ["utility"],
    categoryLabels: ["Utility"],
    author: "MarrowMC",
    official: true,
    license: "MIT",
    side: "Client & server",
    version: "0.0.2",
    mc: CATALOG_MC_VERSION,
    mcVersions: [CATALOG_MC_VERSION],
    repoUrl: "https://github.com/MarrowMC/vessel",
    permissions: [
      "World generation",
      "Graphics & effects",
      "On-screen UI",
      "Keyboard & mouse input",
      "Read mod assets",
    ],
    needsPcAccess: false,
    cover: {
      src: "/media/bench-marrow-mdi.webp",
      alt: "Minecraft 26.4.1 bench264 scene rendered with standalone Marrow and Vessel on Vulkan (RD 12)",
      focus: "50% 50%",
    },
    gallery: [
      {
        src: "/media/bench-marrow-mdi.webp",
        alt: "Minecraft 26.4.1 bench264 scene (seed 2641, RD 12) rendered with Marrow and Vessel on Vulkan",
        caption: "Marrow + Vessel on Minecraft 26.4.1 Vulkan (1080p RD 12, MAE 0.0209/255 vs vanilla).",
      },
      {
        src: "/media/bench-vanilla.webp",
        alt: "Matching unmodified vanilla Minecraft 26.4.1 bench264 frame (seed 2641, RD 12, Vulkan)",
        caption: "Matching unmodified vanilla 26.4.1 Vulkan frame for visual parity.",
      },
    ],
    overview: [
      "Instead of stacking five separate optimization mods, Vessel bundles 11 Marrow rendering and runtime performance modules into one package for Minecraft 26.4.1 on Vulkan and native Metal 3.",
      "It preserves vanilla visuals (including sub-texel texture filtering) and stays out of your way. Recommended as the base of every pack.",
    ],
    highlights: [
      "11 performance modules in one mod on Vulkan and Metal 3",
      "Keeps vanilla visuals and gameplay intact (0.0209/255 MAE on 1080p RD 12)",
      "Works alongside Bloodstream shaders",
      "Shared once on disk across all your packs",
    ],
    versions: [
      {
        version: "0.0.2",
        mc: CATALOG_MC_VERSION,
        released: "2026-12-25",
        notes: "Live Minecraft 26.4.1 Renderpearl performance suite across Vulkan and native Metal 3 (11 modules, terrain/scene/HUD acceleration, zero-config auto-activation).",
        sourceUrl: "https://github.com/MarrowMC/vessel",
        parts: [{ label: "Mod code", kind: "code", note: "No extra assets" }],
      },
      {
        version: "0.0.1",
        mc: CATALOG_MC_VERSION,
        released: "2026-12-24",
        notes: "Initial preview release of the 11-module Vessel suite for Minecraft 26.4.1.",
        sourceUrl: "https://github.com/MarrowMC/vessel",
        parts: [{ label: "Mod code", kind: "code", note: "No extra assets" }],
      },
    ],
  },
  {
    id: "echo",
    name: "Echo",
    summary: "Shared library for in-game field guides, catalogs, and mod add-ons.",
    category: "library",
    categoryLabel: "Library",
    categories: ["library"],
    categoryLabels: ["Library"],
    author: "MarrowMC",
    official: true,
    license: "MIT",
    side: "Client & server",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    mcVersions: [CATALOG_MC_VERSION],
    repoUrl: "https://github.com/MarrowMC/echo",
    permissions: ["On-screen UI", "Read pack data"],
    needsPcAccess: false,
    cover: null,
    gallery: [],
    overview: [
      "Echo is a shared Blood library that lets one mod or pack attach guides, notes, and typed extras to another mod's content without editing it.",
      "Pack makers can add searchable field-guide lessons with plain JSON. You normally do not need to install Echo by hand; packs and mods that use it pull it in once automatically.",
    ],
    highlights: [
      "Attach extras to other mods with zero hard coupling",
      "Optional searchable field guide with JSON lessons",
      "Downloaded once and shared by every mod that uses it",
      "Preview API, evolving with early pack makers",
    ],
    versions: [
      {
        version: "0.0.1",
        mc: CATALOG_MC_VERSION,
        released: "Dec 2026",
        notes: "Library preview with catalogs, typed observations, and field guide.",
        sourceUrl: "https://github.com/MarrowMC/echo",
        parts: [{ label: "Library code", kind: "code", note: "Shared across mods" }],
      },
    ],
  },
];

export const PACK_BANNERS: readonly CatalogMedia[] = [
  {
    src: "/media/factory-cross-mod-poster.webp",
    alt: "Connected factory with Mekanism, LaserIO, Ender IO, and Refined Storage",
    videoWebm: "/media/factory-cross-mod-1.21.1.webm",
    videoMp4: "/media/factory-cross-mod-1.21.1.mp4",
    focus: "50% 58%",
    zoom: 1.35,
  },
  {
    src: "/media/standalone-sunset-solas.webp",
    alt: "Sunset over a Minecraft landscape with shaders",
  },
  {
    src: "/media/workshop-dolly-poster.webp",
    alt: "Modded workshop interior with machines and lighting",
    videoWebm: "/media/workshop-dolly.webm",
    videoMp4: "/media/workshop-dolly.mp4",
  },
];

export const SEED_PACKS: readonly CatalogPack[] = [
  {
    id: "marrow-starter",
    name: "Marrow Starter",
    summary: "Vanilla Minecraft, faster, with recipe search and optional shaders.",
    author: "MarrowMC",
    official: true,
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    banner: PACK_BANNERS[1],
    modIds: ["vessel", "jei", "bloodstream"],
    recommendedShader: "violet-glow",
    overview: [
      "The cleanest way to try Marrow. Keeps vanilla gameplay untouched while adding Vessel for performance, JEI for recipes, and Bloodstream for optional shaders (press B).",
      "Install this first, then try Marrow Tech or Workshop. Any mod you already have here is reused instantly with zero re-download.",
    ],
  },
  {
    id: "marrow-tech",
    name: "Marrow Tech",
    summary: "Every core automation and storage mod, wired together and ready to play.",
    author: "MarrowMC",
    official: true,
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    banner: PACK_BANNERS[0],
    modIds: ["mekanism", "enderio", "refinedstorage", "laserio", "jei", "vessel"],
    overview: [
      "The flagship automation pack. Build from early generators to full digital storage, bundled conduits, and laser-routed factories.",
      "Every mod shares the same power, item, and fluid ports out of the box.",
    ],
  },
  {
    id: "workshop",
    name: "Workshop",
    summary: "Shaders, tidy storage, laser routing, and in-game guides for builders.",
    author: "MarrowMC",
    official: true,
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    banner: PACK_BANNERS[2],
    modIds: ["bloodstream", "refinedstorage", "laserio", "jei", "vessel", "echo"],
    recommendedShader: "amber-dusk",
    overview: [
      "A lighter creative and survival pack built for clean bases. Pair Bloodstream lighting with Refined Storage and LaserIO without heavy reactor progression.",
    ],
  },
];

export function slugifyId(raw: string): string {
  const cleaned = raw
    .toLowerCase()
    .trim()
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-+|-+$/g, "");
  return cleaned || "my-mod";
}

export function buildGitHubNewFileUrl(filename: string, content: string, message: string): string {
  const params = new URLSearchParams({
    filename,
    value: content,
    message,
  });
  return `${REGISTRY_REPO_URL}/new/main?${params.toString()}`;
}

export const LOOK_TONEMAPS = [
  "aces",
  "agx",
  "agx-punchy",
  "pbr-neutral",
  "uncharted2",
  "neutral",
  "reinhard",
  "reinhard-jodie",
] as const;

export type LookTonemap = (typeof LOOK_TONEMAPS)[number];

const LOOK_TONEMAP_SET: ReadonlySet<string> = new Set(LOOK_TONEMAPS);

export const LOOK_TONEMAP_LABELS: Record<LookTonemap, string> = {
  aces: "ACES",
  agx: "AgX",
  "agx-punchy": "AgX Punchy",
  "pbr-neutral": "PBR Neutral",
  uncharted2: "Uncharted 2",
  neutral: "Neutral",
  reinhard: "Reinhard",
  "reinhard-jodie": "Reinhard-Jodie",
};

export type LookCoreNumericKey =
  | "warmth"
  | "exposure"
  | "bloom"
  | "contrast"
  | "saturation"
  | "fog"
  | "vignette";

export interface LookParams {
  warmth: number;
  exposure: number;
  bloom: number;
  contrast: number;
  saturation: number;
  fog: number;
  vignette: number;
  tonemap: LookTonemap;
  /** Optional Bloodstream v2 Look parameters (mirrors MarrowMC/registry and shader_looks.blood). */
  base_pack?: string;
  style?: string;
  cloud_mode?: string;
  sky_mode?: string;
  water_mode?: string;
  clouds?: number;
  godrays?: number;
  ao?: number;
  shadows?: number;
  aurora?: number;
  wetness?: number;
  outline?: number;
  halation?: number;
  grain?: number;
  iridescence?: number;
  heat_haze?: number;
  tilt_shift?: number;
  sharpen?: number;
  colored_light?: number;
  emissive?: number;
}

const LOOK_V2_NUMERIC_BOUNDS = {
  clouds: [0.0, 2.0],
  godrays: [0.0, 1.0],
  ao: [0.0, 2.0],
  shadows: [0.0, 1.0],
  aurora: [0.0, 2.0],
  wetness: [-1.0, 1.0],
  outline: [0.0, 2.0],
  halation: [0.0, 2.0],
  grain: [0.0, 2.0],
  iridescence: [0.0, 2.0],
  heat_haze: [0.0, 2.0],
  tilt_shift: [0.0, 1.0],
  sharpen: [0.0, 2.0],
  colored_light: [0.0, 3.0],
  emissive: [0.0, 3.0],
} as const;

const LOOK_V2_ENUM_KEYS = ["base_pack", "style", "cloud_mode", "sky_mode", "water_mode"] as const;

const LOOK_V2_ENUM_SETS: Record<(typeof LOOK_V2_ENUM_KEYS)[number], ReadonlySet<string>> = {
  base_pack: new Set([
    "complementary-reimagined", "complementary-unbound", "bsl-shaders", "photon-shader",
    "solas-shader", "bliss-shader", "makeup-ultra-fast-shaders", "rethinking-voxels",
    "mellow", "super-duper-vanilla", "insanity-shader", "astralex", "miniature-shader",
    "pastel-shaders", "nostalgia-shader", "hysteria-shaders", "potato-shaders",
    "kappa-shader", "spooklementary", "vanillaa", "i-like-vanilla", "vanilla-plus-shader",
    "visual-vibrance", "noble", "bsl-shaders-classic", "shrimple", "bloop-shaders",
    "fastpbr", "lite-shaders", "clarityshader",
    "solstice", "aetherblock", "sunlit-meadow", "neon-rain", "sumi-e", "borealis",
    "cathode-98", "ashen-hollow", "halcyon-35", "diorama", "comic-pop", "prism",
    "mirage", "flashline",
  ]),
  style: new Set([
    "pbr", "cel-painterly", "sunlit-meadow", "neon-rain", "sumi-e", "borealis",
    "cathode-98", "ashen-hollow", "halcyon-35", "diorama", "comic-pop", "prism", "mirage",
  ]),
  cloud_mode: new Set(["off", "blocky", "nubis", "painterly", "storm"]),
  sky_mode: new Set([
    "physical", "vivid", "pastel", "blood-moon", "arctic-aurora", "smog-noir", "woodblock", "desert-dust",
  ]),
  water_mode: new Set(["realistic", "stylized", "anime", "woodblock", "iridescent", "icy"]),
};

export interface CatalogShader {
  id: string;
  name: string;
  summary: string;
  kind: "look" | "pack";
  author: string;
  official: boolean;
  license: string;
  version: string;
  mc: string;
  beforeSrc: string;
  /** Real in-game capture when available; null renders an approximate browser preview of params. */
  afterSrc: string | null;
  params: LookParams;
  overview: readonly string[];
}

export type SignatureCategory =
  | "Photoreal"
  | "Vanilla+"
  | "Painterly"
  | "Stylized"
  | "Retro"
  | "Film"
  | "Fast";

export interface SignatureGalleryItem {
  src: string;
  alt: string;
  caption: string;
  /** Exact-camera vanilla before shot when shown as a SplitCompare slide. */
  beforeSrc?: string;
  beforeAlt?: string;
}

/** Built-in Bloodstream v2 Signature Shader (catalog IDs 31..44 in shader_presets.blood). */
export interface SignatureShader {
  id: string;
  catalogId: number;
  name: string;
  summary: string;
  category: SignatureCategory;
  style: string;
  sky: string;
  clouds: string;
  water: string;
  tonemap: LookTonemap;
  beforeSrc: string;
  beforeAlt: string;
  afterSrc: string;
  afterAlt: string;
  overview: readonly string[];
  gallery?: readonly SignatureGalleryItem[];
}

export const VANILLA_SHADER_BEFORE = "/media/standalone-sunset-vanilla.webp";

export const DEFAULT_LOOK_PARAMS: LookParams = {
  warmth: 0.15,
  exposure: 1.04,
  bloom: 0.35,
  contrast: 1.06,
  saturation: 1.08,
  fog: 0.35,
  vignette: 0.14,
  tonemap: "aces",
};

export function clampLookParams(raw: Partial<Record<keyof LookParams, unknown>>): LookParams {
  const c = (v: unknown, lo: number, hi: number, fb: number) => {
    if (v === undefined || v === null || v === "") return fb;
    const n = typeof v === "number" ? v : Number(v);
    if (!Number.isFinite(n)) return fb;
    return Math.round(Math.min(hi, Math.max(lo, n)) * 100) / 100;
  };
  const tm: LookTonemap =
    typeof raw.tonemap === "string" && LOOK_TONEMAP_SET.has(raw.tonemap)
      ? (raw.tonemap as LookTonemap)
      : "aces";
  const out: LookParams = {
    warmth: c(raw.warmth, -0.8, 0.8, DEFAULT_LOOK_PARAMS.warmth),
    exposure: c(raw.exposure, 0.5, 2.0, DEFAULT_LOOK_PARAMS.exposure),
    bloom: c(raw.bloom, 0.0, 1.5, DEFAULT_LOOK_PARAMS.bloom),
    contrast: c(raw.contrast, 0.7, 1.5, DEFAULT_LOOK_PARAMS.contrast),
    saturation: c(raw.saturation, 0.0, 1.8, DEFAULT_LOOK_PARAMS.saturation),
    fog: c(raw.fog, 0.0, 1.5, DEFAULT_LOOK_PARAMS.fog),
    vignette: c(raw.vignette, 0.0, 1.0, DEFAULT_LOOK_PARAMS.vignette),
    tonemap: tm,
  };
  for (const key of LOOK_V2_ENUM_KEYS) {
    const val = raw[key];
    if (typeof val === "string" && LOOK_V2_ENUM_SETS[key].has(val)) {
      out[key] = val;
    }
  }
  for (const key of Object.keys(LOOK_V2_NUMERIC_BOUNDS) as (keyof typeof LOOK_V2_NUMERIC_BOUNDS)[]) {
    const val = raw[key];
    if (val === undefined || val === null || val === "") continue;
    const n = typeof val === "number" ? val : Number(val);
    if (!Number.isFinite(n)) continue;
    const [lo, hi] = LOOK_V2_NUMERIC_BOUNDS[key];
    out[key] = Math.round(Math.min(hi, Math.max(lo, n)) * 100) / 100;
  }
  return out;
}

const TONEMAP_CONTRAST_MUL: Record<LookTonemap, number> = {
  aces: 1.04,
  agx: 0.98,
  "agx-punchy": 1.06,
  "pbr-neutral": 1.0,
  uncharted2: 1.02,
  neutral: 1.0,
  reinhard: 0.95,
  "reinhard-jodie": 0.96,
};

/** Approximate CSS filter for live browser previews of custom/shared Looks. */
export function lookApproxCssFilter(p: LookParams): string {
  const bright = (p.exposure * (1 + p.bloom * 0.08)).toFixed(3);
  const contrast = (p.contrast * (TONEMAP_CONTRAST_MUL[p.tonemap] ?? 1)).toFixed(3);
  const sat = p.saturation.toFixed(3);
  const sepia = p.warmth > 0 ? (p.warmth * 0.28).toFixed(3) : "0";
  const hue = p.warmth < 0 ? `${(p.warmth * 24).toFixed(1)}deg` : "0deg";
  return `brightness(${bright}) contrast(${contrast}) saturate(${sat}) sepia(${sepia}) hue-rotate(${hue})`;
}

const VAN_S1_DAY = "/media/bs-v2-van-s1-day.webp";
const VAN_S1_DAY_ALT = "Vanilla Minecraft 26.4.1 river valley in daylight";
const VAN_S2_NIGHT = "/media/bs-v2-van-s2-night.webp";
const VAN_S2_NIGHT_ALT = "Vanilla Minecraft 26.4.1 snowy forest at night";
const VAN_S5_NIGHT = "/media/bs-v2-van-s5-night.webp";
const VAN_S5_NIGHT_ALT = "Vanilla Minecraft 26.4.1 showcase courtyard at night";
const VAN_S5_DUSK = "/media/bs-v2-van-s5-dusk.webp";
const VAN_S5_DUSK_ALT = "Vanilla Minecraft 26.4.1 showcase courtyard at dusk";

// Built-in Bloodstream v2 Signature Shaders (IDs 31..44), kept separate from
// installable registry Looks so players do not get duplicate rows in the B drawer.
// Traits mirror packages/engine/gpu/shader_presets.blood and shader_styles.blood.
/** First Bloodstream mod version that includes the 14 Signature Shaders (presets 31..44). */
export const BLOODSTREAM_SIGNATURE_SINCE = "0.0.2";

export const SEED_SIGNATURE_SHADERS: readonly SignatureShader[] = [
  {
    id: "solstice",
    catalogId: 31,
    name: "Solstice",
    summary: "Photoreal HDR flagship with physical sky, volumetric clouds, and crisp water reflections.",
    category: "Photoreal",
    style: "PBR",
    sky: "Physical",
    clouds: "Nubis",
    water: "Realistic",
    tonemap: "agx-punchy",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-solstice.webp",
    afterAlt: "Solstice Signature Shader over a Minecraft 26.4.1 river valley in daylight",
    overview: [
      "Solstice is Bloodstream's flagship photoreal HDR shader. It pairs a physical sky, volumetric Nubis clouds, soft shadows, and realistic water with AgX Punchy tone mapping.",
      "Built directly into Bloodstream for Minecraft 26.4.1 on Vulkan and Metal 3. Press B in game to switch to Solstice or scale it across 5 quality profiles.",
    ],
    gallery: [
      {
        src: "/media/bs-v2-solstice.webp",
        alt: "Solstice Signature Shader over a Minecraft 26.4.1 river valley in daylight",
        caption: "Morning river valley on the Crimson quality profile (Minecraft 26.4.1, Vulkan).",
        beforeSrc: VAN_S1_DAY,
        beforeAlt: VAN_S1_DAY_ALT,
      },
      {
        src: "/media/bs-v2-s5-solstice-dusk.webp",
        alt: "Solstice Signature Shader lighting a stained glass and lantern showcase courtyard at dusk on Minecraft 26.4.1",
        caption: "Dusk courtyard with colored voxel lighting, stained glass, and glowing ores.",
        beforeSrc: VAN_S5_DUSK,
        beforeAlt: VAN_S5_DUSK_ALT,
      },
      {
        src: "/media/bs-v2-s5-glass-day.webp",
        alt: "Solstice Signature Shader on the stained glass and water showcase courtyard in daylight on Minecraft 26.4.1",
        caption: "Daylight stained glass refraction, metallic blocks, and clear pool caustics.",
      },
    ],
  },
  {
    id: "aetherblock",
    catalogId: 32,
    name: "Aetherblock",
    summary: "Bright blocky Vanilla+ lighting with sculpted voxel clouds, glowing ores, and clear water.",
    category: "Vanilla+",
    style: "PBR",
    sky: "Vivid",
    clouds: "Blocky",
    water: "Stylized",
    tonemap: "aces",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-aetherblock.webp",
    afterAlt: "Aetherblock Signature Shader over a Minecraft 26.4.1 river valley in daylight",
    overview: [
      "Aetherblock keeps Minecraft's blocky silhouette intact while adding crisp shadows, vivid skies, 3D blocky clouds, and boosted emissive ores.",
      "Styled for everyday survival with ACES tone mapping, readable shadows, subtle night aurora, and clean stylized water.",
    ],
  },
  {
    id: "sunlit-meadow",
    catalogId: 33,
    name: "Sunlit Meadow",
    summary: "Warm cel-shaded painterly look with soft outlines, bright skies, and anime water.",
    category: "Painterly",
    style: "Cel painterly",
    sky: "Vivid",
    clouds: "Painterly",
    water: "Anime",
    tonemap: "agx-punchy",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-sunlit-meadow.webp",
    afterAlt: "Sunlit Meadow Signature Shader over a Minecraft 26.4.1 river valley in daylight",
    overview: [
      "Sunlit Meadow shifts the world into a warm, hand-painted palette using three-band cel shading, subtle warm-brown outlines, and light paper grain.",
      "Painterly clouds and bright turquoise anime water keep outdoor builds lively and easy to read.",
    ],
  },
  {
    id: "neon-rain",
    catalogId: 34,
    name: "Neon Rain",
    summary: "Cyberpunk noir with rain-slick surfaces, heavy colored voxel light, and glowing bloom.",
    category: "Stylized",
    style: "Neon Rain",
    sky: "Smog noir",
    clouds: "Storm",
    water: "Realistic",
    tonemap: "aces",
    beforeSrc: VAN_S5_NIGHT,
    beforeAlt: VAN_S5_NIGHT_ALT,
    afterSrc: "/media/bs-v2-neon-rain.webp",
    afterAlt: "Neon Rain Signature Shader on a Minecraft 26.4.1 showcase courtyard at night",
    overview: [
      "Neon Rain coats stone and roofs in persistent wetness so lanterns, sea lanterns, and emissive blocks bounce across puddles with strong colored voxel lighting.",
      "Cool smog-noir skies, storm clouds, halation, and fine film grain give night cities and bases a sharp retro-future mood.",
    ],
  },
  {
    id: "sumi-e",
    catalogId: 35,
    name: "Sumi-e",
    summary: "Woodblock and ink print look with bold dark contours, paper grain, and patterned waves.",
    category: "Painterly",
    style: "Sumi-e",
    sky: "Woodblock",
    clouds: "Storm",
    water: "Woodblock",
    tonemap: "pbr-neutral",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-sumi-e.webp",
    afterAlt: "Sumi-e Signature Shader over a Minecraft 26.4.1 river valley in daylight",
    overview: [
      "Sumi-e reimagines terrain as a woodblock print with four-band shading, strong charcoal ink outlines, muted parchment skies, and textured paper grain.",
      "Rivers and oceans switch to stylized woodblock water with deep indigo bands and crisp white wave crests.",
    ],
  },
  {
    id: "borealis",
    catalogId: 36,
    name: "Borealis",
    summary: "Cold arctic nights lit by bright aurora curtains, icy water, and glowing emissives.",
    category: "Stylized",
    style: "Borealis",
    sky: "Arctic aurora",
    clouds: "Nubis",
    water: "Icy",
    tonemap: "agx",
    beforeSrc: VAN_S2_NIGHT,
    beforeAlt: VAN_S2_NIGHT_ALT,
    afterSrc: "/media/bs-v2-borealis.webp",
    afterAlt: "Borealis Signature Shader over a Minecraft 26.4.1 snowy forest at night",
    overview: [
      "Borealis washes the sky in vivid teal and violet aurora ribbons paired with cool moonlight, crisp snow contrast, and icy water shading.",
      "Lifted emissives and colored lighting make cabins, lanterns, and torches pop warmly against deep winter forests.",
    ],
  },
  {
    id: "cathode-98",
    catalogId: 37,
    name: "Cathode 98",
    summary: "Late-90s retro look with 5-bit color dithering, soft CRT scanlines, and moody fog.",
    category: "Retro",
    style: "Cathode 98",
    sky: "Physical",
    clouds: "Blocky",
    water: "Stylized",
    tonemap: "reinhard-jodie",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-cathode-98.webp",
    afterAlt: "Cathode 98 Signature Shader over a Minecraft 26.4.1 river valley in daylight",
    overview: [
      "Cathode 98 channels late-90s 3D hardware with 5-bit ordered dithering, CRT texture, gentle halation, and thicker distance fog.",
      "Paired with blocky clouds and Reinhard-Jodie tone mapping so highlights roll off softly like an old glass monitor.",
    ],
  },
  {
    id: "ashen-hollow",
    catalogId: 38,
    name: "Ashen Hollow",
    summary: "Gothic blood-moon atmosphere with crimson skies, deep fog, and stark desaturated stone.",
    category: "Stylized",
    style: "Ashen Hollow",
    sky: "Blood moon",
    clouds: "Storm",
    water: "Realistic",
    tonemap: "aces",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-ashen-hollow.webp",
    afterAlt: "Ashen Hollow Signature Shader over a Minecraft 26.4.1 river valley",
    overview: [
      "Ashen Hollow drains color from foliage and stone under a crimson blood-moon sky, heavy storm clouds, and dense red-tinted haze.",
      "High ambient occlusion, subtle grain, and boosted emissives keep torches and dark castles dramatic and legible.",
    ],
  },
  {
    id: "halcyon-35",
    catalogId: 39,
    name: "Halcyon 35mm",
    summary: "Warm analog cinema film with rich highlight halation, organic grain, and soft AgX roll-off.",
    category: "Film",
    style: "Halcyon 35mm",
    sky: "Physical",
    clouds: "Nubis",
    water: "Realistic",
    tonemap: "agx",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-halcyon-35.webp",
    afterAlt: "Halcyon 35mm Signature Shader over a Minecraft 26.4.1 river valley in daylight",
    overview: [
      "Halcyon 35mm brings motion-picture warmth to the physical HDR pipeline with strong highlight halation, fine 35mm grain, and gentle edge vignette.",
      "AgX tone mapping keeps bright skies and sunlit stone smooth without clipping color.",
    ],
  },
  {
    id: "diorama",
    catalogId: 40,
    name: "Diorama",
    summary: "Tilt-shift miniature toybox with shallow focus, crisp contact shadows, and punchy color.",
    category: "Stylized",
    style: "Diorama",
    sky: "Vivid",
    clouds: "Painterly",
    water: "Stylized",
    tonemap: "pbr-neutral",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-diorama.webp",
    afterAlt: "Diorama Signature Shader over a Minecraft 26.4.1 river valley in daylight",
    overview: [
      "Diorama uses tilt-shift depth of field, rich saturation, and strong ambient occlusion to make hillsides, villages, and bases read like tabletop models.",
      "PBR Neutral tone mapping keeps bright painted blocks faithful without shifting hues.",
    ],
  },
  {
    id: "comic-pop",
    catalogId: 41,
    name: "Comic Pop",
    summary: "Graphic novel shading with crisp black ink outlines, halftone dots, and bold color.",
    category: "Stylized",
    style: "Comic Pop",
    sky: "Vivid",
    clouds: "Painterly",
    water: "Anime",
    tonemap: "pbr-neutral",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-comic-pop.webp",
    afterAlt: "Comic Pop Signature Shader over a Minecraft 26.4.1 river valley in daylight",
    overview: [
      "Comic Pop turns every frame into a printed panel with full-strength dark ink contours, three-band cel shading, halftone shadow dots, and subtle paper grain.",
      "High contrast and PBR Neutral tone mapping keep bright greens, skies, and anime water snapping cleanly.",
    ],
  },
  {
    id: "prism",
    catalogId: 42,
    name: "Prism",
    summary: "Dreamy pastel skies paired with shimmering iridescent water and soft glowing highlights.",
    category: "Stylized",
    style: "Prism",
    sky: "Pastel",
    clouds: "Painterly",
    water: "Iridescent",
    tonemap: "agx",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-prism.webp",
    afterAlt: "Prism Signature Shader over a Minecraft 26.4.1 river valley in daylight",
    overview: [
      "Prism wraps the landscape in lavender and peach pastel skies, painterly clouds, and soft iridescent shimmer across water surfaces.",
      "Gentle halation, subtle aurora, and AgX tone mapping keep bright scenes airy instead of washed out.",
    ],
  },
  {
    id: "mirage",
    catalogId: 43,
    name: "Mirage",
    summary: "Scorched desert cinema with amber dust skies, strong sun shafts, and rising heat haze.",
    category: "Film",
    style: "Mirage",
    sky: "Desert dust",
    clouds: "Storm",
    water: "Realistic",
    tonemap: "agx-punchy",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-mirage.webp",
    afterAlt: "Mirage Signature Shader over a Minecraft 26.4.1 river valley in daylight",
    overview: [
      "Mirage casts the world in dry, sun-baked amber with dusty skies, deep shadow contrast, strong godrays, and shimmering heat haze.",
      "Surfaces stay bone dry with light halation, film grain, and AgX Punchy tone mapping for sweeping canyon and desert shots.",
    ],
  },
  {
    id: "flashline",
    catalogId: 44,
    name: "Flashline",
    summary: "Ultra-fast, crisp clarity with minimal fog, zero vignette, and sharp readable sightlines.",
    category: "Fast",
    style: "PBR",
    sky: "Vivid",
    clouds: "Blocky",
    water: "Stylized",
    tonemap: "pbr-neutral",
    beforeSrc: VAN_S1_DAY,
    beforeAlt: VAN_S1_DAY_ALT,
    afterSrc: "/media/bs-v2-flashline.webp",
    afterAlt: "Flashline Signature Shader over a Minecraft 26.4.1 river valley in daylight",
    overview: [
      "Flashline is tuned for snappy, high-visibility play. It trims bloom, fog, and vignette down to the essentials while keeping clean shadows, vivid skies, and clear stylized water.",
      "Pair it with the Flash quality profile in the B drawer for the lightest native HDR path.",
    ],
  },
];

export const SEED_SHADERS: readonly CatalogShader[] = [
  {
    id: "amber-dusk",
    name: "Amber Dusk",
    summary: "Warm golden skies, soft bloom, and balanced shadows for everyday play.",
    kind: "look",
    author: "MarrowMC",
    official: true,
    license: "MIT",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    beforeSrc: VANILLA_SHADER_BEFORE,
    afterSrc: "/media/standalone-sunset-comp.webp",
    params: { warmth: 0.28, exposure: 1.05, bloom: 0.42, contrast: 1.08, saturation: 1.12, fog: 0.38, vignette: 0.14, tonemap: "aces" },
    overview: [
      "A warm, balanced native Bloodstream Look built for long survival sessions. Keeps caves and dark builds readable while lifting sunsets and lantern light.",
      "Pure declarative settings with zero shader code to compile. Swaps live inside the B drawer and works across every pack on your PC.",
    ],
  },
  {
    id: "violet-glow",
    name: "Violet Glow",
    summary: "Rich twilight magenta skies and glowing lanterns for dramatic sunsets.",
    kind: "look",
    author: "MarrowMC",
    official: true,
    license: "MIT",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    beforeSrc: VANILLA_SHADER_BEFORE,
    afterSrc: "/media/standalone-sunset-solas.webp",
    params: { warmth: -0.18, exposure: 1.06, bloom: 0.56, contrast: 1.12, saturation: 1.2, fog: 0.46, vignette: 0.2, tonemap: "aces" },
    overview: [
      "Cooler twilight atmosphere paired with punchy bloom around torches, furnaces, and lanterns. Recommended as the optional Look for Marrow Starter.",
    ],
  },
  {
    id: "crisp-horizon",
    name: "Crisp Horizon",
    summary: "Cleaner contrast and cooler atmospheric distance with restrained bloom.",
    kind: "look",
    author: "MarrowMC",
    official: true,
    license: "MIT",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    beforeSrc: VANILLA_SHADER_BEFORE,
    afterSrc: "/media/standalone-sunset-unbound.webp",
    params: { warmth: 0.08, exposure: 1.02, bloom: 0.28, contrast: 1.14, saturation: 1.06, fog: 0.32, vignette: 0.12, tonemap: "agx" },
    overview: [
      "Uses AgX tone mapping and lighter bloom so bright highlights stay clean and detailed. Great for big factories and screenshots.",
    ],
  },
  {
    id: "golden-haze",
    name: "Golden Haze",
    summary: "Gentle, dreamy sunlight and airy haze that keeps builds cozy and readable.",
    kind: "look",
    author: "MarrowMC",
    official: true,
    license: "MIT",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    beforeSrc: VANILLA_SHADER_BEFORE,
    afterSrc: "/media/standalone-sunset-bsl.webp",
    params: { warmth: 0.36, exposure: 1.08, bloom: 0.52, contrast: 0.98, saturation: 1.04, fog: 0.58, vignette: 0.18, tonemap: "aces" },
    overview: [
      "Softer contrast and extra distance haze for a calm, cozy look during golden hour and misty mornings.",
    ],
  },
];