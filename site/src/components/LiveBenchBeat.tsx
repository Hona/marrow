import { useId, useRef, useState, type KeyboardEvent } from "react";
import {
  formatPctDelta,
  MC264_SHADER_RES_ORDER,
  MC264_SHADER_SUITES,
  RECEIPTS_REPO_URL,
  UNSHADED_MACHINE_SUITES,
  type BenchMachineId,
  type ShaderArmMetrics,
  type ShaderBenchResId,
  type ShaderZipPackId,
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

const LEGACY_VANILLA_PANE = pane(
  "/media/bench-vanilla.webp",
  "Archived unmodified vanilla Minecraft 1.21.1 forest and ocean benchmark scene (blood_bench, RD 12)"
);

const LEGACY_MARROW_MDI_PANE = pane(
  "/media/bench-marrow-mdi.webp",
  "Archived standalone Marrow with Vessel MDI on unmodified vanilla Minecraft 1.21.1 (blood_bench, RD 12)"
);

const MC264_VANILLA_SRC = "/media/bs-v2-van-s1-day.webp";
const MC264_VANILLA_PANE = pane(
  MC264_VANILLA_SRC,
  "Unmodified vanilla Minecraft 26.4.1 S1_water benchmark scene (seed 2641, RD 12, Vulkan)"
);

const MC264_SOLSTICE_PANE = pane(
  "/media/bs-v2-solstice.webp",
  "Bloodstream v2 Solstice Crimson on Minecraft 26.4.1 S1_water (seed 2641, RD 12, Vulkan)"
);

const MC264_COMPU_IRIS_PANE = pane(
  "/media/bs-264-compu-iris.webp",
  "Complementary Unbound r5.10.1 on Iris 1.12.5 and Sodium 0.9.4 in Minecraft 26.4.1 S1_water (Vulkan)"
);

function formatGb(mb: number): string {
  return `${(mb / 1000).toFixed(1)} GB`;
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
  const parts = [
    `P1 ${m.p1LowFps.toFixed(1)}`,
    `${Math.round(m.vramPeakMib).toLocaleString("en-US")} MiB`,
    `${m.fpsPerWatt.toFixed(2)} FPS/W`,
  ];
  if (mae !== null) parts.push(`MAE ${mae.toFixed(4)}`);
  if (m.validTrials < m.totalTrials) parts.push(`${m.validTrials}/${m.totalTrials} trials`);
  return parts.join(" · ");
}

export function LiveBenchBeat() {
  const uid = useId();
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const [tab, setTab] = useState<BenchTab>("unshaded");
  const [machineId, setMachineId] = useState<BenchMachineId>("adais");
  const [shaderView, setShaderView] = useState<ShaderView>("zip");
  const [shaderRes, setShaderRes] = useState<ShaderBenchResId>("1080p");
  const [shaderPack, setShaderPack] = useState<ShaderZipPackId>("compr");
  const [nativeCmp, setNativeCmp] = useState<NativeCompareMode>("vanilla");

  const isUnshaded = tab === "unshaded";
  const isZipView = shaderView === "zip";
  const activeMachine =
    UNSHADED_MACHINE_SUITES.find((m) => m.id === machineId) ?? UNSHADED_MACHINE_SUITES[0];
  const unshadedMaxFps = Math.max(...activeMachine.rows.map((r) => r.medianFps));

  const suite = MC264_SHADER_SUITES[shaderRes];
  const zipMaxFps = Math.max(...suite.zipPairs.map((p) => Math.max(p.iris.avgFps, p.marrow.avgFps)));
  const nativeMaxFps = Math.max(...suite.nativeRows.map((r) => r.avgFps));
  const activeZip = suite.zipPairs.find((p) => p.id === shaderPack) ?? suite.zipPairs[0];
  const solsticeRow = suite.nativeRows.find((r) => r.id === "bs-solstice-crimson");
  const compuIrisRow = suite.nativeRows.find((r) => r.id === "iris-compu");
  const captureNote = shaderRes === "1440p-uw" ? " · 1080p capture" : "";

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
            ? "Higher is better · median FPS · delta vs Vanilla"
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
                  onClick={() => setMachineId(s.id)}
                >
                  {s.chipLabel}
                </button>
              );
            })}
          </div>
          <span className="stage-meta-quiet">{activeMachine.metaLine}</span>
        </div>

        <div className="bench-rows">
          {activeMachine.rows.map((row) => {
            const peak = Boolean(row.highlight);
            const delta = row.deltaVsVanilla ?? "base";
            return (
              <div key={row.id} className={`bench-row${peak ? " is-peak" : ""}`}>
                <div className="bench-row-head">
                  <span className="bench-row-label">{row.label}</span>
                  <span className="bench-row-meta">
                    P1 {Math.round(row.p1LowFps).toLocaleString("en-US")}
                    {row.avgFps !== undefined ? ` · avg ${formatFps(row.avgFps)}` : ""}
                    {row.vramPeakMib !== undefined ? ` · ${Math.round(row.vramPeakMib)} MiB` : ""}
                    {row.rssPeakMb !== null ? ` · ${formatGb(row.rssPeakMb)}` : ""}
                    {row.deltaVsSodium ? ` · ${row.deltaVsSodium} vs Sodium` : ""}
                  </span>
                </div>
                <div className="bench-track" aria-hidden="true">
                  <span
                    className={`bench-fill${peak ? " is-peak" : ""}`}
                    style={{ width: pctWidth(row.medianFps, unshadedMaxFps) }}
                  />
                </div>
                <div className="bench-row-val">
                  <span className="bench-fps">{formatFps(row.medianFps)} FPS</span>
                  <span className="bench-delta">{delta}</span>
                </div>
              </div>
            );
          })}
        </div>

        {activeMachine.archived ? (
          <SplitCompare
            framed
            active={isUnshaded}
            left={LEGACY_VANILLA_PANE}
            right={LEGACY_MARROW_MDI_PANE}
            leftLabel={`Vanilla 1.21.1 · ${formatFps(activeMachine.vanillaFps)} FPS`}
            rightLabel={`Marrow + Vessel · ${formatFps(activeMachine.vesselFps)} FPS`}
            ariaLabel={`Compare archived Vanilla Minecraft 1.21.1 at ${formatFps(activeMachine.vanillaFps)} FPS and Marrow with Vessel at ${formatFps(activeMachine.vesselFps)} FPS on ${activeMachine.chipLabel}. Drag or press arrow keys.`}
          />
        ) : (
          <div className="stage-frame">
            <img
              className="stage-media"
              src={mediaThumb(MC264_VANILLA_SRC)}
              srcSet={mediaSrcSet(MC264_VANILLA_SRC)}
              sizes={STAGE_SIZES}
              alt={MC264_VANILLA_PANE.alt}
              width={1280}
              height={720}
              loading="lazy"
              decoding="async"
              draggable={false}
            />
          </div>
        )}

        <p className="hero-caption">
          {activeMachine.caption}
          {!activeMachine.archived && (
            <>
              {" "}
              <a href={RECEIPTS_REPO_URL} target="_blank" rel="noopener noreferrer">
                Receipt JSON
              </a>
              .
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
          <div className="whispers is-end" role="group" aria-label="Resolution">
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
                          <span className="bench-row-label">Iris 1.12.5 + Sodium 0.9.4</span>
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
                          <span className="bench-row-label">Marrow + Vessel + Bloodstream</span>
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
              key={activeZip.id}
              framed
              active={!isUnshaded && isZipView}
              left={pane(
                activeZip.irisSrc,
                `${activeZip.pack} on Iris 1.12.5 and Sodium 0.9.4 in Minecraft 26.4.1 (Vulkan)`
              )}
              right={pane(
                activeZip.marrowSrc,
                `${activeZip.pack} on standalone Marrow, Vessel, and Bloodstream in Minecraft 26.4.1 (Vulkan)`
              )}
              leftLabel={`Iris 1.12.5 · ${formatFps(activeZip.iris.avgFps)} FPS`}
              rightLabel={`Marrow · ${formatFps(activeZip.marrow.avgFps)} FPS`}
              ariaLabel={`Compare ${activeZip.pack} on Iris 1.12.5 and Sodium 0.9.4 versus Marrow, Vessel, and Bloodstream on Minecraft 26.4.1 Vulkan. Drag or press arrow keys.`}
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
              </span>
            </div>

            <SplitCompare
              key={nativeCmp}
              framed
              active={!isUnshaded && !isZipView}
              left={nativeCmp === "vanilla" ? MC264_VANILLA_PANE : MC264_COMPU_IRIS_PANE}
              right={MC264_SOLSTICE_PANE}
              leftLabel={
                nativeCmp === "vanilla"
                  ? "Vanilla 26.4.1"
                  : `Iris Comp. Unbound · ${compuIrisRow ? formatFps(compuIrisRow.avgFps) : ""} FPS`
              }
              rightLabel={`Solstice Crimson · ${solsticeRow ? formatFps(solsticeRow.avgFps) : ""} FPS`}
              ariaLabel={
                nativeCmp === "vanilla"
                  ? "Compare Vanilla Minecraft 26.4.1 and Bloodstream Solstice Crimson. Drag or press arrow keys."
                  : "Compare Complementary Unbound r5.10.1 on Iris 1.12.5 and Bloodstream Solstice Crimson. Drag or press arrow keys."
              }
            />
          </>
        )}

        <p className="hero-caption">
          RTX 5070 Ti (NVIDIA 617.42) · Ryzen 9 9950X3D · MC 26.4.1 Vulkan · S1_water (seed 2641) ·{" "}
          {suite.label} · RD 12 · 10 s sample · 3-trial interleaved snake ({suite.validSummary}) ·
          strict idle gate · ZGC 4 GiB · PDH peak VRAM · commit ef6011b6 (built from af2c591b). All
          7 Iris packs default colored blocklight OFF; Mellow defaults shadows/SSAO/TAA/god rays
          OFF; BSZP v1 .zip runner omits entity shadows and behind-camera shadow compilation
          (Complementary skips 5-MRT gbuffers_entities_translucent).{" "}
          <a
            href={`${RECEIPTS_REPO_URL.replace("/tree/", "/blob/")}/${suite.receiptFile}`}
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
