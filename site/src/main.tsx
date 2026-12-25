import { Component, StrictMode, type ErrorInfo, type ReactNode } from "react";
import { createRoot, hydrateRoot } from "react-dom/client";
import "./styles/tokens.css";
import "./styles/global.css";
import "./styles/pages.css";
import "./styles/catalog.css";
import { App } from "./App";
import { clearChunkReloadGuard, isChunkLoadError, tryReloadForStaleChunk } from "./lib/chunkRecovery";
import "./styles/minecraft-theme.css";

const API_PENDING_TIMEOUT_MS = 3000;

interface ApiPendingController {
  startedAt: number;
  released: boolean;
  timer: number | ReturnType<typeof window.setTimeout>;
  disarm: () => void;
  release: () => void;
}

type ApiPendingWindow = Window & {
  __marrowApiPending?: ApiPendingController;
};

function normalizePathname(raw: string | null): string {
  if (!raw) return "";
  const pathname = raw.startsWith("/") ? raw : `/${raw}`;
  return pathname.length > 1 && pathname.endsWith("/") ? pathname.slice(0, -1) : pathname;
}

function hasNonDefaultApiSelection(search: string, hash: string): boolean {
  const params = new URLSearchParams(search);
  const pkg = params.get("pkg");
  if (pkg !== null && pkg.trim() !== "" && pkg !== "marrow") return true;
  const tier = params.get("tier");
  if (tier !== null && tier.trim() !== "") return true;
  let fragment = hash.startsWith("#") ? hash.slice(1) : hash;
  if (fragment) {
    try {
      fragment = decodeURIComponent(fragment);
    } catch {
      // Keep raw fragment when percent-encoding is malformed.
    }
    const colonIdx = fragment.indexOf(":");
    if (colonIdx > 0 && fragment.slice(0, colonIdx) !== "marrow") return true;
  }
  return false;
}

function isCriticalLoadError(event: Event): boolean {
  const target = event.target;
  if (!target || target === window) return true;
  if (typeof Element !== "undefined" && target instanceof Element) {
    const tag = target.tagName.toUpperCase();
    if (tag === "SCRIPT") return true;
    if (tag === "LINK") {
      const rel = (target.getAttribute("rel") ?? "").toLowerCase();
      return /(?:^|\s)(?:modulepreload|stylesheet)(?:\s|$)/.test(rel);
    }
  }
  return false;
}

function releaseApiPending(): void {
  const win = window as ApiPendingWindow;
  const pending = win.__marrowApiPending;
  if (pending) {
    pending.release();
    if (win.__marrowApiPending === pending) {
      delete win.__marrowApiPending;
    }
  }
  document.documentElement.removeAttribute("data-api-pending");
}

function watchApiPendingRelease(rootEl: HTMLElement, timeoutMs: number, startedAt: number): void {
  const win = window as ApiPendingWindow;
  const docEl = document.documentElement;
  let released = false;

  const onError = (event: Event) => {
    if (isCriticalLoadError(event)) {
      release();
    }
  };
  const onFail = () => {
    release();
  };
  const checkRoute = () => {
    if (!docEl.hasAttribute("data-api-pending") || normalizePathname(window.location.pathname) !== "/api") {
      release();
    }
  };

  const attrObserver =
    typeof MutationObserver !== "undefined"
      ? new MutationObserver(() => {
          if (!docEl.hasAttribute("data-api-pending")) release();
        })
      : null;
  const rootObserver =
    typeof MutationObserver !== "undefined" ? new MutationObserver(checkRoute) : null;

  const disarm = () => {
    if (controller.timer) {
      window.clearTimeout(controller.timer);
      controller.timer = 0;
    }
    attrObserver?.disconnect();
    rootObserver?.disconnect();
    window.removeEventListener("popstate", checkRoute);
    window.removeEventListener("error", onError, true);
    window.removeEventListener("unhandledrejection", onFail);
    window.removeEventListener("vite:preloadError", onFail);
  };

  const release = () => {
    if (released) return;
    released = true;
    controller.released = true;
    disarm();
    docEl.removeAttribute("data-api-pending");
    if (win.__marrowApiPending === controller) {
      delete win.__marrowApiPending;
    }
  };

  const controller: ApiPendingController = {
    startedAt,
    released: false,
    timer: 0,
    disarm,
    release,
  };

  win.__marrowApiPending = controller;
  docEl.setAttribute("data-api-pending", "1");
  attrObserver?.observe(docEl, { attributes: true, attributeFilter: ["data-api-pending"] });
  rootObserver?.observe(rootEl, { childList: true, subtree: true });
  window.addEventListener("popstate", checkRoute);
  window.addEventListener("error", onError, true);
  window.addEventListener("unhandledrejection", onFail);
  window.addEventListener("vite:preloadError", onFail);
  controller.timer = window.setTimeout(release, timeoutMs);
}

