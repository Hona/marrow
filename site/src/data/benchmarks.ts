import { RECEIPT_SUMMARY } from "../generated/receipts";

function numOrNull(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

export function formatMiB(bytes: number | null): string {
  return bytes == null || !Number.isFinite(bytes)
    ? "pending"
    : `${(bytes / (1024 * 1024)).toFixed(2)} MiB`;
}

export function formatMs(ms: number | null, digits = 3): string {
  return ms == null || !Number.isFinite(ms) ? "pending" : `${ms.toFixed(digits)} ms`;
}

export const RECEIPT_COUNT: number = RECEIPT_SUMMARY.count;

export interface TickBar {
  label: string;
  us: number | null;
  detail: string;
  accent?: boolean;
}

const marrowTickUs = numOrNull(RECEIPT_SUMMARY.siphon10k?.avgUs);
const javaDirectUs = numOrNull(RECEIPT_SUMMARY.java10k?.directRefAvgUs);
const javaHashMapUs = numOrNull(RECEIPT_SUMMARY.java10k?.avgUs);

const speedupVsHashMap =
  marrowTickUs !== null && marrowTickUs > 0 && javaHashMapUs !== null
    ? javaHashMapUs / marrowTickUs
    : null;

const speedupVsDirect =
  marrowTickUs !== null && marrowTickUs > 0 && javaDirectUs !== null
    ? javaDirectUs / marrowTickUs
    : null;

export const TICK_SUMMARY = {
  marrowUs: marrowTickUs,
  javaDirectUs,
  javaHashMapUs,
  speedupVsHashMap,
  speedupVsDirect,
  nodeCount: 10_000,
  edgeCount: 7_500,
  measuredTicks: 1_000,
  checksum: "62,670,352",
} as const;

export const TICK_BARS: TickBar[] = [
  {
    label: "Marrow SoA / CSR",
    us: marrowTickUs,
    detail: "0 B alloc",
    accent: true,
  },
  {
    label: "Java direct OOP",
    us: javaDirectUs,
    detail: speedupVsDirect !== null ? `${speedupVsDirect.toFixed(2)}x slower` : "0.8 B/tick",
  },
  {
    label: "Java HashMap",
    us: javaHashMapUs,
    detail: "180 KB/tick",
  },
];

// Pipeline metrics wired from RECEIPT_SUMMARY; absent or unmeasured values stay null.
export const PIPELINE_METRICS = {
  modCount: numOrNull(RECEIPT_SUMMARY.marrow200?.modCount),
  fuseColdMs: numOrNull(RECEIPT_SUMMARY.marrow200?.fuseColdMs),
  clotBytes: numOrNull(RECEIPT_SUMMARY.marrow200?.clotBytes),
  warmBootUs: numOrNull(RECEIPT_SUMMARY.marrow200?.warmBootUs),
  coldBootUs: numOrNull(RECEIPT_SUMMARY.marrow200?.coldBootUs),
  clotMmapUs: numOrNull(RECEIPT_SUMMARY.marrow200?.clotMmapUs),
  dispatch200Ns: numOrNull(RECEIPT_SUMMARY.marrow200?.dispatch200Ns),
  assetImportEntries: numOrNull(RECEIPT_SUMMARY.assetImport?.totalEntries),
  assetImportMs: numOrNull(RECEIPT_SUMMARY.assetImport?.importMs),
  assetImportArchives: numOrNull(RECEIPT_SUMMARY.assetImport?.archiveCount),
  assetImportFailedPngs: numOrNull(RECEIPT_SUMMARY.assetImport?.failedPngs),
  dllIncrementalSpikeMs: numOrNull(RECEIPT_SUMMARY.toolchainBaselines?.dllBuildIncrementalDevMs),
  endToEndReloadMs: null as number | null,
} as const;

export interface LoaderSizeRow {
  label: string;
  detail: string;
  bytes: number | null;
  accent?: boolean;
}

// Measured runtime core bytes from tests/bench/receipts/bundle_sizes.json.
export const LOADER_SIZES: readonly LoaderSizeRow[] = [
  {
    label: "Marrow core",
    detail: "Win x64 · DLL + JARs",
    bytes: numOrNull(RECEIPT_SUMMARY.marrowArtifacts?.runtimeCoreWinBytes),
    accent: true,
  },
  {
    label: "Fabric 0.19.3",
    detail: "Runtime libraries",
    bytes: numOrNull(RECEIPT_SUMMARY.loaders?.fabricBytes),
  },
  {
    label: "Cleanroom 0.6.11",
    detail: "Core JAR",
    bytes: numOrNull(RECEIPT_SUMMARY.loaders?.cleanroomBytes),
  },
  {
    label: "NeoForge 21.1.250",
    detail: "Runtime + universal",
    bytes: numOrNull(RECEIPT_SUMMARY.loaders?.neoforgeBytes),
  },
];

export type BenchMachineId = "blade" | "adais" | "air";

export interface UnshadedBenchRow {
  readonly id: string;
  readonly label: string;
  readonly medianFps: number;
  readonly p1LowFps: number;
  readonly rssPeakMb: number;
  readonly draws?: number;
  readonly deltaVsSodium?: string;
  readonly deltaVsVanilla?: string;
  readonly maeVsVanilla?: number;
  readonly highlight?: boolean;
}

export interface MachineBenchSuite {
  readonly id: BenchMachineId;
  readonly chipLabel: string;
  readonly metaLine: string;
  readonly vanillaFps: number;
  readonly vesselFps: number;
  readonly caption: string;
  readonly rows: readonly UnshadedBenchRow[];
}

export const M4_BENCH_META = {
  machine: "MacBook Air (Apple M4)",
  api: "OpenGL 4.1 (Metal)",
  mcVersion: "1.21.1",
  resolution: "1280x720",
  renderDistance: 12,
  java: "Java 21",
  lwjgl: "3.3.3",
  trials: 3,
  warmupFrames: 2000,
  measuredFrames: 300,
  commit: "6a13f406",
} as const;

export const M4_UNSHADED_BENCH: readonly UnshadedBenchRow[] = [
  {
    id: "sodium-stack",
    label: "Sodium stack",
    medianFps: 663.1,
    p1LowFps: 125.3,
    rssPeakMb: 2928,
    deltaVsVanilla: "+39.2%",
    maeVsVanilla: 0.0055,
    highlight: true,
  },
  {
    id: "vanilla",
    label: "Vanilla",
    medianFps: 476.4,
    p1LowFps: 119.8,
    rssPeakMb: 3717,
  },
  {
    id: "marrow-mdi",
    label: "Marrow + Vessel (GL 4.1)",
    medianFps: 445.9,
    p1LowFps: 123.9,
    rssPeakMb: 4284,
    draws: 47,
    deltaVsVanilla: "-6.4%",
    maeVsVanilla: 0.0062,
  },
  {
    id: "marrow-bare",
    label: "Marrow (bare)",
    medianFps: 444.2,
    p1LowFps: 119.4,
    rssPeakMb: 3786,
    deltaVsVanilla: "-6.8%",
    maeVsVanilla: 0.0007,
  },
];

// Idle-gated 3-trial interleaved marrow.ab_receipt/1 runs across blade, adais, and air (6a13f406).
export const UNSHADED_MACHINE_SUITES: readonly MachineBenchSuite[] = [
  {
    id: "blade",
    chipLabel: "RTX 3080 Ti",
    metaLine: "1920x1080 · RD 12 · OpenGL 4.6",
    vanillaFps: 696.1,
    vesselFps: 1118.7,
    caption:
      "RTX 3080 Ti Laptop · 1920x1080 · RD 12 · Java 21 · 3/3 settled trials (60 s cooldown) · 47 draws/frame · Sodium stack = Sodium + ImmediatelyFast + FerriteCore + ModernFix.",
    rows: [
      {
        id: "marrow-mdi",
        label: "Marrow + Vessel MDI",
        medianFps: 1118.7,
        p1LowFps: 419.5,
        rssPeakMb: 4723,
        draws: 47,
        deltaVsSodium: "+46.3%",
        deltaVsVanilla: "+60.7%",
        maeVsVanilla: 0.0067,
        highlight: true,
      },
      {
        id: "marrow-bare",
        label: "Marrow (bare)",
        medianFps: 892.1,
        p1LowFps: 323.7,
        rssPeakMb: 3629,
        deltaVsSodium: "+16.7%",
        deltaVsVanilla: "+28.2%",
        maeVsVanilla: 0.0006,
      },
      {
        id: "sodium-stack",
        label: "Sodium stack",
        medianFps: 764.5,
        p1LowFps: 217.4,
        rssPeakMb: 3083,
        deltaVsVanilla: "+9.8%",
        maeVsVanilla: 0.0039,
      },
      {
        id: "vanilla",
        label: "Vanilla",
        medianFps: 696.1,
        p1LowFps: 140.0,
        rssPeakMb: 3020,
      },
    ],
  },
  {
    id: "adais",
    chipLabel: "RTX 5070 Ti",
    metaLine: "1920x1080 · RD 12 · OpenGL 4.6",
    vanillaFps: 1098.5,
    vesselFps: 3935.5,
    caption:
      "Desktop RTX 5070 Ti · 1920x1080 · RD 12 · Java 21 · 3/3 settled trials · 47 draws/frame · 0.25 ms p50 frame time (standalone Arms A, B, and C).",
    rows: [
      {
        id: "marrow-mdi",
        label: "Marrow + Vessel MDI",
        medianFps: 3935.5,
        p1LowFps: 1740.6,
        rssPeakMb: 4073,
        draws: 47,
        deltaVsVanilla: "+258.3%",
        maeVsVanilla: 0.0067,
        highlight: true,
      },
      {
        id: "marrow-bare",
        label: "Marrow (bare)",
        medianFps: 1673.6,
        p1LowFps: 567.8,
        rssPeakMb: 3330,
        deltaVsVanilla: "+52.4%",
        maeVsVanilla: 0.0007,
      },
      {
        id: "vanilla",
        label: "Vanilla",
        medianFps: 1098.5,
        p1LowFps: 302.6,
        rssPeakMb: 3226,
      },
    ],
  },
  {
    id: "air",
    chipLabel: "Apple M4",
    metaLine: "1280x720 Retina · RD 12 · OpenGL 4.1",
    vanillaFps: 476.4,
    vesselFps: 445.9,
    caption:
      "MacBook Air (Apple M4, fanless) · 1280x720 Retina · RD 12 · Java 21 · 3/3 settled trials (180 s cooldown) · 47 draws/frame on macOS OpenGL 4.1 Core fallback (no GL 4.3 MDI).",
    rows: M4_UNSHADED_BENCH,
  },
];

export interface ShadedBenchPair {
  readonly id: "bsl" | "makeup";
  readonly pack: string;
  readonly irisFps: number;
  readonly irisP1: number;
  readonly irisAvgFps: number;
  readonly marrowFps: number;
  readonly marrowP1: number;
  readonly marrowAvgFps: number;
  readonly delta: string;
  readonly maeVsIris: number;
}

// Cool chassis, 3/3 idle-gated trials (commit aada413c).
export const M4_SHADED_BENCH: readonly ShadedBenchPair[] = [
  {
    id: "bsl",
    pack: "BSL v10.1.1",
    irisFps: 117.1,
    irisP1: 53.6,
    irisAvgFps: 105.3,
    marrowFps: 63.8,
    marrowP1: 37.9,
    marrowAvgFps: 64.7,
    delta: "-45.5%",
    maeVsIris: 0.0372,
  },
  {
    id: "makeup",
    pack: "MakeUp 9.6b",
    irisFps: 160.5,
    irisP1: 76.7,
    irisAvgFps: 142.2,
    marrowFps: 82.7,
    marrowP1: 47.0,
    marrowAvgFps: 81.0,
    delta: "-48.5%",
    maeVsIris: 0.0424,
  },
];