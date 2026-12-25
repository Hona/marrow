import { useId, useRef, useState, type KeyboardEvent } from "react";
import {
  formatPctDelta,
  MC264_SHADER_RES_ORDER,
  MC264_SHADER_SUITES,
  RECEIPTS_REPO_URL,
  UNSHADED_MACHINE_SUITES,
  UNSHADED_REF_CAPTURE,
  type BenchMachineId,
  type ShaderArmMetrics,
  type ShaderBenchResId,
  type ShaderZipPackId,
  type UnshadedBenchRow,
} from "../data/benchmarks";
import { mediaSrcSet, mediaThumb } from "../data/catalogSeed";
import { SplitCompare, type SplitMedia } from "./SplitCompare";

type BenchTab = "unshaded" | "shaders";
type ShaderView = "zip" | "native";
type NativeCompareMode = "vanilla" | "compu";

const BENCH_TABS: readonly { id: BenchTab; label: string }[] = [
  { id: "unshaded", label: "Unshaded" },
  { id: "shaders", label: "Shaders" },
];

const SHADER_VIEWS: readonly { id: ShaderView; label: string }[] = [
  { id: "zip", label: "Same-pack .zip" },
  { id: "native", label: "Native HDR" },
];

const STAGE_SIZES = "(min-width: 1120px) 1056px, calc(100vw - 48px)";

function pane(src: string, alt: string): SplitMedia {
  return { src: mediaThumb(src), srcSet: mediaSrcSet(src), sizes: STAGE_SIZES, alt };
}

const UNSHADED_VANILLA_PANE = pane(
  "/media/bench-vanilla.webp",
  "Unmodified vanilla Minecraft 26.4.1 bench264 benchmark scene (seed 2641, 1080p RD 12, Vulkan, RTX 3080 Ti Laptop)"
);

const UNSHADED_VESSEL_PANE = pane(
  "/media/bench-marrow-mdi.webp",
  "Standalone Marrow with Vessel on unmodified vanilla Minecraft 26.4.1 bench264 scene (seed 2641, 1080p RD 12, Vulkan, RTX 3080 Ti Laptop, MAE 0.0209/255)"
);

const MC264_VANILLA_SRC = "/media/bs-v2-van-s1-day.webp";
const MC264_VANILLA_PANE = pane(
  MC264_VANILLA_SRC,
  "Unmodified vanilla Minecraft 26.4.1 S1_water benchmark scene (seed 2641, RD 12, Vulkan)"
);


function formatGiB(mib: number): string {
  return `${(mib / 1024).toFixed(2)}\u00A0GiB`;
}

function formatP1(fps: number): string {
  return fps < 100 ? fps.toFixed(1) : Math.round(fps).toLocaleString("en-US");
}

function formatUnshadedMeta(row: UnshadedBenchRow, maxArmTarget: number): string {
  const parts = [`P1\u00A0${formatP1(row.p1LowFps)}`, `med\u00A0${formatFps(row.medianFps)}`];
  if (row.vramPeakMib !== undefined) parts.push(`${Math.round(row.vramPeakMib)}\u00A0MiB\u00A0VRAM`);
  if (row.memPeakMib !== null) parts.push(formatGiB(row.memPeakMib));
  if (row.deltaVsSodium) {
    const target = (row.sodiumDeltaLabel ?? "Sodium").replaceAll(" ", "\u00A0");
    parts.push(`${row.deltaVsSodium}\u00A0vs\u00A0${target}`);
  }
  if (row.validTrials < row.totalTrials || row.totalTrials < maxArmTarget) {
    const noun = row.totalTrials === 1 ? "trial" : "trials";
    parts.push(`${row.validTrials}/${row.totalTrials}\u00A0${noun}`);
  }
  return parts.join("\u00A0· ");
}

function formatFps(fps: number): string {
  return fps >= 1000
    ? fps.toLocaleString("en-US", { minimumFractionDigits: 1, maximumFractionDigits: 1 })
    : fps.toFixed(1);
}

function pctWidth(value: number, max: number): string {
  return `${Math.max(2, Math.min(100, (value / max) * 100)).toFixed(2)}%`;
}

