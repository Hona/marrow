package com.marrow.hostcore;

import com.marrow.hostcore.SyntheticMvmap.MvEntry;
import com.marrow.bridge.MarrowBridge;
import com.marrow.bridge.VesselRuntime;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Pure Java 8 standalone test suite for {@link Mc21PatchPlan} and
 * {@link MinecraftAdapter21}.
 *
 * <p>Dumps the real {@code 1.21.1.mvmap} binary table via a temporary Blood
 * dumper workspace (deleted on exit), patches every single 1.21.1 target class
 * against {@code minecraft-1.21.1-client.jar} (resolved strictly via
 * {@code MARROW_PRISM_DIR}, {@code APPDATA}, or {@code HOME}), and verifies
 * them with JDK 24+ {@code java.lang.classfile.ClassFile#verify} ({@code 0}
 * {@code VerifyError}s). Also exercises every {@link MinecraftAdapter21} hook
 * and ABI v2 command path against a {@link SymbolTable}-bound fixture runtime.
 */
public final class MinecraftAdapter21Test {
    private static final String[] MC_1211_LIB_HINTS = {
        "com/google/guava/guava/32.1.2-jre/guava-32.1.2-jre.jar",
        "com/google/guava/failureaccess/1.0.2/failureaccess-1.0.2.jar",
        "com/google/guava/failureaccess/1.0.1/failureaccess-1.0.1.jar",
        "com/mojang/authlib/6.0.54/authlib-6.0.54.jar",
        "com/mojang/brigadier/1.3.10/brigadier-1.3.10.jar",
        "com/mojang/datafixerupper/8.0.16/datafixerupper-8.0.16.jar",
        "it/unimi/dsi/fastutil/8.5.12/fastutil-8.5.12.jar",
        "org/joml/joml/1.10.5/joml-1.10.5.jar",
        "org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3.jar",
        "org/lwjgl/lwjgl-glfw/3.3.3/lwjgl-glfw-3.3.3.jar",
        "org/lwjgl/lwjgl-opengl/3.3.3/lwjgl-opengl-3.3.3.jar",
        "org/slf4j/slf4j-api/2.0.9/slf4j-api-2.0.9.jar",
        "com/google/code/gson/gson/2.10.1/gson-2.10.1.jar",
        "io/netty/netty-buffer/4.1.97.Final/netty-buffer-4.1.97.Final.jar",
        "io/netty/netty-transport/4.1.97.Final/netty-transport-4.1.97.Final.jar",
        "io/netty/netty-common/4.1.97.Final/netty-common-4.1.97.Final.jar",
        "io/netty/netty-codec/4.1.97.Final/netty-codec-4.1.97.Final.jar",
        "org/apache/commons/commons-lang3/3.14.0/commons-lang3-3.14.0.jar"
    };

    private static int passed;
    private static int failed;

    private MinecraftAdapter21Test() {}

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors("synthetic gbuffer failure", "synthetic vm error", "MC_FONT_MISSING: ",
            "Duplicate block registry name 'mod_a:one'", "Duplicate item registry name 'mod:a'",
            "MC21 rejecting item write: unresolved metaId=0x1", "unreadable patch",
            "HWA_META_NO_HOST_PATCH: Rejecting drop with metaId=0x1",
            "wrapCustomPayloadCodecMap (#1): java.lang.IllegalStateException: boom",
            "wrapCustomPayloadCodecMap (#2): java.lang.OutOfMemoryError: fatal");
        Path explicitMvmap = null;
        boolean requireReal = "1".equals(System.getenv("MARROW_REQUIRE_MC21"));
        for (int i = 0; i < args.length; i++) {
            if ("--mvmap".equals(args[i]) && i + 1 < args.length) {
                explicitMvmap = Paths.get(args[++i]);
            } else if ("--require-real".equals(args[i])) {
                requireReal = true;
            }
        }

        Path repoRoot = BloodMvmapDump.findRepoRoot();
        testStaticHygiene(repoRoot);
        testEmptyMvmapFailsClosed();
        testStaticHelpers();
        testAdapterRuntimeIntegration();
        testGbufferBridgeAndRuntimeWiring();
        testMetaRejectGbufferFrameAndDuplicateRegistryRows();
        testShadowPassAndCreativeTabSync();
        testWorldActionsDirtyGateAndHideGui();
        testRenderLayersAndJeiTransfer();
        testGbufReloadF1HeldItemAndHideGuiRetry();
        testJeiDefaultsOffhandScopeAndSenderDeferral();
        testVesselReadersRenderDistAndLocalS2c();
        testPackRepositoryWrapExecution();
        testDefaultsKnownPackRemoveVetoAndEffectSync();
        testFogSkyEffectsAndBlockInteractDefId();
        testCommandVetoCombatChunkUseOnAndCreative();
        testVesselWireupHeldMetaAndCommittedBreak21();
        testShadowMatrixGuardEntityChunkKeybindAndNetBridge21();
        testPortBusSerializerContractAndBroadcastDedup21();
        testOpaquePortBusRebuildAndResolverEpoch21();
        testCodecMapWrapDropSuppressionAndScreenWorldSwitch21();
        testScreenClosePauseBlockColorsAndPatchCache21();
        testVanillaChunkEntityAttrib21EndToEndWiring();
        testPlacementFaceOverlayInputAndBlockStates21();
        testTerrainMdiAndScreenFlags21();
        testHeadlessGlfwAndLayeredEscape21();
        testKeyMappingPatchLightRetryAndGuiScaleFallback21();
        testWorldLoadAccelAndBudgetedIngest21();
        testWorldStemPrewarmerAndEmptyLight21();
        testSlowFrameJavaAndPlayerJoinMark21();
        testLightmapLatchGuardAndInvalidation21();
        testRealMvmapAndJarVerification(repoRoot, explicitMvmap, requireReal);

        System.out.println("[MinecraftAdapter21Test] passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // -------------------------------------------------------------------------
    // 1. Static hygiene (zero em dashes, zero obfuscated literals in main code)
    // -------------------------------------------------------------------------

    private static void testStaticHygiene(Path repoRoot) throws IOException {
        if (repoRoot == null) {
            return;
        }
        String[] files = {
            "host/src/main/java/com/marrow/hostcore/Mc21PatchPlan.java",
            "host/src/main/java/com/marrow/hostcore/MinecraftAdapter21.java"
        };
        String[] forbiddenLiterals = {
            "\"aur\"", "\"arr\"", "\"aru\"", "\"fgo\"", "\"gex\"",
            "\"fgp\"", "\"fgn\"", "\"fhy\"", "\"azx\"", "\"dte\"",
            "\"gst\"", "\"aqu\"", "\"aqv\"", "\"aqw\"", "\"ger\"",
            "\"fam\"", "\"ezv\"", "\"ges\""
        };
        for (String rel : files) {
            Path p = repoRoot.resolve(rel);
            check(Files.isRegularFile(p), "exists: " + rel);
            String src = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            check(src.indexOf('\u2014') < 0, rel + " has no em dash");
            String forbiddenCatch = "catch (Throwable " + "ignored)";
            check(!src.contains(forbiddenCatch), rel + " has no silent " + forbiddenCatch);
            check(!src.contains(":\\Users\\"), rel + " has no hardcoded user path");
            for (String lit : forbiddenLiterals) {
                check(!src.contains(lit), rel + " has no inline obfuscated literal " + lit);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 2. Empty MVMAP fails closed (no silent fallback to obfuscated names)
    // -------------------------------------------------------------------------

    private static void testEmptyMvmapFailsClosed() throws IOException {
        byte[] empty = SyntheticMvmap.encode(SymbolTable.MC_1_21_1, Collections.<MvEntry>emptyList());
        SymbolTable st = SymbolTable.parse(empty);
        HostDiagRing diag = new HostDiagRing();
        Mc21PatchPlan plan = Mc21PatchPlan.resolve(st, true, false, diag);
        checkEq(0, plan.targetClassCount(), "empty MVMAP targets 0 classes");
        checkEq(0, plan.totalHooks(), "empty MVMAP resolves 0 hooks");
        check(plan.hasMissingRequired(), "empty MVMAP reports missing required hooks");
        check(plan.unresolvedRequired().size() >= 25, "empty MVMAP lists all missing required hooks");
        check(diag.totalRecorded() > 0L, "empty MVMAP logs unresolved entries to HostDiagRing");
    }

    private static void testGbufferBridgeAndRuntimeWiring() throws Exception {
        MarrowBridge.GbufferListener prev = MarrowBridge.gbufferListener;
        MarrowBridge.resetErrorsForTest();
        Path tmp = Files.createTempDirectory("marrow-gb-rt-");
        HostCoreRuntime rt = null;
        try {
            MarrowBridge.setGbufferListener(null);
            MarrowBridge.onGbufferPhase(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, true);
            MarrowBridge.onGbufferTerrainPass(0, true);
            MarrowBridge.onGbufferRenderType("solid", true);
            checkEq(0L, MarrowBridge.errorCount(), "null gbufferListener records 0 errors");

            final List<String> events = new ArrayList<String>();
            MarrowBridge.setGbufferListener(new MarrowBridge.GbufferListener() {
                @Override
                public void onGbufferPhase(int stage, boolean enter) {
                    events.add("P:" + stage + ":" + enter);
                }
                @Override
                public void onGbufferRenderType(Object renderTypeOrName, boolean enter) {
                    events.add("R:" + renderTypeOrName + ":" + enter);
                }
            });
            MarrowBridge.onGbufferTerrainPass(0, true);
            MarrowBridge.onGbufferTerrainPass(1, false);
            MarrowBridge.onGbufferRenderType("translucent", true);
            checkEq("P:14:true", events.get(0), "pass 0 maps to STAGE_GBUFFERS_TERRAIN (14)");
            checkEq("P:23:false", events.get(1), "pass 1 maps to STAGE_GBUFFERS_WATER (23)");
            checkEq("R:translucent:true", events.get(2), "onGbufferRenderType forwards object");

            MarrowBridge.setGbufferListener(new MarrowBridge.GbufferListener() {
                @Override
                public void onGbufferPhase(int stage, boolean enter) {
                    throw new IllegalStateException("synthetic gbuffer failure");
                }
            });
            MarrowBridge.onGbufferPhase(11, true);
            checkEq(1L, MarrowBridge.errorCount(), "gbuffer RuntimeException reported via reportError");

            MarrowBridge.setGbufferListener(new MarrowBridge.GbufferListener() {
                @Override
                public void onGbufferRenderType(Object obj, boolean enter) {
                    throw new OutOfMemoryError("synthetic vm error");
                }
            });
            boolean vmThrown = false;
            try {
                MarrowBridge.onGbufferRenderType("solid", true);
            } catch (VirtualMachineError expected) {
                vmThrown = true;
            }
            check(vmThrown, "gbuffer VirtualMachineError is rethrown");
            MarrowBridge.setGbufferListener(null);

            MockBackend backend = new MockBackend();
            rt = new HostCoreRuntime(backend, tmp, HostAbi.MC_1_21_1, true, false, false);
            rt.installIntoBridge();
            check(!rt.gbufferBridge().isEnabled(), "gbufferBridge starts disabled");
            check(MarrowBridge.gbufferListener == null, "gbufferListener stays null while disabled");

            int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 101;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_WATER] = 102;
            progs[ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC] = 103;
            rt.setGbufferShaderPrograms(true, progs, 10, 20, 2048, 30, 31, 32);
            check(rt.gbufferBridge().isEnabled(), "gbufferBridge enabled via setGbufferShaderPrograms");
            checkEq(2048, rt.gbufferBridge().getShadowResolution(), "shadow resolution propagated");
            checkEq(101, rt.gbufferBridge().getResolvedProgramId(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN),
                "terrain program propagated");
            check(MarrowBridge.gbufferListener != null, "gbufferListener attached when enabled");
            checkEq(10, rt.hostFrame().getInt(HostAbi.HF_GBUFFER_FBO), "HF_GBUFFER_FBO updated");
            checkEq(20, rt.hostFrame().getInt(HostAbi.HF_SHADOW_FBO), "HF_SHADOW_FBO updated");
            checkEq(32, rt.hostFrame().getInt(HostAbi.HF_DEPTHTEX1), "HF_DEPTHTEX1 updated");

            MarrowBridge.onGbufferPhase(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, true);
            checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, rt.gbufferBridge().getCurrentStage(),
                "onGbufferPhase enter sets current stage");
            MarrowBridge.onGbufferPhase(ShaderGbufferBridge.STAGE_GBUFFERS_SKYBASIC, false);
            checkEq(ShaderGbufferBridge.STAGE_NONE, rt.gbufferBridge().getCurrentStage(),
                "onGbufferPhase exit restores STAGE_NONE");

            MarrowBridge.onGbufferRenderType("OPAQUE", true);
            checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN, rt.gbufferBridge().getCurrentStage(),
                "OPAQUE group maps to STAGE_GBUFFERS_TERRAIN");
            MarrowBridge.onGbufferRenderType("OPAQUE", false);
            MarrowBridge.onGbufferRenderType("TRANSLUCENT", true);
            checkEq(ShaderGbufferBridge.STAGE_GBUFFERS_WATER, rt.gbufferBridge().getCurrentStage(),
                "TRANSLUCENT group maps to STAGE_GBUFFERS_WATER");
            MarrowBridge.onGbufferRenderType("TRANSLUCENT", false);
            MarrowBridge.onGbufferRenderType(null, true);
            checkEq(ShaderGbufferBridge.STAGE_NONE, rt.gbufferBridge().getCurrentStage(),
                "null render type is ignored");

            rt.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
            check(!rt.gbufferBridge().isEnabled(), "gbufferBridge disabled when Off");
            check(MarrowBridge.gbufferListener == null, "gbufferListener cleared when Off");
            checkEq(30, rt.hostFrame().getInt(HostAbi.HF_MAIN_COLOR_TEX),
                "main color tex not cleared when shaderpack disabled");

            rt.setGbufferShaderPrograms(true, progs, 10, 20, 1024, 0, 0, 0);
            check(MarrowBridge.gbufferListener != null, "gbufferListener re-attached");
            rt.shutdown();
            check(!rt.gbufferBridge().isEnabled(), "gbufferBridge disabled on shutdown");
            check(MarrowBridge.gbufferListener == null, "gbufferListener cleared on shutdown");
            rt.setGbufferShaderPrograms(true, progs, 10, 20, 1024, 0, 0, 0);
            check(!rt.gbufferBridge().isEnabled(), "gbufferBridge stays disabled after shutdown");
            check(MarrowBridge.gbufferListener == null, "gbufferListener stays null after shutdown");
        } finally {
            if (rt != null) {
                rt.shutdown();
            }
            MarrowBridge.setGbufferListener(prev);
            MarrowBridge.resetErrorsForTest();
            HostSuite.tryDeleteTree(tmp);
        }
    }

    private static void testMetaRejectGbufferFrameAndDuplicateRegistryRows() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-w8-hcad-");
        MarrowBridge.Dispatcher prevDisp = MarrowBridge.dispatcher;
        MarrowBridge.Hooks17 prevHooks17 = MarrowBridge.hooks17;
        long prevMask = MarrowBridge.activeHooksMask;
        MarrowBridge.GbufferListener prevGb = MarrowBridge.gbufferListener;
        try {
            // 1. MarrowBridge.onWorldEvent lifecycle gate (bits 25/26) open even when activeHooksMask == 0.
            final AtomicInteger worldEvents = new AtomicInteger();
            MarrowBridge.activeHooksMask = 0L;
            MarrowBridge.hooks17 = null;
            MarrowBridge.dispatcher = new MarrowBridge.Dispatcher() {
                @Override public int onHook(long b) { return 0; }
                @Override public void onInit(Object mc, int t) {}
                @Override public void onTick(Object mc, int t) {}
                @Override public void onShutdown(Object mc) {}
                @Override public void onResize(Object tgt, int w, int h) {}
                @Override public void onFrameBegin(Object mc) {}
                @Override public void onFrameEnd(Object mc) {}
                @Override public void onWorldPost(Object tgt, Object mv, Object p, int t) {}
                @Override public void onHud(Object tgt, float pt, int t) {}
                @Override public void onServerTick(Object s) {}
                @Override public void onPlayerJoin(Object p) {}
                @Override public void onPlayerLeave(Object p) {}
                @Override public void onNetC2S(Object pkt) {}
                @Override public void onWorldEvent(int bit, Object s, int t) { worldEvents.incrementAndGet(); }
            };
            MarrowBridge.onWorldEvent(25, "srv", HostAbi.MC_1_7_10);
            MarrowBridge.onWorldEvent(26, "srv", HostAbi.MC_1_7_10);
            checkEq(2, worldEvents.get(), "W8 #19: onWorldEvent(25/26) fires when activeHooksMask == 0");
            MarrowBridge.onWorldEvent(10, "srv", HostAbi.MC_1_21_1);
            checkEq(2, worldEvents.get(), "W8 #19: non-lifecycle bit still gated when hooks17 == null");

            // 2. #10 (MC 1.21.1): non-zero metaId / META_ID_INVALID / cached patch w/o apply handle rejected (INV_META_REJECT).
            {
                MockBackend b = new MockBackend();
                HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("rt21_10"), HostAbi.MC_1_21_1, true, false, false);
                rt.loadMappings(buildFakeMvmap());
                rt.init();
                MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
                ad.install();
                try {
                    FakeItem diamond = new FakeItem("minecraft:diamond");
                    FakeReg.ITEM.register("minecraft:diamond", diamond);
                    long dHash = Xxh64.hash("minecraft:diamond");
                    FakeLevel ow = new FakeLevel("minecraft:overworld", false);
                    FakeSrv srv = new FakeSrv(ow, Collections.singletonList(ow));
                    FakePlayer p = new FakePlayer(42, new UUID(9L, 8L), "Steve", ow, 0, 64, 0, 0, 0, 0);
                    p.inv.set(0, new FakeStack(diamond, 2));
                    srv.plist.players.add(p);
                    MarrowBridge.onPlayerJoin(p);
                    MarrowBridge.onServerTick(srv);

                    int interned = rt.componentBridge().internPatch(Collections.singletonList(
                        ComponentInternBridge.ComponentEntry.present("minecraft:damage", new byte[] { 5 })));
                    check(interned != 0, "W8 #10: interned non-zero metaId");

                    // 2a. Uncached non-zero metaId without modern patch bridge -> reject, do NOT write bare stack.
                    byte[] cmd1 = PlayerInvSync.encodeSetPlayerSlotCmd(0, 9, dHash, 42L, interned);
                    pushCmd(rt.rings().serverCmd, HostAbi.CMD_SET_PLAYER_SLOT, 0, cmd1);
                    rt.drainServerCommands();
                    checkEq(2, p.inv.get(0).count, "W8 #10: unknown metaId without bridge rejected (slot untouched)");
                    check(countDiag(rt.diagnostics(), "INV_META_REJECT") >= 1, "W8 #10: INV_META_REJECT logged");

                    // 2b. Cached patch present in hostPatchByMetaId but apply handle absent -> reject, no bare stack.
                    int beforeReject = countDiag(rt.diagnostics(), "INV_META_REJECT");
                    Field fCache = HostSuite.privateField(MinecraftAdapter21.class, "hostPatchByMetaId");
                    @SuppressWarnings("unchecked")
                    Map<Integer, Object> cacheMap = (Map<Integer, Object>) fCache.get(ad);
                    cacheMap.put(Integer.valueOf(interned), new Object());
                    byte[] cmd2 = PlayerInvSync.encodeSetPlayerSlotCmd(0, 11, dHash, 42L, interned);
                    pushCmd(rt.rings().serverCmd, HostAbi.CMD_SET_PLAYER_SLOT, 0, cmd2);
                    rt.drainServerCommands();
                    checkEq(2, p.inv.get(0).count, "W8 #10: cached patch w/o apply handle rejected (slot untouched)");
                    check(countDiag(rt.diagnostics(), "INV_META_REJECT") > beforeReject,
                        "W8 #10: INV_META_REJECT logged on failed cached patch apply");

                    // 2c. metaId == META_ID_INVALID rejected via buildItemStack directly.
                    int beforeInv = countDiag(rt.diagnostics(), "INV_META_REJECT");
                    Field fHnd = HostSuite.privateField(MinecraftAdapter21.class, "handles");
                    Object hndObj = fHnd.get(ad);
                    Method mBuild = MinecraftAdapter21.class.getDeclaredMethod(
                        "buildItemStack", hndObj.getClass(), long.class, int.class, int.class);
                    mBuild.setAccessible(true);
                    Object builtInv = mBuild.invoke(ad, hndObj, Long.valueOf(dHash), Integer.valueOf(3),
                        Integer.valueOf(ComponentInternBridge.META_ID_INVALID));
                    check(builtInv == null, "W8 #10: META_ID_INVALID returns null");
                    check(countDiag(rt.diagnostics(), "INV_META_REJECT") > beforeInv,
                        "W8 #10: INV_META_REJECT logged for META_ID_INVALID");

                    // 2d. metaId == 0 succeeds.
                    byte[] cmd0 = PlayerInvSync.encodeSetPlayerSlotCmd(0, 7, dHash, 42L, 0);
                    pushCmd(rt.rings().serverCmd, HostAbi.CMD_SET_PLAYER_SLOT, 0, cmd0);
                    rt.drainServerCommands();
                    checkEq(7, p.inv.get(0).count, "W8 #10: metaId == 0 still writes bare stack");

                    // 2e. #7 ShaderGbufferBridge frame forwarding on MC 1.21.1.
                    check(!rt.gbufferBridge().isInFrame(), "W8 #7 (21): gbuffer not in frame initially");
                    ad.onFrameBegin(null);
                    check(!rt.gbufferBridge().isInFrame(), "W8 #7 (21): disabled gbuffer ignores onFrameBegin");
                    ad.onFrameEnd(null);
                    int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                    progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 11;
                    rt.setGbufferShaderPrograms(true, progs, 1, 0, 1024, 0, 0, 0);
                    ad.onFrameBegin(null);
                    check(rt.gbufferBridge().isInFrame(), "W8 #7 (21): enabled gbuffer enters frame on onFrameBegin");
                    ad.onFrameEnd(null);
                    check(!rt.gbufferBridge().isInFrame(), "W8 #7 (21): enabled gbuffer exits frame on onFrameEnd");
                    rt.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
                } finally {
                    ad.uninstall();
                    rt.shutdown();
                }
            }

            // 3. #5 + N2 (MC 1.21.1): multi-clot MCNT cumulative defId offsets + MCNT_DUP_NAME + row failure retry.
            {
                W8Reg21.reset();
                W8Rl21.failFlaky = true;
                byte[] mcnt0 = buildMcntV1(
                    new String[] { "mod_a:one", "mod_a:two" },
                    new String[] { "mod_a:item_one" },
                    new int[] { ItemDef88.ITEM_PLAIN },
                    new int[] { 64 },
                    new int[] { 0 });
                byte[] mcnt1 = buildMcntV1(
                    new String[] { "mod_b:flaky", "MOD_A:ONE" },
                    new String[] { "mod_b:item_two", "MOD_A:ITEM_ONE" },
                    new int[] { ItemDef88.ITEM_PLAIN, ItemDef88.ITEM_PLAIN },
                    new int[] { 16, 32 },
                    new int[] { 0, 0 });
                Path c0 = writeClotWithMcnt(tmp.resolve("mod_a.clot"), mcnt0);
                Path c1 = writeClotWithMcnt(tmp.resolve("mod_b.clot"), mcnt1);

                MockBackend b = new MockBackend();
                HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("rt21_n2"), HostAbi.MC_1_21_1, true, false, false);
                rt.loadMappings(buildW8Reg21Mvmap());
                rt.mountClots(Arrays.asList(c0, c1));
                MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
                ad.install();
                try {
                    ClassLoader tcl = MinecraftAdapter21Test.class.getClassLoader();
                    Field fPcl = HostSuite.privateField(MinecraftAdapter21.class, "proxyClassLoader");
                    Field fPbc = HostSuite.privateField(MinecraftAdapter21.class, "proxyBlockClass");
                    Field fPic = HostSuite.privateField(MinecraftAdapter21.class, "proxyItemClass");
                    fPcl.set(ad, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
                    fPbc.set(ad, W8ProxyBlk21.class);
                    fPic.set(ad, W8ProxyItm21.class);

                    Field fDone = HostSuite.privateField(MinecraftAdapter21.class, "contentRegistered");

                    // First attempt: mod_b:flaky fails ResourceLocation.tryParse (returns null) -> not sticky complete.
                    ad.onRegisterContent(0);
                    check(!fDone.getBoolean(ad), "W8 #5 (21): contentRegistered stays false after row failure");
                    check(countDiag(rt.diagnostics(), "MCNT_REG_ROW_FAIL") >= 1,
                        "W8 #5 (21): MCNT_REG_ROW_FAIL logged");
                    check(countDiag(rt.diagnostics(), "MCNT_DUP_NAME") >= 2,
                        "W8 N2 (21): MCNT_DUP_NAME logged for duplicate block and item");
                    check(ProxyItemFactory.getItemDef(0) != null && "mod_a:item_one".equals(ProxyItemFactory.getItemDef(0).id),
                        "W8 N2 (21): item defId 0 is mod_a:item_one");
                    check(ProxyItemFactory.getItemDef(1) != null && "mod_b:item_two".equals(ProxyItemFactory.getItemDef(1).id),
                        "W8 N2 (21): item defId 1 is mod_b:item_two (cumulative offset, not 0)");
                    checkEq(2, rt.itemDefs().length, "W8 N2 (21): duplicate item rejected (2 unique items)");
                    checkEq(2, W8Reg21.BLOCK.byId.size(), "W8 #5 (21): 2 valid blocks registered on attempt 1");
                    checkEq(0, ((W8ProxyBlk21) W8Reg21.BLOCK.byId.get("mod_a:one")).defId, "W8 N2 (21): mod_a:one defId=0");
                    checkEq(1, ((W8ProxyBlk21) W8Reg21.BLOCK.byId.get("mod_a:two")).defId, "W8 N2 (21): mod_a:two defId=1");
                    checkEq(0, ((W8ProxyItm21) W8Reg21.ITEM.byId.get("mod_a:item_one")).defId, "W8 N2 (21): mod_a:item_one defId=0");
                    checkEq(1, ((W8ProxyItm21) W8Reg21.ITEM.byId.get("mod_b:item_two")).defId, "W8 N2 (21): mod_b:item_two defId=1");
                    int regCallsBefore = W8Reg21.registerCalls;

                    // Second attempt: mod_b:flaky succeeds; no duplicate registrations of prior rows; sticky complete.
                    W8Rl21.failFlaky = false;
                    ad.onRegisterContent(0);
                    check(fDone.getBoolean(ad), "W8 #5 (21): contentRegistered becomes true after retry succeeds");
                    check(W8Reg21.BLOCK.byId.containsKey("mod_b:flaky"), "W8 #5 (21): flaky block registered on retry");
                    checkEq(3, W8Reg21.BLOCK.byId.size(), "W8 #5/N2 (21): 3 unique blocks registered total");
                    checkEq(2, ((W8ProxyBlk21) W8Reg21.BLOCK.byId.get("mod_b:flaky")).defId, "W8 N2 (21): mod_b:flaky defId=2 (cumulative offset)");
                    checkEq(regCallsBefore + 1, W8Reg21.registerCalls, "W8 #5 (21): retry is idempotent (only 1 new register call)");
                    check(ad.vanillaPortBusBridge() != null, "W8 #7 (21): vanillaPortBusBridge() initialized");
                    check(ad.onServerCommand(HostAbi.CMD_STORAGE_TRANSFER, 0, new byte[4], 0, 4),
                        "W8 #7 (21): short CMD_STORAGE_TRANSFER handled");
                    check(countDiag(rt.diagnostics(), "MC21_CMD_STORAGE_SHORT") >= 1,
                        "W8 #7 (21): MC21_CMD_STORAGE_SHORT logged");

                    // Verify VCAT publish on init.
                    ad.onInit(new W8Rl21("minecraft:mc"), HostAbi.MC_1_21_1);
                    String vcatHex = b.configs.get(VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX);
                    check(vcatHex != null && !vcatHex.isEmpty(), "W8 #7 (21): VCAT hex published on init");
                    if (vcatHex != null && !vcatHex.isEmpty()) {
                        List<VanillaRegistryCatalog.CatalogEntry> decoded =
                            VanillaRegistryCatalog.decode(VanillaRegistryCatalog.decodeHex(vcatHex));
                        check(decoded.size() >= 2, "W8 #7 (21): decoded VCAT has >= 2 items: " + decoded.size());
                    }
                } finally {
                    ad.uninstall();
                    rt.shutdown();
                    ProxyItemFactory.clearItemDefs();
                }
            }

            // 4. #19 + N5 + N2 + #7 (MC 1.7.10): pre-chunk WorldIdMap17 reconcile, plain ItemBlock replacement, VCAT, VPBUS, Gbuffer.
            {
                W8Block17.reset();
                Path savesDir = tmp.resolve("saves17");
                Path worldDir = savesDir.resolve("world_alpha");
                Files.createDirectories(worldDir);
                WorldIdMap17 saved = new WorldIdMap17();
                saved.reconcileBlocks(Arrays.asList("mod:tomb", "mod:z")); // mod:tomb=176, mod:z=177
                saved.writeFile(Paths.get(WorldIdMap17.buildRemapPath(worldDir.toString())));

                byte[] mcntA = buildMcntV1(
                    new String[] { "mod:a" },
                    new String[] { "mod:a" },
                    new int[] { ItemDef88.ITEM_BLOCK_ITEM },
                    new int[] { 16 },
                    new int[] { 0 });
                byte[] mcntB = buildMcntV1(
                    new String[] { "mod:z", "MOD:A" },
                    new String[] { "mod:z_ingot", "MOD:A" },
                    new int[] { ItemDef88.ITEM_PLAIN, ItemDef88.ITEM_PLAIN },
                    new int[] { 32, 64 },
                    new int[] { 0, 0 });
                Path clotA = writeClotWithMcnt(tmp.resolve("mc17_a.clot"), mcntA);
                Path clotB = writeClotWithMcnt(tmp.resolve("mc17_b.clot"), mcntB);

                MockBackend b = new MockBackend();
                b.hooksMask = 0L; // activeHooksMask intentionally 0 to verify #19 gate is open!
                HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("rt17_w8"), HostAbi.MC_1_7_10, true, false, false);
                rt.loadMappings(buildW8Mc17Mvmap());
                rt.mountClots(Arrays.asList(clotA, clotB));
                rt.init(0L);
                MinecraftAdapter17 ad17 = new MinecraftAdapter17(rt);
                ad17.bindClassLoader(MinecraftAdapter21Test.class.getClassLoader());
                ad17.install();
                try {
                    ClassLoader cl = MinecraftAdapter21Test.class.getClassLoader();
                    ad17.onRegisterBlocks(cl);
                    check(countDiag(rt.diagnostics(), "MCNT_DUP_NAME") >= 2,
                        "W8 N2 (17): MCNT_DUP_NAME logged for duplicate block and item");
                    check(ProxyItemFactory.getItemDef(0) != null && "mod:a".equals(ProxyItemFactory.getItemDef(0).id),
                        "W8 N2 (17): item defId 0 is mod:a");
                    check(ProxyItemFactory.getItemDef(1) != null && "mod:z_ingot".equals(ProxyItemFactory.getItemDef(1).id),
                        "W8 N2 (17): item defId 1 is mod:z_ingot (cumulative offset)");

                    Object blkA = W8Block17.BLOCK_REG.a("mod:a");
                    Object blkZ = W8Block17.BLOCK_REG.a("mod:z");
                    check(blkA != null && blkZ != null, "W8 N2 (17): both unique blocks registered");
                    int initIdA = W8Block17.BLOCK_REG.b(blkA);
                    int initIdZ = W8Block17.BLOCK_REG.b(blkZ);
                    checkEq(176, initIdA, "W8 #19 (17): initial fresh mod:a gets 176");
                    checkEq(177, initIdZ, "W8 #19 (17): initial fresh mod:z gets 177");

                    // Simulate vanilla adb.l() inserting a plain ItemBlock for mod:a before onRegisterItems runs.
                    W8ItemBlock17 plainIb = new W8ItemBlock17((W8Block17) blkA);
                    W8Block17.ITEM_REG.a(initIdA, "mod:a", plainIb);

                    ad17.onRegisterItems(cl);
                    Object regItemA = W8Block17.ITEM_REG.a("mod:a");
                    check(regItemA != null && regItemA != plainIb && regItemA.getClass() != W8ItemBlock17.class,
                        "W8 N5 (17): plain ItemBlock replaced by ProxyBlockItem subclass");
                    checkEq(16, ((W8Item17) regItemA).maxStack, "W8 N5 (17): ProxyBlockItem has maxStack=16 from ItemDef88");
                    check(countDiag(rt.diagnostics(), "MC17_BLOCKITEMS_REPLACED_PROXY") >= 1,
                        "W8 N5 (17): MC17_BLOCKITEMS_REPLACED_PROXY logged");

                    // #19: Fire onWorldBeforeChunksLoad(server, "world_alpha") while activeHooksMask == 0!
                    // Saved map has mod:tomb=176 (tombstoned), mod:z=177 -> mod:z stays 177, mod:a shifts 176 -> 178, slot 176 cleared!
                    MarrowBridge.activeHooksMask = 0L;
                    W8Server17 srv17 = new W8Server17(savesDir.toFile(), worldDir.toFile());
                    MarrowBridge.onWorldBeforeChunksLoad(srv17, "world_alpha");
                    checkEq(177, rt.worldIdMap17().blockId("mod:z"), "W8 #19 (17): mod:z preserved at 177");
                    checkEq(178, rt.worldIdMap17().blockId("mod:a"), "W8 #19 (17): mod:a allocated 178 (skipping tombstoned 176)");
                    check(W8Block17.BLOCK_REG.a(178) == blkA, "W8 #19 (17): blockRegistry[178] remapped to mod:a");
                    check(W8Block17.BLOCK_REG.a(176) == null, "W8 #19 (17): vacated blockRegistry[176] cleared");
                    check(W8Block17.ITEM_REG.a(178) == regItemA, "W8 #19 (17): itemRegistry[178] remapped to mod:a ProxyBlockItem");
                    check(countDiag(rt.diagnostics(), "MC17_WORLD_RECONCILED_PRE_CHUNK") == 1,
                        "W8 #19 (17): MC17_WORLD_RECONCILED_PRE_CHUNK logged");
                    check(!Files.exists(worldDir.resolve("session.lock")),
                        "W8 #19 (17): pre-chunk reconcile did not touch session.lock");

                    // Subsequent onWorldEvent(25) for the same world does not re-remap or crash.
                    int preRemapCount = countDiag(rt.diagnostics(), "MC17_REGISTRY_REMAPPED");
                    MarrowBridge.onWorldEvent(25, srv17, HostAbi.MC_1_7_10);
                    checkEq(preRemapCount, countDiag(rt.diagnostics(), "MC17_REGISTRY_REMAPPED"),
                        "W8 #19 (17): onWorldEvent(25) after pre-chunk load skips duplicate reconcile");

                    // #7 VCAT on 1.7.10 (published during handleWorldLoad above).
                    String vcat17 = b.configs.get(VanillaRegistryCatalog.CONFIG_KEY_VCAT_HEX);
                    check(vcat17 != null && !vcat17.isEmpty(), "W8 #7 (17): VCAT hex published");

                    // #7 CMD_STORAGE_TRANSFER + queryVanillaPort on 1.7.10 via VanillaPortBusBridge.
                    W8Item17 coal = new W8Item17();
                    W8Block17.ITEM_REG.a(263, "minecraft:coal", coal);
                    ad17.registerItemBinding(99, "minecraft:coal", 263, coal);
                    W8Chest17 chest = new W8Chest17(3);
                    srv17.world.tile = chest;
                    byte[] xfer = encodeStorageTransfer(0, 1, 64, 2, VanillaPortBusBridge.FACE_UP, 0, 0, 10L, "minecraft:coal");
                    check(ad17.onServerCommand(HostAbi.CMD_STORAGE_TRANSFER, 0, xfer, 0, xfer.length),
                        "W8 #7 (17): CMD_STORAGE_TRANSFER accepted");
                    checkEq(10L, ad17.lastStorageTransferMoved(), "W8 #7 (17): inserted 10 coal via VanillaPortBusBridge");
                    checkEq(10, chest.slots[0].b, "W8 #7 (17): chest slot 0 holds 10 coal");
                    VanillaPortBusBridge.ContainerSummary sum = ad17.queryVanillaPort(0, 1, 64, 2, VanillaPortBusBridge.FACE_UP);
                    checkEq(10L, sum.countMatching("minecraft:coal", 0, false), "W8 #7 (17): queryVanillaPort reports 10 coal");

                    // #7 ShaderGbufferBridge frame hooks on 1.7.10.
                    int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                    progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 17;
                    rt.setGbufferShaderPrograms(true, progs, 2, 0, 1024, 0, 0, 0);
                    ad17.onFrameBegin(null);
                    check(rt.gbufferBridge().isInFrame(), "W8 #7 (17): gbuffer enters frame on onFrameBegin");
                    ad17.onFrameEnd(null);
                    check(!rt.gbufferBridge().isInFrame(), "W8 #7 (17): gbuffer exits frame on onFrameEnd");
                    rt.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
                } finally {
                    ad17.uninstall();
                    rt.shutdown();
                    ProxyItemFactory.clearItemDefs();
                }
            }
        } finally {
            MarrowBridge.dispatcher = prevDisp;
            MarrowBridge.hooks17 = prevHooks17;
            MarrowBridge.activeHooksMask = prevMask;
            MarrowBridge.setGbufferListener(prevGb);
            MarrowBridge.resetErrorsForTest();
            HostSuite.tryDeleteTree(tmp);
        }
    }

    private static void testShadowPassAndCreativeTabSync() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-v9-shadow21-");
        MarrowBridge.Dispatcher prevDisp = MarrowBridge.dispatcher;
        MarrowBridge.Hooks17 prevHooks17 = MarrowBridge.hooks17;
        MarrowBridge.GbufferListener prevGb = MarrowBridge.gbufferListener;
        long prevMask = MarrowBridge.activeHooksMask;
        ClassLoader cl = MinecraftAdapter21Test.class.getClassLoader();
        try {
            // 1. 1.21.1 shadow pass wiring via MarrowBridge.onTerrainDraw + 0 leaked GL handles.
            List<MvEntry> e21 = new ArrayList<MvEntry>();
            e21.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, iname(V9Mc21.class)));
            e21.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getConnection",
                "()Lnet/minecraft/client/multiplayer/ClientPacketListener;",
                "getConn", "()Ljava/lang/Object;"));
            e21.add(rawClass(ShaderShadowPassDriver.ChunkDrawFactory.MC21_LEVEL_RENDERER, iname(V9Lr21.class)));
            e21.add(rawClass(ShaderShadowPassDriver.ChunkDrawFactory.MC21_RENDER_TYPE, iname(V9Rt21.class)));
            String rtDesc21 = "()" + ldesc(V9Rt21.class);
            e21.add(rawMethod(ShaderShadowPassDriver.ChunkDrawFactory.MC21_LEVEL_RENDERER,
                ShaderShadowPassDriver.ChunkDrawFactory.MC21_RENDER_SECTION_LAYER,
                ShaderShadowPassDriver.ChunkDrawFactory.MC21_RENDER_SECTION_LAYER_DESC,
                "renderLayer",
                "(" + ldesc(V9Rt21.class) + "DDDLjava/lang/Object;Ljava/lang/Object;)V"));
            e21.add(rawMethod(ShaderShadowPassDriver.ChunkDrawFactory.MC21_RENDER_TYPE, "solid",
                "()L" + ShaderShadowPassDriver.ChunkDrawFactory.MC21_RENDER_TYPE + ";", "solid", rtDesc21));
            e21.add(rawMethod(ShaderShadowPassDriver.ChunkDrawFactory.MC21_RENDER_TYPE, "cutoutMipped",
                "()L" + ShaderShadowPassDriver.ChunkDrawFactory.MC21_RENDER_TYPE + ";", "cutoutMipped", rtDesc21));
            e21.add(rawMethod(ShaderShadowPassDriver.ChunkDrawFactory.MC21_RENDER_TYPE, "cutout",
                "()L" + ShaderShadowPassDriver.ChunkDrawFactory.MC21_RENDER_TYPE + ";", "cutout", rtDesc21));
            e21.add(rawMethod(ShaderShadowPassDriver.ChunkDrawFactory.MC21_RENDER_TYPE, "translucent",
                "()L" + ShaderShadowPassDriver.ChunkDrawFactory.MC21_RENDER_TYPE + ";", "translucent", rtDesc21));

            MockBackend b21 = new MockBackend();
            b21.hooksMask = 0L;
            HostCoreRuntime rt21 = new HostCoreRuntime(b21, tmp.resolve("rt21"), HostAbi.MC_1_21_1, true, false, false);
            rt21.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, e21));
            rt21.init(0L);
            V9ShadowGl gl21 = new V9ShadowGl();
            rt21.setGbufferGlCallbacksForTest(gl21);
            MinecraftAdapter21 ad21 = new MinecraftAdapter21(rt21);
            ad21.setShadowGlForTest(gl21);
            ad21.install();
            try {
                V9Lr21 lr = new V9Lr21();
                FakeMat4 mat = FakeMat4.identity();
                // Disabled: zero GL calls, lazy driver stays null.
                MarrowBridge.onTerrainDraw(lr, V9Rt21.solid(), 1.0, 2.0, 3.0, mat, mat, HostAbi.MC_1_21_1);
                checkEq(0, gl21.glCalls, "V9 (21): 0 GL calls when shaders disabled");
                check(ad21.shadowPassDriverForTest() == null, "V9 (21): driver stays null when disabled");

                // Enabled without shadow program: zero shadow pass.
                int[] terrainOnly = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                terrainOnly[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 11;
                rt21.setGbufferShaderPrograms(true, terrainOnly, 0, 0, 1024, 0, 0, 0);
                ad21.onFrameBegin(null);
                MarrowBridge.onTerrainDraw(lr, V9Rt21.solid(), 1.0, 2.0, 3.0, mat, mat, HostAbi.MC_1_21_1);
                checkEq(0, lr.calls.size(), "V9 (21): no shadow draw without shadow stage program");
                check(ad21.shadowPassDriverForTest() == null, "V9 (21): driver stays null without shadow program");
                ad21.onFrameEnd(null);

                // Enabled with STAGE_SHADOW (managed target, shadowFbo == 0), activeHooksMask == 0.
                int[] withShadow = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                withShadow[ShaderGbufferBridge.STAGE_SHADOW] = 77;
                withShadow[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 11;
                rt21.setGbufferShaderPrograms(true, withShadow, 0, 0, 1024, 0, 0, 0);
                ad21.onFrameBegin(null);
                lr.reenter = true;
                MarrowBridge.onTerrainDraw(lr, V9Rt21.solid(), 4.0, 64.0, -2.0, mat, mat, HostAbi.MC_1_21_1);
                checkEq(4, lr.calls.size(), "V9 (21): shadow pass ran all 4 layers without recursion");
                check(gl21.liveFbos.size() > 0 && gl21.liveTex.size() > 0, "V9 (21): managed ShadowTarget allocated");
                // Second layer on same frame does not re-run shadow pass.
                MarrowBridge.onTerrainDraw(lr, V9Rt21.translucent(), 4.0, 64.0, -2.0, mat, mat, HostAbi.MC_1_21_1);
                checkEq(4, lr.calls.size(), "V9 (21): shadow pass runs at most once per frame");
                ad21.onFrameEnd(null);

                // Shader disable destroys ShadowTarget (0 leaked handles).
                rt21.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
                checkEq(0, gl21.liveFbos.size(), "V9 (21): 0 leaked FBOs after shader disable");
                checkEq(0, gl21.liveTex.size(), "V9 (21): 0 leaked textures after shader disable");

                // Re-enable -> onWorldUnload destroys ShadowTarget.
                rt21.setGbufferShaderPrograms(true, withShadow, 0, 0, 1024, 0, 0, 0);
                ad21.onFrameBegin(null);
                MarrowBridge.onTerrainDraw(lr, V9Rt21.solid(), 0.0, 0.0, 0.0, mat, mat, HostAbi.MC_1_21_1);
                check(gl21.liveFbos.size() > 0, "V9 (21): managed target recreated after re-enable");
                ad21.onFrameEnd(null);
                ad21.onWorldUnload();
                checkEq(0, gl21.liveFbos.size(), "V9 (21): 0 leaked FBOs after onWorldUnload");
                checkEq(0, gl21.liveTex.size(), "V9 (21): 0 leaked textures after onWorldUnload");

                // Switching to external shadowFbo uses external FBO without allocating managed target or deleting it.
                rt21.setGbufferShaderPrograms(true, withShadow, 0, 888, 2048, 0, 0, 0);
                ad21.onFrameBegin(null);
                MarrowBridge.onTerrainDraw(lr, V9Rt21.solid(), 0.0, 0.0, 0.0, mat, mat, HostAbi.MC_1_21_1);
                checkEq(0, gl21.liveFbos.size(), "V9 (21): external shadowFbo allocates 0 managed FBOs");
                checkEq(888, ad21.shadowPassDriverForTest().activeShadowFbo(), "V9 (21): activeShadowFbo == 888");
                ad21.onFrameEnd(null);
                ad21.onShutdown(null);
                check(!gl21.deletedFbos.contains(Integer.valueOf(888)), "V9 (21): external shadowFbo never deleted");

                // Re-verify CreativeTabBridge.markConnectionSynced() advances on new connection.
                MockBackend bConn = new MockBackend();
                HostCoreRuntime rtConn = new HostCoreRuntime(bConn, tmp.resolve("rt21c"), HostAbi.MC_1_21_1, true, false, false);
                rtConn.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, e21));
                rtConn.init(0L);
                MinecraftAdapter21 adConn = new MinecraftAdapter21(rtConn);
                try {
                    V9Mc21 mc = new V9Mc21();
                    mc.conn = new Object();
                    long ep0 = CreativeTabBridge.markConnectionSynced();
                    adConn.onTick(mc, HostAbi.MC_1_21_1);
                    long ep1 = CreativeTabBridge.markConnectionSynced();
                    checkEq(ep0 + 2L, ep1, "V9 (21): markConnectionSynced called on new connection");
                    adConn.onTick(mc, HostAbi.MC_1_21_1);
                    long ep2 = CreativeTabBridge.markConnectionSynced();
                    checkEq(ep1 + 1L, ep2, "V9 (21): markConnectionSynced not repeated on same connection");
                } finally {
                    rtConn.shutdown();
                }
            } finally {
                ad21.uninstall();
                rt21.shutdown();
            }

            // 2. 1.7.10 shadow pass wiring via MarrowBridge.onWorldPre + 0 leaked GL handles.
            List<MvEntry> e17 = new ArrayList<MvEntry>();
            e17.add(rawClass("net/minecraft/client/Minecraft", iname(V9Mc17.class)));
            e17.add(rawField("net/minecraft/client/Minecraft", "renderGlobal", "rg", ldesc(V9Rg17.class)));
            e17.add(rawClass(ShaderShadowPassDriver.ChunkDrawFactory.MC17_RENDER_GLOBAL, iname(V9Rg17.class)));
            e17.add(rawMethod(ShaderShadowPassDriver.ChunkDrawFactory.MC17_RENDER_GLOBAL,
                ShaderShadowPassDriver.ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS,
                ShaderShadowPassDriver.ChunkDrawFactory.MC17_RENDER_ALL_RENDER_LISTS_DESC,
                "renderLists", "(ID)V"));

            MockBackend b17 = new MockBackend();
            b17.hooksMask = 0L;
            HostCoreRuntime rt17 = new HostCoreRuntime(b17, tmp.resolve("rt17"), HostAbi.MC_1_7_10, true, false, false);
            rt17.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_7_10, e17));
            rt17.init(0L);
            V9ShadowGl gl17 = new V9ShadowGl();
            rt17.setGbufferGlCallbacksForTest(gl17);
            MinecraftAdapter17 ad17 = new MinecraftAdapter17(rt17);
            ad17.setShadowGlForTest(gl17);
            ad17.bindClassLoader(cl);
            ad17.install();
            try {
                V9Mc17 mc17 = new V9Mc17();
                ad17.onFrameBegin(null);
                // Set mc via package/field-free onFrameBegin? Use reflection only on private mc field so lastClientInstance stays null.
                Field fMc = HostSuite.privateField(MinecraftAdapter17.class, "mc");
                fMc.set(ad17, mc17);
                ad17.onFrameEnd(null);

                int[] progs17 = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                progs17[ShaderGbufferBridge.STAGE_SHADOW] = 17;
                rt17.setGbufferShaderPrograms(true, progs17, 0, 0, 1024, 0, 0, 0);
                ad17.onFrameBegin(null);
                MarrowBridge.onWorldPre(new Object(), 0.5f);
                checkEq(2, mc17.rg.passes.size(), "V9 (17): shadow pass rendered opaque + water pass");
                check(gl17.liveFbos.size() > 0 && gl17.liveTex.size() > 0, "V9 (17): managed ShadowTarget allocated");
                ad17.onFrameEnd(null);
                ad17.onShutdown(null);
                checkEq(0, gl17.liveFbos.size(), "V9 (17): 0 leaked FBOs after onShutdown");
                checkEq(0, gl17.liveTex.size(), "V9 (17): 0 leaked textures after onShutdown");
            } finally {
                ad17.uninstall();
                rt17.shutdown();
            }
        } finally {
            MarrowBridge.dispatcher = prevDisp;
            MarrowBridge.hooks17 = prevHooks17;
            MarrowBridge.setGbufferListener(prevGb);
            MarrowBridge.activeHooksMask = prevMask;
            MarrowBridge.resetErrorsForTest();
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class V9Mc21 {
        public Object conn;
        public Object getConn() { return conn; }
    }

    public static final class V9Rt21 {
        private static final V9Rt21 SOLID = new V9Rt21("solid");
        private static final V9Rt21 CUTOUT_MIPPED = new V9Rt21("cutoutMipped");
        private static final V9Rt21 CUTOUT = new V9Rt21("cutout");
        private static final V9Rt21 TRANSLUCENT = new V9Rt21("translucent");
        final String name;
        private V9Rt21(String name) { this.name = name; }
        public static V9Rt21 solid() { return SOLID; }
        public static V9Rt21 cutoutMipped() { return CUTOUT_MIPPED; }
        public static V9Rt21 cutout() { return CUTOUT; }
        public static V9Rt21 translucent() { return TRANSLUCENT; }
        @Override public String toString() { return name; }
    }

    public static final class V9Lr21 {
        final List<String> calls = new ArrayList<String>();
        boolean reenter;
        public void renderLayer(V9Rt21 rt, double x, double y, double z, Object mv, Object pr) {
            calls.add(rt.name);
            if (reenter) {
                MarrowBridge.onTerrainDraw(this, rt, x, y, z, mv, pr, HostAbi.MC_1_21_1);
            }
        }
    }

    public static final class V9Rg17 {
        final List<Integer> passes = new ArrayList<Integer>();
        public void renderLists(int pass, double pt) {
            passes.add(Integer.valueOf(pass));
        }
    }

    public static final class V9Mc17 {
        public final V9Rg17 rg = new V9Rg17();
    }

    private static final class V9ShadowGl implements ShaderShadowPassDriver.ShadowGl {
        int nextFbo = 1;
        int nextTex = 1;
        int drawFbo;
        int readFbo;
        int prog;
        int glCalls;
        final java.util.Set<Integer> liveFbos = new java.util.HashSet<Integer>();
        final java.util.Set<Integer> liveTex = new java.util.HashSet<Integer>();
        final java.util.Set<Integer> deletedFbos = new java.util.HashSet<Integer>();
        @Override public void bindFramebuffer(int t, int f) { glCalls++; if (t == ShaderGbufferBridge.GL_READ_FRAMEBUFFER) readFbo = f; else if (t == ShaderGbufferBridge.GL_DRAW_FRAMEBUFFER) drawFbo = f; else { readFbo = f; drawFbo = f; } }
        @Override public void drawBuffers(int[] b) { glCalls++; }
        @Override public void useProgram(int p) { glCalls++; prog = p; }
        @Override public void viewport(int x, int y, int w, int h) { glCalls++; }
        @Override public void activeTexture(int u) { glCalls++; }
        @Override public void bindTexture2D(int t) { glCalls++; }
        @Override public void blitDepth(int s, int d, int sw, int sh, int dw, int dh) { glCalls++; }
        @Override public int getBoundFramebuffer() { glCalls++; return drawFbo; }
        @Override public int getBoundReadFramebuffer() { glCalls++; return readFbo; }
        @Override public int getBoundProgram() { glCalls++; return prog; }
        @Override public boolean getViewport(int[] o) { glCalls++; o[0] = 0; o[1] = 0; o[2] = 1280; o[3] = 720; return true; }
        @Override public int genFramebuffer() { glCalls++; int id = nextFbo++; liveFbos.add(Integer.valueOf(id)); return id; }
        @Override public void deleteFramebuffer(int f) { glCalls++; liveFbos.remove(Integer.valueOf(f)); deletedFbos.add(Integer.valueOf(f)); }
        @Override public int genTexture() { glCalls++; int id = nextTex++; liveTex.add(Integer.valueOf(id)); return id; }
        @Override public void deleteTexture(int t) { glCalls++; liveTex.remove(Integer.valueOf(t)); }
        @Override public void texImage2DNull(int t, int l, int inf, int w, int h, int f, int ty) { glCalls++; }
        @Override public void texParameteri(int t, int p, int v) { glCalls++; }
        @Override public void texParameterfv(int t, int p, float[] v) { glCalls++; }
        @Override public void framebufferTexture2D(int t, int a, int tt, int tex, int l) { glCalls++; }
        @Override public int checkFramebufferStatus(int t) { glCalls++; return ShaderShadowPassDriver.GL_FRAMEBUFFER_COMPLETE; }
        @Override public void readBuffer(int m) { glCalls++; }
        @Override public void clearColor(float r, float g, float b, float a) { glCalls++; }
        @Override public void clearDepth(double d) { glCalls++; }
        @Override public void clear(int m) { glCalls++; }
        @Override public boolean isEnabled(int c) { glCalls++; return false; }
        @Override public void enable(int c) { glCalls++; }
        @Override public void disable(int c) { glCalls++; }
        @Override public void depthMask(boolean f) { glCalls++; }
        @Override public void depthFunc(int f) { glCalls++; }
        @Override public void colorMask(boolean r, boolean g, boolean b, boolean a) { glCalls++; }
        @Override public void polygonOffset(float f, float u) { glCalls++; }
        @Override public void cullFace(int m) { glCalls++; }
        @Override public int getInteger(int p) { glCalls++; return p == ShaderShadowPassDriver.GL_ACTIVE_TEXTURE ? ShaderShadowPassDriver.GL_TEXTURE0 : (p == ShaderShadowPassDriver.GL_FRAMEBUFFER_BINDING ? drawFbo : (p == ShaderShadowPassDriver.GL_READ_FRAMEBUFFER_BINDING ? readFbo : (p == ShaderShadowPassDriver.GL_CURRENT_PROGRAM ? prog : 0))); }
        @Override public float getFloat(int p) { glCalls++; return 0.0f; }
        @Override public boolean getBoolean(int p) { glCalls++; return true; }
        @Override public void getBooleanv(int p, boolean[] o) { glCalls++; Arrays.fill(o, true); }
    }

    private static void putLe64(byte[] b, int off, long v) { Xxh64.putLe32(b, off, (int) v); Xxh64.putLe32(b, off + 4, (int) (v >>> 32)); }

    private static int countDiag(HostDiagRing ring, String code) {
        int n = 0;
        List<HostDiagRing.Entry> list = ring.snapshot();
        for (int i = 0; i < list.size(); i++) {
            if (code.equals(list.get(i).code())) {
                n++;
            }
        }
        return n;
    }

    private static byte[] encodeStorageTransfer(
        int dim, int x, int y, int z, int face, int modeFlags, int metaId, long delta, String itemId
    ) {
        byte[] idBytes = itemId != null ? itemId.getBytes(StandardCharsets.UTF_8) : new byte[0];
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
        putLe64(out, 24, delta);
        System.arraycopy(idBytes, 0, out, VanillaPortBusBridge.CMD_STORAGE_TRANSFER_HEADER_BYTES, idBytes.length);
        return out;
    }

    private static byte[] buildMcntV1(
        String[] blocks, String[] items, int[] cats, int[] maxStacks, int[] blockIds
    ) throws IOException {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] bOff = new int[blocks.length];
        int[] bLen = new int[blocks.length];
        for (int i = 0; i < blocks.length; i++) {
            byte[] bs = blocks[i].getBytes(StandardCharsets.UTF_8);
            bOff[i] = pool.size();
            bLen[i] = bs.length;
            pool.write(bs);
        }
        int[] iOff = new int[items.length];
        int[] iLen = new int[items.length];
        for (int i = 0; i < items.length; i++) {
            byte[] bs = items[i].getBytes(StandardCharsets.UTF_8);
            iOff[i] = pool.size();
            iLen[i] = bs.length;
            pool.write(bs);
        }
        byte[] poolBytes = pool.toByteArray();
        int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int blkBytes = blocks.length * 48;
        int itmOff = blkOff + blkBytes;
        int itmBytes = items.length * ItemDef88.STRIDE;
        int poolOff = itmOff + itmBytes;
        int total = poolOff + poolBytes.length;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 8, 0);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, poolBytes.length);
        // TBL_BLOCK (0)
        int d0 = ItemDef88.MCNT_HEADER_BYTES;
        Xxh64.putLe32(raw, d0, blkOff);
        Xxh64.putLe32(raw, d0 + 4, blocks.length);
        Xxh64.putLe32(raw, d0 + 8, 48);
        // TBL_ITEM (1)
        int d1 = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, d1, itmOff);
        Xxh64.putLe32(raw, d1 + 4, items.length);
        Xxh64.putLe32(raw, d1 + 8, ItemDef88.STRIDE);
        for (int i = 0; i < blocks.length; i++) {
            int o = blkOff + i * 48;
            putLe64(raw, o, Xxh64.hash(blocks[i]));
            Xxh64.putLe32(raw, o + 8, bOff[i]);
            Xxh64.putLe32(raw, o + 12, bLen[i]);
        }
        for (int i = 0; i < items.length; i++) {
            int o = itmOff + i * ItemDef88.STRIDE;
            putLe64(raw, o, Xxh64.hash(items[i]));
            Xxh64.putLe32(raw, o + 8, iOff[i]);
            Xxh64.putLe32(raw, o + 12, iLen[i]);
            raw[o + 16] = (byte) (maxStacks[i] & 0xFF);
            raw[o + 17] = (byte) ((maxStacks[i] >>> 8) & 0xFF);
            raw[o + 25] = (byte) cats[i];
            Xxh64.putLe32(raw, o + 72, blockIds[i]);
        }
        System.arraycopy(poolBytes, 0, raw, poolOff, poolBytes.length);
        return raw;
    }

    private static Path writeClotWithMcnt(Path path, byte[] mcnt) throws IOException {
        int hdrAndDir = HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES;
        int padded = ((mcnt.length + 63) / 64) * 64;
        int total = hdrAndDir + padded;
        byte[] img = new byte[total];
        byte[] magic = { 'C', 'L', 'O', 'T', 'I', 'M', 'G', '1' };
        System.arraycopy(magic, 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        putLe64(img, 16, total);
        Xxh64.putLe32(img, 24, 64);
        Xxh64.putLe32(img, 28, 16);
        int dirOff = 64 + HostCoreRuntime.SECT_CONTENT_DEFS * 16;
        Xxh64.putLe32(img, dirOff, hdrAndDir >>> 6);
        Xxh64.putLe32(img, dirOff + 4, 1);
        putLe64(img, dirOff + 8, mcnt.length);
        System.arraycopy(mcnt, 0, img, hdrAndDir, mcnt.length);
        Blake3.Hasher hasher = new Blake3.Hasher();
        hasher.update(img, 0, 32);
        hasher.update(img, 64, total - 64);
        System.arraycopy(hasher.digest(), 0, img, 32, Blake3.DIGEST_LEN);
        Files.write(path, img);
        return path;
    }

    private static byte[] buildW8Reg21Mvmap() throws IOException {
        List<MvEntry> e = new ArrayList<MvEntry>();
        e.add(rawClass(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, iname(W8Reg21.class)));
        e.add(rawClass("net/minecraft/core/Registry", iname(W8Reg21.class)));
        e.add(rawClass("net/minecraft/resources/ResourceLocation", iname(W8Rl21.class)));
        e.add(rawClass("net/minecraft/world/level/block/Block", iname(W8Blk21.class)));
        e.add(rawClass("net/minecraft/world/level/block/state/BlockBehaviour$Properties", iname(W8Bp21.class)));
        e.add(rawClass("net/minecraft/world/item/Item", iname(W8Itm21.class)));
        e.add(rawClass("net/minecraft/world/item/Item$Properties", iname(W8Ip21.class)));
        e.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "BLOCK", "BLOCK", ldesc(W8Reg21.class)));
        e.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "ITEM", "ITEM", ldesc(W8Reg21.class)));
        e.add(rawMethod("net/minecraft/resources/ResourceLocation", "tryParse",
            "(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;",
            "tryParse", "(Ljava/lang/String;)" + ldesc(W8Rl21.class)));
        e.add(rawMethod("net/minecraft/core/Registry", "containsKey",
            "(Lnet/minecraft/resources/ResourceLocation;)Z", "containsKey", "(" + ldesc(W8Rl21.class) + ")Z"));
        e.add(rawMethod("net/minecraft/core/Registry", "register",
            "(Lnet/minecraft/core/Registry;Lnet/minecraft/resources/ResourceLocation;Ljava/lang/Object;)Ljava/lang/Object;",
            "register", "(" + ldesc(W8Reg21.class) + ldesc(W8Rl21.class) + "Ljava/lang/Object;)Ljava/lang/Object;"));
        e.add(rawMethod("net/minecraft/core/Registry", "getKey",
            "(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;", "getKey", "(Ljava/lang/Object;)" + ldesc(W8Rl21.class)));
        e.add(rawMethod("net/minecraft/world/level/block/state/BlockBehaviour$Properties", "of",
            "()Lnet/minecraft/world/level/block/state/BlockBehaviour$Properties;", "of", "()" + ldesc(W8Bp21.class)));
        e.add(rawMethod("net/minecraft/world/item/Item$Properties", "<init>", "()V", "<init>", "()V"));
        return SyntheticMvmap.encode(HostAbi.MC_1_21_1, e);
    }

    public static final class W8Rl21 {
        static volatile boolean failFlaky;
        public final String id;
        public W8Rl21(String id) { this.id = id; }
        public static W8Rl21 tryParse(String s) {
            if (failFlaky && "mod_b:flaky".equals(s)) {
                return null;
            }
            return new W8Rl21(s);
        }
        public String getNamespace() {
            int c = id.indexOf(':');
            return c > 0 ? id.substring(0, c) : "minecraft";
        }
        public String getPath() {
            int c = id.indexOf(':');
            return c > 0 ? id.substring(c + 1) : id;
        }
        @Override public String toString() { return id; }
    }

    public static final class W8Reg21 implements Iterable<Object> {
        public static final W8Reg21 BLOCK = new W8Reg21();
        public static final W8Reg21 ITEM = new W8Reg21();
        static int registerCalls;
        final Map<String, Object> byId = new LinkedHashMap<String, Object>();
        final Map<Object, W8Rl21> byObj = new HashMap<Object, W8Rl21>();
        static void reset() {
            registerCalls = 0;
            BLOCK.byId.clear(); BLOCK.byObj.clear(); ITEM.byId.clear(); ITEM.byObj.clear();
        }
        public boolean containsKey(W8Rl21 rl) { return byId.containsKey(rl.id); }
        public static Object register(W8Reg21 reg, W8Rl21 rl, Object val) {
            registerCalls++;
            reg.byId.put(rl.id, val);
            reg.byObj.put(val, rl);
            return val;
        }
        public W8Rl21 getKey(Object val) { return byObj.get(val); }
        @Override public Iterator<Object> iterator() { return byId.values().iterator(); }
    }

    public static final class W8Bp21 { public static W8Bp21 of() { return new W8Bp21(); } }
    public static class W8Blk21 { public W8Blk21(W8Bp21 p) {} }
    public static final class W8ProxyBlk21 extends W8Blk21 {
        public final int defId;
        public W8ProxyBlk21(W8Bp21 p, int defId) { super(p); this.defId = defId; }
    }
    public static final class W8Ip21 { public W8Ip21() {} }
    public static class W8Itm21 { public W8Itm21(W8Ip21 p) {} }
    public static final class W8ProxyItm21 extends W8Itm21 {
        public final int defId;
        public W8ProxyItm21(W8Ip21 p, int defId) { super(p); this.defId = defId; }
    }

    private static byte[] buildW8Mc17Mvmap() throws IOException {
        List<MvEntry> e = new ArrayList<MvEntry>();
        e.add(rawClass("net/minecraft/block/Block", iname(W8Block17.class)));
        e.add(rawClass("net/minecraft/block/material/Material", iname(W8Mat17.class)));
        e.add(rawClass("net/minecraft/item/Item", iname(W8Item17.class)));
        e.add(rawClass("net/minecraft/item/ItemBlock", iname(W8ItemBlock17.class)));
        e.add(rawClass("net/minecraft/item/ItemStack", iname(W8Stack17.class)));
        e.add(rawClass("net/minecraft/util/RegistryNamespaced", iname(W8Reg17.class)));
        e.add(rawClass("net/minecraft/util/ObjectIntIdentityMap", iname(W8IdMap17.class)));
        e.add(rawClass("net/minecraft/server/MinecraftServer", iname(W8Server17.class)));
        e.add(rawClass("net/minecraft/world/World", iname(W8World17.class)));
        e.add(rawClass("net/minecraft/world/WorldServer", iname(W8World17.class)));
        e.add(rawClass("net/minecraft/world/storage/ISaveHandler", iname(W8Save17.class)));
        e.add(rawClass("net/minecraft/tileentity/TileEntity", iname(W8Chest17.class)));
        e.add(rawClass("net/minecraft/inventory/IInventory", iname(W8IInv17.class)));
        e.add(rawField("net/minecraft/block/Block", "blockRegistry", "BLOCK_REG", ldesc(W8Reg17.class)));
        e.add(rawField("net/minecraft/item/Item", "itemRegistry", "ITEM_REG", ldesc(W8Reg17.class)));
        e.add(rawField("net/minecraft/block/material/Material", "rock", "ROCK", ldesc(W8Mat17.class)));
        e.add(rawField("net/minecraft/item/ItemBlock", "field_150939_a", "block", ldesc(W8Block17.class)));
        e.add(rawField("net/minecraft/util/RegistryNamespaced", "underlyingIntegerMap", "a", ldesc(W8IdMap17.class)));
        e.add(rawField("net/minecraft/util/ObjectIntIdentityMap", "objectList", "b", "Ljava/util/List;"));
        e.add(rawField("net/minecraft/server/MinecraftServer", "anvilFile", "m", "Ljava/io/File;"));
        e.add(rawField("net/minecraft/item/ItemStack", "stackSize", "b", "I"));
        e.add(rawMethod("net/minecraft/item/Item", "setMaxStackSize", "(I)Lnet/minecraft/item/Item;",
            "setMaxStackSize", "(I)" + ldesc(W8Item17.class)));
        e.add(rawMethod("net/minecraft/item/ItemStack", "getItem", "()Lnet/minecraft/item/Item;",
            "b", "()" + ldesc(W8Item17.class)));
        e.add(rawMethod("net/minecraft/item/ItemStack", "getMaxStackSize", "()I", "e", "()I"));
        e.add(rawMethod("net/minecraft/item/ItemStack", "copy", "()Lnet/minecraft/item/ItemStack;",
            "m", "()" + ldesc(W8Stack17.class)));
        e.add(rawMethod("net/minecraft/util/RegistryNamespaced", "addObject",
            "(ILjava/lang/String;Ljava/lang/Object;)V", "a", "(ILjava/lang/String;Ljava/lang/Object;)V"));
        e.add(rawMethod("net/minecraft/util/RegistryNamespaced", "getObject",
            "(Ljava/lang/String;)Ljava/lang/Object;", "a", "(Ljava/lang/String;)Ljava/lang/Object;"));
        e.add(rawMethod("net/minecraft/util/RegistryNamespaced", "getObjectById",
            "(I)Ljava/lang/Object;", "a", "(I)Ljava/lang/Object;"));
        e.add(rawMethod("net/minecraft/util/RegistryNamespaced", "containsKey",
            "(Ljava/lang/String;)Z", "b", "(Ljava/lang/String;)Z"));
        e.add(rawMethod("net/minecraft/util/RegistryNamespaced", "containsId", "(I)Z", "b", "(I)Z"));
        e.add(rawMethod("net/minecraft/util/RegistryNamespaced", "getIDForObject", "(Ljava/lang/Object;)I",
            "b", "(Ljava/lang/Object;)I"));
        e.add(rawMethod("net/minecraft/util/RegistryNamespaced", "getNameForObject",
            "(Ljava/lang/Object;)Ljava/lang/String;", "c", "(Ljava/lang/Object;)Ljava/lang/String;"));
        e.add(rawMethod("net/minecraft/server/MinecraftServer", "worldServerForDimension",
            "(I)Lnet/minecraft/world/WorldServer;", "a", "(I)" + ldesc(W8World17.class)));
        e.add(rawMethod("net/minecraft/world/World", "getSaveHandler",
            "()Lnet/minecraft/world/storage/ISaveHandler;", "M", "()" + ldesc(W8Save17.class)));
        e.add(rawMethod("net/minecraft/world/World", "getTileEntity",
            "(III)Lnet/minecraft/tileentity/TileEntity;", "o", "(III)" + ldesc(W8Chest17.class)));
        e.add(rawMethod("net/minecraft/world/storage/ISaveHandler", "getWorldDirectory",
            "()Ljava/io/File;", "b", "()Ljava/io/File;"));
        e.add(rawMethod("net/minecraft/inventory/IInventory", "getSizeInventory", "()I", "a", "()I"));
        e.add(rawMethod("net/minecraft/inventory/IInventory", "getStackInSlot",
            "(I)Lnet/minecraft/item/ItemStack;", "a", "(I)" + ldesc(W8Stack17.class)));
        e.add(rawMethod("net/minecraft/inventory/IInventory", "setInventorySlotContents",
            "(ILnet/minecraft/item/ItemStack;)V", "a", "(I" + ldesc(W8Stack17.class) + ")V"));
        e.add(rawMethod("net/minecraft/inventory/IInventory", "getInventoryStackLimit", "()I", "d", "()I"));
        e.add(rawMethod("net/minecraft/inventory/IInventory", "markDirty", "()V", "e", "()V"));
        e.add(rawMethod("net/minecraft/inventory/IInventory", "isItemValidForSlot",
            "(ILnet/minecraft/item/ItemStack;)Z", "b", "(I" + ldesc(W8Stack17.class) + ")Z"));
        return SyntheticMvmap.encode(HostAbi.MC_1_7_10, e);
    }

    public static final class W8IdMap17 {
        public final java.util.IdentityHashMap<Object, Integer> toId = new java.util.IdentityHashMap<Object, Integer>();
        public final List<Object> b = new ArrayList<Object>();
        void put(Object o, int id) {
            toId.put(o, Integer.valueOf(id));
            while (b.size() <= id) { b.add(null); }
            b.set(id, o);
        }
        Object get(int id) { return (id >= 0 && id < b.size()) ? b.get(id) : null; }
        int idOf(Object o) { Integer v = toId.get(o); return v != null ? v.intValue() : -1; }
        void clear() { toId.clear(); b.clear(); }
    }

    public static final class W8Reg17 implements Iterable<Object> {
        public final W8IdMap17 a = new W8IdMap17();
        final Map<String, Object> byName = new LinkedHashMap<String, Object>();
        final Map<Object, String> byObj = new HashMap<Object, String>();
        public void a(int id, String name, Object obj) {
            Object prev = byName.put(name, obj);
            if (prev != null) { byObj.remove(prev); }
            byObj.put(obj, name);
            a.put(obj, id);
        }
        public Object a(String name) { return byName.get(name); }
        public Object a(int id) { return a.get(id); }
        public boolean b(String name) { return byName.containsKey(name); }
        public boolean b(int id) { return a.get(id) != null; }
        public int b(Object obj) { return a.idOf(obj); }
        public String c(Object obj) { return byObj.get(obj); }
        public void clear() { a.clear(); byName.clear(); byObj.clear(); }
        @Override public Iterator<Object> iterator() { return byName.values().iterator(); }
    }

    public static final class W8Mat17 { public static final W8Mat17 ROCK = new W8Mat17(); }
    public static class W8Block17 {
        public static final W8Reg17 BLOCK_REG = new W8Reg17();
        public static final W8Reg17 ITEM_REG = new W8Reg17();
        static void reset() { BLOCK_REG.clear(); ITEM_REG.clear(); }
        public W8Block17(W8Mat17 m) {}
    }
    public static class W8Item17 {
        public static final W8Reg17 ITEM_REG = W8Block17.ITEM_REG;
        public int maxStack = 64;
        public W8Item17 setMaxStackSize(int n) { this.maxStack = n; return this; }
    }
    public static class W8ItemBlock17 extends W8Item17 {
        public final W8Block17 block;
        public W8ItemBlock17(W8Block17 b) { this.block = b; }
    }
    public static final class W8Stack17 {
        public final W8Item17 item;
        public int b;
        public W8Stack17(W8Item17 item, int count) { this.item = item; this.b = count; }
        public W8Item17 b() { return item; }
        public int e() { return item != null ? item.maxStack : 64; }
        public W8Stack17 m() { return new W8Stack17(item, b); }
    }
    public interface W8IInv17 {
        int a();
        W8Stack17 a(int slot);
        void a(int slot, W8Stack17 stack);
        int d();
        void e();
        boolean b(int slot, W8Stack17 stack);
    }
    public static final class W8Chest17 implements W8IInv17 {
        final W8Stack17[] slots;
        int dirty;
        W8Chest17(int n) { this.slots = new W8Stack17[n]; }
        @Override public int a() { return slots.length; }
        @Override public W8Stack17 a(int slot) { return slots[slot]; }
        @Override public void a(int slot, W8Stack17 stack) { slots[slot] = stack; }
        @Override public int d() { return 64; }
        @Override public void e() { dirty++; }
        @Override public boolean b(int slot, W8Stack17 stack) { return true; }
    }
    public static final class W8Save17 {
        final File dir;
        W8Save17(File dir) { this.dir = dir; }
        public File b() { return dir; }
    }
    public static final class W8World17 {
        final W8Save17 save;
        W8Chest17 tile;
        W8World17(File worldDir) { this.save = new W8Save17(worldDir); }
        public W8Save17 M() { return save; }
        public W8Chest17 o(int x, int y, int z) { return tile; }
    }
    public static final class W8Server17 {
        private final File m;
        final W8World17 world;
        W8Server17(File anvilFile, File worldDir) { this.m = anvilFile; this.world = new W8World17(worldDir); }
        public W8World17 a(int dim) { return dim == 0 ? world : null; }
    }

    public static final class V11Opt21 { public boolean hideGui; }
    public static final class V11Win21 {
        public long getWindow() { return 0x2121L; }
        public int getWidth() { return 1280; }
        public int getHeight() { return 720; }
        public int getScreenWidth() { return 1280; }
        public int getScreenHeight() { return 720; }
        public double getGuiScale() { return 2.0d; }
    }
    public static final class V11Mouse21 {
        public int moves, presses;
        public MinecraftAdapter21 reenter;
        public boolean sawFlag;
        public void onMove(long win, double x, double y) {
            moves++;
            sawFlag = HostWorldActions.isCurrentThreadDispatchingSyntheticMouse();
            if (reenter != null) { reenter.onMouseMove(win, x, y); }
        }
        public void onPress(long win, int btn, int act, int mods) {
            presses++;
            if (reenter != null) { reenter.onMouseButton(win, btn, act, mods); }
        }
    }
    public static final class V11Level21 {
        public final List<Object> spawned = new ArrayList<Object>();
        public int chunkLookups;
        public final FakeRk dim = new FakeRk(new FakeRl("minecraft:overworld"));
        public FakeRk dimension() { return dim; }
        public boolean addFreshEntity(V11Entity21 e) { spawned.add(e); return true; }
        public V11Level21 getChunkSource() { return this; }
        public V11Chunk21 getChunkNow(int cx, int cz) { chunkLookups++; return new V11Chunk21(); }
        public int getMinSection() { return -4; }
    }
    public static final class V11Chunk21 {
        public Object[] getSections() { return new Object[24]; }
        public int getMinSection() { return -4; }
    }
    public static final class V11Lr21 { public final V11Level21 level; public V11Lr21(V11Level21 l) { this.level = l; } }
    public static final class V11Conn21 {
        public double x, y, z; public float yaw, pitch; public int calls;
        public void teleport(double x, double y, double z, float yaw, float pitch) {
            this.x = x; this.y = y; this.z = z; this.yaw = yaw; this.pitch = pitch; this.calls++;
        }
    }
    public static class V11Entity21 {
        public final V11Level21 lvl;
        public V11Entity21(V11Level21 l) { this.lvl = l; }
        public int getId() { return 9; }
        public V11Level21 level() { return lvl; }
    }
    public static final class V11Player21 extends V11Entity21 {
        public final V11Conn21 connection = new V11Conn21();
        public V11Player21(V11Level21 l) { super(l); }
        public void setYHeadRot(float y) {}
    }
    public static final class V11Plist21 {
        public final List<Object> players = new ArrayList<Object>();
        public List<Object> getPlayers() { return players; }
    }
    public static final class V11Srv21 {
        public final V11Plist21 plist = new V11Plist21();
        public V11Level21 ow;
        public V11Level21 overworld() { return ow; }
        public V11Plist21 getPlayerList() { return plist; }
    }
    public static final class V11Item21 {}
    public static final class V11Stack21 {
        public int count; public final V11Item21 item;
        public V11Stack21(V11Item21 it, int count) { this.item = it; this.count = count; }
        public int getMaxStackSize() { return 64; }
        public void setCount(int c) { this.count = c; }
    }
    public static final class V11ItemEntity21 extends V11Entity21 {
        public V11ItemEntity21(V11Level21 l, double x, double y, double z, V11Stack21 s) { super(l); }
        public void setDefaultPickUpDelay() {}
    }
    public static final class V11Mc21 {
        public final V11Opt21 options = new V11Opt21();
        public final V11Win21 win = new V11Win21();
        public final V11Mouse21 mouseHandler = new V11Mouse21();
        public V11Level21 level;
        public V11Win21 getWindow() { return win; }
    }

    private static void testWorldActionsDirtyGateAndHideGui() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-v11-ad21-");
        VesselPatchHooks.resetForTest();
        VesselConfigBridge.applyConfig("vessel.profile", "off");
        try {
            List<MvEntry> e = new ArrayList<MvEntry>();
            e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, iname(V11Mc21.class)));
            e.add(rawClass("net/minecraft/client/Options", iname(V11Opt21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_WINDOW, iname(V11Win21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_MOUSE_HANDLER, iname(V11Mouse21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL_RENDERER, iname(V11Lr21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, iname(V11Level21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_LEVEL, iname(V11Level21.class)));
            e.add(rawClass("net/minecraft/world/level/LevelAccessor", iname(V11Level21.class)));
            e.add(rawClass("net/minecraft/world/level/chunk/ChunkSource", iname(V11Level21.class)));
            e.add(rawClass("net/minecraft/world/level/chunk/ChunkAccess", iname(V11Chunk21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL_CHUNK, iname(V11Chunk21.class)));
            e.add(rawClass("net/minecraft/resources/ResourceKey", iname(FakeRk.class)));
            e.add(rawClass("net/minecraft/resources/ResourceLocation", iname(FakeRl.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, iname(V11Srv21.class)));
            e.add(rawClass("net/minecraft/server/players/PlayerList", iname(V11Plist21.class)));
            e.add(rawClass("net/minecraft/server/level/ServerPlayer", iname(V11Player21.class)));
            e.add(rawClass("net/minecraft/server/network/ServerGamePacketListenerImpl", iname(V11Conn21.class)));
            e.add(rawClass("net/minecraft/world/entity/Entity", iname(V11Entity21.class)));
            e.add(rawClass("net/minecraft/world/entity/item/ItemEntity", iname(V11ItemEntity21.class)));
            e.add(rawClass("net/minecraft/world/item/Item", iname(V11Item21.class)));
            e.add(rawClass("net/minecraft/world/level/ItemLike", iname(V11Item21.class)));
            e.add(rawClass("net/minecraft/world/item/ItemStack", iname(V11Stack21.class)));

            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "options", "options", ldesc(V11Opt21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "mouseHandler", "mouseHandler", ldesc(V11Mouse21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "level", "level", ldesc(V11Level21.class)));
            e.add(rawField("net/minecraft/client/Options", "hideGui", "hideGui", "Z"));
            e.add(rawField(Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "level", "level", ldesc(V11Level21.class)));
            e.add(rawField("net/minecraft/server/level/ServerPlayer", "connection", "connection", ldesc(V11Conn21.class)));

            e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getWindow", "()L" + Mc21PatchPlan.MOJANG_WINDOW + ";", "getWindow", "()" + ldesc(V11Win21.class)));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getWindow", "()J", "getWindow", "()J"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getWidth", "()I", "getWidth", "()I"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getHeight", "()I", "getHeight", "()I"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getScreenWidth", "()I", "getScreenWidth", "()I"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getScreenHeight", "()I", "getScreenHeight", "()I"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getGuiScale", "()D", "getGuiScale", "()D"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "onMove", "(JDD)V", "onMove", "(JDD)V"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "onPress", "(JIII)V", "onPress", "(JIII)V"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "dimension", "()Lnet/minecraft/resources/ResourceKey;", "dimension", "()" + ldesc(FakeRk.class)));
            e.add(rawMethod("net/minecraft/resources/ResourceKey", "location", "()Lnet/minecraft/resources/ResourceLocation;", "f", "()" + ldesc(FakeRl.class)));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_SERVER_LEVEL, "addFreshEntity", "(Lnet/minecraft/world/entity/Entity;)Z", "addFreshEntity", "(" + ldesc(V11Entity21.class) + ")Z"));
            e.add(rawMethod("net/minecraft/world/level/LevelAccessor", "getChunkSource", "()Lnet/minecraft/world/level/chunk/ChunkSource;", "getChunkSource", "()" + ldesc(V11Level21.class)));
            e.add(rawMethod("net/minecraft/world/level/chunk/ChunkSource", "getChunkNow", "(II)L" + Mc21PatchPlan.MOJANG_LEVEL_CHUNK + ";", "getChunkNow", "(II)" + ldesc(V11Chunk21.class)));
            e.add(rawMethod("net/minecraft/world/level/chunk/ChunkAccess", "getSections", "()[Lnet/minecraft/world/level/chunk/LevelChunkSection;", "getSections", "()[Ljava/lang/Object;"));
            e.add(rawMethod("net/minecraft/world/level/chunk/ChunkAccess", "getMinSection", "()I", "getMinSection", "()I"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "overworld", "()L" + Mc21PatchPlan.MOJANG_SERVER_LEVEL + ";", "overworld", "()" + ldesc(V11Level21.class)));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getPlayerList", "()Lnet/minecraft/server/players/PlayerList;", "getPlayerList", "()" + ldesc(V11Plist21.class)));
            e.add(rawMethod("net/minecraft/server/players/PlayerList", "getPlayers", "()Ljava/util/List;", "getPlayers", "()Ljava/util/List;"));
            e.add(rawMethod("net/minecraft/server/network/ServerGamePacketListenerImpl", "teleport", "(DDDFF)V", "teleport", "(DDDFF)V"));
            e.add(rawMethod("net/minecraft/world/entity/Entity", "level", "()L" + Mc21PatchPlan.MOJANG_LEVEL + ";", "level", "()" + ldesc(V11Level21.class)));
            e.add(rawMethod("net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I"));
            e.add(rawMethod("net/minecraft/world/item/ItemStack", "<init>", "(Lnet/minecraft/world/level/ItemLike;I)V", "<init>", "(" + ldesc(V11Item21.class) + "I)V"));
            e.add(rawMethod("net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I"));
            e.add(rawMethod("net/minecraft/world/item/ItemStack", "setCount", "(I)V", "setCount", "(I)V"));
            e.add(rawMethod("net/minecraft/world/entity/item/ItemEntity", "<init>", "(L" + Mc21PatchPlan.MOJANG_LEVEL + ";DDDLnet/minecraft/world/item/ItemStack;)V", "<init>", "(" + ldesc(V11Level21.class) + "DDD" + ldesc(V11Stack21.class) + ")V"));
            e.add(rawMethod("net/minecraft/world/entity/item/ItemEntity", "setDefaultPickUpDelay", "()V", "setDefaultPickUpDelay", "()V"));

            MockBackend b = new MockBackend();
            b.hooksMask = 0L;
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("g21"), HostAbi.MC_1_21_1, true, false, false);
            rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, e));
            rt.init(0L);
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            ad.install();
            try {
                V11Level21 lvl = new V11Level21();
                V11Lr21 lr = new V11Lr21(lvl);
                V11Mc21 mc = new V11Mc21();
                mc.level = lvl;
                mc.mouseHandler.reenter = ad;
                ad.setMinecraft(mc);

                // hideGui change-only emission (using invokeExact path).
                ad.onFrameBegin(mc);
                checkEq("0", b.configs.get("hud.hidden"), "21 initial hud.hidden=0");
                int calls1 = b.setConfigCalls.get();
                ad.onFrameBegin(mc);
                checkEq(calls1, b.setConfigCalls.get(), "21 steady frame 0 setConfig calls");
                mc.options.hideGui = true;
                ad.onFrameBegin(mc);
                checkEq("1", b.configs.get("hud.hidden"), "21 hideGui=true -> hud.hidden=1");
                checkEq(calls1 + 1, b.setConfigCalls.get(), "21 transition emits once");
                mc.options.hideGui = false;
                ad.onFrameBegin(mc);
                checkEq("0", b.configs.get("hud.hidden"), "21 hideGui=false -> hud.hidden=0");

                // onSectionDirty skips ChunkIngestRing when Vessel & hooks 40..42 are off, preserves dedup.
                ad.onSectionDirty(lr, 1, 2, 3, HostAbi.MC_1_21_1);
                checkEq(0, lvl.chunkLookups, "21 onSectionDirty skips chunk ingest when gated");
                checkEq(1, rt.hostFrame().getInt(HostAbi.HF_CHUNK_DIRTY), "21 HF_CHUNK_DIRTY still set");
                // Same section on same frame is deduped even if Vessel turns on mid-frame.
                VesselPatchHooks.setEnabled(true);
                VesselAotRuntime.drawStateCache().putSection(0, 1, 2, 3, "b_dup", 1L);
                ad.onSectionDirty(lr, 1, 2, 3, HostAbi.MC_1_21_1);
                checkEq(0, lvl.chunkLookups, "21 dedup suppresses duplicate section within frame");
                // Fresh section when Vessel is enabled calls VesselPatchHooks + ingest.
                ad.setSlowFrameDirtyNsForTest(0L);
                VesselAotRuntime.drawStateCache().putSection(0, 4, 2, 5, "b_fresh", 1L);
                ad.onSectionDirty(lr, 4, 2, 5, HostAbi.MC_1_21_1);
                check(VesselAotRuntime.drawStateCache().getSection(0, 4, 2, 5) == null, "21 VesselPatchHooks.onSectionDirty fired");
                check(lvl.chunkLookups >= 1, "21 chunk ingest ran when Vessel enabled");

                // Vessel disabled, hook 40 enabled -> ingest runs.
                // Reset the 2 ms per-frame dirty-section budget because the prior call's lazy
                // 32 MiB chunk ingest ring allocation can exceed 2 ms on slow CI runners.
                ad.setSlowFrameDirtyNsForTest(0L);
                VesselPatchHooks.setEnabled(false);
                int before40 = lvl.chunkLookups;
                rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_TERRAIN_REBUILD);
                rt.syncHooksMask();
                ad.onSectionDirty(lr, 6, 2, 7, HostAbi.MC_1_21_1);
                check(lvl.chunkLookups > before40, "21 chunk ingest ran when HOOK_TERRAIN_REBUILD set");

                // VesselPatchHooks.onWorldUnload forwarded.
                VesselAotRuntime.drawStateCache().putSection(0, 9, 1, 9, "b_wu", 1L);
                ad.onWorldUnload();
                check(VesselAotRuntime.drawStateCache().getSection(0, 9, 1, 9) == null, "21 onWorldUnload forwarded to Vessel");

                // CMD_SYNTH_MOUSE (36) + re-entrancy suppression.
                drainEvents(rt.rings().clientEvent);
                rt.hostFrame().putFloat(HostAbi.HF_MOUSE_X, -1.0f);
                byte[] click = HostWorldActions.encodeSynthMouse(
                    40.0f, 30.0f, HostAbi.SYNTH_MOUSE_BUTTON_LEFT, HostAbi.SYNTH_MOUSE_ACTION_DOWN, 0);
                check(ad.onClientCommand(HostAbi.CMD_SYNTH_MOUSE, 0, click, 0, click.length), "21 CMD_SYNTH_MOUSE handled");
                checkEq(1, mc.mouseHandler.moves, "21 MouseHandler.onMove called");
                checkEq(1, mc.mouseHandler.presses, "21 MouseHandler.onPress called");
                check(mc.mouseHandler.sawFlag, "21 dispatching flag true inside onMove");
                checkEq(-1.0f, rt.hostFrame().getFloat(HostAbi.HF_MOUSE_X), "21 onMouseMove suppressed during synthetic dispatch");
                checkEq(0, drainEvents(rt.rings().clientEvent).size(), "21 onMouseButton suppressed EV_MOUSE echo");

                // CMD_DROP_ITEMS (10) pending queue + flush on onServerTick, and CMD_TELEPORT (4).
                V11Item21 customItem = new V11Item21();
                long keyBits = HostWorldActions.packItemKey(Xxh64.hash("demo:ingot"), 0);
                byte[] drop = HostWorldActions.encodeDropItems(0, 0, 1, 64, 2, keyBits, 2L);
                check(ad.onServerCommand(HostAbi.CMD_DROP_ITEMS, 0, drop, 0, drop.length), "21 CMD_DROP_ITEMS queued");
                checkEq(1, ad.worldActions().pendingDropCount(), "21 drop pending before server attach");
                ((HostWorldActions.ReflectiveItemStackResolver) ad.worldActions().itemResolver())
                    .registerItem("demo:ingot", customItem);
                V11Srv21 srv = new V11Srv21();
                srv.ow = lvl;
                V11Player21 pl = new V11Player21(lvl);
                srv.plist.players.add(pl);
                ad.onServerTick(srv);
                checkEq(0, ad.worldActions().pendingDropCount(), "21 pending drop flushed on server tick");
                checkEq(1, lvl.spawned.size(), "21 ItemEntity spawned");

                byte[] tp = HostWorldActions.encodeTeleport(50.0, 80.0, -10.0, 0, 120.0f, -5.0f, 0);
                check(ad.onServerCommand(HostAbi.CMD_TELEPORT, 0, tp, 0, tp.length), "21 CMD_TELEPORT handled");
                checkEq(1, pl.connection.calls, "21 connection.teleport invoked");
                check(Math.abs(pl.connection.x - 50.0) < 1e-6, "21 teleport x == 50");
            } finally {
                ad.uninstall();
                rt.shutdown();
            }
        } finally {
            VesselPatchHooks.resetForTest();
            HostSuite.tryDeleteTree(tmp);
        }
    }
    private static void testStaticHelpers() {
        checkEq(0, MinecraftAdapter21.encodeDimId(null), "dim null -> 0");
        checkEq(0, MinecraftAdapter21.encodeDimId("minecraft:overworld"), "dim overworld -> 0");
        checkEq(-1, MinecraftAdapter21.encodeDimId("minecraft:the_nether"), "dim nether -> -1");
        checkEq(1, MinecraftAdapter21.encodeDimId("minecraft:the_end"), "dim end -> 1");
        checkEq((int) Xxh64.hash("marrow:void"), MinecraftAdapter21.encodeDimId("marrow:void"), "dim custom hash");

        checkEq(RenderFrameSync.EYE_IN_AIR, MinecraftAdapter21.mapFogType(null), "fog null -> air");
        checkEq(RenderFrameSync.EYE_IN_AIR, MinecraftAdapter21.mapFogType(FakeFogType.NONE), "fog NONE -> air");
        checkEq(RenderFrameSync.EYE_IN_WATER, MinecraftAdapter21.mapFogType(FakeFogType.WATER), "fog WATER -> water");
        checkEq(RenderFrameSync.EYE_IN_LAVA, MinecraftAdapter21.mapFogType(FakeFogType.LAVA), "fog LAVA -> lava");
        checkEq(RenderFrameSync.EYE_IN_POWDER_SNOW, MinecraftAdapter21.mapFogType(FakeFogType.POWDER_SNOW),
            "fog POWDER_SNOW -> powder snow");
    }

    // -------------------------------------------------------------------------
    // 3. Real Blood-dumped 1.21.1.mvmap + minecraft-1.21.1-client.jar verify
    // -------------------------------------------------------------------------

    private static void testRealMvmapAndJarVerification(
        Path repoRoot, Path explicitMvmap, boolean requireReal
    ) throws Exception {
        byte[] rawMvmap;
        if (explicitMvmap != null) {
            rawMvmap = Files.readAllBytes(explicitMvmap);
            System.out.println("[MinecraftAdapter21Test] loaded explicit MVMAP: " + explicitMvmap
                + " (" + rawMvmap.length + " B)");
        } else {
            Path bloodExe = BloodMvmapDump.findBloodExecutable(repoRoot);
            if (repoRoot == null || bloodExe == null) {
                String msg = "real 1.21.1.mvmap dump unavailable (repoRoot=" + repoRoot + ", blood=" + bloodExe + ")";
                if (requireReal) {
                    check(false, msg);
                } else {
                    System.out.println("[MinecraftAdapter21Test] SKIP: " + msg);
                }
                return;
            }
            rawMvmap = BloodMvmapDump.dump("1.21.1", repoRoot, bloodExe);
            System.out.println("[MinecraftAdapter21Test] dumped real 1.21.1.mvmap via temp Blood dumper: "
                + rawMvmap.length + " B (temp dir deleted)");
        }

        SymbolTable rawTable = SymbolTable.parse(rawMvmap);
        checkEq(SymbolTable.MC_1_21_1, rawTable.mcCode(), "real MVMAP mcCode == 12101");
        check(!rawTable.isIdentityMode(), "real 1.21.1 MVMAP is obfuscated (not identity)");
        check(rawTable.classCount() >= 100, "real 1.21.1 classCount >= 100: " + rawTable.classCount());
        check(rawTable.fieldCount() >= 70, "real 1.21.1 fieldCount >= 70: " + rawTable.fieldCount());
        check(rawTable.methodCount() >= 200, "real 1.21.1 methodCount >= 200: " + rawTable.methodCount());

        // HJ-02 regression checks: PlayerList -> aur, ServerCommonPacketListenerImpl -> arr.
        checkEq("aur", rawTable.findClass(Mc21PatchPlan.MOJANG_PLAYER_LIST), "HJ-02 PlayerList -> aur");
        checkEq("arr", rawTable.findClass(Mc21PatchPlan.MOJANG_SERVER_COMMON_PACKET_LISTENER),
            "HJ-02 ServerCommonPacketListenerImpl -> arr");
        SymbolTable.Entry placeNew = rawTable.findMethod(
            Mc21PatchPlan.MOJANG_PLAYER_LIST,
            "placeNewPlayer",
            "(Lnet/minecraft/network/Connection;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/server/network/CommonListenerCookie;)V");
        check(placeNew != null && "a".equals(placeNew.name()) && "(Lvt;Laqv;Larj;)V".equals(placeNew.desc()),
            "HJ-02 PlayerList.placeNewPlayer -> aur.a(Lvt;Laqv;Larj;)V");
        SymbolTable.Entry removePl = rawTable.findMethod(
            Mc21PatchPlan.MOJANG_PLAYER_LIST,
            "remove",
            "(Lnet/minecraft/server/level/ServerPlayer;)V");
        check(removePl != null && "c".equals(removePl.name()) && "(Laqv;)V".equals(removePl.desc()),
            "HJ-02 PlayerList.remove -> aur.c(Laqv;)V");
        SymbolTable.Entry customPayload = rawTable.findMethod(
            Mc21PatchPlan.MOJANG_SERVER_COMMON_PACKET_LISTENER,
            "handleCustomPayload",
            "(Lnet/minecraft/network/protocol/common/ServerboundCustomPayloadPacket;)V");
        check(customPayload != null && "a".equals(customPayload.name()) && "(Laab;)V".equals(customPayload.desc()),
            "HJ-02 ServerCommonPacketListenerImpl.handleCustomPayload -> arr.a(Laab;)V");

        // Resolve plan directly from raw Blood-dumped 1.21.1.mvmap: zero missing required hooks.
        HostDiagRing rawDiag = new HostDiagRing();
        Mc21PatchPlan rawPlan = Mc21PatchPlan.resolve(rawTable, false, false, rawDiag);
        check(!rawPlan.hasMissingRequired(),
            "raw 1.21.1.mvmap has 0 unresolved required hooks"
                + (rawPlan.hasMissingRequired() ? ": " + rawPlan.unresolvedRequired() : ""));
        check(rawPlan.targetsClass("aur"), "raw plan targets aur (PlayerList)");
        check(rawPlan.targetsClass("arr"), "raw plan targets arr (ServerCommonPacketListenerImpl)");
        check(rawPlan.targetsClass("atp"), "raw plan targets atp (PackRepository)");
        checkEq("aur", rawPlan.runtimeClassName(Mc21PatchPlan.MOJANG_PLAYER_LIST), "raw plan runtimeClassName PlayerList");
        checkEq("arr", rawPlan.runtimeClassName(Mc21PatchPlan.MOJANG_SERVER_COMMON_PACKET_LISTENER),
            "raw plan runtimeClassName ServerCommonPacketListenerImpl");

        // Overlay javap-verified entries for Vessel AOT, renderSectionLayer, and Window.<init>/onFramebufferResize
        // when absent from the base MVMAP table (preserving any entry already shipped in builtin.blood).
        byte[] fullMvmap = overlayMissingEntries(rawMvmap, buildOverlayEntries());
        SymbolTable fullTable = SymbolTable.parse(fullMvmap);
        HostDiagRing fullDiag = new HostDiagRing();
        Mc21PatchPlan fullPlan = Mc21PatchPlan.resolve(fullTable, true, false, fullDiag);
        check(!fullPlan.hasMissingRequired(),
            "full plan 0 unresolved required" + (fullPlan.hasMissingRequired() ? ": " + fullPlan.unresolvedRequired() : ""));
        check(fullPlan.unresolvedOptional().isEmpty(),
            "full plan 0 unresolved optional"
                + (fullPlan.unresolvedOptional().isEmpty() ? "" : ": " + fullPlan.unresolvedOptional()));
        Mc21PatchPlan.ClassPlan lrPlan = fullPlan.classPlanByMojang(Mc21PatchPlan.MOJANG_LEVEL_RENDERER);
        check(lrPlan != null, "full plan includes LevelRenderer");
        if (lrPlan != null) {
            int vetoIdx = -1;
            int gbHeadIdx = -1;
            int cloudSkipIdx = -1;
            int cloudGbHeadIdx = -1;
            int gbCount = 0;
            List<Mc21PatchPlan.ResolvedHook> lrHooks = lrPlan.hooks();
            for (int i = 0; i < lrHooks.size(); i++) {
                Mc21PatchPlan.ResolvedHook rh = lrHooks.get(i);
                String tn = rh.hook().targetName;
                if ("onTerrainDraw".equals(tn) && rh.hook().point == ClassFilePatcherV2.Point.HEAD_VETO) {
                    vetoIdx = i;
                } else if ("shouldSkipVanillaClouds".equals(tn)
                    && rh.hook().point == ClassFilePatcherV2.Point.HEAD_VETO) {
                    cloudSkipIdx = i;
                } else if ("onGbufferRenderType".equals(tn)) {
                    gbCount++;
                    if (rh.hook().point == ClassFilePatcherV2.Point.HEAD) {
                        gbHeadIdx = i;
                    }
                } else if ("onGbufferPhase".equals(tn)) {
                    gbCount++;
                    if ("renderClouds".equals(rh.mojangMember())
                        && rh.hook().point == ClassFilePatcherV2.Point.HEAD) {
                        cloudGbHeadIdx = i;
                    }
                }
            }
            checkEq(6, gbCount, "LevelRenderer has 6 gbuffer hooks (renderSectionLayer/renderSky/renderClouds)");
            check(vetoIdx >= 0 && gbHeadIdx > vetoIdx,
                "renderSectionLayer gbuffer HEAD ordered after HEAD_VETO");
            check(cloudSkipIdx >= 0 && cloudGbHeadIdx > cloudSkipIdx,
                "renderClouds shouldSkipVanillaClouds HEAD_VETO ordered before gbuffer HEAD");
            boolean hasSetSectionDirty4 = false;
            for (ClassFilePatcherV2.MethodHook eh : lrPlan.extraMethodHooks()) {
                if ("(IIIZ)V".equals(eh.methodDesc) && "onSectionDirty".equals(eh.targetName)
                    && eh.point == ClassFilePatcherV2.Point.TAIL) {
                    hasSetSectionDirty4 = true;
                }
            }
            check(hasSetSectionDirty4, "LevelRenderer extraMethodHooks includes setSectionDirty(IIIZ)V -> onSectionDirty");
        }
        Mc21PatchPlan.ClassPlan mmPlan = fullPlan.classPlanByMojang(Mc21PatchPlan.MOJANG_MODEL_MANAGER);
        boolean hasReloadHead = false;
        if (mmPlan != null) {
            for (Mc21PatchPlan.ResolvedHook rh : mmPlan.hooks()) {
                if ("reload".equals(rh.mojangMember())
                    && rh.hook().point == ClassFilePatcherV2.Point.HEAD
                    && "onModelReloadBegin".equals(rh.hook().targetName)
                    && "()V".equals(rh.hook().targetDesc)) {
                    hasReloadHead = true;
                }
            }
        }
        check(hasReloadHead, "1.21.1 ModelManager.reload HEAD -> MarrowBridge.onModelReloadBegin()V");
        Mc21PatchPlan.ClassPlan glPlan = fullPlan.classPlanByMojang(Mc21PatchPlan.MOJANG_GL_STATE_MANAGER);
        boolean hasUseProg = false;
        boolean hasBindFbo = false;
        if (glPlan != null) {
            for (Mc21PatchPlan.ResolvedHook rh : glPlan.hooks()) {
                if ("_glUseProgram".equals(rh.mojangMember())
                    && rh.hook().point == ClassFilePatcherV2.Point.HEAD_FILTER_INT_ARG0
                    && "onGlUseProgram".equals(rh.hook().targetName)) {
                    hasUseProg = true;
                } else if ("_glBindFramebuffer".equals(rh.mojangMember())
                    && rh.hook().point == ClassFilePatcherV2.Point.HEAD_FILTER_INT_ARG1_FROM_01
                    && "onGlBindFramebuffer".equals(rh.hook().targetName)) {
                    hasBindFbo = true;
                }
            }
        }
        check(hasUseProg, "1.21.1 GlStateManager._glUseProgram HEAD_FILTER_INT_ARG0 -> onGlUseProgram");
        check(hasBindFbo, "1.21.1 GlStateManager._glBindFramebuffer HEAD_FILTER_INT_ARG1_FROM_01 -> onGlBindFramebuffer");

        String[] expectedRuntimeClasses = {
            "fgo", "gex", "ges", "ezv", "fhy", "fod", "fgn", "fgp", "fam", "ger",
            "net/minecraft/server/MinecraftServer", "aqu", "fzf",
            "aur", "arr", "aqw", "cso", "eu", "lt", "atp",
            "gst", "com/mojang/blaze3d/platform/GlStateManager"
        };
        for (String cls : expectedRuntimeClasses) {
            check(fullPlan.targetsClass(cls), "full plan targets " + cls);
        }
        // DataFixers (azx) and StateHolder (dte) are owned strictly by MCPT1 / McptLowerer.
        check(!fullPlan.targetsClass("azx"), "full plan omits duplicate DataFixers (azx)");
        check(!fullPlan.targetsClass("dte"), "full plan omits duplicate StateHolder (dte)");

        // Dedicated server plan excludes all client-only classes while keeping server + shared classes.
        Mc21PatchPlan srvPlan = Mc21PatchPlan.resolve(fullTable, false, true, new HostDiagRing());
        check(!srvPlan.hasMissingRequired(), "dedicated server plan 0 unresolved required");
        check(srvPlan.targetsClass("aur") && srvPlan.targetsClass("arr")
            && srvPlan.targetsClass("net/minecraft/server/MinecraftServer")
            && srvPlan.targetsClass("aqu") && srvPlan.targetsClass("aqw") && srvPlan.targetsClass("atp"),
            "dedicated server plan retains server/shared targets");
        check(!srvPlan.targetsClass("azx") && !srvPlan.targetsClass("dte"),
            "dedicated server plan omits duplicate DataFixers (azx) and StateHolder (dte)");
        check(!srvPlan.targetsClass("fgo") && !srvPlan.targetsClass("gex")
            && !srvPlan.targetsClass("fgn") && !srvPlan.targetsClass("fgp")
            && !srvPlan.targetsClass("fam") && !srvPlan.targetsClass("gst"),
            "dedicated server plan omits client-only targets");

        // PlanTransformer cache keys isolate stage, headless, and dedicated-server modes.
        Mc21PatchPlan visPlan = Mc21PatchPlan.resolve(fullTable, false, false, new HostDiagRing());
        String kHeadless = fullPlan.toClassFileTransformer(null, null).cacheKey("fam");
        String kVisible = visPlan.toClassFileTransformer(null, null).cacheKey("fam");
        String kServer = srvPlan.toClassFileTransformer(null, null).cacheKey("aqu");
        String kClientAqu = visPlan.toClassFileTransformer(null, null).cacheKey("aqu");
        check(kHeadless.startsWith("mc21|") && !kHeadless.equals(kVisible),
            "PlanTransformer cacheKey separates headless vs visible Window");
        check(!kServer.equals(kClientAqu),
            "PlanTransformer cacheKey separates dedicated server vs client");

        // Locate minecraft-1.21.1-client.jar via MARROW_PRISM_DIR / APPDATA / HOME.
        Path prismDir = findPrismDir();
        Path mcJar = prismDir != null
            ? prismDir.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
                .resolve("1.21.1").resolve("minecraft-1.21.1-client.jar")
            : null;
        if (mcJar == null || !Files.isRegularFile(mcJar)) {
            String msg = "minecraft-1.21.1-client.jar not found via MARROW_PRISM_DIR/APPDATA/HOME (prismDir=" + prismDir + ")";
            if (requireReal) {
                check(false, msg);
            } else {
                System.out.println("[MinecraftAdapter21Test] SKIP JAR verify: " + msg);
            }
            return;
        }

        List<Path> hierarchyJars = new ArrayList<Path>();
        hierarchyJars.add(mcJar);
        Path libsDir = prismDir.resolve("libraries");
        for (String rel : MC_1211_LIB_HINTS) {
            Path p = libsDir.resolve(rel.replace('/', File.separatorChar));
            if (Files.isRegularFile(p)) {
                hierarchyJars.add(p);
            }
        }

        Verifier24 verifier = Verifier24.create(hierarchyJars);
        if (verifier != null || requireReal) {
            check(verifier != null, "JDK 24+ ClassFile verifier active");
        } else {
            String spec = System.getProperty("java.specification.version", "8");
            System.out.println("[MinecraftAdapter21Test] SKIP ClassFile.verify (JRE " + spec + " < 24)");
        }
        Path cacheTmp = Files.createTempDirectory("marrow-mc21-cache-");
        try {
            byte[] agentHash = Blake3.hash("marrow-agent-test".getBytes(StandardCharsets.UTF_8));
            TransformCache cache = new TransformCache(cacheTmp, agentHash, fullTable.imageHash(), fullDiag);
            Mc21PatchPlan.PlanTransformer transformer = fullPlan.toClassFileTransformer(cache, fullDiag);

            try (JarFile jf = new JarFile(mcJar.toFile())) {
                int patchedClasses = 0;
                int verifiedClasses = 0;
                for (Mc21PatchPlan.ClassPlan cp : fullPlan.classPlans()) {
                    String rt = cp.runtimeOwner();
                    JarEntry je = jf.getJarEntry(rt + ".class");
                    check(je != null, "jar contains " + rt + ".class (" + cp.mojangOwner() + ")");
                    if (je == null) {
                        continue;
                    }
                    byte[] orig = readEntry(jf, je);
                    byte[] patched = transformer.transform(null, rt, null, null, orig);
                    check(patched != null && patched.length != orig.length,
                        "patched " + rt + " (" + cp.mojangOwner() + "): "
                            + orig.length + " -> " + (patched == null ? -1 : patched.length) + " B");
                    if (patched == null) {
                        continue;
                    }
                    patchedClasses++;

                    // Confirm every individual hook in ClassPlan matched (patching with just that hook returns non-null).
                    for (Mc21PatchPlan.ResolvedHook rh : cp.hooks()) {
                        byte[] single = ClassFilePatcherV2.patch(orig, Collections.singletonList(rh.hook()));
                        check(single != null, "single hook matched: " + rh);
                    }

                    // Confirm TransformCache hit on second transform produces identical bytes.
                    byte[] cached = transformer.transform(null, rt, null, null, orig);
                    check(Arrays.equals(patched, cached), "TransformCache hit identical for " + rt);

                    if (verifier != null) {
                        List<VerifyError> errs = verifier.verify(patched);
                        check(errs.isEmpty(), "ClassFile.verify(" + rt + " / " + cp.mojangOwner() + ")"
                            + (errs.isEmpty() ? "" : ": " + errs.get(0)));
                        if (errs.isEmpty()) {
                            verifiedClasses++;
                        }
                    }
                }
                HostCoreAgent.CoreClassTransformer wlCoreTx = new HostCoreAgent.CoreClassTransformer(
                    HostAbi.MC_1_21_1, true, false, fullTable, null, null, fullDiag);
                String[] wlTargets = new String[] { "net/minecraft/server/MinecraftServer", "guo", "fgo" };
                for (int wi = 0; wi < wlTargets.length; wi++) {
                    String wtName = wlTargets[wi];
                    JarEntry wje = jf.getJarEntry(wtName + ".class");
                    check(wje != null, "1.21.1 jar contains " + wtName + ".class");
                    if (wje == null) {
                        continue;
                    }
                    byte[] baseBytes = readEntry(jf, wje);
                    byte[] standalone = wlCoreTx.transform(null, wtName, null, null, baseBytes);
                    check(standalone != null && !Arrays.equals(baseBytes, standalone),
                        "standalone CoreClassTransformer patches " + wtName);
                    if (verifier != null && standalone != null) {
                        List<VerifyError> sErrs = verifier.verify(standalone);
                        check(sErrs.isEmpty(), "ClassFile.verify(standalone " + wtName + ")"
                            + (sErrs.isEmpty() ? "" : ": " + sErrs.get(0)));
                    }
                    byte[] afterPlan = transformer.transform(null, wtName, null, null, baseBytes);
                    byte[] stage2In = afterPlan != null ? afterPlan : baseBytes;
                    byte[] afterWl = wlCoreTx.transform(null, wtName, null, null, stage2In);
                    check(afterWl != null && !Arrays.equals(stage2In, afterWl),
                        "chained Mc21Plan+CoreClassTransformer patches " + wtName);
                    if (verifier != null && afterWl != null) {
                        List<VerifyError> errs = verifier.verify(afterWl);
                        check(errs.isEmpty(), "ClassFile.verify(chained " + wtName + ")"
                            + (errs.isEmpty() ? "" : ": " + errs.get(0)));
                    }
                }
                checkEq(0L, transformer.errorCount(), "PlanTransformer errorCount == 0");
                checkEq(fullPlan.targetClassCount(), patchedClasses, "every planned 1.21.1 class patched");
                if (verifier != null) {
                    checkEq(patchedClasses, verifiedClasses, "every patched 1.21.1 class passed ClassFile.verify");
                }
                // Verify supplemental 1.21.1 plans (CustomPacketPayload, ServerGamePacketListenerImpl,
                // ClientCommonPacketListenerImpl, Block) plus extra hooks on ServerPlayerGameMode and MinecraftServer.
                checkEq(6, fullPlan.supplementalClassPlans().size(),
                    "full 1.21.1 client plan has 6 supplemental class plans");
                checkEq(3, srvPlan.supplementalClassPlans().size(),
                    "dedicated server 1.21.1 plan has 3 supplemental class plans (omits client-only plans)");
                check(srvPlan.supplementalClassPlanByMojang(Mc21PatchPlan.MOJANG_CLIENT_COMMON_PACKET_LISTENER) == null,
                    "dedicated server 1.21.1 omits ClientCommonPacketListenerImpl");
                check(srvPlan.supplementalClassPlanByMojang(Mc21PatchPlan.MOJANG_SECTION_COMPILER) == null,
                    "dedicated server 1.21.1 omits SectionCompiler");
                check(srvPlan.supplementalClassPlanByMojang(Mc21PatchPlan.MOJANG_VERTEX_BUFFER) == null,
                    "dedicated server 1.21.1 omits VertexBuffer");
                check(fullPlan.supplementalClassPlanByMojang(Mc21PatchPlan.MOJANG_SECTION_COMPILER) != null,
                    "client 1.21.1 includes SectionCompiler supplemental plan");
                check(fullPlan.supplementalClassPlanByMojang(Mc21PatchPlan.MOJANG_VERTEX_BUFFER) != null,
                    "client 1.21.1 includes VertexBuffer supplemental plan");
                int supVerified = 0;
                for (Mc21PatchPlan.ClassPlan scp : fullPlan.supplementalClassPlans()) {
                    String rt = scp.runtimeOwner();
                    JarEntry je = jf.getJarEntry(rt + ".class");
                    check(je != null, "jar contains supplemental " + rt + ".class (" + scp.mojangOwner() + ")");
                    if (je == null) {
                        continue;
                    }
                    byte[] orig = readEntry(jf, je);
                    byte[] patched = transformer.transform(null, rt, null, null, orig);
                    check(patched != null && patched.length != orig.length,
                        "patched supplemental " + rt + " (" + scp.mojangOwner() + ")");
                    if (patched != null && verifier != null) {
                        List<VerifyError> errs = verifier.verify(patched);
                        check(errs.isEmpty(), "ClassFile.verify(supp " + rt + " / " + scp.mojangOwner() + ")"
                            + (errs.isEmpty() ? "" : ": " + errs.get(0)));
                        if (errs.isEmpty()) {
                            supVerified++;
                        }
                    }
                }
                if (verifier != null) {
                    checkEq(fullPlan.supplementalClassPlans().size(), supVerified,
                        "every supplemental 1.21.1 class passed ClassFile.verify");
                }
                Mc21PatchPlan.ClassPlan spgmCp = fullPlan.classPlanByMojang(Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE);
                if (spgmCp != null) {
                    byte[] spgmPatched = spgmCp.patch(readEntry(jf, jf.getJarEntry(spgmCp.runtimeOwner() + ".class")));
                    check(spgmPatched != null
                            && new String(spgmPatched, StandardCharsets.ISO_8859_1).contains("onDestroyBlockTail"),
                        "ServerPlayerGameMode patched bytes reference onDestroyBlockTail");
                }
                Mc21PatchPlan.ClassPlan srvCp = fullPlan.classPlanByMojang(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER);
                if (srvCp != null) {
                    byte[] srvPatched = srvCp.patch(readEntry(jf, jf.getJarEntry(srvCp.runtimeOwner() + ".class")));
                    check(srvPatched != null
                            && new String(srvPatched, StandardCharsets.ISO_8859_1).contains("onBeforeWorldLoad"),
                        "MinecraftServer patched bytes reference onBeforeWorldLoad");
                }
                System.out.println("[MinecraftAdapter21Test] verified " + verifiedClasses + "/" + patchedClasses
                    + " patched 1.21.1 classes (" + fullPlan.totalHooks() + " hooks, supplemental="
                    + supVerified + "/" + fullPlan.supplementalClassPlans().size() + ", hierarchyJars="
                    + hierarchyJars.size() + ") -> 0 VerifyErrors");

                // Also verify the raw (un-overlaid) plan patches aur, arr, and all required targets cleanly.
                for (Mc21PatchPlan.ClassPlan cp : rawPlan.classPlans()) {
                    JarEntry je = jf.getJarEntry(cp.runtimeOwner() + ".class");
                    check(je != null, "raw jar contains " + cp.runtimeOwner());
                    if (je == null) {
                        continue;
                    }
                    byte[] patched = cp.patch(readEntry(jf, je));
                    check(patched != null, "raw plan patched " + cp.runtimeOwner());
                    if (patched != null && verifier != null) {
                        List<VerifyError> errs = verifier.verify(patched);
                        check(errs.isEmpty(), "raw ClassFile.verify(" + cp.runtimeOwner() + ")"
                            + (errs.isEmpty() ? "" : ": " + errs.get(0)));
                    }
                }
            }
        } finally {
            if (verifier != null) {
                verifier.close();
            }
            HostSuite.tryDeleteTree(cacheTmp);
        }
    }


    public interface FakeRepoSource21 {}

    private static byte[] buildSyntheticPackRepositoryClass(String internalName, String elemInternalName) throws IOException {
        String arrDesc = "[L" + elemInternalName + ";";
        String ctorDesc = "(" + arrDesc + ")V";
        ByteArrayOutputStream cp = new ByteArrayOutputStream();
        java.io.DataOutputStream cd = new java.io.DataOutputStream(cp);
        cd.writeByte(1); cd.writeUTF(internalName);           // 1
        cd.writeByte(7); cd.writeShort(1);                    // 2 Class this
        cd.writeByte(1); cd.writeUTF("java/lang/Object");     // 3
        cd.writeByte(7); cd.writeShort(3);                    // 4 Class Object
        cd.writeByte(1); cd.writeUTF("<init>");               // 5
        cd.writeByte(1); cd.writeUTF("()V");                  // 6
        cd.writeByte(12); cd.writeShort(5); cd.writeShort(6); // 7 NAT Object.<init>
        cd.writeByte(10); cd.writeShort(4); cd.writeShort(7); // 8 Methodref Object.<init>
        cd.writeByte(1); cd.writeUTF(ctorDesc);               // 9
        cd.writeByte(1); cd.writeUTF("sources");              // 10
        cd.writeByte(1); cd.writeUTF(arrDesc);                // 11
        cd.writeByte(12); cd.writeShort(10); cd.writeShort(11); // 12 NAT sources
        cd.writeByte(9); cd.writeShort(2); cd.writeShort(12); // 13 Fieldref sources
        cd.writeByte(1); cd.writeUTF("Code");                 // 14
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        java.io.DataOutputStream d = new java.io.DataOutputStream(bos);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(52);
        d.writeShort(15);
        d.write(cp.toByteArray());
        d.writeShort(0x0021); // public super
        d.writeShort(2);      // this
        d.writeShort(4);      // super
        d.writeShort(0);      // interfaces
        d.writeShort(1);      // fields
        d.writeShort(0x0011); d.writeShort(10); d.writeShort(11); d.writeShort(0);
        d.writeShort(1);      // methods
        d.writeShort(0x0081); d.writeShort(5); d.writeShort(9); d.writeShort(1);
        d.writeShort(14);     // Code
        byte[] code = new byte[] {
            (byte) 0x2A, (byte) 0xB7, 0, 8,
            (byte) 0x2A, (byte) 0x2B, (byte) 0xB5, 0, 13,
            (byte) 0xB1
        };
        d.writeInt(12 + code.length);
        d.writeShort(2); d.writeShort(2);
        d.writeInt(code.length);
        d.write(code);
        d.writeShort(0); d.writeShort(0);
        d.writeShort(0);
        return bos.toByteArray();
    }

    private static void testPackRepositoryWrapExecution() throws Exception {
        String elem = FakeRepoSource21.class.getName().replace('.', '/');
        String repoName = "com/marrow/hostcore/SynthPackRepo21";
        List<MvEntry> entries = new ArrayList<MvEntry>();
        entries.add(rawClass(Mc21PatchPlan.MOJANG_PACK_REPOSITORY, repoName));
        entries.add(rawClass(Mc21PatchPlan.MOJANG_REPOSITORY_SOURCE, elem));
        SymbolTable st = SymbolTable.parse(SyntheticMvmap.encode(SymbolTable.MC_1_21_1, entries));
        Mc21PatchPlan plan = Mc21PatchPlan.resolve(st, false, false, new HostDiagRing());
        check(plan.targetsClass(repoName), "1.21.1 plan targets PackRepository");
        byte[] raw = buildSyntheticPackRepositoryClass(repoName, elem);
        final byte[] patched = plan.patch(repoName, raw);
        check(patched != null && patched.length > raw.length, "1.21.1 PackRepository.<init> patched");
        check(plan.patch(repoName, patched) == null, "1.21.1 PackRepository.<init> patch is idempotent");

        final FakeRepoSource21 s1 = new FakeRepoSource21() {};
        final FakeRepoSource21 s2 = new FakeRepoSource21() {};
        final AtomicInteger seenTag = new AtomicInteger();
        MarrowBridge.Dispatcher prev = MarrowBridge.dispatcher;
        MarrowBridge.dispatcher = (MarrowBridge.Dispatcher) Proxy.newProxyInstance(
            MarrowBridge.Dispatcher.class.getClassLoader(),
            new Class<?>[] { MarrowBridge.Dispatcher.class },
            new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    if ("wrapPackSources".equals(method.getName())) {
                        Object[] src = (Object[]) args[0];
                        seenTag.set(((Integer) args[1]).intValue());
                        return new FakeRepoSource21[] { (FakeRepoSource21) src[0], s2 };
                    }
                    if (method.getReturnType() == int.class) { return Integer.valueOf(0); }
                    if (method.getReturnType() == boolean.class) { return Boolean.FALSE; }
                    return null;
                }
            }
        );
        try {
            ClassLoader cl = new ClassLoader(MinecraftAdapter21Test.class.getClassLoader()) {
                @Override
                protected Class<?> findClass(String name) throws ClassNotFoundException {
                    if ("com.marrow.hostcore.SynthPackRepo21".equals(name)) {
                        return defineClass(name, patched, 0, patched.length);
                    }
                    return super.findClass(name);
                }
            };
            Class<?> c = cl.loadClass("com.marrow.hostcore.SynthPackRepo21");
            Object inst = c.getConstructor(FakeRepoSource21[].class).newInstance((Object) new FakeRepoSource21[] { s1 });
            FakeRepoSource21[] stored = (FakeRepoSource21[]) c.getField("sources").get(inst);
            checkEq(HostAbi.MC_1_21_1, seenTag.get(), "1.21.1 wrapPackSources received MC_1_21_1 tag");
            checkEq(2, stored.length, "1.21.1 PackRepository received wrapped 2-element RepositorySource[]");
            check(stored[0] == s1 && stored[1] == s2, "1.21.1 PackRepository preserved original and appended virtual source");
        } finally {
            MarrowBridge.dispatcher = prev;
        }
    }

    private static List<MvEntry> buildOverlayEntries() {
        List<MvEntry> out = new ArrayList<MvEntry>();
        out.add(rawClass(Mc21PatchPlan.MOJANG_MODEL_MANAGER, "gst"));
        out.add(rawClass(Mc21PatchPlan.MOJANG_MODEL_MANAGER_RELOAD_STATE, "gst$a"));
        out.add(rawClass(Mc21PatchPlan.MOJANG_PREPARATION_BARRIER, "aty$a"));
        out.add(rawClass(Mc21PatchPlan.MOJANG_RESOURCE_MANAGER, "aue"));
        out.add(rawClass(Mc21PatchPlan.MOJANG_PROFILER_FILLER, "bnf"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_MODEL_MANAGER,
            "reload",
            "(Lnet/minecraft/server/packs/resources/PreparableReloadListener$PreparationBarrier;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;Lnet/minecraft/util/profiling/ProfilerFiller;Ljava/util/concurrent/Executor;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;",
            "a",
            "(Laty$a;Laue;Lbnf;Lbnf;Ljava/util/concurrent/Executor;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_MODEL_MANAGER,
            "apply",
            "(Lnet/minecraft/client/resources/model/ModelManager$ReloadState;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
            "a",
            "(Lgst$a;Lbnf;)V"));
        out.add(rawClass(Mc21PatchPlan.MOJANG_GL_STATE_MANAGER, "com/mojang/blaze3d/platform/GlStateManager"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_GL_STATE_MANAGER, "_glUseProgram", "(I)V", "_glUseProgram", "(I)V"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_GL_STATE_MANAGER, "_glBindFramebuffer", "(II)V", "_glBindFramebuffer", "(II)V"));
        out.add(rawClass(Mc21PatchPlan.MOJANG_DATA_FIXERS, "azx"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_DATA_FIXERS,
            "createFixerUpper",
            "()Lcom/mojang/datafixers/DataFixerBuilder$Result;",
            "b",
            "()Lcom/mojang/datafixers/DataFixerBuilder$Result;"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_DATA_FIXERS,
            "optimize",
            "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;",
            "a",
            "(Ljava/util/Set;)Ljava/util/concurrent/CompletableFuture;"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_STATE_HOLDER,
            "populateNeighbours",
            "(Ljava/util/Map;)V",
            "a",
            "(Ljava/util/Map;)V"));
        out.add(rawClass(Mc21PatchPlan.MOJANG_POSE_STACK, "fbi"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_LEVEL_RENDERER,
            "renderSectionLayer",
            "(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
            "a",
            "(Lgfh;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_LEVEL_RENDERER,
            "renderSky",
            "(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FLnet/minecraft/client/Camera;ZLjava/lang/Runnable;)V",
            "a",
            "(Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FLffy;ZLjava/lang/Runnable;)V"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_LEVEL_RENDERER,
            "renderClouds",
            "(Lcom/mojang/blaze3d/vertex/PoseStack;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FDDD)V",
            "a",
            "(Lfbi;Lorg/joml/Matrix4f;Lorg/joml/Matrix4f;FDDD)V"));
        out.add(rawClass(Mc21PatchPlan.MOJANG_WINDOW_EVENT_HANDLER, "fan"));
        out.add(rawClass(Mc21PatchPlan.MOJANG_SCREEN_MANAGER, "fak"));
        out.add(rawClass(Mc21PatchPlan.MOJANG_DISPLAY_DATA, "faa"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_WINDOW,
            "<init>",
            "(Lcom/mojang/blaze3d/platform/WindowEventHandler;Lcom/mojang/blaze3d/platform/ScreenManager;Lcom/mojang/blaze3d/platform/DisplayData;Ljava/lang/String;Ljava/lang/String;)V",
            "<init>",
            "(Lfan;Lfak;Lfaa;Ljava/lang/String;Ljava/lang/String;)V"));
        out.add(rawMethod(
            Mc21PatchPlan.MOJANG_WINDOW,
            "onFramebufferResize",
            "(JII)V",
            "b",
            "(JII)V"));
        return out;
    }

    // -------------------------------------------------------------------------
    // 4. MinecraftAdapter21 integration tests with SymbolTable-bound fakes
    // -------------------------------------------------------------------------

    private static void testAdapterRuntimeIntegration() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-ad21-rt-");
        MarrowBridge.resetErrorsForTest();
        try {
            MockBackend backend = new MockBackend();
            backend.hooksMask = HostAbi.HOOK_INIT | HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_SERVER_TICK
                | HostAbi.HOOK_FRAME_BEGIN | HostAbi.HOOK_WORLD_POST | HostAbi.HOOK_HUD_2D
                | HostAbi.HOOK_FRAME_END | HostAbi.HOOK_INPUT | HostAbi.HOOK_PLAYER_JOIN
                | HostAbi.HOOK_PLAYER_LEAVE | HostAbi.HOOK_NET_C2S | HostAbi.HOOK_BLOCK_BREAK
                | HostAbi.HOOK_BLOCK_PLACE | HostAbi.HOOK_BLOCK_INTERACT | HostAbi.HOOK_CHUNK_LOAD
                | HostAbi.HOOK_CHUNK_UNLOAD | HostAbi.HOOK_WORLD_LOAD | HostAbi.HOOK_WORLD_SAVE
                | HostAbi.HOOK_TERRAIN_DRAW | HostAbi.HOOK_TERRAIN_REBUILD
                | HostAbi.HOOK_WORLD_RENDER_INSTANCED;
            HostCoreRuntime rt = new HostCoreRuntime(backend, tmp, HostAbi.MC_1_21_1, true, false, false);
            rt.loadMappings(buildFakeMvmap());
            rt.init();

            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            ad.install();
            try {
                // Prepare fake 1.21.1 client world.
                FakeMc mc = new FakeMc();
                mc.window.handle = 0x1234L;
                mc.window.w = 1920;
                mc.window.h = 1080;
                mc.window.sw = 960;
                mc.window.sh = 540;
                mc.window.scale = 2.0d;
                mc.rt.h = 7;
                mc.rt.colorTex = 11;
                mc.rt.depthTex = 12;
                mc.tm.textures.put("minecraft:textures/atlas/blocks.png", new FakeTex(42));
                mc.j.lt.d = new FakeTex(55);
                mc.j.depthFar = 512.0f;
                mc.j.cam.pos = new FakeVec3(10.5d, 64.25d, -3.75d);
                mc.j.cam.pitch = -15.0f;
                mc.j.cam.yaw = 90.0f;
                mc.j.cam.fog = FakeFogType.WATER;
                mc.r.dayTime = 6000L;
                mc.r.rain = 0.5f;
                mc.r.thunder = 0.25f;
                mc.r.dimKey = new FakeRk(new FakeRl("minecraft:overworld"));
                mc.r.clientSide = true;
                mc.s = new FakePlayer(1, UUID.randomUUID(), "Local", mc.r, 10.5d, 64.0d, -3.75d, 90.0f, -15.0f, 0);
                mc.s.health = 18.5f;

                MarrowBridge.onInit(mc, HostAbi.MC_1_21_1);
                MarrowBridge.onFrameBegin(mc);

                OffHeapRegion hf = rt.hostFrame();
                checkEq(7, hf.getInt(HostAbi.HF_MAIN_FBO_ID), "HF_MAIN_FBO_ID == 7");
                checkEq(11, hf.getInt(HostAbi.HF_MAIN_COLOR_TEX), "HF_MAIN_COLOR_TEX == 11");
                checkEq(12, hf.getInt(HostAbi.HF_MAIN_DEPTH_TEX), "HF_MAIN_DEPTH_TEX == 12");
                checkEq(42, hf.getInt(HostAbi.HF_TERRAIN_ATLAS_TEX), "HF_TERRAIN_ATLAS_TEX == 42");
                checkEq(55, hf.getInt(HostAbi.HF_LIGHTMAP_TEX_ID), "HF_LIGHTMAP_TEX_ID == 55");
                checkEq(RenderFrameSync.EYE_IN_WATER, hf.getInt(HostAbi.HF_EYE_IN_WATER), "HF_EYE_IN_WATER == WATER");
                checkEq(512.0f, hf.getFloat(HostAbi.HF_DEPTH_FAR), "HF_DEPTH_FAR == 512");
                checkEq(1920, hf.getInt(HostAbi.HF_FB_WIDTH), "HF_FB_WIDTH == 1920");
                checkEq(1080, hf.getInt(HostAbi.HF_FB_HEIGHT), "HF_FB_HEIGHT == 1080");
                checkEq(6000L, hf.getLong(HostAbi.HF_WORLD_TIME_TICKS), "HF_WORLD_TIME_TICKS == 6000");
                checkEq(18.5f, hf.getFloat(HostAbi.HF_PLAYER_HEALTH), "HF_PLAYER_HEALTH == 18.5");
                checkEq(1L, hf.getLong(HostAbi.HF_LOCAL_PLAYER_ENTITY), "HF_LOCAL_PLAYER_ENTITY == 1");
                checkEq(10.5d, hf.getDouble(HostAbi.HF_CAM_POS), "HF_CAM_POS.x");
                checkEq(64.25d, hf.getDouble(HostAbi.HF_CAM_POS + 8L), "HF_CAM_POS.y");
                checkEq(-3.75d, hf.getDouble(HostAbi.HF_CAM_POS + 16L), "HF_CAM_POS.z");
                checkEq(90.0f, hf.getFloat(HostAbi.HF_CAM_YAW), "HF_CAM_YAW");
                checkEq(-15.0f, hf.getFloat(HostAbi.HF_CAM_PITCH), "HF_CAM_PITCH");

                // Switch fog type to LAVA and check update on next frame.
                mc.j.cam.fog = FakeFogType.LAVA;
                MarrowBridge.onFrameBegin(mc);
                checkEq(RenderFrameSync.EYE_IN_LAVA, hf.getInt(HostAbi.HF_EYE_IN_WATER), "HF_EYE_IN_WATER == LAVA");

                // World matrices + inverse + OUT_CAMERA_OVERRIDE + OUT_SET_ANGLES.
                FakeMat4 mv = FakeMat4.translation(2.0f, 3.0f, 4.0f);
                FakeMat4 proj = FakeMat4.identity();
                backend.onDispatch = new MockBackend.DispatchCallback() {
                    @Override
                    public int onDispatch(OffHeapRegion frame, long hookBit) {
                        if (hookBit == HostAbi.HOOK_WORLD_POST) {
                            frame.putInt(HostAbi.HF_OUT_FREECAM_ACTIVE, 1);
                            frame.putDouble(HostAbi.HF_OUT_FREECAM_POS, 100.0d);
                            frame.putDouble(HostAbi.HF_OUT_FREECAM_POS + 8L, 80.0d);
                            frame.putDouble(HostAbi.HF_OUT_FREECAM_POS + 16L, -50.0d);
                            frame.putFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH, 45.0f);
                            frame.putFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH + 4L, 20.0f);
                            frame.putInt(HostAbi.HF_OUT_FLAGS, HostAbi.OUT_CAMERA_OVERRIDE | HostAbi.OUT_SET_ANGLES);
                            return HostAbi.OUT_CAMERA_OVERRIDE | HostAbi.OUT_SET_ANGLES;
                        }
                        return backend.nextOutFlags;
                    }
                };
                MarrowBridge.onWorldPost(mc.f, mv, proj, HostAbi.MC_1_21_1);
                checkEq(2.0f, hf.getFloat(HostAbi.HF_GBUFFER_MV + 12L * 4L), "HF_GBUFFER_MV tx == 2");
                checkEq(0.0f, hf.getFloat(HostAbi.HF_GBUFFER_MV_INV + 12L * 4L), "HF_GBUFFER_MV_INV skipped when shaders off");
                int[] invProgs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                invProgs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 1;
                rt.setGbufferShaderPrograms(true, invProgs, 0, 0, 1024, 0, 0, 0);
                try {
                    MarrowBridge.onWorldPost(mc.f, mv, proj, HostAbi.MC_1_21_1);
                } finally {
                    rt.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
                }
                checkEq(-2.0f, hf.getFloat(HostAbi.HF_GBUFFER_MV_INV + 12L * 4L), "HF_GBUFFER_MV_INV tx == -2 when shaders on");
                checkEq(100.0d, mc.j.cam.setX, "OUT_CAMERA_OVERRIDE setPosition.x");
                checkEq(80.0d, mc.j.cam.setY, "OUT_CAMERA_OVERRIDE setPosition.y");
                checkEq(-50.0d, mc.j.cam.setZ, "OUT_CAMERA_OVERRIDE setPosition.z");
                checkEq(45.0f, mc.j.cam.setYaw, "OUT_CAMERA_OVERRIDE setRotation yaw (yRot)");
                checkEq(20.0f, mc.j.cam.setPitch, "OUT_CAMERA_OVERRIDE setRotation pitch (xRot)");
                checkEq(45.0f, mc.s.yaw, "OUT_SET_ANGLES player yaw");
                checkEq(20.0f, mc.s.pitch, "OUT_SET_ANGLES player pitch");
                backend.onDispatch = null;
                hf.putInt(HostAbi.HF_OUT_FLAGS, 0);
                hf.putInt(HostAbi.HF_OUT_FREECAM_ACTIVE, 0);

                // Input: EV_CHAR, EV_SCROLL, EV_KEY, EV_MOUSE_BTN, foreign window ignored.
                check(!ad.onChar(0x1234L, 'A', InputDpiNormalizer.MOD_SHIFT), "onChar 'A' pass-through");
                check(!ad.onChar(0x1234L, 0x0A, 0), "onChar control rejected");
                check(!ad.onChar(0x1234L, 0xD800, 0), "onChar surrogate rejected");
                check(!ad.onChar(0x9999L, 'B', 0), "onChar foreign window ignored");
                backend.nextOutFlags = HostAbi.OUT_CANCEL_EVENT;
                check(ad.onScroll(0x1234L, 0.5d, -1.5d), "onScroll vetoed on OUT_CANCEL_EVENT");
                check(!ad.onScroll(0x1234L, 0.0d, 0.0d), "onScroll zero delta dropped");
                check(!ad.onScroll(0x1234L, Double.NaN, 1.0d), "onScroll NaN dropped");
                check(ad.onKey(0x1234L, InputDpiNormalizer.KEY_ESCAPE, 1, InputDpiNormalizer.KEY_ACTION_PRESS, 0),
                    "Escape press vetoed when consumed");
                backend.nextOutFlags = 0;
                check(ad.onKey(0x1234L, InputDpiNormalizer.KEY_ESCAPE, 1, InputDpiNormalizer.KEY_ACTION_REPEAT, 0),
                    "Escape repeat stays suppressed until release");
                check(!ad.onKey(0x1234L, InputDpiNormalizer.KEY_ESCAPE, 1, InputDpiNormalizer.KEY_ACTION_RELEASE, 0),
                    "Escape release clears suppression");
                ad.onMouseMove(0x1234L, 100.0d, 200.0d);
                checkEq(200.0f, hf.getFloat(HostAbi.HF_MOUSE_X), "mouse X scaled 2x HiDPI");
                checkEq(400.0f, hf.getFloat(HostAbi.HF_MOUSE_Y), "mouse Y scaled 2x HiDPI");

                List<int[]> clientEvents = drainEvents(rt.rings().clientEvent);
                check(clientEvents.size() >= 2, "clientEvent ring received EV_CHAR + EV_SCROLL");
                checkEq(HostAbi.EV_CHAR, clientEvents.get(0)[0], "event[0] EV_CHAR");
                checkEq((int) 'A', clientEvents.get(0)[2], "event[0] codepoint 'A'");
                checkEq(HostAbi.EV_SCROLL, clientEvents.get(1)[0], "event[1] EV_SCROLL");
                checkEq(Float.floatToIntBits(0.5f), clientEvents.get(1)[2], "event[1] scroll dx=0.5");
                checkEq(Float.floatToIntBits(-1.5f), clientEvents.get(1)[3], "event[1] scroll dy=-1.5");

                // Terrain draw HEAD_VETO & setSectionDirty (fail open unless OUT_CANCEL_EVENT + draw mask match).
                backend.nextOutFlags = 0;
                hf.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK, 0);
                check(!ad.onTerrainDraw(mc.f, "solid", 0, 0, 0, mv, proj, HostAbi.MC_1_21_1),
                    "onTerrainDraw false without cancel");
                backend.nextOutFlags = HostAbi.OUT_CANCEL_EVENT;
                check(!ad.onTerrainDraw(mc.f, "solid", 0, 0, 0, mv, proj, HostAbi.MC_1_21_1),
                    "onTerrainDraw fails open when HF_TERRAIN_DRAW_PASS_MASK is 0");
                hf.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK, HostAbi.TERRAIN_PASS_BIT_SOLID);
                check(ad.onTerrainDraw(mc.f, "solid", 0, 0, 0, mv, proj, HostAbi.MC_1_21_1),
                    "onTerrainDraw true on OUT_CANCEL_EVENT + matching draw mask");
                hf.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK, 0);
                backend.nextOutFlags = 0;
                ad.onSectionDirty(mc.f, 3, -1, 5, HostAbi.MC_1_21_1);
                checkEq(1L, ad.dirtySectionEvents(), "onSectionDirty increments counter");
                checkEq(1, hf.getInt(HostAbi.HF_CHUNK_DIRTY), "onSectionDirty sets HF_CHUNK_DIRTY");

                // FogRenderer override.
                FakeFog.d = 0.0f; FakeFog.e = 0.0f; FakeFog.f = 0.0f;
                MarrowBridge.setFogOverride(0xFF8000FF);
                MarrowBridge.onFogColor(mc.j.cam);
                checkEq(1.0f, FakeFog.d, "FogRenderer.fogRed blended to 1.0");
                check(FakeFog.e > 0.49f && FakeFog.e < 0.51f, "FogRenderer.fogGreen blended to ~0.5");
                checkEq(0.0f, FakeFog.f, "FogRenderer.fogBlue blended to 0.0");
                MarrowBridge.setFogOverride(0);

                // Multi-player PlayerInvSync + onNetC2S.
                FakeItem diamond = new FakeItem("minecraft:diamond");
                FakeItem iron = new FakeItem("minecraft:iron_ingot");
                FakeReg.ITEM.register("minecraft:diamond", diamond);
                FakeReg.ITEM.register("minecraft:iron_ingot", iron);
                long diamondHash = Xxh64.hash("minecraft:diamond");
                long ironHash = Xxh64.hash("minecraft:iron_ingot");

                FakeLevel ow = new FakeLevel("minecraft:overworld", false);
                FakeLevel nether = new FakeLevel("minecraft:the_nether", false);
                FakeLevel end = new FakeLevel("minecraft:the_end", false);
                FakeSrv srv = new FakeSrv(ow, Arrays.asList(ow, nether, end));
                FakePlayer p1 = new FakePlayer(101, new UUID(1L, 2L), "Alice", ow, 1, 64, 2, 10, 5, 0);
                FakePlayer p2 = new FakePlayer(202, new UUID(3L, 4L), "Bob", nether, 5, 70, 6, 20, -5, 1);
                p1.inv.set(0, new FakeStack(diamond, 8));
                p2.inv.set(0, new FakeStack(iron, 3));
                srv.plist.players.add(p1);
                srv.plist.players.add(p2);

                MarrowBridge.onPlayerJoin(p1);
                MarrowBridge.onPlayerJoin(p2);
                MarrowBridge.onServerTick(srv);
                checkEq(2, rt.playerInvSync().playerCount(), "2 players tracked in PlayerInvSync");
                checkEq(diamondHash, rt.playerInvSync().getSlot(101L, 0).itemHash(), "p1 slot 0 == diamond");
                checkEq(ironHash, rt.playerInvSync().getSlot(202L, 0).itemHash(), "p2 slot 0 == iron");
                checkEq(-1, rt.playerInvSync().getPlayerHeader(202L).dim(), "p2 dim == -1 (nether)");

                // Mutate ONLY p2 slot 0 via CMD_SET_PLAYER_SLOT; verify p1 is untouched.
                byte[] setSlotPayload = PlayerInvSync.encodeSetPlayerSlotCmd(0, 12, diamondHash, 202L, 0);
                pushCmd(rt.rings().serverCmd, HostAbi.CMD_SET_PLAYER_SLOT, 0, setSlotPayload);
                rt.drainServerCommands();
                checkEq(12, p2.inv.get(0).count, "p2 slot 0 updated to 12");
                check(p2.inv.get(0).item == diamond, "p2 slot 0 updated to diamond");
                checkEq(8, p1.inv.get(0).count, "p1 slot 0 untouched (8)");

                MarrowBridge.onPlayerLeave(p1);
                checkEq(1, rt.playerInvSync().playerCount(), "leaving p1 leaves 1 player");
                check(!rt.playerInvSync().hasPlayer(101L) && rt.playerInvSync().hasPlayer(202L),
                    "only p1 removed on leave");

                MarrowBridge.onNetC2S("custom-pkt");
                checkEq(1L, ad.netC2sCount(), "onNetC2S count == 1");
                checkEq("custom-pkt", ad.lastNetPacket(), "onNetC2S recorded packet");

                // WorldEventGate: client drop, single-fire dedup, veto masking, passive suppression.
                FakePos bp = new FakePos(4, 65, -2);
                FakeGm clientGm = new FakeGm(mc.r, mc.s);
                FakeGm serverGm = new FakeGm(ow, p2);
                final AtomicInteger breakDispatches = new AtomicInteger();
                backend.onDispatch = new MockBackend.DispatchCallback() {
                    @Override
                    public int onDispatch(OffHeapRegion frame, long hookBit) {
                        if (hookBit == HostAbi.HOOK_BLOCK_BREAK) {
                            breakDispatches.incrementAndGet();
                            return backend.nextOutFlags;
                        }
                        return 0;
                    }
                };
                checkEq(0, MarrowBridge.onBlockEvent(HostAbi.EV_BLOCK_BREAK, clientGm, bp, null, null, HostAbi.MC_1_21_1),
                    "client-side break returns 0");
                checkEq(0, breakDispatches.get(), "client-side break dropped by WorldEventGate");

                // Non-cancel flag OUT_DIRTY_CHUNKS must NOT veto destroyBlock HEAD_VETO.
                backend.nextOutFlags = HostAbi.OUT_DIRTY_CHUNKS;
                checkEq(0, MarrowBridge.onBlockEvent(HostAbi.EV_BLOCK_BREAK, serverGm, bp, null, null, HostAbi.MC_1_21_1),
                    "non-cancel flag masked to 0 for destroyBlock HEAD_VETO");
                checkEq(1, breakDispatches.get(), "server-side break dispatched once");
                // Same-tick duplicate dropped.
                checkEq(0, MarrowBridge.onBlockEvent(HostAbi.EV_BLOCK_BREAK, serverGm, bp, null, null, HostAbi.MC_1_21_1),
                    "duplicate break in same tick dropped");
                checkEq(1, breakDispatches.get(), "duplicate break did not re-dispatch");

                // Next server tick: OUT_CANCEL_EVENT vetoes destroyBlock.
                MarrowBridge.onServerTick(srv);
                backend.nextOutFlags = HostAbi.OUT_CANCEL_EVENT;
                checkEq(HostAbi.OUT_CANCEL_EVENT,
                    MarrowBridge.onBlockEvent(HostAbi.EV_BLOCK_BREAK, serverGm, bp, null, null, HostAbi.MC_1_21_1),
                    "OUT_CANCEL_EVENT vetoes destroyBlock");
                checkEq(2, breakDispatches.get(), "next-tick break dispatched");

                // Passive removal suppressed inside enterPlayerDestroy.
                MarrowBridge.onServerTick(srv);
                ad.enterPlayerDestroy();
                try {
                    ad.onPassiveBlockRemove(null, ow, new FakePos(9, 65, 9));
                } finally {
                    ad.exitPlayerDestroy();
                }
                checkEq(2, breakDispatches.get(), "passive removal suppressed during destroy");
                backend.onDispatch = null;
                backend.nextOutFlags = 0;

                // CMD_SET_BLOCK (v2 20 B + block ID) with dim + stateMeta, plus air removal.
                FakeBlock stone = new FakeBlock("minecraft:stone", 4);
                FakeReg.BLOCK.register("minecraft:stone", stone);
                byte[] setNether = encodeSetBlock(-1, 7, 32, -8, 0, "stone");
                pushCmd(rt.rings().serverCmd, HostAbi.CMD_SET_BLOCK, 2, setNether); // flags=2 -> stateMeta=2
                byte[] remOw = encodeSetBlock(0, 1, 2, 3, 0, null);
                pushCmd(rt.rings().serverCmd, HostAbi.CMD_SET_BLOCK, 0, remOw);
                // CMD_BLOCK_BATCH (v2 16 B header + 2 * 16 B BlockEdit) in the end (dim=1), visualOnly=1.
                long e0Pos = WorldEventGate.packBlockPos(10, 60, -10);
                long e1Pos = WorldEventGate.packBlockPos(11, 61, -11);
                FakeBlock.BY_STATE_ID.put(Integer.valueOf(77), stone.states.get(0));
                byte[] batchEnd = encodeBlockBatch(1, 1, new long[][] {
                    { e0Pos, 77, 3, 0 },
                    { e1Pos, 0, 0, 0 }
                });
                pushCmd(rt.rings().serverCmd, HostAbi.CMD_BLOCK_BATCH, 0, batchEnd);
                rt.drainServerCommands();

                checkEq(1, nether.sets.size(), "nether received 1 setBlock");
                checkEq("7,32,-8:minecraft:stone#2:f3", nether.sets.get(0), "nether setBlock dim/stateMeta/flags=3");
                checkEq(1, ow.removes.size(), "overworld received 1 removeBlock");
                checkEq("1,2,3", ow.removes.get(0), "overworld removeBlock coords");
                checkEq(1, end.sets.size(), "end received 1 batch setBlock");
                checkEq("10,60,-10:minecraft:stone#3:f2", end.sets.get(0), "end batch stateMeta=3 visualOnly flags=2");
                checkEq(1, end.removes.size(), "end received 1 batch removeBlock");
                checkEq("11,61,-11", end.removes.get(0), "end batch removeBlock coords");

                // CMD_MARK_SECTION_DIRTY (12 B) & CMD_DIRTY_CHUNK (16 B).
                pushCmd(rt.rings().clientCmd, HostAbi.CMD_MARK_SECTION_DIRTY, 0, leInts(2, -1, 7));
                pushCmd(rt.rings().clientCmd, HostAbi.CMD_DIRTY_CHUNK, 0, leInts(0, 32, -16, 48));
                rt.drainClientCommands();
                checkEq(Arrays.asList("S:2,-1,7", "N:2,-1,3"), mc.f.dirtyCalls,
                    "CMD_MARK_SECTION_DIRTY + CMD_DIRTY_CHUNK forwarded to LevelRenderer");

                checkEq(0L, MarrowBridge.errorCount(), "MarrowBridge.errorCount == 0");
                int diagErrors = 0;
                for (HostDiagRing.Entry de : rt.diagnostics().snapshot()) {
                    if (de.severity() == HostDiagRing.Severity.ERROR) {
                        diagErrors++;
                        System.err.println("  DIAG ERROR: " + de);
                    }
                }
                checkEq(0, diagErrors, "HostDiagRing recorded 0 ERROR entries");
            } finally {
                ad.uninstall();
                rt.shutdown();
            }
        } finally {
            HostSuite.tryDeleteTree(tmp);
        }
    }

    // -------------------------------------------------------------------------
    // Encoding & ring helpers
    // -------------------------------------------------------------------------

    private static byte[] leInts(int... vals) {
        byte[] out = new byte[vals.length * 4];
        for (int i = 0; i < vals.length; i++) {
            Xxh64.putLe32(out, i * 4, vals[i]);
        }
        return out;
    }

    private static byte[] encodeSetBlock(int dim, int x, int y, int z, int stateId, String blockId) {
        byte[] nameBytes = blockId != null ? blockId.getBytes(StandardCharsets.UTF_8) : new byte[0];
        byte[] out = new byte[20 + nameBytes.length];
        Xxh64.putLe32(out, 0, dim);
        Xxh64.putLe32(out, 4, x);
        Xxh64.putLe32(out, 8, y);
        Xxh64.putLe32(out, 12, z);
        Xxh64.putLe32(out, 16, stateId);
        System.arraycopy(nameBytes, 0, out, 20, nameBytes.length);
        return out;
    }

    private static byte[] encodeBlockBatch(int dim, int flags, long[][] edits) {
        byte[] out = new byte[16 + edits.length * 16];
        Xxh64.putLe32(out, 0, dim);
        Xxh64.putLe32(out, 4, edits.length);
        Xxh64.putLe32(out, 8, flags);
        Xxh64.putLe32(out, 12, 0);
        for (int i = 0; i < edits.length; i++) {
            int o = 16 + i * 16;
            long pos64 = edits[i][0];
            Xxh64.putLe32(out, o, (int) pos64);
            Xxh64.putLe32(out, o + 4, (int) (pos64 >>> 32));
            Xxh64.putLe32(out, o + 8, (int) edits[i][1]);
            int meta = (int) edits[i][2];
            int light = (int) edits[i][3];
            out[o + 12] = (byte) (meta & 0xFF);
            out[o + 13] = (byte) ((meta >>> 8) & 0xFF);
            out[o + 14] = (byte) (light & 0xFF);
            out[o + 15] = (byte) ((light >>> 8) & 0xFF);
        }
        return out;
    }

    private static void pushCmd(DualSpscRing ring, int opcode, int flags, byte[] payload) {
        byte[] rec = HostCoreRuntime.encodeCommandRecord(opcode, flags, payload, 0, payload.length);
        check(ring.tryPush(rec, 0, rec.length), "pushed cmd opcode=" + opcode);
    }

    private static List<int[]> drainEvents(DualSpscRing ring) {
        List<int[]> out = new ArrayList<int[]>();
        byte[] buf = new byte[16];
        while (true) {
            int n = ring.tryPop(buf, 0, buf.length);
            if (n < 0) {
                break;
            }
            if (n == 16) {
                int kind = (buf[0] & 0xFF) | ((buf[1] & 0xFF) << 8);
                int mods = (buf[2] & 0xFF) | ((buf[3] & 0xFF) << 8);
                out.add(new int[] { kind, mods, Xxh64.le32(buf, 4), Xxh64.le32(buf, 8), Xxh64.le32(buf, 12) });
            }
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // MVMAP v1 binary helpers (matching SymbolTableTest & mvmap.blood)
    // -------------------------------------------------------------------------

    private static MvEntry rawClass(String mojang, String obf) {
        return new MvEntry("C\t" + mojang, obf, "", SymbolTable.KIND_CLASS);
    }

    private static MvEntry rawField(String owner, String name, String obfName, String obfDesc) {
        return new MvEntry("F\t" + owner + "\t" + name, obfName, obfDesc, SymbolTable.KIND_FIELD);
    }

    private static MvEntry rawMethod(String owner, String name, String mojangDesc, String obfName, String obfDesc) {
        return new MvEntry("M\t" + owner + "\t" + name + "\t" + mojangDesc, obfName, obfDesc, SymbolTable.KIND_METHOD);
    }

    private static byte[] overlayMissingEntries(byte[] baseImg, List<MvEntry> extras) throws IOException {
        int mcCode = Xxh64.le32(baseImg, 8);
        int cc = Xxh64.le32(baseImg, 12);
        int fc = Xxh64.le32(baseImg, 16);
        int mc = Xxh64.le32(baseImg, 20);
        int total = cc + fc + mc;
        int poolStart = SymbolTable.HEADER_BYTES + total * SymbolTable.ENTRY_BYTES;
        Map<String, MvEntry> merged = new LinkedHashMap<String, MvEntry>(total + extras.size());
        for (int i = 0; i < total; i++) {
            int off = SymbolTable.HEADER_BYTES + i * SymbolTable.ENTRY_BYTES;
            int ko = Xxh64.le32(baseImg, off + 8);
            int kl = Xxh64.le32(baseImg, off + 12);
            int no = Xxh64.le32(baseImg, off + 16);
            int nl = Xxh64.le32(baseImg, off + 20);
            int doff = Xxh64.le32(baseImg, off + 24);
            int dl = Xxh64.le32(baseImg, off + 28);
            int flags = Xxh64.le32(baseImg, off + 32);
            String key = new String(baseImg, poolStart + ko, kl, StandardCharsets.UTF_8);
            String name = new String(baseImg, poolStart + no, nl, StandardCharsets.UTF_8);
            String desc = dl > 0 ? new String(baseImg, poolStart + doff, dl, StandardCharsets.UTF_8) : "";
            merged.put(key, new MvEntry(key, name, desc, flags));
        }
        for (MvEntry e : extras) {
            if (!merged.containsKey(e.key)) {
                merged.put(e.key, e);
            }
        }
        return SyntheticMvmap.encode(mcCode, new ArrayList<MvEntry>(merged.values()));
    }

    // -------------------------------------------------------------------------
    // JDK 24+ reflective ClassFile.verify() with JAR hierarchy resolver
    // -------------------------------------------------------------------------

    private static final class Verifier24 implements AutoCloseable {
        private final Object classFile;
        private final Method verifyMethod;
        private final List<JarFile> jars;

        private Verifier24(Object classFile, Method verifyMethod, List<JarFile> jars) {
            this.classFile = classFile;
            this.verifyMethod = verifyMethod;
            this.jars = jars;
        }

        static Verifier24 create(List<Path> jarPaths) throws Exception {
            Class<?> cfCls;
            try {
                cfCls = Class.forName("java.lang.classfile.ClassFile");
            } catch (ClassNotFoundException e) {
                String spec = System.getProperty("java.specification.version", "8");
                if (!spec.startsWith("1.") && Integer.parseInt(spec) >= 24) {
                    throw new IllegalStateException("JDK " + spec + " missing ClassFile API", e);
                }
                return null;
            }
            Class<?> chrCls = Class.forName("java.lang.classfile.ClassHierarchyResolver");
            Class<?> infoCls = Class.forName("java.lang.classfile.ClassHierarchyResolver$ClassHierarchyInfo");
            Class<?> optCls = Class.forName("java.lang.classfile.ClassFile$Option");
            Class<?> chrOptCls = Class.forName("java.lang.classfile.ClassFile$ClassHierarchyResolverOption");
            Class<?> cdCls = Class.forName("java.lang.constant.ClassDesc");

            final Method mOfDesc = cdCls.getMethod("ofDescriptor", String.class);
            final Method mDescStr = cdCls.getMethod("descriptorString");
            final Method mOfInterface = infoCls.getMethod("ofInterface");
            final Method mOfClass = infoCls.getMethod("ofClass", cdCls);
            final Object cdObject = mOfDesc.invoke(null, "Ljava/lang/Object;");
            final Object infoObject = mOfClass.invoke(null, cdObject);
            final Object infoInterface = mOfInterface.invoke(null);

            final List<JarFile> jars = new ArrayList<JarFile>(jarPaths.size());
            for (Path p : jarPaths) {
                if (Files.isRegularFile(p)) {
                    jars.add(new JarFile(p.toFile()));
                }
            }
            final Map<String, Object> cache = new HashMap<String, Object>();
            final Object sentinelNull = new Object();

            Object jarResolver = Proxy.newProxyInstance(
                chrCls.getClassLoader(),
                new Class<?>[] { chrCls },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                        if ("getClassInfo".equals(method.getName()) && args != null && args.length == 1) {
                            String desc = (String) mDescStr.invoke(args[0]);
                            if (!desc.startsWith("L") || !desc.endsWith(";")) {
                                return null;
                            }
                            Object cached = cache.get(desc);
                            if (cached != null) {
                                return cached == sentinelNull ? null : cached;
                            }
                            String internal = desc.substring(1, desc.length() - 1);
                            String entryName = internal + ".class";
                            byte[] raw = null;
                            for (int i = 0; i < jars.size(); i++) {
                                JarFile jf = jars.get(i);
                                JarEntry je = jf.getJarEntry(entryName);
                                if (je != null) {
                                    raw = readEntry(jf, je);
                                    break;
                                }
                            }
                            if (raw == null) {
                                cache.put(desc, sentinelNull);
                                return null;
                            }
                            ClassHeader hdr = parseClassHeader(raw);
                            Object info;
                            if (hdr.isInterface) {
                                info = infoInterface;
                            } else {
                                Object supCd = hdr.superInternal == null ? cdObject
                                    : mOfDesc.invoke(null, "L" + hdr.superInternal + ";");
                                info = mOfClass.invoke(null, supCd);
                            }
                            cache.put(desc, info);
                            return info;
                        }
                        if ("orElse".equals(method.getName())) {
                            throw new UnsupportedOperationException("call orElse on defaultResolver");
                        }
                        return null;
                    }
                });

            Object fallback = Proxy.newProxyInstance(
                chrCls.getClassLoader(),
                new Class<?>[] { chrCls },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        return "getClassInfo".equals(method.getName()) ? infoObject : null;
                    }
                });

            Method mOrElse = chrCls.getMethod("orElse", chrCls);
            Object def = chrCls.getMethod("defaultResolver").invoke(null);
            Object combined = mOrElse.invoke(mOrElse.invoke(def, jarResolver), fallback);
            Object opt = chrOptCls.getMethod("of", chrCls).invoke(null, combined);
            Object optArr = Array.newInstance(optCls, 1);
            Array.set(optArr, 0, opt);
            Object cf = cfCls.getMethod("of", optArr.getClass()).invoke(null, optArr);
            Method vm = cfCls.getMethod("verify", byte[].class);
            return new Verifier24(cf, vm, jars);
        }

        @SuppressWarnings("unchecked")
        List<VerifyError> verify(byte[] bytes) throws ReflectiveOperationException {
            return (List<VerifyError>) verifyMethod.invoke(classFile, new Object[] { bytes });
        }

        @Override
        public void close() {
            for (JarFile jf : jars) {
                try {
                    jf.close();
                } catch (IOException e) {
                    System.err.println("[MinecraftAdapter21Test] close jar failed: " + e);
                }
            }
        }
    }

    private static final class ClassHeader {
        final boolean isInterface;
        final String superInternal;

        ClassHeader(boolean isInterface, String superInternal) {
            this.isInterface = isInterface;
            this.superInternal = superInternal;
        }
    }

    private static ClassHeader parseClassHeader(byte[] b) {
        int cpCount = u16(b, 8);
        String[] utf8 = new String[cpCount];
        int[] classNameIdx = new int[cpCount];
        int pos = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = b[pos++] & 0xFF;
            switch (tag) {
                case 1: {
                    int len = u16(b, pos);
                    pos += 2;
                    utf8[i] = new String(b, pos, len, StandardCharsets.UTF_8);
                    pos += len;
                    break;
                }
                case 7:
                    classNameIdx[i] = u16(b, pos);
                    pos += 2;
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    pos += 2;
                    break;
                case 15:
                    pos += 3;
                    break;
                case 3:
                case 4:
                case 9:
                case 10:
                case 11:
                case 12:
                case 17:
                case 18:
                    pos += 4;
                    break;
                case 5:
                case 6:
                    pos += 8;
                    i++;
                    break;
                default:
                    throw new IllegalArgumentException("Unknown constant pool tag: " + tag);
            }
        }
        int access = u16(b, pos);
        int superIdx = u16(b, pos + 4);
        String sup = (superIdx > 0 && superIdx < cpCount) ? utf8[classNameIdx[superIdx]] : null;
        return new ClassHeader((access & 0x0200) != 0, sup);
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    // -------------------------------------------------------------------------
    // Environment & filesystem discovery (zero hardcoded user paths)
    // -------------------------------------------------------------------------

    private static Path findPrismDir() {
        String env = System.getenv("MARROW_PRISM_DIR");
        if (env != null && !env.trim().isEmpty()) {
            Path p = Paths.get(env.trim());
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.trim().isEmpty()) {
            Path p = Paths.get(appData.trim()).resolve("PrismLauncher");
            if (Files.isDirectory(p)) {
                return p;
            }
        }
        String home = System.getenv("HOME");
        if (home == null || home.trim().isEmpty()) {
            home = System.getProperty("user.home");
        }
        if (home != null && !home.trim().isEmpty()) {
            Path h = Paths.get(home.trim());
            Path linux = h.resolve(".local").resolve("share").resolve("PrismLauncher");
            if (Files.isDirectory(linux)) {
                return linux;
            }
            Path mac = h.resolve("Library").resolve("Application Support").resolve("PrismLauncher");
            if (Files.isDirectory(mac)) {
                return mac;
            }
            Path win = h.resolve("AppData").resolve("Roaming").resolve("PrismLauncher");
            if (Files.isDirectory(win)) {
                return win;
            }
        }
        return null;
    }

    private static byte[] readEntry(JarFile jf, JarEntry je) throws IOException {
        try (InputStream in = jf.getInputStream(je)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(256, (int) Math.min(je.getSize(), 65536)));
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    // -------------------------------------------------------------------------
    // Fake 1.21.1 fixture classes (mapped solely via SymbolTable)
    // -------------------------------------------------------------------------

    private static String iname(Class<?> c) { return c.getName().replace('.', '/'); }
    private static String ldesc(Class<?> c) { return "L" + iname(c) + ";"; }

    private static byte[] buildFakeMvmap() throws IOException {
        List<MvEntry> e = new ArrayList<MvEntry>();
        e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, iname(FakeMc.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL_RENDERER, iname(FakeLr.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_GAME_RENDERER, iname(FakeGr.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_RENDER_TARGET, iname(FakeRt.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_WINDOW, iname(FakeWin.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_CAMERA, iname(FakeCam.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, iname(FakeLt.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_FOG_RENDERER, iname(FakeFog.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_CLIENT_LEVEL, iname(FakeLevel.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_LEVEL, iname(FakeLevel.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, iname(FakeLevel.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, iname(FakeSrv.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_PLAYER_LIST, iname(FakePlayerList.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_PLAYER, iname(FakePlayer.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, iname(FakeGm.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_BLOCK_POS, iname(FakePos.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_ITEM_STACK, iname(FakeStack.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, iname(FakeReg.class)));
        e.add(rawClass("net/minecraft/client/renderer/texture/TextureManager", iname(FakeTm.class)));
        e.add(rawClass("net/minecraft/client/renderer/texture/AbstractTexture", iname(FakeTex.class)));
        e.add(rawClass("net/minecraft/world/level/material/FogType", iname(FakeFogType.class)));
        e.add(rawClass("net/minecraft/world/phys/Vec3", iname(FakeVec3.class)));
        e.add(rawClass("net/minecraft/world/entity/Entity", iname(FakePlayer.class)));
        e.add(rawClass("net/minecraft/world/entity/LivingEntity", iname(FakePlayer.class)));
        e.add(rawClass("net/minecraft/world/entity/player/Player", iname(FakePlayer.class)));
        e.add(rawClass("net/minecraft/world/entity/player/Inventory", iname(FakeInv.class)));
        e.add(rawClass("net/minecraft/world/inventory/AbstractContainerMenu", iname(FakeMenu.class)));
        e.add(rawClass("net/minecraft/world/item/Item", iname(FakeItem.class)));
        e.add(rawClass("net/minecraft/world/level/ItemLike", iname(FakeItem.class)));
        e.add(rawClass("net/minecraft/world/level/block/Block", iname(FakeBlock.class)));
        e.add(rawClass("net/minecraft/world/level/block/state/BlockState", iname(FakeState.class)));
        e.add(rawClass("net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase", iname(FakeState.class)));
        e.add(rawClass("net/minecraft/world/level/block/state/StateDefinition", iname(FakeStateDef.class)));
        e.add(rawClass("net/minecraft/core/Registry", iname(FakeReg.class)));
        e.add(rawClass("net/minecraft/resources/ResourceLocation", iname(FakeRl.class)));
        e.add(rawClass("net/minecraft/resources/ResourceKey", iname(FakeRk.class)));
        e.add(rawClass("net/minecraft/util/thread/BlockableEventLoop", iname(FakeSrv.class)));

        e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "levelRenderer", "f", ldesc(FakeLr.class)));
        e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "gameRenderer", "j", ldesc(FakeGr.class)));
        e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "level", "r", ldesc(FakeLevel.class)));
        e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "player", "s", ldesc(FakePlayer.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getMainRenderTarget",
            "()Lcom/mojang/blaze3d/pipeline/RenderTarget;", "h", "()" + ldesc(FakeRt.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getWindow",
            "()Lcom/mojang/blaze3d/platform/Window;", "aM", "()" + ldesc(FakeWin.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getTextureManager",
            "()Lnet/minecraft/client/renderer/texture/TextureManager;", "aa", "()" + ldesc(FakeTm.class)));

        e.add(rawField(Mc21PatchPlan.MOJANG_RENDER_TARGET, "frameBufferId", "h", "I"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_RENDER_TARGET, "getColorTextureId", "()I", "f", "()I"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_RENDER_TARGET, "getDepthTextureId", "()I", "g", "()I"));

        e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getWindow", "()J", "j", "()J"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getWidth", "()I", "l", "()I"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getHeight", "()I", "m", "()I"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getScreenWidth", "()I", "n", "()I"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getScreenHeight", "()I", "o", "()I"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getGuiScale", "()D", "t", "()D"));

        e.add(rawMethod(Mc21PatchPlan.MOJANG_GAME_RENDERER, "getMainCamera",
            "()Lnet/minecraft/client/Camera;", "l", "()" + ldesc(FakeCam.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_GAME_RENDERER, "lightTexture",
            "()Lnet/minecraft/client/renderer/LightTexture;", "m", "()" + ldesc(FakeLt.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_GAME_RENDERER, "getDepthFar", "()F", "g", "()F"));

        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "setSectionDirty", "(III)V", "b", "(III)V"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "setSectionDirtyWithNeighbors", "(III)V", "a", "(III)V"));

        e.add(rawMethod("net/minecraft/client/renderer/texture/TextureManager", "getTexture",
            "(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/client/renderer/texture/AbstractTexture;",
            "b", "(" + ldesc(FakeRl.class) + ")" + ldesc(FakeTex.class)));
        e.add(rawMethod("net/minecraft/client/renderer/texture/AbstractTexture", "getId", "()I", "a", "()I"));
        e.add(rawField(Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, "lightTexture", "d", ldesc(FakeTex.class)));

        e.add(rawMethod(Mc21PatchPlan.MOJANG_CAMERA, "getPosition",
            "()Lnet/minecraft/world/phys/Vec3;", "b", "()" + ldesc(FakeVec3.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_CAMERA, "getXRot", "()F", "d", "()F"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_CAMERA, "getYRot", "()F", "e", "()F"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_CAMERA, "setPosition", "(DDD)V", "a", "(DDD)V"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_CAMERA, "setRotation", "(FF)V", "a", "(FF)V"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_CAMERA, "getFluidInCamera",
            "()Lnet/minecraft/world/level/material/FogType;", "k", "()" + ldesc(FakeFogType.class)));
        e.add(rawField("net/minecraft/world/phys/Vec3", "x", "c", "D"));
        e.add(rawField("net/minecraft/world/phys/Vec3", "y", "d", "D"));
        e.add(rawField("net/minecraft/world/phys/Vec3", "z", "e", "D"));

        e.add(rawField(Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogRed", "d", "F"));
        e.add(rawField(Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogGreen", "e", "F"));
        e.add(rawField(Mc21PatchPlan.MOJANG_FOG_RENDERER, "fogBlue", "f", "F"));

        e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "overworld",
            "()Lnet/minecraft/server/level/ServerLevel;", "I", "()" + ldesc(FakeLevel.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getAllLevels",
            "()Ljava/lang/Iterable;", "K", "()Ljava/lang/Iterable;"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getPlayerList",
            "()Lnet/minecraft/server/players/PlayerList;", "ah", "()" + ldesc(FakePlayerList.class)));
        e.add(rawMethod("net/minecraft/util/thread/BlockableEventLoop", "isSameThread", "()Z", "bx", "()Z"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_PLAYER_LIST, "getPlayers", "()Ljava/util/List;", "t", "()Ljava/util/List;"));

        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getDayTime", "()J", "aa", "()J"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getRainLevel", "(F)F", "d", "(F)F"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getThunderLevel", "(F)F", "b", "(F)F"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "dimension",
            "()Lnet/minecraft/resources/ResourceKey;", "af", "()" + ldesc(FakeRk.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "setBlock",
            "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z",
            "a", "(" + ldesc(FakePos.class) + ldesc(FakeState.class) + "I)Z"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "removeBlock",
            "(Lnet/minecraft/core/BlockPos;Z)Z", "a", "(" + ldesc(FakePos.class) + "Z)Z"));
        e.add(rawField(Mc21PatchPlan.MOJANG_LEVEL, "isClientSide", "B", "Z"));
        e.add(rawMethod("net/minecraft/resources/ResourceKey", "location",
            "()Lnet/minecraft/resources/ResourceLocation;", "a", "()" + ldesc(FakeRl.class)));

        e.add(rawMethod("net/minecraft/world/entity/Entity", "getId", "()I", "an", "()I"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "getUUID", "()Ljava/util/UUID;", "cz", "()Ljava/util/UUID;"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "level",
            "()Lnet/minecraft/world/level/Level;", "dO", "()" + ldesc(FakeLevel.class)));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "getX", "()D", "dt", "()D"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "getY", "()D", "dv", "()D"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "getZ", "()D", "dz", "()D"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "getYRot", "()F", "dE", "()F"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "getXRot", "()F", "dG", "()F"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "setYRot", "(F)V", "t", "(F)V"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "setXRot", "(F)V", "u", "(F)V"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "setYHeadRot", "(F)V", "o", "(F)V"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "isShiftKeyDown", "()Z", "bW", "()Z"));
        e.add(rawMethod("net/minecraft/world/entity/LivingEntity", "getHealth", "()F", "ew", "()F"));

        e.add(rawMethod("net/minecraft/world/entity/player/Player", "getInventory",
            "()Lnet/minecraft/world/entity/player/Inventory;", "fY", "()" + ldesc(FakeInv.class)));
        e.add(rawMethod("net/minecraft/world/entity/player/Player", "getGameProfile",
            "()Lcom/mojang/authlib/GameProfile;", "fX", "()" + ldesc(FakeProfile.class)));
        e.add(rawField("net/minecraft/world/entity/player/Player", "containerMenu", "cd", ldesc(FakeMenu.class)));
        e.add(rawField(Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "level", "c", ldesc(FakeLevel.class)));
        e.add(rawField(Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "player", "d", ldesc(FakePlayer.class)));

        e.add(rawField("net/minecraft/world/entity/player/Inventory", "selected", "k", "I"));
        e.add(rawMethod("net/minecraft/world/entity/player/Inventory", "getItem",
            "(I)Lnet/minecraft/world/item/ItemStack;", "a", "(I)" + ldesc(FakeStack.class)));
        e.add(rawMethod("net/minecraft/world/entity/player/Inventory", "setItem",
            "(ILnet/minecraft/world/item/ItemStack;)V", "a", "(I" + ldesc(FakeStack.class) + ")V"));
        e.add(rawMethod("net/minecraft/world/entity/player/Inventory", "getContainerSize", "()I", "b", "()I"));
        e.add(rawMethod("net/minecraft/world/inventory/AbstractContainerMenu", "getCarried",
            "()Lnet/minecraft/world/item/ItemStack;", "g", "()" + ldesc(FakeStack.class)));
        e.add(rawMethod("net/minecraft/world/inventory/AbstractContainerMenu", "setCarried",
            "(Lnet/minecraft/world/item/ItemStack;)V", "b", "(" + ldesc(FakeStack.class) + ")V"));
        e.add(rawMethod("net/minecraft/world/inventory/AbstractContainerMenu", "broadcastChanges", "()V", "d", "()V"));

        e.add(rawField(Mc21PatchPlan.MOJANG_ITEM_STACK, "EMPTY", "l", ldesc(FakeStack.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "<init>",
            "(Lnet/minecraft/world/level/ItemLike;I)V", "<init>", "(" + ldesc(FakeItem.class) + "I)V"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "isEmpty", "()Z", "e", "()Z"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "getItem",
            "()Lnet/minecraft/world/item/Item;", "g", "()" + ldesc(FakeItem.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "getCount", "()I", "H", "()I"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "getMaxStackSize", "()I", "j", "()I"));

        e.add(rawMethod(Mc21PatchPlan.MOJANG_BLOCK_POS, "<init>", "(III)V", "<init>", "(III)V"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_BLOCK_POS, "asLong", "()J", "a", "()J"));

        e.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "BLOCK", "BLOCK", ldesc(FakeReg.class)));
        e.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "ITEM", "ITEM", ldesc(FakeReg.class)));
        e.add(rawMethod("net/minecraft/core/Registry", "containsKey",
            "(Lnet/minecraft/resources/ResourceLocation;)Z", "d", "(" + ldesc(FakeRl.class) + ")Z"));
        e.add(rawMethod("net/minecraft/core/Registry", "get",
            "(Lnet/minecraft/resources/ResourceLocation;)Ljava/lang/Object;", "a", "(" + ldesc(FakeRl.class) + ")Ljava/lang/Object;"));
        e.add(rawMethod("net/minecraft/core/Registry", "getKey",
            "(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;", "b", "(Ljava/lang/Object;)" + ldesc(FakeRl.class)));
        e.add(rawMethod("net/minecraft/resources/ResourceLocation", "tryParse",
            "(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;", "c", "(Ljava/lang/String;)" + ldesc(FakeRl.class)));

        e.add(rawMethod("net/minecraft/world/level/block/Block", "defaultBlockState",
            "()Lnet/minecraft/world/level/block/state/BlockState;", "o", "()" + ldesc(FakeState.class)));
        e.add(rawMethod("net/minecraft/world/level/block/Block", "getStateDefinition",
            "()Lnet/minecraft/world/level/block/state/StateDefinition;", "l", "()" + ldesc(FakeStateDef.class)));
        e.add(rawMethod("net/minecraft/world/level/block/Block", "stateById",
            "(I)Lnet/minecraft/world/level/block/state/BlockState;", "a", "(I)" + ldesc(FakeState.class)));
        e.add(rawMethod("net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase", "getBlock",
            "()Lnet/minecraft/world/level/block/Block;", "b", "()" + ldesc(FakeBlock.class)));
        e.add(rawMethod("net/minecraft/world/level/block/state/StateDefinition", "getPossibleStates",
            "()Lcom/google/common/collect/ImmutableList;", "a", "()Ljava/util/List;"));

        return SyntheticMvmap.encode(SymbolTable.MC_1_21_1, e);
    }

    public static final class FakeMc {
        public final FakeLr f = new FakeLr();
        public final FakeGr j = new FakeGr();
        public final FakeRt rt = new FakeRt();
        public final FakeWin window = new FakeWin();
        public final FakeTm tm = new FakeTm();
        public FakeLevel r = new FakeLevel("minecraft:overworld", true);
        public FakePlayer s;
        public FakeRt h() { return rt; }
        public FakeWin aM() { return window; }
        public FakeTm aa() { return tm; }
    }

    public static final class FakeRt {
        public int h;
        public int colorTex;
        public int depthTex;
        public int f() { return colorTex; }
        public int g() { return depthTex; }
    }

    public static final class FakeWin {
        public long handle;
        public int w;
        public int h;
        public int sw;
        public int sh;
        public double scale;
        public long j() { return handle; }
        public int l() { return w; }
        public int m() { return h; }
        public int n() { return sw; }
        public int o() { return sh; }
        public double t() { return scale; }
    }

    public static final class FakeLr {
        public final List<String> dirtyCalls = new ArrayList<String>();
        public void a(int x, int y, int z) { dirtyCalls.add("N:" + x + "," + y + "," + z); }
        public void b(int x, int y, int z) { dirtyCalls.add("S:" + x + "," + y + "," + z); }
    }

    public static final class FakeGr {
        public final FakeCam cam = new FakeCam();
        public final FakeLt lt = new FakeLt();
        public float depthFar = 256.0f;
        public FakeCam l() { return cam; }
        public FakeLt m() { return lt; }
        public float g() { return depthFar; }
    }

    public static final class FakeLt {
        private FakeTex d;
    }

    public static final class FakeTm {
        public final Map<String, FakeTex> textures = new HashMap<String, FakeTex>();
        public FakeTex b(FakeRl rl) { return textures.get(rl.id); }
    }

    public static final class FakeTex {
        private final int id;
        public FakeTex(int id) { this.id = id; }
        public int a() { return id; }
    }

    public enum FakeFogType { LAVA, WATER, POWDER_SNOW, NONE }

    public static final class FakeCam {
        public FakeVec3 pos = new FakeVec3(0, 0, 0);
        public float pitch;
        public float yaw;
        public FakeFogType fog = FakeFogType.NONE;
        public double setX;
        public double setY;
        public double setZ;
        public float setYaw;
        public float setPitch;
        public FakeVec3 b() { return pos; }
        public float d() { return pitch; }
        public float e() { return yaw; }
        public FakeFogType k() { return fog; }
        protected void a(double x, double y, double z) { this.setX = x; this.setY = y; this.setZ = z; }
        protected void a(float yRot, float xRot) { this.setYaw = yRot; this.setPitch = xRot; }
    }

    public static final class FakeVec3 {
        public final double c;
        public final double d;
        public final double e;
        public FakeVec3(double x, double y, double z) { this.c = x; this.d = y; this.e = z; }
    }

    public static final class FakeFog {
        private static float d;
        private static float e;
        private static float f;
    }

    public static final class FakeMat4 {
        private final float[] m = new float[16];
        public FakeMat4() { m[0] = m[5] = m[10] = m[15] = 1.0f; }
        public static FakeMat4 identity() { return new FakeMat4(); }
        public static FakeMat4 translation(float tx, float ty, float tz) {
            FakeMat4 r = new FakeMat4();
            r.m[12] = tx; r.m[13] = ty; r.m[14] = tz;
            return r;
        }
        public float[] get(float[] dst) { System.arraycopy(m, 0, dst, 0, 16); return dst; }
        public FakeMat4 invert(FakeMat4 dst) {
            System.arraycopy(m, 0, dst.m, 0, 16);
            dst.m[12] = -m[12]; dst.m[13] = -m[13]; dst.m[14] = -m[14];
            return dst;
        }
    }

    public static final class FakeRl {
        public final String id;
        public FakeRl(String id) { this.id = id; }
        public static FakeRl c(String s) { return new FakeRl(s); }
        @Override public String toString() { return id; }
        @Override public boolean equals(Object o) { return (o instanceof FakeRl) && id.equals(((FakeRl) o).id); }
        @Override public int hashCode() { return id.hashCode(); }
    }

    public static final class FakeRk {
        public final FakeRl loc;
        public FakeRk(FakeRl loc) { this.loc = loc; }
        public FakeRl a() { return loc; }
    }

    public static final class FakeLevel {
        public boolean B;
        public boolean clientSide;
        public long dayTime;
        public float rain;
        public float thunder;
        public FakeRk dimKey;
        public final List<String> sets = new ArrayList<String>();
        public final List<String> removes = new ArrayList<String>();
        public FakeLevel(String dim, boolean clientSide) {
            this.dimKey = new FakeRk(new FakeRl(dim));
            this.B = clientSide;
            this.clientSide = clientSide;
        }
        public long aa() { return dayTime; }
        public float d(float pt) { return rain; }
        public float b(float pt) { return thunder; }
        public FakeRk af() { return dimKey; }
        public boolean a(FakePos pos, FakeState st, int flags) {
            sets.add(pos.x + "," + pos.y + "," + pos.z + ":" + st.block.id + "#" + st.meta + ":f" + flags);
            return true;
        }
        public boolean a(FakePos pos, boolean isMoving) {
            removes.add(pos.x + "," + pos.y + "," + pos.z);
            return true;
        }
    }

    public static final class FakeSrv implements Executor {
        public final FakeLevel ow;
        public final List<FakeLevel> all;
        public final FakePlayerList plist = new FakePlayerList();
        public boolean sameThread = true;
        public FakeSrv(FakeLevel ow, List<FakeLevel> all) { this.ow = ow; this.all = all; }
        public FakeLevel I() { return ow; }
        public Iterable<FakeLevel> K() { return all; }
        public FakePlayerList ah() { return plist; }
        public boolean bx() { return sameThread; }
        @Override public void execute(Runnable command) { command.run(); }
    }

    public static final class FakePlayerList {
        public final List<FakePlayer> players = new ArrayList<FakePlayer>();
        public List<FakePlayer> t() { return players; }
    }

    public static final class FakeProfile {
        private final String name;
        public FakeProfile(String name) { this.name = name; }
        public String getName() { return name; }
    }

    public static final class FakePlayer {
        public final int id;
        public final UUID uuid;
        public final FakeProfile profile;
        public final FakeLevel lvl;
        public final FakeInv inv = new FakeInv();
        public final FakeMenu cd = new FakeMenu();
        public double x;
        public double y;
        public double z;
        public float yaw;
        public float pitch;
        public float headYaw;
        public float health = 20.0f;
        public boolean sneaking;
        public FakePlayer(int id, UUID uuid, String name, FakeLevel lvl, double x, double y, double z,
                          float yaw, float pitch, int selected) {
            this.id = id; this.uuid = uuid; this.profile = new FakeProfile(name); this.lvl = lvl;
            this.x = x; this.y = y; this.z = z; this.yaw = yaw; this.pitch = pitch; this.inv.k = selected;
        }
        public int an() { return id; }
        public UUID cz() { return uuid; }
        public FakeLevel dO() { return lvl; }
        public double dt() { return x; }
        public double dv() { return y; }
        public double dz() { return z; }
        public float dE() { return yaw; }
        public float dG() { return pitch; }
        public void t(float v) { this.yaw = v; }
        public void u(float v) { this.pitch = v; }
        public void o(float v) { this.headYaw = v; }
        public boolean bW() { return sneaking; }
        public float ew() { return health; }
        public FakeInv fY() { return inv; }
        public FakeProfile fX() { return profile; }
    }

    public static final class FakeGm {
        public final FakeLevel c;
        public final FakePlayer d;
        public FakeGm(FakeLevel c, FakePlayer d) { this.c = c; this.d = d; }
    }

    public static final class FakeInv {
        public int k;
        private final FakeStack[] slots = new FakeStack[41];
        public FakeInv() { Arrays.fill(slots, FakeStack.l); }
        public FakeStack get(int i) { return slots[i]; }
        public void set(int i, FakeStack s) { slots[i] = s; }
        public FakeStack a(int i) { return slots[i]; }
        public void a(int i, FakeStack s) { slots[i] = s; }
        public int b() { return slots.length; }
    }

    public static final class FakeMenu {
        public FakeStack carried = FakeStack.l;
        public int broadcasts;
        public FakeStack g() { return carried; }
        public void b(FakeStack s) { this.carried = s; }
        public void d() { broadcasts++; }
    }

    public static final class FakeItem {
        public final String id;
        public FakeItem(String id) { this.id = id; }
    }

    public static final class FakeStack {
        public static final FakeStack l = new FakeStack(null, 0);
        public final FakeItem item;
        public int count;
        public FakeStack(FakeItem item, int count) { this.item = item; this.count = count; }
        public boolean e() { return item == null || count <= 0; }
        public FakeItem g() { return item; }
        public int H() { return count; }
        public int j() { return 64; }
    }

    public static final class FakePos {
        public final int x;
        public final int y;
        public final int z;
        public FakePos(int x, int y, int z) { this.x = x; this.y = y; this.z = z; }
        public long a() { return WorldEventGate.packBlockPos(x, y, z); }
    }

    public static final class FakeBlock {
        public static final Map<Integer, FakeState> BY_STATE_ID = new HashMap<Integer, FakeState>();
        public final String id;
        public final List<FakeState> states = new ArrayList<FakeState>();
        public final FakeStateDef def;
        public FakeBlock(String id, int numStates) {
            this.id = id;
            for (int i = 0; i < numStates; i++) {
                states.add(new FakeState(this, i));
            }
            this.def = new FakeStateDef(states);
        }
        public FakeState o() { return states.get(0); }
        public FakeStateDef l() { return def; }
        public static FakeState a(int stateId) { return BY_STATE_ID.get(Integer.valueOf(stateId)); }
    }

    public static final class FakeState {
        public final FakeBlock block;
        public final int meta;
        public FakeState(FakeBlock block, int meta) { this.block = block; this.meta = meta; }
        public FakeBlock b() { return block; }
    }

    public static final class FakeStateDef {
        public final List<FakeState> states;
        public FakeStateDef(List<FakeState> states) { this.states = states; }
        public List<FakeState> a() { return states; }
    }

    public static final class FakeReg implements Iterable<Object> {
        public static final FakeReg BLOCK = new FakeReg();
        public static final FakeReg ITEM = new FakeReg();
        private final Map<String, Object> byId = new LinkedHashMap<String, Object>();
        private final Map<Object, FakeRl> byObj = new HashMap<Object, FakeRl>();
        public void register(String id, Object obj) {
            byId.put(id, obj);
            byObj.put(obj, new FakeRl(id));
        }
        public boolean d(FakeRl rl) { return byId.containsKey(rl.id); }
        public Object a(FakeRl rl) { return byId.get(rl.id); }
        public FakeRl b(Object obj) { return byObj.get(obj); }
        @Override public Iterator<Object> iterator() { return byId.values().iterator(); }
    }

    // -------------------------------------------------------------------------
    // Mock NativeBackend & HeapRegion
    // -------------------------------------------------------------------------

    private static final class MockBackend implements NativeBackend {
        interface DispatchCallback {
            int onDispatch(OffHeapRegion frame, long hookBit);
        }

        private long nextAddr = 0x10000000L;
        private final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        final List<String> mountedClots = new CopyOnWriteArrayList<String>();
        final Map<String, String> configs = new ConcurrentHashMap<String, String>();
        final java.util.concurrent.atomic.AtomicInteger setConfigCalls = new java.util.concurrent.atomic.AtomicInteger();
        long hooksMask;
        int nextOutFlags;
        DispatchCallback onDispatch;

        @Override public String backendName() { return "mock"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }

        @Override
        public synchronized OffHeapRegion allocAligned(long bytes, long align) {
            long rem = nextAddr % align;
            if (rem != 0L) {
                nextAddr += (align - rem);
            }
            long addr = nextAddr;
            nextAddr += ((bytes + align - 1L) / align) * align;
            HeapRegion r = new HeapRegion(addr, (int) bytes);
            regions.put(Long.valueOf(addr), r);
            return r;
        }

        private synchronized HeapRegion find(long addr) { return regions.get(Long.valueOf(addr)); }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) {
            HeapRegion f = find(frameAddr);
            if (f != null) {
                f.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, hooksMask);
                return 0;
            }
            return -1;
        }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) {
            HeapRegion f = find(frameAddr);
            return (onDispatch != null && f != null) ? onDispatch.onDispatch(f, hookBit) : nextOutFlags;
        }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { mountedClots.add(clotPath); return 4096L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        volatile int failHudHiddenRemaining;
        @Override public int setConfig(long flags, String key, String val) {
            setConfigCalls.incrementAndGet();
            if ("hud.hidden".equals(key) && failHudHiddenRemaining > 0) {
                failHudHiddenRemaining--;
                return -1;
            }
            if (key != null) {
                configs.put(key, val != null ? val : "");
            }
            return 0;
        }
        volatile byte[] shaderStateResponse;
        volatile byte[] shaderPackMetaResponse;
        volatile byte[] shaderBlockEntityLutResponse;

        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                HeapRegion dst = find(outAddr);
                if (dst != null && outCap >= 8L) {
                    dst.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                }
                return 8L;
            }
            if (kind == HostAbi.QUERY_SHADER_STATE) {
                byte[] resp = shaderStateResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = find(outAddr);
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_PACK_META) {
                byte[] resp = shaderPackMetaResponse;
                if (resp == null) {
                    return 0L;
                }
                HeapRegion dst = find(outAddr);
                if (dst != null && outCap >= resp.length) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
            }
            if (kind == HostAbi.QUERY_SHADER_BLOCK_ENTITY_LUT) {
                byte[] resp = shaderBlockEntityLutResponse;
                if (resp == null) {
                    return 0L;
                }
                if (outAddr == 0L || outCap < resp.length) {
                    return resp.length;
                }
                HeapRegion dst = find(outAddr);
                if (dst != null) {
                    dst.putBytes(0L, resp, 0, resp.length);
                }
                return resp.length;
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
    }

    private static final class HeapRegion implements OffHeapRegion {
        private final long addr;
        private final byte[] bytes;
        private final ByteBuffer buf;

        HeapRegion(long addr, int size) {
            this.addr = addr;
            this.bytes = new byte[size];
            this.buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }

        @Override public long address() { return addr; }
        @Override public long byteSize() { return bytes.length; }
        @Override public synchronized byte getByte(long o) { return bytes[(int) o]; }
        @Override public synchronized short getShort(long o) { return buf.getShort((int) o); }
        @Override public synchronized int getInt(long o) { return buf.getInt((int) o); }
        @Override public synchronized long getLong(long o) { return buf.getLong((int) o); }
        @Override public synchronized float getFloat(long o) { return buf.getFloat((int) o); }
        @Override public synchronized double getDouble(long o) { return buf.getDouble((int) o); }
        @Override public synchronized void putByte(long o, byte v) { bytes[(int) o] = v; }
        @Override public synchronized void putShort(long o, short v) { buf.putShort((int) o, v); }
        @Override public synchronized void putInt(long o, int v) { buf.putInt((int) o, v); }
        @Override public synchronized void putLong(long o, long v) { buf.putLong((int) o, v); }
        @Override public synchronized void putFloat(long o, float v) { buf.putFloat((int) o, v); }
        @Override public synchronized void putDouble(long o, double v) { buf.putDouble((int) o, v); }
        @Override public synchronized void getBytes(long o, byte[] dst, int dstOff, int len) {
            System.arraycopy(bytes, (int) o, dst, dstOff, len);
        }
        @Override public synchronized void putBytes(long o, byte[] src, int srcOff, int len) {
            System.arraycopy(src, srcOff, bytes, (int) o, len);
        }
        @Override public synchronized long loadLongAcquire(long o) { return buf.getLong((int) o); }
        @Override public synchronized void storeLongRelease(long o, long v) { buf.putLong((int) o, v); }
        @Override public synchronized void fillZero(long o, long len) {
            Arrays.fill(bytes, (int) o, (int) (o + len), (byte) 0);
        }
    }

    // -------------------------------------------------------------------------
    // Assertions
    // -------------------------------------------------------------------------

    // -------------------------------------------------------------------------
    // V13: ProxyBlockFactory client render layers + VanillaJeiTransferBridge
    // -------------------------------------------------------------------------

    public static final class V13Rt21 {
        public static final V13Rt21 CUTOUT = new V13Rt21("cutout");
        public static final V13Rt21 TRANSLUCENT = new V13Rt21("translucent");
        public final String name;
        public V13Rt21(String name) { this.name = name; }
        public static V13Rt21 cutout() { return CUTOUT; }
        public static V13Rt21 translucent() { return TRANSLUCENT; }
    }
    public static final class V13Ibrt21 {
        public static final Map<W8Blk21, V13Rt21> TYPE_BY_BLOCK = new LinkedHashMap<W8Blk21, V13Rt21>();
        public static void setRenderLayer(W8Blk21 blk, V13Rt21 rt) { TYPE_BY_BLOCK.put(blk, rt); }
        static void reset() { TYPE_BY_BLOCK.clear(); }
    }
    public static final class V13Item21 {
        public final String id;
        public V13Item21(String id) { this.id = id; }
    }
    public static final class V13Stack21 {
        public static final V13Stack21 EMPTY = new V13Stack21(new V13Item21("minecraft:air"), 0);
        public final V13Item21 item;
        public int count;
        public V13Stack21(V13Item21 item, int count) { this.item = item; this.count = count; }
        public boolean isEmpty() { return count <= 0 || this == EMPTY; }
        public V13Item21 getItem() { return item; }
        public int getCount() { return count; }
        public void setCount(int c) { this.count = c; }
        public int getMaxStackSize() { return 64; }
        public V13Stack21 copy() { return new V13Stack21(item, count); }
        public static boolean isSameItemSameComponents(V13Stack21 a, V13Stack21 b) { return a.item == b.item; }
    }
    public static final class V13Slot21 {
        public V13Stack21 stack = V13Stack21.EMPTY;
        public V13Stack21 getItem() { return stack; }
        public void set(V13Stack21 s) { this.stack = s; }
        public void setChanged() {}
        public int getMaxStackSize() { return 64; }
        public boolean mayPlace(V13Stack21 s) { return true; }
        public boolean mayPickup(V13Player21 p) { return true; }
    }
    public static final class V13Menu21 {
        public final List<V13Slot21> slots = new ArrayList<V13Slot21>();
        public V13Stack21 carried = V13Stack21.EMPTY;
        public boolean valid = true;
        public int broadcasts;
        public V13Menu21(int n) {
            for (int i = 0; i < n; i++) {
                slots.add(new V13Slot21());
            }
        }
        public V13Stack21 getCarried() { return carried; }
        public void setCarried(V13Stack21 s) { this.carried = s; }
        public void broadcastChanges() { broadcasts++; }
        public boolean stillValid(V13Player21 p) { return valid; }
    }
    public static final class V13Player21 {
        public int entityId;
        public int permLevel;
        public boolean creative;
        public float health = 6.0f;
        public V13Menu21 containerMenu;
        public V13Menu21 inventoryMenu;
        public V13Player21(int entityId) { this.entityId = entityId; }
        public int getId() { return entityId; }
        public boolean hasPermissions(int lvl) { return permLevel >= lvl; }
        public boolean isCreative() { return creative; }
        public float getMaxHealth() { return 20.0f; }
        public void setHealth(float h) { this.health = h; }
    }
    public static final class V13CppType21 {
        private final W8Rl21 id;
        public V13CppType21(String s) { this.id = new W8Rl21(s); }
        public W8Rl21 id() { return id; }
    }
    public static final class V13Disc21 {
        private final V13CppType21 t;
        private final byte[] d;
        public V13Disc21(String ch, byte[] d) { this.t = new V13CppType21(ch); this.d = d; }
        public V13CppType21 type() { return t; }
        public byte[] data() { return d; }
    }
    public static final class V13SbPkt21 {
        private final V13Disc21 p;
        public V13SbPkt21(V13Disc21 p) { this.p = p; }
        public V13Disc21 payload() { return p; }
    }

    private static void testRenderLayersAndJeiTransfer() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-v13-ad21-");
        VesselSuite.getInstance().resetForTest();
        try {
            // A. Client applies ProxyBlockFactory.applyAllClientRenderLayers on registration + late applyClientRenderLayer.
            ProxyBlockFactory.resetRuntimeStateForTest();
            W8Reg21.reset();
            W8Rl21.failFlaky = false;
            V13Ibrt21.reset();
            byte[] mcnt = buildMcntV1(
                new String[] { "demo:stone", "mekanism:fluid_tank", "demo:glass", "laserio:laser_node", "enderio:conduit", "demo:cable" },
                new String[0], new int[0], new int[0], new int[0]);
            Path clot = writeClotWithMcnt(tmp.resolve("rl21.clot"), mcnt);
            byte[] baseMv = buildW8Reg21Mvmap();
            String cIbrt = iname(V13Ibrt21.class);
            String cRt = iname(V13Rt21.class);
            String cBlk = iname(W8Blk21.class);
            byte[] rlMv = overlayMissingEntries(baseMv, Arrays.asList(
                rawClass("net/minecraft/client/renderer/ItemBlockRenderTypes", cIbrt),
                rawClass("net/minecraft/client/renderer/RenderType", cRt),
                rawField("net/minecraft/client/renderer/ItemBlockRenderTypes", "TYPE_BY_BLOCK", "TYPE_BY_BLOCK", "Ljava/util/Map;"),
                rawMethod("net/minecraft/client/renderer/ItemBlockRenderTypes", "setRenderLayer",
                    "(Lnet/minecraft/world/level/block/Block;Lnet/minecraft/client/renderer/RenderType;)V",
                    "setRenderLayer", "(L" + cBlk + ";L" + cRt + ";)V"),
                rawMethod("net/minecraft/client/renderer/RenderType", "cutout",
                    "()Lnet/minecraft/client/renderer/RenderType;", "cutout", "()L" + cRt + ";"),
                rawMethod("net/minecraft/client/renderer/RenderType", "translucent",
                    "()Lnet/minecraft/client/renderer/RenderType;", "translucent", "()L" + cRt + ";")
            ));

            ClassLoader tcl = MinecraftAdapter21Test.class.getClassLoader();
            Field fPcl = HostSuite.privateField(MinecraftAdapter21.class, "proxyClassLoader");
            Field fPbc = HostSuite.privateField(MinecraftAdapter21.class, "proxyBlockClass");

            // Dedicated server MUST NOT touch ItemBlockRenderTypes.
            HostCoreRuntime rtSrv = new HostCoreRuntime(new MockBackend(), tmp.resolve("rl21-srv"), HostAbi.MC_1_21_1, true, false, true);
            rtSrv.loadMappings(rlMv);
            rtSrv.mountClots(Collections.singletonList(clot));
            MinecraftAdapter21 adSrv = new MinecraftAdapter21(rtSrv);
            adSrv.install();
            try {
                fPcl.set(adSrv, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
                fPbc.set(adSrv, W8ProxyBlk21.class);
                adSrv.onRegisterContent(0);
                checkEq(0, V13Ibrt21.TYPE_BY_BLOCK.size(), "1.21.1 dedicated server skips applyAllClientRenderLayers");
                W8ProxyBlk21 lateSrv = new W8ProxyBlk21(new W8Bp21(), 901);
                ProxyBlockFactory.registerBlockState(new ProxyBlockFactory.BlockStateSpec(
                    901, 0, 0, new ProxyBlockFactory.StatePropDef[0], "demo:late_glass", ProxyBlockFactory.RENDER_SOLID));
                check(!adSrv.applyClientRenderLayer(lateSrv, 901, tcl), "1.21.1 server skips late applyClientRenderLayer");
            } finally {
                adSrv.uninstall();
                rtSrv.shutdown();
            }

            // Client applies CUTOUT/TRANSLUCENT for all 5 transparent blocks and skips solid stone.
            ProxyBlockFactory.resetRuntimeStateForTest();
            W8Reg21.reset();
            V13Ibrt21.reset();
            HostCoreRuntime rtCli = new HostCoreRuntime(new MockBackend(), tmp.resolve("rl21-cli"), HostAbi.MC_1_21_1, true, false, false);
            rtCli.loadMappings(rlMv);
            rtCli.mountClots(Collections.singletonList(clot));
            MinecraftAdapter21 adCli = new MinecraftAdapter21(rtCli);
            adCli.install();
            try {
                fPcl.set(adCli, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
                fPbc.set(adCli, W8ProxyBlk21.class);
                adCli.onRegisterContent(0);
                checkEq(5, V13Ibrt21.TYPE_BY_BLOCK.size(), "1.21.1 client applied 5 non-solid render layers");
                check(V13Ibrt21.TYPE_BY_BLOCK.get(W8Reg21.BLOCK.byId.get("demo:stone")) == null, "solid block left unset");
                checkEq("cutout", V13Ibrt21.TYPE_BY_BLOCK.get(W8Reg21.BLOCK.byId.get("mekanism:fluid_tank")).name, "fluid_tank -> cutout");
                checkEq("translucent", V13Ibrt21.TYPE_BY_BLOCK.get(W8Reg21.BLOCK.byId.get("demo:glass")).name, "glass -> translucent");
                checkEq("cutout", V13Ibrt21.TYPE_BY_BLOCK.get(W8Reg21.BLOCK.byId.get("laserio:laser_node")).name, "laser_node -> cutout");
                checkEq("cutout", V13Ibrt21.TYPE_BY_BLOCK.get(W8Reg21.BLOCK.byId.get("enderio:conduit")).name, "conduit -> cutout");
                checkEq("cutout", V13Ibrt21.TYPE_BY_BLOCK.get(W8Reg21.BLOCK.byId.get("demo:cable")).name, "cable -> cutout");
                // Late dynamic block.
                W8ProxyBlk21 lateCli = new W8ProxyBlk21(new W8Bp21(), 902);
                ProxyBlockFactory.registerBlockState(new ProxyBlockFactory.BlockStateSpec(
                    902, 0, 0, new ProxyBlockFactory.StatePropDef[0], "demo:late_glass", ProxyBlockFactory.RENDER_SOLID));
                check(adCli.applyClientRenderLayer(lateCli, 902, tcl), "1.21.1 client applies late dynamic block render layer");
                checkEq("translucent", V13Ibrt21.TYPE_BY_BLOCK.get(lateCli).name, "late_glass -> translucent");
            } finally {
                adCli.uninstall();
                rtCli.shutdown();
            }

            // B. VanillaJeiTransferBridge routing on 1.21.1 + HOOK_WORLD_GBUFFER via onGbufferRenderType.
            String cIt = iname(V13Item21.class);
            String cStk = iname(V13Stack21.class);
            String cSl = iname(V13Slot21.class);
            String cMn = iname(V13Menu21.class);
            String cPl = iname(V13Player21.class);
            String cPkt = iname(V13SbPkt21.class);
            String cDisc = iname(V13Disc21.class);
            String cTyp = iname(V13CppType21.class);
            String cRl = iname(W8Rl21.class);
            W8Reg21.reset();
            V13Item21 iron = new V13Item21("minecraft:iron_ingot");
            W8Reg21.register(W8Reg21.ITEM, new W8Rl21("minecraft:iron_ingot"), iron);
            final long ironHash = Xxh64.hash("minecraft:iron_ingot");
            String cReg = iname(W8Reg21.class);
            byte[] jeiMv = SyntheticMvmap.encode(HostAbi.MC_1_21_1, Arrays.asList(
                rawClass(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, cReg),
                rawClass("net/minecraft/core/Registry", cReg),
                rawClass("net/minecraft/resources/ResourceLocation", cRl),
                rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "ITEM", "ITEM", "L" + cReg + ";"),
                rawMethod("net/minecraft/core/Registry", "getKey", "(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;", "getKey", "(Ljava/lang/Object;)L" + cRl + ";"),
                rawClass("net/minecraft/world/item/Item", cIt),
                rawClass("net/minecraft/world/item/ItemStack", cStk),
                rawClass("net/minecraft/world/inventory/Slot", cSl),
                rawClass("net/minecraft/world/inventory/AbstractContainerMenu", cMn),
                rawClass("net/minecraft/world/inventory/CraftingMenu", cMn),
                rawClass("net/minecraft/world/entity/Entity", cPl),
                rawClass("net/minecraft/world/entity/LivingEntity", cPl),
                rawClass("net/minecraft/world/entity/player/Player", cPl),
                rawClass("net/minecraft/server/level/ServerPlayer", cPl),
                rawClass("net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket", cPkt),
                rawClass("net/minecraft/network/protocol/common/custom/CustomPacketPayload", cDisc),
                rawClass("net/minecraft/network/protocol/common/custom/DiscardedPayload", cDisc),
                rawClass("net/minecraft/network/protocol/common/custom/CustomPacketPayload$Type", cTyp),
                rawField("net/minecraft/world/inventory/AbstractContainerMenu", "slots", "slots", "Ljava/util/List;"),
                rawField("net/minecraft/world/item/ItemStack", "EMPTY", "EMPTY", "L" + cStk + ";"),
                rawField("net/minecraft/world/entity/player/Player", "containerMenu", "containerMenu", "L" + cMn + ";"),
                rawField("net/minecraft/world/entity/player/Player", "inventoryMenu", "inventoryMenu", "L" + cMn + ";"),
                rawMethod("net/minecraft/world/inventory/AbstractContainerMenu", "broadcastChanges", "()V", "broadcastChanges", "()V"),
                rawMethod("net/minecraft/world/inventory/AbstractContainerMenu", "getCarried", "()Lnet/minecraft/world/item/ItemStack;", "getCarried", "()L" + cStk + ";"),
                rawMethod("net/minecraft/world/inventory/AbstractContainerMenu", "setCarried", "(Lnet/minecraft/world/item/ItemStack;)V", "setCarried", "(L" + cStk + ";)V"),
                rawMethod("net/minecraft/world/inventory/AbstractContainerMenu", "stillValid", "(Lnet/minecraft/world/entity/player/Player;)Z", "stillValid", "(L" + cPl + ";)Z"),
                rawMethod("net/minecraft/world/inventory/Slot", "getItem", "()Lnet/minecraft/world/item/ItemStack;", "getItem", "()L" + cStk + ";"),
                rawMethod("net/minecraft/world/inventory/Slot", "set", "(Lnet/minecraft/world/item/ItemStack;)V", "set", "(L" + cStk + ";)V"),
                rawMethod("net/minecraft/world/inventory/Slot", "setChanged", "()V", "setChanged", "()V"),
                rawMethod("net/minecraft/world/inventory/Slot", "getMaxStackSize", "()I", "getMaxStackSize", "()I"),
                rawMethod("net/minecraft/world/inventory/Slot", "mayPlace", "(Lnet/minecraft/world/item/ItemStack;)Z", "mayPlace", "(L" + cStk + ";)Z"),
                rawMethod("net/minecraft/world/inventory/Slot", "mayPickup", "(Lnet/minecraft/world/entity/player/Player;)Z", "mayPickup", "(L" + cPl + ";)Z"),
                rawMethod("net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "isEmpty", "()Z"),
                rawMethod("net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "getItem", "()L" + cIt + ";"),
                rawMethod("net/minecraft/world/item/ItemStack", "getCount", "()I", "getCount", "()I"),
                rawMethod("net/minecraft/world/item/ItemStack", "setCount", "(I)V", "setCount", "(I)V"),
                rawMethod("net/minecraft/world/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I"),
                rawMethod("net/minecraft/world/item/ItemStack", "copy", "()Lnet/minecraft/world/item/ItemStack;", "copy", "()L" + cStk + ";"),
                rawMethod("net/minecraft/world/item/ItemStack", "isSameItemSameComponents", "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Z", "isSameItemSameComponents", "(L" + cStk + ";L" + cStk + ";)Z"),
                rawMethod("net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I"),
                rawMethod("net/minecraft/world/entity/Entity", "hasPermissions", "(I)Z", "hasPermissions", "(I)Z"),
                rawMethod("net/minecraft/world/entity/player/Player", "isCreative", "()Z", "isCreative", "()Z"),
                rawMethod("net/minecraft/world/entity/LivingEntity", "getMaxHealth", "()F", "getMaxHealth", "()F"),
                rawMethod("net/minecraft/world/entity/LivingEntity", "setHealth", "(F)V", "setHealth", "(F)V"),
                rawMethod("net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket", "payload", "()Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload;", "payload", "()L" + cDisc + ";"),
                rawMethod("net/minecraft/network/protocol/common/custom/CustomPacketPayload", "type", "()Lnet/minecraft/network/protocol/common/custom/CustomPacketPayload$Type;", "type", "()L" + cTyp + ";"),
                rawMethod("net/minecraft/network/protocol/common/custom/CustomPacketPayload$Type", "id", "()Lnet/minecraft/resources/ResourceLocation;", "id", "()L" + cRl + ";"),
                rawMethod("net/minecraft/network/protocol/common/custom/DiscardedPayload", "data", "()[B", "data", "()[B")
            ));

            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_WORLD_GBUFFER | HostAbi.HOOK_NET_C2S;
            final AtomicInteger gbufDispatches = new AtomicInteger();
            b.onDispatch = new MockBackend.DispatchCallback() {
                @Override public int onDispatch(OffHeapRegion frame, long hookBit) {
                    if (hookBit == HostAbi.HOOK_WORLD_GBUFFER) {
                        gbufDispatches.incrementAndGet();
                    }
                    return 0;
                }
            };
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("jei21"), HostAbi.MC_1_21_1, true, false, false);
            rt.loadMappings(jeiMv);
            rt.setJeiRecipeResolver(new HostCoreRuntime.JeiRecipeResolver() {
                @Override
                public HostCoreRuntime.ResolvedJeiRecipe resolveRecipe(
                    int recipeId, long categoryHash, VanillaJeiTransferBridge.VanillaMenuLayout layout
                ) {
                    return recipeId == 9
                        ? new HostCoreRuntime.ResolvedJeiRecipe(
                            new VanillaJeiTransferBridge.RecipeSlot[] {
                                VanillaJeiTransferBridge.RecipeSlot.exact(0, ironHash, 3)
                            }, 1, 1)
                        : null;
                }
            });
            final AtomicReference<byte[]> lastS2c = new AtomicReference<byte[]>();
            rt.setNetS2cSender(new HostCoreRuntime.NetS2cSender() {
                @Override public boolean sendS2c(long pid, String ch, byte[] p, int o, int l) {
                    lastS2c.set(Arrays.copyOfRange(p, o, o + l));
                    return true;
                }
            });
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            ad.install();
            try {
                check(rt.init(0L), "1.21.1 jei rt init");
                V13Player21 p = new V13Player21(21);
                V13Menu21 menu = new V13Menu21(46);
                menu.slots.get(10).stack = new V13Stack21(iron, 5);
                p.containerMenu = menu;
                ad.onPlayerJoin(p);

                // Transfer via ServerboundCustomPayloadPacket onNetC2S.
                byte[] c2s = new VanillaJeiTransferBridge.JeiTransferC2sV2(
                    21L, 2, 0, 9, 0L, VanillaJeiTransferBridge.TransferMode.CRAFT_ONE, false).encode();
                ad.onNetC2S(new V13SbPkt21(new V13Disc21(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, c2s)));
                checkEq(3, menu.slots.get(1).stack.count, "1.21.1 grid slot 1 received 3 iron");
                checkEq(2, menu.slots.get(10).stack.count, "1.21.1 inv slot 10 left with 2 iron");
                check(lastS2c.get() != null && lastS2c.get().length == 48, "1.21.1 sent 48 B S2C result");
                check(VanillaJeiTransferBridge.JeiTransferResultS2c.decode(lastS2c.get()).isOk(), "1.21.1 S2C OK");

                // stillValid=false -> OUT_OF_REACH.
                menu.valid = false;
                byte[] c2s2 = new VanillaJeiTransferBridge.JeiTransferC2sV2(
                    21L, 2, 1, 9, 0L, VanillaJeiTransferBridge.TransferMode.CRAFT_ONE, false).encode();
                VanillaJeiTransferBridge.TransferResult oor = ad.handleJeiTransferPayload(p, c2s2, 0, c2s2.length);
                checkEq(VanillaJeiTransferBridge.JeiTransferStatus.OUT_OF_REACH, oor.status, "1.21.1 out of reach");

                // JUP1 utility: 403 non-OP survival, 200 Creative TRASH_CURSOR, 200 OP HEAL.
                byte[] trashJup = new byte[VanillaJeiTransferBridge.UTILITY_PKT_BYTES];
                Xxh64.putLe32(trashJup, 0, VanillaJeiTransferBridge.UTILITY_PKT_MAGIC);
                trashJup[4] = 1;
                Xxh64.putLe32(trashJup, 8, 1);
                Xxh64.putLe32(trashJup, 12, VanillaJeiTransferBridge.UTILITY_MAGIC);
                trashJup[16] = 1;
                trashJup[18] = 10; // TRASH_CURSOR
                menu.carried = new V13Stack21(iron, 1);
                rt.setJeiCheatEnabled(true);
                checkEq(403, ad.handleJeiUtilityPayload(p, trashJup, 0, trashJup.length).statusCode,
                    "1.21.1 JUP1 TRASH_CURSOR 403 for non-OP survival");
                p.creative = true;
                checkEq(200, ad.handleJeiUtilityPayload(p, trashJup, 0, trashJup.length).statusCode,
                    "1.21.1 JUP1 TRASH_CURSOR 200 for Creative");
                check(menu.carried.isEmpty(), "1.21.1 TRASH_CURSOR cleared carried stack");

                // PacketArena C2S round-trip on server tick.
                byte[] healJut = new byte[VanillaJeiTransferBridge.UTILITY_PACKET_BYTES];
                Xxh64.putLe32(healJut, 0, VanillaJeiTransferBridge.UTILITY_MAGIC);
                healJut[4] = 1;
                healJut[6] = 5; // HEAL
                p.permLevel = 2;
                check(rt.pushNetC2s(21L, VanillaJeiTransferBridge.UTILITY_CHANNEL, healJut, 0, healJut.length),
                    "1.21.1 pushNetC2s accepted");
                rt.onServerTick(null);
                check(p.health == 20.0f, "1.21.1 PacketArena C2S HEAL executed on server tick");

                // HOOK_WORLD_GBUFFER gated on shaderGbufferBridge.isEnabled().
                MarrowBridge.onGbufferRenderType("OPAQUE", true);
                checkEq(0, gbufDispatches.get(), "1.21.1 disabled shaders skip HOOK_WORLD_GBUFFER");
                int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 11;
                rt.setGbufferGlCallbacksForTest(new ShaderGbufferBridge.GlCallbacks() {
                    @Override public void bindFramebuffer(int t, int f) {}
                    @Override public void drawBuffers(int[] bufs) {}
                    @Override public void useProgram(int pr) {}
                    @Override public void viewport(int x, int y, int w, int h) {}
                    @Override public void activeTexture(int u) {}
                    @Override public void bindTexture2D(int tex) {}
                    @Override public void blitDepth(int s, int d, int sw, int sh, int dw, int dh) {}
                    @Override public int getBoundFramebuffer() { return 0; }
                    @Override public int getBoundProgram() { return 0; }
                    @Override public boolean getViewport(int[] out4) { return false; }
                });
                rt.setGbufferShaderPrograms(true, progs, 1, 0, 1024, 0, 0, 0);
                rt.onShaderFrameBegin(rt.hostFrame().address());
                MarrowBridge.onGbufferRenderType("OPAQUE", true);
                MarrowBridge.onGbufferRenderType("OPAQUE", false);
                MarrowBridge.onGbufferRenderType("TRANSLUCENT", true);
                MarrowBridge.onGbufferRenderType("TRANSLUCENT", false);
                checkEq(1, gbufDispatches.get(), "1.21.1 enabled shaders dispatch HOOK_WORLD_GBUFFER once per frame");
                rt.onShaderFrameEnd();
                rt.setGbufferShaderPrograms(false, null, 0, 0, 0, 0, 0, 0);
            } finally {
                ad.uninstall();
                rt.shutdown();
            }
        } finally {
            ProxyBlockFactory.resetRuntimeStateForTest();
            VesselSuite.getInstance().resetForTest();
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class V15Kb21 {
        public final V11Opt21 opt;
        public final List<String> events = new ArrayList<String>();
        public V15Kb21(V11Opt21 opt) { this.opt = opt; }
        public void keyPress(long win, int key, int scan, int action, int mods) {
            events.add(win + ":" + key + ":" + action);
            if (key == 290 && action == InputDpiNormalizer.KEY_ACTION_PRESS) {
                opt.hideGui = !opt.hideGui;
            }
        }
    }
    public static final class V15Item21 {
        public final String id;
        public V15Item21(String id) { this.id = id; }
    }
    public static final class V15Stack21 {
        public final V15Item21 item;
        public final int count;
        public V15Stack21(V15Item21 item, int count) { this.item = item; this.count = count; }
        public boolean isEmpty() { return item == null || count <= 0; }
        public V15Item21 getItem() { return item; }
        public int getCount() { return count; }
    }
    public static final class V15Reg21 {
        public static final V15Reg21 ITEM = new V15Reg21();
        public Object getKey(Object item) { return (item instanceof V15Item21) ? ((V15Item21) item).id : null; }
    }
    public static final class V15Player21 {
        public V15Stack21 held;
        public V15Stack21 offhand;
        public int getId() { return 42; }
        public V15Stack21 getMainHandItem() { return held; }
        public V15Stack21 getOffhandItem() { return offhand; }
    }
    public static final class V15Level21 {
        public int sunCalls;
        public long getDayTime() { return 1000L; }
        public float getSunAngle(float pt) { sunCalls++; return 0.75f; }
    }
    public static final class V15Mc21 {
        public final V11Opt21 options = new V11Opt21();
        public final V11Win21 win = new V11Win21();
        public final V15Kb21 keyboardHandler = new V15Kb21(options);
        public final V15Level21 level = new V15Level21();
        public final V15Player21 player = new V15Player21();
        public V11Win21 getWindow() { return win; }
    }

    private static void testGbufReloadF1HeldItemAndHideGuiRetry() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-ad21-v15-");
        try {
            List<MvEntry> e = new ArrayList<MvEntry>();
            e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, V15Mc21.class.getName().replace('.', '/')));
            e.add(rawClass("net/minecraft/client/Options", V11Opt21.class.getName().replace('.', '/')));
            e.add(rawClass(Mc21PatchPlan.MOJANG_WINDOW, V11Win21.class.getName().replace('.', '/')));
            e.add(rawClass("net/minecraft/client/KeyboardHandler", V15Kb21.class.getName().replace('.', '/')));
            e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, V15Level21.class.getName().replace('.', '/')));
            e.add(rawClass("net/minecraft/world/entity/Entity", V15Player21.class.getName().replace('.', '/')));
            e.add(rawClass("net/minecraft/world/entity/LivingEntity", V15Player21.class.getName().replace('.', '/')));
            e.add(rawClass("net/minecraft/world/entity/player/Player", V15Player21.class.getName().replace('.', '/')));
            e.add(rawClass("net/minecraft/world/item/Item", V15Item21.class.getName().replace('.', '/')));
            e.add(rawClass("net/minecraft/world/item/ItemStack", V15Stack21.class.getName().replace('.', '/')));
            e.add(rawClass(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, V15Reg21.class.getName().replace('.', '/')));
            e.add(rawClass("net/minecraft/core/DefaultedRegistry", V15Reg21.class.getName().replace('.', '/')));
            e.add(rawClass("net/minecraft/core/Registry", V15Reg21.class.getName().replace('.', '/')));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "options", "options", ldesc(V11Opt21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "keyboardHandler", "keyboardHandler", ldesc(V15Kb21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "level", "level", ldesc(V15Level21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "player", "player", ldesc(V15Player21.class)));
            e.add(rawField("net/minecraft/client/Options", "hideGui", "hideGui", "Z"));
            e.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "ITEM", "ITEM", ldesc(V15Reg21.class)));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getWindow", "()L" + Mc21PatchPlan.MOJANG_WINDOW + ";", "getWindow", "()" + ldesc(V11Win21.class)));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getWindow", "()J", "getWindow", "()J"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getWidth", "()I", "getWidth", "()I"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getHeight", "()I", "getHeight", "()I"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getScreenWidth", "()I", "getScreenWidth", "()I"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getScreenHeight", "()I", "getScreenHeight", "()I"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getGuiScale", "()D", "getGuiScale", "()D"));
            e.add(rawMethod("net/minecraft/client/KeyboardHandler", "keyPress", "(JIIII)V", "keyPress", "(JIIII)V"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getDayTime", "()J", "getDayTime", "()J"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getSunAngle", "(F)F", "getSunAngle", "(F)F"));
            e.add(rawMethod("net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I"));
            e.add(rawMethod("net/minecraft/world/entity/LivingEntity", "getMainHandItem", "()Lnet/minecraft/world/item/ItemStack;", "getMainHandItem", "()" + ldesc(V15Stack21.class)));
            e.add(rawMethod("net/minecraft/world/entity/LivingEntity", "getOffhandItem", "()Lnet/minecraft/world/item/ItemStack;", "getOffhandItem", "()" + ldesc(V15Stack21.class)));
            e.add(rawMethod("net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "isEmpty", "()Z"));
            e.add(rawMethod("net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;", "getItem", "()" + ldesc(V15Item21.class)));
            e.add(rawMethod("net/minecraft/world/item/ItemStack", "getCount", "()I", "getCount", "()I"));
            e.add(rawMethod("net/minecraft/core/DefaultedRegistry", "getKey", "(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;", "getKey", "(Ljava/lang/Object;)Ljava/lang/Object;"));
            e.add(rawMethod("net/minecraft/core/Registry", "getKey", "(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;", "getKey", "(Ljava/lang/Object;)Ljava/lang/Object;"));

            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_FRAME_BEGIN | HostAbi.HOOK_ITEM_ACTION;
            b.nextOutFlags = HostAbi.OUT_MOVEMENT_OVERRIDE;
            b.failHudHiddenRemaining = 1;
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("g"), HostAbi.MC_1_21_1, true, false, false);
            rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, e));
            rt.init(0L);
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            ad.install();
            try {
                // ModelManager.reload HEAD -> MarrowBridge.onModelReloadBegin() -> beginResourceReload().
                check(!rt.isVesselReloadActive(), "21 vesselReloadActive starts false");
                MarrowBridge.onModelReloadBegin();
                check(rt.isVesselReloadActive(), "21 onModelReloadBegin() opens runtime reload window");
                rt.endResourceReload();

                V15Mc21 mc = new V15Mc21();
                mc.player.held = new V15Stack21(new V15Item21("ember:blade"), 1);
                ad.setMinecraft(mc);

                // hud.hidden retries when first setConfig returns -1; syncShaderEnvironment skipped when Off.
                ad.onFrameBegin(mc);
                check(!b.configs.containsKey("hud.hidden"), "21 rejected hud.hidden does not advance lastHideGui");
                checkEq(0, mc.level.sunCalls, "21 syncShaderEnvironment skipped when Off");
                ad.onFrameBegin(mc);
                checkEq("0", b.configs.get("hud.hidden"), "21 rejected hud.hidden retried on next frame");

                // Off -> Pack between onFrameBegin and onWorldPost syncs shader env on Frame 0 (0 calls when Off).
                ad.onWorldPost(null, null, null, HostAbi.MC_1_21_1);
                checkEq(0, mc.level.sunCalls, "21 onWorldPost skips syncShaderEnvironment when Off");
                rt.hostFrame().putInt(HostAbi.HF_ACTIVE_PACK_IDX, 1000);
                ad.onWorldPost(null, null, null, HostAbi.MC_1_21_1);
                checkEq(1, mc.level.sunCalls, "21 Frame-0 Off->Pack syncs shader env in onWorldPost");
                ad.onWorldPost(null, null, null, HostAbi.MC_1_21_1);
                checkEq(1, mc.level.sunCalls, "21 onWorldPost does not re-sync shader env within same frame");
                ad.onFrameEnd(mc);

                // Composite-only active pack ungates syncShaderEnvironment on next frame.
                ad.onFrameBegin(mc);
                checkEq(2, mc.level.sunCalls, "21 syncShaderEnvironment runs when HF_ACTIVE_PACK_IDX == 1000");
                ad.onWorldPost(null, null, null, HostAbi.MC_1_21_1);
                checkEq(2, mc.level.sunCalls, "21 onWorldPost skips duplicate syncShaderEnvironment after onFrameBegin");

                // HOOK_ITEM_ACTION writes HF_HELD_ITEM_HASH only (never sticks HF_COMBAT_LOOT_HASH) and scopes offhand.
                long expectedHash = Xxh64.hash("ember:blade");
                rt.hostFrame().putLong(HostAbi.HF_HELD_ITEM_HASH, 0L);
                rt.hostFrame().putLong(HostAbi.HF_COMBAT_LOOT_HASH, 0L);
                MarrowBridge.onHook(HostAbi.HOOK_ITEM_ACTION);
                checkEq(expectedHash, rt.hostFrame().getLong(HostAbi.HF_HELD_ITEM_HASH), "21 HOOK_ITEM_ACTION sets HF_HELD_ITEM_HASH");
                checkEq(0L, rt.hostFrame().getLong(HostAbi.HF_COMBAT_LOOT_HASH), "21 HOOK_ITEM_ACTION does not write HF_COMBAT_LOOT_HASH");
                checkEq(1, rt.hostFrame().getInt(HostAbi.HF_HELD_ITEM_COUNT), "21 HOOK_ITEM_ACTION sets HF_HELD_ITEM_COUNT");

                // Switching to a second item updates HF_HELD_ITEM_HASH cleanly.
                long secondHash = Xxh64.hash("ember:staff");
                mc.player.held = new V15Stack21(new V15Item21("ember:staff"), 1);
                MarrowBridge.onHook(HostAbi.HOOK_ITEM_ACTION);
                checkEq(secondHash, rt.hostFrame().getLong(HostAbi.HF_HELD_ITEM_HASH), "21 HOOK_ITEM_ACTION updates to second item");
                checkEq(0L, rt.hostFrame().getLong(HostAbi.HF_COMBAT_LOOT_HASH), "21 HF_COMBAT_LOOT_HASH stays 0 on second item");

                // Offhand override is visible during HOOK_ITEM_ACTION dispatch and restores prior prevHeld afterward.
                long offHash = Xxh64.hash("ember:shield");
                mc.player.held = null;
                mc.player.offhand = new V15Stack21(new V15Item21("ember:shield"), 1);
                final long[] seenDuring = { -1L };
                b.onDispatch = new MockBackend.DispatchCallback() {
                    @Override public int onDispatch(OffHeapRegion frame, long hookBit) {
                        if (hookBit == HostAbi.HOOK_ITEM_ACTION) {
                            seenDuring[0] = frame.getLong(HostAbi.HF_HELD_ITEM_HASH);
                        }
                        return 0;
                    }
                };
                MarrowBridge.onHook(HostAbi.HOOK_ITEM_ACTION);
                checkEq(offHash, seenDuring[0], "21 offhand hash visible during HOOK_ITEM_ACTION dispatch");
                checkEq(secondHash, rt.hostFrame().getLong(HostAbi.HF_HELD_ITEM_HASH),
                    "21 offhand override restores prior prevHeld in finally");
                rt.hostFrame().putLong(HostAbi.HF_HELD_ITEM_HASH, 0L);
                seenDuring[0] = -1L;
                MarrowBridge.onHook(HostAbi.HOOK_ITEM_ACTION);
                b.onDispatch = null;
                checkEq(offHash, seenDuring[0], "21 offhand hash visible when prevHeld was 0L");
                checkEq(0L, rt.hostFrame().getLong(HostAbi.HF_HELD_ITEM_HASH),
                    "21 offhand override restores 0L when prevHeld was 0L");
                checkEq(0L, rt.hostFrame().getLong(HostAbi.HF_COMBAT_LOOT_HASH), "21 offhand does not write HF_COMBAT_LOOT_HASH");

                // F1 (GLFW 290) synthetic key tap forwards to KeyboardHandler.keyPress edge-triggered.
                int word = 290 >>> 6;
                long bit = 1L << (290 & 63);
                rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) word * 8L, bit);
                ad.onFrameBegin(mc);
                checkEq(2, mc.keyboardHandler.events.size(), "21 F1 tap emits PRESS + RELEASE");
                check(mc.options.hideGui, "21 F1 tap toggles options.hideGui=true");
                ad.onFrameBegin(mc);
                checkEq(2, mc.keyboardHandler.events.size(), "21 holding F1 does not re-fire");
                checkEq("1", b.configs.get("hud.hidden"), "21 F1 tap emits hud.hidden=1 on next frame");
                rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) word * 8L, 0L);
                ad.onFrameBegin(mc);
                rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) word * 8L, bit);
                ad.onFrameBegin(mc);
                checkEq(4, mc.keyboardHandler.events.size(), "21 second F1 tap emits PRESS + RELEASE");
                check(!mc.options.hideGui, "21 second F1 tap toggles options.hideGui=false");
            } finally {
                ad.uninstall();
                rt.shutdown();
            }
        } finally {
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class V20Rl21 {
        public final String s;
        public V20Rl21(String s) { this.s = s; }
        public static V20Rl21 tryParse(String s) { return new V20Rl21(s); }
        @Override public String toString() { return s; }
    }
    public static final class V20Disc21 {
        public final V20Rl21 id;
        public final byte[] data;
        public V20Disc21(V20Rl21 id, byte[] data) { this.id = id; this.data = data; }
    }
    public static final class V20CbPkt21 {
        public final V20Disc21 payload;
        public V20CbPkt21(Object payload) { this.payload = (V20Disc21) payload; }
    }
    public static final class V20Conn21 {
        public final List<V20CbPkt21> sent = new ArrayList<V20CbPkt21>();
        public void send(Object pkt) { sent.add((V20CbPkt21) pkt); }
    }
    public static final class V20Player21 {
        public int id;
        public V20Conn21 connection = new V20Conn21();
        public V20Player21(int id) { this.id = id; }
        public int getId() { return id; }
    }
    public static final class V20Ing21 {
        private final V15Stack21[] items;
        public V20Ing21(V15Stack21... items) { this.items = items; }
        public V15Stack21[] getItems() { return items; }
    }
    public static final class V20Shaped21 {
        private final List<V20Ing21> ings;
        public V20Shaped21(List<V20Ing21> ings) { this.ings = ings; }
        public int getWidth() { return 1; }
        public int getHeight() { return 2; }
        public List<V20Ing21> getIngredients() { return ings; }
    }
    public static final class V20Holder21 {
        private final V20Rl21 id;
        private final V20Shaped21 val;
        public V20Holder21(String id, V20Shaped21 val) { this.id = new V20Rl21(id); this.val = val; }
        public V20Rl21 id() { return id; }
        public V20Shaped21 value() { return val; }
    }
    public static final class V20Rm21 {
        public final List<V20Holder21> list = new ArrayList<V20Holder21>();
        public java.util.Collection<V20Holder21> getRecipes() { return list; }
    }
    public static final class V20Srv21 {
        public final V20Rm21 rm = new V20Rm21();
        public V20Rm21 getRecipeManager() { return rm; }
    }

    private static void testJeiDefaultsOffhandScopeAndSenderDeferral() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-ad21-v20-");
        try {
            List<MvEntry> e = new ArrayList<MvEntry>();
            e.add(rawClass("net/minecraft/resources/ResourceLocation", iname(V20Rl21.class)));
            e.add(rawClass("net/minecraft/network/protocol/Packet", "java/lang/Object"));
            e.add(rawClass("net/minecraft/network/protocol/common/custom/CustomPacketPayload", "java/lang/Object"));
            e.add(rawClass("net/minecraft/network/protocol/common/custom/DiscardedPayload", iname(V20Disc21.class)));
            e.add(rawClass("net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket", iname(V20CbPkt21.class)));
            e.add(rawClass("net/minecraft/server/network/ServerCommonPacketListenerImpl", iname(V20Conn21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_PLAYER, iname(V20Player21.class)));
            e.add(rawClass("net/minecraft/world/entity/Entity", iname(V20Player21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, iname(V20Srv21.class)));
            e.add(rawClass("net/minecraft/world/item/crafting/RecipeManager", iname(V20Rm21.class)));
            e.add(rawClass("net/minecraft/world/item/crafting/RecipeHolder", iname(V20Holder21.class)));
            e.add(rawClass("net/minecraft/world/item/crafting/Recipe", iname(V20Shaped21.class)));
            e.add(rawClass("net/minecraft/world/item/crafting/ShapedRecipe", iname(V20Shaped21.class)));
            e.add(rawClass("net/minecraft/world/item/crafting/Ingredient", iname(V20Ing21.class)));
            e.add(rawClass("net/minecraft/world/item/Item", iname(V15Item21.class)));
            e.add(rawClass("net/minecraft/world/item/ItemStack", iname(V15Stack21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, iname(V15Reg21.class)));
            e.add(rawClass("net/minecraft/core/DefaultedRegistry", iname(V15Reg21.class)));
            e.add(rawClass("net/minecraft/core/Registry", iname(V15Reg21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_SERVER_PLAYER, "connection", "connection", ldesc(V20Conn21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "ITEM", "ITEM", ldesc(V15Reg21.class)));
            e.add(rawMethod("net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I"));
            e.add(rawMethod("net/minecraft/server/network/ServerCommonPacketListenerImpl", "send",
                "(Lnet/minecraft/network/protocol/Packet;)V", "send", "(Ljava/lang/Object;)V"));
            e.add(rawMethod("net/minecraft/resources/ResourceLocation", "tryParse",
                "(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;", "tryParse", "(Ljava/lang/String;)" + ldesc(V20Rl21.class)));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getRecipeManager",
                "()Lnet/minecraft/world/item/crafting/RecipeManager;", "getRecipeManager", "()" + ldesc(V20Rm21.class)));
            e.add(rawMethod("net/minecraft/world/item/crafting/RecipeManager", "getRecipes",
                "()Ljava/util/Collection;", "getRecipes", "()Ljava/util/Collection;"));
            e.add(rawMethod("net/minecraft/world/item/crafting/RecipeHolder", "id",
                "()Lnet/minecraft/resources/ResourceLocation;", "id", "()" + ldesc(V20Rl21.class)));
            e.add(rawMethod("net/minecraft/world/item/crafting/RecipeHolder", "value",
                "()Lnet/minecraft/world/item/crafting/Recipe;", "value", "()" + ldesc(V20Shaped21.class)));
            e.add(rawMethod("net/minecraft/world/item/crafting/ShapedRecipe", "getWidth", "()I", "getWidth", "()I"));
            e.add(rawMethod("net/minecraft/world/item/crafting/ShapedRecipe", "getHeight", "()I", "getHeight", "()I"));
            e.add(rawMethod("net/minecraft/world/item/crafting/Recipe", "getIngredients",
                "()Ljava/util/List;", "getIngredients", "()Ljava/util/List;"));
            e.add(rawMethod("net/minecraft/world/item/crafting/Ingredient", "getItems",
                "()[Lnet/minecraft/world/item/ItemStack;", "getItems", "()[" + ldesc(V15Stack21.class)));
            e.add(rawMethod("net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "isEmpty", "()Z"));
            e.add(rawMethod("net/minecraft/world/item/ItemStack", "getItem",
                "()Lnet/minecraft/world/item/Item;", "getItem", "()" + ldesc(V15Item21.class)));
            e.add(rawMethod("net/minecraft/core/DefaultedRegistry", "getKey",
                "(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;", "getKey", "(Ljava/lang/Object;)Ljava/lang/Object;"));
            e.add(rawMethod("net/minecraft/core/Registry", "getKey",
                "(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;", "getKey", "(Ljava/lang/Object;)Ljava/lang/Object;"));

            byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_21_1, e);
            HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmp.resolve("ded"), HostAbi.MC_1_21_1, true, false, true);
            rt.loadMappings(mv);
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            try {
                ad.install();
                check(rt.jeiRecipeResolver() != null, "21 stock install registers default JEI resolver");
                check(rt.netS2cSender() != null, "21 stock install registers default NetS2cSender");
                check(rt.init(0L), "21 ded init");
                V20Srv21 srv = new V20Srv21();
                V15Stack21 plank = new V15Stack21(new V15Item21("minecraft:oak_planks"), 1);
                srv.rm.list.add(new V20Holder21("minecraft:stick",
                    new V20Shaped21(Arrays.asList(new V20Ing21(plank), new V20Ing21(plank)))));
                ad.onServerTick(srv);
                HostCoreRuntime.ResolvedJeiRecipe rec = rt.jeiRecipeResolver().resolveRecipe(
                    (int) Xxh64.hash("minecraft:stick"), 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING);
                check(rec != null && rec.width == 1 && rec.height == 2, "21 default resolver reads RecipeManager");
                check(rt.jeiRecipeResolver().resolveRecipe(999, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING) == null,
                    "21 default resolver returns null for absent recipe");

                V20Player21 p = new V20Player21(51);
                ad.onPlayerJoin(p);
                check(rt.sendNetS2c(51L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, new byte[] { 9, 8 }),
                    "21 dedicated sendNetS2c delivers ClientboundCustomPayloadPacket");
                checkEq(1, p.connection.sent.size(), "21 connection received 1 packet");
                check(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL.equals(p.connection.sent.get(0).payload.id.s),
                    "21 DiscardedPayload channel matches");

                byte[] spoof = new VanillaJeiTransferBridge.JeiTransferC2sV2(
                    51L, 1, 0, (int) Xxh64.hash("minecraft:stick"), 0L,
                    VanillaJeiTransferBridge.TransferMode.CRAFT_ONE, false).encode();
                VanillaJeiTransferBridge.TransferResult res = ad.handleJeiTransferPayload(null, spoof, 0, spoof.length);
                check(res != null && res.status == VanillaJeiTransferBridge.JeiTransferStatus.INVALID_REQUEST,
                    "21 dedicated server rejects null-sender transfer without resolving from payload");

                // Uninstall clears defaults and ProxyBlockFactory.posResolver / stackCodec.
                ad.uninstall();
                check(rt.jeiRecipeResolver() == null, "21 uninstall clears default JEI resolver");
                check(rt.netS2cSender() == null, "21 uninstall clears default NetS2cSender");
                Field fPr = HostSuite.privateField(ProxyBlockFactory.class, "posResolver");
                Field fSc = HostSuite.privateField(ProxyBlockFactory.class, "stackCodec");
                check(fPr.get(null) == null && fSc.get(null) == null,
                    "21 uninstall clears ProxyBlockFactory.posResolver and stackCodec");
            } finally {
                ad.uninstall();
                rt.shutdown();
            }
        } finally {
            ProxyBlockFactory.resetRuntimeStateForTest();
            VesselSuite.getInstance().resetForTest();
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class V29Aabb21 {
        public double a, b, c, d, e, f;
        public V29Aabb21(double a, double b, double c, double d, double e, double f) {
            this.a = a; this.b = b; this.c = c; this.d = d; this.e = e; this.f = f;
        }
    }
    public static final class V29Pos21 {
        public final long packed;
        public V29Pos21(int x, int y, int z) {
            this.packed = (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
        }
        public long a() { return packed; }
    }
    public static final class V29Be21 {
        public final V29Pos21 pos;
        public V29Be21(int x, int y, int z) { this.pos = new V29Pos21(x, y, z); }
        public V29Pos21 aD_() { return pos; }
    }
    public static final class V29MobEffects21 {
        public static final Object p = new Object();
        public static final Object G = new Object();
    }
    public static final class V29Entity21 {
        public boolean au;
        public V29Aabb21 bb;
        public V29Aabb21 cullBb;
        public double x, y, z;
        public boolean nv;
        public boolean dark;
        public V29Aabb21 cK() { return bb; }
        public V29Aabb21 h_() { return cullBb; }
        public double dt() { return x; }
        public double dv() { return y; }
        public double dz() { return z; }
        public boolean b(Object h) { return (h == V29MobEffects21.p && nv) || (h == V29MobEffects21.G && dark); }
    }
    public static final class V29OptInst21 {
        public Double val = Double.valueOf(0.5d);
        public Object c() { return val; }
    }
    public static final class V29Opts21 {
        public V29OptInst21 g = new V29OptInst21();
        public int rd = 10;
        public V29OptInst21 ag() { return g; }
        public int getEffectiveRenderDistance() { return rd; }
    }
    public static final class V29Rk21 {
        public String id = "minecraft:overworld";
        public int locCalls;
        public String a() { locCalls++; return id; }
    }
    public static final class V29Level21 {
        public V29Rk21 rk = new V29Rk21();
        public long dayTime = 1000L;
        public float rain;
        public float thunder;
        public int skyFlash;
        public V29Rk21 af() { return rk; }
        public long aa() { return dayTime; }
        public float d(float pt) { return rain; }
        public float b(float pt) { return thunder; }
        public int getSkyFlashTime() { return skyFlash; }
    }
    public static final class V29Lt21 {
        private boolean g = true;
        public float h;
    }
    public static final class V29LtAmbig21 {
        private boolean g = true;
        private boolean extra;
    }
    public static final class V29Gr21 {
        public final V29Lt21 lt = new V29Lt21();
        public V29Lt21 m() { return lt; }
    }
    public static final class V29RecvScreen21 {}
    public static final class V29Mc21 {
        public V29Level21 r = new V29Level21();
        public V29Entity21 s = new V29Entity21();
        public V29Opts21 m = new V29Opts21();
        public V29Gr21 j = new V29Gr21();
        public Object screen;
        public void setScreen(Object next) { this.screen = next; }
    }

    private static void testVesselReadersRenderDistAndLocalS2c() throws Exception {
        VesselSuite suite = VesselSuite.getInstance();
        suite.resetForTest();
        Path tmp = Files.createTempDirectory("marrow-ad21-v29-");
        try {
            List<MvEntry> e = new ArrayList<MvEntry>();
            e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, iname(V29Mc21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_GAME_RENDERER, iname(V29Gr21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, iname(V29Lt21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, iname(V29Level21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_CLIENT_LEVEL, iname(V29Level21.class)));
            e.add(rawClass("net/minecraft/resources/ResourceKey", iname(V29Rk21.class)));
            e.add(rawClass("net/minecraft/resources/ResourceLocation", "java/lang/String"));
            e.add(rawClass("net/minecraft/client/Options", iname(V29Opts21.class)));
            e.add(rawClass("net/minecraft/client/OptionInstance", iname(V29OptInst21.class)));
            e.add(rawClass("net/minecraft/world/entity/Entity", iname(V29Entity21.class)));
            e.add(rawClass("net/minecraft/world/entity/LivingEntity", iname(V29Entity21.class)));
            e.add(rawClass("net/minecraft/world/entity/player/Player", iname(V29Entity21.class)));
            e.add(rawClass("net/minecraft/world/phys/AABB", iname(V29Aabb21.class)));
            e.add(rawClass("net/minecraft/world/level/block/entity/BlockEntity", iname(V29Be21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_BLOCK_POS, iname(V29Pos21.class)));
            e.add(rawClass("net/minecraft/world/effect/MobEffects", iname(V29MobEffects21.class)));
            e.add(rawClass("net/minecraft/core/Holder", "java/lang/Object"));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "level", "r", ldesc(V29Level21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "player", "s", ldesc(V29Entity21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "options", "m", ldesc(V29Opts21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "gameRenderer", "j", ldesc(V29Gr21.class)));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_GAME_RENDERER, "lightTexture",
                "()L" + Mc21PatchPlan.MOJANG_LIGHT_TEXTURE + ";", "m", "()" + ldesc(V29Lt21.class)));
            e.add(rawField("net/minecraft/world/entity/Entity", "noCulling", "au", "Z"));
            e.add(rawField("net/minecraft/world/phys/AABB", "minX", "a", "D"));
            e.add(rawField("net/minecraft/world/phys/AABB", "minY", "b", "D"));
            e.add(rawField("net/minecraft/world/phys/AABB", "minZ", "c", "D"));
            e.add(rawField("net/minecraft/world/phys/AABB", "maxX", "d", "D"));
            e.add(rawField("net/minecraft/world/phys/AABB", "maxY", "e", "D"));
            e.add(rawField("net/minecraft/world/phys/AABB", "maxZ", "f", "D"));
            e.add(rawField("net/minecraft/world/effect/MobEffects", "NIGHT_VISION", "p", "Ljava/lang/Object;"));
            e.add(rawField("net/minecraft/world/effect/MobEffects", "DARKNESS", "G", "Ljava/lang/Object;"));
            e.add(rawMethod("net/minecraft/world/entity/Entity", "getBoundingBox", "()Lnet/minecraft/world/phys/AABB;", "cK", "()" + ldesc(V29Aabb21.class)));
            e.add(rawMethod("net/minecraft/world/entity/Entity", "getBoundingBoxForCulling", "()Lnet/minecraft/world/phys/AABB;", "h_", "()" + ldesc(V29Aabb21.class)));
            e.add(rawMethod("net/minecraft/world/entity/Entity", "getX", "()D", "dt", "()D"));
            e.add(rawMethod("net/minecraft/world/entity/Entity", "getY", "()D", "dv", "()D"));
            e.add(rawMethod("net/minecraft/world/entity/Entity", "getZ", "()D", "dz", "()D"));
            e.add(rawMethod("net/minecraft/world/entity/LivingEntity", "hasEffect", "(Lnet/minecraft/core/Holder;)Z", "b", "(Ljava/lang/Object;)Z"));
            e.add(rawMethod("net/minecraft/world/level/block/entity/BlockEntity", "getBlockPos", "()Lnet/minecraft/core/BlockPos;", "aD_", "()" + ldesc(V29Pos21.class)));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_BLOCK_POS, "asLong", "()J", "a", "()J"));
            e.add(rawMethod("net/minecraft/client/Options", "gamma", "()Lnet/minecraft/client/OptionInstance;", "ag", "()" + ldesc(V29OptInst21.class)));
            e.add(rawMethod("net/minecraft/client/Options", "getEffectiveRenderDistance", "()I", "getEffectiveRenderDistance", "()I"));
            e.add(rawMethod("net/minecraft/client/OptionInstance", "get", "()Ljava/lang/Object;", "c", "()Ljava/lang/Object;"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "dimension", "()Lnet/minecraft/resources/ResourceKey;", "af", "()" + ldesc(V29Rk21.class)));
            e.add(rawMethod("net/minecraft/resources/ResourceKey", "location", "()Lnet/minecraft/resources/ResourceLocation;", "a", "()Ljava/lang/String;"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getDayTime", "()J", "aa", "()J"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getRainLevel", "(F)F", "d", "(F)F"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getThunderLevel", "(F)F", "b", "(F)F"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_CLIENT_LEVEL, "getSkyFlashTime", "()I", "getSkyFlashTime", "()I"));

            HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmp.resolve("c"), HostAbi.MC_1_21_1, true, false, false);
            rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, e));
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            try {
                ad.install();
                V29Mc21 mc = new V29Mc21();
                ad.onInit(mc, HostAbi.MC_1_21_1);

                VesselSuite.EntityAabbReader er = suite.entityAabbReader();
                VesselSuite.BlockEntityPosReader ber = suite.blockEntityPosReader();
                VesselSuite.LightmapKeyProvider lmp = suite.lightmapKeyProvider();
                check(er != null && ber != null && lmp != null, "21 onInit binds all 3 VesselSuite readers");

                V29Entity21 ent = new V29Entity21();
                ent.bb = new V29Aabb21(0, 0, 0, 1, 2, 1);
                ent.cullBb = new V29Aabb21(2, 3, 4, 5, 6, 7);
                ent.x = 10; ent.y = 64; ent.z = -5;
                double[] out = new double[6];
                check(er.readEntityAabb(ent, out), "21 reads culling AABB");
                check(out[0] == 1.5d && out[3] == 5.5d, "21 prefers getBoundingBoxForCulling with +0.5d inflation");
                ent.cullBb = null;
                check(er.readEntityAabb(ent, out) && out[0] == -0.5d && out[4] == 2.5d, "21 falls back to getBoundingBox");
                ent.au = true;
                check(!er.readEntityAabb(ent, out), "21 noCulling fails open");
                checkEq(VesselPatchHooks.CULL_FLAG_ALWAYS_VISIBLE, er.readCullFlags(ent), "21 noCulling cull flag");
                ent.au = false;
                ent.bb = null;
                check(er.readEntityAabb(ent, out) && out[0] == 8.0d && out[3] == 12.0d, "21 null AABB fallback [x-2..x+2]");
                ent.bb = new V29Aabb21(Double.NaN, 0, 0, 1, 1, 1);
                check(er.readEntityAabb(ent, out) && out[2] == -7.0d && out[5] == -3.0d, "21 NaN AABB fallback [x-2..x+2]");

                int[] pos = new int[3];
                check(ber.readBlockEntityPos(new V29Be21(-12, -32, 48), pos), "21 reads BlockEntity pos");
                check(pos[0] == -12 && pos[1] == -32 && pos[2] == 48, "21 BlockEntity pos unpacked");

                long[] k0 = new long[1];
                long[] k1 = new long[1];
                check(lmp.readLightmapEnvKey(0.5f, k0), "21 lightmap key valid");
                mc.s.dark = true;
                check(lmp.readLightmapEnvKey(0.5f, k1) && k0[0] != k1[0], "21 darkness alters lightmap key");
                mc.r.skyFlash = 1;
                check(!lmp.readLightmapEnvKey(0.5f, k1), "21 skyFlash > 0 fails open");
                mc.r.skyFlash = 0;
                V29Rk21 customDimA = new V29Rk21();
                customDimA.id = "marrow:custom_dim_a";
                mc.r.rk = customDimA;
                long[] kd0 = new long[1];
                long[] kd1 = new long[1];
                check(lmp.readLightmapEnvKey(0.5f, kd0), "21 lightmap key valid for custom dim A");
                checkEq(1, customDimA.locCalls, "21 custom dim A location resolved once on first read");
                check(lmp.readLightmapEnvKey(0.5f, kd1) && kd0[0] == kd1[0],
                    "21 repeated custom dim A read reuses cached dim ID");
                checkEq(1, customDimA.locCalls, "21 repeated custom dim A read skips location lookup");
                V29Rk21 customDimB = new V29Rk21();
                customDimB.id = "marrow:custom_dim_b";
                mc.r.rk = customDimB;
                check(lmp.readLightmapEnvKey(0.5f, kd1) && kd0[0] != kd1[0],
                    "21 switching ResourceKey identity recomputes dim ID");
                checkEq(1, customDimB.locCalls, "21 custom dim B location resolved once");

                // normalizeStateBits preserves all 9 builtin state bits, clears STATE_FACING under STATE_FACING_6, and strips unknown bits.
                Method normSb = MinecraftAdapter21.class.getDeclaredMethod("normalizeStateBits", int.class);
                normSb.setAccessible(true);
                int allNoFacing4 = ProxyBlockFactory.STATE_LIT
                    | ProxyBlockFactory.STATE_TIER
                    | ProxyBlockFactory.STATE_AXIS
                    | ProxyBlockFactory.STATE_OPEN
                    | ProxyBlockFactory.STATE_POWERED
                    | ProxyBlockFactory.STATE_WATERLOGGED
                    | ProxyBlockFactory.STATE_ACTIVE
                    | ProxyBlockFactory.STATE_FACING_6;
                checkEq(allNoFacing4,
                    ((Integer) normSb.invoke(null, Integer.valueOf(allNoFacing4 | ProxyBlockFactory.STATE_FACING | 0xFFFFFE00))).intValue(),
                    "21 normalizeStateBits preserves STATE_TIER/AXIS/OPEN/ACTIVE, drops STATE_FACING with STATE_FACING_6, strips high bits");
                int extraOnly = ProxyBlockFactory.STATE_AXIS | ProxyBlockFactory.STATE_OPEN
                    | ProxyBlockFactory.STATE_ACTIVE | ProxyBlockFactory.STATE_TIER | ProxyBlockFactory.STATE_FACING;
                checkEq(extraOnly,
                    ((Integer) normSb.invoke(null, Integer.valueOf(extraOnly))).intValue(),
                    "21 normalizeStateBits retains STATE_FACING when STATE_FACING_6 is clear");

                final int[] fb = { 0 };
                suite.registerSubsystem("v29-21-l", new VesselSuite.LifecycleListener() {
                    @Override public void onFrameBegin(int d, double x, double y, double z, float yaw, float p, float f, float a, float n, float far, long idx) { fb[0]++; }
                });
                ad.onFrameBegin(mc);
                checkEq(1, fb[0], "21 onFrameBegin forwards to VesselSuite");
                check(Math.abs(rt.renderFrameSync().getRenderDistanceBlocks() - 160.0f) < 1.0e-5f,
                    "21 RenderFrameSync renderDistanceBlocks == 160");

                // Integrated S2C local routing guard when localPid == 0 vs published.
                byte[] pkt = new byte[] { 7, 8 };
                rt.hostFrame().putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, 0L);
                check(!rt.sendNetS2c(55L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, pkt),
                    "21 integrated rejects non-zero recipient before localPid is published");
                check(rt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL) == null,
                    "21 integrated does not enqueue remote recipient locally");
                check(rt.sendNetS2c(0L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, pkt),
                    "21 integrated allows explicit recipient 0 locally");
                check(rt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL) != null,
                    "21 integrated recipient 0 popped once");
                rt.hostFrame().putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, 55L);
                check(rt.sendNetS2c(55L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, pkt),
                    "21 integrated allows matching localPid locally");
                check(rt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL) != null,
                    "21 integrated localPid popped once");
                check(!rt.sendNetS2c(56L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, pkt),
                    "21 integrated rejects non-matching recipient 56 locally");

                ad.uninstall();
                check(suite.entityAabbReader() == null && suite.blockEntityPosReader() == null
                    && suite.lightmapKeyProvider() == null, "21 uninstall clears all VesselSuite readers");
            } finally {
                ad.uninstall();
                rt.shutdown();
            }
        } finally {
            suite.resetForTest();
            HostSuite.tryDeleteTree(tmp);
        }
    }

    private static void check(boolean cond, String msg) {
        if (cond) {
            passed++;
        } else {
            failed++;
            System.err.println("  FAIL: " + msg);
        }
    }

    private static void checkEq(int expected, int actual, String msg) {
        check(expected == actual, msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    public static final class V46KnownPack21 {
        public final String ns, id, ver;
        public V46KnownPack21(String ns, String id, String ver) { this.ns = ns; this.id = id; this.ver = ver; }
    }
    public static final class V46Comp21 {
        public final String text;
        public V46Comp21(String text) { this.text = text; }
        public static V46Comp21 literal(String s) { return new V46Comp21(s); }
    }
    public static final class V46PackSrc21 { public static final V46PackSrc21 BUILT_IN = new V46PackSrc21(); }
    public static final class V46PackLoc21 {
        public static volatile java.util.Optional<?> lastKnown;
        public V46PackLoc21(String id, V46Comp21 title, V46PackSrc21 src, java.util.Optional<?> known) {
            lastKnown = known;
        }
    }
    public interface V46PackSup21 { Object openPrimary(V46PackLoc21 loc); }
    public static final class V46PackPos21 { public static final V46PackPos21 TOP = new V46PackPos21(); }
    public static final class V46PackSel21 {
        public V46PackSel21(boolean req, V46PackPos21 pos, boolean fixed) {}
    }
    public static final class V46PackType21 { public static final V46PackType21 SERVER_DATA = new V46PackType21(); }
    public static final class V46Pack21 {
        public static V46Pack21 readMetaAndCreate(V46PackLoc21 loc, V46PackSup21 sup, V46PackType21 pt, V46PackSel21 sel) {
            return new V46Pack21();
        }
    }
    public static final class V46Prop21 { public final String name; public V46Prop21(String n) { this.name = n; } }
    public static final class V46Bsp21 { public static final V46Prop21 LIT = new V46Prop21("lit"); }
    public static final class V46State21 {
        public final boolean lit;
        public V46State21(boolean lit) { this.lit = lit; }
        public boolean hasProperty(V46Prop21 p) { return p == V46Bsp21.LIT; }
        public Comparable<?> getValue(V46Prop21 p) { return Boolean.valueOf(lit); }
        public Object setValue(V46Prop21 p, Comparable<?> v) { return new V46State21(Boolean.TRUE.equals(v)); }
    }
    public static class V46Blk21 {
        public V46State21 defState = new V46State21(false);
        public int regCalls;
        public V46Blk21(W8Bp21 p) {}
        public V46State21 defaultBlockState() { return defState; }
        public void registerDefaultState(V46State21 s) { this.defState = s; this.regCalls++; }
    }
    public static final class V46ProxyBlk21 extends V46Blk21 {
        public V46ProxyBlk21(W8Bp21 p, int defId) {
            super(p);
            // Simulate ProxyBlockFactory constructor applying explicit MBSP lit default=1 (true).
            this.defState = new V46State21(true);
        }
    }
    public static final class V46Holder21 {
        public final Object val;
        public V46Holder21(Object v) { this.val = v; }
        public static V46Holder21 direct(Object v) { return new V46Holder21(v); }
    }
    public static final class V46Mei21 {
        public final V46Holder21 holder;
        public final int duration, amp;
        public final boolean ambient, visible;
        public V46Mei21(V46Holder21 h, int d, int a, boolean amb, boolean vis) {
            this.holder = h; this.duration = d; this.amp = a; this.ambient = amb; this.visible = vis;
        }
    }
    public static class V46Ent21 {
        public final int id;
        public V46Ent21(int id) { this.id = id; }
        public int getId() { return id; }
    }
    public static final class V46Liv21 extends V46Ent21 {
        public final List<V46Mei21> added = new ArrayList<V46Mei21>();
        public final List<V46Holder21> removed = new ArrayList<V46Holder21>();
        public V46Liv21(int id) { super(id); }
        public boolean addEffect(V46Mei21 inst) { added.add(inst); return true; }
        public boolean removeEffect(V46Holder21 h) { removed.add(h); return true; }
    }
    public static final class V46EffReg21 {
        public static final V46EffReg21 MOB_EFFECT = new V46EffReg21();
        public final Map<String, Object> byKey = new HashMap<String, Object>();
        public boolean containsKey(W8Rl21 rl) { return rl != null && byKey.containsKey(rl.id); }
        public Object get(W8Rl21 rl) { return rl != null ? byKey.get(rl.id) : null; }
        public V46Holder21 wrapAsHolder(Object v) { return new V46Holder21(v); }
    }
    public static final class V46Lvl21 {
        public boolean isClientSide;
        public final List<V46Ent21> ents = new ArrayList<V46Ent21>();
        public V46Ent21 getEntity(int id) {
            for (V46Ent21 e : ents) { if (e.id == id) { return e; } }
            return null;
        }
    }
    public static final class V46Pos21 {
        public final long packed;
        public V46Pos21(long packed) { this.packed = packed; }
        public long asLong() { return packed; }
    }
    public static final class V46Srv21 {
        public final V46Lvl21 level;
        public V46Srv21(V46Lvl21 level) { this.level = level; }
        public Iterable<V46Lvl21> getAllLevels() { return Collections.singletonList(level); }
    }
    public static final class V46Css21 {
        public final V46Ent21 entity;
        public V46Css21(V46Ent21 entity) { this.entity = entity; }
        public V46Ent21 getEntity() { return entity; }
    }
    public static final class V46ParseCtx21 {
        public final V46Css21 src;
        public V46ParseCtx21(V46Css21 src) { this.src = src; }
        public V46Css21 getSource() { return src; }
    }
    public static final class V46ParseResults {
        public final V46ParseCtx21 ctx;
        public V46ParseResults(V46Css21 src) { this.ctx = new V46ParseCtx21(src); }
        public V46ParseCtx21 getContext() { return ctx; }
    }

    private static void testDefaultsKnownPackRemoveVetoAndEffectSync() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-ad21-v46-");
        try {
            // 1. Confirm applyDefaultProp was removed and explicit MBSP lit default=1 is preserved during registerContent.
            boolean hasApplyDefault = false;
            for (Method m : MinecraftAdapter21.class.getDeclaredMethods()) {
                if ("applyDefaultProp".equals(m.getName())) { hasApplyDefault = true; }
            }
            check(!hasApplyDefault, "v46-21: duplicate applyDefaultProp helper removed");

            W8Reg21.reset();
            byte[] mcnt = buildMcntV1(
                new String[] { "v46:lamp" }, new String[0], new int[0], new int[0], new int[0]);
            int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
            mcnt[blkOff + 30] = (byte) (ProxyBlockFactory.STATE_LIT & 0xFF);
            mcnt[blkOff + 31] = (byte) ((ProxyBlockFactory.STATE_LIT >>> 8) & 0xFF);
            Path clot = writeClotWithMcnt(tmp.resolve("v46_lamp.clot"), mcnt);

            List<MvEntry> re = new ArrayList<MvEntry>();
            re.add(rawClass(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, iname(W8Reg21.class)));
            re.add(rawClass("net/minecraft/core/Registry", iname(W8Reg21.class)));
            re.add(rawClass("net/minecraft/resources/ResourceLocation", iname(W8Rl21.class)));
            re.add(rawClass("net/minecraft/world/level/block/Block", iname(V46Blk21.class)));
            re.add(rawClass("net/minecraft/world/level/block/state/BlockBehaviour$Properties", iname(W8Bp21.class)));
            re.add(rawClass("net/minecraft/world/level/block/state/BlockState", iname(V46State21.class)));
            re.add(rawClass("net/minecraft/world/level/block/state/StateHolder", iname(V46State21.class)));
            re.add(rawClass("net/minecraft/world/level/block/state/properties/Property", iname(V46Prop21.class)));
            re.add(rawClass("net/minecraft/world/level/block/state/properties/BlockStateProperties", iname(V46Bsp21.class)));
            re.add(rawClass("net/minecraft/world/item/Item", iname(W8Itm21.class)));
            re.add(rawClass("net/minecraft/world/item/Item$Properties", iname(W8Ip21.class)));
            re.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "BLOCK", "BLOCK", ldesc(W8Reg21.class)));
            re.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "ITEM", "ITEM", ldesc(W8Reg21.class)));
            re.add(rawField("net/minecraft/world/level/block/state/properties/BlockStateProperties", "LIT", "LIT", ldesc(V46Prop21.class)));
            re.add(rawMethod("net/minecraft/resources/ResourceLocation", "tryParse",
                "(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;", "tryParse", "(Ljava/lang/String;)" + ldesc(W8Rl21.class)));
            re.add(rawMethod("net/minecraft/core/Registry", "containsKey",
                "(Lnet/minecraft/resources/ResourceLocation;)Z", "containsKey", "(" + ldesc(W8Rl21.class) + ")Z"));
            re.add(rawMethod("net/minecraft/core/Registry", "register",
                "(Lnet/minecraft/core/Registry;Lnet/minecraft/resources/ResourceLocation;Ljava/lang/Object;)Ljava/lang/Object;",
                "register", "(" + ldesc(W8Reg21.class) + ldesc(W8Rl21.class) + "Ljava/lang/Object;)Ljava/lang/Object;"));
            re.add(rawMethod("net/minecraft/world/level/block/state/BlockBehaviour$Properties", "of",
                "()Lnet/minecraft/world/level/block/state/BlockBehaviour$Properties;", "of", "()" + ldesc(W8Bp21.class)));
            re.add(rawMethod("net/minecraft/world/level/block/Block", "defaultBlockState",
                "()Lnet/minecraft/world/level/block/state/BlockState;", "defaultBlockState", "()" + ldesc(V46State21.class)));
            re.add(rawMethod("net/minecraft/world/level/block/Block", "registerDefaultState",
                "(Lnet/minecraft/world/level/block/state/BlockState;)V", "registerDefaultState", "(" + ldesc(V46State21.class) + ")V"));
            re.add(rawMethod("net/minecraft/world/level/block/state/StateHolder", "setValue",
                "(Lnet/minecraft/world/level/block/state/properties/Property;Ljava/lang/Comparable;)Ljava/lang/Object;",
                "setValue", "(" + ldesc(V46Prop21.class) + "Ljava/lang/Comparable;)Ljava/lang/Object;"));
            re.add(rawMethod("net/minecraft/world/level/block/state/StateHolder", "hasProperty",
                "(Lnet/minecraft/world/level/block/state/properties/Property;)Z",
                "hasProperty", "(" + ldesc(V46Prop21.class) + ")Z"));
            re.add(rawMethod("net/minecraft/world/level/block/state/StateHolder", "getValue",
                "(Lnet/minecraft/world/level/block/state/properties/Property;)Ljava/lang/Comparable;",
                "getValue", "(" + ldesc(V46Prop21.class) + ")Ljava/lang/Comparable;"));
            re.add(rawMethod("net/minecraft/world/item/Item$Properties", "<init>", "()V", "<init>", "()V"));

            MockBackend bReg = new MockBackend();
            HostCoreRuntime rtReg = new HostCoreRuntime(bReg, tmp.resolve("reg"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rtReg.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, re));
                rtReg.mountClots(Collections.singletonList(clot));
                MinecraftAdapter21 adReg = new MinecraftAdapter21(rtReg);
                ClassLoader tcl = MinecraftAdapter21Test.class.getClassLoader();
                Field fPcl = HostSuite.privateField(MinecraftAdapter21.class, "proxyClassLoader");
                Field fPbc = HostSuite.privateField(MinecraftAdapter21.class, "proxyBlockClass");
                fPcl.set(adReg, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
                fPbc.set(adReg, V46ProxyBlk21.class);
                adReg.onRegisterContent(HostAbi.MC_1_21_1);
                Object regObj = W8Reg21.BLOCK.byId.get("v46:lamp");
                check(regObj instanceof V46ProxyBlk21, "v46-21: lamp registered");
                V46ProxyBlk21 lamp = (V46ProxyBlk21) regObj;
                check(lamp.defState.lit, "v46-21: explicit MBSP lit default=1 not overwritten to false");
                checkEq(0, lamp.regCalls, "v46-21: registerDefaultState not called redundantly by adapter");
            } finally {
                rtReg.shutdown();
            }

            // 2. KnownPack in buildVirtualPack (mapped vs unmapped).
            List<MvEntry> kp = new ArrayList<MvEntry>();
            kp.add(rawClass("net/minecraft/network/chat/Component", iname(V46Comp21.class)));
            kp.add(rawClass("net/minecraft/network/chat/MutableComponent", iname(V46Comp21.class)));
            kp.add(rawClass("net/minecraft/server/packs/repository/PackSource", iname(V46PackSrc21.class)));
            kp.add(rawClass("net/minecraft/server/packs/PackLocationInfo", iname(V46PackLoc21.class)));
            kp.add(rawClass("net/minecraft/server/packs/repository/Pack$ResourcesSupplier", iname(V46PackSup21.class)));
            kp.add(rawClass("net/minecraft/server/packs/repository/Pack$Position", iname(V46PackPos21.class)));
            kp.add(rawClass("net/minecraft/server/packs/PackSelectionConfig", iname(V46PackSel21.class)));
            kp.add(rawClass("net/minecraft/server/packs/PackType", iname(V46PackType21.class)));
            kp.add(rawClass("net/minecraft/server/packs/repository/Pack", iname(V46Pack21.class)));
            kp.add(rawMethod("net/minecraft/network/chat/Component", "literal",
                "(Ljava/lang/String;)Lnet/minecraft/network/chat/MutableComponent;",
                "literal", "(Ljava/lang/String;)" + ldesc(V46Comp21.class)));
            kp.add(rawField("net/minecraft/server/packs/repository/PackSource", "BUILT_IN", "BUILT_IN", ldesc(V46PackSrc21.class)));
            kp.add(rawField("net/minecraft/server/packs/repository/Pack$Position", "TOP", "TOP", ldesc(V46PackPos21.class)));
            kp.add(rawMethod("net/minecraft/server/packs/repository/Pack", "readMetaAndCreate",
                "(Lnet/minecraft/server/packs/PackLocationInfo;Lnet/minecraft/server/packs/repository/Pack$ResourcesSupplier;"
                    + "Lnet/minecraft/server/packs/PackType;Lnet/minecraft/server/packs/PackSelectionConfig;)"
                    + "Lnet/minecraft/server/packs/repository/Pack;",
                "readMetaAndCreate",
                "(" + ldesc(V46PackLoc21.class) + ldesc(V46PackSup21.class) + ldesc(V46PackType21.class)
                    + ldesc(V46PackSel21.class) + ")" + ldesc(V46Pack21.class)));
            SymbolTable symNoKp = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, kp));
            kp.add(rawClass("net/minecraft/server/packs/repository/KnownPack", iname(V46KnownPack21.class)));
            SymbolTable symWithKp = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, kp));
            MockBackend bKp = new MockBackend();
            HostCoreRuntime rtKp = new HostCoreRuntime(bKp, tmp.resolve("kp"), HostAbi.MC_1_21_1, true, false, false);
            try {
                MinecraftAdapter21 adKp = new MinecraftAdapter21(rtKp);
                Method bvp = MinecraftAdapter21.class.getDeclaredMethod(
                    "buildVirtualPack", ClassLoader.class, SymbolTable.class, VirtualPackV2.class, Object.class);
                bvp.setAccessible(true);
                ClassLoader tcl = MinecraftAdapter21Test.class.getClassLoader();
                V46PackLoc21.lastKnown = null;
                bvp.invoke(adKp, tcl, symNoKp, rtKp.getVirtualPack(), V46PackType21.SERVER_DATA);
                check(V46PackLoc21.lastKnown != null && !V46PackLoc21.lastKnown.isPresent(),
                    "v46-21: unmapped KnownPack yields Optional.empty()");
                V46PackLoc21.lastKnown = null;
                bvp.invoke(adKp, tcl, symWithKp, rtKp.getVirtualPack(), V46PackType21.SERVER_DATA);
                check(V46PackLoc21.lastKnown != null && V46PackLoc21.lastKnown.isPresent(),
                    "v46-21: mapped KnownPack populated in PackLocationInfo");
                V46KnownPack21 got = (V46KnownPack21) V46PackLoc21.lastKnown.get();
                checkEq(ProxyEntityFactory.KNOWN_PACK_NAMESPACE, got.ns, "v46-21: KnownPack namespace");
                checkEq(ProxyEntityFactory.KNOWN_PACK_ID, got.id, "v46-21: KnownPack id");
                checkEq(ProxyEntityFactory.KNOWN_PACK_VERSION, got.ver, "v46-21: KnownPack version");
            } finally {
                rtKp.shutdown();
            }

            // 3. onBlockBreak fromPassive + veto log, onCommandExec ParseResults, and CMD_EFFECT_SYNC.
            List<MvEntry> ee = new ArrayList<MvEntry>();
            ee.add(rawClass("net/minecraft/world/entity/Entity", iname(V46Ent21.class)));
            ee.add(rawClass("net/minecraft/world/entity/LivingEntity", iname(V46Liv21.class)));
            ee.add(rawClass("net/minecraft/core/Holder", iname(V46Holder21.class)));
            ee.add(rawClass("net/minecraft/world/effect/MobEffectInstance", iname(V46Mei21.class)));
            ee.add(rawClass(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, iname(V46EffReg21.class)));
            ee.add(rawClass("net/minecraft/core/Registry", iname(V46EffReg21.class)));
            ee.add(rawClass("net/minecraft/core/IdMap", iname(V46EffReg21.class)));
            ee.add(rawClass("net/minecraft/resources/ResourceLocation", iname(W8Rl21.class)));
            ee.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, iname(V46Lvl21.class)));
            ee.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_LEVEL, iname(V46Lvl21.class)));
            ee.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, iname(V46Srv21.class)));
            ee.add(rawClass(Mc21PatchPlan.MOJANG_BLOCK_POS, iname(V46Pos21.class)));
            ee.add(rawClass("net/minecraft/commands/CommandSourceStack", iname(V46Css21.class)));
            ee.add(rawMethod("net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I"));
            ee.add(rawMethod("net/minecraft/world/entity/LivingEntity", "addEffect",
                "(Lnet/minecraft/world/effect/MobEffectInstance;)Z", "addEffect", "(" + ldesc(V46Mei21.class) + ")Z"));
            ee.add(rawMethod("net/minecraft/world/entity/LivingEntity", "removeEffect",
                "(Lnet/minecraft/core/Holder;)Z", "removeEffect", "(" + ldesc(V46Holder21.class) + ")Z"));
            ee.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "MOB_EFFECT", "MOB_EFFECT", ldesc(V46EffReg21.class)));
            ee.add(rawMethod("net/minecraft/resources/ResourceLocation", "tryParse",
                "(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;", "tryParse", "(Ljava/lang/String;)" + ldesc(W8Rl21.class)));
            ee.add(rawMethod("net/minecraft/core/Registry", "containsKey",
                "(Lnet/minecraft/resources/ResourceLocation;)Z", "containsKey", "(" + ldesc(W8Rl21.class) + ")Z"));
            ee.add(rawMethod("net/minecraft/core/Registry", "get",
                "(Lnet/minecraft/resources/ResourceLocation;)Ljava/lang/Object;", "get", "(" + ldesc(W8Rl21.class) + ")Ljava/lang/Object;"));
            ee.add(rawMethod("net/minecraft/core/Registry", "wrapAsHolder",
                "(Ljava/lang/Object;)Lnet/minecraft/core/Holder;", "wrapAsHolder", "(Ljava/lang/Object;)" + ldesc(V46Holder21.class)));
            ee.add(rawMethod("net/minecraft/core/Holder", "direct",
                "(Ljava/lang/Object;)Lnet/minecraft/core/Holder;", "direct", "(Ljava/lang/Object;)" + ldesc(V46Holder21.class)));
            ee.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getEntity",
                "(I)Lnet/minecraft/world/entity/Entity;", "getEntity", "(I)" + ldesc(V46Ent21.class)));
            ee.add(rawField(Mc21PatchPlan.MOJANG_LEVEL, "isClientSide", "isClientSide", "Z"));
            ee.add(rawMethod(Mc21PatchPlan.MOJANG_BLOCK_POS, "asLong", "()J", "asLong", "()J"));
            ee.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getAllLevels",
                "()Ljava/lang/Iterable;", "getAllLevels", "()Ljava/lang/Iterable;"));
            ee.add(rawMethod("net/minecraft/commands/CommandSourceStack", "getEntity",
                "()Lnet/minecraft/world/entity/Entity;", "getEntity", "()" + ldesc(V46Ent21.class)));

            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_COMMAND_EXEC | HostAbi.HOOK_BLOCK_BREAK;
            final String[] seenCmd = { null };
            final long[] seenActor = { -1L };
            b.onDispatch = new MockBackend.DispatchCallback() {
                @Override public int onDispatch(OffHeapRegion frame, long hookBit) {
                    if (hookBit == HostAbi.HOOK_COMMAND_EXEC) {
                        seenActor[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                        int n = frame.getInt(HostAbi.HF_STATUS_LEN);
                        byte[] raw = new byte[n];
                        frame.getBytes(HostAbi.HF_STATUS_DATA, raw, 0, n);
                        seenCmd[0] = new String(raw, StandardCharsets.UTF_8);
                        return 0;
                    }
                    return b.nextOutFlags;
                }
            };
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("eff"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, ee));
                rt.init(0L);
                MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
                rt.setServerCommandListener(ad);
                V46Lvl21 lvl = new V46Lvl21();
                V46Liv21 liv = new V46Liv21(55);
                lvl.ents.add(liv);
                V46Srv21 srv = new V46Srv21(lvl);
                Field fSrv = HostSuite.privateField(MinecraftAdapter21.class, "serverInstance");
                fSrv.set(ad, srv);

                // Passive break suppressed inside enterPlayerDestroy.
                long passiveBefore = rt.worldEventGate().droppedPassiveCount();
                ad.enterPlayerDestroy();
                try {
                    ad.onBlockBreak(1, new Object(), lvl, new V46Pos21(WorldEventGate.packBlockPos(1, 2, 3)), false, HostAbi.MC_1_21_1);
                } finally {
                    ad.exitPlayerDestroy();
                }
                checkEq(passiveBefore + 1L, rt.worldEventGate().droppedPassiveCount(),
                    "v46-21: onBlockBreak passes isInPlayerDestroy() as fromPassive");

                // Passive break veto logs MC21_BLOCK_REMOVE_VETOED cleanly.
                b.nextOutFlags = HostAbi.OUT_CANCEL_EVENT;
                ad.onBlockBreak(1, new Object(), lvl, new V46Pos21(WorldEventGate.packBlockPos(4, 5, 6)), false, HostAbi.MC_1_21_1);
                check(countDiag(rt.diagnostics(), "MC21_BLOCK_REMOVE_VETOED") >= 1,
                    "v46-21: vetoed passive onBlockBreak logs MC21_BLOCK_REMOVE_VETOED");

                // ParseResults command dispatch.
                ad.onCommandExec(new V46ParseResults(new V46Css21(liv)), "/marrow test", HostAbi.MC_1_21_1);
                checkEq(55L, seenActor[0], "v46-21: ParseResults unwrapped senderId == 55");
                checkEq("marrow test", seenCmd[0], "v46-21: command text stripped '/'");
                checkEq(0, rt.hostFrame().getInt(HostAbi.HF_STATUS_LEN), "v46-21: HF_STATUS_LEN zeroed");

                // CMD_EFFECT_SYNC via drainServerCommands (EFFECT_NONE rejected, canonical 1-based vanilla + custom + remove).
                V46EffReg21.MOB_EFFECT.byKey.clear();
                Object speedObj = "speed";
                Object customObj = "radiance";
                V46EffReg21.MOB_EFFECT.byKey.put("minecraft:speed", speedObj);
                ad.registerCustomEffect(1002, customObj);

                byte[] pNone = new byte[16];
                Xxh64.putLe32(pNone, 0, 55);
                Xxh64.putLe32(pNone, 8, 200);
                check(ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, pNone, 0, 16), "v46-21: EFFECT_NONE handled fail-closed");
                checkEq(0, liv.added.size(), "v46-21: EFFECT_NONE (0) rejected");

                byte[] pAdd = new byte[16];
                Xxh64.putLe32(pAdd, 0, 55);
                pAdd[4] = 1; pAdd[5] = 0; pAdd[6] = 1; pAdd[7] = 3;
                Xxh64.putLe32(pAdd, 8, 200);
                byte[] rAdd = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EFFECT_SYNC, 0, pAdd, 0, 16);
                rt.rings().serverCmd.tryPush(rAdd, 0, rAdd.length);
                rt.drainServerCommands();
                checkEq(0, countDiag(rt.diagnostics(), "CMD_SERVER_UNHANDLED"), "v46-21: CMD_EFFECT_SYNC not unhandled");
                checkEq(1, liv.added.size(), "v46-21: vanilla effect added");
                checkEq(speedObj, liv.added.get(0).holder.val, "v46-21: vanilla effect value");
                check(liv.added.get(0).ambient && liv.added.get(0).visible, "v46-21: flags ambient=1, show_particles=1");

                byte[] pCus = new byte[16];
                Xxh64.putLe32(pCus, 0, 55);
                pCus[4] = (byte) (1002 & 0xFF); pCus[5] = (byte) ((1002 >>> 8) & 0xFF);
                pCus[6] = 0; pCus[7] = 2;
                Xxh64.putLe32(pCus, 8, 40);
                check(ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, pCus, 0, 16), "v46-21: custom effect handled");
                checkEq(2, liv.added.size(), "v46-21: custom effect added");
                checkEq(customObj, liv.added.get(1).holder.val, "v46-21: custom effect value");
                check(!liv.added.get(1).ambient && liv.added.get(1).visible, "v46-21: custom flags ambient=0, visible=1");

                byte[] pRem = new byte[16];
                Xxh64.putLe32(pRem, 0, 55);
                pRem[4] = 1; pRem[5] = 0;
                Xxh64.putLe32(pRem, 8, 0);
                check(ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, pRem, 0, 16), "v46-21: remove effect handled");
                checkEq(1, liv.removed.size(), "v46-21: effect removed");
                checkEq(speedObj, liv.removed.get(0).val, "v46-21: removed speed");
            } finally {
                rt.shutdown();
            }
        } finally {
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class V60Rs21 {
        public static float[] fogColor = new float[] { 0.3f, 0.5f, 0.7f, 1.0f };
        public static float fogStart = 24.0f;
        public static float fogEnd = 128.0f;
        public static float[] getShaderFogColor() { return fogColor; }
        public static float getShaderFogStart() { return fogStart; }
        public static float getShaderFogEnd() { return fogEnd; }
    }
    public static final class V60Vec21 {
        public final double x, y, z;
        public V60Vec21(double x, double y, double z) { this.x = x; this.y = y; this.z = z; }
    }
    public static final class V60Cam21 {
        public V60Vec21 pos = new V60Vec21(1.0, 64.0, 2.0);
        public V60Vec21 getPosition() { return pos; }
    }
    public static final class V60Gr21 {
        public final V60Cam21 cam = new V60Cam21();
        public V60Cam21 getMainCamera() { return cam; }
    }
    public static final class V60Cl21 {
        public V60Vec21 sky = new V60Vec21(0.25, 0.5, 0.9);
        public V60Vec21 getSkyColor(V60Vec21 p, float pt) { return sky; }
    }
    public static final class V60Mc21 {
        public final V60Cl21 level = new V60Cl21();
        public final V60Gr21 gameRenderer = new V60Gr21();
    }
    public enum V60EffCat21 { BENEFICIAL, HARMFUL, NEUTRAL }
    public static class V60MobEffect21 {
        public final int color;
        protected V60MobEffect21(V60EffCat21 cat, int color) { this.color = color; }
    }
    public interface V60Holder21 {
        Object val();
        static V60Holder21 dir(final Object v) {
            return new V60Holder21() { @Override public Object val() { return v; } };
        }
    }
    public static final class V60MobEffects21 {
        public static final V60Holder21 NIGHT_VISION = V60Holder21.dir("nv");
    }
    public static final class V60Mei21 {
        public final V60Holder21 holder;
        public V60Mei21(V60Holder21 h, int d, int a, boolean amb, boolean vis) { this.holder = h; }
    }
    public static class V60Ent21 {
        public final int id;
        public V60Ent21(int id) { this.id = id; }
        public int getId() { return id; }
    }
    public static final class V60Liv21 extends V60Ent21 {
        public final List<V60Holder21> added = new ArrayList<V60Holder21>();
        public final List<V60Holder21> removed = new ArrayList<V60Holder21>();
        public V60Liv21(int id) { super(id); }
        public boolean hasFx(V60Holder21 h) { return false; }
        public boolean canAff(V60Mei21 m) { return true; }
        public final boolean addFx(V60Mei21 m) { added.add(m.holder); return true; }
        public boolean remFx(V60Holder21 h) { removed.add(h); return true; }
    }
    public static final class V60EffReg21 {
        public static final V60EffReg21 MOB_EFFECT = new V60EffReg21();
        public final Map<String, Object> byKey = new LinkedHashMap<String, Object>();
        public boolean containsKey(W8Rl21 rl) { return rl != null && byKey.containsKey(rl.id); }
        public Object get(W8Rl21 rl) { return rl != null ? byKey.get(rl.id) : null; }
        public static Object register(V60EffReg21 r, W8Rl21 rl, Object v) { r.byKey.put(rl.id, v); return v; }
        public V60Holder21 wrap(Object v) { return V60Holder21.dir(v); }
    }
    public static final class V60ProxyBlk21 {
        public final int marrowDefId;
        public V60ProxyBlk21(int id) { this.marrowDefId = id; }
    }
    public static final class V60Bs21 {
        public final V60ProxyBlk21 blk;
        public V60Bs21(V60ProxyBlk21 blk) { this.blk = blk; }
        public V60ProxyBlk21 getBlock() { return blk; }
    }
    public interface V60Bg21 {
        V60Bs21 fetchState(V46Pos21 pos);
    }
    public static final class V60Lvl21 implements V60Bg21 {
        public boolean isClientSide;
        public V60Bs21 state;
        public final List<V60Ent21> ents = new ArrayList<V60Ent21>();
        @Override public V60Bs21 fetchState(V46Pos21 pos) { return state; }
        public V60Ent21 getEntity(int id) {
            for (V60Ent21 e : ents) { if (e.id == id) { return e; } }
            return null;
        }
    }
    public static final class V60Srv21 {
        public final V60Lvl21 lvl;
        public V60Srv21(V60Lvl21 lvl) { this.lvl = lvl; }
        public Iterable<V60Lvl21> getAllLevels() { return Collections.singletonList(lvl); }
    }
    public static final class V60Hit21 {
        public final V46Pos21 pos;
        public V60Hit21(V46Pos21 pos) { this.pos = pos; }
        public V46Pos21 getBlockPos() { return pos; }
    }

    private static byte[] buildMcntEffects21(String[] ids, long[] hashes, int[] colors) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int[] offs = new int[ids.length];
        int[] lens = new int[ids.length];
        for (int i = 0; i < ids.length; i++) {
            byte[] b = ids[i].getBytes(StandardCharsets.UTF_8);
            offs[i] = pool.size(); lens[i] = b.length;
            pool.write(b, 0, b.length);
        }
        byte[] pb = pool.toByteArray();
        int poolOff = ProxyEntityFactory.MCNT_HEADER_AND_DIR_BYTES;
        int effOff = poolOff + pb.length;
        int total = effOff + ids.length * ProxyEntityFactory.STRIDE_EFFECT;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ProxyEntityFactory.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ProxyEntityFactory.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ProxyEntityFactory.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, pb.length);
        int db = ProxyEntityFactory.MCNT_HEADER_BYTES + ProxyEntityFactory.TBL_EFFECT * ProxyEntityFactory.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, db, effOff);
        Xxh64.putLe32(raw, db + 4, ids.length);
        Xxh64.putLe32(raw, db + 8, ProxyEntityFactory.STRIDE_EFFECT);
        System.arraycopy(pb, 0, raw, poolOff, pb.length);
        for (int i = 0; i < ids.length; i++) {
            int at = effOff + i * ProxyEntityFactory.STRIDE_EFFECT;
            HostCoreRuntime.putLe64(raw, at, hashes[i]);
            Xxh64.putLe32(raw, at + 8, offs[i]);
            Xxh64.putLe32(raw, at + 12, lens[i]);
            Xxh64.putLe32(raw, at + 16, colors[i]);
        }
        return raw;
    }

    private static void testFogSkyEffectsAndBlockInteractDefId() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-ad21-v60-");
        ProxyEntityFactory.resetForTest();
        V60EffReg21.MOB_EFFECT.byKey.clear();
        try {
            // 1. Fog/sky sync from RenderSystem + ClientLevel.getSkyColor.
            List<MvEntry> fe = new ArrayList<MvEntry>();
            fe.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, iname(V60Mc21.class)));
            fe.add(rawClass(Mc21PatchPlan.MOJANG_CLIENT_LEVEL, iname(V60Cl21.class)));
            fe.add(rawClass(Mc21PatchPlan.MOJANG_GAME_RENDERER, iname(V60Gr21.class)));
            fe.add(rawClass(Mc21PatchPlan.MOJANG_CAMERA, iname(V60Cam21.class)));
            fe.add(rawClass("net/minecraft/world/phys/Vec3", iname(V60Vec21.class)));
            fe.add(rawClass("com/mojang/blaze3d/systems/RenderSystem", iname(V60Rs21.class)));
            fe.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "level", "level", ldesc(V60Cl21.class)));
            fe.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "gameRenderer", "gameRenderer", ldesc(V60Gr21.class)));
            fe.add(rawMethod(Mc21PatchPlan.MOJANG_GAME_RENDERER, "getMainCamera",
                "()Lnet/minecraft/client/Camera;", "getMainCamera", "()" + ldesc(V60Cam21.class)));
            fe.add(rawMethod(Mc21PatchPlan.MOJANG_CAMERA, "getPosition",
                "()Lnet/minecraft/world/phys/Vec3;", "getPosition", "()" + ldesc(V60Vec21.class)));
            fe.add(rawField("net/minecraft/world/phys/Vec3", "x", "x", "D"));
            fe.add(rawField("net/minecraft/world/phys/Vec3", "y", "y", "D"));
            fe.add(rawField("net/minecraft/world/phys/Vec3", "z", "z", "D"));
            fe.add(rawMethod("com/mojang/blaze3d/systems/RenderSystem", "getShaderFogColor", "()[F", "getShaderFogColor", "()[F"));
            fe.add(rawMethod("com/mojang/blaze3d/systems/RenderSystem", "getShaderFogStart", "()F", "getShaderFogStart", "()F"));
            fe.add(rawMethod("com/mojang/blaze3d/systems/RenderSystem", "getShaderFogEnd", "()F", "getShaderFogEnd", "()F"));
            fe.add(rawMethod(Mc21PatchPlan.MOJANG_CLIENT_LEVEL, "getSkyColor",
                "(Lnet/minecraft/world/phys/Vec3;F)Lnet/minecraft/world/phys/Vec3;",
                "getSkyColor", "(" + ldesc(V60Vec21.class) + "F)" + ldesc(V60Vec21.class)));
            // Notice: Level.getBlockState, Holder, addEffect, removeEffect, wrapAsHolder are intentionally OMITTED
            // to prove unique-signature fallback matches the shipped 1.21.1 MVMAP.
            fe.add(rawClass("net/minecraft/world/entity/Entity", iname(V60Ent21.class)));
            fe.add(rawClass("net/minecraft/world/entity/LivingEntity", iname(V60Liv21.class)));
            fe.add(rawClass("net/minecraft/world/effect/MobEffect", iname(V60MobEffect21.class)));
            fe.add(rawClass("net/minecraft/world/effect/MobEffectCategory", iname(V60EffCat21.class)));
            fe.add(rawClass("net/minecraft/world/effect/MobEffectInstance", iname(V60Mei21.class)));
            fe.add(rawClass("net/minecraft/world/effect/MobEffects", iname(V60MobEffects21.class)));
            fe.add(rawClass(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, iname(V60EffReg21.class)));
            fe.add(rawClass("net/minecraft/core/Registry", iname(V60EffReg21.class)));
            fe.add(rawClass("net/minecraft/resources/ResourceLocation", iname(W8Rl21.class)));
            fe.add(rawClass("net/minecraft/world/level/BlockGetter", iname(V60Bg21.class)));
            fe.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, iname(V60Lvl21.class)));
            fe.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_LEVEL, iname(V60Lvl21.class)));
            fe.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, iname(V60Srv21.class)));
            fe.add(rawClass(Mc21PatchPlan.MOJANG_BLOCK_POS, iname(V46Pos21.class)));
            fe.add(rawClass("net/minecraft/world/phys/BlockHitResult", iname(V60Hit21.class)));
            fe.add(rawClass("net/minecraft/world/level/block/Block", iname(V60ProxyBlk21.class)));
            fe.add(rawClass("net/minecraft/world/level/block/state/BlockState", iname(V60Bs21.class)));
            fe.add(rawClass("net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase", iname(V60Bs21.class)));
            fe.add(rawMethod("net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I"));
            fe.add(rawField("net/minecraft/world/effect/MobEffects", "NIGHT_VISION", "NIGHT_VISION", ldesc(V60Holder21.class)));
            fe.add(rawMethod("net/minecraft/world/entity/LivingEntity", "hasEffect",
                "(Lnet/minecraft/core/Holder;)Z", "hasFx", "(" + ldesc(V60Holder21.class) + ")Z"));
            fe.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "MOB_EFFECT", "MOB_EFFECT", ldesc(V60EffReg21.class)));
            fe.add(rawMethod("net/minecraft/resources/ResourceLocation", "tryParse",
                "(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;", "tryParse", "(Ljava/lang/String;)" + ldesc(W8Rl21.class)));
            fe.add(rawMethod("net/minecraft/core/Registry", "containsKey",
                "(Lnet/minecraft/resources/ResourceLocation;)Z", "containsKey", "(" + ldesc(W8Rl21.class) + ")Z"));
            fe.add(rawMethod("net/minecraft/core/Registry", "get",
                "(Lnet/minecraft/resources/ResourceLocation;)Ljava/lang/Object;", "get", "(" + ldesc(W8Rl21.class) + ")Ljava/lang/Object;"));
            fe.add(rawMethod("net/minecraft/core/Registry", "register",
                "(Lnet/minecraft/core/Registry;Lnet/minecraft/resources/ResourceLocation;Ljava/lang/Object;)Ljava/lang/Object;",
                "register", "(" + ldesc(V60EffReg21.class) + ldesc(W8Rl21.class) + "Ljava/lang/Object;)Ljava/lang/Object;"));
            fe.add(rawField(Mc21PatchPlan.MOJANG_LEVEL, "isClientSide", "isClientSide", "Z"));
            fe.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getEntity",
                "(I)Lnet/minecraft/world/entity/Entity;", "getEntity", "(I)" + ldesc(V60Ent21.class)));
            fe.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getAllLevels",
                "()Ljava/lang/Iterable;", "getAllLevels", "()Ljava/lang/Iterable;"));
            fe.add(rawMethod(Mc21PatchPlan.MOJANG_BLOCK_POS, "asLong", "()J", "asLong", "()J"));
            fe.add(rawMethod("net/minecraft/world/phys/BlockHitResult", "getBlockPos",
                "()Lnet/minecraft/core/BlockPos;", "getBlockPos", "()" + ldesc(V46Pos21.class)));
            fe.add(rawMethod("net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase", "getBlock",
                "()Lnet/minecraft/world/level/block/Block;", "getBlock", "()" + ldesc(V60ProxyBlk21.class)));

            Path clotA = writeClotWithMcnt(tmp.resolve("eff_a.clot"),
                buildMcntEffects21(new String[] { "a:hi", "a:mid" },
                    new long[] { 0x8000_0000_0000_0005L, 10L },
                    new int[] { 0xFF110000, 0xFF002200 }));
            Path clotB = writeClotWithMcnt(tmp.resolve("eff_b.clot"),
                buildMcntEffects21(new String[] { "b:lo", "b:dup" },
                    new long[] { 2L, 10L },
                    new int[] { 0xFF000033, 0xFF444444 }));

            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_BLOCK_INTERACT;
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("rt"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, fe));
                rt.mountClots(Arrays.asList(clotA, clotB));
                rt.init(0L);
                MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
                V60Mc21 mc = new V60Mc21();
                V60Lvl21 lvl = new V60Lvl21();
                V60Liv21 liv = new V60Liv21(12);
                lvl.ents.add(liv);
                Field fMc = HostSuite.privateField(MinecraftAdapter21.class, "minecraftInstance");
                fMc.set(ad, mc);
                Field fSrv = HostSuite.privateField(MinecraftAdapter21.class, "serverInstance");
                fSrv.set(ad, new V60Srv21(lvl));

                // Inactive: onWorldRenderInstanced leaves fog/sky at 0.
                ad.onWorldRenderInstanced(null, null, null, HostAbi.MC_1_21_1);
                ShaderGbufferBridge.ShaderFrameUniforms u = rt.shaderGbufferBridge().getUniforms();
                checkEq(0.0f, u.fogColor[0], "v60-21: inactive fogR untouched");

                // Active: reads RenderSystem fogColor/Start/End and ClientLevel.getSkyColor.
                rt.shaderGbufferBridge().setEnabled(true);
                ad.onWorldRenderInstanced(null, null, null, HostAbi.MC_1_21_1);
                checkEq(0.3f, u.fogColor[0], "v60-21: fogR synced");
                checkEq(0.5f, u.fogColor[1], "v60-21: fogG synced");
                checkEq(0.7f, u.fogColor[2], "v60-21: fogB synced");
                checkEq(0.25f, u.skyColor[0], "v60-21: skyR synced");
                checkEq(0.5f, u.skyColor[1], "v60-21: skyG synced");
                checkEq(0.9f, u.skyColor[2], "v60-21: skyB synced");
                checkEq(24.0f, u.fogStart, "v60-21: fogStart synced");
                checkEq(128.0f, u.fogEnd, "v60-21: fogEnd synced");

                // 2. MCNT custom effect registration in unsigned hash order + unmapped effect binding fallbacks.
                ad.onRegisterContent(HostAbi.MC_1_21_1);
                V60EffReg21.MOB_EFFECT.byKey.put("minecraft:speed", "vanilla_speed");
                // 1000 -> b:lo (hash 2), 1001 -> a:mid (hash 10), 1002 -> a:hi (hash 0x8000..05)
                byte[] p1000 = new byte[16];
                Xxh64.putLe32(p1000, 0, 12);
                p1000[4] = (byte) (1000 & 0xFF); p1000[5] = (byte) ((1000 >>> 8) & 0xFF);
                Xxh64.putLe32(p1000, 8, 80);
                check(ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p1000, 0, 16), "v60-21: custom 1000 handled");
                checkEq(1, liv.added.size(), "v60-21: custom 1000 applied via unique-sig fallback");
                checkEq(V60EffReg21.MOB_EFFECT.byKey.get("b:lo"), liv.added.get(0).val(), "v60-21: 1000 is b:lo (hash 2)");

                byte[] p1002 = new byte[16];
                Xxh64.putLe32(p1002, 0, 12);
                p1002[4] = (byte) (1002 & 0xFF); p1002[5] = (byte) ((1002 >>> 8) & 0xFF);
                Xxh64.putLe32(p1002, 8, 80);
                ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p1002, 0, 16);
                checkEq(V60EffReg21.MOB_EFFECT.byKey.get("a:hi"), liv.added.get(1).val(), "v60-21: 1002 is a:hi (unsigned high bit)");

                byte[] pRem = new byte[16];
                Xxh64.putLe32(pRem, 0, 12);
                pRem[4] = 1; pRem[5] = 0;
                Xxh64.putLe32(pRem, 8, 0);
                ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, pRem, 0, 16);
                checkEq(1, liv.removed.size(), "v60-21: removeEffect bound via unique-sig excluding hasEffect");
                checkEq("vanilla_speed", liv.removed.get(0).val(), "v60-21: removed canonical EFFECT_SPEED");

                // Direct ProxyEntityFactory.registeredEffect lookup when customEffectsFromMcnt is false.
                Field fFrom = HostSuite.privateField(MinecraftAdapter21.class, "customEffectsFromMcnt");
                fFrom.setBoolean(ad, false);
                Field fMap = HostSuite.privateField(MinecraftAdapter21.class, "registeredEffectsByWireId");
                ((Map<?, ?>) fMap.get(ad)).clear();
                ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p1000, 0, 16);
                checkEq(3, liv.added.size(), "v60-21: resolved directly from ProxyEntityFactory.registeredEffect");

                // 3. onBlockEvent (useItemOn HEAD) + onBlockInteract resolve ProxyBlock marrowDefId=42 -> wire 43 without duplicating.
                V46Pos21 bp = new V46Pos21(WorldEventGate.packBlockPos(10, 70, -5));
                lvl.state = new V60Bs21(new V60ProxyBlk21(42));
                V60Hit21 hit = new V60Hit21(bp);
                ad.onBlockEvent(HostAbi.EV_BLOCK_INTERACT, lvl, hit, liv, null, HostAbi.MC_1_21_1);
                // Follow-up ProxyBlock.useWithoutItem on the same tick must deduplicate.
                ad.onBlockInteract(42, null, lvl.state, lvl, bp, liv, null, hit, HostAbi.MC_1_21_1);
                byte[] rec = new byte[16];
                checkEq(16, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-21: one EV_BLOCK_INTERACT emitted");
                checkEq(HostAbi.EV_BLOCK_INTERACT, HostCoreRuntime.readU16Le(rec, 0), "v60-21: event kind");
                checkEq(43, Xxh64.le32(rec, 12) & WorldEventGate.DEF_ID_MASK, "v60-21: resolved rawDefId=42 -> wire 43");
                checkEq(-1, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-21: duplicate interact deduplicated");

                // Direct onBlockInteract with defId=0 and null state also resolves world marrowDefId=42 -> wire 43.
                V46Pos21 bp2 = new V46Pos21(WorldEventGate.packBlockPos(11, 70, -5));
                ad.onBlockInteract(0, null, null, lvl, bp2, liv, null, new V60Hit21(bp2), HostAbi.MC_1_21_1);
                checkEq(16, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-21: direct defId=0 interact emitted");
                checkEq(43, Xxh64.le32(rec, 12) & WorldEventGate.DEF_ID_MASK, "v60-21: direct defId=0 resolved to wire 43");

                // ProxyBlock marrowDefId=0 emits wire 1 and deduplicates cleanly.
                V46Pos21 bp3 = new V46Pos21(WorldEventGate.packBlockPos(12, 70, -5));
                lvl.state = new V60Bs21(new V60ProxyBlk21(0));
                V60Hit21 hit3 = new V60Hit21(bp3);
                ad.onBlockEvent(HostAbi.EV_BLOCK_INTERACT, lvl, hit3, liv, null, HostAbi.MC_1_21_1);
                ad.onBlockInteract(0, null, lvl.state, lvl, bp3, liv, null, hit3, HostAbi.MC_1_21_1);
                checkEq(16, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-21: rawDefId=0 interact emitted");
                checkEq(1, Xxh64.le32(rec, 12) & WorldEventGate.DEF_ID_MASK, "v60-21: rawDefId=0 -> wire 1");
                checkEq(-1, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-21: rawDefId=0 duplicate deduplicated");
            } finally {
                rt.shutdown();
            }
        } finally {
            ProxyEntityFactory.resetForTest();
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class V79Rl21 {
        public final String id;
        public V79Rl21(String id) { this.id = id; }
        @Override public String toString() { return id; }
    }
    public static final class V79Rk21 {
        public final V79Rl21 loc;
        public V79Rk21(String id) { this.loc = new V79Rl21(id); }
        public V79Rl21 location() { return loc; }
    }
    public static final class V79Holder21 {
        public final V79Rk21 key;
        public V79Holder21(String id) { this.key = new V79Rk21(id); }
        public java.util.Optional<V79Rk21> unwrapKey() { return java.util.Optional.of(key); }
    }
    public static final class V79Enchs21 {
        public final Map<V79Holder21, Integer> map = new LinkedHashMap<V79Holder21, Integer>();
        public java.util.Set<Map.Entry<V79Holder21, Integer>> entrySet() { return map.entrySet(); }
    }
    public static final class V79Item21 {}
    public static final class V79Patch21 {
        public final boolean empty;
        public V79Patch21(boolean empty) { this.empty = empty; }
        public boolean isEmpty() { return empty; }
    }
    public static final class V79Stack21 {
        public final V79Item21 item;
        public final int count;
        public final V79Enchs21 enchs = new V79Enchs21();
        public final V79Patch21 patch;
        public V79Stack21(V79Item21 item, int count, V79Patch21 patch) {
            this.item = item; this.count = count; this.patch = patch;
        }
        public boolean isEmpty() { return count <= 0 || item == null; }
        public V79Item21 getItem() { return item; }
        public int getCount() { return count; }
        public V79Enchs21 getEnchantments() { return enchs; }
        public V79Patch21 getComponentsPatch() { return patch; }
    }
    public static final class V79Level21 {
        public final boolean isClientSide;
        public final V79Rk21 dim;
        public V79Level21(boolean client, String dim) { this.isClientSide = client; this.dim = new V79Rk21(dim); }
        public V79Rk21 dimension() { return dim; }
    }
    public static final class V79Ent21 {
        public final int id;
        public final V79Level21 level;
        public V79Stack21 mainHand;
        public boolean sneaking;
        public boolean creative;
        public V79Ent21(int id, V79Level21 level) { this.id = id; this.level = level; }
        public int getId() { return id; }
        public V79Level21 level() { return level; }
        public V79Stack21 getMainHandItem() { return mainHand; }
        public boolean isShiftKeyDown() { return sneaking; }
        public boolean isCreative() { return creative; }
    }
    public static final class V79Dmg21 {
        public final V79Ent21 ent;
        public V79Dmg21(V79Ent21 ent) { this.ent = ent; }
        public V79Ent21 getEntity() { return ent; }
    }
    public static final class V79ChunkPos21 {
        public final int x;
        public final int z;
        public V79ChunkPos21(int x, int z) { this.x = x; this.z = z; }
    }
    public static final class V79Chunk21 {
        public final V79ChunkPos21 pos;
        public final V79Level21 level;
        public V79Chunk21(int x, int z, V79Level21 level) { this.pos = new V79ChunkPos21(x, z); this.level = level; }
        public V79ChunkPos21 getPos() { return pos; }
        public V79Level21 getLevel() { return level; }
    }
    public enum V79Hand21 { MAIN_HAND, OFF_HAND }
    public static final class V79Dir21 {
        public final int d;
        public V79Dir21(int d) { this.d = d; }
        public int get3DDataValue() { return d; }
    }
    public static final class V79Uoc21 {
        public final V79Level21 lvl;
        public final V79Ent21 player;
        public final V46Pos21 pos;
        public final V79Dir21 face;
        public final V79Hand21 hand;
        public final V79Stack21 stack;
        public V79Uoc21(V79Level21 lvl, V79Ent21 player, V46Pos21 pos, V79Dir21 face, V79Hand21 hand, V79Stack21 stack) {
            this.lvl = lvl; this.player = player; this.pos = pos; this.face = face; this.hand = hand; this.stack = stack;
        }
        public V79Level21 getLevel() { return lvl; }
        public V79Ent21 getPlayer() { return player; }
        public V46Pos21 getClickedPos() { return pos; }
        public V79Dir21 getClickedFace() { return face; }
        public V79Hand21 getHand() { return hand; }
        public V79Stack21 getItemInHand() { return stack; }
    }
    public static final class V79Spgm21 {
        public final V79Level21 level;
        public final V79Ent21 player;
        public V79Spgm21(V79Level21 level, V79Ent21 player) { this.level = level; this.player = player; }
    }
    public static final class V79ItemReg21 {
        public static final V79ItemReg21 ITEM = new V79ItemReg21();
        public final Map<Object, V79Rl21> keys = new HashMap<Object, V79Rl21>();
        public V79Rl21 getKey(Object o) { return keys.get(o); }
    }
    public static final class V79Css21 {
        public final V79Ent21 ent;
        public V79Css21(V79Ent21 ent) { this.ent = ent; }
        public V79Ent21 getEntity() { return ent; }
    }
    public static final class V79CmdCtx21 {
        public final Object src;
        public V79CmdCtx21(Object src) { this.src = src; }
        public Object getSource() { return src; }
    }
    public static final class V79ParseResults {
        public final V79CmdCtx21 ctx;
        public V79ParseResults(Object src) { this.ctx = new V79CmdCtx21(src); }
        public V79CmdCtx21 getContext() { return ctx; }
    }

    private static void testCommandVetoCombatChunkUseOnAndCreative() throws Exception {
        List<MvEntry> es = new ArrayList<MvEntry>();
        es.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, iname(V79Level21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_LEVEL, iname(V79Level21.class)));
        es.add(rawClass("net/minecraft/resources/ResourceLocation", iname(V79Rl21.class)));
        es.add(rawClass("net/minecraft/resources/ResourceKey", iname(V79Rk21.class)));
        es.add(rawClass("net/minecraft/core/Holder", iname(V79Holder21.class)));
        es.add(rawClass("net/minecraft/world/item/enchantment/ItemEnchantments", iname(V79Enchs21.class)));
        es.add(rawClass("net/minecraft/world/item/Item", iname(V79Item21.class)));
        es.add(rawClass("net/minecraft/core/component/DataComponentPatch", iname(V79Patch21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_ITEM_STACK, iname(V79Stack21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, iname(V79ItemReg21.class)));
        es.add(rawClass("net/minecraft/core/Registry", iname(V79ItemReg21.class)));
        es.add(rawClass("net/minecraft/world/entity/Entity", iname(V79Ent21.class)));
        es.add(rawClass("net/minecraft/world/entity/LivingEntity", iname(V79Ent21.class)));
        es.add(rawClass("net/minecraft/world/entity/player/Player", iname(V79Ent21.class)));
        es.add(rawClass("net/minecraft/world/damagesource/DamageSource", iname(V79Dmg21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_CHUNK_POS, iname(V79ChunkPos21.class)));
        es.add(rawClass("net/minecraft/world/level/chunk/ChunkAccess", iname(V79Chunk21.class)));
        es.add(rawClass("net/minecraft/world/level/chunk/LevelChunk", iname(V79Chunk21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_BLOCK_POS, iname(V46Pos21.class)));
        es.add(rawClass("net/minecraft/core/Direction", iname(V79Dir21.class)));
        es.add(rawClass("net/minecraft/world/item/context/UseOnContext", iname(V79Uoc21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, iname(V79Spgm21.class)));
        es.add(rawClass("net/minecraft/commands/CommandSourceStack", iname(V79Css21.class)));
        es.add(rawField(Mc21PatchPlan.MOJANG_LEVEL, "isClientSide", "isClientSide", "Z"));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "dimension", "()Lnet/minecraft/resources/ResourceKey;", "dimension", "()" + ldesc(V79Rk21.class)));
        es.add(rawMethod("net/minecraft/resources/ResourceKey", "location", "()Lnet/minecraft/resources/ResourceLocation;", "location", "()" + ldesc(V79Rl21.class)));
        es.add(rawMethod("net/minecraft/core/Holder", "unwrapKey", "()Ljava/util/Optional;", "unwrapKey", "()Ljava/util/Optional;"));
        es.add(rawMethod("net/minecraft/world/item/enchantment/ItemEnchantments", "entrySet", "()Ljava/util/Set;", "entrySet", "()Ljava/util/Set;"));
        es.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "ITEM", "ITEM", ldesc(V79ItemReg21.class)));
        es.add(rawMethod("net/minecraft/core/Registry", "getKey", "(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;", "getKey", "(Ljava/lang/Object;)" + ldesc(V79Rl21.class)));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "isEmpty", "()Z", "isEmpty", "()Z"));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "getItem", "()Lnet/minecraft/world/item/Item;", "getItem", "()" + ldesc(V79Item21.class)));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "getCount", "()I", "getCount", "()I"));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "getEnchantments", "()Lnet/minecraft/world/item/enchantment/ItemEnchantments;", "getEnchantments", "()" + ldesc(V79Enchs21.class)));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "getComponentsPatch", "()Lnet/minecraft/core/component/DataComponentPatch;", "getComponentsPatch", "()" + ldesc(V79Patch21.class)));
        es.add(rawMethod("net/minecraft/core/component/DataComponentPatch", "isEmpty", "()Z", "isEmpty", "()Z"));
        es.add(rawMethod("net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I"));
        es.add(rawMethod("net/minecraft/world/entity/Entity", "level", "()Lnet/minecraft/world/level/Level;", "level", "()" + ldesc(V79Level21.class)));
        es.add(rawMethod("net/minecraft/world/entity/Entity", "isShiftKeyDown", "()Z", "isShiftKeyDown", "()Z"));
        es.add(rawMethod("net/minecraft/world/entity/LivingEntity", "getMainHandItem", "()Lnet/minecraft/world/item/ItemStack;", "getMainHandItem", "()" + ldesc(V79Stack21.class)));
        es.add(rawMethod("net/minecraft/world/entity/player/Player", "isCreative", "()Z", "isCreative", "()Z"));
        es.add(rawMethod("net/minecraft/world/damagesource/DamageSource", "getEntity", "()Lnet/minecraft/world/entity/Entity;", "getEntity", "()" + ldesc(V79Ent21.class)));
        es.add(rawMethod("net/minecraft/world/level/chunk/ChunkAccess", "getPos", "()Lnet/minecraft/world/level/ChunkPos;", "getPos", "()" + ldesc(V79ChunkPos21.class)));
        es.add(rawMethod("net/minecraft/world/level/chunk/LevelChunk", "getLevel", "()Lnet/minecraft/world/level/Level;", "getLevel", "()" + ldesc(V79Level21.class)));
        es.add(rawField(Mc21PatchPlan.MOJANG_CHUNK_POS, "x", "x", "I"));
        es.add(rawField(Mc21PatchPlan.MOJANG_CHUNK_POS, "z", "z", "I"));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_BLOCK_POS, "asLong", "()J", "asLong", "()J"));
        es.add(rawMethod("net/minecraft/core/Direction", "get3DDataValue", "()I", "get3DDataValue", "()I"));
        es.add(rawMethod("net/minecraft/world/item/context/UseOnContext", "getLevel", "()Lnet/minecraft/world/level/Level;", "getLevel", "()" + ldesc(V79Level21.class)));
        es.add(rawMethod("net/minecraft/world/item/context/UseOnContext", "getPlayer", "()Lnet/minecraft/world/entity/player/Player;", "getPlayer", "()" + ldesc(V79Ent21.class)));
        es.add(rawMethod("net/minecraft/world/item/context/UseOnContext", "getClickedPos", "()Lnet/minecraft/core/BlockPos;", "getClickedPos", "()" + ldesc(V46Pos21.class)));
        es.add(rawMethod("net/minecraft/world/item/context/UseOnContext", "getClickedFace", "()Lnet/minecraft/core/Direction;", "getClickedFace", "()" + ldesc(V79Dir21.class)));
        es.add(rawMethod("net/minecraft/world/item/context/UseOnContext", "getHand", "()Lnet/minecraft/world/InteractionHand;", "getHand", "()" + ldesc(V79Hand21.class)));
        es.add(rawMethod("net/minecraft/world/item/context/UseOnContext", "getItemInHand", "()Lnet/minecraft/world/item/ItemStack;", "getItemInHand", "()" + ldesc(V79Stack21.class)));
        es.add(rawField(Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "level", "level", ldesc(V79Level21.class)));
        es.add(rawField(Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "player", "player", ldesc(V79Ent21.class)));
        es.add(rawMethod("net/minecraft/commands/CommandSourceStack", "getEntity", "()Lnet/minecraft/world/entity/Entity;", "getEntity", "()" + ldesc(V79Ent21.class)));
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_21_1, es);

        Path tmp = Files.createTempDirectory("marrow-ad21-v79-");
        MarrowBridge.Dispatcher prevDisp = MarrowBridge.dispatcher;
        MarrowBridge.Hooks17 prevHooks17 = MarrowBridge.hooks17;
        long prevMask = MarrowBridge.activeHooksMask;
        try {
            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_COMMAND_EXEC | HostAbi.HOOK_COMBAT_DAMAGE | HostAbi.HOOK_ITEM_ACTION
                | HostAbi.HOOK_CHUNK_LOAD | HostAbi.HOOK_CHUNK_UNLOAD | HostAbi.HOOK_BLOCK_BREAK;
            final AtomicInteger cmdCancel = new AtomicInteger();
            final AtomicInteger combatCalls = new AtomicInteger();
            final AtomicInteger chunkCalls = new AtomicInteger();
            final long[] combatSeen = new long[3];
            final int[] combatFlags = new int[1];
            final long[] useOnPos = new long[1];
            final int[] useOnFace = new int[1];
            final int[] useOnFlags = new int[1];
            final int[] useOnMeta = new int[1];
            b.onDispatch = new MockBackend.DispatchCallback() {
                @Override public int onDispatch(OffHeapRegion frame, long hookBit) {
                    if (hookBit == HostAbi.HOOK_COMMAND_EXEC) {
                        return cmdCancel.get();
                    }
                    if (hookBit == HostAbi.HOOK_COMBAT_DAMAGE) {
                        combatCalls.incrementAndGet();
                        combatSeen[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_ACTOR);
                        combatSeen[1] = frame.getLong(HostAbi.HF_COMBAT_LOOT_TARGET);
                        combatSeen[2] = frame.getLong(HostAbi.HF_COMBAT_LOOT_HASH);
                        combatFlags[0] = frame.getByte(HostAbi.HF_COMBAT_LOOT_FLAGS) & 0xFF;
                        return HostAbi.OUT_CANCEL_EVENT;
                    }
                    if (hookBit == HostAbi.HOOK_ITEM_ACTION) {
                        useOnPos[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                        useOnFace[0] = frame.getInt(HostAbi.HF_CLICKED_FACE);
                        useOnFlags[0] = frame.getInt(HostAbi.HF_INTERACT_FLAGS);
                        useOnMeta[0] = frame.getInt(HostAbi.HF_HELD_STACK + 12L);
                    }
                    if (hookBit == HostAbi.HOOK_CHUNK_LOAD || hookBit == HostAbi.HOOK_CHUNK_UNLOAD) {
                        chunkCalls.incrementAndGet();
                    }
                    return 0;
                }
            };
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("rt"), HostAbi.MC_1_21_1, true, false, false,
                256L, 1024L, 1024L, new HostDiagRing());
            try {
                rt.loadMappings(mv);
                rt.init(0L);
                MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
                ad.install();
                try {
                    V79Level21 srvLvl = new V79Level21(false, "minecraft:the_nether");
                    V79Level21 cliLvl = new V79Level21(true, "minecraft:overworld");
                    V79Ent21 attacker = new V79Ent21(101, srvLvl);
                    V79Ent21 victim = new V79Ent21(202, srvLvl);
                    V79Ent21 cliVictim = new V79Ent21(203, cliLvl);
                    V79Item21 item = new V79Item21();
                    V79ItemReg21.ITEM.keys.put(item, new V79Rl21("ember:greatsword"));
                    V79Patch21 patch = new V79Patch21(false);
                    V79Stack21 stack = new V79Stack21(item, 1, patch);
                    stack.enchs.map.put(new V79Holder21("minecraft:sharpness"), Integer.valueOf(5));
                    stack.enchs.map.put(new V79Holder21("ember:scorching"), Integer.valueOf(2));
                    attacker.mainHand = stack;

                    // 1. onCommandExecVeto
                    cmdCancel.set(HostAbi.OUT_CANCEL_EVENT);
                    check(ad.onCommandExecVeto(new V79ParseResults(new V79Css21(attacker)), "/ember color #38BDF8"),
                        "v79-21: onCommandExecVeto true on veto");
                    cmdCancel.set(0);
                    check(!ad.onCommandExecVeto(new V79ParseResults(new V79Css21(attacker)), "/nope"),
                        "v79-21: onCommandExecVeto false without veto");

                    // 2. onCombatDamage
                    check(!ad.onCombatDamage(null, new V79Dmg21(attacker), 4.0f), "v79-21: null victim -> false");
                    check(!ad.onCombatDamage(cliVictim, new V79Dmg21(attacker), 4.0f), "v79-21: client level -> false");
                    check(!ad.onCombatDamageServer(victim, cliLvl, new V79Dmg21(attacker), 4.0f),
                        "v79-21: client serverLevel arg -> false");
                    checkEq(0, combatCalls.get(), "v79-21: skipped null/client combat");
                    check(ad.onCombatDamage(victim, new V79Dmg21(attacker), 8.0f), "v79-21: server combat veto -> true");
                    checkEq(101L, combatSeen[0], "v79-21: attackerId == 101");
                    checkEq(202L, combatSeen[1], "v79-21: victimId == 202");
                    checkEq(Xxh64.hash("ember:greatsword"), combatSeen[2], "v79-21: weaponHash matches");
                    checkEq(2, combatFlags[0], "v79-21: custom enchant level 2 extracted (ignoring vanilla)");

                    // 3. Fallback FogBridgeHooks.onChunkLoad/Unload pushes EventRecord with (cx, cz, dim)
                    while (rt.rings().serverEvent.tryPop() != null) {
                        // drain prior events
                    }
                    chunkCalls.set(0);
                    MarrowBridge.hooks17.onChunkLoad(new V79Chunk21(-3, 7, srvLvl));
                    byte[] cEv = rt.rings().serverEvent.tryPop();
                    check(cEv != null, "v79-21: fallback onChunkLoad pushed EventRecord");
                    checkEq(HostAbi.EV_CHUNK_LOAD, (cEv[0] & 0xFF) | ((cEv[1] & 0xFF) << 8), "v79-21: EV_CHUNK_LOAD");
                    checkEq(-3, Xxh64.le32(cEv, 4), "v79-21: chunk cx == -3");
                    checkEq(7, Xxh64.le32(cEv, 8), "v79-21: chunk cz == 7");
                    checkEq(-1, Xxh64.le32(cEv, 12), "v79-21: chunk dim == -1 (nether)");
                    checkEq(1, chunkCalls.get(), "v79-21: HOOK_CHUNK_LOAD dispatched");

                    // 4. Full serverEvent ring skips HOOK_CHUNK_LOAD/UNLOAD dispatch
                    byte[] filler = new byte[16];
                    while (rt.rings().serverEvent.tryPush(filler, 0, filler.length)) {
                        // fill ring completely
                    }
                    ad.onChunkEvent(HostAbi.EV_CHUNK_UNLOAD, srvLvl, new V79ChunkPos21(4, 5), HostAbi.MC_1_21_1);
                    checkEq(1, chunkCalls.get(), "v79-21: ring-full skipped HOOK_CHUNK_UNLOAD dispatch");
                    while (rt.rings().serverEvent.tryPop() != null) {
                        // drain filler
                    }

                    // 5. UseOnTargetListener writes pos64/face/interactFlags right before HOOK_ITEM_ACTION
                    attacker.sneaking = true;
                    long expectedPos = ProxyItemFactory.UseOnTarget.packPos64(-8, 72, 19);
                    V79Uoc21 uoc = new V79Uoc21(srvLvl, attacker, new V46Pos21(expectedPos),
                        new V79Dir21(5), V79Hand21.OFF_HAND, stack);
                    ProxyItemFactory.dispatchItemUseOn(0, uoc, HostAbi.MC_1_21_1, Object.class);
                    checkEq(expectedPos, useOnPos[0], "v79-21: useOn pos64 written");
                    checkEq(5, useOnFace[0], "v79-21: useOn face == 5");
                    checkEq(3, useOnFlags[0], "v79-21: useOn flags == sneaking|offhand (3)");
                    check(useOnMeta[0] != ComponentInternBridge.META_ID_EMPTY, "v79-21: non-empty patch interned to meta_id");
                    V79Stack21 emptyPatchStack = new V79Stack21(item, 1, new V79Patch21(true));
                    V79Uoc21 uocEmpty = new V79Uoc21(srvLvl, attacker, new V46Pos21(expectedPos),
                        new V79Dir21(5), V79Hand21.MAIN_HAND, emptyPatchStack);
                    ProxyItemFactory.dispatchItemUseOn(0, uocEmpty, HostAbi.MC_1_21_1, Object.class);
                    checkEq(ComponentInternBridge.META_ID_EMPTY, useOnMeta[0], "v79-21: empty patch yields META_ID_EMPTY");

                    // 6. EV_BLOCK_BREAK creative flag
                    attacker.creative = true;
                    ad.onBlockEvent(HostAbi.EV_BLOCK_BREAK, new V79Spgm21(srvLvl, attacker),
                        new V46Pos21(WorldEventGate.packBlockPos(1, 64, 1)), null, null, HostAbi.MC_1_21_1);
                    byte[] brk = rt.rings().serverEvent.tryPop();
                    check(brk != null, "v79-21: EV_BLOCK_BREAK emitted");
                    int brkMods = (brk[2] & 0xFF) | ((brk[3] & 0xFF) << 8);
                    checkEq(HostCoreRuntime.EV_MOD_CREATIVE, brkMods & HostCoreRuntime.EV_MOD_CREATIVE,
                        "v79-21: creative break sets EV_MOD_CREATIVE (32)");
                    checkEq(WorldEventGate.EV_FLAG_CREATIVE,
                        rt.hostFrame().getInt(HostAbi.HF_INTERACT_FLAGS) & WorldEventGate.EV_FLAG_CREATIVE,
                        "v79-21: creative break sets HF_INTERACT_FLAGS creative bit (4)");

                    // 7. Uninstall clears UseOnTargetListener
                    ad.uninstall();
                    long sentinel = ProxyItemFactory.UseOnTarget.packPos64(2, 3, 4);
                    rt.hostFrame().putLong(HostAbi.HF_COMBAT_LOOT_POS64, sentinel);
                    ProxyItemFactory.dispatchItemUseOn(0, uoc, HostAbi.MC_1_21_1, Object.class);
                    checkEq(sentinel, rt.hostFrame().getLong(HostAbi.HF_COMBAT_LOOT_POS64),
                        "v79-21: uninstall cleared UseOnTargetListener");
                } finally {
                    ad.uninstall();
                }
            } finally {
                rt.shutdown();
            }
        } finally {
            V79ItemReg21.ITEM.keys.clear();
            ProxyItemFactory.setUseOnTargetListener(null);
            MarrowBridge.dispatcher = prevDisp;
            MarrowBridge.hooks17 = prevHooks17;
            MarrowBridge.activeHooksMask = prevMask;
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class V95GoalSelector21 { public void tick() {} }
    public static final class V95Level21 { public boolean isClientSide = false; }

    private static void testVesselWireupHeldMetaAndCommittedBreak21() throws Exception {
        VesselSuite suite = VesselSuite.getInstance();
        suite.resetForTest();
        Path tmp = Files.createTempDirectory("marrow-v95-21-");
        try {
            List<MvEntry> es = new ArrayList<MvEntry>();
            es.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, iname(V95Level21.class)));
            es.add(rawClass(Mc21PatchPlan.MOJANG_BLOCK_POS, iname(V46Pos21.class)));
            es.add(rawClass(VesselLiveReaders.CLS_GOAL_SELECTOR, iname(V95GoalSelector21.class)));
            es.add(rawMethod(VesselLiveReaders.CLS_GOAL_SELECTOR, "tick", "()V", "tick", "()V"));
            es.add(rawField(Mc21PatchPlan.MOJANG_LEVEL, "isClientSide", "isClientSide", "Z"));
            es.add(rawMethod(Mc21PatchPlan.MOJANG_BLOCK_POS, "asLong", "()J", "asLong", "()J"));
            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_BLOCK_BREAK;
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp, HostAbi.MC_1_21_1, true, false, false);
            try {
                rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, es));
                rt.init(0L);
                MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
                ad.install();
                try {
                    HostCoreRuntime.HeldStackMetaResolver res = rt.heldStackMetaResolver();
                    check(res != null, "v95-21: HeldStackMetaResolver installed");
                    checkEq(0, res.resolveStackMetaId(null), "v95-21: null stack meta_id == 0");
                    checkEq(0, res.resolveStackMetaId(McComponentSerializers.ModernStack.empty(1L, 0)),
                        "v95-21: empty ModernStack meta_id == 0");
                    Map<String, java.util.Optional<Object>> patch = new LinkedHashMap<String, java.util.Optional<Object>>();
                    patch.put(ComponentInternBridge.KEY_DAMAGE, java.util.Optional.<Object>of(Integer.valueOf(12)));
                    check(res.resolveStackMetaId(McComponentSerializers.ModernStack.ofEntries(1L, 1, patch)) != 0,
                        "v95-21: non-empty ModernStack resolves non-zero meta_id");

                    // VesselLiveReaders attaches serverTickKeyReader via GoalSelector; HudGl/BatchSink fail closed.
                    ad.onInit(new V95Level21(), HostAbi.MC_1_21_1);
                    check(suite.serverTickKeyReader() != null, "v95-21: VesselLiveReaders attached serverTickKeyReader");
                    check(suite.hudGl() == null, "v95-21: HudGl fails closed without LWJGL");
                    check(suite.immediateBatchSink() == null, "v95-21: BatchSink fails closed without LWJGL");
                    check(suite.sectionCompileDelegate() == null,
                        "v95-21: unbound VesselSectionCompileDelegate does not occupy sectionCompileDelegate");
                    check(suite.hotLoopGateDelegate() == null,
                        "v95-21: unbound VesselSectionCompileDelegate does not occupy hotLoopGateDelegate");

                    // onBlockBreak outside enterPlayerDestroy (/setblock) sets EV_FLAG_COMMITTED.
                    V95Level21 lvl = new V95Level21();
                    ad.onBlockBreak(1, new Object(), lvl, new V46Pos21(WorldEventGate.packBlockPos(10, 64, 20)), false, HostAbi.MC_1_21_1);
                    byte[] ev = rt.rings().serverEvent.tryPop();
                    check(ev != null, "v95-21: onBlockBreak emitted EV_BLOCK_BREAK");
                    int mods = (ev[2] & 0xFF) | ((ev[3] & 0xFF) << 8);
                    checkEq(HostCoreRuntime.EV_MOD_COMMITTED, mods & HostCoreRuntime.EV_MOD_COMMITTED,
                        "v95-21: onBlockBreak sets EV_MOD_COMMITTED");
                    checkEq(WorldEventGate.EV_FLAG_COMMITTED,
                        rt.hostFrame().getInt(HostAbi.HF_INTERACT_FLAGS) & WorldEventGate.EV_FLAG_COMMITTED,
                        "v95-21: onBlockBreak sets EV_FLAG_COMMITTED");

                    // Cancellable pre-break does NOT set EV_FLAG_COMMITTED.
                    ad.onBlockEvent(HostAbi.EV_BLOCK_BREAK, null,
                        new V46Pos21(WorldEventGate.packBlockPos(11, 64, 20)), null, null, HostAbi.MC_1_21_1);
                    ad.onWorldUnload();
                    MinecraftAdapter21.onModelApplyTail(null, null);
                    check(rt.vesselMmdl2RegionForTest() == null, "v95-21: null modelManager MMDL2 fails closed");

                    ad.uninstall();
                    check(suite.serverTickKeyReader() == null, "v95-21: uninstall clears serverTickKeyReader");
                    check(rt.heldStackMetaResolver() == null, "v95-21: uninstall clears HeldStackMetaResolver");
                } finally {
                    ad.uninstall();
                }
            } finally {
                rt.shutdown();
            }
        } finally {
            suite.resetForTest();
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class WireMat21 {
        private final float[] vals;
        public WireMat21() { this.vals = new float[16]; }
        public WireMat21(float diag) {
            this.vals = new float[16];
            this.vals[0] = diag; this.vals[5] = diag; this.vals[10] = diag; this.vals[15] = 1.0f;
        }
        public float[] get(float[] dst) {
            System.arraycopy(vals, 0, dst, 0, 16);
            return dst;
        }
    }
    public static final class WireEnt21 {
        public final int id;
        public boolean discarded;
        public double x;
        public double y;
        public double z;
        public float yRot;
        public float xRot;
        public WireEnt21(int id) { this.id = id; }
        public int getId() { return id; }
        public void moveTo(double nx, double ny, double nz, float yaw, float pitch) {
            x = nx; y = ny; z = nz; yRot = yaw; xRot = pitch;
        }
        public void setPos(double nx, double ny, double nz) { x = nx; y = ny; z = nz; }
        public float getYRot() { return yRot; }
        public float getXRot() { return xRot; }
        public void discard() { discarded = true; }
    }
    public static final class WireEntType21 {
        private int nextId = 100;
        public final List<WireEnt21> created = new ArrayList<WireEnt21>();
        public WireEnt21 create(WireLevel21 level) {
            WireEnt21 e = new WireEnt21(nextId++);
            created.add(e);
            return e;
        }
    }
    public static final class WireLevel21 {
        public final Map<Integer, WireEnt21> byId = new HashMap<Integer, WireEnt21>();
        public final List<String> forced = new ArrayList<String>();
        public boolean isClientSide;
        public boolean addFreshEntity(WireEnt21 e) {
            byId.put(Integer.valueOf(e.id), e);
            return true;
        }
        public WireEnt21 getEntity(int id) { return byId.get(Integer.valueOf(id)); }
        public boolean setChunkForced(int cx, int cz, boolean force) {
            forced.add(cx + "," + cz + "=" + force);
            return true;
        }
    }
    public static final class WireSrv21 {
        public final WireLevel21 overworld;
        public WireSrv21(WireLevel21 ow) { this.overworld = ow; }
        public WireLevel21 overworld() { return overworld; }
        public Iterable<WireLevel21> getAllLevels() { return Collections.singletonList(overworld); }
    }
    public static final class WireKey21 {
        public static int resetCalls;
        public static final Map<String, Integer> CATEGORY_SORT_ORDER = new LinkedHashMap<String, Integer>();
        private final String name;
        public WireKey21(String name, int keyCode, String category) { this.name = name; }
        public String getName() { return name; }
        public static void resetMapping() { resetCalls++; }
    }
    public static final class WireOpts21 {
        public WireKey21[] keyMappings = new WireKey21[0];
    }
    public interface WireNetPkt21 {}
    public static final class WireNetRl21 {
        public final String ns;
        public final String path;
        private WireNetRl21(String ns, String path) { this.ns = ns; this.path = path; }
        public static WireNetRl21 fromNamespaceAndPath(String ns, String path) { return new WireNetRl21(ns, path); }
        public String getNamespace() { return ns; }
        public String getPath() { return path; }
        @Override public String toString() { return ns + ":" + path; }
        @Override public boolean equals(Object o) { return o instanceof WireNetRl21 && toString().equals(o.toString()); }
        @Override public int hashCode() { return toString().hashCode(); }
    }
    public static final class WireNetType21 {
        private final WireNetRl21 id;
        public WireNetType21(WireNetRl21 id) { this.id = id; }
        public WireNetRl21 id() { return id; }
    }
    public interface WireNetPayload21 {
        WireNetType21 type();
    }
    public interface WireNetCodec21 {
        Object decode(Object buf);
        void encode(Object buf, Object val);
    }
    public static class WireNetBuf21 {
        private byte[] buf = new byte[0];
        public int readableBytes() { return buf.length; }
        public WireNetBuf21 readBytes(byte[] dst) { System.arraycopy(buf, 0, dst, 0, dst.length); return this; }
        public WireNetBuf21 writeBytes(byte[] src) { buf = src.clone(); return this; }
    }
    public static final class WireNetCb21 implements WireNetPkt21 {
        private final WireNetPayload21 p;
        public WireNetCb21(WireNetPayload21 p) { this.p = p; }
        public WireNetPayload21 payload() { return p; }
    }
    public static final class WireNetSb21 implements WireNetPkt21 {
        private final WireNetPayload21 p;
        public WireNetSb21(WireNetPayload21 p) { this.p = p; }
        public WireNetPayload21 payload() { return p; }
    }
    public static final class WireNetConn21 {
        public final List<WireNetPkt21> sent = new ArrayList<WireNetPkt21>();
        public void send(WireNetPkt21 pkt) { sent.add(pkt); }
    }
    public static final class WireNetPlayer21 {
        private final int id;
        public final WireNetConn21 connection = new WireNetConn21();
        public WireNetPlayer21(int id) { this.id = id; }
        public int getId() { return id; }
    }
    public static final class WireMc21 {
        public WireOpts21 options;
        public WireNetConn21 conn;
        public Object singleplayer;
        public WireMc21(WireOpts21 opts) { this.options = opts; }
        public WireNetConn21 getConnection() { return conn; }
        public Object getSingleplayerServer() { return singleplayer; }
    }

    private static byte[] buildWireMcntKeybind21(String id, String cat, int glfwKey) {
        byte[] ib = id.getBytes(StandardCharsets.UTF_8);
        byte[] cb = cat.getBytes(StandardCharsets.UTF_8);
        int tblOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int poolOff = tblOff + HostKeybindBridge.STRIDE_KEYBIND;
        int total = poolOff + ib.length + cb.length;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, ib.length + cb.length);
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + HostKeybindBridge.TBL_KEYBIND * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, tblOff);
        Xxh64.putLe32(raw, dirBase + 4, 1);
        Xxh64.putLe32(raw, dirBase + 8, HostKeybindBridge.STRIDE_KEYBIND);
        System.arraycopy(ib, 0, raw, poolOff, ib.length);
        System.arraycopy(cb, 0, raw, poolOff + ib.length, cb.length);
        HostCoreRuntime.putLe64(raw, tblOff, Xxh64.hash(id));
        Xxh64.putLe32(raw, tblOff + 8, 0);
        Xxh64.putLe32(raw, tblOff + 12, ib.length);
        Xxh64.putLe32(raw, tblOff + 16, ib.length);
        Xxh64.putLe32(raw, tblOff + 20, cb.length);
        raw[tblOff + 24] = (byte) (glfwKey & 0xFF);
        raw[tblOff + 25] = (byte) ((glfwKey >>> 8) & 0xFF);
        return raw;
    }

    private static List<MvEntry> buildWire21Entries(boolean includeNet) {
        List<MvEntry> e = new ArrayList<MvEntry>();
        String cMc = iname(WireMc21.class);
        String cOpt = iname(WireOpts21.class);
        String cKb = iname(WireKey21.class);
        String cSrv = iname(WireSrv21.class);
        String cLvl = iname(WireLevel21.class);
        String cEnt = iname(WireEnt21.class);
        String cEt = iname(WireEntType21.class);
        String cPl = iname(WireNetPlayer21.class);
        String cConn = iname(WireNetConn21.class);
        e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, cMc));
        e.add(rawClass("net/minecraft/client/Options", cOpt));
        e.add(rawClass("net/minecraft/client/KeyMapping", cKb));
        e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, cSrv));
        e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, cLvl));
        e.add(rawClass("net/minecraft/server/level/ServerLevel", cLvl));
        e.add(rawClass("net/minecraft/world/entity/Entity", cEnt));
        e.add(rawClass("net/minecraft/world/entity/EntityType", cEt));
        e.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_PLAYER, cPl));
        e.add(rawClass("net/minecraft/client/multiplayer/ClientPacketListener", cConn));
        e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "options", "options", ldesc(WireOpts21.class)));
        e.add(rawField("net/minecraft/client/Options", "keyMappings", "keyMappings", "[L" + cKb + ";"));
        e.add(rawField("net/minecraft/client/KeyMapping", "CATEGORY_SORT_ORDER", "CATEGORY_SORT_ORDER", "Ljava/util/Map;"));
        e.add(rawField(Mc21PatchPlan.MOJANG_SERVER_PLAYER, "connection", "connection", ldesc(WireNetConn21.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getConnection",
            "()Lnet/minecraft/client/multiplayer/ClientPacketListener;", "getConnection", "()" + ldesc(WireNetConn21.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getSingleplayerServer",
            "()Lnet/minecraft/client/server/IntegratedServer;", "getSingleplayerServer", "()Ljava/lang/Object;"));
        e.add(rawMethod("net/minecraft/client/KeyMapping", "getName", "()Ljava/lang/String;", "getName", "()Ljava/lang/String;"));
        e.add(rawMethod("net/minecraft/client/KeyMapping", "resetMapping", "()V", "resetMapping", "()V"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "overworld",
            "()Lnet/minecraft/server/level/ServerLevel;", "overworld", "()" + ldesc(WireLevel21.class)));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT_SERVER, "getAllLevels",
            "()Ljava/lang/Iterable;", "getAllLevels", "()Ljava/lang/Iterable;"));
        e.add(rawMethod("net/minecraft/server/level/ServerLevel", "addFreshEntity",
            "(Lnet/minecraft/world/entity/Entity;)Z", "addFreshEntity", "(" + ldesc(WireEnt21.class) + ")Z"));
        e.add(rawMethod("net/minecraft/server/level/ServerLevel", "getEntity",
            "(I)Lnet/minecraft/world/entity/Entity;", "getEntity", "(I)" + ldesc(WireEnt21.class)));
        e.add(rawMethod("net/minecraft/server/level/ServerLevel", "setChunkForced", "(IIZ)Z", "setChunkForced", "(IIZ)Z"));
        e.add(rawMethod("net/minecraft/world/entity/EntityType", "create",
            "(Lnet/minecraft/world/level/Level;)Lnet/minecraft/world/entity/Entity;",
            "create", "(" + ldesc(WireLevel21.class) + ")" + ldesc(WireEnt21.class)));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "moveTo", "(DDDFF)V", "moveTo", "(DDDFF)V"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "setPos", "(DDD)V", "setPos", "(DDD)V"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "getYRot", "()F", "getYRot", "()F"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "getXRot", "()F", "getXRot", "()F"));
        e.add(rawMethod("net/minecraft/world/entity/Entity", "discard", "()V", "discard", "()V"));
        if (includeNet) {
            String cRl = iname(WireNetRl21.class);
            String cTyp = iname(WireNetType21.class);
            String cPay = iname(WireNetPayload21.class);
            String cCod = iname(WireNetCodec21.class);
            String cBuf = iname(WireNetBuf21.class);
            String cPkt = iname(WireNetPkt21.class);
            String cCb = iname(WireNetCb21.class);
            String cSb = iname(WireNetSb21.class);
            String mRl = "net/minecraft/resources/ResourceLocation";
            String mPay = "net/minecraft/network/protocol/common/custom/CustomPacketPayload";
            String mTyp = mPay + "$Type";
            String mCod = "net/minecraft/network/codec/StreamCodec";
            String mBuf = "net/minecraft/network/FriendlyByteBuf";
            String mPkt = "net/minecraft/network/protocol/Packet";
            String mCb = "net/minecraft/network/protocol/common/ClientboundCustomPayloadPacket";
            String mSb = "net/minecraft/network/protocol/common/ServerboundCustomPayloadPacket";
            String mSc = "net/minecraft/server/network/ServerCommonPacketListenerImpl";
            String mCc = "net/minecraft/client/multiplayer/ClientCommonPacketListenerImpl";
            e.add(rawClass(mRl, cRl));
            e.add(rawClass(mPay, cPay));
            e.add(rawClass(mTyp, cTyp));
            e.add(rawClass(mCod, cCod));
            e.add(rawClass(mBuf, cBuf));
            e.add(rawClass(mPkt, cPkt));
            e.add(rawClass(mCb, cCb));
            e.add(rawClass(mSb, cSb));
            e.add(rawClass(mSc, cConn));
            e.add(rawClass(mCc, cConn));
            e.add(rawMethod(mRl, "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)L" + mRl + ";",
                "fromNamespaceAndPath", "(Ljava/lang/String;Ljava/lang/String;)L" + cRl + ";"));
            e.add(rawMethod(mRl, "getNamespace", "()Ljava/lang/String;", "getNamespace", "()Ljava/lang/String;"));
            e.add(rawMethod(mRl, "getPath", "()Ljava/lang/String;", "getPath", "()Ljava/lang/String;"));
            e.add(rawMethod(mPay, "type", "()L" + mTyp + ";", "type", "()L" + cTyp + ";"));
            e.add(rawMethod(mTyp, "<init>", "(L" + mRl + ";)V", "<init>", "(L" + cRl + ";)V"));
            e.add(rawMethod(mTyp, "id", "()L" + mRl + ";", "id", "()L" + cRl + ";"));
            e.add(rawMethod(mCb, "<init>", "(L" + mPay + ";)V", "<init>", "(L" + cPay + ";)V"));
            e.add(rawMethod(mCb, "payload", "()L" + mPay + ";", "payload", "()L" + cPay + ";"));
            e.add(rawMethod(mSb, "<init>", "(L" + mPay + ";)V", "<init>", "(L" + cPay + ";)V"));
            e.add(rawMethod(mSb, "payload", "()L" + mPay + ";", "payload", "()L" + cPay + ";"));
            e.add(rawMethod(mBuf, "readBytes", "([B)L" + mBuf + ";", "readBytes", "([B)L" + cBuf + ";"));
            e.add(rawMethod(mBuf, "writeBytes", "([B)L" + mBuf + ";", "writeBytes", "([B)L" + cBuf + ";"));
            e.add(rawMethod(mSc, "send", "(L" + mPkt + ";)V", "send", "(L" + cPkt + ";)V"));
            e.add(rawMethod(mCc, "send", "(L" + mPkt + ";)V", "send", "(L" + cPkt + ";)V"));
        }
        return e;
    }

    private static void testShadowMatrixGuardEntityChunkKeybindAndNetBridge21() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-wire-21-");
        WireKey21.resetCalls = 0;
        WireKey21.CATEGORY_SORT_ORDER.clear();
        try {
            // 1. Shadow matrix guard: onBeforeTerrainDraw returns before syncWorldMatrices when gb.isInShadowPass().
            HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmp.resolve("main"), HostAbi.MC_1_21_1, true, false, false);
            rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, buildWire21Entries(false)));
            rt.loadContentDefs(buildWireMcntKeybind21("jei:show_recipes", "JEI", 82));
            rt.init(0L);
            V9ShadowGl gl = new V9ShadowGl();
            rt.setGbufferGlCallbacksForTest(gl);
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            ad.install();
            try {
                int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 11;
                rt.setGbufferShaderPrograms(true, progs, 0, 77, 1024, 0, 0, 0);
                MarrowBridge.GbufferListener gbListener = MarrowBridge.gbufferListener;
                check(gbListener != null, "21 GbufferListener installed when shaders enabled");
                WireMat21 playerMv = new WireMat21(2.0f);
                WireMat21 playerProj = new WireMat21(3.0f);
                gbListener.onShadowPass121(new Object(), "solid", 0, 0, 0, playerMv, playerProj);
                checkEq(2.0f, rt.hostFrame().getFloat(HostAbi.HF_GBUFFER_MV), "21 player MV synced outside shadow pass");
                checkEq(3.0f, rt.hostFrame().getFloat(HostAbi.HF_GBUFFER_PROJ), "21 player PROJ synced outside shadow pass");

                ShaderGbufferBridge gb = rt.shaderGbufferBridge();
                check(gb.beginShadowPass(), "21 beginShadowPass entered");
                try {
                    WireMat21 shadowMv = new WireMat21(99.0f);
                    WireMat21 shadowProj = new WireMat21(88.0f);
                    gbListener.onShadowPass121(new Object(), "solid", 0, 0, 0, shadowMv, shadowProj);
                    checkEq(2.0f, rt.hostFrame().getFloat(HostAbi.HF_GBUFFER_MV),
                        "21 onBeforeTerrainDraw does not overwrite player MV during shadow pass");
                    checkEq(3.0f, rt.hostFrame().getFloat(HostAbi.HF_GBUFFER_PROJ),
                        "21 onBeforeTerrainDraw does not overwrite player PROJ during shadow pass");
                    check(!ad.onTerrainDraw(new Object(), "solid", 0, 0, 0, shadowMv, shadowProj, HostAbi.MC_1_21_1),
                        "21 onTerrainDraw returns false during shadow pass");
                    checkEq(2.0f, rt.hostFrame().getFloat(HostAbi.HF_GBUFFER_MV),
                        "21 onTerrainDraw does not overwrite player MV during shadow pass");
                } finally {
                    gb.endShadowPass();
                }

                // 2. Opcodes 16/17/18/37 routing, flushPendingChunkForces on tick, and onWorldUnload cleanup.
                WireLevel21 lvl = new WireLevel21();
                WireSrv21 srv = new WireSrv21(lvl);
                WireEntType21 et = new WireEntType21();
                ad.setServer(srv);
                ad.registerCustomEntityType(7, et);

                WireEntType21 et0 = new WireEntType21();
                ad.registerCustomEntityType(0, et0);
                byte[] spZeroWire = HostWorldActions.EntitySpawnCommand.encode(0, 0, 10.0, 65.0, -5.0, 999L);
                check(!ad.onServerCommand(HostAbi.CMD_ENTITY_SPAWN, 0, spZeroWire, 0, spZeroWire.length),
                    "21 CMD_ENTITY_SPAWN rejects reserved wire defId=0");
                checkEq(0, et0.created.size(), "21 wire defId=0 did not invoke rawDefId=0");
                byte[] spRaw0 = HostWorldActions.EntitySpawnCommand.encode(1, 0, 3.0, 65.0, 3.0, 1000L);
                check(ad.onServerCommand(HostAbi.CMD_ENTITY_SPAWN, 0, spRaw0, 0, spRaw0.length),
                    "21 CMD_ENTITY_SPAWN wire defId=1 routes to rawDefId=0");
                checkEq(1, et0.created.size(), "21 rawDefId=0 spawned via wire defId=1");

                long genId1 = (1L << 32) | 42L;
                byte[] sp1 = HostWorldActions.EntitySpawnCommand.encode(8, 0, 10.0, 65.0, -5.0, genId1);
                check(ad.onServerCommand(HostAbi.CMD_ENTITY_SPAWN, 0, sp1, 0, sp1.length), "21 CMD_ENTITY_SPAWN routed");
                checkEq(1, et.created.size(), "21 EntityType.create called once");
                WireEnt21 e1 = et.created.get(0);
                check(e1.x == 10.0 && e1.y == 65.0 && e1.z == -5.0, "21 spawned entity positioned");

                byte[] sync1 = HostWorldActions.EntitySyncCommand.encode(
                    e1.id, HostWorldActions.ENTITY_SYNC_DIRTY_POS | HostWorldActions.ENTITY_SYNC_DIRTY_ROT,
                    20.0, 70.0, 5.0, 0f, 0f, 0f, 90.0f, 15.0f);
                check(ad.onServerCommand(HostAbi.CMD_ENTITY_SYNC, 0, sync1, 0, sync1.length), "21 CMD_ENTITY_SYNC routed");
                check(e1.x == 20.0 && e1.y == 70.0 && e1.z == 5.0, "21 entity sync updated position");

                byte[] dsp1 = HostWorldActions.EntityDespawnCommand.encode(genId1);
                check(ad.onServerCommand(HostAbi.CMD_ENTITY_DESPAWN, 0, dsp1, 0, dsp1.length), "21 CMD_ENTITY_DESPAWN routed");
                check(e1.discarded, "21 entity discarded");

                byte[] cf1 = HostWorldActions.ChunkForceCommand.encode(0, 4, -7, true);
                check(ad.onServerCommand(HostAbi.CMD_CHUNK_FORCE, 0, cf1, 0, cf1.length), "21 CMD_CHUNK_FORCE enqueued");
                checkEq(1, ad.worldActions().pendingChunkForceCount(), "21 pendingChunkForceCount == 1 before tick");
                ad.onServerTick(srv);
                checkEq(0, ad.worldActions().pendingChunkForceCount(), "21 onServerTick flushed chunk forces");
                checkEq(1, lvl.forced.size(), "21 setChunkForced invoked once");
                checkEq("4,-7=true", lvl.forced.get(0), "21 setChunkForced args match");

                long genId2 = (2L << 32) | 43L;
                byte[] sp2 = HostWorldActions.EntitySpawnCommand.encode(8, 0, 1.0, 64.0, 1.0, genId2);
                check(ad.onServerCommand(HostAbi.CMD_ENTITY_SPAWN, 0, sp2, 0, sp2.length), "21 second spawn");
                byte[] cf2 = HostWorldActions.ChunkForceCommand.encode(0, 9, 9, true);
                check(ad.onServerCommand(HostAbi.CMD_CHUNK_FORCE, 0, cf2, 0, cf2.length), "21 second chunk force enqueued");
                ad.onWorldUnload();
                checkEq(0, ad.worldActions().pendingChunkForceCount(), "21 onWorldUnload clears pending chunk forces");
                byte[] dsp2 = HostWorldActions.EntityDespawnCommand.encode(genId2);
                check(!ad.onServerCommand(HostAbi.CMD_ENTITY_DESPAWN, 0, dsp2, 0, dsp2.length),
                    "21 onWorldUnload clears tracked generational entity ids");

                // 3. HostKeybindBridge once-per-Options registration.
                WireOpts21 o1 = new WireOpts21();
                WireMc21 mc = new WireMc21(o1);
                ad.onInit(mc, HostAbi.MC_1_21_1);
                checkEq(1, o1.keyMappings.length, "21 registers 1 keybind on onInit");
                checkEq(1, WireKey21.resetCalls, "21 resetMapping called once");
                ad.onTick(mc, HostAbi.MC_1_21_1);
                ad.onInit(mc, HostAbi.MC_1_21_1);
                checkEq(1, WireKey21.resetCalls, "21 does not re-register for same Options");
                WireOpts21 o2 = new WireOpts21();
                mc.options = o2;
                ad.onTick(mc, HostAbi.MC_1_21_1);
                checkEq(1, o2.keyMappings.length, "21 registers once on new Options instance");
                checkEq(2, WireKey21.resetCalls, "21 resetMapping called for new Options");

                // 4. HostNetPayloadBridge fails closed when symbols are missing and keeps loopback intact.
                check(ad.ensureNetPayloadBridge(WireMc21.class.getClassLoader()) == null,
                    "21 ensureNetPayloadBridge returns null without payload symbols");
                mc.singleplayer = null;
                ad.setServer(null);
                mc.conn = new WireNetConn21();
                check(rt.pushNetC2s(0L, "demo:ping", new byte[] { 1, 2 }, 0, 2), "21 pushNetC2s");
                check(!ad.onClientCommand(HostAbi.CMD_NET_SEND, 0, new byte[0], 0, 0),
                    "21 CMD_NET_SEND fails closed when net bridge unbound");
                check(rt.peekPacketArenaMeta(false, new long[3]), "21 unbound CMD_NET_SEND preserves queued C2S packet");
            } finally {
                ad.uninstall();
                rt.shutdown();
            }

            // 5. Bound HostNetPayloadBridge: remote S2C/C2S via CMD_NET_SEND + sendNetS2c; loopback kept on integrated.
            HostCoreRuntime rtNet = new HostCoreRuntime(new MockBackend(), tmp.resolve("net-cli"), HostAbi.MC_1_21_1, true, false, false);
            rtNet.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, buildWire21Entries(true)));
            rtNet.init(0L);
            MinecraftAdapter21 adNet = new MinecraftAdapter21(rtNet);
            adNet.install();
            try {
                HostNetPayloadBridge bridge = adNet.ensureNetPayloadBridge(WireMc21.class.getClassLoader());
                check(bridge != null, "21 ensureNetPayloadBridge binds with full symbols");
                WireMc21 mc = new WireMc21(new WireOpts21());
                mc.conn = new WireNetConn21();
                mc.singleplayer = new Object();
                adNet.setMinecraft(mc);
                check(rtNet.pushNetC2s(0L, "demo:loop", new byte[] { 5, 6 }, 0, 2), "21 integrated pushNetC2s");
                check(adNet.onClientCommand(HostAbi.CMD_NET_SEND, 0, new byte[0], 0, 0),
                    "21 integrated CMD_NET_SEND returns true preserving loopback");
                checkEq(0, mc.conn.sent.size(), "21 integrated CMD_NET_SEND does not send over remote connection");
                check(rtNet.peekPacketArenaMeta(false, new long[3]), "21 integrated CMD_NET_SEND leaves C2S packet queued");

                mc.singleplayer = null;
                check(adNet.onClientCommand(HostAbi.CMD_NET_SEND, 0, new byte[0], 0, 0),
                    "21 remote client CMD_NET_SEND sends packet");
                checkEq(1, mc.conn.sent.size(), "21 remote client sent 1 ServerboundCustomPayloadPacket");
                HostNetPayloadBridge.DecodedPayload dec = bridge.unwrapPacket(mc.conn.sent.get(0));
                check(dec != null && "marrow:raw".equals(dec.channelId()), "21 C2S packet wrapped on marrow:raw");
                checkEq((int) HostAbi.PACKET_HEADER_BYTES + 2, dec.length(), "21 C2S frame length == 16 + 2");
            } finally {
                adNet.uninstall();
                rtNet.shutdown();
            }

            HostCoreRuntime rtDed = new HostCoreRuntime(new MockBackend(), tmp.resolve("net-ded"), HostAbi.MC_1_21_1, true, false, true);
            rtDed.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, buildWire21Entries(true)));
            rtDed.init(0L);
            MinecraftAdapter21 adDed = new MinecraftAdapter21(rtDed);
            adDed.install();
            try {
                WireNetPlayer21 pl = new WireNetPlayer21(61);
                Field fPlayers = HostSuite.privateField(MinecraftAdapter21.class, "playersById");
                @SuppressWarnings("unchecked")
                Map<Long, Object> pmap = (Map<Long, Object>) fPlayers.get(adDed);
                pmap.put(Long.valueOf(61L), pl);
                check(rtDed.sendNetS2c(61L, "marrow:jei_utility", new byte[] { 7, 8, 9 }),
                    "21 dedicated sendNetS2c uses HostNetPayloadBridge");
                checkEq(1, pl.connection.sent.size(), "21 dedicated player received 1 ClientboundCustomPayloadPacket");
                HostNetPayloadBridge bridge = adDed.ensureNetPayloadBridge(WireNetPlayer21.class.getClassLoader());
                HostNetPayloadBridge.DecodedPayload dec = bridge.unwrapPacket(pl.connection.sent.get(0));
                check(dec != null && "marrow:jei_utility".equals(dec.channelId())
                    && Arrays.equals(new byte[] { 7, 8, 9 }, dec.data()),
                    "21 dedicated sendNetS2c preserved channel and bytes via MarrowRawPayload");
            } finally {
                adDed.uninstall();
                rtDed.shutdown();
            }
        } finally {
            HostSuite.tryDeleteTree(tmp);
        }
    }


    public static final class ErrPatchStack21 {
        public V79Patch21 getComponentsPatch() {
            throw new IllegalStateException("unreadable patch");
        }
    }

    public static final class NamedPatch21 {
        public final String tag;
        public final boolean empty;
        public NamedPatch21(String tag, boolean empty) {
            this.tag = tag;
            this.empty = empty;
        }
        public boolean isEmpty() { return empty; }
        @Override public String toString() { return tag; }
    }

    public static final class NamedStack21 {
        public final NamedPatch21 patch;
        public NamedStack21(NamedPatch21 patch) { this.patch = patch; }
        public NamedPatch21 getComponentsPatch() { return patch; }
    }

    private static void testPortBusSerializerContractAndBroadcastDedup21() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-ad21-portser-");
        try {
            Field fSer = HostSuite.privateField(MinecraftAdapter21.class, "portBusStackSerializer");

            // 1. Missing getComponentsPatch handle maps to META_ID_INVALID (not META_ID_EMPTY).
            HostCoreRuntime rtMiss = new HostCoreRuntime(new MockBackend(), tmp.resolve("miss"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rtMiss.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, Collections.<MvEntry>emptyList()));
                rtMiss.init(0L);
                MinecraftAdapter21 adMiss = new MinecraftAdapter21(rtMiss);
                @SuppressWarnings("unchecked")
                ComponentInternBridge.StackSerializer<Object> serMiss =
                    (ComponentInternBridge.StackSerializer<Object>) fSer.get(adMiss);
                byte[] rawMiss = serMiss.encodeComponents(new Object());
                check(rawMiss != null && rawMiss.length > 0, "21 missing handles returns non-empty invalid marker");
                checkEq(ComponentInternBridge.META_ID_INVALID,
                    rtMiss.componentBridge().internStack(new Object(), serMiss),
                    "21 missing handles internStack -> META_ID_INVALID");
                checkEq(ComponentInternBridge.META_ID_INVALID,
                    rtMiss.componentBridge().lookupIdByBytes(rawMiss, 0, rawMiss.length),
                    "21 missing handles lookupIdByBytes -> META_ID_INVALID");
                checkEq(0, rtMiss.componentBridge().size(), "21 missing handles does not insert entry");
            } finally {
                rtMiss.shutdown();
            }

            // 2. Throwing getComponentsPatch maps to META_ID_INVALID without mutating componentBridge.
            List<MvEntry> eErr = Arrays.asList(
                rawClass(Mc21PatchPlan.MOJANG_ITEM_STACK, iname(ErrPatchStack21.class)),
                rawClass("net/minecraft/core/component/DataComponentPatch", iname(V79Patch21.class)),
                rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "getComponentsPatch",
                    "()Lnet/minecraft/core/component/DataComponentPatch;",
                    "getComponentsPatch", "()" + ldesc(V79Patch21.class))
            );
            HostCoreRuntime rtErr = new HostCoreRuntime(new MockBackend(), tmp.resolve("err"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rtErr.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, eErr));
                rtErr.init(0L);
                MinecraftAdapter21 adErr = new MinecraftAdapter21(rtErr);
                @SuppressWarnings("unchecked")
                ComponentInternBridge.StackSerializer<Object> serErr =
                    (ComponentInternBridge.StackSerializer<Object>) fSer.get(adErr);
                checkEq(ComponentInternBridge.META_ID_INVALID,
                    rtErr.componentBridge().internStack(new ErrPatchStack21(), serErr),
                    "21 throwing getComponentsPatch -> META_ID_INVALID");
                checkEq(0, rtErr.componentBridge().size(), "21 throwing getComponentsPatch leaves bridge empty");
            } finally {
                rtErr.shutdown();
            }

            // 3. Read-only encoding does not leak refs; internStack acquires refCount 1 and release drops to 0.
            List<MvEntry> eOk = Arrays.asList(
                rawClass(Mc21PatchPlan.MOJANG_ITEM_STACK, iname(NamedStack21.class)),
                rawClass("net/minecraft/core/component/DataComponentPatch", iname(NamedPatch21.class)),
                rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "getComponentsPatch",
                    "()Lnet/minecraft/core/component/DataComponentPatch;",
                    "getComponentsPatch", "()" + ldesc(NamedPatch21.class)),
                rawMethod("net/minecraft/core/component/DataComponentPatch", "isEmpty", "()Z", "isEmpty", "()Z")
            );
            HostCoreRuntime rtOk = new HostCoreRuntime(new MockBackend(), tmp.resolve("ok"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rtOk.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, eOk));
                rtOk.init(0L);
                MinecraftAdapter21 adOk = new MinecraftAdapter21(rtOk);
                @SuppressWarnings("unchecked")
                ComponentInternBridge.StackSerializer<Object> serOk =
                    (ComponentInternBridge.StackSerializer<Object>) fSer.get(adOk);
                ComponentInternBridge cb = rtOk.componentBridge();

                check(serOk.encodeComponents(null) == null, "21 null stack -> null");
                check(serOk.encodeComponents(new NamedStack21(new NamedPatch21("empty", true))) == null,
                    "21 empty patch -> null");

                NamedStack21 stA1 = new NamedStack21(new NamedPatch21("sharp=5", false));
                byte[] ro = serOk.encodeComponents(stA1);
                check(ro != null && ro.length > ComponentInternBridge.PATCH_HEADER_BYTES,
                    "21 read-only encode returns canonical MCP1 bytes");
                checkEq(0, cb.size(), "21 read-only encode does not insert into componentBridge");
                checkEq(0, cb.pinnedCount(), "21 read-only encode does not pin any entry");

                int id = cb.internStack(stA1, serOk);
                check(id != ComponentInternBridge.META_ID_EMPTY && id != ComponentInternBridge.META_ID_INVALID,
                    "21 internStack returns valid metaId");
                checkEq(1, cb.refCount(id), "21 internStack refCount is 1 (no leaked temporary ref)");

                NamedStack21 stA2 = new NamedStack21(new NamedPatch21("sharp=5", false));
                byte[] ro2 = serOk.encodeComponents(stA2);
                check(Arrays.equals(ro, ro2), "21 distinct equal patch encodes identically");
                checkEq(1, cb.refCount(id), "21 read-only encode on distinct equal patch keeps refCount 1");
                check(cb.release(id), "21 release succeeds");
                checkEq(0, cb.refCount(id), "21 release returns refCount to 0");
                checkEq(0, cb.pinnedCount(), "21 pinnedCount drops to 0");

                // Custom ComponentMetaCodec uses scratch bridge and returns META_ID_INVALID on rejection.
                rtOk.onServerStop();
                final byte[] customBytes = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentInternBridge.ComponentEntry.present("minecraft:damage",
                        ComponentInternBridge.encodeI32Payload(7))));
                adOk.setComponentMetaCodec(new MinecraftAdapter21.ComponentMetaCodec() {
                    @Override
                    public int internPatch(Object componentPatch, ComponentInternBridge bridge) {
                        if (componentPatch instanceof NamedPatch21 && "bad".equals(((NamedPatch21) componentPatch).tag)) {
                            return ComponentInternBridge.META_ID_INVALID;
                        }
                        return bridge.internCanonical(customBytes);
                    }
                });
                byte[] codecBytes = serOk.encodeComponents(new NamedStack21(new NamedPatch21("good", false)));
                check(Arrays.equals(customBytes, codecBytes), "21 custom codec encodes canonical bytes");
                checkEq(0, cb.size(), "21 custom codec read-only encode leaves runtime bridge untouched");
                checkEq(ComponentInternBridge.META_ID_INVALID,
                    cb.internStack(new NamedStack21(new NamedPatch21("bad", false)), serOk),
                    "21 custom codec META_ID_INVALID propagates");
                checkEq(0, cb.size(), "21 custom codec rejection leaves runtime bridge empty");

                // onServerStop clears adapter patch cache epoch so stale IDs cannot alias across worlds.
                int cid = cb.internStack(new NamedStack21(new NamedPatch21("good", false)), serOk);
                checkEq(1, cb.refCount(cid), "21 custom codec internStack refCount 1");
                rtOk.onServerStop();
                checkEq(0, cb.size(), "21 onServerStop clears runtime bridge");
            } finally {
                rtOk.shutdown();
            }

            // 4. Integrated server broadcast flush does not resend to LAN guest before local client reads.
            HostCoreRuntime rtLan = new HostCoreRuntime(new MockBackend(), tmp.resolve("lan"), HostAbi.MC_1_21_1, true, false, false);
            rtLan.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, buildWire21Entries(true)));
            rtLan.init(0L);
            rtLan.hostFrame().putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, 1L);
            MinecraftAdapter21 adLan = new MinecraftAdapter21(rtLan);
            adLan.install();
            try {
                WireMc21 mc = new WireMc21(new WireOpts21());
                mc.singleplayer = new Object();
                adLan.setMinecraft(mc);
                WireNetPlayer21 localPl = new WireNetPlayer21(1);
                WireNetPlayer21 guestPl = new WireNetPlayer21(2);
                Field fPlayers = HostSuite.privateField(MinecraftAdapter21.class, "playersById");
                @SuppressWarnings("unchecked")
                Map<Long, Object> pmap = (Map<Long, Object>) fPlayers.get(adLan);
                pmap.put(Long.valueOf(1L), localPl);
                pmap.put(Long.valueOf(2L), guestPl);

                check(rtLan.enqueueNetS2cLocal(0L, VanillaJeiTransferBridge.UTILITY_CHANNEL, new byte[] { 4, 5, 6 }, 0, 3),
                    "21 enqueue target-0 broadcast onto S2C ring");
                check(adLan.onServerCommand(HostAbi.CMD_NET_SEND, 0, new byte[0], 0, 0),
                    "21 first CMD_NET_SEND flush succeeds");
                checkEq(1, guestPl.connection.sent.size(), "21 LAN guest received broadcast once on flush 1");
                checkEq(0, localPl.connection.sent.size(), "21 local player not sent remote packet");
                check(!rtLan.peekPacketArenaMeta(true, new long[3]),
                    "21 outbound S2C ring empty after broadcast flush");

                // Second flush before local client reads its copy must not resend to LAN guest.
                check(adLan.onServerCommand(HostAbi.CMD_NET_SEND, 0, new byte[0], 0, 0),
                    "21 second CMD_NET_SEND flush succeeds");
                checkEq(1, guestPl.connection.sent.size(), "21 LAN guest does not receive duplicate broadcast on flush 2");
                check(Arrays.equals(new byte[] { 4, 5, 6 }, rtLan.popNetS2c(VanillaJeiTransferBridge.UTILITY_CHANNEL)),
                    "21 local client receives broadcast copy from inbound queue");
                check(rtLan.popNetS2c(VanillaJeiTransferBridge.UTILITY_CHANNEL) == null,
                    "21 local broadcast copy consumed once");
            } finally {
                adLan.uninstall();
                rtLan.shutdown();
            }
        } finally {
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class OpaqueItem21 {}

    public static final class OpaquePatch21 {
        public final String tag;
        public final boolean empty;
        public OpaquePatch21(String tag, boolean empty) { this.tag = tag; this.empty = empty; }
        public boolean isEmpty() { return empty; }
        @Override public String toString() { return tag; }
    }

    public static final class OpaqueStack21 {
        public final OpaqueItem21 item;
        public int count;
        public OpaquePatch21 patch;
        public OpaqueStack21(OpaqueItem21 item, int count) {
            this.item = item;
            this.count = count;
        }
        public OpaqueStack21(OpaqueItem21 item, int count, OpaquePatch21 patch) {
            this.item = item;
            this.count = count;
            this.patch = patch;
        }
        public OpaquePatch21 getComponentsPatch() { return patch; }
        public void applyComponentsAndValidate(OpaquePatch21 p) { this.patch = p; }
    }

    private static void testOpaquePortBusRebuildAndResolverEpoch21() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-ad21-opaque-");
        try {
            List<MvEntry> entries = Arrays.asList(
                rawClass("net/minecraft/world/level/ItemLike", iname(OpaqueItem21.class)),
                rawClass("net/minecraft/world/item/Item", iname(OpaqueItem21.class)),
                rawClass(Mc21PatchPlan.MOJANG_ITEM_STACK, iname(OpaqueStack21.class)),
                rawClass("net/minecraft/core/component/DataComponentPatch", iname(OpaquePatch21.class)),
                rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "<init>",
                    "(Lnet/minecraft/world/level/ItemLike;I)V",
                    "<init>", "(" + ldesc(OpaqueItem21.class) + "I)V"),
                rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "getComponentsPatch",
                    "()Lnet/minecraft/core/component/DataComponentPatch;",
                    "getComponentsPatch", "()" + ldesc(OpaquePatch21.class)),
                rawMethod(Mc21PatchPlan.MOJANG_ITEM_STACK, "applyComponentsAndValidate",
                    "(Lnet/minecraft/core/component/DataComponentPatch;)V",
                    "applyComponentsAndValidate", "(" + ldesc(OpaquePatch21.class) + ")V"),
                rawMethod("net/minecraft/core/component/DataComponentPatch", "isEmpty", "()Z", "isEmpty", "()Z")
            );
            HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmp.resolve("rt"), HostAbi.MC_1_21_1, true, false, false);
            try {
                rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, entries));
                rt.init(0L);
                check(!rt.hasModernComponentPatchBridge(), "21 test runs without modern HostPatchBridge");
                MinecraftAdapter21 ad = new MinecraftAdapter21(rt);

                final String itemId = "minecraft:diamond_sword";
                final long itemHash = Xxh64.hash(itemId);
                final OpaqueItem21 swordItem = new OpaqueItem21();
                Method mEnsure = MinecraftAdapter21.class.getDeclaredMethod("ensureHandlesForLoader", ClassLoader.class);
                mEnsure.setAccessible(true);
                mEnsure.invoke(ad, OpaqueStack21.class.getClassLoader());
                Field fItems = HostSuite.privateField(MinecraftAdapter21.class, "itemsByHash");
                @SuppressWarnings("unchecked")
                Map<Long, Object> itemsByHash = (Map<Long, Object>) fItems.get(ad);
                itemsByHash.put(Long.valueOf(itemHash), swordItem);

                Field fHostMap = HostSuite.privateField(MinecraftAdapter21.class, "hostPatchByMetaId");
                @SuppressWarnings("unchecked")
                Map<Integer, Object> hostPatchMap = (Map<Integer, Object>) fHostMap.get(ad);

                Field fMetaMap = HostSuite.privateField(MinecraftAdapter21.class, "metaIdByHostPatch");
                @SuppressWarnings("unchecked")
                Map<Object, Integer> metaIdMap = (Map<Object, Integer>) fMetaMap.get(ad);

                Field fSer = HostSuite.privateField(MinecraftAdapter21.class, "portBusStackSerializer");
                @SuppressWarnings("unchecked")
                ComponentInternBridge.StackSerializer<Object> ser =
                    (ComponentInternBridge.StackSerializer<Object>) fSer.get(ad);

                final OpaqueStack21[] slots = new OpaqueStack21[2];
                final OpaquePatch21 patchA = new OpaquePatch21("opaque_sword=sharp5", false);
                slots[0] = new OpaqueStack21(swordItem, 1, patchA);
                VanillaPortBusBridge.ContainerOps ops = new VanillaPortBusBridge.ContainerOps() {
                    @Override public boolean isProxy(Object obj) { return false; }
                    @Override public Object resolveContainer(Object level, int x, int y, int z) { return slots; }
                    @Override public boolean isSided(Object container) { return false; }
                    @Override public int getContainerSize(Object container) { return slots.length; }
                    @Override public int[] getSlotsForFace(Object container, int face) { return null; }
                    @Override public Object getItem(Object container, int slot) { return slots[slot]; }
                    @Override public void setItem(Object container, int slot, Object stack) { slots[slot] = (OpaqueStack21) stack; }
                    @Override public int getMaxStackSize(Object container) { return 64; }
                    @Override public boolean canPlaceItem(Object container, int slot, Object stack) { return true; }
                    @Override public boolean canPlaceItemThroughFace(Object container, int slot, Object stack, int face) { return true; }
                    @Override public boolean canTakeItemThroughFace(Object container, int slot, Object stack, int face) { return true; }
                    @Override public void setChanged(Object container) {}
                    @Override public boolean isStackEmpty(Object stack) { return stack == null || ((OpaqueStack21) stack).count <= 0; }
                    @Override public int getStackCount(Object stack) { return stack == null ? 0 : ((OpaqueStack21) stack).count; }
                    @Override public int getStackMaxSize(Object stack) { return 1; }
                    @Override public Object copyStackWithCount(Object stack, int newCount) {
                        OpaqueStack21 s = (OpaqueStack21) stack;
                        return new OpaqueStack21(s.item, newCount, s.patch);
                    }
                    @Override public String getStackItemId(Object stack) { return stack == null ? null : itemId; }
                    @Override public Object emptyStack() { return null; }
                    @Override public Object createStack(String id, int count, int metaId, byte[] canonicalMcp1) { return null; }
                };

                ComponentInternBridge cb = rt.componentBridge();
                VanillaPortBusBridge pb = new VanillaPortBusBridge(ops, cb, ser, null);
                HostWorldActions.ReflectiveItemStackResolver waRes =
                    (HostWorldActions.ReflectiveItemStackResolver) ad.worldActions().itemResolver();
                int id28 = HostWorldActions.foldId28(itemHash);

                // Read-only scan and simulated extract must not populate adapter or resolver patch caches.
                pb.querySummary(slots, VanillaPortBusBridge.FACE_NONE, true);
                checkEq(0, cb.size(), "21 read-only port-bus scan leaves bridge empty");
                checkEq(0, hostPatchMap.size(), "21 read-only port-bus scan leaves hostPatchByMetaId empty");
                checkEq(0, metaIdMap.size(), "21 read-only port-bus scan leaves metaIdByHostPatch empty");
                VanillaPortBusBridge.TransferResult simExt =
                    pb.extractItem(slots, VanillaPortBusBridge.FACE_NONE, itemId, 0, 1L, true, false);
                checkEq(1, simExt.moved, "21 simulated extract sees opaque sword");
                checkEq(0, cb.size(), "21 simulated extract leaves bridge empty");
                checkEq(0, hostPatchMap.size(), "21 simulated extract leaves hostPatchByMetaId empty");

                // Owning intern via another bridge must not pollute this adapter's cache.
                ComponentInternBridge foreign = new ComponentInternBridge();
                int foreignId = foreign.internStack(slots[0], ser);
                check(foreignId != ComponentInternBridge.META_ID_EMPTY && foreignId != ComponentInternBridge.META_ID_INVALID,
                    "21 foreign bridge intern succeeds");
                checkEq(0, hostPatchMap.size(), "21 foreign bridge intern does not pollute adapter cache");

                // Owning extract interns and caches patchA without an extra retain; reinsert rebuilds patchA.
                VanillaPortBusBridge.TransferResult ext =
                    pb.extractItem(slots, VanillaPortBusBridge.FACE_NONE, itemId, 0, 1L, false, false);
                checkEq(1, ext.moved, "21 owning extract removes 1 opaque sword");
                int metaId = ext.metaId;
                check(metaId != ComponentInternBridge.META_ID_EMPTY && metaId != ComponentInternBridge.META_ID_INVALID,
                    "21 owning extract assigns valid metaId");
                checkEq(0, cb.refCount(metaId), "21 owning extract releases temporary ref with no extra retain");
                check(hostPatchMap.get(Integer.valueOf(metaId)) == patchA,
                    "21 owning extract caches original opaque patch under returned metaId");

                VanillaPortBusBridge.TransferResult ins =
                    pb.insertItem(slots, VanillaPortBusBridge.FACE_NONE, itemId, metaId, 1L, false, true);
                checkEq(VanillaPortBusBridge.RejectReason.NONE, ins.rejectReason,
                    "21 reinsert of newly interned opaque sword succeeds");
                checkEq(1, ins.moved, "21 reinsert moved 1 opaque sword");
                check(slots[0] != null && slots[0].patch == patchA,
                    "21 reinserted sword preserves original opaque patch");
                checkEq(metaId, cb.internStack(slots[0], ser), "21 direct internStack matches metaId");
                checkEq(1, cb.refCount(metaId), "21 direct internStack holds refCount 1 (no extra retain)");
                check(cb.release(metaId), "21 release metaId succeeds");
                checkEq(0, cb.refCount(metaId), "21 refCount drops to 0 after release");

                // Persistent worldActionsResolver resolves patchA before world reset.
                OpaqueStack21 dropBefore = (OpaqueStack21) waRes.resolveItemStack(0L, id28, 1, metaId);
                check(dropBefore != null && dropBefore.patch == patchA,
                    "21 worldActionsResolver resolves patchA before onServerStop");

                // Per-dimension unload preserves cached patch.
                ad.onWorldUnload();
                OpaqueStack21 dropAfterDimUnload = (OpaqueStack21) waRes.resolveItemStack(0L, id28, 1, metaId);
                check(dropAfterDimUnload != null && dropAfterDimUnload.patch == patchA,
                    "21 per-dimension onWorldUnload preserves worldActionsResolver patch");

                // Full reset via runtime.onServerStop + direct internModernStack recycling metaId 1 (no adapter call).
                rt.onServerStop();
                McComponentSerializers.ModernStack otherModern =
                    new McComponentSerializers.ModernStack(itemHash, 1,
                        Collections.singletonMap(ComponentInternBridge.KEY_DAMAGE,
                            java.util.Optional.<Object>of(Integer.valueOf(42))));
                int recycledId = rt.internModernStack(otherModern);
                checkEq(metaId, recycledId, "21 internModernStack recycles metaId 1 after onServerStop");
                check(waRes.resolveItemStack(0L, id28, 1, recycledId) == null,
                    "21 drop rejects recycled metaId instead of inheriting previous world's patch");
                check(ser.decodeStack(itemHash, 1, recycledId, cb.lookupBytes(recycledId)) == null,
                    "21 adapter decodeStack rejects recycled metaId after onServerStop");
            } finally {
                rt.shutdown();
            }
        } finally {
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class FakeMouse21 {
        public boolean grabbed;
        public int grabCalls;
        public int releaseCalls;
        public boolean isMouseGrabbed() { return grabbed; }
        public void grabMouse() { grabbed = true; grabCalls++; }
        public void releaseMouse() { grabbed = false; releaseCalls++; }
    }

    public static final class FakeMcScreen21 {
        public final FakeMouse21 mouseHandler = new FakeMouse21();
        public Object screen;
        public Object level;
    }

    public static final class FakePos21 {
        public final long packed;
        public FakePos21(long packed) { this.packed = packed; }
        public long asLong() { return packed; }
    }

    private static void testCodecMapWrapDropSuppressionAndScreenWorldSwitch21() throws Exception {
        // 1. MarrowBridge.wrapCustomPayloadCodecMap trampoline semantics.
        MarrowBridge.CustomPayloadCodecMapWrapper prevWrapper = MarrowBridge.customPayloadCodecMapWrapper;
        try {
            MarrowBridge.setCustomPayloadCodecMapWrapper(null);
            Object raw = MarrowBridge.wrapCustomPayloadCodecMap(
                Stream.of("minecraft:brand"),
                Collectors.toMap(k -> k, k -> "codec"));
            check(raw instanceof Map && "codec".equals(((Map<?, ?>) raw).get("minecraft:brand")),
                "wrapCustomPayloadCodecMap passthrough when wrapper is null");

            MarrowBridge.setCustomPayloadCodecMapWrapper(new MarrowBridge.CustomPayloadCodecMapWrapper() {
                @Override
                public Map<?, ?> wrap(Map<?, ?> vanilla) {
                    Map<Object, Object> out = new HashMap<Object, Object>(vanilla);
                    out.put("marrow:raw", "raw-codec");
                    return out;
                }
            });
            Object wrapped = MarrowBridge.wrapCustomPayloadCodecMap(
                Stream.of("minecraft:brand"),
                Collectors.toMap(k -> k, k -> "codec"));
            check(wrapped instanceof Map && "raw-codec".equals(((Map<?, ?>) wrapped).get("marrow:raw")),
                "wrapCustomPayloadCodecMap installs wrapper result");

            MarrowBridge.setCustomPayloadCodecMapWrapper(new MarrowBridge.CustomPayloadCodecMapWrapper() {
                @Override
                public Map<?, ?> wrap(Map<?, ?> vanilla) {
                    throw new IllegalStateException("boom");
                }
            });
            Object fallback = MarrowBridge.wrapCustomPayloadCodecMap(
                Stream.of("minecraft:brand"),
                Collectors.toMap(k -> k, k -> "codec"));
            check(fallback instanceof Map && ((Map<?, ?>) fallback).size() == 1,
                "wrapCustomPayloadCodecMap falls back to vanilla map on RuntimeException");

            MarrowBridge.setCustomPayloadCodecMapWrapper(new MarrowBridge.CustomPayloadCodecMapWrapper() {
                @Override
                public Map<?, ?> wrap(Map<?, ?> vanilla) {
                    throw new OutOfMemoryError("fatal");
                }
            });
            boolean threw = false;
            try {
                MarrowBridge.wrapCustomPayloadCodecMap(
                    Stream.of("minecraft:brand"),
                    Collectors.toMap(k -> k, k -> "codec"));
            } catch (OutOfMemoryError expected) {
                threw = true;
            }
            check(threw, "wrapCustomPayloadCodecMap rethrows VirtualMachineError");
        } finally {
            MarrowBridge.setCustomPayloadCodecMapWrapper(prevWrapper);
        }

        // 2. Scoped drop suppression, onNetS2C vanilla fallback, onBeforeWorldLoad, and marrowScreenOpen world switch.
        List<MvEntry> es = new ArrayList<MvEntry>();
        es.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, iname(FakeMcScreen21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_MOUSE_HANDLER, iname(FakeMouse21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_SCREEN, iname(Object.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_CLIENT_LEVEL, iname(V79Level21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, iname(V79Level21.class)));
        es.add(rawClass("net/minecraft/resources/ResourceLocation", iname(V79Rl21.class)));
        es.add(rawClass("net/minecraft/resources/ResourceKey", iname(V79Rk21.class)));
        es.add(rawClass("net/minecraft/world/entity/Entity", iname(V79Ent21.class)));
        es.add(rawClass("net/minecraft/world/entity/player/Player", iname(V79Ent21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_PLAYER, iname(V79Ent21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, iname(V79Spgm21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_BLOCK_POS, iname(FakePos21.class)));
        es.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "mouseHandler", "mouseHandler", ldesc(FakeMouse21.class)));
        es.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "screen", "screen", "Ljava/lang/Object;"));
        es.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "level", "level", "Ljava/lang/Object;"));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "isMouseGrabbed", "()Z", "isMouseGrabbed", "()Z"));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "grabMouse", "()V", "grabMouse", "()V"));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "releaseMouse", "()V", "releaseMouse", "()V"));
        es.add(rawField(Mc21PatchPlan.MOJANG_LEVEL, "isClientSide", "isClientSide", "Z"));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "dimension", "()Lnet/minecraft/resources/ResourceKey;",
            "dimension", "()" + ldesc(V79Rk21.class)));
        es.add(rawMethod("net/minecraft/resources/ResourceKey", "location", "()Lnet/minecraft/resources/ResourceLocation;",
            "location", "()" + ldesc(V79Rl21.class)));
        es.add(rawMethod("net/minecraft/world/entity/Entity", "getId", "()I", "getId", "()I"));
        es.add(rawMethod("net/minecraft/world/entity/Entity", "isShiftKeyDown", "()Z", "isShiftKeyDown", "()Z"));
        es.add(rawMethod("net/minecraft/world/entity/player/Player", "isCreative", "()Z", "isCreative", "()Z"));
        es.add(rawField(Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "level", "level", ldesc(V79Level21.class)));
        es.add(rawField(Mc21PatchPlan.MOJANG_SERVER_PLAYER_GAME_MODE, "player", "player", ldesc(V79Ent21.class)));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_BLOCK_POS, "asLong", "()J", "asLong", "()J"));
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_21_1, es);

        Path tmp = Files.createTempDirectory("marrow-mc21-b5-");
        try {
            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_BLOCK_BREAK;
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp, HostAbi.MC_1_21_1, false, false, false);
            MinecraftAdapter21 ad = null;
            try {
                rt.loadMappings(mv);
                rt.init(0L);
                ad = new MinecraftAdapter21(rt);
                ad.install();

                V79Level21 lvlA = new V79Level21(false, "minecraft:overworld");
                V79Level21 lvlB = new V79Level21(false, "minecraft:the_nether");
                V79Ent21 player = new V79Ent21(19, lvlA);
                V79Spgm21 gm = new V79Spgm21(lvlA, player);
                FakePos21 pos1 = new FakePos21(WorldEventGate.packBlockPos(3, 65, 9));
                FakePos21 pos2 = new FakePos21(WorldEventGate.packBlockPos(4, 65, 9));

                b.nextOutFlags = HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
                checkEq(0, MarrowBridge.onBlockEvent(HostAbi.EV_BLOCK_BREAK, gm, pos1, null, null, HostAbi.MC_1_21_1),
                    "21 suppress does not veto destroyBlock");
                check(!MarrowBridge.shouldSuppressPlayerDestroy(lvlA, pos2, HostAbi.MC_1_21_1),
                    "21 neighbor pos not suppressed");
                check(!MarrowBridge.shouldSuppressPlayerDestroy(lvlB, pos1, HostAbi.MC_1_21_1),
                    "21 other level not suppressed");
                check(MarrowBridge.shouldSuppressPlayerDestroy(lvlA, pos1, HostAbi.MC_1_21_1),
                    "21 matching pos suppressed once");
                check(!MarrowBridge.shouldSuppressPlayerDestroy(lvlA, pos1, HostAbi.MC_1_21_1),
                    "21 one-shot suppression");
                MarrowBridge.onDestroyBlockTail(HostAbi.MC_1_21_1);
                check(!rt.worldEventGate().isInPlayerDestroy(), "21 tail exits destroy depth");

                b.nextOutFlags = HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
                checkEq(HostAbi.OUT_CANCEL_EVENT,
                    MarrowBridge.onBlockEvent(HostAbi.EV_BLOCK_BREAK, gm, pos2, null, null, HostAbi.MC_1_21_1),
                    "21 cancelled break vetoes destroyBlock");
                check(!rt.consumeLastBlockBreakSuppressVanillaDrops(), "21 cancel clears suppress flag");
                check(!MarrowBridge.shouldSuppressPlayerDestroy(lvlA, pos2, HostAbi.MC_1_21_1),
                    "21 cancel pushes no drop scope");

                check(!MarrowBridge.onNetS2C(null, null), "21 onNetS2C(null) -> false");
                check(!MarrowBridge.onNetS2C(null, new Object()), "21 onNetS2C(vanilla) -> false");
                MarrowBridge.onNetC2SWithListener(null, "pkt");
                checkEq(1L, ad.netC2sCount(), "21 onNetC2SWithListener increments count");

                // 3. marrowScreenOpen cleared on world switch without disturbing genuine vanilla screens.
                FakeMcScreen21 mc = new FakeMcScreen21();
                mc.level = new V79Level21(true, "minecraft:overworld");
                ad.onInit(mc, HostAbi.MC_1_21_1);
                ad.onFrameBegin(mc);
                ad.onOpenScreen(0, 5, 0, 0L, true);
                check(ad.isMarrowScreenOpen(), "21 marrowScreenOpen true after open");
                check(!mc.mouseHandler.grabbed, "21 mouse released while Marrow screen open");

                // World switch with NO vanilla screen open -> cleared and cursor re-grabbed (in world).
                int grabsBefore = mc.mouseHandler.grabCalls;
                ad.onWorldEvent(25, new Object(), HostAbi.MC_1_21_1);
                check(!ad.isMarrowScreenOpen(), "21 world switch clears marrowScreenOpen");
                checkEq(0, rt.hostFrame().getInt(HostAbi.HF_MC_SCREEN_OPEN), "21 HF_MC_SCREEN_OPEN cleared to 0");
                checkEq(grabsBefore + 1, mc.mouseHandler.grabCalls, "21 cursor re-grabbed when switching in-world with no vanilla screen");
                int releasesBefore = mc.mouseHandler.releaseCalls;
                ad.onTick(mc, HostAbi.MC_1_21_1);
                checkEq(releasesBefore, mc.mouseHandler.releaseCalls, "21 next tick does not re-release cursor");

                // World switch WITH genuine vanilla screen open -> marrowScreenOpen cleared, vanilla screen & ungrabbed cursor preserved.
                mc.screen = new Object();
                mc.mouseHandler.grabbed = false;
                ad.onOpenScreen(0, 6, 0, 0L, true);
                int grabsWithVanilla = mc.mouseHandler.grabCalls;
                ad.onBeforeWorldLoad(null, HostAbi.MC_1_21_1);
                check(!ad.isMarrowScreenOpen(), "21 onBeforeWorldLoad clears marrowScreenOpen with vanilla screen open");
                checkEq(grabsWithVanilla, mc.mouseHandler.grabCalls, "21 genuine vanilla screen prevents cursor grab");
                checkEq(1, rt.hostFrame().getInt(HostAbi.HF_MC_SCREEN_OPEN), "21 HF_MC_SCREEN_OPEN stays 1 for vanilla screen");
                check(mc.screen != null, "21 genuine vanilla screen reference preserved");

                // Off-render-thread world switch clears flag immediately and flushes on next render-thread tick.
                mc.screen = null;
                ad.onOpenScreen(0, 7, 0, 0L, true);
                int grabsBeforeAsync = mc.mouseHandler.grabCalls;
                final MinecraftAdapter21 adRef = ad;
                Thread srvThread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        adRef.onWorldEvent(25, new Object(), HostAbi.MC_1_21_1);
                    }
                });
                srvThread.start();
                srvThread.join(HostSuite.HANG_SECONDS * 1_000L);
                check(!ad.isMarrowScreenOpen(), "21 off-thread world switch clears marrowScreenOpen immediately");
                checkEq(grabsBeforeAsync, mc.mouseHandler.grabCalls, "21 off-thread switch does not grab cursor off render thread");
                ad.onTick(mc, HostAbi.MC_1_21_1);
                checkEq(grabsBeforeAsync + 1, mc.mouseHandler.grabCalls, "21 render-thread tick flushes pending cursor grab");

                // ClientLevel disconnect (level -> null) with no vanilla screen clears marrowScreenOpen without grabbing cursor.
                ad.onOpenScreen(0, 8, 0, 0L, true);
                int grabsBeforeDisc = mc.mouseHandler.grabCalls;
                mc.level = null;
                ad.onFrameBegin(mc);
                check(!ad.isMarrowScreenOpen(), "21 ClientLevel -> null clears marrowScreenOpen");
                checkEq(grabsBeforeDisc, mc.mouseHandler.grabCalls, "21 disconnect to null level does not grab cursor");
                checkEq(0, rt.hostFrame().getInt(HostAbi.HF_MC_SCREEN_OPEN), "21 HF_MC_SCREEN_OPEN == 0 after disconnect");

                // 4. World switch transitions serverInstance and cleans up in onBeforeWorldLoad so world B spawn sections survive onWorldEvent.
                Object srvA = new Object();
                Object srvB = new Object();
                Object srvC = new Object();
                ad.onBeforeWorldLoad(srvA, HostAbi.MC_1_21_1);
                check(ad.server() == srvA, "21 onBeforeWorldLoad sets initial serverInstance");
                ad.onWorldEvent(25, srvA, HostAbi.MC_1_21_1);
                OffHeapRegion ring = rt.chunkIngestRing();
                check(ChunkIngestBridge.writeUniform(ring, 0, 1, 0, 1, 1, false, 1, 15, 0, null, null, null),
                    "21 write stale world-A chunk record");
                ad.onBeforeWorldLoad(srvB, HostAbi.MC_1_21_1);
                check(ad.server() == srvB, "21 onBeforeWorldLoad advances serverInstance on switch");
                check(ChunkIngestBridge.isEmpty(ring), "21 onBeforeWorldLoad discards stale world-A chunk record");
                ad.onBeforeWorldLoad(null, HostAbi.MC_1_21_1);
                check(ad.server() == srvB, "21 onBeforeWorldLoad(null) preserves serverInstance");
                check(ChunkIngestBridge.writeUniform(ring, 0, 42, 0, 3, 1, false, 7, 15, 0, null, null, null),
                    "21 write world-B spawn chunk record");
                ad.onWorldEvent(25, srvB, HostAbi.MC_1_21_1);
                check(!ChunkIngestBridge.isEmpty(ring), "21 onWorldEvent preserves world-B spawn chunk after onBeforeWorldLoad");
                ChunkIngestBridge.SectionRecord rec = ChunkIngestBridge.SectionRecord.preallocated();
                check(rt.readChunkSection(rec), "21 read surviving world-B spawn chunk");
                checkEq(42, rec.sx, "21 surviving spawn chunk sx");
                check(ChunkIngestBridge.writeUniform(ring, 0, 99, 0, 4, 1, false, 7, 15, 0, null, null, null),
                    "21 write world-C spawn chunk record");
                ad.onWorldEvent(25, srvC, HostAbi.MC_1_21_1);
                check(ad.server() == srvC, "21 onWorldEvent updates serverInstance when onBeforeWorldLoad was skipped");
                check(!ChunkIngestBridge.isEmpty(ring), "21 onWorldEvent does not wipe unread chunk when serverInstance changes");
            } finally {
                if (ad != null) {
                    ad.uninstall();
                }
                rt.shutdown();
            }
        } finally {
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class PauseScreen21 {
        public final boolean pause;
        public PauseScreen21(boolean pause) { this.pause = pause; }
        public boolean isPauseScreen() { return pause; }
    }

    public static final class GuardMc21 {
        public final V11Opt21 options = new V11Opt21();
        public final V11Win21 win = new V11Win21();
        public final V15Kb21 keyboardHandler = new V15Kb21(options);
        public final V15Player21 player = new V15Player21();
        public PauseScreen21 screen;
        public V11Win21 getWindow() { return win; }
    }

    public interface TintItemLike21 {}
    public static final class TintBp21 { public static TintBp21 of() { return new TintBp21(); } }
    public static class TintBlock21 implements TintItemLike21 {
        public TintBlock21(TintBp21 p) {}
    }
    public static final class TintProxyBlock21 extends TintBlock21 {
        public final int defId;
        public TintProxyBlock21(TintBp21 p, int defId) { super(p); this.defId = defId; }
    }
    public static final class TintIp21 { public TintIp21() {} }
    public static class TintItem21 implements TintItemLike21 {
        public TintItem21(TintIp21 p) {}
    }
    public static final class TintProxyBlockItem21 extends TintItem21 {
        public final TintBlock21 block;
        public final int defId;
        public TintProxyBlockItem21(TintBlock21 b, TintIp21 p, int defId) { super(p); this.block = b; this.defId = defId; }
    }
    public static final class TintProxyItem21 extends TintItem21 {
        public final int defId;
        public TintProxyItem21(TintIp21 p, int defId) { super(p); this.defId = defId; }
    }
    public interface TintBlockColor21 {
        int getColor(Object state, Object level, Object pos, int tintIndex);
    }
    public static final class TintBlockColors21 {
        public int registerCalls;
        public final Map<TintBlock21, TintBlockColor21> map = new java.util.IdentityHashMap<TintBlock21, TintBlockColor21>();
        public void register(TintBlockColor21 color, TintBlock21... blocks) {
            registerCalls++;
            for (TintBlock21 b : blocks) {
                map.put(b, color);
            }
        }
    }
    public interface TintItemColor21 {
        int getColor(Object stack, int tintIndex);
    }
    public static final class TintItemColors21 {
        public int registerCalls;
        public final Map<TintItemLike21, TintItemColor21> map = new java.util.IdentityHashMap<TintItemLike21, TintItemColor21>();
        public void register(TintItemColor21 color, TintItemLike21... items) {
            registerCalls++;
            for (TintItemLike21 it : items) {
                map.put(it, color);
            }
        }
    }
    public static final class TintMc21 {
        public TintBlockColors21 blockColors;
        private TintItemColors21 itemColors;
        public TintBlockColors21 getBlockColors() { return blockColors; }
        public void setItemColors(TintItemColors21 ic) { this.itemColors = ic; }
        public TintItemColors21 peekItemColors() { return itemColors; }
    }

    private static void pushCloseScreenCmd21(HostCoreRuntime rt) {
        byte[] payload = HostCoreRuntime.encodeOpenScreenPayload(0, 0, 0, 0L);
        byte[] rec = new byte[(int) HostAbi.CMD_HEADER_BYTES + payload.length];
        rec[0] = (byte) (HostAbi.CMD_OPEN_SCREEN & 0xFF);
        rec[1] = (byte) ((HostAbi.CMD_OPEN_SCREEN >>> 8) & 0xFF);
        Xxh64.putLe32(rec, 4, payload.length);
        System.arraycopy(payload, 0, rec, (int) HostAbi.CMD_HEADER_BYTES, payload.length);
        check(rt.rings().clientCmd.tryPush(rec), "21 push close CMD_OPEN_SCREEN");
    }

    @SuppressWarnings("unchecked")
    private static void testScreenClosePauseBlockColorsAndPatchCache21() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-ad21-guard-");
        try {
            // 1. wasMarrowScreenOpen tick/frame snapshot + ui.mc_pause_screen tracking.
            List<MvEntry> e = new ArrayList<MvEntry>();
            e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, iname(GuardMc21.class)));
            e.add(rawClass("net/minecraft/client/Options", iname(V11Opt21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_WINDOW, iname(V11Win21.class)));
            e.add(rawClass("net/minecraft/client/KeyboardHandler", iname(V15Kb21.class)));
            e.add(rawClass("net/minecraft/world/entity/player/Player", iname(V15Player21.class)));
            e.add(rawClass("net/minecraft/client/gui/screens/Screen", iname(PauseScreen21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "options", "options", ldesc(V11Opt21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "keyboardHandler", "keyboardHandler", ldesc(V15Kb21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "player", "player", ldesc(V15Player21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "screen", "screen", ldesc(PauseScreen21.class)));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getWindow",
                "()L" + Mc21PatchPlan.MOJANG_WINDOW + ";", "getWindow", "()" + ldesc(V11Win21.class)));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_WINDOW, "getWindow", "()J", "getWindow", "()J"));
            e.add(rawMethod("net/minecraft/client/KeyboardHandler", "keyPress", "(JIIII)V", "keyPress", "(JIIII)V"));
            e.add(rawMethod("net/minecraft/client/gui/screens/Screen", "isPauseScreen", "()Z", "isPauseScreen", "()Z"));

            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_FRAME_BEGIN;
            final boolean[] closeOnTick = new boolean[1];
            final boolean[] closeOnFrame = new boolean[1];
            final int[] tickOut = new int[1];
            final int[] frameOut = new int[1];
            final HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("scr"), HostAbi.MC_1_21_1, true, false, false);
            b.onDispatch = new MockBackend.DispatchCallback() {
                @Override
                public int onDispatch(OffHeapRegion frame, long hookBit) {
                    if (hookBit == HostAbi.HOOK_CLIENT_TICK) {
                        if (closeOnTick[0]) {
                            closeOnTick[0] = false;
                            pushCloseScreenCmd21(rt);
                        }
                        return tickOut[0];
                    }
                    if (hookBit == HostAbi.HOOK_FRAME_BEGIN) {
                        if (closeOnFrame[0]) {
                            closeOnFrame[0] = false;
                            pushCloseScreenCmd21(rt);
                        }
                        return frameOut[0];
                    }
                    return 0;
                }
            };
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            try {
                rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, e));
                rt.init(0L);
                ad.install();
                GuardMc21 mc = new GuardMc21();
                ad.onInit(mc, HostAbi.MC_1_21_1);

                int escWord = InputDpiNormalizer.KEY_ESCAPE >>> 6;
                long escBit = 1L << (InputDpiNormalizer.KEY_ESCAPE & 63);
                ad.onOpenScreen(0, 4, 0, 0L, true);
                rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, escBit);
                closeOnTick[0] = true;
                tickOut[0] = HostAbi.OUT_MOVEMENT_OVERRIDE;
                ad.onTick(mc, HostAbi.MC_1_21_1);
                check(!ad.isMarrowScreenOpen(), "21 tick CMD_OPEN_SCREEN(0) closed Marrow screen");
                checkEq(0, mc.keyboardHandler.events.size(), "21 closing tick suppresses synthetic Escape tap");

                rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, 0L);
                ad.onTick(mc, HostAbi.MC_1_21_1);
                rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, escBit);
                ad.onTick(mc, HostAbi.MC_1_21_1);
                checkEq(2, mc.keyboardHandler.events.size(), "21 subsequent Escape tap dispatches PRESS + RELEASE");

                ad.onOpenScreen(0, 5, 0, 0L, true);
                rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, 0L);
                tickOut[0] = 0;
                ad.onTick(mc, HostAbi.MC_1_21_1);
                rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, escBit);
                closeOnFrame[0] = true;
                frameOut[0] = HostAbi.OUT_MOVEMENT_OVERRIDE;
                ad.onFrameBegin(mc);
                check(!ad.isMarrowScreenOpen(), "21 frame CMD_OPEN_SCREEN(0) closed Marrow screen");
                checkEq(2, mc.keyboardHandler.events.size(), "21 closing frame suppresses synthetic Escape tap");
                rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, 0L);
                frameOut[0] = 0;

                mc.screen = new PauseScreen21(true);
                ad.onTick(mc, HostAbi.MC_1_21_1);
                checkEq("1", b.configs.get("ui.mc_pause_screen"), "21 pause screen publishes ui.mc_pause_screen=1");
                int calls = b.setConfigCalls.get();
                ad.onTick(mc, HostAbi.MC_1_21_1);
                checkEq(calls, b.setConfigCalls.get(), "21 steady pause screen emits 0 extra setConfig calls");
                mc.screen = new PauseScreen21(false);
                ad.onTick(mc, HostAbi.MC_1_21_1);
                checkEq("0", b.configs.get("ui.mc_pause_screen"), "21 non-pause screen publishes ui.mc_pause_screen=0");
                ad.onScreenOverlay(new PauseScreen21(true), null, 0, 0, 0.0f, HostAbi.MC_1_21_1);
                checkEq("1", b.configs.get("ui.mc_pause_screen"), "21 onScreenOverlay updates ui.mc_pause_screen=1");

                // 2. Patch cache: duplicate reverse-map removal + recycled ID + same-epoch stale eviction.
                ComponentInternBridge cb = rt.componentBridge();
                Field fHost = HostSuite.privateField(MinecraftAdapter21.class, "hostPatchByMetaId");
                Field fMeta = HostSuite.privateField(MinecraftAdapter21.class, "metaIdByHostPatch");
                Map<Integer, Object> hostMap = (Map<Integer, Object>) fHost.get(ad);
                Map<Object, Integer> metaMap = (Map<Object, Integer>) fMeta.get(ad);
                Method mCache = MinecraftAdapter21.class.getDeclaredMethod("cacheHostPatch", int.class, Object.class, long.class);
                Method mEnc = MinecraftAdapter21.class.getDeclaredMethod("encodeComponentPatchReadOnly", Object.class);
                Method mInt = MinecraftAdapter21.class.getDeclaredMethod("internComponentPatch", Object.class);
                mCache.setAccessible(true);
                mEnc.setAccessible(true);
                mInt.setAccessible(true);

                Object patchA = new Object() { @Override public String toString() { return "patch-alpha-21"; } };
                Object patchB = new Object() { @Override public String toString() { return "patch-beta-21"; } };
                int idA = ((Integer) mInt.invoke(ad, patchA)).intValue();
                long ep0 = cb.clearEpoch();
                check(hostMap.get(Integer.valueOf(idA)) == patchA, "21 hostPatchByMetaId stores patchA");
                checkEq(Integer.valueOf(idA), metaMap.get(patchA), "21 metaIdByHostPatch stores patchA");
                mCache.invoke(ad, Integer.valueOf(idA), patchB, Long.valueOf(ep0));
                check(hostMap.get(Integer.valueOf(idA)) == patchB, "21 cacheHostPatch replaces host entry with patchB");
                checkEq(Integer.valueOf(idA), metaMap.get(patchB), "21 cacheHostPatch inserts patchB reverse entry");
                check(!metaMap.containsKey(patchA), "21 cacheHostPatch evicts stale reverse entry for prev patchA");

                // Stale-epoch recycled ID must not return recycled bytes or recycled ID.
                cb.clear();
                byte[] otherBytes = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                    ComponentInternBridge.ComponentEntry.present(
                        ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(77))));
                int recycled = cb.internCanonical(otherBytes);
                checkEq(idA, recycled, "21 bridge recycles metaId after clear");
                byte[] encB = (byte[]) mEnc.invoke(ad, patchB);
                check(encB != null && !Arrays.equals(otherBytes, encB),
                    "21 encodeComponentPatchReadOnly rejects recycled ID bytes after clear");
                // Re-populate stale mapping with wrong epoch by clearing again and interning otherBytes.
                int idB = ((Integer) mInt.invoke(ad, patchB)).intValue();
                check(idB != recycled, "21 internComponentPatch allocates distinct ID after clear instead of recycled ID");
                cb.clear();
                int recycled2 = cb.internCanonical(otherBytes);
                checkEq(idA, recycled2, "21 second clear recycles first ID");
                mCache.invoke(ad, Integer.valueOf(recycled2), patchA, Long.valueOf(ep0));
                check(!metaMap.containsKey(patchA), "21 cacheHostPatch ignores stale epoch insert");
                int reInternB = ((Integer) mInt.invoke(ad, patchB)).intValue();
                check(reInternB != recycled2, "21 internComponentPatch after second clear does not return recycled ID");

                // Same-epoch missing entry evicted cleanly.
                long curEp = cb.clearEpoch();
                Object patchGhost = new Object() { @Override public String toString() { return "patch-ghost-21"; } };
                mCache.invoke(ad, Integer.valueOf(9999), patchGhost, Long.valueOf(curEp));
                check(metaMap.containsKey(patchGhost), "21 ghost entry seeded");
                byte[] encGhost = (byte[]) mEnc.invoke(ad, patchGhost);
                check(encGhost != null, "21 encodeComponentPatchReadOnly encodes ghost patch");
                check(!metaMap.containsKey(patchGhost) && !hostMap.containsKey(Integer.valueOf(9999)),
                    "21 same-epoch missing entry evicted on read-only miss");
            } finally {
                ad.uninstall();
                rt.shutdown();
            }

            // 3. BlockColors & ItemColors from MCNT TBL_BLOCK map_color (0xRRGGBBAA -> 0xFFRRGGBB).
            W8Reg21.reset();
            byte[] mcnt = buildMcntV1(
                new String[] { "tint:purple_a", "tint:purple_b", "tint:plain" },
                new String[] { "tint:purple_a", "tint:plain" },
                new int[] { ItemDef88.ITEM_BLOCK_ITEM, ItemDef88.ITEM_BLOCK_ITEM },
                new int[] { 64, 64 },
                new int[] { 0, 2 });
            int blkOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
            Xxh64.putLe32(mcnt, blkOff + 0 * 48 + 44, 0x7F3FB2FF);
            Xxh64.putLe32(mcnt, blkOff + 1 * 48 + 44, 0x7F3FB2FF);
            Xxh64.putLe32(mcnt, blkOff + 2 * 48 + 44, 0);
            Path clot = writeClotWithMcnt(tmp.resolve("tint21.clot"), mcnt);

            List<MvEntry> base = new ArrayList<MvEntry>();
            base.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, iname(TintMc21.class)));
            base.add(rawClass(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, iname(W8Reg21.class)));
            base.add(rawClass("net/minecraft/core/Registry", iname(W8Reg21.class)));
            base.add(rawClass("net/minecraft/resources/ResourceLocation", iname(W8Rl21.class)));
            base.add(rawClass("net/minecraft/world/level/ItemLike", iname(TintItemLike21.class)));
            base.add(rawClass("net/minecraft/world/level/block/Block", iname(TintBlock21.class)));
            base.add(rawClass("net/minecraft/world/level/block/state/BlockBehaviour$Properties", iname(TintBp21.class)));
            base.add(rawClass("net/minecraft/world/item/Item", iname(TintItem21.class)));
            base.add(rawClass("net/minecraft/world/item/Item$Properties", iname(TintIp21.class)));
            base.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "BLOCK", "BLOCK", ldesc(W8Reg21.class)));
            base.add(rawField(Mc21PatchPlan.MOJANG_BUILT_IN_REGISTRIES, "ITEM", "ITEM", ldesc(W8Reg21.class)));
            base.add(rawMethod("net/minecraft/resources/ResourceLocation", "tryParse",
                "(Ljava/lang/String;)Lnet/minecraft/resources/ResourceLocation;", "tryParse", "(Ljava/lang/String;)" + ldesc(W8Rl21.class)));
            base.add(rawMethod("net/minecraft/core/Registry", "containsKey",
                "(Lnet/minecraft/resources/ResourceLocation;)Z", "containsKey", "(" + ldesc(W8Rl21.class) + ")Z"));
            base.add(rawMethod("net/minecraft/core/Registry", "register",
                "(Lnet/minecraft/core/Registry;Lnet/minecraft/resources/ResourceLocation;Ljava/lang/Object;)Ljava/lang/Object;",
                "register", "(" + ldesc(W8Reg21.class) + ldesc(W8Rl21.class) + "Ljava/lang/Object;)Ljava/lang/Object;"));
            base.add(rawMethod("net/minecraft/world/level/block/state/BlockBehaviour$Properties", "of",
                "()Lnet/minecraft/world/level/block/state/BlockBehaviour$Properties;", "of", "()" + ldesc(TintBp21.class)));

            List<MvEntry> withColors = new ArrayList<MvEntry>(base);
            withColors.add(rawClass("net/minecraft/client/color/block/BlockColor", iname(TintBlockColor21.class)));
            withColors.add(rawClass("net/minecraft/client/color/block/BlockColors", iname(TintBlockColors21.class)));
            withColors.add(rawClass("net/minecraft/client/color/item/ItemColor", iname(TintItemColor21.class)));
            withColors.add(rawClass("net/minecraft/client/color/item/ItemColors", iname(TintItemColors21.class)));
            withColors.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getBlockColors",
                "()Lnet/minecraft/client/color/block/BlockColors;", "getBlockColors", "()" + ldesc(TintBlockColors21.class)));
            withColors.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "itemColors", "itemColors", ldesc(TintItemColors21.class)));
            withColors.add(rawMethod("net/minecraft/client/color/block/BlockColors", "register",
                "(Lnet/minecraft/client/color/block/BlockColor;[Lnet/minecraft/world/level/block/Block;)V",
                "register", "(" + ldesc(TintBlockColor21.class) + "[" + ldesc(TintBlock21.class) + ")V"));
            withColors.add(rawMethod("net/minecraft/client/color/item/ItemColors", "register",
                "(Lnet/minecraft/client/color/item/ItemColor;[Lnet/minecraft/world/level/ItemLike;)V",
                "register", "(" + ldesc(TintItemColor21.class) + "[" + ldesc(TintItemLike21.class) + ")V"));

            ClassLoader tcl = MinecraftAdapter21Test.class.getClassLoader();
            Field fPcl = HostSuite.privateField(MinecraftAdapter21.class, "proxyClassLoader");
            Field fPbc = HostSuite.privateField(MinecraftAdapter21.class, "proxyBlockClass");
            Field fPbic = HostSuite.privateField(MinecraftAdapter21.class, "proxyBlockItemClass");
            Field fPic = HostSuite.privateField(MinecraftAdapter21.class, "proxyItemClass");

            // Unmapped BlockColors/ItemColors is a clean no-op, and loading mapped symbols retries cleanly.
            MockBackend bC = new MockBackend();
            HostCoreRuntime rtC = new HostCoreRuntime(bC, tmp.resolve("tint-cli"), HostAbi.MC_1_21_1, true, false, false);
            MinecraftAdapter21 adC = new MinecraftAdapter21(rtC);
            try {
                rtC.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, base));
                rtC.mountClots(Collections.singletonList(clot));
                fPcl.set(adC, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
                fPbc.set(adC, TintProxyBlock21.class);
                fPbic.set(adC, TintProxyBlockItem21.class);
                fPic.set(adC, TintProxyItem21.class);
                adC.onRegisterContent(HostAbi.MC_1_21_1);
                TintMc21 tmc = new TintMc21();
                TintBlockColors21 bcObj = new TintBlockColors21();
                TintItemColors21 icObj = new TintItemColors21();
                adC.onInit(tmc, HostAbi.MC_1_21_1);
                checkEq(0, bcObj.registerCalls, "21 unmapped BlockColors is no-op");
                checkEq(0, icObj.registerCalls, "21 unmapped ItemColors is no-op");
                check(!bC.configs.containsKey("ui.mc_pause_screen"), "21 unmapped isPauseScreen is no-op");

                // Load color mappings with null blockColors/itemColors -> defers until assigned.
                rtC.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, withColors));
                adC.onTick(tmc, HostAbi.MC_1_21_1);
                checkEq(0, bcObj.registerCalls, "21 null blockColors defers registration");

                tmc.blockColors = bcObj;
                tmc.setItemColors(icObj);
                adC.onTick(tmc, HostAbi.MC_1_21_1);
                TintBlock21 bPa = (TintBlock21) W8Reg21.BLOCK.byId.get("tint:purple_a");
                TintBlock21 bPb = (TintBlock21) W8Reg21.BLOCK.byId.get("tint:purple_b");
                TintBlock21 bPl = (TintBlock21) W8Reg21.BLOCK.byId.get("tint:plain");
                TintItem21 iPa = (TintItem21) W8Reg21.ITEM.byId.get("tint:purple_a");
                TintItem21 iPl = (TintItem21) W8Reg21.ITEM.byId.get("tint:plain");
                checkEq(1, bcObj.registerCalls, "21 same-color blocks grouped into 1 BlockColors.register call");
                check(bcObj.map.containsKey(bPa) && bcObj.map.containsKey(bPb), "21 dyed blocks registered");
                check(!bcObj.map.containsKey(bPl), "21 map_color==0 block skipped");
                checkEq(0xFF7F3FB2, bcObj.map.get(bPa).getColor(null, null, null, 0), "21 BlockColor tintIndex 0 ARGB");
                checkEq(-1, bcObj.map.get(bPa).getColor(null, null, null, 1), "21 BlockColor tintIndex 1 returns -1");
                checkEq(1, icObj.registerCalls, "21 ItemColors.register called once for grouped color");
                check(icObj.map.containsKey(iPa), "21 dyed block item registered in ItemColors");
                check(icObj.map.containsKey(bPb), "21 dyed block without BlockItem registered via ItemLike");
                check(!icObj.map.containsKey(iPl) && !icObj.map.containsKey(bPl), "21 plain item skipped");
                checkEq(0xFF7F3FB2, icObj.map.get(iPa).getColor(null, 0), "21 ItemColor tintIndex 0 ARGB");
                checkEq(-1, icObj.map.get(iPa).getColor(null, 1), "21 ItemColor tintIndex 1 returns -1");

                // Subsequent tick is idempotent.
                adC.onTick(tmc, HostAbi.MC_1_21_1);
                checkEq(1, bcObj.registerCalls, "21 BlockColors registration is idempotent");
                checkEq(1, icObj.registerCalls, "21 ItemColors registration is idempotent");
            } finally {
                adC.uninstall();
                rtC.shutdown();
            }

            // Dedicated server skips BlockColors/ItemColors.
            W8Reg21.reset();
            HostCoreRuntime rtS = new HostCoreRuntime(new MockBackend(), tmp.resolve("tint-srv"), HostAbi.MC_1_21_1, true, false, true);
            MinecraftAdapter21 adS = new MinecraftAdapter21(rtS);
            try {
                rtS.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, withColors));
                rtS.mountClots(Collections.singletonList(clot));
                fPcl.set(adS, new ProxyBlockFactory.ProxyChildClassLoader(tcl, tcl));
                fPbc.set(adS, TintProxyBlock21.class);
                fPbic.set(adS, TintProxyBlockItem21.class);
                fPic.set(adS, TintProxyItem21.class);
                TintMc21 tmc = new TintMc21();
                tmc.blockColors = new TintBlockColors21();
                tmc.setItemColors(new TintItemColors21());
                adS.onRegisterContent(HostAbi.MC_1_21_1);
                adS.onInit(tmc, HostAbi.MC_1_21_1);
                checkEq(0, tmc.blockColors.registerCalls, "21 dedicated server skips BlockColors");
                checkEq(0, tmc.peekItemColors().registerCalls, "21 dedicated server skips ItemColors");
            } finally {
                adS.uninstall();
                rtS.shutdown();
            }
        } finally {
            ProxyBlockFactory.resetRuntimeStateForTest();
            ProxyItemFactory.clearItemDefs();
            HostSuite.tryDeleteTree(tmp);
        }
    }

    static final class FakeMceState {
        final int id;
        FakeMceState(int id) { this.id = id; }
    }

    static final class FakeMceFluid {
        final FakeMceState legacy;
        FakeMceFluid(FakeMceState legacy) { this.legacy = legacy; }
        public FakeMceState g() { return legacy; }
    }

    static final class FakeMceIdMap {
        public int a(Object state) {
            return state instanceof FakeMceState ? ((FakeMceState) state).id : -1;
        }
    }

    static final class FakeMceBlock {
        public static final FakeMceIdMap REG = new FakeMceIdMap();
    }

    static final class FakeMceMesh {
        final int vertices;
        FakeMceMesh(int vertices) { this.vertices = vertices; }
    }

    static final class FakeMceBufferBuilder {
        private int f;
        boolean throwOnBuild;
        boolean returnNullOnBuild;
        int buildCalls;
        void emit(int count) { f += count; }
        public FakeMceMesh a() {
            buildCalls++;
            if (throwOnBuild) {
                throw new IllegalStateException("boom-build");
            }
            if (returnNullOnBuild || f == 0) {
                return null;
            }
            return new FakeMceMesh(f);
        }
    }

    static final class FakeMceDispatcher {
        int liquidCalls;
        int batchedCalls;
        boolean throwOnBatched;
        public void renderLiq(Object pos, Object level, Object consumer, Object blockState, Object fluidState) {
            liquidCalls++;
            ((FakeMceBufferBuilder) consumer).emit(4);
        }
        public void renderBat(
            Object blockState, Object pos, Object level, Object pose, Object consumer, boolean checkSides, Object rand
        ) {
            batchedCalls++;
            if (throwOnBatched) {
                throw new IllegalArgumentException("boom-batched");
            }
            ((FakeMceBufferBuilder) consumer).emit(4);
        }
    }

    static final class FakeMceVertexBuffer {
        private int d;
        FakeMceVertexBuffer(int vaoId) { this.d = vaoId; }
    }

    static final class RecordingSidecarGl implements VanillaChunkEntityAttrib21.SidecarGl {
        int nextBuf = 100;
        int boundVao = 7;
        int boundArrayBuf = 9;
        final Map<Integer, byte[]> buffers = new LinkedHashMap<Integer, byte[]>();
        final Map<Integer, Boolean> vaoAttrib5 = new LinkedHashMap<Integer, Boolean>();
        final Map<Integer, Integer> vaoAttrib5Vbo = new LinkedHashMap<Integer, Integer>();
        final java.util.Set<Integer> liveVaos = new java.util.HashSet<Integer>();
        int genCalls;
        int deleteCalls;
        int lastAttrSize;
        int lastAttrType;
        boolean lastAttrNorm;
        int lastAttrStride;
        long lastAttrOffset;

        @Override public int genBuffers() {
            genCalls++;
            int id = nextBuf++;
            buffers.put(Integer.valueOf(id), new byte[0]);
            return id;
        }
        @Override public void deleteBuffers(int buffer) {
            deleteCalls++;
            buffers.remove(Integer.valueOf(buffer));
        }
        @Override public void bindBuffer(int target, int buffer) {
            if (target == VanillaChunkEntityAttrib21.GL_ARRAY_BUFFER) {
                boundArrayBuf = buffer;
            }
        }
        @Override public void bufferData(int target, ByteBuffer data, int usage) {
            byte[] copy = new byte[data.remaining()];
            data.duplicate().get(copy);
            buffers.put(Integer.valueOf(boundArrayBuf), copy);
        }
        @Override public void bindVertexArray(int vao) { boundVao = vao; }
        @Override public boolean isVertexArray(int vao) { return liveVaos.contains(Integer.valueOf(vao)); }
        @Override public void enableVertexAttribArray(int index) {
            if (index == VanillaChunkEntityAttrib21.ATTR_LOC_MC_ENTITY) {
                vaoAttrib5.put(Integer.valueOf(boundVao), Boolean.TRUE);
            }
        }
        @Override public void disableVertexAttribArray(int index) {
            if (index == VanillaChunkEntityAttrib21.ATTR_LOC_MC_ENTITY) {
                vaoAttrib5.put(Integer.valueOf(boundVao), Boolean.FALSE);
            }
        }
        @Override public void vertexAttribPointer(
            int index, int size, int type, boolean normalized, int stride, long pointerOffset
        ) {
            if (index == VanillaChunkEntityAttrib21.ATTR_LOC_MC_ENTITY) {
                lastAttrSize = size;
                lastAttrType = type;
                lastAttrNorm = normalized;
                lastAttrStride = stride;
                lastAttrOffset = pointerOffset;
                vaoAttrib5Vbo.put(Integer.valueOf(boundVao), Integer.valueOf(boundArrayBuf));
            }
        }
        @Override public int getInteger(int pname) {
            if (pname == VanillaChunkEntityAttrib21.GL_VERTEX_ARRAY_BINDING) {
                return boundVao;
            }
            if (pname == VanillaChunkEntityAttrib21.GL_ARRAY_BUFFER_BINDING) {
                return boundArrayBuf;
            }
            return 0;
        }
    }

    private static void testVanillaChunkEntityAttrib21EndToEndWiring() throws Exception {
        // 1. Partial mappings fail closed without adding incomplete supplemental plans.
        List<MvEntry> partial = new ArrayList<MvEntry>();
        partial.add(rawClass(Mc21PatchPlan.MOJANG_SECTION_COMPILER, "sc"));
        partial.add(rawMethod(Mc21PatchPlan.MOJANG_SECTION_COMPILER, "compile",
            Mc21PatchPlan.DESC_SECTION_COMPILE, "a", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"));
        partial.add(rawClass(Mc21PatchPlan.MOJANG_VERTEX_BUFFER, iname(FakeMceVertexBuffer.class)));
        partial.add(rawMethod(Mc21PatchPlan.MOJANG_VERTEX_BUFFER, "upload",
            Mc21PatchPlan.DESC_VERTEX_BUFFER_UPLOAD, "a", "(Ljava/lang/Object;)V"));
        Mc21PatchPlan partialPlan = Mc21PatchPlan.resolve(
            SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, partial)), false, false, null);
        checkEq(0, partialPlan.targetClassCount(), "partial MVMAP leaves targetClassCount == 0");
        checkEq(0, partialPlan.auxiliaryClassPlans().size(), "partial MVMAP leaves auxiliaryClassPlans == 0");
        check(partialPlan.supplementalClassPlanByMojang(Mc21PatchPlan.MOJANG_SECTION_COMPILER) == null,
            "partial SectionCompiler mapping fails closed");
        check(partialPlan.supplementalClassPlanByMojang(Mc21PatchPlan.MOJANG_VERTEX_BUFFER) == null,
            "partial VertexBuffer mapping (missing close) fails closed");

        // 2. Full fixture mappings for SectionCompiler, BufferBuilder, VertexBuffer, FluidState, Block, IdMap.
        List<MvEntry> entries = new ArrayList<MvEntry>();
        String dispName = iname(FakeMceDispatcher.class);
        String bbName = iname(FakeMceBufferBuilder.class);
        String meshName = iname(FakeMceMesh.class);
        String vbName = iname(FakeMceVertexBuffer.class);
        String fluidName = iname(FakeMceFluid.class);
        String stateName = iname(FakeMceState.class);
        String blkName = iname(FakeMceBlock.class);
        String idMapName = iname(FakeMceIdMap.class);
        entries.add(rawClass(Mc21PatchPlan.MOJANG_SECTION_COMPILER, "sc"));
        entries.add(rawMethod(Mc21PatchPlan.MOJANG_SECTION_COMPILER, "compile",
            Mc21PatchPlan.DESC_SECTION_COMPILE, "a", "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"));
        entries.add(rawClass(Mc21PatchPlan.MOJANG_BLOCK_RENDER_DISPATCHER, dispName));
        entries.add(rawMethod(Mc21PatchPlan.MOJANG_BLOCK_RENDER_DISPATCHER, "renderLiquid",
            Mc21PatchPlan.DESC_RENDER_LIQUID, "renderLiq",
            "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V"));
        entries.add(rawMethod(Mc21PatchPlan.MOJANG_BLOCK_RENDER_DISPATCHER, "renderBatched",
            Mc21PatchPlan.DESC_RENDER_BATCHED, "renderBat",
            "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;ZLjava/lang/Object;)V"));
        entries.add(rawClass(Mc21PatchPlan.MOJANG_BUFFER_BUILDER, bbName));
        entries.add(rawField(Mc21PatchPlan.MOJANG_BUFFER_BUILDER, "vertices", "f", "I"));
        entries.add(rawMethod(Mc21PatchPlan.MOJANG_BUFFER_BUILDER, "build",
            Mc21PatchPlan.DESC_BUFFER_BUILDER_BUILD, "a", "()L" + meshName + ";"));
        entries.add(rawClass(Mc21PatchPlan.MOJANG_VERTEX_BUFFER, vbName));
        entries.add(rawField(Mc21PatchPlan.MOJANG_VERTEX_BUFFER, "arrayObjectId", "d", "I"));
        entries.add(rawMethod(Mc21PatchPlan.MOJANG_VERTEX_BUFFER, "upload",
            Mc21PatchPlan.DESC_VERTEX_BUFFER_UPLOAD, "a", "(L" + meshName + ";)V"));
        entries.add(rawMethod(Mc21PatchPlan.MOJANG_VERTEX_BUFFER, "close", "()V", "close", "()V"));
        entries.add(rawClass(Mc21PatchPlan.MOJANG_FLUID_STATE, fluidName));
        entries.add(rawMethod(Mc21PatchPlan.MOJANG_FLUID_STATE, "createLegacyBlock",
            Mc21PatchPlan.DESC_FLUID_CREATE_LEGACY_BLOCK, "g", "()L" + stateName + ";"));
        entries.add(rawClass(Mc21PatchPlan.MOJANG_BLOCK, blkName));
        entries.add(rawField(Mc21PatchPlan.MOJANG_BLOCK, "BLOCK_STATE_REGISTRY", "REG", "L" + idMapName + ";"));
        entries.add(rawClass("net/minecraft/core/IdMap", idMapName));
        entries.add(rawMethod("net/minecraft/core/IdMap", "getId", "(Ljava/lang/Object;)I", "a", "(Ljava/lang/Object;)I"));

        Path tmp = Files.createTempDirectory("marrow-mce21-");
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp, HostAbi.MC_1_21_1, true, false, false);
        RecordingSidecarGl gl = new RecordingSidecarGl();
        final AtomicInteger rebuilds = new AtomicInteger();
        MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
        try {
            rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, entries));
            rt.init(0L);
            rt.setChunkRebuildListener(new Runnable() {
                @Override public void run() { rebuilds.incrementAndGet(); }
            });
            ad.setChunkEntityGlForTest(gl);
            ad.install();

            // Inactive fast path: no manager created, upload gate false, underlying calls execute untouched.
            check(ad.chunkEntityAttribForTest() == null, "no VanillaChunkEntityAttrib21 before LUT activates");
            check(!MarrowBridge.chunkEntityUploadActive, "upload gate false while inactive");
            FakeMceDispatcher disp = new FakeMceDispatcher();
            FakeMceBufferBuilder bb0 = new FakeMceBufferBuilder();
            FakeMceState water = new FakeMceState(2);
            FakeMceState grass = new FakeMceState(3);
            FakeMceState slab = new FakeMceState(4);
            FakeMceState custom = new FakeMceState(5);
            FakeMceFluid waterFluid = new FakeMceFluid(water);
            MarrowBridge.redirectSectionRenderBatched(disp, grass, null, null, null, bb0, true, null);
            Object mesh0 = MarrowBridge.redirectSectionBuildMesh(bb0);
            checkEq(1, disp.batchedCalls, "inactive renderBatched forwarded");
            checkEq(1, bb0.buildCalls, "inactive buildMesh forwarded");
            check(mesh0 instanceof FakeMceMesh, "inactive buildMesh returns MeshData");
            checkEq(0, gl.genCalls, "inactive path creates zero GL buffers");

            // Activate shader pack LUT (2 -> 32000, 3 -> 10005, 4 -> 0, 5 -> 50000).
            byte[] meta = new byte[HostAbi.SHADER_PACK_META_BYTES];
            Xxh64.putLe32(meta, 0, 32000);
            Xxh64.putLe32(meta, 8, 1);
            Xxh64.putLe32(meta, 12, 3);
            byte[] lut = new byte[12];
            lut[4] = (byte) (32000 & 0xFF); lut[5] = (byte) ((32000 >>> 8) & 0xFF);
            lut[6] = (byte) (10005 & 0xFF); lut[7] = (byte) ((10005 >>> 8) & 0xFF);
            lut[10] = (byte) (50000 & 0xFF); lut[11] = (byte) ((50000 >>> 8) & 0xFF);
            b.shaderPackMetaResponse = meta;
            b.shaderBlockEntityLutResponse = lut;
            check(rt.pollShaderPackMeta(), "pollShaderPackMeta activates LUT");
            VanillaChunkEntityAttrib21 mgr = ad.chunkEntityAttribForTest();
            check(mgr != null && mgr.hasActiveLut(), "VanillaChunkEntityAttrib21 created with active LUT");
            checkEq(1, mgr.lutEpoch(), "manager LUT epoch == 1");
            check(MarrowBridge.chunkEntityUploadActive, "upload gate true while LUT active");
            ad.onFrameBegin(null);
            checkEq(1, rebuilds.get(), "allChanged triggered on LUT empty -> populated");

            // Record waterlogged slab fluid (uses fluidState.createLegacyBlock() -> 32000),
            // grass (10005), unmapped slab (0), and unsigned high u16 custom block (50000).
            FakeMceBufferBuilder bb1 = new FakeMceBufferBuilder();
            MarrowBridge.redirectSectionRenderLiquid(disp, null, null, bb1, slab, waterFluid);
            MarrowBridge.redirectSectionRenderBatched(disp, grass, null, null, null, bb1, true, null);
            MarrowBridge.redirectSectionRenderBatched(disp, slab, null, null, null, bb1, true, null);
            MarrowBridge.redirectSectionRenderBatched(disp, custom, null, null, null, bb1, true, null);
            Object mesh1 = MarrowBridge.redirectSectionBuildMesh(bb1);
            check(mesh1 instanceof FakeMceMesh && ((FakeMceMesh) mesh1).vertices == 16, "built 16-vertex mesh");
            checkEq(1, mgr.pendingMeshCount(), "1 pending staged mesh");

            // Upload onto VAO 42 and verify GL binding, pointer, saved state restoration, and bytes.
            gl.liveVaos.add(Integer.valueOf(42));
            FakeMceVertexBuffer vb1 = new FakeMceVertexBuffer(42);
            MarrowBridge.onVertexBufferUploadHead(vb1, mesh1);
            MarrowBridge.onVertexBufferUploadTail(vb1);
            checkEq(0, mgr.pendingMeshCount(), "staged mesh consumed on upload");
            checkEq(1, mgr.trackedCount(), "1 tracked VAO");
            checkEq(7, gl.boundVao, "caller VAO binding restored");
            checkEq(9, gl.boundArrayBuf, "caller GL_ARRAY_BUFFER binding restored");
            checkEq(Boolean.TRUE, gl.vaoAttrib5.get(Integer.valueOf(42)), "attrib 5 enabled on VAO 42");
            checkEq(1, gl.lastAttrSize, "attrib 5 size == 1");
            checkEq(VanillaChunkEntityAttrib21.GL_UNSIGNED_SHORT, gl.lastAttrType, "attrib 5 GL_UNSIGNED_SHORT");
            check(!gl.lastAttrNorm, "attrib 5 normalized == false");
            checkEq(2, gl.lastAttrStride, "attrib 5 stride == 2");
            checkEq(0L, gl.lastAttrOffset, "attrib 5 offset == 0");
            int vbo1 = mgr.bufferIdForOwner(vb1);
            byte[] uploaded = gl.buffers.get(Integer.valueOf(vbo1));
            check(uploaded != null && uploaded.length == 32, "uploaded 16 * 2 = 32 bytes");
            ByteBuffer ubb = ByteBuffer.wrap(uploaded).order(ByteOrder.nativeOrder());
            checkEq(32000, ubb.getShort(0) & 0xFFFF, "fluid vertex 0 == 32000");
            checkEq(32000, ubb.getShort(6) & 0xFFFF, "fluid vertex 3 == 32000");
            checkEq(10005, ubb.getShort(8) & 0xFFFF, "grass vertex 4 == 10005");
            checkEq(0, ubb.getShort(16) & 0xFFFF, "unmapped slab vertex 8 == 0");
            checkEq(50000, ubb.getShort(24) & 0xFFFF, "custom vertex 12 == 50000");

            // Close vb1 deletes its sidecar VBO.
            MarrowBridge.onVertexBufferClose(vb1);
            checkEq(0, mgr.trackedCount(), "close released vb1");
            check(!gl.buffers.containsKey(Integer.valueOf(vbo1)), "vb1 VBO deleted");

            // Off-render-thread close defers release until onFrameBegin on the render thread.
            gl.liveVaos.add(Integer.valueOf(43));
            final FakeMceVertexBuffer vb2 = new FakeMceVertexBuffer(43);
            FakeMceBufferBuilder bb2 = new FakeMceBufferBuilder();
            MarrowBridge.redirectSectionRenderBatched(disp, grass, null, null, null, bb2, true, null);
            Object mesh2 = MarrowBridge.redirectSectionBuildMesh(bb2);
            MarrowBridge.onVertexBufferUploadHead(vb2, mesh2);
            MarrowBridge.onVertexBufferUploadTail(vb2);
            int delBefore = gl.deleteCalls;
            Thread worker = new Thread(new Runnable() {
                @Override public void run() { MarrowBridge.onVertexBufferClose(vb2); }
            });
            worker.start();
            worker.join(HostSuite.HANG_SECONDS * 1_000L);
            checkEq(delBefore, gl.deleteCalls, "off-thread close does not call glDeleteBuffers off-thread");
            ad.onFrameBegin(null);
            checkEq(delBefore + 1, gl.deleteCalls, "onFrameBegin drains deferred off-thread close");
            checkEq(0, mgr.trackedCount(), "deferred release cleared trackedCount");

            // World unload calls releaseAll (disables attrib 5 on live VAO, keeps manager open & LUT active).
            gl.liveVaos.add(Integer.valueOf(44));
            FakeMceVertexBuffer vb3 = new FakeMceVertexBuffer(44);
            FakeMceBufferBuilder bb3 = new FakeMceBufferBuilder();
            MarrowBridge.redirectSectionRenderBatched(disp, grass, null, null, null, bb3, true, null);
            Object mesh3 = MarrowBridge.redirectSectionBuildMesh(bb3);
            MarrowBridge.onVertexBufferUploadHead(vb3, mesh3);
            MarrowBridge.onVertexBufferUploadTail(vb3);
            ad.onWorldUnload();
            checkEq(0, mgr.trackedCount(), "onWorldUnload released tracked VBOs");
            checkEq(Boolean.FALSE, gl.vaoAttrib5.get(Integer.valueOf(44)), "onWorldUnload disabled attrib 5 on VAO 44");
            check(!mgr.isClosed() && mgr.hasActiveLut(), "onWorldUnload keeps manager open and LUT active");

            // Pack deactivation (empty LUT) releases VBOs, clears upload gate, latches rebuild.
            gl.liveVaos.add(Integer.valueOf(45));
            FakeMceVertexBuffer vb4 = new FakeMceVertexBuffer(45);
            FakeMceBufferBuilder bb4 = new FakeMceBufferBuilder();
            MarrowBridge.redirectSectionRenderBatched(disp, grass, null, null, null, bb4, true, null);
            Object mesh4 = MarrowBridge.redirectSectionBuildMesh(bb4);
            MarrowBridge.onVertexBufferUploadHead(vb4, mesh4);
            MarrowBridge.onVertexBufferUploadTail(vb4);
            b.shaderPackMetaResponse = null;
            rt.pollShaderPackMeta();
            checkEq(0, mgr.trackedCount(), "deactivation released vb4");
            check(!mgr.hasActiveLut(), "deactivation cleared LUT");
            check(!MarrowBridge.chunkEntityUploadActive, "deactivation cleared upload gate");
            ad.onFrameBegin(null);
            checkEq(2, rebuilds.get(), "allChanged triggered on LUT populated -> empty");

            // Exception propagation preserves Minecraft exceptions and discards aborted builders.
            b.shaderPackMetaResponse = meta;
            rt.pollShaderPackMeta();
            disp.throwOnBatched = true;
            boolean caughtBat = false;
            try {
                MarrowBridge.redirectSectionRenderBatched(disp, grass, null, null, null, new FakeMceBufferBuilder(), true, null);
            } catch (IllegalArgumentException expected) {
                caughtBat = "boom-batched".equals(expected.getMessage());
            }
            disp.throwOnBatched = false;
            check(caughtBat, "renderBatched exception rethrown verbatim");

            FakeMceBufferBuilder bbErr = new FakeMceBufferBuilder();
            MarrowBridge.redirectSectionRenderBatched(disp, grass, null, null, null, bbErr, true, null);
            bbErr.throwOnBuild = true;
            boolean caughtBuild = false;
            try {
                MarrowBridge.redirectSectionBuildMesh(bbErr);
            } catch (IllegalStateException expected) {
                caughtBuild = "boom-build".equals(expected.getMessage());
            }
            check(caughtBuild, "buildMesh exception rethrown verbatim");
            checkEq(0, mgr.pendingMeshCount(), "aborted buildMesh staged nothing");

            // onShutdown closes manager and releases remaining VBOs.
            gl.liveVaos.add(Integer.valueOf(46));
            FakeMceVertexBuffer vb5 = new FakeMceVertexBuffer(46);
            FakeMceBufferBuilder bb5 = new FakeMceBufferBuilder();
            MarrowBridge.redirectSectionRenderBatched(disp, grass, null, null, null, bb5, true, null);
            Object mesh5 = MarrowBridge.redirectSectionBuildMesh(bb5);
            MarrowBridge.onVertexBufferUploadHead(vb5, mesh5);
            MarrowBridge.onVertexBufferUploadTail(vb5);
            ad.onShutdown(null);
            check(mgr.isClosed(), "onShutdown closed VanillaChunkEntityAttrib21");
            check(ad.chunkEntityAttribForTest() == null, "onShutdown cleared manager reference");
            check(gl.buffers.isEmpty(), "zero leaked sidecar GL buffers after onShutdown");
            check(!MarrowBridge.chunkEntityUploadActive, "upload gate false after onShutdown");

            // After uninstall, fallback invoker still runs underlying renderBatched for in-flight workers.
            ad.uninstall();
            check(MarrowBridge.chunkEntityHook21 == null, "uninstall cleared chunkEntityHook21");
            int batBefore = disp.batchedCalls;
            MarrowBridge.redirectSectionRenderBatched(disp, grass, null, null, null, new FakeMceBufferBuilder(), true, null);
            checkEq(batBefore + 1, disp.batchedCalls, "fallback invoker runs renderBatched after uninstall");

            // Full onFrameBegin -> onShaderFrameBegin -> syncShaderStageFbosLocked auto-sync path.
            MockBackend bLive = new MockBackend();
            HostCoreRuntime rtLive = new HostCoreRuntime(
                bLive, tmp.resolve("live-sync"), HostAbi.MC_1_21_1, true, false, false);
            RecordingSidecarGl glLive = new RecordingSidecarGl();
            MinecraftAdapter21 adLive = new MinecraftAdapter21(rtLive);
            try {
                rtLive.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, entries));
                rtLive.setGbufferGlCallbacksForTest(new V9ShadowGl());
                rtLive.init(1L);
                adLive.setChunkEntityGlForTest(glLive);
                adLive.install();
                int[] progs = new int[ShaderGbufferBridge.STAGE_TABLE_SIZE];
                progs[ShaderGbufferBridge.STAGE_GBUFFERS_TERRAIN] = 15;
                byte[] stateOn = new byte[HostAbi.SHADER_STATE_WIRE_BYTES];
                NativeShaderBridge.ShaderState.encode(
                    true, HostAbi.SHADER_STATE_FLAG_GBUFFERS, 1024, 15, 0, 0, progs, stateOn, 0);
                bLive.shaderStateResponse = stateOn;
                bLive.shaderPackMetaResponse = meta;
                bLive.shaderBlockEntityLutResponse = lut;
                adLive.onFrameBegin(null);
                VanillaChunkEntityAttrib21 liveMgr = adLive.chunkEntityAttribForTest();
                check(liveMgr != null && liveMgr.hasActiveLut(), "onFrameBegin auto-synced LUT via onShaderFrameBegin");
                adLive.onFrameEnd(null);
                bLive.shaderStateResponse = null;
                adLive.onFrameBegin(null);
                check(!liveMgr.hasActiveLut(), "onFrameBegin cleared LUT when shader state disabled");
                adLive.onFrameEnd(null);
            } finally {
                adLive.uninstall();
                rtLive.shutdown();
            }
        } finally {
            ad.uninstall();
            MarrowBridge.setSectionCompilerFallback21(null);
            rt.shutdown();
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class F2Dir21 {
        public final int id3d;
        public F2Dir21(int id3d) { this.id3d = id3d; }
        public int get3DDataValue() { return id3d; }
    }
    public static final class F2Pos21 {
        public final long packed;
        public F2Pos21(int x, int y, int z) { this.packed = WorldEventGate.packBlockPos(x, y, z); }
        public long asLong() { return packed; }
    }
    public static final class F2Level21 {
        public boolean isClientSide;
    }
    public static final class F2Uoc21 {
        public final F2Level21 level;
        public final F2Pos21 pos;
        public final F2Dir21 face;
        public F2Uoc21(F2Level21 level, F2Pos21 pos, F2Dir21 face) {
            this.level = level; this.pos = pos; this.face = face;
        }
        public F2Level21 getLevel() { return level; }
        public F2Pos21 getClickedPos() { return pos; }
        public F2Dir21 getClickedFace() { return face; }
    }
    public static final class F2State21 {
        private final String s;
        public F2State21(String s) { this.s = s; }
        @Override public String toString() { return s; }
    }
    public static final class F2IdMapper21 {
        public final List<F2State21> items = new ArrayList<F2State21>();
        public int size() { return items.size(); }
        public Object byId(int i) { return items.get(i); }
    }
    public static final class F2Block21 {
        public static final F2IdMapper21 REG = new F2IdMapper21();
    }
    public static final class F2Screen21 {}
    public static final class F2Gfx21 {
        public int flushes;
        public void flush() { flushes++; }
    }
    public static final class F2Mc21 {
        public F2Screen21 screen;
    }

    private static void testPlacementFaceOverlayInputAndBlockStates21() throws Exception {
        checkEq("minecraft:oak_leaves[distance=7,persistent=true]",
            MinecraftAdapter21.formatBlockStateStringRaw(null, "Block{minecraft:oak_leaves}[distance=7,persistent=true]"),
            "formatBlockStateStringRaw strips Block{} and keeps properties");
        checkEq("minecraft:stone",
            MinecraftAdapter21.formatBlockStateStringRaw("minecraft:stone", "Block{other}[a=1]".substring(0, 12)),
            "formatBlockStateStringRaw prefers resolved blockId");
        checkEq("minecraft:air",
            MinecraftAdapter21.formatBlockStateStringRaw(null, "minecraft:air\r\n"),
            "formatBlockStateStringRaw strips CR/LF");

        F2Block21.REG.items.clear();
        F2Block21.REG.items.add(new F2State21("Block{minecraft:air}"));
        F2Block21.REG.items.add(new F2State21("Block{minecraft:water}[level=0]"));
        F2Block21.REG.items.add(new F2State21("Block{minecraft:oak_leaves}[distance=7,persistent=true]"));

        List<MvEntry> entries = new ArrayList<MvEntry>();
        String cDir = iname(F2Dir21.class);
        String cPos = iname(F2Pos21.class);
        String cLvl = iname(F2Level21.class);
        String cUoc = iname(F2Uoc21.class);
        String cBlk = iname(F2Block21.class);
        String cIm = iname(F2IdMapper21.class);
        String cMc = iname(F2Mc21.class);
        String cScr = iname(F2Screen21.class);
        String cGfx = iname(F2Gfx21.class);
        entries.add(rawClass("net/minecraft/core/Direction", cDir));
        entries.add(rawMethod("net/minecraft/core/Direction", "get3DDataValue", "()I", "get3DDataValue", "()I"));
        entries.add(rawClass(Mc21PatchPlan.MOJANG_BLOCK_POS, cPos));
        entries.add(rawMethod(Mc21PatchPlan.MOJANG_BLOCK_POS, "asLong", "()J", "asLong", "()J"));
        entries.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, cLvl));
        entries.add(rawField(Mc21PatchPlan.MOJANG_LEVEL, "isClientSide", "isClientSide", "Z"));
        entries.add(rawClass("net/minecraft/world/item/context/UseOnContext", cUoc));
        entries.add(rawMethod("net/minecraft/world/item/context/UseOnContext", "getLevel",
            "()L" + Mc21PatchPlan.MOJANG_LEVEL + ";", "getLevel", "()L" + cLvl + ";"));
        entries.add(rawMethod("net/minecraft/world/item/context/UseOnContext", "getClickedPos",
            "()L" + Mc21PatchPlan.MOJANG_BLOCK_POS + ";", "getClickedPos", "()L" + cPos + ";"));
        entries.add(rawMethod("net/minecraft/world/item/context/UseOnContext", "getClickedFace",
            "()Lnet/minecraft/core/Direction;", "getClickedFace", "()L" + cDir + ";"));
        entries.add(rawClass("net/minecraft/world/level/block/Block", cBlk));
        entries.add(rawField("net/minecraft/world/level/block/Block", "BLOCK_STATE_REGISTRY", "REG", "L" + cIm + ";"));
        entries.add(rawClass("net/minecraft/core/IdMapper", cIm));
        entries.add(rawMethod("net/minecraft/core/IdMapper", "size", "()I", "size", "()I"));
        entries.add(rawMethod("net/minecraft/core/IdMapper", "byId", "(I)Ljava/lang/Object;", "byId", "(I)Ljava/lang/Object;"));
        entries.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, cMc));
        entries.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "screen", "screen", "L" + cScr + ";"));
        entries.add(rawClass("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen", cScr));
        entries.add(rawClass(Mc21PatchPlan.MOJANG_GUI_GRAPHICS, cGfx));
        entries.add(rawMethod(Mc21PatchPlan.MOJANG_GUI_GRAPHICS, "flush", "()V", "flush", "()V"));

        Path tmp = Files.createTempDirectory("marrow-f2-21-");
        MockBackend b = new MockBackend();
        final List<Integer> placeFaces = new ArrayList<Integer>();
        final AtomicInteger hudCalls = new AtomicInteger();
        b.hooksMask = HostAbi.HOOK_BLOCK_PLACE | HostAbi.HOOK_HUD_2D | HostAbi.HOOK_INPUT;
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_BLOCK_PLACE) {
                    placeFaces.add(Integer.valueOf(frame.getInt(HostAbi.HF_CLICKED_FACE)));
                } else if (hookBit == HostAbi.HOOK_HUD_2D) {
                    hudCalls.incrementAndGet();
                } else if (hookBit == HostAbi.HOOK_INPUT) {
                    return b.nextOutFlags;
                }
                return 0;
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("cli"), HostAbi.MC_1_21_1, true, false, false);
        MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
        try {
            rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, entries));
            rt.init(1L);
            ad.install();
            F2Mc21 mc = new F2Mc21();
            ad.onInit(mc, HostAbi.MC_1_21_1);
            String desc1 = b.configs.get("shader.block_states_region");
            check(desc1 != null && desc1.indexOf(':') > 0, "1.21.1 onInit publishes shader.block_states_region");
            int calls1 = b.setConfigCalls.get();
            ad.onInit(mc, HostAbi.MC_1_21_1);
            checkEq(calls1, b.setConfigCalls.get(), "1.21.1 skips duplicate shader.block_states_region publish");
            // Grow registry size -> re-publishes once.
            F2Block21.REG.items.add(new F2State21("Block{minecraft:stone}"));
            ad.onRegisterContent(HostAbi.MC_1_21_1);
            String desc2 = b.configs.get("shader.block_states_region");
            check(desc2 != null && !desc2.equals(desc1), "1.21.1 re-publishes when BLOCK_STATE_REGISTRY grows");

            // Placement face via BlockItem.place -> EV_BLOCK_PLACE AND via PlacementHandler -> onBlockPlace.
            F2Level21 lvl = new F2Level21();
            F2Pos21 p1 = new F2Pos21(4, 64, 5);
            ad.onBlockEvent(HostAbi.EV_BLOCK_PLACE, new Object(), new F2Uoc21(lvl, p1, new F2Dir21(5)), null, null, HostAbi.MC_1_21_1);
            check(placeFaces.size() >= 1 && placeFaces.get(placeFaces.size() - 1).intValue() == 5,
                "1.21.1 EV_BLOCK_PLACE carries clicked face 5 (EAST)");

            F2Pos21 p2 = new F2Pos21(8, 64, 9);
            F2State21 baseSt = new F2State21("Block{test:imp}");
            ProxyBlockFactory.getStateForPlacement(new Object(), 1, baseSt, new F2Uoc21(lvl, p2, new F2Dir21(3)), HostAbi.MC_1_21_1);
            ad.onBlockPlace(1, baseSt, lvl, p2, null, null, HostAbi.MC_1_21_1);
            check(placeFaces.get(placeFaces.size() - 1).intValue() == 3,
                "1.21.1 onBlockPlace carries clicked face 3 (SOUTH) from PlacementHandler");

            // Cancelled mouse press over open vanilla screen suppresses matching release.
            mc.screen = new F2Screen21();
            ad.onFrameBegin(mc);
            b.nextOutFlags = HostAbi.OUT_CANCEL_EVENT;
            check(ad.onMouseButton(0L, 0, InputDpiNormalizer.KEY_ACTION_PRESS, 0), "cancelled press vetoed");
            b.nextOutFlags = 0;
            check(ad.onMouseButton(0L, 0, InputDpiNormalizer.KEY_ACTION_RELEASE, 0),
                "matching release suppressed after cancelled press over vanilla screen");
            check(!ad.onMouseButton(0L, 0, InputDpiNormalizer.KEY_ACTION_RELEASE, 0),
                "subsequent unmatched release not suppressed");

            // Cancelled KEY_E over open vanilla screen returns true.
            b.nextOutFlags = HostAbi.OUT_CANCEL_EVENT;
            check(ad.onKey(0L, 69, 18, InputDpiNormalizer.KEY_ACTION_PRESS, 0), "cancelled KEY_E vetoed");
            b.nextOutFlags = 0;

            // onScreenOverlay after onHud in same frame for AbstractContainerScreen flushes and re-dispatches HUD.
            hudCalls.set(0);
            ad.onHud(mc, 0.5f, HostAbi.MC_1_21_1);
            checkEq(1, hudCalls.get(), "onHud dispatched HOOK_HUD_2D");
            F2Gfx21 gfx = new F2Gfx21();
            ad.onScreenOverlay(mc.screen, gfx, 10, 10, 0.5f, HostAbi.MC_1_21_1);
            checkEq(1, gfx.flushes, "onScreenOverlay flushed GuiGraphics before overlay HUD");
            checkEq(2, hudCalls.get(), "onScreenOverlay re-dispatched HOOK_HUD_2D above AbstractContainerScreen");
        } finally {
            ad.uninstall();
            rt.shutdown();
            ProxyBlockFactory.resetRuntimeStateForTest();
            HostSuite.tryDeleteTree(tmp);
        }
        checkEq("", b.configs.get("shader.block_states_region"), "1.21.1 shutdown clears shader.block_states_region");
    }

    private static void checkEq(long expected, long actual, String msg) {
        check(expected == actual, msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    public static final class V4Rt21 {
        public static final V4Rt21 SOLID = new V4Rt21();
        public static final V4Rt21 CUTOUT_MIPPED = new V4Rt21();
        public static final V4Rt21 CUTOUT = new V4Rt21();
        public static final V4Rt21 TRANSLUCENT = new V4Rt21();
        public static final V4Rt21 TRIPWIRE = new V4Rt21();
        public static V4Rt21 solid() { return SOLID; }
        public static V4Rt21 cutoutMipped() { return CUTOUT_MIPPED; }
        public static V4Rt21 cutout() { return CUTOUT; }
        public static V4Rt21 translucent() { return TRANSLUCENT; }
        public static V4Rt21 tripwire() { return TRIPWIRE; }
    }
    public static final class V4Rs21 {
        public static float[] fogColor = new float[] { 0.4f, 0.5f, 0.6f, 1.0f };
        public static float fogStart = 32.0f;
        public static float fogEnd = 160.0f;
        public static float[] getShaderFogColor() { return fogColor; }
        public static float getShaderFogStart() { return fogStart; }
        public static float getShaderFogEnd() { return fogEnd; }
    }
    public static class V4ContainerScreen21 {}
    public static final class V4EditBox21 {
        public boolean visible;
        public boolean focused;
        public boolean isVisible() { return visible; }
        public boolean isFocused() { return focused; }
    }
    public static final class V4CreativeScreen21 extends V4ContainerScreen21 {
        private final V4EditBox21 searchBox = new V4EditBox21();
    }
    public static final class V4ChatScreen21 {}
    public static final class V4ChunkPos21 {
        public final int x;
        public final int z;
        public V4ChunkPos21(int x, int z) { this.x = x; this.z = z; }
    }
    public static final class V4Chunk21 {
        public final V4ChunkPos21 pos;
        public V4Chunk21(int x, int z) { this.pos = new V4ChunkPos21(x, z); }
        public V4ChunkPos21 getPos() { return pos; }
        public Object[] getSections() { return new Object[0]; }
    }
    public static final class V4Level21 {
        public final boolean isClientSide;
        public int chunkLookups;
        public V4Level21(boolean client) { this.isClientSide = client; }
        public V4Level21 getChunkSource() { return this; }
        public V4Chunk21 getChunkNow(int cx, int cz) { chunkLookups++; return new V4Chunk21(cx, cz); }
    }
    public static final class V4Lr21 {
        public V4Level21 level;
        public V4Lr21(V4Level21 level) { this.level = level; }
    }
    public static final class V4Mc21 {
        public Object screen;
        public int modelManagerCalls;
        public Object getModelManager() { modelManagerCalls++; return null; }
    }

    private static void testTerrainMdiAndScreenFlags21() throws Exception {
        // 1. Minimal LevelRenderer MVMAP attaches setSectionDirty(IIIZ)V via extraMethodHooks without inflating primary hook count.
        List<MvEntry> sdEntries = new ArrayList<MvEntry>();
        sdEntries.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "fake/Lr"));
        sdEntries.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "setSectionDirty", "(III)V", "sd3", "(III)V"));
        sdEntries.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "setSectionDirty", "(IIIZ)V", "sd4", "(IIIZ)V"));
        SymbolTable sdSym = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, sdEntries));
        Mc21PatchPlan sdPlan = Mc21PatchPlan.resolve(sdSym, false, false, null);
        checkEq(1, sdPlan.targetClassCount(), "V4 1.21.1 minimal plan targets 1 class");
        checkEq(1, sdPlan.totalHooks(), "V4 1.21.1 setSectionDirty(IIIZ)V does not inflate primary totalHooks");
        checkEq(0, sdPlan.supplementalClassPlans().size(), "V4 1.21.1 minimal plan adds 0 supplemental classes");
        Mc21PatchPlan.ClassPlan sdLr = sdPlan.classPlanByMojang(Mc21PatchPlan.MOJANG_LEVEL_RENDERER);
        boolean foundSd4 = false;
        if (sdLr != null) {
            for (ClassFilePatcherV2.MethodHook mh : sdLr.extraMethodHooks()) {
                if ("sd4".equals(mh.methodName) && "(IIIZ)V".equals(mh.methodDesc)
                    && "onSectionDirty".equals(mh.targetName) && mh.point == ClassFilePatcherV2.Point.TAIL) {
                    foundSd4 = true;
                }
            }
        }
        check(foundSd4, "V4 1.21.1 LevelRenderer includes setSectionDirty(IIIZ)V extra hook");
        Mc21PatchPlan sdSrv = Mc21PatchPlan.resolve(sdSym, false, true, null);
        check(sdSrv.classPlanByMojang(Mc21PatchPlan.MOJANG_LEVEL_RENDERER) == null,
            "V4 1.21.1 dedicated server omits LevelRenderer");

        // 2. Runtime terrain draw req mask, camPos sync, fog sync, fail-open, shader bypass, rebuild storm removal, Arm B gate, and screen flags.
        List<MvEntry> e = new ArrayList<MvEntry>();
        String cRt = iname(V4Rt21.class);
        String cRs = iname(V4Rs21.class);
        String cMc = iname(V4Mc21.class);
        String cCs = iname(V4ContainerScreen21.class);
        String cCr = iname(V4CreativeScreen21.class);
        String cEb = iname(V4EditBox21.class);
        String cCp = iname(V4ChunkPos21.class);
        String cCk = iname(V4Chunk21.class);
        String cLv = iname(V4Level21.class);
        String cLr = iname(V4Lr21.class);
        String moRt = Mc21PatchPlan.MOJANG_RENDER_TYPE;
        String moRs = "com/mojang/blaze3d/systems/RenderSystem";
        e.add(rawClass(moRt, cRt));
        e.add(rawMethod(moRt, "solid", "()L" + moRt + ";", "solid", "()L" + cRt + ";"));
        e.add(rawMethod(moRt, "cutoutMipped", "()L" + moRt + ";", "cutoutMipped", "()L" + cRt + ";"));
        e.add(rawMethod(moRt, "cutout", "()L" + moRt + ";", "cutout", "()L" + cRt + ";"));
        e.add(rawMethod(moRt, "translucent", "()L" + moRt + ";", "translucent", "()L" + cRt + ";"));
        e.add(rawMethod(moRt, "tripwire", "()L" + moRt + ";", "tripwire", "()L" + cRt + ";"));
        e.add(rawClass(moRs, cRs));
        e.add(rawMethod(moRs, "getShaderFogColor", "()[F", "getShaderFogColor", "()[F"));
        e.add(rawMethod(moRs, "getShaderFogStart", "()F", "getShaderFogStart", "()F"));
        e.add(rawMethod(moRs, "getShaderFogEnd", "()F", "getShaderFogEnd", "()F"));
        e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, cMc));
        e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "screen", "screen", "Ljava/lang/Object;"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "getModelManager",
            "()L" + Mc21PatchPlan.MOJANG_MODEL_MANAGER + ";", "getModelManager", "()Ljava/lang/Object;"));
        e.add(rawClass("net/minecraft/client/gui/screens/inventory/AbstractContainerScreen", cCs));
        for (String[] c : FakeTitleScreen.classes()) {
            e.add(rawClass(c[0], c[1]));
        }
        for (String[] m : FakeTitleScreen.methods()) {
            e.add(rawMethod(m[0], m[1], m[2], m[3], m[4]));
        }
        e.add(rawClass("net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen", cCr));
        e.add(rawField("net/minecraft/client/gui/screens/inventory/CreativeModeInventoryScreen",
            "searchBox", "searchBox", "L" + cEb + ";"));
        e.add(rawClass("net/minecraft/client/gui/components/EditBox", cEb));
        e.add(rawMethod("net/minecraft/client/gui/components/EditBox", "isVisible", "()Z", "isVisible", "()Z"));
        e.add(rawMethod("net/minecraft/client/gui/components/EditBox", "isFocused", "()Z", "isFocused", "()Z"));
        e.add(rawClass(Mc21PatchPlan.MOJANG_CHUNK_POS, cCp));
        e.add(rawField(Mc21PatchPlan.MOJANG_CHUNK_POS, "x", "x", "I"));
        e.add(rawField(Mc21PatchPlan.MOJANG_CHUNK_POS, "z", "z", "I"));
        e.add(rawClass("net/minecraft/world/level/chunk/ChunkAccess", cCk));
        e.add(rawMethod("net/minecraft/world/level/chunk/ChunkAccess", "getPos",
            "()L" + Mc21PatchPlan.MOJANG_CHUNK_POS + ";", "getPos", "()L" + cCp + ";"));
        e.add(rawMethod("net/minecraft/world/level/chunk/ChunkAccess", "getSections",
            "()[Lnet/minecraft/world/level/chunk/LevelChunkSection;", "getSections", "()[Ljava/lang/Object;"));
        e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL_CHUNK, cCk));
        e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, cLv));
        e.add(rawField(Mc21PatchPlan.MOJANG_LEVEL, "isClientSide", "isClientSide", "Z"));
        e.add(rawClass("net/minecraft/world/level/LevelAccessor", cLv));
        e.add(rawClass("net/minecraft/world/level/chunk/ChunkSource", cLv));
        e.add(rawMethod("net/minecraft/world/level/LevelAccessor", "getChunkSource",
            "()Lnet/minecraft/world/level/chunk/ChunkSource;", "getChunkSource", "()L" + cLv + ";"));
        e.add(rawMethod("net/minecraft/world/level/chunk/ChunkSource", "getChunkNow",
            "(II)L" + Mc21PatchPlan.MOJANG_LEVEL_CHUNK + ";", "getChunkNow", "(II)L" + cCk + ";"));
        e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL_RENDERER, cLr));
        e.add(rawField(Mc21PatchPlan.MOJANG_LEVEL_RENDERER, "level", "level", "L" + cLv + ";"));

        Path tmp = Files.createTempDirectory("marrow-v4-21-");
        MockBackend b = new MockBackend();
        final List<Integer> seenReqMasks = new ArrayList<Integer>();
        final AtomicInteger rebuildCalls = new AtomicInteger();
        final AtomicInteger drawCalls = new AtomicInteger();
        final AtomicInteger nextDrawMask = new AtomicInteger();
        final double[] seenCam = new double[3];
        final float[] seenFog = new float[6];
        final int[] seenFogMeta = new int[2];
        b.hooksMask = 0L;
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_TERRAIN_REBUILD) {
                    rebuildCalls.incrementAndGet();
                } else if (hookBit == HostAbi.HOOK_TERRAIN_DRAW) {
                    drawCalls.incrementAndGet();
                    seenReqMasks.add(Integer.valueOf(frame.getByte(HostAbi.HF_TERRAIN_REQ_PASS_MASK) & 0xFF));
                    seenCam[0] = frame.getDouble(HostAbi.HF_CAM_POS);
                    seenCam[1] = frame.getDouble(HostAbi.HF_CAM_POS + 8L);
                    seenCam[2] = frame.getDouble(HostAbi.HF_CAM_POS + 16L);
                    for (int i = 0; i < 4; i++) {
                        seenFog[i] = frame.getFloat(0xCE0L + i * 4L);
                    }
                    seenFog[4] = frame.getFloat(0xCF0L);
                    seenFog[5] = frame.getFloat(0xCF4L);
                    seenFogMeta[0] = frame.getInt(0xCF8L);
                    seenFogMeta[1] = frame.getInt(0xCFCL);
                    int dm = nextDrawMask.get();
                    if (dm != 0) {
                        frame.putInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK,
                            frame.getInt(HostAbi.HF_TERRAIN_DRAW_PASS_MASK) | dm);
                    }
                    return b.nextOutFlags;
                } else if (hookBit == HostAbi.HOOK_INPUT) {
                    return b.nextOutFlags;
                }
                return 0;
            }
        };
        VesselPatchHooks.resetForTest();
        VesselConfigBridge.applyConfig("vessel.profile", "off");
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("cli"), HostAbi.MC_1_21_1, true, false, false);
        MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
        try {
            rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, e));
            rt.init(1L);
            ad.install();
            V4Mc21 mc = new V4Mc21();
            ad.onInit(mc, HostAbi.MC_1_21_1);
            checkEq("0", b.configs.get("ui.mc_container_screen"), "V4 21 init resets ui.mc_container_screen=0");
            checkEq("0", b.configs.get("ui.mc_creative_screen"), "V4 21 init resets ui.mc_creative_screen=0");
            checkEq("0", b.configs.get("ui.mc_creative_search"), "V4 21 init resets ui.mc_creative_search=0");
            checkEq("0", b.configs.get("ui.mc_title_screen"), "V4 21 init resets ui.mc_title_screen=0");

            // Arm B gate: HOOK_VESSEL_TERRAIN_DRAW == 0 skips onChunkEvent ingest and MMDL2 modelManager lookup.
            V4Level21 cliLvl = new V4Level21(true);
            V4Level21 srvLvl = new V4Level21(false);
            ad.onChunkEvent(HostAbi.EV_CHUNK_LOAD, cliLvl, new V4ChunkPos21(1, 2), HostAbi.MC_1_21_1);
            checkEq(0, cliLvl.chunkLookups, "V4 21 Arm B skips client onChunkEvent ingest");
            MinecraftAdapter21.onModelApplyTail(null, null);
            checkEq(0, mc.modelManagerCalls, "V4 21 Arm B skips exportVesselMmdl2IfReady");

            // Enable HOOK_VESSEL_TERRAIN_DRAW + HOOK_TERRAIN_REBUILD + HOOK_INPUT.
            OffHeapRegion hf = rt.hostFrame();
            hf.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK,
                HostAbi.HOOK_VESSEL_TERRAIN_DRAW | HostAbi.HOOK_TERRAIN_REBUILD | HostAbi.HOOK_INPUT);
            rt.syncHooksMask();

            // Client chunk ingests; integrated-server chunk does not double-ingest.
            ad.onChunkEvent(HostAbi.EV_CHUNK_LOAD, srvLvl, new V4ChunkPos21(3, 4), HostAbi.MC_1_21_1);
            checkEq(0, srvLvl.chunkLookups, "V4 21 skips integrated-server double ingest");
            ad.onChunkEvent(HostAbi.EV_CHUNK_LOAD, cliLvl, new V4ChunkPos21(3, 4), HostAbi.MC_1_21_1);
            checkEq(1, cliLvl.chunkLookups, "V4 21 Arm C ingests client chunk");
            MinecraftAdapter21.onModelApplyTail(null, null);
            checkEq(1, mc.modelManagerCalls, "V4 21 Arm C invokes exportVesselMmdl2IfReady");

            // onSectionDirty never fires synchronous HOOK_TERRAIN_REBUILD FFM dispatch.
            ad.onSectionDirty(new V4Lr21(cliLvl), 7, 1, 8, HostAbi.MC_1_21_1);
            checkEq(0, rebuildCalls.get(), "V4 21 onSectionDirty does not dispatch HOOK_TERRAIN_REBUILD");

            // onTerrainDraw: camPos override, fog, req pass mask, tripwire/null skip, shader bypass, fail-open.
            rt.renderFrameSync().setCamera(1.0, 2.0, 3.0, 45.0f, 10.0f);
            rt.renderFrameSync().setEyeInWater(0);
            b.nextOutFlags = HostAbi.OUT_CANCEL_EVENT;
            nextDrawMask.set(HostAbi.TERRAIN_PASS_BIT_SOLID);
            check(ad.onTerrainDraw(new V4Lr21(cliLvl), V4Rt21.SOLID, 10.5, 70.25, -22.75, null, null, HostAbi.MC_1_21_1),
                "V4 21 Solid vetoed when drawn + cancelled");
            checkEq(HostAbi.TERRAIN_PASS_BIT_SOLID, seenReqMasks.get(0).intValue(), "V4 21 Solid req mask = 1");
            checkEq(0, hf.getByte(HostAbi.HF_TERRAIN_REQ_PASS_MASK) & 0xFF, "V4 21 req mask cleared after dispatch");
            checkEq(10.5, seenCam[0], "V4 21 camX updated");
            checkEq(70.25, seenCam[1], "V4 21 camY updated");
            checkEq(-22.75, seenCam[2], "V4 21 camZ updated");
            checkEq(0.4f, seenFog[0], "V4 21 fog r");
            checkEq(0.5f, seenFog[1], "V4 21 fog g");
            checkEq(0.6f, seenFog[2], "V4 21 fog b");
            checkEq(1.0f, seenFog[3], "V4 21 fog a");
            checkEq(32.0f, seenFog[4], "V4 21 fog start");
            checkEq(160.0f, seenFog[5], "V4 21 fog end");
            checkEq(HostCoreRuntime.TERRAIN_FOG_SHAPE_CYLINDRICAL, seenFogMeta[0], "V4 21 air fog cylindrical");
            checkEq(1, seenFogMeta[1], "V4 21 fog valid = 1");

            // Underwater fog shape spherical + CutoutMipped / Cutout / Translucent masks.
            rt.renderFrameSync().setEyeInWater(1);
            nextDrawMask.set(HostAbi.TERRAIN_PASS_BIT_CUTOUT_MIPPED);
            check(ad.onTerrainDraw(null, V4Rt21.CUTOUT_MIPPED, 10.5, 70.25, -22.75, null, null, HostAbi.MC_1_21_1),
                "V4 21 CutoutMipped vetoed");
            checkEq(HostCoreRuntime.TERRAIN_FOG_SHAPE_SPHERICAL, seenFogMeta[0], "V4 21 water fog spherical");
            nextDrawMask.set(HostAbi.TERRAIN_PASS_BIT_CUTOUT);
            check(ad.onTerrainDraw(null, V4Rt21.CUTOUT, 10.5, 70.25, -22.75, null, null, HostAbi.MC_1_21_1),
                "V4 21 Cutout vetoed");
            // Translucent with OUT_CANCEL_EVENT but missing Translucent draw bit fails open.
            nextDrawMask.set(0);
            check(!ad.onTerrainDraw(null, V4Rt21.TRANSLUCENT, 10.5, 70.25, -22.75, null, null, HostAbi.MC_1_21_1),
                "V4 21 Translucent fails open without matching draw bit");
            checkEq(Arrays.asList(1, 4, 2, 8), seenReqMasks, "V4 21 exact req masks across 4 layers");

            // Tripwire and null/unknown skip with 0 dispatches.
            int beforeSkip = drawCalls.get();
            check(!ad.onTerrainDraw(null, V4Rt21.TRIPWIRE, 0, 0, 0, null, null, HostAbi.MC_1_21_1), "V4 21 Tripwire skips");
            check(!ad.onTerrainDraw(null, null, 0, 0, 0, null, null, HostAbi.MC_1_21_1), "V4 21 null skips");
            check(!ad.onTerrainDraw(null, new Object(), 0, 0, 0, null, null, HostAbi.MC_1_21_1), "V4 21 unknown skips");
            checkEq(beforeSkip, drawCalls.get(), "V4 21 skipped layers make 0 HOOK_TERRAIN_DRAW calls");

            // Built-in Tier-A preset (1..999) keeps Vessel MDI active; unready external .zip (>= 1000) bypasses.
            hf.putInt(HostAbi.HF_ACTIVE_PACK_IDX, 1);
            nextDrawMask.set(HostAbi.TERRAIN_PASS_BIT_SOLID);
            check(ad.onTerrainDraw(null, V4Rt21.SOLID, 0, 0, 0, null, null, HostAbi.MC_1_21_1),
                "V4 21 keeps Vessel MDI active on built-in native preset 1");
            int afterNative = drawCalls.get();
            checkEq(beforeSkip + 1, afterNative, "V4 21 built-in native preset dispatches HOOK_TERRAIN_DRAW");
            hf.putInt(HostAbi.HF_ACTIVE_PACK_IDX, 1000);
            check(!ad.onTerrainDraw(null, V4Rt21.SOLID, 0, 0, 0, null, null, HostAbi.MC_1_21_1),
                "V4 21 bypasses unshaded MDI when unready external .zip pack (>= 1000) is active");
            checkEq(afterNative, drawCalls.get(), "V4 21 unready .zip shader bypass makes 0 HOOK_TERRAIN_DRAW calls");
            hf.putInt(HostAbi.HF_ACTIVE_PACK_IDX, 0);

            // Stale marrowScreenOpen cleared by genuine vanilla screen + right-click never vetoed in 3D play.
            b.nextOutFlags = 0;
            mc.screen = null;
            ad.onOpenScreen(0, 12, 0, 0L, true);
            check(ad.isMarrowScreenOpen(), "V4 21 marrowScreenOpen initially true");
            mc.screen = new V4ChatScreen21();
            check(!ad.onKey(0L, InputDpiNormalizer.KEY_ESCAPE, 1, InputDpiNormalizer.KEY_ACTION_PRESS, 0),
                "V4 21 Escape with vanilla screen open not vetoed");
            check(!ad.isMarrowScreenOpen(), "V4 21 vanilla screen clears stale marrowScreenOpen");
            mc.screen = null;
            check(!ad.onMouseButton(0L, 1, InputDpiNormalizer.KEY_ACTION_PRESS, 0),
                "V4 21 3D gameplay right-click not vetoed after vanilla screen close");
            check(!ad.onMouseButton(0L, 0, InputDpiNormalizer.KEY_ACTION_PRESS, 0),
                "V4 21 3D gameplay left-click not vetoed");

            ad.onOpenScreen(0, 13, 0, 0L, true);
            mc.screen = new V4ChatScreen21();
            check(!ad.onMouseButton(0L, 1, InputDpiNormalizer.KEY_ACTION_PRESS, 0),
                "V4 21 right-click with vanilla screen open clears stale marrowScreenOpen and allows");
            check(!ad.isMarrowScreenOpen(), "V4 21 onMouseButton cleared stale marrowScreenOpen");

            // JEI screen-type flags + dedup + teardown reset.
            mc.screen = new V4ChatScreen21();
            ad.onTick(mc, HostAbi.MC_1_21_1);
            checkEq("0", b.configs.get("ui.mc_container_screen"), "V4 21 chat container=0");
            checkEq("0", b.configs.get("ui.mc_creative_screen"), "V4 21 chat creative=0");
            checkEq("0", b.configs.get("ui.mc_creative_search"), "V4 21 chat search=0");
            int steady = b.setConfigCalls.get();
            ad.onTick(mc, HostAbi.MC_1_21_1);
            checkEq(steady, b.setConfigCalls.get(), "V4 21 steady chat emits 0 setConfig calls");

            FakeTitleScreen.Screen titleScr = new FakeTitleScreen.Screen();
            mc.screen = titleScr;
            ad.onTick(mc, HostAbi.MC_1_21_1);
            checkEq("1", b.configs.get("ui.mc_title_screen"), "V4 21 title=1");
            checkEq("0", b.configs.get("ui.mc_container_screen"), "V4 21 title container=0");
            FakeTitleScreen.Button modsBtn = titleScr.mods();
            check(modsBtn != null && "Mods".equals(modsBtn.message.text), "V4 21 title gets one Mods button");
            check(modsBtn != null && modsBtn.x == 304 && modsBtn.y == 108 && modsBtn.width == 48 && modsBtn.height == 20,
                "V4 21 Mods sits right of the first button at its height");
            ad.onTick(mc, HostAbi.MC_1_21_1);
            check(titleScr.mods() == modsBtn, "V4 21 Mods is not added twice");
            check(b.configs.get("ui.mods_menu_open") == null, "V4 21 Mods stays closed until pressed");
            modsBtn.onPress.onPress(modsBtn);
            checkEq("1", b.configs.get("ui.mods_menu_open"), "V4 21 pressing Mods opens the list");
            ad.onTick(mc, HostAbi.MC_1_21_1);
            ad.onTick(mc, HostAbi.MC_1_21_1);
            check(titleScr.focusClears == 1, "V4 21 Mods drops its focus once after a press");
            titleScr.rebuild(60);
            ad.onTick(mc, HostAbi.MC_1_21_1);
            check(titleScr.mods() != null && titleScr.mods().x == 264, "V4 21 Mods comes back after a rebuild");
            steady = b.setConfigCalls.get();
            ad.onTick(mc, HostAbi.MC_1_21_1);
            checkEq(steady, b.setConfigCalls.get(), "V4 21 steady title emits 0 setConfig calls");

            mc.screen = new V4ContainerScreen21();
            ad.onTick(mc, HostAbi.MC_1_21_1);
            checkEq("1", b.configs.get("ui.mc_container_screen"), "V4 21 container=1");
            checkEq("0", b.configs.get("ui.mc_title_screen"), "V4 21 container title=0");
            checkEq("0", b.configs.get("ui.mc_creative_screen"), "V4 21 container creative=0");

            V4CreativeScreen21 cr = new V4CreativeScreen21();
            cr.searchBox.visible = false;
            cr.searchBox.focused = true;
            mc.screen = cr;
            ad.onTick(mc, HostAbi.MC_1_21_1);
            checkEq("1", b.configs.get("ui.mc_container_screen"), "V4 21 creative container=1");
            checkEq("1", b.configs.get("ui.mc_creative_screen"), "V4 21 creative=1");
            checkEq("0", b.configs.get("ui.mc_creative_search"), "V4 21 hidden creative search=0");

            cr.searchBox.visible = true;
            cr.searchBox.focused = false;
            ad.onTick(mc, HostAbi.MC_1_21_1);
            checkEq("0", b.configs.get("ui.mc_creative_search"), "V4 21 unfocused creative search=0");

            cr.searchBox.focused = true;
            ad.onTick(mc, HostAbi.MC_1_21_1);
            checkEq("1", b.configs.get("ui.mc_creative_search"), "V4 21 visible+focused creative search=1");
            steady = b.setConfigCalls.get();
            ad.onTick(mc, HostAbi.MC_1_21_1);
            checkEq(steady, b.setConfigCalls.get(), "V4 21 steady creative search emits 0 setConfig calls");

            ad.uninstall();
            checkEq("0", b.configs.get("ui.mc_container_screen"), "V4 21 uninstall resets container=0");
            checkEq("0", b.configs.get("ui.mc_creative_screen"), "V4 21 uninstall resets creative=0");
            checkEq("0", b.configs.get("ui.mc_creative_search"), "V4 21 uninstall resets search=0");
            mc.screen = new FakeTitleScreen.Screen();
            ad.install();
            ad.onInit(mc, HostAbi.MC_1_21_1);
            ad.onTick(mc, HostAbi.MC_1_21_1);
            checkEq("1", b.configs.get("ui.mc_title_screen"), "V4 21 title=1 before uninstall");
            ad.uninstall();
            checkEq("0", b.configs.get("ui.mc_title_screen"), "V4 21 uninstall resets title=0");
            mc.screen = cr;

            ad.install();
            ad.onInit(mc, HostAbi.MC_1_21_1);
            ad.onTick(mc, HostAbi.MC_1_21_1);
            checkEq("1", b.configs.get("ui.mc_creative_search"), "V4 21 re-init restores creative search=1 on tick");
            ad.onShutdown(mc);
            checkEq("0", b.configs.get("ui.mc_container_screen"), "V4 21 shutdown resets container=0");
            checkEq("0", b.configs.get("ui.mc_creative_screen"), "V4 21 shutdown resets creative=0");
            checkEq("0", b.configs.get("ui.mc_creative_search"), "V4 21 shutdown resets search=0");
        } finally {
            ad.uninstall();
            rt.shutdown();
            VesselPatchHooks.resetForTest();
            HostSuite.tryDeleteTree(tmp);
        }
    }

    private static void testHeadlessGlfwAndLayeredEscape21() throws Exception {
        // 1. Headless GLFW transformer on real lwjgl-glfw-3.3.3.jar (if present in PrismLauncher).
        Path prismDir = findPrismDir();
        Path glfw333 = prismDir != null
            ? prismDir.resolve("libraries").resolve("org").resolve("lwjgl")
                .resolve("lwjgl-glfw").resolve("3.3.3").resolve("lwjgl-glfw-3.3.3.jar")
            : null;
        if (glfw333 != null && Files.isRegularFile(glfw333)) {
            byte[] rawGlfw;
            try (JarFile jf = new JarFile(glfw333.toFile())) {
                JarEntry je = jf.getJarEntry("org/lwjgl/glfw/GLFW.class");
                check(je != null, "lwjgl-glfw-3.3.3.jar contains org/lwjgl/glfw/GLFW.class");
                rawGlfw = readEntry(jf, je);
            }
            byte[] patched = HostCoreAgent.patchHeadlessGlfw(rawGlfw);
            check(patched != null && patched.length != rawGlfw.length, "patchHeadlessGlfw transforms real GLFW 3.3.3");
            HostDiagRing diag = new HostDiagRing();
            HostCoreAgent.HeadlessGlfwTransformer htx = new HostCoreAgent.HeadlessGlfwTransformer(diag);
            check(htx.transform(null, "java/lang/String", null, null, rawGlfw) == null,
                "HeadlessGlfwTransformer ignores unrelated class");
            byte[] viaTx = htx.transform(null, HostCoreAgent.GLFW_INTERNAL_NAME, null, null, rawGlfw);
            check(Arrays.equals(patched, viaTx), "HeadlessGlfwTransformer matches patchHeadlessGlfw");

            // CoreClassTransformer transforms GLFW only when headless == true, regardless of MC version (even unknown).
            SymbolTable emptySym = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_26_1_2, Collections.<MvEntry>emptyList()));
            HostCoreAgent.CoreClassTransformer winCore = new HostCoreAgent.CoreClassTransformer(
                99999, false, false, emptySym, null, null, diag);
            HostCoreAgent.CoreClassTransformer hlCore = new HostCoreAgent.CoreClassTransformer(
                99999, true, false, emptySym, null, null, diag);
            check(!winCore.mayTransformClass(HostCoreAgent.GLFW_INTERNAL_NAME), "windowed CoreClassTransformer skips GLFW");
            check(winCore.transform(null, HostCoreAgent.GLFW_INTERNAL_NAME, null, null, rawGlfw) == null,
                "windowed CoreClassTransformer returns null for GLFW");
            check(hlCore.mayTransformClass(HostCoreAgent.GLFW_INTERNAL_NAME), "headless CoreClassTransformer targets GLFW");
            byte[] viaCore = hlCore.transform(null, HostCoreAgent.GLFW_INTERNAL_NAME, null, null, rawGlfw);
            check(Arrays.equals(patched, viaCore), "headless CoreClassTransformer patches GLFW regardless of MC version");

            List<Path> hJars = new ArrayList<Path>();
            hJars.add(glfw333);
            Path lwjgl333 = prismDir.resolve("libraries").resolve("org").resolve("lwjgl")
                .resolve("lwjgl").resolve("3.3.3").resolve("lwjgl-3.3.3.jar");
            if (Files.isRegularFile(lwjgl333)) {
                hJars.add(lwjgl333);
            }
            Verifier24 verifier = Verifier24.create(hJars);
            if (verifier != null) {
                List<VerifyError> errs = verifier.verify(patched);
                check(errs.isEmpty(), "ClassFile.verify(headless GLFW 3.3.3)" + (errs.isEmpty() ? "" : ": " + errs.get(0)));
                System.out.println("[MinecraftAdapter21Test] OK headless GLFW 3.3.3 transform verified ("
                    + rawGlfw.length + " -> " + patched.length + " B, 0 VerifyErrors)");
            }
        } else {
            System.out.println("[MinecraftAdapter21Test] SKIP GLFW 3.3.3 JAR verify (absent)");
        }

        // 2. Runtime execution of transformed synthetic org.lwjgl.glfw.GLFW stub (when javac is available).
        javax.tools.JavaCompiler compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        if (compiler != null) {
            Path stubTmp = Files.createTempDirectory("marrow-glfw-stub-");
            try {
                Path srcDir = stubTmp.resolve("src").resolve("org").resolve("lwjgl").resolve("glfw");
                Path outDir = stubTmp.resolve("cls");
                Files.createDirectories(srcDir);
                Files.createDirectories(outDir);
                Path stubFile = srcDir.resolve("GLFW.java");
                String stubSrc = "package org.lwjgl.glfw;\n"
                    + "import java.nio.ByteBuffer;\n"
                    + "import java.util.*;\n"
                    + "public final class GLFW {\n"
                    + "  public static final List<Integer> hintKeys = new ArrayList<Integer>();\n"
                    + "  public static final List<Integer> hintVals = new ArrayList<Integer>();\n"
                    + "  public static int createCsCalls, createBbCalls, showCalls, focusCalls, attnCalls, restoreCalls, inputCalls;\n"
                    + "  public static int lastInputMode, lastInputVal;\n"
                    + "  public static void glfwWindowHint(int h, int v) { hintKeys.add(Integer.valueOf(h)); hintVals.add(Integer.valueOf(v)); }\n"
                    + "  public static long glfwCreateWindow(int w, int h, CharSequence t, long m, long s) { createCsCalls++; return 11L; }\n"
                    + "  public static long glfwCreateWindow(int w, int h, ByteBuffer t, long m, long s) { createBbCalls++; return 22L; }\n"
                    + "  public static void glfwShowWindow(long w) { showCalls++; }\n"
                    + "  public static void glfwFocusWindow(long w) { focusCalls++; }\n"
                    + "  public static void glfwRequestWindowAttention(long w) { attnCalls++; }\n"
                    + "  public static void glfwRestoreWindow(long w) { restoreCalls++; }\n"
                    + "  public static void glfwSetInputMode(long w, int mode, int val) { inputCalls++; lastInputMode = mode; lastInputVal = val; }\n"
                    + "}\n";
                Files.write(stubFile, stubSrc.getBytes(StandardCharsets.UTF_8));
                boolean isJava8 = System.getProperty("java.specification.version", "8").startsWith("1.");
                int rc = isJava8
                    ? compiler.run(null, null, null, "-source", "8", "-target", "8", "-Xlint:-options", "-d", outDir.toString(), stubFile.toString())
                    : compiler.run(null, null, null, "--release", "8", "-Xlint:-options", "-d", outDir.toString(), stubFile.toString());
                checkEq(0, rc, "compile synthetic GLFW stub");
                byte[] stubOrig = Files.readAllBytes(outDir.resolve("org/lwjgl/glfw/GLFW.class"));
                final byte[] stubPatched = HostCoreAgent.patchHeadlessGlfw(stubOrig);
                check(stubPatched != null, "patchHeadlessGlfw transformed synthetic GLFW stub");
                ClassLoader cl = new ClassLoader(MinecraftAdapter21Test.class.getClassLoader()) {
                    @Override
                    protected Class<?> findClass(String name) throws ClassNotFoundException {
                        if ("org.lwjgl.glfw.GLFW".equals(name)) {
                            return defineClass(name, stubPatched, 0, stubPatched.length);
                        }
                        throw new ClassNotFoundException(name);
                    }
                };
                Class<?> g = cl.loadClass("org.lwjgl.glfw.GLFW");
                long w1 = ((Long) g.getMethod("glfwCreateWindow", int.class, int.class, CharSequence.class, long.class, long.class)
                    .invoke(null, Integer.valueOf(800), Integer.valueOf(600), "mc", Long.valueOf(0L), Long.valueOf(0L))).longValue();
                checkEq(11L, w1, "glfwCreateWindow(CharSequence) returned original value");
                List<?> keys = (List<?>) g.getField("hintKeys").get(null);
                List<?> vals = (List<?>) g.getField("hintVals").get(null);
                checkEq(4, keys.size(), "glfwCreateWindow(CharSequence) set 4 hints");
                checkEq(Arrays.asList(Integer.valueOf(0x20004), Integer.valueOf(0x20001), Integer.valueOf(0x2000C), Integer.valueOf(0x20006)),
                    keys, "glfwCreateWindow(CharSequence) hint keys");
                checkEq(Arrays.asList(Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(0), Integer.valueOf(0)),
                    vals, "glfwCreateWindow(CharSequence) hint values all 0");
                keys.clear();
                vals.clear();
                long w2 = ((Long) g.getMethod("glfwCreateWindow", int.class, int.class, ByteBuffer.class, long.class, long.class)
                    .invoke(null, Integer.valueOf(800), Integer.valueOf(600), null, Long.valueOf(0L), Long.valueOf(0L))).longValue();
                checkEq(22L, w2, "glfwCreateWindow(ByteBuffer) returned original value");
                checkEq(4, keys.size(), "glfwCreateWindow(ByteBuffer) set 4 hints");
                g.getMethod("glfwShowWindow", long.class).invoke(null, Long.valueOf(11L));
                g.getMethod("glfwFocusWindow", long.class).invoke(null, Long.valueOf(11L));
                g.getMethod("glfwRequestWindowAttention", long.class).invoke(null, Long.valueOf(11L));
                g.getMethod("glfwRestoreWindow", long.class).invoke(null, Long.valueOf(11L));
                checkEq(0, ((Integer) g.getField("showCalls").get(null)).intValue(), "glfwShowWindow vetoed");
                checkEq(0, ((Integer) g.getField("focusCalls").get(null)).intValue(), "glfwFocusWindow vetoed");
                checkEq(0, ((Integer) g.getField("attnCalls").get(null)).intValue(), "glfwRequestWindowAttention vetoed");
                checkEq(0, ((Integer) g.getField("restoreCalls").get(null)).intValue(), "glfwRestoreWindow vetoed");
                Method setMode = g.getMethod("glfwSetInputMode", long.class, int.class, int.class);
                setMode.invoke(null, Long.valueOf(11L), Integer.valueOf(0x00033001), Integer.valueOf(0x00034003));
                checkEq(0, ((Integer) g.getField("inputCalls").get(null)).intValue(), "GLFW_CURSOR_DISABLED vetoed");
                setMode.invoke(null, Long.valueOf(11L), Integer.valueOf(0x00033001), Integer.valueOf(0x00034001));
                checkEq(1, ((Integer) g.getField("inputCalls").get(null)).intValue(), "GLFW_CURSOR_NORMAL allowed");
                checkEq(0x00034001, ((Integer) g.getField("lastInputVal").get(null)).intValue(), "GLFW_CURSOR_NORMAL value passed");
            } finally {
                HostSuite.tryDeleteTree(stubTmp);
            }
        }

        // 3. Headless cursor grab guard + layered Escape cancellation on MinecraftAdapter21.
        List<MvEntry> es = new ArrayList<MvEntry>();
        es.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, iname(FakeMcScreen21.class)));
        es.add(rawClass(Mc21PatchPlan.MOJANG_MOUSE_HANDLER, iname(FakeMouse21.class)));
        es.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "screen", "screen", "Ljava/lang/Object;"));
        es.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "mouseHandler", "mouseHandler", ldesc(FakeMouse21.class)));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "isMouseGrabbed", "()Z", "isMouseGrabbed", "()Z"));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "grabMouse", "()V", "grabMouse", "()V"));
        es.add(rawMethod(Mc21PatchPlan.MOJANG_MOUSE_HANDLER, "releaseMouse", "()V", "releaseMouse", "()V"));
        Path tmp = Files.createTempDirectory("marrow-mc21-v270-");
        try {
            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_INPUT;
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp, HostAbi.MC_1_21_1, true, false, false);
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            try {
                rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, es));
                rt.init(0L);
                ad.install();
                FakeMcScreen21 mc = new FakeMcScreen21();
                mc.mouseHandler.grabbed = true;
                ad.setMinecraft(mc);
                ad.onOpenScreen(0, 12, 0, 0L, true);
                checkEq(1, mc.mouseHandler.releaseCalls, "headless open screen still calls releaseMouse");
                checkEq(0, mc.mouseHandler.grabCalls, "headless open screen does not call grabMouse");
                check(ad.isMarrowScreenOpen(), "marrowScreenOpen is true after onOpenScreen(true)");

                // Cancelled Escape press (e.g. JEI blurred search bar) keeps marrowScreenOpen open and vetoes vanilla.
                b.nextOutFlags = HostAbi.OUT_CANCEL_EVENT;
                check(ad.onKey(0x1234L, InputDpiNormalizer.KEY_ESCAPE, 1, InputDpiNormalizer.KEY_ACTION_PRESS, 0),
                    "cancelled Escape press vetoes vanilla");
                check(ad.isMarrowScreenOpen(), "cancelled Escape press keeps marrowScreenOpen open");
                b.nextOutFlags = 0;
                check(!ad.onKey(0x1234L, InputDpiNormalizer.KEY_ESCAPE, 1, InputDpiNormalizer.KEY_ACTION_RELEASE, 0),
                    "Escape release returns false after cancelled press");

                // Uncancelled Escape press closes marrowScreenOpen, vetoes vanilla, and does NOT call grabMouse when headless.
                check(ad.onKey(0x1234L, InputDpiNormalizer.KEY_ESCAPE, 1, InputDpiNormalizer.KEY_ACTION_PRESS, 0),
                    "uncancelled Escape press vetoes vanilla while closing marrow screen");
                check(!ad.isMarrowScreenOpen(), "uncancelled Escape press closes marrowScreenOpen");
                checkEq(0, mc.mouseHandler.grabCalls, "headless close screen does not invoke MouseHandler.grabMouse");
                checkEq(1, rt.hostFrame().getInt(HostAbi.HF_CURSOR_GRABBED),
                    "headless close screen still records HF_CURSOR_GRABBED = 1");
            } finally {
                ad.uninstall();
                rt.shutdown();
            }
        } finally {
            HostSuite.tryDeleteTree(tmp);
        }
    }

    private static void testKeyMappingPatchLightRetryAndGuiScaleFallback21() throws Exception {
        // 1. Light retry policy: deep underground Overworld (sy < 0) and present all-zero DataLayers never retry;
        //    genuinely missing (null) Overworld sky DataLayers at sy >= 0 retry.
        for (int sy = -4; sy <= -1; sy++) {
            check(!MinecraftAdapter21.shouldRetrySectionLight(
                0, sy, MinecraftAdapter21.LIGHT_LAYER_MISSING, MinecraftAdapter21.LIGHT_LAYER_MISSING),
                "Overworld deep underground sy=" + sy + " missing sky does not retry");
        }
        for (int sy = 0; sy <= 3; sy++) {
            check(MinecraftAdapter21.shouldRetrySectionLight(
                0, sy, MinecraftAdapter21.LIGHT_LAYER_MISSING, MinecraftAdapter21.LIGHT_LAYER_MISSING),
                "Overworld lowland sy=" + sy + " missing sky retries");
        }
        check(MinecraftAdapter21.shouldRetrySectionLight(
            0, 4, MinecraftAdapter21.LIGHT_LAYER_MISSING, MinecraftAdapter21.LIGHT_LAYER_MISSING),
            "Overworld surface sy=4 missing sky retries");
        check(!MinecraftAdapter21.shouldRetrySectionLight(
            0, 4, MinecraftAdapter21.LIGHT_LAYER_PRESENT, MinecraftAdapter21.LIGHT_LAYER_MISSING),
            "Overworld surface sy=4 present (even all-zero) sky does not retry");
        check(!MinecraftAdapter21.shouldRetrySectionLight(
            0, 4, MinecraftAdapter21.LIGHT_LAYER_UNAVAILABLE, MinecraftAdapter21.LIGHT_LAYER_UNAVAILABLE),
            "Overworld unavailable listener does not retry");
        check(!MinecraftAdapter21.shouldRetrySectionLight(
            -1, 2, MinecraftAdapter21.LIGHT_LAYER_MISSING, MinecraftAdapter21.LIGHT_LAYER_PRESENT),
            "Nether present block light does not retry");
        check(MinecraftAdapter21.shouldRetrySectionLight(
            -1, 2, MinecraftAdapter21.LIGHT_LAYER_UNAVAILABLE, MinecraftAdapter21.LIGHT_LAYER_MISSING),
            "Nether missing block light retries");

        // 2. onResize without handles/mc preserves guiScale 3 instead of overwriting with 0 (Auto = 4 on 3440x1440).
        Path tmp = Files.createTempDirectory("marrow-mc21-v273-");
        try {
            MockBackend b = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp, HostAbi.MC_1_21_1, true, false, false);
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            try {
                rt.inputNormalizer().updateGlfwViewport(3440, 1440, 3440, 1440, 3);
                checkEq(3, rt.inputNormalizer().getCurrentViewport().intGuiScale, "initial guiScale is 3");
                ad.onResize(null, 3440, 1440);
                checkEq(3, rt.inputNormalizer().getCurrentViewport().intGuiScale,
                    "onResize fallback preserves guiScale 3 instead of auto 4 on 3440x1440");
                checkEq(1147, rt.inputNormalizer().getCurrentViewport().logicalWidth,
                    "onResize fallback keeps 3440 / 3 = 1147 logical width");
                checkEq(480, rt.inputNormalizer().getCurrentViewport().logicalHeight,
                    "onResize fallback keeps 1440 / 3 = 480 logical height");
            } finally {
                ad.uninstall();
                rt.shutdown();
            }
        } finally {
            HostSuite.tryDeleteTree(tmp);
        }

        // 3. Patch real 1.21.1 fgm.class, 26.1.2 KeyMapping.class, and 1.7.10 bal.class (if present) and verify bytecode.
        Path prismDir = findPrismDir();
        if (prismDir != null) {
            Path jar21 = prismDir.resolve("libraries").resolve("com").resolve("mojang")
                .resolve("minecraft").resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
            if (Files.isRegularFile(jar21)) {
                byte[] rawFgm;
                try (JarFile jf = new JarFile(jar21.toFile())) {
                    JarEntry je = jf.getJarEntry("fgm.class");
                    check(je != null, "1.21.1 jar contains fgm.class");
                    rawFgm = readEntry(jf, je);
                }
                List<MvEntry> e21 = new ArrayList<MvEntry>();
                e21.add(rawClass("net/minecraft/client/KeyMapping", "fgm"));
                e21.add(rawMethod("net/minecraft/client/KeyMapping", "resetMapping", "()V", "d", "()V"));
                e21.add(rawMethod("net/minecraft/client/KeyMapping", "same",
                    "(Lnet/minecraft/client/KeyMapping;)Z", "b", "(Lfgm;)Z"));
                SymbolTable sym21 = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, e21));
                byte[] patched = HostCoreAgent.patchKeyMapping(rawFgm, HostAbi.MC_1_21_1, sym21);
                check(patched != null && patched.length > rawFgm.length, "patchKeyMapping transforms real 1.21.1 fgm.class");
                Verifier24 v21 = Verifier24.create(Collections.singletonList(jar21));
                if (v21 != null) {
                    List<VerifyError> errs = v21.verify(patched);
                    check(errs.isEmpty(), "ClassFile.verify(1.21.1 fgm.class)" + (errs.isEmpty() ? "" : ": " + errs.get(0)));
                }
            }
            Path jar26 = prismDir.resolve("libraries").resolve("com").resolve("mojang")
                .resolve("minecraft").resolve("26.1.2").resolve("minecraft-26.1.2-client.jar");
            if (Files.isRegularFile(jar26)) {
                byte[] raw26;
                try (JarFile jf = new JarFile(jar26.toFile())) {
                    JarEntry je = jf.getJarEntry("net/minecraft/client/KeyMapping.class");
                    check(je != null, "26.1.2 jar contains KeyMapping.class");
                    raw26 = readEntry(jf, je);
                }
                List<MvEntry> e26 = new ArrayList<MvEntry>();
                e26.add(rawClass("net/minecraft/client/KeyMapping", "net/minecraft/client/KeyMapping"));
                e26.add(rawMethod("net/minecraft/client/KeyMapping", "resetMapping", "()V", "resetMapping", "()V"));
                e26.add(rawMethod("net/minecraft/client/KeyMapping", "same",
                    "(Lnet/minecraft/client/KeyMapping;)Z", "same", "(Lnet/minecraft/client/KeyMapping;)Z"));
                SymbolTable sym26 = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_26_1_2, e26));
                byte[] patched = HostCoreAgent.patchKeyMapping(raw26, HostAbi.MC_26_1_2, sym26);
                check(patched != null && patched.length > raw26.length, "patchKeyMapping transforms real 26.1.2 KeyMapping.class");
                Verifier24 v26 = Verifier24.create(Collections.singletonList(jar26));
                if (v26 != null) {
                    List<VerifyError> errs = v26.verify(patched);
                    check(errs.isEmpty(), "ClassFile.verify(26.1.2 KeyMapping.class)" + (errs.isEmpty() ? "" : ": " + errs.get(0)));
                }
            }
            Path jar17 = prismDir.resolve("libraries").resolve("com").resolve("mojang")
                .resolve("minecraft").resolve("1.7.10").resolve("minecraft-1.7.10-client.jar");
            if (Files.isRegularFile(jar17)) {
                byte[] raw17;
                try (JarFile jf = new JarFile(jar17.toFile())) {
                    JarEntry je = jf.getJarEntry("bal.class");
                    check(je != null, "1.7.10 jar contains bal.class");
                    raw17 = readEntry(jf, je);
                }
                List<MvEntry> e17 = new ArrayList<MvEntry>();
                e17.add(rawClass("net/minecraft/client/settings/KeyBinding", "bal"));
                e17.add(rawMethod("net/minecraft/client/settings/KeyBinding", "resetKeyBindingArrayAndHash", "()V", "b", "()V"));
                SymbolTable sym17 = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_7_10, e17));
                byte[] patched = HostCoreAgent.patchKeyMapping(raw17, HostAbi.MC_1_7_10, sym17);
                check(patched != null && patched.length > raw17.length, "patchKeyMapping transforms real 1.7.10 bal.class");
            }
        }

        // 4. Runtime execution of transformed synthetic KeyMapping via CoreClassTransformer + MarrowBridge.keybindHook.
        javax.tools.JavaCompiler compiler = javax.tools.ToolProvider.getSystemJavaCompiler();
        if (compiler != null) {
            Path stubTmp = Files.createTempDirectory("marrow-km-stub-");
            MarrowBridge.KeybindHook prevHook = MarrowBridge.keybindHook;
            try {
                Path srcDir = stubTmp.resolve("src").resolve("kmstub");
                Path outDir = stubTmp.resolve("cls");
                Files.createDirectories(srcDir);
                Files.createDirectories(outDir);
                Path stubFile = srcDir.resolve("StubKm.java");
                String stubSrc = "package kmstub;\n"
                    + "import java.util.*;\n"
                    + "public class StubKm {\n"
                    + "  private static final Map<String, StubKm> ALL = new LinkedHashMap<String, StubKm>();\n"
                    + "  private static final Map<Integer, StubKm> MAP = new LinkedHashMap<Integer, StubKm>();\n"
                    + "  private final String name;\n"
                    + "  public Integer key;\n"
                    + "  public StubKm(String name, int code) {\n"
                    + "    this.name = name; this.key = Integer.valueOf(code);\n"
                    + "    ALL.put(name, this); MAP.put(this.key, this);\n"
                    + "  }\n"
                    + "  public String getName() { return name; }\n"
                    + "  public boolean same(StubKm other) { return this.key.equals(other.key); }\n"
                    + "  public static void resetMapping() {\n"
                    + "    MAP.clear();\n"
                    + "    for (StubKm k : ALL.values()) { MAP.put(k.key, k); }\n"
                    + "  }\n"
                    + "  public static StubKm lookup(int code) { return MAP.get(Integer.valueOf(code)); }\n"
                    + "}\n";
                Files.write(stubFile, stubSrc.getBytes(StandardCharsets.UTF_8));
                boolean isJava8 = System.getProperty("java.specification.version", "8").startsWith("1.");
                int rc = isJava8
                    ? compiler.run(null, null, null, "-source", "8", "-target", "8", "-Xlint:-options", "-d", outDir.toString(), stubFile.toString())
                    : compiler.run(null, null, null, "--release", "8", "-Xlint:-options", "-d", outDir.toString(), stubFile.toString());
                checkEq(0, rc, "compile synthetic StubKm");
                byte[] stubOrig = Files.readAllBytes(outDir.resolve("kmstub/StubKm.class"));
                List<MvEntry> es = new ArrayList<MvEntry>();
                es.add(rawClass("net/minecraft/client/KeyMapping", "kmstub/StubKm"));
                es.add(rawMethod("net/minecraft/client/KeyMapping", "resetMapping", "()V", "resetMapping", "()V"));
                es.add(rawMethod("net/minecraft/client/KeyMapping", "same",
                    "(Lnet/minecraft/client/KeyMapping;)Z", "same", "(Lkmstub/StubKm;)Z"));
                SymbolTable sym = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, es));
                HostDiagRing diag = new HostDiagRing();
                HostCoreAgent.CoreClassTransformer serverTx = new HostCoreAgent.CoreClassTransformer(
                    HostAbi.MC_1_21_1, false, true, sym, null, null, diag);
                check(!serverTx.mayTransformClass("kmstub/StubKm"), "dedicated server CoreClassTransformer skips KeyMapping");
                HostCoreAgent.CoreClassTransformer clientTx = new HostCoreAgent.CoreClassTransformer(
                    HostAbi.MC_1_21_1, false, false, sym, null, null, diag);
                check(clientTx.mayTransformClass("kmstub/StubKm"), "client CoreClassTransformer targets KeyMapping");
                final byte[] stubPatched = clientTx.transform(null, "kmstub/StubKm", null, null, stubOrig);
                check(stubPatched != null, "client CoreClassTransformer patches StubKm");

                ClassLoader cl = new ClassLoader(MinecraftAdapter21Test.class.getClassLoader()) {
                    @Override
                    protected Class<?> findClass(String name) throws ClassNotFoundException {
                        if ("kmstub.StubKm".equals(name)) {
                            return defineClass(name, stubPatched, 0, stubPatched.length);
                        }
                        throw new ClassNotFoundException(name);
                    }
                };
                Class<?> kmCls = cl.loadClass("kmstub.StubKm");
                java.lang.reflect.Constructor<?> ctor = kmCls.getConstructor(String.class, int.class);
                Method sameM = kmCls.getMethod("same", kmCls);
                Method resetM = kmCls.getMethod("resetMapping");
                final Object vA = ctor.newInstance("key.left", Integer.valueOf(65));
                final Object mGuiA = ctor.newInstance("key.jei.bookmark", Integer.valueOf(65));
                final Object mIngameA = ctor.newInstance("key.test.ingame", Integer.valueOf(65));
                final AtomicInteger resets = new AtomicInteger();
                MarrowBridge.setKeybindHook(new MarrowBridge.KeybindHook() {
                    @Override
                    public void onResetMapping() {
                        resets.incrementAndGet();
                    }

                    @Override
                    public boolean shouldSuppressConflict(Object first, Object second) {
                        return (first == mGuiA && second == vA) || (first == vA && second == mGuiA);
                    }
                });
                check(!((Boolean) sameM.invoke(mGuiA, vA)).booleanValue(), "patched same() vetoes GUI vs INGAME to false");
                check(!((Boolean) sameM.invoke(vA, mGuiA)).booleanValue(), "patched same() vetoes INGAME vs GUI to false");
                check(((Boolean) sameM.invoke(mIngameA, vA)).booleanValue(), "patched same() returns true for INGAME vs INGAME");
                check(((Boolean) sameM.invoke(mGuiA, mGuiA)).booleanValue(), "patched same() preserves self-equality");
                resetM.invoke(null);
                checkEq(1, resets.get(), "patched resetMapping() invokes onKeybindResetMapping tail hook");
            } finally {
                MarrowBridge.setKeybindHook(prevHook);
                HostSuite.tryDeleteTree(stubTmp);
            }
        }
    }
    private static void testWorldLoadAccelAndBudgetedIngest21() throws Exception {
        // 1. shouldRetrySectionLight allows Overworld sy >= 0 (rivers/oceans/lowlands) when LIGHT_LAYER_MISSING,
        //    and still rejects sy < 0 and LIGHT_LAYER_PRESENT.
        for (int sy = -4; sy <= -1; sy++) {
            check(!MinecraftAdapter21.shouldRetrySectionLight(
                0, sy, MinecraftAdapter21.LIGHT_LAYER_MISSING, MinecraftAdapter21.LIGHT_LAYER_MISSING),
                "IWL-2 Overworld deep underground sy=" + sy + " does not retry");
        }
        for (int sy = 0; sy <= 3; sy++) {
            check(MinecraftAdapter21.shouldRetrySectionLight(
                0, sy, MinecraftAdapter21.LIGHT_LAYER_MISSING, MinecraftAdapter21.LIGHT_LAYER_PRESENT),
                "IWL-2 Overworld lowland sy=" + sy + " missing sky retries");
            check(!MinecraftAdapter21.shouldRetrySectionLight(
                0, sy, MinecraftAdapter21.LIGHT_LAYER_PRESENT, MinecraftAdapter21.LIGHT_LAYER_MISSING),
                "IWL-2 Overworld lowland sy=" + sy + " present (even all-zero) sky does not retry");
        }

        // 2. pendingIngestRetry proximity selection (<= 32 sections, closest-first, tie-break by |sy - camCy|).
        List<Long> pending = new ArrayList<Long>();
        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                pending.add(Long.valueOf(WorldLoadAccel.packSectionKey(10 + dx, 2, -20 + dz)));
                pending.add(Long.valueOf(WorldLoadAccel.packSectionKey(10 + dx, 6, -20 + dz)));
            }
        }
        Collections.reverse(pending);
        long[] chosen = WorldLoadAccel.selectClosestSectionKeys(
            pending, 10, 5, -20, MinecraftAdapter21.PENDING_INGEST_MAX_PER_DRAIN
        );
        checkEq(32, chosen.length, "selectClosestSectionKeys caps at 32");
        checkEq(10, WorldLoadAccel.unpackSectionX(chosen[0]), "closest section x == camCx");
        checkEq(-20, WorldLoadAccel.unpackSectionZ(chosen[0]), "closest section z == camCz");
        checkEq(6, WorldLoadAccel.unpackSectionY(chosen[0]), "closest section tie-breaks toward camCy=5");
        long prevD2 = -1L;
        for (int i = 0; i < chosen.length; i++) {
            long dx = WorldLoadAccel.unpackSectionX(chosen[i]) - 10L;
            long dz = WorldLoadAccel.unpackSectionZ(chosen[i]) - (-20L);
            long d2 = dx * dx + dz * dz;
            check(d2 >= prevD2, "selectClosestSectionKeys monotonic distance at " + i);
            prevD2 = d2;
        }

        // 3. Budgeted drain: enforces minCount=4 even when clock exceeds 2ms, stops once elapsed >= 2ms after minCount.
        final AtomicLong fakeClock = new AtomicLong(1_000_000_000L);
        final AtomicInteger consumed = new AtomicInteger();
        int drainedSlow = WorldLoadAccel.drainOrderedBudgeted(
            chosen,
            chosen.length,
            MinecraftAdapter21.PENDING_INGEST_MIN_PER_DRAIN,
            MinecraftAdapter21.PENDING_INGEST_BUDGET_NS,
            new LongSupplier() {
                @Override
                public long getAsLong() {
                    return fakeClock.get();
                }
            },
            new WorldLoadAccel.SectionKeyConsumer() {
                @Override
                public boolean accept(long key) {
                    consumed.incrementAndGet();
                    fakeClock.addAndGet(1_500_000L); // 1.5 ms per section
                    return true;
                }
            }
        );
        checkEq(4, drainedSlow, "drainOrderedBudgeted guarantees minCount=4 even when over 2ms budget");
        checkEq(4, consumed.get(), "drainOrderedBudgeted invoked consumer exactly minCount times");

        fakeClock.set(2_000_000_000L);
        consumed.set(0);
        int drainedMid = WorldLoadAccel.drainOrderedBudgeted(
            chosen,
            chosen.length,
            4,
            2_000_000L,
            new LongSupplier() {
                @Override
                public long getAsLong() {
                    return fakeClock.get();
                }
            },
            new WorldLoadAccel.SectionKeyConsumer() {
                @Override
                public boolean accept(long key) {
                    consumed.incrementAndGet();
                    fakeClock.addAndGet(400_000L); // 0.4 ms each -> 5 items = 2.0 ms
                    return true;
                }
            }
        );
        checkEq(5, drainedMid, "drainOrderedBudgeted stops at 2ms budget (5 * 0.4ms)");

        fakeClock.set(3_000_000_000L);
        int drainedBackpressure = WorldLoadAccel.drainOrderedBudgeted(
            chosen,
            chosen.length,
            4,
            2_000_000L,
            new LongSupplier() {
                @Override
                public long getAsLong() {
                    return fakeClock.get();
                }
            },
            new WorldLoadAccel.SectionKeyConsumer() {
                int n;
                @Override
                public boolean accept(long key) {
                    n++;
                    return n <= 2; // ring full on 3rd
                }
            }
        );
        checkEq(2, drainedBackpressure, "drainOrderedBudgeted stops immediately on ring backpressure");

        // 4. PhaseTracker monotonic ordering, formatting, world reset, and single-emit semantics.
        final AtomicLong pClock = new AtomicLong(10_000_000L);
        WorldLoadAccel.PhaseTracker pt = new WorldLoadAccel.PhaseTracker(new LongSupplier() {
            @Override
            public long getAsLong() {
                return pClock.get();
            }
        });
        checkEq(0L, pt.phaseNanos(WorldLoadAccel.PHASE_PREMAIN), "premain starts at 0");
        pClock.addAndGet(5_250_000L);
        check(pt.markOnce(WorldLoadAccel.PHASE_NATIVE_INIT), "native_init marks once");
        pClock.addAndGet(1_000_000L);
        check(!pt.markOnce(WorldLoadAccel.PHASE_NATIVE_INIT), "native_init second mark ignored");
        pClock.addAndGet(10_000_000L);
        pt.markOnce(WorldLoadAccel.PHASE_FIRST_FRAME);
        pClock.addAndGet(20_000_000L);
        pt.markOnce(WorldLoadAccel.PHASE_TITLE_SCREEN);
        pClock.addAndGet(50_000_000L);
        pt.beginWorldLoad();
        pClock.addAndGet(500_000L);
        pt.markOnce(WorldLoadAccel.PHASE_RESOURCES_READY);
        pClock.addAndGet(1_000_000L);
        pt.markOnce(WorldLoadAccel.PHASE_PREPARE_LEVELS_START);
        pClock.addAndGet(2_000_000L);
        pt.markOnce(WorldLoadAccel.PHASE_PREPARE_LEVELS_END);
        pClock.addAndGet(3_000_000L);
        pt.markOnce(WorldLoadAccel.PHASE_PLAYER_JOIN);
        pt.incrementCantKeepUp();
        pt.incrementCantKeepUp();
        pClock.addAndGet(1_500_000L);
        String line1 = pt.markFirstWorldFrameAndFormat();
        check(line1 != null && line1.startsWith("[Marrow] phase_ms: "), "phase_ms line prefix");
        check(line1.contains("premain=0.000"), "phase_ms premain=0.000");
        check(line1.contains("native_init=5.250"), "phase_ms native_init=5.250");
        check(line1.contains("receiving_screen_closed=-1"), "phase_ms unset receiving_screen_closed=-1");
        check(line1.contains("cant_keep_up=2"), "phase_ms cant_keep_up=2");
        check(pt.markFirstWorldFrameAndFormat() == null, "first_world_frame prints only once per world");
        pClock.addAndGet(250_000L);
        String line2 = pt.markReceivingScreenClosedAndFormat();
        check(line2 != null && !line2.contains("receiving_screen_closed=-1"), "receiving_screen_closed emits once when later");
        check(pt.markReceivingScreenClosedAndFormat() == null, "receiving_screen_closed second call returns null");
        long prevNs = -1L;
        for (int i = 0; i < WorldLoadAccel.PHASE_COUNT; i++) {
            long cur = pt.phaseNanos(i);
            check(cur >= prevNs, "phase " + i + " monotonic: " + cur + " >= " + prevNs);
            prevNs = cur;
        }
        // Reset for second world preserves boot phases (0..3) and clears world phases (4..10).
        pt.beginWorldLoad();
        checkEq(5_250_000L, pt.phaseNanos(WorldLoadAccel.PHASE_NATIVE_INIT), "boot phase preserved across world reset");
        checkEq(-1L, pt.phaseNanos(WorldLoadAccel.PHASE_FIRST_WORLD_FRAME), "world phase cleared on beginWorldLoad");
        checkEq(0L, pt.cantKeepUpCount(), "cant_keep_up cleared on beginWorldLoad");

        // 5. FrameSpikeTracker thresholds (16ms, 33ms, 100ms), max_frame_us, checkpoints, reset on world load.
        final AtomicLong sClock = new AtomicLong(100_000_000_000L);
        WorldLoadAccel.FrameSpikeTracker st = new WorldLoadAccel.FrameSpikeTracker(new LongSupplier() {
            @Override
            public long getAsLong() {
                return sClock.get();
            }
        });
        st.resetForWorldLoad();
        check(st.recordFrameNanos(8_000_000L) == null, "8ms frame before 5s checkpoint");
        check(st.recordFrameNanos(16_000_000L) == null, "exact 16ms is not > 16ms");
        check(st.recordFrameNanos(16_500_000L) == null, "16.5ms counts as > 16ms");
        check(st.recordFrameNanos(35_000_000L) == null, "35ms counts as > 16ms and > 33ms");
        sClock.addAndGet(5_000_000_000L);
        String s5 = st.recordFrameNanos(125_000_000L);
        check(s5 != null && s5.contains("t_s=5") && s5.contains("frames_total=5")
            && s5.contains("frames_gt_16ms=3") && s5.contains("frames_gt_33ms=2")
            && s5.contains("frames_gt_100ms=1") && s5.contains("max_frame_us=125000"),
            "5s spike checkpoint formatting: " + s5);
        check(st.recordFrameNanos(4_000_000L) == null, "no duplicate 5s checkpoint");
        st.resetForWorldLoad();
        checkEq(0L, st.framesTotal(), "FrameSpikeTracker resets on world load");
        checkEq(0L, st.maxFrameUs(), "FrameSpikeTracker maxFrameUs resets on world load");

        // 6. Synthetic prepareLevels RULE_SPAWN_CHUNK_RADIUS save/restore (normal, exception, fast_world_load=false)
        //    and IntegratedServer keypair deferral + lazy init on publishServer.
        String prevFastProp = System.getProperty(WorldLoadAccel.PROP_FAST_WORLD_LOAD);
        MarrowBridge.WorldLoadHook prevWlHook = MarrowBridge.worldLoadHook;
        try {
            List<MvEntry> es = new ArrayList<MvEntry>();
            es.add(rawClass(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "com/marrow/hostcore/MinecraftAdapter21Test$FakeMcServer"));
            es.add(rawClass(WorldLoadAccel.MOJANG_INTEGRATED_SERVER, "com/marrow/hostcore/MinecraftAdapter21Test$FakeIntServer"));
            es.add(rawClass(WorldLoadAccel.MOJANG_BLOCKABLE_EVENT_LOOP, "com/marrow/hostcore/MinecraftAdapter21Test$FakeEventLoop"));
            es.add(rawClass(WorldLoadAccel.MOJANG_GAME_RULES, "com/marrow/hostcore/MinecraftAdapter21Test$FakeGameRules"));
            es.add(rawClass(WorldLoadAccel.MOJANG_GAME_RULES_KEY, "com/marrow/hostcore/MinecraftAdapter21Test$FakeRuleKey"));
            es.add(rawClass(WorldLoadAccel.MOJANG_GAME_RULES_VALUE, "com/marrow/hostcore/MinecraftAdapter21Test$FakeRuleValue"));
            es.add(rawClass(WorldLoadAccel.MOJANG_GAME_RULES_INT, "com/marrow/hostcore/MinecraftAdapter21Test$FakeIntRule"));
            es.add(rawClass(WorldLoadAccel.MOJANG_CHUNK_PROGRESS, "com/marrow/hostcore/MinecraftAdapter21Test$FakeProgress"));
            es.add(rawField(WorldLoadAccel.MOJANG_GAME_RULES, "RULE_SPAWN_CHUNK_RADIUS", "SPAWN_KEY",
                "Lcom/marrow/hostcore/MinecraftAdapter21Test$FakeRuleKey;"));
            es.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "initializeKeyPair", "()V", "initKp", "()V"));
            es.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "getKeyPair", "()Ljava/security/KeyPair;", "getKp", "()Ljava/security/KeyPair;"));
            es.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "prepareLevels",
                "(L" + WorldLoadAccel.MOJANG_CHUNK_PROGRESS + ";)V", "prep",
                "(Lcom/marrow/hostcore/MinecraftAdapter21Test$FakeProgress;)V"));
            es.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "waitUntilNextTick", "()V", "waitTick", "()V"));
            es.add(rawMethod(WorldLoadAccel.MOJANG_BLOCKABLE_EVENT_LOOP, "runAllTasks", "()V", "runTasks", "()V"));
            es.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "getGameRules",
                "()L" + WorldLoadAccel.MOJANG_GAME_RULES + ";", "rules",
                "()Lcom/marrow/hostcore/MinecraftAdapter21Test$FakeGameRules;"));
            es.add(rawMethod(WorldLoadAccel.MOJANG_INTEGRATED_SERVER, "isPublished", "()Z", "isPub", "()Z"));
            es.add(rawMethod(WorldLoadAccel.MOJANG_GAME_RULES, "getRule",
                "(L" + WorldLoadAccel.MOJANG_GAME_RULES_KEY + ";)L" + WorldLoadAccel.MOJANG_GAME_RULES_VALUE + ";",
                "rule", "(Lcom/marrow/hostcore/MinecraftAdapter21Test$FakeRuleKey;)Lcom/marrow/hostcore/MinecraftAdapter21Test$FakeRuleValue;"));
            es.add(rawMethod(WorldLoadAccel.MOJANG_GAME_RULES_INT, "get", "()I", "getVal", "()I"));
            es.add(rawMethod(WorldLoadAccel.MOJANG_GAME_RULES_INT, "set",
                "(IL" + WorldLoadAccel.MOJANG_MINECRAFT_SERVER + ";)V", "setVal",
                "(ILcom/marrow/hostcore/MinecraftAdapter21Test$FakeMcServer;)V"));
            SymbolTable fakeSym = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, es));
            HostDiagRing diag = new HostDiagRing();
            MarrowBridge.WorldLoadHook hook = WorldLoadAccel.createBridgeHook(fakeSym, pt, diag);
            MarrowBridge.setWorldLoadHook(hook);

            // Default fast_world_load=true:
            System.clearProperty(WorldLoadAccel.PROP_FAST_WORLD_LOAD);
            FakeIntServer isrv = new FakeIntServer();
            FakeMcServer dsrv = new FakeMcServer();
            check(MarrowBridge.shouldDeferKeyPair(isrv), "unpublished IntegratedServer defers keypair");
            check(!MarrowBridge.shouldDeferKeyPair(dsrv), "non-integrated MinecraftServer never defers keypair");
            isrv.published = true;
            check(!MarrowBridge.shouldDeferKeyPair(isrv), "published IntegratedServer does not defer keypair");
            isrv.published = false;
            checkEq(0, isrv.initKpCalls, "keypair not generated before publishServer");
            MarrowBridge.onBeforePublishServer(isrv);
            checkEq(1, isrv.initKpCalls, "publishServer triggers lazy keypair generation");
            check(isrv.keyPair != null, "lazy keypair initialized");
            MarrowBridge.onBeforePublishServer(isrv);
            checkEq(1, isrv.initKpCalls, "second publishServer does not regenerate keypair");

            // prepareLevels zeros spawnChunkRadius inside call, restores to 2, and notifies server once on success.
            isrv.rules.spawnRadius.val = 2;
            isrv.rules.spawnRadius.serverNotifyCount = 0;
            MarrowBridge.invokePrepareLevels(isrv, new FakeProgress());
            checkEq(0, isrv.radiusSeenInPrep, "prepareLevels saw spawnChunkRadius == 0");
            checkEq(2, isrv.rules.spawnRadius.val, "prepareLevels restored spawnChunkRadius == 2");
            checkEq(1, isrv.rules.spawnRadius.serverNotifyCount, "prepareLevels triggered non-blocking server restore callback");

            // waitUntilNextTick redirect runs runAllTasks instead of sleeping.
            MarrowBridge.invokePrepareLevelsWait(isrv);
            checkEq(1, isrv.runTasksCalls, "invokePrepareLevelsWait runs runAllTasks on integrated server");
            checkEq(0, isrv.waitTickCalls, "invokePrepareLevelsWait skips waitUntilNextTick on integrated server");

            // prepareLevels restores spawnChunkRadius even when an exception is thrown (without server callback).
            isrv.rules.spawnRadius.val = 5;
            isrv.rules.spawnRadius.serverNotifyCount = 0;
            isrv.throwInPrep = true;
            boolean caught = false;
            try {
                MarrowBridge.invokePrepareLevels(isrv, new FakeProgress());
            } catch (IllegalStateException expected) {
                caught = "boom-prep".equals(expected.getMessage());
            }
            check(caught, "prepareLevels propagates exception cleanly");
            checkEq(0, isrv.radiusSeenInPrep, "prepareLevels saw 0 before throwing");
            checkEq(5, isrv.rules.spawnRadius.val, "prepareLevels restored spawnChunkRadius == 5 after exception");
            checkEq(0, isrv.rules.spawnRadius.serverNotifyCount, "exception path restores silently without server callback");
            isrv.throwInPrep = false;

            // fast_world_load=false bypasses deferral, spawnChunkRadius zeroing, and wait skip.
            System.setProperty(WorldLoadAccel.PROP_FAST_WORLD_LOAD, "false");
            check(!WorldLoadAccel.isFastWorldLoadEnabled(), "fast_world_load=false disables acceleration");
            check(!MarrowBridge.shouldDeferKeyPair(isrv), "fast_world_load=false disables keypair deferral");
            isrv.rules.spawnRadius.val = 3;
            MarrowBridge.invokePrepareLevels(isrv, new FakeProgress());
            checkEq(3, isrv.radiusSeenInPrep, "fast_world_load=false leaves spawnChunkRadius untouched");
            MarrowBridge.invokePrepareLevelsWait(isrv);
            checkEq(1, isrv.waitTickCalls, "fast_world_load=false invokes waitUntilNextTick");
        } finally {
            if (prevFastProp == null) {
                System.clearProperty(WorldLoadAccel.PROP_FAST_WORLD_LOAD);
            } else {
                System.setProperty(WorldLoadAccel.PROP_FAST_WORLD_LOAD, prevFastProp);
            }
            MarrowBridge.setWorldLoadHook(prevWlHook);
        }

        // 7. Page-cache prefetch helper reads level.dat + r.0.0.mca + spawn region bounded to maxWorlds.
        Path tmpSaves = Files.createTempDirectory("marrow-wla-prefetch-");
        try {
            Path w1 = tmpSaves.resolve("world_spawn");
            Files.createDirectories(w1.resolve("region"));
            ByteArrayOutputStream nbtRaw = new ByteArrayOutputStream();
            java.io.DataOutputStream dos = new java.io.DataOutputStream(nbtRaw);
            dos.writeByte(10); dos.writeUTF(""); // root compound
            dos.writeByte(10); dos.writeUTF("Data");
            dos.writeByte(3); dos.writeUTF("SpawnX"); dos.writeInt(1024); // region x = 2
            dos.writeByte(3); dos.writeUTF("SpawnZ"); dos.writeInt(-513); // region z = -2
            dos.writeByte(0); // end Data
            dos.writeByte(0); // end root
            dos.flush();
            ByteArrayOutputStream gzOut = new ByteArrayOutputStream();
            try (java.util.zip.GZIPOutputStream gz = new java.util.zip.GZIPOutputStream(gzOut)) {
                gz.write(nbtRaw.toByteArray());
            }
            byte[] levelDat = gzOut.toByteArray();
            int[] parsedSpawn = WorldLoadAccel.parseSpawnBlockXZ(levelDat);
            check(parsedSpawn != null && parsedSpawn[0] == 1024 && parsedSpawn[1] == -513,
                "parseSpawnBlockXZ extracts SpawnX/SpawnZ from gzipped level.dat");
            Files.write(w1.resolve("level.dat"), levelDat);
            Files.write(w1.resolve("region").resolve("r.0.0.mca"), new byte[128]);
            Files.write(w1.resolve("region").resolve("r.2.-2.mca"), new byte[256]);
            long bytesRead = WorldLoadAccel.prefetchSavesSync(tmpSaves, 10, 1024 * 1024);
            checkEq((long) levelDat.length + 128L + 256L, bytesRead, "prefetchSavesSync warms level.dat, r.0.0.mca, and spawn region");
        } finally {
            HostSuite.tryDeleteTree(tmpSaves);
        }

        // 8. Verify patched 1.21.1 MinecraftServer, IntegratedServer (guo), and Minecraft (fgo) via JDK 24+ ClassFile.verify().
        Path prismDir = findPrismDir();
        if (prismDir != null) {
            Path jar21 = prismDir.resolve("libraries").resolve("com").resolve("mojang")
                .resolve("minecraft").resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
            if (Files.isRegularFile(jar21)) {
                List<MvEntry> e21 = new ArrayList<MvEntry>();
                e21.add(rawClass(WorldLoadAccel.MOJANG_MINECRAFT, "fgo"));
                e21.add(rawClass(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "net/minecraft/server/MinecraftServer"));
                e21.add(rawClass(WorldLoadAccel.MOJANG_INTEGRATED_SERVER, "guo"));
                e21.add(rawClass(WorldLoadAccel.MOJANG_CHUNK_PROGRESS, "ard"));
                e21.add(rawClass("net/minecraft/world/level/GameType", "dct"));
                e21.add(rawClass("net/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess", "erf$c"));
                e21.add(rawClass("net/minecraft/server/packs/repository/PackRepository", "atp"));
                e21.add(rawClass("net/minecraft/server/WorldStem", "alp"));
                e21.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "initializeKeyPair", "()V", "U", "()V"));
                e21.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "loadLevel", "()V", "t_", "()V"));
                e21.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "prepareLevels",
                    "(L" + WorldLoadAccel.MOJANG_CHUNK_PROGRESS + ";)V", "b", "(Lard;)V"));
                e21.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "waitUntilNextTick", "()V", "v_", "()V"));
                e21.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "runServer", "()V", "y", "()V"));
                e21.add(rawMethod(WorldLoadAccel.MOJANG_INTEGRATED_SERVER, "publishServer",
                    "(Lnet/minecraft/world/level/GameType;ZI)Z", "a", "(Ldct;ZI)Z"));
                e21.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT, "doWorldLoad",
                    "(Lnet/minecraft/world/level/storage/LevelStorageSource$LevelStorageAccess;Lnet/minecraft/server/packs/repository/PackRepository;Lnet/minecraft/server/WorldStem;Z)V",
                    "a", "(Lerf$c;Latp;Lalp;Z)V"));
                SymbolTable sym21 = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, e21));
                HostDiagRing diag = new HostDiagRing();
                HostCoreAgent.CoreClassTransformer serverTx = new HostCoreAgent.CoreClassTransformer(
                    HostAbi.MC_1_21_1, false, true, sym21, null, null, diag);
                check(!serverTx.mayTransformClass("net/minecraft/server/MinecraftServer"),
                    "dedicated server CoreClassTransformer skips world-load hooks");
                HostCoreAgent.CoreClassTransformer clientTx = new HostCoreAgent.CoreClassTransformer(
                    HostAbi.MC_1_21_1, false, false, sym21, null, null, diag);
                String[] targets = new String[] { "net/minecraft/server/MinecraftServer", "guo", "fgo" };
                Verifier24 v21 = Verifier24.create(Collections.singletonList(jar21));
                try (JarFile jf = new JarFile(jar21.toFile())) {
                    for (int i = 0; i < targets.length; i++) {
                        String t = targets[i];
                        check(clientTx.mayTransformClass(t), "client CoreClassTransformer targets " + t);
                        JarEntry je = jf.getJarEntry(t + ".class");
                        check(je != null, "1.21.1 jar contains " + t + ".class");
                        byte[] orig = readEntry(jf, je);
                        byte[] patched = clientTx.transform(null, t, null, null, orig);
                        check(patched != null && !Arrays.equals(orig, patched), "world-load hooks patch " + t);
                        if (v21 != null && patched != null && !"fgo".equals(t)) {
                            List<VerifyError> errs = v21.verify(patched);
                            check(errs.isEmpty(), "ClassFile.verify(world-load " + t + ")"
                                + (errs.isEmpty() ? "" : ": " + errs.get(0)));
                        }
                    }
                }
                checkEq(0L, clientTx.errorCount(), "CoreClassTransformer errorCount == 0 for world-load hooks");
            }
        }
    }

    private static void testWorldStemPrewarmerAndEmptyLight21() throws Exception {
        // 1. LIGHT_LAYER_EMPTY retry policy: sy < 3 stays out of retries; sy >= 3 retries only when !lightCorrect.
        for (int sy = -4; sy <= 2; sy++) {
            check(!MinecraftAdapter21.shouldRetrySectionLight(
                0, sy, MinecraftAdapter21.LIGHT_LAYER_EMPTY, MinecraftAdapter21.LIGHT_LAYER_PRESENT, false),
                "Overworld underground sy=" + sy + " empty sky does not retry");
            check(!MinecraftAdapter21.shouldRetrySectionLight(
                0, sy, MinecraftAdapter21.LIGHT_LAYER_EMPTY, MinecraftAdapter21.LIGHT_LAYER_EMPTY, true),
                "Overworld underground sy=" + sy + " lightCorrect empty sky does not retry");
        }
        for (int sy = 3; sy <= 6; sy++) {
            check(MinecraftAdapter21.shouldRetrySectionLight(
                0, sy, MinecraftAdapter21.LIGHT_LAYER_EMPTY, MinecraftAdapter21.LIGHT_LAYER_PRESENT, false),
                "Overworld surface sy=" + sy + " empty sky retries when !lightCorrect");
            check(!MinecraftAdapter21.shouldRetrySectionLight(
                0, sy, MinecraftAdapter21.LIGHT_LAYER_EMPTY, MinecraftAdapter21.LIGHT_LAYER_MISSING, true),
                "Overworld surface sy=" + sy + " empty sky skipped when lightCorrect");
            check(!MinecraftAdapter21.shouldRetrySectionLight(
                0, sy, MinecraftAdapter21.LIGHT_LAYER_PRESENT, MinecraftAdapter21.LIGHT_LAYER_MISSING, false),
                "Overworld surface sy=" + sy + " present sky skipped");
        }
        check(!MinecraftAdapter21.shouldRetrySectionLight(
            -1, 4, MinecraftAdapter21.LIGHT_LAYER_EMPTY, MinecraftAdapter21.LIGHT_LAYER_EMPTY, false),
            "Nether empty block light does not retry");
        check(MinecraftAdapter21.shouldRetrySectionLight(
            -1, 4, MinecraftAdapter21.LIGHT_LAYER_EMPTY, MinecraftAdapter21.LIGHT_LAYER_MISSING, false),
            "Nether missing block light still retries");

        // 2. Single-use CAS claim semantics, key mismatches, eviction, shutdown, and fast_world_load=false.
        SymbolTable emptySym = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, Collections.<MvEntry>emptyList()));
        final AtomicReference<String> clotKeyRef = new AtomicReference<String>("clot-v1");
        final AtomicLong clock = new AtomicLong(1_000_000_000L);
        WorldLoadAccel.PhaseTracker phases = new WorldLoadAccel.PhaseTracker(new LongSupplier() {
            @Override
            public long getAsLong() {
                return clock.get();
            }
        });
        HostDiagRing diag = new HostDiagRing();
        WorldStemPrewarmer pw = new WorldStemPrewarmer(emptySym, phases, diag, new Supplier<String>() {
            @Override
            public String get() {
                return clotKeyRef.get();
            }
        });
        final String prevProp = System.getProperty(WorldLoadAccel.PROP_FAST_WORLD_LOAD);
        try {
            System.setProperty(WorldLoadAccel.PROP_FAST_WORLD_LOAD, "true");
            WorldStemPrewarmer.WorldStemKey baseKey = new WorldStemPrewarmer.WorldStemKey(
                HostAbi.MC_1_21_1, "clot-v1", Arrays.asList("vanilla", "marrow:clot"),
                "feat-vanilla", "INTEGRATED", 2, false
            );
            final AtomicInteger closes1 = new AtomicInteger();
            WorldStemPrewarmer.PrewarmedWorldBase base1 = new WorldStemPrewarmer.PrewarmedWorldBase(
                new AutoCloseable() {
                    @Override
                    public void close() {
                        closes1.incrementAndGet();
                    }
                },
                "wg", "dpwg", "dpdim", "alc", baseKey, null
            );
            pw.installSlotForTest(new WorldStemPrewarmer.PrewarmSlot(
                baseKey, CompletableFuture.completedFuture(base1), null, null
            ));

            // Mismatches on every single key dimension must miss AND leave the slot unconsumed and unclosed.
            WorldStemPrewarmer.WorldStemKey[] mismatches = new WorldStemPrewarmer.WorldStemKey[] {
                new WorldStemPrewarmer.WorldStemKey(HostAbi.MC_1_21_1, "clot-v1", Arrays.asList("vanilla", "file/custom"), "feat-vanilla", "INTEGRATED", 2, false),
                new WorldStemPrewarmer.WorldStemKey(HostAbi.MC_1_21_1, "clot-v1", Arrays.asList("vanilla", "marrow:clot"), "feat-bundle", "INTEGRATED", 2, false),
                new WorldStemPrewarmer.WorldStemKey(HostAbi.MC_1_21_1, "clot-v2", Arrays.asList("vanilla", "marrow:clot"), "feat-vanilla", "INTEGRATED", 2, false),
                new WorldStemPrewarmer.WorldStemKey(HostAbi.MC_1_21_1, "clot-v1", Arrays.asList("vanilla", "marrow:clot"), "feat-vanilla", "INTEGRATED", 2, true),
                new WorldStemPrewarmer.WorldStemKey(HostAbi.MC_1_21_1, "clot-v1", Arrays.asList("vanilla", "marrow:clot"), "feat-vanilla", "DEDICATED", 2, false),
                new WorldStemPrewarmer.WorldStemKey(HostAbi.MC_1_21_1, "clot-v1", Arrays.asList("vanilla", "marrow:clot"), "feat-vanilla", "INTEGRATED", 4, false),
                new WorldStemPrewarmer.WorldStemKey(HostAbi.MC_26_1_2, "clot-v1", Arrays.asList("vanilla", "marrow:clot"), "feat-vanilla", "INTEGRATED", 2, false),
            };
            for (int i = 0; i < mismatches.length; i++) {
                check(pw.tryClaimSlot(mismatches[i]) == null, "WorldStemKey mismatch[" + i + "] returns null");
                check(pw.hasSlot(), "WorldStemKey mismatch[" + i + "] does not consume slot");
                checkEq(0, closes1.get(), "WorldStemKey mismatch[" + i + "] does not close rm");
            }

            // fast_world_load=false disables claim and leaves slot unconsumed.
            System.setProperty(WorldLoadAccel.PROP_FAST_WORLD_LOAD, "false");
            check(pw.tryClaimSlot(baseKey) == null, "fast_world_load=false misses claim");
            check(pw.hasSlot(), "fast_world_load=false does not consume slot");
            check(!pw.requestPrewarm(MinecraftAdapter21Test.class.getClassLoader()),
                "fast_world_load=false suppresses requestPrewarm");
            System.setProperty(WorldLoadAccel.PROP_FAST_WORLD_LOAD, "true");

            // Concurrent CAS race: exactly 1 of 8 callers claims ownership.
            int racers = 8;
            final CountDownLatch ready = new CountDownLatch(racers);
            final CountDownLatch go = new CountDownLatch(1);
            final CountDownLatch done = new CountDownLatch(racers);
            final AtomicInteger wins = new AtomicInteger();
            final WorldStemPrewarmer pwRef = pw;
            final WorldStemPrewarmer.WorldStemKey keyRef = baseKey;
            ExecutorService pool = Executors.newFixedThreadPool(racers);
            try {
                for (int r = 0; r < racers; r++) {
                    pool.execute(new Runnable() {
                        @Override
                        public void run() {
                            ready.countDown();
                            try {
                                go.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS);
                                if (pwRef.tryClaimSlot(keyRef) != null) {
                                    wins.incrementAndGet();
                                }
                            } catch (InterruptedException ignored) {
                                Thread.currentThread().interrupt();
                            } finally {
                                done.countDown();
                            }
                        }
                    });
                }
                check(ready.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "CAS racers ready");
                go.countDown();
                check(done.await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "CAS racers finished");
            } finally {
                pool.shutdownNow();
            }
            checkEq(1, wins.get(), "exactly one concurrent caller wins CAS claim");
            check(!pw.hasSlot(), "slot cleared after single-use CAS claim");
            checkEq(0, closes1.get(), "claiming slot does not close caller-owned rm");
            check(pw.tryClaimSlot(baseKey) == null, "second sequential claim misses after consume");

            // Eviction closes already-completed unconsumed slot once; pending evicted slot closes on completion.
            final AtomicInteger closesCompleted = new AtomicInteger();
            final AtomicInteger closesPending = new AtomicInteger();
            final AtomicInteger closesShutdown = new AtomicInteger();
            WorldStemPrewarmer.PrewarmedWorldBase bComp = new WorldStemPrewarmer.PrewarmedWorldBase(
                new AutoCloseable() { @Override public void close() { closesCompleted.incrementAndGet(); } },
                "wg", "dpwg", "dpdim", "alc", baseKey, null
            );
            WorldStemPrewarmer.PrewarmedWorldBase bPend = new WorldStemPrewarmer.PrewarmedWorldBase(
                new AutoCloseable() { @Override public void close() { closesPending.incrementAndGet(); } },
                "wg", "dpwg", "dpdim", "alc", baseKey, null
            );
            WorldStemPrewarmer.PrewarmedWorldBase bShut = new WorldStemPrewarmer.PrewarmedWorldBase(
                new AutoCloseable() { @Override public void close() { closesShutdown.incrementAndGet(); } },
                "wg", "dpwg", "dpdim", "alc", baseKey, null
            );
            CompletableFuture<WorldStemPrewarmer.PrewarmedWorldBase> pendFut =
                new CompletableFuture<WorldStemPrewarmer.PrewarmedWorldBase>();
            pw.installSlotForTest(new WorldStemPrewarmer.PrewarmSlot(baseKey, CompletableFuture.completedFuture(bComp), null, null));
            pw.installSlotForTest(new WorldStemPrewarmer.PrewarmSlot(baseKey, pendFut, null, null));
            checkEq(1, closesCompleted.get(), "evicting completed unconsumed slot closes rm once");
            checkEq(0, closesPending.get(), "pending slot not closed before completion");
            pw.installSlotForTest(new WorldStemPrewarmer.PrewarmSlot(baseKey, CompletableFuture.completedFuture(bShut), null, null));
            pendFut.complete(bPend);
            checkEq(1, closesPending.get(), "evicted pending slot closes rm once when completed");

            // Shutdown closes unconsumed slot once, never touches already-consumed base1, and is idempotent.
            pw.shutdown();
            pw.shutdown();
            checkEq(1, closesShutdown.get(), "shutdown closes unconsumed slot exactly once");
            checkEq(0, closes1.get(), "shutdown does not close already-consumed entry");
            check(!pw.requestPrewarm(MinecraftAdapter21Test.class.getClassLoader()),
                "shutdown rejects subsequent requestPrewarm");

            // 3. End-to-end MarrowBridge.invokeWorldLoaderLoad against fake WorldLoader classes.
            testWorldStemPrewarmerEndToEnd(clotKeyRef, phases, diag);

            // 4. PhaseTracker records resources_cache_hit across beginWorldLoad and resets on next world load.
            phases.recordResourcesCacheHit(true);
            phases.beginWorldLoad();
            String hitLine = phases.markFirstWorldFrameAndFormat();
            check(hitLine != null && hitLine.contains("resources_cache_hit=1"),
                "phase_ms promotes pre-doWorldLoad resources_cache_hit=1: " + hitLine);
            phases.beginWorldLoad();
            String missLine = phases.markFirstWorldFrameAndFormat();
            check(missLine != null && missLine.contains("resources_cache_hit=0"),
                "phase_ms resets resources_cache_hit=0 on next world load: " + missLine);
        } finally {
            pw.shutdown();
            if (prevProp == null) {
                System.clearProperty(WorldLoadAccel.PROP_FAST_WORLD_LOAD);
            } else {
                System.setProperty(WorldLoadAccel.PROP_FAST_WORLD_LOAD, prevProp);
            }
        }

        // 5. JDK 25 ClassFile.verify() on patched real 1.21.1 WorldOpenFlows (ftm) and CreateWorldScreen (ftc).
        Path prismDir = findPrismDir();
        if (prismDir != null) {
            Path jar21 = prismDir.resolve("libraries").resolve("com").resolve("mojang")
                .resolve("minecraft").resolve("1.21.1").resolve("minecraft-1.21.1-client.jar");
            if (Files.isRegularFile(jar21)) {
                List<MvEntry> e21 = new ArrayList<MvEntry>();
                e21.add(rawClass(WorldLoadAccel.MOJANG_MINECRAFT, "fgo"));
                e21.add(rawClass(WorldStemPrewarmer.MOJANG_SCREEN, "fod"));
                e21.add(rawClass(WorldStemPrewarmer.MOJANG_WORLD_OPEN_FLOWS, "ftm"));
                e21.add(rawClass(WorldStemPrewarmer.MOJANG_CREATE_WORLD_SCREEN, "ftc"));
                e21.add(rawClass(WorldStemPrewarmer.MOJANG_WORLD_LOADER, "alo"));
                e21.add(rawClass(WorldStemPrewarmer.MOJANG_INIT_CONFIG, "alo$c"));
                e21.add(rawClass(WorldStemPrewarmer.MOJANG_PACK_CONFIG, "alo$d"));
                e21.add(rawClass(WorldStemPrewarmer.MOJANG_RESULT_FACTORY, "alo$e"));
                e21.add(rawClass(WorldStemPrewarmer.MOJANG_WORLD_DATA_SUPPLIER, "alo$f"));
                e21.add(rawMethod(WorldStemPrewarmer.MOJANG_WORLD_LOADER, "load",
                    WorldStemPrewarmer.DESC_WORLD_LOADER_LOAD,
                    "a", "(Lalo$c;Lalo$f;Lalo$e;Ljava/util/concurrent/Executor;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"));
                e21.add(rawMethod(WorldStemPrewarmer.MOJANG_WORLD_OPEN_FLOWS, "loadWorldDataBlocking",
                    WorldStemPrewarmer.DESC_LOAD_WORLD_DATA_BLOCKING,
                    "a", "(Lalo$d;Lalo$f;Lalo$e;)Ljava/lang/Object;"));
                e21.add(rawMethod(WorldStemPrewarmer.MOJANG_CREATE_WORLD_SCREEN, "openFresh",
                    WorldStemPrewarmer.DESC_CREATE_WORLD_OPEN_FRESH,
                    "a", "(Lfgo;Lfod;)V"));
                SymbolTable sym21 = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, e21));
                HostCoreAgent.CoreClassTransformer srvTx = new HostCoreAgent.CoreClassTransformer(
                    HostAbi.MC_1_21_1, false, true, sym21, null, null, diag);
                check(!srvTx.mayTransformClass("ftm"), "dedicated server skips ftm");
                check(!srvTx.mayTransformClass("ftc"), "dedicated server skips ftc");
                HostCoreAgent.CoreClassTransformer cliTx = new HostCoreAgent.CoreClassTransformer(
                    HostAbi.MC_1_21_1, false, false, sym21, null, null, diag);
                List<Path> hJars = new ArrayList<Path>();
                hJars.add(jar21);
                Path libsDir = prismDir.resolve("libraries");
                for (String rel : MC_1211_LIB_HINTS) {
                    Path p = libsDir.resolve(rel.replace('/', File.separatorChar));
                    if (Files.isRegularFile(p)) {
                        hJars.add(p);
                    }
                }
                Verifier24 v21 = Verifier24.create(hJars);
                String[] targets = new String[] { "ftm", "ftc" };
                try (JarFile jf = new JarFile(jar21.toFile())) {
                    for (int i = 0; i < targets.length; i++) {
                        String t = targets[i];
                        check(cliTx.mayTransformClass(t), "client CoreClassTransformer targets " + t);
                        JarEntry je = jf.getJarEntry(t + ".class");
                        check(je != null, "1.21.1 jar contains " + t + ".class");
                        byte[] orig = readEntry(jf, je);
                        byte[] patched = cliTx.transform(null, t, null, null, orig);
                        check(patched != null && !Arrays.equals(orig, patched), "WorldStem hook patches " + t);
                        if (v21 != null && patched != null) {
                            List<VerifyError> errs = v21.verify(patched);
                            check(errs.isEmpty(), "ClassFile.verify(world-stem " + t + ")"
                                + (errs.isEmpty() ? "" : ": " + errs.get(0)));
                        }
                    }
                }
                checkEq(0L, cliTx.errorCount(), "CoreClassTransformer errorCount == 0 for ftm/ftc");
            }
        }
    }

    private static void testWorldStemPrewarmerEndToEnd(
        final AtomicReference<String> clotKeyRef,
        WorldLoadAccel.PhaseTracker phases,
        HostDiagRing diag
    ) throws Exception {
        FakeWsp.reset();
        String pfx = FakeWsp.class.getName().replace('.', '/') + "$";
        List<MvEntry> es = new ArrayList<MvEntry>();
        es.add(rawClass(WorldStemPrewarmer.MOJANG_UTIL, pfx + "Util"));
        es.add(rawClass(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, pfx + "Server"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_COMMAND_SELECTION, pfx + "CmdSel"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_LAYERED_REGISTRY_ACCESS, pfx + "Layered"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_REGISTRY_ACCESS, pfx + "RegAcc"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_REGISTRY_ACCESS_FROZEN, pfx + "Frozen"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_REGISTRY_DATA_LOADER, pfx + "Rdl"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_REGISTRY_LAYER, pfx + "Layer"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_RELOADABLE_RESOURCES, pfx + "ReloadRes"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_WORLD_LOADER, pfx + "WorldLoader"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_DATA_LOAD_CONTEXT, pfx + "Ctx"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_DATA_LOAD_OUTPUT, pfx + "Out"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_INIT_CONFIG, pfx + "InitCfg"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_PACK_CONFIG, pfx + "PackCfg"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_RESULT_FACTORY, pfx + "Factory"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_WORLD_DATA_SUPPLIER, pfx + "Supplier"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_PACK_TYPE, pfx + "PackType"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_PACK, pfx + "Pack"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_PACK_REPOSITORY, pfx + "PackRepo"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_PACK_SOURCE, pfx + "PackSource"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_SERVER_PACKS_SOURCE, pfx + "SrvPacks"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_CLOSEABLE_RM, pfx + "CloseRm"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_MULTI_PACK_RM, pfx + "MultiRm"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_RESOURCE_MANAGER, pfx + "Rm"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_FEATURE_FLAG_SET, pfx + "Features"));
        es.add(rawClass(WorldStemPrewarmer.MOJANG_WORLD_DATA_CONFIG, pfx + "Wdc"));
        es.add(rawField(WorldStemPrewarmer.MOJANG_COMMAND_SELECTION, "INTEGRATED", "INTEGRATED", "L" + pfx + "CmdSel;"));
        es.add(rawField(WorldStemPrewarmer.MOJANG_REGISTRY_DATA_LOADER, "WORLDGEN_REGISTRIES", "WG", "Ljava/util/List;"));
        es.add(rawField(WorldStemPrewarmer.MOJANG_REGISTRY_DATA_LOADER, "DIMENSION_REGISTRIES", "DIM", "Ljava/util/List;"));
        es.add(rawField(WorldStemPrewarmer.MOJANG_REGISTRY_LAYER, "WORLDGEN", "WORLDGEN", "L" + pfx + "Layer;"));
        es.add(rawField(WorldStemPrewarmer.MOJANG_REGISTRY_LAYER, "DIMENSIONS", "DIMENSIONS", "L" + pfx + "Layer;"));
        es.add(rawField(WorldStemPrewarmer.MOJANG_PACK_TYPE, "SERVER_DATA", "SERVER_DATA", "L" + pfx + "PackType;"));
        es.add(rawField(WorldStemPrewarmer.MOJANG_PACK_SOURCE, "WORLD", "WORLD", "L" + pfx + "PackSource;"));
        es.add(rawField(WorldStemPrewarmer.MOJANG_PACK_SOURCE, "SERVER", "SERVER", "L" + pfx + "PackSource;"));
        es.add(rawField(WorldStemPrewarmer.MOJANG_WORLD_DATA_CONFIG, "DEFAULT", "DEFAULT", "L" + pfx + "Wdc;"));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_UTIL, "backgroundExecutor", "()Ljava/util/concurrent/ExecutorService;", "bg", "()Ljava/util/concurrent/ExecutorService;"));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_WORLD_LOADER, "load", WorldStemPrewarmer.DESC_WORLD_LOADER_LOAD, "load", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_SERVER_PACKS_SOURCE, "createVanillaTrustedRepository", "()L" + WorldStemPrewarmer.MOJANG_PACK_REPOSITORY + ";", "create", ""));
        es.add(rawMethod(WorldLoadAccel.MOJANG_MINECRAFT_SERVER, "configurePackRepository",
            "(L" + WorldStemPrewarmer.MOJANG_PACK_REPOSITORY + ";L" + WorldStemPrewarmer.MOJANG_WORLD_DATA_CONFIG + ";ZZ)L" + WorldStemPrewarmer.MOJANG_WORLD_DATA_CONFIG + ";", "cfg", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_PACK_REPOSITORY, "getSelectedPacks", "()Ljava/util/Collection;", "selected", "()Ljava/util/Collection;"));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_PACK_REPOSITORY, "openAllSelected", "()Ljava/util/List;", "openAll", "()Ljava/util/List;"));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_PACK, "getId", "()Ljava/lang/String;", "id", "()Ljava/lang/String;"));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_PACK, "getPackSource", "()L" + WorldStemPrewarmer.MOJANG_PACK_SOURCE + ";", "src", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_RESOURCE_MANAGER, "listResources", "(Ljava/lang/String;Ljava/util/function/Predicate;)Ljava/util/Map;", "listRes", "(Ljava/lang/String;Ljava/util/function/Predicate;)Ljava/util/Map;"));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_REGISTRY_LAYER, "createRegistryAccess", "()L" + WorldStemPrewarmer.MOJANG_LAYERED_REGISTRY_ACCESS + ";", "create", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_LAYERED_REGISTRY_ACCESS, "getAccessForLoading", "(Ljava/lang/Object;)L" + WorldStemPrewarmer.MOJANG_REGISTRY_ACCESS_FROZEN + ";", "forLoad", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_LAYERED_REGISTRY_ACCESS, "replaceFrom", "(Ljava/lang/Object;[L" + WorldStemPrewarmer.MOJANG_REGISTRY_ACCESS_FROZEN + ";)L" + WorldStemPrewarmer.MOJANG_LAYERED_REGISTRY_ACCESS + ";", "replace", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_REGISTRY_DATA_LOADER, "load", "(L" + WorldStemPrewarmer.MOJANG_RESOURCE_MANAGER + ";L" + WorldStemPrewarmer.MOJANG_REGISTRY_ACCESS + ";Ljava/util/List;)L" + WorldStemPrewarmer.MOJANG_REGISTRY_ACCESS_FROZEN + ";", "load", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_RELOADABLE_RESOURCES, "loadResources",
            "(L" + WorldStemPrewarmer.MOJANG_RESOURCE_MANAGER + ";L" + WorldStemPrewarmer.MOJANG_LAYERED_REGISTRY_ACCESS + ";L" + WorldStemPrewarmer.MOJANG_FEATURE_FLAG_SET + ";L" + WorldStemPrewarmer.MOJANG_COMMAND_SELECTION + ";ILjava/util/concurrent/Executor;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;", "loadRes", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_RELOADABLE_RESOURCES, "updateRegistryTags", "()V", "updateTags", "()V"));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_WORLD_DATA_CONFIG, "enabledFeatures", "()L" + WorldStemPrewarmer.MOJANG_FEATURE_FLAG_SET + ";", "features", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_INIT_CONFIG, "packConfig", "()L" + WorldStemPrewarmer.MOJANG_PACK_CONFIG + ";", "packCfg", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_INIT_CONFIG, "commandSelection", "()L" + WorldStemPrewarmer.MOJANG_COMMAND_SELECTION + ";", "cmdSel", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_INIT_CONFIG, "functionCompilationLevel", "()I", "perm", "()I"));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_PACK_CONFIG, "packRepository", "()L" + WorldStemPrewarmer.MOJANG_PACK_REPOSITORY + ";", "repo", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_PACK_CONFIG, "initialDataConfig", "()L" + WorldStemPrewarmer.MOJANG_WORLD_DATA_CONFIG + ";", "initial", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_PACK_CONFIG, "safeMode", "()Z", "safe", "()Z"));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_PACK_CONFIG, "initMode", "()Z", "init", "()Z"));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_WORLD_DATA_SUPPLIER, "get", "(L" + WorldStemPrewarmer.MOJANG_DATA_LOAD_CONTEXT + ";)L" + WorldStemPrewarmer.MOJANG_DATA_LOAD_OUTPUT + ";", "get", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_DATA_LOAD_OUTPUT, "cookie", "()Ljava/lang/Object;", "cookie", "()Ljava/lang/Object;"));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_DATA_LOAD_OUTPUT, "finalDimensions", "()L" + WorldStemPrewarmer.MOJANG_REGISTRY_ACCESS_FROZEN + ";", "dims", ""));
        es.add(rawMethod(WorldStemPrewarmer.MOJANG_RESULT_FACTORY, "create",
            "(L" + WorldStemPrewarmer.MOJANG_CLOSEABLE_RM + ";L" + WorldStemPrewarmer.MOJANG_RELOADABLE_RESOURCES + ";L" + WorldStemPrewarmer.MOJANG_LAYERED_REGISTRY_ACCESS + ";Ljava/lang/Object;)Ljava/lang/Object;", "create", ""));

        SymbolTable sym = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, es));
        WorldStemPrewarmer pw = new WorldStemPrewarmer(sym, phases, diag, new Supplier<String>() {
            @Override
            public String get() {
                return clotKeyRef.get();
            }
        });
        MarrowBridge.WorldLoadHook prevHook = MarrowBridge.worldLoadHook;
        Executor direct = new Executor() {
            @Override
            public void execute(Runnable r) {
                r.run();
            }
        };
        try {
            MarrowBridge.setWorldLoadHook(WorldLoadAccel.createBridgeHook(sym, phases, diag, pw));
            check(pw.requestPrewarm(FakeWsp.class.getClassLoader()), "requestPrewarm schedules background pre-warm");
            check(FakeWsp.lastLoadLatch.get().await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "pre-warm completed loadResources");
            // Wait briefly for whenComplete publication.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(HostSuite.HANG_SECONDS);
            while (System.nanoTime() < deadline && (!pw.hasSlot() || !FakeWsp.prewarmDone.get())) {
                Thread.yield();
            }
            check(pw.hasSlot(), "pre-warm populated slot");
            check(!pw.requestPrewarm(FakeWsp.class.getClassLoader()),
                "duplicate requestPrewarm with same clotKey is a no-op");
            checkEq(0, FakeWsp.updateTagsCalls.get(), "pre-warm must NOT call updateRegistryTags off game thread");
            check(FakeWsp.lastReloaded.get() != null, "ReloadableServerResources created during pre-warm");

            // World-sourced datapack misses and does NOT consume the pre-warmed slot.
            FakeWsp.PackRepo customRepo = new FakeWsp.PackRepo(Arrays.asList(
                new FakeWsp.Pack("vanilla", FakeWsp.PackSource.BUILT_IN),
                new FakeWsp.Pack("marrow:clot", FakeWsp.PackSource.WORLD)
            ));
            FakeWsp.InitCfg customCfg = new FakeWsp.InitCfg(
                new FakeWsp.PackCfg(customRepo, FakeWsp.Wdc.DEFAULT, false, false),
                FakeWsp.CmdSel.INTEGRATED, 2
            );
            Object customRes = MarrowBridge.invokeWorldLoaderLoad(customCfg, FakeWsp.supplier("world-custom"), FakeWsp.FACTORY, direct, direct)
                .get(5L, TimeUnit.SECONDS);
            checkEq("vanilla-load", customRes, "world-sourced pack falls back to vanilla");
            checkEq(1, FakeWsp.vanillaLoadCalls.get(), "vanilla WorldLoader.load called once on world-pack miss");
            checkEq(0, phases.resourcesCacheHit(), "miss records resources_cache_hit=0");
            check(pw.hasSlot(), "world-pack miss does not consume slot");

            // Matching load consumes slot, merges finalDimensions, calls updateRegistryTags once, skips vanilla.
            FakeWsp.PackRepo matchRepo = new FakeWsp.PackRepo(Arrays.asList(
                new FakeWsp.Pack("vanilla", FakeWsp.PackSource.BUILT_IN),
                new FakeWsp.Pack("marrow:clot", FakeWsp.PackSource.BUILT_IN)
            ));
            FakeWsp.InitCfg matchCfg = new FakeWsp.InitCfg(
                new FakeWsp.PackCfg(matchRepo, FakeWsp.Wdc.DEFAULT, false, false),
                FakeWsp.CmdSel.INTEGRATED, 2
            );
            Object hitRes = MarrowBridge.invokeWorldLoaderLoad(matchCfg, FakeWsp.supplier("world-1"), FakeWsp.FACTORY, direct, direct)
                .get(5L, TimeUnit.SECONDS);
            checkEq("stem:world-1:dims=dims-world-1", hitRes, "hit merges per-world finalDimensions and returns stem");
            checkEq(1, FakeWsp.vanillaLoadCalls.get(), "hit skips vanilla WorldLoader.load");
            checkEq(1, FakeWsp.updateTagsCalls.get(), "hit calls updateRegistryTags exactly once on game executor");
            checkEq(1, phases.resourcesCacheHit(), "hit records resources_cache_hit=1");
            check(!pw.hasSlot(), "hit consumes single-use slot");

            // Second matching load misses (single-use slot already consumed).
            Object missRes = MarrowBridge.invokeWorldLoaderLoad(matchCfg, FakeWsp.supplier("world-2"), FakeWsp.FACTORY, direct, direct)
                .get(5L, TimeUnit.SECONDS);
            checkEq("vanilla-load", missRes, "second matching load misses after consumption");
            checkEq(2, FakeWsp.vanillaLoadCalls.get(), "second matching load invokes vanilla WorldLoader.load");
            checkEq(0, phases.resourcesCacheHit(), "second load records resources_cache_hit=0");

            // In-flight pre-warm that fails mid-flight fails open to vanilla and closes its rm once.
            FakeWsp.failNextLoad.set(true);
            FakeWsp.rmCloseCount.set(0);
            CompletableFuture<FakeWsp.ReloadRes> gate = new CompletableFuture<FakeWsp.ReloadRes>();
            FakeWsp.pendingGate.set(gate);
            FakeWsp.lastLoadLatch.set(new CountDownLatch(1));
            check(pw.requestPrewarm(FakeWsp.class.getClassLoader()), "re-warm after consumption succeeds");
            check(FakeWsp.lastLoadLatch.get().await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "in-flight loadResources started");
            CompletableFuture<?> inflightFut = MarrowBridge.invokeWorldLoaderLoad(
                matchCfg, FakeWsp.supplier("world-3"), FakeWsp.FACTORY, direct, direct
            );
            gate.completeExceptionally(new RuntimeException("boom-prewarm"));
            checkEq("vanilla-load", inflightFut.get(5L, TimeUnit.SECONDS), "failed in-flight pre-warm fails open to vanilla");
            checkEq(3, FakeWsp.vanillaLoadCalls.get(), "failed in-flight pre-warm calls vanilla");
            checkEq(0, phases.resourcesCacheHit(), "failed in-flight pre-warm records resources_cache_hit=0");
            checkEq(1, FakeWsp.rmCloseCount.get(), "failed in-flight pre-warm closes rm once");

            // dataSupplier throwing on a completed hit closes the consumed rm once and returns failed future.
            FakeWsp.failNextLoad.set(false);
            FakeWsp.pendingGate.set(null);
            FakeWsp.rmCloseCount.set(0);
            FakeWsp.prewarmDone.set(false);
            FakeWsp.lastLoadLatch.set(new CountDownLatch(1));
            check(pw.requestPrewarm(FakeWsp.class.getClassLoader()), "re-warm for supplier-throw test");
            check(FakeWsp.lastLoadLatch.get().await(HostSuite.HANG_SECONDS, TimeUnit.SECONDS), "supplier-throw pre-warm loaded");
            FakeWsp.Supplier throwingSup = new FakeWsp.Supplier() {
                @Override
                public FakeWsp.Out get(FakeWsp.Ctx ctx) {
                    throw new IllegalArgumentException("bad-level-dat");
                }
            };
            CompletableFuture<?> badFut = MarrowBridge.invokeWorldLoaderLoad(matchCfg, throwingSup, FakeWsp.FACTORY, direct, direct);
            boolean threw = false;
            try {
                badFut.get(5L, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException expected) {
                threw = expected.getCause() instanceof IllegalArgumentException;
            }
            check(threw, "dataSupplier failure propagates as failed CompletableFuture");
            checkEq(1, FakeWsp.rmCloseCount.get(), "dataSupplier failure closes consumed rm once");
        } finally {
            pw.shutdown();
            MarrowBridge.setWorldLoadHook(prevHook);
            FakeWsp.shutdownPool();
        }
    }

    static final class FakeWsp {
        static final AtomicInteger vanillaLoadCalls = new AtomicInteger();
        static final AtomicInteger updateTagsCalls = new AtomicInteger();
        static final AtomicInteger rmCloseCount = new AtomicInteger();
        static final AtomicReference<ReloadRes> lastReloaded = new AtomicReference<ReloadRes>();
        static final AtomicReference<CountDownLatch> lastLoadLatch = new AtomicReference<CountDownLatch>(new CountDownLatch(1));
        static final AtomicReference<CompletableFuture<ReloadRes>> pendingGate = new AtomicReference<CompletableFuture<ReloadRes>>();
        static final java.util.concurrent.atomic.AtomicBoolean failNextLoad = new java.util.concurrent.atomic.AtomicBoolean();
        static final java.util.concurrent.atomic.AtomicBoolean prewarmDone = new java.util.concurrent.atomic.AtomicBoolean();
        static volatile ExecutorService bgPool;

        static void reset() {
            vanillaLoadCalls.set(0);
            updateTagsCalls.set(0);
            rmCloseCount.set(0);
            lastReloaded.set(null);
            lastLoadLatch.set(new CountDownLatch(1));
            pendingGate.set(null);
            failNextLoad.set(false);
            prewarmDone.set(false);
            bgPool = Executors.newSingleThreadExecutor();
        }

        static void shutdownPool() {
            ExecutorService p = bgPool;
            bgPool = null;
            if (p != null) {
                p.shutdownNow();
            }
        }

        enum CmdSel { INTEGRATED, DEDICATED }
        enum Layer {
            WORLDGEN, DIMENSIONS;
            static Layered create() { return new Layered("static"); }
        }
        enum PackType { SERVER_DATA }
        enum PackSource { BUILT_IN, WORLD, SERVER }
        static final class Features {
            static final Features VANILLA = new Features("vanilla");
            final String name;
            Features(String name) { this.name = name; }
            @Override public boolean equals(Object o) { return o instanceof Features && name.equals(((Features) o).name); }
            @Override public int hashCode() { return name.hashCode(); }
        }
        static final class Wdc {
            static final Wdc DEFAULT = new Wdc(Features.VANILLA);
            final Features f;
            Wdc(Features f) { this.f = f; }
            Features features() { return f; }
        }
        static final class Pack {
            final String id;
            final PackSource src;
            Pack(String id, PackSource src) { this.id = id; this.src = src; }
            String id() { return id; }
            PackSource src() { return src; }
        }
        static final class PackRepo {
            final List<Pack> packs;
            PackRepo(List<Pack> packs) { this.packs = packs; }
            Collection<Pack> selected() { return packs; }
            List<Object> openAll() { return Collections.<Object>singletonList("open"); }
        }
        static final class SrvPacks {
            static PackRepo create() {
                return new PackRepo(Arrays.asList(
                    new Pack("vanilla", PackSource.BUILT_IN),
                    new Pack("marrow:clot", PackSource.BUILT_IN)
                ));
            }
        }
        static final class Server {
            static Wdc cfg(PackRepo r, Wdc init, boolean initMode, boolean safeMode) {
                return init;
            }
        }
        interface Rm {
            Map<Object, Object> listRes(String dir, Predicate<Object> pred);
        }
        interface CloseRm extends Rm, AutoCloseable {
            @Override void close();
        }
        static final class MultiRm implements CloseRm {
            MultiRm(PackType pt, List<Object> packs) {}
            @Override public Map<Object, Object> listRes(String dir, Predicate<Object> pred) { return Collections.emptyMap(); }
            @Override public void close() { rmCloseCount.incrementAndGet(); }
        }
        interface RegAcc {}
        static final class Frozen implements RegAcc {
            final String label;
            Frozen(String label) { this.label = label; }
        }
        static final class Layered {
            final String label;
            Layered(String label) { this.label = label; }
            static Layered create() { return new Layered("static"); }
            Frozen forLoad(Object layer) { return new Frozen("loading-" + layer); }
            Layered replace(Object layer, Frozen... vals) {
                return new Layered(label + "+" + layer + "=" + vals[0].label);
            }
        }
        static final class Rdl {
            static final List<String> WG = Collections.singletonList("wg");
            static final List<String> DIM = Collections.singletonList("dim");
            static Frozen load(Rm rm, RegAcc acc, List<String> regs) {
                return new Frozen("rdl-" + regs.get(0));
            }
        }
        static final class ReloadRes {
            static CompletableFuture<ReloadRes> loadRes(
                Rm rm, Layered l, Features f, CmdSel cmd, int perm, Executor bg, Executor apply
            ) {
                ReloadRes rr = new ReloadRes();
                lastReloaded.set(rr);
                CompletableFuture<ReloadRes> gate = pendingGate.get();
                if (gate != null) {
                    lastLoadLatch.get().countDown();
                    return gate;
                }
                CompletableFuture<ReloadRes> fut = new CompletableFuture<ReloadRes>();
                apply.execute(new Runnable() {
                    @Override
                    public void run() {
                        fut.complete(rr);
                        prewarmDone.set(true);
                        lastLoadLatch.get().countDown();
                    }
                });
                return fut;
            }
            void updateTags() { updateTagsCalls.incrementAndGet(); }
        }
        static final class Util {
            static ExecutorService bg() { return bgPool; }
        }
        static final class PackCfg {
            final PackRepo r; final Wdc w; final boolean safe; final boolean init;
            PackCfg(PackRepo r, Wdc w, boolean safe, boolean init) { this.r = r; this.w = w; this.safe = safe; this.init = init; }
            PackRepo repo() { return r; }
            Wdc initial() { return w; }
            boolean safe() { return safe; }
            boolean init() { return init; }
        }
        static final class InitCfg {
            final PackCfg pc; final CmdSel cmd; final int perm;
            InitCfg(PackCfg pc, CmdSel cmd, int perm) { this.pc = pc; this.cmd = cmd; this.perm = perm; }
            PackCfg packCfg() { return pc; }
            CmdSel cmdSel() { return cmd; }
            int perm() { return perm; }
        }
        static final class Ctx {
            Ctx(Rm rm, Wdc w, Frozen wg, Frozen dim) {}
        }
        static final class Out {
            final Object cookie; final Frozen dims;
            Out(Object cookie, Frozen dims) { this.cookie = cookie; this.dims = dims; }
            Object cookie() { return cookie; }
            Frozen dims() { return dims; }
        }
        interface Supplier {
            Out get(Ctx ctx);
        }
        interface Factory {
            Object create(CloseRm rm, ReloadRes res, Layered l, Object cookie);
        }
        static Supplier supplier(final String name) {
            return new Supplier() {
                @Override
                public Out get(Ctx ctx) {
                    return new Out(name, new Frozen("dims-" + name));
                }
            };
        }
        static final Factory FACTORY = new Factory() {
            @Override
            public Object create(CloseRm rm, ReloadRes res, Layered l, Object cookie) {
                int idx = l.label.lastIndexOf('=');
                return "stem:" + cookie + ":dims=" + (idx >= 0 ? l.label.substring(idx + 1) : l.label);
            }
        };
        static final class WorldLoader {
            static CompletableFuture<Object> load(InitCfg ic, Supplier sup, Factory fac, Executor bg, Executor game) {
                vanillaLoadCalls.incrementAndGet();
                return CompletableFuture.<Object>completedFuture("vanilla-load");
            }
        }
    }

    static class FakeEventLoop {
        int runTasksCalls;
        protected void runTasks() { runTasksCalls++; }
    }

    static class FakeProgress {}
    static class FakeRuleKey {}
    static class FakeRuleValue {}

    static final class FakeIntRule extends FakeRuleValue {
        int val;
        int serverNotifyCount;
        int getVal() { return val; }
        void setVal(int v, FakeMcServer srv) {
            val = v;
            if (srv != null) {
                serverNotifyCount++;
            }
        }
    }

    static final class FakeGameRules {
        static final FakeRuleKey SPAWN_KEY = new FakeRuleKey();
        final FakeIntRule spawnRadius = new FakeIntRule();
        FakeRuleValue rule(FakeRuleKey k) { return k == SPAWN_KEY ? spawnRadius : null; }
    }

    static class FakeMcServer extends FakeEventLoop {
        final FakeGameRules rules = new FakeGameRules();
        java.security.KeyPair keyPair;
        int initKpCalls;
        int waitTickCalls;
        int radiusSeenInPrep = -1;
        boolean throwInPrep;

        protected void initKp() {
            initKpCalls++;
            try {
                java.security.KeyPairGenerator g = java.security.KeyPairGenerator.getInstance("RSA");
                g.initialize(512);
                keyPair = g.generateKeyPair();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        public java.security.KeyPair getKp() { return keyPair; }

        private void prep(FakeProgress p) {
            radiusSeenInPrep = rules.spawnRadius.val;
            if (throwInPrep) {
                throw new IllegalStateException("boom-prep");
            }
        }

        protected void waitTick() { waitTickCalls++; }

        public FakeGameRules rules() { return rules; }
    }

    static final class FakeIntServer extends FakeMcServer {
        boolean published;
        public boolean isPub() { return published; }
    }
    private static void testSlowFrameJavaAndPlayerJoinMark21() throws Exception {
        Path tmp = Files.createTempDirectory("marrow-mc21-slowframe-");
        try {
            // 1. Pre-init adapter suppresses slow_frame_java output.
            MockBackend b = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("rt"), HostAbi.MC_1_21_1, true, false, false);
            rt.loadMappings(buildFakeMvmap());
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            long t = 10_000_000_000L;
            check(ad.finishSlowFrameJava(t, 1L) == null, "first frame anchors wall time");
            t += 200_000_000L;
            check(ad.finishSlowFrameJava(t, 2L) == null, "pre-init adapter suppresses slow_frame_java");

            // 2. Post-init adapter emits formatted breakdown > 100 ms, obeys 250 ms cooldown and 30-log cap.
            rt.init();
            try {
                t += 50_000_000L;
                check(ad.finishSlowFrameJava(t, 3L) == null, "50 ms frame stays quiet");
                MarrowBridge.renderLevelAccumNs = 12_000_000L;
                t += 150_000_000L;
                String line = ad.finishSlowFrameJava(t, 4L);
                check(line != null && line.equals(
                    "[Marrow] slow_frame_java frame=4 total_ms=150 tick_ms=0 ingest_ms=0 light_ms=0 world_ms=12 hud_ms=0 swap_ms=0 dirty_ms=0 mmdl2_ms=0 other_ms=138"),
                    "slow_frame_java line formatting: " + line);
                // 2b. prewarmChunkIngestRing allocates idempotently; swap/dirty/other accumulators report cleanly.
                OffHeapRegion ring1 = ad.prewarmChunkIngestRing();
                OffHeapRegion ring2 = ad.prewarmChunkIngestRing();
                check(ring1 != null && ring1 == ring2, "prewarmChunkIngestRing allocates idempotently");
                checkEq(32L * 1024L * 1024L, ChunkIngestBridge.capacity(ring1), "prewarmChunkIngestRing is 32 MiB");
                ad.setSlowFrameSwapNsForTest(25_000_000L);
                ad.setSlowFrameDirtyNsForTest(15_000_000L);
                t += 300_000_000L;
                String lineSwap = ad.finishSlowFrameJava(t, 5L);
                check(lineSwap != null && lineSwap.contains("swap_ms=25") && lineSwap.contains("dirty_ms=15")
                    && lineSwap.contains("other_ms=260"),
                    "slow_frame_java swap/dirty/other breakdown: " + lineSwap);
                // 2c. onSectionDirty defers excess sections once >= 2 ms budget is spent on the render thread.
                ad.setRenderThreadForTest(Thread.currentThread());
                rt.hostFrame().putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, HostAbi.HOOK_TERRAIN_REBUILD);
                rt.syncHooksMask();
                ad.setSlowFrameDirtyNsForTest(MinecraftAdapter21.PENDING_INGEST_BUDGET_NS);
                int beforeDeferred = ad.pendingIngestRetrySizeForTest();
                ad.onSectionDirty(null, 11, 2, 13, HostAbi.MC_1_21_1);
                checkEq(beforeDeferred + 1, ad.pendingIngestRetrySizeForTest(),
                    "onSectionDirty defers to pendingIngestRetry when over 2 ms frame budget");
                // 2d. VesselMmdl2Exporter.replaceBiomes preserves prefix bytes and updates biome count + CRC-32.
                VesselMmdl2Exporter.Mmdl2Builder mb = new VesselMmdl2Exporter.Mmdl2Builder();
                mb.addEmptyState();
                mb.addEmptyState();
                byte[] baseBytes = mb.build();
                VesselMmdl2Exporter.BiomeColorEntry[] biomes = new VesselMmdl2Exporter.BiomeColorEntry[] {
                    VesselMmdl2Exporter.BiomeColorEntry.fromRgb(0x79C05A, 0x59AE30, 0x3F76E4),
                    VesselMmdl2Exporter.BiomeColorEntry.fromRgb(0xBFB755, 0xAEA42A, 0x3F76E4)
                };
                VesselMmdl2Exporter.ExportResult patched = VesselMmdl2Exporter.replaceBiomes(baseBytes, biomes, mb.stats());
                VesselMmdl2Exporter.Header ph = VesselMmdl2Exporter.verify(patched.bytes(), patched.crc32());
                checkEq(2L, ph.stateCount(), "replaceBiomes preserves stateCount");
                checkEq(2L, ph.biomeCount(), "replaceBiomes updates biomeCount");
                checkEq(baseBytes.length + 2 * VesselMmdl2Exporter.BIOME_ENTRY_BYTES, patched.byteLength(),
                    "replaceBiomes updates totalBytes");
                check(patched.crc32() != VesselMmdl2Exporter.computeCrc32(baseBytes),
                    "replaceBiomes recomputes CRC-32");
                // Cooldown suppresses 120 ms later; emits again 300 ms later.
                t += 120_000_000L;
                check(ad.finishSlowFrameJava(t, 6L) == null, "cooldown suppresses slow_frame_java");
                t += 300_000_000L;
                String line2 = ad.finishSlowFrameJava(t, 7L);
                check(line2 != null && line2.startsWith("[Marrow] slow_frame_java frame=7 total_ms=300"),
                    "post-cooldown slow_frame_java emits: " + line2);
                int emitted = 3;
                for (int i = 0; i < 40; i++) {
                    t += 300_000_000L;
                    if (ad.finishSlowFrameJava(t, 8L + i) != null) {
                        emitted++;
                    }
                }
                checkEq(30, emitted, "slow_frame_java capped at 30 logs per run");

                // 3. MarrowBridge.onRenderLevelBegin/End accumulates non-negative nanos even with null listener.
                MarrowBridge.renderLevelBeginNs = 0L;
                MarrowBridge.renderLevelAccumNs = 0L;
                MarrowBridge.onRenderLevelBegin();
                MarrowBridge.onRenderLevelEnd();
                checkEq(0L, MarrowBridge.renderLevelBeginNs, "renderLevelBeginNs cleared after end");
                check(MarrowBridge.renderLevelAccumNs >= 0L, "renderLevelAccumNs non-negative");

                // 4. WorldLoadAccel.markPlayerJoin marks PHASE_PLAYER_JOIN once on the global tracker.
                WorldLoadAccel.phases().beginWorldLoad();
                checkEq(-1L, WorldLoadAccel.phases().phaseNanos(WorldLoadAccel.PHASE_PLAYER_JOIN),
                    "player_join starts unset after beginWorldLoad");
                check(WorldLoadAccel.markPlayerJoin(), "markPlayerJoin marks PHASE_PLAYER_JOIN");
                check(!WorldLoadAccel.markPlayerJoin(), "markPlayerJoin second call returns false");
                check(WorldLoadAccel.phases().phaseNanos(WorldLoadAccel.PHASE_PLAYER_JOIN) >= 0L,
                    "player_join timestamp recorded");
            } finally {
                rt.shutdown();
            }
        } finally {
            HostSuite.tryDeleteTree(tmp);
        }
    }

    public static final class V29GrAmbig21 {
        public final V29LtAmbig21 lt = new V29LtAmbig21();
        public V29LtAmbig21 m() { return lt; }
    }
    public static final class V29McAmbig21 {
        public V29Level21 r = new V29Level21();
        public V29Entity21 s = new V29Entity21();
        public V29Opts21 m = new V29Opts21();
        public V29GrAmbig21 j = new V29GrAmbig21();
    }

    private static List<MvEntry> buildLightmapBaseEntries(Class<?> mcCls) {
        List<MvEntry> e = new ArrayList<MvEntry>();
        e.add(rawClass(Mc21PatchPlan.MOJANG_MINECRAFT, iname(mcCls)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_LEVEL, iname(V29Level21.class)));
        e.add(rawClass(Mc21PatchPlan.MOJANG_CLIENT_LEVEL, iname(V29Level21.class)));
        e.add(rawClass("net/minecraft/resources/ResourceKey", iname(V29Rk21.class)));
        e.add(rawClass("net/minecraft/resources/ResourceLocation", "java/lang/String"));
        e.add(rawClass("net/minecraft/client/Options", iname(V29Opts21.class)));
        e.add(rawClass("net/minecraft/client/OptionInstance", iname(V29OptInst21.class)));
        e.add(rawClass("net/minecraft/world/entity/LivingEntity", iname(V29Entity21.class)));
        e.add(rawClass("net/minecraft/world/entity/player/Player", iname(V29Entity21.class)));
        e.add(rawClass("net/minecraft/world/effect/MobEffects", iname(V29MobEffects21.class)));
        e.add(rawClass("net/minecraft/core/Holder", "java/lang/Object"));
        e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "level", "r", ldesc(V29Level21.class)));
        e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "player", "s", ldesc(V29Entity21.class)));
        e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "options", "m", ldesc(V29Opts21.class)));
        e.add(rawField("net/minecraft/world/effect/MobEffects", "NIGHT_VISION", "p", "Ljava/lang/Object;"));
        e.add(rawField("net/minecraft/world/effect/MobEffects", "DARKNESS", "G", "Ljava/lang/Object;"));
        e.add(rawMethod("net/minecraft/world/entity/LivingEntity", "hasEffect",
            "(Lnet/minecraft/core/Holder;)Z", "b", "(Ljava/lang/Object;)Z"));
        e.add(rawMethod("net/minecraft/client/Options", "gamma",
            "()Lnet/minecraft/client/OptionInstance;", "ag", "()" + ldesc(V29OptInst21.class)));
        e.add(rawMethod("net/minecraft/client/OptionInstance", "get",
            "()Ljava/lang/Object;", "c", "()Ljava/lang/Object;"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "dimension",
            "()Lnet/minecraft/resources/ResourceKey;", "af", "()" + ldesc(V29Rk21.class)));
        e.add(rawMethod("net/minecraft/resources/ResourceKey", "location",
            "()Lnet/minecraft/resources/ResourceLocation;", "a", "()Ljava/lang/String;"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getDayTime", "()J", "aa", "()J"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getRainLevel", "(F)F", "d", "(F)F"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_LEVEL, "getThunderLevel", "(F)F", "b", "(F)F"));
        e.add(rawMethod(Mc21PatchPlan.MOJANG_CLIENT_LEVEL, "getSkyFlashTime", "()I", "getSkyFlashTime", "()I"));
        return e;
    }

    private static void testLightmapLatchGuardAndInvalidation21() throws Exception {
        VesselSuite suite = VesselSuite.getInstance();
        suite.resetForTest();
        Path tmp = Files.createTempDirectory("marrow-ad21-lm-latch-");
        try {
            // 1. Unique boolean fallback on LightTexture prevents caching when updateLightTexture == false.
            List<MvEntry> e = buildLightmapBaseEntries(V29Mc21.class);
            e.add(rawClass(Mc21PatchPlan.MOJANG_GAME_RENDERER, iname(V29Gr21.class)));
            e.add(rawClass(Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, iname(V29Lt21.class)));
            e.add(rawClass("net/minecraft/client/gui/screens/Screen", "java/lang/Object"));
            e.add(rawClass(WorldLoadAccel.MOJANG_RECEIVING_LEVEL_SCREEN, iname(V29RecvScreen21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "gameRenderer", "j", ldesc(V29Gr21.class)));
            e.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "screen", "screen", "Ljava/lang/Object;"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_MINECRAFT, "setScreen",
                "(Lnet/minecraft/client/gui/screens/Screen;)V", "setScreen", "(Ljava/lang/Object;)V"));
            e.add(rawMethod(Mc21PatchPlan.MOJANG_GAME_RENDERER, "lightTexture",
                "()L" + Mc21PatchPlan.MOJANG_LIGHT_TEXTURE + ";", "m", "()" + ldesc(V29Lt21.class)));

            HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmp.resolve("c1"), HostAbi.MC_1_21_1, true, false, false);
            rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, e));
            MinecraftAdapter21 ad = new MinecraftAdapter21(rt);
            try {
                ad.install();
                V29Mc21 mc = new V29Mc21();
                mc.r.dayTime = 4500L;
                mc.j.lt.g = false;
                ad.onInit(mc, HostAbi.MC_1_21_1);
                check(suite.framePacer() != null && suite.lightmapKeyProvider() != null,
                    "lm-latch: suite initialized by onInit");
                check(suite.applyConfig(VesselConfigBridge.KEY_PROFILE, VesselConfigBridge.PROFILE_BALANCED),
                    "lm-latch: apply balanced profile");

                VesselSuite.LightmapKeyProvider lmp = suite.lightmapKeyProvider();
                VesselDynamicFramePacer.RenderFactorCache rfc = suite.framePacer().renderFactorCache();
                long[] out = new long[1];

                // First join frame before LightTexture.tick(): updateLightTexture is false.
                check(!lmp.readLightmapEnvKey(0.5f, out), "lm-latch: updateLightTexture=false returns false");
                check(!VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: HEAD_VETO fails open when updateLightTexture=false");
                checkEq(0L, rfc.lightmapRecomputes(), "lm-latch: no cache write while updateLightTexture=false");
                checkEq(0L, rfc.lightmapSkips(), "lm-latch: no skip while updateLightTexture=false");

                // Next tick sets updateLightTexture=true with identical dayTime=4500: must NOT be vetoed.
                mc.j.lt.g = true;
                check(!VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: first dirty call after clean frame recomputes instead of latching");
                checkEq(1L, rfc.lightmapRecomputes(), "lm-latch: first dirty call recorded 1 recompute");

                // Vanilla clears updateLightTexture=false after upload; intra-tick frame does not touch cache.
                mc.j.lt.g = false;
                check(!VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: intra-tick clean frame fails open to vanilla early return");
                checkEq(1L, rfc.lightmapRecomputes(), "lm-latch: intra-tick clean frame leaves recomputes unchanged");

                // Next tick sets updateLightTexture=true with unchanged env: skips redundant upload.
                mc.j.lt.g = true;
                check(VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: steady dirty frame skips after real upload");
                checkEq(1L, rfc.lightmapSkips(), "lm-latch: steady dirty frame recorded 1 skip");

                // Gamma change while updateLightTexture=false (e.g. paused) must not latch new key early.
                mc.j.lt.g = false;
                mc.m.g.val = Double.valueOf(1.0d);
                check(!VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: gamma change while clean fails open");
                mc.j.lt.g = true;
                check(!VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: first dirty frame after gamma change recomputes");
                check(VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: steady dirty frame after gamma recompute skips");

                // Anchor lastObservedClientLevel and re-prime cache so dismissal checks isolate screen invalidation.
                ad.onFrameBegin(mc);
                check(!VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: initial ClientLevel observation invalidates cached lightmap key");
                check(VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: re-primed steady call skips before ReceivingLevelScreen");

                // Direct ReceivingLevelScreen check fails open even when updateLightTexture=true.
                mc.screen = new V29RecvScreen21();
                check(!lmp.readLightmapEnvKey(0.5f, out),
                    "lm-latch: ReceivingLevelScreen fails open directly");
                // onFrameBegin tracks lastWasReceivingScreen=true; clearing screen invalidates cache.
                ad.onFrameBegin(mc);
                check(!VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: fails open while ReceivingLevelScreen is active");
                long recomputesBeforeClose = rfc.lightmapRecomputes();
                mc.screen = null;
                ad.onFrameBegin(mc);
                check(!VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: ReceivingLevelScreen dismissal invalidates cached lightmap key");
                checkEq(recomputesBeforeClose + 1L, rfc.lightmapRecomputes(),
                    "lm-latch: post-dismissal call triggers recompute");
                check(VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: steady post-dismissal call skips");

                // Fast world-load dismissal on tick also invalidates the cached lightmap key.
                mc.screen = new V29RecvScreen21();
                ad.onTick(mc, HostAbi.MC_1_21_1);
                if (mc.screen == null) {
                    check(!VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                        "lm-latch: fast-dismissed ReceivingLevelScreen invalidates cached lightmap key");
                    check(VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                        "lm-latch: steady call skips after fast-dismissal recompute");
                } else {
                    mc.screen = null;
                    ad.onFrameBegin(mc);
                    check(!VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                        "lm-latch: manual dismissal after tick invalidates cached lightmap key");
                    check(VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                        "lm-latch: steady call skips after manual dismissal");
                }

                // Client-level identity switch with identical dimension and dayTime invalidates cache.
                V29Level21 nextLevel = new V29Level21();
                nextLevel.dayTime = 4500L;
                mc.r = nextLevel;
                ad.onFrameBegin(mc);
                check(!VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: new ClientLevel instance invalidates cached lightmap key");
                check(VesselRuntime.shouldSkipLightmapUpdate(0.5f),
                    "lm-latch: steady call on new ClientLevel skips");
            } finally {
                ad.uninstall();
                suite.resetForTest();
                rt.shutdown();
            }

            // 2. Missing LightTexture mapping fails open.
            List<MvEntry> eMiss = buildLightmapBaseEntries(V29Mc21.class);
            HostCoreRuntime rtMiss = new HostCoreRuntime(new MockBackend(), tmp.resolve("c2"), HostAbi.MC_1_21_1, true, false, false);
            rtMiss.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, eMiss));
            MinecraftAdapter21 adMiss = new MinecraftAdapter21(rtMiss);
            try {
                adMiss.install();
                adMiss.onInit(new V29Mc21(), HostAbi.MC_1_21_1);
                VesselSuite.LightmapKeyProvider lmp = suite.lightmapKeyProvider();
                check(lmp != null && !lmp.readLightmapEnvKey(0.5f, new long[1]),
                    "lm-latch: missing LightTexture binding fails open");
            } finally {
                adMiss.uninstall();
                suite.resetForTest();
                rtMiss.shutdown();
            }

            // 3. Ambiguous unmapped LightTexture (two boolean fields) fails open; explicit mapping binds cleanly.
            List<MvEntry> eAmb = buildLightmapBaseEntries(V29McAmbig21.class);
            eAmb.add(rawClass(Mc21PatchPlan.MOJANG_GAME_RENDERER, iname(V29GrAmbig21.class)));
            eAmb.add(rawClass(Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, iname(V29LtAmbig21.class)));
            eAmb.add(rawField(Mc21PatchPlan.MOJANG_MINECRAFT, "gameRenderer", "j", ldesc(V29GrAmbig21.class)));
            eAmb.add(rawMethod(Mc21PatchPlan.MOJANG_GAME_RENDERER, "lightTexture",
                "()L" + Mc21PatchPlan.MOJANG_LIGHT_TEXTURE + ";", "m", "()" + ldesc(V29LtAmbig21.class)));
            HostCoreRuntime rtAmb = new HostCoreRuntime(new MockBackend(), tmp.resolve("c3"), HostAbi.MC_1_21_1, true, false, false);
            rtAmb.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, eAmb));
            MinecraftAdapter21 adAmb = new MinecraftAdapter21(rtAmb);
            try {
                adAmb.install();
                adAmb.onInit(new V29McAmbig21(), HostAbi.MC_1_21_1);
                VesselSuite.LightmapKeyProvider lmp = suite.lightmapKeyProvider();
                check(lmp != null && !lmp.readLightmapEnvKey(0.5f, new long[1]),
                    "lm-latch: ambiguous unmapped boolean fields fail open");
            } finally {
                adAmb.uninstall();
                suite.resetForTest();
                rtAmb.shutdown();
            }

            eAmb.add(rawField(Mc21PatchPlan.MOJANG_LIGHT_TEXTURE, "updateLightTexture", "g", "Z"));
            HostCoreRuntime rtExp = new HostCoreRuntime(new MockBackend(), tmp.resolve("c4"), HostAbi.MC_1_21_1, true, false, false);
            rtExp.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_21_1, eAmb));
            MinecraftAdapter21 adExp = new MinecraftAdapter21(rtExp);
            try {
                adExp.install();
                V29McAmbig21 mcExp = new V29McAmbig21();
                mcExp.j.lt.g = true;
                mcExp.j.lt.extra = false;
                adExp.onInit(mcExp, HostAbi.MC_1_21_1);
                VesselSuite.LightmapKeyProvider lmp = suite.lightmapKeyProvider();
                check(lmp != null && lmp.readLightmapEnvKey(0.5f, new long[1]),
                    "lm-latch: explicit updateLightTexture mapping binds g=true");
                mcExp.j.lt.g = false;
                mcExp.j.lt.extra = true;
                check(!lmp.readLightmapEnvKey(0.5f, new long[1]),
                    "lm-latch: explicit updateLightTexture mapping respects g=false over extra=true");
            } finally {
                adExp.uninstall();
                suite.resetForTest();
                rtExp.shutdown();
            }
        } finally {
            suite.resetForTest();
            HostSuite.tryDeleteTree(tmp);
        }
    }
    private static void checkEq(float expected, float actual, String msg) {
        check(Float.compare(expected, actual) == 0, msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static void checkEq(double expected, double actual, String msg) {
        check(Double.compare(expected, actual) == 0, msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        boolean eq = (expected == null) ? (actual == null) : expected.equals(actual);
        check(eq, msg + " (expected=" + expected + ", actual=" + actual + ")");
    }
}