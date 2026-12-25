package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Lifecycle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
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
import net.minecraft.util.RandomSource;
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