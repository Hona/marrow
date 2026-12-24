import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { mediaSrcSet, mediaThumb } from "../data/catalogSeed";
import { COMPARE_LOOKS, LOOK_BY_ID, VANILLA_LOOK } from "../data/siteData";
import { useStore, type StageMode } from "../lib/store";
import { LazyVideo } from "./LazyVideo";
import { SplitCompare, type SplitLayer, type SplitMedia } from "./SplitCompare";

type ShaderMode = "bsl" | "makeup" | "compare" | "drawer";

const SHADER_MODES: readonly { id: ShaderMode; label: string }[] = [
  { id: "bsl", label: "BSL (live)" },
  { id: "makeup", label: "MakeUp (live)" },
  { id: "compare", label: "Compare" },
  { id: "drawer", label: "Drawer" },
];

const STAGE_SIZES = "(min-width: 1120px) 1056px, calc(100vw - 48px)";

function stagePane(src: string, alt: string): SplitMedia {
  return { src: mediaThumb(src), srcSet: mediaSrcSet(src), sizes: STAGE_SIZES, alt };
}

const VANILLA_PANE = stagePane(VANILLA_LOOK.src, "Vanilla Minecraft 26.1.2 sunset courtyard");
const BSL_IRIS_PANE = stagePane(
  "/media/shader-bsl-iris.webp",
  "BSL v10.1.1 volumetric clouds on Iris and Sodium in Minecraft 1.21.1"
);
const BSL_MARROW_PANE = stagePane(
  "/media/shader-bsl-marrow.webp",
  "BSL v10.1.1 volumetric clouds on standalone Marrow and Bloodstream in Minecraft 1.21.1"
);
const MAKEUP_IRIS_PANE = stagePane(
  "/media/shader-makeup-iris.webp",
  "MakeUp-UltraFast 9.6b on Iris and Sodium in Minecraft 1.21.1"
);
const MAKEUP_MARROW_PANE = stagePane(
  "/media/shader-makeup-marrow.webp",
  "MakeUp-UltraFast 9.6b on standalone Marrow and Bloodstream in Minecraft 1.21.1"
);

const DRAWER_VIDEO_SRC = "/media/bloodstream-drawer-loop.webm";
const DRAWER_VIDEO_MP4_SRC = "/media/bloodstream-drawer-loop.mp4";
const DRAWER_POSTER_SRC = "/media/bloodstream-drawer-loop-poster.webp";
const DRAWER_ALT =
  "Bloodstream in-game drawer displaying Off plus 30 built-in grading presets beside the standalone vanilla 26.1.2 sunset courtyard";

