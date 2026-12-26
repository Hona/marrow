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

export const MAX_CONTENT_MCNT_BYTES = 16 * 1024 * 1024;
export const MAX_TOTAL_CONTENT_MCNT_BYTES = 32 * 1024 * 1024;
const MAX_CONTENT_MCNT_STR_POOL_BYTES = 8 * 1024 * 1024;
const MCNT_MAGIC = 0x4d434e54;
const MCNT_VERSION = 1;
const MCNT_FLAG_BLAKE3 = 1;
const MCNT_FLAG_EXT_DIR = 1 << 16;
const MCNT_FLAGS_KNOWN_MASK = 0x0001ffff;
const MCNT_HEADER_BYTES = 64;
const MCNT_DIR_ENTRY_BYTES = 16;
const MCNT_TABLE_COUNT = 16;
export const MCNT_HEADER_AND_DIR_BYTES = 320;
const MCNT_MAX_TOTAL_RECORDS = 65536;
const MEXT_MAGIC = 0x5458454d;
const MEXT_VERSION = 1;
const MEXT_MAX_ENTRIES = 256;
const MCNT_TABLE_NAMES = [
  "block", "item", "fluid", "chemical", "entity", "enchantment", "effect", "damage_type",
  "sound", "particle", "biome", "dimension", "creative_tab", "keybind", "advancement", "state_prop",
] as const;
const MCNT_TABLE_STRIDES = [48, 88, 56, 48, 56, 40, 32, 32, 40, 40, 64, 48, 32, 32, 56, 32] as const;
const MCNT_TABLE_MAX_RECORDS = [
  16384, 16384, 4096, 16384, 4096, 16384, 16384, 16384,
  16384, 16384, 4096, 256, 256, 256, 16384, 16384,
] as const;
const MCNT_DIR_SLOT_FLAGS = [
  1 << 1, 1 << 2, 1 << 4, 1 << 6, 1 << 5, 1 << 8, 1 << 10, 1 << 13,
  1 << 15, 1 << 14, 1 << 12, 1 << 11, 1 << 9, 1 << 16, 1 << 7, 1 << 3,
] as const;
const MCNT_KNOWN_MEXT_TAGS = new Set<number>([
  0x5645474d, 0x4745534d, 0x4a52504d, 0x3254494d, 0x4d41494d, 0x4c4b534d,
  0x544d534d, 0x4e54424d, 0x5041424d, 0x5054424d, 0x544f504d, 0x584e454d,
  0x4e50534d, 0x424d5a4d, 0x3258424d, 0x494f504d, 0x5250564d, 0x4c42564d,
]);
const CONTENT_MCNT_SUBMOD_RE = /^mods\/([^/\\.][^/\\]*)\/content\.mcnt$/;

export interface ContentMcntSummary {
  entry: string;
  bytes: number;
  blake3: string;
  flags: number;
  coreRecords: number;
  hasExtensions: boolean;
  tableCounts: Record<string, number>;
}

export function hasMcntExt(name: string): boolean {
  return name.replace(/[. ]+$/, "").toLowerCase().endsWith(".mcnt");
}

export function isAllowedContentMcntPath(name: string): boolean {
  return name === "content.mcnt" || CONTENT_MCNT_SUBMOD_RE.test(name);
}

/**
 * Statically validates an `MCNT` v1 data-only `content.mcnt` envelope, directory,
 * `MEXT` tag allowlist, and embedded BLAKE3-256 digest without executing code.
 * Full per-record, namespace, and canonical round-trip validation runs in `marrow fuse`.
 */
