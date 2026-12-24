#!/usr/bin/env bun
/**
 * Single-source-of-truth registry generator for marrowmc.com.
 *
 * Reads from REGISTRY_DIR (a checkout of MarrowMC/registry) when present,
 * otherwise falls back to site/src/data/catalogSeed.ts for offline builds.
 *
 * Emits:
 *   1. Minified static JSON under site/public/registry/v1/ (for launcher & CLI):
 *      - index.json, runtime.json, mods/<id>.json, packs/<id>.json, shaders/<id>.json
 *   2. site/src/generated/registry.ts (consumed by the React site & SSR prerender
 *      so every merged registry PR shows up on /mods, /packs, and /shaders).
 */
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { CATALOG_MC_VERSION, SEED_MODS, SEED_PACKS, SEED_SHADERS } from "../src/data/catalogSeed";
import { DOC_ALIASES, DOC_PAGES } from "../src/data/docsData";

const SITE_DIR = resolve(import.meta.dir, "..");
const outArgIdx = process.argv.indexOf("--out");
const OUT_DIR = outArgIdx >= 0 && process.argv[outArgIdx + 1]
  ? resolve(process.argv[outArgIdx + 1])
  : join(SITE_DIR, "public", "registry", "v1");
const GEN_TS_PATH = join(SITE_DIR, "src", "generated", "registry.ts");

const REGISTRY_DIR = process.env.REGISTRY_DIR ? resolve(process.env.REGISTRY_DIR) : "";
const ORIGIN = "https://marrowmc.com";

function absMedia(src: string | null | undefined): string | null {
  if (!src) return null;
  if (src.startsWith("https://")) return src;
  return `${ORIGIN}${src.startsWith("/") ? src : `/${src}`}`;
}

function loadJsonDir(dir: string): any[] {
  if (!existsSync(dir)) return [];
  return readdirSync(dir)
    .filter((f) => f.endsWith(".json"))
    .sort()
    .map((f) => JSON.parse(readFileSync(join(dir, f), "utf8")));
}

function latestNonYanked(versions: any[]): string | null {
  if (!Array.isArray(versions)) return null;
  for (let i = versions.length - 1; i >= 0; i--) {
    if (!versions[i]?.yanked && typeof versions[i]?.version === "string") {
      return versions[i].version;
    }
  }
  return null;
}

const useExternal = Boolean(REGISTRY_DIR && existsSync(join(REGISTRY_DIR, "mods")));

const mods: any[] = useExternal
  ? loadJsonDir(join(REGISTRY_DIR, "mods"))
  : SEED_MODS.map((m) => ({
      schema: 1,
      id: m.id,
      name: m.name,
      summary: m.summary,
      category: m.category,
      owners: ["Hona"],
      author: m.author,
      official: m.official,
      license: m.license === "MIT / CC0" ? "MIT / CC0-1.0" : m.license,
      side: m.side === "Client only" ? "client" : "both",
      repo: m.repoUrl,
      ...(m.upstream ? { upstream: m.upstream } : {}),
      cover: absMedia(m.cover?.src),
      permissions: [...m.permissions],
      needs_pc_access: m.needsPcAccess,
      versions: [],
    }));

const packs: any[] = useExternal
  ? loadJsonDir(join(REGISTRY_DIR, "packs"))
  : SEED_PACKS.map((p) => ({
      schema: 1,
      id: p.id,
      name: p.name,
      summary: p.summary,
      owners: ["Hona"],
      author: p.author,
      official: p.official,
      mc: p.mc,
      banner: absMedia(p.banner.src),
      ...(p.recommendedShader ? { recommended_shader: p.recommendedShader } : {}),
      versions: [
        {
          version: p.version,
          mc: p.mc,
          released: "2026-12-24",
          notes: "Initial curated pack list.",
          yanked: false,
          allow_caps: [],
          mods: p.modIds.map((id) => ({ id, version: "0.0.1" })),
        },
      ],
    }));

const shaders: any[] = useExternal
  ? loadJsonDir(join(REGISTRY_DIR, "shaders"))
  : SEED_SHADERS.map((s) => ({
      schema: 1,
      id: s.id,
      name: s.name,
      summary: s.summary,
      kind: s.kind,
      owners: ["Hona"],
      author: s.author,
      official: s.official,
      license: s.license,
      requires: "bloodstream",
      before: absMedia(s.beforeSrc),
      after: absMedia(s.afterSrc),
      versions: [
        {
          version: s.version,
          mc: s.mc,
          released: "2026-12-24",
          notes: "Initial native Bloodstream Look.",
          yanked: false,
          params: s.params,
        },
      ],
    }));

