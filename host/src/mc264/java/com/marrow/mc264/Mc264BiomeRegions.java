package com.marrow.mc264;

import com.google.common.base.Supplier;
import com.google.common.collect.ImmutableSet;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import com.mojang.datafixers.util.Either;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.QuartPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;

/**
 * Composable, multi-mod-safe, deterministic biome-region and 6D climate parameter injection for
 * {@link MultiNoiseBiomeSource} driven by {@code data/<ns>/marrow_worldgen/biome_regions.json}.
 *
 * <p>Multiple independent biome mods compose cleanly into the same Overworld, Nether, or custom
 * dimension without overwriting {@code data/minecraft/dimension/*.json}:
 * <ul>
 *   <li>{@code add_parameters}: appends 6D {@link Climate.ParameterPoint} entries (with optional
 *       {@code config_key} gating) to the target dimension's {@link Climate.ParameterList}.</li>
 *   <li>{@code regions} + {@code replacements}: groups weighted biome replacements into a shared
 *       per-target-biome pool (alongside configurable {@code vanilla_weight}, default {@code 100})
 *       selected by a deterministic, world-seed-salted, domain-warped 2D/3D jittered Voronoi cell
 *       hash. Supports optional {@code climate} (6D ranges), {@code depth}, {@code y_range},
 *       {@code cell_range}, biome tag targets ({@code #ns:tag}), wildcard {@code "*"}, and
 *       {@code .bcfg} {@code config_key} / {@code config_weight_key} /
 *       {@code config_multiplier_key} gating.</li>
 *   <li>Standalone {@code cell_range} replacements (without {@code region}): deterministic
 *       cellular mask overlays (for example rare deep-cave biomes at {@code cell_range: [0.9, 1.0]}
 *       and {@code y_range: [-64, -1]}).</li>
 * </ul>
 *
 * <p>Zero {@code setAccessible}, zero {@code final}-field mutation, and zero heap allocations per
 * quart biome sample in {@link #resolve}.
 */
public final class Mc264BiomeRegions {
    /** Canonical server-data path (relative to {@code data/<ns>/}) for biome region definitions. */
    public static final String BIOME_REGIONS_PATH = "marrow_worldgen/biome_regions.json";
    /** Default vanilla weight in each per-target-biome replacement pool. */
    public static final int DEFAULT_VANILLA_WEIGHT = 100;
    /** Default region weight when omitted. */
    public static final int DEFAULT_REGION_WEIGHT = 100;
    /** Default replacement weight inside a region when omitted. */
    public static final int DEFAULT_REPLACEMENT_WEIGHT = 10;
    /** Maximum weight for a region, replacement, or vanilla slot. */
    public static final int MAX_WEIGHT = 1_000_000;
    /** Default horizontal Voronoi cell size in blocks. */
    public static final int DEFAULT_CELL_SIZE = 512;
    /** Minimum Voronoi cell size in blocks. */
    public static final int MIN_CELL_SIZE = 16;
    /** Maximum Voronoi cell size in blocks. */
    public static final int MAX_CELL_SIZE = 16_384;
    /** Default Voronoi site jitter in {@code [0.0, 1.0]}. */
    public static final double DEFAULT_JITTER = 0.75;
    /** Default domain-warp amplitude as a fraction of {@code cell_size}. */
    public static final double DEFAULT_WARP = 0.35;
    /** Maximum entries per array inside one {@code biome_regions.json}. */
    public static final int MAX_ENTRIES_PER_FILE = 4096;

    private static final int MAX_JSON_DEPTH = 32;
    private static final long WARP_X_SALT = 0x517CC1B727220A95L;
    private static final long WARP_Z_SALT = 0x94D049BB133111EBL;
    private static final long SUB_ROLL_SALT = 0x9E3779B97F4A7C15L;
    private static final double INV_U53 = 0x1.0p-53;
    private static final Identifier DIM_OVERWORLD = Identifier.withDefaultNamespace("overworld");
    private static final Identifier DIM_THE_NETHER = Identifier.withDefaultNamespace("the_nether");
    private static final Identifier DIM_NETHER_ALIAS = Identifier.withDefaultNamespace("nether");

    private static final VarHandle VH_MNBS_PARAMETERS;
    private static final Throwable HANDLE_INIT_ERROR;

