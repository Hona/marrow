import { describe, expect, test } from "bun:test";
import {
  ALLOWED_LICENSES,
  getLicenseWarning,
  isAllowedLicense,
  suggestAllowedLicenses,
} from "./licenses";

const EXPECTED_LICENSES = [
  "MIT",
  "Apache-2.0",
  "BSD-2-Clause",
  "BSD-3-Clause",
  "CC0-1.0",
  "Unlicense",
  "ISC",
  "Zlib",
  "MPL-2.0",
  "LGPL-3.0-only",
  "LGPL-3.0-or-later",
  "GPL-3.0-only",
  "GPL-3.0-or-later",
  "MIT / CC0-1.0",
  "MIT OR Apache-2.0",
  "MIT AND CC0-1.0",
];

describe("registry license helpers", () => {
  test("matches the exact 16 ALLOWED_LICENSES entries in MarrowMC/registry", () => {
    expect(Array.from<string>(ALLOWED_LICENSES)).toEqual(EXPECTED_LICENSES);
    for (const id of EXPECTED_LICENSES) {
      expect(isAllowedLicense(id)).toBe(true);
      expect(getLicenseWarning(id)).toBeNull();
      expect(getLicenseWarning(`  ${id}  `)).toBeNull();
    }
  });

  test("isAllowedLicense enforces exact case and no surrounding whitespace", () => {
    for (const bad of ["", " MIT", "mit", "LGPL-3.0", "GPL-3.0", "CC0", "BSD", "AGPL-3.0-only"]) {
      expect(isAllowedLicense(bad)).toBe(false);
    }
  });

  test("returns null warning for blank input (form defaults blank to MIT)", () => {
    expect(getLicenseWarning("")).toBeNull();
    expect(getLicenseWarning("   ")).toBeNull();
  });

  test("suggests exact SPDX IDs for bare and legacy LGPL/GPL and common shorthands", () => {
    expect(suggestAllowedLicenses("LGPL-3.0")).toEqual(["LGPL-3.0-only", "LGPL-3.0-or-later"]);
    expect(suggestAllowedLicenses("lgplv3")).toEqual(["LGPL-3.0-only", "LGPL-3.0-or-later"]);
    expect(suggestAllowedLicenses("LGPL-3.0+")).toEqual(["LGPL-3.0-or-later"]);
    expect(suggestAllowedLicenses("GPL-3.0")).toEqual(["GPL-3.0-only", "GPL-3.0-or-later"]);
    expect(suggestAllowedLicenses("GPL-3.0+")).toEqual(["GPL-3.0-or-later"]);
    expect(suggestAllowedLicenses("CC0")).toEqual(["CC0-1.0"]);
    expect(suggestAllowedLicenses("BSD")).toEqual(["BSD-2-Clause", "BSD-3-Clause"]);
    expect(suggestAllowedLicenses("Apache 2.0")).toEqual(["Apache-2.0"]);
    expect(suggestAllowedLicenses("MPL-2")).toEqual(["MPL-2.0"]);
    expect(suggestAllowedLicenses("MIT / CC0")).toEqual(["MIT / CC0-1.0"]);
    expect(suggestAllowedLicenses("Apache-2.0 OR MIT")).toEqual(["MIT OR Apache-2.0"]);
    expect(suggestAllowedLicenses("mit")).toEqual(["MIT"]);
    expect(suggestAllowedLicenses("lgpl-3.0-only")).toEqual(["LGPL-3.0-only"]);

    const lgplWarn = getLicenseWarning("LGPL-3.0");
    expect(lgplWarn).toContain("LGPL-3.0-only or LGPL-3.0-or-later");
    expect(lgplWarn).not.toContain("\u2014");

    const gplWarn = getLicenseWarning("GPL-3.0");
    expect(gplWarn).toContain("GPL-3.0-only or GPL-3.0-or-later");
    expect(gplWarn).not.toContain("\u2014");

    const cc0Warn = getLicenseWarning("CC0");
    expect(cc0Warn).toContain("CC0-1.0");
  });

  test("lists accepted SPDX IDs for unknown licenses without em dashes", () => {
    const warn = getLicenseWarning("AGPL-3.0-only");
    expect(warn).not.toBeNull();
    expect(warn).toContain('Registry checks reject "AGPL-3.0-only".');
    expect(warn).toContain("LGPL-3.0-only");
    expect(warn).toContain("MIT AND CC0-1.0");
    expect(warn).not.toContain("\u2014");

    expect(suggestAllowedLicenses("toString")).toEqual([]);
    expect(suggestAllowedLicenses("constructor")).toEqual([]);
    expect(getLicenseWarning("toString")).toContain("Accepted:");
  });
});
