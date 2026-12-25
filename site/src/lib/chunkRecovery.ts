/**
 * Recovers cleanly when an open browser tab tries to load a code-split chunk
 * that was removed by a newer marrowmc.com deploy (Cloudflare Workers Assets
 * replaces hashed /assets/* files atomically on each deploy).
 */

export const CHUNK_RELOAD_STORAGE_KEY = "marrow:chunk-reload";
export const CHUNK_RELOAD_COOLDOWN_MS = 15_000;

const CHUNK_ERROR_RE =
  /Failed to fetch dynamically imported module|error loading dynamically imported module|Importing a module script failed|Unable to preload CSS for|Failed to load module script|not a valid JavaScript MIME type|Expected a JavaScript(?:-or-Wasm)? module script|Loading (?:CSS )?chunk [\w-]+ failed|ChunkLoadError/i;

export interface ReloadGuardStorage {
  getItem(key: string): string | null;
  setItem(key: string, value: string): void;
  removeItem(key: string): void;
}

/** Returns true when `err` looks like a failed dynamic import or Vite CSS/chunk preload. */
export function isChunkLoadError(err: unknown): boolean {
  if (!err) return false;
  if (typeof err === "string") return CHUNK_ERROR_RE.test(err);
  if (typeof err === "object") {
    const rec = err as { name?: unknown; message?: unknown; cause?: unknown };
    if (rec.name === "ChunkLoadError") return true;
    if (typeof rec.message === "string") {
      if (CHUNK_ERROR_RE.test(rec.message)) return true;
      // Safari sometimes rejects a failed module fetch with a bare TypeError("Load failed").
      if (rec.name === "TypeError" && rec.message.trim() === "Load failed") return true;
    }
    if (rec.cause && rec.cause !== err && isChunkLoadError(rec.cause)) return true;
  }
  return false;
}

/**
 * Pure cooldown check used by `tryReloadForStaleChunk` and unit tests.
 * Returns true (and records the attempt) at most once per `path` per cooldown window.
 */
export function claimChunkReload(
  storage: ReloadGuardStorage,
  path: string,
  now: number,
  cooldownMs = CHUNK_RELOAD_COOLDOWN_MS
): boolean {
  try {
    const raw = storage.getItem(CHUNK_RELOAD_STORAGE_KEY);
    if (raw) {
      let parsed: { path?: unknown; at?: unknown } | null = null;
      try {
        parsed = JSON.parse(raw) as { path?: unknown; at?: unknown } | null;
      } catch {
        parsed = null;
      }
      if (
        parsed &&
        parsed.path === path &&
        typeof parsed.at === "number" &&
        Number.isFinite(parsed.at) &&
        now - parsed.at >= 0 &&
        now - parsed.at < cooldownMs
      ) {
        return false;
      }
    }
    storage.setItem(CHUNK_RELOAD_STORAGE_KEY, JSON.stringify({ path, at: now }));
    return true;
  } catch {
    // If sessionStorage is unavailable, refuse to auto-reload so we never loop.
    return false;
  }
}

/** Clears the reload cooldown (for example when the user explicitly clicks Retry). */
export function clearChunkReloadGuard(): void {
  if (typeof window === "undefined") return;
  try {
    window.sessionStorage.removeItem(CHUNK_RELOAD_STORAGE_KEY);
  } catch {
    // Ignore storage errors.
  }
}

/**
 * If `err` is a stale-chunk error and we have not already reloaded this route
 * within the cooldown window, triggers `window.location.reload()` (which bypasses
 * the short HTML `max-age=60` cache with a revalidation request) and returns true.
 */
export function tryReloadForStaleChunk(err: unknown): boolean {
  if (typeof window === "undefined") return false;
  if (!isChunkLoadError(err)) return false;
  if (typeof navigator !== "undefined" && navigator.onLine === false) return false;
  const path = window.location.pathname + window.location.search;
  if (!claimChunkReload(window.sessionStorage, path, Date.now())) return false;
  window.location.reload();
  return true;
}

/**
 * Wraps a `React.lazy` loader for active navigation (never hover prefetch).
 * When a stale chunk triggers a reload, returns a pending promise so React stays
 * on the Suspense fallback instead of flashing the error screen before reload.
 */
export function recoverLazyImport<T>(load: () => Promise<T>): Promise<T> {
  return load().catch((err: unknown) => {
    if (tryReloadForStaleChunk(err)) {
      return new Promise<T>(() => {});
    }
    throw err;
  });
}