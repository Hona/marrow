import { useCallback, useEffect, useRef, useState, type KeyboardEvent } from "react";
import { HERO_TRAILER } from "../data/trailer.generated";
import { useStore } from "../lib/store";
import { IconMaximize, IconPause, IconPlay, IconVolume, IconVolumeOff } from "./Icons";

const CHAPTERS = HERO_TRAILER.chapters;
export const HERO_POSTER_SRCSET = `/media/trailer/trailer-poster-720.252ab4f8.webp 720w, ${HERO_TRAILER.poster.src} 1280w`;
export const HERO_POSTER_SIZES = "(min-width: 1120px) 1056px, calc(100vw - 44px)";

function findChapterIndex(timeSec: number): number {
  for (let i = CHAPTERS.length - 1; i >= 0; i--) {
    if (timeSec >= CHAPTERS[i].startSec - 0.05) return i;
  }
  return 0;
}

export function HeroTrailer() {
  const { playNonce } = useStore();
  const shellRef = useRef<HTMLDivElement | null>(null);
  const frameRef = useRef<HTMLDivElement | null>(null);
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const fillRefs = useRef<(HTMLSpanElement | null)[]>([]);
  const tabRefs = useRef<(HTMLButtonElement | null)[]>([]);
  const lastNonceRef = useRef(playNonce);
  const activeIdxRef = useRef(0);

  const [activeIdx, setActiveIdx] = useState(0);
  const [playing, setPlaying] = useState(false);
  const [muted, setMuted] = useState(true);
  const [hasFrame, setHasFrame] = useState(false);
  const [holdPoster, setHoldPoster] = useState(false);
  const [videoReady, setVideoReady] = useState(false);

  // Let the responsive LCP poster finish before streaming the multi-MB trailer,
  // and skip downloading video bytes entirely under prefers-reduced-motion or Save-Data.
  useEffect(() => {
    if (typeof window === "undefined") return;
    const rm = typeof window.matchMedia === "function" && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
    const conn = (navigator as Navigator & { connection?: { saveData?: boolean } }).connection;
    const saveData = Boolean(conn?.saveData);
    if (rm || saveData) {
      setHoldPoster(true);
      return;
    }
    const doc = document as Document & { prerendering?: boolean };
    let raf = 0;
    const start = () => {
      if (doc.prerendering) {
        doc.addEventListener("prerenderingchange", start, { once: true });
        return;
      }
      raf = window.requestAnimationFrame(() => setVideoReady(true));
    };
    if (doc.readyState === "complete") {
      start();
    } else {
      window.addEventListener("load", start, { once: true });
    }
    return () => {
      window.removeEventListener("load", start);
      doc.removeEventListener("prerenderingchange", start);
      if (raf) window.cancelAnimationFrame(raf);
    };
  }, []);

  useEffect(() => {
    if (!videoReady || holdPoster) return;
    const v = videoRef.current;
    if (!v) return;
    v.load();
    const p = v.play();
    if (p && typeof p.catch === "function") {
      p.catch(() => setPlaying(false));
    }
  }, [videoReady, holdPoster]);

  // Scroll into view & play when triggered from the command palette.
  useEffect(() => {
    if (playNonce === 0 || playNonce === lastNonceRef.current) return;
    lastNonceRef.current = playNonce;
    shellRef.current?.scrollIntoView({ behavior: "smooth", block: "center" });
    setHoldPoster(false);
    setVideoReady(true);
    const v = videoRef.current;
    if (v && videoReady) {
      v.play().catch(() => {});
    }
  }, [playNonce]);

  // Keep chapter progress bars synced at display refresh rate without React re-renders.
  useEffect(() => {
    let rafId = 0;
    let cancelled = false;

    const tick = () => {
      if (cancelled) return;
      const v = videoRef.current;
      if (v) {
        const t = v.currentTime || 0;
        const idx = findChapterIndex(t);
        if (idx !== activeIdxRef.current) {
          activeIdxRef.current = idx;
          setActiveIdx(idx);
        }
        for (let i = 0; i < CHAPTERS.length; i++) {
          const el = fillRefs.current[i];
          if (!el) continue;
          const ch = CHAPTERS[i];
          let pct = 0;
          if (i < idx) pct = 1;
          else if (i === idx) {
            const span = Math.max(0.1, ch.endSec - ch.startSec);
            pct = Math.max(0, Math.min(1, (t - ch.startSec) / span));
          }
          el.style.transform = `scaleX(${pct.toFixed(4)})`;
        }
      }
      if (!videoRef.current?.paused && !document.hidden) {
        rafId = window.requestAnimationFrame(tick);
      } else {
        rafId = 0;
      }
    };

    const startLoop = () => {
      if (!rafId && !cancelled) rafId = window.requestAnimationFrame(tick);
    };

    const v = videoRef.current;
    if (v) {
      const onPlay = () => {
        setPlaying(true);
        startLoop();
      };
      const onPause = () => {
        setPlaying(false);
        tick();
      };
      const onSeeked = () => tick();
      const onPlaying = () => {
        setHasFrame(true);
        setPlaying(true);
        startLoop();
      };
      const onLoadedData = () => {
        if (v.readyState >= 2) setHasFrame(true);
      };
      const onVolume = () => setMuted(v.muted || v.volume === 0);

      v.addEventListener("play", onPlay);
      v.addEventListener("playing", onPlaying);
      v.addEventListener("pause", onPause);
      v.addEventListener("seeked", onSeeked);
      v.addEventListener("loadeddata", onLoadedData);
      v.addEventListener("volumechange", onVolume);
      document.addEventListener("visibilitychange", startLoop);

      if (!v.paused) {
        setPlaying(true);
        if (v.readyState >= 2) setHasFrame(true);
        startLoop();
      } else {
        tick();
      }

      return () => {
        cancelled = true;
        if (rafId) window.cancelAnimationFrame(rafId);
        v.removeEventListener("play", onPlay);
        v.removeEventListener("playing", onPlaying);
        v.removeEventListener("pause", onPause);
        v.removeEventListener("seeked", onSeeked);
        v.removeEventListener("loadeddata", onLoadedData);
        v.removeEventListener("volumechange", onVolume);
        document.removeEventListener("visibilitychange", startLoop);
      };
    }
    return () => {
      cancelled = true;
      if (rafId) window.cancelAnimationFrame(rafId);
    };
  }, [holdPoster]);

  const togglePlay = useCallback(() => {
    if (holdPoster || !videoReady) {
      setHoldPoster(false);
      setVideoReady(true);
      window.requestAnimationFrame(() => {
        const v = videoRef.current;
        if (!v) return;
        v.muted = false;
        setMuted(false);
        v.play().catch(() => {
          v.muted = true;
          setMuted(true);
          v.play().catch(() => {});
        });
      });
      return;
    }
    const v = videoRef.current;
    if (!v) return;
    if (v.paused) {
      v.play().catch(() => setPlaying(false));
    } else {
      v.pause();
    }
  }, [holdPoster, videoReady]);

  const toggleMute = useCallback(() => {
    setVideoReady(true);
    const v = videoRef.current;
    if (!v) return;
    const next = !v.muted;
    v.muted = next;
    setMuted(next);
    if (!next && v.paused) {
      v.play().catch(() => {});
    }
  }, []);

  const toggleFullscreen = useCallback(() => {
    const frame = frameRef.current;
    const v = videoRef.current as (HTMLVideoElement & { webkitEnterFullscreen?: () => void }) | null;
    if (document.fullscreenElement) {
      document.exitFullscreen().catch(() => {});
    } else if (frame?.requestFullscreen) {
      frame.requestFullscreen().catch(() => {});
    } else if (v?.webkitEnterFullscreen) {
      v.webkitEnterFullscreen();
    }
  }, []);

  const seekChapter = useCallback((idx: number) => {
    const ch = CHAPTERS[idx];
    if (!ch) return;
    activeIdxRef.current = idx;
    setActiveIdx(idx);
    if (holdPoster) setHoldPoster(false);
    if (!videoReady) setVideoReady(true);
    const apply = () => {
      const v = videoRef.current;
      if (!v) return;
      try {
        v.currentTime = ch.startSec;
      } catch {
        // Metadata not loaded yet; wait once.
        v.addEventListener(
          "loadedmetadata",
          () => {
            v.currentTime = ch.startSec;
          },
          { once: true },
        );
      }
      if (v.paused) v.play().catch(() => {});
    };
    if (holdPoster || !videoReady) window.requestAnimationFrame(apply);
    else apply();
  }, [holdPoster, videoReady]);

  const onChapterKeyDown = (e: KeyboardEvent<HTMLButtonElement>, idx: number) => {
    let next: number | null = null;
    if (e.key === "ArrowRight") next = (idx + 1) % CHAPTERS.length;
    else if (e.key === "ArrowLeft") next = (idx - 1 + CHAPTERS.length) % CHAPTERS.length;
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = CHAPTERS.length - 1;
    if (next !== null) {
      e.preventDefault();
      seekChapter(next);
      tabRefs.current[next]?.focus();
    }
  };

  return (
    <div ref={shellRef} className="stage-shell hero-stage-shell" id="demo">
      <div
        ref={frameRef}
        className="stage-frame hero-stage-frame hero-trailer-frame"
        data-playing={playing || undefined}
      >
        <img
          className={`stage-media hero-trailer-poster ${hasFrame && !holdPoster ? "is-hidden" : ""}`}
          src={HERO_TRAILER.poster.src}
          srcSet={HERO_POSTER_SRCSET}
          sizes={HERO_POSTER_SIZES}
          alt="Marrow launch trailer: coastal workshop running Ender IO, Mekanism, Refined Storage 2, LaserIO, and JEI with Complementary Reimagined shaders"
          width={HERO_TRAILER.poster.width}
          height={HERO_TRAILER.poster.height}
          loading="eager"
          fetchPriority="high"
          decoding="sync"
        />

        {!holdPoster && (
          <video
            ref={videoRef}
            className="stage-media hero-trailer-video"
            width={1920}
            height={1080}
            autoPlay={videoReady}
            loop
            muted
            playsInline
            preload={videoReady ? "auto" : "none"}
            onClick={togglePlay}
            aria-label="Marrow launch trailer showing standalone gameplay with shaders, ported mods, and live reload"
          >
            {videoReady &&
              HERO_TRAILER.sources.map((s) => (
                <source
                  key={s.id}
                  src={s.src}
                  type={s.mime}
                  media={s.media || undefined}
                />
              ))}
          </video>
        )}

        {holdPoster && (
          <button
            type="button"
            className="hero-trailer-center-play"
            onClick={togglePlay}
            aria-label="Play launch trailer"
            title="Play launch trailer"
          >
            <IconPlay size={20} />
          </button>
        )}

        {!holdPoster && (
          <div className="hero-trailer-controls" role="group" aria-label="Trailer playback controls">
            <button
              type="button"
              className="hero-trailer-btn is-quiet"
              onClick={togglePlay}
              aria-label={playing ? "Pause trailer" : "Play trailer"}
              title={playing ? "Pause" : "Play"}
            >
              {playing ? <IconPause size={12} /> : <IconPlay size={12} />}
            </button>
            <button
              type="button"
              className="hero-trailer-btn is-quiet"
              onClick={toggleFullscreen}
              aria-label="Toggle fullscreen"
              title="Fullscreen"
            >
              <IconMaximize size={12} />
            </button>
            <button
              type="button"
              className={`hero-trailer-btn ${muted ? "is-sound-cta" : "is-quiet"}`}
              onClick={toggleMute}
              aria-label={muted ? "Sound: unmute trailer" : "Mute trailer"}
              title={muted ? "Unmute" : "Mute"}
            >
              {muted ? <IconVolumeOff size={13} /> : <IconVolume size={13} />}
              {muted && <span>Sound</span>}
            </button>
          </div>
        )}
      </div>

      <div className="hero-chapters" role="tablist" aria-label="Trailer chapters">
        {CHAPTERS.map((ch, idx) => {
          const isActive = idx === activeIdx;
          const isDone = idx < activeIdx;
          return (
            <button
              key={ch.id}
              ref={(el) => {
                tabRefs.current[idx] = el;
              }}
              type="button"
              role="tab"
              tabIndex={isActive ? 0 : -1}
              className="hero-chapter"
              aria-selected={isActive}
              data-active={isActive || undefined}
              data-done={isDone || undefined}
              onClick={() => seekChapter(idx)}
              onKeyDown={(e) => onChapterKeyDown(e, idx)}
            >
              <span className="hero-chapter-track" aria-hidden="true">
                <span
                  ref={(el) => {
                    fillRefs.current[idx] = el;
                  }}
                  className="hero-chapter-fill"
                />
              </span>
              <span className="hero-chapter-row">
                <span className="hero-chapter-label">{ch.label}</span>
                <span className="hero-chapter-time mono tnum">{ch.timeLabel}</span>
              </span>
            </button>
          );
        })}
      </div>

      <p className="hero-caption">
        Earlier build (Minecraft {HERO_TRAILER.mcVersion}); current releases target 26.4.1 only · Music: {HERO_TRAILER.musicCredit}
      </p>
    </div>
  );
}