    static {
        VarHandle vh = null;
        Throwable err = null;
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(
                MultiNoiseBiomeSource.class, MethodHandles.lookup());
            vh = lookup.findVarHandle(MultiNoiseBiomeSource.class, "parameters", Either.class);
        } catch (ReflectiveOperationException | RuntimeException e) {
            err = e;
        }
        VH_MNBS_PARAMETERS = vh;
        HANDLE_INIT_ERROR = err;
    }

    /** Summary of biome-region injections applied for one {@link RegistryAccess}. */
    public record ApplyResult(
        int parametersAdded,
        int regionsActive,
        int replacementsActive,
        int overlaysActive,
        int dimensionsModified,
        int disabled,
        int skipped
    ) {}

    /** Optional quantized 6D climate range filter (inclusive on all 6 axes). */
    record ClimateFilter(
        long minT, long maxT,
        long minH, long maxH,
        long minC, long maxC,
        long minE, long maxE,
        long minD, long maxD,
        long minW, long maxW
    ) {
        static final ClimateFilter ANY = new ClimateFilter(
            Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MIN_VALUE, Long.MAX_VALUE
        );

        boolean isUnbounded() {
            return minT == Long.MIN_VALUE && maxT == Long.MAX_VALUE
                && minH == Long.MIN_VALUE && maxH == Long.MAX_VALUE
                && minC == Long.MIN_VALUE && maxC == Long.MAX_VALUE
                && minE == Long.MIN_VALUE && maxE == Long.MAX_VALUE
                && minD == Long.MIN_VALUE && maxD == Long.MAX_VALUE
                && minW == Long.MIN_VALUE && maxW == Long.MAX_VALUE;
        }

        boolean matches(Climate.TargetPoint tp) {
            if (tp == null) {
                return isUnbounded();
            }
            long t = tp.temperature();
            if (t < minT || t > maxT) return false;
            long h = tp.humidity();
            if (h < minH || h > maxH) return false;
            long c = tp.continentalness();
            if (c < minC || c > maxC) return false;
            long e = tp.erosion();
            if (e < minE || e > maxE) return false;
            long d = tp.depth();
            if (d < minD || d > maxD) return false;
            long w = tp.weirdness();
            return w >= minW && w <= maxW;
        }
    }

    private record CellSpec(double cellSize, double cellHeight, double jitter, double warp, long salt) {}

    private record Replacement(
        Holder<Biome> biome,
        int weight,
        ClimateFilter climate,
        int minY,
        int maxY,
        boolean hasCellRange,
        double cellMin,
        double cellMax,
        CellSpec cellSpec
    ) {
        boolean isFiltered() {
            return climate != null || minY != Integer.MIN_VALUE || maxY != Integer.MAX_VALUE || hasCellRange;
        }

        boolean matches(long seed, int bx, int by, int bz, Climate.TargetPoint tp) {
            if (by < minY || by > maxY) {
                return false;
            }
            if (climate != null && !climate.matches(tp)) {
                return false;
            }
            if (hasCellRange) {
                double v = sampleCellular(seed, cellSpec.salt, bx, by, bz,
                    cellSpec.cellSize, cellSpec.cellHeight, cellSpec.jitter, cellSpec.warp);
                if (v < cellMin || v > cellMax) {
                    return false;
                }
            }
            return true;
        }
    }

    private record Overlay(
        int priority,
        String namespace,
        int entryIndex,
        Set<Biome> targets, // null means wildcard (any biome)
        Replacement replacement
    ) {
        boolean matchesTarget(Biome base) {
            return targets == null || targets.contains(base);
        }
    }

    private record RegionBucket(
        String id,
        long idSalt,
        int weight,
        Replacement[] replacements,
        long unfilteredWeightSum,
        boolean anyFiltered
    ) {
        boolean hasMatch(long seed, int bx, int by, int bz, Climate.TargetPoint tp) {
            if (!anyFiltered) {
                return replacements.length > 0;
            }
            for (Replacement r : replacements) {
                if (r.matches(seed, bx, by, bz, tp)) {
                    return true;
                }
            }
            return false;
        }

        Holder<Biome> pick(long seed, long cellHash, int bx, int by, int bz, Climate.TargetPoint tp) {
            if (replacements.length == 1) {
                return replacements[0].biome;
            }
            long total;
            if (!anyFiltered) {
                total = unfilteredWeightSum;
            } else {
                total = 0L;
                for (Replacement r : replacements) {
                    if (r.matches(seed, bx, by, bz, tp)) {
                        total += r.weight;
                    }
                }
            }
            if (total <= 0L) {
                return null;
            }
            long subHash = mix64(cellHash ^ SUB_ROLL_SALT ^ idSalt);
            long roll = Long.remainderUnsigned(subHash, total);
            long acc = 0L;
            Replacement last = null;
            for (Replacement r : replacements) {
                if (anyFiltered && !r.matches(seed, bx, by, bz, tp)) {
                    continue;
                }
                last = r;
                acc += r.weight;
                if (roll < acc) {
                    return r.biome;
                }
            }
            return last != null ? last.biome : null;
        }
    }

    private record TargetPool(
        int vanillaWeight,
        CellSpec cellSpec,
        RegionBucket[] regions,
        long unfilteredRegionWeight,
        boolean anyFiltered
    ) {}

    private record SourcePlan(
        long seed,
        Climate.ParameterList<Holder<Biome>> mergedParameters, // null when no add_parameters
        Set<Holder<Biome>> possibleBiomes,
        Overlay[] overlays,
        IdentityHashMap<Biome, TargetPool> poolsByTarget,
        TargetPool wildcardPool,
        boolean needsClimate
    ) {
        boolean hasReplacements() {
            return overlays.length > 0 || !poolsByTarget.isEmpty() || wildcardPool != null;
        }
    }

    private record ParsedRegion(
        String id,
        Identifier dimension,
        int weight,
        CellSpec cellSpec,
        Integer explicitVanillaWeight,
        List<String> defaultTargets,
        boolean enabled
    ) {}

    private static final class DimBuilder {
        Integer explicitVanillaWeight;
        Integer explicitCellSize;
        final List<Pair<Climate.ParameterPoint, Holder<Biome>>> addedParams = new ArrayList<>();
        final LinkedHashMap<String, ParsedRegion> regions = new LinkedHashMap<>();
        final IdentityHashMap<Biome, LinkedHashMap<String, List<Replacement>>> targetReps = new IdentityHashMap<>();
        final LinkedHashMap<String, List<Replacement>> wildcardReps = new LinkedHashMap<>();
        final List<Overlay> overlays = new ArrayList<>();
        final LinkedHashSet<Holder<Biome>> injectedBiomes = new LinkedHashSet<>();
        boolean needsClimate;

        boolean isEmpty() {
            return addedParams.isEmpty() && targetReps.isEmpty() && wildcardReps.isEmpty() && overlays.isEmpty();
        }
    }

    /**
     * Monotonic epoch bumped whenever injected biomes (or biome feature modifiers) change so
     * {@code ChunkGenerator.featuresPerStep} recomputes cleanly after {@code WorldOpenFlows}'s
     * pre-{@code loadLevel()} {@code ChunkGenerator.validate()} call.
     */
    private static final AtomicLong FEATURE_EPOCH = new AtomicLong(1L);
    private static volatile IdentityHashMap<BiomeSource, SourcePlan> activePlans;
    private static volatile WeakReference<RegistryAccess> lastAppliedAccess = new WeakReference<>(null);

    private Mc264BiomeRegions() {}

    /** Bumps the epoch used by {@link #wrapFeaturesPerStep(Supplier)} to invalidate cached step lists. */
    public static void bumpFeatureEpoch() {
        FEATURE_EPOCH.incrementAndGet();
    }

    /** Returns the current {@code ChunkGenerator.featuresPerStep} invalidation epoch. */
    public static long featureEpoch() {
        return FEATURE_EPOCH.get();
    }

    /**
     * {@code REDIRECT_INVOKE} replacing {@code Suppliers.memoize} in {@code ChunkGenerator.<init>}.
     * Keeps single-computation caching during chunk generation while invalidating whenever
     * {@link #bumpFeatureEpoch()} runs (for example after {@code WorldOpenFlows} validated vanilla
     * biomes before {@code MinecraftServer.loadLevel()}).
     */
    public static <T> Supplier<T> wrapFeaturesPerStep(Supplier<T> delegate) {
        return new EpochMemoizingSupplier<>(delegate);
    }

    private static final class EpochMemoizingSupplier<T> implements Supplier<T> {
        private final Supplier<T> delegate;
        private volatile long cachedEpoch = Long.MIN_VALUE;
        private T cachedValue;

        EpochMemoizingSupplier(Supplier<T> delegate) {
            this.delegate = delegate;
        }

        @Override
        public T get() {
            long epoch = FEATURE_EPOCH.get();
            if (cachedEpoch == epoch) {
                return cachedValue;
            }
            synchronized (this) {
                epoch = FEATURE_EPOCH.get();
                if (cachedEpoch != epoch) {
                    cachedValue = delegate.get();
                    cachedEpoch = epoch;
                }
                return cachedValue;
            }
        }
    }

    /** Clears active biome-region snapshots on server stop. */
    public static void reset() {
        activePlans = null;
        lastAppliedAccess = new WeakReference<>(null);
        bumpFeatureEpoch();
    }

    /**
     * Applies all mounted {@code biome_regions.json} files to every {@link MultiNoiseBiomeSource}
     * in {@code registries}'s {@link Registries#LEVEL_STEM} registry. Idempotent per
     * {@link RegistryAccess} instance.
     */
    public static ApplyResult apply(
        RegistryAccess registries,
        long worldSeed,
        VirtualPackV2 vpack,
        Mc264WorldgenConfig config,
        HostDiagRing diag
    ) {
        if (registries == null || vpack == null) {
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0);
        }
        if (lastAppliedAccess.get() == registries) {
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0);
        }
        LinkedHashMap<Identifier, MultiNoiseBiomeSource> sources = new LinkedHashMap<>();
        Optional<Registry<LevelStem>> stemRegOpt = registries.lookup(Registries.LEVEL_STEM);
        if (stemRegOpt.isPresent()) {
            Registry<LevelStem> stemReg = stemRegOpt.get();
            for (Map.Entry<ResourceKey<LevelStem>, LevelStem> e : stemReg.entrySet()) {
                BiomeSource bs = e.getValue().generator().getBiomeSource();
                if (bs instanceof MultiNoiseBiomeSource mnbs) {
                    sources.put(e.getKey().identifier(), mnbs);
                }
            }
        }
        return apply(registries, sources, worldSeed, vpack, config, diag);
    }

    /**
     * Applies all mounted {@code biome_regions.json} files to an explicit dimension-to-source map
     * (used by {@link #apply(RegistryAccess, long, VirtualPackV2, Mc264WorldgenConfig, HostDiagRing)}
     * and direct-typed unit tests).
     */
    public static ApplyResult apply(
        RegistryAccess registries,
        Map<Identifier, MultiNoiseBiomeSource> sourcesByDim,
        long worldSeed,
        VirtualPackV2 vpack,
        Mc264WorldgenConfig config,
        HostDiagRing diag
    ) {
        if (registries == null || vpack == null) {
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0);
        }
        if (lastAppliedAccess.get() == registries) {
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0);
        }
        // Clear any prior snapshot before reading base possibleBiomes() / parameters.
        activePlans = null;
        Mc264WorldgenConfig cfg = config != null ? config : Mc264WorldgenConfig.EMPTY;

        Set<String> nsSet = vpack.getNamespaces(true);
        if (nsSet.isEmpty() || sourcesByDim == null || sourcesByDim.isEmpty()) {
            lastAppliedAccess = new WeakReference<>(registries);
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0);
        }
        String[] namespaces = nsSet.toArray(new String[0]);
        Arrays.sort(namespaces);

        Registry<Biome> biomeReg = registries.lookup(Registries.BIOME).orElse(null);
        if (biomeReg == null) {
            lastAppliedAccess = new WeakReference<>(registries);
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0);
        }

        // First pass: parse files, collect top-level settings and regions across all mods so
        // replacements can also reference a region declared in another namespace or later in file.
        List<Pair<String, JsonObject>> files = new ArrayList<>();
        int[] counts = new int[6]; // [0]=params, [1]=regions, [2]=reps, [3]=overlays, [4]=disabled, [5]=skipped
        for (String ns : namespaces) {
            byte[] bytes = vpack.getResource(true, ns, BIOME_REGIONS_PATH);
            if (bytes == null) {
                continue;
            }
            String src = "data/" + ns + "/" + BIOME_REGIONS_PATH;
            JsonElement rootEl;
            try {
                rootEl = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            } catch (JsonParseException e) {
                warn(diag, "WG_BIOME_JSON", src + ": malformed JSON: " + e.getMessage());
                counts[5]++;
                continue;
            }
            if (!rootEl.isJsonObject() || exceedsDepth(rootEl, 0)) {
                warn(diag, "WG_BIOME_JSON", src + ": expected root JSON object within depth " + MAX_JSON_DEPTH);
                counts[5]++;
                continue;
            }
            files.add(Pair.of(ns, rootEl.getAsJsonObject()));
        }
        if (files.isEmpty()) {
            lastAppliedAccess = new WeakReference<>(registries);
            return new ApplyResult(0, 0, 0, 0, 0, 0, counts[5]);
        }

        HashMap<Identifier, DimBuilder> dims = new HashMap<>();
        HashMap<String, ParsedRegion> allRegions = new HashMap<>();

        for (Pair<String, JsonObject> f : files) {
            String ns = f.getFirst();
            JsonObject root = f.getSecond();
            String src = "data/" + ns + "/" + BIOME_REGIONS_PATH;
            Integer fileVanillaWeight = parseOptionalVanillaWeight(root, ns, cfg);
            Integer fileCellSize = optIntRange(root, "cell_size", MIN_CELL_SIZE, MAX_CELL_SIZE);
            Identifier fileDim = resolveDimId(
                Mc264WorldgenConfig.optStringField(root, "dimension"), DIM_OVERWORLD, sourcesByDim);
            if (fileVanillaWeight != null && fileDim != null) {
                DimBuilder db = dims.computeIfAbsent(fileDim, _ -> new DimBuilder());
                db.explicitVanillaWeight = minNullable(db.explicitVanillaWeight, fileVanillaWeight);
            }
            if (fileCellSize != null && fileDim != null) {
                DimBuilder db = dims.computeIfAbsent(fileDim, _ -> new DimBuilder());
                db.explicitCellSize = minNullable(db.explicitCellSize, fileCellSize);
            }
            parseRegions(ns, src, root, fileDim != null ? fileDim : DIM_OVERWORLD,
                fileCellSize != null ? fileCellSize.intValue() : DEFAULT_CELL_SIZE,
                sourcesByDim, cfg, dims, allRegions, counts, diag);
        }

        for (Pair<String, JsonObject> f : files) {
            String ns = f.getFirst();
            JsonObject root = f.getSecond();
            String src = "data/" + ns + "/" + BIOME_REGIONS_PATH;
            Integer fileCellSize = optIntRange(root, "cell_size", MIN_CELL_SIZE, MAX_CELL_SIZE);
            Identifier fileDim = resolveDimId(
                Mc264WorldgenConfig.optStringField(root, "dimension"), DIM_OVERWORLD, sourcesByDim);
            Identifier defDim = fileDim != null ? fileDim : DIM_OVERWORLD;
            parseAddParameters(ns, src, root, defDim, sourcesByDim, biomeReg, cfg, dims, counts, diag);
            parseReplacements(ns, src, root, defDim,
                fileCellSize != null ? fileCellSize.intValue() : DEFAULT_CELL_SIZE,
                sourcesByDim, biomeReg, cfg, dims, allRegions, counts, diag);
        }

        IdentityHashMap<BiomeSource, SourcePlan> plans = new IdentityHashMap<>();
        List<Identifier> dimIds = new ArrayList<>(dims.keySet());
        dimIds.sort(Comparator.comparing(Identifier::toString));
        for (Identifier dimId : dimIds) {
            DimBuilder db = dims.get(dimId);
            if (db == null || db.isEmpty()) {
                continue;
            }
            MultiNoiseBiomeSource mnbs = sourcesByDim.get(dimId);
            if (mnbs == null) {
                continue;
            }
            SourcePlan plan = buildSourcePlan(dimId, mnbs, db, worldSeed, diag);
            if (plan != null) {
                plans.put(mnbs, plan);
            }
        }

        activePlans = plans.isEmpty() ? null : plans;
        lastAppliedAccess = new WeakReference<>(registries);
        if (!plans.isEmpty()) {
            bumpFeatureEpoch();
        }

        ApplyResult res = new ApplyResult(
            counts[0], counts[1], counts[2], counts[3], plans.size(), counts[4], counts[5]);
        if (diag != null && !plans.isEmpty()) {
            diag.info("WG_BIOME_REGIONS_APPLIED",
                "Applied biome_regions: dims=" + res.dimensionsModified()
                    + " add_parameters=" + res.parametersAdded()
                    + " regions=" + res.regionsActive()
                    + " replacements=" + res.replacementsActive()
                    + " overlays=" + res.overlaysActive()
                    + " disabled=" + res.disabled()
                    + " skipped=" + res.skipped());
        }
        return res;
    }

    /** {@code TAIL_FILTER_RETURN} hook for {@code MultiNoiseBiomeSource.parameters()}. */
    public static Climate.ParameterList<Holder<Biome>> filterParameters(
        Climate.ParameterList<Holder<Biome>> original,
        MultiNoiseBiomeSource self
    ) {
        IdentityHashMap<BiomeSource, SourcePlan> plans = activePlans;
        if (plans == null || self == null) {
            return original;
        }
        SourcePlan plan = plans.get(self);
        return (plan != null && plan.mergedParameters != null) ? plan.mergedParameters : original;
    }

    /** {@code TAIL_FILTER_RETURN} hook for {@link BiomeSource#possibleBiomes()}. */
    public static Set<Holder<Biome>> filterPossibleBiomes(Set<Holder<Biome>> original, BiomeSource self) {
        IdentityHashMap<BiomeSource, SourcePlan> plans = activePlans;
        if (plans == null || self == null) {
            return original;
        }
        SourcePlan plan = plans.get(self);
        return plan != null ? plan.possibleBiomes : original;
    }

    /** {@code TAIL_FILTER_RETURN} hook for {@link MultiNoiseBiomeSource#createResolver(Climate.Sampler)}. */
    public static NoiseBiomeResolver wrapResolver(
        NoiseBiomeResolver original,
        MultiNoiseBiomeSource self,
        Climate.Sampler sampler
    ) {
        IdentityHashMap<BiomeSource, SourcePlan> plans = activePlans;
        if (plans == null || self == null || original == null) {
            return original;
        }
        SourcePlan plan = plans.get(self);
        if (plan == null || !plan.hasReplacements()) {
            return original;
        }
        if (!plan.needsClimate || sampler == null) {
            return (qx, qy, qz) -> resolve(plan, original.getNoiseBiome(qx, qy, qz), qx, qy, qz, null);
        }
        return (qx, qy, qz) -> {
            Climate.TargetPoint tp = sampler.sample(qx, qy, qz);
            return resolve(plan, self.getNoiseBiome(tp), qx, qy, qz, tp);
        };
    }

    /**
     * {@code HEAD_OVERRIDE_REF} hook for
     * {@link MultiNoiseBiomeSource#createResolverForChunk(Climate.Sampler, int, int, int, int, int, int)}.
     * Samples the 6 climate channels into unpooled buffers once (never retaining {@code sampler}'s
     * scoped buffer arena) and applies {@link #resolve} identically to {@link #wrapResolver}.
     */
    public static NoiseBiomeResolver overrideResolverForChunk(
        MultiNoiseBiomeSource self,
        Climate.Sampler sampler,
        int minX,
        int minY,
        int minZ,
        int sizeX,
        int sizeY,
        int sizeZ
    ) {
        IdentityHashMap<BiomeSource, SourcePlan> plans = activePlans;
        if (plans == null || self == null || sampler == null) {
            return null;
        }
        SourcePlan plan = plans.get(self);
        if (plan == null || !plan.hasReplacements()) {
            return null;
        }
        DensityVolume vol = new DensityVolume(
            sizeX, sizeY, sizeZ,
            QuartPos.toBlock(minX), QuartPos.toBlock(minY), QuartPos.toBlock(minZ),
            4, 4, 4);
        int n = vol.size();
        DensityBuffer tBuf = DensityBuffer.createUnpooled(n);
        DensityBuffer hBuf = DensityBuffer.createUnpooled(n);
        DensityBuffer cBuf = DensityBuffer.createUnpooled(n);
        DensityBuffer eBuf = DensityBuffer.createUnpooled(n);
        DensityBuffer dBuf = DensityBuffer.createUnpooled(n);
        DensityBuffer wBuf = DensityBuffer.createUnpooled(n);
        sampler.temperature().sampleVolume(tBuf, vol);
        sampler.humidity().sampleVolume(hBuf, vol);
        sampler.continentalness().sampleVolume(cBuf, vol);
        sampler.erosion().sampleVolume(eBuf, vol);
        sampler.depth().sampleVolume(dBuf, vol);
        sampler.weirdness().sampleVolume(wBuf, vol);
        return (qx, qy, qz) -> {
            int idx = vol.indexUnchecked(qx - minX, qy - minY, qz - minZ);
            Climate.TargetPoint tp = Climate.target(
                tBuf.get(idx), hBuf.get(idx), cBuf.get(idx),
                eBuf.get(idx), dBuf.get(idx), wBuf.get(idx));
            return resolve(plan, self.getNoiseBiome(tp), qx, qy, qz, tp);
        };
    }

    /** Resolves a single quart coordinate against {@code self}'s active plan (for direct unit tests). */
    static Holder<Biome> resolveForTest(
        MultiNoiseBiomeSource self,
        Holder<Biome> base,
        int qx,
        int qy,
        int qz,
        Climate.TargetPoint tp
    ) {
        IdentityHashMap<BiomeSource, SourcePlan> plans = activePlans;
        if (plans == null || self == null) {
            return base;
        }
        SourcePlan plan = plans.get(self);
        return plan != null ? resolve(plan, base, qx, qy, qz, tp) : base;
    }

    private static Holder<Biome> resolve(
        SourcePlan plan,
        Holder<Biome> base,
        int qx,
        int qy,
        int qz,
        Climate.TargetPoint tp
    ) {
        if (base == null || !base.isBound()) {
            return base;
        }
        Biome baseVal = base.value();
        int bx = QuartPos.toBlock(qx);
        int by = QuartPos.toBlock(qy);
        int bz = QuartPos.toBlock(qz);

        Overlay[] overlays = plan.overlays;
        for (int i = 0; i < overlays.length; i++) {
            Overlay ov = overlays[i];
            if (ov.matchesTarget(baseVal) && ov.replacement.matches(plan.seed, bx, by, bz, tp)) {
                return ov.replacement.biome;
            }
        }

        TargetPool pool = plan.poolsByTarget.get(baseVal);
        if (pool == null) {
            pool = plan.wildcardPool;
        }
        if (pool == null) {
            return base;
        }

        long total;
        if (!pool.anyFiltered) {
            total = (long) pool.vanillaWeight + pool.unfilteredRegionWeight;
        } else {
            total = pool.vanillaWeight;
            for (RegionBucket rb : pool.regions) {
                if (rb.hasMatch(plan.seed, bx, by, bz, tp)) {
                    total += rb.weight;
                }
            }
        }
        if (total <= 0L) {
            return base;
        }
        CellSpec cs = pool.cellSpec;
        long cellHash = sampleCellHash(plan.seed, cs.salt, bx, by, bz, cs.cellSize, cs.cellHeight, cs.jitter, cs.warp);
        long roll = Long.remainderUnsigned(cellHash, total);
        if (roll < pool.vanillaWeight) {
            return base;
        }
        long acc = pool.vanillaWeight;
        for (RegionBucket rb : pool.regions) {
            if (pool.anyFiltered && !rb.hasMatch(plan.seed, bx, by, bz, tp)) {
                continue;
            }
            acc += rb.weight;
            if (roll < acc) {
                Holder<Biome> picked = rb.pick(plan.seed, cellHash, bx, by, bz, tp);
                return picked != null ? picked : base;
            }
        }
        return base;
    }

    /**
     * Deterministic, zero-allocation 2D/3D domain-warped jittered Voronoi cell value in
     * {@code [0.0, 1.0)}. Shared with worldgen aquifer/cellular helpers so biome masks and
     * density exclusions match bit-for-bit.
     */
    public static double sampleCellular(
        long worldSeed,
        long salt,
        double x,
        double y,
        double z,
        double cellSize,
        double cellHeight,
        double jitter,
        double warp
    ) {
        long h = sampleCellHash(worldSeed, salt, x, y, z, cellSize, cellHeight, jitter, warp);
        return (h >>> 11) * INV_U53;
    }

    /**
     * Deterministic, zero-allocation 2D/3D domain-warped jittered Voronoi nearest-cell 64-bit hash.
     * When {@code cellHeight <= 0}, evaluates a 2D {@code 3x3} grid in {@code (x, z)}; otherwise
     * evaluates a 3D {@code 3x3x3} grid in {@code (x, y, z)}.
     */
    public static long sampleCellHash(
        long worldSeed,
        long salt,
        double x,
        double y,
        double z,
        double cellSize,
        double cellHeight,
        double jitter,
        double warp
    ) {
        long seed = mix64(worldSeed ^ mix64(salt));
        double inv = 1.0 / cellSize;
        double sx = x * inv;
        double sz = z * inv;
        if (warp > 0.0) {
            double wx = fbm2(seed ^ WARP_X_SALT, sx * 1.15, sz * 1.15);
            double wz = fbm2(seed ^ WARP_Z_SALT, sx * 1.15 + 17.3, sz * 1.15 - 9.7);
            sx += wx * warp;
            sz += wz * warp;
        }
        long ix = fastFloor(sx);
        long iz = fastFloor(sz);
        double fx = sx - ix;
        double fz = sz - iz;
        double margin = 0.5 * (1.0 - jitter);

        if (cellHeight <= 0.0) {
            double bestDist = Double.POSITIVE_INFINITY;
            long bestHash = 0L;
            for (int dz = -1; dz <= 1; dz++) {
                long cz = iz + dz;
                for (int dx = -1; dx <= 1; dx++) {
                    long cx = ix + dx;
                    long h = hash2(seed, cx, cz);
                    double jx = margin + ((h >>> 11) * INV_U53) * jitter;
                    long h2 = mix64(h + 0x9E3779B97F4A7C15L);
                    double jz = margin + ((h2 >>> 11) * INV_U53) * jitter;
                    double rx = (dx + jx) - fx;
                    double rz = (dz + jz) - fz;
                    double d2 = rx * rx + rz * rz;
                    if (d2 < bestDist) {
                        bestDist = d2;
                        bestHash = h2;
                    }
                }
            }
            return mix64(bestHash ^ 0xBF58476D1CE4E5B9L);
        }

        double sy = y / cellHeight;
        long iy = fastFloor(sy);
        double fy = sy - iy;
        double bestDist = Double.POSITIVE_INFINITY;
        long bestHash = 0L;
        for (int dy = -1; dy <= 1; dy++) {
            long cy = iy + dy;
            for (int dz = -1; dz <= 1; dz++) {
                long cz = iz + dz;
                for (int dx = -1; dx <= 1; dx++) {
                    long cx = ix + dx;
                    long h = hash3(seed, cx, cy, cz);
                    double jx = margin + ((h >>> 11) * INV_U53) * jitter;
                    long h2 = mix64(h + 0x9E3779B97F4A7C15L);
                    double jy = margin + ((h2 >>> 11) * INV_U53) * jitter;
                    long h3 = mix64(h2 + 0x9E3779B97F4A7C15L);
                    double jz = margin + ((h3 >>> 11) * INV_U53) * jitter;
                    double rx = (dx + jx) - fx;
                    double ry = (dy + jy) - fy;
                    double rz = (dz + jz) - fz;
                    double d2 = rx * rx + ry * ry + rz * rz;
                    if (d2 < bestDist) {
                        bestDist = d2;
                        bestHash = h3;
                    }
                }
            }
        }
        return mix64(bestHash ^ 0xBF58476D1CE4E5B9L);
    }

    private static double fbm2(long seed, double x, double z) {
        double v0 = valueNoise2(seed, x, z);
        double v1 = valueNoise2(seed ^ 0x2545F4914F6CDD1DL, x * 2.03 + 5.1, z * 2.03 - 3.7);
        return (v0 * 0.67 + v1 * 0.33);
    }

    private static double valueNoise2(long seed, double x, double z) {
        long ix = fastFloor(x);
        long iz = fastFloor(z);
        double fx = x - ix;
        double fz = z - iz;
        double u = fx * fx * (3.0 - 2.0 * fx);
        double v = fz * fz * (3.0 - 2.0 * fz);
        double a = signedUnit(hash2(seed, ix, iz));
        double b = signedUnit(hash2(seed, ix + 1L, iz));
        double c = signedUnit(hash2(seed, ix, iz + 1L));
        double d = signedUnit(hash2(seed, ix + 1L, iz + 1L));
        double ab = a + (b - a) * u;
        double cd = c + (d - c) * u;
        return ab + (cd - ab) * v;
    }

    private static double signedUnit(long h) {
        return ((h >>> 11) * INV_U53) * 2.0 - 1.0;
    }

    private static long fastFloor(double x) {
        long i = (long) x;
        return x < i ? i - 1L : i;
    }

    private static long hash2(long seed, long x, long z) {
        return mix64(seed ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xC2B2AE3D27D4EB4FL));
    }

    private static long hash3(long seed, long x, long y, long z) {
        return mix64(seed ^ (x * 0x9E3779B97F4A7C15L) ^ (y * 0x165667B19E3779F9L) ^ (z * 0xC2B2AE3D27D4EB4FL));
    }

    static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    @SuppressWarnings("unchecked")
    private static Climate.ParameterList<Holder<Biome>> readBaseParameters(MultiNoiseBiomeSource mnbs) {
        if (VH_MNBS_PARAMETERS == null) {
            return null;
        }
        Either<Climate.ParameterList<Holder<Biome>>, Holder<MultiNoiseBiomeSourceParameterList>> either =
            (Either<Climate.ParameterList<Holder<Biome>>, Holder<MultiNoiseBiomeSourceParameterList>>)
                VH_MNBS_PARAMETERS.get(mnbs);
        if (either == null) {
            return null;
        }
        return either.map(list -> list, holder -> holder.value().parameters());
    }

    private static SourcePlan buildSourcePlan(
        Identifier dimId,
        MultiNoiseBiomeSource mnbs,
        DimBuilder db,
        long worldSeed,
        HostDiagRing diag
    ) {
        Climate.ParameterList<Holder<Biome>> mergedParams = null;
        if (!db.addedParams.isEmpty()) {
            Climate.ParameterList<Holder<Biome>> base = readBaseParameters(mnbs);
            if (base == null) {
                warn(diag, "WG_BIOME_HANDLE_FAIL",
                    "Cannot read MultiNoiseBiomeSource.parameters for " + dimId + ": " + HANDLE_INIT_ERROR);
            } else {
                List<Pair<Climate.ParameterPoint, Holder<Biome>>> combined =
                    new ArrayList<>(base.values().size() + db.addedParams.size());
                combined.addAll(base.values());
                combined.addAll(db.addedParams);
                mergedParams = new Climate.ParameterList<>(combined);
            }
        }

        int dimVanillaWeight = db.explicitVanillaWeight != null
            ? db.explicitVanillaWeight.intValue()
            : DEFAULT_VANILLA_WEIGHT;
        int dimCellSize = db.explicitCellSize != null
            ? db.explicitCellSize.intValue()
            : DEFAULT_CELL_SIZE;
        long dimSalt = Xxh64.hash(dimId.toString());
        CellSpec defaultCell = new CellSpec(dimCellSize, 0.0, DEFAULT_JITTER, DEFAULT_WARP, dimSalt);

        IdentityHashMap<Biome, TargetPool> pools = new IdentityHashMap<>();
        for (Map.Entry<Biome, LinkedHashMap<String, List<Replacement>>> e : db.targetReps.entrySet()) {
            LinkedHashMap<String, List<Replacement>> mergedByRegion = new LinkedHashMap<>();
            for (Map.Entry<String, List<Replacement>> re : e.getValue().entrySet()) {
                mergedByRegion.put(re.getKey(), new ArrayList<>(re.getValue()));
            }
            for (Map.Entry<String, List<Replacement>> we : db.wildcardReps.entrySet()) {
                mergedByRegion.computeIfAbsent(we.getKey(), _ -> new ArrayList<>()).addAll(we.getValue());
            }
            TargetPool pool = buildTargetPool(mergedByRegion, db.regions, dimVanillaWeight, defaultCell);
            if (pool != null) {
                pools.put(e.getKey(), pool);
            }
        }
        TargetPool wildcardPool = db.wildcardReps.isEmpty()
            ? null
            : buildTargetPool(db.wildcardReps, db.regions, dimVanillaWeight, defaultCell);

        db.overlays.sort(Comparator
            .comparingInt(Overlay::priority)
            .thenComparing(Overlay::namespace)
            .thenComparingInt(Overlay::entryIndex));
        Overlay[] overlays = db.overlays.toArray(new Overlay[0]);

        if (mergedParams == null && pools.isEmpty() && wildcardPool == null && overlays.length == 0) {
            return null;
        }

        ImmutableSet.Builder<Holder<Biome>> possible = ImmutableSet.builder();
        possible.addAll(mnbs.possibleBiomes());
        possible.addAll(db.injectedBiomes);

        return new SourcePlan(
            worldSeed,
            mergedParams,
            possible.build(),
            overlays,
            pools,
            wildcardPool,
            db.needsClimate
        );
    }

    private static TargetPool buildTargetPool(
        Map<String, List<Replacement>> byRegion,
        Map<String, ParsedRegion> regionDefs,
        int dimVanillaWeight,
        CellSpec defaultCell
    ) {
        List<String> regionIds = new ArrayList<>(byRegion.keySet());
        Collections.sort(regionIds);
        ArrayList<RegionBucket> buckets = new ArrayList<>(regionIds.size());
        long totalRegionWeight = 0L;
        boolean anyFiltered = false;
        Integer poolVanilla = null;
        CellSpec poolCell = null;

        for (String rid : regionIds) {
            ParsedRegion pr = regionDefs.get(rid);
            if (pr == null || !pr.enabled || pr.weight <= 0) {
                continue;
            }
            List<Replacement> reps = byRegion.get(rid);
            if (reps == null || reps.isEmpty()) {
                continue;
            }
            long repSum = 0L;
            boolean rFiltered = false;
            for (Replacement r : reps) {
                repSum += r.weight;
                if (r.isFiltered()) {
                    rFiltered = true;
                }
            }
            if (repSum <= 0L) {
                continue;
            }
            buckets.add(new RegionBucket(
                rid, Xxh64.hash(rid), pr.weight, reps.toArray(new Replacement[0]), repSum, rFiltered));
            totalRegionWeight += pr.weight;
            if (rFiltered) {
                anyFiltered = true;
            }
            if (pr.explicitVanillaWeight != null) {
                poolVanilla = minNullable(poolVanilla, pr.explicitVanillaWeight);
            }
            if (poolCell == null && pr.cellSpec != null) {
                poolCell = pr.cellSpec;
            }
        }
        if (buckets.isEmpty()) {
            return null;
        }
        int vw = poolVanilla != null ? poolVanilla.intValue() : dimVanillaWeight;
        return new TargetPool(
            vw,
            poolCell != null ? poolCell : defaultCell,
            buckets.toArray(new RegionBucket[0]),
            totalRegionWeight,
            anyFiltered
        );
    }

    private static void parseRegions(
        String ns,
        String src,
        JsonObject root,
        Identifier defaultDim,
        int defaultCellSize,
        Map<Identifier, MultiNoiseBiomeSource> sourcesByDim,
        Mc264WorldgenConfig cfg,
        HashMap<Identifier, DimBuilder> dims,
        HashMap<String, ParsedRegion> allRegions,
        int[] counts,
        HostDiagRing diag
    ) {
        JsonElement arrEl = root.get("regions");
        if (arrEl == null || arrEl.isJsonNull()) {
            return;
        }
        if (!arrEl.isJsonArray()) {
            warn(diag, "WG_BIOME_INVALID", src + ": 'regions' must be an array");
            counts[5]++;
            return;
        }
        JsonArray arr = arrEl.getAsJsonArray();
        if (arr.size() > MAX_ENTRIES_PER_FILE) {
            warn(diag, "WG_BIOME_LIMIT", src + ": 'regions' exceeds " + MAX_ENTRIES_PER_FILE);
            counts[5]++;
            return;
        }
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (!item.isJsonObject()) {
                warn(diag, "WG_BIOME_INVALID", src + " regions[" + i + "]: expected JSON object");
                counts[5]++;
                continue;
            }
            JsonObject obj = item.getAsJsonObject();
            String rawId = Mc264WorldgenConfig.optStringField(obj, "id");
            if (rawId == null || rawId.isEmpty()) {
                warn(diag, "WG_BIOME_INVALID", src + " regions[" + i + "]: missing 'id'");
                counts[5]++;
                continue;
            }
            String id = rawId.indexOf(':') >= 0 ? rawId : ns + ":" + rawId;
            Identifier dim = resolveDimId(Mc264WorldgenConfig.optStringField(obj, "dimension"), defaultDim, sourcesByDim);
            if (dim == null) {
                warn(diag, "WG_BIOME_INVALID", src + " regions[" + i + "]: invalid 'dimension'");
                counts[5]++;
                continue;
            }
            boolean enabled = cfg.isEnabled(obj, ns);
            int weight = resolveEffectiveWeight(obj, ns, cfg, DEFAULT_REGION_WEIGHT);
            if (weight < 0) {
                warn(diag, "WG_BIOME_INVALID", src + " regions[" + i + "]: invalid 'weight'");
                counts[5]++;
                continue;
            }
            if (!enabled || weight == 0) {
                enabled = false;
                counts[4]++;
            } else {
                counts[1]++;
            }
            boolean hasCustomCell = obj.has("cell_size") || obj.has("cell_height")
                || obj.has("jitter") || obj.has("warp") || obj.has("salt");
            CellSpec cs = hasCustomCell
                ? parseCellSpec(obj, defaultCellSize, Xxh64.hash(dim.toString()))
                : null;
            Integer vw = parseOptionalVanillaWeight(obj, ns, cfg);
            List<String> targets = parseStringList(obj.get("targets"));
            ParsedRegion pr = new ParsedRegion(id, dim, weight, cs, vw, targets, enabled);
            allRegions.put(id, pr);
            dims.computeIfAbsent(dim, _ -> new DimBuilder()).regions.put(id, pr);
        }
    }

    private static void parseAddParameters(
        String ns,
        String src,
        JsonObject root,
        Identifier defaultDim,
        Map<Identifier, MultiNoiseBiomeSource> sourcesByDim,
        Registry<Biome> biomeReg,
        Mc264WorldgenConfig cfg,
        HashMap<Identifier, DimBuilder> dims,
        int[] counts,
        HostDiagRing diag
    ) {
        JsonElement arrEl = root.get("add_parameters");
        if (arrEl == null || arrEl.isJsonNull()) {
            return;
        }
        if (!arrEl.isJsonArray()) {
            warn(diag, "WG_BIOME_INVALID", src + ": 'add_parameters' must be an array");
            counts[5]++;
            return;
        }
        JsonArray arr = arrEl.getAsJsonArray();
        if (arr.size() > MAX_ENTRIES_PER_FILE) {
            warn(diag, "WG_BIOME_LIMIT", src + ": 'add_parameters' exceeds " + MAX_ENTRIES_PER_FILE);
            counts[5]++;
            return;
        }
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (!item.isJsonObject()) {
                warn(diag, "WG_BIOME_INVALID", src + " add_parameters[" + i + "]: expected JSON object");
                counts[5]++;
                continue;
            }
            JsonObject obj = item.getAsJsonObject();
            if (!cfg.isEnabled(obj, ns)) {
                counts[4]++;
                continue;
            }
            boolean optional = Mc264WorldgenConfig.optBooleanField(obj, "optional", false);
            Identifier dim = resolveDimId(Mc264WorldgenConfig.optStringField(obj, "dimension"), defaultDim, sourcesByDim);
            if (dim == null) {
                warn(diag, "WG_BIOME_INVALID", src + " add_parameters[" + i + "]: invalid 'dimension'");
                counts[5]++;
                continue;
            }
            Holder.Reference<Biome> biome = resolveBiome(obj, "biome", biomeReg, src, "add_parameters[" + i + "]", optional, diag);
            if (biome == null) {
                counts[5]++;
                continue;
            }
            JsonElement paramsEl = obj.get("parameters");
            if (paramsEl == null || !paramsEl.isJsonObject()) {
                warn(diag, "WG_BIOME_INVALID", src + " add_parameters[" + i + "]: missing 'parameters' object");
                counts[5]++;
                continue;
            }
            JsonObject paramsObj = paramsEl.getAsJsonObject();
            if (!paramsObj.has("offset")) {
                paramsObj = paramsObj.deepCopy();
                paramsObj.addProperty("offset", 0.0);
            }
            DataResult<Climate.ParameterPoint> parsed = Climate.ParameterPoint.CODEC.parse(JsonOps.INSTANCE, paramsObj);
            Optional<Climate.ParameterPoint> pt = parsed.result();
            if (pt.isEmpty()) {
                String err = parsed.error().map(DataResult.Error::message).orElse("decode failed");
                warn(diag, "WG_BIOME_INVALID", src + " add_parameters[" + i + "]: " + err);
                counts[5]++;
                continue;
            }
            DimBuilder db = dims.computeIfAbsent(dim, _ -> new DimBuilder());
            db.addedParams.add(Pair.of(pt.get(), biome));
            db.injectedBiomes.add(biome);
            counts[0]++;
        }
    }

    private static void parseReplacements(
        String ns,
        String src,
        JsonObject root,
        Identifier defaultDim,
        int defaultCellSize,
        Map<Identifier, MultiNoiseBiomeSource> sourcesByDim,
        Registry<Biome> biomeReg,
        Mc264WorldgenConfig cfg,
        HashMap<Identifier, DimBuilder> dims,
        HashMap<String, ParsedRegion> allRegions,
        int[] counts,
        HostDiagRing diag
    ) {
        JsonElement arrEl = root.get("replacements");
        if (arrEl == null || arrEl.isJsonNull()) {
            return;
        }
        if (!arrEl.isJsonArray()) {
            warn(diag, "WG_BIOME_INVALID", src + ": 'replacements' must be an array");
            counts[5]++;
            return;
        }
        JsonArray arr = arrEl.getAsJsonArray();
        if (arr.size() > MAX_ENTRIES_PER_FILE) {
            warn(diag, "WG_BIOME_LIMIT", src + ": 'replacements' exceeds " + MAX_ENTRIES_PER_FILE);
            counts[5]++;
            return;
        }
        for (int i = 0; i < arr.size(); i++) {
            JsonElement item = arr.get(i);
            if (!item.isJsonObject()) {
                warn(diag, "WG_BIOME_INVALID", src + " replacements[" + i + "]: expected JSON object");
                counts[5]++;
                continue;
            }
            JsonObject obj = item.getAsJsonObject();
            String label = "replacements[" + i + "]";
            if (!cfg.isEnabled(obj, ns)) {
                counts[4]++;
                continue;
            }
            boolean optional = Mc264WorldgenConfig.optBooleanField(obj, "optional", false);
            String rawRegion = Mc264WorldgenConfig.optStringField(obj, "region");
            ParsedRegion region = null;
            if (rawRegion != null && !rawRegion.isEmpty()) {
                String rid = rawRegion.indexOf(':') >= 0 ? rawRegion : ns + ":" + rawRegion;
                region = allRegions.get(rid);
                if (region == null) {
                    warn(diag, "WG_BIOME_INVALID", src + " " + label + ": unknown region '" + rid + "'");
                    counts[5]++;
                    continue;
                }
                if (!region.enabled || region.weight <= 0) {
                    counts[4]++;
                    continue;
                }
            }

            int weight = resolveEffectiveWeight(obj, ns, cfg, DEFAULT_REPLACEMENT_WEIGHT);
            if (weight < 0) {
                warn(diag, "WG_BIOME_INVALID", src + " " + label + ": invalid 'weight'");
                counts[5]++;
                continue;
            }
            if (weight == 0) {
                counts[4]++;
                continue;
            }

            Identifier fallbackDim = region != null ? region.dimension : defaultDim;
            Identifier dim = resolveDimId(Mc264WorldgenConfig.optStringField(obj, "dimension"), fallbackDim, sourcesByDim);
            if (dim == null) {
                warn(diag, "WG_BIOME_INVALID", src + " " + label + ": invalid 'dimension'");
                counts[5]++;
                continue;
            }
            Holder.Reference<Biome> biome = resolveBiome(obj, "biome", biomeReg, src, label, optional, diag);
            if (biome == null) {
                counts[5]++;
                continue;
            }

            ClimateFilter climate = parseClimateFilter(obj, src, label, diag);
            if (climate == null) {
                counts[5]++;
                continue;
            }
            ClimateFilter effClimate = climate.isUnbounded() ? null : climate;

            int minY = Integer.MIN_VALUE;
            int maxY = Integer.MAX_VALUE;
            JsonElement yEl = obj.get("y_range");
            if (yEl != null && !yEl.isJsonNull()) {
                int[] yr = parseIntRange(yEl);
                if (yr == null) {
                    warn(diag, "WG_BIOME_INVALID", src + " " + label + ": invalid 'y_range' (expected [min, max])");
                    counts[5]++;
                    continue;
                }
                minY = yr[0];
                maxY = yr[1];
            }

            boolean hasCellRange = false;
            double cellMin = 0.0;
            double cellMax = 1.0;
            JsonElement crEl = obj.get("cell_range");
            if (crEl != null && !crEl.isJsonNull()) {
                double[] cr = parseDoubleRange(crEl);
                if (cr == null || cr[0] < 0.0 || cr[1] > 1.0) {
                    warn(diag, "WG_BIOME_INVALID", src + " " + label + ": invalid 'cell_range' (expected [min, max] in 0..1)");
                    counts[5]++;
                    continue;
                }
                hasCellRange = true;
                cellMin = cr[0];
                cellMax = cr[1];
            }

            boolean hasCustomCell = obj.has("cell_size") || obj.has("cell_height")
                || obj.has("jitter") || obj.has("warp") || obj.has("salt");
            CellSpec cellSpec = (hasCellRange || hasCustomCell)
                ? parseCellSpec(obj, defaultCellSize, Xxh64.hash(dim.toString()))
                : null;

            List<String> targetSpecs = obj.has("targets")
                ? parseStringList(obj.get("targets"))
                : (region != null ? region.defaultTargets : List.of());

            Replacement rep = new Replacement(
                biome, weight, effClimate, minY, maxY, hasCellRange, cellMin, cellMax, cellSpec);
            DimBuilder db = dims.computeIfAbsent(dim, _ -> new DimBuilder());
            if (effClimate != null) {
                db.needsClimate = true;
            }

            // Standalone cellular overlay (e.g. rare deep-cave biome with cell_range and no region).
            if (region == null && hasCellRange) {
                Set<Biome> resolvedTargets = null;
                if (!targetSpecs.isEmpty() && !targetSpecs.contains("*")) {
                    resolvedTargets = resolveTargetBiomes(targetSpecs, biomeReg, src, label, optional, diag);
                    if (resolvedTargets.isEmpty()) {
                        counts[5]++;
                        continue;
                    }
                }
                Integer prio = optIntRange(obj, "priority", Integer.MIN_VALUE, Integer.MAX_VALUE);
                db.overlays.add(new Overlay(prio != null ? prio.intValue() : 100, ns, i, resolvedTargets, rep));
                db.injectedBiomes.add(biome);
                counts[3]++;
                continue;
            }

            if (targetSpecs.isEmpty()) {
                warn(diag, "WG_BIOME_INVALID", src + " " + label + ": requires non-empty 'targets' (or region 'targets')");
                counts[5]++;
                continue;
            }

            // Standalone replacement without a declared region becomes an implicit single-entry region.
            if (region == null) {
                String implicitId = ns + ":_rep_" + i;
                Integer vw = parseOptionalVanillaWeight(obj, ns, cfg);
                region = new ParsedRegion(implicitId, dim, weight, cellSpec, vw, targetSpecs, true);
                db.regions.put(implicitId, region);
            } else {
                db.regions.putIfAbsent(region.id, region);
            }

            if (targetSpecs.contains("*")) {
                db.wildcardReps.computeIfAbsent(region.id, _ -> new ArrayList<>()).add(rep);
                db.injectedBiomes.add(biome);
                counts[2]++;
            } else {
                Set<Biome> resolvedTargets = resolveTargetBiomes(targetSpecs, biomeReg, src, label, optional, diag);
                if (resolvedTargets.isEmpty()) {
                    counts[5]++;
                    continue;
                }
                for (Biome tb : resolvedTargets) {
                    db.targetReps.computeIfAbsent(tb, _ -> new LinkedHashMap<>())
                        .computeIfAbsent(region.id, _ -> new ArrayList<>())
                        .add(rep);
                }
                db.injectedBiomes.add(biome);
                counts[2]++;
            }
        }
    }

    private static Set<Biome> resolveTargetBiomes(
        List<String> specs,
        Registry<Biome> biomeReg,
        String src,
        String label,
        boolean optional,
        HostDiagRing diag
    ) {
        Set<Biome> out = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String spec : specs) {
            if (spec == null || spec.isEmpty()) {
                continue;
            }
            if (spec.charAt(0) == '#') {
                Identifier tagId = Identifier.tryParse(spec.substring(1));
                if (tagId == null) {
                    warn(diag, "WG_BIOME_INVALID", src + " " + label + ": invalid biome tag '" + spec + "'");
                    continue;
                }
                Optional<HolderSet.Named<Biome>> tagOpt = biomeReg.get(TagKey.create(Registries.BIOME, tagId));
                if (tagOpt.isEmpty()) {
                    if (!optional) {
                        warn(diag, "WG_BIOME_MISSING", src + " " + label + ": unknown or unbound biome tag '" + spec + "'");
                    }
                    continue;
                }
                for (Holder<Biome> h : tagOpt.get()) {
                    if (h.isBound()) {
                        out.add(h.value());
                    }
                }
            } else {
                Identifier id = Identifier.tryParse(spec);
                if (id == null) {
                    warn(diag, "WG_BIOME_INVALID", src + " " + label + ": invalid target biome '" + spec + "'");
                    continue;
                }
                Optional<Holder.Reference<Biome>> ref = biomeReg.get(ResourceKey.create(Registries.BIOME, id));
                if (ref.isEmpty() || !ref.get().isBound()) {
                    if (!optional) {
                        warn(diag, "WG_BIOME_MISSING", src + " " + label + ": unknown target biome '" + id + "'");
                    }
                    continue;
                }
                out.add(ref.get().value());
            }
        }
        return out;
    }

    private static Holder.Reference<Biome> resolveBiome(
        JsonObject obj,
        String key,
        Registry<Biome> biomeReg,
        String src,
        String label,
        boolean optional,
        HostDiagRing diag
    ) {
        String s = Mc264WorldgenConfig.optStringField(obj, key);
        Identifier id = s != null ? Identifier.tryParse(s) : null;
        if (id == null) {
            warn(diag, "WG_BIOME_INVALID", src + " " + label + ": missing or invalid '" + key + "'");
            return null;
        }
        Optional<Holder.Reference<Biome>> ref = biomeReg.get(ResourceKey.create(Registries.BIOME, id));
        if (ref.isEmpty() || !ref.get().isBound()) {
            if (!optional) {
                warn(diag, "WG_BIOME_MISSING", src + " " + label + ": unknown biome '" + id + "'");
            }
            return null;
        }
        return ref.get();
    }

    private static ClimateFilter parseClimateFilter(JsonObject obj, String src, String label, HostDiagRing diag) {
        long[] bounds = {
            Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MIN_VALUE, Long.MAX_VALUE,
            Long.MIN_VALUE, Long.MAX_VALUE
        };
        JsonElement cEl = obj.get("climate");
        if (cEl != null && !cEl.isJsonNull()) {
            if (!cEl.isJsonObject()) {
                warn(diag, "WG_BIOME_INVALID", src + " " + label + ": 'climate' must be an object");
                return null;
            }
            JsonObject c = cEl.getAsJsonObject();
            String[] keys = { "temperature", "humidity", "continentalness", "erosion", "depth", "weirdness" };
            for (int i = 0; i < keys.length; i++) {
                JsonElement ax = c.get(keys[i]);
                if (ax == null || ax.isJsonNull()) {
                    continue;
                }
                double[] r = parseDoubleRange(ax);
                if (r == null) {
                    warn(diag, "WG_BIOME_INVALID", src + " " + label + ": invalid climate." + keys[i]);
                    return null;
                }
                bounds[i * 2] = Climate.quantizeCoord((float) r[0]);
                bounds[i * 2 + 1] = Climate.quantizeCoord((float) r[1]);
            }
        }
        JsonElement depthEl = obj.get("depth");
        if (depthEl != null && !depthEl.isJsonNull()) {
            double[] r = parseDoubleRange(depthEl);
            if (r == null) {
                warn(diag, "WG_BIOME_INVALID", src + " " + label + ": invalid 'depth'");
                return null;
            }
            bounds[8] = Math.max(bounds[8], Climate.quantizeCoord((float) r[0]));
            bounds[9] = Math.min(bounds[9], Climate.quantizeCoord((float) r[1]));
        }
        ClimateFilter f = new ClimateFilter(
            bounds[0], bounds[1], bounds[2], bounds[3], bounds[4], bounds[5],
            bounds[6], bounds[7], bounds[8], bounds[9], bounds[10], bounds[11]);
        return f.isUnbounded() ? ClimateFilter.ANY : f;
    }

    private static CellSpec parseCellSpec(JsonObject obj, int defaultCellSize, long defaultSalt) {
        Integer cs = optIntRange(obj, "cell_size", MIN_CELL_SIZE, MAX_CELL_SIZE);
        double cellSize = cs != null ? cs.doubleValue() : defaultCellSize;
        Integer ch = optIntRange(obj, "cell_height", 0, MAX_CELL_SIZE);
        double cellHeight = (ch != null && ch.intValue() >= 4) ? ch.doubleValue() : 0.0;
        double jitter = clamp(optDouble(obj, "jitter", DEFAULT_JITTER), 0.0, 1.0);
        double warp = clamp(optDouble(obj, "warp", DEFAULT_WARP), 0.0, 1.0);
        long salt = optLong(obj, "salt", defaultSalt);
        return new CellSpec(cellSize, cellHeight, jitter, warp, salt);
    }

    private static int resolveEffectiveWeight(JsonObject obj, String ns, Mc264WorldgenConfig cfg, int defaultWeight) {
        int base = defaultWeight;
        JsonElement wEl = obj.get("weight");
        if (wEl != null && !wEl.isJsonNull()) {
            Integer parsed = optIntRange(obj, "weight", 0, MAX_WEIGHT);
            if (parsed == null) {
                return -1;
            }
            base = parsed.intValue();
        }
        String wKey = Mc264WorldgenConfig.optStringField(obj, "config_weight_key");
        if (wKey != null && !wKey.isEmpty()) {
            base = cfg.getIntClamped(wKey, ns, base, 0, MAX_WEIGHT);
        }
        double mult = optDouble(obj, "weight_multiplier", 1.0);
        if (!Double.isFinite(mult) || mult < 0.0) {
            return -1;
        }
        String mKey = Mc264WorldgenConfig.optStringField(obj, "config_multiplier_key");
        if (mKey != null && !mKey.isEmpty()) {
            double scale = optDouble(obj, "config_multiplier_scale", 1.0);
            if (Double.isFinite(scale) && scale >= 0.0 && cfg.getRaw(mKey, ns) != null) {
                double rawMult = cfg.getDouble(mKey, ns, Double.NaN);
                if (Double.isFinite(rawMult) && rawMult >= 0.0) {
                    mult *= rawMult * scale;
                }
            }
        }
        double scaled = clamp(base * mult, 0.0, MAX_WEIGHT);
        return (int) Math.round(scaled);
    }

    private static Integer parseOptionalVanillaWeight(JsonObject obj, String ns, Mc264WorldgenConfig cfg) {
        Integer vw = null;
        if (obj.has("vanilla_weight") && !obj.get("vanilla_weight").isJsonNull()) {
            vw = optIntRange(obj, "vanilla_weight", 0, MAX_WEIGHT);
        }
        String vwKey = Mc264WorldgenConfig.optStringField(obj, "config_vanilla_weight_key");
        if (vwKey != null && !vwKey.isEmpty() && cfg.getRaw(vwKey, ns) != null) {
            int def = vw != null ? vw.intValue() : DEFAULT_VANILLA_WEIGHT;
            vw = Integer.valueOf(cfg.getIntClamped(vwKey, ns, def, 0, MAX_WEIGHT));
        }
        return vw;
    }

    private static Identifier resolveDimId(
        String raw,
        Identifier def,
        Map<Identifier, MultiNoiseBiomeSource> sourcesByDim
    ) {
        if (raw == null || raw.isEmpty()) {
            return def;
        }
        Identifier id = Identifier.tryParse(raw);
        if (id == null) {
            return null;
        }
        if (DIM_NETHER_ALIAS.equals(id) && !sourcesByDim.containsKey(id) && sourcesByDim.containsKey(DIM_THE_NETHER)) {
            return DIM_THE_NETHER;
        }
        return id;
    }

    private static List<String> parseStringList(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return List.of();
        }
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return List.of(el.getAsString());
        }
        if (!el.isJsonArray()) {
            return List.of();
        }
        JsonArray arr = el.getAsJsonArray();
        ArrayList<String> out = new ArrayList<>(arr.size());
        for (JsonElement item : arr) {
            if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) {
                out.add(item.getAsString());
            }
        }
        return out;
    }

    private static double[] parseDoubleRange(JsonElement el) {
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber()) {
            double v = el.getAsDouble();
            return Double.isFinite(v) ? new double[] { v, v } : null;
        }
        if (!el.isJsonArray()) {
            return null;
        }
        JsonArray arr = el.getAsJsonArray();
        if (arr.size() != 2 || !isNumber(arr.get(0)) || !isNumber(arr.get(1))) {
            return null;
        }
        double a = arr.get(0).getAsDouble();
        double b = arr.get(1).getAsDouble();
        if (!Double.isFinite(a) || !Double.isFinite(b) || a > b) {
            return null;
        }
        return new double[] { a, b };
    }

    private static int[] parseIntRange(JsonElement el) {
        double[] d = parseDoubleRange(el);
        if (d == null || d[0] < Integer.MIN_VALUE || d[1] > Integer.MAX_VALUE
            || Math.rint(d[0]) != d[0] || Math.rint(d[1]) != d[1]) {
            return null;
        }
        return new int[] { (int) d[0], (int) d[1] };
    }

    private static boolean isNumber(JsonElement el) {
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isNumber();
    }

    private static Integer optIntRange(JsonObject obj, String key, int min, int max) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !isNumber(el)) {
            return null;
        }
        try {
            double d = el.getAsDouble();
            if (!Double.isFinite(d) || d < min || d > max || Math.rint(d) != d) {
                return null;
            }
            return Integer.valueOf((int) d);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static double optDouble(JsonObject obj, String key, double def) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !isNumber(el)) {
            return def;
        }
        try {
            double d = el.getAsDouble();
            return Double.isFinite(d) ? d : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static long optLong(JsonObject obj, String key, long def) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return def;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (p.isNumber()) {
            try {
                return p.getAsLong();
            } catch (NumberFormatException e) {
                return def;
            }
        }
        return def;
    }

    private static Integer minNullable(Integer a, Integer b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.intValue() <= b.intValue() ? a : b;
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static boolean exceedsDepth(JsonElement el, int depth) {
        if (depth > MAX_JSON_DEPTH) {
            return true;
        }
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                if (exceedsDepth(e.getValue(), depth + 1)) {
                    return true;
                }
            }
        } else if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                if (exceedsDepth(child, depth + 1)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static void warn(HostDiagRing diag, String code, String msg) {
        if (diag != null) {
            diag.warn(code, msg);
        }
    }
}