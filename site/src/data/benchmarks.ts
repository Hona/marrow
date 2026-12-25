import {
  RECEIPT_SUMMARY,
  type ReceiptMc264Arm,
  type ReceiptMc264Machine,
  type ReceiptMc264MachineId,
} from "../generated/receipts";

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

export type BenchMachineId = ReceiptMc264MachineId;

export type UnshadedScenarioKind =
  | "default"
  | "dxgi"
  | "offscreen"
  | "res-up"
  | "high-rd"
  | "pan"
  | "fly"
  | "hud"
  | "swapchain";

export interface UnshadedBenchRow {
  readonly id: string;
  readonly label: string;
  readonly avgFps: number;
  readonly medianFps: number;
  readonly p1LowFps: number;
  /** Peak RSS (MiB) on Windows/Linux, or peak memory footprint (MiB, /usr/bin/time -l) on macOS. */
  readonly memPeakMib: number | null;
  /** Per-process WDDM dedicated VRAM (adais) or app VRAM delta above idle (blade), in MiB. */
  readonly vramPeakMib?: number;
  readonly validTrials: number;
  readonly totalTrials: number;
  readonly deltaVsSodium?: string;
  readonly sodiumDeltaLabel?: string;
  readonly deltaVsVanilla?: string;
  readonly maeVsVanilla?: number;
  readonly highlight?: boolean;
}

export interface UnshadedScenario {
  readonly id: string;
  readonly kind: UnshadedScenarioKind;
  readonly chipLabel: string;
  readonly chipTitle?: string;
  readonly metaLine: string;
  readonly capped?: boolean;
  readonly cleanTrials: number;
  readonly targetTrials: number;
  readonly maxArmTarget: number;
  readonly vanillaFps: number;
  readonly vesselFps: number;
  readonly rows: readonly UnshadedBenchRow[];
}

export interface MachineBenchSuite {
  readonly id: BenchMachineId;
  readonly chipLabel: string;
  readonly receiptFile: string;
  readonly extraReceiptFile?: string;
  readonly caption: string;
  readonly scenarios: readonly UnshadedScenario[];
}

interface ScenarioSpec {
  readonly id: string;
  readonly kind: UnshadedScenarioKind;
  readonly chipLabel: string;
  readonly chipTitle?: string;
  readonly metaLine: string;
  readonly capped?: boolean;
  readonly vesselArm: string;
}

const ARM_LABELS: Readonly<Record<BenchMachineId, Readonly<Record<string, string>>>> = {
  adais: {
    marrow_vessel_vk: "Marrow + Vessel",
    sodium_stack_vk: "Fabric + Sodium stack",
    sodium_vk: "Fabric + Sodium 0.9.4",
    sodium_gl: "Fabric + Sodium 0.9.4 (GL)",
    vanilla_vk: "Vanilla 26.4.1",
    marrow_bare_vk: "Marrow (bare)",
  },
  blade: {
    marrow_vessel_vk: "Marrow + Vessel",
    sodium_stack_vk: "Fabric + Sodium stack",
    sodium_vk: "Fabric + Sodium 0.9.4",
    sodium_gl: "Fabric + Sodium 0.9.4 (GL)",
    vanilla_vk: "Vanilla 26.4.1",
    marrow_bare_vk: "Marrow (bare)",
  },
  air: {
    marrow_vessel_metal: "Marrow + Vessel (Metal 3)",
    marrow_vessel_vk: "Marrow + Vessel (MoltenVK)",
    sodium_stack_vk: "Sodium stack (MoltenVK)",
    sodium_vk: "Sodium 0.9.4 (MoltenVK)",
    sodium_gl: "Sodium 0.9.4 (OpenGL)",
    marrow_bare_metal: "Marrow bare (Metal 3)",
    vanilla_vk: "Vanilla 26.4.1 (MoltenVK)",
  },
  vps: {
    marrow_vessel_vk: "Marrow + Vessel (Lavapipe)",
    sodium_gl: "Sodium 0.9.4 (llvmpipe GL)",
    sodium_vk: "Sodium 0.9.4 (Lavapipe)",
    vanilla_gl: "Vanilla 26.4.1 (llvmpipe GL)",
    marrow_bare_vk: "Marrow bare (Lavapipe)",
    vanilla_vk: "Vanilla 26.4.1 (Lavapipe)",
  },
};

