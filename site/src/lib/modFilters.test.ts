import { describe, expect, test } from "bun:test";
import {
  compareMcVersionsDesc,
  deriveModMcVersions,
  MAX_MOD_CATEGORIES,
  normalizeModCategories,
  resolveModMcVersions,
  SEED_MODS,
} from "../data/catalogSeed";
import {
  buildModFilterSearch,
  collectMcVersions,
  filterMods,
  formatCardMcVersions,
  hasActiveModFilters,
  parseModFilterParams,
  toggleCategory,
  toggleMcVersion,
  type FilterableMod,
} from "./modFilters";

const SAMPLE_MODS: readonly FilterableMod[] = [
  {
    id: "laserio",
    name: "LaserIO",
    summary: "Move items, fluids, and energy over laser beams.",
    author: "MarrowMC",
    categories: ["tech"],
    categoryLabels: ["Tech"],
    mcVersions: ["26.4.1"],
  },
  {
    id: "jei",
    name: "JEI",
    summary: "Item and recipe viewer for every crafting grid.",
    author: "MarrowMC",
    categories: ["utility"],
    categoryLabels: ["Utility"],
    mcVersions: ["27.1", "26.4.1"],
  },
  {
    id: "storagedrawers",
    name: "Storage Drawers",
    summary: "Compact visual bulk storage blocks.",
    author: "Alice",
    categories: ["tech", "utility", "decoration"],
    categoryLabels: ["Tech", "Utility", "Decoration"],
    mcVersions: ["27.1"],
  },
  {
    id: "earshot",
    name: "Earshot",
    summary: "Proximity voice chat for multiplayer worlds.",
    author: "Bob",
    categories: ["social"],
    categoryLabels: ["Social"],
    mcVersions: ["26.4.1"],
  },
];

describe("catalogSeed category and MC version normalization", () => {
  test("normalizeModCategories puts primary first, deduplicates, and ignores unknown values", () => {
    expect(MAX_MOD_CATEGORIES).toBe(4);
    expect(normalizeModCategories("tech")).toEqual(["tech"]);
    expect(normalizeModCategories("tech", undefined)).toEqual(["tech"]);
    expect(normalizeModCategories("utility", ["tech", "utility", "tech", "magic", 42])).toEqual([
      "utility",
      "tech",
    ]);
    expect(normalizeModCategories("unknown", ["visuals"])).toEqual(["utility", "visuals"]);
    expect(normalizeModCategories("social", "not-an-array")).toEqual(["social"]);
  });

  test("compareMcVersionsDesc sorts numeric drops newest-first and releases before prereleases", () => {
    const input = ["1.21.1", "26.4", "27.1-rc-1", "26.4.1", "27.10", "27.2", "27.1", "27.1.1", "27.1-rc-2"];
    expect([...input].sort(compareMcVersionsDesc)).toEqual([
      "27.10",
      "27.2",
      "27.1.1",
      "27.1",
      "27.1-rc-2",
      "27.1-rc-1",
      "26.4.1",
      "26.4",
      "1.21.1",
    ]);
  });

  test("deriveModMcVersions skips yanked versions, deduplicates, sorts, and uses fallback when empty", () => {
    const versions = [
      { version: "0.0.1", mc: "26.3", yanked: true },
      { version: "0.0.2", mc: "26.4.1" },
      { version: "0.0.3", mc: " 26.4.1 " },
      { version: "0.0.4", mc: "27.1", yanked: false },
    ];
    expect(deriveModMcVersions(versions)).toEqual(["27.1", "26.4.1"]);
    expect(deriveModMcVersions([{ version: "0.0.1", mc: "26.3", yanked: true }], "26.4.1")).toEqual(["26.4.1"]);
    expect(deriveModMcVersions([], "26.4.1")).toEqual(["26.4.1"]);
    expect(deriveModMcVersions([])).toEqual([]);
  });

  test("resolveModMcVersions prefers explicit mc_versions, then non-yanked versions, then fallback", () => {
    expect(resolveModMcVersions(["26.4.1", "27.1", "26.4.1", ""], [], "26.4.1")).toEqual(["27.1", "26.4.1"]);
    expect(
      resolveModMcVersions([], [{ mc: "26.4.1" }, { mc: "27.1", yanked: true }], "26.4.1")
    ).toEqual(["26.4.1"]);
    expect(resolveModMcVersions(undefined, undefined, "26.4.1")).toEqual(["26.4.1"]);
  });

  test("every SEED_MODS entry carries normalized categories and mcVersions", () => {
    for (const mod of SEED_MODS) {
      expect(mod.categories[0]).toBe(mod.category);
      expect(mod.categoryLabels[0]).toBe(mod.categoryLabel);
      expect(mod.mcVersions).toContain(mod.mc);
    }
  });
});

