package com.marrow.mc264;

import com.marrow.hostcore.BulkNetScheduler;
import com.marrow.hostcore.ContainerTransfer;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ClassFileHooker;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.McntDefs;
import com.mojang.serialization.Lifecycle;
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
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.WorldDimensions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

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
        TerrainMaterialPureChecks.runAll();
        TerrainSubdivPureChecks.runAll();
        AudioCategoryPureChecks.runAll();
        AgentReadinessPureChecks.runAll();
        if (!hasRuntimeResources(REQUIRED_NET_RESOURCES)) {
            System.out.println(
                "[Mc264HostSpineTest] SKIPPED runtime checks (" + passed + " pure checks passed): compile-only MARROW_MC264_CP (set MARROW_MC264_RUNTIME_CP for netty-codec/logging)"
            );
            return;
        }
        Runner.runAll();
        if (hasRuntimeResources(REQUIRED_BOOTSTRAP_RESOURCES)) {
            BootstrapRunner.runAll();
        }
        System.out.println("[Mc264HostSpineTest] PASS (" + passed + " checks)");
    }

    /** Pure regression checks for #843 agent join/teleport readiness and click deferral (no Bootstrap/SDL). */
    private static final class AgentReadinessPureChecks {
        private AgentReadinessPureChecks() {}

        static void runAll() {
            Mc264ServerState.reset();
            try {
                // 1. Packed readiness snapshot: only (hasPlayer && clientLoaded && !teleportPending) is ready.
                check(!Mc264ServerState.isPrimaryPlayerReadyForInput(), "i843: initial state not ready");
                check(Mc264ServerState.packReadiness(false, true, false) == 0, "i843: no player packs to 0");
                Mc264ServerState.setPrimaryReadinessForTest(true, false, false);
                check(!Mc264ServerState.isPrimaryPlayerReadyForInput(), "i843: unloaded player not ready");
                Mc264ServerState.setPrimaryReadinessForTest(true, true, true);
                check(!Mc264ServerState.isPrimaryPlayerReadyForInput(), "i843: pending teleport not ready");
                Mc264ServerState.setPrimaryReadinessForTest(true, false, true);
                check(!Mc264ServerState.isPrimaryPlayerReadyForInput(), "i843: unloaded + pending teleport not ready");
                Mc264ServerState.setPrimaryReadinessForTest(true, true, false);
                check(Mc264ServerState.isPrimaryPlayerReadyForInput(), "i843: loaded + confirmed player is ready");

                // 2. ServerGameNetAccess teleport-pending check (zero reflection).
                check(!Mc264ServerState.isTeleportPending(null), "i843: null conn not pending");
                check(!Mc264ServerState.isTeleportPending(new Object()), "i843: unpatched conn not pending");
                ServerGameNetAccess confirmed = () -> null;
                ServerGameNetAccess awaiting = () -> new net.minecraft.world.phys.Vec3(0.5, -60.0, 1.5);
                check(!Mc264ServerState.isTeleportPending(confirmed), "i843: null awaitingPosition not pending");
                check(Mc264ServerState.isTeleportPending(awaiting), "i843: non-null awaitingPosition is pending");

                // 3. Agent teleport ack tag + bounded failed-tag ring + wrap-around clearing.
                StringBuilder sb = new StringBuilder();
                Mc264ServerState.appendTeleportAckFields(sb);
                check(",\"teleport_ack\":0".equals(sb.toString()), "i843: initial teleport_ack=0, got " + sb);

                // Tag 0 (mod-originated CMD_TELEPORT) is ignored.
                Mc264ServerState.recordAgentTeleport(0, false);
                sb.setLength(0);
                Mc264ServerState.appendTeleportAckFields(sb);
                check(",\"teleport_ack\":0".equals(sb.toString()), "i843: tag 0 ignored");

                Mc264ServerState.recordAgentTeleport(1, true);
                sb.setLength(0);
                Mc264ServerState.appendTeleportAckFields(sb);
                check(",\"teleport_ack\":1".equals(sb.toString()), "i843: tag 1 ok");

                // Same-tick fail then succeed retains failed tag 2 while advancing ack to 3.
                Mc264ServerState.recordAgentTeleport(2, false);
                Mc264ServerState.recordAgentTeleport(3, true);
                sb.setLength(0);
                Mc264ServerState.appendTeleportAckFields(sb);
                check(",\"teleport_ack\":3,\"teleport_failed\":[2]".equals(sb.toString()),
                    "i843: retains failed tag 2, got " + sb);

                // Reused tag 2 succeeding clears stale failure entry.
                Mc264ServerState.recordAgentTeleport(2, true);
                sb.setLength(0);
                Mc264ServerState.appendTeleportAckFields(sb);
                check(",\"teleport_ack\":2".equals(sb.toString()), "i843: reused ok tag clears failure");

                // Ring caps at MAX_FAILED_TELEPORT_TAGS (8), keeping newest entries in FIFO order.
                for (int t = 10; t < 20; t++) {
                    Mc264ServerState.recordAgentTeleport(t, false);
                }
                sb.setLength(0);
                Mc264ServerState.appendTeleportAckFields(sb);
                check(",\"teleport_ack\":19,\"teleport_failed\":[12,13,14,15,16,17,18,19]".equals(sb.toString()),
                    "i843: failed ring capped at 8, got " + sb);

                // High bits masked to u16 (65535).
                Mc264ServerState.recordAgentTeleport(0x1_FFFF, true);
                sb.setLength(0);
                Mc264ServerState.appendTeleportAckFields(sb);
                check(sb.toString().startsWith(",\"teleport_ack\":65535,"), "i843: tag masked to u16");

                // Player readiness JSON helper.
                sb.setLength(0);
                Mc264ServerState.appendPlayerReadinessFields(sb, true, false);
                check(",\"client_loaded\":true,\"teleport_pending\":false".equals(sb.toString()),
                    "i843: player readiness json");

                // 4. Mc264AgentDriver pure client.ready and world-click deferral predicates.
                check(!Mc264AgentDriver.isClientWorldReady(true, true, true, false, true, false, false, true),
                    "i843: client.ready false when client not loaded");
                check(!Mc264AgentDriver.isClientWorldReady(true, true, true, false, true, true, true, false),
                    "i843: client.ready false when singleplayer server player not ready");
                check(Mc264AgentDriver.isClientWorldReady(true, true, true, false, true, true, false, false),
                    "i843: client.ready true on remote server once client loaded");
                check(Mc264AgentDriver.isClientWorldReady(true, true, true, false, true, true, true, true),
                    "i843: client.ready true when client and singleplayer server ready");

                int down = com.marrow.hostcore.HostAbi.SYNTH_MOUSE_ACTION_DOWN;
                int up = com.marrow.hostcore.HostAbi.SYNTH_MOUSE_ACTION_UP;
                check(Mc264AgentDriver.shouldDeferWorldMousePress(down, true, false, false, false, false, false, false, true),
                    "i843: defer world press before client loaded");
                check(Mc264AgentDriver.shouldDeferWorldMousePress(down, true, false, false, false, false, true, true, false),
                    "i843: defer world press while singleplayer server not ready");
                check(Mc264AgentDriver.shouldDeferWorldMousePress(down, true, false, false, false, true, true, true, true),
                    "i843: defer world press while LevelLoadingScreen open");
                check(!Mc264AgentDriver.shouldDeferWorldMousePress(down, true, false, false, false, false, true, true, true),
                    "i843: allow world press once ready");
                check(!Mc264AgentDriver.shouldDeferWorldMousePress(down, true, false, false, true, false, false, true, false),
                    "i843: never defer press on interactive screen (e.g. DeathScreen)");
                check(!Mc264AgentDriver.shouldDeferWorldMousePress(down, true, false, true, false, false, false, true, false),
                    "i843: never defer press on Marrow screen");
                check(!Mc264AgentDriver.shouldDeferWorldMousePress(up, true, false, false, false, false, false, true, false),
                    "i843: never defer mouse release");
                check(!Mc264AgentDriver.shouldDeferWorldMousePress(down, false, false, false, false, false, false, false, false),
                    "i843: never defer press outside world (title screen)");

                long t0 = 1_000_000L;
                check(!Mc264AgentDriver.isWorldClickWaitExpired(0L, t0 + 10_000_000_000L, Mc264AgentDriver.WORLD_CLICK_WAIT_TIMEOUT_NS),
                    "i843: unblocked timestamp never expires");
                check(!Mc264AgentDriver.isWorldClickWaitExpired(t0, t0 + Mc264AgentDriver.WORLD_CLICK_WAIT_TIMEOUT_NS - 1L,
                        Mc264AgentDriver.WORLD_CLICK_WAIT_TIMEOUT_NS),
                    "i843: wait does not expire before deadline");
                check(Mc264AgentDriver.isWorldClickWaitExpired(t0, t0 + Mc264AgentDriver.WORLD_CLICK_WAIT_TIMEOUT_NS,
                        Mc264AgentDriver.WORLD_CLICK_WAIT_TIMEOUT_NS),
                    "i843: wait expires at deadline");
            } finally {
                Mc264ServerState.reset();
            }
        }
    }

    /** Isolated holder exercising real Minecraft 26.4.1 Bootstrap and RegistryDataLoader (no window). */
    private static final class BootstrapRunner {
        private BootstrapRunner() {}

        static void runAll() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            Runner.testMarrowMobEffectAndParticleHandles();
            testIssue978AdapterDisconnectAudioLifecycle();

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

            Set<String> expectedReloadableDirs = new LinkedHashSet<>();
            for (RegistryDataLoader.RegistryData<?> rd : RegistryDataLoader.RELOADABLE_REGISTRIES) {
                String p = rd.key().identifier().getPath();
                expectedReloadableDirs.add(p + "/");
                check(VirtualPackV2.isReloadableDevDataPath("data/probe/" + p + "/entry.json"),
                    "i684 reloadable registry allowed: " + p);
            }
            check(expectedReloadableDirs.equals(VirtualPackV2.defaultReloadableRegistryDirs264()),
                "defaultReloadableRegistryDirs264 matches live RELOADABLE_REGISTRIES (" + expectedReloadableDirs.size() + ")");
            for (List<RegistryDataLoader.RegistryData<?>> list : List.of(
                RegistryDataLoader.WORLD_REGISTRIES,
                RegistryDataLoader.DIMENSION_REGISTRIES
            )) {
                for (RegistryDataLoader.RegistryData<?> rd : list) {
                    String p = rd.key().identifier().getPath();
                    check(!VirtualPackV2.isReloadableDevDataPath("data/probe/" + p + "/entry.json"),
                        "i684 non-reloadable registry rejected: " + p);
                }
            }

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
            Registry<net.minecraft.world.level.biome.Biome> i992BiomeReg = null;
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

                i992BiomeReg = worldRegs.lookupOrThrow(Registries.BIOME);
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
                testModDimensionStability(vp, worldLookups, dimLookups, worldRegs, dimRegs, loc, vanillaOverworldDimType);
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
                TerrainMaterialBootstrapChecks.runAll(staticTags, staticAccess);
            }
            Runner.testPublishedWorldlyContainerWithRealHopper();
            Issue992SectionCopyChecks.runAll(i992BiomeReg);
        }

        private static void testModDimensionStability(
            VirtualPackV2 vp,
            List<HolderLookup.RegistryLookup<?>> worldLookups,
            List<HolderLookup.RegistryLookup<?>> dimLookups,
            RegistryAccess.Frozen worldRegs,
            RegistryAccess.Frozen dimRegs,
            PackLocationInfo marrowLoc,
            String vanillaOverworldDimType
        ) throws Exception {
            ResourceKey<LevelStem> skyKey = ResourceKey.create(
                Registries.LEVEL_STEM, Identifier.fromNamespaceAndPath("testgen", "sky_dim"));
            Registry<LevelStem> datapackDims = dimRegs.lookupOrThrow(Registries.LEVEL_STEM);
            LevelStem skyStem = datapackDims.getValue(skyKey.identifier());
            check(skyStem != null, "i728 testgen:sky_dim loaded from MarrowPackResources");

            // 1. Mod dimension_type and worldgen entries from MarrowPackResources stay stable via KnownPack.
            check(worldRegs.allRegistriesLifecycle() == Lifecycle.stable(),
                "i728 mod worldgen + dimension_type registries are Lifecycle.stable(), got "
                    + worldRegs.allRegistriesLifecycle());
            check(datapackDims.registryLifecycle() == Lifecycle.stable(),
                "i728 datapack LEVEL_STEM registry from MarrowPackResources is Lifecycle.stable()");
            RegistrationInfo skyDpInfo = datapackDims.registrationInfo(skyKey).orElseThrow();
            check(skyDpInfo.lifecycle() == Lifecycle.stable()
                    && skyDpInfo.knownPackInfo().isPresent()
                    && McntDefs.KNOWN_PACK_ID.equals(skyDpInfo.knownPackInfo().get().id()),
                "i728 testgen:sky_dim carries marrow_virtual KnownPack");

            // 2. Unpatched WorldDimensions.bake marks the world experimental; filterBakedDimensions restores stable.
            WorldDimensions normal = WorldPresets.createNormalWorldDimensions(worldRegs);
            WorldDimensions.Complete rawBaked = normal.bake(datapackDims);
            check(rawBaked.lifecycle() == Lifecycle.experimental(),
                "i728 unpatched WorldDimensions.bake marks mod dimension experimental");
            WorldDimensions.Complete filtered = MarrowPackResources.filterBakedDimensions(rawBaked, datapackDims, vp);
            check(filtered.lifecycle() == Lifecycle.stable(),
                "i728 mounted mod dimension bakes as Lifecycle.stable()");
            check(filtered.lifecycle().add(worldRegs.allRegistriesLifecycle()) == Lifecycle.stable(),
                "i728 combined worldGenSettingsLifecycle is Lifecycle.stable()");
            check(filtered.specialWorldProperty() == rawBaked.specialWorldProperty(),
                "i728 filterBakedDimensions preserves specialWorldProperty");
            List<ResourceKey<LevelStem>> rawOrder = rawBaked.dimensions().listElements()
                .map(Holder.Reference::key).toList();
            List<ResourceKey<LevelStem>> filteredOrder = filtered.dimensions().listElements()
                .map(Holder.Reference::key).toList();
            check(rawOrder.equals(filteredOrder) && filteredOrder.contains(skyKey),
                "i728 filterBakedDimensions preserves exact dimension registration order");
            check(filtered.dimensions().registrationInfo(skyKey).orElseThrow().lifecycle() == Lifecycle.stable(),
                "i728 testgen:sky_dim per-entry registrationInfo is Lifecycle.stable()");

            // 3. Vanilla-only world hits the fast path and returns the exact same Complete instance.
            MappedRegistry<LevelStem> emptyDp = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable());
            emptyDp.freeze();
            WorldDimensions.Complete vanillaOnly = normal.bake(emptyDp);
            check(vanillaOnly.lifecycle() == Lifecycle.stable(), "i728 vanilla-only world is stable");
            check(MarrowPackResources.filterBakedDimensions(vanillaOnly, emptyDp, vp) == vanillaOnly,
                "i728 already-stable Complete is returned unchanged");

            // 4. Saved mod dimension absent from datapackDimensions (e.g. safe mode or unmounted) still warns.
            java.util.LinkedHashMap<ResourceKey<LevelStem>, LevelStem> savedWithSky =
                new java.util.LinkedHashMap<>(normal.dimensions());
            savedWithSky.put(skyKey, new LevelStem(skyStem.type(), skyStem.generator()));
            WorldDimensions.Complete safeModeRaw = new WorldDimensions(savedWithSky).bake(emptyDp);
            check(MarrowPackResources.filterBakedDimensions(safeModeRaw, emptyDp, vp).lifecycle()
                    == Lifecycle.experimental(),
                "i728 saved mod dimension absent from datapackDimensions stays experimental");

            // 5. Unmounted mod (empty VirtualPackV2) still warns even if datapackDims carried the entry.
            VirtualPackV2 emptyVp = new VirtualPackV2(HostAbi.MC_26_4_1);
            check(MarrowPackResources.filterBakedDimensions(rawBaked, datapackDims, emptyVp).lifecycle()
                    == Lifecycle.experimental(),
                "i728 unmounted mod dimension stays experimental");

            // 6. Third-party datapack dimension (other namespace and same namespace) still warns.
            RegistrationInfo thirdPartyInfo = new RegistrationInfo(Optional.empty(), Lifecycle.experimental());
            for (String[] idParts : new String[][] { { "other", "dp_dim" }, { "testgen", "dp_extra" } }) {
                ResourceKey<LevelStem> dpKey = ResourceKey.create(
                    Registries.LEVEL_STEM, Identifier.fromNamespaceAndPath(idParts[0], idParts[1]));
                MappedRegistry<LevelStem> mixedDp = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable());
                mixedDp.register(skyKey, new LevelStem(skyStem.type(), skyStem.generator()), skyDpInfo);
                mixedDp.register(dpKey, new LevelStem(skyStem.type(), skyStem.generator()), thirdPartyInfo);
                mixedDp.freeze();
                WorldDimensions.Complete mixed = MarrowPackResources.filterBakedDimensions(
                    normal.bake(mixedDp), mixedDp, vp);
                check(mixed.lifecycle() == Lifecycle.experimental(),
                    "i728 third-party datapack dimension " + idParts[0] + ":" + idParts[1] + " stays experimental");
                check(mixed.dimensions().registrationInfo(skyKey).orElseThrow().lifecycle() == Lifecycle.stable()
                        && mixed.dimensions().registrationInfo(dpKey).orElseThrow().lifecycle()
                            == Lifecycle.experimental(),
                    "i728 only mounted mod dimension is promoted alongside " + idParts[0] + ":" + idParts[1]);
            }

            // 7. Third-party datapack overriding a mounted mod's dimension or adding a dimension_type still warns.
            String skyJson = "{\"type\":\"testgen:sky_type\",\"generator\":{\"type\":\"minecraft:noise\","
                + "\"biome_source\":{\"type\":\"minecraft:fixed\",\"biome\":\"testgen:skylands\"},"
                + "\"settings\":\"minecraft:overworld\"}}";
            VirtualPackV2 thirdPartyVp = new VirtualPackV2(HostAbi.MC_26_4_1);
            Runner.mountEntries(thirdPartyVp, 0, List.of(
                new String[] { "data/testgen/dimension/sky_dim.json", skyJson },
                new String[] { "data/other/dimension_type/dp_type.json", vanillaOverworldDimType }
            ));
            MarrowPackResources.syncRuntimeRegistries(thirdPartyVp);
            PackLocationInfo userLoc = new PackLocationInfo(
                "file/user_dp", Component.literal("User DP"), PackSource.WORLD, Optional.empty());
            try (MultiPackResourceManager overrideRm = new MultiPackResourceManager(
                PackType.SERVER_DATA,
                List.of(
                    ServerPacksSource.createVanillaPackSource().fullResources(),
                    new MarrowPackResources(marrowLoc, vp),
                    new MarrowPackResources(userLoc, thirdPartyVp)
                )
            )) {
                RegistryAccess.Frozen overrideWorld = RegistryDataLoader
                    .load(overrideRm, worldLookups, RegistryDataLoader.WORLD_REGISTRIES, Runnable::run)
                    .join();
                check(overrideWorld.allRegistriesLifecycle() == Lifecycle.experimental(),
                    "i728 third-party dimension_type keeps world registries experimental");
                RegistryAccess.Frozen overrideDims = RegistryDataLoader
                    .load(overrideRm, dimLookups, RegistryDataLoader.DIMENSION_REGISTRIES, Runnable::run)
                    .join();
                Registry<LevelStem> overrideStemReg = overrideDims.lookupOrThrow(Registries.LEVEL_STEM);
                WorldDimensions.Complete overrideBaked = MarrowPackResources.filterBakedDimensions(
                    normal.bake(overrideStemReg), overrideStemReg, vp);
                check(overrideBaked.lifecycle() == Lifecycle.experimental(),
                    "i728 third-party override of a mod dimension stays experimental");
            }

            // 8. Extra stacked data layer (marrow_layers/1/...) mod dimension is also treated as stable.
            VirtualPackV2 layeredVp = new VirtualPackV2(HostAbi.MC_26_4_1);
            Runner.mountEntries(layeredVp, 0, java.util.Collections.singletonList(
                new String[] { "marrow_layers/1/data/testgen/dimension/layer_dim.json", skyJson }
            ));
            MarrowPackResources.syncRuntimeRegistries(layeredVp);
            ResourceKey<LevelStem> layerKey = ResourceKey.create(
                Registries.LEVEL_STEM, Identifier.fromNamespaceAndPath("testgen", "layer_dim"));
            MappedRegistry<LevelStem> layeredDp = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable());
            layeredDp.register(layerKey, new LevelStem(skyStem.type(), skyStem.generator()), skyDpInfo);
            layeredDp.freeze();
            check(MarrowPackResources.filterBakedDimensions(normal.bake(layeredDp), layeredDp, layeredVp).lifecycle()
                    == Lifecycle.stable(),
                "i728 extra data layer mod dimension bakes as Lifecycle.stable()");

            // 9. Replaced vanilla dimensions (and any minecraft:* dimension) still warn, even from a mounted mod.
            VirtualPackV2 replaceVp = new VirtualPackV2(HostAbi.MC_26_4_1);
            Runner.mountEntries(replaceVp, 0, List.of(
                new String[] { "data/minecraft/dimension/overworld.json", skyJson },
                new String[] { "data/minecraft/dimension/the_nether.json", skyJson },
                new String[] { "data/minecraft/dimension/the_end.json", skyJson },
                new String[] { "data/minecraft/dimension/custom.json", skyJson }
            ));
            MarrowPackResources.syncRuntimeRegistries(replaceVp);
            for (ResourceKey<LevelStem> vanillaKey : List.of(
                LevelStem.OVERWORLD,
                LevelStem.NETHER,
                LevelStem.END,
                ResourceKey.create(Registries.LEVEL_STEM, Identifier.withDefaultNamespace("custom"))
            )) {
                MappedRegistry<LevelStem> replDp = new MappedRegistry<>(Registries.LEVEL_STEM, Lifecycle.stable());
                replDp.register(vanillaKey, new LevelStem(skyStem.type(), skyStem.generator()), skyDpInfo);
                replDp.freeze();
                WorldDimensions.Complete replBaked = MarrowPackResources.filterBakedDimensions(
                    normal.bake(replDp), replDp, replaceVp);
                check(replBaked.lifecycle() == Lifecycle.experimental(),
                    "i728 replaced/minecraft-namespace dimension " + vanillaKey.identifier() + " stays experimental");
            }

            // 10. Missing a built-in vanilla dimension (no END) still warns even with a mounted mod dimension.
            java.util.LinkedHashMap<ResourceKey<LevelStem>, LevelStem> noEnd =
                new java.util.LinkedHashMap<>(normal.dimensions());
            noEnd.remove(LevelStem.END);
            WorldDimensions.Complete noEndBaked = MarrowPackResources.filterBakedDimensions(
                new WorldDimensions(noEnd).bake(datapackDims), datapackDims, vp);
            check(noEndBaked.lifecycle() == Lifecycle.experimental(),
                "i728 world missing minecraft:the_end stays experimental");

            // 11. Vanilla experimental feature flags remain experimental.
            FeatureFlagSet expFlags = FeatureFlagSet.of(FeatureFlags.VANILLA, FeatureFlags.TRADE_REBALANCE);
            check(FeatureFlags.isExperimental(expFlags), "i728 vanilla experimental feature flag still detected");
            check(filtered.lifecycle().add(Lifecycle.experimental()) == Lifecycle.experimental(),
                "i728 combining experimental feature flag lifecycle stays experimental");

            // 12. End-to-end execution of real 26.4.1 WorldDimensions.class patched by Mc264Hooks.
            ClassLoader parent = Mc264HostSpineTest.class.getClassLoader();
            byte[] wdRaw;
            byte[] entryRaw;
            try (java.io.InputStream in = parent.getResourceAsStream(Mc264Hooks.CLS_WORLD_DIMENSIONS + ".class");
                 java.io.InputStream ein = parent.getResourceAsStream(
                     Mc264Hooks.CLS_WORLD_DIMENSIONS + "$1Entry.class")) {
                check(in != null && ein != null, "i728 real WorldDimensions class bytes readable");
                wdRaw = in.readAllBytes();
                entryRaw = ein.readAllBytes();
            }
            java.lang.classfile.ClassHierarchyResolver resolver = ClassFileHooker.resolverFor(parent);
            byte[] wdPatched = Mc264Hooks.patchClass(Mc264Hooks.CLS_WORLD_DIMENSIONS, wdRaw, false, resolver);
            check(wdPatched != null && ClassFileHooker.verify(wdPatched, resolver).isEmpty(),
                "i728 real 26.4.1 WorldDimensions patches and verifies cleanly");
            String wdName = "net.minecraft.world.level.levelgen.WorldDimensions";
            String entryName = wdName + "$1Entry";
            ClassLoader patchedCl = new ClassLoader(parent) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    if (wdName.equals(name) || entryName.equals(name)) {
                        synchronized (getClassLoadingLock(name)) {
                            Class<?> loaded = findLoadedClass(name);
                            if (loaded == null) {
                                byte[] bytes = wdName.equals(name) ? wdPatched : entryRaw;
                                loaded = defineClass(name, bytes, 0, bytes.length);
                            }
                            if (resolve) {
                                resolveClass(loaded);
                            }
                            return loaded;
                        }
                    }
                    return super.loadClass(name, resolve);
                }
            };
            Class<?> patchedWdCls = patchedCl.loadClass(wdName);
            Object patchedWd = patchedWdCls.getConstructor(java.util.Map.class).newInstance(normal.dimensions());
            java.lang.reflect.Method bakeMethod = patchedWdCls.getMethod("bake", Registry.class);

            Path tmp = Files.createTempDirectory("marrow-i728-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, true
            );
            Mc264Adapter adapter = new Mc264Adapter(rt);
            try {
                Runner.mountEntries(rt.getVirtualPack(), 0, java.util.Collections.singletonList(
                    new String[] { "data/testgen/dimension/sky_dim.json", skyJson }
                ));
                MarrowPackResources.syncRuntimeRegistries(rt.getVirtualPack());
                adapter.install();
                WorldDimensions.Complete liveStable =
                    (WorldDimensions.Complete) bakeMethod.invoke(patchedWd, datapackDims);
                check(liveStable.lifecycle() == Lifecycle.stable(),
                    "i728 patched 26.4.1 WorldDimensions.bake returns stable with mounted mod");

                rt.getVirtualPack().unmountSlot(0);
                WorldDimensions.Complete liveUnmounted =
                    (WorldDimensions.Complete) bakeMethod.invoke(patchedWd, datapackDims);
                check(liveUnmounted.lifecycle() == Lifecycle.experimental(),
                    "i728 patched 26.4.1 WorldDimensions.bake returns experimental after unmountSlot");
            } finally {
                adapter.uninstall();
                rt.shutdown();
                try (Stream<Path> walk = Files.walk(tmp)) {
                    for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(p);
                    }
                }
            }
            WorldDimensions.Complete liveNoAdapter =
                (WorldDimensions.Complete) bakeMethod.invoke(patchedWd, datapackDims);
            check(liveNoAdapter.lifecycle() == Lifecycle.experimental(),
                "i728 patched 26.4.1 WorldDimensions.bake returns experimental when no adapter is active");
        }

        /**
         * Issue #978: exercises {@link Mc264Adapter#onClientDisconnect} across title-screen first
         * join, real singleplayer disconnect, title-screen reopen + rejoin, and remote-style
         * disconnect without a prior {@code onServerStop}.
         */
        private static void testIssue978AdapterDisconnectAudioLifecycle() throws IOException {
            Path tmp = Files.createTempDirectory("marrow-i978-adapter-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, false
            );
            Mc264Adapter adapter = new Mc264Adapter(rt);
            try {
                adapter.install();
                OffHeapRegion amReg = rt.audioMirrorRing();
                OffHeapRegion acReg = rt.audioCmdRing();
                check(amReg != null && acReg != null, "i978 adapter: audio rings allocated");
                com.marrow.hostcore.DualSpscRing amView = com.marrow.hostcore.DualSpscRing.attach(amReg);
                com.marrow.hostcore.DualSpscRing acView = com.marrow.hostcore.DualSpscRing.attach(acReg);

                // 1. Title screen opens stream 1 (AMBIENT) with in-flight MAU1/MAM1 records.
                //    doWorldLoad's no-op disconnect (clientHadSession == false) must keep it alive.
                adapter.audio.handleStreamOpen(1, false, null);
                byte[] catRaw = new byte[16];
                com.marrow.hostcore.AudioBridgeCodec.putLe32(catRaw, 0, com.marrow.hostcore.AudioBridgeCodec.MAU1_MAGIC);
                com.marrow.hostcore.AudioBridgeCodec.putLe32(catRaw, 4, com.marrow.hostcore.AudioBridgeCodec.MAU1_OP_STREAM_CATEGORY);
                com.marrow.hostcore.AudioBridgeCodec.putLe32(catRaw, 8, 1);
                com.marrow.hostcore.AudioBridgeCodec.putLe32(catRaw, 12, com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_AMBIENT);
                adapter.audio.handleStreamCategory(
                    com.marrow.hostcore.AudioBridgeCodec.decodeCommand(catRaw, 16), false, null);

                byte[] wcmd = new byte[20];
                com.marrow.hostcore.AudioBridgeCodec.putLe32(wcmd, 0, com.marrow.hostcore.AudioBridgeCodec.MAU1_MAGIC);
                com.marrow.hostcore.AudioBridgeCodec.putLe32(wcmd, 4, com.marrow.hostcore.AudioBridgeCodec.MAU1_OP_STREAM_WRITE);
                com.marrow.hostcore.AudioBridgeCodec.putLe32(wcmd, 8, 1);
                com.marrow.hostcore.AudioBridgeCodec.putLe32(wcmd, 12, 2);
                check(acView.tryPush(wcmd, 0, wcmd.length), "i978 adapter: push in-flight MAU1 write");

                byte[] prog = new byte[20];
                check(com.marrow.hostcore.AudioBridgeCodec.encodeStreamProgress(prog, 1, 480L) == 20,
                    "i978 adapter: encode progress");
                check(rt.publishAudioMirrorRecord(prog, 0, prog.length), "i978 adapter: push in-flight progress");

                check(!adapter.clientHadSession, "i978 adapter: no client session on title screen");
                Mc264Adapter.onClientDisconnect(null);
                check(adapter.audio.streamCategory(1) == com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_AMBIENT,
                    "i978 adapter: title-screen stream 1 survives no-op disconnect");
                byte[] out = new byte[64];
                check(rt.pollAudioCommand(out) == 20
                    && com.marrow.hostcore.AudioBridgeCodec.getLe32(out, 4) == com.marrow.hostcore.AudioBridgeCodec.MAU1_OP_STREAM_WRITE,
                    "i978 adapter: in-flight MAU1 write survives no-op disconnect");
                check(amView.tryPop(out) == 20
                    && com.marrow.hostcore.AudioBridgeCodec.getLe32(out, 4) == com.marrow.hostcore.AudioBridgeCodec.MAM1_OP_STREAM_PROGRESS,
                    "i978 adapter: in-flight MAM1 progress survives no-op disconnect");
                check(amView.tryPop(out) == -1, "i978 adapter: no RESET_ALL on no-op disconnect");

                // 2. Real singleplayer leave: onWorldLoad -> onServerStop -> onClientDisconnect.
                Path w1 = Files.createDirectories(tmp.resolve("w1"));
                rt.onWorldLoad(w1);
                adapter.clientHadSession = true;
                adapter.audio.setHadWorldForTest(true);
                adapter.audio.setDevicesPublishedForTest(true);
                check(acView.tryPush(wcmd, 0, wcmd.length), "i978 adapter: push stale MAU1");
                check(rt.publishAudioMirrorRecord(prog, 0, prog.length), "i978 adapter: push stale MAM1");
                rt.onServerStop();
                Mc264Adapter.onClientDisconnect(null);
                check(!adapter.clientHadSession, "i978 adapter: real disconnect clears clientHadSession");
                check(adapter.audio.streamCategory(1) == -1, "i978 adapter: real disconnect closes stream 1");
                check(!adapter.audio.hadWorld(), "i978 adapter: real disconnect clears hadWorld");
                check(!adapter.audio.isDevicesPublished(), "i978 adapter: real disconnect resets devicesPublished");
                check(rt.pollAudioCommand(out) == -1, "i978 adapter: real disconnect clears audioCmd");
                check(amView.tryPop(out) == 8
                    && com.marrow.hostcore.AudioBridgeCodec.getLe32(out, 0) == com.marrow.hostcore.AudioBridgeCodec.MAM1_MAGIC
                    && com.marrow.hostcore.AudioBridgeCodec.getLe32(out, 4) == com.marrow.hostcore.AudioBridgeCodec.MAM1_OP_RESET_ALL,
                    "i978 adapter: MAM1_OP_RESET_ALL survives leaveRemoteServer on real disconnect");
                check(amView.tryPop(out) == -1, "i978 adapter: only RESET_ALL remains in mirror ring");

                // 3. Rejoin: stream 2 opened on title screen between worlds survives doWorldLoad's disconnect.
                adapter.audio.handleStreamOpen(2, false, null);
                Mc264Adapter.onClientDisconnect(null);
                check(adapter.audio.streamCategory(2) == com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_VOICE,
                    "i978 adapter: title-screen stream 2 survives rejoin no-op disconnect");
                check(amView.tryPop(out) == -1, "i978 adapter: no RESET_ALL on rejoin no-op disconnect");

                // 4. Remote-style disconnect without prior onServerStop clears worldDir and keeps RESET_ALL.
                Path w2 = Files.createDirectories(tmp.resolve("w2"));
                rt.onWorldLoad(w2);
                adapter.clientHadSession = true;
                Mc264Adapter.onClientDisconnect(null);
                check(rt.worldDir() == null, "i978 adapter: remote disconnect clears worldDir");
                check(adapter.audio.streamCategory(2) == -1, "i978 adapter: remote disconnect closes stream 2");
                check(amView.tryPop(out) == 8
                    && com.marrow.hostcore.AudioBridgeCodec.getLe32(out, 4) == com.marrow.hostcore.AudioBridgeCodec.MAM1_OP_RESET_ALL,
                    "i978 adapter: remote disconnect leaves MAM1_OP_RESET_ALL intact");
                check(amView.tryPop(out) == -1, "i978 adapter: mirror empty after remote disconnect pop");
            } finally {
                adapter.uninstall();
                rt.shutdown();
                try (Stream<Path> walk = Files.walk(tmp)) {
                    for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(p);
                    }
                }
            }
        }
    }

    /**
     * Issue #992: verifies the real 26.4.1 {@code PalettedContainer} woven accessor and
     * byte-identical bulk section/biome encoding against the reference block-by-block loop.
     */
    private static final class Issue992SectionCopyChecks {
        private static final java.lang.reflect.Field PC_DATA_FIELD;
        private static final java.lang.reflect.Method DATA_PALETTE_METHOD;
        private static final java.lang.reflect.Method DATA_STORAGE_METHOD;

        static {
            try {
                PC_DATA_FIELD = net.minecraft.world.level.chunk.PalettedContainer.class.getDeclaredField("data");
                PC_DATA_FIELD.setAccessible(true);
                Class<?> dataCls = Class.forName("net.minecraft.world.level.chunk.PalettedContainer$Data");
                DATA_PALETTE_METHOD = dataCls.getDeclaredMethod("palette");
                DATA_PALETTE_METHOD.setAccessible(true);
                DATA_STORAGE_METHOD = dataCls.getDeclaredMethod("storage");
                DATA_STORAGE_METHOD.setAccessible(true);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        private Issue992SectionCopyChecks() {}

        /** Test-only wrapper exposing {@code MarrowPalettedContainerAccess} without {@code -javaagent}. */
        private static final class WovenContainer<T>
            extends net.minecraft.world.level.chunk.PalettedContainer<T>
            implements com.marrow.bridge.MarrowPalettedContainerAccess {
            int snapshotCalls;
            int staleAttemptsRemaining;
            net.minecraft.world.level.chunk.Palette<?> stalePalette;

            WovenContainer(T initial, net.minecraft.world.level.chunk.Strategy<T> strategy) {
                super(initial, strategy);
            }

            @Override
            public void marrow$snapshotData(Object[] out) {
                snapshotCalls++;
                try {
                    Object d = PC_DATA_FIELD.get(this);
                    out[0] = DATA_PALETTE_METHOD.invoke(d);
                    out[1] = DATA_STORAGE_METHOD.invoke(d);
                } catch (ReflectiveOperationException e) {
                    throw new AssertionError(e);
                }
                if (staleAttemptsRemaining > 0 && stalePalette != null) {
                    staleAttemptsRemaining--;
                    out[0] = stalePalette;
                }
            }
        }

        static void runAll(Registry<net.minecraft.world.level.biome.Biome> biomeReg) throws Exception {
            check(biomeReg != null, "i992: loaded 26.4.1 biome registry available");
            testRealPatchedPalettedContainerClass();
            testSectionStatesByteIdentity(biomeReg);
            testSectionBiomesIdentity(biomeReg);
        }

        private static void testRealPatchedPalettedContainerClass() throws Exception {
            ClassLoader parent = Mc264HostSpineTest.class.getClassLoader();
            byte[] pcRaw;
            byte[] dataRaw;
            try (java.io.InputStream in = parent.getResourceAsStream(Mc264Hooks.CLS_PALETTED_CONTAINER + ".class");
                 java.io.InputStream din = parent.getResourceAsStream(
                     Mc264Hooks.CLS_PALETTED_CONTAINER + "$Data.class")) {
                check(in != null && din != null, "i992: real 26.4.1 PalettedContainer class bytes readable");
                pcRaw = in.readAllBytes();
                dataRaw = din.readAllBytes();
            }
            java.lang.classfile.ClassHierarchyResolver resolver = ClassFileHooker.resolverFor(parent);
            List<net.minecraft.world.level.block.state.BlockState> sampleStates = collectDistinctNonAirStates(260);
            String chunkPkg = "net.minecraft.world.level.chunk.";
            String pcName = chunkPkg + "PalettedContainer";
            String dataName = pcName + "$Data";
            String stratName = chunkPkg + "Strategy";
            String cfgName = chunkPkg + "Configuration";

            for (boolean dedicated : new boolean[] { false, true }) {
                byte[] patched = Mc264Hooks.patchClass(
                    Mc264Hooks.CLS_PALETTED_CONTAINER, pcRaw, dedicated, resolver);
                check(patched != null && ClassFileHooker.verify(patched, resolver).isEmpty(),
                    "i992: real 26.4.1 PalettedContainer patches and verifies ded=" + dedicated);
                check(Mc264Hooks.patchClass(Mc264Hooks.CLS_PALETTED_CONTAINER, patched, dedicated, resolver) == null,
                    "i992: real 26.4.1 PalettedContainer patch is idempotent ded=" + dedicated);

                ClassLoader patchedCl = new ClassLoader(parent) {
                    @Override
                    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                        boolean local = name.startsWith(pcName) || name.startsWith(stratName) || name.startsWith(cfgName);
                        if (local) {
                            synchronized (getClassLoadingLock(name)) {
                                Class<?> loaded = findLoadedClass(name);
                                if (loaded == null) {
                                    byte[] b;
                                    if (pcName.equals(name)) {
                                        b = patched;
                                    } else if (dataName.equals(name)) {
                                        b = dataRaw;
                                    } else {
                                        try (java.io.InputStream in = parent.getResourceAsStream(
                                                name.replace('.', '/') + ".class")) {
                                            if (in == null) {
                                                throw new ClassNotFoundException(name);
                                            }
                                            b = in.readAllBytes();
                                        } catch (IOException e) {
                                            throw new ClassNotFoundException(name, e);
                                        }
                                    }
                                    loaded = defineClass(name, b, 0, b.length);
                                }
                                if (resolve) {
                                    resolveClass(loaded);
                                }
                                return loaded;
                            }
                        }
                        return super.loadClass(name, resolve);
                    }
                };
                Class<?> stratCls = patchedCl.loadClass(stratName);
                Object strategy = stratCls.getMethod("createForBlockStates", net.minecraft.core.IdMap.class)
                    .invoke(null, net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY);
                Class<?> pcCls = patchedCl.loadClass(pcName);
                Object pc = pcCls.getConstructor(Object.class, stratCls)
                    .newInstance(sampleStates.get(0), strategy);
                check(pc instanceof com.marrow.bridge.MarrowPalettedContainerAccess,
                    "i992: real patched PalettedContainer implements MarrowPalettedContainerAccess ded=" + dedicated);
                var acc = (com.marrow.bridge.MarrowPalettedContainerAccess) pc;
                java.lang.reflect.Method set = pcCls.getMethod("set", int.class, int.class, int.class, Object.class);
                Object[] snap = new Object[2];

                // SingleValuePalette + ZeroBitStorage
                acc.marrow$snapshotData(snap);
                check(snap[0] instanceof net.minecraft.world.level.chunk.SingleValuePalette<?>
                        && snap[1] instanceof net.minecraft.util.ZeroBitStorage,
                    "i992: real patched snapshot SingleValue/ZeroBit ded=" + dedicated);
                check(((net.minecraft.world.level.chunk.Palette<?>) snap[0]).valueFor(0) == sampleStates.get(0),
                    "i992: real patched snapshot initial value ded=" + dedicated);

                // LinearPalette + SimpleBitStorage (4 bits)
                set.invoke(pc, 1, 0, 0, sampleStates.get(1));
                acc.marrow$snapshotData(snap);
                check(snap[0] instanceof net.minecraft.world.level.chunk.LinearPalette<?>
                        && snap[1] instanceof net.minecraft.util.SimpleBitStorage
                        && ((net.minecraft.util.BitStorage) snap[1]).getBits() == 4,
                    "i992: real patched snapshot Linear/4-bit ded=" + dedicated);

                // HashMapPalette + SimpleBitStorage (5 bits)
                for (int i = 2; i < 20; i++) {
                    set.invoke(pc, i & 15, (i >> 8) & 15, (i >> 4) & 15, sampleStates.get(i));
                }
                acc.marrow$snapshotData(snap);
                check(snap[0] instanceof net.minecraft.world.level.chunk.HashMapPalette<?>
                        && ((net.minecraft.util.BitStorage) snap[1]).getBits() == 5
                        && ((net.minecraft.world.level.chunk.Palette<?>) snap[0]).getSize() == 20,
                    "i992: real patched snapshot HashMap/5-bit ded=" + dedicated);

                // GlobalPalette + SimpleBitStorage (> 8 bits)
                for (int i = 20; i < 260; i++) {
                    set.invoke(pc, i & 15, (i >> 8) & 15, (i >> 4) & 15, sampleStates.get(i));
                }
                acc.marrow$snapshotData(snap);
                check(snap[0] instanceof net.minecraft.world.level.chunk.GlobalPalette<?>
                        && ((net.minecraft.util.BitStorage) snap[1]).getBits() > 8,
                    "i992: real patched snapshot Global ded=" + dedicated);
            }
        }

        private static List<net.minecraft.world.level.block.state.BlockState> collectDistinctNonAirStates(int count) {
            List<net.minecraft.world.level.block.state.BlockState> out = new ArrayList<>(count);
            for (net.minecraft.world.level.block.state.BlockState st
                    : net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY) {
                if (st != null && !st.isAir()) {
                    out.add(st);
                    if (out.size() == count) {
                        break;
                    }
                }
            }
            check(out.size() == count, "i992: collected " + count + " distinct non-air BlockStates");
            return out;
        }

        private static void assertSectionByteIdentical(
            com.marrow.hostcore.ChunkIngestBridge.SectionEncoder enc,
            OffHeapRegion refRing,
            OffHeapRegion gotRing,
            net.minecraft.world.level.chunk.LevelChunkSection section,
            boolean checkMarrowAir,
            int skyFill,
            int blockFill,
            byte[] skyArr,
            byte[] blockArr,
            int[] biomes,
            int extraFlags,
            int[] statesScratch,
            int[] paletteScratch,
            Object[] snapScratch,
            String label
        ) {
            long cap = refRing.byteSize() - com.marrow.hostcore.ChunkIngestBridge.RING_HEADER_BYTES;
            com.marrow.hostcore.ChunkIngestBridge.initRing(refRing, cap);
            com.marrow.hostcore.ChunkIngestBridge.initRing(gotRing, cap);

            // Reference block-by-block loop from original Mc264Adapter.writeChunkSection.
            boolean refOk;
            if (section.hasOnlyAir() && !(checkMarrowAir && section.maybeHas(
                st -> st != null && st.isAir() && st.getBlock() instanceof MarrowBlockBases.MarrowBlockRef))) {
                refOk = enc.writeUniformIfFits(
                    refRing, 0, -3, 2, 7, 42, true, 0,
                    skyFill, blockFill, skyArr, blockArr, biomes, extraFlags);
            } else {
                var states = section.getStates();
                net.minecraft.world.level.block.state.BlockState lastState = null;
                int lastId = 0;
                int idx = 0;
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            var st = states.get(x, y, z);
                            if (st != lastState) {
                                lastState = st;
                                lastId = Mc264Adapter.encodeMirrorStateId(st);
                            }
                            statesScratch[idx++] = lastId;
                        }
                    }
                }
                refOk = enc.encodeAndWriteIfFits(
                    refRing, 0, -3, 2, 7, 42, true, statesScratch,
                    skyFill, blockFill, skyArr, blockArr, biomes, extraFlags);
            }

            Arrays.fill(statesScratch, -1);
            Arrays.fill(paletteScratch, -1);
            boolean gotOk = Mc264Adapter.encodeSectionStatesIfFits(
                enc, gotRing, section, checkMarrowAir,
                0, -3, 2, 7, 42, true,
                skyFill, blockFill, skyArr, blockArr, biomes, extraFlags,
                statesScratch, paletteScratch, snapScratch);
            check(refOk && gotOk, "i992: both encoded: " + label);
            check(snapScratch[0] == null && snapScratch[1] == null, "i992: snapScratch cleared: " + label);

            long refHead = refRing.getLong(com.marrow.hostcore.ChunkIngestBridge.RING_OFF_HEAD);
            long gotHead = gotRing.getLong(com.marrow.hostcore.ChunkIngestBridge.RING_OFF_HEAD);
            check(refHead == gotHead && refHead > 0L,
                "i992: length match (" + refHead + " vs " + gotHead + "): " + label);
            byte[] refBytes = new byte[(int) refHead];
            byte[] gotBytes = new byte[(int) gotHead];
            refRing.getBytes(com.marrow.hostcore.ChunkIngestBridge.RING_HEADER_BYTES, refBytes, 0, refBytes.length);
            gotRing.getBytes(com.marrow.hostcore.ChunkIngestBridge.RING_HEADER_BYTES, gotBytes, 0, gotBytes.length);
            int diff = Arrays.mismatch(refBytes, gotBytes);
            check(diff == -1, "i992: byte-identical (diff=" + diff + "): " + label);
        }

        private static net.minecraft.world.level.chunk.LevelChunkSection makeSection(
            net.minecraft.world.level.chunk.PalettedContainer<net.minecraft.world.level.block.state.BlockState> states,
            net.minecraft.world.level.chunk.PalettedContainerRO<Holder<net.minecraft.world.level.biome.Biome>> biomes
        ) {
            return new net.minecraft.world.level.chunk.LevelChunkSection(states, biomes);
        }

        private static void testSectionStatesByteIdentity(
            Registry<net.minecraft.world.level.biome.Biome> biomeReg
        ) throws Exception {
            var blockReg = net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY;
            var blockStrat = net.minecraft.world.level.chunk.Strategy.createForBlockStates(blockReg);
            var biomeStrat = net.minecraft.world.level.chunk.Strategy.createForNoiseBiomes(biomeReg.asHolderIdMap());
            Holder<net.minecraft.world.level.biome.Biome> plains =
                biomeReg.getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS);
            var defaultBiomes = new WovenContainer<>(plains, biomeStrat);

            var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            var caveAir = net.minecraft.world.level.block.Blocks.CAVE_AIR.defaultBlockState();
            var voidAir = net.minecraft.world.level.block.Blocks.VOID_AIR.defaultBlockState();
            var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
            var deepslate = net.minecraft.world.level.block.Blocks.DEEPSLATE.defaultBlockState();
            List<net.minecraft.world.level.block.state.BlockState> pool = collectDistinctNonAirStates(512);

            NativeBackend backend = NativeBackend.create();
            OffHeapRegion refRing = com.marrow.hostcore.ChunkIngestBridge.allocateRing(backend, 65536L);
            OffHeapRegion gotRing = com.marrow.hostcore.ChunkIngestBridge.allocateRing(backend, 65536L);
            var enc = new com.marrow.hostcore.ChunkIngestBridge.SectionEncoder();
            int[] statesScratch = new int[com.marrow.hostcore.ChunkIngestBridge.SECTION_VOLUME];
            int[] paletteScratch = new int[com.marrow.hostcore.ChunkIngestBridge.MAX_INDIRECT_PALETTE_LEN];
            Object[] snapScratch = new Object[2];
            byte[] sky = new byte[com.marrow.hostcore.ChunkIngestBridge.LIGHT_ARRAY_BYTES];
            byte[] blk = new byte[com.marrow.hostcore.ChunkIngestBridge.LIGHT_ARRAY_BYTES];
            int[] biomes = new int[com.marrow.hostcore.ChunkIngestBridge.BIOME_COUNT];
            for (int i = 0; i < sky.length; i++) {
                sky[i] = (byte) ((i * 7 + 3) & 0xFF);
                blk[i] = (byte) ((i * 11 + 1) & 0xFF);
            }
            for (int i = 0; i < biomes.length; i++) {
                biomes[i] = i % 5;
            }
            java.util.SplittableRandom rng = new java.util.SplittableRandom(992L);

            // 1. Empty/air and cave_air/void_air only.
            var airSec = makeSection(new WovenContainer<>(air, blockStrat), defaultBiomes);
            assertSectionByteIdentical(enc, refRing, gotRing, airSec, false, 15, 0, null, null, biomes, 0,
                statesScratch, paletteScratch, snapScratch, "all-air");
            var mixedAir = new WovenContainer<>(air, blockStrat);
            mixedAir.set(0, 0, 0, caveAir);
            mixedAir.set(5, 3, 2, voidAir);
            var mixedAirSec = makeSection(mixedAir, defaultBiomes);
            assertSectionByteIdentical(enc, refRing, gotRing, mixedAirSec, true, 15, 0, null, null, biomes, 0,
                statesScratch, paletteScratch, snapScratch, "mixed-air-only");

            // 2. SingleValuePalette (non-air solid stone and deepslate).
            var stonePc = new WovenContainer<>(stone, blockStrat);
            assertSectionByteIdentical(enc, refRing, gotRing, makeSection(stonePc, defaultBiomes), false,
                0, 0, null, null, biomes, com.marrow.hostcore.ChunkIngestBridge.FLAG_COLUMN_END,
                statesScratch, paletteScratch, snapScratch, "single-stone");
            check(stonePc.snapshotCalls == 1, "i992: single-stone took woven snapshot path");
            var deepPc = new WovenContainer<>(deepslate, blockStrat);
            assertSectionByteIdentical(enc, refRing, gotRing, makeSection(deepPc, defaultBiomes), false,
                0, 0, sky, blk, biomes, 0, statesScratch, paletteScratch, snapScratch, "single-deepslate");

            // 3. LinearPalette (2..16 states) and HashMapPalette (17..256 states), including air variants & unused entries.
            for (int n : new int[] { 2, 3, 5, 8, 9, 16, 17, 32, 33, 64, 128, 256 }) {
                var pc = new WovenContainer<>(pool.get(0), blockStrat);
                // Populate in reverse-ish order so palette order differs from first-seen YZX order.
                for (int k = 1; k < n; k++) {
                    pc.set(15 - (k & 15), 15 - ((k >> 8) & 15), 15 - ((k >> 4) & 15), pool.get(k));
                }
                for (int i = 0; i < 4096; i++) {
                    int pick = rng.nextInt(n);
                    pc.set(i & 15, (i >> 8) & 15, (i >> 4) & 15, pool.get(pick));
                }
                pc.marrow$snapshotData(snapScratch);
                boolean expectedKind = n <= 16
                    ? snapScratch[0] instanceof net.minecraft.world.level.chunk.LinearPalette<?>
                    : snapScratch[0] instanceof net.minecraft.world.level.chunk.HashMapPalette<?>;
                snapScratch[0] = null;
                snapScratch[1] = null;
                check(expectedKind, "i992: expected palette kind for n=" + n);
                pc.snapshotCalls = 0;
                assertSectionByteIdentical(enc, refRing, gotRing, makeSection(pc, defaultBiomes), false,
                    0, 0, sky, blk, biomes, 0, statesScratch, paletteScratch, snapScratch, "indirect-n=" + n);
                check(pc.snapshotCalls == 1, "i992: indirect-n=" + n + " took single snapshot");
            }

            // 4. LinearPalette & HashMapPalette with air + cave_air + void_air + unused removed entry.
            var cavePc = new WovenContainer<>(stone, blockStrat);
            cavePc.set(0, 0, 0, caveAir);
            cavePc.set(1, 0, 0, voidAir);
            cavePc.set(2, 0, 0, air);
            cavePc.set(3, 0, 0, deepslate);
            cavePc.set(3, 0, 0, stone); // deepslate remains in palette as an unused entry
            assertSectionByteIdentical(enc, refRing, gotRing, makeSection(cavePc, defaultBiomes), false,
                12, 4, null, null, null, 0, statesScratch, paletteScratch, snapScratch, "linear-air-variants-unused");

            var hashCavePc = new WovenContainer<>(air, blockStrat);
            for (int k = 0; k < 24; k++) {
                hashCavePc.set(k & 15, 1, (k >> 4) & 15, pool.get(k));
            }
            hashCavePc.set(0, 0, 0, caveAir);
            hashCavePc.set(1, 0, 0, voidAir);
            hashCavePc.set(2, 0, 0, air);
            // Overwrite one state so it becomes unused in HashMapPalette.
            hashCavePc.set(0, 1, 0, stone);
            assertSectionByteIdentical(enc, refRing, gotRing, makeSection(hashCavePc, defaultBiomes), false,
                0, 0, sky, null, biomes, 0, statesScratch, paletteScratch, snapScratch, "hashmap-air-variants-unused");

            // 5. Duplicate palette entries injected via PalettedContainer.read(FriendlyByteBuf),
            // plus dirty unused high bits in 5-bit SimpleBitStorage.
            for (int bits : new int[] { 4, 5 }) {
                var dupPc = new WovenContainer<>(air, blockStrat);
                int stoneId = net.minecraft.world.level.block.Block.getId(stone);
                int deepId = net.minecraft.world.level.block.Block.getId(deepslate);
                int caveId = net.minecraft.world.level.block.Block.getId(caveAir);
                int voidId = net.minecraft.world.level.block.Block.getId(voidAir);
                int[] wirePal = { stoneId, caveId, stoneId, voidId, deepId, deepId };
                int epl = 64 / bits;
                int lc = com.marrow.hostcore.ChunkIngestBridge.requiredLongCount(bits);
                long[] raw = new long[lc];
                for (int i = 0; i < 4096; i++) {
                    int sp = (i * 5 + 1) % wirePal.length;
                    int wi = i / epl;
                    raw[wi] |= ((long) sp) << ((i - wi * epl) * bits);
                }
                if (bits == 5) {
                    raw[0] |= 0xFL << 60;
                    raw[lc - 1] |= ~((1L << 20) - 1L);
                }
                ByteBuf rawBuf = Unpooled.buffer();
                try {
                    FriendlyByteBuf fbuf = new FriendlyByteBuf(rawBuf);
                    fbuf.writeByte(bits);
                    fbuf.writeVarInt(wirePal.length);
                    for (int id : wirePal) {
                        fbuf.writeVarInt(id);
                    }
                    for (long w : raw) {
                        fbuf.writeLong(w);
                    }
                    dupPc.read(fbuf);
                } finally {
                    rawBuf.release();
                }
                assertSectionByteIdentical(enc, refRing, gotRing, makeSection(dupPc, defaultBiomes), false,
                    15, 0, null, blk, biomes, 0, statesScratch, paletteScratch, snapScratch,
                    "wire-dup-palette-bits=" + bits);
            }

            // 6. GlobalPalette (257, 300, 512 distinct states, plus shrunk back to <= 256 and to 1).
            for (int n : new int[] { 257, 300, 512 }) {
                var gpc = new WovenContainer<>(air, blockStrat);
                for (int i = 0; i < 4096; i++) {
                    var st = (i == 0) ? caveAir : (i == 1 ? voidAir : pool.get(i % n));
                    gpc.set(i & 15, (i >> 8) & 15, (i >> 4) & 15, st);
                }
                gpc.marrow$snapshotData(snapScratch);
                check(snapScratch[0] instanceof net.minecraft.world.level.chunk.GlobalPalette<?>,
                    "i992: expected GlobalPalette for n=" + n);
                snapScratch[0] = null;
                snapScratch[1] = null;
                assertSectionByteIdentical(enc, refRing, gotRing, makeSection(gpc, defaultBiomes), false,
                    0, 0, sky, blk, biomes, 0, statesScratch, paletteScratch, snapScratch, "global-n=" + n);
                if (n == 257) {
                    // Shrink back to 4 distinct states while container stays on GlobalPalette.
                    for (int i = 0; i < 4096; i++) {
                        gpc.set(i & 15, (i >> 8) & 15, (i >> 4) & 15, pool.get(i & 3));
                    }
                    assertSectionByteIdentical(enc, refRing, gotRing, makeSection(gpc, defaultBiomes), false,
                        0, 0, null, null, null, 0, statesScratch, paletteScratch, snapScratch, "global-shrunk-4");
                    // Shrink back to 1 distinct state.
                    for (int i = 0; i < 4096; i++) {
                        gpc.set(i & 15, (i >> 8) & 15, (i >> 4) & 15, stone);
                    }
                    assertSectionByteIdentical(enc, refRing, gotRing, makeSection(gpc, defaultBiomes), false,
                        0, 0, null, null, null, 0, statesScratch, paletteScratch, snapScratch, "global-shrunk-1");
                }
            }

            // 7. ENCODE_PALETTE_MISS retry (1 stale -> retry succeeds; 2 stale -> block-by-block fallback).
            var retryPc = new WovenContainer<>(stone, blockStrat);
            retryPc.set(1, 0, 0, deepslate);
            retryPc.stalePalette = new net.minecraft.world.level.chunk.SingleValuePalette<>(List.of(stone));
            retryPc.staleAttemptsRemaining = 1;
            retryPc.snapshotCalls = 0;
            assertSectionByteIdentical(enc, refRing, gotRing, makeSection(retryPc, defaultBiomes), false,
                15, 0, null, null, null, 0, statesScratch, paletteScratch, snapScratch, "retry-once");
            check(retryPc.snapshotCalls == 2, "i992: retry-once took 2 snapshots, got " + retryPc.snapshotCalls);

            retryPc.staleAttemptsRemaining = 2;
            retryPc.snapshotCalls = 0;
            assertSectionByteIdentical(enc, refRing, gotRing, makeSection(retryPc, defaultBiomes), false,
                15, 0, null, null, null, 0, statesScratch, paletteScratch, snapScratch, "retry-fallback");
            check(retryPc.snapshotCalls == 2, "i992: retry-fallback stopped after 2 snapshots");

            // 8. Unpatched PalettedContainer fallback and RING_FULL backpressure.
            var plainPc = new net.minecraft.world.level.chunk.PalettedContainer<>(stone, blockStrat);
            plainPc.set(2, 3, 4, deepslate);
            plainPc.set(5, 6, 7, caveAir);
            assertSectionByteIdentical(enc, refRing, gotRing, makeSection(plainPc, defaultBiomes), false,
                15, 0, null, null, biomes, 0, statesScratch, paletteScratch, snapScratch, "unpatched-fallback");

            OffHeapRegion tiny = com.marrow.hostcore.ChunkIngestBridge.allocateRing(backend, 64L);
            retryPc.staleAttemptsRemaining = 0;
            check(!Mc264Adapter.encodeSectionStatesIfFits(
                    enc, tiny, makeSection(retryPc, defaultBiomes), false,
                    0, 0, 0, 0, 1, false, 15, 0, null, null, null, 0,
                    statesScratch, paletteScratch, snapScratch),
                "i992: RING_FULL returns false");
            check(com.marrow.hostcore.ChunkIngestBridge.dropped(tiny) == 0L,
                "i992: RING_FULL does not increment dropped");

            // 9. u32 BlockState IDs > 65535 (#707) across single, linear, hashmap, and global palettes.
            var hi0 = net.minecraft.world.level.block.Blocks.GOLD_BLOCK.defaultBlockState();
            var hi1 = net.minecraft.world.level.block.Blocks.DIAMOND_BLOCK.defaultBlockState();
            var hi2 = net.minecraft.world.level.block.Blocks.EMERALD_BLOCK.defaultBlockState();
            int orig0 = blockReg.getId(hi0);
            int orig1 = blockReg.getId(hi1);
            int orig2 = blockReg.getId(hi2);
            java.lang.reflect.Field nextIdF = net.minecraft.core.IdMapper.class.getDeclaredField("nextId");
            java.lang.reflect.Field idToTF = net.minecraft.core.IdMapper.class.getDeclaredField("idToT");
            java.lang.reflect.Field tToIdF = net.minecraft.core.IdMapper.class.getDeclaredField("tToId");
            nextIdF.setAccessible(true);
            idToTF.setAccessible(true);
            tToIdF.setAccessible(true);
            int origNextId = nextIdF.getInt(blockReg);
            @SuppressWarnings("unchecked")
            List<Object> idToT = (List<Object>) idToTF.get(blockReg);
            @SuppressWarnings("unchecked")
            it.unimi.dsi.fastutil.objects.Reference2IntMap<Object> tToId =
                (it.unimi.dsi.fastutil.objects.Reference2IntMap<Object>) tToIdF.get(blockReg);
            int origListSize = idToT.size();
            try {
                blockReg.addMapping(hi0, 65536);
                blockReg.addMapping(hi1, 70000);
                blockReg.addMapping(hi2, 131072);
                net.minecraft.core.IdMap<net.minecraft.world.level.block.state.BlockState> wideMap =
                    new net.minecraft.core.IdMap<>() {
                        @Override
                        public int getId(net.minecraft.world.level.block.state.BlockState v) {
                            return blockReg.getId(v);
                        }

                        @Override
                        public net.minecraft.world.level.block.state.BlockState byId(int id) {
                            return blockReg.byId(id);
                        }

                        @Override
                        public int size() {
                            return 131073;
                        }

                        @Override
                        public java.util.Iterator<net.minecraft.world.level.block.state.BlockState> iterator() {
                            return blockReg.iterator();
                        }
                    };
                var wideStrat = net.minecraft.world.level.chunk.Strategy.createForBlockStates(wideMap);

                var u32Single = new WovenContainer<>(hi1, wideStrat);
                assertSectionByteIdentical(enc, refRing, gotRing, makeSection(u32Single, defaultBiomes), false,
                    15, 0, null, null, null, 0, statesScratch, paletteScratch, snapScratch, "u32-single");

                var u32Lin = new WovenContainer<>(stone, wideStrat);
                u32Lin.set(0, 0, 0, hi0);
                u32Lin.set(1, 0, 0, hi1);
                u32Lin.set(2, 0, 0, caveAir);
                assertSectionByteIdentical(enc, refRing, gotRing, makeSection(u32Lin, defaultBiomes), false,
                    0, 0, sky, blk, biomes, 0, statesScratch, paletteScratch, snapScratch, "u32-linear");

                // Unused > 65535 entry must stay compact OP_INDIRECT_PALETTED.
                u32Lin.set(0, 0, 0, stone);
                u32Lin.set(1, 0, 0, deepslate);
                assertSectionByteIdentical(enc, refRing, gotRing, makeSection(u32Lin, defaultBiomes), false,
                    15, 0, null, null, null, 0, statesScratch, paletteScratch, snapScratch, "u32-linear-unused");
                check((gotRing.getByte(com.marrow.hostcore.ChunkIngestBridge.RING_HEADER_BYTES
                        + com.marrow.hostcore.ChunkIngestBridge.REC_OFF_OP_MODE) & 0xFF)
                        == com.marrow.hostcore.ChunkIngestBridge.OP_INDIRECT_PALETTED,
                    "i992: unused >65535 palette entry stays OP_INDIRECT_PALETTED");

                var u32Hash = new WovenContainer<>(hi0, wideStrat);
                for (int k = 0; k < 24; k++) {
                    u32Hash.set(k & 15, 0, (k >> 4) & 15, pool.get(k));
                }
                u32Hash.set(15, 15, 15, hi2);
                assertSectionByteIdentical(enc, refRing, gotRing, makeSection(u32Hash, defaultBiomes), false,
                    0, 0, null, null, biomes, 0, statesScratch, paletteScratch, snapScratch, "u32-hashmap");

                var u32Global = new WovenContainer<>(air, wideStrat);
                for (int i = 0; i < 300; i++) {
                    u32Global.set(i & 15, (i >> 8) & 15, (i >> 4) & 15, pool.get(i));
                }
                u32Global.set(15, 15, 15, hi2);
                u32Global.set(14, 15, 15, hi0);
                assertSectionByteIdentical(enc, refRing, gotRing, makeSection(u32Global, defaultBiomes), false,
                    0, 0, null, null, biomes, 0, statesScratch, paletteScratch, snapScratch, "u32-global");
            } finally {
                tToId.put(hi0, orig0);
                tToId.put(hi1, orig1);
                tToId.put(hi2, orig2);
                idToT.subList(origListSize, idToT.size()).clear();
                nextIdF.setInt(blockReg, origNextId);
            }
        }

        private static void assertBiomesMatchRef(
            net.minecraft.world.level.chunk.LevelChunkSection section,
            Registry<net.minecraft.world.level.biome.Biome> biomeReg,
            String label
        ) {
            int[] ref = new int[com.marrow.hostcore.ChunkIngestBridge.BIOME_COUNT];
            int bi = 0;
            for (int by = 0; by < 4; by++) {
                for (int bz = 0; bz < 4; bz++) {
                    for (int bx = 0; bx < 4; bx++) {
                        Holder<net.minecraft.world.level.biome.Biome> h = section.getBiome(bx << 2, by << 2, bz << 2);
                        int id = (h != null && h.isBound()) ? biomeReg.getId(h.value()) : -1;
                        ref[bi++] = id >= 0 ? id : 0;
                    }
                }
            }
            int[] got = new int[com.marrow.hostcore.ChunkIngestBridge.BIOME_COUNT];
            Arrays.fill(got, -99);
            Object[] snap = new Object[2];
            Mc264Adapter.copySectionBiomes(section, biomeReg, got, snap);
            check(snap[0] == null && snap[1] == null, "i992: biome snapScratch cleared: " + label);
            check(Arrays.equals(ref, got), "i992: biomes match reference: " + label);
        }

        private static void testSectionBiomesIdentity(Registry<net.minecraft.world.level.biome.Biome> biomeReg) {
            var blockStrat = net.minecraft.world.level.chunk.Strategy.createForBlockStates(
                net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY);
            // 26.4.1 LevelChunkSection stores 16x16x16 per-block biomes (Strategy.createForBiomes).
            var biomeStrat = net.minecraft.world.level.chunk.Strategy.createForBiomes(biomeReg.asHolderIdMap());
            var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            List<Holder.Reference<net.minecraft.world.level.biome.Biome>> all = biomeReg.listElements().toList();
            check(all.size() >= 10, "i992: at least 10 biomes in 26.4.1 registry");

            // Single biome (ZeroBitStorage).
            var single = new WovenContainer<Holder<net.minecraft.world.level.biome.Biome>>(all.get(3), biomeStrat);
            assertBiomesMatchRef(makeSection(new WovenContainer<>(air, blockStrat), single), biomeReg, "single-biome");
            check(single.snapshotCalls == 1, "i992: single-biome took woven snapshot");

            // Multi-biome (2, 4, 10 biomes, spanning linear and global biome strategies) at quart origins.
            for (int n : new int[] { 2, 4, 10 }) {
                var multi = new WovenContainer<Holder<net.minecraft.world.level.biome.Biome>>(all.get(0), biomeStrat);
                for (int by = 0; by < 4; by++) {
                    for (int bz = 0; bz < 4; bz++) {
                        for (int bx = 0; bx < 4; bx++) {
                            multi.set(bx << 2, by << 2, bz << 2, all.get((by * 16 + bz * 4 + bx) % n));
                        }
                    }
                }
                // Non-origin block inside quart (0, 0, 0) must not overwrite the sampled origin (0, 0, 0).
                multi.set(1, 0, 0, all.get(9));
                assertBiomesMatchRef(makeSection(new WovenContainer<>(air, blockStrat), multi),
                    biomeReg, "multi-biome-n=" + n);
                check(multi.snapshotCalls == 1, "i992: multi-biome took woven snapshot n=" + n);
            }

            // Unpatched fallback samples quart origins (bx << 2, by << 2, bz << 2).
            var plain = new net.minecraft.world.level.chunk.PalettedContainer<Holder<net.minecraft.world.level.biome.Biome>>(
                all.get(1), biomeStrat);
            plain.set(12, 8, 4, all.get(5));
            plain.set(3, 2, 1, all.get(7));
            assertBiomesMatchRef(makeSection(new WovenContainer<>(air, blockStrat), plain),
                biomeReg, "unpatched-biome");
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

    /** Compile-only-safe checks for {@link TerrainStrandSubdivider} (no Netty/SLF4J/LWJGL/Bootstrap). */
    private static final class TerrainSubdivPureChecks {
        private TerrainSubdivPureChecks() {}

        static void runAll() throws Exception {
            TerrainStrandSubdivider.reset();
            try {
                testConstantsAndAuxLayout();
                testQuantizationAndTangents();
                testClassificationAndHorizontalSkip();
                testValleyDetection();
                testBuildSubQuadsAndFrontBackStability();
                testInterpolationAndDisabledFastPath();
                testBoundedCacheAndSinkLifecycle();
            } finally {
                TerrainStrandSubdivider.reset();
            }
        }

        private static void testConstantsAndAuxLayout() {
            check(TerrainStrandSubdivider.AUX_FORMAT_VERSION == 1, "AUX_FORMAT_VERSION == 1");
            check(TerrainStrandSubdivider.FACE_AUX_OFFSET == 28L, "subdiv FACE_AUX_OFFSET == 28");
            check(TerrainStrandSubdivider.VALID_CLASS_MASK == 0x057E, "VALID_CLASS_MASK == 0x057E");
            check((TerrainStrandSubdivider.VALID_CLASS_MASK & (1 << TerrainMaterialClassifier.MAT_RIGID)) == 0,
                "VALID_CLASS_MASK excludes MAT_RIGID");
            check((TerrainStrandSubdivider.VALID_CLASS_MASK & (1 << TerrainMaterialClassifier.MAT_LEAVES)) == 0,
                "VALID_CLASS_MASK excludes MAT_LEAVES");
            check((TerrainStrandSubdivider.VALID_CLASS_MASK & (1 << TerrainMaterialClassifier.MAT_GROUND_COVER)) == 0,
                "VALID_CLASS_MASK excludes MAT_GROUND_COVER");
            check(!TerrainStrandSubdivider.hasStrand(0), "0 has no FLAG_HAS_STRAND");
            check(!TerrainStrandSubdivider.hasStrand(0x7FFF_FFFF), "0x7FFFFFFF has no FLAG_HAS_STRAND");

            int[] masks = {
                TerrainStrandSubdivider.CENTER_X_MASK,
                TerrainStrandSubdivider.CENTER_Z_MASK,
                TerrainStrandSubdivider.TANGENT_MASK,
                TerrainStrandSubdivider.STRAND_IDX_MASK,
                TerrainStrandSubdivider.U_MIN_MASK,
                TerrainStrandSubdivider.U_MAX_MASK,
                TerrainStrandSubdivider.TOP_ROW_MASK,
                TerrainStrandSubdivider.FLAG_SUBDIVIDED_VERT,
                TerrainStrandSubdivider.FLAG_OPEN_EDGES,
                TerrainStrandSubdivider.FLAG_MULTI_STRAND,
                TerrainStrandSubdivider.FLAG_HAS_STRAND
            };
            int union = 0;
            for (int i = 0; i < masks.length; i++) {
                check(masks[i] != 0, "aux mask " + i + " non-zero");
                check((union & masks[i]) == 0, "aux mask " + i + " disjoint from prior masks");
                union |= masks[i];
            }
            check(union == 0xFFFF_FFFF, "aux masks cover all 32 bits exactly: 0x" + Integer.toHexString(union));

            int full = TerrainStrandSubdivider.packAux(31, 31, 7, 7, 0, 16, 15,
                TerrainStrandSubdivider.ALL_FLAGS_MASK);
            check(TerrainStrandSubdivider.hasStrand(full), "full hasStrand");
            check(TerrainStrandSubdivider.unpackCenterX(full) == 31, "full centerX");
            check(TerrainStrandSubdivider.unpackCenterZ(full) == 31, "full centerZ");
            check(TerrainStrandSubdivider.unpackTangentIdx(full) == 7, "full tangentIdx");
            check(TerrainStrandSubdivider.unpackStrandIdx(full) == 7, "full strandIdx");
            check(TerrainStrandSubdivider.unpackUMin(full) == 0, "full uMin");
            check(TerrainStrandSubdivider.unpackUMax(full) == 16, "full uMax");
            check(TerrainStrandSubdivider.unpackTopRow(full) == 15, "full topRow");
            check(TerrainStrandSubdivider.unpackFlags(full) == TerrainStrandSubdivider.ALL_FLAGS_MASK, "full flags");

            int sample = TerrainStrandSubdivider.packAux(5, 23, 2, 4, 3, 11, 6,
                TerrainStrandSubdivider.FLAG_MULTI_STRAND | TerrainStrandSubdivider.FLAG_OPEN_EDGES);
            check(TerrainStrandSubdivider.unpackCenterX(sample) == 5
                    && TerrainStrandSubdivider.unpackCenterZ(sample) == 23
                    && TerrainStrandSubdivider.unpackTangentIdx(sample) == 2
                    && TerrainStrandSubdivider.unpackStrandIdx(sample) == 4
                    && TerrainStrandSubdivider.unpackUMin(sample) == 3
                    && TerrainStrandSubdivider.unpackUMax(sample) == 11
                    && TerrainStrandSubdivider.unpackTopRow(sample) == 6
                    && TerrainStrandSubdivider.unpackFlags(sample)
                        == (TerrainStrandSubdivider.FLAG_MULTI_STRAND | TerrainStrandSubdivider.FLAG_OPEN_EDGES),
                "sample auxBits round-trip");

            // Clamping and unknown flag stripping (including uMax <= uMin -> uMin + 1).
            int clamped = TerrainStrandSubdivider.packAux(-4, 99, 10, 12, 15, 10, 99, 0x0FFF_FFFF);
            check(TerrainStrandSubdivider.unpackCenterX(clamped) == 0
                    && TerrainStrandSubdivider.unpackCenterZ(clamped) == 31
                    && TerrainStrandSubdivider.unpackTangentIdx(clamped) == 2
                    && TerrainStrandSubdivider.unpackStrandIdx(clamped) == 7
                    && TerrainStrandSubdivider.unpackUMin(clamped) == 15
                    && TerrainStrandSubdivider.unpackUMax(clamped) == 16
                    && TerrainStrandSubdivider.unpackTopRow(clamped) == 15
                    && TerrainStrandSubdivider.unpackFlags(clamped) == 0,
                "clamped auxBits and stripped unknown flags");
        }

        private static void testQuantizationAndTangents() {
            check(TerrainStrandSubdivider.quantizeCenter(0.0f) == 0, "qCenter 0");
            check(TerrainStrandSubdivider.quantizeCenter(1.0f) == 31, "qCenter 1");
            check(TerrainStrandSubdivider.quantizeCenter(-0.5f) == 0, "qCenter neg");
            check(TerrainStrandSubdivider.quantizeCenter(2.5f) == 31, "qCenter >1");
            check(TerrainStrandSubdivider.quantizeCenter(Float.NaN) == 0, "qCenter NaN");
            check(TerrainStrandSubdivider.quantizeCenter(Float.POSITIVE_INFINITY) == 0, "qCenter Inf");

            for (int k = 0; k < 8; k++) {
                double ang = k * (Math.PI / 8.0);
                float tx = (float) Math.cos(ang);
                float tz = (float) Math.sin(ang);
                int fwd = TerrainStrandSubdivider.quantizeTangent(tx, tz);
                int rev = TerrainStrandSubdivider.quantizeTangent(-tx, -tz);
                check(fwd == k && rev == k, "tangent " + k + " fwd=" + fwd + " rev=" + rev);
                boolean ff = TerrainStrandSubdivider.isCanonicalTangentFlipped(tx, tz, fwd);
                boolean fr = TerrainStrandSubdivider.isCanonicalTangentFlipped(-tx, -tz, rev);
                check(!ff && fr, "tangent " + k + " opposite flip parity");
            }
            // Near-pi wraparound around +X / -X must still agree and have opposite flip parity.
            int w1 = TerrainStrandSubdivider.quantizeTangent(-1.0f, 1.0e-3f);
            int w2 = TerrainStrandSubdivider.quantizeTangent(1.0f, -1.0e-3f);
            check(w1 == 0 && w2 == 0, "near-pi tangent wraps to 0");
            check(TerrainStrandSubdivider.isCanonicalTangentFlipped(-1.0f, 1.0e-3f, w1)
                    != TerrainStrandSubdivider.isCanonicalTangentFlipped(1.0f, -1.0e-3f, w2),
                "near-pi wrap keeps opposite flip parity");
        }

        private static void testClassificationAndHorizontalSkip() {
            check(TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_FLOWER, "minecraft", "block/poppy"),
                "MAT_FLOWER single-stem");
            check(TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_SAPLING, "minecraft", "block/oak_sapling"),
                "MAT_SAPLING single-stem");
            check(TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_POTTED_PLANT, "minecraft", "block/short_grass"),
                "MAT_POTTED_PLANT single-stem");
            check(TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_GRASS_FOLIAGE, "minecraft", "block/fern"),
                "fern single-stem");
            check(TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_TALL_PLANT, "minecraft", "block/large_fern_top"),
                "large_fern_top single-stem");
            check(TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_GRASS_FOLIAGE, "mymod", "block/giant_fern"),
                "modded *_fern single-stem");
            check(TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_TALL_PLANT, "minecraft", "block/sunflower_top"),
                "sunflower single-stem");
            check(TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_GRASS_FOLIAGE, "minecraft", "block/red_mushroom"),
                "mushroom single-stem");
            check(!TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_GRASS_FOLIAGE, "minecraft", "block/short_grass"),
                "short_grass multi-blade");
            check(!TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_CROP, "minecraft", "block/wheat_stage7"),
                "wheat multi-blade");
            check(!TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_TALL_PLANT, "minecraft", "block/sugar_cane"),
                "sugar_cane multi-blade");
            check(!TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_UNDERWATER, "minecraft", "block/seagrass"),
                "seagrass multi-blade");
            check(!TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_UNDERWATER, "minecraft", "block/kelp"),
                "kelp multi-blade");
            check(!TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_HANGING, "minecraft", "block/vine"),
                "vine multi-blade");
            check(!TerrainStrandSubdivider.isSingleStem(TerrainMaterialClassifier.MAT_GRASS_FOLIAGE, "mymod", "block/meadow_grass"),
                "modded grass multi-blade");

            // Note: Direction.<clinit> loads commons-lang3 (absent on 18-jar compile-only CP);
            // Direction.UP/DOWN/SOUTH enum checks run in BootstrapRunner (4d/4e).
            var flatNorth = makeUvQuad(0, 0.5f, 0, 0, 0.5f, 1, 1, 0.5f, 1, 1, 0.5f, 0, 0, 0, 0, 1, 1, 1, 1, 0,
                null, null);
            var shallowTilt = makeUvQuad(0, 0.2f, 0, 0, 0.0f, 1, 1, 0.0f, 1, 1, 0.2f, 0, 0, 0, 0, 1, 1, 1, 1, 0,
                null, null);
            var degen = makeUvQuad(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 0,
                null, null);
            var vert = makeUvQuad(0, 1, 0.5f, 0, 0, 0.5f, 1, 0, 0.5f, 1, 1, 0.5f, 0, 0, 0, 1, 1, 1, 1, 0,
                null, null);
            var diag = makeUvQuad(0.05f, 1, 0.05f, 0.05f, 0, 0.05f, 0.95f, 0, 0.95f, 0.95f, 1, 0.95f,
                0, 0, 0, 1, 1, 1, 1, 0, null, null);
            check(TerrainStrandSubdivider.isHorizontalQuad(null), "null isHorizontal");
            check(TerrainStrandSubdivider.isHorizontalQuad(flatNorth), "flat |ny| skipped");
            check(TerrainStrandSubdivider.isHorizontalQuad(shallowTilt), "shallow |ny|-dominant skipped");
            check(TerrainStrandSubdivider.isHorizontalQuad(degen), "degenerate skipped");
            check(!TerrainStrandSubdivider.isHorizontalQuad(vert), "vertical SOUTH kept");
            check(!TerrainStrandSubdivider.isHorizontalQuad(diag), "45-deg diagonal kept");
        }

        private static void testValleyDetection() {
            int[] empty = new int[16];
            check(TerrainStrandSubdivider.detectStrands(empty, 0, 16, 0, 16, false, false).length == 0,
                "all-transparent -> 0 strands");

            // 3 blades separated by 100% transparent columns: [1,4), [6,9), [12,15).
            int[] three = new int[16];
            int bits3 = cols(1, 4) | cols(6, 9) | cols(12, 15);
            java.util.Arrays.fill(three, bits3);
            int[] s3 = TerrainStrandSubdivider.detectStrands(three, 0, 16, 0, 16, false, false);
            check(s3.length == 3
                    && spanEq(s3[0], 1, 4) && spanEq(s3[1], 6, 9) && spanEq(s3[2], 12, 15),
                "3 transparent-gap blades exact");
            int[] s3Stem = TerrainStrandSubdivider.detectStrands(three, 0, 16, 0, 16, true, false);
            check(s3Stem.length == 1 && spanEq(s3Stem[0], 1, 15), "singleStem keeps 1 span [1,15)");

            // Sugar-cane-like 4 stalks with non-adjacent 1px leaf nubs (zero-adjacency seams at 4, 8, 12).
            int[] cane = new int[16];
            int stalks = cols(1, 3) | cols(5, 7) | cols(9, 11) | cols(13, 15);
            java.util.Arrays.fill(cane, stalks);
            cane[2] |= (1 << 0) | (1 << 3) | (1 << 7) | (1 << 11) | (1 << 15);
            cane[10] |= (1 << 4) | (1 << 8) | (1 << 12);
            int[] sc = TerrainStrandSubdivider.detectStrands(cane, 0, 16, 0, 16, false, false);
            check(sc.length == 4
                    && spanEq(sc[0], 0, 4) && spanEq(sc[1], 4, 8)
                    && spanEq(sc[2], 8, 12) && spanEq(sc[3], 12, 16),
                "sugar-cane zero-seam split -> 4 exact stalks");

            // Grounded clump touching in bottom 4 root rows (12..15), split by valley at col 8 in upper 12 rows.
            int[] grounded = new int[16];
            for (int r = 0; r < 12; r++) {
                grounded[r] = cols(1, 7) | cols(9, 15);
            }
            for (int r = 12; r < 16; r++) {
                grounded[r] = cols(1, 15);
            }
            int[] sg = TerrainStrandSubdivider.detectStrands(grounded, 0, 16, 0, 16, false, false);
            check(sg.length == 2 && (sg[0] & 0xFF) == 1 && ((sg[1] >>> 8) & 0xFF) == 15,
                "grounded tip-valley split -> 2 strands, got " + sg.length);

            // Hanging clump touching in top 4 anchor rows (0..3), split in bottom 12 rows.
            int[] hanging = new int[16];
            for (int r = 0; r < 4; r++) {
                hanging[r] = cols(1, 15);
            }
            for (int r = 4; r < 16; r++) {
                hanging[r] = cols(1, 7) | cols(9, 15);
            }
            int[] sh = TerrainStrandSubdivider.detectStrands(hanging, 0, 16, 0, 16, false, true);
            check(sh.length == 2, "hanging tip-valley split -> 2 strands, got " + sh.length);

            // 8 alternating 1px blades stays <= MAX_STRANDS (8).
            int[] alt = new int[16];
            java.util.Arrays.fill(alt, 0x5555);
            int[] sa = TerrainStrandSubdivider.detectStrands(alt, 0, 16, 0, 16, false, false);
            check(sa.length == 8 && sa.length <= TerrainStrandSubdivider.MAX_STRANDS,
                "alternating 1px blades capped at <= 8, got " + sa.length);
        }

        private static void testBuildSubQuadsAndFrontBackStability() {
            // Blade A: cols [1, 5), rows [0, 16) (tall -> 3 tiers, open edges).
            // Blade B: cols [10, 16), rows [12, 16) (short -> 1 tier, 2 upper transparent cells culled, touches col 15 -> not open).
            int[] mask = new int[16];
            for (int r = 0; r < 16; r++) mask[r] |= cols(1, 5);
            for (int r = 12; r < 16; r++) mask[r] |= cols(10, 16);

            // Vanilla FaceBakery order (TL, BL, BR, TR -> a is vertical, b is horizontal), atlas sub-rect [0.25, 0.5] x [0.5, 0.75].
            var front = makeUvQuad(
                0f, 1f, 0.25f, 0f, 0f, 0.25f, 1f, 0f, 0.25f, 1f, 1f, 0.25f,
                0.25f, 0.5f, 0.25f, 0.75f, 0.5f, 0.75f, 0.5f, 0.5f,
                null, null);
            var subs = TerrainStrandSubdivider.buildSubQuadsFromMask(
                front, 0.25f, 0.5f, 0.5f, 0.75f, mask, false, false);
            check(subs.length == 4, "tall(3) + short(1) with 2 culled transparent cells = 4, got " + subs.length);
            int tallCount = 0, shortCount = 0;
            for (var sq : subs) {
                int aux = sq.auxBits;
                check(TerrainStrandSubdivider.hasStrand(aux), "sub hasStrand");
                check((aux & TerrainStrandSubdivider.FLAG_MULTI_STRAND) != 0, "sub MULTI_STRAND");
                check(TerrainStrandSubdivider.unpackTangentIdx(aux) == 0, "SOUTH quad tangentIdx == 0 (+X)");
                check(quadNormalZ(sq.quad) > 0.0f, "front sub-quad preserves +Z CCW winding");
                check(sq.quad.direction() == null, "sub preserves direction");
                if (TerrainStrandSubdivider.unpackStrandIdx(aux) == 0) {
                    tallCount++;
                    check(TerrainStrandSubdivider.unpackUMin(aux) == 1
                            && TerrainStrandSubdivider.unpackUMax(aux) == 5
                            && TerrainStrandSubdivider.unpackTopRow(aux) == 0
                            && (aux & TerrainStrandSubdivider.FLAG_OPEN_EDGES) != 0
                            && (aux & TerrainStrandSubdivider.FLAG_SUBDIVIDED_VERT) != 0,
                        "tall blade auxBits exact");
                } else {
                    shortCount++;
                    check(TerrainStrandSubdivider.unpackStrandIdx(aux) == 1
                            && TerrainStrandSubdivider.unpackUMin(aux) == 10
                            && TerrainStrandSubdivider.unpackUMax(aux) == 16
                            && TerrainStrandSubdivider.unpackTopRow(aux) == 12
                            && (aux & TerrainStrandSubdivider.FLAG_OPEN_EDGES) == 0
                            && (aux & TerrainStrandSubdivider.FLAG_SUBDIVIDED_VERT) == 0,
                        "short blade auxBits exact (closed right edge, 1 tier)");
                }
            }
            check(tallCount == 3 && shortCount == 1, "tall=3 short=1");
            // Adjacent vertical tiers of blade A share exact seam vertices (zero cracks).
            check(subs[0].quad.position1().equals(subs[1].quad.position0())
                    && subs[0].quad.position2().equals(subs[1].quad.position3())
                    && subs[1].quad.position1().equals(subs[2].quad.position0())
                    && subs[0].quad.packedUV1() == subs[1].quad.packedUV0(),
                "adjacent vertical tiers share bit-identical seam positions and UVs");

            // Back face on the same plane (crop.json style: x 1->0, u 0.5->0.25, opposite normal -Z).
            var back = makeUvQuad(
                1f, 1f, 0.25f, 1f, 0f, 0.25f, 0f, 0f, 0.25f, 0f, 1f, 0.25f,
                0.5f, 0.5f, 0.5f, 0.75f, 0.25f, 0.75f, 0.25f, 0.5f,
                null, null);
            var backSubs = TerrainStrandSubdivider.buildSubQuadsFromMask(
                back, 0.25f, 0.5f, 0.5f, 0.75f, mask, false, false);
            check(backSubs.length == subs.length, "back face emits same sub-quad count");
            for (int i = 0; i < subs.length; i++) {
                check(backSubs[i].auxBits == subs[i].auxBits,
                    "front/back auxBits bit-identical at " + i + ": 0x"
                        + Integer.toHexString(subs[i].auxBits) + " vs 0x"
                        + Integer.toHexString(backSubs[i].auxBits));
                check(quadNormalZ(backSubs[i].quad) < 0.0f, "back sub-quad preserves -Z winding");
            }

            // 45-degree diagonal front/back stability (both +X+Z and -X+Z planes).
            var diagF = makeUvQuad(
                0.05f, 1f, 0.05f, 0.05f, 0f, 0.05f, 0.95f, 0f, 0.95f, 0.95f, 1f, 0.95f,
                0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f, null, null);
            var diagB = makeUvQuad(
                0.95f, 1f, 0.95f, 0.95f, 0f, 0.95f, 0.05f, 0f, 0.05f, 0.05f, 1f, 0.05f,
                1f, 0f, 1f, 1f, 0f, 1f, 0f, 0f, null, null);
            var df = TerrainStrandSubdivider.buildSubQuadsFromMask(diagF, 0f, 1f, 0f, 1f, mask, false, false);
            var db = TerrainStrandSubdivider.buildSubQuadsFromMask(diagB, 0f, 1f, 0f, 1f, mask, false, false);
            check(df.length == 4 && db.length == 4, "diagonal front/back counts == 4");
            for (int i = 0; i < 4; i++) {
                check(df[i].auxBits == db[i].auxBits
                        && TerrainStrandSubdivider.unpackTangentIdx(df[i].auxBits) == 2,
                    "diagonal +X+Z front/back auxBits match (tangentIdx=2)");
            }

            // Alternate vertex order (BL, BR, TR, TL -> aIsHoriz == true).
            var altOrder = makeUvQuad(
                0f, 0f, 0.5f, 1f, 0f, 0.5f, 1f, 1f, 0.5f, 0f, 1f, 0.5f,
                0f, 1f, 1f, 1f, 1f, 0f, 0f, 0f, null, null);
            var altSubs = TerrainStrandSubdivider.buildSubQuadsFromMask(altOrder, 0f, 1f, 0f, 1f, mask, false, false);
            check(altSubs.length == 4 && quadNormalZ(altSubs[0].quad) > 0.0f,
                "aIsHoriz vertex order subdivides and preserves winding");

            // Single-stem vertical-only: full horizontal [0, 1] preserved, 3 tiers for 16 rows, 2 tiers for 8 rows, 0 (NO_SPLIT) for 3 rows.
            var stem3 = TerrainStrandSubdivider.buildSubQuadsFromMask(front, 0.25f, 0.5f, 0.5f, 0.75f, mask, true, false);
            check(stem3.length == 3, "single-stem 16 rows -> 3 vertical tiers");
            for (var sq : stem3) {
                float mnX = Math.min(Math.min(sq.quad.position0().x(), sq.quad.position1().x()),
                    Math.min(sq.quad.position2().x(), sq.quad.position3().x()));
                float mxX = Math.max(Math.max(sq.quad.position0().x(), sq.quad.position1().x()),
                    Math.max(sq.quad.position2().x(), sq.quad.position3().x()));
                check(mnX == 0.0f && mxX == 1.0f, "single-stem keeps full horizontal [0,1]");
                check((sq.auxBits & TerrainStrandSubdivider.FLAG_MULTI_STRAND) == 0
                        && (sq.auxBits & TerrainStrandSubdivider.FLAG_SUBDIVIDED_VERT) != 0,
                    "single-stem flags vertical-only");
            }
            int[] mid8 = new int[16];
            for (int r = 8; r < 16; r++) mid8[r] = cols(5, 11);
            var stem2 = TerrainStrandSubdivider.buildSubQuadsFromMask(front, 0.25f, 0.5f, 0.5f, 0.75f, mid8, true, false);
            check(stem2.length == 2
                    && TerrainStrandSubdivider.unpackUMin(stem2[0].auxBits) == 5
                    && TerrainStrandSubdivider.unpackUMax(stem2[0].auxBits) == 11
                    && TerrainStrandSubdivider.unpackTopRow(stem2[0].auxBits) == 8
                    && (stem2[0].auxBits & TerrainStrandSubdivider.FLAG_OPEN_EDGES) != 0,
                "single-stem 8 rows -> 2 tiers with tight [5,11) and OPEN_EDGES");
            int[] tiny3 = new int[16];
            for (int r = 13; r < 16; r++) tiny3[r] = cols(6, 10);
            check(TerrainStrandSubdivider.buildSubQuadsFromMask(front, 0.25f, 0.5f, 0.5f, 0.75f, tiny3, true, false).length == 0,
                "single-stem 3 rows -> NO_SPLIT");

            // Fail-closed cases: all-transparent, 90-deg rotated UV, OOB UV, zero-span sprite, horizontal.
            check(TerrainStrandSubdivider.buildSubQuadsFromMask(front, 0.25f, 0.5f, 0.5f, 0.75f, new int[16], false, false).length == 0,
                "all-transparent -> NO_SPLIT");
            var rotUv = makeUvQuad(
                0f, 1f, 0.5f, 0f, 0f, 0.5f, 1f, 0f, 0.5f, 1f, 1f, 0.5f,
                0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f, null, null);
            check(TerrainStrandSubdivider.buildSubQuadsFromMask(rotUv, 0f, 1f, 0f, 1f, mask, false, false).length == 0,
                "90-deg rotated UV -> NO_SPLIT");
            check(TerrainStrandSubdivider.buildSubQuadsFromMask(front, 0f, 0.1f, 0f, 0.1f, mask, false, false).length == 0,
                "out-of-bounds UV -> NO_SPLIT");
            check(TerrainStrandSubdivider.buildSubQuadsFromMask(front, 0.25f, 0.25f, 0.5f, 0.75f, mask, false, false).length == 0,
                "zero-span sprite UV -> NO_SPLIT");
            var horiz = makeUvQuad(0, 0.5f, 0, 0, 0.5f, 1, 1, 0.5f, 1, 1, 0.5f, 0,
                0, 0, 0, 1, 1, 1, 1, 0, null, null);
            check(TerrainStrandSubdivider.buildSubQuadsFromMask(horiz, 0f, 1f, 0f, 1f, mask, false, false).length == 0,
                "horizontal quad -> NO_SPLIT");

            // Partial-UV quad [2/16, 14/16] x [4/16, 16/16] stays strictly inside parent bounds.
            var partial = makeUvQuad(
                0.125f, 0.75f, 0.5f, 0.125f, 0f, 0.5f, 0.875f, 0f, 0.5f, 0.875f, 0.75f, 0.5f,
                2f / 16f, 4f / 16f, 2f / 16f, 1f, 14f / 16f, 1f, 14f / 16f, 4f / 16f,
                null, null);
            var pSubs = TerrainStrandSubdivider.buildSubQuadsFromMask(partial, 0f, 1f, 0f, 1f, mask, false, false);
            check(pSubs.length > 0, "partial-UV quad subdivides");
            for (var sq : pSubs) {
                for (int c = 0; c < 4; c++) {
                    float px = sq.quad.position(c).x();
                    float py = sq.quad.position(c).y();
                    float pu = net.minecraft.client.model.geom.builders.UVPair.unpackU(sq.quad.packedUV(c));
                    float pv = net.minecraft.client.model.geom.builders.UVPair.unpackV(sq.quad.packedUV(c));
                    check(px >= 0.125f - 1e-5f && px <= 0.875f + 1e-5f
                            && py >= -1e-5f && py <= 0.75f + 1e-5f
                            && pu >= 2f / 16f - 1e-5f && pu <= 14f / 16f + 1e-5f
                            && pv >= 4f / 16f - 1e-5f && pv <= 1f + 1e-5f,
                        "partial-UV sub-quad stays inside parent bounds");
                }
            }
        }

        private static void testInterpolationAndDisabledFastPath() {
            check(TerrainStrandSubdivider.interpolateBrightness(100, 200, 200, 100, 0.0f, 0.0f) == 100, "br (0,0)");
            check(TerrainStrandSubdivider.interpolateBrightness(100, 200, 200, 100, 1.0f, 0.0f) == 200, "br (1,0)");
            check(TerrainStrandSubdivider.interpolateBrightness(100, 200, 200, 100, 0.5f, 0.5f) == 150, "br (0.5,0.5)");
            int lc0 = 0 | (240 << 16);
            int lc1 = 160 | (80 << 16);
            int lc2 = 160 | (80 << 16);
            int lc3 = 0 | (240 << 16);
            int mid = TerrainStrandSubdivider.interpolateLightCoords(lc0, lc1, lc2, lc3, 0.5f, 0.25f);
            check((mid & 0xFF) == 80 && ((mid >>> 16) & 0xFF) == 160, "lightCoords block/sky interpolated independently");

            // Disabled fast path: stampAux(0L) must not even touch MemoryUtil or dereference 0L.
            check(!TerrainStrandSubdivider.isEnabled() && TerrainStrandSubdivider.effectiveMask() == 0, "default disabled");
            TerrainStrandSubdivider.stampAux(0L);
            check(!TerrainStrandSubdivider.tryAddSubdivided(null, 0f, 0f, 0f, null, null), "disabled tryAddSubdivided false");
            // Mask sanitization excludes rigid/leaves/ground cover.
            int invalidOnly = (1 << TerrainMaterialClassifier.MAT_RIGID)
                | (1 << TerrainMaterialClassifier.MAT_LEAVES)
                | (1 << TerrainMaterialClassifier.MAT_GROUND_COVER)
                | (1 << 31);
            check(!TerrainStrandSubdivider.setEffectiveMask(invalidOnly, null)
                    && TerrainStrandSubdivider.effectiveMask() == 0,
                "invalid-only mask stays 0");
            check(TerrainStrandSubdivider.setEffectiveMask(0xFFFF_FFFF, null)
                    && TerrainStrandSubdivider.effectiveMask() == 0x057E,
                "setEffectiveMask sanitizes to 0x057E");
            check(!TerrainStrandSubdivider.setEffectiveMask(0x057E, null), "unchanged mask returns false");
            check(TerrainStrandSubdivider.setEffectiveMask(0, null)
                    && TerrainStrandSubdivider.effectiveMask() == 0,
                "reset mask to 0 returns true");
        }

        private static void testBoundedCacheAndSinkLifecycle() throws Exception {
            int[] mask = new int[16];
            java.util.Arrays.fill(mask, cols(1, 5) | cols(10, 14));
            var q0 = makeUvQuad(0, 1, 0.5f, 0, 0, 0.5f, 1, 0, 0.5f, 1, 1, 0.5f,
                0, 0, 0, 1, 1, 1, 1, 0, null, null);
            var first = TerrainStrandSubdivider.getOrBuildCachedForTest(q0, 0, mask);
            var second = TerrainStrandSubdivider.getOrBuildCachedForTest(q0, 0, mask);
            check(first == second && first[0].quad == second[0].quad, "cache hit returns identical SubQuad/BakedQuad refs");
            var diffMode = TerrainStrandSubdivider.getOrBuildCachedForTest(q0, 1, mask);
            check(diffMode != first && diffMode.length == 3 && first.length == 6, "mode bit separates single-stem vs multi-blade");

            // Exceed MAX_CACHE_ENTRIES (4096) concurrently across 4 threads.
            int threads = 4;
            int perThread = 1100; // 4400 > 4096
            Thread[] ts = new Thread[threads];
            java.util.concurrent.atomic.AtomicReference<Throwable> err = new java.util.concurrent.atomic.AtomicReference<>();
            for (int t = 0; t < threads; t++) {
                ts[t] = new Thread(() -> {
                    try {
                        for (int i = 0; i < perThread; i++) {
                            var q = makeUvQuad(0, 1, 0.5f, 0, 0, 0.5f, 1, 0, 0.5f, 1, 1, 0.5f,
                                0, 0, 0, 1, 1, 1, 1, 0, null, null);
                            TerrainStrandSubdivider.getOrBuildCachedForTest(q, 0, mask);
                            if (TerrainStrandSubdivider.cacheSize() > TerrainStrandSubdivider.MAX_CACHE_ENTRIES) {
                                throw new AssertionError("cache exceeded cap: " + TerrainStrandSubdivider.cacheSize());
                            }
                        }
                    } catch (Throwable ex) {
                        err.compareAndSet(null, ex);
                    }
                });
                ts[t].start();
            }
            for (Thread th : ts) th.join();
            check(err.get() == null, "concurrent cache fill error-free: " + err.get());
            check(TerrainStrandSubdivider.cacheSize() == TerrainStrandSubdivider.MAX_CACHE_ENTRIES,
                "cache capped strictly at " + TerrainStrandSubdivider.MAX_CACHE_ENTRIES
                    + ", got " + TerrainStrandSubdivider.cacheSize());

            // Direct clearCache() clears the cache (Mc264BlockAppearance reload hooks run in BootstrapRunner
            // because Mc264BlockAppearance.<clinit> loads Direction -> commons-lang3).
            TerrainStrandSubdivider.clearCache();
            check(TerrainStrandSubdivider.cacheSize() == 0, "clearCache clears sub-quad cache");

            // RenderpearlWorldBridge immediate RES_TERRAIN_SUBDIV dispatch + disable clears cache.
            RenderpearlWorldBridge bridge = new RenderpearlWorldBridge();
            try {
                TerrainStrandSubdivider.installSink(bridge, () -> null);
                byte[] pkt = new byte[com.marrow.hostcore.LodBridgeCodec.MRHI_RES_TERRAIN_SUBDIV_BYTES];
                check(com.marrow.hostcore.LodBridgeCodec.encodeTerrainSubdiv(pkt, 0, 0x057E) == 16, "encode pkt");
                bridge.enqueueResourceCommand(pkt);
                check(TerrainStrandSubdivider.effectiveMask() == 0x057E, "worldBridge sink applies 0x057E");
                TerrainStrandSubdivider.getOrBuildCachedForTest(q0, 0, mask);
                // Malformed packet (invalid bit) is ignored without clearing active mask.
                byte[] bad = pkt.clone();
                bad[4] = 1;
                bridge.enqueueResourceCommand(bad);
                check(TerrainStrandSubdivider.effectiveMask() == 0x057E, "malformed packet ignored");
                // Zero packet disables and clears cache.
                check(com.marrow.hostcore.LodBridgeCodec.encodeTerrainSubdiv(pkt, 0, 0) == 16, "encode 0 pkt");
                bridge.enqueueResourceCommand(pkt);
                check(TerrainStrandSubdivider.effectiveMask() == 0 && TerrainStrandSubdivider.cacheSize() == 0,
                    "zero packet disables and clears cache");
                TerrainStrandSubdivider.detachSink(bridge);
            } finally {
                bridge.close();
            }
        }

        private static int cols(int lo, int hi) {
            return ((1 << (hi - lo)) - 1) << lo;
        }

        private static boolean spanEq(int packed, int lo, int hi) {
            return (packed & 0xFF) == lo && ((packed >>> 8) & 0xFF) == hi;
        }

        private static float quadNormalZ(net.minecraft.client.resources.model.geometry.BakedQuad q) {
            var p0 = q.position0();
            var p1 = q.position1();
            var p2 = q.position2();
            var p3 = q.position3();
            float d1x = p2.x() - p0.x(), d1y = p2.y() - p0.y();
            float d2x = p3.x() - p1.x(), d2y = p3.y() - p1.y();
            return d1x * d2y - d1y * d2x;
        }

        private static net.minecraft.client.resources.model.geometry.BakedQuad makeUvQuad(
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            float u0, float v0, float u1, float v1, float u2, float v2, float u3, float v3,
            net.minecraft.core.Direction dir,
            net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo info
        ) {
            return new net.minecraft.client.resources.model.geometry.BakedQuad(
                new org.joml.Vector3f(x0, y0, z0),
                new org.joml.Vector3f(x1, y1, z1),
                new org.joml.Vector3f(x2, y2, z2),
                new org.joml.Vector3f(x3, y3, z3),
                net.minecraft.client.model.geom.builders.UVPair.pack(u0, v0),
                net.minecraft.client.model.geom.builders.UVPair.pack(u1, v1),
                net.minecraft.client.model.geom.builders.UVPair.pack(u2, v2),
                net.minecraft.client.model.geom.builders.UVPair.pack(u3, v3),
                dir, info);
        }
    }

    /** Compile-only-safe checks for {@link TerrainMaterialClassifier} (no Netty/SLF4J/Bootstrap). */
    private static final class TerrainMaterialPureChecks {
        private TerrainMaterialPureChecks() {}

        static void runAll() throws Exception {
            check(TerrainMaterialClassifier.FORMAT_VERSION == 1, "FORMAT_VERSION == 1");
            check(TerrainMaterialClassifier.FACE_META_OFFSET == 24L, "FACE_META_OFFSET == 24");
            check(TerrainMaterialClassifier.FACE_AUX_OFFSET == 28L, "FACE_AUX_OFFSET == 28");
            check(TerrainMaterialClassifier.FACE_RECORD_BYTES == 32, "FACE_RECORD_BYTES == 32");
            check(TerrainMaterialClassifier.TAG_RIGID == 0x8000_0000, "TAG_RIGID == 0x8000_0000");
            check(!TerrainMaterialClassifier.hasTag(0), "0 has no FLAG_HAS_TAG");
            check(!TerrainMaterialClassifier.hasTag(0x7FFF_FFFF), "0x7FFFFFFF has no FLAG_HAS_TAG");
            check(TerrainMaterialClassifier.hasTag(TerrainMaterialClassifier.TAG_RIGID), "TAG_RIGID has FLAG_HAS_TAG");

            // Every field mask must be non-zero, pairwise disjoint, and cover all 32 bits.
            int[] masks = {
                TerrainMaterialClassifier.MAT_MASK,
                TerrainMaterialClassifier.FLAG_WALKTHROUGH,
                TerrainMaterialClassifier.FLAG_TOP_ANCHORED,
                TerrainMaterialClassifier.FLAG_WALL_ATTACHED,
                TerrainMaterialClassifier.COL_IDX_MASK,
                TerrainMaterialClassifier.COL_HEIGHT_MASK,
                TerrainMaterialClassifier.BASE_Y16_MASK,
                TerrainMaterialClassifier.GROWTH_MASK,
                TerrainMaterialClassifier.FLAG_WALL_NORTH,
                TerrainMaterialClassifier.FLAG_WALL_SOUTH,
                TerrainMaterialClassifier.FLAG_WALL_WEST,
                TerrainMaterialClassifier.FLAG_WALL_EAST,
                TerrainMaterialClassifier.FLAG_WALL_UP,
                TerrainMaterialClassifier.FLAG_WATERLOGGED,
                TerrainMaterialClassifier.FLAG_HAS_TAG
            };
            int union = 0;
            int bitSum = 0;
            for (int m : masks) {
                check(m != 0, "field mask non-zero");
                check((union & m) == 0, "field mask overlap for 0x" + Integer.toHexString(m));
                union |= m;
                bitSum += Integer.bitCount(m);
            }
            check(union == 0xFFFF_FFFF && bitSum == 32,
                "field masks partition all 32 bits (union=0x" + Integer.toHexString(union) + ", bits=" + bitSum + ")");

            // Round-trip every material class (0..31) and every flag bit independently.
            for (int mat = 0; mat <= 31; mat++) {
                int w = TerrainMaterialClassifier.pack(mat, 0, 0, 0, 0, 0);
                check(TerrainMaterialClassifier.hasTag(w)
                        && TerrainMaterialClassifier.unpackMaterial(w) == mat
                        && TerrainMaterialClassifier.unpackFlags(w) == 0,
                    "material round-trip " + mat);
            }
            int[] flagBits = {
                TerrainMaterialClassifier.FLAG_WALKTHROUGH,
                TerrainMaterialClassifier.FLAG_TOP_ANCHORED,
                TerrainMaterialClassifier.FLAG_WALL_ATTACHED,
                TerrainMaterialClassifier.FLAG_WALL_NORTH,
                TerrainMaterialClassifier.FLAG_WALL_SOUTH,
                TerrainMaterialClassifier.FLAG_WALL_WEST,
                TerrainMaterialClassifier.FLAG_WALL_EAST,
                TerrainMaterialClassifier.FLAG_WALL_UP,
                TerrainMaterialClassifier.FLAG_WATERLOGGED
            };
            for (int fb : flagBits) {
                int w = TerrainMaterialClassifier.pack(TerrainMaterialClassifier.MAT_HANGING, fb, 3, 9, 16, 12);
                check(TerrainMaterialClassifier.unpackFlags(w) == fb
                        && TerrainMaterialClassifier.unpackMaterial(w) == TerrainMaterialClassifier.MAT_HANGING
                        && TerrainMaterialClassifier.unpackColIdx(w) == 3
                        && TerrainMaterialClassifier.unpackColHeight(w) == 9
                        && TerrainMaterialClassifier.unpackBaseY16(w) == 16
                        && TerrainMaterialClassifier.unpackGrowthScale(w) == 12,
                    "flag isolation 0x" + Integer.toHexString(fb));
            }

            // Full-range and clamping checks (including stray bits in flags).
            int maxPacked = TerrainMaterialClassifier.pack(
                TerrainMaterialClassifier.MAT_UNDERWATER,
                TerrainMaterialClassifier.ALL_FLAGS_MASK,
                15, 15, 16, 15);
            check(TerrainMaterialClassifier.unpackMaterial(maxPacked) == TerrainMaterialClassifier.MAT_UNDERWATER
                    && TerrainMaterialClassifier.unpackFlags(maxPacked) == TerrainMaterialClassifier.ALL_FLAGS_MASK
                    && TerrainMaterialClassifier.unpackColIdx(maxPacked) == 15
                    && TerrainMaterialClassifier.unpackColHeight(maxPacked) == 15
                    && TerrainMaterialClassifier.unpackBaseY16(maxPacked) == 16
                    && TerrainMaterialClassifier.unpackGrowthScale(maxPacked) == 15,
                "max-value pack/unpack");

            int clampedHi = TerrainMaterialClassifier.pack(
                TerrainMaterialClassifier.MAT_CROP, 0xFFFF_FFFF, 99, 99, 99, 99);
            check(TerrainMaterialClassifier.unpackMaterial(clampedHi) == TerrainMaterialClassifier.MAT_CROP
                    && TerrainMaterialClassifier.unpackFlags(clampedHi) == TerrainMaterialClassifier.ALL_FLAGS_MASK
                    && TerrainMaterialClassifier.unpackColIdx(clampedHi) == 15
                    && TerrainMaterialClassifier.unpackColHeight(clampedHi) == 15
                    && TerrainMaterialClassifier.unpackBaseY16(clampedHi) == 16
                    && TerrainMaterialClassifier.unpackGrowthScale(clampedHi) == 15,
                "high clamping and stray flag masking");

            int clampedLo = TerrainMaterialClassifier.pack(
                TerrainMaterialClassifier.MAT_FLOWER, 0, -5, -1, -3, -2);
            check(TerrainMaterialClassifier.unpackColIdx(clampedLo) == 0
                    && TerrainMaterialClassifier.unpackColHeight(clampedLo) == 0
                    && TerrainMaterialClassifier.unpackBaseY16(clampedLo) == 0
                    && TerrainMaterialClassifier.unpackGrowthScale(clampedLo) == 0,
                "low clamping");

            // normalizeGrowth endpoints, bounds, and monotonicity.
            check(TerrainMaterialClassifier.normalizeGrowth(0, 0) == 15, "normalizeGrowth maxAge=0 -> 15");
            for (int maxAge : new int[] { 1, 2, 3, 4, 5, 7, 15, 25 }) {
                check(TerrainMaterialClassifier.normalizeGrowth(-1, maxAge) == 1, "growth clamp lo " + maxAge);
                check(TerrainMaterialClassifier.normalizeGrowth(0, maxAge) == 1, "growth 0 -> 1 for " + maxAge);
                check(TerrainMaterialClassifier.normalizeGrowth(maxAge, maxAge) == 15, "growth max -> 15 for " + maxAge);
                check(TerrainMaterialClassifier.normalizeGrowth(maxAge + 5, maxAge) == 15, "growth clamp hi " + maxAge);
                int prev = 0;
                for (int a = 0; a <= maxAge; a++) {
                    int g = TerrainMaterialClassifier.normalizeGrowth(a, maxAge);
                    check(g >= 1 && g <= 15 && g >= prev, "growth monotonic " + a + "/" + maxAge + "=" + g);
                    prev = g;
                }
            }
            check(TerrainMaterialClassifier.normalizeGrowth(3, 7) == 7, "wheat age 3/7 -> 7");
            check(TerrainMaterialClassifier.normalizeGrowth(1, 2) == 8, "cocoa age 1/2 -> 8");

            // Flower pot sprite-name and geometry filtering.
            check(TerrainMaterialClassifier.isPotOrDirtSprite("minecraft", "block/flower_pot"), "pot sprite");
            check(TerrainMaterialClassifier.isPotOrDirtSprite("minecraft", "block/dirt"), "dirt sprite");
            check(!TerrainMaterialClassifier.isPotOrDirtSprite("minecraft", "block/poppy"), "poppy sprite");
            check(!TerrainMaterialClassifier.isPotOrDirtSprite("mymod", "block/flower_pot"), "modded namespace");

            var potWall = makeYQuad(0.0f, 6.0f / 16.0f);
            var potRim = makeYQuad(6.0f / 16.0f, 6.0f / 16.0f);
            var potDirt = makeYQuad(4.0f / 16.0f, 4.0f / 16.0f);
            var plantCross = makeYQuad(4.0f / 16.0f, 1.0f);
            var bambooStalk = makeYQuad(0.0f, 1.0f);
            var propaguleStem = makeYQuad(0.0f, 9.0f / 16.0f);
            var azaleaTop = makeYQuad(15.9f / 16.0f, 1.0f);
            check(!TerrainMaterialClassifier.isPottedPlantQuad(null), "null quad not potted plant");
            check(!TerrainMaterialClassifier.isPottedPlantQuad(potWall), "pot wall rejected");
            check(!TerrainMaterialClassifier.isPottedPlantQuad(potRim), "pot rim rejected");
            check(!TerrainMaterialClassifier.isPottedPlantQuad(potDirt), "pot dirt rejected");
            check(TerrainMaterialClassifier.isPottedPlantQuad(plantCross), "plant cross accepted");
            check(TerrainMaterialClassifier.isPottedPlantQuad(bambooStalk), "potted bamboo stalk accepted");
            check(TerrainMaterialClassifier.isPottedPlantQuad(propaguleStem), "potted propagule stem accepted");
            check(TerrainMaterialClassifier.isPottedPlantQuad(azaleaTop), "potted azalea top accepted");

            // Thread-local scope, resolveQuadTag, and cross-thread isolation.
            TerrainMaterialClassifier.clear();
            check(TerrainMaterialClassifier.currentTag() == TerrainMaterialClassifier.TAG_RIGID, "default TAG_RIGID");
            int pottedTag = TerrainMaterialClassifier.pack(
                TerrainMaterialClassifier.MAT_POTTED_PLANT, 0, 0, 1, TerrainMaterialClassifier.POT_RIM_Y16, 15);
            TerrainMaterialClassifier.endBlock(pottedTag);
            try {
                check(TerrainMaterialClassifier.resolveQuadTag(potWall) == TerrainMaterialClassifier.TAG_RIGID,
                    "resolveQuadTag downgrades pot wall to TAG_RIGID");
                check(TerrainMaterialClassifier.resolveQuadTag(potDirt) == TerrainMaterialClassifier.TAG_RIGID,
                    "resolveQuadTag downgrades pot dirt to TAG_RIGID");
                check(TerrainMaterialClassifier.resolveQuadTag(plantCross) == pottedTag,
                    "resolveQuadTag preserves potted plant tag");

                int prev = TerrainMaterialClassifier.beginRigid();
                check(prev == pottedTag
                        && TerrainMaterialClassifier.resolveQuadTag(plantCross) == TerrainMaterialClassifier.TAG_RIGID,
                    "beginRigid forces TAG_RIGID");
                TerrainMaterialClassifier.endBlock(prev);
                check(TerrainMaterialClassifier.currentTag() == pottedTag, "endBlock restores pottedTag");

                AtomicBoolean otherClean = new AtomicBoolean(false);
                Thread other = new Thread(() ->
                    otherClean.set(TerrainMaterialClassifier.currentTag() == TerrainMaterialClassifier.TAG_RIGID));
                other.start();
                other.join();
                check(otherClean.get(), "thread-local tag isolated across threads");
            } finally {
                TerrainMaterialClassifier.clear();
            }
            check(TerrainMaterialClassifier.currentTag() == TerrainMaterialClassifier.TAG_RIGID, "clear resets TAG_RIGID");
        }

        private static net.minecraft.client.resources.model.geometry.BakedQuad makeYQuad(float y0, float y1) {
            return new net.minecraft.client.resources.model.geometry.BakedQuad(
                new org.joml.Vector3f(0.25f, y0, 0.25f),
                new org.joml.Vector3f(0.75f, y0, 0.25f),
                new org.joml.Vector3f(0.75f, y1, 0.75f),
                new org.joml.Vector3f(0.25f, y1, 0.75f),
                0L, 0L, 0L, 0L, null, null);
        }
    }

    /** Full bootstrapped Minecraft {@code 26.4.1} checks for {@link TerrainMaterialClassifier} and {@link RenderpearlTerrainAccel}. */
    private static final class TerrainMaterialBootstrapChecks {
        private TerrainMaterialBootstrapChecks() {}

        private static final class MapBlockGetter implements net.minecraft.client.renderer.block.BlockAndTintGetter {
            private final java.util.Map<Long, net.minecraft.world.level.block.state.BlockState> blocks =
                new java.util.HashMap<>();
            private final int minY;
            private final int height;

            MapBlockGetter(int minY, int height) {
                this.minY = minY;
                this.height = height;
            }

            void put(int x, int y, int z, net.minecraft.world.level.block.state.BlockState state) {
                blocks.put(net.minecraft.core.BlockPos.asLong(x, y, z), state);
            }

            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(net.minecraft.core.BlockPos pos) {
                return null;
            }

            @Override
            public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return blocks.getOrDefault(pos.asLong(),
                    net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
            }

            @Override
            public net.minecraft.world.level.material.FluidState getFluidState(net.minecraft.core.BlockPos pos) {
                return getBlockState(pos).getFluidState();
            }

            @Override
            public int getHeight() {
                return height;
            }

            @Override
            public int getMinY() {
                return minY;
            }

            @Override
            public net.minecraft.world.level.lighting.LevelLightEngine getLightEngine() {
                return null;
            }

            @Override
            public net.minecraft.world.level.CardinalLighting cardinalLighting() {
                return null;
            }

            @Override
            public int getBlockTint(net.minecraft.core.BlockPos pos, net.minecraft.world.level.ColorResolver resolver) {
                return -1;
            }
        }

        private static final class MetaSectionBufferBuilder
            extends com.mojang.blaze3d.vertex.SectionBufferBuilder
            implements com.marrow.hostcore.Mc264TerrainHooks.MetaHolder {
            private Object meta;

            MetaSectionBufferBuilder(
                com.mojang.blaze3d.vertex.ByteBufferBuilder buf,
                com.mojang.renderpearl.api.pipeline.PrimitiveTopology topo,
                net.minecraft.client.renderer.chunk.ChunkSectionLayer layer
            ) {
                super(buf, topo, layer);
            }

            @Override
            public Object marrow$getMeta() {
                return meta;
            }

            @Override
            public void marrow$setMeta(Object meta) {
                this.meta = meta;
            }
        }

        static void runAll(
            List<Registry.PendingTags<?>> vanillaTags,
            RegistryAccess.Frozen staticAccess
        ) throws Exception {
            for (var layer : net.minecraft.client.renderer.chunk.ChunkSectionLayer.values()) {
                check(layer.vertexBufferFaceSize() == TerrainMaterialClassifier.FACE_RECORD_BYTES,
                    layer + " vertexBufferFaceSize == 32 (got " + layer.vertexBufferFaceSize() + ")");
            }

            // 1. Verify classifications BEFORE BlockTags are bound (class-driven, never throws).
            verifyVanillaClassifications("unbound");

            // 2. Bind real 26.4.1 vanilla tags and re-verify (proves precedence over BlockTags.FLOWERS).
            for (Registry.PendingTags<?> pt : vanillaTags) {
                pt.apply();
            }
            var B = net.minecraft.world.level.block.Blocks.CHERRY_LEAVES.defaultBlockState();
            check(B.is(net.minecraft.tags.BlockTags.LEAVES) && B.is(net.minecraft.tags.BlockTags.FLOWERS),
                "vanilla 26.4.1 cherry_leaves is in both LEAVES and FLOWERS tags");
            verifyVanillaClassifications("tagged");

            // 3. Verify BlockTags fallback branches for modded/non-subclass blocks, then restore vanilla tags.
            verifyCustomBlockTagFallbacks(vanillaTags, staticAccess);

            // 4. Verify live MemoryUtil stamping, patched SectionBufferBuilder, and RenderpearlTerrainAccel preservation.
            verifyDirectBufferAndAccelPreservation();
        }

        private static void verifyVanillaClassifications(String phase) {
            var Blocks = net.minecraft.world.level.block.Blocks.class;
            check(Blocks != null, phase + ": Blocks loaded");
            var Props = net.minecraft.world.level.block.state.properties.BlockStateProperties.class;
            check(Props != null, phase + ": BlockStateProperties loaded");

            // Rigid blocks and null/air.
            check(TerrainMaterialClassifier.classify(null, null, null) == TerrainMaterialClassifier.TAG_RIGID,
                phase + ": null -> TAG_RIGID");
            for (net.minecraft.world.level.block.Block b : List.of(
                net.minecraft.world.level.block.Blocks.AIR,
                net.minecraft.world.level.block.Blocks.STONE,
                net.minecraft.world.level.block.Blocks.DIRT,
                net.minecraft.world.level.block.Blocks.OAK_LOG,
                net.minecraft.world.level.block.Blocks.TORCH,
                net.minecraft.world.level.block.Blocks.WALL_TORCH,
                net.minecraft.world.level.block.Blocks.LANTERN,
                net.minecraft.world.level.block.Blocks.IRON_CHAIN,
                net.minecraft.world.level.block.Blocks.GLASS,
                net.minecraft.world.level.block.Blocks.IRON_BARS,
                net.minecraft.world.level.block.Blocks.RAIL,
                net.minecraft.world.level.block.Blocks.OAK_DOOR,
                net.minecraft.world.level.block.Blocks.OAK_FENCE,
                net.minecraft.world.level.block.Blocks.OAK_SIGN,
                net.minecraft.world.level.block.Blocks.CACTUS,
                net.minecraft.world.level.block.Blocks.CHORUS_FLOWER,
                net.minecraft.world.level.block.Blocks.CHORUS_PLANT,
                net.minecraft.world.level.block.Blocks.COBWEB,
                net.minecraft.world.level.block.Blocks.TUBE_CORAL_BLOCK,
                net.minecraft.world.level.block.Blocks.DEAD_TUBE_CORAL_FAN,
                net.minecraft.world.level.block.Blocks.DEAD_TUBE_CORAL_WALL_FAN,
                net.minecraft.world.level.block.Blocks.FLOWER_POT,
                net.minecraft.world.level.block.Blocks.POTTED_CACTUS
            )) {
                int w = TerrainMaterialClassifier.classify(b.defaultBlockState(), null, null);
                check(w == TerrainMaterialClassifier.TAG_RIGID,
                    phase + ": " + b + " -> TAG_RIGID, got 0x" + Integer.toHexString(w));
            }

            // Tinted and untinted leaves + DISTANCE 1..7 + WATERLOGGED.
            for (net.minecraft.world.level.block.Block leaf : List.of(
                net.minecraft.world.level.block.Blocks.OAK_LEAVES,
                net.minecraft.world.level.block.Blocks.CHERRY_LEAVES,
                net.minecraft.world.level.block.Blocks.AZALEA_LEAVES,
                net.minecraft.world.level.block.Blocks.FLOWERING_AZALEA_LEAVES,
                net.minecraft.world.level.block.Blocks.PALE_OAK_LEAVES,
                net.minecraft.world.level.block.Blocks.MANGROVE_LEAVES,
                net.minecraft.world.level.block.Blocks.RED_POPLAR_LEAVES,
                net.minecraft.world.level.block.Blocks.ORANGE_POPLAR_LEAVES,
                net.minecraft.world.level.block.Blocks.YELLOW_POPLAR_LEAVES
            )) {
                int w = TerrainMaterialClassifier.classify(leaf.defaultBlockState(), null, null);
                check(TerrainMaterialClassifier.unpackMaterial(w) == TerrainMaterialClassifier.MAT_LEAVES
                        && (w & TerrainMaterialClassifier.FLAG_WALKTHROUGH) == 0
                        && TerrainMaterialClassifier.unpackColHeight(w) == 7
                        && TerrainMaterialClassifier.unpackGrowthScale(w) == 15,
                    phase + ": leaf " + leaf + " -> MAT_LEAVES, got 0x" + Integer.toHexString(w));
            }
            for (int d = 1; d <= 7; d++) {
                var st = net.minecraft.world.level.block.Blocks.CHERRY_LEAVES.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.LeavesBlock.DISTANCE, d)
                    .setValue(net.minecraft.world.level.block.LeavesBlock.WATERLOGGED, d == 4);
                int w = TerrainMaterialClassifier.classify(st, null, null);
                check(TerrainMaterialClassifier.unpackColIdx(w) == d
                        && TerrainMaterialClassifier.unpackColHeight(w) == 7
                        && (((w & TerrainMaterialClassifier.FLAG_WATERLOGGED) != 0) == (d == 4)),
                    phase + ": cherry_leaves distance=" + d);
            }

            // Flower pots (non-empty, non-cactus).
            for (net.minecraft.world.level.block.Block pot : List.of(
                net.minecraft.world.level.block.Blocks.POTTED_POPPY,
                net.minecraft.world.level.block.Blocks.POTTED_FERN,
                net.minecraft.world.level.block.Blocks.POTTED_BAMBOO,
                net.minecraft.world.level.block.Blocks.POTTED_AZALEA,
                net.minecraft.world.level.block.Blocks.POTTED_MANGROVE_PROPAGULE,
                net.minecraft.world.level.block.Blocks.POTTED_OPEN_EYEBLOSSOM
            )) {
                int w = TerrainMaterialClassifier.classify(pot.defaultBlockState(), null, null);
                check(TerrainMaterialClassifier.unpackMaterial(w) == TerrainMaterialClassifier.MAT_POTTED_PLANT
                        && TerrainMaterialClassifier.unpackBaseY16(w) == 6
                        && (w & TerrainMaterialClassifier.FLAG_WALKTHROUGH) == 0,
                    phase + ": " + pot + " -> MAT_POTTED_PLANT baseY16=6");
            }

            // Grass / foliage.
            for (net.minecraft.world.level.block.Block g : List.of(
                net.minecraft.world.level.block.Blocks.SHORT_GRASS,
                net.minecraft.world.level.block.Blocks.FERN,
                net.minecraft.world.level.block.Blocks.DEAD_BUSH,
                net.minecraft.world.level.block.Blocks.BUSH,
                net.minecraft.world.level.block.Blocks.FIREFLY_BUSH,
                net.minecraft.world.level.block.Blocks.SHORT_DRY_GRASS,
                net.minecraft.world.level.block.Blocks.TALL_DRY_GRASS,
                net.minecraft.world.level.block.Blocks.CRIMSON_ROOTS,
                net.minecraft.world.level.block.Blocks.NETHER_SPROUTS,
                net.minecraft.world.level.block.Blocks.RED_MUSHROOM,
                net.minecraft.world.level.block.Blocks.CRIMSON_FUNGUS
            )) {
                int w = TerrainMaterialClassifier.classify(g.defaultBlockState(), null, null);
                check(TerrainMaterialClassifier.unpackMaterial(w) == TerrainMaterialClassifier.MAT_GRASS_FOLIAGE
                        && (w & TerrainMaterialClassifier.FLAG_WALKTHROUGH) != 0
                        && TerrainMaterialClassifier.unpackColIdx(w) == 0
                        && TerrainMaterialClassifier.unpackColHeight(w) == 1,
                    phase + ": " + g + " -> MAT_GRASS_FOLIAGE");
            }

            // Flowers.
            for (net.minecraft.world.level.block.Block f : List.of(
                net.minecraft.world.level.block.Blocks.DANDELION,
                net.minecraft.world.level.block.Blocks.GOLDEN_DANDELION,
                net.minecraft.world.level.block.Blocks.POPPY,
                net.minecraft.world.level.block.Blocks.OPEN_EYEBLOSSOM,
                net.minecraft.world.level.block.Blocks.CLOSED_EYEBLOSSOM,
                net.minecraft.world.level.block.Blocks.CACTUS_FLOWER
            )) {
                int w = TerrainMaterialClassifier.classify(f.defaultBlockState(), null, null);
                check(TerrainMaterialClassifier.unpackMaterial(w) == TerrainMaterialClassifier.MAT_FLOWER
                        && (w & TerrainMaterialClassifier.FLAG_WALKTHROUGH) != 0,
                    phase + ": " + f + " -> MAT_FLOWER");
            }

            // Saplings (walkthrough vs solid azalea).
            for (net.minecraft.world.level.block.Block s : List.of(
                net.minecraft.world.level.block.Blocks.OAK_SAPLING,
                net.minecraft.world.level.block.Blocks.CHERRY_SAPLING,
                net.minecraft.world.level.block.Blocks.POPLAR_SAPLING,
                net.minecraft.world.level.block.Blocks.BAMBOO_SAPLING,
                net.minecraft.world.level.block.Blocks.MANGROVE_PROPAGULE
            )) {
                int w = TerrainMaterialClassifier.classify(s.defaultBlockState(), null, null);
                check(TerrainMaterialClassifier.unpackMaterial(w) == TerrainMaterialClassifier.MAT_SAPLING
                        && (w & TerrainMaterialClassifier.FLAG_WALKTHROUGH) != 0,
                    phase + ": " + s + " -> MAT_SAPLING walkthrough");
            }
            for (net.minecraft.world.level.block.Block az : List.of(
                net.minecraft.world.level.block.Blocks.AZALEA,
                net.minecraft.world.level.block.Blocks.FLOWERING_AZALEA
            )) {
                int w = TerrainMaterialClassifier.classify(az.defaultBlockState(), null, null);
                check(TerrainMaterialClassifier.unpackMaterial(w) == TerrainMaterialClassifier.MAT_SAPLING
                        && (w & TerrainMaterialClassifier.FLAG_WALKTHROUGH) == 0,
                    phase + ": " + az + " -> MAT_SAPLING solid");
            }

            // Ground cover + wall masks.
            for (net.minecraft.world.level.block.Block gc : List.of(
                net.minecraft.world.level.block.Blocks.PINK_PETALS,
                net.minecraft.world.level.block.Blocks.WILDFLOWERS,
                net.minecraft.world.level.block.Blocks.LEAF_LITTER,
                net.minecraft.world.level.block.Blocks.LILY_PAD,
                net.minecraft.world.level.block.Blocks.MOSS_CARPET,
                net.minecraft.world.level.block.Blocks.SCULK_VEIN
            )) {
                int w = TerrainMaterialClassifier.classify(gc.defaultBlockState(), null, null);
                check(TerrainMaterialClassifier.unpackMaterial(w) == TerrainMaterialClassifier.MAT_GROUND_COVER,
                    phase + ": " + gc + " -> MAT_GROUND_COVER");
            }
            var paleCarpet = net.minecraft.world.level.block.Blocks.PALE_MOSS_CARPET.defaultBlockState()
                .setValue(net.minecraft.world.level.block.MossyCarpetBlock.NORTH,
                    net.minecraft.world.level.block.state.properties.WallSide.LOW)
                .setValue(net.minecraft.world.level.block.MossyCarpetBlock.EAST,
                    net.minecraft.world.level.block.state.properties.WallSide.TALL);
            int pcw = TerrainMaterialClassifier.classify(paleCarpet, null, null);
            check(TerrainMaterialClassifier.unpackMaterial(pcw) == TerrainMaterialClassifier.MAT_GROUND_COVER
                    && (pcw & (TerrainMaterialClassifier.FLAG_WALL_ATTACHED | TerrainMaterialClassifier.WALL_FACE_MASK))
                        == (TerrainMaterialClassifier.FLAG_WALL_ATTACHED
                            | TerrainMaterialClassifier.FLAG_WALL_NORTH
                            | TerrainMaterialClassifier.FLAG_WALL_EAST),
                phase + ": pale_moss_carpet wall mask N+E");

            var ceilLichen = net.minecraft.world.level.block.Blocks.GLOW_LICHEN.defaultBlockState()
                .setValue(net.minecraft.world.level.block.MultifaceBlock.getFaceProperty(net.minecraft.core.Direction.UP), true)
                .setValue(net.minecraft.world.level.block.MultifaceBlock.WATERLOGGED, true);
            int clw = TerrainMaterialClassifier.classify(ceilLichen, null, null);
            check(TerrainMaterialClassifier.unpackMaterial(clw) == TerrainMaterialClassifier.MAT_GROUND_COVER
                    && (clw & TerrainMaterialClassifier.FLAG_TOP_ANCHORED) != 0
                    && (clw & TerrainMaterialClassifier.FLAG_WALL_ATTACHED) != 0
                    && (clw & TerrainMaterialClassifier.FLAG_WALL_UP) != 0
                    && (clw & TerrainMaterialClassifier.FLAG_WATERLOGGED) != 0
                    && TerrainMaterialClassifier.unpackBaseY16(clw) == 16,
                phase + ": ceiling waterlogged glow_lichen");

            // Crops & growthScale.
            int wheat0 = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.WHEAT.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.CropBlock.AGE, 0), null, null);
            int wheat7 = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.WHEAT.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.CropBlock.AGE, 7), null, null);
            check(TerrainMaterialClassifier.unpackMaterial(wheat0) == TerrainMaterialClassifier.MAT_CROP
                    && TerrainMaterialClassifier.unpackGrowthScale(wheat0) == 1
                    && TerrainMaterialClassifier.unpackGrowthScale(wheat7) == 15,
                phase + ": wheat age 0->1, 7->15");

            int beet3 = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.BEETROOTS.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.BeetrootBlock.AGE, 3), null, null);
            check(TerrainMaterialClassifier.unpackMaterial(beet3) == TerrainMaterialClassifier.MAT_CROP
                    && TerrainMaterialClassifier.unpackGrowthScale(beet3) == 15,
                phase + ": beetroots age 3->15");

            int tf1 = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.TORCHFLOWER_CROP.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.TorchflowerCropBlock.AGE, 1), null, null);
            check(TerrainMaterialClassifier.unpackMaterial(tf1) == TerrainMaterialClassifier.MAT_CROP
                    && TerrainMaterialClassifier.unpackGrowthScale(tf1) == 8,
                phase + ": torchflower_crop age 1/2->8");

            int pitch0 = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.PITCHER_CROP.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.PitcherCropBlock.AGE, 0), null, null);
            int pitch4Lo = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.PITCHER_CROP.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.PitcherCropBlock.AGE, 4)
                    .setValue(net.minecraft.world.level.block.PitcherCropBlock.HALF,
                        net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER), null, null);
            int pitch4Hi = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.PITCHER_CROP.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.PitcherCropBlock.AGE, 4)
                    .setValue(net.minecraft.world.level.block.PitcherCropBlock.HALF,
                        net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER), null, null);
            check(TerrainMaterialClassifier.unpackMaterial(pitch0) == TerrainMaterialClassifier.MAT_CROP
                    && TerrainMaterialClassifier.unpackColHeight(pitch0) == 1
                    && TerrainMaterialClassifier.unpackGrowthScale(pitch0) == 1
                    && TerrainMaterialClassifier.unpackColIdx(pitch4Lo) == 0
                    && TerrainMaterialClassifier.unpackColHeight(pitch4Lo) == 2
                    && TerrainMaterialClassifier.unpackColIdx(pitch4Hi) == 1
                    && TerrainMaterialClassifier.unpackColHeight(pitch4Hi) == 2
                    && TerrainMaterialClassifier.unpackGrowthScale(pitch4Hi) == 15,
                phase + ": pitcher_crop 1-tall vs 2-tall");

            int cocoa = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.COCOA.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.CocoaBlock.FACING, net.minecraft.core.Direction.EAST)
                    .setValue(net.minecraft.world.level.block.CocoaBlock.AGE, 1), null, null);
            check(TerrainMaterialClassifier.unpackMaterial(cocoa) == TerrainMaterialClassifier.MAT_CROP
                    && (cocoa & (TerrainMaterialClassifier.FLAG_WALL_ATTACHED | TerrainMaterialClassifier.WALL_FACE_MASK))
                        == (TerrainMaterialClassifier.FLAG_WALL_ATTACHED | TerrainMaterialClassifier.FLAG_WALL_EAST)
                    && TerrainMaterialClassifier.unpackGrowthScale(cocoa) == 8,
                phase + ": cocoa FACING=EAST attaches to EAST log");

            for (net.minecraft.world.level.block.Block c : List.of(
                net.minecraft.world.level.block.Blocks.MELON_STEM,
                net.minecraft.world.level.block.Blocks.ATTACHED_MELON_STEM,
                net.minecraft.world.level.block.Blocks.NETHER_WART,
                net.minecraft.world.level.block.Blocks.SWEET_BERRY_BUSH
            )) {
                check(TerrainMaterialClassifier.unpackMaterial(
                        TerrainMaterialClassifier.classify(c.defaultBlockState(), null, null))
                        == TerrainMaterialClassifier.MAT_CROP,
                    phase + ": " + c + " -> MAT_CROP");
            }

            // Double plants (tall grass, sunflower, rose bush, waterlogged small dripleaf).
            for (net.minecraft.world.level.block.Block dp : List.of(
                net.minecraft.world.level.block.Blocks.TALL_GRASS,
                net.minecraft.world.level.block.Blocks.SUNFLOWER,
                net.minecraft.world.level.block.Blocks.ROSE_BUSH
            )) {
                int lo = TerrainMaterialClassifier.classify(dp.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF,
                        net.minecraft.world.level.block.state.properties.DoubleBlockHalf.LOWER), null, null);
                int hi = TerrainMaterialClassifier.classify(dp.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.DoublePlantBlock.HALF,
                        net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER), null, null);
                check(TerrainMaterialClassifier.unpackMaterial(lo) == TerrainMaterialClassifier.MAT_TALL_PLANT
                        && TerrainMaterialClassifier.unpackColIdx(lo) == 0
                        && TerrainMaterialClassifier.unpackColHeight(lo) == 2
                        && TerrainMaterialClassifier.unpackColIdx(hi) == 1
                        && TerrainMaterialClassifier.unpackColHeight(hi) == 2,
                    phase + ": double plant " + dp);
            }
            int sd = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.SMALL_DRIPLEAF.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true),
                null, null);
            check(TerrainMaterialClassifier.unpackMaterial(sd) == TerrainMaterialClassifier.MAT_TALL_PLANT
                    && (sd & TerrainMaterialClassifier.FLAG_WATERLOGGED) != 0,
                phase + ": waterlogged small_dripleaf");

            // Multi-block vertical chains in a synthetic BlockAndTintGetter.
            MapBlockGetter world = new MapBlockGetter(0, 64);
            // 4-block sugar cane at x=0, y=10..13.
            for (int i = 0; i < 4; i++) {
                world.put(0, 10 + i, 0, net.minecraft.world.level.block.Blocks.SUGAR_CANE.defaultBlockState());
            }
            for (int i = 0; i < 4; i++) {
                var p = new net.minecraft.core.BlockPos(0, 10 + i, 0);
                int w = TerrainMaterialClassifier.classify(world.getBlockState(p), world, p);
                check(TerrainMaterialClassifier.unpackMaterial(w) == TerrainMaterialClassifier.MAT_TALL_PLANT
                        && TerrainMaterialClassifier.unpackColIdx(w) == i
                        && TerrainMaterialClassifier.unpackColHeight(w) == 4
                        && (w & TerrainMaterialClassifier.FLAG_WALKTHROUGH) != 0,
                    phase + ": sugar_cane[" + i + "]");
            }

            // 20-block bamboo at x=1, y=0..19 (clamped to height 15, colIdx < 15, solid).
            for (int i = 0; i < 20; i++) {
                world.put(1, i, 0, net.minecraft.world.level.block.Blocks.BAMBOO.defaultBlockState());
            }
            for (int i : new int[] { 0, 5, 14, 19 }) {
                var p = new net.minecraft.core.BlockPos(1, i, 0);
                int w = TerrainMaterialClassifier.classify(world.getBlockState(p), world, p);
                check(TerrainMaterialClassifier.unpackMaterial(w) == TerrainMaterialClassifier.MAT_TALL_PLANT
                        && TerrainMaterialClassifier.unpackColHeight(w) == 15
                        && TerrainMaterialClassifier.unpackColIdx(w) == Math.min(i, 14)
                        && (w & TerrainMaterialClassifier.FLAG_WALKTHROUGH) == 0,
                    phase + ": bamboo[" + i + "] clamped");
            }

            // 3-block twisting vines (plant, plant, head) at x=2, y=10..12.
            world.put(2, 10, 0, net.minecraft.world.level.block.Blocks.TWISTING_VINES_PLANT.defaultBlockState());
            world.put(2, 11, 0, net.minecraft.world.level.block.Blocks.TWISTING_VINES_PLANT.defaultBlockState());
            world.put(2, 12, 0, net.minecraft.world.level.block.Blocks.TWISTING_VINES.defaultBlockState());
            int tvTop = TerrainMaterialClassifier.classify(
                world.getBlockState(new net.minecraft.core.BlockPos(2, 12, 0)), world,
                new net.minecraft.core.BlockPos(2, 12, 0));
            check(TerrainMaterialClassifier.unpackMaterial(tvTop) == TerrainMaterialClassifier.MAT_TALL_PLANT
                    && TerrainMaterialClassifier.unpackColIdx(tvTop) == 2
                    && TerrainMaterialClassifier.unpackColHeight(tvTop) == 3,
                phase + ": twisting_vines top 2/3");

            // 3-block big dripleaf (stem, stem, head) at x=3, y=10..12.
            world.put(3, 10, 0, net.minecraft.world.level.block.Blocks.BIG_DRIPLEAF_STEM.defaultBlockState());
            world.put(3, 11, 0, net.minecraft.world.level.block.Blocks.BIG_DRIPLEAF_STEM.defaultBlockState());
            world.put(3, 12, 0, net.minecraft.world.level.block.Blocks.BIG_DRIPLEAF.defaultBlockState());
            int bdMid = TerrainMaterialClassifier.classify(
                world.getBlockState(new net.minecraft.core.BlockPos(3, 11, 0)), world,
                new net.minecraft.core.BlockPos(3, 11, 0));
            check(TerrainMaterialClassifier.unpackMaterial(bdMid) == TerrainMaterialClassifier.MAT_TALL_PLANT
                    && TerrainMaterialClassifier.unpackColIdx(bdMid) == 1
                    && TerrainMaterialClassifier.unpackColHeight(bdMid) == 3,
                phase + ": big_dripleaf mid 1/3");

            // 3-block hanging cave vines, weeping vines, pale hanging moss (colIdx 0 at top!).
            world.put(4, 20, 0, net.minecraft.world.level.block.Blocks.CAVE_VINES_PLANT.defaultBlockState());
            world.put(4, 19, 0, net.minecraft.world.level.block.Blocks.CAVE_VINES_PLANT.defaultBlockState());
            world.put(4, 18, 0, net.minecraft.world.level.block.Blocks.CAVE_VINES.defaultBlockState());
            for (int i = 0; i < 3; i++) {
                var p = new net.minecraft.core.BlockPos(4, 20 - i, 0);
                int w = TerrainMaterialClassifier.classify(world.getBlockState(p), world, p);
                check(TerrainMaterialClassifier.unpackMaterial(w) == TerrainMaterialClassifier.MAT_HANGING
                        && (w & TerrainMaterialClassifier.FLAG_TOP_ANCHORED) != 0
                        && TerrainMaterialClassifier.unpackBaseY16(w) == 16
                        && TerrainMaterialClassifier.unpackColIdx(w) == i
                        && TerrainMaterialClassifier.unpackColHeight(w) == 3,
                    phase + ": cave_vines[" + i + "]");
            }
            world.put(5, 20, 0, net.minecraft.world.level.block.Blocks.WEEPING_VINES_PLANT.defaultBlockState());
            world.put(5, 19, 0, net.minecraft.world.level.block.Blocks.WEEPING_VINES.defaultBlockState());
            int wvTip = TerrainMaterialClassifier.classify(
                world.getBlockState(new net.minecraft.core.BlockPos(5, 19, 0)), world,
                new net.minecraft.core.BlockPos(5, 19, 0));
            check(TerrainMaterialClassifier.unpackMaterial(wvTip) == TerrainMaterialClassifier.MAT_HANGING
                    && TerrainMaterialClassifier.unpackColIdx(wvTip) == 1
                    && TerrainMaterialClassifier.unpackColHeight(wvTip) == 2,
                phase + ": weeping_vines tip 1/2");

            world.put(6, 20, 0, net.minecraft.world.level.block.Blocks.PALE_HANGING_MOSS.defaultBlockState());
            world.put(6, 19, 0, net.minecraft.world.level.block.Blocks.PALE_HANGING_MOSS.defaultBlockState());
            world.put(6, 18, 0, net.minecraft.world.level.block.Blocks.PALE_HANGING_MOSS.defaultBlockState());
            int hmTip = TerrainMaterialClassifier.classify(
                world.getBlockState(new net.minecraft.core.BlockPos(6, 18, 0)), world,
                new net.minecraft.core.BlockPos(6, 18, 0));
            check(TerrainMaterialClassifier.unpackMaterial(hmTip) == TerrainMaterialClassifier.MAT_HANGING
                    && TerrainMaterialClassifier.unpackColIdx(hmTip) == 2
                    && TerrainMaterialClassifier.unpackColHeight(hmTip) == 3,
                phase + ": pale_hanging_moss tip 2/3");

            // Hanging mangrove propagule, hanging roots, spore blossom.
            int hmp = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.MangrovePropaguleBlock.createNewHangingPropagule(2), null, null);
            check(TerrainMaterialClassifier.unpackMaterial(hmp) == TerrainMaterialClassifier.MAT_HANGING
                    && (hmp & TerrainMaterialClassifier.FLAG_TOP_ANCHORED) != 0
                    && TerrainMaterialClassifier.unpackBaseY16(hmp) == 16
                    && TerrainMaterialClassifier.unpackGrowthScale(hmp) == 8,
                phase + ": hanging mangrove_propagule age 2/4->8");
            int hr = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.HANGING_ROOTS.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.WATERLOGGED, true),
                null, null);
            int sb = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.SPORE_BLOSSOM.defaultBlockState(), null, null);
            check(TerrainMaterialClassifier.unpackMaterial(hr) == TerrainMaterialClassifier.MAT_HANGING
                    && (hr & TerrainMaterialClassifier.FLAG_WATERLOGGED) != 0
                    && TerrainMaterialClassifier.unpackMaterial(sb) == TerrainMaterialClassifier.MAT_HANGING
                    && (sb & TerrainMaterialClassifier.FLAG_TOP_ANCHORED) != 0,
                phase + ": hanging_roots & spore_blossom");

            // VineBlock: top pinned to STONE (N) and JUNGLE_LEAVES (E) and STONE (UP); bottom dangling in AIR.
            var vineState = net.minecraft.world.level.block.Blocks.VINE.defaultBlockState()
                .setValue(net.minecraft.world.level.block.VineBlock.NORTH, true)
                .setValue(net.minecraft.world.level.block.VineBlock.EAST, true)
                .setValue(net.minecraft.world.level.block.VineBlock.UP, true);
            var vineHang = net.minecraft.world.level.block.Blocks.VINE.defaultBlockState()
                .setValue(net.minecraft.world.level.block.VineBlock.NORTH, true);
            world.put(10, 30, 10, vineState);
            world.put(10, 30, 9, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            world.put(11, 30, 10, net.minecraft.world.level.block.Blocks.JUNGLE_LEAVES.defaultBlockState());
            world.put(10, 31, 10, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
            world.put(10, 29, 10, vineHang);
            int vTop = TerrainMaterialClassifier.classify(vineState, world, new net.minecraft.core.BlockPos(10, 30, 10));
            int vBot = TerrainMaterialClassifier.classify(vineHang, world, new net.minecraft.core.BlockPos(10, 29, 10));
            int wantVineMask = TerrainMaterialClassifier.FLAG_WALL_ATTACHED
                | TerrainMaterialClassifier.FLAG_WALL_NORTH
                | TerrainMaterialClassifier.FLAG_WALL_EAST
                | TerrainMaterialClassifier.FLAG_WALL_UP;
            check(TerrainMaterialClassifier.unpackMaterial(vTop) == TerrainMaterialClassifier.MAT_HANGING
                    && (vTop & (TerrainMaterialClassifier.FLAG_WALL_ATTACHED | TerrainMaterialClassifier.WALL_FACE_MASK))
                        == wantVineMask
                    && TerrainMaterialClassifier.unpackColIdx(vTop) == 0
                    && TerrainMaterialClassifier.unpackColHeight(vTop) == 2,
                phase + ": pinned vine N+E+UP, got 0x" + Integer.toHexString(vTop));
            check((vBot & TerrainMaterialClassifier.FLAG_WALL_ATTACHED) == 0
                    && (vBot & TerrainMaterialClassifier.WALL_FACE_MASK) == 0
                    && (vBot & TerrainMaterialClassifier.FLAG_TOP_ANCHORED) != 0
                    && TerrainMaterialClassifier.unpackColIdx(vBot) == 1
                    && TerrainMaterialClassifier.unpackColHeight(vBot) == 2,
                phase + ": free-hanging vine has no WALL_ATTACHED");
            int vNull = TerrainMaterialClassifier.classify(vineHang, null, null);
            check((vNull & (TerrainMaterialClassifier.FLAG_WALL_ATTACHED | TerrainMaterialClassifier.FLAG_WALL_NORTH))
                    == (TerrainMaterialClassifier.FLAG_WALL_ATTACHED | TerrainMaterialClassifier.FLAG_WALL_NORTH),
                phase + ": vine with null getter uses state properties");

            // Underwater: 5-block kelp, seagrass, tall seagrass, sea pickle, live corals.
            for (int i = 0; i < 4; i++) {
                world.put(7, 5 + i, 0, net.minecraft.world.level.block.Blocks.KELP_PLANT.defaultBlockState());
            }
            world.put(7, 9, 0, net.minecraft.world.level.block.Blocks.KELP.defaultBlockState());
            int kelpTop = TerrainMaterialClassifier.classify(
                world.getBlockState(new net.minecraft.core.BlockPos(7, 9, 0)), world,
                new net.minecraft.core.BlockPos(7, 9, 0));
            check(TerrainMaterialClassifier.unpackMaterial(kelpTop) == TerrainMaterialClassifier.MAT_UNDERWATER
                    && (kelpTop & TerrainMaterialClassifier.FLAG_WATERLOGGED) != 0
                    && TerrainMaterialClassifier.unpackColIdx(kelpTop) == 4
                    && TerrainMaterialClassifier.unpackColHeight(kelpTop) == 5,
                phase + ": kelp top 4/5 waterlogged");

            int sg = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.SEAGRASS.defaultBlockState(), null, null);
            int tsgHi = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.TALL_SEAGRASS.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.TallSeagrassBlock.HALF,
                        net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER), null, null);
            check(TerrainMaterialClassifier.unpackMaterial(sg) == TerrainMaterialClassifier.MAT_UNDERWATER
                    && (sg & TerrainMaterialClassifier.FLAG_WATERLOGGED) != 0
                    && TerrainMaterialClassifier.unpackMaterial(tsgHi) == TerrainMaterialClassifier.MAT_UNDERWATER
                    && TerrainMaterialClassifier.unpackColIdx(tsgHi) == 1
                    && TerrainMaterialClassifier.unpackColHeight(tsgHi) == 2
                    && (tsgHi & TerrainMaterialClassifier.FLAG_WATERLOGGED) != 0,
                phase + ": seagrass & tall_seagrass");

            int spWet = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.SEA_PICKLE.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.SeaPickleBlock.WATERLOGGED, true), null, null);
            int spDry = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.SEA_PICKLE.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.SeaPickleBlock.WATERLOGGED, false), null, null);
            check(TerrainMaterialClassifier.unpackMaterial(spWet) == TerrainMaterialClassifier.MAT_UNDERWATER
                    && (spWet & TerrainMaterialClassifier.FLAG_WATERLOGGED) != 0
                    && (spDry & TerrainMaterialClassifier.FLAG_WATERLOGGED) == 0,
                phase + ": sea_pickle waterlogged vs dry");

            int tc = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.TUBE_CORAL.defaultBlockState(), null, null);
            int tcf = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.TUBE_CORAL_FAN.defaultBlockState(), null, null);
            int tcwf = TerrainMaterialClassifier.classify(
                net.minecraft.world.level.block.Blocks.TUBE_CORAL_WALL_FAN.defaultBlockState()
                    .setValue(net.minecraft.world.level.block.BaseCoralWallFanBlock.FACING,
                        net.minecraft.core.Direction.NORTH), null, null);
            check(TerrainMaterialClassifier.unpackMaterial(tc) == TerrainMaterialClassifier.MAT_UNDERWATER
                    && TerrainMaterialClassifier.unpackMaterial(tcf) == TerrainMaterialClassifier.MAT_UNDERWATER
                    && TerrainMaterialClassifier.unpackMaterial(tcwf) == TerrainMaterialClassifier.MAT_UNDERWATER
                    && (tcwf & (TerrainMaterialClassifier.FLAG_WALL_ATTACHED | TerrainMaterialClassifier.WALL_FACE_MASK))
                        == (TerrainMaterialClassifier.FLAG_WALL_ATTACHED | TerrainMaterialClassifier.FLAG_WALL_SOUTH),
                phase + ": live corals and wall fan FACING=NORTH -> WALL_SOUTH");
        }

        private static void verifyCustomBlockTagFallbacks(
            List<Registry.PendingTags<?>> vanillaTags,
            RegistryAccess.Frozen staticAccess
        ) {
            VirtualPackV2 tagVp = new VirtualPackV2(HostAbi.MC_26_4_1);
            Runner.mountEntries(tagVp, 0, List.of(
                new String[] { "data/minecraft/tags/block/leaves.json", "{\"values\":[\"minecraft:glass\"]}" },
                new String[] { "data/minecraft/tags/block/saplings.json", "{\"values\":[\"minecraft:rail\"]}" },
                new String[] { "data/minecraft/tags/block/crops.json", "{\"values\":[\"minecraft:iron_bars\"]}" },
                new String[] { "data/minecraft/tags/block/small_flowers.json", "{\"values\":[\"minecraft:torch\"]}" },
                new String[] { "data/minecraft/tags/block/corals.json", "{\"values\":[\"minecraft:cobweb\"]}" },
                new String[] { "data/minecraft/tags/block/wall_corals.json", "{\"values\":[\"minecraft:wall_torch\"]}" }
            ));
            PackLocationInfo loc = new PackLocationInfo(
                "marrow_test_tags", Component.literal("Test Tags"), PackSource.BUILT_IN, Optional.empty());
            try (MultiPackResourceManager rm = new MultiPackResourceManager(
                PackType.SERVER_DATA,
                List.of(ServerPacksSource.createVanillaPackSource().fullResources(), new MarrowPackResources(loc, tagVp))
            )) {
                for (Registry.PendingTags<?> pt : TagLoader.loadTagsForExistingRegistries(rm, staticAccess)) {
                    pt.apply();
                }
                int taggedLeaf = TerrainMaterialClassifier.classify(
                    net.minecraft.world.level.block.Blocks.GLASS.defaultBlockState(), null, null);
                check(TerrainMaterialClassifier.unpackMaterial(taggedLeaf) == TerrainMaterialClassifier.MAT_LEAVES
                        && TerrainMaterialClassifier.unpackColIdx(taggedLeaf) == 0
                        && TerrainMaterialClassifier.unpackColHeight(taggedLeaf) == 0,
                    "BlockTags.LEAVES fallback (no DISTANCE property)");
                check(TerrainMaterialClassifier.unpackMaterial(TerrainMaterialClassifier.classify(
                        net.minecraft.world.level.block.Blocks.RAIL.defaultBlockState(), null, null))
                        == TerrainMaterialClassifier.MAT_SAPLING,
                    "BlockTags.SAPLINGS fallback");
                check(TerrainMaterialClassifier.unpackMaterial(TerrainMaterialClassifier.classify(
                        net.minecraft.world.level.block.Blocks.IRON_BARS.defaultBlockState(), null, null))
                        == TerrainMaterialClassifier.MAT_CROP,
                    "BlockTags.CROPS fallback");
                check(TerrainMaterialClassifier.unpackMaterial(TerrainMaterialClassifier.classify(
                        net.minecraft.world.level.block.Blocks.TORCH.defaultBlockState(), null, null))
                        == TerrainMaterialClassifier.MAT_FLOWER,
                    "BlockTags.SMALL_FLOWERS fallback");
                check(TerrainMaterialClassifier.unpackMaterial(TerrainMaterialClassifier.classify(
                        net.minecraft.world.level.block.Blocks.COBWEB.defaultBlockState(), null, null))
                        == TerrainMaterialClassifier.MAT_UNDERWATER,
                    "BlockTags.CORALS fallback");
                int taggedWallCoral = TerrainMaterialClassifier.classify(
                    net.minecraft.world.level.block.Blocks.WALL_TORCH.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.WallTorchBlock.FACING,
                            net.minecraft.core.Direction.EAST), null, null);
                check(TerrainMaterialClassifier.unpackMaterial(taggedWallCoral) == TerrainMaterialClassifier.MAT_UNDERWATER
                        && (taggedWallCoral & TerrainMaterialClassifier.FLAG_WALL_WEST) != 0,
                    "BlockTags.WALL_CORALS fallback FACING=EAST -> WALL_WEST");
            } finally {
                for (Registry.PendingTags<?> pt : vanillaTags) {
                    pt.apply();
                }
            }
        }

        private static void verifyDirectBufferAndAccelPreservation() throws Exception {
            if (!hasRuntimeResources(new String[] { "com/mojang/jtracy/TracyClient.class" })) {
                System.out.println("[Mc264HostSpineTest] SKIPPED direct-buffer terrain meta checks (no jtracy)");
                return;
            }
            ByteBuffer probe = ByteBuffer.allocateDirect(32);
            long probeAddr;
            try {
                probeAddr = org.lwjgl.system.MemoryUtil.memAddress(probe);
            } catch (UnsatisfiedLinkError | NoClassDefFoundError e) {
                System.out.println("[Mc264HostSpineTest] SKIPPED direct-buffer terrain meta checks (no LWJGL native: "
                    + e.getMessage() + ")");
                return;
            }

            // 4a. stampFace writes +24 and never touches +28 (packedData2.w).
            var matInfo = new net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo(
                null, net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT, null, null, null, -1, null, 0);
            var potWall = makeQuad(0.3f, 0.0f, 0.3f, 0.7f, 0.0f, 0.3f, 0.7f, 0.375f, 0.3f, 0.3f, 0.375f, 0.3f, matInfo);
            var plantQuad = makeQuad(0.2f, 0.25f, 0.2f, 0.8f, 0.25f, 0.8f, 0.8f, 1.0f, 0.8f, 0.2f, 1.0f, 0.2f, matInfo);
            org.lwjgl.system.MemoryUtil.memPutInt(probeAddr + 24L, 0xDEAD_BEEF);
            org.lwjgl.system.MemoryUtil.memPutInt(probeAddr + 28L, 0xCAFE_BABE);
            MapBlockGetter empty = new MapBlockGetter(0, 64);
            int prev = TerrainMaterialClassifier.beginBlock(
                empty, net.minecraft.core.BlockPos.ZERO,
                net.minecraft.world.level.block.Blocks.POTTED_POPPY.defaultBlockState());
            try {
                int pottedTag = TerrainMaterialClassifier.currentTag();
                TerrainMaterialClassifier.stampFace(probeAddr, potWall);
                check(org.lwjgl.system.MemoryUtil.memGetInt(probeAddr + 24L) == TerrainMaterialClassifier.TAG_RIGID
                        && org.lwjgl.system.MemoryUtil.memGetInt(probeAddr + 28L) == 0xCAFE_BABE,
                    "stampFace writes TAG_RIGID for pot wall and preserves +28");
                TerrainMaterialClassifier.stampFace(probeAddr, plantQuad);
                check(org.lwjgl.system.MemoryUtil.memGetInt(probeAddr + 24L) == pottedTag
                        && org.lwjgl.system.MemoryUtil.memGetInt(probeAddr + 28L) == 0xCAFE_BABE,
                    "stampFace writes MAT_POTTED_PLANT for plant quad and preserves +28");
                int fPrev = TerrainMaterialClassifier.beginRigid();
                try {
                    TerrainMaterialClassifier.stampFace(probeAddr, plantQuad);
                    check(org.lwjgl.system.MemoryUtil.memGetInt(probeAddr + 24L) == TerrainMaterialClassifier.TAG_RIGID
                            && org.lwjgl.system.MemoryUtil.memGetInt(probeAddr + 28L) == 0xCAFE_BABE,
                        "stampFace under beginRigid overwrites +24 with TAG_RIGID and preserves +28");
                } finally {
                    TerrainMaterialClassifier.endBlock(fPrev);
                }
            } finally {
                TerrainMaterialClassifier.endBlock(prev);
            }

            // 4b. Execute REAL 26.4.1 SectionBufferBuilder patched by Mc264Hooks.
            byte[] rawSbb;
            try (var in = Mc264HostSpineTest.class.getClassLoader()
                    .getResourceAsStream(com.marrow.hostcore.Mc264Hooks.CLS_SECTION_BUFFER_BUILDER + ".class")) {
                rawSbb = in.readAllBytes();
            }
            var resolver = com.marrow.hostcore.ClassFileHooker.offlineResolver(
                com.marrow.hostcore.ClassFileHooker.resolverFor(Mc264HostSpineTest.class.getClassLoader()));
            byte[] patchedSbb = com.marrow.hostcore.Mc264Hooks.patchClass(
                com.marrow.hostcore.Mc264Hooks.CLS_SECTION_BUFFER_BUILDER, rawSbb, false, resolver);
            ClassLoader sbbCl = new ClassLoader(Mc264HostSpineTest.class.getClassLoader()) {
                @Override
                protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                    if ("com.mojang.blaze3d.vertex.SectionBufferBuilder".equals(name)) {
                        Class<?> c = findLoadedClass(name);
                        if (c == null) c = defineClass(name, patchedSbb, 0, patchedSbb.length);
                        if (resolve) resolveClass(c);
                        return c;
                    }
                    if ("com.marrow.mc264.TerrainStrandSubdivider".equals(name)
                        || name.startsWith("com.marrow.mc264.TerrainStrandSubdivider$")) {
                        Class<?> c = findLoadedClass(name);
                        if (c == null) {
                            String res = name.replace('.', '/') + ".class";
                            try (var in = Mc264HostSpineTest.class.getClassLoader().getResourceAsStream(res)) {
                                if (in == null) throw new ClassNotFoundException(name);
                                byte[] bytes = in.readAllBytes();
                                c = defineClass(name, bytes, 0, bytes.length);
                            } catch (java.io.IOException ioe) {
                                throw new ClassNotFoundException(name, ioe);
                            }
                        }
                        if (resolve) resolveClass(c);
                        return c;
                    }
                    return super.loadClass(name, resolve);
                }
            };
            Class<?> sbbCls = sbbCl.loadClass("com.mojang.blaze3d.vertex.SectionBufferBuilder");
            try (var bbb = new com.mojang.blaze3d.vertex.ByteBufferBuilder(4096)) {
                long seed = bbb.reserve(96);
                for (int i = 0; i < 3; i++) {
                    org.lwjgl.system.MemoryUtil.memPutInt(seed + i * 32L + 24L, 0xDEAD_0000 | i);
                    org.lwjgl.system.MemoryUtil.memPutInt(seed + i * 32L + 28L, 0xCAFE_0000 | i);
                }
                var seedResult = bbb.build();
                check(seedResult != null, "seed ByteBufferBuilder.build non-null");
                seedResult.close();
                Object sbb = sbbCls.getConstructor(
                    com.mojang.blaze3d.vertex.ByteBufferBuilder.class,
                    com.mojang.renderpearl.api.pipeline.PrimitiveTopology.class,
                    net.minecraft.client.renderer.chunk.ChunkSectionLayer.class
                ).newInstance(
                    bbb,
                    com.mojang.renderpearl.api.pipeline.PrimitiveTopology.QUADS,
                    net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT
                );
                var addQuad = sbbCls.getMethod("addQuad",
                    float.class, float.class, float.class,
                    net.minecraft.client.resources.model.geometry.BakedQuad.class,
                    com.mojang.blaze3d.vertex.QuadInstance.class);
                var addFluid = sbbCls.getMethod("addFluidQuad",
                    float.class, float.class, float.class,
                    net.minecraft.client.resources.model.geometry.BakedQuad.class,
                    int.class, int.class, int.class);
                var qi = new com.mojang.blaze3d.vertex.QuadInstance();
                qi.setColor(0xFFFFFFFF);
                qi.setBrightness((short) 255);
                int grassTag;
                int gp = TerrainMaterialClassifier.beginBlock(
                    empty, net.minecraft.core.BlockPos.ZERO,
                    net.minecraft.world.level.block.Blocks.SHORT_GRASS.defaultBlockState());
                try {
                    grassTag = TerrainMaterialClassifier.currentTag();
                    addQuad.invoke(sbb, 1f, 2f, 3f, plantQuad, qi);
                    // Fluid quad emitted even while SHORT_GRASS is active must be TAG_RIGID.
                    addFluid.invoke(sbb, 1f, 2f, 3f, plantQuad, 0xFFFFFFFF, 255, 0);
                } finally {
                    TerrainMaterialClassifier.endBlock(gp);
                }
                // Direct non-block addQuad outside tesselateBlock must overwrite stale 0xDEAD_0002 with TAG_RIGID.
                addQuad.invoke(sbb, 1f, 2f, 3f, plantQuad, qi);
                try (var mesh = (com.mojang.blaze3d.vertex.MeshData) sbbCls.getMethod("build").invoke(sbb)) {
                    long base = org.lwjgl.system.MemoryUtil.memAddress(mesh.vertexBuffer());
                    check(base == seed, "ByteBufferBuilder reused seeded memory (base==seed)");
                    check(org.lwjgl.system.MemoryUtil.memGetInt(base + 24L) == grassTag,
                        "real patched SectionBufferBuilder.addQuad stamps grassTag");
                    check(org.lwjgl.system.MemoryUtil.memGetInt(base + 32L + 24L) == TerrainMaterialClassifier.TAG_RIGID,
                        "real patched SectionBufferBuilder.addFluidQuad stamps TAG_RIGID");
                    check(org.lwjgl.system.MemoryUtil.memGetInt(base + 64L + 24L) == TerrainMaterialClassifier.TAG_RIGID,
                        "real patched SectionBufferBuilder.addQuad outside scope clears stale +24 to TAG_RIGID");
                    for (int i = 0; i < 3; i++) {
                        check(org.lwjgl.system.MemoryUtil.memGetInt(base + i * 32L + 28L) == (0xCAFE_0000 | i),
                            "real patched SectionBufferBuilder leaves packedData2.w untouched on face " + i);
                    }
                }
            }

            // 4c. RenderpearlTerrainAccel compact-quad stuffing & 7-bucket scatterFaces preserve +24 and +28.
            boolean oldCompact = TerrainShaderAccel.compactQuadActive;
            boolean oldRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
            boolean oldDraw = RenderpearlTerrainAccel.terrainDrawEnabled;
            try {
                // Quads ordered opposite to EMIT_ORDER: POS_Y, POS_X, UNASSIGNED, NEG_Y, NEG_X.
                ArrayList<net.minecraft.client.resources.model.geometry.BakedQuad> quads = new ArrayList<>(List.of(
                    makeQuad(0, 1, 0, 0, 1, 1, 1, 1, 1, 1, 1, 0, matInfo), // 0: POS_Y
                    makeQuad(1, 0, 0, 1, 1, 0, 1, 1, 1, 1, 0, 1, matInfo), // 1: POS_X
                    makeQuad(0, 0, 0, 1, 0, 1, 1, 1, 1, 0, 1, 0, matInfo), // 2: UNASSIGNED
                    makeQuad(0, 0, 0, 1, 0, 0, 1, 0, 1, 0, 0, 1, matInfo), // 3: NEG_Y
                    makeQuad(0, 0, 0, 0, 0, 1, 0, 1, 1, 0, 1, 0, matInfo)  // 4: NEG_X
                ));
                int[] wantZ = { 0x8000_0001, 0x8000_0002, 0x8000_0003, 0x8000_0007, 0x8000_000A };
                int[] wantW = { 0x1111_AAAA, 0x2222_BBBB, 0x3333_CCCC, 0x4444_DDDD, 0x5555_EEEE };
                var qi = new com.mojang.blaze3d.vertex.QuadInstance();
                qi.setColor(0xFFFFFFFF);
                qi.setBrightness((short) 255);

                // Case A: compact-only (stuffCompactQuadIndices, no bucketing).
                TerrainShaderAccel.compactQuadActive = true;
                RenderpearlTerrainAccel.terrainRebuildEnabled = false;
                RenderpearlTerrainAccel.terrainDrawEnabled = false;
                try (var bbb = new com.mojang.blaze3d.vertex.ByteBufferBuilder(4096)) {
                    var sbb = new MetaSectionBufferBuilder(
                        bbb,
                        com.mojang.renderpearl.api.pipeline.PrimitiveTopology.QUADS,
                        net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT);
                    for (int i = 0; i < quads.size(); i++) {
                        sbb.addQuad(2f, 2f, 2f, quads.get(i), qi);
                    }
                    RenderpearlTerrainAccel.onSectionBufferBuildStart(sbb);
                    try (var mesh = sbb.build()) {
                        long base = org.lwjgl.system.MemoryUtil.memAddress(mesh.vertexBuffer());
                        for (int i = 0; i < quads.size(); i++) {
                            org.lwjgl.system.MemoryUtil.memPutInt(base + i * 32L + 24L, wantZ[i]);
                            org.lwjgl.system.MemoryUtil.memPutInt(base + i * 32L + 28L, wantW[i]);
                        }
                        RenderpearlTerrainAccel.onSectionBufferBuilt(
                            mesh, sbb,
                            net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT,
                            com.mojang.renderpearl.api.pipeline.PrimitiveTopology.QUADS,
                            quads);
                        for (int i = 0; i < quads.size(); i++) {
                            long fp = base + i * 32L;
                            int shortIdx = (org.lwjgl.system.MemoryUtil.memGetByte(fp + 3L) & 0xFF)
                                | ((org.lwjgl.system.MemoryUtil.memGetByte(fp + 4L) & 0xFF) << 8);
                            check(shortIdx == i
                                    && org.lwjgl.system.MemoryUtil.memGetInt(fp + 24L) == wantZ[i]
                                    && org.lwjgl.system.MemoryUtil.memGetInt(fp + 28L) == wantW[i],
                                "compact-only preserves packedData2.z/w for face " + i);
                        }
                    }
                }

                // Case B: compact + 7-bucket scatterFaces (reorders faces 0..4 -> 4..0).
                RenderpearlTerrainAccel.terrainRebuildEnabled = true;
                RenderpearlTerrainAccel.terrainDrawEnabled = true;
                RenderpearlTerrainAccel.onSectionCompileStart(net.minecraft.core.SectionPos.of(0, 4, 0));
                try (var bbb = new com.mojang.blaze3d.vertex.ByteBufferBuilder(4096)) {
                    var sbb = new MetaSectionBufferBuilder(
                        bbb,
                        com.mojang.renderpearl.api.pipeline.PrimitiveTopology.QUADS,
                        net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT);
                    for (int i = 0; i < quads.size(); i++) {
                        sbb.addQuad(2f, 2f, 2f, quads.get(i), qi);
                    }
                    RenderpearlTerrainAccel.onSectionBufferBuildStart(sbb);
                    try (var mesh = sbb.build()) {
                        long base = org.lwjgl.system.MemoryUtil.memAddress(mesh.vertexBuffer());
                        for (int i = 0; i < quads.size(); i++) {
                            org.lwjgl.system.MemoryUtil.memPutInt(base + i * 32L + 24L, wantZ[i]);
                            org.lwjgl.system.MemoryUtil.memPutInt(base + i * 32L + 28L, wantW[i]);
                        }
                        RenderpearlTerrainAccel.onSectionBufferBuilt(
                            mesh, sbb,
                            net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT,
                            com.mojang.renderpearl.api.pipeline.PrimitiveTopology.QUADS,
                            quads);
                        boolean reordered = false;
                        for (int i = 0; i < quads.size(); i++) {
                            long fp = base + i * 32L;
                            int bqIdx = org.lwjgl.system.MemoryUtil.memGetInt(fp + 20L);
                            int shortIdx = (org.lwjgl.system.MemoryUtil.memGetByte(fp + 3L) & 0xFF)
                                | ((org.lwjgl.system.MemoryUtil.memGetByte(fp + 4L) & 0xFF) << 8);
                            if (bqIdx != i) reordered = true;
                            check(shortIdx == bqIdx
                                    && org.lwjgl.system.MemoryUtil.memGetInt(fp + 24L) == wantZ[bqIdx]
                                    && org.lwjgl.system.MemoryUtil.memGetInt(fp + 28L) == wantW[bqIdx],
                                "compact+bucket preserves packedData2.z/w for slot " + i + " (bq=" + bqIdx + ")");
                        }
                        check(reordered, "scatterFaces actually reordered faces across buckets");
                    }
                } finally {
                    RenderpearlTerrainAccel.onSectionCompileEnd(null);
                }
            } finally {
                TerrainShaderAccel.compactQuadActive = oldCompact;
                RenderpearlTerrainAccel.terrainRebuildEnabled = oldRebuild;
                RenderpearlTerrainAccel.terrainDrawEnabled = oldDraw;
            }

            // 4d. Real NativeImage + SpriteContents alpha-mask projection (RGBA, 32x32, 24x24, 8x8, animated, closed, non-RGBA, oversized).
            // Direction enum checks (requires commons-lang3 on runtime CP).
            var dirUp = TerrainSubdivPureChecks.makeUvQuad(0, 1, 0, 0, 0, 0, 1, 0, 0, 1, 1, 0,
                0, 0, 0, 1, 1, 1, 1, 0, net.minecraft.core.Direction.UP, null);
            var dirDown = TerrainSubdivPureChecks.makeUvQuad(0, 1, 0, 0, 0, 0, 1, 0, 0, 1, 1, 0,
                0, 0, 0, 1, 1, 1, 1, 0, net.minecraft.core.Direction.DOWN, null);
            var dirSouth = TerrainSubdivPureChecks.makeUvQuad(0, 1, 0, 0, 0, 0, 1, 0, 0, 1, 1, 0,
                0, 0, 0, 1, 1, 1, 1, 0, net.minecraft.core.Direction.SOUTH, matInfo);
            check(TerrainStrandSubdivider.isHorizontalQuad(dirUp), "Direction.UP skipped");
            check(TerrainStrandSubdivider.isHorizontalQuad(dirDown), "Direction.DOWN skipped");
            check(!TerrainStrandSubdivider.isHorizontalQuad(dirSouth), "Direction.SOUTH kept");
            int[] dirMask = new int[16];
            java.util.Arrays.fill(dirMask, TerrainSubdivPureChecks.cols(2, 6));
            var dirSubs = TerrainStrandSubdivider.buildSubQuadsFromMask(dirSouth, 0f, 1f, 0f, 1f, dirMask, true, false);
            check(dirSubs.length == 3 && dirSubs[0].quad.direction() == net.minecraft.core.Direction.SOUTH
                    && dirSubs[0].quad.materialInfo() == matInfo,
                "sub-quad preserves Direction.SOUTH and MaterialInfo reference");
            // Resource reload hooks on Mc264BlockAppearance clear the sub-quad cache.
            TerrainStrandSubdivider.getOrBuildCachedForTest(dirSouth, 0, dirMask);
            check(TerrainStrandSubdivider.cacheSize() == 1, "cache populated before onModelManagerApply");
            Mc264BlockAppearance.onModelManagerApply(null);
            check(TerrainStrandSubdivider.cacheSize() == 0, "onModelManagerApply clears sub-quad cache");
            TerrainStrandSubdivider.getOrBuildCachedForTest(dirSouth, 0, dirMask);
            check(TerrainStrandSubdivider.cacheSize() == 1, "cache populated before onResourceLoadFinished");
            Mc264BlockAppearance.onResourceLoadFinished(null);
            check(TerrainStrandSubdivider.cacheSize() == 0, "onResourceLoadFinished clears sub-quad cache");
            check(TerrainStrandSubdivider.readSpriteAlphaMask(null) == null, "null SpriteContents -> null");
            var atlasId = net.minecraft.resources.Identifier.withDefaultNamespace("textures/atlas/blocks.png");
            try (var img32 = new com.mojang.blaze3d.platform.NativeImage(32, 32, true);
                 var sc32 = new net.minecraft.client.renderer.texture.SpriteContents(
                     net.minecraft.resources.Identifier.withDefaultNamespace("block/test_32"),
                     new net.minecraft.client.resources.metadata.animation.FrameSize(32, 32), img32)) {
                img32.setPixel(5, 7, 0xFF00FF00); // canonical (2, 3)
                int[] m32 = TerrainStrandSubdivider.readSpriteAlphaMask(sc32);
                check(m32 != null && m32[3] == (1 << 2) && m32[0] == 0, "32x32 RGBA projects conservatively to 16x16");
            }
            try (var img24 = new com.mojang.blaze3d.platform.NativeImage(24, 24, true);
                 var sc24 = new net.minecraft.client.renderer.texture.SpriteContents(
                     net.minecraft.resources.Identifier.withDefaultNamespace("block/test_24"),
                     new net.minecraft.client.resources.metadata.animation.FrameSize(24, 24), img24)) {
                img24.setPixel(1, 0, 0xFF00FF00); // straddles cx=0 and cx=1
                int[] m24 = TerrainStrandSubdivider.readSpriteAlphaMask(sc24);
                check(m24 != null && (m24[0] & 0x3) == 0x3, "24x24 RGBA straddling texel sets both canonical cells");
            }
            try (var img8 = new com.mojang.blaze3d.platform.NativeImage(8, 8, true);
                 var sc8 = new net.minecraft.client.renderer.texture.SpriteContents(
                     net.minecraft.resources.Identifier.withDefaultNamespace("block/test_8"),
                     new net.minecraft.client.resources.metadata.animation.FrameSize(8, 8), img8)) {
                img8.setPixel(0, 0, 0xFF00FF00);
                int[] m8 = TerrainStrandSubdivider.readSpriteAlphaMask(sc8);
                check(m8 != null && (m8[0] & 0x3) == 0x3 && (m8[1] & 0x3) == 0x3, "8x8 RGBA upscales to 16x16");
            }
            try (var imgAnim = new com.mojang.blaze3d.platform.NativeImage(16, 32, true)) {
                imgAnim.setPixel(2, 4, 0xFF00FF00);  // frame 0
                imgAnim.setPixel(13, 20, 0xFF00FF00); // frame 1 (y = 16 + 4)
                var animMeta = new net.minecraft.client.resources.metadata.animation.AnimationMetadataSection(
                    java.util.Optional.of(List.of(
                        new net.minecraft.client.resources.metadata.animation.AnimationFrame(0),
                        new net.minecraft.client.resources.metadata.animation.AnimationFrame(1))),
                    java.util.Optional.of(16), java.util.Optional.of(16), 2, false);
                try (var scAnim = new net.minecraft.client.renderer.texture.SpriteContents(
                    net.minecraft.resources.Identifier.withDefaultNamespace("block/test_anim"),
                    new net.minecraft.client.resources.metadata.animation.FrameSize(16, 16),
                    imgAnim, java.util.Optional.of(animMeta), List.of(), java.util.Optional.empty())) {
                    int[] ma = TerrainStrandSubdivider.readSpriteAlphaMask(scAnim);
                    check(ma != null && ma[4] == ((1 << 2) | (1 << 13)),
                        "animated SpriteContents unions all unique frames");
                }
            }
            try (var imgRgb = new com.mojang.blaze3d.platform.NativeImage(
                    com.mojang.blaze3d.platform.NativeImage.Format.RGB, 16, 16, true);
                 var scRgb = new net.minecraft.client.renderer.texture.SpriteContents(
                     net.minecraft.resources.Identifier.withDefaultNamespace("block/test_rgb"),
                     new net.minecraft.client.resources.metadata.animation.FrameSize(16, 16), imgRgb)) {
                check(TerrainStrandSubdivider.readSpriteAlphaMask(scRgb) == null,
                    "non-RGBA SpriteContents fails closed to null");
            }
            try (var imgBig = new com.mojang.blaze3d.platform.NativeImage(257, 16, true);
                 var scBig = new net.minecraft.client.renderer.texture.SpriteContents(
                     net.minecraft.resources.Identifier.withDefaultNamespace("block/test_big"),
                     new net.minecraft.client.resources.metadata.animation.FrameSize(257, 16), imgBig)) {
                check(TerrainStrandSubdivider.readSpriteAlphaMask(scBig) == null,
                    "oversized 257x16 SpriteContents fails closed to null");
            }
            {
                var imgClosed = new com.mojang.blaze3d.platform.NativeImage(16, 16, true);
                var scClosed = new net.minecraft.client.renderer.texture.SpriteContents(
                    net.minecraft.resources.Identifier.withDefaultNamespace("block/test_closed"),
                    new net.minecraft.client.resources.metadata.animation.FrameSize(16, 16), imgClosed);
                scClosed.close();
                check(TerrainStrandSubdivider.readSpriteAlphaMask(scClosed) == null,
                    "closed SpriteContents fails closed to null");
            }

            // 4e. Execute REAL patched 26.4.1 SectionBufferBuilder with TerrainStrandSubdivider ENABLED.
            Class<?> subCls = sbbCl.loadClass("com.marrow.mc264.TerrainStrandSubdivider");
            var setMask = subCls.getMethod("setEffectiveMask", int.class, net.minecraft.client.Minecraft.class);
            var resetSub = subCls.getMethod("reset");
            var isEmitting = subCls.getDeclaredMethod("isEmittingOnCurrentThread");
            isEmitting.setAccessible(true);
            try (var imgGrass = new com.mojang.blaze3d.platform.NativeImage(16, 16, true);
                 var imgFern = new com.mojang.blaze3d.platform.NativeImage(16, 16, true);
                 var imgMiss = new com.mojang.blaze3d.platform.NativeImage(16, 16, true)) {
                for (int r = 0; r < 16; r++) {
                    for (int c = 1; c < 5; c++) {
                        imgGrass.setPixel(c, r, 0xFF00FF00);
                        imgFern.setPixel(c, r, 0xFF00FF00);
                        imgMiss.setPixel(c, r, 0xFFFF00FF);
                    }
                }
                for (int r = 12; r < 16; r++) {
                    for (int c = 10; c < 14; c++) {
                        imgGrass.setPixel(c, r, 0xFF00FF00);
                        imgFern.setPixel(c, r, 0xFF00FF00);
                        imgMiss.setPixel(c, r, 0xFFFF00FF);
                    }
                }
                var scGrass = new net.minecraft.client.renderer.texture.SpriteContents(
                    net.minecraft.resources.Identifier.withDefaultNamespace("block/short_grass"),
                    new net.minecraft.client.resources.metadata.animation.FrameSize(16, 16), imgGrass);
                var scFern = new net.minecraft.client.renderer.texture.SpriteContents(
                    net.minecraft.resources.Identifier.withDefaultNamespace("block/fern"),
                    new net.minecraft.client.resources.metadata.animation.FrameSize(16, 16), imgFern);
                var scMiss = new net.minecraft.client.renderer.texture.SpriteContents(
                    net.minecraft.resources.Identifier.withDefaultNamespace("missingno"),
                    new net.minecraft.client.resources.metadata.animation.FrameSize(16, 16), imgMiss);
                var spGrass = new TestAtlasSprite(atlasId, scGrass, 16, 16);
                var spFern = new TestAtlasSprite(atlasId, scFern, 16, 16);
                var spMiss = new TestAtlasSprite(atlasId, scMiss, 16, 16);
                var miGrass = new net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo(
                    spGrass, net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT, null, null, null, 0, null, 0);
                var miFern = new net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo(
                    spFern, net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT, null, null, null, 0, null, 0);
                var miMiss = new net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo(
                    spMiss, net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT, null, null, null, -1, null, 0);

                var qGrass = TerrainSubdivPureChecks.makeUvQuad(
                    0f, 1f, 0.5f, 0f, 0f, 0.5f, 1f, 0f, 0.5f, 1f, 1f, 0.5f,
                    0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f, net.minecraft.core.Direction.SOUTH, miGrass);
                var qFern = TerrainSubdivPureChecks.makeUvQuad(
                    0f, 1f, 0.5f, 0f, 0f, 0.5f, 1f, 0f, 0.5f, 1f, 1f, 0.5f,
                    0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f, net.minecraft.core.Direction.SOUTH, miFern);
                var qMiss = TerrainSubdivPureChecks.makeUvQuad(
                    0f, 1f, 0.5f, 0f, 0f, 0.5f, 1f, 0f, 0.5f, 1f, 1f, 0.5f,
                    0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f, net.minecraft.core.Direction.SOUTH, miMiss);
                var qHoriz = TerrainSubdivPureChecks.makeUvQuad(
                    0f, 0.5f, 0f, 0f, 0.5f, 1f, 1f, 0.5f, 1f, 1f, 0.5f, 0f,
                    0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f, net.minecraft.core.Direction.UP, miGrass);
                var qPotWall = TerrainSubdivPureChecks.makeUvQuad(
                    0.3f, 0.375f, 0.3f, 0.3f, 0f, 0.3f, 0.7f, 0f, 0.3f, 0.7f, 0.375f, 0.3f,
                    0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f, net.minecraft.core.Direction.SOUTH, miGrass);
                // Low potted plant (y = 0.25..0.50) whose bottom tier (rows 10..16) has maxY < 0.375 (6/16).
                var qPotPlant = TerrainSubdivPureChecks.makeUvQuad(
                    0.2f, 0.5f, 0.5f, 0.2f, 0.25f, 0.5f, 0.8f, 0.25f, 0.5f, 0.8f, 0.5f, 0.5f,
                    0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f, net.minecraft.core.Direction.SOUTH, miGrass);

                setMask.invoke(null, TerrainStrandSubdivider.VALID_CLASS_MASK, null);
                try (var bbb = new com.mojang.blaze3d.vertex.ByteBufferBuilder(8192)) {
                    int expectedFaces = 4 + 3 + 3 + 1 + 3 + 1 + 1 + 1 + 1 + 1 + 1; // 20 faces
                    long seed = bbb.reserve(expectedFaces * 32);
                    for (int i = 0; i < expectedFaces; i++) {
                        org.lwjgl.system.MemoryUtil.memPutInt(seed + i * 32L + 24L, 0xDEAD_0000 | i);
                        org.lwjgl.system.MemoryUtil.memPutInt(seed + i * 32L + 28L, 0xCAFE_0000 | i);
                    }
                    try (var sr = bbb.build()) {
                        check(sr != null, "4e seed build non-null");
                    }
                    Object sbb = sbbCls.getConstructor(
                        com.mojang.blaze3d.vertex.ByteBufferBuilder.class,
                        com.mojang.renderpearl.api.pipeline.PrimitiveTopology.class,
                        net.minecraft.client.renderer.chunk.ChunkSectionLayer.class
                    ).newInstance(
                        bbb,
                        com.mojang.renderpearl.api.pipeline.PrimitiveTopology.QUADS,
                        net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT
                    );
                    var addQuad = sbbCls.getMethod("addQuad",
                        float.class, float.class, float.class,
                        net.minecraft.client.resources.model.geometry.BakedQuad.class,
                        com.mojang.blaze3d.vertex.QuadInstance.class);
                    var addFluid = sbbCls.getMethod("addFluidQuad",
                        float.class, float.class, float.class,
                        net.minecraft.client.resources.model.geometry.BakedQuad.class,
                        int.class, int.class, int.class);
                    // Non-uniform brightness (top=200, bottom=100) and lightmap (top sky=240, bottom sky=0).
                    var qi = new com.mojang.blaze3d.vertex.QuadInstance();
                    qi.setColor(0xFF88CC44);
                    qi.setBrightness(0, (short) 200);
                    qi.setBrightness(1, (short) 100);
                    qi.setBrightness(2, (short) 100);
                    qi.setBrightness(3, (short) 200);
                    qi.setLightCoords(0, 240 << 16);
                    qi.setLightCoords(1, 160);
                    qi.setLightCoords(2, 160);
                    qi.setLightCoords(3, 240 << 16);

                    int grassTag, fernTag, poppyTag, pottedTag;
                    int p = TerrainMaterialClassifier.beginBlock(empty, net.minecraft.core.BlockPos.ZERO,
                        net.minecraft.world.level.block.Blocks.SHORT_GRASS.defaultBlockState());
                    try {
                        grassTag = TerrainMaterialClassifier.currentTag();
                        addQuad.invoke(sbb, 1f, 2f, 3f, qGrass, qi); // [0..4)
                    } finally { TerrainMaterialClassifier.endBlock(p); }

                    p = TerrainMaterialClassifier.beginBlock(empty, net.minecraft.core.BlockPos.ZERO,
                        net.minecraft.world.level.block.Blocks.FERN.defaultBlockState());
                    try {
                        fernTag = TerrainMaterialClassifier.currentTag();
                        addQuad.invoke(sbb, 1f, 2f, 3f, qFern, qi); // [4..7)
                    } finally { TerrainMaterialClassifier.endBlock(p); }

                    p = TerrainMaterialClassifier.beginBlock(empty, net.minecraft.core.BlockPos.ZERO,
                        net.minecraft.world.level.block.Blocks.POPPY.defaultBlockState());
                    try {
                        poppyTag = TerrainMaterialClassifier.currentTag();
                        addQuad.invoke(sbb, 1f, 2f, 3f, qGrass, qi); // [7..10)
                    } finally { TerrainMaterialClassifier.endBlock(p); }

                    p = TerrainMaterialClassifier.beginBlock(empty, net.minecraft.core.BlockPos.ZERO,
                        net.minecraft.world.level.block.Blocks.POTTED_POPPY.defaultBlockState());
                    try {
                        pottedTag = TerrainMaterialClassifier.currentTag();
                        addQuad.invoke(sbb, 1f, 2f, 3f, qPotWall, qi);  // [10]
                        addQuad.invoke(sbb, 1f, 2f, 3f, qPotPlant, qi); // [11..14)
                    } finally { TerrainMaterialClassifier.endBlock(p); }

                    for (var blk : List.of(
                        net.minecraft.world.level.block.Blocks.STONE,
                        net.minecraft.world.level.block.Blocks.OAK_LEAVES,
                        net.minecraft.world.level.block.Blocks.MOSS_CARPET
                    )) {
                        p = TerrainMaterialClassifier.beginBlock(empty, net.minecraft.core.BlockPos.ZERO, blk.defaultBlockState());
                        try { addQuad.invoke(sbb, 1f, 2f, 3f, qGrass, qi); } // [14], [15], [16]
                        finally { TerrainMaterialClassifier.endBlock(p); }
                    }

                    p = TerrainMaterialClassifier.beginBlock(empty, net.minecraft.core.BlockPos.ZERO,
                        net.minecraft.world.level.block.Blocks.SHORT_GRASS.defaultBlockState());
                    try {
                        addQuad.invoke(sbb, 1f, 2f, 3f, qHoriz, qi); // [17]
                        addQuad.invoke(sbb, 1f, 2f, 3f, qMiss, qi);  // [18]
                        addFluid.invoke(sbb, 1f, 2f, 3f, qGrass, 0xFFFFFFFF, 255, 0); // [19]
                    } finally { TerrainMaterialClassifier.endBlock(p); }

                    check(!(Boolean) isEmitting.invoke(null), "emitting flag cleared after normal emission");

                    try (var mesh = (com.mojang.blaze3d.vertex.MeshData) sbbCls.getMethod("build").invoke(sbb)) {
                        int gotFaces = mesh.drawState().vertexCount() >>> 2;
                        check(gotFaces == expectedFaces, "4e face count expected " + expectedFaces + ", got " + gotFaces);
                        long base = org.lwjgl.system.MemoryUtil.memAddress(mesh.vertexBuffer());
                        check(base == seed, "4e reused seeded ByteBufferBuilder memory");
                        for (int i = 0; i < 4; i++) {
                            int z = org.lwjgl.system.MemoryUtil.memGetInt(base + i * 32L + 24L);
                            int w = org.lwjgl.system.MemoryUtil.memGetInt(base + i * 32L + 28L);
                            check(z == grassTag && TerrainStrandSubdivider.hasStrand(w)
                                    && (w & TerrainStrandSubdivider.FLAG_MULTI_STRAND) != 0,
                                "4e grass sub-quad " + i + " stamped z+w");
                        }
                        // Check bilinear brightness interpolation on top tier of tall grass blade (a0=0, a1=5/16 -> 200 and ~169).
                        int brPack0 = org.lwjgl.system.MemoryUtil.memGetInt(base + 8L);
                        int brTop = brPack0 & 0xFF;
                        int brMid = (brPack0 >>> 8) & 0xFF;
                        check(brTop == 200 && brMid == Math.round(200f - 100f * (5f / 16f)),
                            "4e top-tier brightness interpolated: top=" + brTop + " mid=" + brMid);
                        for (int i = 4; i < 7; i++) {
                            int z = org.lwjgl.system.MemoryUtil.memGetInt(base + i * 32L + 24L);
                            int w = org.lwjgl.system.MemoryUtil.memGetInt(base + i * 32L + 28L);
                            check(z == fernTag && (w & TerrainStrandSubdivider.FLAG_MULTI_STRAND) == 0
                                    && (w & TerrainStrandSubdivider.FLAG_SUBDIVIDED_VERT) != 0,
                                "4e fern vertical-only " + i);
                        }
                        for (int i = 7; i < 10; i++) {
                            int z = org.lwjgl.system.MemoryUtil.memGetInt(base + i * 32L + 24L);
                            int w = org.lwjgl.system.MemoryUtil.memGetInt(base + i * 32L + 28L);
                            check(z == poppyTag && (w & TerrainStrandSubdivider.FLAG_MULTI_STRAND) == 0
                                    && (w & TerrainStrandSubdivider.FLAG_SUBDIVIDED_VERT) != 0,
                                "4e poppy vertical-only " + i);
                        }
                        check(org.lwjgl.system.MemoryUtil.memGetInt(base + 10 * 32L + 24L) == TerrainMaterialClassifier.TAG_RIGID
                                && org.lwjgl.system.MemoryUtil.memGetInt(base + 10 * 32L + 28L) == 0,
                            "4e potted pot wall skipped and stale +28 cleared to 0");
                        for (int i = 11; i < 14; i++) {
                            int z = org.lwjgl.system.MemoryUtil.memGetInt(base + i * 32L + 24L);
                            int w = org.lwjgl.system.MemoryUtil.memGetInt(base + i * 32L + 28L);
                            check(z == pottedTag && TerrainStrandSubdivider.hasStrand(w)
                                    && (w & TerrainStrandSubdivider.FLAG_MULTI_STRAND) == 0,
                                "4e potted plant tier " + i + " preserves MAT_POTTED_PLANT (even below y=6/16)");
                        }
                        for (int i = 14; i < 20; i++) {
                            int w = org.lwjgl.system.MemoryUtil.memGetInt(base + i * 32L + 28L);
                            check(w == 0, "4e skipped/rigid/leaves/ground/horiz/missing/fluid face " + i + " clears stale +28 to 0");
                        }
                        check(org.lwjgl.system.MemoryUtil.memGetInt(base + 19 * 32L + 24L) == TerrainMaterialClassifier.TAG_RIGID,
                            "4e fluid face stays TAG_RIGID");
                    }

                    // Exception safety: calling addQuad on already-built sbb throws, must reset emitting & auxBits.
                    p = TerrainMaterialClassifier.beginBlock(empty, net.minecraft.core.BlockPos.ZERO,
                        net.minecraft.world.level.block.Blocks.SHORT_GRASS.defaultBlockState());
                    boolean threwNotBuilding = false;
                    try {
                        addQuad.invoke(sbb, 1f, 2f, 3f, qGrass, qi);
                    } catch (java.lang.reflect.InvocationTargetException ite) {
                        threwNotBuilding = ite.getCause() instanceof IllegalStateException;
                    } finally {
                        TerrainMaterialClassifier.endBlock(p);
                    }
                    check(threwNotBuilding && !(Boolean) isEmitting.invoke(null),
                        "4e emitting flag cleared when builder.addQuad throws");
                    org.lwjgl.system.MemoryUtil.memPutInt(probeAddr + 28L, 0xCAFE_BABE);
                    subCls.getMethod("stampAux", long.class).invoke(null, probeAddr);
                    check(org.lwjgl.system.MemoryUtil.memGetInt(probeAddr + 28L) == 0,
                        "4e auxBits reset to 0 after builder.addQuad throws");
                } finally {
                    resetSub.invoke(null);
                }
            }

            // 4f. RenderpearlTerrainAccel: cached sub-quad identity dedup + >= 0xFFFF compact-index sentinel.
            boolean prevCompact = TerrainShaderAccel.compactQuadActive;
            boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
            boolean prevDraw = RenderpearlTerrainAccel.terrainDrawEnabled;
            try {
                int[] m = new int[16];
                java.util.Arrays.fill(m, TerrainSubdivPureChecks.cols(1, 5) | TerrainSubdivPureChecks.cols(10, 14));
                var parent = TerrainSubdivPureChecks.makeUvQuad(
                    0f, 1f, 0.5f, 0f, 0f, 0.5f, 1f, 0f, 0.5f, 1f, 1f, 0.5f,
                    0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f, net.minecraft.core.Direction.SOUTH, matInfo);
                var sA = TerrainStrandSubdivider.getOrBuildCachedForTest(parent, 0, m);
                var sB = TerrainStrandSubdivider.getOrBuildCachedForTest(parent, 0, m);
                RenderpearlTerrainAccel.terrainRebuildEnabled = true;
                try (var bbb = new com.mojang.blaze3d.vertex.ByteBufferBuilder(4096)) {
                    var sbb = new MetaSectionBufferBuilder(
                        bbb,
                        com.mojang.renderpearl.api.pipeline.PrimitiveTopology.QUADS,
                        net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT);
                    ArrayList<net.minecraft.client.resources.model.geometry.BakedQuad> reg = new ArrayList<>();
                    for (int i = 0; i < sA.length; i++) {
                        int idx = RenderpearlTerrainAccel.tryGetOrRegisterBakedQuad(
                            sbb, sA[i].quad, reg, net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT);
                        check(idx == i, "4f first register idx == " + i + ", got " + idx);
                    }
                    for (int i = 0; i < sB.length; i++) {
                        int idx = RenderpearlTerrainAccel.tryGetOrRegisterBakedQuad(
                            sbb, sB[i].quad, reg, net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT);
                        check(idx == i, "4f cached sub-quad identity dedup hit idx == " + i + ", got " + idx);
                    }
                    check(reg.size() == sA.length, "4f no duplicate BakedQuad entries registered");
                    RenderpearlTerrainAccel.onSectionBufferBuilt(
                        null, sbb, net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT,
                        com.mojang.renderpearl.api.pipeline.PrimitiveTopology.QUADS, reg);
                }

                // >= 65,535 unique quad index writes 0xFFFF sentinel in +3/+4 and keeps full 32-bit +20, +24, +28.
                TerrainShaderAccel.compactQuadActive = true;
                RenderpearlTerrainAccel.terrainRebuildEnabled = false;
                RenderpearlTerrainAccel.terrainDrawEnabled = false;
                try (var bbb = new com.mojang.blaze3d.vertex.ByteBufferBuilder(4096)) {
                    var sbb = new MetaSectionBufferBuilder(
                        bbb,
                        com.mojang.renderpearl.api.pipeline.PrimitiveTopology.QUADS,
                        net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT);
                    var qi = new com.mojang.blaze3d.vertex.QuadInstance();
                    qi.setColor(0xFFFFFFFF);
                    qi.setBrightness((short) 255);
                    sbb.addQuad(1f, 1f, 1f, sA[0].quad, qi);
                    sbb.addQuad(1f, 1f, 1f, sA[1].quad, qi);
                    sbb.addQuad(1f, 1f, 1f, sA[2].quad, qi);
                    RenderpearlTerrainAccel.onSectionBufferBuildStart(sbb);
                    try (var mesh = sbb.build()) {
                        long base = org.lwjgl.system.MemoryUtil.memAddress(mesh.vertexBuffer());
                        int[] bigIdx = { 0xFFFE, 0xFFFF, 0x10005 };
                        for (int i = 0; i < 3; i++) {
                            long fp = base + i * 32L;
                            org.lwjgl.system.MemoryUtil.memPutInt(fp + 20L, bigIdx[i]);
                            org.lwjgl.system.MemoryUtil.memPutInt(fp + 24L, 0x8000_0001);
                            org.lwjgl.system.MemoryUtil.memPutInt(fp + 28L, sA[i].auxBits);
                        }
                        RenderpearlTerrainAccel.onSectionBufferBuilt(
                            mesh, sbb, net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT,
                            com.mojang.renderpearl.api.pipeline.PrimitiveTopology.QUADS,
                            new ArrayList<>(List.of(sA[0].quad, sA[1].quad, sA[2].quad)));
                        int[] wantShort = { 0xFFFE, 0xFFFF, 0xFFFF };
                        for (int i = 0; i < 3; i++) {
                            long fp = base + i * 32L;
                            int gotShort = (org.lwjgl.system.MemoryUtil.memGetByte(fp + 3L) & 0xFF)
                                | ((org.lwjgl.system.MemoryUtil.memGetByte(fp + 4L) & 0xFF) << 8);
                            check(gotShort == wantShort[i]
                                    && org.lwjgl.system.MemoryUtil.memGetInt(fp + 20L) == bigIdx[i]
                                    && org.lwjgl.system.MemoryUtil.memGetInt(fp + 24L) == 0x8000_0001
                                    && org.lwjgl.system.MemoryUtil.memGetInt(fp + 28L) == sA[i].auxBits,
                                "4f compact index sentinel for 0x" + Integer.toHexString(bigIdx[i])
                                    + " got 0x" + Integer.toHexString(gotShort));
                        }
                    }
                }
            } finally {
                TerrainStrandSubdivider.reset();
                TerrainShaderAccel.compactQuadActive = prevCompact;
                RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
                RenderpearlTerrainAccel.terrainDrawEnabled = prevDraw;
            }
        }

        private static final class TestAtlasSprite extends net.minecraft.client.renderer.texture.TextureAtlasSprite {
            TestAtlasSprite(
                net.minecraft.resources.Identifier atlas,
                net.minecraft.client.renderer.texture.SpriteContents contents,
                int w, int h
            ) {
                super(atlas, contents, w, h, 0, 0, 0);
            }
        }

        private static net.minecraft.client.resources.model.geometry.BakedQuad makeQuad(
            float x0, float y0, float z0,
            float x1, float y1, float z1,
            float x2, float y2, float z2,
            float x3, float y3, float z3,
            net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo info
        ) {
            return new net.minecraft.client.resources.model.geometry.BakedQuad(
                new org.joml.Vector3f(x0, y0, z0),
                new org.joml.Vector3f(x1, y1, z1),
                new org.joml.Vector3f(x2, y2, z2),
                new org.joml.Vector3f(x3, y3, z3),
                0L, 0L, 0L, 0L, net.minecraft.core.Direction.UP, info);
        }
    }

    /** Pure checks verifying {@link MarrowOpenAlAudio} category mapping and lifecycle on real 26.4.1 {@code SoundSource}. */
    private static final class AudioCategoryPureChecks {
        private AudioCategoryPureChecks() {}

        static void runAll() throws IOException {
            net.minecraft.sounds.SoundSource[] expected = {
                net.minecraft.sounds.SoundSource.VOICE,
                net.minecraft.sounds.SoundSource.MUSIC,
                net.minecraft.sounds.SoundSource.RECORDS,
                net.minecraft.sounds.SoundSource.WEATHER,
                net.minecraft.sounds.SoundSource.BLOCKS,
                net.minecraft.sounds.SoundSource.HOSTILE,
                net.minecraft.sounds.SoundSource.NEUTRAL,
                net.minecraft.sounds.SoundSource.PLAYERS,
                net.minecraft.sounds.SoundSource.AMBIENT,
                net.minecraft.sounds.SoundSource.UI,
            };
            check(expected.length == com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_COUNT,
                "AUDIO_CAT_COUNT matches 10 non-MASTER SoundSource entries");
            check(net.minecraft.sounds.SoundSource.values().length == expected.length + 1,
                "26.4.1 SoundSource has MASTER plus 10 categories");
            Set<net.minecraft.sounds.SoundSource> seen = new LinkedHashSet<>();
            for (int i = 0; i < expected.length; i++) {
                net.minecraft.sounds.SoundSource got = MarrowOpenAlAudio.soundSourceForCategory(i);
                check(got == expected[i], "category " + i + " maps to " + expected[i]);
                check(got != net.minecraft.sounds.SoundSource.MASTER, "category " + i + " is not MASTER");
                check(seen.add(got), "category " + i + " is distinct");
            }
            check(MarrowOpenAlAudio.soundSourceForCategory(-1) == null, "category -1 is null");
            check(MarrowOpenAlAudio.soundSourceForCategory(10) == null, "category 10 is null");
            check(MarrowOpenAlAudio.soundSourceForCategory(255) == null, "category 255 is null");

            // Stream open defaults to VOICE, tracks used-category mask, and resets to VOICE on close/reuse.
            MarrowOpenAlAudio audio = new MarrowOpenAlAudio(null);
            check(audio.usedCategoryMask() == 0, "no open streams -> empty category mask");
            audio.handleStreamOpen(1, false, null);
            audio.handleStreamOpen(2, false, null);
            check(audio.streamCategory(1) == com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_VOICE,
                "stream 1 defaults to VOICE");
            check(audio.usedCategoryMask() == (1 << com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_VOICE),
                "only VOICE bit set");

            byte[] raw = new byte[16];
            com.marrow.hostcore.AudioBridgeCodec.putLe32(raw, 0, com.marrow.hostcore.AudioBridgeCodec.MAU1_MAGIC);
            com.marrow.hostcore.AudioBridgeCodec.putLe32(raw, 4, com.marrow.hostcore.AudioBridgeCodec.MAU1_OP_STREAM_CATEGORY);
            com.marrow.hostcore.AudioBridgeCodec.putLe32(raw, 8, 1);
            com.marrow.hostcore.AudioBridgeCodec.putLe32(raw, 12, com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_AMBIENT);
            com.marrow.hostcore.AudioBridgeCodec.Command setAmbient =
                com.marrow.hostcore.AudioBridgeCodec.decodeCommand(raw, 16);
            check(setAmbient != null, "decoded AMBIENT command");
            audio.handleStreamCategory(setAmbient, false, null);
            check(audio.streamCategory(1) == com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_AMBIENT,
                "stream 1 switched to AMBIENT");
            check(audio.streamCategory(2) == com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_VOICE,
                "stream 2 stayed VOICE");
            int wantMask = (1 << com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_VOICE)
                | (1 << com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_AMBIENT);
            check(audio.usedCategoryMask() == wantMask, "used mask has VOICE and AMBIENT only");

            // Unknown stream is ignored.
            com.marrow.hostcore.AudioBridgeCodec.putLe32(raw, 8, 999);
            audio.handleStreamCategory(com.marrow.hostcore.AudioBridgeCodec.decodeCommand(raw, 16), false, null);
            check(audio.streamCategory(999) == -1, "unknown stream ignored");

            // Close and reuse stream ID 1 resets category to VOICE.
            audio.handleStreamClose(1, false);
            check(audio.streamCategory(1) == -1, "closed stream removed");
            check(audio.usedCategoryMask() == (1 << com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_VOICE),
                "AMBIENT bit cleared on close");
            audio.handleStreamOpen(1, false, null);
            check(audio.streamCategory(1) == com.marrow.hostcore.AudioBridgeCodec.AUDIO_CAT_VOICE,
                "reused stream ID resets to VOICE");

            testIssue978WorldClosedResetAndDisconnectBytecode();
        }

        /**
         * Issue #978 pure checks (runs on the 18-JAR compile-only {@code MARROW_MC264_CP} without
         * initializing {@link Mc264Adapter} or {@link Bootstrap}).
         */
        private static void testIssue978WorldClosedResetAndDisconnectBytecode() throws IOException {
            Path tmp = Files.createTempDirectory("marrow-i978-pure-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, false
            );
            try {
                MarrowOpenAlAudio audio = new MarrowOpenAlAudio(rt);
                audio.setHadWorldForTest(true);
                audio.setDevicesPublishedForTest(true);
                audio.onWorldClosed();
                check(!audio.hadWorld(), "i978 pure: onWorldClosed clears hadWorld before ring alloc");
                check(!audio.isDevicesPublished(), "i978 pure: onWorldClosed resets devicesPublished");
                check(!audio.hasPendingReset(), "i978 pure: no pending reset when unallocated");
                check(rt.audioMirrorRingAddress() == 0L && rt.audioCmdRingAddress() == 0L,
                    "i978 pure: onWorldClosed stays zero-tax when rings are unallocated");

                OffHeapRegion amReg = rt.audioMirrorRing();
                OffHeapRegion acReg = rt.audioCmdRing();
                check(amReg != null && acReg != null, "i978 pure: audio rings allocated");
                com.marrow.hostcore.DualSpscRing amView = com.marrow.hostcore.DualSpscRing.attach(amReg);
                com.marrow.hostcore.DualSpscRing acView = com.marrow.hostcore.DualSpscRing.attach(acReg);

                audio.handleStreamOpen(1, false, null);
                audio.setHadWorldForTest(true);
                audio.setDevicesPublishedForTest(true);
                byte[] openCmd = new byte[12];
                com.marrow.hostcore.AudioBridgeCodec.putLe32(openCmd, 0, com.marrow.hostcore.AudioBridgeCodec.MAU1_MAGIC);
                com.marrow.hostcore.AudioBridgeCodec.putLe32(openCmd, 4, com.marrow.hostcore.AudioBridgeCodec.MAU1_OP_STREAM_OPEN);
                com.marrow.hostcore.AudioBridgeCodec.putLe32(openCmd, 8, 1);
                check(acView.tryPush(openCmd, 0, openCmd.length), "i978 pure: push stale MAU1");

                byte[] filler = new byte[4092];
                com.marrow.hostcore.AudioBridgeCodec.putLe32(filler, 0, com.marrow.hostcore.AudioBridgeCodec.MAM1_MAGIC);
                com.marrow.hostcore.AudioBridgeCodec.putLe32(filler, 4, com.marrow.hostcore.AudioBridgeCodec.MAM1_OP_MIC_PCM);
                while (amView.freeBytes() >= 4 + filler.length) {
                    check(rt.publishAudioMirrorRecord(filler, 0, filler.length), "i978 pure: fill mirror");
                }
                check(amView.freeBytes() < 12L, "i978 pure: mirror ring full");

                audio.onWorldClosed();
                // Subsequent runtime.onDisconnect / onServerStop must not wipe MAM1_OP_RESET_ALL.
                rt.onDisconnect();
                rt.onServerStop();

                check(audio.streamCategory(1) == -1 && audio.usedCategoryMask() == 0,
                    "i978 pure: onWorldClosed drops open streams");
                check(!audio.hadWorld() && !audio.isDevicesPublished() && !audio.hasPendingReset(),
                    "i978 pure: onWorldClosed clears flags with no pending reset");
                byte[] out = new byte[64];
                check(rt.pollAudioCommand(out) == -1, "i978 pure: audioCmd cleared");
                check(amView.tryPop(out) == 8
                    && com.marrow.hostcore.AudioBridgeCodec.getLe32(out, 0) == com.marrow.hostcore.AudioBridgeCodec.MAM1_MAGIC
                    && com.marrow.hostcore.AudioBridgeCodec.getLe32(out, 4) == com.marrow.hostcore.AudioBridgeCodec.MAM1_OP_RESET_ALL,
                    "i978 pure: MAM1_OP_RESET_ALL delivered from full ring and survives onDisconnect");
                check(amView.tryPop(out) == -1, "i978 pure: stale MAM1 records dropped before RESET_ALL");
            } finally {
                rt.shutdown();
                try (Stream<Path> walk = Files.walk(tmp)) {
                    for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                        Files.deleteIfExists(p);
                    }
                }
            }

            // Bytecode contract on Mc264Adapter.onClientDisconnect: setClientAudioConnected ->
            // leaveRemoteServer -> conditional branch guarding MarrowOpenAlAudio.onWorldClosed.
            byte[] clsBytes;
            try (java.io.InputStream in = Mc264HostSpineTest.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/Mc264Adapter.class")) {
                check(in != null, "i978 pure: Mc264Adapter.class resource present");
                clsBytes = in.readAllBytes();
            }
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(clsBytes);
            java.lang.classfile.CodeModel code = null;
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if ("onClientDisconnect".equals(mm.methodName().stringValue())
                    && "(Lnet/minecraft/client/Minecraft;)V".equals(mm.methodType().stringValue())) {
                    code = mm.code().orElse(null);
                    break;
                }
            }
            check(code != null, "i978 pure: onClientDisconnect code present");
            List<java.lang.classfile.CodeElement> elems = code.elementList();
            java.util.IdentityHashMap<java.lang.classfile.Label, Integer> labelPos =
                new java.util.IdentityHashMap<>();
            int setConnIdx = -1;
            int leaveIdx = -1;
            int closeIdx = -1;
            int closeCount = 0;
            for (int i = 0; i < elems.size(); i++) {
                java.lang.classfile.CodeElement el = elems.get(i);
                if (el instanceof java.lang.classfile.instruction.LabelTarget lt) {
                    labelPos.put(lt.label(), i);
                } else if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                    String owner = inv.owner().asInternalName();
                    String name = inv.name().stringValue();
                    if ("setClientAudioConnected".equals(name)) {
                        setConnIdx = i;
                    } else if ("leaveRemoteServer".equals(name)) {
                        leaveIdx = i;
                    } else if ("com/marrow/mc264/MarrowOpenAlAudio".equals(owner)
                        && "onWorldClosed".equals(name)) {
                        closeIdx = i;
                        closeCount++;
                    }
                }
            }
            check(closeCount == 1, "i978 pure: onClientDisconnect calls audio.onWorldClosed once");
            check(setConnIdx >= 0 && setConnIdx < leaveIdx,
                "i978 pure: setClientAudioConnected runs before leaveRemoteServer");
            check(leaveIdx >= 0 && leaveIdx < closeIdx,
                "i978 pure: audio.onWorldClosed runs after leaveRemoteServer");
            boolean guarded = false;
            for (int i = leaveIdx + 1; i < closeIdx; i++) {
                if (elems.get(i) instanceof java.lang.classfile.instruction.BranchInstruction br) {
                    Integer target = labelPos.get(br.target());
                    if (target != null && target > closeIdx) {
                        guarded = true;
                        break;
                    }
                }
            }
            check(guarded, "i978 pure: audio.onWorldClosed is guarded by a conditional branch");
        }
    }
}
