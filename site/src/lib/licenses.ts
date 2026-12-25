/**
 * Accepted SPDX license identifiers for `MarrowMC/registry` submissions.
 *
 * Mirrors `ALLOWED_LICENSES` and `COMMUNITY_ONLY_LICENSES` in
 * `MarrowMC/registry/scripts/validate.ts`. Keep in sync.
 */

export const ALLOWED_LICENSES = [
  "MIT",
  "Apache-2.0",
  "BSD-2-Clause",
  "BSD-3-Clause",
  "CC0-1.0",
  "Unlicense",
  "ISC",
  "Zlib",
  "MPL-2.0",
  "LGPL-3.0-only",
  "LGPL-3.0-or-later",
  "GPL-3.0-only",
  "GPL-3.0-or-later",
  "CC-BY-NC-SA-4.0",
  "MIT / CC0-1.0",
  "MIT OR Apache-2.0",
  "MIT AND CC0-1.0",
] as const;

export type AllowedLicense = (typeof ALLOWED_LICENSES)[number];

/** Licenses accepted only for non-official, community-hosted entries outside `github.com/MarrowMC/*`. */
export const COMMUNITY_ONLY_LICENSES: ReadonlySet<string> = new Set(["CC-BY-NC-SA-4.0"]);

const ALLOWED_LICENSE_SET: ReadonlySet<string> = new Set(ALLOWED_LICENSES);

const ALLOWED_BY_LOWER: ReadonlyMap<string, AllowedLicense> = new Map(
  ALLOWED_LICENSES.map((id) => [id.toLowerCase(), id])
);

const LICENSE_ALIASES: Readonly<Record<string, readonly AllowedLicense[]>> = {
  "lgpl-3.0": ["LGPL-3.0-only", "LGPL-3.0-or-later"],
  "lgpl-3": ["LGPL-3.0-only", "LGPL-3.0-or-later"],
  lgpl3: ["LGPL-3.0-only", "LGPL-3.0-or-later"],
  lgplv3: ["LGPL-3.0-only", "LGPL-3.0-or-later"],
  "lgpl-3.0+": ["LGPL-3.0-or-later"],
  "lgpl-3+": ["LGPL-3.0-or-later"],
  "lgpl3+": ["LGPL-3.0-or-later"],
  "lgplv3+": ["LGPL-3.0-or-later"],
  "gpl-3.0": ["GPL-3.0-only", "GPL-3.0-or-later"],
  "gpl-3": ["GPL-3.0-only", "GPL-3.0-or-later"],
  gpl3: ["GPL-3.0-only", "GPL-3.0-or-later"],
  gplv3: ["GPL-3.0-only", "GPL-3.0-or-later"],
  "gpl-3.0+": ["GPL-3.0-or-later"],
  "gpl-3+": ["GPL-3.0-or-later"],
  "gpl3+": ["GPL-3.0-or-later"],
  "gplv3+": ["GPL-3.0-or-later"],
  cc0: ["CC0-1.0"],
  "cc-0": ["CC0-1.0"],
  "cc0-1": ["CC0-1.0"],
  "cc by-nc-sa 4.0": ["CC-BY-NC-SA-4.0"],
  "cc-by-nc-sa 4.0": ["CC-BY-NC-SA-4.0"],
  "cc by-nc-sa-4.0": ["CC-BY-NC-SA-4.0"],
  "cc by-nc-sa": ["CC-BY-NC-SA-4.0"],
  "cc-by-nc-sa": ["CC-BY-NC-SA-4.0"],
  "cc-by-nc-sa-4": ["CC-BY-NC-SA-4.0"],
  apache: ["Apache-2.0"],
  "apache-2": ["Apache-2.0"],
  apache2: ["Apache-2.0"],
  "apache 2.0": ["Apache-2.0"],
  bsd: ["BSD-2-Clause", "BSD-3-Clause"],
  "bsd-2": ["BSD-2-Clause"],
  "bsd-3": ["BSD-3-Clause"],
  mpl: ["MPL-2.0"],
  "mpl-2": ["MPL-2.0"],
  mpl2: ["MPL-2.0"],
  "mit / cc0": ["MIT / CC0-1.0"],
  "mit/cc0": ["MIT / CC0-1.0"],
  "mit/cc0-1.0": ["MIT / CC0-1.0"],
  "mit/apache-2.0": ["MIT OR Apache-2.0"],
  "mit / apache-2.0": ["MIT OR Apache-2.0"],
  "apache-2.0 or mit": ["MIT OR Apache-2.0"],
};

/** Returns true when `value` matches an accepted registry license identifier exactly. */
export function isAllowedLicense(value: string): value is AllowedLicense {
  return ALLOWED_LICENSE_SET.has(value);
}

/** Returns exact SPDX suggestions for common bare, legacy, or mis-cased license strings. */
export function suggestAllowedLicenses(raw: string): readonly AllowedLicense[] {
  const normalized = raw.trim().replace(/\s+/g, " ").toLowerCase();
  if (!normalized) return [];
  const exactCase = ALLOWED_BY_LOWER.get(normalized);
  if (exactCase) return [exactCase];
  return Object.hasOwn(LICENSE_ALIASES, normalized) ? LICENSE_ALIASES[normalized] : [];
}

function isMarrowMcRepoUrl(raw: string): boolean {
  const trimmed = raw.trim();
  try {
    const u = new URL(trimmed);
    const host = u.hostname.toLowerCase();
    if (host !== "github.com" && host !== "www.github.com") return false;
    const first = u.pathname.split("/").find((s) => s.length > 0);
    if (!first) return false;
    return decodeURIComponent(first).toLowerCase() === "marrowmc";
  } catch {
    return /^(?:www\.)?github\.com\/marrowmc(?:\/|$)/i.test(trimmed);
  }
}

/**
 * Returns a concise warning when a non-empty license input would be rejected by
 * `MarrowMC/registry/scripts/validate.ts`, or `null` when valid or blank
 * (blank defaults to `MIT` in the submit form).
 */
export function getLicenseWarning(
  raw: string,
  options?: { repo?: string; official?: boolean }
): string | null {
  const trimmed = raw.trim();
  if (!trimmed) return null;
  if (isAllowedLicense(trimmed)) {
    if (COMMUNITY_ONLY_LICENSES.has(trimmed)) {
      if (options?.official === true) {
        return `Registry checks reject "${trimmed}" on official entries. It is only allowed for non-official, community-hosted entries.`;
      }
      if (options?.repo && isMarrowMcRepoUrl(options.repo)) {
        return `Registry checks reject "${trimmed}" for github.com/MarrowMC/* repos. Host it in your own repository.`;
      }
    }
    return null;
  }
  const suggestions = suggestAllowedLicenses(trimmed);
  if (suggestions.length === 1) {
    return `Registry checks reject "${trimmed}". Use the exact SPDX ID ${suggestions[0]}.`;
  }
  if (suggestions.length === 2) {
    return `Registry checks reject "${trimmed}". Use the exact SPDX ID ${suggestions[0]} or ${suggestions[1]}.`;
  }
  return `Registry checks reject "${trimmed}". Accepted: ${ALLOWED_LICENSES.join(", ")}.`;
}
