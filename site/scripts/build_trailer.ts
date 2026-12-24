#!/usr/bin/env bun
/**
 * Scriptable Marrow launch trailer pipeline.
 *
 * Orchestrates:
 *   1. Validation of `site/trailer/manifest.json`, every `marrow record` shot
 *      scenario JSON (via the real `marrow` CLI), and required `ffmpeg` encoders.
 *   2. Per-shot cached capture via `marrow record` (SHA-256 of scenario + capture
 *      settings), saving raw intermediates and contact-sheet PNGs under
 *      `site/trailer/.cache/`.
 *   3. Lossless edit/concat with exact trims, optional audio mux, frame-0 WebP
 *      poster extraction, and a multi-codec web ladder (AV1 WebM, VP9 WebM,
 *      H.264 MP4 with `+faststart`, 1080p desktop + 720p mobile) with forced
 *      IDR keyframes at every chapter start.
 *   4. Optional `libvmaf` scoring and optional `--social` 1080p MP4 with
 *      burned-in captions and end card.
 *   5. Content-hashed output filenames, stale-hash pruning, strict size-budget
 *      checks, and `site/src/data/trailer.generated.ts` emission.
 *
 * Zero external npm dependencies (Bun + node:* built-ins only).
 */

import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { existsSync } from "node:fs";
import { mkdir, mkdtemp, readdir, readFile, rename, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, isAbsolute, join, relative, resolve } from "node:path";

const SCRIPT_DIR = dirname(resolve(import.meta.path));
const SITE_DIR = resolve(SCRIPT_DIR, "..");
const REPO_ROOT = resolve(SITE_DIR, "..");
const DEFAULT_MANIFEST_PATH = join(SITE_DIR, "trailer", "manifest.json");
const DEFAULT_CACHE_DIR = join(SITE_DIR, "trailer", ".cache");
const CLOUDFLARE_HARD_LIMIT = 25 * 1024 * 1024 - 1;
const REQUIRED_ENCODERS = ["libsvtav1", "libvpx-vp9", "libx264", "libwebp"] as const;

export type VideoCodec = "av1" | "vp9" | "h264";
export type VideoContainer = "webm" | "mp4";

export interface TrailerTier {
  id: string;
  label: string;
  codec: VideoCodec;
  container: VideoContainer;
  mime: string;
  width: number;
  height: number;
  crf: number;
  preset: string;
  max_bytes: number;
  media: string;
}

export interface TrailerChapterSpec {
  id: string;
  label: string;
}

export interface TrailerShotSpec {
  id: string;
  chapter: string;
  scenario: string;
  duration_sec: number;
  trim_start_sec: number;
  caption: string;
  shaders_on: boolean;
  hud_hidden: boolean;
  transition_out: "cut";
}

export interface TrailerManifest {
  version: number;
  id: string;
  title: string;
  seed: string;
  mc_version: string;
  always_shaders_on: boolean;
  shaderpack: {
    primary: string;
    fallback: string;
    note?: string;
  };
  capture: {
    width: number;
    height: number;
    fps: number;
    gui_scale: number;
    render_distance: number;
    intermediate_crf: number;
  };
  audio: {
    enabled: boolean;
    music_path: string | null;
    voiceover_path: string | null;
    sfx_from_shots: boolean;
    opus_kbps: number;
    aac_kbps: number;
  };
  poster: {
    shot_id: string;
    time_sec: number;
    width: number;
    height: number;
    quality: number;
    compression_level: number;
    max_bytes: number;
  };
  social: {
    width: number;
    height: number;
    crf: number;
    end_card_sec: number;
    end_card_title: string;
    end_card_subtitle: string;
    out_file: string;
  };
  outputs: {
    dir: string;
    public_prefix: string;
    generated_ts: string;
    max_cloudflare_bytes: number;
    tiers: TrailerTier[];
  };
  chapters: TrailerChapterSpec[];
  shots: TrailerShotSpec[];
}

export interface ResolvedShot extends TrailerShotSpec {
  scenarioAbs: string;
  startSec: number;
  endSec: number;
  frames: number;
  specHash: string;
  cachedClip: string;
  cachedHashFile: string;
  contactSheet: string;
}

export interface ResolvedChapter {
  id: string;
  label: string;
  startSec: number;
  endSec: number;
}

export interface ResolvedTimeline {
  totalSec: number;
  totalFrames: number;
  shots: ResolvedShot[];
  chapters: ResolvedChapter[];
  keyframeTimes: number[];
}

interface CliArgs {
  manifestPath: string;
  cacheDir: string;
  marrowBin: string | null;
  controlPath: string | null;
  gameDir: string | null;
  only: Set<string> | null;
  validateOnly: boolean;
  dryRun: boolean;
  editOnly: boolean;
  social: boolean;
  vmaf: boolean;
  force: boolean;
  json: boolean;
  selfTest: boolean;
  help: boolean;
}

const USAGE = `Usage: bun site/scripts/build_trailer.ts [options]

Options:
  --manifest <path>     Path to trailer manifest.json (default: site/trailer/manifest.json)
  --cache-dir <dir>     Scratch directory for cached shot clips (default: site/trailer/.cache)
  --marrow-bin <path>   Path to compiled marrow CLI binary (auto-detected if omitted)
  --control <path>      Running Marrow agent control.json for live shot capture
  --gamedir <dir>       Running Marrow game directory containing .marrow/control.json
  --only <id1,id2>      Capture only the named shot IDs (still edits full timeline unless --validate)
  --force               Re-capture selected shots even when their SHA-256 cache matches
  --edit-only           Skip capture; edit and encode strictly from cached shot clips
  --social              Also export the standalone 1080p MP4 with burned-in captions and end card
  --vmaf                Measure libvmaf score for each encoded 1080p tier against the master
  --validate            Validate manifest, shot scenarios, and ffmpeg encoders, then exit
  --dry-run             Validate and print the full capture/edit/encode plan without running it
  --self-test           Run offline unit tests for timeline math, validation, and ffmpeg args
  --json                Emit machine-readable JSON on stdout (logs go to stderr)
  -h, --help            Show this help message
`;