export function scanMcntBinary(
  buf: Uint8Array,
  entry = "content.mcnt"
): { errs: string[]; summary?: ContentMcntSummary } {
  if (buf.length > MAX_CONTENT_MCNT_BYTES) {
    return { errs: [`${entry} exceeds maximum size (${buf.length} > ${MAX_CONTENT_MCNT_BYTES} bytes)`] };
  }
  if (buf.length < MCNT_HEADER_AND_DIR_BYTES) {
    return { errs: [`${entry} truncated: ${buf.length} bytes (need at least ${MCNT_HEADER_AND_DIR_BYTES})`] };
  }
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  if (dv.getUint32(0, true) !== MCNT_MAGIC) {
    return { errs: [`${entry} bad magic (expected MCNT / 0x4D434E54)`] };
  }
  const ver = dv.getUint32(4, true);
  if (ver !== MCNT_VERSION) {
    return { errs: [`${entry} unsupported MCNT version ${ver} (expected ${MCNT_VERSION})`] };
  }
  const flags = dv.getUint32(8, true);
  if ((flags & MCNT_FLAG_BLAKE3) === 0) {
    return { errs: [`${entry} missing required BLAKE3 digest flag`] };
  }
  if ((flags & ~MCNT_FLAGS_KNOWN_MASK) !== 0) {
    const unk = (flags & ~MCNT_FLAGS_KNOWN_MASK) >>> 0;
    return { errs: [`${entry} contains unknown header flag bits 0x${unk.toString(16).padStart(8, "0")}`] };
  }
  const tableCount = dv.getUint32(12, true);
  if (tableCount !== MCNT_TABLE_COUNT) {
    return { errs: [`${entry} invalid table_count ${tableCount} (expected ${MCNT_TABLE_COUNT})`] };
  }
  const totalBig = dv.getBigUint64(16, true);
  if (totalBig < BigInt(MCNT_HEADER_AND_DIR_BYTES)) {
    return { errs: [`${entry} invalid total_bytes ${totalBig.toString()}`] };
  }
  if (totalBig > BigInt(buf.length)) {
    return { errs: [`${entry} truncated: header declares ${totalBig.toString()} bytes, got ${buf.length}`] };
  }
  if (totalBig !== BigInt(buf.length)) {
    return { errs: [`${entry} trailing bytes: header declares ${totalBig.toString()} bytes, got ${buf.length}`] };
  }
  const total = Number(totalBig);
  const poolOff = dv.getUint32(24, true);
  const poolLen = dv.getUint32(28, true);
  if (poolLen > MAX_CONTENT_MCNT_STR_POOL_BYTES) {
    return { errs: [`${entry} string pool exceeds ${MAX_CONTENT_MCNT_STR_POOL_BYTES} bytes (${poolLen})`] };
  }
  const ranges: Array<[number, number]> = [];
  if (poolLen === 0) {
    if (poolOff !== 0) return { errs: [`${entry} empty string pool must have offset 0`] };
  } else {
    if (poolOff < MCNT_HEADER_AND_DIR_BYTES || (poolOff & 7) !== 0 || poolOff > total || poolLen > total - poolOff) {
      return { errs: [`${entry} string pool offset/length is unaligned or out of bounds`] };
    }
    ranges.push([poolOff, poolOff + poolLen]);
  }

  let coreRecords = 0;
  const tableCounts: Record<string, number> = {};
  for (let t = 0; t < MCNT_TABLE_COUNT; t++) {
    const base = MCNT_HEADER_BYTES + t * MCNT_DIR_ENTRY_BYTES;
    const off = dv.getUint32(base, true);
    const cnt = dv.getUint32(base + 4, true);
    const stride = dv.getUint32(base + 8, true);
    const extOff = dv.getUint32(base + 12, true);
    const tname = MCNT_TABLE_NAMES[t];
    if (stride !== MCNT_TABLE_STRIDES[t]) {
      return { errs: [`${entry} table '${tname}' has invalid stride ${stride} (expected ${MCNT_TABLE_STRIDES[t]})`] };
    }
    if (cnt > MCNT_TABLE_MAX_RECORDS[t]) {
      return { errs: [`${entry} table '${tname}' count ${cnt} exceeds limit ${MCNT_TABLE_MAX_RECORDS[t]}`] };
    }
    if (cnt === 0) {
      if (off !== 0) return { errs: [`${entry} empty table '${tname}' must have offset 0`] };
    } else {
      if (off < MCNT_HEADER_AND_DIR_BYTES || (off & 7) !== 0 || off > total || cnt > Math.floor((total - off) / stride)) {
        return { errs: [`${entry} table '${tname}' offset/count is unaligned or out of bounds`] };
      }
      const end = off + cnt * stride;
      for (const [rs, re] of ranges) {
        if (off < re && rs < end) return { errs: [`${entry} table '${tname}' overlaps another section`] };
      }
      ranges.push([off, end]);
      tableCounts[tname] = cnt;
    }
    const bit = MCNT_DIR_SLOT_FLAGS[t];
    if ((flags & bit) === 0) {
      if (extOff !== 0) return { errs: [`${entry} directory slot ${t} has non-zero ext_off while flag is clear`] };
    } else if (extOff < MCNT_HEADER_AND_DIR_BYTES || (extOff & 7) !== 0 || extOff >= total) {
      return { errs: [`${entry} directory slot ${t} has invalid or unaligned ext_off`] };
    }
    coreRecords += cnt;
  }
  if (coreRecords > MCNT_MAX_TOTAL_RECORDS) {
    return { errs: [`${entry} core record count ${coreRecords} exceeds limit ${MCNT_MAX_TOTAL_RECORDS}`] };
  }

  if ((flags & MCNT_FLAG_EXT_DIR) !== 0) {
    const moff = dv.getUint32(MCNT_HEADER_BYTES + 13 * MCNT_DIR_ENTRY_BYTES + 12, true);
    if (16 > total - moff || dv.getUint32(moff, true) !== MEXT_MAGIC) {
      return { errs: [`${entry} has invalid or truncated MEXT directory header`] };
    }
    const mver = dv.getUint16(moff + 4, true);
    const mcnt = dv.getUint16(moff + 6, true);
    const nextOff = dv.getUint32(moff + 8, true);
    const mrsv = dv.getUint32(moff + 12, true);
    if (mver !== MEXT_VERSION || mrsv !== 0 || nextOff !== 0) {
      return { errs: [`${entry} has unsupported, chained, or malformed MEXT directory header`] };
    }
    if (mcnt === 0 || mcnt > MEXT_MAX_ENTRIES || mcnt > Math.floor((total - moff - 16) / 16)) {
      return { errs: [`${entry} MEXT entry count ${mcnt} is empty or out of bounds`] };
    }
    for (let i = 0; i < mcnt; i++) {
      const at = moff + 16 + i * 16;
      const tag = dv.getUint32(at, true);
      const eOff = dv.getUint32(at + 4, true);
      const eLen = dv.getUint32(at + 8, true);
      const eFlags = dv.getUint16(at + 14, true);
      if (!MCNT_KNOWN_MEXT_TAGS.has(tag)) {
        return { errs: [`${entry} contains unknown MEXT extension chunk 0x${tag.toString(16).padStart(8, "0")}`] };
      }
      if (eFlags !== 0) {
        return { errs: [`${entry} MEXT chunk 0x${tag.toString(16).padStart(8, "0")} has unsupported flags ${eFlags}`] };
      }
      if (eLen < 16 || eOff < MCNT_HEADER_AND_DIR_BYTES || (eOff & 7) !== 0 || eOff > total || eLen > total - eOff) {
        return { errs: [`${entry} MEXT chunk 0x${tag.toString(16).padStart(8, "0")} is out of bounds or unaligned`] };
      }
    }
  }

  let wantDigest = "";
  for (let i = 32; i < 64; i++) wantDigest += buf[i].toString(16).padStart(2, "0");
  const digestInput = new Uint8Array(total - 32);
  digestInput.set(buf.subarray(0, 32), 0);
  digestInput.set(buf.subarray(64, total), 32);
  const gotDigest = blake3Hex(digestInput);
  if (gotDigest !== wantDigest) {
    return { errs: [`${entry} BLAKE3-256 digest mismatch (expected ${wantDigest}, got ${gotDigest})`] };
  }

  return {
    errs: [],
    summary: {
      entry,
      bytes: total,
      blake3: blake3Hex(buf),
      flags,
      coreRecords,
      hasExtensions: (flags & ~MCNT_FLAG_BLAKE3) !== 0,
      tableCounts,
    },
  };
}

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
      contentMcnt?: ContentMcntSummary[];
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

function parseBool(cur: Cursor, key: string, fieldLine: number): boolean {
  const word = cur.readIdent();
  if (word !== "true" && word !== "false") {
    throw new ParseError(
      `invalid ${key} value at line ${fieldLine} (expected true or false)`,
      fieldLine
    );
  }
  return word === "true";
}

// Mirrors packages/core/manifest/parser.blood, archive.blood, client_cfg.blood, commands.blood, and keybinds.blood.
const VALID_MANIFEST_BADGES = new Set(["library", "deprecated", "modpack"]);
const MCFG_MAX_KEYS_PER_MOD = 1024;
const MCFG_MAX_KEY_BYTES = 1024;
const MCFG_MAX_KEY_DEPTH = 64;
const MCFG_MOD_ID_RE = /^[a-z0-9_-]{1,64}$/;
const MCFG_WINDOWS_RESERVED = new Set([
  "con", "prn", "aux", "nul",
  "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
  "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9",
]);
const MCFG_SHARED_EPHEMERAL_KEYS = new Set([
  "jei.open_category",
  "jei.show_recipes",
  "jei.show_uses",
  "jei.search",
]);
const MCFG_JEI_EPHEMERAL_KEYS = new Set([
  "open_category",
  "show_recipes",
  "show_uses",
  "search",
]);
const UTF8_ENCODER = new TextEncoder();

const MCMD_MAX_NODES = 2048;
const MCMD_MAX_DEPTH = 16;
const MCMD_MAX_ALIASES = 16;
const MCMD_MAX_SUGGESTIONS = 128;
const MCMD_TOKEN_RE = /^[a-zA-Z0-9_.:-]{1,128}$/;
const COMMAND_ARG_KINDS = new Map<string, string>([
  ["Bool", "Bool"],
  ["Int", "Int"],
  ["Long", "Long"],
  ["Float", "Float"],
  ["Double", "Double"],
  ["Word", "Word"],
  ["String", "String"],
  ["Quoted", "String"],
  ["Greedy", "Greedy"],
  ["Ident", "Ident"],
  ["BlockPos", "BlockPos"],
  ["Vec3", "Vec3"],
  ["Player", "Player"],
  ["Players", "Players"],
  ["Entity", "Entity"],
  ["Entities", "Entities"],
  ["Selector", "Entities"],
  ["Uuid", "Uuid"],
]);
const COMMAND_SUGGEST_SOURCES = new Set(["Items", "Entities", "Players", "Blocks"]);
const U64_MAX = 0xffff_ffff_ffff_ffffn;
const U32_MAX = 0xffff_ffffn;
const I64_MAX = 9223372036854775807n;
const I64_MIN_ABS = 9223372036854775808n;
const I64_DIV10 = 922337203685477580n;

function isValidMcfgModId(modId: string): boolean {
  return modId !== "marrow" && MCFG_MOD_ID_RE.test(modId) && !MCFG_WINDOWS_RESERVED.has(modId);
}

