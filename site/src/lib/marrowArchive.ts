/**
 * Zero-dependency, browser-safe `.marrow` archive inspector and manifest parser.
 *
 * Uses only standard Web APIs (`DataView`, `TextDecoder`, `DecompressionStream`)
 * and `blake3Hex`. Treats every dropped archive as untrusted data: never calls
 * `eval` or `new Function`, enforces strict entry/size/ratio bounds before and
 * during decompression, and mirrors `packages/core/manifest/archive.blood`,
 * `packages/core/manifest/parser.blood`, and `package_blood_policy_error` in
 * `cli/cmd_registry.blood`.
 */
import { blake3Hex } from "./blake3";
import {
  derivePermissionsFromCaps,
  hasHostCaps,
  isHostCap,
  isKnownCap,
  type MarrowCap,
} from "./capabilities";
import type { RegistryModSide } from "../data/catalogSeed";

export const MAX_ARCHIVE_ENTRIES = 4096;
export const MAX_ARCHIVE_BYTES = 64 * 1024 * 1024;
export const MAX_MANIFEST_BYTES = 256 * 1024;
export const MAX_ARCHIVE_RATIO = 100;
export const MAX_PACKAGE_BLOOD_FILES = 32;
export const MAX_PKG_ID_LEN = 256;
export const REGISTRY_ID_RE = /^[a-z][a-z0-9-]{1,62}$/;

const ZIP_SIG_EOCD = 0x06054b50;
const ZIP_SIG_CD = 0x02014b50;
const ZIP_SIG_LOCAL = 0x04034b50;
const ZIP_CD_HDR_LEN = 46;
const ZIP_LOCAL_HDR_LEN = 30;
const ZIP_FLAG_DATA_DESC = 0x0008;
const ZIP_FLAG_UNSUPPORTED_MASK = 0x0001 | 0x0020 | 0x0040 | 0x2000;
const ZIP_METHOD_STORED = 0;
const ZIP_METHOD_DEFLATE = 8;
const ZIP64_SENTINEL_U16 = 0xffff;
const ZIP64_SENTINEL_U32 = 0xffffffff;
const UNIX_MODE_MASK = 0xf000;
const UNIX_MODE_DIR = 0x4000;
const UNIX_MODE_REG = 0x8000;
const UNIX_MODE_SYMLINK = 0xa000;
const FORBIDDEN_EXTS = [".dll", ".so", ".dylib", ".exe", ".class", ".jar", ".wasm"] as const;

export type ManifestKind = "Mod" | "Library" | "Kit" | "Pack";

export interface ManifestDep {
  id: string;
  req: string;
}

export interface ParsedMarrowManifest {
  kind: ManifestKind;
  id: string;
  name: string;
  version: string;
  side: RegistryModSide;
  mc: string[];
  caps: MarrowCap[];
  hooks: string[];
  deps: ManifestDep[];
  optionalDeps: ManifestDep[];
  breaks: ManifestDep[];
  provides: string[];
  exports: string[];
  authors: string[];
  license: string;
  repo: string;
  sdk: string;
  allowCaps: MarrowCap[];
  keepsState: boolean;
}

export type ManifestParseResult =
  | { ok: true; manifest: ParsedMarrowManifest }
  | { ok: false; error: string; line: number };

export interface PackageBloodAudit {
  hasFfi: boolean;
  hasAllowFfi: boolean;
  hasPrivilegedCaps: boolean;
  privilegedCaps: string[];
  missingRootCaps: boolean;
  needsPcAccess: boolean;
  reasons: string[];
  warnings: string[];
}

export type InspectedMarrowArchive =
  | {
      ok: true;
      blake3: string;
      size: number;
      entries: number;
      manifest: ParsedMarrowManifest;
      permissions: string[];
      needsPcAccess: boolean;
      pcAccessReasons: string[];
      warnings: string[];
    }
  | {
      ok: false;
      error: string;
      blake3: "";
      size: number;
      entries: number;
    };

// ---------------------------------------------------------------------------
// CRC-32 (IEEE 802.3)
// ---------------------------------------------------------------------------
const CRC_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) {
      c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[i] = c >>> 0;
  }
  return table;
})();

function crc32(buf: Uint8Array): number {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) {
    c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

// ---------------------------------------------------------------------------
// Archive path & extension checks
// ---------------------------------------------------------------------------
export function hasForbiddenBinaryExt(name: string): boolean {
  const trimmed = name.replace(/[. ]+$/, "").toLowerCase();
  if (FORBIDDEN_EXTS.some((ext) => trimmed.endsWith(ext))) return true;
  const base = trimmed.slice(trimmed.lastIndexOf("/") + 1);
  return /\.so\.\d+(?:\.\d+)*$/.test(base);
}

function isSafeArchivePath(name: string, isDir: boolean): boolean {
  if (!name || name.startsWith("/")) return false;
  for (let i = 0; i < name.length; i++) {
    const code = name.charCodeAt(i);
    if (code <= 0x1f || code === 0x7f || code === 0x5c || code === 0x3a) {
      return false;
    }
  }
  const body = isDir ? name.slice(0, -1) : name;
  if (!body) return false;
  const parts = body.split("/");
  for (const seg of parts) {
    if (!seg || seg === "." || seg === "..") return false;
    const last = seg.charCodeAt(seg.length - 1);
    if (last === 0x2e || last === 0x20) return false;
  }
  return true;
}

function bytesEqual(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) {
    if (a[i] !== b[i]) return false;
  }
  return true;
}