function log(msg: string, asJson: boolean): void {
  if (asJson) {
    process.stderr.write(`[trailer] ${msg}\n`);
  } else {
    process.stdout.write(`[trailer] ${msg}\n`);
  }
}

function round3(n: number): number {
  return Math.round(n * 1000) / 1000;
}

function sha256Hex(data: string | Uint8Array): string {
  return createHash("sha256").update(data).digest("hex");
}

function formatBytes(bytes: number): string {
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KiB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MiB`;
}

function escapeDrawtext(text: string): string {
  return text
    .replace(/\\/g, "\\\\")
    .replace(/:/g, "\\:")
    .replace(/'/g, "\\'")
    .replace(/%/g, "\\%");
}

function parseArgs(argv: string[]): CliArgs {
  const args: CliArgs = {
    manifestPath: DEFAULT_MANIFEST_PATH,
    cacheDir: DEFAULT_CACHE_DIR,
    marrowBin: process.env.MARROW_BIN || null,
    controlPath: null,
    gameDir: null,
    only: null,
    validateOnly: false,
    dryRun: false,
    editOnly: false,
    social: false,
    vmaf: false,
    force: false,
    json: false,
    selfTest: false,
    help: false,
  };

  const takeValue = (flag: string, i: number): string => {
    const val = argv[i + 1];
    if (!val || val.startsWith("--")) {
      throw new Error(`Missing value for ${flag}`);
    }
    return val;
  };

  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === "--manifest") {
      args.manifestPath = resolve(takeValue(a, i++));
    } else if (a === "--cache-dir") {
      args.cacheDir = resolve(takeValue(a, i++));
    } else if (a === "--marrow-bin") {
      args.marrowBin = resolve(takeValue(a, i++));
    } else if (a === "--control") {
      args.controlPath = resolve(takeValue(a, i++));
    } else if (a === "--gamedir") {
      args.gameDir = resolve(takeValue(a, i++));
    } else if (a === "--only") {
      const raw = takeValue(a, i++);
      const ids = raw.split(",").map((s) => s.trim()).filter(Boolean);
      if (ids.length === 0) throw new Error("--only requires at least one shot ID");
      args.only = new Set(ids);
    } else if (a === "--validate") {
      args.validateOnly = true;
    } else if (a === "--dry-run") {
      args.dryRun = true;
    } else if (a === "--edit-only") {
      args.editOnly = true;
    } else if (a === "--social") {
      args.social = true;
    } else if (a === "--vmaf") {
      args.vmaf = true;
    } else if (a === "--force") {
      args.force = true;
    } else if (a === "--json") {
      args.json = true;
    } else if (a === "--self-test") {
      args.selfTest = true;
    } else if (a === "-h" || a === "--help") {
      args.help = true;
    } else {
      throw new Error(`Unknown flag: ${a}`);
    }
  }

  if (args.controlPath && args.gameDir) {
    throw new Error("Pass either --control or --gamedir, not both.");
  }
  return args;
}

function findMarrowBin(explicit: string | null): string | null {
  if (explicit) {
    return existsSync(explicit) ? explicit : null;
  }
  const exe = process.platform === "win32" ? "marrow.exe" : "marrow";
  const candidates = [
    join(REPO_ROOT, "cli", "build", exe),
    join(REPO_ROOT, "dist", exe),
    resolve(REPO_ROOT, "..", "..", "marrow", "cli", "build", exe),
  ];
  for (const c of candidates) {
    if (existsSync(c)) return c;
  }
  return Bun.which("marrow");
}

async function runCmd(
  cmd: string[],
  opts?: { cwd?: string },
): Promise<{ exitCode: number; stdout: string; stderr: string }> {
  const proc = Bun.spawn(cmd, {
    cwd: opts?.cwd ?? REPO_ROOT,
    stdout: "pipe",
    stderr: "pipe",
  });
  const [stdout, stderr, exitCode] = await Promise.all([
    new Response(proc.stdout).text(),
    new Response(proc.stderr).text(),
    proc.exited,
  ]);
  return { exitCode, stdout, stderr };
}

export function validateManifest(manifest: TrailerManifest): string[] {
  const errors: string[] = [];
  if (manifest.version !== 1) errors.push(`Unsupported manifest version: ${manifest.version}`);
  if (!manifest.id || !/^[a-z0-9-]+$/.test(manifest.id)) {
    errors.push(`Invalid manifest.id (use lowercase letters, digits, hyphens): ${manifest.id}`);
  }
  if (manifest.always_shaders_on !== true) {
    errors.push("manifest.always_shaders_on must be true (trailer rule: always shaders on).");
  }
  const { width, height, fps, intermediate_crf } = manifest.capture;
  if (!Number.isInteger(width) || width < 320 || width % 2 !== 0) {
    errors.push(`capture.width must be an even integer >= 320, got ${width}`);
  }
  if (!Number.isInteger(height) || height < 240 || height % 2 !== 0) {
    errors.push(`capture.height must be an even integer >= 240, got ${height}`);
  }
  if (!Number.isInteger(fps) || fps < 1 || fps > 60) {
    errors.push(`capture.fps must be an integer in 1..60, got ${fps}`);
  }
  if (!Number.isInteger(intermediate_crf) || intermediate_crf < 15 || intermediate_crf > 45) {
    errors.push(`capture.intermediate_crf must be in 15..45 (marrow record range), got ${intermediate_crf}`);
  }

  if (manifest.outputs.max_cloudflare_bytes > CLOUDFLARE_HARD_LIMIT) {
    errors.push(`outputs.max_cloudflare_bytes exceeds Cloudflare < 25 MiB limit.`);
  }
  if (!Array.isArray(manifest.outputs.tiers) || manifest.outputs.tiers.length === 0) {
    errors.push("outputs.tiers must be non-empty.");
  }
  const tierIds = new Set<string>();
  for (const t of manifest.outputs.tiers) {
    if (tierIds.has(t.id)) errors.push(`Duplicate tier id: ${t.id}`);
    tierIds.add(t.id);
    if (!["av1", "vp9", "h264"].includes(t.codec)) errors.push(`Tier ${t.id}: unsupported codec ${t.codec}`);
    if (t.codec === "h264" && t.container !== "mp4") errors.push(`Tier ${t.id}: h264 requires mp4 container`);
    if ((t.codec === "av1" || t.codec === "vp9") && t.container !== "webm") {
      errors.push(`Tier ${t.id}: ${t.codec} requires webm container`);
    }
    if (t.width % 2 !== 0 || t.height % 2 !== 0) errors.push(`Tier ${t.id}: dimensions must be even`);
    if (t.max_bytes <= 0 || t.max_bytes > manifest.outputs.max_cloudflare_bytes) {
      errors.push(`Tier ${t.id}: max_bytes (${t.max_bytes}) must be in 1..${manifest.outputs.max_cloudflare_bytes}`);
    }
  }

  const chapterIds = new Set<string>();
  for (const ch of manifest.chapters) {
    if (chapterIds.has(ch.id)) errors.push(`Duplicate chapter id: ${ch.id}`);
    chapterIds.add(ch.id);
    if (ch.label.includes("\u2014")) errors.push(`Chapter ${ch.id}: em dash is forbidden.`);
  }

  if (!Array.isArray(manifest.shots) || manifest.shots.length === 0) {
    errors.push("shots must be non-empty.");
  }
  const shotIds = new Set<string>();
  const seenChapters = new Set<string>();
  let prevChapter: string | null = null;
  for (const s of manifest.shots) {
    if (!/^[a-z0-9-]+$/.test(s.id)) errors.push(`Invalid shot id: ${s.id}`);
    if (shotIds.has(s.id)) errors.push(`Duplicate shot id: ${s.id}`);
    shotIds.add(s.id);
    if (!chapterIds.has(s.chapter)) errors.push(`Shot ${s.id}: unknown chapter ${s.chapter}`);
    if (prevChapter !== null && s.chapter !== prevChapter && seenChapters.has(s.chapter)) {
      errors.push(`Shot ${s.id}: chapter "${s.chapter}" must be contiguous.`);
    }
    seenChapters.add(s.chapter);
    prevChapter = s.chapter;
    if (s.shaders_on !== true) errors.push(`Shot ${s.id}: shaders_on must be true.`);
    if (!(s.duration_sec > 0)) errors.push(`Shot ${s.id}: duration_sec must be > 0.`);
    if (s.trim_start_sec < 0) errors.push(`Shot ${s.id}: trim_start_sec must be >= 0.`);
    if (s.caption.includes("\u2014")) errors.push(`Shot ${s.id}: caption contains a forbidden em dash.`);
    if (s.scenario.includes("..") || isAbsolute(s.scenario)) {
      errors.push(`Shot ${s.id}: scenario must be a safe relative path.`);
    }
  }
  for (const ch of manifest.chapters) {
    if (!seenChapters.has(ch.id)) errors.push(`Chapter ${ch.id} has no shots assigned.`);
  }
  if (!shotIds.has(manifest.poster.shot_id)) {
    errors.push(`poster.shot_id "${manifest.poster.shot_id}" does not match any shot.`);
  }
  if (manifest.poster.quality < 86 || manifest.poster.quality > 90) {
    errors.push(`poster.quality (${manifest.poster.quality}) must stay in 86..90 per repo media policy.`);
  }
  if (manifest.poster.compression_level !== 6) {
    errors.push(`poster.compression_level must be 6 per repo media policy.`);
  }
  if (manifest.title.includes("\u2014") || manifest.social.end_card_title.includes("\u2014")) {
    errors.push("Titles must not contain em dashes.");
  }
  return errors;
}

export async function resolveTimeline(
  manifest: TrailerManifest,
  manifestDir: string,
  cacheDir: string,
): Promise<ResolvedTimeline> {
  const shots: ResolvedShot[] = [];
  const chapterBounds = new Map<string, { startSec: number; endSec: number }>();
  let cursor = 0;

  for (const s of manifest.shots) {
    const scenarioAbs = resolve(manifestDir, s.scenario);
    const scenarioRaw = await readFile(scenarioAbs, "utf8");
    const specHash = sha256Hex(
      JSON.stringify({
        scenario: scenarioRaw,
        capture: manifest.capture,
        seed: manifest.seed,
        mc_version: manifest.mc_version,
        shader: manifest.shaderpack.primary,
      }),
    ).slice(0, 16);

    const startSec = round3(cursor);
    const endSec = round3(cursor + s.duration_sec);
    const frames = Math.round(s.duration_sec * manifest.capture.fps);
    cursor = endSec;

    const existing = chapterBounds.get(s.chapter);
    if (!existing) {
      chapterBounds.set(s.chapter, { startSec, endSec });
    } else {
      existing.endSec = endSec;
    }

    // Prefer a lossless .mkv override if produced by /record/start, else .webm from `marrow record`.
    const mkvCandidate = join(cacheDir, "shots", `${s.id}.mkv`);
    const webmCandidate = join(cacheDir, "shots", `${s.id}.webm`);
    const cachedClip = existsSync(mkvCandidate) ? mkvCandidate : webmCandidate;

    shots.push({
      ...s,
      scenarioAbs,
      startSec,
      endSec,
      frames,
      specHash,
      cachedClip,
      cachedHashFile: join(cacheDir, "shots", `${s.id}.sha256`),
      contactSheet: join(cacheDir, "sheets", `${s.id}.png`),
    });
  }

  const chapters: ResolvedChapter[] = manifest.chapters.map((ch) => {
    const b = chapterBounds.get(ch.id)!;
    return { id: ch.id, label: ch.label, startSec: b.startSec, endSec: b.endSec };
  });

  const keyframeTimes = chapters.map((c) => c.startSec);
  return {
    totalSec: round3(cursor),
    totalFrames: shots.reduce((acc, s) => acc + s.frames, 0),
    shots,
    chapters,
    keyframeTimes,
  };
}

export function buildForceKeyFramesExpr(times: number[]): string {
  return times.map((t) => round3(t).toFixed(3).replace(/\.?0+$/, "") || "0").join(",");
}

export function buildTierFfmpegArgs(opts: {
  masterPath: string;
  outPath: string;
  tier: TrailerTier;
  fps: number;
  keyframeTimes: number[];
  audioPath: string | null;
  opusKbps: number;
  aacKbps: number;
}): string[] {
  const { masterPath, outPath, tier, fps, keyframeTimes, audioPath, opusKbps, aacKbps } = opts;
  const gop = String(fps * 2);
  const kf = buildForceKeyFramesExpr(keyframeTimes);
  const args: string[] = ["-y", "-hide_banner", "-loglevel", "error", "-i", masterPath];
  if (audioPath) {
    args.push("-i", audioPath, "-map", "0:v:0", "-map", "1:a:0", "-shortest");
  } else {
    args.push("-map", "0:v:0", "-an");
  }

  args.push(
    "-vf",
    `scale=${tier.width}:${tier.height}:flags=lanczos,fps=${fps},format=yuv420p`,
    "-force_key_frames",
    kf,
  );

  if (tier.codec === "av1") {
    args.push(
      "-c:v",
      "libsvtav1",
      "-preset",
      tier.preset,
      "-crf",
      String(tier.crf),
      "-g",
      gop,
      "-svtav1-params",
      "tune=0:enable-overlays=1:film-grain=0:fast-decode=1",
    );
  } else if (tier.codec === "vp9") {
    args.push(
      "-c:v",
      "libvpx-vp9",
      "-b:v",
      "0",
      "-crf",
      String(tier.crf),
      "-deadline",
      "good",
      "-cpu-used",
      tier.preset,
      "-row-mt",
      "1",
      "-g",
      gop,
      "-auto-alt-ref",
      "1",
      "-lag-in-frames",
      "25",
    );
  } else {
    args.push(
      "-c:v",
      "libx264",
      "-preset",
      tier.preset,
      "-crf",
      String(tier.crf),
      "-profile:v",
      "high",
      "-level:v",
      tier.height >= 1080 ? "4.1" : "3.1",
      "-g",
      gop,
      "-keyint_min",
      String(fps),
      "-movflags",
      "+faststart",
    );
  }

  if (audioPath) {
    if (tier.container === "webm") {
      args.push("-c:a", "libopus", "-b:a", `${opusKbps}k`, "-vbr", "on");
    } else {
      args.push("-c:a", "aac", "-b:a", `${aacKbps}k`);
    }
  }

  args.push(outPath);
  return args;
}

export function buildPosterFfmpegArgs(
  masterPath: string,
  outPath: string,
  poster: TrailerManifest["poster"],
  seekSec: number,
): string[] {
  return [
    "-y",
    "-hide_banner",
    "-loglevel",
    "error",
    "-ss",
    String(round3(seekSec)),
    "-i",
    masterPath,
    "-frames:v",
    "1",
    "-vf",
    `scale=${poster.width}:${poster.height}:flags=lanczos`,
    "-c:v",
    "libwebp",
    "-quality",
    String(poster.quality),
    "-compression_level",
    String(poster.compression_level),
    outPath,
  ];
}

export function buildMasterConcatArgs(
  timeline: ResolvedTimeline,
  width: number,
  height: number,
  fps: number,
  masterPath: string,
): string[] {
  const args: string[] = ["-y", "-hide_banner", "-loglevel", "error"];
  const filters: string[] = [];
  const labels: string[] = [];

  timeline.shots.forEach((s, idx) => {
    args.push("-ss", String(s.trim_start_sec), "-t", String(s.duration_sec), "-i", s.cachedClip);
    const lbl = `[v${idx}]`;
    filters.push(
      `[${idx}:v]scale=${width}:${height}:flags=lanczos,fps=${fps},format=yuv420p,setsar=1,setpts=PTS-STARTPTS${lbl}`,
    );
    labels.push(lbl);
  });

  filters.push(`${labels.join("")}concat=n=${timeline.shots.length}:v=1:a=0[outv]`);
  args.push(
    "-filter_complex",
    filters.join(";"),
    "-map",
    "[outv]",
    "-an",
    "-c:v",
    "libx264",
    "-preset",
    "ultrafast",
    "-crf",
    "0",
    masterPath,
  );
  return args;
}

export function buildSocialFfmpegArgs(
  masterPath: string,
  outPath: string,
  manifest: TrailerManifest,
  timeline: ResolvedTimeline,
  audioPath: string | null,
): string[] {
  const { width, height, crf, end_card_sec, end_card_title, end_card_subtitle } = manifest.social;
  const fps = manifest.capture.fps;
  const drawFilters: string[] = [
    `scale=${width}:${height}:flags=lanczos`,
    `fps=${fps}`,
    `format=yuv420p`,
  ];

  for (const s of timeline.shots) {
    const start = round3(s.startSec + 0.15);
    const end = round3(Math.max(start + 0.2, s.endSec - 0.15));
    const txt = escapeDrawtext(s.caption);
    drawFilters.push(
      `drawtext=text='${txt}':fontcolor=0xF2F2EF:fontsize=34:box=1:boxcolor=0x070707B8:boxborderw=14:x=(w-text_w)/2:y=h-110:enable='between(t\\,${start}\\,${end})'`,
    );
  }

  const endTitle = escapeDrawtext(end_card_title);
  const endSub = escapeDrawtext(end_card_subtitle);
  const filterComplex = [
    `[0:v]${drawFilters.join(",")}[main]`,
    `color=c=0x070707:s=${width}x${height}:r=${fps}:d=${end_card_sec},format=yuv420p,` +
      `drawtext=text='${endTitle}':fontcolor=0xF2F2EF:fontsize=88:x=(w-text_w)/2:y=(h-text_h)/2-28,` +
      `drawtext=text='${endSub}':fontcolor=0xA8A8A4:fontsize=30:x=(w-text_w)/2:y=(h-text_h)/2+56[end]`,
    `[main][end]concat=n=2:v=1:a=0[outv]`,
  ].join(";");

  const args = ["-y", "-hide_banner", "-loglevel", "error", "-i", masterPath];
  if (audioPath) {
    args.push("-i", audioPath);
  }
  args.push("-filter_complex", filterComplex, "-map", "[outv]");
  if (audioPath) {
    args.push("-map", "1:a:0", "-c:a", "aac", "-b:a", `${manifest.audio.aac_kbps}k`, "-shortest");
  } else {
    args.push("-an");
  }
  args.push(
    "-c:v",
    "libx264",
    "-preset",
    "slow",
    "-crf",
    String(crf),
    "-profile:v",
    "high",
    "-pix_fmt",
    "yuv420p",
    "-movflags",
    "+faststart",
    outPath,
  );
  return args;
}

export function renderGeneratedTs(payload: {
  id: string;
  title: string;
  mcVersion: string;
  seed: string;
  shaderpack: string;
  durationSec: number;
  fps: number;
  hasAudio: boolean;
  poster: { src: string; width: number; height: number; bytes: number };
  sources: Array<{
    id: string;
    src: string;
    mime: string;
    codec: VideoCodec;
    width: number;
    height: number;
    media: string;
    bytes: number;
    vmaf: number | null;
  }>;
  chapters: ResolvedChapter[];
  captions: Array<{ shotId: string; startSec: number; endSec: number; text: string }>;
}): string {
  return (
    `// Auto-generated by site/scripts/build_trailer.ts. Do not edit by hand.\n` +
    `// Regenerate with: bun run --cwd site trailer:edit\n\n` +
    `export const HERO_TRAILER = ${JSON.stringify(payload, null, 2)} as const;\n`
  );
}

