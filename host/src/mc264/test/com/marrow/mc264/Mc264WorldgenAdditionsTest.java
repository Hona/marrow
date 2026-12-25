package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JavaOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.RegistrySynchronization;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.util.Interval;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.densityfunction.DensityBuffer;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunction;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctionCompiler;
import net.minecraft.world.level.levelgen.densityfunction.DensityFunctions;
import net.minecraft.world.level.levelgen.densityfunction.DensitySampler;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.DfRewriteRule;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.pools.EmptyPoolElement;
import net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.RuleProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessorList;

/**
 * Direct-typed Minecraft {@code 26.4.1} unit tests for {@link Mc264WorldgenAdditions}.
 *
 * <p>Skips cleanly on a compile-only {@code MARROW_MC264_CP}; pass {@code MARROW_MC264_RUNTIME_CP}
 * to execute against real {@link Bootstrap} registries.
 */
public final class Mc264WorldgenAdditionsTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private Mc264WorldgenAdditionsTest() {}

    private static boolean hasRuntimeDeps() {
        ClassLoader cl = Mc264WorldgenAdditionsTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) {
        if (!hasRuntimeDeps()) {
            System.out.println(
                "[Mc264WorldgenAdditionsTest] SKIPPED: compile-only MARROW_MC264_CP (set MARROW_MC264_RUNTIME_CP for Bootstrap)"
            );
            return;
        }
        int passed = Runner.runAll();
        System.out.println("[Mc264WorldgenAdditionsTest] PASS (" + passed + " checks)");
    }

    private static final class Runner {
        private static int checks;

        private Runner() {}

        private static void check(boolean cond, String msg) {
            checks++;
            if (!cond) {
                throw new AssertionError("FAIL: " + msg);
            }
        }

        static int runAll() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            try {
                testMultiModPoolAndProcessorAdditions();
                testGroupCapFilteringFixedZeroAndRanged();
                testExtraDataLayerConfiguredFeatureRemap();
                testGridDensityFunctionSamplingAndRange();
                testGridDensityFunctionValidationErrors();
                testGridDensityFunctionCompression();
            } catch (IOException e) {
                throw new AssertionError("Unexpected IOException", e);
            } finally {
                Mc264WorldgenAdditions.reset();
            }
            return checks;
        }

        private static void testMultiModPoolAndProcessorAdditions() {
            Mc264WorldgenAdditions.reset();
            MappedRegistry<StructureProcessorList> procReg =
                new MappedRegistry<>(Registries.PROCESSOR_LIST, Lifecycle.stable());
            StructureProcessorList emptyProc = new StructureProcessorList(List.of());
            StructureProcessorList farmPlains = new StructureProcessorList(List.of(new RuleProcessor(List.of())));
            procReg.register(
                ResourceKey.create(Registries.PROCESSOR_LIST, Identifier.parse("minecraft:empty")),
                emptyProc, RegistrationInfo.BUILT_IN);
            procReg.register(
                ResourceKey.create(Registries.PROCESSOR_LIST, Identifier.parse("minecraft:farm_plains")),
                farmPlains, RegistrationInfo.BUILT_IN);

            MappedRegistry<StructureTemplatePool> poolReg =
                new MappedRegistry<>(Registries.TEMPLATE_POOL, Lifecycle.stable());
            StructureTemplatePool emptyPool = new StructureTemplatePool(Holder.direct(null), List.of());
            Holder.Reference<StructureTemplatePool> emptyHolder = poolReg.register(
                ResourceKey.create(Registries.TEMPLATE_POOL, Identifier.parse("minecraft:empty")),
                emptyPool, RegistrationInfo.BUILT_IN);
            StructurePoolElement baseHouse = StructurePoolElement.single("minecraft:village/plains/houses/plains_small_house_1")
                .apply(StructureTemplatePool.Projection.RIGID);
            // Immutable List.of(...) mirrors Codec.listOf() output in live RegistryDataLoader.
            StructureTemplatePool plainsHouses = new StructureTemplatePool(
                emptyHolder, List.of(Pair.of(baseHouse, Integer.valueOf(3))));
            poolReg.register(
                ResourceKey.create(Registries.TEMPLATE_POOL, Identifier.parse("minecraft:village/plains/houses")),
                plainsHouses, RegistrationInfo.BUILT_IN);

            List<Registry<?>> allRegs = new ArrayList<>();
            for (Registry<?> r : BuiltInRegistries.REGISTRY) {
                allRegs.add(r);
            }
            procReg.freeze();
            poolReg.freeze();
            allRegs.add(procReg);
            allRegs.add(poolReg);
            RegistryAccess access = new RegistryAccess.ImmutableRegistryAccess(allRegs);

            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountSingle(vp, 0, "data/farmersdelight/marrow_worldgen/pool_additions.json",
                "{\"entries\":["
                    + "{\"pool\":\"minecraft:village/plains/houses\","
                    + "\"location\":\"farmersdelight:village/houses/plains_compost_pile\","
                    + "\"weight\":2,\"projection\":\"rigid\"},"
                    + "{\"pool\":\"other:missing_pool\",\"location\":\"farmersdelight:x\",\"weight\":1,\"optional\":true},"
                    + "{\"pool\":\"minecraft:village/plains/houses\",\"location\":\"farmersdelight:bad_w\",\"weight\":0},"
                    + "{\"pool\":\"minecraft:village/plains/houses\",\"location\":\"farmersdelight:bad_nf\",\"weight\":1,\"neoforge:conditions\":[]}"
                    + "]}");
            mountSingle(vp, 1, "data/fwaystones/marrow_worldgen/pool_additions.json",
                "{\"entries\":["
                    + "{\"pool\":\"minecraft:village/plains/houses\","
                    + "\"location\":\"fwaystones:village_waystone_a\","
                    + "\"weight\":2,\"projection\":\"terrain_matching\","
                    + "\"group\":\"fwaystones:village_waystone\",\"min_per_structure\":1,\"max_per_structure\":1},"
                    + "{\"pool\":\"minecraft:village/plains/houses\","
                    + "\"location\":\"fwaystones:village_waystone_b\","
                    + "\"weight\":1,\"element_type\":\"legacy_single\","
                    + "\"group\":\"fwaystones:village_waystone\",\"min_per_structure\":1,\"max_per_structure\":1}"
                    + "]}");
            mountSingle(vp, 2, "data/farmersdelight/marrow_worldgen/processor_additions.json",
                "{\"entries\":["
                    + "{\"target\":\"minecraft:farm_plains\",\"processors\":[{"
                    + "\"processor_type\":\"minecraft:rule\",\"rules\":[{"
                    + "\"input_predicate\":{\"predicate_type\":\"minecraft:random_block_match\",\"block\":\"minecraft:wheat\",\"probability\":0.1},"
                    + "\"location_predicate\":{\"predicate_type\":\"minecraft:always_true\"},"
                    + "\"output_state\":\"minecraft:carrots\""
                    + "}]}]},"
                    + "{\"target\":\"minecraft:farm_plains\",\"processors\":[{\"processor_type\":\"mymod:evil\"}]}"
                    + "]}");

            HostDiagRing diag = new HostDiagRing();
            Mc264WorldgenAdditions.ApplyResult res = Mc264WorldgenAdditions.apply(access, vp, diag);
            check(res.poolEntriesAdded() == 3, "3 valid pool entries added (got " + res.poolEntriesAdded() + ")");
            check(res.processorsAdded() == 1, "1 valid processor added (got " + res.processorsAdded() + ")");
            check(res.cappedGroups() == 1, "1 capped group registered (got " + res.cappedGroups() + ")");
            check(res.skipped() == 4, "4 invalid/optional-missing entries skipped (got " + res.skipped() + ")");
            check(plainsHouses.size() == 3 + 2 + 2 + 1, "pool size expanded to 8 (got " + plainsHouses.size() + ")");

            // Idempotent on repeat apply for the same RegistryAccess.
            Mc264WorldgenAdditions.ApplyResult repeat = Mc264WorldgenAdditions.apply(access, vp, diag);
            check(repeat.poolEntriesAdded() == 0 && plainsHouses.size() == 8, "repeat apply is idempotent");

            // Return filters expose augmented rawTemplates and processor list without mutating List.of().
            List<Pair<StructurePoolElement, Integer>> raw =
                Mc264WorldgenAdditions.filterRawTemplates(plainsHouses.getTemplates(), plainsHouses);
            check(raw.size() == 4, "filterRawTemplates has 1 base + 3 added (got " + raw.size() + ")");
            check(((SinglePoolElement) raw.get(1).getFirst()).getTemplateLocation().toString()
                .equals("farmersdelight:village/houses/plains_compost_pile"), "sorted namespace order: farmersdelight first");
            check(raw.get(2).getFirst().getProjection() == StructureTemplatePool.Projection.TERRAIN_MATCHING,
                "terrain_matching projection preserved");

            List<StructureProcessor> procs =
                Mc264WorldgenAdditions.filterProcessorList(farmPlains.list(), farmPlains);
            check(procs.size() == 2, "filterProcessorList has 1 base + 1 added (got " + procs.size() + ")");
            check(procs.get(1) instanceof RuleProcessor, "added processor is a real RuleProcessor");

            // Placing waystone_a caps BOTH waystone_a and waystone_b (shared group, max=1) while keeping compost pile.
            StructurePoolElement waystoneA = raw.get(2).getFirst();
            StructurePoolElement waystoneB = raw.get(3).getFirst();
            StructurePoolElement compost = raw.get(1).getFirst();
            List<PoolElementStructurePiece> pieces = new ArrayList<>();
            RandomSource rng = RandomSource.create(42L);
            List<StructurePoolElement> beforePlace = Mc264WorldgenAdditions.getShuffledTemplates(plainsHouses, rng, pieces);
            check(beforePlace.size() == 8 && beforePlace.contains(waystoneA) && beforePlace.contains(waystoneB),
                "before placing waystone, both variants remain eligible");

            pieces.add(makePiece(waystoneA));
            List<StructurePoolElement> afterPlace = Mc264WorldgenAdditions.getShuffledTemplates(plainsHouses, rng, pieces);
            check(afterPlace.size() == 5, "after placing 1 waystone, 3 waystone slots filtered out (got " + afterPlace.size() + ")");
            check(!afterPlace.contains(waystoneA) && !afterPlace.contains(waystoneB), "shared group blocks both variants");
            check(afterPlace.contains(compost) && afterPlace.contains(baseHouse), "uncapped pieces remain");

            // appendPoolElement rejects invalid weights.
            check(!Mc264WorldgenAdditions.appendPoolElement(plainsHouses, EmptyPoolElement.INSTANCE, 0), "weight 0 rejected");
            check(!Mc264WorldgenAdditions.appendPoolElement(plainsHouses, EmptyPoolElement.INSTANCE, 151), "weight 151 rejected");

            // reset() clears overrides cleanly.
            Mc264WorldgenAdditions.reset();
            check(Mc264WorldgenAdditions.filterProcessorList(farmPlains.list(), farmPlains).size() == 1,
                "reset clears processor overrides");
            check(Mc264WorldgenAdditions.filterRawTemplates(plainsHouses.getTemplates(), plainsHouses).size() == 1,
                "reset clears raw template overrides");
        }

        private static void testGroupCapFilteringFixedZeroAndRanged() {
            StructurePoolElement zeroEl = StructurePoolElement.single("demo:disabled")
                .apply(StructureTemplatePool.Projection.RIGID);
            StructurePoolElement rangedEl = StructurePoolElement.single("demo:ranged")
                .apply(StructureTemplatePool.Projection.RIGID);
            StructurePoolElement plainEl = StructurePoolElement.single("demo:plain")
                .apply(StructureTemplatePool.Projection.RIGID);

            IdentityHashMap<StructurePoolElement, Mc264WorldgenAdditions.GroupCap> groups = new IdentityHashMap<>();
            groups.put(zeroEl, new Mc264WorldgenAdditions.GroupCap("demo:zero", 0, 0));
            groups.put(rangedEl, new Mc264WorldgenAdditions.GroupCap("demo:ranged", 1, 2));
            Mc264WorldgenAdditions.installSnapshotForTest(null, null, groups);

            List<StructurePoolElement> candidates = List.of(plainEl, zeroEl, rangedEl);
            List<PoolElementStructurePiece> s0 = new ArrayList<>();
            List<StructurePoolElement> f0 = Mc264WorldgenAdditions.filterByGroupCaps(
                candidates, s0, RandomSource.create(1L), groups);
            check(!f0.contains(zeroEl) && f0.contains(plainEl) && f0.contains(rangedEl),
                "0..0 cap drops element immediately while 1..2 keeps it at count 0");

            // Ranged cap 1..2 must stay consistent for the same pieces list and always block at count 2.
            boolean sawCap1 = false;
            boolean sawCap2 = false;
            for (long seed = 0; seed < 32; seed++) {
                List<PoolElementStructurePiece> pieces = new ArrayList<>();
                pieces.add(makePiece(rangedEl));
                RandomSource rng = RandomSource.create(seed * 0x9E3779B97F4A7C15L + 12345L);
                boolean allowSecondA = Mc264WorldgenAdditions.filterByGroupCaps(candidates, pieces, rng, groups).contains(rangedEl);
                boolean allowSecondB = Mc264WorldgenAdditions.filterByGroupCaps(candidates, pieces, rng, groups).contains(rangedEl);
                check(allowSecondA == allowSecondB, "rolled cap is sticky for the same structure (seed=" + seed + ")");
                if (allowSecondA) {
                    sawCap2 = true;
                } else {
                    sawCap1 = true;
                }
                pieces.add(makePiece(rangedEl));
                check(!Mc264WorldgenAdditions.filterByGroupCaps(candidates, pieces, rng, groups).contains(rangedEl),
                    "count 2 always hits max_per_structure=2");
            }
            check(sawCap1 && sawCap2, "ranged cap 1..2 produces both 1 and 2 across seeds");
        }

        private static void testExtraDataLayerConfiguredFeatureRemap() throws IOException {
            String legacyOre = "{\"type\":\"minecraft:ore\",\"config\":{\"size\":13,"
                + "\"discard_chance_on_air_exposure\":1.0,\"targets\":[{\"target\":"
                + "{\"predicate_type\":\"minecraft:tag_match\",\"tag\":\"minecraft:stone_ore_replaceables\"},"
                + "\"state\":{\"Name\":\"minecraft:iron_ore\"}}]}}";
            String nativeWin = "{\"type\":\"minecraft:no_op\"}";
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountEntries(vp, 0, List.of(
                Map.entry("data/mekanism/worldgen/configured_feature/ore_fluorite_buried.json",
                    "{\"type\":\"mekanism:ore\",\"config\":{}}"),
                Map.entry("data/mekanism/worldgen/placed_feature/ore_fluorite_buried.json",
                    "{\"feature\":\"mekanism:ore_fluorite_buried\",\"placement\":[{\"type\":\"mekanism:disableable\"}]}"),
                Map.entry("marrow_layers/1/data/mekanism/worldgen/configured_feature/ore_fluorite_buried.json",
                    legacyOre),
                Map.entry("marrow_layers/1/data/mekanism/worldgen/placed_feature/ore_fluorite_buried.json",
                    "{\"feature\":\"mekanism:ore_fluorite_buried\",\"placement\":[{\"type\":\"minecraft:in_square\"}]}"),
                Map.entry("marrow_layers/1/data/mekanism/worldgen/feature/native_win.json", nativeWin),
                Map.entry("marrow_layers/1/data/mekanism/worldgen/configured_feature/native_win.json", legacyOre),
                Map.entry("marrow_layers/1/data/mekanism/worldgen/placed_feature/dangling.json",
                    "{\"feature\":\"mekanism:missing_ore\",\"placement\":[]}")
            ));
            MarrowPackResources.syncRuntimeRegistries(vp);

            PackLocationInfo loc = new PackLocationInfo(
                MarrowPackResources.PACK_ID, Component.literal("Marrow"), PackSource.BUILT_IN, Optional.empty());
            MarrowPackResources layer0 = new MarrowPackResources(loc, vp, 0);
            MarrowPackResources layer1 = new MarrowPackResources(loc, vp, 1);

            Identifier oreFeatId = Identifier.fromNamespaceAndPath(
                "mekanism", "worldgen/feature/ore_fluorite_buried.json");
            Identifier nativeWinId = Identifier.fromNamespaceAndPath(
                "mekanism", "worldgen/feature/native_win.json");
            Identifier orePlacedId = Identifier.fromNamespaceAndPath(
                "mekanism", "worldgen/placed_feature/ore_fluorite_buried.json");
            Identifier danglingId = Identifier.fromNamespaceAndPath(
                "mekanism", "worldgen/placed_feature/dangling.json");

            check(layer1.getResource(PackType.CLIENT_RESOURCES, oreFeatId) == null,
                "extra data layer ignores CLIENT_RESOURCES");
            IoSupplier<InputStream> directOre = layer1.getResource(PackType.SERVER_DATA, oreFeatId);
            check(directOre != null, "layer 1 getResource maps configured_feature -> worldgen/feature");
            String translated;
            try (InputStream in = directOre.get()) {
                translated = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            check(!translated.contains("\"config\"") && translated.contains("\"state\":\"minecraft:iron_ore\""),
                "layer 1 configured_feature is flattened via translateConfiguredFeature264: " + translated);

            IoSupplier<InputStream> directNative = layer1.getResource(PackType.SERVER_DATA, nativeWinId);
            check(directNative != null, "layer 1 native worldgen/feature served");
            try (InputStream in = directNative.get()) {
                check(nativeWin.equals(new String(in.readAllBytes(), StandardCharsets.UTF_8)),
                    "layer 1 native worldgen/feature takes precedence over legacy configured_feature");
            }

            Map<Identifier, String> listedFeatures = new LinkedHashMap<>();
            List<Identifier> listedOrder = new ArrayList<>();
            layer1.listResources(PackType.SERVER_DATA, "mekanism", "worldgen/feature", (id, sup) -> {
                listedOrder.add(id);
                try (InputStream in = sup.get()) {
                    listedFeatures.put(id, new String(in.readAllBytes(), StandardCharsets.UTF_8));
                } catch (IOException e) {
                    throw new AssertionError(e);
                }
            });
            check(listedOrder.size() == 2 && listedFeatures.containsKey(oreFeatId) && listedFeatures.containsKey(nativeWinId),
                "layer 1 listResources(worldgen/feature) emits mapped + native without duplicates: " + listedOrder);
            check(nativeWin.equals(listedFeatures.get(nativeWinId)),
                "layer 1 listResources keeps native worldgen/feature over legacy configured_feature");
            check(!listedFeatures.get(oreFeatId).contains("\"config\""),
                "layer 1 listResources translates legacy configured_feature");

            List<Identifier> listedWg = new ArrayList<>();
            layer1.listResources(PackType.SERVER_DATA, "mekanism", "worldgen", (id, sup) -> listedWg.add(id));
            check(listedWg.contains(oreFeatId), "layer 1 listResources(worldgen) includes mapped worldgen/feature");

            List<PackResources> stack = List.of(layer0, layer1);
            try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.SERVER_DATA, stack)) {
                Map<Identifier, Resource> feats = rm.listResources("worldgen/feature", id -> id.getPath().endsWith(".json"));
                Map<Identifier, Resource> placed = rm.listResources("worldgen/placed_feature", id -> id.getPath().endsWith(".json"));
                check(feats.containsKey(oreFeatId) && rm.getResource(oreFeatId).isPresent(),
                    "stacked ResourceManager resolves layer 1 worldgen/feature/ore_fluorite_buried.json");
                check(placed.containsKey(orePlacedId) && !placed.containsKey(danglingId),
                    "stacked ResourceManager keeps valid placed_feature and drops dangling placed_feature");
            }
        }

        private static void testGridDensityFunctionSamplingAndRange() throws IOException {
            // Confirm DENSITY_FUNCTION_TYPE and DENSITY_FUNCTION are server-only (not synced to clients).
            check(!RegistrySynchronization.isNetworkable(Registries.DENSITY_FUNCTION_TYPE),
                "DENSITY_FUNCTION_TYPE is not networkable");
            check(!RegistrySynchronization.isNetworkable(Registries.DENSITY_FUNCTION),
                "DENSITY_FUNCTION is not networkable");

            // 3x2 u8 row-major grid:
            //   z=0: [0, 127, 128]
            //   z=1: [255, 10, 42]
            byte[] u8Grid = new byte[] { 0, 127, (byte) 128, (byte) 255, 10, 42 };
            // 3x2 i16_le row-major grid (explicit little-endian bytes, incl. negative & extremes):
            //   z=0: [-32768, -64, -1]
            //   z=1: [0, 320, 32767]
            byte[] i16Grid = new byte[] {
                0x00, (byte) 0x80, // -32768 (0x8000 LE)
                (byte) 0xC0, (byte) 0xFF, // -64 (0xFFC0 LE)
                (byte) 0xFF, (byte) 0xFF, // -1 (0xFFFF LE)
                0x00, 0x00, // 0
                0x40, 0x01, // 320 (0x0140 LE; would be 16385 if misread as BE)
                (byte) 0xFF, 0x7F  // 32767 (0x7FFF LE)
            };
            // 2x1 u8 grid for scale/offset/range tests: [10, 20].
            byte[] smallU8 = new byte[] { 10, 20 };
            // 2x1 u8 grid for extra-layer override test.
            byte[] layer0Bin = new byte[] { 1, 2 };
            byte[] layer1Bin = new byte[] { 99, 100 };
            String dfJson = "{\"type\":\"marrow:grid\",\"file\":\"mymod:world/u8.bin\",\"width\":3,\"height\":2}";

            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountBinaryEntries(vp, 0, List.of(
                Map.entry("data/mymod/marrow_worldgen/world/u8.bin", u8Grid),
                Map.entry("data/mymod/marrow_worldgen/world/i16.bin", i16Grid),
                Map.entry("data/mymod/marrow_worldgen/small.bin", smallU8),
                Map.entry("data/mymod/marrow_worldgen/empty.bin", new byte[0]),
                Map.entry("data/mymod/marrow_worldgen/layered.bin", layer0Bin),
                Map.entry("marrow_layers/1/data/mymod/marrow_worldgen/layered.bin", layer1Bin),
                Map.entry("data/mymod/marrow_worldgen/pool_additions.json", "{\"entries\":[]}".getBytes(StandardCharsets.UTF_8)),
                Map.entry("data/mymod/worldgen/density_function/heights.json", dfJson.getBytes(StandardCharsets.UTF_8))
            ));
            MarrowPackResources.syncRuntimeRegistries(vp);

            // MarrowPackResources serves the density_function JSON and keeps .bin out of worldgen/ listings.
            PackLocationInfo loc = new PackLocationInfo(
                MarrowPackResources.PACK_ID, Component.literal("Marrow"), PackSource.BUILT_IN, Optional.empty());
            try (MultiPackResourceManager rm = new MultiPackResourceManager(
                PackType.SERVER_DATA, List.of(new MarrowPackResources(loc, vp, 0)))) {
                Identifier heightsId = Identifier.fromNamespaceAndPath("mymod", "worldgen/density_function/heights.json");
                check(rm.getResource(heightsId).isPresent(), "MarrowPackResources serves marrow:grid density_function JSON");
                Map<Identifier, Resource> wgAll = rm.listResources("worldgen", id -> true);
                check(wgAll.containsKey(heightsId), "worldgen listing contains heights.json");
                check(wgAll.keySet().stream().noneMatch(id -> id.getPath().endsWith(".bin")),
                    "worldgen listing excludes marrow_worldgen .bin files");
            }

            Codec<MarrowGridDensityFunction> codec = MarrowGridDensityFunction.mapCodec(() -> vp).codec();
            SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;

            // 1. Default u8 grid: origin [0, 0], cell 1, outside 0.0, scale 1.0, offset 0.0.
            MarrowGridDensityFunction u8 = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:world/u8.bin\",\"width\":3,\"height\":2}"
            )).getOrThrow();
            check(u8.format() == MarrowGridDensityFunction.Format.U8, "default format is u8");
            check(u8.cell() == 1 && u8.originX() == 0 && u8.originZ() == 0, "default cell/origin");
            check(u8.outside() == 0.0 && u8.scale() == 1.0 && u8.offset() == 0.0, "default outside/scale/offset");
            check(u8.domainAxes() == (DensityFunction.AXIS_X | DensityFunction.AXIS_Z), "domainAxes is AXIS_X | AXIS_Z");
            check(u8.rewriteChildren(fn -> fn) == u8, "rewriteChildren returns this");
            check(u8.compileSampler(null) == u8, "compileSampler returns immutable this without allocating");
            check(u8.codec() == MarrowGridDensityFunction.MAP_CODEC, "codec() returns registered MAP_CODEC");
            check(u8.range().equals(Interval.of(0.0f, 255.0f)), "u8 range is [0, 255], got " + u8.range());

            check(u8.sampleValue(ctx, 0, 0, 0) == 0.0f, "u8 (0,0)=0");
            check(u8.sampleValue(ctx, 1, 0, 0) == 127.0f, "u8 (1,0)=127");
            check(u8.sampleValue(ctx, 2, 0, 0) == 128.0f, "u8 (2,0)=128 (unsigned)");
            check(u8.sampleValue(ctx, 0, 0, 1) == 255.0f, "u8 (0,1)=255 (unsigned)");
            check(u8.sampleValue(ctx, 1, 0, 1) == 10.0f, "u8 (1,1)=10");
            check(u8.sampleValue(ctx, 2, 0, 1) == 42.0f, "u8 (2,1)=42");

            // No off-by-one at -1 and outside on all 4 edges (with cell=4, origin=[0,0]).
            MarrowGridDensityFunction u8Cell4 = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:world/u8.bin\",\"width\":3,\"height\":2,\"cell\":4,\"outside\":-7.5}"
            )).getOrThrow();
            check(u8Cell4.sampleValue(ctx, -1, 0, 0) == -7.5f, "west edge x=-1 is outside (no off-by-one)");
            check(u8Cell4.sampleValue(ctx, 0, 0, -1) == -7.5f, "north edge z=-1 is outside (no off-by-one)");
            check(u8Cell4.sampleValue(ctx, 12, 0, 0) == -7.5f, "east edge x=12 is outside");
            check(u8Cell4.sampleValue(ctx, 0, 0, 8) == -7.5f, "south edge z=8 is outside");
            check(u8Cell4.sampleValue(ctx, 11, 0, 7) == 42.0f, "in-bounds corner (11,7)=42");
            check(u8Cell4.sampleValue(ctx, 3, 0, 3) == 0.0f, "cell (0,0) spans 0..3");
            check(u8Cell4.sampleValue(ctx, 4, 0, 3) == 127.0f, "cell (1,0) starts at x=4");
            check(u8Cell4.sampleValue(ctx, 0, 0, 4) == 255.0f, "cell (0,1) starts at z=4");
            check(u8Cell4.range().equals(Interval.of(-7.5f, 255.0f)), "range includes negative outside");

            // 2. i16_le with negative origin [-8, -4], cell 4 -> X in [-8, 4), Z in [-4, 4).
            MarrowGridDensityFunction i16 = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:world/i16.bin\",\"width\":3,\"height\":2,\"format\":\"i16_le\","
                    + "\"cell\":4,\"origin\":[-8,-4],\"outside\":-999.0}"
            )).getOrThrow();
            check(i16.range().equals(Interval.of(-32768.0f, 32767.0f)), "i16_le range, got " + i16.range());
            // All 4 edges outside.
            check(i16.sampleValue(ctx, -9, 64, -4) == -999.0f, "i16 west edge x=-9 outside");
            check(i16.sampleValue(ctx, 4, 64, -4) == -999.0f, "i16 east edge x=4 outside");
            check(i16.sampleValue(ctx, -8, 64, -5) == -999.0f, "i16 north edge z=-5 outside");
            check(i16.sampleValue(ctx, -8, 64, 4) == -999.0f, "i16 south edge z=4 outside");
            // Cell boundaries across negative coords and -1 -> 0 transition.
            check(i16.sampleValue(ctx, -8, 0, -4) == -32768.0f, "i16 (-8,-4)=-32768");
            check(i16.sampleValue(ctx, -5, 0, -1) == -32768.0f, "i16 (-5,-1)=-32768");
            check(i16.sampleValue(ctx, -4, 0, -1) == -64.0f, "i16 (-4,-1)=-64");
            check(i16.sampleValue(ctx, -1, 0, -1) == -64.0f, "i16 (-1,-1)=-64 (no off-by-one at -1)");
            check(i16.sampleValue(ctx, 0, 0, -1) == -1.0f, "i16 (0,-1)=-1");
            check(i16.sampleValue(ctx, 3, 0, -4) == -1.0f, "i16 (3,-4)=-1");
            check(i16.sampleValue(ctx, -8, 0, 0) == 0.0f, "i16 (-8,0)=0");
            check(i16.sampleValue(ctx, -1, 0, 0) == 320.0f, "i16 (-1,0)=320 (LE check)");
            check(i16.sampleValue(ctx, 0, 0, 3) == 32767.0f, "i16 (0,3)=32767");
            check(i16.sampleValue(ctx, 3, 0, 3) == 32767.0f, "i16 (3,3)=32767");

            // Y-independence across full int range.
            for (int y : new int[] { Integer.MIN_VALUE, -64, -1, 0, 64, 319, Integer.MAX_VALUE }) {
                check(i16.sampleValue(ctx, -1, y, 0) == 320.0f, "y-independent at y=" + y);
                check(i16.sampleValue(ctx, -9, y, 0) == -999.0f, "outside y-independent at y=" + y);
            }

            // Extreme int origins (no 32-bit subtraction overflow).
            MarrowGridDensityFunction maxOrig = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"origin\":[2147483647,2147483647],\"outside\":-1}"
            )).getOrThrow();
            check(maxOrig.sampleValue(ctx, Integer.MIN_VALUE, 0, Integer.MAX_VALUE) == -1.0f,
                "MIN_VALUE - MAX_VALUE does not overflow into bounds");
            check(maxOrig.sampleValue(ctx, Integer.MAX_VALUE, 0, Integer.MAX_VALUE) == 10.0f,
                "MAX_VALUE matches origin MAX_VALUE");
            MarrowGridDensityFunction minOrig = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"origin\":[-2147483648,-2147483648],\"outside\":-1}"
            )).getOrThrow();
            check(minOrig.sampleValue(ctx, Integer.MAX_VALUE, 0, Integer.MIN_VALUE) == -1.0f,
                "MAX_VALUE - MIN_VALUE does not overflow into bounds");
            check(minOrig.sampleValue(ctx, Integer.MIN_VALUE, 0, Integer.MIN_VALUE) == 10.0f,
                "MIN_VALUE matches origin MIN_VALUE");
            check(minOrig.sampleValue(ctx, Integer.MIN_VALUE + 1, 0, Integer.MIN_VALUE) == 20.0f,
                "MIN_VALUE+1 matches cell (1,0)");

            // 3. scale and offset (positive, negative flipping min/max, and outside above/inside/below).
            MarrowGridDensityFunction posScaled = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"scale\":0.25,\"offset\":-3.0,\"outside\":0.0}"
            )).getOrThrow();
            // raw [10, 20] -> [-0.5, 2.0], outside 0.0 (inside)
            check(posScaled.sampleValue(ctx, 0, 0, 0) == -0.5f, "posScaled (0,0)=-0.5");
            check(posScaled.sampleValue(ctx, 1, 0, 0) == 2.0f, "posScaled (1,0)=2.0");
            check(posScaled.sampleValue(ctx, 2, 0, 0) == 0.0f, "posScaled outside is NOT scaled");
            check(posScaled.range().equals(Interval.of(-0.5f, 2.0f)), "posScaled range [-0.5, 2.0]");

            MarrowGridDensityFunction negScaled = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"scale\":-2.0,\"offset\":5.0,\"outside\":-20.0}"
            )).getOrThrow();
            // raw [10, 20] -> [-15.0, -35.0], outside -20.0 (inside)
            check(negScaled.sampleValue(ctx, 0, 0, 0) == -15.0f, "negScaled (0,0)=-15");
            check(negScaled.sampleValue(ctx, 1, 0, 0) == -35.0f, "negScaled (1,0)=-35");
            check(negScaled.range().equals(Interval.of(-35.0f, -15.0f)),
                "negScaled flips min/max to [-35, -15], got " + negScaled.range());

            MarrowGridDensityFunction outsideHigh = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"scale\":-1.0,\"offset\":0.0,\"outside\":50.0}"
            )).getOrThrow();
            check(outsideHigh.range().equals(Interval.of(-20.0f, 50.0f)),
                "range includes outside above mapped max, got " + outsideHigh.range());

            // 4. sampleVolume (step=1 and step>1) spanning in-bounds and out-of-bounds slices.
            DensityVolume[] vols = {
                new DensityVolume(16, 4, 12, -10, -64, -6),
                new DensityVolume(5, 3, 4, -10, 0, -5, 4, 8, 3)
            };
            for (DensityVolume vol : vols) {
                DensityBuffer buf = DensityBuffer.createUnpooled(vol.size());
                buf.fill(Float.NaN);
                i16.sampleVolume(ctx, buf, vol);
                for (int ix = 0; ix < vol.sizeX(); ix++) {
                    for (int iz = 0; iz < vol.sizeZ(); iz++) {
                        for (int iy = 0; iy < vol.sizeY(); iy++) {
                            float got = buf.get(vol.indexUnchecked(ix, iy, iz));
                            float want = i16.sampleValue(ctx, vol.blockX(ix), vol.blockY(iy), vol.blockZ(iz));
                            check(Float.compare(got, want) == 0,
                                "sampleVolume mismatch at (" + ix + "," + iy + "," + iz + "): got=" + got + " want=" + want);
                        }
                    }
                }
            }

            // 5. Vanilla 26.4.1 DensityFunctionCompiler + SliceUniformAxes + minecraft:cache integration.
            DensityFunction sliced = new DfRewriteRule.SliceUniformAxes(DensityFunction.ALL_AXES).rewrite(i16);
            check(sliced.domainAxes() == (DensityFunction.AXIS_X | DensityFunction.AXIS_Z),
                "SliceUniformAxes preserves XZ domainAxes");
            DensityFunctionCompiler compiler = new DensityFunctionCompiler(null);
            DensitySampler compiled = compiler.getSampler(DensityFunctions.cache(i16));
            check(compiled.sampleValue(ctx, -1, 128, 0) == 320.0f, "compiled cached grid samples ( -1, 128, 0 ) = 320");
            check(compiled.sampleValue(ctx, -9, 128, 0) == -999.0f, "compiled cached grid samples outside = -999");

            // 6. Extra data layer precedence (layer 1 overrides layer 0).
            MarrowGridDensityFunction layered = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:layered.bin\",\"width\":2,\"height\":1}"
            )).getOrThrow();
            check(layered.sampleValue(ctx, 0, 0, 0) == 99.0f && layered.sampleValue(ctx, 1, 0, 0) == 100.0f,
                "extra data layer 1 overrides layer 0 grid");

            // 7. Codec round-trip + equals/hashCode (including different bytes with same spec).
            JsonElement encI16 = codec.encodeStart(JsonOps.INSTANCE, i16).getOrThrow();
            MarrowGridDensityFunction decI16 = codec.parse(JsonOps.INSTANCE, encI16).getOrThrow();
            check(i16.equals(decI16) && i16.hashCode() == decI16.hashCode(), "i16_le codec round-trip equals/hashCode");
            check(decI16.range().equals(i16.range()), "i16_le round-trip preserves range");
            JsonElement encU8 = codec.encodeStart(JsonOps.INSTANCE, u8).getOrThrow();
            MarrowGridDensityFunction decU8 = codec.parse(JsonOps.INSTANCE, encU8).getOrThrow();
            check(u8.equals(decU8) && u8.hashCode() == decU8.hashCode(), "default u8 codec round-trip equals/hashCode");
            JsonElement encNeg = codec.encodeStart(JsonOps.INSTANCE, negScaled).getOrThrow();
            MarrowGridDensityFunction decNeg = codec.parse(JsonOps.INSTANCE, encNeg).getOrThrow();
            check(negScaled.equals(decNeg), "scaled codec round-trip equals");

            VirtualPackV2 vpAlt = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountBinaryEntries(vpAlt, 0, List.of(
                Map.entry("data/mymod/marrow_worldgen/small.bin", new byte[] { 10, 21 })
            ));
            MarrowGridDensityFunction altSmall = MarrowGridDensityFunction.mapCodec(() -> vpAlt).codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"scale\":0.25,\"offset\":-3.0,\"outside\":0.0}"
                )).getOrThrow();
            check(!posScaled.equals(altSmall), "same spec with different grid bytes are not equal");

            // 8. Concurrent lock-free sampling across worker threads.
            int threads = 4;
            AtomicReference<Throwable> threadErr = new AtomicReference<>();
            Thread[] workers = new Thread[threads];
            for (int t = 0; t < threads; t++) {
                final int tid = t;
                workers[t] = new Thread(() -> {
                    try {
                        for (int k = 0; k < 200; k++) {
                            int y = (tid * 37) + k - 64;
                            if (i16.sampleValue(ctx, -1, y, 0) != 320.0f
                                || i16.sampleValue(ctx, -8, y, -4) != -32768.0f
                                || i16.sampleValue(ctx, 4, y, 0) != -999.0f) {
                                throw new AssertionError("concurrent sample mismatch");
                            }
                        }
                    } catch (Throwable ex) {
                        threadErr.compareAndSet(null, ex);
                    }
                });
                workers[t].start();
            }
            for (Thread w : workers) {
                try {
                    w.join(10_000L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("interrupted waiting for worker", ie);
                }
            }
            check(threadErr.get() == null, "concurrent sampling succeeded: " + threadErr.get());
        }

        private static void testGridDensityFunctionValidationErrors() {
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountBinaryEntries(vp, 0, List.of(
                Map.entry("data/mymod/marrow_worldgen/small.bin", new byte[] { 10, 20 }),
                Map.entry("data/mymod/marrow_worldgen/empty.bin", new byte[0]),
                Map.entry("data/mymod/marrow_worldgen/pool_additions.json", "{}".getBytes(StandardCharsets.UTF_8))
            ));
            Codec<MarrowGridDensityFunction> codec = MarrowGridDensityFunction.mapCodec(() -> vp).codec();

            // Missing file names file, expected size, and actual 0 bytes.
            DataResult<MarrowGridDensityFunction> missing = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:world/nope.bin\",\"width\":4,\"height\":5,\"format\":\"i16_le\"}"
            ));
            String missingMsg = missing.error().map(DataResult.Error::message).orElse("");
            check(missing.isError() && missingMsg.contains("mymod:world/nope.bin")
                    && missingMsg.contains("40 bytes") && missingMsg.contains("0 bytes"),
                "missing file error names file + expected/actual sizes: " + missingMsg);

            // Active MAP_CODEC with no mounted adapter/VirtualPackV2 fails closed with file + sizes.
            DataResult<MarrowGridDensityFunction> noPack = MarrowGridDensityFunction.MAP_CODEC.codec().parse(
                JsonOps.INSTANCE, JsonParser.parseString("{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1}")
            );
            String noPackMsg = noPack.error().map(DataResult.Error::message).orElse("");
            check(noPack.isError() && noPackMsg.contains("mymod:small.bin")
                    && noPackMsg.contains("2 bytes") && noPackMsg.contains("0 bytes"),
                "unmounted MAP_CODEC error names file + expected/actual sizes: " + noPackMsg);

            // Wrong size (too short, too long, and 0-byte) names file + both sizes.
            DataResult<MarrowGridDensityFunction> tooShort = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":2}"
            ));
            String shortMsg = tooShort.error().map(DataResult.Error::message).orElse("");
            check(tooShort.isError() && shortMsg.contains("mymod:small.bin")
                    && shortMsg.contains("4 bytes") && shortMsg.contains("2 bytes"),
                "too-short error names file + 4 and 2 bytes: " + shortMsg);

            DataResult<MarrowGridDensityFunction> tooLong = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:small.bin\",\"width\":1,\"height\":1}"
            ));
            String longMsg = tooLong.error().map(DataResult.Error::message).orElse("");
            check(tooLong.isError() && longMsg.contains("mymod:small.bin")
                    && longMsg.contains("1 bytes") && longMsg.contains("2 bytes"),
                "too-long error names file + 1 and 2 bytes: " + longMsg);

            DataResult<MarrowGridDensityFunction> emptyFile = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:empty.bin\",\"width\":1,\"height\":1,\"format\":\"i16_le\"}"
            ));
            String emptyMsg = emptyFile.error().map(DataResult.Error::message).orElse("");
            check(emptyFile.isError() && emptyMsg.contains("mymod:empty.bin")
                    && emptyMsg.contains("2 bytes") && emptyMsg.contains("0 bytes"),
                "empty-file error names file + 2 and 0 bytes: " + emptyMsg);

            // Dimension bounds, overflow / > 64 MiB, cell bounds, format, origin length, float overflow, traversal.
            String[] badJsons = {
                "{\"file\":\"mymod:small.bin\",\"width\":0,\"height\":1}",
                "{\"file\":\"mymod:small.bin\",\"width\":-2,\"height\":1}",
                "{\"file\":\"mymod:small.bin\",\"width\":1,\"height\":0}",
                "{\"file\":\"mymod:small.bin\",\"width\":1,\"height\":-5}",
                "{\"file\":\"mymod:small.bin\",\"width\":65537,\"height\":1}",
                "{\"file\":\"mymod:small.bin\",\"width\":1,\"height\":65537}",
                "{\"file\":\"mymod:small.bin\",\"width\":2147483647,\"height\":2147483647}",
                "{\"file\":\"mymod:small.bin\",\"width\":8193,\"height\":8192}",
                "{\"file\":\"mymod:small.bin\",\"width\":8192,\"height\":4097,\"format\":\"i16_le\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":65536,\"height\":65536,\"format\":\"i16_le\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"cell\":0}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"cell\":-1}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"cell\":65537}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"format\":\"i16\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"format\":\"i16_be\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"format\":\"u16\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"format\":\"U8\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"format\":\"\"}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"origin\":[]}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"origin\":[0]}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"origin\":[0,0,0]}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"outside\":1e100}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"outside\":-1e100}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"scale\":1e38}",
                "{\"file\":\"mymod:small.bin\",\"width\":2,\"height\":1,\"offset\":1e100}",
                "{\"file\":\"mymod:../small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:a/../../small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:./small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:a//small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:/small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:small.bin/\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:.hidden.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:sub/.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:a..b/small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"a..b:small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\".bad:small.bin\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:pool_additions.json\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:small\",\"width\":2,\"height\":1}",
                "{\"file\":\"mymod:small.dat\",\"width\":2,\"height\":1}"
            };
            for (String bad : badJsons) {
                DataResult<MarrowGridDensityFunction> res = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(bad));
                check(res.isError(), "rejected invalid marrow:grid JSON: " + bad);
            }

            // Non-finite doubles (NaN, +Infinity, -Infinity) via JavaOps for outside, scale, and offset.
            for (String field : new String[] { "outside", "scale", "offset" }) {
                for (double badVal : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY }) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("file", "mymod:small.bin");
                    map.put("width", Integer.valueOf(2));
                    map.put("height", Integer.valueOf(1));
                    map.put(field, Double.valueOf(badVal));
                    DataResult<MarrowGridDensityFunction> res = codec.parse(JavaOps.INSTANCE, map);
                    check(res.isError(), "rejected non-finite " + field + "=" + badVal);
                }
            }
        }

        private static void testGridDensityFunctionCompression() {
            // 3x2 u8 and 3x2 i16_le grids (same values as raw sampling tests).
            byte[] u8Raw = new byte[] { 0, 127, (byte) 128, (byte) 255, 10, 42 };
            byte[] i16Raw = new byte[] {
                0x00, (byte) 0x80,
                (byte) 0xC0, (byte) 0xFF,
                (byte) 0xFF, (byte) 0xFF,
                0x00, 0x00,
                0x40, 0x01,
                (byte) 0xFF, 0x7F
            };
            // High-ratio (> 25:1) 512x512 u8 grid (262,144 bytes, mostly 64 with a few peaks).
            byte[] bigRaw = new byte[512 * 512];
            Arrays.fill(bigRaw, (byte) 64);
            bigRaw[0] = 12;
            bigRaw[100 * 512 + 200] = (byte) 250;
            bigRaw[511 * 512 + 511] = (byte) 199;
            byte[] bigZlib = deflateBytes(bigRaw, false, null);
            check(bigRaw.length > bigZlib.length * 25,
                "high-ratio fixture exceeds 25:1 (raw=" + bigRaw.length + ", zlib=" + bigZlib.length + ")");

            byte[] u8Zlib = deflateBytes(u8Raw, false, null);
            byte[] i16Zlib = deflateBytes(i16Raw, false, null);
            byte[] u8RawDeflate = deflateBytes(u8Raw, true, null); // RFC 1951 (no zlib header/Adler-32)
            byte[] u8ShortZlib = deflateBytes(Arrays.copyOf(u8Raw, u8Raw.length - 1), false, null);
            byte[] u8LongRaw = Arrays.copyOf(u8Raw, u8Raw.length + 1);
            u8LongRaw[u8Raw.length] = 77;
            byte[] u8LongZlib = deflateBytes(u8LongRaw, false, null);
            // Truncated mid-stream and truncated 1 byte from Adler-32 trailer.
            byte[] u8TruncMid = Arrays.copyOf(u8Zlib, Math.max(1, u8Zlib.length / 2));
            byte[] u8TruncTrailer = Arrays.copyOf(u8Zlib, u8Zlib.length - 1);
            // Trailing garbage byte after valid zlib stream.
            byte[] u8Trailing = Arrays.copyOf(u8Zlib, u8Zlib.length + 1);
            u8Trailing[u8Zlib.length] = 0x00;
            // Bad Adler-32 (flip last byte of 4-byte trailer).
            byte[] u8BadAdler = u8Zlib.clone();
            u8BadAdler[u8BadAdler.length - 1] ^= 0x01;
            // Corrupt payload byte (inside DEFLATE body, preserving header).
            byte[] u8CorruptBody = u8Zlib.clone();
            u8CorruptBody[2] ^= (byte) 0xFF;
            // Preset dictionary zlib stream (FDICT=1).
            byte[] u8DictZlib = deflateBytes(u8Raw, false, new byte[] { 1, 2, 3, 4 });
            // Gzip (RFC 1952) stream (must be rejected; only RFC 1950 zlib is accepted).
            byte[] u8Gzip = gzipBytes(u8Raw);
            // Zip-bomb fixture: 4 MiB of zeros deflated to a few KiB, decoded against a tiny 4x4 (16 B) grid.
            byte[] bombZlib = deflateBytes(new byte[4 * 1024 * 1024], false, null);
            check(bombZlib.length < 16 * 1024, "bomb fixture is compact: " + bombZlib.length + " bytes");

            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountBinaryEntries(vp, 0, List.of(
                Map.entry("data/mymod/marrow_worldgen/u8_raw.bin", u8Raw),
                Map.entry("data/mymod/marrow_worldgen/u8_z.bin", u8Zlib),
                Map.entry("data/mymod/marrow_worldgen/i16_z.bin", i16Zlib),
                Map.entry("data/mymod/marrow_worldgen/big_z.bin", bigZlib),
                Map.entry("data/mymod/marrow_worldgen/u8_rfc1951.bin", u8RawDeflate),
                Map.entry("data/mymod/marrow_worldgen/u8_gzip.bin", u8Gzip),
                Map.entry("data/mymod/marrow_worldgen/u8_short_z.bin", u8ShortZlib),
                Map.entry("data/mymod/marrow_worldgen/u8_long_z.bin", u8LongZlib),
                Map.entry("data/mymod/marrow_worldgen/u8_trunc_mid.bin", u8TruncMid),
                Map.entry("data/mymod/marrow_worldgen/u8_trunc_trailer.bin", u8TruncTrailer),
                Map.entry("data/mymod/marrow_worldgen/u8_trailing.bin", u8Trailing),
                Map.entry("data/mymod/marrow_worldgen/u8_bad_adler.bin", u8BadAdler),
                Map.entry("data/mymod/marrow_worldgen/u8_corrupt.bin", u8CorruptBody),
                Map.entry("data/mymod/marrow_worldgen/u8_dict.bin", u8DictZlib),
                Map.entry("data/mymod/marrow_worldgen/empty.bin", new byte[0]),
                Map.entry("data/mymod/marrow_worldgen/bomb_z.bin", bombZlib)
            ));
            Codec<MarrowGridDensityFunction> codec = MarrowGridDensityFunction.mapCodec(() -> vp).codec();
            SamplerContext ctx = SamplerContext.EMPTY_UNCACHED;

            // 1. Default and explicit "none" are unchanged and omit "compression" when encoded.
            MarrowGridDensityFunction defNone = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:u8_raw.bin\",\"width\":3,\"height\":2}"
            )).getOrThrow();
            MarrowGridDensityFunction expNone = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:u8_raw.bin\",\"width\":3,\"height\":2,\"compression\":\"none\"}"
            )).getOrThrow();
            check(defNone.compression() == MarrowGridDensityFunction.Compression.NONE, "default compression is none");
            check(defNone.equals(expNone), "default and explicit compression=none are equal");
            JsonElement encNone = codec.encodeStart(JsonOps.INSTANCE, expNone).getOrThrow();
            check(!encNone.getAsJsonObject().has("compression"), "default compression=none omitted on encode");

            // 2. Deflate u8.
            MarrowGridDensityFunction u8 = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:u8_z.bin\",\"width\":3,\"height\":2,\"compression\":\"deflate\"}"
            )).getOrThrow();
            check(u8.compression() == MarrowGridDensityFunction.Compression.DEFLATE, "compression is deflate");
            check(u8.range().equals(Interval.of(0.0f, 255.0f)), "deflate u8 range [0, 255]");
            check(u8.sampleValue(ctx, 0, 0, 0) == 0.0f
                    && u8.sampleValue(ctx, 2, 0, 0) == 128.0f
                    && u8.sampleValue(ctx, 0, 0, 1) == 255.0f
                    && u8.sampleValue(ctx, 2, 0, 1) == 42.0f,
                "deflate u8 samples match raw");

            // 3. Deflate i16_le with scale/offset/origin/cell + codec round-trip.
            MarrowGridDensityFunction i16 = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:i16_z.bin\",\"width\":3,\"height\":2,\"format\":\"i16_le\","
                    + "\"compression\":\"deflate\",\"cell\":4,\"origin\":[-8,-4],\"outside\":-999.0}"
            )).getOrThrow();
            check(i16.range().equals(Interval.of(-32768.0f, 32767.0f)), "deflate i16_le range");
            check(i16.sampleValue(ctx, -8, 0, -4) == -32768.0f
                    && i16.sampleValue(ctx, -1, 0, -1) == -64.0f
                    && i16.sampleValue(ctx, -1, 0, 0) == 320.0f
                    && i16.sampleValue(ctx, 3, 0, 3) == 32767.0f
                    && i16.sampleValue(ctx, 4, 0, 0) == -999.0f,
                "deflate i16_le samples match raw");
            JsonElement encI16 = codec.encodeStart(JsonOps.INSTANCE, i16).getOrThrow();
            check("deflate".equals(encI16.getAsJsonObject().get("compression").getAsString()),
                "deflate compression encoded on round-trip");
            MarrowGridDensityFunction decI16 = codec.parse(JsonOps.INSTANCE, encI16).getOrThrow();
            check(i16.equals(decI16) && i16.hashCode() == decI16.hashCode(),
                "deflate i16_le codec round-trip equals/hashCode");

            // 4. High-ratio (> 25:1) 512x512 u8 grid inflates cleanly.
            MarrowGridDensityFunction big = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:big_z.bin\",\"width\":512,\"height\":512,\"compression\":\"deflate\",\"outside\":0}"
            )).getOrThrow();
            check(big.sampleValue(ctx, 0, 0, 0) == 12.0f
                    && big.sampleValue(ctx, 1, 0, 0) == 64.0f
                    && big.sampleValue(ctx, 200, 0, 100) == 250.0f
                    && big.sampleValue(ctx, 511, 0, 511) == 199.0f
                    && big.sampleValue(ctx, 512, 0, 0) == 0.0f,
                "high-ratio deflate grid samples accurately");
            check(big.range().equals(Interval.of(0.0f, 250.0f)), "high-ratio deflate grid range [0, 250]");

            // 5. Strict fail-closed error cases (each naming file, VFS path, and expected inflated size).
            String[][] badStreams = {
                { "mymod:u8_short_z.bin", "3", "2", "6", "5 bytes" },
                { "mymod:u8_long_z.bin", "3", "2", "6", "exceeds 6 bytes" },
                { "mymod:u8_trunc_mid.bin", "3", "2", "6", "truncated" },
                { "mymod:u8_trunc_trailer.bin", "3", "2", "6", "truncated" },
                { "mymod:u8_trailing.bin", "3", "2", "6", "1 trailing byte" },
                { "mymod:u8_bad_adler.bin", "3", "2", "6", "RFC 1950" },
                { "mymod:u8_corrupt.bin", "3", "2", "6", "RFC 1950" },
                { "mymod:u8_rfc1951.bin", "3", "2", "6", "RFC 1950" },
                { "mymod:u8_gzip.bin", "3", "2", "6", "RFC 1950" },
                { "mymod:u8_dict.bin", "3", "2", "6", "dictionary" },
                { "mymod:empty.bin", "3", "2", "6", "0 bytes" },
                { "mymod:bomb_z.bin", "4", "4", "16", "exceeds 16 bytes" }
            };
            for (String[] tc : badStreams) {
                String fileId = tc[0];
                String rel = fileId.substring(fileId.indexOf(':') + 1);
                String vfsKey = "data/mymod/marrow_worldgen/" + rel;
                String json = "{\"file\":\"" + fileId + "\",\"width\":" + tc[1]
                    + ",\"height\":" + tc[2] + ",\"compression\":\"deflate\"}";
                DataResult<MarrowGridDensityFunction> res = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
                String msg = res.error().map(DataResult.Error::message).orElse("");
                check(res.isError()
                        && msg.contains(fileId)
                        && msg.contains(vfsKey)
                        && msg.contains(tc[3])
                        && msg.contains(tc[4]),
                    "rejected " + fileId + " with clear error (want '" + tc[4] + "'): " + msg);
            }

            // Declared size > 64 MiB with deflate is rejected before allocating.
            DataResult<MarrowGridDensityFunction> overMax = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                "{\"file\":\"mymod:bomb_z.bin\",\"width\":16384,\"height\":16384,\"compression\":\"deflate\"}"
            ));
            check(overMax.isError() && overMax.error().map(DataResult.Error::message).orElse("").contains("exceeds maximum"),
                "deflate grid exceeding 64 MiB declared size rejected before allocation");

            // Unknown compression names fail closed.
            for (String badComp : new String[] { "gzip", "zlib", "zstd", "lz4", "raw", "DEFLATE", "NONE", "" }) {
                String json = "{\"file\":\"mymod:u8_z.bin\",\"width\":3,\"height\":2,\"compression\":\"" + badComp + "\"}";
                DataResult<MarrowGridDensityFunction> res = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(json));
                check(res.isError(), "rejected unknown compression '" + badComp + "'");
            }
        }

        private static byte[] deflateBytes(byte[] input, boolean nowrap, byte[] dict) {
            Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, nowrap);
            try {
                if (dict != null) {
                    deflater.setDictionary(dict);
                }
                deflater.setInput(input);
                deflater.finish();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                while (!deflater.finished()) {
                    int n = deflater.deflate(buf);
                    if (n > 0) {
                        out.write(buf, 0, n);
                    }
                }
                return out.toByteArray();
            } finally {
                deflater.end();
            }
        }

        private static byte[] gzipBytes(byte[] input) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
                gz.write(input);
            } catch (IOException e) {
                throw new AssertionError("unexpected GZIPOutputStream failure", e);
            }
            return out.toByteArray();
        }

        private static void mountBinaryEntries(VirtualPackV2 vp, int slot, List<Map.Entry<String, byte[]>> raw) {
            record E(byte[] path, long hash, byte[] data) {}
            List<E> sorted = new ArrayList<>(raw.size());
            for (Map.Entry<String, byte[]> kv : raw) {
                byte[] p = kv.getKey().getBytes(StandardCharsets.UTF_8);
                sorted.add(new E(p, Xxh64.hash(p, 0, p.length, 0L), kv.getValue()));
            }
            sorted.sort((a, b) -> Long.compareUnsigned(a.hash(), b.hash()));
            int n = sorted.size();
            byte[] vfs = new byte[n * VirtualPackV2.ASSET_ENTRY_STRIDE];
            ByteBuffer bb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
            ByteArrayOutputStream arena = new ByteArrayOutputStream();
            for (int i = 0; i < n; i++) {
                E e = sorted.get(i);
                int pOff = arena.size();
                arena.writeBytes(e.path());
                int dOff = arena.size();
                arena.writeBytes(e.data());
                bb.putLong(i * 8, e.hash());
                bb.putInt(8 * n + i * 4, pOff);
                bb.putInt(12 * n + i * 4, e.path().length);
                bb.putLong(16 * n + i * 8, dOff);
                bb.putInt(24 * n + i * 4, e.data().length);
                bb.putInt(28 * n + i * 4, 0);
            }
            vp.mountSlot(slot, vfs, arena.toByteArray());
        }

        private static void mountEntries(VirtualPackV2 vp, int slot, List<Map.Entry<String, String>> raw) {
            record E(byte[] path, long hash, byte[] data) {}
            List<E> sorted = new ArrayList<>(raw.size());
            for (Map.Entry<String, String> kv : raw) {
                byte[] p = kv.getKey().getBytes(StandardCharsets.UTF_8);
                byte[] d = kv.getValue().getBytes(StandardCharsets.UTF_8);
                sorted.add(new E(p, Xxh64.hash(p, 0, p.length, 0L), d));
            }
            sorted.sort((a, b) -> Long.compareUnsigned(a.hash(), b.hash()));
            int n = sorted.size();
            byte[] vfs = new byte[n * VirtualPackV2.ASSET_ENTRY_STRIDE];
            ByteBuffer bb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
            ByteArrayOutputStream arena = new ByteArrayOutputStream();
            for (int i = 0; i < n; i++) {
                E e = sorted.get(i);
                int pOff = arena.size();
                arena.writeBytes(e.path());
                int dOff = arena.size();
                arena.writeBytes(e.data());
                bb.putLong(i * 8, e.hash());
                bb.putInt(8 * n + i * 4, pOff);
                bb.putInt(12 * n + i * 4, e.path().length);
                bb.putLong(16 * n + i * 8, dOff);
                bb.putInt(24 * n + i * 4, e.data().length);
                bb.putInt(28 * n + i * 4, 0);
            }
            vp.mountSlot(slot, vfs, arena.toByteArray());
        }

        private static PoolElementStructurePiece makePiece(StructurePoolElement el) {
            return new PoolElementStructurePiece(
                null, el, BlockPos.ZERO, 0, Rotation.NONE,
                new BoundingBox(0, 0, 0, 1, 1, 1), LiquidSettings.APPLY_WATERLOGGING);
        }

        private static void mountSingle(VirtualPackV2 vp, int slot, String path, String content) {
            byte[] p = path.getBytes(StandardCharsets.UTF_8);
            byte[] d = content.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream arena = new ByteArrayOutputStream();
            arena.write(p, 0, p.length);
            arena.write(d, 0, d.length);
            while ((arena.size() & 63) != 0) {
                arena.write(0);
            }
            byte[] vfs = new byte[VirtualPackV2.ASSET_ENTRY_STRIDE];
            ByteBuffer bb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
            bb.putLong(0, Xxh64.hash(p, 0, p.length, 0L));
            bb.putInt(8, 0);
            bb.putInt(12, p.length);
            bb.putLong(16, p.length);
            bb.putInt(24, d.length);
            bb.putInt(28, 0);
            vp.mountSlot(slot, vfs, arena.toByteArray());
        }
    }
}