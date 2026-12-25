/**
 * Pure parsing, validation, and formatting helpers for `/packs/shared/` links.
 *
 * Kept free of generated catalog imports so unit tests run before `gen:registry`
 * and callers remain safe during SSR/prerendering.
 */

/** Maximum UTF-8 byte length for a shared pack name (matches launcher `NAME_MAX`). */
export const MAX_SHARED_NAME_BYTES = 64;

/** Maximum code-point length for a shared pack summary. */
export const MAX_SHARED_SUMMARY_CHARS = 140;

/** Maximum length for a single mod or shader ID in a shared link. */
export const MAX_SHARED_ID_LENGTH = 64;

/** Maximum combined count of mods and shaders in a shared link (matches launcher `MODS_MAX`). */
export const MAX_SHARED_ITEMS = 2_000;

export const DEFAULT_SHARED_PACK_NAME = "Shared Pack";
export const DEFAULT_SHARED_PACK_SUMMARY = "Custom pack shared by link.";

// Lowercase ASCII letters, digits, hyphens, and underscores; cannot start with '-'
// (blocks CLI flag injection such as `--allow-pc-access`) and capped at 64 chars.
const SHARED_ID_RE = /^[a-z0-9_][a-z0-9_-]{0,63}$/;

// Windows reserved device names rejected by both the CLI and launcher.
const WINDOWS_DEVICE_RE = /^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])$/;

const ASCII_CONTROL_RE = /[\u0000-\u001f\u007f]/g;

const utf8Encoder = new TextEncoder();

export interface ParsedSharedPack {
  name: string;
  summary: string;
  bannerIndex: number;
  modIds: string[];
  shaderIds: string[];
  ignoredModCount: number;
  ignoredShaderCount: number;
}

export type PackPermissionTone = "ok" | "warn" | "muted";

export interface PackPermissionSummary {
  tone: PackPermissionTone;
  label: string;
  detail: string;
}

/** Own-property lookup so keys like `constructor` or `__proto__` never hit `Object.prototype`. */
export function lookupOwn<T>(record: Readonly<Record<string, T>>, key: string): T | undefined {
  return Object.hasOwn(record, key) ? record[key] : undefined;
}

/** Returns true when `id` is a safe shared-link mod or shader ID. */
export function isValidSharedId(id: string): boolean {
  return id.length <= MAX_SHARED_ID_LENGTH && SHARED_ID_RE.test(id) && !WINDOWS_DEVICE_RE.test(id);
}

function truncateUtf8Bytes(text: string, maxBytes: number): string {
  let used = 0;
  let out = "";
  for (const ch of text) {
    const len = utf8Encoder.encode(ch).byteLength;
    if (used + len > maxBytes) break;
    used += len;
    out += ch;
  }
  return out;
}

/** Strips ASCII control characters, trims, and caps a shared pack name to 64 UTF-8 bytes. */
export function sanitizeSharedPackName(raw: string | null | undefined): string {
  if (!raw) return DEFAULT_SHARED_PACK_NAME;
  const cleaned = raw.replace(ASCII_CONTROL_RE, "").trim();
  const clipped = truncateUtf8Bytes(cleaned, MAX_SHARED_NAME_BYTES).trim();
  return clipped || DEFAULT_SHARED_PACK_NAME;
}

/** Strips ASCII control characters, trims, and caps a shared pack summary to 140 characters. */
export function sanitizeSharedPackSummary(raw: string | null | undefined): string {
  if (!raw) return DEFAULT_SHARED_PACK_SUMMARY;
  const cleaned = raw.replace(ASCII_CONTROL_RE, "").trim();
  const clipped = Array.from(cleaned).slice(0, MAX_SHARED_SUMMARY_CHARS).join("").trim();
  return clipped || DEFAULT_SHARED_PACK_SUMMARY;
}

function dedupeValidIds(ids: readonly string[], limit: number): string[] {
  if (limit <= 0) return [];
  const out: string[] = [];
  const seen = new Set<string>();
  for (const id of ids) {
    if (out.length >= limit) break;
    if (!isValidSharedId(id) || seen.has(id)) continue;
    seen.add(id);
    out.push(id);
  }
  return out;
}