function hasMeasuredFps(
  arm: ReceiptMc264Arm | undefined
): arm is ReceiptMc264Arm & { avgFps: number; medFps: number; p1LowFps: number } {
  return (
    arm !== undefined &&
    arm.nClean > 0 &&
    arm.avgFps !== null &&
    arm.medFps !== null &&
    arm.p1LowFps !== null
  );
}

function buildScenario(
  machineId: BenchMachineId,
  machine: ReceiptMc264Machine | null,
  spec: ScenarioSpec
): UnshadedScenario | null {
  const suite = machine?.suites[spec.id];
  if (!suite) return null;
  const labels = ARM_LABELS[machineId];
  const vanillaArm = suite.arms.vanilla_vk;
  const sodiumVkArm = suite.arms.sodium_vk;
  const vesselArm = suite.arms[spec.vesselArm];
  if (!hasMeasuredFps(vanillaArm) || !hasMeasuredFps(vesselArm)) return null;

  const hasSodiumGl = hasMeasuredFps(suite.arms.sodium_gl);
  const sodiumLabel = hasSodiumGl ? "Sodium VK" : "Sodium";
  const measuredEntries = Object.entries(suite.arms).filter(
    (entry): entry is [string, ReceiptMc264Arm & { avgFps: number; medFps: number; p1LowFps: number }] =>
      hasMeasuredFps(entry[1])
  );
  const maxAvg = Math.max(...measuredEntries.map(([, a]) => a.avgFps));
  const maxArmTarget = Math.max(...measuredEntries.map(([, a]) => a.nTarget));

  const rows: UnshadedBenchRow[] = measuredEntries
    .map(([armId, arm]) => {
      const isVessel = armId.startsWith("marrow_vessel_");
      const isVanillaBase = armId === "vanilla_vk";
      const memPeakMib =
        (machineId === "air" ? arm.footprintPeakMib : arm.rssPeakMib) ?? null;
      return {
        id: armId,
        label: labels[armId] ?? armId,
        avgFps: arm.avgFps,
        medianFps: arm.medFps,
        p1LowFps: arm.p1LowFps,
        memPeakMib,
        vramPeakMib: arm.vramAppMib,
        validTrials: arm.nClean,
        totalTrials: arm.nTarget,
        deltaVsVanilla: isVanillaBase ? undefined : formatPctDelta(arm.avgFps, vanillaArm.avgFps),
        deltaVsSodium:
          isVessel && hasMeasuredFps(sodiumVkArm)
            ? formatPctDelta(arm.avgFps, sodiumVkArm.avgFps)
            : undefined,
        sodiumDeltaLabel: isVessel && hasMeasuredFps(sodiumVkArm) ? sodiumLabel : undefined,
        maeVsVanilla: !isVanillaBase ? arm.maeFull255 : undefined,
        highlight: !spec.capped && arm.avgFps === maxAvg,
      };
    })
    .sort((a, b) => b.avgFps - a.avgFps || b.p1LowFps - a.p1LowFps);

  return {
    id: spec.id,
    kind: spec.kind,
    chipLabel: spec.chipLabel,
    chipTitle: spec.chipTitle,
    metaLine: spec.metaLine,
    capped: spec.capped,
    cleanTrials: suite.cleanTrials,
    targetTrials: suite.targetTrials,
    maxArmTarget,
    vanillaFps: vanillaArm.avgFps,
    vesselFps: vesselArm.avgFps,
    rows,
  };
}

function buildMachineSuite(
  id: BenchMachineId,
  chipLabel: string,
  fallbackFile: string,
  caption: string,
  specs: readonly ScenarioSpec[],
  extraReceiptFile?: string
): MachineBenchSuite {
  const machine = RECEIPT_SUMMARY.mc264Unshaded[id];
  const scenarios = specs
    .map((spec) => buildScenario(id, machine, spec))
    .filter((s): s is UnshadedScenario => s !== null);
  return {
    id,
    chipLabel,
    receiptFile: machine?.file ?? fallbackFile,
    extraReceiptFile,
    caption,
    scenarios,
  };
}

