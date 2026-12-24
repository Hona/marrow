import { CHANGELOG_TAGS as RAW_CHANGELOG_TAGS, REGISTRY_RUNTIME } from "../generated/registry";
import { CATALOG_MC_VERSION } from "./catalogSeed";

export interface ChangelogGroup {
  readonly heading: string;
  readonly items: readonly string[];
}

export interface ChangelogSection {
  readonly heading: string;
  readonly items: readonly string[];
  readonly groups: readonly ChangelogGroup[];
}

export interface ChangelogEntry {
  readonly id: string;
  readonly legacyAnchor: string;
  readonly date: string;
  readonly tag: string | null;
  readonly title: string;
  readonly intro: readonly string[];
  readonly sections: readonly ChangelogSection[];
  readonly compareUrl: string | null;
}

export interface RuntimeRelease {
  readonly tag: string;
  readonly version: string;
  readonly channel: "stable" | "beta" | "nightly" | string;
  readonly mc: string;
  readonly host: string;
  readonly blood: string;
  readonly jdk: number;
  readonly marrowAbi: number;
  readonly released: string;
  readonly url: string;
  readonly changelogHref: string;
}

export const RELEASES_PAGE_URL = "https://github.com/MarrowMC/marrow/releases";

const MONTHS = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"] as const;

export function formatReleaseDate(iso: string): string {
  const m = iso.match(/^(\d{4})-(\d{2})-(\d{2})$/);
  if (!m) return iso;
  const month = MONTHS[Number.parseInt(m[2], 10) - 1];
  const day = Number.parseInt(m[3], 10);
  return month ? `${month} ${day}, ${m[1]}` : iso;
}

function parseSemverKey(v: string): [number, number, number, number, string] {
  const clean = v.replace(/^v/, "");
  const [core, pre = ""] = clean.split("-", 2);
  const parts = core.split(".").map((n) => Number.parseInt(n, 10) || 0);
  return [parts[0] ?? 0, parts[1] ?? 0, parts[2] ?? 0, pre ? 0 : 1, pre];
}

function compareSemverDesc(a: string, b: string): number {
  const ka = parseSemverKey(a);
  const kb = parseSemverKey(b);
  for (let i = 0; i < 4; i++) {
    if (ka[i] !== kb[i]) return (kb[i] as number) - (ka[i] as number);
  }
  return kb[4].localeCompare(ka[4], "en", { numeric: true });
}

const rawRuntime = REGISTRY_RUNTIME as unknown as {
  mc?: string;
  jdk?: number;
  blood?: string;
  marrow_abi?: number;
  latest?: { stable?: string | null };
  tracks?: { latest?: string | null; lts?: string | null };
  releases?: readonly Record<string, unknown>[];
};

const CHANGELOG_TAGS = new Set<string>(RAW_CHANGELOG_TAGS);

export const RUNTIME_MC = rawRuntime.tracks?.latest || rawRuntime.mc || CATALOG_MC_VERSION;
export const RUNTIME_LTS_MC = rawRuntime.tracks?.lts || null;
export const RUNTIME_JDK = typeof rawRuntime.jdk === "number" ? rawRuntime.jdk : 25;
export const RUNTIME_BLOOD = rawRuntime.blood || "0.0.22";

export const RELEASE_LIST: readonly RuntimeRelease[] = (rawRuntime.releases ?? [])
  .filter((r) => typeof r?.tag === "string" && typeof r?.version === "string")
  .map((r) => {
    const tag = String(r.tag);
    const version = String(r.version);
    const released = typeof r.released === "string" ? r.released : "";
    return {
      tag,
      version,
      channel: typeof r.channel === "string" ? r.channel : version.includes("-") ? "beta" : "stable",
      mc: typeof r.mc === "string" ? r.mc : RUNTIME_MC,
      host: typeof r.host === "string" ? r.host : `${RUNTIME_MC}+1`,
      blood: typeof r.blood === "string" ? r.blood : RUNTIME_BLOOD,
      jdk: typeof r.jdk === "number" ? r.jdk : RUNTIME_JDK,
      marrowAbi: typeof r.marrow_abi === "number" ? r.marrow_abi : (rawRuntime.marrow_abi ?? 3),
      released,
      url: typeof r.url === "string" ? r.url : `${RELEASES_PAGE_URL}/tag/${encodeURIComponent(tag)}`,
      changelogHref: CHANGELOG_TAGS.has(tag) ? `/changelog/#${encodeURIComponent(tag)}` : "/changelog/",
    };
  })
  .sort((a, b) => compareSemverDesc(a.version, b.version));

const pinnedStable = rawRuntime.latest?.stable;
export const LATEST_STABLE: RuntimeRelease | null =
  (pinnedStable ? RELEASE_LIST.find((r) => r.version === pinnedStable || r.tag === pinnedStable) : undefined) ??
  RELEASE_LIST.find((r) => r.channel === "stable") ??
  RELEASE_LIST[0] ??
  null;

