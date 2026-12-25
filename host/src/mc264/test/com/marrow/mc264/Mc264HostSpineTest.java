package com.marrow.mc264;

import com.marrow.hostcore.BulkNetScheduler;
import com.marrow.hostcore.ContainerTransfer;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import com.marrow.hostcore.PackSyncCodec;
import com.marrow.hostcore.VersionPolicy;
import com.marrow.hostcore.VirtualPackV2;
import com.marrow.hostcore.WorldIdentity;
import com.marrow.hostcore.Xxh64;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.InBedChatScreen;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.KnownPack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * Direct-typed Minecraft {@code 26.4.1} unit tests for {@link MarrowPayload} pre-allocation caps,
 * {@link Mc264Adapter#wrapPayloadCodec}, {@link MarrowPackResources#knownPackVersion}, and
 * {@link Mc264Adapter#onServerCustomPayload} unauthenticated {@code player == null} filtering.
 *
 * <p>Matches {@link Mc264StackSerializerTest}: when {@code MARROW_MC264_CP} is a compile-only
 * classpath missing {@code netty-codec-base}, the Netty/packet-codec checks report {@code SKIPPED}
 * instead of failing {@code Identifier.<clinit>}. Pass {@code MARROW_MC264_RUNTIME_CP} to run them.
 */
public final class Mc264HostSpineTest {
    private static final String[] REQUIRED_NET_RESOURCES = {
        "io/netty/handler/codec/EncoderException.class",
        "io/netty/handler/codec/DecoderException.class",
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class"
    };

    private static final String[] REQUIRED_BOOTSTRAP_RESOURCES = {
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int passed;

    private Mc264HostSpineTest() {}

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
    }

    private static void checkThrowsIae(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError("FAIL (expected IllegalArgumentException): " + msg);
    }

    private static boolean hasRuntimeResources(String[] resources) {
        ClassLoader cl = Mc264HostSpineTest.class.getClassLoader();
        for (String res : resources) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        if (!hasRuntimeResources(REQUIRED_NET_RESOURCES)) {
            System.out.println(
                "[Mc264HostSpineTest] SKIPPED: compile-only MARROW_MC264_CP (set MARROW_MC264_RUNTIME_CP for netty-codec/logging)"
            );
            return;
        }
        Runner.runAll();
        if (hasRuntimeResources(REQUIRED_BOOTSTRAP_RESOURCES)) {
            BootstrapRunner.runAll();
        }
        System.out.println("[Mc264HostSpineTest] PASS (" + passed + " checks)");
    }

    /** Isolated holder exercising real Minecraft 26.4.1 Bootstrap and RegistryDataLoader (no window). */
    private static final class BootstrapRunner {
        private BootstrapRunner() {}

        static void runAll() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            Runner.testMarrowMobEffectAndParticleHandles();

            // 1. Verify VirtualPackV2 standalone 26.4.1 defaults match live 26.4.1 registries 1:1.
            Set<String> expectedDirs = new LinkedHashSet<>();
            for (List<RegistryDataLoader.RegistryData<?>> list : List.of(
                RegistryDataLoader.WORLD_REGISTRIES,
                RegistryDataLoader.DIMENSION_REGISTRIES,
                RegistryDataLoader.RELOADABLE_REGISTRIES
            )) {
                for (RegistryDataLoader.RegistryData<?> rd : list) {
                    String p = rd.key().identifier().getPath();
                    if (!"recipe".equals(p) && !"advancement".equals(p) && !"loot_table".equals(p)) {
                        expectedDirs.add(p + "/");
                    }
                }
            }
            check(expectedDirs.equals(VirtualPackV2.defaultRegistryDataDirs264()),
                "defaultRegistryDataDirs264 matches live RegistryDataLoader (" + expectedDirs.size() + ")");

            Set<String> expectedFeatures = new LinkedHashSet<>();
            for (Identifier id : BuiltInRegistries.FEATURE_TYPE.keySet()) {
                expectedFeatures.add(id.getPath());
            }
            check(expectedFeatures.equals(VirtualPackV2.defaultFeatureTypes264()),
                "defaultFeatureTypes264 matches live BuiltInRegistries.FEATURE_TYPE (" + expectedFeatures.size() + ")");

            Set<String> expectedPlacements = new LinkedHashSet<>();
            for (Identifier id : BuiltInRegistries.PLACEMENT_MODIFIER_TYPE.keySet()) {
                expectedPlacements.add(id.getPath());
            }
            check(expectedPlacements.equals(VirtualPackV2.defaultPlacementModifierTypes264()),
                "defaultPlacementModifierTypes264 matches live BuiltInRegistries.PLACEMENT_MODIFIER_TYPE ("
                    + expectedPlacements.size() + ")");

            check(DimensionType.MIN_Y == -2032 && DimensionType.MAX_Y == 2031,
                "DimensionType MIN_Y/MAX_Y match VirtualPackV2 bounds (" + DimensionType.MIN_Y + ".." + DimensionType.MAX_Y + ")");

            // 2. Load a synthetic 26.4.1 worldgen datapack through MarrowPackResources + real RegistryDataLoader.
            String vanillaOverworldSettings;
            String vanillaOverworldDimType;
            try (var in1 = Mc264HostSpineTest.class.getClassLoader()
                    .getResourceAsStream("data/minecraft/worldgen/noise_settings/overworld.json");
                 var in2 = Mc264HostSpineTest.class.getClassLoader()
                    .getResourceAsStream("data/minecraft/dimension_type/overworld.json")) {
                vanillaOverworldSettings = new String(in1.readAllBytes(), StandardCharsets.UTF_8);
                vanillaOverworldDimType = new String(in2.readAllBytes(), StandardCharsets.UTF_8);
            }
            String patchedOverworldSettings = vanillaOverworldSettings.replace(
                "\"function\": \"minecraft:overworld/erosion\"",
                "\"function\": \"testgen:overworld/base_erosion\""
            ).replace(
                "\"material_rule\": \"minecraft:overworld\"",
                "\"material_rule\": \"testgen:surface\""
            );

            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            Runner.mountEntries(vp, 0, List.of(
                new String[] {
                    "data/testgen/worldgen/density_function/overworld/base_erosion.json",
                    "{\"type\":\"minecraft:abs\",\"input\":\"minecraft:overworld/erosion\"}"
                },
                new String[] {
                    "data/testgen/worldgen/material_condition/is_floor.json",
                    "{\"type\":\"minecraft:stone_depth\",\"add_surface_depth\":true,\"offset\":0,"
                        + "\"secondary_depth_range\":0,\"surface_type\":\"floor\"}"
                },
                new String[] {
                    "data/testgen/worldgen/material_rule/surface.json",
                    "{\"type\":\"minecraft:condition\",\"if_true\":\"testgen:is_floor\","
                        + "\"then_run\":{\"type\":\"minecraft:block\",\"result_state\":\"minecraft:stone\"}}"
                },
                new String[] {
                    "data/minecraft/worldgen/noise_settings/overworld.json",
                    patchedOverworldSettings
                },
                new String[] {
                    "data/testgen/worldgen/feature/marker.json",
                    "{\"type\":\"minecraft:no_op\"}"
                },
                new String[] {
                    "data/testgen/worldgen/configured_feature/legacy_ore.json",
                    "{\"type\":\"minecraft:ore\",\"config\":{\"size\":6,\"discard_chance_on_air_exposure\":0.0,"
                        + "\"targets\":[{\"target\":{\"predicate_type\":\"minecraft:tag_match\","
                        + "\"tag\":\"minecraft:stone_ore_replaceables\"},\"state\":{\"Name\":\"minecraft:iron_ore\"}}]}}"
                },
                new String[] {
                    "data/testgen/worldgen/placed_feature/marker_placed.json",
                    "{\"feature\":\"testgen:marker\",\"placement\":[]}"
                },
                new String[] {
                    "data/testgen/worldgen/placed_feature/inline_placed.json",
                    "{\"feature\":{\"type\":\"minecraft:no_op\"},\"placement\":["
                        + "{\"type\":\"minecraft:random_chance\",\"chance\":0.25},"
                        + "{\"type\":\"minecraft:offset\",\"x\":1,\"y\":0,\"z\":-1},"
                        + "{\"type\":\"minecraft:height_range\",\"height\":{\"relative_to_sea_level\":-10}}]}"
                },
                new String[] {
                    "data/testgen/worldgen/placed_feature/clay_ref.json",
                    "{\"feature\":\"minecraft:disk_clay\",\"placement\":[{\"type\":\"minecraft:in_square\"}]}"
                },
                new String[] {
                    "data/testgen/worldgen/placed_feature/legacy_ore_placed.json",
                    "{\"feature\":\"testgen:legacy_ore\",\"placement\":[{\"type\":\"minecraft:in_square\"}]}"
                },
                new String[] {
                    "data/testgen/worldgen/biome/skylands.json",
                    "{\"carvers\":[],\"downfall\":0.5,\"effects\":{\"water_color\":\"#3f76e4\"},"
                        + "\"features\":[[],[],[],[],[],[],[],[],[],[],[\"testgen:marker_placed\","
                        + "\"testgen:inline_placed\",\"testgen:clay_ref\",\"testgen:legacy_ore_placed\"]],"
                        + "\"has_precipitation\":false,\"temperature\":0.6}"
                },
                new String[] {
                    "data/testgen/tags/worldgen/biome/has_camp.json",
                    "{\"values\":[\"testgen:skylands\"]}"
                },
                new String[] {
                    "data/testgen/worldgen/processor_list/empty_proc.json",
                    "{\"processors\":[]}"
                },
                new String[] {
                    "data/testgen/worldgen/template_pool/camp_pool.json",
                    "{\"fallback\":\"minecraft:empty\",\"elements\":[{\"weight\":1,"
                        + "\"element\":{\"element_type\":\"minecraft:empty_pool_element\"}}]}"
                },
                new String[] {
                    "data/testgen/worldgen/structure/camp.json",
                    "{\"type\":\"minecraft:jigsaw\",\"biomes\":\"#testgen:has_camp\",\"step\":\"surface_structures\","
                        + "\"spawn_overrides\":{},\"start_pool\":\"testgen:camp_pool\",\"size\":1,"
                        + "\"start_height\":{\"absolute\":0},\"max_distance_from_center\":64,"
                        + "\"use_expansion_hack\":false}"
                },
                new String[] {
                    "data/testgen/worldgen/structure_set/camps.json",
                    "{\"structures\":[{\"structure\":\"testgen:camp\",\"weight\":1}],"
                        + "\"placement\":{\"type\":\"minecraft:random_spread\",\"salt\":4242,\"spacing\":24,\"separation\":8}}"
                },
                new String[] {
                    "data/testgen/dimension_type/sky_type.json",
                    vanillaOverworldDimType
                },
                new String[] {
                    "data/testgen/worldgen/world_preset/all_skylands.json",
                    "{\"dimensions\":{\"minecraft:overworld\":{\"type\":\"testgen:sky_type\","
                        + "\"generator\":{\"type\":\"minecraft:noise\",\"biome_source\":{\"type\":\"minecraft:fixed\","
                        + "\"biome\":\"testgen:skylands\"},\"settings\":\"minecraft:overworld\"}}}}"
                },
                new String[] {
                    "data/testgen/dimension/sky_dim.json",
                    "{\"type\":\"testgen:sky_type\",\"generator\":{\"type\":\"minecraft:noise\","
                        + "\"biome_source\":{\"type\":\"minecraft:fixed\",\"biome\":\"testgen:skylands\"},"
                        + "\"settings\":\"minecraft:overworld\"}}"
                },
                new String[] {
                    "data/testgen/predicate/always_ok.json",
                    "{\"type\":\"minecraft:random_chance\",\"chance\":1.0}"
                },
                new String[] {
                    "data/testgen/loot_table/chests/camp.json",
                    "{\"type\":\"minecraft:chest\",\"pools\":[{\"rolls\":1,\"condition\":\"testgen:always_ok\","
                        + "\"entries\":[{\"type\":\"minecraft:item\",\"name\":\"minecraft:diamond\","
                        + "\"modifier\":{\"type\":\"minecraft:set_custom_data\",\"tag\":{\"type\":\"testgen:relic\"}}}]}]}"
                },
                new String[] {
                    "data/c/worldgen/biome_colors.json",
                    "{\"testgen:skylands\":\"#88ccff\"}"
                },
                new String[] {
                    "data/c/worldgen/structure_icons.json",
                    "{\"testgen:camp\":\"testgen:icon\"}"
                },
                new String[] {
                    "data/mekanism/worldgen/feature/bad_ore.json",
                    "{\"type\":\"mekanism:ore\"}"
                }
            ));
            MarrowPackResources.syncRuntimeRegistries(vp);
            check(vp.unloadedServerData().size() == 1
                    && vp.unloadedServerData().containsKey("data/mekanism/worldgen/feature/bad_ore.json"),
                "only mekanism:ore is excluded before RegistryDataLoader, got: " + vp.unloadedServerData());

            PackLocationInfo loc = new PackLocationInfo(
                MarrowPackResources.PACK_ID,
                Component.literal("Marrow Virtual Pack"),
                PackSource.BUILT_IN,
                Optional.of(new KnownPack(
                    McntDefs.KNOWN_PACK_NAMESPACE, McntDefs.KNOWN_PACK_ID, MarrowPackResources.knownPackVersion(vp)
                ))
            );
            try (MultiPackResourceManager rm = new MultiPackResourceManager(
                PackType.SERVER_DATA,
                List.of(ServerPacksSource.createVanillaPackSource().fullResources(), new MarrowPackResources(loc, vp))
            )) {
                LayeredRegistryAccess<RegistryLayer> layers = RegistryLayer.createRegistryAccess();
                RegistryAccess.Frozen staticAccess = layers.getLayer(RegistryLayer.STATIC);
                List<Registry.PendingTags<?>> staticTags = TagLoader.loadTagsForExistingRegistries(rm, staticAccess);
                List<HolderLookup.RegistryLookup<?>> worldLookups =
                    TagLoader.buildUpdatedLookups(layers.getAccessForLoading(RegistryLayer.WORLD), staticTags);
                RegistryAccess.Frozen worldRegs = RegistryDataLoader
                    .load(rm, worldLookups, RegistryDataLoader.WORLD_REGISTRIES, Runnable::run)
                    .join();
                layers = layers.replaceFrom(RegistryLayer.WORLD, worldRegs);

                check(worldRegs.lookupOrThrow(Registries.BIOME).containsKey(Identifier.fromNamespaceAndPath("testgen", "skylands")),
                    "RegistryDataLoader froze testgen:skylands biome");
                check(worldRegs.lookupOrThrow(Registries.DENSITY_FUNCTION)
                        .containsKey(Identifier.fromNamespaceAndPath("testgen", "overworld/base_erosion")),
                    "RegistryDataLoader froze testgen:overworld/base_erosion density_function");
                check(worldRegs.lookupOrThrow(Registries.MATERIAL_RULE)
                        .containsKey(Identifier.fromNamespaceAndPath("testgen", "surface")),
                    "RegistryDataLoader froze testgen:surface material_rule");
                check(worldRegs.lookupOrThrow(Registries.FEATURE)
                        .containsKey(Identifier.fromNamespaceAndPath("testgen", "marker")),
                    "RegistryDataLoader froze testgen:marker native feature");
                check(worldRegs.lookupOrThrow(Registries.FEATURE)
                        .containsKey(Identifier.fromNamespaceAndPath("testgen", "legacy_ore")),
                    "RegistryDataLoader froze translated testgen:legacy_ore feature");
                check(!worldRegs.lookupOrThrow(Registries.FEATURE)
                        .containsKey(Identifier.fromNamespaceAndPath("mekanism", "bad_ore")),
                    "RegistryDataLoader omitted filtered mekanism:bad_ore");
                check(worldRegs.lookupOrThrow(Registries.PLACED_FEATURE)
                        .containsKey(Identifier.fromNamespaceAndPath("testgen", "inline_placed")),
                    "RegistryDataLoader froze testgen:inline_placed");
                check(worldRegs.lookupOrThrow(Registries.STRUCTURE)
                        .containsKey(Identifier.fromNamespaceAndPath("testgen", "camp")),
                    "RegistryDataLoader froze testgen:camp structure");
                check(worldRegs.lookupOrThrow(Registries.WORLD_PRESET)
                        .containsKey(Identifier.fromNamespaceAndPath("testgen", "all_skylands")),
                    "RegistryDataLoader froze testgen:all_skylands world_preset");

                List<HolderLookup.RegistryLookup<?>> dimLookups =
                    TagLoader.buildUpdatedLookups(layers.getAccessForLoading(RegistryLayer.DIMENSIONS), staticTags);
                RegistryAccess.Frozen dimRegs = RegistryDataLoader
                    .load(rm, dimLookups, RegistryDataLoader.DIMENSION_REGISTRIES, Runnable::run)
                    .join();
                check(dimRegs.lookupOrThrow(Registries.LEVEL_STEM)
                        .containsKey(Identifier.fromNamespaceAndPath("testgen", "sky_dim")),
                    "RegistryDataLoader froze testgen:sky_dim dimension");
                layers = layers.replaceFrom(RegistryLayer.DIMENSIONS, dimRegs);

                List<HolderLookup.RegistryLookup<?>> reloadLookups =
                    TagLoader.buildUpdatedLookups(layers.getAccessForLoading(RegistryLayer.RELOADABLE), staticTags);
                RegistryAccess.Frozen reloadRegs = RegistryDataLoader
                    .load(rm, reloadLookups, RegistryDataLoader.RELOADABLE_REGISTRIES, Runnable::run)
                    .join();
                check(reloadRegs.lookupOrThrow(Registries.PREDICATE)
                        .containsKey(Identifier.fromNamespaceAndPath("testgen", "always_ok")),
                    "RegistryDataLoader froze testgen:always_ok predicate");
                check(reloadRegs.lookupOrThrow(Registries.LOOT_TABLE)
                        .containsKey(Identifier.fromNamespaceAndPath("testgen", "chests/camp")),
                    "RegistryDataLoader froze testgen:chests/camp loot_table");
            }
            Runner.testPublishedWorldlyContainerWithRealHopper();
        }
    }

    /** Isolated holder so {@code main} can skip before verifying/initializing Minecraft classes. */
    private static final class Runner {
        private Runner() {}

        static void runAll() throws Exception {
            testMarrowPayloadCodecBounds();
            testWrapPayloadCodecC2sAndS2c();
            testMarrowPackResourcesKnownPackVersion();
            testOnServerCustomPayloadRejectsNullPlayer();
            testPlainChatScreenClassification();
            testForcedColumnsAndMirrorWarning();
        }

        private static void testMarrowMobEffectAndParticleHandles() {
            McntDefs.EffectDef comfort = new McntDefs.EffectDef(
                1, "farmersdelight:comfort", Xxh64.hash("farmersdelight:comfort"),
                0, 0, 0xDDF3F5FF, McntDefs.EFF_BENEFICIAL, false, 80, 0);
            MarrowMobEffect me = new MarrowMobEffect(comfort);
            check(me.getColor() == 0x00DDF3F5, "MarrowMobEffect converts RGBA8 to RGB24");
            check(me.isBeneficial() && !me.isInstantaneous(), "MarrowMobEffect beneficial non-instant");
            check(me.shouldApplyEffectTickThisTick(80, 0) && !me.shouldApplyEffectTickThisTick(79, 0),
                "MarrowMobEffect honors tickInterval=80");

            McntDefs.EffectDef passive = new McntDefs.EffectDef(
                2, "demo:passive", 2L, 0, 0, 0x112233FF, McntDefs.EFF_NEUTRAL, false, 0, 0);
            check(!new MarrowMobEffect(passive).shouldApplyEffectTickThisTick(20, 0),
                "MarrowMobEffect tickInterval=0 does not tick");

            McntDefs.EffectDef instant = new McntDefs.EffectDef(
                3, "demo:zap", 3L, 0, 0, 0xFF0000FF, McntDefs.EFF_HARMFUL, true, 0, 0);
            MarrowMobEffect mi = new MarrowMobEffect(instant);
            check(mi.isInstantaneous() && mi.shouldApplyEffectTickThisTick(1, 0),
                "MarrowMobEffect instant ticks when duration >= 1");

            check(Mc264Particles.handlesReady(), "Mc264Particles resolved ParticleResources handles");
        }

        private static void testPublishedWorldlyContainerWithRealHopper() {
            HolderLookup.Provider worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadableLookup = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> pending
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadableLookup)) {
                pending.apply();
            }
            com.marrow.hostcore.PublishedSlotTable table = new com.marrow.hostcore.PublishedSlotTable();
            java.util.HashMap<Integer, net.minecraft.core.component.DataComponentPatch> patches = new java.util.HashMap<>();
            java.util.HashMap<net.minecraft.core.component.DataComponentPatch, Integer> patchIds = new java.util.HashMap<>();
            int[] nextMeta = { 1 };
            int[] internCalls = { 0 };
            Mc264PublishedContainers.StackBridge sb = new Mc264PublishedContainers.StackBridge() {
                @Override
                public long itemHash(net.minecraft.world.item.Item item) {
                    Identifier key = BuiltInRegistries.ITEM.getKey(item);
                    return key != null ? Xxh64.hash(key.toString()) : 0L;
                }

                @Override
                public net.minecraft.world.item.Item resolveItem(long h) {
                    for (net.minecraft.world.item.Item it : BuiltInRegistries.ITEM) {
                        Identifier key = BuiltInRegistries.ITEM.getKey(it);
                        if (key != null && Xxh64.hash(key.toString()) == h) {
                            return it;
                        }
                    }
                    return null;
                }

                @Override
                public int internMeta(net.minecraft.world.item.ItemStack stack) {
                    internCalls[0]++;
                    net.minecraft.core.component.DataComponentPatch p = stack.getComponentsPatch();
                    if (p.isEmpty()) {
                        return 0;
                    }
                    Integer id = patchIds.get(p);
                    if (id == null) {
                        id = Integer.valueOf(nextMeta[0]++);
                        patchIds.put(p, id);
                        patches.put(id, p);
                    }
                    return id.intValue();
                }

                @Override
                public net.minecraft.world.item.ItemStack buildStack(
                    net.minecraft.world.item.Item item, long h, int count, int metaId
                ) {
                    if (metaId == 0) {
                        return new net.minecraft.world.item.ItemStack(item, count);
                    }
                    net.minecraft.core.component.DataComponentPatch p = patches.get(Integer.valueOf(metaId));
                    if (p == null) {
                        return null;
                    }
                    return new net.minecraft.world.item.ItemStack(BuiltInRegistries.ITEM.wrapAsHolder(item), count, p);
                }

                @Override
                public boolean hasJvmMeta(int metaId) {
                    return patches.containsKey(Integer.valueOf(metaId));
                }

                @Override
                public void warn(String code, String message) {}
            };

            Mc264PublishedContainers mgr = new Mc264PublishedContainers(table, sb);
            long owner = 0x481L;
            long diamondH = Xxh64.hash("minecraft:diamond");
            long cobbleH = Xxh64.hash("minecraft:cobblestone");

            // Slot 0: plain-only, UP insert, DOWN extract, limit=3 (below 64).
            check(table.publishSlot(owner, 0, 2, 64, 3, 1,
                new com.marrow.hostcore.PublishedSlotTable.SlotSpec(0, 1 << 1, 1 << 0, 0, 0, 3, 0L, 0, 0L, 0, 0L)).ok(),
                "publish slot 0");
            // Slot 1: extract-only DOWN with 5 diamonds (tests origCount > 1 silent rollback).
            check(table.publishSlot(owner, 0, 2, 64, 3, 1,
                new com.marrow.hostcore.PublishedSlotTable.SlotSpec(1, 0, 1 << 0, 0, 5, 64, diamondH, 0, 0L, 0, 0L)).ok(),
                "publish slot 1");
            // Slot 2: extract-only DOWN with 1 diamond (tests origCount == 1 setItem rollback on extract-only slot).
            check(table.publishSlot(owner, 0, 2, 64, 3, 1,
                new com.marrow.hostcore.PublishedSlotTable.SlotSpec(2, 0, 1 << 0, 0, 1, 64, diamondH, 0, 0L, 0, 0L)).ok(),
                "publish slot 2");
            // Slot 3: ALLOW_COMPONENTS, NORTH insert, DOWN extract.
            check(table.publishSlot(owner, 0, 2, 64, 3, 1,
                new com.marrow.hostcore.PublishedSlotTable.SlotSpec(
                    3, 1 << 2, 1 << 0, com.marrow.hostcore.PublishedSlotTable.FLAG_ALLOW_COMPONENTS,
                    0, 64, 0L, 0, 0L, 0, 0L)).ok(),
                "publish slot 3");

            net.minecraft.world.WorldlyContainer wc = mgr.getContainer(null, 0, 2, 64, 3);
            check(wc != null, "getContainer returns live WorldlyContainer");

            // Non-plain named diamond is rejected on plain-only slot 0 WITHOUT calling internMeta.
            net.minecraft.world.item.ItemStack named = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND, 1);
            named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, Component.literal("Shiny"));
            net.minecraft.world.item.ItemStack remNamed = net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(
                null, wc, named.copy(), net.minecraft.core.Direction.UP);
            check(remNamed.getCount() == 1 && internCalls[0] == 0, "plain-only rejects named stack without interning");

            // Real HopperBlockEntity.addItem inserts 1 into empty slot 0, then merges 2 more via in-place grow(), then rejects 4th.
            for (int i = 1; i <= 3; i++) {
                net.minecraft.world.item.ItemStack rem = net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(
                    null, wc, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 1),
                    net.minecraft.core.Direction.UP);
                check(rem.isEmpty(), "hopper insert #" + i + " accepted");
            }
            net.minecraft.world.item.ItemStack rem4 = net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(
                null, wc, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 1),
                net.minecraft.core.Direction.UP);
            check(rem4.getCount() == 1, "hopper insert #4 rejected at per-slot limit=3");
            check(table.snapshotSlot(0, 2, 64, 3, 0).count() == 3
                && table.snapshotSlot(0, 2, 64, 3, 0).itemHash() == cobbleH, "in-place grow committed to count=3");

            // Named diamond accepted on ALLOW_COMPONENTS slot 3 via NORTH and preserves CUSTOM_NAME on extract.
            net.minecraft.world.item.ItemStack remComp = net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(
                null, wc, named.copy(), net.minecraft.core.Direction.NORTH);
            check(remComp.isEmpty(), "ALLOW_COMPONENTS accepts named stack");
            int storedMeta = table.snapshotSlot(0, 2, 64, 3, 3).metaId();
            check(storedMeta != 0, "ALLOW_COMPONENTS stores non-zero metaId");
            mgr.flushAll();
            net.minecraft.world.item.ItemStack pulledNamed = wc.removeItem(3, 1);
            wc.setChanged();
            check(Component.literal("Shiny").equals(pulledNamed.get(net.minecraft.core.component.DataComponents.CUSTOM_NAME)),
                "extracted stack preserves CUSTOM_NAME");

            // Drain setup deltas so rollback check sees exact 0 new deltas.
            ArrayList<com.marrow.hostcore.PublishedSlotTable.Delta> drained = new ArrayList<>();
            table.drainDeltas(owner, 64, drained);
            check(drained.size() == 5, "3 cobble inserts + 1 named insert + 1 named extract");

            // Simulate exact HopperBlockEntity.tryTakeInItemFromSlot rollback into a full SimpleContainer (origCount == 5).
            net.minecraft.world.SimpleContainer fullHopper = new net.minecraft.world.SimpleContainer(1);
            fullHopper.setItem(0, new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIRT, 64));
            net.minecraft.world.item.ItemStack live5 = wc.getItem(1);
            int orig5 = live5.getCount();
            net.minecraft.world.item.ItemStack left5 = net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(
                wc, fullHopper, wc.removeItem(1, 1), null);
            check(!left5.isEmpty(), "full hopper rejects diamond");
            live5.setCount(orig5); // No setItem and no setChanged!
            mgr.flushAll();
            check(table.snapshotSlot(0, 2, 64, 3, 1).count() == 5 && table.totalPendingDeltas() == 0,
                "origCount=5 silent rollback loses 0 items and emits 0 deltas");

            // Simulate exact tryTakeInItemFromSlot rollback when origCount == 1 on extract-only slot 2.
            net.minecraft.world.item.ItemStack live1 = wc.getItem(2);
            int orig1 = live1.getCount();
            net.minecraft.world.item.ItemStack left1 = net.minecraft.world.level.block.entity.HopperBlockEntity.addItem(
                wc, fullHopper, wc.removeItem(2, 1), null);
            check(!left1.isEmpty(), "full hopper rejects last diamond");
            live1.setCount(orig1);
            wc.setItem(2, live1);
            mgr.flushAll();
            check(table.snapshotSlot(0, 2, 64, 3, 2).count() == 1 && table.totalPendingDeltas() == 0,
                "origCount=1 rollback on extract-only slot loses 0 items and emits 0 deltas");

            // Unload owner: getContainer returns null and held wrapper rejects inserts/extracts.
            mgr.unloadOwnerNow(owner);
            check(mgr.getContainer(null, 0, 2, 64, 3) == null, "getContainer returns null after owner unload");
            check(wc.getSlotsForFace(net.minecraft.core.Direction.DOWN).length == 0, "held wrapper exposes 0 slots after unload");
            check(wc.removeItem(1, 1).isEmpty(), "held wrapper removeItem returns EMPTY after unload");

            // MarrowBlock.Waterlogged inherits MarrowBlock's WorldlyContainerHolder and comparator overrides.
            check(MarrowBlock.class.isAssignableFrom(MarrowBlock.Waterlogged.class),
                "MarrowBlock.Waterlogged extends MarrowBlock");
            check(net.minecraft.world.WorldlyContainerHolder.class.isAssignableFrom(MarrowBlock.Waterlogged.class),
                "MarrowBlock.Waterlogged implements WorldlyContainerHolder");
        }

        private static void testPlainChatScreenClassification() {
            check(!Mc264ScreenFlags.isPlainChatScreen((Object) null), "null is not a plain ChatScreen");
            check(!Mc264ScreenFlags.isPlainChatScreen((Class<?>) null), "null class is not a plain ChatScreen");
            check(!Mc264ScreenFlags.isPlainChatScreen("chat"), "non-Screen is not a plain ChatScreen");
            check(Mc264ScreenFlags.isPlainChatScreen(ChatScreen.class),
                "ChatScreen is classified as a plain ChatScreen");
            check(!Mc264ScreenFlags.isPlainChatScreen(InBedChatScreen.class),
                "InBedChatScreen is excluded so sleeping chat stays open");
            check(!Mc264ScreenFlags.isPlainChatScreen(MarrowScreen.class),
                "MarrowScreen is not a plain ChatScreen");
        }

        private static void testMarrowPayloadCodecBounds() {
            CustomPacketPayload.Type<MarrowPayload> type = MarrowPayload.typeFor(PackSyncCodec.CHANNEL_PACK_SYNC);
            checkThrowsIae(() -> MarrowPayload.codecFor(type, -1), "codecFor rejects negative maxBytes");
            checkThrowsIae(
                () -> MarrowPayload.codecFor(type, MarrowPayload.MAX_PAYLOAD_BYTES + 1),
                "codecFor rejects maxBytes > 1 MiB"
            );

            StreamCodec<FriendlyByteBuf, MarrowPayload> c2s =
                MarrowPayload.codecFor(type, MarrowPayload.MAX_C2S_PAYLOAD_BYTES);

            // Exact 32,767 B succeeds both directions.
            byte[] exact = new byte[MarrowPayload.MAX_C2S_PAYLOAD_BYTES];
            exact[0] = 0x4D;
            exact[exact.length - 1] = 0x7E;
            ByteBuf encRaw = Unpooled.buffer(exact.length);
            try {
                FriendlyByteBuf buf = new FriendlyByteBuf(encRaw);
                c2s.encode(buf, new MarrowPayload(type, exact));
                MarrowPayload dec = c2s.decode(buf);
                check(Arrays.equals(exact, dec.data()), "C2S codec round-trips exact 32,767 B");
            } finally {
                encRaw.release();
            }

            // Oversized frame is rejected BEFORE readBytes/allocation (even at Integer.MAX_VALUE).
            AtomicBoolean readCalled = new AtomicBoolean(false);
            FriendlyByteBuf hugeBuf = new FriendlyByteBuf(Unpooled.EMPTY_BUFFER) {
                @Override
                public int readableBytes() {
                    return Integer.MAX_VALUE;
                }

                @Override
                public FriendlyByteBuf readBytes(byte[] dst) {
                    readCalled.set(true);
                    return this;
                }
            };
            checkThrowsIae(() -> c2s.decode(hugeBuf), "C2S codec rejects Integer.MAX_VALUE before allocating");
            check(!readCalled.get(), "C2S codec did not call readBytes on oversized frame");

            ByteBuf overRaw = Unpooled.wrappedBuffer(new byte[MarrowPayload.MAX_C2S_PAYLOAD_BYTES + 1]);
            try {
                FriendlyByteBuf overBuf = new FriendlyByteBuf(overRaw);
                checkThrowsIae(() -> c2s.decode(overBuf), "C2S codec rejects 32,768 B on decode");
                check(overBuf.readerIndex() == 0, "C2S codec leaves readerIndex at 0 on reject");
            } finally {
                overRaw.release();
            }

            // Encode also enforces maxBytes.
            ByteBuf outRaw = Unpooled.buffer(16);
            try {
                FriendlyByteBuf outBuf = new FriendlyByteBuf(outRaw);
                MarrowPayload over = new MarrowPayload(type, new byte[MarrowPayload.MAX_C2S_PAYLOAD_BYTES + 1]);
                checkThrowsIae(() -> c2s.encode(outBuf, over), "C2S codec rejects 32,768 B on encode");
                check(outBuf.writerIndex() == 0, "C2S codec writes 0 bytes on encode reject");
            } finally {
                outRaw.release();
            }

            // Default (S2C) codec keeps 1 MiB limit and rejects 1 MiB + 1.
            StreamCodec<FriendlyByteBuf, MarrowPayload> s2c = MarrowPayload.codecFor(type);
            byte[] oneMib = new byte[MarrowPayload.MAX_PAYLOAD_BYTES];
            oneMib[oneMib.length - 1] = 0x5A;
            ByteBuf s2cRaw = Unpooled.wrappedBuffer(oneMib);
            try {
                MarrowPayload dec = s2c.decode(new FriendlyByteBuf(s2cRaw));
                check(dec.data().length == MarrowPayload.MAX_PAYLOAD_BYTES && dec.data()[oneMib.length - 1] == 0x5A,
                    "S2C codec accepts 1 MiB");
            } finally {
                s2cRaw.release();
            }
            FriendlyByteBuf s2cOver = new FriendlyByteBuf(Unpooled.EMPTY_BUFFER) {
                @Override
                public int readableBytes() {
                    return MarrowPayload.MAX_PAYLOAD_BYTES + 1;
                }
            };
            checkThrowsIae(() -> s2c.decode(s2cOver), "S2C codec rejects 1 MiB + 1 before allocating");
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        private static void testWrapPayloadCodecC2sAndS2c() {
            CustomPacketPayload.FallbackProvider<FriendlyByteBuf> c2sFallback =
                id -> DiscardedPayload.codec(id, MarrowPayload.MAX_C2S_PAYLOAD_BYTES);
            CustomPacketPayload.FallbackProvider<FriendlyByteBuf> s2cFallback =
                id -> DiscardedPayload.codec(id, MarrowPayload.MAX_PAYLOAD_BYTES);

            StreamCodec c2sWrapped = Mc264Adapter.wrapPayloadCodec(c2sFallback, List.of());
            StreamCodec s2cWrapped = Mc264Adapter.wrapPayloadCodec(s2cFallback, List.of());

            for (String ch : List.of(
                PackSyncCodec.CHANNEL_PACK_SYNC,
                PackSyncCodec.CHANNEL_CFG_SYNC,
                PackSyncCodec.CHANNEL_XRAY,
                McntDefs.CHANNEL_MARROW_RAW
            )) {
                ByteBuf okBuf = Unpooled.buffer();
                try {
                    FriendlyByteBuf fb = new FriendlyByteBuf(okBuf);
                    fb.writeIdentifier(Identifier.parse(ch));
                    fb.writeBytes(new byte[MarrowPayload.MAX_C2S_PAYLOAD_BYTES]);
                    Object decoded = c2sWrapped.decode(fb);
                    check(decoded instanceof MarrowPayload mp && mp.data().length == MarrowPayload.MAX_C2S_PAYLOAD_BYTES,
                        "wrapped C2S codec accepts 32,767 B on " + ch);
                } finally {
                    okBuf.release();
                }

                ByteBuf overBuf = Unpooled.buffer();
                try {
                    FriendlyByteBuf fb = new FriendlyByteBuf(overBuf);
                    fb.writeIdentifier(Identifier.parse(ch));
                    fb.writeBytes(new byte[MarrowPayload.MAX_C2S_PAYLOAD_BYTES + 1]);
                    checkThrowsIae(() -> c2sWrapped.decode(fb), "wrapped C2S codec rejects 32,768 B on " + ch);
                } finally {
                    overBuf.release();
                }
            }

            // Wrapped S2C codec still accepts > 32,767 B (e.g. 64 KiB DATA_CHUNK / OFFER).
            ByteBuf s2cBuf = Unpooled.buffer();
            try {
                FriendlyByteBuf fb = new FriendlyByteBuf(s2cBuf);
                fb.writeIdentifier(Identifier.parse(PackSyncCodec.CHANNEL_PACK_SYNC));
                fb.writeBytes(new byte[65_536]);
                Object decoded = s2cWrapped.decode(fb);
                check(decoded instanceof MarrowPayload mp && mp.data().length == 65_536,
                    "wrapped S2C codec accepts 65,536 B on marrow:pack_sync");
            } finally {
                s2cBuf.release();
            }
        }

        private static void testMarrowPackResourcesKnownPackVersion() {
            VirtualPackV2 vp = new VirtualPackV2(HostAbi.MC_26_4_1);
            String empty = MarrowPackResources.knownPackVersion(vp);
            check(!"1.0".equals(empty), "KnownPack.version is not hardcoded 1.0");
            check("00000000000000000000000000000000".equals(empty), "empty pack digest is 32 zeros");

            vp.setRequiredPackHash(0x1122334455667788L);
            String vA = MarrowPackResources.knownPackVersion(vp);
            check(vA.length() == 32 && !vA.equals(empty), "requiredPackHash updates KnownPack.version");

            vp.setRequiredPackHash(0x8877665544332211L);
            String vB = MarrowPackResources.knownPackVersion(vp);
            check(!vB.equals(vA), "distinct requiredPackHash gives distinct KnownPack.version");

            mountSingleEntry(vp, 0, "data/demo/tags/item/ingots.json", "{\"values\":[\"minecraft:iron_ingot\"]}");
            String vData1 = MarrowPackResources.knownPackVersion(vp);
            check(!vData1.equals(vB), "server data entry updates KnownPack.version");

            mountSingleEntry(vp, 1, "assets/clientonly/lang/en_us.json", "{\"k\":\"v\"}");
            String vWithClient = MarrowPackResources.knownPackVersion(vp);
            check(vData1.equals(vWithClient), "client-only assets do not perturb SERVER_DATA KnownPack.version");

            vp.clear();
            check(empty.equals(MarrowPackResources.knownPackVersion(vp)), "clear() resets KnownPack.version");
        }

        private static void mountSingleEntry(VirtualPackV2 vp, int slot, String path, String content) {
            mountEntries(vp, slot, java.util.Collections.singletonList(new String[] { path, content }));
        }

        static void mountEntries(VirtualPackV2 vp, int slot, List<String[]> pairs) {
            record Item(byte[] path, byte[] data, long hash) {}
            List<Item> items = new ArrayList<>(pairs.size());
            for (String[] pair : pairs) {
                byte[] p = pair[0].getBytes(StandardCharsets.UTF_8);
                byte[] d = pair[1].getBytes(StandardCharsets.UTF_8);
                items.add(new Item(p, d, Xxh64.hash(p, 0, p.length, 0L)));
            }
            items.sort((a, b) -> Long.compareUnsigned(a.hash(), b.hash()));
            int n = items.size();
            ByteArrayOutputStream arenaOut = new ByteArrayOutputStream();
            byte[] vfs = new byte[n * VirtualPackV2.ASSET_ENTRY_STRIDE];
            ByteBuffer bb = ByteBuffer.wrap(vfs).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < n; i++) {
                Item it = items.get(i);
                int pOff = arenaOut.size();
                arenaOut.write(it.path(), 0, it.path().length);
                long dOff = arenaOut.size();
                arenaOut.write(it.data(), 0, it.data().length);
                bb.putLong(i * 8, it.hash());
                bb.putInt(8 * n + i * 4, pOff);
                bb.putInt(12 * n + i * 4, it.path().length);
                bb.putLong(16 * n + i * 8, dOff);
                bb.putInt(24 * n + i * 4, it.data().length);
                bb.putInt(28 * n + i * 4, 0);
            }
            while ((arenaOut.size() & 63) != 0) {
                arenaOut.write(0);
            }
            vp.mountSlot(slot, vfs, arenaOut.toByteArray());
        }

        private static void testOnServerCustomPayloadRejectsNullPlayer() throws IOException {
            Path tmp = Files.createTempDirectory("marrow-mc264-spine-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true
            );
            Mc264Adapter adapter = new Mc264Adapter(rt);
            try {
                adapter.install();
                byte[] body = "spoof".getBytes(StandardCharsets.UTF_8);
                byte[] rawFrame = new byte[(int) HostAbi.PACKET_HEADER_BYTES + body.length];
                ByteBuffer bb = ByteBuffer.wrap(rawFrame).order(ByteOrder.LITTLE_ENDIAN);
                bb.putLong(0, Xxh64.hash("demo:chan"));
                bb.putInt(8, 42);
                bb.putInt(12, body.length);
                System.arraycopy(body, 0, rawFrame, (int) HostAbi.PACKET_HEADER_BYTES, body.length);

                for (String ch : List.of(
                    McntDefs.CHANNEL_MARROW_RAW,
                    ContainerTransfer.CHANNEL,
                    BulkNetScheduler.CHANNEL,
                    PackSyncCodec.CHANNEL_XRAY
                )) {
                    int before = countDiag(rt.diagnostics(), "NET_C2S_UNAUTH_DROP");
                    boolean handled = Mc264Adapter.onServerCustomPayload(
                        null,
                        new ServerboundCustomPayloadPacket(new MarrowPayload(MarrowPayload.typeFor(ch), rawFrame))
                    );
                    check(handled, "null-player payload consumed on " + ch);
                    check(countDiag(rt.diagnostics(), "NET_C2S_UNAUTH_DROP") == before + 1,
                        "null-player payload logged NET_C2S_UNAUTH_DROP on " + ch);
                }

                int unauthBefore = countDiag(rt.diagnostics(), "NET_C2S_UNAUTH_DROP");
                for (String ch : List.of(PackSyncCodec.CHANNEL_CFG_SYNC, WorldIdentity.CHANNEL)) {
                    boolean handled = Mc264Adapter.onServerCustomPayload(
                        null,
                        new ServerboundCustomPayloadPacket(new MarrowPayload(MarrowPayload.typeFor(ch), new byte[16]))
                    );
                    check(handled, "S2C-only C2S payload consumed on " + ch);
                }
                check(countDiag(rt.diagnostics(), "NET_C2S_UNAUTH_DROP") == unauthBefore,
                    "S2C-only channels dropped before unauth check");

                byte[] hs = VersionPolicy.encodeHandshake(HostAbi.MC_26_4_1, 0L);
                check(Mc264Adapter.onServerCustomPayload(
                    null,
                    new ServerboundCustomPayloadPacket(new MarrowPayload(MarrowPayload.typeFor(VersionPolicy.HANDSHAKE_CHANNEL), hs))
                ), "marrow:handshake handled with null player");
                byte[] hello = PackSyncCodec.encodeHello(1, HostAbi.MC_26_4_1, VersionPolicy.BMOD_ABI_VERSION, 1, "windows-x86_64");
                check(Mc264Adapter.onServerCustomPayload(
                    null,
                    new ServerboundCustomPayloadPacket(new MarrowPayload(MarrowPayload.typeFor(PackSyncCodec.CHANNEL_PACK_SYNC), hello))
                ), "marrow:pack_sync handled with null player");
                check(countDiag(rt.diagnostics(), "NET_C2S_UNAUTH_DROP") == unauthBefore,
                    "handshake and pack_sync are not blocked by NET_C2S_UNAUTH_DROP");

                byte[] badHs = VersionPolicy.encodeHandshake(HostAbi.MC_26_1_2, 0L);
                Mc264Adapter.onServerCustomPayload(
                    null,
                    new ServerboundCustomPayloadPacket(new MarrowPayload(MarrowPayload.typeFor(VersionPolicy.HANDSHAKE_CHANNEL), badHs))
                );
                check(countDiag(rt.diagnostics(), "NET_HANDSHAKE_MC") == 1,
                    "bad handshake during CONFIGURATION verified by handshake handler");

                int tooLargeBefore = countDiag(rt.diagnostics(), "NET_C2S_TOO_LARGE");
                Mc264Adapter.onServerCustomPayload(
                    null,
                    new ServerboundCustomPayloadPacket(new MarrowPayload(
                        MarrowPayload.typeFor(PackSyncCodec.CHANNEL_PACK_SYNC),
                        new byte[MarrowPayload.MAX_C2S_PAYLOAD_BYTES + 1]
                    ))
                );
                check(countDiag(rt.diagnostics(), "NET_C2S_TOO_LARGE") == tooLargeBefore + 1,
                    "oversized C2S pack_sync rejected with NET_C2S_TOO_LARGE");

                OffHeapRegion arena = rt.packetArena();
                if (arena != null) {
                    long writeOff = arena.loadLongAcquire(HostAbi.PACKET_C2S_OFF + HostAbi.RING_WRITE_OFF);
                    check(writeOff == 0L, "C2S PacketArena received zero unauthenticated bytes");
                } else {
                    check(true, "C2S PacketArena remained unallocated");
                }
            } finally {
                adapter.uninstall();
                rt.shutdown();
                try (Stream<Path> walk = Files.walk(tmp)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // Best-effort temp cleanup.
                        }
                    });
                }
            }
        }

        private static void testForcedColumnsAndMirrorWarning() throws IOException {
            check(Mc264Adapter.forcedColumnsFromSets(null, null, 0) == null, "empty forced sets returns null");

            it.unimi.dsi.fastutil.longs.LongOpenHashSet owForced = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
            owForced.add(net.minecraft.world.level.ChunkPos.pack(500, -12));
            owForced.add(net.minecraft.world.level.ChunkPos.pack(-34, -56));
            com.marrow.hostcore.ChunkIngestQueue.ForcedColumnPredicate single = Mc264Adapter.forcedColumnsFromSets(
                new int[] { 0 },
                new it.unimi.dsi.fastutil.longs.LongSet[] { owForced },
                1
            );
            check(single != null, "single-dim forced predicate created");
            check(single.isForced(0, 500, -12), "overworld forced positive/negative coord matched");
            check(single.isForced(0, -34, -56), "overworld forced negative/negative coord matched");
            check(!single.isForced(0, 500, -13), "unforced overworld coord rejected");
            check(!single.isForced(-1, 500, -12), "same coord in nether rejected");

            it.unimi.dsi.fastutil.longs.LongOpenHashSet netherForced = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
            netherForced.add(net.minecraft.world.level.ChunkPos.pack(10, 20));
            com.marrow.hostcore.ChunkIngestQueue.ForcedColumnPredicate multi = Mc264Adapter.forcedColumnsFromSets(
                new int[] { 0, -1 },
                new it.unimi.dsi.fastutil.longs.LongSet[] { owForced, netherForced },
                2
            );
            check(multi != null, "multi-dim forced predicate created");
            check(multi.isForced(0, 500, -12) && !multi.isForced(-1, 500, -12), "overworld forced isolated from nether");
            check(multi.isForced(-1, 10, 20) && !multi.isForced(0, 10, 20), "nether forced isolated from overworld");
            check(!multi.isForced(1, 10, 20), "end dimension not forced");

            Path tmp = Files.createTempDirectory("marrow-mc264-mirror-warn-");
            NativeBackend backend = NativeBackend.create();
            HostCoreRuntime rt = new HostCoreRuntime(backend, tmp, HostAbi.MC_26_4_1, true, false, true);
            Mc264Adapter adapter = new Mc264Adapter(rt);
            try {
                check(adapter.chunkMirrorBudget() == com.marrow.hostcore.ChunkIngestQueue.DEFAULT_SERVER_MAX_MIRROR_SECTIONS,
                    "dedicated-server adapter defaults to 524,288-section mirror budget");
                java.util.Properties capProps = new java.util.Properties();
                capProps.setProperty(com.marrow.hostcore.ChunkIngestQueue.PROP_MAX_MIRROR_SECTIONS, "262144");
                rt.forwardSystemProperties(capProps);
                adapter.syncChunkMirrorBudget();
                check(adapter.chunkMirrorBudget() == 262_144, "adapter syncs chunkMirrorBudget from runtime");

                com.marrow.hostcore.ChunkIngestQueue q = new com.marrow.hostcore.ChunkIngestQueue(64, 16, 4);
                OffHeapRegion ring = com.marrow.hostcore.ChunkIngestBridge.allocateRing(backend, 16_384L);
                com.marrow.hostcore.ChunkIngestBridge.SectionEncoder enc = new com.marrow.hostcore.ChunkIngestBridge.SectionEncoder();
                com.marrow.hostcore.ChunkIngestQueue.SectionWriter writer = (r, dim, sx, sy, sz, gen, edit) ->
                    enc.writeUniformIfFits(r, dim, sx, sy, sz, gen, edit, 1, 15, 0, null, null, null)
                        ? com.marrow.hostcore.ChunkIngestQueue.WriteOutcome.WRITTEN
                        : com.marrow.hostcore.ChunkIngestQueue.WriteOutcome.RING_FULL;
                q.enqueueColumnLoad(0, 0, 0, 0, 1);
                q.enqueueColumnLoad(0, 1, 0, 0, 1);
                q.enqueueColumnLoad(0, 500, -12, 0, 1);
                q.drain(ring, 16, 16, List.of(new com.marrow.hostcore.ChunkIngestQueue.Anchor(0, 0, 0)), single, writer);
                check(q.evictedColumns() == 1L && q.deferredColumnCount() == 1, "forced base evicted 1 non-forced column");
                check(countDiag(rt.diagnostics(), "CHUNK_MIRROR_FULL") == 0, "no CHUNK_MIRROR_FULL before check");
                adapter.warnIfChunkMirrorBudgetHit(q);
                check(countDiag(rt.diagnostics(), "CHUNK_MIRROR_FULL") == 1, "CHUNK_MIRROR_FULL emitted when mirror full with forced column");
                // Repeated checks while still overflowing stay silent; clearing deferred emits one recovery.
                adapter.warnIfChunkMirrorBudgetHit(q);
                check(countDiag(rt.diagnostics(), "CHUNK_MIRROR_FULL") == 1, "CHUNK_MIRROR_FULL stays quiet during active episode");
                q.enqueueColumnUnload(0, 1, 0);
                adapter.warnIfChunkMirrorBudgetHit(q);
                check(countDiag(rt.diagnostics(), "CHUNK_MIRROR_FULL") == 2, "CHUNK_MIRROR_FULL emits recovery summary when deferred clears");
                adapter.warnIfChunkMirrorBudgetHit(q);
                check(countDiag(rt.diagnostics(), "CHUNK_MIRROR_FULL") == 2, "CHUNK_MIRROR_FULL stays quiet after recovery");
            } finally {
                rt.shutdown();
                try (Stream<Path> walk = Files.walk(tmp)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
                }
            }
        }

        private static int countDiag(HostDiagRing ring, String code) {
            int n = 0;
            for (HostDiagRing.Entry e : ring.snapshot()) {
                if (code.equals(e.code())) {
                    n++;
                }
            }
            return n;
        }
    }
}