const runtime: any =
  useExternal && existsSync(join(REGISTRY_DIR, "runtime.json"))
    ? JSON.parse(readFileSync(join(REGISTRY_DIR, "runtime.json"), "utf8"))
    : { schema: 1, mc: CATALOG_MC_VERSION, blood: "0.0.19", marrow_abi: 1, releases: [] };

const index = {
  schema: 1,
  mc: runtime.mc ?? CATALOG_MC_VERSION,
  mods: mods.map((m) => ({
    id: m.id,
    name: m.name,
    summary: m.summary,
    category: m.category,
    author: m.author,
    official: Boolean(m.official),
    side: m.side,
    license: m.license,
    cover: m.cover ?? null,
    needs_pc_access: Boolean(m.needs_pc_access),
    latest: latestNonYanked(m.versions),
  })),
  packs: packs.map((p) => {
    const latestVer = latestNonYanked(p.versions);
    const latestObj = (p.versions ?? []).find((v: any) => v.version === latestVer);
    return {
      id: p.id,
      name: p.name,
      summary: p.summary,
      author: p.author,
      official: Boolean(p.official),
      mc: p.mc,
      banner: p.banner ?? null,
      recommended_shader: p.recommended_shader ?? null,
      latest: latestVer,
      mod_count: Array.isArray(latestObj?.mods) ? latestObj.mods.length : 0,
    };
  }),
  shaders: shaders.map((s) => ({
    id: s.id,
    name: s.name,
    summary: s.summary,
    kind: s.kind,
    author: s.author,
    official: Boolean(s.official),
    license: s.license,
    requires: s.requires ?? "bloodstream",
    before: s.before ?? null,
    after: s.after ?? null,
    latest: latestNonYanked(s.versions),
  })),
};

rmSync(OUT_DIR, { recursive: true, force: true });
mkdirSync(join(OUT_DIR, "mods"), { recursive: true });
mkdirSync(join(OUT_DIR, "packs"), { recursive: true });
mkdirSync(join(OUT_DIR, "shaders"), { recursive: true });

let totalBytes = 0;
const writeMin = (rel: string, data: unknown) => {
  const s = JSON.stringify(data);
  writeFileSync(join(OUT_DIR, rel), s, "utf8");
  totalBytes += Buffer.byteLength(s, "utf8");
};

writeMin("index.json", index);
writeMin("runtime.json", runtime);
for (const m of mods) writeMin(join("mods", `${m.id}.json`), m);
for (const p of packs) writeMin(join("packs", `${p.id}.json`), p);
for (const s of shaders) writeMin(join("shaders", `${s.id}.json`), s);

mkdirSync(join(SITE_DIR, "src", "generated"), { recursive: true });
const genTs = [
  "// Auto-generated by site/scripts/gen_registry.ts. Do not edit by hand.",
  `export const REGISTRY_MODS = ${JSON.stringify(mods)} as const;`,
  `export const REGISTRY_PACKS = ${JSON.stringify(packs)} as const;`,
  `export const REGISTRY_SHADERS = ${JSON.stringify(shaders)} as const;`,
  "",
].join("\n");
writeFileSync(GEN_TS_PATH, genTs, "utf8");

// Tiny docs route metadata so /, /mods, /packs, /shaders, and /submit never pull the 475 KB data-docs chunk.
const docTitles = Object.fromEntries(DOC_PAGES.map((d) => [d.slug, d.title]));
const comingFromCount = DOC_PAGES.filter((d) => d.group === "Coming from" && d.slug !== "coming-from").length;
const docsMetaTs = [
  "// Auto-generated by site/scripts/gen_registry.ts. Do not edit by hand.",
  `export const DOC_TITLES: Record<string, string> = ${JSON.stringify(docTitles)};`,
  `export const DOC_ALIAS_MAP: Record<string, string> = ${JSON.stringify(DOC_ALIASES)};`,
  `export const COMING_FROM_COUNT = ${comingFromCount};`,
  "export function resolveDocSlugLight(slug?: string): string | undefined {",
  "  if (!slug) return undefined;",
  "  if (Object.hasOwn(DOC_TITLES, slug)) return slug;",
  "  if (!Object.hasOwn(DOC_ALIAS_MAP, slug)) return undefined;",
  "  const a = DOC_ALIAS_MAP[slug];",
  "  return a && Object.hasOwn(DOC_TITLES, a) ? a : undefined;",
  "}",
  "",
].join("\n");
writeFileSync(join(SITE_DIR, "src", "generated", "docsMeta.ts"), docsMetaTs, "utf8");

const indexBytes = Buffer.byteLength(JSON.stringify(index), "utf8");
console.log(
  `[gen_registry] source=${useExternal ? REGISTRY_DIR : "catalogSeed.ts"} mods=${mods.length} packs=${packs.length} shaders=${shaders.length} index=${indexBytes}B total=${totalBytes}B`
);