#!/usr/bin/env bun
/**
 * Cloudflare Workers Assets deployment CLI for marrowmc.com.
 *
 * Modes:
 *   --build-manifest [--dist <dir>] [--out <json>]
 *   --dry-run [--dist <dir>] [--json]
 *   --deploy [--dist <dir>] [--json]
 *   --upload-session <session-json> [--dist <dir>] [--out <jwt-file>]
 *   --self-test
 *
 * Streams and headers:
 *   JSON modes write pure JSON to stdout and [deploy] progress logs to stderr.
 *   Root /_headers is omitted from the asset manifest and normalized from CRLF/CR to LF.
 *
 * Environment variables (for --deploy, and optional account override for --upload-session):
 *   CLOUDFLARE_API_TOKEN    Required for --deploy. Never hardcode or commit.
 *   CLOUDFLARE_ACCOUNT_ID   Required for --deploy (and for --upload-session if session JSON omits accountId).
 *   CLOUDFLARE_WORKER_NAME  Defaults to marrowmc.
 */
import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import {
  lstat,
  mkdir,
  mkdtemp,
  readdir,
  readFile,
  realpath,
  rm,
  symlink,
  truncate,
  writeFile,
} from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join, relative, resolve, sep } from "node:path";
import { pathToFileURL } from "node:url";

const SITE_DIR = resolve(import.meta.dir, "..");
const DEFAULT_DIST_DIR = join(SITE_DIR, "dist");

const DEFAULT_WORKER_NAME = "marrowmc";
const COMPATIBILITY_DATE = "2026-12-01";
const NOT_FOUND_HANDLING = "404-page";
const WORKER_MAIN_MODULE = "worker.mjs";
const DEFAULT_WORKER_PATH = join(SITE_DIR, WORKER_MAIN_MODULE);
const WORKER_ASSETS_BINDING = "ASSETS";
const WORKER_RUN_FIRST_PATTERNS = ["/media/*.webm", "/media/*.mp4", "/media/trailer/*.webm", "/media/trailer/*.mp4", "/registry/v1/*"] as const;
const CF_API_BASE = "https://api.cloudflare.com/client/v4";

const BYTES_PER_MIB = 1024 * 1024;
const MAX_ASSET_BYTES = 25 * BYTES_PER_MIB; // 26,214,400 bytes; files must be strictly smaller.

const REQUIRED_DIST_FILES = [
  "/index.html",
  "/404.html",
  "/llms.txt",
  "/sitemap.xml",
] as const;

const MIME_BY_EXT: Record<string, string> = {
  html: "text/html",
  js: "application/javascript",
  css: "text/css",
  json: "application/json",
  svg: "image/svg+xml",
  png: "image/png",
  webp: "image/webp",
  webm: "video/webm",
  mp4: "video/mp4",
  woff2: "font/woff2",
  otf: "font/otf",
  txt: "text/plain",
  md: "text/markdown; charset=utf-8",
  xml: "application/xml",
  ico: "image/x-icon",
  ps1: "text/plain",
  sh: "text/plain",
};

const REQUIRED_MIME_EXTENSIONS = [
  ".html",
  ".js",
  ".css",
  ".json",
  ".svg",
  ".png",
  ".webp",
  ".webm",
  ".mp4",
  ".woff2",
  ".otf",
  ".txt",
  ".xml",
  ".ico",
  ".ps1",
  ".sh",
] as const;

const DEFAULT_MIME = "application/octet-stream";
const FORBIDDEN_EXTENSIONS = [".zip", ".mvid"] as const;
const HEADERS_ASSET_PATH = "/_headers";

interface ManifestEntry {
  hash: string;
  size: number;
}

type AssetManifest = Record<string, ManifestEntry>;

interface ScannedFile {
  rel: string;
  absPath: string;
  ext: string;
  mime: string;
  hash: string;
  size: number;
}

interface ScanResult {
  distDir: string;
  files: ScannedFile[];
  manifest: AssetManifest;
  byHash: Map<string, ScannedFile>;
  totalBytes: number;
  headers: string | null;
}

interface AssetConfig {
  not_found_handling: string;
  run_worker_first?: string[];
  _headers?: string;
}

interface WorkerBinding {
  type: "assets";
  name: string;
}

interface WorkerMetadata {
  main_module?: string;
  compatibility_date: string;
  bindings?: WorkerBinding[];
  assets: {
    jwt: string;
    config: AssetConfig;
  };
}

type FetchLike = (url: string, init: RequestInit) => Promise<Response>;

interface MimeCoverageEntry {
  mime: string;
  count: number;
}

interface UploadSessionPayload {
  accountId: string;
  jwt: string;
  buckets: string[][];
  manifest?: Record<string, { hash?: string; size?: number }>;
}

interface CloudflareEnvelope<T> {
  success?: boolean;
  result?: T;
  errors?: Array<{ code?: number; message?: string }>;
}

interface CreateSessionResult {
  jwt?: string;
  buckets?: unknown;
}

interface UploadBucketResult {
  jwt?: string | null;
}

interface UpdateWorkerResult {
  id?: string;
  etag?: string;
  deployment_id?: string;
}

interface UploadStats {
  completionJwt: string;
  bucketsUploaded: number;
  filesUploaded: number;
  bytesUploaded: number;
}

type Mode =
  | "build-manifest"
  | "dry-run"
  | "deploy"
  | "upload-session"
  | "self-test"
  | "help";

interface CliArgs {
  mode: Mode;
  distDir: string;
  outPath?: string;
  sessionPath?: string;
  json: boolean;
}

class CliError extends Error {
  readonly exitCode: number;

  constructor(message: string, exitCode = 1) {
    super(message);
    this.name = "CliError";
    this.exitCode = exitCode;
  }
}

function usageText(): string {
  return [
    "Usage: bun site/scripts/deploy.ts <mode> [options]",
    "",
    "Modes:",
    "  --build-manifest                Scan dist, validate assets, print JSON manifest summary.",
    "  --dry-run                       Validate dist without making any network calls.",
    "  --deploy                        Create upload session, upload buckets, and update Worker.",
    "  --upload-session <session.json> Upload asset buckets for an existing upload session JWT.",
    "  --self-test                     Run local validation self-tests using a temp directory.",
    "  -h, --help                      Show this help message.",
    "",
    "Options:",
    "  --dist <dir>                    Asset directory (default: site/dist).",
    "  --out <file>                    Write manifest JSON (--build-manifest) or completion JWT (--upload-session).",
    "  --json                          Print JSON output for --dry-run or --deploy.",
    "",
    "Environment:",
    "  CLOUDFLARE_API_TOKEN            Required for --deploy (exits 2 if unset).",
    "  CLOUDFLARE_ACCOUNT_ID           Required for --deploy (exits 2 if unset; fallback for --upload-session).",
    `  CLOUDFLARE_WORKER_NAME          Default: ${DEFAULT_WORKER_NAME}`,
    "",
    "Notes:",
    "  JSON modes (--build-manifest, --upload-session, --dry-run --json, --deploy --json)",
    "  write pure JSON to stdout and [deploy] progress logs to stderr. Pass --out when",
    "  running in a shell that merges stdout and stderr.",
    "  Root /_headers is normalized from CRLF/CR to LF for assets.config._headers.",
  ].join("\n");
}

function formatMiB(bytes: number): string {
  return (bytes / BYTES_PER_MIB).toFixed(2);
}

function roundMiB(bytes: number): number {
  return Number((bytes / BYTES_PER_MIB).toFixed(4));
}

function logProgress(message: string): void {
  process.stderr.write(`${message}\n`);
}

function writeJsonStdout(value: unknown): void {
  process.stdout.write(`${JSON.stringify(value, null, 2)}\n`);
}

function normalizeHeaders(raw: string): string {
  return raw.replace(/\r\n?/g, "\n");
}

function buildAssetConfig(headers: string | null, hasWorker = false): AssetConfig {
  const config: AssetConfig = {
    not_found_handling: NOT_FOUND_HANDLING,
  };
  if (hasWorker) {
    config.run_worker_first = [...WORKER_RUN_FIRST_PATTERNS];
  }
  if (headers !== null) {
    config._headers = normalizeHeaders(headers);
  }
  return config;
}

