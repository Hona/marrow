#!/usr/bin/env bun
/**
 * Scriptable Marrow Launch Trailer producer (v3).
 *
 *   - Opens straight inside the glowing 5-mod workshop (zero slow intro).
 *   - Human, trope-free script (no "No X. No Y.", no "Meet X.", no "vanilla"
 *     claim, no rhetorical questions, no rule-of-three taglines).
 *   - 1:1 30fps zero-stutter cached shots (tpSettle, zero duplicated pan frames),
 *     with the 4 shaderpack swaps cut on the exact spoken word.
 *   - Baked-in per-line pop-in Mojangles subtitles (white + bold black pixel
 *     outline + drop shadow), synced to ElevenLabs word timestamps.
 *   - Zero-pumping linear-gain broadcast mix:
 *       VO:    -14.0 LUFS (gentle 2.2:1 compression, 80 Hz highpass)
 *       Music: -26.0 LUFS steady (12 dB below VO) + -3.5 dB @ 2.4 kHz vocal
 *              pocket EQ, NO step-function ducking jumps, smooth +6 dB swell
 *              on the end card after the final spoken word.
 *       SFX:   subtle, synced to exact UI/shader/cut beats.
 *       Bus:   alimiter=limit=0.89:level=false (true -1 dBTP ceiling).
 *   - 4 Minecraft music cuts (each with its own baked-in end-card credit):
 *       A: Lena Raine - otherside (Mojang Creator-Safe)
 *       B: Lena Raine - Creator (Mojang Creator-Safe)
 *       C: Lena Raine - Infinite Amethyst (Mojang Creator-Safe)
 *       D: C418 - Aria Math (credited C418)
 */

import { existsSync } from "node:fs";
import { mkdir, readdir, rm, writeFile } from "node:fs/promises";
import { dirname, join, resolve } from "node:path";
import {
  drawText,
  drawTextCentered,
  drawTextOutlined,
  loadMojanglesAtlas,
  measureText,
  PixelCanvas,
  type MojanglesAtlas,
  type Rgba,
} from "./mojangles";

const SCRIPT_DIR = dirname(resolve(import.meta.path));
const SITE_DIR = resolve(SCRIPT_DIR, "..");
const REPO_ROOT = resolve(SITE_DIR, "..");
const CACHE_DIR = join(SITE_DIR, "trailer", ".cache");
const SHOTS_DIR = join(CACHE_DIR, "shots");
const OVERLAYS_DIR = join(CACHE_DIR, "overlays");
const AUDIO_DIR = join(CACHE_DIR, "audio");
const CUTS_DIR = join(SITE_DIR, "trailer", "preview");
const ASCII_PNG = join(CACHE_DIR, "ascii.png");
const LOGO_PNG = join(REPO_ROOT, "assets", "brand", "marrow-icon-512.png");

const W = 1920;
const H = 1080;
const FPS = 30;
const VO_TEMPO = 1.12; // brisk, natural conversational pace (zero pitch shift)

const SUB_STRIP_Y = 820;
const SUB_STRIP_H = 260;

const CRIMSON: Rgba = [220, 31, 58, 235];
const BONE: Rgba = [246, 246, 242, 255];
const WHITE: Rgba = [255, 255, 255, 255];
const MUTED: Rgba = [184, 184, 178, 255];
const FAINT: Rgba = [142, 142, 138, 235];
const GREEN: Rgba = [107, 213, 134, 255];
const GOLD: Rgba = [242, 207, 118, 255];
const BLUE: Rgba = [158, 197, 234, 255];
const PINK: Rgba = [240, 123, 138, 255];
const SAND: Rgba = [216, 200, 156, 255];

function log(msg: string): void {
  process.stdout.write(`[produce] ${msg}\n`);
}

function r3(n: number): number {
  return Math.round(n * 1000) / 1000;
}

async function runCmd(cmd: string[], label: string): Promise<string> {
  const proc = Bun.spawn(cmd, { cwd: REPO_ROOT, stdout: "pipe", stderr: "pipe" });
  const [out, err, code] = await Promise.all([
    new Response(proc.stdout).text(),
    new Response(proc.stderr).text(),
    proc.exited,
  ]);
  if (code !== 0) throw new Error(`${label} failed (exit ${code}):\n${err || out}`);
  return out + err;
}

/** Measures integrated loudness (LUFS) via ffmpeg loudnorm analysis pass (read-only, no pumping). */
async function measureLufs(filePath: string, extraFilter = ""): Promise<{ i: number; tp: number; lra: number }> {
  const af = extraFilter ? `${extraFilter},loudnorm=print_format=json` : "loudnorm=print_format=json";
  const out = await runCmd(
    ["ffmpeg", "-hide_banner", "-i", filePath, "-af", af, "-f", "null", "-"],
    `measureLufs ${filePath.split(/[\\/]/).pop()}`,
  );
  const m = out.match(/\{[\s\S]*"input_i"[\s\S]*?\}/);
  if (!m) throw new Error(`Could not parse loudnorm JSON for ${filePath}`);
  const j = JSON.parse(m[0]);
  return { i: Number(j.input_i), tp: Number(j.input_tp), lra: Number(j.input_lra) };
}

// ---------------------------------------------------------------------------
// 1. Edit Decision List (49.0s total, 1:1 30fps, exciting from frame 0!)
// ---------------------------------------------------------------------------

interface EdlClip {
  id: string;
  src: string;
  ss: number;
  dur: number;
  /** Optional static-frame hold at end (ONLY used on static UI or settled end card!). */
  holdEndSec?: number;
}

