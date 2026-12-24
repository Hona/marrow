const VIDEO_PATH_RE = /^\/media\/.*\.(?:webm|mp4)$/i;
const IMMUTABLE_TRAILER_RE = /^\/media\/trailer\/trailer-[a-z0-9-]+\.[0-9a-f]{8}\.(?:webm|mp4)$/i;
const SINGLE_BYTE_RANGE_RE = /^(\d*)-(\d*)$/;
const VIDEO_CACHE_CONTROL = "public, max-age=2592000, stale-while-revalidate=2592000";
const IMMUTABLE_CACHE_CONTROL = "public, max-age=31536000, immutable";

const REGISTRY_PREFIX = "/registry/v1/";
const REGISTRY_PATH_RE =
  /^\/registry\/v1\/((?:index|runtime)\.json|(?:mods|packs|shaders)\/[a-z][a-z0-9-]{1,62}\.json)$/;
const REGISTRY_UPSTREAM_BASE = "https://raw.githubusercontent.com/MarrowMC/registry/feed/v1/";
const REGISTRY_MAX_BYTES = 8 * 1024 * 1024;
const REGISTRY_TIMEOUT_MS = 3000;
const REGISTRY_CACHE_CONTROL = "public, max-age=60, stale-while-revalidate=300";
const REGISTRY_CONTENT_TYPE = "application/json; charset=utf-8";
const UTF8_FATAL = new TextDecoder("utf-8", { fatal: true });

function stripWeakPrefix(tag) {
  return tag.startsWith("W/") ? tag.slice(2) : tag;
}

function ifNoneMatchMatches(header, etag) {
  if (!header) return false;
  const trimmed = header.trim();
  if (trimmed === "*") return true;
  const target = stripWeakPrefix(etag.trim());
  let i = 0;
  const n = trimmed.length;
  while (i < n) {
    while (i < n && (trimmed[i] === " " || trimmed[i] === "\t" || trimmed[i] === ",")) i++;
    if (i >= n) break;
    const start = i;
    if (trimmed.startsWith("W/", i)) i += 2;
    if (i >= n || trimmed[i] !== '"') {
      while (i < n && trimmed[i] !== ",") i++;
      continue;
    }
    i++;
    while (i < n && trimmed[i] !== '"') i++;
    if (i >= n) break;
    i++;
    const token = trimmed.slice(start, i);
    let j = i;
    while (j < n && (trimmed[j] === " " || trimmed[j] === "\t")) j++;
    if (j === n || trimmed[j] === ",") {
      if (stripWeakPrefix(token) === target) return true;
    } else {
      while (j < n && trimmed[j] !== ",") j++;
    }
    i = j;
  }
  return false;
}

async function computeStrongEtag(bytes) {
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
  let hex = "";
  for (let i = 0; i < 16; i++) {
    hex += digest[i].toString(16).padStart(2, "0");
  }
  return `"${hex}"`;
}

async function readBoundedBytes(response, maxBytes) {
  const rawLen = response.headers.get("content-length");
  if (rawLen !== null) {
    const trimmed = rawLen.trim();
    if (/^\d+$/.test(trimmed)) {
      const declared = Number(trimmed);
      if (!Number.isSafeInteger(declared) || declared > maxBytes) {
        if (response.body) await response.body.cancel().catch(() => {});
        return null;
      }
    }
  }
  if (!response.body) return null;
  const reader = response.body.getReader();
  const chunks = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value || value.byteLength === 0) continue;
      total += value.byteLength;
      if (total > maxBytes) {
        await reader.cancel().catch(() => {});
        return null;
      }
      chunks.push(value);
    }
  } catch {
    await reader.cancel().catch(() => {});
    return null;
  }
  if (total === 0) return null;
  if (chunks.length === 1) return chunks[0];
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return out;
}

function isValidRegistryJson(bytes, rel) {
  let text;
  try {
    text = UTF8_FATAL.decode(bytes);
  } catch {
    return false;
  }
  if (!text.trimStart().startsWith("{")) return false;
  let parsed;
  try {
    parsed = JSON.parse(text);
  } catch {
    return false;
  }
  if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) {
    return false;
  }
  if (parsed.schema !== 1) return false;
  if (rel === "index.json") {
    return (
      Array.isArray(parsed.mods) &&
      parsed.mods.length > 0 &&
      Array.isArray(parsed.packs) &&
      Array.isArray(parsed.shaders)
    );
  }
  return true;
}