function buildWorkerMetadata(
  completionJwt: string,
  headers: string | null,
  hasWorker = false,
): WorkerMetadata {
  const metadata: WorkerMetadata = {
    compatibility_date: COMPATIBILITY_DATE,
    assets: {
      jwt: completionJwt,
      config: buildAssetConfig(headers, hasWorker),
    },
  };
  if (hasWorker) {
    metadata.main_module = WORKER_MAIN_MODULE;
    metadata.bindings = [{ type: "assets", name: WORKER_ASSETS_BINDING }];
  }
  return metadata;
}

async function readWorkerScript(workerPath = DEFAULT_WORKER_PATH): Promise<string | null> {
  let st: Awaited<ReturnType<typeof lstat>>;
  try {
    st = await lstat(workerPath);
  } catch (err) {
    const code = (err as NodeJS.ErrnoException | undefined)?.code;
    if (code === "ENOENT") return null;
    throw new CliError(`Failed to inspect Worker module ${workerPath}: ${String(err)}`);
  }
  if (st.isSymbolicLink() || !st.isFile()) {
    throw new CliError(`Worker module must be a regular file: ${workerPath}`);
  }
  const buf = await readFile(workerPath);
  if (buf.length === 0) {
    throw new CliError(`Worker module is empty: ${workerPath}`);
  }
  if (buf.includes(0)) {
    throw new CliError(`Binary NUL byte rejected in Worker module: ${workerPath}`);
  }
  return buf.toString("utf8");
}

function buildWorkerUploadForm(metadata: WorkerMetadata, workerSource: string | null): FormData {
  const form = new FormData();
  form.append(
    "metadata",
    new File([JSON.stringify(metadata)], "metadata.json", { type: "application/json" }),
  );
  if (workerSource !== null) {
    form.append(
      WORKER_MAIN_MODULE,
      new File([workerSource], WORKER_MAIN_MODULE, { type: "application/javascript+module" }),
      WORKER_MAIN_MODULE,
    );
  }
  return form;
}

function extractExtension(basename: string): string {
  const dot = basename.lastIndexOf(".");
  return dot > 0 ? basename.slice(dot + 1) : "";
}

function mimeForExtension(ext: string): string {
  const key = ext.toLowerCase();
  return MIME_BY_EXT[key] ?? DEFAULT_MIME;
}

function hashAsset(bytes: Uint8Array, ext: string): string {
  const base64 = Buffer.from(bytes.buffer, bytes.byteOffset, bytes.byteLength).toString("base64");
  const hasher = new Bun.CryptoHasher("sha256");
  hasher.update(base64);
  hasher.update(ext);
  return hasher.digest("hex").slice(0, 32);
}

function isPathInsideRoot(candidate: string, root: string): boolean {
  const normalize = (value: string): string =>
    process.platform === "win32" ? value.toLowerCase() : value;
  const normRoot = normalize(root);
  const normPrefix = normRoot.endsWith(sep) ? normRoot : normRoot + sep;
  const normCandidate = normalize(candidate);
  return normCandidate.startsWith(normPrefix);
}

function validateRelativeSegments(entryName: string, relPosix: string): string | null {
  if (
    entryName.length === 0 ||
    entryName === "." ||
    entryName === ".." ||
    entryName.includes("/") ||
    entryName.includes("\\") ||
    entryName.includes("\0")
  ) {
    return `Unsafe path segment rejected: ${relPosix}`;
  }
  const segments = relPosix.split("/");
  for (const segment of segments) {
    if (segment === "" || segment === "." || segment === "..") {
      return `Invalid relative path rejected: ${relPosix}`;
    }
  }
  const lower = entryName.toLowerCase();
  if (lower === ".env" || lower.startsWith(".env.")) {
    return `Forbidden env file rejected: /${relPosix}`;
  }
  for (const forbiddenExt of FORBIDDEN_EXTENSIONS) {
    if (lower.endsWith(forbiddenExt)) {
      return `Forbidden ${forbiddenExt} file rejected: /${relPosix}`;
    }
  }
  return null;
}

async function scanDist(distDir: string): Promise<ScanResult> {
  const resolvedDist = resolve(distDir);
  let realDist: string;
  try {
    const rootStat = await lstat(resolvedDist);
    if (!rootStat.isDirectory() && !rootStat.isSymbolicLink()) {
      throw new CliError(`Dist path is not a directory: ${resolvedDist}`);
    }
    realDist = await realpath(resolvedDist);
  } catch (err) {
    if (err instanceof CliError) throw err;
    throw new CliError(`Dist directory not found or unreadable: ${resolvedDist}`);
  }

  const violations: string[] = [];
  const files: ScannedFile[] = [];
  let headers: string | null = null;

  async function walk(currentDir: string): Promise<void> {
    const entries = await readdir(currentDir, { withFileTypes: true });
    entries.sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0));

    for (const entry of entries) {
      const fullPath = join(currentDir, entry.name);
      const relOs = relative(realDist, fullPath);
      const relPosix = relOs.split(sep).join("/");

      if (relPosix.startsWith("..") || relPosix === "") {
        violations.push(`Path escapes dist root: ${entry.name}`);
        continue;
      }

      const nameViolation = validateRelativeSegments(entry.name, relPosix);
      if (nameViolation) {
        violations.push(nameViolation);
        continue;
      }

      if (entry.isSymbolicLink()) {
        violations.push(`Symlink rejected: /${relPosix}`);
        continue;
      }

      const st = await lstat(fullPath);
      if (st.isSymbolicLink()) {
        violations.push(`Symlink rejected: /${relPosix}`);
        continue;
      }

      let realEntry: string;
      try {
        realEntry = await realpath(fullPath);
      } catch {
        violations.push(`Unresolvable entry rejected: /${relPosix}`);
        continue;
      }

      if (!isPathInsideRoot(realEntry, realDist)) {
        violations.push(`Path escapes dist root: /${relPosix}`);
        continue;
      }

      if (st.isDirectory()) {
        await walk(realEntry);
        continue;
      }

      if (!st.isFile()) {
        violations.push(`Special non-file entry rejected: /${relPosix}`);
        continue;
      }

      const posixPath = `/${relPosix}`;
      if (st.size >= MAX_ASSET_BYTES) {
        violations.push(
          `File exceeds Cloudflare < 25 MiB limit (${st.size} B >= ${MAX_ASSET_BYTES} B): ${posixPath}`,
        );
        continue;
      }

      const buf = await readFile(realEntry);
      if (buf.length >= MAX_ASSET_BYTES) {
        violations.push(
          `File exceeds Cloudflare < 25 MiB limit (${buf.length} B >= ${MAX_ASSET_BYTES} B): ${posixPath}`,
        );
        continue;
      }

      // Cloudflare Workers static assets reads _headers from metadata.assets.config._headers
      // rather than serving /_headers as a public asset.
      if (posixPath === HEADERS_ASSET_PATH) {
        if (buf.includes(0)) {
          violations.push(`Binary NUL byte rejected in ${HEADERS_ASSET_PATH}`);
          continue;
        }
        headers = normalizeHeaders(buf.toString("utf8"));
        continue;
      }

      const ext = extractExtension(entry.name);
      const mime = mimeForExtension(ext);
      const hash = hashAsset(buf, ext);

      files.push({
        rel: posixPath,
        absPath: realEntry,
        ext,
        mime,
        hash,
        size: buf.length,
      });
    }
  }

  await walk(realDist);

  if (violations.length > 0) {
    throw new CliError(
      `Dist validation failed with ${violations.length} error(s):\n${violations.map((v) => `  - ${v}`).join("\n")}`,
    );
  }

  files.sort((a, b) => (a.rel < b.rel ? -1 : a.rel > b.rel ? 1 : 0));

  if (files.length === 0) {
    throw new CliError(`Dist directory contains no files: ${realDist}`);
  }

  const manifest: AssetManifest = {};
  const byHash = new Map<string, ScannedFile>();
  let totalBytes = 0;

  for (const file of files) {
    manifest[file.rel] = { hash: file.hash, size: file.size };
    if (!byHash.has(file.hash)) {
      byHash.set(file.hash, file);
    }
    totalBytes += file.size;
  }

  return { distDir: realDist, files, manifest, byHash, totalBytes, headers };
}