// Built directly from RECEIPT_SUMMARY.mc264Unshaded (marrow.mc264_receipt/2, commit d3f39e78,
// vessel 2a18606, MC 26.4.1, world bench264 seed 2641). Zero hand-typed FPS values.
export const UNSHADED_MACHINE_SUITES: readonly MachineBenchSuite[] = [
  buildMachineSuite(
    "adais",
    "RTX 5070 Ti",
    "mc264_adais_1080p.json",
    "RTX 5070 Ti (NVIDIA 617.42, Vulkan 1.4.351) · Ryzen 9 9950X3D · MC 26.4.1 Vulkan · bench264 (seed 2641) · 10 s sample · G1GC 4 GiB · marrow d3f39e78 (0.3.6 + #355) · vessel 2a18606. Partial receipt: 29/94 clean trials (S1 13/15, S2 14/15, S3 2/12; zero dirty runs mixed in; remaining suites pending an idle window). VRAM is per-process WDDM dedicated GPU memory on S1 (265 vs 457 vs 553 MiB); GiB is peak RSS. Complete 97/97 prior receipt at df001cf7 (mc264_adais_1080p_df001cf7.json): 10,210.9 avg FPS offscreen, 9,299.4 RD 24 offscreen, 3,418.3 at 3440x1440 DXGI; only fly_dxgi trailed (pre-#355). Separate S1_water baseline lives in mc264_adais_1080p_bloodstream_v2.json.",
    [
      {
        id: "s1_1080p_rd12_vk",
        kind: "default",
        chipLabel: "Default VK",
        metaLine: "MC 26.4.1 Vulkan · 1920x1080 · RD 12 · 13/15 clean (partial)",
        vesselArm: "marrow_vessel_vk",
      },
      {
        id: "s2_1080p_rd12_dxgi",
        kind: "dxgi",
        chipLabel: "DXGI flip",
        metaLine: "MC 26.4.1 Vulkan (DXGI flip) · 1920x1080 · RD 12 · 14/15 clean (partial)",
        vesselArm: "marrow_vessel_vk",
      },
    ],
    "mc264_adais_1080p_df001cf7.json"
  ),
  buildMachineSuite(
    "blade",
    "RTX 3080 Ti",
    "mc264_blade_1080p.json",
    "RTX 3080 Ti Laptop (NVIDIA 621.47, Vulkan 1.4.357) · i7-12800H · MC 26.4.1 Vulkan · bench264 (seed 2641) · 10 s sample · G1GC 4 GiB · 99/99 clean timed trials across 11 suites (11/11 sweep vs Sodium 0.9.4 on avg, med, P1, and private memory) · marrow d3f39e78 · vessel 2a18606. VRAM is app VRAM above idle from separate 12 s nvidia-smi runs (S1: 275 vs 595 vs 563 MiB, idle 249; S2: 275 vs 467 vs 572 MiB, idle 249-258); GiB is peak RSS. Sodium stack adds Lithium 0.27.1, FerriteCore 9.0.0, ImmediatelyFast 1.18.0, EntityCulling 1.12.3, and Fabric API 0.170.1.",
    [
      {
        id: "S1_rd12_vk",
        kind: "default",
        chipLabel: "Default VK",
        metaLine: "MC 26.4.1 Vulkan · 1920x1080 · RD 12 · 3x interleaved (GL\u00A01x)",
        vesselArm: "marrow_vessel_vk",
      },
      {
        id: "S2_rd12_dxgi",
        kind: "dxgi",
        chipLabel: "DXGI flip",
        metaLine: "MC 26.4.1 Vulkan (DXGI flip) · 1920x1080 · RD 12 · 3x interleaved",
        vesselArm: "marrow_vessel_vk",
      },
      {
        id: "S3_rd12_off2",
        kind: "offscreen",
        chipLabel: "Offscreen",
        metaLine: "MC 26.4.1 Vulkan · 1920x1080 · RD 12 · offscreen (inFlight=2) · 3x",
        vesselArm: "marrow_vessel_vk",
      },
      {
        id: "S4_rd24_dxgi",
        kind: "high-rd",
        chipLabel: "RD 24",
        metaLine: "MC 26.4.1 Vulkan (DXGI flip) · 1920x1080 · RD 24 · 2x interleaved",
        vesselArm: "marrow_vessel_vk",
      },
      {
        id: "S4_pan_dxgi",
        kind: "pan",
        chipLabel: "360° pan",
        metaLine: "MC 26.4.1 Vulkan (DXGI flip) · 1920x1080 · RD 12 · 36°/s pan · 3x",
        vesselArm: "marrow_vessel_vk",
      },
      {
        id: "S4_fly_dxgi",
        kind: "fly",
        chipLabel: "Flight",
        metaLine: "MC 26.4.1 Vulkan (DXGI flip) · 1920x1080 · RD 12 · 16 b/s flight · 3x",
        vesselArm: "marrow_vessel_vk",
      },
      {
        id: "S4_hud_dxgi",
        kind: "hud",
        chipLabel: "HUD + clouds",
        metaLine: "MC 26.4.1 Vulkan (DXGI flip) · 1920x1080 · RD 12 · HUD + clouds · 2x",
        vesselArm: "marrow_vessel_vk",
      },
    ]
  ),
  buildMachineSuite(
    "air",
    "Apple M4",
    "mc264_air_720p.json",
    "MacBook Air (Apple M4, 10-core GPU, 24 GiB unified, fanless) · macOS 27.0.1 · MC 26.4.1 · bench264 (seed 2641) · 10 s sample · G1GC 4 GiB · 71/71 clean timed trials across 9 suites · marrow d3f39e78 · vessel 2a18606. Uncapped suites run offscreen (inFlight=2); Swapchain uses CAMetalLayer, capped at 120 Hz by macOS 27.0.1 WindowServer for all arms even with VSync off. GiB is peak memory footprint (/usr/bin/time -l; -620.7 MiB vs Sodium on 720p RD 12).",
    [
      {
        id: "s1_720p_rd12_if2",
        kind: "default",
        chipLabel: "720p RD 12",
        metaLine: "MC 26.4.1 Metal 3 vs MoltenVK · 1280x720 · RD 12 · offscreen (inFlight=2)",
        vesselArm: "marrow_vessel_metal",
      },
      {
        id: "s2_1080p_rd12_if2",
        kind: "res-up",
        chipLabel: "1080p RD 12",
        metaLine: "MC 26.4.1 Metal 3 vs MoltenVK · 1920x1080 · RD 12 · offscreen · 3x",
        vesselArm: "marrow_vessel_metal",
      },
      {
        id: "s3_720p_rd20_if2",
        kind: "high-rd",
        chipLabel: "RD 20",
        metaLine: "MC 26.4.1 Metal 3 vs MoltenVK · 1280x720 · RD 20 · offscreen (inFlight=2)",
        vesselArm: "marrow_vessel_metal",
      },
      {
        id: "s4b_720p_rd12_pan360_if2",
        kind: "pan",
        chipLabel: "360° pan",
        metaLine: "MC 26.4.1 Metal 3 vs MoltenVK · 1280x720 · RD 12 · 36°/s pan · 2x",
        vesselArm: "marrow_vessel_metal",
      },
      {
        id: "s4f_720p_rd12_fly_if2",
        kind: "fly",
        chipLabel: "Flight",
        metaLine: "MC 26.4.1 Metal 3 vs MoltenVK · 1280x720 · RD 12 · 16 b/s flight · 2x",
        vesselArm: "marrow_vessel_metal",
      },
      {
        id: "s4a_720p_rd12_hud_clouds_if2",
        kind: "hud",
        chipLabel: "HUD + clouds",
        metaLine: "MC 26.4.1 Metal 3 vs MoltenVK · 1280x720 · RD 12 · HUD + clouds · 2x",
        vesselArm: "marrow_vessel_metal",
      },
      {
        id: "s4e_720p_rd12_cametallayer_swapchain",
        kind: "swapchain",
        chipLabel: "Swapchain",
        chipTitle: "CAMetalLayer swapchain (120 Hz OS cap)",
        metaLine: "MC 26.4.1 Metal 3 · 1280x720 · RD 12 · CAMetalLayer · 120 Hz OS cap · 1x",
        capped: true,
        vesselArm: "marrow_vessel_metal",
      },
    ]
  ),
  buildMachineSuite(
    "vps",
    "2 vCPU · SW",
    "mc264_vps_360p.json",
    "Software rendering (Mesa 25.0.7 Lavapipe / llvmpipe, no hardware GPU) · 2 vCPU AMD EPYC-Rome (1C/2T, 3.82 GiB RAM) · Debian 13 · Xvfb · LLVM 19.1.7 (Vulkan 1.4.305 / OpenGL 4.5) · MC 26.4.1 · bench264 (seed 2641) · 10 s sample · G1GC 512-1536 MiB · 52/52 clean timed trials across 5 suites (5/5 sweep over both Sodium Vulkan and OpenGL) · marrow d3f39e78 · vessel 2a18606. GiB is peak RSS. Do not compare directly with hardware-GPU machines.",
    [
      {
        id: "s1_360p_rd6_static",
        kind: "default",
        chipLabel: "RD 6",
        metaLine: "Software rendering (Mesa 25.0.7 Lavapipe / llvmpipe, no hardware GPU) · 640x360 · RD 6",
        vesselArm: "marrow_vessel_vk",
      },
      {
        id: "s3_360p_rd8_sd8_static",
        kind: "high-rd",
        chipLabel: "RD 8",
        metaLine: "Software rendering (Mesa 25.0.7 Lavapipe / llvmpipe, no hardware GPU) · 640x360 · RD 8",
        vesselArm: "marrow_vessel_vk",
      },
      {
        id: "s4_480p_rd6_static",
        kind: "res-up",
        chipLabel: "854x480",
        metaLine: "Software rendering (Mesa 25.0.7 Lavapipe / llvmpipe, no hardware GPU) · 854x480 · RD 6",
        vesselArm: "marrow_vessel_vk",
      },
      {
        id: "s5_360p_rd6_pan360",
        kind: "pan",
        chipLabel: "360° pan",
        metaLine: "Software rendering (Mesa 25.0.7 Lavapipe / llvmpipe, no hardware GPU) · 640x360 · 36°/s pan",
        vesselArm: "marrow_vessel_vk",
      },
      {
        id: "s2_360p_rd6_hud_clouds",
        kind: "hud",
        chipLabel: "HUD + clouds",
        metaLine: "Software rendering (Mesa 25.0.7 Lavapipe / llvmpipe, no hardware GPU) · 640x360 · HUD + clouds",
        vesselArm: "marrow_vessel_vk",
      },
    ]
  ),
];