function isValidClientCfgKey(key: string): boolean {
  const raw = UTF8_ENCODER.encode(key);
  const n = raw.length;
  if (n === 0 || n > MCFG_MAX_KEY_BYTES) return false;
  if (n >= 2 && raw[0] === 0x5f && raw[1] === 0x5f) return false;
  if (MCFG_SHARED_EPHEMERAL_KEYS.has(key)) return false;
  if (raw[0] === 0x2e || raw[n - 1] === 0x2e) return false;
  let prevDot = false;
  let depth = 1;
  for (let i = 0; i < n; i++) {
    const c = raw[i];
    if (c <= 0x20 || c === 0x7f) return false;
    if (c === 0xef && i + 2 < n && raw[i + 1] === 0xbb && raw[i + 2] === 0xbf) return false;
    if (
      c === 0x3d || // =
      c === 0x3a || // :
      c === 0x22 || // "
      c === 0x5b || // [
      c === 0x5d || // ]
      c === 0x5c || // \
      c === 0x23 || // #
      c === 0x3b    // ;
    ) {
      return false;
    }
    if (c === 0x2f && i + 1 < n && raw[i + 1] === 0x2f) return false;
    if (c === 0x2e) {
      if (prevDot) return false;
      depth++;
      if (depth > MCFG_MAX_KEY_DEPTH) return false;
      prevDot = true;
    } else {
      prevDot = false;
    }
  }
  return true;
}

function isValidClientCfgKeyForMod(modId: string, key: string): boolean {
  if (!isValidClientCfgKey(key)) return false;
  if (modId === "jei" && MCFG_JEI_EPHEMERAL_KEYS.has(key)) return false;
  return true;
}

function parseClientConfig(cur: Cursor, fieldLine: number): string[] {
  const raw = parseStrList(cur);
  if (raw.length > MCFG_MAX_KEYS_PER_MOD) {
    throw new ParseError(
      `client_config exceeds maximum of ${MCFG_MAX_KEYS_PER_MOD} keys at line ${fieldLine}`,
      fieldLine
    );
  }
  const seen = new Set<string>();
  for (const k of raw) {
    if (!isValidClientCfgKey(k)) {
      throw new ParseError(
        `invalid client_config key '${k}' at line ${fieldLine} (expected unprefixed non-ephemeral .bcfg key)`,
        fieldLine
      );
    }
    if (seen.has(k)) {
      throw new ParseError(`duplicate client_config key '${k}' at line ${fieldLine}`, fieldLine);
    }
    seen.add(k);
  }
  return raw;
}

const MAX_BUILTIN_PACK_ID_BYTES = 128;
const MAX_DATA_PACKS_PER_MOD = 32;
const MAX_DATA_PACK_NAME_BYTES = 64;
const DATA_PACK_RESERVED_MOD_IDS = new Set(["file", "marrow", "minecraft"]);

function isSafeBuiltinPackId(id: string): boolean {
  const n = id.length;
  if (n === 0 || n > MAX_BUILTIN_PACK_ID_BYTES) return false;
  if (id.charCodeAt(0) === 0x2e || id.charCodeAt(n - 1) === 0x2e) return false;
  for (let i = 0; i < n; i++) {
    const c = id.charCodeAt(i);
    const ok =
      (c >= 0x61 && c <= 0x7a) ||
      (c >= 0x30 && c <= 0x39) ||
      c === 0x5f ||
      c === 0x2d ||
      c === 0x2e;
    if (!ok) return false;
    if (i > 0 && c === 0x2e && id.charCodeAt(i - 1) === 0x2e) return false;
  }
  return true;
}

function isValidDataPackName(name: string): boolean {
  if (name.length > MAX_DATA_PACK_NAME_BYTES || !isSafeBuiltinPackId(name)) return false;
  const dot = name.indexOf(".");
  const stem = dot >= 0 ? name.slice(0, dot) : name;
  return !MCFG_WINDOWS_RESERVED.has(stem);
}

function isValidDataPackModId(modId: string): boolean {
  return isSafeBuiltinPackId(modId) && !DATA_PACK_RESERVED_MOD_IDS.has(modId);
}

function parseDataPacks(cur: Cursor, fieldLine: number): string[] {
  const raw = parseStrList(cur);
  if (raw.length > MAX_DATA_PACKS_PER_MOD) {
    throw new ParseError(
      `data_packs exceeds maximum of ${MAX_DATA_PACKS_PER_MOD} entries at line ${fieldLine}`,
      fieldLine
    );
  }
  const seen = new Set<string>();
  for (const name of raw) {
    if (!isValidDataPackName(name)) {
      throw new ParseError(
        `invalid data_packs entry '${name}' at line ${fieldLine} (expected lowercase [a-z0-9_.-]+, 1..=${MAX_DATA_PACK_NAME_BYTES} bytes, no leading/trailing '.', '..', or Windows reserved name)`,
        fieldLine
      );
    }
    if (seen.has(name)) {
      throw new ParseError(`duplicate data_packs entry '${name}' at line ${fieldLine}`, fieldLine);
    }
    seen.add(name);
  }
  return raw;
}

function parseBadgesList(cur: Cursor): string[] {
  const startLine = cur.line;
  const raw = parseStrList(cur);
  for (const badge of raw) {
    if (!VALID_MANIFEST_BADGES.has(badge)) {
      throw new ParseError(
        `unknown badge '${badge}' at line ${startLine} (valid: library, deprecated, modpack)`,
        startLine
      );
    }
  }
  return raw;
}

function parseParentStruct(cur: Cursor): void {
  const pLine = cur.line;
  const head = cur.readIdent();
  if (head !== "Parent") {
    throw new ParseError(
      `unexpected parent entry '${head}' at line ${pLine} (expected Parent { ... } or quoted id)`,
      pLine
    );
  }
  cur.skipTrivia();
  cur.expect("{");
  let id = "";
  const seen = new Set<string>();
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated Parent block at line ${cur.line}`, cur.line);
    if (cur.peek() === "}") {
      cur.pos++;
      break;
    }
    const kLine = cur.line;
    const k = cur.readIdent();
    if (!k) throw new ParseError(`expected Parent field name at line ${kLine}`, kLine);
    cur.skipTrivia();
    cur.expect(":");
    cur.skipTrivia();
    if (seen.has(k)) throw new ParseError(`duplicate Parent field '${k}' at line ${kLine}`, kLine);
    if (k === "id") {
      id = cur.readString();
    } else if (k === "name" || k === "description" || k === "icon") {
      cur.readString();
    } else if (k === "badges") {
      parseBadgesList(cur);
    } else {
      throw new ParseError(
        `unknown Parent field '${k}' at line ${kLine} (valid: id, name, description, icon, badges)`,
        kLine
      );
    }
    seen.add(k);
    cur.consumeOptComma();
  }
  if (!seen.has("id") || !id) {
    throw new ParseError(`missing required Parent field 'id' at line ${pLine}`, pLine);
  }
  if (!isSafePkgId(id)) {
    throw new ParseError(`invalid parent id '${id}' at line ${pLine}`, pLine);
  }
}

function parseLinksList(cur: Cursor): void {
  cur.expect("[");
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated links list at line ${cur.line}`, cur.line);
    const ch = cur.peek();
    if (ch === "]") {
      cur.pos++;
      return;
    }
    const itemLine = cur.line;
    if (ch === "(") {
      cur.pos++;
      cur.skipTrivia();
      const lk = cur.readString();
      cur.skipTrivia();
      cur.expect(",");
      cur.skipTrivia();
      const lu = cur.readString();
      cur.consumeOptComma();
      cur.skipTrivia();
      cur.expect(")");
      if (!lk || !lu) {
        throw new ParseError(`empty link key or url at line ${itemLine}`, itemLine);
      }
    } else {
      if (ch !== "{") {
        const head = cur.readIdent();
        if (head !== "Link") {
          throw new ParseError(
            `unexpected link entry '${head}' at line ${itemLine} (expected Link { key, url } or ("key", "url"))`,
            itemLine
          );
        }
        cur.skipTrivia();
      }
      cur.expect("{");
      let lk = "";
      let lu = "";
      const seen = new Set<string>();
      while (true) {
        cur.skipTrivia();
        if (cur.eof) throw new ParseError(`unterminated Link block at line ${cur.line}`, cur.line);
        if (cur.peek() === "}") {
          cur.pos++;
          break;
        }
        const kLine = cur.line;
        const k = cur.readIdent();
        if (!k) throw new ParseError(`expected Link field name at line ${kLine}`, kLine);
        cur.skipTrivia();
        cur.expect(":");
        cur.skipTrivia();
        if (seen.has(k)) throw new ParseError(`duplicate Link field '${k}' at line ${kLine}`, kLine);
        if (k === "key") {
          lk = cur.readString();
        } else if (k === "url") {
          lu = cur.readString();
        } else {
          throw new ParseError(`unknown Link field '${k}' at line ${kLine} (valid: key, url)`, kLine);
        }
        seen.add(k);
        cur.consumeOptComma();
      }
      if (!seen.has("key") || !lk || !seen.has("url") || !lu) {
        throw new ParseError(`Link requires non-empty 'key' and 'url' at line ${itemLine}`, itemLine);
      }
    }
    cur.consumeOptComma();
  }
}

