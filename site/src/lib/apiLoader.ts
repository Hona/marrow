import {
  API_METADATA,
  type ApiItem,
  type ApiKind,
  type ApiSearchTuple,
} from "../generated/apiManifest";

export interface ApiSearchEntry {
  id: string;
  pkg: string;
  kind: ApiKind;
  name: string;
  sigShort: string;
  pkgLow: string;
  nameLow: string;
  labelLow: string;
  sigLow: string;
}

interface PkgChunkPayload {
  pkg?: string;
  items?: ApiItem[];
}

const VALID_KINDS = new Set<ApiKind>(["service", "fn", "struct", "enum", "const"]);

const pkgFullCache = new Map<string, ApiItem[]>();
const pkgSeedCache = new Map<string, ApiItem[]>();
const pkgPromiseCache = new Map<string, Promise<ApiItem[]>>();

let searchIndexData: ApiSearchEntry[] | null = null;
let searchIndexPromise: Promise<ApiSearchEntry[]> | null = null;

function isBrowser(): boolean {
  return typeof window !== "undefined" && typeof fetch === "function";
}

/**
 * Registers an inline initial seed for a package (used by ApiPage for `marrow`
 * so SSR and first paint render synchronously without bundling the full SDK).
 */
export function seedPackageApi(pkg: string, items: ApiItem[], complete: boolean): void {
  if (pkgFullCache.has(pkg)) return;
  if (complete) {
    pkgFullCache.set(pkg, items);
    pkgSeedCache.delete(pkg);
  } else if (!pkgSeedCache.has(pkg)) {
    pkgSeedCache.set(pkg, items);
  }
}

/**
 * Returns synchronously cached API items for a package (full chunk when loaded,
 * otherwise the inline preview seed if registered).
 */
export function getCachedPackageApi(pkg: string): ApiItem[] | undefined {
  return pkgFullCache.get(pkg) ?? pkgSeedCache.get(pkg);
}

/** Returns true when the complete (untrimmed) symbol list for `pkg` is in memory. */
export function isPackageApiComplete(pkg: string): boolean {
  return pkgFullCache.has(pkg);
}

/**
 * Loads the complete `/data/api/pkg/<pkg>.json` chunk with deduplicated in-memory caching.
 * Safe under SSR (returns any seeded items or `[]`).
 */
export function loadPackageApi(pkg: string): Promise<ApiItem[]> {
  const cached = pkgFullCache.get(pkg);
  if (cached !== undefined) {
    return Promise.resolve(cached);
  }
  if (!isBrowser()) {
    return Promise.resolve(pkgSeedCache.get(pkg) ?? []);
  }
  const inflight = pkgPromiseCache.get(pkg);
  if (inflight) {
    return inflight;
  }

  const url = `/data/api/pkg/${encodeURIComponent(pkg)}.json?v=${encodeURIComponent(API_METADATA.contentHash)}`;
  const req = fetch(url, { credentials: "same-origin" })
    .then(async (res) => {
      if (!res.ok) {
        throw new Error(`Failed to load ${url} (HTTP ${res.status})`);
      }
      const raw = (await res.json()) as PkgChunkPayload | ApiItem[];
      const items = Array.isArray(raw) ? raw : Array.isArray(raw?.items) ? raw.items : [];
      pkgFullCache.set(pkg, items);
      pkgSeedCache.delete(pkg);
      pkgPromiseCache.delete(pkg);
      return items;
    })
    .catch((err) => {
      pkgPromiseCache.delete(pkg);
      throw err;
    });

  pkgPromiseCache.set(pkg, req);
  return req;
}

/** Returns the cached cross-package search index, or `null` if not fetched yet. */
export function getCachedSearchIndex(): ApiSearchEntry[] | null {
  return searchIndexData;
}

function normalizeTuple(tuple: ApiSearchTuple): ApiSearchEntry | null {
  if (!Array.isArray(tuple) || tuple.length < 4) return null;
  const [pkg, kind, name, sigShort] = tuple;
  if (typeof pkg !== "string" || typeof name !== "string" || typeof sigShort !== "string") return null;
  if (!VALID_KINDS.has(kind)) return null;
  const pkgLow = pkg.toLowerCase();
  const nameLow = name.toLowerCase();
  return {
    id: `${pkg}:${kind}:${name}`,
    pkg,
    kind,
    name,
    sigShort,
    pkgLow,
    nameLow,
    labelLow: `${pkgLow}.${nameLow}`,
    sigLow: sigShort.toLowerCase(),
  };
}

/**
 * Fetches `/data/api/search-index.json` once on demand and caches normalized entries.
 * Safe under SSR (returns `[]` without making network calls).
 */
export function loadSearchIndex(): Promise<ApiSearchEntry[]> {
  if (searchIndexData !== null) {
    return Promise.resolve(searchIndexData);
  }
  if (!isBrowser()) {
    return Promise.resolve([]);
  }
  if (searchIndexPromise) {
    return searchIndexPromise;
  }

  const url = `/data/api/search-index.json?v=${encodeURIComponent(API_METADATA.contentHash)}`;
  searchIndexPromise = fetch(url, { credentials: "same-origin" })
    .then(async (res) => {
      if (!res.ok) {
        throw new Error(`Failed to load ${url} (HTTP ${res.status})`);
      }
      const raw = (await res.json()) as ApiSearchTuple[];
      const entries: ApiSearchEntry[] = [];
      if (Array.isArray(raw)) {
        for (let i = 0; i < raw.length; i++) {
          const entry = normalizeTuple(raw[i]);
          if (entry) entries.push(entry);
        }
      }
      searchIndexData = entries;
      searchIndexPromise = null;
      return entries;
    })
    .catch((err) => {
      searchIndexPromise = null;
      throw err;
    });

  return searchIndexPromise;
}