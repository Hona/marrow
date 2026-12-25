package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.JsonSyntaxException;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.VirtualPackV2;
import com.mojang.datafixers.util.Either;
import com.mojang.datafixers.util.Pair;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.SimpleBlockFeature;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.FeaturePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.ListPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;

/**
 * Declarative, config-gated, multi-mod-safe {@code data/<ns>/marrow_worldgen/} removals and
 * feature block swaps for Minecraft {@code 26.4.1}:
 * <ul>
 *   <li>{@code biome_feature_removals.json}: cancels matching {@link PlacedFeature} placements
 *       during {@code ChunkGenerator.applyBiomeDecoration} without mutating {@code FeatureSorter}
 *       order or blocking {@code /place feature}.</li>
 *   <li>{@code pool_removals.json}: removes or replaces matching {@link StructurePoolElement}
 *       entries with {@link EmptyPoolElement#INSTANCE} inside {@link Mc264WorldgenAdditions}.</li>
 *   <li>{@code feature_block_swaps.json}: swaps placed {@link BlockState}s inside named
 *       {@link Feature} definitions (including nested {@link SimpleBlockFeature} sub-features
 *       such as {@code minecraft:nylium_bonemeal}).</li>
 * </ul>
 *
 * <p>Common and dedicated-server-safe. All rules are gated by {@link Mc264WorldgenConfig}
 * ({@code config_key}, {@code config_default}, {@code invert}) plus optional
 * {@code dimensions_blacklist} and {@code dimensions_blacklist_config_key}, and cleared on
 * {@link #reset()}.
 */
public final class Mc264WorldgenRemovals {
    /** Relative data path for biome {@link PlacedFeature} cancellation rules. */
    public static final String BIOME_FEATURE_REMOVALS_PATH = "marrow_worldgen/biome_feature_removals.json";
    /** Relative data path for jigsaw {@link StructureTemplatePool} element removal rules. */
    public static final String POOL_REMOVALS_PATH = "marrow_worldgen/pool_removals.json";
    /** Relative data path for named {@link Feature} block-state swap rules. */
    public static final String FEATURE_BLOCK_SWAPS_PATH = "marrow_worldgen/feature_block_swaps.json";
    /** Maximum entries parsed from a single JSON file. */
    public static final int MAX_ENTRIES_PER_FILE = 4096;
    /** Maximum bytes parsed from a single JSON file (2 MiB). */
    public static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    /** Maximum distinct features visited when traversing {@link Feature#getSubFeatures()}. */
    private static final int MAX_SUBFEATURE_VISIT = 256;

    private static final VarHandle VH_FPE_FEATURE;
    private static final VarHandle VH_SPE_TEMPLATE;
    private static final VarHandle VH_LPE_ELEMENTS;

    static {
        VarHandle fpe = null;
        VarHandle spe = null;
        VarHandle lpe = null;
        try {
            fpe = MethodHandles.privateLookupIn(FeaturePoolElement.class, MethodHandles.lookup())
                .findVarHandle(FeaturePoolElement.class, "feature", Holder.class);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Checked before use.
        }
        try {
            spe = MethodHandles.privateLookupIn(SinglePoolElement.class, MethodHandles.lookup())
                .findVarHandle(SinglePoolElement.class, "template", Either.class);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Checked before use.
        }
        try {
            lpe = MethodHandles.privateLookupIn(ListPoolElement.class, MethodHandles.lookup())
                .findVarHandle(ListPoolElement.class, "elements", List.class);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Checked before use.
        }
        VH_FPE_FEATURE = fpe;
        VH_SPE_TEMPLATE = spe;
        VH_LPE_ELEMENTS = lpe;
    }

    /** Summary returned by {@link #apply}. */
    public record ApplyResult(
        int featureRules,
        int matchedPlacedFeatures,
        int swapRules,
        int matchedSwapFeatures,
        int disabled,
        int skipped
    ) {}

    /** Parsed {@code biome_feature_removals.json} rule (also exposed for unit tests). */
    public record FeatureRemovalSpec(
        String id,
        List<String> biomes,
        List<String> steps,
        List<String> featureTypes,
        List<String> namespaces,
        List<String> placedFeatures,
        String excludeTag,
        List<String> dimensionsBlacklist
    ) {}

    /** Parsed {@code pool_removals.json} rule (also exposed for unit tests). */
    public record PoolRemovalSpec(
        String pool,
        String matchFeature,
        String matchLocation,
        String matchFeatureType,
        boolean replaceWithEmpty
    ) {}

    /** Parsed {@code feature_block_swaps.json} rule (also exposed for unit tests). */
    public record FeatureSwapSpec(
        List<String> features,
        Map<String, String> swaps,
        List<String> dimensionsBlacklist
    ) {}

    private record DimFilter(Set<String> exact, List<String> globs) {
        static final DimFilter EMPTY = new DimFilter(Set.of(), List.of());

        static DimFilter of(List<String> raw) {
            if (raw == null || raw.isEmpty()) return EMPTY;
            HashSet<String> ex = new HashSet<>();
            ArrayList<String> gl = new ArrayList<>();
            for (String s : raw) {
                if (s == null || s.isEmpty()) continue;
                String norm = normalizePattern(s);
                if (norm.indexOf('*') >= 0) {
                    gl.add(norm);
                } else {
                    ex.add(norm);
                }
            }
            if (ex.isEmpty() && gl.isEmpty()) return EMPTY;
            return new DimFilter(Collections.unmodifiableSet(ex), List.copyOf(gl));
        }

        boolean isBlacklisted(String dimId) {
            if (dimId == null || (exact.isEmpty() && globs.isEmpty())) return false;
            if (exact.contains(dimId)) return true;
            for (int i = 0; i < globs.size(); i++) {
                if (globMatches(globs.get(i), dimId)) return true;
            }
            return false;
        }
    }

    private record CompiledRemovalRule(
        int stepMask,
        Set<BiomeGenerationSettings> biomeSettings, // null = all biomes
        DimFilter dimBlacklist
    ) {}

    private record CompiledFeatureEntry(boolean hasBiomeFilter, List<CompiledRemovalRule> rules) {}

    private record CompiledSwapRule(IdentityHashMap<Block, BlockState> swaps, DimFilter dimBlacklist) {}

    private record ActiveCancel(PlacedFeature feature, List<CompiledRemovalRule> rules) {}

