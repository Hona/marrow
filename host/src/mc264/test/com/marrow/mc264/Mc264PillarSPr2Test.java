package com.marrow.mc264;

import com.google.gson.JsonParser;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

/**
 * Unit tests for Pillar S PR 2: {@link Mc264BiomeModifiers}, {@link MarrowCellularDensityFunction},
 * {@link Mc264CustomFeatures}, {@link VirtualPackV2} allowlisting for {@code marrow:feature},
 * {@code marrow:noise_slope}, {@code marrow:config_condition}, {@code marrow:cellular}, and
 * {@code marrow:biome_block_swap}, plus config-gated {@code data_overlays.json}.
 */
public final class Mc264PillarSPr2Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264PillarSPr2Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarSPr2Test] FAIL: " + msg);
    }

    private static void checkEq(long exp, long got, String msg) {
        check(exp == got, msg + ": expected " + exp + " got " + got);
    }

    private static boolean hasRuntimeDeps() {
        ClassLoader cl = Mc264PillarSPr2Test.class.getClassLoader();
        for (String r : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(r) == null) return false;
        }
        return true;
    }

    public static void main(String[] args) throws IOException {
        testConstantsAndVirtualPackAllowlist();
        if (hasRuntimeDeps()) {
            BootstrapRunner.runAll();
            System.out.println("[Mc264PillarSPr2Test] PASS (" + checks + " checks, with Bootstrap)");
        } else {
            System.out.println("[Mc264PillarSPr2Test] PASS (" + checks + " compile-cp checks; Bootstrap skipped)");
        }
    }

    private static void testConstantsAndVirtualPackAllowlist() {
        checkEq(152, HostCallCodec.HC_FEATURE_GET_BLOCK, "HC_FEATURE_GET_BLOCK");
        checkEq(153, HostCallCodec.HC_FEATURE_SET_BLOCK, "HC_FEATURE_SET_BLOCK");
        checkEq(154, HostCallCodec.HC_PLACE_FEATURE, "HC_PLACE_FEATURE");
        check(HostCallCodec.isHostCallOp(152) && HostCallCodec.isHostCallOp(153) && HostCallCodec.isHostCallOp(154),
            "152..154 are host call ops");
        checkEq(15, HostCoreRuntime.EXT_HOOK_ID_FEATURE_PLACE, "EXT_HOOK_ID_FEATURE_PLACE");
        checkEq(0x3150_464D, HostCoreRuntime.FEATURE_PLACE_MAGIC, "MFP1 magic");

        // VirtualPackV2 accepts built-in marrow worldgen codecs on 26.4.1 and rejects unknown ones.
        check(isSafe("data/ru/worldgen/feature/redwood.json",
            "{\"type\":\"marrow:feature\",\"id\":\"ru:redwood\",\"variant\":2,\"params\":{\"h\":24}}"),
            "marrow:feature accepted");
        check(!isSafe("data/ru/worldgen/feature/bad.json",
            "{\"type\":\"marrow:feature\"}"),
            "marrow:feature missing id rejected");
        check(!isSafe("data/ru/worldgen/feature/evil.json",
            "{\"type\":\"ru:custom_feature\"}"),
            "unknown non-mc feature rejected");
        check(isSafe("data/ru/worldgen/placed_feature/redwood_placed.json",
            "{\"feature\":\"ru:redwood\",\"placement\":["
                + "{\"type\":\"marrow:noise_slope\",\"heightmap\":\"MOTION_BLOCKING_NO_LEAVES\",\"min_slope\":0,\"max_slope\":3,\"offset\":2},"
                + "{\"type\":\"marrow:config_condition\",\"config_key\":\"ru.trees\",\"invert\":false},"
                + "{\"type\":\"minecraft:biome\"}"
                + "]}"),
            "marrow:noise_slope and marrow:config_condition accepted");
        check(!isSafe("data/ru/worldgen/placed_feature/bad_slope.json",
            "{\"feature\":\"ru:redwood\",\"placement\":[{\"type\":\"marrow:noise_slope\",\"offset\":99}]}"),
            "marrow:noise_slope offset > 16 rejected");
        check(isSafe("data/ru/worldgen/density_function/cells.json",
            "{\"type\":\"marrow:cellular\",\"cell_size\":500,\"jitter\":0.75,\"salt\":1370549,\"cell_range\":[0.9,1.0]}"),
            "marrow:cellular accepted");
        check(isSafe("data/ru/worldgen/processor_list/ship.json",
            "{\"processors\":[{\"processor_type\":\"marrow:biome_block_swap\",\"replacements\":{\"minecraft:oak_planks\":\"minecraft:spruce_planks\"}}]}"),
            "marrow:biome_block_swap accepted in processor_list");
        check(!isSafe("data/ru/worldgen/processor_list/evil.json",
            "{\"processors\":[{\"processor_type\":\"ru:evil_proc\"}]}"),
            "unknown processor_type rejected");
        // marrow:feature must NOT be accepted in unrelated registries like biome or density_function.
        check(!isSafe("data/ru/worldgen/density_function/wrong.json",
            "{\"type\":\"marrow:feature\",\"id\":\"ru:redwood\"}"),
            "marrow:feature rejected outside feature/placed_feature");
    }

    private static boolean isSafe(String path, String json) {
        return VirtualPackV2.isSafeVanillaServerData(path, json.getBytes(StandardCharsets.UTF_8), HostAbi.MC_26_4_1);
    }

    private static final class BootstrapRunner {
        private BootstrapRunner() {}

        static void runAll() throws IOException {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            try {
                testCodecsAndCellular();
                testBiomeModifiersAndRepalettes();
                testDataOverlays();
                testHostCallWithoutScope();
            } finally {
                Mc264BiomeModifiers.reset();
                Mc264CustomFeatures.reset();
            }
        }

        private static void testCodecsAndCellular() {
            Mc264CustomFeatures.MarrowFeature mf = Mc264CustomFeatures.MarrowFeature.MAP_CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"id\":\"ru:redwood\",\"variant\":4,\"params\":{\"tall\":true}}"))
                .getOrThrow();
            checkEq(Xxh64.hash("ru:redwood"), mf.idHash(), "MarrowFeature idHash");
            checkEq(4, mf.variant(), "MarrowFeature variant");
            check("{\"tall\":true}".equals(mf.params()), "MarrowFeature object params serialized");

            check(Mc264CustomFeatures.NoiseSlopeFilter.MAP_CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString("{\"min_slope\":5,\"max_slope\":2}"))
                .isError(), "NoiseSlopeFilter rejects min > max");

            Mc264CustomFeatures.setActiveConfig(Mc264WorldgenConfig.fromMap(Map.of("ru.flag", "false")));
            Mc264CustomFeatures.ConfigConditionFilter c1 = new Mc264CustomFeatures.ConfigConditionFilter("ru.flag", true, false);
            Mc264CustomFeatures.ConfigConditionFilter c2 = new Mc264CustomFeatures.ConfigConditionFilter("ru.flag", true, true);
            check(!c1.shouldPlace(null, null, null), "config_condition false");
            check(c2.shouldPlace(null, null, null), "config_condition inverted true");

            MarrowCellularDensityFunction cell = MarrowCellularDensityFunction.MAP_CODEC.codec()
                .parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"cell_size\":500,\"jitter\":0.75,\"salt\":1370549,\"cell_range\":[0.9,1.0],\"y_range\":[-64,-1]}"))
                .getOrThrow();
            MarrowCellularDensityFunction.setActiveWorldSeed(4242L);
            var sampler = cell.compileSampler(null);
            for (int gx = 0; gx < 10; gx++) {
                int bx = gx * 500 + 17;
                double raw = Mc264BiomeRegions.sampleCellular(4242L, 1370549L, bx, -32, 23, 500, 0, 0.75, 0.0);
                float want = raw >= 0.9 ? 1.0f : 0.0f;
                check(sampler.sampleValue(null, bx, -32, 23) == want, "cellular mask matches Mc264BiomeRegions");
                check(sampler.sampleValue(null, bx, 10, 23) == 0.0f, "cellular mask 0 above y_range");
            }

            // Property-preserving block swap (oak_stairs -> spruce_stairs).
            BlockState oakStair = Blocks.OAK_STAIRS.defaultBlockState()
                .setValue(StairBlock.FACING, Direction.EAST)
                .setValue(StairBlock.HALF, Half.TOP);
            Mc264BiomeModifiers.BiomeBlockSwapProcessor swap = new Mc264BiomeModifiers.BiomeBlockSwapProcessor(
                List.of(),
                Map.of(Identifier.parse("minecraft:oak_stairs"), Identifier.parse("minecraft:spruce_stairs")),
                true, "", true, false);
            StructureTemplate.StructureBlockInfo info = swap.processBlock(
                null, BlockPos.ZERO, BlockPos.ZERO, BlockPos.ZERO,
                new StructureTemplate.StructureBlockInfo(BlockPos.ZERO, oakStair, null),
                new StructurePlaceSettings());
            check(info.state().is(Blocks.SPRUCE_STAIRS), "swapped to spruce_stairs");
            check(info.state().getValue(StairBlock.FACING) == Direction.EAST
                && info.state().getValue(StairBlock.HALF) == Half.TOP, "preserved stair facing and half");
        }

        private static void testBiomeModifiersAndRepalettes() {
            Mc264BiomeModifiers.reset();
            Feature fDummy = new Mc264CustomFeatures.MarrowFeature(Identifier.parse("moda:f"), 0, "");
            MappedRegistry<PlacedFeature> pfReg = new MappedRegistry<>(Registries.PLACED_FEATURE, Lifecycle.stable());
            Holder.Reference<PlacedFeature> pfOld = reg(pfReg, "minecraft:trees_birch", new PlacedFeature(Holder.direct(fDummy), List.of()));
            Holder.Reference<PlacedFeature> pfNew = reg(pfReg, "moda:trees_aspen", new PlacedFeature(Holder.direct(fDummy), List.of()));
            Holder.Reference<PlacedFeature> pfAdd = reg(pfReg, "moda:grass_sprouts", new PlacedFeature(Holder.direct(fDummy), List.of()));
            Holder.Reference<PlacedFeature> pfOff = reg(pfReg, "moda:disabled_feat", new PlacedFeature(Holder.direct(fDummy), List.of()));
            pfReg.freeze();

            BiomeGenerationSettings birchGen = new BiomeGenerationSettings.PlainBuilder()
                .addFeature(GenerationStep.Decoration.VEGETAL_DECORATION, pfOld)
                .build();
            BiomeGenerationSettings plainsGen = new BiomeGenerationSettings.PlainBuilder().build();
            MappedRegistry<Biome> biomeReg = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
            reg(biomeReg, "minecraft:birch_forest", makeBiome(birchGen));
            reg(biomeReg, "minecraft:plains", makeBiome(plainsGen));
            biomeReg.freeze();

            List<Registry<?>> all = new ArrayList<>();
            for (Registry<?> r : BuiltInRegistries.REGISTRY) all.add(r);
            all.add(pfReg);
            all.add(biomeReg);
            RegistryAccess access = new RegistryAccess.ImmutableRegistryAccess(all);

            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountSingle(vp, 0, "data/moda/marrow_worldgen/biome_modifiers.json", """
                {
                  "replace_features": [
                    { "biomes": ["minecraft:birch_forest"], "step": "vegetal_decoration", "from": "minecraft:trees_birch", "to": "moda:trees_aspen" }
                  ],
                  "add_features": [
                    { "biomes": ["minecraft:birch_forest"], "step": "vegetal_decoration", "features": ["moda:grass_sprouts", "moda:grass_sprouts"] },
                    { "biomes": ["minecraft:birch_forest"], "step": "vegetal_decoration", "features": ["moda:disabled_feat"], "config_key": "moda.off", "config_default": false }
                  ]
                }
                """);
            mountSingle(vp, 1, "data/moda/marrow_worldgen/structure_repalettes.json", """
                {
                  "entries": [
                    { "templates": ["minecraft:shipwreck/"], "replacements": { "minecraft:oak_planks": "minecraft:dark_oak_planks" } }
                  ]
                }
                """);

            long ep0 = Mc264BiomeRegions.featureEpoch();
            Mc264BiomeModifiers.ApplyResult res = Mc264BiomeModifiers.apply(
                access, 99L, vp, Mc264WorldgenConfig.EMPTY, null);
            checkEq(1, res.biomesModified(), "1 biome modified");
            checkEq(1, res.featuresAdded(), "1 feature added (deduped)");
            checkEq(1, res.featuresReplaced(), "1 feature replaced");
            checkEq(1, res.structureRepalettes(), "1 repalette");
            checkEq(1, res.disabled(), "1 disabled");
            check(Mc264BiomeRegions.featureEpoch() > ep0, "feature epoch bumped");

            List<HolderSet<PlacedFeature>> out = Mc264BiomeModifiers.filterFeatures(birchGen.features(), birchGen);
            HolderSet<PlacedFeature> veg = out.get(GenerationStep.Decoration.VEGETAL_DECORATION.ordinal());
            checkEq(2, veg.size(), "vegetal_decoration has [aspen, sprouts]");
            check(veg.get(0) == pfNew && veg.get(1) == pfAdd, "replaced + added order");
            check(!Mc264BiomeModifiers.filterHasFeature(true, birchGen, pfOld.value()), "hasFeature old=false");
            check(Mc264BiomeModifiers.filterHasFeature(false, birchGen, pfNew.value()), "hasFeature new=true");
            check(!Mc264BiomeModifiers.filterHasFeature(false, birchGen, pfOff.value()), "hasFeature disabled=false");
            check(Mc264BiomeModifiers.filterFeatures(plainsGen.features(), plainsGen) == plainsGen.features(), "plains untouched");

            StructurePlaceSettings base = new StructurePlaceSettings();
            StructurePlaceSettings ship = Mc264BiomeModifiers.applyRepalettes(base, "shipwreck/with_mast");
            check(ship != base && ship.getProcessors().size() == 1 && base.getProcessors().isEmpty(),
                "shipwreck repalette appended to copy without mutating original");
            check(Mc264BiomeModifiers.applyRepalettes(base, "igloo/top") == base, "non-matching template untouched");
        }

        private static void testDataOverlays() throws IOException {
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            mountSingle(vp, 0, "data/moda/marrow_worldgen/data_overlays.json", """
                {
                  "overlays": [
                    { "id": "taller_oaks", "config_key": "moda.taller_oaks", "config_default": true },
                    { "id": "off_pack", "config_key": "moda.off_pack", "config_default": false }
                  ]
                }
                """);
            mountSingle(vp, 1, "data/moda/marrow_worldgen/overlays/taller_oaks/minecraft/worldgen/feature/oak.json",
                "{\"type\":\"marrow:feature\",\"id\":\"moda:tall_oak\"}");
            mountSingle(vp, 2, "data/moda/marrow_worldgen/overlays/taller_oaks/minecraft/worldgen/feature/evil.json",
                "{\"type\":\"evil:codec\"}");
            mountSingle(vp, 3, "data/moda/marrow_worldgen/overlays/off_pack/minecraft/worldgen/feature/birch.json",
                "{\"type\":\"marrow:feature\",\"id\":\"moda:tall_birch\"}");

            PackLocationInfo loc = new PackLocationInfo(
                MarrowPackResources.PACK_ID, Component.literal("Marrow"), PackSource.BUILT_IN, Optional.empty());
            List<PackResources> enabled = Mc264BiomeModifiers.openEnabledDataOverlays(loc, vp, Mc264WorldgenConfig.EMPTY, null);
            checkEq(1, enabled.size(), "only enabled overlay mounted");
            PackResources ov = enabled.get(0);
            IoSupplier<InputStream> ok = ov.getResource(PackType.SERVER_DATA, Identifier.parse("minecraft:worldgen/feature/oak.json"));
            check(ok != null, "overlay serves safe target JSON");
            try (InputStream in = ok.get()) {
                check(new String(in.readAllBytes(), StandardCharsets.UTF_8).contains("moda:tall_oak"), "overlay content matches");
            }
            check(ov.getResource(PackType.SERVER_DATA, Identifier.parse("minecraft:worldgen/feature/evil.json")) == null,
                "overlay filters out unsafe codec JSON");
            check(ov.getResource(PackType.CLIENT_RESOURCES, Identifier.parse("minecraft:worldgen/feature/oak.json")) == null,
                "overlay ignores CLIENT_RESOURCES");

            List<PackResources> disabled = Mc264BiomeModifiers.openEnabledDataOverlays(
                loc, vp, Mc264WorldgenConfig.fromMap(Map.of("moda.taller_oaks", "false")), null);
            checkEq(0, disabled.size(), "config_key=false disables overlay");
        }

        private static void testHostCallWithoutScope() {
            byte[] in16 = new byte[16];
            byte[] out4 = new byte[4];
            checkEq(4, Mc264CustomFeatures.hcFeatureGetBlock(in16, 16, out4, 4), "get_block outside scope returns 4B");
            checkEq(0, HostCallCodec.getLe32(out4, 0), "get_block outside scope returns air (0)");
            byte[] in20 = new byte[20];
            byte[] out1 = new byte[1];
            checkEq(1, Mc264CustomFeatures.hcFeatureSetBlock(null, in20, 20, out1, 1), "set_block outside scope returns 1B");
            checkEq(0, out1[0], "set_block outside scope returns false");
            checkEq(HostCallCodec.HC_ERR_BAD_ARG, Mc264CustomFeatures.hcPlaceFeature(null, in16, 16, out1, 1), "place_feature bad len");
        }

        private static Biome makeBiome(BiomeGenerationSettings bgs) {
            return new Biome.BiomeBuilder()
                .hasPrecipitation(true).temperature(0.6f).downfall(0.6f)
                .specialEffects(new BiomeSpecialEffects.Builder().waterColor(0x3F76E4).build())
                .mobSpawnSettings(MobSpawnSettings.EMPTY)
                .generationSettings(bgs)
                .build();
        }

        private static <T> Holder.Reference<T> reg(MappedRegistry<T> r, String id, T val) {
            return r.register(ResourceKey.create(r.key(), Identifier.parse(id)), val, RegistrationInfo.BUILT_IN);
        }

        private static void mountSingle(VirtualPackV2 vp, int slot, String path, String content) {
            byte[] p = path.getBytes(StandardCharsets.UTF_8);
            byte[] d = content.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream arena = new ByteArrayOutputStream();
            arena.write(p, 0, p.length);
            arena.write(d, 0, d.length);
            while ((arena.size() & 63) != 0) arena.write(0);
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