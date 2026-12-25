import { describe, expect, test } from "bun:test";
import {
  ALLOWED_LICENSES,
  COMMUNITY_ONLY_LICENSES,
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
  "CC-BY-NC-SA-4.0",
  "MIT / CC0-1.0",
  "MIT OR Apache-2.0",
  "MIT AND CC0-1.0",
];

describe("registry license helpers", () => {
  test("matches the exact 17 ALLOWED_LICENSES entries in MarrowMC/registry", () => {
    expect(Array.from<string>(ALLOWED_LICENSES)).toEqual(EXPECTED_LICENSES);
    for (const id of EXPECTED_LICENSES) {
      expect(isAllowedLicense(id)).toBe(true);
      expect(getLicenseWarning(id)).toBeNull();
      expect(getLicenseWarning(`  ${id}  `)).toBeNull();
    }
  });

  test("isAllowedLicense enforces exact case and no surrounding whitespace", () => {
    for (const bad of ["", " MIT", "mit", "LGPL-3.0", "GPL-3.0", "CC0", "CC BY-NC-SA 4.0", "BSD", "AGPL-3.0-only"]) {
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
    expect(suggestAllowedLicenses("CC BY-NC-SA 4.0")).toEqual(["CC-BY-NC-SA-4.0"]);
    expect(suggestAllowedLicenses("CC-BY-NC-SA 4.0")).toEqual(["CC-BY-NC-SA-4.0"]);
    expect(suggestAllowedLicenses("CC BY-NC-SA-4.0")).toEqual(["CC-BY-NC-SA-4.0"]);
    expect(suggestAllowedLicenses("CC BY-NC-SA")).toEqual(["CC-BY-NC-SA-4.0"]);
    expect(suggestAllowedLicenses("cc-by-nc-sa")).toEqual(["CC-BY-NC-SA-4.0"]);
    expect(suggestAllowedLicenses("cc-by-nc-sa-4")).toEqual(["CC-BY-NC-SA-4.0"]);
    expect(suggestAllowedLicenses("cc-by-nc-sa-4.0")).toEqual(["CC-BY-NC-SA-4.0"]);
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

    const ccNcWarn = getLicenseWarning("CC BY-NC-SA 4.0");
    expect(ccNcWarn).toContain("CC-BY-NC-SA-4.0");
    expect(ccNcWarn).not.toContain("\u2014");
  });

  test("warns when CC-BY-NC-SA-4.0 is used for official or MarrowMC-hosted entries", () => {
    expect(Array.from(COMMUNITY_ONLY_LICENSES)).toEqual(["CC-BY-NC-SA-4.0"]);
    expect(getLicenseWarning("CC-BY-NC-SA-4.0", { repo: "https://github.com/alice/demo", official: false })).toBeNull();
    expect(getLicenseWarning("CC-BY-NC-SA-4.0", { repo: "https://github.com/MarrowMC-community/demo" })).toBeNull();
    expect(getLicenseWarning("MIT", { repo: "https://github.com/MarrowMC/demo", official: true })).toBeNull();

    const officialWarn = getLicenseWarning("CC-BY-NC-SA-4.0", { official: true });
    expect(officialWarn).toContain("non-official, community-hosted");
    expect(officialWarn).not.toContain("\u2014");

    for (const repo of ["https://github.com/MarrowMC/demo", "https://github.com/marrowmc/demo", "https://GITHUB.COM/MarrowMC/demo"]) {
      const repoWarn = getLicenseWarning("CC-BY-NC-SA-4.0", { repo });
      expect(repoWarn).toContain("github.com/MarrowMC/*");
      expect(repoWarn).not.toContain("\u2014");
    }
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
