import type { OsId } from "../data/siteData";

export type LauncherTarget = "windows-x86_64" | "macos-arm64" | "linux-x86_64";

export interface LauncherPlatform {
  os: OsId;
  target: LauncherTarget;
  label: string;
  cta: string;
  ariaLabel: string;
  title?: string;
}

export interface LauncherRelease {
  version: string;
  sizes: Partial<Record<LauncherTarget, number>>;
}

export const LAUNCHER_FEED_URL = "https://update.marrowmc.com/release/marrow/desktop/stable.json";
export const LAUNCHER_DOWNLOAD_BASE = "https://update.marrowmc.com/download";
export const LAUNCHER_RELEASES_URL = "https://github.com/MarrowMC/launcher/releases";
export const LAUNCHER_FALLBACK_META = "Windows, macOS (Apple Silicon), and Linux";

/** Strict SemVer 2.0 release core (no leading zeros, no prerelease, no build metadata). */
export const LAUNCHER_VERSION_RE = /^(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)$/;
export const MAX_LAUNCHER_BYTES = 512 * 1024 * 1024;
const BYTES_PER_SI_MB = 1_000_000;

export const LAUNCHER_PLATFORMS: readonly LauncherPlatform[] = [
  {
    os: "win",
    target: "windows-x86_64",
    label: "Windows",
    cta: "Download for Windows",
    ariaLabel: "Download Marrow Launcher for Windows",
  },
  {
    os: "mac",
    target: "macos-arm64",
    label: "macOS",
    cta: "Download for macOS",
    ariaLabel: "Download Marrow Launcher for macOS (Apple Silicon)",
    title: "Apple Silicon (arm64)",
  },
  {
    os: "linux",
    target: "linux-x86_64",
    label: "Linux",
    cta: "Download for Linux",
    ariaLabel: "Download Marrow Launcher for Linux",
  },
];

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

function ownProp(obj: Record<string, unknown>, key: string): unknown {
  return Object.prototype.hasOwnProperty.call(obj, key) ? obj[key] : undefined;
}

/**
 * Strictly validates the `stable.json` launcher feed envelope, version, and
 * per-target download sizes. Returns `null` on any malformed or mismatched feed.
 */
export function parseLauncherRelease(payload: unknown): LauncherRelease | null {
  if (!isRecord(payload)) return null;
  if (
    ownProp(payload, "schema") !== 1 ||
    ownProp(payload, "app") !== "marrow" ||
    ownProp(payload, "artifact") !== "desktop" ||
    ownProp(payload, "channel") !== "stable"
  ) {
    return null;
  }

  const release = ownProp(payload, "release");
  if (!isRecord(release)) return null;

  const version = ownProp(release, "version");
  if (typeof version !== "string" || version.length > 32 || !LAUNCHER_VERSION_RE.test(version)) {
    return null;
  }

  const downloads = ownProp(release, "downloads");
  if (!isRecord(downloads)) return null;

  const sizes: Partial<Record<LauncherTarget, number>> = {};
  for (const platform of LAUNCHER_PLATFORMS) {
    const entry = ownProp(downloads, platform.target);
    if (!isRecord(entry)) continue;
    const size = ownProp(entry, "size");
    if (typeof size === "number" && Number.isSafeInteger(size) && size > 0 && size <= MAX_LAUNCHER_BYTES) {
      sizes[platform.target] = size;
    }
  }
  return { version, sizes };
}

/** Formats a positive byte count as decimal SI megabytes (1 MB = 1,000,000 bytes). */
export function formatSizeMb(bytes: number): string {
  return Math.max(0.1, bytes / BYTES_PER_SI_MB).toFixed(1);
}

/** Formats the quiet launcher footer metadata for the active target. */
export function formatLauncherMeta(release: LauncherRelease | null, target: LauncherTarget): string {
  if (!release) return LAUNCHER_FALLBACK_META;
  const size = release.sizes[target];
  if (size === undefined) return `v${release.version}`;
  return `v${release.version} · ${formatSizeMb(size)} MB`;
}

/**
 * Detects the desktop OS from a browser user agent and touch-point count.
 * Mobile and tablet browsers (iOS, Android, and iPadOS 13+ Safari reporting
 * `Macintosh` with `maxTouchPoints > 1`) return `"win"` to match the SSR default.
 */
export function detectDesktopOs(userAgent: string, maxTouchPoints = 0): OsId {
  const ua = userAgent.toLowerCase();
  if (/iphone|ipad|ipod|android/.test(ua)) return "win";
  if (/macintosh|mac os x/.test(ua)) {
    if (Number.isFinite(maxTouchPoints) && maxTouchPoints > 1) return "win";
    return "mac";
  }
  if (ua.includes("linux")) return "linux";
  return "win";
}

/** Client snapshot helper for `useSyncExternalStore`. */
export function isMacDesktop(): boolean {
  if (typeof navigator === "undefined") return false;
  return detectDesktopOs(navigator.userAgent, navigator.maxTouchPoints) === "mac";
}

const noop = () => {};

/** No-op subscribe function for static browser-environment `useSyncExternalStore` reads. */
export function emptySubscribe(): () => void {
  return noop;
}
