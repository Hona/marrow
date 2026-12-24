/**
 * Authentic Minecraft Mojangles bitmap text & pixel-panel PNG renderer.
 *
 * Reads Minecraft's 128x128 `ascii.png` (16x16 grid of 8x8 glyphs, extracted
 * locally into gitignored `site/trailer/.cache/ascii.png`) via `ffmpeg` rawvideo
 * decode, computes exact proportional glyph widths, and writes crisp
 * integer-scaled RGBA PNG overlays with Minecraft's hard 1-pixel drop shadow.
 *
 * Zero npm dependencies (Bun + node:zlib + ffmpeg).
 */

import { deflateSync } from "node:zlib";
import { mkdir, writeFile } from "node:fs/promises";
import { dirname } from "node:path";

export type Rgba = [number, number, number, number];

export interface MojanglesAtlas {
  size: number;
  cell: number;
  rgba: Uint8Array;
  widths: number[];
}

export async function loadMojanglesAtlas(asciiPngPath: string): Promise<MojanglesAtlas> {
  const proc = Bun.spawn(
    ["ffmpeg", "-hide_banner", "-loglevel", "error", "-i", asciiPngPath, "-f", "rawvideo", "-pix_fmt", "rgba", "pipe:1"],
    { stdout: "pipe", stderr: "pipe" },
  );
  const [buf, err, code] = await Promise.all([
    new Response(proc.stdout).arrayBuffer(),
    new Response(proc.stderr).text(),
    proc.exited,
  ]);
  if (code !== 0) throw new Error(`Failed to decode ${asciiPngPath}: ${err}`);
  const rgba = new Uint8Array(buf);
  const size = Math.round(Math.sqrt(rgba.byteLength / 4));
  const cell = size / 16;
  if (size * size * 4 !== rgba.byteLength || !Number.isInteger(cell)) {
    throw new Error(`Unexpected ascii.png dimensions: ${rgba.byteLength} bytes`);
  }

  const widths = new Array<number>(256).fill(5);
  for (let ch = 0; ch < 256; ch++) {
    if (ch === 32) {
      widths[ch] = 3; // +1 spacing = 4px classic Minecraft space
      continue;
    }
    const gx = (ch & 15) * cell;
    const gy = (ch >> 4) * cell;
    let maxCol = -1;
    for (let y = 0; y < cell; y++) {
      for (let x = 0; x < cell; x++) {
        const a = rgba[((gy + y) * size + (gx + x)) * 4 + 3];
        if (a > 127 && x > maxCol) maxCol = x;
      }
    }
    widths[ch] = maxCol >= 0 ? maxCol + 1 : 3;
  }
  return { size, cell, rgba, widths };
}

export class PixelCanvas {
  readonly w: number;
  readonly h: number;
  readonly data: Uint8Array;

  constructor(w: number, h: number) {
    this.w = w;
    this.h = h;
    this.data = new Uint8Array(w * h * 4);
  }

  blendPixel(x: number, y: number, c: Rgba): void {
    if (x < 0 || y < 0 || x >= this.w || y >= this.h) return;
    const sa = c[3] / 255;
    if (sa <= 0) return;
    const idx = (y * this.w + x) * 4;
    if (sa >= 0.999 || this.data[idx + 3] === 0) {
      this.data[idx] = c[0];
      this.data[idx + 1] = c[1];
      this.data[idx + 2] = c[2];
      this.data[idx + 3] = c[3];
      return;
    }
    const da = this.data[idx + 3] / 255;
    const oa = sa + da * (1 - sa);
    this.data[idx] = Math.round((c[0] * sa + this.data[idx] * da * (1 - sa)) / oa);
    this.data[idx + 1] = Math.round((c[1] * sa + this.data[idx + 1] * da * (1 - sa)) / oa);
    this.data[idx + 2] = Math.round((c[2] * sa + this.data[idx + 2] * da * (1 - sa)) / oa);
    this.data[idx + 3] = Math.round(oa * 255);
  }

  fillRect(x: number, y: number, w: number, h: number, c: Rgba): void {
    const x0 = Math.max(0, Math.floor(x));
    const y0 = Math.max(0, Math.floor(y));
    const x1 = Math.min(this.w, Math.floor(x + w));
    const y1 = Math.min(this.h, Math.floor(y + h));
    for (let py = y0; py < y1; py++) {
      for (let px = x0; px < x1; px++) {
        this.blendPixel(px, py, c);
      }
    }
  }

