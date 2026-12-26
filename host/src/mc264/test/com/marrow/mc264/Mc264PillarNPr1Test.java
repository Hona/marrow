package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.marrow.bridge.MarrowCreativeReset;
import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import io.netty.buffer.Unpooled;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.advancements.Advancement;
import net.minecraft.client.multiplayer.SessionSearchTrees;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.ServerAdvancementManager;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.RecipeBookSettings;
import net.minecraft.stats.ServerRecipeBook;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackLinkedSet;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipePropertySet;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;

/**
 * Unit tests for Pillar N PR 1 (GAP-IJ-01..05): {@link ClientMediaCodec},
 * {@link Mc264CreativeVariants}, {@link Mc264ClientVoices}, {@link MarrowCustomRecipe}
 * {@code display_key} + {@code require_non_empty_tags} + {@code STREAM_CODEC},
 * {@link HostQueryCodec#OP_COMPONENT_INTERN_BLOOD}, and additive {@code MOVE_*} flags.
 */
public final class Mc264PillarNPr1Test {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class",
        "io/netty/handler/codec/EncoderException.class"
    };

    private static int checks;

    private Mc264PillarNPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarNPr1Test] FAIL: " + msg);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        checks++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("[Mc264PillarNPr1Test] FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264PillarNPr1Test.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    public static void main(String[] args) throws Exception {
        testCodecAndMoveFlags();
        testNamespaces();
        testCreativeVariantsUnboundGuardBytecode();
        testVanillaCatalogCreativeTabIsolationBytecode();
        testCustomRecipeUnboundTagGuardBytecode();
        testSyncComponentInternBlood();
        if (hasBootstrapRuntimeDeps()) {
            BootstrapRunner.run();
            testShrinkPattern();
            testClientVoicesPool();
        } else {
            System.out.println("[Mc264PillarNPr1Test] NOTE: skipped Bootstrap-dependent checks (compile-only CP)");
        }
        System.out.println("[Mc264PillarNPr1Test] PASS (" + checks + " checks)");
    }

    private static void testCodecAndMoveFlags() {
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_CREATIVE_TAB_SET_STACKS), "600 is client sync op");
        check(ClientMediaCodec.isClientSyncOp(ClientMediaCodec.SYNC_OP_CLIENT_MEDIA_CLEAR_SLOT), "603 is client sync op");
        check(!ClientMediaCodec.isClientSyncOp(599), "599 outside");
        check(ClientMediaCodec.isClientSyncOp(611), "611 is client sync op");
        check(!ClientMediaCodec.isClientSyncOp(612), "612 unassigned");

        check(ClientMediaCodec.isValidStackFlags(0), "stack flags 0");
        check(ClientMediaCodec.isValidStackFlags(ClientMediaCodec.CREATIVE_TAB_STACK_PARENT_ONLY), "parent only");
        check(ClientMediaCodec.isValidStackFlags(ClientMediaCodec.CREATIVE_TAB_STACK_SEARCH_ONLY), "search only");
        check(!ClientMediaCodec.isValidStackFlags(3), "both parent+search rejected");
        check(!ClientMediaCodec.isValidStackFlags(4), "unknown stack flag rejected");

        check(!ClientMediaCodec.isValidLocalVelFlags(0), "vel flags 0 rejected");
        check(ClientMediaCodec.isValidLocalVelFlags(ClientMediaCodec.LOCAL_VEL_SET), "vel SET");
        check(ClientMediaCodec.isValidLocalVelFlags(ClientMediaCodec.LOCAL_VEL_ADD | ClientMediaCodec.LOCAL_VEL_STOP_FALL_FLYING), "vel ADD+STOP");
        check(!ClientMediaCodec.isValidLocalVelFlags(ClientMediaCodec.LOCAL_VEL_SET | ClientMediaCodec.LOCAL_VEL_ADD), "vel SET+ADD rejected");
        check(!ClientMediaCodec.isValidLocalVelFlags(1 << 4), "vel unknown flag rejected");
        checkEq(3.9d, ClientMediaCodec.clampVelocity(100.0d), "clamp +");
        checkEq(-3.9d, ClientMediaCodec.clampVelocity(-100.0d), "clamp -");
        checkEq(0.5d, ClientMediaCodec.clampVelocity(0.5d), "clamp mid");

        checkEq(1 << 6, Mc264Adapter.MOVE_RESET_FLY_TICKS, "MOVE_RESET_FLY_TICKS bit 6");
        checkEq(1 << 7, Mc264Adapter.MOVE_STOP_FALL_FLYING, "MOVE_STOP_FALL_FLYING bit 7");
        checkEq(1 << 8, Mc264Adapter.MOVE_NO_SYNC_VELOCITY, "MOVE_NO_SYNC_VELOCITY bit 8");
        checkEq(38, HostQueryCodec.OP_COMPONENT_INTERN_BLOOD, "OP_COMPONENT_INTERN_BLOOD = 38");
    }

    private static void testNamespaces() {
        byte[] raw = "tinkersconstruct\0tconstruct\0minecraft\0marrow\0".getBytes(StandardCharsets.UTF_8);
        Set<String> parsed = Mc264CreativeVariants.parseNamespaces(raw, 0, raw.length);
        checkEq(2, parsed.size(), "parsed namespaces strips minecraft/marrow");
        check(Mc264CreativeVariants.isNamespaceAllowed("tinkersconstruct", parsed), "mod_id allowed");
        check(Mc264CreativeVariants.isNamespaceAllowed("tconstruct", parsed), "extra MCAT ns allowed");
        check(!Mc264CreativeVariants.isNamespaceAllowed("minecraft", parsed), "minecraft denied");
        check(!Mc264CreativeVariants.isNamespaceAllowed("marrow", parsed), "marrow denied");
        check(!Mc264CreativeVariants.isNamespaceAllowed("other", parsed), "other mod ns denied");
    }

    /** Runs on compile-only CP as well as full runtime CP to guard issue #791 wiring. */
    private static void testCreativeVariantsUnboundGuardBytecode() throws Exception {
        check(!Mc264CreativeVariants.areItemComponentsBound(null), "null item components not bound");
        Set<String> guardInv = methodInvokes(
            "com/marrow/mc264/Mc264CreativeVariants.class", "areItemComponentsBound");
        check(guardInv.contains("net/minecraft/core/Holder$Reference.isBound"),
            "areItemComponentsBound checks Holder.Reference.isBound");
        check(guardInv.contains("net/minecraft/core/Holder$Reference.areComponentsBound"),
            "areItemComponentsBound checks Holder.Reference.areComponentsBound");
        Set<String> snapInv = methodInvokes(
            "com/marrow/mc264/Mc264CreativeVariants.class", "snapshotEntry");
        check(snapInv.contains("com/marrow/mc264/Mc264CreativeVariants.areItemComponentsBound"),
            "snapshotEntry guards on areItemComponentsBound");
        Set<String> resolveInv = methodInvokes(
            "com/marrow/mc264/Mc264CreativeVariants$StackEntry.class", "resolve");
        check(resolveInv.contains("com/marrow/mc264/Mc264CreativeVariants.areItemComponentsBound"),
            "StackEntry.resolve guards on areItemComponentsBound");
    }

    /**
     * Runs on compile-only CP as well as full runtime CP to guard issue #958: integrated
     * {@code Server thread} {@code VCAT} builds never touch live {@code CreativeModeTab} display
     * sets or {@code CreativeModeTabs}, {@code Mc264VanillaCatalog} stays common-safe with zero
     * reflection, and {@code Mc264Adapter.publishVcatOrdered} prevents stale-snapshot overwrites.
     */
    private static void testVanillaCatalogCreativeTabIsolationBytecode() throws Exception {
        String vcatRes = "com/marrow/mc264/Mc264VanillaCatalog.class";
        byte[] vcatBytes;
        try (InputStream is = Mc264PillarNPr1Test.class.getClassLoader().getResourceAsStream(vcatRes)) {
            check(is != null, "Mc264VanillaCatalog.class present");
            vcatBytes = is.readAllBytes();
        }
        ClassModel vcatCm = ClassFile.of().parse(vcatBytes);
        List<String> reflectCalls = new ArrayList<>();
        List<String> clientRefs = new ArrayList<>();
        for (var entry : vcatCm.constantPool()) {
            if (entry instanceof ClassEntry ce) {
                String name = ce.asInternalName();
                if (name.startsWith("net/minecraft/client/")
                    || name.startsWith("com/mojang/blaze3d/")
                    || name.startsWith("com/mojang/renderpearl/")
                    || name.startsWith("com/mojang/realmsclient/")
                    || name.startsWith("org/lwjgl/")) {
                    clientRefs.add(name);
                }
            }
        }
        check(clientRefs.isEmpty(), "Mc264VanillaCatalog has zero client-only refs (found " + clientRefs + ")");

        Set<String> fromSnapRefs = new HashSet<>();
        Set<String> buildMapRefs = new HashSet<>();
        Set<String> buildServerInv = new HashSet<>();
        Set<String> captureInv = new HashSet<>();
        Set<String> captureLambdaInv = new HashSet<>();
        for (MethodModel mm : vcatCm.methods()) {
            String mname = mm.methodName().stringValue();
            String mdesc = mm.methodType().stringValue();
            mm.code().ifPresent(code -> {
                for (CodeElement el : code) {
                    if (el instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        String ref = owner + "." + name;
                        if (owner.startsWith("java/lang/reflect/")
                            || ("java/lang/Class".equals(owner) && name.startsWith("getDeclared"))) {
                            reflectCalls.add(ref);
                        }
                        if ("buildVcatFromSnapshot".equals(mname)) {
                            fromSnapRefs.add(ref);
                        } else if ("buildVcat".equals(mname) && "(Ljava/util/Map;)[B".equals(mdesc)) {
                            buildMapRefs.add(ref);
                        } else if ("buildServerVcat".equals(mname)) {
                            buildServerInv.add(ref);
                        } else if ("captureCreativeTabSnapshot".equals(mname)) {
                            captureInv.add(ref);
                        } else if (mname.startsWith("lambda$captureCreativeTabSnapshot$")) {
                            captureLambdaInv.add(ref);
                        }
                    } else if (el instanceof FieldInstruction fi) {
                        String ref = fi.owner().asInternalName() + "." + fi.name().stringValue();
                        if ("buildVcatFromSnapshot".equals(mname)) {
                            fromSnapRefs.add(ref);
                        } else if ("buildVcat".equals(mname) && "(Ljava/util/Map;)[B".equals(mdesc)) {
                            buildMapRefs.add(ref);
                        }
                    }
                }
            });
        }
        check(reflectCalls.isEmpty(), "Mc264VanillaCatalog uses zero reflection (found " + reflectCalls + ")");
        for (String forbidden : List.of(
            "net/minecraft/world/item/CreativeModeTab.getDisplayItems",
            "net/minecraft/world/item/CreativeModeTab.getSearchTabDisplayItems",
            "net/minecraft/world/item/CreativeModeTabs.tryRebuildTabContents",
            "net/minecraft/core/registries/BuiltInRegistries.CREATIVE_MODE_TAB",
            "com/marrow/mc264/Mc264VanillaCatalog.captureCreativeTabSnapshot",
            "com/marrow/mc264/Mc264VanillaCatalog.buildVcatWithSnapshot"
        )) {
            check(!fromSnapRefs.contains(forbidden), "buildVcatFromSnapshot avoids " + forbidden);
            check(!buildMapRefs.contains(forbidden), "buildVcat(Map) avoids " + forbidden);
        }
        check(fromSnapRefs.contains("com/marrow/mc264/Mc264VanillaCatalog.creativeTabSnapshot"),
            "buildVcatFromSnapshot reads volatile creativeTabSnapshot");
        check(fromSnapRefs.contains("com/marrow/mc264/Mc264VanillaCatalog.buildVcat"),
            "buildVcatFromSnapshot delegates to buildVcat(Map)");
        check(buildServerInv.contains("com/marrow/mc264/Mc264VanillaCatalog.buildVcatWithSnapshot")
                && buildServerInv.contains("com/marrow/mc264/Mc264VanillaCatalog.buildVcatFromSnapshot"),
            "buildServerVcat routes dedicated vs integrated server paths");
        check(captureInv.contains("java/util/Collections.unmodifiableMap"),
            "captureCreativeTabSnapshot wraps snapshot in Collections.unmodifiableMap");
        check(captureLambdaInv.contains("net/minecraft/world/item/CreativeModeTab.getDisplayItems"),
            "captureCreativeTabSnapshot scans CreativeModeTab.getDisplayItems on owner thread");

        Set<String> pubInv = methodInvokes(
            "com/marrow/mc264/Mc264Adapter.class", "publishVanillaCatalogAndRecipesIfNeeded");
        check(pubInv.contains("com/marrow/hostcore/HostCoreRuntime.isDedicatedServer"),
            "publishVanillaCatalogAndRecipesIfNeeded checks runtime.isDedicatedServer");
        check(pubInv.contains("net/minecraft/server/MinecraftServer.isDedicatedServer"),
            "publishVanillaCatalogAndRecipesIfNeeded checks srv.isDedicatedServer");
        check(pubInv.contains("net/minecraft/server/MinecraftServer.isSameThread"),
            "publishVanillaCatalogAndRecipesIfNeeded checks srv.isSameThread");
        check(pubInv.contains("com/marrow/mc264/Mc264VanillaCatalog.buildServerVcat"),
            "publishVanillaCatalogAndRecipesIfNeeded calls buildServerVcat");
        check(pubInv.contains("com/marrow/mc264/Mc264Adapter.publishServerVcat"),
            "publishVanillaCatalogAndRecipesIfNeeded calls publishServerVcat");
        check(pubInv.contains("com/marrow/mc264/Mc264Adapter.publishVanillaRecipesForManager"),
            "publishVanillaCatalogAndRecipesIfNeeded delegates MRC2 publish to publishVanillaRecipesForManager");
        check(pubInv.contains("com/marrow/hostcore/HostCoreRuntime.isInNativeDispatch"),
            "publishVanillaCatalogAndRecipesIfNeeded skips re-entrant native dispatch");
        check(pubInv.contains("com/marrow/hostcore/HostCoreRuntime.isInHostCall"),
            "publishVanillaCatalogAndRecipesIfNeeded skips re-entrant host call");
        check(!pubInv.contains("com/marrow/hostcore/HostCoreRuntime.publishVanillaRecipesMrc2"),
            "publishVanillaCatalogAndRecipesIfNeeded does not call boolean publishVanillaRecipesMrc2 directly");
        check(!pubInv.contains("com/marrow/mc264/Mc264VanillaCatalog.buildVcat"),
            "publishVanillaCatalogAndRecipesIfNeeded does not call buildVcat directly");
        check(!pubInv.contains("com/marrow/mc264/Mc264VanillaCatalog.buildVcatWithSnapshot"),
            "publishVanillaCatalogAndRecipesIfNeeded does not call buildVcatWithSnapshot directly");
        check(!pubInv.contains("com/marrow/mc264/Mc264VanillaCatalog.captureCreativeTabSnapshot"),
            "publishVanillaCatalogAndRecipesIfNeeded does not call captureCreativeTabSnapshot directly");
        check(!pubInv.contains("net/minecraft/world/item/CreativeModeTab.getDisplayItems"),
            "publishVanillaCatalogAndRecipesIfNeeded never reads CreativeModeTab.getDisplayItems");
        check(!pubInv.contains("net/minecraft/world/item/CreativeModeTabs.tryRebuildTabContents"),
            "publishVanillaCatalogAndRecipesIfNeeded never calls tryRebuildTabContents");

        Set<String> emiInv = methodInvokes("com/marrow/mc264/Mc264EmiMenu.class", "buildClientVcat");
        check(emiInv.contains("net/minecraft/client/Minecraft.isSameThread"),
            "Mc264EmiMenu.buildClientVcat guards on Minecraft.isSameThread");
        check(emiInv.contains("com/marrow/mc264/Mc264VanillaCatalog.buildVcatWithSnapshot"),
            "Mc264EmiMenu.buildClientVcat captures snapshot via buildVcatWithSnapshot");
        check(emiInv.contains("com/marrow/mc264/Mc264EmiMenu.finishCreativeTabRebuild"),
            "Mc264EmiMenu.buildClientVcat calls finishCreativeTabRebuild (#1153)");
        check(emiInv.contains("com/marrow/mc264/Mc264EmiMenu.searchTreesOf"),
            "Mc264EmiMenu.buildClientVcat passes searchTreesOf (#1153)");

        Set<String> snapInv = methodInvokes("com/marrow/mc264/Mc264EmiMenu.class", "getOrBuildTabSnapshot");
        check(snapInv.contains("com/marrow/mc264/Mc264EmiMenu.finishCreativeTabRebuild"),
            "Mc264EmiMenu.getOrBuildTabSnapshot calls finishCreativeTabRebuild (#1153)");
        Set<String> orderInv = methodInvokes("com/marrow/mc264/Mc264ClientMenuEx.class", "ensureCreativeOrder");
        check(orderInv.contains("com/marrow/mc264/Mc264EmiMenu.finishCreativeTabRebuild"),
            "Mc264ClientMenuEx.ensureCreativeOrder calls finishCreativeTabRebuild (#1153)");
        Set<String> syncInv = methodInvokes("com/marrow/mc264/Mc264EmiMenu.class", "syncCreativeSearchTrees");
        check(syncInv.contains("java/util/List.copyOf"),
            "syncCreativeSearchTrees snapshots searchTab display items via List.copyOf");
        check(syncInv.contains("net/minecraft/client/multiplayer/SessionSearchTrees.updateCreativeTooltips"),
            "syncCreativeSearchTrees updates creative tooltip/name search tree");
        check(syncInv.contains("net/minecraft/client/multiplayer/SessionSearchTrees.updateCreativeTags"),
            "syncCreativeSearchTrees updates creative tag search tree");
        Set<String> finishInv = methodInvokes("com/marrow/mc264/Mc264EmiMenu.class", "finishCreativeTabRebuild");
        check(finishInv.contains("com/marrow/mc264/Mc264EmiMenu.syncCreativeSearchTrees"),
            "finishCreativeTabRebuild delegates to syncCreativeSearchTrees");
        check(finishInv.contains("com/marrow/bridge/MarrowCreativeReset.resetTabsCache"),
            "finishCreativeTabRebuild clears CACHED_PARAMETERS on failure or missing searchTrees");
        Set<String> tagsInv = methodInvokes("com/marrow/mc264/Mc264Adapter.class", "onClientTagsUpdated");
        check(tagsInv.contains("com/marrow/mc264/Mc264EmiMenu.invalidateSearchTreeSync"),
            "onClientTagsUpdated invalidates search-tree sync dedup key (#1153)");

        // Guard across every compiled com.marrow.mc264 class: no caller may warm
        // CreativeModeTabs.CACHED_PARAMETERS without also calling finishCreativeTabRebuild.
        checkAllCreativeTabRebuildCallersSyncSearchTrees();

        // Null-safe and failure-path checks (no Bootstrap needed).
        check(Mc264EmiMenu.searchTreesOf(null) == null, "searchTreesOf(null) returns null");
        check(!Mc264EmiMenu.syncCreativeSearchTrees(null, null), "syncCreativeSearchTrees(null, null) returns false");
        long resetEp0 = MarrowCreativeReset.tabsResetEpoch();
        Mc264EmiMenu.finishCreativeTabRebuild(null, null, false, null, false, false, resetEp0);
        checkEq(resetEp0, MarrowCreativeReset.tabsResetEpoch(), "!rebuilt && !hasOp does not reset tabs cache");
        Mc264EmiMenu.finishCreativeTabRebuild(null, null, false, null, false, true, resetEp0);
        checkEq(resetEp0 + 1L, MarrowCreativeReset.tabsResetEpoch(), "rebuildFailed resets tabs cache");
        Mc264EmiMenu.finishCreativeTabRebuild(null, null, true, null, true, false, resetEp0 + 1L);
        checkEq(resetEp0 + 2L, MarrowCreativeReset.tabsResetEpoch(), "rebuilt with null searchTrees resets tabs cache");
        Mc264EmiMenu.reset();

        // Snapshot clear monotonicity and publishVcatOrdered watermark/epoch checks (no Bootstrap needed).
        var s0 = Mc264VanillaCatalog.currentCreativeTabSnapshot();
        var s1 = Mc264VanillaCatalog.clearCreativeTabSnapshot();
        var s2 = Mc264VanillaCatalog.clearCreativeTabSnapshot();
        check(s1.seq() > s0.seq() && s2.seq() > s1.seq(), "clearCreativeTabSnapshot strictly increments seq");
        check(s2.tabByItem().isEmpty(), "cleared snapshot is empty");
        check(Mc264EmiMenu.buildClientVcat(null) == null, "buildClientVcat(null) returns null");

        Path tmp = Files.createTempDirectory("marrow-pn1-vcat-order-");
        HostCoreRuntime rt = new HostCoreRuntime(
            NativeBackend.create(), tmp, HostAbi.MC_26_4_1, false, false, true);
        Mc264Adapter ad = new Mc264Adapter(rt);
        try {
            AtomicReference<byte[]> lastPublished = new AtomicReference<>();
            AtomicInteger sinkCalls = new AtomicInteger();
            java.util.function.Predicate<byte[]> sink = b -> {
                sinkCalls.incrementAndGet();
                lastPublished.set(b);
                return true;
            };
            byte[] emptyPayload = new byte[] { 1 };
            byte[] fullPayload = new byte[] { 2, 2 };
            byte[] reloadPayload = new byte[] { 3, 3, 3 };
            var staleBuild = new Mc264VanillaCatalog.VcatBuild(
                emptyPayload, new Mc264VanillaCatalog.TabSnapshot(10L, Map.of()));
            var clientBuild = new Mc264VanillaCatalog.VcatBuild(
                fullPayload, new Mc264VanillaCatalog.TabSnapshot(11L, Map.of()));
            var sameSeqReload = new Mc264VanillaCatalog.VcatBuild(
                reloadPayload, new Mc264VanillaCatalog.TabSnapshot(11L, Map.of()));

            // Render finishes first -> stale Server build is superseded and must not overwrite.
            long ep0 = ad.currentVcatResetEpoch();
            check(!ad.publishVcatOrdered(null, ep0, false, sink), "null build rejected");
            check(ad.publishVcatOrdered(clientBuild, ep0, true, sink), "client build accepted");
            check(ad.isClientVcatPublished(), "clientVcatPublished set after client publish");
            check(lastPublished.get() == fullPayload && sinkCalls.get() == 1, "client payload written once");
            check(ad.publishVcatOrdered(staleBuild, ep0, false, sink), "stale server build reports superseded=true");
            check(lastPublished.get() == fullPayload && sinkCalls.get() == 1,
                "stale server build does not overwrite newer client VCAT");
            check(ad.publishVcatOrdered(sameSeqReload, ep0, false, sink), "same-seq server reload accepted");
            check(lastPublished.get() == reloadPayload && sinkCalls.get() == 2, "same-seq reload updates payload");

            // Reset rejects in-flight builds from the previous epoch and allows Server-then-Render.
            ad.resetVcatPublishState();
            long ep1 = ad.currentVcatResetEpoch();
            check(ep1 > ep0 && !ad.isClientVcatPublished(), "reset bumps epoch and clears clientVcatPublished");
            check(!ad.publishVcatOrdered(clientBuild, ep0, true, sink), "stale-epoch client build rejected");
            check(!ad.publishVcatOrdered(staleBuild, ep0, false, sink), "stale-epoch server build rejected");
            checkEq(2, sinkCalls.get(), "stale-epoch builds never invoke sink");

            // Sink failure does not advance watermark or mark clientVcatPublished.
            check(!ad.publishVcatOrdered(clientBuild, ep1, true, b -> false), "sink failure returns false");
            check(!ad.isClientVcatPublished(), "sink failure leaves clientVcatPublished false");

            // Server finishes first -> Render overwrites with newer snapshot.
            check(ad.publishVcatOrdered(staleBuild, ep1, false, sink), "initial server build accepted");
            check(!ad.isClientVcatPublished(), "server build does not mark clientVcatPublished");
            check(lastPublished.get() == emptyPayload, "initial server payload written");
            check(ad.publishVcatOrdered(clientBuild, ep1, true, sink), "newer client build accepted");
            check(ad.isClientVcatPublished(), "clientVcatPublished true after upgrade");
            check(lastPublished.get() == fullPayload, "newer client payload replaces initial server payload");

            // Concurrent publishVcatOrdered race: highest seq always wins regardless of interleaving.
            ad.resetVcatPublishState();
            long ep2 = ad.currentVcatResetEpoch();
            AtomicInteger maxSeenSeq = new AtomicInteger(-1);
            AtomicReference<Throwable> raceErr = new AtomicReference<>();
            int workers = 4;
            int rounds = 200;
            CountDownLatch start = new CountDownLatch(1);
            CountDownLatch done = new CountDownLatch(workers);
            for (int w = 0; w < workers; w++) {
                final int wid = w;
                Thread t = new Thread(() -> {
                    try {
                        start.await();
                        for (int r = 0; r < rounds; r++) {
                            int seq = (wid == 0) ? r : (rounds - 1 - r);
                            byte[] tag = new byte[] { (byte) seq, (byte) (seq >>> 8) };
                            var b = new Mc264VanillaCatalog.VcatBuild(
                                tag, new Mc264VanillaCatalog.TabSnapshot(seq, Map.of()));
                            ad.publishVcatOrdered(b, ep2, wid == 0, bytes -> {
                                int cur = (bytes[0] & 0xFF) | ((bytes[1] & 0xFF) << 8);
                                int prev = maxSeenSeq.getAndSet(cur);
                                if (cur < prev) {
                                    throw new AssertionError("VCAT seq regressed: " + prev + " -> " + cur);
                                }
                                return true;
                            });
                        }
                    } catch (Throwable ex) {
                        raceErr.compareAndSet(null, ex);
                    } finally {
                        done.countDown();
                    }
                }, "marrow-vcat-order-" + wid);
                t.start();
            }
            start.countDown();
            check(done.await(15, TimeUnit.SECONDS), "concurrent publishVcatOrdered finished in time");
            check(raceErr.get() == null, "concurrent publishVcatOrdered never regressed: " + raceErr.get());
            checkEq(rounds - 1, maxSeenSeq.get(), "highest seq won concurrent publishVcatOrdered");

            // Issue #998: latch permanent MRC2 rejections once per RecipeManager generation while
            // retrying transient RETRY (e.g. RT_ERR_REENTRANT / unbound) and null builds.
            java.util.function.ToLongFunction<String> diagCount = code -> {
                long total = 0L;
                for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                    if (code.equals(e.code())) {
                        total += 1L + e.suppressed();
                    }
                }
                return total;
            };

            // 1. Oversized MRC2 (> MAX_VANILLA_RECIPES_MRC2_BYTES) is rejected once and latched.
            Object rmOversized = new Object();
            AtomicInteger builds = new AtomicInteger();
            byte[] oversized = new byte[HostCoreRuntime.MAX_VANILLA_RECIPES_MRC2_BYTES + 1];
            long tooLargeBefore = diagCount.applyAsLong("VANILLA_RECIPES_TOO_LARGE");
            long skippedBefore = diagCount.applyAsLong("VANILLA_RECIPES_SKIPPED");
            checkEq(
                HostCoreRuntime.Mrc2PublishResult.REJECTED,
                ad.publishVanillaRecipesForManager(rmOversized, 128, () -> {
                    builds.incrementAndGet();
                    return oversized;
                }, rt::publishVanillaRecipesMrc2Status),
                "i998: oversized MRC2 returns REJECTED"
            );
            checkEq(
                null,
                ad.publishVanillaRecipesForManager(rmOversized, 128, () -> {
                    builds.incrementAndGet();
                    return oversized;
                }, rt::publishVanillaRecipesMrc2Status),
                "i998: second tick with same oversized RecipeManager is skipped"
            );
            checkEq(1, builds.get(), "i998: oversized MRC2 built only once");
            checkEq(tooLargeBefore + 1L, diagCount.applyAsLong("VANILLA_RECIPES_TOO_LARGE"),
                "i998: VANILLA_RECIPES_TOO_LARGE emitted once");
            checkEq(skippedBefore + 1L, diagCount.applyAsLong("VANILLA_RECIPES_SKIPPED"),
                "i998: VANILLA_RECIPES_SKIPPED emitted once");

            // 2. Empty byte[0] sentinel (encodeCompactMrcp2 > 64 MiB) is rejected once and latched.
            Object rmEmpty = new Object();
            builds.set(0);
            checkEq(
                HostCoreRuntime.Mrc2PublishResult.REJECTED,
                ad.publishVanillaRecipesForManager(rmEmpty, 128, () -> {
                    builds.incrementAndGet();
                    return new byte[0];
                }, rt::publishVanillaRecipesMrc2Status),
                "i998: empty encoder-cap sentinel returns REJECTED"
            );
            checkEq(
                null,
                ad.publishVanillaRecipesForManager(rmEmpty, 128, () -> {
                    builds.incrementAndGet();
                    return new byte[0];
                }, rt::publishVanillaRecipesMrc2Status),
                "i998: empty sentinel stays latched for same RecipeManager"
            );
            checkEq(1, builds.get(), "i998: empty sentinel built only once");

            // 3. Non-reentrant native rejection is latched once for that RecipeManager.
            Object rmRefused = new Object();
            builds.set(0);
            AtomicInteger pubCalls = new AtomicInteger();
            checkEq(
                HostCoreRuntime.Mrc2PublishResult.REJECTED,
                ad.publishVanillaRecipesForManager(rmRefused, 128, () -> {
                    builds.incrementAndGet();
                    return new byte[72];
                }, b -> {
                    pubCalls.incrementAndGet();
                    return HostCoreRuntime.Mrc2PublishResult.REJECTED;
                }),
                "i998: native REJECTED propagated"
            );
            checkEq(
                null,
                ad.publishVanillaRecipesForManager(rmRefused, 128, () -> {
                    builds.incrementAndGet();
                    return new byte[72];
                }, b -> {
                    pubCalls.incrementAndGet();
                    return HostCoreRuntime.Mrc2PublishResult.PUBLISHED;
                }),
                "i998: native REJECTED stays latched until reload"
            );
            checkEq(1, builds.get(), "i998: refused RecipeManager built once");
            checkEq(1, pubCalls.get(), "i998: refused RecipeManager published once");

            // 4. Reload (new RecipeManager) after REJECTED retries; null build and transient RETRY
            //    (e.g. RT_ERR_REENTRANT) stay unlatched until PUBLISHED.
            Object rmReloaded = new Object();
            builds.set(0);
            pubCalls.set(0);
            long okBefore = diagCount.applyAsLong("VANILLA_CATALOG_OK");
            checkEq(
                HostCoreRuntime.Mrc2PublishResult.RETRY,
                ad.publishVanillaRecipesForManager(rmReloaded, 256, () -> {
                    builds.incrementAndGet();
                    return null;
                }, b -> {
                    pubCalls.incrementAndGet();
                    return HostCoreRuntime.Mrc2PublishResult.PUBLISHED;
                }),
                "i998: null build returns RETRY without latching"
            );
            checkEq(0, pubCalls.get(), "i998: null build does not invoke publisher");
            checkEq(
                HostCoreRuntime.Mrc2PublishResult.RETRY,
                ad.publishVanillaRecipesForManager(rmReloaded, 256, () -> {
                    builds.incrementAndGet();
                    return new byte[72];
                }, b -> {
                    pubCalls.incrementAndGet();
                    return HostCoreRuntime.Mrc2PublishResult.RETRY;
                }),
                "i998: transient RETRY does not latch"
            );
            checkEq(
                HostCoreRuntime.Mrc2PublishResult.PUBLISHED,
                ad.publishVanillaRecipesForManager(rmReloaded, 256, () -> {
                    builds.incrementAndGet();
                    return new byte[72];
                }, b -> {
                    pubCalls.incrementAndGet();
                    return HostCoreRuntime.Mrc2PublishResult.PUBLISHED;
                }),
                "i998: subsequent tick succeeds after RETRY"
            );
            checkEq(
                null,
                ad.publishVanillaRecipesForManager(rmReloaded, 256, () -> {
                    builds.incrementAndGet();
                    return new byte[72];
                }, b -> {
                    pubCalls.incrementAndGet();
                    return HostCoreRuntime.Mrc2PublishResult.PUBLISHED;
                }),
                "i998: PUBLISHED stays latched for same RecipeManager"
            );
            checkEq(3, builds.get(), "i998: built on null, RETRY, and PUBLISHED only");
            checkEq(2, pubCalls.get(), "i998: publisher invoked on RETRY and PUBLISHED only");
            checkEq(okBefore + 1L, diagCount.applyAsLong("VANILLA_CATALOG_OK"),
                "i998: VANILLA_CATALOG_OK emitted once");

            // 5. resetRecipesPublishState clears latch (e.g. /reload with same reference or stop).
            ad.resetRecipesPublishState();
            checkEq(
                HostCoreRuntime.Mrc2PublishResult.PUBLISHED,
                ad.publishVanillaRecipesForManager(rmReloaded, 256, () -> {
                    builds.incrementAndGet();
                    return new byte[72];
                }, b -> HostCoreRuntime.Mrc2PublishResult.PUBLISHED),
                "i998: resetRecipesPublishState allows republish"
            );
            checkEq(4, builds.get(), "i998: rebuilt once after resetRecipesPublishState");
        } finally {
            ad.resetRecipesPublishState();
            ad.resetVcatPublishState();
            rt.shutdown();
            Files.deleteIfExists(tmp);
        }
    }

    /** Runs on compile-only CP as well as full runtime CP to guard issue #867 wiring and zero reflection. */
    private static void testCustomRecipeUnboundTagGuardBytecode() throws Exception {
        String mcr = "com/marrow/mc264/MarrowCustomRecipe.class";
        Set<String> disabledInv = methodInvokes(mcr, "isDisabledByEmptyTag");
        check(!disabledInv.contains("net/minecraft/world/item/crafting/Ingredient.isEmpty"),
            "isDisabledByEmptyTag does not call Ingredient.isEmpty directly");
        check(disabledInv.contains("com/marrow/mc264/MarrowCustomRecipe.isHolderSetBoundAndEmpty"),
            "isDisabledByEmptyTag delegates to isHolderSetBoundAndEmpty");

        Set<String> boundEmptyInv = methodInvokes(mcr, "isHolderSetBoundAndEmpty");
        check(boundEmptyInv.contains("net/minecraft/core/HolderSet$Named.isBound"),
            "isHolderSetBoundAndEmpty checks HolderSet.Named.isBound before size()");

        Set<String> hsInv = methodInvokes(mcr, "ingredientHolderSet");
        check(hsInv.contains("net/minecraft/world/item/crafting/Ingredient.display"),
            "ingredientHolderSet uses Ingredient.display()");
        check(hsInv.contains("net/minecraft/world/item/crafting/display/SlotDisplay$TagSlotDisplay.tag"),
            "ingredientHolderSet reads SlotDisplay.TagSlotDisplay.tag()");

        Set<String> placeInv = methodInvokes(mcr, "placementInfo");
        check(placeInv.contains("com/marrow/mc264/MarrowCustomRecipe.hasUnboundTag"),
            "placementInfo guards on hasUnboundTag before createFromOptionals");

        Set<String> ingDisplayInv = methodInvokes("net/minecraft/world/item/crafting/Ingredient.class", "display");
        check(ingDisplayInv.contains("net/minecraft/world/item/crafting/display/SlotDisplay$TagSlotDisplay.<init>"),
            "26.4.1 Ingredient.display() wraps backing HolderSet in TagSlotDisplay");

        Set<String> craftOpsInv = methodInvokes("com/marrow/mc264/Mc264CraftBlockOps.class", "hcMatchCrafting");
        check(craftOpsInv.contains("com/marrow/mc264/Mc264CraftBlockOps.writeCustomRecipeHashes"),
            "Mc264CraftBlockOps.hcMatchCrafting delegates custom hash collection to writeCustomRecipeHashes");
        Set<String> writeHashesInv = methodInvokes("com/marrow/mc264/Mc264CraftBlockOps.class", "writeCustomRecipeHashes");
        check(writeHashesInv.contains("com/marrow/mc264/MarrowCustomRecipe.isInactiveForCrafting"),
            "Mc264CraftBlockOps.writeCustomRecipeHashes skips inactive custom recipes");
        check(writeHashesInv.contains("com/marrow/mc264/Mc264CraftBlockOps.finishUnmatchedCustomReply"),
            "Mc264CraftBlockOps.writeCustomRecipeHashes writes 16-byte header via finishUnmatchedCustomReply");
        try (InputStream cboIs = Mc264PillarNPr1Test.class.getClassLoader()
            .getResourceAsStream("com/marrow/mc264/Mc264CraftBlockOps.class")) {
            check(cboIs != null, "Mc264CraftBlockOps.class present");
            ClassModel cboCm = ClassFile.of().parse(cboIs.readAllBytes());
            List<String> cboReflect = new ArrayList<>();
            for (MethodModel mm : cboCm.methods()) {
                mm.code().ifPresent(code -> {
                    for (CodeElement el : code) {
                        if (el instanceof InvokeInstruction inv) {
                            String owner = inv.owner().asInternalName();
                            String name = inv.name().stringValue();
                            if (owner.startsWith("java/lang/reflect/")
                                || ("java/lang/Class".equals(owner) && name.startsWith("getDeclared"))) {
                                cboReflect.add(owner + "." + name);
                            }
                        }
                    }
                });
            }
            check(cboReflect.isEmpty(), "Mc264CraftBlockOps uses zero reflection (found " + cboReflect + ")");
        }

        byte[] bytes;
        try (InputStream is = Mc264PillarNPr1Test.class.getClassLoader().getResourceAsStream(mcr)) {
            check(is != null, "MarrowCustomRecipe.class present");
            bytes = is.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        List<String> reflectCalls = new ArrayList<>();
        for (MethodModel mm : cm.methods()) {
            mm.code().ifPresent(code -> {
                for (CodeElement el : code) {
                    if (el instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (owner.startsWith("java/lang/reflect/")
                            || ("java/lang/Class".equals(owner) && name.startsWith("getDeclared"))) {
                            reflectCalls.add(owner + "." + name);
                        }
                    }
                }
            });
        }
        check(reflectCalls.isEmpty(), "MarrowCustomRecipe uses zero reflection (found " + reflectCalls + ")");

        // Issue #945: MarrowRecipeConditions guards unbound HolderSet.Named and uses zero reflection.
        String mrc = "com/marrow/mc264/MarrowRecipeConditions.class";
        Set<String> mrcNonEmptyInv = methodInvokes(mrc, "isItemTagNonEmpty");
        check(mrcNonEmptyInv.contains("net/minecraft/core/HolderSet$Named.isBound"),
            "MarrowRecipeConditions.isItemTagNonEmpty checks HolderSet.Named.isBound");
        byte[] mrcBytes;
        try (InputStream is = Mc264PillarNPr1Test.class.getClassLoader().getResourceAsStream(mrc)) {
            check(is != null, "MarrowRecipeConditions.class present");
            mrcBytes = is.readAllBytes();
        }
        ClassModel mrcModel = ClassFile.of().parse(mrcBytes);
        List<String> mrcReflect = new ArrayList<>();
        for (MethodModel mm : mrcModel.methods()) {
            mm.code().ifPresent(code -> {
                for (CodeElement el : code) {
                    if (el instanceof InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (owner.startsWith("java/lang/reflect/")
                            || ("java/lang/Class".equals(owner) && name.startsWith("getDeclared"))) {
                            mrcReflect.add(owner + "." + name);
                        }
                    }
                }
            });
        }
        check(mrcReflect.isEmpty(), "MarrowRecipeConditions uses zero reflection (found " + mrcReflect + ")");
    }

    private static void checkAllCreativeTabRebuildCallersSyncSearchTrees() throws Exception {
        java.security.CodeSource cs = Mc264EmiMenu.class.getProtectionDomain().getCodeSource();
        check(cs != null && cs.getLocation() != null, "Mc264EmiMenu code source present");
        Path loc = Path.of(cs.getLocation().toURI());
        List<String> callers = new ArrayList<>();
        List<String> unsynced = new ArrayList<>();
        if (Files.isRegularFile(loc)) {
            try (java.util.jar.JarFile jf = new java.util.jar.JarFile(loc.toFile())) {
                var entries = jf.entries();
                while (entries.hasMoreElements()) {
                    var je = entries.nextElement();
                    String name = je.getName();
                    if (name.startsWith("com/marrow/mc264/") && name.endsWith(".class")) {
                        try (InputStream is = jf.getInputStream(je)) {
                            scanRebuildCallers(is.readAllBytes(), callers, unsynced);
                        }
                    }
                }
            }
        } else {
            Path pkg = loc.resolve("com").resolve("marrow").resolve("mc264");
            try (Stream<Path> walk = Files.walk(pkg)) {
                for (Path p : walk.filter(f -> f.toString().endsWith(".class")).toList()) {
                    scanRebuildCallers(Files.readAllBytes(p), callers, unsynced);
                }
            }
        }
        check(callers.size() >= 3, "found >= 3 tryRebuildTabContents callers (got " + callers + ")");
        check(unsynced.isEmpty(),
            "every tryRebuildTabContents caller calls finishCreativeTabRebuild (unsynced=" + unsynced + ")");
    }

    private static void scanRebuildCallers(byte[] bytes, List<String> callers, List<String> unsynced) {
        ClassModel cm = ClassFile.of().parse(bytes);
        String owner = cm.thisClass().asInternalName();
        for (MethodModel mm : cm.methods()) {
            String mn = mm.methodName().stringValue();
            if ("com/marrow/mc264/Mc264EmiMenu".equals(owner) && "finishCreativeTabRebuild".equals(mn)) {
                continue;
            }
            boolean[] flags = new boolean[2];
            mm.code().ifPresent(code -> {
                for (CodeElement el : code) {
                    if (el instanceof InvokeInstruction inv) {
                        String ref = inv.owner().asInternalName() + "." + inv.name().stringValue();
                        if ("net/minecraft/world/item/CreativeModeTabs.tryRebuildTabContents".equals(ref)) {
                            flags[0] = true;
                        } else if ("com/marrow/mc264/Mc264EmiMenu.finishCreativeTabRebuild".equals(ref)) {
                            flags[1] = true;
                        }
                    }
                }
            });
            if (flags[0]) {
                String id = owner + "." + mn;
                callers.add(id);
                if (!flags[1]) {
                    unsynced.add(id);
                }
            }
        }
    }

    private static Set<String> methodInvokes(String resource, String methodName) throws Exception {
        byte[] bytes;
        try (InputStream is = Mc264PillarNPr1Test.class.getClassLoader().getResourceAsStream(resource)) {
            check(is != null, "class resource present: " + resource);
            bytes = is.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        Set<String> out = new HashSet<>();
        for (MethodModel mm : cm.methods()) {
            if (!methodName.equals(mm.methodName().stringValue())) {
                continue;
            }
            mm.code().ifPresent(code -> {
                for (CodeElement el : code) {
                    if (el instanceof InvokeInstruction inv) {
                        out.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                    }
                }
            });
        }
        return out;
    }

    private static void internBloodPatch(HostCoreRuntime rt, int metaId, byte[] patch, String label) {
        byte[] req = new byte[4 + patch.length];
        ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN).putInt(0, metaId);
        System.arraycopy(patch, 0, req, 4, patch.length);
        byte[] out = new byte[1];
        checkEq(1L, rt.handleComponentInternBloodQuery(req, out), label + " intern rc=1");
        checkEq((byte) 1, out[0], label + " intern accepted");
    }

    private static byte[] encodeSetStacksSyncReq(
        int modSlot,
        long tabHash,
        long iconItemHash,
        int iconMetaId,
        int flags,
        String namespacesNul,
        long[] itemHashes,
        int[] metaIds,
        int[] stackFlags
    ) {
        byte[] ns = namespacesNul.getBytes(StandardCharsets.UTF_8);
        int count = itemHashes.length;
        byte[] req = new byte[ClientMediaCodec.CREATIVE_TAB_SYNC_HDR_BYTES
            + ns.length
            + count * ClientMediaCodec.CREATIVE_TAB_STACK_BYTES];
        ByteBuffer bb = ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(modSlot);
        bb.putLong(tabHash);
        bb.putLong(iconItemHash);
        bb.putInt(iconMetaId);
        bb.putInt(flags);
        bb.putInt(count);
        bb.putInt(ns.length);
        bb.put(ns);
        for (int i = 0; i < count; i++) {
            bb.putLong(itemHashes[i]);
            bb.putInt(metaIds[i]);
            bb.putInt(stackFlags[i]);
        }
        return req;
    }

    private static void deleteTree(Path root) throws Exception {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static void testShrinkPattern() {
        String[] shrunk = MarrowCustomRecipe.shrinkPattern(List.of("   ", " AB", "  C", "   "));
        check(Arrays.equals(new String[] { "AB", " C" }, shrunk), "shrinkPattern trims blank rows and cols");
        checkEq(0, MarrowCustomRecipe.shrinkPattern(List.of("  ", "  ")).length, "shrinkPattern all blank");
    }

    private static void testClientVoicesPool() {
        Mc264ClientVoices.reset();
        Set<Mc264ClientVoices.ModClientVoice> playing = new HashSet<>();
        AtomicInteger playCount = new AtomicInteger();
        AtomicInteger stopCount = new AtomicInteger();
        Mc264ClientVoices.VoiceSink sink = new Mc264ClientVoices.VoiceSink() {
            @Override
            public void play(Mc264ClientVoices.ModClientVoice voice) {
                playing.add(voice);
                playCount.incrementAndGet();
            }

            @Override
            public void stop(Mc264ClientVoices.ModClientVoice voice) {
                playing.remove(voice);
                stopCount.incrementAndGet();
            }

            @Override
            public boolean isActive(Mc264ClientVoices.ModClientVoice voice) {
                return playing.contains(voice) && !voice.isStopped();
            }
        };
        SoundEvent ev = SoundEvent.createVariableRangeEvent(Identifier.fromNamespaceAndPath("ironjetpacks", "jetpack"));

        // Start looping voice on slot 1, update it, verify slot 2 cannot stop it.
        check(Mc264ClientVoices.applyVoiceCommand(1, 7L, 0x11L, () -> ev, SoundSource.PLAYERS, 1.0f, 1.0f,
            HostAbi.SOUND_LOOP, 1.0, 64.0, 2.0, false, sink), "start loop");
        checkEq(1, Mc264ClientVoices.activeCountForSlot(1), "slot 1 count 1");
        check(Mc264ClientVoices.applyVoiceCommand(1, 7L, 0L, () -> ev, SoundSource.PLAYERS, 0.5f, 1.5f,
            HostAbi.SOUND_UPDATE, 3.0, 70.0, 4.0, false, sink), "update loop");
        checkEq(1, playCount.get(), "update does not restart voice");
        Mc264ClientVoices.ModClientVoice v1 = playing.iterator().next();
        checkEq(3.0d, v1.getX(), "updated x");
        checkEq(70.0d, v1.getY(), "updated y");

        // Slot 2 stop of same voiceId 7 leaves slot 1 untouched.
        check(Mc264ClientVoices.applyVoiceCommand(2, 7L, 0L, () -> ev, SoundSource.PLAYERS, 0f, 1f,
            HostAbi.SOUND_STOP, 0, 0, 0, false, sink), "slot 2 stop ok");
        checkEq(1, Mc264ClientVoices.activeCountForSlot(1), "slot 1 isolated from slot 2");
        check(!v1.isStopped(), "slot 1 voice still running");

        // Non-looping update (pingwheel GAP-PW-08b) and replace-without-overlap (clientsort).
        check(Mc264ClientVoices.applyVoiceCommand(2, 1L, 0x22L, () -> ev, SoundSource.UI, 1.0f, 1.0f,
            HostAbi.SOUND_UI_2D, 9.0, 9.0, 9.0, false, sink), "start ui2d one-shot");
        check(Mc264ClientVoices.applyVoiceCommand(2, 1L, 0x22L, () -> ev, SoundSource.UI, 0.8f, 1.2f,
            HostAbi.SOUND_UI_2D, 0, 0, 0, false, sink), "replace ui2d one-shot stops previous");
        checkEq(1, stopCount.get(), "replaced voice stopped");
        checkEq(1, Mc264ClientVoices.activeCountForSlot(2), "slot 2 still 1 voice");

        // Non-looping 3D voice can be modulated, and update of missing non-looping returns false.
        check(Mc264ClientVoices.applyVoiceCommand(2, 2L, 0x33L, () -> ev, SoundSource.PLAYERS, 1.0f, 1.0f,
            0, 5.0, 64.0, 5.0, false, sink), "start 3d one-shot");
        check(Mc264ClientVoices.applyVoiceCommand(2, 2L, 0L, () -> ev, SoundSource.PLAYERS, 0.7f, 1.0f,
            HostAbi.SOUND_UPDATE, 8.0, 64.0, 5.0, false, sink), "update 3d one-shot");
        check(!Mc264ClientVoices.applyVoiceCommand(2, 999L, 0L, () -> ev, SoundSource.PLAYERS, 0.7f, 1.0f,
            HostAbi.SOUND_UPDATE, 0, 0, 0, false, sink), "update missing returns false");

        // Pause stops looping and 3D voices, preserves UI 2D one-shot.
        Mc264ClientVoices.tickVoices(true, sink);
        checkEq(0, Mc264ClientVoices.activeCountForSlot(1), "pause stops looping voice");
        checkEq(1, Mc264ClientVoices.activeCountForSlot(2), "pause stops 3d one-shot, keeps ui2d");
        check(!Mc264ClientVoices.applyVoiceCommand(1, 7L, 0x11L, () -> ev, SoundSource.PLAYERS, 1f, 1f,
            HostAbi.SOUND_LOOP, 0, 0, 0, true, sink), "cannot start loop while paused");

        // 32-voice cap per slot + pruning finished voices + voiceId == 0 stop-all.
        for (long id = 1; id <= ClientMediaCodec.CLIENT_VOICE_MAX_PER_SLOT; id++) {
            check(Mc264ClientVoices.applyVoiceCommand(3, id, 0x11L, () -> ev, SoundSource.PLAYERS, 1f, 1f,
                HostAbi.SOUND_LOOP, 0, 0, 0, false, sink), "slot 3 start " + id);
        }
        check(!Mc264ClientVoices.applyVoiceCommand(3, 33L, 0x11L, () -> ev, SoundSource.PLAYERS, 1f, 1f,
            HostAbi.SOUND_LOOP, 0, 0, 0, false, sink), "slot 3 33rd voice rejected");
        check(Mc264ClientVoices.applyVoiceCommand(3, 0L, 0L, () -> ev, SoundSource.PLAYERS, 0f, 1f,
            HostAbi.SOUND_STOP, 0, 0, 0, false, sink), "slot 3 stop-all");
        checkEq(0, Mc264ClientVoices.activeCountForSlot(3), "slot 3 cleared");

        // Thread-safe clearSlot queues stops when no Minecraft instance exists.
        Mc264ClientVoices.clearSlot(2);
        checkEq(0, Mc264ClientVoices.activeCountForSlot(2), "clearSlot removes slot 2");
        check(Mc264ClientVoices.pendingStopCount() >= 1, "clearSlot queues deferred stop");
        Mc264ClientVoices.reset();
        checkEq(0, Mc264ClientVoices.pendingStopCount(), "reset clears pending stops");
    }

    private static void testSyncComponentInternBlood() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-pn1-ci-");
        HostCoreRuntime rt = new HostCoreRuntime(NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, false);
        try {
            byte[] patch = ComponentInternBridge.encodePatchChecked(
                List.of(ComponentInternBridge.ComponentEntry.present(
                    ComponentInternBridge.KEY_BAR,
                    new byte[] { 7, (byte) 0xFF, 0x00, 0x00, 0x00 }
                ))
            );
            check(patch != null && patch.length > 12, "encoded canonical MCP1 patch");
            int bloodId = 0x8000_1234;
            byte[] req = new byte[4 + patch.length];
            ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN).putInt(0, bloodId);
            System.arraycopy(patch, 0, req, 4, patch.length);
            byte[] out = new byte[1];
            checkEq(1L, rt.handleComponentInternBloodQuery(req, out), "sync intern rc=1");
            checkEq((byte) 1, out[0], "sync intern accepted");
            check(Arrays.equals(patch, rt.componentBridge().lookupBytes(bloodId)),
                "sync intern immediately visible in lookupBytes");

            // Reject JVM-range and META_ID_INVALID and corrupt payload.
            ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 42);
            checkEq(1L, rt.handleComponentInternBloodQuery(req, out), "jvm id rc=1");
            checkEq((byte) 0, out[0], "jvm id rejected");

            ByteBuffer.wrap(req).order(ByteOrder.LITTLE_ENDIAN).putInt(0, ComponentInternBridge.META_ID_INVALID);
            checkEq(1L, rt.handleComponentInternBloodQuery(req, out), "invalid id rc=1");
            checkEq((byte) 0, out[0], "invalid id rejected");

            byte[] bad = new byte[] { 1, 0, 0, (byte) 0x80, 9, 9, 9 };
            checkEq(1L, rt.handleComponentInternBloodQuery(bad, out), "corrupt rc=1");
            checkEq((byte) 0, out[0], "corrupt rejected");
        } finally {
            rt.shutdown();
            Files.deleteIfExists(tmp);
        }
    }

    private static final class BootstrapRunner {
        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            // 0. Issue #791: op=600 (Ui.creative_tab_set_stacks) on an early client tick before
            // DataComponentInitializers binds Holder.Reference.components must defer lazily with
            // zero NPE / HOST_SYNC_CALL_FAIL, survive the pre-world no-op disconnect in
            // Minecraft.doWorldLoad / ConnectScreen, and resolve once components bind.
            testEarlyCreativeTabBeforeAndAfterBind();

            RegistryAccess.Frozen regs = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
            HolderLookup.Provider lookup = regs;
            RegistryOps<JsonElement> jsonOps = RegistryOps.create(JsonOps.INSTANCE, lookup);

            // 1. Mc264CreativeVariants ordering, visibility flags, dynamic icon, ownership, clearSlot, reset.
            Mc264CreativeVariants.reset();
            CreativeModeTab tab = CreativeModeTab.builder(CreativeModeTab.Row.TOP, 7)
                .title(Component.literal("Test Tab"))
                .icon(() -> new ItemStack(Items.STICK))
                .build();
            ItemStack red = new ItemStack(Items.LEATHER_CHESTPLATE);
            red.set(DataComponents.DYED_COLOR, new DyedItemColor(0xFF0000));
            ItemStack blue = new ItemStack(Items.LEATHER_CHESTPLATE);
            blue.set(DataComponents.DYED_COLOR, new DyedItemColor(0x0000FF));
            ItemStack green = new ItemStack(Items.LEATHER_CHESTPLATE);
            green.set(DataComponents.DYED_COLOR, new DyedItemColor(0x00FF00));

            long epochBefore = MarrowCreativeReset.tabsResetEpoch();
            var iconEntry = new Mc264CreativeVariants.StackEntry(Items.LEATHER_CHESTPLATE, 1L, 0, null, 0, red.copy());
            var entries = List.of(
                new Mc264CreativeVariants.StackEntry(Items.LEATHER_CHESTPLATE, 1L, 0, null, 0, blue.copy()),
                new Mc264CreativeVariants.StackEntry(Items.LEATHER_CHESTPLATE, 1L, 0, null, 0, blue.copy()), // dup
                new Mc264CreativeVariants.StackEntry(Items.LEATHER_CHESTPLATE, 1L, 0, null,
                    ClientMediaCodec.CREATIVE_TAB_STACK_PARENT_ONLY, red.copy()),
                new Mc264CreativeVariants.StackEntry(Items.LEATHER_CHESTPLATE, 1L, 0, null,
                    ClientMediaCodec.CREATIVE_TAB_STACK_SEARCH_ONLY, green.copy())
            );
            check(Mc264CreativeVariants.installOverride(tab,
                new Mc264CreativeVariants.TabOverride(4, 0x99L, true, iconEntry, entries)), "install override");
            check(MarrowCreativeReset.tabsResetEpoch() > epochBefore, "install bumps tabsResetEpoch");
            check(!Mc264CreativeVariants.installOverride(tab,
                new Mc264CreativeVariants.TabOverride(5, 0x99L, true, null, List.of())), "other slot cannot hijack");
            check(Mc264CreativeVariants.shouldReplaceBase(tab), "shouldReplaceBase true");
            ItemStack ovIcon = Mc264CreativeVariants.overrideIconItem(tab);
            check(ovIcon != null && ovIcon.get(DataComponents.DYED_COLOR).rgb() == 0xFF0000, "dynamic icon tinted red");

            Set<ItemStack> display = ItemStackLinkedSet.createTypeAndComponentsSet();
            Set<ItemStack> search = ItemStackLinkedSet.createTypeAndComponentsSet();
            var params = new CreativeModeTab.ItemDisplayParameters(FeatureFlags.DEFAULT_FLAGS, false, lookup);
            Mc264CreativeVariants.applyToTab(null, tab, params, display, search);
            List<ItemStack> dList = new ArrayList<>(display);
            List<ItemStack> sList = new ArrayList<>(search);
            checkEq(2, dList.size(), "display dedups blue and omits search-only green");
            checkEq(0x0000FF, dList.get(0).get(DataComponents.DYED_COLOR).rgb(), "display preserves caller order [0]=blue");
            checkEq(0xFF0000, dList.get(1).get(DataComponents.DYED_COLOR).rgb(), "display preserves caller order [1]=red");
            checkEq(2, sList.size(), "search omits parent-only red and includes green");
            checkEq(0x00FF00, sList.get(1).get(DataComponents.DYED_COLOR).rgb(), "search [1]=green");

            Mc264CreativeVariants.clearSlot(5);
            check(Mc264CreativeVariants.hasOverride(tab), "clearSlot(5) keeps slot 4");
            Mc264CreativeVariants.clearSlot(4);
            check(!Mc264CreativeVariants.hasOverride(tab), "clearSlot(4) removes override");
            check(Mc264CreativeVariants.overrideIconItem(tab) == null, "icon reverts after clearSlot");

            // 2. MarrowCustomRecipe display_key (single + list + shrunk pattern) + MAP_CODEC & STREAM_CODEC round-trip.
            JsonElement dkJson = JsonParser.parseString(
                "{\"id\":\"ironjetpacks:wood_jetpack\",\"category\":\"equipment\","
                    + "\"pattern\":[\"   \",\" CT\",\"   \"],"
                    + "\"key\":{\"C\":\"minecraft:leather_chestplate\",\"T\":\"minecraft:leather_boots\"},"
                    + "\"display_key\":{"
                    + "\"C\":{\"id\":\"minecraft:leather_chestplate\",\"components\":{\"minecraft:dyed_color\":16711680}},"
                    + "\"T\":["
                    + "{\"id\":\"minecraft:leather_boots\",\"components\":{\"minecraft:dyed_color\":255}},"
                    + "{\"id\":\"minecraft:leather_boots\",\"components\":{\"minecraft:dyed_color\":65280}}"
                    + "]},"
                    + "\"result\":{\"id\":\"minecraft:leather_chestplate\",\"components\":{\"minecraft:dyed_color\":16711680}}}");
            MarrowCustomRecipe rec = MarrowCustomRecipe.MAP_CODEC.codec().parse(jsonOps, dkJson).getOrThrow();
            check(rec.hasShapedDisplay() && !rec.isSpecial(), "display_key recipe active");
            checkEq(2, rec.displayWidth(), "shrunk width 2");
            checkEq(1, rec.displayHeight(), "shrunk height 1");
            ShapedCraftingRecipeDisplay disp = (ShapedCraftingRecipeDisplay) rec.display().getFirst();
            check(disp.ingredients().get(0) instanceof SlotDisplay.ItemStackSlotDisplay, "slot 0 single ItemStackSlotDisplay");
            SlotDisplay.ItemStackSlotDisplay s0 = (SlotDisplay.ItemStackSlotDisplay) disp.ingredients().get(0);
            checkEq(0xFF0000, s0.stack().create().get(DataComponents.DYED_COLOR).rgb(), "slot 0 carries dyed_color");
            check(disp.ingredients().get(1) instanceof SlotDisplay.Composite, "slot 1 Composite");
            checkEq(2, ((SlotDisplay.Composite) disp.ingredients().get(1)).contents().size(), "slot 1 has 2 alts");

            // MAP_CODEC round-trip.
            JsonElement encoded = MarrowCustomRecipe.MAP_CODEC.codec().encodeStart(jsonOps, rec).getOrThrow();
            MarrowCustomRecipe redecoded = MarrowCustomRecipe.MAP_CODEC.codec().parse(jsonOps, encoded).getOrThrow();
            check(((ShapedCraftingRecipeDisplay) redecoded.display().getFirst()).ingredients().get(1) instanceof SlotDisplay.Composite,
                "MAP_CODEC round-trip keeps display_key");

            // STREAM_CODEC round-trip.
            RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), regs);
            try {
                MarrowCustomRecipe.STREAM_CODEC.encode(buf, rec);
                MarrowCustomRecipe netRec = MarrowCustomRecipe.STREAM_CODEC.decode(buf);
                ShapedCraftingRecipeDisplay netDisp = (ShapedCraftingRecipeDisplay) netRec.display().getFirst();
                check(netDisp.ingredients().get(0) instanceof SlotDisplay.ItemStackSlotDisplay, "STREAM_CODEC slot 0");
                check(netDisp.ingredients().get(1) instanceof SlotDisplay.Composite, "STREAM_CODEC slot 1");
            } finally {
                buf.release();
            }

            // Invalid display_key symbol and display_key without pattern rejected.
            JsonElement badSym = JsonParser.parseString(
                "{\"id\":\"t:bad\",\"pattern\":[\"I\"],\"key\":{\"I\":\"minecraft:stick\"},"
                    + "\"display_key\":{\"Z\":{\"id\":\"minecraft:stick\"}},\"result\":{\"id\":\"minecraft:stick\"}}");
            check(MarrowCustomRecipe.MAP_CODEC.codec().parse(jsonOps, badSym).isError(), "unknown display_key symbol rejected");
            JsonElement noPat = JsonParser.parseString(
                "{\"id\":\"t:bad2\",\"display_key\":{\"I\":{\"id\":\"minecraft:stick\"}}}");
            check(MarrowCustomRecipe.MAP_CODEC.codec().parse(jsonOps, noPat).isError(), "display_key without pattern rejected");

            // 3. require_non_empty_tags cleanly skips missing/empty tag without parse error.
            JsonElement emptyTag = JsonParser.parseString(
                "{\"id\":\"ironjetpacks:bronze_jetpack\",\"require_non_empty_tags\":true,"
                    + "\"pattern\":[\"I\"],\"key\":{\"I\":\"#c:ingots/definitely_missing_bronze\"},"
                    + "\"result\":{\"id\":\"minecraft:stick\"}}");
            MarrowCustomRecipe skipped = MarrowCustomRecipe.MAP_CODEC.codec().parse(jsonOps, emptyTag).getOrThrow();
            check(skipped.isDisabledByEmptyTag() && skipped.isSpecial() && !skipped.hasShapedDisplay(),
                "missing tag skipped cleanly when require_non_empty_tags=true");
            check(skipped.display().isEmpty(), "skipped recipe has empty display()");
            check(skipped.placementInfo().isImpossibleToPlace(), "skipped recipe not placeable");

            // Without require_non_empty_tags, missing tag still fails.
            JsonElement strictTag = JsonParser.parseString(
                "{\"id\":\"ironjetpacks:bronze_strict\","
                    + "\"pattern\":[\"I\"],\"key\":{\"I\":\"#c:ingots/definitely_missing_bronze\"},"
                    + "\"result\":{\"id\":\"minecraft:stick\"}}");
            check(MarrowCustomRecipe.MAP_CODEC.codec().parse(jsonOps, strictTag).isError(),
                "missing tag still fails when require_non_empty_tags=false");

            // 4. Issue #867: require_non_empty_tags when tags exist in PendingTags (unbound during
            // RecipeManager.<init>), across empty/missing/populated/nested/optional tags, /reload,
            // mod-namespaced items, and pre-bound frozenTags reused across prepareTagReload.
            testRequireNonEmptyTagsLifecycle(regs);

            // 5. Issue #936: HC_MATCH_CRAFTING collects > 255 and > 510 active MarrowCustomRecipe
            // hashes from a real RecipeManager while skipping inactive empty-tag recipes.
            testCustomRecipeHashCollectionAbove255(regs, jsonOps);

            // 6. Issue #945: standalone marrow:conditions (marrow:tag_not_empty) on vanilla recipes
            // before PendingTags.apply(), across recipe types, tag shapes, stacked layers, /reload,
            // concurrent lookups, mod-namespaced items, frozenTags, and recipe_unlocked advancements.
            testMarrowRecipeConditionsLifecycle(regs);

            // 7. Issue #958: Mc264VanillaCatalog integrated-server isolation, dedicated-server
            // parity, disconnect/registry-swap reset, and concurrent CreativeModeTabs rebuild +
            // in-place ObjectLinkedOpenCustomHashSet rehash stress test.
            testVanillaCatalogCreativeTabIsolationAndConcurrency();

            // 8. Issue #1153: syncing SessionSearchTrees whenever Marrow warms CreativeModeTabs.
            testCreativeSearchTreeSyncAfterTabRebuild();
        }

        private static Map<String, String> decodeVcatTabs(byte[] raw, Map<String, Integer> maxStacks) {
            if (raw == null || raw.length < 16) {
                throw new AssertionError("VCAT too short: " + (raw == null ? "null" : raw.length));
            }
            ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
            int magic = bb.getInt(0);
            int ver = bb.getShort(4) & 0xFFFF;
            int count = bb.getInt(8);
            int total = bb.getInt(12);
            if (magic != 0x54414356 || ver != 1 || total != raw.length || count < 0) {
                throw new AssertionError("bad VCAT header magic=" + Integer.toHexString(magic)
                    + " ver=" + ver + " count=" + count + " total=" + total + " len=" + raw.length);
            }
            Map<String, String> tabs = new HashMap<>(count * 2);
            int pos = 16;
            for (int i = 0; i < count; i++) {
                if (raw.length - pos < 20) {
                    throw new AssertionError("truncated VCAT entry at " + i);
                }
                int kind = raw[pos] & 0xFF;
                int maxStack = raw[pos + 1] & 0xFF;
                int idLen = bb.getShort(pos + 2) & 0xFFFF;
                int nameLen = bb.getShort(pos + 4) & 0xFFFF;
                int tabLen = bb.getShort(pos + 6) & 0xFFFF;
                int strStart = pos + 20;
                if (strStart + idLen + nameLen + tabLen > raw.length) {
                    throw new AssertionError("truncated VCAT strings at " + i);
                }
                String id = new String(raw, strStart, idLen, StandardCharsets.UTF_8);
                String tab = new String(raw, strStart + idLen + nameLen, tabLen, StandardCharsets.UTF_8);
                tabs.put(kind + ":" + id, tab);
                if (maxStacks != null && kind == HostCoreRuntime.VCAT_KIND_ITEM) {
                    maxStacks.put(id, maxStack);
                }
                pos = strStart + idLen + nameLen + tabLen;
            }
            if (pos != raw.length) {
                throw new AssertionError("trailing VCAT bytes: pos=" + pos + " len=" + raw.length);
            }
            return tabs;
        }

        private static void testVanillaCatalogCreativeTabIsolationAndConcurrency() throws Exception {
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadableLookup = VanillaRegistries.createReloadableLookup(worldLookup);
            // Omit optional PAINTING_VARIANT and INSTRUMENT whose synthetic VanillaRegistries holders lack bound tags.
            HolderLookup.Provider tabLookup = HolderLookup.Provider.create(
                reloadableLookup.listRegistries().filter(
                    r -> !r.key().equals(Registries.PAINTING_VARIANT) && !r.key().equals(Registries.INSTRUMENT)));

            Path tmp = Files.createTempDirectory("marrow-pn1-vcat-race-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, false);
            Mc264Adapter ad = new Mc264Adapter(rt);
            ad.install();
            try {
                Mc264VanillaCatalog.clearCreativeTabSnapshot();
                check(Mc264VanillaCatalog.currentCreativeTabSnapshot().tabByItem().isEmpty(),
                    "snapshot starts empty after clear");

                // Populate live CreativeModeTab.displayItems (hasPermissions=true).
                CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup);
                check(CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, true, tabLookup),
                    "tryRebuildTabContents(true) populates 26.4.1 creative tabs");
                CreativeModeTab buildingTab = BuiltInRegistries.CREATIVE_MODE_TAB.getValue(
                    Identifier.parse("minecraft:building_blocks"));
                CreativeModeTab combatTab = BuiltInRegistries.CREATIVE_MODE_TAB.getValue(
                    Identifier.parse("minecraft:combat"));
                CreativeModeTab opTab = BuiltInRegistries.CREATIVE_MODE_TAB.getValue(
                    Identifier.parse("minecraft:op_blocks"));
                check(buildingTab != null && !buildingTab.getDisplayItems().isEmpty(),
                    "building_blocks live displayItems populated");
                check(combatTab != null && !combatTab.getDisplayItems().isEmpty(),
                    "combat live displayItems populated");
                check(opTab != null && !opTab.getDisplayItems().isEmpty(),
                    "op_blocks live displayItems populated");

                // Integrated server BEFORE Render thread captures a snapshot must NOT read live displayItems,
                // while still emitting every item (with maxStack) and source fluid.
                var preSnap = Mc264VanillaCatalog.buildServerVcat(false);
                check(preSnap != null && preSnap.snapshot().tabByItem().isEmpty(),
                    "integrated buildServerVcat(false) uses empty snapshot before capture");
                Map<String, Integer> maxStacks = new HashMap<>();
                Map<String, String> preTabs = decodeVcatTabs(preSnap.bytes(), maxStacks);
                check(!preTabs.containsKey("0:minecraft:air"), "VCAT excludes minecraft:air");
                checkEq("", preTabs.get("0:minecraft:stone"),
                    "integrated pre-snapshot VCAT ignores live building_blocks displayItems");
                checkEq("", preTabs.get("0:minecraft:diamond_sword"),
                    "integrated pre-snapshot VCAT ignores live combat displayItems");
                checkEq(16, maxStacks.get("minecraft:ender_pearl"), "VCAT records ender_pearl maxStack=16");
                checkEq(1, maxStacks.get("minecraft:diamond_sword"), "VCAT records diamond_sword maxStack=1");
                check(preTabs.containsKey("1:minecraft:water") && preTabs.containsKey("1:minecraft:lava"),
                    "VCAT includes source fluids water and lava");

                // Owner-thread capture populates immutable tab mapping (including op_blocks, excluding search).
                var clientBuild = Mc264VanillaCatalog.buildVcatWithSnapshot();
                check(clientBuild != null && !clientBuild.snapshot().tabByItem().isEmpty(),
                    "buildVcatWithSnapshot captures non-empty tabByItem");
                check(clientBuild.snapshot().seq() > preSnap.snapshot().seq(),
                    "captured snapshot seq exceeds pre-snapshot seq");
                boolean immutable = false;
                try {
                    clientBuild.snapshot().tabByItem().put(Items.STONE, "minecraft:combat");
                } catch (UnsupportedOperationException expected) {
                    immutable = true;
                }
                check(immutable, "captured TabSnapshot.tabByItem is unmodifiable");
                Map<String, String> fullTabs = decodeVcatTabs(clientBuild.bytes(), null);
                checkEq(preTabs.size(), fullTabs.size(), "pre-snapshot and full VCAT have identical entry count");
                checkEq("minecraft:building_blocks", fullTabs.get("0:minecraft:stone"), "stone tab");
                checkEq("minecraft:combat", fullTabs.get("0:minecraft:diamond_sword"), "diamond_sword tab");
                checkEq("minecraft:op_blocks", fullTabs.get("0:minecraft:command_block"), "command_block op tab");
                check(!fullTabs.containsValue("minecraft:search"), "VCAT never assigns minecraft:search tab");

                // Integrated server AFTER capture matches client VCAT byte-for-byte, even after Render thread
                // restores hasPermissions=false (clearing op_blocks live displayItems).
                CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup);
                var postSnap = Mc264VanillaCatalog.buildServerVcat(false);
                check(postSnap != null && Arrays.equals(clientBuild.bytes(), postSnap.bytes()),
                    "integrated buildServerVcat(false) matches captured client VCAT byte-for-byte");

                // Dedicated server path scans live displayItems directly on its own thread.
                CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, true, tabLookup);
                Mc264VanillaCatalog.clearCreativeTabSnapshot();
                var dedBuild = Mc264VanillaCatalog.buildServerVcat(true);
                check(dedBuild != null && Arrays.equals(clientBuild.bytes(), dedBuild.bytes()),
                    "dedicated buildServerVcat(true) matches full VCAT byte-for-byte");

                // No-op disconnect (title screen) preserves snapshot; real disconnect & registry swap clear it.
                long epBeforeNoop = ad.currentVcatResetEpoch();
                ad.clientHadSession = false;
                Mc264Adapter.onClientDisconnect(null);
                checkEq(epBeforeNoop, ad.currentVcatResetEpoch(), "no-op disconnect keeps vcatResetEpoch");
                check(!Mc264VanillaCatalog.currentCreativeTabSnapshot().tabByItem().isEmpty(),
                    "no-op disconnect keeps creativeTabSnapshot");

                ad.clientHadSession = true;
                Mc264Adapter.onClientDisconnect(null);
                check(ad.currentVcatResetEpoch() > epBeforeNoop, "real disconnect bumps vcatResetEpoch");
                check(Mc264VanillaCatalog.currentCreativeTabSnapshot().tabByItem().isEmpty(),
                    "real disconnect clears creativeTabSnapshot");

                Mc264VanillaCatalog.captureCreativeTabSnapshot();
                long epBeforeSwap = ad.currentVcatResetEpoch();
                ad.invalidateRegistryCachesForAppend();
                check(ad.currentVcatResetEpoch() > epBeforeSwap, "invalidateRegistryCachesForAppend bumps epoch");
                check(Mc264VanillaCatalog.currentCreativeTabSnapshot().tabByItem().isEmpty(),
                    "invalidateRegistryCachesForAppend clears creativeTabSnapshot");

                // Pre-build 220 distinct dyed stacks to push ObjectLinkedOpenCustomHashSet across the
                // n=64 (key.length=65) -> 128 -> 256 rehash boundary on every in-place mutation pass.
                List<ItemStack> churnStacks = new ArrayList<>(220);
                for (int i = 0; i < 220; i++) {
                    ItemStack st = new ItemStack(Items.LEATHER_CHESTPLATE);
                    st.set(DataComponents.DYED_COLOR, new DyedItemColor(0x010000 + i));
                    churnStacks.add(st);
                }

                // Concurrent stress test: simulated Render thread repeatedly rebuilds CreativeModeTabs,
                // mutates displayItems in place (like onBuildCreativeTabContents / applyToTab /
                // applyTabPlacements), and publishes full snapshots while 2 simulated Server threads
                // continuously build and publish integrated-server VCATs.
                ad.resetVcatPublishState();
                final long raceEpoch = ad.currentVcatResetEpoch();
                final int expectedCount = fullTabs.size();
                final AtomicReference<byte[]> published = new AtomicReference<>();
                final AtomicBoolean stop = new AtomicBoolean(false);
                final AtomicReference<Throwable> failure = new AtomicReference<>();
                final AtomicInteger serverBuilds = new AtomicInteger();
                final AtomicInteger renderRebuilds = new AtomicInteger();
                final CountDownLatch ready = new CountDownLatch(3);
                final CountDownLatch go = new CountDownLatch(1);
                final java.util.function.Predicate<byte[]> sink = bytes -> {
                    published.set(bytes);
                    return true;
                };

                Thread renderThread = new Thread(() -> {
                    try {
                        ready.countDown();
                        go.await();
                        int iter = 0;
                        while (!stop.get() && failure.get() == null) {
                            boolean hasOp = (iter & 1) == 1;
                            CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, hasOp, tabLookup);
                            if (hasOp && (iter % 4 == 1)) {
                                var built = Mc264VanillaCatalog.buildVcatWithSnapshot();
                                if (built == null) {
                                    throw new AssertionError("render buildVcatWithSnapshot returned null");
                                }
                                ad.publishVcatOrdered(built, raceEpoch, true, sink);
                            }
                            // In-place mutation of the already-published fastutil displayItems sets.
                            Collection<ItemStack> opItems = opTab.getDisplayItems();
                            Collection<ItemStack> combatItems = combatTab.getDisplayItems();
                            for (int i = 0; i < churnStacks.size(); i++) {
                                opItems.add(churnStacks.get(i));
                                combatItems.add(churnStacks.get(i));
                            }
                            opItems.clear();
                            for (int i = 0; i < 96; i++) {
                                opItems.add(churnStacks.get(i));
                            }
                            renderRebuilds.incrementAndGet();
                            iter++;
                        }
                        // Final clean hasPermissions=true rebuild and publish.
                        CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup);
                        CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, true, tabLookup);
                        var finalBuilt = Mc264VanillaCatalog.buildVcatWithSnapshot();
                        if (finalBuilt == null || !ad.publishVcatOrdered(finalBuilt, raceEpoch, true, sink)) {
                            throw new AssertionError("final render VCAT publish failed");
                        }
                    } catch (Throwable ex) {
                        failure.compareAndSet(null, ex);
                    }
                }, "marrow-test-render-958");

                Thread[] serverThreads = new Thread[2];
                for (int s = 0; s < serverThreads.length; s++) {
                    serverThreads[s] = new Thread(() -> {
                        try {
                            ready.countDown();
                            go.await();
                            for (int i = 0; i < 40 && failure.get() == null; i++) {
                                var built = Mc264VanillaCatalog.buildServerVcat(false);
                                if (built == null) {
                                    throw new AssertionError("server buildServerVcat(false) returned null");
                                }
                                Map<String, String> decoded = decodeVcatTabs(built.bytes(), null);
                                if (decoded.size() != expectedCount) {
                                    throw new AssertionError("unexpected VCAT count: " + decoded.size());
                                }
                                String stoneTab = decoded.get("0:minecraft:stone");
                                String swordTab = decoded.get("0:minecraft:diamond_sword");
                                String cmdTab = decoded.get("0:minecraft:command_block");
                                boolean allEmpty = "".equals(stoneTab) && "".equals(swordTab) && "".equals(cmdTab);
                                boolean allFull = "minecraft:building_blocks".equals(stoneTab)
                                    && "minecraft:combat".equals(swordTab)
                                    && "minecraft:op_blocks".equals(cmdTab);
                                if (!allEmpty && !allFull) {
                                    throw new AssertionError("torn VCAT snapshot: stone=" + stoneTab
                                        + " sword=" + swordTab + " cmd=" + cmdTab);
                                }
                                if (decoded.containsValue("minecraft:search")) {
                                    throw new AssertionError("VCAT leaked minecraft:search tab");
                                }
                                if (!ad.publishVcatOrdered(built, raceEpoch, false, sink)) {
                                    throw new AssertionError("server publishVcatOrdered failed");
                                }
                                serverBuilds.incrementAndGet();
                            }
                        } catch (Throwable ex) {
                            failure.compareAndSet(null, ex);
                        }
                    }, "marrow-test-server-958-" + s);
                }

                renderThread.start();
                for (Thread st : serverThreads) {
                    st.start();
                }
                check(ready.await(10, TimeUnit.SECONDS), "race threads ready");
                go.countDown();
                for (Thread st : serverThreads) {
                    st.join(30_000L);
                    check(!st.isAlive(), st.getName() + " exited in time");
                }
                // Ensure the render thread also completed multiple rebuild/rehash passes.
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
                while (renderRebuilds.get() < 6 && failure.get() == null && System.nanoTime() < deadline) {
                    Thread.sleep(5L);
                }
                stop.set(true);
                renderThread.join(30_000L);
                check(!renderThread.isAlive(), "render thread exited in time");
                check(failure.get() == null, "concurrent VCAT build/rebuild succeeded: " + failure.get());
                checkEq(80, serverBuilds.get(), "all 80 concurrent integrated-server VCAT builds completed");
                check(renderRebuilds.get() >= 6, "render thread completed >= 6 rebuild/rehash passes (got "
                    + renderRebuilds.get() + ")");
                check(ad.isClientVcatPublished(), "clientVcatPublished true after concurrent race");
                check(Arrays.equals(clientBuild.bytes(), published.get()),
                    "final published VCAT is the complete tab-populated snapshot (never clobbered)");
            } finally {
                CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup);
                ad.uninstall();
                rt.shutdown();
                Mc264VanillaCatalog.clearCreativeTabSnapshot();
                deleteTree(tmp);
            }
        }

        private static final class CountingSearchTrees extends SessionSearchTrees {
            int tooltipUpdates;
            int tagUpdates;
            boolean throwOnSync;
            List<ItemStack> lastTagItems = List.of();

            @Override
            public void updateCreativeTooltips(HolderLookup.Provider holders, List<ItemStack> items) {
                if (throwOnSync) {
                    throw new IllegalStateException("simulated search-tree sync failure");
                }
                tooltipUpdates++;
                super.updateCreativeTooltips(holders, items);
            }

            @Override
            public void updateCreativeTags(List<ItemStack> items) {
                if (throwOnSync) {
                    throw new IllegalStateException("simulated tag-tree sync failure");
                }
                tagUpdates++;
                lastTagItems = items;
                super.updateCreativeTags(items);
            }
        }

        private static boolean containsItem(List<ItemStack> stacks, Item item) {
            for (ItemStack st : stacks) {
                if (st.getItem() == item) {
                    return true;
                }
            }
            return false;
        }

        private static void testCreativeSearchTreeSyncAfterTabRebuild() {
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadableLookup = VanillaRegistries.createReloadableLookup(worldLookup);
            // Omit optional PAINTING_VARIANT and INSTRUMENT, and swap ENCHANTMENT for a frozen
            // empty registry so ItemEnchantments.getTagOrEmpty does not dereference synthetic
            // unbound VanillaRegistries tags (minecraft:tooltip_order).
            MappedRegistry<net.minecraft.world.item.enchantment.Enchantment> emptyEnch =
                new MappedRegistry<>(Registries.ENCHANTMENT, Lifecycle.stable());
            emptyEnch.freeze();
            HolderLookup.Provider tabLookup = HolderLookup.Provider.create(
                Stream.concat(
                    reloadableLookup.listRegistries().filter(
                        r -> !r.key().equals(Registries.PAINTING_VARIANT)
                            && !r.key().equals(Registries.INSTRUMENT)
                            && !r.key().equals(Registries.ENCHANTMENT)),
                    Stream.of(emptyEnch)));

            Map<TagKey<Item>, List<Holder<Item>>> savedTags = new LinkedHashMap<>();
            BuiltInRegistries.ITEM.getTags().forEach(named -> {
                List<Holder<Item>> vals = new ArrayList<>();
                named.forEach(vals::add);
                savedTags.put(named.key(), vals);
            });
            TagKey<Item> logsTag = TagKey.create(Registries.ITEM, Identifier.withDefaultNamespace("logs"));
            Map<TagKey<Item>, List<Holder<Item>>> withLogs = new LinkedHashMap<>(savedTags);
            withLogs.put(logsTag, List.of(
                BuiltInRegistries.ITEM.wrapAsHolder(Items.OAK_LOG),
                BuiltInRegistries.ITEM.wrapAsHolder(Items.BIRCH_LOG)));
            BuiltInRegistries.ITEM.prepareTagReload(new TagLoader.LoadResult<>(Registries.ITEM, withLogs)).apply();

            Mc264EmiMenu.reset();
            try {
                // 1. Reproduce #1153: raw tryRebuildTabContents warms CACHED_PARAMETERS while leaving
                // a fresh SessionSearchTrees empty, so a subsequent screen open gets false and skips sync.
                CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, true, tabLookup);
                CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup);
                check(!CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup),
                    "i1153: repeat tryRebuildTabContents returns false once CACHED_PARAMETERS is warm");
                CountingSearchTrees trees = new CountingSearchTrees();
                check(trees.creativeNameSearch().search("stone").isEmpty(),
                    "i1153: unsynced SessionSearchTrees returns empty for stone");
                check(trees.creativeTagSearch().search("logs").isEmpty(),
                    "i1153: unsynced SessionSearchTrees returns empty for #logs");

                // 2. hasOp=false, rebuilt=true: restores hasPermissions=false and populates both trees
                // without leaking operator-only items.
                long ep = MarrowCreativeReset.tabsResetEpoch();
                boolean rebuilt = CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, true, tabLookup);
                check(rebuilt, "i1153: flip false->true rebuilds tabs");
                Mc264EmiMenu.finishCreativeTabRebuild(
                    trees, FeatureFlags.DEFAULT_FLAGS, false, tabLookup, rebuilt, false, ep);
                check(!CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup),
                    "i1153: finishCreativeTabRebuild restores hasPermissions=false");
                checkEq(1, trees.tooltipUpdates, "i1153: tooltip tree synced once");
                checkEq(1, trees.tagUpdates, "i1153: tag tree synced once");
                List<ItemStack> stoneHits = trees.creativeNameSearch().search("stone");
                check(containsItem(stoneHits, Items.STONE), "i1153: stone search includes minecraft:stone");
                check(containsItem(stoneHits, Items.SMOOTH_STONE), "i1153: stone search includes smooth_stone");
                check(containsItem(stoneHits, Items.STONE_BRICKS), "i1153: stone search includes stone_bricks");
                check(!containsItem(trees.creativeNameSearch().search("command"), Items.COMMAND_BLOCK),
                    "i1153: hasOp=false excludes command_block from name search");
                List<ItemStack> logHits = trees.creativeTagSearch().search("logs");
                check(containsItem(logHits, Items.OAK_LOG) && containsItem(logHits, Items.BIRCH_LOG),
                    "i1153: #logs tag search returns oak_log and birch_log");
                check(!containsItem(logHits, Items.STONE), "i1153: #logs tag search excludes stone");
                check(!trees.lastTagItems.isEmpty(), "i1153: tag tree received non-empty searchTab snapshot");

                // 3. Repeated rebuild with unchanged key deduplicates async search-tree rebuilds.
                rebuilt = CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, true, tabLookup);
                Mc264EmiMenu.finishCreativeTabRebuild(
                    trees, FeatureFlags.DEFAULT_FLAGS, false, tabLookup, rebuilt, false, ep);
                checkEq(1, trees.tooltipUpdates, "i1153: unchanged key skips duplicate tooltip sync");
                checkEq(1, trees.tagUpdates, "i1153: unchanged key skips duplicate tag sync");

                // 4. Tag reload invalidation forces the next rebuild to re-sync.
                Mc264EmiMenu.invalidateSearchTreeSync();
                rebuilt = CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, true, tabLookup);
                Mc264EmiMenu.finishCreativeTabRebuild(
                    trees, FeatureFlags.DEFAULT_FLAGS, false, tabLookup, rebuilt, false, ep);
                checkEq(2, trees.tooltipUpdates, "i1153: invalidateSearchTreeSync triggers re-sync");
                checkEq(2, trees.tagUpdates, "i1153: invalidateSearchTreeSync triggers tag re-sync");

                // 5. Mid-rebuild resetEpoch bump (e.g. skipped unbound variant) syncs without caching.
                long epBeforeBump = MarrowCreativeReset.tabsResetEpoch();
                rebuilt = CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, true, tabLookup);
                MarrowCreativeReset.resetTabsCache();
                long epAfterBump = MarrowCreativeReset.tabsResetEpoch();
                check(epAfterBump > epBeforeBump, "i1153: simulated mid-rebuild reset bumped epoch");
                Mc264EmiMenu.finishCreativeTabRebuild(
                    trees, FeatureFlags.DEFAULT_FLAGS, false, tabLookup, rebuilt, false, epBeforeBump);
                checkEq(3, trees.tooltipUpdates, "i1153: unstable rebuild still syncs current items");
                rebuilt = CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, true, tabLookup);
                Mc264EmiMenu.finishCreativeTabRebuild(
                    trees, FeatureFlags.DEFAULT_FLAGS, false, tabLookup, rebuilt, false, epAfterBump);
                checkEq(4, trees.tooltipUpdates, "i1153: unstable rebuild was not cached as synced");

                // 6. hasOp=true, rebuilt=true: keeps operator items indexed in search trees.
                rebuilt = CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, true, tabLookup);
                check(rebuilt, "i1153: flip false->true for hasOp=true");
                Mc264EmiMenu.finishCreativeTabRebuild(
                    trees, FeatureFlags.DEFAULT_FLAGS, true, tabLookup, rebuilt, false, epAfterBump);
                checkEq(5, trees.tooltipUpdates, "i1153: hasOp=true re-syncs search tree");
                check(containsItem(trees.creativeNameSearch().search("command"), Items.COMMAND_BLOCK),
                    "i1153: hasOp=true includes command_block in name search");

                // 7. !rebuilt && !hasOp while CACHED_PARAMETERS is true: never leaks operator items.
                CountingSearchTrees nonOpTrees = new CountingSearchTrees();
                check(!CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, true, tabLookup),
                    "i1153: CACHED_PARAMETERS already true");
                Mc264EmiMenu.finishCreativeTabRebuild(
                    nonOpTrees, FeatureFlags.DEFAULT_FLAGS, false, tabLookup, false, false, epAfterBump);
                checkEq(0, nonOpTrees.tooltipUpdates, "i1153: !rebuilt && !hasOp skips syncing op-tab cache");
                check(nonOpTrees.creativeNameSearch().search("command").isEmpty(),
                    "i1153: !rebuilt && !hasOp keeps non-op tree free of op items");

                // 8. !rebuilt && hasOp on a brand-new SessionSearchTrees sharing the same holders syncs once.
                CountingSearchTrees freshOpTrees = new CountingSearchTrees();
                Mc264EmiMenu.finishCreativeTabRebuild(
                    freshOpTrees, FeatureFlags.DEFAULT_FLAGS, true, tabLookup, false, false, epAfterBump);
                checkEq(1, freshOpTrees.tooltipUpdates, "i1153: fresh SessionSearchTrees synced when !rebuilt && hasOp");
                check(containsItem(freshOpTrees.creativeNameSearch().search("stone"), Items.STONE),
                    "i1153: fresh op tree finds stone");
                check(containsItem(freshOpTrees.creativeNameSearch().search("command"), Items.COMMAND_BLOCK),
                    "i1153: fresh op tree finds command_block");

                // 9. rebuildFailed=true and throwing sync both clear cache and avoid poisoning dedup.
                long epFail0 = MarrowCreativeReset.tabsResetEpoch();
                Mc264EmiMenu.finishCreativeTabRebuild(
                    freshOpTrees, FeatureFlags.DEFAULT_FLAGS, true, tabLookup, false, true, epFail0);
                checkEq(epFail0 + 1L, MarrowCreativeReset.tabsResetEpoch(), "i1153: rebuildFailed bumps resetEpoch");
                checkEq(1, freshOpTrees.tooltipUpdates, "i1153: rebuildFailed does not sync half-built tabs");

                freshOpTrees.throwOnSync = true;
                long epThrow0 = MarrowCreativeReset.tabsResetEpoch();
                Mc264EmiMenu.finishCreativeTabRebuild(
                    freshOpTrees, FeatureFlags.DEFAULT_FLAGS, true, tabLookup, true, false, epThrow0);
                checkEq(epThrow0 + 1L, MarrowCreativeReset.tabsResetEpoch(), "i1153: throwing sync bumps resetEpoch");
                freshOpTrees.throwOnSync = false;

                // 10. Mc264EmiMenu.reset() clears dedup state.
                long epReset = MarrowCreativeReset.tabsResetEpoch();
                Mc264EmiMenu.finishCreativeTabRebuild(
                    freshOpTrees, FeatureFlags.DEFAULT_FLAGS, true, tabLookup, false, false, epReset);
                checkEq(2, freshOpTrees.tooltipUpdates, "i1153: sync recovers after throwing attempt");
                Mc264EmiMenu.reset();
                Mc264EmiMenu.finishCreativeTabRebuild(
                    freshOpTrees, FeatureFlags.DEFAULT_FLAGS, true, tabLookup, false, false, epReset);
                checkEq(3, freshOpTrees.tooltipUpdates, "i1153: reset() clears search-tree dedup key");
            } finally {
                BuiltInRegistries.ITEM.prepareTagReload(new TagLoader.LoadResult<>(Registries.ITEM, savedTags)).apply();
                CreativeModeTabs.tryRebuildTabContents(FeatureFlags.DEFAULT_FLAGS, false, tabLookup);
                Mc264EmiMenu.reset();
            }
        }

        private static void testCustomRecipeHashCollectionAbove255(
            HolderLookup.Provider regs, RegistryOps<JsonElement> jsonOps
        ) {
            int hdr = HostCallCodec.MATCH_CRAFTING_UNMATCHED_HDR_BYTES;
            Map<String, MarrowCustomRecipe> recs = new LinkedHashMap<>();
            Set<Long> expectedActive = new HashSet<>();
            for (int i = 0; i < 600; i++) {
                String id = "testpack:custom_craft_" + i;
                MarrowCustomRecipe rec = new MarrowCustomRecipe(Identifier.parse(id));
                recs.put(id, rec);
                expectedActive.add(rec.recipeHash());
            }
            MarrowCustomRecipe inactiveA = parseTagRecipe(jsonOps, "testpack:inactive_a", "#c:ingots/missing_936_a");
            MarrowCustomRecipe inactiveB = parseTagRecipe(jsonOps, "testpack:inactive_b", "#c:ingots/missing_936_b");
            check(inactiveA.isInactiveForCrafting() && inactiveB.isInactiveForCrafting(),
                "#936 inactive recipes disabled");
            recs.put("testpack:inactive_a", inactiveA);
            recs.put("testpack:inactive_b", inactiveB);

            RecipeManager rm = new RecipeManager(withRecipes(regs, recs));
            rm.finalizeRecipeLoading(FeatureFlags.DEFAULT_FLAGS);

            HostDiagRing diag = new HostDiagRing(16, 5_000L, () -> 1_000L, () -> 1_000_000L);

            // 4 KiB fast-path probe (willGrow=true): returns 510 of 600 active hashes without warning.
            byte[] fast = new byte[4096];
            int rcFast = Mc264CraftBlockOps.writeCustomRecipeHashes(
                rm.getRecipes(), 1, 0, 2, 2, true, fast, fast.length, diag);
            checkEq(4096, rcFast, "#936 4 KiB probe returns 4096 B");
            checkEq(0, fast[0] & 0xFF, "#936 probe status=0");
            checkEq(HostCallCodec.MATCH_CRAFTING_RESP_TRUNCATED, fast[1] & 0xFF, "#936 probe TRUNCATED");
            checkEq(510, HostCallCodec.getLe16(fast, 6), "#936 probe written=510");
            checkEq(600, HostCallCodec.getLe32(fast, 8), "#936 probe total=600");
            check(diag.snapshot().isEmpty(), "#936 probe emits no warning");

            // Grown retry (willGrow=false): returns all 600 active hashes, excluding both inactive ones.
            byte[] full = new byte[hdr + 600 * 8];
            int rcFull = Mc264CraftBlockOps.writeCustomRecipeHashes(
                rm.getRecipes(), 0, 0, 0, 0, false, full, full.length, diag);
            checkEq(full.length, rcFull, "#936 full retry returns 4816 B");
            checkEq(0, full[1] & 0xFF, "#936 full retry flags=0");
            checkEq(600, HostCallCodec.getLe16(full, 6), "#936 full retry written=600");
            checkEq(600, HostCallCodec.getLe32(full, 8), "#936 full retry total=600");
            Set<Long> seen = new HashSet<>();
            for (int i = 0; i < 600; i++) {
                seen.add(HostCallCodec.getLe64(full, hdr + i * 8));
            }
            checkEq(expectedActive, seen, "#936 all 600 active hashes returned, 0 inactive");
            check(!seen.contains(inactiveA.recipeHash()) && !seen.contains(inactiveB.recipeHash()),
                "#936 inactive hashes omitted");
            // Prefix matches the 4 KiB probe so Blood skips re-evaluating the first 510 hashes.
            check(Arrays.equals(fast, hdr, hdr + 510 * 8, full, hdr, hdr + 510 * 8),
                "#936 probe and retry share identical 510-hash prefix");
            check(diag.snapshot().isEmpty(), "#936 full retry emits no warning");

            // Non-growing 2 KiB buffer: truncates at 254/600 and records MATCH_CRAFT_CUSTOM_CAP.
            byte[] small = new byte[2048];
            int rcSmall = Mc264CraftBlockOps.writeCustomRecipeHashes(
                rm.getRecipes(), 0, 0, 1, 1, false, small, small.length, diag);
            checkEq(2048, rcSmall, "#936 2 KiB non-grow returns 2048 B");
            checkEq(254, HostCallCodec.getLe16(small, 6), "#936 2 KiB written=254");
            checkEq(600, HostCallCodec.getLe32(small, 8), "#936 2 KiB total=600");
            checkEq(HostCallCodec.MATCH_CRAFTING_RESP_TRUNCATED, small[1] & 0xFF, "#936 2 KiB TRUNCATED");
            checkEq(1, diag.snapshot().size(), "#936 2 KiB non-grow emits warning");
            checkEq(Mc264CraftBlockOps.DIAG_CUSTOM_RECIPE_CAP, diag.snapshot().get(0).code(),
                "#936 warning code");
        }

        private static void writeItemTag(Path packRoot, String ns, String path, String json) throws Exception {
            Path file = packRoot.resolve("data").resolve(ns).resolve("tags").resolve("item").resolve(path + ".json");
            Files.createDirectories(file.getParent());
            Files.writeString(file, json, StandardCharsets.UTF_8);
        }

        private static MarrowCustomRecipe parseTagRecipe(
            RegistryOps<JsonElement> ops, String id, String tagSpec
        ) {
            JsonElement json = JsonParser.parseString(
                "{\"id\":\"" + id + "\",\"require_non_empty_tags\":true,"
                    + "\"pattern\":[\"I\"],\"key\":{\"I\":\"" + tagSpec + "\"},"
                    + "\"result\":{\"id\":\"minecraft:stick\"}}");
            return MarrowCustomRecipe.MAP_CODEC.codec().parse(ops, json).getOrThrow();
        }

        private static MarrowCustomRecipe parseTwoTagRecipe(
            RegistryOps<JsonElement> ops, String id, String tagA, String tagB
        ) {
            JsonElement json = JsonParser.parseString(
                "{\"id\":\"" + id + "\",\"require_non_empty_tags\":true,"
                    + "\"pattern\":[\"AB\"],\"key\":{\"A\":\"" + tagA + "\",\"B\":\"" + tagB + "\"},"
                    + "\"result\":{\"id\":\"minecraft:stick\"}}");
            return MarrowCustomRecipe.MAP_CODEC.codec().parse(ops, json).getOrThrow();
        }

        private static ResourceKey<Recipe<?>> recipeKey(String id) {
            return ResourceKey.create(Registries.RECIPE, Identifier.parse(id));
        }

        private static HolderLookup.Provider withRecipes(
            HolderLookup.Provider base, Map<String, ? extends Recipe<?>> recipes
        ) {
            MappedRegistry<Recipe<?>> recipeReg = new MappedRegistry<>(Registries.RECIPE, Lifecycle.stable());
            for (Map.Entry<String, ? extends Recipe<?>> e : recipes.entrySet()) {
                recipeReg.register(recipeKey(e.getKey()), e.getValue(), RegistrationInfo.BUILT_IN);
            }
            recipeReg.freeze();
            return HolderLookup.Provider.create(Stream.concat(base.listRegistries(), Stream.of(recipeReg)));
        }

        private static int countDisplays(RecipeManager rm, String id) {
            List<RecipeDisplayEntry> out = new ArrayList<>();
            rm.listDisplaysForRecipe(recipeKey(id), out::add);
            return out.size();
        }

        private static void assertRecipeActive(RecipeManager rm, MarrowCustomRecipe rec, String id, String label) {
            check(!rec.isDisabledByEmptyTag(), label + " not disabled");
            check(!rec.isInactiveForCrafting(), label + " active for crafting");
            check(rec.hasShapedDisplay(), label + " hasShapedDisplay");
            check(!rec.isSpecial(), label + " not special");
            check(rec.showNotification(), label + " showNotification");
            check(!rec.placementInfo().isImpossibleToPlace(), label + " placeable");
            checkEq(1, rec.display().size(), label + " display size 1");
            checkEq(1, countDisplays(rm, id), label + " RecipeManager display count 1");
        }

        private static void assertRecipeDisabled(RecipeManager rm, MarrowCustomRecipe rec, String id, String label) {
            check(rec.isDisabledByEmptyTag(), label + " disabled");
            check(rec.isInactiveForCrafting(), label + " inactive for crafting");
            check(!rec.hasShapedDisplay(), label + " no shaped display");
            check(rec.isSpecial(), label + " special");
            check(!rec.showNotification(), label + " no notification");
            check(rec.placementInfo().isImpossibleToPlace(), label + " not placeable");
            check(rec.display().isEmpty(), label + " empty display");
            checkEq(0, countDisplays(rm, id), label + " RecipeManager display count 0");
        }

        private static List<Registry.PendingTags<?>> loadPendingFromDir(
            Path packDir, String packId, RegistryAccess regs
        ) {
            PackLocationInfo info = new PackLocationInfo(packId, Component.literal(packId), PackSource.WORLD, Optional.empty());
            try (MultiPackResourceManager rm = new MultiPackResourceManager(
                PackType.SERVER_DATA, List.of(new PathPackResources(info, packDir))
            )) {
                return TagLoader.loadTagsForExistingRegistries(rm, regs);
            }
        }

        private static Registry.PendingTags<Item> loadRecordedItemPendingTags(
            List<Path> packDirs, Registry<Item> itemReg
        ) {
            List<PackResources> packs = new ArrayList<>(packDirs.size());
            for (int i = 0; i < packDirs.size(); i++) {
                String id = "cond-pack-" + i;
                PackLocationInfo info = new PackLocationInfo(id, Component.literal(id), PackSource.WORLD, Optional.empty());
                packs.add(new PathPackResources(info, packDirs.get(i)));
            }
            Map<TagKey<Item>, List<Holder<Item>>> loaded;
            try (MultiPackResourceManager rm = new MultiPackResourceManager(PackType.SERVER_DATA, packs)) {
                loaded = TagLoader.loadTagsForRegistry(rm, Registries.ITEM, (id, req) -> itemReg.get(id));
            }
            return MarrowRecipeConditions.prepareTagReloadAndRecord(
                itemReg, new TagLoader.LoadResult<>(Registries.ITEM, loaded));
        }

        private static Recipe<?> parseConditionalRecipe(
            DynamicOps<JsonElement> ops, String id, String json
        ) {
            JsonElement elem = JsonParser.parseString(json);
            return MarrowRecipeConditions.parseRegistryElement(
                Recipe.DIRECT_CODEC, ops, elem, recipeKey(id)).getOrThrow();
        }

        private static String condJson(String... tags) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < tags.length; i++) {
                if (i > 0) sb.append(',');
                sb.append("{\"type\":\"marrow:tag_not_empty\",\"tag\":\"").append(tags[i]).append("\"}");
            }
            return sb.append(']').toString();
        }

        private static String shapedCondJson(String conds, String ingTag) {
            return "{\"type\":\"minecraft:crafting_shaped\",\"marrow:conditions\":" + conds
                + ",\"category\":\"equipment\",\"pattern\":[\"#\",\"|\"],"
                + "\"key\":{\"#\":\"" + ingTag + "\",\"|\":\"minecraft:stick\"},"
                + "\"result\":{\"id\":\"minecraft:iron_sword\"}}";
        }

        private static void testMarrowRecipeConditionsLifecycle(RegistryAccess.Frozen regs) throws Exception {
            Path pack1 = Files.createTempDirectory("marrow-pn1-945-p1-");
            Path pack2 = Files.createTempDirectory("marrow-pn1-945-p2-");
            Path layer0 = Files.createTempDirectory("marrow-pn1-945-l0-");
            Path layer1 = Files.createTempDirectory("marrow-pn1-945-l1-");
            Path modPack1 = Files.createTempDirectory("marrow-pn1-945-m1-");
            Path modPack2 = Files.createTempDirectory("marrow-pn1-945-m2-");
            try {
                // 5a. Initial world-load tags: populated, empty, optional-only, optional-mixed, nested.
                writeItemTag(pack1, "c", "ingots/constantan", "{\"values\":[\"minecraft:copper_ingot\"]}");
                writeItemTag(pack1, "c", "ingots/empty_tin", "{\"values\":[]}");
                writeItemTag(pack1, "c", "ingots/opt_missing",
                    "{\"values\":[{\"id\":\"absent:tin\",\"required\":false},"
                        + "{\"id\":\"#c:ingots/absent_nested\",\"required\":false}]}");
                writeItemTag(pack1, "c", "ingots/opt_mixed",
                    "{\"values\":[{\"id\":\"absent:tin\",\"required\":false},"
                        + "{\"id\":\"minecraft:gold_ingot\",\"required\":false}]}");
                writeItemTag(pack1, "c", "ingots/nested_ok", "{\"values\":[\"#c:ingots/constantan\"]}");
                writeItemTag(pack1, "c", "ingots/nested_empty", "{\"values\":[\"#c:ingots/empty_tin\"]}");
                writeItemTag(pack1, "c", "ingots/nested_req_missing", "{\"values\":[\"#c:ingots/does_not_exist\"]}");

                Registry.PendingTags<Item> pending1 = loadRecordedItemPendingTags(List.of(pack1), BuiltInRegistries.ITEM);
                HolderLookup.Provider lookup1 = HolderLookup.Provider.create(
                    TagLoader.buildUpdatedLookups(regs, List.of(pending1)).stream());
                TagKey<Item> constKey = TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("c", "ingots/constantan"));
                TagKey<Item> emptyTinKey = TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("c", "ingots/empty_tin"));
                check(!lookup1.lookupOrThrow(Registries.ITEM).get(constKey).orElseThrow().isBound(),
                    "i945: pending #c:ingots/constantan is unbound before apply()");
                RegistryOps<JsonElement> ops1 = RegistryOps.create(JsonOps.INSTANCE, lookup1);

                // Concurrent/isolated second PendingTags snapshot (e.g. in-flight or failed /reload)
                // must NOT overwrite or leak into pending1's lookup.
                writeItemTag(pack2, "c", "ingots/constantan", "{\"values\":[]}");
                writeItemTag(pack2, "c", "ingots/empty_tin", "{\"values\":[\"minecraft:iron_ingot\"]}");
                writeItemTag(pack2, "c", "ingots/missing_lead", "{\"values\":[\"minecraft:iron_ingot\"]}");
                Registry.PendingTags<Item> pending2 = loadRecordedItemPendingTags(List.of(pack2), BuiltInRegistries.ITEM);
                HolderLookup.Provider lookup2 = HolderLookup.Provider.create(
                    TagLoader.buildUpdatedLookups(regs, List.of(pending2)).stream());
                RegistryOps<JsonElement> ops2 = RegistryOps.create(JsonOps.INSTANCE, lookup2);

                // Verify marrow:conditions is stripped before decoder.parse and caller JsonObject is untouched.
                JsonObject callerObj = JsonParser.parseString(
                    shapedCondJson(condJson("c:ingots/constantan"), "#c:ingots/constantan")).getAsJsonObject();
                boolean[] sawStripped = { false };
                Decoder<Recipe<?>> spyDecoder = new Decoder<>() {
                    @Override
                    public <T> DataResult<com.mojang.datafixers.util.Pair<Recipe<?>, T>> decode(DynamicOps<T> o, T in) {
                        if (in instanceof JsonObject jo && !jo.has("marrow:conditions")) {
                            sawStripped[0] = true;
                        }
                        return Recipe.DIRECT_CODEC.decode(o, in);
                    }
                };
                Recipe<?> spied = MarrowRecipeConditions.parseRegistryElement(
                    spyDecoder, ops1, callerObj, recipeKey("demo:spy")).getOrThrow();
                check(spied instanceof ShapedRecipe, "i945: spy decoded real ShapedRecipe");
                check(sawStripped[0], "i945: marrow:conditions stripped before decoder.parse");
                check(callerObj.has("marrow:conditions"), "i945: caller JsonObject not mutated");

                // Non-RECIPE ResourceKey passes straight through untouched.
                boolean[] nonRecSawKey = { false };
                Decoder<String> passthrough = new Decoder<>() {
                    @Override
                    public <T> DataResult<com.mojang.datafixers.util.Pair<String, T>> decode(DynamicOps<T> o, T in) {
                        nonRecSawKey[0] = (in instanceof JsonObject jo) && jo.has("marrow:conditions");
                        return DataResult.success(com.mojang.datafixers.util.Pair.of("ok", o.empty()));
                    }
                };
                ResourceKey<?> lootKey = ResourceKey.create(Registries.LOOT_TABLE, Identifier.parse("demo:any"));
                checkEq("ok", MarrowRecipeConditions.parseRegistryElement(passthrough, ops1, callerObj, lootKey).getOrThrow(),
                    "i945: non-RECIPE key passes through");
                check(nonRecSawKey[0], "i945: non-RECIPE key keeps input untouched");

                // Non-RegistryOps and RegistryOps missing minecraft:item fail closed.
                check(MarrowRecipeConditions.parseRegistryElement(
                    Recipe.DIRECT_CODEC, JsonOps.INSTANCE, callerObj, recipeKey("demo:no_regops")).isError(),
                    "i945: non-RegistryOps fails closed");
                RegistryOps<JsonElement> emptyRegOps = RegistryOps.create(
                    JsonOps.INSTANCE, HolderLookup.Provider.create(Stream.empty()));
                check(MarrowRecipeConditions.parseRegistryElement(
                    Recipe.DIRECT_CODEC, emptyRegOps, callerObj, recipeKey("demo:no_item_lookup")).isError(),
                    "i945: RegistryOps without minecraft:item fails closed");

                // Malformed conditions fail closed with DataResult.error (including 65 entries, non-string primitives).
                String[] badConds = {
                    "null", "[]", "{}", "\"x\"", "true", "7", "[\"c:ingots/constantan\"]", "[{}]",
                    "[{\"type\":1,\"tag\":\"c:ingots/constantan\"}]",
                    "[{\"type\":\"marrow:mod_loaded\",\"tag\":\"c:ingots/constantan\"}]",
                    "[{\"type\":\"neoforge:tag_empty\",\"tag\":\"c:ingots/constantan\"}]",
                    "[{\"type\":\"forge:tag_empty\",\"tag\":\"c:ingots/constantan\"}]",
                    "[{\"type\":\"fabric:tags_populated\",\"tag\":\"c:ingots/constantan\"}]",
                    "[{\"type\":\"quilt:tags_populated\",\"tag\":\"c:ingots/constantan\"}]",
                    "[{\"type\":\"marrow:tag_not_empty\",\"tag\":false}]",
                    "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"planks\"}]",
                    "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"##c:ingots/constantan\"}]",
                    "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/../constantan\"}]",
                    "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"forge:ingots/constantan\"}]",
                    "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"#fabric:ingots/constantan\"}]",
                    "[{\"type\":\"marrow:tag_not_empty\",\"tag\":\"c:ingots/constantan\",\"invert\":true}]"
                };
                for (String bc : badConds) {
                    JsonElement badEl = JsonParser.parseString(shapedCondJson(bc, "#c:ingots/constantan"));
                    check(MarrowRecipeConditions.parseRegistryElement(
                        Recipe.DIRECT_CODEC, ops1, badEl, recipeKey("demo:bad")).isError(),
                        "i945: parseRegistryElement rejects " + bc);
                }
                String[] tags64 = new String[64];
                Arrays.fill(tags64, "c:ingots/constantan");
                String[] tags65 = new String[65];
                Arrays.fill(tags65, "c:ingots/constantan");
                check(parseConditionalRecipe(ops1, "demo:ok64",
                    shapedCondJson(condJson(tags64), "#c:ingots/constantan")) instanceof ShapedRecipe,
                    "i945: 64 conditions accepted");
                check(MarrowRecipeConditions.parseRegistryElement(
                    Recipe.DIRECT_CODEC, ops1,
                    JsonParser.parseString(shapedCondJson(condJson(tags65), "#c:ingots/constantan")),
                    recipeKey("demo:bad65")).isError(),
                    "i945: 65 conditions rejected");

                // Unrecorded unbound HolderSet.Named fails closed to disabled without throwing.
                List<Registry.PendingTags<?>> unrecorded = loadPendingFromDir(pack1, "unrecorded", regs);
                HolderLookup.Provider unrecLookup = HolderLookup.Provider.create(
                    TagLoader.buildUpdatedLookups(regs, unrecorded).stream());
                check(!unrecLookup.lookupOrThrow(Registries.ITEM).get(constKey).orElseThrow().isBound(),
                    "i945: unrecorded tag is unbound");
                Recipe<?> unrecParsed = parseConditionalRecipe(
                    RegistryOps.create(JsonOps.INSTANCE, unrecLookup), "demo:unrec",
                    shapedCondJson(condJson("c:ingots/constantan"), "#c:ingots/constantan"));
                check(unrecParsed instanceof MarrowCustomRecipe mcr && mcr.isDisabledByEmptyTag() && mcr.isSpecial(),
                    "i945: unrecorded unbound tag fails closed without throwing");

                // 5b. Decode all tag shapes and vanilla recipe types against ops1 (while pending2 is also alive).
                Map<String, Recipe<?>> recs1 = new LinkedHashMap<>();
                recs1.put("demo:shaped_ok", parseConditionalRecipe(ops1, "demo:shaped_ok",
                    shapedCondJson(condJson("c:ingots/constantan"), "#c:ingots/constantan")));
                recs1.put("demo:shapeless_hash_ok", parseConditionalRecipe(ops1, "demo:shapeless_hash_ok",
                    "{\"type\":\"minecraft:crafting_shapeless\",\"marrow:conditions\":" + condJson("#c:ingots/constantan")
                        + ",\"ingredients\":[\"#c:ingots/constantan\"],\"result\":{\"id\":\"minecraft:iron_nugget\"}}"));
                recs1.put("demo:smelt_ok", parseConditionalRecipe(ops1, "demo:smelt_ok",
                    "{\"type\":\"minecraft:smelting\",\"marrow:conditions\":" + condJson("c:ingots/constantan")
                        + ",\"ingredient\":\"#c:ingots/constantan\",\"result\":{\"id\":\"minecraft:gold_nugget\"},\"experience\":0.5,\"cookingtime\":200}"));
                recs1.put("demo:blast_ok", parseConditionalRecipe(ops1, "demo:blast_ok",
                    "{\"type\":\"minecraft:blasting\",\"marrow:conditions\":" + condJson("c:ingots/constantan")
                        + ",\"ingredient\":\"#c:ingots/constantan\",\"result\":{\"id\":\"minecraft:gold_nugget\"},\"experience\":0.5,\"cookingtime\":100}"));
                recs1.put("demo:stonecut_ok", parseConditionalRecipe(ops1, "demo:stonecut_ok",
                    "{\"type\":\"minecraft:stonecutting\",\"marrow:conditions\":" + condJson("c:ingots/constantan")
                        + ",\"ingredient\":\"#c:ingots/constantan\",\"result\":{\"id\":\"minecraft:iron_nugget\"}}"));
                recs1.put("demo:smith_ok", parseConditionalRecipe(ops1, "demo:smith_ok",
                    "{\"type\":\"minecraft:smithing_transform\",\"marrow:conditions\":" + condJson("c:ingots/constantan")
                        + ",\"template\":\"minecraft:netherite_upgrade_smithing_template\","
                        + "\"base\":\"minecraft:diamond_sword\",\"addition\":\"#c:ingots/constantan\","
                        + "\"result\":{\"id\":\"minecraft:netherite_sword\"}}"));
                recs1.put("demo:opt_mixed_ok", parseConditionalRecipe(ops1, "demo:opt_mixed_ok",
                    shapedCondJson(condJson("c:ingots/opt_mixed"), "#c:ingots/opt_mixed")));
                recs1.put("demo:nested_ok", parseConditionalRecipe(ops1, "demo:nested_ok",
                    shapedCondJson(condJson("c:ingots/nested_ok"), "#c:ingots/nested_ok")));
                recs1.put("demo:multi_ok", parseConditionalRecipe(ops1, "demo:multi_ok",
                    shapedCondJson(condJson("c:ingots/constantan", "#c:ingots/nested_ok"), "#c:ingots/constantan")));

                // Disabled recipes (including smelting/blasting/stonecutting/smithing with a real item
                // ingredient gated on an empty tag, to prove they are excluded from property sets too).
                recs1.put("demo:empty_tin", parseConditionalRecipe(ops1, "demo:empty_tin",
                    shapedCondJson(condJson("c:ingots/empty_tin"), "#c:ingots/empty_tin")));
                recs1.put("demo:missing_lead", parseConditionalRecipe(ops1, "demo:missing_lead",
                    shapedCondJson(condJson("c:ingots/missing_lead"), "#c:ingots/missing_lead")));
                recs1.put("demo:opt_missing", parseConditionalRecipe(ops1, "demo:opt_missing",
                    shapedCondJson(condJson("c:ingots/opt_missing"), "#c:ingots/opt_missing")));
                recs1.put("demo:nested_empty", parseConditionalRecipe(ops1, "demo:nested_empty",
                    shapedCondJson(condJson("c:ingots/nested_empty"), "#c:ingots/nested_empty")));
                recs1.put("demo:nested_req_missing", parseConditionalRecipe(ops1, "demo:nested_req_missing",
                    shapedCondJson(condJson("c:ingots/nested_req_missing"), "#c:ingots/nested_req_missing")));
                recs1.put("demo:multi_empty", parseConditionalRecipe(ops1, "demo:multi_empty",
                    shapedCondJson(condJson("c:ingots/constantan", "c:ingots/empty_tin"), "#c:ingots/empty_tin")));
                recs1.put("demo:multi_missing", parseConditionalRecipe(ops1, "demo:multi_missing",
                    shapedCondJson(condJson("c:ingots/constantan", "c:ingots/missing_lead"), "#c:ingots/missing_lead")));
                recs1.put("demo:smelt_off", parseConditionalRecipe(ops1, "demo:smelt_off",
                    "{\"type\":\"minecraft:smelting\",\"marrow:conditions\":" + condJson("c:ingots/empty_tin")
                        + ",\"ingredient\":\"minecraft:emerald\",\"result\":{\"id\":\"minecraft:diamond\"},\"cookingtime\":200}"));
                recs1.put("demo:blast_off", parseConditionalRecipe(ops1, "demo:blast_off",
                    "{\"type\":\"minecraft:blasting\",\"marrow:conditions\":" + condJson("c:ingots/empty_tin")
                        + ",\"ingredient\":\"minecraft:emerald\",\"result\":{\"id\":\"minecraft:diamond\"},\"cookingtime\":100}"));
                recs1.put("demo:stonecut_off", parseConditionalRecipe(ops1, "demo:stonecut_off",
                    "{\"type\":\"minecraft:stonecutting\",\"marrow:conditions\":" + condJson("c:ingots/empty_tin")
                        + ",\"ingredient\":\"minecraft:emerald\",\"result\":{\"id\":\"minecraft:diamond\"}}"));
                recs1.put("demo:smith_off", parseConditionalRecipe(ops1, "demo:smith_off",
                    "{\"type\":\"minecraft:smithing_transform\",\"marrow:conditions\":" + condJson("c:ingots/empty_tin")
                        + ",\"template\":\"minecraft:netherite_upgrade_smithing_template\","
                        + "\"base\":\"minecraft:emerald\",\"addition\":\"minecraft:emerald\","
                        + "\"result\":{\"id\":\"minecraft:diamond\"}}"));

                // Active recipes are real unmodified vanilla classes (zero wrapper, zero FFM).
                check(recs1.get("demo:shaped_ok") instanceof ShapedRecipe, "i945: real ShapedRecipe");
                check(recs1.get("demo:shapeless_hash_ok") instanceof ShapelessRecipe, "i945: real ShapelessRecipe");
                check(recs1.get("demo:smelt_ok") instanceof SmeltingRecipe, "i945: real SmeltingRecipe");
                check(recs1.get("demo:blast_ok") instanceof BlastingRecipe, "i945: real BlastingRecipe");
                check(recs1.get("demo:stonecut_ok") instanceof StonecutterRecipe, "i945: real StonecutterRecipe");
                check(recs1.get("demo:smith_ok") instanceof SmithingTransformRecipe, "i945: real SmithingTransformRecipe");

                // Build RecipeManager BEFORE PendingTags.apply(), plus a recipe_unlocked advancement
                // referencing the disabled demo:empty_tin recipe (mirrors RELOADABLE_REGISTRIES).
                HolderLookup.Provider full1 = withRecipes(lookup1, recs1);
                RecipeManager rm1 = new RecipeManager(full1);

                JsonElement advJson = JsonParser.parseString(
                    "{\"criteria\":{\"has_the_recipe\":{\"trigger\":\"minecraft:recipe_unlocked\","
                        + "\"conditions\":{\"recipes\":[\"demo:empty_tin\"]}}},"
                        + "\"requirements\":[[\"has_the_recipe\"]],"
                        + "\"rewards\":{\"recipes\":[\"demo:empty_tin\"]}}");
                Advancement adv = Advancement.CODEC.parse(RegistryOps.create(JsonOps.INSTANCE, full1), advJson).getOrThrow();
                MappedRegistry<Advancement> advReg = new MappedRegistry<>(Registries.ADVANCEMENT, Lifecycle.stable());
                advReg.register(ResourceKey.create(Registries.ADVANCEMENT, Identifier.parse("demo:recipes/empty_tin")),
                    adv, RegistrationInfo.BUILT_IN);
                advReg.freeze();
                ServerAdvancementManager sam = new ServerAdvancementManager(
                    HolderLookup.Provider.create(Stream.concat(full1.listRegistries(), Stream.of(advReg))));
                check(sam.get(Identifier.parse("demo:recipes/empty_tin")) != null,
                    "i945: recipe_unlocked advancement referencing disabled recipe loads cleanly");

                // Now bind tags and finalize recipes.
                pending1.apply();
                rm1.finalizeRecipeLoading(FeatureFlags.DEFAULT_FLAGS);

                Set<ResourceKey<Recipe<?>>> learnable1 = new HashSet<>();
                for (RecipeHolder<?> h : rm1.getLearnableRecipes()) {
                    learnable1.add(h.id());
                }
                for (String id : List.of(
                    "demo:shaped_ok", "demo:shapeless_hash_ok", "demo:smelt_ok", "demo:blast_ok",
                    "demo:stonecut_ok", "demo:smith_ok", "demo:opt_mixed_ok", "demo:nested_ok", "demo:multi_ok"
                )) {
                    check(learnable1.contains(recipeKey(id)), "i945: active in learnableRecipes: " + id);
                    checkEq(1, countDisplays(rm1, id), "i945: active display count 1: " + id);
                }
                List<String> offIds = List.of(
                    "demo:empty_tin", "demo:missing_lead", "demo:opt_missing", "demo:nested_empty",
                    "demo:nested_req_missing", "demo:multi_empty", "demo:multi_missing",
                    "demo:smelt_off", "demo:blast_off", "demo:stonecut_off", "demo:smith_off"
                );
                for (String id : offIds) {
                    Recipe<?> r = recs1.get(id);
                    check(r instanceof MarrowCustomRecipe, "i945: disabled placeholder for " + id);
                    assertRecipeDisabled(rm1, (MarrowCustomRecipe) r, id, "i945 " + id);
                    check(!learnable1.contains(recipeKey(id)), "i945: excluded from learnableRecipes: " + id);
                    check(rm1.byKey(recipeKey(id)).isPresent(), "i945: stays bound in byKey for saved books: " + id);
                }

                ItemStack copper = new ItemStack(Items.COPPER_INGOT);
                ItemStack emerald = new ItemStack(Items.EMERALD);
                check(rm1.propertySet(RecipePropertySet.FURNACE_INPUT).test(copper), "i945: active smelt in FURNACE_INPUT");
                check(!rm1.propertySet(RecipePropertySet.FURNACE_INPUT).test(emerald), "i945: disabled smelt not in FURNACE_INPUT");
                check(rm1.propertySet(RecipePropertySet.BLAST_FURNACE_INPUT).test(copper), "i945: active blast in BLAST_FURNACE_INPUT");
                check(!rm1.propertySet(RecipePropertySet.BLAST_FURNACE_INPUT).test(emerald), "i945: disabled blast not in BLAST_FURNACE_INPUT");
                check(rm1.propertySet(RecipePropertySet.SMITHING_ADDITION).test(copper), "i945: active smith in SMITHING_ADDITION");
                check(!rm1.propertySet(RecipePropertySet.SMITHING_ADDITION).test(emerald), "i945: disabled smith not in SMITHING_ADDITION");
                check(rm1.stonecutterRecipes().acceptsInput(copper), "i945: active stonecut registered");
                check(!rm1.stonecutterRecipes().acceptsInput(emerald), "i945: disabled stonecut excluded");

                // ServerRecipeBook skips awarding disabled recipes and preserves previously-known keys cleanly.
                ServerRecipeBook book = new ServerRecipeBook(rm1::listDisplaysForRecipe);
                RecipeHolder<?> offHolder = rm1.byKey(recipeKey("demo:empty_tin")).orElseThrow();
                checkEq(0, book.addRecipes(List.of(offHolder), null), "i945: ServerRecipeBook.addRecipes skips disabled");
                book.loadUntrusted(
                    new ServerRecipeBook.Packed(new RecipeBookSettings(), List.of(recipeKey("demo:empty_tin")), List.of()),
                    k -> rm1.byKey(k).isPresent());
                check(book.contains(recipeKey("demo:empty_tin")), "i945: saved key retained without error");

                // Already-bound RegistryAccess (no PendingTags entry) evaluates directly against bound tags.
                RegistryOps<JsonElement> boundOps = RegistryOps.create(JsonOps.INSTANCE, regs);
                check(parseConditionalRecipe(boundOps, "demo:bound_ok",
                    shapedCondJson(condJson("c:ingots/constantan"), "#c:ingots/constantan")) instanceof ShapedRecipe,
                    "i945: bound RegistryAccess accepts populated tag");
                check(parseConditionalRecipe(boundOps, "demo:bound_empty",
                    shapedCondJson(condJson("c:ingots/empty_tin"), "#c:ingots/empty_tin")) instanceof MarrowCustomRecipe,
                    "i945: bound RegistryAccess disables empty tag");
                check(parseConditionalRecipe(boundOps, "demo:bound_missing",
                    shapedCondJson(condJson("c:ingots/missing_lead"), "#c:ingots/missing_lead")) instanceof MarrowCustomRecipe,
                    "i945: bound RegistryAccess disables missing tag");

                // 5c. /reload using pending2: constantan->empty, empty_tin->populated, missing_lead->populated, opt_mixed->missing.
                check(!lookup2.lookupOrThrow(Registries.ITEM).get(emptyTinKey).orElseThrow().isBound(),
                    "i945: reload empty_tin starts unbound");
                Map<String, Recipe<?>> recs2 = new LinkedHashMap<>();
                recs2.put("demo:constantan", parseConditionalRecipe(ops2, "demo:constantan",
                    shapedCondJson(condJson("c:ingots/constantan"), "#c:ingots/constantan")));
                recs2.put("demo:empty_tin", parseConditionalRecipe(ops2, "demo:empty_tin",
                    shapedCondJson(condJson("c:ingots/empty_tin"), "#c:ingots/empty_tin")));
                recs2.put("demo:missing_lead", parseConditionalRecipe(ops2, "demo:missing_lead",
                    shapedCondJson(condJson("c:ingots/missing_lead"), "#c:ingots/missing_lead")));
                recs2.put("demo:opt_mixed", parseConditionalRecipe(ops2, "demo:opt_mixed",
                    shapedCondJson(condJson("c:ingots/opt_mixed"), "#c:ingots/opt_mixed")));
                RecipeManager rm2 = new RecipeManager(withRecipes(lookup2, recs2));
                pending2.apply();
                rm2.finalizeRecipeLoading(FeatureFlags.DEFAULT_FLAGS);
                check(recs2.get("demo:constantan") instanceof MarrowCustomRecipe && countDisplays(rm2, "demo:constantan") == 0,
                    "i945: reload constantan->empty disabled");
                check(recs2.get("demo:empty_tin") instanceof ShapedRecipe && countDisplays(rm2, "demo:empty_tin") == 1,
                    "i945: reload empty_tin->populated active");
                check(recs2.get("demo:missing_lead") instanceof ShapedRecipe && countDisplays(rm2, "demo:missing_lead") == 1,
                    "i945: reload missing_lead->populated active");
                check(recs2.get("demo:opt_mixed") instanceof MarrowCustomRecipe && countDisplays(rm2, "demo:opt_mixed") == 0,
                    "i945: reload opt_mixed->missing disabled");

                // 5d. Stacked data layers (layer 0 empty stub + layer 1 populates it; layer 1 replace:true clears another).
                writeItemTag(layer0, "c", "ingots/layered_on", "{\"values\":[]}");
                writeItemTag(layer0, "c", "ingots/layered_off", "{\"values\":[\"minecraft:iron_ingot\"]}");
                writeItemTag(layer1, "c", "ingots/layered_on", "{\"values\":[\"minecraft:copper_ingot\"]}");
                writeItemTag(layer1, "c", "ingots/layered_off", "{\"replace\":true,\"values\":[]}");
                Registry.PendingTags<Item> layerPending = loadRecordedItemPendingTags(
                    List.of(layer0, layer1), BuiltInRegistries.ITEM);
                HolderLookup.Provider layerLookup = HolderLookup.Provider.create(
                    TagLoader.buildUpdatedLookups(regs, List.of(layerPending)).stream());
                RegistryOps<JsonElement> layerOps = RegistryOps.create(JsonOps.INSTANCE, layerLookup);
                check(parseConditionalRecipe(layerOps, "demo:l_on",
                    shapedCondJson(condJson("c:ingots/layered_on"), "#c:ingots/layered_on")) instanceof ShapedRecipe,
                    "i945: stacked layer 1 populating tag enables recipe");
                check(parseConditionalRecipe(layerOps, "demo:l_off",
                    shapedCondJson(condJson("c:ingots/layered_off"), "#c:ingots/layered_off")) instanceof MarrowCustomRecipe,
                    "i945: stacked layer 1 replace:true empty disables recipe");
                layerPending.apply();

                // 5e. Mod-namespaced item + frozenTags reused across prepareTagReload (empty->populated->empty).
                MappedRegistry<Item> modItemReg = new MappedRegistry<>(Registries.ITEM, Lifecycle.stable());
                modItemReg.register(
                    ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("othermod", "constantan_ingot")),
                    Items.COPPER_INGOT,
                    RegistrationInfo.BUILT_IN);
                TagKey<Item> frozenKey = TagKey.create(
                    Registries.ITEM, Identifier.fromNamespaceAndPath("c", "ingots/frozen_constantan"));
                HolderSet.Named<Item> frozenNamed = modItemReg.createRegistrationLookup().getOrThrow(frozenKey);
                modItemReg.bindAllTagsToEmpty();
                modItemReg.freeze();
                check(frozenNamed.isBound() && frozenNamed.size() == 0, "i945: frozenTags starts bound-empty");

                writeItemTag(modPack1, "c", "ingots/constantan", "{\"values\":[\"othermod:constantan_ingot\"]}");
                writeItemTag(modPack1, "c", "ingots/frozen_constantan", "{\"values\":[\"#c:ingots/constantan\"]}");
                Registry.PendingTags<Item> mp1 = loadRecordedItemPendingTags(List.of(modPack1), modItemReg);
                HolderLookup.Provider ml1 = HolderLookup.Provider.create(Stream.of(mp1.lookup()));
                RegistryOps<JsonElement> mo1 = RegistryOps.create(JsonOps.INSTANCE, ml1);
                Recipe<?> modRec1 = parseConditionalRecipe(mo1, "demo:mod_const",
                    shapedCondJson(condJson("c:ingots/constantan"), "#c:ingots/constantan"));
                Recipe<?> frozenRec1 = parseConditionalRecipe(mo1, "demo:frozen_const",
                    shapedCondJson(condJson("c:ingots/frozen_constantan"), "#c:ingots/frozen_constantan"));
                check(modRec1 instanceof ShapedRecipe, "i945: mod-item tag enables real ShapedRecipe before apply()");
                check(frozenRec1 instanceof ShapedRecipe, "i945: frozenTags empty->populated uses new LoadResult, not stale empty");
                RecipeManager mrm1 = new RecipeManager(withRecipes(ml1, Map.of(
                    "demo:mod_const", modRec1, "demo:frozen_const", frozenRec1)));
                mp1.apply();
                mrm1.finalizeRecipeLoading(FeatureFlags.DEFAULT_FLAGS);
                checkEq(1, countDisplays(mrm1, "demo:mod_const"), "i945: mod_const display 1");
                checkEq(1, countDisplays(mrm1, "demo:frozen_const"), "i945: frozen_const display 1");

                // Now frozenNamed is bound NON-empty; reload with empty frozen_constantan must disable it before apply().
                check(frozenNamed.isBound() && frozenNamed.size() == 1, "i945: frozenTags now bound non-empty");
                writeItemTag(modPack2, "c", "ingots/frozen_constantan", "{\"values\":[]}");
                Registry.PendingTags<Item> mp2 = loadRecordedItemPendingTags(List.of(modPack2), modItemReg);
                HolderLookup.Provider ml2 = HolderLookup.Provider.create(Stream.of(mp2.lookup()));
                Recipe<?> frozenRec2 = parseConditionalRecipe(
                    RegistryOps.create(JsonOps.INSTANCE, ml2), "demo:frozen_const",
                    shapedCondJson(condJson("c:ingots/frozen_constantan"), "#c:ingots/frozen_constantan"));
                check(frozenRec2 instanceof MarrowCustomRecipe mcr2 && mcr2.isDisabledByEmptyTag(),
                    "i945: frozenTags populated->empty uses new LoadResult, not stale non-empty");
                mp2.apply();
            } finally {
                deleteTree(pack1);
                deleteTree(pack2);
                deleteTree(layer0);
                deleteTree(layer1);
                deleteTree(modPack1);
                deleteTree(modPack2);
            }
        }

        private static void testRequireNonEmptyTagsLifecycle(RegistryAccess.Frozen regs) throws Exception {
            Path pack1 = Files.createTempDirectory("marrow-pn1-tags1-");
            Path pack2 = Files.createTempDirectory("marrow-pn1-tags2-");
            Path modPack = Files.createTempDirectory("marrow-pn1-modtags-");
            try {
                // Initial world-load tag set: populated, empty, optional-only, optional-mixed, nested.
                writeItemTag(pack1, "c", "ingots/bronze", "{\"values\":[\"minecraft:copper_ingot\"]}");
                writeItemTag(pack1, "c", "ingots/empty_tin", "{\"values\":[]}");
                writeItemTag(pack1, "c", "ingots/optional_missing_only",
                    "{\"values\":[{\"id\":\"missingmod:tin_ingot\",\"required\":false},"
                        + "{\"id\":\"#c:ingots/missing_nested\",\"required\":false}]}");
                writeItemTag(pack1, "c", "ingots/optional_mixed",
                    "{\"values\":[{\"id\":\"missingmod:bronze_ingot\",\"required\":false},"
                        + "{\"id\":\"minecraft:gold_ingot\",\"required\":false}]}");
                writeItemTag(pack1, "c", "ingots/nested_populated",
                    "{\"values\":[\"#c:ingots/bronze\"]}");
                writeItemTag(pack1, "c", "ingots/nested_empty",
                    "{\"values\":[\"#c:ingots/empty_tin\"]}");
                writeItemTag(pack1, "c", "ingots/nested_missing_required",
                    "{\"values\":[\"#c:ingots/does_not_exist\"]}");

                // Exact WorldLoader / ReloadableServerResources order: load pending tags, decode recipes,
                // construct RecipeManager BEFORE PendingTags.apply(), then apply() and finalizeRecipeLoading().
                List<Registry.PendingTags<?>> pending1 = loadPendingFromDir(pack1, "test-pack-1", regs);
                HolderLookup.Provider pendingLookup1 = HolderLookup.Provider.create(
                    TagLoader.buildUpdatedLookups(regs, pending1).stream());
                TagKey<Item> bronzeKey = TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("c", "ingots/bronze"));
                TagKey<Item> emptyTinKey = TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("c", "ingots/empty_tin"));
                HolderSet.Named<Item> bronzeNamed1 = pendingLookup1.lookupOrThrow(Registries.ITEM).get(bronzeKey).orElseThrow();
                check(!bronzeNamed1.isBound(), "pending #c:ingots/bronze starts unbound before apply()");

                RegistryOps<JsonElement> ops1 = RegistryOps.create(JsonOps.INSTANCE, pendingLookup1);

                Map<String, MarrowCustomRecipe> recs1 = new LinkedHashMap<>();
                recs1.put("ironjetpacks:bronze", parseTagRecipe(ops1, "ironjetpacks:bronze", "#c:ingots/bronze"));
                recs1.put("ironjetpacks:empty_tin", parseTagRecipe(ops1, "ironjetpacks:empty_tin", "#c:ingots/empty_tin"));
                recs1.put("ironjetpacks:opt_missing", parseTagRecipe(ops1, "ironjetpacks:opt_missing", "#c:ingots/optional_missing_only"));
                recs1.put("ironjetpacks:opt_mixed", parseTagRecipe(ops1, "ironjetpacks:opt_mixed", "#c:ingots/optional_mixed"));
                recs1.put("ironjetpacks:nested_ok", parseTagRecipe(ops1, "ironjetpacks:nested_ok", "#c:ingots/nested_populated"));
                recs1.put("ironjetpacks:nested_empty", parseTagRecipe(ops1, "ironjetpacks:nested_empty", "#c:ingots/nested_empty"));
                recs1.put("ironjetpacks:nested_req_missing", parseTagRecipe(ops1, "ironjetpacks:nested_req_missing", "#c:ingots/nested_missing_required"));
                recs1.put("ironjetpacks:missing_lead", parseTagRecipe(ops1, "ironjetpacks:missing_lead", "#c:ingots/missing_lead"));
                recs1.put("ironjetpacks:multi_ok", parseTwoTagRecipe(ops1, "ironjetpacks:multi_ok", "#c:ingots/bronze", "#c:ingots/nested_populated"));
                recs1.put("ironjetpacks:multi_empty", parseTwoTagRecipe(ops1, "ironjetpacks:multi_empty", "#c:ingots/bronze", "#c:ingots/empty_tin"));
                recs1.put("ironjetpacks:multi_missing", parseTwoTagRecipe(ops1, "ironjetpacks:multi_missing", "#c:ingots/bronze", "#c:ingots/missing_lead"));

                // Must NOT throw IllegalStateException: Trying to access unbound tag.
                RecipeManager rm1 = new RecipeManager(withRecipes(pendingLookup1, recs1));

                // Malformed tag IDs and missing pattern must still fail loudly (order-independent).
                JsonElement badAfterMissing = JsonParser.parseString(
                    "{\"id\":\"t:bad_tag\",\"require_non_empty_tags\":true,\"pattern\":[\"AB\"],"
                        + "\"key\":{\"A\":\"#c:ingots/missing_lead\",\"B\":\"#c:BAD TAG!\"},"
                        + "\"result\":{\"id\":\"minecraft:stick\"}}");
                check(MarrowCustomRecipe.MAP_CODEC.codec().parse(ops1, badAfterMissing).isError(),
                    "malformed tag ID after missing tag still fails");
                JsonElement missingPatWithMissingTag = JsonParser.parseString(
                    "{\"id\":\"t:no_pat\",\"require_non_empty_tags\":true,"
                        + "\"key\":{\"I\":\"#c:ingots/missing_lead\"},"
                        + "\"result\":{\"id\":\"minecraft:stick\"}}");
                check(MarrowCustomRecipe.MAP_CODEC.codec().parse(ops1, missingPatWithMissingTag).isError(),
                    "missing pattern with missing tag still fails");
                Set<ResourceKey<Recipe<?>>> learnable1 = new HashSet<>();
                for (RecipeHolder<?> h : rm1.getLearnableRecipes()) {
                    learnable1.add(h.id());
                }
                check(learnable1.contains(recipeKey("ironjetpacks:bronze")), "unbound bronze kept in learnableRecipes");
                check(learnable1.contains(recipeKey("ironjetpacks:nested_ok")), "unbound nested_ok kept in learnableRecipes");
                check(learnable1.contains(recipeKey("ironjetpacks:opt_mixed")), "unbound opt_mixed kept in learnableRecipes");
                check(!learnable1.contains(recipeKey("ironjetpacks:missing_lead")), "missing_lead excluded from learnableRecipes");
                check(!learnable1.contains(recipeKey("ironjetpacks:nested_req_missing")), "nested_req_missing excluded from learnableRecipes");

                // Pre-bind calls on placementInfo(), display(), assemble(), getRemainingItems() must not throw
                // or poison cachedPlacement, and crafting evaluation fails closed while unbound.
                check(!MarrowCustomRecipe.isHolderSetBoundAndEmpty(null), "null HolderSet not bound-empty");
                check(MarrowCustomRecipe.ingredientHolderSet(null) == null, "null Ingredient has null HolderSet");
                check(!MarrowCustomRecipe.isHolderSetBoundAndEmpty(bronzeNamed1), "unbound Named not bound-empty");
                MarrowCustomRecipe bronze1 = recs1.get("ironjetpacks:bronze");
                check(bronze1.isInactiveForCrafting(), "pre-bind require_non_empty_tags is inactive for crafting");
                check(bronze1.placementInfo().isImpossibleToPlace(), "pre-bind placementInfo returns NOT_PLACEABLE");
                checkEq(1, bronze1.display().size(), "pre-bind display() succeeds without reading tag contents");
                CraftingInput sampleInput = CraftingInput.of(1, 1, List.of(new ItemStack(Items.COPPER_INGOT)));
                check(bronze1.assemble(sampleInput).isEmpty(), "pre-bind assemble fails closed");
                checkEq(1, bronze1.getRemainingItems(sampleInput).size(), "pre-bind getRemainingItems returns default reminder");

                // Bind tags (mirrors ReloadableServerResources.updateComponentsAndStaticRegistryTags)
                // and finalize recipes (mirrors MinecraftServer.<init> / reloadResources).
                pending1.forEach(Registry.PendingTags::apply);
                check(bronzeNamed1.isBound() && bronzeNamed1.size() == 1, "bronze tag bound with 1 item");
                rm1.finalizeRecipeLoading(FeatureFlags.DEFAULT_FLAGS);

                assertRecipeActive(rm1, recs1.get("ironjetpacks:bronze"), "ironjetpacks:bronze", "bronze");
                assertRecipeActive(rm1, recs1.get("ironjetpacks:opt_mixed"), "ironjetpacks:opt_mixed", "opt_mixed");
                assertRecipeActive(rm1, recs1.get("ironjetpacks:nested_ok"), "ironjetpacks:nested_ok", "nested_ok");
                assertRecipeActive(rm1, recs1.get("ironjetpacks:multi_ok"), "ironjetpacks:multi_ok", "multi_ok");

                List<String> disabledIds1 = List.of(
                    "ironjetpacks:empty_tin",
                    "ironjetpacks:opt_missing",
                    "ironjetpacks:nested_empty",
                    "ironjetpacks:nested_req_missing",
                    "ironjetpacks:missing_lead",
                    "ironjetpacks:multi_empty",
                    "ironjetpacks:multi_missing"
                );
                for (String id : disabledIds1) {
                    assertRecipeDisabled(rm1, recs1.get(id), id, id);
                }

                // ServerRecipeBook.addRecipes re-checks isSpecial(), so empty-tag entries present in
                // learnableRecipes are never awarded or sent to players on /recipe give @s *.
                List<RecipeHolder<?>> disabledLearnable = rm1.getLearnableRecipes().stream()
                    .filter(h -> disabledIds1.contains(h.id().identifier().toString()))
                    .toList();
                check(!disabledLearnable.isEmpty(), "empty-tag recipes were captured pre-bind in learnableRecipes");
                ServerRecipeBook book = new ServerRecipeBook(rm1::listDisplaysForRecipe);
                checkEq(0, book.addRecipes(disabledLearnable, null), "ServerRecipeBook skips bound-empty recipes");

                // STREAM_CODEC round-trip preserves both active and bound-empty disabled states
                // (Ingredient.OPTIONAL_CONTENTS_STREAM_CODEC must not turn an empty tag into an empty slot).
                RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), regs);
                try {
                    MarrowCustomRecipe.STREAM_CODEC.encode(buf, bronze1);
                    MarrowCustomRecipe netBronze = MarrowCustomRecipe.STREAM_CODEC.decode(buf);
                    check(!netBronze.isDisabledByEmptyTag() && netBronze.hasShapedDisplay(),
                        "STREAM_CODEC preserves active tag recipe");

                    buf.clear();
                    MarrowCustomRecipe.STREAM_CODEC.encode(buf, recs1.get("ironjetpacks:empty_tin"));
                    MarrowCustomRecipe netEmpty = MarrowCustomRecipe.STREAM_CODEC.decode(buf);
                    check(netEmpty.isDisabledByEmptyTag() && netEmpty.isSpecial() && !netEmpty.hasShapedDisplay(),
                        "STREAM_CODEC preserves bound-empty disabled recipe");
                } finally {
                    buf.release();
                }

                // MAP_CODEC round-trip on bound registry preserves active and bound-empty states.
                RegistryOps<JsonElement> boundOps = RegistryOps.create(JsonOps.INSTANCE, regs);
                JsonElement encBronze = MarrowCustomRecipe.MAP_CODEC.codec().encodeStart(boundOps, bronze1).getOrThrow();
                MarrowCustomRecipe decBronze = MarrowCustomRecipe.MAP_CODEC.codec().parse(boundOps, encBronze).getOrThrow();
                check(!decBronze.isDisabledByEmptyTag() && decBronze.hasShapedDisplay(), "MAP_CODEC keeps active tag recipe");
                JsonElement encEmpty = MarrowCustomRecipe.MAP_CODEC.codec()
                    .encodeStart(boundOps, recs1.get("ironjetpacks:empty_tin")).getOrThrow();
                MarrowCustomRecipe decEmpty = MarrowCustomRecipe.MAP_CODEC.codec().parse(boundOps, encEmpty).getOrThrow();
                check(decEmpty.isDisabledByEmptyTag() && decEmpty.isSpecial(), "MAP_CODEC keeps bound-empty disabled recipe");

                // Simulate /reload: bronze becomes empty, empty_tin becomes populated, missing_lead appears,
                // optional_mixed is removed.
                writeItemTag(pack2, "c", "ingots/bronze", "{\"values\":[]}");
                writeItemTag(pack2, "c", "ingots/empty_tin", "{\"values\":[\"minecraft:iron_ingot\"]}");
                writeItemTag(pack2, "c", "ingots/missing_lead", "{\"values\":[\"minecraft:iron_ingot\"]}");

                List<Registry.PendingTags<?>> pending2 = loadPendingFromDir(pack2, "test-pack-2", regs);
                HolderLookup.Provider pendingLookup2 = HolderLookup.Provider.create(
                    TagLoader.buildUpdatedLookups(regs, pending2).stream());
                check(!pendingLookup2.lookupOrThrow(Registries.ITEM).get(bronzeKey).orElseThrow().isBound(),
                    "reload pending #c:ingots/bronze starts unbound");
                check(!pendingLookup2.lookupOrThrow(Registries.ITEM).get(emptyTinKey).orElseThrow().isBound(),
                    "reload pending #c:ingots/empty_tin starts unbound");

                RegistryOps<JsonElement> ops2 = RegistryOps.create(JsonOps.INSTANCE, pendingLookup2);
                Map<String, MarrowCustomRecipe> recs2 = new LinkedHashMap<>();
                recs2.put("ironjetpacks:bronze", parseTagRecipe(ops2, "ironjetpacks:bronze", "#c:ingots/bronze"));
                recs2.put("ironjetpacks:empty_tin", parseTagRecipe(ops2, "ironjetpacks:empty_tin", "#c:ingots/empty_tin"));
                recs2.put("ironjetpacks:missing_lead", parseTagRecipe(ops2, "ironjetpacks:missing_lead", "#c:ingots/missing_lead"));
                recs2.put("ironjetpacks:opt_mixed", parseTagRecipe(ops2, "ironjetpacks:opt_mixed", "#c:ingots/optional_mixed"));

                RecipeManager rm2 = new RecipeManager(withRecipes(pendingLookup2, recs2));
                pending2.forEach(Registry.PendingTags::apply);
                rm2.finalizeRecipeLoading(FeatureFlags.DEFAULT_FLAGS);

                assertRecipeDisabled(rm2, recs2.get("ironjetpacks:bronze"), "ironjetpacks:bronze", "reload bronze->empty");
                assertRecipeActive(rm2, recs2.get("ironjetpacks:empty_tin"), "ironjetpacks:empty_tin", "reload empty_tin->populated");
                assertRecipeActive(rm2, recs2.get("ironjetpacks:missing_lead"), "ironjetpacks:missing_lead", "reload missing_lead->populated");
                assertRecipeDisabled(rm2, recs2.get("ironjetpacks:opt_mixed"), "ironjetpacks:opt_mixed", "reload opt_mixed->missing");

                // Mod-namespaced item (mekanism:ingot_bronze) and a pre-bound empty frozenTags HolderSet.Named
                // reused by prepareTagReload (must NOT be permanently discarded at decode time).
                MappedRegistry<Item> modItemReg = new MappedRegistry<>(Registries.ITEM, Lifecycle.stable());
                modItemReg.register(
                    ResourceKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("mekanism", "ingot_bronze")),
                    Items.COPPER_INGOT,
                    RegistrationInfo.BUILT_IN);
                TagKey<Item> frozenBronzeKey = TagKey.create(
                    Registries.ITEM, Identifier.fromNamespaceAndPath("c", "ingots/frozen_bronze"));
                HolderSet.Named<Item> frozenNamed = modItemReg.createRegistrationLookup().getOrThrow(frozenBronzeKey);
                modItemReg.bindAllTagsToEmpty();
                modItemReg.freeze();
                check(frozenNamed.isBound() && frozenNamed.size() == 0, "frozenTags entry starts bound and empty");

                writeItemTag(modPack, "c", "ingots/bronze", "{\"values\":[\"mekanism:ingot_bronze\"]}");
                writeItemTag(modPack, "c", "ingots/frozen_bronze", "{\"values\":[\"#c:ingots/bronze\"]}");
                RegistryAccess.Frozen modRegs = new RegistryAccess.ImmutableRegistryAccess(List.of(modItemReg)).freeze();
                List<Registry.PendingTags<?>> modPending = loadPendingFromDir(modPack, "mod-pack", modRegs);
                HolderLookup.Provider modLookup = HolderLookup.Provider.create(
                    TagLoader.buildUpdatedLookups(modRegs, modPending).stream());
                check(modLookup.lookupOrThrow(Registries.ITEM).get(frozenBronzeKey).orElseThrow() == frozenNamed,
                    "prepareTagReload reuses frozenTags HolderSet.Named");
                check(!modLookup.lookupOrThrow(Registries.ITEM).get(bronzeKey).orElseThrow().isBound(),
                    "mod-item #c:ingots/bronze starts unbound");

                RegistryOps<JsonElement> modOps = RegistryOps.create(JsonOps.INSTANCE, modLookup);
                Map<String, MarrowCustomRecipe> modRecs = new LinkedHashMap<>();
                modRecs.put("ironjetpacks:mod_bronze", parseTagRecipe(modOps, "ironjetpacks:mod_bronze", "#c:ingots/bronze"));
                modRecs.put("ironjetpacks:frozen_bronze", parseTagRecipe(modOps, "ironjetpacks:frozen_bronze", "#c:ingots/frozen_bronze"));

                RecipeManager modRm = new RecipeManager(withRecipes(modLookup, modRecs));
                modPending.forEach(Registry.PendingTags::apply);
                modRm.finalizeRecipeLoading(FeatureFlags.DEFAULT_FLAGS);

                assertRecipeActive(modRm, modRecs.get("ironjetpacks:mod_bronze"), "ironjetpacks:mod_bronze", "mod_bronze");
                assertRecipeActive(modRm, modRecs.get("ironjetpacks:frozen_bronze"), "ironjetpacks:frozen_bronze", "frozen_bronze");
            } finally {
                deleteTree(pack1);
                deleteTree(pack2);
                deleteTree(modPack);
            }
        }

        private static void testEarlyCreativeTabBeforeAndAfterBind() throws Exception {
            check(!Mc264CreativeVariants.areItemComponentsBound(Items.AIR), "AIR unbound pre-apply");
            check(!Mc264CreativeVariants.areItemComponentsBound(Items.STICK), "STICK unbound pre-apply");
            check(!Mc264CreativeVariants.areItemComponentsBound(Items.LEATHER_CHESTPLATE),
                "LEATHER_CHESTPLATE unbound pre-apply");

            boolean sawUnboundNpe = false;
            try {
                new ItemStack(Items.LEATHER_CHESTPLATE, 1);
            } catch (NullPointerException expected) {
                sawUnboundNpe = "Components not bound yet".equals(expected.getMessage());
            }
            check(sawUnboundNpe, "pre-apply new ItemStack throws NPE 'Components not bound yet'");

            Mc264CreativeVariants.reset();
            Path tmp = Files.createTempDirectory("marrow-pn1-early-tab-");
            HostCoreRuntime rt = new HostCoreRuntime(
                NativeBackend.create(), tmp, HostAbi.MC_26_4_1, true, false, false);
            Mc264Adapter ad = new Mc264Adapter(rt);
            ad.install();
            try {
                check(rt.componentSerializer() != null,
                    "Mc264Adapter.install attaches componentSerializer before components bind");

                long stickHash = Xxh64.hash("minecraft:stick");
                long chestHash = Xxh64.hash("minecraft:leather_chestplate");
                long airHash = Xxh64.hash("minecraft:air");

                byte[] dyedPatch = ComponentInternBridge.encodePatchChecked(List.of(
                    ComponentInternBridge.ComponentEntry.present(
                        ComponentInternBridge.KEY_DYED_COLOR,
                        ComponentInternBridge.encodeI32Payload(0x123456))
                ));
                byte[] iconPatch = ComponentInternBridge.encodePatchChecked(List.of(
                    ComponentInternBridge.ComponentEntry.present(
                        ComponentInternBridge.KEY_DYED_COLOR,
                        ComponentInternBridge.encodeI32Payload(0xABCDEF))
                ));
                byte[] parentPatch = ComponentInternBridge.encodePatchChecked(List.of(
                    ComponentInternBridge.ComponentEntry.present(
                        ComponentInternBridge.KEY_DYED_COLOR,
                        ComponentInternBridge.encodeI32Payload(0x224466))
                ));
                check(dyedPatch != null && iconPatch != null && parentPatch != null, "encoded dyed MCP1 patches");

                int dyedMetaId = 0x8000_2001;
                int iconMetaId = 0x8000_2002;
                int parentMetaId = 0x8000_2003;
                internBloodPatch(rt, dyedMetaId, dyedPatch, "dyed");
                internBloodPatch(rt, iconMetaId, iconPatch, "icon");
                internBloodPatch(rt, parentMetaId, parentPatch, "parent");

                // Direct snapshotEntry checks while components are unbound.
                var bareSnap = Mc264CreativeVariants.snapshotEntry(
                    ad, stickHash, ComponentInternBridge.META_ID_EMPTY, 0);
                check(bareSnap != null && bareSnap.cached == null && bareSnap.mcp1Snapshot == null,
                    "bare snapshotEntry defers ItemStack while unbound");
                check(bareSnap.resolve(ad) == null, "bare resolve returns null while unbound");

                var dyedSnap = Mc264CreativeVariants.snapshotEntry(ad, chestHash, dyedMetaId, 0);
                check(dyedSnap != null && dyedSnap.cached == null,
                    "patched snapshotEntry defers ItemStack while unbound");
                check(Arrays.equals(dyedPatch, dyedSnap.mcp1Snapshot),
                    "patched snapshotEntry captures canonical MCP1 bytes");
                check(dyedSnap.mcp1Snapshot != rt.componentBridge().lookupBytes(dyedMetaId),
                    "patched snapshotEntry clones MCP1 bytes");
                check(dyedSnap.resolve(ad) == null, "patched resolve returns null while unbound");

                check(Mc264CreativeVariants.snapshotEntry(
                    ad, airHash, ComponentInternBridge.META_ID_EMPTY, 0) == null, "AIR skipped");
                check(Mc264CreativeVariants.snapshotEntry(
                    ad, 0xDEAD_BEEFL, ComponentInternBridge.META_ID_EMPTY, 0) == null, "unknown item skipped");
                check(Mc264CreativeVariants.snapshotEntry(
                    ad, chestHash, 0x8000_9999, 0) == null, "unknown metaId skipped");

                // Full op=600 wire-format call while components are unbound.
                Identifier tabId = Identifier.fromNamespaceAndPath("integrateddynamics", "main");
                long tabHash = Xxh64.hash(tabId.toString());
                CreativeModeTab earlyTab = CreativeModeTab.builder(CreativeModeTab.Row.TOP, 8)
                    .title(Component.literal("Early Tab"))
                    .icon(() -> new ItemStack(Items.STICK))
                    .build();

                byte[] req = encodeSetStacksSyncReq(
                    3, tabHash, chestHash, iconMetaId,
                    ClientMediaCodec.CREATIVE_TAB_FLAG_REPLACE,
                    "integrateddynamics\0",
                    new long[] { stickHash, chestHash, chestHash },
                    new int[] { ComponentInternBridge.META_ID_EMPTY, dyedMetaId, parentMetaId },
                    new int[] { 0, 0, ClientMediaCodec.CREATIVE_TAB_STACK_PARENT_ONLY }
                );
                byte[] out = new byte[1];

                // Unregistered tab via Mc264ClientVoices.handleSyncCall(op=600) returns false cleanly.
                checkEq(1, Mc264ClientVoices.handleSyncCall(
                    ad, ClientMediaCodec.SYNC_OP_CREATIVE_TAB_SET_STACKS, req, req.length, out, out.length),
                    "op=600 unregistered tab rc=1");
                checkEq((byte) 0, out[0], "op=600 unregistered tab out=0");

                // Wrong namespace and META_ID_INVALID are still rejected while unbound.
                byte[] wrongNsReq = encodeSetStacksSyncReq(
                    3, tabHash, 0L, 0, 0, "othermod\0",
                    new long[] { stickHash }, new int[] { 0 }, new int[] { 0 });
                checkEq(1, Mc264CreativeVariants.handleSyncSetStacks(
                    ad, wrongNsReq, wrongNsReq.length, out, out.length,
                    h -> h == tabHash ? earlyTab : null, t -> tabId), "op=600 wrong ns rc=1");
                checkEq((byte) 0, out[0], "op=600 wrong ns denied");

                byte[] badMetaReq = encodeSetStacksSyncReq(
                    3, tabHash, 0L, 0, 0, "integrateddynamics\0",
                    new long[] { chestHash }, new int[] { ComponentInternBridge.META_ID_INVALID }, new int[] { 0 });
                checkEq(-1, Mc264CreativeVariants.handleSyncSetStacks(
                    ad, badMetaReq, badMetaReq.length, out, out.length,
                    h -> h == tabHash ? earlyTab : null, t -> tabId), "op=600 META_ID_INVALID rejected");

                // Valid early-tick op=600 stages lazily and returns true without throwing.
                checkEq(1, Mc264CreativeVariants.handleSyncSetStacks(
                    ad, req, req.length, out, out.length,
                    h -> h == tabHash ? earlyTab : null, t -> tabId), "early op=600 rc=1");
                checkEq((byte) 1, out[0], "early op=600 accepted");
                check(Mc264CreativeVariants.hasOverride(earlyTab), "early override installed");

                // Calling overrideIconItem / applyToTab before components bind must not throw.
                check(Mc264CreativeVariants.overrideIconItem(earlyTab) == null,
                    "overrideIconItem returns null while unbound");
                RegistryAccess.Frozen earlyRegs = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
                var earlyParams = new CreativeModeTab.ItemDisplayParameters(
                    FeatureFlags.DEFAULT_FLAGS, false, earlyRegs);
                Set<ItemStack> earlyDisplay = ItemStackLinkedSet.createTypeAndComponentsSet();
                Set<ItemStack> earlySearch = ItemStackLinkedSet.createTypeAndComponentsSet();
                long epochBeforeEarlyApply = MarrowCreativeReset.tabsResetEpoch();
                Mc264CreativeVariants.applyToTab(ad, earlyTab, earlyParams, earlyDisplay, earlySearch);
                checkEq(0, earlyDisplay.size(), "early applyToTab skips unbound display entries");
                checkEq(0, earlySearch.size(), "early applyToTab skips unbound search entries");
                check(MarrowCreativeReset.tabsResetEpoch() > epochBeforeEarlyApply,
                    "early applyToTab invalidates tab cache when skipping unbound entries");

                for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                    check(e.severity() != HostDiagRing.Severity.ERROR,
                        "no ERROR diagnostic on early op=600 (got " + e.code() + ": " + e.message() + ")");
                    check(!"HOST_SYNC_CALL_FAIL".equals(e.code()), "no HOST_SYNC_CALL_FAIL on early op=600");
                }

                // Pre-world no-op disconnect (Minecraft.doWorldLoad / ConnectScreen) preserves staged override.
                check(!ad.clientHadSession, "no client session before entering a world");
                Mc264Adapter.onClientDisconnect(null);
                check(Mc264CreativeVariants.hasOverride(earlyTab),
                    "pre-world no-op disconnect keeps staged creative-tab override");

                // Evict transient interned meta_ids before binding to verify MCP1 snapshot durability.
                rt.componentBridge().clear();
                check(rt.componentBridge().lookupBytes(dyedMetaId) == null, "dyed metaId evicted");
                check(rt.componentBridge().lookupBytes(iconMetaId) == null, "icon metaId evicted");

                // Bind 26.4.1 built-in registry holder components (matches world load / config phase).
                HolderLookup.Provider worldLookup =
                    net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
                HolderLookup.Provider reloadable =
                    net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
                for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                    : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                    p.apply();
                }

                check(!Mc264CreativeVariants.areItemComponentsBound(Items.AIR), "AIR still false post-apply");
                check(Mc264CreativeVariants.areItemComponentsBound(Items.STICK), "STICK bound post-apply");
                check(Mc264CreativeVariants.areItemComponentsBound(Items.LEATHER_CHESTPLATE),
                    "LEATHER_CHESTPLATE bound post-apply");

                // Lazy resolution now produces the exact icon and ordered variant stacks.
                ItemStack resolvedIcon = Mc264CreativeVariants.overrideIconItem(earlyTab);
                check(resolvedIcon != null && resolvedIcon.getItem() == Items.LEATHER_CHESTPLATE,
                    "deferred icon resolves post-apply");
                checkEq(0xABCDEF, resolvedIcon.get(DataComponents.DYED_COLOR).rgb(),
                    "deferred icon preserves MCP1 dyed_color after eviction");

                long epochBeforeBoundApply = MarrowCreativeReset.tabsResetEpoch();
                Mc264CreativeVariants.applyToTab(ad, earlyTab, earlyParams, earlyDisplay, earlySearch);
                checkEq(epochBeforeBoundApply, MarrowCreativeReset.tabsResetEpoch(),
                    "post-apply applyToTab does not spuriously reset tab cache");
                List<ItemStack> dList = new ArrayList<>(earlyDisplay);
                List<ItemStack> sList = new ArrayList<>(earlySearch);
                checkEq(3, dList.size(), "deferred display has 3 stacks");
                checkEq(Items.STICK, dList.get(0).getItem(), "deferred display[0]=STICK");
                checkEq(0x123456, dList.get(1).get(DataComponents.DYED_COLOR).rgb(),
                    "deferred display[1] dyed_color");
                checkEq(0x224466, dList.get(2).get(DataComponents.DYED_COLOR).rgb(),
                    "deferred display[2] parent-only dyed_color");
                checkEq(2, sList.size(), "deferred search omits parent-only stack");
                checkEq(Items.STICK, sList.get(0).getItem(), "deferred search[0]=STICK");
                checkEq(0x123456, sList.get(1).get(DataComponents.DYED_COLOR).rgb(),
                    "deferred search[1] dyed_color");

                // Post-bind snapshotEntry eagerly caches both bare and patched ItemStacks.
                int postMetaId = 0x8000_2004;
                internBloodPatch(rt, postMetaId, dyedPatch, "post-dyed");
                var postBare = Mc264CreativeVariants.snapshotEntry(
                    ad, stickHash, ComponentInternBridge.META_ID_EMPTY, 0);
                check(postBare != null && postBare.cached != null && postBare.cached.getItem() == Items.STICK,
                    "post-apply bare snapshotEntry caches eagerly");
                var postDyed = Mc264CreativeVariants.snapshotEntry(ad, chestHash, postMetaId, 0);
                check(postDyed != null && postDyed.cached != null
                        && postDyed.cached.get(DataComponents.DYED_COLOR).rgb() == 0x123456,
                    "post-apply patched snapshotEntry caches eagerly");

                for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                    check(e.severity() != HostDiagRing.Severity.ERROR,
                        "no ERROR diagnostic after lazy resolve (got " + e.code() + ": " + e.message() + ")");
                }

                // Real disconnect after an active client session still clears overrides.
                ad.clientHadSession = true;
                Mc264Adapter.onClientDisconnect(null);
                check(!ad.clientHadSession, "real disconnect clears clientHadSession");
                check(!Mc264CreativeVariants.hasOverride(earlyTab), "real disconnect clears override");
                check(Mc264CreativeVariants.overrideIconItem(earlyTab) == null,
                    "real disconnect clears dynamic icon");

                // op=600 clear-all (tabHash=0) via Mc264ClientVoices.handleSyncCall succeeds.
                byte[] clearAllReq = encodeSetStacksSyncReq(
                    3, 0L, 0L, 0, ClientMediaCodec.CREATIVE_TAB_FLAG_CLEAR, "",
                    new long[0], new int[0], new int[0]);
                checkEq(1, Mc264ClientVoices.handleSyncCall(
                    ad, ClientMediaCodec.SYNC_OP_CREATIVE_TAB_SET_STACKS,
                    clearAllReq, clearAllReq.length, out, out.length), "op=600 clear-all rc=1");
                checkEq((byte) 1, out[0], "op=600 clear-all out=1");
            } finally {
                ad.uninstall();
                rt.shutdown();
                Mc264CreativeVariants.reset();
                deleteTree(tmp);
            }
        }
    }
}
