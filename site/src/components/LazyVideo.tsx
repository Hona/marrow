import { useCallback, useEffect, useRef, useState } from "react";
import { IconPause, IconPlay } from "./Icons";

const VIEWPORT_MARGIN_PX = 0;

function isNearViewport(el: HTMLElement): boolean {
  if (typeof window === "undefined") return false;
  const rect = el.getBoundingClientRect();
  if (rect.width === 0 || rect.height === 0) return false;
  const vh = window.innerHeight || document.documentElement.clientHeight;
  return rect.bottom >= -VIEWPORT_MARGIN_PX && rect.top <= vh + VIEWPORT_MARGIN_PX;
}

export interface LazyVideoProps {
  src: string;
  mp4Src?: string;
  poster: string;
  width?: number;
  height?: number;
  eager?: boolean;
  active?: boolean;
  playNonce?: number;
  ariaLabel: string;
  showControls?: boolean;
  className?: string;
}

export function LazyVideo({
  src,
  mp4Src,
  poster,
  width = 1280,
  height = 720,
  eager = false,
  active = true,
  playNonce = 0,
  ariaLabel,
  showControls = true,
  className,
}: LazyVideoProps) {
  const wrapRef = useRef<HTMLDivElement | null>(null);
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const inViewRef = useRef(eager);
  const reducedMotionRef = useRef(false);
  const userPausedRef = useRef(false);
  const activeRef = useRef(active);
  const lastNonceRef = useRef(playNonce);
  const prevSourcesRef = useRef({ src, mp4Src });
  const [inView, setInView] = useState(eager);
  const [hasEntered, setHasEntered] = useState(eager);
  const [nearPoster, setNearPoster] = useState(eager);
  const [playing, setPlaying] = useState(false);

  activeRef.current = active;

  const syncPlayback = useCallback(() => {
    const v = videoRef.current;
    if (!v) return;
    const shouldPlay =
      activeRef.current &&
      inViewRef.current &&
      !reducedMotionRef.current &&
      !userPausedRef.current;
    if (shouldPlay) {
      if (v.error) return;
      v.muted = true;
      if (v.paused) {
        const promise = v.play();
        if (promise && typeof promise.catch === "function") {
          promise.catch(() => {
            setPlaying(false);
          });
        }
      }
    } else if (!v.paused) {
      v.pause();
    }
  }, []);

  useEffect(() => {
    const v = videoRef.current;
    if (!v) return;
    v.muted = true;
    const onPlay = () => setPlaying(true);
    const onPause = () => setPlaying(false);
    v.addEventListener("play", onPlay);
    v.addEventListener("pause", onPause);
    setPlaying(!v.paused);
    if (v.readyState >= 2) {
      syncPlayback();
    }
    return () => {
      v.removeEventListener("play", onPlay);
      v.removeEventListener("pause", onPause);
    };
  }, [syncPlayback]);

  useEffect(() => {
    if (typeof window === "undefined" || typeof window.matchMedia !== "function") return;
    const mq = window.matchMedia("(prefers-reduced-motion: reduce)");
    reducedMotionRef.current = mq.matches;
    const onChange = (e: MediaQueryListEvent) => {
      reducedMotionRef.current = e.matches;
      syncPlayback();
    };
    if (typeof mq.addEventListener === "function") {
      mq.addEventListener("change", onChange);
      return () => mq.removeEventListener("change", onChange);
    }
    mq.addListener(onChange);
    return () => mq.removeListener(onChange);
  }, [syncPlayback]);

  useEffect(() => {
    const el = wrapRef.current;
    if (!el || typeof IntersectionObserver === "undefined") {
      inViewRef.current = true;
      setInView(true);
      setNearPoster(true);
      syncPlayback();
      return;
    }
    const posterObserver = new IntersectionObserver(
      (entries) => {
        if (entries[0]?.isIntersecting) {
          setNearPoster(true);
          posterObserver.disconnect();
        }
      },
      { rootMargin: "600px 0px" }
    );
    posterObserver.observe(el);
    const observer = new IntersectionObserver(
      (entries) => {
        const entry = entries[0];
        if (!entry) return;
        inViewRef.current = entry.isIntersecting;
        setInView(entry.isIntersecting);
        if (entry.isIntersecting) setHasEntered(true);
        syncPlayback();
      },
      { rootMargin: `${VIEWPORT_MARGIN_PX}px 0px`, threshold: 0.25 }
    );
    observer.observe(el);
    return () => {
      observer.disconnect();
      posterObserver.disconnect();
    };
  }, [syncPlayback]);

  useEffect(() => {
    const el = wrapRef.current;
    if (eager && el && isNearViewport(el)) {
      inViewRef.current = true;
      setInView(true);
      setHasEntered(true);
    }
    syncPlayback();
  }, [active, eager, syncPlayback]);

  useEffect(() => {
    const prev = prevSourcesRef.current;
    if (prev.src === src && prev.mp4Src === mp4Src) return;
    prevSourcesRef.current = { src, mp4Src };
    const v = videoRef.current;
    if (!v) return;
    v.load();
    syncPlayback();
  }, [src, mp4Src, syncPlayback]);

  useEffect(() => {
    if (playNonce === 0 || playNonce === lastNonceRef.current) return;
    lastNonceRef.current = playNonce;
    userPausedRef.current = false;
    const v = videoRef.current;
    if (!v) return;
    v.muted = true;
    const promise = v.play();
    if (promise && typeof promise.catch === "function") {
      promise.catch(() => setPlaying(false));
    }
  }, [playNonce]);

  const togglePlay = () => {
    const v = videoRef.current;
    if (!v) return;
    if (v.paused) {
      userPausedRef.current = false;
      v.muted = true;
      const promise = v.play();
      if (promise && typeof promise.catch === "function") {
        promise.catch(() => setPlaying(false));
      }
    } else {
      userPausedRef.current = true;
      v.pause();
    }
  };

  useEffect(() => {
    if (!hasEntered || eager) return;
    const v = videoRef.current;
    if (!v) return;
    v.load();
    syncPlayback();
  }, [hasEntered, eager, syncPlayback]);

  const shouldPreload = eager || (active && inView);

  return (
    <div ref={wrapRef} className={className ? `lazy-video ${className}` : "lazy-video"}>
      <video
        ref={videoRef}
        className="lazy-video-el"
        poster={eager || nearPoster || hasEntered ? poster : undefined}
        width={width}
        height={height}
        autoPlay={eager}
        loop
        muted
        playsInline
        preload={shouldPreload ? "auto" : "none"}
        onLoadedData={syncPlayback}
        onCanPlay={syncPlayback}
        aria-label={ariaLabel}
      >
        {(eager || hasEntered) && <source src={src} type="video/webm" />}
        {(eager || hasEntered) && mp4Src && <source src={mp4Src} type="video/mp4" />}
      </video>
      {showControls && (
        <button
          type="button"
          className="lazy-video-toggle"
          onClick={togglePlay}
          tabIndex={active ? 0 : -1}
          aria-label={playing ? `Pause: ${ariaLabel}` : `Play: ${ariaLabel}`}
          title={playing ? "Pause" : "Play"}
        >
          {playing ? <IconPause size={11} /> : <IconPlay size={11} />}
        </button>
      )}
    </div>
  );
}
