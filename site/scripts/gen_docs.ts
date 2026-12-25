#!/usr/bin/env bun
// Generates compact lazy-loading API artifacts via `marrow docs --root . --json --site-schema`
// (plus workspace package metadata and DAG edges parsed directly from ../workspace.blood and package.blood):
//   - src/generated/apiManifest.ts          (inline manifest + marrow SDK seed for zero-waterfall /api SSR)
//   - public/data/api/pkg/<pkg>.json        (static per-package symbol chunks, copied into dist/ by Vite)
//   - public/data/api/search-index.json     (compact lazy [pkg, kind, name, sigShort] tuple index)
//   - src/generated/docs.ts                 (the guides in content/docs: slug, title, group, summary)
//   - src/generated/receipts.ts             (compact benchmark summary from ../tests/bench/receipts/*.json)
import { mkdir, readdir, rm } from "node:fs/promises";
import { join, resolve } from "node:path";

export type ApiKind = "service" | "fn" | "struct" | "enum" | "const";

const ALL_KINDS: readonly ApiKind[] = ["service", "fn", "struct", "enum", "const"];

export interface ApiMethod {
  name: string;
  signature: string;
  doc: string;
  needs: string[];
  fails: string[];
}

export interface ApiItem {
  id: string;
  pkg: string;
  namespace: string;
  tier: number;
  kind: ApiKind;
  name: string;
  signature: string;
  doc: string;
  attrs: string[];
  needs: string[];
  fails: string[];
  methods?: ApiMethod[];
  methodCount?: number;
  fields?: { name: string; type: string; doc?: string }[];
  variants?: { name: string; doc?: string }[];
  file: string;
  line: number;
  origin: "source" | "seeded";
}

export interface TierMeta {
  tier: number;
  short: string;
  label: string;
  desc: string;
}

export interface PkgStat {
  pkg: string;
  path: string;
  dir: string;
  tier: number;
  summary: string;
  itemCount: number;
  count: number;
  kinds: Record<ApiKind, number>;
  deps: string[];
  usedBy: string[];
  origin: "source" | "seeded";
  chunkUrl: string;
}

export type ApiSearchTuple = [pkg: string, kind: ApiKind, name: string, sigShort: string];

interface RawPkgStat {
  pkg: string;
  dir: string;
  tier: number;
  summary: string;
  count: number;
  origin?: "source" | "seeded";
}

interface DocsPayload {
  count: number;
  packages: RawPkgStat[];
  items: ApiItem[];
}

const SITE_DIR = resolve(import.meta.dir, "..");
const REPO_DIR = resolve(SITE_DIR, "..");
const OUT_DIR = join(SITE_DIR, "src", "generated");
const PUBLIC_API_DIR = join(SITE_DIR, "public", "data", "api");
const PUBLIC_PKG_DIR = join(PUBLIC_API_DIR, "pkg");
const WORKSPACE_FILE = join(REPO_DIR, "workspace.blood");
const CHECK_FILE = join(REPO_DIR, "cli", "cmd_new_check.blood");
const MARROW_BIN = process.env.MARROW_BIN || "marrow";

const TIER_META: readonly TierMeta[] = [
  {
    tier: 0,
    short: "Bedrock",
    label: "Universal Bedrock",
    desc: "Zero-dependency primitives and zero-allocation helpers (caps: [], deps: []).",
  },
  {
    tier: 1,
    short: "Core",
    label: "OS Shim, Core Codecs & Algebra",
    desc: "Wire codecs, math, imaging, NBT, compression, config, text, and pure-Blood RHI contracts.",
  },
  {
    tier: 2,
    short: "Foundations",
    label: "Engine, Compiler & Game Foundations",
    desc: "Content, manifests, append-only vtable ABI, GLSL pass graphs, components, and datapacks.",
  },
  {
    tier: 3,
    short: "SDK & GPU",
    label: "SDK, GPU & World Pipelines",
    desc: "The 17-service capability-split mod SDK v3, GPU helpers, world mirrors, spatial pools, and worldgen.",
  },
  {
    tier: 4,
    short: "UI",
    label: "Immediate-Mode UI Kernel",
    desc: "Integer-snapped UI kernel emitting semantic trees for native Minecraft rendering.",
  },
  {
    tier: 5,
    short: "Kits & CLI",
    label: "Widget Kits, Agent & CLI",
    desc: "Vanilla and studio widget kits, headless automation agent, and the marrow CLI.",
  },
  {
    tier: 6,
    short: "Mods",
    label: "Standalone Mods & Examples",
    desc: "First-party mods, clean-room ports, Vessel performance modules, and starter examples.",
  },
  {
    tier: 7,
    short: "Runtime",
    label: "Generic Runtime Loader",
    desc: "Shared native runtime library linked with the vanilla JVM bridge.",
  },
];

// Fallback tier map mirroring cli/cmd_new_check.blood::package_tier when parsing fails or a pkg is absent.
const FALLBACK_TIERS: Record<string, number> = {
  prim: 0,
  wire: 1,
  pack: 1,
  math: 1,
  image: 1,
  sys: 1,
  resource: 1,
  graph: 1,
  thermo: 1,
  nbt: 1,
  text: 1,
  cmd: 1,
  semver: 1,
  audio: 1,
  font: 1,
  zip: 1,
  input: 1,
  expr: 1,
  theme: 1,
  http: 1,
  bcfg: 1,
  gl_api: 1,
  rhi: 1,
  manifest: 2,
  save: 2,
  craft: 2,
  layout: 2,
  mesh: 2,
  content: 2,
  combat: 2,
  ai: 2,
  net: 2,
  noise: 2,
  anim: 2,
  schematic: 2,
  particle: 2,
  diag: 2,
  portal: 2,
  chunk: 2,
  video: 2,
  launcher: 2,
  mappings: 2,
  abi_vtable: 2,
  patch: 2,
  glsl: 2,
  component: 2,
  datapack: 2,
  marrow: 3,
  storage: 3,
  progress: 3,
  worldgen: 3,
  bot: 3,
  importer: 3,
  gpu: 3,
  world_mirror: 3,
  world_pool: 3,
  ui: 4,
  agent: 5,
  kit_studio: 5,
  kit_vanilla: 5,
  cli: 5,
  runtime: 7,
};

