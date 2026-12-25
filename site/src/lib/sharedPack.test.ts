import { describe, expect, test } from "bun:test";
import { SEED_MODS, SEED_SHADERS, SEED_SIGNATURE_SHADERS } from "../data/catalogSeed";
import {
  buildSharedPackCliCommand,
  buildSharedPackDeepLink,
  DEFAULT_SHARED_PACK_NAME,
  DEFAULT_SHARED_PACK_SUMMARY,
  formatUnknownCatalogNote,
  getPackPermissionSummary,
  isValidSharedId,
  lookupOwn,
  MAX_SHARED_ID_LENGTH,
  MAX_SHARED_ITEMS,
  MAX_SHARED_NAME_BYTES,
  parseSharedPackQuery,
  sanitizeSharedPackName,
  sanitizeSharedPackSummary,
} from "./sharedPack";

const seedModById = Object.fromEntries(SEED_MODS.map((m) => [m.id, m]));
const seedShaderById = Object.fromEntries(SEED_SHADERS.map((s) => [s.id, s]));
const seedSigById = Object.fromEntries(SEED_SIGNATURE_SHADERS.map((s) => [s.id, s]));

describe("issue #581 repro URLs", () => {
  test("preserves both known and unknown shaders alongside mods", () => {
    const parsed = parseSharedPackQuery(
      "/packs/shared/?name=Winter&mods=bloodstream,jei&shader=solstice&shaders=solstice,first-snow",
    );
    expect(parsed.name).toBe("Winter");
    expect(parsed.modIds).toEqual(["bloodstream", "jei"]);
    expect(parsed.shaderIds).toEqual(["solstice", "first-snow"]);
    expect(parsed.ignoredModCount).toBe(0);
    expect(parsed.ignoredShaderCount).toBe(0);

    expect(lookupOwn(seedSigById, "solstice")?.name).toBe("Solstice");
    expect(lookupOwn(seedSigById, "first-snow")).toBeUndefined();
    expect(lookupOwn(seedShaderById, "first-snow")).toBeUndefined();

    expect(buildSharedPackDeepLink(parsed.name, parsed.modIds, parsed.shaderIds)).toBe(
      "marrow://install/shared?name=Winter&mods=bloodstream%2Cjei&shader=solstice&shaders=solstice%2Cfirst-snow",
    );

    const lookIds = parsed.shaderIds.filter((id) => lookupOwn(seedShaderById, id)?.kind === "look");
    expect(buildSharedPackCliCommand(parsed.modIds, lookIds)).toBe("marrow add bloodstream jei");
  });

  test("keeps an unknown mod alongside a known mod", () => {
    const parsed = parseSharedPackQuery("/packs/shared/?name=Winter&mods=jei,some-new-mod");
    expect(parsed.modIds).toEqual(["jei", "some-new-mod"]);
    expect(parsed.shaderIds).toEqual([]);
    expect(buildSharedPackDeepLink(parsed.name, parsed.modIds, parsed.shaderIds)).toBe(
      "marrow://install/shared?name=Winter&mods=jei%2Csome-new-mod",
    );
    expect(buildSharedPackCliCommand(parsed.modIds)).toBe("marrow add jei some-new-mod");
  });

  test("does not fall back to vessel and jei when no mod is known", () => {
    const parsed = parseSharedPackQuery("/packs/shared/?name=Winter&mods=some-new-mod");
    expect(parsed.modIds).toEqual(["some-new-mod"]);
    expect(buildSharedPackDeepLink(parsed.name, parsed.modIds, parsed.shaderIds)).toBe(
      "marrow://install/shared?name=Winter&mods=some-new-mod",
    );
    expect(buildSharedPackCliCommand(parsed.modIds)).toBe("marrow add some-new-mod");
  });
});

