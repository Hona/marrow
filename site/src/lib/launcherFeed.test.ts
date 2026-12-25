import { describe, expect, test } from "bun:test";
import {
  LAUNCHER_FALLBACK_META,
  MAX_LAUNCHER_BYTES,
  detectDesktopOs,
  formatLauncherMeta,
  formatSizeMb,
  parseLauncherRelease,
} from "./launcherFeed";

function makeValidFeed(overrides: Record<string, unknown> = {}) {
  return {
    schema: 1,
    app: "marrow",
    artifact: "desktop",
    channel: "stable",
    release: {
      version: "0.0.1",
      downloads: {
        "windows-x86_64": { name: "marrow-launcher-0.0.1-windows-x86_64.zip", size: 12_345_678 },
        "macos-arm64": { name: "marrow-launcher-0.0.1-macos-arm64.app.zip", size: 10_000_000 },
        "linux-x86_64": { name: "marrow-launcher-0.0.1-linux-x86_64.tar.gz", size: 11_250_000 },
      },
    },
    ...overrides,
  };
}

describe("parseLauncherRelease", () => {
  test("parses a valid stable feed with all three targets", () => {
    expect(parseLauncherRelease(makeValidFeed())).toEqual({
      version: "0.0.1",
      sizes: {
        "windows-x86_64": 12_345_678,
        "macos-arm64": 10_000_000,
        "linux-x86_64": 11_250_000,
      },
    });
  });

  test("keeps version and present targets when a target is missing or unknown", () => {
    const feed = makeValidFeed({
      release: {
        version: "1.2.3",
        downloads: {
          "windows-x86_64": { size: 5_000_000 },
          "linux-arm64": { size: 5_000_000 },
        },
      },
    });
    expect(parseLauncherRelease(feed)).toEqual({
      version: "1.2.3",
      sizes: { "windows-x86_64": 5_000_000 },
    });
  });

  test("accepts boundary sizes 1 and MAX_LAUNCHER_BYTES", () => {
    const feed = makeValidFeed({
      release: {
        version: "0.10.20",
        downloads: {
          "windows-x86_64": { size: 1 },
          "macos-arm64": { size: MAX_LAUNCHER_BYTES },
        },
      },
    });
    expect(parseLauncherRelease(feed)).toEqual({
      version: "0.10.20",
      sizes: {
        "windows-x86_64": 1,
        "macos-arm64": MAX_LAUNCHER_BYTES,
      },
    });
  });

  test("drops invalid target sizes while preserving valid sibling targets", () => {
    const invalidSizes: unknown[] = [
      0,
      -1,
      -0,
      12.5,
      Number.NaN,
      Number.POSITIVE_INFINITY,
      Number.NEGATIVE_INFINITY,
      MAX_LAUNCHER_BYTES + 1,
      Number.MAX_SAFE_INTEGER,
      Number.MAX_SAFE_INTEGER + 1,
      "123456",
      null,
      undefined,
      true,
      {},
      [],
    ];
    for (const bad of invalidSizes) {
      const parsed = parseLauncherRelease(
        makeValidFeed({
          release: {
            version: "0.0.2",
            downloads: {
              "windows-x86_64": { size: bad },
              "linux-x86_64": { size: 4_000_000 },
            },
          },
        }),
      );
      expect(parsed).toEqual({
        version: "0.0.2",
        sizes: { "linux-x86_64": 4_000_000 },
      });
    }
  });

  test("rejects non-object payloads and malformed release/downloads", () => {
    for (const bad of [null, undefined, "str", 42, true, [], {}]) {
      expect(parseLauncherRelease(bad)).toBeNull();
    }
    expect(parseLauncherRelease(makeValidFeed({ release: null }))).toBeNull();
    expect(parseLauncherRelease(makeValidFeed({ release: [] }))).toBeNull();
    expect(parseLauncherRelease(makeValidFeed({ release: { version: "0.0.1" } }))).toBeNull();
    expect(parseLauncherRelease(makeValidFeed({ release: { version: "0.0.1", downloads: null } }))).toBeNull();
    expect(parseLauncherRelease(makeValidFeed({ release: { version: "0.0.1", downloads: [] } }))).toBeNull();
  });

  test("rejects wrong schema, app, artifact, or channel", () => {
    expect(parseLauncherRelease(makeValidFeed({ schema: 2 }))).toBeNull();
    expect(parseLauncherRelease(makeValidFeed({ schema: "1" }))).toBeNull();
    expect(parseLauncherRelease(makeValidFeed({ schema: undefined }))).toBeNull();
    expect(parseLauncherRelease(makeValidFeed({ app: "other" }))).toBeNull();
    expect(parseLauncherRelease(makeValidFeed({ artifact: "cli" }))).toBeNull();
    expect(parseLauncherRelease(makeValidFeed({ channel: "nightly" }))).toBeNull();
    expect(parseLauncherRelease(makeValidFeed({ channel: "beta" }))).toBeNull();
  });

  test("rejects invalid SemVer, leading zeros, prereleases, build metadata, and overlong versions", () => {
    const badVersions: unknown[] = [
      "",
      "v0.0.1",
      "0.0",
      "0.0.1.0",
      "01.0.0",
      "0.01.0",
      "0.0.01",
      "0..1",
      "0.0.1-alpha.1",
      "0.0.1-rc.0",
      "0.0.1-",
      "0.0.1+build.1",
      " 0.0.1",
      "0.0.1 ",
      "0.0.1<script>",
      "12345678901.12345678901.12345678901",
      100,
      null,
      undefined,
    ];
    for (const version of badVersions) {
      expect(
        parseLauncherRelease(
          makeValidFeed({
            release: { version, downloads: { "windows-x86_64": { size: 1000 } } },
          }),
        ),
      ).toBeNull();
    }
  });

  test("ignores inherited prototype properties on envelope, release, downloads, and entries", () => {
    const protoEnvelope = Object.create(makeValidFeed());
    expect(parseLauncherRelease(protoEnvelope)).toBeNull();

    const protoDownloads = Object.create({ "windows-x86_64": { size: 9_000_000 } });
    const protoEntry = Object.create({ size: 8_000_000 });
    protoDownloads["macos-arm64"] = protoEntry;
    protoDownloads["linux-x86_64"] = { size: 7_000_000 };

    const parsed = parseLauncherRelease(
      makeValidFeed({
        release: {
          version: "0.0.1",
          downloads: protoDownloads,
        },
      }),
    );
    expect(parsed).toEqual({
      version: "0.0.1",
      sizes: { "linux-x86_64": 7_000_000 },
    });

    const jsonWithProto = JSON.parse(
      '{"schema":1,"app":"marrow","artifact":"desktop","channel":"stable","release":{"version":"0.0.1","downloads":{"__proto__":{"size":123},"constructor":{"size":123},"toString":{"size":123}}}}',
    );
    expect(parseLauncherRelease(jsonWithProto)).toEqual({
      version: "0.0.1",
      sizes: {},
    });
  });
});

