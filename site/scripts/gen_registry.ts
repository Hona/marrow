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
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";
import { CATALOG_MC_VERSION, SEED_MODS, SEED_PACKS, SEED_SHADERS } from "../src/data/catalogSeed";

export type RegistryLayerKind =
  | "code"
  | "assets"
  | "lang"
  | "audio"
  | "overrides"
  | "clot-windows-x86_64"
  | "clot-linux-x86_64"
  | "clot-macos-arm64";

export interface RegistryModLayer {
  kind: RegistryLayerKind;
  blake3: string;
  size: number;
  sdk_schema_hash?: string;
  marrow_version?: string;
  urls: string[];
}

export interface RegistryModVersion {
  version: string;
  mc: string;
  released: string;
  yanked?: boolean;
  caps?: string[];
  needs_pc_access?: boolean;
  sdk_schema_hash?: string;
  layers: RegistryModLayer[];
}

const SITE_DIR = resolve(import.meta.dir, "..");

if (process.argv.includes("--self-test")) {
  const tmp = mkdtempSync(join(tmpdir(), "marrow-gen-reg-test-"));
  try {
    const regIn = join(tmp, "reg");
    const out = join(tmp, "out");
    const genTs = join(tmp, "registry.ts");
    mkdirSync(join(regIn, "mods"), { recursive: true });
    const sampleMod = {
      schema: 1,
      id: "demo",
      name: "Demo",
      summary: "Demo mod preserving clot layers.",
      category: "utility",
      owners: ["Hona"],
      author: "MarrowMC",
      official: true,
      license: "MIT",
      side: "both",
      repo: "https://github.com/MarrowMC/demo",
      cover: null,
      needs_pc_access: false,
      versions: [
        {
          version: "0.0.1",
          mc: "26.4.1",
          released: "2026-12-24",
          sdk_schema_hash: "0x8609CD4896C848AF",
          caps: [],
          needs_pc_access: false,
          layers: [
            { kind: "code", blake3: "a".repeat(64), size: 100, urls: ["https://github.com/MarrowMC/demo/releases/download/v0.0.1/demo.marrow"] },
            {
              kind: "clot-linux-x86_64",
              blake3: "b".repeat(64),
              size: 512,
              sdk_schema_hash: "0xCB01C6DB2DD78A1C",
              marrow_version: "0.3.4",
              urls: ["https://github.com/MarrowMC/registry/releases/download/clots-demo-0.0.1-cb01c6db2dd7/demo-0.0.1-linux-x86_64.clot"],
            },
          ],
        },
      ],
    };
    const sampleRt = {
      schema: 1,
      mc: "26.4.1",
      sdk_schema_hash: "0x8609CD4896C848AF",
      latest: { stable: "0.3.3" },
      releases: [{ tag: "v0.3.3", version: "0.3.3", sdk_schema_hash: "0x8609CD4896C848AF" }],
    };
    writeFileSync(join(regIn, "mods", "demo.json"), JSON.stringify(sampleMod), "utf8");
    writeFileSync(join(regIn, "runtime.json"), JSON.stringify(sampleRt), "utf8");
    const proc = Bun.spawnSync(["bun", import.meta.path, "--out", out, "--gen-ts", genTs], {
      env: { ...process.env, REGISTRY_DIR: regIn },
      stdout: "pipe",
      stderr: "pipe",
    });
    if (proc.exitCode !== 0) {
      throw new Error(`gen_registry failed: ${proc.stderr.toString()}`);
    }
    const emittedMod = JSON.parse(readFileSync(join(out, "mods", "demo.json"), "utf8"));
    const emittedRt = JSON.parse(readFileSync(join(out, "runtime.json"), "utf8"));
    if (emittedMod.versions[0].sdk_schema_hash !== "0x8609CD4896C848AF") {
      throw new Error("version sdk_schema_hash was not preserved");
    }
    const clot = emittedMod.versions[0].layers[1];
    if (clot.kind !== "clot-linux-x86_64" || clot.sdk_schema_hash !== "0xCB01C6DB2DD78A1C" || clot.marrow_version !== "0.3.4") {
      throw new Error("clot-* layer metadata was not preserved");
    }
    if (emittedRt.sdk_schema_hash !== "0x8609CD4896C848AF" || emittedRt.releases[0].sdk_schema_hash !== "0x8609CD4896C848AF") {
      throw new Error("runtime.json sdk_schema_hash was not preserved");
    }
    console.log("gen_registry self-test ok");
    process.exit(0);
  } finally {
    rmSync(tmp, { recursive: true, force: true });
  }
}
const outArgIdx = process.argv.indexOf("--out");
const OUT_DIR = outArgIdx >= 0 && process.argv[outArgIdx + 1]
  ? resolve(process.argv[outArgIdx + 1])
  : join(SITE_DIR, "public", "registry", "v1");
