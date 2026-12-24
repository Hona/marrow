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
import {
  CATALOG_MC_VERSION,
  MOD_CATEGORIES,
  SEED_MODS,
  SEED_PACKS,
  SEED_SHADERS,
  type ModCategory,
  type RegistryModSide,
} from "../src/data/catalogSeed";
import { hasHostCaps, resolveRegistryPermissions } from "../src/lib/capabilities";

export { MOD_CATEGORIES, type ModCategory, type RegistryModSide };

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
  sdk_op_counts?: number[];
  bmod_abi?: number;
  marrow_version?: string;
  urls: string[];
}

export interface RegistryModVersion {
  version: string;
  mc: string;
  released: string;
  notes?: string;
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
    const voiceMod = {
      schema: 1,
      id: "voice",
      name: "Voice",
      summary: "Proximity voice chat test entry.",
      category: "social",
      owners: ["alice"],
      author: "Alice",
      official: false,
      license: "MIT",
      side: "client",
      repo: "https://github.com/alice/voice",
      cover: null,
      permissions: [],
      needs_pc_access: false,
      versions: [
        {
          version: "0.0.1",
          mc: "26.4.1",
          released: "2026-12-24",
          caps: ["Hud", "Audio", "Mic"],
          needs_pc_access: false,
          layers: [
            { kind: "code", blake3: "c".repeat(64), size: 120, urls: ["https://github.com/alice/voice/releases/download/v0.0.1/voice.marrow"] },
          ],
        },
      ],
    };
    const legacyMod = {
      schema: 1,
      id: "legacy",
      name: "Legacy",
      summary: "Legacy entry without a caps array.",
      category: "decoration",
      owners: ["alice"],
      author: "Alice",
      official: false,
      license: "MIT",
      side: "server",
      repo: "https://github.com/alice/legacy",
      cover: null,
      permissions: ["Custom legacy label"],
      needs_pc_access: false,
      versions: [
        {
          version: "0.0.1",
          mc: "26.4.1",
          released: "2026-12-24",
          layers: [
            { kind: "code", blake3: "d".repeat(64), size: 80, urls: ["https://github.com/alice/legacy/releases/download/v0.0.1/legacy.marrow"] },
          ],
        },
      ],
    };
    const hostMod = {
      schema: 1,
      id: "hostmod",
      name: "HostMod",
      summary: "Entry declaring a host capability.",
      category: "world",
      owners: ["alice"],
      author: "Alice",
      official: false,
      license: "MIT",
      side: "both",
      repo: "https://github.com/alice/hostmod",
      cover: null,
      needs_pc_access: false,
      versions: [
        {
          version: "0.0.1",
          mc: "26.4.1",
          released: "2026-12-24",
          caps: ["Fs"],
          needs_pc_access: false,
          layers: [
            { kind: "code", blake3: "e".repeat(64), size: 80, urls: ["https://github.com/alice/hostmod/releases/download/v0.0.1/hostmod.marrow"] },
          ],
        },
      ],
    };
    writeFileSync(join(regIn, "mods", "demo.json"), JSON.stringify(sampleMod), "utf8");
    writeFileSync(join(regIn, "mods", "voice.json"), JSON.stringify(voiceMod), "utf8");
    writeFileSync(join(regIn, "mods", "legacy.json"), JSON.stringify(legacyMod), "utf8");
    writeFileSync(join(regIn, "mods", "hostmod.json"), JSON.stringify(hostMod), "utf8");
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
    const emittedIdx = JSON.parse(readFileSync(join(out, "index.json"), "utf8"));
    const idxMod = emittedIdx.mods.find((m: any) => m.id === "demo");
    if (
      !idxMod ||
      JSON.stringify(idxMod.builds) !== JSON.stringify(["linux-x86_64"]) ||
      idxMod.sdk_schema_hash !== "0x8609CD4896C848AF" ||
      JSON.stringify(idxMod.sdk_schema_hashes) !== JSON.stringify(["0xCB01C6DB2DD78A1C"])
    ) {
      throw new Error(`index.json mod build summary mismatch: ${JSON.stringify(idxMod)}`);
    }
    const emittedVoice = JSON.parse(readFileSync(join(out, "mods", "voice.json"), "utf8"));
    const idxVoice = emittedIdx.mods.find((m: any) => m.id === "voice");
    const wantVoicePerms = ["Use your microphone", "Play sound", "On-screen UI"];
    if (
      emittedVoice.category !== "social" ||
      JSON.stringify(emittedVoice.permissions) !== JSON.stringify(wantVoicePerms) ||
      JSON.stringify(idxVoice?.permissions) !== JSON.stringify(wantVoicePerms) ||
      JSON.stringify(idxVoice?.caps) !== JSON.stringify(["Hud", "Audio", "Mic"])
    ) {
      throw new Error(`voice permissions not derived from caps: ${JSON.stringify({ emittedVoice, idxVoice })}`);
    }
    const emittedLegacy = JSON.parse(readFileSync(join(out, "mods", "legacy.json"), "utf8"));
    if (
      emittedLegacy.category !== "decoration" ||
      JSON.stringify(emittedLegacy.permissions) !== JSON.stringify(["Custom legacy label"])
    ) {
      throw new Error(`legacy permissions were not preserved: ${JSON.stringify(emittedLegacy)}`);
    }
    const emittedHost = JSON.parse(readFileSync(join(out, "mods", "hostmod.json"), "utf8"));
    const idxHost = emittedIdx.mods.find((m: any) => m.id === "hostmod");
    if (!emittedHost.needs_pc_access || !idxHost?.needs_pc_access) {
      throw new Error("host capability Fs did not set needs_pc_access=true");
    }
    for (const cat of ["tech", "visuals", "utility", "library", "social", "world", "gameplay", "decoration"]) {
      if (!(MOD_CATEGORIES as readonly string[]).includes(cat)) {
        throw new Error(`missing category ${cat} in MOD_CATEGORIES`);
      }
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

const CLOT_PREFIX = "clot-";

function versionBuildSummary(verObj: any): {
  builds: string[];
  sdk_schema_hash: string | null;
  sdk_schema_hashes: string[];
} {
  if (!verObj || !Array.isArray(verObj.layers)) {
    return { builds: [], sdk_schema_hash: null, sdk_schema_hashes: [] };
  }
  const targets = new Set<string>();
  const hashes = new Set<string>();
  const verHash = typeof verObj.sdk_schema_hash === "string" && verObj.sdk_schema_hash.length > 0
    ? verObj.sdk_schema_hash
    : null;
  for (const layer of verObj.layers) {
    if (typeof layer?.kind === "string" && layer.kind.startsWith(CLOT_PREFIX)) {
      const target = layer.kind.slice(CLOT_PREFIX.length);
      if (target.length > 0) targets.add(target);
      const eff = typeof layer.sdk_schema_hash === "string" && layer.sdk_schema_hash.length > 0
        ? layer.sdk_schema_hash
        : verHash;
      if (eff) hashes.add(eff);
    }
  }
  const sortedHashes = [...hashes].sort();
  return {
    builds: [...targets].sort(),
    sdk_schema_hash: verHash ?? sortedHashes[0] ?? null,
    sdk_schema_hashes: sortedHashes,
  };
}

const useExternal = Boolean(REGISTRY_DIR && existsSync(join(REGISTRY_DIR, "mods")));

function normalizeModEntry(m: any): any {
  const latestVer = latestNonYanked(m.versions);
  const latestObj = (m.versions ?? []).find((v: any) => v?.version === latestVer);
  const latestCaps = Array.isArray(latestObj?.caps)
    ? latestObj.caps.filter((c: unknown): c is string => typeof c === "string")
    : undefined;
  const permissions = resolveRegistryPermissions(latestCaps, m.permissions);
  const needsPcAccess = Boolean(
    m.needs_pc_access || latestObj?.needs_pc_access || (latestCaps && hasHostCaps(latestCaps))
  );
  return {
    ...m,
    permissions,
    needs_pc_access: needsPcAccess,
  };
}

const mods: any[] = (
  useExternal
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
        side: m.side === "Client only" ? "client" : m.side === "Server only" ? "server" : "both",
        repo: m.repoUrl,
        ...(m.upstream ? { upstream: m.upstream } : {}),
        cover: absMedia(m.cover?.src),
        permissions: [...m.permissions],
        needs_pc_access: m.needsPcAccess,
        versions: [],
      }))
).map(normalizeModEntry);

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
  blood: "0.0.22",
  marrow_abi: 4,
  bmod_abi: 4,
  host_abi: 1,
  net_abi: 1,
  sdk_version: 3,
  sdk_schema_hash: "0xA4A286F2EE2BEE32",
  sdk_op_counts: [17, 12, 3, 4, 4, 54, 25, 37, 32, 5, 6, 5, 4, 6, 5, 2],
  compatible_sdk_schema_hashes: [
    "0x33065381A59280E0",
    "0xA6D59BC456BDCE2C",
    "0x401F8E54D26B0023",
    "0xF500312FC3B2E8B3",
    "0x73FD4470146AB7CD",
    "0x664D7325EBF454C9",
    "0xFC0840D14B39C34D",
    "0xF774DC41F9F40B9D",
    "0x0779CE308668042A",
    "0xF76265F7C7C80850",
    "0x68FAC8E77D66F1F1",
    "0x6C6BDB50FDEA1EA3",
    "0x57A83DF823EDF11F",
    "0x445ABFAD2B0A9CFA",
    "0x0E35FF827C5260FD",
    "0xD4CB3CDF305D6FB0",
    "0xB0DCC11B2FC9317A",
    "0xADA51886094E9D5D",
  ],
  latest: { stable: "0.3.6" },
  tracks: { latest: CATALOG_MC_VERSION, lts: null },
  releases: [
    {
      tag: "v0.3.6",
      version: "0.3.6",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.22",
      jdk: 25,
      marrow_abi: 4,
      bmod_abi: 4,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0xA4A286F2EE2BEE32",
      sdk_op_counts: [17, 12, 3, 4, 4, 54, 25, 37, 32, 5, 6, 5, 4, 6, 5, 2],
      compatible_sdk_schema_hashes: [
        "0x33065381A59280E0",
        "0xA6D59BC456BDCE2C",
        "0x401F8E54D26B0023",
        "0xF500312FC3B2E8B3",
        "0x73FD4470146AB7CD",
        "0x664D7325EBF454C9",
        "0xFC0840D14B39C34D",
        "0xF774DC41F9F40B9D",
        "0x0779CE308668042A",
        "0xF76265F7C7C80850",
        "0x68FAC8E77D66F1F1",
        "0x6C6BDB50FDEA1EA3",
        "0x57A83DF823EDF11F",
        "0x445ABFAD2B0A9CFA",
        "0x0E35FF827C5260FD",
        "0xD4CB3CDF305D6FB0",
        "0xB0DCC11B2FC9317A",
        "0xADA51886094E9D5D",
      ],
      released: "2026-12-25",
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.6",
    },
    {
      tag: "v0.3.5",
      version: "0.3.5",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.22",
      jdk: 25,
      marrow_abi: 4,
      bmod_abi: 4,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0x57A83DF823EDF11F",
      sdk_op_counts: [17, 12, 3, 4, 4, 43, 24, 24, 30, 5, 5, 3, 4, 5, 5],
      compatible_sdk_schema_hashes: [
        "0x445ABFAD2B0A9CFA",
        "0x0E35FF827C5260FD",
        "0xD4CB3CDF305D6FB0",
        "0xB0DCC11B2FC9317A",
        "0xADA51886094E9D5D",
      ],
      released: "2026-12-24",
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.5",
    },
    {
      tag: "v0.3.4",
      version: "0.3.4",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.22",
      jdk: 25,
      marrow_abi: 4,
      bmod_abi: 4,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0xB0DCC11B2FC9317A",
      sdk_op_counts: [17, 12, 3, 4, 4, 43, 24, 20, 30, 5, 5, 3, 4],
      released: "2026-12-24",
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.4",
    },
    {
      tag: "v0.3.3",
      version: "0.3.3",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.22",
      jdk: 25,
      marrow_abi: 3,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0x8609CD4896C848AF",
      released: "2026-12-24",
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.3",
    },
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

interface ChangelogGroup {
  heading: string;
  items: string[];
}

interface ChangelogSection {
  heading: string;
  items: string[];
  groups: ChangelogGroup[];
}

interface ChangelogEntry {
  id: string;
  legacyAnchor: string;
  date: string;
  tag: string | null;
  title: string;
  intro: string[];
  sections: ChangelogSection[];
  compareUrl: string | null;
}

function slugify(s: string): string {
  return s.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "");
}