export const UNSHADED_REF_CAPTURE = {
  machineId: "blade" as BenchMachineId,
  scenarioId: "S1_rd12_vk",
  maeFull255:
    RECEIPT_SUMMARY.mc264Unshaded.blade?.suites.S1_rd12_vk?.arms.marrow_vessel_vk?.maeFull255 ??
    0.0209,
  maeUpper255:
    RECEIPT_SUMMARY.mc264Unshaded.blade?.suites.S1_rd12_vk?.arms.marrow_vessel_vk?.maeUpper255 ??
    0.0001,
} as const;

export type ShaderBenchResId = "1080p" | "1440p-uw" | "m4-1080p";
export type ShaderZipPackId = "compr" | "compu" | "bsl" | "makeup";

export interface ShaderArmMetrics {
  readonly avgFps: number;
  readonly medFps: number;
  readonly p1LowFps: number;
  readonly vramPeakMib: number | null;
  readonly fpsPerWatt: number | null;
  /** macOS /usr/bin/time -l per-process peak memory footprint (incl. JVM heap + unified GPU memory). */
  readonly footprintPeakMib?: number;
  /** Median world join time in milliseconds (warm Metal shader cache on Apple M4). */
  readonly joinMs?: number;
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
  readonly irisRowLabel: string;
  readonly marrowRowLabel: string;
  readonly irisBackendLabel: string;
  readonly marrowBackendLabel: string;
  readonly solsticeSrc: string;
  readonly compuIrisSrc: string;
  /** True when the vanilla baseline still in Native HDR is the S1_water Vulkan reference capture. */
  readonly vanillaIsRef?: boolean;
  readonly captureNote: string;
  readonly caption: string;
  readonly zipPairs: readonly ShaderZipBenchPair[];
  readonly nativeRows: readonly NativeShaderBenchRow[];
}

