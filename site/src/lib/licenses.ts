/**
 * Accepted SPDX license identifiers for `MarrowMC/registry` submissions.
 *
 * Mirrors `ALLOWED_LICENSES` in `MarrowMC/registry/scripts/validate.ts`.
 * Keep in sync.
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
  "MIT / CC0-1.0",
  "MIT OR Apache-2.0",
  "MIT AND CC0-1.0",
] as const;

export type AllowedLicense = (typeof ALLOWED_LICENSES)[number];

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

/**
 * Returns a concise warning when a non-empty license input would be rejected by
 * `MarrowMC/registry/scripts/validate.ts`, or `null` when valid or blank
 * (blank defaults to `MIT` in the submit form).
 */
export function getLicenseWarning(raw: string): string | null {
  const trimmed = raw.trim();
  if (!trimmed || isAllowedLicense(trimmed)) return null;
  const suggestions = suggestAllowedLicenses(trimmed);
  if (suggestions.length === 1) {
    return `Registry checks reject "${trimmed}". Use the exact SPDX ID ${suggestions[0]}.`;
  }
  if (suggestions.length === 2) {
    return `Registry checks reject "${trimmed}". Use the exact SPDX ID ${suggestions[0]} or ${suggestions[1]}.`;
  }
  return `Registry checks reject "${trimmed}". Accepted: ${ALLOWED_LICENSES.join(", ")}.`;
}
