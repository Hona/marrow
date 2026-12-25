package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.VirtualPackV2;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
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
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.AbstractPackMetadataResources;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.Weighted;
import net.minecraft.util.random.WeightedList;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.util.valueproviders.IntProvider;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.attribute.EnvironmentAttributeMap;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.attribute.modifier.AttributeModifier;
import net.minecraft.world.attribute.modifier.MobSpawnSettingsModifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * Composable, config-gated biome feature and mob-spawn modifiers, {@link Aquifer.Config} exclusions,
 * {@code marrow:biome_block_swap} structure repalettes, and config-gated {@code SERVER_DATA}
 * overlays under {@code data/<ns>/marrow_worldgen/}.
 *
 * <ul>
 *   <li>{@code biome_modifiers.json}: {@code add_features}, {@code replace_features},
 *       {@code add_spawns} (merges additive {@link MobSpawnSettings.SpawnerData} entries onto each
 *       matching biome's {@link EnvironmentAttributes#NATURAL_MOB_SPAWNS} {@code overlay} or
 *       {@code override} attribute entry without mutating the registry or its lifecycle), and
 *       {@code aquifer_exclusions} (wraps {@link Aquifer.Config#exclusion()} with
 *       {@link DensityFunctions#max}). Read across layer 0 and stacked
 *       {@code marrow_layers/<k>/data/<ns>/} in ascending layer order.</li>
 *   <li>{@code structure_repalettes.json}: attaches {@link StructureProcessorList}s or inline
 *       {@link BiomeBlockSwapProcessor}s to {@code TemplateStructurePiece} placements (such as
 *       shipwrecks and woodland mansions) matching exact template IDs or prefixes.</li>
 *   <li>{@code data_overlays.json}: mounts enabled
 *       {@code data/<ns>/marrow_worldgen/overlays/<id>/<target_ns>/<rel_path>} layers onto
 *       {@link MarrowPackResources}'s {@code SERVER_DATA} pack stack.</li>
 * </ul>
 *
 * <p>Zero {@code setAccessible}, zero {@code final}-field mutation, and zero client-only imports.
 */
public final class Mc264BiomeModifiers {
    /** Canonical path (relative to {@code data/<ns>/}) for biome modifiers and aquifer exclusions. */
    public static final String BIOME_MODIFIERS_PATH = "marrow_worldgen/biome_modifiers.json";
    /** Canonical path (relative to {@code data/<ns>/}) for non-jigsaw template structure repalettes. */
    public static final String STRUCTURE_REPALETTES_PATH = "marrow_worldgen/structure_repalettes.json";
    /** Canonical path (relative to {@code data/<ns>/}) for config-gated {@code SERVER_DATA} overlays. */
    public static final String DATA_OVERLAYS_PATH = "marrow_worldgen/data_overlays.json";
    /** Directory prefix (relative to {@code data/<ns>/}) holding overlay files. */
    public static final String OVERLAYS_DIR_PREFIX = "marrow_worldgen/overlays/";
    /** Registry ID for {@code marrow:biome_block_swap} in {@link BuiltInRegistries#STRUCTURE_PROCESSOR}. */
    public static final Identifier BIOME_BLOCK_SWAP_ID = Identifier.fromNamespaceAndPath("marrow", "biome_block_swap");
    /** Optional canonical modifier {@code type} accepted on entries inside {@code add_spawns}. */
    public static final String ADD_SPAWNS_TYPE = "marrow:add_spawns";
    /** Maximum entries per array inside one modifier file. */
    public static final int MAX_ENTRIES_PER_FILE = 4096;
    /** Maximum byte length of a single modifier JSON file (4 MiB). */
    public static final int MAX_MODIFIER_FILE_BYTES = 4 * 1024 * 1024;
    /** Maximum spawner objects inside one {@code add_spawns} entry. */
    public static final int MAX_SPAWNERS_PER_ENTRY = 256;
    /** Maximum total {@code add_spawns} operations accepted across all layers and namespaces. */
    public static final int MAX_SPAWN_OPS_TOTAL = 4096;
    /** Maximum total spawner entries allowed in one {@code (biome, category)} list after injection. */
    public static final int MAX_SPAWNERS_PER_BIOME_CATEGORY = 512;
    /** Maximum weight of a single injected {@code add_spawns} spawner entry. */
    public static final int MAX_SPAWN_WEIGHT = 1_000_000;
    /** Maximum {@code min_count} and {@code max_count} group size for an injected spawner entry. */
    public static final int MAX_SPAWN_GROUP_COUNT = 64;

    private static final int MAX_JSON_DEPTH = 48;
    private static final int STEP_COUNT = GenerationStep.Decoration.values().length;
    private static final MobCategory[] MOB_CATEGORIES = MobCategory.values();
    private static final Set<String> ADD_SPAWNS_KEYS = Set.of(
        "type", "biomes", "exclude_biomes", "category", "spawners",
        "priority", "config_key", "config_default", "invert", "optional"
    );
    private static final Set<String> SPAWNER_KEYS = Set.of(
        "type", "weight", "min_count", "max_count"
    );

    /** Summary of biome modifiers, spawn additions, aquifer exclusions, and structure repalettes applied. */
    public record ApplyResult(
        int biomesModified,
        int featuresAdded,
        int featuresReplaced,
        int spawnsAdded,
        int aquiferExclusions,
        int structureRepalettes,
        int disabled,
        int skipped
    ) {}

    /**
     * Declarative {@link StructureProcessor} ({@code marrow:biome_block_swap}) that swaps blocks
     * (preserving matching {@link BlockState} properties by default) when the target position is
     * in one of the configured biomes (or any biome when {@code biomes} is empty).
     */
    public static final class BiomeBlockSwapProcessor implements StructureProcessor {
        /** Registered {@link MapCodec} for {@code marrow:biome_block_swap}. */
        public static final MapCodec<BiomeBlockSwapProcessor> MAP_CODEC = RecordCodecBuilder.mapCodec(
            inst -> inst.group(
                Codec.STRING.listOf().optionalFieldOf("biomes", List.of()).forGetter(p -> p.biomeSpecs),
                Codec.unboundedMap(Identifier.CODEC, Identifier.CODEC).fieldOf("replacements").forGetter(p -> p.rawReplacements),
                Codec.BOOL.optionalFieldOf("preserve_properties", true).forGetter(p -> p.preserveProperties),
                Codec.STRING.optionalFieldOf("config_key", "").forGetter(p -> p.configKey),
                Codec.BOOL.optionalFieldOf("config_default", true).forGetter(p -> p.configDefault),
                Codec.BOOL.optionalFieldOf("invert", false).forGetter(p -> p.invert)
            ).apply(inst, BiomeBlockSwapProcessor::new)
        );

        private final List<String> biomeSpecs;
        private final List<ResourceKey<Biome>> biomeKeys;
        private final List<TagKey<Biome>> biomeTags;
        private final Map<Identifier, Identifier> rawReplacements;
        private final IdentityHashMap<Block, Block> blockMap;
        private final boolean preserveProperties;
        private final String configKey;
        private final boolean configDefault;
        private final boolean invert;

        public BiomeBlockSwapProcessor(
            List<String> biomeSpecs,
            Map<Identifier, Identifier> replacements,
            boolean preserveProperties,
            String configKey,
            boolean configDefault,
            boolean invert
        ) {
            this.biomeSpecs = List.copyOf(biomeSpecs != null ? biomeSpecs : List.of());
            ArrayList<ResourceKey<Biome>> keys = new ArrayList<>();
            ArrayList<TagKey<Biome>> tags = new ArrayList<>();
            for (String s : this.biomeSpecs) {
                if (s == null || s.isEmpty() || "*".equals(s)) continue;
                if (s.charAt(0) == '#') {
                    Identifier id = Identifier.tryParse(s.substring(1));
                    if (id != null) tags.add(TagKey.create(Registries.BIOME, id));
                } else {
                    Identifier id = Identifier.tryParse(s);
                    if (id != null) keys.add(ResourceKey.create(Registries.BIOME, id));
                }
            }
            this.biomeKeys = List.copyOf(keys);
            this.biomeTags = List.copyOf(tags);
            this.rawReplacements = Collections.unmodifiableMap(new LinkedHashMap<>(replacements));
            this.blockMap = new IdentityHashMap<>(replacements.size());
            for (Map.Entry<Identifier, Identifier> e : replacements.entrySet()) {
                if (BuiltInRegistries.BLOCK.containsKey(e.getKey()) && BuiltInRegistries.BLOCK.containsKey(e.getValue())) {
                    this.blockMap.put(
                        BuiltInRegistries.BLOCK.getValue(e.getKey()),
                        BuiltInRegistries.BLOCK.getValue(e.getValue()));
                }
            }
            this.preserveProperties = preserveProperties;
            this.configKey = configKey != null ? configKey : "";
            this.configDefault = configDefault;
            this.invert = invert;
        }

        private boolean isConfigEnabled() {
            if (configKey.isEmpty()) {
                return !invert;
            }
            boolean val = Mc264CustomFeatures.activeConfig().getBoolean(configKey, null, configDefault);
            return invert ? !val : val;
        }

        private boolean matchesBiome(Holder<Biome> biome) {
            if (biomeKeys.isEmpty() && biomeTags.isEmpty()) {
                return true;
            }
            if (biome == null) {
                return false;
            }
            for (ResourceKey<Biome> k : biomeKeys) {
                if (biome.is(k)) return true;
            }
            for (TagKey<Biome> t : biomeTags) {
                if (biome.is(t)) return true;
            }
            return false;
        }

        @Override
        public StructureTemplate.StructureBlockInfo processBlock(
            LevelReader level,
            BlockPos targetPosition,
            BlockPos referenceCorner,
            BlockPos relativePos,
            StructureTemplate.StructureBlockInfo blockInfo,
            StructurePlaceSettings settings
        ) {
            if (blockInfo == null || blockMap.isEmpty() || !isConfigEnabled()) {
                return blockInfo;
            }
            BlockState src = blockInfo.state();
            Block dstBlock = blockMap.get(src.getBlock());
            if (dstBlock == null) {
                return blockInfo;
            }
            if (!biomeKeys.isEmpty() || !biomeTags.isEmpty()) {
                if (level == null || !matchesBiome(level.getBiome(blockInfo.pos()))) {
                    return blockInfo;
                }
            }
            BlockState dst = preserveProperties ? copyMatchingProperties(src, dstBlock.defaultBlockState()) : dstBlock.defaultBlockState();
            return new StructureTemplate.StructureBlockInfo(blockInfo.pos(), dst, blockInfo.nbt());
        }

        @Override
        public MapCodec<? extends StructureProcessor> codec() {
            return MAP_CODEC;
        }
    }

    /** Copies all identically named and typed {@link Property} values from {@code from} onto {@code to}. */
    public static BlockState copyMatchingProperties(BlockState from, BlockState to) {
        BlockState out = to;
        for (Property<?> prop : from.getProperties()) {
            Property<?> target = out.getBlock().getStateDefinition().getProperty(prop.getName());
            if (target != null) {
                out = tryCopyProperty(from, out, prop, target);
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Comparable<T>> BlockState tryCopyProperty(
        BlockState from,
        BlockState to,
        Property<T> srcProp,
        Property<?> dstPropRaw
    ) {
        if (srcProp == dstPropRaw) {
            return to.setValue(srcProp, from.getValue(srcProp));
        }
        if (srcProp.getValueClass() != dstPropRaw.getValueClass()) {
            return to;
        }
        T val = from.getValue(srcProp);
        Property<T> dstProp = (Property<T>) dstPropRaw;
        return dstProp.getPossibleValues().contains(val) ? to.setValue(dstProp, val) : to;
    }

    /** Registers {@code marrow:biome_block_swap} in {@link BuiltInRegistries#STRUCTURE_PROCESSOR} before freeze. */
    public static void registerTypes() {
        if (!BuiltInRegistries.STRUCTURE_PROCESSOR.containsKey(BIOME_BLOCK_SWAP_ID)) {
            ResourceKey<MapCodec<? extends StructureProcessor>> key =
                ResourceKey.create(Registries.STRUCTURE_PROCESSOR, BIOME_BLOCK_SWAP_ID);
            Registry.register(BuiltInRegistries.STRUCTURE_PROCESSOR, key, BiomeBlockSwapProcessor.MAP_CODEC);
        }
    }

    private record FeatureOp(
        boolean isReplace,
        int priority,
        int layer,
        String namespace,
        int entryIndex,
        Set<Biome> biomes, // null = wildcard
        int step, // -1 = all steps (replace only)
        Holder<PlacedFeature> from,
        List<Holder<PlacedFeature>> to
    ) {}

    private record SpawnOp(
        int priority,
        int layer,
        String namespace,
        int entryIndex,
        Set<Biome> biomes, // null = wildcard
        Set<Biome> excludeBiomes,
        MobCategory category,
        List<Weighted<MobSpawnSettings.SpawnerData>> spawners
    ) {
        boolean matches(Biome biome) {
            if (biomes != null && !biomes.contains(biome)) {
                return false;
            }
            return !excludeBiomes.contains(biome);
        }
    }

    private record BiomeSelection(boolean valid, boolean wildcard, Set<Biome> biomes) {
        static final BiomeSelection INVALID = new BiomeSelection(false, false, Set.of());
        static final BiomeSelection EMPTY = new BiomeSelection(true, false, Set.of());
        static final BiomeSelection WILDCARD = new BiomeSelection(true, true, Set.of());
    }

    private record RepaletteRule(
        int priority,
        String namespace,
        int entryIndex,
        List<String> exactTemplates,
        List<String> prefixTemplates,
        List<StructureProcessor> processors
    ) {
        boolean matches(String normalizedTemplate) {
            for (String ex : exactTemplates) {
                if (ex.equals(normalizedTemplate)) return true;
            }
            for (String pfx : prefixTemplates) {
                if (normalizedTemplate.startsWith(pfx)) return true;
            }
            return false;
        }
    }

    private record Snapshot(
        IdentityHashMap<BiomeGenerationSettings, List<HolderSet<PlacedFeature>>> features,
        IdentityHashMap<BiomeGenerationSettings, Set<PlacedFeature>> featureSets,
        IdentityHashMap<Biome, EnvironmentAttributeMap> biomeAttributes,
        IdentityHashMap<NoiseGeneratorSettings, Optional<Aquifer.Config>> aquifers,
        RepaletteRule[] repalettes
    ) {
        boolean isEmpty() {
            return features.isEmpty() && biomeAttributes.isEmpty() && aquifers.isEmpty() && repalettes.length == 0;
        }
    }

    private static volatile Snapshot activeSnapshot;
    private static volatile WeakReference<RegistryAccess> lastAppliedAccess = new WeakReference<>(null);

    private Mc264BiomeModifiers() {}

    /** Clears active modifier snapshots on server stop. */
    public static void reset() {
        activeSnapshot = null;
        lastAppliedAccess = new WeakReference<>(null);
        MarrowCellularDensityFunction.setActiveWorldSeed(0L);
    }

    /**
     * Applies all mounted {@code biome_modifiers.json} and {@code structure_repalettes.json} files
     * to {@code registries}. Idempotent per {@link RegistryAccess} instance.
     */
    public static ApplyResult apply(
        RegistryAccess registries,
        long worldSeed,
        VirtualPackV2 vpack,
        Mc264WorldgenConfig config,
        HostDiagRing diag
    ) {
        MarrowCellularDensityFunction.setActiveWorldSeed(worldSeed);
        if (registries == null || vpack == null) {
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0, 0);
        }
        if (lastAppliedAccess.get() == registries) {
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0, 0);
        }
        activeSnapshot = null;
        Mc264WorldgenConfig cfg = config != null ? config : Mc264WorldgenConfig.EMPTY;

        Set<String> baseNsSet = vpack.getNamespaces(true);
        int extraLayers = vpack.extraDataLayerCount();
        if (baseNsSet.isEmpty() && extraLayers <= 0) {
            lastAppliedAccess = new WeakReference<>(registries);
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0, 0);
        }

        Registry<Biome> biomeReg = registries.lookup(Registries.BIOME).orElse(null);
        Registry<PlacedFeature> pfReg = registries.lookup(Registries.PLACED_FEATURE).orElse(null);
        Registry<EntityType<?>> entityReg = registries.lookup(Registries.ENTITY_TYPE).orElse(BuiltInRegistries.ENTITY_TYPE);
        Registry<NoiseGeneratorSettings> noiseReg = registries.lookup(Registries.NOISE_SETTINGS).orElse(null);
        Registry<StructureProcessorList> procReg = registries.lookup(Registries.PROCESSOR_LIST).orElse(null);

        ArrayList<FeatureOp> ops = new ArrayList<>();
        ArrayList<SpawnOp> spawnOps = new ArrayList<>();
        IdentityHashMap<NoiseGeneratorSettings, List<DensityFunction>> aquiferMasks = new IdentityHashMap<>();
        ArrayList<RepaletteRule> repalettes = new ArrayList<>();
        int[] counts = new int[6]; // [0]=added, [1]=replaced, [2]=aquifer, [3]=disabled, [4]=skipped, [5]=spawnsAdded
        DynamicOps<JsonElement> regOps = null;

        for (int layer = 0; layer <= extraLayers; layer++) {
            Set<String> nsSet = layer == 0 ? baseNsSet : vpack.getExtraDataLayerNamespaces(layer);
            if (nsSet.isEmpty()) {
                continue;
            }
            String[] namespaces = nsSet.toArray(new String[0]);
            Arrays.sort(namespaces);
            for (String ns : namespaces) {
                byte[] bmBytes = layer == 0
                    ? vpack.getResource(true, ns, BIOME_MODIFIERS_PATH)
                    : vpack.getExtraDataLayerResource(layer, ns, BIOME_MODIFIERS_PATH);
                if (bmBytes != null) {
                    String src = layer == 0
                        ? "data/" + ns + "/" + BIOME_MODIFIERS_PATH
                        : "marrow_layers/" + layer + "/data/" + ns + "/" + BIOME_MODIFIERS_PATH;
                    if (VirtualPackV2.isLoaderNamespace(ns)) {
                        warn(diag, "WG_BMOD_INVALID", src + ": loader-only namespace '" + ns + "' is not allowed");
                        counts[4]++;
                    } else {
                        if (regOps == null) regOps = RegistryOps.create(JsonOps.INSTANCE, registries);
                        parseBiomeModifiersFile(
                            ns, layer, src, bmBytes, worldSeed, biomeReg, pfReg, entityReg, noiseReg,
                            regOps, cfg, ops, spawnOps, aquiferMasks, counts, diag);
                    }
                }
                if (layer == 0) {
                    byte[] srBytes = vpack.getResource(true, ns, STRUCTURE_REPALETTES_PATH);
                    if (srBytes != null) {
                        parseRepalettesFile(ns, srBytes, procReg, cfg, repalettes, counts, diag);
                    }
                }
            }
        }

        Set<Biome> modifiedBiomes = Collections.newSetFromMap(new IdentityHashMap<>());
        IdentityHashMap<BiomeGenerationSettings, List<HolderSet<PlacedFeature>>> featMap = new IdentityHashMap<>();
        IdentityHashMap<BiomeGenerationSettings, Set<PlacedFeature>> featSetMap = new IdentityHashMap<>();
        if (!ops.isEmpty() && biomeReg != null) {
            ops.sort(Comparator
                .comparingInt(FeatureOp::priority)
                .thenComparingInt(FeatureOp::layer)
                .thenComparing(FeatureOp::namespace)
                .thenComparingInt(FeatureOp::entryIndex));
            for (Biome biome : biomeReg) {
                BiomeGenerationSettings bgs = biome.getGenerationSettings();
                if (bgs == null || bgs == BiomeGenerationSettings.EMPTY || featMap.containsKey(bgs)) {
                    continue;
                }
                List<List<Holder<PlacedFeature>>> steps = null;
                boolean changed = false;
                for (FeatureOp op : ops) {
                    if (op.biomes != null && !op.biomes.contains(biome)) {
                        continue;
                    }
                    if (steps == null) {
                        steps = copySteps(bgs.features());
                    }
                    if (op.isReplace) {
                        int lo = op.step >= 0 ? op.step : 0;
                        int hi = op.step >= 0 ? op.step : steps.size() - 1;
                        for (int s = lo; s <= hi && s < steps.size(); s++) {
                            List<Holder<PlacedFeature>> list = steps.get(s);
                            for (int i = 0; i < list.size(); i++) {
                                if (samePlacedFeature(list.get(i), op.from)) {
                                    list.remove(i);
                                    int ins = 0;
                                    for (Holder<PlacedFeature> rep : op.to) {
                                        if (!containsPlacedFeature(list, rep)) {
                                            list.add(i + ins, rep);
                                            ins++;
                                        }
                                    }
                                    i += ins - 1;
                                    changed = true;
                                    counts[1]++;
                                }
                            }
                        }
                    } else {
                        while (steps.size() <= op.step) {
                            steps.add(new ArrayList<>());
                        }
                        List<Holder<PlacedFeature>> list = steps.get(op.step);
                        for (Holder<PlacedFeature> add : op.to) {
                            if (!containsPlacedFeature(list, add)) {
                                list.add(add);
                                changed = true;
                                counts[0]++;
                            }
                        }
                    }
                }
                if (changed && steps != null) {
                    ArrayList<HolderSet<PlacedFeature>> outSteps = new ArrayList<>(steps.size());
                    Set<PlacedFeature> flat = Collections.newSetFromMap(new IdentityHashMap<>());
                    for (List<Holder<PlacedFeature>> list : steps) {
                        outSteps.add(HolderSet.direct(List.copyOf(list)));
                        for (Holder<PlacedFeature> h : list) {
                            if (h.isBound()) flat.add(h.value());
                        }
                    }
                    featMap.put(bgs, Collections.unmodifiableList(outSteps));
                    featSetMap.put(bgs, Collections.unmodifiableSet(flat));
                    modifiedBiomes.add(biome);
                }
            }
        }

        IdentityHashMap<Biome, EnvironmentAttributeMap> attrMap =
            buildMergedBiomeAttributes(spawnOps, biomeReg, entityReg, modifiedBiomes, counts, diag);

        IdentityHashMap<NoiseGeneratorSettings, Optional<Aquifer.Config>> aqMap = new IdentityHashMap<>();
        for (Map.Entry<NoiseGeneratorSettings, List<DensityFunction>> e : aquiferMasks.entrySet()) {
            NoiseGeneratorSettings ngs = e.getKey();
            Optional<Aquifer.Config> baseOpt = ngs.aquifers();
            if (baseOpt.isEmpty()) continue;
            Aquifer.Config base = baseOpt.get();
            DensityFunction excl = base.exclusion();
            for (DensityFunction mask : e.getValue()) {
                excl = DensityFunctions.max(excl, mask);
            }
            Aquifer.Config wrapped = new Aquifer.Config(
                base.barrierNoise(),
                base.fluidLevelFloodednessNoise(),
                base.fluidLevelSpreadNoise(),
                base.lavaNoise(),
                excl,
                base.surfaceLevel()
            );
            aqMap.put(ngs, Optional.of(wrapped));
        }

        repalettes.sort(Comparator
            .comparingInt(RepaletteRule::priority)
            .thenComparing(RepaletteRule::namespace)
            .thenComparingInt(RepaletteRule::entryIndex));
        Snapshot snap = new Snapshot(featMap, featSetMap, attrMap, aqMap, repalettes.toArray(new RepaletteRule[0]));
        activeSnapshot = snap.isEmpty() ? null : snap;
        lastAppliedAccess = new WeakReference<>(registries);
        if (!featMap.isEmpty()) {
            Mc264BiomeRegions.bumpFeatureEpoch();
        }

        ApplyResult res = new ApplyResult(
            modifiedBiomes.size(), counts[0], counts[1], counts[5], counts[2], repalettes.size(), counts[3], counts[4]);
        if (diag != null && !snap.isEmpty()) {
            diag.info("WG_BIOME_MODIFIERS_APPLIED",
                "Applied biome_modifiers: biomes=" + res.biomesModified()
                    + " added=" + res.featuresAdded()
                    + " replaced=" + res.featuresReplaced()
                    + " spawns_added=" + res.spawnsAdded()
                    + " aquifer_exclusions=" + res.aquiferExclusions()
                    + " repalettes=" + res.structureRepalettes()
                    + " disabled=" + res.disabled()
                    + " skipped=" + res.skipped());
        }
        return res;
    }

    /**
     * {@code TAIL_FILTER_RETURN} hook for {@link Biome#getAttributes()}, returning the pre-merged
     * {@link EnvironmentAttributeMap} with additive {@code add_spawns} entries applied to
     * {@link EnvironmentAttributes#NATURAL_MOB_SPAWNS}. Zero allocation on the hot path.
     */
    public static EnvironmentAttributeMap filterBiomeAttributes(
        EnvironmentAttributeMap original,
        Biome self
    ) {
        Snapshot snap = activeSnapshot;
        if (snap == null || self == null || snap.biomeAttributes.isEmpty()) {
            return original;
        }
        EnvironmentAttributeMap ov = snap.biomeAttributes.get(self);
        return ov != null ? ov : original;
    }

    /** {@code TAIL_FILTER_RETURN} hook for {@link BiomeGenerationSettings#features()}. */
    public static List<HolderSet<PlacedFeature>> filterFeatures(
        List<HolderSet<PlacedFeature>> original,
        BiomeGenerationSettings self
    ) {
        Snapshot snap = activeSnapshot;
        if (snap == null || self == null || snap.features.isEmpty()) {
            return original;
        }
        List<HolderSet<PlacedFeature>> ov = snap.features.get(self);
        return ov != null ? ov : original;
    }

    /** {@code TAIL_FILTER_RETURN} hook for {@link BiomeGenerationSettings#hasFeature(PlacedFeature)}. */
    public static boolean filterHasFeature(boolean original, BiomeGenerationSettings self, PlacedFeature feature) {
        if (Mc264WorldgenRemovals.isCancelledForSettings(self, feature)) {
            return false;
        }
        Snapshot snap = activeSnapshot;
        if (snap == null || self == null || feature == null || snap.featureSets.isEmpty()) {
            return original;
        }
        Set<PlacedFeature> ov = snap.featureSets.get(self);
        return ov != null ? ov.contains(feature) : original;
    }

    /** {@code TAIL_FILTER_RETURN} hook for {@link NoiseGeneratorSettings#aquifers()}. */
    public static Optional<Aquifer.Config> filterAquifers(
        Optional<Aquifer.Config> original,
        NoiseGeneratorSettings self
    ) {
        Snapshot snap = activeSnapshot;
        if (snap == null || self == null || snap.aquifers.isEmpty()) {
            return original;
        }
        Optional<Aquifer.Config> ov = snap.aquifers.get(self);
        return ov != null ? ov : original;
    }

    /**
     * {@code REDIRECT_INVOKE} hook replacing {@link StructureTemplate#placeInWorld} inside
     * {@code TemplateStructurePiece.postProcess}, appending matching {@code structure_repalettes.json}
     * processors onto a copy of {@code settings}.
     */
    public static boolean placeTemplateWithRepalettes(
        StructureTemplate template,
        ServerLevelAccessor level,
        BlockPos pos,
        BlockPos pivot,
        StructurePlaceSettings settings,
        RandomSource random,
        int flags,
        String templateName
    ) {
        StructurePlaceSettings eff = applyRepalettes(settings, templateName);
        return template.placeInWorld(level, pos, pivot, eff, random, flags);
    }

    /** Returns a copy of {@code settings} with matching repalette processors appended, or {@code settings} unchanged. */
    static StructurePlaceSettings applyRepalettes(StructurePlaceSettings settings, String templateName) {
        Snapshot snap = activeSnapshot;
        if (snap == null || snap.repalettes.length == 0 || settings == null || templateName == null || templateName.isEmpty()) {
            return settings;
        }
        String norm = normalizeTemplateName(templateName);
        StructurePlaceSettings copy = null;
        for (RepaletteRule r : snap.repalettes) {
            if (!r.matches(norm)) continue;
            if (copy == null) copy = settings.copy();
            for (StructureProcessor p : r.processors) {
                copy.addProcessor(p);
            }
        }
        return copy != null ? copy : settings;
    }

    private static String normalizeTemplateName(String raw) {
        return raw.indexOf(':') >= 0 ? raw : "minecraft:" + raw;
    }

    /**
     * Resolves enabled config-gated {@code SERVER_DATA} overlay {@link PackResources} from all
     * mounted {@code data/<ns>/marrow_worldgen/data_overlays.json} manifests, ordered by
     * {@code (priority ASC, namespace ASC, id ASC)}.
     */
    public static List<PackResources> openEnabledDataOverlays(
        PackLocationInfo info,
        VirtualPackV2 vpack,
        Mc264WorldgenConfig config,
        HostDiagRing diag
    ) {
        if (info == null || vpack == null) {
            return List.of();
        }
        Set<String> nsSet = vpack.getNamespaces(true);
        if (nsSet.isEmpty()) {
            return List.of();
        }
        Mc264WorldgenConfig cfg = config != null ? config : Mc264WorldgenConfig.EMPTY;
        String[] namespaces = nsSet.toArray(new String[0]);
        Arrays.sort(namespaces);

        record OverlaySpec(int priority, String ownerNs, String id) {}
        ArrayList<OverlaySpec> specs = new ArrayList<>();
        for (String ns : namespaces) {
            byte[] bytes = vpack.getResource(true, ns, DATA_OVERLAYS_PATH);
            if (bytes == null) continue;
            String src = "data/" + ns + "/" + DATA_OVERLAYS_PATH;
            JsonObject root = parseRootObject(src, bytes, diag);
            if (root == null) continue;
            JsonElement arrEl = root.get("overlays");
            if (arrEl == null || !arrEl.isJsonArray()) {
                warn(diag, "WG_OVERLAY_JSON", src + ": missing 'overlays' array");
                continue;
            }
            JsonArray arr = arrEl.getAsJsonArray();
            for (int i = 0; i < arr.size() && i < MAX_ENTRIES_PER_FILE; i++) {
                if (!arr.get(i).isJsonObject()) continue;
                JsonObject obj = arr.get(i).getAsJsonObject();
                String id = Mc264WorldgenConfig.optStringField(obj, "id");
                if (!isValidOverlayId(id)) {
                    warn(diag, "WG_OVERLAY_INVALID", src + " overlays[" + i + "]: invalid overlay 'id'");
                    continue;
                }
                if (!cfg.isEnabled(obj, ns)) {
                    continue;
                }
                int prio = optInt(obj, "priority", 100);
                specs.add(new OverlaySpec(prio, ns, id));
            }
        }
        if (specs.isEmpty()) {
            return List.of();
        }
        specs.sort(Comparator
            .comparingInt(OverlaySpec::priority)
            .thenComparing(OverlaySpec::ownerNs)
            .thenComparing(OverlaySpec::id));
        ArrayList<PackResources> out = new ArrayList<>(specs.size());
        for (OverlaySpec sp : specs) {
            DataOverlayPackResources pr = DataOverlayPackResources.create(info, vpack, sp.ownerNs, sp.id);
            if (pr != null) {
                out.add(pr);
            }
        }
        return out;
    }

    private static boolean isValidOverlayId(String id) {
        if (id == null || id.isEmpty() || id.length() > 64 || id.contains("..") || id.startsWith(".")) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
            if (!ok) return false;
        }
        return true;
    }

    /** Lightweight {@code SERVER_DATA} overlay reading {@code data/<ownerNs>/marrow_worldgen/overlays/<id>/<targetNs>/<rel>}. */
    static final class DataOverlayPackResources extends AbstractPackMetadataResources implements PackResources {
        private final VirtualPackV2 vpack;
        private final String ownerNs;
        private final String rootPrefix;
        private final Map<String, List<String>> pathsByNs;
        private final Set<String> namespaces;

        private DataOverlayPackResources(
            PackLocationInfo info,
            VirtualPackV2 vpack,
            String ownerNs,
            String rootPrefix,
            Map<String, List<String>> pathsByNs
        ) {
            super(Objects.requireNonNull(info, "info"));
            this.vpack = vpack;
            this.ownerNs = ownerNs;
            this.rootPrefix = rootPrefix;
            this.pathsByNs = pathsByNs;
            this.namespaces = Collections.unmodifiableSet(new LinkedHashSet<>(pathsByNs.keySet()));
        }

        static DataOverlayPackResources create(PackLocationInfo info, VirtualPackV2 vpack, String ownerNs, String overlayId) {
            String pfx = OVERLAYS_DIR_PREFIX + overlayId + "/";
            List<String> raw = vpack.listPaths(true, ownerNs, OVERLAYS_DIR_PREFIX + overlayId);
            if (raw.isEmpty()) {
                return null;
            }
            LinkedHashMap<String, List<String>> byNs = new LinkedHashMap<>();
            for (String full : raw) {
                if (!full.startsWith(pfx) || !full.endsWith(".json")) continue;
                String rest = full.substring(pfx.length());
                int slash = rest.indexOf('/');
                if (slash <= 0 || slash + 1 >= rest.length()) continue;
                String targetNs = rest.substring(0, slash);
                String targetRel = rest.substring(slash + 1);
                if (Identifier.tryBuild(targetNs, targetRel) == null) continue;
                byte[] data = vpack.getResource(true, ownerNs, full);
                if (data == null) continue;
                String logicalKey = "data/" + targetNs + "/" + targetRel;
                if (!VirtualPackV2.isSafeVanillaServerData(logicalKey, data, HostAbi.MC_26_4_1)) continue;
                byNs.computeIfAbsent(targetNs, _ -> new ArrayList<>()).add(targetRel);
            }
            if (byNs.isEmpty()) {
                return null;
            }
            return new DataOverlayPackResources(info, vpack, ownerNs, pfx, byNs);
        }

        @Override
        public IoSupplier<InputStream> getRootResource(String... names) {
            return null;
        }

        @Override
        public IoSupplier<InputStream> getResource(PackType type, Identifier id) {
            if (type != PackType.SERVER_DATA || id == null) return null;
            List<String> list = pathsByNs.get(id.getNamespace());
            if (list == null || !list.contains(id.getPath())) return null;
            byte[] data = vpack.getResource(true, ownerNs, rootPrefix + id.getNamespace() + "/" + id.getPath());
            return data != null ? () -> new ByteArrayInputStream(data) : null;
        }

        @Override
        public void listResources(PackType type, String namespace, String prefix, ResourceOutput out) {
            if (type != PackType.SERVER_DATA || namespace == null || prefix == null || out == null) return;
            List<String> list = pathsByNs.get(namespace);
            if (list == null) return;
            String want = prefix.isEmpty() || prefix.endsWith("/") ? prefix : prefix + "/";
            for (String rel : list) {
                if (!want.isEmpty() && !rel.startsWith(want)) continue;
                Identifier id = Identifier.tryBuild(namespace, rel);
                if (id == null) continue;
                byte[] data = vpack.getResource(true, ownerNs, rootPrefix + namespace + "/" + rel);
                if (data != null) {
                    out.accept(id, () -> new ByteArrayInputStream(data));
                }
            }
        }

        @Override
        public Set<String> getNamespaces(PackType type) {
            return type == PackType.SERVER_DATA ? namespaces : Set.of();
        }

        @Override
        public void close() {}
    }

    private static void parseBiomeModifiersFile(
        String ns,
        int layer,
        String src,
        byte[] bytes,
        long worldSeed,
        Registry<Biome> biomeReg,
        Registry<PlacedFeature> pfReg,
        Registry<EntityType<?>> entityReg,
        Registry<NoiseGeneratorSettings> noiseReg,
        DynamicOps<JsonElement> regOps,
        Mc264WorldgenConfig cfg,
        List<FeatureOp> ops,
        List<SpawnOp> spawnOps,
        IdentityHashMap<NoiseGeneratorSettings, List<DensityFunction>> aquiferMasks,
        int[] counts,
        HostDiagRing diag
    ) {
        JsonObject root = parseRootObject(src, bytes, diag);
        if (root == null) {
            counts[4]++;
            return;
        }
        int seq = 0;
        JsonElement addEl = root.get("add_features");
        if (addEl != null && addEl.isJsonArray()) {
            JsonArray arr = addEl.getAsJsonArray();
            for (int i = 0; i < arr.size() && i < MAX_ENTRIES_PER_FILE; i++) {
                if (!arr.get(i).isJsonObject()) { counts[4]++; continue; }
                JsonObject obj = arr.get(i).getAsJsonObject();
                if (!cfg.isEnabled(obj, ns)) { counts[3]++; continue; }
                if (biomeReg == null || pfReg == null) { counts[4]++; continue; }
                boolean optional = Mc264WorldgenConfig.optBooleanField(obj, "optional", false);
                int step = parseStep(Mc264WorldgenConfig.optStringField(obj, "step"), false);
                if (step < 0) {
                    warn(diag, "WG_BMOD_INVALID", src + " add_features[" + i + "]: missing or invalid 'step'");
                    counts[4]++;
                    continue;
                }
                Set<Biome> biomes = resolveBiomes(obj.get("biomes"), biomeReg, src, "add_features[" + i + "]", optional, diag);
                if (biomes != null && biomes.isEmpty()) { counts[4]++; continue; }
                List<Holder<PlacedFeature>> feats = resolvePlacedFeatures(obj.get("features"), pfReg, src, "add_features[" + i + "]", optional, diag);
                if (feats.isEmpty()) { counts[4]++; continue; }
                ops.add(new FeatureOp(false, optInt(obj, "priority", 100), layer, ns, seq++, biomes, step, null, feats));
            }
        }
        JsonElement repEl = root.get("replace_features");
        if (repEl != null && repEl.isJsonArray()) {
            JsonArray arr = repEl.getAsJsonArray();
            for (int i = 0; i < arr.size() && i < MAX_ENTRIES_PER_FILE; i++) {
                if (!arr.get(i).isJsonObject()) { counts[4]++; continue; }
                JsonObject obj = arr.get(i).getAsJsonObject();
                if (!cfg.isEnabled(obj, ns)) { counts[3]++; continue; }
                if (biomeReg == null || pfReg == null) { counts[4]++; continue; }
                boolean optional = Mc264WorldgenConfig.optBooleanField(obj, "optional", false);
                String stepStr = Mc264WorldgenConfig.optStringField(obj, "step");
                int step = parseStep(stepStr, true);
                if (step == -2) {
                    warn(diag, "WG_BMOD_INVALID", src + " replace_features[" + i + "]: invalid 'step' '" + stepStr + "'");
                    counts[4]++;
                    continue;
                }
                Set<Biome> biomes = resolveBiomes(obj.get("biomes"), biomeReg, src, "replace_features[" + i + "]", optional, diag);
                if (biomes != null && biomes.isEmpty()) { counts[4]++; continue; }
                String fromStr = Mc264WorldgenConfig.optStringField(obj, "from");
                Holder<PlacedFeature> from = resolveOnePlacedFeature(fromStr, pfReg, src, "replace_features[" + i + "]", optional, diag);
                if (from == null) { counts[4]++; continue; }
                JsonElement toEl = obj.get("to");
                if (toEl == null) {
                    warn(diag, "WG_BMOD_INVALID", src + " replace_features[" + i + "]: missing 'to'");
                    counts[4]++;
                    continue;
                }
                List<Holder<PlacedFeature>> to = resolvePlacedFeatures(toEl, pfReg, src, "replace_features[" + i + "]", optional, diag);
                if (to.isEmpty() && !(toEl.isJsonArray() && toEl.getAsJsonArray().isEmpty())) {
                    counts[4]++;
                    continue;
                }
                ops.add(new FeatureOp(true, optInt(obj, "priority", 100), layer, ns, seq++, biomes, step, from, to));
            }
        }
        JsonElement spawnEl = root.get("add_spawns");
        if (spawnEl != null) {
            parseAddSpawns(ns, layer, src, root, spawnEl, biomeReg, entityReg, cfg, spawnOps, counts, diag);
        }
        JsonElement aqEl = root.get("aquifer_exclusions");
        if (aqEl != null && aqEl.isJsonArray()) {
            JsonArray arr = aqEl.getAsJsonArray();
            for (int i = 0; i < arr.size() && i < MAX_ENTRIES_PER_FILE; i++) {
                if (!arr.get(i).isJsonObject()) { counts[4]++; continue; }
                JsonObject obj = arr.get(i).getAsJsonObject();
                if (!cfg.isEnabled(obj, ns)) { counts[3]++; continue; }
                if (noiseReg == null) { counts[4]++; continue; }
                boolean optional = Mc264WorldgenConfig.optBooleanField(obj, "optional", false);
                String targetStr = Mc264WorldgenConfig.optStringField(obj, "target");
                Identifier targetId = Identifier.tryParse(targetStr != null ? targetStr : "minecraft:overworld");
                if (targetId == null) { counts[4]++; continue; }
                Optional<Holder.Reference<NoiseGeneratorSettings>> ngsOpt =
                    noiseReg.get(ResourceKey.create(Registries.NOISE_SETTINGS, targetId));
                if (ngsOpt.isEmpty() || !ngsOpt.get().isBound()) {
                    if (!optional) warn(diag, "WG_BMOD_MISSING", src + " aquifer_exclusions[" + i + "]: unknown noise_settings '" + targetId + "'");
                    counts[4]++;
                    continue;
                }
                DensityFunction mask = parseAquiferMask(obj, worldSeed, regOps, src, i, diag);
                if (mask == null) { counts[4]++; continue; }
                aquiferMasks.computeIfAbsent(ngsOpt.get().value(), _ -> new ArrayList<>()).add(mask);
                counts[2]++;
            }
        }
    }

    private static void parseAddSpawns(
        String ns,
        int layer,
        String src,
        JsonObject root,
        JsonElement spawnEl,
        Registry<Biome> biomeReg,
        Registry<EntityType<?>> entityReg,
        Mc264WorldgenConfig cfg,
        List<SpawnOp> spawnOps,
        int[] counts,
        HostDiagRing diag
    ) {
        for (String rootKey : root.keySet()) {
            if (VirtualPackV2.isLoaderNamespaced(rootKey)) {
                warn(diag, "WG_BMOD_INVALID",
                    src + ": root contains loader-namespaced key '" + rootKey + "'; skipping add_spawns");
                counts[4]++;
                return;
            }
        }
        if (!spawnEl.isJsonArray()) {
            warn(diag, "WG_BMOD_INVALID", src + ": 'add_spawns' must be a JSON array");
            counts[4]++;
            return;
        }
        JsonArray arr = spawnEl.getAsJsonArray();
        int limit = Math.min(arr.size(), MAX_ENTRIES_PER_FILE);
        if (arr.size() > MAX_ENTRIES_PER_FILE) {
            warn(diag, "WG_BMOD_INVALID",
                src + ": 'add_spawns' exceeds max entries (" + MAX_ENTRIES_PER_FILE + "); skipping excess");
            counts[4] += arr.size() - MAX_ENTRIES_PER_FILE;
        }
        int seq = 0;
        for (int i = 0; i < limit; i++) {
            String label = "add_spawns[" + i + "]";
            JsonElement item = arr.get(i);
            if (!item.isJsonObject()) {
                warn(diag, "WG_BMOD_INVALID", src + " " + label + ": expected JSON object");
                counts[4]++;
                continue;
            }
            JsonObject obj = item.getAsJsonObject();
            if (hasDisallowedKey(obj, ADD_SPAWNS_KEYS, src, label, diag)) {
                counts[4]++;
                continue;
            }
            if (obj.has("type")) {
                String modType = strictString(obj.get("type"));
                if (!ADD_SPAWNS_TYPE.equals(modType)) {
                    warn(diag, "WG_BMOD_INVALID",
                        src + " " + label + ": unsupported 'type' (expected '" + ADD_SPAWNS_TYPE + "')");
                    counts[4]++;
                    continue;
                }
            }
            if (!validateOptionalString(obj, "config_key", src, label, diag)
                || !validateOptionalBoolean(obj, "config_default", src, label, diag)
                || !validateOptionalBoolean(obj, "invert", src, label, diag)
                || !validateOptionalBoolean(obj, "optional", src, label, diag)) {
                counts[4]++;
                continue;
            }
            int priority = 100;
            if (obj.has("priority")) {
                Integer parsedPrio = parseStrictInt(obj.get("priority"));
                if (parsedPrio == null) {
                    warn(diag, "WG_BMOD_INVALID", src + " " + label + ": 'priority' must be a 32-bit integer");
                    counts[4]++;
                    continue;
                }
                priority = parsedPrio.intValue();
            }
            if (!cfg.isEnabled(obj, ns)) {
                counts[3]++;
                continue;
            }
            if (spawnOps.size() >= MAX_SPAWN_OPS_TOTAL) {
                warn(diag, "WG_BMOD_INVALID",
                    src + " " + label + ": exceeded total add_spawns limit (" + MAX_SPAWN_OPS_TOTAL + ")");
                counts[4]++;
                continue;
            }
            if (biomeReg == null || entityReg == null) {
                warn(diag, "WG_BMOD_INVALID", src + " " + label + ": biome or entity_type registry unavailable");
                counts[4]++;
                continue;
            }
            boolean optional = obj.has("optional") && obj.get("optional").getAsBoolean();
            String catRaw = strictString(obj.get("category"));
            MobCategory category = parseSpawnCategory(catRaw);
            if (category == null) {
                warn(diag, "WG_BMOD_INVALID",
                    src + " " + label + ": missing or invalid 'category' '" + catRaw + "'");
                counts[4]++;
                continue;
            }
            BiomeSelection inc = resolveSpawnBiomes(
                obj.get("biomes"), biomeReg, src, label, "biomes", false, true, optional, false, diag);
            if (!inc.valid()) {
                counts[4]++;
                continue;
            }
            BiomeSelection exc = BiomeSelection.EMPTY;
            if (obj.has("exclude_biomes")) {
                exc = resolveSpawnBiomes(
                    obj.get("exclude_biomes"), biomeReg, src, label, "exclude_biomes", true, false, optional, true, diag);
                if (!exc.valid()) {
                    counts[4]++;
                    continue;
                }
            }
            Set<Biome> included = inc.wildcard() ? null : inc.biomes();
            Set<Biome> excluded = exc.biomes();
            if (included != null) {
                if (!excluded.isEmpty()) {
                    included.removeAll(excluded);
                }
                if (included.isEmpty()) {
                    counts[4]++;
                    continue;
                }
            }
            JsonElement spawnersEl = obj.get("spawners");
            if (spawnersEl == null || !spawnersEl.isJsonArray()) {
                warn(diag, "WG_BMOD_INVALID", src + " " + label + ": 'spawners' must be a non-empty JSON array");
                counts[4]++;
                continue;
            }
            JsonArray spawnersArr = spawnersEl.getAsJsonArray();
            if (spawnersArr.isEmpty() || spawnersArr.size() > MAX_SPAWNERS_PER_ENTRY) {
                warn(diag, "WG_BMOD_INVALID",
                    src + " " + label + ": 'spawners' length must be in 1.." + MAX_SPAWNERS_PER_ENTRY);
                counts[4]++;
                continue;
            }
            ArrayList<Weighted<MobSpawnSettings.SpawnerData>> resolved = new ArrayList<>(spawnersArr.size());
            for (int j = 0; j < spawnersArr.size(); j++) {
                Weighted<MobSpawnSettings.SpawnerData> w = parseSpawnerEntry(
                    spawnersArr.get(j), entityReg, src, label + ".spawners[" + j + "]", optional, diag);
                if (w == null) {
                    counts[4]++;
                } else {
                    resolved.add(w);
                }
            }
            if (!resolved.isEmpty()) {
                spawnOps.add(new SpawnOp(priority, layer, ns, seq++, included, excluded, category, List.copyOf(resolved)));
            }
        }
    }

    private static Weighted<MobSpawnSettings.SpawnerData> parseSpawnerEntry(
        JsonElement el,
        Registry<EntityType<?>> entityReg,
        String src,
        String label,
        boolean optional,
        HostDiagRing diag
    ) {
        if (el == null || !el.isJsonObject()) {
            warn(diag, "WG_BMOD_INVALID", src + " " + label + ": expected JSON object");
            return null;
        }
        JsonObject sp = el.getAsJsonObject();
        if (hasDisallowedKey(sp, SPAWNER_KEYS, src, label, diag)) {
            return null;
        }
        String typeRaw = strictString(sp.get("type"));
        Identifier id = parseStrictNonLoaderId(typeRaw, src, label, "type", typeRaw, diag);
        if (id == null) {
            return null;
        }
        Integer weight = parseStrictInt(sp.get("weight"));
        if (weight == null || weight.intValue() < 1 || weight.intValue() > MAX_SPAWN_WEIGHT) {
            warn(diag, "WG_BMOD_INVALID",
                src + " " + label + ": 'weight' must be an integer in 1.." + MAX_SPAWN_WEIGHT);
            return null;
        }
        Integer minCount = parseStrictInt(sp.get("min_count"));
        if (minCount == null || minCount.intValue() < 1 || minCount.intValue() > MAX_SPAWN_GROUP_COUNT) {
            warn(diag, "WG_BMOD_INVALID",
                src + " " + label + ": 'min_count' must be an integer in 1.." + MAX_SPAWN_GROUP_COUNT);
            return null;
        }
        Integer maxCount = parseStrictInt(sp.get("max_count"));
        if (maxCount == null || maxCount.intValue() < minCount.intValue() || maxCount.intValue() > MAX_SPAWN_GROUP_COUNT) {
            warn(diag, "WG_BMOD_INVALID",
                src + " " + label + ": 'max_count' must be an integer in "
                    + minCount.intValue() + ".." + MAX_SPAWN_GROUP_COUNT);
            return null;
        }
        if (!entityReg.containsKey(id)) {
            if (!optional) {
                warn(diag, "WG_BMOD_MISSING", src + " " + label + ": unknown entity_type '" + id + "'");
            }
            return null;
        }
        Optional<Holder.Reference<EntityType<?>>> ref =
            entityReg.get(ResourceKey.create(Registries.ENTITY_TYPE, id));
        if (ref.isEmpty() || !ref.get().isBound()) {
            if (!optional) {
                warn(diag, "WG_BMOD_MISSING", src + " " + label + ": unbound entity_type '" + id + "'");
            }
            return null;
        }
        EntityType<?> entityType = ref.get().value();
        if (!isAllowedNaturalSpawnEntity(entityType)) {
            warn(diag, "WG_BMOD_INVALID",
                src + " " + label + ": entity_type '" + id + "' is not a summonable non-MISC mob");
            return null;
        }
        int min = minCount.intValue();
        int max = maxCount.intValue();
        IntProvider count = min == max ? ConstantInt.of(min) : UniformInt.of(min, max);
        return new Weighted<>(new MobSpawnSettings.SpawnerData(entityType, count), weight.intValue());
    }

    /**
     * Rejects players, operator/spawner minecarts, non-summonable entity types, and {@link MobCategory#MISC}
     * (whose {@link MobSpawnSettings.SpawnerData} constructor would otherwise silently coerce to {@code pig}).
     */
    static boolean isAllowedNaturalSpawnEntity(EntityType<?> type) {
        if (type == null || !type.canSummon()) {
            return false;
        }
        if (type == EntityTypes.PLAYER
            || type == EntityTypes.COMMAND_BLOCK_MINECART
            || type == EntityTypes.SPAWNER_MINECART) {
            return false;
        }
        MobCategory cat = type.getCategory();
        return cat != null && cat != MobCategory.MISC;
    }

    private static MobCategory parseSpawnCategory(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String lc = raw.toLowerCase(Locale.ROOT);
        for (MobCategory cat : MOB_CATEGORIES) {
            if (cat == MobCategory.MISC) {
                continue;
            }
            if (cat.getSerializedName().equals(lc) || cat.name().toLowerCase(Locale.ROOT).equals(lc)) {
                return cat;
            }
        }
        return null;
    }

    private static BiomeSelection resolveSpawnBiomes(
        JsonElement el,
        Registry<Biome> biomeReg,
        String src,
        String label,
        String field,
        boolean allowEmpty,
        boolean allowWildcard,
        boolean optional,
        boolean failClosedOnMissing,
        HostDiagRing diag
    ) {
        if (el == null || el.isJsonNull()) {
            warn(diag, "WG_BMOD_INVALID", src + " " + label + ": missing or null '" + field + "'");
            return BiomeSelection.INVALID;
        }
        List<String> specs;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            specs = List.of(el.getAsString());
        } else if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() > MAX_ENTRIES_PER_FILE) {
                warn(diag, "WG_BMOD_INVALID",
                    src + " " + label + ": '" + field + "' exceeds max entries (" + MAX_ENTRIES_PER_FILE + ")");
                return BiomeSelection.INVALID;
            }
            ArrayList<String> list = new ArrayList<>(arr.size());
            for (int k = 0; k < arr.size(); k++) {
                String s = strictString(arr.get(k));
                if (s == null) {
                    warn(diag, "WG_BMOD_INVALID",
                        src + " " + label + ": '" + field + "[" + k + "]' must be a string");
                    return BiomeSelection.INVALID;
                }
                list.add(s);
            }
            specs = list;
        } else {
            warn(diag, "WG_BMOD_INVALID",
                src + " " + label + ": '" + field + "' must be a string or array of strings");
            return BiomeSelection.INVALID;
        }
        if (specs.isEmpty()) {
            if (allowEmpty) {
                return BiomeSelection.EMPTY;
            }
            warn(diag, "WG_BMOD_INVALID", src + " " + label + ": '" + field + "' must not be empty");
            return BiomeSelection.INVALID;
        }
        boolean wildcard = false;
        Set<Biome> out = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String s : specs) {
            if (s.isEmpty()) {
                warn(diag, "WG_BMOD_INVALID", src + " " + label + ": empty selector in '" + field + "'");
                return BiomeSelection.INVALID;
            }
            if ("*".equals(s)) {
                if (!allowWildcard) {
                    warn(diag, "WG_BMOD_INVALID",
                        src + " " + label + ": wildcard '*' is not allowed in '" + field + "'");
                    return BiomeSelection.INVALID;
                }
                wildcard = true;
                continue;
            }
            boolean isTag = s.charAt(0) == '#';
            String rawId = isTag ? s.substring(1) : s;
            Identifier id = parseStrictNonLoaderId(rawId, src, label, field, s, diag);
            if (id == null) {
                return BiomeSelection.INVALID;
            }
            if (isTag) {
                Optional<HolderSet.Named<Biome>> tag = biomeReg.get(TagKey.create(Registries.BIOME, id));
                if (tag.isEmpty()) {
                    if (!optional) {
                        warn(diag, "WG_BMOD_MISSING",
                            src + " " + label + ": unknown biome tag '" + s + "' in '" + field + "'");
                    }
                    if (failClosedOnMissing || !optional) {
                        return BiomeSelection.INVALID;
                    }
                    continue;
                }
                for (Holder<Biome> h : tag.get()) {
                    if (h.isBound()) {
                        out.add(h.value());
                    }
                }
            } else {
                Optional<Holder.Reference<Biome>> ref = biomeReg.get(ResourceKey.create(Registries.BIOME, id));
                if (ref.isEmpty() || !ref.get().isBound()) {
                    if (!optional) {
                        warn(diag, "WG_BMOD_MISSING",
                            src + " " + label + ": unknown biome '" + s + "' in '" + field + "'");
                    }
                    if (failClosedOnMissing || !optional) {
                        return BiomeSelection.INVALID;
                    }
                    continue;
                }
                out.add(ref.get().value());
            }
        }
        return wildcard ? BiomeSelection.WILDCARD : new BiomeSelection(true, false, out);
    }

    private static IdentityHashMap<Biome, EnvironmentAttributeMap> buildMergedBiomeAttributes(
        List<SpawnOp> spawnOps,
        Registry<Biome> biomeReg,
        Registry<EntityType<?>> entityReg,
        Set<Biome> modifiedBiomes,
        int[] counts,
        HostDiagRing diag
    ) {
        IdentityHashMap<Biome, EnvironmentAttributeMap> attrMap = new IdentityHashMap<>();
        if (spawnOps.isEmpty() || biomeReg == null || entityReg == null) {
            return attrMap;
        }
        spawnOps.sort(Comparator
            .comparingInt(SpawnOp::priority)
            .thenComparingInt(SpawnOp::layer)
            .thenComparing(SpawnOp::namespace)
            .thenComparingInt(SpawnOp::entryIndex));
        AttributeModifier<MobSpawnSettings, MobSpawnSettings> overlayMod = MobSpawnSettingsModifier.overlay();
        AttributeModifier<MobSpawnSettings, MobSpawnSettings> overrideMod = AttributeModifier.override();
        for (Biome biome : biomeReg) {
            EnvironmentAttributeMap baseAttrs = biome.getAttributes();
            if (baseAttrs == null) {
                baseAttrs = EnvironmentAttributeMap.EMPTY;
            }
            EnumMap<MobCategory, List<Weighted<MobSpawnSettings.SpawnerData>>> mergedByCat = null;
            long[] catWeights = null;
            MobSpawnSettings baseSpawns = null;
            AttributeModifier<MobSpawnSettings, MobSpawnSettings> modifier = null;
            boolean changed = false;
            for (SpawnOp op : spawnOps) {
                if (!op.matches(biome)) {
                    continue;
                }
                if (mergedByCat == null) {
                    EnvironmentAttributeMap.Entry<MobSpawnSettings, ?> existing =
                        baseAttrs.get(EnvironmentAttributes.NATURAL_MOB_SPAWNS);
                    if (existing == null) {
                        baseSpawns = MobSpawnSettings.EMPTY;
                        modifier = overlayMod;
                    } else if (existing.argument() instanceof MobSpawnSettings mss
                        && existing.modifier() == overlayMod) {
                        baseSpawns = mss;
                        modifier = overlayMod;
                    } else if (existing.argument() instanceof MobSpawnSettings mss
                        && existing.modifier() == overrideMod) {
                        baseSpawns = mss;
                        modifier = overrideMod;
                    } else {
                        warn(diag, "WG_BMOD_INVALID",
                            "biome '" + biomeReg.getKey(biome)
                                + "' has unsupported natural_mob_spawns modifier; skipping add_spawns");
                        counts[4]++;
                        break;
                    }
                    mergedByCat = new EnumMap<>(MobCategory.class);
                    catWeights = new long[MOB_CATEGORIES.length];
                }
                MobCategory cat = op.category;
                List<Weighted<MobSpawnSettings.SpawnerData>> list = mergedByCat.get(cat);
                if (list == null) {
                    WeightedList<MobSpawnSettings.SpawnerData> orig = baseSpawns.getMobsInCategory(cat);
                    if (orig != null) {
                        List<Weighted<MobSpawnSettings.SpawnerData>> unwrapped = orig.unwrap();
                        list = new ArrayList<>(unwrapped.size() + op.spawners.size());
                        long sum = 0L;
                        for (Weighted<MobSpawnSettings.SpawnerData> w : unwrapped) {
                            list.add(w);
                            sum += w.weight();
                        }
                        catWeights[cat.ordinal()] = sum;
                    } else {
                        list = new ArrayList<>(op.spawners.size());
                    }
                    mergedByCat.put(cat, list);
                }
                for (Weighted<MobSpawnSettings.SpawnerData> add : op.spawners) {
                    if (list.contains(add)) {
                        continue;
                    }
                    if (list.size() >= MAX_SPAWNERS_PER_BIOME_CATEGORY) {
                        warn(diag, "WG_BMOD_INVALID",
                            "biome '" + biomeReg.getKey(biome) + "' category '" + cat.getSerializedName()
                                + "' reached max spawners (" + MAX_SPAWNERS_PER_BIOME_CATEGORY + "); skipping '"
                                + entityReg.getKey(add.value().type()) + "'");
                        counts[4]++;
                        continue;
                    }
                    long nextWeight = catWeights[cat.ordinal()] + add.weight();
                    if (nextWeight > Integer.MAX_VALUE) {
                        warn(diag, "WG_BMOD_INVALID",
                            "biome '" + biomeReg.getKey(biome) + "' category '" + cat.getSerializedName()
                                + "' total spawn weight exceeds " + Integer.MAX_VALUE + "; skipping '"
                                + entityReg.getKey(add.value().type()) + "'");
                        counts[4]++;
                        continue;
                    }
                    list.add(add);
                    catWeights[cat.ordinal()] = nextWeight;
                    changed = true;
                    counts[5]++;
                }
            }
            if (changed && mergedByCat != null && baseSpawns != null && modifier != null) {
                MobSpawnSettings.Builder sb = new MobSpawnSettings.Builder();
                for (MobCategory cat : MOB_CATEGORIES) {
                    WeightedList<MobSpawnSettings.SpawnerData> orig = baseSpawns.getMobsInCategory(cat);
                    List<Weighted<MobSpawnSettings.SpawnerData>> merged = mergedByCat.get(cat);
                    if (merged != null) {
                        if (orig != null || !merged.isEmpty()) {
                            sb.addAllSpawns(cat, WeightedList.of(merged));
                        }
                    } else if (orig != null) {
                        sb.addAllSpawns(cat, orig);
                    }
                }
                sb.addAllCosts(baseSpawns.allSpawnCosts());
                EnvironmentAttributeMap updated = EnvironmentAttributeMap.builder()
                    .putAll(baseAttrs)
                    .modify(EnvironmentAttributes.NATURAL_MOB_SPAWNS, modifier, sb.build())
                    .build();
                attrMap.put(biome, updated);
                modifiedBiomes.add(biome);
            }
        }
        return attrMap;
    }

    private static boolean hasDisallowedKey(
        JsonObject obj,
        Set<String> allowed,
        String src,
        String label,
        HostDiagRing diag
    ) {
        for (String key : obj.keySet()) {
            if (VirtualPackV2.isLoaderNamespaced(key)) {
                warn(diag, "WG_BMOD_INVALID",
                    src + " " + label + ": loader-namespaced key '" + key + "' is not allowed");
                return true;
            }
            if (!allowed.contains(key)) {
                warn(diag, "WG_BMOD_INVALID",
                    src + " " + label + ": unknown field '" + key + "'");
                return true;
            }
        }
        return false;
    }

    private static Identifier parseStrictNonLoaderId(
        String rawId,
        String src,
        String label,
        String field,
        String display,
        HostDiagRing diag
    ) {
        if (rawId == null || rawId.isEmpty()) {
            warn(diag, "WG_BMOD_INVALID", src + " " + label + ": missing or empty '" + field + "'");
            return null;
        }
        int colon = rawId.indexOf(':');
        if (colon == 0 || colon == rawId.length() - 1) {
            warn(diag, "WG_BMOD_INVALID", src + " " + label + ": invalid identifier '" + display + "' in '" + field + "'");
            return null;
        }
        Identifier id = Identifier.tryParse(rawId);
        if (id == null || id.getNamespace().isEmpty() || id.getPath().isEmpty()) {
            warn(diag, "WG_BMOD_INVALID", src + " " + label + ": invalid identifier '" + display + "' in '" + field + "'");
            return null;
        }
        if (VirtualPackV2.isLoaderNamespace(id.getNamespace())) {
            warn(diag, "WG_BMOD_INVALID",
                src + " " + label + ": loader-namespaced identifier '" + display + "' is not allowed in '" + field + "'");
            return null;
        }
        return id;
    }

    private static String strictString(JsonElement el) {
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            return null;
        }
        return el.getAsString();
    }

    private static boolean validateOptionalString(
        JsonObject obj, String key, String src, String label, HostDiagRing diag
    ) {
        if (!obj.has(key)) {
            return true;
        }
        if (strictString(obj.get(key)) == null) {
            warn(diag, "WG_BMOD_INVALID", src + " " + label + ": '" + key + "' must be a string");
            return false;
        }
        return true;
    }

    private static boolean validateOptionalBoolean(
        JsonObject obj, String key, String src, String label, HostDiagRing diag
    ) {
        if (!obj.has(key)) {
            return true;
        }
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            warn(diag, "WG_BMOD_INVALID", src + " " + label + ": '" + key + "' must be a boolean");
            return false;
        }
        return true;
    }

    private static Integer parseStrictInt(JsonElement el) {
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
            return null;
        }
        String raw = el.getAsString();
        if (raw == null || raw.isEmpty() || raw.length() > 11) {
            return null;
        }
        int start = raw.charAt(0) == '-' ? 1 : 0;
        if (start == raw.length()) {
            return null;
        }
        if (raw.length() > start + 1 && raw.charAt(start) == '0') {
            return null;
        }
        for (int i = start; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        try {
            return Integer.valueOf(Integer.parseInt(raw));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static DensityFunction parseAquiferMask(
        JsonObject obj,
        long worldSeed,
        DynamicOps<JsonElement> regOps,
        String src,
        int idx,
        HostDiagRing diag
    ) {
        JsonElement dfEl = obj.get("density_function");
        if (dfEl != null && !dfEl.isJsonNull()) {
            DataResult<DensityFunction> parsed = DensityFunction.CODEC.parse(regOps, dfEl);
            if (parsed.result().isPresent()) {
                return parsed.result().get();
            }
            warn(diag, "WG_BMOD_INVALID", src + " aquifer_exclusions[" + idx + "]: "
                + parsed.error().map(DataResult.Error::message).orElse("invalid density_function"));
            return null;
        }
        JsonElement crEl = obj.get("cell_range");
        if (crEl == null || !crEl.isJsonArray() || crEl.getAsJsonArray().size() != 2) {
            warn(diag, "WG_BMOD_INVALID", src + " aquifer_exclusions[" + idx + "]: requires 'density_function' or 'cell_range'");
            return null;
        }
        JsonElement cr0 = crEl.getAsJsonArray().get(0);
        JsonElement cr1 = crEl.getAsJsonArray().get(1);
        if (!cr0.isJsonPrimitive() || !cr0.getAsJsonPrimitive().isNumber()
            || !cr1.isJsonPrimitive() || !cr1.getAsJsonPrimitive().isNumber()) {
            warn(diag, "WG_BMOD_INVALID", src + " aquifer_exclusions[" + idx + "]: non-numeric 'cell_range'");
            return null;
        }
        double cMin = cr0.getAsDouble();
        double cMax = cr1.getAsDouble();
        if (!Double.isFinite(cMin) || !Double.isFinite(cMax) || cMin < 0.0 || cMax > 1.0 || cMin > cMax) {
            warn(diag, "WG_BMOD_INVALID", src + " aquifer_exclusions[" + idx + "]: invalid 'cell_range'");
            return null;
        }
        int minY = Integer.MIN_VALUE;
        int maxY = Integer.MAX_VALUE;
        JsonElement yEl = obj.get("y_range");
        if (yEl != null && yEl.isJsonArray() && yEl.getAsJsonArray().size() == 2) {
            JsonElement y0 = yEl.getAsJsonArray().get(0);
            JsonElement y1 = yEl.getAsJsonArray().get(1);
            if (!y0.isJsonPrimitive() || !y0.getAsJsonPrimitive().isNumber()
                || !y1.isJsonPrimitive() || !y1.getAsJsonPrimitive().isNumber()) {
                warn(diag, "WG_BMOD_INVALID", src + " aquifer_exclusions[" + idx + "]: non-numeric 'y_range'");
                return null;
            }
            minY = y0.getAsInt();
            maxY = y1.getAsInt();
            if (minY > maxY) {
                warn(diag, "WG_BMOD_INVALID", src + " aquifer_exclusions[" + idx + "]: invalid 'y_range'");
                return null;
            }
        }
        double cellSize = clamp(optDouble(obj, "cell_size", 500.0), 1.0, Mc264BiomeRegions.MAX_CELL_SIZE);
        double cellHeight = clamp(optDouble(obj, "cell_height", 0.0), 0.0, Mc264BiomeRegions.MAX_CELL_SIZE);
        double jitter = clamp(optDouble(obj, "jitter", Mc264BiomeRegions.DEFAULT_JITTER), 0.0, 1.0);
        double warp = clamp(optDouble(obj, "warp", 0.0), 0.0, 1.0);
        long salt = optLong(obj, "salt", 0L);
        return MarrowCellularDensityFunction.withSeed(
            worldSeed, cellSize, cellHeight, jitter, warp, salt, true, cMin, cMax, minY, maxY);
    }

    private static void parseRepalettesFile(
        String ns,
        byte[] bytes,
        Registry<StructureProcessorList> procReg,
        Mc264WorldgenConfig cfg,
        List<RepaletteRule> out,
        int[] counts,
        HostDiagRing diag
    ) {
        String src = "data/" + ns + "/" + STRUCTURE_REPALETTES_PATH;
        JsonObject root = parseRootObject(src, bytes, diag);
        if (root == null) { counts[4]++; return; }
        JsonElement arrEl = root.get("entries");
        if (arrEl == null || !arrEl.isJsonArray()) {
            warn(diag, "WG_REPAL_JSON", src + ": missing 'entries' array");
            counts[4]++;
            return;
        }
        JsonArray arr = arrEl.getAsJsonArray();
        for (int i = 0; i < arr.size() && i < MAX_ENTRIES_PER_FILE; i++) {
            if (!arr.get(i).isJsonObject()) { counts[4]++; continue; }
            JsonObject obj = arr.get(i).getAsJsonObject();
            if (!cfg.isEnabled(obj, ns)) { counts[3]++; continue; }
            boolean optional = Mc264WorldgenConfig.optBooleanField(obj, "optional", false);
            List<String> rawTemplates = parseStringList(obj.get("templates"));
            if (rawTemplates.isEmpty()) {
                warn(diag, "WG_REPAL_INVALID", src + " entries[" + i + "]: requires non-empty 'templates'");
                counts[4]++;
                continue;
            }
            ArrayList<String> exact = new ArrayList<>();
            ArrayList<String> pfx = new ArrayList<>();
            for (String t : rawTemplates) {
                String norm = normalizeTemplateName(t);
                if (norm.endsWith("*")) pfx.add(norm.substring(0, norm.length() - 1));
                else if (norm.endsWith("/")) pfx.add(norm);
                else exact.add(norm);
            }
            ArrayList<StructureProcessor> procs = new ArrayList<>();
            String plStr = Mc264WorldgenConfig.optStringField(obj, "processor_list");
            if (plStr != null && !plStr.isEmpty()) {
                Identifier plId = Identifier.tryParse(plStr);
                Optional<Holder.Reference<StructureProcessorList>> ref = (plId != null && procReg != null)
                    ? procReg.get(ResourceKey.create(Registries.PROCESSOR_LIST, plId))
                    : Optional.empty();
                if (ref.isEmpty() || !ref.get().isBound()) {
                    if (!optional) warn(diag, "WG_REPAL_MISSING", src + " entries[" + i + "]: unknown processor_list '" + plStr + "'");
                } else {
                    procs.addAll(ref.get().value().list());
                }
            }
            JsonElement repEl = obj.get("replacements");
            if (repEl != null && repEl.isJsonObject()) {
                LinkedHashMap<Identifier, Identifier> map = new LinkedHashMap<>();
                for (Map.Entry<String, JsonElement> e : repEl.getAsJsonObject().entrySet()) {
                    if (!e.getValue().isJsonPrimitive() || !e.getValue().getAsJsonPrimitive().isString()) continue;
                    Identifier k = Identifier.tryParse(e.getKey());
                    Identifier v = Identifier.tryParse(e.getValue().getAsString());
                    if (k != null && v != null) map.put(k, v);
                }
                if (!map.isEmpty()) {
                    List<String> biomes = parseStringList(obj.get("biomes"));
                    boolean preserve = Mc264WorldgenConfig.optBooleanField(obj, "preserve_properties", true);
                    procs.add(new BiomeBlockSwapProcessor(biomes, map, preserve, "", true, false));
                }
            }
            if (procs.isEmpty()) { counts[4]++; continue; }
            out.add(new RepaletteRule(optInt(obj, "priority", 100), ns, i, List.copyOf(exact), List.copyOf(pfx), List.copyOf(procs)));
        }
    }

    private static List<List<Holder<PlacedFeature>>> copySteps(List<HolderSet<PlacedFeature>> base) {
        ArrayList<List<Holder<PlacedFeature>>> out = new ArrayList<>(Math.max(base.size(), STEP_COUNT));
        for (HolderSet<PlacedFeature> hs : base) {
            ArrayList<Holder<PlacedFeature>> list = new ArrayList<>(hs.size());
            for (Holder<PlacedFeature> h : hs) {
                list.add(h);
            }
            out.add(list);
        }
        return out;
    }

    private static boolean samePlacedFeature(Holder<PlacedFeature> a, Holder<PlacedFeature> b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        Optional<ResourceKey<PlacedFeature>> ka = a.unwrapKey();
        Optional<ResourceKey<PlacedFeature>> kb = b.unwrapKey();
        if (ka.isPresent() && kb.isPresent()) return ka.get().equals(kb.get());
        return a.isBound() && b.isBound() && a.value() == b.value();
    }

    private static boolean containsPlacedFeature(List<Holder<PlacedFeature>> list, Holder<PlacedFeature> target) {
        for (Holder<PlacedFeature> h : list) {
            if (samePlacedFeature(h, target)) return true;
        }
        return false;
    }

    private static int parseStep(String raw, boolean allowOmitted) {
        if (raw == null || raw.isEmpty()) {
            return allowOmitted ? -1 : -2;
        }
        String lc = raw.toLowerCase(Locale.ROOT);
        for (GenerationStep.Decoration d : GenerationStep.Decoration.values()) {
            if (d.getSerializedName().equals(lc) || d.name().toLowerCase(Locale.ROOT).equals(lc)) {
                return d.ordinal();
            }
        }
        return -2;
    }

    private static Set<Biome> resolveBiomes(
        JsonElement el,
        Registry<Biome> biomeReg,
        String src,
        String label,
        boolean optional,
        HostDiagRing diag
    ) {
        List<String> specs = parseStringList(el);
        if (specs.contains("*")) {
            return null;
        }
        Set<Biome> out = Collections.newSetFromMap(new IdentityHashMap<>());
        for (String s : specs) {
            if (s.isEmpty()) continue;
            if (s.charAt(0) == '#') {
                Identifier id = Identifier.tryParse(s.substring(1));
                if (id == null) continue;
                Optional<HolderSet.Named<Biome>> tag = biomeReg.get(TagKey.create(Registries.BIOME, id));
                if (tag.isEmpty()) {
                    if (!optional) warn(diag, "WG_BMOD_MISSING", src + " " + label + ": unknown biome tag '" + s + "'");
                    continue;
                }
                for (Holder<Biome> h : tag.get()) {
                    if (h.isBound()) out.add(h.value());
                }
            } else {
                Identifier id = Identifier.tryParse(s);
                if (id == null) continue;
                Optional<Holder.Reference<Biome>> ref = biomeReg.get(ResourceKey.create(Registries.BIOME, id));
                if (ref.isEmpty() || !ref.get().isBound()) {
                    if (!optional) warn(diag, "WG_BMOD_MISSING", src + " " + label + ": unknown biome '" + s + "'");
                    continue;
                }
                out.add(ref.get().value());
            }
        }
        return out;
    }

    private static List<Holder<PlacedFeature>> resolvePlacedFeatures(
        JsonElement el,
        Registry<PlacedFeature> pfReg,
        String src,
        String label,
        boolean optional,
        HostDiagRing diag
    ) {
        List<String> specs = parseStringList(el);
        if (specs.isEmpty()) return List.of();
        ArrayList<Holder<PlacedFeature>> out = new ArrayList<>(specs.size());
        for (String s : specs) {
            Holder<PlacedFeature> h = resolveOnePlacedFeature(s, pfReg, src, label, optional, diag);
            if (h != null) out.add(h);
        }
        return out;
    }

    private static Holder<PlacedFeature> resolveOnePlacedFeature(
        String raw,
        Registry<PlacedFeature> pfReg,
        String src,
        String label,
        boolean optional,
        HostDiagRing diag
    ) {
        Identifier id = raw != null ? Identifier.tryParse(raw) : null;
        if (id == null) {
            warn(diag, "WG_BMOD_INVALID", src + " " + label + ": invalid placed_feature '" + raw + "'");
            return null;
        }
        Optional<Holder.Reference<PlacedFeature>> ref = pfReg.get(ResourceKey.create(Registries.PLACED_FEATURE, id));
        if (ref.isEmpty() || !ref.get().isBound()) {
            if (!optional) warn(diag, "WG_BMOD_MISSING", src + " " + label + ": unknown placed_feature '" + id + "'");
            return null;
        }
        return ref.get();
    }

    private static JsonObject parseRootObject(String src, byte[] bytes, HostDiagRing diag) {
        if (bytes.length > MAX_MODIFIER_FILE_BYTES) {
            warn(diag, "WG_BMOD_JSON", src + ": exceeds max size (" + MAX_MODIFIER_FILE_BYTES + " bytes)");
            return null;
        }
        try {
            JsonElement el = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8));
            if (!el.isJsonObject() || exceedsDepth(el, 0)) {
                warn(diag, "WG_BMOD_JSON", src + ": expected root JSON object within depth " + MAX_JSON_DEPTH);
                return null;
            }
            return el.getAsJsonObject();
        } catch (JsonParseException e) {
            warn(diag, "WG_BMOD_JSON", src + ": malformed JSON: " + e.getMessage());
            return null;
        }
    }

    private static List<String> parseStringList(JsonElement el) {
        if (el == null || el.isJsonNull()) return List.of();
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) return List.of(el.getAsString());
        if (!el.isJsonArray()) return List.of();
        JsonArray arr = el.getAsJsonArray();
        ArrayList<String> out = new ArrayList<>(arr.size());
        for (JsonElement item : arr) {
            if (item.isJsonPrimitive() && item.getAsJsonPrimitive().isString()) out.add(item.getAsString());
        }
        return out;
    }

    private static int optInt(JsonObject obj, String key, int def) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return def;
        try { return el.getAsInt(); } catch (NumberFormatException e) { return def; }
    }

    private static long optLong(JsonObject obj, String key, long def) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return def;
        try { return el.getAsLong(); } catch (NumberFormatException e) { return def; }
    }

    private static double optDouble(JsonObject obj, String key, double def) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) return def;
        try {
            double d = el.getAsDouble();
            return Double.isFinite(d) ? d : def;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    private static boolean exceedsDepth(JsonElement el, int depth) {
        if (depth > MAX_JSON_DEPTH) return true;
        if (el.isJsonObject()) {
            for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                if (exceedsDepth(e.getValue(), depth + 1)) return true;
            }
        } else if (el.isJsonArray()) {
            for (JsonElement c : el.getAsJsonArray()) {
                if (exceedsDepth(c, depth + 1)) return true;
            }
        }
        return false;
    }

    private static void warn(HostDiagRing diag, String code, String msg) {
        if (diag != null) diag.warn(code, msg);
    }
}