import { resolve } from "node:path";
import { defineConfig, type Plugin } from "vite";
import react from "@vitejs/plugin-react";

const APP_ABS = resolve(import.meta.dirname, "src", "App.tsx").replace(/\\/g, "/");
const CHUNK_RECOVERY_ABS = resolve(import.meta.dirname, "src", "lib", "chunkRecovery.ts").replace(/\\/g, "/");

interface LazyPageSpec {
  source: string;
  exportName: string;
  preloadName: string;
  absPath: string;
  virtualId: string;
}

const LAZY_PAGES: readonly LazyPageSpec[] = [
  { source: "./pages/ApiPage", exportName: "ApiPage", preloadName: "preloadApiPage" },
  { source: "./pages/ChangelogPage", exportName: "ChangelogPage", preloadName: "preloadChangelogPage" },
  { source: "./pages/SubmitPage", exportName: "SubmitPage", preloadName: "preloadSubmitPage" },
  { source: "./pages/PlaygroundPage", exportName: "PlaygroundPage", preloadName: "preloadPlaygroundPage" },
].map((p) => ({
  ...p,
  absPath: resolve(import.meta.dirname, "src", `${p.source.slice(2)}.tsx`).replace(/\\/g, "/"),
  virtualId: `\0marrow:lazy-${p.exportName}`,
}));

const LAZY_BY_SOURCE = new Map(LAZY_PAGES.map((p) => [p.source, p]));
const LAZY_BY_ID = new Map(LAZY_PAGES.map((p) => [p.virtualId, p]));

function toPosix(p: string): string {
  return p.replace(/\\/g, "/").split("?", 1)[0];
}

/**
 * Keeps secondary routes synchronous during SSR (so entry-server.tsx renderToString emits full HTML)
 * while code-splitting them on the client so primary routes stay light.
 * Once preloaded on hover/focus/intent, the wrapper mounts the resolved component synchronously
 * with no Suspense fallback flash, while locking element identity per mount so in-flight loads
 * never unmount and remount.
 */
function clientLazyPagesPlugin(isSsrBuild: boolean): Plugin {
  return {
    name: "marrow-client-lazy-pages",
    enforce: "pre",
    resolveId(source, importer, options) {
      if (isSsrBuild || options?.ssr) return null;
      if (!importer || toPosix(importer) !== APP_ABS) return null;
      return LAZY_BY_SOURCE.get(source)?.virtualId ?? null;
    },
    load(id) {
      const spec = LAZY_BY_ID.get(id);
      if (!spec) return null;
      return [
        'import { createElement, lazy, useState } from "react";',
        `import { recoverLazyImport } from ${JSON.stringify(CHUNK_RECOVERY_ABS)};`,
        "let Resolved = null;",
        "let pending = null;",
        "function load() {",
        "  if (Resolved) return Promise.resolve({ default: Resolved });",
        "  if (!pending) {",
        `    pending = import(${JSON.stringify(spec.absPath)}).then((m) => {`,
        `      Resolved = m.${spec.exportName};`,
        "      return { default: Resolved };",
        "    }).catch((err) => {",
        "      pending = null;",
        "      throw err;",
        "    });",
        "  }",
        "  return pending;",
        "}",
        "const Lazy = lazy(() => recoverLazyImport(load));",
        `export function ${spec.preloadName}() {`,
        "  if (!Resolved) load().catch(() => {});",
        "}",
        `export function ${spec.exportName}(props) {`,
        "  const [sync] = useState(() => Resolved);",
        "  return createElement(sync || Lazy, props);",
        "}",
      ].join("\n");
    },
  };
}

export default defineConfig(({ isSsrBuild }) => ({
  plugins: [clientLazyPagesPlugin(Boolean(isSsrBuild)), react()],
  // `bun run dev:docs` serves the docs.
  server: { proxy: { "/docs": "http://127.0.0.1:3000" } },
  build: {
    target: "es2022",
    outDir: isSsrBuild ? "dist-ssr" : "dist",
    emptyOutDir: true,
    assetsInlineLimit: 4096,
    rolldownOptions: isSsrBuild
      ? undefined
      : {
          output: {
            codeSplitting: {
              groups: [
                { name: "vendor-react", test: /node_modules[\\/]react(-dom)?[\\/]/, priority: 20 },
                { name: "data-api-manifest", test: /src[\\/]generated[\\/]apiManifest\.ts/, priority: 15 },
                { name: "data-marrow-seed", test: /src[\\/]generated[\\/]marrowSeed\.ts/, priority: 15 },
              ],
            },
          },
        },
  },
}));