function numOrNull(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

function nonNegNumOrNull(value: unknown): number | null {
  const n = numOrNull(value);
  return n !== null && n >= 0 ? (n === 0 ? 0 : n) : null;
}

function strOrNull(value: unknown): string | null {
  return typeof value === "string" ? value : null;
}

function boolOrNull(value: unknown): boolean | null {
  return typeof value === "boolean" ? value : null;
}

function stripLineComments(raw: string): string {
  let out = "";
  let inStr = false;
  let escaped = false;
  for (let i = 0; i < raw.length; i++) {
    const ch = raw[i];
    if (inStr) {
      out += ch;
      if (escaped) escaped = false;
      else if (ch === "\\") escaped = true;
      else if (ch === '"') inStr = false;
      continue;
    }
    if (ch === '"') {
      inStr = true;
      out += ch;
      continue;
    }
    if (ch === "/" && raw[i + 1] === "/") {
      while (i < raw.length && raw[i] !== "\n") i++;
      if (i < raw.length) out += "\n";
      continue;
    }
    out += ch;
  }
  return out;
}

function extractBalanced(text: string, openIdx: number, openCh: string, closeCh: string): string {
  let depth = 0;
  let inStr = false;
  let escaped = false;
  for (let i = openIdx; i < text.length; i++) {
    const ch = text[i];
    if (inStr) {
      if (escaped) escaped = false;
      else if (ch === "\\") escaped = true;
      else if (ch === '"') inStr = false;
      continue;
    }
    if (ch === '"') inStr = true;
    else if (ch === openCh) depth++;
    else if (ch === closeCh) {
      depth--;
      if (depth === 0) return text.slice(openIdx + 1, i);
    }
  }
  return "";
}

function isIdentChar(ch: string | undefined): boolean {
  return ch !== undefined && /[A-Za-z0-9_]/.test(ch);
}

function parseWorkspaceMembers(raw: string): string[] {
  const clean = stripLineComments(raw);
  const block = clean.match(/members\s*:\s*\[([\s\S]*?)\]/);
  if (!block) {
    throw new Error(`Could not find \`members: [...]\` in ${WORKSPACE_FILE}.`);
  }
  const members = [...block[1].matchAll(/"([^"]+)"/g)].map((m) => m[1]);
  if (members.length === 0) {
    throw new Error(`No workspace members found in ${WORKSPACE_FILE}.`);
  }
  return members;
}

function parsePackageBlood(raw: string, fallbackName: string): { name: string; deps: string[] } {
  const clean = stripLineComments(raw);
  let name = fallbackName;
  const deps: string[] = [];
  let braceDepth = 0;
  let inStr = false;
  let escaped = false;

  for (let i = 0; i < clean.length; i++) {
    const ch = clean[i];
    if (inStr) {
      if (escaped) escaped = false;
      else if (ch === "\\") escaped = true;
      else if (ch === '"') inStr = false;
      continue;
    }
    if (ch === '"') {
      inStr = true;
      continue;
    }
    if (ch === "{") {
      braceDepth++;
      continue;
    }
    if (ch === "}") {
      braceDepth--;
      continue;
    }
    if (braceDepth !== 1) continue;

    if (clean.startsWith("name", i) && !isIdentChar(clean[i - 1]) && !isIdentChar(clean[i + 4])) {
      let j = i + 4;
      while (j < clean.length && /\s/.test(clean[j])) j++;
      if (clean[j] === ":") {
        j++;
        while (j < clean.length && /\s/.test(clean[j])) j++;
        if (clean[j] === '"') {
          let end = j + 1;
          while (end < clean.length && clean[end] !== '"') {
            if (clean[end] === "\\") end++;
            end++;
          }
          name = clean.slice(j + 1, end);
        }
      }
      continue;
    }

    if (clean.startsWith("deps", i) && !isIdentChar(clean[i - 1]) && !isIdentChar(clean[i + 4])) {
      let j = i + 4;
      while (j < clean.length && /\s/.test(clean[j])) j++;
      if (clean[j] !== ":") continue;
      j++;
      while (j < clean.length && /\s/.test(clean[j])) j++;
      if (clean[j] !== "[") continue;
      const body = extractBalanced(clean, j, "[", "]");
      for (const m of body.matchAll(/Dep\s*\{/g)) {
        const openIdx = (m.index ?? 0) + m[0].length - 1;
        const depBody = extractBalanced(body, openIdx, "{", "}");
        const depName = depBody.match(/\bname\s*:\s*"([^"]+)"/)?.[1];
        if (depName && !deps.includes(depName)) {
          deps.push(depName);
        }
      }
    }
  }

  return { name, deps };
}

async function loadTierMapFromCli(): Promise<Map<string, number>> {
  const map = new Map<string, number>(Object.entries(FALLBACK_TIERS));
  const file = Bun.file(CHECK_FILE);
  if (!(await file.exists())) return map;
  const raw = stripLineComments(await file.text());
  const fnIdx = raw.indexOf("fn package_tier");
  if (fnIdx < 0) return map;
  const braceIdx = raw.indexOf("{", fnIdx);
  if (braceIdx < 0) return map;
  const body = extractBalanced(raw, braceIdx, "{", "}");
  // Parse `if`/`else if` branches ending in `.Some(Nu32)`.
  const branchRe = /(?:else\s+)?if\s+([\s\S]*?)\{\s*\.Some\((\d+)u32\)\s*\}/g;
  for (const m of body.matchAll(branchRe)) {
    const cond = m[1];
    const tier = Number(m[2]);
    if (!Number.isInteger(tier) || tier < 0 || tier > 7) continue;
    for (const nm of cond.matchAll(/name\s*==\s*"([^"]+)"/g)) {
      map.set(nm[1], tier);
    }
  }
  return map;
}

function sanitizeSummary(raw: string): string {
  const collapsed = raw
    .replace(/\u2014/g, " - ")
    .replace(/\u2013/g, "-")
    .replace(/\s+/g, " ")
    .trim();
  if (!collapsed) return "";
  if (collapsed.length <= 220) return collapsed;
  const sentenceEnd = collapsed.indexOf(". ", 60);
  if (sentenceEnd > 0 && sentenceEnd <= 219) {
    return collapsed.slice(0, sentenceEnd + 1);
  }
  return collapsed.slice(0, 217).trimEnd() + "...";
}

function extractTopCommentParagraph(raw: string): string {
  const lines = raw.split(/\r?\n/);
  const collected: string[] = [];
  let started = false;
  for (const line of lines) {
    const trimmed = line.trim();
    if (!started) {
      if (trimmed === "" || trimmed.startsWith("namespace ")) continue;
      if (trimmed.startsWith("///")) break;
      if (trimmed.startsWith("//")) {
        const body = trimmed.slice(2).trim();
        if (body) {
          started = true;
          collected.push(body);
        }
        continue;
      }
      break;
    } else {
      if (trimmed.startsWith("//") && !trimmed.startsWith("///")) {
        const body = trimmed.slice(2).trim();
        if (!body) break;
        collected.push(body);
      } else {
        break;
      }
    }
  }
  return sanitizeSummary(collected.join(" "));
}