const EDL: EdlClip[] = [
  // 0.00 - 4.50: Open RIGHT INSIDE the glowing 5-mod workshop!
  { id: "open-orbit", src: "02-factory-orbit.mkv", ss: 0.0, dur: 4.5 },
  // 4.50 - 8.50: Tight lateral dolly past Ender IO, RS2, Mekanism, LaserIO
  { id: "bays-dolly", src: "03-bays-dolly.mkv", ss: 0.0, dur: 4.0 },
  // 8.50 - 14.80: Real UIs (static screens, 2.1s each: SAG Mill -> RS2 Grid + JEI flip -> Mekanism Tank)
  { id: "ui-sag", src: "04-machine-uis.mkv", ss: 0.0, dur: 1.5, holdEndSec: 0.6 },
  { id: "ui-rs2", src: "04-machine-uis.mkv", ss: 1.5, dur: 1.5, holdEndSec: 0.6 },
  { id: "ui-mek", src: "04-machine-uis.mkv", ss: 3.0, dur: 1.5, holdEndSec: 0.6 },
  // 14.80 - 18.70: Wide sunlit Complementary Reimagined coastal glide (part A of 01-hook-coast)
  { id: "coast-a", src: "01-hook-coast.mkv", ss: 0.0, dur: 3.9 },
  // 18.70 - 23.73: Live 4-pack shader swap, cut on the EXACT spoken shader name!
  //   vo3_2 starts at 14.90s (tempo 1.12): Comp@19.54, Bliss@20.40, BSL@21.04, MakeUp@21.97
  { id: "sh-comp", src: "05-shader-swap.mkv", ss: 0.0, dur: 1.70 },     // 18.70 - 20.40
  { id: "sh-bliss", src: "05-shader-swap.mkv", ss: 1.74, dur: 0.67 },   // 20.40 - 21.07
  { id: "sh-bsl", src: "05-shader-swap.mkv", ss: 3.50, dur: 0.90 },     // 21.07 - 21.97
  { id: "sh-makeup", src: "05-shader-swap.mkv", ss: 5.27, dur: 1.73 },  // 21.97 - 23.70
  // 23.70 - 28.70: Bliss golden clouds + my_mod/lib.blood code card
  { id: "build-code", src: "06-build-code.mkv", ss: 0.0, dur: 5.0 },
  // 28.70 - 32.30: Smooth close-in arrival (part B of 01-hook-coast) - "reloads the code in place"
  { id: "coast-b", src: "01-hook-coast.mkv", ss: 3.9, dur: 3.6 },
  // 32.30 - 38.80: Deep dusk sunset sweep + 3 stat cards (permissions & 3/60s quarantine)
  { id: "build-proof", src: "07-build-proof.mkv", ss: 0.0, dur: 6.5 },
  // 38.80 - 44.80: Soaring twilight pullback (eases to a gentle stop at 44.80) + 4.2s held under end card = 49.0s
  { id: "finale", src: "08-finale-pullback.mkv", ss: 0.0, dur: 6.0, holdEndSec: 4.2 },
];

const TOTAL_SEC = 49.0;
const TOTAL_FRAMES = Math.round(TOTAL_SEC * FPS);
const END_CARD_START = 44.6;
const END_CARD_TAIL_START = 44.5; // split point for per-track music credit

// VO start times (seconds)
const VO1_AT = 0.20;
const VO2_AT = 14.90;
const VO3_AT = 24.15;
const VO4_AT = 40.30;

// Helper to map raw ElevenLabs 1.0x word timestamp -> timeline time at VO_TEMPO
const vt = (base: number, rawSec: number) => r3(base + rawSec / VO_TEMPO);

// ---------------------------------------------------------------------------
// 2. Per-line Pop-In Subtitles (exact scaled ElevenLabs word timestamps!)
// ---------------------------------------------------------------------------

interface SubCue {
  start: number;
  end: number;
  lines: string[];
  scale?: number;
  centerX?: number;
  centerY?: number;
}

const SUB_CUES: SubCue[] = [
  // vo3_1_intro (0.20s .. ~14.56s)
  { start: vt(VO1_AT, 0.00), end: vt(VO1_AT, 2.66), lines: ["We built a Minecraft mod loader", "from scratch"], scale: 6 },
  { start: vt(VO1_AT, 2.70), end: vt(VO1_AT, 4.78), lines: ["in a native language called Blood."], scale: 6 },
  { start: vt(VO1_AT, 4.82), end: vt(VO1_AT, 6.22), lines: ["It's called Marrow."], scale: 7 },
  { start: vt(VO1_AT, 6.30), end: vt(VO1_AT, 9.10), lines: ["Everything in this clip", "is running on it right now:"], scale: 6 },
  // 8.50 - 14.80 is 04-machine-uis (JEI on right -> centerX = 780!)
  { start: vt(VO1_AT, 9.14), end: vt(VO1_AT, 11.94), lines: ["Ender IO, Mekanism,", "Refined Storage,"], scale: 5, centerX: 780, centerY: 965 },
  { start: vt(VO1_AT, 11.98), end: vt(VO1_AT, 14.16), lines: ["LaserIO, and JEI,"], scale: 6, centerX: 780, centerY: 965 },
  { start: vt(VO1_AT, 14.22), end: vt(VO1_AT, 16.16), lines: ["all packed into a single file."], scale: 5, centerX: 780, centerY: 965 },

  // vo3_2_shaders (14.90s .. ~23.90s; drawer open 18.70 - 23.70 -> centerX = 675!)
  { start: vt(VO2_AT, 0.00), end: vt(VO2_AT, 2.18), lines: ["It also loads regular shaderpacks"], scale: 6 },
  { start: vt(VO2_AT, 2.22), end: vt(VO2_AT, 4.02), lines: ["straight from the in-game drawer,"], scale: 6 },
  { start: vt(VO2_AT, 4.06), end: vt(VO2_AT, 5.96), lines: ["so you can swap between", "Complementary,"], scale: 5, centerX: 675 },
  { start: vt(VO2_AT, 6.12), end: vt(VO2_AT, 8.46), lines: ["Bliss, BSL, and MakeUp"], scale: 6, centerX: 675 },
  { start: vt(VO2_AT, 8.52), end: vt(VO2_AT, 10.14), lines: ["while the world keeps running."], scale: 5, centerX: 675 },

  // vo3_3_build (24.15s .. ~39.94s)
  { start: vt(VO3_AT, 0.00), end: vt(VO3_AT, 2.44), lines: ["If you make mods,", "you write them in Blood"], scale: 6 },
  { start: vt(VO3_AT, 2.48), end: vt(VO3_AT, 5.20), lines: ["and run your tests", "without launching the game."], scale: 6 },
  { start: vt(VO3_AT, 5.26), end: vt(VO3_AT, 8.94), lines: ["When you save a change,", "Marrow reloads the code in place."], scale: 6 },
  { start: vt(VO3_AT, 9.06), end: vt(VO3_AT, 11.86), lines: ["Every mod also asks", "for permissions up front,"], scale: 6 },
  { start: vt(VO3_AT, 11.90), end: vt(VO3_AT, 14.18), lines: ["and if one crashes", "three times in a minute,"], scale: 6 },
  { start: vt(VO3_AT, 14.22), end: vt(VO3_AT, 17.74), lines: ["Marrow pauses just that mod", "so your world stays up."], scale: 6 },

  // vo3_4_outro (40.30s .. ~46.59s; end card fades in at 44.6s)
  { start: vt(VO4_AT, 0.00), end: vt(VO4_AT, 2.48), lines: ["Marrow is free and open source."], scale: 6 },
  { start: vt(VO4_AT, 2.52), end: 44.50, lines: ["Try it out or start your first mod"], scale: 6 },
];