describe("modFilters", () => {
  test("collectMcVersions deduplicates and sorts newest-first", () => {
    expect(collectMcVersions(SAMPLE_MODS)).toEqual(["27.1", "26.4.1"]);
    expect(collectMcVersions([], "26.4.1")).toEqual(["26.4.1"]);
  });

  test("filterMods uses OR within categories, OR within mcVersions, and AND across axes", () => {
    const ids = (q: string, categories: FilterableMod["categories"], mcVersions: string[]) =>
      filterMods(SAMPLE_MODS, { query: q, categories: [...categories], mcVersions }).map((m) => m.id);

    expect(ids("", [], [])).toEqual(["laserio", "jei", "storagedrawers", "earshot"]);
    // Multi-category mod appears under each of its categories, and only once in a union.
    expect(ids("", ["decoration"], [])).toEqual(["storagedrawers"]);
    expect(ids("", ["tech", "utility"], [])).toEqual(["laserio", "jei", "storagedrawers"]);
    // OR within MC versions.
    expect(ids("", [], ["27.1"])).toEqual(["jei", "storagedrawers"]);
    expect(ids("", [], ["27.1", "26.4.1"])).toEqual(["laserio", "jei", "storagedrawers", "earshot"]);
    // AND across category, MC version, and search.
    expect(ids("", ["tech"], ["27.1"])).toEqual(["storagedrawers"]);
    expect(ids("alice", ["tech"], ["27.1"])).toEqual(["storagedrawers"]);
    expect(ids("laser", ["tech"], ["27.1"])).toEqual([]);
  });

  test("filterMods supports multi-token search across name, id, summary, author, categories, and mcVersions", () => {
    const ids = (query: string) =>
      filterMods(SAMPLE_MODS, { query, categories: [], mcVersions: [] }).map((m) => m.id);

    expect(ids("  ")).toEqual(["laserio", "jei", "storagedrawers", "earshot"]);
    expect(ids("bob voice")).toEqual(["earshot"]);
    expect(ids("storagedrawers")).toEqual(["storagedrawers"]);
    expect(ids("decoration 27.1")).toEqual(["storagedrawers"]);
    expect(ids("marrowmc 27.1")).toEqual(["jei"]);
    expect(ids("tech storage")).toEqual(["storagedrawers"]);
    expect(ids("tech voice")).toEqual([]);
  });

  test("toggleCategory and toggleMcVersion maintain canonical ordering", () => {
    expect(toggleCategory([], "utility")).toEqual(["utility"]);
    expect(toggleCategory(["utility"], "tech")).toEqual(["tech", "utility"]);
    expect(toggleCategory(["tech", "utility"], "tech")).toEqual(["utility"]);

    expect(toggleMcVersion([], "26.4.1")).toEqual(["26.4.1"]);
    expect(toggleMcVersion(["26.4.1"], "27.1")).toEqual(["27.1", "26.4.1"]);
    expect(toggleMcVersion(["27.1", "26.4.1"], "27.1")).toEqual(["26.4.1"]);
  });

  test("parseModFilterParams and buildModFilterSearch round-trip cleanly", () => {
    expect(parseModFilterParams("")).toEqual({ query: "", categories: [], mcVersions: [] });
    expect(
      parseModFilterParams("?q=bulk+storage&cat=utility,tech,bogus&cat=TECH&mc=26.4.1,27.1,99.0", [
        "27.1",
        "26.4.1",
      ])
    ).toEqual({
      query: "bulk storage",
      categories: ["tech", "utility"],
      mcVersions: ["27.1", "26.4.1"],
    });
    expect(parseModFilterParams("?cat=tech%2Csocial&mc=26.4.1")).toEqual({
      query: "",
      categories: ["tech", "social"],
      mcVersions: ["26.4.1"],
    });

    const built = buildModFilterSearch({
      query: "  bulk storage ",
      categories: ["utility", "tech"],
      mcVersions: ["26.4.1", "27.1"],
    });
    expect(built).toBe("?q=bulk%20storage&cat=tech,utility&mc=27.1,26.4.1");
    expect(parseModFilterParams(built, ["27.1", "26.4.1"])).toEqual({
      query: "bulk storage",
      categories: ["tech", "utility"],
      mcVersions: ["27.1", "26.4.1"],
    });
    expect(buildModFilterSearch({ query: "   ", categories: [], mcVersions: [] })).toBe("");
    expect(hasActiveModFilters({ query: "   ", categories: [], mcVersions: [] })).toBe(false);
    expect(hasActiveModFilters({ query: "", categories: ["tech"], mcVersions: [] })).toBe(true);
    expect(hasActiveModFilters({ query: "", categories: [], mcVersions: ["26.4.1"] })).toBe(true);
  });

  test("formatCardMcVersions formats 0, 1, 2, and 3+ versions compactly", () => {
    expect(formatCardMcVersions([])).toBeNull();
    expect(formatCardMcVersions(["26.4.1"])).toEqual({ label: "26.4.1" });
    expect(formatCardMcVersions(["27.1", "26.4.1"])).toEqual({ label: "27.1, 26.4.1" });
    expect(formatCardMcVersions(["27.2", "27.1", "26.4.1"])).toEqual({
      label: "27.2 +2",
      title: "Minecraft 27.2, 27.1, 26.4.1",
    });
  });
});