async function checkFfmpegEncoders(needOpus: boolean, needVmaf: boolean): Promise<{
  ffmpeg: string;
  missing: string[];
  hasVmaf: boolean;
}> {
  const ffmpeg = Bun.which("ffmpeg");
  if (!ffmpeg) {
    throw new Error("ffmpeg was not found on PATH.");
  }
  const encRes = await runCmd([ffmpeg, "-hide_banner", "-encoders"]);
  if (encRes.exitCode !== 0) {
    throw new Error(`ffmpeg -encoders failed: ${encRes.stderr}`);
  }
  const required = [...REQUIRED_ENCODERS, ...(needOpus ? (["libopus"] as const) : [])];
  const missing: string[] = required.filter((enc) => !new RegExp(`\\b${enc}\\b`).test(encRes.stdout));

  let hasVmaf = false;
  if (needVmaf) {
    const fltRes = await runCmd([ffmpeg, "-hide_banner", "-filters"]);
    hasVmaf = fltRes.exitCode === 0 && /\blibvmaf\b/.test(fltRes.stdout);
    if (!hasVmaf) missing.push("filter:libvmaf");
  }
  return { ffmpeg, missing, hasVmaf };
}

async function validateScenariosWithMarrow(
  marrowBin: string,
  timeline: ResolvedTimeline,
): Promise<Array<{ id: string; ok: boolean; error?: string }>> {
  const results: Array<{ id: string; ok: boolean; error?: string }> = [];
  for (const s of timeline.shots) {
    const res = await runCmd([marrowBin, "record", "--scenario", s.scenarioAbs, "--validate", "--json"]);
    if (res.exitCode === 0) {
      results.push({ id: s.id, ok: true });
    } else {
      results.push({
        id: s.id,
        ok: false,
        error: (res.stderr || res.stdout).trim().slice(0, 400),
      });
    }
  }
  return results;
}