function renderSubSprite(atlas: MojanglesAtlas, cue: SubCue): PixelCanvas {
  const sc = cue.scale ?? 6;
  const outline = Math.max(4, Math.round(sc * 0.9));
  const drop = Math.max(4, Math.round(sc * 0.75));
  const lineH = 8 * sc;
  const gap = Math.round(sc * 2.8);
  const pad = outline + drop + 12;
  const maxW = Math.max(...cue.lines.map((l) => measureText(atlas, l, sc)));
  const totalH = cue.lines.length * lineH + (cue.lines.length - 1) * gap;
  const sprite = new PixelCanvas(maxW + pad * 2, totalH + pad * 2);
  cue.lines.forEach((line, i) => {
    const lw = measureText(atlas, line, sc);
    const lx = Math.round((sprite.w - lw) / 2);
    const ly = pad + i * (lineH + gap);
    drawTextOutlined(sprite, atlas, line, lx, ly, sc, WHITE, outline, [6, 6, 8, 255], drop);
  });
  return sprite;
}

function subAnim(t: number, start: number, end: number): { scale: number; dy: number; alpha: number } | null {
  if (t < start || t > end) return null;
  const age = t - start;
  const rem = end - t;
  const popDur = 0.15;
  let scale = 1.0;
  let dy = 0;
  let alpha = 1.0;
  if (age < popDur) {
    const u = age / popDur;
    const c1 = 1.5;
    const c3 = c1 + 1;
    const back = 1 + c3 * Math.pow(u - 1, 3) + c1 * Math.pow(u - 1, 2);
    scale = 0.88 + 0.12 * back;
    dy = (1 - Math.min(1, u * 1.15)) * 14;
    alpha = Math.min(1, u / 0.55);
  }
  const outDur = 0.08;
  if (rem < outDur) alpha = Math.min(alpha, Math.max(0, rem / outDur));
  return { scale, dy, alpha };
}

async function renderSubtitleTrack(atlas: MojanglesAtlas, outMov: string): Promise<void> {
  const sprites = SUB_CUES.map((cue) => ({ cue, sprite: renderSubSprite(atlas, cue) }));
  const frameBuf = new Uint8Array(W * SUB_STRIP_H * 4);
  const proc = Bun.spawn(
    [
      "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
      "-f", "rawvideo", "-pix_fmt", "rgba", "-s", `${W}x${SUB_STRIP_H}`, "-r", String(FPS), "-i", "pipe:0",
      "-c:v", "qtrle", outMov,
    ],
    { stdin: "pipe", stdout: "pipe", stderr: "pipe" },
  );

  for (let f = 0; f < TOTAL_FRAMES; f++) {
    const t = f / FPS;
    frameBuf.fill(0);
    for (const { cue, sprite } of sprites) {
      const anim = subAnim(t, cue.start, cue.end);
      if (!anim || anim.alpha <= 0.005) continue;
      const cx = cue.centerX ?? W / 2;
      const cy = (cue.centerY ?? 948) - SUB_STRIP_Y + anim.dy;
      const dw = Math.max(1, Math.round(sprite.w * anim.scale));
      const dh = Math.max(1, Math.round(sprite.h * anim.scale));
      const dx0 = Math.round(cx - dw / 2);
      const dy0 = Math.round(cy - dh / 2);
      const invS = 1 / anim.scale;
      const sw = sprite.w, sh = sprite.h, sd = sprite.data, aMul = anim.alpha;
      const y0 = Math.max(0, dy0), y1 = Math.min(SUB_STRIP_H, dy0 + dh);
      const x0 = Math.max(0, dx0), x1 = Math.min(W, dx0 + dw);
      for (let py = y0; py < y1; py++) {
        const sy = Math.min(sh - 1, Math.max(0, Math.floor((py - dy0) * invS)));
        const sRow = sy * sw, dRow = py * W;
        for (let px = x0; px < x1; px++) {
          const sx = Math.min(sw - 1, Math.max(0, Math.floor((px - dx0) * invS)));
          const si = (sRow + sx) * 4;
          const sa = sd[si + 3];
          if (sa === 0) continue;
          const di = (dRow + px) * 4;
          const outA = Math.round(sa * aMul);
          if (outA >= 254 || frameBuf[di + 3] === 0) {
            frameBuf[di] = sd[si]; frameBuf[di + 1] = sd[si + 1]; frameBuf[di + 2] = sd[si + 2]; frameBuf[di + 3] = outA;
          } else {
            const sf = outA / 255, df = frameBuf[di + 3] / 255, of = sf + df * (1 - sf);
            frameBuf[di] = Math.round((sd[si] * sf + frameBuf[di] * df * (1 - sf)) / of);
            frameBuf[di + 1] = Math.round((sd[si + 1] * sf + frameBuf[di + 1] * df * (1 - sf)) / of);
            frameBuf[di + 2] = Math.round((sd[si + 2] * sf + frameBuf[di + 2] * df * (1 - sf)) / of);
            frameBuf[di + 3] = Math.round(of * 255);
          }
        }
      }
    }
    proc.stdin.write(frameBuf);
    if (f % 30 === 0) await proc.stdin.flush();
  }
  await proc.stdin.end();
  const [err, code] = await Promise.all([new Response(proc.stderr).text(), proc.exited]);
  if (code !== 0) throw new Error(`renderSubtitleTrack failed: ${err}`);
  log(`Rendered subtitle track (${SUB_CUES.length} lines, ${TOTAL_FRAMES}f).`);
}

