import { Component, lazy, Suspense, useEffect, useState, type ReactNode } from "react";
import { clearChunkReloadGuard, tryReloadForStaleChunk } from "./lib/chunkRecovery";
import { Footer } from "./components/Footer";
import { TopNav } from "./components/TopNav";
import { MOD_BY_ID, PACK_BY_ID, SHADER_BY_ID, SIGNATURE_SHADER_BY_ID } from "./data/catalogData";
import { registerRoutePreloader } from "./lib/prefetch";
import { RouterProvider, useRoute } from "./lib/router";
import { StoreProvider, useStore } from "./lib/store";
// Synchronous in SSR; code-split with instant-sync preload on the client via vite.config.ts.
import { ApiPage, preloadApiPage } from "./pages/ApiPage";
import { ChangelogPage, preloadChangelogPage } from "./pages/ChangelogPage";
import { DownloadPage } from "./pages/DownloadPage";
import { HomePage } from "./pages/HomePage";
import { ModsPage } from "./pages/ModsPage";
import { NotFoundPage } from "./pages/NotFoundPage";
import { PacksPage } from "./pages/PacksPage";
import { PlaygroundPage, preloadPlaygroundPage } from "./pages/PlaygroundPage";
import { ShadersPage } from "./pages/ShadersPage";
import { SubmitPage, preloadSubmitPage } from "./pages/SubmitPage";

registerRoutePreloader("/api", preloadApiPage);
registerRoutePreloader("/changelog", preloadChangelogPage);
registerRoutePreloader("/submit", preloadSubmitPage);
registerRoutePreloader("/playground", preloadPlaygroundPage);

const LazyCommandPalette = lazy(() =>
  import("./components/CommandPalette").then((m) => ({ default: m.CommandPalette }))
);

function ApiPageFallback() {
  return (
    <div className="cat-shell">
      <div className="wrap api-page">
        <div className="api-head">
          <h1 className="docs-h1">API reference</h1>
          <p className="sec-sub">Loading package index...</p>
        </div>
      </div>
    </div>
  );
}

function PageFallback({ title }: { title: string }) {
  return (
    <div className="cat-shell">
      <div className="wrap cat-page">
        <div className="cat-head">
          <div>
            <h1 className="cat-title">{title}</h1>
            <p className="cat-sub">Loading...</p>
          </div>
        </div>
      </div>
    </div>
  );
}

class PaletteErrorBoundary extends Component<
  { open: boolean; preserveForm: boolean; onClose: () => void; children: ReactNode },
  { failed: boolean }
> {
  state = { failed: false };

  static getDerivedStateFromError(): { failed: boolean } {
    return { failed: true };
  }

  componentDidCatch(error: unknown): void {
    if (!this.props.preserveForm) {
      tryReloadForStaleChunk(error);
    }
  }

  render() {
    if (this.state.failed) {
      if (!this.props.open) return null;
      return (
        <div className="mc-modal-backdrop" role="presentation" onClick={this.props.onClose}>
          <div
            className="mc-panel"
            role="dialog"
            aria-modal="true"
            aria-label="Search needs reload"
            style={{ maxWidth: 400, padding: 20, display: "grid", gap: 12 }}
            onClick={(e) => e.stopPropagation()}
          >
            <p style={{ margin: 0 }}>
              Marrow was just updated. Reload the page to open search.
            </p>
            <div style={{ display: "flex", gap: 8, justifyContent: "flex-end" }}>
              <button type="button" className="mc-btn mc-btn-sm" onClick={this.props.onClose}>
                Close
              </button>
              <button
                type="button"
                className="mc-btn mc-btn-sm mc-btn-primary"
                onClick={() => {
                  clearChunkReloadGuard();
                  window.location.reload();
                }}
              >
                Reload
              </button>
            </div>
          </div>
        </div>
      );
    }
    return this.props.children;
  }
}