async function isShotCached(shot: ResolvedShot): Promise<boolean> {
  if (!existsSync(shot.cachedClip)) return false;
  if (shot.cachedClip.endsWith(".mkv")) return true;
  if (!existsSync(shot.cachedHashFile)) return false;
  const saved = (await readFile(shot.cachedHashFile, "utf8")).trim();
  return saved === shot.specHash;
}

async function hashAndMove(
  tmpPath: string,
  outDir: string,
  prefix: string,
  ext: string,
): Promise<{ fileName: string; absPath: string; bytes: number; hash8: string }> {
  const buf = new Uint8Array(await readFile(tmpPath));
  const hash8 = sha256Hex(buf).slice(0, 8);
  const fileName = `${prefix}.${hash8}.${ext}`;
  const absPath = join(outDir, fileName);
  await rename(tmpPath, absPath);
  return { fileName, absPath, bytes: buf.byteLength, hash8 };
}

async function pruneStaleOutputs(outDir: string, keepNames: Set<string>): Promise<string[]> {
  if (!existsSync(outDir)) return [];
  const removed: string[] = [];
  for (const entry of await readdir(outDir)) {
    if (!entry.startsWith("trailer-")) continue;
    if (keepNames.has(entry)) continue;
    await rm(join(outDir, entry), { force: true });
    removed.push(entry);
  }
  return removed;
}

