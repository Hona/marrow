import { afterEach, describe, expect, test } from "bun:test";
import { createHash } from "node:crypto";
import { join, resolve } from "node:path";
import { pathToFileURL } from "node:url";

interface WorkerEnv {
  ASSETS: {
    fetch: (input: RequestInfo | URL, init?: RequestInit) => Promise<Response>;
  };
}

interface WorkerModule {
  default: {
    fetch: (request: Request, env: WorkerEnv) => Promise<Response>;
  };
}

interface CapturedCall {
  url: string;
  init: (RequestInit & { cf?: Record<string, unknown> }) | undefined;
}

const WORKER_PATH = join(resolve(import.meta.dir, ".."), "worker.mjs");
const workerMod = (await import(pathToFileURL(WORKER_PATH).href)) as WorkerModule;
const UPSTREAM_BASE = "https://raw.githubusercontent.com/MarrowMC/registry/feed/v1/";
const ORIGINAL_FETCH = globalThis.fetch;

const LIVE_INDEX = JSON.stringify({
  schema: 1,
  mc: "26.4.1",
  mods: [{ id: "bloodstream", name: "Bloodstream", latest: "0.0.2" }],
  packs: [{ id: "marrow-starter", name: "Marrow Starter", latest: "0.0.5" }],
  shaders: [{ id: "amber-dusk", name: "Amber Dusk", kind: "look", latest: "0.0.1" }],
});

const FALLBACK_INDEX = JSON.stringify({
  schema: 1,
  mc: "26.4.1",
  mods: [{ id: "bloodstream", name: "Bloodstream", latest: "0.0.1" }],
  packs: [],
  shaders: [],
});

const LIVE_MOD = JSON.stringify({
  schema: 1,
  id: "bloodstream",
  name: "Bloodstream",
  versions: [],
});

const LIVE_RUNTIME = JSON.stringify({
  schema: 1,
  mc: "26.4.1",
  latest: { stable: "0.3.6" },
});

function expectedEtag(body: string): string {
  return `"${createHash("sha256").update(body, "utf8").digest("hex").slice(0, 32)}"`;
}

function makeEnv(assetCalls: string[]): WorkerEnv {
  const video = new Uint8Array(64);
  for (let i = 0; i < video.length; i++) video[i] = i;
  return {
    ASSETS: {
      async fetch(input: RequestInfo | URL, init?: RequestInit): Promise<Response> {
        const req = input instanceof Request ? input : new Request(input, init);
        const { pathname } = new URL(req.url);
        assetCalls.push(`${req.method} ${pathname}`);
        if (pathname === "/registry/v1/index.json") {
          return new Response(req.method === "HEAD" ? null : FALLBACK_INDEX, {
            status: 200,
            headers: {
              "Content-Type": "application/json",
              "X-Fallback": "dist",
              ETag: '"dist-index"',
            },
          });
        }
        if (pathname === "/media/clip.mp4") {
          return new Response(req.method === "HEAD" ? null : video.slice(), {
            status: 200,
            headers: {
              "Content-Type": "video/mp4",
              "Content-Length": String(video.byteLength),
              ETag: '"clip-v1"',
            },
          });
        }
        if (pathname === "/mods/") {
          return new Response("<html>mods</html>", {
            status: 200,
            headers: { "Content-Type": "text/html; charset=utf-8" },
          });
        }
        return new Response("Not Found", {
          status: 404,
          headers: { "Content-Type": "text/plain", "X-Fallback": "dist-404" },
        });
      },
    },
  };
}

function stubFetch(
  handler: (url: string, init: CapturedCall["init"]) => Promise<Response> | Response,
): CapturedCall[] {
  const calls: CapturedCall[] = [];
  const mocked = (async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = input instanceof Request ? input.url : String(input);
    const typedInit = init as CapturedCall["init"];
    calls.push({ url, init: typedInit });
    return await handler(url, typedInit);
  }) as unknown as typeof fetch;
  globalThis.fetch = mocked;
  return calls;
}