  /** Sharp Minecraft tooltip / Jade-style translucent plate with 1-px notched pixel border. */
  drawHudPlate(x: number, y: number, w: number, h: number, px: number, accent: Rgba = [220, 31, 58, 220]): void {
    const bg: Rgba = [12, 10, 14, 212];
    const outer: Rgba = [6, 5, 8, 238];
    const innerTop: Rgba = accent;
    const innerBot: Rgba = [Math.round(accent[0] * 0.45), Math.round(accent[1] * 0.45), Math.round(accent[2] * 0.45), 200];
    // Notched fill
    this.fillRect(x + px, y, w - px * 2, h, bg);
    this.fillRect(x, y + px, w, h - px * 2, bg);
    // Outer 1px border
    this.fillRect(x + px, y, w - px * 2, px, outer);
    this.fillRect(x + px, y + h - px, w - px * 2, px, outer);
    this.fillRect(x, y + px, px, h - px * 2, outer);
    this.fillRect(x + w - px, y + px, px, h - px * 2, outer);
    // Inner 1px crisp accent border (classic MC tooltip rhythm)
    this.fillRect(x + px, y + px, w - px * 2, px, innerTop);
    this.fillRect(x + px, y + h - px * 2, w - px * 2, px, innerBot);
    this.fillRect(x + px, y + px * 2, px, h - px * 4, innerTop);
    this.fillRect(x + w - px * 2, y + px * 2, px, h - px * 4, innerBot);
  }

  /** Dark-slate Minecraft 9-slice beveled panel (matches Marrow's in-game UI). */
  drawSlatePanel(x: number, y: number, w: number, h: number, px: number): void {
    const outer: Rgba = [10, 11, 13, 248];
    const hi: Rgba = [74, 79, 90, 248];
    const lo: Rgba = [20, 22, 26, 248];
    const body: Rgba = [32, 35, 41, 240];
    this.fillRect(x + px, y + px, w - px * 2, h - px * 2, body);
    // Outer outline (notched corners)
    this.fillRect(x + px, y, w - px * 2, px, outer);
    this.fillRect(x + px, y + h - px, w - px * 2, px, outer);
    this.fillRect(x, y + px, px, h - px * 2, outer);
    this.fillRect(x + w - px, y + px, px, h - px * 2, outer);
    // Bevel
    this.fillRect(x + px, y + px, w - px * 2, px, hi);
    this.fillRect(x + px, y + px, px, h - px * 2, hi);
    this.fillRect(x + px, y + h - px * 2, w - px * 2, px, lo);
    this.fillRect(x + w - px * 2, y + px, px, h - px * 2, lo);
  }

  drawInsetWell(x: number, y: number, w: number, h: number, px: number): void {
    this.fillRect(x, y, w, h, [14, 15, 19, 242]);
    this.fillRect(x, y, w, px, [8, 9, 11, 250]);
    this.fillRect(x, y, px, h, [8, 9, 11, 250]);
    this.fillRect(x, y + h - px, w, px, [62, 66, 76, 245]);
    this.fillRect(x + w - px, y, px, h, [62, 66, 76, 245]);
  }

  async blitPng(pngPath: string, dx: number, dy: number, dw: number, dh: number): Promise<void> {
    const proc = Bun.spawn(
      [
        "ffmpeg", "-hide_banner", "-loglevel", "error",
        "-i", pngPath,
        "-vf", `scale=${dw}:${dh}:flags=neighbor`,
        "-f", "rawvideo", "-pix_fmt", "rgba", "pipe:1",
      ],
      { stdout: "pipe", stderr: "pipe" },
    );
    const [buf, , code] = await Promise.all([
      new Response(proc.stdout).arrayBuffer(),
      new Response(proc.stderr).text(),
      proc.exited,
    ]);
    if (code !== 0) return;
    const src = new Uint8Array(buf);
    for (let y = 0; y < dh; y++) {
      for (let x = 0; x < dw; x++) {
        const i = (y * dw + x) * 4;
        this.blendPixel(dx + x, dy + y, [src[i], src[i + 1], src[i + 2], src[i + 3]]);
      }
    }
  }

  async savePng(outPath: string): Promise<void> {
    await mkdir(dirname(outPath), { recursive: true });
    await writeFile(outPath, encodePngRgba(this.w, this.h, this.data));
  }
}

export function measureText(atlas: MojanglesAtlas, text: string, scale: number): number {
  let w = 0;
  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i);
    const ch = code < 256 ? code : 63;
    w += atlas.widths[ch] + (i < text.length - 1 ? 1 : 0);
  }
  return w * scale;
}

export function drawText(
  canvas: PixelCanvas,
  atlas: MojanglesAtlas,
  text: string,
  x: number,
  y: number,
  scale: number,
  color: Rgba = [250, 250, 248, 255],
  shadow = true,
  shadowColor?: Rgba,
): number {
  const sc: Rgba = shadowColor ?? [
    Math.round(color[0] * 0.22),
    Math.round(color[1] * 0.22),
    Math.round(color[2] * 0.22),
    color[3],
  ];
  let cx = Math.round(x);
  const cy = Math.round(y);
  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i);
    const ch = code < 256 ? code : 63;
    const gw = atlas.widths[ch];
    if (ch !== 32) {
      const gx = (ch & 15) * atlas.cell;
      const gy = (ch >> 4) * atlas.cell;
      for (let py = 0; py < atlas.cell; py++) {
        for (let px = 0; px < gw; px++) {
          const a = atlas.rgba[((gy + py) * atlas.size + (gx + px)) * 4 + 3];
          if (a > 127) {
            if (shadow) {
              canvas.fillRect(cx + (px + 1) * scale, cy + (py + 1) * scale, scale, scale, sc);
            }
          }
        }
      }
      for (let py = 0; py < atlas.cell; py++) {
        for (let px = 0; px < gw; px++) {
          const a = atlas.rgba[((gy + py) * atlas.size + (gx + px)) * 4 + 3];
          if (a > 127) {
            canvas.fillRect(cx + px * scale, cy + py * scale, scale, scale, color);
          }
        }
      }
    }
    cx += (gw + 1) * scale;
  }
  return cx;
}

