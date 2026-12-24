import { createContext, useCallback, useContext, useEffect, useRef, useState, type AnchorHTMLAttributes, type FocusEvent, type MouseEvent, type PointerEvent, type ReactNode, type Ref, type TouchEvent } from "react";
import { prefetchRoute } from "./prefetch";

export interface NavigateOptions {
  replace?: boolean;
  preserveScroll?: boolean;
}

interface LocationState {
  path: string;
  hash: string;
  preserveScroll?: boolean;
}

interface RouterState {
  path: string;
  hash: string;
  navigate: (to: string, opts?: NavigateOptions) => void;
}

const RouterCtx = createContext<RouterState>({
  path: "/",
  hash: "",
  navigate: () => {},
});

function normalizePath(raw: string): { path: string; hash: string; url: string } {
  const splitIdx = raw.search(/[?#]/);
  const rawPathname = splitIdx >= 0 ? raw.slice(0, splitIdx) : raw;
  const suffix = splitIdx >= 0 ? raw.slice(splitIdx) : "";
  const hashIdx = suffix.indexOf("#");
  const query = hashIdx >= 0 ? suffix.slice(0, hashIdx) : suffix;
  const hash = hashIdx >= 0 && hashIdx + 1 < suffix.length ? suffix.slice(hashIdx) : "";
  let pathname = rawPathname || "/";
  if (!pathname.startsWith("/")) pathname = "/" + pathname;
  const publicPath = pathname;
  if (pathname.length > 1 && pathname.endsWith("/")) pathname = pathname.slice(0, -1);
  return { path: pathname + query, hash, url: publicPath + query + hash };
}

/** Bloodline builds the docs as their own pages, so links to them load like any other site. */
function isDocs(to: string): boolean {
  return /^\/docs(?:[/?#]|$)/.test(to);
}

export function RouterProvider({ initialUrl, children }: { initialUrl?: string; children: ReactNode }) {
  const [loc, setLoc] = useState<LocationState>(() => {
    if (initialUrl) {
      const { path, hash } = normalizePath(initialUrl);
      return { path, hash };
    }
    if (typeof window !== "undefined") {
      const { path, hash } = normalizePath(window.location.pathname + window.location.search + window.location.hash);
      return { path, hash };
    }
    return { path: "/", hash: "" };
  });
  const locRef = useRef<LocationState>(loc);

  const scrollToHash = useCallback((hash: string) => {
    if (!hash || typeof document === "undefined") return;
    const id = hash.slice(1);
    requestAnimationFrame(() => {
      const el = document.getElementById(id);
      if (el) el.scrollIntoView({ behavior: "smooth", block: "start" });
    });
  }, []);

  const navigate = useCallback(
    (to: string, opts?: NavigateOptions) => {
      if (typeof window === "undefined") return;
      if (isDocs(to)) {
        window.location.assign(to);
        return;
      }
      const next = normalizePath(to);
      const prev = locRef.current;
      const samePath = next.path === prev.path;
      const sameHash = next.hash === prev.hash;
      const currentUrl = window.location.pathname + window.location.search + window.location.hash;
      if (opts?.replace) {
        if (currentUrl !== next.url) {
          window.history.replaceState(null, "", next.url);
        }
      } else {
        window.history.pushState(null, "", next.url);
      }
      if (!samePath || !sameHash) {
        const nextLoc: LocationState = opts?.preserveScroll
          ? { path: next.path, hash: next.hash, preserveScroll: true }
          : { path: next.path, hash: next.hash };
        locRef.current = nextLoc;
        setLoc(nextLoc);
      }
      if (!opts?.preserveScroll) {
        if (next.hash) {
          scrollToHash(next.hash);
        } else if (!samePath) {
          window.scrollTo({ top: 0, behavior: "instant" as ScrollBehavior });
        }
      }
    },
    [scrollToHash]
  );

  useEffect(() => {
    const onPop = () => {
      const { path, hash } = normalizePath(window.location.pathname + window.location.search + window.location.hash);
      const next: LocationState = { path, hash };
      locRef.current = next;
      setLoc((prev) => (prev.path === path && prev.hash === hash ? prev : next));
    };
    window.addEventListener("popstate", onPop);
    return () => window.removeEventListener("popstate", onPop);
  }, []);

  useEffect(() => {
    if (loc.hash && !loc.preserveScroll) scrollToHash(loc.hash);
  }, [loc.hash, loc.preserveScroll, scrollToHash]);

  return <RouterCtx.Provider value={{ path: loc.path, hash: loc.hash, navigate }}>{children}</RouterCtx.Provider>;
}

export function useRoute() {
  return useContext(RouterCtx);
}

let hoverPrerenderTimer = 0;

export function Link({
  href,
  onClick,
  onPointerEnter,
  onPointerLeave,
  onPointerDown,
  onTouchStart,
  onFocus,
  children,
  ref,
  ...rest
}: AnchorHTMLAttributes<HTMLAnchorElement> & { href: string; ref?: Ref<HTMLAnchorElement> }) {
  const { navigate } = useRoute();
  const handleClick = (e: MouseEvent<HTMLAnchorElement>) => {
    onClick?.(e);
    if (
      e.defaultPrevented ||
      e.button !== 0 ||
      e.metaKey ||
      e.ctrlKey ||
      e.shiftKey ||
      e.altKey ||
      rest.target === "_blank" ||
      /^https?:|^mailto:/.test(href) ||
      isDocs(href)
    ) {
      return;
    }
    e.preventDefault();
    navigate(href);
  };
  const handlePointerEnter = (e: PointerEvent<HTMLAnchorElement>) => {
    onPointerEnter?.(e);
    if (rest.target === "_blank") return;
    prefetchRoute(href);
    if (isDocs(href)) {
      if (hoverPrerenderTimer) window.clearTimeout(hoverPrerenderTimer);
      hoverPrerenderTimer = window.setTimeout(() => {
        hoverPrerenderTimer = 0;
        prefetchRoute(href, { prerender: true });
      }, 60);
    }
  };
  const handlePointerLeave = (e: PointerEvent<HTMLAnchorElement>) => {
    onPointerLeave?.(e);
    if (hoverPrerenderTimer) {
      window.clearTimeout(hoverPrerenderTimer);
      hoverPrerenderTimer = 0;
    }
  };
  const handlePointerDown = (e: PointerEvent<HTMLAnchorElement>) => {
    onPointerDown?.(e);
    if (rest.target === "_blank") return;
    prefetchRoute(href, { prerender: true });
  };
  const handleTouchStart = (e: TouchEvent<HTMLAnchorElement>) => {
    onTouchStart?.(e);
    if (rest.target === "_blank") return;
    prefetchRoute(href, { prerender: true });
  };
  const handleFocus = (e: FocusEvent<HTMLAnchorElement>) => {
    onFocus?.(e);
    if (rest.target === "_blank") return;
    prefetchRoute(href, { prerender: true });
  };
  return (
    <a
      ref={ref}
      href={href}
      onClick={handleClick}
      onPointerEnter={handlePointerEnter}
      onPointerLeave={handlePointerLeave}
      onPointerDown={handlePointerDown}
      onTouchStart={handleTouchStart}
      onFocus={handleFocus}
      {...rest}
    >
      {children}
    </a>
  );
}