    private record Snapshot(
        IdentityHashMap<PlacedFeature, CompiledFeatureEntry> featureRemovals,
        IdentityHashMap<SimpleBlockFeature, List<CompiledSwapRule>> blockSwaps
    ) {
        boolean isEmpty() {
            return featureRemovals.isEmpty() && blockSwaps.isEmpty();
        }
    }

    private static volatile Snapshot activeSnapshot;
    private static volatile WeakReference<RegistryAccess> lastAppliedAccess = new WeakReference<>(null);
    private static final ThreadLocal<ActiveCancel> ACTIVE_CANCEL = new ThreadLocal<>();

    private Mc264WorldgenRemovals() {}

    /** Clears all active feature-removal and block-swap snapshots on server stop or unload. */
    public static void reset() {
        activeSnapshot = null;
        lastAppliedAccess = new WeakReference<>(null);
        ACTIVE_CANCEL.remove();
    }

    /** Returns {@code true} when any biome feature removal rule is currently active. */
    public static boolean hasActiveFeatureRemovals() {
        Snapshot s = activeSnapshot;
        return s != null && !s.featureRemovals.isEmpty();
    }

    /** Returns {@code true} when any feature block-swap rule is currently active. */
    public static boolean hasActiveBlockSwaps() {
        Snapshot s = activeSnapshot;
        return s != null && !s.blockSwaps.isEmpty();
    }

    /**
     * Loads and compiles all mounted {@code biome_feature_removals.json} and
     * {@code feature_block_swaps.json} files against {@code registries}. Idempotent per
     * {@link RegistryAccess}.
     */
    public static ApplyResult apply(
        RegistryAccess registries,
        VirtualPackV2 vpack,
        Mc264WorldgenConfig config,
        HostDiagRing diag
    ) {
        Mc264WorldgenConfig cfg = config != null ? config : Mc264WorldgenConfig.EMPTY;
        if (registries == null || vpack == null) {
            return new ApplyResult(0, 0, 0, 0, 0, 0);
        }
        if (lastAppliedAccess.get() == registries) {
            return new ApplyResult(0, 0, 0, 0, 0, 0);
        }
        activeSnapshot = null;
        ACTIVE_CANCEL.remove();

        Set<String> nsSet = vpack.getNamespaces(true);
        if (nsSet.isEmpty()) {
            lastAppliedAccess = new WeakReference<>(registries);
            return new ApplyResult(0, 0, 0, 0, 0, 0);
        }
        String[] namespaces = nsSet.toArray(new String[0]);
        Arrays.sort(namespaces);

        int[] counts = new int[4]; // [0]=featRules, [1]=swapRules, [2]=disabled, [3]=skipped
        ArrayList<FeatureRemovalSpec> removalSpecs = new ArrayList<>();
        ArrayList<FeatureSwapSpec> swapSpecs = new ArrayList<>();

        for (String ns : namespaces) {
            byte[] remBytes = vpack.getResource(true, ns, BIOME_FEATURE_REMOVALS_PATH);
            if (remBytes != null) {
                parseFeatureRemovals(ns, remBytes, cfg, removalSpecs, counts, diag);
            }
            byte[] swapBytes = vpack.getResource(true, ns, FEATURE_BLOCK_SWAPS_PATH);
            if (swapBytes != null) {
                parseFeatureSwaps(ns, swapBytes, cfg, swapSpecs, counts, diag);
            }
        }

        IdentityHashMap<PlacedFeature, CompiledFeatureEntry> compiledRemovals = new IdentityHashMap<>();
        if (!removalSpecs.isEmpty()) {
            compileFeatureRemovals(registries, removalSpecs, compiledRemovals, counts, diag);
        }

        IdentityHashMap<SimpleBlockFeature, List<CompiledSwapRule>> compiledSwaps = new IdentityHashMap<>();
        if (!swapSpecs.isEmpty()) {
            compileFeatureSwaps(registries, swapSpecs, compiledSwaps, counts, diag);
        }

        Snapshot snap = new Snapshot(compiledRemovals, compiledSwaps);
        activeSnapshot = snap.isEmpty() ? null : snap;
        lastAppliedAccess = new WeakReference<>(registries);

        ApplyResult res = new ApplyResult(
            counts[0], compiledRemovals.size(), counts[1], compiledSwaps.size(), counts[2], counts[3]);
        if (diag != null && (res.featureRules() > 0 || res.swapRules() > 0 || res.disabled() > 0)) {
            diag.info("WG_REMOVALS_APPLIED",
                "Applied marrow_worldgen removals: feature_rules=" + res.featureRules()
                    + " matched_placed=" + res.matchedPlacedFeatures()
                    + " swap_rules=" + res.swapRules()
                    + " matched_simple_features=" + res.matchedSwapFeatures()
                    + " disabled=" + res.disabled()
                    + " skipped=" + res.skipped());
        }
        return res;
    }

    /**
     * Applies all mounted {@code pool_removals.json} files into {@code rawMut} and the live
     * {@link StructureTemplatePool} {@code templates} lists before {@code pool_additions.json}.
     * Returns the number of raw pool entries removed or replaced with {@link EmptyPoolElement}.
     */
    static int applyPoolRemovals(
        String[] namespaces,
        VirtualPackV2 vpack,
        Registry<StructureTemplatePool> poolReg,
        Mc264WorldgenConfig cfg,
        IdentityHashMap<StructureTemplatePool, List<Pair<StructurePoolElement, Integer>>> rawMut,
        IdentityHashMap<StructureTemplatePool, List<StructurePoolElement>> savedOriginals,
        int[] addCounts,
        HostDiagRing diag
    ) {
        if (namespaces == null || vpack == null || poolReg == null) return 0;
        ArrayList<PoolRemovalSpec> specs = new ArrayList<>();
        int[] stats = new int[2]; // [0]=disabled, [1]=skipped
        for (String ns : namespaces) {
            byte[] bytes = vpack.getResource(true, ns, POOL_REMOVALS_PATH);
            if (bytes != null) {
                parsePoolRemovals(ns, bytes, cfg, specs, stats, diag);
            }
        }
        if (addCounts != null && addCounts.length > 2) {
            addCounts[2] += stats[1];
        }
        if (specs.isEmpty()) return 0;

        int modified = 0;
        for (PoolRemovalSpec spec : specs) {
            List<StructureTemplatePool> targets = resolvePools(poolReg, spec.pool());
            if (targets.isEmpty()) {
                continue;
            }
            for (StructureTemplatePool pool : targets) {
                modified += applyOnePoolRemoval(pool, spec, rawMut, savedOriginals);
            }
        }
        if (diag != null && (modified > 0 || stats[0] > 0)) {
            diag.info("WG_POOL_REMOVALS_APPLIED",
                "Applied marrow_worldgen pool_removals: rules=" + specs.size()
                    + " modified_entries=" + modified
                    + " disabled=" + stats[0]
                    + " skipped=" + stats[1]);
        }
        return modified;
    }

