const VIDEO_PATH_RE = /^\/media\/.*\.(?:webm|mp4)$/i;
const IMMUTABLE_TRAILER_RE = /^\/media\/trailer\/trailer-[a-z0-9-]+\.[0-9a-f]{8}\.(?:webm|mp4)$/i;
const SINGLE_BYTE_RANGE_RE = /^(\d*)-(\d*)$/;
const VIDEO_CACHE_CONTROL = "public, max-age=2592000, stale-while-revalidate=2592000";
const IMMUTABLE_CACHE_CONTROL = "public, max-age=31536000, immutable";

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
