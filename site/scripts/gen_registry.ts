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
  BLOODSTREAM_SIGNATURE_SINCE,
  CATALOG_MC_VERSION,
  deriveModMcVersions,
  MOD_CATEGORIES,
  normalizeModCategories,
  SEED_MODS,
  SEED_PACKS,
  SEED_SHADERS,
  SEED_SIGNATURE_SHADERS,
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
const MIRROR_RETRY_DELAYS_MS = [500, 1500] as const;

class RetryableMirrorError extends Error {}

function isRetryableMirrorStatus(status: number): boolean {
  return status === 429 || (status >= 500 && status <= 599);
}

async function withMirrorRetry<T>(
  fn: () => Promise<T>,
  delaysMs: readonly number[] = MIRROR_RETRY_DELAYS_MS,
): Promise<T> {
  for (let attempt = 0; ; attempt++) {
    try {
      return await fn();
    } catch (err) {
      if (!(err instanceof RetryableMirrorError) || attempt >= delaysMs.length) throw err;
      if (delaysMs[attempt] > 0) await Bun.sleep(delaysMs[attempt]);
    }
  }
}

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
      upstream: {
        name: "Demo Upstream",
        repo: "example/demo-upstream",
        url: "https://github.com/example/demo-upstream",
        license: "MIT",
      },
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
    const multiMod = {
      schema: 1,
      id: "multi",
      name: "Multi",
      summary: "Multi-category and multi-version test entry.",
      category: "utility",
      categories: ["tech", "utility", "tech"],
      owners: ["alice"],
      author: "Alice",
      official: false,
      license: "MIT",
      side: "both",
      repo: "https://github.com/alice/multi",
      cover: null,
      needs_pc_access: false,
      versions: [
        {
          version: "0.0.1",
          mc: "26.3",
          released: "2026-12-01",
          yanked: true,
          caps: [],
          layers: [{ kind: "code", blake3: "f".repeat(64), size: 60, urls: ["https://github.com/alice/multi/releases/download/v0.0.1/multi.marrow"] }],
        },
        {
          version: "0.0.2",
          mc: "26.4.1",
          released: "2026-12-20",
          caps: [],
          layers: [{ kind: "code", blake3: "1".repeat(64), size: 64, urls: ["https://github.com/alice/multi/releases/download/v0.0.2/multi.marrow"] }],
        },
        {
          version: "0.0.3",
          mc: "27.1",
          released: "2026-12-25",
          caps: [],
          layers: [{ kind: "code", blake3: "2".repeat(64), size: 68, urls: ["https://github.com/alice/multi/releases/download/v0.0.3/multi.marrow"] }],
        },
      ],
    };
    writeFileSync(join(regIn, "mods", "hostmod.json"), JSON.stringify(hostMod), "utf8");
    writeFileSync(join(regIn, "mods", "multi.json"), JSON.stringify(multiMod), "utf8");
    writeFileSync(join(regIn, "runtime.json"), JSON.stringify(sampleRt), "utf8");
    mkdirSync(join(regIn, "shaders"), { recursive: true });
    const sampleLook = {
      schema: 1,
      id: "amber-dusk",
      name: "Amber Dusk",
      summary: "Warm golden skies and soft bloom.",
      kind: "look",
      owners: ["Hona"],
      author: "MarrowMC",
      official: true,
      license: "MIT",
      requires: "bloodstream",
      before: "https://marrowmc.com/media/standalone-sunset-vanilla.webp",
      after: "https://marrowmc.com/media/standalone-sunset-comp.webp",
      versions: [
        { version: "0.0.1", mc: "26.4.1", released: "2026-12-24", yanked: false, params: { warmth: 0.28, tonemap: "aces" } },
      ],
    };
    const sampleSig = {
      schema: 1,
      id: "solstice",
      name: "Solstice",
      summary: "Photoreal HDR flagship shader.",
      kind: "signature",
      owners: ["Hona"],
      author: "MarrowMC",
      official: true,
      license: "MIT",
      requires: "bloodstream",
      latest: "0.0.2",
      preset: 31,
      category: "Photoreal",
      before: "/media/bs-v2-van-s1-day.webp",
      after: "https://marrowmc.com/media/bs-v2-solstice.webp",
      about: ["First paragraph.", "Second paragraph."],
    };
    writeFileSync(join(regIn, "shaders", "amber-dusk.json"), JSON.stringify(sampleLook), "utf8");
    writeFileSync(join(regIn, "shaders", "solstice.json"), JSON.stringify(sampleSig), "utf8");
    const proc = Bun.spawnSync(["bun", import.meta.path, "--require-registry", "--out", out, "--gen-ts", genTs], {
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
    if (
      !idxMod.upstream ||
      typeof idxMod.upstream !== "object" ||
      Array.isArray(idxMod.upstream) ||
      JSON.stringify(idxMod.upstream) !== JSON.stringify(sampleMod.upstream) ||
      JSON.stringify(idxMod.upstream) !== JSON.stringify(emittedMod.upstream)
    ) {
      throw new Error(`index.json port mod upstream mismatch: ${JSON.stringify(idxMod.upstream)}`);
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
    if (!idxVoice || "upstream" in idxVoice) {
      throw new Error(`index.json non-port mod should omit upstream: ${JSON.stringify(idxVoice)}`);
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
    if (
      JSON.stringify(idxMod.categories) !== JSON.stringify(["utility"]) ||
      JSON.stringify(emittedMod.categories) !== JSON.stringify(["utility"]) ||
      JSON.stringify(idxMod.mc_versions) !== JSON.stringify(["26.4.1"]) ||
      JSON.stringify(emittedMod.mc_versions) !== JSON.stringify(["26.4.1"])
    ) {
      throw new Error(`demo default categories/mc_versions mismatch: ${JSON.stringify({ idxMod, emittedMod })}`);
    }
    const emittedMulti = JSON.parse(readFileSync(join(out, "mods", "multi.json"), "utf8"));
    const idxMulti = emittedIdx.mods.find((m: any) => m.id === "multi");
    if (
      JSON.stringify(idxMulti?.categories) !== JSON.stringify(["utility", "tech"]) ||
      JSON.stringify(emittedMulti.categories) !== JSON.stringify(["utility", "tech"]) ||
      JSON.stringify(idxMulti?.mc_versions) !== JSON.stringify(["27.1", "26.4.1"]) ||
      JSON.stringify(emittedMulti.mc_versions) !== JSON.stringify(["27.1", "26.4.1"])
    ) {
      throw new Error(`multi categories/mc_versions mismatch: ${JSON.stringify({ idxMulti, emittedMulti })}`);
    }
    for (const cat of ["tech", "visuals", "utility", "library", "social", "world", "gameplay", "decoration"]) {
      if (!(MOD_CATEGORIES as readonly string[]).includes(cat)) {
        throw new Error(`missing category ${cat} in MOD_CATEGORIES`);
      }
    }
    const emittedGen = readFileSync(genTs, "utf8");
    const emittedCl = readFileSync(join(tmp, "changelog.ts"), "utf8");
    if (!emittedGen.includes("CHANGELOG_TAGS") || emittedGen.includes("CHANGELOG_ENTRIES")) {
      throw new Error("registry.ts must export CHANGELOG_TAGS without embedding CHANGELOG_ENTRIES");
    }
    if (!emittedCl.includes("CHANGELOG_ENTRIES")) {
      throw new Error("changelog.ts missing CHANGELOG_ENTRIES");
    }
    const idxLook = emittedIdx.shaders.find((s: any) => s.id === "amber-dusk");
    const idxSig = emittedIdx.shaders.find((s: any) => s.id === "solstice");
    const wantIdxSig = {
      id: "solstice",
      name: "Solstice",
      summary: "Photoreal HDR flagship shader.",
      kind: "signature",
      author: "MarrowMC",
      official: true,
      license: "MIT",
      requires: "bloodstream",
      latest: "0.0.2",
      before: "https://marrowmc.com/media/bs-v2-van-s1-day.webp",
      after: "https://marrowmc.com/media/bs-v2-solstice.webp",
      about: ["First paragraph.", "Second paragraph."],
    };
    if (!idxLook || idxLook.kind !== "look" || idxLook.latest !== "0.0.1" || "about" in idxLook) {
      throw new Error(`index.json look shader mismatch: ${JSON.stringify(idxLook)}`);
    }
    if (JSON.stringify(idxSig) !== JSON.stringify(wantIdxSig) || "versions" in idxSig || "params" in idxSig) {
      throw new Error(`index.json signature shader mismatch: ${JSON.stringify(idxSig)}`);
    }
    const emittedSig = JSON.parse(readFileSync(join(out, "shaders", "solstice.json"), "utf8"));
    if (emittedSig.kind !== "signature" || emittedSig.latest !== "0.0.2" || "versions" in emittedSig || "params" in emittedSig) {
      throw new Error(`shaders/solstice.json mismatch: ${JSON.stringify(emittedSig)}`);
    }
    // --require-registry must fail closed when REGISTRY_DIR is unset, missing mods/, or missing runtime.json.
    const failUnset = Bun.spawnSync(["bun", import.meta.path, "--require-registry", "--out", join(tmp, "bad1"), "--gen-ts", join(tmp, "bad1.ts")], {
      env: { ...process.env, REGISTRY_DIR: "" },
      stdout: "pipe",
      stderr: "pipe",
    });
    if (failUnset.exitCode === 0) {
      throw new Error("--require-registry succeeded with empty REGISTRY_DIR");
    }
    const noRtDir = join(tmp, "reg-no-rt");
    mkdirSync(join(noRtDir, "mods"), { recursive: true });
    const failNoRt = Bun.spawnSync(["bun", import.meta.path, "--require-registry", "--out", join(tmp, "bad2"), "--gen-ts", join(tmp, "bad2.ts")], {
      env: { ...process.env, REGISTRY_DIR: noRtDir },
      stdout: "pipe",
      stderr: "pipe",
    });
    if (failNoRt.exitCode === 0) {
      throw new Error("--require-registry succeeded without runtime.json");
    }
    // Offline seed mode emits both installable Looks and all 14 Signature Shaders (kind: "signature").
    const seedOut = join(tmp, "seed-out");
    const seedProc = Bun.spawnSync(["bun", import.meta.path, "--out", seedOut, "--gen-ts", join(tmp, "seed.ts")], {
      env: { ...process.env, REGISTRY_DIR: "" },
      stdout: "pipe",
      stderr: "pipe",
    });
    if (seedProc.exitCode !== 0) {
      throw new Error(`offline gen_registry failed: ${seedProc.stderr.toString()}`);
    }
    const seedIdx = JSON.parse(readFileSync(join(seedOut, "index.json"), "utf8"));
    const seedSigs = seedIdx.shaders.filter((s: any) => s.kind === "signature");
    const seedLooks = seedIdx.shaders.filter((s: any) => s.kind === "look");
    if (seedSigs.length !== 14 || seedSigs[0].id !== "solstice" || seedSigs[13].id !== "flashline" || seedLooks.length !== SEED_SHADERS.length) {
      throw new Error(`offline seed shaders mismatch: sigs=${seedSigs.length} looks=${seedLooks.length}`);
    }
    if (seedSigs.some((s: any) => "versions" in s || "params" in s || s.latest !== "0.0.2" || !Array.isArray(s.about))) {
      throw new Error("offline seed signature shader has unexpected fields");
    }
    if (
      seedIdx.mods.some(
        (m: any) =>
          !Array.isArray(m.categories) ||
          m.categories[0] !== m.category ||
          JSON.stringify(m.mc_versions) !== JSON.stringify([CATALOG_MC_VERSION])
      )
    ) {
      throw new Error("offline seed mods missing normalized categories or mc_versions");
    }
    for (const seedMod of SEED_MODS) {
      const idxSeedMod = seedIdx.mods.find((m: any) => m.id === seedMod.id);
      if (!idxSeedMod) {
        throw new Error(`offline seed index.json missing mod: ${seedMod.id}`);
      }
      if (seedMod.upstream) {
        if (
          !idxSeedMod.upstream ||
          typeof idxSeedMod.upstream !== "object" ||
          Array.isArray(idxSeedMod.upstream) ||
          JSON.stringify(idxSeedMod.upstream) !== JSON.stringify(seedMod.upstream)
        ) {
          throw new Error(`offline seed index.json upstream mismatch for ${seedMod.id}: ${JSON.stringify(idxSeedMod.upstream)}`);
        }
      } else if ("upstream" in idxSeedMod) {
        throw new Error(`offline seed index.json should omit upstream for ${seedMod.id}: ${JSON.stringify(idxSeedMod.upstream)}`);
      }
    }
    // Media-mirror retry policy: retry 429, 5xx, and network errors up to 3 attempts; never retry 404/4xx.
    for (const code of [429, 500, 502, 503, 504, 599]) {
      if (!isRetryableMirrorStatus(code)) throw new Error(`expected HTTP ${code} to be retryable`);
    }
    for (const code of [200, 302, 400, 401, 403, 404, 410]) {
      if (isRetryableMirrorStatus(code)) throw new Error(`expected HTTP ${code} not to be retryable`);
    }
    {
      let tries = 0;
      const ok = await withMirrorRetry(async () => {
        tries++;
        if (tries < 3) throw new RetryableMirrorError("HTTP 503");
        return "ok";
      }, [0, 0]);
      if (ok !== "ok" || tries !== 3) throw new Error(`expected retry success on attempt 3, got ${ok} (${tries})`);
    }
    {
      let tries = 0;
      let failed = false;
      try {
        await withMirrorRetry(async () => {
          tries++;
          throw new RetryableMirrorError("HTTP 503");
        }, [0, 0]);
      } catch (err) {
        failed = err instanceof Error && err.message === "HTTP 503";
      }
      if (!failed || tries !== 3) throw new Error(`expected retry exhaustion after 3 attempts, got failed=${failed} tries=${tries}`);
    }
    {
      let tries = 0;
      let failed = false;
      try {
        await withMirrorRetry(async () => {
          tries++;
          throw new Error("HTTP 404");
        }, [0, 0]);
      } catch (err) {
        failed = err instanceof Error && err.message === "HTTP 404";
      }
      if (!failed || tries !== 1) throw new Error(`expected no retry on 404, got failed=${failed} tries=${tries}`);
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

const REQUIRE_REGISTRY = process.argv.includes("--require-registry");
const hasExternalMods = Boolean(REGISTRY_DIR && existsSync(join(REGISTRY_DIR, "mods")));
const hasExternalRuntime = Boolean(REGISTRY_DIR && existsSync(join(REGISTRY_DIR, "runtime.json")));
if (REQUIRE_REGISTRY && (!hasExternalMods || !hasExternalRuntime)) {
  console.error(
    `[gen_registry] --require-registry set, but REGISTRY_DIR (${REGISTRY_DIR || "<unset>"}) is missing mods/ or runtime.json.`
  );
  process.exit(1);
}
const useExternal = hasExternalMods;

function normalizeModEntry(m: any, fallbackMc?: string): any {
  const latestVer = latestNonYanked(m.versions);
  const latestObj = (m.versions ?? []).find((v: any) => v?.version === latestVer);
  const latestCaps = Array.isArray(latestObj?.caps)
    ? latestObj.caps.filter((c: unknown): c is string => typeof c === "string")
    : undefined;
  const categories = normalizeModCategories(m.category, m.categories);
  const mcVersions = deriveModMcVersions(m.versions, m.mc ?? fallbackMc);
  const permissions = resolveRegistryPermissions(latestCaps, m.permissions);
  const needsPcAccess = Boolean(
    m.needs_pc_access || latestObj?.needs_pc_access || (latestCaps && hasHostCaps(latestCaps))
  );
  return {
    ...m,
    categories,
    mc_versions: mcVersions,
    permissions,
    needs_pc_access: needsPcAccess,
  };
}

const mods: any[] = useExternal
  ? loadJsonDir(join(REGISTRY_DIR, "mods")).map((m) => normalizeModEntry(m))
  : SEED_MODS.map((m) =>
      normalizeModEntry(
        {
          schema: 1,
          id: m.id,
          name: m.name,
          summary: m.summary,
          category: m.category,
          categories: [...m.categories],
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
        },
        m.mc
      )
    );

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

function sortShaders(list: any[]): any[] {
  return [...list].sort((a, b) => {
    const aSig = a?.kind === "signature" ? 1 : 0;
    const bSig = b?.kind === "signature" ? 1 : 0;
    if (aSig !== bSig) return aSig - bSig;
    if (aSig === 1) {
      const ap = Number.isSafeInteger(a?.preset) ? Number(a.preset) : Number.MAX_SAFE_INTEGER;
      const bp = Number.isSafeInteger(b?.preset) ? Number(b.preset) : Number.MAX_SAFE_INTEGER;
      if (ap !== bp) return ap - bp;
    }
    return String(a?.id ?? "").localeCompare(String(b?.id ?? ""));
  });
}

const shaders: any[] = sortShaders(
  useExternal
    ? loadJsonDir(join(REGISTRY_DIR, "shaders"))
    : [
        ...SEED_SHADERS.map((s) => ({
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
        })),
        ...SEED_SIGNATURE_SHADERS.map((s) => ({
          schema: 1,
          id: s.id,
          name: s.name,
          summary: s.summary,
          kind: "signature" as const,
          owners: ["Hona"],
          author: "MarrowMC",
          official: true,
          license: "MIT",
          requires: "bloodstream",
          latest: BLOODSTREAM_SIGNATURE_SINCE,
          preset: s.catalogId,
          category: s.category,
          before: absMedia(s.beforeSrc),
          after: absMedia(s.afterSrc),
          about: [...s.overview],
        })),
      ]
);

const SEED_RUNTIME = {
  schema: 1,
  mc: CATALOG_MC_VERSION,
  mc_code: 260401,
  world_data_version: 5141,
  lwjgl: "3.4.3-mojang",
  jdk: 25,
  blood: "0.0.23",
  marrow_abi: 4,
  bmod_abi: 4,
  host_abi: 1,
  net_abi: 1,
  sdk_version: 3,
  sdk_schema_hash: "0x7F4F8C1AB3A125D2",
  sdk_op_counts: [42, 28, 4, 22, 6, 134, 92, 185, 175, 6, 18, 17, 9, 7, 5, 6, 8],
  compatible_sdk_schema_hashes: [
    "0x11BB1CE3A692712F",
    "0xD5FC3FAF89FDA6D0",
    "0xC78A502C4AE440E1",
    "0x566ABCED15BA563A",
    "0xC887837B601BD2BC",
    "0xBDA0AFE0361888DF",
    "0x74D64DDBA19B83FC",
    "0x64D297B3E55FF7FC",
    "0xDDF1325993212855",
    "0x99D5B667DD24CF4A",
    "0xAE9F998E93634360",
    "0xC11DD59C5CF55AD0",
    "0x4D901B3A5CC7919D",
    "0x9D10D7F43F431ED2",
    "0x5961592EE06F8A13",
    "0x44A96D16D03E532B",
    "0x5ACB902A8C299A99",
    "0xC881BFB81E650B1E",
    "0x5A5C144F78B1B70A",
    "0x97E7035BE7E0B5EA",
    "0x8BB7922192F9E2EE",
    "0x3B62A8BF774D92BA",
    "0x1F60D4B172F72EEE",
    "0x672B3086B650BF7E",
    "0x38029D24082437AA",
    "0x3A8F23A34A1AF429",
    "0xE697C55B60AFE20A",
    "0x02D515E260EC9DB3",
    "0xAFA0AF54B0A3FEB9",
    "0x6C7BB546975F9E1A",
    "0x4318E46E5D79D369",
    "0x2713BB0C21AC53BA",
    "0xAA4D8A43C45D537B",
    "0x0073FC91A9F06DA3",
    "0x47C895948F105D80",
    "0xC49AAAA7E45C1A9E",
    "0x618CBFCAB7FF5013",
    "0xAB1CF759741AB108",
    "0x1E714BF64720FB9E",
    "0xACCAB7379BCAAB85",
    "0x7AF41FACFACFFAD4",
    "0xAA5B8362BF05B0E1",
    "0xC80CAABCD0E4DA03",
    "0xE66624EAB263E943",
    "0xCF022E7E8374E09A",
    "0x861DD81587EEE901",
    "0x14EDE9F0A71C9F16",
    "0x951DB858ADF1B546",
    "0x7AFAFDFFFF39A1FD",
    "0xEBFE82A142B3FF4C",
    "0x1C8FAB5AED061392",
    "0xCFFF218DBBE7C501",
    "0xD301425A3C69F1C9",
    "0xCCBA28E86B3B65B3",
    "0x4300B5E946B6B30F",
    "0x8C08984EE81225F9",
    "0x726AA560EC18A9F7",
    "0xA7F67FB6E97AB12F",
    "0x03BA03F618F7E186",
    "0x945960E9E3034B77",
    "0xFD34F9D848D2AAF2",
    "0x8B370C11F1674C4F",
    "0x7BBBC8D014E2BD70",
    "0x3F236FC273164EA9",
    "0x1979CAB093B1DAB5",
    "0x25DD4A851D5E62EA",
    "0x4521FA8592AC7F21",
    "0xD3C57E9CAAD9DFEF",
    "0x6F871F9857E340B6",
    "0x001D17BC454B0E6D",
    "0xFFA118DA3588B534",
    "0x1BF4995AFEA99998",
    "0x2CEA475E2679A569",
    "0x5DA1D58D981A7FFF",
    "0x0E4611153AE9B44A",
    "0x32DE21984CBE9946",
    "0x6F7FB62602418EE1",
    "0x1AECB5AA9DDB141E",
    "0xEFD215AE648041DD",
    "0x5A1A4FFEB926E0A9",
    "0xB19BF5A8C4EF8AD2",
    "0x52C8314B438B2AF2",
    "0xB6792BFDF22E2FB9",
    "0x75E47FD5CE045EB3",
    "0x64A2ADAA27C2D0CB",
    "0xB6001830617CADF7",
    "0xFE9275D4853AB411",
    "0x820F30BED43AFD52",
    "0x52CC7F83AC81651F",
    "0xC37478B59559681A",
    "0xCF8F72F250ADBAA8",
    "0x0B4908A82CFC5FD9",
    "0x6406B20C1156427D",
    "0x816B15EEC8321C3E",
    "0x112A6D7A8D4407A0",
    "0x7238320CC1B8F9C1",
    "0xC445AA1F434E8AB4",
    "0xE61D73AF460AEFEB",
    "0x0FDF12AB58B9DC26",
    "0xE0D7479F2DB8CE50",
    "0xF5C8AC2DDE86D312",
    "0x6432E9F2D409D2E1",
    "0x0CA54F6274EEBDEF",
    "0xB0BBB4D32A4CDE3A",
    "0x84B13AFB4911845F",
    "0x2995F92DEA182809",
    "0xBED1F86FF0461F28",
    "0x25691876300EC79D",
    "0xA8CDE4E180470A45",
    "0x5B10CFC87C3EC92A",
    "0xE9B187D02C71154A",
    "0x617843B987948C5A",
    "0x114D896AC5F8569C",
    "0xBFABA0E1EF51CD97",
    "0x42900D432C123407",
    "0x5FFF3E4893EE68DA",
    "0x657578531C4C576A",
    "0x3D717BA9B4839787",
    "0x4E4334C41CCFC5A3",
    "0x6FD2F79DE4293254",
    "0x6E2B532A79972E5E",
    "0x04393F27529464E3",
    "0x6B2EB085AE82C46C",
    "0x0169688CC992D764",
    "0xA948C1F3E0C4EE92",
    "0xE9C0C37F0C3634E2",
    "0xF8D420A21541E146",
    "0x67E8573C303F5493",
    "0x50A7C72DFA9E73EA",
    "0xA4A286F2EE2BEE32",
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
  latest: { stable: "0.3.14" },
  tracks: { latest: CATALOG_MC_VERSION, lts: null },
  releases: [
    {
      tag: "v0.3.14",
      version: "0.3.14",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.23",
      jdk: 25,
      marrow_abi: 4,
      bmod_abi: 4,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0x7F4F8C1AB3A125D2",
      sdk_op_counts: [42, 28, 4, 22, 6, 134, 92, 185, 175, 6, 18, 17, 9, 7, 5, 6, 8],
      compatible_sdk_schema_hashes: [
        "0x11BB1CE3A692712F",
        "0xD5FC3FAF89FDA6D0",
        "0xC78A502C4AE440E1",
        "0x566ABCED15BA563A",
        "0xC887837B601BD2BC",
        "0xBDA0AFE0361888DF",
        "0x74D64DDBA19B83FC",
        "0x64D297B3E55FF7FC",
        "0xDDF1325993212855",
        "0x99D5B667DD24CF4A",
        "0xAE9F998E93634360",
        "0xC11DD59C5CF55AD0",
        "0x4D901B3A5CC7919D",
        "0x9D10D7F43F431ED2",
        "0x5961592EE06F8A13",
        "0x44A96D16D03E532B",
        "0x5ACB902A8C299A99",
        "0xC881BFB81E650B1E",
        "0x5A5C144F78B1B70A",
        "0x97E7035BE7E0B5EA",
        "0x8BB7922192F9E2EE",
        "0x3B62A8BF774D92BA",
        "0x1F60D4B172F72EEE",
        "0x672B3086B650BF7E",
        "0x38029D24082437AA",
        "0x3A8F23A34A1AF429",
        "0xE697C55B60AFE20A",
        "0x02D515E260EC9DB3",
        "0xAFA0AF54B0A3FEB9",
        "0x6C7BB546975F9E1A",
        "0x4318E46E5D79D369",
        "0x2713BB0C21AC53BA",
        "0xAA4D8A43C45D537B",
        "0x0073FC91A9F06DA3",
        "0x47C895948F105D80",
        "0xC49AAAA7E45C1A9E",
        "0x618CBFCAB7FF5013",
        "0xAB1CF759741AB108",
        "0x1E714BF64720FB9E",
        "0xACCAB7379BCAAB85",
        "0x7AF41FACFACFFAD4",
        "0xAA5B8362BF05B0E1",
        "0xC80CAABCD0E4DA03",
        "0xE66624EAB263E943",
        "0xCF022E7E8374E09A",
        "0x861DD81587EEE901",
        "0x14EDE9F0A71C9F16",
        "0x951DB858ADF1B546",
        "0x7AFAFDFFFF39A1FD",
        "0xEBFE82A142B3FF4C",
        "0x1C8FAB5AED061392",
        "0xCFFF218DBBE7C501",
        "0xD301425A3C69F1C9",
        "0xCCBA28E86B3B65B3",
        "0x4300B5E946B6B30F",
        "0x8C08984EE81225F9",
        "0x726AA560EC18A9F7",
        "0xA7F67FB6E97AB12F",
        "0x03BA03F618F7E186",
        "0x945960E9E3034B77",
        "0xFD34F9D848D2AAF2",
        "0x8B370C11F1674C4F",
        "0x7BBBC8D014E2BD70",
        "0x3F236FC273164EA9",
        "0x1979CAB093B1DAB5",
        "0x25DD4A851D5E62EA",
        "0x4521FA8592AC7F21",
        "0xD3C57E9CAAD9DFEF",
        "0x6F871F9857E340B6",
        "0x001D17BC454B0E6D",
        "0xFFA118DA3588B534",
        "0x1BF4995AFEA99998",
        "0x2CEA475E2679A569",
        "0x5DA1D58D981A7FFF",
        "0x0E4611153AE9B44A",
        "0x32DE21984CBE9946",
        "0x6F7FB62602418EE1",
        "0x1AECB5AA9DDB141E",
        "0xEFD215AE648041DD",
        "0x5A1A4FFEB926E0A9",
        "0xB19BF5A8C4EF8AD2",
        "0x52C8314B438B2AF2",
        "0xB6792BFDF22E2FB9",
        "0x75E47FD5CE045EB3",
        "0x64A2ADAA27C2D0CB",
        "0xB6001830617CADF7",
        "0xFE9275D4853AB411",
        "0x820F30BED43AFD52",
        "0x52CC7F83AC81651F",
        "0xC37478B59559681A",
        "0xCF8F72F250ADBAA8",
        "0x0B4908A82CFC5FD9",
        "0x6406B20C1156427D",
        "0x816B15EEC8321C3E",
        "0x112A6D7A8D4407A0",
        "0x7238320CC1B8F9C1",
        "0xC445AA1F434E8AB4",
        "0xE61D73AF460AEFEB",
        "0x0FDF12AB58B9DC26",
        "0xE0D7479F2DB8CE50",
        "0xF5C8AC2DDE86D312",
        "0x6432E9F2D409D2E1",
        "0x0CA54F6274EEBDEF",
        "0xB0BBB4D32A4CDE3A",
        "0x84B13AFB4911845F",
        "0x2995F92DEA182809",
        "0xBED1F86FF0461F28",
        "0x25691876300EC79D",
        "0xA8CDE4E180470A45",
        "0x5B10CFC87C3EC92A",
        "0xE9B187D02C71154A",
        "0x617843B987948C5A",
        "0x114D896AC5F8569C",
        "0xBFABA0E1EF51CD97",
        "0x42900D432C123407",
        "0x5FFF3E4893EE68DA",
        "0x657578531C4C576A",
        "0x3D717BA9B4839787",
        "0x4E4334C41CCFC5A3",
        "0x6FD2F79DE4293254",
        "0x6E2B532A79972E5E",
        "0x04393F27529464E3",
        "0x6B2EB085AE82C46C",
        "0x0169688CC992D764",
        "0xA948C1F3E0C4EE92",
        "0xE9C0C37F0C3634E2",
        "0xF8D420A21541E146",
        "0x67E8573C303F5493",
        "0x50A7C72DFA9E73EA",
        "0xA4A286F2EE2BEE32",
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
      released: "2026-12-26",
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.14",
    },
    {
      tag: "v0.3.13",
      version: "0.3.13",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.23",
      jdk: 25,
      marrow_abi: 4,
      bmod_abi: 4,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0xC887837B601BD2BC",
      sdk_op_counts: [42, 28, 4, 22, 6, 134, 92, 179, 175, 6, 18, 17, 9, 7, 5, 6, 8],
      compatible_sdk_schema_hashes: [
        "0xBDA0AFE0361888DF",
        "0x74D64DDBA19B83FC",
        "0x64D297B3E55FF7FC",
        "0xDDF1325993212855",
        "0x99D5B667DD24CF4A",
        "0xAE9F998E93634360",
        "0xC11DD59C5CF55AD0",
        "0x4D901B3A5CC7919D",
        "0x9D10D7F43F431ED2",
        "0x5961592EE06F8A13",
        "0x44A96D16D03E532B",
        "0x5ACB902A8C299A99",
        "0xC881BFB81E650B1E",
        "0x5A5C144F78B1B70A",
        "0x97E7035BE7E0B5EA",
        "0x8BB7922192F9E2EE",
        "0x3B62A8BF774D92BA",
        "0x1F60D4B172F72EEE",
        "0x672B3086B650BF7E",
        "0x38029D24082437AA",
        "0x3A8F23A34A1AF429",
        "0xE697C55B60AFE20A",
        "0x02D515E260EC9DB3",
        "0xAFA0AF54B0A3FEB9",
        "0x6C7BB546975F9E1A",
        "0x4318E46E5D79D369",
        "0x2713BB0C21AC53BA",
        "0xAA4D8A43C45D537B",
        "0x0073FC91A9F06DA3",
        "0x47C895948F105D80",
        "0xC49AAAA7E45C1A9E",
        "0x618CBFCAB7FF5013",
        "0xAB1CF759741AB108",
        "0x1E714BF64720FB9E",
        "0xACCAB7379BCAAB85",
        "0x7AF41FACFACFFAD4",
        "0xAA5B8362BF05B0E1",
        "0xC80CAABCD0E4DA03",
        "0xE66624EAB263E943",
        "0xCF022E7E8374E09A",
        "0x861DD81587EEE901",
        "0x14EDE9F0A71C9F16",
        "0x951DB858ADF1B546",
        "0x7AFAFDFFFF39A1FD",
        "0xEBFE82A142B3FF4C",
        "0x1C8FAB5AED061392",
        "0xCFFF218DBBE7C501",
        "0xD301425A3C69F1C9",
        "0xCCBA28E86B3B65B3",
        "0x4300B5E946B6B30F",
        "0x8C08984EE81225F9",
        "0x726AA560EC18A9F7",
        "0xA7F67FB6E97AB12F",
        "0x03BA03F618F7E186",
        "0x945960E9E3034B77",
        "0xFD34F9D848D2AAF2",
        "0x8B370C11F1674C4F",
        "0x7BBBC8D014E2BD70",
        "0x3F236FC273164EA9",
        "0x1979CAB093B1DAB5",
        "0x25DD4A851D5E62EA",
        "0x4521FA8592AC7F21",
        "0xD3C57E9CAAD9DFEF",
        "0x6F871F9857E340B6",
        "0x001D17BC454B0E6D",
        "0xFFA118DA3588B534",
        "0x1BF4995AFEA99998",
        "0x2CEA475E2679A569",
        "0x5DA1D58D981A7FFF",
        "0x0E4611153AE9B44A",
        "0x32DE21984CBE9946",
        "0x6F7FB62602418EE1",
        "0x1AECB5AA9DDB141E",
        "0xEFD215AE648041DD",
        "0x5A1A4FFEB926E0A9",
        "0xB19BF5A8C4EF8AD2",
        "0x52C8314B438B2AF2",
        "0xB6792BFDF22E2FB9",
        "0x75E47FD5CE045EB3",
        "0x64A2ADAA27C2D0CB",
        "0xB6001830617CADF7",
        "0xFE9275D4853AB411",
        "0x820F30BED43AFD52",
        "0x52CC7F83AC81651F",
        "0xC37478B59559681A",
        "0xCF8F72F250ADBAA8",
        "0x0B4908A82CFC5FD9",
        "0x6406B20C1156427D",
        "0x816B15EEC8321C3E",
        "0x112A6D7A8D4407A0",
        "0x7238320CC1B8F9C1",
        "0xC445AA1F434E8AB4",
        "0xE61D73AF460AEFEB",
        "0x0FDF12AB58B9DC26",
        "0xE0D7479F2DB8CE50",
        "0xF5C8AC2DDE86D312",
        "0x6432E9F2D409D2E1",
        "0x0CA54F6274EEBDEF",
        "0xB0BBB4D32A4CDE3A",
        "0x84B13AFB4911845F",
        "0x2995F92DEA182809",
        "0xBED1F86FF0461F28",
        "0x25691876300EC79D",
        "0xA8CDE4E180470A45",
        "0x5B10CFC87C3EC92A",
        "0xE9B187D02C71154A",
        "0x617843B987948C5A",
        "0x114D896AC5F8569C",
        "0xBFABA0E1EF51CD97",
        "0x42900D432C123407",
        "0x5FFF3E4893EE68DA",
        "0x657578531C4C576A",
        "0x3D717BA9B4839787",
        "0x4E4334C41CCFC5A3",
        "0x6FD2F79DE4293254",
        "0x6E2B532A79972E5E",
        "0x04393F27529464E3",
        "0x6B2EB085AE82C46C",
        "0x0169688CC992D764",
        "0xA948C1F3E0C4EE92",
        "0xE9C0C37F0C3634E2",
        "0xF8D420A21541E146",
        "0x67E8573C303F5493",
        "0x50A7C72DFA9E73EA",
        "0xA4A286F2EE2BEE32",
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
      released: "2026-12-26",
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.13",
    },
    {
      tag: "v0.3.12",
      version: "0.3.12",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.23",
      jdk: 25,
      marrow_abi: 4,
      bmod_abi: 4,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0x4318E46E5D79D369",
      sdk_op_counts: [41, 27, 4, 22, 6, 133, 86, 169, 168, 6, 18, 15, 9, 7, 5, 6, 8],
      compatible_sdk_schema_hashes: [
        "0x2713BB0C21AC53BA",
        "0xAA4D8A43C45D537B",
        "0x0073FC91A9F06DA3",
        "0x47C895948F105D80",
        "0xC49AAAA7E45C1A9E",
        "0x618CBFCAB7FF5013",
        "0xAB1CF759741AB108",
        "0x1E714BF64720FB9E",
        "0xACCAB7379BCAAB85",
        "0x7AF41FACFACFFAD4",
        "0xAA5B8362BF05B0E1",
        "0xC80CAABCD0E4DA03",
        "0xE66624EAB263E943",
        "0xCF022E7E8374E09A",
        "0x861DD81587EEE901",
        "0x14EDE9F0A71C9F16",
        "0x951DB858ADF1B546",
        "0x7AFAFDFFFF39A1FD",
        "0xEBFE82A142B3FF4C",
        "0x1C8FAB5AED061392",
        "0xCFFF218DBBE7C501",
        "0xD301425A3C69F1C9",
        "0xCCBA28E86B3B65B3",
        "0x4300B5E946B6B30F",
        "0x8C08984EE81225F9",
        "0x726AA560EC18A9F7",
        "0xA7F67FB6E97AB12F",
        "0x03BA03F618F7E186",
        "0x945960E9E3034B77",
        "0xFD34F9D848D2AAF2",
        "0x8B370C11F1674C4F",
        "0x7BBBC8D014E2BD70",
        "0x3F236FC273164EA9",
        "0x1979CAB093B1DAB5",
        "0x25DD4A851D5E62EA",
        "0x4521FA8592AC7F21",
        "0xD3C57E9CAAD9DFEF",
        "0x6F871F9857E340B6",
        "0x001D17BC454B0E6D",
        "0xFFA118DA3588B534",
        "0x1BF4995AFEA99998",
        "0x2CEA475E2679A569",
        "0x5DA1D58D981A7FFF",
        "0x0E4611153AE9B44A",
        "0x32DE21984CBE9946",
        "0x6F7FB62602418EE1",
        "0x1AECB5AA9DDB141E",
        "0xEFD215AE648041DD",
        "0x5A1A4FFEB926E0A9",
        "0xB19BF5A8C4EF8AD2",
        "0x52C8314B438B2AF2",
        "0xB6792BFDF22E2FB9",
        "0x75E47FD5CE045EB3",
        "0x64A2ADAA27C2D0CB",
        "0xB6001830617CADF7",
        "0xFE9275D4853AB411",
        "0x820F30BED43AFD52",
        "0x52CC7F83AC81651F",
        "0xC37478B59559681A",
        "0xCF8F72F250ADBAA8",
        "0x0B4908A82CFC5FD9",
        "0x6406B20C1156427D",
        "0x816B15EEC8321C3E",
        "0x112A6D7A8D4407A0",
        "0x7238320CC1B8F9C1",
        "0xC445AA1F434E8AB4",
        "0xE61D73AF460AEFEB",
        "0x0FDF12AB58B9DC26",
        "0xE0D7479F2DB8CE50",
        "0xF5C8AC2DDE86D312",
        "0x6432E9F2D409D2E1",
        "0x0CA54F6274EEBDEF",
        "0xB0BBB4D32A4CDE3A",
        "0x84B13AFB4911845F",
        "0x2995F92DEA182809",
        "0xBED1F86FF0461F28",
        "0x25691876300EC79D",
        "0xA8CDE4E180470A45",
        "0x5B10CFC87C3EC92A",
        "0xE9B187D02C71154A",
        "0x617843B987948C5A",
        "0x114D896AC5F8569C",
        "0xBFABA0E1EF51CD97",
        "0x42900D432C123407",
        "0x5FFF3E4893EE68DA",
        "0x657578531C4C576A",
        "0x3D717BA9B4839787",
        "0x4E4334C41CCFC5A3",
        "0x6FD2F79DE4293254",
        "0x6E2B532A79972E5E",
        "0x04393F27529464E3",
        "0x6B2EB085AE82C46C",
        "0x0169688CC992D764",
        "0xA948C1F3E0C4EE92",
        "0xE9C0C37F0C3634E2",
        "0xF8D420A21541E146",
        "0x67E8573C303F5493",
        "0x50A7C72DFA9E73EA",
        "0xA4A286F2EE2BEE32",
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
      released: "2026-12-26",
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.12",
    },
    {
      tag: "v0.3.11",
      version: "0.3.11",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.22",
      jdk: 25,
      marrow_abi: 4,
      bmod_abi: 4,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0x47C895948F105D80",
      sdk_op_counts: [41, 27, 4, 22, 4, 133, 86, 169, 165, 6, 18, 15, 9, 7, 5, 6, 8],
      compatible_sdk_schema_hashes: [
        "0xC49AAAA7E45C1A9E",
        "0x618CBFCAB7FF5013",
        "0xAB1CF759741AB108",
        "0x1E714BF64720FB9E",
        "0xACCAB7379BCAAB85",
        "0x7AF41FACFACFFAD4",
        "0xAA5B8362BF05B0E1",
        "0xC80CAABCD0E4DA03",
        "0xE66624EAB263E943",
        "0xCF022E7E8374E09A",
        "0x861DD81587EEE901",
        "0x14EDE9F0A71C9F16",
        "0x951DB858ADF1B546",
        "0x7AFAFDFFFF39A1FD",
        "0xEBFE82A142B3FF4C",
        "0x1C8FAB5AED061392",
        "0xCFFF218DBBE7C501",
        "0xD301425A3C69F1C9",
        "0xCCBA28E86B3B65B3",
        "0x4300B5E946B6B30F",
        "0x8C08984EE81225F9",
        "0x726AA560EC18A9F7",
        "0xA7F67FB6E97AB12F",
        "0x03BA03F618F7E186",
        "0x945960E9E3034B77",
        "0xFD34F9D848D2AAF2",
        "0x8B370C11F1674C4F",
        "0x7BBBC8D014E2BD70",
        "0x3F236FC273164EA9",
        "0x1979CAB093B1DAB5",
        "0x25DD4A851D5E62EA",
        "0x4521FA8592AC7F21",
        "0xD3C57E9CAAD9DFEF",
        "0x6F871F9857E340B6",
        "0x001D17BC454B0E6D",
        "0xFFA118DA3588B534",
        "0x1BF4995AFEA99998",
        "0x2CEA475E2679A569",
        "0x5DA1D58D981A7FFF",
        "0x0E4611153AE9B44A",
        "0x32DE21984CBE9946",
        "0x6F7FB62602418EE1",
        "0x1AECB5AA9DDB141E",
        "0xEFD215AE648041DD",
        "0x5A1A4FFEB926E0A9",
        "0xB19BF5A8C4EF8AD2",
        "0x52C8314B438B2AF2",
        "0xB6792BFDF22E2FB9",
        "0x75E47FD5CE045EB3",
        "0x64A2ADAA27C2D0CB",
        "0xB6001830617CADF7",
        "0xFE9275D4853AB411",
        "0x820F30BED43AFD52",
        "0x52CC7F83AC81651F",
        "0xC37478B59559681A",
        "0xCF8F72F250ADBAA8",
        "0x0B4908A82CFC5FD9",
        "0x6406B20C1156427D",
        "0x816B15EEC8321C3E",
        "0x112A6D7A8D4407A0",
        "0x7238320CC1B8F9C1",
        "0xC445AA1F434E8AB4",
        "0xE61D73AF460AEFEB",
        "0x0FDF12AB58B9DC26",
        "0xE0D7479F2DB8CE50",
        "0xF5C8AC2DDE86D312",
        "0x6432E9F2D409D2E1",
        "0x0CA54F6274EEBDEF",
        "0xB0BBB4D32A4CDE3A",
        "0x84B13AFB4911845F",
        "0x2995F92DEA182809",
        "0xBED1F86FF0461F28",
        "0x25691876300EC79D",
        "0xA8CDE4E180470A45",
        "0x5B10CFC87C3EC92A",
        "0xE9B187D02C71154A",
        "0x617843B987948C5A",
        "0x114D896AC5F8569C",
        "0xBFABA0E1EF51CD97",
        "0x42900D432C123407",
        "0x5FFF3E4893EE68DA",
        "0x657578531C4C576A",
        "0x3D717BA9B4839787",
        "0x4E4334C41CCFC5A3",
        "0x6FD2F79DE4293254",
        "0x6E2B532A79972E5E",
        "0x04393F27529464E3",
        "0x6B2EB085AE82C46C",
        "0x0169688CC992D764",
        "0xA948C1F3E0C4EE92",
        "0xE9C0C37F0C3634E2",
        "0xF8D420A21541E146",
        "0x67E8573C303F5493",
        "0x50A7C72DFA9E73EA",
        "0xA4A286F2EE2BEE32",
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
      released: "2026-12-26",
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.11",
    },
    {
      tag: "v0.3.10",
      version: "0.3.10",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.22",
      jdk: 25,
      marrow_abi: 4,
      bmod_abi: 4,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0xAB1CF759741AB108",
      sdk_op_counts: [41, 26, 4, 22, 4, 133, 86, 169, 165, 5, 16, 15, 9, 7, 5, 6, 8],
      compatible_sdk_schema_hashes: [
        "0x1E714BF64720FB9E",
        "0xACCAB7379BCAAB85",
        "0x7AF41FACFACFFAD4",
        "0xAA5B8362BF05B0E1",
        "0xC80CAABCD0E4DA03",
        "0xE66624EAB263E943",
        "0xCF022E7E8374E09A",
        "0x861DD81587EEE901",
        "0x14EDE9F0A71C9F16",
        "0x951DB858ADF1B546",
        "0x7AFAFDFFFF39A1FD",
        "0xEBFE82A142B3FF4C",
        "0x1C8FAB5AED061392",
        "0xCFFF218DBBE7C501",
        "0xD301425A3C69F1C9",
        "0xCCBA28E86B3B65B3",
        "0x4300B5E946B6B30F",
        "0x8C08984EE81225F9",
        "0x726AA560EC18A9F7",
        "0xA7F67FB6E97AB12F",
        "0x03BA03F618F7E186",
        "0x945960E9E3034B77",
        "0xFD34F9D848D2AAF2",
        "0x8B370C11F1674C4F",
        "0x7BBBC8D014E2BD70",
        "0x3F236FC273164EA9",
        "0x1979CAB093B1DAB5",
        "0x25DD4A851D5E62EA",
        "0x4521FA8592AC7F21",
        "0xD3C57E9CAAD9DFEF",
        "0x6F871F9857E340B6",
        "0x001D17BC454B0E6D",
        "0xFFA118DA3588B534",
        "0x1BF4995AFEA99998",
        "0x2CEA475E2679A569",
        "0x5DA1D58D981A7FFF",
        "0x0E4611153AE9B44A",
        "0x32DE21984CBE9946",
        "0x6F7FB62602418EE1",
        "0x1AECB5AA9DDB141E",
        "0xEFD215AE648041DD",
        "0x5A1A4FFEB926E0A9",
        "0xB19BF5A8C4EF8AD2",
        "0x52C8314B438B2AF2",
        "0xB6792BFDF22E2FB9",
        "0x75E47FD5CE045EB3",
        "0x64A2ADAA27C2D0CB",
        "0xB6001830617CADF7",
        "0xFE9275D4853AB411",
        "0x820F30BED43AFD52",
        "0x52CC7F83AC81651F",
        "0xC37478B59559681A",
        "0xCF8F72F250ADBAA8",
        "0x0B4908A82CFC5FD9",
        "0x6406B20C1156427D",
        "0x816B15EEC8321C3E",
        "0x112A6D7A8D4407A0",
        "0x7238320CC1B8F9C1",
        "0xC445AA1F434E8AB4",
        "0xE61D73AF460AEFEB",
        "0x0FDF12AB58B9DC26",
        "0xE0D7479F2DB8CE50",
        "0xF5C8AC2DDE86D312",
        "0x6432E9F2D409D2E1",
        "0x0CA54F6274EEBDEF",
        "0xB0BBB4D32A4CDE3A",
        "0x84B13AFB4911845F",
        "0x2995F92DEA182809",
        "0xBED1F86FF0461F28",
        "0x25691876300EC79D",
        "0xA8CDE4E180470A45",
        "0x5B10CFC87C3EC92A",
        "0xE9B187D02C71154A",
        "0x617843B987948C5A",
        "0x114D896AC5F8569C",
        "0xBFABA0E1EF51CD97",
        "0x42900D432C123407",
        "0x5FFF3E4893EE68DA",
        "0x657578531C4C576A",
        "0x3D717BA9B4839787",
        "0x4E4334C41CCFC5A3",
        "0x6FD2F79DE4293254",
        "0x6E2B532A79972E5E",
        "0x04393F27529464E3",
        "0x6B2EB085AE82C46C",
        "0x0169688CC992D764",
        "0xA948C1F3E0C4EE92",
        "0xE9C0C37F0C3634E2",
        "0xF8D420A21541E146",
        "0x67E8573C303F5493",
        "0x50A7C72DFA9E73EA",
        "0xA4A286F2EE2BEE32",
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
      released: "2026-12-26",
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.10",
    },
    {
      tag: "v0.3.9",
      version: "0.3.9",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.22",
      jdk: 25,
      marrow_abi: 4,
      bmod_abi: 4,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0x4300B5E946B6B30F",
      sdk_op_counts: [41, 26, 4, 22, 4, 129, 83, 146, 139, 5, 15, 15, 9, 7, 5, 3, 8],
      compatible_sdk_schema_hashes: [
        "0x8C08984EE81225F9",
        "0x726AA560EC18A9F7",
        "0xA7F67FB6E97AB12F",
        "0x03BA03F618F7E186",
        "0x945960E9E3034B77",
        "0xFD34F9D848D2AAF2",
        "0x8B370C11F1674C4F",
        "0x7BBBC8D014E2BD70",
        "0x3F236FC273164EA9",
        "0x1979CAB093B1DAB5",
        "0x25DD4A851D5E62EA",
        "0x4521FA8592AC7F21",
        "0xD3C57E9CAAD9DFEF",
        "0x6F871F9857E340B6",
        "0x001D17BC454B0E6D",
        "0xFFA118DA3588B534",
        "0x1BF4995AFEA99998",
        "0x2CEA475E2679A569",
        "0x5DA1D58D981A7FFF",
        "0x0E4611153AE9B44A",
        "0x32DE21984CBE9946",
        "0x6F7FB62602418EE1",
        "0x1AECB5AA9DDB141E",
        "0xEFD215AE648041DD",
        "0x5A1A4FFEB926E0A9",
        "0xB19BF5A8C4EF8AD2",
        "0x52C8314B438B2AF2",
        "0xB6792BFDF22E2FB9",
        "0x75E47FD5CE045EB3",
        "0x64A2ADAA27C2D0CB",
        "0xB6001830617CADF7",
        "0xFE9275D4853AB411",
        "0x820F30BED43AFD52",
        "0x52CC7F83AC81651F",
        "0xC37478B59559681A",
        "0xCF8F72F250ADBAA8",
        "0x0B4908A82CFC5FD9",
        "0x6406B20C1156427D",
        "0x816B15EEC8321C3E",
        "0x112A6D7A8D4407A0",
        "0x7238320CC1B8F9C1",
        "0xC445AA1F434E8AB4",
        "0xE61D73AF460AEFEB",
        "0x0FDF12AB58B9DC26",
        "0xE0D7479F2DB8CE50",
        "0xF5C8AC2DDE86D312",
        "0x6432E9F2D409D2E1",
        "0x0CA54F6274EEBDEF",
        "0xB0BBB4D32A4CDE3A",
        "0x84B13AFB4911845F",
        "0x2995F92DEA182809",
        "0xBED1F86FF0461F28",
        "0x25691876300EC79D",
        "0xA8CDE4E180470A45",
        "0x5B10CFC87C3EC92A",
        "0xE9B187D02C71154A",
        "0x617843B987948C5A",
        "0x114D896AC5F8569C",
        "0xBFABA0E1EF51CD97",
        "0x42900D432C123407",
        "0x5FFF3E4893EE68DA",
        "0x657578531C4C576A",
        "0x3D717BA9B4839787",
        "0x4E4334C41CCFC5A3",
        "0x6FD2F79DE4293254",
        "0x6E2B532A79972E5E",
        "0x04393F27529464E3",
        "0x6B2EB085AE82C46C",
        "0x0169688CC992D764",
        "0xA948C1F3E0C4EE92",
        "0xE9C0C37F0C3634E2",
        "0xF8D420A21541E146",
        "0x67E8573C303F5493",
        "0x50A7C72DFA9E73EA",
        "0xA4A286F2EE2BEE32",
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
      released: "2026-12-26",
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.9",
    },
    {
      tag: "v0.3.8",
      version: "0.3.8",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.22",
      jdk: 25,
      marrow_abi: 4,
      bmod_abi: 4,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0xEFD215AE648041DD",
      sdk_op_counts: [40, 25, 4, 18, 4, 118, 62, 128, 106, 5, 14, 13, 9, 6, 5, 2, 8],
      compatible_sdk_schema_hashes: [
        "0x5A1A4FFEB926E0A9",
        "0xB19BF5A8C4EF8AD2",
        "0x52C8314B438B2AF2",
        "0xB6792BFDF22E2FB9",
        "0x75E47FD5CE045EB3",
        "0x64A2ADAA27C2D0CB",
        "0xB6001830617CADF7",
        "0xFE9275D4853AB411",
        "0x820F30BED43AFD52",
        "0x52CC7F83AC81651F",
        "0xC37478B59559681A",
        "0xCF8F72F250ADBAA8",
        "0x0B4908A82CFC5FD9",
        "0x6406B20C1156427D",
        "0x816B15EEC8321C3E",
        "0x112A6D7A8D4407A0",
        "0x7238320CC1B8F9C1",
        "0xC445AA1F434E8AB4",
        "0xE61D73AF460AEFEB",
        "0x0FDF12AB58B9DC26",
        "0xE0D7479F2DB8CE50",
        "0xF5C8AC2DDE86D312",
        "0x6432E9F2D409D2E1",
        "0x0CA54F6274EEBDEF",
        "0xB0BBB4D32A4CDE3A",
        "0x84B13AFB4911845F",
        "0x2995F92DEA182809",
        "0xBED1F86FF0461F28",
        "0x25691876300EC79D",
        "0xA8CDE4E180470A45",
        "0x5B10CFC87C3EC92A",
        "0xE9B187D02C71154A",
        "0x617843B987948C5A",
        "0x114D896AC5F8569C",
        "0xBFABA0E1EF51CD97",
        "0x42900D432C123407",
        "0x5FFF3E4893EE68DA",
        "0x657578531C4C576A",
        "0x3D717BA9B4839787",
        "0x4E4334C41CCFC5A3",
        "0x6FD2F79DE4293254",
        "0x6E2B532A79972E5E",
        "0x04393F27529464E3",
        "0x6B2EB085AE82C46C",
        "0x0169688CC992D764",
        "0xA948C1F3E0C4EE92",
        "0xE9C0C37F0C3634E2",
        "0xF8D420A21541E146",
        "0x67E8573C303F5493",
        "0x50A7C72DFA9E73EA",
        "0xA4A286F2EE2BEE32",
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
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.8",
    },
    {
      tag: "v0.3.7",
      version: "0.3.7",
      channel: "stable",
      mc: CATALOG_MC_VERSION,
      host: "26.4.1+1",
      blood: "0.0.22",
      jdk: 25,
      marrow_abi: 4,
      bmod_abi: 4,
      host_abi: 1,
      net_abi: 1,
      sdk_schema_hash: "0x0FDF12AB58B9DC26",
      sdk_op_counts: [24, 24, 3, 18, 4, 87, 45, 90, 63, 5, 9, 13, 8, 6, 5, 2, 8],
      compatible_sdk_schema_hashes: [
        "0xE0D7479F2DB8CE50",
        "0xF5C8AC2DDE86D312",
        "0x6432E9F2D409D2E1",
        "0x0CA54F6274EEBDEF",
        "0xB0BBB4D32A4CDE3A",
        "0x84B13AFB4911845F",
        "0x2995F92DEA182809",
        "0xBED1F86FF0461F28",
        "0x25691876300EC79D",
        "0xA8CDE4E180470A45",
        "0x5B10CFC87C3EC92A",
        "0xE9B187D02C71154A",
        "0x617843B987948C5A",
        "0x114D896AC5F8569C",
        "0xBFABA0E1EF51CD97",
        "0x42900D432C123407",
        "0x5FFF3E4893EE68DA",
        "0x657578531C4C576A",
        "0x3D717BA9B4839787",
        "0x4E4334C41CCFC5A3",
        "0x6FD2F79DE4293254",
        "0x6E2B532A79972E5E",
        "0x04393F27529464E3",
        "0x6B2EB085AE82C46C",
        "0x0169688CC992D764",
        "0xA948C1F3E0C4EE92",
        "0xE9C0C37F0C3634E2",
        "0xF8D420A21541E146",
        "0x67E8573C303F5493",
        "0x50A7C72DFA9E73EA",
        "0xA4A286F2EE2BEE32",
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
      url: "https://github.com/MarrowMC/marrow/releases/tag/v0.3.7",
    },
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
      categories: m.categories,
      author: m.author,
      official: Boolean(m.official),
      ...(m.upstream ? { upstream: m.upstream } : {}),
      side: m.side,
      license: m.license,
      cover: m.cover ?? null,
      ...(Array.isArray(latestObj?.caps) ? { caps: latestObj.caps } : {}),
      permissions: m.permissions,
      needs_pc_access: Boolean(m.needs_pc_access),
      latest: latestVer,
      mc_versions: m.mc_versions,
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
  shaders: shaders.map((s) =>
    s.kind === "signature"
      ? {
          id: s.id,
          name: s.name,
          summary: s.summary,
          kind: "signature",
          author: s.author,
          official: Boolean(s.official),
          license: s.license,
          requires: s.requires ?? "bloodstream",
          latest: typeof s.latest === "string" ? s.latest : null,
          before: absMedia(s.before),
          after: absMedia(s.after),
          ...(Array.isArray(s.about) ? { about: s.about } : {}),
        }
      : {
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
        }
  ),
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

const ALLOWED_IMAGE_HOSTS = new Set([
  "raw.githubusercontent.com",
  "github.com",
  "codeberg.org",
  "gitlab.com",
]);
const MAX_MIRROR_BYTES = 5 * 1024 * 1024;
const MAX_MIRROR_DIM = 4096;
const MAX_MIRROR_REDIRECTS = 3;
const MEDIA_ROOT = join(SITE_DIR, "public", "media");
const REQUIRE_MEDIA_MIRROR = process.env.REQUIRE_MEDIA_MIRROR === "1";

function isAllowedImageUrl(raw: string): URL | null {
  let u: URL;
  try {
    u = new URL(raw);
  } catch {
    return null;
  }
  if (u.protocol !== "https:") return null;
  if (u.username || u.password || (u.port && u.port !== "443")) return null;
  if (!ALLOWED_IMAGE_HOSTS.has(u.hostname.toLowerCase())) return null;
  return u;
}

function sniffImage(buf: Uint8Array): { ext: "png" | "jpg" | "webp"; width: number; height: number } | null {
  if (
    buf.length >= 24 &&
    buf[0] === 0x89 && buf[1] === 0x50 && buf[2] === 0x4e && buf[3] === 0x47 &&
    buf[4] === 0x0d && buf[5] === 0x0a && buf[6] === 0x1a && buf[7] === 0x0a
  ) {
    const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
    return { ext: "png", width: dv.getUint32(16, false), height: dv.getUint32(20, false) };
  }
  if (buf.length >= 4 && buf[0] === 0xff && buf[1] === 0xd8 && buf[2] === 0xff) {
    let i = 2;
    while (i + 9 < buf.length) {
      if (buf[i] !== 0xff) { i++; continue; }
      const marker = buf[i + 1];
      if (marker === 0xd8 || marker === 0xd9 || (marker >= 0xd0 && marker <= 0xd7) || marker === 0x01) {
        i += 2;
        continue;
      }
      const len = (buf[i + 2] << 8) | buf[i + 3];
      if (len < 2 || i + 2 + len > buf.length) break;
      if (
        (marker >= 0xc0 && marker <= 0xc3) ||
        (marker >= 0xc5 && marker <= 0xc7) ||
        (marker >= 0xc9 && marker <= 0xcb) ||
        (marker >= 0xcd && marker <= 0xcf)
      ) {
        const height = (buf[i + 5] << 8) | buf[i + 6];
        const width = (buf[i + 7] << 8) | buf[i + 8];
        return { ext: "jpg", width, height };
      }
      i += 2 + len;
    }
    return null;
  }
  if (
    buf.length >= 30 &&
    buf[0] === 0x52 && buf[1] === 0x49 && buf[2] === 0x46 && buf[3] === 0x46 &&
    buf[8] === 0x57 && buf[9] === 0x45 && buf[10] === 0x42 && buf[11] === 0x50
  ) {
    const tag = String.fromCharCode(buf[12], buf[13], buf[14], buf[15]);
    if (tag === "VP8 " && buf[23] === 0x9d && buf[24] === 0x01 && buf[25] === 0x2a) {
      return {
        ext: "webp",
        width: (buf[26] | (buf[27] << 8)) & 0x3fff,
        height: (buf[28] | (buf[29] << 8)) & 0x3fff,
      };
    }
    if (tag === "VP8L" && buf[20] === 0x2f) {
      const b0 = buf[21], b1 = buf[22], b2 = buf[23], b3 = buf[24];
      return {
        ext: "webp",
        width: 1 + (((b1 & 0x3f) << 8) | b0),
        height: 1 + (((b3 & 0x0f) << 10) | (b2 << 2) | ((b1 & 0xc0) >> 6)),
      };
    }
    if (tag === "VP8X") {
      return {
        ext: "webp",
        width: 1 + (buf[24] | (buf[25] << 8) | (buf[26] << 16)),
        height: 1 + (buf[27] | (buf[28] << 8) | (buf[29] << 16)),
      };
    }
  }
  return null;
}

function detectWebpEncoder(): "cwebp" | "ffmpeg" | null {
  if (Bun.which("cwebp")) return "cwebp";
  if (Bun.which("ffmpeg")) return "ffmpeg";
  return null;
}

function encodeWebpVariant(
  encoder: "cwebp" | "ffmpeg",
  inPath: string,
  outPath: string,
  srcWidth: number,
  maxWidth: number
): void {
  const args =
    encoder === "cwebp"
      ? [
          "cwebp",
          "-quiet",
          "-q",
          "86",
          "-m",
          "6",
          "-metadata",
          "none",
          ...(srcWidth > maxWidth ? ["-resize", String(maxWidth), "0"] : []),
          inPath,
          "-o",
          outPath,
        ]
      : [
          "ffmpeg",
          "-y",
          "-loglevel",
          "error",
          "-protocol_whitelist",
          "file",
          "-i",
          inPath,
          "-frames:v",
          "1",
          "-vf",
          `scale='min(${maxWidth},iw)':-2:flags=lanczos`,
          "-c:v",
          "libwebp",
          "-q:v",
          "86",
          "-compression_level",
          "6",
          "-map_metadata",
          "-1",
          outPath,
        ];
  const proc = Bun.spawnSync(args, { stdout: "pipe", stderr: "pipe" });
  if (proc.exitCode !== 0 || !existsSync(outPath)) {
    throw new Error(`${encoder} failed (${proc.exitCode}): ${proc.stderr.toString().trim()}`);
  }
}

async function fetchBoundedImageOnce(startUrl: string): Promise<Uint8Array> {
  let current = startUrl;
  for (let hop = 0; hop <= MAX_MIRROR_REDIRECTS; hop++) {
    const parsed = isAllowedImageUrl(current);
    if (!parsed) throw new Error(`disallowed image URL: ${current}`);
    let res: Response;
    try {
      res = await fetch(parsed.href, {
        redirect: "manual",
        signal: AbortSignal.timeout(15000),
        headers: { accept: "image/webp,image/png,image/jpeg" },
      });
    } catch (err) {
      throw new RetryableMirrorError(err instanceof Error ? err.message : String(err));
    }
    if (res.status >= 300 && res.status < 400) {
      const loc = res.headers.get("location");
      await res.body?.cancel().catch(() => {});
      if (!loc) throw new Error(`redirect without location from ${current}`);
      current = new URL(loc, parsed).href;
      continue;
    }
    if (!res.ok) {
      await res.body?.cancel().catch(() => {});
      const msg = `HTTP ${res.status} for ${current}`;
      throw isRetryableMirrorStatus(res.status) ? new RetryableMirrorError(msg) : new Error(msg);
    }
    const cl = Number(res.headers.get("content-length") ?? "0");
    if (Number.isFinite(cl) && cl > MAX_MIRROR_BYTES) {
      await res.body?.cancel().catch(() => {});
      throw new Error(`image exceeds ${MAX_MIRROR_BYTES} bytes (${cl})`);
    }
    const reader = res.body?.getReader();
    if (!reader) throw new Error(`empty body for ${current}`);
    const chunks: Uint8Array[] = [];
    let total = 0;
    while (true) {
      let next: Awaited<ReturnType<typeof reader.read>>;
      try {
        next = await reader.read();
      } catch (err) {
        throw new RetryableMirrorError(err instanceof Error ? err.message : String(err));
      }
      const { done, value } = next;
      if (done) break;
      total += value.byteLength;
      if (total > MAX_MIRROR_BYTES) {
        await reader.cancel().catch(() => {});
        throw new Error(`image exceeds ${MAX_MIRROR_BYTES} bytes`);
      }
      chunks.push(value);
    }
    const out = new Uint8Array(total);
    let offset = 0;
    for (const c of chunks) {
      out.set(c, offset);
      offset += c.byteLength;
    }
    return out;
  }
  throw new Error(`too many redirects for ${startUrl}`);
}

function fetchBoundedImage(startUrl: string): Promise<Uint8Array> {
  return withMirrorRetry(() => fetchBoundedImageOnce(startUrl));
}

const mirroredCache = new Map<string, string>();
let mirroredCount = 0;
const webpEncoder = detectWebpEncoder();

/**
 * Mirrors an allowlisted external registry cover/banner into same-origin responsive WebP
 * variants (1280w, 640w, 240w) for the website only. public/registry/v1/*.json keeps the
 * author's original URL untouched.
 */
async function mirrorDisplayImage(raw: unknown, slug: string): Promise<string | null> {
  if (typeof raw !== "string" || !raw) return null;
  if (!raw.startsWith("https://") || raw.startsWith(`${ORIGIN}/`)) return raw;
  if (genTsArgIdx >= 0 && process.env.MIRROR_REGISTRY_MEDIA !== "1") return raw;
  const cached = mirroredCache.get(raw);
  if (cached) return cached;

  if (!isAllowedImageUrl(raw)) {
    console.warn(`[gen_registry] skipping non-allowlisted external image: ${raw}`);
    return raw;
  }

  const hasher = new Bun.CryptoHasher("sha256");
  hasher.update(raw);
  const hash12 = hasher.digest("hex").slice(0, 12);
  const safeSlug = slug.toLowerCase().replace(/[^a-z0-9-]+/g, "-").replace(/^-|-$/g, "").slice(0, 40) || "item";
  const fileName = `${safeSlug}-${hash12}.webp`;
  const fullOut = join(MEDIA_ROOT, "registry", fileName);
  const thumbOut = join(MEDIA_ROOT, "thumbs", "registry", fileName);
  const miniOut = join(MEDIA_ROOT, "thumbs-sm", "registry", fileName);
  const publicUrl = `/media/registry/${fileName}`;

  if (existsSync(fullOut) && existsSync(thumbOut) && existsSync(miniOut)) {
    mirroredCache.set(raw, publicUrl);
    return publicUrl;
  }

  if (!webpEncoder) {
    const msg = `[gen_registry] cannot mirror ${raw}: neither cwebp nor ffmpeg is installed.`;
    if (REQUIRE_MEDIA_MIRROR) throw new Error(msg);
    console.warn(msg);
    return raw;
  }

  const tmp = mkdtempSync(join(tmpdir(), "marrow-reg-img-"));
  try {
    const bytes = await fetchBoundedImage(raw);
    const info = sniffImage(bytes);
    if (!info || info.width <= 0 || info.height <= 0 || info.width > MAX_MIRROR_DIM || info.height > MAX_MIRROR_DIM) {
      throw new Error(`unsupported or oversized image header (${info ? `${info.width}x${info.height}` : "unknown"})`);
    }
    const inPath = join(tmp, `src.${info.ext}`);
    writeFileSync(inPath, bytes);
    mkdirSync(join(MEDIA_ROOT, "registry"), { recursive: true });
    mkdirSync(join(MEDIA_ROOT, "thumbs", "registry"), { recursive: true });
    mkdirSync(join(MEDIA_ROOT, "thumbs-sm", "registry"), { recursive: true });
    encodeWebpVariant(webpEncoder, inPath, fullOut, info.width, 1280);
    encodeWebpVariant(webpEncoder, inPath, thumbOut, info.width, 640);
    encodeWebpVariant(webpEncoder, inPath, miniOut, info.width, 240);
    mirroredCache.set(raw, publicUrl);
    mirroredCount++;
    return publicUrl;
  } catch (err) {
    rmSync(fullOut, { force: true });
    rmSync(thumbOut, { force: true });
    rmSync(miniOut, { force: true });
    const msg = `[gen_registry] failed to mirror ${raw}: ${err instanceof Error ? err.message : String(err)}`;
    if (REQUIRE_MEDIA_MIRROR) throw new Error(msg);
    console.warn(msg);
    return raw;
  } finally {
    rmSync(tmp, { recursive: true, force: true });
  }
}

// Slim site-bundle copies of registry entries (public/registry/v1/*.json stays untouched and complete).
const siteMods = await Promise.all(
  mods.map(async (m) => ({
    id: m.id,
    name: m.name,
    summary: m.summary,
    category: m.category,
    categories: m.categories,
    mc_versions: m.mc_versions,
    author: m.author,
    official: Boolean(m.official),
    ...(m.upstream ? { upstream: m.upstream } : {}),
    license: m.license,
    side: m.side,
    repo: m.repo,
    cover: await mirrorDisplayImage(m.cover, String(m.id ?? "mod")),
    permissions: m.permissions,
    needs_pc_access: Boolean(m.needs_pc_access),
    versions: Array.isArray(m.versions)
      ? m.versions.map((v: any) => ({
          version: v.version,
          mc: v.mc,
          released: v.released,
          ...(v.notes ? { notes: v.notes } : {}),
          ...(v.yanked ? { yanked: true } : {}),
          ...(Array.isArray(v.caps) ? { caps: v.caps } : {}),
          ...(v.needs_pc_access ? { needs_pc_access: true } : {}),
          ...(typeof v.sdk_schema_hash === "string" ? { sdk_schema_hash: v.sdk_schema_hash } : {}),
          layers: Array.isArray(v.layers)
            ? v.layers.map((l: any) => ({
                kind: l.kind,
                ...(typeof l.marrow_version === "string" && l.marrow_version
                  ? { marrow_version: l.marrow_version }
                  : {}),
              }))
            : [],
        }))
      : [],
  }))
);

const sitePacks = await Promise.all(
  packs.map(async (p) => ({
    ...p,
    banner: await mirrorDisplayImage(p.banner, String(p.id ?? "pack")),
  }))
);

const siteShaders = await Promise.all(
  shaders.map(async (s) => ({
    ...s,
    before: await mirrorDisplayImage(s.before, `${String(s.id ?? "shader")}-before`),
    after: await mirrorDisplayImage(s.after, `${String(s.id ?? "shader")}-after`),
  }))
);

const siteRuntime = {
  mc: runtime.mc,
  jdk: runtime.jdk,
  blood: runtime.blood,
  marrow_abi: runtime.marrow_abi,
  latest: runtime.latest,
  tracks: runtime.tracks,
  releases: Array.isArray(runtime.releases)
    ? runtime.releases.map((r: any) => ({
        tag: r.tag,
        version: r.version,
        channel: r.channel,
        mc: r.mc,
        host: r.host,
        blood: r.blood,
        jdk: r.jdk,
        marrow_abi: r.marrow_abi,
        released: r.released,
        url: r.url,
      }))
    : [],
};

const changelogTags = changelogEntries.map((e) => e.tag).filter((t): t is string => Boolean(t));
const genDir = resolve(GEN_TS_PATH, "..");
mkdirSync(genDir, { recursive: true });
const genTs = [
  "// Auto-generated by site/scripts/gen_registry.ts. Do not edit by hand.",
  `export const REGISTRY_MODS = ${JSON.stringify(siteMods)} as const;`,
  `export const REGISTRY_PACKS = ${JSON.stringify(sitePacks)} as const;`,
  `export const REGISTRY_SHADERS = ${JSON.stringify(siteShaders)} as const;`,
  `export const REGISTRY_RUNTIME = ${JSON.stringify(siteRuntime)} as const;`,
  `export const CHANGELOG_TAGS = ${JSON.stringify(changelogTags)} as const;`,
  "",
].join("\n");
writeFileSync(GEN_TS_PATH, genTs, "utf8");

const changelogTs = [
  "// Auto-generated by site/scripts/gen_registry.ts. Do not edit by hand.",
  `export const CHANGELOG_ENTRIES = ${JSON.stringify(changelogEntries)} as const;`,
  "",
].join("\n");
writeFileSync(join(genDir, "changelog.ts"), changelogTs, "utf8");

const indexBytes = Buffer.byteLength(JSON.stringify(index), "utf8");
console.log(
  `[gen_registry] source=${useExternal ? REGISTRY_DIR : "catalogSeed.ts"} mods=${mods.length} packs=${packs.length} shaders=${shaders.length} mirrored=${mirroredCount} index=${indexBytes}B total=${totalBytes}B`
);