// ---------------------------------------------------------------------------
// 3. Editorial Overlays + Per-Track Credited End Cards
// ---------------------------------------------------------------------------

async function renderOverlays(atlas: MojanglesAtlas, credits: Array<{ id: string; text: string }>): Promise<void> {
  await mkdir(OVERLAYS_DIR, { recursive: true });

  // Shader badges (top-left below Vitals)
  const badges: Array<[string, string]> = [
    ["ov_05a.png", "Complementary Reimagined"],
    ["ov_05b.png", "Bliss v2.1.2"],
    ["ov_05c.png", "BSL v10.1.1"],
    ["ov_05d.png", "MakeUp UltraFast 9.6b"],
  ];
  for (const [file, label] of badges) {
    const c = new PixelCanvas(W, H);
    const sc = 3;
    const pw = measureText(atlas, label, sc) + 44;
    const ph = 8 * sc + 28;
    c.drawHudPlate(24, 92, pw, ph, 3, GOLD);
    drawText(c, atlas, label, 46, 106, sc, BONE, true);
    await c.savePng(join(OVERLAYS_DIR, file));
  }

  // Blood code card (Shot 6)
  {
    const c = new PixelCanvas(W, H);
    const cw = 980, ch = 410, cx = 84, cy = 165;
    c.drawSlatePanel(cx, cy, cw, ch, 4);
    c.fillRect(cx + 28, cy + 28, 12, 12, CRIMSON);
    drawText(c, atlas, "my_mod/lib.blood", cx + 52, cy + 22, 3, BONE, true);
    const badge = "caps: []";
    drawText(c, atlas, badge, cx + cw - 28 - measureText(atlas, badge, 3), cy + 22, 3, GREEN, true);
    c.drawInsetWell(cx + 20, cy + 64, cw - 40, ch - 134, 3);
    const lines: Array<Array<[string, Rgba]>> = [
      [["namespace ", PINK], ["my_mod", BONE]],
      [],
      [["pub fn ", PINK], ["on_client_tick", BLUE], ["() ", BONE], ["needs ", PINK], ["{ marrow.Core } {", GOLD]],
      [["    let ", PINK], ["tick: u64 = marrow.Core.tick()", BONE]],
      [["    marrow.Core.log(.Info, ", BONE], ['"ready"', SAND], [")", BONE]],
      [["}", GOLD]],
    ];
    lines.forEach((segs, li) => {
      let lx = cx + 44;
      const ly = cy + 88 + li * 36;
      for (const [s, col] of segs) lx = drawText(c, atlas, s, lx, ly, 3, col, true);
    });
    drawText(c, atlas, "$ marrow new my-mod && marrow test", cx + 28, cy + ch - 46, 3, MUTED, true);
    await c.savePng(join(OVERLAYS_DIR, "ov_06.png"));
  }

  // Compact live-reload terminal pill during coast-b (28.7 - 32.3s)
  {
    const c = new PixelCanvas(W, H);
    const line1 = "$ marrow dev my-mod";
    const line2 = "reloaded slot 0 in place (state kept)";
    const pw = Math.max(measureText(atlas, line1, 3), measureText(atlas, line2, 3)) + 56;
    const ph = 104;
    const px = 64, py = 64;
    c.drawHudPlate(px, py, pw, ph, 3, GREEN);
    drawText(c, atlas, line1, px + 28, py + 20, 3, BONE, true);
    drawText(c, atlas, line2, px + 28, py + 56, 3, GREEN, true);
    await c.savePng(join(OVERLAYS_DIR, "ov_reload.png"));
  }

  // 3 verified stat plates in the upper sky (Shot 7)
  {
    const c = new PixelCanvas(W, H);
    const cards: Array<{ val: string; lbl: string; sub: string; col: Rgba }> = [
      { val: "35.56 us", lbl: "10,000-machine tick", sub: "0 B allocated (5.1x vs Java)", col: GREEN },
      { val: "caps: []", lbl: "Explicit permissions", sub: "Declared in package.blood", col: BLUE },
      { val: "3 / 60s", lbl: "Crash quarantine", sub: "Pauses only the failing mod", col: GOLD },
    ];
    const cw = 520, ch = 168, gap = 36;
    const x0 = Math.round((W - (cw * 3 + gap * 2)) / 2);
    const y0 = 92;
    cards.forEach((card, i) => {
      const x = x0 + i * (cw + gap);
      c.drawHudPlate(x, y0, cw, ch, 3, card.col);
      drawTextCentered(c, atlas, card.val, x + cw / 2, y0 + 26, 6, card.col, true);
      drawTextCentered(c, atlas, card.lbl, x + cw / 2, y0 + 92, 3, BONE, true);
      drawTextCentered(c, atlas, card.sub, x + cw / 2, y0 + 126, 2, MUTED, true);
    });
    await c.savePng(join(OVERLAYS_DIR, "ov_07.png"));
  }

  // Per-track end cards (with baked-in music credit + clean non-cringe copy!)
  for (const cr of credits) {
    const c = new PixelCanvas(W, H);
    c.fillRect(0, 0, W, H, [7, 7, 9, 172]);
    if (existsSync(LOGO_PNG)) {
      await c.blitPng(LOGO_PNG, Math.round(W / 2 - 96), 232, 192, 192);
    }
    drawTextCentered(c, atlas, "MARROW", W / 2, 462, 14, BONE, true);
    c.fillRect(Math.round(W / 2 - 110), 606, 220, 8, CRIMSON);
    drawTextCentered(c, atlas, "marrowmc.com", W / 2, 650, 6, BONE, true);
    drawTextCentered(c, atlas, "Free and open source  -  Built in Blood", W / 2, 732, 3, MUTED, true);
    drawTextCentered(c, atlas, cr.text, W / 2, H - 56, 2, FAINT, true);
    await c.savePng(join(OVERLAYS_DIR, `ov_end_${cr.id}.png`));
  }
  log("Rendered overlays and credited end cards.");
}

