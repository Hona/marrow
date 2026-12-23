package com.marrow.hostcore;

import com.marrow.hostcore.SyntheticMvmap.MvEntry;
import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.ClassFilePatcherV2.MethodHook;
import com.marrow.hostcore.MinecraftAdapter17.Lwjgl2Backend;
import com.marrow.hostcore.MinecraftAdapter17.RecipeLoadResult;
import com.marrow.hostcore.PlayerInvSync.MirrorStack;
import java.io.ByteArrayOutputStream;
import java.io.DataInput;
import java.io.DataOutput;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Pure Java 8 verification suite for {@link Mc17PatchPlan} and {@link MinecraftAdapter17}.
 *
 * <p>Resolves the real Blood-compiled {@code 1.7.10.mvmap} and vanilla
 * {@code minecraft-1.7.10-client.jar} exclusively through CLI arguments, system properties,
 * or environment variables (zero hardcoded user paths). Verifies every patched real 1.7.10
 * class with {@link ClassFilePatcherV2} (both framed and frameless {@code major == 50}, plus
 * HotSpot {@code -Xverify:all} and JDK 24+ {@code ClassFile.verify} when available), and tests
 * every 1.7.10 adapter audit fix.
 */
public final class MinecraftAdapter17Test {
    private static final String[] MC_1710_LIBS = {
        "org/lwjgl/lwjgl/lwjgl/2.9.4-nightly-20150209/lwjgl-2.9.4-nightly-20150209.jar",
        "org/lwjgl/lwjgl/lwjgl_util/2.9.4-nightly-20150209/lwjgl_util-2.9.4-nightly-20150209.jar",
        "com/google/guava/guava/17.0/guava-17.0.jar",
        "com/google/guava/guava/15.0/guava-15.0.jar",
        "com/google/code/gson/gson/2.2.4/gson-2.2.4.jar",
        "io/netty/netty-all/4.0.10.Final/netty-all-4.0.10.Final.jar",
        "com/mojang/netty/1.8.8/netty-1.8.8.jar",
        "com/mojang/authlib/1.5.21/authlib-1.5.21.jar",
        "com/mojang/realms/1.3.5/realms-1.3.5.jar",
        "org/apache/logging/log4j/log4j-api/2.0-beta9-fixed/log4j-api-2.0-beta9-fixed.jar",
        "org/apache/logging/log4j/log4j-core/2.0-beta9-fixed/log4j-core-2.0-beta9-fixed.jar",
        "commons-io/commons-io/2.4/commons-io-2.4.jar",
        "org/apache/commons/commons-lang3/3.1/commons-lang3-3.1.jar",
        "commons-codec/commons-codec/1.9/commons-codec-1.9.jar",
        "commons-compress/commons-compress/1.8.1/commons-compress-1.8.1.jar",
        "org/apache/commons/commons-compress/1.8.1/commons-compress-1.8.1.jar",
        "net/sf/trove4j/trove4j/3.0.3/trove4j-3.0.3.jar",
        "java3d/vecmath/1.3.1/vecmath-1.3.1.jar",
        "com/ibm/icu/icu4j-core-mojang/51.2/icu4j-core-mojang-51.2.jar",
        "net/sf/jopt-simple/jopt-simple/4.5/jopt-simple-4.5.jar",
        "tv/twitch/twitch/5.16/twitch-5.16.jar",
        "com/paulscode/codecjorbis/20101023/codecjorbis-20101023.jar",
        "com/paulscode/codecwav/20101023/codecwav-20101023.jar",
        "com/paulscode/libraryjavasound/20101123/libraryjavasound-20101123.jar",
        "com/paulscode/librarylwjglopenal/20100824/librarylwjglopenal-20100824.jar",
        "com/paulscode/soundsystem/20120107/soundsystem-20120107.jar"
    };

    private static int checks;

    private MinecraftAdapter17Test() {}

    /** Sink invoked by the executable major-50 frameless bytecode test under {@code -Xverify:all}. */
    public static final class FramelessSink {
        public static final AtomicInteger headCount = new AtomicInteger();
        public static final AtomicInteger tailCount = new AtomicInteger();
        public static final AtomicInteger beforeCount = new AtomicInteger();
        public static volatile boolean veto;

        public static void reset() {
            headCount.set(0);
            tailCount.set(0);
            beforeCount.set(0);
            veto = false;
        }

        public static void onHead() { headCount.incrementAndGet(); }
        public static void onTail() { tailCount.incrementAndGet(); }
        public static void onBefore() { beforeCount.incrementAndGet(); }
        public static boolean onVeto() { return veto; }
    }

    public static void main(String[] args) throws Exception {
        HostSuite.expectHostErrors("MC_FONT_MISSING: ", "invalid MTLV registry_remap: truncated frame");
        Path mvmapPath = resolvePathOpt(args, "--mvmap", "marrow.mvmap.1710", "MARROW_MVMAP_1710");
        if (mvmapPath == null) {
            Path dir = resolvePathOpt(args, "--mvmap-dir", "marrow.mvmap.dir", "MARROW_MVMAP_DIR");
            if (dir != null) {
                Path candidate = dir.resolve("1.7.10.mvmap");
                if (Files.isRegularFile(candidate)) {
                    mvmapPath = candidate;
                }
            }
        }
        Path mcJar = resolvePathOpt(args, "--mc-jar", "marrow.mc1710.jar", "MARROW_MC_1710_JAR");
        Path libsDir = resolvePathOpt(args, "--libs-dir", "marrow.prism.libs", "MARROW_PRISM_LIBS");
        boolean requireReal = hasFlag(args, "--require-real")
            || "1".equals(System.getenv("MARROW_REQUIRE_REAL_1710"));

        if (mcJar == null || libsDir == null) {
            Path prism = discoverPrismDir();
            if (prism != null) {
                Path candLibs = prism.resolve("libraries");
                if (libsDir == null && Files.isDirectory(candLibs)) {
                    libsDir = candLibs;
                }
                Path candJar = candLibs.resolve("com/mojang/minecraft/1.7.10/minecraft-1.7.10-client.jar");
                if (mcJar == null && Files.isRegularFile(candJar)) {
                    mcJar = candJar;
                }
            }
        }

        Path tmpRoot = Files.createTempDirectory("marrow-ad17-test-");
        try {
            SymbolTable real17 = null;
            if (mvmapPath != null && Files.isRegularFile(mvmapPath)) {
                real17 = SymbolTable.parse(Files.readAllBytes(mvmapPath));
            } else {
                Path repoRoot = BloodMvmapDump.findRepoRoot();
                Path bloodExe = BloodMvmapDump.findBloodExecutable(repoRoot);
                if (repoRoot != null && bloodExe != null) {
                    byte[] rawMvmap = BloodMvmapDump.dump("1.7.10", repoRoot, bloodExe);
                    real17 = SymbolTable.parse(rawMvmap);
                    System.out.println("[MinecraftAdapter17Test] dumped real 1.7.10.mvmap via temp Blood dumper: "
                        + rawMvmap.length + " B (temp dir deleted)");
                } else if (requireReal) {
                    throw new AssertionError("Required 1.7.10.mvmap not found (set --mvmap or MARROW_MVMAP_1710; repoRoot="
                        + repoRoot + ", blood=" + bloodExe + ")");
                } else {
                    System.out.println("[MinecraftAdapter17Test] note: 1.7.10.mvmap not supplied; skipping real mvmap counts");
                }
            }
            if (real17 != null) {
                checkEq(HostAbi.MC_1_7_10, real17.mcCode(), "real mvmap mc_code");
                check(real17.classCount() >= 93, "real mvmap classCount >= 93: " + real17.classCount());
                check(real17.fieldCount() >= 143, "real mvmap fieldCount >= 143: " + real17.fieldCount());
                check(real17.methodCount() >= 215, "real mvmap methodCount >= 215: " + real17.methodCount());
            }

            if (real17 != null) {
                testPatchPlanResolution(real17, tmpRoot);
                if (mcJar != null && Files.isRegularFile(mcJar)) {
                    testRealJarPatchingAndVerify(real17, mcJar, libsDir);
                } else if (requireReal) {
                    throw new AssertionError("Required minecraft-1.7.10-client.jar not found (set --mc-jar or MARROW_MC_1710_JAR)");
                } else {
                    System.out.println("[MinecraftAdapter17Test] note: 1.7.10 jar not found; skipping real jar verify");
                }
            }

            testExecutableMajor50FramelessAndFramed();
            testAdapterInitAndNoPollControlOnFrameBegin(tmpRoot);
            testDpiAndSingleSampleWheelAndEvChar(tmpRoot);
            testWorldIdMapAndAtomicPersistence(tmpRoot);
            testPlayerInvSync42SlotsAndComponents(tmpRoot);
            testWorldEventGate(tmpRoot);
            testMrcpV2Recipes(tmpRoot);
            testTexturesAndCameraOverrideAndCommands(tmpRoot);
            testJeiTransferUtilityAndVesselUnload(tmpRoot);
            testCloudsF1LatchAndHideGuiRetry(tmpRoot);
            testJeiDefaultsSenderDeferralAndServerRef(tmpRoot);
            testVesselReadersRenderDistAndCleanup(tmpRoot);
            testCommandExecAndEffectSync(tmpRoot);
            testFogSkyEffectsAndBlockInteractDefId(tmpRoot);
            testCommandVetoCombatPayloadsUseOnAndPotionBounds(tmpRoot);
            testVesselWireupHeldMetaMmdl2AndCommittedBreak(tmpRoot);
            testHostWorldActionsRoutingAndKeybinds17(tmpRoot);
            testVanillaAtlasIconBinding17(tmpRoot);
            testSameSaveServerReplacementClearsInternsAndTracked17(tmpRoot);
            testTryHarvestBlockDropSuppressionAndBeforeWorldLoad17(tmpRoot);
            testScreenClosePausePortStoreAndEscape17(tmpRoot);

            System.out.println("[MinecraftAdapter17Test] ALL PASS (" + checks + " checks, java="
                + System.getProperty("java.version") + ")");
        } finally {
            HostSuite.deleteTree(tmpRoot);
        }
    }