function adoptOrStartApiPending(rootEl: HTMLElement): void {
  const win = window as ApiPendingWindow;
  const boot = win.__marrowApiPending;
  if (boot) {
    if (boot.released) {
      delete win.__marrowApiPending;
      document.documentElement.removeAttribute("data-api-pending");
      return;
    }
    const startedAt = typeof boot.startedAt === "number" ? boot.startedAt : Date.now();
    const elapsed = Math.max(0, Date.now() - startedAt);
    const remainingMs = Math.max(0, Math.min(API_PENDING_TIMEOUT_MS, API_PENDING_TIMEOUT_MS - elapsed));
    boot.disarm();
    if (remainingMs === 0) {
      delete win.__marrowApiPending;
      document.documentElement.removeAttribute("data-api-pending");
      return;
    }
    watchApiPendingRelease(rootEl, remainingMs, startedAt);
    return;
  }
  watchApiPendingRelease(rootEl, API_PENDING_TIMEOUT_MS, Date.now());
}

function getCurrentRouteKey(): string {
  if (typeof window === "undefined") return "";
  return normalizePathname(window.location.pathname) + window.location.search + window.location.hash;
}

interface RootErrorBoundaryState {
  hasError: boolean;
  errorRoute: string;
  reloading: boolean;
}

class RootErrorBoundary extends Component<{ children: ReactNode }, RootErrorBoundaryState> {
  state: RootErrorBoundaryState = { hasError: false, errorRoute: "", reloading: false };

  private readonly handlePopState = (): void => {
    if (!this.state.hasError) return;
    if (getCurrentRouteKey() === this.state.errorRoute) return;
    releaseApiPending();
    this.setState({ hasError: false, errorRoute: "", reloading: false });
  };

  static getDerivedStateFromError(error: unknown): RootErrorBoundaryState {
    return {
      hasError: true,
      errorRoute: getCurrentRouteKey(),
      reloading: isChunkLoadError(error),
    };
  }

  componentDidMount(): void {
    window.addEventListener("popstate", this.handlePopState);
    if (this.state.hasError && getCurrentRouteKey() !== this.state.errorRoute) {
      releaseApiPending();
      this.setState({ hasError: false, errorRoute: "", reloading: false });
    }
  }

  componentWillUnmount(): void {
    window.removeEventListener("popstate", this.handlePopState);
  }

  componentDidCatch(error: unknown, _info: ErrorInfo): void {
    releaseApiPending();
    if (tryReloadForStaleChunk(error)) return;
    if (this.state.reloading) {
      this.setState({ reloading: false });
    }
  }

  render() {
    if (this.state.hasError) {
      if (this.state.reloading) return null;
      return (
        <main>
          <div className="wrap notfound" role="alert">
            <span className="mono notfound-code">ERROR</span>
            <h1>Could not load page.</h1>
            <p>A required script failed to load. Reload to try again.</p>
            <div className="notfound-actions">
              <button
                type="button"
                className="btn btn-primary"
                onClick={() => {
                  clearChunkReloadGuard();
                  window.location.reload();
                }}
              >
                Retry
              </button>
              <a href="/" className="btn">
                Back home
              </a>
            </div>
          </div>
        </main>
      );
    }
    return this.props.children;
  }
}

const rootEl = document.getElementById("root")!;
const tree = (
  <StrictMode>
    <RootErrorBoundary>
      <App />
    </RootErrorBoundary>
  </StrictMode>
);

const ssrPath = normalizePathname(rootEl.getAttribute("data-ssr-path"));
const currentPath = normalizePathname(window.location.pathname);
const hasPrerenderedDom = rootEl.hasChildNodes() && rootEl.innerHTML.trim() !== "<!--app-html-->";
const isNonDefaultApi =
  currentPath === "/api" && hasNonDefaultApiSelection(window.location.search, window.location.hash);

const isQueryDrivenRoute =
  window.location.search.length > 1 &&
  (currentPath === "/mods" ||
    currentPath === "/submit" ||
    currentPath === "/packs/shared" ||
    currentPath === "/shaders/shared");

if (hasPrerenderedDom && ssrPath !== "" && ssrPath === currentPath && !isNonDefaultApi && !isQueryDrivenRoute) {
  releaseApiPending();
  hydrateRoot(rootEl, tree);
} else {
  if (isNonDefaultApi) {
    adoptOrStartApiPending(rootEl);
  } else {
    releaseApiPending();
  }
  createRoot(rootEl).render(tree);
}