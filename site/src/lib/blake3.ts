/**
 * Zero-dependency browser-side BLAKE3-256 and ZIP safety inspector for /submit/.
 * Files never leave the user's browser.
 */
const IV = new Uint32Array([
  0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a,
  0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19,
]);
const MSG_PERM = [2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8];
const CHUNK_START = 1;
const CHUNK_END = 2;
const PARENT = 4;
const ROOT = 8;
const FORBIDDEN_EXTS = [".dll", ".so", ".dylib", ".exe", ".class", ".jar", ".wasm"];

function rotr(x: number, n: number): number {
  return (x >>> n) | (x << (32 - n));
}

function g(s: Uint32Array, a: number, b: number, c: number, d: number, mx: number, my: number): void {
  s[a] = (s[a] + s[b] + mx) | 0;
  s[d] = rotr(s[d] ^ s[a], 16);
  s[c] = (s[c] + s[d]) | 0;
  s[b] = rotr(s[b] ^ s[c], 12);
  s[a] = (s[a] + s[b] + my) | 0;
  s[d] = rotr(s[d] ^ s[a], 8);
  s[c] = (s[c] + s[d]) | 0;
  s[b] = rotr(s[b] ^ s[c], 7);
}

function round(s: Uint32Array, m: Uint32Array): void {
  g(s, 0, 4, 8, 12, m[0], m[1]);
  g(s, 1, 5, 9, 13, m[2], m[3]);
  g(s, 2, 6, 10, 14, m[4], m[5]);
  g(s, 3, 7, 11, 15, m[6], m[7]);
  g(s, 0, 5, 10, 15, m[8], m[9]);
  g(s, 1, 6, 11, 12, m[10], m[11]);
  g(s, 2, 7, 8, 13, m[12], m[13]);
  g(s, 3, 4, 9, 14, m[14], m[15]);
}

function compress(
  cv: Uint32Array,
  block: Uint32Array,
  counter: number,
  blockLen: number,
  flags: number
): Uint32Array {
  const s = new Uint32Array(16);
  for (let i = 0; i < 8; i++) s[i] = cv[i];
  s[8] = IV[0]; s[9] = IV[1]; s[10] = IV[2]; s[11] = IV[3];
  s[12] = counter >>> 0;
  s[13] = Math.floor(counter / 0x100000000) >>> 0;
  s[14] = blockLen >>> 0;
  s[15] = flags >>> 0;
  const m = new Uint32Array(block);
  const tmp = new Uint32Array(16);
  for (let r = 0; r < 7; r++) {
    round(s, m);
    if (r < 6) {
      for (let i = 0; i < 16; i++) tmp[i] = m[MSG_PERM[i]];
      m.set(tmp);
    }
  }
  for (let i = 0; i < 8; i++) {
    s[i] ^= s[i + 8];
    s[i + 8] ^= cv[i];
  }
  return s;
}

function wordsFromBytes(buf: Uint8Array, off: number, len: number): Uint32Array {
  const w = new Uint32Array(16);
  for (let i = 0; i < len; i++) {
    w[i >> 2] |= buf[off + i] << ((i & 3) * 8);
  }
  return w;
}

interface B3Out {
  cv: Uint32Array;
  block: Uint32Array;
  counter: number;
  blockLen: number;
  flags: number;
}

function chunkOutput(input: Uint8Array, off: number, len: number, counter: number): B3Out {
  let cv: Uint32Array = new Uint32Array(IV);
  let pos = 0;
  let blocks = 0;
  while (len - pos > 64) {
    cv = compress(cv, wordsFromBytes(input, off + pos, 64), counter, 64, blocks === 0 ? CHUNK_START : 0).subarray(0, 8);
    pos += 64;
    blocks++;
  }
  const rem = len - pos;
  return {
    cv,
    block: wordsFromBytes(input, off + pos, rem),
    counter,
    blockLen: rem,
    flags: (blocks === 0 ? CHUNK_START : 0) | CHUNK_END,
  };
}

function parentOutput(left: Uint32Array, right: Uint32Array): B3Out {
  const block = new Uint32Array(16);
  block.set(left, 0);
  block.set(right, 8);
  return { cv: IV, block, counter: 0, blockLen: 64, flags: PARENT };
}

function chainingValue(o: B3Out): Uint32Array {
  return compress(o.cv, o.block, o.counter, o.blockLen, o.flags).subarray(0, 8);
}