async function measureVmaf(ffmpeg: string, distorted: string, reference: string): Promise<number | null> {
  const res = await runCmd([
    ffmpeg,
    "-hide_banner",
    "-i",
    distorted,
    "-i",
    reference,
    "-lavfi",
    "[0:v]setpts=PTS-STARTPTS[dist];[1:v]setpts=PTS-STARTPTS[ref];[dist][ref]libvmaf=n_threads=4",
    "-f",
    "null",
    "-",
  ]);
  if (res.exitCode !== 0) return null;
  const m = /VMAF score:\s*([0-9]+(?:\.[0-9]+)?)/.exec(res.stderr + "\n" + res.stdout);
  return m ? round3(Number(m[1])) : null;
}

async function runSelfTest(): Promise<void> {
  const raw = await readFile(DEFAULT_MANIFEST_PATH, "utf8");
  const manifest = JSON.parse(raw) as TrailerManifest;
  assert.deepEqual(validateManifest(manifest), [], "Default manifest should validate cleanly.");

  // Reject shaders_on = false and em dashes.
  const bad = structuredClone(manifest);
  bad.shots[0].shaders_on = false;
  bad.shots[1].caption = "Bad \u2014 dash";
  bad.poster.quality = 70;
  const badErrs = validateManifest(bad);
  assert.equal(badErrs.some((e) => e.includes("shaders_on")), true);
  assert.equal(badErrs.some((e) => e.includes("em dash")), true);
  assert.equal(badErrs.some((e) => e.includes("poster.quality")), true);

  // Reject non-contiguous chapters.
  const nonContig = structuredClone(manifest);
  nonContig.shots[nonContig.shots.length - 1].chapter = "world";
  assert.equal(
    validateManifest(nonContig).some((e) => e.includes("contiguous")),
    true,
  );

  // Timeline and forced keyframe math.
  const tmp = await mkdtemp(join(tmpdir(), "marrow-trailer-selftest-"));
  try {
    const tl = await resolveTimeline(manifest, dirname(DEFAULT_MANIFEST_PATH), tmp);
    assert.equal(tl.totalSec, 42);
    assert.equal(tl.totalFrames, 1260);
    assert.deepEqual(tl.keyframeTimes, [0, 6, 18, 26, 35]);
    assert.equal(buildForceKeyFramesExpr(tl.keyframeTimes), "0,6,18,26,35");

    // Verify H.264 faststart and AV1 fast-decode args.
    const av1Tier = manifest.outputs.tiers.find((t) => t.id === "1080p-av1")!;
    const h264Tier = manifest.outputs.tiers.find((t) => t.id === "1080p-h264")!;
    const av1Args = buildTierFfmpegArgs({
      masterPath: "master.mkv",
      outPath: "out.webm",
      tier: av1Tier,
      fps: 30,
      keyframeTimes: tl.keyframeTimes,
      audioPath: null,
      opusKbps: 96,
      aacKbps: 128,
    });
    assert.equal(av1Args.includes("libsvtav1"), true);
    assert.equal(av1Args.includes("-an"), true);
    assert.equal(av1Args.includes("0,6,18,26,35"), true);

    const h264Args = buildTierFfmpegArgs({
      masterPath: "master.mkv",
      outPath: "out.mp4",
      tier: h264Tier,
      fps: 30,
      keyframeTimes: tl.keyframeTimes,
      audioPath: null,
      opusKbps: 96,
      aacKbps: 128,
    });
    assert.equal(h264Args.includes("+faststart"), true);
    assert.equal(h264Args.includes("libx264"), true);

    // Verify hash + prune.
    const outDir = join(tmp, "out");
    await mkdir(outDir, { recursive: true });
    await writeFile(join(outDir, "trailer-1080p-av1.deadbeef.webm"), "old");
    const staged = join(tmp, "new.webm");
    await writeFile(staged, "new-bytes");
    const moved = await hashAndMove(staged, outDir, "trailer-1080p-av1", "webm");
    const removed = await pruneStaleOutputs(outDir, new Set([moved.fileName]));
    assert.deepEqual(removed, ["trailer-1080p-av1.deadbeef.webm"]);
    assert.equal((await stat(moved.absPath)).size, 9);

    // Verify generated TS contains no em dashes.
    const ts = renderGeneratedTs({
      id: manifest.id,
      title: manifest.title,
      mcVersion: manifest.mc_version,
      seed: manifest.seed,
      shaderpack: manifest.shaderpack.primary,
      durationSec: tl.totalSec,
      fps: manifest.capture.fps,
      hasAudio: false,
      poster: { src: "/media/trailer/trailer-poster.12345678.webp", width: 1280, height: 720, bytes: 80000 },
      sources: [],
      chapters: tl.chapters,
      captions: tl.shots.map((s) => ({ shotId: s.id, startSec: s.startSec, endSec: s.endSec, text: s.caption })),
    });
    assert.equal(ts.includes("\u2014"), false);
    assert.equal(ts.includes("export const HERO_TRAILER"), true);
  } finally {
    await rm(tmp, { recursive: true, force: true });
  }
  process.stdout.write("[trailer] self-test passed (all assertions OK).\n");
}