function assertRequiredFiles(scan: ScanResult): void {
  const missing = REQUIRED_DIST_FILES.filter((reqPath) => !(reqPath in scan.manifest));
  if (missing.length > 0) {
    throw new CliError(
      `Missing required file(s) in ${scan.distDir}:\n${missing.map((p) => `  - ${p}`).join("\n")}`,
    );
  }
}

function buildMimeCoverage(files: ScannedFile[]): {
  mimeCoverage: Record<string, MimeCoverageEntry>;
  unknownExtensions: string[];
} {
  const extCounts = new Map<string, number>();
  const unknownSet = new Set<string>();

  for (const file of files) {
    const dotExt = file.ext ? `.${file.ext.toLowerCase()}` : "(none)";
    extCounts.set(dotExt, (extCounts.get(dotExt) ?? 0) + 1);
    if (file.mime === DEFAULT_MIME) {
      unknownSet.add(dotExt);
    }
  }

  const mimeCoverage: Record<string, MimeCoverageEntry> = {};
  for (const dotExt of REQUIRED_MIME_EXTENSIONS) {
    const ext = dotExt.slice(1);
    mimeCoverage[dotExt] = {
      mime: MIME_BY_EXT[ext],
      count: extCounts.get(dotExt) ?? 0,
    };
  }

  return {
    mimeCoverage,
    unknownExtensions: [...unknownSet].sort(),
  };
}

function largestFiles(files: ScannedFile[], count = 5): ScannedFile[] {
  return [...files]
    .sort((a, b) => b.size - a.size || (a.rel < b.rel ? -1 : a.rel > b.rel ? 1 : 0))
    .slice(0, count);
}

function parseArgs(argv: string[]): CliArgs {
  let mode: Mode | undefined;
  let distDir = DEFAULT_DIST_DIR;
  let outPath: string | undefined;
  let sessionPath: string | undefined;
  let json = false;

  const setMode = (next: Mode): void => {
    if (mode && mode !== next) {
      throw new CliError(`Conflicting modes: --${mode} and --${next}.\n\n${usageText()}`, 2);
    }
    mode = next;
  };

  const readValue = (index: number, flag: string, inline?: string): [string, number] => {
    if (inline !== undefined) {
      if (inline.length === 0) {
        throw new CliError(`Missing value for ${flag}.`, 2);
      }
      return [inline, index];
    }
    const next = argv[index + 1];
    if (!next || next.startsWith("--")) {
      throw new CliError(`Missing value for ${flag}.`, 2);
    }
    return [next, index + 1];
  };

  for (let i = 0; i < argv.length; i++) {
    const raw = argv[i];
    const eq = raw.indexOf("=");
    const flag = eq >= 0 ? raw.slice(0, eq) : raw;
    const inline = eq >= 0 ? raw.slice(eq + 1) : undefined;

    switch (flag) {
      case "-h":
      case "--help":
        setMode("help");
        break;
      case "--build-manifest":
        setMode("build-manifest");
        break;
      case "--dry-run":
        setMode("dry-run");
        break;
      case "--deploy":
        setMode("deploy");
        break;
      case "--self-test":
        setMode("self-test");
        break;
      case "--upload-session": {
        setMode("upload-session");
        const [val, nextIdx] = readValue(i, flag, inline);
        sessionPath = resolve(val);
        i = nextIdx;
        break;
      }
      case "--dist": {
        const [val, nextIdx] = readValue(i, flag, inline);
        distDir = resolve(val);
        i = nextIdx;
        break;
      }
      case "--out": {
        const [val, nextIdx] = readValue(i, flag, inline);
        outPath = resolve(val);
        i = nextIdx;
        break;
      }
      case "--json":
        json = true;
        break;
      default:
        throw new CliError(`Unknown argument: ${raw}\n\n${usageText()}`, 2);
    }
  }

  if (!mode) {
    throw new CliError(`No mode specified.\n\n${usageText()}`, 2);
  }

  if (mode === "upload-session" && !sessionPath) {
    throw new CliError("Missing session JSON path for --upload-session.", 2);
  }

  return { mode, distDir, outPath, sessionPath, json };
}

function parseBuckets(raw: unknown): string[][] {
  if (!Array.isArray(raw)) {
    throw new CliError("Invalid upload session: expected 'buckets' to be an array.");
  }
  return raw.map((bucket, bucketIdx) => {
    if (!Array.isArray(bucket)) {
      throw new CliError(`Invalid upload session: bucket ${bucketIdx} is not an array.`);
    }
    return bucket.map((hash, itemIdx) => {
      if (typeof hash !== "string" || hash.length === 0) {
        throw new CliError(
          `Invalid upload session: bucket ${bucketIdx} item ${itemIdx} must be a non-empty hash string.`,
        );
      }
      return hash;
    });
  });
}

function parseSessionPayload(raw: unknown, fallbackAccountId: string): UploadSessionPayload {
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) {
    throw new CliError("Invalid upload session JSON: expected an object.");
  }
  const obj = raw as Record<string, unknown>;
  const inner =
    typeof obj.jwt !== "string" &&
    obj.result &&
    typeof obj.result === "object" &&
    !Array.isArray(obj.result)
      ? (obj.result as Record<string, unknown>)
      : obj;

  if (typeof inner.jwt !== "string" || inner.jwt.trim().length === 0) {
    throw new CliError("Invalid upload session JSON: missing 'jwt' string.");
  }
  if (!("buckets" in inner)) {
    throw new CliError("Invalid upload session JSON: missing 'buckets' array.");
  }

  const accountCandidate =
    typeof obj.accountId === "string"
      ? obj.accountId
      : typeof obj.account_id === "string"
        ? obj.account_id
        : typeof inner.accountId === "string"
          ? inner.accountId
          : typeof inner.account_id === "string"
            ? inner.account_id
            : fallbackAccountId;

  const accountId = accountCandidate.trim() || fallbackAccountId;
  const manifest =
    obj.manifest && typeof obj.manifest === "object" && !Array.isArray(obj.manifest)
      ? (obj.manifest as Record<string, { hash?: string; size?: number }>)
      : undefined;

  return {
    accountId,
    jwt: inner.jwt.trim(),
    buckets: parseBuckets(inner.buckets),
    manifest,
  };
}

async function parseCloudflareJson<T>(
  res: Response,
  stepLabel: string,
): Promise<CloudflareEnvelope<T>> {
  const text = await res.text();
  let parsed: CloudflareEnvelope<T>;
  try {
    parsed = JSON.parse(text) as CloudflareEnvelope<T>;
  } catch {
    const snippet = text.slice(0, 300).replace(/\s+/g, " ").trim();
    throw new CliError(
      `${stepLabel} failed with HTTP ${res.status} (non-JSON response): ${snippet}`,
    );
  }
  if (!res.ok || parsed.success === false) {
    const detail = parsed.errors?.length
      ? parsed.errors.map((e) => `${e.code ?? "?"}: ${e.message ?? "unknown"}`).join("; ")
      : text.slice(0, 400);
    throw new CliError(`${stepLabel} failed with HTTP ${res.status}: ${detail}`);
  }
  return parsed;
}

