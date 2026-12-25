/**
 * Single source of truth for /mods, /packs, and /shaders.
 *
 * Merges `site/src/generated/registry.ts` (emitted from MarrowMC/registry by
 * `site/scripts/gen_registry.ts`) with optional rich local editorial media
 * (looping videos, gallery captions, tight crop zoom) from `catalogSeed.ts`.
 * Any new mod, pack, or shader merged into MarrowMC/registry automatically
 * appears on the site and in SSR prerendering with zero edits here.
 */
import {
  REGISTRY_MODS,
  REGISTRY_PACKS,
  REGISTRY_SHADERS,
} from "../generated/registry";
import { hasHostCaps, resolveDisplayPermissions } from "../lib/capabilities";
import { collectMcVersions } from "../lib/modFilters";
import {
  CATALOG_MC_VERSION,
  clampLookParams,
  isModCategory,
  MOD_CATEGORY_LABELS,
  MOD_SIDE_LABELS,
  normalizeModCategories,
  PACK_BANNERS,
  resolveModMcVersions,
  SEED_MODS,
  SEED_PACKS,
  SEED_SHADERS,
  SEED_SIGNATURE_SHADERS,
  VANILLA_SHADER_BEFORE,
  type CatalogMod,
  type CatalogPack,
  type CatalogShader,
  type LookParams,
  type ModCategory,
  type RegistryModSide,
  type SignatureCategory,
  type SignatureShader,
} from "./catalogSeed";

export * from "./catalogSeed";
export * from "../lib/capabilities";

function toLocalMedia(url: string | null | undefined): string | null {
  if (!url) return null;
  if (url.startsWith("https://marrowmc.com/media/")) {
    return url.slice("https://marrowmc.com".length);
  }
  return url;
}

function latestNonYanked(versions: readonly any[] | undefined): any | null {
  if (!Array.isArray(versions)) return null;
  for (let i = versions.length - 1; i >= 0; i--) {
    if (!versions[i]?.yanked) return versions[i];
  }
  return null;
}

const seedModMap = new Map(SEED_MODS.map((m) => [m.id, m]));
const seedPackMap = new Map(SEED_PACKS.map((p) => [p.id, p]));
const seedShaderMap = new Map(SEED_SHADERS.map((s) => [s.id, s]));

function mergeMods(): CatalogMod[] {
  const out: CatalogMod[] = [];
  for (const r of REGISTRY_MODS as readonly any[]) {
    const seed = seedModMap.get(r.id);
    const cat: ModCategory = isModCategory(r.category) ? r.category : "utility";
    const categories = normalizeModCategories(cat, r.categories ?? seed?.categories);
    const categoryLabels = categories.map((c) => MOD_CATEGORY_LABELS[c]);
    const latest = latestNonYanked(r.versions);
    const latestCaps = Array.isArray(latest?.caps)
      ? latest.caps.filter((c: unknown): c is string => typeof c === "string")
      : undefined;
    const legacyPermissions =
      Array.isArray(r.permissions) && r.permissions.length > 0 ? r.permissions : seed?.permissions;
    const sideKey: RegistryModSide =
      r.side === "client" || r.side === "server" ? r.side : "both";
    const coverSrc = toLocalMedia(r.cover);
    const versions =
      Array.isArray(r.versions) && r.versions.length > 0
        ? r.versions
            .filter((v: any) => !v.yanked)
            .map((v: any) => ({
              version: String(v.version),
              mc: String(v.mc ?? CATALOG_MC_VERSION),
              released: String(v.released ?? ""),
              notes: String(v.notes ?? ""),
              sourceUrl: String(r.repo ?? ""),
              ...(Array.isArray(v.caps)
                ? { caps: v.caps.filter((c: unknown): c is string => typeof c === "string") }
                : {}),
              ...(typeof v.sdk_schema_hash === "string" ? { sdkSchemaHash: v.sdk_schema_hash } : {}),
              parts: (v.layers ?? []).map((l: any) => {
                const k = String(l.kind ?? "");
                if (k === "code") {
                  return { label: "Mod code", kind: "code" as const, note: "Updated on bugfixes" };
                }
                if (k === "assets") {
                  return { label: "Textures & models", kind: "assets" as const, note: "Reused when unchanged" };
                }
                if (k.startsWith("clot-")) {
                  const targetLabel =
                    k === "clot-windows-x86_64"
                      ? "Ready-built (Windows x64)"
                      : k === "clot-linux-x86_64"
                        ? "Ready-built (Linux x64)"
                        : k === "clot-macos-arm64"
                          ? "Ready-built (macOS ARM64)"
                          : `Ready-built (${k.slice(5)})`;
                  const note =
                    typeof l.marrow_version === "string" && l.marrow_version
                      ? `Built by registry CI (Marrow ${l.marrow_version})`
                      : "Built by registry CI";
                  return { label: targetLabel, kind: "clot" as const, note };
                }
                return { label: k, kind: "assets" as const, note: "Reused when unchanged" };
              }),
            }))
            .reverse()
        : seed?.versions ?? [];

    const mc = String(latest?.mc ?? seed?.mc ?? CATALOG_MC_VERSION);
    const mcVersions = resolveModMcVersions(r.mc_versions, r.versions, mc);

    out.push({
      id: r.id,
      name: r.name,
      summary: r.summary,
      category: cat,
      categoryLabel: MOD_CATEGORY_LABELS[cat],
      categories,
      categoryLabels,
      author: r.author ?? "Community",
      official: Boolean(r.official),
      upstream: r.upstream ?? seed?.upstream,
      license: r.license ?? seed?.license ?? "MIT",
      side: MOD_SIDE_LABELS[sideKey],
      version: latest?.version ?? seed?.version ?? "0.0.1",
      mc,
      mcVersions,
      repoUrl: r.repo ?? seed?.repoUrl ?? `https://github.com/MarrowMC/${r.id}`,
      ...(latestCaps ? { caps: latestCaps } : {}),
      permissions: resolveDisplayPermissions(latestCaps, legacyPermissions),
      needsPcAccess: Boolean(
        r.needs_pc_access || latest?.needs_pc_access || (latestCaps && hasHostCaps(latestCaps))
      ),
      cover: seed?.cover ?? (coverSrc ? { src: coverSrc, alt: `${r.name} preview` } : null),
      gallery: seed?.gallery ?? (coverSrc ? [{ src: coverSrc, alt: `${r.name} preview` }] : []),
      overview: seed?.overview ?? [r.summary],
      highlights: seed?.highlights ?? [],
      versions,
    });
  }
  const order = new Map(SEED_MODS.map((m, i) => [m.id, i]));
  out.sort((a, b) => {
    const oa = order.get(a.id) ?? 9999;
    const ob = order.get(b.id) ?? 9999;
    return oa !== ob ? oa - ob : a.name.localeCompare(b.name);
  });
  return out;
}