// Exact median-of-valid-trials values from tests/bench/receipts/mc264_adais_{1080p,1440p_uw}_bloodstream_v2.json
// and tests/bench/receipts/mc264_air_1080p_bloodstream_v2.json.
// Windows VRAM is PDH per-process dedicated GPU memory peak (pdh_vram_peak_mib);
// macOS footprint is /usr/bin/time -l peak memory footprint (footprint_peak_mib).
export const MC264_SHADER_SUITES: Record<ShaderBenchResId, ShaderBenchSuite> = {
  "1080p": {
    "id": "1080p",
    "label": "5070 Ti · 1080p",
    "receiptFile": "mc264_adais_1080p_bloodstream_v2.json",
    "validSummary": "66/66 valid (3/3 per arm)",
    "irisRowLabel": "Iris 1.12.5 + Sodium 0.9.4",
    "marrowRowLabel": "Marrow + Vessel + Bloodstream",
    "irisBackendLabel": "Vulkan",
    "marrowBackendLabel": "Vulkan",
    "solsticeSrc": "/media/bs-v2-solstice.webp",
    "compuIrisSrc": "/media/bs-264-compu-iris.webp",
    "captureNote": "",
    "caption": "RTX 5070 Ti (NVIDIA 617.42) · Ryzen 9 9950X3D · MC 26.4.1 Vulkan · S1_water (seed 2641) · 1920x1080 · RD 12 · 10 s sample · 3-trial interleaved snake (66/66 valid (3/3 per arm)) · strict idle gate · ZGC 4 GiB · PDH peak VRAM · commit ef6011b6 (built from af2c591b). All 7 Iris packs default colored blocklight OFF; Mellow defaults shadows/SSAO/TAA/god rays OFF; BSZP v1 .zip runner omits entity shadows and behind-camera shadow compilation (Complementary skips 5-MRT gbuffers_entities_translucent).",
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
    "label": "5070 Ti · 3440x1440",
    "receiptFile": "mc264_adais_1440p_uw_bloodstream_v2.json",
    "validSummary": "42/42 valid (3/3 per arm)",
    "irisRowLabel": "Iris 1.12.5 + Sodium 0.9.4",
    "marrowRowLabel": "Marrow + Vessel + Bloodstream",
    "irisBackendLabel": "Vulkan",
    "marrowBackendLabel": "Vulkan",
    "solsticeSrc": "/media/bs-v2-solstice.webp",
    "compuIrisSrc": "/media/bs-264-compu-iris.webp",
    "captureNote": " · 1080p capture",
    "caption": "RTX 5070 Ti (NVIDIA 617.42) · Ryzen 9 9950X3D · MC 26.4.1 Vulkan · S1_water (seed 2641) · 3440x1440 · RD 12 · 10 s sample · 3-trial interleaved snake (42/42 valid (3/3 per arm)) · strict idle gate · ZGC 4 GiB · PDH peak VRAM · commit ef6011b6 (built from af2c591b). All 7 Iris packs default colored blocklight OFF; Mellow defaults shadows/SSAO/TAA/god rays OFF; BSZP v1 .zip runner omits entity shadows and behind-camera shadow compilation (Complementary skips 5-MRT gbuffers_entities_translucent).",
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
          "avgFps": 158.59,
          "medFps": 162.55,
          "p1LowFps": 118.51,
          "vramPeakMib": 1592.8,
          "fpsPerWatt": 0.823,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 207.34,
          "medFps": 208.24,
          "p1LowFps": 184.59,
          "vramPeakMib": 1093.4,
          "fpsPerWatt": 0.897,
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
        "avgFps": 424.98,
        "medFps": 430.41,
        "p1LowFps": 357.87,
        "vramPeakMib": 845.8,
        "fpsPerWatt": 2.088,
        "validTrials": 3,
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
        "avgFps": 158.59,
        "medFps": 162.55,
        "p1LowFps": 118.51,
        "vramPeakMib": 1592.8,
        "fpsPerWatt": 0.823,
        "validTrials": 3,
        "totalTrials": 3
      }
    ]
  },
  "m4-1080p": {
    "id": "m4-1080p",
    "label": "Apple M4 · 1080p",
    "receiptFile": "mc264_air_1080p_bloodstream_v2.json",
    "validSummary": "30/30 valid (3/3 per arm)",
    "irisRowLabel": "Iris 1.12.5 + Sodium 0.9.4 (MoltenVK)",
    "marrowRowLabel": "Marrow + Vessel + Bloodstream (Metal 3)",
    "irisBackendLabel": "MoltenVK 1.4.2",
    "marrowBackendLabel": "native Metal 3",
    "solsticeSrc": "/media/bs-m4-solstice.webp",
    "compuIrisSrc": "/media/bs-m4-compu-iris.webp",
    "vanillaIsRef": true,
    "captureNote": "",
    "caption": "Apple M4 (10-core GPU, fanless MacBook Air, 24 GiB) · macOS 27.0.1 · AC power · MC 26.4.1 native Metal 3 vs Iris MoltenVK 1.4.2 · S1_water (seed 2641) · 1920x1080 physical (960x540 logical) · RD 12 · 10 s sample · offscreen fence ring (inFlight=2, bypasses 120 Hz CAMetalLayer cap on both) · 3-trial interleaved snake (30/30 valid, 3/3 per arm) · 0:nominal start (all reached 1:fair) · G1GC 4 GiB · peak process footprint (incl. 4 GiB heap + unified GPU memory) · warm Metal shader cache joins · bloodstream 0.0.3 + vessel 0.0.2 · commit 89f8c2e3 (built from 1a62a848). All 4 Iris packs default colored blocklight OFF; BSZP v1 .zip runner omits entity shadows and behind-camera shadow compilation (Complementary skips 5-MRT gbuffers_entities_translucent).",
    "zipPairs": [
      {
        "id": "compr",
        "pack": "Complementary Reimagined r5.10.1",
        "short": "Comp. Reimagined",
        "irisSrc": "/media/bs-m4-compr-iris.webp",
        "marrowSrc": "/media/bs-m4-compr-marrow.webp",
        "maeVsIris": 0.0058,
        "parityNote": "28/29 passes (4-MRT) · MAE 0.0058 · PSNR 39.48 dB · SSIM 0.9597",
        "iris": {
          "avgFps": 48.32,
          "medFps": 48.36,
          "p1LowFps": 43.28,
          "vramPeakMib": null,
          "fpsPerWatt": null,
          "footprintPeakMib": 5791.7,
          "joinMs": 6869.1,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 62.73,
          "medFps": 63.01,
          "p1LowFps": 51.94,
          "vramPeakMib": null,
          "fpsPerWatt": null,
          "footprintPeakMib": 4333.3,
          "joinMs": 2307,
          "validTrials": 3,
          "totalTrials": 3
        }
      },
      {
        "id": "compu",
        "pack": "Complementary Unbound r5.10.1",
        "short": "Comp. Unbound",
        "irisSrc": "/media/bs-m4-compu-iris.webp",
        "marrowSrc": "/media/bs-m4-compu-marrow.webp",
        "maeVsIris": 0.04,
        "parityNote": "28/29 passes (4-MRT) · MAE 0.0400 · PSNR 24.17 dB · SSIM 0.8880",
        "iris": {
          "avgFps": 44.54,
          "medFps": 45.16,
          "p1LowFps": 40.27,
          "vramPeakMib": null,
          "fpsPerWatt": null,
          "footprintPeakMib": 5830.2,
          "joinMs": 6749.7,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 64.77,
          "medFps": 65.5,
          "p1LowFps": 52.84,
          "vramPeakMib": null,
          "fpsPerWatt": null,
          "footprintPeakMib": 4325.8,
          "joinMs": 2224.8,
          "validTrials": 3,
          "totalTrials": 3
        }
      },
      {
        "id": "bsl",
        "pack": "BSL v10.1.10",
        "short": "BSL 10.1.10",
        "irisSrc": "/media/bs-m4-bsl-iris.webp",
        "marrowSrc": "/media/bs-m4-bsl-marrow.webp",
        "maeVsIris": 0.0426,
        "parityNote": "28/28 passes · MAE 0.0426 · PSNR 24.77 dB · SSIM 0.9207",
        "iris": {
          "avgFps": 59.29,
          "medFps": 60.69,
          "p1LowFps": 48.95,
          "vramPeakMib": null,
          "fpsPerWatt": null,
          "footprintPeakMib": 5533.1,
          "joinMs": 3191.1,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 59.95,
          "medFps": 60.7,
          "p1LowFps": 46.12,
          "vramPeakMib": null,
          "fpsPerWatt": null,
          "footprintPeakMib": 4194.7,
          "joinMs": 1313.3,
          "validTrials": 3,
          "totalTrials": 3
        }
      },
      {
        "id": "makeup",
        "pack": "MakeUp-UltraFast 9.6b",
        "short": "MakeUp 9.6b",
        "irisSrc": "/media/bs-m4-makeup-iris.webp",
        "marrowSrc": "/media/bs-m4-makeup-marrow.webp",
        "maeVsIris": 0.034,
        "parityNote": "25/25 passes · MAE 0.0340 · PSNR 25.94 dB · SSIM 0.7802",
        "iris": {
          "avgFps": 82.3,
          "medFps": 83.28,
          "p1LowFps": 70.78,
          "vramPeakMib": null,
          "fpsPerWatt": null,
          "footprintPeakMib": 5419.6,
          "joinMs": 3643.3,
          "validTrials": 3,
          "totalTrials": 3
        },
        "marrow": {
          "avgFps": 118.59,
          "medFps": 121.4,
          "p1LowFps": 94.42,
          "vramPeakMib": null,
          "fpsPerWatt": null,
          "footprintPeakMib": 4158.6,
          "joinMs": 1235,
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
        "avgFps": 129.5,
        "medFps": 131.51,
        "p1LowFps": 91.98,
        "vramPeakMib": null,
        "fpsPerWatt": null,
        "footprintPeakMib": 4143.3,
        "joinMs": 970.3,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-makeup",
        "label": "MakeUp 9.6b",
        "stack": "iris",
        "avgFps": 82.3,
        "medFps": 83.28,
        "p1LowFps": 70.78,
        "vramPeakMib": null,
        "fpsPerWatt": null,
        "footprintPeakMib": 5419.6,
        "joinMs": 3643.3,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "bs-solstice-crimson",
        "label": "Solstice Crimson",
        "stack": "bloodstream",
        "avgFps": 68.37,
        "medFps": 68.65,
        "p1LowFps": 56.67,
        "vramPeakMib": null,
        "fpsPerWatt": null,
        "footprintPeakMib": 4237.8,
        "joinMs": 1103.1,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-bsl",
        "label": "BSL 10.1.10",
        "stack": "iris",
        "avgFps": 59.29,
        "medFps": 60.69,
        "p1LowFps": 48.95,
        "vramPeakMib": null,
        "fpsPerWatt": null,
        "footprintPeakMib": 5533.1,
        "joinMs": 3191.1,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-compr",
        "label": "Comp. Reimagined r5.10.1",
        "stack": "iris",
        "avgFps": 48.32,
        "medFps": 48.36,
        "p1LowFps": 43.28,
        "vramPeakMib": null,
        "fpsPerWatt": null,
        "footprintPeakMib": 5791.7,
        "joinMs": 6869.1,
        "validTrials": 3,
        "totalTrials": 3
      },
      {
        "id": "iris-compu",
        "label": "Comp. Unbound r5.10.1",
        "stack": "iris",
        "avgFps": 44.54,
        "medFps": 45.16,
        "p1LowFps": 40.27,
        "vramPeakMib": null,
        "fpsPerWatt": null,
        "footprintPeakMib": 5830.2,
        "joinMs": 6749.7,
        "validTrials": 3,
        "totalTrials": 3
      }
    ]
  }
};

export const MC264_SHADER_RES_ORDER: readonly ShaderBenchResId[] = ["1080p", "1440p-uw", "m4-1080p"];
