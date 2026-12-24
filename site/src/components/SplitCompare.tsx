import {
  isValidElement,
  useCallback,
  useRef,
  useState,
  type KeyboardEvent,
  type PointerEvent,
  type ReactNode,
} from "react";
import { IconGrab } from "./Icons";
import { LazyVideo } from "./LazyVideo";

const TOUCH_DRAG_THRESHOLD_PX = 8;

export interface SplitMedia {
  kind?: "image" | "video";
  src: string;
  srcSet?: string;
  sizes?: string;
  poster?: string;
  alt: string;
  active?: boolean;
  eager?: boolean;
  priority?: boolean;
}

export interface SplitLayer extends SplitMedia {
  id: string;
}

export interface SplitCompareProps {
  /** Base (left) pane: image/video descriptor or custom React node. */
  left: SplitMedia | ReactNode;
  /** Overlay (right) pane: image/video descriptor or custom React node. Omit when using `rightLayers`. */
  right?: SplitMedia | ReactNode;
  /** Optional stacked right-pane layers for instant zero-flash preset switching. */
  rightLayers?: readonly SplitLayer[];
  /** Active layer ID when using `rightLayers`. Defaults to the first layer. */
  activeRightId?: string;
  /** Bottom-left corner tag text. */
  leftLabel: string;
  /** Bottom-right corner tag text. */
  rightLabel: string;
  /** Controlled split percentage (`minSplit..maxSplit`). Omit for uncontrolled mode. */
  split?: number;
  /** Initial split percentage in uncontrolled mode. */
  defaultSplit?: number;
  /** Invoked whenever the user drags the divider or moves it with the keyboard. */
  onSplitChange?: (pct: number) => void;
  /** Lower clamp percentage (default `4`). */
  minSplit?: number;
  /** Upper clamp percentage (default `96`). */
  maxSplit?: number;
  /** When false, disables focus and pauses any `<LazyVideo />` panes inside the comparator. */
  active?: boolean;
  /** Intrinsic media width for zero-CLS sizing (default `1280`). */
  width?: number;
  /** Intrinsic media height for zero-CLS sizing (default `720`). */
  height?: number;
  /** Accessible label for the slider control. */
  ariaLabel?: string;
  /** Extra classes appended to the root slider container. */
  className?: string;
  /** Wrap the slider in a `.stage-frame.is-compare` shell when mounted standalone. */
  framed?: boolean;
}

function isSplitMedia(value: SplitMedia | ReactNode): value is SplitMedia {
  return (
    value !== null &&
    typeof value === "object" &&
    !isValidElement(value) &&
    "src" in value &&
    typeof (value as { src: unknown }).src === "string"
  );
}

function renderMediaPane(
  pane: SplitMedia,
  opts: {
    width: number;
    height: number;
    parentActive: boolean;
    extraClass?: string;
    hidden?: boolean;
  }
) {
  const { width, height, parentActive, extraClass, hidden } = opts;
  const cls = ["stage-media", extraClass].filter(Boolean).join(" ");
  if (pane.kind === "video") {
    return (
      <LazyVideo
        className={cls}
        src={pane.src}
        poster={pane.poster ?? pane.src}
        width={width}
        height={height}
        eager={pane.eager ?? false}
        active={parentActive && !hidden && (pane.active ?? true)}
        ariaLabel={pane.alt}
        showControls={false}
      />
    );
  }
  return (
    <img
      className={cls}
      src={pane.src}
      srcSet={pane.srcSet}
      sizes={pane.sizes}
      alt={pane.alt}
      width={width}
      height={height}
      loading={pane.eager ? "eager" : "lazy"}
      fetchPriority={pane.priority ? "high" : "low"}
      decoding={pane.eager ? "sync" : "async"}
      draggable={false}
      aria-hidden={hidden || undefined}
    />
  );
}