async function uploadBuckets(
  accountId: string,
  sessionJwt: string,
  buckets: string[][],
  scan: ScanResult,
  hintManifest?: Record<string, { hash?: string; size?: number }>,
  fetchImpl: FetchLike = fetch,
): Promise<UploadStats> {
  if (buckets.length === 0) {
    return {
      completionJwt: sessionJwt,
      bucketsUploaded: 0,
      filesUploaded: 0,
      bytesUploaded: 0,
    };
  }

  const hintPathByHash = new Map<string, string>();
  if (hintManifest) {
    for (const [rel, info] of Object.entries(hintManifest)) {
      if (info && typeof info.hash === "string") {
        hintPathByHash.set(info.hash, rel);
      }
    }
  }

  let completionJwt: string | undefined;
  let filesUploaded = 0;
  let bytesUploaded = 0;
  const uploadUrl = `${CF_API_BASE}/accounts/${encodeURIComponent(accountId)}/workers/assets/upload?base64=true`;

  for (let i = 0; i < buckets.length; i++) {
    const bucket = buckets[i];
    const form = new FormData();
    let bucketBytes = 0;

    for (const hash of bucket) {
      const file = scan.byHash.get(hash);
      if (!file) {
        const hint = hintPathByHash.get(hash);
        const suffix = hint ? ` (session manifest path: ${hint})` : "";
        throw new CliError(
          `Bucket ${i + 1}/${buckets.length} requested hash ${hash}${suffix}, which was not found in ${scan.distDir}.`,
        );
      }
      const buf = await readFile(file.absPath);
      const base64 = buf.toString("base64");
      bucketBytes += buf.length;
      form.append(hash, new File([base64], hash, { type: file.mime }), hash);
    }

    const res = await fetchImpl(uploadUrl, {
      method: "POST",
      headers: { Authorization: `Bearer ${sessionJwt}` },
      body: form,
    });

    const envelope = await parseCloudflareJson<UploadBucketResult>(
      res,
      `Upload bucket ${i + 1}/${buckets.length}`,
    );

    if (typeof envelope.result?.jwt === "string" && envelope.result.jwt.length > 0) {
      completionJwt = envelope.result.jwt;
    }

    filesUploaded += bucket.length;
    bytesUploaded += bucketBytes;
    logProgress(
      `[deploy] Bucket ${i + 1}/${buckets.length} OK (${bucket.length} files, ${formatMiB(bucketBytes)} MiB)`,
    );
  }

  if (!completionJwt) {
    throw new CliError(
      `Uploaded all ${buckets.length} bucket(s), but Cloudflare did not return a completion JWT.`,
    );
  }

  return {
    completionJwt,
    bucketsUploaded: buckets.length,
    filesUploaded,
    bytesUploaded,
  };
}

async function runBuildManifest(args: CliArgs): Promise<void> {
  const scan = await scanDist(args.distDir);
  const { mimeCoverage, unknownExtensions } = buildMimeCoverage(scan.files);

  if (args.outPath) {
    await mkdir(dirname(args.outPath), { recursive: true });
    await writeFile(args.outPath, `${JSON.stringify(scan.manifest, null, 2)}\n`, "utf8");
  }

  const summary: Record<string, unknown> = {
    dist: scan.distDir,
    out: args.outPath ?? null,
    fileCount: scan.files.length,
    totalBytes: scan.totalBytes,
    totalMiB: roundMiB(scan.totalBytes),
    maxAssetBytes: MAX_ASSET_BYTES,
    mimeCoverage,
    unknownExtensions,
    hasHeaders: scan.headers !== null,
    headers: scan.headers,
  };

  if (!args.outPath) {
    summary.manifest = scan.manifest;
  }

  writeJsonStdout(summary);
}

async function runDryRun(args: CliArgs): Promise<void> {
  const scan = await scanDist(args.distDir);
  assertRequiredFiles(scan);
  const workerSource = await readWorkerScript();
  const hasWorker = workerSource !== null;
  const top = largestFiles(scan.files, 5);
  const { mimeCoverage, unknownExtensions } = buildMimeCoverage(scan.files);

  if (args.json) {
    writeJsonStdout({
      ok: true,
      dist: scan.distDir,
      requiredFiles: [...REQUIRED_DIST_FILES],
      fileCount: scan.files.length,
      totalBytes: scan.totalBytes,
      totalMiB: roundMiB(scan.totalBytes),
      maxAssetBytes: MAX_ASSET_BYTES,
      largestFiles: top.map((f) => ({
        path: f.rel,
        bytes: f.size,
        mib: roundMiB(f.size),
        mime: f.mime,
      })),
      mimeCoverage,
      unknownExtensions,
      hasHeaders: scan.headers !== null,
      headers: scan.headers,
      hasWorker,
      workerModule: hasWorker ? WORKER_MAIN_MODULE : null,
      runWorkerFirst: hasWorker ? [...WORKER_RUN_FIRST_PATTERNS] : [],
    });
    return;
  }

  console.log(`[deploy] Dry run OK: ${scan.distDir}`);
  console.log(`[deploy] Required files: ${REQUIRED_DIST_FILES.join(", ")} (all present)`);
  console.log(
    `[deploy] Assets: ${scan.files.length} files, ${formatMiB(scan.totalBytes)} MiB total (all strictly < 25 MiB)`,
  );
  console.log("[deploy] Largest 5 files:");
  for (const file of top) {
    console.log(`  - ${file.rel} (${formatMiB(file.size)} MiB, ${file.size} B, ${file.mime})`);
  }
  if (hasWorker) {
    console.log(
      `[deploy] Worker module: ${WORKER_MAIN_MODULE} (run_worker_first: ${WORKER_RUN_FIRST_PATTERNS.join(", ")})`,
    );
  }
  if (scan.headers !== null) {
    console.log(`[deploy] Headers file: ${HEADERS_ASSET_PATH} (LF-normalized, applied via assets.config._headers)`);
  }
  if (unknownExtensions.length > 0) {
    console.log(`[deploy] Fallback MIME (${DEFAULT_MIME}) extensions: ${unknownExtensions.join(", ")}`);
  }
}

async function runUploadSession(args: CliArgs, fetchImpl: FetchLike = fetch): Promise<void> {
  const sessionPath = args.sessionPath!;
  let rawText: string;
  try {
    rawText = await readFile(sessionPath, "utf8");
  } catch {
    throw new CliError(`Session JSON file not found or unreadable: ${sessionPath}`);
  }

  let rawJson: unknown;
  try {
    rawJson = JSON.parse(rawText);
  } catch (err) {
    throw new CliError(`Invalid JSON in ${sessionPath}: ${String(err)}`);
  }

  const fallbackAccountId = process.env.CLOUDFLARE_ACCOUNT_ID?.trim() ?? "";
  const session = parseSessionPayload(rawJson, fallbackAccountId);
  if (!session.accountId) {
    throw new CliError(
      "CLOUDFLARE_ACCOUNT_ID is required when the upload session JSON omits accountId.",
      2,
    );
  }
  const scan = await scanDist(args.distDir);
  const stats = await uploadBuckets(
    session.accountId,
    session.jwt,
    session.buckets,
    scan,
    session.manifest,
    fetchImpl,
  );

  if (args.outPath) {
    await mkdir(dirname(args.outPath), { recursive: true });
    await writeFile(args.outPath, stats.completionJwt, "utf8");
  }

  const output: Record<string, unknown> = {
    ok: true,
    accountId: session.accountId,
    bucketsUploaded: stats.bucketsUploaded,
    filesUploaded: stats.filesUploaded,
    bytesUploaded: stats.bytesUploaded,
    out: args.outPath ?? null,
    hasHeaders: scan.headers !== null,
    headers: scan.headers,
  };

  if (!args.outPath) {
    output.jwt = stats.completionJwt;
  }

  writeJsonStdout(output);
}

