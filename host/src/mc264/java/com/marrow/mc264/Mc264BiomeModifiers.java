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
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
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
 * Composable, config-gated biome feature modifiers, {@link Aquifer.Config} exclusions,
 * {@code marrow:biome_block_swap} structure repalettes, and config-gated {@code SERVER_DATA}
 * overlays under {@code data/<ns>/marrow_worldgen/}.
 *
 * <ul>
 *   <li>{@code biome_modifiers.json}: {@code add_features}, {@code replace_features}, and
 *       {@code aquifer_exclusions} (wraps {@link Aquifer.Config#exclusion()} with
 *       {@link DensityFunctions#max}).</li>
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
    /** Maximum entries per array inside one modifier file. */
    public static final int MAX_ENTRIES_PER_FILE = 4096;

    private static final int MAX_JSON_DEPTH = 48;
    private static final int STEP_COUNT = GenerationStep.Decoration.values().length;

    /** Summary of biome modifiers, aquifer exclusions, and structure repalettes applied. */
    public record ApplyResult(
        int biomesModified,
        int featuresAdded,
        int featuresReplaced,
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
        String namespace,
        int entryIndex,
        Set<Biome> biomes, // null = wildcard
        int step, // -1 = all steps (replace only)
        Holder<PlacedFeature> from,
        List<Holder<PlacedFeature>> to
    ) {}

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
        IdentityHashMap<NoiseGeneratorSettings, Optional<Aquifer.Config>> aquifers,
        RepaletteRule[] repalettes
    ) {
        boolean isEmpty() {
            return features.isEmpty() && aquifers.isEmpty() && repalettes.length == 0;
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
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0);
        }
        if (lastAppliedAccess.get() == registries) {
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0);
        }
        activeSnapshot = null;
        Mc264WorldgenConfig cfg = config != null ? config : Mc264WorldgenConfig.EMPTY;

        Set<String> nsSet = vpack.getNamespaces(true);
        if (nsSet.isEmpty()) {
            lastAppliedAccess = new WeakReference<>(registries);
            return new ApplyResult(0, 0, 0, 0, 0, 0, 0);
        }
        String[] namespaces = nsSet.toArray(new String[0]);
        Arrays.sort(namespaces);

        Registry<Biome> biomeReg = registries.lookup(Registries.BIOME).orElse(null);
        Registry<PlacedFeature> pfReg = registries.lookup(Registries.PLACED_FEATURE).orElse(null);
        Registry<NoiseGeneratorSettings> noiseReg = registries.lookup(Registries.NOISE_SETTINGS).orElse(null);
        Registry<StructureProcessorList> procReg = registries.lookup(Registries.PROCESSOR_LIST).orElse(null);

        ArrayList<FeatureOp> ops = new ArrayList<>();
        IdentityHashMap<NoiseGeneratorSettings, List<DensityFunction>> aquiferMasks = new IdentityHashMap<>();
        ArrayList<RepaletteRule> repalettes = new ArrayList<>();
        int[] counts = new int[5]; // [0]=added, [1]=replaced, [2]=aquifer, [3]=disabled, [4]=skipped
        DynamicOps<JsonElement> regOps = null;

        for (String ns : namespaces) {
            byte[] bmBytes = vpack.getResource(true, ns, BIOME_MODIFIERS_PATH);
            if (bmBytes != null) {
                if (regOps == null) regOps = RegistryOps.create(JsonOps.INSTANCE, registries);
                parseBiomeModifiersFile(ns, bmBytes, worldSeed, biomeReg, pfReg, noiseReg, regOps, cfg, ops, aquiferMasks, counts, diag);
            }
            byte[] srBytes = vpack.getResource(true, ns, STRUCTURE_REPALETTES_PATH);
            if (srBytes != null) {
                parseRepalettesFile(ns, srBytes, procReg, cfg, repalettes, counts, diag);
            }
        }

        IdentityHashMap<BiomeGenerationSettings, List<HolderSet<PlacedFeature>>> featMap = new IdentityHashMap<>();
        IdentityHashMap<BiomeGenerationSettings, Set<PlacedFeature>> featSetMap = new IdentityHashMap<>();
        if (!ops.isEmpty() && biomeReg != null) {
            ops.sort(Comparator
                .comparingInt(FeatureOp::priority)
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
                }
            }
        }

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
        Snapshot snap = new Snapshot(featMap, featSetMap, aqMap, repalettes.toArray(new RepaletteRule[0]));
        activeSnapshot = snap.isEmpty() ? null : snap;
        lastAppliedAccess = new WeakReference<>(registries);
        if (!featMap.isEmpty()) {
            Mc264BiomeRegions.bumpFeatureEpoch();
        }

        ApplyResult res = new ApplyResult(
            featMap.size(), counts[0], counts[1], counts[2], repalettes.size(), counts[3], counts[4]);
        if (diag != null && !snap.isEmpty()) {
            diag.info("WG_BIOME_MODIFIERS_APPLIED",
                "Applied biome_modifiers: biomes=" + res.biomesModified()
                    + " added=" + res.featuresAdded()
                    + " replaced=" + res.featuresReplaced()
                    + " aquifer_exclusions=" + res.aquiferExclusions()
                    + " repalettes=" + res.structureRepalettes()
                    + " disabled=" + res.disabled()
                    + " skipped=" + res.skipped());
        }
        return res;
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
        byte[] bytes,
        long worldSeed,
        Registry<Biome> biomeReg,
        Registry<PlacedFeature> pfReg,
        Registry<NoiseGeneratorSettings> noiseReg,
        DynamicOps<JsonElement> regOps,
        Mc264WorldgenConfig cfg,
        List<FeatureOp> ops,
        IdentityHashMap<NoiseGeneratorSettings, List<DensityFunction>> aquiferMasks,
        int[] counts,
        HostDiagRing diag
    ) {
        String src = "data/" + ns + "/" + BIOME_MODIFIERS_PATH;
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
                ops.add(new FeatureOp(false, optInt(obj, "priority", 100), ns, seq++, biomes, step, null, feats));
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
                ops.add(new FeatureOp(true, optInt(obj, "priority", 100), ns, seq++, biomes, step, from, to));
            }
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