    /** Applies a single {@link PoolRemovalSpec} to {@code pool} (package-private for unit tests). */
    static int applyOnePoolRemoval(
        StructureTemplatePool pool,
        PoolRemovalSpec spec,
        IdentityHashMap<StructureTemplatePool, List<Pair<StructurePoolElement, Integer>>> rawMut,
        IdentityHashMap<StructureTemplatePool, List<StructurePoolElement>> savedOriginals
    ) {
        if (pool == null || spec == null) return 0;
        List<Pair<StructurePoolElement, Integer>> cur = rawMut.get(pool);
        if (cur == null) {
            cur = pool.getTemplates();
        }
        if (cur == null || cur.isEmpty()) return 0;

        Set<StructurePoolElement> matched = null;
        ArrayList<Pair<StructurePoolElement, Integer>> next = null;
        int changed = 0;
        for (int i = 0; i < cur.size(); i++) {
            Pair<StructurePoolElement, Integer> pair = cur.get(i);
            StructurePoolElement elem = pair.getFirst();
            if (elem != null && elem != EmptyPoolElement.INSTANCE && matchesPoolElement(elem, spec, 0)) {
                if (matched == null) {
                    matched = Collections.newSetFromMap(new IdentityHashMap<>());
                    next = new ArrayList<>(cur.size());
                    for (int j = 0; j < i; j++) {
                        next.add(cur.get(j));
                    }
                }
                matched.add(elem);
                changed++;
                if (spec.replaceWithEmpty()) {
                    next.add(Pair.of(EmptyPoolElement.INSTANCE, pair.getSecond()));
                }
            } else if (next != null) {
                next.add(pair);
            }
        }
        if (matched == null || changed == 0) return 0;
        if (!Mc264WorldgenAdditions.removeOrReplacePoolElements(
            pool, matched, spec.replaceWithEmpty(), savedOriginals)) {
            return 0;
        }
        rawMut.put(pool, next);
        return changed;
    }

    /**
     * {@code HEAD_VETO} hook on {@code FeaturePlacer.placeWithBiomeCheck} (called exclusively by
     * {@code ChunkGenerator.applyBiomeDecoration}; {@code /place feature} calls
     * {@code PlacedFeature.place} and stays untouched). Returns {@code true} to cancel placement
     * immediately, or installs the per-biome filter scope for {@link #isCancelledForSettings} and
     * returns {@code false}.
     */
    public static boolean beginPlaceWithBiomeCheck(
        PlacedFeature feature,
        BlockPos origin,
        WorldGenLevel level
    ) {
        Snapshot snap = activeSnapshot;
        if (snap == null || snap.featureRemovals.isEmpty() || feature == null) {
            return false;
        }
        ACTIVE_CANCEL.remove();
        CompiledFeatureEntry entry = snap.featureRemovals.get(feature);
        if (entry == null) {
            return false;
        }
        String dimId = dimensionIdOf(level);
        List<CompiledRemovalRule> all = entry.rules();
        ArrayList<CompiledRemovalRule> active = null;
        for (int i = 0; i < all.size(); i++) {
            CompiledRemovalRule r = all.get(i);
            if (r.dimBlacklist().isBlacklisted(dimId)) {
                continue;
            }
            if (r.biomeSettings() == null) {
                return true;
            }
            if (active == null) {
                active = new ArrayList<>(all.size());
            }
            active.add(r);
        }
        if (active == null) {
            return false;
        }
        if (!entry.hasBiomeFilter()) {
            // Features without a BiomeFilter never call BiomeGenerationSettings.hasFeature;
            // evaluate against the chunk center biome instead.
            if (level != null && origin != null) {
                int sampleY = Math.clamp(origin.getY() + 64, level.getMinY(), level.getMaxY());
                Holder<Biome> bh = level.getBiome(new BlockPos(origin.getX() + 8, sampleY, origin.getZ() + 8));
                BiomeGenerationSettings bgs = bh != null ? bh.value().getGenerationSettings() : null;
                if (bgs != null && anyRuleMatchesSettings(active, bgs)) {
                    return true;
                }
            }
            return false;
        }
        ACTIVE_CANCEL.set(new ActiveCancel(feature, active));
        return false;
    }

    /** {@code TAIL} hook on {@code FeaturePlacer.placeWithBiomeCheck}: clears the per-biome cancel scope. */
    public static void endPlaceWithBiomeCheck() {
        Snapshot snap = activeSnapshot;
        if (snap == null || snap.featureRemovals.isEmpty()) {
            return;
        }
        ACTIVE_CANCEL.remove();
    }

    /**
     * Consulted by {@link Mc264BiomeModifiers#filterHasFeature} so per-biome cancellation runs at
     * the exact 3D candidate {@link BlockPos} checked by {@link BiomeFilter}.
     */
    static boolean isCancelledForSettings(BiomeGenerationSettings settings, PlacedFeature feature) {
        Snapshot snap = activeSnapshot;
        if (snap == null || snap.featureRemovals.isEmpty() || settings == null || feature == null) {
            return false;
        }
        ActiveCancel ac = ACTIVE_CANCEL.get();
        if (ac == null || ac.feature() != feature) {
            return false;
        }
        return anyRuleMatchesSettings(ac.rules(), settings);
    }