async function runDeploy(args: CliArgs): Promise<void> {
  const apiToken = process.env.CLOUDFLARE_API_TOKEN?.trim();
  if (!apiToken) {
    throw new CliError(
      "CLOUDFLARE_API_TOKEN is required for --deploy. Export it in your environment and retry.",
      2,
    );
  }

  const accountId = process.env.CLOUDFLARE_ACCOUNT_ID?.trim();
  if (!accountId) {
    throw new CliError(
      "CLOUDFLARE_ACCOUNT_ID is required for --deploy. Export it in your environment and retry.",
      2,
    );
  }
  const workerName = process.env.CLOUDFLARE_WORKER_NAME?.trim() || DEFAULT_WORKER_NAME;

  const scan = await scanDist(args.distDir);
  assertRequiredFiles(scan);
  const workerSource = await readWorkerScript();
  const hasWorker = workerSource !== null;

  logProgress(
    `[deploy] Creating upload session for ${workerName} (${scan.files.length} files, ${formatMiB(scan.totalBytes)} MiB)...`,
  );

  const sessionUrl = `${CF_API_BASE}/accounts/${encodeURIComponent(accountId)}/workers/scripts/${encodeURIComponent(workerName)}/assets-upload-session`;
  const sessionRes = await fetch(sessionUrl, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${apiToken}`,
      "Content-Type": "application/json",
    },
    body: JSON.stringify({ manifest: scan.manifest }),
  });

  const sessionEnvelope = await parseCloudflareJson<CreateSessionResult>(
    sessionRes,
    "Create asset upload session",
  );

  const sessionJwt = sessionEnvelope.result?.jwt;
  if (typeof sessionJwt !== "string" || sessionJwt.length === 0) {
    throw new CliError("Cloudflare upload session response did not include a JWT.");
  }

  const buckets = parseBuckets(sessionEnvelope.result?.buckets ?? []);
  logProgress(`[deploy] Session ready: ${buckets.length} bucket(s) requested for upload.`);

  const stats = await uploadBuckets(accountId, sessionJwt, buckets, scan);
  const metadata = buildWorkerMetadata(stats.completionJwt, scan.headers, hasWorker);
  if (hasWorker) {
    logProgress(
      `[deploy] Attaching ${WORKER_MAIN_MODULE} (run_worker_first: ${WORKER_RUN_FIRST_PATTERNS.join(", ")}).`,
    );
  }
  if (metadata.assets.config._headers !== undefined) {
    logProgress(`[deploy] Attaching ${HEADERS_ASSET_PATH} rules via assets.config._headers.`);
  }

  const form = buildWorkerUploadForm(metadata, workerSource);

  logProgress(`[deploy] Updating Worker ${workerName}...`);
  const workerUrl = `${CF_API_BASE}/accounts/${encodeURIComponent(accountId)}/workers/scripts/${encodeURIComponent(workerName)}`;
  const workerRes = await fetch(workerUrl, {
    method: "PUT",
    headers: {
      Authorization: `Bearer ${apiToken}`,
    },
    body: form,
  });

  const workerEnvelope = await parseCloudflareJson<UpdateWorkerResult>(
    workerRes,
    `Update Worker ${workerName}`,
  );

  const result = {
    ok: true,
    accountId,
    worker: workerName,
    compatibilityDate: COMPATIBILITY_DATE,
    notFoundHandling: NOT_FOUND_HANDLING,
    workerModule: hasWorker ? WORKER_MAIN_MODULE : null,
    runWorkerFirst: hasWorker ? [...WORKER_RUN_FIRST_PATTERNS] : [],
    hasHeaders: scan.headers !== null,
    fileCount: scan.files.length,
    totalBytes: scan.totalBytes,
    bucketsUploaded: stats.bucketsUploaded,
    filesUploaded: stats.filesUploaded,
    bytesUploaded: stats.bytesUploaded,
    deploymentId: workerEnvelope.result?.deployment_id ?? null,
    etag: workerEnvelope.result?.etag ?? null,
  };

  if (args.json) {
    writeJsonStdout(result);
  } else {
    console.log(
      `[deploy] Deployed ${workerName} (${scan.files.length} files, ${stats.bucketsUploaded} bucket(s) uploaded, ${formatMiB(stats.bytesUploaded)} MiB sent).`,
    );
  }
}

async function expectRejectsWith(fn: () => Promise<unknown>, pattern: RegExp): Promise<void> {
  let threw = false;
  try {
    await fn();
  } catch (err) {
    threw = true;
    const msg = err instanceof Error ? err.message : String(err);
    assert.match(msg, pattern, `Expected error matching ${pattern}, got: ${msg}`);
  }
  assert.equal(threw, true, `Expected rejection matching ${pattern}, but call succeeded.`);
}

async function runSelfTest(): Promise<void> {
  const tmpRoot = await mkdtemp(join(tmpdir(), "marrow-deploy-selftest-"));
  let symlinkChecked = false;

  try {
    const dist = join(tmpRoot, "dist");
    const mediaDir = join(dist, "media");
    await mkdir(mediaDir, { recursive: true });

    const fixtures: Record<string, Uint8Array | string> = {
      "index.html": "<!doctype html><title>Marrow</title>\n",
      "404.html": "<!doctype html><title>Not Found</title>\n",
      "llms.txt": "# Marrow\n",
      "sitemap.xml": '<?xml version="1.0" encoding="UTF-8"?><urlset></urlset>\n',
      "media/test.webm": new Uint8Array([0x1a, 0x45, 0xdf, 0xa3, 0x01, 0x02, 0x03]),
      "media/test.webp": new Uint8Array([0x52, 0x49, 0x46, 0x46, 0x00, 0x00, 0x00, 0x00]),
    };

    for (const [rel, content] of Object.entries(fixtures)) {
      await writeFile(join(dist, ...rel.split("/")), content);
    }

    // 1. Scan valid dist and verify POSIX paths, deterministic order, and SHA-256 hashes.
    const scan = await scanDist(dist);
    assertRequiredFiles(scan);
    assert.equal(scan.files.length, 6);

    const expectedPaths = [
      "/404.html",
      "/index.html",
      "/llms.txt",
      "/media/test.webm",
      "/media/test.webp",
      "/sitemap.xml",
    ];
    assert.deepEqual(Object.keys(scan.manifest), expectedPaths);

    for (const file of scan.files) {
      assert.equal(file.rel.includes("\\"), false, `Backslash in POSIX path: ${file.rel}`);
      assert.equal(file.rel.startsWith("/"), true, `Missing leading slash: ${file.rel}`);
      const raw = await readFile(file.absPath);
      const expectedHash = createHash("sha256")
        .update(raw.toString("base64") + file.ext)
        .digest("hex")
        .slice(0, 32);
      assert.equal(file.hash, expectedHash, `Hash mismatch for ${file.rel}`);
      assert.equal(file.size, raw.length, `Size mismatch for ${file.rel}`);
      assert.deepEqual(scan.manifest[file.rel], { hash: expectedHash, size: raw.length });
    }

    // 2. Verify MIME types for all required extensions and fixture files.
    const expectedMimes: Record<string, string> = {
      ".html": "text/html",
      ".js": "application/javascript",
      ".css": "text/css",
      ".json": "application/json",
      ".svg": "image/svg+xml",
      ".png": "image/png",
      ".webp": "image/webp",
      ".webm": "video/webm",
      ".mp4": "video/mp4",
      ".woff2": "font/woff2",
      ".txt": "text/plain",
      ".xml": "application/xml",
      ".ico": "image/x-icon",
      ".ps1": "text/plain",
      ".sh": "text/plain",
    };
    const { mimeCoverage, unknownExtensions } = buildMimeCoverage(scan.files);
    assert.deepEqual(unknownExtensions, []);
    for (const [dotExt, expectedMime] of Object.entries(expectedMimes)) {
      assert.equal(mimeForExtension(dotExt.slice(1)), expectedMime);
      assert.equal(mimeCoverage[dotExt]?.mime, expectedMime);
    }
    assert.equal(mimeCoverage[".html"].count, 2);
    assert.equal(mimeCoverage[".webm"].count, 1);
    assert.equal(mimeCoverage[".webp"].count, 1);

    const webmEntry = scan.files.find((f) => f.rel === "/media/test.webm");
    const webpEntry = scan.files.find((f) => f.rel === "/media/test.webp");
    assert.equal(webmEntry?.mime, "video/webm");
    assert.equal(webpEntry?.mime, "image/webp");

    // 3. Reject dot-dot segments and forbidden extensions/files.
    assert.notEqual(validateRelativeSegments("..", ".."), null);
    assert.notEqual(validateRelativeSegments("x", "a/../x"), null);

    const envFile = join(dist, ".env.local");
    await writeFile(envFile, "SECRET=1\n");
    await expectRejectsWith(() => scanDist(dist), /Forbidden env file/);
    await rm(envFile);

    const zipFile = join(dist, "bundle.zip");
    await writeFile(zipFile, "PK");
    await expectRejectsWith(() => scanDist(dist), /Forbidden \.zip file/);
    await rm(zipFile);

    const mvidFile = join(dist, "clip.mvid");
    await writeFile(mvidFile, "MVID");
    await expectRejectsWith(() => scanDist(dist), /Forbidden \.mvid file/);
    await rm(mvidFile);

    // 4. Reject symlink inside dist when the OS permits symlink creation.
    const outsideFile = join(tmpRoot, "outside.txt");
    await writeFile(outsideFile, "outside\n");
    const linkFile = join(dist, "link.txt");
    try {
      await symlink(outsideFile, linkFile);
      symlinkChecked = true;
      await expectRejectsWith(() => scanDist(dist), /Symlink rejected|escapes dist root/);
      await rm(linkFile);
    } catch (err) {
      const code = (err as NodeJS.ErrnoException | undefined)?.code;
      if (code !== "EPERM" && code !== "EACCES") {
        throw err;
      }
    }

    // 5. Reject missing required file on dry-run check.
    const incompleteDist = join(tmpRoot, "incomplete");
    await mkdir(incompleteDist, { recursive: true });
    await writeFile(join(incompleteDist, "index.html"), "ok");
    const incompleteScan = await scanDist(incompleteDist);
    await expectRejectsWith(async () => assertRequiredFiles(incompleteScan), /Missing required/);

    // 6. Reject files >= 25 MiB (both exact 25 MiB boundary and 26 MiB file).
    const exactLimitFile = join(dist, "exact25.bin");
    await writeFile(exactLimitFile, "");
    await truncate(exactLimitFile, MAX_ASSET_BYTES);
    await expectRejectsWith(() => scanDist(dist), /exceeds Cloudflare < 25 MiB/);
    await rm(exactLimitFile);

    const oversizedFile = join(dist, "oversized26.bin");
    await writeFile(oversizedFile, "");
    await truncate(oversizedFile, 26 * BYTES_PER_MIB);
    await expectRejectsWith(() => scanDist(dist), /exceeds Cloudflare < 25 MiB/);
    await rm(oversizedFile);

    // 7. Verify session payload parser handles helper, API envelope, and direct MCP shapes.
    const fallbackAccountId = "acc-fallback";
    const parsedHelper = parseSessionPayload(
      { accountId: "acc-1", jwt: "tok-a", buckets: [["deadbeef"]] },
      fallbackAccountId,
    );
    assert.deepEqual(parsedHelper.accountId, "acc-1");
    assert.deepEqual(parsedHelper.buckets, [["deadbeef"]]);

    const parsedEnvelope = parseSessionPayload(
      { success: true, result: { jwt: "tok-b", buckets: [] } },
      fallbackAccountId,
    );
    assert.equal(parsedEnvelope.accountId, fallbackAccountId);
    assert.equal(parsedEnvelope.jwt, "tok-b");
    assert.deepEqual(parsedEnvelope.buckets, []);

    const parsedDirect = parseSessionPayload(
      { account_id: "acc-2", jwt: "tok-c", buckets: [["01"], ["02"]] },
      fallbackAccountId,
    );
    assert.equal(parsedDirect.accountId, "acc-2");
    assert.equal(parsedDirect.buckets.length, 2);

    // 8. Verify root _headers normalizes CRLF and bare CR to LF across scan, metadata, and JSON outputs.
    assert.equal(scan.headers, null);
    assert.equal(normalizeHeaders("a\r\nb\rc\nd"), "a\nb\nc\nd");
    const crlfHeaders =
      "/fonts/*\r\n  Cache-Control: public, max-age=31536000, immutable\r\n/assets/*\r\n  Cache-Control: public, max-age=31536000, immutable\r\n";
    const expectedHeaders =
      "/fonts/*\n  Cache-Control: public, max-age=31536000, immutable\n/assets/*\n  Cache-Control: public, max-age=31536000, immutable\n";
    const headersFile = join(dist, "_headers");
    await writeFile(headersFile, crlfHeaders);
    const headersScan = await scanDist(dist);
    assert.equal(headersScan.headers, expectedHeaders);
    assert.equal(headersScan.headers?.includes("\r"), false);
    assert.equal(HEADERS_ASSET_PATH in headersScan.manifest, false);
    assert.equal(headersScan.files.length, 6);
    assert.deepEqual(buildMimeCoverage(headersScan.files).unknownExtensions, []);

    const bareCrHeaders = "/fonts/*\r  Cache-Control: max-age=60\r";
    await writeFile(headersFile, bareCrHeaders);
    const bareCrScan = await scanDist(dist);
    assert.equal(bareCrScan.headers, "/fonts/*\n  Cache-Control: max-age=60\n");
    assert.equal(bareCrScan.headers?.includes("\r"), false);

    const metaWithHeaders = buildWorkerMetadata("jwt-meta", crlfHeaders);
    assert.equal(metaWithHeaders.compatibility_date, COMPATIBILITY_DATE);
    assert.equal(metaWithHeaders.assets.jwt, "jwt-meta");
    assert.equal(metaWithHeaders.assets.config.not_found_handling, NOT_FOUND_HANDLING);
    assert.equal(metaWithHeaders.assets.config._headers, expectedHeaders);
    assert.equal(JSON.stringify(metaWithHeaders).includes("\\r"), false);

    const metaWithoutHeaders = buildWorkerMetadata("jwt-plain", null);
    assert.equal("_headers" in metaWithoutHeaders.assets.config, false);

    // 9. Verify JSON CLI modes emit pure JSON on stdout and [deploy] progress logs strictly on stderr.
    await writeFile(headersFile, crlfHeaders);
    const runSubprocess = async (
      cliArgs: string[],
      envOverrides?: Record<string, string | undefined>,
    ): Promise<{ exitCode: number; stdout: string; stderr: string }> => {
      const env = { ...process.env };
      if (envOverrides) {
        for (const [key, value] of Object.entries(envOverrides)) {
          if (value === undefined) {
            delete env[key];
          } else {
            env[key] = value;
          }
        }
      }
      const proc = Bun.spawn([process.execPath, import.meta.path, ...cliArgs], {
        env,
        stdout: "pipe",
        stderr: "pipe",
      });
      const [stdout, stderr, exitCode] = await Promise.all([
        new Response(proc.stdout).text(),
        new Response(proc.stderr).text(),
        proc.exited,
      ]);
      return { exitCode, stdout, stderr };
    };

    const manifestOut = join(tmpRoot, "manifest.json");
    const manifestRun = await runSubprocess(["--build-manifest", "--dist", dist, "--out", manifestOut]);
    assert.equal(manifestRun.exitCode, 0, `--build-manifest failed: ${manifestRun.stderr}`);
    assert.equal(manifestRun.stderr, "");
    const manifestSummary = JSON.parse(manifestRun.stdout) as Record<string, unknown>;
    assert.equal(manifestSummary.hasHeaders, true);
    assert.equal(manifestSummary.headers, expectedHeaders);
    assert.equal(manifestRun.stdout.includes("\\r"), false);
    assert.equal(HEADERS_ASSET_PATH in JSON.parse(await readFile(manifestOut, "utf8")), false);

    const dryRun = await runSubprocess(["--dry-run", "--json", "--dist", dist]);
    assert.equal(dryRun.exitCode, 0, `--dry-run --json failed: ${dryRun.stderr}`);
    assert.equal(dryRun.stderr, "");
    const drySummary = JSON.parse(dryRun.stdout) as Record<string, unknown>;
    assert.equal(drySummary.ok, true);
    assert.equal(drySummary.hasHeaders, true);
    assert.equal(drySummary.headers, expectedHeaders);

    const emptySessionPath = join(tmpRoot, "empty-session.json");
    const jwtOut = join(tmpRoot, "completion.jwt");
    await writeFile(emptySessionPath, JSON.stringify({ accountId: "acc-test", jwt: "jwt-0", buckets: [] }));
    const emptyUploadRun = await runSubprocess([
      "--upload-session",
      emptySessionPath,
      "--dist",
      dist,
      "--out",
      jwtOut,
    ]);
    assert.equal(emptyUploadRun.exitCode, 0, `--upload-session failed: ${emptyUploadRun.stderr}`);
    assert.equal(emptyUploadRun.stderr, "");
    const emptyUploadSummary = JSON.parse(emptyUploadRun.stdout) as Record<string, unknown>;
    assert.equal(emptyUploadSummary.ok, true);
    assert.equal("jwt" in emptyUploadSummary, false);
    assert.equal(emptyUploadSummary.hasHeaders, true);
    assert.equal(emptyUploadSummary.headers, expectedHeaders);
    assert.equal(await readFile(jwtOut, "utf8"), "jwt-0");

    const indexHash = headersScan.manifest["/index.html"].hash;
    const bucketSessionPath = join(tmpRoot, "bucket-session.json");
    await writeFile(
      bucketSessionPath,
      JSON.stringify({ accountId: "acc-test", jwt: "jwt-in", buckets: [[indexHash]] }),
    );
    let capturedStdout = "";
    let capturedStderr = "";
    const origStdoutWrite = process.stdout.write.bind(process.stdout);
    const origStderrWrite = process.stderr.write.bind(process.stderr);
    const captureTo = (sink: (text: string) => void): typeof process.stdout.write =>
      ((chunk: string | Uint8Array): boolean => {
        sink(typeof chunk === "string" ? chunk : Buffer.from(chunk).toString("utf8"));
        return true;
      }) as typeof process.stdout.write;
    process.stdout.write = captureTo((text) => {
      capturedStdout += text;
    });
    process.stderr.write = captureTo((text) => {
      capturedStderr += text;
    });
    try {
      await runUploadSession(
        { mode: "upload-session", distDir: dist, sessionPath: bucketSessionPath, json: false },
        async () => new Response(JSON.stringify({ success: true, result: { jwt: "jwt-done" } }), { status: 200 }),
      );
    } finally {
      process.stdout.write = origStdoutWrite;
      process.stderr.write = origStderrWrite;
    }
    assert.equal(capturedStdout.includes("[deploy]"), false);
    assert.match(capturedStderr, /^\[deploy\] Bucket 1\/1 OK /);
    const bucketUploadSummary = JSON.parse(capturedStdout) as Record<string, unknown>;
    assert.equal(bucketUploadSummary.ok, true);
    assert.equal(bucketUploadSummary.bucketsUploaded, 1);
    assert.equal(bucketUploadSummary.filesUploaded, 1);
    assert.equal(bucketUploadSummary.jwt, "jwt-done");
    assert.equal(bucketUploadSummary.hasHeaders, true);
    assert.equal(bucketUploadSummary.headers, expectedHeaders);

    await writeFile(headersFile, new Uint8Array([0x2f, 0x00]));
    await expectRejectsWith(() => scanDist(dist), /Binary NUL byte rejected/);
    await rm(headersFile);

    // 10. Verify defaults match project config and CLOUDFLARE_ACCOUNT_ID is required.
    assert.equal(DEFAULT_WORKER_NAME, "marrowmc");
    const missingAccountDeploy = await runSubprocess(["--deploy", "--dist", dist], {
      CLOUDFLARE_API_TOKEN: "tok-test",
      CLOUDFLARE_ACCOUNT_ID: undefined,
    });
    assert.equal(missingAccountDeploy.exitCode, 2);
    assert.match(missingAccountDeploy.stderr, /CLOUDFLARE_ACCOUNT_ID is required for --deploy/);
    const noAccountSessionPath = join(tmpRoot, "session-no-account.json");
    await writeFile(noAccountSessionPath, JSON.stringify({ jwt: "jwt-0", buckets: [] }));
    const missingAccountSession = await runSubprocess(["--upload-session", noAccountSessionPath, "--dist", dist], {
      CLOUDFLARE_ACCOUNT_ID: undefined,
    });
    assert.equal(missingAccountSession.exitCode, 2);
    assert.match(missingAccountSession.stderr, /CLOUDFLARE_ACCOUNT_ID is required/);
    assert.equal(COMPATIBILITY_DATE, "2026-12-01");
    assert.equal(NOT_FOUND_HANDLING, "404-page");
    assert.equal(WORKER_MAIN_MODULE, "worker.mjs");

    // 11. Verify worker.mjs metadata, upload FormData, and HTTP byte-range responses.
    const metaNoWorker = buildWorkerMetadata("jwt-static", expectedHeaders, false);
    assert.equal("main_module" in metaNoWorker, false);
    assert.equal("bindings" in metaNoWorker, false);
    assert.equal("run_worker_first" in metaNoWorker.assets.config, false);
    const formNoWorker = buildWorkerUploadForm(metaNoWorker, null);
    assert.equal(formNoWorker.get(WORKER_MAIN_MODULE), null);

    const metaWithWorker = buildWorkerMetadata("jwt-worker", expectedHeaders, true);
    assert.equal(metaWithWorker.main_module, "worker.mjs");
    assert.deepEqual(metaWithWorker.bindings, [{ type: "assets", name: "ASSETS" }]);
    const expectedRunFirst = ["/media/*.webm", "/media/*.mp4", "/media/trailer/*.webm", "/media/trailer/*.mp4", "/registry/v1/*"];
    assert.deepEqual(metaWithWorker.assets.config.run_worker_first, expectedRunFirst);
    const wranglerCfg = JSON.parse(await readFile(join(SITE_DIR, "wrangler.jsonc"), "utf8")) as {
      assets?: { run_worker_first?: string[] };
    };
    assert.deepEqual(wranglerCfg.assets?.run_worker_first, expectedRunFirst);
    assert.equal(metaWithWorker.assets.config._headers, expectedHeaders);

    const loadedWorker = await readWorkerScript(DEFAULT_WORKER_PATH);
    assert.notEqual(loadedWorker, null, "Expected site/worker.mjs to exist.");
    assert.equal(drySummary.hasWorker, true);
    assert.equal(drySummary.workerModule, "worker.mjs");
    assert.deepEqual(drySummary.runWorkerFirst, expectedRunFirst);

    const formWithWorker = buildWorkerUploadForm(metaWithWorker, loadedWorker);
    const workerPart = formWithWorker.get(WORKER_MAIN_MODULE);
    assert.equal(workerPart instanceof File, true);
    assert.equal((workerPart as File).type, "application/javascript+module");
    assert.equal(await (workerPart as File).text(), loadedWorker);

    const missingWorker = await readWorkerScript(join(tmpRoot, "missing-worker.mjs"));
    assert.equal(missingWorker, null);
    const emptyWorkerPath = join(tmpRoot, "empty-worker.mjs");
    await writeFile(emptyWorkerPath, "");
    await expectRejectsWith(() => readWorkerScript(emptyWorkerPath), /Worker module is empty/);

    const workerMod = (await import(pathToFileURL(DEFAULT_WORKER_PATH).href)) as {
      default: {
        fetch: (
          request: Request,
          env: { ASSETS: { fetch: (input: RequestInfo | URL, init?: RequestInit) => Promise<Response> } },
        ) => Promise<Response>;
      };
    };
    const payload = new Uint8Array(200);
    for (let i = 0; i < payload.length; i++) payload[i] = i;
    const mockEnv = {
      ASSETS: {
        async fetch(input: RequestInfo | URL, init?: RequestInit): Promise<Response> {
          const req = input instanceof Request ? input : new Request(input, init);
          const pathname = new URL(req.url).pathname;
          if (pathname === "/media/sample.mp4" || pathname === "/media/docs/sample.webm") {
            const ct = pathname.endsWith(".mp4") ? "video/mp4" : "video/webm";
            return new Response(req.method === "HEAD" ? null : payload.slice(), {
              status: 200,
              headers: {
                "Content-Type": ct,
                "Content-Length": String(payload.length),
                ETag: '"vid-v1"',
                "Cache-Control": "public, max-age=0, must-revalidate",
              },
            });
          }
          return new Response("Not Found", { status: 404, headers: { "Content-Type": "text/plain" } });
        },
      },
    };
    const callWorker = (path: string, init?: RequestInit) =>
      workerMod.default.fetch(new Request(`https://marrowmc.com${path}`, init), mockEnv);

    const r01 = await callWorker("/media/sample.mp4", { headers: { Range: "bytes=0-1" } });
    assert.equal(r01.status, 206);
    assert.equal(r01.headers.get("content-range"), "bytes 0-1/200");
    assert.equal(r01.headers.get("content-length"), "2");
    assert.equal(r01.headers.get("accept-ranges"), "bytes");
    assert.equal(r01.headers.get("content-type"), "video/mp4");
    assert.equal(r01.headers.get("etag"), '"vid-v1"');
    assert.deepEqual([...new Uint8Array(await r01.arrayBuffer())], [0, 1]);

    const rClamp = await callWorker("/media/sample.mp4", { headers: { Range: "bytes=0-1023" } });
    assert.equal(rClamp.status, 206);
    assert.equal(rClamp.headers.get("content-range"), "bytes 0-199/200");
    assert.equal(rClamp.headers.get("content-length"), "200");
    assert.equal((await rClamp.arrayBuffer()).byteLength, 200);

    const rOpen = await callWorker("/media/sample.mp4", { headers: { Range: "bytes=100-" } });
    assert.equal(rOpen.status, 206);
    assert.equal(rOpen.headers.get("content-range"), "bytes 100-199/200");
    assert.equal(rOpen.headers.get("content-length"), "100");
    const rOpenBytes = new Uint8Array(await rOpen.arrayBuffer());
    assert.equal(rOpenBytes[0], 100);
    assert.equal(rOpenBytes[99], 199);

    const rSuffix = await callWorker("/media/sample.mp4", { headers: { Range: "bytes=-10" } });
    assert.equal(rSuffix.status, 206);
    assert.equal(rSuffix.headers.get("content-range"), "bytes 190-199/200");
    assert.equal(rSuffix.headers.get("content-length"), "10");
    const rSuffixBytes = new Uint8Array(await rSuffix.arrayBuffer());
    assert.equal(rSuffixBytes[0], 190);
    assert.equal(rSuffixBytes[9], 199);

    const rSuffixBig = await callWorker("/media/sample.mp4", { headers: { Range: "bytes=-999" } });
    assert.equal(rSuffixBig.status, 206);
    assert.equal(rSuffixBig.headers.get("content-range"), "bytes 0-199/200");

    for (const badRange of ["bytes=200-", "bytes=500-600", "bytes=50-10", "bytes=-0"]) {
      const rBad = await callWorker("/media/sample.mp4", { headers: { Range: badRange } });
      assert.equal(rBad.status, 416, `Expected 416 for ${badRange}`);
      assert.equal(rBad.headers.get("content-range"), "bytes */200");
      assert.equal(rBad.headers.get("accept-ranges"), "bytes");
    }

    for (const malformed of ["items=0-1", "bytes=abc-def", "bytes=-", "bytes=0-1, 2-3"]) {
      const rMal = await callWorker("/media/sample.mp4", { headers: { Range: malformed } });
      assert.equal(rMal.status, 200, `Expected 200 fallback for ${malformed}`);
      assert.equal(rMal.headers.get("accept-ranges"), "bytes");
      assert.equal((await rMal.arrayBuffer()).byteLength, 200);
    }

    const rIfMiss = await callWorker("/media/sample.mp4", {
      headers: { Range: "bytes=0-1", "If-Range": '"stale"' },
    });
    assert.equal(rIfMiss.status, 200);
    assert.equal((await rIfMiss.arrayBuffer()).byteLength, 200);

    const rIfHit = await callWorker("/media/sample.mp4", {
      headers: { Range: "bytes=0-1", "If-Range": '"vid-v1"' },
    });
    assert.equal(rIfHit.status, 206);
    assert.equal((await rIfHit.arrayBuffer()).byteLength, 2);

    const rHead = await callWorker("/media/sample.mp4", { method: "HEAD" });
    assert.equal(rHead.status, 200);
    assert.equal(rHead.headers.get("accept-ranges"), "bytes");
    assert.equal((await rHead.arrayBuffer()).byteLength, 0);

    const rHeadRange = await callWorker("/media/sample.mp4", {
      method: "HEAD",
      headers: { Range: "bytes=0-9" },
    });
    assert.equal(rHeadRange.status, 206);
    assert.equal(rHeadRange.headers.get("content-range"), "bytes 0-9/200");
    assert.equal(rHeadRange.headers.get("content-length"), "10");
    assert.equal((await rHeadRange.arrayBuffer()).byteLength, 0);

    const rFull = await callWorker("/media/sample.mp4");
    assert.equal(rFull.status, 200);
    assert.equal(rFull.headers.get("accept-ranges"), "bytes");
    assert.equal((await rFull.arrayBuffer()).byteLength, 200);

    const rNested = await callWorker("/media/docs/sample.webm", { headers: { Range: "bytes=0-1" } });
    assert.equal(rNested.status, 206);
    assert.equal(rNested.headers.get("content-type"), "video/webm");

    const rMissing = await callWorker("/media/missing.mp4", { headers: { Range: "bytes=0-1" } });
    assert.equal(rMissing.status, 404);

    const rOther = await callWorker("/not-found");
    assert.equal(rOther.status, 404);

    // 12. Verify live /registry/v1/* proxy, ETag 304, allowlist, and ASSETS fallback.
    const origFetch = globalThis.fetch;
    try {
      const liveBody = JSON.stringify({ schema: 1, mc: "26.4.1", mods: [{ id: "demo" }], packs: [], shaders: [] });
      globalThis.fetch = (async () => new Response(liveBody, { status: 200 })) as unknown as typeof fetch;
      const rReg = await callWorker("/registry/v1/index.json");
      assert.equal(rReg.status, 200);
      assert.equal(rReg.headers.get("content-type"), "application/json; charset=utf-8");
      assert.equal(rReg.headers.get("cache-control"), "public, max-age=60, stale-while-revalidate=300");
      assert.equal(rReg.headers.get("x-content-type-options"), "nosniff");
      const regEtag = rReg.headers.get("etag");
      assert.ok(regEtag && /^"[0-9a-f]{32}"$/.test(regEtag));
      assert.equal(await rReg.text(), liveBody);

      const rReg304 = await callWorker("/registry/v1/index.json", { headers: { "If-None-Match": `W/${regEtag}` } });
      assert.equal(rReg304.status, 304);

      let unexpectedCalls = 0;
      globalThis.fetch = (async () => {
        unexpectedCalls++;
        return new Response("err", { status: 500 });
      }) as unknown as typeof fetch;
      const rRegBad = await callWorker("/registry/v1/mods/%2e%2e%2findex.json");
      assert.equal(rRegBad.status, 404);
      assert.equal(unexpectedCalls, 0);

      const rRegFallback = await callWorker("/registry/v1/index.json");
      assert.equal(rRegFallback.status, 404);
      assert.equal(unexpectedCalls, 1);
    } finally {
      globalThis.fetch = origFetch;
    }
  } finally {
    await rm(tmpRoot, { recursive: true, force: true });
  }

  console.log(
    `[deploy] Self-test passed (hash, POSIX paths, 15 MIME types, 25/26 MiB limits, forbidden files, session parser, headers LF normalization, worker byte ranges, stdout/stderr streams, symlink=${symlinkChecked ? "checked" : "skipped-eperm"}).`,
  );
}

async function main(): Promise<void> {
  const args = parseArgs(process.argv.slice(2));
  switch (args.mode) {
    case "help":
      console.log(usageText());
      return;
    case "build-manifest":
      await runBuildManifest(args);
      return;
    case "dry-run":
      await runDryRun(args);
      return;
    case "upload-session":
      await runUploadSession(args);
      return;
    case "deploy":
      await runDeploy(args);
      return;
    case "self-test":
      await runSelfTest();
      return;
  }
}

main().catch((err: unknown) => {
  if (err instanceof CliError) {
    console.error(`Error: ${err.message}`);
    process.exit(err.exitCode);
  }
  console.error(err instanceof Error ? err.message : String(err));
  process.exit(1);
});