// ---------------------------------------------------------------------------
// 4. Zero-Pumping Linear-Gain Broadcast Audio Mix
// ---------------------------------------------------------------------------

async function buildVoAndSfxStems(): Promise<{ voWav: string; sfxWav: string; voLufs: number }> {
  const voRaw = join(CACHE_DIR, "stem_vo3_raw.wav");
  const voWav = join(CACHE_DIR, "stem_vo3.wav");
  const sfxWav = join(CACHE_DIR, "stem_sfx3.wav");

  const clips: Array<[string, number]> = [
    ["vo3_1_intro.mp3", Math.round(VO1_AT * 1000)],
    ["vo3_2_shaders.mp3", Math.round(VO2_AT * 1000)],
    ["vo3_3_build.mp3", Math.round(VO3_AT * 1000)],
    ["vo3_4_outro.mp3", Math.round(VO4_AT * 1000)],
  ];

  // Step 1: Assemble VO at VO_TEMPO with gentle 80Hz highpass + light 2.2:1 compression (NO dynamic loudnorm!)
  {
    const args = ["-y", "-hide_banner", "-loglevel", "error"];
    for (const [f] of clips) args.push("-i", join(AUDIO_DIR, f));
    const flt = clips.map(([, ms], i) =>
      `[${i}:a]aformat=sample_rates=48000:channel_layouts=stereo,atempo=${VO_TEMPO},` +
      `highpass=f=80,acompressor=threshold=-20dB:ratio=2.2:attack=10:release=140:makeup=1,` +
      `adelay=${ms}|${ms}[v${i}]`
    );
    flt.push(
      `${clips.map((_, i) => `[v${i}]`).join("")}amix=inputs=${clips.length}:normalize=0:dropout_transition=0,` +
      `apad=whole_dur=${TOTAL_SEC},atrim=0:${TOTAL_SEC}[outv]`
    );
    args.push("-filter_complex", flt.join(";"), "-map", "[outv]", "-ar", "48000", "-ac", "2", "-c:a", "pcm_s16le", voRaw);
    await runCmd(["ffmpeg", ...args], "voRaw");
  }

  // Step 2: Measure exact integrated LUFS of VO and apply ONE pure linear gain to hit -14.0 LUFS!
  const mVo = await measureLufs(voRaw);
  const voGainDb = r3(-14.0 - mVo.i);
  await runCmd([
    "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
    "-i", voRaw,
    "-af", `volume=${voGainDb}dB,alimiter=limit=0.84:level=false`,
    "-ar", "48000", "-ac", "2", "-c:a", "pcm_s16le", voWav,
  ], "voGain");
  const mVoAfter = await measureLufs(voWav);
  log(`VO stem: raw=${mVo.i} LUFS -> gain ${voGainDb > 0 ? "+" : ""}${voGainDb} dB -> ${mVoAfter.i} LUFS (TP ${mVoAfter.tp} dB)`);

  // Step 3: Subtle, clean SFX synced to the new v3 edit points
  {
    const files = ["sfx_whoosh.mp3", "sfx_click.mp3", "sfx_shimmer.mp3", "sfx_laser.mp3", "sfx_machine.mp3", "sfx_end_hit.mp3"];
    const args = ["-y", "-hide_banner", "-loglevel", "error"];
    for (const f of files) args.push("-i", join(AUDIO_DIR, f));
    const flt: string[] = [];
    const d = (idx: number, lbl: string, ms: number, db: number, extra = "") => {
      flt.push(`[${idx}:a]aformat=sample_rates=48000:channel_layouts=stereo,volume=${db}dB${extra},adelay=${ms}|${ms}[${lbl}]`);
    };
    d(4, "mach", 100, -14, ",afade=t=in:d=0.6,afade=t=out:st=2.8:d=0.6");
    d(0, "w1", 4300, -7);    // cut to dolly
    d(3, "las", 4600, -15, ",afade=t=in:d=0.4,afade=t=out:st=2.4:d=0.5");
    d(1, "c1", 8500, -9);    // SAG Mill
    d(1, "c2", 10600, -9);   // RS2 Grid
    d(1, "c3", 11360, -11);  // JEI page flip
    d(1, "c4", 12700, -9);   // Mekanism tank
    d(0, "w2", 14600, -9);   // cut to coast-a
    d(1, "c5", 18700, -10);  // open shader drawer (Comp)
    d(2, "s1", 20400, -7);   // Bliss
    d(2, "s2", 21070, -7);   // BSL
    d(2, "s3", 21970, -7);   // MakeUp
    d(0, "w3", 23500, -8);   // cut to build-code
    d(0, "w4", 32100, -8);   // cut to build-proof
    d(5, "eh", 44600, -13);  // gentle warm end-card hit
    const lbls = ["mach", "w1", "las", "c1", "c2", "c3", "c4", "w2", "c5", "s1", "s2", "s3", "w3", "w4", "eh"];
    flt.push(`${lbls.map((l) => `[${l}]`).join("")}amix=inputs=${lbls.length}:normalize=0:dropout_transition=0,apad=whole_dur=${TOTAL_SEC},atrim=0:${TOTAL_SEC}[outs]`);
    args.push("-filter_complex", flt.join(";"), "-map", "[outs]", "-ar", "48000", "-ac", "2", "-c:a", "pcm_s16le", sfxWav);
    await runCmd(["ffmpeg", ...args], "sfxWav");
  }

  return { voWav, sfxWav, voLufs: mVoAfter.i };
}