export function blake3Hex(input: Uint8Array): string {
  const stack: Uint32Array[] = [];
  let pos = 0;
  let chunkIdx = 0;
  while (input.length - pos > 1024) {
    let newCv = chainingValue(chunkOutput(input, pos, 1024, chunkIdx));
    let total = chunkIdx + 1;
    while ((total & 1) === 0) {
      newCv = chainingValue(parentOutput(stack.pop()!, newCv));
      total >>>= 1;
    }
    stack.push(newCv);
    pos += 1024;
    chunkIdx++;
  }
  let out = chunkOutput(input, pos, input.length - pos, chunkIdx);
  while (stack.length > 0) {
    out = parentOutput(stack.pop()!, chainingValue(out));
  }
  const root = compress(out.cv, out.block, 0, out.blockLen, out.flags | ROOT);
  let hex = "";
  for (let i = 0; i < 8; i++) {
    const w = root[i];
    for (let b = 0; b < 4; b++) {
      hex += ((w >>> (b * 8)) & 0xff).toString(16).padStart(2, "0");
    }
  }
  return hex;
}

export interface InspectedArchive {
  ok: boolean;
  error?: string;
  blake3: string;
  size: number;
  entries: number;
}

/**
 * Checks a dropped `.marrow` or assets `.zip` for forbidden binaries,
 * unsafe paths, and missing `marrow.blood`, then returns its BLAKE3-256 hash.
 */
export function inspectModArchive(buf: Uint8Array, requireManifest: boolean): InspectedArchive {
  if (buf.length < 22) {
    return { ok: false, error: "File is too small to be a .marrow or .zip archive.", blake3: "", size: buf.length, entries: 0 };
  }
  const dv = new DataView(buf.buffer, buf.byteOffset, buf.byteLength);
  let eocd = -1;
  const minOff = Math.max(0, buf.length - 65557);
  for (let i = buf.length - 22; i >= minOff; i--) {
    if (dv.getUint32(i, true) === 0x06054b50) {
      eocd = i;
      break;
    }
  }
  if (eocd < 0) {
    return { ok: false, error: "Not a valid ZIP / .marrow archive. Run `marrow pack` first.", blake3: "", size: buf.length, entries: 0 };
  }
  const count = dv.getUint16(eocd + 10, true);
  let pos = dv.getUint32(eocd + 16, true);
  let sawManifest = false;
  const dec = new TextDecoder("utf-8", { fatal: true });
  for (let i = 0; i < count; i++) {
    if (pos + 46 > buf.length || dv.getUint32(pos, true) !== 0x02014b50) {
      return { ok: false, error: "Corrupt archive header.", blake3: "", size: buf.length, entries: i };
    }
    const nameLen = dv.getUint16(pos + 28, true);
    const extraLen = dv.getUint16(pos + 30, true);
    const commentLen = dv.getUint16(pos + 32, true);
    let name = "";
    try {
      name = dec.decode(buf.subarray(pos + 46, pos + 46 + nameLen));
    } catch {
      return { ok: false, error: "Archive contains a non-UTF-8 filename.", blake3: "", size: buf.length, entries: i };
    }
    const trimmed = name.replace(/[. ]+$/, "").toLowerCase();
    const base = trimmed.slice(trimmed.lastIndexOf("/") + 1);
    if (FORBIDDEN_EXTS.some((ext) => trimmed.endsWith(ext)) || /\.so\.\d+(?:\.\d+)*$/.test(base)) {
      return { ok: false, error: `Blocked binary file "${name}". Marrow mods are source-only.`, blake3: "", size: buf.length, entries: count };
    }
    if (!requireManifest && trimmed.endsWith(".mcnt")) {
      return { ok: false, error: `Blocked "${name}". content.mcnt is only allowed in the .marrow code layer.`, blake3: "", size: buf.length, entries: count };
    }
    if (name.startsWith("/") || name.includes("\\") || name.split("/").some((s) => s === "..")) {
      return { ok: false, error: `Unsafe path inside archive: "${name}".`, blake3: "", size: buf.length, entries: count };
    }
    if (name === "marrow.blood") sawManifest = true;
    pos += 46 + nameLen + extraLen + commentLen;
  }
  if (requireManifest && !sawManifest) {
    return { ok: false, error: "Missing root marrow.blood. Run `marrow pack` on your mod folder.", blake3: "", size: buf.length, entries: count };
  }
  return { ok: true, blake3: blake3Hex(buf), size: buf.length, entries: count };
}

export function formatBytes(n: number): string {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${(n / (1024 * 1024)).toFixed(2)} MB`;
}