function PaletteHost() {
  const { paletteOpen, setPaletteOpen } = useStore();
  const { path } = useRoute();
  const [mounted, setMounted] = useState(false);

  useEffect(() => {
    if (paletteOpen) setMounted(true);
  }, [paletteOpen]);

  if (!mounted && !paletteOpen) return null;
  const cleanPath = path.split("?", 1)[0];
  const preserveForm = cleanPath === "/submit" || cleanPath === "/playground";
  return (
    <PaletteErrorBoundary
      open={paletteOpen}
      preserveForm={preserveForm}
      onClose={() => setPaletteOpen(false)}
    >
      <Suspense fallback={null}>
        <LazyCommandPalette />
      </Suspense>
    </PaletteErrorBoundary>
  );
}

function PageSwitch() {
  const { path } = useRoute();
  const cleanPath = path.split("?", 1)[0];

  useEffect(() => {
    let title = "Marrow";
    if (cleanPath === "/mods") title = "Mods | Marrow";
    else if (cleanPath.startsWith("/mods/")) {
      const mod = MOD_BY_ID[cleanPath.slice("/mods/".length)];
      title = mod ? `${mod.name} | Marrow` : "Not Found | Marrow";
    } else if (cleanPath === "/packs") title = "Packs | Marrow";
    else if (cleanPath === "/packs/shared") title = "Shared Pack | Marrow";
    else if (cleanPath.startsWith("/packs/")) {
      const pack = PACK_BY_ID[cleanPath.slice("/packs/".length)];
      title = pack ? `${pack.name} | Marrow` : "Not Found | Marrow";
    } else if (cleanPath === "/shaders") title = "Shaders | Marrow";
    else if (cleanPath === "/shaders/shared") title = "Shared Look | Marrow";
    else if (cleanPath.startsWith("/shaders/")) {
      const slug = cleanPath.slice("/shaders/".length);
      const sh = SIGNATURE_SHADER_BY_ID[slug] ?? SHADER_BY_ID[slug];
      title = sh ? `${sh.name} | Marrow` : "Not Found | Marrow";
    } else if (cleanPath === "/download") title = "Download | Marrow";
    else if (cleanPath === "/changelog") title = "Changelog | Marrow";
    else if (cleanPath === "/submit") title = "Submit | Marrow";
    else if (cleanPath === "/api") title = "API Reference | Marrow";
    else if (cleanPath === "/playground") title = "Playground | Marrow";
    else if (cleanPath !== "/") title = "Not Found | Marrow";
    document.title = title;
  }, [cleanPath]);

  if (cleanPath === "/") return <HomePage />;
  if (cleanPath === "/mods") return <ModsPage />;
  if (cleanPath.startsWith("/mods/")) return <ModsPage slug={cleanPath.slice("/mods/".length)} />;
  if (cleanPath === "/packs") return <PacksPage />;
  if (cleanPath.startsWith("/packs/")) return <PacksPage slug={cleanPath.slice("/packs/".length)} />;
  if (cleanPath === "/shaders") return <ShadersPage />;
  if (cleanPath.startsWith("/shaders/")) return <ShadersPage slug={cleanPath.slice("/shaders/".length)} />;
  if (cleanPath === "/download") return <DownloadPage />;
  if (cleanPath === "/changelog") {
    return (
      <Suspense fallback={<PageFallback title="Changelog" />}>
        <ChangelogPage />
      </Suspense>
    );
  }
  if (cleanPath === "/submit") {
    return (
      <Suspense fallback={<PageFallback title="Submit" />}>
        <SubmitPage />
      </Suspense>
    );
  }
  if (cleanPath === "/api") {
    return (
      <Suspense fallback={<ApiPageFallback />}>
        <ApiPage />
      </Suspense>
    );
  }
  if (cleanPath === "/playground") {
    return (
      <Suspense fallback={<PageFallback title="Playground" />}>
        <PlaygroundPage />
      </Suspense>
    );
  }
  return <NotFoundPage />;
}

export function App({ initialUrl }: { initialUrl?: string }) {
  return (
    <RouterProvider initialUrl={initialUrl}>
      <StoreProvider>
        <TopNav />
        <main>
          <PageSwitch />
        </main>
        <Footer />
        <PaletteHost />
      </StoreProvider>
    </RouterProvider>
  );
}