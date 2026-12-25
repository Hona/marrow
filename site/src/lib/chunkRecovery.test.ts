import { describe, expect, test } from "bun:test";
import {
  CHUNK_RELOAD_COOLDOWN_MS,
  claimChunkReload,
  isChunkLoadError,
  type ReloadGuardStorage,
} from "./chunkRecovery";

function makeMemoryStorage(): ReloadGuardStorage {
  const map = new Map<string, string>();
  return {
    getItem: (k) => map.get(k) ?? null,
    setItem: (k, v) => {
      map.set(k, v);
    },
    removeItem: (k) => {
      map.delete(k);
    },
  };
}

describe("isChunkLoadError", () => {
  test("matches Chromium, Firefox, Safari, Vite CSS, and MIME-type module errors", () => {
    expect(
      isChunkLoadError(
        new TypeError("Failed to fetch dynamically imported module: https://marrowmc.com/assets/SubmitPage-abc.js")
      )
    ).toBe(true);
    expect(
      isChunkLoadError(
        new TypeError("error loading dynamically imported module: https://marrowmc.com/assets/SubmitPage-abc.js")
      )
    ).toBe(true);
    expect(isChunkLoadError(new TypeError("Importing a module script failed."))).toBe(true);
    expect(isChunkLoadError(new TypeError("Load failed"))).toBe(true);
    expect(isChunkLoadError(new Error("Unable to preload CSS for /assets/ApiPage-abc.css"))).toBe(true);
    expect(
      isChunkLoadError(
        new TypeError(
          "Failed to load module script: Expected a JavaScript-or-Wasm module script but the server responded with a MIME type of \"text/html\"."
        )
      )
    ).toBe(true);
    const named = new Error("boom");
    named.name = "ChunkLoadError";
    expect(isChunkLoadError(named)).toBe(true);
    const wrapped = new Error("outer", {
      cause: new TypeError("Failed to fetch dynamically imported module: /assets/x.js"),
    });
    expect(isChunkLoadError(wrapped)).toBe(true);
  });

  test("rejects unrelated runtime errors", () => {
    expect(isChunkLoadError(null)).toBe(false);
    expect(isChunkLoadError(undefined)).toBe(false);
    expect(isChunkLoadError(new TypeError("Cannot read properties of undefined (reading 'map')"))).toBe(false);
    expect(isChunkLoadError(new Error("Load failed"))).toBe(false);
    expect(isChunkLoadError(new RangeError("Invalid array length"))).toBe(false);
  });
});

describe("claimChunkReload", () => {
  test("allows one reload per path within the cooldown window", () => {
    const store = makeMemoryStorage();
    const t0 = 1_000_000;
    expect(claimChunkReload(store, "/submit/", t0)).toBe(true);
    expect(claimChunkReload(store, "/submit/", t0 + 500)).toBe(false);
    expect(claimChunkReload(store, "/submit/", t0 + CHUNK_RELOAD_COOLDOWN_MS - 1)).toBe(false);
    expect(claimChunkReload(store, "/submit/", t0 + CHUNK_RELOAD_COOLDOWN_MS)).toBe(true);
  });

  test("allows reload when navigating to a different route", () => {
    const store = makeMemoryStorage();
    const t0 = 1_000_000;
    expect(claimChunkReload(store, "/submit/", t0)).toBe(true);
    expect(claimChunkReload(store, "/api/", t0 + 500)).toBe(true);
  });

  test("handles malformed storage and throwing storage safely", () => {
    const store = makeMemoryStorage();
    store.setItem("marrow:chunk-reload", "{not-json");
    expect(claimChunkReload(store, "/submit/", 1000)).toBe(true);

    const blocked: ReloadGuardStorage = {
      getItem: () => {
        throw new Error("SecurityError");
      },
      setItem: () => {
        throw new Error("SecurityError");
      },
      removeItem: () => {},
    };
    expect(claimChunkReload(blocked, "/submit/", 1000)).toBe(false);
  });
});