// ---------------------------------------------------------------------------
// `marrow.blood` parser (mirrors `packages/core/manifest/parser.blood`)
// ---------------------------------------------------------------------------
class ParseError extends Error {
  readonly line: number;
  constructor(message: string, line: number) {
    super(message);
    this.line = line;
  }
}

function isIdentStart(code: number): boolean {
  return (code >= 0x61 && code <= 0x7a) || (code >= 0x41 && code <= 0x5a) || code === 0x5f;
}

function isIdentCont(code: number): boolean {
  return isIdentStart(code) || (code >= 0x30 && code <= 0x39);
}

function isSafePkgId(id: string): boolean {
  if (!id || id.length > MAX_PKG_ID_LEN) return false;
  const segs = id.split("/");
  for (const seg of segs) {
    if (!seg || seg.startsWith(".") || seg.endsWith(".")) return false;
    for (let i = 0; i < seg.length; i++) {
      const c = seg.charCodeAt(i);
      const ok =
        (c >= 0x61 && c <= 0x7a) ||
        (c >= 0x41 && c <= 0x5a) ||
        (c >= 0x30 && c <= 0x39) ||
        c === 0x5f ||
        c === 0x2d ||
        c === 0x2e;
      if (!ok) return false;
    }
  }
  return true;
}

function hasCtrlOrWs(s: string): boolean {
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i);
    if (c <= 0x20 || c === 0x7f) return true;
  }
  return false;
}

function parseKindName(name: string): ManifestKind | null {
  if (name === "Mod" || name === "Library" || name === "Kit" || name === "Pack") {
    return name;
  }
  return null;
}

class Cursor {
  readonly src: string;
  pos = 0;
  line = 1;

  constructor(src: string) {
    this.src = src;
    if (src.charCodeAt(0) === 0xfeff) {
      this.pos = 1;
    }
  }

  get eof(): boolean {
    return this.pos >= this.src.length;
  }

  peek(): string {
    return this.src[this.pos] ?? "";
  }

  skipTrivia(): void {
    const { src } = this;
    const n = src.length;
    while (this.pos < n) {
      const c = src.charCodeAt(this.pos);
      if (c === 0x20 || c === 0x09) {
        this.pos++;
      } else if (c === 0x0a) {
        this.pos++;
        this.line++;
      } else if (c === 0x0d) {
        this.pos++;
        if (this.pos < n && src.charCodeAt(this.pos) === 0x0a) this.pos++;
        this.line++;
      } else if (c === 0x2f && this.pos + 1 < n && src.charCodeAt(this.pos + 1) === 0x2f) {
        this.pos += 2;
        while (this.pos < n) {
          const cc = src.charCodeAt(this.pos);
          if (cc === 0x0a || cc === 0x0d) break;
          this.pos++;
        }
      } else {
        return;
      }
    }
  }

  expect(ch: string): void {
    if (this.eof || this.src[this.pos] !== ch) {
      throw new ParseError(`expected '${ch}' at line ${this.line}`, this.line);
    }
    this.pos++;
  }

  readIdent(): string {
    const { src } = this;
    const n = src.length;
    if (this.pos >= n || !isIdentStart(src.charCodeAt(this.pos))) return "";
    const start = this.pos;
    this.pos++;
    while (this.pos < n && isIdentCont(src.charCodeAt(this.pos))) {
      this.pos++;
    }
    return src.slice(start, this.pos);
  }

  readDotVariant(): string {
    const startLine = this.line;
    this.expect(".");
    const name = this.readIdent();
    if (!name) {
      throw new ParseError(`expected variant name after '.' at line ${startLine}`, startLine);
    }
    return name;
  }

  readString(): string {
    const startLine = this.line;
    const { src } = this;
    const n = src.length;
    this.expect('"');
    let out = "";
    while (this.pos < n) {
      const ch = src[this.pos];
      if (ch === '"') {
        this.pos++;
        return out;
      }
      if (ch === "\n" || ch === "\r") {
        throw new ParseError(`unterminated string literal at line ${startLine}`, startLine);
      }
      if (ch === "\\") {
        this.pos++;
        if (this.pos >= n) {
          throw new ParseError(`unterminated escape sequence at line ${startLine}`, startLine);
        }
        const esc = src[this.pos++];
        if (esc === '"') out += '"';
        else if (esc === "\\") out += "\\";
        else if (esc === "n") out += "\n";
        else if (esc === "r") out += "\r";
        else if (esc === "t") out += "\t";
        else if (esc === "0") out += "\0";
        else {
          throw new ParseError(`invalid escape '\\${esc}' at line ${startLine}`, startLine);
        }
      } else {
        out += ch;
        this.pos++;
      }
    }
    throw new ParseError(`unterminated string literal at line ${startLine}`, startLine);
  }

  consumeOptComma(): void {
    this.skipTrivia();
    if (!this.eof && this.src[this.pos] === ",") {
      this.pos++;
    }
  }
}

function parseStrList(cur: Cursor): string[] {
  cur.expect("[");
  const out: string[] = [];
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated list at line ${cur.line}`, cur.line);
    if (cur.peek() === "]") {
      cur.pos++;
      return out;
    }
    out.push(cur.readString());
    cur.consumeOptComma();
  }
}

function parseCapsList(cur: Cursor): MarrowCap[] {
  cur.expect("[");
  const out: MarrowCap[] = [];
  const seen = new Set<MarrowCap>();
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated caps list at line ${cur.line}`, cur.line);
    if (cur.peek() === "]") {
      cur.pos++;
      return out;
    }
    const itemLine = cur.line;
    const variant = cur.readDotVariant();
    if (!isKnownCap(variant)) {
      throw new ParseError(`unknown capability '.${variant}' at line ${itemLine}`, itemLine);
    }
    if (!seen.has(variant)) {
      seen.add(variant);
      out.push(variant);
    }
    cur.consumeOptComma();
  }
}