/**
 * Parses a `/packs/shared/` route path (or `?query` string) into validated,
 * deduplicated, bounded fields. Never substitutes default mods when `mods` is
 * missing, empty, or contains only unknown IDs.
 */
export function parseSharedPackQuery(fullPath: string): ParsedSharedPack {
  const hashIdx = fullPath.indexOf("#");
  const withoutHash = hashIdx >= 0 ? fullPath.slice(0, hashIdx) : fullPath;
  const qIdx = withoutHash.indexOf("?");
  const params = new URLSearchParams(qIdx >= 0 ? withoutHash.slice(qIdx + 1) : "");

  const name = sanitizeSharedPackName(params.get("name"));
  const summary = sanitizeSharedPackSummary(params.get("desc"));

  const rawBanner = (params.get("banner") ?? "").trim();
  const parsedBanner = /^\d+$/.test(rawBanner) ? Number(rawBanner) : 0;
  const bannerIndex = Number.isSafeInteger(parsedBanner) ? parsedBanner : 0;

  const modIds: string[] = [];
  const seenMods = new Set<string>();
  let ignoredModCount = 0;
  const rawMods = params.get("mods");
  if (rawMods !== null && rawMods !== "") {
    for (const token of rawMods.split(",")) {
      if (token === "") continue;
      if (!isValidSharedId(token)) {
        ignoredModCount += 1;
        continue;
      }
      if (seenMods.has(token)) continue;
      if (modIds.length >= MAX_SHARED_ITEMS) break;
      seenMods.add(token);
      modIds.push(token);
    }
  }

  const shaderLimit = Math.max(0, MAX_SHARED_ITEMS - modIds.length);
  const shaderIds: string[] = [];
  const seenShaders = new Set<string>();
  let ignoredShaderCount = 0;

  const addShader = (token: string): boolean => {
    if (token === "") return true;
    if (!isValidSharedId(token)) {
      ignoredShaderCount += 1;
      return true;
    }
    if (seenShaders.has(token)) return true;
    if (shaderIds.length >= shaderLimit) return false;
    seenShaders.add(token);
    shaderIds.push(token);
    return true;
  };

  // Prefer the ordered `shaders` list when present, and also keep a valid
  // single `shader` parameter (deduplicated) so neither form is lost.
  const rawShaders = params.get("shaders");
  if (rawShaders !== null && rawShaders !== "") {
    for (const token of rawShaders.split(",")) {
      if (!addShader(token)) break;
    }
  }
  const rawShader = params.get("shader");
  if (rawShader !== null && rawShader !== "") {
    addShader(rawShader);
  }

  return {
    name,
    summary,
    bannerIndex,
    modIds,
    shaderIds,
    ignoredModCount,
    ignoredShaderCount,
  };
}

/**
 * Builds the `marrow://install/shared?...` deep link from validated IDs.
 *
 * Emits `shader=<first>` whenever at least one shader is present, and adds
 * `shaders=<all>` when multiple shaders are present so both single-shader and
 * multi-shader launcher builds preserve them. Returns `""` when there are no
 * valid mods because the launcher requires at least one mod in a shared link.
 */
export function buildSharedPackDeepLink(
  name: string,
  modIds: readonly string[],
  shaderIds: readonly string[] = [],
): string {
  const validMods = dedupeValidIds(modIds, MAX_SHARED_ITEMS);
  if (validMods.length === 0) return "";
  const validShaders = dedupeValidIds(shaderIds, MAX_SHARED_ITEMS - validMods.length);
  const safeName = sanitizeSharedPackName(name);

  const parts = [
    `name=${encodeURIComponent(safeName)}`,
    `mods=${encodeURIComponent(validMods.join(","))}`,
  ];
  if (validShaders.length > 0) {
    parts.push(`shader=${encodeURIComponent(validShaders[0])}`);
    if (validShaders.length > 1) {
      parts.push(`shaders=${encodeURIComponent(validShaders.join(","))}`);
    }
  }
  return `marrow://install/shared?${parts.join("&")}`;
}