async function resolveFallbackSummary(pkgDirAbs: string, pkgName: string, isMod: boolean): Promise<string> {
  const preferred = isMod
    ? ["marrow.blood", "lib.blood", "main.blood", `${pkgName}.blood`]
    : ["lib.blood", "main.blood", `${pkgName}.blood`, "marrow.blood"];

  for (const fileName of preferred) {
    const f = Bun.file(join(pkgDirAbs, fileName));
    if (await f.exists()) {
      const summary = extractTopCommentParagraph(await f.text());
      if (summary) return summary;
    }
  }

  try {
    const entries = await readdir(pkgDirAbs);
    const bloodFiles = entries
      .filter((e) => e.endsWith(".blood") && !preferred.includes(e) && e !== "package.blood" && !e.includes("test"))
      .sort((a, b) => {
        // Prefer core implementation files over generated/builtin tables.
        const aBuiltin = a.startsWith("builtin") ? 1 : 0;
        const bBuiltin = b.startsWith("builtin") ? 1 : 0;
        if (aBuiltin !== bBuiltin) return aBuiltin - bBuiltin;
        return a.localeCompare(b);
      });
    for (const fileName of bloodFiles) {
      const summary = extractTopCommentParagraph(await Bun.file(join(pkgDirAbs, fileName)).text());
      if (summary) return summary;
    }
  } catch {
    // Ignore unreadable directory.
  }

  // Last resort: marrow.blood display name or package name.
  const manifestFile = Bun.file(join(pkgDirAbs, "marrow.blood"));
  if (await manifestFile.exists()) {
    const name = (await manifestFile.text()).match(/\bname\s*:\s*"([^"]+)"/)?.[1];
    if (name) return sanitizeSummary(`${name} package for Marrow.`);
  }
  return `Marrow workspace package ${pkgName}.`;
}

async function loadWorkspaceMembers(): Promise<string[]> {
  const file = Bun.file(WORKSPACE_FILE);
  if (!(await file.exists())) {
    throw new Error(`Missing workspace manifest: ${WORKSPACE_FILE}`);
  }
  return parseWorkspaceMembers(await file.text());
}

async function loadDocsFromCli(): Promise<DocsPayload> {
  let proc: ReturnType<typeof Bun.spawn>;
  try {
    proc = Bun.spawn([MARROW_BIN, "docs", "--root", ".", "--json", "--site-schema"], {
      cwd: REPO_DIR,
      stdout: "pipe",
      stderr: "pipe",
    });
  } catch (err) {
    throw new Error(
      `Failed to spawn \`${MARROW_BIN}\` for API docs generation. Ensure \`marrow\` is on PATH or set MARROW_BIN. (${String(err)})`
    );
  }

  const [stdout, stderr, exitCode] = await Promise.all([
    new Response(proc.stdout as ReadableStream<Uint8Array>).text(),
    new Response(proc.stderr as ReadableStream<Uint8Array>).text(),
    proc.exited,
  ]);

  if (exitCode !== 0) {
    const detail = stderr.trim() || stdout.trim();
    throw new Error(`\`${MARROW_BIN} docs\` exited with code ${exitCode}${detail ? `: ${detail}` : ""}`);
  }

  const parsed = JSON.parse(stdout) as Partial<DocsPayload>;
  if (!Array.isArray(parsed.packages) || !Array.isArray(parsed.items)) {
    throw new Error(`Unexpected JSON payload from \`${MARROW_BIN} docs --root . --json --site-schema\`.`);
  }
  return {
    count: parsed.items.length,
    packages: parsed.packages,
    items: parsed.items,
  };
}

function artifactBytes(entry: Record<string, any> | undefined): number | null {
  if (!entry) return null;
  if (entry.status && entry.status !== "measured") return null;
  return numOrNull(entry.bytes);
}

function emptyKindCounts(): Record<ApiKind, number> {
  return { service: 0, fn: 0, struct: 0, enum: 0, const: 0 };
}

function truncateSig(sig: string, maxLen = 104): string {
  const oneLine = sig.replace(/\s+/g, " ").trim();
  if (oneLine.length <= maxLen) return oneLine;
  return oneLine.slice(0, maxLen - 3).trimEnd() + "...";
}

interface DocPage {
  slug: string;
  title: string;
  short: string;
  group: string;
  summary: string;
}