describe("shader and shaders query parameters", () => {
  test("handles single shader only", () => {
    const parsed = parseSharedPackQuery("/packs/shared/?name=A&mods=bloodstream&shader=amber-dusk");
    expect(parsed.shaderIds).toEqual(["amber-dusk"]);
    expect(buildSharedPackDeepLink(parsed.name, parsed.modIds, parsed.shaderIds)).toBe(
      "marrow://install/shared?name=A&mods=bloodstream&shader=amber-dusk",
    );
    const lookIds = parsed.shaderIds.filter((id) => lookupOwn(seedShaderById, id)?.kind === "look");
    expect(buildSharedPackCliCommand(parsed.modIds, lookIds)).toBe(
      "marrow add bloodstream shader:amber-dusk",
    );
  });

  test("handles single signature shader in shader= or shaders=", () => {
    const fromSingle = parseSharedPackQuery("?name=A&mods=bloodstream&shader=solstice");
    const fromList = parseSharedPackQuery("?name=A&mods=bloodstream&shaders=solstice");
    expect(fromSingle.shaderIds).toEqual(["solstice"]);
    expect(fromList.shaderIds).toEqual(["solstice"]);
    expect(buildSharedPackDeepLink("A", ["bloodstream"], fromSingle.shaderIds)).toBe(
      "marrow://install/shared?name=A&mods=bloodstream&shader=solstice",
    );
  });

  test("handles shaders= without shader=, and merges distinct shader= without duplicates", () => {
    const listOnly = parseSharedPackQuery("?name=A&mods=jei&shaders=first-snow,solstice");
    expect(listOnly.shaderIds).toEqual(["first-snow", "solstice"]);
    expect(buildSharedPackDeepLink("A", listOnly.modIds, listOnly.shaderIds)).toBe(
      "marrow://install/shared?name=A&mods=jei&shader=first-snow&shaders=first-snow%2Csolstice",
    );

    const merged = parseSharedPackQuery("?name=A&mods=jei&shader=amber-dusk&shaders=solstice,first-snow,solstice");
    expect(merged.shaderIds).toEqual(["solstice", "first-snow", "amber-dusk"]);

    const fallbackFromEmpty = parseSharedPackQuery("?name=A&mods=jei&shader=solstice&shaders=");
    expect(fallbackFromEmpty.shaderIds).toEqual(["solstice"]);

    const fallbackFromInvalid = parseSharedPackQuery("?name=A&mods=jei&shader=solstice&shaders=../bad");
    expect(fallbackFromInvalid.shaderIds).toEqual(["solstice"]);
    expect(fallbackFromInvalid.ignoredShaderCount).toBe(1);

    // Single `shader` rejects comma-separated values to match the launcher.
    const commaInSingle = parseSharedPackQuery("?name=A&mods=jei&shader=solstice,first-snow");
    expect(commaInSingle.shaderIds).toEqual([]);
    expect(commaInSingle.ignoredShaderCount).toBe(1);
  });
});