function parseCreditsList(cur: Cursor): void {
  cur.expect("[");
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated contributors list at line ${cur.line}`, cur.line);
    const ch = cur.peek();
    if (ch === "]") {
      cur.pos++;
      return;
    }
    const itemLine = cur.line;
    if (ch === '"') {
      const nm = cur.readString();
      if (!nm) throw new ParseError(`empty contributor name at line ${itemLine}`, itemLine);
    } else {
      if (ch !== "{") {
        const head = cur.readIdent();
        if (head !== "Credit") {
          throw new ParseError(
            `unexpected contributor entry '${head}' at line ${itemLine} (expected Credit { ... } or quoted name)`,
            itemLine
          );
        }
        cur.skipTrivia();
      }
      cur.expect("{");
      let nm = "";
      const seen = new Set<string>();
      while (true) {
        cur.skipTrivia();
        if (cur.eof) throw new ParseError(`unterminated Credit block at line ${cur.line}`, cur.line);
        if (cur.peek() === "}") {
          cur.pos++;
          break;
        }
        const kLine = cur.line;
        const k = cur.readIdent();
        if (!k) throw new ParseError(`expected Credit field name at line ${kLine}`, kLine);
        cur.skipTrivia();
        cur.expect(":");
        cur.skipTrivia();
        if (seen.has(k)) throw new ParseError(`duplicate Credit field '${k}' at line ${kLine}`, kLine);
        if (k === "name") {
          nm = cur.readString();
        } else if (k === "role" || k === "email" || k === "homepage") {
          cur.readString();
        } else {
          throw new ParseError(
            `unknown Credit field '${k}' at line ${kLine} (valid: name, role, email, homepage)`,
            kLine
          );
        }
        seen.add(k);
        cur.consumeOptComma();
      }
      if (!seen.has("name") || !nm) {
        throw new ParseError(`missing required Credit field 'name' at line ${itemLine}`, itemLine);
      }
    }
    cur.consumeOptComma();
  }
}

function hexNibble(code: number): number {
  if (code >= 0x30 && code <= 0x39) return code - 0x30;
  if (code >= 0x61 && code <= 0x66) return code - 0x61 + 10;
  if (code >= 0x41 && code <= 0x46) return code - 0x41 + 10;
  return -1;
}

function readU64Lit(cur: Cursor, line: number): bigint {
  const { src } = cur;
  const n = src.length;
  if (cur.pos >= n) throw new ParseError(`expected integer literal at line ${line}`, line);
  let val = 0n;
  let digits = 0;
  if (src[cur.pos] === "0" && cur.pos + 1 < n && (src[cur.pos + 1] === "x" || src[cur.pos + 1] === "X")) {
    cur.pos += 2;
    while (cur.pos < n) {
      const c = src.charCodeAt(cur.pos);
      if (c === 0x5f) {
        if (digits === 0) throw new ParseError(`invalid integer literal at line ${line}`, line);
        cur.pos++;
      } else {
        const d = hexNibble(c);
        if (d < 0) break;
        val = (val << 4n) | BigInt(d);
        if (val > U64_MAX) throw new ParseError(`integer literal overflow at line ${line}`, line);
        digits++;
        cur.pos++;
      }
    }
  } else {
    while (cur.pos < n) {
      const c = src.charCodeAt(cur.pos);
      if (c === 0x5f) {
        if (digits === 0) throw new ParseError(`invalid integer literal at line ${line}`, line);
        cur.pos++;
      } else if (c >= 0x30 && c <= 0x39) {
        val = val * 10n + BigInt(c - 0x30);
        if (val > U64_MAX) throw new ParseError(`integer literal overflow at line ${line}`, line);
        digits++;
        cur.pos++;
      } else {
        break;
      }
    }
  }
  if (digits === 0) throw new ParseError(`expected integer literal at line ${line}`, line);
  if (cur.pos < n && isIdentStart(src.charCodeAt(cur.pos))) {
    const suffix = cur.readIdent();
    if (suffix === "u32") {
      if (val > U32_MAX) throw new ParseError(`u32 literal overflow at line ${line}`, line);
    } else if (suffix !== "u64") {
      throw new ParseError(`invalid integer suffix '${suffix}' at line ${line}`, line);
    }
  }
  return val;
}

function parseCmdNumber(cur: Cursor, line: number): { iv: bigint; fv: number } {
  const { src } = cur;
  const n = src.length;
  let neg = false;
  if (cur.pos < n && src[cur.pos] === "-") {
    neg = true;
    cur.pos++;
  }
  let intPart = 0n;
  let digits = 0;
  while (cur.pos < n) {
    const c = src.charCodeAt(cur.pos);
    if (c >= 0x30 && c <= 0x39) {
      if (intPart > I64_DIV10) throw new ParseError(`number literal overflow at line ${line}`, line);
      intPart = intPart * 10n + BigInt(c - 0x30);
      digits++;
      cur.pos++;
    } else {
      break;
    }
  }
  if (digits === 0) throw new ParseError(`expected number literal at line ${line}`, line);
  let frac = 0;
  if (cur.pos < n && src[cur.pos] === ".") {
    cur.pos++;
    let scale = 0.1;
    let fdig = 0;
    while (cur.pos < n) {
      const c = src.charCodeAt(cur.pos);
      if (c >= 0x30 && c <= 0x39) {
        frac += (c - 0x30) * scale;
        scale *= 0.1;
        fdig++;
        cur.pos++;
      } else {
        break;
      }
    }
    if (fdig === 0) throw new ParseError(`expected fractional digits at line ${line}`, line);
  }
  if (neg ? intPart > I64_MIN_ABS : intPart > I64_MAX) {
    throw new ParseError(`number literal overflow at line ${line}`, line);
  }
  const iv = neg ? -intPart : intPart;
  const fvAbs = Number(intPart) + frac;
  return { iv, fv: neg ? -fvAbs : fvAbs };
}

interface ParsedCommandNode {
  parent: number;
  name: string;
  kind: string;
  permLevel: number;
  hasMin: boolean;
  hasMax: boolean;
  minI64: bigint;
  maxI64: bigint;
  minF64: number;
  maxF64: number;
  suggestionCount: number;
}

interface ParsedCommandSpec {
  side: RegistryModSide;
  explicitSide: boolean;
  aliases: string[];
  nodes: ParsedCommandNode[];
  line: number;
}

function makeCommandNode(parent: number, name: string, kind: string): ParsedCommandNode {
  return {
    parent,
    name,
    kind,
    permLevel: 0,
    hasMin: false,
    hasMax: false,
    minI64: 0n,
    maxI64: 0n,
    minF64: 0,
    maxF64: 0,
    suggestionCount: 0,
  };
}

function isReservedCommandRoot(name: string): boolean {
  return name === "mod" || name === "marrow";
}

function parseCmdChildren(
  cur: Cursor,
  parentIdx: number,
  depth: number,
  nodes: ParsedCommandNode[]
): void {
  if (depth > MCMD_MAX_DEPTH) {
    throw new ParseError(`command tree exceeds max depth ${MCMD_MAX_DEPTH} at line ${cur.line}`, cur.line);
  }
  cur.expect("[");
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated command children list at line ${cur.line}`, cur.line);
    const ch = cur.peek();
    if (ch === "]") {
      cur.pos++;
      return;
    }
    if (nodes.length >= MCMD_MAX_NODES) {
      throw new ParseError(
        `command tree exceeds max node count ${MCMD_MAX_NODES} at line ${cur.line}`,
        cur.line
      );
    }
    const itemLine = cur.line;
    if (ch === '"') {
      const nm = cur.readString();
      if (!MCMD_TOKEN_RE.test(nm)) {
        throw new ParseError(`invalid command literal '${nm}' at line ${itemLine}`, itemLine);
      }
      nodes.push(makeCommandNode(parentIdx, nm, "Literal"));
    } else {
      const head = cur.readIdent();
      if (head !== "Literal" && head !== "Arg") {
        throw new ParseError(
          `unexpected command child '${head}' at line ${itemLine} (expected Literal, Arg, or quoted literal)`,
          itemLine
        );
      }
      const isArg = head === "Arg";
      cur.skipTrivia();
      cur.expect("{");
      const myIdx = nodes.length;
      const node = makeCommandNode(parentIdx, "", isArg ? "Word" : "Literal");
      nodes.push(node);
      const seen = new Set<string>();
      while (true) {
        cur.skipTrivia();
        if (cur.eof) throw new ParseError(`unterminated ${head} block at line ${cur.line}`, cur.line);
        if (cur.peek() === "}") {
          cur.pos++;
          break;
        }
        const kLine = cur.line;
        const k = cur.readIdent();
        if (!k) throw new ParseError(`expected ${head} field name at line ${kLine}`, kLine);
        cur.skipTrivia();
        cur.expect(":");
        cur.skipTrivia();
        if (seen.has(k)) throw new ParseError(`duplicate ${head} field '${k}' at line ${kLine}`, kLine);
        if (k === "name") {
          node.name = cur.readString();
        } else if (k === "kind" && isArg) {
          const v = cur.readDotVariant();
          if (v === "Literal") {
            throw new ParseError(`use Literal { ... } instead of Arg kind: .Literal at line ${kLine}`, kLine);
          }
          const mapped = COMMAND_ARG_KINDS.get(v);
          if (!mapped) throw new ParseError(`unknown Arg kind '.${v}' at line ${kLine}`, kLine);
          node.kind = mapped;
        } else if (k === "perm_level") {
          const pv = readU64Lit(cur, kLine);
          if (pv > 4n) throw new ParseError(`perm_level must be 0..=4 at line ${kLine}`, kLine);
          node.permLevel = Number(pv);
        } else if (k === "executable") {
          parseBool(cur, "executable", kLine);
        } else if (k === "min" && isArg) {
          const num = parseCmdNumber(cur, kLine);
          node.hasMin = true;
          node.minI64 = num.iv;
          node.minF64 = num.fv;
        } else if (k === "max" && isArg) {
          const num = parseCmdNumber(cur, kLine);
          node.hasMax = true;
          node.maxI64 = num.iv;
          node.maxF64 = num.fv;
        } else if (k === "suggestions" && isArg) {
          node.suggestionCount = parseStrList(cur).length;
        } else if (k === "suggest" && isArg) {
          const v = cur.readDotVariant();
          if (!COMMAND_SUGGEST_SOURCES.has(v)) {
            throw new ParseError(
              `unknown Arg suggest source '.${v}' at line ${kLine} (expected .Items, .Entities, .Players, or .Blocks)`,
              kLine
            );
          }
        } else if (k === "children") {
          parseCmdChildren(cur, myIdx, depth + 1, nodes);
        } else {
          throw new ParseError(`unknown ${head} field '${k}' at line ${kLine}`, kLine);
        }
        seen.add(k);
        cur.consumeOptComma();
      }
      if (!seen.has("name") || !MCMD_TOKEN_RE.test(node.name)) {
        throw new ParseError(`missing or invalid ${head} 'name' at line ${itemLine}`, itemLine);
      }
    }
    cur.consumeOptComma();
  }
}