function mergePacks(): CatalogPack[] {
  const out: CatalogPack[] = [];
  for (const r of REGISTRY_PACKS as readonly any[]) {
    const seed = seedPackMap.get(r.id);
    const latest = latestNonYanked(r.versions);
    const bannerSrc = toLocalMedia(r.banner);
    out.push({
      id: r.id,
      name: r.name,
      summary: r.summary,
      author: r.author ?? "Community",
      official: Boolean(r.official),
      version: latest?.version ?? seed?.version ?? "0.0.1",
      mc: latest?.mc ?? r.mc ?? CATALOG_MC_VERSION,
      banner: seed?.banner ?? (bannerSrc ? { src: bannerSrc, alt: `${r.name} banner` } : PACK_BANNERS[0]),
      modIds: Array.isArray(latest?.mods) ? latest.mods.map((m: any) => String(m.id)) : seed?.modIds ?? [],
      recommendedShader: r.recommended_shader ?? seed?.recommendedShader,
      overview: seed?.overview ?? [r.summary],
    });
  }
  const order = new Map(SEED_PACKS.map((p, i) => [p.id, i]));
  out.sort((a, b) => {
    const oa = order.get(a.id) ?? 9999;
    const ob = order.get(b.id) ?? 9999;
    return oa !== ob ? oa - ob : a.name.localeCompare(b.name);
  });
  return out;
}

function mergeShaders(): CatalogShader[] {
  const out: CatalogShader[] = [];
  for (const r of REGISTRY_SHADERS as readonly any[]) {
    if (r?.kind === "signature") continue;
    const seed = seedShaderMap.get(r.id);
    const latest = latestNonYanked(r.versions);
    const params: LookParams = clampLookParams(latest?.params ?? seed?.params ?? {});
    out.push({
      id: r.id,
      name: r.name,
      summary: r.summary,
      kind: r.kind === "pack" ? "pack" : "look",
      author: r.author ?? "Community",
      official: Boolean(r.official),
      license: r.license ?? "MIT",
      version: latest?.version ?? seed?.version ?? "0.0.1",
      mc: latest?.mc ?? CATALOG_MC_VERSION,
      beforeSrc: toLocalMedia(r.before) ?? seed?.beforeSrc ?? VANILLA_SHADER_BEFORE,
      afterSrc: toLocalMedia(r.after) ?? seed?.afterSrc ?? null,
      params,
      overview: seed?.overview ?? [r.summary],
    });
  }
  const order = new Map(SEED_SHADERS.map((s, i) => [s.id, i]));
  out.sort((a, b) => {
    const oa = order.get(a.id) ?? 9999;
    const ob = order.get(b.id) ?? 9999;
    return oa !== ob ? oa - ob : a.name.localeCompare(b.name);
  });
  return out;
}