function parseChangelog(changelogPath: string): ChangelogEntry[] {
  if (!existsSync(changelogPath)) return [];
  const lines = readFileSync(changelogPath, "utf8").replace(/\r\n/g, "\n").split("\n");
  const entries: ChangelogEntry[] = [];
  let cur: ChangelogEntry | null = null;
  let sec: ChangelogSection | null = null;
  let grp: ChangelogGroup | null = null;

  for (const rawLine of lines) {
    const line = rawLine.trimEnd();
    const h2 = line.match(/^##\s+(\d{4}-\d{2}-\d{2})\s+(.+)$/);
    if (h2) {
      const date = h2[1];
      const title = h2[2].trim();
      const tagMatch = title.match(/^(v\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?)(?:\s|:|$)/);
      const tag = tagMatch ? tagMatch[1] : null;
      const legacyAnchor = slugify(`${date}-${title}`);
      cur = {
        id: tag ?? legacyAnchor,
        legacyAnchor,
        date,
        tag,
        title,
        intro: [],
        sections: [],
        compareUrl: null,
      };
      entries.push(cur);
      sec = null;
      grp = null;
      continue;
    }
    if (!cur) continue;

    const h3 = line.match(/^###\s+(.+)$/);
    if (h3) {
      sec = { heading: h3[1].trim(), items: [], groups: [] };
      cur.sections.push(sec);
      grp = null;
      continue;
    }

    const h4 = line.match(/^####\s+(.+)$/);
    if (h4 && sec) {
      grp = { heading: h4[1].trim(), items: [] };
      sec.groups.push(grp);
      continue;
    }

    const cmp = line.match(/^\*\*Full Changelog\*\*:\s*(https:\/\/\S+)\s*$/i);
    if (cmp) {
      cur.compareUrl = cmp[1];
      continue;
    }

    if (line.startsWith("- ") && sec) {
      const text = line.slice(2).trim();
      if (grp) grp.items.push(text);
      else sec.items.push(text);
      continue;
    }

    const trimmed = line.trim();
    if (trimmed && !sec && !trimmed.startsWith("#")) {
      cur.intro.push(trimmed);
    }
  }
  return entries;
}

const changelogEntries = parseChangelog(resolve(SITE_DIR, "..", "CHANGELOG.md"));

const modById = new Map<string, any>(mods.map((m) => [m.id, m]));

function packBuilds(latestObj: any): string[] {
  const refs = Array.isArray(latestObj?.mods) ? latestObj.mods : [];
  if (refs.length === 0) return [];
  let common: Set<string> | null = null;
  for (const ref of refs) {
    const mod = modById.get(ref?.id);
    const verObj = (mod?.versions ?? []).find((v: any) => v?.version === ref?.version);
    const b = new Set(versionBuildSummary(verObj).builds);
    if (common === null) {
      common = b;
    } else {
      for (const t of [...common]) {
        if (!b.has(t)) common.delete(t);
      }
    }
    if (common.size === 0) return [];
  }
  return common ? [...common].sort() : [];
}

const index = {
  schema: 1,
  mc: runtime.mc ?? CATALOG_MC_VERSION,
  mods: mods.map((m) => {
    const latestVer = latestNonYanked(m.versions);
    const latestObj = (m.versions ?? []).find((v: any) => v.version === latestVer);
    const summary = versionBuildSummary(latestObj);
    return {
      id: m.id,
      name: m.name,
      summary: m.summary,
      category: m.category,
      author: m.author,
      official: Boolean(m.official),
      side: m.side,
      license: m.license,
      cover: m.cover ?? null,
      ...(Array.isArray(latestObj?.caps) ? { caps: latestObj.caps } : {}),
      permissions: m.permissions,
      needs_pc_access: Boolean(m.needs_pc_access),
      latest: latestVer,
      builds: summary.builds,
      sdk_schema_hash: summary.sdk_schema_hash,
      sdk_schema_hashes: summary.sdk_schema_hashes,
    };
  }),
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
      builds: packBuilds(latestObj),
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
  `export const CHANGELOG_ENTRIES = ${JSON.stringify(changelogEntries)} as const;`,
  "",
].join("\n");
writeFileSync(GEN_TS_PATH, genTs, "utf8");

const indexBytes = Buffer.byteLength(JSON.stringify(index), "utf8");
console.log(
  `[gen_registry] source=${useExternal ? REGISTRY_DIR : "catalogSeed.ts"} mods=${mods.length} packs=${packs.length} shaders=${shaders.length} index=${indexBytes}B total=${totalBytes}B`
);