async function mixTrackLinear(
  id: string,
  musicFile: string,
  offsetSec: number,
  targetMusLufs: number,
  voWav: string,
  sfxWav: string,
  outWav: string,
): Promise<{ musLufs: number; mixLufs: number; mixTp: number }> {
  const sliceWav = join(CACHE_DIR, `mus_slice_${id}.wav`);
  const musWav = join(CACHE_DIR, `mus_stem_${id}.wav`);

  // 1. Extract the chosen active 49s slice + carve a gentle -3.5 dB vocal pocket at 2.4 kHz
  await runCmd([
    "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
    "-ss", String(offsetSec), "-t", String(TOTAL_SEC),
    "-i", join(AUDIO_DIR, musicFile),
    "-af", `aformat=sample_rates=48000:channel_layouts=stereo,acompressor=threshold=-18dB:ratio=2.5:attack=40:release=350:makeup=1,equalizer=f=2400:t=q:w=0.9:g=-4.0,apad=whole_dur=${TOTAL_SEC},atrim=0:${TOTAL_SEC}`,
    "-ar", "48000", "-ac", "2", "-c:a", "pcm_s16le", sliceWav,
  ], `slice ${id}`);

  // 2. Measure slice LUFS and apply ONE pure linear gain (ZERO pumping, ZERO step-function jumps!)
  //    Plus a single smooth +5.5 dB (1.88x) swell after Charlie finishes at 46.5s, and clean fade-in/out.
  const mSlice = await measureLufs(sliceWav);
  const gainDb = r3(targetMusLufs - mSlice.i);
  await runCmd([
    "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
    "-i", sliceWav,
    "-af", `volume=${gainDb}dB,` +
           `volume='if(lt(t,46.7), 1.0, 1.0 + 0.78*min(1,(t-46.7)/1.0))':eval=frame,` +
           `afade=t=in:st=0:d=0.45,afade=t=out:st=${TOTAL_SEC - 1.8}:d=1.8`,
    "-ar", "48000", "-ac", "2", "-c:a", "pcm_s16le", musWav,
  ], `musGain ${id}`);
  const mMus = await measureLufs(musWav);

  // 3. Sum VO + Music + SFX with true-peak safety limiter (level=false so NO auto-boost!)
  await runCmd([
    "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
    "-i", voWav, "-i", musWav, "-i", sfxWav,
    "-filter_complex",
    `[0:a][1:a][2:a]amix=inputs=3:normalize=0:dropout_transition=0,atrim=0:${TOTAL_SEC},alimiter=limit=0.89:level=false[outa]`,
    "-map", "[outa]", "-ar", "48000", "-ac", "2", "-c:a", "pcm_s16le", outWav,
  ], `sum ${id}`);
  const mMix = await measureLufs(outWav);
  log(`  [${id}] music=${mMus.i} LUFS (gain ${gainDb > 0 ? "+" : ""}${gainDb} dB) | final mix=${mMix.i} LUFS (TP ${mMix.tp} dB)`);
  return { musLufs: mMus.i, mixLufs: mMix.i, mixTp: mMix.tp };
}

// ---------------------------------------------------------------------------
// 5. Main Build
// ---------------------------------------------------------------------------