export const CATALOG_MODS: readonly CatalogMod[] = mergeMods();
export const CATALOG_MC_VERSIONS: readonly string[] = collectMcVersions(CATALOG_MODS, CATALOG_MC_VERSION);
export const MOD_BY_ID: Record<string, CatalogMod> = Object.fromEntries(CATALOG_MODS.map((m) => [m.id, m]));

export const CATALOG_PACKS: readonly CatalogPack[] = mergePacks();
export const PACK_BY_ID: Record<string, CatalogPack> = Object.fromEntries(CATALOG_PACKS.map((p) => [p.id, p]));

export const CATALOG_SHADERS: readonly CatalogShader[] = mergeShaders();
export const SHADER_BY_ID: Record<string, CatalogShader> = Object.fromEntries(CATALOG_SHADERS.map((s) => [s.id, s]));

const SIGNATURE_CATEGORIES = new Set<SignatureCategory>([
  "Photoreal",
  "Vanilla+",
  "Painterly",
  "Stylized",
  "Retro",
  "Film",
  "Fast",
]);
const seedSignatureMap = new Map(SEED_SIGNATURE_SHADERS.map((s) => [s.id, s]));

function mergeSignatureShaders(): readonly SignatureShader[] {
  const raw = (REGISTRY_SHADERS as readonly any[]).filter((r) => r?.kind === "signature");
  if (raw.length === 0) {
    return SEED_SIGNATURE_SHADERS;
  }
  const out: SignatureShader[] = [];
  for (const r of raw) {
    if (typeof r.id !== "string") continue;
    const seed = seedSignatureMap.get(r.id);
    const name = typeof r.name === "string" && r.name.trim() ? r.name : (seed?.name ?? r.id);
    const summary = typeof r.summary === "string" && r.summary.trim() ? r.summary : (seed?.summary ?? "");
    const category: SignatureCategory =
      typeof r.category === "string" && SIGNATURE_CATEGORIES.has(r.category as SignatureCategory)
        ? (r.category as SignatureCategory)
        : (seed?.category ?? "Stylized");
    const beforeSrc = toLocalMedia(r.before) ?? seed?.beforeSrc ?? VANILLA_SHADER_BEFORE;
    const afterSrc = toLocalMedia(r.after) ?? seed?.afterSrc ?? VANILLA_SHADER_BEFORE;
    const catalogId = Number.isSafeInteger(r.preset) ? Number(r.preset) : (seed?.catalogId ?? 0);
    const about = Array.isArray(r.about)
      ? r.about.filter((p: unknown): p is string => typeof p === "string" && p.trim().length > 0)
      : [];
    out.push({
      id: r.id,
      catalogId,
      name,
      summary,
      category,
      style: seed?.style ?? "Built-in",
      sky: seed?.sky ?? "Physical",
      clouds: seed?.clouds ?? "Built-in",
      water: seed?.water ?? "Built-in",
      tonemap: seed?.tonemap ?? "aces",
      beforeSrc,
      beforeAlt: seed?.beforeAlt ?? `Vanilla Minecraft ${CATALOG_MC_VERSION} scene`,
      afterSrc,
      afterAlt: seed?.afterAlt ?? `${name} Signature Shader on Minecraft ${CATALOG_MC_VERSION}`,
      overview: about.length > 0 ? about : (seed?.overview ?? [summary]),
      ...(seed?.gallery ? { gallery: seed.gallery } : {}),
    });
  }
  if (out.length === 0) return SEED_SIGNATURE_SHADERS;
  out.sort((a, b) => {
    const ap = a.catalogId > 0 ? a.catalogId : Number.MAX_SAFE_INTEGER;
    const bp = b.catalogId > 0 ? b.catalogId : Number.MAX_SAFE_INTEGER;
    return ap !== bp ? ap - bp : a.name.localeCompare(b.name);
  });
  return out;
}

export const SIGNATURE_SHADERS: readonly SignatureShader[] = mergeSignatureShaders();
export const SIGNATURE_SHADER_BY_ID: Record<string, SignatureShader> = Object.fromEntries(
  SIGNATURE_SHADERS.map((s) => [s.id, s])
);