export function SplitCompare({
  left,
  right,
  rightLayers,
  activeRightId,
  leftLabel,
  rightLabel,
  split: controlledSplit,
  defaultSplit = 50,
  onSplitChange,
  minSplit = 4,
  maxSplit = 96,
  active = true,
  width = 1280,
  height = 720,
  ariaLabel,
  className,
  framed = false,
}: SplitCompareProps) {
  const clamp = useCallback(
    (value: number) => Math.max(minSplit, Math.min(maxSplit, value)),
    [minSplit, maxSplit]
  );

  const [internalSplit, setInternalSplit] = useState(() => clamp(defaultSplit));
  const [dragging, setDragging] = useState(false);
  const draggingRef = useRef(false);
  const activePointerIdRef = useRef<number | null>(null);
  const pendingTouchRef = useRef<{ id: number; startX: number; startY: number } | null>(null);
  const rootRef = useRef<HTMLDivElement | null>(null);

  const isControlled = controlledSplit !== undefined;
  const split = clamp(isControlled ? controlledSplit : internalSplit);

  const commitSplit = useCallback(
    (nextRaw: number) => {
      const next = clamp(nextRaw);
      if (!isControlled) {
        setInternalSplit(next);
      }
      onSplitChange?.(next);
    },
    [clamp, isControlled, onSplitChange]
  );

  const updateFromClientX = useCallback(
    (clientX: number) => {
      const el = rootRef.current;
      if (!el) return;
      const rect = el.getBoundingClientRect();
      const pct = ((clientX - rect.left) / Math.max(1, rect.width)) * 100;
      commitSplit(pct);
    },
    [commitSplit]
  );

  const startDrag = (target: HTMLDivElement, pointerId: number, clientX: number) => {
    activePointerIdRef.current = pointerId;
    try {
      target.setPointerCapture(pointerId);
    } catch {
      // Ignore synthetic events without an active pointer ID.
    }
    draggingRef.current = true;
    setDragging(true);
    updateFromClientX(clientX);
  };

  const endDrag = (target: HTMLDivElement, pointerId: number) => {
    if (!draggingRef.current) return;
    if (activePointerIdRef.current !== null && activePointerIdRef.current !== pointerId) return;
    draggingRef.current = false;
    activePointerIdRef.current = null;
    setDragging(false);
    try {
      target.releasePointerCapture(pointerId);
    } catch {
      // Already released.
    }
  };

  const onPointerDown = (e: PointerEvent<HTMLDivElement>) => {
    if (!active) return;
    if (e.pointerType === "mouse" && e.button !== 0) return;
    if (e.pointerType === "touch") {
      if (
        draggingRef.current ||
        (pendingTouchRef.current !== null && pendingTouchRef.current.id !== e.pointerId) ||
        (!e.isPrimary && e.isTrusted)
      ) {
        pendingTouchRef.current = null;
        return;
      }
      pendingTouchRef.current = { id: e.pointerId, startX: e.clientX, startY: e.clientY };
      return;
    }
    pendingTouchRef.current = null;
    startDrag(e.currentTarget, e.pointerId, e.clientX);
  };

  const onPointerMove = (e: PointerEvent<HTMLDivElement>) => {
    if (!active) return;
    const pending = pendingTouchRef.current;
    if (pending && pending.id === e.pointerId) {
      const dx = Math.abs(e.clientX - pending.startX);
      const dy = Math.abs(e.clientY - pending.startY);
      if (dx < TOUCH_DRAG_THRESHOLD_PX && dy < TOUCH_DRAG_THRESHOLD_PX) return;
      pendingTouchRef.current = null;
      if (dy >= dx) return;
      startDrag(e.currentTarget, e.pointerId, e.clientX);
      return;
    }
    if (!draggingRef.current) return;
    if (activePointerIdRef.current !== null && activePointerIdRef.current !== e.pointerId) return;
    updateFromClientX(e.clientX);
  };

  const onPointerUp = (e: PointerEvent<HTMLDivElement>) => {
    const pending = pendingTouchRef.current;
    if (pending && pending.id === e.pointerId) {
      pendingTouchRef.current = null;
      if (active) updateFromClientX(e.clientX);
      return;
    }
    endDrag(e.currentTarget, e.pointerId);
  };

  const onPointerCancel = (e: PointerEvent<HTMLDivElement>) => {
    if (pendingTouchRef.current?.id === e.pointerId) {
      pendingTouchRef.current = null;
    }
    endDrag(e.currentTarget, e.pointerId);
  };

  const onLostPointerCapture = (e: PointerEvent<HTMLDivElement>) => {
    if (e.target !== e.currentTarget) return;
    onPointerCancel(e);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    if (!active) return;
    const step = e.shiftKey ? 10 : 4;
    if (e.key === "ArrowLeft" || e.key === "[") {
      e.preventDefault();
      commitSplit(split - step);
    } else if (e.key === "ArrowRight" || e.key === "]") {
      e.preventDefault();
      commitSplit(split + step);
    } else if (e.key === "Home") {
      e.preventDefault();
      commitSplit(minSplit);
    } else if (e.key === "End") {
      e.preventDefault();
      commitSplit(maxSplit);
    }
  };

  const resolvedRightId = activeRightId ?? rightLayers?.[0]?.id;
  const label = ariaLabel ?? `Compare ${leftLabel} and ${rightLabel}. Drag or press arrow keys.`;
  const sliderClass = ["split-compare", "shader-wipe", className].filter(Boolean).join(" ");

  const slider = (
    <div
      ref={rootRef}
      className={sliderClass}
      style={{
        position: "relative",
        width: "100%",
        aspectRatio: `${width} / ${height}`,
        overflow: "hidden",
      }}
      role="slider"
      tabIndex={active ? 0 : -1}
      data-dragging={dragging || undefined}
      aria-hidden={!active || undefined}
      aria-label={label}
      aria-orientation="horizontal"
      aria-valuemin={minSplit}
      aria-valuemax={maxSplit}
      aria-valuenow={Math.round(split)}
      aria-valuetext={`${Math.round(split)}% ${leftLabel}, ${100 - Math.round(split)}% ${rightLabel}`}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={onPointerUp}
      onPointerCancel={onPointerCancel}
      onLostPointerCapture={onLostPointerCapture}
      onKeyDown={onKeyDown}
    >
      {isSplitMedia(left)
        ? renderMediaPane(left, { width, height, parentActive: active })
        : left}

      <div className="stage-overlay" style={{ clipPath: `inset(0 0 0 ${split}%)` }}>
        {rightLayers && rightLayers.length > 0
          ? rightLayers.map((layer) => {
              const isLayerActive = layer.id === resolvedRightId;
              return (
                <div
                  key={layer.id}
                  className={`stage-media shader-layer ${isLayerActive ? "is-active" : ""}`}
                  aria-hidden={!isLayerActive || undefined}
                >
                  {renderMediaPane(layer, {
                    width,
                    height,
                    parentActive: active,
                    hidden: !isLayerActive,
                  })}
                </div>
              );
            })
          : isSplitMedia(right)
            ? renderMediaPane(right, { width, height, parentActive: active })
            : right}
      </div>

      <div className="stage-divider" style={{ left: `${split}%` }} aria-hidden="true">
        <div className="stage-handle">
          <IconGrab size={12} />
        </div>
      </div>

      <span className="stage-label is-left">{leftLabel}</span>
      <span className="stage-label is-right">{rightLabel}</span>
    </div>
  );

  if (framed) {
    return <div className="stage-frame is-compare">{slider}</div>;
  }

  return slider;
}
