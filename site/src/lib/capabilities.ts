/**
 * Canonical Marrow capability names and player-facing permission labels.
 *
 * Mirrors `packages/core/manifest/caps.blood` (17 engine capabilities on bits
 * 0..15 and 19, plus 3 privileged host capabilities on bits 16..18) and
 * `CAP_PERMISSIONS` in `MarrowMC/registry/scripts/validate.ts`. Keep in sync.
 */

export const ENGINE_CAPS = [
  "Render",
  "WorldRead",
  "WorldWrite",
  "Input",
  "Hud",
  "Assets",
  "Net",
  "Gen",
  "Machine",
  "Host",
  "InputWrite",
  "MenuWrite",
  "Save",
  "Audio",
  "Mic",
  "Files",
  "Cache",
] as const;

export const HOST_CAPS = ["Fs", "NetRaw", "Process"] as const;

export const MARROW_CAPS = [...ENGINE_CAPS, ...HOST_CAPS] as const;

export type EngineCap = (typeof ENGINE_CAPS)[number];
export type HostCap = (typeof HOST_CAPS)[number];
export type MarrowCap = (typeof MARROW_CAPS)[number];

/**
 * One fixed, plain-English label per Marrow capability.
 * Covers all 17 engine capabilities plus the 3 privileged host capabilities.
 */
export const CAP_PERMISSION_LABELS: Record<MarrowCap, string> = {
  Render: "Graphics & effects",
  WorldRead: "Read nearby world",
  WorldWrite: "Change blocks & world",
  Input: "Keyboard & mouse input",
  Hud: "On-screen UI",
  Assets: "Read mod assets",
  Net: "Multiplayer sync",
  Gen: "World generation",
  Machine: "Machines & automation",
  Host: "Manage server & mods",
  InputWrite: "Control player input",
  MenuWrite: "Interact with open menus",
  Save: "Save mod data",
  Audio: "Play sound",
  Mic: "Use your microphone",
  Files: "Read mod config & read/write mod exports",
  Cache: "Store local cache data",
  Fs: "Read & write PC files",
  NetRaw: "Direct internet access",
  Process: "Run external programs",
};

/**
 * Player-facing display order: outside-game and sensitive capabilities appear
 * first so permissions such as microphone or PC access are never buried.
 * Matches `CAP_DISPLAY_ORDER` in `MarrowMC/registry/scripts/validate.ts`.
 */
export const CAP_DISPLAY_ORDER: readonly MarrowCap[] = [
  "Fs",
  "NetRaw",
  "Process",
  "Mic",
  "Audio",
  "InputWrite",
  "MenuWrite",
  "Host",
  "WorldWrite",
  "WorldRead",
  "Net",
  "Files",
  "Save",
  "Cache",
  "Machine",
  "Gen",
  "Render",
  "Hud",
  "Input",
  "Assets",
];

export const NO_EXTRA_PERMISSIONS_LABEL = "No extra permissions";

const HOST_CAP_SET: ReadonlySet<string> = new Set<string>(HOST_CAPS);
const DISPLAY_RANK: ReadonlyMap<string, number> = new Map(
  CAP_DISPLAY_ORDER.map((cap, idx) => [cap, idx])
);

/** Trims whitespace and strips a single leading `.` from a capability name. */
export function normalizeCapName(raw: string): string {
  const trimmed = raw.trim();
  return trimmed.startsWith(".") ? trimmed.slice(1) : trimmed;
}

/** Returns true when `raw` matches one of the 20 canonical capability names. */
export function isKnownCap(raw: string): raw is MarrowCap {
  return Object.hasOwn(CAP_PERMISSION_LABELS, raw);
}

/** Returns true when `raw` is a privileged host capability (Fs, NetRaw, Process). */
export function isHostCap(raw: string): raw is HostCap {
  return HOST_CAP_SET.has(normalizeCapName(raw));
}

/** Returns true when any entry in `caps` is a privileged host capability. */
export function hasHostCaps(caps: readonly string[]): boolean {
  return caps.some((c) => typeof c === "string" && isHostCap(c));
}

/**
 * Returns the player-facing label for a capability name.
 * Unknown future capabilities stay visible instead of being dropped.
 */
export function capPermissionLabel(raw: string): string {
  const key = normalizeCapName(raw);
  if (isKnownCap(key)) return CAP_PERMISSION_LABELS[key];
  return key;
}

/** Deduplicates and sorts capability names with sensitive capabilities first. */
export function sortCapsForDisplay(caps: readonly string[]): string[] {
  const seen = new Set<string>();
  const unique: string[] = [];
  for (const raw of caps) {
    if (typeof raw !== "string") continue;
    const key = normalizeCapName(raw);
    if (!key || seen.has(key)) continue;
    seen.add(key);
    unique.push(key);
  }
  return unique
    .map((cap, idx) => ({ cap, idx, rank: DISPLAY_RANK.get(cap) ?? Number.MAX_SAFE_INTEGER }))
    .sort((a, b) => (a.rank !== b.rank ? a.rank - b.rank : a.idx - b.idx))
    .map((item) => item.cap);
}

/** Derives deduplicated, player-facing permission labels directly from `caps`. */
export function derivePermissionsFromCaps(caps: readonly string[]): string[] {
  const out: string[] = [];
  const seen = new Set<string>();
  for (const cap of sortCapsForDisplay(caps)) {
    const label = capPermissionLabel(cap);
    if (!seen.has(label)) {
      seen.add(label);
      out.push(label);
    }
  }
  return out;
}

function cleanLegacyPermissions(legacy: readonly string[] | null | undefined): string[] {
  if (!Array.isArray(legacy)) return [];
  const out: string[] = [];
  const seen = new Set<string>();
  for (const item of legacy) {
    if (typeof item !== "string") continue;
    const trimmed = item.trim();
    if (!trimmed || seen.has(trimmed)) continue;
    seen.add(trimmed);
    out.push(trimmed);
  }
  return out;
}

/**
 * Resolves the `permissions` array emitted in registry JSON.
 * Uses `caps` whenever present (returning `[]` for `caps: []`), and preserves
 * `legacyPermissions` only for older entries that omit `caps`.
 */
export function resolveRegistryPermissions(
  caps: readonly string[] | null | undefined,
  legacyPermissions?: readonly string[] | null
): string[] {
  if (Array.isArray(caps)) {
    return derivePermissionsFromCaps(caps);
  }
  return cleanLegacyPermissions(legacyPermissions);
}

/**
 * Resolves the permission lines shown on mod pages.
 * Always derives from `caps` when present (so `Mic` can never be hidden by an
 * empty or omitted `permissions` list). Shows `No extra permissions` only when
 * `caps` is genuinely empty, and keeps `legacyPermissions` when `caps` is absent.
 */
export function resolveDisplayPermissions(
  caps: readonly string[] | null | undefined,
  legacyPermissions?: readonly string[] | null
): string[] {
  const resolved = resolveRegistryPermissions(caps, legacyPermissions);
  return resolved.length > 0 ? resolved : [NO_EXTRA_PERMISSIONS_LABEL];
}
