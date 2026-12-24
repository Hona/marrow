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

export function formatPctDelta(value: number, base: number): string {
  const pct = ((value - base) / base) * 100;
  return `${pct >= 0 ? "+" : ""}${pct.toFixed(1)}%`;
}

export const RECEIPTS_REPO_URL = "https://github.com/MarrowMC/marrow/tree/main/tests/bench/receipts";

export type BenchMachineId = "adais" | "blade" | "air";

export interface UnshadedBenchRow {
  readonly id: string;
  readonly label: string;
  readonly medianFps: number;
  readonly avgFps?: number;
  readonly p1LowFps: number;
  readonly rssPeakMb: number | null;
  readonly vramPeakMib?: number;
  readonly fpsPerWatt?: number;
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
  readonly archived?: boolean;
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

// adais: exact median-of-3 values from tests/bench/receipts/mc264_adais_1080p_bloodstream_v2.json
// (MC 26.4.1 Vulkan, 3/3 strictly interleaved snake, 10 s sample, strict idle gate, commit ef6011b6).
// blade and air: archived preliminary MC 1.21.1 OpenGL 10 s unified bench-probe.jar runs.
export const UNSHADED_MACHINE_SUITES: readonly MachineBenchSuite[] = [
  {
    id: "adais",
    chipLabel: "RTX 5070 Ti",
    metaLine: "MC 26.4.1 Vulkan · 1920x1080 · RD 12 · 3/3 interleaved",
    vanillaFps: 1429.39,
    vesselFps: 2657.45,
    caption:
      "RTX 5070 Ti (NVIDIA 617.42) · Ryzen 9 9950X3D · MC 26.4.1 Vulkan · S1_water (seed 2641) · 1920x1080 · RD 12 · 10 s sample · 3-trial interleaved snake · strict idle gate · ZGC 4 GiB · commit ef6011b6 (built from af2c591b). Headline shows median FPS (matching archived rows); avg FPS and PDH peak VRAM appear below each label. Scene shown: Vanilla 26.4.1 S1_water (Marrow + Vessel MAE 0.22/255 vs Vanilla).",
    rows: [
      {
        "id": "marrow-vessel",
        "label": "Marrow + Vessel",
        "medianFps": 2657.45,
        "avgFps": 2350.89,
        "p1LowFps": 1200.77,
        "rssPeakMb": null,
        "vramPeakMib": 312.3,
        "fpsPerWatt": 19.812,
        "deltaVsSodium": "+65.5%",
        "deltaVsVanilla": "+85.9%",
        "highlight": true
      },
      {
        "id": "fabric-sodium",
        "label": "Fabric + Sodium 0.9.4",
        "medianFps": 1605.39,
        "avgFps": 1502.67,
        "p1LowFps": 717.41,
        "rssPeakMb": null,
        "vramPeakMib": 489.2,
        "fpsPerWatt": 14.961,
        "deltaVsVanilla": "+12.3%"
      },
      {
        "id": "vanilla",
        "label": "Vanilla 26.4.1",
        "medianFps": 1429.39,
        "avgFps": 1338.88,
        "p1LowFps": 608.05,
        "rssPeakMb": null,
        "vramPeakMib": 489.2,
        "fpsPerWatt": 12.484
      },
      {
        "id": "marrow-bare",
        "label": "Marrow (bare)",
        "medianFps": 1375.71,
        "avgFps": 1278.2,
        "p1LowFps": 563.32,
        "rssPeakMb": null,
        "vramPeakMib": 489.2,
        "fpsPerWatt": 12.219,
        "deltaVsVanilla": "-3.8%"
      }
    ],
  },
  {
    id: "blade",
    chipLabel: "RTX 3080 Ti (1.21.1)",
    metaLine: "Archived MC 1.21.1 OpenGL 4.6 · 1920x1080 · RD 12",
    archived: true,
    vanillaFps: 368.1,
    vesselFps: 482.8,
    caption:
      "Archived MC 1.21.1 OpenGL 4.6 run · RTX 3080 Ti Laptop · 1920x1080 · RD 12 · Java 21 · LWJGL 3.3.3 · single 10 s unified bench-probe run (waitChunks=true) · Sodium stack = Sodium + ImmediatelyFast + FerriteCore + ModernFix.",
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
    chipLabel: "Apple M4 (1.21.1)",
    metaLine: "Archived MC 1.21.1 OpenGL 4.1 · 1280x720 · RD 12",
    archived: true,
    vanillaFps: 502.2,
    vesselFps: 552.0,
    caption:
      "Archived MC 1.21.1 OpenGL 4.1 Core over Metal run · MacBook Air (Apple M4, fanless) · 1280x720 · RD 12 · Java 21 · LWJGL 3.3.3 · single 10 s unified bench-probe run (waitChunks=true).",
    rows: M4_UNSHADED_BENCH,
  },
];

export type ShaderBenchResId = "1080p" | "1440p-uw";
export type ShaderZipPackId = "compr" | "compu" | "bsl" | "makeup";

export interface ShaderArmMetrics {
  readonly avgFps: number;
  readonly medFps: number;
  readonly p1LowFps: number;
  readonly vramPeakMib: number;
  readonly fpsPerWatt: number;
  readonly validTrials: number;
  readonly totalTrials: number;
}

export interface ShaderZipBenchPair {
  readonly id: ShaderZipPackId;
  readonly pack: string;
  readonly short: string;
  readonly irisSrc: string;
  readonly marrowSrc: string;
  /** Measured 0..1 MAE vs Iris 1.12.5 on S1_water 1920x1080; null at 3440x1440. */
  readonly maeVsIris: number | null;
  readonly parityNote: string;
  readonly iris: ShaderArmMetrics;
  readonly marrow: ShaderArmMetrics;
}

export interface NativeShaderBenchRow extends ShaderArmMetrics {
  readonly id: string;
  readonly label: string;
  readonly stack: "bloodstream" | "iris";
}

export interface ShaderBenchSuite {
  readonly id: ShaderBenchResId;
  readonly label: string;
  readonly receiptFile: string;
  readonly validSummary: string;
  readonly zipPairs: readonly ShaderZipBenchPair[];
  readonly nativeRows: readonly NativeShaderBenchRow[];
}

// Exact median-of-valid-trials values from tests/bench/receipts/mc264_adais_{1080p,1440p_uw}_bloodstream_v2.json.
// VRAM is Windows PDH per-process dedicated GPU memory peak (pdh_vram_peak_mib).
export const MC264_SHADER_SUITES: Record<ShaderBenchResId, ShaderBenchSuite> = {
  "1080p": {
    "id": "1080p",
    "label": "1920x1080",
    "receiptFile": "mc264_adais_1080p_bloodstream_v2.json",
    "validSummary": "66/66 valid (3/3 per arm)",
    "zipPairs": [
      {
        "id": "compr",
        "pack": "Complementary Reimagined r5.10.1",
        "short": "Comp. Reimagined",
        "irisSrc": "/media/bs-264-compr-iris.webp",
        "marrowSrc": "/media/bs-264-compr-marrow.webp",
        "maeVsIris": 0.0111,
        "parityNote": "28/29 passes (4-MRT) · MAE 0.0111 · PSNR 33.1 dB · SSIM 0.887",
        "iris": {
          "avgFps": 306.49,
          "medFps": 314.63,
          "p1LowFps": 219.25,
          "vramPeakMib": 1087.7,
          "fpsPerWatt": 1.794,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 409.46,
          "medFps": 409.9,
          "p1LowFps": 331.9,
          "vramPeakMib": 621.3,
          "fpsPerWatt": 1.975,
          "validTrials": 3,
          "totalTrials": 3
        }
      },
      {
        "id": "compu",
        "pack": "Complementary Unbound r5.10.1",
        "short": "Comp. Unbound",
        "irisSrc": "/media/bs-264-compu-iris.webp",
        "marrowSrc": "/media/bs-264-compu-marrow.webp",
        "maeVsIris": 0.0405,
        "parityNote": "28/29 passes (4-MRT) · MAE 0.0405 · PSNR 22.7 dB · SSIM 0.866",
        "iris": {
          "avgFps": 292.23,
          "medFps": 298.86,
          "p1LowFps": 215.14,
          "vramPeakMib": 1087.7,
          "fpsPerWatt": 1.682,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 408.85,
          "medFps": 409.13,
          "p1LowFps": 334.82,
          "vramPeakMib": 619.7,
          "fpsPerWatt": 1.94,
          "validTrials": 3,
          "totalTrials": 3
        }
      },
      {
        "id": "bsl",
        "pack": "BSL v10.1.10",
        "short": "BSL 10.1.10",
        "irisSrc": "/media/bs-264-bsl-iris.webp",
        "marrowSrc": "/media/bs-264-bsl-marrow.webp",
        "maeVsIris": 0.0408,
        "parityNote": "28/28 passes · MAE 0.0408 · PSNR 23.8 dB · SSIM 0.923",
        "iris": {
          "avgFps": 328.21,
          "medFps": 340.25,
          "p1LowFps": 214.69,
          "vramPeakMib": 985.6,
          "fpsPerWatt": 1.962,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 405.78,
          "medFps": 408.79,
          "p1LowFps": 313.26,
          "vramPeakMib": 531.9,
          "fpsPerWatt": 1.997,
          "validTrials": 3,
          "totalTrials": 3
        }
      },
      {
        "id": "makeup",
        "pack": "MakeUp-UltraFast 9.6b",
        "short": "MakeUp 9.6b",
        "irisSrc": "/media/bs-264-makeup-iris.webp",
        "marrowSrc": "/media/bs-264-makeup-marrow.webp",
        "maeVsIris": 0.0344,
        "parityNote": "25/25 passes · MAE 0.0344 · PSNR 25.0 dB · SSIM 0.784",
        "iris": {
          "avgFps": 450.03,
          "medFps": 473.19,
          "p1LowFps": 279.15,
          "vramPeakMib": 898,
          "fpsPerWatt": 3.294,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 638.04,
          "medFps": 659.94,
          "p1LowFps": 491.57,
          "vramPeakMib": 473.1,
          "fpsPerWatt": 3.507,
          "validTrials": 3,
          "totalTrials": 3
        }
      }
    ],
    "nativeRows": [
      {
        "id": "bs-flashline",
        "label": "Flashline Flash",
        "stack": "bloodstream",
        "avgFps": 818.18,
        "medFps": 850.52,
        "p1LowFps": 641.97,
        "vramPeakMib": 556.6,
        "fpsPerWatt": 4.439,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-mellow",
        "label": "Mellow 3.5.1 (no shadows)",
        "stack": "iris",
        "avgFps": 672.27,
        "medFps": 759.53,
        "p1LowFps": 305.12,
        "vramPeakMib": 836.4,
        "fpsPerWatt": 6.68,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "bs-solstice-artery",
        "label": "Solstice Artery",
        "stack": "bloodstream",
        "avgFps": 567.9,
        "medFps": 587.91,
        "p1LowFps": 462.51,
        "vramPeakMib": 568.6,
        "fpsPerWatt": 2.654,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "bs-aetherblock-crimson",
        "label": "Aetherblock Crimson",
        "stack": "bloodstream",
        "avgFps": 509.72,
        "medFps": 522.34,
        "p1LowFps": 420.27,
        "vramPeakMib": 596.7,
        "fpsPerWatt": 2.386,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "bs-solstice-crimson",
        "label": "Solstice Crimson",
        "stack": "bloodstream",
        "avgFps": 502.33,
        "medFps": 514.35,
        "p1LowFps": 419.71,
        "vramPeakMib": 596.6,
        "fpsPerWatt": 2.36,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "bs-solstice-nocache",
        "label": "Solstice Crimson (no shadow cache)",
        "stack": "bloodstream",
        "avgFps": 450.36,
        "medFps": 460.53,
        "p1LowFps": 313.03,
        "vramPeakMib": 596.6,
        "fpsPerWatt": 2.172,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-makeup",
        "label": "MakeUp 9.6b",
        "stack": "iris",
        "avgFps": 450.03,
        "medFps": 473.19,
        "p1LowFps": 279.15,
        "vramPeakMib": 898,
        "fpsPerWatt": 3.294,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "bs-solstice-overdrive",
        "label": "Solstice Overdrive",
        "stack": "bloodstream",
        "avgFps": 435.8,
        "medFps": 443.39,
        "p1LowFps": 338.8,
        "vramPeakMib": 628.7,
        "fpsPerWatt": 2.083,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "bs-solstice-bare",
        "label": "Solstice Crimson (no Vessel)",
        "stack": "bloodstream",
        "avgFps": 365.43,
        "medFps": 376.56,
        "p1LowFps": 244.47,
        "vramPeakMib": 660.7,
        "fpsPerWatt": 2.179,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-bsl",
        "label": "BSL 10.1.10",
        "stack": "iris",
        "avgFps": 328.21,
        "medFps": 340.25,
        "p1LowFps": 214.69,
        "vramPeakMib": 985.6,
        "fpsPerWatt": 1.962,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-compr",
        "label": "Comp. Reimagined r5.10.1",
        "stack": "iris",
        "avgFps": 306.49,
        "medFps": 314.63,
        "p1LowFps": 219.25,
        "vramPeakMib": 1087.7,
        "fpsPerWatt": 1.794,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-photon",
        "label": "photon v1.4",
        "stack": "iris",
        "avgFps": 302.28,
        "medFps": 310.45,
        "p1LowFps": 216.47,
        "vramPeakMib": 1196,
        "fpsPerWatt": 1.95,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-compu",
        "label": "Comp. Unbound r5.10.1",
        "stack": "iris",
        "avgFps": 292.23,
        "medFps": 298.86,
        "p1LowFps": 215.14,
        "vramPeakMib": 1087.7,
        "fpsPerWatt": 1.682,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-bliss",
        "label": "Bliss 2.1.2",
        "stack": "iris",
        "avgFps": 288.29,
        "medFps": 301.95,
        "p1LowFps": 181.38,
        "vramPeakMib": 1404.9,
        "fpsPerWatt": 1.773,
        "validTrials": 3,
        "totalTrials": 3
      }
    ]
  },
  "1440p-uw": {
    "id": "1440p-uw",
    "label": "3440x1440",
    "receiptFile": "mc264_adais_1440p_uw_bloodstream_v2.json",
    "validSummary": "39/42 valid (3 trials excluded for concurrent_javaw_detected; 2/3 arms marked)",
    "zipPairs": [
      {
        "id": "compr",
        "pack": "Complementary Reimagined r5.10.1",
        "short": "Comp. Reimagined",
        "irisSrc": "/media/bs-264-compr-iris.webp",
        "marrowSrc": "/media/bs-264-compr-marrow.webp",
        "maeVsIris": null,
        "parityNote": "28/29 passes (4-MRT) · MAE 0.0111 · PSNR 33.1 dB · SSIM 0.887",
        "iris": {
          "avgFps": 176.27,
          "medFps": 180.25,
          "p1LowFps": 128.15,
          "vramPeakMib": 1596.2,
          "fpsPerWatt": 0.899,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 214.06,
          "medFps": 215.01,
          "p1LowFps": 192.63,
          "vramPeakMib": 1095,
          "fpsPerWatt": 0.92,
          "validTrials": 3,
          "totalTrials": 3
        }
      },
      {
        "id": "compu",
        "pack": "Complementary Unbound r5.10.1",
        "short": "Comp. Unbound",
        "irisSrc": "/media/bs-264-compu-iris.webp",
        "marrowSrc": "/media/bs-264-compu-marrow.webp",
        "maeVsIris": null,
        "parityNote": "28/29 passes (4-MRT) · MAE 0.0405 · PSNR 22.7 dB · SSIM 0.866",
        "iris": {
          "avgFps": 148.88,
          "medFps": 156.26,
          "p1LowFps": 94.63,
          "vramPeakMib": 1594.5,
          "fpsPerWatt": 0.817,
          "validTrials": 2,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 207.86,
          "medFps": 208.48,
          "p1LowFps": 186.9,
          "vramPeakMib": 1089.2,
          "fpsPerWatt": 0.897,
          "validTrials": 2,
          "totalTrials": 3
        }
      },
      {
        "id": "bsl",
        "pack": "BSL v10.1.10",
        "short": "BSL 10.1.10",
        "irisSrc": "/media/bs-264-bsl-iris.webp",
        "marrowSrc": "/media/bs-264-bsl-marrow.webp",
        "maeVsIris": null,
        "parityNote": "28/28 passes · MAE 0.0408 · PSNR 23.8 dB · SSIM 0.923",
        "iris": {
          "avgFps": 193.9,
          "medFps": 204.8,
          "p1LowFps": 144.86,
          "vramPeakMib": 1381.4,
          "fpsPerWatt": 1,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 207.44,
          "medFps": 211.06,
          "p1LowFps": 155.33,
          "vramPeakMib": 880.1,
          "fpsPerWatt": 0.928,
          "validTrials": 3,
          "totalTrials": 3
        }
      },
      {
        "id": "makeup",
        "pack": "MakeUp-UltraFast 9.6b",
        "short": "MakeUp 9.6b",
        "irisSrc": "/media/bs-264-makeup-iris.webp",
        "marrowSrc": "/media/bs-264-makeup-marrow.webp",
        "maeVsIris": null,
        "parityNote": "25/25 passes · MAE 0.0344 · PSNR 25.0 dB · SSIM 0.784",
        "iris": {
          "avgFps": 275.8,
          "medFps": 282.82,
          "p1LowFps": 198.84,
          "vramPeakMib": 1318.9,
          "fpsPerWatt": 1.649,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 330.65,
          "medFps": 331.42,
          "p1LowFps": 283.96,
          "vramPeakMib": 823.7,
          "fpsPerWatt": 1.626,
          "validTrials": 3,
          "totalTrials": 3
        }
      }
    ],
    "nativeRows": [
      {
        "id": "bs-flashline",
        "label": "Flashline Flash",
        "stack": "bloodstream",
        "avgFps": 427.05,
        "medFps": 433.47,
        "p1LowFps": 358.74,
        "vramPeakMib": 845.75,
        "fpsPerWatt": 2.102,
        "validTrials": 2,
        "totalTrials": 3
      },
      {
        "id": "iris-makeup",
        "label": "MakeUp 9.6b",
        "stack": "iris",
        "avgFps": 275.8,
        "medFps": 282.82,
        "p1LowFps": 198.84,
        "vramPeakMib": 1318.9,
        "fpsPerWatt": 1.649,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "bs-solstice-artery",
        "label": "Solstice Artery",
        "stack": "bloodstream",
        "avgFps": 272.91,
        "medFps": 273.79,
        "p1LowFps": 242.39,
        "vramPeakMib": 859.8,
        "fpsPerWatt": 1.17,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "bs-solstice-crimson",
        "label": "Solstice Crimson",
        "stack": "bloodstream",
        "avgFps": 247.08,
        "medFps": 248.77,
        "p1LowFps": 217.9,
        "vramPeakMib": 887.8,
        "fpsPerWatt": 1.063,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "bs-solstice-nocache",
        "label": "Solstice Crimson (no shadow cache)",
        "stack": "bloodstream",
        "avgFps": 241.19,
        "medFps": 241.84,
        "p1LowFps": 218.19,
        "vramPeakMib": 887.8,
        "fpsPerWatt": 1.024,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "bs-solstice-bare",
        "label": "Solstice Crimson (no Vessel)",
        "stack": "bloodstream",
        "avgFps": 202.59,
        "medFps": 207.39,
        "p1LowFps": 144.79,
        "vramPeakMib": 951.8,
        "fpsPerWatt": 1.02,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-bsl",
        "label": "BSL 10.1.10",
        "stack": "iris",
        "avgFps": 193.9,
        "medFps": 204.8,
        "p1LowFps": 144.86,
        "vramPeakMib": 1381.4,
        "fpsPerWatt": 1,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-compr",
        "label": "Comp. Reimagined r5.10.1",
        "stack": "iris",
        "avgFps": 176.27,
        "medFps": 180.25,
        "p1LowFps": 128.15,
        "vramPeakMib": 1596.2,
        "fpsPerWatt": 0.899,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-compu",
        "label": "Comp. Unbound r5.10.1",
        "stack": "iris",
        "avgFps": 148.88,
        "medFps": 156.26,
        "p1LowFps": 94.63,
        "vramPeakMib": 1594.5,
        "fpsPerWatt": 0.817,
        "validTrials": 2,
        "totalTrials": 3
      }
    ]
  }
};

export const MC264_SHADER_RES_ORDER: readonly ShaderBenchResId[] = ["1080p", "1440p-uw"];
