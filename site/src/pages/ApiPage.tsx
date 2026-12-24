import { memo, useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from "react";
import { PxChevronRight, PxClose, PxMenu, PxSearch } from "../components/PixelIcons";
import { CopyButton, Keycap, StatusTag } from "../components/Primitives";
import {
  API_MANIFEST,
  API_METADATA,
  TIER_META,
  WORKSPACE_PACKAGE_COUNT,
  type ApiItem,
  type ApiKind,
  type PkgStat,
  type TierMeta,
} from "../generated/apiManifest";
import { MARROW_SDK_SEED, MARROW_SEED_COMPLETE, MARROW_SEED_LIMIT } from "../generated/marrowSeed";
import {
  getCachedPackageApi,
  getCachedSearchIndex,
  isPackageApiComplete,
  loadPackageApi,
  loadSearchIndex,
  seedPackageApi,
  type ApiSearchEntry,
} from "../lib/apiLoader";
import { highlightBlood } from "../lib/highlight";
import { canPrefetch } from "../lib/prefetch";
import { useRoute } from "../lib/router";
import "../styles/api-v2.css";

seedPackageApi("marrow", MARROW_SDK_SEED, MARROW_SEED_COMPLETE);

/** Replaced on the client by vite.config.ts to preload the lazy chunk. */
export function preloadApiPage(): void {}

const DEFAULT_VISIBLE = MARROW_SEED_LIMIT;
const LOAD_MORE_STEP = 80;
const INITIAL_USED_BY_LIMIT = 10;
const TIER_FOLD_STORAGE_KEY = "marrow:api-tiers";
const useIsomorphicLayoutEffect = typeof window !== "undefined" ? useLayoutEffect : useEffect;

const FALLBACK_TIER_META: readonly TierMeta[] = [
  { tier: 0, short: "Bedrock", label: "Universal Bedrock", desc: "Zero-dependency primitives and zero-allocation helpers (caps: [], deps: [])." },
  { tier: 1, short: "Core", label: "OS Shim, Core Codecs & Algebra", desc: "Wire codecs, math, imaging, NBT, compression, config, text, and pure-Blood RHI contracts." },
  { tier: 2, short: "Foundations", label: "Engine, Compiler & Game Foundations", desc: "Content, manifests, append-only vtable ABI, GLSL pass graphs, components, and datapacks." },
  { tier: 3, short: "SDK & GPU", label: "SDK, GPU & World Pipelines", desc: "The 17-service capability-split mod SDK v3, GPU helpers, world mirrors, spatial pools, and worldgen." },
  { tier: 4, short: "UI", label: "Immediate-Mode UI Kernel", desc: "Integer-snapped UI kernel emitting semantic trees for native Minecraft rendering." },
  { tier: 5, short: "Kits & CLI", label: "Widget Kits, Agent & CLI", desc: "Vanilla and studio widget kits, headless automation agent, and the marrow CLI." },
  { tier: 6, short: "Mods", label: "Standalone Mods & Examples", desc: "First-party mods, clean-room ports, and starter examples." },
  { tier: 7, short: "Runtime", label: "Generic Runtime Loader", desc: "Shared native runtime library linked with the vanilla JVM bridge." },
];

const RAW_TIER_BY_ID = new Map<number, TierMeta>(TIER_META.map((tm) => [tm.tier, tm]));
const ORDERED_TIER_META: readonly TierMeta[] = FALLBACK_TIER_META.map((fb) => {
  const raw = RAW_TIER_BY_ID.get(fb.tier);
  if (!raw) return fb;
  return {
    tier: fb.tier,
    short: raw.short?.trim() || fb.short,
    label: raw.label?.trim() || fb.label,
    desc: raw.desc?.trim() || fb.desc,
  };
});

function getTierMeta(tier: number): TierMeta {
  return ORDERED_TIER_META[tier] ?? FALLBACK_TIER_META[0];
}

function pkgCountLabel(n: number): string {
  return `${n} ${n === 1 ? "package" : "packages"}`;
}

function formatPkgSummary(meta: PkgStat): string {
  const s = meta.summary?.trim();
  return s ? s : `Tier ${meta.tier} workspace package.`;
}

const PKG_BY_NAME = new Map<string, PkgStat>(API_MANIFEST.map((p) => [p.pkg, p]));
const PKGS_BY_TIER: PkgStat[][] = Array.from({ length: 8 }, () => []);
for (const p of API_MANIFEST) {
  if (p.tier >= 0 && p.tier <= 7) PKGS_BY_TIER[p.tier].push(p);
}

const KINDS: { id: ApiKind | "all"; label: string }[] = [
  { id: "all", label: "All" },
  { id: "service", label: "Services" },
  { id: "fn", label: "Functions" },
  { id: "struct", label: "Structs" },
  { id: "enum", label: "Enums" },
  { id: "const", label: "Constants" },
];

function decodeHashId(rawHash: string): string {
  const fragment = rawHash.startsWith("#") ? rawHash.slice(1) : rawHash;
  if (!fragment) return "";
  try {
    return decodeURIComponent(fragment);
  } catch {
    return fragment;
  }
}

function parseQueryParams(routePath: string): URLSearchParams {
  const qIdx = routePath.indexOf("?");
  if (qIdx >= 0) return new URLSearchParams(routePath.slice(qIdx + 1));
  if (typeof window !== "undefined") return new URLSearchParams(window.location.search);
  return new URLSearchParams();
}

interface ParsedApiQuery {
  pkg: string | null;
  tier: number | null;
}

function parseApiQuery(rawPath: string): ParsedApiQuery {
  const params = parseQueryParams(rawPath);
  const rawPkg = params.get("pkg");
  const pkg = rawPkg !== null && rawPkg.trim() !== "" ? rawPkg : null;
  const rawTier = params.get("tier");
  const trimmedTier = rawTier !== null ? rawTier.trim() : "";
  let tier: number | null = null;
  if (trimmedTier !== "") {
    const parsedTier = Number(trimmedTier);
    if (Number.isInteger(parsedTier) && parsedTier >= 0 && parsedTier <= 7) {
      tier = parsedTier;
    }
  }
  return { pkg, tier };
}

interface InitialApiSelection {
  pkg: string;
  selectedTier: number | null;
  expandedTiers: Record<number, boolean>;
  pendingTargetId: string | null;
  activeTier: number | null;
}

function resolveInitialApiSelection(routePath: string, routeHash: string): InitialApiSelection {
  const expandedTiers: Record<number, boolean> = { 3: true };
  const effectiveHash = routeHash || (typeof window !== "undefined" ? window.location.hash : "");
  const targetId = decodeHashId(effectiveHash);
  if (targetId && targetId.includes(":")) {
    const colonIdx = targetId.indexOf(":");
    const targetPkg = targetId.slice(0, colonIdx);
    const meta = PKG_BY_NAME.get(targetPkg);
    if (meta) {
      expandedTiers[meta.tier] = true;
      return {
        pkg: meta.pkg,
        selectedTier: null,
        expandedTiers,
        pendingTargetId: targetId,
        activeTier: meta.tier,
      };
    }
  }

  const { pkg: qPkg, tier: qTier } = parseApiQuery(routePath);
  let pkg = "marrow";
  let selectedTier: number | null = null;
  let activeTier: number | null = null;

  if (qPkg === "all") {
    pkg = "all";
  } else if (qPkg && PKG_BY_NAME.has(qPkg)) {
    const meta = PKG_BY_NAME.get(qPkg)!;
    pkg = meta.pkg;
    expandedTiers[meta.tier] = true;
    activeTier = meta.tier;
  }

  if (qTier !== null) {
    selectedTier = qTier;
    expandedTiers[qTier] = true;
    activeTier = qTier;
    if (!qPkg) {
      pkg = "all";
    }
  }

  return { pkg, selectedTier, expandedTiers, pendingTargetId: null, activeTier };
}

function normalizeApiTarget(url: string): string {
  const sep = url.search(/[?#]/);
  const pathname = sep >= 0 ? url.slice(0, sep) : url;
  const suffix = sep >= 0 ? url.slice(sep) : "";
  const hashIdx = suffix.indexOf("#");
  const query = hashIdx >= 0 ? suffix.slice(0, hashIdx) : suffix;
  const hash = hashIdx >= 0 && hashIdx + 1 < suffix.length ? suffix.slice(hashIdx) : "";
  const cleanPath = pathname.length > 1 && pathname.endsWith("/") ? pathname.slice(0, -1) : pathname;
  return cleanPath + query + hash;
}

function buildApiUrl(next: { pkg?: string; tier?: number | null; hash?: string }): string {
  if (next.hash) {
    return `/api/#${next.hash}`;
  }
  if (next.pkg && next.pkg !== "all") {
    if (next.tier != null) {
      return `/api/?pkg=${encodeURIComponent(next.pkg)}&tier=${next.tier}`;
    }
    return next.pkg === "marrow" ? "/api/" : `/api/?pkg=${encodeURIComponent(next.pkg)}`;
  }
  if (next.tier != null) {
    return `/api/?tier=${next.tier}`;
  }
  if (next.pkg === "all") {
    return "/api/?pkg=all";
  }
  return "/api/";
}

function formatKindBreakdown(meta: PkgStat): string {
  const parts: string[] = [];
  const entries: [ApiKind, string, string][] = [
    ["service", "service", "services"],
    ["fn", "fn", "fns"],
    ["struct", "struct", "structs"],
    ["enum", "enum", "enums"],
    ["const", "const", "consts"],
  ];
  for (const [k, singular, plural] of entries) {
    const n = meta.kinds[k] ?? 0;
    if (n > 0) parts.push(`${n} ${n === 1 ? singular : plural}`);
  }
  return parts.join(" · ");
}

function matchesAll(text: string, tokens: readonly string[]): boolean {
  for (let i = 0; i < tokens.length; i++) {
    if (!text.includes(tokens[i])) return false;
  }
  return true;
}

function InlineDoc({ text }: { text: string }) {
  if (!text.includes("`")) return text;
  const parts = text.split(/(`[^`]+`)/g);
  return (
    <>
      {parts.map((part, i) =>
        part.length >= 2 && part.startsWith("`") && part.endsWith("`") ? (
          <code key={i} className="inline-code">
            {part.slice(1, -1)}
          </code>
        ) : (
          part || null
        )
      )}
    </>
  );
}

const SymbolCard = memo(function SymbolCard({
  item,
  isTarget,
  isExpanded,
  showAllMethods,
  showPkg = false,
  onToggleExpand,
  onAnchor,
  onWarmFull,
}: {
  item: ApiItem;
  isTarget: boolean;
  isExpanded: boolean;
  showAllMethods: boolean;
  showPkg?: boolean;
  onToggleExpand: (id: string, pkgName: string, needsFull: boolean) => void;
  onAnchor: (id: string) => void;
  onWarmFull?: (pkgName: string) => void;
}) {
  const loadedMethods = item.methods?.length ?? 0;
  const totalMethods = item.methodCount ?? loadedMethods;
  const hasTruncatedMethods = totalMethods > loadedMethods;
  const hasManyMethods = totalMethods > 6;
  const methodsId = `${item.id}-methods`;
  const methods = item.methods
    ? hasManyMethods && !isExpanded && !showAllMethods
      ? item.methods.slice(0, 6)
      : item.methods
    : undefined;
  const location = item.file ? `${item.file}:${item.line}` : "";

  return (
    <section id={item.id} className="api-card" data-target={isTarget || undefined}>
      <div className="api-card-head">
        <div className="api-card-sig" style={{ minWidth: 0, maxWidth: "100%" }}>
          {item.attrs.length > 0 && (
            <span className="tk-a" style={{ marginRight: 6 }}>
              {item.attrs.join(" ")}
            </span>
          )}
          <code dangerouslySetInnerHTML={{ __html: highlightBlood(item.signature) }} />
        </div>
        <div className="api-card-tags">
          {location && (
            <span className="api-card-loc mono tnum" title={location}>
              {location}
            </span>
          )}
          {showPkg && <StatusTag>{item.pkg}</StatusTag>}
          <StatusTag>{item.kind}</StatusTag>
          {item.needs.map((n) => (
            <StatusTag key={n} tone="info">
              needs {n}
            </StatusTag>
          ))}
          {item.fails.map((f) => (
            <StatusTag key={f} tone="warn">
              fails {f}
            </StatusTag>
          ))}
          <CopyButton text={item.signature} iconOnly ariaLabel={`Copy ${item.name} signature`} />
          <a
            href={`#${item.id}`}
            className="api-card-anchor mono"
            aria-label={`Copy link to ${item.pkg}.${item.name}`}
            title={`Link to #${item.id}`}
            onClick={(e) => {
              e.preventDefault();
              onAnchor(item.id);
            }}
          >
            #
          </a>
        </div>
      </div>
      {item.doc && (
        <p className="api-card-doc">
          <InlineDoc text={item.doc} />
        </p>
      )}

      {methods && methods.length > 0 && (
        <div id={methodsId} className="api-members">
          {methods.map((m, mi) => (
            <div key={`${m.name}-${mi}`} className="api-member">
              <div className="api-member-sig" style={{ minWidth: 0, maxWidth: "100%" }}>
                <code dangerouslySetInnerHTML={{ __html: highlightBlood(m.signature) }} />
              </div>
              <CopyButton
                text={`${item.namespace}.${item.name}.${m.name}()`}
                iconOnly
                ariaLabel={`Copy ${item.name}.${m.name} call`}
              />
              {m.doc && (
                <div className="api-member-doc">
                  <InlineDoc text={m.doc} />
                </div>
              )}
            </div>
          ))}
          {hasManyMethods && !showAllMethods && (
            <div className="api-more-row">
              <button
                type="button"
                className="whisper"
                aria-expanded={isExpanded}
                aria-controls={methodsId}
                aria-label={
                  isExpanded
                    ? `Show fewer methods for ${item.name}`
                    : `Show all ${totalMethods} methods for ${item.name}`
                }
                onPointerEnter={hasTruncatedMethods && onWarmFull ? () => onWarmFull(item.pkg) : undefined}
                onFocus={hasTruncatedMethods && onWarmFull ? () => onWarmFull(item.pkg) : undefined}
                onClick={() => onToggleExpand(item.id, item.pkg, hasTruncatedMethods)}
              >
                {isExpanded
                  ? hasTruncatedMethods
                    ? `Loading all ${totalMethods} methods...`
                    : "Show fewer methods"
                  : `Show all ${totalMethods} methods`}
              </button>
            </div>
          )}
        </div>
      )}

      {item.fields && item.fields.length > 0 && (
        <div className="api-members">
          {item.fields.map((f) => (
            <div key={f.name} className="api-member">
              <div className="api-member-sig">
                <span className="tk-k">pub</span> {f.name}
                <span className="tk-p">:</span> <span className="tk-t">{f.type}</span>
              </div>
              {f.doc && (
                <div className="api-member-doc">
                  <InlineDoc text={f.doc} />
                </div>
              )}
            </div>
          ))}
        </div>
      )}

      {item.variants && item.variants.length > 0 && (
        <div className="api-members">
          {item.variants.map((v) => (
            <div key={v.name} className="api-member">
              <div className="api-member-sig">
                <span className="tk-a">.{v.name}</span>
              </div>
              {v.doc && (
                <div className="api-member-doc">
                  <InlineDoc text={v.doc} />
                </div>
              )}
            </div>
          ))}
        </div>
      )}
    </section>
  );
});

export function ApiPage() {
  const { path: routePath, hash: routeHash, navigate } = useRoute();
  const lastSyncedRouteRef = useRef<string | null>(null);
  const pendingTierReplaceRef = useRef<string | null>(null);

  const replaceApiUrl = useCallback(
    (next: { pkg?: string; tier?: number | null; hash?: string }, opts?: { preserveQuery?: boolean }) => {
      const url = buildApiUrl(next);
      if (opts?.preserveQuery) {
        const target = normalizeApiTarget(url);
        const lastSynced = lastSyncedRouteRef.current;
        pendingTierReplaceRef.current = lastSynced !== null && lastSynced !== target ? target : null;
      } else {
        pendingTierReplaceRef.current = null;
      }
      navigate(url, { replace: true, preserveScroll: true });
    },
    [navigate]
  );

  // Deterministic SSR initial state ("marrow" on /api); deep links (?pkg=, ?tier=, #pkg:...)
  // initialize directly on fresh client mount (main.tsx uses createRoot for non-default API URLs).
  const [initialSelection] = useState<InitialApiSelection>(() =>
    resolveInitialApiSelection(routePath, routeHash)
  );
  const [pkg, setPkg] = useState<string>(initialSelection.pkg);
  const [selectedTier, setSelectedTier] = useState<number | null>(initialSelection.selectedTier);
  const [kind, setKind] = useState<ApiKind | "all">("all");
  const [query, setQuery] = useState("");
  const [pkgFilter, setPkgFilter] = useState("");
  const [expandedTiers, setExpandedTiers] = useState<Record<number, boolean>>(() => ({
    ...initialSelection.expandedTiers,
  }));
  const [visibleLimit, setVisibleLimit] = useState(DEFAULT_VISIBLE);
  const [expanded, setExpanded] = useState<Record<string, boolean>>({});
  const [showAllUsedBy, setShowAllUsedBy] = useState(false);
  const [pkgOpen, setPkgOpen] = useState(false);

  // Async chunk / search-index state (synced against apiLoader caches).
  const [cacheTick, setCacheTick] = useState(0);
  const [pkgLoading, setPkgLoading] = useState<string | null>(null);
  const [pkgError, setPkgError] = useState<string | null>(null);
  const [searchEntries, setSearchEntries] = useState<readonly ApiSearchEntry[] | null>(() => getCachedSearchIndex());
  const [searchLoading, setSearchLoading] = useState(false);
  const [searchError, setSearchError] = useState<string | null>(null);

  // Hash deep-link target state.
  const [pendingTargetId, setPendingTargetId] = useState<string | null>(initialSelection.pendingTargetId);
  const [highlightedId, setHighlightedId] = useState<string | null>(null);
  const [missingAnchorId, setMissingAnchorId] = useState<string | null>(null);

  const inputRef = useRef<HTMLInputElement | null>(null);
  const toolbarRef = useRef<HTMLDivElement | null>(null);
  const railRef = useRef<HTMLElement | null>(null);
  const cardsRef = useRef<HTMLDivElement | null>(null);
  const mountedRef = useRef(true);
  const pkgReqIdRef = useRef(0);
  const searchReqIdRef = useRef(0);
  const pkgRef = useRef<string>(pkg);
  const tierRef = useRef<number | null>(selectedTier);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);
  useEffect(() => {
    pkgRef.current = pkg;
  }, [pkg]);
  useEffect(() => {
    tierRef.current = selectedTier;
  }, [selectedTier]);

  // Restore saved collapsed/expanded tier groups before paint and reveal non-default API deep links.
  useIsomorphicLayoutEffect(() => {
    try {
      const raw = window.sessionStorage.getItem(TIER_FOLD_STORAGE_KEY);
      if (raw) {
        const parsed = JSON.parse(raw) as Record<string, boolean>;
        if (parsed && typeof parsed === "object") {
          const next: Record<number, boolean> = {};
          for (let t = 0; t <= 7; t++) {
            if (typeof parsed[String(t)] === "boolean") next[t] = parsed[String(t)];
          }
          if (Object.keys(next).length > 0) {
            if (initialSelection.activeTier !== null) {
              next[initialSelection.activeTier] = true;
            }
            setExpandedTiers(next);
          }
        }
      }
    } catch {
      // Ignore storage errors.
    }
    const win = window as Window & { __marrowApiPending?: { release?: () => void } };
    if (win.__marrowApiPending) {
      win.__marrowApiPending.release?.();
      delete win.__marrowApiPending;
    }
    if (document.documentElement.hasAttribute("data-api-pending")) {
      document.documentElement.removeAttribute("data-api-pending");
    }
  }, [initialSelection.activeTier]);

  const persistTiers = useCallback((next: Record<number, boolean>) => {
    try {
      window.sessionStorage.setItem(TIER_FOLD_STORAGE_KEY, JSON.stringify(next));
    } catch {
      // Ignore storage errors.
    }
  }, []);

  const expandTier = useCallback(
    (tier: number) => {
      setExpandedTiers((prev) => {
        if (prev[tier]) return prev;
        const next = { ...prev, [tier]: true };
        persistTiers(next);
        return next;
      });
    },
    [persistTiers]
  );

  const toggleTierGroup = useCallback(
    (tier: number) => {
      setExpandedTiers((prev) => {
        const next = { ...prev, [tier]: !prev[tier] };
        persistTiers(next);
        return next;
      });
    },
    [persistTiers]
  );

  // Sync state from route hash (#pkg:kind:name) or query (?pkg=..., ?tier=...).
  const syncFromLocation = useCallback(
    (rawPath: string, rawHash: string, preserveQuery = false) => {
      const targetId = decodeHashId(rawHash);
      if (targetId && targetId.includes(":")) {
        const colonIdx = targetId.indexOf(":");
        const targetPkg = targetId.slice(0, colonIdx);
        const meta = PKG_BY_NAME.get(targetPkg);
        if (meta) {
          setPkg(meta.pkg);
          setQuery((prev) => (prev ? "" : prev));
          if (tierRef.current !== null && tierRef.current !== meta.tier) {
            setSelectedTier(null);
          }
          expandTier(meta.tier);
          setPendingTargetId(targetId);
          setMissingAnchorId(null);
          setPkgOpen(false);
          setShowAllUsedBy(false);
          return;
        }
      }

      const { pkg: qPkg, tier: qTier } = parseApiQuery(rawPath);

      if (!targetId && qPkg === null && qTier === null) {
        setPkg("marrow");
        setSelectedTier(null);
        setPendingTargetId(null);
        setMissingAnchorId(null);
        setHighlightedId(null);
        return;
      }

      if (qPkg === "all") {
        setPkg("all");
        if (!preserveQuery) setQuery("");
        setPendingTargetId(null);
        setMissingAnchorId(null);
        if (qTier === null) {
          setSelectedTier(null);
        }
      } else if (qPkg && PKG_BY_NAME.has(qPkg)) {
        const meta = PKG_BY_NAME.get(qPkg)!;
        setPkg(meta.pkg);
        if (!preserveQuery) setQuery("");
        setPendingTargetId(null);
        setMissingAnchorId(null);
        setShowAllUsedBy(false);
        expandTier(meta.tier);
        if (qTier === null && tierRef.current !== null && tierRef.current !== meta.tier) {
          setSelectedTier(null);
        }
      }

      if (qTier !== null) {
        setSelectedTier(qTier);
        expandTier(qTier);
        setMissingAnchorId(null);
        if (!qPkg) {
          setPkg("all");
        }
      }
    },
    [expandTier]
  );

  useEffect(() => {
    if (window.location.pathname === "/api") {
      navigate(`/api/${window.location.search}${window.location.hash}`, {
        replace: true,
        preserveScroll: true,
      });
    }
    lastSyncedRouteRef.current = normalizeApiTarget(routePath + routeHash);
    const effectiveHash = routeHash || window.location.hash;
    const pending = pendingTierReplaceRef.current;
    pendingTierReplaceRef.current = null;
    const isLocalTierReplace = pending !== null && normalizeApiTarget(routePath + effectiveHash) === pending;
    syncFromLocation(routePath, effectiveHash, isLocalTierReplace);
  }, [routePath, routeHash, syncFromLocation, navigate]);

  useEffect(() => {
    const onHashOrPop = () => {
      pendingTierReplaceRef.current = null;
      syncFromLocation(window.location.pathname + window.location.search, window.location.hash);
    };
    window.addEventListener("hashchange", onHashOrPop);
    window.addEventListener("popstate", onHashOrPop);
    return () => {
      window.removeEventListener("hashchange", onHashOrPop);
      window.removeEventListener("popstate", onHashOrPop);
    };
  }, [syncFromLocation]);

  // Fetch per-package JSON chunk when viewing an uncached package (or upgrading a preview seed).
  const ensurePackageLoaded = useCallback((targetPkg: string, requireFull = false) => {
    if (targetPkg === "all" || !PKG_BY_NAME.has(targetPkg)) {
      setPkgLoading(null);
      setPkgError(null);
      return;
    }
    const alreadyReady = requireFull
      ? isPackageApiComplete(targetPkg)
      : getCachedPackageApi(targetPkg) !== undefined;
    if (alreadyReady) {
      setPkgLoading((cur) => (cur === targetPkg ? null : cur));
      setPkgError(null);
      return;
    }
    const reqId = ++pkgReqIdRef.current;
    setPkgLoading(targetPkg);
    setPkgError(null);
    loadPackageApi(targetPkg)
      .then(() => {
        if (!mountedRef.current || pkgReqIdRef.current !== reqId) return;
        setPkgLoading((cur) => (cur === targetPkg ? null : cur));
        setCacheTick((t) => t + 1);
      })
      .catch((err) => {
        if (!mountedRef.current || pkgReqIdRef.current !== reqId) return;
        setPkgLoading((cur) => (cur === targetPkg ? null : cur));
        if (pkgRef.current === targetPkg) {
          setPkgError(err instanceof Error ? err.message : `Could not load ${targetPkg} symbols.`);
        }
      });
  }, []);

  const warmPackage = useCallback((targetPkg: string) => {
    if (!canPrefetch() || targetPkg === "all" || !PKG_BY_NAME.has(targetPkg)) return;
    if (isPackageApiComplete(targetPkg)) return;
    loadPackageApi(targetPkg)
      .then(() => {
        if (mountedRef.current && pkgRef.current === targetPkg) {
          setCacheTick((t) => t + 1);
        }
      })
      .catch(() => {});
  }, []);

  useEffect(() => {
    if (pkg !== "all") {
      ensurePackageLoaded(pkg, kind !== "all" || visibleLimit > DEFAULT_VISIBLE);
    } else {
      setPkgLoading(null);
      setPkgError(null);
    }
  }, [pkg, kind, visibleLimit, ensurePackageLoaded]);

  // Quietly upgrade the inline marrow preview seed after the user first interacts on /api/.
  useEffect(() => {
    if (pkg !== "marrow" || isPackageApiComplete("marrow")) return;
    const onInteract = (e: Event) => {
      if (e.type === "pointerdown" && e.target instanceof Element && e.target.closest(".topnav")) {
        return;
      }
      cleanup();
      warmPackage("marrow");
    };
    const cleanup = () => {
      window.removeEventListener("scroll", onInteract);
      window.removeEventListener("pointerdown", onInteract);
      window.removeEventListener("keydown", onInteract);
    };
    window.addEventListener("scroll", onInteract, { passive: true, once: true });
    window.addEventListener("pointerdown", onInteract, { passive: true, once: true });
    window.addEventListener("keydown", onInteract, { passive: true, once: true });
    return cleanup;
  }, [pkg, warmPackage]);

  const trimmedQuery = query.trim();
  const hasQuery = trimmedQuery.length > 0;

  const fetchSearchIndex = useCallback(() => {
    const cached = getCachedSearchIndex();
    if (cached !== null) {
      setSearchEntries(cached);
      setSearchLoading(false);
      setSearchError(null);
      return;
    }
    const reqId = ++searchReqIdRef.current;
    setSearchLoading(true);
    setSearchError(null);
    loadSearchIndex()
      .then((entries) => {
        if (!mountedRef.current || searchReqIdRef.current !== reqId) return;
        setSearchEntries(entries);
        setSearchLoading(false);
      })
      .catch((err) => {
        if (!mountedRef.current || searchReqIdRef.current !== reqId) return;
        setSearchLoading(false);
        setSearchError(err instanceof Error ? err.message : "Could not load the symbol search index.");
      });
  }, []);

  // Fetch lazy search-index.json only when the user types in the /api search box.
  useEffect(() => {
    if (!hasQuery) return;
    if (!isPackageApiComplete("marrow")) warmPackage("marrow");
    if (searchEntries !== null) return;
    fetchSearchIndex();
  }, [hasQuery, searchEntries, fetchSearchIndex, warmPackage]);

  // Keyboard shortcut `/` to focus search input (closes mobile sheet if open).
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.defaultPrevented || e.isComposing) return;
      const t = e.target as HTMLElement | null;
      const typing = t && (t.tagName === "INPUT" || t.tagName === "TEXTAREA" || t.tagName === "SELECT" || t.isContentEditable);
      if (!typing && !e.ctrlKey && !e.metaKey && !e.altKey && e.key === "/") {
        e.preventDefault();
        setPkgOpen(false);
        requestAnimationFrame(() => {
          toolbarRef.current?.scrollIntoView({ behavior: "smooth", block: "nearest" });
          const el = inputRef.current;
          if (el) {
            el.focus();
            if (el.value) el.select();
          }
        });
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  // Mobile overlay sheet: Escape to close, body scroll lock, scroll active package into view.
  useEffect(() => {
    if (!pkgOpen) return;
    const isMobile = typeof window !== "undefined" && window.matchMedia("(max-width: 900px)").matches;
    const prevOverflow = document.body.style.overflow;
    if (isMobile) {
      document.body.style.overflow = "hidden";
    }
    const raf = requestAnimationFrame(() => {
      const active = railRef.current?.querySelector<HTMLElement>('.api-pkg-btn[data-active="true"]');
      active?.scrollIntoView({ block: "nearest" });
    });
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setPkgOpen(false);
    };
    window.addEventListener("keydown", onKey);
    return () => {
      cancelAnimationFrame(raf);
      window.removeEventListener("keydown", onKey);
      if (isMobile) {
        document.body.style.overflow = prevOverflow;
      }
    };
  }, [pkgOpen]);

  // Active package's items (synchronous preview seed for marrow, full chunk once loaded).
  const activePkgItems = useMemo(() => {
    if (pkg === "all") return undefined;
    void cacheTick;
    return getCachedPackageApi(pkg);
  }, [pkg, cacheTick]);
  const isActivePkgComplete = useMemo(() => {
    if (pkg === "all") return true;
    void cacheTick;
    return isPackageApiComplete(pkg);
  }, [pkg, cacheTick]);

  // Resolve pending deep-link target once its package items have loaded.
  useEffect(() => {
    if (!pendingTargetId || !activePkgItems) return;
    const colonIdx = pendingTargetId.indexOf(":");
    const targetPkg = colonIdx >= 0 ? pendingTargetId.slice(0, colonIdx) : "";
    if (targetPkg && targetPkg !== pkg) return;

    const target = activePkgItems.find((it) => it.id === pendingTargetId);
    if (!target) {
      if (!isActivePkgComplete) {
        if (!pkgError) ensurePackageLoaded(pkg, true);
        return;
      }
      setMissingAnchorId(pendingTargetId);
      setPendingTargetId(null);
      return;
    }

    const nextKind: ApiKind | "all" =
      kind === "all" || kind === target.kind ? kind : "all";
    if (nextKind !== kind) {
      setKind(nextKind);
      return;
    }

    let targetIndex = 0;
    for (let i = 0; i < activePkgItems.length; i++) {
      const it = activePkgItems[i];
      if (it.id === target.id) break;
      if (nextKind === "all" || it.kind === nextKind) targetIndex++;
    }
    if (visibleLimit < targetIndex + 1) {
      setVisibleLimit(Math.max(DEFAULT_VISIBLE, targetIndex + 1));
      return;
    }

    const raf = requestAnimationFrame(() => {
      const el = document.getElementById(pendingTargetId);
      if (!el) return;
      el.scrollIntoView({ behavior: "smooth", block: "start" });
      setHighlightedId(pendingTargetId);
      setMissingAnchorId(null);
      setPendingTargetId((cur) => (cur === pendingTargetId ? null : cur));
    });
    return () => cancelAnimationFrame(raf);
  }, [pendingTargetId, activePkgItems, isActivePkgComplete, pkgError, ensurePackageLoaded, pkg, kind, visibleLimit]);

  const activePkgMeta = pkg !== "all" ? PKG_BY_NAME.get(pkg) : undefined;
  const activeTierMeta = selectedTier !== null ? getTierMeta(selectedTier) : undefined;

  const filteredPkgItems = useMemo(() => {
    if (!activePkgItems) return [];
    if (kind === "all") return activePkgItems;
    return activePkgItems.filter((it) => it.kind === kind);
  }, [activePkgItems, kind]);

  // Cross-package search using lazy search-index.json.
  const searchMatches = useMemo(() => {
    if (!hasQuery || !searchEntries) return [];
    const q = trimmedQuery.toLowerCase();
    const tokens = /\s/.test(q) ? q.split(/\s+/) : null;
    const exact: ApiSearchEntry[] = [];
    const prefix: ApiSearchEntry[] = [];
    const rest: ApiSearchEntry[] = [];

    for (let i = 0; i < searchEntries.length; i++) {
      const s = searchEntries[i];
      if (kind !== "all" && s.kind !== kind) continue;
      if (selectedTier !== null) {
        const meta = PKG_BY_NAME.get(s.pkg);
        if (!meta || meta.tier !== selectedTier) continue;
      }
      if (!tokens) {
        if (s.nameLow === q || s.labelLow === q) {
          exact.push(s);
        } else if (s.nameLow.startsWith(q) || s.labelLow.startsWith(q) || s.pkgLow === q) {
          prefix.push(s);
        } else if (s.nameLow.includes(q) || s.pkgLow.includes(q) || s.sigLow.includes(q)) {
          rest.push(s);
        }
      } else {
        const combined = `${s.labelLow} ${s.kind} ${s.sigLow}`;
        if (s.labelLow === q) exact.push(s);
        else if (matchesAll(s.labelLow, tokens)) prefix.push(s);
        else if (matchesAll(combined, tokens)) rest.push(s);
      }
    }
    return [...exact, ...prefix, ...rest];
  }, [hasQuery, searchEntries, trimmedQuery, kind, selectedTier]);

  // Packages visible in the "All packages" / tier overview view.
  const overviewPackages = useMemo(() => {
    const base = selectedTier !== null ? PKGS_BY_TIER[selectedTier] : API_MANIFEST;
    if (kind === "all") return base;
    return base.filter((p) => (p.kinds[kind] ?? 0) > 0);
  }, [selectedTier, kind]);

  // Packages grouped by tier for the left rail (filtered by selectedTier & pkgFilter).
  const trimmedPkgFilter = pkgFilter.trim().toLowerCase();
  const railGroups = useMemo(() => {
    const tiers = selectedTier !== null ? [selectedTier] : [0, 1, 2, 3, 4, 5, 6, 7];
    const groups: { tier: number; pkgs: PkgStat[] }[] = [];
    for (const t of tiers) {
      const list = PKGS_BY_TIER[t];
      const matched = trimmedPkgFilter
        ? list.filter(
            (p) =>
              p.pkg.toLowerCase().includes(trimmedPkgFilter) ||
              p.path.toLowerCase().includes(trimmedPkgFilter) ||
              p.summary.toLowerCase().includes(trimmedPkgFilter)
          )
        : list;
      if (matched.length > 0 || !trimmedPkgFilter) {
        groups.push({ tier: t, pkgs: matched });
      }
    }
    return groups;
  }, [selectedTier, trimmedPkgFilter]);

  const railScopeSymbolCount = useMemo(() => {
    const list = selectedTier !== null ? PKGS_BY_TIER[selectedTier] : API_MANIFEST;
    return list.reduce((acc, p) => acc + p.itemCount, 0);
  }, [selectedTier]);

  const selectPackage = useCallback(
    (nextPkg: string, opts?: { scrollToCards?: boolean }) => {
      const meta = PKG_BY_NAME.get(nextPkg);
      setPkg(nextPkg);
      setQuery("");
      setVisibleLimit(DEFAULT_VISIBLE);
      setPendingTargetId(null);
      setHighlightedId(null);
      setMissingAnchorId(null);
      setShowAllUsedBy(false);
      setPkgOpen(false);
      if (meta) {
        expandTier(meta.tier);
        if (selectedTier !== null && selectedTier !== meta.tier) {
          setSelectedTier(null);
          replaceApiUrl({ pkg: meta.pkg, tier: null });
        } else {
          replaceApiUrl({ pkg: meta.pkg, tier: selectedTier });
        }
      } else {
        replaceApiUrl({ pkg: "all", tier: selectedTier });
      }
      if (opts?.scrollToCards && cardsRef.current) {
        cardsRef.current.scrollIntoView({ behavior: "smooth", block: "start" });
      }
    },
    [expandTier, selectedTier, replaceApiUrl]
  );

  const selectTier = useCallback(
    (tier: number) => {
      const nextTier = selectedTier === tier ? null : tier;
      setSelectedTier(nextTier);
      setVisibleLimit(DEFAULT_VISIBLE);
      setPendingTargetId(null);
      setMissingAnchorId(null);
      if (nextTier !== null) {
        expandTier(nextTier);
        const curMeta = PKG_BY_NAME.get(pkg);
        if (!curMeta || curMeta.tier !== nextTier) {
          setPkg("all");
          replaceApiUrl({ pkg: "all", tier: nextTier }, { preserveQuery: true });
        } else {
          replaceApiUrl({ pkg: curMeta.pkg, tier: nextTier }, { preserveQuery: true });
        }
      } else {
        replaceApiUrl({ pkg, tier: null }, { preserveQuery: true });
      }
    },
    [selectedTier, expandTier, pkg, replaceApiUrl]
  );

  const jumpToSymbol = useCallback(
    (symbolId: string) => {
      const colonIdx = symbolId.indexOf(":");
      const targetPkg = colonIdx >= 0 ? symbolId.slice(0, colonIdx) : "";
      const meta = PKG_BY_NAME.get(targetPkg);
      if (!meta) return;
      setPkg(meta.pkg);
      setQuery("");
      setShowAllUsedBy(false);
      setPkgOpen(false);
      if (selectedTier !== null && selectedTier !== meta.tier) {
        setSelectedTier(null);
      }
      expandTier(meta.tier);
      setPendingTargetId(symbolId);
      setMissingAnchorId(null);
      replaceApiUrl({ hash: symbolId });
    },
    [selectedTier, expandTier, replaceApiUrl]
  );

  const handleAnchor = useCallback(
    (symbolId: string) => {
      replaceApiUrl({ hash: symbolId });
      setHighlightedId(symbolId);
      setMissingAnchorId(null);
      const el = document.getElementById(symbolId);
      if (el) el.scrollIntoView({ behavior: "smooth", block: "start" });
      if (typeof navigator !== "undefined" && navigator.clipboard && typeof navigator.clipboard.writeText === "function") {
        navigator.clipboard.writeText(`${window.location.origin}/api/#${symbolId}`).catch(() => {});
      }
    },
    [replaceApiUrl]
  );

  const handleToggleExpand = useCallback(
    (id: string, pkgName: string, needsFull: boolean) => {
      if (needsFull) ensurePackageLoaded(pkgName, true);
      setExpanded((e) => ({ ...e, [id]: !e[id] }));
    },
    [ensurePackageLoaded]
  );

  const visiblePkgItems = useMemo(() => filteredPkgItems.slice(0, visibleLimit), [filteredPkgItems, visibleLimit]);
  const visibleSearchMatches = useMemo(() => searchMatches.slice(0, visibleLimit), [searchMatches, visibleLimit]);

  const mobileLabel = hasQuery
    ? selectedTier !== null
      ? `Search T${selectedTier}`
      : "Search all"
    : activePkgMeta
      ? `T${activePkgMeta.tier} · ${activePkgMeta.pkg}`
      : selectedTier !== null
        ? `All in T${selectedTier}`
        : "All packages";

  const hasActiveFilter = kind !== "all" || hasQuery;

  const canFoldUsedBy = activePkgMeta ? activePkgMeta.usedBy.length > INITIAL_USED_BY_LIMIT + 2 : false;
  const visibleUsedBy = activePkgMeta
    ? showAllUsedBy || !canFoldUsedBy
      ? activePkgMeta.usedBy
      : activePkgMeta.usedBy.slice(0, INITIAL_USED_BY_LIMIT)
    : [];
  const hiddenUsedByCount = activePkgMeta ? Math.max(0, activePkgMeta.usedBy.length - visibleUsedBy.length) : 0;

  // Lookup map for cached packages while rendering cross-package search results.
  const cachedItemLookup = useCallback(
    (entry: ApiSearchEntry): ApiItem | undefined => {
      void cacheTick;
      const list = getCachedPackageApi(entry.pkg);
      if (!list) return undefined;
      return list.find((it) => it.id === entry.id);
    },
    [cacheTick]
  );

  const expectedPkgCount = activePkgMeta
    ? kind === "all"
      ? activePkgMeta.itemCount
      : (activePkgMeta.kinds[kind] ?? 0)
    : 0;
  const isSeedAwaitingFilter =
    !hasQuery &&
    pkg !== "all" &&
    !isActivePkgComplete &&
    kind !== "all" &&
    filteredPkgItems.length === 0 &&
    expectedPkgCount > 0 &&
    !pkgError;
  const isPackageLoading =
    isSeedAwaitingFilter ||
    (!hasQuery && pkg !== "all" && activePkgItems === undefined && !pkgError && (pkgLoading === pkg || PKG_BY_NAME.has(pkg)));
  const pkgCountTotal = isPackageLoading || !isActivePkgComplete ? expectedPkgCount : filteredPkgItems.length;
  const pkgCountShown = isPackageLoading ? Math.min(visibleLimit, expectedPkgCount) : visiblePkgItems.length;

  return (
    <div className="cat-shell">
    <div className="wrap api-page">
      <div className="api-head">
        <h1 className="docs-h1">API reference</h1>
        <p className="sec-sub">
          {API_METADATA.itemCount.toLocaleString("en-US")} symbols across {WORKSPACE_PACKAGE_COUNT} packages, parsed from{" "}
          <span className="mono">.blood</span> source.
        </p>
      </div>

      {/* 8-segment proportional Tier 0..7 architecture bar */}
      <section className="api-tiers" aria-label="Filter packages by architecture tier">
        <div className="api-tier-bar" role="group" aria-label="Architecture tiers 0 through 7">
          {ORDERED_TIER_META.map((tm) => {
            const count = API_METADATA.tierCounts[tm.tier] ?? PKGS_BY_TIER[tm.tier]?.length ?? 0;
            const isActive = selectedTier === tm.tier;
            return (
              <button
                key={tm.tier}
                type="button"
                className="api-tier-seg"
                data-active={isActive || undefined}
                aria-pressed={isActive}
                style={{ flex: `${count + 6} 1 0%` }}
                title={`Tier ${tm.tier}: ${tm.label} (${count} ${count === 1 ? "package" : "packages"})`}
                onClick={() => selectTier(tm.tier)}
              >
                <span className="api-tier-seg-top">
                  <span className="api-tier-code mono tnum">T{tm.tier}</span>
                  <span className="api-tier-count mono tnum">{count}</span>
                </span>
                <span className="api-tier-short">{tm.short}</span>
              </button>
            );
          })}
        </div>
        <div className="api-tier-caption">
          {activeTierMeta ? (
            <>
              <span className="api-tier-caption-text">
                {pkg === "all" && !hasQuery ? (
                  <>
                    Filtering by <strong className="mono tnum">T{activeTierMeta.tier}</strong> · {activeTierMeta.short}
                  </>
                ) : (
                  <>
                    <strong className="mono tnum">T{activeTierMeta.tier}</strong> {activeTierMeta.label}:{" "}
                    <span className="api-tier-caption-desc">{activeTierMeta.desc}</span>
                  </>
                )}
              </span>
              <button
                type="button"
                className="whisper api-tier-clear"
                onClick={() => selectTier(activeTierMeta.tier)}
              >
                Show all tiers
              </button>
            </>
          ) : (
            <span className="api-tier-caption-text api-tier-caption-desc">
              Strict DAG: <code className="inline-code">Tier(dep) &lt; Tier(pkg)</code>. Select a tier to filter.
            </span>
          )}
        </div>
      </section>

      <div ref={toolbarRef} className="api-toolbar">
        <div className="api-search-wrap">
          <PxSearch size={12} className="api-search-icon" />
          <input
            ref={inputRef}
            className="api-search-input"
            placeholder={
              selectedTier !== null
                ? `Search symbols in Tier ${selectedTier}...`
                : `Search ${API_METADATA.itemCount.toLocaleString("en-US")} symbols...`
            }
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              setVisibleLimit(DEFAULT_VISIBLE);
              setPendingTargetId(null);
              setMissingAnchorId(null);
            }}
            onKeyDown={(e) => {
              if (e.key === "Escape") {
                if (query) {
                  setQuery("");
                } else {
                  e.currentTarget.blur();
                }
              }
            }}
            aria-label="Search API symbols"
          />
          {hasQuery ? (
            <button
              type="button"
              className="api-search-clear"
              aria-label="Clear search"
              onClick={() => {
                setQuery("");
                inputRef.current?.focus();
              }}
            >
              Clear
            </button>
          ) : (
            <span className="api-search-kbd" aria-hidden="true">
              <Keycap>/</Keycap>
            </span>
          )}
        </div>

        <div
          className="tabs"
          role="tablist"
          aria-label="Filter by symbol kind"
          onPointerEnter={() => {
            if (pkg !== "all") warmPackage(pkg);
          }}
        >
          {KINDS.map((k) => (
            <button
              key={k.id}
              type="button"
              role="tab"
              className="tab"
              aria-selected={kind === k.id}
              data-active={kind === k.id}
              onClick={() => {
                setKind(k.id);
                setVisibleLimit(DEFAULT_VISIBLE);
                setPendingTargetId(null);
              }}
            >
              {k.label}
            </button>
          ))}
        </div>
      </div>

      {/* Fixed/sticky 44px mobile package-picker sub-bar (<= 900px) */}
      <div className="api-mobile-bar-slot">
      <div className="api-mobile-bar" data-open={pkgOpen || undefined}>
        <button
          type="button"
          className="api-mobile-trigger"
          aria-expanded={pkgOpen}
          aria-controls="api-pkg-rail"
          aria-label={`Package menu, selected ${mobileLabel}`}
          onClick={() => setPkgOpen((v) => !v)}
        >
          <PxMenu size={12} />
          <span className="api-mobile-label">{mobileLabel}</span>
          <PxChevronRight size={10} className="api-mobile-chev" />
        </button>
        <span className="api-mobile-divider" aria-hidden="true" />
        <button
          type="button"
          className="api-mobile-filter"
          data-active={hasActiveFilter || undefined}
          aria-label="Jump to search and kind filter"
          onClick={() => {
            setPkgOpen(false);
            toolbarRef.current?.scrollIntoView({ behavior: "smooth", block: "start" });
            requestAnimationFrame(() => inputRef.current?.focus());
          }}
        >
          <PxSearch size={12} />
          <span>{kind !== "all" ? KINDS.find((k) => k.id === kind)?.label ?? "Filter" : "Filter"}</span>
        </button>
      </div>
      </div>

      {pkgOpen && (
        <div
          className="api-sheet-scrim"
          role="presentation"
          onClick={() => setPkgOpen(false)}
        />
      )}

      <div className="api-layout">
        <aside
          id="api-pkg-rail"
          ref={railRef}
          className="api-rail"
          data-open={pkgOpen || undefined}
          aria-label="Packages"
        >
          <div className="api-rail-filter-wrap">
            <PxSearch size={11} className="api-rail-filter-icon" />
            <input
              type="text"
              className="api-rail-filter"
              placeholder={`Filter ${pkgCountLabel(selectedTier !== null ? PKGS_BY_TIER[selectedTier].length : WORKSPACE_PACKAGE_COUNT)}...`}
              value={pkgFilter}
              onChange={(e) => setPkgFilter(e.target.value)}
              aria-label="Filter package list"
            />
            {pkgFilter && (
              <button
                type="button"
                className="api-rail-filter-clear"
                aria-label="Clear package filter"
                onClick={() => setPkgFilter("")}
              >
                <PxClose size={8} />
              </button>
            )}
          </div>

          <div id="api-pkg-nav" className="api-pkg-list" role="group" aria-label="Filter by package">
            <button
              type="button"
              className="api-pkg-btn is-all"
              data-active={pkg === "all" && !hasQuery}
              aria-pressed={pkg === "all" && !hasQuery}
              onClick={() => selectPackage("all")}
            >
              <span className="api-pkg-name">
                {selectedTier !== null ? `All in Tier ${selectedTier}` : "All packages"}
              </span>
              <span className="mono tnum api-pkg-count">{railScopeSymbolCount.toLocaleString("en-US")}</span>
            </button>

            {railGroups.length === 0 ? (
              <div className="api-rail-empty">No packages match "{pkgFilter.trim()}".</div>
            ) : (
              railGroups.map(({ tier, pkgs }) => {
                const tm = getTierMeta(tier);
                const isOpen = trimmedPkgFilter.length > 0 || selectedTier === tier || Boolean(expandedTiers[tier]);
                const groupId = `api-tier-group-${tier}`;
                return (
                  <div key={tier} className="api-tier-group" data-open={isOpen || undefined}>
                    <button
                      type="button"
                      className="api-tier-group-btn"
                      aria-expanded={isOpen}
                      aria-controls={groupId}
                      onClick={() => toggleTierGroup(tier)}
                    >
                      <span className="api-tier-group-left">
                        <PxChevronRight size={9} className="api-tier-group-chev" />
                        <span className="api-tier-group-title">
                          Tier {tier} · {tm.short}
                        </span>
                      </span>
                      <span className="api-tier-group-count mono tnum">{pkgs.length}</span>
                    </button>
                    {isOpen && (
                      <div id={groupId} className="api-tier-group-list">
                        {pkgs.map((p) => {
                          const isSelected = pkg === p.pkg && !hasQuery;
                          return (
                            <button
                              key={p.pkg}
                              type="button"
                              className="api-pkg-btn"
                              data-active={isSelected}
                              aria-pressed={isSelected}
                              title={`${p.path} (${p.itemCount} symbols)`}
                              onPointerEnter={() => warmPackage(p.pkg)}
                              onFocus={() => warmPackage(p.pkg)}
                              onClick={() => selectPackage(p.pkg)}
                            >
                              <span className="api-pkg-name mono">{p.pkg}</span>
                              <span className="mono tnum api-pkg-count">{p.itemCount.toLocaleString("en-US")}</span>
                            </button>
                          );
                        })}
                      </div>
                    )}
                  </div>
                );
              })
            )}
          </div>
        </aside>

        <div ref={cardsRef} className="api-cards">
          {/* Package / search / overview banner */}
          <div className="bench api-pkg-banner">
            {hasQuery ? (
              <>
                <div className="api-pkg-banner-main">
                  <div className="api-pkg-banner-row">
                    <strong>Search results</strong>
                    <StatusTag>{selectedTier !== null ? `Tier ${selectedTier}` : "All packages"}</StatusTag>
                    {selectedTier !== null && (
                      <button
                        type="button"
                        className="whisper"
                        onClick={() => selectTier(selectedTier)}
                      >
                        Search all tiers
                      </button>
                    )}
                  </div>
                  <div className="api-pkg-banner-desc">
                    Matching "{trimmedQuery}" across{" "}
                    {selectedTier !== null
                      ? `${pkgCountLabel(PKGS_BY_TIER[selectedTier].length)} in Tier ${selectedTier}`
                      : pkgCountLabel(WORKSPACE_PACKAGE_COUNT)}
                    .
                  </div>
                </div>
                <span className="mono tnum api-pkg-count">
                  {searchLoading
                    ? "Loading index..."
                    : searchError && !searchEntries
                      ? "Index unavailable"
                      : visibleSearchMatches.length < searchMatches.length
                        ? `${visibleSearchMatches.length} of ${searchMatches.length} shown`
                        : `${searchMatches.length} shown`}
                </span>
              </>
            ) : activePkgMeta ? (
              <div className="api-pkg-banner-stack">
                <div className="api-pkg-banner-top">
                  <div className="api-pkg-banner-main">
                    <div className="api-pkg-banner-row">
                      <strong className="mono" style={{ overflowWrap: "anywhere" }}>{activePkgMeta.path}</strong>
                      <StatusTag>Tier {activePkgMeta.tier}</StatusTag>
                      <span className="api-pkg-kinds mono tnum">{formatKindBreakdown(activePkgMeta)}</span>
                    </div>
                    <div className="api-pkg-banner-desc">
                      <InlineDoc text={formatPkgSummary(activePkgMeta)} />
                    </div>
                  </div>
                  <span className="mono tnum api-pkg-count">
                    {pkgError && !activePkgItems
                      ? "Load failed"
                      : pkgCountShown < pkgCountTotal
                        ? `${pkgCountShown} of ${pkgCountTotal} shown`
                        : `${pkgCountTotal} shown`}
                  </span>
                </div>

                <div className="api-dag" role="group" aria-label="Package dependencies">
                  <div className="api-dag-row">
                    <span className="api-dag-label">
                      Depends on <span className="mono tnum">({activePkgMeta.deps.length})</span>
                    </span>
                    <div className="api-dag-chips">
                      {activePkgMeta.deps.length === 0 ? (
                        <span className="api-dag-none">None (leaf package)</span>
                      ) : (
                        activePkgMeta.deps.map((dep) => {
                          const depMeta = PKG_BY_NAME.get(dep);
                          if (!depMeta) {
                            return (
                              <span
                                key={dep}
                                className="api-dag-chip mono"
                                title={dep}
                                style={{ opacity: 0.65, cursor: "default" }}
                              >
                                {dep}
                              </span>
                            );
                          }
                          return (
                            <button
                              key={dep}
                              type="button"
                              className="api-dag-chip mono"
                              title={`Tier ${depMeta.tier} · ${depMeta.path}`}
                              onClick={() => selectPackage(dep, { scrollToCards: true })}
                            >
                              {dep}
                            </button>
                          );
                        })
                      )}
                    </div>
                  </div>
                  <div className="api-dag-row">
                    <span className="api-dag-label">
                      Used by <span className="mono tnum">({activePkgMeta.usedBy.length})</span>
                    </span>
                    <div className="api-dag-chips">
                      {activePkgMeta.usedBy.length === 0 ? (
                        <span className="api-dag-none">None in workspace</span>
                      ) : (
                        <>
                          {visibleUsedBy.map((u) => {
                            const uMeta = PKG_BY_NAME.get(u);
                            if (!uMeta) {
                              return (
                                <span
                                  key={u}
                                  className="api-dag-chip mono"
                                  title={u}
                                  style={{ opacity: 0.65, cursor: "default" }}
                                >
                                  {u}
                                </span>
                              );
                            }
                            return (
                              <button
                                key={u}
                                type="button"
                                className="api-dag-chip mono"
                                title={`Tier ${uMeta.tier} · ${uMeta.path}`}
                                onClick={() => selectPackage(u, { scrollToCards: true })}
                              >
                                {u}
                              </button>
                            );
                          })}
                          {hiddenUsedByCount > 0 && (
                            <button
                              type="button"
                              className="whisper api-dag-more"
                              onClick={() => setShowAllUsedBy(true)}
                            >
                              +{hiddenUsedByCount} more
                            </button>
                          )}
                          {showAllUsedBy && canFoldUsedBy && (
                            <button
                              type="button"
                              className="whisper api-dag-more"
                              onClick={() => setShowAllUsedBy(false)}
                            >
                              Show fewer
                            </button>
                          )}
                        </>
                      )}
                    </div>
                  </div>
                </div>
              </div>
            ) : (
              <>
                <div className="api-pkg-banner-main">
                  <div className="api-pkg-banner-row">
                    <strong>
                      {activeTierMeta ? `Tier ${activeTierMeta.tier} · ${activeTierMeta.label}` : "All packages"}
                    </strong>
                    <StatusTag>{pkgCountLabel(overviewPackages.length)}</StatusTag>
                  </div>
                  <div className="api-pkg-banner-desc">
                    {activeTierMeta
                      ? activeTierMeta.desc
                      : "Select a package to load its public symbols."}
                  </div>
                </div>
                <span className="mono tnum api-pkg-count">{railScopeSymbolCount.toLocaleString("en-US")} symbols</span>
              </>
            )}
          </div>

          {/* Main body */}
          {hasQuery ? (
            searchLoading && !searchEntries ? (
              <div className="bench api-empty" role="status">
                Loading symbol index...
              </div>
            ) : searchError && !searchEntries ? (
              <div className="bench api-empty" role="alert">
                <p>Could not load the symbol search index.</p>
                <p className="mono" style={{ marginTop: 6, fontSize: 12, opacity: 0.8 }}>{searchError}</p>
                <button
                  type="button"
                  className="btn"
                  style={{ marginTop: 12 }}
                  onClick={fetchSearchIndex}
                >
                  Retry
                </button>
              </div>
            ) : visibleSearchMatches.length === 0 ? (
              <div className="bench api-empty">No symbols match "{trimmedQuery}".</div>
            ) : (
              <>
                {visibleSearchMatches.map((entry) => {
                  const full = cachedItemLookup(entry);
                  if (full) {
                    return (
                      <SymbolCard
                        key={entry.id}
                        item={full}
                        isTarget={highlightedId === entry.id}
                        isExpanded={expanded[entry.id] ?? false}
                        showAllMethods={true}
                        showPkg={true}
                        onToggleExpand={handleToggleExpand}
                        onAnchor={handleAnchor}
                        onWarmFull={warmPackage}
                      />
                    );
                  }
                  return (
                    <section key={entry.id} className="api-card api-card-compact">
                      <div className="api-card-head">
                        <div className="api-card-sig" style={{ minWidth: 0, maxWidth: "100%" }}>
                          <code dangerouslySetInnerHTML={{ __html: highlightBlood(entry.sigShort) }} />
                        </div>
                        <div className="api-card-tags">
                          <button
                            type="button"
                            className="api-dag-chip mono"
                            onClick={() => selectPackage(entry.pkg, { scrollToCards: true })}
                          >
                            {entry.pkg}
                          </button>
                          <StatusTag>{entry.kind}</StatusTag>
                          <button
                            type="button"
                            className="whisper"
                            onClick={() => jumpToSymbol(entry.id)}
                          >
                            Open
                          </button>
                        </div>
                      </div>
                    </section>
                  );
                })}
                {searchMatches.length > visibleSearchMatches.length && (
                  <div className="api-trunc-note">
                    Showing first {visibleSearchMatches.length} of {searchMatches.length} matches.{" "}
                    <button
                      type="button"
                      className="whisper"
                      onClick={() => setVisibleLimit((n) => n + LOAD_MORE_STEP)}
                    >
                      Show more
                    </button>
                  </div>
                )}
              </>
            )
          ) : pkg === "all" ? (
            overviewPackages.length === 0 ? (
              <div className="bench api-empty">No packages contain that symbol kind in this tier.</div>
            ) : (
              <div className="api-overview-grid">
                {overviewPackages.map((p) => (
                  <button
                    key={p.pkg}
                    type="button"
                    className="api-overview-card"
                    onPointerEnter={() => warmPackage(p.pkg)}
                    onFocus={() => warmPackage(p.pkg)}
                    onClick={() => selectPackage(p.pkg, { scrollToCards: true })}
                  >
                    <div className="api-overview-top">
                      <strong className="mono">{p.pkg}</strong>
                      <span className="api-overview-badges">
                        <StatusTag>T{p.tier}</StatusTag>
                        <span className="mono tnum api-pkg-count">
                          {kind === "all" ? p.itemCount.toLocaleString("en-US") : `${(p.kinds[kind] ?? 0).toLocaleString("en-US")} ${kind}`}
                        </span>
                      </span>
                    </div>
                    <div className="api-overview-path mono" style={{ overflowWrap: "anywhere" }}>{p.path}</div>
                    <p className="api-overview-desc"><InlineDoc text={formatPkgSummary(p)} /></p>
                    <div className="api-overview-foot mono tnum">
                      <span>{p.deps.length} {p.deps.length === 1 ? "dep" : "deps"}</span>
                      <span>·</span>
                      <span>{p.usedBy.length} used by</span>
                    </div>
                  </button>
                ))}
              </div>
            )
          ) : isPackageLoading ? (
            <div className="bench api-empty" role="status">
              Loading <span className="mono">{pkg}</span> symbols...
            </div>
          ) : pkgError && !activePkgItems ? (
            <div className="bench api-empty" role="alert">
              <p>Could not load symbols for <span className="mono">{pkg}</span>.</p>
              <p className="mono" style={{ marginTop: 6, fontSize: 12, opacity: 0.8 }}>{pkgError}</p>
              <button
                type="button"
                className="btn"
                style={{ marginTop: 12 }}
                onClick={() => ensurePackageLoaded(pkg)}
              >
                Retry
              </button>
            </div>
          ) : visiblePkgItems.length === 0 ? (
            <div className="bench api-empty">No symbols match that filter.</div>
          ) : (
            <>
              {missingAnchorId && (
                <div className="api-trunc-note" role="status" style={{ marginBottom: 12 }}>
                  Symbol <code className="inline-code">{missingAnchorId}</code> was not found in{" "}
                  <span className="mono">{pkg}</span>.{" "}
                  <button
                    type="button"
                    className="whisper"
                    onClick={() => setMissingAnchorId(null)}
                  >
                    Dismiss
                  </button>
                </div>
              )}
              {visiblePkgItems.map((item) => (
                <SymbolCard
                  key={item.id}
                  item={item}
                  isTarget={highlightedId === item.id}
                  isExpanded={expanded[item.id] ?? false}
                  showAllMethods={false}
                  onToggleExpand={handleToggleExpand}
                  onAnchor={handleAnchor}
                  onWarmFull={warmPackage}
                />
              ))}
              {pkgCountTotal > visiblePkgItems.length && (
                <div className="api-trunc-note">
                  Showing first {visiblePkgItems.length} of {pkgCountTotal} symbols.{" "}
                  <button
                    type="button"
                    className="whisper"
                    onPointerEnter={() => warmPackage(pkg)}
                    onFocus={() => warmPackage(pkg)}
                    onClick={() => {
                      if (!isActivePkgComplete) ensurePackageLoaded(pkg, true);
                      setVisibleLimit((n) => n + LOAD_MORE_STEP);
                    }}
                  >
                    {!isActivePkgComplete && pkgLoading === pkg && visibleLimit > visiblePkgItems.length
                      ? "Loading..."
                      : "Show more"}
                  </button>
                </div>
              )}
            </>
          )}
        </div>
      </div>
    </div>
    </div>
  );
}