async function main(): Promise<void> {
  await mkdir(CUTS_DIR, { recursive: true });
  const atlas = await loadMojanglesAtlas(ASCII_PNG);

  const tracks = [
    {
      id: "A",
      file: "mc_otherside.ogg",
      offset: 22,
      targetLufs: -31.0,
      outMp4: "marrow-v3-A-otherside.mp4",
      label: "A · otherside",
      badge: "Lena Raine · Creator-Safe",
      credit: "Music: Lena Raine - otherside (Minecraft)",
    },
    {
      id: "B",
      file: "mc_creator.ogg",
      offset: 24,
      targetLufs: -31.0,
      outMp4: "marrow-v3-B-creator.mp4",
      label: "B · Creator",
      badge: "Lena Raine · Creator-Safe",
      credit: "Music: Lena Raine - Creator (Minecraft)",
    },
    {
      id: "C",
      file: "mc_infinite_amethyst.ogg",
      offset: 56,
      targetLufs: -31.0,
      outMp4: "marrow-v3-C-infinite-amethyst.mp4",
      label: "C · Infinite Amethyst",
      badge: "Lena Raine · Creator-Safe",
      credit: "Music: Lena Raine - Infinite Amethyst (Minecraft)",
    },
    {
      id: "D",
      file: "c418_aria_math.ogg",
      offset: 72,
      targetLufs: -30.5,
      outMp4: "marrow-v3-D-aria-math.mp4",
      label: "D · Aria Math",
      badge: "C418 · Credited",
      credit: "Music: C418 - Aria Math",
    },
  ];

  const audioOnly = process.argv.includes("--audio-only");
  const subMov = join(CACHE_DIR, "subtitles_v3.mov");
  const cleanMaster = join(CACHE_DIR, "master-v3-clean.mkv");
  const bodyMp4 = join(CACHE_DIR, "v3-body.mp4");
  if (!audioOnly) {
  await renderOverlays(atlas, tracks.map((t) => ({ id: t.id, text: t.credit })));
  await renderSubtitleTrack(atlas, subMov);

  // 5a. Assemble 49.0s clean master from EDL (1:1 30fps, zero duplicated pan frames)
  {
    const args = ["-y", "-hide_banner", "-loglevel", "error"];
    const flt: string[] = [];
    const lbls: string[] = [];
    EDL.forEach((c, i) => {
      args.push("-ss", String(c.ss), "-t", String(c.dur), "-i", join(SHOTS_DIR, c.src));
      const pad = c.holdEndSec ? `,tpad=stop_mode=clone:stop_duration=${c.holdEndSec}` : "";
      flt.push(`[${i}:v]scale=${W}:${H},fps=${FPS},format=yuv420p,setsar=1,setpts=PTS-STARTPTS${pad}[v${i}]`);
      lbls.push(`[v${i}]`);
    });
    flt.push(`${lbls.join("")}concat=n=${EDL.length}:v=1:a=0,trim=0:${TOTAL_SEC},setpts=PTS-STARTPTS[outv]`);
    args.push("-filter_complex", flt.join(";"), "-map", "[outv]", "-an", "-c:v", "libx264", "-preset", "ultrafast", "-crf", "8", cleanMaster);
    log("Assembling 49.0s v3 clean master (exciting-first EDL)...");
    await runCmd(["ffmpeg", ...args], "cleanMaster");
  }

  // 5b. Encode shared body (0 .. 44.5s) with subtitles + editorial overlays (encoded ONCE!)
  const overlayCues: Array<[string, number, number]> = [
    ["ov_05a.png", 18.70, 20.38],
    ["ov_05b.png", 20.40, 21.05],
    ["ov_05c.png", 21.07, 21.95],
    ["ov_05d.png", 21.97, 23.68],
    ["ov_06.png", 23.85, 28.55],
    ["ov_reload.png", 28.85, 32.15],
    ["ov_07.png", 32.45, 38.65],
  ];
  {
    const args = ["-y", "-hide_banner", "-loglevel", "error", "-t", String(END_CARD_TAIL_START), "-i", cleanMaster, "-t", String(END_CARD_TAIL_START), "-i", subMov];
    for (const [file] of overlayCues) {
      args.push("-loop", "1", "-t", String(END_CARD_TAIL_START), "-i", join(OVERLAYS_DIR, file));
    }
    const flt: string[] = [`[0:v][1:v]overlay=0:${SUB_STRIP_Y}:shortest=1[base]`];
    let prev = "[base]";
    overlayCues.forEach(([, st, en], idx) => {
      const inIdx = idx + 2;
      const ovLbl = `[ov${idx}]`, outLbl = `[s${idx}]`;
      flt.push(`[${inIdx}:v]format=rgba,fade=t=in:st=${st}:d=0.14:alpha=1,fade=t=out:st=${(en - 0.12).toFixed(2)}:d=0.12:alpha=1${ovLbl}`);
      flt.push(`${prev}${ovLbl}overlay=0:0:enable='between(t\\,${st}\\,${en})':shortest=1${outLbl}`);
      prev = outLbl;
    });
    flt.push(`${prev}format=yuv420p[finalv]`);
    args.push(
      "-filter_complex", flt.join(";"),
      "-map", "[finalv]", "-an",
      "-c:v", "libx264", "-preset", "slow", "-crf", "24",
      "-profile:v", "high", "-level:v", "4.1",
      "-g", "150", "-force_key_frames", "0,8.5,14.8,23.7,38.8",
      "-video_track_timescale", "30000",
      bodyMp4,
    );
    log("Encoding shared 44.5s body (subtitles + overlays)...");
    await runCmd(["ffmpeg", ...args], "bodyMp4");
  }
  } // end if (!audioOnly)

  // 5c. Build VO + SFX stems, then per-track 4.5s credited end-card tail + linear-gain mix + stream-copy concat!
  log("Building linear-gain VO-first audio mixes...");
  const { voWav, sfxWav } = await buildVoAndSfxStems();

  // Remove old preview MP4s
  for (const entry of await readdir(CUTS_DIR)) {
    if (entry.endsWith(".mp4") || entry.endsWith(".webm")) {
      await rm(join(CUTS_DIR, entry), { force: true });
    }
  }

  const tailDur = r3(TOTAL_SEC - END_CARD_TAIL_START);
  await Promise.all(tracks.map(async (tr) => {
    const tailMp4 = join(CACHE_DIR, `v3-tail-${tr.id}.mp4`);
    const listTxt = join(CACHE_DIR, `v3-list-${tr.id}.txt`);
    const mixWav = join(CACHE_DIR, `v3-mix-${tr.id}.wav`);

    await Promise.all([
      audioOnly && existsSync(tailMp4)
        ? Promise.resolve("")
        : runCmd([
            "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
            "-ss", String(END_CARD_TAIL_START), "-t", String(tailDur), "-i", cleanMaster,
            "-loop", "1", "-t", String(tailDur), "-i", join(OVERLAYS_DIR, `ov_end_${tr.id}.png`),
            "-filter_complex",
            `[1:v]format=rgba,fade=t=in:st=0.1:d=0.45:alpha=1[ov];[0:v][ov]overlay=0:0:shortest=1,format=yuv420p[outv]`,
            "-map", "[outv]", "-an",
            "-c:v", "libx264", "-preset", "slow", "-crf", "24",
            "-profile:v", "high", "-level:v", "4.1",
            "-video_track_timescale", "30000",
            tailMp4,
          ], `tail ${tr.id}`),
      mixTrackLinear(tr.id, tr.file, tr.offset, tr.targetLufs, voWav, sfxWav, mixWav),
    ]);

    await writeFile(
      listTxt,
      `file '${bodyMp4.replace(/\\/g, "/")}'\nfile '${tailMp4.replace(/\\/g, "/")}'\n`,
      "utf8",
    );
    await runCmd([
      "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
      "-f", "concat", "-safe", "0", "-i", listTxt,
      "-i", mixWav,
      "-map", "0:v:0", "-map", "1:a:0",
      "-c:v", "copy", "-c:a", "aac", "-b:a", "192k",
      "-shortest", "-movflags", "+faststart",
      join(CUTS_DIR, tr.outMp4),
    ], `mux ${tr.id}`);
  }));

  // 5d. Poster + 4x2 contact sheet
  const cutA = join(CUTS_DIR, tracks[0].outMp4);
  await runCmd([
    "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
    "-ss", "0", "-i", cutA, "-frames:v", "1",
    "-vf", "scale=1280:720:flags=lanczos",
    "-c:v", "libwebp", "-quality", "88", "-compression_level", "6",
    join(CUTS_DIR, "poster.webp"),
  ], "poster");

  const sampleTimes = [1.2, 5.2, 11.0, 20.6, 22.3, 25.5, 30.2, 47.0];
  const sArgs = ["-y", "-hide_banner", "-loglevel", "error"];
  for (const t of sampleTimes) sArgs.push("-ss", String(t), "-i", cutA);
  const sFlt = sampleTimes.map((_, i) => `[${i}:v]scale=480:270[f${i}]`).join(";") +
    `;${sampleTimes.map((_, i) => `[f${i}]`).join("")}xstack=inputs=8:layout=0_0|w0_0|w0+w1_0|w0+w1+w2_0|0_h0|w0_h0|w0+w1_h0|w0+w1+w2_h0[out]`;
  sArgs.push("-filter_complex", sFlt, "-map", "[out]", "-frames:v", "1", join(CUTS_DIR, "contact-sheet.png"));
  await runCmd(["ffmpeg", ...sArgs], "contactSheet");

  // 5e. Preview HTML
  const tabsHtml = tracks.map((tr, i) =>
    `      <button${i === 0 ? ' class="active"' : ""} data-src="${tr.outMp4}">${tr.label} <small>${tr.badge}</small></button>`
  ).join("\n");
  const html = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width, initial-scale=1" />
<title>Marrow Launch Trailer v3 - Review</title>
<style>
  :root { color-scheme: dark; }
  * { box-sizing: border-box; }
  body { margin: 0; background: #070707; color: #f2f2ef; font: 14px/1.5 system-ui, -apple-system, Segoe UI, sans-serif; padding: 24px 24px 44px; }
  .wrap { max-width: 1180px; margin: 0 auto; }
  header { display: flex; align-items: center; justify-content: space-between; gap: 14px; flex-wrap: wrap; margin-bottom: 14px; }
  h1 { margin: 0; font-size: 19px; font-weight: 600; letter-spacing: -0.02em; }
  .tabs { display: flex; gap: 6px; flex-wrap: wrap; }
  button { background: #161616; color: #aeaeae; border: 1px solid rgba(255,255,255,0.12); border-radius: 6px; padding: 6px 11px; font: inherit; font-size: 13px; cursor: pointer; }
  button small { color: #777; font-size: 11px; margin-left: 4px; }
  button:hover { color: #f2f2ef; border-color: rgba(255,255,255,0.24); }
  button.active { background: #242424; color: #f2f2ef; border-color: #dc1f3a; }
  button.active small { color: #f3536a; }
  .frame { border-radius: 8px; overflow: hidden; border: 1px solid rgba(255,255,255,0.12); background: #111; aspect-ratio: 16/9; }
  video { width: 100%; height: 100%; display: block; }
  .chapters { display: grid; grid-template-columns: repeat(5, 1fr); gap: 8px; margin-top: 10px; }
  .chapters button { text-align: left; display: flex; justify-content: space-between; padding: 8px 10px; }
  .chapters span.t { color: #808080; font-variant-numeric: tabular-nums; }
  .note { margin-top: 12px; color: #8f8f8f; font-size: 12.5px; }
</style>
</head>
<body>
<div class="wrap">
  <header>
    <h1>Marrow Launch Trailer v3 (49s, 1080p30)</h1>
    <div class="tabs" id="tabs">
${tabsHtml}
    </div>
  </header>
  <div class="frame">
    <video id="v" src="${tracks[0].outMp4}" poster="poster.webp" controls playsinline preload="auto"></video>
  </div>
  <div class="chapters">
    <button data-t="0"><span>Workshop</span><span class="t">0:00</span></button>
    <button data-t="8.5"><span>Mods &amp; JEI</span><span class="t">0:08</span></button>
    <button data-t="14.8"><span>Shaders</span><span class="t">0:14</span></button>
    <button data-t="23.7"><span>Build</span><span class="t">0:23</span></button>
    <button data-t="38.8"><span>Marrow</span><span class="t">0:38</span></button>
  </div>
  <p class="note">Switching tabs keeps your timestamp. Each cut bakes its own music credit into the end card.</p>
</div>
<script>
  const v = document.getElementById('v');
  document.querySelectorAll('#tabs button').forEach(btn => {
    btn.onclick = () => {
      const t = v.currentTime || 0;
      const wasPlaying = !v.paused;
      document.querySelectorAll('#tabs button').forEach(b => b.classList.remove('active'));
      btn.classList.add('active');
      v.src = btn.dataset.src;
      v.addEventListener('loadedmetadata', () => {
        v.currentTime = Math.min(t, v.duration || t);
        if (wasPlaying) v.play();
      }, { once: true });
    };
  });
  document.querySelectorAll('.chapters button').forEach(btn => {
    btn.onclick = () => { v.currentTime = Number(btn.dataset.t); v.play(); };
  });
</script>
</body>
</html>
`;
  await writeFile(join(CUTS_DIR, "index.html"), html, "utf8");
  log(`All 4 v3 cuts ready in ${CUTS_DIR}`);
}

main().catch((err) => {
  process.stderr.write(`[produce] ERROR: ${err instanceof Error ? err.message : String(err)}\n`);
  process.exit(1);
});