function parseVariantList(cur: Cursor, label: string): string[] {
  cur.expect("[");
  const out: string[] = [];
  const seen = new Set<string>();
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated ${label} list at line ${cur.line}`, cur.line);
    if (cur.peek() === "]") {
      cur.pos++;
      return out;
    }
    const variant = cur.readDotVariant();
    if (!seen.has(variant)) {
      seen.add(variant);
      out.push(variant);
    }
    cur.consumeOptComma();
  }
}

function parseDepStruct(cur: Cursor): ManifestDep {
  const depLine = cur.line;
  const head = cur.readIdent();
  if (head !== "Dep") {
    throw new ParseError(
      head
        ? `unexpected dependency entry '${head}' at line ${depLine} (expected Dep { ... } or quoted id)`
        : `expected Dep { ... } or quoted id at line ${depLine}`,
      depLine
    );
  }
  cur.skipTrivia();
  cur.expect("{");
  let id = "";
  let req = "*";
  let hasId = false;
  let hasReq = false;
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated Dep block at line ${cur.line}`, cur.line);
    if (cur.peek() === "}") {
      cur.pos++;
      break;
    }
    const keyLine = cur.line;
    const key = cur.readIdent();
    if (!key) throw new ParseError(`expected Dep field name at line ${keyLine}`, keyLine);
    cur.skipTrivia();
    cur.expect(":");
    cur.skipTrivia();
    if (key === "id") {
      if (hasId) throw new ParseError(`duplicate Dep field 'id' at line ${keyLine}`, keyLine);
      id = cur.readString();
      hasId = true;
    } else if (key === "req") {
      if (hasReq) throw new ParseError(`duplicate Dep field 'req' at line ${keyLine}`, keyLine);
      req = cur.readString();
      hasReq = true;
    } else {
      throw new ParseError(`unknown Dep field '${key}' at line ${keyLine}`, keyLine);
    }
    cur.consumeOptComma();
  }
  if (!hasId || !id) {
    throw new ParseError(`missing required Dep field 'id' at line ${depLine}`, depLine);
  }
  if (!isSafePkgId(id)) {
    throw new ParseError(`invalid dependency id '${id}' at line ${depLine}`, depLine);
  }
  return { id, req: req || "*" };
}