async function main(): Promise<void> {
  const args = parseArgs(process.argv.slice(2));
  if (args.help) {
    process.stdout.write(USAGE);
    return;
  }
  if (args.selfTest) {
    await runSelfTest();
    return;
  }

  const manifestRaw = await readFile(args.manifestPath, "utf8");
  const manifest = JSON.parse(manifestRaw) as TrailerManifest;
  const manifestErrors = validateManifest(manifest);
  if (manifestErrors.length > 0) {
    throw new Error(`Manifest validation failed:\n - ${manifestErrors.join("\n - ")}`);
  }

  const manifestDir = dirname(args.manifestPath);
  const timeline = await resolveTimeline(manifest, manifestDir, args.cacheDir);

  if (args.only) {
    const validIds = new Set(timeline.shots.map((s) => s.id));
    for (const id of args.only) {
      if (!validIds.has(id)) throw new Error(`--only references unknown shot ID: ${id}`);
    }
  }

  const needAudio = manifest.audio.enabled && Boolean(manifest.audio.voiceover_path || manifest.audio.music_path);
  const ff = await checkFfmpegEncoders(needAudio, args.vmaf);
  if (ff.missing.length > 0) {
    throw new Error(`Missing required ffmpeg capabilities: ${ff.missing.join(", ")}`);
  }

  const marrowBin = findMarrowBin(args.marrowBin);
  let scenarioChecks: Array<{ id: string; ok: boolean; error?: string }> = [];
  if (marrowBin) {
    scenarioChecks = await validateScenariosWithMarrow(marrowBin, timeline);
    const failed = scenarioChecks.filter((c) => !c.ok);
    if (failed.length > 0) {
      throw new Error(
        `marrow record --validate failed:\n` +
          failed.map((f) => ` - ${f.id}: ${f.error}`).join("\n"),
      );
    }
  } else if (!args.editOnly) {
    throw new Error(
      "Could not find compiled `marrow` CLI binary. Build `cli` or pass --marrow-bin <path> (or MARROW_BIN).",
    );
  }

  const cacheStatus = await Promise.all(
    timeline.shots.map(async (s) => ({
      id: s.id,
      chapter: s.chapter,
      startSec: s.startSec,
      endSec: s.endSec,
      frames: s.frames,
      specHash: s.specHash,
      cached: await isShotCached(s),
      willCapture:
        !args.editOnly &&
        (!args.only || args.only.has(s.id)) &&
        (args.force || !(await isShotCached(s))),
    })),
  );

  if (args.validateOnly || args.dryRun) {
    const summary = {
      ok: true,
      mode: args.validateOnly ? "validate" : "dry-run",
      manifest: relative(REPO_ROOT, args.manifestPath).replace(/\\/g, "/"),
      marrowBin,
      ffmpeg: ff.ffmpeg,
      totalSec: timeline.totalSec,
      totalFrames: timeline.totalFrames,
      fps: manifest.capture.fps,
      keyframeTimes: timeline.keyframeTimes,
      chapters: timeline.chapters,
      shots: cacheStatus,
      tiers: manifest.outputs.tiers.map((t) => ({
        id: t.id,
        codec: t.codec,
        res: `${t.width}x${t.height}`,
        crf: t.crf,
        maxBytes: t.max_bytes,
      })),
      social: args.social,
    };
    if (args.json) {
      process.stdout.write(JSON.stringify(summary, null, 2) + "\n");
    } else {
      log(
        `${summary.mode} OK: ${timeline.shots.length} shots, ${timeline.chapters.length} chapters, ` +
          `${timeline.totalSec}s (${timeline.totalFrames} frames @ ${manifest.capture.fps} fps).`,
        false,
      );
      log(`marrow: ${marrowBin ?? "(skipped, --edit-only)"} | ffmpeg: ${ff.ffmpeg}`, false);
      log(`chapter keyframes (s): ${buildForceKeyFramesExpr(timeline.keyframeTimes)}`, false);
      if (args.dryRun) {
        for (const s of cacheStatus) {
          const state = s.willCapture ? "CAPTURE" : s.cached ? "CACHED" : "MISSING";
          log(`  [${state.padEnd(7)}] ${s.id.padEnd(20)} ${s.startSec}s-${s.endSec}s (${s.frames}f) #${s.specHash.slice(0, 8)}`, false);
        }
        for (const t of manifest.outputs.tiers) {
          log(`  [ENCODE ] ${t.id.padEnd(12)} ${t.width}x${t.height} ${t.codec} crf=${t.crf} budget=${formatBytes(t.max_bytes)}`, false);
        }
      }
    }
    return;
  }

  // Phase 1: Capture missing/changed shots via `marrow record`.
  await mkdir(join(args.cacheDir, "shots"), { recursive: true });
  await mkdir(join(args.cacheDir, "sheets"), { recursive: true });

  if (!args.editOnly) {
    const toCapture = timeline.shots.filter((_, idx) => cacheStatus[idx].willCapture);
    if (toCapture.length > 0 && !args.controlPath && !args.gameDir) {
      throw new Error(
        `${toCapture.length} shot(s) need capture. Pass --control <control.json> or --gamedir <dir> ` +
          `pointing at a running headless Marrow instance, or pass --edit-only if all shots are cached.`,
      );
    }
    for (const s of toCapture) {
      const outWebm = join(args.cacheDir, "shots", `${s.id}.webm`);
      const cmd = [
        marrowBin!,
        "record",
        "--scenario",
        s.scenarioAbs,
        "--out",
        outWebm,
        "--fps",
        String(manifest.capture.fps),
        "--crf",
        String(manifest.capture.intermediate_crf),
        "--contact-sheet",
        s.contactSheet,
        ...(args.controlPath ? ["--control", args.controlPath] : ["--gamedir", args.gameDir!]),
      ];
      log(`Capturing ${s.id} (${s.frames} frames)...`, args.json);
      const res = await runCmd(cmd);
      if (res.exitCode !== 0) {
        throw new Error(`Capture failed for ${s.id}:\n${res.stderr || res.stdout}`);
      }
      await writeFile(s.cachedHashFile, `${s.specHash}\n`, "utf8");
      s.cachedClip = outWebm;
    }
  }

  // Verify every shot exists before editing.
  const missingClips = timeline.shots.filter((s) => !existsSync(s.cachedClip));
  if (missingClips.length > 0) {
    throw new Error(
      `Missing cached clip(s): ${missingClips.map((s) => s.id).join(", ")}. Run without --edit-only to capture them.`,
    );
  }

  // Phase 2: Build lossless master.
  const masterPath = join(args.cacheDir, "master-lossless.mkv");
  log(`Assembling lossless master (${timeline.totalSec}s)...`, args.json);
  const concatRes = await runCmd([
    ff.ffmpeg,
    ...buildMasterConcatArgs(timeline, manifest.capture.width, manifest.capture.height, manifest.capture.fps, masterPath),
  ]);
  if (concatRes.exitCode !== 0) {
    throw new Error(`Master concat failed:\n${concatRes.stderr}`);
  }

  // Optional single audio track (mix VO + music in a later step if both are supplied).
  const audioPath = needAudio
    ? resolve(REPO_ROOT, manifest.audio.voiceover_path ?? manifest.audio.music_path!)
    : null;
  if (audioPath && !existsSync(audioPath)) {
    throw new Error(`Configured audio file not found: ${audioPath}`);
  }

  // Phase 3: Poster + web encoding ladder.
  const outDir = resolve(REPO_ROOT, manifest.outputs.dir);
  await mkdir(outDir, { recursive: true });
  const keepNames = new Set<string>();

  const posterShot = timeline.shots.find((s) => s.id === manifest.poster.shot_id)!;
  const posterTmp = join(args.cacheDir, "poster.tmp.webp");
  const posterRes = await runCmd([
    ff.ffmpeg,
    ...buildPosterFfmpegArgs(masterPath, posterTmp, manifest.poster, posterShot.startSec + manifest.poster.time_sec),
  ]);
  if (posterRes.exitCode !== 0) {
    throw new Error(`Poster encode failed:\n${posterRes.stderr}`);
  }
  const posterOut = await hashAndMove(posterTmp, outDir, "trailer-poster", "webp");
  if (posterOut.bytes > manifest.poster.max_bytes) {
    throw new Error(
      `Poster ${posterOut.fileName} is ${formatBytes(posterOut.bytes)}, over budget ${formatBytes(manifest.poster.max_bytes)}.`,
    );
  }
  keepNames.add(posterOut.fileName);
  log(`Poster: ${posterOut.fileName} (${formatBytes(posterOut.bytes)})`, args.json);

  const sources: Array<{
    id: string;
    src: string;
    mime: string;
    codec: VideoCodec;
    width: number;
    height: number;
    media: string;
    bytes: number;
    vmaf: number | null;
  }> = [];

  for (const tier of manifest.outputs.tiers) {
    const tmpOut = join(args.cacheDir, `${tier.id}.tmp.${tier.container}`);
    log(`Encoding ${tier.id} (${tier.width}x${tier.height} ${tier.codec} crf=${tier.crf})...`, args.json);
    const encRes = await runCmd([
      ff.ffmpeg,
      ...buildTierFfmpegArgs({
        masterPath,
        outPath: tmpOut,
        tier,
        fps: manifest.capture.fps,
        keyframeTimes: timeline.keyframeTimes,
        audioPath,
        opusKbps: manifest.audio.opus_kbps,
        aacKbps: manifest.audio.aac_kbps,
      }),
    ]);
    if (encRes.exitCode !== 0) {
      throw new Error(`Encode failed for ${tier.id}:\n${encRes.stderr}`);
    }
    const moved = await hashAndMove(tmpOut, outDir, `trailer-${tier.id}`, tier.container);
    if (moved.bytes > tier.max_bytes) {
      throw new Error(
        `Tier ${tier.id} (${moved.fileName}) is ${formatBytes(moved.bytes)}, over budget ${formatBytes(tier.max_bytes)}. Raise crf in manifest.json.`,
      );
    }
    keepNames.add(moved.fileName);
    const vmaf =
      args.vmaf && tier.width === manifest.capture.width && tier.height === manifest.capture.height
        ? await measureVmaf(ff.ffmpeg, moved.absPath, masterPath)
        : null;
    log(
      `  -> ${moved.fileName} (${formatBytes(moved.bytes)}${vmaf !== null ? `, VMAF ${vmaf}` : ""})`,
      args.json,
    );
    sources.push({
      id: tier.id,
      src: `${manifest.outputs.public_prefix}/${moved.fileName}`,
      mime: tier.mime,
      codec: tier.codec,
      width: tier.width,
      height: tier.height,
      media: tier.media,
      bytes: moved.bytes,
      vmaf,
    });
  }

  const pruned = await pruneStaleOutputs(outDir, keepNames);

  // Phase 4: Optional standalone social cut.
  let socialOut: string | null = null;
  if (args.social) {
    socialOut = resolve(REPO_ROOT, manifest.social.out_file);
    await mkdir(dirname(socialOut), { recursive: true });
    log(`Encoding social cut -> ${relative(REPO_ROOT, socialOut)}...`, args.json);
    const socRes = await runCmd([
      ff.ffmpeg,
      ...buildSocialFfmpegArgs(masterPath, socialOut, manifest, timeline, audioPath),
    ]);
    if (socRes.exitCode !== 0) {
      throw new Error(`Social cut encode failed:\n${socRes.stderr}`);
    }
  }

  // Phase 5: Emit committed TypeScript metadata for HeroTrailer.tsx.
  const generatedPath = resolve(REPO_ROOT, manifest.outputs.generated_ts);
  await mkdir(dirname(generatedPath), { recursive: true });
  const payload = {
    id: manifest.id,
    title: manifest.title,
    mcVersion: manifest.mc_version,
    seed: manifest.seed,
    shaderpack: manifest.shaderpack.primary,
    durationSec: timeline.totalSec,
    fps: manifest.capture.fps,
    hasAudio: Boolean(audioPath),
    poster: {
      src: `${manifest.outputs.public_prefix}/${posterOut.fileName}`,
      width: manifest.poster.width,
      height: manifest.poster.height,
      bytes: posterOut.bytes,
    },
    sources,
    chapters: timeline.chapters,
    captions: timeline.shots.map((s) => ({
      shotId: s.id,
      startSec: s.startSec,
      endSec: s.endSec,
      text: s.caption,
    })),
  };
  await writeFile(generatedPath, renderGeneratedTs(payload), "utf8");

  if (args.json) {
    process.stdout.write(
      JSON.stringify({ ok: true, ...payload, pruned, socialOut }, null, 2) + "\n",
    );
  } else {
    log(
      `Done. Wrote ${relative(REPO_ROOT, generatedPath).replace(/\\/g, "/")} ` +
        `(${sources.length} video tiers + poster, pruned ${pruned.length} stale file(s)).`,
      false,
    );
  }
}

if (import.meta.main) {
  main().catch((err) => {
    const msg = err instanceof Error ? err.message : String(err);
    process.stderr.write(`[trailer] ERROR: ${msg}\n`);
    process.exit(1);
  });
}