export function drawTextCentered(
  canvas: PixelCanvas,
  atlas: MojanglesAtlas,
  text: string,
  centerX: number,
  y: number,
  scale: number,
  color: Rgba = [250, 250, 248, 255],
  shadow = true,
): void {
  const w = measureText(atlas, text, scale);
  drawText(canvas, atlas, text, Math.round(centerX - w / 2), y, scale, color, shadow);
}

/**
 * Draws crisp Mojangles text with a bold solid pixel outline (TikTok/Reel style)
 * and a hard drop shadow beneath it. Zero blur, ultra-legible on bright skies.
 */
export function drawTextOutlined(
  canvas: PixelCanvas,
  atlas: MojanglesAtlas,
  text: string,
  x: number,
  y: number,
  scale: number,
  color: Rgba = [255, 255, 255, 255],
  outlinePx = Math.max(3, Math.round(scale * 0.85)),
  outlineColor: Rgba = [8, 8, 10, 255],
  shadowDropPx = Math.max(3, Math.round(scale * 0.7)),
): number {
  const ox = Math.round(x);
  const oy = Math.round(y);
  // Collect all lit glyph pixel rects in one pass
  const rects: Array<[number, number]> = [];
  let cx = ox;
  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i);
    const ch = code < 256 ? code : 63;
    const gw = atlas.widths[ch];
    if (ch !== 32) {
      const gx = (ch & 15) * atlas.cell;
      const gy = (ch >> 4) * atlas.cell;
      for (let py = 0; py < atlas.cell; py++) {
        for (let px = 0; px < gw; px++) {
          if (atlas.rgba[((gy + py) * atlas.size + (gx + px)) * 4 + 3] > 127) {
            rects.push([cx + px * scale, oy + py * scale]);
          }
        }
      }
    }
    cx += (gw + 1) * scale;
  }
  // 1. Soft-dark drop shadow under the outlined glyph
  const shCol: Rgba = [0, 0, 0, 175];
  for (const [rx, ry] of rects) {
    canvas.fillRect(rx - outlinePx, ry - outlinePx + shadowDropPx, scale + outlinePx * 2, scale + outlinePx * 2, shCol);
  }
  // 2. Solid crisp black outline (rounded-corner pixel chamfer so it looks punchy, not blocky-muddy)
  const r = outlinePx;
  for (const [rx, ry] of rects) {
    canvas.fillRect(rx - r, ry - r + 1, scale + r * 2, scale + r * 2 - 2, outlineColor);
    canvas.fillRect(rx - r + 1, ry - r, scale + r * 2 - 2, scale + r * 2, outlineColor);
  }
  // 3. Bright white glyph fill
  for (const [rx, ry] of rects) {
    canvas.fillRect(rx, ry, scale, scale, color);
  }
  return cx;
}

// Minimal CRC32 + PNG encoder for crisp lossless RGBA overlays
const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();

function crc32(buf: Uint8Array): number {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

function pngChunk(type: string, data: Uint8Array): Buffer {
  const out = Buffer.allocUnsafe(12 + data.length);
  out.writeUInt32BE(data.length, 0);
  out.write(type, 4, 4, "ascii");
  Buffer.from(data).copy(out, 8);
  out.writeUInt32BE(crc32(out.subarray(4, 8 + data.length)), 8 + data.length);
  return out;
}

export function encodePngRgba(w: number, h: number, rgba: Uint8Array): Buffer {
  const stride = w * 4;
  const raw = Buffer.allocUnsafe((stride + 1) * h);
  for (let y = 0; y < h; y++) {
    raw[y * (stride + 1)] = 0;
    Buffer.from(rgba.buffer, rgba.byteOffset + y * stride, stride).copy(raw, y * (stride + 1) + 1);
  }
  const ihdr = Buffer.allocUnsafe(13);
  ihdr.writeUInt32BE(w, 0);
  ihdr.writeUInt32BE(h, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 6; // RGBA
  ihdr[10] = 0;
  ihdr[11] = 0;
  ihdr[12] = 0;
  const sig = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
  return Buffer.concat([sig, pngChunk("IHDR", ihdr), pngChunk("IDAT", deflateSync(raw, { level: 6 })), pngChunk("IEND", new Uint8Array(0))]);
}