function parseDepsList(cur: Cursor): ManifestDep[] {
  cur.expect("[");
  const out: ManifestDep[] = [];
  const seen = new Set<string>();
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated dependency list at line ${cur.line}`, cur.line);
    const ch = cur.peek();
    if (ch === "]") {
      cur.pos++;
      return out;
    }
    const itemLine = cur.line;
    let spec: ManifestDep;
    if (ch === '"') {
      const id = cur.readString();
      if (!id) throw new ParseError(`empty dependency id at line ${itemLine}`, itemLine);
      if (!isSafePkgId(id)) {
        throw new ParseError(`invalid dependency id '${id}' at line ${itemLine}`, itemLine);
      }
      spec = { id, req: "*" };
    } else {
      spec = parseDepStruct(cur);
    }
    if (seen.has(spec.id)) {
      throw new ParseError(`duplicate dependency '${spec.id}' at line ${itemLine}`, itemLine);
    }
    seen.add(spec.id);
    out.push(spec);
    cur.consumeOptComma();
  }
}

function parseSide(cur: Cursor): RegistryModSide {
  const line = cur.line;
  const variant = cur.readDotVariant();
  if (variant === "Client") return "client";
  if (variant === "Server") return "server";
  if (variant === "Both") return "both";
  throw new ParseError(
    `unknown side '.${variant}' at line ${line} (valid: .Client, .Server, .Both)`,
    line
  );
}

/**
 * Parses a declarative `marrow.blood` manifest literal without executing code.
 */
export function parseMarrowManifest(src: string): ManifestParseResult {
  try {
    const cur = new Cursor(src);
    cur.skipTrivia();
    const startLine = cur.line;
    const head = cur.readIdent();
    const headKind = parseKindName(head);
    if (!headKind) {
      throw new ParseError(
        head
          ? `unknown manifest heading '${head}' at line ${startLine} (expected Mod, Library, Kit, or Pack)`
          : `expected Mod { ... } heading at line ${startLine}`,
        startLine
      );
    }
    cur.skipTrivia();
    cur.expect("{");

    let kind: ManifestKind = headKind;
    let id = "";
    let name = "";
    let version = "";
    let side: RegistryModSide = "both";
    let mc: string[] = [];
    let caps: MarrowCap[] = [];
    let hooks: string[] = [];
    let deps: ManifestDep[] = [];
    let optionalDeps: ManifestDep[] = [];
    let breaks: ManifestDep[] = [];
    let provides: string[] = [];
    let exportsList: string[] = [];
    let authors: string[] = [];
    let license = "";
    let repo = "";
    let sdk = "";
    let allowCaps: MarrowCap[] = [];
    let keepsState = false;
    let terrainPreview = false;

    const seen = new Set<string>();
    let idLine = startLine;
    let versionLine = startLine;
    let optDepsLine = startLine;
    let terrainPreviewLine = startLine;

    while (true) {
      cur.skipTrivia();
      if (cur.eof) {
        throw new ParseError(`unterminated ${head} block (missing '}') at line ${cur.line}`, cur.line);
      }
      if (cur.peek() === "}") {
        cur.pos++;
        break;
      }
      const fieldLine = cur.line;
      const key = cur.readIdent();
      if (!key) {
        throw new ParseError(`expected field name at line ${fieldLine}`, fieldLine);
      }
      cur.skipTrivia();
      cur.expect(":");
      cur.skipTrivia();

      if (seen.has(key)) {
        throw new ParseError(`duplicate ${head} field '${key}' at line ${fieldLine}`, fieldLine);
      }

      switch (key) {
        case "id":
          id = cur.readString();
          idLine = fieldLine;
          break;
        case "name":
          name = cur.readString();
          break;
        case "version":
          version = cur.readString();
          versionLine = fieldLine;
          break;
        case "side":
          side = parseSide(cur);
          break;
        case "mc":
          mc = parseStrList(cur);
          break;
        case "caps":
          caps = parseCapsList(cur);
          break;
        case "hooks":
          hooks = parseVariantList(cur, "hooks");
          break;
        case "deps":
          deps = parseDepsList(cur);
          break;
        case "optional_deps":
          optionalDeps = parseDepsList(cur);
          optDepsLine = fieldLine;
          break;
        case "breaks":
          breaks = parseDepsList(cur);
          break;
        case "kind": {
          const variant = cur.readDotVariant();
          const parsedKind = parseKindName(variant);
          if (!parsedKind) {
            throw new ParseError(`unknown kind '.${variant}' at line ${fieldLine}`, fieldLine);
          }
          if (head !== "Mod" && parsedKind !== headKind) {
            throw new ParseError(
              `kind '.${parsedKind}' does not match heading '${head}' at line ${fieldLine}`,
              fieldLine
            );
          }
          kind = parsedKind;
          break;
        }
        case "provides":
          provides = parseStrList(cur);
          break;
        case "exports":
          exportsList = parseStrList(cur);
          break;
        case "authors":
          authors = parseStrList(cur);
          break;
        case "license":
          license = cur.readString();
          break;
        case "repo":
          repo = cur.readString();
          break;
        case "sdk":
          sdk = cur.readString();
          break;
        case "allow_caps":
          allowCaps = parseCapsList(cur);
          break;
        case "keeps_state": {
          const word = cur.readIdent();
          if (word !== "true" && word !== "false") {
            throw new ParseError(
              `invalid keeps_state value at line ${fieldLine} (expected true or false)`,
              fieldLine
            );
          }
          keepsState = word === "true";
          break;
        }
        case "has_jobs": {
          const word = cur.readIdent();
          if (word !== "true" && word !== "false") {
            throw new ParseError(
              `invalid has_jobs value at line ${fieldLine} (expected true or false)`,
              fieldLine
            );
          }
          break;
        }
        case "include_c_tags": {
          const word = cur.readIdent();
          if (word !== "true" && word !== "false") {
            throw new ParseError(
              `invalid include_c_tags value at line ${fieldLine} (expected true or false)`,
              fieldLine
            );
          }
          break;
        }
        case "terrain_preview": {
          const word = cur.readIdent();
          if (word !== "true" && word !== "false") {
            throw new ParseError(
              `invalid terrain_preview value at line ${fieldLine} (expected true or false)`,
              fieldLine
            );
          }
          terrainPreview = word === "true";
          terrainPreviewLine = fieldLine;
          break;
        }
        default:
          throw new ParseError(`unknown ${head} field '${key}' at line ${fieldLine}`, fieldLine);
      }

      seen.add(key);
      cur.consumeOptComma();
    }

    cur.skipTrivia();
    if (!cur.eof) {
      throw new ParseError(`unexpected trailing content at line ${cur.line}`, cur.line);
    }
    if (!seen.has("id") || !id) {
      throw new ParseError(`missing required field 'id' at line ${idLine}`, idLine);
    }
    if (!isSafePkgId(id)) {
      throw new ParseError(`invalid package id '${id}' at line ${idLine}`, idLine);
    }
    if (!seen.has("version") || !version) {
      throw new ParseError(`missing required field 'version' at line ${versionLine}`, versionLine);
    }
    if (hasCtrlOrWs(version)) {
      throw new ParseError(
        `invalid version at line ${versionLine} (must not contain whitespace or control characters)`,
        versionLine
      );
    }
    if (deps.length > 0 && optionalDeps.length > 0) {
      const reqIds = new Set(deps.map((d) => d.id));
      for (const opt of optionalDeps) {
        if (reqIds.has(opt.id)) {
          throw new ParseError(
            `dependency '${opt.id}' listed in both deps and optional_deps at line ${optDepsLine}`,
            optDepsLine
          );
        }
      }
    }
    if (terrainPreview && !caps.includes("Gen")) {
      throw new ParseError(
        `terrain_preview: true requires .Gen in caps at line ${terrainPreviewLine}`,
        terrainPreviewLine
      );
    }
    if (!seen.has("name")) {
      name = id;
    }

    return {
      ok: true,
      manifest: {
        kind,
        id,
        name,
        version,
        side,
        mc,
        caps,
        hooks,
        deps,
        optionalDeps,
        breaks,
        provides,
        exports: exportsList,
        authors,
        license,
        repo,
        sdk,
        allowCaps,
        keepsState,
      },
    };
  } catch (err) {
    if (err instanceof ParseError) {
      return { ok: false, error: err.message, line: err.line };
    }
    return { ok: false, error: "malformed marrow.blood", line: 1 };
  }
}

// ---------------------------------------------------------------------------
// `package.blood` policy scan (mirrors `package_blood_policy_error`)
// ---------------------------------------------------------------------------
function skipPkgString(src: string, pos: number): number {
  const n = src.length;
  let i = pos + 1;
  while (i < n) {
    const c = src.charCodeAt(i);
    if (c === 0x5c) {
      i += 2;
    } else if (c === 0x22) {
      return i + 1;
    } else {
      i++;
    }
  }
  return n;
}

/**
 * Scans a Blood `package.blood` file for privileged host access (`ffi:`,
 * `allow_ffi` not equal to `false`, or non-empty/malformed `caps:`), ignoring
 * `//` comments, string literals, and `test_caps`.
 */
export function inspectPackageBlood(src: string): PackageBloodAudit {
  const cur = new Cursor(src);
  const n = src.length;
  let depth = 0;
  let hasFfi = false;
  let hasAllowFfi = false;
  let hasPrivilegedCaps = false;
  let sawRootCaps = false;
  const privilegedCaps: string[] = [];
  const seenCaps = new Set<string>();

  while (cur.pos < n) {
    cur.skipTrivia();
    if (cur.pos >= n) break;
    const ch = src.charCodeAt(cur.pos);
    if (ch === 0x22) {
      cur.pos = skipPkgString(src, cur.pos);
    } else if (ch === 0x7b) {
      depth++;
      cur.pos++;
    } else if (ch === 0x7d) {
      if (depth > 0) depth--;
      cur.pos++;
    } else {
      const ident = cur.readIdent();
      if (!ident) {
        cur.pos++;
        continue;
      }
      cur.skipTrivia();
      if (cur.pos < n && src.charCodeAt(cur.pos) === 0x3a) {
        cur.pos++;
        cur.skipTrivia();
        if (ident === "ffi") {
          hasFfi = true;
        } else if (ident === "allow_ffi") {
          const val = cur.readIdent();
          if (val !== "false") {
            hasAllowFfi = true;
          } else {
            let check = cur.pos;
            while (check < n && (src.charCodeAt(check) === 0x20 || src.charCodeAt(check) === 0x09)) {
              check++;
            }
            if (check < n) {
              const nc = src.charCodeAt(check);
              const isComment = nc === 0x2f && check + 1 < n && src.charCodeAt(check + 1) === 0x2f;
              const isEnd =
                nc === 0x2c ||
                nc === 0x7d ||
                nc === 0x0d ||
                nc === 0x0a ||
                isComment ||
                isIdentStart(nc);
              if (!isEnd) hasAllowFfi = true;
            }
          }
        } else if (ident === "caps") {
          if (cur.pos >= n || src.charCodeAt(cur.pos) !== 0x5b) {
            hasPrivilegedCaps = true;
          } else {
            cur.pos++;
            cur.skipTrivia();
            if (cur.pos < n && src.charCodeAt(cur.pos) === 0x5d) {
              cur.pos++;
              if (depth === 1) sawRootCaps = true;
            } else {
              hasPrivilegedCaps = true;
              if (depth === 1) sawRootCaps = true;
              while (cur.pos < n && src.charCodeAt(cur.pos) !== 0x5d) {
                cur.skipTrivia();
                if (cur.pos >= n || src.charCodeAt(cur.pos) === 0x5d) break;
                if (src.charCodeAt(cur.pos) === 0x2e) {
                  cur.pos++;
                  const capName = cur.readIdent();
                  if (capName && !seenCaps.has(capName)) {
                    seenCaps.add(capName);
                    privilegedCaps.push(capName);
                  }
                } else if (src.charCodeAt(cur.pos) === 0x22) {
                  cur.pos = skipPkgString(src, cur.pos);
                } else {
                  const tok = cur.readIdent();
                  if (tok && !seenCaps.has(tok)) {
                    seenCaps.add(tok);
                    privilegedCaps.push(tok);
                  } else if (!tok) {
                    cur.pos++;
                  }
                }
                cur.consumeOptComma();
              }
              if (cur.pos < n && src.charCodeAt(cur.pos) === 0x5d) cur.pos++;
            }
          }
        }
      }
    }
  }

  const reasons: string[] = [];
  if (hasPrivilegedCaps) {
    reasons.push(
      privilegedCaps.length > 0
        ? `declares non-empty Blood caps (${privilegedCaps.map((c) => `.${c}`).join(", ")})`
        : "declares non-empty or malformed Blood caps"
    );
  }
  if (hasFfi) reasons.push("declares ffi");
  if (hasAllowFfi) reasons.push("declares allow_ffi: true");

  const missingRootCaps = !sawRootCaps;
  const warnings: string[] = [];
  if (missingRootCaps) {
    warnings.push("is missing root caps: [] (marrow pack requires caps: [])");
  }

  return {
    hasFfi,
    hasAllowFfi,
    hasPrivilegedCaps,
    privilegedCaps,
    missingRootCaps,
    needsPcAccess: hasFfi || hasAllowFfi || hasPrivilegedCaps,
    reasons,
    warnings,
  };
}

// ---------------------------------------------------------------------------
// Bounded ZIP extraction (stored + deflate-raw via DecompressionStream)
// ---------------------------------------------------------------------------
interface ZipEntryRef {
  name: string;
  method: number;
  crc32: number;
  compSize: number;
  uncompSize: number;
  dataOff: number;
}

async function inflateRawBounded(
  comp: Uint8Array,
  expectedSize: number,
  maxBytes: number,
  label: string
): Promise<Uint8Array> {
  if (typeof DecompressionStream !== "function") {
    throw new Error("This browser does not support DecompressionStream for compressed .marrow files.");
  }
  const copy = new Uint8Array(comp.byteLength);
  copy.set(comp);

  const ds = new DecompressionStream("deflate-raw");
  const writer = ds.writable.getWriter();
  let writeError: unknown = null;
  const writeDone = (async () => {
    try {
      await writer.write(copy);
      await writer.close();
    } catch (err) {
      writeError = err;
    }
  })();

  const reader = ds.readable.getReader();
  const chunks: Uint8Array[] = [];
  const ratioCap = comp.byteLength * MAX_ARCHIVE_RATIO;
  const hardLimit = Math.min(maxBytes, expectedSize, ratioCap);
  let total = 0;
  let cancelledForLimit = false;

  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      if (!value || value.byteLength === 0) continue;
      total += value.byteLength;
      if (total > maxBytes) {
        cancelledForLimit = true;
        await reader.cancel().catch(() => {});
        throw new Error(`${label} exceeds the ${Math.floor(maxBytes / 1024)} KiB uncompressed limit.`);
      }
      if (total > ratioCap) {
        cancelledForLimit = true;
        await reader.cancel().catch(() => {});
        throw new Error(`${label} exceeds the ${MAX_ARCHIVE_RATIO}x expansion ratio limit.`);
      }
      if (total > hardLimit) {
        cancelledForLimit = true;
        await reader.cancel().catch(() => {});
        throw new Error(`${label} expanded past its declared size (${expectedSize} bytes).`);
      }
      chunks.push(value);
    }
  } catch (err) {
    await writeDone;
    if (cancelledForLimit && err instanceof Error) throw err;
    throw new Error(`Could not decompress ${label}: corrupt deflate data.`);
  }

  await writeDone;
  if (writeError !== null) {
    throw new Error(`Could not decompress ${label}: corrupt deflate data.`);
  }
  if (total !== expectedSize) {
    throw new Error(`${label} size mismatch (expected ${expectedSize} bytes, got ${total}).`);
  }

  const out = new Uint8Array(total);
  let off = 0;
  for (const chunk of chunks) {
    out.set(chunk, off);
    off += chunk.byteLength;
  }
  return out;
}