    private static void testPatchPlanResolution(SymbolTable real17, Path tmp) throws IOException {
        HostDiagRing diag = new HostDiagRing();
        Mc17PatchPlan clientPlan = Mc17PatchPlan.resolve(real17, false, false, diag);
        clientPlan.assertRequiredResolved();
        check(clientPlan.isComplete(), "client plan complete");
        checkEq(0, clientPlan.requiredUnresolved().size(), "0 required unresolved");
        check(clientPlan.totalResolvedHooks() >= 24, "client plan resolved >= 24 hooks: " + clientPlan.totalResolvedHooks());
        checkEq(16, clientPlan.resolvedClasses().size(), "all 16 tracked classes resolved");
        check(clientPlan.targetRuntimeClasses().size() >= 11,
            "runtime target classes >= 11 in builtin 1.7.10: " + clientPlan.targetRuntimeClasses().size());

        Mc17PatchPlan headlessPlan = Mc17PatchPlan.resolve(real17, true, false, new HostDiagRing());
        headlessPlan.assertRequiredResolved();
        checkEq(clientPlan.totalResolvedHooks() + 1, headlessPlan.totalResolvedHooks(), "headless adds Display.create hook");

        Mc17PatchPlan serverPlan = Mc17PatchPlan.resolve(real17, false, true, new HostDiagRing());
        serverPlan.assertRequiredResolved();
        String mcCls = real17.findClass(Mc17PatchPlan.MC_MINECRAFT);
        String erCls = real17.findClass(Mc17PatchPlan.MC_ENTITY_RENDERER);
        String guiCls = real17.findClass(Mc17PatchPlan.MC_GUI_INGAME);
        check(!serverPlan.targetsClass(mcCls), "dedicated server excludes Minecraft");
        check(!serverPlan.targetsClass(erCls), "dedicated server excludes EntityRenderer");
        check(!serverPlan.targetsClass(guiCls), "dedicated server excludes GuiIngame");
        check(serverPlan.targetsClass(Mc17PatchPlan.MC_MINECRAFT_SERVER), "dedicated server targets MinecraftServer");

        // Reject non-1.7.10 SymbolTable.
        final SymbolTable wrong = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_21_1, Collections.<MvEntry>emptyList()));
        expectThrows(IllegalArgumentException.class, "reject MC_1_21_1", new ThrowingRunnable() {
            @Override public void run() { Mc17PatchPlan.resolve(wrong, false, false); }
        });

        // Optional hooks activate when supplied via an overlay MVMAP.
        List<MvEntry> optEntries = new ArrayList<MvEntry>();
        addClass(optEntries, Mc17PatchPlan.MC_RENDER_GLOBAL, real17.findClass(Mc17PatchPlan.MC_RENDER_GLOBAL));
        addClass(optEntries, Mc17PatchPlan.MC_CHUNK_PROVIDER_SERVER, real17.findClass(Mc17PatchPlan.MC_CHUNK_PROVIDER_SERVER));
        addClass(optEntries, Mc17PatchPlan.MC_NET_HANDLER_PLAY_SERVER, real17.findClass(Mc17PatchPlan.MC_NET_HANDLER_PLAY_SERVER));
        addClass(optEntries, Mc17PatchPlan.MC_GUI_SCREEN, real17.findClass(Mc17PatchPlan.MC_GUI_SCREEN));
        addMethod(optEntries, Mc17PatchPlan.MC_RENDER_GLOBAL, "sortAndRender",
            "(Lnet/minecraft/entity/EntityLivingBase;ID)I", "a", "(Lsv;ID)I");
        addMethod(optEntries, Mc17PatchPlan.MC_RENDER_GLOBAL, "updateRenderers",
            "(Lnet/minecraft/entity/EntityLivingBase;Z)Z", "a", "(Lsv;Z)Z");
        addMethod(optEntries, Mc17PatchPlan.MC_CHUNK_PROVIDER_SERVER, "populate",
            "(Lnet/minecraft/world/chunk/IChunkProvider;II)V", "a", "(Lapu;II)V");
        addMethod(optEntries, Mc17PatchPlan.MC_GUI_SCREEN, "handleKeyboardInput", "()V", "l", "()V");
        SymbolTable optTable = SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_7_10, optEntries));
        Mc17PatchPlan optPlan = Mc17PatchPlan.resolve(optTable, false, false, new HostDiagRing());
        checkEq(6, optPlan.totalResolvedHooks(), "6 optional overlay hooks resolved (incl. sortAndRender gbuffer head/tail)");
        checkEq(8, optPlan.optionalUnresolved().size(), "8 optional hooks still unresolved (packet + renderSky/renderClouds gbuffer + cloud veto + drawHoveringText tooltip head/tail)");
        boolean optMissTtHead = false;
        boolean optMissTtTail = false;
        for (Mc17PatchPlan.HookSpec u : optPlan.optionalUnresolved()) {
            if ("guiScreen.drawHoveringText.tooltipHead".equals(u.id)) {
                optMissTtHead = true;
            } else if ("guiScreen.drawHoveringText.tooltipTail".equals(u.id)) {
                optMissTtTail = true;
            }
        }
        check(optMissTtHead && optMissTtTail, "minimal overlay leaves both drawHoveringText tooltip hooks unresolved");

        // Real builtin 1.7.10 MVMAP resolves all 6 optional G-buffer hooks plus renderClouds HEAD_VETO on RenderGlobal.
        int gbufferResolved17 = 0;
        for (Mc17PatchPlan.HookSpec s : clientPlan.allSpecs()) {
            if (s.id.startsWith("rg.") && s.id.contains(".gbuffer") && s.isResolved()) {
                gbufferResolved17++;
            }
        }
        checkEq(6, gbufferResolved17, "client plan resolves all 6 RenderGlobal gbuffer hooks");
        int skipIdx17 = -1;
        int cloudGbHeadIdx17 = -1;
        List<Mc17PatchPlan.HookSpec> specs17 = clientPlan.allSpecs();
        for (int i = 0; i < specs17.size(); i++) {
            Mc17PatchPlan.HookSpec s = specs17.get(i);
            if ("rg.renderClouds.skipVanilla".equals(s.id) && s.isResolved()
                && s.methodHook.point == ClassFilePatcherV2.Point.HEAD_VETO) {
                skipIdx17 = i;
            } else if ("rg.renderClouds.gbufferHead".equals(s.id) && s.isResolved()) {
                cloudGbHeadIdx17 = i;
            }
        }
        check(skipIdx17 >= 0 && cloudGbHeadIdx17 > skipIdx17,
            "1.7.10 rg.renderClouds.skipVanilla HEAD_VETO ordered strictly before rg.renderClouds.gbufferHead");
        check(!serverPlan.targetsClass(real17.findClass(Mc17PatchPlan.MC_RENDER_GLOBAL)),
            "dedicated server excludes RenderGlobal gbuffer hooks");

        // Real builtin 1.7.10 MVMAP resolves optional GuiScreen.drawHoveringText tooltip HEAD/TAIL hooks.
        int ttHeadIdx17 = -1;
        int ttTailIdx17 = -1;
        for (int i = 0; i < specs17.size(); i++) {
            Mc17PatchPlan.HookSpec s = specs17.get(i);
            if ("guiScreen.drawHoveringText.tooltipHead".equals(s.id) && s.isResolved()
                && s.methodHook.point == ClassFilePatcherV2.Point.HEAD
                && "onTooltip17Head".equals(s.methodHook.targetName)
                && "(Ljava/lang/Object;)V".equals(s.methodHook.targetDesc)) {
                ttHeadIdx17 = i;
            } else if ("guiScreen.drawHoveringText.tooltipTail".equals(s.id) && s.isResolved()
                && s.methodHook.point == ClassFilePatcherV2.Point.TAIL
                && "onTooltip17Tail".equals(s.methodHook.targetName)
                && "(Ljava/lang/Object;)V".equals(s.methodHook.targetDesc)) {
                ttTailIdx17 = i;
            }
        }
        check(ttHeadIdx17 >= 0 && ttTailIdx17 > ttHeadIdx17,
            "1.7.10 client plan resolves GuiScreen.drawHoveringText tooltip HEAD before TAIL");
        check(!serverPlan.targetsClass(real17.findClass(Mc17PatchPlan.MC_GUI_SCREEN)),
            "dedicated server excludes GuiScreen tooltip hooks");

        // PlanTransformer uses TransformCache and ignores java/ classes.
        TransformCache cache = new TransformCache(
            tmp.resolve("tcache"), Blake3.hash(new byte[] { 1 }), optTable.imageHash(), diag);
        Mc17PatchPlan.PlanTransformer tr = clientPlan.createTransformer(cache);
        check(tr.transform(null, "java/lang/String", null, null, new byte[] { 1 }) == null, "ignores java/");
        check(tr.transform(null, "unmapped/Foo", null, null, new byte[] { 1 }) == null, "ignores non-target");
    }

    private static void testRealJarPatchingAndVerify(SymbolTable real17, Path mcJar, Path libsDir) throws Exception {
        HostDiagRing diag = new HostDiagRing();
        Mc17PatchPlan plan = Mc17PatchPlan.resolve(real17, false, false, diag);
        Mc17PatchPlan headlessPlan = Mc17PatchPlan.resolve(real17, true, false, diag);
        plan.assertRequiredResolved();
        headlessPlan.assertRequiredResolved();

        List<Path> jarPaths = new ArrayList<Path>();
        jarPaths.add(mcJar);
        if (libsDir != null && Files.isDirectory(libsDir)) {
            for (int i = 0; i < MC_1710_LIBS.length; i++) {
                Path p = libsDir.resolve(MC_1710_LIBS[i]);
                if (Files.isRegularFile(p)) {
                    jarPaths.add(p);
                }
            }
        }
        JarVerifier verifier = JarVerifier.tryCreate(jarPaths);

        Map<String, byte[]> patchedFramedMap = new LinkedHashMap<String, byte[]>();
        try (JarFile jf = new JarFile(mcJar.toFile())) {
            Set<String> targets = plan.targetRuntimeClasses();
            int framedVerified = 0;
            int framedSkippedInference = 0;
            int framelessVerified = 0;

            for (String runtimeCls : targets) {
                byte[] orig = readJarEntry(jf, runtimeCls + ".class");
                check(orig != null, "found " + runtimeCls + ".class in 1.7.10 jar");
                if (orig == null) {
                    continue;
                }
                checkEq(50, u16(orig, 6), runtimeCls + " original major == 50");

                // 1. Framed (original major 50 with StackMapTable intact).
                byte[] patched = plan.patchClass(runtimeCls, orig);
                check(patched != null && patched.length > orig.length, "patched " + runtimeCls);
                checkEq(50, u16(patched, 6), runtimeCls + " patched major == 50");
                check(containsAscii(patched, Mc17PatchPlan.BRIDGE_CLASS), runtimeCls + " references MarrowBridge");
                if (runtimeCls.equals(real17.findClass(Mc17PatchPlan.MC_GUI_SCREEN))) {
                    check(containsAscii(patched, "onTooltip17Head"), "GuiScreen calls onTooltip17Head");
                    check(containsAscii(patched, "onTooltip17Tail"), "GuiScreen calls onTooltip17Tail");
                }
                if (runtimeCls.equals(real17.findClass(Mc17PatchPlan.MC_ITEM_IN_WORLD_MANAGER))) {
                    check(containsAscii(patched, "onTryHarvestBlock17Head"), "ItemInWorldManager calls onTryHarvestBlock17Head");
                    check(containsAscii(patched, "onTryHarvestBlock17Tail"), "ItemInWorldManager calls onTryHarvestBlock17Tail");
                }
                if (runtimeCls.equals(real17.findClass(Mc17PatchPlan.MC_BLOCK))) {
                    check(containsAscii(patched, "shouldSuppressBlockDrops17"), "Block calls shouldSuppressBlockDrops17");
                }
                patchedFramedMap.put(runtimeCls.replace('/', '.'), patched);

                if (verifier != null) {
                    if (verifier.verifyStrict(patched, orig, runtimeCls + " framed v50")) {
                        byte[] v51 = patched.clone();
                        v51[6] = 0;
                        v51[7] = 51;
                        verifier.verifyStrict(v51, runtimeCls + " framed strict v51");
                        framedVerified++;
                    } else {
                        framedSkippedInference++;
                    }
                }

                // 2. Frameless major 50 (all StackMapTable attributes stripped before patching).
                byte[] framelessOrig = stripStackMapTables(orig);
                checkEq(50, u16(framelessOrig, 6), runtimeCls + " frameless orig major == 50");
                checkEq(0, countStackMapTables(framelessOrig), runtimeCls + " stripped has 0 StackMapTables");
                byte[] framelessPatched = plan.patchClass(runtimeCls, framelessOrig);
                check(framelessPatched != null && framelessPatched.length > framelessOrig.length,
                    "patched frameless " + runtimeCls);
                checkEq(50, u16(framelessPatched, 6), runtimeCls + " frameless patched major == 50");
                checkEq(0, countStackMapTables(framelessPatched),
                    runtimeCls + " frameless major 50 stays frameless (no partial SMT)");
                framelessVerified++;
            }

            // Headless Minecraft variant (adds Display.create beforeInvoke hook).
            String mcRuntime = real17.findClass(Mc17PatchPlan.MC_MINECRAFT);
            byte[] mcOrig = readJarEntry(jf, mcRuntime + ".class");
            byte[] mcHeadless = headlessPlan.patchClass(mcRuntime, mcOrig);
            check(mcHeadless != null, "patched headless Minecraft");
            check(containsAscii(mcHeadless, "onBeforeDisplayCreate"), "headless Minecraft calls onBeforeDisplayCreate");
            if (verifier != null) {
                if (verifier.verifyStrict(mcHeadless, mcOrig, "Minecraft headless v50")) {
                    byte[] mcV51 = mcHeadless.clone();
                    mcV51[6] = 0;
                    mcV51[7] = 51;
                    verifier.verifyStrict(mcV51, "Minecraft headless strict v51");
                }
            }

            // Optional overlay classes verified against real 1.7.10 JAR (RenderGlobal, ChunkProviderServer, GuiScreen).
            List<MvEntry> ovEntries = new ArrayList<MvEntry>();
            addClass(ovEntries, Mc17PatchPlan.MC_RENDER_GLOBAL, real17.findClass(Mc17PatchPlan.MC_RENDER_GLOBAL));
            addClass(ovEntries, Mc17PatchPlan.MC_CHUNK_PROVIDER_SERVER, real17.findClass(Mc17PatchPlan.MC_CHUNK_PROVIDER_SERVER));
            addClass(ovEntries, Mc17PatchPlan.MC_GUI_SCREEN, real17.findClass(Mc17PatchPlan.MC_GUI_SCREEN));
            addMethod(ovEntries, Mc17PatchPlan.MC_RENDER_GLOBAL, "sortAndRender",
                "(Lnet/minecraft/entity/EntityLivingBase;ID)I", "a", "(Lsv;ID)I");
            addMethod(ovEntries, Mc17PatchPlan.MC_RENDER_GLOBAL, "renderSky", "(F)V", "a", "(F)V");
            addMethod(ovEntries, Mc17PatchPlan.MC_RENDER_GLOBAL, "renderClouds", "(F)V", "b", "(F)V");
            addMethod(ovEntries, Mc17PatchPlan.MC_CHUNK_PROVIDER_SERVER, "populate",
                "(Lnet/minecraft/world/chunk/IChunkProvider;II)V", "a", "(Lapu;II)V");
            addMethod(ovEntries, Mc17PatchPlan.MC_GUI_SCREEN, "handleKeyboardInput", "()V", "l", "()V");
            Mc17PatchPlan ovPlan = Mc17PatchPlan.resolve(SymbolTable.parse(SyntheticMvmap.encode(HostAbi.MC_1_7_10, ovEntries)), false, false);
            for (String ovCls : ovPlan.targetRuntimeClasses()) {
                byte[] orig = readJarEntry(jf, ovCls + ".class");
                byte[] patched = ovPlan.patchClass(ovCls, orig);
                check(patched != null, "patched optional " + ovCls);
                if (patched != null && ovCls.equals(real17.findClass(Mc17PatchPlan.MC_RENDER_GLOBAL))) {
                    check(containsAscii(patched, "onGbufferTerrainPass"), "RenderGlobal calls onGbufferTerrainPass");
                    check(containsAscii(patched, "onGbufferPhase"), "RenderGlobal calls onGbufferPhase");
                }
                if (verifier != null) {
                    verifier.verifyStrict(patched, orig, "optional " + ovCls + " v50");
                }
            }

            // Generated proxy subclasses verified against real 1.7.10 JAR hierarchy.
            byte[] pb = MinecraftAdapter17.generateProxyBlock17(real17);
            byte[] pi = MinecraftAdapter17.generateProxyItem17(real17);
            byte[] pbi = MinecraftAdapter17.generateProxyBlockItem17(real17);
            byte[] pcs = MinecraftAdapter17.generateCursorScreen17(real17);
            check(pb != null && pi != null && pbi != null && pcs != null, "all 4 proxy generators produced bytecode");
            if (verifier != null) {
                verifier.verifyStrict(pb, "MarrowProxyBlock17");
                verifier.verifyStrict(pi, "MarrowProxyItem17");
                verifier.verifyStrict(pbi, "MarrowProxyBlockItem17");
                verifier.verifyStrict(pcs, "MarrowCursorScreen17");
            }

            // HotSpot -Xverify:all class verification (works on both JRE 8 and JDK 25!).
            if (jarPaths.size() > 1) {
                int linkedFramed = 0;
                try (PatchedJarClassLoader cl = new PatchedJarClassLoader(
                    jarPaths, MinecraftAdapter17Test.class.getClassLoader(), patchedFramedMap)) {
                    for (String binName : patchedFramedMap.keySet()) {
                        try {
                            Class<?> loaded = cl.loadAndVerify(binName);
                            loaded.getDeclaredMethods();
                            loaded.getDeclaredFields();
                            linkedFramed++;
                        } catch (NoClassDefFoundError missingOptionalDep) {
                            // Some client classes reference optional Twitch/Realms jars not present in all installs.
                        }
                    }
                }
                checkEq(patchedFramedMap.size(), linkedFramed,
                    "HotSpot -Xverify:all linked all real patched framed classes");
                // Also verify ALL real frameless major-50 patched classes through HotSpot -Xverify:all!
                Map<String, byte[]> framelessMap = new LinkedHashMap<String, byte[]>();
                for (String runtimeCls : targets) {
                    byte[] orig = readJarEntry(jf, runtimeCls + ".class");
                    if (orig != null) {
                        framelessMap.put(runtimeCls.replace('/', '.'),
                            plan.patchClass(runtimeCls, stripStackMapTables(orig)));
                    }
                }
                int linkedFrameless = 0;
                try (PatchedJarClassLoader fcl = new PatchedJarClassLoader(
                    jarPaths, MinecraftAdapter17Test.class.getClassLoader(), framelessMap)) {
                    for (String binName : framelessMap.keySet()) {
                        try {
                            Class<?> lc = fcl.loadAndVerify(binName);
                            lc.getDeclaredMethods();
                            lc.getDeclaredFields();
                            linkedFrameless++;
                        } catch (NoClassDefFoundError missingOptionalDep) {
                            // Optional dep absent.
                        }
                    }
                }
                checkEq(framelessMap.size(), linkedFrameless,
                    "HotSpot -Xverify:all linked all real patched frameless major-50 classes");
                System.out.println("[MinecraftAdapter17Test] HotSpot -Xverify:all linked framed="
                    + linkedFramed + "/" + patchedFramedMap.size()
                    + " frameless=" + linkedFrameless + "/" + framelessMap.size());
            }

            System.out.println("[MinecraftAdapter17Test] real 1.7.10 jar verified: targets="
                + targets.size() + " framedStrict=" + framedVerified
                + " framedSkippedInference=" + framedSkippedInference
                + " frameless=" + framelessVerified
                + " libs=" + (jarPaths.size() - 1));
        } finally {
            if (verifier != null) {
                verifier.close();
            }
        }
    }

    private static void testExecutableMajor50FramelessAndFramed() throws Exception {
        FramelessSink.reset();
        // Build a major-50 class with a branched method + exception handler and NO StackMapTable.
        String cls = "com/marrow/hostcore/ExecMajor50Target";
        SimpleMajor50Builder b = new SimpleMajor50Builder(cls);
        String sink = "com/marrow/hostcore/MinecraftAdapter17Test$FramelessSink";
        // public static int compute(int x): if (x < 0) return -1; return x + 10; (no SMT)
        byte[] code = new byte[] {
            0x1A,                   // iload_0
            (byte) 0x9B, 0x00, 0x06,// iflt +6 -> pc 10
            0x1A,                   // iload_0
            0x10, 10,               // bipush 10
            0x60,                   // iadd
            (byte) 0xAC,            // ireturn
            0x02,                   // iconst_m1 (unreachable? wait: pc 9! fix offset below)
            (byte) 0xAC
        };
        // pc 0:1A, 1:9B, 2:00, 3:08 (1+8=9), 4:1A, 5:10, 6:0A, 7:60, 8:AC, 9:02, 10:AC
        code[3] = 0x08;
        b.addMethod(0x0009, "compute", "(I)I", 2, 1, code);
        byte[] orig = b.build();
        checkEq(50, u16(orig, 6), "ExecMajor50Target major == 50");
        checkEq(0, countStackMapTables(orig), "ExecMajor50Target frameless");

        List<MethodHook> hooks = Arrays.asList(
            MethodHook.head("compute", "(I)I", sink, "onHead", "()V"),
            MethodHook.headVeto("compute", "(I)I", sink, "onVeto", "()Z", true),
            MethodHook.tail("compute", "(I)I", sink, "onTail", "()V")
        );
        byte[] patched = ClassFilePatcherV2.patch(orig, hooks);
        check(patched != null, "ExecMajor50Target patched");
        checkEq(0, countStackMapTables(patched), "ExecMajor50Target remains frameless after HEAD_VETO");

        Class<?> loaded = defineIsolated(cls.replace('/', '.'), patched);
        Method m = loaded.getMethod("compute", int.class);
        checkEq(15, ((Integer) m.invoke(null, Integer.valueOf(5))).intValue(), "frameless compute(5)==15");
        checkEq(-1, ((Integer) m.invoke(null, Integer.valueOf(-3))).intValue(), "frameless compute(-3)==-1");
        FramelessSink.veto = true;
        checkEq(1, ((Integer) m.invoke(null, Integer.valueOf(5))).intValue(), "frameless veto returns 1");
        checkEq(3, FramelessSink.headCount.get(), "head hook ran 3 times");
        checkEq(2, FramelessSink.tailCount.get(), "tail hook ran 2 times (skipped on veto)");

        // Negative verification sanity check: malformed major-50 bytecode triggers VerifyError under -Xverify:all.
        SimpleMajor50Builder bad = new SimpleMajor50Builder("com/marrow/hostcore/BadMajor50Target");
        bad.addMethod(0x0009, "broken", "()I", 1, 0, new byte[] { 0x01, (byte) 0xAC }); // aconst_null; ireturn
        final byte[] badBytes = bad.build();
        expectThrows(VerifyError.class, "HotSpot -Xverify:all rejects bad major-50 class", new ThrowingRunnable() {
            @Override
            public void run() throws Exception {
                Class<?> c = defineIsolated("com.marrow.hostcore.BadMajor50Target", badBytes);
                c.getDeclaredMethods();
            }
        });
    }

    // -----------------------------------------------------------------------
    // Adapter 1.7.10 audit bug-fix tests (fake obfuscated classes + SymbolTable)
    // -----------------------------------------------------------------------

    private static void testAdapterInitAndNoPollControlOnFrameBegin(Path tmp) {
        SymbolTable sym = buildFake17Symbols();
        MockBackend backend = new MockBackend();
        backend.hooksMask = HostAbi.HOOK_FRAME_BEGIN | HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_HUD_2D;
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("g_init"), HostAbi.MC_1_7_10, true, true, false);
        rt.loadMappings(sym.imageHash() != null ? buildFake17MvmapBytes() : null);
        MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
        FakeLwjgl2 lwjgl = new FakeLwjgl2();
        ad.setLwjgl2Backend(lwjgl);
        ad.install();
        try {
            FakeMc mc = new FakeMc();
            mc.u.w = true;
            ad.onInit(mc, HostAbi.MC_1_7_10);
            check(rt.isInitialized(), "runtime initialized on onInit");
            checkEq(0L, backend.lastGlLoader, "gl_loader == 0L");
            checkEq(HostAbi.MC_1_7_10, rt.hostFrame().getInt(HostAbi.HF_MC_VERSION_ID), "HF_MC_VERSION_ID == 10710");
            check((rt.hostFrame().getInt(HostAbi.HF_HOST_FLAGS) & HostAbi.HOST_FLAG_CORE_GL) == 0,
                "HOST_FLAG_CORE_GL clear on 1.7.10");
            check(!mc.u.w, "pauseOnLostFocus disabled in agent mode");

            // Headless off-screen positioning.
            ad.onBeforeDisplayCreate();
            checkEq(-10000, lwjgl.locX, "headless Display.setLocation x");
            checkEq(-10000, lwjgl.locY, "headless Display.setLocation y");

            // Pre-HUD onTick polls control so headless startup responds before first HUD draw.
            backend.pollControlCalls.set(0);
            ad.onTick(mc, HostAbi.MC_1_7_10);
            checkEq(1, backend.pollControlCalls.get(), "1 pre-HUD pollControl call inside onTick");

            // NO pollControl inside onFrameBegin/onHud/onFrameEnd even when agentEnabled == true!
            for (int i = 0; i < 10; i++) {
                ad.onFrameBegin(mc);
                ad.onHud(mc, 0.5f, HostAbi.MC_1_7_10);
                ad.onFrameEnd(mc);
            }
            checkEq(1, backend.pollControlCalls.get(), "0 pollControl calls inside onFrameBegin/onHud/onFrameEnd");

            // Once onHud has run on 1.7.10 client, onTick must NOT steal GET /screenshot off FBO 0.
            ad.onTick(mc, HostAbi.MC_1_7_10);
            checkEq(1, backend.pollControlCalls.get(), "0 post-HUD pollControl calls inside onTick on 1.7.10");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }

    private static void testDpiAndSingleSampleWheelAndEvChar(Path tmp) {
        MockBackend backend = new MockBackend();
        backend.hooksMask = HostAbi.HOOK_FRAME_BEGIN | HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_HUD_2D | HostAbi.HOOK_INPUT;
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("g_dpi"), HostAbi.MC_1_7_10, false, false, false);
        rt.loadMappings(buildFake17MvmapBytes());
        MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
        FakeLwjgl2 lwjgl = new FakeLwjgl2();
        lwjgl.pixelScale = 2.0f;
        ad.setLwjgl2Backend(lwjgl);
        ad.install();
        try {
            FakeMc mc = new FakeMc();
            mc.d = 1280;
            mc.e = 720;
            mc.u.aI = 3; // guiScale = 3
            ad.onInit(mc, HostAbi.MC_1_7_10);

            // Physical-pixel DPI (fixes ScaledResolution double-division HJ-14).
            checkEq(2560, rt.hostFrame().getInt(HostAbi.HF_FB_WIDTH), "HF_FB_WIDTH = 1280*2");
            checkEq(1440, rt.hostFrame().getInt(HostAbi.HF_FB_HEIGHT), "HF_FB_HEIGHT = 720*2");
            checkEq(2560, rt.hostFrame().getInt(HostAbi.HF_WIN_WIDTH), "HF_WIN_WIDTH == HF_FB_WIDTH (no double-div)");
            checkEq(1440, rt.hostFrame().getInt(HostAbi.HF_WIN_HEIGHT), "HF_WIN_HEIGHT == HF_FB_HEIGHT (no double-div)");
            checkEq(Float.floatToIntBits(3.0f), Float.floatToIntBits(rt.hostFrame().getFloat(HostAbi.HF_GUI_SCALE)),
                "HF_GUI_SCALE == 3.0f");

            // Frame 1: mouse bottom-up (640, 180) + wheel +240 sampled ONCE despite onTick + onHud + pollInput.
            ad.onFrameBegin(mc);
            lwjgl.mouseX = 640;
            lwjgl.mouseY = 180;
            lwjgl.pendingWheel = 240;
            lwjgl.dwheelCalls = 0;
            ad.onTick(mc, HostAbi.MC_1_7_10);
            ad.onHud(mc, 0.25f, HostAbi.MC_1_7_10);
            ad.pollInput();
            checkEq(1, lwjgl.dwheelCalls, "Mouse.getDWheel called at most once per frame");
            checkEq(Float.floatToIntBits(0.0f), Float.floatToIntBits(rt.hostFrame().getFloat(HostAbi.HF_SCROLL_DY)),
                "HF_SCROLL_DY stays 0 (EV_SCROLL-only transport)");
            InputDpiNormalizer.MousePos expectedMouse =
                InputDpiNormalizer.normalizeLwjgl2Mouse(640, 180, rt.inputNormalizer().getCurrentViewport());
            checkEq(Float.floatToIntBits(expectedMouse.x),
                Float.floatToIntBits(rt.hostFrame().getFloat(HostAbi.HF_MOUSE_X)), "mouse X physical");
            checkEq(Float.floatToIntBits(expectedMouse.y),
                Float.floatToIntBits(rt.hostFrame().getFloat(HostAbi.HF_MOUSE_Y)), "mouse Y physical top-down");

            List<int[]> evs = drainEvents(rt.rings().clientEvent);
            List<int[]> scrolls = filterEvents(evs, HostAbi.EV_SCROLL);
            checkEq(1, scrolls.size(), "exactly 1 EV_SCROLL emitted in frame 1");
            checkEq(Float.floatToIntBits(2.0f), scrolls.get(0)[3], "EV_SCROLL dy == 240/120 == 2.0f");

            // Frame 2: reset wheel latch; -120 -> -1.0f.
            ad.onFrameBegin(mc);
            lwjgl.pendingWheel = -120;
            lwjgl.dwheelCalls = 0;
            ad.pollInput();
            checkEq(1, lwjgl.dwheelCalls, "wheel sampled once on frame 2");
            List<int[]> scrolls2 = filterEvents(drainEvents(rt.rings().clientEvent), HostAbi.EV_SCROLL);
            checkEq(1, scrolls2.size(), "1 EV_SCROLL on frame 2");
            checkEq(Float.floatToIntBits(-1.0f), scrolls2.get(0)[3], "EV_SCROLL dy == -1.0f");

            // EV_CHAR via Keyboard.getEventCharacter() with dedup, modifier mask, control reject, surrogate pair.
            lwjgl.keysDown[0x2A] = true; // LSHIFT
            ad.pollInput();
            drainEvents(rt.rings().clientEvent);

            lwjgl.evState = true;
            lwjgl.evKey = 0x1E;
            lwjgl.evChar = 'A';
            lwjgl.evNanos = 1001L;
            check(ad.sampleKeyboardEventChar(), "first 'A' accepted");
            check(!ad.sampleKeyboardEventChar(), "duplicate 'A' same nanos deduplicated");

            // Control char and release rejected.
            lwjgl.evChar = '\n';
            lwjgl.evNanos = 1002L;
            check(!ad.sampleKeyboardEventChar(), "control char rejected");
            lwjgl.evChar = 'B';
            lwjgl.evState = false;
            lwjgl.evNanos = 1003L;
            check(!ad.sampleKeyboardEventChar(), "key release rejected");

            // Surrogate pair (U+1F600).
            check(!ad.onKeyChar('\uD83D', true, InputDpiNormalizer.MOD_NONE), "high surrogate waits");
            check(ad.onKeyChar('\uDE00', true, InputDpiNormalizer.MOD_NONE), "low surrogate emits pair");

            List<int[]> chars = filterEvents(drainEvents(rt.rings().clientEvent), HostAbi.EV_CHAR);
            checkEq(2, chars.size(), "2 EV_CHAR emitted ('A' and U+1F600)");
            checkEq(InputDpiNormalizer.MOD_SHIFT, chars.get(0)[1], "'A' has MOD_SHIFT");
            checkEq('A', chars.get(0)[2], "'A' codepoint");
            checkEq(0x1F600, chars.get(1)[2], "surrogate pair codepoint U+1F600");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }

    private static void testWorldIdMapAndAtomicPersistence(Path tmp) throws IOException {
        FakeBlock.reset();
        FakeBlock air = new FakeBlock("minecraft:air", 0);
        FakeBlock modFurnace = new FakeBlock("mymod:furnace", 0);
        FakeBlock.c.a(0, "minecraft:air", air);
        FakeBlock.c.a(176, "mymod:furnace", modFurnace);

        Path worldDir = tmp.resolve("world1");
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("g_wim"), HostAbi.MC_1_7_10, true, false, true);
        rt.loadMappings(buildFake17MvmapBytes());
        MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
        ad.bindClassLoader(MinecraftAdapter17Test.class.getClassLoader());
        ad.install();
        try {
            ad.registerBlockBinding(0, "mymod:furnace", 176, modFurnace);

            // Wire defId=1 (rawDefId=0) resolves to modFurnace via defToBlockObj, while wire defId=0 is reserved for air!
            Object resolved = ad.resolveBlockForPlacement(1, null, MinecraftAdapter17Test.class.getClassLoader());
            check(resolved == modFurnace, "wire defId=1 (rawDefId=0) resolves to modFurnace, not air");

            // Unbound wire defId=99 is rejected (never passed directly to Block.getObjectById(99)).
            Object missing = ad.resolveBlockForPlacement(99, null, MinecraftAdapter17Test.class.getClassLoader());
            check(missing == null, "unbound defId=99 returns null");
            checkEq(1, ad.blockedUnboundPlacements, "blockedUnboundPlacements incremented");
            check(hasDiag(rt.diagnostics(), "MC17_UNBOUND_BLOCK_DEF"), "MC17_UNBOUND_BLOCK_DEF logged");

            // Explicit string block name resolves vanilla block.
            Object resolvedAir = ad.resolveBlockForPlacement(0, "minecraft:air", MinecraftAdapter17Test.class.getClassLoader());
            check(resolvedAir == air, "explicit name resolves minecraft:air");

            // v2 CMD_SET_BLOCK (20 B) places modFurnace via wire defId=1, and clears to air via wire defId=0.
            FakeServer srv = new FakeServer(worldDir.toFile());
            ad.onServerTick(srv);
            byte[] setPayload = new byte[20];
            Xxh64.putLe32(setPayload, 0, 0);
            Xxh64.putLe32(setPayload, 4, 10);
            Xxh64.putLe32(setPayload, 8, 64);
            Xxh64.putLe32(setPayload, 12, -5);
            Xxh64.putLe32(setPayload, 16, 1); // wire defId = 1 -> rawDefId = 0 -> modFurnace
            byte[] cmdRec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, setPayload, 0, setPayload.length);
            check(rt.rings().serverCmd.tryPush(cmdRec), "push CMD_SET_BLOCK");
            rt.drainServerCommands();
            check(srv.overworld.lastSetBlock == modFurnace, "CMD_SET_BLOCK placed modFurnace (not air)");

            byte[] airPayload = new byte[20];
            Xxh64.putLe32(airPayload, 0, 0);
            Xxh64.putLe32(airPayload, 4, 10);
            Xxh64.putLe32(airPayload, 8, 64);
            Xxh64.putLe32(airPayload, 12, -5);
            Xxh64.putLe32(airPayload, 16, 0); // wire defId = 0 -> air removal
            byte[] airCmd = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_BLOCK, 0, airPayload, 0, airPayload.length);
            check(rt.rings().serverCmd.tryPush(airCmd), "push CMD_SET_BLOCK air");
            rt.drainServerCommands();
            check(srv.overworld.lastSetBlock == air, "CMD_SET_BLOCK wire defId=0 clears to air");
            checkEq(10, srv.overworld.lastX, "CMD_SET_BLOCK x");
            checkEq(64, srv.overworld.lastY, "CMD_SET_BLOCK y");
            checkEq(-5, srv.overworld.lastZ, "CMD_SET_BLOCK z");

            // Atomic persistence to <world>/data/marrow/registry_remap.msav.
            ad.handleWorldSave(srv, worldDir);
            Path remap = worldDir.resolve("data").resolve("marrow").resolve(WorldIdMap17.REMAP_FILE_NAME);
            check(Files.isRegularFile(remap), "registry_remap.msav created");
            check(!Files.exists(remap.resolveSibling(WorldIdMap17.REMAP_FILE_NAME + ".tmp")), "no leftover .tmp");

            // Reload into a fresh runtime and verify ID 176 preserved and defToBlockObj rebound.
            HostCoreRuntime rt2 = new HostCoreRuntime(new MockBackend(), tmp.resolve("g_wim2"), HostAbi.MC_1_7_10, true, false, true);
            rt2.loadMappings(buildFake17MvmapBytes());
            MinecraftAdapter17 ad2 = new MinecraftAdapter17(rt2);
            ad2.bindClassLoader(MinecraftAdapter17Test.class.getClassLoader());
            ad2.registerBlockBinding(0, "mymod:furnace", 176, modFurnace);
            ad2.handleWorldLoad(srv, worldDir);
            checkEq(176, rt2.worldIdMap17().blockId("mymod:furnace"), "reloaded mymod:furnace preserves ID 176");
            check(rt2.worldIdMap17().getBlockObj(0) == modFurnace, "reloaded defToBlockObj preserves modFurnace");
            rt2.shutdown();
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }

    private static void testPlayerInvSync42SlotsAndComponents(Path tmp) {
        FakeItem.reset();
        FakeItem sword = new FakeItem();
        FakeItem helm = new FakeItem();
        FakeItem apple = new FakeItem();
        FakeItem.e.a(276, "minecraft:diamond_sword", sword);
        FakeItem.e.a(310, "minecraft:diamond_helmet", helm);
        FakeItem.e.a(260, "minecraft:apple", apple);

        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("g_inv"), HostAbi.MC_1_7_10, true, false, true);
        rt.loadMappings(buildFake17MvmapBytes());
        MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
        ad.bindClassLoader(MinecraftAdapter17Test.class.getClassLoader());
        // Exercise default SymbolTable-resolved CompressedStreamTools NBT codec (no override).
        ad.install();
        try {
            FakeServer srv = new FakeServer(tmp.resolve("w_inv").toFile());
            FakePlayerMP p1 = new FakePlayerMP(101, "Alice", UUID.nameUUIDFromBytes("Alice".getBytes(StandardCharsets.UTF_8)), srv.overworld);
            FakePlayerMP p2 = new FakePlayerMP(202, "Bob", UUID.nameUUIDFromBytes("Bob".getBytes(StandardCharsets.UTF_8)), srv.overworld);

            byte[] nbtBytes = new byte[] { 10, 0, 0, 1, 2, 3 };
            FakeItemStack swordStack = new FakeItemStack(sword, 1, 17, new FakeNbt(nbtBytes));
            p1.bm.a[0] = swordStack;
            p1.bm.b[3] = new FakeItemStack(helm, 1, 0, null);
            p1.bm.g = new FakeItemStack(apple, 5, 0, null);
            p2.bm.a[2] = new FakeItemStack(apple, 12, 0, null);

            srv.cfg.e.add(p1);
            srv.cfg.e.add(p2);
            ad.setLocalPlayerEntityId(101L);

            ad.onServerTick(srv);
            PlayerInvSync pis = rt.playerInvSync();
            checkEq(2, pis.playerCount(), "both EntityPlayerMPs synced");
            checkEq(1, pis.getInvGen(101L), "p1 invGen == 1");
            checkEq(1, pis.getInvGen(202L), "p2 invGen == 1");

            // Check HF_PLAYER_INV_ADDR / GEN populated for local player.
            check(rt.hostFrame().getLong(HostAbi.HF_PLAYER_INV_ADDR) != 0L, "HF_PLAYER_INV_ADDR allocated");
            checkEq(1, rt.hostFrame().getInt(HostAbi.HF_PLAYER_INV_GEN), "HF_PLAYER_INV_GEN == 1");

            // Check 42-slot mapping (0 main, 39 armor[3], 40 empty offhand, 41 carried).
            MirrorStack ms0 = pis.getSlot(101L, 0);
            checkEq(Xxh64.hash("minecraft:diamond_sword"), ms0.itemHash(), "p1 slot 0 sword hash");
            checkEq(1, ms0.count(), "p1 slot 0 count");
            check(ms0.metaId() != ComponentInternBridge.META_ID_EMPTY, "damaged+NBT stack got non-zero metaId");
            check(pis.getSlot(101L, 40).isEmpty(), "slot 40 (offhand) always empty on 1.7.10");
            checkEq(Xxh64.hash("minecraft:diamond_helmet"), pis.getSlot(101L, 39).itemHash(), "p1 slot 39 helmet");
            checkEq(5, pis.getCarried(101L).count(), "p1 slot 41 carried count == 5");
            checkEq(12, pis.getSlot(202L, 2).count(), "p2 slot 2 apple count == 12");

            // Unchanged second tick does not bump invGen.
            ad.onServerTick(srv);
            checkEq(1, pis.getInvGen(101L), "p1 invGen unchanged on idle tick");

            // Validated CMD_SET_PLAYER_SLOT transfers sword with damage=17 + NBT to p2 slot 4.
            int metaId = ms0.metaId();
            byte[] setSlot = PlayerInvSync.encodeSetPlayerSlotCmd(4, 1, Xxh64.hash("minecraft:diamond_sword"), 202L, metaId);
            rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, setSlot, 0, setSlot.length));
            byte[] setCarried = PlayerInvSync.encodeSetCarriedCmd(3, 0, Xxh64.hash("minecraft:apple"), 202L);
            rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_CARRIED, 0, setCarried, 0, setCarried.length));
            rt.drainServerCommands();

            FakeItemStack given = p2.bm.a[4];
            check(given != null, "p2 slot 4 populated by CMD_SET_PLAYER_SLOT");
            check(given.e == sword, "p2 slot 4 item is diamond_sword");
            checkEq(17, given.f, "p2 slot 4 damage == 17 preserved");
            check(given.d != null && Arrays.equals(nbtBytes, given.d.data), "p2 slot 4 NBTTagCompound preserved");
            check(p2.bm.g != null && p2.bm.g.b == 3 && p2.bm.g.e == apple, "p2 carried set to 3 apples");
            check(p1.bm.a[4] == null, "p1 slot 4 untouched (player isolation)");

            // Removing p2 removes it on next tick.
            srv.cfg.e.remove(p2);
            ad.onServerTick(srv);
            checkEq(1, pis.playerCount(), "p2 removed after disconnect");
            check(!pis.hasPlayer(202L), "p2 no longer tracked");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }

    private static void testWorldEventGate(Path tmp) {
        MockBackend backend = new MockBackend();
        backend.hooksMask = HostAbi.HOOK_BLOCK_INTERACT | HostAbi.HOOK_BLOCK_BREAK | HostAbi.HOOK_BLOCK_PLACE;
        final AtomicInteger dispatchCount = new AtomicInteger();
        backend.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                dispatchCount.incrementAndGet();
                return hookBit == HostAbi.HOOK_BLOCK_INTERACT ? HostAbi.OUT_CANCEL_INTERACT : 0;
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("g_weg"), HostAbi.MC_1_7_10, true, false, true);
        rt.loadMappings(buildFake17MvmapBytes());
        rt.init(0L);
        MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
        ad.bindClassLoader(MinecraftAdapter17Test.class.getClassLoader());
        ad.install();
        try {
            FakeWorld clientWorld = new FakeWorld(0, true, tmp.toFile());
            FakeWorld serverWorld = new FakeWorld(0, false, tmp.toFile());
            FakePlayerMP player = new FakePlayerMP(7, "Eve", UUID.randomUUID(), serverWorld);

            // Client-side dropped.
            int rcClient = ad.onBlockInteract(player, clientWorld, null, 1, 2, 3, 1);
            checkEq(0, rcClient, "client-side interact dropped");
            checkEq(0, dispatchCount.get(), "0 dispatches for client-side");

            // Server-side fires once and vetoes.
            int rc1 = ad.onBlockInteract(player, serverWorld, null, 1, 2, 3, 1);
            check(WorldEventGate.isVetoed(rc1), "server-side interact vetoed");
            check(ad.lastInteractCancelled, "lastInteractCancelled true");
            checkEq(1, dispatchCount.get(), "1 dispatch on first interact");

            // Duplicate on same tick dropped.
            ad.onBlockInteract(player, serverWorld, null, 1, 2, 3, 1);
            checkEq(1, dispatchCount.get(), "duplicate interact on same tick dropped");

            // Nested passive onBlockBreak inside onPlayerBlockBreak dropped.
            dispatchCount.set(0);
            ad.onPlayerBlockBreak(player, serverWorld, 5, 6, 7, 12);
            ad.onBlockBreak(12, null, serverWorld, new int[] { 5, 6, 7 }, false, HostAbi.MC_1_7_10);
            ad.exitPlayerBlockBreak();
            checkEq(1, dispatchCount.get(), "passive break nested in player destroy dropped");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }

    private static void testMrcpV2Recipes(Path tmp) {
        FakeItem.reset();
        FakeCraftingManager.reset();
        FakeFurnaceRecipes.reset();
        FakeItem plank = new FakeItem();
        FakeItem stick = new FakeItem();
        FakeItem ironOre = new FakeItem();
        FakeItem ironIngot = new FakeItem();
        FakeItem.e.a(5, "minecraft:planks", plank);
        FakeItem.e.a(280, "minecraft:stick", stick);
        FakeItem.e.a(15, "minecraft:iron_ore", ironOre);
        FakeItem.e.a(265, "minecraft:iron_ingot", ironIngot);

        byte[] mrc2 = buildSampleMrcpV2(
            Xxh64.hash("minecraft:planks"),
            Xxh64.hash("minecraft:stick"),
            Xxh64.hash("minecraft:iron_ore"),
            Xxh64.hash("minecraft:iron_ingot"));

        MockBackend backend = new MockBackend();
        backend.clotSections.put(Long.valueOf(MinecraftAdapter17.SECT_RECIPE_GRAPH), mrc2);
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("g_mrcp"), HostAbi.MC_1_7_10, true, false, true);
        rt.loadMappings(buildFake17MvmapBytes());
        MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
        ad.bindClassLoader(MinecraftAdapter17Test.class.getClassLoader());
        ad.registerItemBinding(1, "minecraft:planks", 5, plank);
        ad.registerItemBinding(2, "minecraft:stick", 280, stick);
        ad.registerItemBinding(3, "minecraft:iron_ore", 15, ironOre);
        ad.registerItemBinding(4, "minecraft:iron_ingot", 265, ironIngot);
        try {
            RecipeLoadResult res = ad.registerMrcpRecipesFromClot();
            checkEq(4, res.totalRecipes, "4 recipes in MRC2");
            checkEq(1, res.shapedRegistered, "1 shaped recipe registered");
            checkEq(1, res.shapelessRegistered, "1 shapeless recipe registered");
            checkEq(1, res.smeltingRegistered, "1 smelting recipe registered");
            checkEq(1, res.skipped, "1 processing recipe skipped");
            checkEq(2, FakeCraftingManager.INSTANCE.b.size(), "CraftingManager holds 2 recipes");
            checkEq(1, FakeFurnaceRecipes.INSTANCE.smelts.size(), "FurnaceRecipes holds 1 smelting recipe");

            // Duplicate reload with identical BLAKE3 digest is a no-op.
            RecipeLoadResult dup = ad.registerMrcpRecipesFromClot();
            checkEq(0, dup.totalRegistered(), "duplicate MRC2 skipped by digest");
            checkEq(2, FakeCraftingManager.INSTANCE.b.size(), "CraftingManager count unchanged");

            // Tampered BLAKE3 digest rejected.
            final byte[] tampered = mrc2.clone();
            tampered[128] ^= 0x01;
            expectThrows(IllegalArgumentException.class, "tampered MRC2", new ThrowingRunnable() {
                @Override
                public void run() {
                    MinecraftAdapter17.registerMrcpRecipes(tampered, new MinecraftAdapter17.RecipeRegistrar17() {
                        @Override public boolean addShaped(int r, int w, int h, long[] c, long o, int n) { return true; }
                        @Override public boolean addShapeless(int r, long[] i, long o, int n) { return true; }
                        @Override public boolean addSmelting(int r, long i, long o, int n, float x) { return true; }
                    });
                }
            });
            // Bad magic rejected.
            final byte[] badMagic = mrc2.clone();
            badMagic[0] = 'X';
            expectThrows(IllegalArgumentException.class, "bad magic MRC2", new ThrowingRunnable() {
                @Override
                public void run() {
                    MinecraftAdapter17.registerMrcpRecipes(badMagic, new MinecraftAdapter17.RecipeRegistrar17() {
                        @Override public boolean addShaped(int r, int w, int h, long[] c, long o, int n) { return true; }
                        @Override public boolean addShapeless(int r, long[] i, long o, int n) { return true; }
                        @Override public boolean addSmelting(int r, long i, long o, int n, float x) { return true; }
                    });
                }
            });
        } finally {
            rt.shutdown();
        }
    }

    private static void testTexturesAndCameraOverrideAndCommands(Path tmp) {
        MockBackend backend = new MockBackend();
        backend.hooksMask = HostAbi.HOOK_FRAME_BEGIN | HostAbi.HOOK_WORLD_POST | HostAbi.HOOK_CLIENT_TICK;
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("g_tex"), HostAbi.MC_1_7_10, false, false, false);
        rt.loadMappings(buildFake17MvmapBytes());
        MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
        ad.setLwjgl2Backend(new FakeLwjgl2());
        ad.install();
        try {
            FakeMc mc = new FakeMc();
            mc.av.glId = 42;
            mc.p.T.glId = 99;
            mc.i.s = 10.0; mc.i.t = 70.0; mc.i.u = 20.0;
            mc.i.y = 45.0f; mc.i.z = -15.0f;
            ad.onInit(mc, HostAbi.MC_1_7_10);

            checkEq(42, rt.hostFrame().getInt(HostAbi.HF_TERRAIN_ATLAS_TEX), "HF_TERRAIN_ATLAS_TEX == 42");
            checkEq(99, rt.hostFrame().getInt(HostAbi.HF_LIGHTMAP_TEX_ID), "HF_LIGHTMAP_TEX_ID == 99");

            // Enable OUT_CAMERA_OVERRIDE -> view entity moves to freecam pose.
            OffHeapRegion frame = rt.hostFrame();
            frame.putInt(HostAbi.HF_OUT_FLAGS, HostAbi.OUT_CAMERA_OVERRIDE);
            frame.putInt(HostAbi.HF_OUT_FREECAM_ACTIVE, 1);
            frame.putFloat(HostAbi.HF_OUT_FOV_SCALE, 1.0f);
            frame.putDouble(HostAbi.HF_OUT_FREECAM_POS, 100.5);
            frame.putDouble(HostAbi.HF_OUT_FREECAM_POS + 8L, 120.25);
            frame.putDouble(HostAbi.HF_OUT_FREECAM_POS + 16L, -50.75);
            frame.putFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH, 180.0f);
            frame.putFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH + 4L, 30.0f);
            ad.onFrameBegin(mc);

            check(ad.isCameraOverrideApplied(), "OUT_CAMERA_OVERRIDE applied");
            checkEq(Double.doubleToLongBits(100.5), Double.doubleToLongBits(mc.i.s), "cam X overridden");
            checkEq(Double.doubleToLongBits(120.25), Double.doubleToLongBits(mc.i.t), "cam Y overridden");
            checkEq(Double.doubleToLongBits(-50.75), Double.doubleToLongBits(mc.i.u), "cam Z overridden");
            checkEq(Float.floatToIntBits(180.0f), Float.floatToIntBits(mc.i.y), "cam yaw overridden");
            checkEq(Float.floatToIntBits(30.0f), Float.floatToIntBits(mc.i.z), "cam pitch overridden");

            // Clear OUT_CAMERA_OVERRIDE -> original pose restored.
            frame.putInt(HostAbi.HF_OUT_FLAGS, 0);
            frame.putInt(HostAbi.HF_OUT_FREECAM_ACTIVE, 0);
            ad.onFrameBegin(mc);
            check(!ad.isCameraOverrideApplied(), "OUT_CAMERA_OVERRIDE cleared");
            checkEq(Double.doubleToLongBits(10.0), Double.doubleToLongBits(mc.i.s), "cam X restored");
            checkEq(Double.doubleToLongBits(70.0), Double.doubleToLongBits(mc.i.t), "cam Y restored");
            checkEq(Double.doubleToLongBits(20.0), Double.doubleToLongBits(mc.i.u), "cam Z restored");

            // Client CMD_SELECT_HOTBAR + CMD_OPEN_SCREEN.
            byte[] hb = new byte[4];
            Xxh64.putLe32(hb, 0, 6);
            rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SELECT_HOTBAR, 0, hb, 0, 4));
            byte[] scr = new byte[16];
            scr[2] = 7;
            rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_OPEN_SCREEN, 0, scr, 0, 16));
            rt.drainClientCommands();
            checkEq(6, mc.h.bm.c, "CMD_SELECT_HOTBAR set slot 6");
            checkEq(7, ad.activeScreenId(), "CMD_OPEN_SCREEN set screen 7");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }

    // -----------------------------------------------------------------------
    // Fake obfuscated 1.7.10 classes (bound strictly through SymbolTable MVMAP)
    // -----------------------------------------------------------------------

    public static final class FakeRegistry implements Iterable<Object> {
        private final Map<String, Object> byName = new LinkedHashMap<String, Object>();
        private final Map<Integer, Object> byId = new LinkedHashMap<Integer, Object>();
        private final Map<Object, String> toName = new HashMap<Object, String>();

        public void a(int id, String name, Object obj) {
            byId.put(Integer.valueOf(id), obj);
            byName.put(name, obj);
            toName.put(obj, name);
        }
        public Object a(String name) { return byName.get(name); }
        public Object a(int id) { return byId.get(Integer.valueOf(id)); }
        public boolean b(String name) { return byName.containsKey(name); }
        public boolean b(int id) { return byId.containsKey(Integer.valueOf(id)); }
        public String c(Object obj) { return toName.get(obj); }
        @Override public java.util.Iterator<Object> iterator() { return byName.values().iterator(); }
        public void clear() { byName.clear(); byId.clear(); toName.clear(); }
    }

    public static final class FakeBlock {
        public static final FakeRegistry c = new FakeRegistry();
        public final String name;
        public final int marrowDefId;
        public FakeBlock(String name, int defId) { this.name = name; this.marrowDefId = defId; }
        public static void reset() { c.clear(); }
    }

    public static final class FakeItem {
        public static final FakeRegistry e = new FakeRegistry();
        public static void reset() { e.clear(); }
    }

    public static final class FakeNbt {
        public final byte[] data;
        public FakeNbt(byte[] data) { this.data = data; }
    }

    public static final class FakeItemStack {
        public int b;
        public FakeItem e;
        public FakeNbt d;
        public int f;
        public FakeItemStack(FakeItem item, int count, int damage) { this(item, count, damage, null); }
        public FakeItemStack(FakeItem item, int count, int damage, FakeNbt tag) {
            this.e = item; this.b = count; this.f = damage; this.d = tag;
        }
        public FakeItem b() { return e; }
    }

    public static final class FakeInv {
        public FakeItemStack[] a = new FakeItemStack[36];
        public FakeItemStack[] b = new FakeItemStack[4];
        public int c;
        public FakeItemStack g;
        public FakeItemStack h() { return (c >= 0 && c < a.length) ? a[c] : null; }
    }

    public static final class FakeProvider {
        public int i;
        public FakeProvider(int dim) { this.i = dim; }
    }

    public static final class FakeSaveHandler {
        private final File dir;
        public FakeSaveHandler(File dir) { this.dir = dir; }
        public File b() { return dir; }
    }

    public static final class FakeWorld {
        public final FakeProvider t;
        public final boolean E;
        private final FakeSaveHandler w;
        public FakeBlock lastSetBlock;
        public int lastX, lastY, lastZ;
        public FakeWorld(int dim, boolean remote, File dir) {
            this.t = new FakeProvider(dim); this.E = remote; this.w = new FakeSaveHandler(dir);
        }
        public FakeBlock a(int x, int y, int z) { return lastSetBlock; }
        public boolean d(int x, int y, int z, FakeBlock blk, int meta, int flags) {
            lastX = x; lastY = y; lastZ = z; lastSetBlock = blk; return true;
        }
        public FakeSaveHandler M() { return w; }
        public long J() { return 6000L; }
        public float j(float pt) { return 0.0f; }
        public float h(float pt) { return 0.0f; }
    }

    public static final class FakePlayerMP {
        public final FakeWorld o;
        public double p, q, r, s, t, u, v, w, x;
        public float y, z, A, B;
        public final FakeInv bm = new FakeInv();
        private final int id;
        private final String name;
        private final UUID uuid;
        public boolean sneaking;
        public FakePlayerMP(int id, String name, UUID uuid, FakeWorld world) {
            this.id = id; this.name = name; this.uuid = uuid; this.o = world;
        }
        public int y() { return id; }
        public boolean an() { return sneaking; }
        public UUID aB() { return uuid; }
        public String b_() { return name; }
        public float aS() { return 20.0f; }
    }

    public static final class FakeScm {
        public final List<Object> e = new ArrayList<Object>();
    }

    public static final class FakeServer {
        public final FakeWorld overworld;
        public final FakeScm cfg = new FakeScm();
        public boolean shutdownCalled;
        public FakeServer(File dir) { this.overworld = new FakeWorld(0, false, dir); }
        public FakeWorld a(int dim) { return overworld; }
        public FakeScm ah() { return cfg; }
        public void r() { shutdownCalled = true; }
    }

    public static final class FakeTexture {
        public int glId;
        public int b() { return glId; }
    }

    public static final class FakeFbo {
        public int c = 854, d = 480, f = 1, g = 2, h = 3;
        public boolean e = true;
    }

    public static final class FakeTimer {
        public float c = 0.5f;
    }

    public static final class FakeOptions {
        public boolean w = true;
        public float aF = 70.0f;
        public int aI = 2;
        public int c = 12;
    }

    public static final class FakeEntityRenderer {
        private final FakeTexture T = new FakeTexture();
        float m, n, o;
    }

    public static final class FakeMc {
        public int d = 854, e = 480;
        public FakeWorld f;
        public FakePlayerMP h = new FakePlayerMP(1, "Local", UUID.randomUUID(), null);
        public FakePlayerMP i = h;
        public Object n;
        public final FakeEntityRenderer p = new FakeEntityRenderer();
        public final FakeOptions u = new FakeOptions();
        public boolean x = true;
        private final FakeTimer Q = new FakeTimer();
        private final FakeFbo au = new FakeFbo();
        private final FakeTexture av = new FakeTexture();
        public boolean shutdownCalled;
        public void k() { shutdownCalled = true; }
    }

    public static final class FakeShapedRecipe {
        public final int w, h;
        public final FakeItemStack[] grid;
        public final FakeItemStack out;
        public FakeShapedRecipe(int w, int h, FakeItemStack[] grid, FakeItemStack out) {
            this.w = w; this.h = h; this.grid = grid; this.out = out;
        }
    }

    public static final class FakeShapelessRecipe {
        public final FakeItemStack out;
        public final List<?> inputs;
        public FakeShapelessRecipe(FakeItemStack out, List<?> inputs) {
            this.out = out; this.inputs = inputs;
        }
    }

    public static final class FakeCraftingManager {
        public static final FakeCraftingManager INSTANCE = new FakeCraftingManager();
        public final List<Object> b = new ArrayList<Object>();
        public static FakeCraftingManager a() { return INSTANCE; }
        public List<Object> b() { return b; }
        public static void reset() { INSTANCE.b.clear(); }
    }

    public static final class FakeFurnaceRecipes {
        public static final FakeFurnaceRecipes INSTANCE = new FakeFurnaceRecipes();
        public final List<Object[]> smelts = new ArrayList<Object[]>();
        public static FakeFurnaceRecipes a() { return INSTANCE; }
        public void a(FakeItemStack in, FakeItemStack out, float xp) {
            smelts.add(new Object[] { in, out, Float.valueOf(xp) });
        }
        public static void reset() { INSTANCE.smelts.clear(); }
    }

    public static final class FakeNbtTools {
        public static void a(FakeNbt tag, DataOutput out) throws IOException {
            out.writeInt(tag.data.length);
            out.write(tag.data);
        }
        public static FakeNbt a(DataInput in, FakeNbtTracker tr) throws IOException {
            int n = in.readInt();
            byte[] b = new byte[n];
            in.readFully(b);
            return new FakeNbt(b);
        }
    }

    public static final class FakeNbtTracker {
        public FakeNbtTracker(long max) {}
    }

    private static final class FakeLwjgl2 implements Lwjgl2Backend {
        boolean displayCreated = true;
        float pixelScale = 1.0f;
        int locX, locY;
        boolean mouseCreated = true;
        int mouseX, mouseY, pendingWheel, dwheelCalls;
        final boolean[] mouseDown = new boolean[5];
        boolean mouseGrabbed;
        boolean kbCreated = true;
        final boolean[] keysDown = new boolean[256];
        boolean evState;
        int evKey;
        char evChar;
        long evNanos;

        @Override public boolean isDisplayCreated() { return displayCreated; }
        @Override public float getPixelScaleFactor() { return pixelScale; }
        @Override public void setDisplayLocation(int x, int y) { locX = x; locY = y; }
        @Override public boolean isMouseCreated() { return mouseCreated; }
        @Override public int getMouseX() { return mouseX; }
        @Override public int getMouseY() { return mouseY; }
        @Override public int getDWheel() {
            dwheelCalls++;
            int v = pendingWheel;
            pendingWheel = 0;
            return v;
        }
        @Override public boolean isMouseButtonDown(int b) { return b >= 0 && b < mouseDown.length && mouseDown[b]; }
        @Override public boolean isMouseGrabbed() { return mouseGrabbed; }
        @Override public void setMouseGrabbed(boolean g) { mouseGrabbed = g; }
        @Override public boolean isKeyboardCreated() { return kbCreated; }
        @Override public boolean isKeyDown(int k) { return k >= 0 && k < keysDown.length && keysDown[k]; }
        @Override public boolean getEventKeyState() { return evState; }
        @Override public int getEventKey() { return evKey; }
        @Override public char getEventCharacter() { return evChar; }
        @Override public long getEventNanoseconds() { return evNanos; }
    }

    private static String iname(Class<?> c) {
        return c.getName().replace('.', '/');
    }

    private static byte[] buildFake17MvmapBytes() {
        String cMc = iname(FakeMc.class);
        String cEr = iname(FakeEntityRenderer.class);
        String cTex = iname(FakeTexture.class);
        String cFbo = iname(FakeFbo.class);
        String cTimer = iname(FakeTimer.class);
        String cOpt = iname(FakeOptions.class);
        String cBlk = iname(FakeBlock.class);
        String cItm = iname(FakeItem.class);
        String cStk = iname(FakeItemStack.class);
        String cReg = iname(FakeRegistry.class);
        String cW = iname(FakeWorld.class);
        String cP = iname(FakeProvider.class);
        String cSh = iname(FakeSaveHandler.class);
        String cSrv = iname(FakeServer.class);
        String cScm = iname(FakeScm.class);
        String cPl = iname(FakePlayerMP.class);
        String cInv = iname(FakeInv.class);
        String cNbt = iname(FakeNbt.class);
        String cNbtT = iname(FakeNbtTools.class);
        String cNbtTr = iname(FakeNbtTracker.class);
        String cCm = iname(FakeCraftingManager.class);
        String cFr = iname(FakeFurnaceRecipes.class);
        String cSr = iname(FakeShapedRecipe.class);
        String cSlr = iname(FakeShapelessRecipe.class);

        List<MvEntry> e = new ArrayList<MvEntry>();
        addClass(e, "net/minecraft/client/Minecraft", cMc);
        addClass(e, "net/minecraft/client/renderer/EntityRenderer", cEr);
        addClass(e, "net/minecraft/client/renderer/texture/TextureMap", cTex);
        addClass(e, "net/minecraft/client/renderer/texture/AbstractTexture", cTex);
        addClass(e, "net/minecraft/client/renderer/texture/DynamicTexture", cTex);
        addClass(e, "net/minecraft/client/shader/Framebuffer", cFbo);
        addClass(e, "net/minecraft/util/Timer", cTimer);
        addClass(e, "net/minecraft/client/settings/GameSettings", cOpt);
        addClass(e, "net/minecraft/block/Block", cBlk);
        addClass(e, "net/minecraft/item/Item", cItm);
        addClass(e, "net/minecraft/item/ItemStack", cStk);
        addClass(e, "net/minecraft/util/RegistryNamespaced", cReg);
        addClass(e, "net/minecraft/world/World", cW);
        addClass(e, "net/minecraft/world/WorldServer", cW);
        addClass(e, "net/minecraft/world/WorldProvider", cP);
        addClass(e, "net/minecraft/world/storage/ISaveHandler", cSh);
        addClass(e, "net/minecraft/server/MinecraftServer", cSrv);
        addClass(e, "net/minecraft/server/management/ServerConfigurationManager", cScm);
        addClass(e, "net/minecraft/entity/Entity", cPl);
        addClass(e, "net/minecraft/entity/EntityLivingBase", cPl);
        addClass(e, "net/minecraft/entity/player/EntityPlayer", cPl);
        addClass(e, "net/minecraft/entity/player/EntityPlayerMP", cPl);
        addClass(e, "net/minecraft/entity/player/InventoryPlayer", cInv);
        addClass(e, "net/minecraft/nbt/NBTTagCompound", cNbt);
        addClass(e, "net/minecraft/nbt/CompressedStreamTools", cNbtT);
        addClass(e, "net/minecraft/nbt/NBTSizeTracker", cNbtTr);
        addClass(e, "net/minecraft/item/crafting/CraftingManager", cCm);
        addClass(e, "net/minecraft/item/crafting/FurnaceRecipes", cFr);
        addClass(e, "net/minecraft/item/crafting/ShapedRecipes", cSr);
        addClass(e, "net/minecraft/item/crafting/ShapelessRecipes", cSlr);

        addField(e, "net/minecraft/client/Minecraft", "displayWidth", "d", "I");
        addField(e, "net/minecraft/client/Minecraft", "displayHeight", "e", "I");
        addField(e, "net/minecraft/client/Minecraft", "theWorld", "f", "L" + cW + ";");
        addField(e, "net/minecraft/client/Minecraft", "thePlayer", "h", "L" + cPl + ";");
        addField(e, "net/minecraft/client/Minecraft", "renderViewEntity", "i", "L" + cPl + ";");
        addField(e, "net/minecraft/client/Minecraft", "currentScreen", "n", "Ljava/lang/Object;");
        addField(e, "net/minecraft/client/Minecraft", "entityRenderer", "p", "L" + cEr + ";");
        addField(e, "net/minecraft/client/Minecraft", "gameSettings", "u", "L" + cOpt + ";");
        addField(e, "net/minecraft/client/Minecraft", "inGameHasFocus", "x", "Z");
        addField(e, "net/minecraft/client/Minecraft", "timer", "Q", "L" + cTimer + ";");
        addField(e, "net/minecraft/client/Minecraft", "framebufferMc", "au", "L" + cFbo + ";");
        addField(e, "net/minecraft/client/Minecraft", "textureMapBlocks", "av", "L" + cTex + ";");
        addMethod(e, "net/minecraft/client/Minecraft", "shutdown", "()V", "k", "()V");

        addField(e, "net/minecraft/util/Timer", "renderPartialTicks", "c", "F");
        addField(e, "net/minecraft/client/shader/Framebuffer", "framebufferWidth", "c", "I");
        addField(e, "net/minecraft/client/shader/Framebuffer", "framebufferHeight", "d", "I");
        addField(e, "net/minecraft/client/shader/Framebuffer", "useDepth", "e", "Z");
        addField(e, "net/minecraft/client/shader/Framebuffer", "framebufferObject", "f", "I");
        addField(e, "net/minecraft/client/shader/Framebuffer", "framebufferTexture", "g", "I");
        addField(e, "net/minecraft/client/shader/Framebuffer", "depthBuffer", "h", "I");
        addField(e, "net/minecraft/client/renderer/EntityRenderer", "lightmapTexture", "T", "L" + cTex + ";");
        addField(e, "net/minecraft/client/renderer/EntityRenderer", "fogColorRed", "m", "F");
        addField(e, "net/minecraft/client/renderer/EntityRenderer", "fogColorGreen", "n", "F");
        addField(e, "net/minecraft/client/renderer/EntityRenderer", "fogColorBlue", "o", "F");
        addMethod(e, "net/minecraft/client/renderer/texture/AbstractTexture", "getGlTextureId", "()I", "b", "()I");

        addField(e, "net/minecraft/client/settings/GameSettings", "pauseOnLostFocus", "w", "Z");
        addField(e, "net/minecraft/client/settings/GameSettings", "fovSetting", "aF", "F");
        addField(e, "net/minecraft/client/settings/GameSettings", "guiScale", "aI", "I");
        addField(e, "net/minecraft/client/settings/GameSettings", "renderDistanceChunks", "c", "I");

        addField(e, "net/minecraft/block/Block", "blockRegistry", "c", "L" + cReg + ";");
        addField(e, "net/minecraft/item/Item", "itemRegistry", "e", "L" + cReg + ";");
        addMethod(e, "net/minecraft/util/RegistryNamespaced", "addObject", "(ILjava/lang/String;Ljava/lang/Object;)V", "a", "(ILjava/lang/String;Ljava/lang/Object;)V");
        addMethod(e, "net/minecraft/util/RegistryNamespaced", "getObject", "(Ljava/lang/String;)Ljava/lang/Object;", "a", "(Ljava/lang/String;)Ljava/lang/Object;");
        addMethod(e, "net/minecraft/util/RegistryNamespaced", "getObjectById", "(I)Ljava/lang/Object;", "a", "(I)Ljava/lang/Object;");
        addMethod(e, "net/minecraft/util/RegistryNamespaced", "containsKey", "(Ljava/lang/String;)Z", "b", "(Ljava/lang/String;)Z");
        addMethod(e, "net/minecraft/util/RegistryNamespaced", "containsId", "(I)Z", "b", "(I)Z");
        addMethod(e, "net/minecraft/util/RegistryNamespaced", "getNameForObject", "(Ljava/lang/Object;)Ljava/lang/String;", "c", "(Ljava/lang/Object;)Ljava/lang/String;");

        addField(e, "net/minecraft/item/ItemStack", "stackSize", "b", "I");
        addField(e, "net/minecraft/item/ItemStack", "stackTagCompound", "d", "L" + cNbt + ";");
        addField(e, "net/minecraft/item/ItemStack", "field_151002_e", "e", "L" + cItm + ";");
        addField(e, "net/minecraft/item/ItemStack", "itemDamage", "f", "I");
        addMethod(e, "net/minecraft/item/ItemStack", "getItem", "()Lnet/minecraft/item/Item;", "b", "()L" + cItm + ";");

        addField(e, "net/minecraft/world/World", "provider", "t", "L" + cP + ";");
        addField(e, "net/minecraft/world/World", "isRemote", "E", "Z");
        addField(e, "net/minecraft/world/WorldProvider", "dimensionId", "i", "I");
        addMethod(e, "net/minecraft/world/World", "getBlock", "(III)Lnet/minecraft/block/Block;", "a", "(III)L" + cBlk + ";");
        addMethod(e, "net/minecraft/world/World", "setBlock", "(IIILnet/minecraft/block/Block;II)Z", "d", "(IIIL" + cBlk + ";II)Z");
        addMethod(e, "net/minecraft/world/World", "getSaveHandler", "()Lnet/minecraft/world/storage/ISaveHandler;", "M", "()L" + cSh + ";");
        addMethod(e, "net/minecraft/world/World", "getWorldTime", "()J", "J", "()J");
        addMethod(e, "net/minecraft/world/World", "getRainStrength", "(F)F", "j", "(F)F");
        addMethod(e, "net/minecraft/world/World", "getWeightedThunderStrength", "(F)F", "h", "(F)F");
        addMethod(e, "net/minecraft/world/storage/ISaveHandler", "getWorldDirectory", "()Ljava/io/File;", "b", "()Ljava/io/File;");

        addMethod(e, "net/minecraft/server/MinecraftServer", "worldServerForDimension", "(I)Lnet/minecraft/world/WorldServer;", "a", "(I)L" + cW + ";");
        addMethod(e, "net/minecraft/server/MinecraftServer", "getConfigurationManager", "()Lnet/minecraft/server/management/ServerConfigurationManager;", "ah", "()L" + cScm + ";");
        addMethod(e, "net/minecraft/server/MinecraftServer", "initiateShutdown", "()V", "r", "()V");
        addField(e, "net/minecraft/server/management/ServerConfigurationManager", "playerEntityList", "e", "Ljava/util/List;");

        addField(e, "net/minecraft/entity/Entity", "worldObj", "o", "L" + cW + ";");
        addField(e, "net/minecraft/entity/Entity", "prevPosX", "p", "D");
        addField(e, "net/minecraft/entity/Entity", "prevPosY", "q", "D");
        addField(e, "net/minecraft/entity/Entity", "prevPosZ", "r", "D");
        addField(e, "net/minecraft/entity/Entity", "posX", "s", "D");
        addField(e, "net/minecraft/entity/Entity", "posY", "t", "D");
        addField(e, "net/minecraft/entity/Entity", "posZ", "u", "D");
        addField(e, "net/minecraft/entity/Entity", "rotationYaw", "y", "F");
        addField(e, "net/minecraft/entity/Entity", "rotationPitch", "z", "F");
        addField(e, "net/minecraft/entity/Entity", "prevRotationYaw", "A", "F");
        addField(e, "net/minecraft/entity/Entity", "prevRotationPitch", "B", "F");
        addMethod(e, "net/minecraft/entity/Entity", "getEntityId", "()I", "y", "()I");
        addMethod(e, "net/minecraft/entity/Entity", "isSneaking", "()Z", "an", "()Z");
        addMethod(e, "net/minecraft/entity/Entity", "getUniqueID", "()Ljava/util/UUID;", "aB", "()Ljava/util/UUID;");
        addMethod(e, "net/minecraft/entity/EntityLivingBase", "getHealth", "()F", "aS", "()F");
        addMethod(e, "net/minecraft/entity/player/EntityPlayer", "getCommandSenderName", "()Ljava/lang/String;", "b_", "()Ljava/lang/String;");
        addField(e, "net/minecraft/entity/player/EntityPlayer", "inventory", "bm", "L" + cInv + ";");
        addField(e, "net/minecraft/entity/player/InventoryPlayer", "mainInventory", "a", "[L" + cStk + ";");
        addField(e, "net/minecraft/entity/player/InventoryPlayer", "armorInventory", "b", "[L" + cStk + ";");
        addField(e, "net/minecraft/entity/player/InventoryPlayer", "currentItem", "c", "I");
        addField(e, "net/minecraft/entity/player/InventoryPlayer", "itemStack", "g", "L" + cStk + ";");
        addMethod(e, "net/minecraft/entity/player/InventoryPlayer", "getCurrentItem", "()Lnet/minecraft/item/ItemStack;", "h", "()L" + cStk + ";");

        addMethod(e, "net/minecraft/nbt/CompressedStreamTools", "write", "(Lnet/minecraft/nbt/NBTTagCompound;Ljava/io/DataOutput;)V", "a", "(L" + cNbt + ";Ljava/io/DataOutput;)V");
        addMethod(e, "net/minecraft/nbt/CompressedStreamTools", "func_152456_a", "(Ljava/io/DataInput;Lnet/minecraft/nbt/NBTSizeTracker;)Lnet/minecraft/nbt/NBTTagCompound;", "a", "(Ljava/io/DataInput;L" + cNbtTr + ";)L" + cNbt + ";");
        addMethod(e, "net/minecraft/item/crafting/CraftingManager", "getInstance", "()Lnet/minecraft/item/crafting/CraftingManager;", "a", "()L" + cCm + ";");
        addMethod(e, "net/minecraft/item/crafting/CraftingManager", "getRecipeList", "()Ljava/util/List;", "b", "()Ljava/util/List;");
        addMethod(e, "net/minecraft/item/crafting/FurnaceRecipes", "smelting", "()Lnet/minecraft/item/crafting/FurnaceRecipes;", "a", "()L" + cFr + ";");
        addMethod(e, "net/minecraft/item/crafting/FurnaceRecipes", "addSmelting", "(Lnet/minecraft/item/ItemStack;Lnet/minecraft/item/ItemStack;F)V", "a", "(L" + cStk + ";L" + cStk + ";F)V");
        return SyntheticMvmap.encode(HostAbi.MC_1_7_10, e);
    }

    private static SymbolTable buildFake17Symbols() {
        return SymbolTable.parse(buildFake17MvmapBytes());
    }

    // -----------------------------------------------------------------------
    // Sample MRCP v2 ("MRC2") blob builder matching mrcp_loader.blood
    // -----------------------------------------------------------------------

    private static byte[] buildSampleMrcpV2(long plank, long stick, long ore, long ingot) {
        int recOff = 128;      // 4 * 64 = 256
        int ingOff = 384;      // 3 * 32 = 96 -> pad to 512
        int outOff = 512;      // 4 * 24 = 96 -> pad to 640
        int patOff = 640;      // 1 * 80 = 80 -> pad to 768
        int total = 768;
        byte[] buf = new byte[total];
        ByteBuffer bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, MinecraftAdapter17.MRCP_MAGIC);
        bb.putInt(4, MinecraftAdapter17.MRCP_VERSION);
        bb.putInt(8, 4);
        bb.putInt(12, MinecraftAdapter17.MRCP_FLAG_BLAKE3);
        bb.putLong(16, total);
        bb.putInt(24, 3);
        bb.putInt(28, 4);
        bb.putInt(32, recOff);
        bb.putInt(36, ingOff);
        bb.putInt(40, outOff);
        bb.putInt(44, patOff);
        bb.putInt(48, 1);

        // Recipe 0: shaped 1x2 planks -> 4 sticks (pattern 0)
        bb.putInt(recOff, 1);
        buf[recOff + 14] = (byte) MinecraftAdapter17.MRCP_TYPE_SHAPED;
        bb.putInt(recOff + 32, 0); bb.putShort(recOff + 36, (short) 0);
        bb.putShort(recOff + 38, (short) 1); bb.putInt(recOff + 40, 0);
        bb.putInt(recOff + 44, 0);

        // Recipe 1: shapeless 1 plank -> 2 sticks (ing 0)
        int r1 = recOff + 64;
        bb.putInt(r1, 2);
        buf[r1 + 14] = (byte) MinecraftAdapter17.MRCP_TYPE_SHAPELESS;
        bb.putInt(r1 + 32, 0); bb.putShort(r1 + 36, (short) 1);
        bb.putShort(r1 + 38, (short) 1); bb.putInt(r1 + 40, 1);
        bb.putInt(r1 + 44, MinecraftAdapter17.MRCP_NO_PATTERN);

        // Recipe 2: smelting iron_ore -> iron_ingot, 0.7 xp (ing 1)
        int r2 = recOff + 128;
        bb.putInt(r2, 3);
        buf[r2 + 14] = (byte) MinecraftAdapter17.MRCP_TYPE_SMELTING;
        bb.putInt(r2 + 32, 1); bb.putShort(r2 + 36, (short) 1);
        bb.putShort(r2 + 38, (short) 1); bb.putInt(r2 + 40, 2);
        bb.putInt(r2 + 44, MinecraftAdapter17.MRCP_NO_PATTERN);
        bb.putInt(r2 + 56, 700);

        // Recipe 3: processing (type 9, skipped)
        int r3 = recOff + 192;
        bb.putInt(r3, 4);
        buf[r3 + 14] = 9;
        bb.putInt(r3 + 32, 2); bb.putShort(r3 + 36, (short) 1);
        bb.putShort(r3 + 38, (short) 1); bb.putInt(r3 + 40, 3);
        bb.putInt(r3 + 44, MinecraftAdapter17.MRCP_NO_PATTERN);

        // Ingredients
        bb.putLong(ingOff, plank); bb.putLong(ingOff + 8, 1L);
        bb.putLong(ingOff + 32, ore); bb.putLong(ingOff + 40, 1L);
        bb.putLong(ingOff + 64, ironOreOr(ingot)); bb.putLong(ingOff + 72, 1L);

        // Outputs
        bb.putLong(outOff, stick); bb.putLong(outOff + 8, 4L); bb.putShort(outOff + 16, (short) 10000);
        bb.putLong(outOff + 24, stick); bb.putLong(outOff + 32, 2L); bb.putShort(outOff + 40, (short) 10000);
        bb.putLong(outOff + 48, ingot); bb.putLong(outOff + 56, 1L); bb.putShort(outOff + 64, (short) 10000);
        bb.putLong(outOff + 72, stick); bb.putLong(outOff + 80, 1L); bb.putShort(outOff + 88, (short) 10000);

        // Pattern 0: 1x2 planks
        buf[patOff] = 1; buf[patOff + 1] = 2; buf[patOff + 2] = 0;
        bb.putLong(patOff + 8, plank);
        bb.putLong(patOff + 16, plank);

        Blake3.Hasher h = new Blake3.Hasher();
        h.update(buf, 0, MinecraftAdapter17.MRCP_DIGEST_OFF);
        h.update(buf, MinecraftAdapter17.MRCP_HEADER_BYTES, total - MinecraftAdapter17.MRCP_HEADER_BYTES);
        System.arraycopy(h.digest(), 0, buf, MinecraftAdapter17.MRCP_DIGEST_OFF, Blake3.DIGEST_LEN);
        return buf;
    }

    private static long ironOreOr(long v) { return v; }

    private static void addClass(List<MvEntry> e, String moj, String obf) {
        e.add(new MvEntry("C\t" + moj, obf, "", SymbolTable.KIND_CLASS));
    }
    private static void addField(List<MvEntry> e, String own, String moj, String obf, String desc) {
        e.add(new MvEntry("F\t" + own + "\t" + moj, obf, desc, SymbolTable.KIND_FIELD));
    }
    private static void addMethod(List<MvEntry> e, String own, String moj, String mojDesc, String obf, String obfDesc) {
        e.add(new MvEntry("M\t" + own + "\t" + moj + "\t" + mojDesc, obf, obfDesc, SymbolTable.KIND_METHOD));
    }

    // -----------------------------------------------------------------------
    // Bytecode helpers: StackMapTable strip/count, major-50 builder, JAR verifier
    // -----------------------------------------------------------------------

    private static byte[] stripStackMapTables(byte[] cls) throws IOException {
        return transformCodeAttributes(cls, true, null);
    }

    private static int countStackMapTables(byte[] cls) throws IOException {
        int[] count = new int[1];
        transformCodeAttributes(cls, false, count);
        return count[0];
    }

    private static byte[] transformCodeAttributes(byte[] b, boolean strip, int[] smtCount) throws IOException {
        int cpCount = u16(b, 8);
        String[] utf8 = new String[cpCount];
        int p = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = b[p++] & 0xFF;
            switch (tag) {
                case 1: {
                    int len = u16(b, p); p += 2;
                    utf8[i] = new String(b, p, len, StandardCharsets.UTF_8);
                    p += len;
                    break;
                }
                case 3: case 4: case 9: case 10: case 11: case 12: case 18: p += 4; break;
                case 5: case 6: p += 8; i++; break;
                case 7: case 8: case 16: p += 2; break;
                case 15: p += 3; break;
                default: throw new IllegalArgumentException("bad cp tag " + tag);
            }
        }
        p += 6; // access, this, super
        int ifaces = u16(b, p); p += 2 + ifaces * 2;
        int fields = u16(b, p); p += 2;
        for (int i = 0; i < fields; i++) {
            p += 6;
            int ac = u16(b, p); p += 2;
            for (int j = 0; j < ac; j++) {
                int al = i32be(b, p + 2); p += 6 + al;
            }
        }
        ByteArrayOutputStream out = strip ? new ByteArrayOutputStream(b.length) : null;
        DataOutputStream dos = strip ? new DataOutputStream(out) : null;
        if (strip) {
            out.write(b, 0, p);
        }
        int methods = u16(b, p); p += 2;
        if (strip) {
            dos.writeShort(methods);
        }
        for (int i = 0; i < methods; i++) {
            if (strip) { out.write(b, p, 6); }
            p += 6;
            int ac = u16(b, p); p += 2;
            if (strip) { dos.writeShort(ac); }
            for (int j = 0; j < ac; j++) {
                int nameIdx = u16(b, p);
                int al = i32be(b, p + 2);
                int bodyStart = p + 6;
                if ("Code".equals(utf8[nameIdx])) {
                    int codeLen = i32be(b, bodyStart + 4);
                    int excStart = bodyStart + 8 + codeLen;
                    int excCnt = u16(b, excStart);
                    int subStart = excStart + 2 + excCnt * 8;
                    int subCnt = u16(b, subStart);
                    int sp = subStart + 2;
                    ByteArrayOutputStream newSub = strip ? new ByteArrayOutputStream(al) : null;
                    int kept = 0;
                    for (int k = 0; k < subCnt; k++) {
                        int sName = u16(b, sp);
                        int sLen = i32be(b, sp + 2);
                        boolean isSmt = "StackMapTable".equals(utf8[sName]);
                        if (isSmt && smtCount != null) { smtCount[0]++; }
                        if (strip && !isSmt) {
                            newSub.write(b, sp, 6 + sLen);
                            kept++;
                        }
                        sp += 6 + sLen;
                    }
                    if (strip) {
                        byte[] subBytes = newSub.toByteArray();
                        int prefixLen = subStart - bodyStart;
                        dos.writeShort(nameIdx);
                        dos.writeInt(prefixLen + 2 + subBytes.length);
                        out.write(b, bodyStart, prefixLen);
                        dos.writeShort(kept);
                        out.write(subBytes);
                    }
                } else if (strip) {
                    out.write(b, p, 6 + al);
                }
                p = bodyStart + al;
            }
        }
        if (strip) {
            out.write(b, p, b.length - p);
            return out.toByteArray();
        }
        return b;
    }

    private static final class SimpleMajor50Builder {
        private final ByteArrayOutputStream cp = new ByteArrayOutputStream(128);
        private final DataOutputStream cpd = new DataOutputStream(cp);
        private int cpN = 1;
        private final int thisIdx, superIdx, codeIdx;
        private final List<byte[]> methods = new ArrayList<byte[]>();
        SimpleMajor50Builder(String name) throws IOException {
            thisIdx = addCls(name);
            superIdx = addCls("java/lang/Object");
            codeIdx = addUtf("Code");
        }
        private int addUtf(String s) throws IOException { cpd.writeByte(1); cpd.writeUTF(s); return cpN++; }
        private int addCls(String s) throws IOException { int u = addUtf(s); cpd.writeByte(7); cpd.writeShort(u); return cpN++; }
        void addMethod(int flags, String name, String desc, int ms, int ml, byte[] code) throws IOException {
            int n = addUtf(name), d = addUtf(desc);
            ByteArrayOutputStream mb = new ByteArrayOutputStream(64);
            DataOutputStream md = new DataOutputStream(mb);
            md.writeShort(flags); md.writeShort(n); md.writeShort(d); md.writeShort(1);
            md.writeShort(codeIdx); md.writeInt(12 + code.length);
            md.writeShort(ms); md.writeShort(ml); md.writeInt(code.length);
            md.write(code); md.writeShort(0); md.writeShort(0);
            methods.add(mb.toByteArray());
        }
        byte[] build() throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream(256);
            DataOutputStream d = new DataOutputStream(out);
            d.writeInt(0xCAFEBABE); d.writeShort(0); d.writeShort(50);
            d.writeShort(cpN); d.write(cp.toByteArray());
            d.writeShort(0x0021); d.writeShort(thisIdx); d.writeShort(superIdx);
            d.writeShort(0); d.writeShort(0);
            d.writeShort(methods.size());
            for (int i = 0; i < methods.size(); i++) { d.write(methods.get(i)); }
            d.writeShort(0);
            return out.toByteArray();
        }
    }

    private static final class PatchedJarClassLoader extends URLClassLoader {
        private final Map<String, byte[]> overrides;
        private final List<JarFile> jars;

        PatchedJarClassLoader(List<Path> jarPaths, ClassLoader parent, Map<String, byte[]> overrides) throws IOException {
            super(new URL[0], parent);
            this.overrides = overrides;
            this.jars = new ArrayList<JarFile>(jarPaths.size());
            for (int i = 0; i < jarPaths.size(); i++) {
                this.jars.add(new JarFile(jarPaths.get(i).toFile(), false));
            }
        }

        Class<?> loadAndVerify(String name) throws ClassNotFoundException {
            Class<?> c = loadClass(name, true);
            resolveClass(c);
            return c;
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] ov = overrides.get(name);
            if (ov != null) {
                return defineClass(name, ov, 0, ov.length);
            }
            String entryName = name.replace('.', '/') + ".class";
            for (int i = 0; i < jars.size(); i++) {
                try {
                    byte[] raw = readJarEntry(jars.get(i), entryName);
                    if (raw != null) {
                        return defineClass(name, raw, 0, raw.length);
                    }
                } catch (IOException e) {
                    throw new ClassNotFoundException("Failed reading " + entryName, e);
                }
            }
            throw new ClassNotFoundException(name);
        }

        @Override
        public void close() throws IOException {
            IOException first = null;
            for (int i = 0; i < jars.size(); i++) {
                try {
                    jars.get(i).close();
                } catch (IOException e) {
                    if (first == null) { first = e; }
                }
            }
            super.close();
            if (first != null) { throw first; }
        }
    }

    private static final class JarVerifier implements AutoCloseable {
        private final URLClassLoader ucl;
        private final Object classFile;
        private final Method verifyMethod;

        private JarVerifier(URLClassLoader ucl, Object classFile, Method verifyMethod) {
            this.ucl = ucl; this.classFile = classFile; this.verifyMethod = verifyMethod;
        }

        static JarVerifier tryCreate(List<Path> jars) throws Exception {
            Class<?> cfCls;
            try {
                cfCls = Class.forName("java.lang.classfile.ClassFile");
            } catch (ClassNotFoundException olderJdk) {
                return null;
            }
            URL[] urls = new URL[jars.size()];
            for (int i = 0; i < jars.size(); i++) {
                urls[i] = jars.get(i).toUri().toURL();
            }
            URLClassLoader ucl = new URLClassLoader(urls, MinecraftAdapter17Test.class.getClassLoader());
            Class<?> chrCls = Class.forName("java.lang.classfile.ClassHierarchyResolver");
            Class<?> optCls = Class.forName("java.lang.classfile.ClassFile$Option");
            Class<?> chrOptCls = Class.forName("java.lang.classfile.ClassFile$ClassHierarchyResolverOption");
            Object def = chrCls.getMethod("defaultResolver").invoke(null);
            Object res = chrCls.getMethod("ofResourceParsing", ClassLoader.class).invoke(null, ucl);
            Object combined = chrCls.getMethod("orElse", chrCls).invoke(def, res);
            Object opt = chrOptCls.getMethod("of", chrCls).invoke(null, combined);
            Object arr = Array.newInstance(optCls, 1);
            Array.set(arr, 0, opt);
            Object cf = cfCls.getMethod("of", arr.getClass()).invoke(null, arr);
            Method vm = cfCls.getMethod("verify", byte[].class);
            return new JarVerifier(ucl, cf, vm);
        }

        @SuppressWarnings("unchecked")
        private List<VerifyError> runVerify(byte[] bytes) throws Exception {
            return (List<VerifyError>) verifyMethod.invoke(classFile, new Object[] { bytes });
        }

        private static boolean isUnsupportedInferenceVerify(List<VerifyError> errs) {
            if (errs.isEmpty()) {
                return false;
            }
            for (int i = 0; i < errs.size(); i++) {
                String msg = errs.get(i).getMessage();
                if (msg == null || !msg.contains("Inference verification is not supported")) {
                    return false;
                }
            }
            return true;
        }

        void verifyStrict(byte[] bytes, String label) throws Exception {
            verifyStrict(bytes, null, label);
        }

        boolean verifyStrict(byte[] bytes, byte[] origBytes, String label) throws Exception {
            List<VerifyError> errs = runVerify(bytes);
            if (errs.isEmpty()) {
                checks++;
                return true;
            }
            if (origBytes != null && isUnsupportedInferenceVerify(errs)) {
                List<VerifyError> origErrs = runVerify(origBytes);
                if (isUnsupportedInferenceVerify(origErrs)) {
                    System.out.println("[MinecraftAdapter17Test] ClassFile.verify(" + label
                        + ") skipped: JDK reports unsupported inference verification on unmodified class; "
                        + "relying on HotSpot -Xverify:all");
                    return false;
                }
            }
            throw new AssertionError("ClassFile.verify(" + label + ") failed (" + errs.size() + "): " + errs.get(0));
        }

        @Override
        public void close() throws IOException {
            ucl.close();
        }
    }

    // -----------------------------------------------------------------------
    // Mock NativeBackend & HeapRegion
    // -----------------------------------------------------------------------

    private static final class HeapRegion implements OffHeapRegion {
        private final long addr;
        private final byte[] data;
        private final ByteBuffer bb;
        HeapRegion(long addr, int size) {
            this.addr = addr; this.data = new byte[size];
            this.bb = ByteBuffer.wrap(this.data).order(ByteOrder.LITTLE_ENDIAN);
        }
        @Override public long address() { return addr; }
        @Override public long byteSize() { return data.length; }
        @Override public byte getByte(long o) { return data[(int) o]; }
        @Override public short getShort(long o) { return bb.getShort((int) o); }
        @Override public int getInt(long o) { return bb.getInt((int) o); }
        @Override public long getLong(long o) { return bb.getLong((int) o); }
        @Override public float getFloat(long o) { return bb.getFloat((int) o); }
        @Override public double getDouble(long o) { return bb.getDouble((int) o); }
        @Override public void putByte(long o, byte v) { data[(int) o] = v; }
        @Override public void putShort(long o, short v) { bb.putShort((int) o, v); }
        @Override public void putInt(long o, int v) { bb.putInt((int) o, v); }
        @Override public void putLong(long o, long v) { bb.putLong((int) o, v); }
        @Override public void putFloat(long o, float v) { bb.putFloat((int) o, v); }
        @Override public void putDouble(long o, double v) { bb.putDouble((int) o, v); }
        @Override public void getBytes(long o, byte[] dst, int doff, int len) { System.arraycopy(data, (int) o, dst, doff, len); }
        @Override public void putBytes(long o, byte[] src, int soff, int len) { System.arraycopy(src, soff, data, (int) o, len); }
        @Override public synchronized long loadLongAcquire(long o) { return bb.getLong((int) o); }
        @Override public synchronized void storeLongRelease(long o, long v) { bb.putLong((int) o, v); }
        @Override public void fillZero(long o, long len) { Arrays.fill(data, (int) o, (int) (o + len), (byte) 0); }
    }

    private static final class MockBackend implements NativeBackend {
        interface DispatchCallback { int onDispatch(OffHeapRegion frame, long hookBit); }
        private long nextAddr = 0x20000000L;
        private final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        final Map<Long, byte[]> clotSections = new HashMap<Long, byte[]>();
        final List<String> mounted = new CopyOnWriteArrayList<String>();
        final AtomicInteger pollControlCalls = new AtomicInteger();
        long hooksMask;
        long lastGlLoader = -1L;
        DispatchCallback onDispatch;

        @Override public String backendName() { return "mock-17"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String p) { return true; }
        @Override public boolean isBound() { return true; }
        @Override public synchronized OffHeapRegion allocAligned(long bytes, long align) {
            long rem = nextAddr % align;
            if (rem != 0L) { nextAddr += (align - rem); }
            long a = nextAddr;
            nextAddr += ((bytes + align - 1L) / align) * align;
            HeapRegion r = new HeapRegion(a, (int) bytes);
            regions.put(Long.valueOf(a), r);
            return r;
        }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) {
            lastGlLoader = glLoaderAddr;
            HeapRegion f = regions.get(Long.valueOf(frameAddr));
            if (f != null) { f.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, hooksMask); }
            return 0;
        }
        @Override public void shutdown() {}
        @Override public int dispatch(long frameAddr, long hookBit) {
            HeapRegion f = regions.get(Long.valueOf(frameAddr));
            return (onDispatch != null && f != null) ? onDispatch.onDispatch(f, hookBit) : 0;
        }
        @Override public int pollControl(long frameAddr) { pollControlCalls.incrementAndGet(); return 0; }
        @Override public void onResize(long frameAddr, int w, int h) {}
        @Override public long mmapClot(long slot, String path) { mounted.add(path); return 4096L; }
        @Override public int reloadMod(long slot, String dll, String shadow) { return 0; }
        final Map<String, String> configs = new LinkedHashMap<String, String>();
        final AtomicInteger setConfigCalls = new AtomicInteger();
        volatile int failHudHiddenRemaining;
        @Override public int setConfig(long flags, String k, String v) {
            setConfigCalls.incrementAndGet();
            if ("hud.hidden".equals(k) && failHudHiddenRemaining > 0) {
                failHudHiddenRemaining--;
                return -1;
            }
            if (k != null) { configs.put(k, v); }
            return 0;
        }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                if (outAddr != 0L && outCap >= 8L) {
                    HeapRegion r = regions.get(Long.valueOf(outAddr));
                    if (r != null) { r.putLong(0L, HostAbi.ABI_SCHEMA_HASH); }
                }
                return 8L;
            }
            if (kind == HostAbi.QUERY_CLOT_SECTION) {
                byte[] sec = clotSections.get(Long.valueOf(arg));
                if (sec == null) { return -1L; }
                if (outAddr != 0L && outCap >= sec.length) {
                    HeapRegion r = regions.get(Long.valueOf(outAddr));
                    if (r != null) { r.putBytes(0L, sec, 0, sec.length); }
                }
                return sec.length;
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

    // -----------------------------------------------------------------------
    // Utility helpers
    // -----------------------------------------------------------------------

    private interface ThrowingRunnable { void run() throws Exception; }

    private static List<int[]> drainEvents(DualSpscRing ring) {
        List<int[]> out = new ArrayList<int[]>();
        byte[] buf = new byte[16];
        int n;
        while ((n = ring.tryPop(buf, 0, buf.length)) == 16) {
            int kind = (buf[0] & 0xFF) | ((buf[1] & 0xFF) << 8);
            int mods = (buf[2] & 0xFF) | ((buf[3] & 0xFF) << 8);
            out.add(new int[] { kind, mods, Xxh64.le32(buf, 4), Xxh64.le32(buf, 8), Xxh64.le32(buf, 12) });
        }
        return out;
    }

    private static List<int[]> filterEvents(List<int[]> all, int kind) {
        List<int[]> out = new ArrayList<int[]>();
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i)[0] == kind) { out.add(all.get(i)); }
        }
        return out;
    }

    private static boolean hasDiag(HostDiagRing ring, String code) {
        List<HostDiagRing.Entry> entries = ring.snapshot();
        for (int i = 0; i < entries.size(); i++) {
            if (code.equals(entries.get(i).code())) { return true; }
        }
        return false;
    }

    private static Path resolvePathOpt(String[] args, String flag, String sysProp, String envVar) {
        for (int i = 0; i + 1 < args.length; i++) {
            if (flag.equals(args[i]) && args[i + 1] != null && !args[i + 1].trim().isEmpty()) {
                return Paths.get(args[i + 1].trim());
            }
        }
        String sp = System.getProperty(sysProp);
        if (sp != null && !sp.trim().isEmpty()) { return Paths.get(sp.trim()); }
        String ev = System.getenv(envVar);
        if (ev != null && !ev.trim().isEmpty()) { return Paths.get(ev.trim()); }
        return null;
    }

    private static boolean hasFlag(String[] args, String flag) {
        for (int i = 0; i < args.length; i++) {
            if (flag.equals(args[i])) { return true; }
        }
        return false;
    }

    private static Path discoverPrismDir() {
        String env = System.getenv("MARROW_PRISM_DIR");
        if (env != null && !env.trim().isEmpty()) { return Paths.get(env.trim()); }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.trim().isEmpty()) {
            Path p = Paths.get(appData.trim()).resolve("PrismLauncher");
            if (Files.isDirectory(p)) { return p; }
        }
        String home = System.getProperty("user.home", "");
        if (!home.isEmpty()) {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            Path p = os.contains("mac")
                ? Paths.get(home, "Library", "Application Support", "PrismLauncher")
                : Paths.get(home, ".local", "share", "PrismLauncher");
            if (Files.isDirectory(p)) { return p; }
        }
        return null;
    }

    private static byte[] readJarEntry(JarFile jf, String entryName) throws IOException {
        JarEntry je = jf.getJarEntry(entryName);
        if (je == null) { return null; }
        try (InputStream in = jf.getInputStream(je)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) { out.write(buf, 0, n); }
            return out.toByteArray();
        }
    }

    private static boolean containsAscii(byte[] hay, String needle) {
        byte[] n = needle.getBytes(StandardCharsets.UTF_8);
        outer:
        for (int i = 0; i <= hay.length - n.length; i++) {
            for (int j = 0; j < n.length; j++) {
                if (hay[i + j] != n[j]) { continue outer; }
            }
            return true;
        }
        return false;
    }

    private static Class<?> defineIsolated(final String binaryName, final byte[] bytes) throws ClassNotFoundException {
        ClassLoader cl = new ClassLoader(MinecraftAdapter17Test.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (binaryName.equals(name)) {
                    Class<?> c = findLoadedClass(name);
                    if (c == null) { c = defineClass(name, bytes, 0, bytes.length); }
                    resolveClass(c);
                    return c;
                }
                return super.loadClass(name, resolve);
            }
        };
        return cl.loadClass(binaryName);
    }

    // -------------------------------------------------------------------------
    // V13: VanillaJeiTransferBridge routing (C17 + PacketArena) & VesselSuite unload
    // -------------------------------------------------------------------------

    public static final class V13Item17 {
        public final String id;
        public V13Item17(String id) { this.id = id; }
    }
    public static final class V13Stack17 {
        public final V13Item17 item;
        public int stackSize;
        public V13Stack17(V13Item17 item, int stackSize) { this.item = item; this.stackSize = stackSize; }
        public V13Item17 getItem() { return item; }
        public int getMaxStackSize() { return 64; }
        public V13Stack17 copy() { return new V13Stack17(item, stackSize); }
        public boolean isItemEqual(V13Stack17 o) { return o != null && item == o.item; }
        public static boolean areItemStackTagsEqual(V13Stack17 a, V13Stack17 b) { return true; }
    }
    public static final class V13Slot17 {
        public V13Stack17 stack;
        public V13Stack17 getStack() { return stack; }
        public void putStack(V13Stack17 s) { this.stack = s; }
        public void onSlotChanged() {}
        public int getSlotStackLimit() { return 64; }
        public boolean isItemValid(V13Stack17 s) { return true; }
        public boolean canTakeStack(V13Player17 p) { return true; }
    }
    public static final class V13Container17 {
        public final List<V13Slot17> inventorySlots = new ArrayList<V13Slot17>();
        public boolean reachable = true;
        public int detected;
        public V13Container17(int n) {
            for (int i = 0; i < n; i++) {
                inventorySlots.add(new V13Slot17());
            }
        }
        public void detectAndSendChanges() { detected++; }
        public boolean canInteractWith(V13Player17 p) { return reachable; }
    }
    public static final class V13Caps17 { public boolean isCreativeMode; }
    public static final class V13Inv17 {
        public V13Stack17 cursor;
        public void setItemStack(V13Stack17 s) { this.cursor = s; }
        public boolean addItemStackToInventory(V13Stack17 s) { return true; }
    }
    public static final class V13Player17 {
        public int entityId;
        public int opLevel;
        public float health = 4.0f;
        public final V13Caps17 capabilities = new V13Caps17();
        public final V13Inv17 inventory = new V13Inv17();
        public V13Container17 openContainer;
        public V13Container17 inventoryContainer;
        public V13Player17(int entityId) { this.entityId = entityId; }
        public int getEntityId() { return entityId; }
        public boolean canCommandSenderUseCommand(int lvl, String cmd) { return opLevel >= lvl; }
        public float getMaxHealth() { return 20.0f; }
        public void setHealth(float h) { this.health = h; }
    }
    public static final class V13C17Pkt {
        private final String ch;
        private final byte[] data;
        public V13C17Pkt(String ch, byte[] data) { this.ch = ch; this.data = data; }
        public String func_149559_c() { return ch; }
        public byte[] func_149558_e() { return data; }
    }

    private static void testJeiTransferUtilityAndVesselUnload(Path tmp) throws Exception {
        VesselSuite suite = VesselSuite.getInstance();
        suite.resetForTest();
        String cIt = V13Item17.class.getName().replace('.', '/');
        String cStk = V13Stack17.class.getName().replace('.', '/');
        String cSl = V13Slot17.class.getName().replace('.', '/');
        String cCt = V13Container17.class.getName().replace('.', '/');
        String cCap = V13Caps17.class.getName().replace('.', '/');
        String cInv = V13Inv17.class.getName().replace('.', '/');
        String cPl = V13Player17.class.getName().replace('.', '/');
        String cPkt = V13C17Pkt.class.getName().replace('.', '/');
        byte[] mvmap = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] {
                { "net/minecraft/item/Item", cIt },
                { "net/minecraft/item/ItemStack", cStk },
                { "net/minecraft/inventory/Slot", cSl },
                { "net/minecraft/inventory/Container", cCt },
                { "net/minecraft/inventory/ContainerWorkbench", cCt },
                { "net/minecraft/entity/player/PlayerCapabilities", cCap },
                { "net/minecraft/entity/player/InventoryPlayer", cInv },
                { "net/minecraft/entity/Entity", cPl },
                { "net/minecraft/entity/EntityLivingBase", cPl },
                { "net/minecraft/entity/player/EntityPlayer", cPl },
                { "net/minecraft/entity/player/EntityPlayerMP", cPl },
                { "net/minecraft/network/play/client/C17PacketCustomPayload", cPkt },
            },
            new String[][] {
                { "net/minecraft/inventory/Container", "inventorySlots", "inventorySlots", "Ljava/util/List;" },
                { "net/minecraft/item/ItemStack", "stackSize", "stackSize", "I" },
                { "net/minecraft/entity/player/EntityPlayer", "inventory", "inventory", "L" + cInv + ";" },
                { "net/minecraft/entity/player/EntityPlayer", "capabilities", "capabilities", "L" + cCap + ";" },
                { "net/minecraft/entity/player/EntityPlayer", "openContainer", "openContainer", "L" + cCt + ";" },
                { "net/minecraft/entity/player/EntityPlayer", "inventoryContainer", "inventoryContainer", "L" + cCt + ";" },
                { "net/minecraft/entity/player/PlayerCapabilities", "isCreativeMode", "isCreativeMode", "Z" },
            },
            new String[][] {
                { "net/minecraft/item/ItemStack", "getItem", "()Lnet/minecraft/item/Item;", "getItem", "()L" + cIt + ";" },
                { "net/minecraft/item/ItemStack", "getMaxStackSize", "()I", "getMaxStackSize", "()I" },
                { "net/minecraft/item/ItemStack", "copy", "()Lnet/minecraft/item/ItemStack;", "copy", "()L" + cStk + ";" },
                { "net/minecraft/item/ItemStack", "isItemEqual", "(Lnet/minecraft/item/ItemStack;)Z", "isItemEqual", "(L" + cStk + ";)Z" },
                { "net/minecraft/item/ItemStack", "areItemStackTagsEqual", "(Lnet/minecraft/item/ItemStack;Lnet/minecraft/item/ItemStack;)Z", "areItemStackTagsEqual", "(L" + cStk + ";L" + cStk + ";)Z" },
                { "net/minecraft/inventory/Slot", "getStack", "()Lnet/minecraft/item/ItemStack;", "getStack", "()L" + cStk + ";" },
                { "net/minecraft/inventory/Slot", "putStack", "(Lnet/minecraft/item/ItemStack;)V", "putStack", "(L" + cStk + ";)V" },
                { "net/minecraft/inventory/Slot", "onSlotChanged", "()V", "onSlotChanged", "()V" },
                { "net/minecraft/inventory/Slot", "getSlotStackLimit", "()I", "getSlotStackLimit", "()I" },
                { "net/minecraft/inventory/Slot", "isItemValid", "(Lnet/minecraft/item/ItemStack;)Z", "isItemValid", "(L" + cStk + ";)Z" },
                { "net/minecraft/inventory/Slot", "canTakeStack", "(Lnet/minecraft/entity/player/EntityPlayer;)Z", "canTakeStack", "(L" + cPl + ";)Z" },
                { "net/minecraft/inventory/Container", "detectAndSendChanges", "()V", "detectAndSendChanges", "()V" },
                { "net/minecraft/inventory/Container", "canInteractWith", "(Lnet/minecraft/entity/player/EntityPlayer;)Z", "canInteractWith", "(L" + cPl + ";)Z" },
                { "net/minecraft/entity/Entity", "getEntityId", "()I", "getEntityId", "()I" },
                { "net/minecraft/entity/EntityLivingBase", "getMaxHealth", "()F", "getMaxHealth", "()F" },
                { "net/minecraft/entity/EntityLivingBase", "setHealth", "(F)V", "setHealth", "(F)V" },
                { "net/minecraft/entity/player/EntityPlayerMP", "canCommandSenderUseCommand", "(ILjava/lang/String;)Z", "canCommandSenderUseCommand", "(ILjava/lang/String;)Z" },
                { "net/minecraft/entity/player/InventoryPlayer", "setItemStack", "(Lnet/minecraft/item/ItemStack;)V", "setItemStack", "(L" + cStk + ";)V" },
                { "net/minecraft/entity/player/InventoryPlayer", "addItemStackToInventory", "(Lnet/minecraft/item/ItemStack;)Z", "addItemStackToInventory", "(L" + cStk + ";)Z" },
                { "net/minecraft/network/play/client/C17PacketCustomPayload", "func_149559_c", "()Ljava/lang/String;", "func_149559_c", "()Ljava/lang/String;" },
                { "net/minecraft/network/play/client/C17PacketCustomPayload", "func_149558_e", "()[B", "func_149558_e", "()[B" },
            }
        );
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("v13-ad17"), HostAbi.MC_1_7_10, true, false, false);
        rt.loadMappings(mvmap);
        final MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
        final V13Item17 plank = new V13Item17("minecraft:planks");
        final long plankHash = Xxh64.hash("minecraft:planks");
        ad.setItemIdLookup(new MinecraftAdapter17.ItemIdLookup() {
            @Override public String idOf(Object item) { return item instanceof V13Item17 ? ((V13Item17) item).id : null; }
        });
        rt.setJeiRecipeResolver(new HostCoreRuntime.JeiRecipeResolver() {
            @Override
            public HostCoreRuntime.ResolvedJeiRecipe resolveRecipe(
                int recipeId, long categoryHash, VanillaJeiTransferBridge.VanillaMenuLayout layout
            ) {
                if (recipeId == 77) {
                    return new HostCoreRuntime.ResolvedJeiRecipe(
                        new VanillaJeiTransferBridge.RecipeSlot[] {
                            VanillaJeiTransferBridge.RecipeSlot.exact(0, plankHash, 2)
                        }, 1, 1);
                }
                return null;
            }
        });
        final AtomicReference<byte[]> lastS2c = new AtomicReference<byte[]>();
        rt.setNetS2cSender(new HostCoreRuntime.NetS2cSender() {
            @Override public boolean sendS2c(long pid, String ch, byte[] p, int o, int l) {
                lastS2c.set(Arrays.copyOfRange(p, o, o + l));
                return true;
            }
        });
        final AtomicInteger unloads = new AtomicInteger();
        suite.registerSubsystem("v13-ad17-u", new VesselSuite.LifecycleListener() {
            @Override public void onWorldUnload(int dim) { unloads.incrementAndGet(); }
        });
        ad.install();
        try {
            check(rt.init(0L), "v13 ad17 init");
            final V13Player17 p = new V13Player17(11);
            V13Container17 wb = new V13Container17(46);
            wb.inventorySlots.get(10).stack = new V13Stack17(plank, 8);
            p.openContainer = wb;
            ad.onPlayerJoin(p);

            // C17 custom payload transfer uses the <=20-char 1.7.10 wire alias; overlong/oversized C17 frames are rejected.
            byte[] c2sV1 = new VanillaJeiTransferBridge.JeiTransferC2s(11L, 1, 0, 77, false).encode();
            ad.onNetC2S(new V13C17Pkt(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, c2sV1));
            check(wb.inventorySlots.get(1).stack == null, "1.7.10 C17 rejects 22-char canonical channel name");
            check(hasDiag(rt.diagnostics(), "MC17_NET_C2S_INVALID_FRAME"), "1.7.10 C17 logs MC17_NET_C2S_INVALID_FRAME for overlong channel");
            ad.onNetC2S(new V13C17Pkt(VanillaJeiTransferBridge.CHANNEL_LEGACY_17,
                new byte[VanillaJeiTransferBridge.LEGACY_17_MAX_C2S_PAYLOAD_BYTES + 1]));
            check(wb.inventorySlots.get(1).stack == null, "1.7.10 C17 rejects 32767 B payload");
            ad.onNetC2S(new V13C17Pkt(VanillaJeiTransferBridge.CHANNEL_LEGACY_17, c2sV1));
            check(wb.inventorySlots.get(1).stack != null, "1.7.10 grid slot 1 filled");
            checkEq(2, wb.inventorySlots.get(1).stack.stackSize, "1.7.10 grid slot 1 count == 2");
            checkEq(6, wb.inventorySlots.get(10).stack.stackSize, "1.7.10 inv slot 10 decremented to 6");
            check(wb.detected >= 1, "1.7.10 detectAndSendChanges called");
            check(lastS2c.get() != null && lastS2c.get().length == 48, "1.7.10 sent 48 B JeiTransferResultS2c");
            VanillaJeiTransferBridge.JeiTransferResultS2c dec =
                VanillaJeiTransferBridge.JeiTransferResultS2c.decode(lastS2c.get());
            check(dec.isOk(), "1.7.10 S2C status OK");

            // JUT1 HEAL utility: 403 for non-OP survival even when cheat_mode=true, 200 for OP level 2.
            byte[] healJut = new byte[VanillaJeiTransferBridge.UTILITY_PACKET_BYTES];
            Xxh64.putLe32(healJut, 0, VanillaJeiTransferBridge.UTILITY_MAGIC);
            healJut[4] = 1;
            healJut[6] = 5; // HEAL
            checkEq(403, ad.handleJeiUtilityPayload(p, healJut, 0, healJut.length).statusCode,
                "1.7.10 JUT1 denied 403 when cheat_mode off");
            rt.setJeiCheatEnabled(true);
            checkEq(403, ad.handleJeiUtilityPayload(p, healJut, 0, healJut.length).statusCode,
                "1.7.10 JUT1 denied 403 for non-OP survival");
            p.opLevel = 2;
            checkEq(200, ad.handleJeiUtilityPayload(p, healJut, 0, healJut.length).statusCode,
                "1.7.10 JUT1 allowed 200 for OP level 2");
            check(p.health == 20.0f, "1.7.10 OP heal restored health to 20.0");

            // C17 wire alias for utility channel routes JUT1; 32-byte JUT2 decodes via dispatchJeiUtility.
            p.health = 10.0f;
            ad.onNetC2S(new V13C17Pkt(VanillaJeiTransferBridge.UTILITY_CHANNEL_LEGACY_17, healJut));
            check(p.health == 20.0f, "1.7.10 C17 utility wire alias routes JUT1");
            p.health = 10.0f;
            ad.onNetC2S(new V13C17Pkt(VanillaJeiTransferBridge.UTILITY_CHANNEL_LEGACY_17,
                new byte[VanillaJeiTransferBridge.LEGACY_17_MAX_C2S_PAYLOAD_BYTES + 1]));
            check(p.health == 10.0f, "1.7.10 C17 utility wire alias rejects 32767 B payload");
            p.opLevel = 0;
            byte[] jut2 = new VanillaJeiTransferBridge.CheatGiveRequest(
                0, Xxh64.hash("minecraft:planks"), 0, 4, VanillaJeiTransferBridge.CheatGiveTarget.INVENTORY, 0).encode();
            checkEq(403, ad.handleJeiUtilityPayload(p, jut2, 0, jut2.length).statusCode,
                "1.7.10 JUT2 (32 B) denied 403 for non-OP player");
            p.opLevel = 2;

            // Off-thread transfer defers until onServerTick on server thread.
            ad.onServerTick(new Object());
            final byte[] c2sV2 = new VanillaJeiTransferBridge.JeiTransferC2sV2(
                11L, 1, 1, 77, 0L, VanillaJeiTransferBridge.TransferMode.CRAFT_ONE, false).encode();
            final AtomicReference<VanillaJeiTransferBridge.TransferResult> offRes =
                new AtomicReference<VanillaJeiTransferBridge.TransferResult>();
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    offRes.set(ad.handleJeiTransferPayload(p, c2sV2, 0, c2sV2.length));
                }
            }, "v13-ad17-netty");
            t.start();
            t.join(HostSuite.HANG_SECONDS * 1_000L);
            check(offRes.get() == null, "1.7.10 off-thread transfer deferred");
            ad.onServerTick(new Object());
            check(wb.detected >= 2, "1.7.10 deferred transfer executed on server tick");

            // onWorldUnload forwards to VesselSuite.
            ad.onWorldUnload();
            checkEq(1, unloads.get(), "1.7.10 onWorldUnload forwarded to VesselSuite");
        } finally {
            ad.uninstall();
            rt.shutdown();
            suite.resetForTest();
        }
    }

    public static final class V15Opt17 { public boolean hideGUI; }
    public static final class V15Player17 { public int getEntityId() { return 7; } }
    public static final class V15World17 {
        public int sunCalls;
        public long getWorldTime() { return 6000L; }
        public float getRainStrength(float pt) { return 0.0f; }
        public float getThunderStrength(float pt) { return 0.0f; }
        public float getCelestialAngleRadians(float pt) { sunCalls++; return 1.5f; }
    }
    public static final class V15Mc17 {
        public final V15Opt17 gameSettings = new V15Opt17();
        public final V15Player17 thePlayer = new V15Player17();
        public final V15World17 theWorld = new V15World17();
        public Object currentScreen;
        public int displayWidth = 854;
        public int displayHeight = 480;
    }

    private static void testCloudsF1LatchAndHideGuiRetry(Path tmpRoot) throws Exception {
        // 1. Corrupt registry_remap.msav: handleWorldLoad stops reconciliation and does not overwrite file.
        Path corruptWorld = tmpRoot.resolve("v15-corrupt");
        Path remap = corruptWorld.resolve("data").resolve("marrow").resolve(WorldIdMap17.REMAP_FILE_NAME);
        Files.createDirectories(remap.getParent());
        byte[] garbage = new byte[] { 0x58, 0x59, 0x5A, 0x11, 0x22, 0x33 };
        Files.write(remap, garbage);

        MockBackend bc = new MockBackend();
        HostCoreRuntime rtc = new HostCoreRuntime(bc, tmpRoot.resolve("v15-g-c"), HostAbi.MC_1_7_10, true, false, true);
        rtc.init(0L);
        MinecraftAdapter17 adc = new MinecraftAdapter17(rtc);
        adc.bindClassLoader(MinecraftAdapter17Test.class.getClassLoader());
        adc.registerBlockBinding(0, "mymod:furnace", 176, new Object());
        adc.handleWorldLoad(new Object(), corruptWorld);
        check(rtc.isWorldIdMapLoadFailed(), "1.7.10 corrupt remap sets worldIdMapLoadFailed");
        checkEq(-1, rtc.worldIdMap17().blockId("mymod:furnace"), "1.7.10 corrupt remap skips reconciliation");
        check(Arrays.equals(garbage, Files.readAllBytes(remap)), "1.7.10 corrupt remap file not overwritten on load");
        adc.handleWorldSave(new Object(), corruptWorld);
        check(Arrays.equals(garbage, Files.readAllBytes(remap)), "1.7.10 corrupt remap file not overwritten on save");
        rtc.shutdown();

        // 2. F1 synthetic key tap, hud.hidden retry on -1, and composite-only syncShaderEnvironment.
        List<MvEntry> entries = new ArrayList<MvEntry>();
        String mcCls = V15Mc17.class.getName().replace('.', '/');
        String optCls = V15Opt17.class.getName().replace('.', '/');
        String plCls = V15Player17.class.getName().replace('.', '/');
        String wCls = V15World17.class.getName().replace('.', '/');
        addClass(entries, Mc17PatchPlan.MC_MINECRAFT, mcCls);
        addClass(entries, "net/minecraft/client/settings/GameSettings", optCls);
        addClass(entries, "net/minecraft/entity/player/EntityPlayer", plCls);
        addClass(entries, "net/minecraft/entity/Entity", plCls);
        addClass(entries, "net/minecraft/world/World", wCls);
        addField(entries, Mc17PatchPlan.MC_MINECRAFT, "gameSettings", "gameSettings", "L" + optCls + ";");
        addField(entries, Mc17PatchPlan.MC_MINECRAFT, "thePlayer", "thePlayer", "L" + plCls + ";");
        addField(entries, Mc17PatchPlan.MC_MINECRAFT, "theWorld", "theWorld", "L" + wCls + ";");
        addField(entries, Mc17PatchPlan.MC_MINECRAFT, "currentScreen", "currentScreen", "Ljava/lang/Object;");
        addField(entries, Mc17PatchPlan.MC_MINECRAFT, "displayWidth", "displayWidth", "I");
        addField(entries, Mc17PatchPlan.MC_MINECRAFT, "displayHeight", "displayHeight", "I");
        addField(entries, "net/minecraft/client/settings/GameSettings", "hideGUI", "hideGUI", "Z");
        addMethod(entries, "net/minecraft/entity/Entity", "getEntityId", "()I", "getEntityId", "()I");
        addMethod(entries, "net/minecraft/world/World", "getWorldTime", "()J", "getWorldTime", "()J");
        addMethod(entries, "net/minecraft/world/World", "getRainStrength", "(F)F", "getRainStrength", "(F)F");
        addMethod(entries, "net/minecraft/world/World", "getThunderStrength", "(F)F", "getThunderStrength", "(F)F");
        addMethod(entries, "net/minecraft/world/World", "getCelestialAngleRadians", "(F)F", "getCelestialAngleRadians", "(F)F");

        MockBackend b = new MockBackend();
        b.failHudHiddenRemaining = 1;
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override public int onDispatch(OffHeapRegion frame, long hookBit) {
                return HostAbi.OUT_MOVEMENT_OVERRIDE;
            }
        };
        b.hooksMask = HostAbi.HOOK_FRAME_BEGIN;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmpRoot.resolve("v15-g-f1"), HostAbi.MC_1_7_10, true, false, false);
        rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_7_10, entries));
        rt.init(0L);
        MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
        ad.setLwjgl2Backend(new FakeLwjgl2());
        ad.install();
        try {
            V15Mc17 mc = new V15Mc17();
            ad.bindClassLoader(MinecraftAdapter17Test.class.getClassLoader());
            ad.onFrameBegin(mc);
            check(!b.configs.containsKey("hud.hidden"), "1.7.10 rejected hud.hidden does not advance lastHideGui");
            checkEq(0, mc.theWorld.sunCalls, "1.7.10 syncShaderEnvironment skipped when Off");
            ad.onFrameBegin(mc);
            check("0".equals(b.configs.get("hud.hidden")), "1.7.10 rejected hud.hidden retried on next frame");

            // Off -> Pack between onFrameBegin and onWorldPost syncs shader env on Frame 0 (0 calls when Off).
            ad.onWorldPost(null, null, null, HostAbi.MC_1_7_10);
            checkEq(0, mc.theWorld.sunCalls, "1.7.10 onWorldPost skips syncShaderEnvironment when Off");
            rt.hostFrame().putInt(HostAbi.HF_ACTIVE_PACK_IDX, 1000);
            ad.onWorldPost(null, null, null, HostAbi.MC_1_7_10);
            checkEq(1, mc.theWorld.sunCalls, "1.7.10 Frame-0 Off->Pack syncs shader env in onWorldPost");
            ad.onWorldPost(null, null, null, HostAbi.MC_1_7_10);
            checkEq(1, mc.theWorld.sunCalls, "1.7.10 onWorldPost does not re-sync shader env within same frame");
            ad.onFrameEnd(mc);

            // Composite-only active pack ungates syncShaderEnvironment on next frame.
            ad.onFrameBegin(mc);
            check(mc.theWorld.sunCalls >= 2, "1.7.10 syncShaderEnvironment runs when HF_ACTIVE_PACK_IDX == 1000");

            // F1 (GLFW 290) tap toggles hideGUI edge-triggered.
            int word = 290 >>> 6;
            long bit = 1L << (290 & 63);
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + word * 8L, bit);
            ad.onFrameBegin(mc);
            check(mc.gameSettings.hideGUI, "1.7.10 F1 tap toggles hideGUI -> true");
            check("1".equals(b.configs.get("hud.hidden")), "1.7.10 F1 tap emits hud.hidden=1");
            // Holding F1 does not re-toggle.
            ad.onFrameBegin(mc);
            check(mc.gameSettings.hideGUI, "1.7.10 holding F1 does not re-toggle");
            // Release then tap again -> false.
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + word * 8L, 0L);
            ad.onFrameBegin(mc);
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + word * 8L, bit);
            ad.onFrameBegin(mc);
            check(!mc.gameSettings.hideGUI, "1.7.10 second F1 tap toggles hideGUI -> false");
            check("0".equals(b.configs.get("hud.hidden")), "1.7.10 second F1 tap emits hud.hidden=0");
        } finally {
            ad.uninstall();
            rt.shutdown();
        }
    }

    public static final class V20S3fPkt17 {
        public final String channel;
        public final byte[] data;
        public V20S3fPkt17(String channel, byte[] data) { this.channel = channel; this.data = data; }
    }
    public static final class V20NetHandler17 {
        public final List<V20S3fPkt17> sent = new ArrayList<V20S3fPkt17>();
        public void sendPacket(Object pkt) { sent.add((V20S3fPkt17) pkt); }
    }
    public static final class V20Player17 {
        public int id;
        public V20NetHandler17 playerNetServerHandler = new V20NetHandler17();
        public V20Player17(int id) { this.id = id; }
        public int getEntityId() { return id; }
    }
    public static final class V20Server17 {
        public final File anvilFile;
        public V20Server17(File anvilFile) { this.anvilFile = anvilFile; }
    }
    public static final class V20Shaped17 {
        public final int recipeWidth;
        public final int recipeHeight;
        public final V13Stack17[] recipeItems;
        public V20Shaped17(int w, int h, V13Stack17[] items) {
            this.recipeWidth = w; this.recipeHeight = h; this.recipeItems = items;
        }
    }

    private static void testJeiDefaultsSenderDeferralAndServerRef(Path tmp) throws Exception {
        VesselSuite suite = VesselSuite.getInstance();
        suite.resetForTest();
        FakeCraftingManager.reset();
        String cPl = V20Player17.class.getName().replace('.', '/');
        String cNh = V20NetHandler17.class.getName().replace('.', '/');
        String cS3f = V20S3fPkt17.class.getName().replace('.', '/');
        String cCm = FakeCraftingManager.class.getName().replace('.', '/');
        String cSh = V20Shaped17.class.getName().replace('.', '/');
        String cIt = V13Item17.class.getName().replace('.', '/');
        String cStk = V13Stack17.class.getName().replace('.', '/');
        String cSrv = V20Server17.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] {
                { "net/minecraft/entity/Entity", cPl },
                { "net/minecraft/entity/player/EntityPlayerMP", cPl },
                { "net/minecraft/network/NetHandlerPlayServer", cNh },
                { "net/minecraft/network/Packet", "java/lang/Object" },
                { "net/minecraft/network/play/server/S3FPacketCustomPayload", cS3f },
                { "net/minecraft/item/crafting/CraftingManager", cCm },
                { "net/minecraft/item/crafting/ShapedRecipes", cSh },
                { "net/minecraft/item/Item", cIt },
                { "net/minecraft/item/ItemStack", cStk },
                { "net/minecraft/server/MinecraftServer", cSrv },
            },
            new String[][] {
                { "net/minecraft/entity/player/EntityPlayerMP", "playerNetServerHandler", "playerNetServerHandler", "L" + cNh + ";" },
                { "net/minecraft/item/crafting/ShapedRecipes", "recipeWidth", "recipeWidth", "I" },
                { "net/minecraft/item/crafting/ShapedRecipes", "recipeHeight", "recipeHeight", "I" },
                { "net/minecraft/item/crafting/ShapedRecipes", "recipeItems", "recipeItems", "[L" + cStk + ";" },
                { "net/minecraft/server/MinecraftServer", "anvilFile", "anvilFile", "Ljava/io/File;" },
            },
            new String[][] {
                { "net/minecraft/entity/Entity", "getEntityId", "()I", "getEntityId", "()I" },
                { "net/minecraft/network/NetHandlerPlayServer", "sendPacket", "(Lnet/minecraft/network/Packet;)V", "sendPacket", "(Ljava/lang/Object;)V" },
                { "net/minecraft/network/play/server/S3FPacketCustomPayload", "<init>", "(Ljava/lang/String;[B)V", "<init>", "(Ljava/lang/String;[B)V" },
                { "net/minecraft/item/crafting/CraftingManager", "getInstance", "()Lnet/minecraft/item/crafting/CraftingManager;", "a", "()L" + cCm + ";" },
                { "net/minecraft/item/crafting/CraftingManager", "getRecipeList", "()Ljava/util/List;", "b", "()Ljava/util/List;" },
                { "net/minecraft/item/ItemStack", "getItem", "()Lnet/minecraft/item/Item;", "getItem", "()L" + cIt + ";" },
            }
        );

        // Stock integrated adapter installs non-null default JEI resolver & S2C sender, clears on uninstall.
        HostCoreRuntime rtInt = new HostCoreRuntime(new MockBackend(), tmp.resolve("v20-17-int"), HostAbi.MC_1_7_10, true, false, false);
        rtInt.loadMappings(mv);
        MinecraftAdapter17 adInt = new MinecraftAdapter17(rtInt);
        final V13Item17 plank = new V13Item17("minecraft:planks");
        adInt.setItemIdLookup(new MinecraftAdapter17.ItemIdLookup() {
            @Override public String idOf(Object item) { return item instanceof V13Item17 ? ((V13Item17) item).id : null; }
        });
        FakeCraftingManager.INSTANCE.b.add(new V20Shaped17(1, 2, new V13Stack17[] { new V13Stack17(plank, 1), new V13Stack17(plank, 1) }));
        try {
            check(rtInt.jeiRecipeResolver() == null, "1.7.10 resolver null before install");
            check(rtInt.netS2cSender() == null, "1.7.10 netS2cSender null before install");
            adInt.install();
            adInt.bindClassLoader(MinecraftAdapter17Test.class.getClassLoader());
            check(rtInt.jeiRecipeResolver() != null, "1.7.10 stock install registers default JEI resolver");
            check(rtInt.netS2cSender() != null, "1.7.10 stock install registers default NetS2cSender");
            check(rtInt.init(0L), "1.7.10 int init");

            HostCoreRuntime.ResolvedJeiRecipe rec = rtInt.jeiRecipeResolver().resolveRecipe(
                0, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING);
            check(rec != null && rec.width == 1 && rec.height == 2 && rec.slots.length == 2,
                "1.7.10 default resolver reads CraftingManager shaped recipe");
            check(rtInt.jeiRecipeResolver().resolveRecipe(99, 0L, VanillaJeiTransferBridge.VanillaMenuLayout.CRAFTING) == null,
                "1.7.10 default resolver returns null for absent recipe");

            // Before local player ID publication (localPid == 0), only recipient 0 routes locally.
            byte[] payload = new byte[] { 10, 1, 2, 3 };
            check(!rtInt.sendNetS2c(11L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, payload),
                "1.7.10 integrated rejects non-zero recipient before localPid is published");
            check(rtInt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL) == null,
                "1.7.10 integrated does not enqueue remote recipient locally");
            check(rtInt.sendNetS2c(0L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, payload),
                "1.7.10 integrated allows explicit recipient 0 locally");
            check(rtInt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL) != null,
                "1.7.10 integrated recipient 0 popped once");

            // Once localPid is published, matching localPid routes once; other IDs do not.
            rtInt.hostFrame().putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, 11L);
            check(rtInt.sendNetS2c(11L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, payload),
                "1.7.10 integrated sendNetS2c succeeds for localPid");
            byte[] got = rtInt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL);
            check(got != null && got.length == 4, "1.7.10 integrated S2C popped once");
            check(rtInt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL) == null,
                "1.7.10 integrated S2C does not double-push");
            check(!rtInt.sendNetS2c(12L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, payload),
                "1.7.10 integrated does not route non-matching recipient 12 locally");
            check(rtInt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL) == null,
                "1.7.10 integrated local queue remains empty for recipient 12");

            // onWorldBeforeChunksLoad clears pending drops on new server instance for same save, preserves on same server.
            Path saves = tmp.resolve("v20-17-saves");
            Files.createDirectories(saves.resolve("world"));
            V20Server17 srv1 = new V20Server17(saves.toFile());
            V20Server17 srv2 = new V20Server17(saves.toFile());
            adInt.onWorldBeforeChunksLoad(srv1, "world");
            long keyBits = HostWorldActions.packItemKey(Xxh64.hash("unknown:v20_drop"), 0);
            byte[] drop = HostWorldActions.encodeDropItems(0, 0, 1, 64, 1, keyBits, 1L);
            adInt.onServerCommand(HostAbi.CMD_DROP_ITEMS, 0, drop, 0, drop.length);
            check(adInt.worldActions().pendingDropCount() >= 1, "1.7.10 drop queued on srv1");
            adInt.onWorldBeforeChunksLoad(srv1, "world");
            check(adInt.worldActions().pendingDropCount() >= 1, "1.7.10 same server preserves pending drops");
            adInt.onWorldBeforeChunksLoad(srv2, "world");
            checkEq(0L, adInt.worldActions().pendingDropCount(),
                "1.7.10 new server instance clears pending drops for same save");

            // Sender ID mutation between off-thread enqueue and server-tick execution is rejected.
            rtInt.hostFrame().putLong(HostAbi.HF_LOCAL_PLAYER_ENTITY, 33L);
            adInt.onServerTick(srv2);
            final V20Player17 mutP = new V20Player17(33);
            final byte[] c2s = new VanillaJeiTransferBridge.JeiTransferC2sV2(
                33L, 1, 0, 0, 0L, VanillaJeiTransferBridge.TransferMode.CRAFT_ONE, false).encode();
            Thread netty = new Thread(new Runnable() {
                @Override public void run() {
                    adInt.handleJeiTransferPayload(mutP, c2s, 0, c2s.length);
                }
            }, "v20-17-netty");
            netty.start();
            netty.join(HostSuite.HANG_SECONDS * 1_000L);
            mutP.id = 44; // mutate before server tick
            adInt.onServerTick(srv2);
            byte[] s2cMut = rtInt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL);
            check(s2cMut != null && VanillaJeiTransferBridge.JeiTransferResultS2c.decode(s2cMut).status
                == VanillaJeiTransferBridge.JeiTransferStatus.INVALID_REQUEST,
                "1.7.10 rejects deferred JEI transfer when sender ID changes");

            adInt.uninstall();
            check(rtInt.jeiRecipeResolver() == null, "1.7.10 uninstall clears default JEI resolver");
            check(rtInt.netS2cSender() == null, "1.7.10 uninstall clears default NetS2cSender");
        } finally {
            adInt.uninstall();
            rtInt.shutdown();
            FakeCraftingManager.reset();
        }

        // Dedicated server S2C routes via S3FPacketCustomPayload when bound, fails closed on null sender.
        HostCoreRuntime rtDed = new HostCoreRuntime(new MockBackend(), tmp.resolve("v20-17-ded"), HostAbi.MC_1_7_10, true, false, true);
        rtDed.loadMappings(mv);
        MinecraftAdapter17 adDed = new MinecraftAdapter17(rtDed);
        try {
            adDed.install();
            check(rtDed.init(0L), "1.7.10 ded init");
            V20Player17 victim = new V20Player17(77);
            adDed.onPlayerJoin(victim);
            byte[] pkt = new byte[] { 1, 2, 3, 4 };
            check(rtDed.sendNetS2c(77L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, pkt),
                "1.7.10 dedicated sendNetS2c routes via NetHandlerPlayServer");
            checkEq(1L, victim.playerNetServerHandler.sent.size(), "1.7.10 S3FPacketCustomPayload delivered");
            check(VanillaJeiTransferBridge.CHANNEL_LEGACY_17.equals(victim.playerNetServerHandler.sent.get(0).channel),
                "1.7.10 S3F translates recipe_transfer to 1.7.10 wire alias");
            check(rtDed.sendNetS2c(77L, VanillaJeiTransferBridge.UTILITY_CHANNEL, pkt),
                "1.7.10 dedicated sendNetS2c routes utility channel");
            check(VanillaJeiTransferBridge.UTILITY_CHANNEL_LEGACY_17.equals(victim.playerNetServerHandler.sent.get(1).channel),
                "1.7.10 S3F translates jei_utility to 1.7.10 wire alias");
            check(!rtDed.sendNetS2c(77L, VanillaJeiTransferBridge.CHANNEL_LEGACY_17, pkt),
                "1.7.10 dedicated sendNetS2c rejects reserved wire alias as canonical input");
            check(hasDiag(rtDed.diagnostics(), "MC17_NET_S2C_INVALID_FRAME"),
                "1.7.10 S3F logs MC17_NET_S2C_INVALID_FRAME for reserved alias");
            check(rtDed.sendNetS2c(77L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL,
                new byte[VanillaJeiTransferBridge.LEGACY_17_MAX_PAYLOAD_BYTES]),
                "1.7.10 dedicated sendNetS2c accepts max 65535 B S3F payload");
            check(!rtDed.sendNetS2c(77L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL,
                new byte[VanillaJeiTransferBridge.LEGACY_17_MAX_PAYLOAD_BYTES + 1]),
                "1.7.10 dedicated sendNetS2c rejects 65536 B S3F payload");

            byte[] spoof = new VanillaJeiTransferBridge.JeiTransferC2sV2(
                77L, 1, 0, 0, 0L, VanillaJeiTransferBridge.TransferMode.CRAFT_ONE, false).encode();
            VanillaJeiTransferBridge.TransferResult res = adDed.handleJeiTransferPayload(null, spoof, 0, spoof.length);
            check(res != null && res.status == VanillaJeiTransferBridge.JeiTransferStatus.INVALID_REQUEST,
                "1.7.10 dedicated server rejects null-sender transfer without resolving from payload");
        } finally {
            adDed.uninstall();
            rtDed.shutdown();
        }

        // Dedicated server with unmapped S3F handles logs MC17_NET_S2C_UNBOUND and returns false.
        HostCoreRuntime rtUn = new HostCoreRuntime(new MockBackend(), tmp.resolve("v20-17-un"), HostAbi.MC_1_7_10, true, false, true);
        byte[] mvMin = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] { { "net/minecraft/entity/Entity", cPl } },
            new String[0][],
            new String[][] { { "net/minecraft/entity/Entity", "getEntityId", "()I", "getEntityId", "()I" } }
        );
        rtUn.loadMappings(mvMin);
        MinecraftAdapter17 adUn = new MinecraftAdapter17(rtUn);
        try {
            adUn.install();
            check(rtUn.init(0L), "1.7.10 un init");
            adUn.onPlayerJoin(new V20Player17(88));
            check(!rtUn.sendNetS2c(88L, VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL, new byte[] { 1 }),
                "1.7.10 dedicated sendNetS2c returns false when unmapped");
            boolean sawUnbound = false;
            for (HostDiagRing.Entry e : rtUn.diagnostics().snapshot()) {
                if ("MC17_NET_S2C_UNBOUND".equals(e.code())) { sawUnbound = true; break; }
            }
            check(sawUnbound, "1.7.10 logs MC17_NET_S2C_UNBOUND instead of silently dropping");
        } finally {
            adUn.uninstall();
            rtUn.shutdown();
            suite.resetForTest();
        }
    }

    public static final class V29Aabb17 {
        public double a, b, c, d, e, f;
        public V29Aabb17(double a, double b, double c, double d, double e, double f) {
            this.a = a; this.b = b; this.c = c; this.d = d; this.e = e; this.f = f;
        }
    }
    public static final class V29Potion17 {
        public static final V29Potion17 r = new V29Potion17();
    }
    public static final class V29Entity17 {
        public V29Aabb17 C;
        public boolean ak;
        public double s, t, u;
        public boolean nightVision;
        public boolean a(V29Potion17 p) { return p == V29Potion17.r && nightVision; }
    }
    public static final class V29Tile17 {
        public int c, d, e;
        public V29Tile17(int x, int y, int z) { this.c = x; this.d = y; this.e = z; }
    }
    public static final class V29Provider17 {
        public int i;
    }
    public static final class V29World17 {
        public V29Provider17 t = new V29Provider17();
        public int q;
        public long time = 6000L;
        public float rain;
        public float thunder;
        public long J() { return time; }
        public float j(float pt) { return rain; }
        public float h(float pt) { return thunder; }
    }
    public static final class V29Settings17 {
        public int c = 12;
        public float aG = 0.5f;
    }
    public static final class V29Chunk17 {
        public V29World17 d;
        public int g;
        public int h;
    }
    public static final class V29Mc17 {
        public V29World17 f = new V29World17();
        public V29Entity17 h = new V29Entity17();
        public V29Settings17 u = new V29Settings17();
    }

    private static void testVesselReadersRenderDistAndCleanup(Path tmp) throws Exception {
        VesselSuite suite = VesselSuite.getInstance();
        suite.resetForTest();
        String cMc = V29Mc17.class.getName().replace('.', '/');
        String cW = V29World17.class.getName().replace('.', '/');
        String cP = V29Provider17.class.getName().replace('.', '/');
        String cS = V29Settings17.class.getName().replace('.', '/');
        String cE = V29Entity17.class.getName().replace('.', '/');
        String cBb = V29Aabb17.class.getName().replace('.', '/');
        String cTe = V29Tile17.class.getName().replace('.', '/');
        String cPot = V29Potion17.class.getName().replace('.', '/');
        String cCh = V29Chunk17.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] {
                { "net/minecraft/client/Minecraft", cMc },
                { "net/minecraft/world/World", cW },
                { "net/minecraft/world/WorldProvider", cP },
                { "net/minecraft/client/settings/GameSettings", cS },
                { "net/minecraft/entity/Entity", cE },
                { "net/minecraft/entity/EntityLivingBase", cE },
                { "net/minecraft/entity/player/EntityPlayer", cE },
                { "net/minecraft/util/AxisAlignedBB", cBb },
                { "net/minecraft/tileentity/TileEntity", cTe },
                { "net/minecraft/potion/Potion", cPot },
                { "net/minecraft/world/chunk/Chunk", cCh },
            },
            new String[][] {
                { "net/minecraft/client/Minecraft", "theWorld", "f", "L" + cW + ";" },
                { "net/minecraft/client/Minecraft", "thePlayer", "h", "L" + cE + ";" },
                { "net/minecraft/client/Minecraft", "gameSettings", "u", "L" + cS + ";" },
                { "net/minecraft/client/settings/GameSettings", "renderDistanceChunks", "c", "I" },
                { "net/minecraft/client/settings/GameSettings", "gammaSetting", "aG", "F" },
                { "net/minecraft/world/World", "provider", "t", "L" + cP + ";" },
                { "net/minecraft/world/World", "lastLightningBolt", "q", "I" },
                { "net/minecraft/world/WorldProvider", "dimensionId", "i", "I" },
                { "net/minecraft/entity/Entity", "boundingBox", "C", "L" + cBb + ";" },
                { "net/minecraft/entity/Entity", "ignoreFrustumCheck", "ak", "Z" },
                { "net/minecraft/entity/Entity", "posX", "s", "D" },
                { "net/minecraft/entity/Entity", "posY", "t", "D" },
                { "net/minecraft/entity/Entity", "posZ", "u", "D" },
                { "net/minecraft/util/AxisAlignedBB", "minX", "a", "D" },
                { "net/minecraft/util/AxisAlignedBB", "minY", "b", "D" },
                { "net/minecraft/util/AxisAlignedBB", "minZ", "c", "D" },
                { "net/minecraft/util/AxisAlignedBB", "maxX", "d", "D" },
                { "net/minecraft/util/AxisAlignedBB", "maxY", "e", "D" },
                { "net/minecraft/util/AxisAlignedBB", "maxZ", "f", "D" },
                { "net/minecraft/tileentity/TileEntity", "xCoord", "c", "I" },
                { "net/minecraft/tileentity/TileEntity", "yCoord", "d", "I" },
                { "net/minecraft/tileentity/TileEntity", "zCoord", "e", "I" },
                { "net/minecraft/potion/Potion", "nightVision", "r", "L" + cPot + ";" },
                { "net/minecraft/world/chunk/Chunk", "worldObj", "d", "L" + cW + ";" },
                { "net/minecraft/world/chunk/Chunk", "xPosition", "g", "I" },
                { "net/minecraft/world/chunk/Chunk", "zPosition", "h", "I" },
            },
            new String[][] {
                { "net/minecraft/world/World", "getWorldTime", "()J", "J", "()J" },
                { "net/minecraft/world/World", "getRainStrength", "(F)F", "j", "(F)F" },
                { "net/minecraft/world/World", "getWeightedThunderStrength", "(F)F", "h", "(F)F" },
                { "net/minecraft/entity/EntityLivingBase", "isPotionActive", "(Lnet/minecraft/potion/Potion;)Z", "a", "(L" + cPot + ";)Z" },
            }
        );
        HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmp.resolve("v29-17"), HostAbi.MC_1_7_10, true, false, false);
        rt.loadMappings(mv);
        MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
        try {
            ad.install();
            V29Mc17 mc = new V29Mc17();
            ad.onInit(mc, HostAbi.MC_1_7_10);

            VesselSuite.EntityAabbReader er = suite.entityAabbReader();
            VesselSuite.BlockEntityPosReader ber = suite.blockEntityPosReader();
            VesselSuite.LightmapKeyProvider lmp = suite.lightmapKeyProvider();
            check(er != null, "1.7.10 onInit binds EntityAabbReader");
            check(ber != null, "1.7.10 onInit binds BlockEntityPosReader");
            check(lmp != null, "1.7.10 onInit binds LightmapKeyProvider");

            V29Entity17 ent = new V29Entity17();
            ent.C = new V29Aabb17(1, 2, 3, 4, 5, 6);
            ent.s = 20; ent.t = 70; ent.u = -10;
            double[] out = new double[6];
            check(er.readEntityAabb(ent, out), "1.7.10 reads normal AABB");
            check(out[0] == 0.5d && out[1] == 1.5d && out[2] == 2.5d
                && out[3] == 4.5d && out[4] == 5.5d && out[5] == 6.5d, "1.7.10 AABB inflated by +0.5d");
            ent.ak = true;
            check(!er.readEntityAabb(ent, out), "1.7.10 ignoreFrustumCheck fails open");
            checkEq(VesselPatchHooks.CULL_FLAG_ALWAYS_VISIBLE, er.readCullFlags(ent), "1.7.10 ignoreFrustumCheck cull flag");
            ent.ak = false;
            ent.C = null;
            check(er.readEntityAabb(ent, out) && out[0] == 18.0d && out[3] == 22.0d, "1.7.10 null AABB fallback [x-2..x+2]");
            ent.C = new V29Aabb17(Double.NaN, 0, 0, 1, 1, 1);
            check(er.readEntityAabb(ent, out) && out[1] == 68.0d && out[4] == 72.0d, "1.7.10 NaN AABB fallback [x-2..x+2]");

            int[] pos = new int[3];
            check(ber.readBlockEntityPos(new V29Tile17(10, 64, -5), pos), "1.7.10 reads TileEntity pos");
            check(pos[0] == 10 && pos[1] == 64 && pos[2] == -5, "1.7.10 TileEntity pos matches");

            long[] k0 = new long[1];
            long[] k1 = new long[1];
            check(lmp.readLightmapEnvKey(0.25f, k0), "1.7.10 lightmap key valid");
            mc.u.aG = 1.0f;
            check(lmp.readLightmapEnvKey(0.25f, k1) && k0[0] != k1[0], "1.7.10 gamma change alters lightmap key");
            mc.f.q = 2;
            check(!lmp.readLightmapEnvKey(0.25f, k1), "1.7.10 skyFlash > 0 fails open");

            // RenderFrameSync receives renderDistanceChunks * 16.0f.
            check(Math.abs(rt.renderFrameSync().getRenderDistanceBlocks() - 192.0f) < 1.0e-5f,
                "1.7.10 RenderFrameSync renderDistanceBlocks == 192");
            check(Math.abs(rt.hostFrame().getFloat(HostAbi.HF_RENDER_DISTANCE) - 192.0f) < 1.0e-5f,
                "1.7.10 HF_RENDER_DISTANCE == 192");

            // onFrameBegin & onChunkUnload forward to VesselSuite.
            final AtomicInteger fb = new AtomicInteger();
            final AtomicInteger cu = new AtomicInteger();
            suite.registerSubsystem("v29-17-l", new VesselSuite.LifecycleListener() {
                @Override public void onFrameBegin(int d, double x, double y, double z, float yaw, float p, float f, float a, float n, float far, long idx) { fb.incrementAndGet(); }
                @Override public void onChunkUnload(int d, int cx, int cz) { cu.incrementAndGet(); }
            });
            ad.onFrameBegin(mc);
            V29Chunk17 ch = new V29Chunk17();
            ch.d = mc.f; ch.g = 3; ch.h = -4;
            ad.onChunkUnload(ch);
            checkEq(1L, fb.get(), "1.7.10 onFrameBegin forwards to VesselSuite");
            checkEq(1L, cu.get(), "1.7.10 onChunkUnload forwards to VesselSuite");

            // uninstall clears bound readers cleanly.
            ad.uninstall();
            check(suite.entityAabbReader() == null, "1.7.10 uninstall clears EntityAabbReader");
            check(suite.blockEntityPosReader() == null, "1.7.10 uninstall clears BlockEntityPosReader");
            check(suite.lightmapKeyProvider() == null, "1.7.10 uninstall clears LightmapKeyProvider");
        } finally {
            ad.uninstall();
            rt.shutdown();
            suite.resetForTest();
        }

        // Missing optional gamma handle: boot succeeds and lightmap provider fails open.
        byte[] mvMin = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] { { "net/minecraft/client/Minecraft", cMc } },
            new String[0][],
            new String[0][]
        );
        HostCoreRuntime rtMin = new HostCoreRuntime(new MockBackend(), tmp.resolve("v29-17-min"), HostAbi.MC_1_7_10, true, false, false);
        rtMin.loadMappings(mvMin);
        MinecraftAdapter17 adMin = new MinecraftAdapter17(rtMin);
        try {
            adMin.install();
            adMin.onInit(new V29Mc17(), HostAbi.MC_1_7_10);
            check(suite.entityAabbReader() == null, "1.7.10 unmapped AABB skips EntityAabbReader");
            check(suite.lightmapKeyProvider() != null && !suite.lightmapKeyProvider().readLightmapEnvKey(0.0f, new long[1]),
                "1.7.10 missing lightmap handles fail open");
        } finally {
            adMin.uninstall();
            rtMin.shutdown();
            suite.resetForTest();
        }
    }

    private static int u16(byte[] b, int o) { return ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF); }
    private static int i32be(byte[] b, int o) {
        return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) { throw new AssertionError("FAIL: " + msg); }
    }

    private static void checkEq(long expected, long actual, String msg) {
        checks++;
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void expectThrows(Class<? extends Throwable> expected, String label, ThrowingRunnable r) {
        checks++;
        try {
            r.run();
        } catch (Throwable t) {
            if (expected.isInstance(t)) { return; }
            throw new AssertionError(label + ": expected " + expected.getName() + ", got " + t, t);
        }
        throw new AssertionError(label + ": expected " + expected.getName() + " but nothing thrown");
    }

    public static final class V46Potion17 {
        public static final V46Potion17[] potionTypes = new V46Potion17[32];
        static {
            potionTypes[1] = new V46Potion17(1);
            potionTypes[24] = new V46Potion17(24);
        }
        public final int id;
        public V46Potion17(int id) { this.id = id; }
    }

    public static final class V46PotionEffect17 {
        public final int id;
        public final int duration;
        public final int amplifier;
        public final boolean ambient;
        public V46PotionEffect17(int id, int duration, int amplifier, boolean ambient) {
            this.id = id;
            this.duration = duration;
            this.amplifier = amplifier;
            this.ambient = ambient;
        }
    }

    public static class V46Entity17 {
        public final int entityId;
        public V46Entity17(int entityId) { this.entityId = entityId; }
        public int getEntityId() { return entityId; }
    }

    public static final class V46Living17 extends V46Entity17 {
        public final List<V46PotionEffect17> added = new ArrayList<V46PotionEffect17>();
        public final List<Integer> removed = new ArrayList<Integer>();
        public V46Living17(int entityId) { super(entityId); }
        public void addPotionEffect(V46PotionEffect17 eff) { added.add(eff); }
        public void removePotionEffect(int id) { removed.add(Integer.valueOf(id)); }
    }

    public static final class V46World17 {
        public final List<V46Entity17> entities = new ArrayList<V46Entity17>();
        public V46Entity17 getEntityByID(int id) {
            for (int i = 0; i < entities.size(); i++) {
                V46Entity17 e = entities.get(i);
                if (e.entityId == id) { return e; }
            }
            return null;
        }
    }

    public static final class V46Server17 {
        public final V46World17[] worldServers;
        public V46Server17(V46World17 world) { this.worldServers = new V46World17[] { world }; }
    }

    private static byte[] encodeEffectSync17(int entityId, int effectId, int amp, int flags, int duration) {
        byte[] p = new byte[HostCoreRuntime.CMD_EFFECT_SYNC_BYTES];
        Xxh64.putLe32(p, 0, entityId);
        p[4] = (byte) (effectId & 0xFF);
        p[5] = (byte) ((effectId >>> 8) & 0xFF);
        p[6] = (byte) (amp & 0xFF);
        p[7] = (byte) (flags & 0xFF);
        Xxh64.putLe32(p, 8, duration);
        return p;
    }

    private static void testCommandExecAndEffectSync(Path tmpRoot) throws Exception {
        // 1. Unbound mappings: CMD_EFFECT_SYNC is handled (returns true, no CMD_SERVER_UNHANDLED).
        MockBackend bEmpty = new MockBackend();
        HostCoreRuntime rtEmpty = new HostCoreRuntime(bEmpty, tmpRoot.resolve("v46-17-empty"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rtEmpty.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_7_10, Collections.<MvEntry>emptyList()));
            MinecraftAdapter17 adEmpty = new MinecraftAdapter17(rtEmpty);
            rtEmpty.setServerCommandListener(adEmpty);
            byte[] payload = encodeEffectSync17(42, 1, 0, 3, 200);
            byte[] rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EFFECT_SYNC, 0, payload, 0, payload.length);
            check(rtEmpty.rings().serverCmd.tryPush(rec, 0, rec.length), "v46-17: push CMD_EFFECT_SYNC");
            rtEmpty.drainServerCommands();
            boolean sawUnhandled = false;
            for (HostDiagRing.Entry e : rtEmpty.diagnostics().snapshot()) {
                if ("CMD_SERVER_UNHANDLED".equals(e.code())) { sawUnhandled = true; }
            }
            check(!sawUnhandled, "v46-17: CMD_EFFECT_SYNC handled without CMD_SERVER_UNHANDLED");
            check(!adEmpty.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, new byte[4], 0, 4),
                "v46-17: short CMD_EFFECT_SYNC rejected");
        } finally {
            rtEmpty.shutdown();
        }

        // 2. Bound synthetic 1.7.10 stubs: add/remove vanilla & custom effects + onCommandExec.
        String cEnt = V46Entity17.class.getName().replace('.', '/');
        String cLiv = V46Living17.class.getName().replace('.', '/');
        String cPot = V46Potion17.class.getName().replace('.', '/');
        String cPe = V46PotionEffect17.class.getName().replace('.', '/');
        String cWld = V46World17.class.getName().replace('.', '/');
        String cSrv = V46Server17.class.getName().replace('.', '/');
        List<MvEntry> es = new ArrayList<MvEntry>();
        addClass(es, "net/minecraft/entity/Entity", cEnt);
        addClass(es, "net/minecraft/entity/EntityLivingBase", cLiv);
        addClass(es, "net/minecraft/potion/Potion", cPot);
        addClass(es, "net/minecraft/potion/PotionEffect", cPe);
        addClass(es, "net/minecraft/world/World", cWld);
        addClass(es, "net/minecraft/server/MinecraftServer", cSrv);
        addMethod(es, "net/minecraft/entity/Entity", "getEntityId", "()I", "getEntityId", "()I");
        addMethod(es, "net/minecraft/entity/EntityLivingBase", "addPotionEffect",
            "(Lnet/minecraft/potion/PotionEffect;)V", "addPotionEffect", "(L" + cPe + ";)V");
        addMethod(es, "net/minecraft/entity/EntityLivingBase", "removePotionEffect", "(I)V", "removePotionEffect", "(I)V");
        addField(es, "net/minecraft/potion/Potion", "potionTypes", "potionTypes", "[L" + cPot + ";");
        addField(es, "net/minecraft/potion/Potion", "id", "id", "I");
        addField(es, "net/minecraft/server/MinecraftServer", "worldServers", "worldServers", "[L" + cWld + ";");
        addMethod(es, "net/minecraft/world/World", "getEntityByID",
            "(I)Lnet/minecraft/entity/Entity;", "getEntityByID", "(I)L" + cEnt + ";");

        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_COMMAND_EXEC;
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
                }
                return 0;
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(b, tmpRoot.resolve("v46-17-bound"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_7_10, es));
            rt.init(0L);
            MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
            V46World17 world = new V46World17();
            V46Living17 living = new V46Living17(77);
            world.entities.add(living);
            V46Server17 srv = new V46Server17(world);
            ad.onServerTick(srv);

            // Vanilla add (id=1, amp=2, ambient=1, dur=120)
            byte[] addVan = encodeEffectSync17(77, 1, 2, 1, 120);
            check(ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, addVan, 0, addVan.length), "v46-17: vanilla add handled");
            checkEq(1, living.added.size(), "v46-17: 1 potion added");
            checkEq(1, living.added.get(0).id, "v46-17: added id=1");
            checkEq(120, living.added.get(0).duration, "v46-17: added dur=120");
            checkEq(2, living.added.get(0).amplifier, "v46-17: added amp=2");
            check(living.added.get(0).ambient, "v46-17: added ambient=true");

            // Custom add (wireId=1000 -> slot 24)
            ad.registerCustomEffect(1000, V46Potion17.potionTypes[24]);
            byte[] addCus = encodeEffectSync17(77, 1000, 1, 0, 60);
            check(ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, addCus, 0, addCus.length), "v46-17: custom add handled");
            checkEq(2, living.added.size(), "v46-17: 2 potions added");
            checkEq(24, living.added.get(1).id, "v46-17: custom mapped to slot 24");

            // Remove (dur=0)
            byte[] remVan = encodeEffectSync17(77, 1, 0, 0, 0);
            check(ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, remVan, 0, remVan.length), "v46-17: remove handled");
            checkEq(1, living.removed.size(), "v46-17: 1 potion removed");
            checkEq(1, living.removed.get(0).intValue(), "v46-17: removed id=1");

            // Missing entity fails closed cleanly.
            byte[] miss = encodeEffectSync17(999, 1, 0, 0, 50);
            check(ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, miss, 0, miss.length), "v46-17: missing entity handled");
            checkEq(2, living.added.size(), "v46-17: missing entity did not add");

            // onCommandExec strips '/' and zeroes HF_STATUS_LEN.
            ad.onCommandExec(living, "/ember ping", HostAbi.MC_1_7_10);
            checkEq(77L, seenActor[0], "v46-17: command senderId == 77");
            check("ember ping".equals(seenCmd[0]), "v46-17: command text stripped '/'");
            checkEq(0, rt.hostFrame().getInt(HostAbi.HF_STATUS_LEN), "v46-17: HF_STATUS_LEN zeroed");
        } finally {
            rt.shutdown();
        }
    }

    public static final class V60Vec3_17 {
        public final double xCoord, yCoord, zCoord;
        public V60Vec3_17(double x, double y, double z) { this.xCoord = x; this.yCoord = y; this.zCoord = z; }
    }
    public static final class V60Er17 {
        public float fogColorRed = 0.2f;
        public float fogColorGreen = 0.4f;
        public float fogColorBlue = 0.6f;
    }
    public static class V60Potion17 {
        public static final V60Potion17[] potionTypes = new V60Potion17[32];
        static {
            potionTypes[1] = new V60Potion17(1, false, 0x7CAFC6);
        }
        public final int id;
        protected V60Potion17(int id, boolean bad, int color) { this.id = id; }
    }
    public static final class V60Pe17 {
        public final int id;
        public V60Pe17(int id, int dur, int amp, boolean amb) { this.id = id; }
    }
    public static class V60Ent17 {
        public final int entityId;
        public V60Ent17(int id) { this.entityId = id; }
        public int getEntityId() { return entityId; }
    }
    public static final class V60Liv17 extends V60Ent17 {
        public final List<Integer> added = new ArrayList<Integer>();
        public final List<Integer> removedClient = new ArrayList<Integer>();
        public final List<Integer> removedServer = new ArrayList<Integer>();
        public final Map<Integer, Object> map = new HashMap<Integer, Object>();
        public V60Liv17(int id) { super(id); }
        protected void onAdded(V60Pe17 p) {}
        public void addEff(V60Pe17 p) { added.add(Integer.valueOf(p.id)); }
        public void remClient(int id) { map.remove(Integer.valueOf(id)); removedClient.add(Integer.valueOf(id)); }
        public void remServer(int id) {
            V60Pe17 pe = (V60Pe17) map.remove(Integer.valueOf(id));
            if (pe != null) { onAdded(pe); }
            removedServer.add(Integer.valueOf(id));
        }
    }
    public static final class V60ProxyBlk17 {
        public final int marrowDefId;
        public V60ProxyBlk17(int id) { this.marrowDefId = id; }
    }
    public static final class V60World17 {
        public boolean isRemote;
        public Object block;
        public final List<V60Ent17> entities = new ArrayList<V60Ent17>();
        public V60Vec3_17 getSkyColor(V60Ent17 e, float pt) { return new V60Vec3_17(0.15, 0.35, 0.85); }
        public Object getBlock(int x, int y, int z) { return block; }
        public V60Ent17 getEntityByID(int id) {
            for (V60Ent17 e : entities) { if (e.entityId == id) { return e; } }
            return null;
        }
    }
    public static final class V60Mc17 {
        public final V60World17 theWorld = new V60World17();
        public final V60Er17 entityRenderer = new V60Er17();
        public final V60Ent17 renderViewEntity = new V60Ent17(1);
    }
    public static final class V60Srv17 {
        public final V60World17[] worldServers;
        public V60Srv17(V60World17 w) { this.worldServers = new V60World17[] { w }; }
    }

    private static byte[] buildMcntEffects17(String[] ids, long[] hashes) {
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
            Xxh64.putLe32(raw, at + 16, 0xFF3399FF);
        }
        return raw;
    }

    private static void testFogSkyEffectsAndBlockInteractDefId(Path tmpRoot) throws Exception {
        ProxyEntityFactory.resetForTest();
        for (int i = 24; i < 32; i++) { V60Potion17.potionTypes[i] = null; }
        try {
            String cMc = V60Mc17.class.getName().replace('.', '/');
            String cEr = V60Er17.class.getName().replace('.', '/');
            String cV3 = V60Vec3_17.class.getName().replace('.', '/');
            String cPot = V60Potion17.class.getName().replace('.', '/');
            String cPe = V60Pe17.class.getName().replace('.', '/');
            String cEnt = V60Ent17.class.getName().replace('.', '/');
            String cLiv = V60Liv17.class.getName().replace('.', '/');
            String cWld = V60World17.class.getName().replace('.', '/');
            String cSrv = V60Srv17.class.getName().replace('.', '/');
            String cBlk = Object.class.getName().replace('.', '/');
            List<MvEntry> es = new ArrayList<MvEntry>();
            addClass(es, "net/minecraft/client/Minecraft", cMc);
            addClass(es, "net/minecraft/client/renderer/EntityRenderer", cEr);
            addClass(es, "net/minecraft/util/Vec3", cV3);
            addClass(es, "net/minecraft/potion/Potion", cPot);
            addClass(es, "net/minecraft/potion/PotionEffect", cPe);
            addClass(es, "net/minecraft/entity/Entity", cEnt);
            addClass(es, "net/minecraft/entity/EntityLivingBase", cLiv);
            addClass(es, "net/minecraft/world/World", cWld);
            addClass(es, "net/minecraft/server/MinecraftServer", cSrv);
            addClass(es, "net/minecraft/block/Block", cBlk);
            addField(es, "net/minecraft/client/Minecraft", "theWorld", "theWorld", "L" + cWld + ";");
            addField(es, "net/minecraft/client/Minecraft", "entityRenderer", "entityRenderer", "L" + cEr + ";");
            addField(es, "net/minecraft/client/Minecraft", "renderViewEntity", "renderViewEntity", "L" + cEnt + ";");
            addField(es, "net/minecraft/client/renderer/EntityRenderer", "fogColorRed", "fogColorRed", "F");
            addField(es, "net/minecraft/client/renderer/EntityRenderer", "fogColorGreen", "fogColorGreen", "F");
            addField(es, "net/minecraft/client/renderer/EntityRenderer", "fogColorBlue", "fogColorBlue", "F");
            addField(es, "net/minecraft/util/Vec3", "xCoord", "xCoord", "D");
            addField(es, "net/minecraft/util/Vec3", "yCoord", "yCoord", "D");
            addField(es, "net/minecraft/util/Vec3", "zCoord", "zCoord", "D");
            addField(es, "net/minecraft/world/World", "isRemote", "isRemote", "Z");
            addMethod(es, "net/minecraft/world/World", "getSkyColor",
                "(Lnet/minecraft/entity/Entity;F)Lnet/minecraft/util/Vec3;", "getSkyColor", "(L" + cEnt + ";F)L" + cV3 + ";");
            addMethod(es, "net/minecraft/world/World", "getBlock",
                "(III)Lnet/minecraft/block/Block;", "getBlock", "(III)L" + cBlk + ";");
            addMethod(es, "net/minecraft/world/World", "getEntityByID",
                "(I)Lnet/minecraft/entity/Entity;", "getEntityByID", "(I)L" + cEnt + ";");
            addField(es, "net/minecraft/server/MinecraftServer", "worldServers", "worldServers", "[L" + cWld + ";");
            addMethod(es, "net/minecraft/entity/Entity", "getEntityId", "()I", "getEntityId", "()I");
            addField(es, "net/minecraft/potion/Potion", "potionTypes", "potionTypes", "[L" + cPot + ";");
            addField(es, "net/minecraft/potion/Potion", "id", "id", "I");
            // Intentionally OMIT addPotionEffect and removePotionEffect to verify fallback bindings!

            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_BLOCK_INTERACT;
            b.clotSections.put(Long.valueOf(HostCoreRuntime.SECT_CONTENT_DEFS),
                buildMcntEffects17(new String[] { "legacy:ember_aura" }, new long[] { 77L }));
            HostCoreRuntime rt = new HostCoreRuntime(b, tmpRoot.resolve("v60-17"), HostAbi.MC_1_7_10, true, false, false);
            try {
                rt.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_7_10, es));
                rt.init(0L);
                MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
                V60Mc17 mc = new V60Mc17();
                V60Liv17 liv = new V60Liv17(51);
                mc.theWorld.entities.add(liv);
                ad.onInit(mc, HostAbi.MC_1_7_10);
                ad.onServerTick(new V60Srv17(mc.theWorld));

                // 1. Fog/sky colors populated in onWorldPre when shaders active.
                rt.shaderGbufferBridge().setEnabled(true);
                ad.onWorldPre(mc.entityRenderer, 0.5f);
                ShaderGbufferBridge.ShaderFrameUniforms u = rt.shaderGbufferBridge().getUniforms();
                check(Float.compare(0.2f, u.fogColor[0]) == 0 && Float.compare(0.6f, u.fogColor[2]) == 0, "v60-17: fogColor synced");
                check(Math.abs(u.skyColor[0] - 0.15f) < 1e-6f && Math.abs(u.skyColor[2] - 0.85f) < 1e-6f, "v60-17: skyColor synced");

                // 2. Custom MCNT effect registered on init + unmapped add/remove bindings resolved (remServer, not remClient).
                check(V60Potion17.potionTypes[24] != null, "v60-17: custom potion registered into slot 24");
                byte[] addCus = encodeEffectSync17(51, 1000, 0, 0, 100);
                check(ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, addCus, 0, addCus.length), "v60-17: custom 1000 handled");
                checkEq(1, liv.added.size(), "v60-17: addPotionEffect bound via unique public fallback");
                checkEq(24, liv.added.get(0).intValue(), "v60-17: custom 1000 mapped to slot 24");
                byte[] remCus = encodeEffectSync17(51, 1000, 0, 0, 0);
                ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, remCus, 0, remCus.length);
                checkEq(0, liv.removedClient.size(), "v60-17: client-only (I)V stub NOT called");
                checkEq(1, liv.removedServer.size(), "v60-17: removePotionEffect (checkcast PotionEffect) called");
                checkEq(24, liv.removedServer.get(0).intValue(), "v60-17: removed slot 24");

                // 3. onBlockInteract resolves ProxyBlock marrowDefId=29 -> wire 30 (and marrowDefId=0 -> wire 1) and deduplicates follow-up.
                mc.theWorld.block = new V60ProxyBlk17(29);
                ad.onBlockInteract(liv, mc.theWorld, null, 7, 64, 8, 1);
                ad.onBlockInteract(29, null, mc.theWorld.block, mc.theWorld, new int[] { 7, 64, 8 }, liv, null, Integer.valueOf(1), HostAbi.MC_1_7_10);
                byte[] rec = new byte[16];
                checkEq(16, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-17: one EV_BLOCK_INTERACT emitted");
                checkEq(30, Xxh64.le32(rec, 12) & WorldEventGate.DEF_ID_MASK, "v60-17: resolved rawDefId=29 -> wire 30");
                checkEq(-1, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-17: follow-up interact deduplicated");

                mc.theWorld.block = new V60ProxyBlk17(0);
                ad.onBlockInteract(liv, mc.theWorld, null, 8, 64, 8, 1);
                ad.onBlockInteract(0, null, mc.theWorld.block, mc.theWorld, new int[] { 8, 64, 8 }, liv, null, Integer.valueOf(1), HostAbi.MC_1_7_10);
                checkEq(16, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-17: rawDefId=0 EV_BLOCK_INTERACT emitted");
                checkEq(1, Xxh64.le32(rec, 12) & WorldEventGate.DEF_ID_MASK, "v60-17: rawDefId=0 -> wire 1");
                checkEq(-1, rt.rings().serverEvent.tryPop(rec, 0, 16), "v60-17: rawDefId=0 follow-up deduplicated");
            } finally {
                rt.shutdown();
            }
        } finally {
            for (int i = 24; i < 32; i++) { V60Potion17.potionTypes[i] = null; }
            ProxyEntityFactory.resetForTest();
        }
    }

    public static final class V79World17 {
        public final boolean isRemote;
        public final List<V79Entity17> loadedEntityList = new ArrayList<V79Entity17>();
        public V79World17(boolean isRemote) { this.isRemote = isRemote; }
        public V79Entity17 getEntityByID(int id) {
            for (int i = 0; i < loadedEntityList.size(); i++) {
                V79Entity17 e = loadedEntityList.get(i);
                if (e.entityId == id) { return e; }
            }
            return null;
        }
    }
    public static final class V79Item17 {
        public final String id;
        public V79Item17(String id) { this.id = id; }
    }
    public static final class V79Nbt17 {
        public final String value;
        public V79Nbt17(String value) { this.value = value; }
    }
    public static final class V79Stack17 {
        public final V79Item17 item;
        public int stackSize;
        public int itemDamage;
        public V79Nbt17 stackTagCompound;
        public V79Stack17(V79Item17 item, int stackSize, V79Nbt17 tag) {
            this.item = item; this.stackSize = stackSize; this.stackTagCompound = tag;
        }
        public V79Item17 getItem() { return item; }
    }
    public static final class V79Caps17 {
        public boolean isCreativeMode;
        public V79Caps17(boolean creative) { this.isCreativeMode = creative; }
    }
    public static final class V79Entity17 {
        public final int entityId;
        public final V79World17 worldObj;
        public V79Stack17 held;
        public boolean sneaking;
        public V79Caps17 capabilities = new V79Caps17(false);
        public final List<Integer> addedPotions = new ArrayList<Integer>();
        public final List<Integer> removedPotions = new ArrayList<Integer>();
        public V79Entity17(int id, V79World17 world) { this.entityId = id; this.worldObj = world; }
        public int getEntityId() { return entityId; }
        public V79Stack17 getHeldItem() { return held; }
        public boolean isSneaking() { return sneaking; }
        public void addPotionEffect(V79PotionEffect17 pe) { if (pe != null) { addedPotions.add(Integer.valueOf(pe.id)); } }
        public void removePotionEffect(int id) { removedPotions.add(Integer.valueOf(id)); }
    }
    public static final class V79PotionEffect17 {
        public final int id;
        public V79PotionEffect17(int id, int dur, int amp, boolean amb) { this.id = id; }
    }
    public static final class V79Potion17 {
        public static final V79Potion17[] potionTypes = new V79Potion17[32];
        public final int id;
        public V79Potion17(int id) { this.id = id; }
    }
    public static final class V79DamageSource17 {
        public final V79Entity17 attacker;
        public V79DamageSource17(V79Entity17 attacker) { this.attacker = attacker; }
        public V79Entity17 getEntity() { return attacker; }
    }
    public static final class V79NetHandler17 {
        public final V79Entity17 playerEntity;
        public V79NetHandler17(V79Entity17 playerEntity) { this.playerEntity = playerEntity; }
    }
    public static final class V79C17Packet {
        public final String ch;
        public final byte[] data;
        public V79C17Packet(String ch, byte[] data) { this.ch = ch; this.data = data; }
        public String func_149559_c() { return ch; }
        public byte[] func_149558_e() { return data; }
    }
    public static final class V79S3FPacket {
        public final String ch;
        public final byte[] data;
        public V79S3FPacket(String ch, byte[] data) { this.ch = ch; this.data = data; }
        public String func_149169_c() { return ch; }
        public byte[] func_149168_d() { return data; }
    }
    public static final class V79Server17 {
        public final V79World17[] worldServers;
        public V79Server17(V79World17 w) { this.worldServers = new V79World17[] { w }; }
    }

    private static void testCommandVetoCombatPayloadsUseOnAndPotionBounds(Path tmpRoot) throws Exception {
        String cW = V79World17.class.getName().replace('.', '/');
        String cE = V79Entity17.class.getName().replace('.', '/');
        String cC = V79Caps17.class.getName().replace('.', '/');
        String cS = V79Stack17.class.getName().replace('.', '/');
        String cI = V79Item17.class.getName().replace('.', '/');
        String cN = V79Nbt17.class.getName().replace('.', '/');
        String cD = V79DamageSource17.class.getName().replace('.', '/');
        String cH = V79NetHandler17.class.getName().replace('.', '/');
        String cC17 = V79C17Packet.class.getName().replace('.', '/');
        String cS3F = V79S3FPacket.class.getName().replace('.', '/');
        String cP = V79Potion17.class.getName().replace('.', '/');
        String cPe = V79PotionEffect17.class.getName().replace('.', '/');
        String cSrv = V79Server17.class.getName().replace('.', '/');
        List<MvEntry> es = new ArrayList<MvEntry>();
        addClass(es, "net/minecraft/world/World", cW);
        addClass(es, "net/minecraft/entity/Entity", cE);
        addClass(es, "net/minecraft/entity/EntityLivingBase", cE);
        addClass(es, "net/minecraft/entity/player/EntityPlayer", cE);
        addClass(es, "net/minecraft/entity/player/EntityPlayerMP", cE);
        addClass(es, "net/minecraft/entity/player/PlayerCapabilities", cC);
        addClass(es, "net/minecraft/item/ItemStack", cS);
        addClass(es, "net/minecraft/item/Item", cI);
        addClass(es, "net/minecraft/nbt/NBTTagCompound", cN);
        addClass(es, "net/minecraft/util/DamageSource", cD);
        addClass(es, Mc17PatchPlan.MC_NET_HANDLER_PLAY_SERVER, cH);
        addClass(es, "net/minecraft/network/play/client/C17PacketCustomPayload", cC17);
        addClass(es, "net/minecraft/network/play/server/S3FPacketCustomPayload", cS3F);
        addClass(es, "net/minecraft/potion/Potion", cP);
        addClass(es, "net/minecraft/potion/PotionEffect", cPe);
        addClass(es, "net/minecraft/server/MinecraftServer", cSrv);
        addField(es, "net/minecraft/world/World", "isRemote", "isRemote", "Z");
        addMethod(es, "net/minecraft/world/World", "getEntityByID", "(I)Lnet/minecraft/entity/Entity;", "getEntityByID", "(I)L" + cE + ";");
        addField(es, "net/minecraft/entity/Entity", "worldObj", "worldObj", "L" + cW + ";");
        addMethod(es, "net/minecraft/entity/Entity", "getEntityId", "()I", "getEntityId", "()I");
        addMethod(es, "net/minecraft/entity/Entity", "isSneaking", "()Z", "isSneaking", "()Z");
        addMethod(es, "net/minecraft/entity/EntityLivingBase", "getHeldItem", "()Lnet/minecraft/item/ItemStack;", "getHeldItem", "()L" + cS + ";");
        addMethod(es, "net/minecraft/entity/EntityLivingBase", "addPotionEffect", "(Lnet/minecraft/potion/PotionEffect;)V", "addPotionEffect", "(L" + cPe + ";)V");
        addMethod(es, "net/minecraft/entity/EntityLivingBase", "removePotionEffect", "(I)V", "removePotionEffect", "(I)V");
        addField(es, "net/minecraft/entity/player/EntityPlayer", "capabilities", "capabilities", "L" + cC + ";");
        addField(es, "net/minecraft/entity/player/PlayerCapabilities", "isCreativeMode", "isCreativeMode", "Z");
        addMethod(es, "net/minecraft/item/ItemStack", "getItem", "()Lnet/minecraft/item/Item;", "getItem", "()L" + cI + ";");
        addField(es, "net/minecraft/item/ItemStack", "stackSize", "stackSize", "I");
        addField(es, "net/minecraft/item/ItemStack", "itemDamage", "itemDamage", "I");
        addField(es, "net/minecraft/item/ItemStack", "stackTagCompound", "stackTagCompound", "L" + cN + ";");
        addMethod(es, "net/minecraft/util/DamageSource", "getEntity", "()Lnet/minecraft/entity/Entity;", "getEntity", "()L" + cE + ";");
        addField(es, Mc17PatchPlan.MC_NET_HANDLER_PLAY_SERVER, "playerEntity", "playerEntity", "L" + cE + ";");
        addMethod(es, "net/minecraft/network/play/client/C17PacketCustomPayload", "func_149559_c", "()Ljava/lang/String;", "func_149559_c", "()Ljava/lang/String;");
        addMethod(es, "net/minecraft/network/play/client/C17PacketCustomPayload", "func_149558_e", "()[B", "func_149558_e", "()[B");
        addMethod(es, "net/minecraft/network/play/server/S3FPacketCustomPayload", "func_149169_c", "()Ljava/lang/String;", "func_149169_c", "()Ljava/lang/String;");
        addMethod(es, "net/minecraft/network/play/server/S3FPacketCustomPayload", "func_149168_d", "()[B", "func_149168_d", "()[B");
        addField(es, "net/minecraft/potion/Potion", "potionTypes", "potionTypes", "[L" + cP + ";");
        addField(es, "net/minecraft/potion/Potion", "id", "id", "I");
        addField(es, "net/minecraft/server/MinecraftServer", "worldServers", "worldServers", "[L" + cW + ";");
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_7_10, es);

        MarrowBridge.Dispatcher prevDisp = MarrowBridge.dispatcher;
        MarrowBridge.Hooks17 prevHooks17 = MarrowBridge.hooks17;
        long prevMask = MarrowBridge.activeHooksMask;
        Arrays.fill(V79Potion17.potionTypes, null);
        V79Potion17.potionTypes[1] = new V79Potion17(1);
        V79Potion17.potionTypes[23] = new V79Potion17(23);
        V79Potion17.potionTypes[24] = new V79Potion17(24);
        V79Potion17.potionTypes[29] = new V79Potion17(29);
        ProxyEntityFactory.resetForTest();
        try {
            MockBackend b = new MockBackend();
            b.hooksMask = HostAbi.HOOK_COMMAND_EXEC | HostAbi.HOOK_COMBAT_DAMAGE | HostAbi.HOOK_ITEM_ACTION | HostAbi.HOOK_BLOCK_BREAK;
            final AtomicInteger cmdCancel = new AtomicInteger();
            final AtomicInteger combatCalls = new AtomicInteger();
            final AtomicInteger combatCancel = new AtomicInteger();
            final long[] combatSeen = new long[3];
            final float[] combatAmt = new float[1];
            final long[] useOnPosSeen = new long[1];
            final int[] useOnFaceSeen = new int[1];
            final int[] useOnFlagsSeen = new int[1];
            final int[] useOnMetaSeen = new int[1];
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
                        combatAmt[0] = frame.getFloat(HostAbi.HF_COMBAT_LOOT_IN_AMT);
                        return combatCancel.get();
                    }
                    if (hookBit == HostAbi.HOOK_ITEM_ACTION) {
                        useOnPosSeen[0] = frame.getLong(HostAbi.HF_COMBAT_LOOT_POS64);
                        useOnFaceSeen[0] = frame.getInt(HostAbi.HF_CLICKED_FACE);
                        useOnFlagsSeen[0] = frame.getInt(HostAbi.HF_INTERACT_FLAGS);
                        useOnMetaSeen[0] = frame.getInt(HostAbi.HF_HELD_STACK + 12L);
                    }
                    return 0;
                }
            };
            HostCoreRuntime rt = new HostCoreRuntime(b, tmpRoot.resolve("v79-17"), HostAbi.MC_1_7_10, true, false, false);
            try {
                rt.loadMappings(mv);
                rt.init(0L);
                MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
                ad.install();
                try {
                    ad.setNbtCodec(new MinecraftAdapter17.NbtCodec17() {
                        @Override public byte[] writeCompound(Object tag) throws IOException {
                            return ((V79Nbt17) tag).value.getBytes(StandardCharsets.UTF_8);
                        }
                        @Override public Object readCompound(byte[] bytes) throws IOException {
                            return new V79Nbt17(new String(bytes, StandardCharsets.UTF_8));
                        }
                    });
                    V79World17 srvWorld = new V79World17(false);
                    V79World17 cliWorld = new V79World17(true);
                    V79Entity17 attacker = new V79Entity17(10, srvWorld);
                    V79Entity17 victim = new V79Entity17(20, srvWorld);
                    V79Entity17 cliVictim = new V79Entity17(21, cliWorld);
                    srvWorld.loadedEntityList.add(attacker);
                    srvWorld.loadedEntityList.add(victim);
                    V79Item17 sword = new V79Item17("ember:blade");
                    ad.registerItemBinding(1, "ember:blade", 4100, sword);
                    attacker.held = new V79Stack17(sword, 1, new V79Nbt17("cfg=1"));
                    ad.onServerTick(new V79Server17(srvWorld));

                    // 1. onCommandExecVeto
                    cmdCancel.set(HostAbi.OUT_CANCEL_EVENT);
                    check(ad.onCommandExecVeto(attacker, "/ember color #38BDF8"), "v79-17: onCommandExecVeto true on cancel");
                    cmdCancel.set(0);
                    check(!ad.onCommandExecVeto(attacker, "/other"), "v79-17: onCommandExecVeto false without cancel");

                    // 2. onCombatDamage
                    check(!ad.onCombatDamage(null, new V79DamageSource17(attacker), 5.0f), "v79-17: null victim -> false");
                    check(!ad.onCombatDamage(cliVictim, new V79DamageSource17(attacker), 5.0f), "v79-17: client world -> false");
                    checkEq(0, combatCalls.get(), "v79-17: skipped null/client combat dispatches");
                    combatCancel.set(HostAbi.OUT_CANCEL_EVENT);
                    check(ad.onCombatDamage(victim, new V79DamageSource17(attacker), 6.0f), "v79-17: server combat veto -> true");
                    checkEq(1, combatCalls.get(), "v79-17: server combat dispatched once");
                    checkEq(10L, combatSeen[0], "v79-17: attackerId == 10");
                    checkEq(20L, combatSeen[1], "v79-17: victimId == 20");
                    checkEq(Xxh64.hash("ember:blade"), combatSeen[2], "v79-17: weaponHash matches");
                    check(Math.abs(combatAmt[0] - 6.0f) < 1.0e-6f, "v79-17: amount == 6.0f");

                    // 3. onCustomPayloadS2c17 validates 65,535 B & translates alias once
                    byte[] okPayload = new byte[] { 1, 2, 3, 4 };
                    ad.onCustomPayloadS2c17(null, new V79S3FPacket("marrow:jei_tx", okPayload));
                    byte[] popped = rt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL);
                    check(popped != null && Arrays.equals(okPayload, popped), "v79-17: S3F marrow:jei_tx translated and enqueued");
                    check(rt.popNetS2c(VanillaJeiTransferBridge.RECIPE_TRANSFER_CHANNEL) == null, "v79-17: S3F enqueued once");
                    byte[] tooBig = new byte[VanillaJeiTransferBridge.LEGACY_17_MAX_PAYLOAD_BYTES + 1];
                    ad.onCustomPayloadS2c17(null, new V79S3FPacket("marrow:jei_util", tooBig));
                    check(rt.popNetS2c(VanillaJeiTransferBridge.UTILITY_CHANNEL) == null, "v79-17: S3F > 65535 B rejected");
                    ad.onCustomPayloadS2c17(null, new V79S3FPacket("this:channel_is_way_too_long", okPayload));
                    check(rt.popNetS2c("this:channel_is_way_too_long") == null, "v79-17: S3F > 20 char channel rejected");

                    // 4. UseOnTargetListener writes pos64/face/interactFlags/meta_id right before HOOK_ITEM_ACTION
                    attacker.sneaking = true;
                    ProxyItemFactory.dispatchItemUseOn17(0, attacker.held, attacker, srvWorld, 12, 65, -34, 3);
                    checkEq(ProxyItemFactory.UseOnTarget.packPos64(12, 65, -34), useOnPosSeen[0], "v79-17: useOn pos64 written");
                    checkEq(3, useOnFaceSeen[0], "v79-17: useOn face written");
                    checkEq(1, useOnFlagsSeen[0], "v79-17: useOn sneaking flag written");
                    check(useOnMetaSeen[0] != ComponentInternBridge.META_ID_EMPTY, "v79-17: useOn meta_id interned");

                    // 5. Potion bounds: vanilla 24 rejected, unregistered custom 1005 rejected (no arithmetic fallback)
                    byte[] p24 = encodeEffectSync17(20, 24, 0, 0, 100);
                    ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p24, 0, p24.length);
                    checkEq(0, victim.addedPotions.size(), "v79-17: vanilla potion id 24 rejected");
                    byte[] p23 = encodeEffectSync17(20, 23, 0, 0, 100);
                    ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p23, 0, p23.length);
                    checkEq(1, victim.addedPotions.size(), "v79-17: vanilla potion id 23 allowed");
                    byte[] p1005 = encodeEffectSync17(20, 1005, 0, 0, 100);
                    ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p1005, 0, p1005.length);
                    checkEq(1, victim.addedPotions.size(), "v79-17: unregistered custom wireId 1005 rejected");
                    ad.registerCustomEffect(1000, V79Potion17.potionTypes[24]);
                    byte[] p1000 = encodeEffectSync17(20, 1000, 0, 0, 100);
                    ad.onServerCommand(HostAbi.CMD_EFFECT_SYNC, 0, p1000, 0, p1000.length);
                    checkEq(2, victim.addedPotions.size(), "v79-17: registered custom wireId 1000 allowed");

                    // 6. onPlayerBlockBreak passes EV_FLAG_CREATIVE when isCreativeMode == true
                    while (rt.rings().serverEvent.tryPop() != null) {
                        // clear prior events
                    }
                    attacker.capabilities.isCreativeMode = true;
                    ad.onPlayerBlockBreak(attacker, srvWorld, 5, 64, 6, 1);
                    ad.exitPlayerBlockBreak();
                    byte[] brkEv = rt.rings().serverEvent.tryPop();
                    check(brkEv != null, "v79-17: EV_BLOCK_BREAK emitted");
                    int brkMods = (brkEv[2] & 0xFF) | ((brkEv[3] & 0xFF) << 8);
                    checkEq(HostCoreRuntime.EV_MOD_CREATIVE, brkMods & HostCoreRuntime.EV_MOD_CREATIVE,
                        "v79-17: creative break sets EV_MOD_CREATIVE (32)");
                    checkEq(WorldEventGate.EV_FLAG_CREATIVE,
                        rt.hostFrame().getInt(HostAbi.HF_INTERACT_FLAGS) & WorldEventGate.EV_FLAG_CREATIVE,
                        "v79-17: creative break sets HF_INTERACT_FLAGS creative bit (4)");

                    // 7. Clearing UseOnTargetListener on shutdown stops updates
                    ad.onShutdown(null);
                    long sentinel = ProxyItemFactory.UseOnTarget.packPos64(1, 2, 3);
                    rt.hostFrame().putLong(HostAbi.HF_COMBAT_LOOT_POS64, sentinel);
                    ProxyItemFactory.dispatchItemUseOn17(0, attacker.held, attacker, srvWorld, 99, 70, 99, 1);
                    checkEq(sentinel, rt.hostFrame().getLong(HostAbi.HF_COMBAT_LOOT_POS64),
                        "v79-17: UseOnTargetListener cleared on shutdown");
                } finally {
                    ad.uninstall();
                }
            } finally {
                rt.shutdown();
            }

            // 8. Dedicated server C17 onCustomPayloadC2sWithHandler reads handler.playerEntity (not Player unavailable)
            MockBackend bd = new MockBackend();
            bd.hooksMask = HostAbi.HOOK_NET_C2S;
            HostCoreRuntime rtd = new HostCoreRuntime(bd, tmpRoot.resolve("v79-17-ded"), HostAbi.MC_1_7_10, true, false, true);
            try {
                rtd.loadMappings(mv);
                rtd.init(0L);
                rtd.setJeiCheatEnabled(true);
                MinecraftAdapter17 add = new MinecraftAdapter17(rtd);
                add.install();
                try {
                    V79World17 srvWorld = new V79World17(false);
                    V79Entity17 player = new V79Entity17(77, srvWorld);
                    final long[] seenS2cPid = { -1L };
                    final byte[][] seenS2cBytes = { null };
                    rtd.setNetS2cSender(new HostCoreRuntime.NetS2cSender() {
                        @Override public boolean sendS2c(long pid, String ch, byte[] p, int o, int l) {
                            seenS2cPid[0] = pid;
                            seenS2cBytes[0] = Arrays.copyOfRange(p, o, o + l);
                            return true;
                        }
                    });
                    byte[] tx = new VanillaJeiTransferBridge.JeiTransferC2sV2(
                        0L, 1, 0, 1, 0L, VanillaJeiTransferBridge.TransferMode.CRAFT_ONE, false).encode();
                    add.onCustomPayloadC2sWithHandler(new V79NetHandler17(player), new V79C17Packet("marrow:jei_tx", tx));
                    checkEq(77L, seenS2cPid[0], "v79-17: dedicated C17 handler resolved playerEntity id 77");
                    check(seenS2cBytes[0] != null, "v79-17: dedicated C17 handler sent S2C transfer result");
                    VanillaJeiTransferBridge.JeiTransferResultS2c res =
                        VanillaJeiTransferBridge.JeiTransferResultS2c.decode(seenS2cBytes[0], 0, seenS2cBytes[0].length);
                    check(res.status != VanillaJeiTransferBridge.JeiTransferStatus.INVALID_REQUEST,
                        "v79-17: dedicated C17 handler resolved non-null player (status=" + res.status + ")");
                } finally {
                    add.uninstall();
                }
            } finally {
                rtd.shutdown();
            }
        } finally {
            Arrays.fill(V79Potion17.potionTypes, null);
            ProxyEntityFactory.resetForTest();
            ProxyItemFactory.setUseOnTargetListener(null);
            MarrowBridge.dispatcher = prevDisp;
            MarrowBridge.hooks17 = prevHooks17;
            MarrowBridge.activeHooksMask = prevMask;
        }
    }

    public static final class V95Icon17 {
        public float getMinU() { return 0.0f; }
        public float getMaxU() { return 0.25f; }
        public float getMinV() { return 0.0f; }
        public float getMaxV() { return 0.25f; }
    }

    public static final class V95Block17 {
        public static V95Block17[] byId = new V95Block17[2];
        private final boolean opaque;
        private final V95Icon17 icon = new V95Icon17();
        public V95Block17(boolean opaque) { this.opaque = opaque; }
        public static V95Block17 getBlockById(int id) { return (id >= 0 && id < byId.length) ? byId[id] : null; }
        public V95Icon17 getIcon(int side, int meta) { return icon; }
        public boolean isOpaqueCube() { return opaque; }
    }

    private static void testVesselWireupHeldMetaMmdl2AndCommittedBreak(Path tmpRoot) throws Exception {
        VesselSuite suite = VesselSuite.getInstance();
        suite.resetForTest();
        V95Block17.byId = new V95Block17[] { null, new V95Block17(true) };
        String cMc = V29Mc17.class.getName().replace('.', '/');
        String cW = V79World17.class.getName().replace('.', '/');
        String cBlk = V95Block17.class.getName().replace('.', '/');
        String cIcon = V95Icon17.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] {
                { "net/minecraft/client/Minecraft", cMc },
                { "net/minecraft/world/World", cW },
                { "net/minecraft/block/Block", cBlk },
                { "net/minecraft/util/IIcon", cIcon },
            },
            new String[][] {
                { "net/minecraft/world/World", "isRemote", "isRemote", "Z" },
            },
            new String[][] {
                { "net/minecraft/block/Block", "getBlockById", "(I)Lnet/minecraft/block/Block;",
                    "getBlockById", "(I)L" + cBlk + ";" },
                { "net/minecraft/block/Block", "getIcon", "(II)Lnet/minecraft/util/IIcon;",
                    "getIcon", "(II)L" + cIcon + ";" },
                { "net/minecraft/block/Block", "isOpaqueCube", "()Z", "isOpaqueCube", "()Z" },
                { "net/minecraft/util/IIcon", "getMinU", "()F", "getMinU", "()F" },
                { "net/minecraft/util/IIcon", "getMaxU", "()F", "getMaxU", "()F" },
                { "net/minecraft/util/IIcon", "getMinV", "()F", "getMinV", "()F" },
                { "net/minecraft/util/IIcon", "getMaxV", "()F", "getMaxV", "()F" },
            }
        );
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_BLOCK_BREAK;
        HostCoreRuntime rt = new HostCoreRuntime(b, tmpRoot.resolve("v95-17"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt.loadMappings(mv);
            rt.init(0L);
            MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
            ad.install();
            try {
                // HeldStackMetaResolver wired on install and handles null/empty/non-empty LegacyStack.
                HostCoreRuntime.HeldStackMetaResolver res = rt.heldStackMetaResolver();
                check(res != null, "v95-17: HeldStackMetaResolver installed");
                checkEq(0, res.resolveStackMetaId(null), "v95-17: null stack meta_id == 0");
                checkEq(0, res.resolveStackMetaId(McComponentSerializers.LegacyStack.of(1L, 0, 5, null)),
                    "v95-17: empty count LegacyStack meta_id == 0");
                int meta = res.resolveStackMetaId(McComponentSerializers.LegacyStack.of(1L, 1, 7, null));
                check(meta != 0, "v95-17: damaged LegacyStack resolves non-zero meta_id");

                // onInit attaches VesselLiveReaders / fails closed on absent LWJGL HudGl & BatchSink.
                ad.onInit(new V29Mc17(), HostAbi.MC_1_7_10);
                check(suite.hudGl() == null, "v95-17: HudGl fails closed without LWJGL");
                check(suite.immediateBatchSink() == null, "v95-17: BatchSink fails closed without LWJGL");

                // Committed Block.breakBlock (onBlockBreak outside onPlayerBlockBreak) sets EV_FLAG_COMMITTED.
                V79World17 srvWorld = new V79World17(false);
                ad.onBlockBreak(1, null, srvWorld, new int[] { 2, 64, 3 }, false, HostAbi.MC_1_7_10);
                byte[] ev = rt.rings().serverEvent.tryPop();
                check(ev != null, "v95-17: onBlockBreak emitted EV_BLOCK_BREAK");
                int mods = (ev[2] & 0xFF) | ((ev[3] & 0xFF) << 8);
                checkEq(HostCoreRuntime.EV_MOD_COMMITTED, mods & HostCoreRuntime.EV_MOD_COMMITTED,
                    "v95-17: onBlockBreak sets EV_MOD_COMMITTED");
                checkEq(WorldEventGate.EV_FLAG_COMMITTED,
                    rt.hostFrame().getInt(HostAbi.HF_INTERACT_FLAGS) & WorldEventGate.EV_FLAG_COMMITTED,
                    "v95-17: onBlockBreak sets EV_FLAG_COMMITTED");

                // Cancellable onPlayerBlockBreak does NOT set EV_FLAG_COMMITTED.
                ad.onPlayerBlockBreak(null, srvWorld, 3, 64, 3, 1);
                ad.exitPlayerBlockBreak();
                byte[] pev = rt.rings().serverEvent.tryPop();
                check(pev != null, "v95-17: onPlayerBlockBreak emitted EV_BLOCK_BREAK");
                int pmods = (pev[2] & 0xFF) | ((pev[3] & 0xFF) << 8);
                checkEq(0, pmods & HostCoreRuntime.EV_MOD_COMMITTED,
                    "v95-17: onPlayerBlockBreak does not set EV_MOD_COMMITTED");

                // Reload exports MMDL2 region when VesselSuite is active, without rejecting in VesselConfigBridge.
                long rejBefore = VesselConfigBridge.rejectedConfigs();
                ad.onReloadResources(new Object(), null);
                String desc = b.configs.get(HostCoreRuntime.CFG_VESSEL_MMDL2_REGION);
                check(desc != null && desc.split(":").length == 3, "v95-17: vessel.mmdl2_region published");
                checkEq(rejBefore, VesselConfigBridge.rejectedConfigs(),
                    "v95-17: vessel.mmdl2_region does not bump rejectedConfigs");
                OffHeapRegion reg = rt.vesselMmdl2RegionForTest();
                check(reg != null && reg.getInt(0L) == VesselMmdl2Exporter.MAGIC, "v95-17: MMD2 magic written");
                boolean[] opaque = rt.vesselOpaqueByState();
                check(opaque != null && opaque.length >= 32 && !opaque[0] && opaque[16],
                    "v95-17: vesselOpaqueByState reflects isOpaqueCube");

                // Shutdown retires MMDL2 region cleanly.
                ad.onShutdown(null);
                check(rt.vesselMmdl2RegionForTest() == null, "v95-17: shutdown clears retained MMDL2 region");
                checkEq(0, reg.getInt(0L), "v95-17: shutdown zeroes MMDL2 header");
            } finally {
                ad.uninstall();
                check(rt.heldStackMetaResolver() == null, "v95-17: uninstall clears HeldStackMetaResolver");
            }
        } finally {
            rt.shutdown();
            suite.resetForTest();
            V95Block17.byId = new V95Block17[0];
        }
    }

    public static final class WireEnt17 {
        public final int id;
        public boolean dead;
        public double x;
        public double y;
        public double z;
        public float rotationYaw;
        public float rotationPitch;
        public WireEnt17(int id) { this.id = id; }
        public int getEntityId() { return id; }
        public void setDead() { dead = true; }
        public void setPosition(double nx, double ny, double nz) { x = nx; y = ny; z = nz; }
        public void setLocationAndAngles(double nx, double ny, double nz, float yaw, float pitch) {
            x = nx; y = ny; z = nz; rotationYaw = yaw; rotationPitch = pitch;
        }
    }
    public static final class WireWorld17 {
        public final Map<Integer, WireEnt17> ents = new HashMap<Integer, WireEnt17>();
        public WireEnt17 getEntityByID(int id) { return ents.get(Integer.valueOf(id)); }
    }
    public static final class WireSrv17 {
        public final WireWorld17[] worldServers;
        public WireSrv17(WireWorld17 w) { this.worldServers = new WireWorld17[] { w }; }
        public WireWorld17 worldServerForDimension(int dim) { return dim == 0 ? worldServers[0] : null; }
    }
    public static final class WireKey17 {
        public static int resetCalls;
        private final String desc;
        public int code;
        public WireKey17(String desc, int code, String cat) { this.desc = desc; this.code = code; }
        public String getKeyDescription() { return desc; }
        public int getKeyCode() { return code; }
        public static void resetKeyBindingArrayAndHash() { resetCalls++; }
    }
    public static final class WireSettings17 {
        public WireKey17[] keyBindings = new WireKey17[0];
    }
    public static final class WireMc17 {
        public WireSettings17 gameSettings;
        public WireMc17(WireSettings17 gs) { this.gameSettings = gs; }
    }

    private static byte[] buildWireMcntKeybind17(String id, String cat, int glfwKey) {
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

    private static void testHostWorldActionsRoutingAndKeybinds17(Path tmpRoot) throws Exception {
        WireKey17.resetCalls = 0;
        String cMc = iname(WireMc17.class);
        String cGs = iname(WireSettings17.class);
        String cKb = iname(WireKey17.class);
        String cSrv = iname(WireSrv17.class);
        String cW = iname(WireWorld17.class);
        String cE = iname(WireEnt17.class);
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] {
                { "net/minecraft/client/Minecraft", cMc },
                { "net/minecraft/client/settings/GameSettings", cGs },
                { "net/minecraft/client/settings/KeyBinding", cKb },
                { "net/minecraft/server/MinecraftServer", cSrv },
                { "net/minecraft/world/World", cW },
                { "net/minecraft/world/WorldServer", cW },
                { "net/minecraft/entity/Entity", cE },
            },
            new String[][] {
                { "net/minecraft/client/Minecraft", "gameSettings", "gameSettings", "L" + cGs + ";" },
                { "net/minecraft/client/settings/GameSettings", "keyBindings", "keyBindings", "[L" + cKb + ";" },
                { "net/minecraft/server/MinecraftServer", "worldServers", "worldServers", "[L" + cW + ";" },
                { "net/minecraft/entity/Entity", "rotationYaw", "rotationYaw", "F" },
                { "net/minecraft/entity/Entity", "rotationPitch", "rotationPitch", "F" },
            },
            new String[][] {
                { "net/minecraft/client/settings/KeyBinding", "getKeyDescription", "()Ljava/lang/String;", "getKeyDescription", "()Ljava/lang/String;" },
                { "net/minecraft/client/settings/KeyBinding", "getKeyCode", "()I", "getKeyCode", "()I" },
                { "net/minecraft/client/settings/KeyBinding", "resetKeyBindingArrayAndHash", "()V", "resetKeyBindingArrayAndHash", "()V" },
                { "net/minecraft/server/MinecraftServer", "worldServerForDimension", "(I)Lnet/minecraft/world/WorldServer;", "worldServerForDimension", "(I)L" + cW + ";" },
                { "net/minecraft/world/World", "getEntityByID", "(I)Lnet/minecraft/entity/Entity;", "getEntityByID", "(I)L" + cE + ";" },
                { "net/minecraft/entity/Entity", "getEntityId", "()I", "getEntityId", "()I" },
                { "net/minecraft/entity/Entity", "setDead", "()V", "setDead", "()V" },
                { "net/minecraft/entity/Entity", "setPosition", "(DDD)V", "setPosition", "(DDD)V" },
                { "net/minecraft/entity/Entity", "setLocationAndAngles", "(DDDFF)V", "setLocationAndAngles", "(DDDFF)V" },
            }
        );
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmpRoot.resolve("wire-17"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt.loadMappings(mv);
            rt.loadContentDefs(buildWireMcntKeybind17("jei:show_recipes", "JEI", 82));
            rt.init(0L);
            MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
            ad.install();
            try {
                WireWorld17 w = new WireWorld17();
                WireEnt17 ent = new WireEnt17(15);
                w.ents.put(Integer.valueOf(15), ent);
                WireSrv17 srv = new WireSrv17(w);

                // Before server attached, 1.7.10 refuses CMD_ENTITY_SPAWN (16) and CMD_CHUNK_FORCE (37) fail-closed.
                byte[] spawn = HostWorldActions.EntitySpawnCommand.encode(0, 0, 1.0, 64.0, 2.0, 1L);
                byte[] cf = HostWorldActions.ChunkForceCommand.encode(0, 3, -4, true);
                check(!ad.onServerCommand(HostAbi.CMD_ENTITY_SPAWN, 0, spawn, 0, spawn.length),
                    "1.7.10 refuses CMD_ENTITY_SPAWN without server");
                check(!ad.onServerCommand(HostAbi.CMD_CHUNK_FORCE, 0, cf, 0, cf.length),
                    "1.7.10 refuses CMD_CHUNK_FORCE without server");

                ad.onServerTick(srv);
                check(!ad.onServerCommand(HostAbi.CMD_ENTITY_SPAWN, 0, spawn, 0, spawn.length),
                    "1.7.10 refuses CMD_ENTITY_SPAWN with server");
                check(!ad.onServerCommand(HostAbi.CMD_CHUNK_FORCE, 0, cf, 0, cf.length),
                    "1.7.10 refuses CMD_CHUNK_FORCE with server");
                checkEq(0, ad.worldActions().pendingChunkForceCount(),
                    "1.7.10 CMD_CHUNK_FORCE never enqueues pending entries");

                // 1.7.10 allows CMD_ENTITY_SYNC (18) and CMD_ENTITY_DESPAWN (17).
                byte[] sync = HostWorldActions.EntitySyncCommand.encode(
                    15, HostWorldActions.ENTITY_SYNC_DIRTY_POS | HostWorldActions.ENTITY_SYNC_DIRTY_ROT,
                    12.5, 70.0, -3.5, 0f, 0f, 0f, 45.0f, -10.0f);
                check(ad.onServerCommand(HostAbi.CMD_ENTITY_SYNC, 0, sync, 0, sync.length),
                    "1.7.10 routes CMD_ENTITY_SYNC");
                check(ent.x == 12.5 && ent.y == 70.0 && ent.z == -3.5, "1.7.10 entity position updated");
                byte[] despawn = HostWorldActions.EntityDespawnCommand.encode(15L);
                check(ad.onServerCommand(HostAbi.CMD_ENTITY_DESPAWN, 0, despawn, 0, despawn.length),
                    "1.7.10 routes CMD_ENTITY_DESPAWN");
                check(ent.dead, "1.7.10 entity setDead invoked");

                // onWorldUnload clears HostWorldActions pending queues.
                ad.worldActions().enqueueChunkForce(HostWorldActions.ChunkForceCommand.of(0, 1, 1, true));
                checkEq(1, ad.worldActions().pendingChunkForceCount(), "direct enqueue visible before unload");
                ad.onWorldUnload();
                checkEq(0, ad.worldActions().pendingChunkForceCount(), "1.7.10 onWorldUnload clears pending chunk forces");

                // HostKeybindBridge registers once per GameSettings instance.
                WireSettings17 gs1 = new WireSettings17();
                WireMc17 mc = new WireMc17(gs1);
                ad.onInit(mc, HostAbi.MC_1_7_10);
                checkEq(1, gs1.keyBindings.length, "1.7.10 registers 1 keybind on onInit");
                checkEq(1, WireKey17.resetCalls, "1.7.10 resetKeyBindingArrayAndHash called once");
                ad.onTick(mc, HostAbi.MC_1_7_10);
                ad.onInit(mc, HostAbi.MC_1_7_10);
                checkEq(1, WireKey17.resetCalls, "1.7.10 does not re-register for same GameSettings");
                WireSettings17 gs2 = new WireSettings17();
                mc.gameSettings = gs2;
                ad.onTick(mc, HostAbi.MC_1_7_10);
                checkEq(1, gs2.keyBindings.length, "1.7.10 registers once on new GameSettings instance");
                checkEq(2, WireKey17.resetCalls, "1.7.10 resetKeyBindingArrayAndHash called for new GameSettings");
            } finally {
                ad.uninstall();
            }
        } finally {
            rt.shutdown();
        }
    }


    public static final class TexBindBlock17 {
        public String texName;
        public TexBindBlock17 setBlockTextureName(String name) {
            this.texName = name;
            return this;
        }
    }

    private static byte[][] buildMiniVfs17(final String[][] entries) {
        int n = entries.length;
        final List<Integer> order = new ArrayList<Integer>(n);
        final byte[][] paths = new byte[n][];
        final byte[][] datas = new byte[n][];
        final long[] hashes = new long[n];
        for (int i = 0; i < n; i++) {
            order.add(Integer.valueOf(i));
            paths[i] = entries[i][0].getBytes(StandardCharsets.UTF_8);
            datas[i] = entries[i][1].getBytes(StandardCharsets.UTF_8);
            hashes[i] = Xxh64.hash(entries[i][0]);
        }
        Collections.sort(order, new Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                return Long.compareUnsigned(hashes[a.intValue()], hashes[b.intValue()]);
            }
        });
        ByteArrayOutputStream arenaOut = new ByteArrayOutputStream();
        int[] pathOffs = new int[n];
        long[] dataOffs = new long[n];
        for (int i = 0; i < n; i++) {
            int idx = order.get(i).intValue();
            pathOffs[i] = arenaOut.size();
            arenaOut.write(paths[idx], 0, paths[idx].length);
            dataOffs[i] = arenaOut.size();
            arenaOut.write(datas[idx], 0, datas[idx].length);
        }
        while ((arenaOut.size() & 63) != 0) {
            arenaOut.write(0);
        }
        byte[] vfs = new byte[n * VirtualPackV2.ASSET_ENTRY_STRIDE];
        for (int i = 0; i < n; i++) {
            int idx = order.get(i).intValue();
            HostCoreRuntime.putLe64(vfs, i * 8, hashes[idx]);
            Xxh64.putLe32(vfs, 8 * n + i * 4, pathOffs[i]);
            Xxh64.putLe32(vfs, 12 * n + i * 4, paths[idx].length);
            HostCoreRuntime.putLe64(vfs, 16 * n + i * 8, dataOffs[i]);
            Xxh64.putLe32(vfs, 24 * n + i * 4, datas[idx].length);
            Xxh64.putLe32(vfs, 28 * n + i * 4, 0);
        }
        return new byte[][] { vfs, arenaOut.toByteArray() };
    }

    private static void testVanillaAtlasIconBinding17(Path tmpRoot) throws Exception {
        String cBlk = iname(TexBindBlock17.class);
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] {
                { "net/minecraft/block/Block", cBlk },
            },
            new String[0][],
            new String[][] {
                { "net/minecraft/block/Block", "setBlockTextureName",
                    "(Ljava/lang/String;)Lnet/minecraft/block/Block;",
                    "setBlockTextureName", "(Ljava/lang/String;)L" + cBlk + ";" },
            }
        );
        HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), tmpRoot.resolve("tex-bind-17"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt.loadMappings(mv);
            byte[][] slot = buildMiniVfs17(new String[][] {
                { "assets/demo/models/block/painted_oak.json", "{\"parent\":\"minecraft:block/oak_planks\"}" },
                { "assets/demo/models/block/silent_oak_pressure_plate.json",
                    "{\"parent\":\"minecraft:block/pressure_plate_up\",\"textures\":{\"texture\":\"minecraft:block/oak_planks\"}}" },
                { "assets/demo/models/block/resetting_lever_five.json",
                    "{\"parent\":\"minecraft:block/lever\",\"textures\":{\"lever\":\"minecraft:block/lever\"}}" },
                { "assets/demo/models/block/custom_machine.json", "{\"parent\":\"minecraft:block/oak_planks\"}" },
                { "assets/demo/textures/block/custom_machine.png", "png" },
            });
            rt.getVirtualPack().mountSlot(0, slot[0], slot[1]);
            rt.init(0L);
            MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
            ad.bindClassLoader(TexBindBlock17.class.getClassLoader());
            java.lang.reflect.Field fH = HostSuite.privateField(MinecraftAdapter17.class, "h");
            Object sh = fH.get(ad);
            Method mCfg = MinecraftAdapter17.class.getDeclaredMethod(
                "configureProxyBlock",
                sh.getClass(), Object.class, MinecraftAdapter17.BlockDef17.class, String.class, boolean.class);
            mCfg.setAccessible(true);

            String[][] cases = new String[][] {
                { "demo:painted_oak", "planks_oak" },
                { "demo:silent_oak_pressure_plate", "planks_oak" },
                { "demo:resetting_lever_five", "lever" },
                { "demo:custom_machine", "demo:custom_machine" },
                { "demo:unknown_block", "demo:unknown_block" },
            };
            for (int i = 0; i < cases.length; i++) {
                TexBindBlock17 blk = new TexBindBlock17();
                MinecraftAdapter17.BlockDef17 def = new MinecraftAdapter17.BlockDef17(
                    i, Xxh64.hash(cases[i][0]), cases[i][0], 1.5f, 3.0f, 0, 0, 0, null);
                mCfg.invoke(ad, sh, blk, def, cases[i][0], Boolean.TRUE);
                check(cases[i][1].equals(blk.texName),
                    "1.7.10 atlas icon for " + cases[i][0] + " (expected=" + cases[i][1] + ", actual=" + blk.texName + ")");
            }
        } finally {
            rt.shutdown();
        }
    }

    private static VanillaPortBusBridge.ContainerOps newSingleSlotOps17(final Object item) {
        return new VanillaPortBusBridge.ContainerOps() {
            @Override public boolean isProxy(Object obj) { return false; }
            @Override public Object resolveContainer(Object level, int x, int y, int z) { return level; }
            @Override public boolean isSided(Object container) { return false; }
            @Override public int getContainerSize(Object container) { return 1; }
            @Override public int[] getSlotsForFace(Object container, int face) { return null; }
            @Override public Object getItem(Object container, int slot) { return slot == 0 ? item : null; }
            @Override public void setItem(Object container, int slot, Object stack) {}
            @Override public int getMaxStackSize(Object container) { return 64; }
            @Override public boolean canPlaceItem(Object container, int slot, Object stack) { return true; }
            @Override public boolean canPlaceItemThroughFace(Object container, int slot, Object stack, int face) { return true; }
            @Override public boolean canTakeItemThroughFace(Object container, int slot, Object stack, int face) { return true; }
            @Override public void setChanged(Object container) {}
            @Override public boolean isStackEmpty(Object stack) { return stack == null; }
            @Override public int getStackCount(Object stack) { return stack == null ? 0 : 1; }
            @Override public int getStackMaxSize(Object stack) { return 64; }
            @Override public Object copyStackWithCount(Object stack, int newCount) { return stack; }
            @Override public String getStackItemId(Object stack) { return stack == null ? null : "minecraft:stone"; }
            @Override public Object emptyStack() { return null; }
            @Override public Object createStack(String itemId, int count, int metaId, byte[] canonicalMcp1) { return item; }
        };
    }

    private static void testSameSaveServerReplacementClearsInternsAndTracked17(Path tmpRoot) throws Exception {
        String cSrv = V20Server17.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] {
                { "net/minecraft/server/MinecraftServer", cSrv },
            },
            new String[][] {
                { "net/minecraft/server/MinecraftServer", "anvilFile", "anvilFile", "Ljava/io/File;" },
            },
            new String[0][]
        );
        Path saves = tmpRoot.resolve("reopen-17-saves");
        Path worldDir = saves.resolve("world");
        Files.createDirectories(worldDir);
        HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), worldDir, HostAbi.MC_1_7_10, true, false, false);
        try {
            rt.loadMappings(mv);
            rt.init(0L);
            MinecraftAdapter17 ad = new MinecraftAdapter17(rt);
            ComponentInternBridge cb = rt.componentBridge();
            final byte[] dmgPatch = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
                ComponentInternBridge.ComponentEntry.present(
                    ComponentInternBridge.KEY_DAMAGE, ComponentInternBridge.encodeI32Payload(5))));
            ComponentInternBridge.StackSerializer<Object> ser = new ComponentInternBridge.StackSerializer<Object>() {
                @Override public byte[] encodeComponents(Object stack) { return stack != null ? dmgPatch : null; }
                @Override public Object decodeStack(long itemHash, int count, int metaId, byte[] canonicalMcp1) { return null; }
            };
            VanillaPortBusBridge pb = new VanillaPortBusBridge(newSingleSlotOps17(new Object()), cb, ser, null);
            java.lang.reflect.Field fPb = HostSuite.privateField(MinecraftAdapter17.class, "portBusBridge");
            fPb.set(ad, pb);

            V20Server17 srvA = new V20Server17(saves.toFile());
            V20Server17 srvB = new V20Server17(saves.toFile());
            V20Server17 srvC = new V20Server17(saves.toFile());
            V20Server17 srvD = new V20Server17(saves.toFile());
            VanillaPortBusBridge.EndpointKey key = new VanillaPortBusBridge.EndpointKey(0, 1, 64, 1, VanillaPortBusBridge.FACE_NONE);
            byte[] drop = HostWorldActions.encodeDropItems(
                0, 0, 1, 64, 1, HostWorldActions.packItemKey(Xxh64.hash("unknown:reopen_17"), 0), 1L);

            ad.onWorldEvent(25, srvA, HostAbi.MC_1_7_10);
            pb.pollEndpoint(key, new Object());
            int idA = cb.internCanonical(dmgPatch);
            ad.onServerCommand(HostAbi.CMD_DROP_ITEMS, 0, drop, 0, drop.length);
            long epochA = cb.clearEpoch();
            check(cb.containsMetaId(idA) && cb.size() == 1, "1.7.10 interned entry present on srvA");
            checkEq(1, pb.trackedCount(), "1.7.10 port-bus endpoint tracked on srvA");
            checkEq(1, ad.worldActions().pendingDropCount(), "1.7.10 drop queued on srvA");

            // Same server instance on same save preserves interns, tracked endpoints, and drops.
            ad.onWorldEvent(25, srvA, HostAbi.MC_1_7_10);
            check(cb.containsMetaId(idA) && cb.size() == 1, "1.7.10 same server preserves interned entry");
            checkEq(epochA, cb.clearEpoch(), "1.7.10 same server keeps clearEpoch");
            checkEq(1, pb.trackedCount(), "1.7.10 same server preserves tracked endpoint");

            // New server instance reopening the exact same save triggers teardown via onWorldEvent.
            ad.onWorldEvent(25, srvB, HostAbi.MC_1_7_10);
            checkEq(0, cb.size(), "1.7.10 server replacement via onWorldEvent clears intern bridge");
            check(!cb.containsMetaId(idA), "1.7.10 old metaId cleared on same-save reopen");
            check(cb.clearEpoch() > epochA, "1.7.10 server replacement advances clearEpoch");
            checkEq(0, pb.trackedCount(), "1.7.10 server replacement clears tracked port-bus slots");
            checkEq(0, ad.worldActions().pendingDropCount(), "1.7.10 server replacement clears pending drops");

            // onWorldBeforeChunksLoad with a new server also clears before handleWorldLoad,
            // while the matching follow-up onWorldEvent for the same server keeps its entries.
            pb.pollEndpoint(key, new Object());
            cb.internCanonical(dmgPatch);
            long epochB = cb.clearEpoch();
            ad.onWorldBeforeChunksLoad(srvC, "world");
            checkEq(0, cb.size(), "1.7.10 onWorldBeforeChunksLoad clears intern bridge on server switch");
            check(cb.clearEpoch() > epochB, "1.7.10 onWorldBeforeChunksLoad advances clearEpoch");
            checkEq(0, pb.trackedCount(), "1.7.10 onWorldBeforeChunksLoad clears tracked port-bus slots");

            pb.pollEndpoint(key, new Object());
            long epochC = cb.clearEpoch();
            ad.onWorldEvent(25, srvC, HostAbi.MC_1_7_10);
            checkEq(1, pb.trackedCount(), "1.7.10 matching onWorldEvent after preload keeps tracked slot");
            checkEq(epochC, cb.clearEpoch(), "1.7.10 matching onWorldEvent after preload keeps clearEpoch");

            // Direct handleWorldLoad with a new server also clears tracked port-bus slots and interns.
            ad.handleWorldLoad(srvD, worldDir);
            checkEq(0, cb.size(), "1.7.10 direct handleWorldLoad clears intern bridge on server switch");
            checkEq(0, pb.trackedCount(), "1.7.10 direct handleWorldLoad clears tracked port-bus slots");
            check(cb.clearEpoch() > epochC, "1.7.10 direct handleWorldLoad advances clearEpoch");
        } finally {
            rt.shutdown();
        }
    }

    public static final class FakeWorld17 {
        public final boolean isRemote;
        public FakeWorld17(boolean isRemote) { this.isRemote = isRemote; }
    }

    public static final class FakePlayer17 {
        public final int id;
        public FakePlayer17(int id) { this.id = id; }
        public int getEntityId() { return id; }
    }

    public static final class FakeIiwm17 {
        public final FakeWorld17 theWorld;
        public final FakePlayer17 thisPlayerMP;
        public FakeIiwm17(FakeWorld17 world, FakePlayer17 player) {
            this.theWorld = world;
            this.thisPlayerMP = player;
        }
    }

    private static void testTryHarvestBlockDropSuppressionAndBeforeWorldLoad17(Path tmpRoot) throws Exception {
        String cWorld = FakeWorld17.class.getName().replace('.', '/');
        String cPlayer = FakePlayer17.class.getName().replace('.', '/');
        String cIiwm = FakeIiwm17.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] {
                { "net/minecraft/world/World", cWorld },
                { "net/minecraft/entity/Entity", cPlayer },
                { "net/minecraft/entity/player/EntityPlayer", cPlayer },
                { "net/minecraft/entity/player/EntityPlayerMP", cPlayer },
                { Mc17PatchPlan.MC_ITEM_IN_WORLD_MANAGER, cIiwm },
            },
            new String[][] {
                { "net/minecraft/world/World", "isRemote", "isRemote", "Z" },
                { Mc17PatchPlan.MC_ITEM_IN_WORLD_MANAGER, "theWorld", "theWorld", "L" + cWorld + ";" },
                { Mc17PatchPlan.MC_ITEM_IN_WORLD_MANAGER, "thisPlayerMP", "thisPlayerMP", "L" + cPlayer + ";" },
            },
            new String[][] {
                { "net/minecraft/entity/Entity", "getEntityId", "()I", "getEntityId", "()I" },
            }
        );
        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_BLOCK_BREAK;
        final int[] nextOut = new int[1];
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                return nextOut[0];
            }
        };
        HostCoreRuntime rt = new HostCoreRuntime(b, tmpRoot.resolve("drops-17"), HostAbi.MC_1_7_10, true, false, false);
        MinecraftAdapter17 ad = null;
        try {
            rt.loadMappings(mv);
            rt.init(0L);
            ad = new MinecraftAdapter17(rt);
            ad.install();
            FakeWorld17 w1 = new FakeWorld17(false);
            FakeWorld17 w2 = new FakeWorld17(false);
            FakePlayer17 p = new FakePlayer17(7);
            FakeIiwm17 iiwm = new FakeIiwm17(w1, p);

            // Suppressed break suppresses exact (world, x, y, z) once and leaves neighbors/other worlds alone.
            nextOut[0] = HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
            check(!MarrowBridge.onTryHarvestBlock17Head(iiwm, 10, 64, 12), "1.7.10 suppress does not cancel break");
            check(!MarrowBridge.shouldSuppressBlockDrops17(w1, 11, 64, 12), "1.7.10 neighbor pos not suppressed");
            check(!MarrowBridge.shouldSuppressBlockDrops17(w2, 10, 64, 12), "1.7.10 other world not suppressed");
            check(MarrowBridge.shouldSuppressBlockDrops17(w1, 10, 64, 12), "1.7.10 matching pos suppressed once");
            check(!MarrowBridge.shouldSuppressBlockDrops17(w1, 10, 64, 12), "1.7.10 suppression is one-shot");
            MarrowBridge.onTryHarvestBlock17Tail();
            check(!rt.worldEventGate().isInPlayerDestroy(), "1.7.10 tail exits WorldEventGate destroy depth");

            // Normal break does not suppress drops.
            nextOut[0] = 0;
            check(!MarrowBridge.onTryHarvestBlock17Head(iiwm, 15, 64, 15), "1.7.10 normal break allowed");
            check(!MarrowBridge.shouldSuppressBlockDrops17(w1, 15, 64, 15), "1.7.10 normal break not suppressed");
            MarrowBridge.onTryHarvestBlock17Tail();

            // Cancelled break returns true, discards suppress flag, and does not leave destroyDepth open.
            nextOut[0] = HostAbi.OUT_CANCEL_EVENT | HostAbi.OUT_SUPPRESS_VANILLA_DROPS;
            check(MarrowBridge.onTryHarvestBlock17Head(iiwm, 20, 64, 20), "1.7.10 cancelled break vetoes");
            check(!rt.worldEventGate().isInPlayerDestroy(), "1.7.10 cancel exits destroyDepth cleanly");
            check(!rt.consumeLastBlockBreakSuppressVanillaDrops(), "1.7.10 cancel clears suppress flag");
            check(!MarrowBridge.shouldSuppressBlockDrops17(w1, 20, 64, 20), "1.7.10 cancel pushes no drop scope");

            // onWorldBeforeChunksLoad discards stale chunk-ingest records before new world chunks load.
            OffHeapRegion ring = rt.initChunkIngestRing(1024L);
            check(ChunkIngestBridge.writeUniform(ring, 0, 3, 0, 4, 1, false, 1, 15, 0, null, null, null),
                "1.7.10 write stale chunk record");
            ad.onWorldBeforeChunksLoad((Object) null, null);
            check(ChunkIngestBridge.isEmpty(ring), "1.7.10 onWorldBeforeChunksLoad discards stale chunk record");
        } finally {
            if (ad != null) {
                ad.uninstall();
            }
            rt.shutdown();
        }
    }

    public static final class PauseScreen17 {
        public final boolean pause;
        public PauseScreen17(boolean pause) { this.pause = pause; }
        public boolean doesGuiPauseGame() { return pause; }
    }

    public static final class GuardMc17 {
        public Object currentScreen;
        public Object theWorld = new Object();
        public Object thePlayer = new Object();
        public int displayInGameMenuCalls;
        public int displayGuiScreenCalls;
        public void displayInGameMenu() { displayInGameMenuCalls++; }
        public void displayGuiScreen(Object s) {
            this.currentScreen = s;
            displayGuiScreenCalls++;
        }
    }

    private static void pushCloseScreenCmd17(HostCoreRuntime rt) {
        byte[] payload = HostCoreRuntime.encodeOpenScreenPayload(0, 0, 0, 0L);
        byte[] rec = new byte[(int) HostAbi.CMD_HEADER_BYTES + payload.length];
        rec[0] = (byte) (HostAbi.CMD_OPEN_SCREEN & 0xFF);
        rec[1] = (byte) ((HostAbi.CMD_OPEN_SCREEN >>> 8) & 0xFF);
        Xxh64.putLe32(rec, 4, payload.length);
        System.arraycopy(payload, 0, rec, (int) HostAbi.CMD_HEADER_BYTES, payload.length);
        check(rt.rings().clientCmd.tryPush(rec), "1.7.10 push close CMD_OPEN_SCREEN");
    }

    private static void testScreenClosePausePortStoreAndEscape17(Path tmpRoot) throws Exception {
        String cMc = GuardMc17.class.getName().replace('.', '/');
        String cScr = PauseScreen17.class.getName().replace('.', '/');
        byte[] mv = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] {
                { Mc17PatchPlan.MC_MINECRAFT, cMc },
                { Mc17PatchPlan.MC_GUI_SCREEN, cScr },
            },
            new String[][] {
                { Mc17PatchPlan.MC_MINECRAFT, "currentScreen", "currentScreen", "Ljava/lang/Object;" },
                { Mc17PatchPlan.MC_MINECRAFT, "theWorld", "theWorld", "Ljava/lang/Object;" },
                { Mc17PatchPlan.MC_MINECRAFT, "thePlayer", "thePlayer", "Ljava/lang/Object;" },
            },
            new String[][] {
                { Mc17PatchPlan.MC_MINECRAFT, "displayInGameMenu", "()V", "displayInGameMenu", "()V" },
                { Mc17PatchPlan.MC_MINECRAFT, "displayGuiScreen",
                    "(L" + Mc17PatchPlan.MC_GUI_SCREEN + ";)V", "displayGuiScreen", "(Ljava/lang/Object;)V" },
                { Mc17PatchPlan.MC_GUI_SCREEN, "doesGuiPauseGame", "()Z", "doesGuiPauseGame", "()Z" },
            }
        );

        MockBackend b = new MockBackend();
        b.hooksMask = HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_FRAME_BEGIN | HostAbi.HOOK_INPUT;
        final int[] inputOut = new int[1];
        final AtomicInteger inputDispatches = new AtomicInteger();
        final boolean[] closeOnTick = new boolean[1];
        final boolean[] closeOnFrame = new boolean[1];
        final int[] tickOut = new int[1];
        final int[] frameOut = new int[1];
        final HostCoreRuntime rt = new HostCoreRuntime(
            b, tmpRoot.resolve("guard-17"), HostAbi.MC_1_7_10, true, false, false);
        b.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_INPUT) {
                    inputDispatches.incrementAndGet();
                    return inputOut[0];
                }
                if (hookBit == HostAbi.HOOK_CLIENT_TICK) {
                    if (closeOnTick[0]) {
                        closeOnTick[0] = false;
                        pushCloseScreenCmd17(rt);
                    }
                    return tickOut[0];
                }
                if (hookBit == HostAbi.HOOK_FRAME_BEGIN) {
                    if (closeOnFrame[0]) {
                        closeOnFrame[0] = false;
                        pushCloseScreenCmd17(rt);
                    }
                    return frameOut[0];
                }
                return 0;
            }
        };
        MinecraftAdapter17 ad = null;
        try {
            rt.loadMappings(mv);
            rt.init(0L);
            ad = new MinecraftAdapter17(rt);
            FakeLwjgl2 lwjgl = new FakeLwjgl2();
            ad.setLwjgl2Backend(lwjgl);
            ad.install();
            GuardMc17 mc = new GuardMc17();
            ad.onInit(mc, HostAbi.MC_1_7_10);

            // 1. LWJGL 2 KEY_NUMPADENTER (0x9C) maps to GLFW KPEnter (335).
            int kpWord = 335 >>> 6;
            long kpBit = 1L << (335 & 63);
            lwjgl.keysDown[0x9C] = true;
            ad.pollInput();
            check((rt.hostFrame().getLong(HostAbi.HF_KEY_BITMAP + (long) kpWord * 8L) & kpBit) != 0L,
                "1.7.10 0x9C maps to GLFW KPEnter (335)");
            lwjgl.keysDown[0x9C] = false;
            ad.pollInput();
            check((rt.hostFrame().getLong(HostAbi.HF_KEY_BITMAP + (long) kpWord * 8L) & kpBit) == 0L,
                "1.7.10 0x9C release clears GLFW KPEnter (335)");

            // 2. HOOK_INPUT OUT_CANCEL_EVENT keeps Marrow screen open on direct Escape press.
            PauseScreen17 fakeCursor = new PauseScreen17(false);
            java.lang.reflect.Field fCursor = HostSuite.privateField(MinecraftAdapter17.class, "cursorScreen");
            fCursor.set(ad, fakeCursor);

            ad.onOpenScreen(0, 5, 0, 0L, true);
            check(ad.isMarrowScreenOpen(), "1.7.10 Marrow screen opened");
            check(mc.currentScreen == fakeCursor, "1.7.10 cursorScreen shown on open");

            inputOut[0] = HostAbi.OUT_CANCEL_EVENT;
            int beforeIn = inputDispatches.get();
            lwjgl.keysDown[0x01] = true;
            ad.pollInput();
            check(inputDispatches.get() > beforeIn, "1.7.10 Escape dispatches HOOK_INPUT");
            check(ad.isMarrowScreenOpen(), "1.7.10 OUT_CANCEL_EVENT keeps Marrow screen open on Escape");
            lwjgl.keysDown[0x01] = false;
            ad.pollInput();

            inputOut[0] = 0;
            lwjgl.keysDown[0x01] = true;
            ad.pollInput();
            check(!ad.isMarrowScreenOpen(), "1.7.10 uncancelled Escape closes Marrow screen");
            lwjgl.keysDown[0x01] = false;
            ad.pollInput();

            // 3. HOOK_INPUT OUT_CANCEL_EVENT restores cursorScreen when vanilla dismisses it without Escape press.
            ad.onOpenScreen(0, 6, 0, 0L, true);
            check(mc.currentScreen == fakeCursor, "1.7.10 cursorScreen shown for dismiss test");
            mc.currentScreen = null;
            inputOut[0] = HostAbi.OUT_CANCEL_EVENT;
            beforeIn = inputDispatches.get();
            ad.pollInput();
            check(inputDispatches.get() > beforeIn, "1.7.10 dismissed cursorScreen dispatches HOOK_INPUT");
            check(ad.isMarrowScreenOpen(), "1.7.10 OUT_CANCEL_EVENT keeps Marrow screen open after cursorScreen dismiss");
            check(mc.currentScreen == fakeCursor, "1.7.10 OUT_CANCEL_EVENT restores cursorScreen");

            mc.currentScreen = null;
            inputOut[0] = 0;
            ad.pollInput();
            check(!ad.isMarrowScreenOpen(), "1.7.10 uncancelled cursorScreen dismiss closes Marrow screen");

            // 4. Closing Marrow screen during onTick / onFrameBegin suppresses same-tick synthetic Escape tap.
            int escWord = InputDpiNormalizer.KEY_ESCAPE >>> 6;
            long escBit = 1L << (InputDpiNormalizer.KEY_ESCAPE & 63);
            mc.currentScreen = null;
            ad.onOpenScreen(0, 7, 0, 0L, true);
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, escBit);
            closeOnTick[0] = true;
            tickOut[0] = HostAbi.OUT_MOVEMENT_OVERRIDE;
            ad.onTick(mc, HostAbi.MC_1_7_10);
            check(!ad.isMarrowScreenOpen(), "1.7.10 tick CMD_OPEN_SCREEN(0) closed Marrow screen");
            checkEq(0, mc.displayInGameMenuCalls, "1.7.10 closing tick does not leak Escape into pause menu");

            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, 0L);
            tickOut[0] = HostAbi.OUT_MOVEMENT_OVERRIDE;
            ad.onTick(mc, HostAbi.MC_1_7_10);
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, escBit);
            ad.onTick(mc, HostAbi.MC_1_7_10);
            checkEq(1, mc.displayInGameMenuCalls, "1.7.10 subsequent Escape tap opens pause menu when closed");

            ad.onOpenScreen(0, 8, 0, 0L, true);
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, 0L);
            tickOut[0] = 0;
            ad.onTick(mc, HostAbi.MC_1_7_10);
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, escBit);
            closeOnFrame[0] = true;
            frameOut[0] = HostAbi.OUT_MOVEMENT_OVERRIDE;
            ad.onFrameBegin(mc);
            check(!ad.isMarrowScreenOpen(), "1.7.10 frame CMD_OPEN_SCREEN(0) closed Marrow screen");
            checkEq(1, mc.displayInGameMenuCalls, "1.7.10 closing frame does not leak Escape into pause menu");
            rt.hostFrame().putLong(HostAbi.HF_KEY_BITMAP + (long) escWord * 8L, 0L);
            frameOut[0] = 0;

            // 5. ui.mc_pause_screen tracks GuiScreen.doesGuiPauseGame and ignores cursorScreen.
            mc.currentScreen = new PauseScreen17(true);
            ad.onFrameBegin(mc);
            check("1".equals(b.configs.get("ui.mc_pause_screen")), "1.7.10 pause screen sets ui.mc_pause_screen=1");
            int cfgCalls = b.setConfigCalls.get();
            ad.onFrameBegin(mc);
            checkEq(cfgCalls, b.setConfigCalls.get(), "1.7.10 steady pause screen does not re-emit config");
            mc.currentScreen = new PauseScreen17(false);
            ad.onFrameBegin(mc);
            check("0".equals(b.configs.get("ui.mc_pause_screen")), "1.7.10 non-pause screen sets ui.mc_pause_screen=0");
            mc.currentScreen = fakeCursor;
            ad.onFrameBegin(mc);
            check("0".equals(b.configs.get("ui.mc_pause_screen")), "1.7.10 cursorScreen keeps ui.mc_pause_screen=0");
            mc.currentScreen = null;
        } finally {
            if (ad != null) {
                ad.uninstall();
            }
            rt.shutdown();
        }

        // 6. Unmapped doesGuiPauseGame leaves ui.mc_pause_screen unset.
        MockBackend bUn = new MockBackend();
        HostCoreRuntime rtUn = new HostCoreRuntime(
            bUn, tmpRoot.resolve("guard-17-un"), HostAbi.MC_1_7_10, true, false, false);
        MinecraftAdapter17 adUn = null;
        try {
            rtUn.loadMappings(SyntheticMvmap.encode(HostAbi.MC_1_7_10,
                new String[][] { { Mc17PatchPlan.MC_MINECRAFT, cMc } },
                new String[][] { { Mc17PatchPlan.MC_MINECRAFT, "currentScreen", "currentScreen", "Ljava/lang/Object;" } },
                new String[0][]));
            rtUn.init(0L);
            adUn = new MinecraftAdapter17(rtUn);
            adUn.setLwjgl2Backend(new FakeLwjgl2());
            GuardMc17 mcUn = new GuardMc17();
            mcUn.currentScreen = new PauseScreen17(true);
            adUn.onInit(mcUn, HostAbi.MC_1_7_10);
            adUn.onFrameBegin(mcUn);
            check(!bUn.configs.containsKey("ui.mc_pause_screen"), "1.7.10 unmapped doesGuiPauseGame is no-op");
        } finally {
            if (adUn != null) {
                adUn.uninstall();
            }
            rtUn.shutdown();
        }

        // 7. portStore cleared on server replacement and on cross-world handleWorldLoad before onWorldLoad.
        String cSrv = V20Server17.class.getName().replace('.', '/');
        byte[] mvSrv = SyntheticMvmap.encode(HostAbi.MC_1_7_10,
            new String[][] { { "net/minecraft/server/MinecraftServer", cSrv } },
            new String[][] { { "net/minecraft/server/MinecraftServer", "anvilFile", "anvilFile", "Ljava/io/File;" } },
            new String[0][]);
        Path saves = tmpRoot.resolve("portstore-17-saves");
        Path worldA = saves.resolve("world");
        Path worldB = saves.resolve("world_b");
        Files.createDirectories(worldA);
        Files.createDirectories(worldB);
        MockBackend bPs = new MockBackend();
        bPs.hooksMask = HostAbi.HOOK_WORLD_LOAD;
        final HostCoreRuntime rtPs = new HostCoreRuntime(
            bPs, worldA, HostAbi.MC_1_7_10, true, false, false);
        final Boolean[] emptyAtLoad = new Boolean[1];
        bPs.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_WORLD_LOAD) {
                    emptyAtLoad[0] = Boolean.valueOf(rtPs.portStore().getPort(0, 2, 64, 3, 0) == null);
                }
                return 0;
            }
        };
        try {
            rtPs.loadMappings(mvSrv);
            rtPs.init(0L);
            MinecraftAdapter17 adPs = new MinecraftAdapter17(rtPs);
            V20Server17 srvA = new V20Server17(saves.toFile());
            V20Server17 srvB = new V20Server17(saves.toFile());

            adPs.handleWorldLoad(srvA, worldA);
            rtPs.portStore().syncPortFromLe(0, 2, 64, 3, 0, 1, new byte[0], 0, 0);
            check(rtPs.portStore().getPort(0, 2, 64, 3, 0) != null, "1.7.10 portStore populated on srvA/worldA");

            // Server replacement clears portStore.
            adPs.handleWorldLoad(srvB, worldA);
            check(rtPs.portStore().getPort(0, 2, 64, 3, 0) == null,
                "1.7.10 resetForReplacedServer clears stale portStore snapshot");

            // Same server switching to a different world directory clears portStore before HOOK_WORLD_LOAD.
            rtPs.portStore().syncPortFromLe(0, 2, 64, 3, 0, 1, new byte[0], 0, 0);
            emptyAtLoad[0] = null;
            adPs.handleWorldLoad(srvB, worldB);
            check(Boolean.TRUE.equals(emptyAtLoad[0]),
                "1.7.10 handleWorldLoad clears stale portStore before rt.onWorldLoad");
            check(rtPs.portStore().getPort(0, 2, 64, 3, 0) == null,
                "1.7.10 portStore stays empty after switching to worldB");
        } finally {
            rtPs.shutdown();
        }

        // 8. onBlockPlaced17 records clicked face for same-thread onBlockPlace and entityId==0 maps to shared sentinel.
        ProxyBlockFactory.onBlockPlaced17(42, null, 3, 4, 2, 5, 0.5f, 0.5f, 0.5f, 0);
        checkEq(0L, ProxyBlockFactory.consumePlacedSide17(42, 3, 4, 9), "mismatched pos does not consume placed side");
        checkEq(5L, ProxyBlockFactory.consumePlacedSide17(42, 3, 4, 2), "matching (defId,x,y,z) consumes placed side 5");
        checkEq(0L, ProxyBlockFactory.consumePlacedSide17(42, 3, 4, 2), "consumed placed side resets to 0");
        check(MinecraftAdapter17.ENTITY_ID_ZERO_SENTINEL > 0L
                && (MinecraftAdapter17.ENTITY_ID_ZERO_SENTINEL & 0xFFFFFFFFL) != 0L,
            "1.7.10 entityId==0 sentinel is non-zero in 64-bit and low 32-bit");
    }

}
