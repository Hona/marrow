package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.bridge.VesselRuntime;
import com.marrow.hostcore.ShaderGbufferBridge.GlCallbacks;
import com.marrow.hostcore.VanillaRegistryCatalog.CatalogEntry;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Pure Java 8 unit tests for {@link HostCoreRuntime}, {@link ItemDef88}, and
 * {@link ProxyItemFactory} covering N2 cumulative {@code baseDefIndex}, 1.7.10
 * {@code gl_loader == 0} font missing diagnostics and stale-glyph clearing, N8 depth snapshot FBO
 * and shader frame boundary helpers, {@link VanillaRegistryCatalog} publishing and deduplication,
 * and {@code portBusBridge()} / {@code shaderGbufferBridge()} getters.
 */
public final class HostCoreRuntimeTest {
    private static int passed;

    private HostCoreRuntimeTest() {}

    /** Runs all HostCoreRuntime unit tests and exits cleanly on success. */
    public static void main(String[] args) throws Exception {
        Path tmp = Files.createTempDirectory("marrow-hc-rt-test-");
        try {
            testN2CumulativeBaseDefIndex(tmp);
            testFontsMissingGate17AndStaleClear(tmp);
            testN8DepthSnapshotAndShaderFrameHelpers(tmp);
            testPublishVanillaCatalogDedupAndReload(tmp);
            testPortBusBridgeGetterAndRefresh(tmp);
            testNativeShaderBridgeWiringAndSynthMouseOpcode(tmp);
            testJava21PostBindOffHeapRebindAndLazyUniforms(tmp);
            testV11ShadedTerrainLastTrapWorldIdLatchAndClouds(tmp);
            testV11Adapter17ActionsDirtyGateAndHideGui(tmp);
            testV13VesselRuntimeGbufferHookFontsAndPacketArena(tmp);
            testV13MidFrameShaderDisableAndPreBindRingMigration(tmp);
            testV15GbufferInterceptPropsAndPacketArena(tmp);
            testV20ProductionFixes(tmp);
            testV29ShaderUniformsRenderDistAndMrcpAtomic(tmp);
            testV46StageFbosGeomDrawnCommandExecAndInPlaceRebind(tmp);
            testV60ShaderEnvColorsRenderTypeAndEffectHelpers(tmp);
            testIssues20And21S2cPollVanillaEffectsAndWarnOnce(tmp);
            testV79CombatDamageNetSendCreativeAndGbufferResolved(tmp);
            testOldLightingHeldMetaAndItemAction(tmp);
            testSuppressDropsOldLightingBit4ThreadLocalItemActionAndSoundUnload(tmp);
            testTeardownComponentClearDedupResetPreWaterDeferredAndLocalBroadcast(tmp);
            testLazyGbufferGlForwardingReloadAtlasAndChunkIngestDiscard(tmp);
            testShaderPackMetaRemotePayloadAndDestroyDropGuard(tmp);
            testWaterEntitySyncClientTickPollGuardAndBatchMetaPoison(tmp);
            testPortBusSerializerDeltaRingWorldSwitchCappedPoisonAndOldLightingRebuild(tmp);
            testBlockEntityLutQueryPublishingAndChunkRebuild(tmp);
            testTrackF2PortMirrorRingNetC2sMrcpAndBlockStates(tmp);
            testTrackV4TerrainHelpersAndFogEncoding(tmp);
            testVesselMmdl2FancyLeavesCacheAndBiomeReplace(tmp);
            System.out.println("[HostCoreRuntimeTest] PASS (" + passed + " checks)");
        } finally {
            deleteRecursive(tmp);
        }
    }

    // -------------------------------------------------------------------------
    // 1. N2 cumulative baseDefIndex across multiple MCNT sections
    // -------------------------------------------------------------------------

    private static void testN2CumulativeBaseDefIndex(Path tmp) throws Exception {
        ProxyItemFactory.resetRuntimeStateForTest();
        try {
            byte[] sec1 = buildMcnt(new String[] { "alpha:a", "alpha:b" });
            byte[] sec2 = buildMcnt(new String[] { "beta:c", "beta:d", "beta:e" });

            ItemDef88[] d1 = ItemDef88.decodeTableFromMcnt(sec1);
            checkEq(2, d1.length, "sec1 count");
            checkEq(0, d1[0].defId, "sec1[0] defId 0");
            checkEq(1, d1[1].defId, "sec1[1] defId 1");

            ItemDef88[] d2 = ItemDef88.decodeTableFromMcnt(sec2, d1.length);
            checkEq(3, d2.length, "sec2 count");
            checkEq(2, d2[0].defId, "sec2[0] defId 2");
            checkEq(3, d2[1].defId, "sec2[1] defId 3");
            checkEq(4, d2[2].defId, "sec2[2] defId 4");
            checkEq("beta:c", d2[0].id, "sec2[0] id");

            expectIllegalArg(new Runnable() {
                @Override public void run() { ItemDef88.decodeTableFromMcnt(new byte[320], -1); }
            }, "negative baseDefIndex rejected");
            expectIllegalArg(new Runnable() {
                @Override public void run() { ItemDef88.decodeTableFromMcnt(buildMcnt(new String[] { "x:y", "x:z" }), Integer.MAX_VALUE); }
            }, "overflow baseDefIndex rejected");

            // ProxyItemFactory registerItemDef / registerItemDefs overloads.
            ProxyItemFactory.clearItemDefs();
            ItemDef88[] d2Zero = ItemDef88.decodeTableFromMcnt(sec2);
            ProxyItemFactory.registerItemDef(d1[0]);
            ProxyItemFactory.registerItemDef(d1[1], 0);
            ProxyItemFactory.registerItemDef(d2Zero[0], 2);
            checkEq("alpha:a", ProxyItemFactory.getItemDef(0).id, "index 0 preserved");
            checkEq("alpha:b", ProxyItemFactory.getItemDef(1).id, "index 1 preserved");
            checkEq("beta:c", ProxyItemFactory.getItemDef(2).id, "index 2 offset without overwriting 0");
            checkEq(2, ProxyItemFactory.getItemDef(2).defId, "rebased defId stored");

            ProxyItemFactory.clearItemDefs();
            int next1 = ProxyItemFactory.registerItemDefs(d1, 0);
            checkEq(2, next1, "registerItemDefs returns 2");
            int next2 = ProxyItemFactory.registerItemDefs(d2Zero, next1);
            checkEq(5, next2, "registerItemDefs returns 5");
            for (int i = 0; i < 5; i++) {
                ItemDef88 got = ProxyItemFactory.getItemDef(i);
                check(got != null, "ProxyItemFactory has defId " + i);
                checkEq(i, got.defId, "ProxyItemFactory defId matches " + i);
            }
            expectIllegalArg(new Runnable() {
                @Override public void run() { ProxyItemFactory.registerItemDef(ItemDef88.decodeTableFromMcnt(buildMcnt(new String[] { "a:b" }))[0], -1); }
            }, "ProxyItemFactory negative baseDefIndex rejected");
            expectIllegalArg(new Runnable() {
                @Override public void run() {
                    ItemDef88 standalone = new ItemDef88(-1, "a:b", 1L, 0, 0, 1, 0, 0, 0, 0, 0, 0,
                        0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0);
                    ProxyItemFactory.registerItemDef(standalone, 1);
                }
            }, "ProxyItemFactory negative defId with positive baseDefIndex rejected");

            // HostCoreRuntime.loadContentDefsFromMountedClots reads 2+ unmerged .clot files with cumulative offsets.
            Path clot1 = tmp.resolve("alpha.clot");
            Path clot2 = tmp.resolve("beta.clot");
            Files.write(clot1, buildClotWithMcnt(sec1));
            Files.write(clot2, buildClotWithMcnt(sec2));
            MockBackend backend = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("n2-game"), HostAbi.MC_1_21_1, true, false, false);
            try {
                ProxyItemFactory.clearItemDefs();
                checkEq(2, rt.mountClots(Arrays.asList(clot1, clot2)), "mounted 2 clots");
                check(rt.ensureContentLoaded(), "ensureContentLoaded true");
                ItemDef88[] all = rt.itemDefs();
                checkEq(5, all.length, "all 5 items loaded across 2 unmerged clots");
                String[] want = { "alpha:a", "alpha:b", "beta:c", "beta:d", "beta:e" };
                for (int i = 0; i < want.length; i++) {
                    checkEq(i, all[i].defId, "all[" + i + "].defId");
                    checkEq(want[i], all[i].id, "all[" + i + "].id");
                    checkEq(want[i], ProxyItemFactory.getItemDef(i).id, "proxy[" + i + "].id");
                }

                // Direct loadContentDefs(sec, baseDefIndex) and loadItemDefs(defs, baseDefIndex).
                int b1 = rt.loadContentDefs(sec1, 0);
                checkEq(2, b1, "loadContentDefs sec1 returns 2");
                int b2 = rt.loadContentDefs(sec2, b1);
                checkEq(5, b2, "loadContentDefs sec2 returns 5");
                checkEq(5, rt.itemDefs().length, "5 defs after sequential loadContentDefs");

                int b3 = rt.loadItemDefs(d2Zero, 0);
                checkEq(3, b3, "loadItemDefs base 0 returns 3");
                int b4 = rt.loadItemDefs(d1, b3);
                checkEq(5, b4, "loadItemDefs base 3 returns 5");
                checkEq(3, rt.itemDefs()[3].defId, "appended d1[0] shifted to 3");
                checkEq("alpha:a", ProxyItemFactory.getItemDef(3).id, "proxy[3] is alpha:a");
            } finally {
                rt.shutdown();
            }
        } finally {
            ProxyItemFactory.resetRuntimeStateForTest();
        }
    }

    // -------------------------------------------------------------------------
    // 2. Fonts: 1.7.10 gl_loader == 0 MC_FONT_MISSING + reload stale clear
    // -------------------------------------------------------------------------

    private static void testFontsMissingGate17AndStaleClear(Path tmp) throws Exception {
        // Case A: init(0L) without client -> no MC_FONT_MISSING; then setClientInstance -> logs MC_FONT_MISSING.
        MockBackend b1 = new MockBackend();
        HostCoreRuntime rt17 = new HostCoreRuntime(b1, tmp.resolve("f17-a"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt17.init(0L);
            checkEq(0, countDiag(rt17.diagnostics(), "MC_FONT_MISSING"), "no MC_FONT_MISSING before client on gl_loader=0");
            rt17.setClientInstance(new Object());
            check(countDiag(rt17.diagnostics(), "MC_FONT_MISSING") >= 1,
                "1.7.10 logs MC_FONT_MISSING when clientInstance != null even with gl_loader=0");
        } finally {
            rt17.shutdown();
        }

        // Case B: setClientInstance BEFORE init(0L) -> logs MC_FONT_MISSING on init(0L).
        MockBackend b2 = new MockBackend();
        HostCoreRuntime rt17Pre = new HostCoreRuntime(b2, tmp.resolve("f17-b"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt17Pre.setClientInstance(new Object());
            rt17Pre.init(0L);
            check(countDiag(rt17Pre.diagnostics(), "MC_FONT_MISSING") >= 1,
                "setClientInstance before init(0L) logs MC_FONT_MISSING");
        } finally {
            rt17Pre.shutdown();
        }

        // Case B2: onFrameBegin(mc) on 1.7.10 with gl_loader=0 logs MC_FONT_MISSING at ERROR;
        // 1.21.1 with gl_loader=0 and clientInstance != null logs MC_FONT_MISSING at WARN (0 ERROR).
        MockBackend bFrame = new MockBackend();
        HostCoreRuntime rt17Frame = new HostCoreRuntime(bFrame, tmp.resolve("f17-frame"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt17Frame.init(0L);
            rt17Frame.onFrameBegin(new Object());
            check(hasDiag(rt17Frame.diagnostics(), HostDiagRing.Severity.ERROR, "MC_FONT_MISSING"),
                "1.7.10 onFrameBegin(mc) logs MC_FONT_MISSING at ERROR with gl_loader=0");
        } finally {
            rt17Frame.shutdown();
        }
        MockBackend b21 = new MockBackend();
        HostCoreRuntime rt21 = new HostCoreRuntime(b21, tmp.resolve("f21-nogl"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt21.init(0L);
            rt21.setClientInstance(new Object());
            check(hasDiag(rt21.diagnostics(), HostDiagRing.Severity.WARN, "MC_FONT_MISSING"),
                "1.21.1 gl_loader=0 logs MC_FONT_MISSING at WARN when clientInstance != null");
            check(!hasDiag(rt21.diagnostics(), HostDiagRing.Severity.ERROR, "MC_FONT_MISSING"),
                "1.21.1 gl_loader=0 does not emit ERROR severity for MC_FONT_MISSING");
        } finally {
            rt21.shutdown();
        }

        // Case C: dedicated server never logs MC_FONT_MISSING.
        MockBackend bSrv = new MockBackend();
        HostCoreRuntime rtSrv = new HostCoreRuntime(bSrv, tmp.resolve("f17-srv"), HostAbi.MC_1_7_10, true, false, true);
        try {
            rtSrv.init(0L);
            rtSrv.setClientInstance(new Object());
            checkEq(0, countDiag(rtSrv.diagnostics(), "MC_FONT_MISSING"), "dedicated server skips MC_FONT_MISSING");
        } finally {
            rtSrv.shutdown();
        }

        // Case D: previously loaded font disappears on reload -> log MC_FONT_MISSING + clear stale hash/config.
        String base = "com/marrow/hostcore/HostCoreRuntimeTest$";
        byte[] mvmap = buildMvmap(
            HostAbi.MC_26_1_2,
            new String[][] {
                { "net/minecraft/resources/Identifier", base + "FakeFontId" },
                { "net/minecraft/server/packs/resources/Resource", base + "FakeFontResource" },
                { "net/minecraft/server/packs/resources/ResourceManager", base + "FakeFontResourceManager" }
            },
            new String[0][],
            new String[0][]
        );
        MockBackend b3 = new MockBackend();
        HostCoreRuntime rtReload = new HostCoreRuntime(b3, tmp.resolve("f-reload"), HostAbi.MC_26_1_2, true, false, false);
        try {
            rtReload.loadMappings(mvmap);
            rtReload.init(0L);
            FakeFontResourceManager rm = new FakeFontResourceManager();
            byte[] ascii = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x11, 0x22 };
            byte[] nonlatin = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x33, 0x44 };
            byte[] defJson = "{\"providers\":[]}".getBytes(StandardCharsets.UTF_8);
            rm.entries.put("minecraft:textures/font/ascii.png", ascii);
            rm.entries.put("minecraft:textures/font/nonlatin_european.png", nonlatin);
            rm.entries.put("minecraft:font/default.json", defJson);
            FakeMcClient mc = new FakeMcClient(rm);
            rtReload.setClientInstance(mc);
            checkEq("89504e471122", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX), "initial ascii uploaded");
            checkEq("89504e473344", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_NONLATIN_HEX), "initial nonlatin uploaded");
            check(b3.configs.get(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX) != null, "initial default.json uploaded");

            // Drop all 3 assets and trigger reload.
            int missingBefore = countDiag(rtReload.diagnostics(), "MC_FONT_MISSING");
            rm.entries.clear();
            rtReload.onResourceReloadComplete();
            check(countDiag(rtReload.diagnostics(), "MC_FONT_MISSING") > missingBefore,
                "reload with missing previously loaded fonts logs MC_FONT_MISSING");
            checkEq("", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX), "stale ascii config cleared");
            checkEq("", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_NONLATIN_HEX), "stale nonlatin config cleared");
            checkEq("", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX), "stale default.json config cleared");

            // Second reload with fonts still absent does not rewrite empty configs again.
            int writesBefore = b3.setConfigCalls.get();
            rtReload.onResourceReloadComplete();
            checkEq(writesBefore, b3.setConfigCalls.get(), "repeat reload while already cleared performs 0 setConfig writes");

            // Restoring the exact same ascii.png bytes re-uploads because the stale hash was cleared.
            rm.entries.put("minecraft:textures/font/ascii.png", ascii);
            rtReload.onResourceReloadComplete();
            checkEq("89504e471122", b3.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX),
                "identical ascii.png re-uploaded after stale hash clear");
        } finally {
            rtReload.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // 3. N8 depth snapshot FBO + shader frame boundary helpers
    // -------------------------------------------------------------------------

    private static void testN8DepthSnapshotAndShaderFrameHelpers(Path tmp) {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("n8-game"), HostAbi.MC_1_21_1, true, false, false);
        try {
            check(rt.shaderGbufferBridge() == rt.gbufferBridge(), "shaderGbufferBridge aliases gbufferBridge");
            StubGl gl = new StubGl();
            rt.setGbufferGlCallbacksForTest(gl);

            // Disabled: helpers are zero-call no-ops.
            rt.onShaderFrameBegin(rt.hostFrame().address());
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            rt.onShaderFrameEnd();
            checkEq(0, gl.blitCount, "disabled helpers do not blit");

            // Explicit depthSnapshotFbo = 77 via 9-arg overload.
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 101;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 102;
            rt.hostFrame().putInt(HostAbi.HF_FB_WIDTH, 800);
            rt.hostFrame().putInt(HostAbi.HF_FB_HEIGHT, 600);
            rt.setGbufferShaderPrograms(true, progs, 10, 20, 2048, 30, 31, 32, 77);
            checkEq(77, rt.shaderGbufferBridge().getDepthtex1Fbo(), "explicit depthSnapshotFbo forwarded");
            checkEq(32, rt.shaderGbufferBridge().getDepthtex1Texture(), "depthtex1 texture forwarded");

            gl.drawFbo = 3;
            gl.readFbo = 14;
            rt.onShaderFrameBegin(rt.hostFrame().address());
            check(rt.shaderGbufferBridge().isInFrame(), "onShaderFrameBegin entered frame");
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, rt.shaderGbufferBridge().getCurrentStage(), "entered terrain");
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            checkEq(1, gl.blitCount, "explicit depthSnapshotFbo blitted once");
            checkEq(10, gl.lastBlitSrc, "blit src is 10");
            checkEq(77, gl.lastBlitDst, "blit dst is explicit 77");
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_NONE);
            checkEq(ShaderGbufferBridge.STAGE_NONE, rt.shaderGbufferBridge().getCurrentStage(), "STAGE_NONE exited stage");
            rt.onShaderFrameEnd();
            check(!rt.shaderGbufferBridge().isInFrame(), "onShaderFrameEnd exited frame");
            checkEq(3, gl.drawFbo, "draw FBO restored");
            checkEq(14, gl.readFbo, "read FBO restored");

            // Lazy scratch FBO when depthSnapshotFbo == 0 and depthTex1 == 99; destroyed on shutdown.
            rt.setGbufferShaderPrograms(true, progs, 10, 20, 2048, 30, 31, 99);
            checkEq(0, rt.shaderGbufferBridge().getDepthtex1Fbo(), "8-arg keeps explicit depthSnapshotFbo at 0");
            rt.onShaderFrameBegin(rt.hostFrame().address());
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            checkEq(1, gl.genFboCount, "lazy scratch FBO allocated on GL thread");
            checkEq(500, gl.lastBlitDst, "blitted into lazy scratch FBO 500");
            checkEq(99, gl.lastAttachedTex, "attached depthTex1 99");
            rt.onShaderFrameEnd();

            rt.shutdown();
            checkEq(1, gl.deletedFbos.size(), "scratch FBO destroyed on shutdown");
            checkEq(500, gl.deletedFbos.get(0).intValue(), "destroyed scratch FBO 500");
        } finally {
            rt.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // 4. publishVanillaCatalog hex push + dedup + onResourceReloadComplete
    // -------------------------------------------------------------------------

    private static void testPublishVanillaCatalogDedupAndReload(Path tmp) throws Exception {
        FakeVcatReg<FakeVcatItem> items = new FakeVcatReg<FakeVcatItem>("item");
        items.add("minecraft", "stone", new FakeVcatItem(64, "Stone"));
        items.add("minecraft", "diamond", new FakeVcatItem(64, "Diamond"));
        FakeVcatReg<FakeVcatFluid> fluids = new FakeVcatReg<FakeVcatFluid>("fluid");
        fluids.add("minecraft", "water", new FakeVcatFluid("Water"));
        FakeVcatBuiltIn.ITEMS = items;
        FakeVcatBuiltIn.FLUIDS = fluids;

        String base = "com/marrow/hostcore/HostCoreRuntimeTest$";
        byte[] mvmap = buildMvmap(
            HostAbi.MC_1_21_1,
            new String[][] {
                { "net/minecraft/core/registries/BuiltInRegistries", base + "FakeVcatBuiltIn" },
                { "net/minecraft/core/Registry", base + "FakeVcatReg" },
                { "net/minecraft/resources/ResourceLocation", base + "FakeVcatLoc" },
                { "net/minecraft/resources/ResourceKey", base + "FakeVcatKey" },
                { "net/minecraft/network/chat/Component", base + "FakeVcatComp" },
                { "net/minecraft/world/item/Item", base + "FakeVcatItem" },
                { "net/minecraft/world/item/ItemStack", base + "FakeVcatStack" },
                { "net/minecraft/world/level/material/Fluid", base + "FakeVcatFluid" }
            },
            new String[][] {
                { "net/minecraft/core/registries/BuiltInRegistries", "ITEM", "ITEMS", "L" + base + "FakeVcatReg;" },
                { "net/minecraft/core/registries/BuiltInRegistries", "FLUID", "FLUIDS", "L" + base + "FakeVcatReg;" }
            },
            new String[][] {
                { "net/minecraft/resources/ResourceLocation", "getNamespace", "()Ljava/lang/String;", "ns", "()Ljava/lang/String;" },
                { "net/minecraft/resources/ResourceLocation", "getPath", "()Ljava/lang/String;", "path", "()Ljava/lang/String;" },
                { "net/minecraft/resources/ResourceKey", "location", "()Lnet/minecraft/resources/ResourceLocation;", "loc", "()L" + base + "FakeVcatLoc;" },
                { "net/minecraft/core/Registry", "key", "()Lnet/minecraft/resources/ResourceKey;", "regKey", "()L" + base + "FakeVcatKey;" },
                { "net/minecraft/core/Registry", "keySet", "()Ljava/util/Set;", "keys", "()Ljava/util/Set;" },
                { "net/minecraft/core/Registry", "get", "(Lnet/minecraft/resources/ResourceLocation;)Ljava/lang/Object;", "getVal", "(L" + base + "FakeVcatLoc;)Ljava/lang/Object;" },
                { "net/minecraft/network/chat/Component", "getString", "()Ljava/lang/String;", "str", "()Ljava/lang/String;" },
                { "net/minecraft/world/item/Item", "getDefaultMaxStackSize", "()I", "maxStack", "()I" },
                { "net/minecraft/world/item/Item", "getDefaultInstance", "()Lnet/minecraft/world/item/ItemStack;", "defStack", "()L" + base + "FakeVcatStack;" },
                { "net/minecraft/world/item/Item", "getDescription", "()Lnet/minecraft/network/chat/Component;", "desc", "()L" + base + "FakeVcatComp;" },
                { "net/minecraft/world/level/material/Fluid", "getDescription", "()Lnet/minecraft/network/chat/Component;", "desc", "()L" + base + "FakeVcatComp;" },
                { "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "item", "()L" + base + "FakeVcatItem;" },
                { "net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "maxStack", "()I" },
                { "net/minecraft/world/item/ItemStack", "getMaxDamage", "()I", "maxDmg", "()I" }
            }
        );
        SymbolTable syms = SymbolTable.parse(mvmap);
        ClassLoader cl = HostCoreRuntimeTest.class.getClassLoader();

        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("vcat-game"), HostAbi.MC_1_21_1, true, false, false);
        try {
            // Unbound backend -> returns 0 without writing.
            backend.bound = false;
            checkEq(0, rt.publishVanillaCatalog(HostAbi.MC_1_21_1, syms, cl), "unbound backend returns 0");
            checkEq(0, backend.setConfigCalls.get(), "unbound backend does not write");

            // Bound -> publishes 3 entries as lowercase hex under ui.vanilla_catalog_vcat_hex.
            backend.bound = true;
            int n1 = rt.publishVanillaCatalog(HostAbi.MC_1_21_1, syms, cl);
            checkEq(3, n1, "first publish returns 3");
            int writesAfterFirst = backend.setConfigCalls.get();
            checkEq(1, writesAfterFirst, "exactly 1 setConfig write");
            String hex = backend.configs.get(VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX);
            check(hex != null && hex.equals(hex.toLowerCase(Locale.ROOT)), "VCAT hex is lowercase");
            List<CatalogEntry> decoded = VanillaRegistryCatalog.decode(VanillaRegistryCatalog.decodeHex(hex));
            checkEq(3, decoded.size(), "decoded 3 entries from published hex");

            // Repeat unchanged -> deduplicated (0 writes).
            int n2 = rt.publishVanillaCatalog(HostAbi.MC_1_21_1, syms, cl);
            checkEq(0, n2, "repeat publish deduplicated to 0");
            checkEq(writesAfterFirst, backend.setConfigCalls.get(), "no extra setConfig write on dedup");

            // Add 4th entry -> re-publishes via onResourceReloadComplete when initialized + client registered.
            rt.loadMappings(mvmap);
            rt.init(0L);
            rt.setClientInstance(new Object());
            items.add("minecraft", "iron_ingot", new FakeVcatItem(64, "Iron Ingot"));
            rt.onResourceReloadComplete();
            String hex2 = backend.configs.get(VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX);
            List<CatalogEntry> decoded2 = VanillaRegistryCatalog.decode(VanillaRegistryCatalog.decodeHex(hex2));
            checkEq(4, decoded2.size(), "onResourceReloadComplete published updated 4-entry VCAT");
        } finally {
            FakeVcatBuiltIn.ITEMS = null;
            FakeVcatBuiltIn.FLUIDS = null;
            rt.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // 5. portBusBridge() getter caching and rebinding on mappings update
    // -------------------------------------------------------------------------

    private static void testPortBusBridgeGetterAndRefresh(Path tmp) throws Exception {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("pb-game"), HostAbi.MC_1_21_1, true, false, false);
        try {
            VanillaPortBusBridge b1 = rt.portBusBridge();
            check(b1 != null, "portBusBridge returns non-null");
            check(b1 == rt.portBusBridge(), "portBusBridge cached across calls");
            check(b1.componentBridge() == rt.componentBridge(), "portBusBridge shares runtime ComponentInternBridge");

            rt.loadMappings(buildMvmap(HostAbi.MC_1_21_1, new String[0][], new String[0][], new String[0][]));
            VanillaPortBusBridge b2 = rt.portBusBridge();
            check(b2 != null && b2 != b1, "portBusBridge rebinds after loadMappings");
        } finally {
            rt.shutdown();
        }
    }

    // -------------------------------------------------------------------------
    // Test doubles & helpers
    // -------------------------------------------------------------------------

    // -------------------------------------------------------------------------
    // 6. NativeShaderBridge lazy wiring in onShaderFrameBegin + CMD_SYNTH_MOUSE
    // -------------------------------------------------------------------------

    private static void testNativeShaderBridgeWiringAndSynthMouseOpcode(Path tmp) {
        // 6a. Modern client with gl_loader == 0 skips native shader polling (keeps manual setGbufferShaderPrograms).
        MockBackend b0 = new MockBackend();
        HostCoreRuntime rt0 = new HostCoreRuntime(b0, tmp.resolve("nsb-nogl"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt0.init(0L);
            int[] manual = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            manual[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 9;
            rt0.setGbufferShaderPrograms(true, manual, 1, 0, 1024, 0, 0, 0);
            rt0.onShaderFrameBegin(rt0.hostFrame().address());
            check(rt0.gbufferBridge().isEnabled(), "gl_loader=0 on 1.21.1 preserves manual shader enable");
            check(rt0.gbufferBridge().isInFrame(), "gl_loader=0 on 1.21.1 still enters frame");
            checkEq(0, b0.shaderStateQueries.get(), "gl_loader=0 on 1.21.1 does not poll QUERY_SHADER_STATE");
            rt0.onShaderFrameEnd();
        } finally {
            rt0.shutdown();
        }

        // 6b. Modern client with gl_loader != 0 polls once per frame, enables, dedups steady state, uploads MSFU, disables.
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("nsb-live"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt.setGbufferGlCallbacksForTest(new StubGl());
            rt.init(0x1234L);
            long addr = rt.hostFrame().address();

            // Shaders off -> zero enable, zero MSFU push.
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            checkEq(1, b.shaderStateQueries.get(), "polled QUERY_SHADER_STATE on frame 1");
            check(!rt.gbufferBridge().isEnabled(), "stays disabled when native returns 0");
            check(!b.configs.containsKey(NativeShaderBridge.CFG_SHADER_MSFU_HEX), "no MSFU upload when disabled");
            // Duplicate call on same frameCount is skipped.
            rt.onShaderFrameBegin(addr);
            checkEq(1, b.shaderStateQueries.get(), "duplicate onShaderFrameBegin on same frame skips poll");
            rt.onShaderFrameEnd();

            // Enable with shadow + terrain stage programs.
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_SHADOW] = 55;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 66;
            b.shaderStateResponse = NativeShaderBridge.ShaderState.encode(true, 2048, 12, 34, 56, progs);
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            checkEq(2, b.shaderStateQueries.get(), "polled QUERY_SHADER_STATE on frame 2");
            check(rt.gbufferBridge().isEnabled(), "enabled by QUERY_SHADER_STATE");
            checkEq(2048, rt.gbufferBridge().getShadowResolution(), "shadowRes updated to 2048");
            checkEq(34, rt.gbufferShadowFbo(), "gbufferShadowFbo updated to 34");
            checkEq(66, rt.gbufferBridge().getResolvedProgramId(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "terrain prog 66");
            check(!b.configs.containsKey(NativeShaderBridge.CFG_SHADER_MSFU_HEX),
                "no MSFU upload while gbufferProjection is still identity");
            NativeShaderBridge nsb = rt.nativeShaderBridge();
            check(nsb != null, "nativeShaderBridge lazily created");
            check(nsb.isRequirePopulatedProjection(), "nativeShaderBridge enables requirePopulatedProjection");
            checkEq(1L, nsb.stateApplyCount(), "state applied once");
            rt.onShaderFrameEnd();

            // Populate real non-identity perspective projection and frame scalars -> MSFU uploads and uniforms sync.
            float[] proj = new float[] {
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.732f, 0.0f, 0.0f,
                0.0f, 0.0f, -1.001f, -1.0f,
                0.0f, 0.0f, -0.1f, 0.0f
            };
            float[] mv = new float[] {
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 0.0f,
                0.0f, -1.62f, 0.0f, 1.0f
            };
            rt.renderFrameSync().setProjection(proj);
            rt.renderFrameSync().setModelView(mv);
            rt.renderFrameSync().setCamera(10.5d, 64.0d, -20.25d, 45.0f, -10.0f);
            rt.renderFrameSync().setDepthRange(0.05f, 768.0f);
            rt.renderFrameSync().setRenderDistanceBlocks(192.0f);
            rt.inputNormalizer().updateGlfwViewport(1280, 720, 1280, 720, 2);
            rt.hostFrame().putLong(HostAbi.HF_WORLD_TIME_TICKS, 24000L * 3L + 6000L);
            rt.hostFrame().putFloat(HostAbi.HF_RAIN_STRENGTH, 0.5f);
            rt.hostFrame().putInt(HostAbi.HF_EYE_BLOCK_LIGHT, 128);
            rt.hostFrame().putInt(HostAbi.HF_EYE_SKY_LIGHT, 240);
            rt.hostFrame().putInt(HostAbi.HF_DIMENSION_ID, -1);
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            check(!b.configs.containsKey(NativeShaderBridge.CFG_SHADER_MSFU_HEX),
                "onShaderFrameBegin does not prematurely upload MSFU before syncShaderUniforms");
            check(rt.syncShaderUniforms(), "syncShaderUniforms uploads MSFU once projection is populated");
            check(!b.configs.containsKey(NativeShaderBridge.CFG_SHADER_MSFU_HEX), "MSFU bypasses hex setConfig");
            check(b.configs.containsKey(HostCoreRuntime.CFG_SHADER_MSFU_REGION), "MSFU off-heap region registered once");
            OffHeapRegion msfuReg = rt.shaderMsfuRegionForTest();
            check(msfuReg != null && msfuReg.getLong(0L) == 1L, "MSFU off-heap region seq == 1");
            ShaderGbufferBridge.ShaderFrameUniforms su = rt.gbufferBridge().getUniforms();
            check(Math.abs(su.gbufferProjection[11] - (-1.0f)) < 1.0e-5f, "synced real gbufferProjection");
            check(Math.abs(su.gbufferModelView[13] - (-1.62f)) < 1.0e-5f, "synced real gbufferModelView");
            check(Math.abs(su.cameraPosition[0] - 10.5d) < 1.0e-6d && Math.abs(su.cameraPosition[2] - (-20.25d)) < 1.0e-6d,
                "synced real cameraPosition");
            checkEq(6000, su.worldTime, "synced worldTime");
            checkEq(3, su.worldDay, "synced worldDay");
            check(Math.abs(su.sunAngle - 0.25f) < 1.0e-5f, "synced noon sunAngle 0.25");
            check(Math.abs(su.far - 192.0f) < 1.0e-4f, "synced far from HF_RENDER_DISTANCE");
            check(Math.abs(su.rainStrength - 0.5f) < 1.0e-5f, "synced rainStrength");
            checkEq(128, su.eyeBrightness[0], "synced eyeBrightness block");
            checkEq(240, su.eyeBrightness[1], "synced eyeBrightness sky");
            checkEq(-1, su.dimensionId, "synced dimensionId");
            check(Math.abs(su.viewWidth - 1280.0f) < 1.0e-4f && Math.abs(su.viewHeight - 720.0f) < 1.0e-4f,
                "synced viewport size");
            float[] lmMat = new float[16];
            rt.gbufferBridge().getTextureMatrix(1, lmMat);
            check(Math.abs(lmMat[0] - (1.0f / 256.0f)) < 1.0e-6f && Math.abs(lmMat[12] - (1.0f / 32.0f)) < 1.0e-6f,
                "textureMatrices[1] has vanilla lightmap matrix");
            checkEq(1L, nsb.stateApplyCount(), "steady frame skips redundant setGbufferShaderPrograms");
            rt.onShaderFrameEnd();

            // Disable -> listener notified and bridge disabled.
            final AtomicInteger disableEvents = new AtomicInteger();
            rt.setShaderDisableListener(new Runnable() {
                @Override public void run() { disableEvents.incrementAndGet(); }
            });
            b.shaderStateResponse = null;
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            check(!rt.gbufferBridge().isEnabled(), "disabled when native clears shader state");
            checkEq(0, rt.gbufferShadowFbo(), "gbufferShadowFbo cleared on disable");
            checkEq(1, disableEvents.get(), "shaderDisableListener invoked on disable");

            // CMD_SYNTH_MOUSE (36) recognized on clientCmd and rejected as wrong domain on serverCmd.
            final AtomicInteger clientMouseSeen = new AtomicInteger();
            rt.setClientCommandListener(new HostCoreRuntime.ClientCommandListener() {
                @Override
                public boolean onClientCommand(int opcode, int flags, byte[] payload, int off, int len) {
                    if (opcode == HostAbi.CMD_SYNTH_MOUSE && len == HostAbi.CMD_SYNTH_MOUSE_BYTES) {
                        clientMouseSeen.incrementAndGet();
                        return true;
                    }
                    return false;
                }
            });
            byte[] mousePayload = HostWorldActions.encodeSynthMouse(12.0f, 34.0f, 0, 1, 0);
            byte[] mouseRec = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_SYNTH_MOUSE, 0, mousePayload, 0, mousePayload.length);
            check(rt.rings().clientCmd.tryPush(mouseRec, 0, mouseRec.length), "push CMD_SYNTH_MOUSE clientCmd");
            rt.drainClientCommands();
            checkEq(1, clientMouseSeen.get(), "CMD_SYNTH_MOUSE dispatched to ClientCommandListener");
            check(!hasDiag(rt.diagnostics(), HostDiagRing.Severity.WARN, "CMD_UNKNOWN_OPCODE"),
                "CMD_SYNTH_MOUSE does not trigger CMD_UNKNOWN_OPCODE");

            check(rt.rings().serverCmd.tryPush(mouseRec, 0, mouseRec.length), "push CMD_SYNTH_MOUSE serverCmd");
            rt.drainServerCommands();
            check(hasDiag(rt.diagnostics(), HostDiagRing.Severity.WARN, "CMD_WRONG_DOMAIN"),
                "CMD_SYNTH_MOUSE on serverCmd logs CMD_WRONG_DOMAIN");

            rt.shutdown();
            check(rt.nativeShaderBridge() == null, "nativeShaderBridge cleared on shutdown");
            check(!nsb.hasAppliedState(), "nativeShaderBridge state cache reset on shutdown");
        } finally {
            rt.shutdown();
        }

        // 6c. 1.7.10 with gl_loader == 0 and attached client instance polls QUERY_SHADER_STATE.
        MockBackend b17 = new MockBackend();
        HostCoreRuntime rt17 = new HostCoreRuntime(b17, tmp.resolve("nsb-17"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt17.setGbufferGlCallbacksForTest(new StubGl());
            rt17.init(0L);
            rt17.onShaderFrameBegin(rt17.hostFrame().address());
            checkEq(0, b17.shaderStateQueries.get(), "1.7.10 without client instance skips native shader poll");
            rt17.setClientInstance(new Object());
            rt17.onFrameBegin(null);
            rt17.onShaderFrameBegin(rt17.hostFrame().address());
            checkEq(1, b17.shaderStateQueries.get(), "1.7.10 with client instance polls QUERY_SHADER_STATE");
        } finally {
            rt17.shutdown();
        }
    }

    private static void testJava21PostBindOffHeapRebindAndLazyUniforms(Path tmp) {
        // Simulate Java 21 JNI boot: allocAligned returns 0 before bind(), real addresses after bind().
        final boolean[] nativeLoaded = new boolean[] { false };
        final long[] next = new long[] { 0x40000000L };
        final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        NativeBackend deferred = new NativeBackend() {
            @Override public String backendName() { return "mock-j21"; }
            @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
            @Override public boolean bind(String absDllPath) { nativeLoaded[0] = true; return true; }
            @Override public boolean isBound() { return nativeLoaded[0]; }
            @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
                if (!nativeLoaded[0]) {
                    return new HeapRegion(0L, (int) bytes);
                }
                long rem = next[0] % align;
                if (rem != 0L) next[0] += (align - rem);
                long addr = next[0];
                next[0] += ((bytes + align - 1L) / align) * align;
                HeapRegion r = new HeapRegion(addr, (int) bytes);
                regions.put(Long.valueOf(addr), r);
                return r;
            }
            @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) { return frameAddr != 0L ? 0 : -1; }
            @Override public void shutdown() { nativeLoaded[0] = false; }
            @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) { return 0; }
            @Override public synchronized long query(long kind, long arg, long outAddr, long outCap) {
                if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                    HeapRegion dst = regions.get(Long.valueOf(outAddr));
                    if (dst != null && outCap >= 8L) {
                        dst.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                    }
                    return 8L;
                }
                return -1L;
            }
            @Override public int threadEnter() { return 0; }
            @Override public void threadLeave() {}
            @Override public int lastTrap() { return 0; }
            @Override public void releaseFence() {}
            @Override public void acquireFence() {}
            @Override public long loadLongAcquire(long addr) { return 0L; }
            @Override public void storeLongRelease(long addr, long value) {}
        };
        HostCoreRuntime rt = new HostCoreRuntime(deferred, tmp.resolve("j21-rebind"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt.setStrictSchemaHash(true);
            checkEq(0L, rt.hostFrame().address(), "pre-bind hostFrame address is 0 on Java 21 JNI");
            checkEq(0L, rt.rings().clientEvent.address(), "pre-bind ring address is 0");
            rt.hostFrame().putInt(HostAbi.HF_FB_WIDTH, 1600);
            check(deferred.bind("marrow.dll"), "bind native library");
            rt.verifyNativeAbi();
            check(rt.isSchemaHashVerified(), "verifyNativeAbi succeeded after post-bind re-resolution");
            check(rt.hostFrame().address() != 0L, "post-bind hostFrame address is non-zero");
            checkEq(HostAbi.FRAME_MAGIC, rt.hostFrame().getInt(HostAbi.HF_MAGIC), "hostFrame magic preserved");
            checkEq(1600, rt.hostFrame().getInt(HostAbi.HF_FB_WIDTH), "pre-bind hostFrame contents preserved");
            check(rt.rings().clientEvent.address() != 0L, "post-bind clientEvent ring address is non-zero");
            checkEq(rt.rings().clientEvent.address(), rt.hostFrame().getLong(HostAbi.HF_CLIENT_EVENT_RING_ADDR),
                "post-bind hostFrame ring pointer updated");
            check(rt.init(0L), "init succeeds with non-zero hostFrame address");

            // LazyGbufferGlCallbacks forwards the 6 uniform hooks from GlCallbacks.
            StubGl gl = new StubGl();
            rt.setGbufferGlCallbacksForTest(gl);
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 42;
            rt.setGbufferShaderPrograms(true, progs, 0, 0, 1024, 0, 0, 0);
            rt.onShaderFrameBegin(rt.hostFrame().address());
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            rt.gbufferBridge().setChunkOffset(1.0f, 2.0f, 3.0f);
            rt.gbufferBridge().setAlphaTestRef(0.5f);
            rt.gbufferBridge().setEntityColor(0.2f, 0.4f, 0.6f, 0.8f);
            rt.gbufferBridge().setEntityId(99);
            check(gl.uniformLocCalls > 0, "LazyGbufferGlCallbacks forwarded getUniformLocation");
            check(gl.uniformMat4Calls > 0, "LazyGbufferGlCallbacks forwarded uniformMatrix4fv");
            check(gl.uniform1iCalls > 0, "LazyGbufferGlCallbacks forwarded uniform1i");
            check(gl.uniform1fCalls > 0, "LazyGbufferGlCallbacks forwarded uniform1f");
            check(gl.uniform3fCalls > 0, "LazyGbufferGlCallbacks forwarded uniform3f");
            check(gl.uniform4fCalls > 0, "LazyGbufferGlCallbacks forwarded uniform4f");
            rt.onShaderFrameEnd();
        } finally {
            rt.shutdown();
        }
    }

    private static class StubGl implements GlCallbacks {
        int drawFbo;
        int readFbo;
        int prog;
        int blitCount;
        int lastBlitSrc;
        int lastBlitDst;
        int nextGenFbo = 500;
        int genFboCount;
        int lastAttachedTex;
        final List<Integer> deletedFbos = new ArrayList<Integer>();

        @Override
        public void bindFramebuffer(int target, int framebuffer) {
            recordGlThread();
            if (target == ShaderGbufferBridge.GL_READ_FRAMEBUFFER) {
                readFbo = framebuffer;
            } else if (target == ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER) {
                drawFbo = framebuffer;
            } else {
                readFbo = framebuffer;
                drawFbo = framebuffer;
            }
        }
        @Override public void drawBuffers(int[] buffers) {}
        @Override public void useProgram(int program) { recordGlThread(); prog = program; }
        @Override public void viewport(int x, int y, int width, int height) {}
        @Override public void activeTexture(int textureUnit) {}
        @Override public void bindTexture2D(int texture) {}
        @Override public void blitDepth(int srcFbo, int dstFbo, int sw, int sh, int dw, int dh) {
            blitCount++;
            lastBlitSrc = srcFbo;
            lastBlitDst = dstFbo;
        }
        @Override public int getBoundFramebuffer() { return drawFbo; }
        @Override public int getBoundReadFramebuffer() { return readFbo; }
        @Override public int getBoundProgram() { return prog; }
        @Override public int genFramebuffer() { genFboCount++; return nextGenFbo++; }
        @Override public void deleteFramebuffer(int fbo) { recordGlThread(); deletedFbos.add(Integer.valueOf(fbo)); }
        volatile Thread wrongThreadGlCaller;
        volatile Thread expectedGlThread;
        private void recordGlThread() {
            Thread exp = expectedGlThread;
            if (exp != null && Thread.currentThread() != exp) {
                wrongThreadGlCaller = Thread.currentThread();
            }
        }
        int uniformLocCalls;
        int uniformMat4Calls;
        int uniform1iCalls;
        int uniform1fCalls;
        int uniform3fCalls;
        int uniform4fCalls;
        @Override public void framebufferTexture2D(int t, int a, int tt, int tex, int lvl) { lastAttachedTex = tex; }
        @Override public int getUniformLocation(int program, String name) { uniformLocCalls++; return 1; }
        @Override public void uniformMatrix4fv(int loc, int count, boolean transpose, float[] matrices) { uniformMat4Calls++; }
        @Override public void uniform1i(int loc, int value) { uniform1iCalls++; }
        @Override public void uniform1f(int loc, float value) { uniform1fCalls++; }
        @Override public void uniform3f(int loc, float x, float y, float z) { uniform3fCalls++; }
        @Override public void uniform4f(int loc, float x, float y, float z, float w) { uniform4fCalls++; }
    }

    public static final class FakeFontId {
        public final String full;
        private FakeFontId(String full) { this.full = full; }
        public static FakeFontId fromNamespaceAndPath(String ns, String path) { return new FakeFontId(ns + ":" + path); }
    }

    public static final class FakeFontResource {
        private final byte[] data;
        public FakeFontResource(byte[] data) { this.data = data; }
        public InputStream open() { return new ByteArrayInputStream(data); }
    }

    public static final class FakeFontResourceManager {
        public final Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        public Optional<FakeFontResource> getResource(FakeFontId id) {
            byte[] d = id == null ? null : entries.get(id.full);
            return d == null ? Optional.<FakeFontResource>empty() : Optional.of(new FakeFontResource(d));
        }
    }

    public static final class FakeMcClient {
        private final FakeFontResourceManager rm;
        public FakeMcClient(FakeFontResourceManager rm) { this.rm = rm; }
        public FakeFontResourceManager getResourceManager() { return rm; }
    }

    public static final class FakeVcatLoc {
        private final String ns, path;
        public FakeVcatLoc(String ns, String path) { this.ns = ns; this.path = path; }
        public String ns() { return ns; }
        public String path() { return path; }
    }

    public static final class FakeVcatKey {
        private final FakeVcatLoc loc;
        public FakeVcatKey(String path) { this.loc = new FakeVcatLoc("minecraft", path); }
        public FakeVcatLoc loc() { return loc; }
    }

    public static final class FakeVcatComp {
        private final String text;
        public FakeVcatComp(String text) { this.text = text; }
        public String str() { return text; }
    }

    public static final class FakeVcatStack {
        private final FakeVcatItem item;
        public FakeVcatStack(FakeVcatItem item) { this.item = item; }
        public FakeVcatItem item() { return item; }
        public int maxStack() { return item.maxStack; }
        public int maxDmg() { return 0; }
    }

    public static final class FakeVcatItem {
        final int maxStack;
        final String name;
        public FakeVcatItem(int maxStack, String name) { this.maxStack = maxStack; this.name = name; }
        public int maxStack() { return maxStack; }
        public FakeVcatStack defStack() { return new FakeVcatStack(this); }
        public FakeVcatComp desc() { return new FakeVcatComp(name); }
    }

    public static final class FakeVcatFluid {
        final String name;
        public FakeVcatFluid(String name) { this.name = name; }
        public FakeVcatComp desc() { return new FakeVcatComp(name); }
    }

    public static final class FakeVcatReg<T> implements Iterable<T> {
        private final FakeVcatKey key;
        private final LinkedHashMap<FakeVcatLoc, T> map = new LinkedHashMap<FakeVcatLoc, T>();
        public FakeVcatReg(String path) { this.key = new FakeVcatKey(path); }
        public void add(String ns, String path, T val) { map.put(new FakeVcatLoc(ns, path), val); }
        public FakeVcatKey regKey() { return key; }
        public Set<FakeVcatLoc> keys() { return map.keySet(); }
        public Object getVal(FakeVcatLoc loc) { return map.get(loc); }
        @Override public Iterator<T> iterator() { return map.values().iterator(); }
    }

    public static final class FakeVcatBuiltIn {
        public static FakeVcatReg<FakeVcatItem> ITEMS;
        public static FakeVcatReg<FakeVcatFluid> FLUIDS;
    }

    private static byte[] buildMcnt(String[] ids) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[ids.length];
        int[] lens = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int itemOff = poolOff + poolBytes.length;
        int total = itemOff + ids.length * ItemDef88.STRIDE;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, poolBytes.length);
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, itemOff);
        Xxh64.putLe32(raw, dirBase + 4, ids.length);
        Xxh64.putLe32(raw, dirBase + 8, ItemDef88.STRIDE);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        for (int i = 0; i < ids.length; i++) {
            ItemDef88 def = new ItemDef88(
                i, ids[i], Xxh64.hash(ids[i]), offs[i], lens[i],
                64, 0, 0, ItemDef88.RARITY_COMMON, ItemDef88.ITEM_PLAIN,
                0, ItemDef88.ARMOR_NONE, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0
            );
            def.encodeRecord(raw, itemOff + i * ItemDef88.STRIDE);
        }
        return raw;
    }

    private static byte[] buildClotWithMcnt(byte[] mcnt) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES]);
        pad64(out);
        int offGran = out.size() >>> 6;
        out.write(mcnt);
        pad64(out);
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, HostCoreRuntime.SECT_CONTENT_DEFS + 1);
        int base = HostCoreRuntime.CLOT_HEADER_BYTES + HostCoreRuntime.SECT_CONTENT_DEFS * 16;
        Xxh64.putLe32(img, base, offGran);
        Xxh64.putLe32(img, base + 4, 1);
        HostCoreRuntime.putLe64(img, base + 8, mcnt.length);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static void pad64(ByteArrayOutputStream out) {
        int rem = out.size() & 63;
        if (rem != 0) {
            byte[] zeros = new byte[64 - rem];
            out.write(zeros, 0, zeros.length);
        }
    }

    private static final class Rec {
        final long hash;
        final byte[] key, name, desc;
        final int flags;
        Rec(long hash, byte[] key, byte[] name, byte[] desc, int flags) {
            this.hash = hash; this.key = key; this.name = name; this.desc = desc; this.flags = flags;
        }
    }

    // -------------------------------------------------------------------------
    // 8. V11: shaded terrain setting, lastTrap skip, WorldIdMap17 latch,
    //    and MarrowBridge.suppressVanillaClouds
    // -------------------------------------------------------------------------

    private static void testV11ShadedTerrainLastTrapWorldIdLatchAndClouds(Path tmp) throws Exception {
        String prevShadedProp = System.getProperty(HostCoreRuntime.CFG_VESSEL_SHADED_MDI);
        boolean prevClouds = MarrowBridge.suppressVanillaClouds;
        try {
            // 8a. Shaded terrain is on by default; -Dvessel.shaded_mdi turns it off.
            System.clearProperty(HostCoreRuntime.CFG_VESSEL_SHADED_MDI);
            HostCoreRuntime rtDefault = new HostCoreRuntime(
                new MockBackend(), tmp.resolve("v11-shaded"), HostAbi.MC_1_21_1, true, false, false);
            check(rtDefault.isShadedTerrainEnabled(), "shaded terrain defaults to on");
            rtDefault.shutdown();
            System.setProperty(HostCoreRuntime.CFG_VESSEL_SHADED_MDI, "off");
            MockBackend b = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v11-rt"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rt.setGbufferGlCallbacksForTest(new StubGl());
                check(rt.init(0x5678L), "v11 rt.init succeeded");
                check(!rt.isShadedTerrainEnabled(), "-Dvessel.shaded_mdi=off turns shaded terrain off");

                // 8b. The config key overrides the property, reaches the backend, and ignores unknown values.
                checkEq(0, rt.setConfig(HostCoreRuntime.CFG_VESSEL_SHADED_MDI, "true"), "setConfig vessel.shaded_mdi rc=0");
                check(rt.isShadedTerrainEnabled(), "setConfig turns shaded terrain on");
                checkEq("true", b.configs.get(HostCoreRuntime.CFG_VESSEL_SHADED_MDI), "backend received vessel.shaded_mdi");
                rt.setConfig(HostCoreRuntime.CFG_VESSEL_SHADED_MDI, "maybe");
                check(rt.isShadedTerrainEnabled(), "unknown value keeps the current setting");

                // 8c. Second init is a no-op and does not re-apply the property.
                check(rt.init(0x5678L), "second init returns true");
                check(rt.isShadedTerrainEnabled(), "second init does not overwrite the setting");

                // 8d. dispatch() skips backend.lastTrap() when rc >= 0, queries it when rc < 0.
                b.nextDispatchRc = 0;
                b.nextTrapCode = 77;
                checkEq(0, rt.dispatch(HostAbi.HOOK_FRAME_BEGIN), "dispatch rc=0");
                checkEq(0, b.lastTrapCalls.get(), "lastTrap skipped when dispatch rc == 0");
                b.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
                checkEq(HostAbi.OUT_CANCEL_EVENT, rt.dispatch(HostAbi.HOOK_FRAME_BEGIN), "dispatch rc > 0");
                checkEq(0, b.lastTrapCalls.get(), "lastTrap skipped when dispatch rc > 0");
                b.nextDispatchRc = Integer.MIN_VALUE;
                checkEq(Integer.MIN_VALUE, rt.dispatch(HostAbi.HOOK_FRAME_BEGIN), "dispatch rc < 0");
                checkEq(1, b.lastTrapCalls.get(), "lastTrap queried when dispatch rc < 0");
                check(hasDiag(rt.diagnostics(), HostDiagRing.Severity.ERROR, "NATIVE_TRAP"),
                    "NATIVE_TRAP logged on trapCode != 0");
                b.nextDispatchRc = 0;
                b.nextTrapCode = 0;

                // 8e. MarrowBridge.suppressVanillaClouds tracks NativeShaderBridge.isSuppressVanillaClouds().
                check(!MarrowBridge.shouldSkipVanillaClouds(), "suppressVanillaClouds starts false");
                int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 11;
                byte[] withClouds = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
                NativeShaderBridge.ShaderState.encode(
                    true, HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS, 1024, 2, 3, 4, progs, withClouds, 0);
                b.shaderStateResponse = withClouds;
                long addr = rt.hostFrame().address();
                rt.onFrameBegin(null);
                rt.onShaderFrameBegin(addr);
                check(MarrowBridge.shouldSkipVanillaClouds(), "suppressVanillaClouds true when flag set");
                check(MarrowBridge.suppressVanillaClouds, "suppressVanillaClouds field true");
                rt.onShaderFrameEnd();

                // Disable shaders via native clear -> resets to false.
                b.shaderStateResponse = null;
                rt.onFrameBegin(null);
                rt.onShaderFrameBegin(addr);
                check(!MarrowBridge.shouldSkipVanillaClouds(), "suppressVanillaClouds reset false on native disable");
                rt.onShaderFrameEnd();

                // Re-enable, test manual disable -> false, then re-enable via reset native state and test shutdown.
                b.shaderStateResponse = withClouds;
                rt.onFrameBegin(null);
                rt.onShaderFrameBegin(addr);
                check(MarrowBridge.shouldSkipVanillaClouds(), "suppressVanillaClouds true after re-enable");
                rt.onShaderFrameEnd();
                rt.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
                check(!MarrowBridge.shouldSkipVanillaClouds(), "suppressVanillaClouds reset false on manual disable");
                b.shaderStateResponse = null;
                rt.onFrameBegin(null);
                rt.onShaderFrameBegin(addr);
                rt.onShaderFrameEnd();
                b.shaderStateResponse = withClouds;
                rt.onFrameBegin(null);
                rt.onShaderFrameBegin(addr);
                check(MarrowBridge.shouldSkipVanillaClouds(), "suppressVanillaClouds true before shutdown");
                rt.onShaderFrameEnd();

                // 8f. WorldIdMap17 corrupt-file load failure latches and refuses overwrite on save.
                Path badWorld = tmp.resolve("v11-bad-world");
                Path badRemap = java.nio.file.Paths.get(WorldIdMap17.buildRemapPath(badWorld.toAbsolutePath().toString()));
                Files.createDirectories(badRemap.getParent());
                byte[] corruptBytes = "CORRUPT_MSAV_DO_NOT_OVERWRITE".getBytes(StandardCharsets.UTF_8);
                Files.write(badRemap, corruptBytes);
                rt.onWorldLoad(badWorld);
                check(hasDiag(rt.diagnostics(), HostDiagRing.Severity.ERROR, "WORLD_ID_MAP_LOAD_FAIL"),
                    "corrupt WorldIdMap17 logs WORLD_ID_MAP_LOAD_FAIL");
                rt.worldIdMap17().reconcileBlocks(Collections.singletonList("demo:added_after_fail"));
                rt.onWorldSave(badWorld);
                check(hasDiag(rt.diagnostics(), HostDiagRing.Severity.WARN, "WORLD_ID_MAP_SAVE_SKIPPED"),
                    "onWorldSave skips overwrite after load failure");
                check(Arrays.equals(corruptBytes, Files.readAllBytes(badRemap)),
                    "corrupt remap file bytes preserved verbatim");

                // Next successful load resets the latch.
                Path goodWorld = tmp.resolve("v11-good-world");
                rt.onWorldLoad(goodWorld);
                rt.worldIdMap17().reconcileBlocks(Collections.singletonList("demo:clean_block"));
                rt.onWorldSave(goodWorld);
                Path goodRemap = java.nio.file.Paths.get(WorldIdMap17.buildRemapPath(goodWorld.toAbsolutePath().toString()));
                check(Files.isRegularFile(goodRemap), "subsequent clean world saves remap file");
            } finally {
                rt.shutdown();
            }
            check(!MarrowBridge.shouldSkipVanillaClouds(), "suppressVanillaClouds reset false on shutdown");
        } finally {
            if (prevShadedProp == null) {
                System.clearProperty(HostCoreRuntime.CFG_VESSEL_SHADED_MDI);
            } else {
                System.setProperty(HostCoreRuntime.CFG_VESSEL_SHADED_MDI, prevShadedProp);
            }
            MarrowBridge.suppressVanillaClouds = prevClouds;
        }
    }

    // -------------------------------------------------------------------------
    // 9. V11: MinecraftAdapter17 actions, dirty-section gate, hideGUI, re-entrancy
    // -------------------------------------------------------------------------

    private static byte[] buildMvmap17(String[][] classes, String[][] fields, String[][] methods) throws IOException {
        List<Rec> recs = new ArrayList<Rec>();
        for (String[] c : classes) {
            byte[] k = ("C\t" + c[0]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, c[1].getBytes(StandardCharsets.UTF_8), new byte[0], SymbolTable.KIND_CLASS));
        }
        for (String[] f : fields) {
            byte[] k = ("F\t" + f[0] + "\t" + f[1]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, f[2].getBytes(StandardCharsets.UTF_8),
                f[3].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_FIELD));
        }
        for (String[] m : methods) {
            byte[] k = ("M\t" + m[0] + "\t" + m[1] + "\t" + m[2]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, m[3].getBytes(StandardCharsets.UTF_8),
                m[4].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_METHOD));
        }
        Collections.sort(recs, new Comparator<Rec>() {
            @Override public int compare(Rec a, Rec b) { return Long.compareUnsigned(a.hash, b.hash); }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] ko = new int[recs.size()];
        int[] no = new int[recs.size()];
        int[] doff = new int[recs.size()];
        for (int i = 0; i < recs.size(); i++) {
            Rec r = recs.get(i);
            ko[i] = pool.size(); pool.write(r.key);
            no[i] = pool.size(); pool.write(r.name);
            doff[i] = pool.size(); pool.write(r.desc);
        }
        byte[] pb = pool.toByteArray();
        int body = SymbolTable.HEADER_BYTES + recs.size() * SymbolTable.ENTRY_BYTES + pb.length;
        byte[] out = new byte[body + SymbolTable.CHECKSUM_BYTES];
        System.arraycopy(new byte[] { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 }, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, HostAbi.MC_1_7_10);
        Xxh64.putLe32(out, 12, classes.length);
        Xxh64.putLe32(out, 16, fields.length);
        Xxh64.putLe32(out, 20, methods.length);
        Xxh64.putLe32(out, 24, pb.length);
        for (int i = 0; i < recs.size(); i++) {
            Rec r = recs.get(i);
            int o = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            for (int j = 0; j < 8; j++) out[o + j] = (byte) (r.hash >>> (j * 8));
            Xxh64.putLe32(out, o + 8, ko[i]);
            Xxh64.putLe32(out, o + 12, r.key.length);
            Xxh64.putLe32(out, o + 16, no[i]);
            Xxh64.putLe32(out, o + 20, r.name.length);
            Xxh64.putLe32(out, o + 24, r.desc.length == 0 ? 0 : doff[i]);
            Xxh64.putLe32(out, o + 28, r.desc.length);
            Xxh64.putLe32(out, o + 32, r.flags);
        }
        System.arraycopy(pb, 0, out, SymbolTable.HEADER_BYTES + recs.size() * SymbolTable.ENTRY_BYTES, pb.length);
        byte[] sum = Blake3.hash(Arrays.copyOf(out, body));
        System.arraycopy(sum, 0, out, body, SymbolTable.CHECKSUM_BYTES);
        return out;
    }

    public static final class V11Gs17 { public boolean hideGUI; public int guiScale = 1; }
    public static final class V11Prov17 { public int dimensionId = 0; }
    public static final class V11World17 {
        public final V11Prov17 provider = new V11Prov17();
        public final boolean isRemote = false;
        public final List<Object> spawned = new ArrayList<Object>();
        public boolean spawnEntityInWorld(Object e) { spawned.add(e); return true; }
    }
    public static final class V11Chunk17 {
        public final V11World17 worldObj;
        public final int xPosition;
        public final int zPosition;
        public final Object[] storageArrays = new Object[16];
        public int storageReads;
        public V11Chunk17(V11World17 w, int cx, int cz) { this.worldObj = w; this.xPosition = cx; this.zPosition = cz; }
        public Object[] getBlockStorageArray() { storageReads++; return storageArrays; }
    }
    public static final class V11Net17 {
        public double x, y, z; public float yaw, pitch; public int calls;
        public void setPlayerLocation(double x, double y, double z, float yaw, float pitch) {
            this.x = x; this.y = y; this.z = z; this.yaw = yaw; this.pitch = pitch; this.calls++;
        }
    }
    public static final class V11Player17 {
        public final V11World17 worldObj;
        public final V11Net17 playerNetServerHandler = new V11Net17();
        public V11Player17(V11World17 w) { this.worldObj = w; }
        public int getEntityId() { return 7; }
    }
    public static final class V11Cfg17 { public final List<Object> playerEntityList = new ArrayList<Object>(); }
    public static final class V11Srv17 {
        public final V11Cfg17 cfg = new V11Cfg17();
        public V11World17 ow;
        public V11Cfg17 getConfigurationManager() { return cfg; }
        public V11World17 worldServerForDimension(int d) { return d == 0 ? ow : null; }
    }
    public static final class V11Item17 {}
    public static final class V11Stack17 {
        public int stackSize; public int damage; public final V11Item17 item;
        public V11Stack17(V11Item17 item, int count, int dmg) { this.item = item; this.stackSize = count; this.damage = dmg; }
        public V11Stack17(V11Item17 item, int count) { this(item, count, 0); }
        public int getMaxStackSize() { return 64; }
    }
    public static final class V11EntityItem17 {
        public final V11Stack17 stack; public int delayBeforeCanPickup;
        public double motionX, motionY, motionZ;
        public V11EntityItem17(V11World17 w, double x, double y, double z, V11Stack17 s) { this.stack = s; }
    }
    public static final class V11Screen17 {
        public int width = 640, height = 360, eventButton; public long lastMouseEvent;
        public int clicks; public int lastX, lastY, lastBtn;
        public MinecraftAdapter17 reenterAdapter;
        public boolean sawDispatchingFlag;
        public void mouseClicked(int x, int y, int btn) {
            clicks++; lastX = x; lastY = y; lastBtn = btn;
            sawDispatchingFlag = HostWorldActions.isCurrentThreadDispatchingSyntheticMouse();
            if (reenterAdapter != null) {
                reenterAdapter.pollInput();
            }
        }
    }
    public static final class V11Mc17 {
        public final V11Gs17 gameSettings = new V11Gs17();
        public V11Screen17 currentScreen;
        public int displayWidth = 640, displayHeight = 360;
    }

    private static void testV11Adapter17ActionsDirtyGateAndHideGui(Path tmp) throws Exception {
        String cMc = V11Mc17.class.getName().replace('.', '/');
        String cGs = V11Gs17.class.getName().replace('.', '/');
        String cScr = V11Screen17.class.getName().replace('.', '/');
        String cSrv = V11Srv17.class.getName().replace('.', '/');
        String cCfg = V11Cfg17.class.getName().replace('.', '/');
        String cPl = V11Player17.class.getName().replace('.', '/');
        String cNet = V11Net17.class.getName().replace('.', '/');
        String cW = V11World17.class.getName().replace('.', '/');
        String cProv = V11Prov17.class.getName().replace('.', '/');
        String cChk = V11Chunk17.class.getName().replace('.', '/');
        String cIt = V11Item17.class.getName().replace('.', '/');
        String cStk = V11Stack17.class.getName().replace('.', '/');
        String cEi = V11EntityItem17.class.getName().replace('.', '/');
        String cEnt = "java/lang/Object";
        byte[] mvmap = buildMvmap17(
            new String[][] {
                { "net/minecraft/client/Minecraft", cMc },
                { "net/minecraft/client/settings/GameSettings", cGs },
                { "net/minecraft/client/gui/GuiScreen", cScr },
                { "net/minecraft/server/MinecraftServer", cSrv },
                { "net/minecraft/server/management/ServerConfigurationManager", cCfg },
                { "net/minecraft/entity/player/EntityPlayerMP", cPl },
                { "net/minecraft/network/NetHandlerPlayServer", cNet },
                { "net/minecraft/world/World", cW },
                { "net/minecraft/world/WorldServer", cW },
                { "net/minecraft/world/WorldProvider", cProv },
                { "net/minecraft/world/chunk/Chunk", cChk },
                { "net/minecraft/item/Item", cIt },
                { "net/minecraft/item/ItemStack", cStk },
                { "net/minecraft/entity/item/EntityItem", cEi },
                { "net/minecraft/entity/Entity", cEnt },
            },
            new String[][] {
                { "net/minecraft/client/Minecraft", "gameSettings", "gameSettings", "L" + cGs + ";" },
                { "net/minecraft/client/Minecraft", "currentScreen", "currentScreen", "L" + cScr + ";" },
                { "net/minecraft/client/Minecraft", "displayWidth", "displayWidth", "I" },
                { "net/minecraft/client/Minecraft", "displayHeight", "displayHeight", "I" },
                { "net/minecraft/client/settings/GameSettings", "hideGUI", "hideGUI", "Z" },
                { "net/minecraft/client/settings/GameSettings", "guiScale", "guiScale", "I" },
                { "net/minecraft/client/gui/GuiScreen", "width", "width", "I" },
                { "net/minecraft/client/gui/GuiScreen", "height", "height", "I" },
                { "net/minecraft/client/gui/GuiScreen", "eventButton", "eventButton", "I" },
                { "net/minecraft/client/gui/GuiScreen", "lastMouseEvent", "lastMouseEvent", "J" },
                { "net/minecraft/server/management/ServerConfigurationManager", "playerEntityList", "playerEntityList", "Ljava/util/List;" },
                { "net/minecraft/entity/player/EntityPlayerMP", "playerNetServerHandler", "playerNetServerHandler", "L" + cNet + ";" },
                { "net/minecraft/world/World", "provider", "provider", "L" + cProv + ";" },
                { "net/minecraft/world/World", "isRemote", "isRemote", "Z" },
                { "net/minecraft/world/WorldProvider", "dimensionId", "dimensionId", "I" },
                { "net/minecraft/world/chunk/Chunk", "worldObj", "worldObj", "L" + cW + ";" },
                { "net/minecraft/world/chunk/Chunk", "xPosition", "xPosition", "I" },
                { "net/minecraft/world/chunk/Chunk", "zPosition", "zPosition", "I" },
                { "net/minecraft/item/ItemStack", "stackSize", "stackSize", "I" },
                { "net/minecraft/entity/item/EntityItem", "delayBeforeCanPickup", "delayBeforeCanPickup", "I" },
            },
            new String[][] {
                { "net/minecraft/client/gui/GuiScreen", "mouseClicked", "(III)V", "mouseClicked", "(III)V" },
                { "net/minecraft/server/MinecraftServer", "getConfigurationManager",
                    "()Lnet/minecraft/server/management/ServerConfigurationManager;", "getConfigurationManager", "()L" + cCfg + ";" },
                { "net/minecraft/server/MinecraftServer", "worldServerForDimension",
                    "(I)Lnet/minecraft/world/WorldServer;", "worldServerForDimension", "(I)L" + cW + ";" },
                { "net/minecraft/network/NetHandlerPlayServer", "setPlayerLocation", "(DDDFF)V", "setPlayerLocation", "(DDDFF)V" },
                { "net/minecraft/world/World", "spawnEntityInWorld", "(Lnet/minecraft/entity/Entity;)Z", "spawnEntityInWorld", "(Ljava/lang/Object;)Z" },
                { "net/minecraft/world/chunk/Chunk", "getBlockStorageArray", "()[Lnet/minecraft/world/chunk/storage/ExtendedBlockStorage;",
                    "getBlockStorageArray", "()[Ljava/lang/Object;" },
                { "net/minecraft/item/ItemStack", "<init>", "(Lnet/minecraft/item/Item;II)V", "<init>", "(L" + cIt + ";II)V" },
                { "net/minecraft/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I" },
                { "net/minecraft/entity/item/EntityItem", "<init>",
                    "(Lnet/minecraft/world/World;DDDLnet/minecraft/item/ItemStack;)V", "<init>", "(L" + cW + ";DDDL" + cStk + ";)V" },
            });
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v11-ad17"), HostAbi.MC_1_7_10, true, false, false);
        rt.loadMappings(mvmap);
        MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
        final AtomicInteger mousePolls = new AtomicInteger();
        ad.setLwjgl2Backend(new MinecraftAdapter17.Lwjgl2Backend() {
            @Override public boolean isDisplayCreated() { return false; }
            @Override public float getPixelScaleFactor() { return 1.0f; }
            @Override public void setDisplayLocation(int x, int y) {}
            @Override public boolean isMouseCreated() { return true; }
            @Override public int getMouseX() { mousePolls.incrementAndGet(); return 12; }
            @Override public int getMouseY() { return 34; }
            @Override public int getDWheel() { return 0; }
            @Override public boolean isMouseButtonDown(int button) { return button == 0; }
            @Override public boolean isMouseGrabbed() { return false; }
            @Override public void setMouseGrabbed(boolean grabbed) {}
            @Override public boolean isKeyboardCreated() { return false; }
            @Override public boolean isKeyDown(int dik) { return false; }
            @Override public boolean getEventKeyState() { return false; }
            @Override public int getEventKey() { return 0; }
            @Override public char getEventCharacter() { return 0; }
            @Override public long getEventNanoseconds() { return 0L; }
        });
        ad.install();
        try {
            V11Mc17 mc = new V11Mc17();
            V11Screen17 scr = new V11Screen17();
            scr.reenterAdapter = ad;
            mc.currentScreen = scr;
            ad.onInit(mc, HostAbi.MC_1_7_10);

            // hideGUI change-only forwarding -> "hud.hidden".
            int cfgBefore = b.setConfigCalls.get();
            ad.onFrameBegin(mc);
            checkEq("0", b.configs.get("hud.hidden"), "1.7.10 initial hud.hidden=0");
            int afterFirst = b.setConfigCalls.get();
            checkEq(cfgBefore + 1, afterFirst, "1.7.10 emitted hud.hidden once");
            ad.onFrameBegin(mc);
            checkEq(afterFirst, b.setConfigCalls.get(), "1.7.10 steady frame emits 0 setConfig");
            mc.gameSettings.hideGUI = true;
            ad.onFrameBegin(mc);
            checkEq("1", b.configs.get("hud.hidden"), "1.7.10 hideGUI=true emits hud.hidden=1");
            checkEq(afterFirst + 1, b.setConfigCalls.get(), "1.7.10 transition emits exactly once");

            // onSectionDirty feeds ChunkIngestRing only while a mod subscribes to one of the hooks 40..42.
            V11World17 world = new V11World17();
            V11Chunk17 chunk = new V11Chunk17(world, 2, 3);
            rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, 0L);
            rt.syncHooksMask();
            check(!ad.onSectionDirty(chunk, 4, true), "1.7.10 onSectionDirty skipped without a terrain hook");
            checkEq(0, chunk.storageReads, "1.7.10 chunk storage untouched when gated");
            rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_ENTITY_CULL);
            rt.syncHooksMask();
            check(ad.onSectionDirty(chunk, 4, true), "1.7.10 onSectionDirty runs when HOOK_ENTITY_CULL set");
            check(chunk.storageReads > 0, "1.7.10 chunk storage read when HOOK_ENTITY_CULL set");

            // CMD_SYNTH_MOUSE (36) + re-entrancy suppression of pollInput().
            byte[] click = HostWorldActions.encodeSynthMouse(
                100.0f, 50.0f, HostAbi.SYNTH_MOUSE_BUTTON_LEFT, HostAbi.SYNTH_MOUSE_ACTION_DOWN, 0);
            check(ad.onClientCommand(HostAbi.CMD_SYNTH_MOUSE, 0, click, 0, click.length), "1.7.10 CMD_SYNTH_MOUSE handled");
            checkEq(1, scr.clicks, "1.7.10 GuiScreen.mouseClicked invoked");
            check(scr.sawDispatchingFlag, "1.7.10 dispatching synthetic mouse flag set during callback");
            checkEq(0, mousePolls.get(), "1.7.10 pollInput suppressed mouse read during synthetic dispatch");

            // CMD_DROP_ITEMS (10) pending queue + flush on onServerTick, and CMD_TELEPORT (4).
            V11Srv17 srv = new V11Srv17();
            V11Player17 pl = new V11Player17(world);
            srv.cfg.playerEntityList.add(pl);
            V11Item17 customItem = new V11Item17();
            ad.registerItemBinding(1, "demo:gear", 4096, customItem);
            long keyBits = HostWorldActions.packItemKey(Xxh64.hash("demo:gear"), 0);
            byte[] drop = HostWorldActions.encodeDropItems(0, 0, 5, 64, 6, keyBits, 3L);
            check(ad.onServerCommand(HostAbi.CMD_DROP_ITEMS, 0, drop, 0, drop.length), "1.7.10 CMD_DROP_ITEMS queued");
            checkEq(1, ad.worldActions().pendingDropCount(), "1.7.10 drop pending before server attach");
            srv.ow = world;
            ad.onServerTick(srv);
            checkEq(0, ad.worldActions().pendingDropCount(), "1.7.10 drop flushed on server tick");
            checkEq(1, world.spawned.size(), "1.7.10 spawned EntityItem on flush");

            byte[] tp = HostWorldActions.encodeTeleport(12.5, 70.0, -4.5, 0, 90.0f, 15.0f, 0);
            check(ad.onServerCommand(HostAbi.CMD_TELEPORT, 0, tp, 0, tp.length), "1.7.10 CMD_TELEPORT handled");
            checkEq(1, pl.playerNetServerHandler.calls, "1.7.10 setPlayerLocation invoked");
            check(Math.abs(pl.playerNetServerHandler.x - 12.5) < 1e-6, "1.7.10 teleport x updated");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }
    private static byte[] buildMvmap(int mcCode, String[][] classes, String[][] fields, String[][] methods) throws IOException {
        List<Rec> recs = new ArrayList<Rec>();
        for (String[] c : classes) {
            byte[] k = ("C\t" + c[0]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, c[1].getBytes(StandardCharsets.UTF_8), new byte[0], SymbolTable.KIND_CLASS));
        }
        for (String[] f : fields) {
            byte[] k = ("F\t" + f[0] + "\t" + f[1]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, f[2].getBytes(StandardCharsets.UTF_8),
                f[3].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_FIELD | SymbolTable.FLAG_STATIC));
        }
        for (String[] m : methods) {
            byte[] k = ("M\t" + m[0] + "\t" + m[1] + "\t" + m[2]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, m[3].getBytes(StandardCharsets.UTF_8),
                m[4].getBytes(StandardCharsets.UTF_8), SymbolTable.KIND_METHOD));
        }
        Collections.sort(recs, new Comparator<Rec>() {
            @Override
            public int compare(Rec a, Rec b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                if (c != 0) return c;
                int min = Math.min(a.key.length, b.key.length);
                for (int i = 0; i < min; i++) {
                    int d = (a.key[i] & 0xFF) - (b.key[i] & 0xFF);
                    if (d != 0) return d;
                }
                return Integer.compare(a.key.length, b.key.length);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = recs.size();
        byte[] out = new byte[SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES];
        System.arraycopy(new byte[] { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 }, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, mcCode);
        Xxh64.putLe32(out, 12, classes.length);
        Xxh64.putLe32(out, 16, fields.length);
        Xxh64.putLe32(out, 20, methods.length);
        for (int i = 0; i < n; i++) {
            Rec r = recs.get(i);
            int ko = pool.size(); pool.write(r.key);
            int no = pool.size(); pool.write(r.name);
            int dOff = pool.size(); pool.write(r.desc);
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            HostCoreRuntime.putLe64(out, off, r.hash);
            Xxh64.putLe32(out, off + 8, ko);
            Xxh64.putLe32(out, off + 12, r.key.length);
            Xxh64.putLe32(out, off + 16, no);
            Xxh64.putLe32(out, off + 20, r.name.length);
            Xxh64.putLe32(out, off + 24, dOff);
            Xxh64.putLe32(out, off + 28, r.desc.length);
            Xxh64.putLe32(out, off + 32, r.flags);
        }
        byte[] poolBytes = pool.toByteArray();
        Xxh64.putLe32(out, 24, poolBytes.length);
        byte[] full = new byte[out.length + poolBytes.length + SymbolTable.CHECKSUM_BYTES];
        System.arraycopy(out, 0, full, 0, out.length);
        System.arraycopy(poolBytes, 0, full, out.length, poolBytes.length);
        System.arraycopy(Blake3.hash(full, 0, out.length + poolBytes.length), 0, full,
            out.length + poolBytes.length, SymbolTable.CHECKSUM_BYTES);
        return full;
    }

    private static final class HeapRegion implements OffHeapRegion {
        private volatile long addr;
        private final byte[] data;
        private final ByteBuffer buf;
        HeapRegion(long addr, int size) {
            this.addr = addr;
            this.data = new byte[size];
            this.buf = ByteBuffer.wrap(this.data).order(ByteOrder.LITTLE_ENDIAN);
        }
        @Override public long address() { return addr; }
        @Override public long byteSize() { return data.length; }
        @Override public synchronized byte getByte(long o) { return buf.get((int) o); }
        @Override public synchronized short getShort(long o) { return buf.getShort((int) o); }
        @Override public synchronized int getInt(long o) { return buf.getInt((int) o); }
        @Override public synchronized long getLong(long o) { return buf.getLong((int) o); }
        @Override public synchronized float getFloat(long o) { return buf.getFloat((int) o); }
        @Override public synchronized double getDouble(long o) { return buf.getDouble((int) o); }
        @Override public synchronized void putByte(long o, byte v) { buf.put((int) o, v); }
        @Override public synchronized void putShort(long o, short v) { buf.putShort((int) o, v); }
        @Override public synchronized void putInt(long o, int v) { buf.putInt((int) o, v); }
        @Override public synchronized void putLong(long o, long v) { buf.putLong((int) o, v); }
        @Override public synchronized void putFloat(long o, float v) { buf.putFloat((int) o, v); }
        @Override public synchronized void putDouble(long o, double v) { buf.putDouble((int) o, v); }
        @Override public synchronized void getBytes(long o, byte[] dst, int dOff, int len) { System.arraycopy(data, (int) o, dst, dOff, len); }
        @Override public synchronized void putBytes(long o, byte[] src, int sOff, int len) { System.arraycopy(src, sOff, data, (int) o, len); }
        @Override public synchronized long loadLongAcquire(long o) { return buf.getLong((int) o); }
        @Override public synchronized void storeLongRelease(long o, long v) { buf.putLong((int) o, v); }
        @Override public synchronized void fillZero(long o, long len) { Arrays.fill(data, (int) o, (int) (o + len), (byte) 0); }
    }

    private static final class MockBackend implements NativeBackend {
        private long nextAddr = 0x20000000L;
        private final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        final Map<String, String> configs = Collections.synchronizedMap(new LinkedHashMap<String, String>());
        final List<String> configOrder = new CopyOnWriteArrayList<String>();
        final List<Long> dispatchedHooks = new CopyOnWriteArrayList<Long>();
        final AtomicInteger setConfigCalls = new AtomicInteger();
        final AtomicInteger lastTrapCalls = new AtomicInteger();
        final AtomicInteger pollControlCalls = new AtomicInteger();
        volatile int nextDispatchRc;
        volatile int nextTrapCode;
        volatile long hooksMask;
        volatile boolean bound = true;
        volatile byte[] shaderStateResponse;
        final AtomicInteger shaderStateQueries = new AtomicInteger();
        volatile byte[] shaderStageFbosResponse;
        final AtomicInteger shaderStageFbosQueries = new AtomicInteger();
        volatile byte[] shaderPackMetaResponse;
        final AtomicInteger shaderPackMetaQueries = new AtomicInteger();
        volatile byte[] shaderBlockEntityLutResponse;
        volatile long shaderBlockEntityLutOverrideProbe = Long.MIN_VALUE;
        final AtomicInteger shaderBlockEntityLutProbeQueries = new AtomicInteger();
        final AtomicInteger shaderBlockEntityLutCopyQueries = new AtomicInteger();
        volatile RuntimeException dispatchThrow;
        volatile byte[] clotSectionResponse;
        volatile String rejectConfigKey;
        volatile int rejectConfigRc = -2;
        volatile Runnable onDispatch;

        @Override public String backendName() { return "mock"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String absDllPath) { bound = true; return true; }
        @Override public boolean isBound() { return bound; }
        @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
            long rem = nextAddr % align;
            if (rem != 0L) nextAddr += (align - rem);
            long addr = nextAddr;
            nextAddr += ((bytes + align - 1L) / align) * align;
            HeapRegion r = new HeapRegion(addr, (int) bytes);
            regions.put(Long.valueOf(addr), r);
            return r;
        }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public synchronized int init(long frameAddr, long glLoaderAddr) {
            HeapRegion f = regions.get(Long.valueOf(frameAddr));
            if (f != null && hooksMask != 0L) {
                f.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, hooksMask);
            }
            return 0;
        }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) {
            dispatchedHooks.add(Long.valueOf(hookBit));
            Runnable cb = onDispatch;
            if (cb != null) {
                cb.run();
            }
            RuntimeException ex = dispatchThrow;
            if (ex != null) {
                throw ex;
            }
            return nextDispatchRc;
        }
        @Override public int pollControl(long frameAddr) { pollControlCalls.incrementAndGet(); return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 4096L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) {
            setConfigCalls.incrementAndGet();
            configOrder.add(key);
            String rk = rejectConfigKey;
            if (rk != null && rk.equals(key)) {
                return rejectConfigRc;
            }
            configs.put(key, val);
            return 0;
        }
        @Override public synchronized long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= 8L) {
                    dst.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                }
                return 8L;
            }
            if (kind == HostAbi.QUERY_CLOT_SECTION && arg == HostCoreRuntime.SECT_RECIPE_GRAPH) {
                byte[] resp = clotSectionResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_STATE) {
                shaderStateQueries.incrementAndGet();
                byte[] resp = shaderStateResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_STAGE_FBOS) {
                shaderStageFbosQueries.incrementAndGet();
                byte[] resp = shaderStageFbosResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_PACK_META) {
                shaderPackMetaQueries.incrementAndGet();
                byte[] resp = shaderPackMetaResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_BLOCK_ENTITY_LUT) {
                long overrideProbe = shaderBlockEntityLutOverrideProbe;
                if (outAddr == 0L && outCap == 0L) {
                    shaderBlockEntityLutProbeQueries.incrementAndGet();
                    if (overrideProbe != Long.MIN_VALUE) {
                        return overrideProbe;
                    }
                    byte[] resp = shaderBlockEntityLutResponse;
                    return resp == null ? 0L : resp.length;
                }
                shaderBlockEntityLutCopyQueries.incrementAndGet();
                byte[] resp = shaderBlockEntityLutResponse;
                if (resp == null) {
                    return 0L;
                }
                if (outCap < resp.length) {
                    return resp.length;
                }
                HeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() {
            lastTrapCalls.incrementAndGet();
            return nextTrapCode;
        }
        @Override public void releaseFence() {}
        @Override public void acquireFence() {}
        @Override public long loadLongAcquire(long addr) { return 0L; }
        @Override public void storeLongRelease(long addr, long value) {}
    }

    private static boolean hasDiag(HostDiagRing ring, HostDiagRing.Severity sev, String code) {
        for (HostDiagRing.Entry e : ring.snapshot()) {
            if (e.severity() == sev && code.equals(e.code())) {
                return true;
            }
        }
        return false;
    }

    private static int countDiag(HostDiagRing ring, String code) {
        int count = 0;
        for (HostDiagRing.Entry e : ring.snapshot()) {
            if (code.equals(e.code())) {
                count++;
            }
        }
        return count;
    }

    private static void expectIllegalArg(Runnable r, String msg) {
        try {
            r.run();
        } catch (IllegalArgumentException expected) {
            passed++;
            return;
        }
        throw new AssertionError("FAIL: " + msg + " (expected IllegalArgumentException)");
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void checkEq(int expected, int actual, String msg) {
        if (expected != actual) throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        passed++;
    }

    private static void checkEq(float expected, float actual, String msg) {
        if (Float.compare(expected, actual) != 0) throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        passed++;
    }

    private static void checkEq(long expected, long actual, String msg) {
        if (expected != actual) throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        passed++;
    }

    private static void checkEq(String expected, String actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " expected='" + expected + "' actual='" + actual + "'");
        }
        passed++;
    }

    // -------------------------------------------------------------------------
    // 10. V13: VesselRuntime lifecycle, HOOK_WORLD_GBUFFER, font include, JEI & PacketArena
    // -------------------------------------------------------------------------

    private static int countHook(MockBackend b, long hookBit) {
        int n = 0;
        for (int i = 0; i < b.dispatchedHooks.size(); i++) {
            if (b.dispatchedHooks.get(i).longValue() == hookBit) {
                n++;
            }
        }
        return n;
    }

    private static byte[] buildJut1Packet(int op) {
        byte[] raw = new byte[VanillaJeiTransferBridge.UTILITY_PACKET_BYTES];
        Xxh64.putLe32(raw, 0, VanillaJeiTransferBridge.UTILITY_MAGIC);
        raw[4] = (byte) VanillaJeiTransferBridge.UTILITY_VERSION;
        raw[5] = 0;
        raw[6] = (byte) (op & 0xFF);
        raw[7] = 0;
        return raw;
    }

    private static byte[] buildJup1Packet(int seq, int op) {
        byte[] env = new byte[VanillaJeiTransferBridge.UTILITY_PKT_BYTES];
        Xxh64.putLe32(env, 0, VanillaJeiTransferBridge.UTILITY_PKT_MAGIC);
        env[4] = (byte) VanillaJeiTransferBridge.UTILITY_PKT_VERSION;
        env[5] = 0;
        Xxh64.putLe32(env, 8, seq);
        byte[] inner = buildJut1Packet(op);
        System.arraycopy(inner, 0, env, 12, inner.length);
        return env;
    }

    private static void testV13VesselRuntimeGbufferHookFontsAndPacketArena(Path tmp) throws Exception {
        VesselRuntime.reset();
        try {
            // 10a. The runtime drives the VesselRuntime lifecycle (reload, world unload, shutdown).
            java.lang.reflect.Field vertexPool = HostSuite.privateField(VesselRuntime.class, "VERTEX_INTERN_POOL");
            VesselRuntime.HotLoopGateAdapter gate = new VesselRuntime.HotLoopGateAdapter() {};

            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_WORLD_GBUFFER | HostAbi.HOOK_NET_S2C;
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v13-rt"), HostAbi.MC_1_21_1, true, false, false);
            rt.installIntoBridge();
            try {
                check(rt.init(0L), "v13 rt.init succeeded");
                check(VesselRuntime.hotLoopGate == null, "init installs no hot-loop gate");

                // Shutting down a runtime that never initialized must not drop live adapters.
                VesselRuntime.setHotLoopGateAdapter(gate);
                HostCoreRuntime uninit = new HostCoreRuntime(
                    new MockBackend(), tmp.resolve("v13-uninit"), HostAbi.MC_1_21_1, true, false, false);
                uninit.shutdown();
                check(VesselRuntime.hotLoopGate == gate, "uninitialized sibling shutdown preserves VesselRuntime adapters");

                rt.beginResourceReload();
                check(vertexPool.get(null) != null, "beginResourceReload opens the vertex intern pool");
                rt.onWorldUnload();
                check(vertexPool.get(null) == null, "onWorldUnload releases the vertex intern pool");
                check(VesselRuntime.isReloadActive(), "onWorldUnload keeps the reload window open");
                rt.endResourceReload();
                check(!VesselRuntime.hasRetainedPools(), "endResourceReload releases every reload pool");

                // 10b. HOOK_WORLD_GBUFFER dispatch gated on shaderGbufferBridge.isEnabled() and activeHooksMask.
                StubGl gl = new StubGl();
                rt.setGbufferGlCallbacksForTest(gl);
                b.dispatchedHooks.clear();
                rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
                MarrowBridge.onGbufferPhase(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, true);
                checkEq(0, countHook(b, HostAbi.HOOK_WORLD_GBUFFER), "disabled shaders never dispatch HOOK_WORLD_GBUFFER");

                int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 17;
                progs[ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES] = 18;
                rt.setGbufferShaderPrograms(true, progs, 10, 0, 1024, 0, 0, 0);
                rt.onShaderFrameBegin(rt.hostFrame().address());
                // Shadow stages must not trigger HOOK_WORLD_GBUFFER.
                rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_SHADOW_SOLID);
                checkEq(0, countHook(b, HostAbi.HOOK_WORLD_GBUFFER), "shadow stage does not dispatch HOOK_WORLD_GBUFFER");
                // First gbuffer geometry stage dispatches once; subsequent stages in same frame do not.
                MarrowBridge.onGbufferRenderType("OPAQUE", true);
                checkEq(1, countHook(b, HostAbi.HOOK_WORLD_GBUFFER), "first geometry stage dispatches HOOK_WORLD_GBUFFER");
                MarrowBridge.onGbufferRenderType("OPAQUE", false);
                MarrowBridge.onGbufferPhase(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, true);
                MarrowBridge.onGbufferPhase(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES, false);
                checkEq(1, countHook(b, HostAbi.HOOK_WORLD_GBUFFER), "HOOK_WORLD_GBUFFER fires at most once per frame");
                rt.onShaderFrameEnd();

                // Next frame dispatches once again.
                rt.onShaderFrameBegin(rt.hostFrame().address());
                MarrowBridge.onGbufferPhase(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, true);
                checkEq(2, countHook(b, HostAbi.HOOK_WORLD_GBUFFER), "next frame dispatches HOOK_WORLD_GBUFFER again");
                rt.onShaderFrameEnd();

                // Draw-scoped swap: HOOK_WORLD_GBUFFER must still fire on first non-shadow stage entry
                // strictly before beginStage (while hasRenderedGbufferThisFrame is false), never late on exit/worldPost.
                progs[ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC] = 19;
                rt.setGbufferShaderPrograms(true, progs, 10, 0, 1024, 0, 0, 0);
                rt.shaderGbufferBridge().setDrawScopedSwap(true);
                final int[] progDuringDispatch = new int[] { -1 };
                b.onDispatch = new Runnable() {
                    @Override public void run() {
                        Long last = b.dispatchedHooks.get(b.dispatchedHooks.size() - 1);
                        if (last.longValue() == HostAbi.HOOK_WORLD_GBUFFER) {
                            progDuringDispatch[0] = rt.shaderGbufferBridge().getActiveStageProgram();
                        }
                    }
                };
                try {
                    rt.onShaderFrameBegin(rt.hostFrame().address());
                    check(rt.shaderGbufferBridge().isDrawScopedSwap(), "draw-scoped swap enabled");
                    check(!rt.shaderGbufferBridge().hasRenderedGbufferThisFrame(), "no gbuffer draw yet before stage entry");
                    rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_SHADOW_SOLID);
                    checkEq(2, countHook(b, HostAbi.HOOK_WORLD_GBUFFER), "draw-scoped shadow stage skips HOOK_WORLD_GBUFFER");
                    rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC);
                    checkEq(3, countHook(b, HostAbi.HOOK_WORLD_GBUFFER),
                        "draw-scoped first non-shadow stage entry dispatches HOOK_WORLD_GBUFFER before any draw");
                    checkEq(0, progDuringDispatch[0],
                        "HOOK_WORLD_GBUFFER fired strictly before ShaderGbufferBridge.beginStage");
                    checkEq(19, rt.shaderGbufferBridge().getActiveStageProgram(),
                        "beginStage activated skybasic program after HOOK_WORLD_GBUFFER");
                    rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_NONE);
                    rt.onWorldPost();
                    checkEq(3, countHook(b, HostAbi.HOOK_WORLD_GBUFFER),
                        "stage exit and onWorldPost do not re-dispatch HOOK_WORLD_GBUFFER");
                    rt.onShaderFrameEnd();

                    // Frame with no geometry stage entry never fires a late HOOK_WORLD_GBUFFER on STAGE_NONE or onWorldPost.
                    rt.onShaderFrameBegin(rt.hostFrame().address());
                    rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_NONE);
                    rt.onWorldPost();
                    checkEq(3, countHook(b, HostAbi.HOOK_WORLD_GBUFFER),
                        "STAGE_NONE and onWorldPost never dispatch late HOOK_WORLD_GBUFFER");
                    rt.onShaderFrameEnd();
                } finally {
                    b.onDispatch = null;
                    rt.shaderGbufferBridge().clearDrawScopedSwapOverride();
                }

                // Disabled again -> 0 extra dispatches.
                rt.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
                MarrowBridge.onGbufferPhase(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, true);
                checkEq(3, countHook(b, HostAbi.HOOK_WORLD_GBUFFER), "disabling shaders stops HOOK_WORLD_GBUFFER");

                // 10c. HOOK_WORLD_GBUFFER skipped when bit is absent from activeHooksMask even if shaders enabled.
                MockBackend bNoHook = new MockBackend();
                bNoHook.hooksMask = 0L;
                HostCoreRuntime rtNoHook = new HostCoreRuntime(
                    bNoHook, tmp.resolve("v13-nohook"), HostAbi.MC_1_21_1, true, false, false);
                rtNoHook.setGbufferGlCallbacksForTest(new StubGl());
                rtNoHook.init(0L);
                rtNoHook.setGbufferShaderPrograms(true, progs, 10, 0, 1024, 0, 0, 0);
                rtNoHook.onShaderFrameBegin(rtNoHook.hostFrame().address());
                rtNoHook.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
                rtNoHook.onShaderFrameEnd();
                checkEq(0, countHook(bNoHook, HostAbi.HOOK_WORLD_GBUFFER), "inactive hook mask skips HOOK_WORLD_GBUFFER");
                rtNoHook.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
                rtNoHook.shutdown();
                check(VesselRuntime.hotLoopGate == null, "shutdown drops VesselRuntime adapters");

                // 10d. Lazy VanillaJeiTransferBridge.ReflectiveHandles cache + rebind on loadMappings.
                check(!rt.isJeiCheatEnabled(), "jei.cheat_mode defaults to false (fail-closed)");
                rt.setConfig(HostCoreRuntime.CFG_JEI_CHEAT_MODE, "true");
                check(rt.isJeiCheatEnabled(), "setConfig jei.cheat_mode=true enables cheat mode");
                rt.setConfig(HostCoreRuntime.CFG_JEI_CHEAT_MODE, "false");
                check(!rt.isJeiCheatEnabled(), "setConfig jei.cheat_mode=false disables cheat mode");
                ClassLoader tcl = HostCoreRuntimeTest.class.getClassLoader();
                VanillaJeiTransferBridge.ReflectiveHandles h1 = rt.jeiTransferHandles(tcl);
                VanillaJeiTransferBridge.ReflectiveHandles h2 = rt.jeiTransferHandles(tcl);
                check(h1 != null && h1 == h2, "jeiTransferHandles cached for same SymbolTable and ClassLoader");
                rt.loadMappings(buildMvmap(HostAbi.MC_1_21_1, new String[0][], new String[0][], new String[0][]));
                VanillaJeiTransferBridge.ReflectiveHandles h3 = rt.jeiTransferHandles(tcl);
                check(h3 != null && h3 != h1, "jeiTransferHandles rebinds after loadMappings");

                // 10e. PacketArena C2S/S2C routing + HOOK_NET_S2C notification + unrelated channel preserved.
                check(rt.packetArenaAddress() != 0L, "packetArena allocated on init");
                checkEq(rt.packetArenaAddress(), rt.hostFrame().getLong(HostAbi.HF_PACKET_ARENA_ADDR),
                    "HF_PACKET_ARENA_ADDR published");
                checkEq(rt.packetArenaAddress(), MarrowBridge.packetArenaAddr, "MarrowBridge.packetArenaAddr published");

                final AtomicReference<String> seenS2cChan = new AtomicReference<String>();
                final AtomicReference<byte[]> seenS2cBytes = new AtomicReference<byte[]>();
                rt.setNetS2cSender(new HostCoreRuntime.NetS2cSender() {
                    @Override
                    public boolean sendS2c(long playerEntityId, String channel, byte[] payload, int off, int len) {
                        seenS2cChan.set(channel);
                        seenS2cBytes.set(Arrays.copyOfRange(payload, off, off + len));
                        return true;
                    }
                });
                final List<String> seenC2s = new ArrayList<String>();
                rt.setJeiPayloadHandler(new HostCoreRuntime.JeiPayloadHandler() {
                    @Override
                    public boolean onJeiPayload(long senderPlayerId, String channel, byte[] payload, int off, int len) {
                        seenC2s.add(channel + ":" + senderPlayerId + ":" + len);
                        return true;
                    }
                });
                byte[] jut = buildJut1Packet(5); // HEAL
                check(rt.pushNetC2s(77L, VanillaJeiTransferBridge.UTILITY_CHANNEL, jut, 0, jut.length),
                    "pushNetC2s accepted JUT1");
                byte[] other = new byte[] { 1, 2, 3 };
                check(rt.pushNetC2s(77L, "marrow:other_mod", other, 0, other.length),
                    "pushNetC2s accepted unrelated channel");
                rt.onServerTick(null);
                checkEq(1, seenC2s.size(), "drainJeiC2sPackets drained only JEI channel");
                checkEq(VanillaJeiTransferBridge.UTILITY_CHANNEL + ":77:24", seenC2s.get(0),
                    "JEI payload handler saw expected channel/sender/len");
                checkEq(0, rt.drainJeiC2sPackets(), "unrelated head-of-line channel left untouched");

                byte[] s2cPayload = new byte[VanillaJeiTransferBridge.JEI_TRANSFER_RESULT_S2C_BYTES];
                s2cPayload[0] = (byte) VanillaJeiTransferBridge.PKT_JEI_TRANSFER_RESULT_S2C;
                b.dispatchedHooks.clear();
                check(rt.sendNetS2c(77L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, s2cPayload),
                    "sendNetS2c returned true");
                checkEq(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, seenS2cChan.get(), "NetS2cSender saw channel");
                checkEq(48, seenS2cBytes.get().length, "NetS2cSender saw 48 B payload");
                byte[] popped = rt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL);
                check(popped != null && popped.length == 48, "PacketArena S2C popped 48 B payload");
                checkEq(0, countHook(b, HostAbi.HOOK_NET_S2C), "HOOK_NET_S2C deferred until client tick");
                rt.onClientTick(null, HostAbi.MC_1_21_1);
                checkEq(1, countHook(b, HostAbi.HOOK_NET_S2C), "HOOK_NET_S2C dispatched on client tick");

                // 10f. Utility dispatch fail-closed 403 when cheatEnabled=false and 400 on bad length.
                VanillaJeiTransferBridge.UtilityResult badLen = rt.dispatchJeiUtility(
                    new byte[] { 1, 2 }, 0, 2, new Object(), null, null, tcl);
                checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_BAD_REQUEST, badLen.statusCode,
                    "bad utility length returns 400");
                VanillaJeiTransferBridge.UtilityResult deniedOff = rt.dispatchJeiUtility(
                    buildJup1Packet(1, 5), 0, VanillaJeiTransferBridge.UTILITY_PKT_BYTES, new Object(), null, null, tcl);
                checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN, deniedOff.statusCode,
                    "JUP1 returns 403 when jei.cheat_mode is false");
                byte[] jut2 = new VanillaJeiTransferBridge.CheatGiveRequest(
                    0, 0x12345678L, 7, 16, VanillaJeiTransferBridge.CheatGiveTarget.INVENTORY, 0).encode();
                VanillaJeiTransferBridge.UtilityResult jut2Off = rt.dispatchJeiUtility(
                    jut2, 0, jut2.length, new Object(), null, null, tcl);
                checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN, jut2Off.statusCode,
                    "JUT2 (32 B) returns 403 when jei.cheat_mode is false");
                check(jut2Off.action == VanillaJeiTransferBridge.UtilityAction.GIVE_ITEM,
                    "JUT2 decodes to UtilityAction.GIVE_ITEM");
                rt.setJeiCheatEnabled(true);
                VanillaJeiTransferBridge.UtilityResult deniedNoPerm = rt.dispatchJeiUtility(
                    jut, 0, jut.length, new Object(), null, null, tcl);
                checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN, deniedNoPerm.statusCode,
                    "JUT1 returns 403 when player lacks OP level 2 / unmapped permissions");
                // Valid JUT2 at non-zero offset with HOTBAR_SLOT decodes cleanly (503 on null player, 403 without OP).
                byte[] jut2Hotbar = new VanillaJeiTransferBridge.CheatGiveRequest(
                    0, 0x99887766L, 3, 2, VanillaJeiTransferBridge.CheatGiveTarget.HOTBAR_SLOT, 4).encode();
                byte[] paddedJut2 = new byte[jut2Hotbar.length + 5];
                System.arraycopy(jut2Hotbar, 0, paddedJut2, 3, jut2Hotbar.length);
                VanillaJeiTransferBridge.UtilityResult jut2NoPlayer = rt.dispatchJeiUtility(
                    paddedJut2, 3, VanillaJeiTransferBridge.UTILITY_GIVE_EX_BYTES, null, null, null, tcl);
                checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_UNAVAILABLE, jut2NoPlayer.statusCode,
                    "JUT2 (32 B, offset 3) decodes cleanly before null-player 503");
                check(jut2NoPlayer.action == VanillaJeiTransferBridge.UtilityAction.GIVE_ITEM,
                    "JUT2 HOTBAR_SLOT decodes to UtilityAction.GIVE_ITEM");
                VanillaJeiTransferBridge.UtilityResult jut2NoPerm = rt.dispatchJeiUtility(
                    paddedJut2, 3, VanillaJeiTransferBridge.UTILITY_GIVE_EX_BYTES, new Object(), null, null, tcl);
                checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_FORBIDDEN, jut2NoPerm.statusCode,
                    "JUT2 (32 B) returns 403 when player lacks OP level 2 / unmapped permissions");
                // Malformed 32-byte JUT2 (bad magic and reserved byte non-zero) returns 400.
                byte[] badJut2Magic = jut2.clone();
                badJut2Magic[0] ^= 0x01;
                checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_BAD_REQUEST,
                    rt.dispatchJeiUtility(badJut2Magic, 0, badJut2Magic.length, new Object(), null, null, tcl).statusCode,
                    "JUT2 bad magic returns 400");
                byte[] badJut2Res = jut2.clone();
                badJut2Res[9] = 1;
                checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_BAD_REQUEST,
                    rt.dispatchJeiUtility(badJut2Res, 0, badJut2Res.length, new Object(), null, null, tcl).statusCode,
                    "JUT2 non-zero reserved byte returns 400");
                byte[] badJut2Count = jut2.clone();
                Xxh64.putLe32(badJut2Count, 24, VanillaJeiTransferBridge.MAX_GIVE_COUNT + 1);
                Xxh64.putLe32(badJut2Count, 28, 0);
                checkEq(VanillaJeiTransferBridge.UTILITY_STATUS_BAD_REQUEST,
                    rt.dispatchJeiUtility(badJut2Count, 0, badJut2Count.length, new Object(), null, null, tcl).statusCode,
                    "JUT2 count above MAX_GIVE_COUNT returns 400");
            } finally {
                rt.shutdown();
            }
            checkEq(0L, MarrowBridge.packetArenaAddr, "MarrowBridge.packetArenaAddr cleared on shutdown");

            // 10g. streamMinecraftFonts streams include/default.json before default.json when referenced.
            String base = "com/marrow/hostcore/HostCoreRuntimeTest$";
            byte[] fontMvmap = buildMvmap(
                HostAbi.MC_26_1_2,
                new String[][] {
                    { "net/minecraft/resources/Identifier", base + "FakeFontId" },
                    { "net/minecraft/server/packs/resources/Resource", base + "FakeFontResource" },
                    { "net/minecraft/server/packs/resources/ResourceManager", base + "FakeFontResourceManager" }
                },
                new String[0][],
                new String[0][]
            );
            MockBackend bf = new MockBackend();
            HostCoreRuntime rtf = new HostCoreRuntime(bf, tmp.resolve("v13-font"), HostAbi.MC_26_1_2, true, false, false);
            try {
                rtf.loadMappings(fontMvmap);
                rtf.init(0L);
                FakeFontResourceManager rm = new FakeFontResourceManager();
                byte[] refDef = "{\"providers\":[{\"type\":\"reference\",\"id\":\"minecraft:include/default\"}]}"
                    .getBytes(StandardCharsets.UTF_8);
                byte[] incDef = "{\"providers\":[{\"type\":\"bitmap\",\"file\":\"minecraft:font/ascii.png\"}]}"
                    .getBytes(StandardCharsets.UTF_8);
                rm.entries.put("minecraft:font/default.json", refDef);
                rm.entries.put("minecraft:font/include/default.json", incDef);
                bf.configOrder.clear();
                rtf.setClientInstance(new FakeMcClient(rm));
                int idxInc = bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX);
                int idxDef = bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX);
                check(idxInc >= 0, "include/default.json streamed when referenced by default.json");
                check(idxDef > idxInc, "include/default.json streamed before default.json");
                // Deduplicated on repeat reload.
                int writes = bf.setConfigCalls.get();
                rtf.onResourceReloadComplete();
                checkEq(writes, bf.setConfigCalls.get(), "identical include/default.json deduplicated");
                // Cleared when default.json stops referencing include/default or include/space.
                rm.entries.put("minecraft:font/default.json", "{\"providers\":[]}".getBytes(StandardCharsets.UTF_8));
                rtf.onResourceReloadComplete();
                checkEq("", bf.configs.get(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX),
                    "include/default.json cleared when no longer referenced");
                // Also triggered by minecraft:include/space reference.
                rm.entries.put("minecraft:font/default.json",
                    "{\"providers\":[{\"type\":\"reference\",\"id\":\"minecraft:include/space\"}]}"
                        .getBytes(StandardCharsets.UTF_8));
                rtf.onResourceReloadComplete();
                check(!bf.configs.get(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX).isEmpty(),
                    "include/default.json streamed when default.json references minecraft:include/space");
                // Missing include/default.json stays additive (no extra MC_FONT_MISSING).
                rm.entries.remove("minecraft:font/include/default.json");
                rtf.onResourceReloadComplete();
                checkEq("", bf.configs.get(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX),
                    "include/default.json cleared when removed");
            } finally {
                rtf.shutdown();
            }
        } finally {
            VesselRuntime.reset();
        }
    }

    private static void testV13MidFrameShaderDisableAndPreBindRingMigration(Path tmp) throws Exception {
        // 11a. Finding #4: same-thread mid-frame shader disable calls endFrame() before setEnabled(false).
        MockBackend b1 = new MockBackend();
        HostCoreRuntime rt1 = new HostCoreRuntime(b1, tmp.resolve("v13-gb-same"), HostAbi.MC_1_21_1, true, false, false);
        try {
            StubGl gl = new StubGl();
            gl.drawFbo = 3;
            gl.readFbo = 14;
            gl.prog = 7;
            rt1.setGbufferGlCallbacksForTest(gl);
            rt1.init(0L);
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 42;
            rt1.setGbufferShaderPrograms(true, progs, 10, 0, 1024, 0, 0, 0);
            rt1.onShaderFrameBegin(rt1.hostFrame().address());
            rt1.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            check(rt1.gbufferBridge().isInFrame(), "entered frame before mid-frame disable");
            checkEq(10, gl.drawFbo, "draw FBO bound to gbuffer FBO 10");
            checkEq(42, gl.prog, "program bound to terrain shader 42");
            rt1.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
            check(!rt1.gbufferBridge().isEnabled(), "same-thread disable clears enabled");
            check(!rt1.gbufferBridge().isInFrame(), "same-thread disable ends active frame");
            checkEq(3, gl.drawFbo, "same-thread mid-frame disable restored draw FBO 3");
            checkEq(14, gl.readFbo, "same-thread mid-frame disable restored read FBO 14");
            checkEq(7, gl.prog, "same-thread mid-frame disable restored program 7");
        } finally {
            rt1.shutdown();
        }

        // 11b. Finding #4: off-thread mid-frame shader disable defers GL restore/disable to onShaderFrameEnd on render thread.
        MockBackend b2 = new MockBackend();
        final HostCoreRuntime rt2 = new HostCoreRuntime(b2, tmp.resolve("v13-gb-off"), HostAbi.MC_1_21_1, true, false, false);
        try {
            StubGl gl = new StubGl();
            gl.expectedGlThread = Thread.currentThread();
            gl.drawFbo = 5;
            gl.readFbo = 6;
            gl.prog = 9;
            rt2.setGbufferGlCallbacksForTest(gl);
            rt2.init(0L);
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 55;
            rt2.setGbufferShaderPrograms(true, progs, 12, 0, 1024, 0, 0, 0);
            rt2.onShaderFrameBegin(rt2.hostFrame().address());
            rt2.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);

            final CountDownLatch disabledDone = new CountDownLatch(1);
            Thread other = new Thread(new Runnable() {
                @Override
                public void run() {
                    rt2.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
                    disabledDone.countDown();
                }
            }, "v13-shader-disable-worker");
            other.start();
            check(disabledDone.await(5L, TimeUnit.SECONDS), "off-thread disable returned without blocking");
            check(gl.wrongThreadGlCaller == null, "off-thread disable made zero GL calls on worker thread");
            check(rt2.gbufferBridge().isInFrame(), "active frame stays open until render thread onShaderFrameEnd");

            rt2.onShaderFrameEnd();
            check(gl.wrongThreadGlCaller == null, "onShaderFrameEnd ran GL restore on render thread");
            check(!rt2.gbufferBridge().isEnabled(), "deferred disable finalized after onShaderFrameEnd");
            check(!rt2.gbufferBridge().isInFrame(), "frame exited on render thread");
            checkEq(5, gl.drawFbo, "deferred disable restored draw FBO 5 on render thread");
            checkEq(6, gl.readFbo, "deferred disable restored read FBO 6 on render thread");
            checkEq(9, gl.prog, "deferred disable restored program 9 on render thread");
        } finally {
            rt2.shutdown();
        }

        // 11c. Finding #5: pre-bind client events pushed when address==0 are migrated on ensureOffHeapAddressesBound().
        final boolean[] loaded = new boolean[] { false };
        final long[] next = new long[] { 0x50000000L };
        NativeBackend deferred = new NativeBackend() {
            @Override public String backendName() { return "mock-j21-mig"; }
            @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
            @Override public boolean bind(String absDllPath) { loaded[0] = true; return true; }
            @Override public boolean isBound() { return loaded[0]; }
            @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
                if (!loaded[0]) {
                    return new HeapRegion(0L, (int) bytes);
                }
                long rem = next[0] % align;
                if (rem != 0L) next[0] += (align - rem);
                long addr = next[0];
                next[0] += ((bytes + align - 1L) / align) * align;
                return new HeapRegion(addr, (int) bytes);
            }
            @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) { return frameAddr != 0L ? 0 : -1; }
            @Override public void shutdown() { loaded[0] = false; }
            @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) { return 0; }
            @Override public long query(long kind, long arg, long outAddr, long outCap) { return -1L; }
            @Override public int threadEnter() { return 0; }
            @Override public void threadLeave() {}
            @Override public int lastTrap() { return 0; }
            @Override public void releaseFence() {}
            @Override public void acquireFence() {}
            @Override public long loadLongAcquire(long addr) { return 0L; }
            @Override public void storeLongRelease(long addr, long value) {}
        };
        HostCoreRuntime rtMig = new HostCoreRuntime(deferred, tmp.resolve("v13-mig"), HostAbi.MC_1_21_1, true, false, false);
        try {
            DualSpscRing oldClientRing = rtMig.rings().clientEvent;
            checkEq(0L, oldClientRing.address(), "pre-bind clientEvent ring address is 0");
            check(rtMig.pushClientEvent(10, 1, 100, 200, 300), "pre-bind pushClientEvent #1");
            check(rtMig.pushClientEvent(20, 2, 400, 500, 600), "pre-bind pushClientEvent #2");
            byte[] rawRec = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
            HostCoreRuntime.encodeEventRecord(rawRec, 0, 30, 3, 700, 800, 900);
            check(rtMig.pushClientEventBytes(rawRec, 0, rawRec.length), "pre-bind pushClientEventBytes #3");

            check(deferred.bind("marrow.dll"), "bind deferred backend");
            rtMig.ensureOffHeapAddressesBound();

            DualSpscRing newClientRing = rtMig.rings().clientEvent;
            check(newClientRing != oldClientRing, "clientEvent ring replaced after bind");
            check(newClientRing.address() != 0L, "new clientEvent ring has non-zero address");
            checkEq(0L, oldClientRing.usedBytes(), "old clientEvent ring drained during migration");

            byte[] r1 = newClientRing.tryPop();
            byte[] r2 = newClientRing.tryPop();
            byte[] r3 = newClientRing.tryPop();
            check(r1 != null && r2 != null && r3 != null, "all 3 pre-bind events preserved in new ring");
            check(newClientRing.tryPop() == null, "no extra events created");
            checkEq(100, Xxh64.le32(r1, 4), "event #1 field a preserved in FIFO order");
            checkEq(400, Xxh64.le32(r2, 4), "event #2 field a preserved in FIFO order");
            checkEq(700, Xxh64.le32(r3, 4), "event #3 field a preserved in FIFO order");
        } finally {
            rtMig.shutdown();
        }
    }

    private static void testV15GbufferInterceptPropsAndPacketArena(Path tmp) throws Exception {
        MarrowBridge.GbufferListener prevGb = MarrowBridge.gbufferListener;
        boolean prevIntercept = MarrowBridge.gbufferInterceptActive;
        boolean prevClouds = MarrowBridge.suppressVanillaClouds;
        MarrowBridge.resetErrorsForTest();
        try {
            // Fast-path passthrough when disabled and with null listener even if flag forced true.
            MarrowBridge.setGbufferListener(null);
            check(!MarrowBridge.gbufferInterceptActive, "setGbufferListener(null) clears gbufferInterceptActive");
            checkEq(7, MarrowBridge.onGlUseProgram(7), "onGlUseProgram passthrough when inactive");
            checkEq(9, MarrowBridge.onGlBindFramebuffer(0x8D40, 9), "onGlBindFramebuffer passthrough when inactive");
            MarrowBridge.gbufferInterceptActive = true;
            checkEq(7, MarrowBridge.onGlUseProgram(7), "onGlUseProgram passthrough when listener is null");
            checkEq(9, MarrowBridge.onGlBindFramebuffer(0x8D40, 9), "onGlBindFramebuffer passthrough when listener is null");
            MarrowBridge.gbufferInterceptActive = false;

            // Listener exception reported without breaking passthrough; VirtualMachineError rethrown.
            MarrowBridge.setGbufferListener(new MarrowBridge.GbufferListener() {
                @Override public int onGlUseProgram(int program) { throw new IllegalStateException("boom-prog"); }
                @Override public int onGlBindFramebuffer(int target, int fbo) { throw new IllegalStateException("boom-fbo"); }
            });
            MarrowBridge.gbufferInterceptActive = true;
            checkEq(13, MarrowBridge.onGlUseProgram(13), "onGlUseProgram returns input on RuntimeException");
            checkEq(17, MarrowBridge.onGlBindFramebuffer(0x8D40, 17), "onGlBindFramebuffer returns input on RuntimeException");
            checkEq(2L, MarrowBridge.errorCount(), "GL interceptor RuntimeExceptions recorded");
            MarrowBridge.setGbufferListener(new MarrowBridge.GbufferListener() {
                @Override public int onGlUseProgram(int program) { throw new InternalError("fatal-gl"); }
            });
            MarrowBridge.gbufferInterceptActive = true;
            boolean vmThrown = false;
            try {
                MarrowBridge.onGlUseProgram(1);
            } catch (InternalError expected) {
                vmThrown = true;
            }
            check(vmThrown, "onGlUseProgram rethrows VirtualMachineError");
            MarrowBridge.setGbufferListener(null);
            check(!MarrowBridge.gbufferInterceptActive, "flag reset after setGbufferListener(null)");

            // Runtime-synced intercept lifecycle, composite-only mode, and shutdown/uninstall.
            MockBackend b = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v15-gbuf"), HostAbi.MC_1_21_1, true, false, false);
            StubGl gl = new StubGl();
            gl.drawFbo = 3;
            gl.readFbo = 3;
            try {
                rt.setGbufferGlCallbacksForTest(gl);
                rt.installIntoBridge();
                rt.init(0x1234L);
                long addr = rt.hostFrame().address();

                check(!rt.isShaderPackActive(), "isShaderPackActive false when Off");
                check(!MarrowBridge.gbufferInterceptActive, "gbufferInterceptActive false when Off");

                // 0-arg MarrowBridge.onModelReloadBegin() opens runtime reload window.
                check(!rt.isVesselReloadActive(), "vesselReloadActive starts false");
                MarrowBridge.onModelReloadBegin();
                check(rt.isVesselReloadActive(), "onModelReloadBegin() sets vesselReloadActive=true");
                rt.endResourceReload();
                check(!rt.isVesselReloadActive(), "endResourceReload() clears vesselReloadActive");

                // Composite-only mode (flags == SUPPRESS_CLOUDS): pack active, clouds skipped, intercept false.
                int[] emptyProgs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                byte[] compOnly = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
                NativeShaderBridge.ShaderState.encode(
                    true, HostAbi.SHADER_STATE_FLAG_SUPPRESS_CLOUDS, 1024, 0, 0, 0, emptyProgs, compOnly, 0);
                b.shaderStateResponse = compOnly;
                rt.onFrameBegin(null);
                rt.onShaderFrameBegin(addr);
                check(!rt.shaderGbufferBridge().isEnabled(), "comp_only keeps gbufferBridge disabled");
                check(rt.isShaderPackActive(), "comp_only reports isShaderPackActive=true");
                check(MarrowBridge.shouldSkipVanillaClouds(), "comp_only suppresses vanilla clouds");
                check(!MarrowBridge.gbufferInterceptActive, "comp_only keeps gbufferInterceptActive=false");
                checkEq(5, MarrowBridge.onGlUseProgram(5), "comp_only passes glUseProgram through");
                rt.onShaderFrameEnd();

                // Active G-buffer pack: true strictly while in-stage, false outside stage/frame.
                int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 42;
                byte[] gbufState = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
                NativeShaderBridge.ShaderState.encode(
                    true, HostAbi.SHADER_STATE_FLAG_GBUFFERS, 1024, 10, 0, 0, progs, gbufState, 0);
                b.shaderStateResponse = gbufState;
                rt.onFrameBegin(null);
                rt.onShaderFrameBegin(addr);
                check(rt.shaderGbufferBridge().isEnabled(), "gbuffers pack enables gbufferBridge");
                check(!MarrowBridge.gbufferInterceptActive, "gbufferInterceptActive false before stage entry");
                rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
                check(MarrowBridge.gbufferInterceptActive, "gbufferInterceptActive true inside terrain stage");
                checkEq(42, MarrowBridge.onGlUseProgram(7), "glUseProgram redirected to terrain program 42");
                checkEq(10, MarrowBridge.onGlBindFramebuffer(0x8D40, 3), "GL_FRAMEBUFFER main FBO redirected to 10");
                checkEq(99, MarrowBridge.onGlBindFramebuffer(0x8D40, 99), "unrelated scratch FBO passes through");
                checkEq(3, MarrowBridge.onGlBindFramebuffer(0x8CA8, 3), "GL_READ_FRAMEBUFFER passes through");
                rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_NONE);
                check(!MarrowBridge.gbufferInterceptActive, "gbufferInterceptActive false after STAGE_NONE");
                rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
                check(MarrowBridge.gbufferInterceptActive, "gbufferInterceptActive true before onShaderFrameEnd");
                rt.onShaderFrameEnd();
                check(!MarrowBridge.gbufferInterceptActive, "gbufferInterceptActive false after onShaderFrameEnd");

                // Active shadow pass via onShadowPass121 enables intercept inside hook and restores afterward.
                int[] shProgs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                shProgs[ShaderGbufferBridge.STAGE_SHADOW] = 77;
                shProgs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 42;
                byte[] shState = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
                NativeShaderBridge.ShaderState.encode(
                    true, HostAbi.SHADER_STATE_FLAG_SHADOW | HostAbi.SHADER_STATE_FLAG_GBUFFERS, 1024, 10, 20, 0, shProgs, shState, 0);
                b.shaderStateResponse = shState;
                final boolean[] sawFlagInShadow = new boolean[] { false };
                rt.setShadowPass121Hook(new HostCoreRuntime.ShadowPass121Hook() {
                    @Override public void onBeforeTerrainDraw(
                        Object lr, Object rtObj, double cx, double cy, double cz, Object mv, Object proj
                    ) {
                        sawFlagInShadow[0] = MarrowBridge.gbufferInterceptActive;
                    }
                });
                rt.onFrameBegin(null);
                rt.onShaderFrameBegin(addr);
                MarrowBridge.onTerrainDraw(null, null, 0.0, 0.0, 0.0, null, null, HostAbi.MC_1_21_1);
                check(sawFlagInShadow[0], "onShadowPass121 enables gbufferInterceptActive for shadow draw");
                check(!MarrowBridge.gbufferInterceptActive, "onShadowPass121 restores gbufferInterceptActive afterward");
                rt.onShaderFrameEnd();

                // Active pack index in hostFrame also marks isShaderPackActive when gbufferBridge is off.
                b.shaderStateResponse = null;
                rt.onFrameBegin(null);
                rt.onShaderFrameBegin(addr);
                check(!rt.isShaderPackActive(), "isShaderPackActive false after native disable");
                rt.hostFrame().putInt(HostAbi.HF_ACTIVE_PACK_IDX, 1000);
                check(rt.isShaderPackActive(), "isShaderPackActive true when HF_ACTIVE_PACK_IDX == 1000");
                rt.hostFrame().putInt(HostAbi.HF_ACTIVE_PACK_IDX, 0);
                rt.onShaderFrameEnd();

                // System property forwarding: allow mod namespaces, block host-only namespaces.
                java.util.Properties props = new java.util.Properties();
                props.setProperty("marrow.ember.slash_color", "ff5500");
                props.setProperty("marrow.jei.cheat_mode", "false");
                props.setProperty("marrow.rs.grid", "1");
                props.setProperty("marrow.enderio.conduit", "true");
                props.setProperty("marrow.laserio.rate", "8");
                props.setProperty("marrow.mekanism.tier", "basic");
                props.setProperty("marrow.vitals.hud", "1");
                props.setProperty("marrow.perf.fps", "60");
                props.setProperty("marrow.bloodstream.pack", "0");
                props.setProperty("marrow.vessel.profile", "off");
                props.setProperty("marrow.agent.token", "secret");
                props.setProperty("marrow.clot", "a.clot");
                props.setProperty("marrow.clot.extra", "b.clot");
                props.setProperty("marrow.dll", "marrow.dll");
                props.setProperty("marrow.mvmap", "a.mvmap");
                props.setProperty("marrow.headless.foo", "bar");
                props.setProperty("marrow.token", "secret2");
                props.setProperty("marrow.token.x", "secret3");
                props.setProperty("marrow.mc", "1.21.1");
                props.setProperty("marrow.backend", "jni");
                props.setProperty("marrow.abi.strict", "1");
                props.setProperty("marrow.untracked", "skip");
                props.setProperty("marrow.bad.", "skip");
                props.setProperty("marrow..bad", "skip");
                b.configs.clear();
                rt.forwardSystemProperties(props);
                checkEq("ff5500", b.configs.get("ember.slash_color"), "forwards marrow.ember.*");
                checkEq("false", b.configs.get("jei.cheat_mode"), "forwards marrow.jei.*");
                checkEq("1", b.configs.get("rs.grid"), "forwards marrow.rs.*");
                checkEq("true", b.configs.get("enderio.conduit"), "forwards marrow.enderio.*");
                checkEq("8", b.configs.get("laserio.rate"), "forwards marrow.laserio.*");
                checkEq("basic", b.configs.get("mekanism.tier"), "forwards marrow.mekanism.*");
                checkEq("1", b.configs.get("vitals.hud"), "forwards marrow.vitals.*");
                check(!b.configs.containsKey("agent.token"), "blocks marrow.agent.*");
                check(!b.configs.containsKey("clot"), "blocks marrow.clot");
                check(!b.configs.containsKey("clot.extra"), "blocks marrow.clot.*");
                check(!b.configs.containsKey("dll"), "blocks marrow.dll");
                check(!b.configs.containsKey("mvmap"), "blocks marrow.mvmap");
                check(!b.configs.containsKey("headless.foo"), "blocks marrow.headless.*");
                check(!b.configs.containsKey("token"), "blocks marrow.token");
                check(!b.configs.containsKey("token.x"), "blocks marrow.token.*");
                check(!b.configs.containsKey("mc"), "blocks marrow.mc");
                check(!b.configs.containsKey("backend"), "blocks marrow.backend");
                check(!b.configs.containsKey("abi.strict"), "blocks marrow.abi.*");
                check(!b.configs.containsKey("untracked"), "blocks marrow.untracked");
                check(!b.configs.containsKey("bad."), "blocks trailing dot");
                check(!b.configs.containsKey(".bad"), "blocks empty namespace");

                // PacketArena 8-byte implicit tail wrap (130808 of 130816) without sentinel.
                OffHeapRegion arena = rt.packetArena();
                long tail = HostAbi.PACKET_RING_DATA_BYTES - 8L;
                arena.storeLongRelease(HostAbi.PACKET_C2S_OFF + HostAbi.RING_WRITE_OFF, tail);
                arena.storeLongRelease(HostAbi.PACKET_C2S_OFF + HostAbi.RING_READ_OFF, tail);
                final List<Integer> wrappedLens = new ArrayList<Integer>();
                rt.setJeiPayloadHandler(new HostCoreRuntime.JeiPayloadHandler() {
                    @Override public boolean onJeiPayload(long senderId, String channel, byte[] payload, int off, int len) {
                        wrappedLens.add(Integer.valueOf(len));
                        return true;
                    }
                });
                byte[] pkt = new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 };
                check(rt.pushNetC2s(9L, VanillaJeiTransferBridge.UTILITY_CHANNEL, pkt, 0, pkt.length),
                    "PacketArena C2S push succeeded at 8-byte tail");
                checkEq(1, rt.drainJeiC2sPackets(), "PacketArena C2S drain skipped 8-byte implicit tail");
                checkEq(1, wrappedLens.size(), "JEI handler saw wrapped packet");
                checkEq(8, wrappedLens.get(0).intValue(), "wrapped packet len preserved");

                // Same 8-byte implicit tail wrap on S2C peek/pop.
                arena.storeLongRelease(HostAbi.PACKET_S2C_OFF + HostAbi.RING_WRITE_OFF, tail);
                arena.storeLongRelease(HostAbi.PACKET_S2C_OFF + HostAbi.RING_READ_OFF, tail);
                check(rt.sendNetS2c(9L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, pkt),
                    "PacketArena S2C push succeeded at 8-byte tail");
                byte[] s2cOut = rt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL);
                check(s2cOut != null && s2cOut.length == 8 && s2cOut[7] == 8,
                    "PacketArena S2C pop skipped 8-byte implicit tail");

                // Shutdown clears gbufferInterceptActive even if called mid-stage.
                rt.setGbufferShaderPrograms(true, progs, 10, 0, 1024, 0, 0, 0);
                rt.onShaderFrameBegin(addr);
                rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
                check(MarrowBridge.gbufferInterceptActive, "flag true before shutdown");
                rt.shutdown();
                check(!MarrowBridge.gbufferInterceptActive, "flag cleared on shutdown");
                check(!rt.isShaderPackActive(), "isShaderPackActive false after shutdown");
            } finally {
                rt.shutdown();
            }
        } finally {
            MarrowBridge.setGbufferListener(prevGb);
            MarrowBridge.gbufferInterceptActive = prevIntercept;
            MarrowBridge.suppressVanillaClouds = prevClouds;
            MarrowBridge.resetErrorsForTest();
        }
    }

    private static byte[] buildSignedMrcpSingleShaped(int recipeId, long plankHash, long stickHash) {
        int recOff = 128;
        int outOff = 192;
        int patOff = 256;
        int total = 384;
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x3243524D);
        bb.putInt(4, 2);
        bb.putInt(8, 1);
        bb.putInt(12, 1);
        bb.putLong(16, total);
        bb.putInt(24, 0);
        bb.putInt(28, 1);
        bb.putInt(32, recOff);
        bb.putInt(36, 0);
        bb.putInt(40, outOff);
        bb.putInt(44, patOff);
        bb.putInt(48, 1);
        bb.putInt(recOff, recipeId);
        buf[recOff + 14] = 0; // shaped
        bb.putShort(recOff + 38, (short) 1);
        bb.putInt(recOff + 40, 0);
        bb.putInt(recOff + 44, 0);
        bb.putLong(outOff, stickHash);
        bb.putLong(outOff + 8, 4L);
        buf[patOff] = 1;
        buf[patOff + 1] = 2;
        bb.putLong(patOff + 8, plankHash);
        bb.putLong(patOff + 16, plankHash);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(buf, 0, 96);
        h.update(buf, 128, total - 128);
        System.arraycopy(h.digest(), 0, buf, 96, Blake3.DIGEST_LEN);
        return buf;
    }

    private static byte[] buildCompactMrcpSingleShapeless(long idHash, long itemHash) {
        // 64 hdr + 56 rec + 8 slot + 16 atom + 16 out + 0 shaped + 4 okOff + 4 ikOff = 168 bytes
        int total = 168;
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x3243524D);
        bb.putInt(4, 2);
        bb.putInt(8, 1); // rn
        bb.putInt(12, 1); // sln
        bb.putInt(16, 1); // an
        bb.putInt(20, 1); // on
        bb.putInt(24, 0); // shn
        bb.putInt(56, 64); // recipesOff
        bb.putInt(60, total); // payloadOff
        int ro = 64;
        bb.putLong(ro, idHash);
        bb.putLong(ro + 8, Xxh64.hash("minecraft:crafting_shapeless"));
        bb.putInt(ro + 16, 0); // inOff
        bb.putInt(ro + 20, 0); // outOff
        bb.putInt(ro + 24, 0xFFFFFFFF); // shapedIdx
        buf[ro + 48] = 1; // shapeless
        buf[ro + 49] = 1; // inLen
        buf[ro + 50] = 1; // outLen
        int so = ro + 56;
        bb.putInt(so, 0); // atomOff
        bb.putShort(so + 4, (short) 1); // atomLen
        buf[so + 6] = 0; // slotIdx
        int ao = so + 8;
        bb.putLong(ao, itemHash);
        buf[ao + 8] = 0; // item atom
        bb.putInt(ao + 12, 2); // count
        int oo = ao + 16;
        bb.putLong(oo, itemHash);
        bb.putInt(oo + 8, 1);
        buf[oo + 14] = 0;
        return buf;
    }

    private static void testV20ProductionFixes(Path tmp) throws Exception {
        try {
            // 12a. Font include/default.json reload re-resolve & hash update only after rc == 0.
            String base = "com/marrow/hostcore/HostCoreRuntimeTest$";
            byte[] fontMv = buildMvmap(
                HostAbi.MC_26_1_2,
                new String[][] {
                    { "net/minecraft/resources/Identifier", base + "FakeFontId" },
                    { "net/minecraft/server/packs/resources/Resource", base + "FakeFontResource" },
                    { "net/minecraft/server/packs/resources/ResourceManager", base + "FakeFontResourceManager" }
                },
                new String[0][],
                new String[0][]
            );
            MockBackend bf = new MockBackend();
            HostCoreRuntime rtf = new HostCoreRuntime(bf, tmp.resolve("v20-font"), HostAbi.MC_26_1_2, true, false, false);
            try {
                rtf.loadMappings(fontMv);
                rtf.init(0L);
                FakeFontResourceManager rm = new FakeFontResourceManager();
                byte[] refDef = "{\"providers\":[{\"type\":\"reference\",\"id\":\"minecraft:include/default\"}]}"
                    .getBytes(StandardCharsets.UTF_8);
                rm.entries.put("minecraft:font/default.json", refDef);
                rm.entries.put("minecraft:font/include/default.json",
                    "{\"providers\":[{\"type\":\"space\",\"advances\":{\" \":4}}]}".getBytes(StandardCharsets.UTF_8));
                rtf.setClientInstance(new FakeMcClient(rm));

                // Change include/default.json while default.json is unchanged -> re-sends BOTH (include then default).
                bf.configOrder.clear();
                rm.entries.put("minecraft:font/include/default.json",
                    "{\"providers\":[{\"type\":\"space\",\"advances\":{\" \":5}}]}".getBytes(StandardCharsets.UTF_8));
                rtf.onResourceReloadComplete();
                int idxInc = bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX);
                int idxDef = bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX);
                check(idxInc >= 0 && idxDef > idxInc,
                    "include/default.json change re-sends unchanged default.json after include");

                // Failed include write (rc=-2) does not advance hash and does not re-send default.json; retries next reload.
                bf.configOrder.clear();
                bf.rejectConfigKey = HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX;
                byte[] incV3 = "{\"providers\":[{\"type\":\"space\",\"advances\":{\" \":6}}]}".getBytes(StandardCharsets.UTF_8);
                rm.entries.put("minecraft:font/include/default.json", incV3);
                rtf.onResourceReloadComplete();
                check(bf.configOrder.contains(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX),
                    "attempted include v3 write");
                check(!bf.configOrder.contains(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX),
                    "skipped default.json re-send when include write failed");
                bf.rejectConfigKey = null;
                bf.configOrder.clear();
                rtf.onResourceReloadComplete();
                check(bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX) >= 0,
                    "failed include v3 retried on next reload");
                check(bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX)
                    > bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX),
                    "default.json re-sent after retried include succeeded");

                // Failed default.json re-send after include v4 forces retry on next reload even when bytes are unchanged.
                bf.configOrder.clear();
                bf.rejectConfigKey = HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX;
                rm.entries.put("minecraft:font/include/default.json",
                    "{\"providers\":[{\"type\":\"space\",\"advances\":{\" \":7}}]}".getBytes(StandardCharsets.UTF_8));
                rtf.onResourceReloadComplete();
                bf.rejectConfigKey = null;
                bf.configOrder.clear();
                rtf.onResourceReloadComplete();
                check(!bf.configOrder.contains(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX),
                    "already-stored include v4 not re-sent");
                check(bf.configOrder.contains(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX),
                    "failed default.json re-resolve retried on next reload");

                // Failed clear of removed include/default.json does not forget hash; retries on next reload.
                bf.rejectConfigKey = HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX;
                rm.entries.remove("minecraft:font/include/default.json");
                bf.configOrder.clear();
                rtf.onResourceReloadComplete();
                check(!bf.configs.get(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX).isEmpty(),
                    "failed include clear kept prior stored value");
                bf.rejectConfigKey = null;
                bf.configOrder.clear();
                rtf.onResourceReloadComplete();
                checkEq("", bf.configs.get(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX),
                    "removed include clear retried and succeeded");
                check(bf.configOrder.contains(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX),
                    "default.json re-sent after include removal succeeded");

                // Restoring the exact same include/default.json bytes after clear re-sends include then unchanged default.json.
                bf.configOrder.clear();
                rm.entries.put("minecraft:font/include/default.json", incV3);
                rtf.onResourceReloadComplete();
                int idxRestInc = bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX);
                int idxRestDef = bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX);
                check(idxRestInc >= 0 && idxRestDef > idxRestInc,
                    "restoring cleared include/default.json re-sends unchanged default.json after include");

                // Positive non-zero rc also does not cache include hash and retries on next reload.
                bf.configOrder.clear();
                bf.rejectConfigKey = HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX;
                bf.rejectConfigRc = 1;
                rm.entries.put("minecraft:font/include/default.json",
                    "{\"providers\":[{\"type\":\"space\",\"advances\":{\" \":8}}]}".getBytes(StandardCharsets.UTF_8));
                rtf.onResourceReloadComplete();
                check(!bf.configOrder.contains(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX),
                    "skipped default.json re-send when include write returned positive non-zero rc");
                bf.rejectConfigKey = null;
                bf.rejectConfigRc = -2;
                bf.configOrder.clear();
                rtf.onResourceReloadComplete();
                check(bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX) >= 0
                    && bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX)
                        > bf.configOrder.indexOf(HostCoreRuntime.CFG_MC_FONT_INCLUDE_DEFAULT_JSON_HEX),
                    "positive non-zero rc did not cache include hash; retried include then default.json");
            } finally {
                rtf.shutdown();
            }

            // 12c. Pre-bind tryPushServerEvent + PacketArena migration + no double-counted drops in migrateRingRecords.
            final boolean[] bound = { false };
            final long[] next = { 0x60000000L };
            NativeBackend deferred = new NativeBackend() {
                @Override public String backendName() { return "deferred-v20"; }
                @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
                @Override public boolean bind(String absDllPath) { bound[0] = true; return true; }
                @Override public boolean isBound() { return bound[0]; }
                @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
                    if (!bound[0]) {
                        return new HeapRegion(0L, (int) bytes);
                    }
                    long rem = next[0] % align;
                    if (rem != 0L) next[0] += (align - rem);
                    long addr = next[0];
                    next[0] += ((bytes + align - 1L) / align) * align;
                    return new HeapRegion(addr, (int) bytes);
                }
                @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
                @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
                @Override public void shutdown() {}
                @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
                @Override public int pollControl(long frameAddr) { return 0; }
                @Override public void onResize(long frameAddr, int width, int height) {}
                @Override public long mmapClot(long slot, String clotPath) { return 0L; }
                @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
                @Override public int setConfig(long flags, String key, String val) { return 0; }
                @Override public long query(long kind, long arg, long outAddr, long outCap) { return -1L; }
                @Override public int threadEnter() { return 0; }
                @Override public void threadLeave() {}
                @Override public int lastTrap() { return 0; }
                @Override public void releaseFence() {}
                @Override public void acquireFence() {}
                @Override public long loadLongAcquire(long addr) { return 0L; }
                @Override public void storeLongRelease(long addr, long value) {}
            };
            HostCoreRuntime rtMig = new HostCoreRuntime(deferred, tmp.resolve("v20-mig"), HostAbi.MC_1_21_1, true, false, false);
            try {
                byte[] ev = new byte[(int) HostAbi.EVENT_RECORD_BYTES];
                HostCoreRuntime.encodeEventRecord(ev, 0, HostAbi.EV_PLAYER_JOIN, 0, 555, 0, 0);
                check(rtMig.tryPushServerEvent(ev, 0, ev.length), "pre-bind tryPushServerEvent accepted");
                byte[] s2cPre = new byte[] { 7, 8, 9, 10 };
                check(rtMig.sendNetS2c(5L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, s2cPre),
                    "pre-bind sendNetS2c accepted");
                OffHeapRegion oldArena = rtMig.packetArena();
                check(deferred.bind("marrow.dll"), "bind deferred backend");
                rtMig.ensureOffHeapAddressesBound();
                check(rtMig.packetArena() != oldArena, "PacketArena replaced after rebind");
                byte[] poppedEv = rtMig.rings().serverEvent.tryPop();
                check(poppedEv != null && Xxh64.le32(poppedEv, 4) == 555,
                    "pre-bind serverEvent migrated into rebound ring");
                byte[] poppedS2c = rtMig.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL);
                check(poppedS2c != null && poppedS2c.length == 4 && poppedS2c[3] == 10,
                    "pre-bind S2C packet migrated into rebound PacketArena");

                // Verify migrateRingRecords does not double-count failed dst.tryPush calls.
                DualSpscRing src = DualSpscRing.allocate(deferred, 256L);
                DualSpscRing dst = DualSpscRing.allocate(deferred, 64L);
                src.region().storeLongRelease(DualSpscRing.RING_OFF_DROPPED, 3L);
                byte[] rec20 = new byte[20];
                for (int i = 0; i < 4; i++) {
                    check(src.tryPush(rec20), "push rec " + i + " to src");
                }
                Method migM = HostCoreRuntime.class.getDeclaredMethod("migrateRingRecords", DualSpscRing.class, DualSpscRing.class);
                migM.setAccessible(true);
                migM.invoke(rtMig, src, dst);
                // 64-byte dst fits 2 records of (4 + 20) = 48 B; 2 fail. 3 pre-dropped + 2 failed == 5 (not 7).
                checkEq(5L, dst.dropped(), "migrateRingRecords does not double-count failed pushes");
            } finally {
                rtMig.shutdown();
            }

            // 12d. EV_NEIGHBOR_CHANGED uses packNeighborPayload (redstone:4 | face:4 | defId:24).
            MockBackend bNb = new MockBackend();
            HostCoreRuntime rtNb = new HostCoreRuntime(bNb, tmp.resolve("v20-nb"), HostAbi.MC_26_1_2, true, false, false);
            try {
                rtNb.init(0L);
                rtNb.setBlockDefIdResolver(new WorldEventGate.DefIdResolver() {
                    @Override public int resolveDefId(Object b) { return b instanceof Integer ? ((Integer) b).intValue() : 0; }
                    @Override public int resolveStateMeta(Object b) { return 9; }
                });
                rtNb.onBlockEvent(false, true, HostAbi.EV_NEIGHBOR_CHANGED, 0L, 0, 10, 20, 30, 3, Integer.valueOf(42), 0, false, null);
                byte[] nbRec = rtNb.rings().serverEvent.tryPop();
                check(nbRec != null, "EV_NEIGHBOR_CHANGED emitted");
                checkEq(WorldEventGate.packNeighborPayload(9, 3, 42), Xxh64.le32(nbRec, 12),
                    "EV_NEIGHBOR_CHANGED packs redstone:4|face:4|defId:24");
                rtNb.onBlockEvent(false, true, HostAbi.EV_NEIGHBOR_CHANGED, 0L, 0, 11, 20, 30, 2, Integer.valueOf(0), 0, false, null);
                byte[] nbVan = rtNb.rings().serverEvent.tryPop();
                check(nbVan != null, "vanilla EV_NEIGHBOR_CHANGED emitted");
                checkEq(WorldEventGate.packNeighborPayload(9, 2, 0), Xxh64.le32(nbVan, 12),
                    "vanilla EV_NEIGHBOR_CHANGED preserves redstone nibble");
            } finally {
                rtNb.shutdown();
            }

            // 12e. Dedicated server sendNetS2c without sender logs NET_S2C_NO_SENDER; MRCP2 signed + compact resolve.
            MockBackend bDed = new MockBackend();
            long plank = Xxh64.hash("minecraft:oak_planks");
            long stick = Xxh64.hash("minecraft:stick");
            bDed.clotSectionResponse = buildSignedMrcpSingleShaped(77, plank, stick);
            HostCoreRuntime rtDed = new HostCoreRuntime(bDed, tmp.resolve("v20-ded"), HostAbi.MC_1_21_1, true, false, true);
            try {
                rtDed.init(0L);
                check(!rtDed.sendNetS2c(1L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, new byte[] { 1 }),
                    "dedicated server sendNetS2c returns false without sender");
                check(countDiag(rtDed.diagnostics(), "NET_S2C_NO_SENDER") >= 1,
                    "dedicated server logs NET_S2C_NO_SENDER instead of silently dropping");
                HostCoreRuntime.ResolvedJeiRecipe signed = rtDed.resolveMrcpJeiRecipe(
                    77, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING);
                check(signed != null && signed.width == 1 && signed.height == 2 && signed.slots.length == 2,
                    "resolved signed 128 B MRCP2 shaped recipe");
                check(rtDed.resolveMrcpJeiRecipe(77, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.FURNACE) == null,
                    "MRCP2 rejects mismatched menu layout");
                check(rtDed.resolveMrcpJeiRecipe(999, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING) == null,
                    "MRCP2 returns null for absent recipe");

                long compactHash = Xxh64.hash("minecraft:torch");
                bDed.clotSectionResponse = buildCompactMrcpSingleShapeless(compactHash, plank);
                rtDed.invalidateJeiRecipeCache();
                HostCoreRuntime.ResolvedJeiRecipe compact = rtDed.resolveMrcpJeiRecipe(
                    (int) compactHash, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING);
                check(compact != null && compact.slots.length == 1 && compact.slots[0].countPerCraft == 2,
                    "resolved compact 64 B MRCP2 shapeless recipe by hash");
                HostCoreRuntime.ResolvedJeiRecipe compactByIdx = rtDed.resolveMrcpJeiRecipe(
                    0, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING);
                check(compactByIdx != null && compactByIdx.slots[0].itemHash == plank,
                    "resolved compact 64 B MRCP2 shapeless recipe by index");
            } finally {
                rtDed.shutdown();
            }
        } finally {
            VesselRuntime.reset();
        }
    }

    private static byte[] buildClotWithSection(int sectionId, byte[] payload) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES]);
        pad64(out);
        int offGran = out.size() >>> 6;
        out.write(payload);
        pad64(out);
        byte[] img = out.toByteArray();
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        Xxh64.putLe32(img, 28, sectionId + 1);
        int base = HostCoreRuntime.CLOT_HEADER_BYTES + sectionId * 16;
        Xxh64.putLe32(img, base, offGran);
        Xxh64.putLe32(img, base + 4, 1);
        HostCoreRuntime.putLe64(img, base + 8, payload.length);
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, img, 32, 32);
        return img;
    }

    private static byte[] buildCompactMrcpInvalidSecondRecipe(long firstIdHash, long itemHash) {
        // 64 hdr + 2*56 rec + 8 slot + 16 atom + 16 out + 0 shaped + 4 okOff + 4 ikOff = 224 bytes
        int total = 224;
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, 0x3243524D);
        bb.putInt(4, 2);
        bb.putInt(8, 2); // rn = 2
        bb.putInt(12, 1); // sln = 1
        bb.putInt(16, 1); // an = 1
        bb.putInt(20, 1); // on = 1
        bb.putInt(24, 0); // shn = 0
        bb.putInt(56, 64); // recipesOff
        bb.putInt(60, total); // payloadOff
        int r0 = 64;
        bb.putLong(r0, firstIdHash);
        bb.putLong(r0 + 8, Xxh64.hash("minecraft:crafting_shapeless"));
        bb.putInt(r0 + 16, 0);
        bb.putInt(r0 + 20, 0);
        bb.putInt(r0 + 24, 0xFFFFFFFF);
        buf[r0 + 48] = 1;
        buf[r0 + 49] = 1;
        buf[r0 + 50] = 1;
        int r1 = 64 + 56;
        bb.putLong(r1, Xxh64.hash("bad:second"));
        bb.putLong(r1 + 8, Xxh64.hash("minecraft:crafting_shapeless"));
        bb.putInt(r1 + 16, 99); // OOB inOff triggers IllegalArgumentException on 2nd recipe
        bb.putInt(r1 + 20, 0);
        bb.putInt(r1 + 24, 0xFFFFFFFF);
        buf[r1 + 48] = 1;
        buf[r1 + 49] = 1;
        buf[r1 + 50] = 1;
        int so = 64 + 112;
        bb.putInt(so, 0);
        bb.putShort(so + 4, (short) 1);
        buf[so + 6] = 0;
        int ao = so + 8;
        bb.putLong(ao, itemHash);
        buf[ao + 8] = 0;
        bb.putInt(ao + 12, 3);
        int oo = ao + 16;
        bb.putLong(oo, itemHash);
        bb.putInt(oo + 8, 1);
        return buf;
    }

    private static void testV29ShaderUniformsRenderDistAndMrcpAtomic(Path tmp) throws Exception {
        try {
            // RenderFrameSync.HF_RENDER_DISTANCE flushed to hostFrame (valid + reset to 0).
            MockBackend b = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v29-rd"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rt.init(0x1234L);
                rt.renderFrameSync().setRenderDistanceBlocks(192.0f);
                rt.flushRenderToHostFrame();
                check(Math.abs(rt.hostFrame().getFloat(HostAbi.HF_RENDER_DISTANCE) - 192.0f) < 1.0e-5f,
                    "flushRenderToHostFrame writes HF_RENDER_DISTANCE=192");
                check(Math.abs(rt.renderFrameSync().toImmutableSnapshot().renderDistanceBlocks - 192.0f) < 1.0e-5f,
                    "RenderFrameSync snapshot matches 192");
                rt.renderFrameSync().reset();
                rt.flushRenderToHostFrame();
                checkEq(0, Float.floatToRawIntBits(rt.hostFrame().getFloat(HostAbi.HF_RENDER_DISTANCE)),
                    "flushRenderToHostFrame resets HF_RENDER_DISTANCE to +0.0f");

                // rightExclusionX syncs from HF_OUT_RIGHT_EXCL_X (clamped >= 0) only while mcScreenOpen or drawerOpen,
                // resets to 0 when both are closed, and resets to 0 on uninstallFromBridge.
                rt.installIntoBridge();
                rt.hostFrame().putInt(HostAbi.HF_MC_SCREEN_OPEN, 0);
                rt.hostFrame().putInt(HostAbi.HF_DRAWER_OPEN, 0);
                rt.hostFrame().putInt(HostAbi.HF_OUT_RIGHT_EXCL_X, 940);
                rt.syncClientOutputs(0);
                checkEq(0, MarrowBridge.rightExclusionX,
                    "syncClientOutputs forces rightExclusionX to 0 when !mcScreenOpen && !drawerOpen");
                rt.hostFrame().putInt(HostAbi.HF_MC_SCREEN_OPEN, 1);
                rt.syncClientOutputs(0);
                checkEq(940, MarrowBridge.rightExclusionX,
                    "syncClientOutputs forwards HF_OUT_RIGHT_EXCL_X when mcScreenOpen");
                rt.hostFrame().putInt(HostAbi.HF_MC_SCREEN_OPEN, 0);
                rt.syncClientOutputs(0);
                checkEq(0, MarrowBridge.rightExclusionX,
                    "syncClientOutputs resets stale rightExclusionX to 0 when screen closes");
                rt.hostFrame().putInt(HostAbi.HF_DRAWER_OPEN, 1);
                rt.syncClientOutputs(0);
                checkEq(940, MarrowBridge.rightExclusionX,
                    "syncClientOutputs forwards HF_OUT_RIGHT_EXCL_X when drawerOpen");
                rt.hostFrame().putInt(HostAbi.HF_OUT_RIGHT_EXCL_X, -25);
                rt.syncClientOutputs(0);
                checkEq(0, MarrowBridge.rightExclusionX, "syncClientOutputs clamps negative HF_OUT_RIGHT_EXCL_X to 0");
                rt.hostFrame().putInt(HostAbi.HF_OUT_RIGHT_EXCL_X, 800);
                rt.syncClientOutputs(0);
                rt.uninstallFromBridge();
                checkEq(0, MarrowBridge.rightExclusionX, "uninstallFromBridge resets rightExclusionX to 0");

                // LazyGbufferGlCallbacks forwards extended GL ops and uniformMatrix3fv.
                final boolean[] extHit = new boolean[4];
                rt.setGbufferGlCallbacksForTest(new StubGl() {
                    @Override public boolean hasExtendedGlOps() { extHit[0] = true; return true; }
                    @Override public void uniformMatrix3fv(int loc, boolean t, float[] m) { extHit[1] = true; }
                    @Override public void clear(int mask) { extHit[2] = true; }
                    @Override public int getFramebufferAttachmentObjectType(int target, int att) { extHit[3] = true; return 0x1702; }
                });
                java.lang.reflect.Field fGl = HostCoreRuntime.class.getDeclaredField("gbufferGl");
                fGl.setAccessible(true);
                ShaderGbufferBridge.GlCallbacks lazy = (ShaderGbufferBridge.GlCallbacks) fGl.get(rt);
                check(lazy.hasExtendedGlOps(), "LazyGbufferGlCallbacks forwards hasExtendedGlOps");
                lazy.uniformMatrix3fv(1, false, new float[9]);
                lazy.clear(0x4000);
                checkEq(0x1702, lazy.getFramebufferAttachmentObjectType(0x8D40, 0x8CE0),
                    "LazyGbufferGlCallbacks forwards getFramebufferAttachmentObjectType");
                check(extHit[0] && extHit[1] && extHit[2] && extHit[3],
                    "all extended LazyGbufferGlCallbacks methods reached delegate");
            } finally {
                rt.uninstallFromBridge();
                rt.shutdown();
            }

            // isPopulatedProjectionMatrix rejects null, zero, identity, NaN; accepts perspective.
            check(!HostCoreRuntime.isPopulatedProjectionMatrix(null), "null proj rejected");
            check(!HostCoreRuntime.isPopulatedProjectionMatrix(new float[16]), "zero proj rejected");
            float[] id = new float[16];
            id[0] = 1.0f; id[5] = 1.0f; id[10] = 1.0f; id[15] = 1.0f;
            check(!HostCoreRuntime.isPopulatedProjectionMatrix(id), "identity proj rejected");
            id[11] = -1.0f;
            check(HostCoreRuntime.isPopulatedProjectionMatrix(id), "perspective proj accepted");

            // Atomic per-graph MRCP2 parse across multiple clots (rejected graph must not leak prefix or shift index).
            long plank = Xxh64.hash("minecraft:oak_planks");
            long badFirst = Xxh64.hash("bad:first_prefix");
            long goodId = Xxh64.hash("good:only_recipe");
            Path clotBad = tmp.resolve("v29-bad.clot");
            Path clotGood = tmp.resolve("v29-good.clot");
            Files.write(clotBad, buildClotWithSection(HostCoreRuntime.SECT_RECIPE_GRAPH,
                buildCompactMrcpInvalidSecondRecipe(badFirst, plank)));
            Files.write(clotGood, buildClotWithSection(HostCoreRuntime.SECT_RECIPE_GRAPH,
                buildCompactMrcpSingleShapeless(goodId, plank)));
            HostCoreRuntime rtMrcp = new HostCoreRuntime(new MockBackend(), tmp.resolve("v29-mrcp"), HostAbi.MC_1_21_1, true, false, true);
            try {
                checkEq(2, rtMrcp.mountClots(Arrays.asList(clotBad, clotGood)), "mounted bad + good MRCP2 clots");
                check(rtMrcp.resolveMrcpJeiRecipe((int) badFirst, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING) == null,
                    "rejected MRCP2 graph did not leak its 1st valid recipe");
                HostCoreRuntime.ResolvedJeiRecipe atZero = rtMrcp.resolveMrcpJeiRecipe(
                    0, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING);
                check(atZero != null && atZero.slots.length == 1 && atZero.slots[0].countPerCraft == 2,
                    "good MRCP2 recipe stays at compact index 0 (unshifted)");
                check(rtMrcp.resolveMrcpJeiRecipe((int) goodId, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING) != null,
                    "good MRCP2 recipe resolves by hash");
                check(countDiag(rtMrcp.diagnostics(), "JEI_MRCP_INVALID") >= 1,
                    "JEI_MRCP_INVALID warning logged for rejected graph");
            } finally {
                rtMrcp.shutdown();
            }
        } finally {
            VesselRuntime.reset();
        }
    }

    private static byte[] encodeStageFbos(int[] fbos) {
        byte[] raw = new byte[HostAbi.SHADER_STAGE_FBOS_BYTES];
        for (int i = 0; i < HostAbi.SHADER_STAGE_FBOS_COUNT; i++) {
            Xxh64.putLe32(raw, i * 4, (fbos != null && i < fbos.length) ? fbos[i] : 0);
        }
        return raw;
    }

    private static void testV46StageFbosGeomDrawnCommandExecAndInPlaceRebind(Path tmp) throws Exception {
        // 1. QUERY_SHADER_STAGE_FBOS (15, 108 B -> setStageFbos, skip unchanged, clear on rc <= 0 & disable),
        //    no premature frame-A MSFU push on frame-B begin, and bloodstream.geom_drawn on onWorldPost.
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v46-shader"), HostAbi.MC_1_21_1, true, false, false);
        try {
            StubGl gl = new StubGl() {
                @Override public boolean hasExtendedGlOps() { return true; }
            };
            rt.setGbufferGlCallbacksForTest(gl);
            rt.init(0x1234L);
            long addr = rt.hostFrame().address();

            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 66;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 67;
            byte[] gbufState = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            NativeShaderBridge.ShaderState.encode(
                true, HostAbi.SHADER_STATE_FLAG_GBUFFERS, 1024, 12, 0, 0, progs, gbufState, 0);
            b.shaderStateResponse = gbufState;

            int[] fbos1 = new int[HostAbi.SHADER_STAGE_FBOS_COUNT];
            fbos1[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 42;
            fbos1[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 77;
            b.shaderStageFbosResponse = encodeStageFbos(fbos1);

            float[] projA = new float[] {
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.5f, 0.0f, 0.0f,
                0.0f, 0.0f, -1.001f, -1.0f,
                0.0f, 0.0f, -0.1f, 0.0f
            };
            float[] mvA = new float[] {
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 0.0f,
                1.0f, 2.0f, 3.0f, 1.0f
            };
            float[] mvB = new float[] {
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 0.0f,
                4.0f, 5.0f, 6.0f, 1.0f
            };
            rt.renderFrameSync().setProjection(projA);
            rt.renderFrameSync().setModelView(mvA);
            rt.flushRenderToHostFrame();

            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            checkEq(1, b.shaderStageFbosQueries.get(), "v46: queried QUERY_SHADER_STAGE_FBOS on frame 1");
            checkEq(42, rt.gbufferBridge().getStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "v46: terrain FBO 42");
            checkEq(77, rt.gbufferBridge().getStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "v46: water FBO 77");
            checkEq(0L, rt.nativeShaderBridge().uniformPushCount(), "v46: no premature MSFU push inside onShaderFrameBegin");
            check(rt.nativeShaderBridge().isRequirePopulatedProjection(), "v46: requirePopulatedProjection is true");
            check(rt.syncShaderUniforms(), "v46: frame A syncShaderUniforms pushes MSFU");
            checkEq(1L, rt.nativeShaderBridge().uniformPushCount(), "v46: frame A pushCount == 1");
            rt.onShaderFrameEnd();

            // Unchanged 108 B stage FBO table skips setStageFbos, and frame B begin does not push stale frame A.
            rt.gbufferBridge().setStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, 999);
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            checkEq(2, b.shaderStageFbosQueries.get(), "v46: polled stage FBOs on frame 2");
            checkEq(999, rt.gbufferBridge().getStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN),
                "v46: unchanged stage FBO array skipped setStageFbos");
            checkEq(1L, rt.nativeShaderBridge().uniformPushCount(),
                "v46: frame B onShaderFrameBegin did not prematurely push stale frame A MSFU");
            rt.renderFrameSync().setModelView(mvB);
            rt.flushRenderToHostFrame();
            check(rt.syncShaderUniforms(), "v46: frame B syncShaderUniforms pushes mvB");
            checkEq(2L, rt.nativeShaderBridge().uniformPushCount(), "v46: frame B pushCount == 2");
            ShaderGbufferBridge.ShaderFrameUniforms dec = new ShaderGbufferBridge.ShaderFrameUniforms();
            byte[] msfuRaw = new byte[NativeShaderBridge.MSFU_BYTES];
            rt.shaderMsfuRegionForTest().getBytes(HostCoreRuntime.MSFU_REGION_HEADER_BYTES, msfuRaw, 0, msfuRaw.length);
            dec.deserializeFromLittleEndian(msfuRaw, 0);
            check(Arrays.equals(mvB, dec.gbufferModelView), "v46: uploaded MSFU contains mvB");
            rt.onShaderFrameEnd();

            // Changed stage FBO table applies new handles.
            fbos1[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 88;
            b.shaderStageFbosResponse = encodeStageFbos(fbos1);
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            checkEq(42, rt.gbufferBridge().getStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "v46: terrain FBO restored to 42");
            checkEq(88, rt.gbufferBridge().getStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "v46: water FBO updated to 88");
            rt.onShaderFrameEnd();

            // rc <= 0 clears stage FBOs.
            b.shaderStageFbosResponse = null;
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            checkEq(0, rt.gbufferBridge().getStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "v46: rc<=0 clears terrain FBO");
            checkEq(0, rt.gbufferBridge().getStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "v46: rc<=0 clears water FBO");
            rt.onShaderFrameEnd();

            // Draw-scoped bloodstream.geom_drawn: "0" on zero draws, "1" after one draw, untouched when disabled.
            b.shaderStageFbosResponse = encodeStageFbos(fbos1);
            rt.gbufferBridge().setDrawScopedSwap(true);
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_NONE);
            rt.onWorldPost();
            checkEq("0", b.configs.get(HostCoreRuntime.CFG_BLOODSTREAM_GEOM_DRAWN), "v46: geom_drawn=0 with zero draws");
            rt.onShaderFrameEnd();

            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            rt.gbufferBridge().onBeforeDraw();
            rt.gbufferBridge().onAfterDraw();
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_NONE);
            rt.onWorldPost();
            checkEq("1", b.configs.get(HostCoreRuntime.CFG_BLOODSTREAM_GEOM_DRAWN), "v46: geom_drawn=1 after one draw");
            rt.onShaderFrameEnd();

            // Non-draw-scoped G-buffer frames skip redundant "0" when undrawn (runtime resets flag each frame)
            // and report "1" once a G-buffer stage redirects a draw program into a cleared G-buffer.
            b.configs.remove(HostCoreRuntime.CFG_BLOODSTREAM_GEOM_DRAWN);
            rt.gbufferBridge().setDrawScopedSwap(false);
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            rt.onWorldPost();
            check(!b.configs.containsKey(HostCoreRuntime.CFG_BLOODSTREAM_GEOM_DRAWN),
                "v46: geom_drawn omitted when draw-scoped swap is off and zero draws");
            rt.onShaderFrameEnd();

            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            rt.gbufferBridge().interceptUseProgram(99);
            rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_NONE);
            rt.onWorldPost();
            checkEq("1", b.configs.get(HostCoreRuntime.CFG_BLOODSTREAM_GEOM_DRAWN),
                "v46: geom_drawn=1 when draw-scoped swap is off after redirected program");
            rt.onShaderFrameEnd();

            // Disable shaders clears stage FBOs and omits geom_drawn on onWorldPost.
            checkEq(42, rt.gbufferBridge().getStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "v46: terrain FBO active before disable");
            b.shaderStateResponse = null;
            rt.onFrameBegin(null);
            rt.onShaderFrameBegin(addr);
            check(!rt.gbufferBridge().isEnabled(), "v46: gbufferBridge disabled");
            checkEq(0, rt.gbufferBridge().getStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN), "v46: disable clears terrain FBO");
            checkEq(0, rt.gbufferBridge().getStageFbo(ShaderGbufferBridge.STAGE_GBUFFERS_WATER), "v46: disable clears water FBO");
            b.configs.remove(HostCoreRuntime.CFG_BLOODSTREAM_GEOM_DRAWN);
            rt.onWorldPost();
            check(!b.configs.containsKey(HostCoreRuntime.CFG_BLOODSTREAM_GEOM_DRAWN),
                "v46: geom_drawn omitted when gbufferBridge is disabled");
            rt.onShaderFrameEnd();
        } finally {
            rt.shutdown();
        }

        // 2. Shared dispatchCommandExec: UTF-8 boundary clamp (763 ASCII + 3-byte -> 763), leading '/',
        //    mailbox fields, EV_COMMAND_EXEC push, server command drain, cancel flag, and finally zeroing.
        MockBackend bc = new MockBackend();
        bc.hooksMask = HostAbi.HOOK_COMMAND_EXEC;
        final HostCoreRuntime rtc = new HostCoreRuntime(bc, tmp.resolve("v46-cmd"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtc.init(0L);
            StringBuilder sb = new StringBuilder(770);
            sb.append('/');
            for (int i = 0; i < 763; i++) {
                sb.append('a');
            }
            String expected763 = sb.substring(1);
            sb.append('\u2603'); // 3-byte UTF-8: total 766 bytes after stripping '/'
            final int[] seenLen = { -1 };
            final long[] seenActor = { -1L };
            final long[] seenHash = { 0L };
            final String[] seenText = { null };
            final AtomicInteger drainedChat = new AtomicInteger();
            rtc.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override public boolean onServerCommand(int opcode, int flags, byte[] payload, int off, int len) {
                    if (opcode == HostAbi.CMD_CHAT) {
                        drainedChat.incrementAndGet();
                        return true;
                    }
                    return false;
                }
            });
            bc.onDispatch = new Runnable() {
                @Override public void run() {
                    OffHeapRegion f = rtc.hostFrame();
                    seenActor[0] = f.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                    seenHash[0] = f.getLong(HostAbi.HF_COMBAT_LOOT_HASH);
                    int n = f.getInt(HostAbi.HF_STATUS_LEN);
                    seenLen[0] = n;
                    byte[] raw = new byte[Math.max(0, n)];
                    if (n > 0) {
                        f.getBytes(HostAbi.HF_STATUS_DATA, raw, 0, n);
                    }
                    seenText[0] = new String(raw, StandardCharsets.UTF_8);
                    byte[] cmdRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CHAT, 0, new byte[] { 'o', 'k' }, 0, 2);
                    rtc.rings().serverCmd.tryPush(cmdRec, 0, cmdRec.length);
                }
            };
            bc.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            boolean cancelled = rtc.dispatchCommandExec(9001L, sb.toString());
            check(cancelled, "v46: dispatchCommandExec returns true on OUT_CANCEL_EVENT");
            checkEq(9001L, seenActor[0], "v46: HF_COMBAT_LOOT_ACTOR set to senderEntityId");
            checkEq(763, seenLen[0], "v46: 763 ASCII + 3-byte char clamped to exact 763 bytes");
            check(expected763.equals(seenText[0]), "v46: HF_STATUS_DATA matches stripped 763-byte prefix");
            checkEq(Xxh64.hash(expected763), seenHash[0], "v46: HF_COMBAT_LOOT_HASH matches Xxh64 of clamped bytes");
            checkEq(0, rtc.hostFrame().getInt(HostAbi.HF_STATUS_LEN), "v46: HF_STATUS_LEN zeroed after dispatch");
            checkEq(1, drainedChat.get(), "v46: dispatchCommandExec drained server commands");
            byte[] ev = rtc.rings().serverEvent.tryPop();
            check(ev != null && ev.length == HostAbi.EVENT_RECORD_BYTES, "v46: 16 B EV_COMMAND_EXEC pushed");
            int evKind = (ev[0] & 0xFF) | ((ev[1] & 0xFF) << 8);
            checkEq(HostAbi.EV_COMMAND_EXEC, evKind, "v46: event kind == EV_COMMAND_EXEC");
            checkEq(9001, Xxh64.le32(ev, 4), "v46: event a == senderEntityId");
            checkEq((int) Xxh64.hash(expected763), Xxh64.le32(ev, 8), "v46: event b == low32 hash");
            checkEq((int) HostAbi.HF_STATUS_DATA, Xxh64.le32(ev, 12), "v46: event c == HF_STATUS_DATA");

            // Non-cancelled command + exception in dispatch still zeroes HF_STATUS_LEN.
            bc.nextDispatchRc = 0;
            bc.onDispatch = null;
            check(!rtc.dispatchCommandExec(7L, "ping"), "v46: dispatchCommandExec returns false without OUT_CANCEL_EVENT");
            checkEq(0, rtc.hostFrame().getInt(HostAbi.HF_STATUS_LEN), "v46: HF_STATUS_LEN zeroed after non-cancel");

            bc.dispatchThrow = new IllegalStateException("boom");
            boolean threw = false;
            try {
                rtc.dispatchCommandExec(7L, "/fail");
            } catch (IllegalStateException expected) {
                threw = true;
            } finally {
                bc.dispatchThrow = null;
            }
            check(threw, "v46: dispatch exception propagates");
            checkEq(0, rtc.hostFrame().getInt(HostAbi.HF_STATUS_LEN), "v46: HF_STATUS_LEN zeroed in finally on throw");

            // Additional UTF-8 boundary cases.
            byte[] fit3 = (expected763.substring(0, 761) + "\u2603z").getBytes(StandardCharsets.UTF_8);
            checkEq(764, HostCoreRuntime.clampUtf8Boundary(fit3, 764), "v46: 761 + 3-byte fits exactly at 764");
            byte[] split3 = (expected763.substring(0, 762) + "\u2603").getBytes(StandardCharsets.UTF_8);
            checkEq(762, HostCoreRuntime.clampUtf8Boundary(split3, 764), "v46: 762 + 3-byte clamps to 762");
            byte[] split4 = (expected763.substring(0, 761) + "\uD83D\uDE00").getBytes(StandardCharsets.UTF_8);
            checkEq(761, HostCoreRuntime.clampUtf8Boundary(split4, 764), "v46: 761 + 4-byte clamps to 761");
            byte[] split2 = (expected763 + "\u00E9").getBytes(StandardCharsets.UTF_8);
            checkEq(763, HostCoreRuntime.clampUtf8Boundary(split2, 764), "v46: 763 + 2-byte clamps to 763");
        } finally {
            rtc.shutdown();
        }

        // 3. In-place JNI address resolution in ensureOffHeapAddressesBound() republishes addresses even when reboundAny == false.
        final List<HeapRegion> allocated = new ArrayList<HeapRegion>();
        final boolean[] inPlaceBound = { false };
        final long[] inPlaceNext = { 0x70000000L };
        NativeBackend inPlaceBackend = new NativeBackend() {
            @Override public String backendName() { return "in-place-jni"; }
            @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
            @Override public synchronized boolean bind(String absDllPath) {
                inPlaceBound[0] = true;
                for (HeapRegion r : allocated) {
                    if (r.addr == 0L) {
                        r.addr = inPlaceNext[0];
                        inPlaceNext[0] += ((r.byteSize() + 127L) / 128L) * 128L;
                    }
                }
                return true;
            }
            @Override public boolean isBound() { return inPlaceBound[0]; }
            @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
                long addr = 0L;
                if (inPlaceBound[0]) {
                    addr = inPlaceNext[0];
                    inPlaceNext[0] += ((bytes + align - 1L) / align) * align;
                }
                HeapRegion r = new HeapRegion(addr, (int) bytes);
                allocated.add(r);
                return r;
            }
            @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
            @Override public void shutdown() {}
            @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) { return 0; }
            @Override public long query(long kind, long arg, long outAddr, long outCap) { return -1L; }
            @Override public int threadEnter() { return 0; }
            @Override public void threadLeave() {}
            @Override public int lastTrap() { return 0; }
            @Override public void releaseFence() {}
            @Override public void acquireFence() {}
            @Override public long loadLongAcquire(long addr) { return 0L; }
            @Override public void storeLongRelease(long addr, long value) {}
        };
        HostCoreRuntime rtIp = new HostCoreRuntime(inPlaceBackend, tmp.resolve("v46-inplace"), HostAbi.MC_1_21_1, true, false, false);
        try {
            OffHeapRegion arenaBefore = rtIp.packetArena();
            OffHeapRegion chunkBefore = rtIp.chunkIngestRing();
            OffHeapRegion frameBefore = rtIp.hostFrame();
            checkEq(0L, arenaBefore.address(), "v46: pre-bind arena addr == 0");
            checkEq(0L, chunkBefore.address(), "v46: pre-bind chunk addr == 0");
            checkEq(0L, frameBefore.getLong(HostAbi.HF_PACKET_ARENA_ADDR), "v46: pre-bind HF_PACKET_ARENA_ADDR == 0");
            checkEq(0L, frameBefore.getLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "v46: pre-bind HF_MAIN_CHUNK_BUF_ADDR == 0");
            inPlaceBackend.bind("marrow.dll");
            check(arenaBefore.address() != 0L, "v46: arena resolved in place during bind");
            rtIp.ensureOffHeapAddressesBound();
            check(rtIp.packetArena() == arenaBefore, "v46: same PacketArena instance retained");
            check(rtIp.chunkIngestRingIfAllocated() == chunkBefore, "v46: same chunkIngestRing instance retained");
            checkEq(arenaBefore.address(), frameBefore.getLong(HostAbi.HF_PACKET_ARENA_ADDR),
                "v46: HF_PACKET_ARENA_ADDR published after in-place bind");
            checkEq(chunkBefore.address(), frameBefore.getLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR),
                "v46: HF_MAIN_CHUNK_BUF_ADDR published after in-place bind");
            checkEq(rtIp.rings().clientEvent.address(), frameBefore.getLong(HostAbi.HF_CLIENT_EVENT_RING_ADDR),
                "v46: clientEvent ring address published after in-place bind");
            checkEq(0, countDiag(rtIp.diagnostics(), "OFFHEAP_REBOUND"),
                "v46: OFFHEAP_REBOUND not logged when no region was replaced");
        } finally {
            rtIp.shutdown();
        }
    }

    private static byte[] buildMcntWithEffects(String[] ids, long[] hashes) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[ids.length];
        int[] lens = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size();
            lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = ProxyEntityFactory.MCNT_HEADER_AND_DIR_BYTES;
        int effOff = poolOff + poolBytes.length;
        int total = effOff + ids.length * ProxyEntityFactory.STRIDE_EFFECT;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ProxyEntityFactory.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ProxyEntityFactory.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ProxyEntityFactory.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, poolBytes.length);
        int dirBase = ProxyEntityFactory.MCNT_HEADER_BYTES
            + ProxyEntityFactory.TBL_EFFECT * ProxyEntityFactory.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, effOff);
        Xxh64.putLe32(raw, dirBase + 4, ids.length);
        Xxh64.putLe32(raw, dirBase + 8, ProxyEntityFactory.STRIDE_EFFECT);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        for (int i = 0; i < ids.length; i++) {
            int at = effOff + i * ProxyEntityFactory.STRIDE_EFFECT;
            HostCoreRuntime.putLe64(raw, at, hashes[i]);
            Xxh64.putLe32(raw, at + 8, offs[i]);
            Xxh64.putLe32(raw, at + 12, lens[i]);
            Xxh64.putLe32(raw, at + 16, 0xFF3366FF);
            raw[at + 20] = 0;
            raw[at + 21] = 0;
            Xxh64.putLe32(raw, at + 24, 20);
        }
        return raw;
    }

    private static void testV60ShaderEnvColorsRenderTypeAndEffectHelpers(Path tmp) throws Exception {
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v60-shader"), HostAbi.MC_1_21_1, true, false, false);
        try {
            StubGl gl = new StubGl();
            rt.setGbufferGlCallbacksForTest(gl);
            rt.init(0L);
            ShaderGbufferBridge.ShaderFrameUniforms u = rt.gbufferBridge().getUniforms();

            // Inactive: setShaderEnvironmentColors leaves existing values untouched.
            u.fogColor[0] = 0.11f; u.fogColor[1] = 0.22f; u.fogColor[2] = 0.33f;
            u.skyColor[0] = 0.44f; u.skyColor[1] = 0.55f; u.skyColor[2] = 0.66f;
            u.fogStart = 12.0f; u.fogEnd = 64.0f;
            rt.setShaderEnvironmentColors(0.9f, 0.8f, 0.7f, 0.1f, 0.2f, 0.3f, 5.0f, 20.0f);
            checkEq(0.11f, u.fogColor[0], "v60: inactive fogR untouched");
            checkEq(0.55f, u.skyColor[1], "v60: inactive skyG untouched");
            checkEq(12.0f, u.fogStart, "v60: inactive fogStart untouched");
            checkEq(64.0f, u.fogEnd, "v60: inactive fogEnd untouched");

            // Even with a disabled NativeShaderBridge instance, still inactive.
            NativeShaderBridge nsb = rt.nativeShaderBridge();
            rt.setShaderEnvironmentColors(0.9f, 0.8f, 0.7f, 0.1f, 0.2f, 0.3f, 5.0f, 20.0f);
            checkEq(0.11f, u.fogColor[0], "v60: disabled nsb fogR untouched");

            // Enable bridge and verify auto-population from HostFrame is NOT tripped by setShaderEnvironmentColors.
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 17;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 19;
            rt.gbufferBridge().setStagePrograms(progs);
            rt.gbufferBridge().setEnabled(true);
            OffHeapRegion hf = rt.hostFrame();
            float[] mv1 = new float[] {
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.0f, 0.0f, 0.0f,
                0.0f, 0.0f, 1.0f, 0.0f,
                0.0f, -1.62f, 0.0f, 1.0f
            };
            float[] proj1 = new float[] {
                1.0f, 0.0f, 0.0f, 0.0f,
                0.0f, 1.732f, 0.0f, 0.0f,
                0.0f, 0.0f, -1.001f, -1.0f,
                0.0f, 0.0f, -0.1f, 0.0f
            };
            float[] proj2 = new float[] {
                1.2f, 0.0f, 0.0f, 0.0f,
                0.0f, 2.0f, 0.0f, 0.0f,
                0.0f, 0.0f, -1.002f, -1.0f,
                0.0f, 0.0f, -0.2f, 0.0f
            };
            for (int i = 0; i < 16; i++) {
                hf.putFloat(HostAbi.HF_GBUFFER_MV + i * 4L, mv1[i]);
                hf.putFloat(HostAbi.HF_GBUFFER_PROJ + i * 4L, proj1[i]);
            }
            check(nsb.pushUniforms(rt), "v60: initial nsb auto-populate push succeeds");
            checkEq(1.0f, u.gbufferProjection[0], "v60: proj1 auto-populated");
            rt.setShaderEnvironmentColors(0.2f, 0.4f, 0.8f, 0.1f, 0.5f, 0.9f, 15.0f, 96.0f);
            checkEq(0.2f, u.fogColor[0], "v60: fogR set");
            checkEq(0.4f, u.fogColor[1], "v60: fogG set");
            checkEq(0.8f, u.fogColor[2], "v60: fogB set");
            checkEq(0.1f, u.skyColor[0], "v60: skyR set");
            checkEq(0.5f, u.skyColor[1], "v60: skyG set");
            checkEq(0.9f, u.skyColor[2], "v60: skyB set");
            checkEq(15.0f, u.fogStart, "v60: fogStart set");
            checkEq(96.0f, u.fogEnd, "v60: fogEnd set");
            // Update projection in HostFrame; nsb must still auto-populate (matrices were NOT marked caller-owned).
            for (int i = 0; i < 16; i++) {
                hf.putFloat(HostAbi.HF_GBUFFER_PROJ + i * 4L, proj2[i]);
            }
            check(nsb.pushUniforms(rt), "v60: nsb still auto-populates proj2 after setShaderEnvironmentColors");
            checkEq(1.2f, u.gbufferProjection[0], "v60: proj2 auto-populated");

            // syncShaderUniforms preserves explicit fogStart/fogEnd within the frame; onShaderFrameBegin resets it.
            rt.renderFrameSync().setProjection(proj2);
            rt.renderFrameSync().setModelView(mv1);
            rt.renderFrameSync().setRenderDistanceBlocks(256.0f);
            rt.setShaderEnvironmentColors(0.2f, 0.4f, 0.8f, 0.1f, 0.5f, 0.9f, -4.0f, 48.0f);
            rt.syncShaderUniforms();
            checkEq(-4.0f, u.fogStart, "v60: syncShaderUniforms preserves explicit fogStart");
            checkEq(48.0f, u.fogEnd, "v60: syncShaderUniforms preserves explicit fogEnd");
            rt.onShaderFrameBegin(hf.address());
            checkEq(192.0f, u.fogStart, "v60: onShaderFrameBegin restores default fogStart=0.75*far");
            checkEq(256.0f, u.fogEnd, "v60: onShaderFrameBegin restores default fogEnd=far");

            // Clamp [0, 1] on colors and sanitize NaN/Infinity to 0.0f.
            rt.setShaderEnvironmentColors(
                Float.NaN, Float.POSITIVE_INFINITY, -0.5f,
                2.5f, Float.NEGATIVE_INFINITY, 0.25f,
                Float.NaN, Float.POSITIVE_INFINITY);
            checkEq(0.0f, u.fogColor[0], "v60: NaN fogR -> 0");
            checkEq(0.0f, u.fogColor[1], "v60: +Inf fogG -> 0");
            checkEq(0.0f, u.fogColor[2], "v60: -0.5 fogB -> 0");
            checkEq(1.0f, u.skyColor[0], "v60: 2.5 skyR -> 1");
            checkEq(0.0f, u.skyColor[1], "v60: -Inf skyG -> 0");
            checkEq(0.25f, u.skyColor[2], "v60: 0.25 skyB preserved");
            checkEq(0.0f, u.fogStart, "v60: NaN fogStart -> 0");
            checkEq(0.0f, u.fogEnd, "v60: +Inf fogEnd -> 0");

            rt.onShaderFrameEnd();

            // onGbufferRenderType sets defaultAlphaTestRef and renderStageForRenderType.
            MarrowBridge.GbufferListener prevGb = MarrowBridge.gbufferListener;
            rt.installIntoBridge();
            rt.setGbufferShaderPrograms(true, progs, 10, 0, 1024, 0, 0, 0);
            rt.onShaderFrameBegin(hf.address());
            try {
                rt.onShaderGbufferStage(ShaderGbufferBridge.STAGE_NONE);
                MarrowBridge.onGbufferRenderType("cutout_mipped", true);
                checkEq(0.5f, rt.gbufferBridge().getAlphaTestRef(), "v60: cutout_mipped alphaTestRef=0.5");
                checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT_MIPPED,
                    rt.gbufferBridge().getLayerRenderStage(), "v60: cutout_mipped renderStage=9");
                MarrowBridge.onGbufferRenderType("cutout_mipped", false);

                MarrowBridge.onGbufferRenderType("cutout", true);
                checkEq(0.1f, rt.gbufferBridge().getAlphaTestRef(), "v60: cutout alphaTestRef=0.1");
                checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TERRAIN_CUTOUT,
                    rt.gbufferBridge().getLayerRenderStage(), "v60: cutout renderStage=10");
                MarrowBridge.onGbufferRenderType("cutout", false);

                MarrowBridge.onGbufferRenderType("tripwire", true);
                checkEq(ShaderGbufferBridge.defaultAlphaTestRef("tripwire"),
                    rt.gbufferBridge().getAlphaTestRef(), "v60: tripwire alphaTestRef matches defaultAlphaTestRef");
                checkEq(ShaderGbufferBridge.MC_RENDER_STAGE_TRIPWIRE,
                    rt.gbufferBridge().getLayerRenderStage(), "v60: tripwire renderStage=18");
                MarrowBridge.onGbufferRenderType("tripwire", false);

                MarrowBridge.onGbufferRenderType("solid", true);
                checkEq(0.0f, rt.gbufferBridge().getAlphaTestRef(), "v60: solid alphaTestRef=0.0");
                MarrowBridge.onGbufferRenderType("solid", false);
            } finally {
                MarrowBridge.setGbufferListener(prevGb);
                rt.onShaderFrameEnd();
            }

            // Canonical vanilla effect ID translation rejects EFFECT_NONE and maps 1-based IDs.
            check(HostCoreRuntime.canonicalVanillaEffectId(0) == null, "v60: EFFECT_NONE rejected");
            check(HostCoreRuntime.canonicalVanillaEffectId(-1) == null, "v60: negative effect rejected");
            check(HostCoreRuntime.canonicalVanillaEffectId(999) == null, "v60: unknown effect rejected");
            checkEq("minecraft:speed", HostCoreRuntime.canonicalVanillaEffectId(1), "v60: 1 -> speed");
            checkEq("minecraft:slowness", HostCoreRuntime.canonicalVanillaEffectId(2), "v60: 2 -> slowness");
            checkEq("minecraft:haste", HostCoreRuntime.canonicalVanillaEffectId(3), "v60: 3 -> haste");
            checkEq("minecraft:absorption", HostCoreRuntime.canonicalVanillaEffectId(22), "v60: 22 -> absorption");
            checkEq("minecraft:darkness", HostCoreRuntime.canonicalVanillaEffectId(33), "v60: 33 -> darkness");
            checkEq("minecraft:wind_charged", HostCoreRuntime.canonicalVanillaEffectId(34), "v60: 34 -> wind_charged");
            checkEq("minecraft:weaving", HostCoreRuntime.canonicalVanillaEffectId(35), "v60: 35 -> weaving");
            checkEq("minecraft:oozing", HostCoreRuntime.canonicalVanillaEffectId(36), "v60: 36 -> oozing");
            checkEq("minecraft:infested", HostCoreRuntime.canonicalVanillaEffectId(37), "v60: 37 -> infested");
            checkEq("minecraft:raid_omen", HostCoreRuntime.canonicalVanillaEffectId(38), "v60: 38 -> raid_omen");
            checkEq("minecraft:trial_omen", HostCoreRuntime.canonicalVanillaEffectId(39), "v60: 39 -> trial_omen");
            check(HostCoreRuntime.canonicalVanillaEffectId(40) == null, "v60: 40 rejected");

            // mergeMcntEffectsInRuntimeOrder: single pack preserves index order; multi-pack sorts unsigned & deduplicates.
            byte[] pSingle = buildMcntWithEffects(
                new String[] { "mod:hi", "mod:lo" },
                new long[] { -1L, 5L });
            List<ProxyEntityFactory.EffectDef> single =
                HostCoreRuntime.mergeMcntEffectsInRuntimeOrder(Collections.singletonList(pSingle), rt.diagnostics(), "T");
            checkEq(2, single.size(), "v60: single pack effect count");
            checkEq("mod:hi", single.get(0).id, "v60: single pack keeps index 0");
            checkEq("mod:lo", single.get(1).id, "v60: single pack keeps index 1");

            byte[] pA = buildMcntWithEffects(
                new String[] { "a:hi", "a:mid" },
                new long[] { 0x8000_0000_0000_0001L, 10L });
            byte[] pB = buildMcntWithEffects(
                new String[] { "b:lo", "b:dup_mid" },
                new long[] { 2L, 10L });
            List<ProxyEntityFactory.EffectDef> multi =
                HostCoreRuntime.mergeMcntEffectsInRuntimeOrder(Arrays.asList(pA, pB), rt.diagnostics(), "T");
            checkEq(3, multi.size(), "v60: multi-pack deduplicated effect count");
            checkEq("b:lo", multi.get(0).id, "v60: unsigned hash 2 first");
            checkEq("a:mid", multi.get(1).id, "v60: unsigned hash 10 second (first pack kept)");
            checkEq("a:hi", multi.get(2).id, "v60: unsigned hash 0x8000..01 last (not negative)");
        } finally {
            rt.shutdown();
        }
    }

    private static void testV79CombatDamageNetSendCreativeAndGbufferResolved(Path tmp) throws Exception {
        // 1. dispatchCombatDamage writes mailbox header (u8 flags at 0x56A without clobbering 0x56B..0x56D),
        //    drains server commands outside lock, sanitizes non-finite amount, and honors OUT_CANCEL_EVENT.
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_COMBAT_DAMAGE | HostAbi.HOOK_COMMAND_EXEC | HostAbi.HOOK_BLOCK_BREAK;
        final HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v79-rt"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt.init(0L);
            OffHeapRegion frame = rt.hostFrame();
            frame.putByte(HostAbi.HF_COMBAT_LOOT_DROP_COUNT, (byte) 0x5A);
            frame.putShort(HostAbi.HF_COMBAT_LOOT_TICKS_HELD, (short) 0x3412);
            final long[] seenActor = { -1L };
            final long[] seenTarget = { -1L };
            final long[] seenHash = { -1L };
            final float[] seenIn = { -1.0f };
            final float[] seenOut = { -1.0f };
            final int[] seenFlags = { -1 };
            final AtomicInteger drainedChat = new AtomicInteger();
            final AtomicInteger drainedNetSend = new AtomicInteger();
            rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onServerCommand(int opcode, int flags, byte[] payload, int off, int len) {
                    if (opcode == HostAbi.CMD_CHAT) {
                        drainedChat.incrementAndGet();
                        return true;
                    }
                    if (opcode == HostAbi.CMD_NET_SEND) {
                        drainedNetSend.incrementAndGet();
                        return true;
                    }
                    return false;
                }
            });
            b.onDispatch = new Runnable() {
                @Override
                public void run() {
                    seenActor[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                    seenTarget[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET);
                    seenHash[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH);
                    seenIn[0] = frame.getFloat(HostAbi.HF_COMBAT_LOOT_IN_AMT);
                    seenOut[0] = frame.getFloat(HostAbi.HF_COMBAT_LOOT_OUT_AMT);
                    seenFlags[0] = frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS) & 0xFF;
                    byte[] cmd = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CHAT, 0, new byte[] { 'x' }, 0, 1);
                    rt.rings().serverCmd.tryPush(cmd, 0, cmd.length);
                }
            };
            b.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
            check(rt.dispatchCombatDamage(11L, 22L, 0x123456789ABCDEF0L, 7.5f, 0x0103),
                "v79: dispatchCombatDamage returns true on OUT_CANCEL_EVENT");
            checkEq(11L, seenActor[0], "v79: combat actor written to 0x540");
            checkEq(22L, seenTarget[0], "v79: combat target written to 0x548");
            checkEq(0x123456789ABCDEF0L, seenHash[0], "v79: combat weapon hash written to 0x550");
            check(Math.abs(seenIn[0] - 7.5f) < 1.0e-6f, "v79: combat in_amt written to 0x558");
            check(Math.abs(seenOut[0] - 7.5f) < 1.0e-6f, "v79: combat out_amt initialized to amount at 0x55C");
            checkEq(0x03, seenFlags[0], "v79: combat flags masked to u8 at 0x56A");
            checkEq(0x5A, frame.getByte(HostAbi.HF_COMBAT_LOOT_DROP_COUNT) & 0xFF,
                "v79: combat flags write does not clobber drop_count (0x56B)");
            checkEq(0x3412, frame.getShort(HostAbi.HF_COMBAT_LOOT_TICKS_HELD) & 0xFFFF,
                "v79: combat flags write does not clobber ticks_held (0x56C)");
            checkEq(1, drainedChat.get(), "v79: dispatchCombatDamage drained serverCmd outside lock");

            b.nextDispatchRc = 0;
            check(!rt.dispatchCombatDamage(1L, 2L, 0L, Float.NaN, 0),
                "v79: dispatchCombatDamage returns false without OUT_CANCEL_EVENT");
            check(seenIn[0] == 0.0f && seenOut[0] == 0.0f, "v79: NaN damage sanitized to 0.0f");

            // 2. Default bridge dispatcher onCommandExecVeto propagates OUT_CANCEL_EVENT.
            MarrowBridge.Dispatcher prevDisp = MarrowBridge.dispatcher;
            long prevMask = MarrowBridge.activeHooksMask;
            try {
                rt.installIntoBridge();
                MarrowBridge.activeHooksMask = HostAbi.HOOK_COMMAND_EXEC;
                b.onDispatch = null;
                b.nextDispatchRc = HostAbi.OUT_CANCEL_EVENT;
                check(MarrowBridge.onCommandExecVeto(null, "/ember color #38BDF8"),
                    "v79: default bridge onCommandExecVeto returns true on veto");
                b.nextDispatchRc = 0;
                check(!MarrowBridge.onCommandExecVeto(null, "/unknown"),
                    "v79: default bridge onCommandExecVeto returns false without veto");
            } finally {
                rt.uninstallFromBridge();
                MarrowBridge.dispatcher = prevDisp;
                MarrowBridge.activeHooksMask = prevMask;
            }

            // 3. CMD_NET_SEND still notifies serverCommandListener even when JEI C2S packet is drained.
            final AtomicInteger jeiDrained = new AtomicInteger();
            rt.setJeiPayloadHandler(new HostCoreRuntime.JeiPayloadHandler() {
                @Override
                public boolean onJeiPayload(long senderPlayerId, String channel, byte[] payload, int off, int len) {
                    jeiDrained.incrementAndGet();
                    return true;
                }
            });
            byte[] jut = buildJut1Packet(5);
            check(rt.pushNetC2s(42L, VanillaJeiTransferBridge.UTILITY_CHANNEL, jut, 0, jut.length),
                "v79: pushNetC2s queued JEI utility packet");
            byte[] netCmd = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_NET_SEND, 0, new byte[0], 0, 0);
            check(rt.rings().serverCmd.tryPush(netCmd, 0, netCmd.length), "v79: push CMD_NET_SEND");
            rt.drainServerCommands();
            checkEq(1, jeiDrained.get(), "v79: CMD_NET_SEND drained queued JEI packet");
            checkEq(1, drainedNetSend.get(),
                "v79: CMD_NET_SEND still forwarded to serverCommandListener when drained > 0");

            // 4. EV_BLOCK_BREAK creative (mods bit 5 = 32, HF_INTERACT_FLAGS bit 2 = 4) & committed
            //    (mods bit 6 = 64, HF_INTERACT_FLAGS bit 3 = 8); face=5 does not trip creative.
            while (rt.rings().serverEvent.tryPop() != null) {
                // Drain prior EV_COMMAND_EXEC records.
            }
            rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_BREAK, 9L, 0, 1, 64, 2, 5, null, 0, false, null, 0);
            byte[] evSurv = rt.rings().serverEvent.tryPop();
            check(evSurv != null, "v79: survival EV_BLOCK_BREAK pushed");
            int modsSurv = (evSurv[2] & 0xFF) | ((evSurv[3] & 0xFF) << 8);
            checkEq(5, modsSurv & 7, "v79: survival face=5 preserved");
            checkEq(0, modsSurv & HostCoreRuntime.EV_MOD_CREATIVE, "v79: face=5 does not set EV_MOD_CREATIVE");
            checkEq(0, frame.getInt(HostAbi.HF_INTERACT_FLAGS) & WorldEventGate.EV_FLAG_CREATIVE,
                "v79: survival break leaves HF_INTERACT_FLAGS creative bit clear");

            rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_BREAK, 9L, 0, 2, 64, 2, 5, null, 1, true, null,
                WorldEventGate.EV_FLAG_CREATIVE);
            byte[] evCre = rt.rings().serverEvent.tryPop();
            check(evCre != null, "v79: creative EV_BLOCK_BREAK pushed");
            int modsCre = (evCre[2] & 0xFF) | ((evCre[3] & 0xFF) << 8);
            checkEq(5 | (1 << 3) | (1 << 4) | HostCoreRuntime.EV_MOD_CREATIVE, modsCre,
                "v79: creative EV_BLOCK_BREAK sets mods bit 5 (32) alongside face/hand/sneak");
            checkEq(WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND | WorldEventGate.EV_FLAG_CREATIVE,
                frame.getInt(HostAbi.HF_INTERACT_FLAGS),
                "v79: creative EV_BLOCK_BREAK sets HF_INTERACT_FLAGS bit 2 (4)");

            rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_PLACE, 9L, 0, 3, 64, 2, 5, null, 0, false, null,
                WorldEventGate.EV_FLAG_CREATIVE);
            byte[] evPlace = rt.rings().serverEvent.tryPop();
            check(evPlace != null, "v79: EV_BLOCK_PLACE pushed");
            int modsPlace = (evPlace[2] & 0xFF) | ((evPlace[3] & 0xFF) << 8);
            checkEq(0, modsPlace & HostCoreRuntime.EV_MOD_CREATIVE,
                "v79: EV_BLOCK_PLACE never sets EV_MOD_CREATIVE");

            java.lang.reflect.Field fSink = HostCoreRuntime.class.getDeclaredField("blockEventSink");
            fSink.setAccessible(true);
            WorldEventGate.EventSink sink = (WorldEventGate.EventSink) fSink.get(rt);
            sink.onEvent(1L, HostAbi.EV_BLOCK_BREAK, HostAbi.HOOK_BLOCK_BREAK, 9L, 0,
                WorldEventGate.packBlockPos(4, 64, 2), 2, 0, false, 0, 0, null,
                WorldEventGate.EV_FLAG_CREATIVE | HostCoreRuntime.EV_FLAG_COMMITTED);
            byte[] evComm = rt.rings().serverEvent.tryPop();
            check(evComm != null, "v79: committed EV_BLOCK_BREAK pushed");
            int modsComm = (evComm[2] & 0xFF) | ((evComm[3] & 0xFF) << 8);
            checkEq(2 | HostCoreRuntime.EV_MOD_CREATIVE | HostCoreRuntime.EV_MOD_COMMITTED, modsComm,
                "v79: committed EV_BLOCK_BREAK sets mods bits 5 (32) and 6 (64)");
            checkEq(WorldEventGate.EV_FLAG_CREATIVE | HostCoreRuntime.EV_FLAG_COMMITTED,
                frame.getInt(HostAbi.HF_INTERACT_FLAGS),
                "v79: committed EV_BLOCK_BREAK sets HF_INTERACT_FLAGS bits 2 (4) and 3 (8)");

            // 5. writeUseOnTarget writes pos64, face, interactFlags, actor, hash, and HF_HELD_STACK meta_id.
            long pos64 = ProxyItemFactory.UseOnTarget.packPos64(10, 70, -20);
            rt.writeUseOnTarget(55L, 0xCAFEBABEL, pos64, 4, 3, 2, 777);
            rt.dispatch(HostAbi.HOOK_ITEM_ACTION);
            checkEq(55L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "v79: writeUseOnTarget actor");
            checkEq(0xCAFEBABEL, frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH), "v79: writeUseOnTarget hash");
            checkEq(pos64, frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64), "v79: writeUseOnTarget pos64");
            checkEq(4, frame.getInt(HostAbi.HF_CLICKED_FACE), "v79: writeUseOnTarget face");
            checkEq(3, frame.getInt(HostAbi.HF_INTERACT_FLAGS), "v79: writeUseOnTarget interactFlags");
            checkEq(0xCAFEBABEL, frame.getLong(HostAbi.HF_HELD_STACK), "v79: writeUseOnTarget HF_HELD_STACK hash");
            checkEq(2, frame.getInt(HostAbi.HF_HELD_STACK + 8L), "v79: writeUseOnTarget HF_HELD_STACK count");
            checkEq(777, frame.getInt(HostAbi.HF_HELD_STACK + 12L), "v79: writeUseOnTarget HF_HELD_STACK meta_id");
        } finally {
            rt.shutdown();
        }

        // 6. NativeShaderBridge sync marks stagePrograms fullyResolved=true; manual 8-arg stays sparse (false);
        //    re-applying setGbufferShaderPrograms with same gbufferFbo resets hasShaderStageFbos.
        MockBackend bs = new MockBackend();
        HostCoreRuntime rts = new HostCoreRuntime(bs, tmp.resolve("v79-sh"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rts.setGbufferGlCallbacksForTest(new StubGl());
            rts.init(0x1234L);
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TEXTURED] = 44;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES] = 0;
            bs.shaderStateResponse = NativeShaderBridge.ShaderState.encode(true, 1024, 12, 0, 0, progs);
            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(rts.hostFrame().address());
            check(rts.gbufferBridge().isStageProgramsFullyResolved(),
                "v79: NativeShaderBridge sync sets stagePrograms fullyResolved=true");
            checkEq(0, rts.gbufferBridge().getResolvedProgramId(ShaderGbufferBridge.STAGE_GBUFFERS_ENTITIES),
                "v79: zero-entry entities stage does not fall back to parent when fullyResolved=true");
            rts.onShaderFrameEnd();

            java.lang.reflect.Field fHasFbos = HostCoreRuntime.class.getDeclaredField("hasShaderStageFbos");
            fHasFbos.setAccessible(true);
            fHasFbos.setBoolean(rts, true);
            rts.setGbufferShaderPrograms(true, progs, 12, 0, 1024, 0, 0, 0);
            check(!rts.gbufferBridge().isStageProgramsFullyResolved(),
                "v79: manual 8-arg setGbufferShaderPrograms preserves sparse fullyResolved=false");
            check(!fHasFbos.getBoolean(rts),
                "v79: setGbufferShaderPrograms resets hasShaderStageFbos even when gbufferFbo matches");
        } finally {
            rts.shutdown();
        }
    }

    private static void testOldLightingHeldMetaAndItemAction(Path tmp) throws Exception {
        boolean prevOldLighting = MarrowBridge.isShaderDisableOldLighting();
        try {
            MarrowBridge.setShaderDisableOldLighting(false);

            // 1. bloodstream.old_lighting_disabled mirror: "1" -> "0" -> shutdown & shader disable reset.
            MockBackend b1 = new MockBackend();
            MockBackend b2 = new MockBackend();
            HostCoreRuntime rt1 = new HostCoreRuntime(b1, tmp.resolve("v95-ol-1"), HostAbi.MC_1_21_1, true, false, false);
            HostCoreRuntime rt2 = new HostCoreRuntime(b2, tmp.resolve("v95-ol-2"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rt1.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "1");
                check(MarrowBridge.isShaderDisableOldLighting(), "old_lighting_disabled '1' sets bridge true");
                rt1.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "true");
                check(!MarrowBridge.isShaderDisableOldLighting(), "old_lighting_disabled non-'1' clears bridge");
                rt1.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "1");
                check(MarrowBridge.isShaderDisableOldLighting(), "old_lighting_disabled re-enables bridge");
                rt1.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "0");
                check(!MarrowBridge.isShaderDisableOldLighting(), "old_lighting_disabled '0' clears bridge");

                // Unrelated runtime shutdown must not clobber rt1's active flag.
                rt1.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "1");
                rt2.shutdown();
                check(MarrowBridge.isShaderDisableOldLighting(), "idle runtime shutdown does not clobber old_lighting");

                // Shader bridge disable resets rt1's flag.
                rt1.setGbufferShaderPrograms(false, null, 0, 0, 1024, 0, 0, 0);
                check(!MarrowBridge.isShaderDisableOldLighting(), "shader disable resets old_lighting");

                // Re-enabling then shutting down rt1 resets the static flag.
                rt1.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "1");
                check(MarrowBridge.isShaderDisableOldLighting(), "old_lighting set before shutdown");
                rt1.shutdown();
                check(!MarrowBridge.isShaderDisableOldLighting(), "owner shutdown resets old_lighting");

                // Post-shutdown setConfig("1") must not re-enable.
                rt1.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "1");
                check(!MarrowBridge.isShaderDisableOldLighting(), "post-shutdown setConfig ignored");
            } finally {
                rt2.shutdown();
                rt1.shutdown();
            }

            // 2. HeldStackMetaResolver 32-bit meta_id > 4095 mailbox write, finally zeroing, null stack.
            MockBackend bm = new MockBackend();
            bm.hooksMask = HostAbi.HOOK_BLOCK_PLACE | HostAbi.HOOK_BLOCK_BREAK | HostAbi.HOOK_ITEM_ACTION;
            final HostCoreRuntime rtm = new HostCoreRuntime(bm, tmp.resolve("v95-meta"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rtm.init(0L);
                final OffHeapRegion frame = rtm.hostFrame();
                final int bigMeta = 0x00AB_CDEF;
                rtm.setHeldStackMetaResolver(new HostCoreRuntime.HeldStackMetaResolver() {
                    @Override
                    public int resolveStackMetaId(Object stack) {
                        return "BIG".equals(stack) ? bigMeta : 0;
                    }
                });
                final long[] seenPos = { 0L };
                final int[] seenCount = { -1 };
                final int[] seenMeta = { -1 };
                final int[] seenState = { -1 };
                long outerPos = ProxyItemFactory.UseOnTarget.packPos64(99, 12, -88);
                frame.putLong(HostAbi.HF_COMBAT_LOOT_POS64, outerPos);
                frame.putByte(HostAbi.HF_COMBAT_LOOT_FLAGS, (byte) 0x5A);
                bm.onDispatch = new Runnable() {
                    @Override
                    public void run() {
                        seenPos[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                        seenCount[0] = frame.getByte(HostAbi.HF_COMBAT_LOOT_DROP_COUNT) & 0xFF;
                        seenMeta[0] = frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS);
                        seenState[0] = frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS + 4L);
                    }
                };
                long placePos = WorldEventGate.packBlockPos(3, 64, -7);
                rtm.onBlockEvent(false, false, HostAbi.EV_BLOCK_PLACE, 12L, 0, placePos, 1, 5, 0x1234, 0, false, "BIG");
                checkEq(placePos, seenPos[0], "HeldStackMetaResolver writes HF_COMBAT_LOOT_POS64");
                checkEq(1, seenCount[0], "HeldStackMetaResolver sets drop_count=1 for non-zero meta");
                checkEq(bigMeta, seenMeta[0], "HeldStackMetaResolver writes full 32-bit meta_id > 4095");
                checkEq(0x0234, seenState[0], "HeldStackMetaResolver masks stateMeta to 0x0FFF");
                checkEq(0, frame.getByte(HostAbi.HF_COMBAT_LOOT_DROP_COUNT) & 0xFF, "drop_count zeroed in finally");
                checkEq(0, frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS), "meta_id zeroed in finally");
                checkEq(0, frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS + 4L), "stateMeta zeroed in finally");
                checkEq(outerPos, frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64), "outer pos64 restored in finally");
                checkEq(0x5A, frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS) & 0xFF, "combat flags byte untouched");

                // Null stack -> drop_count = 0, meta_id = 0.
                rtm.onBlockEvent(false, false, HostAbi.EV_BLOCK_BREAK, 12L, 0,
                    WorldEventGate.packBlockPos(4, 64, -7), 1, 5, 7, 0, false, null);
                checkEq(0, seenCount[0], "null stack sets drop_count=0");
                checkEq(0, seenMeta[0], "null stack sets meta_id=0");

                // Exception during dispatch still zeroes mailbox.
                bm.dispatchThrow = new IllegalStateException("boom");
                boolean threw = false;
                try {
                    rtm.onBlockEvent(false, false, HostAbi.EV_BLOCK_PLACE, 12L, 0,
                        WorldEventGate.packBlockPos(5, 64, -7), 1, 5, 9, 0, false, "BIG");
                } catch (IllegalStateException expected) {
                    threw = true;
                } finally {
                    bm.dispatchThrow = null;
                }
                check(threw, "dispatch exception propagated");
                checkEq(0, frame.getByte(HostAbi.HF_COMBAT_LOOT_DROP_COUNT) & 0xFF, "drop_count zeroed after throw");
                checkEq(0, frame.getInt(HostAbi.HF_COMBAT_LOOT_DROPS), "meta_id zeroed after throw");

                // 4. Item action mailbox: zero IDs overwrite stale values, untargeted use clears hit fields.
                final long[] seenActor = { -1L };
                final long[] seenHash = { -1L };
                final int[] seenFace = { -99 };
                final int[] seenFlags = { -99 };
                bm.onDispatch = new Runnable() {
                    @Override
                    public void run() {
                        seenActor[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                        seenHash[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH);
                        seenPos[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                        seenFace[0] = frame.getInt(HostAbi.HF_CLICKED_FACE);
                        seenFlags[0] = frame.getInt(HostAbi.HF_INTERACT_FLAGS);
                    }
                };
                long hitPos = ProxyItemFactory.UseOnTarget.packPos64(10, 70, -20);
                rtm.writeUseOnTarget(55L, 0xCAFEBABEL, hitPos, 4, 3, 2, 777);
                rtm.dispatchIfActive(HostAbi.HOOK_ITEM_ACTION);
                rtm.writeUseOnTarget(0L, 0L, 0L, -1, 0, 0, 0);
                rtm.dispatchIfActive(HostAbi.HOOK_ITEM_ACTION);
                checkEq(0L, frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR), "writeUseOnTarget overwrites actor with 0L");
                checkEq(0L, frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH), "writeUseOnTarget overwrites hash with 0L");

                rtm.writeUseOnTarget(55L, 0xCAFEBABEL, hitPos, 4, 3, 2, 777);
                rtm.dispatchIfActive(HostAbi.HOOK_ITEM_ACTION);
                checkEq(55L, seenActor[0], "targeted HOOK_ITEM_ACTION keeps actor");
                checkEq(0xCAFEBABEL, seenHash[0], "targeted HOOK_ITEM_ACTION keeps hash");
                checkEq(hitPos, seenPos[0], "targeted HOOK_ITEM_ACTION keeps pos64");
                checkEq(4, seenFace[0], "targeted HOOK_ITEM_ACTION keeps face");
                checkEq(3, seenFlags[0], "targeted HOOK_ITEM_ACTION keeps interactFlags");

                // Subsequent untargeted use in air clears stale actor/hash/hit fields.
                rtm.dispatchIfActive(HostAbi.HOOK_ITEM_ACTION);
                checkEq(0L, seenActor[0], "untargeted HOOK_ITEM_ACTION clears stale actor");
                checkEq(0L, seenHash[0], "untargeted HOOK_ITEM_ACTION clears stale hash");
                checkEq(0L, seenPos[0], "untargeted HOOK_ITEM_ACTION clears stale pos64");
                checkEq(-1, seenFace[0], "untargeted HOOK_ITEM_ACTION clears stale face");
                checkEq(0, seenFlags[0], "untargeted HOOK_ITEM_ACTION clears stale interactFlags");

                // Explicit writeUntargetedItemAction writes actor/hash while clearing hit fields.
                rtm.writeUseOnTarget(55L, 0xCAFEBABEL, hitPos, 4, 3, 2, 777);
                rtm.writeUntargetedItemAction(77L, 0x1234L, 1, 99);
                rtm.dispatchIfActive(HostAbi.HOOK_ITEM_ACTION);
                checkEq(77L, seenActor[0], "writeUntargetedItemAction actor");
                checkEq(0x1234L, seenHash[0], "writeUntargetedItemAction hash");
                checkEq(0L, seenPos[0], "writeUntargetedItemAction clears pos64");
                checkEq(-1, seenFace[0], "writeUntargetedItemAction clears face");
                checkEq(0, seenFlags[0], "writeUntargetedItemAction clears interactFlags");

                // 5. CMD_CHUNK_FORCE (37) is accepted as a known command opcode.
                final AtomicInteger cfSeen = new AtomicInteger();
                rtm.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                    @Override
                    public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                        if (opcode == HostAbi.CMD_CHUNK_FORCE && length == HostAbi.CMD_CHUNK_FORCE_BYTES) {
                            cfSeen.incrementAndGet();
                            return true;
                        }
                        return false;
                    }
                });
                byte[] cfPayload = new byte[HostAbi.CMD_CHUNK_FORCE_BYTES];
                byte[] cfRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CHUNK_FORCE, 0, cfPayload, 0, cfPayload.length);
                check(rtm.rings().serverCmd.tryPush(cfRec, 0, cfRec.length), "push CMD_CHUNK_FORCE");
                rtm.drainServerCommands();
                checkEq(1, cfSeen.get(), "CMD_CHUNK_FORCE dispatched to ServerCommandListener");
                check(!hasDiag(rtm.diagnostics(), HostDiagRing.Severity.WARN, "CMD_UNKNOWN_OPCODE"),
                    "CMD_CHUNK_FORCE does not trigger CMD_UNKNOWN_OPCODE");

                // 6. MMDL2 export fails closed when incomplete/inactive and cleans up retained region on shutdown.
                SymbolTable emptySym = SymbolTable.identity(HostAbi.MC_26_1_2);
                check(!rtm.exportAndPublishVesselMmdl2(
                    HostAbi.MC_26_1_2, emptySym, new ClassLoader(null) {}, null, rtm.diagnostics()),
                    "MMDL2 export fails closed without a model manager");
                OffHeapRegion fakeRegion = bm.allocAligned(VesselMmdl2Exporter.HEADER_BYTES + 16L, HostAbi.ALIGNMENT);
                fakeRegion.putInt(0L, VesselMmdl2Exporter.MAGIC);
                java.lang.reflect.Field fReg = HostCoreRuntime.class.getDeclaredField("vesselMmdl2Region");
                java.lang.reflect.Field fPub = HostCoreRuntime.class.getDeclaredField("vesselMmdl2Published");
                fReg.setAccessible(true);
                fPub.setAccessible(true);
                fReg.set(rtm, fakeRegion);
                fPub.setBoolean(rtm, true);
                check(rtm.vesselMmdl2RegionForTest() == fakeRegion, "retained MMDL2 region stored");
                rtm.shutdown();
                check(rtm.vesselMmdl2RegionForTest() == null, "shutdown clears retained MMDL2 region");
                checkEq(0, fakeRegion.getInt(0L), "shutdown zeroes MMDL2 region header magic");
                checkEq("", bm.configs.get(HostCoreRuntime.CFG_VESSEL_MMDL2_REGION),
                    "shutdown clears vessel.mmdl2_region config");
            } finally {
                rtm.shutdown();
            }
        } finally {
            MarrowBridge.setShaderDisableOldLighting(prevOldLighting);
        }
    }

    private static byte[] buildMcntWithKeybinds(String[][] entries, boolean zeroStrideWhenEmpty) {
        int count = entries != null ? entries.length : 0;
        int tblOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int tblLen = count * HostKeybindBridge.STRIDE_KEYBIND;
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] idOff = new int[count];
        int[] idLen = new int[count];
        int[] catOff = new int[count];
        int[] catLen = new int[count];
        for (int i = 0; i < count; i++) {
            byte[] ib = entries[i][0].getBytes(StandardCharsets.UTF_8);
            byte[] cb = entries[i][1].getBytes(StandardCharsets.UTF_8);
            idOff[i] = pool.size();
            idLen[i] = ib.length;
            pool.write(ib, 0, ib.length);
            catOff[i] = pool.size();
            catLen[i] = cb.length;
            pool.write(cb, 0, cb.length);
        }
        byte[] poolBytes = pool.toByteArray();
        int poolOff = tblOff + tblLen;
        int total = poolOff + poolBytes.length;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, poolBytes.length);
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + HostKeybindBridge.TBL_KEYBIND * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, count == 0 && zeroStrideWhenEmpty ? 0 : tblOff);
        Xxh64.putLe32(raw, dirBase + 4, count);
        Xxh64.putLe32(raw, dirBase + 8, count == 0 && zeroStrideWhenEmpty ? 0 : HostKeybindBridge.STRIDE_KEYBIND);
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        for (int i = 0; i < count; i++) {
            int at = tblOff + i * HostKeybindBridge.STRIDE_KEYBIND;
            HostCoreRuntime.putLe64(raw, at, Xxh64.hash(entries[i][0]));
            Xxh64.putLe32(raw, at + 8, idOff[i]);
            Xxh64.putLe32(raw, at + 12, idLen[i]);
            Xxh64.putLe32(raw, at + 16, catOff[i]);
            Xxh64.putLe32(raw, at + 20, catLen[i]);
            int key = Integer.parseInt(entries[i][2]);
            raw[at + 24] = (byte) (key & 0xFF);
            raw[at + 25] = (byte) ((key >>> 8) & 0xFF);
        }
        return raw;
    }

    private static void testSuppressDropsOldLightingBit4ThreadLocalItemActionAndSoundUnload(Path tmp) throws Exception {
        boolean prevOldLighting = MarrowBridge.isShaderDisableOldLighting();
        try {
            MarrowBridge.setShaderDisableOldLighting(false);

            // 1. OUT_SUPPRESS_VANILLA_DROPS tracking on authoritative EV_BLOCK_BREAK.
            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_BLOCK_BREAK | HostAbi.HOOK_ITEM_ACTION;
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("drops-rt"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rt.init(0L);
                check(!rt.consumeLastBlockBreakSuppressVanillaDrops(), "initial suppressVanillaDrops is false");

                b.nextDispatchRc = HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
                int out = rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_BREAK, 1L, 0, 10, 64, 10, 0, null, 0, false, null);
                check((out & HostAbi.OUT_SUPPRESS_VANILLA_DROPS) != 0, "onBlockEvent returns OUT_SUPPRESS_VANILLA_DROPS");

                // Client-side break and deduplicated passive break do not clear the latched flag.
                b.nextDispatchRc = 0;
                rt.onBlockEvent(true, false, HostAbi.EV_BLOCK_BREAK, 1L, 0, 11, 64, 10, 0, null, 0, false, null);
                rt.onBlockEvent(false, true, HostAbi.EV_BLOCK_BREAK, 1L, 0, 10, 64, 10, 0, null, 0, false, null);
                check(rt.consumeLastBlockBreakSuppressVanillaDrops(), "first consume returns true after EV_BLOCK_BREAK");
                check(!rt.consumeLastBlockBreakSuppressVanillaDrops(), "second consume returns false (cleared)");

                // Subsequent authoritative EV_BLOCK_BREAK without the flag clears any unconsumed true.
                b.nextDispatchRc = HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
                rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_BREAK, 1L, 0, 12, 64, 10, 0, null, 0, false, null);
                b.nextDispatchRc = 0;
                rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_BREAK, 1L, 0, 13, 64, 10, 0, null, 0, false, null);
                check(!rt.consumeLastBlockBreakSuppressVanillaDrops(), "normal EV_BLOCK_BREAK resets unconsumed flag");

                // Non-break event (EV_BLOCK_PLACE) preserves latched break flag; onWorldUnload and onWorldLoad clear it.
                b.nextDispatchRc = HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
                rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_BREAK, 1L, 0, 14, 64, 10, 0, null, 0, false, null);
                b.nextDispatchRc = 0;
                rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_PLACE, 1L, 0, 14, 64, 10, 0, null, 0, false, null);
                check(rt.consumeLastBlockBreakSuppressVanillaDrops(), "non-break event does not clear break suppress flag");

                b.nextDispatchRc = HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
                rt.onBlockEvent(false, false, HostAbi.EV_BLOCK_BREAK, 1L, 0, 15, 64, 10, 0, null, 0, false, null);
                rt.onWorldUnload();
                check(!rt.consumeLastBlockBreakSuppressVanillaDrops(), "onWorldUnload clears break suppress flag");

                // 2. soundQueue.clear() runs on client onWorldUnload (and not on dedicated server).
                byte[] sndPayload = new byte[SoundCommandQueue.CMD_SOUND_BYTES];
                SoundCommandQueue.encodePayload(123L, 1L, 0f, 64f, 0f, 1f, 1f, sndPayload, 0);
                check(rt.soundQueue().enqueue(SoundCommandQueue.CMD_SOUND, 0, sndPayload), "enqueue client sound");
                checkEq(1, rt.soundQueue().size(), "client soundQueue size == 1 before unload");
                rt.onWorldUnload();
                checkEq(0, rt.soundQueue().size(), "client onWorldUnload clears pending soundQueue");

                // 3. writeUntargetedItemAction forwards masked interactFlags (sneaking | offhand).
                final OffHeapRegion frame = rt.hostFrame();
                final int[] capFlags = { -1 };
                final long[] capPos = { -1L };
                final int[] capFace = { 99 };
                final long[] capActor = { -1L };
                b.onDispatch = new Runnable() {
                    @Override
                    public void run() {
                        capActor[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                        capPos[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                        capFace[0] = frame.getInt(HostAbi.HF_CLICKED_FACE);
                        capFlags[0] = frame.getInt(HostAbi.HF_INTERACT_FLAGS);
                    }
                };
                int both = WorldEventGate.EV_FLAG_SNEAKING | WorldEventGate.EV_FLAG_OFFHAND;
                rt.writeUntargetedItemAction(42L, 0x99L, both | 0xFF00, 3, 17);
                rt.dispatchIfActive(HostAbi.HOOK_ITEM_ACTION);
                checkEq(42L, capActor[0], "untargeted actor forwarded");
                checkEq(0L, capPos[0], "untargeted pos64 cleared");
                checkEq(-1, capFace[0], "untargeted face == -1");
                checkEq(both, capFlags[0], "untargeted interactFlags forwards masked sneaking|offhand");

                // 4. ThreadLocal staging isolates concurrent HOOK_ITEM_ACTION snapshots between threads A and B.
                final CountDownLatch aStaged = new CountDownLatch(1);
                final CountDownLatch bDispatched = new CountDownLatch(1);
                final AtomicReference<Throwable> workerErr = new AtomicReference<Throwable>();
                final long[] seenByA = { -1L, -1L };
                final long[] seenByB = { -1L, -1L };
                final Thread[] threadBRef = new Thread[1];
                final Thread threadA = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            long posA = ProxyItemFactory.UseOnTarget.packPos64(1, 2, 3);
                            rt.writeUseOnTarget(1001L, 0xAAAAL, posA, 1, WorldEventGate.EV_FLAG_SNEAKING, 1, 11);
                            aStaged.countDown();
                            check(bDispatched.await(5L, TimeUnit.SECONDS), "thread B finished dispatching");
                            rt.dispatch(HostAbi.HOOK_ITEM_ACTION);
                            seenByA[0] = capActor[0];
                            seenByA[1] = capPos[0];
                        } catch (Throwable t) {
                            workerErr.compareAndSet(null, t);
                        }
                    }
                }, "hcr-item-action-a");
                final Thread threadB = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            check(aStaged.await(5L, TimeUnit.SECONDS), "thread A staged snapshot");
                            // First dispatch untargeted on B (must clear frame for B without clearing A's ThreadLocal).
                            rt.dispatch(HostAbi.HOOK_ITEM_ACTION);
                            checkEq(0L, capActor[0], "thread B untargeted dispatch sees cleared actor");
                            // Next stage and dispatch B's own snapshot.
                            long posB = ProxyItemFactory.UseOnTarget.packPos64(7, 8, 9);
                            rt.writeUseOnTarget(2002L, 0xBBBBL, posB, 2, WorldEventGate.EV_FLAG_OFFHAND, 2, 22);
                            rt.dispatch(HostAbi.HOOK_ITEM_ACTION);
                            seenByB[0] = capActor[0];
                            seenByB[1] = capPos[0];
                        } catch (Throwable t) {
                            workerErr.compareAndSet(null, t);
                        } finally {
                            bDispatched.countDown();
                        }
                    }
                }, "hcr-item-action-b");
                threadBRef[0] = threadB;
                threadA.start();
                threadB.start();
                threadA.join(5000L);
                threadB.join(5000L);
                check(!threadA.isAlive() && !threadBRef[0].isAlive(), "item action worker threads completed");
                if (workerErr.get() != null) {
                    throw new AssertionError("worker thread failed", workerErr.get());
                }
                checkEq(1001L, seenByA[0], "thread A retained its own actor snapshot after thread B dispatched");
                checkEq(ProxyItemFactory.UseOnTarget.packPos64(1, 2, 3), seenByA[1], "thread A retained its own pos64");
                checkEq(2002L, seenByB[0], "thread B observed its own actor snapshot");
                checkEq(ProxyItemFactory.UseOnTarget.packPos64(7, 8, 9), seenByB[1], "thread B observed its own pos64");
                b.onDispatch = null;

                // 5. MCNT keybind decoding skips empty stride-0 TBL_KEYBIND and deduplicates across loads.
                byte[] emptyZeroStride = buildMcntWithKeybinds(new String[0][], true);
                rt.loadContentDefs(emptyZeroStride, 0);
                checkEq(0, rt.keybindDefs().size(), "empty stride-0 TBL_KEYBIND yields 0 keybinds without error");
                byte[] kbSec1 = buildMcntWithKeybinds(new String[][] {
                    { "jei:show_recipes", "JEI", "82" }
                }, false);
                byte[] kbSec2 = buildMcntWithKeybinds(new String[][] {
                    { "jei:show_recipes", "JEI", "85" },
                    { "jei:show_uses", "JEI", "85" }
                }, false);
                rt.loadContentDefs(kbSec1, 0);
                rt.loadContentDefs(kbSec2, 1);
                checkEq(2, rt.keybindDefs().size(), "cumulative loadContentDefs deduplicates keybinds by translationKey");
                checkEq(82, rt.keybindDefs().get(0).glfwKey, "first keybind definition wins on duplicate");
                checkEq("jei:show_uses", rt.keybindDefs().get(1).id, "second distinct keybind appended");

                // 6. PacketArena peek/pop and marrow:raw framing helpers.
                check(rt.pushNetC2s(5L, "custom:chan", new byte[] { 9, 8, 7 }, 0, 3), "pushNetC2s accepted");
                long[] meta = new long[3];
                check(rt.peekPacketArenaMeta(false, meta), "peekPacketArenaMeta finds queued C2S packet");
                checkEq(5L, meta[0], "peek sender matches");
                checkEq(3L, meta[1], "peek len matches");
                checkEq(Xxh64.hash("custom:chan"), meta[2], "peek channel hash matches");
                byte[] popped = rt.popAnyPacketArena(false, meta);
                check(Arrays.equals(new byte[] { 9, 8, 7 }, popped), "popAnyPacketArena returns payload bytes");
                check(!rt.peekPacketArenaMeta(false, meta), "peekPacketArenaMeta false after pop");
                byte[] framed = HostCoreRuntime.encodeMarrowRawFrame(Xxh64.hash("custom:chan"), 5, new byte[] { 9, 8, 7 });
                check(framed != null && framed.length == (int) HostAbi.PACKET_HEADER_BYTES + 3, "marrow:raw frame adds 16 B header");
                checkEq(Xxh64.hash("custom:chan"), Xxh64.le64(framed, 0), "marrow:raw header channel hash");
                checkEq(5, Xxh64.le32(framed, 8), "marrow:raw header peer_or_target");
                checkEq(3, Xxh64.le32(framed, 12), "marrow:raw header payload len");
            } finally {
                rt.shutdown();
            }

            // 7. QUERY_SHADER_STATE flags bit 4 (1 << 4 = 16) mirrors old_lighting_disabled without clobbering setConfig.
            MockBackend bs = new MockBackend();
            HostCoreRuntime rts = new HostCoreRuntime(bs, tmp.resolve("ol-flag"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rts.setGbufferGlCallbacksForTest(new StubGl());
                rts.init(0x1234L);
                long addr = rts.hostFrame().address();
                int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 12;
                byte[] encoded = new byte[HostAbi.SHADER_STATE_WIRE_BYTES];
                NativeShaderBridge.ShaderState.encode(true, HostAbi.SHADER_STATE_FLAG_GBUFFERS | (1 << 4), 1024, 3, 0, 0, progs, encoded, 0);
                bs.shaderStateResponse = encoded.clone();
                rts.onFrameBegin(null);
                rts.onShaderFrameBegin(addr);
                check(MarrowBridge.isShaderDisableOldLighting(), "QUERY_SHADER_STATE bit 4 sets old_lighting_disabled");
                rts.onShaderFrameEnd();

                // Clearing bit 4 without config resets bridge flag.
                NativeShaderBridge.ShaderState.encode(true, HostAbi.SHADER_STATE_FLAG_GBUFFERS, 1024, 3, 0, 0, progs, encoded, 0);
                bs.shaderStateResponse = encoded.clone();
                rts.onFrameBegin(null);
                rts.onShaderFrameBegin(addr);
                check(!MarrowBridge.isShaderDisableOldLighting(), "clearing QUERY_SHADER_STATE bit 4 clears old_lighting_disabled");
                rts.onShaderFrameEnd();

                // setConfig("1") stays active when bit 4 is 0.
                rts.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "1");
                rts.onFrameBegin(null);
                rts.onShaderFrameBegin(addr);
                check(MarrowBridge.isShaderDisableOldLighting(), "bit 4 == 0 does not clobber setConfig old_lighting_disabled");
                rts.onShaderFrameEnd();

                // Shutdown releases ownership.
                rts.shutdown();
                check(!MarrowBridge.isShaderDisableOldLighting(), "shutdown resets old_lighting_disabled");
            } finally {
                rts.shutdown();
            }

            // 8. Dedicated server onWorldUnload leaves soundQueue intact.
            HostCoreRuntime rtd = new HostCoreRuntime(new MockBackend(), tmp.resolve("ded-unload"), HostAbi.MC_1_21_1, true, false, true);
            try {
                byte[] sp = new byte[SoundCommandQueue.CMD_SOUND_BYTES];
                SoundCommandQueue.encodePayload(7L, 2L, 0f, 0f, 0f, 1f, 1f, sp, 0);
                rtd.soundQueue().enqueue(SoundCommandQueue.CMD_SOUND, 0, sp);
                rtd.onWorldUnload();
                checkEq(1, rtd.soundQueue().size(), "dedicated server onWorldUnload does not clear client soundQueue");
            } finally {
                rtd.shutdown();
            }
        } finally {
            MarrowBridge.setShaderDisableOldLighting(prevOldLighting);
        }
    }


    private static void testTeardownComponentClearDedupResetPreWaterDeferredAndLocalBroadcast(Path tmp) throws Exception {
        // 1. ComponentInternBridge clears on full teardown (shutdown, onServerStop, onDisconnect,
        //    world-directory switch) and is preserved across per-dimension onWorldUnload(int).
        HostCoreRuntime rtComp = new HostCoreRuntime(new MockBackend(), tmp.resolve("comp-life"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtComp.init(0L);
            ComponentInternBridge cb = rtComp.componentBridge();
            byte[] canonA = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present("demo:tag", new byte[] { 1, 2 })));
            byte[] canonB = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present("demo:blood", new byte[] { 3, 4 })));
            int jvmId = cb.internCanonical(canonA);
            check(jvmId != ComponentInternBridge.META_ID_EMPTY && jvmId != ComponentInternBridge.META_ID_INVALID,
                "interned jvm metaId before unload");
            int bloodId = 0x80000001;
            byte[] cmdPayload = HostCoreRuntime.encodeComponentInternPayload(bloodId, 0, canonB);
            byte[] cmdRec = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_COMPONENT_INTERN, 0, cmdPayload, 0, cmdPayload.length);
            check(rtComp.rings().serverCmd.tryPush(cmdRec, 0, cmdRec.length), "push CMD_COMPONENT_INTERN");
            rtComp.drainServerCommands();
            checkEq(2, cb.size(), "both jvm and blood CMD_COMPONENT_INTERN entries resident");

            long ep0 = rtComp.componentBridgeEpoch();
            rtComp.onWorldUnload();
            checkEq(2, cb.size(), "per-dimension onWorldUnload preserves componentBridge entries");
            check(cb.containsMetaId(jvmId) && cb.containsMetaId(bloodId),
                "per-dimension onWorldUnload preserves both metaIds");
            checkEq(ep0, rtComp.componentBridgeEpoch(), "per-dimension onWorldUnload leaves epoch unchanged");

            Path worldA = tmp.resolve("world-a");
            Path worldB = tmp.resolve("world-b");
            rtComp.onWorldLoad(worldA);
            rtComp.onWorldLoad(worldA);
            checkEq(2, cb.size(), "initial and same-dir onWorldLoad preserve componentBridge entries");
            rtComp.onWorldLoad(worldB);
            checkEq(0, cb.size(), "switching worldDir clears componentBridge entries");
            checkEq(0, cb.pinnedCount(), "switching worldDir clears pinned count");
            check(rtComp.componentBridgeEpoch() > ep0, "switching worldDir increments componentBridgeEpoch");

            long ep1 = rtComp.componentBridgeEpoch();
            cb.internCanonical(canonA);
            cb.insertWithId(bloodId, canonB, 0, canonB.length);
            checkEq(2, cb.size(), "re-populated before onServerStop");
            rtComp.onServerStop();
            checkEq(0, cb.size(), "onServerStop clears componentBridge entries");
            checkEq(0, cb.pinnedCount(), "onServerStop clears pinned count");
            check(rtComp.componentBridgeEpoch() > ep1, "onServerStop increments componentBridgeEpoch");

            long ep2 = rtComp.componentBridgeEpoch();
            cb.internCanonical(canonA);
            rtComp.onDisconnect();
            checkEq(0, cb.size(), "onDisconnect clears componentBridge entries");
            check(rtComp.componentBridgeEpoch() > ep2, "onDisconnect increments componentBridgeEpoch");

            cb.internCanonical(canonA);
            cb.insertWithId(bloodId, canonB, 0, canonB.length);
            rtComp.shutdown();
            checkEq(0, cb.size(), "shutdown clears componentBridge entries");
            checkEq(0, cb.pinnedCount(), "shutdown clears pinned count");
        } finally {
            rtComp.shutdown();
        }

        // 2. NativeShaderBridge.invalidateDeduplicationState on detach/reset/recycled gbufferFbo/world load/reload.
        MockBackend bIdle = new MockBackend();
        HostCoreRuntime rtIdle = new HostCoreRuntime(bIdle, tmp.resolve("nsb-lazy"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtIdle.setGbufferShaderPrograms(false, null, 0, 0, 1024, 0, 0, 0);
            rtIdle.onWorldLoad(tmp.resolve("w-idle"));
            rtIdle.beginResourceReload();
            rtIdle.endResourceReload();
            java.lang.reflect.Field fNsb = HostCoreRuntime.class.getDeclaredField("nativeShaderBridge");
            fNsb.setAccessible(true);
            check(fNsb.get(rtIdle) == null, "invalidation helpers do not lazily construct nativeShaderBridge");
        } finally {
            rtIdle.shutdown();
        }

        MockBackend bs = new MockBackend();
        HostCoreRuntime rts = new HostCoreRuntime(bs, tmp.resolve("nsb-dedup"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rts.setGbufferGlCallbacksForTest(new StubGl());
            rts.init(0x1234L);
            long addr = rts.hostFrame().address();
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 44;
            bs.shaderStateResponse = NativeShaderBridge.ShaderState.encode(true, 1024, 12, 0, 0, progs);

            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(addr);
            NativeShaderBridge nsb = rts.nativeShaderBridge();
            checkEq(1L, nsb.stateApplyCount(), "initial sync applies once");
            rts.onShaderFrameEnd();

            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(addr);
            checkEq(1L, nsb.stateApplyCount(), "steady frame deduplicates");
            rts.onShaderFrameEnd();

            // External disable resets gbufferBridge -> next sync re-applies same FBO.
            rts.setGbufferShaderPrograms(false, null, 0, 0, 1024, 0, 0, 0);
            check(!rts.gbufferBridge().isEnabled(), "external disable turns gbufferBridge off");
            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(addr);
            check(rts.gbufferBridge().isEnabled(), "next sync re-enables gbufferBridge after external disable");
            checkEq(2L, nsb.stateApplyCount(), "external disable invalidates shader dedup");
            rts.onShaderFrameEnd();

            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(addr);
            checkEq(2L, nsb.stateApplyCount(), "steady frame deduplicates after re-enable");
            rts.onShaderFrameEnd();

            // External recycled gbufferFbo (12 -> 12) invalidates dedup.
            rts.setGbufferShaderPrograms(true, progs, 12, 0, 1024, 0, 0, 0);
            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(addr);
            checkEq(3L, nsb.stateApplyCount(), "recycled gbufferFbo invalidates shader dedup");
            rts.onShaderFrameEnd();

            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(addr);
            checkEq(3L, nsb.stateApplyCount(), "steady frame deduplicates after recycled gbufferFbo");
            rts.onShaderFrameEnd();

            // World load invalidates dedup.
            rts.onWorldLoad(tmp.resolve("w-reload"));
            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(addr);
            checkEq(4L, nsb.stateApplyCount(), "onWorldLoad invalidates shader dedup");
            rts.onShaderFrameEnd();

            // beginResourceReload invalidates dedup.
            rts.beginResourceReload();
            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(addr);
            checkEq(5L, nsb.stateApplyCount(), "beginResourceReload invalidates shader dedup");
            rts.onShaderFrameEnd();

            // endResourceReload invalidates dedup.
            rts.endResourceReload();
            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(addr);
            checkEq(6L, nsb.stateApplyCount(), "endResourceReload invalidates shader dedup");
            rts.onShaderFrameEnd();

            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(addr);
            checkEq(6L, nsb.stateApplyCount(), "steady frame deduplicates after reload");
            rts.onShaderFrameEnd();

            // uninstallFromBridge invalidates dedup.
            rts.installIntoBridge();
            rts.uninstallFromBridge();
            rts.onFrameBegin(null);
            rts.onShaderFrameBegin(addr);
            checkEq(7L, nsb.stateApplyCount(), "uninstallFromBridge invalidates shader dedup");
            rts.onShaderFrameEnd();
        } finally {
            rts.shutdown();
        }

        // 3. Pre-water HOOK_WORLD_DEFERRED unwinds active opaque stage and runs once per frame.
        final MockBackend bd = new MockBackend();
        bd.hooksMask = HostAbi.HOOK_WORLD_GBUFFER | HostAbi.HOOK_WORLD_DEFERRED;
        final HostCoreRuntime rtd = new HostCoreRuntime(bd, tmp.resolve("prewater"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtd.setGbufferGlCallbacksForTest(new StubGl());
            rtd.init(0L);
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 10;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 11;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER] = 12;
            progs[ShaderGbufferBridge.STAGE_SHADOW] = 13;
            rtd.setGbufferShaderPrograms(true, progs, 5, 6, 1024, 0, 0, 0);

            final int[] stageDuringDeferred = new int[] { -99 };
            bd.onDispatch = new Runnable() {
                @Override
                public void run() {
                    if (!bd.dispatchedHooks.isEmpty()
                        && bd.dispatchedHooks.get(bd.dispatchedHooks.size() - 1).longValue() == HostAbi.HOOK_WORLD_DEFERRED) {
                        stageDuringDeferred[0] = rtd.gbufferBridge().getCurrentStage();
                    }
                }
            };

            long addr = rtd.hostFrame().address();
            rtd.onShaderFrameBegin(addr);
            rtd.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            checkEq(1, countHook(bd, HostAbi.HOOK_WORLD_GBUFFER), "terrain dispatches HOOK_WORLD_GBUFFER");
            checkEq(0, countHook(bd, HostAbi.HOOK_WORLD_DEFERRED), "terrain does not dispatch HOOK_WORLD_DEFERRED");
            checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, rtd.gbufferBridge().getCurrentStage(), "terrain stage active");

            // Transition directly to water without explicit STAGE_NONE -> unwinds terrain before deferred dispatch.
            rtd.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            checkEq(1, countHook(bd, HostAbi.HOOK_WORLD_DEFERRED), "first water stage dispatches HOOK_WORLD_DEFERRED");
            checkEq(ShaderGbufferBridge.STAGE_NONE, stageDuringDeferred[0],
                "active opaque stage unwound before HOOK_WORLD_DEFERRED");
            checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, rtd.gbufferBridge().getCurrentStage(),
                "water stage active after HOOK_WORLD_DEFERRED");

            // Second translucent water stage in same frame does not re-dispatch.
            rtd.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_HAND_WATER);
            checkEq(1, countHook(bd, HostAbi.HOOK_WORLD_DEFERRED), "HOOK_WORLD_DEFERRED is single-shot per frame");
            rtd.onShaderFrameEnd();

            // Shadow pass suppresses HOOK_WORLD_DEFERRED; normal water stage in same frame still runs it.
            rtd.onShaderFrameBegin(addr);
            rtd.gbufferBridge().beginShadowPass();
            try {
                rtd.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
                checkEq(1, countHook(bd, HostAbi.HOOK_WORLD_DEFERRED), "shadow pass suppresses HOOK_WORLD_DEFERRED");
            } finally {
                rtd.gbufferBridge().endShadowPass();
            }
            rtd.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            checkEq(2, countHook(bd, HostAbi.HOOK_WORLD_DEFERRED), "next frame water dispatches HOOK_WORLD_DEFERRED");
            rtd.onShaderFrameEnd();

            // Disable/re-enable resets per-frame deferred latch.
            rtd.onShaderFrameBegin(addr);
            rtd.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            checkEq(3, countHook(bd, HostAbi.HOOK_WORLD_DEFERRED), "frame 3 water dispatches deferred");
            rtd.setGbufferShaderPrograms(false, null, 0, 0, 1024, 0, 0, 0);
            rtd.setGbufferShaderPrograms(true, progs, 5, 6, 1024, 0, 0, 0);
            rtd.onShaderFrameBegin(addr);
            rtd.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            checkEq(4, countHook(bd, HostAbi.HOOK_WORLD_DEFERRED), "re-enable resets deferred latch");
            rtd.onShaderFrameEnd();
        } finally {
            rtd.shutdown();
        }

        // Without HOOK_WORLD_DEFERRED active, nothing is dispatched on water transition.
        MockBackend bNoDef = new MockBackend();
        bNoDef.hooksMask = HostAbi.HOOK_WORLD_GBUFFER;
        HostCoreRuntime rtNoDef = new HostCoreRuntime(bNoDef, tmp.resolve("nodef"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtNoDef.setGbufferGlCallbacksForTest(new StubGl());
            rtNoDef.init(0L);
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 11;
            rtNoDef.setGbufferShaderPrograms(true, progs, 5, 0, 1024, 0, 0, 0);
            rtNoDef.onShaderFrameBegin(rtNoDef.hostFrame().address());
            rtNoDef.onShaderGbufferStage(ShaderGbufferBridge.STAGE_GBUFFERS_WATER);
            checkEq(0, countHook(bNoDef, HostAbi.HOOK_WORLD_DEFERRED), "inactive HOOK_WORLD_DEFERRED is skipped");
            rtNoDef.onShaderFrameEnd();
        } finally {
            rtNoDef.shutdown();
        }

        // 4. Separate local S2C inbound queue never pushes broadcast copies back onto the outbound ring.
        HostCoreRuntime rtNet = new HostCoreRuntime(new MockBackend(), tmp.resolve("local-s2c"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtNet.init(0L);
            byte[] payload = new byte[] { 11, 22, 33 };
            check(rtNet.enqueueNetS2cLocalRaw(Xxh64.hash("demo:bc"), 0, payload), "enqueueNetS2cLocalRaw accepted");
            payload[0] = 99;
            check(!rtNet.peekPacketArenaMeta(true, new long[3]), "local inbound copy stays off outbound S2C ring");
            check(rtNet.popAnyPacketArena(true, new long[3]) == null, "popAnyPacketArena does not see local inbound copy");
            check(rtNet.popNetS2c("demo:other") == null, "unrelated channel does not pop head local copy");
            byte[] got = rtNet.popNetS2c("demo:bc");
            check(Arrays.equals(new byte[] { 11, 22, 33 }, got), "popNetS2c returns defensive copy of local broadcast");
            check(rtNet.popNetS2c("demo:bc") == null, "local broadcast delivered once");

            check(rtNet.enqueueNetS2cLocalRaw(Xxh64.hash("demo:bc"), 0, new byte[] { 5 }), "enqueue before onServerStop");
            rtNet.onServerStop();
            check(rtNet.popNetS2c("demo:bc") == null, "onServerStop clears queued local inbound broadcasts");
        } finally {
            rtNet.shutdown();
        }
        check(!rtNet.enqueueNetS2cLocalRaw(Xxh64.hash("demo:bc"), 0, new byte[] { 1 }), "rejected after shutdown");

        HostCoreRuntime rtDedNet = new HostCoreRuntime(new MockBackend(), tmp.resolve("ded-s2c"), HostAbi.MC_1_21_1, true, false, true);
        try {
            check(!rtDedNet.enqueueNetS2cLocalRaw(Xxh64.hash("demo:bc"), 0, new byte[] { 1 }),
                "rejected on dedicated server");
        } finally {
            rtDedNet.shutdown();
        }
    }

    private static void testLazyGbufferGlForwardingReloadAtlasAndChunkIngestDiscard(Path tmp) throws Exception {
        // 1. LazyGbufferGlCallbacks explicitly declares and forwards every GlCallbacks method.
        HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmp.resolve("lazy-gl"), HostAbi.MC_1_21_1, true, false, false);
        try {
            java.lang.reflect.Field fGl = HostCoreRuntime.class.getDeclaredField("gbufferGl");
            fGl.setAccessible(true);
            GlCallbacks lazy = (GlCallbacks) fGl.get(rt);
            Class<?> lazyCls = lazy.getClass();
            for (Method m : GlCallbacks.class.getDeclaredMethods()) {
                if (java.lang.reflect.Modifier.isStatic(m.getModifiers()) || m.isSynthetic()) {
                    continue;
                }
                Method declared;
                try {
                    declared = lazyCls.getDeclaredMethod(m.getName(), m.getParameterTypes());
                } catch (NoSuchMethodException missing) {
                    throw new AssertionError("LazyGbufferGlCallbacks missing override for " + m, missing);
                }
                check(declared != null, "LazyGbufferGlCallbacks overrides " + m.getName());
            }

            // Null delegate returns defaults and throws UnsupportedOperationException for indexed caps.
            check(!lazy.supportsIndexedGlCaps(), "null delegate supportsIndexedGlCaps is false");
            checkEq(0, lazy.genTexture(), "null delegate genTexture is 0");
            checkEq(0, lazy.genVertexArray(), "null delegate genVertexArray is 0");
            checkEq(0, lazy.genBuffer(), "null delegate genBuffer is 0");
            checkEq(0, lazy.getTexLevelParameteri(ShaderGbufferBridge.GL_TEXTURE_2D, 0, ShaderGbufferBridge.GL_TEXTURE_WIDTH),
                "null delegate getTexLevelParameteri is 0");
            boolean threwQuery = false;
            try {
                lazy.isGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 0);
            } catch (UnsupportedOperationException expected) {
                threwQuery = true;
            }
            check(threwQuery, "null delegate isGlCapEnabledIndexed throws");
            boolean threwToggle = false;
            try {
                lazy.setGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 0, true);
            } catch (UnsupportedOperationException expected) {
                threwToggle = true;
            }
            check(threwToggle, "null delegate setGlCapEnabledIndexed throws");
            lazy.uniform2i(1, 2, 3);
            lazy.pixelStorei(ShaderGbufferBridge.GL_UNPACK_ROW_LENGTH, 4);
            lazy.bindBuffer(ShaderGbufferBridge.GL_PIXEL_UNPACK_BUFFER, 5);
            lazy.deleteTexture(1);
            lazy.texImage2D(ShaderGbufferBridge.GL_TEXTURE_2D, 0, ShaderGbufferBridge.GL_RGBA8, 1, 1,
                ShaderGbufferBridge.GL_RGBA, ShaderGbufferBridge.GL_UNSIGNED_BYTE, ByteBuffer.allocateDirect(4));
            lazy.texParameteri(ShaderGbufferBridge.GL_TEXTURE_2D, ShaderGbufferBridge.GL_TEXTURE_MIN_FILTER, ShaderGbufferBridge.GL_NEAREST);
            lazy.deleteVertexArray(1);
            lazy.bindVertexArray(1);
            lazy.deleteBuffer(1);
            lazy.bufferData(ShaderGbufferBridge.GL_ARRAY_BUFFER, ByteBuffer.allocateDirect(4), ShaderGbufferBridge.GL_STATIC_DRAW);
            lazy.enableVertexAttribArray(0);
            lazy.vertexAttribPointer(0, 3, ShaderGbufferBridge.GL_FLOAT, false, 12, 0L);
            lazy.vertexAttrib4f(ShaderGbufferBridge.ATTR_LOC_MC_ENTITY, 32000.0f, 0.0f, 0.0f, 0.0f);
            lazy.drawArrays(ShaderGbufferBridge.GL_TRIANGLES, 0, 3);

            final int[] hits = new int[21];
            rt.setGbufferGlCallbacksForTest(new StubGl() {
                @Override public void uniform2i(int loc, int v0, int v1) { hits[0] = loc + v0 + v1; }
                @Override public boolean supportsIndexedGlCaps() { hits[1]++; return true; }
                @Override public boolean isGlCapEnabledIndexed(int cap, int idx) { hits[2] = idx + 1; return idx == 1; }
                @Override public void setGlCapEnabledIndexed(int cap, int idx, boolean en) { hits[3] = en ? 11 : 12; }
                @Override public int genTexture() { hits[4]++; return 71; }
                @Override public void deleteTexture(int t) { hits[5] = t; }
                @Override public void texImage2D(int t, int l, int inf, int w, int h, int f, int ty, ByteBuffer p) { hits[6] = w * 10 + h; }
                @Override public void texParameteri(int t, int p, int v) { hits[7] = v; }
                @Override public void pixelStorei(int p, int v) { hits[8] = v; }
                @Override public int getTexLevelParameteri(int t, int l, int p) { hits[9]++; return 512; }
                @Override public int genVertexArray() { hits[10]++; return 72; }
                @Override public void deleteVertexArray(int v) { hits[11] = v; }
                @Override public void bindVertexArray(int v) { hits[12] = v; }
                @Override public int genBuffer() { hits[13]++; return 73; }
                @Override public void deleteBuffer(int b) { hits[14] = b; }
                @Override public void bindBuffer(int t, int b) { hits[15] = b; }
                @Override public void bufferData(int t, ByteBuffer d, int u) { hits[16] = d.remaining(); }
                @Override public void enableVertexAttribArray(int i) { hits[17] = i + 1; }
                @Override public void vertexAttribPointer(int i, int s, int t, boolean n, int st, long o) { hits[18] = st; }
                @Override public void vertexAttrib4f(int i, float x, float y, float z, float w) { hits[20] = i * 100000 + (int) x; }
                @Override public void drawArrays(int m, int f, int c) { hits[19] = c; }
            });
            ByteBuffer bb = ByteBuffer.allocateDirect(4);
            lazy.uniform2i(1, 2, 3);
            check(lazy.supportsIndexedGlCaps(), "forwards supportsIndexedGlCaps");
            check(lazy.isGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 1), "forwards isGlCapEnabledIndexed");
            lazy.setGlCapEnabledIndexed(ShaderGbufferBridge.GL_BLEND, 1, true);
            checkEq(71, lazy.genTexture(), "forwards genTexture");
            lazy.deleteTexture(71);
            lazy.texImage2D(ShaderGbufferBridge.GL_TEXTURE_2D, 0, ShaderGbufferBridge.GL_RGBA8, 2, 3,
                ShaderGbufferBridge.GL_RGBA, ShaderGbufferBridge.GL_UNSIGNED_BYTE, bb);
            lazy.texParameteri(ShaderGbufferBridge.GL_TEXTURE_2D, ShaderGbufferBridge.GL_TEXTURE_MIN_FILTER, 99);
            lazy.pixelStorei(ShaderGbufferBridge.GL_UNPACK_ROW_LENGTH, 64);
            checkEq(512, lazy.getTexLevelParameteri(ShaderGbufferBridge.GL_TEXTURE_2D, 0, ShaderGbufferBridge.GL_TEXTURE_WIDTH),
                "forwards getTexLevelParameteri");
            checkEq(72, lazy.genVertexArray(), "forwards genVertexArray");
            lazy.deleteVertexArray(72);
            lazy.bindVertexArray(72);
            checkEq(73, lazy.genBuffer(), "forwards genBuffer");
            lazy.deleteBuffer(73);
            lazy.bindBuffer(ShaderGbufferBridge.GL_PIXEL_UNPACK_BUFFER, 73);
            lazy.bufferData(ShaderGbufferBridge.GL_ARRAY_BUFFER, bb, ShaderGbufferBridge.GL_STATIC_DRAW);
            lazy.enableVertexAttribArray(2);
            lazy.vertexAttribPointer(2, 3, ShaderGbufferBridge.GL_FLOAT, false, 28, 0L);
            lazy.vertexAttrib4f(ShaderGbufferBridge.ATTR_LOC_MC_ENTITY, 40000.0f, 0.0f, 0.0f, 0.0f);
            lazy.drawArrays(ShaderGbufferBridge.GL_TRIANGLES, 0, 72);
            checkEq(6, hits[0], "uniform2i forwarded");
            checkEq(1, hits[1], "supportsIndexedGlCaps forwarded");
            checkEq(2, hits[2], "isGlCapEnabledIndexed forwarded");
            checkEq(11, hits[3], "setGlCapEnabledIndexed forwarded");
            checkEq(1, hits[4], "genTexture forwarded");
            checkEq(71, hits[5], "deleteTexture forwarded");
            checkEq(23, hits[6], "texImage2D forwarded");
            checkEq(99, hits[7], "texParameteri forwarded");
            checkEq(64, hits[8], "pixelStorei forwarded");
            checkEq(1, hits[9], "getTexLevelParameteri forwarded");
            checkEq(1, hits[10], "genVertexArray forwarded");
            checkEq(72, hits[11], "deleteVertexArray forwarded");
            checkEq(72, hits[12], "bindVertexArray forwarded");
            checkEq(1, hits[13], "genBuffer forwarded");
            checkEq(73, hits[14], "deleteBuffer forwarded");
            checkEq(73, hits[15], "bindBuffer forwarded");
            checkEq(4, hits[16], "bufferData forwarded");
            checkEq(3, hits[17], "enableVertexAttribArray forwarded");
            checkEq(28, hits[18], "vertexAttribPointer forwarded");
            checkEq(72, hits[19], "drawArrays forwarded");
            checkEq(540000, hits[20], "vertexAttrib4f forwarded");
        } finally {
            rt.shutdown();
        }

        // 2. endResourceReload invalidates gbufferBridge texture-dimension cache on the render thread.
        final int[] atlasDims = new int[] { 1024, 1024 };
        final int[] lastAtlas = new int[2];
        final AtomicInteger atlasQueries = new AtomicInteger();
        final AtomicReference<Thread> wrongAtlasThread = new AtomicReference<Thread>();
        final Thread renderThread = Thread.currentThread();
        HostCoreRuntime rtReload = new HostCoreRuntime(new MockBackend(), tmp.resolve("reload-atlas"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtReload.setGbufferGlCallbacksForTest(new StubGl() {
                @Override public boolean hasExtendedGlOps() { return true; }
                @Override public int getUniformLocation(int program, String name) {
                    return "atlasSize".equals(name) ? 60 : -1;
                }
                @Override public int getGlInteger(int pname) {
                    if (Thread.currentThread() != renderThread) wrongAtlasThread.set(Thread.currentThread());
                    if (pname == ShaderGbufferBridge.GL_ACTIVE_TEXTURE) return ShaderGbufferBridge.GL_TEXTURE0;
                    if (pname == ShaderGbufferBridge.GL_TEXTURE_BINDING_2D) return 11;
                    return 0;
                }
                @Override public int getTexLevelParameteri(int target, int level, int pname) {
                    if (Thread.currentThread() != renderThread) wrongAtlasThread.set(Thread.currentThread());
                    atlasQueries.incrementAndGet();
                    return pname == ShaderGbufferBridge.GL_TEXTURE_WIDTH ? atlasDims[0] : atlasDims[1];
                }
                @Override public void uniform2i(int loc, int v0, int v1) {
                    if (Thread.currentThread() != renderThread) wrongAtlasThread.set(Thread.currentThread());
                    if (loc == 60) { lastAtlas[0] = v0; lastAtlas[1] = v1; }
                }
            });
            rtReload.init(0L);
            ShaderGbufferBridge gb = rtReload.gbufferBridge();
            gb.setDrawScopedSwap(true);
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 104;
            rtReload.setGbufferShaderPrograms(true, progs, 0, 0, 1024, 0, 0, 0);

            rtReload.onShaderFrameBegin(rtReload.hostFrame().address());
            gb.beginStage(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN);
            gb.onBeforeDraw();
            gb.onAfterDraw();
            checkEq(1024, lastAtlas[0], "pre-reload atlasSize.x=1024");
            checkEq(1024, lastAtlas[1], "pre-reload atlasSize.y=1024");
            checkEq(2, atlasQueries.get(), "pre-reload atlas queried once");

            atlasDims[0] = 2048;
            atlasDims[1] = 1024;
            final HostCoreRuntime rtRef = rtReload;
            final AtomicReference<Throwable> reloadErr = new AtomicReference<Throwable>();
            Thread reloadWorker = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        rtRef.beginResourceReload();
                        rtRef.endResourceReload();
                    } catch (Throwable t) {
                        reloadErr.set(t);
                    }
                }
            }, "hcr-reload-atlas-test");
            reloadWorker.start();
            reloadWorker.join(5000L);
            check(!reloadWorker.isAlive() && reloadErr.get() == null, "off-thread endResourceReload finished cleanly");
            check(wrongAtlasThread.get() == null, "endResourceReload issued zero GL calls off-thread");
            checkEq(2, atlasQueries.get(), "endResourceReload deferred atlas re-query to render thread");

            gb.onBeforeDraw();
            gb.onAfterDraw();
            checkEq(2048, lastAtlas[0], "post-reload atlasSize.x=2048 under same GL name");
            checkEq(1024, lastAtlas[1], "post-reload atlasSize.y=1024 under same GL name");
            checkEq(4, atlasQueries.get(), "post-reload atlas re-queried once");
            gb.endStage();
            rtReload.onShaderFrameEnd();
        } finally {
            rtReload.shutdown();
        }

        // 3. World-boundary onBeforeWorldLoad / onServerStop / onDisconnect discards stale records,
        // while spawn chunks published during loadLevel survive onWorldLoad and concurrent frame drains
        // cannot roll TAIL back past a discard.
        MockBackend mbChunk = new MockBackend();
        mbChunk.hooksMask = HostAbi.HOOK_WORLD_LOAD | HostAbi.HOOK_FRAME_BEGIN;
        final HostCoreRuntime rtChunk = new HostCoreRuntime(mbChunk, tmp.resolve("chunk-boundary"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtChunk.init(0L);
            Path worldA = tmp.resolve("chunk-world-a");
            Path worldB = tmp.resolve("chunk-world-b");
            Path worldC = tmp.resolve("chunk-world-c");

            rtChunk.onBeforeWorldLoad();
            rtChunk.onWorldLoad(worldA);
            check(rtChunk.chunkIngestRingIfAllocated() == null, "onBeforeWorldLoad/onWorldLoad do not lazily allocate chunkIngestRing");

            final OffHeapRegion ring = rtChunk.initChunkIngestRing(2048L);
            final long ringAddr = ring.address();
            check(ringAddr != 0L, "chunkIngestRing has non-zero mock address");
            checkEq(ringAddr, rtChunk.hostFrame().loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR),
                "HF_MAIN_CHUNK_BUF_ADDR published");

            for (int i = 0; i < 17; i++) {
                check(ChunkIngestBridge.writeUniform(ring, 0, i, 0, 0, i + 1, false, 1, 15, 0, null, null, null),
                    "write world-A record " + i);
            }
            ChunkIngestBridge.SectionRecord rec = ChunkIngestBridge.SectionRecord.preallocated();
            for (int i = 0; i < 16; i++) {
                check(rtChunk.readChunkSection(rec), "drain world-A batch record " + i);
                checkEq(i, rec.sx, "world-A record sx " + i);
            }
            final long headAfterA = ChunkIngestBridge.head(ring);
            check(headAfterA > ChunkIngestBridge.tail(ring), "17th world-A record remains unread before switch");

            // Discard runs BEFORE world B begins loading spawn chunks.
            rtChunk.onBeforeWorldLoad();
            check(ChunkIngestBridge.isEmpty(ring), "17th world-A record discarded by onBeforeWorldLoad");
            checkEq(headAfterA, ChunkIngestBridge.head(ring), "onBeforeWorldLoad preserves monotonic producer head");
            checkEq(headAfterA, ChunkIngestBridge.tail(ring), "onBeforeWorldLoad advances tail to published head");
            checkEq(ringAddr, rtChunk.hostFrame().loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR),
                "HF_MAIN_CHUNK_BUF_ADDR restored after onBeforeWorldLoad");

            // Spawn chunk published during loadLevel (before onWorldLoad returns) MUST survive!
            check(ChunkIngestBridge.writeUniform(ring, 0, 77, 0, 5, 1, false, 9, 15, 0, null, null, null),
                "write world-B spawn chunk during loadLevel");
            final long[] addrAtHook = new long[1];
            final boolean[] emptyAtHook = new boolean[1];
            mbChunk.onDispatch = new Runnable() {
                @Override
                public void run() {
                    addrAtHook[0] = rtChunk.hostFrame().loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR);
                    emptyAtHook[0] = ChunkIngestBridge.isEmpty(ring);
                }
            };
            rtChunk.onWorldLoad(worldB);
            mbChunk.onDispatch = null;
            checkEq(0L, addrAtHook[0], "HF_MAIN_CHUNK_BUF_ADDR hidden during HOOK_WORLD_LOAD to protect spawn chunks");
            check(!emptyAtHook[0], "spawn chunk remains unread when HOOK_WORLD_LOAD dispatches");
            checkEq(ringAddr, rtChunk.hostFrame().loadLongAcquire(HostAbi.HF_MAIN_CHUNK_BUF_ADDR),
                "HF_MAIN_CHUNK_BUF_ADDR restored after onWorldLoad");
            check(rtChunk.readChunkSection(rec), "world-B spawn chunk survives onWorldLoad completion");
            checkEq(77, rec.sx, "world-B spawn chunk sx=77");

            // World-B record in the same dimension survives per-dimension onWorldUnload.
            check(ChunkIngestBridge.writeUniform(ring, 0, 99, 1, -2, 1, false, 7, 15, 0, null, null, null),
                "write world-B record");
            rtChunk.onWorldUnload();
            check(rtChunk.readChunkSection(rec), "world-B record survives per-dimension onWorldUnload");
            checkEq(99, rec.sx, "world-B record sx=99");

            // Wrap-around unread record discarded cleanly by onBeforeWorldLoad before same-dir onWorldLoad.
            for (int i = 0; i < 80; i++) {
                check(ChunkIngestBridge.writeUniform(ring, 0, 200 + i, 0, 0, i + 1, false, 2, 15, 0, null, null, null),
                    "wrap write " + i);
                if (i < 79) {
                    check(rtChunk.readChunkSection(rec), "wrap read " + i);
                }
            }
            long headWrap = ChunkIngestBridge.head(ring);
            check(headWrap > 2048L, "ring cursor wrapped past capacity");
            rtChunk.onBeforeWorldLoad();
            rtChunk.onWorldLoad(worldB);
            checkEq(headWrap, ChunkIngestBridge.tail(ring), "onBeforeWorldLoad advances wrapped tail to head");
            check(!rtChunk.readChunkSection(rec), "wrapped unread record discarded");

            // onServerStop and onDisconnect discard unread records without resetting head.
            check(ChunkIngestBridge.writeUniform(ring, 0, 301, 0, 0, 1, false, 3, 15, 0, null, null, null),
                "write before onServerStop");
            long headStop = ChunkIngestBridge.head(ring);
            rtChunk.onServerStop();
            checkEq(headStop, ChunkIngestBridge.tail(ring), "onServerStop advances tail to head");
            check(!rtChunk.readChunkSection(rec), "onServerStop discards unread record");

            check(ChunkIngestBridge.writeUniform(ring, 0, 302, 0, 0, 1, false, 4, 15, 0, null, null, null),
                "write before onDisconnect");
            long headDisc = ChunkIngestBridge.head(ring);
            rtChunk.onDisconnect();
            checkEq(headDisc, ChunkIngestBridge.tail(ring), "onDisconnect advances tail to head");
            check(!rtChunk.readChunkSection(rec), "onDisconnect discards unread record");

            // Active HOOK_FRAME_BEGIN drain serialized with onServerStop via chunkIngestConsumerLock:
            // draining 16 of 17 records must NOT overwrite the discard's TAIL with record 16's tail.
            for (int i = 0; i < 17; i++) {
                check(ChunkIngestBridge.writeUniform(ring, 0, 500 + i, 0, 0, i + 1, false, 1, 15, 0, null, null, null),
                    "write race record " + i);
            }
            final CountDownLatch drainEntered = new CountDownLatch(1);
            final CountDownLatch allowDrainFinish = new CountDownLatch(1);
            final CountDownLatch stopFinished = new CountDownLatch(1);
            final AtomicReference<Throwable> workerErr = new AtomicReference<Throwable>();
            mbChunk.onDispatch = new Runnable() {
                @Override
                public void run() {
                    long localTail = ring.loadLongAcquire(ChunkIngestBridge.RING_OFF_TAIL);
                    drainEntered.countDown();
                    try {
                        allowDrainFinish.await(5L, TimeUnit.SECONDS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                    // Simulate native 16-record drain writing its own local tail (leaving record 17 unread).
                    ChunkIngestBridge.SectionRecord tmpRec = ChunkIngestBridge.SectionRecord.preallocated();
                    for (int k = 0; k < 16; k++) {
                        ChunkIngestBridge.readSection(ring, tmpRec);
                        localTail = ring.loadLongAcquire(ChunkIngestBridge.RING_OFF_TAIL);
                        ring.storeLongRelease(ChunkIngestBridge.RING_OFF_TAIL, localTail);
                    }
                }
            };
            Thread drainThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        rtChunk.onFrameBegin(null);
                    } catch (Throwable t) {
                        workerErr.set(t);
                    }
                }
            }, "test-chunk-drain");
            drainThread.start();
            check(drainEntered.await(5L, TimeUnit.SECONDS), "frame drain entered HOOK_FRAME_BEGIN");
            Thread stopThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        rtChunk.onServerStop();
                    } catch (Throwable t) {
                        workerErr.compareAndSet(null, t);
                    } finally {
                        stopFinished.countDown();
                    }
                }
            }, "test-chunk-stop");
            stopThread.start();
            // onServerStop must block until HOOK_FRAME_BEGIN releases chunkIngestConsumerLock.
            check(!stopFinished.await(120L, TimeUnit.MILLISECONDS),
                "onServerStop waits while HOOK_FRAME_BEGIN holds chunkIngestConsumerLock");
            allowDrainFinish.countDown();
            drainThread.join(5000L);
            check(stopFinished.await(5L, TimeUnit.SECONDS), "onServerStop completed after frame drain");
            mbChunk.onDispatch = null;
            check(workerErr.get() == null, "no worker error in chunk drain/stop race: " + workerErr.get());
            check(ChunkIngestBridge.isEmpty(ring), "17th record stays discarded after serialized drain + stop");
            check(!rtChunk.readChunkSection(rec), "readChunkSection returns false after serialized drain + stop");

            // World-C still accepts records after repeated world boundaries.
            rtChunk.onBeforeWorldLoad();
            rtChunk.onWorldLoad(worldC);
            check(ChunkIngestBridge.writeUniform(ring, 0, 400, 2, 3, 1, false, 5, 15, 0, null, null, null),
                "write world-C record");
            check(rtChunk.readChunkSection(rec), "read world-C record");
            checkEq(400, rec.sx, "world-C record sx=400");
        } finally {
            rtChunk.shutdown();
        }
    }

    private static void testShaderPackMetaRemotePayloadAndDestroyDropGuard(Path tmp) throws Exception {
        // 1. Additive HostAbi query constants preserve ABI_SCHEMA_HASH.
        checkEq(0xDDF946659267068CL, HostAbi.ABI_SCHEMA_HASH, "ABI_SCHEMA_HASH unchanged");
        checkEq(16L, HostAbi.QUERY_SHADER_PACK_META, "QUERY_SHADER_PACK_META == 16");
        checkEq(17L, HostAbi.QUERY_SHADER_BLOCK_ENTITY_LUT, "QUERY_SHADER_BLOCK_ENTITY_LUT == 17");
        checkEq(16, HostAbi.SHADER_PACK_META_BYTES, "SHADER_PACK_META_BYTES == 16");

        // 2. Shader pack meta polling and caching (waterId, lavaId, epoch, ruleCount).
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_NET_S2C | HostAbi.HOOK_NET_C2S;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("meta-net-drops"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt.init(1L);
            checkEq(0, rt.packWaterEntityId(), "initial packWaterEntityId == 0");
            checkEq(0, rt.blockMapEpoch(), "initial blockMapEpoch == 0");
            check(!rt.pollShaderPackMeta(), "pollShaderPackMeta returns false when backend returns 0");

            byte[] meta = new byte[HostAbi.SHADER_PACK_META_BYTES];
            Xxh64.putLe32(meta, 0, 32000);
            Xxh64.putLe32(meta, 4, 10068);
            Xxh64.putLe32(meta, 8, 7);
            Xxh64.putLe32(meta, 12, 412);
            b.shaderPackMetaResponse = meta;
            check(rt.pollShaderPackMeta(), "pollShaderPackMeta succeeds with 16 B payload");
            checkEq(32000, rt.packWaterEntityId(), "packWaterEntityId == 32000");
            checkEq(32000, rt.gbufferBridge().getPackWaterEntityId(), "gbufferBridge packWaterEntityId == 32000");
            checkEq(10068, rt.packLavaEntityId(), "packLavaEntityId == 10068");
            checkEq(7, rt.blockMapEpoch(), "blockMapEpoch == 7");
            checkEq(412, rt.packBlockRuleCount(), "packBlockRuleCount == 412");

            // Negative values clamp to 0; setters update fields cleanly.
            Xxh64.putLe32(meta, 0, -5);
            Xxh64.putLe32(meta, 4, -1);
            Xxh64.putLe32(meta, 8, 8);
            Xxh64.putLe32(meta, 12, -9);
            check(rt.pollShaderPackMeta(), "pollShaderPackMeta clamps negative IDs");
            checkEq(0, rt.packWaterEntityId(), "negative waterId clamped to 0");
            checkEq(0, rt.gbufferBridge().getPackWaterEntityId(), "gbufferBridge negative waterId clamped to 0");
            checkEq(0, rt.packLavaEntityId(), "negative lavaId clamped to 0");
            checkEq(8, rt.blockMapEpoch(), "blockMapEpoch == 8");
            checkEq(0, rt.packBlockRuleCount(), "negative ruleCount clamped to 0");

            rt.setPackWaterEntityId(20000);
            rt.setBlockMapEpoch(12);
            checkEq(20000, rt.packWaterEntityId(), "setPackWaterEntityId applied");
            checkEq(20000, rt.gbufferBridge().getPackWaterEntityId(), "gbufferBridge setPackWaterEntityId applied");
            checkEq(12, rt.blockMapEpoch(), "setBlockMapEpoch applied");

            // Bad length warns and clears.
            b.shaderPackMetaResponse = new byte[5];
            check(!rt.pollShaderPackMeta(), "pollShaderPackMeta rejects 5 B payload");
            checkEq(0, rt.packWaterEntityId(), "bad length clears packWaterEntityId");
            checkEq(0, rt.gbufferBridge().getPackWaterEntityId(), "gbufferBridge bad length clears packWaterEntityId");
            checkEq(0, rt.blockMapEpoch(), "bad length clears blockMapEpoch");

            // 3. Registered net channels & MAX_CHANNELS cap.
            check(rt.isNetChannelAllowed(HostNetPayloadBridge.CHANNEL_MARROW_RAW), "marrow:raw always allowed");
            check(rt.isNetChannelAllowed(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL), "JEI transfer allowed");
            check(!rt.isNetChannelAllowed("demo:unregistered"), "unregistered channel denied");
            check(!rt.registerNetChannel("BAD CHANNEL!"), "invalid channel name rejected");
            check(rt.registerNetChannel("demo:sync"), "valid channel registered");
            check(rt.isNetChannelAllowed("demo:sync"), "registered channel allowed");
            check(rt.snapshotRegisteredNetChannels().contains("demo:sync"), "snapshot includes demo:sync");
            check(rt.registerNetChannel("demo:sync"), "duplicate register is idempotent");

            // 4. decodeAndEnqueueRemotePayload: C2S overrides spoofed peerId, S2C notifies client tick.
            long customHash = Xxh64.hash("ember:conduit");
            byte[] c2sBody = new byte[] { 10, 20, 30, 40 };
            byte[] c2sFrame = HostCoreRuntime.encodeMarrowRawFrame(customHash, 9999, c2sBody);
            check(rt.decodeAndEnqueueRemotePayload(false, 42L, HostCoreRuntime.CHANNEL_MARROW_RAW, c2sFrame),
                "C2S marrow:raw decoded");
            long[] metaOut = new long[3];
            byte[] poppedC2s = rt.popAnyPacketArena(false, metaOut);
            check(Arrays.equals(c2sBody, poppedC2s), "C2S body preserved");
            checkEq(42L, metaOut[0], "C2S authoritative sender overrides spoofed wire peer 9999");
            checkEq(customHash, metaOut[2], "C2S channel hash preserved");

            byte[] s2cBody = new byte[] { 7, 8, 9 };
            byte[] s2cFrame = HostCoreRuntime.encodeMarrowRawFrame(customHash, 0, s2cBody);
            b.dispatchedHooks.clear();
            check(rt.decodeAndEnqueueRemotePayload(true, 0L, HostCoreRuntime.CHANNEL_MARROW_RAW, s2cFrame),
                "S2C marrow:raw decoded");
            rt.onClientTick(null, HostAbi.MC_1_21_1);
            check(b.dispatchedHooks.contains(Long.valueOf(HostAbi.HOOK_NET_S2C)),
                "S2C decode triggers HOOK_NET_S2C on next client tick");
            byte[] poppedS2c = rt.popNetS2c("ember:conduit");
            check(Arrays.equals(s2cBody, poppedS2c), "S2C body preserved");

            // Direct registered channel and malformed rejection.
            byte[] directBody = new byte[] { 1, 2 };
            check(rt.decodeAndEnqueueRemotePayload(false, 55L, "demo:sync", directBody),
                "direct registered channel accepted");
            check(Arrays.equals(directBody, rt.popAnyPacketArena(false, metaOut)), "direct body preserved");
            checkEq(55L, metaOut[0], "direct C2S authoritative sender == 55");
            checkEq(Xxh64.hash("demo:sync"), metaOut[2], "direct channel hash matches");
            check(!rt.decodeAndEnqueueRemotePayload(false, 55L, "demo:unregistered", directBody),
                "unregistered direct channel rejected");
            check(!rt.decodeAndEnqueueRemotePayload(false, 55L, HostCoreRuntime.CHANNEL_MARROW_RAW, new byte[15]),
                "truncated marrow:raw (<16 B) rejected");
            byte[] badLenFrame = HostCoreRuntime.encodeMarrowRawFrame(customHash, 0, new byte[] { 1, 2, 3 });
            Xxh64.putLe32(badLenFrame, 12, 99);
            check(!rt.decodeAndEnqueueRemotePayload(false, 55L, HostCoreRuntime.CHANNEL_MARROW_RAW, badLenFrame),
                "mismatched marrow:raw bodyLen rejected");

            // 5. DestroyDropGuard: scoped (level, pos64), one-shot, nesting, overflow, thread isolation, tick reset.
            final Object lvlA = new Object();
            final Object lvlB = new Object();
            final long pos1 = WorldEventGate.packBlockPos(1, 64, 2);
            final long pos2 = WorldEventGate.packBlockPos(2, 64, 2);
            check(!rt.shouldSuppressPlayerDestroyDrops(lvlA, pos1), "empty guard returns false");
            check(!rt.shouldSuppressPlayerDestroyDrops(null, pos1), "null level returns false");
            rt.enterPlayerDestroyScope(lvlA, pos1, true);
            check(!rt.shouldSuppressPlayerDestroyDrops(lvlB, pos1), "wrong level not suppressed");
            check(!rt.shouldSuppressPlayerDestroyDrops(lvlA, pos2), "wrong pos not suppressed");
            final boolean[] otherThread = new boolean[1];
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    otherThread[0] = rt.shouldSuppressPlayerDestroyDrops(lvlA, pos1);
                }
            });
            t.start();
            t.join(5000L);
            check(!otherThread[0], "guard is thread-local");
            // Inner false masks outer true for same (level, pos).
            rt.enterPlayerDestroyScope(lvlA, pos1, false);
            check(!rt.shouldSuppressPlayerDestroyDrops(lvlA, pos1), "inner false masks outer true");
            rt.exitPlayerDestroyScope();
            check(rt.shouldSuppressPlayerDestroyDrops(lvlA, pos1), "outer true matches once");
            check(!rt.shouldSuppressPlayerDestroyDrops(lvlA, pos1), "second check returns false (one-shot)");
            rt.exitPlayerDestroyScope();
            rt.exitPlayerDestroyScope(); // extra pop is safe no-op

            // Overflow beyond MAX_DEPTH (8) preserves outer frame when inner frames pop.
            rt.enterPlayerDestroyScope(lvlA, pos1, true);
            for (int i = 0; i < 12; i++) {
                rt.enterPlayerDestroyScope(lvlA, pos2, false);
            }
            for (int i = 0; i < 12; i++) {
                rt.exitPlayerDestroyScope();
            }
            check(rt.shouldSuppressPlayerDestroyDrops(lvlA, pos1), "outer frame preserved after overflow pops");
            rt.exitPlayerDestroyScope();

            // Tick boundary clears leaked frame.
            rt.enterPlayerDestroyScope(lvlA, pos1, true);
            rt.onServerTick(null);
            check(!rt.shouldSuppressPlayerDestroyDrops(lvlA, pos1), "onServerTick clears leaked destroy scope");
        } finally {
            rt.shutdown();
        }
    }
    private static byte[] encodeStorageTransferPayload(
        int dim, int x, int y, int z, int face, int modeFlags, int metaId, long delta, String itemId
    ) {
        byte[] idBytes = itemId.getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[VanillaPortBusBridge.CMD_STORAGE_TRANSFER_HEADER_BYTES + idBytes.length];
        Xxh64.putLe32(out, 0, dim);
        Xxh64.putLe32(out, 4, x);
        Xxh64.putLe32(out, 8, y);
        Xxh64.putLe32(out, 12, z);
        out[16] = (byte) face;
        out[17] = (byte) modeFlags;
        out[18] = (byte) (idBytes.length & 0xFF);
        out[19] = (byte) ((idBytes.length >>> 8) & 0xFF);
        Xxh64.putLe32(out, 20, metaId);
        Xxh64.putLe32(out, 24, (int) delta);
        Xxh64.putLe32(out, 28, (int) (delta >>> 32));
        System.arraycopy(idBytes, 0, out, VanillaPortBusBridge.CMD_STORAGE_TRANSFER_HEADER_BYTES, idBytes.length);
        return out;
    }

    private static void testWaterEntitySyncClientTickPollGuardAndBatchMetaPoison(Path tmp) throws Exception {
        // 1. Shader state sync forwards packWaterEntityId to gbufferBridge and clears on rc <= 0 / disable.
        MockBackend bShader = new MockBackend();
        HostCoreRuntime rtShader = new HostCoreRuntime(
            bShader, tmp.resolve("water-sync"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtShader.setGbufferGlCallbacksForTest(new StubGl());
            rtShader.init(0x1234L);
            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 66;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 67;
            byte[] gbufState = new byte[NativeShaderBridge.SHADER_STATE_BYTES];
            NativeShaderBridge.ShaderState.encode(
                true, HostAbi.SHADER_STATE_FLAG_GBUFFERS, 1024, 12, 0, 0, progs, gbufState, 0);
            bShader.shaderStateResponse = gbufState;

            byte[] meta = new byte[HostAbi.SHADER_PACK_META_BYTES];
            Xxh64.putLe32(meta, 0, 40000);
            Xxh64.putLe32(meta, 8, 3);
            bShader.shaderPackMetaResponse = meta;

            rtShader.onFrameBegin(null);
            rtShader.onShaderFrameBegin(rtShader.hostFrame().address());
            checkEq(40000, rtShader.packWaterEntityId(), "runtime packWaterEntityId synced to 40000");
            checkEq(40000, rtShader.gbufferBridge().getPackWaterEntityId(), "gbufferBridge packWaterEntityId synced to 40000");
            rtShader.onShaderFrameEnd();

            bShader.shaderPackMetaResponse = null;
            check(!rtShader.pollShaderPackMeta(), "pollShaderPackMeta returns false when cleared");
            checkEq(0, rtShader.gbufferBridge().getPackWaterEntityId(), "gbufferBridge packWaterEntityId cleared on rc=0");

            Xxh64.putLe32(meta, 0, 32000);
            bShader.shaderPackMetaResponse = meta;
            check(rtShader.pollShaderPackMeta(), "pollShaderPackMeta restores 32000");
            checkEq(32000, rtShader.gbufferBridge().getPackWaterEntityId(), "gbufferBridge packWaterEntityId is 32000");

            rtShader.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0, 0);
            checkEq(0, rtShader.packWaterEntityId(), "disable clears runtime packWaterEntityId");
            checkEq(0, rtShader.gbufferBridge().getPackWaterEntityId(), "disable clears gbufferBridge packWaterEntityId");
        } finally {
            rtShader.shutdown();
        }

        // 2. shouldPollControlOnClientTick avoids mid-frame >500 ms polls on visible framebuffers.
        checkEq(500_000_000L, HostCoreRuntime.HUD_POLL_FALLBACK_NANOS, "HUD_POLL_FALLBACK_NANOS stays 500 ms");
        checkEq(5_000_000_000L, HostCoreRuntime.HUD_POLL_ACTIVE_FALLBACK_NANOS, "HUD_POLL_ACTIVE_FALLBACK_NANOS is 5 s");
        MockBackend b21 = new MockBackend();
        b21.hooksMask = HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_HUD_2D | HostAbi.HOOK_FRAME_BEGIN;
        HostCoreRuntime rt21 = new HostCoreRuntime(b21, tmp.resolve("tick-21"), HostAbi.MC_1_21_1, true, true, false);
        try {
            rt21.init();
            check(rt21.shouldPollControlOnClientTick(System.nanoTime()), "pre-HUD tick polls control");
            rt21.onClientTick();
            checkEq(1, b21.pollControlCalls.get(), "pre-HUD onClientTick calls pollControl");

            rt21.onResize(null, 1280, 720);
            rt21.onHud2d(0.5f);
            long t0 = rt21.lastHudPollNanos();
            check(!rt21.shouldPollControlOnClientTick(t0 + 100_000_000L), "100 ms after HUD skips poll");
            check(!rt21.shouldPollControlOnClientTick(t0 + 500_000_000L), "500 ms exact boundary skips poll");
            check(!rt21.shouldPollControlOnClientTick(t0 + 600_000_000L), "600 ms slow frame on 1280x720 skips poll");
            check(!rt21.shouldPollControlOnClientTick(t0 + 4_999_000_000L), "4.999 s on 1280x720 still skips poll");
            check(rt21.shouldPollControlOnClientTick(t0 + 5_000_000_001L), ">5 s HUD silence falls back to poll");

            // End-to-end onClientTick mid-frame with 600 ms elapsed skips pollControl.
            rt21.onFrameBegin(null);
            rt21.setLastHudPollNanosForTest(System.nanoTime() - 600_000_000L);
            rt21.onClientTick();
            checkEq(1, b21.pollControlCalls.get(), "mid-frame onClientTick after 600 ms does not pollControl");

            // End-to-end onClientTick after >5 s silence falls back to pollControl.
            rt21.setLastHudPollNanosForTest(System.nanoTime() - 5_100_000_000L);
            rt21.onClientTick();
            checkEq(2, b21.pollControlCalls.get(), "onClientTick after >5 s silence falls back to pollControl");
            rt21.onFrameEnd(null);

            // Minimized via onResize(0, 0) falls back at >500 ms even though HF_FB_WIDTH kept 1280.
            rt21.onHud2d(0.5f);
            long t1 = rt21.lastHudPollNanos();
            rt21.onResize(null, 0, 0);
            check(rt21.shouldPollControlOnClientTick(t1 + 600_000_000L), "minimized 0x0 falls back after 500 ms");
            rt21.onResize(null, 1280, 720);
            check(!rt21.shouldPollControlOnClientTick(t1 + 600_000_000L), "restored 1280x720 suppresses 600 ms poll");

            // Zero-sized hostFrame without onResize falls back at >500 ms.
            rt21.hostFrame().putInt(HostAbi.HF_FB_WIDTH, 0);
            check(rt21.shouldPollControlOnClientTick(t1 + 600_000_000L), "zero HF_FB_WIDTH falls back after 500 ms");
        } finally {
            rt21.shutdown();
        }

        // Dedicated server always polls; 1.7.10 stays suppressed after onHud2d even past 5 s.
        MockBackend bSrv = new MockBackend();
        bSrv.hooksMask = HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_HUD_2D;
        HostCoreRuntime rtSrv = new HostCoreRuntime(bSrv, tmp.resolve("tick-srv"), HostAbi.MC_1_21_1, true, true, true);
        MockBackend b17 = new MockBackend();
        b17.hooksMask = HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_HUD_2D;
        HostCoreRuntime rt17 = new HostCoreRuntime(b17, tmp.resolve("tick-17"), HostAbi.MC_1_7_10, true, true, false);
        try {
            rtSrv.init();
            rtSrv.onResize(null, 1280, 720);
            rtSrv.onHud2d(0.5f);
            check(rtSrv.shouldPollControlOnClientTick(rtSrv.lastHudPollNanos()), "dedicated server always polls");

            rt17.init();
            rt17.onHud2d(0.5f);
            check(!rt17.shouldPollControlOnClientTick(rt17.lastHudPollNanos() + 10_000_000_000L),
                "1.7.10 stays suppressed past 5 s once hudActive");
        } finally {
            rtSrv.shutdown();
            rt17.shutdown();
        }

        // 3. Batch-scoped fail-closed meta_id poisoning in drainServerCommands().
        MockBackend bCmd = new MockBackend();
        HostCoreRuntime rtCmd = new HostCoreRuntime(bCmd, tmp.resolve("meta-poison"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtCmd.init(0L);
            long playerId = 77L;
            check(rtCmd.playerInvSync().registerPlayer(playerId), "register player 77");
            long itemHash = Xxh64.hash("minecraft:diamond_sword");
            long posBad1 = WorldEventGate.packBlockPos(1, 64, 1);
            long posBad2 = WorldEventGate.packBlockPos(2, 64, 2);
            long posGood = WorldEventGate.packBlockPos(3, 64, 3);
            long posEmpty = WorldEventGate.packBlockPos(4, 64, 4);

            int metaA = 0x80000101;
            int metaGood = 0x80000202;
            byte[] canonA = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present(
                    ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(1))));
            byte[] canonB = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present(
                    ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(2))));
            byte[] canonGood = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present(
                    ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(3))));
            check(rtCmd.componentBridge().insertWithId(metaA, canonA, 0, canonA.length), "pin metaA -> canonA");
            check(rtCmd.componentBridge().insertWithId(metaGood, canonGood, 0, canonGood.length), "pin metaGood");

            final List<PlayerInvSync.ValidatedCommand> invApplied = new ArrayList<PlayerInvSync.ValidatedCommand>();
            final List<Integer> forwardedOpcodes = new ArrayList<Integer>();
            final List<Integer> forwardedMetaIds = new ArrayList<Integer>();
            rtCmd.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
                @Override
                public boolean onApplyInventoryCommand(PlayerInvSync.ValidatedCommand command) {
                    invApplied.add(command);
                    return true;
                }
                @Override
                public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                    forwardedOpcodes.add(Integer.valueOf(opcode));
                    if (opcode == HostAbi.CMD_DROP_ITEMS && length >= HostWorldActions.CMD_DROP_ITEMS_HEADER_BYTES + 16) {
                        forwardedMetaIds.add(Integer.valueOf(HostWorldActions.unpackMetaId(Xxh64.le64(payload, offset + 16))));
                    } else if (opcode == HostAbi.CMD_STORAGE_TRANSFER && length >= VanillaPortBusBridge.CMD_STORAGE_TRANSFER_HEADER_BYTES) {
                        forwardedMetaIds.add(Integer.valueOf(Xxh64.le32(payload, offset + 20)));
                    }
                    return true;
                }
            });

            // Batch 1: conflicting CMD_COMPONENT_INTERN(metaA, canonB), followed by idempotent re-intern (must stay poisoned).
            byte[] conflict = HostCoreRuntime.encodeComponentInternPayload(metaA, 0, canonB);
            byte[] reintern = HostCoreRuntime.encodeComponentInternPayload(metaA, 0, canonA);
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_COMPONENT_INTERN, 0, conflict, 0, conflict.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_COMPONENT_INTERN, 0, reintern, 0, reintern.length));

            byte[] slotBad = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, itemHash, playerId, metaA);
            byte[] carryBad = PlayerInvSync.encodeSetCarriedCmd(1, metaA, itemHash, playerId);
            byte[] dropItemBad = PlayerInvSync.encodeDropItemCmd(1, metaA, itemHash, playerId);
            byte[] dropItemsMixed = HostWorldActions.encodeDropItems(
                0, 0, 1, 64, 1,
                new long[] { HostWorldActions.packItemKey(itemHash, metaGood), HostWorldActions.packItemKey(itemHash, metaA) },
                new long[] { 1L, 1L });
            byte[] portBadFilled = HostCoreRuntime.encodePortMirrorSyncPayload(
                0, PortMirrorContainer.FACE_UP, PortMirrorContainer.PORT_KIND_ITEM, posBad1, 1L,
                new PortMirrorContainer.Slot[] {
                    PortMirrorContainer.Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, itemHash, 4L, 64L, metaA)
                });
            byte[] portBadFiltered = HostCoreRuntime.encodePortMirrorSyncPayload(
                0, PortMirrorContainer.FACE_UP, PortMirrorContainer.PORT_KIND_ITEM, posBad2, 1L,
                new PortMirrorContainer.Slot[] {
                    new PortMirrorContainer.Slot(0, PortMirrorContainer.PORT_KIND_ITEM, PortMirrorContainer.PORT_DIR_BOTH,
                        PortMirrorContainer.PORT_SLOT_FILTERED, itemHash, 0L, 64L, metaA, 0)
                });
            byte[] portEmptyUnfiltered = HostCoreRuntime.encodePortMirrorSyncPayload(
                0, PortMirrorContainer.FACE_UP, PortMirrorContainer.PORT_KIND_ITEM, posEmpty, 1L,
                new PortMirrorContainer.Slot[] {
                    new PortMirrorContainer.Slot(0, PortMirrorContainer.PORT_KIND_ITEM, PortMirrorContainer.PORT_DIR_BOTH,
                        0, itemHash, 0L, 64L, metaA, 0)
                });
            byte[] xferBad = encodeStorageTransferPayload(0, 1, 64, 1, 0, 0, metaA, 5L, "minecraft:diamond_sword");

            byte[] slotGood = PlayerInvSync.encodeSetPlayerSlotCmd(1, 1, itemHash, playerId, metaGood);
            byte[] slotPlain = PlayerInvSync.encodeSetPlayerSlotCmd(2, 1, itemHash, playerId, 0);
            byte[] dropItemsGood = HostWorldActions.encodeDropItems(
                0, 0, 3, 64, 3, HostWorldActions.packItemKey(itemHash, metaGood), 2L);
            byte[] xferGood = encodeStorageTransferPayload(0, 3, 64, 3, 0, 0, metaGood, 3L, "minecraft:diamond_sword");
            byte[] portGood = HostCoreRuntime.encodePortMirrorSyncPayload(
                0, PortMirrorContainer.FACE_UP, PortMirrorContainer.PORT_KIND_ITEM, posGood, 1L,
                new PortMirrorContainer.Slot[] {
                    PortMirrorContainer.Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, itemHash, 2L, 64L, metaGood)
                });

            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slotBad, 0, slotBad.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_CARRIED, 0, carryBad, 0, carryBad.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_DROP_ITEM, 0, dropItemBad, 0, dropItemBad.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_DROP_ITEMS, 0, dropItemsMixed, 0, dropItemsMixed.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PORT_MIRROR_SYNC, 0, portBadFilled, 0, portBadFilled.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PORT_MIRROR_SYNC, 0, portBadFiltered, 0, portBadFiltered.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PORT_MIRROR_SYNC, 0, portEmptyUnfiltered, 0, portEmptyUnfiltered.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_STORAGE_TRANSFER, 0, xferBad, 0, xferBad.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slotGood, 0, slotGood.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slotPlain, 0, slotPlain.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_DROP_ITEMS, 0, dropItemsGood, 0, dropItemsGood.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_STORAGE_TRANSFER, 0, xferGood, 0, xferGood.length));
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_PORT_MIRROR_SYNC, 0, portGood, 0, portGood.length));

            rtCmd.drainServerCommands();
            check(rtCmd.playerInvSync().getSlot(playerId, 0).isEmpty(), "poisoned CMD_SET_PLAYER_SLOT rejected");
            check(rtCmd.playerInvSync().getCarried(playerId).isEmpty(), "poisoned CMD_SET_CARRIED rejected");
            checkEq(metaGood, rtCmd.playerInvSync().getSlot(playerId, 1).metaId(), "unrelated metaGood slot accepted");
            checkEq(0, rtCmd.playerInvSync().getSlot(playerId, 2).metaId(), "plain meta=0 slot accepted");
            checkEq(1, rtCmd.playerInvSync().getSlot(playerId, 2).count(), "plain meta=0 slot populated");
            checkEq(2, invApplied.size(), "only 2 unrelated inventory commands accepted (drop/slot/carry for metaA rejected)");
            checkEq(2, forwardedOpcodes.size(), "only good CMD_DROP_ITEMS and CMD_STORAGE_TRANSFER forwarded");
            checkEq(HostAbi.CMD_DROP_ITEMS, forwardedOpcodes.get(0).intValue(), "forwarded good CMD_DROP_ITEMS");
            checkEq(HostAbi.CMD_STORAGE_TRANSFER, forwardedOpcodes.get(1).intValue(), "forwarded good CMD_STORAGE_TRANSFER");
            checkEq(metaGood, forwardedMetaIds.get(0).intValue(), "forwarded drop carried metaGood");
            checkEq(metaGood, forwardedMetaIds.get(1).intValue(), "forwarded transfer carried metaGood");
            check(rtCmd.portStore().getPort(0, 1, 64, 1, PortMirrorContainer.FACE_UP) == null, "poisoned filled port sync rejected");
            check(rtCmd.portStore().getPort(0, 2, 64, 2, PortMirrorContainer.FACE_UP) == null, "poisoned filtered port sync rejected");
            check(rtCmd.portStore().getPort(0, 4, 64, 4, PortMirrorContainer.FACE_UP) != null, "empty unfiltered port sync allowed");
            check(rtCmd.portStore().getPort(0, 3, 64, 3, PortMirrorContainer.FACE_UP) != null, "unrelated metaGood port sync allowed");
            check(hasDiag(rtCmd.diagnostics(), HostDiagRing.Severity.WARN, "CMD_INV_REJECTED"), "diag CMD_INV_REJECTED emitted");
            check(hasDiag(rtCmd.diagnostics(), HostDiagRing.Severity.WARN, "CMD_DROP_POISONED_META"), "diag CMD_DROP_POISONED_META emitted");
            check(hasDiag(rtCmd.diagnostics(), HostDiagRing.Severity.WARN, "CMD_PORT_MIRROR_POISONED_META"), "diag CMD_PORT_MIRROR_POISONED_META emitted");
            check(hasDiag(rtCmd.diagnostics(), HostDiagRing.Severity.WARN, "CMD_STORAGE_TRANSFER_POISONED_META"), "diag CMD_STORAGE_TRANSFER_POISONED_META emitted");
            check(!rtCmd.isMetaIdPoisonedInBatch(metaA), "poison cleared after drainServerCommands returns");

            // Batch 2: next batch accepts metaA cleanly.
            invApplied.clear();
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slotBad, 0, slotBad.length));
            rtCmd.drainServerCommands();
            checkEq(metaA, rtCmd.playerInvSync().getSlot(playerId, 0).metaId(), "next batch accepts previously poisoned metaA");
            checkEq(1, invApplied.size(), "next batch applied metaA slot");

            // Batch 3: bad codecFlags, bad hash, and 8-byte short payload each poison only metaA.
            byte[] badFlags = HostCoreRuntime.encodeComponentInternPayload(metaA, 1, canonA);
            byte[] badHash = HostCoreRuntime.encodeComponentInternPayload(metaA, 0, canonA);
            badHash[8] ^= 0x55;
            byte[] short8 = new byte[8];
            Xxh64.putLe32(short8, 0, metaA);
            byte[][] singleMetaFailures = new byte[][] { badFlags, badHash, short8 };
            for (int i = 0; i < singleMetaFailures.length; i++) {
                invApplied.clear();
                byte[] fail = singleMetaFailures[i];
                byte[] slotA = PlayerInvSync.encodeSetPlayerSlotCmd(3 + i, 1, itemHash, playerId, metaA);
                byte[] slotG = PlayerInvSync.encodeSetPlayerSlotCmd(6 + i, 1, itemHash, playerId, metaGood);
                rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_COMPONENT_INTERN, 0, fail, 0, fail.length));
                rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slotA, 0, slotA.length));
                rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slotG, 0, slotG.length));
                rtCmd.drainServerCommands();
                check(rtCmd.playerInvSync().getSlot(playerId, 3 + i).isEmpty(), "failure case " + i + " poisons metaA");
                checkEq(metaGood, rtCmd.playerInvSync().getSlot(playerId, 6 + i).metaId(), "failure case " + i + " allows metaGood");
                checkEq(1, invApplied.size(), "failure case " + i + " applies only metaGood");
            }

            // Batch 4: <4 B CMD_COMPONENT_INTERN taints all non-zero metaIds in batch, leaving meta=0 and clears allowed.
            byte[] trunc2 = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_COMPONENT_INTERN, 0, new byte[] { 1, 2 }, 0, 2);
            byte[] declaredFull = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_COMPONENT_INTERN, 0, canonA, 0, canonA.length);
            byte[] overrun2 = Arrays.copyOf(declaredFull, (int) HostAbi.CMD_HEADER_BYTES + 2);
            byte[] hdrTrunc = Arrays.copyOf(declaredFull, 6);
            byte[][] corruptRecords = new byte[][] { trunc2, overrun2, hdrTrunc };
            for (int i = 0; i < corruptRecords.length; i++) {
                invApplied.clear();
                byte[] slotG = PlayerInvSync.encodeSetPlayerSlotCmd(10 + i, 1, itemHash, playerId, metaGood);
                byte[] slot0 = PlayerInvSync.encodeSetPlayerSlotCmd(13 + i, 1, itemHash, playerId, 0);
                byte[] slotClear = PlayerInvSync.encodeSetPlayerSlotCmd(13 + i, 0, 0L, playerId, metaGood);
                rtCmd.rings().serverCmd.tryPush(corruptRecords[i]);
                rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slotG, 0, slotG.length));
                rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slot0, 0, slot0.length));
                rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slotClear, 0, slotClear.length));
                rtCmd.drainServerCommands();
                check(rtCmd.playerInvSync().getSlot(playerId, 10 + i).isEmpty(), "corrupt case " + i + " rejects non-zero metaGood");
                check(rtCmd.playerInvSync().getSlot(playerId, 13 + i).isEmpty(), "corrupt case " + i + " allowed clear after plain write");
                checkEq(2, invApplied.size(), "corrupt case " + i + " allowed plain meta=0 write and slot clear only");
            }

            // Batch 5: next batch recovers cleanly after <4 B corrupt intern.
            invApplied.clear();
            byte[] slotRecover = PlayerInvSync.encodeSetPlayerSlotCmd(16, 1, itemHash, playerId, metaGood);
            rtCmd.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slotRecover, 0, slotRecover.length));
            rtCmd.drainServerCommands();
            checkEq(metaGood, rtCmd.playerInvSync().getSlot(playerId, 16).metaId(), "next batch recovers after corrupt intern");
        } finally {
            rtCmd.shutdown();
        }
    }

    public static final class FakeLevelRenderer21 {
        public int rebuilds;
        public boolean shouldThrow;

        public void f() {
            if (shouldThrow) {
                throw new IllegalStateException("boom");
            }
            rebuilds++;
        }
    }

    public static final class FakeMc21 {
        public Object r;
        public final FakeLevelRenderer21 f = new FakeLevelRenderer21();
    }

    public static final class FakeRenderGlobal17 {
        public int rebuilds;

        public void a() {
            rebuilds++;
        }
    }

    public static final class FakeMc17 {
        public Object f;
        public final FakeRenderGlobal17 g = new FakeRenderGlobal17();
    }

    private static void testPortBusSerializerDeltaRingWorldSwitchCappedPoisonAndOldLightingRebuild(Path tmp)
        throws Exception {
        final ComponentInternBridge.StackSerializer<Object> ser1 =
            new ComponentInternBridge.StackSerializer<Object>() {
                @Override
                public byte[] encodeComponents(Object stack) {
                    return null;
                }

                @Override
                public Object decodeStack(long itemHash, int count, int metaId, byte[] canonicalBytes) {
                    return null;
                }
            };
        final ComponentInternBridge.StackSerializer<Object> ser2 =
            new ComponentInternBridge.StackSerializer<Object>() {
                @Override
                public byte[] encodeComponents(Object stack) {
                    return null;
                }

                @Override
                public Object decodeStack(long itemHash, int count, int metaId, byte[] canonicalBytes) {
                    return null;
                }
            };
        byte[] canon1 = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
            ComponentInternBridge.ComponentEntry.present(
                ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(11))));
        byte[] canon2 = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
            ComponentInternBridge.ComponentEntry.present(
                ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(22))));

        // 1. portBusBridge() stack serializer binding before and after lazy creation.
        HostCoreRuntime rtPb = new HostCoreRuntime(new MockBackend(), tmp.resolve("pb-ser"), HostAbi.MC_1_21_1, true, false, false);
        try {
            check(rtPb.portBusStackSerializer() == null, "portBusStackSerializer initially null");
            int meta1 = rtPb.componentBridge().internCanonical(canon1);
            check(meta1 != ComponentInternBridge.META_ID_EMPTY && meta1 != ComponentInternBridge.META_ID_INVALID,
                "intern canon1 for portBus test");
            VanillaPortBusBridge bNull = rtPb.portBusBridge();
            VanillaPortBusBridge.TransferResult rNull = bNull.insertItem(
                new Object(), VanillaPortBusBridge.FACE_UP, "minecraft:stone", meta1, 1L, false, true);
            check(rNull.rejectReason == VanillaPortBusBridge.RejectReason.INVALID_META,
                "null stackSerializer rejects non-empty metaId with INVALID_META");
            int failCountAfterNull = countDiag(rtPb.diagnostics(), VanillaPortBusBridge.DIAG_META_INTERN_FAIL);
            check(failCountAfterNull >= 1, "null stackSerializer emits DIAG_META_INTERN_FAIL");

            rtPb.setPortBusStackSerializer(ser1);
            check(rtPb.portBusStackSerializer() == ser1, "portBusStackSerializer updated to ser1");
            VanillaPortBusBridge b1 = rtPb.portBusBridge();
            check(b1 != null && b1 != bNull, "setting stackSerializer after lazy creation rebinds portBusBridge");
            rtPb.setPortBusStackSerializer(ser1);
            check(rtPb.portBusBridge() == b1, "setting identical stackSerializer preserves cached portBusBridge");
            VanillaPortBusBridge.TransferResult r1 = b1.insertItem(
                new Object(), VanillaPortBusBridge.FACE_UP, "minecraft:stone", meta1, 1L, false, true);
            check(r1.rejectReason != VanillaPortBusBridge.RejectReason.INVALID_META,
                "installed stackSerializer bypasses missing-serializer INVALID_META rejection");
            checkEq(failCountAfterNull, countDiag(rtPb.diagnostics(), VanillaPortBusBridge.DIAG_META_INTERN_FAIL),
                "installed stackSerializer emits no DIAG_META_INTERN_FAIL");

            rtPb.setPortBusStackSerializer(ser2);
            VanillaPortBusBridge b2 = rtPb.portBusBridge();
            check(b2 != null && b2 != b1, "replacing stackSerializer rebinds portBusBridge");
        } finally {
            rtPb.shutdown();
        }
        check(rtPb.portBusStackSerializer() == null, "shutdown clears portBusStackSerializer");

        HostCoreRuntime rtPbEarly = new HostCoreRuntime(new MockBackend(), tmp.resolve("pb-early"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtPbEarly.setPortBusStackSerializer(ser1);
            int meta1 = rtPbEarly.componentBridge().internCanonical(canon1);
            VanillaPortBusBridge bEarly = rtPbEarly.portBusBridge();
            VanillaPortBusBridge.TransferResult rEarly = bEarly.insertItem(
                new Object(), VanillaPortBusBridge.FACE_UP, "minecraft:stone", meta1, 1L, false, true);
            check(rEarly.rejectReason != VanillaPortBusBridge.RejectReason.INVALID_META,
                "serializer installed before first portBusBridge() is bound immediately");
            checkEq(0, countDiag(rtPbEarly.diagnostics(), VanillaPortBusBridge.DIAG_META_INTERN_FAIL),
                "early serializer emits zero DIAG_META_INTERN_FAIL");
        } finally {
            rtPbEarly.shutdown();
        }

        // 2. componentDeltaRing (256 KiB off-heap MCD1 ring): allocation, publish-once, framing, clear, overflow, shutdown.
        checkEq(262144L, HostCoreRuntime.COMPONENT_DELTA_RING_CAPACITY, "componentDeltaRing data capacity == 256 KiB");
        MockBackend bDelta = new MockBackend();
        HostCoreRuntime rtDelta = new HostCoreRuntime(bDelta, tmp.resolve("mcd1-ring"), HostAbi.MC_1_21_1, true, false, false);
        try {
            check(rtDelta.componentDeltaRingIfAllocated() == null, "componentDeltaRing unallocated before init");
            checkEq(0L, rtDelta.componentDeltaRingAddress(), "componentDeltaRingAddress == 0 before init");
            check(!bDelta.configs.containsKey(HostCoreRuntime.CFG_COMPONENT_DELTA_RING), "config unpublished before init");

            check(rtDelta.init(0L), "init rtDelta");
            check(rtDelta.componentDeltaRingIfAllocated() == null, "init does not eagerly allocate componentDeltaRing");
            checkEq(0, bDelta.setConfigCalls.get(), "init emits zero setConfig writes when delta ring unused");
            OffHeapRegion region = rtDelta.componentDeltaRing();
            DualSpscRing spsc = rtDelta.componentDeltaSpscRing();
            check(region != null && spsc != null, "componentDeltaRing allocated on first access");
            checkEq(DualSpscRing.totalBytesForCapacity(HostCoreRuntime.COMPONENT_DELTA_RING_CAPACITY),
                region.byteSize(), "componentDeltaRing total byte size matches header + 256 KiB");
            check(region.address() != 0L, "componentDeltaRing has non-zero address");
            String expectedDesc = Long.toUnsignedString(region.address()) + ":" + Long.toUnsignedString(region.byteSize());
            checkEq(expectedDesc, bDelta.configs.get(HostCoreRuntime.CFG_COMPONENT_DELTA_RING),
                "marrow.component_delta_ring published as addr:len");
            checkEq(0, rtDelta.hostFrame().getInt(0x1FCL), "HostFrame 0x1FC untouched by componentDeltaRing");
            checkEq(0xDDF946659267068CL, HostAbi.ABI_SCHEMA_HASH, "ABI_SCHEMA_HASH preserved");

            int cfgCallsAfterPublish = bDelta.setConfigCalls.get();
            check(rtDelta.componentDeltaRing() == region, "repeat componentDeltaRing returns same region");
            rtDelta.ensureOffHeapAddressesBound();
            rtDelta.dispatch(HostAbi.HOOK_SERVER_TICK);
            checkEq(cfgCallsAfterPublish, bDelta.setConfigCalls.get(), "componentDeltaRing published once without duplicates");

            int jvmId1 = rtDelta.componentBridge().internCanonical(canon1);
            check(ComponentInternBridge.isJvmMetaId(jvmId1), "jvmId1 is in JVM range");
            check(!spsc.isEmpty(), "internCanonical enqueued MCD1 frame");
            byte[] popBuf = new byte[4096];
            int popped = spsc.tryPop(popBuf, 0, popBuf.length);
            checkEq(ComponentInternBridge.DELTA_HEADER_BYTES + canon1.length, popped, "MCD1 frame length matches 24 + len");
            ComponentInternBridge peer = new ComponentInternBridge();
            checkEq(jvmId1, peer.applyInternDelta(popBuf, 0, popped), "peer decoded and applied MCD1 frame");
            check(Arrays.equals(canon1, peer.lookupBytes(jvmId1)), "peer payload matches canon1");
            check(spsc.isEmpty(), "ring empty after popping frame");

            checkEq(jvmId1, rtDelta.componentBridge().internCanonical(canon1), "dedup intern returns same id");
            check(spsc.isEmpty(), "dedup intern emits no duplicate MCD1 frame");
            check(rtDelta.componentBridge().insertWithId(0x80000009, canon2, 0, canon2.length), "insertWithId blood id");
            check(spsc.isEmpty(), "insertWithId does not echo back into componentDeltaRing");

            int jvmId2 = rtDelta.componentBridge().internCanonical(
                ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentInternBridge.ComponentEntry.present(
                        ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(33)))));
            check(ComponentInternBridge.isJvmMetaId(jvmId2), "jvmId2 allocated");
            check(!spsc.isEmpty(), "jvmId2 queued");
            rtDelta.onWorldUnload();
            check(!spsc.isEmpty(), "per-dimension onWorldUnload preserves queued MCD1 deltas");
            Path wA = tmp.resolve("mcd1-wa");
            Path wB = tmp.resolve("mcd1-wb");
            rtDelta.onWorldLoad(wA);
            rtDelta.onWorldLoad(wA);
            check(!spsc.isEmpty(), "initial and same-dir onWorldLoad preserve queued MCD1 deltas");
            long headBeforeSwitch = spsc.head();
            rtDelta.onWorldLoad(wB);
            check(spsc.isEmpty(), "switching worldDir clears unread MCD1 deltas");
            checkEq(headBeforeSwitch, spsc.head(), "world switch preserves monotonic head");
            checkEq(headBeforeSwitch, spsc.tail(), "world switch advances tail to head");
            checkEq(expectedDesc, bDelta.configs.get(HostCoreRuntime.CFG_COMPONENT_DELTA_RING),
                "world switch keeps ring descriptor published");

            rtDelta.componentBridge().internCanonical(canon1);
            check(!spsc.isEmpty(), "queued before onServerStop");
            rtDelta.onServerStop();
            check(spsc.isEmpty(), "onServerStop clears unread MCD1 deltas");

            rtDelta.componentBridge().internCanonical(canon1);
            check(!spsc.isEmpty(), "queued before onDisconnect");
            rtDelta.onDisconnect();
            check(spsc.isEmpty(), "onDisconnect clears unread MCD1 deltas");

            // Overflow check: 100 KiB patches fit twice in 256 KiB; 3rd fails closed and rolls back bridge insert.
            byte[] bigPayloadA = new byte[100_000];
            byte[] bigPayloadB = new byte[100_000];
            byte[] bigPayloadC = new byte[100_000];
            bigPayloadA[0] = 1;
            bigPayloadB[0] = 2;
            bigPayloadC[0] = 3;
            byte[] bigA = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present("demo:big", bigPayloadA)));
            byte[] bigB = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present("demo:big", bigPayloadB)));
            byte[] bigC = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present("demo:big", bigPayloadC)));
            int idBigA = rtDelta.componentBridge().internCanonical(bigA);
            int idBigB = rtDelta.componentBridge().internCanonical(bigB);
            check(ComponentInternBridge.isJvmMetaId(idBigA) && ComponentInternBridge.isJvmMetaId(idBigB),
                "first two 100 KiB deltas fit in 256 KiB ring");
            int sizeBeforeOverflow = rtDelta.componentBridge().size();
            long droppedBefore = spsc.dropped();
            int idBigC = rtDelta.componentBridge().internCanonical(bigC);
            checkEq(ComponentInternBridge.META_ID_INVALID, idBigC, "overflowing delta aborts with META_ID_INVALID");
            checkEq(sizeBeforeOverflow, rtDelta.componentBridge().size(), "overflow rolls back ComponentInternBridge insert");
            checkEq(droppedBefore + 1L, spsc.dropped(), "overflow increments DualSpscRing dropped counter");
            check(hasDiag(rtDelta.diagnostics(), HostDiagRing.Severity.WARN, "COMPONENT_DELTA_RING_FULL"),
                "overflow emits COMPONENT_DELTA_RING_FULL warning");
        } finally {
            rtDelta.shutdown();
        }
        check(rtDelta.componentDeltaRingIfAllocated() == null, "shutdown clears componentDeltaRing reference");
        checkEq(0L, rtDelta.componentDeltaRingAddress(), "shutdown clears componentDeltaRingAddress");
        check(rtDelta.componentDeltaRing() == null, "componentDeltaRing returns null after shutdown");
        checkEq("", bDelta.configs.get(HostCoreRuntime.CFG_COMPONENT_DELTA_RING),
            "shutdown clears marrow.component_delta_ring config");

        // Post-bind rebind migrates pre-bind MCD1 deltas queued while address was 0L.
        final boolean[] deferredBound = new boolean[] { false };
        final long[] deferredNext = new long[] { 0x60000000L };
        final Map<Long, HeapRegion> deferredRegions = new LinkedHashMap<Long, HeapRegion>();
        final Map<String, String> deferredConfigs = new LinkedHashMap<String, String>();
        NativeBackend deferredBackend = new NativeBackend() {
            @Override public String backendName() { return "mock-deferred"; }
            @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
            @Override public boolean bind(String absDllPath) { deferredBound[0] = true; return true; }
            @Override public boolean isBound() { return deferredBound[0]; }
            @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
                if (!deferredBound[0]) {
                    return new HeapRegion(0L, (int) bytes);
                }
                long rem = deferredNext[0] % align;
                if (rem != 0L) deferredNext[0] += (align - rem);
                long addr = deferredNext[0];
                deferredNext[0] += ((bytes + align - 1L) / align) * align;
                HeapRegion r = new HeapRegion(addr, (int) bytes);
                deferredRegions.put(Long.valueOf(addr), r);
                return r;
            }
            @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) { return frameAddr != 0L ? 0 : -1; }
            @Override public void shutdown() { deferredBound[0] = false; }
            @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) {
                deferredConfigs.put(key, val);
                return 0;
            }
            @Override public long query(long kind, long arg, long outAddr, long outCap) {
                if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                    HeapRegion dst = deferredRegions.get(Long.valueOf(outAddr));
                    if (dst != null && outCap >= 8L) {
                        dst.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                    }
                    return 8L;
                }
                return -1L;
            }
            @Override public int threadEnter() { return 0; }
            @Override public void threadLeave() {}
            @Override public int lastTrap() { return 0; }
            @Override public void releaseFence() {}
            @Override public void acquireFence() {}
            @Override public long loadLongAcquire(long addr) { return 0L; }
            @Override public void storeLongRelease(long addr, long value) {}
        };
        HostCoreRuntime rtDef = new HostCoreRuntime(deferredBackend, tmp.resolve("mcd1-rebind"), HostAbi.MC_1_21_1, true, false, false);
        try {
            int preId = rtDef.componentBridge().internCanonical(canon1);
            check(ComponentInternBridge.isJvmMetaId(preId), "pre-bind intern succeeded");
            check(rtDef.componentDeltaRingIfAllocated() != null, "pre-bind intern allocated delta ring");
            checkEq(0L, rtDef.componentDeltaRingAddress(), "pre-bind delta ring address is 0");
            check(!deferredConfigs.containsKey(HostCoreRuntime.CFG_COMPONENT_DELTA_RING), "pre-bind delta ring not published");
            deferredBackend.bind("marrow.dll");
            check(rtDef.init(0L), "init after deferred bind");
            long reboundAddr = rtDef.componentDeltaRingAddress();
            check(reboundAddr != 0L, "rebound delta ring has non-zero address");
            checkEq(Long.toUnsignedString(reboundAddr) + ":" + rtDef.componentDeltaRingIfAllocated().byteSize(),
                deferredConfigs.get(HostCoreRuntime.CFG_COMPONENT_DELTA_RING),
                "rebound delta ring descriptor published");
            byte[] migBuf = new byte[4096];
            int migLen = rtDef.componentDeltaSpscRing().tryPop(migBuf, 0, migBuf.length);
            checkEq(ComponentInternBridge.DELTA_HEADER_BYTES + canon1.length, migLen, "pre-bind MCD1 delta migrated");
            ComponentInternBridge peerMig = new ComponentInternBridge();
            checkEq(preId, peerMig.applyInternDelta(migBuf, 0, migLen), "migrated MCD1 delta valid");
        } finally {
            rtDef.shutdown();
        }

        // Lazy intern before dispatch publishes descriptor on first dispatch without calling setConfig inside DeltaSink.
        MockBackend bLazy = new MockBackend();
        HostCoreRuntime rtLazy = new HostCoreRuntime(bLazy, tmp.resolve("mcd1-lazy"), HostAbi.MC_1_21_1, true, false, false);
        try {
            check(rtLazy.init(0L), "init rtLazy");
            checkEq(0, bLazy.setConfigCalls.get(), "rtLazy init emits 0 setConfig");
            rtLazy.componentBridge().internCanonical(canon1);
            check(rtLazy.componentDeltaRingIfAllocated() != null, "internCanonical allocates delta ring lazily");
            checkEq(0, bLazy.setConfigCalls.get(), "DeltaSink does not call setConfig synchronously under bridge lock");
            rtLazy.dispatch(HostAbi.HOOK_SERVER_TICK);
            check(bLazy.configs.containsKey(HostCoreRuntime.CFG_COMPONENT_DELTA_RING),
                "first dispatch publishes marrow.component_delta_ring");
        } finally {
            rtLazy.shutdown();
        }

        // onWorldLoad allocates and publishes componentDeltaRing before HOOK_WORLD_LOAD.
        MockBackend bWl = new MockBackend();
        final String[] descAtWorldLoad = new String[1];
        bWl.hooksMask = HostAbi.HOOK_WORLD_LOAD;
        bWl.onDispatch = new Runnable() {
            @Override
            public void run() {
                descAtWorldLoad[0] = bWl.configs.get(HostCoreRuntime.CFG_COMPONENT_DELTA_RING);
            }
        };
        HostCoreRuntime rtWl = new HostCoreRuntime(bWl, tmp.resolve("mcd1-wl"), HostAbi.MC_1_21_1, true, false, false);
        try {
            check(rtWl.init(0L), "init rtWl");
            rtWl.onWorldLoad(tmp.resolve("mcd1-wl-dir"));
            check(descAtWorldLoad[0] != null && !descAtWorldLoad[0].isEmpty(),
                "onWorldLoad publishes marrow.component_delta_ring before HOOK_WORLD_LOAD");
        } finally {
            rtWl.shutdown();
        }

        // Rejected setConfig logs COMPONENT_DELTA_PUBLISH_FAIL without throwing.
        MockBackend bRej = new MockBackend();
        bRej.rejectConfigKey = HostCoreRuntime.CFG_COMPONENT_DELTA_RING;
        HostCoreRuntime rtRej = new HostCoreRuntime(bRej, tmp.resolve("mcd1-rej"), HostAbi.MC_1_21_1, true, false, false);
        try {
            check(rtRej.init(0L), "init continues when component_delta_ring setConfig returns error");
            check(rtRej.componentDeltaRing() != null, "componentDeltaRing still allocated when publish rejected");
            check(!bRej.configs.containsKey(HostCoreRuntime.CFG_COMPONENT_DELTA_RING), "rejected config absent");
            check(hasDiag(rtRej.diagnostics(), HostDiagRing.Severity.WARN, "COMPONENT_DELTA_PUBLISH_FAIL"),
                "rejected publish emits COMPONENT_DELTA_PUBLISH_FAIL");
        } finally {
            rtRej.shutdown();
        }

        // 3. PlayerInvSync RejectReason.POISONED_META_ID and IntMetaPredicate.
        PlayerInvSync inv = new PlayerInvSync();
        long pid = 55L;
        check(inv.registerPlayer(pid), "register player 55");
        long itemHash = Xxh64.hash("minecraft:iron_sword");
        final int poisoned = 0x80000401;
        final int allowed = 0x80000402;
        ComponentInternBridge invBridge = new ComponentInternBridge();
        check(invBridge.insertWithId(poisoned, canon1, 0, canon1.length), "pin poisoned");
        check(invBridge.insertWithId(allowed, canon2, 0, canon2.length), "pin allowed");
        PlayerInvSync.IntMetaPredicate filter = new PlayerInvSync.IntMetaPredicate() {
            @Override
            public boolean test(int metaId) {
                return metaId == poisoned;
            }
        };
        PlayerInvSync.IntMetaPredicate filterAll = new PlayerInvSync.IntMetaPredicate() {
            @Override
            public boolean test(int metaId) {
                return true;
            }
        };
        byte[] pSlot = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, itemHash, pid, poisoned);
        byte[] pCarry = PlayerInvSync.encodeSetCarriedCmd(1, poisoned, itemHash, pid);
        byte[] pDrop = PlayerInvSync.encodeDropItemCmd(1, poisoned, itemHash, pid);
        byte[] aSlot = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, itemHash, pid, allowed);
        byte[] zSlot = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, itemHash, pid, 0);
        byte[] cSlot = PlayerInvSync.encodeSetPlayerSlotCmd(0, 0, 0L, pid, poisoned);
        check(inv.validateCommandForTrackedPlayer(PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, pSlot, 0, pSlot.length, invBridge, null, filter).rejectReason()
                == PlayerInvSync.RejectReason.POISONED_META_ID,
            "poisoned CMD_SET_PLAYER_SLOT returns POISONED_META_ID");
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_SET_CARRIED, pid, pCarry, 0, pCarry.length, null, null, filter).rejectReason()
                == PlayerInvSync.RejectReason.POISONED_META_ID,
            "poisoned CMD_SET_CARRIED checked before null bridge lookup");
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_DROP_ITEM, pid, pDrop, 0, pDrop.length, invBridge, null, filter).rejectReason()
                == PlayerInvSync.RejectReason.POISONED_META_ID,
            "poisoned CMD_DROP_ITEM returns POISONED_META_ID");
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, aSlot, 0, aSlot.length, invBridge, null, filter).isAccepted(),
            "unrelated metaId accepted by PlayerInvSync");
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, zSlot, 0, zSlot.length, invBridge, null, filterAll).isAccepted(),
            "plain metaId=0 accepted even under poison-all predicate");
        check(PlayerInvSync.validateCommand(PlayerInvSync.CMD_SET_PLAYER_SLOT, pid, cSlot, 0, cSlot.length, invBridge, null, filterAll).isAccepted(),
            "empty slot clear accepted even under poison-all predicate");

        // 4. Capped drainServerCommands() carries batch meta_id poison until captured batch boundary or empty ring.
        HostCoreRuntime rtCap = new HostCoreRuntime(new MockBackend(), tmp.resolve("cap-poison"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtCap.init(0L);
            check(rtCap.playerInvSync().registerPlayer(pid), "register player for capped drain");
            int metaM = 0x80000501;
            int metaG = 0x80000502;
            check(rtCap.componentBridge().insertWithId(metaM, canon1, 0, canon1.length), "pin metaM");
            check(rtCap.componentBridge().insertWithId(metaG, canon2, 0, canon2.length), "pin metaG");
            byte[] wrap = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_WRAP, 0, new byte[0], 0, 0);
            byte[] conflictPayload = HostCoreRuntime.encodeComponentInternPayload(metaM, 0, canon2);
            byte[] conflictRec = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_COMPONENT_INTERN, 0, conflictPayload, 0, conflictPayload.length);
            byte[] slot0M = PlayerInvSync.encodeSetPlayerSlotCmd(0, 1, itemHash, pid, metaM);
            byte[] slot1M = PlayerInvSync.encodeSetPlayerSlotCmd(1, 1, itemHash, pid, metaM);
            for (int i = 0; i < 1023; i++) {
                check(rtCap.rings().serverCmd.tryPush(wrap), "push wrap #" + i);
            }
            check(rtCap.rings().serverCmd.tryPush(conflictRec), "push conflict at #1024");
            check(rtCap.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slot0M, 0, slot0M.length)),
                "push dependent slot0M at #1025");

            checkEq(1024, rtCap.drainServerCommands(), "first drain stops at 1024 cap");
            check(rtCap.isMetaIdPoisonedInBatch(metaM), "metaM stays poisoned across capped drain boundary");

            // Queue a fresh next-batch write past the captured boundary before the second drain.
            check(rtCap.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slot1M, 0, slot1M.length)),
                "push next-batch slot1M past boundary");
            checkEq(2, rtCap.drainServerCommands(), "second drain processes remaining 2 records");
            check(rtCap.playerInvSync().getSlot(pid, 0).isEmpty(), "dependent #1025 slot0M rejected");
            checkEq(metaM, rtCap.playerInvSync().getSlot(pid, 1).metaId(), "post-boundary slot1M accepted");
            check(!rtCap.isMetaIdPoisonedInBatch(metaM), "poison cleared after draining past boundary");

            // Exact 1024 records ending with a conflict clears immediately when the ring is empty.
            for (int i = 0; i < 1023; i++) {
                rtCap.rings().serverCmd.tryPush(wrap);
            }
            rtCap.rings().serverCmd.tryPush(conflictRec);
            checkEq(1024, rtCap.drainServerCommands(), "exact-1024 drain processed");
            check(!rtCap.isMetaIdPoisonedInBatch(metaM), "exact-1024 empty drain clears poison immediately");

            // Corrupt <4 B intern at #1024 carries global poison to #1025, then clears.
            byte[] trunc = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_COMPONENT_INTERN, 0, new byte[] { 1, 2 }, 0, 2);
            byte[] slot2G = PlayerInvSync.encodeSetPlayerSlotCmd(2, 1, itemHash, pid, metaG);
            byte[] slot3G = PlayerInvSync.encodeSetPlayerSlotCmd(3, 1, itemHash, pid, metaG);
            for (int i = 0; i < 1023; i++) {
                rtCap.rings().serverCmd.tryPush(wrap);
            }
            rtCap.rings().serverCmd.tryPush(trunc);
            rtCap.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slot2G, 0, slot2G.length));
            checkEq(1024, rtCap.drainServerCommands(), "corrupt capped drain processed 1024");
            check(rtCap.isMetaIdPoisonedInBatch(metaG), "global poison carried across capped drain");
            rtCap.rings().serverCmd.tryPush(
                HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, slot3G, 0, slot3G.length));
            checkEq(2, rtCap.drainServerCommands(), "corrupt follow-up drain processed 2");
            check(rtCap.playerInvSync().getSlot(pid, 2).isEmpty(), "in-batch #1025 slot2G rejected by carried global poison");
            checkEq(metaG, rtCap.playerInvSync().getSlot(pid, 3).metaId(), "post-boundary slot3G accepted");
            check(!rtCap.isMetaIdPoisonedInBatch(metaG), "global poison cleared after boundary");
        } finally {
            rtCap.shutdown();
        }

        // 5. World switch onBeforeWorldLoad -> spawn sections -> onServerStop -> onWorldLoad preserves B's spawn sections.
        HostCoreRuntime rtWs = new HostCoreRuntime(new MockBackend(), tmp.resolve("ws-spawn"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rtWs.init(0L);
            OffHeapRegion chunkRing = rtWs.initChunkIngestRing(2048L);
            ChunkIngestBridge.SectionRecord rec = ChunkIngestBridge.SectionRecord.preallocated();
            check(ChunkIngestBridge.writeUniform(chunkRing, 0, 10, 0, 0, 1, false, 1, 15, 0, null, null, null), "write world-A");
            rtWs.componentBridge().internCanonical(canon1);

            rtWs.onBeforeWorldLoad();
            check(ChunkIngestBridge.isEmpty(chunkRing), "onBeforeWorldLoad discarded world-A section");
            check(ChunkIngestBridge.writeUniform(chunkRing, 0, 20, 0, 0, 1, false, 2, 15, 0, null, null, null), "write world-B spawn");
            rtWs.onServerStop();
            checkEq(0, rtWs.componentBridge().size(), "onServerStop still clears componentBridge");
            check(rtWs.componentDeltaSpscRing().isEmpty(), "onServerStop still clears componentDeltaRing");
            check(!ChunkIngestBridge.isEmpty(chunkRing), "onServerStop during pending world load preserves world-B spawn");
            rtWs.onWorldLoad(tmp.resolve("ws-b"));
            check(rtWs.readChunkSection(rec), "world-B spawn section survives to first read");
            checkEq(20, rec.sx, "world-B spawn section sx=20");

            // Normal onServerStop after onWorldLoad still discards unread sections.
            check(ChunkIngestBridge.writeUniform(chunkRing, 0, 30, 0, 0, 1, false, 3, 15, 0, null, null, null), "write sx=30");
            rtWs.onServerStop();
            check(ChunkIngestBridge.isEmpty(chunkRing), "normal onServerStop discards unread section");

            // Explicit onDisconnect always discards even during pending world load.
            rtWs.onBeforeWorldLoad();
            check(ChunkIngestBridge.writeUniform(chunkRing, 0, 40, 0, 0, 1, false, 4, 15, 0, null, null, null), "write sx=40");
            rtWs.onDisconnect();
            check(ChunkIngestBridge.isEmpty(chunkRing), "onDisconnect discards unread section during pending world load");

            // onServerTick clears pending-load latch so subsequent onServerStop discards.
            rtWs.onBeforeWorldLoad();
            check(ChunkIngestBridge.writeUniform(chunkRing, 0, 50, 0, 0, 1, false, 5, 15, 0, null, null, null), "write sx=50");
            rtWs.onServerTick();
            rtWs.onServerStop();
            check(ChunkIngestBridge.isEmpty(chunkRing), "onServerStop after onServerTick discards unread section");

            // Pending-load latch is one-shot across back-to-back onServerStop calls.
            rtWs.onBeforeWorldLoad();
            rtWs.onServerStop();
            check(ChunkIngestBridge.writeUniform(chunkRing, 0, 60, 0, 0, 1, false, 6, 15, 0, null, null, null), "write sx=60");
            rtWs.onServerStop();
            check(ChunkIngestBridge.isEmpty(chunkRing), "second onServerStop discards unread section");
        } finally {
            rtWs.shutdown();
        }

        // 6. oldLightingDisabled transitions queue client chunk rebuild (allChanged on 1.21.1/26.1.2, loadRenderers on 1.7.10).
        byte[] map21 = buildMvmap(
            HostAbi.MC_1_21_1,
            new String[0][],
            new String[][] {
                { "net/minecraft/client/Minecraft", "level", "r", "Ljava/lang/Object;" },
                { "net/minecraft/client/Minecraft", "levelRenderer", "f", "Ljava/lang/Object;" }
            },
            new String[][] {
                { "net/minecraft/client/renderer/LevelRenderer", "allChanged", "()V", "f", "()V" }
            });
        MockBackend bOl = new MockBackend();
        HostCoreRuntime rtOl = new HostCoreRuntime(bOl, tmp.resolve("ol-rebuild"), HostAbi.MC_1_21_1, true, false, false);
        FakeMc21 mc21 = new FakeMc21();
        try {
            rtOl.loadMappings(map21);
            rtOl.init(0x1234L);
            // Title screen (level == null): consumed without invoking allChanged.
            rtOl.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "1");
            check(rtOl.hasPendingOldLightingChunkRebuild(), "flipping old_lighting to 1 latches rebuild");
            rtOl.onFrameBegin(mc21);
            checkEq(0, mc21.f.rebuilds, "title screen does not invoke allChanged");
            check(!rtOl.hasPendingOldLightingChunkRebuild(), "pending rebuild cleared after title-screen flush");

            // In-world: flip 1 -> 0 rebuilds once on onFrameBegin.
            mc21.r = new Object();
            rtOl.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "0");
            check(rtOl.hasPendingOldLightingChunkRebuild(), "flipping old_lighting to 0 latches rebuild");
            rtOl.onFrameBegin(mc21);
            checkEq(1, mc21.f.rebuilds, "in-world flip invokes mapped LevelRenderer.allChanged once");
            rtOl.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "0");
            rtOl.onClientTick(mc21, HostAbi.MC_1_21_1);
            checkEq(1, mc21.f.rebuilds, "unchanged old_lighting triggers zero rebuilds");

            // Flip 0 -> 1 via QUERY_SHADER_STATE bit 4, then disable shader bridge (1 -> 0).
            rtOl.setGbufferGlCallbacksForTest(new StubGl());
            int[] olProgs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            olProgs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 12;
            byte[] stateOn = new byte[HostAbi.SHADER_STATE_WIRE_BYTES];
            NativeShaderBridge.ShaderState.encode(
                true, HostAbi.SHADER_STATE_FLAG_GBUFFERS | (1 << 4), 1024, 12, 0, 0, olProgs, stateOn, 0);
            bOl.shaderStateResponse = stateOn;
            rtOl.onFrameBegin(mc21);
            rtOl.onShaderFrameBegin(rtOl.hostFrame().address());
            check(rtOl.hasPendingOldLightingChunkRebuild(), "shader state bit 4 flip latches rebuild");
            rtOl.onShaderFrameEnd();
            rtOl.onClientTick(mc21, HostAbi.MC_1_21_1);
            checkEq(2, mc21.f.rebuilds, "onClientTick flushes shader state bit 4 rebuild");
            rtOl.setGbufferShaderPrograms(false, null, 0, 0, 1024, 0, 0, 0);
            check(rtOl.hasPendingOldLightingChunkRebuild(), "shader disable clearing old_lighting latches rebuild");
            rtOl.onFrameBegin(mc21);
            checkEq(3, mc21.f.rebuilds, "shader disable rebuilds chunks back to vanilla shading");

            // Disconnect clears pending rebuild.
            rtOl.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "1");
            rtOl.onDisconnect();
            check(!rtOl.hasPendingOldLightingChunkRebuild(), "onDisconnect clears pending rebuild");
            rtOl.onFrameBegin(mc21);
            checkEq(3, mc21.f.rebuilds, "no rebuild after onDisconnect");

            // Throwing allChanged is caught and logged.
            mc21.f.shouldThrow = true;
            rtOl.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "0");
            rtOl.onFrameBegin(mc21);
            check(hasDiag(rtOl.diagnostics(), HostDiagRing.Severity.WARN, "OLD_LIGHTING_CHUNK_REBUILD_FAIL"),
                "throwing allChanged emits OLD_LIGHTING_CHUNK_REBUILD_FAIL");
            mc21.f.shouldThrow = false;

            // Listener override is invoked once when installed.
            final AtomicInteger listenerCalls = new AtomicInteger();
            rtOl.setChunkRebuildListener(new Runnable() {
                @Override
                public void run() {
                    listenerCalls.incrementAndGet();
                }
            });
            rtOl.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "1");
            rtOl.onFrameBegin(mc21);
            checkEq(1, listenerCalls.get(), "chunkRebuildListener invoked once");
            checkEq(3, mc21.f.rebuilds, "listener overrides default reflective rebuild");
            rtOl.setChunkRebuildListener(null);
        } finally {
            rtOl.shutdown();
        }
        check(!rtOl.hasPendingOldLightingChunkRebuild(), "shutdown clears pending rebuild");
        checkEq(3, mc21.f.rebuilds, "shutdown does not trigger chunk rebuild");

        // 1.7.10 mapped RenderGlobal.loadRenderers().
        byte[] map17 = buildMvmap17(
            new String[0][],
            new String[][] {
                { "net/minecraft/client/Minecraft", "theWorld", "f", "Ljava/lang/Object;" },
                { "net/minecraft/client/Minecraft", "renderGlobal", "g", "Ljava/lang/Object;" }
            },
            new String[][] {
                { "net/minecraft/client/renderer/RenderGlobal", "loadRenderers", "()V", "a", "()V" }
            });
        HostCoreRuntime rtOl17 = new HostCoreRuntime(new MockBackend(), tmp.resolve("ol-17"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rtOl17.loadMappings(map17);
            rtOl17.init(0L);
            FakeMc17 mc17 = new FakeMc17();
            mc17.f = new Object();
            rtOl17.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "1");
            rtOl17.onFrameBegin(mc17);
            checkEq(1, mc17.g.rebuilds, "1.7.10 flip invokes mapped RenderGlobal.loadRenderers once");
        } finally {
            rtOl17.shutdown();
        }

        // Dedicated server never latches chunk rebuild.
        HostCoreRuntime rtDed = new HostCoreRuntime(new MockBackend(), tmp.resolve("ol-ded"), HostAbi.MC_1_21_1, true, false, true);
        try {
            rtDed.init(0L);
            rtDed.setConfig(HostCoreRuntime.CFG_BLOODSTREAM_OLD_LIGHTING_DISABLED, "1");
            check(!rtDed.hasPendingOldLightingChunkRebuild(), "dedicated server never latches chunk rebuild");
        } finally {
            rtDed.shutdown();
        }
    }

    private static void testBlockEntityLutQueryPublishingAndChunkRebuild(Path tmp) throws Exception {
        byte[] map21 = buildMvmap(
            HostAbi.MC_1_21_1,
            new String[0][],
            new String[][] {
                { "net/minecraft/client/Minecraft", "level", "r", "Ljava/lang/Object;" },
                { "net/minecraft/client/Minecraft", "levelRenderer", "f", "Ljava/lang/Object;" }
            },
            new String[][] {
                { "net/minecraft/client/renderer/LevelRenderer", "allChanged", "()V", "f", "()V" }
            });
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("lut-poll"), HostAbi.MC_1_21_1, true, false, false);
        FakeMc21 mc = new FakeMc21();
        mc.r = new Object();
        final AtomicInteger notifyCount = new AtomicInteger();
        final AtomicInteger lastEpoch = new AtomicInteger(-1);
        final AtomicReference<short[]> lastLut = new AtomicReference<short[]>();
        rt.setBlockEntityLutListener(new HostCoreRuntime.BlockEntityLutListener() {
            @Override
            public void onBlockEntityLutChanged(int epoch, short[] lut) {
                notifyCount.incrementAndGet();
                lastEpoch.set(epoch);
                lastLut.set(lut != null ? lut.clone() : null);
            }
        });
        try {
            rt.loadMappings(map21);
            rt.init(1L);

            // Empty/inactive meta -> no LUT, no rebuild.
            byte[] meta = new byte[HostAbi.SHADER_PACK_META_BYTES];
            Xxh64.putLe32(meta, 0, 0);
            Xxh64.putLe32(meta, 4, 0);
            Xxh64.putLe32(meta, 8, 1);
            Xxh64.putLe32(meta, 12, 12);
            b.shaderPackMetaResponse = meta;
            b.shaderBlockEntityLutResponse = null;
            check(rt.pollShaderPackMeta(), "poll meta succeeds with null LUT");
            check(!rt.hasBlockEntityLut(), "null LUT stays inactive");
            checkEq(0, notifyCount.get(), "listener not called for empty LUT");
            check(!rt.hasPendingOldLightingChunkRebuild(), "empty LUT does not trigger rebuild");

            // All-zero LUT -> treated as empty, no rebuild.
            b.shaderBlockEntityLutResponse = new byte[8];
            check(rt.pollShaderPackMeta(), "poll meta succeeds with all-zero LUT");
            check(!rt.hasBlockEntityLut(), "all-zero LUT stays inactive");
            checkEq(0, notifyCount.get(), "listener not called for all-zero LUT");
            check(!rt.hasPendingOldLightingChunkRebuild(), "all-zero LUT does not trigger rebuild");

            // Non-empty LUT (including unsigned > 32767) -> 2-call probe+copy, published, rebuild latched.
            byte[] lut1 = new byte[8];
            lut1[0] = 0; lut1[1] = 0;
            lut1[2] = (byte) (32000 & 0xFF); lut1[3] = (byte) ((32000 >>> 8) & 0xFF);
            lut1[4] = (byte) (10005 & 0xFF); lut1[5] = (byte) ((10005 >>> 8) & 0xFF);
            lut1[6] = (byte) (45000 & 0xFF); lut1[7] = (byte) ((45000 >>> 8) & 0xFF);
            b.shaderBlockEntityLutResponse = lut1;
            int probesBefore = b.shaderBlockEntityLutProbeQueries.get();
            int copiesBefore = b.shaderBlockEntityLutCopyQueries.get();
            check(rt.pollShaderPackMeta(), "poll meta loads non-empty LUT");
            checkEq(probesBefore + 1, b.shaderBlockEntityLutProbeQueries.get(), "1 size-probe call");
            checkEq(copiesBefore + 1, b.shaderBlockEntityLutCopyQueries.get(), "1 copy call");
            check(rt.hasBlockEntityLut(), "LUT active after non-empty poll");
            checkEq(1, rt.blockEntityLutEpoch(), "LUT epoch == 1");
            checkEq(1, notifyCount.get(), "listener notified once on activation");
            checkEq(1, lastEpoch.get(), "listener epoch == 1");
            short[] got1 = lastLut.get();
            check(got1 != null && got1.length == 4, "decoded 4 entries");
            checkEq(0, got1[0] & 0xFFFF, "entry 0 == 0");
            checkEq(32000, got1[1] & 0xFFFF, "entry 1 == 32000");
            checkEq(10005, got1[2] & 0xFFFF, "entry 2 == 10005");
            checkEq(45000, got1[3] & 0xFFFF, "entry 3 == 45000 (unsigned u16)");
            check(rt.hasPendingOldLightingChunkRebuild(), "empty -> populated latches chunk rebuild");
            rt.onFrameBegin(mc);
            checkEq(1, mc.f.rebuilds, "allChanged invoked once after LUT activation");

            // Same epoch with active LUT -> skipped (zero extra queries or rebuilds).
            check(rt.pollShaderPackMeta(), "repeat poll with same epoch");
            checkEq(probesBefore + 1, b.shaderBlockEntityLutProbeQueries.get(), "no re-probe on same epoch");
            checkEq(copiesBefore + 1, b.shaderBlockEntityLutCopyQueries.get(), "no re-copy on same epoch");
            checkEq(1, notifyCount.get(), "listener not re-notified on same epoch");
            check(!rt.hasPendingOldLightingChunkRebuild(), "no rebuild on same epoch");

            // Large LUT (> 4096 B) + epoch bump -> grows queryBuf, publishes, rebuilds once.
            int bigCount = 3000;
            byte[] lutBig = new byte[bigCount * 2];
            lutBig[2 * 2999] = (byte) (54321 & 0xFF);
            lutBig[2 * 2999 + 1] = (byte) ((54321 >>> 8) & 0xFF);
            b.shaderBlockEntityLutResponse = lutBig;
            Xxh64.putLe32(meta, 8, 2);
            check(rt.pollShaderPackMeta(), "poll meta on epoch 2");
            checkEq(2, rt.blockEntityLutEpoch(), "LUT epoch == 2");
            checkEq(2, notifyCount.get(), "listener notified on epoch bump");
            short[] snapBig = rt.blockEntityLutSnapshot();
            check(snapBig != null && snapBig.length == bigCount, "large LUT decoded (3000 entries)");
            checkEq(54321, snapBig[2999] & 0xFFFF, "last entry of large LUT preserved");
            rt.onClientTick(mc, HostAbi.MC_1_21_1);
            checkEq(2, mc.f.rebuilds, "allChanged invoked on epoch bump");

            // Late-registered listener receives immediate replay.
            final AtomicInteger lateEpoch = new AtomicInteger(-1);
            final AtomicInteger lateLen = new AtomicInteger(-1);
            rt.setBlockEntityLutListener(new HostCoreRuntime.BlockEntityLutListener() {
                @Override
                public void onBlockEntityLutChanged(int epoch, short[] lut) {
                    lateEpoch.set(epoch);
                    lateLen.set(lut != null ? lut.length : 0);
                }
            });
            checkEq(2, lateEpoch.get(), "late listener replayed epoch 2");
            checkEq(bigCount, lateLen.get(), "late listener replayed LUT length");

            // Restore original listener (which also replays once -> notifyCount becomes 3).
            rt.setBlockEntityLutListener(new HostCoreRuntime.BlockEntityLutListener() {
                @Override
                public void onBlockEntityLutChanged(int epoch, short[] lut) {
                    notifyCount.incrementAndGet();
                    lastEpoch.set(epoch);
                    lastLut.set(lut != null ? lut.clone() : null);
                }
            });
            int nAfterRestore = notifyCount.get();

            // Odd byte length warns and clears LUT.
            b.shaderBlockEntityLutOverrideProbe = 5L;
            Xxh64.putLe32(meta, 8, 3);
            check(rt.pollShaderPackMeta(), "meta succeeds even when LUT length is odd");
            b.shaderBlockEntityLutOverrideProbe = Long.MIN_VALUE;
            check(!rt.hasBlockEntityLut(), "odd LUT length clears active LUT");
            check(lastLut.get() == null, "listener notified with null on clear");
            checkEq(nAfterRestore + 1, notifyCount.get(), "listener notified once on clear");
            check(hasDiag(rt.diagnostics(), HostDiagRing.Severity.WARN, "SHADER_BLOCK_ENTITY_LUT_BAD_LENGTH"),
                "odd LUT length logs SHADER_BLOCK_ENTITY_LUT_BAD_LENGTH");
            rt.onFrameBegin(mc);
            checkEq(3, mc.f.rebuilds, "populated -> empty latches and runs allChanged");

            // Re-activate then shut down -> clears LUT without latching chunk rebuild.
            b.shaderBlockEntityLutResponse = lut1;
            Xxh64.putLe32(meta, 8, 4);
            rt.pollShaderPackMeta();
            rt.onFrameBegin(mc);
            checkEq(4, mc.f.rebuilds, "re-activation rebuilds once");
            check(rt.hasBlockEntityLut(), "LUT active before shutdown");
        } finally {
            rt.shutdown();
        }
        check(!rt.hasBlockEntityLut(), "shutdown clears LUT");
        check(lastLut.get() == null, "shutdown notifies listener with null");
        check(!rt.hasPendingOldLightingChunkRebuild(), "shutdown does not latch chunk rebuild");

        // Dedicated server never latches chunk rebuild on LUT activation.
        MockBackend bDed = new MockBackend();
        HostCoreRuntime rtDed = new HostCoreRuntime(bDed, tmp.resolve("lut-ded"), HostAbi.MC_1_21_1, true, false, true);
        try {
            rtDed.init(0L);
            byte[] meta = new byte[HostAbi.SHADER_PACK_META_BYTES];
            Xxh64.putLe32(meta, 8, 1);
            Xxh64.putLe32(meta, 12, 1);
            bDed.shaderPackMetaResponse = meta;
            bDed.shaderBlockEntityLutResponse = new byte[] { 1, 0 };
            rtDed.pollShaderPackMeta();
            check(!rtDed.hasPendingOldLightingChunkRebuild(), "dedicated server never latches LUT rebuild");
        } finally {
            rtDed.shutdown();
        }
    }

    private static void testTrackF2PortMirrorRingNetC2sMrcpAndBlockStates(Path tmp) throws Exception {
        // 1. Port mirror ring is lazy, publishes addr:len on first delta, clears on stop & shutdown.
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_SERVER_TICK | HostAbi.HOOK_NET_C2S;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("f2-hcr"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt.init(1L);
            check(rt.portMirrorRingIfAllocated() == null, "portMirrorRing lazy before first publish");
            check(!b.configs.containsKey(HostCoreRuntime.CFG_PORT_MIRROR_RING), "no port_mirror_ring config before use");

            long iron = Xxh64.hash("minecraft:iron_ingot");
            PortMirrorContainer.Slot[] slots = new PortMirrorContainer.Slot[] {
                new PortMirrorContainer.Slot(0, PortMirrorContainer.PORT_KIND_ITEM, PortMirrorContainer.PORT_DIR_BOTH,
                    0, iron, 16L, 64L, 0, 1)
            };
            long pos64 = WorldEventGate.packBlockPos(10, 64, -4);
            check(rt.publishPortMirrorSync(0, PortMirrorContainer.FACE_EAST, PortMirrorContainer.PORT_KIND_ITEM,
                pos64, 3L, 0, slots), "publishPortMirrorSync pushed record");
            OffHeapRegion ringReg = rt.portMirrorRingIfAllocated();
            check(ringReg != null, "portMirrorRing allocated after publish");
            String desc = b.configs.get(HostCoreRuntime.CFG_PORT_MIRROR_RING);
            checkEq(Long.toUnsignedString(ringReg.address()) + ":" + Long.toUnsignedString(ringReg.byteSize()),
                desc, "marrow.port_mirror_ring published as addr:len");
            byte[] rec = rt.portMirrorSpscRing().tryPop();
            check(rec != null && rec.length == 24 + 40, "port mirror record has raw 24+40 length");
            checkEq(0, Xxh64.le32(rec, 0), "port mirror dim == 0");
            checkEq(PortMirrorContainer.FACE_EAST, rec[4] & 0xFF, "port mirror face == EAST");
            checkEq(1, (rec[6] & 0xFF) | ((rec[7] & 0xFF) << 8), "slot_count == 1");
            checkEq(pos64, Xxh64.le64(rec, 8), "port mirror pos64 matches");
            checkEq(iron, Xxh64.le64(rec, 24 + 8), "slot 0 resource_hash == iron");

            // Push removal delta, verify raw 24 B header with slot_count == 0, and verify onServerStop clears unread.
            VanillaPortBusBridge.InventoryDelta rem = new VanillaPortBusBridge.InventoryDelta(
                new VanillaPortBusBridge.EndpointKey(0, 10, 64, -4, PortMirrorContainer.FACE_EAST),
                VanillaPortBusBridge.InventoryDelta.Kind.REMOVED, 3L, 4L, 1L, 0L, null,
                Collections.<VanillaPortBusBridge.SlotDelta>emptyList());
            check(rt.publishPortMirrorDelta(rem), "publishPortMirrorDelta REMOVED pushed");
            byte[] remRec = rt.portMirrorSpscRing().tryPop();
            check(remRec != null && remRec.length == 24, "REMOVED record length 24");
            checkEq(0, (remRec[6] & 0xFF) | ((remRec[7] & 0xFF) << 8), "REMOVED slot_count == 0");
            check(Arrays.equals(rem.toPortMirrorSyncPayload(), remRec), "REMOVED matches toPortMirrorSyncPayload()");
            check(rt.publishPortMirrorDelta(rem), "re-push REMOVED for stop clear");
            rt.onServerStop();
            check(rt.portMirrorSpscRing().tryPop() == null, "onServerStop clears unread port mirror records");

            // 2. HOOK_NET_C2S dispatched on onServerTick only when C2S pending, before drainJeiC2sPackets,
            //    and drainJeiC2sPackets gates marrow:recipe_transfer on activeScreenOpen & JeiTransferGate.
            b.hooksMask = HostAbi.HOOK_SERVER_TICK | HostAbi.HOOK_NET_C2S;
            b.dispatchedHooks.clear();
            rt.onServerTick(null);
            checkEq(0, countHook(b, HostAbi.HOOK_NET_C2S), "HOOK_NET_C2S skipped when C2S ring empty");

            final List<String> order = new ArrayList<String>();
            final boolean[] gateAllow = new boolean[] { false };
            final MockBackend bRef = b;
            b.onDispatch = new Runnable() {
                @Override
                public void run() {
                    int n = bRef.dispatchedHooks.size();
                    if (n > 0 && bRef.dispatchedHooks.get(n - 1).longValue() == HostAbi.HOOK_NET_C2S) {
                        order.add("hook:net_c2s");
                    }
                }
            };
            rt.setJeiPayloadHandler(new HostCoreRuntime.JeiPayloadHandler() {
                @Override
                public boolean onJeiPayload(long sender, String ch, byte[] p, int o, int l) {
                    order.add("jei:" + ch);
                    return true;
                }
            });
            rt.setJeiTransferGate(new HostCoreRuntime.JeiTransferGate() {
                @Override
                public boolean allowsVanillaRecipeTransfer(long senderPlayerId) {
                    return gateAllow[0];
                }
            });
            byte[] txPkt = new VanillaJeiTransferBridge.JeiTransferC2sV2(
                7L, 1, 0, 99, 0L, VanillaJeiTransferBridge.TransferMode.CRAFT_ONE, false).encode();
            check(rt.pushNetC2s(7L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, txPkt, 0, txPkt.length),
                "pushNetC2s recipe_transfer");
            b.dispatchedHooks.clear();
            rt.onServerTick(null);
            checkEq(1, countHook(b, HostAbi.HOOK_NET_C2S), "HOOK_NET_C2S dispatched when C2S pending");
            checkEq(1, order.size(), "only hook:net_c2s fired while gate=false");
            checkEq("hook:net_c2s", order.get(0), "HOOK_NET_C2S ran before drainJeiC2sPackets");

            // Also blocked by activeScreenOpen even when gate=true.
            gateAllow[0] = true;
            byte[] openPayload = HostCoreRuntime.encodeOpenScreenPayload(7, 42, 0, pos64);
            byte[] openRec = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_OPEN_SCREEN, HostCoreRuntime.OPEN_SCREEN_FLAG_OPEN, openPayload, 0, openPayload.length);
            check(rt.rings().clientCmd.tryPush(openRec, 0, openRec.length), "push CMD_OPEN_SCREEN open");
            rt.drainClientCommands();
            check(rt.isActiveScreenOpen(), "activeScreenOpen true");
            checkEq(0, rt.drainJeiC2sPackets(), "activeScreenOpen blocks marrow:recipe_transfer");

            // Close screen -> packet drains cleanly.
            byte[] closeRec = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_OPEN_SCREEN, 0, openPayload, 0, openPayload.length);
            check(rt.rings().clientCmd.tryPush(closeRec, 0, closeRec.length), "push CMD_OPEN_SCREEN close");
            rt.drainClientCommands();
            checkEq(1, rt.drainJeiC2sPackets(), "closing screen lets marrow:recipe_transfer drain");
            checkEq("jei:" + VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, order.get(1), "drained recipe_transfer after hook:net_c2s");
            order.clear();
            check(rt.pushNetC2s(7L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, txPkt, 0, txPkt.length),
                "re-push recipe_transfer for ordering check");
            rt.onServerTick(null);
            checkEq(2, order.size(), "both HOOK_NET_C2S and drainJeiC2sPackets ran on server tick");
            checkEq("hook:net_c2s", order.get(0), "HOOK_NET_C2S strictly precedes drainJeiC2sPackets");
            checkEq("jei:" + VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, order.get(1), "drainJeiC2sPackets follows HOOK_NET_C2S");
            b.onDispatch = null;

            // Utility packet STILL drains while activeScreenOpen is true.
            check(rt.rings().clientCmd.tryPush(openRec, 0, openRec.length), "reopen screen");
            rt.drainClientCommands();
            byte[] jut = buildJut1Packet(5);
            check(rt.pushNetC2s(7L, VanillaJeiTransferBridge.UTILITY_CHANNEL, jut, 0, jut.length), "push utility");
            checkEq(1, rt.drainJeiC2sPackets(), "marrow:jei_utility drains even while activeScreenOpen");

            // 3. loadMrcpJeiIndex reads queried + ALL active .clot MRC2 files + cachedVanillaMrcp.
            long r0 = Xxh64.hash("mod_a:alpha");
            long r1 = Xxh64.hash("mod_b:beta");
            long rVan = Xxh64.hash("minecraft:oak_planks");
            long oakLog = Xxh64.hash("minecraft:oak_log");
            long oakPlanks = Xxh64.hash("minecraft:oak_planks");
            byte[] m0 = buildCompactMrcpSingleShapeless(r0, iron);
            byte[] m1 = buildCompactMrcpSingleShapeless(r1, oakPlanks);
            Path clot0 = tmp.resolve("f2-a.clot");
            Path clot1 = tmp.resolve("f2-b.clot");
            Files.write(clot0, buildClotWithSection(HostCoreRuntime.SECT_RECIPE_GRAPH, m0));
            Files.write(clot1, buildClotWithSection(HostCoreRuntime.SECT_RECIPE_GRAPH, m1));
            b.clotSectionResponse = m0; // native returns only slot 0!
            checkEq(2, rt.mountClots(Arrays.asList(clot0, clot1)), "mounted 2 clots");
            check(rt.resolveMrcpJeiRecipe((int) r0, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING) != null,
                "resolved slot 0 recipe");
            check(rt.resolveMrcpJeiRecipe((int) r1, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING) != null,
                "resolved sibling slot 1 recipe even when QUERY_CLOT_SECTION returned only slot 0");

            // 4. encodeCompactMrcp2 + encodeMtagV1 + publishVanillaRecipesAndTags (exact keys & dedup).
            long rStick = Xxh64.hash("minecraft:stick");
            long stick = Xxh64.hash("minecraft:stick");
            List<HostCoreRuntime.ExportedRecipe> recs = new ArrayList<HostCoreRuntime.ExportedRecipe>();
            recs.add(new HostCoreRuntime.ExportedRecipe(
                rVan, HostCoreRuntime.vanillaRecipeCategoryHash(1), 1, 0, 0, 0, 0.0f,
                new long[][] { new long[] { oakLog } }, null, oakPlanks, 4));
            recs.add(new HostCoreRuntime.ExportedRecipe(
                rStick, HostCoreRuntime.vanillaRecipeCategoryHash(0), 0, 1, 2, 0, 0.0f,
                new long[][] { new long[] { oakPlanks }, new long[] { oakPlanks } },
                new int[] { 0, 1 }, stick, 4));
            byte[] mrcp = HostCoreRuntime.encodeCompactMrcp2(HostAbi.MC_1_21_1, recs);
            checkEq(0x3243524D, Xxh64.le32(mrcp, 0), "MRC2 magic");
            checkEq(2, Xxh64.le32(mrcp, 4), "MRC2 version 2");
            checkEq(2, Xxh64.le32(mrcp, 8), "MRC2 recipe count 2");
            checkEq(mrcp.length, Xxh64.le32(mrcp, 60), "MRC2 payload_off == length");

            Map<Long, long[]> tags = new LinkedHashMap<Long, long[]>();
            tags.put(Long.valueOf(Xxh64.hash("minecraft:logs")), new long[] { oakLog, oakLog });
            byte[] mtag = HostCoreRuntime.encodeMtagV1(tags);
            checkEq(0x4741544D, Xxh64.le32(mtag, 0), "MTAG magic");
            checkEq(1, Xxh64.le32(mtag, 4), "MTAG version 1");
            checkEq(1, Xxh64.le32(mtag, 8), "MTAG tag_n == 1");
            checkEq(1, Xxh64.le32(mtag, 12), "MTAG deduped mem_n == 1");
            checkEq(0, Xxh64.le32(mtag, 20), "MTAG kind_offs[1] == 0 (Item)");
            checkEq(1, Xxh64.le32(mtag, 24), "MTAG kind_offs[2] == 1");

            check(rt.publishVanillaRecipesAndTags(mrcp, mtag), "first vanilla recipes/tags publish returns true");
            check(b.configs.containsKey("ui.vanilla_recipes_mrc2_hex"), "published ui.vanilla_recipes_mrc2_hex");
            check(b.configs.containsKey("ui.vanilla_tags_mtag_hex"), "published ui.vanilla_tags_mtag_hex");
            check(!rt.publishVanillaRecipesAndTags(mrcp, mtag), "duplicate vanilla recipes/tags publish deduped");
            HostCoreRuntime.ResolvedJeiRecipe resStick = rt.resolveMrcpJeiRecipe(
                (int) rStick, Xxh64.hash("minecraft:crafting"), VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING);
            check(resStick != null && resStick.width == 1 && resStick.height == 2 && resStick.slots.length == 2,
                "vanilla shaped stick recipe resolved from cachedVanillaMrcp");

            // 5. publishShaderBlockStatesRegion on client, cleared on shutdown, skipped on dedicated server.
            byte[] bsBytes = "minecraft:air\nminecraft:oak_leaves[distance=7,persistent=true]".getBytes(StandardCharsets.UTF_8);
            check(rt.publishShaderBlockStatesRegion(bsBytes), "publishShaderBlockStatesRegion returns true");
            OffHeapRegion bsReg = rt.shaderBlockStatesRegionForTest();
            check(bsReg != null, "blockStatesRegion retained");
            checkEq(Long.toUnsignedString(bsReg.address()) + ":" + bsBytes.length,
                b.configs.get("shader.block_states_region"), "shader.block_states_region descriptor matches");
            byte[] readBack = new byte[bsBytes.length];
            bsReg.getBytes(0L, readBack, 0, bsBytes.length);
            check(Arrays.equals(bsBytes, readBack), "blockStatesRegion payload matches UTF-8 LF bytes");
        } finally {
            rt.shutdown();
        }
        checkEq("", b.configs.get(HostCoreRuntime.CFG_PORT_MIRROR_RING), "shutdown clears marrow.port_mirror_ring");
        checkEq("", b.configs.get("shader.block_states_region"), "shutdown clears shader.block_states_region");
        check(rt.shaderBlockStatesRegionForTest() == null, "shutdown releases blockStatesRegion");

        MockBackend bDed = new MockBackend();
        HostCoreRuntime rtDed = new HostCoreRuntime(bDed, tmp.resolve("f2-ded"), HostAbi.MC_1_21_1, true, false, true);
        try {
            rtDed.init(0L);
            check(!rtDed.publishShaderBlockStatesRegion("minecraft:air".getBytes(StandardCharsets.UTF_8)),
                "dedicated server skips shader.block_states_region");
            check(!bDed.configs.containsKey("shader.block_states_region"), "no config key written on dedicated server");
        } finally {
            rtDed.shutdown();
        }
    }

    private static void testTrackV4TerrainHelpersAndFogEncoding(Path tmp) throws Exception {
        checkEq(0x1F3L, HostAbi.HF_TERRAIN_REQ_PASS_MASK, "HF_TERRAIN_REQ_PASS_MASK == 0x1F3");
        checkEq(0xCE0L, HostAbi.HF_UBO + HostCoreRuntime.UBO_EXTRA_TERRAIN_FOG_COLOR, "fog color at 0xCE0");
        checkEq(0xCF0L, HostAbi.HF_UBO + HostCoreRuntime.UBO_EXTRA_TERRAIN_FOG_RANGE, "fog range at 0xCF0");
        MockBackend b = new MockBackend();
        b.hooksMask = 0L;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v4-rt"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt.init(1L);
            check(!rt.isVesselTerrainDrawActive(), "isVesselTerrainDrawActive false when bit 41 clear");
            check(!rt.isTerrainIngestActive(), "isTerrainIngestActive false when hooks and caps clear");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, (int) HostAbi.CAP_WORLD_READ);
            rt.syncHooksMask();
            check(rt.isTerrainIngestActive(), "isTerrainIngestActive true when CAP_WORLD_READ set");
            check(!rt.isVesselTerrainDrawActive(), "isVesselTerrainDrawActive stays false with only CAP_WORLD_READ");
            rt.hostFrame().putInt(HostCoreRuntime.HF_ACTIVE_CAPS_MASK, 0);
            rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_VESSEL_TERRAIN_DRAW);
            rt.syncHooksMask();
            check(rt.isVesselTerrainDrawActive(), "isVesselTerrainDrawActive true when bit 41 set");

            OffHeapRegion hf = rt.hostFrame();
            hf.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK, 0);
            check(!HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw fails open when draw mask is 0");
            hf.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK, HostAbi.TERRAIN_PASS_BIT_SOLID);
            check(!HostCoreRuntime.didTerrainPassDraw(hf, 0, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw fails open without OUT_CANCEL_EVENT");
            check(HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw true on matching bit + OUT_CANCEL_EVENT");
            check(!HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_TRANSLUCENT),
                "didTerrainPassDraw false when requested layer bit is absent");
            check(HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT,
                HostAbi.TERRAIN_PASS_BIT_SOLID | HostAbi.TERRAIN_PASS_BIT_CUTOUT_MIPPED | HostAbi.TERRAIN_PASS_BIT_CUTOUT),
                "didTerrainPassDraw true for 26.1.2 OPAQUE group when Solid drew");
            check(!HostCoreRuntime.didTerrainPassDraw(hf, HostAbi.OUT_CANCEL_EVENT, 0),
                "didTerrainPassDraw false for passBit 0");
            check(!HostCoreRuntime.didTerrainPassDraw(null, HostAbi.OUT_CANCEL_EVENT, HostAbi.TERRAIN_PASS_BIT_SOLID),
                "didTerrainPassDraw false for null frame");

            HostCoreRuntime.writeTerrainFogParams(hf, -0.5f, 0.25f, 1.8f, 0.9f, 16.0f, 192.0f,
                HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, true);
            checkEq(0.0f, hf.getFloat(0xCE0L), "fog r clamped to 0");
            checkEq(0.25f, hf.getFloat(0xCE4L), "fog g written");
            checkEq(1.0f, hf.getFloat(0xCE8L), "fog b clamped to 1");
            checkEq(0.9f, hf.getFloat(0xCECL), "fog a written");
            checkEq(16.0f, hf.getFloat(0xCF0L), "fog start written");
            checkEq(192.0f, hf.getFloat(0xCF4L), "fog end written");
            checkEq(HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, hf.getInt(0xCF8L), "fog shape cylindrical");
            checkEq(1, hf.getInt(0xCFCL), "fog valid = 1");

            HostCoreRuntime.writeTerrainFogParams(hf, 0.1f, 0.2f, 0.3f, 1.0f, -8.0f, 64.0f, 99, true);
            checkEq(HostCoreRuntime.TERRAIN_FOG_SHAPE_SPHERICAL, hf.getInt(0xCF8L), "unknown fog shape normalizes spherical");
            checkEq(1, hf.getInt(0xCFCL), "fog valid = 1 for spherical");

            HostCoreRuntime.writeTerrainFogParams(hf, Float.NaN, 0.2f, 0.3f, 1.0f, 1.0f, 10.0f,
                HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, true);
            checkEq(0, hf.getInt(0xCFCL), "NaN fog clears valid = 0");
            checkEq(0.0f, hf.getFloat(0xCE4L), "NaN fog clears color");
            HostCoreRuntime.writeTerrainFogParams(hf, 0.1f, 0.2f, 0.3f, 1.0f, 1.0f, 10.0f,
                HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, false);
            checkEq(0, hf.getInt(0xCFCL), "valid=false clears valid = 0");
            HostCoreRuntime.writeTerrainFogParams(null, 0.1f, 0.2f, 0.3f, 1.0f, 1.0f, 10.0f, 0, true);
        } finally {
            rt.shutdown();
        }
    }

    private static VesselMmdl2Exporter.Mmdl2Image decodePublishedMmdl2(HostCoreRuntime rt) {
        OffHeapRegion reg = rt.vesselMmdl2RegionForTest();
        check(reg != null, "published MMD2 region present");
        VesselMmdl2Exporter.Header h = VesselMmdl2Exporter.decodeHeader(reg, 0L);
        byte[] raw = new byte[(int) h.totalBytes()];
        reg.getBytes(0L, raw, 0, raw.length);
        return VesselMmdl2Exporter.decode(raw);
    }

    private static void testVesselMmdl2FancyLeavesCacheAndBiomeReplace(Path tmp) throws Exception {
        ClassLoader cl = HostCoreRuntimeTest.class.getClassLoader();
        VesselMmdl2ExporterTest.V285SynFixture fx = new VesselMmdl2ExporterTest.V285SynFixture();
        VesselMmdl2ExporterTest.SynIdMapper prevStates = VesselMmdl2ExporterTest.V285SynBlock.BLOCK_STATE_REGISTRY;
        VesselMmdl2ExporterTest.V285SynRegistry prevReg = VesselMmdl2ExporterTest.V285SynBuiltIn.BLOCK;
        boolean prevCutout = VesselMmdl2ExporterTest.V285SynRenderTypes.renderCutout;
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v285-mmd2"), HostAbi.MC_1_21_1, true, false, false);
        try {
            VesselMmdl2ExporterTest.V285SynBlock.BLOCK_STATE_REGISTRY = fx.idMapper;
            VesselMmdl2ExporterTest.V285SynBuiltIn.BLOCK = fx.registry;
            VesselMmdl2ExporterTest.V285SynRenderTypes.renderCutout = false;
            rt.init(0L);
            HostDiagRing diag = rt.diagnostics();
            List<VesselMmdl2ExporterTest.SynBiome> forest = Collections.singletonList(
                new VesselMmdl2ExporterTest.SynBiome(0x79C05A, 0x59AE30, 0x3F76E4));

            // 1. Initial Fast export with empty biomes.
            check(rt.exportAndPublishVesselMmdl2(
                HostAbi.MC_1_21_1, fx.sym, cl, fx.modelManager, fx.blockColors, Collections.emptyList(), diag),
                "initial Fast export succeeds");
            checkEq(1, fx.modelManager.shaperCalls, "initial Fast export invokes ModelManager once");
            checkEq(0, rt.vesselMmdl2FancyLeaves(), "recorded fancyLeaves=0");
            VesselMmdl2Exporter.Mmdl2Image img1 = decodePublishedMmdl2(rt);
            checkEq(VesselMmdl2Exporter.PASS_SOLID,
                img1.state(VesselMmdl2ExporterTest.V285SynFixture.IDX_OAK_LEAVES).renderPass(),
                "published Fast oak_leaves is PASS_SOLID");

            // 2. Duplicate Fast empty-biome export hits sameModels cache.
            check(rt.exportAndPublishVesselMmdl2(
                HostAbi.MC_1_21_1, fx.sym, cl, fx.modelManager, fx.blockColors, Collections.emptyList(), diag),
                "duplicate Fast export succeeds");
            checkEq(1, fx.modelManager.shaperCalls, "duplicate Fast export skips ModelManager");

            // 3. Flipping fancyLeaves false -> true invalidates sameModels and forces fresh full export.
            VesselMmdl2ExporterTest.V285SynRenderTypes.renderCutout = true;
            check(rt.exportAndPublishVesselMmdl2(
                HostAbi.MC_1_21_1, fx.sym, cl, fx.modelManager, fx.blockColors, Collections.emptyList(), diag),
                "Fast -> Fancy export succeeds");
            checkEq(2, fx.modelManager.shaperCalls, "Fast -> Fancy invalidates sameModels");
            checkEq(1, rt.vesselMmdl2FancyLeaves(), "recorded fancyLeaves=1");
            VesselMmdl2Exporter.Mmdl2Image img2 = decodePublishedMmdl2(rt);
            checkEq(VesselMmdl2Exporter.PASS_CUTOUT_MIPPED,
                img2.state(VesselMmdl2ExporterTest.V285SynFixture.IDX_OAK_LEAVES).renderPass(),
                "published Fancy oak_leaves is PASS_CUTOUT_MIPPED");
            checkEq(0,
                img2.state(VesselMmdl2ExporterTest.V285SynFixture.IDX_OAK_LEAVES).flags()
                    & VesselMmdl2Exporter.STATE_FLAG_OPAQUE_FULL,
                "published Fancy oak_leaves clears STATE_FLAG_OPAQUE_FULL");

            // 4. Adding biomes while fancyLeaves stays true reuses prefix via replaceBiomes.
            check(rt.exportAndPublishVesselMmdl2(
                HostAbi.MC_1_21_1, fx.sym, cl, fx.modelManager, fx.blockColors, forest, diag),
                "join replaceBiomes succeeds");
            checkEq(2, fx.modelManager.shaperCalls, "replaceBiomes does not re-export models");
            VesselMmdl2Exporter.Mmdl2Image img3 = decodePublishedMmdl2(rt);
            checkEq(1L, img3.header().biomeCount(), "replaceBiomes updates biomeCount to 1");
            checkEq(VesselMmdl2Exporter.rgbToAbgr8(0x79C05A), img3.biome(0).grassAbgr8(),
                "replaceBiomes writes Forest grass color");
            VesselMmdl2Exporter.StateEntry grassSt = img3.state(VesselMmdl2ExporterTest.V285SynFixture.IDX_GRASS);
            checkEq(VesselMmdl2Exporter.TINT_GRASS,
                img3.quad((int) img3.variant((int) grassSt.firstVariant()).firstQuad()).tintChannel(),
                "grass_block keeps TINT_GRASS after replaceBiomes");

            // 5. Flipping fancyLeaves true -> false invalidates sameModels even with biomes present.
            VesselMmdl2ExporterTest.V285SynRenderTypes.renderCutout = false;
            check(rt.exportAndPublishVesselMmdl2(
                HostAbi.MC_1_21_1, fx.sym, cl, fx.modelManager, fx.blockColors, forest, diag),
                "Fancy -> Fast export succeeds");
            checkEq(3, fx.modelManager.shaperCalls, "Fancy -> Fast invalidates sameModels");
            checkEq(0, rt.vesselMmdl2FancyLeaves(), "recorded fancyLeaves=0 after toggle");
            VesselMmdl2Exporter.Mmdl2Image img4 = decodePublishedMmdl2(rt);
            checkEq(VesselMmdl2Exporter.PASS_SOLID,
                img4.state(VesselMmdl2ExporterTest.V285SynFixture.IDX_OAK_LEAVES).renderPass(),
                "toggled Fast oak_leaves returns to PASS_SOLID");

            // 6. Pre-join fancyLeavesOverride=1 while renderCutout=false avoids second full export on join.
            rt.beginResourceReload();
            rt.endResourceReload();
            VesselMmdl2ExporterTest.V285SynRenderTypes.renderCutout = false;
            check(rt.exportAndPublishVesselMmdl2(
                HostAbi.MC_1_21_1, fx.sym, cl, fx.modelManager, fx.blockColors, Collections.emptyList(), 1, diag),
                "pre-join override Fancy export succeeds");
            checkEq(4, fx.modelManager.shaperCalls, "pre-join override runs one full export");
            checkEq(1, rt.vesselMmdl2FancyLeaves(), "pre-join override records fancyLeaves=1");
            VesselMmdl2ExporterTest.V285SynRenderTypes.renderCutout = true;
            check(rt.exportAndPublishVesselMmdl2(
                HostAbi.MC_1_21_1, fx.sym, cl, fx.modelManager, fx.blockColors, forest, -1, diag),
                "post-allChanged join export succeeds");
            checkEq(4, fx.modelManager.shaperCalls, "post-allChanged join reuses pre-join Fancy prefix via replaceBiomes");
            VesselMmdl2Exporter.Mmdl2Image img5 = decodePublishedMmdl2(rt);
            checkEq(1L, img5.header().biomeCount(), "post-allChanged join appends Forest biome");
            checkEq(VesselMmdl2Exporter.PASS_CUTOUT_MIPPED,
                img5.state(VesselMmdl2ExporterTest.V285SynFixture.IDX_OAK_LEAVES).renderPass(),
                "post-allChanged join keeps oak_leaves PASS_CUTOUT_MIPPED");

            // 7. Failed setConfig preserves previously published OffHeapRegion and metadata untouched.
            OffHeapRegion prevRegion = rt.vesselMmdl2RegionForTest();
            b.rejectConfigKey = HostCoreRuntime.CFG_VESSEL_MMDL2_REGION;
            VesselMmdl2ExporterTest.V285SynRenderTypes.renderCutout = false;
            check(!rt.exportAndPublishVesselMmdl2(
                HostAbi.MC_1_21_1, fx.sym, cl, fx.modelManager, fx.blockColors, forest, diag),
                "rejected setConfig returns false");
            b.rejectConfigKey = null;
            check(rt.vesselMmdl2RegionForTest() == prevRegion, "rejected setConfig retains prior region");
            checkEq(VesselMmdl2Exporter.MAGIC, prevRegion.getInt(0L), "prior region header stays intact");
            checkEq(1, rt.vesselMmdl2FancyLeaves(), "rejected setConfig retains prior fancyLeaves=1");

            // 8. MinecraftAdapter21 pre-join Options.graphicsMode override and onTick Fast <-> Fancy refresh.
            rt.shutdown();
            MockBackend b2 = new MockBackend();
            b2.hooksMask = HostAbi.HOOK_VESSEL_TERRAIN_DRAW;
            HostCoreRuntime rt2 = new HostCoreRuntime(b2, tmp.resolve("v285-ad21"), HostAbi.MC_1_21_1, true, false, false);
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt2);
            try {
                rt2.loadMappings(fx.mvmapBytes);
                rt2.init(0L);
                ad.install();
                VesselMmdl2ExporterTest.V285SynOptions opts =
                    new VesselMmdl2ExporterTest.V285SynOptions(VesselMmdl2ExporterTest.V285SynGraphicsStatus.FANCY);
                VesselMmdl2ExporterTest.V285SynMinecraft mc =
                    new VesselMmdl2ExporterTest.V285SynMinecraft(opts, fx.modelManager, fx.blockColors);
                VesselMmdl2ExporterTest.V285SynRenderTypes.renderCutout = false;
                ad.onInit(mc, HostAbi.MC_1_21_1);
                int beforeAdCalls = fx.modelManager.shaperCalls;
                MinecraftAdapter21.onModelApplyTail(fx.modelManager, null);
                checkEq(beforeAdCalls + 1, fx.modelManager.shaperCalls, "adapter onModelApplyTail exports once");
                checkEq(1, rt2.vesselMmdl2FancyLeaves(), "adapter reads Options.graphicsMode=FANCY pre-join");
                // TitleScreen tick with FANCY unchanged does not re-export.
                ad.onTick(mc, HostAbi.MC_1_21_1);
                checkEq(beforeAdCalls + 1, fx.modelManager.shaperCalls, "adapter onTick skips when unchanged on title");
                // Enter world after LevelRenderer.allChanged set renderCutout=true; tick stays cached.
                VesselMmdl2ExporterTest.V285SynRenderTypes.renderCutout = true;
                mc.level = new Object();
                ad.onTick(mc, HostAbi.MC_1_21_1);
                checkEq(beforeAdCalls + 1, fx.modelManager.shaperCalls, "adapter onTick matches renderCutout=true in world");
                // Toggle Graphics to FAST in-game; next tick re-exports leaves as PASS_SOLID.
                VesselMmdl2ExporterTest.V285SynRenderTypes.renderCutout = false;
                opts.setGraphicsMode(VesselMmdl2ExporterTest.V285SynGraphicsStatus.FAST);
                ad.onTick(mc, HostAbi.MC_1_21_1);
                checkEq(beforeAdCalls + 2, fx.modelManager.shaperCalls, "adapter onTick re-exports on in-game Fast toggle");
                checkEq(0, rt2.vesselMmdl2FancyLeaves(), "adapter updates fancyLeaves=0 after in-game toggle");
                checkEq(VesselMmdl2Exporter.PASS_SOLID,
                    decodePublishedMmdl2(rt2).state(VesselMmdl2ExporterTest.V285SynFixture.IDX_OAK_LEAVES).renderPass(),
                    "adapter publishes PASS_SOLID oak_leaves after in-game toggle");
            } finally {
                ad.uninstall();
                rt2.shutdown();
            }
        } finally {
            rt.shutdown();
            VesselMmdl2ExporterTest.V285SynBlock.BLOCK_STATE_REGISTRY = prevStates;
            VesselMmdl2ExporterTest.V285SynBuiltIn.BLOCK = prevReg;
            VesselMmdl2ExporterTest.V285SynRenderTypes.renderCutout = prevCutout;
        }
    }

    private static void testIssues20And21S2cPollVanillaEffectsAndWarnOnce(Path tmp) throws Exception {
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_NET_S2C;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("i2021-sp"), HostAbi.MC_1_21_1, true, false, false);
        try {
            rt.init(0L);
            OffHeapRegion arena = rt.packetArena();
            check(arena != null, "i20: packetArena allocated");
            checkEq(0, countHook(b, HostAbi.HOOK_NET_S2C), "i20: no dispatch when S2C ring empty");
            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(0, countHook(b, HostAbi.HOOK_NET_S2C), "i20: client tick idle on empty S2C ring");

            // Push packet 1 directly to PACKET_S2C_OFF without setting pendingS2cNotify.
            long ch = Xxh64.hash("demo:sp_raw");
            long base0 = HostAbi.PACKET_S2C_OFF + HostAbi.RING_DATA_OFF;
            arena.putLong(base0, ch);
            arena.putInt(base0 + 8L, 0);
            arena.putInt(base0 + 12L, 3);
            arena.putBytes(base0 + HostAbi.PACKET_HEADER_BYTES, new byte[] { 1, 2, 3 }, 0, 3);
            long step = HostAbi.PACKET_HEADER_BYTES + 8L;
            arena.storeLongRelease(HostAbi.PACKET_S2C_OFF + HostAbi.RING_WRITE_OFF, step);

            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(1, countHook(b, HostAbi.HOOK_NET_S2C), "i20: raw S2C write triggers HOOK_NET_S2C on client tick");
            rt.onFrameBegin();
            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(1, countHook(b, HostAbi.HOOK_NET_S2C), "i20: unread S2C packet does not spin HOOK_NET_S2C");

            // Push packet 2 directly to PACKET_S2C_OFF; fires again on next frame.
            long base1 = base0 + step;
            arena.putLong(base1, ch);
            arena.putInt(base1 + 8L, 0);
            arena.putInt(base1 + 12L, 2);
            arena.putBytes(base1 + HostAbi.PACKET_HEADER_BYTES, new byte[] { 4, 5 }, 0, 2);
            arena.storeLongRelease(HostAbi.PACKET_S2C_OFF + HostAbi.RING_WRITE_OFF, step * 2L);
            rt.onFrameBegin();
            checkEq(2, countHook(b, HostAbi.HOOK_NET_S2C), "i20: second raw S2C write triggers HOOK_NET_S2C again");

            check(rt.popNetS2c("demo:sp_raw") != null, "i20: pop packet 1");
            check(rt.popNetS2c("demo:sp_raw") != null, "i20: pop packet 2");
            rt.onClientTick(null, HostAbi.MC_1_21_1);
            checkEq(2, countHook(b, HostAbi.HOOK_NET_S2C), "i20: drained S2C ring does not fire");

            // Unhandled server and client opcodes warn once per opcode (suppressed == 0, not repeated).
            rt.setServerCommandListener(null);
            rt.setClientCommandListener(null);
            byte[] chat = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CHAT, 0, new byte[] { 'h', 'i' }, 0, 2);
            byte[] exec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EXEC, 0, new byte[] { 'o', 'k' }, 0, 2);
            rt.rings().serverCmd.tryPush(chat, 0, chat.length);
            rt.rings().serverCmd.tryPush(chat, 0, chat.length);
            rt.rings().serverCmd.tryPush(exec, 0, exec.length);
            rt.drainServerCommands();
            rt.rings().clientCmd.tryPush(chat, 0, chat.length);
            rt.rings().clientCmd.tryPush(chat, 0, chat.length);
            rt.drainClientCommands();

            int srvChatWarn = 0;
            int srvExecWarn = 0;
            int cliChatWarn = 0;
            for (HostDiagRing.Entry e : rt.diagnostics().snapshot()) {
                if ("CMD_SERVER_UNHANDLED".equals(e.code())) {
                    check(e.severity() == HostDiagRing.Severity.WARN, "i21: CMD_SERVER_UNHANDLED severity WARN");
                    checkEq(0L, e.suppressed(), "i21: CMD_SERVER_UNHANDLED logged once per opcode without repeat");
                    if (e.message().contains("opcode=" + HostAbi.CMD_CHAT)) {
                        srvChatWarn++;
                    } else if (e.message().contains("opcode=" + HostAbi.CMD_EXEC)) {
                        srvExecWarn++;
                    }
                } else if ("CMD_CLIENT_UNHANDLED".equals(e.code())) {
                    check(e.severity() == HostDiagRing.Severity.WARN, "i21: CMD_CLIENT_UNHANDLED severity WARN");
                    checkEq(0L, e.suppressed(), "i21: CMD_CLIENT_UNHANDLED logged once per opcode without repeat");
                    if (e.message().contains("opcode=" + HostAbi.CMD_CHAT)) {
                        cliChatWarn++;
                    }
                }
            }
            checkEq(1, srvChatWarn, "i21: server CMD_CHAT unhandled warned once");
            checkEq(1, srvExecWarn, "i21: server CMD_EXEC unhandled warned once");
            checkEq(1, cliChatWarn, "i21: client CMD_CHAT unhandled warned once");
        } finally {
            rt.shutdown();
        }
    }

    private static void deleteRecursive(Path root) throws IOException {
        if (root == null || !Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.deleteIfExists(file);
                return FileVisitResult.CONTINUE;
            }
            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                Files.deleteIfExists(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}