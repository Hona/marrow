/**
 * Client-side route prefetching, HTTP-cache warming, and Speculation Rules helpers.
 *
 * Never runs on initial page load (so Lighthouse LCP/TBT and bandwidth stay clean);
 * callers invoke these only on user intent (hover, focus, pointerdown, or first interaction).
 *
 * Uses same-origin low-priority fetch() (paired with short HTML Cache-Control: max-age=60)
 * so browsers that disable or lack Speculation Rules (Helium, Brave, Firefox, Safari) still
 * get zero-RTT cross-boundary navigations, plus Speculation Rules prerender on Chrome/Edge.
 */

type Preloader = () => void;

interface NetworkInfo {
  saveData?: boolean;
  effectiveType?: string;
}

type PrerenderDocument = Document & { prerendering?: boolean };
type PriorityRequestInit = RequestInit & { priority?: "high" | "low" | "auto" };

const MAX_ACTIVE_PRERENDERS = 2;
const DOC_WARM_TTL_MS = 50_000;
const routePreloaders = new Map<string, Preloader>();
const fetchedAt = new Map<string, number>();
const fetchInflight = new Map<string, Promise<void>>();
const prerenderedDocs = new Map<string, HTMLScriptElement>();
let topNavWarmedAt = 0;

export function canPrefetch(opts?: { allowSlow3g?: boolean }): boolean {
  if (typeof window === "undefined" || typeof document === "undefined") return false;
  if ((document as PrerenderDocument).prerendering) return false;
  const conn = (navigator as Navigator & { connection?: NetworkInfo }).connection;
  if (conn?.saveData) return false;
  const et = conn?.effectiveType;
  if (et === "slow-2g" || et === "2g") return false;
  if (!opts?.allowSlow3g && et === "3g") return false;
  return true;
}

function supportsSpeculationRules(): boolean {
  return (
    typeof HTMLScriptElement !== "undefined" &&
    typeof HTMLScriptElement.supports === "function" &&
    HTMLScriptElement.supports("speculationrules")
  );
}

function cleanSameOriginPath(href: string): string | null {
  if (!href || !href.startsWith("/") || href.startsWith("//")) return null;
  const hashIdx = href.indexOf("#");
  return hashIdx >= 0 ? href.slice(0, hashIdx) : href;
}

function normalizeRouteKey(href: string): string {
  const clean = href.split(/[?#]/, 1)[0] || "/";
  return clean.length > 1 && clean.endsWith("/") ? clean.slice(0, -1) : clean;
}

export function registerRoutePreloader(routePath: string, fn: Preloader): void {
  routePreloaders.set(normalizeRouteKey(routePath), fn);
}

function addPrerenderRule(url: string): void {
  if (!supportsSpeculationRules() || prerenderedDocs.has(url)) return;
  if (prerenderedDocs.size >= MAX_ACTIVE_PRERENDERS) {
    const oldest = prerenderedDocs.keys().next().value;
    if (oldest !== undefined) {
      prerenderedDocs.get(oldest)?.remove();
      prerenderedDocs.delete(oldest);
    }
  }
  const s = document.createElement("script");
  s.type = "speculationrules";
  s.textContent = JSON.stringify({
    prerender: [{ urls: [url], eagerness: "immediate" }],
  });
  document.head.appendChild(s);
  prerenderedDocs.set(url, s);
}

function warmHttpCache(url: string): Promise<void> {
  const now = Date.now();
  const last = fetchedAt.get(url);
  if (last !== undefined && now - last < DOC_WARM_TTL_MS) {
    return Promise.resolve();
  }
  const existing = fetchInflight.get(url);
  if (existing) return existing;

  const init: PriorityRequestInit = {
    credentials: "same-origin",
    priority: "low",
  };
  const req = fetch(url, init)
    .then(async (res) => {
      if (res.ok) {
        // Drain body so the browser commits the full response to the HTTP cache.
        await res.arrayBuffer();
        fetchedAt.set(url, Date.now());
      }
    })
    .catch(() => {})
    .finally(() => {
      fetchInflight.delete(url);
    });
  fetchInflight.set(url, req);
  return req;
}

function prefetchDocument(url: string, prerender: boolean): void {
  const warm = warmHttpCache(url);
  if (prerender && supportsSpeculationRules()) {
    // Wait for the HTTP cache write so Chrome/Edge do not issue a duplicate request.
    warm.then(() => {
      if (canPrefetch()) addPrerenderRule(url);
    });
  }
}

export function prefetchRoute(href: string, opts?: { prerender?: boolean }): void {
  if (!canPrefetch({ allowSlow3g: !opts?.prerender })) return;
  const clean = cleanSameOriginPath(href);
  if (!clean) return;

  if (/^\/docs(?:[/?]|$)/.test(clean)) {
    const target = clean === "/docs" ? "/docs/" : clean;
    prefetchDocument(target, Boolean(opts?.prerender));
    return;
  }

  const key = normalizeRouteKey(clean);
  const loader = routePreloaders.get(key);
  if (loader) loader();
}

/**
 * Warms the two non-inline TopNav destinations (/api/ chunk and /docs/ document)
 * after the user shows navigation intent, keeping initial page load untouched.
 */
export function warmTopNav(): void {
  const now = Date.now();
  if (now - topNavWarmedAt < DOC_WARM_TTL_MS) return;
  if (!canPrefetch()) return;
  topNavWarmedAt = now;
  const cur = normalizeRouteKey(window.location.pathname);
  if (cur !== "/api") {
    prefetchRoute("/api/");
  }
  prefetchRoute("/docs/", { prerender: true });
}