async function readTextEntry(buf: Uint8Array, entry: ZipEntryRef, maxBytes: number): Promise<string> {
  if (entry.uncompSize > maxBytes) {
    throw new Error(`${entry.name} exceeds the ${Math.floor(maxBytes / 1024)} KiB limit.`);
  }
  const comp = buf.subarray(entry.dataOff, entry.dataOff + entry.compSize);
  let raw: Uint8Array;
  if (entry.method === ZIP_METHOD_STORED) {
    raw = comp;
  } else {
    if (entry.compSize > maxBytes * 2) {
      throw new Error(`${entry.name} compressed payload is unexpectedly large.`);
    }
    raw = await inflateRawBounded(comp, entry.uncompSize, maxBytes, entry.name);
  }
  if (crc32(raw) !== entry.crc32) {
    throw new Error(`${entry.name} failed its CRC-32 integrity check.`);
  }
  try {
    return new TextDecoder("utf-8", { fatal: true }).decode(raw);
  } catch {
    throw new Error(`${entry.name} is not valid UTF-8.`);
  }
}

function failArchive(error: string, size: number, entries = 0): InspectedMarrowArchive {
  return { ok: false, error, blake3: "", size, entries };
}

/**
 * Safely validates a dropped `.marrow` ZIP archive, parses its root
 * `marrow.blood`, audits any `package.blood` files for privileged access, and
 * returns the archive's BLAKE3-256 digest and derived permissions.
 */