function parseCommandsList(cur: Cursor): ParsedCommandSpec[] {
  cur.expect("[");
  const out: ParsedCommandSpec[] = [];
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated commands list at line ${cur.line}`, cur.line);
    if (cur.peek() === "]") {
      cur.pos++;
      return out;
    }
    const cLine = cur.line;
    const head = cur.readIdent();
    if (head !== "Command") {
      throw new ParseError(
        `unexpected commands entry '${head}' at line ${cLine} (expected Command { ... })`,
        cLine
      );
    }
    cur.skipTrivia();
    cur.expect("{");
    const root = makeCommandNode(-1, "", "Literal");
    const nodes: ParsedCommandNode[] = [root];
    let aliases: string[] = [];
    let cside: RegistryModSide = "server";
    const seen = new Set<string>();
    while (true) {
      cur.skipTrivia();
      if (cur.eof) throw new ParseError(`unterminated Command block at line ${cur.line}`, cur.line);
      if (cur.peek() === "}") {
        cur.pos++;
        break;
      }
      const kLine = cur.line;
      const k = cur.readIdent();
      if (!k) throw new ParseError(`expected Command field name at line ${kLine}`, kLine);
      cur.skipTrivia();
      cur.expect(":");
      cur.skipTrivia();
      if (seen.has(k)) throw new ParseError(`duplicate Command field '${k}' at line ${kLine}`, kLine);
      if (k === "name") {
        root.name = cur.readString();
      } else if (k === "aliases") {
        aliases = parseStrList(cur);
      } else if (k === "side") {
        cside = parseSide(cur);
        if (cside === "both") {
          throw new ParseError(
            `Command side must be .Server or .Client (not .Both) at line ${kLine}`,
            kLine
          );
        }
      } else if (k === "perm_level") {
        const pv = readU64Lit(cur, kLine);
        if (pv > 4n) throw new ParseError(`perm_level must be 0..=4 at line ${kLine}`, kLine);
        root.permLevel = Number(pv);
      } else if (k === "executable") {
        parseBool(cur, "executable", kLine);
      } else if (k === "children") {
        parseCmdChildren(cur, 0, 2, nodes);
      } else {
        throw new ParseError(
          `unknown Command field '${k}' at line ${kLine} (valid: name, aliases, side, perm_level, executable, children)`,
          kLine
        );
      }
      seen.add(k);
      cur.consumeOptComma();
    }
    if (!seen.has("name") || !root.name) {
      throw new ParseError(`missing required Command field 'name' at line ${cLine}`, cLine);
    }
    out.push({ side: cside, explicitSide: seen.has("side"), aliases, nodes, line: cLine });
    cur.consumeOptComma();
  }
}

function validateCommandSpec(cmd: ParsedCommandSpec, side: RegistryModSide): boolean {
  if (side === "both" || cmd.nodes.length === 0 || cmd.nodes.length > MCMD_MAX_NODES) return false;
  if (cmd.aliases.length > MCMD_MAX_ALIASES) return false;
  const root = cmd.nodes[0];
  if (!MCMD_TOKEN_RE.test(root.name) || isReservedCommandRoot(root.name)) return false;
  for (const alias of cmd.aliases) {
    if (!MCMD_TOKEN_RE.test(alias) || isReservedCommandRoot(alias)) return false;
  }
  const depths = new Int32Array(cmd.nodes.length);
  depths[0] = 1;
  for (let i = 0; i < cmd.nodes.length; i++) {
    const n = cmd.nodes[i];
    if (n.permLevel > 4 || !MCMD_TOKEN_RE.test(n.name)) return false;
    if (n.suggestionCount > MCMD_MAX_SUGGESTIONS) return false;
    const isInt = n.kind === "Int" || n.kind === "Long";
    const isFloat = n.kind === "Float" || n.kind === "Double";
    if ((n.hasMin || n.hasMax) && !isInt && !isFloat) return false;
    if (isInt && n.hasMin && n.hasMax && n.minI64 > n.maxI64) return false;
    if (isFloat) {
      if (n.hasMin && !Number.isFinite(n.minF64)) return false;
      if (n.hasMax && !Number.isFinite(n.maxF64)) return false;
      if (n.hasMin && n.hasMax && n.minF64 > n.maxF64) return false;
    }
    if (i > 0) {
      if (n.parent < 0 || n.parent >= i) return false;
      if (cmd.nodes[n.parent].kind === "Greedy") return false;
      const d = depths[n.parent] + 1;
      if (d > MCMD_MAX_DEPTH) return false;
      depths[i] = d;
    }
  }
  return true;
}

// Mirrors packages/core/manifest/keybinds.blood.
const KEYBIND_MAX_PER_MOD = 256;
const KEYBIND_MAX_NS_BYTES = 64;
const KEYBIND_MAX_PATH_BYTES = 128;
const KEYBIND_MAX_ID_BYTES = 193;
const KEYBIND_MAX_CATEGORY_BYTES = 128;
const KEYBIND_MAX_MOUSE_BUTTON = 32;
const KEYBIND_VALID_FIELDS = "id, category, default_key, key_type, mods, context";
const KEYBIND_KEY_TYPES = new Set(["Keyboard", "Mouse"]);
const KEYBIND_CONTEXTS = new Set(["InGame", "Gui", "Universal", "Any"]);
const KEYBIND_MODS = new Set(["Shift", "Ctrl", "Alt", "Super"]);

function isValidKeybindPart(s: string, maxLen: number, allowSlash: boolean): boolean {
  if (s.length === 0 || s.length > maxLen) return false;
  let prevSep = true;
  for (let i = 0; i < s.length; i++) {
    const c = s.charCodeAt(i);
    if (c === 0x2e || (allowSlash && c === 0x2f)) {
      if (prevSep) return false;
      prevSep = true;
    } else if (
      (c >= 0x61 && c <= 0x7a) ||
      (c >= 0x30 && c <= 0x39) ||
      c === 0x5f ||
      c === 0x2d
    ) {
      prevSep = false;
    } else {
      return false;
    }
  }
  return !prevSep;
}

function isValidKeybindId(id: string): boolean {
  if (id.length === 0 || id.length > KEYBIND_MAX_ID_BYTES) return false;
  const colon = id.indexOf(":");
  if (colon <= 0 || colon + 1 >= id.length) return false;
  const ns = id.slice(0, colon);
  const path = id.slice(colon + 1);
  if (!isValidKeybindPart(ns, KEYBIND_MAX_NS_BYTES, false)) return false;
  if (ns === "minecraft" || ns === "marrow") return false;
  return isValidKeybindPart(path, KEYBIND_MAX_PATH_BYTES, true);
}

function isValidKeybindCategory(category: string): boolean {
  if (category.length === 0 || category.length > KEYBIND_MAX_CATEGORY_BYTES) return false;
  if (category.startsWith("key.category.")) {
    const rest = category.slice("key.category.".length);
    const dot = rest.indexOf(".");
    if (dot >= 0) {
      return (
        isValidKeybindPart(rest.slice(0, dot), KEYBIND_MAX_NS_BYTES, false) &&
        isValidKeybindPart(rest.slice(dot + 1), KEYBIND_MAX_CATEGORY_BYTES, true)
      );
    }
    return isValidKeybindPart(rest, KEYBIND_MAX_CATEGORY_BYTES, true);
  }
  if (category.startsWith("key.categories.")) {
    return isValidKeybindPart(category.slice("key.categories.".length), KEYBIND_MAX_CATEGORY_BYTES, true);
  }
  const colon = category.indexOf(":");
  if (colon >= 0) {
    return (
      isValidKeybindPart(category.slice(0, colon), KEYBIND_MAX_NS_BYTES, false) &&
      isValidKeybindPart(category.slice(colon + 1), KEYBIND_MAX_CATEGORY_BYTES, true)
    );
  }
  return isValidKeybindPart(category, KEYBIND_MAX_CATEGORY_BYTES, true);
}

function isValidKeybindGlfwKey(key: bigint): boolean {
  if (key < 0n || key > 348n) return false;
  const k = Number(key);
  return (
    k === 0 ||
    k === 32 ||
    k === 39 ||
    (k >= 44 && k <= 57) ||
    k === 59 ||
    k === 61 ||
    (k >= 65 && k <= 90) ||
    (k >= 91 && k <= 93) ||
    k === 96 ||
    (k >= 256 && k <= 269) ||
    (k >= 280 && k <= 284) ||
    (k >= 290 && k <= 313) ||
    (k >= 320 && k <= 336) ||
    (k >= 340 && k <= 348)
  );
}

function keybindMappingName(id: string): string {
  const colon = id.indexOf(":");
  if (colon <= 0 || colon + 1 >= id.length) return "";
  return `key.${id.slice(0, colon)}.${id.slice(colon + 1).replaceAll("/", ".")}`;
}

function parseKeybindModsList(cur: Cursor): number {
  cur.expect("[");
  const seen = new Set<string>();
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated Keybind mods list at line ${cur.line}`, cur.line);
    if (cur.peek() === "]") {
      cur.pos++;
      return seen.size;
    }
    const iLine = cur.line;
    const v = cur.readDotVariant();
    if (!KEYBIND_MODS.has(v)) {
      throw new ParseError(
        `unknown Keybind modifier '.${v}' at line ${iLine} (valid: .Shift, .Ctrl, .Alt, .Super)`,
        iLine
      );
    }
    if (seen.has(v)) {
      throw new ParseError(`duplicate Keybind modifier '.${v}' at line ${iLine}`, iLine);
    }
    seen.add(v);
    cur.consumeOptComma();
  }
}

