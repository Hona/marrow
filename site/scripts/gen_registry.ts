#!/usr/bin/env bun
/**
 * Emits minified static JSON for https://marrowmc.com/registry/v1/.
 *
 * Reads from REGISTRY_DIR (a checkout of MarrowMC/registry) when present,
 * otherwise falls back to site/src/data/catalogData.ts so standalone builds
 * and PR checks work without network access.
 *
 * Outputs (all minified to keep downloads tiny; Cloudflare adds ETag + gzip/br):
 *   <out>/index.json          compact catalog for search and grids
 *   <out>/mods/<id>.json      full mod entry and version list
 *   <out>/packs/<id>.json     full pack entry and pinned mod lists
 *   <out>/runtime.json        supported MC, Blood, and Marrow ABI metadata
 */
import { existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { CATALOG_MC_VERSION, CATALOG_MODS, CATALOG_PACKS } from "../src/data/catalogData";

const SITE_DIR = resolve(import.meta.dir, "..");
const outArgIdx = process.argv.indexOf("--out");
const OUT_DIR = outArgIdx >= 0 && process.argv[outArgIdx + 1]
  ? resolve(process.argv[outArgIdx + 1])
  : join(SITE_DIR, "public", "registry", "v1");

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
  : CATALOG_MODS.map((m) => ({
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
  : CATALOG_PACKS.map((p) => ({
      schema: 1,
      id: p.id,
      name: p.name,
      summary: p.summary,
      owners: ["Hona"],
      author: p.author,
      official: p.official,
      mc: p.mc,
      banner: absMedia(p.banner.src),
      versions: [
        {
          version: p.version,
          mc: p.mc,
          released: "2026-12-24",
          notes: "Initial curated pack list.",
          yanked: false,
          allow_caps: [],
          mods: p.modIds.map((id) => ({ id, version: "0.1.0" })),
        },
      ],
    }));

const runtime: any =
  useExternal && existsSync(join(REGISTRY_DIR, "runtime.json"))
    ? JSON.parse(readFileSync(join(REGISTRY_DIR, "runtime.json"), "utf8"))
    : { schema: 1, mc: CATALOG_MC_VERSION, blood: "0.0.19", marrow_abi: 1, releases: [] };

// Compact index: only fields needed for catalog grids and search.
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
      latest: latestVer,
      mod_count: Array.isArray(latestObj?.mods) ? latestObj.mods.length : 0,
    };
  }),
};

rmSync(OUT_DIR, { recursive: true, force: true });
mkdirSync(join(OUT_DIR, "mods"), { recursive: true });
mkdirSync(join(OUT_DIR, "packs"), { recursive: true });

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

const indexBytes = Buffer.byteLength(JSON.stringify(index), "utf8");
console.log(
  `[gen_registry] source=${useExternal ? REGISTRY_DIR : "catalogData.ts"} mods=${mods.length} packs=${packs.length} index=${indexBytes}B total=${totalBytes}B -> ${OUT_DIR}`
);