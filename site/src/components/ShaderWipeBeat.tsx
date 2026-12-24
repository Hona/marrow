import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { mediaSrcSet, mediaThumb } from "../data/catalogSeed";
import { COMPARE_LOOKS, LOOK_BY_ID, VANILLA_LOOK } from "../data/siteData";
import { useStore, type StageMode } from "../lib/store";
import { SplitCompare, type SplitLayer, type SplitMedia } from "./SplitCompare";

type ShaderMode = "compare" | "showcase" | "bsl" | "makeup" | "drawer";

const SHADER_MODES: readonly { id: ShaderMode; label: string }[] = [
  { id: "compare", label: "Signature" },
  { id: "showcase", label: "Showcase" },
  { id: "bsl", label: "BSL 1.21.1" },
  { id: "makeup", label: "MakeUp 1.21.1" },
  { id: "drawer", label: "Drawer" },
];

const STAGE_SIZES = "(min-width: 1120px) 1056px, calc(100vw - 48px)";

function stagePane(src: string, alt: string): SplitMedia {
  return { src: mediaThumb(src), srcSet: mediaSrcSet(src), sizes: STAGE_SIZES, alt };
}

const VANILLA_PANE = stagePane(VANILLA_LOOK.src, "Vanilla Minecraft 26.4.1 river valley in daylight (Vulkan)");
const SHOWCASE_VANILLA_PANE = stagePane(
  "/media/bs-v2-van-s5-night.webp",
  "Vanilla Minecraft 26.4.1 stained glass and lantern showcase courtyard at night (Vulkan)"
);
const SHOWCASE_NEON_PANE = stagePane(
  "/media/bs-v2-neon-rain.webp",
  "Neon Rain Signature Shader with colored voxel lighting and wet reflections on Minecraft 26.4.1 (Vulkan)"
);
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

const DRAWER_SRC = "/media/bs-v2-drawer-packs.webp";
const DRAWER_ALT =
  "Bloodstream v2 in-game B drawer showing 14 Signature Shaders, 30 classic presets, quality profiles, and 5 tabs on Minecraft 26.4.1";

export function ShaderWipeBeat() {
  const uid = useId();
  const { stageMode, setStageMode, compareLook, setCompareLook } = useStore();
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const [mode, setMode] = useState<ShaderMode>("compare");
  const [visited, setVisited] = useState<Record<ShaderMode, boolean>>({
    compare: true,
    showcase: false,
    bsl: false,
    makeup: false,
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
          `${look.name} Signature Shader over a Minecraft 26.4.1 river valley in daylight (Vulkan)`
        ),
      })),
    []
  );

  const isCompare = mode === "compare";
  const isShowcase = mode === "showcase";
  const isBsl = mode === "bsl";
  const isMakeup = mode === "makeup";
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
          aria-label="Signature Shader"
          aria-hidden={!isCompare || undefined}
        >
          {COMPARE_LOOKS.map((look) => (
            <button
              key={look.id}
              type="button"
              className="whisper"
              tabIndex={isCompare ? 0 : -1}
              aria-pressed={right.id === look.id}
              data-active={right.id === look.id}
              onClick={() => setCompareLook(look.id)}
            >
              {look.short}
            </button>
          ))}
        </div>
      </div>

      <div className="stage-frame">
        <div className="media-stack">
          <div
            id={`${uid}-panel-compare`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-compare`}
            className={`media-layer ${isCompare ? "" : "is-hidden"}`}
            aria-hidden={!isCompare || undefined}
          >
            <SplitCompare
              active={isCompare}
              left={VANILLA_PANE}
              rightLayers={rightLayers}
              activeRightId={right.id}
              leftLabel="Vanilla 26.4.1"
              rightLabel={right.name}
              ariaLabel={`Compare Vanilla Minecraft 26.4.1 and ${right.name} Signature Shader. Drag or press arrow keys.`}
            />
          </div>

          <div
            id={`${uid}-panel-showcase`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-showcase`}
            className={`media-layer ${isShowcase ? "" : "is-hidden"}`}
            aria-hidden={!isShowcase || undefined}
          >
            {visited.showcase && (
              <SplitCompare
                active={isShowcase}
                left={SHOWCASE_VANILLA_PANE}
                right={SHOWCASE_NEON_PANE}
                leftLabel="Vanilla 26.4.1"
                rightLabel="Neon Rain"
                ariaLabel="Compare Vanilla Minecraft 26.4.1 and Neon Rain colored voxel lighting at night. Drag or press arrow keys."
              />
            )}
          </div>

          <div
            id={`${uid}-panel-bsl`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-bsl`}
            className={`media-layer ${isBsl ? "" : "is-hidden"}`}
            aria-hidden={!isBsl || undefined}
          >
            {visited.bsl && (
              <SplitCompare
                active={isBsl}
                left={BSL_IRIS_PANE}
                right={BSL_MARROW_PANE}
                leftLabel="Iris + Sodium"
                rightLabel="Marrow + Bloodstream"
                ariaLabel="Compare BSL v10.1.1 on Iris and Sodium versus Marrow and Bloodstream. Drag or press arrow keys."
              />
            )}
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
            id={`${uid}-panel-drawer`}
            role="tabpanel"
            aria-labelledby={`${uid}-tab-drawer`}
            className={`media-layer ${isDrawer ? "" : "is-hidden"}`}
            aria-hidden={!isDrawer || undefined}
          >
            {visited.drawer && (
              <img
                className="stage-media"
                src={mediaThumb(DRAWER_SRC)}
                srcSet={mediaSrcSet(DRAWER_SRC)}
                sizes={STAGE_SIZES}
                alt={DRAWER_ALT}
                width={1280}
                height={720}
                loading="lazy"
                decoding="async"
                draggable={false}
              />
            )}
          </div>
        </div>
      </div>

      <div className="hero-caption-stack">
        <p className={`hero-caption ${isCompare ? "" : "is-hidden"}`} aria-hidden={!isCompare || undefined}>
          Built-in Signature Shaders on standalone Minecraft 26.4.1 (Vulkan).
        </p>
        <p className={`hero-caption ${isShowcase ? "" : "is-hidden"}`} aria-hidden={!isShowcase || undefined}>
          Neon Rain colored voxel lighting and wet reflections on Minecraft 26.4.1 (Vulkan).
        </p>
        <p className={`hero-caption ${isBsl ? "" : "is-hidden"}`} aria-hidden={!isBsl || undefined}>
          BSL v10.1.1 vs Iris (earlier Minecraft 1.21.1 OpenGL capture).
        </p>
        <p className={`hero-caption ${isMakeup ? "" : "is-hidden"}`} aria-hidden={!isMakeup || undefined}>
          MakeUp 9.6b vs Iris (earlier Minecraft 1.21.1 OpenGL capture).
        </p>
        <p className={`hero-caption ${isDrawer ? "" : "is-hidden"}`} aria-hidden={!isDrawer || undefined}>
          Press B for 14 Signature Shaders, 30 classic presets, Photo Mode, and live GPU timings.
        </p>
      </div>
    </div>
  );
}