    private static boolean anyRuleMatchesSettings(List<CompiledRemovalRule> rules, BiomeGenerationSettings settings) {
        for (int i = 0; i < rules.size(); i++) {
            Set<BiomeGenerationSettings> set = rules.get(i).biomeSettings();
            if (set == null || set.contains(settings)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code REDIRECT_INVOKE} hook on {@link BlockStateProvider#getOptionalState} inside
     * {@link SimpleBlockFeature#place}.
     */
    public static BlockState onSimpleBlockState(
        BlockStateProvider provider,
        LevelAccessor level,
        RandomSource random,
        BlockPos pos,
        SimpleBlockFeature self
    ) {
        BlockState state = provider.getOptionalState(level, random, pos);
        if (state == null || self == null) {
            return state;
        }
        Snapshot snap = activeSnapshot;
        if (snap == null || snap.blockSwaps.isEmpty()) {
            return state;
        }
        List<CompiledSwapRule> rules = snap.blockSwaps.get(self);
        if (rules == null) {
            return state;
        }
        String dimId = null;
        boolean dimResolved = false;
        Block blk = state.getBlock();
        for (int i = 0; i < rules.size(); i++) {
            CompiledSwapRule r = rules.get(i);
            BlockState target = r.swaps().get(blk);
            if (target == null) continue;
            if (r.dimBlacklist() != DimFilter.EMPTY) {
                if (!dimResolved) {
                    dimId = dimensionIdOf(level);
                    dimResolved = true;
                }
                if (r.dimBlacklist().isBlacklisted(dimId)) continue;
            }
            return Mc264BiomeModifiers.copyMatchingProperties(state, target);
        }
        return state;
    }

    private static String dimensionIdOf(LevelAccessor level) {
        if (level instanceof ServerLevel sl) {
            return sl.dimension().identifier().toString();
        }
        if (level instanceof WorldGenLevel wgl) {
            try {
                ServerLevel sl = wgl.getLevel();
                if (sl != null) {
                    return sl.dimension().identifier().toString();
                }
            } catch (RuntimeException ignored) {
                // Synthetic test WorldGenLevel without a backing ServerLevel.
            }
        }
        return null;
    }

    /** Parses a {@code biome_feature_removals.json} payload (package-private for tests). */
    static List<FeatureRemovalSpec> parseFeatureRemovals(
        String ns,
        byte[] bytes,
        Mc264WorldgenConfig cfg,
        List<FeatureRemovalSpec> out,
        int[] counts,
        HostDiagRing diag
    ) {
        JsonArray arr = parseEntryArray(ns, BIOME_FEATURE_REMOVALS_PATH, bytes, "removals", counts, 3, diag);
        if (arr == null) return out;
        int limit = Math.min(arr.size(), MAX_ENTRIES_PER_FILE);
        if (arr.size() > MAX_ENTRIES_PER_FILE && counts != null) {
            counts[3] += arr.size() - MAX_ENTRIES_PER_FILE;
        }
        for (int i = 0; i < limit; i++) {
            JsonElement el = arr.get(i);
            if (!el.isJsonObject()) {
                if (counts != null) counts[3]++;
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            if (!cfg.isEnabled(obj, ns)) {
                if (counts != null) counts[2]++;
                continue;
            }
            String id = optString(obj, "id");
            List<String> biomes = optStringList(obj, "biomes");
            List<String> steps = optStringList(obj, "steps");
            List<String> featureTypes = optStringList(obj, "feature_types");
            List<String> namespaces = optStringList(obj, "namespaces");
            List<String> placedFeatures = optStringList(obj, "placed_features");
            String excludeTag = optString(obj, "exclude_tag");
            if (featureTypes.isEmpty() && namespaces.isEmpty() && placedFeatures.isEmpty()) {
                // Fail closed: never allow an unconstrained rule to cancel every feature.
                if (counts != null) counts[3]++;
                warn(diag, "WG_REMOVAL_EMPTY_MATCHER",
                    "Skipping " + ns + ":" + BIOME_FEATURE_REMOVALS_PATH + "[" + i
                        + "]: requires feature_types, placed_features, or namespaces");
                continue;
            }
            List<String> dimBl = readDimensionsBlacklist(obj, ns, cfg);
            out.add(new FeatureRemovalSpec(
                id != null ? id : (ns + ":rule_" + i),
                biomes, steps, featureTypes, namespaces, placedFeatures, excludeTag, dimBl));
        }
        return out;
    }

    /** Parses a {@code pool_removals.json} payload (package-private for tests). */
    static List<PoolRemovalSpec> parsePoolRemovals(
        String ns,
        byte[] bytes,
        Mc264WorldgenConfig cfg,
        List<PoolRemovalSpec> out,
        int[] stats,
        HostDiagRing diag
    ) {
        JsonArray arr = parseEntryArray(ns, POOL_REMOVALS_PATH, bytes, "removals", stats, 1, diag);
        if (arr == null) return out;
        int limit = Math.min(arr.size(), MAX_ENTRIES_PER_FILE);
        if (arr.size() > MAX_ENTRIES_PER_FILE && stats != null) {
            stats[1] += arr.size() - MAX_ENTRIES_PER_FILE;
        }
        for (int i = 0; i < limit; i++) {
            JsonElement el = arr.get(i);
            if (!el.isJsonObject()) {
                if (stats != null) stats[1]++;
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            if (!cfg.isEnabled(obj, ns)) {
                if (stats != null) stats[0]++;
                continue;
            }
            String pool = optString(obj, "pool");
            String mf = optString(obj, "match_feature");
            String ml = optString(obj, "match_location");
            String mft = optString(obj, "match_feature_type");
            if (pool == null || pool.isEmpty()
                || ((mf == null || mf.isEmpty()) && (ml == null || ml.isEmpty()) && (mft == null || mft.isEmpty()))) {
                if (stats != null) stats[1]++;
                warn(diag, "WG_POOL_REMOVAL_INVALID",
                    "Skipping " + ns + ":" + POOL_REMOVALS_PATH + "[" + i
                        + "]: requires pool and at least one of match_feature, match_location, match_feature_type");
                continue;
            }
            boolean replaceWithEmpty = optBool(obj, "replace_with_empty", true);
            out.add(new PoolRemovalSpec(
                normalizePattern(pool),
                mf != null && !mf.isEmpty() ? normalizePattern(mf) : null,
                ml != null && !ml.isEmpty() ? normalizePattern(ml) : null,
                mft != null && !mft.isEmpty() ? normalizePattern(mft) : null,
                replaceWithEmpty));
        }
        return out;
    }

    /** Parses a {@code feature_block_swaps.json} payload (package-private for tests). */
    static List<FeatureSwapSpec> parseFeatureSwaps(
        String ns,
        byte[] bytes,
        Mc264WorldgenConfig cfg,
        List<FeatureSwapSpec> out,
        int[] counts,
        HostDiagRing diag
    ) {
        JsonArray arr = parseEntryArray(ns, FEATURE_BLOCK_SWAPS_PATH, bytes, "swaps", counts, 3, diag);
        if (arr == null) return out;
        int limit = Math.min(arr.size(), MAX_ENTRIES_PER_FILE);
        if (arr.size() > MAX_ENTRIES_PER_FILE && counts != null) {
            counts[3] += arr.size() - MAX_ENTRIES_PER_FILE;
        }
        for (int i = 0; i < limit; i++) {
            JsonElement el = arr.get(i);
            if (!el.isJsonObject()) {
                if (counts != null) counts[3]++;
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            if (!cfg.isEnabled(obj, ns)) {
                if (counts != null) counts[2]++;
                continue;
            }
            List<String> features = optStringList(obj, "features");
            JsonElement swapsEl = obj.get("swaps");
            if (features.isEmpty() || swapsEl == null || !swapsEl.isJsonObject()) {
                if (counts != null) counts[3]++;
                continue;
            }
            java.util.LinkedHashMap<String, String> swaps = new java.util.LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> e : swapsEl.getAsJsonObject().entrySet()) {
                if (e.getValue() != null && e.getValue().isJsonPrimitive()
                    && e.getValue().getAsJsonPrimitive().isString()) {
                    String from = e.getKey().trim();
                    String to = e.getValue().getAsString().trim();
                    if (!from.isEmpty() && !to.isEmpty()) {
                        swaps.put(from, to);
                    }
                }
            }
            if (swaps.isEmpty()) {
                if (counts != null) counts[3]++;
                continue;
            }
            out.add(new FeatureSwapSpec(features, Collections.unmodifiableMap(swaps),
                readDimensionsBlacklist(obj, ns, cfg)));
        }
        return out;
    }

    private static void compileFeatureRemovals(
        RegistryAccess registries,
        List<FeatureRemovalSpec> specs,
        IdentityHashMap<PlacedFeature, CompiledFeatureEntry> out,
        int[] counts,
        HostDiagRing diag
    ) {
        Registry<PlacedFeature> pfReg = registries.lookup(Registries.PLACED_FEATURE).orElse(null);
        Registry<Feature> featReg = registries.lookup(Registries.FEATURE).orElse(null);
        Registry<Biome> biomeReg = registries.lookup(Registries.BIOME).orElse(null);
        if (pfReg == null) return;

        // Pre-collect all PlacedFeature entries and their reachable Feature holders once.
        record PfInfo(
            Identifier id,
            PlacedFeature pf,
            boolean hasBiomeFilter,
            List<Holder<Feature>> features,
            Set<String> featureTypeIds,
            Set<String> featureNamespaces
        ) {}
        ArrayList<PfInfo> allPfs = new ArrayList<>();
        for (Map.Entry<ResourceKey<PlacedFeature>, PlacedFeature> e : pfReg.entrySet()) {
            PlacedFeature pf = e.getValue();
            if (pf == null) continue;
            Identifier id = e.getKey().identifier();
            boolean hasBf = false;
            List<PlacementModifier> mods = pf.placement();
            for (int i = 0; i < mods.size(); i++) {
                if (mods.get(i) instanceof BiomeFilter) {
                    hasBf = true;
                    break;
                }
            }
            ArrayList<Holder<Feature>> holders = new ArrayList<>();
            collectFeatureHolders(pf, holders);
            HashSet<String> typeIds = new HashSet<>();
            HashSet<String> fns = new HashSet<>();
            fns.add(id.getNamespace());
            for (int i = 0; i < holders.size(); i++) {
                Holder<Feature> h = holders.get(i);
                h.unwrapKey().ifPresent(rk -> fns.add(rk.identifier().getNamespace()));
                if (h.isBound()) {
                    Feature f = h.value();
                    Identifier tid = BuiltInRegistries.FEATURE_TYPE.getKey(f.codec());
                    if (tid != null) {
                        typeIds.add(tid.toString());
                    }
                }
            }
            allPfs.add(new PfInfo(id, pf, hasBf, holders, typeIds, fns));
        }

        IdentityHashMap<PlacedFeature, ArrayList<CompiledRemovalRule>> mut = new IdentityHashMap<>();
        IdentityHashMap<PlacedFeature, Boolean> bfMap = new IdentityHashMap<>();

        for (FeatureRemovalSpec spec : specs) {
            int stepMask = parseStepMask(spec.steps());
            if (stepMask == 0) {
                counts[3]++;
                warn(diag, "WG_REMOVAL_BAD_STEP",
                    "Skipping biome_feature_removals rule '" + spec.id() + "': no valid generation steps");
                continue;
            }
            Set<BiomeGenerationSettings> biomeSettings = null;
            if (!spec.biomes().isEmpty()) {
                biomeSettings = resolveBiomeSettings(biomeReg, spec.biomes());
                if (biomeSettings.isEmpty()) {
                    counts[0]++;
                    continue;
                }
            }
            Set<PlacedFeature> exclPf = Collections.emptySet();
            Set<Feature> exclFeat = Collections.emptySet();
            if (spec.excludeTag() != null && !spec.excludeTag().isEmpty()) {
                String rawTag = spec.excludeTag().startsWith("#")
                    ? spec.excludeTag().substring(1) : spec.excludeTag();
                Identifier tagId = Identifier.tryParse(rawTag);
                if (tagId != null) {
                    exclPf = resolveTagValues(pfReg, TagKey.create(Registries.PLACED_FEATURE, tagId));
                    if (featReg != null) {
                        exclFeat = resolveTagValues(featReg, TagKey.create(Registries.FEATURE, tagId));
                    }
                }
            }
            List<String> normTypes = normalizeAll(spec.featureTypes());
            List<String> normPlaced = normalizeAll(spec.placedFeatures());
            HashSet<String> nsFilter = new HashSet<>(spec.namespaces());
            CompiledRemovalRule compiled = new CompiledRemovalRule(
                stepMask, biomeSettings, DimFilter.of(spec.dimensionsBlacklist()));
            counts[0]++;

            for (int i = 0; i < allPfs.size(); i++) {
                PfInfo info = allPfs.get(i);
                if (!exclPf.isEmpty() && exclPf.contains(info.pf())) continue;
                if (!exclFeat.isEmpty() && anyFeatureIn(info.features(), exclFeat)) continue;
                if (!nsFilter.isEmpty() && !intersects(nsFilter, info.featureNamespaces())) continue;
                if (!normPlaced.isEmpty() && !anyGlobMatches(normPlaced, info.id().toString())) continue;
                if (!normTypes.isEmpty() && !anyGlobMatchesSet(normTypes, info.featureTypeIds())) continue;
                CompiledRemovalRule eff = compiled;
                if (stepMask != -1 && biomeReg != null) {
                    Set<BiomeGenerationSettings> stepBiomes = filterBiomesByStep(
                        biomeReg, biomeSettings, info.pf(), stepMask);
                    if (stepBiomes.isEmpty()) continue;
                    eff = new CompiledRemovalRule(stepMask, stepBiomes, compiled.dimBlacklist());
                }
                mut.computeIfAbsent(info.pf(), _ -> new ArrayList<>(2)).add(eff);
                bfMap.put(info.pf(), Boolean.valueOf(info.hasBiomeFilter()));
            }
        }

        for (Map.Entry<PlacedFeature, ArrayList<CompiledRemovalRule>> e : mut.entrySet()) {
            boolean hasBf = Boolean.TRUE.equals(bfMap.get(e.getKey()));
            out.put(e.getKey(), new CompiledFeatureEntry(hasBf, List.copyOf(e.getValue())));
        }
    }

    private static void compileFeatureSwaps(
        RegistryAccess registries,
        List<FeatureSwapSpec> specs,
        IdentityHashMap<SimpleBlockFeature, List<CompiledSwapRule>> out,
        int[] counts,
        HostDiagRing diag
    ) {
        Registry<Feature> featReg = registries.lookup(Registries.FEATURE).orElse(null);
        if (featReg == null) return;
        IdentityHashMap<SimpleBlockFeature, ArrayList<CompiledSwapRule>> mut = new IdentityHashMap<>();
        for (FeatureSwapSpec spec : specs) {
            IdentityHashMap<Block, BlockState> map = new IdentityHashMap<>();
            for (Map.Entry<String, String> e : spec.swaps().entrySet()) {
                Identifier fromId = Identifier.tryParse(e.getKey());
                Identifier toId = Identifier.tryParse(e.getValue());
                if (fromId == null || toId == null) continue;
                Optional<Block> from = BuiltInRegistries.BLOCK.getOptional(fromId);
                Optional<Block> to = BuiltInRegistries.BLOCK.getOptional(toId);
                if (from.isPresent() && to.isPresent()) {
                    map.put(from.get(), to.get().defaultBlockState());
                } else {
                    warn(diag, "WG_SWAP_UNKNOWN_BLOCK",
                        "Skipping feature_block_swaps pair " + e.getKey() + " -> " + e.getValue()
                            + ": block not registered");
                }
            }
            if (map.isEmpty()) {
                counts[3]++;
                continue;
            }
            List<String> patterns = normalizeAll(spec.features());
            CompiledSwapRule rule = new CompiledSwapRule(map, DimFilter.of(spec.dimensionsBlacklist()));
            counts[1]++;
            for (Map.Entry<ResourceKey<Feature>, Feature> fe : featReg.entrySet()) {
                String fid = fe.getKey().identifier().toString();
                if (!anyGlobMatches(patterns, fid)) continue;
                ArrayList<SimpleBlockFeature> sbfs = new ArrayList<>();
                collectSimpleBlockFeatures(fe.getValue(), sbfs);
                for (int i = 0; i < sbfs.size(); i++) {
                    mut.computeIfAbsent(sbfs.get(i), _ -> new ArrayList<>(2)).add(rule);
                }
            }
        }
        for (Map.Entry<SimpleBlockFeature, ArrayList<CompiledSwapRule>> e : mut.entrySet()) {
            out.put(e.getKey(), List.copyOf(e.getValue()));
        }
    }

    /** Installs an explicit swap map for direct unit tests (cleared by {@link #reset()}). */
    static void installSwapForTest(SimpleBlockFeature feature, Block from, BlockState to, List<String> dimBlacklist) {
        IdentityHashMap<Block, BlockState> m = new IdentityHashMap<>();
        m.put(from, to);
        IdentityHashMap<SimpleBlockFeature, List<CompiledSwapRule>> swaps = new IdentityHashMap<>();
        swaps.put(feature, List.of(new CompiledSwapRule(m, DimFilter.of(dimBlacklist))));
        activeSnapshot = new Snapshot(new IdentityHashMap<>(), swaps);
    }

    /** Installs an explicit feature-removal rule for direct unit tests (cleared by {@link #reset()}). */
    static void installRemovalForTest(
        PlacedFeature pf,
        boolean hasBiomeFilter,
        int stepMask,
        Set<BiomeGenerationSettings> biomeSettings,
        List<String> dimBlacklist
    ) {
        IdentityHashMap<PlacedFeature, CompiledFeatureEntry> rem = new IdentityHashMap<>();
        rem.put(pf, new CompiledFeatureEntry(
            hasBiomeFilter,
            List.of(new CompiledRemovalRule(stepMask, biomeSettings, DimFilter.of(dimBlacklist)))));
        activeSnapshot = new Snapshot(rem, new IdentityHashMap<>());
    }

    private static void collectFeatureHolders(PlacedFeature pf, List<Holder<Feature>> out) {
        Set<Feature> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Holder<Feature>> queue = new ArrayDeque<>();
        try {
            pf.getFeatures().forEach(queue::addLast);
        } catch (RuntimeException ignored) {
            Holder<Feature> root = pf.feature();
            if (root != null) queue.addLast(root);
        }
        while (!queue.isEmpty() && out.size() < MAX_SUBFEATURE_VISIT) {
            Holder<Feature> h = queue.pollFirst();
            if (h == null) continue;
            if (!h.isBound()) {
                out.add(h);
                continue;
            }
            Feature f = h.value();
            if (f == null || !seen.add(f)) continue;
            out.add(h);
            try {
                f.getSubFeatures().forEach(queue::addLast);
            } catch (RuntimeException ignored) {
                // Unbound sub-feature tag; ignore safely.
            }
        }
    }

    static void collectSimpleBlockFeatures(Feature root, List<SimpleBlockFeature> out) {
        if (root == null) return;
        Set<Feature> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayDeque<Feature> queue = new ArrayDeque<>();
        queue.addLast(root);
        while (!queue.isEmpty() && seen.size() < MAX_SUBFEATURE_VISIT) {
            Feature f = queue.pollFirst();
            if (f == null || !seen.add(f)) continue;
            if (f instanceof SimpleBlockFeature sbf) {
                out.add(sbf);
            }
            try {
                f.getSubFeatures().forEach(h -> {
                    if (h != null && h.isBound()) {
                        queue.addLast(h.value());
                    }
                });
            } catch (RuntimeException ignored) {
                // Unbound sub-feature holder; ignore safely.
            }
        }
    }

    private static <T> Set<T> resolveTagValues(Registry<T> reg, TagKey<T> key) {
        if (reg == null || key == null) return Collections.emptySet();
        try {
            Optional<HolderSet.Named<T>> opt = reg.get(key);
            if (opt.isEmpty() || !opt.get().isBound()) return Collections.emptySet();
            Set<T> set = Collections.newSetFromMap(new IdentityHashMap<>());
            for (Holder<T> h : opt.get()) {
                if (h != null && h.isBound()) {
                    set.add(h.value());
                }
            }
            return set;
        } catch (RuntimeException ignored) {
            return Collections.emptySet();
        }
    }

    private static Set<BiomeGenerationSettings> filterBiomesByStep(
        Registry<Biome> biomeReg,
        Set<BiomeGenerationSettings> candidates,
        PlacedFeature pf,
        int stepMask
    ) {
        Set<BiomeGenerationSettings> out = Collections.newSetFromMap(new IdentityHashMap<>());
        if (candidates != null) {
            for (BiomeGenerationSettings bgs : candidates) {
                if (containsFeatureInSteps(bgs, pf, stepMask)) {
                    out.add(bgs);
                }
            }
            return out;
        }
        for (Biome b : biomeReg) {
            BiomeGenerationSettings bgs = b.getGenerationSettings();
            if (containsFeatureInSteps(bgs, pf, stepMask)) {
                out.add(bgs);
            }
        }
        return out;
    }

    private static boolean containsFeatureInSteps(BiomeGenerationSettings bgs, PlacedFeature pf, int stepMask) {
        if (bgs == null) return false;
        List<HolderSet<PlacedFeature>> steps = bgs.features();
        int n = Math.min(steps.size(), 31);
        for (int s = 0; s < n; s++) {
            if ((stepMask & (1 << s)) == 0) continue;
            HolderSet<PlacedFeature> hs = steps.get(s);
            if (hs == null) continue;
            try {
                for (Holder<PlacedFeature> h : hs) {
                    if (h != null && h.isBound() && h.value() == pf) {
                        return true;
                    }
                }
            } catch (RuntimeException ignored) {
                // Unbound tag; ignore safely.
            }
        }
        return false;
    }

    private static Set<BiomeGenerationSettings> resolveBiomeSettings(Registry<Biome> biomeReg, List<String> selectors) {
        Set<BiomeGenerationSettings> out = Collections.newSetFromMap(new IdentityHashMap<>());
        if (biomeReg == null) return out;
        for (String raw : selectors) {
            if (raw == null || raw.isEmpty()) continue;
            if (raw.startsWith("#")) {
                Identifier tagId = Identifier.tryParse(raw.substring(1));
                if (tagId == null) continue;
                Set<Biome> tagged = resolveTagValues(biomeReg, TagKey.create(Registries.BIOME, tagId));
                for (Biome b : tagged) {
                    out.add(b.getGenerationSettings());
                }
            } else {
                String pat = normalizePattern(raw);
                if (pat.indexOf('*') >= 0) {
                    for (Map.Entry<ResourceKey<Biome>, Biome> e : biomeReg.entrySet()) {
                        if (globMatches(pat, e.getKey().identifier().toString())) {
                            out.add(e.getValue().getGenerationSettings());
                        }
                    }
                } else {
                    Identifier id = Identifier.tryParse(pat);
                    if (id != null) {
                        biomeReg.getOptional(id).ifPresent(b -> out.add(b.getGenerationSettings()));
                    }
                }
            }
        }
        return out;
    }

    private static List<StructureTemplatePool> resolvePools(Registry<StructureTemplatePool> poolReg, String pattern) {
        if (pattern.indexOf('*') < 0) {
            Identifier id = Identifier.tryParse(pattern);
            if (id == null) return List.of();
            return poolReg.getOptional(id).map(List::of).orElse(List.of());
        }
        ArrayList<StructureTemplatePool> out = new ArrayList<>();
        for (Map.Entry<ResourceKey<StructureTemplatePool>, StructureTemplatePool> e : poolReg.entrySet()) {
            if (globMatches(pattern, e.getKey().identifier().toString())) {
                out.add(e.getValue());
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static boolean matchesPoolElement(StructurePoolElement elem, PoolRemovalSpec spec, int depth) {
        if (elem == null || depth > 8) return false;
        if (elem instanceof FeaturePoolElement fpe && VH_FPE_FEATURE != null) {
            Holder<PlacedFeature> holder = (Holder<PlacedFeature>) VH_FPE_FEATURE.get(fpe);
            if (holder == null) return false;
            if (spec.matchFeature() != null) {
                Optional<ResourceKey<PlacedFeature>> key = holder.unwrapKey();
                if (key.isPresent() && globMatches(spec.matchFeature(), key.get().identifier().toString())) {
                    return true;
                }
                if (holder.isBound()) {
                    Optional<ResourceKey<Feature>> fk = holder.value().feature().unwrapKey();
                    if (fk.isPresent() && globMatches(spec.matchFeature(), fk.get().identifier().toString())) {
                        return true;
                    }
                }
            }
            if (spec.matchFeatureType() != null && holder.isBound()) {
                ArrayList<Holder<Feature>> feats = new ArrayList<>();
                collectFeatureHolders(holder.value(), feats);
                for (int i = 0; i < feats.size(); i++) {
                    Holder<Feature> fh = feats.get(i);
                    if (!fh.isBound()) continue;
                    Identifier tid = BuiltInRegistries.FEATURE_TYPE.getKey(fh.value().codec());
                    if (tid != null && globMatches(spec.matchFeatureType(), tid.toString())) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (elem instanceof SinglePoolElement spe && VH_SPE_TEMPLATE != null) {
            if (spec.matchLocation() == null) return false;
            Either<Identifier, ?> tmpl = (Either<Identifier, ?>) VH_SPE_TEMPLATE.get(spe);
            if (tmpl == null) return false;
            Optional<Identifier> left = tmpl.left();
            return left.isPresent() && globMatches(spec.matchLocation(), left.get().toString());
        }
        if (elem instanceof ListPoolElement lpe && VH_LPE_ELEMENTS != null) {
            List<StructurePoolElement> children = (List<StructurePoolElement>) VH_LPE_ELEMENTS.get(lpe);
            if (children == null) return false;
            for (int i = 0; i < children.size(); i++) {
                if (matchesPoolElement(children.get(i), spec, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Parses {@link GenerationStep.Decoration} names into a bitmask ({@code -1} = all, {@code 0} = none valid). */
    static int parseStepMask(List<String> steps) {
        if (steps == null || steps.isEmpty()) return -1;
        int mask = 0;
        GenerationStep.Decoration[] vals = GenerationStep.Decoration.values();
        for (String raw : steps) {
            if (raw == null) continue;
            String s = raw.trim().toLowerCase(Locale.ROOT);
            for (GenerationStep.Decoration d : vals) {
                if (d.getName().equals(s) || d.name().toLowerCase(Locale.ROOT).equals(s)) {
                    mask |= (1 << d.ordinal());
                    break;
                }
            }
        }
        return mask;
    }

    /** Linear-time, zero-regex wildcard matcher supporting {@code *} (matches 0+ chars). */
    static boolean globMatches(String pattern, String value) {
        if (pattern == null || value == null) return false;
        int pi = 0;
        int vi = 0;
        int star = -1;
        int match = 0;
        int pn = pattern.length();
        int vn = value.length();
        while (vi < vn) {
            if (pi < pn && pattern.charAt(pi) == value.charAt(vi)) {
                pi++;
                vi++;
            } else if (pi < pn && pattern.charAt(pi) == '*') {
                star = pi++;
                match = vi;
            } else if (star >= 0) {
                pi = star + 1;
                vi = ++match;
            } else {
                return false;
            }
        }
        while (pi < pn && pattern.charAt(pi) == '*') {
            pi++;
        }
        return pi == pn;
    }

    static String normalizePattern(String raw) {
        String s = raw.trim();
        if (s.equals("*") || s.indexOf(':') >= 0) return s;
        return "minecraft:" + s;
    }

    private static List<String> normalizeAll(List<String> raw) {
        if (raw.isEmpty()) return List.of();
        ArrayList<String> out = new ArrayList<>(raw.size());
        for (String s : raw) {
            out.add(normalizePattern(s));
        }
        return out;
    }

    private static boolean anyGlobMatches(List<String> patterns, String value) {
        for (int i = 0; i < patterns.size(); i++) {
            if (globMatches(patterns.get(i), value)) return true;
        }
        return false;
    }

    private static boolean anyGlobMatchesSet(List<String> patterns, Set<String> values) {
        for (String v : values) {
            if (anyGlobMatches(patterns, v)) return true;
        }
        return false;
    }

    private static boolean intersects(Set<String> a, Set<String> b) {
        for (String s : b) {
            if (a.contains(s)) return true;
        }
        return false;
    }

    private static boolean anyFeatureIn(List<Holder<Feature>> holders, Set<Feature> set) {
        for (int i = 0; i < holders.size(); i++) {
            Holder<Feature> h = holders.get(i);
            if (h.isBound() && set.contains(h.value())) return true;
        }
        return false;
    }

    private static List<String> readDimensionsBlacklist(JsonObject obj, String ns, Mc264WorldgenConfig cfg) {
        List<String> base = optStringList(obj, "dimensions_blacklist");
        String cfgKey = optString(obj, "dimensions_blacklist_config_key");
        String rawCfg = (cfgKey != null && !cfgKey.isEmpty()) ? cfg.getRaw(cfgKey, ns) : null;
        if (rawCfg == null || rawCfg.isBlank()) {
            return base;
        }
        ArrayList<String> out = new ArrayList<>(base);
        String cleaned = rawCfg.trim();
        if (cleaned.startsWith("[") && cleaned.endsWith("]") && cleaned.length() >= 2) {
            cleaned = cleaned.substring(1, cleaned.length() - 1);
        }
        int start = 0;
        int n = cleaned.length();
        while (start < n) {
            int end = start;
            while (end < n) {
                char c = cleaned.charAt(end);
                if (c == ',' || c == ';' || Character.isWhitespace(c)) break;
                end++;
            }
            if (end > start) {
                String tok = cleaned.substring(start, end).trim();
                if (tok.length() >= 2 && ((tok.startsWith("\"") && tok.endsWith("\""))
                    || (tok.startsWith("'") && tok.endsWith("'")))) {
                    tok = tok.substring(1, tok.length() - 1).trim();
                }
                if (!tok.isEmpty()) {
                    out.add(tok);
                }
            }
            start = end + 1;
        }
        return List.copyOf(out);
    }

    private static JsonArray parseEntryArray(
        String ns,
        String path,
        byte[] bytes,
        String altKey,
        int[] counts,
        int skipIdx,
        HostDiagRing diag
    ) {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_FILE_BYTES) {
            if (counts != null) counts[skipIdx]++;
            return null;
        }
        try {
            JsonElement root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (root.isJsonArray()) return root.getAsJsonArray();
            if (root.isJsonObject()) {
                JsonObject obj = root.getAsJsonObject();
                JsonElement entries = obj.get("entries");
                if (entries != null && entries.isJsonArray()) return entries.getAsJsonArray();
                if (altKey != null) {
                    JsonElement alt = obj.get(altKey);
                    if (alt != null && alt.isJsonArray()) return alt.getAsJsonArray();
                }
            }
        } catch (JsonSyntaxException | IllegalStateException e) {
            warn(diag, "WG_REMOVAL_PARSE_ERROR",
                "Failed to parse " + ns + ":" + path + ": " + e.getMessage());
        }
        if (counts != null) counts[skipIdx]++;
        return null;
    }

    private static String optString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive()) return null;
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (!p.isString()) return null;
        String s = p.getAsString().trim();
        return s.isEmpty() ? null : s;
    }

    private static boolean optBool(JsonObject obj, String key, boolean def) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive()) return def;
        JsonPrimitive p = el.getAsJsonPrimitive();
        return p.isBoolean() ? p.getAsBoolean() : def;
    }

    private static List<String> optStringList(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null) return List.of();
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String s = el.getAsString().trim();
            return s.isEmpty() ? List.of() : List.of(s);
        }
        if (!el.isJsonArray()) return List.of();
        JsonArray arr = el.getAsJsonArray();
        if (arr.isEmpty()) return List.of();
        ArrayList<String> out = new ArrayList<>(arr.size());
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (item != null && item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                String s = item.getAsString().trim();
                if (!s.isEmpty()) out.add(s);
            }
        }
        return out.isEmpty() ? List.of() : List.copyOf(out);
    }

    private static void warn(HostDiagRing diag, String code, String msg) {
        if (diag != null) {
            diag.warn(code, msg);
        }
    }
}