describe("formatSizeMb and formatLauncherMeta", () => {
  test("formats decimal SI megabytes with a 0.1 floor", () => {
    expect(formatSizeMb(1)).toBe("0.1");
    expect(formatSizeMb(49_999)).toBe("0.1");
    expect(formatSizeMb(1_000_000)).toBe("1.0");
    expect(formatSizeMb(12_345_678)).toBe("12.3");
    expect(formatSizeMb(12_360_000)).toBe("12.4");
    expect(formatSizeMb(10_485_760)).toBe("10.5");
  });

  test("formats fallback, version-only, and version-plus-size metadata", () => {
    expect(formatLauncherMeta(null, "windows-x86_64")).toBe(LAUNCHER_FALLBACK_META);
    const release = { version: "0.0.1", sizes: { "windows-x86_64": 12_345_678 } };
    expect(formatLauncherMeta(release, "windows-x86_64")).toBe("v0.0.1 · 12.3 MB");
    expect(formatLauncherMeta(release, "macos-arm64")).toBe("v0.0.1");
  });
});

describe("detectDesktopOs", () => {
  test("detects Windows, macOS, and Linux desktop browsers", () => {
    expect(
      detectDesktopOs(
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36",
        10,
      ),
    ).toBe("win");
    expect(
      detectDesktopOs(
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Version/18.0 Safari/605.1.15",
        0,
      ),
    ).toBe("mac");
    expect(
      detectDesktopOs(
        "Mozilla/5.0 (Macintosh; ARM Mac OS X 15_0) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36",
        1,
      ),
    ).toBe("mac");
    expect(
      detectDesktopOs("Mozilla/5.0 (X11; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0", 0),
    ).toBe("linux");
  });

  test("excludes iOS, Android, and iPadOS 13+ Safari", () => {
    expect(
      detectDesktopOs(
        "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1",
        5,
      ),
    ).toBe("win");
    expect(
      detectDesktopOs(
        "Mozilla/5.0 (iPad; CPU OS 12_5 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1",
        5,
      ),
    ).toBe("win");
    expect(
      detectDesktopOs(
        "Mozilla/5.0 (iPod touch; CPU iPhone OS 15_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148 Safari/604.1",
        5,
      ),
    ).toBe("win");
    // iPadOS 13+ Safari reports a desktop Macintosh UA with multi-touch.
    expect(
      detectDesktopOs(
        "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 Version/18.0 Safari/605.1.15",
        5,
      ),
    ).toBe("win");
    expect(
      detectDesktopOs(
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36",
        5,
      ),
    ).toBe("win");
  });

  test("falls back to win for empty or unrelated user agents", () => {
    expect(detectDesktopOs("")).toBe("win");
    expect(detectDesktopOs("emacs-w3m/1.4")).toBe("win");
  });
});