function buildRegistryHeaders(etag, contentLength) {
  const headers = new Headers();
  headers.set("Cache-Control", REGISTRY_CACHE_CONTROL);
  headers.set("X-Content-Type-Options", "nosniff");
  headers.set("Access-Control-Allow-Origin", "*");
  headers.set("ETag", etag);
  headers.set("Vary", "Accept-Encoding");
  if (contentLength !== null) {
    headers.set("Content-Type", REGISTRY_CONTENT_TYPE);
    headers.set("Content-Length", String(contentLength));
  }
  return headers;
}

async function handleRegistryRequest(request, env, rel, isHead) {
  try {
    // Use redirect: "manual" because compatibility_date 2026-12-01 predates
    // Cloudflare's fetch_redirect_error default (2026-12-22). Any non-200 or
    // redirect response is rejected below without following it. Always fetch
    // with GET (no query string) so HEAD shares the edge-cached entry and ETag.
    const upstream = await fetch(`${REGISTRY_UPSTREAM_BASE}${rel}`, {
      method: "GET",
      headers: { Accept: "application/json" },
      redirect: "manual",
      signal: AbortSignal.timeout(REGISTRY_TIMEOUT_MS),
      cf: { cacheTtl: 60, cacheEverything: true },
    });
    if (upstream.status !== 200 || upstream.redirected || upstream.type === "opaqueredirect") {
      if (upstream.body) await upstream.body.cancel().catch(() => {});
      return env.ASSETS.fetch(request);
    }
    const bytes = await readBoundedBytes(upstream, REGISTRY_MAX_BYTES);
    if (!bytes || !isValidRegistryJson(bytes, rel)) {
      return env.ASSETS.fetch(request);
    }
    const etag = await computeStrongEtag(bytes);
    if (ifNoneMatchMatches(request.headers.get("if-none-match"), etag)) {
      return new Response(null, { status: 304, headers: buildRegistryHeaders(etag, null) });
    }
    return new Response(isHead ? null : bytes, {
      status: 200,
      headers: buildRegistryHeaders(etag, bytes.byteLength),
    });
  } catch {
    return env.ASSETS.fetch(request);
  }
}

function defaultVideoContentType(pathname) {
  return pathname.toLowerCase().endsWith(".mp4") ? "video/mp4" : "video/webm";
}

function parseByteRange(header, total) {
  const trimmed = header.trim();
  if (!/^bytes=/i.test(trimmed)) {
    return { kind: "malformed" };
  }
  const spec = trimmed.slice(6).trim();
  if (spec.length === 0 || spec.includes(",")) {
    return { kind: "malformed" };
  }
  const match = SINGLE_BYTE_RANGE_RE.exec(spec);
  if (!match) {
    return { kind: "malformed" };
  }
  const startStr = match[1];
  const endStr = match[2];
  if (startStr === "" && endStr === "") {
    return { kind: "malformed" };
  }
  if (total === 0) {
    return { kind: "unsatisfiable" };
  }
  if (startStr === "") {
    const suffix = Number(endStr);
    if (!Number.isSafeInteger(suffix) || suffix <= 0) {
      return { kind: "unsatisfiable" };
    }
    return { kind: "ok", start: Math.max(0, total - suffix), end: total - 1 };
  }
  const start = Number(startStr);
  if (!Number.isSafeInteger(start) || start >= total) {
    return { kind: "unsatisfiable" };
  }
  if (endStr === "") {
    return { kind: "ok", start, end: total - 1 };
  }
  const end = Number(endStr);
  if (!Number.isSafeInteger(end) || start > end) {
    return { kind: "unsatisfiable" };
  }
  return { kind: "ok", start, end: Math.min(end, total - 1) };
}

function ifRangeMatches(request, assetRes) {
  const ifRange = request.headers.get("if-range");
  if (!ifRange) return true;
  const candidate = ifRange.trim();
  if (candidate.startsWith("W/")) return false;
  if (candidate.startsWith('"')) {
    const etag = assetRes.headers.get("etag");
    return etag !== null && !etag.startsWith("W/") && etag.trim() === candidate;
  }
  const lastModified = assetRes.headers.get("last-modified");
  return lastModified !== null && lastModified.trim() === candidate;
}