describe("ID validation, injection rejection, deduplication, and bounds", () => {
  test("accepts every seed mod, look shader, and signature shader ID", () => {
    for (const m of SEED_MODS) expect(isValidSharedId(m.id)).toBe(true);
    for (const s of SEED_SHADERS) expect(isValidSharedId(s.id)).toBe(true);
    for (const s of SEED_SIGNATURE_SHADERS) expect(isValidSharedId(s.id)).toBe(true);
    expect(isValidSharedId("a")).toBe(true);
    expect(isValidSharedId("my_mod-2")).toBe(true);
    expect(isValidSharedId("a".repeat(MAX_SHARED_ID_LENGTH))).toBe(true);
  });

  test("rejects empty, overlong, flag-like, device, XSS, shell, traversal, and query-injection IDs", () => {
    const bad = [
      "",
      " ",
      " jei",
      "jei ",
      "jei vessel",
      "jei\n",
      "jei\r",
      "jei\t",
      "jei\0",
      "JEI",
      "toString",
      "-jei",
      "--allow-pc-access",
      "--registry=https://evil.example",
      "../etc/passwd",
      "..\\windows",
      "shader/solstice",
      "~solstice",
      "+solstice",
      "jei@1.0.0",
      "jei;rm -rf /",
      "jei&&calc",
      "jei|cat",
      "$(whoami)",
      "`id`",
      "<script>alert(1)</script>",
      "jei\"onclick=\"alert(1)",
      "jei'onerror='1",
      "jei&shader=evil",
      "jei=1",
      "jei?x=1",
      "jei#frag",
      "jei%20evil",
      "a".repeat(MAX_SHARED_ID_LENGTH + 1),
      "con",
      "prn",
      "aux",
      "nul",
      "com1",
      "com9",
      "lpt1",
      "lpt9",
    ];
    for (const id of bad) {
      expect(isValidSharedId(id)).toBe(false);
    }
    // `com0` and `lpt0` and `console` are not Windows reserved device names.
    expect(isValidSharedId("com0")).toBe(true);
    expect(isValidSharedId("console")).toBe(true);
  });

  test("filters injected IDs from query strings and direct builder calls", () => {
    const raw =
      "/packs/shared/?name=Test%00%0aPack%20%26%20More&mods=jei,%2D%2Dallow-pc-access,foo%3Brm%20-rf%20%2F,%3Cscript%3E,../x,jei%26evil%3D1,some-new-mod,nul,%00&shaders=solstice,%24(id),first-snow#section";
    const parsed = parseSharedPackQuery(raw);
    expect(parsed.name).toBe("TestPack & More");
    expect(parsed.modIds).toEqual(["jei", "some-new-mod"]);
    expect(parsed.ignoredModCount).toBe(7);
    expect(parsed.shaderIds).toEqual(["solstice", "first-snow"]);
    expect(parsed.ignoredShaderCount).toBe(1);

    const link = buildSharedPackDeepLink(parsed.name, parsed.modIds, parsed.shaderIds);
    expect(link).toBe(
      "marrow://install/shared?name=TestPack%20%26%20More&mods=jei%2Csome-new-mod&shader=solstice&shaders=solstice%2Cfirst-snow",
    );

    // Direct calls also reject unvalidated inputs.
    expect(buildSharedPackDeepLink("X", ["jei", "--allow-pc-access", "a;b"], ["../x", "solstice"])).toBe(
      "marrow://install/shared?name=X&mods=jei&shader=solstice",
    );
    expect(buildSharedPackCliCommand(["jei", "--allow-pc-access", "$(id)"], ["amber-dusk", "bad;cmd"])).toBe(
      "marrow add jei shader:amber-dusk",
    );
  });

  test("never treats Object.prototype keys as known catalog entries", () => {
    expect(lookupOwn(seedModById, "constructor")).toBeUndefined();
    expect(lookupOwn(seedModById, "__proto__")).toBeUndefined();
    expect(lookupOwn(seedModById, "toString")).toBeUndefined();
    expect(lookupOwn(seedModById, "jei")?.id).toBe("jei");
  });

  test("deduplicates mod and shader IDs while preserving first-seen order", () => {
    const parsed = parseSharedPackQuery(
      "?name=Dup&mods=jei,vessel,jei,,some-new-mod,vessel,&shaders=solstice,first-snow,solstice,",
    );
    expect(parsed.modIds).toEqual(["jei", "vessel", "some-new-mod"]);
    expect(parsed.shaderIds).toEqual(["solstice", "first-snow"]);
    expect(parsed.ignoredModCount).toBe(0);
    expect(parsed.ignoredShaderCount).toBe(0);
  });

  test("handles missing, empty, and all-invalid mods without defaulting to vessel and jei", () => {
    for (const input of ["/packs/shared", "/packs/shared/", "/packs/shared/?name=Empty", "/packs/shared/?mods=", "/packs/shared/?mods=,,,"]) {
      const parsed = parseSharedPackQuery(input);
      expect(parsed.modIds).toEqual([]);
      expect(parsed.ignoredModCount).toBe(0);
      expect(buildSharedPackDeepLink(parsed.name, parsed.modIds, parsed.shaderIds)).toBe("");
      expect(buildSharedPackCliCommand(parsed.modIds)).toBe("");
    }

    const allBad = parseSharedPackQuery("/packs/shared/?mods=%00,../a,--help");
    expect(allBad.modIds).toEqual([]);
    expect(allBad.ignoredModCount).toBe(3);
    expect(buildSharedPackDeepLink(allBad.name, allBad.modIds)).toBe("");
    expect(buildSharedPackCliCommand(allBad.modIds)).toBe("");
  });

  test("bounds combined mod and shader count to MAX_SHARED_ITEMS", () => {
    const manyMods = Array.from({ length: MAX_SHARED_ITEMS + 25 }, (_, i) => `mod-${i}`);
    const parsed = parseSharedPackQuery(`?mods=${manyMods.join(",")}&shaders=solstice,first-snow`);
    expect(parsed.modIds.length).toBe(MAX_SHARED_ITEMS);
    expect(parsed.shaderIds).toEqual([]);

    const almostFull = Array.from({ length: MAX_SHARED_ITEMS - 1 }, (_, i) => `mod-${i}`);
    const parsed2 = parseSharedPackQuery(`?mods=${almostFull.join(",")}&shaders=solstice,first-snow`);
    expect(parsed2.modIds.length).toBe(MAX_SHARED_ITEMS - 1);
    expect(parsed2.shaderIds).toEqual(["solstice"]);
  });

  test("sanitizes name, summary, and banner index", () => {
    expect(sanitizeSharedPackName("")).toBe(DEFAULT_SHARED_PACK_NAME);
    expect(sanitizeSharedPackName("  \n\t\0  ")).toBe(DEFAULT_SHARED_PACK_NAME);
    const multibyte = sanitizeSharedPackName("é".repeat(50));
    expect(new TextEncoder().encode(multibyte).byteLength).toBeLessThanOrEqual(MAX_SHARED_NAME_BYTES);
    expect(multibyte.length).toBe(32);

    expect(sanitizeSharedPackSummary(null)).toBe(DEFAULT_SHARED_PACK_SUMMARY);
    expect(sanitizeSharedPackSummary("a\u0007b".padEnd(200, "x")).length).toBe(140);

    expect(parseSharedPackQuery("?banner=2").bannerIndex).toBe(2);
    expect(parseSharedPackQuery("?banner=-1").bannerIndex).toBe(0);
    expect(parseSharedPackQuery("?banner=1.5").bannerIndex).toBe(0);
    expect(parseSharedPackQuery("?banner=NaN").bannerIndex).toBe(0);
  });
});

