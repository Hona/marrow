import { lazy, Suspense, useEffect, useState } from "react";
import { Footer } from "./components/Footer";
import { TopNav } from "./components/TopNav";
import { MOD_BY_ID, PACK_BY_ID, SHADER_BY_ID } from "./data/catalogData";
import { DOC_TITLES, resolveDocSlugLight as resolveDocSlug } from "./generated/docsMeta";
import { RouterProvider, useRoute } from "./lib/router";
import { StoreProvider, useStore } from "./lib/store";
// Synchronous in SSR; wrapped behind React.lazy on the client via vite.config.ts.
import { ApiPage } from "./pages/ApiPage";
import { DocsPage } from "./pages/DocsPage";
import { HomePage } from "./pages/HomePage";
import { ModsPage } from "./pages/ModsPage";
import { NotFoundPage } from "./pages/NotFoundPage";
import { PacksPage } from "./pages/PacksPage";
import { PlaygroundPage } from "./pages/PlaygroundPage";
import { ShadersPage } from "./pages/ShadersPage";
import { SubmitPage } from "./pages/SubmitPage";

const LazyCommandPalette = lazy(() =>
  import("./components/CommandPalette").then((m) => ({ default: m.CommandPalette }))
);

function ApiPageFallback() {
  return (
    <div className="wrap">
      <div className="api-head">
        <h1 className="docs-h1">API reference</h1>
        <p className="sec-sub">Loading package index...</p>
      </div>
    </div>
  );
}

function PaletteHost() {
  const { paletteOpen } = useStore();
  const [mounted, setMounted] = useState(false);

  useEffect(() => {
    if (paletteOpen) setMounted(true);
  }, [paletteOpen]);

  if (!mounted && !paletteOpen) return null;
  return (
    <Suspense fallback={null}>
      <LazyCommandPalette />
    </Suspense>
  );
}

function PageSwitch() {
  const { path } = useRoute();
  const cleanPath = path.split("?", 1)[0];

  useEffect(() => {
    let title = "Marrow";
    if (cleanPath === "/docs") title = "Docs | Marrow";
    else if (cleanPath.startsWith("/docs/")) {
      const slug = resolveDocSlug(cleanPath.slice("/docs/".length));
      const docTitle = slug ? DOC_TITLES[slug] : undefined;
      title = docTitle ? `${docTitle} | Marrow Docs` : "Not Found | Marrow";
    } else if (cleanPath === "/mods") title = "Mods | Marrow";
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
      const sh = SHADER_BY_ID[cleanPath.slice("/shaders/".length)];
      title = sh ? `${sh.name} | Marrow` : "Not Found | Marrow";
    } else if (cleanPath === "/submit") title = "Submit | Marrow";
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
  if (cleanPath === "/submit") return <SubmitPage />;
  if (cleanPath === "/docs") {
    return (
      <Suspense fallback={null}>
        <DocsPage />
      </Suspense>
    );
  }
  if (cleanPath.startsWith("/docs/")) {
    const rawSlug = cleanPath.slice("/docs/".length);
    const resolved = resolveDocSlug(rawSlug);
    return resolved ? (
      <Suspense fallback={null}>
        <DocsPage slug={rawSlug} />
      </Suspense>
    ) : (
      <NotFoundPage />
    );
  }
  if (cleanPath === "/api") {
    return (
      <Suspense fallback={<ApiPageFallback />}>
        <ApiPage />
      </Suspense>
    );
  }
  if (cleanPath === "/playground") return <PlaygroundPage />;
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