function parseKeybindsList(cur: Cursor): number {
  cur.expect("[");
  let count = 0;
  const seenIds = new Set<string>();
  const seenNames = new Set<string>();
  while (true) {
    cur.skipTrivia();
    if (cur.eof) throw new ParseError(`unterminated keybinds list at line ${cur.line}`, cur.line);
    if (cur.peek() === "]") {
      cur.pos++;
      return count;
    }
    const cLine = cur.line;
    if (count >= KEYBIND_MAX_PER_MOD) {
      throw new ParseError(
        `keybinds exceeds maximum of ${KEYBIND_MAX_PER_MOD} entries at line ${cLine}`,
        cLine
      );
    }
    const head = cur.readIdent();
    if (head !== "Keybind") {
      throw new ParseError(
        `unexpected keybinds entry '${head}' at line ${cLine} (expected Keybind { ... })`,
        cLine
      );
    }
    cur.skipTrivia();
    cur.expect("{");
    const seen = new Set<string>();
    let kbId = "";
    let kbCat = "";
    let rawKey = 0n;
    let modCount = 0;
    let keyType = "Keyboard";
    let keyLine = cLine;
    let modsLine = cLine;
    while (true) {
      cur.skipTrivia();
      if (cur.eof) throw new ParseError(`unterminated Keybind block at line ${cur.line}`, cur.line);
      if (cur.peek() === "}") {
        cur.pos++;
        break;
      }
      const kLine = cur.line;
      const k = cur.readIdent();
      cur.skipTrivia();
      cur.expect(":");
      cur.skipTrivia();
      if (seen.has(k)) {
        throw new ParseError(`duplicate Keybind field '${k}' at line ${kLine}`, kLine);
      }
      if (k === "id") {
        kbId = cur.readString();
      } else if (k === "category") {
        kbCat = cur.readString();
      } else if (k === "default_key") {
        rawKey = readU64Lit(cur, kLine);
        keyLine = kLine;
      } else if (k === "key_type") {
        const v = cur.readDotVariant();
        if (!KEYBIND_KEY_TYPES.has(v)) {
          throw new ParseError(
            `unknown Keybind key_type '.${v}' at line ${kLine} (valid: .Keyboard, .Mouse)`,
            kLine
          );
        }
        keyType = v;
      } else if (k === "mods") {
        modCount = parseKeybindModsList(cur);
        modsLine = kLine;
      } else if (k === "context") {
        const v = cur.readDotVariant();
        if (!KEYBIND_CONTEXTS.has(v)) {
          throw new ParseError(
            `unknown Keybind context '.${v}' at line ${kLine} (valid: .InGame, .Gui, .Universal, .Any)`,
            kLine
          );
        }
      } else {
        throw new ParseError(
          `unknown Keybind field '${k}' at line ${kLine} (valid: ${KEYBIND_VALID_FIELDS})`,
          kLine
        );
      }
      seen.add(k);
      cur.consumeOptComma();
    }
    if (!seen.has("id") || !kbId) {
      throw new ParseError(`missing required Keybind field 'id' at line ${cLine}`, cLine);
    }
    if (!isValidKeybindId(kbId)) {
      throw new ParseError(
        `invalid Keybind id '${kbId}' at line ${cLine} (expected lowercase <ns>:<path>, ns 1..=64 and not minecraft/marrow, path 1..=128)`,
        cLine
      );
    }
    if (!seen.has("category") || !kbCat) {
      throw new ParseError(`missing required Keybind field 'category' at line ${cLine}`, cLine);
    }
    if (!isValidKeybindCategory(kbCat)) {
      throw new ParseError(
        `invalid Keybind category '${kbCat}' at line ${cLine} (expected lowercase key.category.<ns>.<path>, key.categories.<name>, <ns>:<path>, or bare name, 1..=128 bytes)`,
        cLine
      );
    }
    if (keyType === "Mouse") {
      if (rawKey < 1n || rawKey > BigInt(KEYBIND_MAX_MOUSE_BUTTON)) {
        throw new ParseError(
          `Keybind default_key must be 1..=${KEYBIND_MAX_MOUSE_BUTTON} for key_type: .Mouse at line ${keyLine}`,
          keyLine
        );
      }
    } else {
      if (!isValidKeybindGlfwKey(rawKey)) {
        throw new ParseError(
          `invalid Keybind default_key ${rawKey} for key_type: .Keyboard at line ${keyLine} (expected 0 for unbound or a supported GLFW keycode)`,
          keyLine
        );
      }
      if (rawKey === 0n && modCount > 0) {
        throw new ParseError(
          `unbound Keybind (default_key: 0) cannot declare modifiers in 'mods' at line ${modsLine}`,
          modsLine
        );
      }
    }
    if (seenIds.has(kbId)) {
      throw new ParseError(`duplicate Keybind id '${kbId}' at line ${cLine}`, cLine);
    }
    seenIds.add(kbId);
    const mname = keybindMappingName(kbId);
    if (seenNames.has(mname)) {
      throw new ParseError(
        `Keybind id '${kbId}' collides with an earlier keybind on translation key '${mname}' at line ${cLine}`,
        cLine
      );
    }
    seenNames.add(mname);
    count++;
    cur.consumeOptComma();
  }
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
    let hasConfigScreen = false;
    let providesConfigFor: string[] = [];
    let clientConfig: string[] = [];
    let rawCommands: ParsedCommandSpec[] = [];
    let keybindCount = 0;
    let dataPacks: string[] = [];

    const seen = new Set<string>();
    let idLine = startLine;
    let versionLine = startLine;
    let optDepsLine = startLine;
    let terrainPreviewLine = startLine;
    let configScreenLine = startLine;
    let clientConfigLine = startLine;
    let keybindsLine = startLine;
    let dataPacksLine = startLine;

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
        case "keeps_state":
          keepsState = parseBool(cur, key, fieldLine);
          break;
        case "has_jobs":
        case "has_services":
        case "update_checker":
        case "include_c_tags":
          parseBool(cur, key, fieldLine);
          break;
        case "terrain_preview":
          terrainPreview = parseBool(cur, key, fieldLine);
          terrainPreviewLine = fieldLine;
          break;
        case "has_config_screen":
          hasConfigScreen = parseBool(cur, key, fieldLine);
          configScreenLine = fieldLine;
          break;
        case "description":
        case "icon":
        case "homepage":
        case "issues":
          cur.readString();
          break;
        case "parent":
          if (cur.peek() === '"') {
            const pid = cur.readString();
            if (pid.length > 0 && !isSafePkgId(pid)) {
              throw new ParseError(`invalid parent id '${pid}' at line ${fieldLine}`, fieldLine);
            }
          } else {
            parseParentStruct(cur);
          }
          break;
        case "badges":
          parseBadgesList(cur);
          break;
        case "links":
          parseLinksList(cur);
          break;
        case "contributors":
          parseCreditsList(cur);
          break;
        case "provides_config_for": {
          const rawPcf = parseStrList(cur);
          for (const pid of rawPcf) {
            if (!pid || !isSafePkgId(pid)) {
              throw new ParseError(
                `invalid provides_config_for id '${pid}' at line ${fieldLine}`,
                fieldLine
              );
            }
          }
          providesConfigFor = rawPcf;
          if (configScreenLine === startLine) configScreenLine = fieldLine;
          break;
        }
        case "namespaces": {
          const rawNs = parseStrList(cur);
          for (const ns of rawNs) {
            if (!ns || hasCtrlOrWs(ns)) {
              throw new ParseError(`invalid namespace '${ns}' at line ${fieldLine}`, fieldLine);
            }
          }
          break;
        }
        case "commands":
          rawCommands = parseCommandsList(cur);
          break;
        case "client_config":
          clientConfig = parseClientConfig(cur, fieldLine);
          clientConfigLine = fieldLine;
          break;
        case "keybinds":
          keybindCount = parseKeybindsList(cur);
          keybindsLine = fieldLine;
          break;
        case "data_packs":
          dataPacks = parseDataPacks(cur, fieldLine);
          dataPacksLine = fieldLine;
          break;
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
    if (hasConfigScreen || providesConfigFor.length > 0) {
      if (side === "server") {
        throw new ParseError(
          `has_config_screen / provides_config_for cannot be declared on side: .Server at line ${configScreenLine}`,
          configScreenLine
        );
      }
      if (!caps.includes("Hud") || !hooks.includes("ScreenLifecycle")) {
        throw new ParseError(
          `has_config_screen / provides_config_for requires .Hud in caps and .ScreenLifecycle in hooks at line ${configScreenLine}`,
          configScreenLine
        );
      }
    }
    if (clientConfig.length > 0) {
      if (side === "server") {
        throw new ParseError(
          `client_config cannot be declared on side: .Server at line ${clientConfigLine}`,
          clientConfigLine
        );
      }
      if (!isValidMcfgModId(id)) {
        throw new ParseError(
          `client_config requires a valid lowercase .bcfg mod id ([a-z0-9_-], 1..=64 bytes, not 'marrow' or reserved) at line ${clientConfigLine}`,
          clientConfigLine
        );
      }
      for (const k of clientConfig) {
        if (!isValidClientCfgKeyForMod(id, k)) {
          throw new ParseError(
            `invalid client_config key '${k}' for mod '${id}' at line ${clientConfigLine}`,
            clientConfigLine
          );
        }
      }
    }
    if (keybindCount > 0 && side === "server") {
      throw new ParseError(
        `keybinds cannot be declared on side: .Server at line ${keybindsLine}`,
        keybindsLine
      );
    }
    if (dataPacks.length > 0) {
      if (side === "client") {
        throw new ParseError(
          `data_packs cannot be declared on side: .Client at line ${dataPacksLine}`,
          dataPacksLine
        );
      }
      if (!isValidDataPackModId(id)) {
        throw new ParseError(
          `data_packs requires a lowercase mod id ([a-z0-9_.-]+, 1..=${MAX_BUILTIN_PACK_ID_BYTES} bytes, no leading/trailing '.' or '..', not 'file', 'marrow', or 'minecraft') at line ${dataPacksLine}`,
          dataPacksLine
        );
      }
    }
    for (const cmd of rawCommands) {
      const cside: RegistryModSide = cmd.explicitSide
        ? cmd.side
        : side === "client"
          ? "client"
          : "server";
      if ((side === "client" && cside === "server") || (side === "server" && cside === "client")) {
        throw new ParseError(`Command side conflicts with mod side at line ${cmd.line}`, cmd.line);
      }
      if (!validateCommandSpec(cmd, cside)) {
        throw new ParseError(
          `invalid Command declaration at line ${cmd.line} (check reserved root, token chars, bounds, and Greedy leaf rule)`,
          cmd.line
        );
      }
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

async function readBytesEntry(buf: Uint8Array, entry: ZipEntryRef, maxBytes: number): Promise<Uint8Array> {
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
  return raw;
}

async function readTextEntry(buf: Uint8Array, entry: ZipEntryRef, maxBytes: number): Promise<string> {
  const raw = await readBytesEntry(buf, entry, maxBytes);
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
  const mcntEntries: ZipEntryRef[] = [];
  const exactFiles = new Set<string>();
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
    if (hasMcntExt(isDir ? name.slice(0, -1) : name)) {
      if (isDir) {
        return failArchive(`"${name}" must be a regular file, not a directory.`, size, count);
      }
      if (!isAllowedContentMcntPath(name)) {
        return failArchive(
          `Disallowed .mcnt path "${name}". Only exact lowercase root content.mcnt (or mods/<dir>/content.mcnt in Pack archives) is allowed.`,
          size,
          count
        );
      }
      if (uncompSize > MAX_CONTENT_MCNT_BYTES) {
        return failArchive(`"${name}" exceeds the 16 MiB content.mcnt limit.`, size, count);
      }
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
      exactFiles.add(name);
      const ref: ZipEntryRef = { name, method, crc32: entryCrc, compSize, uncompSize, dataOff };
      if (name === "marrow.blood") {
        manifestEntry = ref;
      } else if (isAllowedContentMcntPath(name)) {
        mcntEntries.push(ref);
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

  const contentMcnt: ContentMcntSummary[] = [];
  let totalMcntBytes = 0;
  for (const me of mcntEntries) {
    if (manifest.kind === "Pack") {
      if (me.name === "content.mcnt") {
        return failArchive(
          "Pack archives must place content.mcnt under mods/<dir>/content.mcnt, not at the archive root.",
          size,
          count
        );
      }
      const subMan = `${me.name.slice(0, -"content.mcnt".length)}marrow.blood`;
      if (!exactFiles.has(subMan)) {
        return failArchive(`"${me.name}" has no matching "${subMan}".`, size, count);
      }
    } else if (me.name !== "content.mcnt") {
      return failArchive(
        `"${me.name}" is only allowed in Pack archives; place content.mcnt at the archive root.`,
        size,
        count
      );
    }
    totalMcntBytes += me.uncompSize;
    if (totalMcntBytes > MAX_TOTAL_CONTENT_MCNT_BYTES) {
      return failArchive("Total content.mcnt size exceeds the 32 MiB archive limit.", size, count);
    }
    let mcntRaw: Uint8Array;
    try {
      mcntRaw = await readBytesEntry(buf, me, MAX_CONTENT_MCNT_BYTES);
    } catch (err) {
      const msg = err instanceof Error ? err.message : `Could not read ${me.name}.`;
      return failArchive(msg, size, count);
    }
    const scanned = scanMcntBinary(mcntRaw, me.name);
    if (scanned.errs.length > 0 || !scanned.summary) {
      return failArchive(`Invalid ${scanned.errs[0] ?? me.name}.`, size, count);
    }
    contentMcnt.push(scanned.summary);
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
    ...(contentMcnt.length > 0 ? { contentMcnt } : {}),
  };
}

const ALLOWED_RELEASE_HOSTS = new Set(["github.com", "codeberg.org", "gitlab.com"]);

/**
 * Mirrors `isAllowedDownloadUrl` in `MarrowMC/registry/scripts/validate.ts`
 * (HTTPS on github.com, codeberg.org, or gitlab.com, no port or credentials)
 * and requires a non-empty path for a release download URL.
 */
export function isAllowedReleaseUrl(raw: string): boolean {
  const trimmed = raw.trim();
  if (!trimmed || /^https:\/\/[^/?#]*:/i.test(trimmed)) return false;
  try {
    const u = new URL(trimmed);
    return (
      u.protocol === "https:" &&
      !u.username &&
      !u.password &&
      ALLOWED_RELEASE_HOSTS.has(u.hostname.toLowerCase()) &&
      u.pathname.length > 1
    );
  } catch {
    return false;
  }
}

export interface ModFirstVersionBlocker {
  label: string;
  hint: string;
}

/**
 * Returns the disabled-button label and plain-English reason when a mod
 * submission does not yet have a valid first version (verified `.marrow`
 * archive plus an allowed HTTPS release download URL), or `null` when ready.
 */
export function getModFirstVersionBlocker(input: {
  readingFile: boolean;
  hasBadFile: boolean;
  hasValidArchive: boolean;
  downloadUrl: string;
  version: string;
}): ModFirstVersionBlocker | null {
  const trimmedUrl = input.downloadUrl.trim();
  const hasUrl = trimmedUrl.length > 0;
  const ver = input.version.trim() || "0.0.1";
  if (input.readingFile) {
    return { label: "Reading .marrow...", hint: "Checking marrow.blood locally." };
  }
  if (input.hasBadFile) {
    return { label: "Fix .marrow file", hint: "Drop a valid .marrow archive to include your first version." };
  }
  if (!input.hasValidArchive) {
    return {
      label: "Drop .marrow to verify",
      hint: hasUrl
        ? "Drop the matching .marrow file to verify your first version. Registry checks reject empty versions."
        : "Every mod needs a first version. Drop a .marrow file and add its release download URL to open a PR.",
    };
  }
  if (!hasUrl) {
    return {
      label: "Add release URL",
      hint: `Paste the release download URL for v${ver}. Registry checks reject empty versions.`,
    };
  }
  if (!isAllowedReleaseUrl(trimmedUrl)) {
    return {
      label: "Fix release URL",
      hint: "Use an HTTPS release URL on github.com, codeberg.org, or gitlab.com.",
    };
  }
  return null;
}
