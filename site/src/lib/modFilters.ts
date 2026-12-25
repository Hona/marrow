import {
  compareMcVersionsDesc,
  isModCategory,
  MOD_CATEGORIES,
  type CatalogMod,
  type ModCategory,
} from "../data/catalogSeed";

export interface ModFilterState {
  query: string;
  categories: ModCategory[];
  mcVersions: string[];
}

export type FilterableMod = Pick<
  CatalogMod,
  "id" | "name" | "summary" | "author" | "categories" | "categoryLabels" | "mcVersions"
>;

/** Collects distinct Minecraft versions across a mod list, sorted newest-first. */
export function collectMcVersions(
  mods: readonly Pick<CatalogMod, "mcVersions">[],
  fallback?: string
): string[] {
  const seen = new Set<string>();
  for (const mod of mods) {
    for (const raw of mod.mcVersions) {
      const v = raw.trim();
      if (v) seen.add(v);
    }
  }
  if (seen.size === 0 && fallback && fallback.trim()) {
    return [fallback.trim()];
  }
  return [...seen].sort(compareMcVersionsDesc);
}

/**
 * Filters mods using OR within selected categories, OR within selected Minecraft
 * versions, and AND across search, categories, and Minecraft versions.
 * Search splits on whitespace and requires every token to match at least one field.
 */
export function filterMods<T extends FilterableMod>(
  mods: readonly T[],
  state: ModFilterState
): T[] {
  const catSet = state.categories.length > 0 ? new Set<ModCategory>(state.categories) : null;
  const mcSet = state.mcVersions.length > 0 ? new Set<string>(state.mcVersions) : null;
  const tokens = state.query
    .trim()
    .toLowerCase()
    .split(/\s+/)
    .filter((t) => t.length > 0);

  if (!catSet && !mcSet && tokens.length === 0) {
    return [...mods];
  }

  return mods.filter((mod) => {
    if (catSet && !mod.categories.some((c) => catSet.has(c))) {
      return false;
    }
    if (mcSet && !mod.mcVersions.some((v) => mcSet.has(v))) {
      return false;
    }
    if (tokens.length === 0) return true;

    const haystack = [
      mod.name,
      mod.id,
      mod.summary,
      mod.author,
      ...mod.categories,
      ...mod.categoryLabels,
      ...mod.mcVersions,
    ]
      .join("\n")
      .toLowerCase();

    return tokens.every((tok) => haystack.includes(tok));
  });
}

/** Toggles a category tag and keeps canonical MOD_CATEGORIES order. */
export function toggleCategory(current: readonly ModCategory[], id: ModCategory): ModCategory[] {
  const next = new Set<ModCategory>(current);
  if (next.has(id)) next.delete(id);
  else next.add(id);
  return MOD_CATEGORIES.filter((c) => next.has(c));
}

/** Toggles a Minecraft version tag and keeps newest-first order. */
export function toggleMcVersion(current: readonly string[], version: string): string[] {
  const v = version.trim();
  if (!v) return [...current];
  const next = new Set<string>(current);
  if (next.has(v)) next.delete(v);
  else next.add(v);
  return [...next].sort(compareMcVersionsDesc);
}

/** Returns true when any search text, category tag, or Minecraft version tag is active. */
export function hasActiveModFilters(state: ModFilterState): boolean {
  return state.query.trim().length > 0 || state.categories.length > 0 || state.mcVersions.length > 0;
}

/** Parses `q`, `cat`, and `mc` URL search parameters (comma-separated or repeated). */
export function parseModFilterParams(
  search: string,
  availableMc?: readonly string[]
): ModFilterState {
  const raw = search.startsWith("?") ? search.slice(1) : search;
  const params = new URLSearchParams(raw);
  const query = params.get("q") ?? "";

  const catSet = new Set<ModCategory>();
  for (const entry of params.getAll("cat")) {
    for (const part of entry.split(",")) {
      const candidate = part.trim().toLowerCase();
      if (isModCategory(candidate)) catSet.add(candidate);
    }
  }
  const categories = MOD_CATEGORIES.filter((c) => catSet.has(c));

  const allowedMc = availableMc ? new Set(availableMc) : null;
  const mcSet = new Set<string>();
  for (const entry of params.getAll("mc")) {
    for (const part of entry.split(",")) {
      const candidate = part.trim();
      if (!candidate) continue;
      if (!allowedMc || allowedMc.has(candidate)) mcSet.add(candidate);
    }
  }
  const mcVersions = [...mcSet].sort(compareMcVersionsDesc);

  return { query, categories, mcVersions };
}

/** Serializes active filter state into a clean query string ("" when empty). */
export function buildModFilterSearch(state: ModFilterState): string {
  const parts: string[] = [];
  const q = state.query.trim();
  if (q) {
    parts.push(`q=${encodeURIComponent(q)}`);
  }
  if (state.categories.length > 0) {
    const ordered = MOD_CATEGORIES.filter((c) => state.categories.includes(c));
    if (ordered.length > 0) {
      parts.push(`cat=${ordered.map(encodeURIComponent).join(",")}`);
    }
  }
  if (state.mcVersions.length > 0) {
    const unique = [...new Set(state.mcVersions.map((v) => v.trim()).filter(Boolean))].sort(
      compareMcVersionsDesc
    );
    if (unique.length > 0) {
      parts.push(`mc=${unique.map(encodeURIComponent).join(",")}`);
    }
  }
  return parts.length > 0 ? `?${parts.join("&")}` : "";
}

/** Formats a mod's supported Minecraft versions compactly for grid cards. */
export function formatCardMcVersions(
  mcVersions: readonly string[]
): { label: string; title?: string } | null {
  if (mcVersions.length === 0) return null;
  if (mcVersions.length === 1) return { label: mcVersions[0] };
  if (mcVersions.length === 2) return { label: `${mcVersions[0]}, ${mcVersions[1]}` };
  return {
    label: `${mcVersions[0]} +${mcVersions.length - 1}`,
    title: `Minecraft ${mcVersions.join(", ")}`,
  };
}