export function ShaderWipeBeat() {
  const uid = useId();
  const { stageMode, setStageMode, compareLook, setCompareLook } = useStore();
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const [mode, setMode] = useState<ShaderMode>("bsl");
  const [visited, setVisited] = useState<Record<ShaderMode, boolean>>({
    bsl: true,
    makeup: false,
    compare: false,
    drawer: false,
  });
  const markVisited = (m: ShaderMode) => {
    setVisited((prev) => (prev[m] ? prev : { ...prev, [m]: true }));
  };

  const rootRef = useRef<HTMLDivElement | null>(null);
  const prevStageModeRef = useRef<StageMode>("video");

  useEffect(() => {
    if (stageMode === "compare" && prevStageModeRef.current !== "compare") {
      setMode("compare");
      setStageMode("video");
      rootRef.current?.scrollIntoView({ behavior: "smooth", block: "center" });
    }
    prevStageModeRef.current = stageMode;
  }, [stageMode, setStageMode]);

  useEffect(() => {
    markVisited(mode);
  }, [mode]);

  const rightLayers = useMemo<SplitLayer[]>(
    () =>
      COMPARE_LOOKS.map((look) => ({
        id: look.id,
        ...stagePane(
          look.src,
          `Minecraft 26.1.2 sunset courtyard with the ${look.name} built-in UBO grading preset`
        ),
      })),
    []
  );

  const isBsl = mode === "bsl";
  const isMakeup = mode === "makeup";
  const isCompare = mode === "compare";
  const isDrawer = mode === "drawer";
  const right = LOOK_BY_ID[compareLook] ?? COMPARE_LOOKS[0];

  const onModeKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let nextIdx: number | null = null;
    if (e.key === "ArrowRight") nextIdx = (idx + 1) % SHADER_MODES.length;
    else if (e.key === "ArrowLeft") nextIdx = (idx - 1 + SHADER_MODES.length) % SHADER_MODES.length;
    else if (e.key === "Home") nextIdx = 0;
    else if (e.key === "End") nextIdx = SHADER_MODES.length - 1;
    if (nextIdx !== null) {
      e.preventDefault();
      setMode(SHADER_MODES[nextIdx].id);
      tabRefs.current[nextIdx]?.focus();
    }
  };

  return (
    <div ref={rootRef} className="stage-shell">
      <div className="stage-bar shader-bar">
        <div className="tabs" role="tablist" aria-label="Bloodstream preview mode">
          {SHADER_MODES.map((item, idx) => {
            const active = mode === item.id;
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
                onPointerEnter={() => markVisited(item.id)}
                onFocus={() => markVisited(item.id)}
                onClick={() => {
                  markVisited(item.id);
                  setMode(item.id);
                }}
                onKeyDown={(e) => onModeKeyDown(e, idx)}
              >
                {item.label}
              </button>
            );
          })}
        </div>

        <div
          className={`whispers shader-looks ${isCompare ? "" : "is-invisible"}`}
          role="group"
          aria-label="Built-in grading preset"
          aria-hidden={!isCompare || undefined}
        >
          {COMPARE_LOOKS.map((look) => (
            <button
              key={look.id}
              type="button"
              className="whisper"
              tabIndex={isCompare ? 0 : -1}
              aria-pressed={compareLook === look.id}
              data-active={compareLook === look.id}
              onClick={() => setCompareLook(look.id)}
            >
              {look.name}
            </button>
          ))}
        </div>
      </div>

      <div className="stage-frame">
        <div className="media-stack">
          <div
            id={`${uid}-panel-bsl`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-bsl`}
            className={`media-layer ${isBsl ? "" : "is-hidden"}`}
            aria-hidden={!isBsl || undefined}
          >
            <SplitCompare
              active={isBsl}
              left={BSL_IRIS_PANE}
              right={BSL_MARROW_PANE}
              leftLabel="Iris + Sodium"
              rightLabel="Marrow + Bloodstream"
              ariaLabel="Compare BSL v10.1.1 on Iris and Sodium versus Marrow and Bloodstream. Drag or press arrow keys."
            />
          </div>

          <div
            id={`${uid}-panel-makeup`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-makeup`}
            className={`media-layer ${isMakeup ? "" : "is-hidden"}`}
            aria-hidden={!isMakeup || undefined}
          >
            {visited.makeup && (
              <SplitCompare
                active={isMakeup}
                left={MAKEUP_IRIS_PANE}
                right={MAKEUP_MARROW_PANE}
                leftLabel="Iris + Sodium"
                rightLabel="Marrow + Bloodstream"
                ariaLabel="Compare MakeUp-UltraFast 9.6b on Iris and Sodium versus Marrow and Bloodstream. Drag or press arrow keys."
              />
            )}
          </div>

          <div
            id={`${uid}-panel-compare`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-compare`}
            className={`media-layer ${isCompare ? "" : "is-hidden"}`}
            aria-hidden={!isCompare || undefined}
          >
            {visited.compare && (
              <SplitCompare
                active={isCompare}
                left={VANILLA_PANE}
                rightLayers={rightLayers}
                activeRightId={right.id}
                leftLabel={VANILLA_LOOK.name}
                rightLabel={`${right.name} · UBO preset`}
                ariaLabel={`Compare ${VANILLA_LOOK.name} and ${right.name} built-in grading preset. Drag or press arrow keys.`}
              />
            )}
          </div>

          <div
            id={`${uid}-panel-drawer`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-drawer`}
            className={`media-layer ${isDrawer ? "" : "is-hidden"}`}
            aria-hidden={!isDrawer || undefined}
          >
            {visited.drawer && (
              <LazyVideo
                className="stage-media"
                src={DRAWER_VIDEO_SRC}
                mp4Src={DRAWER_VIDEO_MP4_SRC}
                poster={mediaThumb(DRAWER_POSTER_SRC)}
                width={1280}
                height={720}
                eager={isDrawer}
                active={isDrawer}
                ariaLabel={DRAWER_ALT}
              />
            )}
          </div>
        </div>
      </div>

      <div className="hero-caption-stack">
        <p className={`hero-caption ${isBsl ? "" : "is-hidden"}`} aria-hidden={!isBsl || undefined}>
          BSL v10.1.1 vs Iris (earlier Minecraft 1.21.1 OpenGL capture).
        </p>
        <p className={`hero-caption ${isMakeup ? "" : "is-hidden"}`} aria-hidden={!isMakeup || undefined}>
          MakeUp 9.6b vs Iris (earlier Minecraft 1.21.1 OpenGL capture).
        </p>
        <p className={`hero-caption ${isCompare ? "" : "is-hidden"}`} aria-hidden={!isCompare || undefined}>
          Built-in color-grading presets (earlier Minecraft 26.1.2 capture).
        </p>
        <p className={`hero-caption ${isDrawer ? "" : "is-hidden"}`} aria-hidden={!isDrawer || undefined}>
          Press B for 30 built-in presets.
        </p>
      </div>
    </div>
  );
}