/** The pages in the docs sidebar (`content/docs/bloodline.md`), in order. */
async function loadDocPages(): Promise<DocPage[]> {
  const dir = join(SITE_DIR, "content", "docs");
  const pages: DocPage[] = [];
  let group = "";
  for (const line of (await Bun.file(join(dir, "bloodline.md")).text()).split(/\r?\n/)) {
    const heading = /^## (.+)$/.exec(line);
    if (heading) group = heading[1];
    const item = /^\s*- \[(.+)\]\(([a-z0-9-]+)\.md\)$/.exec(line);
    if (!item || item[2] === "index") continue;
    const text = await Bun.file(join(dir, `${item[2]}.md`)).text();
    const frontmatter = /^---\r?\n([\s\S]*?)\r?\n---/.exec(text)?.[1] ?? "";
    const field = (name: string) => {
      const value = new RegExp(`^${name}:[ \\t]*(.*?)[ \\t]*\\r?$`, "m").exec(frontmatter)?.[1] ?? "";
      return /^(["']).*\1$/.test(value) ? value.slice(1, -1) : value;
    };
    pages.push({ slug: item[2], title: field("title"), short: item[1], group, summary: field("description") });
  }
  if (pages.length === 0) throw new Error(`No pages listed in ${join(dir, "bloodline.md")}.`);
  return pages;
}

async function main() {
  const [workspaceMembers, payload, tierMap] = await Promise.all([
    loadWorkspaceMembers(),
    loadDocsFromCli(),
    loadTierMapFromCli(),
  ]);

  const packageCount = workspaceMembers.length;
  const rawPkgByDir = new Map<string, RawPkgStat>();
  const rawPkgByName = new Map<string, RawPkgStat>();
  for (const p of payload.packages) {
    const normDir = p.dir.replace(/\\/g, "/");
    rawPkgByDir.set(normDir, p);
    rawPkgByName.set(p.pkg, p);
  }

  const itemsByPkg = new Map<string, ApiItem[]>();
  const allItems: ApiItem[] = [];
  for (const item of payload.items) {
    const list = itemsByPkg.get(item.pkg) ?? [];
    list.push(item);
    itemsByPkg.set(item.pkg, list);
    allItems.push(item);
  }

  // Parse each workspace member's package.blood for canonical name & direct deps.
  const memberInfos = await Promise.all(
    workspaceMembers.map(async (rawDir) => {
      const dir = rawDir.replace(/\\/g, "/");
      const absDir = join(REPO_DIR, ...dir.split("/"));
      const fallbackName = dir.split("/").pop() ?? dir;
      const pbFile = Bun.file(join(absDir, "package.blood"));
      const parsed = (await pbFile.exists())
        ? parsePackageBlood(await pbFile.text(), fallbackName)
        : { name: fallbackName, deps: [] };
      const isMod = dir.startsWith("mods/") || dir.startsWith("examples/");
      const rawPkg = rawPkgByDir.get(dir) ?? rawPkgByName.get(parsed.name);
      const tier = tierMap.get(parsed.name) ?? (typeof rawPkg?.tier === "number" ? rawPkg.tier : isMod ? 6 : 6);
      let summary = sanitizeSummary(rawPkg?.summary ?? "");
      if (!summary) {
        summary = await resolveFallbackSummary(absDir, parsed.name, isMod);
      }
      return {
        pkg: parsed.name,
        dir,
        tier,
        summary,
        rawDeps: parsed.deps,
        origin: (rawPkg?.origin ?? "source") as "source" | "seeded",
      };
    })
  );

  const workspacePkgSet = new Set(memberInfos.map((m) => m.pkg));
  const usedByMap = new Map<string, string[]>();
  for (const m of memberInfos) {
    usedByMap.set(m.pkg, []);
  }
  for (const m of memberInfos) {
    for (const dep of m.rawDeps) {
      if (workspacePkgSet.has(dep) && dep !== m.pkg) {
        const list = usedByMap.get(dep)!;
        if (!list.includes(m.pkg)) list.push(m.pkg);
      }
    }
  }

  const tierCounts: number[] = [0, 0, 0, 0, 0, 0, 0, 0];
  const manifest: PkgStat[] = memberInfos.map((m) => {
    const pkgItems = itemsByPkg.get(m.pkg) ?? [];
    const kinds = emptyKindCounts();
    for (const it of pkgItems) {
      if (ALL_KINDS.includes(it.kind)) {
        kinds[it.kind]++;
      }
    }
    if (m.tier >= 0 && m.tier <= 7) tierCounts[m.tier]++;
    const deps = m.rawDeps.filter((d) => workspacePkgSet.has(d) && d !== m.pkg).sort((a, b) => a.localeCompare(b));
    const usedBy = (usedByMap.get(m.pkg) ?? []).sort((a, b) => a.localeCompare(b));
    return {
      pkg: m.pkg,
      path: m.dir,
      dir: m.dir,
      tier: m.tier,
      summary: m.summary,
      itemCount: pkgItems.length,
      count: pkgItems.length,
      kinds,
      deps,
      usedBy,
      origin: m.origin,
      chunkUrl: `/data/api/pkg/${encodeURIComponent(m.pkg)}.json`,
    };
  });

  manifest.sort((a, b) => a.tier - b.tier || a.pkg.localeCompare(b.pkg));

  const pkgTierByName = new Map(manifest.map((p) => [p.pkg, p.tier]));
  for (const it of allItems) {
    const canonicalTier = pkgTierByName.get(it.pkg);
    if (canonicalTier !== undefined) it.tier = canonicalTier;
  }

  // Seed only the initial visible slice of the marrow SDK (with preview methods capped at 6)
  // so /api/ SSR and first navigation stay tiny; the full package loads on demand from marrow.json.
  const MARROW_SEED_LIMIT = 20;
  const MARROW_SEED_METHOD_LIMIT = 6;
  const marrowAll = itemsByPkg.get("marrow") ?? [];
  let marrowSeedTrimmed = marrowAll.length > MARROW_SEED_LIMIT;
  const marrowSeed = marrowAll.slice(0, MARROW_SEED_LIMIT).map((it) => {
    if (it.methods && it.methods.length > MARROW_SEED_METHOD_LIMIT) {
      marrowSeedTrimmed = true;
      return {
        ...it,
        methodCount: it.methods.length,
        methods: it.methods.slice(0, MARROW_SEED_METHOD_LIMIT),
      };
    }
    return it;
  });
  const documentedPackageCount = manifest.filter((p) => p.itemCount > 0).length;

  // Build deterministic content hash over manifest counts, symbol signatures, and docs.
  const hasher = new Bun.CryptoHasher("sha256");
  hasher.update(JSON.stringify(manifest.map((m) => [m.pkg, m.tier, m.itemCount, m.deps, m.usedBy])));
  for (const it of allItems) {
    hasher.update(it.id);
    hasher.update("\0");
    hasher.update(it.signature);
    hasher.update("\0");
    hasher.update(it.doc);
    if (it.methods) {
      for (const m of it.methods) {
        hasher.update("\0");
        hasher.update(m.signature);
        hasher.update("\0");
        hasher.update(m.doc);
      }
    }
    hasher.update("\n");
  }
  const contentHash = hasher.digest("hex").slice(0, 16);

  // Build compact lazy search-index tuples: [pkg, kind, name, sigShort].
  const searchIndex: ApiSearchTuple[] = [];
  for (const pkg of manifest) {
    const list = itemsByPkg.get(pkg.pkg) ?? [];
    for (const it of list) {
      searchIndex.push([it.pkg, it.kind, it.name, truncateSig(it.signature)]);
    }
  }

  // Write static per-package JSON chunks + lazy search index into site/public/data/api/.
  await rm(PUBLIC_PKG_DIR, { recursive: true, force: true });
  await mkdir(PUBLIC_PKG_DIR, { recursive: true });
  await Promise.all(
    manifest.map((pkg) => {
      const pkgItems = itemsByPkg.get(pkg.pkg) ?? [];
      const chunk = {
        pkg: pkg.pkg,
        path: pkg.path,
        tier: pkg.tier,
        itemCount: pkgItems.length,
        items: pkgItems,
      };
      return Bun.write(join(PUBLIC_PKG_DIR, `${pkg.pkg}.json`), JSON.stringify(chunk));
    })
  );
  await Bun.write(join(PUBLIC_API_DIR, "search-index.json"), JSON.stringify(searchIndex));

  // Scan optional hardware benchmark receipts and emit a compact summary.
  // Missing or unmeasured entries stay `null` or `"pending"` (never fabricated as 0).
  const receiptIndex: { file: string; type: string; generatedAt: string; status: string | null }[] = [];
  const byFile = new Map<string, Record<string, any>>();
  const receiptsDir = join(REPO_DIR, "tests", "bench", "receipts");
  try {
    const glob = new Bun.Glob("*.json");
    for await (const file of glob.scan({ cwd: receiptsDir })) {
      let parsed: Record<string, any>;
      try {
        const raw = await Bun.file(join(receiptsDir, file)).text();
        parsed = JSON.parse(raw) as Record<string, any>;
      } catch (err) {
        const detail = err instanceof Error ? err.message : String(err);
        console.warn(`[gen:docs] skipping unreadable or invalid receipt ${file}: ${detail}`);
        continue;
      }
      byFile.set(file, parsed);
      receiptIndex.push({
        file,
        type: String(parsed?.receipt_type ?? parsed?.schema_version ?? "unknown"),
        generatedAt: String(parsed?.generated_at ?? ""),
        status: strOrNull(parsed?.status),
      });
    }
  } catch {
    // No receipts directory yet.
  }
  receiptIndex.sort((a, b) => a.file.localeCompare(b.file));

  const m200 = byFile.get("marrow_200mod.json");
  const bs = byFile.get("bundle_sizes.json");
  // Reference parity targets matching cli/cmd_bench_audit.blood (BENCH_PARITY_*).
  const JAVA_10K_REF_TRANSFERRED = 62_970_000;
  const JAVA_10K_REF_CHECKSUM = "62670352";
  const j10kRaw = byFile.get("java_blockentity_10k.json");
  const j10kCfg = j10kRaw?.config as Record<string, any> | undefined;
  const j10kModes =
    j10kRaw?.modes && typeof j10kRaw.modes === "object"
      ? (j10kRaw.modes as Record<string, any>)
      : undefined;
  const j10kHashMap = j10kModes?.hashmap_blockentity as Record<string, any> | undefined;
  const j10kDirect = j10kModes?.direct_ref_oop as Record<string, any> | undefined;
  const matchesJava10kRef = (mode: Record<string, any> | undefined): boolean =>
    mode?.checksum === JAVA_10K_REF_CHECKSUM && mode?.total_transferred === JAVA_10K_REF_TRANSFERRED;
  const j10kValid =
    j10kRaw?.receipt_type === "java_blockentity_10k" &&
    j10kCfg?.topology === "demo_factory" &&
    j10kCfg?.node_count === 10_000 &&
    j10kCfg?.edge_count === 7_500 &&
    j10kCfg?.warmup_ticks === 200 &&
    j10kCfg?.measured_ticks === 1_000 &&
    j10kCfg?.seed === 0 &&
    j10kCfg?.checksum_parity_verified === true &&
    matchesJava10kRef(j10kHashMap) &&
    matchesJava10kRef(j10kDirect);
  const j10k = j10kValid ? j10kRaw : undefined;
  if (j10kRaw && !j10kValid) {
    console.warn(
      `[gen:docs] ignoring non-standard java_blockentity_10k.json (type=${String(j10kRaw.receipt_type ?? "unknown")}, nodes=${String(j10kCfg?.node_count ?? "null")}, edges=${String(j10kCfg?.edge_count ?? "null")}, warmup=${String(j10kCfg?.warmup_ticks ?? "null")}, ticks=${String(j10kCfg?.measured_ticks ?? "null")}, seed=${String(j10kCfg?.seed ?? "null")}, parity=${String(j10kCfg?.checksum_parity_verified ?? "null")}, hashmap=${String(j10kHashMap?.checksum ?? "null")}/${String(j10kHashMap?.total_transferred ?? "null")}, direct=${String(j10kDirect?.checksum ?? "null")}/${String(j10kDirect?.total_transferred ?? "null")}).`
    );
  }
  const ai = byFile.get("asset_import.json");
  const vp = byFile.get("vessel_ab_parity.json");

  const pack200 = m200?.synthetic_pack_200 as Record<string, any> | undefined;
  const pack200Measured = pack200?.status === "measured";
  const siphon = m200?.siphon_10k_soa as Record<string, any> | undefined;
  const siphonMeasured = siphon?.status === "measured";
  const toolchain = m200?.toolchain_baselines as Record<string, any> | undefined;
  const vpArms = Array.isArray(vp?.arms) ? (vp.arms as Record<string, any>[]) : [];

  const parseMc264Unshaded = (file: string) => {
    const doc = byFile.get(file);
    if (!doc || doc.schema_version !== "marrow.mc264_receipt/2") return null;
    const rawSuites =
      doc.suites && typeof doc.suites === "object" && !Array.isArray(doc.suites)
        ? (doc.suites as Record<string, any>)
        : {};
    const suites: Record<string, any> = {};
    let machineClean = 0;
    let machineTarget = 0;
    let armCount = 0;
    let measuredArmCount = 0;
    for (const [suiteId, rawSuite] of Object.entries(rawSuites)) {
      if (!rawSuite || typeof rawSuite !== "object") continue;
      const rawArms =
        rawSuite.arms && typeof rawSuite.arms === "object" && !Array.isArray(rawSuite.arms)
          ? (rawSuite.arms as Record<string, any>)
          : {};
      const arms: Record<string, any> = {};
      let sumClean = 0;
      let sumTarget = 0;
      for (const [armId, rawArm] of Object.entries(rawArms)) {
        if (!rawArm || typeof rawArm !== "object") continue;
        // blade uses `n`; adais, air, and vps use `n_clean` / `n_target`.
        const nClean = numOrNull(rawArm.n_clean) ?? numOrNull(rawArm.n) ?? 0;
        const nTarget = numOrNull(rawArm.n_target) ?? numOrNull(rawArm.n) ?? 0;
        sumClean += nClean;
        sumTarget += nTarget;
        armCount += 1;
        const med =
          nClean > 0 && rawArm.median_of_n && typeof rawArm.median_of_n === "object"
            ? (rawArm.median_of_n as Record<string, any>)
            : null;
        const avgFps = numOrNull(med?.avg_fps);
        if (nClean > 0 && avgFps !== null) measuredArmCount += 1;
        let vramAppMib: number | null = null;
        if (nClean > 0 && typeof rawArm.vram_mib === "number") {
          vramAppMib = numOrNull(rawArm.gpu_telemetry?.app_vram_delta_mib);
        } else if (nClean > 0 && rawArm.vram_mib && typeof rawArm.vram_mib === "object") {
          vramAppMib = numOrNull(rawArm.vram_mib.wddm_dedicated_mib);
        }
        const rawMae =
          rawArm.mae_vs_vanilla && typeof rawArm.mae_vs_vanilla === "object"
            ? (rawArm.mae_vs_vanilla as Record<string, any>)
            : null;
        const maeFull255 =
          numOrNull(rawMae?.full_mae_255) ?? numOrNull(rawMae?.full?.mae_255);
        const maeUpper255 =
          numOrNull(rawMae?.upper_mae_255) ?? numOrNull(rawMae?.upper_half?.mae_255);
        const rssPeakMib = numOrNull(med?.rss_mb_peak);
        const footprintPeakMib =
          numOrNull(med?.peak_footprint_mib_time_l) ?? numOrNull(med?.footprint_mb_peak);
        const entry: Record<string, number | null> = {
          nClean,
          nTarget,
          avgFps,
          medFps: numOrNull(med?.med_fps),
          p1LowFps: numOrNull(med?.p1_low_fps),
        };
        if (rssPeakMib !== null) entry.rssPeakMib = rssPeakMib;
        if (footprintPeakMib !== null) entry.footprintPeakMib = footprintPeakMib;
        if (vramAppMib !== null) entry.vramAppMib = vramAppMib;
        if (maeFull255 !== null) entry.maeFull255 = maeFull255;
        if (maeUpper255 !== null) entry.maeUpper255 = maeUpper255;
        arms[armId] = entry;
      }
      const cleanTrials = numOrNull(rawSuite.clean_trials_completed) ?? sumClean;
      const targetTrials = numOrNull(rawSuite.target_trials_total) ?? sumTarget;
      machineClean += cleanTrials;
      machineTarget += targetTrials;
      // Skip 0-clean pending suites in the emitted bundle (counts remain in machine totals).
      if (cleanTrials === 0) continue;
      const status =
        strOrNull(rawSuite.status) ??
        (targetTrials > 0 && cleanTrials >= targetTrials ? "complete" : "partial");
      suites[suiteId] = { status, cleanTrials, targetTrials, arms };
    }
    return {
      file,
      status: strOrNull(doc.status) ?? "pending",
      repoHead: strOrNull(doc.repo_head)?.slice(0, 8) ?? null,
      vesselHead: strOrNull(doc.vessel_head)?.slice(0, 7) ?? null,
      cleanTrials: machineClean,
      targetTrials: machineTarget,
      armCount,
      measuredArmCount,
      suites,
    };
  };

  const mc264Unshaded = {
    adais: parseMc264Unshaded("mc264_adais_1080p.json"),
    blade: parseMc264Unshaded("mc264_blade_1080p.json"),
    air: parseMc264Unshaded("mc264_air_720p.json"),
    vps: parseMc264Unshaded("mc264_vps_360p.json"),
  };

  const mc264Machines = Object.values(mc264Unshaded).filter(
    (m): m is NonNullable<typeof m> => m !== null
  );
  const mc264ArmCount = mc264Machines.reduce((acc, m) => acc + m.armCount, 0);
  const mc264MeasuredArmCount = mc264Machines.reduce((acc, m) => acc + m.measuredArmCount, 0);
  const mc264AllComplete =
    mc264Machines.length === 4 && mc264Machines.every((m) => m.status === "complete");

  const receiptSummary = {
    count: receiptIndex.length,
    packageCount,
    files: receiptIndex,
    marrow200: pack200
      ? {
          status: String(pack200.status ?? "pending"),
          modCount: numOrNull(pack200.mod_count),
          fuseColdMs: pack200Measured ? numOrNull(pack200.fuse_cold_ms) : null,
          fuseIncrementalMs: pack200Measured ? numOrNull(pack200.fuse_incremental_ms) : null,
          warmBootUs: pack200Measured ? numOrNull(pack200.warm_boot_us) : null,
          coldBootUs: pack200Measured ? numOrNull(pack200.cold_boot_us) : null,
          clotMmapUs: pack200Measured ? numOrNull(pack200.clot_mmap_us) : null,
          clotMmapWarmUs: pack200Measured ? numOrNull(pack200.clot_mmap_warm_us) : null,
          clotVerifyHeaderUs: pack200Measured ? numOrNull(pack200.clot_verify_header_us) : null,
          clotVerifyBlake3Us: pack200Measured ? numOrNull(pack200.clot_verify_blake3_us) : null,
          clotBytes: pack200Measured ? numOrNull(pack200.clot_bytes) : null,
          assetLookupNs: pack200Measured ? numOrNull(pack200.asset_lookup_ns) : null,
          dllBytes: pack200Measured ? numOrNull(pack200.dll_bytes) : null,
          dispatch200Ns: pack200Measured ? numOrNull(pack200.dispatch_200_mods_ns) : null,
        }
      : null,
    toolchainBaselines: toolchain
      ? {
          sourceStatus: strOrNull(toolchain.source_status) ?? "pending",
          dllBuildColdS: numOrNull(toolchain.dll_build_cold_s),
          dllBuildIncrementalDevMs: numOrNull(toolchain.dll_build_incremental_dev_ms),
        }
      : null,
    loaders: bs?.loaders
      ? {
          fabricBytes: numOrNull(bs.loaders.fabric_0_19_3?.runtime_libraries_bytes),
          fabricPlusApiBytes: numOrNull(bs.representative_stacks?.fabric_0_19_3_plus_api_bytes),
          cleanroomBytes: numOrNull(bs.loaders.cleanroom_0_6_11_alpha?.core_jar_bytes),
          neoforgeBytes: numOrNull(bs.loaders.neoforge_21_1_250?.runtime_plus_universal_bytes),
        }
      : null,
    marrowArtifacts: bs?.marrow_artifacts
      ? {
          marrowExeBytes: artifactBytes(bs.marrow_artifacts.marrow_exe),
          marrowDllBytes: artifactBytes(bs.marrow_artifacts.marrow_dll),
          marrowBridgeJarBytes: artifactBytes(bs.marrow_artifacts.marrow_bridge_jar),
          marrowAgentJarBytes: artifactBytes(bs.marrow_artifacts.marrow_agent_jar),
          libmarrowDylibStatus: strOrNull(bs.marrow_artifacts.libmarrow_dylib?.status) ?? "pending_build",
          libmarrowDylibBytes: artifactBytes(bs.marrow_artifacts.libmarrow_dylib),
          packClotStatus: strOrNull(bs.marrow_artifacts.pack_clot?.status) ?? "pending_build",
          packClotBytes: artifactBytes(bs.marrow_artifacts.pack_clot),
          runtimeCoreWinBytes: numOrNull(bs.marrow_artifacts.runtime_core_win_bytes),
          runtimePlusClotWinBytes: numOrNull(bs.marrow_artifacts.runtime_plus_clot_win_bytes),
        }
      : null,
    comparisons: bs?.comparisons
      ? {
          fabricLoaderPlusApiOverMarrowCore: numOrNull(bs.comparisons.fabric_loader_plus_api_over_marrow_core),
          neoforgeLoaderOverMarrowCore: numOrNull(bs.comparisons.neoforge_loader_over_marrow_core),
          fabricShaderStackOverMarrowPlusClot: numOrNull(bs.comparisons.fabric_shader_stack_over_marrow_plus_clot),
          neoforgeShaderStackOverMarrowPlusClot: numOrNull(bs.comparisons.neoforge_shader_stack_over_marrow_plus_clot),
        }
      : null,
    java10k: j10k
      ? {
          avgUs: nonNegNumOrNull(j10kHashMap?.avg_us_per_tick),
          p95Us: nonNegNumOrNull(j10kHashMap?.p95_us),
          directRefAvgUs: nonNegNumOrNull(j10kDirect?.avg_us_per_tick),
          bytesAllocatedPerTick: numOrNull(j10kHashMap?.bytes_allocated_per_tick),
        }
      : null,
    siphon10k: siphon
      ? {
          status: String(siphon.status ?? "pending"),
          nodeCount: numOrNull(siphon.node_count),
          edgeCount: numOrNull(siphon.edge_count),
          avgUs: siphonMeasured ? numOrNull(siphon.avg_us_per_tick) : null,
          bytesAllocated: siphonMeasured ? numOrNull(siphon.bytes_allocated) : null,
          nodesPerSec: siphonMeasured ? numOrNull(siphon.nodes_per_sec) : null,
          checksum: siphonMeasured ? numOrNull(siphon.checksum) : null,
        }
      : null,
    assetImport: ai?.totals
      ? {
          archiveCount: numOrNull(ai.totals.archive_count),
          includedTextures: numOrNull(ai.totals.import_included_textures),
          failedPngs: numOrNull(ai.totals.failed_pngs),
          includedTotal: numOrNull(ai.totals.included_total),
          totalEntries: numOrNull(ai.totals.total_entries),
          importMs: numOrNull(ai.totals.import_ms),
          clotBytes: numOrNull(ai.totals.clot_bytes),
          zipBytes: numOrNull(ai.totals.zip_bytes),
          allDigestsOk: boolOrNull(ai.totals.all_digests_ok),
        }
      : null,
    vesselParity:
      mc264Machines.length > 0
        ? {
            status: mc264AllComplete
              ? "complete"
              : mc264MeasuredArmCount > 0
                ? "partial"
                : "pending",
            armCount: mc264ArmCount,
            measuredArmCount: mc264MeasuredArmCount,
            pendingArmCount: mc264ArmCount - mc264MeasuredArmCount,
          }
        : vp
          ? {
              status: strOrNull(vp.status) ?? "pending",
              armCount: vpArms.length,
              measuredArmCount: vpArms.filter((a) => a?.status === "measured").length,
              pendingArmCount: vpArms.filter((a) => a?.status !== "measured").length,
            }
          : {
              status: "pending",
              armCount: 0,
              measuredArmCount: 0,
              pendingArmCount: 0,
            },
    mc264Unshaded,
  };

  const generatedAt = new Date().toISOString();
  const manifestOut = `// Auto-generated by site/scripts/gen_docs.ts on ${generatedAt}
// Do not edit by hand; run \`bun run gen:docs\`.

export type ApiKind = "service" | "fn" | "struct" | "enum" | "const";

export interface ApiMethod {
  name: string;
  signature: string;
  doc: string;
  needs: string[];
  fails: string[];
}

export interface ApiItem {
  id: string;
  pkg: string;
  namespace: string;
  tier: number;
  kind: ApiKind;
  name: string;
  signature: string;
  doc: string;
  attrs: string[];
  needs: string[];
  fails: string[];
  methods?: ApiMethod[];
  methodCount?: number;
  fields?: { name: string; type: string; doc?: string }[];
  variants?: { name: string; doc?: string }[];
  file: string;
  line: number;
  origin: "source" | "seeded";
}

export interface TierMeta {
  tier: number;
  short: string;
  label: string;
  desc: string;
}

export interface PkgStat {
  pkg: string;
  path: string;
  dir: string;
  tier: number;
  summary: string;
  itemCount: number;
  count: number;
  kinds: Record<ApiKind, number>;
  deps: string[];
  usedBy: string[];
  origin: "source" | "seeded";
  chunkUrl: string;
}

export type ApiSearchTuple = [pkg: string, kind: ApiKind, name: string, sigShort: string];

export const API_GENERATED_AT = ${JSON.stringify(generatedAt)};
export const WORKSPACE_PACKAGE_COUNT = ${packageCount};
export const WORKSPACE_PACKAGES: readonly string[] = ${JSON.stringify(workspaceMembers, null, 2)};
export const TIER_META: readonly TierMeta[] = ${JSON.stringify(TIER_META, null, 2)};
export const API_METADATA = {
  generatedAt: ${JSON.stringify(generatedAt)},
  contentHash: ${JSON.stringify(contentHash)},
  packageCount: ${packageCount},
  documentedPackageCount: ${documentedPackageCount},
  itemCount: ${allItems.length},
  tierCounts: ${JSON.stringify(tierCounts)},
} as const;
export const API_MANIFEST: PkgStat[] = JSON.parse(${JSON.stringify(JSON.stringify(manifest))});
export const API_PACKAGES: PkgStat[] = API_MANIFEST;
`;

  const marrowSeedOut = `// Auto-generated by site/scripts/gen_docs.ts on ${generatedAt}
// Do not edit by hand; run \`bun run gen:docs\`.
import type { ApiItem } from "./apiManifest";

export const MARROW_SEED_LIMIT = ${MARROW_SEED_LIMIT};
export const MARROW_SEED_COMPLETE = ${!marrowSeedTrimmed};
export const MARROW_SDK_SEED: ApiItem[] = JSON.parse(${JSON.stringify(JSON.stringify(marrowSeed))});
`;

  const docPages = await loadDocPages();
  const docsOut = `// Auto-generated by site/scripts/gen_docs.ts from site/content/docs
export interface DocPage {
  readonly slug: string;
  readonly title: string;
  readonly short: string;
  readonly group: string;
  readonly summary: string;
}

export const DOC_PAGES: readonly DocPage[] = ${JSON.stringify(docPages, null, 2)};
export const COMING_FROM_COUNT = ${docPages.filter((d) => d.group === "Coming from" && d.slug !== "coming-from").length};
`;

  const receiptsOut = `// Auto-generated compact summary by site/scripts/gen_docs.ts on ${generatedAt}
// Do not edit by hand; run \`bun run gen:docs\`.

export interface ReceiptFileEntry {
  readonly file: string;
  readonly type: string;
  readonly generatedAt: string;
  readonly status: string | null;
}

export interface ReceiptMarrow200 {
  readonly status: string;
  readonly modCount: number | null;
  readonly fuseColdMs: number | null;
  readonly fuseIncrementalMs: number | null;
  readonly warmBootUs: number | null;
  readonly coldBootUs: number | null;
  readonly clotMmapUs: number | null;
  readonly clotMmapWarmUs: number | null;
  readonly clotVerifyHeaderUs: number | null;
  readonly clotVerifyBlake3Us: number | null;
  readonly clotBytes: number | null;
  readonly assetLookupNs: number | null;
  readonly dllBytes: number | null;
  readonly dispatch200Ns: number | null;
}

export interface ReceiptToolchainBaselines {
  readonly sourceStatus: string;
  readonly dllBuildColdS: number | null;
  readonly dllBuildIncrementalDevMs: number | null;
}

export interface ReceiptLoaders {
  readonly fabricBytes: number | null;
  readonly fabricPlusApiBytes: number | null;
  readonly cleanroomBytes: number | null;
  readonly neoforgeBytes: number | null;
}

export interface ReceiptMarrowArtifacts {
  readonly marrowExeBytes: number | null;
  readonly marrowDllBytes: number | null;
  readonly marrowBridgeJarBytes: number | null;
  readonly marrowAgentJarBytes: number | null;
  readonly libmarrowDylibStatus: string;
  readonly libmarrowDylibBytes: number | null;
  readonly packClotStatus: string;
  readonly packClotBytes: number | null;
  readonly runtimeCoreWinBytes: number | null;
  readonly runtimePlusClotWinBytes: number | null;
}

export interface ReceiptComparisons {
  readonly fabricLoaderPlusApiOverMarrowCore: number | null;
  readonly neoforgeLoaderOverMarrowCore: number | null;
  readonly fabricShaderStackOverMarrowPlusClot: number | null;
  readonly neoforgeShaderStackOverMarrowPlusClot: number | null;
}

export interface ReceiptJava10k {
  readonly avgUs: number | null;
  readonly p95Us: number | null;
  readonly directRefAvgUs: number | null;
  readonly bytesAllocatedPerTick: number | null;
}

export interface ReceiptSiphon10k {
  readonly status: string;
  readonly nodeCount: number | null;
  readonly edgeCount: number | null;
  readonly avgUs: number | null;
  readonly bytesAllocated: number | null;
  readonly nodesPerSec: number | null;
  readonly checksum: number | null;
}

export interface ReceiptAssetImport {
  readonly archiveCount: number | null;
  readonly includedTextures: number | null;
  readonly failedPngs: number | null;
  readonly includedTotal: number | null;
  readonly totalEntries: number | null;
  readonly importMs: number | null;
  readonly clotBytes: number | null;
  readonly zipBytes: number | null;
  readonly allDigestsOk: boolean | null;
}

export interface ReceiptVesselParity {
  readonly status: string;
  readonly armCount: number;
  readonly measuredArmCount: number;
  readonly pendingArmCount: number;
}

export type ReceiptMc264MachineId = "adais" | "blade" | "air" | "vps";

export interface ReceiptMc264Arm {
  readonly nClean: number;
  readonly nTarget: number;
  readonly avgFps: number | null;
  readonly medFps: number | null;
  readonly p1LowFps: number | null;
  readonly rssPeakMib?: number;
  readonly footprintPeakMib?: number;
  readonly vramAppMib?: number;
  readonly maeFull255?: number;
  readonly maeUpper255?: number;
}

export interface ReceiptMc264Suite {
  readonly status: string;
  readonly cleanTrials: number;
  readonly targetTrials: number;
  readonly arms: Readonly<Record<string, ReceiptMc264Arm>>;
}

export interface ReceiptMc264Machine {
  readonly file: string;
  readonly status: string;
  readonly repoHead: string | null;
  readonly vesselHead: string | null;
  readonly cleanTrials: number;
  readonly targetTrials: number;
  readonly armCount: number;
  readonly measuredArmCount: number;
  readonly suites: Readonly<Record<string, ReceiptMc264Suite>>;
}

export interface ReceiptSummary {
  readonly count: number;
  readonly packageCount: number;
  readonly files: readonly ReceiptFileEntry[];
  readonly marrow200: ReceiptMarrow200 | null;
  readonly toolchainBaselines: ReceiptToolchainBaselines | null;
  readonly loaders: ReceiptLoaders | null;
  readonly marrowArtifacts: ReceiptMarrowArtifacts | null;
  readonly comparisons: ReceiptComparisons | null;
  readonly java10k: ReceiptJava10k | null;
  readonly siphon10k: ReceiptSiphon10k | null;
  readonly assetImport: ReceiptAssetImport | null;
  readonly vesselParity: ReceiptVesselParity;
  readonly mc264Unshaded: Readonly<Record<ReceiptMc264MachineId, ReceiptMc264Machine | null>>;
}

export const RECEIPT_SUMMARY: ReceiptSummary = JSON.parse(${JSON.stringify(JSON.stringify(receiptSummary))});
`;

  await mkdir(OUT_DIR, { recursive: true });
  await Promise.all([
    Bun.write(join(OUT_DIR, "apiManifest.ts"), manifestOut),
    Bun.write(join(OUT_DIR, "marrowSeed.ts"), marrowSeedOut),
    Bun.write(join(OUT_DIR, "receipts.ts"), receiptsOut),
    Bun.write(join(OUT_DIR, "docs.ts"), docsOut),
    // Remove legacy monolithic apiDocs.ts if left over from an earlier build.
    rm(join(OUT_DIR, "apiDocs.ts"), { force: true }),
  ]);

  const emptySummaries = manifest.filter((m) => !m.summary.trim()).length;
  console.log(
    `[gen:docs] wrote apiManifest.ts (${manifest.length} pkgs, ${marrowSeed.length} marrow SDK seed items, ${emptySummaries} empty summaries), ${manifest.length} pkg JSON chunks, search-index.json (${searchIndex.length} tuples), and receipts.ts (${receiptIndex.length} receipts).`
  );
  console.log(`[gen:docs] tiers 0..7 counts: [${tierCounts.join(", ")}] (hash ${contentHash})`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