function buildVideoHeaders(sourceHeaders, pathname) {
  const headers = new Headers(sourceHeaders);
  headers.set("Accept-Ranges", "bytes");
  headers.set("Cache-Control", IMMUTABLE_TRAILER_RE.test(pathname) ? IMMUTABLE_CACHE_CONTROL : VIDEO_CACHE_CONTROL);
  if (!headers.has("content-type")) {
    headers.set("Content-Type", defaultVideoContentType(pathname));
  }
  return headers;
}

export default {
  async fetch(request, env) {
    const method = request.method;
    if (method !== "GET" && method !== "HEAD") {
      return env.ASSETS.fetch(request);
    }

    const url = new URL(request.url);
    if (url.pathname.startsWith(REGISTRY_PREFIX)) {
      const regMatch = REGISTRY_PATH_RE.exec(url.pathname);
      if (!regMatch) {
        return env.ASSETS.fetch(request);
      }
      return handleRegistryRequest(request, env, regMatch[1], method === "HEAD");
    }
    if (!VIDEO_PATH_RE.test(url.pathname)) {
      return env.ASSETS.fetch(request);
    }

    const isHead = method === "HEAD";
    const rangeHeader = request.headers.get("range");

    if (!rangeHeader) {
      const assetRes = await env.ASSETS.fetch(request);
      if (assetRes.status !== 200) {
        return assetRes;
      }
      const headers = buildVideoHeaders(assetRes.headers, url.pathname);
      return new Response(isHead ? null : assetRes.body, {
        status: 200,
        statusText: assetRes.statusText,
        headers,
      });
    }

    const assetRes = await env.ASSETS.fetch(new Request(request.url, { method: "GET" }));
    if (assetRes.status !== 200) {
      if (isHead) {
        if (assetRes.body) {
          await assetRes.body.cancel().catch(() => {});
        }
        return new Response(null, {
          status: assetRes.status,
          statusText: assetRes.statusText,
          headers: assetRes.headers,
        });
      }
      return assetRes;
    }

    // Stream open-ended full-file Range (bytes=0-) directly without buffering when size is known.
    const rawLen = Number(assetRes.headers.get("content-length"));
    if (
      !assetRes.headers.has("content-encoding") &&
      Number.isSafeInteger(rawLen) &&
      rawLen > 0 &&
      /^bytes=0-$/i.test(rangeHeader.trim()) &&
      ifRangeMatches(request, assetRes)
    ) {
      const headers = buildVideoHeaders(assetRes.headers, url.pathname);
      headers.set("Content-Range", `bytes 0-${rawLen - 1}/${rawLen}`);
      headers.set("Content-Length", String(rawLen));
      if (isHead && assetRes.body) {
        await assetRes.body.cancel().catch(() => {});
      }
      return new Response(isHead ? null : assetRes.body, { status: 206, headers });
    }

    const body = new Uint8Array(await assetRes.arrayBuffer());
    const total = body.byteLength;
    const headers = buildVideoHeaders(assetRes.headers, url.pathname);
    headers.delete("content-encoding");

    if (!ifRangeMatches(request, assetRes)) {
      headers.set("Content-Length", String(total));
      return new Response(isHead ? null : body, { status: 200, headers });
    }

    const parsed = parseByteRange(rangeHeader, total);
    if (parsed.kind === "malformed") {
      headers.set("Content-Length", String(total));
      return new Response(isHead ? null : body, { status: 200, headers });
    }
    if (parsed.kind === "unsatisfiable") {
      const errHeaders = new Headers();
      errHeaders.set("Accept-Ranges", "bytes");
      errHeaders.set("Content-Range", `bytes */${total}`);
      const etag = assetRes.headers.get("etag");
      if (etag) errHeaders.set("ETag", etag);
      return new Response(null, { status: 416, headers: errHeaders });
    }

    const { start, end } = parsed;
    const length = end - start + 1;
    headers.set("Content-Range", `bytes ${start}-${end}/${total}`);
    headers.set("Content-Length", String(length));
    return new Response(isHead ? null : body.subarray(start, end + 1), {
      status: 206,
      headers,
    });
  },
};