/**
 * Builds the `marrow add ...` CLI command for a shared pack from validated IDs.
 *
 * Only pass verified `kind === "look"` shader IDs in `lookShaderIds`: the CLI's
 * `marrow add shader:<id>` currently installs `look` presets only and exits with
 * an error on `signature` or `pack` shaders before installing mods.
 */
export function buildSharedPackCliCommand(
  modIds: readonly string[],
  lookShaderIds: readonly string[] = [],
): string {
  const validMods = dedupeValidIds(modIds, MAX_SHARED_ITEMS);
  if (validMods.length === 0) return "";
  const validLooks = dedupeValidIds(lookShaderIds, MAX_SHARED_ITEMS - validMods.length);
  const args = [...validMods, ...validLooks.map((id) => `shader:${id}`)];
  return `marrow add ${args.join(" ")}`;
}

/** Formats the note shown when a shared pack references IDs missing from this build's catalog. */
export function formatUnknownCatalogNote(count: number, kind: "mod" | "shader"): string {
  if (count <= 0) return "";
  if (count === 1) {
    return `1 ${kind} is not in this page's catalog yet; Marrow will look it up in the registry.`;
  }
  return `${count} ${kind}s are not in this page's catalog yet; Marrow will look them up in the registry.`;
}

/**
 * Computes honest permission status copy for a pack.
 *
 * Never claims a pack stays inside Minecraft or cannot access the user's PC when
 * any known mod asks for PC access, when any mod is missing from the page's
 * catalog, or when the pack has no mods.
 */
export function getPackPermissionSummary(opts: {
  knownCount: number;
  pcAccessCount: number;
  unknownCount: number;
}): PackPermissionSummary {
  const knownCount = Math.max(0, opts.knownCount);
  const pcAccessCount = Math.max(0, Math.min(knownCount, opts.pcAccessCount));
  const unknownCount = Math.max(0, opts.unknownCount);

  if (knownCount === 0 && unknownCount === 0) {
    return {
      tone: "muted",
      label: "No mods listed",
      detail: "Add at least one mod to check permissions.",
    };
  }

  if (pcAccessCount > 0 && unknownCount > 0) {
    const knownPart =
      pcAccessCount === 1 ? "1 known mod asks for PC access" : `${pcAccessCount} known mods ask for PC access`;
    const unknownPart =
      unknownCount === 1
        ? "1 mod is not in this catalog yet"
        : `${unknownCount} mods are not in this catalog yet`;
    return {
      tone: "warn",
      label: "Asks for PC access",
      detail: `${knownPart}, and ${unknownPart}. Marrow will check all permissions before playing.`,
    };
  }

  if (pcAccessCount > 0) {
    if (knownCount === 1) {
      return {
        tone: "warn",
        label: "Asks for PC access",
        detail: "This mod asks for PC access. Review permissions in Marrow before playing.",
      };
    }
    const verb = pcAccessCount === 1 ? "mods asks" : "mods ask";
    return {
      tone: "warn",
      label: "Asks for PC access",
      detail: `${pcAccessCount} of the ${knownCount} ${verb} for PC access. Review permissions in Marrow before playing.`,
    };
  }

  if (unknownCount > 0) {
    if (knownCount === 0) {
      const subject = unknownCount === 1 ? "This mod is" : `These ${unknownCount} mods are`;
      const pronoun = unknownCount === 1 ? "its" : "their";
      return {
        tone: "warn",
        label: "Not checked yet",
        detail: `${subject} not in this catalog yet. Marrow will check ${pronoun} permissions before playing.`,
      };
    }
    const knownPart =
      knownCount === 1 ? "1 known mod stays inside Minecraft." : `${knownCount} known mods stay inside Minecraft.`;
    const unknownPart =
      unknownCount === 1
        ? "1 mod is not in this catalog yet; Marrow will check its permissions before playing."
        : `${unknownCount} mods are not in this catalog yet; Marrow will check their permissions before playing.`;
    return {
      tone: "warn",
      label: "Not fully checked",
      detail: `${knownPart} ${unknownPart}`,
    };
  }

  return {
    tone: "ok",
    label: "Stays inside Minecraft",
    detail:
      knownCount === 1
        ? "This mod cannot access your files or PC."
        : `None of the ${knownCount} mods can access your files or PC.`,
  };
}