afterEach(() => {
  globalThis.fetch = ORIGINAL_FETCH;
});

describe("site/worker.mjs live /registry/v1/* proxy", () => {
  test("serves allowlisted JSON with strict headers, strong ETag, and stripped query string", async () => {
    const assetCalls: string[] = [];
    const calls = stubFetch((url) => {
      if (url === `${UPSTREAM_BASE}index.json`) {
        return new Response(LIVE_INDEX, { status: 200, headers: { "Content-Type": "text/plain; charset=utf-8" } });
      }
      if (url === `${UPSTREAM_BASE}runtime.json`) {
        return new Response(LIVE_RUNTIME, { status: 200 });
      }
      return new Response(LIVE_MOD, { status: 200 });
    });
    const env = makeEnv(assetCalls);

    const res = await workerMod.default.fetch(
      new Request("https://marrowmc.com/registry/v1/index.json?bust=123"),
      env,
    );
    expect(res.status).toBe(200);
    expect(res.headers.get("content-type")).toBe("application/json; charset=utf-8");
    expect(res.headers.get("cache-control")).toBe("public, max-age=60, stale-while-revalidate=300");
    expect(res.headers.get("x-content-type-options")).toBe("nosniff");
    expect(res.headers.get("access-control-allow-origin")).toBe("*");
    expect(res.headers.get("vary")).toBe("Accept-Encoding");
    expect(res.headers.get("etag")).toBe(expectedEtag(LIVE_INDEX));
    expect(res.headers.get("content-length")).toBe(String(Buffer.byteLength(LIVE_INDEX)));
    expect(await res.text()).toBe(LIVE_INDEX);

    expect(calls).toHaveLength(1);
    expect(calls[0].url).toBe(`${UPSTREAM_BASE}index.json`);
    expect(calls[0].init?.method).toBe("GET");
    expect(calls[0].init?.redirect).toBe("manual");
    expect(calls[0].init?.signal).toBeInstanceOf(AbortSignal);
    expect(calls[0].init?.cf).toEqual({ cacheTtl: 60, cacheEverything: true });

    for (const rel of [
      "runtime.json",
      "mods/bloodstream.json",
      "mods/ab.json",
      "packs/marrow-starter.json",
      "shaders/amber-dusk.json",
    ]) {
      const ok = await workerMod.default.fetch(new Request(`https://marrowmc.com/registry/v1/${rel}`), env);
      expect(ok.status).toBe(200);
      expect(ok.headers.get("content-type")).toBe("application/json; charset=utf-8");
    }
    expect(assetCalls).toEqual([]);
  });

  test("honors If-None-Match for strong, weak, comma-separated, and wildcard ETags", async () => {
    const assetCalls: string[] = [];
    stubFetch(() => new Response(LIVE_INDEX, { status: 200 }));
    const env = makeEnv(assetCalls);
    const etag = expectedEtag(LIVE_INDEX);

    for (const inm of [
      etag,
      `W/${etag}`,
      `"other", ${etag}`,
      `"a,b", W/${etag}, "z"`,
      `  W/${etag}  `,
      "*",
    ]) {
      const res = await workerMod.default.fetch(
        new Request("https://marrowmc.com/registry/v1/index.json", { headers: { "If-None-Match": inm } }),
        env,
      );
      expect(res.status).toBe(304);
      expect(res.headers.get("etag")).toBe(etag);
      expect(res.headers.get("cache-control")).toBe("public, max-age=60, stale-while-revalidate=300");
      expect(res.headers.get("x-content-type-options")).toBe("nosniff");
      expect(res.headers.get("access-control-allow-origin")).toBe("*");
      expect(res.headers.get("vary")).toBe("Accept-Encoding");
      expect(res.headers.get("content-length")).toBeNull();
      expect((await res.arrayBuffer()).byteLength).toBe(0);
    }

    for (const miss of ['"different"', `w/${etag}`, etag.slice(1, -1), `${etag}junk`, `"unterminated`]) {
      const res = await workerMod.default.fetch(
        new Request("https://marrowmc.com/registry/v1/index.json", { headers: { "If-None-Match": miss } }),
        env,
      );
      expect(res.status).toBe(200);
      expect(await res.text()).toBe(LIVE_INDEX);
    }
    expect(assetCalls).toEqual([]);
  });

  test("handles HEAD with matching ETag, Content-Length, empty body, and 304", async () => {
    const assetCalls: string[] = [];
    const calls = stubFetch(() => new Response(LIVE_INDEX, { status: 200 }));
    const env = makeEnv(assetCalls);
    const etag = expectedEtag(LIVE_INDEX);

    const head = await workerMod.default.fetch(
      new Request("https://marrowmc.com/registry/v1/index.json", { method: "HEAD" }),
      env,
    );
    expect(head.status).toBe(200);
    expect(head.headers.get("etag")).toBe(etag);
    expect(head.headers.get("content-type")).toBe("application/json; charset=utf-8");
    expect(head.headers.get("content-length")).toBe(String(Buffer.byteLength(LIVE_INDEX)));
    expect((await head.arrayBuffer()).byteLength).toBe(0);
    expect(calls[0].init?.method).toBe("GET");

    const head304 = await workerMod.default.fetch(
      new Request("https://marrowmc.com/registry/v1/index.json", {
        method: "HEAD",
        headers: { "If-None-Match": `W/${etag}` },
      }),
      env,
    );
    expect(head304.status).toBe(304);
    expect((await head304.arrayBuffer()).byteLength).toBe(0);
    expect(assetCalls).toEqual([]);
  });

  test("rejects non-allowlisted and traversal paths without calling upstream", async () => {
    const assetCalls: string[] = [];
    const calls = stubFetch(() => {
      throw new Error("upstream fetch must not be called");
    });
    const env = makeEnv(assetCalls);

    const rejected = [
      "/registry/v1/",
      "/registry/v1/meta.json",
      "/registry/v1/index.html",
      "/registry/v1/index.json.js",
      "/registry/v1/index.json/",
      "/registry/v1/mods/",
      "/registry/v1/mods/a.json",
      `/registry/v1/mods/${"a".repeat(64)}.json`,
      "/registry/v1/mods/1bad.json",
      "/registry/v1/mods/BadCase.json",
      "/registry/v1/mods/has_underscore.json",
      "/registry/v1/mods/foo/bar.json",
      "/registry/v1/mods//foo.json",
      "/registry/v1/mods/%2e%2e/meta.json",
      "/registry/v1/mods/%2e%2e/%2e%2e/etc/passwd",
      "/registry/v1/mods/%2e%2e%2findex.json",
      "/registry/v1/mods/foo.json%00",
      "/registry/v1/../../etc/passwd",
      "/registry/v1/looks/amber-dusk.json",
      "/registry/v1/shaders/amber-dusk.html",
      "/registry/v2/index.json",
    ];
    for (const path of rejected) {
      const res = await workerMod.default.fetch(new Request(`https://marrowmc.com${path}`), env);
      expect(res.status).toBe(404);
      expect(res.headers.get("x-fallback")).toBe("dist-404");
    }

    const post = await workerMod.default.fetch(
      new Request("https://marrowmc.com/registry/v1/index.json", { method: "POST" }),
      env,
    );
    expect(post.headers.get("x-fallback")).toBe("dist");
    expect(calls).toHaveLength(0);
  });

  test("falls back to env.ASSETS on upstream error, timeout, redirect, 404, 500, and bad JSON", async () => {
    const cases: Array<() => Promise<Response> | Response> = [
      () => {
        throw new DOMException("The operation timed out.", "TimeoutError");
      },
      () => {
        throw new TypeError("network failure");
      },
      () => new Response(null, { status: 302, headers: { Location: "https://example.com/evil.json" } }),
      () => new Response("not found", { status: 404 }),
      () => new Response("server error", { status: 500 }),
      () => new Response("bad gateway", { status: 502 }),
      () => new Response("", { status: 200 }),
      () => new Response("<html>not json</html>", { status: 200 }),
      () => new Response("{truncated", { status: 200 }),
      () => new Response("[1,2,3]", { status: 200 }),
      () => new Response('{"schema":2,"mods":[{"id":"x"}],"packs":[],"shaders":[]}', { status: 200 }),
      () => new Response('{"schema":1,"mods":[],"packs":[],"shaders":[]}', { status: 200 }),
      () => new Response('{"message":"Not Found"}', { status: 200 }),
      () => new Response(new Uint8Array([0x7b, 0xff, 0x7d]), { status: 200 }),
    ];

    for (const makeRes of cases) {
      const assetCalls: string[] = [];
      stubFetch(() => makeRes());
      const res = await workerMod.default.fetch(
        new Request("https://marrowmc.com/registry/v1/index.json"),
        makeEnv(assetCalls),
      );
      expect(res.status).toBe(200);
      expect(res.headers.get("x-fallback")).toBe("dist");
      expect(await res.text()).toBe(FALLBACK_INDEX);
      expect(assetCalls).toEqual(["GET /registry/v1/index.json"]);
    }

    // Missing mod returns 404 from env.ASSETS when upstream also returns 404.
    const missingCalls: string[] = [];
    stubFetch(() => new Response("404: Not Found", { status: 404 }));
    const missing = await workerMod.default.fetch(
      new Request("https://marrowmc.com/registry/v1/mods/does-not-exist.json"),
      makeEnv(missingCalls),
    );
    expect(missing.status).toBe(404);
    expect(missing.headers.get("x-fallback")).toBe("dist-404");
  });

  test("falls back to env.ASSETS on oversized Content-Length and oversized chunked stream", async () => {
    const overLimit = 8 * 1024 * 1024 + 1;

    // Declared Content-Length above 8 MiB.
    const calls1: string[] = [];
    stubFetch(
      () =>
        new Response(LIVE_INDEX, {
          status: 200,
          headers: { "Content-Length": String(overLimit) },
        }),
    );
    const r1 = await workerMod.default.fetch(
      new Request("https://marrowmc.com/registry/v1/index.json"),
      makeEnv(calls1),
    );
    expect(r1.headers.get("x-fallback")).toBe("dist");

    // Streamed body exceeding 8 MiB without a Content-Length header.
    let cancelled = false;
    const chunk = new Uint8Array(1024 * 1024).fill(0x20);
    let sent = 0;
    const stream = new ReadableStream<Uint8Array>({
      pull(controller) {
        if (sent >= 20) {
          controller.close();
          return;
        }
        sent++;
        controller.enqueue(chunk);
      },
      cancel() {
        cancelled = true;
      },
    });
    const calls2: string[] = [];
    stubFetch(() => new Response(stream, { status: 200 }));
    const r2 = await workerMod.default.fetch(
      new Request("https://marrowmc.com/registry/v1/index.json"),
      makeEnv(calls2),
    );
    expect(r2.headers.get("x-fallback")).toBe("dist");
    expect(cancelled).toBe(true);
    expect(sent).toBeLessThan(20);
  });

  test("leaves non-registry routes and video byte-range requests untouched", async () => {
    const assetCalls: string[] = [];
    const calls = stubFetch(() => {
      throw new Error("upstream fetch must not be called");
    });
    const env = makeEnv(assetCalls);

    const page = await workerMod.default.fetch(new Request("https://marrowmc.com/mods/"), env);
    expect(page.status).toBe(200);
    expect(await page.text()).toBe("<html>mods</html>");

    const range = await workerMod.default.fetch(
      new Request("https://marrowmc.com/media/clip.mp4", { headers: { Range: "bytes=2-5" } }),
      env,
    );
    expect(range.status).toBe(206);
    expect(range.headers.get("content-range")).toBe("bytes 2-5/64");
    expect([...new Uint8Array(await range.arrayBuffer())]).toEqual([2, 3, 4, 5]);
    expect(calls).toHaveLength(0);
  });
});