const genTsArgIdx = process.argv.indexOf("--gen-ts");
const GEN_TS_PATH = genTsArgIdx >= 0 && process.argv[genTsArgIdx + 1]
  ? resolve(process.argv[genTsArgIdx + 1])
  : join(SITE_DIR, "src", "generated", "registry.ts");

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

const SEED_RUNTIME = {
  schema: 1,
  mc: CATALOG_MC_VERSION,
  mc_code: 260401,
  world_data_version: 5141,
  lwjgl: "3.4.3-mojang",
  jdk: 25,
  blood: "0.0.19",
  marrow_abi: 3,
  host_abi: 1,
  net_abi: 1,
  sdk_version: 3,
  sdk_schema_hash: "0x8609CD4896C848AF",
  latest: { stable: "0.3.2" },
  tracks: { latest: CATALOG_MC_VERSION, lts: null },
  releases: [
    {
      tag: "v0.3.2",
      version: "0.3.2",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.19",
      jdk: 25,
      marrow_abi: 3,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0x8609CD4896C848AF",
      released: "2026-12-24",
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.2",
    },
  ],
};

const runtime: any =
  useExternal && existsSync(join(REGISTRY_DIR, "runtime.json"))
    ? JSON.parse(readFileSync(join(REGISTRY_DIR, "runtime.json"), "utf8"))
    : SEED_RUNTIME;

interface ParsedHighlight {
  title: string;
  body: string;
}

interface ParsedChangelogEntry {
  date: string;
  anchor: string;
  highlights: ParsedHighlight[];
}

function cleanHighlightBody(raw: string): string {
  return raw
    // Drop trailing parenthesized PR/commit citation groups, e.g. ([#117](...), [`abc1234`](...))
    .replace(/\s*\((?:\[[^\]]+\]\([^)]+\)(?:,\s*)?)+\)\s*$/, "")
    // Unwrap any remaining inline Markdown links [label](url) -> label
    .replace(/\[([^\]]+)\]\([^)]+\)/g, "$1")
    .trim();
}

function parseChangelogHighlights(changelogPath: string): Record<string, ParsedChangelogEntry> {
  if (!existsSync(changelogPath)) return {};
  const lines = readFileSync(changelogPath, "utf8").replace(/\r\n/g, "\n").split("\n");
  const out: Record<string, ParsedChangelogEntry> = {};
  let curTag: string | null = null;
  let inHighlights = false;

  for (const line of lines) {
    const h2 = line.match(/^##\s+(\d{4}-\d{2}-\d{2})\s+(v\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?)(?:\s|:|$)/);
    if (h2) {
      const date = h2[1];
      const tag = h2[2];
      const slug = `${date}-${tag}`.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "");
      curTag = tag;
      inHighlights = false;
      out[tag] = { date, anchor: slug, highlights: [] };
      continue;
    }
    if (line.startsWith("## ")) {
      curTag = null;
      inHighlights = false;
      continue;
    }
    if (!curTag) continue;
    if (/^###\s+Highlights\s*$/i.test(line)) {
      inHighlights = true;
      continue;
    }
    if (line.startsWith("### ")) {
      inHighlights = false;
      continue;
    }
    if (inHighlights && line.startsWith("- ")) {
      const m = line.match(/^-\s+\*\*([^*]+)\*\*:\s*(.+)$/);
      if (m && out[curTag].highlights.length < 5) {
        out[curTag].highlights.push({
          title: m[1].trim(),
          body: cleanHighlightBody(m[2]),
        });
      }
    }
  }
  return out;
}

const releaseHighlights = parseChangelogHighlights(join(SITE_DIR, "content", "docs", "changelog.md"));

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

mkdirSync(resolve(GEN_TS_PATH, ".."), { recursive: true });
const genTs = [
  "// Auto-generated by site/scripts/gen_registry.ts. Do not edit by hand.",
  `export const REGISTRY_MODS = ${JSON.stringify(mods)} as const;`,
  `export const REGISTRY_PACKS = ${JSON.stringify(packs)} as const;`,
  `export const REGISTRY_SHADERS = ${JSON.stringify(shaders)} as const;`,
  `export const REGISTRY_RUNTIME = ${JSON.stringify(runtime)} as const;`,
  `export const RELEASE_HIGHLIGHTS = ${JSON.stringify(releaseHighlights)} as const;`,
  "",
].join("\n");
writeFileSync(GEN_TS_PATH, genTs, "utf8");

const indexBytes = Buffer.byteLength(JSON.stringify(index), "utf8");
console.log(
  `[gen_registry] source=${useExternal ? REGISTRY_DIR : "catalogSeed.ts"} mods=${mods.length} packs=${packs.length} shaders=${shaders.length} index=${indexBytes}B total=${totalBytes}B`
);