export async function inspectMarrowArchive(buf: Uint8Array): Promise<InspectedMarrowArchive> {
  const size = buf.byteLength;
  if (size < 22) {
    return failArchive("File is too small to be a .marrow archive.", size);
  }
  if (size > MAX_ARCHIVE_BYTES) {
    return failArchive("Archive exceeds the 64 MiB code layer limit.", size);
  }

  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  let eocd = -1;
  const minOff = Math.max(0, size - 65557);
  for (let i = size - 22; i >= minOff; i--) {
    if (dv.getUint32(i, true) === ZIP_SIG_EOCD) {
      const commentLen = dv.getUint16(i + 20, true);
      if (i + 22 + commentLen === size) {
        eocd = i;
        break;
      }
    }
  }
  if (eocd < 0) {
    return failArchive("Not a valid ZIP / .marrow archive. Run `marrow pack` first.", size);
  }

  const diskNo = dv.getUint16(eocd + 4, true);
  const cdDisk = dv.getUint16(eocd + 6, true);
  const diskEntries = dv.getUint16(eocd + 8, true);
  const count = dv.getUint16(eocd + 10, true);
  const cdSize = dv.getUint32(eocd + 12, true);
  const cdOff = dv.getUint32(eocd + 16, true);

  if (diskNo !== 0 || cdDisk !== 0 || diskEntries !== count) {
    return failArchive("Multi-disk ZIP archives are not supported.", size);
  }
  if (count === ZIP64_SENTINEL_U16 || cdSize === ZIP64_SENTINEL_U32 || cdOff === ZIP64_SENTINEL_U32) {
    return failArchive("ZIP64 archives are not supported for .marrow files.", size);
  }
  if (count > MAX_ARCHIVE_ENTRIES) {
    return failArchive(`Too many archive entries (${count} > ${MAX_ARCHIVE_ENTRIES}).`, size, count);
  }
  if (cdOff > eocd || cdSize > eocd - cdOff) {
    return failArchive("Corrupt archive central directory offset.", size, count);
  }

  const dec = new TextDecoder("utf-8", { fatal: true });
  const seenEntries = new Set<string>();
  const seenParents = new Set<string>();
  const fileKeys: string[] = [];
  const spans: { start: number; end: number }[] = [];
  let manifestEntry: ZipEntryRef | null = null;
  const packageEntries: ZipEntryRef[] = [];
  let totalUncomp = 0;
  let pos = cdOff;
  const cdEnd = cdOff + cdSize;

  for (let i = 0; i < count; i++) {
    if (pos + ZIP_CD_HDR_LEN > cdEnd || dv.getUint32(pos, true) !== ZIP_SIG_CD) {
      return failArchive("Corrupt archive central directory header.", size, i);
    }
    const flags = dv.getUint16(pos + 8, true);
    const method = dv.getUint16(pos + 10, true);
    const entryCrc = dv.getUint32(pos + 16, true);
    const compSize = dv.getUint32(pos + 20, true);
    const uncompSize = dv.getUint32(pos + 24, true);
    const nameLen = dv.getUint16(pos + 28, true);
    const extraLen = dv.getUint16(pos + 30, true);
    const commentLen = dv.getUint16(pos + 32, true);
    const extAttrs = dv.getUint32(pos + 38, true);
    const localHdrOff = dv.getUint32(pos + 42, true);

    const recLen = ZIP_CD_HDR_LEN + nameLen + extraLen + commentLen;
    if (pos + recLen > cdEnd) {
      return failArchive("Truncated archive central directory entry.", size, i);
    }
    if ((flags & ZIP_FLAG_UNSUPPORTED_MASK) !== 0) {
      return failArchive("Encrypted or unsupported ZIP entries are not allowed.", size, count);
    }
    if (method !== ZIP_METHOD_STORED && method !== ZIP_METHOD_DEFLATE) {
      return failArchive(`Unsupported ZIP compression method (${method}).`, size, count);
    }
    if (
      compSize === ZIP64_SENTINEL_U32 ||
      uncompSize === ZIP64_SENTINEL_U32 ||
      localHdrOff === ZIP64_SENTINEL_U32
    ) {
      return failArchive("ZIP64 entries are not supported for .marrow files.", size, count);
    }

    const cdNameBytes = buf.subarray(pos + ZIP_CD_HDR_LEN, pos + ZIP_CD_HDR_LEN + nameLen);
    let name = "";
    try {
      name = dec.decode(cdNameBytes);
    } catch {
      return failArchive("Archive contains a non-UTF-8 filename.", size, i);
    }

    const isDir = name.endsWith("/");
    const unixMode = (extAttrs >>> 16) & UNIX_MODE_MASK;
    if (unixMode === UNIX_MODE_SYMLINK) {
      return failArchive(`Symlink entry "${name}" is not allowed in .marrow archives.`, size, count);
    }
    if (unixMode !== 0 && unixMode !== (isDir ? UNIX_MODE_DIR : UNIX_MODE_REG)) {
      return failArchive(`Special file entry "${name}" is not allowed in .marrow archives.`, size, count);
    }
    if (!isSafeArchivePath(name, isDir)) {
      return failArchive(`Unsafe path inside archive: "${name}".`, size, count);
    }
    if (!isDir && hasForbiddenBinaryExt(name)) {
      return failArchive(`Blocked binary file "${name}". Marrow mods are source-only.`, size, count);
    }

    if (isDir) {
      if (compSize !== 0 || uncompSize !== 0) {
        return failArchive(`Directory entry "${name}" must have zero size.`, size, count);
      }
    } else if (method === ZIP_METHOD_STORED && compSize !== uncompSize) {
      return failArchive(`Stored entry "${name}" has mismatched sizes.`, size, count);
    }
    if (uncompSize > 0 && (compSize === 0 || uncompSize > compSize * MAX_ARCHIVE_RATIO)) {
      return failArchive(
        `Entry "${name}" exceeds the ${MAX_ARCHIVE_RATIO}x ZIP expansion ratio limit.`,
        size,
        count
      );
    }
    totalUncomp += uncompSize;
    if (totalUncomp > MAX_ARCHIVE_BYTES) {
      return failArchive("Archive total uncompressed size exceeds the 64 MiB limit.", size, count);
    }

    const norm = (isDir ? name.slice(0, -1) : name).toLowerCase();
    if (seenEntries.has(norm)) {
      return failArchive(`Duplicate entry inside archive: "${name}".`, size, count);
    }
    seenEntries.add(norm);
    for (let s = norm.indexOf("/"); s >= 0; s = norm.indexOf("/", s + 1)) {
      seenParents.add(norm.slice(0, s));
    }
    if (!isDir) fileKeys.push(norm);

    // Validate Local File Header parity and payload bounds.
    if (localHdrOff > cdOff || cdOff - localHdrOff < ZIP_LOCAL_HDR_LEN) {
      return failArchive(`Corrupt local header offset for "${name}".`, size, count);
    }
    if (dv.getUint32(localHdrOff, true) !== ZIP_SIG_LOCAL) {
      return failArchive(`Corrupt local file header for "${name}".`, size, count);
    }
    const lFlags = dv.getUint16(localHdrOff + 6, true);
    const lMethod = dv.getUint16(localHdrOff + 8, true);
    const lCrc = dv.getUint32(localHdrOff + 14, true);
    const lComp = dv.getUint32(localHdrOff + 18, true);
    const lUncomp = dv.getUint32(localHdrOff + 22, true);
    const lNameLen = dv.getUint16(localHdrOff + 26, true);
    const lExtraLen = dv.getUint16(localHdrOff + 28, true);

    if ((lFlags & ZIP_FLAG_UNSUPPORTED_MASK) !== 0) {
      return failArchive(`Encrypted or unsupported local header for "${name}".`, size, count);
    }
    if ((lFlags & ZIP_FLAG_DATA_DESC) !== (flags & ZIP_FLAG_DATA_DESC) || lMethod !== method) {
      return failArchive(`Local header disagrees with central directory for "${name}".`, size, count);
    }
    if (lComp === ZIP64_SENTINEL_U32 || lUncomp === ZIP64_SENTINEL_U32) {
      return failArchive("ZIP64 entries are not supported for .marrow files.", size, count);
    }
    const matchesCd = lCrc === entryCrc && lComp === compSize && lUncomp === uncompSize;
    const hasDataDesc = (flags & ZIP_FLAG_DATA_DESC) !== 0;
    const zeroed = lCrc === 0 && lComp === 0 && lUncomp === 0;
    if (hasDataDesc ? !zeroed && !matchesCd : !matchesCd) {
      return failArchive(`Local header size or CRC mismatch for "${name}".`, size, count);
    }
    const varLen = lNameLen + lExtraLen;
    if (varLen > cdOff - localHdrOff - ZIP_LOCAL_HDR_LEN || lNameLen !== nameLen) {
      return failArchive(`Local header filename mismatch for "${name}".`, size, count);
    }
    const lNameBytes = buf.subarray(
      localHdrOff + ZIP_LOCAL_HDR_LEN,
      localHdrOff + ZIP_LOCAL_HDR_LEN + lNameLen
    );
    if (!bytesEqual(lNameBytes, cdNameBytes)) {
      return failArchive(`Local header filename mismatch for "${name}".`, size, count);
    }
    const dataOff = localHdrOff + ZIP_LOCAL_HDR_LEN + varLen;
    if (compSize > cdOff - dataOff) {
      return failArchive(`Truncated entry payload for "${name}".`, size, count);
    }
    spans.push({ start: localHdrOff, end: dataOff + compSize });

    if (!isDir) {
      const ref: ZipEntryRef = { name, method, crc32: entryCrc, compSize, uncompSize, dataOff };
      if (name === "marrow.blood") {
        manifestEntry = ref;
      } else {
        const base = norm.slice(norm.lastIndexOf("/") + 1);
        if (base === "package.blood") {
          packageEntries.push(ref);
        }
      }
    }

    pos += recLen;
  }

  for (const fk of fileKeys) {
    if (seenParents.has(fk)) {
      return failArchive(`File and directory path collision on "${fk}".`, size, count);
    }
  }

  if (spans.length > 0) {
    spans.sort((a, b) => a.start - b.start);
    if (spans[0].start !== 0) {
      return failArchive("Archive has unexpected leading bytes before the first ZIP entry.", size, count);
    }
    let prevEnd = spans[0].end;
    for (let i = 1; i < spans.length; i++) {
      if (spans[i].start < prevEnd) {
        return failArchive("Archive contains overlapping ZIP entries.", size, count);
      }
      prevEnd = spans[i].end;
    }
  }

  if (!manifestEntry) {
    return failArchive("Missing root marrow.blood. Run `marrow pack` on your mod folder.", size, count);
  }
  if (packageEntries.length > MAX_PACKAGE_BLOOD_FILES) {
    return failArchive(
      `Archive contains too many package.blood files (${packageEntries.length} > ${MAX_PACKAGE_BLOOD_FILES}).`,
      size,
      count
    );
  }

  let manifestSrc: string;
  try {
    manifestSrc = await readTextEntry(buf, manifestEntry, MAX_MANIFEST_BYTES);
  } catch (err) {
    const msg = err instanceof Error ? err.message : "Could not read marrow.blood.";
    return failArchive(msg, size, count);
  }

  const parsed = parseMarrowManifest(manifestSrc);
  if (!parsed.ok) {
    return failArchive(`Invalid marrow.blood: ${parsed.error}.`, size, count);
  }

  const { manifest } = parsed;
  const pcAccessReasons: string[] = [];
  const warnings: string[] = [];

  const declaredHostCaps = manifest.caps.filter((c) => isHostCap(c));
  if (declaredHostCaps.length > 0) {
    pcAccessReasons.push(
      `marrow.blood requests host capabilities (${declaredHostCaps.map((c) => `.${c}`).join(", ")}).`
    );
  }

  for (const pkgEntry of packageEntries) {
    let pkgSrc: string;
    try {
      pkgSrc = await readTextEntry(buf, pkgEntry, MAX_MANIFEST_BYTES);
    } catch (err) {
      const msg = err instanceof Error ? err.message : `Could not read ${pkgEntry.name}.`;
      return failArchive(msg, size, count);
    }
    const audit = inspectPackageBlood(pkgSrc);
    for (const reason of audit.reasons) {
      pcAccessReasons.push(`${pkgEntry.name} ${reason}.`);
    }
    for (const warn of audit.warnings) {
      warnings.push(`${pkgEntry.name} ${warn}.`);
    }
  }

  if (manifest.kind === "Pack") {
    warnings.push("marrow.blood is a Pack manifest. Use the Pack tab to submit a modpack.");
  }
  if (manifest.allowCaps.length > 0) {
    warnings.push("marrow.blood sets allow_caps, which registry validation rejects on mod entries.");
  }
  if (!REGISTRY_ID_RE.test(manifest.id)) {
    warnings.push(
      `Manifest id "${manifest.id}" does not match registry format (lowercase letters, digits, and hyphens, 2 to 63 chars, starting with a letter).`
    );
  }
  if (manifest.mc.length === 0) {
    warnings.push("marrow.blood does not list any Minecraft versions in mc.");
  }

  const needsPcAccess = hasHostCaps(manifest.caps) || pcAccessReasons.length > 0;
  const permissions = derivePermissionsFromCaps(manifest.caps);

  return {
    ok: true,
    blake3: blake3Hex(buf),
    size,
    entries: count,
    manifest,
    permissions,
    needsPcAccess,
    pcAccessReasons,
    warnings,
  };
}
