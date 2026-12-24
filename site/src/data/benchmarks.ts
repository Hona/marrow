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

export type BenchMachineId = "blade" | "air";

export interface UnshadedBenchRow {
  readonly id: string;
  readonly label: string;
  readonly medianFps: number;
  readonly p1LowFps: number;
  readonly rssPeakMb: number | null;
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
  trials: 1,
  warmupFrames: 500,
  durationMs: 10_000,
} as const;

export const M4_UNSHADED_BENCH: readonly UnshadedBenchRow[] = [
  {
    id: "sodium-stack",
    label: "Sodium stack",
    medianFps: 724.0,
    p1LowFps: 287.1,
    rssPeakMb: 3100,
    deltaVsVanilla: "+44.2%",
    highlight: true,
  },
  {
    id: "marrow-mdi",
    label: "Marrow + Vessel (GL 4.1)",
    medianFps: 552.0,
    p1LowFps: 176.2,
    rssPeakMb: 5200,
    deltaVsSodium: "-23.8%",
    deltaVsVanilla: "+9.9%",
  },
  {
    id: "vanilla",
    label: "Vanilla",
    medianFps: 502.2,
    p1LowFps: 216.0,
    rssPeakMb: null,
  },
  {
    id: "marrow-bare",
    label: "Marrow (bare)",
    medianFps: 454.3,
    p1LowFps: 206.1,
    rssPeakMb: null,
    deltaVsVanilla: "-9.5%",
  },
];

// Preliminary 10 s unified bench-probe.jar runs (glfwSwapBuffers, Java 21, LWJGL 3.3.3, waitChunks=true).
// Formal 3-trial interleaved receipts are pending; earlier asymmetric-timer receipts were retracted.
export const UNSHADED_MACHINE_SUITES: readonly MachineBenchSuite[] = [
  {
    id: "blade",
    chipLabel: "RTX 3080 Ti",
    metaLine: "1920x1080 · RD 12 · OpenGL 4.6",
    vanillaFps: 368.1,
    vesselFps: 482.8,
    caption:
      "RTX 3080 Ti Laptop · 1920x1080 · RD 12 · Java 21 · LWJGL 3.3.3 · preliminary 10 s unified bench-probe run (waitChunks=true; 3-trial receipt pending) · Sodium stack = Sodium + ImmediatelyFast + FerriteCore + ModernFix.",
    rows: [
      {
        id: "sodium-stack",
        label: "Sodium stack",
        medianFps: 1672.5,
        p1LowFps: 523.5,
        rssPeakMb: null,
        deltaVsVanilla: "+354.4%",
        highlight: true,
      },
      {
        id: "marrow-mdi",
        label: "Marrow + Vessel MDI",
        medianFps: 482.8,
        p1LowFps: 264.8,
        rssPeakMb: null,
        deltaVsSodium: "-71.1%",
        deltaVsVanilla: "+31.2%",
      },
      {
        id: "vanilla",
        label: "Vanilla",
        medianFps: 368.1,
        p1LowFps: 267.8,
        rssPeakMb: null,
      },
      {
        id: "marrow-bare",
        label: "Marrow (bare)",
        medianFps: 364.1,
        p1LowFps: 263.8,
        rssPeakMb: null,
        deltaVsVanilla: "-1.1%",
      },
    ],
  },
  {
    id: "air",
    chipLabel: "Apple M4",
    metaLine: "1280x720 · RD 12 · OpenGL 4.1",
    vanillaFps: 502.2,
    vesselFps: 552.0,
    caption:
      "MacBook Air (Apple M4, fanless) · 1280x720 · RD 12 · Java 21 · LWJGL 3.3.3 · preliminary 10 s unified bench-probe run (waitChunks=true; 3-trial receipt pending) · OpenGL 4.1 Core over Metal.",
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
    maeVsIris: 0.0266,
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
    maeVsIris: 0.0526,
  },
];