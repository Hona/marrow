export type ModCategory = "tech" | "visuals" | "utility" | "library";
export type ModSide = "Client & server" | "Client only";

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
  repoUrl: string;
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
  "shader-bsl-iris.webp",
  "shader-bsl-marrow.webp",
  "shader-makeup-iris.webp",
  "shader-makeup-marrow.webp",
  "standalone-showcase-light.webp",
  "standalone-showcase-dark.webp",
]);

/** Returns the 640x360 WebP thumbnail path when one exists, else the original src. */
export function mediaThumb(src: string): string {
  if (!src.startsWith("/media/")) return src;
  const name = src.slice("/media/".length);
  return THUMB_FILES.has(name) ? `/media/thumbs/${name}` : src;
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
    summary: "Built-in shader engine with 30 presets and a live in-game drawer.",
    category: "visuals",
    categoryLabel: "Visuals",
    author: "MarrowMC",
    official: true,
    license: "MIT",
    side: "Client only",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    repoUrl: "https://github.com/MarrowMC/bloodstream",
    permissions: ["Graphics & shaders", "Read nearby world", "On-screen UI", "Keyboard shortcuts"],
    needsPcAccess: false,
    cover: {
      src: "/media/standalone-sunset-comp.webp",
      alt: "Sunset over a Minecraft valley with Bloodstream shaders active",
      caption: "Complementary-style lighting running on standalone Marrow.",
      videoWebm: "/media/bloodstream-drawer-loop.webm",
      videoMp4: "/media/bloodstream-drawer-loop.mp4",
      focus: "50% 45%",
    },
    gallery: [
      {
        src: "/media/bloodstream-drawer-loop-poster.webp",
        alt: "Switching shader presets live in the Bloodstream drawer",
        caption: "Press B to swap looks live without reloading the world.",
        videoWebm: "/media/bloodstream-drawer-loop.webm",
        videoMp4: "/media/bloodstream-drawer-loop.mp4",
      },
      {
        src: "/media/standalone-sunset-comp.webp",
        alt: "Warm sunset sky and water reflections",
        caption: "Warm sunset preset.",
      },
      {
        src: "/media/standalone-sunset-bsl.webp",
        alt: "Soft golden hour lighting with BSL shaderpack",
        caption: "BSL shaderpack running through Bloodstream.",
      },
      {
        src: "/media/standalone-sunset-solas.webp",
        alt: "Crisp atmospheric sunset with Solas shaderpack",
        caption: "Solas shaderpack.",
      },
      {
        src: "/media/standalone-drawer.webp",
        alt: "Bloodstream in-game preset drawer open over gameplay",
        caption: "In-game preset and tuning drawer.",
      },
    ],
    overview: [
      "Bloodstream adds shaders straight to vanilla Minecraft on Marrow, with no separate shader loader or restart when you switch looks.",
      "It starts off by default. Press B in game to open the drawer, flip through 30 built-in grading presets, or load compatible shaderpack zips.",
    ],
    highlights: [
      "30 built-in presets with instant switching",
      "Clean-room runner for existing shaderpack zips",
      "Automatic fallback to Off if a shaderpack crashes",
      "Client only: works on any server",
    ],
    versions: [
      {
        version: "0.0.1",
        mc: CATALOG_MC_VERSION,
        released: "Dec 2026",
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
    summary: "Early preview of Marrow's performance suite (no live 26.4.1 speedup yet; hooks pending).",
    category: "utility",
    categoryLabel: "Utility",
    author: "MarrowMC",
    official: true,
    license: "MIT",
    side: "Client & server",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
    repoUrl: "https://github.com/MarrowMC/vessel",
    permissions: ["Graphics & rendering", "Read nearby world"],
    needsPcAccess: false,
    cover: {
      src: "/media/bench-marrow-mdi.webp",
      alt: "Wide Minecraft landscape rendered with Vessel enabled",
      focus: "50% 50%",
    },
    gallery: [
      {
        src: "/media/bench-marrow-mdi.webp",
        alt: "Minecraft world rendered with Vessel",
        caption: "Same vanilla look with batched rendering.",
      },
      {
        src: "/media/bench-vanilla.webp",
        alt: "Matching vanilla Minecraft frame for comparison",
        caption: "Matching vanilla frame for visual parity.",
      },
    ],
    overview: [
      "Instead of stacking five separate optimization mods, Vessel bundles Marrow's rendering and runtime speedups into one package.",
      "It keeps vanilla visuals intact and stays out of your way. Recommended as the base of every pack.",
    ],
    highlights: [
      "One mod instead of a stack of perf tweaks",
      "Keeps vanilla visuals and gameplay identical",
      "Works alongside Bloodstream shaders",
      "Shared once on disk across all your packs",
    ],
    versions: [
      {
        version: "0.0.1",
        mc: CATALOG_MC_VERSION,
        released: "Dec 2026",
        notes: "Initial unified performance suite release.",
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
    author: "MarrowMC",
    official: true,
    license: "MIT",
    side: "Client & server",
    version: "0.0.1",
    mc: CATALOG_MC_VERSION,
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

export type LookTonemap = "aces" | "agx" | "neutral";

export interface LookParams {
  warmth: number;
  exposure: number;
  bloom: number;
  contrast: number;
  saturation: number;
  fog: number;
  vignette: number;
  tonemap: LookTonemap;
}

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
  const tm = raw.tonemap === "agx" || raw.tonemap === "neutral" ? raw.tonemap : "aces";
  return {
    warmth: c(raw.warmth, -0.8, 0.8, DEFAULT_LOOK_PARAMS.warmth),
    exposure: c(raw.exposure, 0.5, 2.0, DEFAULT_LOOK_PARAMS.exposure),
    bloom: c(raw.bloom, 0.0, 1.5, DEFAULT_LOOK_PARAMS.bloom),
    contrast: c(raw.contrast, 0.7, 1.5, DEFAULT_LOOK_PARAMS.contrast),
    saturation: c(raw.saturation, 0.0, 1.8, DEFAULT_LOOK_PARAMS.saturation),
    fog: c(raw.fog, 0.0, 1.5, DEFAULT_LOOK_PARAMS.fog),
    vignette: c(raw.vignette, 0.0, 1.0, DEFAULT_LOOK_PARAMS.vignette),
    tonemap: tm,
  };
}

/** Approximate CSS filter for live browser previews of custom/shared Looks. */
export function lookApproxCssFilter(p: LookParams): string {
  const bright = (p.exposure * (1 + p.bloom * 0.08)).toFixed(3);
  const contrast = (p.contrast * (p.tonemap === "aces" ? 1.04 : p.tonemap === "agx" ? 0.98 : 1)).toFixed(3);
  const sat = p.saturation.toFixed(3);
  const sepia = p.warmth > 0 ? (p.warmth * 0.28).toFixed(3) : "0";
  const hue = p.warmth < 0 ? `${(p.warmth * 24).toFixed(1)}deg` : "0deg";
  return `brightness(${bright}) contrast(${contrast}) saturate(${sat}) sepia(${sepia}) hue-rotate(${hue})`;
}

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