function formatShaderMeta(m: ShaderArmMetrics, mae: number | null = null): string {
  const parts = [`P1 ${m.p1LowFps.toFixed(1)}`];
  if (m.vramPeakMib !== null) {
    parts.push(`${Math.round(m.vramPeakMib).toLocaleString("en-US")} MiB`);
  }
  if (m.footprintPeakMib !== undefined) {
    parts.push(`${formatGiB(m.footprintPeakMib)} fp`);
  }
  if (m.fpsPerWatt !== null) {
    parts.push(`${m.fpsPerWatt.toFixed(2)} FPS/W`);
  }
  if (m.joinMs !== undefined) {
    parts.push(`${(m.joinMs / 1000).toFixed(1)} s join`);
  }
  if (mae !== null) parts.push(`MAE ${mae.toFixed(4)}`);
  if (m.validTrials < m.totalTrials) parts.push(`${m.validTrials}/${m.totalTrials} trials`);
  return parts.join(" · ");
}

export function LiveBenchBeat() {
  const uid = useId();
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const [tab, setTab] = useState<BenchTab>("unshaded");
  const [machineId, setMachineId] = useState<BenchMachineId>("adais");
  const [scenarioId, setScenarioId] = useState<string>(
    UNSHADED_MACHINE_SUITES[0]?.scenarios[0]?.id ?? ""
  );
  const [shaderView, setShaderView] = useState<ShaderView>("zip");
  const [shaderRes, setShaderRes] = useState<ShaderBenchResId>("1080p");
  const [shaderPack, setShaderPack] = useState<ShaderZipPackId>("compr");
  const [nativeCmp, setNativeCmp] = useState<NativeCompareMode>("vanilla");

  const isUnshaded = tab === "unshaded";
  const isZipView = shaderView === "zip";
  const activeMachine =
    UNSHADED_MACHINE_SUITES.find((m) => m.id === machineId) ?? UNSHADED_MACHINE_SUITES[0];
  const activeScenario =
    activeMachine.scenarios.find((s) => s.id === scenarioId) ?? activeMachine.scenarios[0];
  const unshadedMaxFps = activeScenario
    ? Math.max(...activeScenario.rows.map((r) => r.avgFps))
    : 1;
  const isRefCapture =
    activeMachine.id === UNSHADED_REF_CAPTURE.machineId &&
    activeScenario?.id === UNSHADED_REF_CAPTURE.scenarioId;
  const receiptBlobBase = RECEIPTS_REPO_URL.replace("/tree/", "/blob/");

  const onSelectMachine = (nextId: BenchMachineId) => {
    const nextMachine =
      UNSHADED_MACHINE_SUITES.find((m) => m.id === nextId) ?? UNSHADED_MACHINE_SUITES[0];
    const currentKind = activeScenario?.kind;
    const matched = currentKind
      ? nextMachine.scenarios.find((s) => s.kind === currentKind)
      : undefined;
    setMachineId(nextId);
    setScenarioId((matched ?? nextMachine.scenarios[0])?.id ?? "");
  };

  const suite = MC264_SHADER_SUITES[shaderRes];
  const zipMaxFps = Math.max(...suite.zipPairs.map((p) => Math.max(p.iris.avgFps, p.marrow.avgFps)));
  const nativeMaxFps = Math.max(...suite.nativeRows.map((r) => r.avgFps));
  const activeZip = suite.zipPairs.find((p) => p.id === shaderPack) ?? suite.zipPairs[0];
  const solsticeRow = suite.nativeRows.find((r) => r.id === "bs-solstice-crimson");
  const compuIrisRow = suite.nativeRows.find((r) => r.id === "iris-compu");
  const captureNote = suite.captureNote;

  const onTabKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let next: number | null = null;
    if (e.key === "ArrowRight") next = (idx + 1) % BENCH_TABS.length;
    else if (e.key === "ArrowLeft") next = (idx - 1 + BENCH_TABS.length) % BENCH_TABS.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = BENCH_TABS.length - 1;
    if (next !== null) {
      e.preventDefault();
      setTab(BENCH_TABS[next].id);
      tabRefs.current[next]?.focus();
    }
  };

  return (
    <div className="stage-shell bench-live">
      <div className="stage-bar">
        <div className="tabs" role="tablist" aria-label="Benchmark suite">
          {BENCH_TABS.map((item, idx) => {
            const active = tab === item.id;
            return (
              <button
                key={item.id}
                ref={(el) => {
                  tabRefs.current[idx] = el;
                }}
                id={`${uid}-tab-${item.id}`}
                type="button"
                role="tab"
                className="tab"
                tabIndex={active ? 0 : -1}
                aria-selected={active}
                aria-controls={`${uid}-panel-${item.id}`}
                data-active={active}
                onClick={() => setTab(item.id)}
                onKeyDown={(e) => onTabKeyDown(e, idx)}
              >
                {item.label}
              </button>
            );
          })}
        </div>
        <span className="stage-meta-quiet">
          {isUnshaded
            ? "Higher is better · avg FPS (median of valid trials) · delta vs Vanilla"
            : isZipView
              ? "Higher is better · avg FPS (median of valid trials) · delta vs Iris"
              : "Higher is better · avg FPS (median of valid trials) · bright = Bloodstream"}
        </span>
      </div>

      <div
        id={`${uid}-panel-unshaded`}
        role="tabpanel"
        aria-labelledby={`${uid}-tab-unshaded`}
        hidden={!isUnshaded}
      >
        <div className="bench-compare-bar">
          <div className="whispers" role="group" aria-label="Hardware machine">
            {UNSHADED_MACHINE_SUITES.map((s) => {
              const active = activeMachine.id === s.id;
              return (
                <button
                  key={s.id}
                  type="button"
                  className="whisper"
                  aria-pressed={active}
                  data-active={active}
                  onClick={() => onSelectMachine(s.id)}
                >
                  {s.chipLabel}
                </button>
              );
            })}
          </div>
          {activeScenario && (
            <span className="stage-meta-quiet">{activeScenario.metaLine}</span>
          )}
        </div>

        {activeMachine.scenarios.length > 1 && activeScenario && (
          <div className="bench-compare-bar">
            <div className="whispers" role="group" aria-label="Benchmark scenario">
              {activeMachine.scenarios.map((sc) => {
                const active = activeScenario.id === sc.id;
                return (
                  <button
                    key={sc.id}
                    type="button"
                    className="whisper"
                    title={sc.chipTitle}
                    aria-pressed={active}
                    data-active={active}
                    onClick={() => setScenarioId(sc.id)}
                  >
                    {sc.chipLabel}
                  </button>
                );
              })}
            </div>
          </div>
        )}

        {activeScenario && (
          <>
            <div className="bench-rows">
              {activeScenario.rows.map((row) => {
                const peak = Boolean(row.highlight);
                const delta = row.deltaVsVanilla ?? "base";
                return (
                  <div key={row.id} className={`bench-row is-unshaded${peak ? " is-peak" : ""}`}>
                    <div className="bench-row-head">
                      <span className="bench-row-label">{row.label}</span>
                      <span className="bench-row-meta">
                        {formatUnshadedMeta(row, activeScenario.maxArmTarget)}
                      </span>
                    </div>
                    <div className="bench-track" aria-hidden="true">
                      <span
                        className={`bench-fill${peak ? " is-peak" : ""}`}
                        style={{ width: pctWidth(row.avgFps, unshadedMaxFps) }}
                      />
                    </div>
                    <div className="bench-row-val">
                      <span className="bench-fps">{formatFps(row.avgFps)} FPS</span>
                      <span className="bench-delta">{delta}</span>
                    </div>
                  </div>
                );
              })}
            </div>

            <div className="bench-compare-bar">
              <span className="stage-meta-quiet">
                bench264 (seed 2641) · MAE {UNSHADED_REF_CAPTURE.maeFull255.toFixed(4)}/255 vs
                Vanilla (upper {UNSHADED_REF_CAPTURE.maeUpper255.toFixed(4)}/255)
              </span>
              <span className="stage-meta-quiet">
                {isRefCapture
                  ? "1080p RD 12 Default VK capture · RTX 3080 Ti"
                  : "1080p RD 12 reference capture · RTX 3080 Ti"}
              </span>
            </div>

            <SplitCompare
              framed
              active={isUnshaded}
              left={UNSHADED_VANILLA_PANE}
              right={UNSHADED_VESSEL_PANE}
              leftLabel={`Vanilla · ${formatFps(activeScenario.vanillaFps)} FPS`}
              rightLabel={`Vessel · ${formatFps(activeScenario.vesselFps)} FPS`}
              ariaLabel={`Compare Vanilla Minecraft 26.4.1 (${formatFps(activeScenario.vanillaFps)} avg FPS) and Marrow with Vessel (${formatFps(activeScenario.vesselFps)} avg FPS) for ${activeMachine.chipLabel} ${activeScenario.chipLabel}${isRefCapture ? "" : ", shown with the 1080p RD 12 RTX 3080 Ti reference capture"}. Drag or press arrow keys.`}
            />
          </>
        )}

        <p className="hero-caption">
          {activeMachine.caption}{" "}
          <a
            href={`${receiptBlobBase}/${activeMachine.receiptFile}`}
            target="_blank"
            rel="noopener noreferrer"
          >
            tests/bench/receipts/{activeMachine.receiptFile}
          </a>
          {activeMachine.extraReceiptFile && (
            <>
              {"\u00A0· "}
              <a
                href={`${receiptBlobBase}/${activeMachine.extraReceiptFile}`}
                target="_blank"
                rel="noopener noreferrer"
              >
                {activeMachine.extraReceiptFile}
              </a>
            </>
          )}
        </p>
      </div>

      <div
        id={`${uid}-panel-shaders`}
        role="tabpanel"
        aria-labelledby={`${uid}-tab-shaders`}
        hidden={isUnshaded}
      >
        <div className="bench-compare-bar">
          <div className="whispers" role="group" aria-label="Shader benchmark view">
            {SHADER_VIEWS.map((v) => {
              const active = shaderView === v.id;
              return (
                <button
                  key={v.id}
                  type="button"
                  className="whisper"
                  aria-pressed={active}
                  data-active={active}
                  onClick={() => setShaderView(v.id)}
                >
                  {v.label}
                </button>
              );
            })}
          </div>
          <div className="whispers is-end" role="group" aria-label="Hardware and resolution">
            {MC264_SHADER_RES_ORDER.map((resId) => {
              const s = MC264_SHADER_SUITES[resId];
              const active = shaderRes === resId;
              return (
                <button
                  key={resId}
                  type="button"
                  className="whisper"
                  aria-pressed={active}
                  data-active={active}
                  onClick={() => setShaderRes(resId)}
                >
                  {s.label}
                </button>
              );
            })}
          </div>
        </div>

        {isZipView ? (
          <>
            <div className="bench-groups">
              {suite.zipPairs.map((pair) => {
                const marrowFaster = pair.marrow.avgFps >= pair.iris.avgFps;
                const irisFaster = !marrowFaster;
                const delta = formatPctDelta(pair.marrow.avgFps, pair.iris.avgFps);
                return (
                  <div key={pair.id} className="bench-group">
                    <div className="bench-group-label">{pair.pack}</div>
                    <div className="bench-rows">
                      <div className={`bench-row${irisFaster ? " is-peak" : ""}`}>
                        <div className="bench-row-head">
                          <span className="bench-row-label">{suite.irisRowLabel}</span>
                          <span className="bench-row-meta">{formatShaderMeta(pair.iris)}</span>
                        </div>
                        <div className="bench-track" aria-hidden="true">
                          <span
                            className={`bench-fill${irisFaster ? " is-peak" : ""}`}
                            style={{ width: pctWidth(pair.iris.avgFps, zipMaxFps) }}
                          />
                        </div>
                        <div className="bench-row-val">
                          <span className="bench-fps">{formatFps(pair.iris.avgFps)} FPS</span>
                          <span className="bench-delta">base</span>
                        </div>
                      </div>

                      <div className={`bench-row${marrowFaster ? " is-peak" : ""}`}>
                        <div className="bench-row-head">
                          <span className="bench-row-label">{suite.marrowRowLabel}</span>
                          <span className="bench-row-meta">
                            {formatShaderMeta(pair.marrow, pair.maeVsIris)}
                          </span>
                        </div>
                        <div className="bench-track" aria-hidden="true">
                          <span
                            className={`bench-fill${marrowFaster ? " is-peak" : ""}`}
                            style={{ width: pctWidth(pair.marrow.avgFps, zipMaxFps) }}
                          />
                        </div>
                        <div className="bench-row-val">
                          <span className="bench-fps">{formatFps(pair.marrow.avgFps)} FPS</span>
                          <span className="bench-delta">{delta}</span>
                        </div>
                      </div>
                    </div>
                  </div>
                );
              })}
            </div>

            <div className="bench-compare-bar">
              <div className="whispers" role="group" aria-label="Shader pack comparison">
                {suite.zipPairs.map((item) => {
                  const active = activeZip.id === item.id;
                  return (
                    <button
                      key={item.id}
                      type="button"
                      className="whisper"
                      aria-pressed={active}
                      data-active={active}
                      onClick={() => setShaderPack(item.id)}
                    >
                      {item.short}
                    </button>
                  );
                })}
              </div>
              <span className="stage-meta-quiet">
                {activeZip.parityNote}
                {captureNote}
              </span>
            </div>

            <SplitCompare
              key={`${shaderRes}-${activeZip.id}`}
              framed
              active={!isUnshaded && isZipView}
              left={pane(
                activeZip.irisSrc,
                `${activeZip.pack} on Iris 1.12.5 and Sodium 0.9.4 in Minecraft 26.4.1 (${suite.irisBackendLabel})`
              )}
              right={pane(
                activeZip.marrowSrc,
                `${activeZip.pack} on standalone Marrow, Vessel, and Bloodstream in Minecraft 26.4.1 (${suite.marrowBackendLabel})`
              )}
              leftLabel={`Iris 1.12.5 · ${formatFps(activeZip.iris.avgFps)} FPS`}
              rightLabel={`Marrow · ${formatFps(activeZip.marrow.avgFps)} FPS`}
              ariaLabel={`Compare ${activeZip.pack} on Iris 1.12.5 and Sodium 0.9.4 (${suite.irisBackendLabel}) versus Marrow, Vessel, and Bloodstream (${suite.marrowBackendLabel}) on Minecraft 26.4.1. Drag or press arrow keys.`}
            />
          </>
        ) : (
          <>
            <div className="bench-rows">
              {suite.nativeRows.map((row) => {
                const isBs = row.stack === "bloodstream";
                return (
                  <div key={row.id} className={`bench-row is-ranked${isBs ? " is-peak" : ""}`}>
                    <div className="bench-row-head">
                      <span className="bench-row-label">{row.label}</span>
                      <span className="bench-row-meta">{formatShaderMeta(row)}</span>
                    </div>
                    <div className="bench-track" aria-hidden="true">
                      <span
                        className={`bench-fill${isBs ? " is-peak" : ""}`}
                        style={{ width: pctWidth(row.avgFps, nativeMaxFps) }}
                      />
                    </div>
                    <div className="bench-row-val">
                      <span className="bench-fps">{formatFps(row.avgFps)} FPS</span>
                      <span className="bench-delta">{isBs ? "Bloodstream" : "Iris 1.12.5"}</span>
                    </div>
                  </div>
                );
              })}
            </div>

            <div className="bench-compare-bar">
              <div className="whispers" role="group" aria-label="Solstice comparison baseline">
                <button
                  type="button"
                  className="whisper"
                  aria-pressed={nativeCmp === "vanilla"}
                  data-active={nativeCmp === "vanilla"}
                  onClick={() => setNativeCmp("vanilla")}
                >
                  vs Vanilla 26.4.1
                </button>
                <button
                  type="button"
                  className="whisper"
                  aria-pressed={nativeCmp === "compu"}
                  data-active={nativeCmp === "compu"}
                  onClick={() => setNativeCmp("compu")}
                >
                  vs Iris Comp. Unbound
                </button>
              </div>
              <span className="stage-meta-quiet">
                Solstice Crimson includes 64x32x64 colored blocklight and Auto-PBR{captureNote}
                {nativeCmp === "vanilla" && suite.vanillaIsRef
                  ? " · Vanilla is S1_water Vulkan ref"
                  : ""}
              </span>
            </div>

            <SplitCompare
              key={`${shaderRes}-${nativeCmp}`}
              framed
              active={!isUnshaded && !isZipView}
              left={
                nativeCmp === "vanilla"
                  ? MC264_VANILLA_PANE
                  : pane(
                      suite.compuIrisSrc,
                      `Complementary Unbound r5.10.1 on Iris 1.12.5 and Sodium 0.9.4 in Minecraft 26.4.1 S1_water (${suite.irisBackendLabel})`
                    )
              }
              right={pane(
                suite.solsticeSrc,
                `Bloodstream v2 Solstice Crimson on Minecraft 26.4.1 S1_water (seed 2641, RD 12, ${suite.marrowBackendLabel})`
              )}
              leftLabel={
                nativeCmp === "vanilla"
                  ? suite.vanillaIsRef
                    ? "Vanilla 26.4.1 (ref)"
                    : "Vanilla 26.4.1"
                  : `Iris Comp. Unbound · ${compuIrisRow ? formatFps(compuIrisRow.avgFps) : ""} FPS`
              }
              rightLabel={`Solstice Crimson · ${solsticeRow ? formatFps(solsticeRow.avgFps) : ""} FPS`}
              ariaLabel={
                nativeCmp === "vanilla"
                  ? `Compare ${suite.vanillaIsRef ? "the S1_water Vulkan reference capture of Vanilla Minecraft 26.4.1" : "Vanilla Minecraft 26.4.1"} and Bloodstream Solstice Crimson (${suite.marrowBackendLabel}). Drag or press arrow keys.`
                  : `Compare Complementary Unbound r5.10.1 on Iris 1.12.5 (${suite.irisBackendLabel}) and Bloodstream Solstice Crimson (${suite.marrowBackendLabel}). Drag or press arrow keys.`
              }
            />
          </>
        )}

        <p className="hero-caption">
          {suite.caption}{" "}
          <a
            href={`${receiptBlobBase}/${suite.receiptFile}`}
            target="_blank"
            rel="noopener noreferrer"
          >
            tests/bench/receipts/{suite.receiptFile}
          </a>
        </p>
      </div>
    </div>
  );
}