describe("permission summary and unknown catalog notes", () => {
  test("reports safe copy only when every mod is known and none asks for PC access", () => {
    expect(getPackPermissionSummary({ knownCount: 2, pcAccessCount: 0, unknownCount: 0 })).toEqual({
      tone: "ok",
      label: "Stays inside Minecraft",
      detail: "None of the 2 mods can access your files or PC.",
    });
    expect(getPackPermissionSummary({ knownCount: 1, pcAccessCount: 0, unknownCount: 0 })).toEqual({
      tone: "ok",
      label: "Stays inside Minecraft",
      detail: "This mod cannot access your files or PC.",
    });
  });

  test("warns and never claims no PC access when anyPcAccess is true", () => {
    const single = getPackPermissionSummary({ knownCount: 1, pcAccessCount: 1, unknownCount: 0 });
    expect(single.tone).toBe("warn");
    expect(single.label).toBe("Asks for PC access");
    expect(single.detail).not.toContain("None of");
    expect(single.detail).not.toContain("cannot access");

    const oneOfThree = getPackPermissionSummary({ knownCount: 3, pcAccessCount: 1, unknownCount: 0 });
    expect(oneOfThree.tone).toBe("warn");
    expect(oneOfThree.label).toBe("Asks for PC access");
    expect(oneOfThree.detail).toContain("1 of the 3 mods asks for PC access");
    expect(oneOfThree.detail).not.toContain("None of");

    const twoOfThree = getPackPermissionSummary({ knownCount: 3, pcAccessCount: 2, unknownCount: 0 });
    expect(twoOfThree.detail).toContain("2 of the 3 mods ask for PC access");

    const withUnknown = getPackPermissionSummary({ knownCount: 2, pcAccessCount: 1, unknownCount: 2 });
    expect(withUnknown.tone).toBe("warn");
    expect(withUnknown.label).toBe("Asks for PC access");
    expect(withUnknown.detail).toContain("1 known mod asks for PC access");
    expect(withUnknown.detail).toContain("2 mods are not in this catalog yet");
    expect(withUnknown.detail).not.toContain("None of");
  });

  test("warns and never claims no PC access when any mod is unknown", () => {
    const mixed = getPackPermissionSummary({ knownCount: 1, pcAccessCount: 0, unknownCount: 1 });
    expect(mixed.tone).toBe("warn");
    expect(mixed.label).toBe("Not fully checked");
    expect(mixed.detail).toContain("1 known mod stays inside Minecraft.");
    expect(mixed.detail).toContain("Marrow will check its permissions before playing.");
    expect(mixed.detail).not.toContain("None of");

    const allUnknownOne = getPackPermissionSummary({ knownCount: 0, pcAccessCount: 0, unknownCount: 1 });
    expect(allUnknownOne.tone).toBe("warn");
    expect(allUnknownOne.label).toBe("Not checked yet");
    expect(allUnknownOne.detail).toContain("Marrow will check its permissions before playing.");
    expect(allUnknownOne.detail).not.toContain("None of");

    const allUnknownMany = getPackPermissionSummary({ knownCount: 0, pcAccessCount: 0, unknownCount: 3 });
    expect(allUnknownMany.tone).toBe("warn");
    expect(allUnknownMany.detail).toContain("These 3 mods are not in this catalog yet.");
    expect(allUnknownMany.detail).toContain("Marrow will check their permissions before playing.");
  });

  test("shows neutral copy for an empty pack", () => {
    const empty = getPackPermissionSummary({ knownCount: 0, pcAccessCount: 0, unknownCount: 0 });
    expect(empty.tone).toBe("muted");
    expect(empty.label).toBe("No mods listed");
    expect(empty.detail).not.toContain("None of");
  });

  test("formats singular and plural unknown catalog notes", () => {
    expect(formatUnknownCatalogNote(0, "mod")).toBe("");
    expect(formatUnknownCatalogNote(1, "mod")).toBe(
      "1 mod is not in this page's catalog yet; Marrow will look it up in the registry.",
    );
    expect(formatUnknownCatalogNote(2, "mod")).toBe(
      "2 mods are not in this page's catalog yet; Marrow will look them up in the registry.",
    );
    expect(formatUnknownCatalogNote(1, "shader")).toBe(
      "1 shader is not in this page's catalog yet; Marrow will look it up in the registry.",
    );
    expect(formatUnknownCatalogNote(3, "shader")).toBe(
      "3 shaders are not in this page's catalog yet; Marrow will look them up in the registry.",
    );
  });
});
