package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.hostcore.ClassFilePatcherV2.Arg;
import com.marrow.hostcore.ClassFilePatcherV2.MethodHook;
import com.marrow.hostcore.ClassFilePatcherV2.Point;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import java.util.zip.CRC32;

/**
 * End-to-end pure Java 8 integration test exercising {@link HostCoreRuntime} and
 * {@link HostCoreAgent} alongside all {@code hostcore} components against a mock
 * {@link NativeBackend}.
 */
public final class HostCoreIntegrationTest {
    private static int checks;

    private HostCoreIntegrationTest() {}

    /** Public static hook sink invoked by bytecode transformed via {@link HostCoreAgent.CoreClassTransformer}. */
    public static final class HookSink {
        public static final AtomicInteger headCalls = new AtomicInteger();
        public static final AtomicInteger tailCalls = new AtomicInteger();
        public static final AtomicInteger lastArg = new AtomicInteger();
        public static volatile boolean vetoNext;

        public static void reset() {
            headCalls.set(0);
            tailCalls.set(0);
            lastArg.set(0);
            vetoNext = false;
        }

        public static void onHead(Object self, int x) {
            headCalls.incrementAndGet();
            lastArg.set(x);
        }

        public static boolean onVeto(Object self, int x) {
            return vetoNext;
        }

        public static void onTail(Object self, int x) {
            tailCalls.incrementAndGet();
        }
    }

    public static void main(String[] args) throws Exception {
        Path tmpRoot = Files.createTempDirectory("marrow-hostcore-it-");
        try {
            testParseMcVersion();
            testAbiAndSchemaVerification(tmpRoot);
            testSystemPropertyForwarding(tmpRoot);
            testMultiClotAndCorruptClot(tmpRoot);
            testForeignSymbolTablesAreRefused(tmpRoot);
            testTransformerAndCache(tmpRoot);
            testDualDomainCommandsAndValidation(tmpRoot);
            testNativeDiagRing(tmpRoot);
            testDiagnosticsReachAgentState(tmpRoot);
            testWorldEventGateAndBlockEvents(tmpRoot);
            testInputRenderAndCameraOverride(tmpRoot);
            testWorldIdMapPersistence(tmpRoot);
            testStartupDeduplicator(tmpRoot);
            testBridgeWiringAndShutdown(tmpRoot);
            testConcurrentDualDomainRings(tmpRoot);
            testAgentSelfTest();
            testAgentBootInstall17AndShutdown(tmpRoot);
            testAgentBootDefaultAttributesTransformer(tmpRoot);
            testCoreClassTransformerLoaderIsolation(tmpRoot);
            testClientTickPollControlGating(tmpRoot);
            testEnsureServerInitializedAndContentLoaded(tmpRoot);
            testHostFlagsAndCapsComposition(tmpRoot);
            testTransformCacheKeySeparation(tmpRoot);
            testBlockEventDimensionIsolation(tmpRoot);
            testCmdOpenScreenRoutingAndValidation(tmpRoot);
            testCreativeTabBridgeAbsentAndInsertion(tmpRoot);
            testSoundPlayerDefaultFallback(tmpRoot);
            testAgentTransformerCacheKeyUniqueness(tmpRoot);
            testInventoryMirrorNoPreCommitOnReject(tmpRoot);
            testStreamMinecraftFontsAndResourcePackOverride(tmpRoot);
            testAgentPathTraversalAndTransformCacheAbi(tmpRoot);
            testWorldIdMapCorruptFilePreservation(tmpRoot);
            testPlayerInvHighBitMetaIdAndPortListener();
            testMarrowBridgeAdditiveTrampolines();
            testMc17AndMc26CommandCombatPayloadHooks();
            System.out.println("[HostCoreIntegrationTest] ALL PASS (" + checks + " checks)");
        } finally {
            deleteRecursive(tmpRoot);
        }
    }

    private static void testParseMcVersion() {
        checkEq(HostAbi.MC_1_7_10, HostCoreAgent.parseMcVersion("1.7.10"), "mc 1.7.10");
        checkEq(HostAbi.MC_1_21_1, HostCoreAgent.parseMcVersion("1.21.1"), "mc 1.21.1");
        checkEq(HostAbi.MC_26_1_2, HostCoreAgent.parseMcVersion("26.1.2"), "mc 26.1.2");
        checkEq(HostAbi.MC_26_1_2, HostCoreAgent.parseMcVersion(null), "mc null default");
        checkEq(12004, HostCoreAgent.parseMcVersion("1.20.4"), "mc 1.20.4");
        checkEq(260100, HostCoreAgent.parseMcVersion("260100"), "mc numeric");
        expectThrows(IllegalArgumentException.class, "bad mc", new ThrowingRunnable() {
            @Override public void run() { HostCoreAgent.parseMcVersion("not-a-version"); }
        });
    }

    private static void testAbiAndSchemaVerification(Path tmp) {
        // 1. Mismatched ABI version fails loudly.
        MockBackend badAbi = new MockBackend();
        badAbi.abiVer = 2;
        final HostCoreRuntime rtBadAbi = new HostCoreRuntime(badAbi, tmp.resolve("g1"), HostAbi.MC_1_21_1, true, false, false);
        expectThrows(IllegalStateException.class, "abi mismatch", new ThrowingRunnable() {
            @Override public void run() { rtBadAbi.init(); }
        });
        check(hasDiagCode(rtBadAbi.diagnostics(), "ABI_VERSION_MISMATCH"), "diag ABI_VERSION_MISMATCH");
        check(!rtBadAbi.isInitialized(), "not initialized after abi mismatch");
        rtBadAbi.shutdown();

        // 2. Mismatched native schema hash fails loudly.
        MockBackend badHash = new MockBackend();
        badHash.schemaHash = HostAbi.ABI_SCHEMA_HASH ^ 0xFFL;
        final HostCoreRuntime rtBadHash = new HostCoreRuntime(badHash, tmp.resolve("g2"), HostAbi.MC_26_1_2, true, false, false);
        expectThrows(IllegalStateException.class, "schema hash mismatch", new ThrowingRunnable() {
            @Override public void run() { rtBadHash.init(); }
        });
        check(hasDiagCode(rtBadHash.diagnostics(), "ABI_SCHEMA_MISMATCH"), "diag ABI_SCHEMA_MISMATCH");
        rtBadHash.shutdown();

        // 3. Explicit schema hash mismatch fails loudly.
        MockBackend good = new MockBackend();
        final HostCoreRuntime rtExp = new HostCoreRuntime(good, tmp.resolve("g3"), HostAbi.MC_26_1_2, true, false, false);
        expectThrows(IllegalStateException.class, "explicit schema mismatch", new ThrowingRunnable() {
            @Override public void run() { rtExp.init(0L, HostAbi.ABI_SCHEMA_HASH ^ 1L); }
        });
        rtExp.shutdown();

        // 4. Unavailable schema query fails when strict=true, warns when strict=false.
        MockBackend noQuery = new MockBackend();
        noQuery.reportSchemaHash = false;
        final HostCoreRuntime rtStrict = new HostCoreRuntime(noQuery, tmp.resolve("g4"), HostAbi.MC_26_1_2, true, false, false);
        rtStrict.setStrictSchemaHash(true);
        expectThrows(IllegalStateException.class, "strict missing schema query", new ThrowingRunnable() {
            @Override public void run() { rtStrict.init(); }
        });
        rtStrict.shutdown();

        MockBackend noQueryRelaxed = new MockBackend();
        noQueryRelaxed.reportSchemaHash = false;
        HostCoreRuntime rtRelaxed = new HostCoreRuntime(noQueryRelaxed, tmp.resolve("g5"), HostAbi.MC_26_1_2, true, false, false);
        check(rtRelaxed.init(), "relaxed init succeeds");
        check(hasDiagCode(rtRelaxed.diagnostics(), "ABI_SCHEMA_UNAVAILABLE"), "diag ABI_SCHEMA_UNAVAILABLE");
        rtRelaxed.shutdown();

        // 5. Valid ABI + matching schema hash populates HostFrame and 5 rings.
        MockBackend ok = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(ok, tmp.resolve("g6"), HostAbi.MC_1_21_1, true, true, false);
        checkEq(HostAbi.HOST_FRAME_BYTES, rt.hostFrame().byteSize(), "hostFrame 4096 B");
        checkEq(0L, rt.hostFrame().address() & (HostAbi.ALIGNMENT - 1L), "hostFrame 128-byte aligned");
        checkEq(HostAbi.FRAME_MAGIC, rt.hostFrame().getInt(HostAbi.HF_MAGIC), "MRW1 magic");
        checkEq(HostAbi.ABI_VERSION, rt.hostFrame().getInt(HostAbi.HF_ABI_VERSION), "abi_version");
        checkEq(HostAbi.MC_1_21_1, rt.hostFrame().getInt(HostAbi.HF_MC_VERSION_ID), "mc_version");
        checkEq(rt.rings().clientEvent.address(), rt.hostFrame().getLong(HostAbi.HF_CLIENT_EVENT_RING_ADDR), "ce addr");
        checkEq(rt.rings().serverEvent.address(), rt.hostFrame().getLong(HostAbi.HF_SERVER_EVENT_RING_ADDR), "se addr");
        checkEq(rt.rings().clientCmd.address(), rt.hostFrame().getLong(HostAbi.HF_CLIENT_CMD_RING_ADDR), "cc addr");
        checkEq(rt.rings().serverCmd.address(), rt.hostFrame().getLong(HostAbi.HF_SERVER_CMD_RING_ADDR), "sc addr");
        checkEq(rt.rings().diag.address(), rt.hostFrame().getLong(HostAbi.HF_DIAG_RING_ADDR), "dg addr");
        check(rt.init(0x1234L), "valid init");
        checkEq(0x1234L, ok.lastGlLoader, "glLoader forwarded");
        rt.shutdown();
    }

    private static void testSystemPropertyForwarding(Path tmp) {
        MockBackend backend = new MockBackend();
        Path gameDir = tmp.resolve("game-cfg");
        Path worldDir = tmp.resolve("world-cfg");
        HostCoreRuntime rt = new HostCoreRuntime(backend, gameDir, HostAbi.MC_26_1_2, true, true, false);
        Properties props = new Properties();
        props.setProperty("marrow.perf.enabled", "true");
        props.setProperty("marrow.perf.idle", "false");
        props.setProperty("marrow.bloodstream.pack", "0");
        props.setProperty("marrow.vessel.lazy_dfu", "true");
        props.setProperty("marrow.agent", "true");
        props.setProperty("marrow.headless", "true");
        props.setProperty("marrow.world_dir", worldDir.toString());
        props.setProperty("marrow.untracked", "skip-me");
        props.setProperty("other.prop", "skip-me-too");

        int sent = rt.forwardSystemProperties(props);
        checkEq(8, sent, "forwarded 8 config keys (game_dir + 7 marrow.*)");
        checkEq(gameDir.toAbsolutePath().toString(), backend.configs.get("game_dir"), "game_dir");
        checkEq("true", backend.configs.get("perf.enabled"), "perf.enabled");
        checkEq("false", backend.configs.get("perf.idle"), "perf.idle");
        checkEq("0", backend.configs.get("bloodstream.pack"), "bloodstream.pack");
        checkEq("true", backend.configs.get("vessel.lazy_dfu"), "vessel.lazy_dfu");
        checkEq("true", backend.configs.get("agent"), "agent");
        checkEq("true", backend.configs.get("headless"), "headless");
        checkEq(worldDir.toString(), backend.configs.get("world_dir"), "world_dir");
        check(!backend.configs.containsKey("untracked"), "untracked not forwarded");
        checkEq(worldDir.toAbsolutePath(), rt.worldDir(), "runtime worldDir updated");
        rt.shutdown();
    }

    private static void testMultiClotAndCorruptClot(Path tmp) throws IOException {
        Path dir = tmp.resolve("clots");
        Files.createDirectories(dir);

        byte[] mvmap = buildMvmap(HostAbi.MC_1_21_1,
            new String[][] { { "net/minecraft/test/Sample", "obf/S" } },
            new String[][] { { "net/minecraft/test/Sample", "compute", "(I)I", "a", "(I)I" } }
        );
        byte[] mcpt1 = buildMcpt(Collections.singletonList(
            new McptSpec("net/minecraft/test/Sample", "compute", "(I)I",
                "com/marrow/hostcore/HostCoreIntegrationTest$HookSink", "onHead", "(Ljava/lang/Object;I)V",
                HostAbi.MC_1_21_1, HostAbi.MC_1_21_1, (short) 10,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                McptPatchReader.PatchKind.HEAD_HOOK)
        ));
        byte[] mcpt2 = buildMcpt(Collections.singletonList(
            new McptSpec("net/minecraft/test/Sample", "compute", "(I)I",
                "com/marrow/hostcore/HostCoreIntegrationTest$HookSink", "onTail", "(Ljava/lang/Object;I)V",
                HostAbi.MC_1_21_1, HostAbi.MC_1_21_1, (short) 20,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                McptPatchReader.PatchKind.TAIL_HOOK)
        ));

        Path clot0 = dir.resolve("a.clot");
        Path clot1 = dir.resolve("b.clot");
        Files.write(clot0, buildClot(mvmap, mcpt1));
        Files.write(clot1, buildClot(null, mcpt2));

        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, dir, HostAbi.MC_1_21_1, true, false, false);
        int mounted = rt.mountClots(clot0.toString() + File.pathSeparator + clot1.toString());
        checkEq(2, mounted, "mounted 2 clots");
        checkEq(2, rt.mountedClotCount(), "mountedClotCount");

        SymbolTable sym = rt.loadMappingsFromMountedClots();
        checkEq("obf/S", sym.findClass("net/minecraft/test/Sample"), "mvmap from clot0");
        SymbolTable.Entry me = sym.findMethod("net/minecraft/test/Sample", "compute", "(I)I");
        check(me != null && "a".equals(me.name()), "mvmap method from clot0");

        McptPatchReader.PatchTable merged = rt.loadMcptPatchesFromMountedClots();
        checkEq(2, merged.size(), "merged 2 MCPT1 entries across 2 clots");
        check((rt.hostFrame().getLong(HostAbi.HF_HOST_CAPS_MASK) & HostAbi.HCAP_AOT_PATCHES) != 0L, "HCAP_AOT_PATCHES set");

        // Cap at 16 slots and warn on overflow.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 18; i++) {
            Path p = dir.resolve("slot" + i + ".clot");
            Files.write(p, buildClot(null, null));
            if (i > 0) {
                sb.append(File.pathSeparator);
            }
            sb.append(p.toString());
        }
        int capped = rt.mountClots(sb.toString());
        checkEq(HostCoreRuntime.MAX_CLOT_SLOTS, capped, "clot mount capped at 16");
        check(hasDiagCode(rt.diagnostics(), "CLOT_SLOT_LIMIT"), "diag CLOT_SLOT_LIMIT");

        // Corrupt clot triggers BLAKE3-256 failure logged to diag ring.
        byte[] badBytes = buildClot(mvmap, mcpt1);
        badBytes[badBytes.length - 1] ^= 0x01;
        Path badClot = dir.resolve("corrupt.clot");
        Files.write(badClot, badBytes);
        rt.mountClots(badClot.toString());
        rt.loadMappingsFromMountedClots();
        rt.loadMcptPatchesFromMountedClots();
        check(hasDiagCode(rt.diagnostics(), "CLOT_MVMAP_READ_FAIL"), "diag CLOT_MVMAP_READ_FAIL");
        check(hasDiagCode(rt.diagnostics(), "CLOT_MCPT_READ_FAIL"), "diag CLOT_MCPT_READ_FAIL");
        rt.shutdown();
    }

    private static void testForeignSymbolTablesAreRefused(Path tmp) throws IOException {
        Path dir = tmp.resolve("foreign-mvmap");
        Files.createDirectories(dir);
        String[][] cls = { { "net/minecraft/test/Sample", "obf/S" } };
        byte[] map21 = buildMvmap(HostAbi.MC_1_21_1, cls, new String[0][]);
        byte[] map26 = buildMvmap(HostAbi.MC_26_1_2, new String[0][], new String[0][]);
        Path pack21 = dir.resolve("pack21.clot");
        Path pack26 = dir.resolve("pack26.clot");
        Path neutral = dir.resolve("neutral.clot");
        Path mvmap21 = dir.resolve("table21.mvmap");
        Files.write(pack21, buildClot(map21, null));
        Files.write(pack26, buildClot(map26, null));
        Files.write(neutral, buildClot(null, null));
        Files.write(mvmap21, map21);

        // Readable names on 26.1.2 do not excuse a foreign pack: its recipes and assets are foreign too.
        checkForeignPackRefused(dir, HostAbi.MC_26_1_2, "26.1.2", pack21, "1.21.1", pack21);
        checkForeignPackRefused(dir, HostAbi.MC_1_21_1, "1.21.1", pack26, "26.1.2", pack26);
        checkForeignPackRefused(dir, HostAbi.MC_1_7_10, "1.7.10", pack21, "1.21.1", pack21);
        // A matching or version-neutral pack in front must not hide a foreign one behind it.
        checkForeignPackRefused(dir, HostAbi.MC_26_1_2, "26.1.2", pack21, "1.21.1", pack26, pack21);
        checkForeignPackRefused(dir, HostAbi.MC_26_1_2, "26.1.2", pack21, "1.21.1", neutral, pack21);

        final HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), dir, HostAbi.MC_26_1_2, true, false, false);
        String fromFile = messageOf(IllegalStateException.class, "foreign -Dmarrow.mvmap file", new ThrowingRunnable() {
            @Override public void run() throws Exception { rt.loadMappingsFromFile(mvmap21); }
        });
        check(fromFile.contains(mvmap21.toString()), "names the table file: " + fromFile);
        check(fromFile.contains("marrow mvmap dump --mc 26.1.2 -o " + mvmap21), "names the dump command: " + fromFile);

        rt.mountClots(Arrays.asList(neutral, pack26));
        checkEq(HostAbi.MC_26_1_2, rt.loadMappingsFromMountedClots().mcCode(), "matching pack behind a neutral one loads");
        rt.shutdown();

        HostCoreRuntime rt21 = new HostCoreRuntime(new MockBackend(), dir, HostAbi.MC_1_21_1, true, false, false);
        rt21.mountClots(Collections.singletonList(neutral));
        rt21.loadMappingsFromMountedClots();
        HostDiagRing.Entry missing = findDiag(rt21.diagnostics(), "MVMAP_EMPTY");
        check(missing != null && missing.severity() == HostDiagRing.Severity.ERROR,
            "an obfuscated game without a table is an error: " + missing);
        check(missing.message().contains("--mc 1.21.1"), "says how to get a table: " + missing);
        rt21.shutdown();
    }

    private static void checkForeignPackRefused(
        Path dir, int runningCode, String running, Path foreign, String foreignVersion, Path... packs
    ) {
        final HostCoreRuntime rt = new HostCoreRuntime(new MockBackend(), dir, runningCode, true, false, false);
        rt.mountClots(Arrays.asList(packs));
        String label = foreign.getFileName() + " on " + running;
        String msg = messageOf(IllegalStateException.class, label, new ThrowingRunnable() {
            @Override public void run() { rt.loadMappingsFromMountedClots(); }
        });
        check(msg.contains(foreign.toString()), label + " names the pack: " + msg);
        check(msg.contains("Minecraft " + foreignVersion), label + " names the pack version: " + msg);
        check(msg.contains("Minecraft " + running), label + " names the running version: " + msg);
        check(msg.contains("marrow fuse --compile <mod-dir> --mc " + running + " -o " + foreign),
            label + " names the fix: " + msg);
        checkEq(runningCode, rt.symbolTable().mcCode(), label + " keeps the foreign table out");
        rt.shutdown();
    }

    private static void testTransformerAndCache(Path tmp) throws Exception {
        Path dir = tmp.resolve("xform");
        Files.createDirectories(dir);

        byte[] mvmap = buildMvmap(HostAbi.MC_1_21_1,
            new String[][] { { "net/minecraft/test/Sample", "obf/S" } },
            new String[][] { { "net/minecraft/test/Sample", "compute", "(I)I", "a", "(I)I" } }
        );
        byte[] mcpt = buildMcpt(Arrays.asList(
            new McptSpec("net/minecraft/test/Sample", "compute", "(I)I",
                "com/marrow/hostcore/HostCoreIntegrationTest$HookSink", "onHead", "(Ljava/lang/Object;I)V",
                HostAbi.MC_1_21_1, HostAbi.MC_1_21_1, (short) 5,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                McptPatchReader.PatchKind.HEAD_HOOK),
            new McptSpec("net/minecraft/test/Sample", "compute", "(I)I",
                "com/marrow/hostcore/HostCoreIntegrationTest$HookSink", "onVeto", "(Ljava/lang/Object;I)Z",
                HostAbi.MC_1_21_1, HostAbi.MC_1_21_1, (short) 10,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                McptPatchReader.PatchKind.HEAD_VETO),
            new McptSpec("net/minecraft/test/Sample", "compute", "(I)I",
                "com/marrow/hostcore/HostCoreIntegrationTest$HookSink", "onTail", "(Ljava/lang/Object;I)V",
                HostAbi.MC_1_21_1, HostAbi.MC_1_21_1, (short) 20,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                McptPatchReader.PatchKind.TAIL_HOOK),
            new McptSpec("net/minecraft/test/Sample", "marrow$cachedRenderer", "Ljava/lang/Object;",
                "", "", "",
                HostAbi.MC_1_21_1, HostAbi.MC_1_21_1, (short) 30,
                McptPatchReader.FLAG_NONE,
                McptPatchReader.PatchKind.INJECT_CACHED_FIELD),
            new McptSpec("net/minecraft/test/Sample", "other", "()Ljava/lang/Object;",
                "com/marrow/bridge/VesselRuntime", "internVoxelShape", "(Ljava/lang/Object;)Ljava/lang/Object;",
                HostAbi.MC_1_21_1, HostAbi.MC_1_21_1, (short) 40,
                McptPatchReader.FLAG_OPTIONAL,
                McptPatchReader.PatchKind.DEDUPLICATE_RETURN)
        ));

        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, dir, HostAbi.MC_1_21_1, true, false, false);
        rt.loadMappings(mvmap);
        rt.loadMcptPatches(mcpt);
        byte[] agentHash = Blake3.hash("agent-v1".getBytes(StandardCharsets.UTF_8));
        TransformCache cache = rt.openTransformCache(dir.resolve("cache"), agentHash);

        HostCoreAgent.CoreClassTransformer transformer = new HostCoreAgent.CoreClassTransformer(
            HostAbi.MC_1_21_1, false, rt.symbolTable(), rt.patchTable(), cache, rt.diagnostics()
        );
        checkEq(1, transformer.targetClassCount(), "1 target class");
        check(transformer.targetsClass("obf/S"), "targets obf/S");
        check(transformer.transform(null, "java/lang/Object", null, null, new byte[4]) == null, "excluded java/");
        check(transformer.transform(null, "obf/Other", null, null, new byte[4]) == null, "untouched class");

        byte[] rawClass = buildSampleClassBytes("obf/S", "a");
        byte[] patched1 = transformer.transform(HostCoreIntegrationTest.class.getClassLoader(), "obf/S", null, null, rawClass);
        check(patched1 != null && !Arrays.equals(rawClass, patched1), "class transformed");
        checkEq(1L, cache.missCount(), "cold miss");
        checkEq(0L, cache.hitCount(), "cold hit");
        check(!hasDiagCode(rt.diagnostics(), "PATCH_KIND_DEFERRED") && hasDiagCode(rt.diagnostics(), McptLowerer.DIAG_METHOD_OPTIONAL_MISS), "zero deferred patch kinds");

        // Second call hits TransformCache.
        byte[] patched2 = transformer.transform(HostCoreIntegrationTest.class.getClassLoader(), "obf/S", null, null, rawClass);
        check(Arrays.equals(patched1, patched2), "cached bytes identical");
        checkEq(1L, cache.hitCount(), "warm hit");

        // Execute transformed bytecode in a child ClassLoader!
        ByteArrayClassLoader loader = new ByteArrayClassLoader(HostCoreIntegrationTest.class.getClassLoader());
        Class<?> cls = loader.define("obf.S", patched1);
        Object instance = cls.getDeclaredConstructor().newInstance();
        HookSink.reset();
        Object res1 = cls.getMethod("a", int.class).invoke(instance, Integer.valueOf(5));
        checkEq(Integer.valueOf(15), res1, "a(5) == 15");
        checkEq(1, HookSink.headCalls.get(), "head hook called");
        checkEq(5, HookSink.lastArg.get(), "head hook arg");
        checkEq(1, HookSink.tailCalls.get(), "tail hook called");

        // Veto path skips body and tail, returns 0.
        HookSink.reset();
        HookSink.vetoNext = true;
        Object res2 = cls.getMethod("a", int.class).invoke(instance, Integer.valueOf(9));
        checkEq(Integer.valueOf(0), res2, "vetoed a(9) == 0");
        checkEq(1, HookSink.headCalls.get(), "head hook ran before veto");
        checkEq(0, HookSink.tailCalls.get(), "tail hook skipped on veto");

        // Injected field exists and stores values.
        java.lang.reflect.Field f = cls.getField("marrow$cachedRenderer");
        f.set(instance, "renderer-handle");
        checkEq("renderer-handle", f.get(instance), "injected field readable");

        // Changing agent hash invalidates cache for the real stage-scoped key.
        byte[] agentHash2 = Blake3.hash("agent-v2".getBytes(StandardCharsets.UTF_8));
        TransformCache cache2 = rt.openTransformCache(dir.resolve("cache"), agentHash2);
        HostCoreAgent.CoreClassTransformer transformer2 = new HostCoreAgent.CoreClassTransformer(
            HostAbi.MC_1_21_1, false, rt.symbolTable(), rt.patchTable(), cache2, rt.diagnostics()
        );
        byte[] patched3 = transformer2.transform(HostCoreIntegrationTest.class.getClassLoader(), "obf/S", null, null, rawClass);
        check(Arrays.equals(patched1, patched3), "re-transformed bytes match after agent hash change");
        checkEq(1L, cache2.missCount(), "agent hash change invalidates cache");
        checkEq(0L, cache2.hitCount(), "no warm hit after agent hash change");

        // Corrupt classfile logs TRANSFORM_ERROR instead of throwing.
        byte[] badCls = new byte[32];
        byte[] badOut = transformer.transform(null, "obf/S", null, null, badCls);
        check(badOut == null, "corrupt classfile returns null");
        checkEq(1L, transformer.errorCount(), "errorCount == 1");
        check(hasDiagCode(rt.diagnostics(), "TRANSFORM_ERROR"), "diag TRANSFORM_ERROR");
        rt.shutdown();
    }

    private static void testDualDomainCommandsAndValidation(Path tmp) {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("cmd"), HostAbi.MC_1_21_1, true, false, false);
        rt.init();

        long swordHash = Xxh64.hash("marrow:ender_sword");
        ItemDef88 swordDef = new ItemDef88(
            1, "marrow:ender_sword", swordHash, 0, 0,
            16, 14, 1561, ItemDef88.RARITY_RARE, ItemDef88.ITEM_WEAPON,
            3, ItemDef88.ARMOR_NONE, 8.0f, 1.6f, 1.0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0
        );
        rt.loadItemDefs(new ItemDef88[] { swordDef });

        long playerId = 42L;
        check(rt.playerInvSync().registerPlayer(playerId), "register player");

        final List<PlayerInvSync.ValidatedCommand> receivedInv = new ArrayList<PlayerInvSync.ValidatedCommand>();
        rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
            @Override
            public boolean onApplyInventoryCommand(PlayerInvSync.ValidatedCommand command) {
                receivedInv.add(command);
                return true;
            }
        });

        // 1. Intern canonical MCP1 component via CMD_COMPONENT_INTERN.
        int metaId = 0x80000042;
        byte[] mcp1 = ComponentInternBridge.encodePatchChecked(Collections.singletonList(
            ComponentInternBridge.ComponentEntry.present(
                ComponentInternBridge.KEY_DAMAGE,
                ComponentInternBridge.encodeI32Payload(17)
            )
        ));
        byte[] internPayload = HostCoreRuntime.encodeComponentInternPayload(metaId, 0, mcp1);
        check(rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
            HostAbi.CMD_COMPONENT_INTERN, 0, internPayload, 0, internPayload.length)), "push intern");

        // 2. CMD_SET_PLAYER_SLOT with amount=50 (clamped to ItemDef88 maxStack=16) preserving metaId.
        byte[] setSlot = PlayerInvSync.encodeSetPlayerSlotCmd(3, 50, swordHash, playerId, metaId);
        check(rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
            HostAbi.CMD_SET_PLAYER_SLOT, 0, setSlot, 0, setSlot.length)), "push setSlot");

        // 3. CMD_SET_CARRIED preserving metaId.
        byte[] setCarried = PlayerInvSync.encodeSetCarriedCmd(2, metaId, swordHash, playerId);
        check(rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
            HostAbi.CMD_SET_CARRIED, 0, setCarried, 0, setCarried.length)), "push setCarried");

        // 4. CMD_DROP_ITEM preserving metaId.
        byte[] dropItem = PlayerInvSync.encodeDropItemCmd(1, metaId, swordHash, playerId);
        check(rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
            HostAbi.CMD_DROP_ITEM, 0, dropItem, 0, dropItem.length)), "push dropItem");

        // 5. Unknown meta_id must be rejected fail-closed without stripping components.
        byte[] badMeta = PlayerInvSync.encodeSetPlayerSlotCmd(4, 1, swordHash, playerId, 0x80009999);
        check(rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
            HostAbi.CMD_SET_PLAYER_SLOT, 0, badMeta, 0, badMeta.length)), "push badMeta");

        // 6. CMD_PORT_MIRROR_SYNC with 2 slots.
        long pos64 = WorldEventGate.packBlockPos(10, 70, -20);
        PortMirrorContainer.Slot[] slots = new PortMirrorContainer.Slot[] {
            PortMirrorContainer.Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, swordHash, 32, 64, metaId),
            PortMirrorContainer.Slot.item(1, PortMirrorContainer.PORT_DIR_EXTRACT, Xxh64.hash("minecraft:iron_ingot"), 64, 64, 0)
        };
        byte[] portPayload = HostCoreRuntime.encodePortMirrorSyncPayload(
            0, PortMirrorContainer.FACE_UP, PortMirrorContainer.PORT_KIND_ITEM, pos64, 7L, slots);
        check(rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
            HostAbi.CMD_PORT_MIRROR_SYNC, 0, portPayload, 0, portPayload.length)), "push port sync");

        // 7. Unknown opcode + truncated + wrong domain on serverCmd.
        check(rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(0x1234, 0, new byte[0], 0, 0)), "push unknown");
        check(rt.rings().serverCmd.tryPush(new byte[] { 1, 2, 3 }), "push truncated");
        byte[] soundBytes = new byte[SoundCommandQueue.CMD_SOUND_BYTES];
        SoundCommandQueue.encodePayload(Xxh64.hash("minecraft:entity.experience_orb.pickup"), 1L, 1f, 2f, 3f, 0.8f, 1.2f, soundBytes, 0);
        check(rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
            HostAbi.CMD_SOUND, 0, soundBytes, 0, soundBytes.length)), "push wrong domain server");

        // 8. Push sound commands onto clientCmd + wrong domain server cmd.
        int soundFlags = SoundCommandQueue.packFlags(false, false, false, false, SoundCommandQueue.CATEGORY_PLAYERS);
        check(rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
            HostAbi.CMD_SOUND, soundFlags, soundBytes, 0, soundBytes.length)), "push sound client");
        byte[] oggBytes = new byte[SoundCommandQueue.CMD_SOUND_BYTES];
        SoundCommandQueue.encodePayload(Xxh64.hash("marrow:sounds/hum.ogg"), 2L, 0f, 0f, 0f, 1.0f, 1.0f, oggBytes, 0);
        check(rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
            HostAbi.CMD_PLAY_SOUND_OGG, soundFlags, oggBytes, 0, oggBytes.length)), "push ogg client");
        check(rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
            HostAbi.CMD_SET_PLAYER_SLOT, 0, setSlot, 0, setSlot.length)), "push wrong domain client");

        // onClientTick must NOT touch serverCmd.
        final List<SoundCommandQueue.SoundCommand> played = new ArrayList<SoundCommandQueue.SoundCommand>();
        rt.setSoundPlayer(new SoundCommandQueue.SoundPlayer() {
            @Override public void play(SoundCommandQueue.SoundCommand cmd) { played.add(cmd); }
        });
        rt.onClientTick();
        checkEq(2, played.size(), "client drained 2 sound cmds");
        check(!played.get(0).oggAsset, "first sound is vanilla");
        check(played.get(1).oggAsset, "second sound is ogg");
        check(!rt.rings().serverCmd.isEmpty(), "clientTick did not drain serverCmd");

        // onServerTick drains serverCmd and preserves meta_id.
        rt.onServerTick();
        check(rt.rings().serverCmd.isEmpty(), "serverTick drained serverCmd");
        check(rt.componentBridge().contains(metaId), "metaId interned");
        checkEq(3, receivedInv.size(), "3 valid inventory cmds accepted");
        PlayerInvSync.MirrorStack s3 = rt.playerInvSync().getSlot(playerId, 3);
        checkEq(16, s3.count(), "clamped to ItemDef88 maxStack=16");
        checkEq(metaId, s3.metaId(), "slot 3 metaId preserved");
        checkEq(metaId, rt.playerInvSync().getCarried(playerId).metaId(), "carried metaId preserved");
        checkEq(HostAbi.CMD_DROP_ITEM, receivedInv.get(2).opcode(), "drop cmd forwarded");
        check(Arrays.equals(mcp1, receivedInv.get(0).canonicalMcp1()), "canonical MCP1 preserved");
        check(rt.playerInvSync().getSlot(playerId, 4).isEmpty(), "rejected unknown metaId did not mutate slot 4");

        PortMirrorContainer port = rt.portStore().getPort(0, 10, 70, -20, PortMirrorContainer.FACE_UP);
        check(port != null && port.getContainerSize() == 2, "port synced with 2 slots");
        checkEq(metaId, port.getSlot(0).metaId, "port slot 0 metaId preserved");
        check(port.getComparatorLevel() > 0, "port comparator non-zero");

        // Remove port via flag.
        byte[] rmPayload = HostCoreRuntime.encodePortMirrorSyncPayload(
            0, PortMirrorContainer.FACE_UP, PortMirrorContainer.PORT_KIND_ITEM, pos64, 8L, null);
        check(rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
            HostAbi.CMD_PORT_MIRROR_SYNC, HostCoreRuntime.PORT_SYNC_FLAG_REMOVE, rmPayload, 0, rmPayload.length)), "push remove port");
        rt.onServerTick();
        check(rt.portStore().getPort(0, 10, 70, -20, PortMirrorContainer.FACE_UP) == null, "port removed");

        check(hasDiagCode(rt.diagnostics(), "CMD_INV_REJECTED"), "diag CMD_INV_REJECTED");
        check(hasDiagCode(rt.diagnostics(), "CMD_UNKNOWN_OPCODE"), "diag CMD_UNKNOWN_OPCODE");
        check(hasDiagCode(rt.diagnostics(), "CMD_TRUNCATED"), "diag CMD_TRUNCATED");
        check(hasDiagCode(rt.diagnostics(), "CMD_WRONG_DOMAIN"), "diag CMD_WRONG_DOMAIN");
        rt.shutdown();
    }

    private static void testNativeDiagRing(Path tmp) {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("diag"), HostAbi.MC_26_1_2, true, false, false);
        byte[] structured = HostCoreRuntime.encodeNativeDiagRecord(HostDiagRing.Severity.ERROR, 3, "MOD_OOM", "arena full");
        byte[] raw = "plain native notice".getBytes(StandardCharsets.UTF_8);
        check(rt.rings().diag.tryPush(structured), "push structured diag");
        check(rt.rings().diag.tryPush(raw), "push raw diag");
        rt.onClientTick();
        check(hasDiagCode(rt.diagnostics(), "MOD_OOM"), "structured native diag drained");
        check(hasDiagCode(rt.diagnostics(), "NATIVE_DIAG"), "raw native diag drained");
        check(rt.diagnostics().toJson().contains("\"MOD_OOM\""), "diag JSON contains code");
        rt.shutdown();
    }

    private static void testDiagnosticsReachAgentState(Path tmp) {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("diag-state"), HostAbi.MC_26_1_2, true, true, false);
        rt.init();
        rt.diagnostics().info("QUIET", "routine detail");
        rt.diagnostics().warn("CLOT_MISSING", "first \"pack\"");
        rt.diagnostics().warn("CLOT_MISSING", "second pack");
        check(rt.rings().diag.tryPush(
            HostCoreRuntime.encodeNativeDiagRecord(HostDiagRing.Severity.ERROR, 3, "MOD_OOM", "arena full")
        ), "push native diag");
        rt.onClientTick();

        String published = String.valueOf(backend.configs.get("host.diag"));
        check(published.startsWith("[{\"severity\":\"ERROR\",\"code\":\"MOD_OOM\",\"mod_slot\":3,\"message\":\"arena full\"},"
            + "{\"severity\":\"WARN\",\"code\":\"CLOT_MISSING\",\"mod_slot\":-1,\"message\":\"second pack\"}"),
            "newest problem first, one per code: " + published);
        check(!published.contains("QUIET"), "INFO entries stay in the ring: " + published);

        backend.configs.remove("host.diag");
        rt.onClientTick();
        check(!backend.configs.containsKey("host.diag"), "an unchanged ring is not published again");
        rt.shutdown();
    }

    private static void testWorldEventGateAndBlockEvents(Path tmp) {
        MockBackend backend = new MockBackend();
        backend.hooksMask = HostAbi.HOOK_BLOCK_INTERACT | HostAbi.HOOK_BLOCK_BREAK;
        backend.nextOutFlags = HostAbi.OUT_CANCEL_INTERACT;
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("evt"), HostAbi.MC_1_21_1, true, false, false);
        rt.init();

        // Client-side dropped.
        int cOut = rt.onBlockEvent(true, false, WorldEventGate.EV_BLOCK_INTERACT, 1L, 0, 1, 2, 3, 1, null, 0, false, null);
        checkEq(0, cOut, "client block event returns 0");
        checkEq(1L, rt.worldEventGate().droppedClientCount(), "client dropped count");
        check(rt.rings().serverEvent.isEmpty(), "no event pushed for client");

        // Server-side accepted and dispatched.
        int sOut = rt.onBlockEvent(false, false, WorldEventGate.EV_BLOCK_INTERACT, 1L, 0,
            WorldEventGate.packBlockPos(1, 2, 3), 1, 77, 2, 0, true, null);
        checkEq(HostAbi.OUT_CANCEL_INTERACT, sOut, "server block event returns veto");
        check(!rt.rings().serverEvent.isEmpty(), "server event pushed");
        check(rt.rings().clientEvent.isEmpty(), "client event ring untouched");
        byte[] ev = rt.rings().serverEvent.tryPop();
        checkEq(16, ev.length, "16-byte EventRecord");
        checkEq(WorldEventGate.EV_BLOCK_INTERACT, HostCoreRuntime.readU16Le(ev, 0), "EV_BLOCK_INTERACT kind");

        // Duplicate in same tick suppressed.
        int dup = rt.onBlockEvent(false, false, WorldEventGate.EV_BLOCK_INTERACT, 1L, 0,
            WorldEventGate.packBlockPos(1, 2, 3), 1, 77, 2, 0, true, null);
        checkEq(0, dup, "duplicate returns 0");
        checkEq(1L, rt.worldEventGate().droppedDedupCount(), "dedup dropped count");

        // Passive removal inside player destroy suppressed.
        rt.worldEventGate().enterPlayerDestroy();
        rt.onBlockEvent(false, true, WorldEventGate.EV_BLOCK_BREAK, 1L, 0,
            WorldEventGate.packBlockPos(4, 5, 6), 0, 77, 0, 0, false, null);
        rt.worldEventGate().exitPlayerDestroy();
        checkEq(1L, rt.worldEventGate().droppedPassiveCount(), "passive dropped count");

        // Next server tick accepts again.
        rt.onServerTick();
        int nextOut = rt.onBlockEvent(false, false, WorldEventGate.EV_BLOCK_INTERACT, 1L, 0,
            WorldEventGate.packBlockPos(1, 2, 3), 1, 77, 2, 0, true, null);
        checkEq(HostAbi.OUT_CANCEL_INTERACT, nextOut, "next tick accepted");
        rt.shutdown();
    }

    private static void testInputRenderAndCameraOverride(Path tmp) {
        MockBackend backend = new MockBackend();
        backend.hooksMask = HostAbi.HOOK_FRAME_BEGIN | HostAbi.HOOK_WORLD_POST | HostAbi.HOOK_HUD_2D;
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("ren"), HostAbi.MC_26_1_2, true, false, false);
        rt.init();

        rt.inputNormalizer().updateGlfwViewport(2560, 1440, 1280, 720, 0);
        rt.inputNormalizer().updateGlfwMouse(640.0, 360.0);
        rt.inputNormalizer().setKeyMods(true, false, false, false);
        rt.renderFrameSync().setTargets(3, 11, 12);
        rt.renderFrameSync().setCamera(10.0, 64.0, -30.0, 90.0f, 0.0f);

        backend.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_FRAME_BEGIN) {
                    frame.putInt(HostAbi.HF_OUT_FREECAM_ACTIVE, 1);
                    frame.putFloat(HostAbi.HF_OUT_FOV_SCALE, 0.5f);
                    frame.putDouble(HostAbi.HF_OUT_FREECAM_POS, 100.0);
                    frame.putDouble(HostAbi.HF_OUT_FREECAM_POS + 8, 75.0);
                    frame.putDouble(HostAbi.HF_OUT_FREECAM_POS + 16, -200.0);
                    frame.putFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH, 45.0f);
                    frame.putFloat(HostAbi.HF_OUT_FREECAM_YAW_PITCH + 4, -15.0f);
                    return HostAbi.OUT_CAMERA_OVERRIDE;
                }
                if (hookBit == HostAbi.HOOK_WORLD_POST) {
                    frame.putInt(HostAbi.HF_OUT_FLAGS, 0);
                    frame.putInt(HostAbi.HF_OUT_FREECAM_ACTIVE, 0);
                }
                return 0;
            }
        };

        rt.onFrameBegin();
        checkEq(2560, rt.hostFrame().getInt(HostAbi.HF_FB_WIDTH), "fb_width flushed");
        checkEq(1280.0f, rt.hostFrame().getFloat(HostAbi.HF_MOUSE_X), "mouse_x scaled to physical");
        check(rt.renderFrameSync().isCameraOverrideActive(), "camera override active");
        checkEq(100.0, rt.renderFrameSync().getCamX(), "freecam x");
        checkEq(75.0, rt.renderFrameSync().getCamY(), "freecam y");
        checkEq(-200.0, rt.renderFrameSync().getCamZ(), "freecam z");
        checkEq(0.5f, rt.renderFrameSync().getFovScale(), "fov scale");

        rt.onWorldPost();
        check(!rt.renderFrameSync().isCameraOverrideActive(), "camera override cleared");

        rt.onHud2d(0.75f);
        checkEq(0.75f, rt.hostFrame().getFloat(HostAbi.HF_PARTIAL_TICK), "partialTick written");
        rt.shutdown();
    }

    private static void testWorldIdMapPersistence(Path tmp) {
        Path worldDir = tmp.resolve("save-world");
        MockBackend b1 = new MockBackend();
        HostCoreRuntime rt1 = new HostCoreRuntime(b1, tmp.resolve("g17a"), HostAbi.MC_1_7_10, true, false, false);
        rt1.init();
        rt1.worldIdMap17().reconcileBlocks("marrow:conduit", "marrow:alloy_smelter");
        rt1.worldIdMap17().reconcileItems("marrow:yeta_wrench");
        int conduitId = rt1.worldIdMap17().blockId("marrow:conduit");
        int wrenchId = rt1.worldIdMap17().itemId("marrow:yeta_wrench");
        check(conduitId >= WorldIdMap17.BLOCK_ID_MIN, "conduit id allocated");
        check(wrenchId >= WorldIdMap17.ITEM_ID_MIN, "wrench id allocated");
        rt1.onWorldSave(worldDir);
        check(Files.isRegularFile(worldDir.resolve("data").resolve("marrow").resolve("registry_remap.msav")), "remap file saved");
        rt1.shutdown();

        MockBackend b2 = new MockBackend();
        HostCoreRuntime rt2 = new HostCoreRuntime(b2, tmp.resolve("g17b"), HostAbi.MC_1_7_10, true, false, false);
        rt2.init();
        rt2.onWorldLoad(worldDir);
        checkEq(conduitId, rt2.worldIdMap17().blockId("marrow:conduit"), "conduit id restored");
        checkEq(wrenchId, rt2.worldIdMap17().itemId("marrow:yeta_wrench"), "wrench id restored");
        rt2.shutdown();
    }

    private static void testStartupDeduplicator(Path tmp) {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("dedup"), HostAbi.MC_1_21_1, true, false, false);
        rt.beginResourceReload();
        int[] a = rt.startupDeduplicator().internIntArray(new int[] { 1, 2, 3 });
        int[] b = rt.startupDeduplicator().internIntArray(new int[] { 1, 2, 3 });
        check(a == b, "internIntArray deduplicated");
        checkEq(1L, rt.startupDeduplicator().dedupHits(), "dedupHits == 1");
        rt.endResourceReload();
        checkEq(0L, rt.startupDeduplicator().retainedEntryCount(), "dedup cleared after reload");
        rt.shutdown();
    }

    private static void testBridgeWiringAndShutdown(Path tmp) {
        MockBackend backend = new MockBackend();
        backend.hooksMask = HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_SERVER_TICK | HostAbi.HOOK_SHUTDOWN;
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("bridge"), HostAbi.MC_26_1_2, true, false, false);
        rt.installIntoBridge();
        rt.init();

        checkEq(rt.hostFrame().address(), MarrowBridge.frameAddr, "bridge frameAddr");
        checkEq(rt.rings().serverCmd.address(), MarrowBridge.serverCmdRingAddr, "bridge serverCmdRingAddr");
        checkEq(backend.hooksMask, MarrowBridge.activeHooksMask, "bridge activeHooksMask");

        MarrowBridge.onTick(null, HostAbi.MC_26_1_2);
        MarrowBridge.onServerTick(null);
        checkEq(1L, rt.clientTickCount(), "bridge onTick routed");
        checkEq(1L, rt.serverTickCount(), "bridge onServerTick routed");

        rt.shutdown();
        rt.shutdown(); // idempotent
        checkEq(1, backend.shutdownCalls.get(), "shutdown called once");
        check(MarrowBridge.dispatcher == null, "bridge dispatcher cleared");
        checkEq(0L, MarrowBridge.activeHooksMask, "bridge mask cleared");
    }

    private static void testConcurrentDualDomainRings(Path tmp) throws Exception {
        MockBackend backend = new MockBackend();
        final HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("conc"), HostAbi.MC_26_1_2, true, false, false);
        rt.init();

        final int total = 2000;
        final AtomicInteger clientSeen = new AtomicInteger();
        final AtomicInteger serverSeen = new AtomicInteger();
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(2);

        rt.setClientCommandListener(new HostCoreRuntime.ClientCommandListener() {
            @Override
            public boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                if (opcode == HostAbi.CMD_CHAT) {
                    clientSeen.incrementAndGet();
                    return true;
                }
                return false;
            }
        });
        rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
            @Override
            public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                if (opcode == HostAbi.CMD_EXEC) {
                    serverSeen.incrementAndGet();
                    return true;
                }
                return false;
            }
        });

        Thread clientProd = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await();
                    byte[] msg = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CHAT, 0, new byte[] { 65 }, 0, 1);
                    int pushed = 0;
                    while (pushed < total) {
                        if (rt.rings().clientCmd.tryPush(msg)) {
                            pushed++;
                        } else {
                            Thread.yield();
                        }
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                } finally {
                    done.countDown();
                }
            }
        });
        Thread serverProd = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await();
                    byte[] msg = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EXEC, 0, new byte[] { 66 }, 0, 1);
                    int pushed = 0;
                    while (pushed < total) {
                        if (rt.rings().serverCmd.tryPush(msg)) {
                            pushed++;
                        } else {
                            Thread.yield();
                        }
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                } finally {
                    done.countDown();
                }
            }
        });

        clientProd.start();
        serverProd.start();
        start.countDown();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while ((clientSeen.get() < total || serverSeen.get() < total) && System.nanoTime() < deadline) {
            rt.drainClientCommands();
            rt.drainServerCommands();
            if (failure.get() != null) {
                break;
            }
        }
        check(done.await(5, TimeUnit.SECONDS), "producers finished");
        if (failure.get() != null) {
            throw new AssertionError("Producer failed", failure.get());
        }
        checkEq(total, clientSeen.get(), "all client cmds delivered");
        checkEq(total, serverSeen.get(), "all server cmds delivered");
        rt.shutdown();
    }

    private static void testAgentSelfTest() {
        String json = HostCoreAgent.Boot.runSelfTest();
        check(json != null && json.contains("\"ok\":true"), "self-test JSON ok");
        check(json.contains("\"abiVersion\":1"), "self-test JSON abiVersion");
        check(json.contains("\"frameBytes\":4096"), "self-test JSON frameBytes");
    }

    private static void testAgentBootInstall17AndShutdown(Path tmp) throws Exception {
        Path gameDir = tmp.resolve("boot17-game");
        Path cacheDir = tmp.resolve("boot17-cache");
        Files.createDirectories(gameDir);
        byte[] mvmap = buildMvmap(
            HostAbi.MC_1_7_10,
            new String[][] {
                { Mc17PatchPlan.MC_MINECRAFT_SERVER, Mc17PatchPlan.MC_MINECRAFT_SERVER }
            },
            new String[][] {
                { Mc17PatchPlan.MC_MINECRAFT_SERVER, "tick", "()V", "u", "()V" }
            }
        );
        Path mvmapFile = tmp.resolve("boot17.mvmap");
        Files.write(mvmapFile, mvmap);

        final List<ClassFileTransformer> added = new ArrayList<ClassFileTransformer>();
        final List<ClassFileTransformer> removed = new ArrayList<ClassFileTransformer>();
        Instrumentation inst = (Instrumentation) Proxy.newProxyInstance(
            Instrumentation.class.getClassLoader(),
            new Class<?>[] { Instrumentation.class },
            new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    String name = method.getName();
                    if ("addTransformer".equals(name) && args != null && args.length >= 1) {
                        added.add((ClassFileTransformer) args[0]);
                        return null;
                    }
                    if ("removeTransformer".equals(name) && args != null && args.length == 1) {
                        removed.add((ClassFileTransformer) args[0]);
                        return Boolean.TRUE;
                    }
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) {
                        return Boolean.FALSE;
                    }
                    if (ret == int.class) {
                        return Integer.valueOf(0);
                    }
                    if (ret == long.class) {
                        return Long.valueOf(0L);
                    }
                    return null;
                }
            }
        );

        String[] managedProps = {
            "marrow.mc", "marrow.headless", "marrow.server", "marrow.agent",
            "marrow.dll", "marrow.clot", "marrow.mvmap", "marrow.mcpt", "marrow.cache_dir"
        };
        Map<String, String> savedProps = new LinkedHashMap<String, String>();
        for (int i = 0; i < managedProps.length; i++) {
            String key = managedProps[i];
            savedProps.put(key, System.getProperty(key));
            System.clearProperty(key);
        }
        System.setProperty("marrow.mvmap", mvmapFile.toAbsolutePath().toString());
        System.setProperty("marrow.cache_dir", cacheDir.toAbsolutePath().toString());

        HostCoreRuntime rt = null;
        MinecraftAdapter17 adapter17 = null;
        ClassFileTransformer adapterTx = null;
        HostCoreAgent.CoreClassTransformer coreTx = null;
        try {
            rt = HostCoreAgent.Boot.install(inst, "mc=1.7.10,headless=true,server=true", null, gameDir);
            check(rt != null && rt == HostCoreAgent.Boot.activeRuntime(), "Boot.install sets activeRuntime");
            checkEq(HostAbi.MC_1_7_10, rt.mcVersion(), "Boot.install mcVersion == 10710");
            check(HostCoreAgent.Boot.activeAdapter() instanceof MinecraftAdapter17,
                "Boot.install registers MinecraftAdapter17");
            adapter17 = (MinecraftAdapter17) HostCoreAgent.Boot.activeAdapter();
            check(adapter17.isInstalled(), "MinecraftAdapter17 is installed");
            check(MarrowBridge.dispatcher == adapter17, "MarrowBridge.dispatcher wired to MinecraftAdapter17");
            check(MarrowBridge.hooks17 == adapter17, "MarrowBridge.hooks17 wired to MinecraftAdapter17");
            check(MarrowBridge.errorSink == adapter17, "MarrowBridge.errorSink wired to MinecraftAdapter17");

            adapterTx = HostCoreAgent.Boot.activeAdapterTransformer();
            coreTx = HostCoreAgent.Boot.activeTransformer();
            check(adapterTx instanceof Mc17PatchPlan.PlanTransformer,
                "Boot.install registers Mc17PatchPlan.PlanTransformer");
            check(coreTx != null, "Boot.install registers CoreClassTransformer");
            check(coreTx.isHeadless(), "Boot.install propagates headless=true to CoreClassTransformer");
            check(coreTx.isDedicatedServer(), "Boot.install propagates server=true to CoreClassTransformer");
            checkEq(2, added.size(), "Boot.install registers plan and core transformers");
            check(added.get(0) == adapterTx, "Mc17PatchPlan.PlanTransformer registered before CoreClassTransformer");
            check(added.get(1) == coreTx, "CoreClassTransformer registered second");

            check(rt.legacyComponentSerializer() != null, "Legacy1710Serializer active for 1.7.10");
            check(rt.modernComponentSerializer() == null, "ModernComponentSerializer absent for 1.7.10");
            check(rt.getVirtualPack() != null, "VirtualPackV2 active for 1.7.10");
            checkEq(VirtualPackV2.PACK_FORMAT_1_7_10, rt.getVirtualPack().packFormat(),
                "VirtualPackV2 uses pack_format 1 for 1.7.10");
            check(rt.getVirtualPack().isLegacyPluralFallbackEnabled(),
                "VirtualPackV2 enables legacy plural fallback for 1.7.10");
            check(hasDiagCode(rt.diagnostics(), "MC17_PLAN_READY"), "MC17_PLAN_READY recorded in HostDiagRing");
            check(hasDiagCode(rt.diagnostics(), "MC17_PLAN_INCOMPLETE"),
                "MC17_PLAN_INCOMPLETE recorded for partial 1.7.10 MVMAP");
        } finally {
            HostCoreAgent.Boot.shutdown();
            for (Map.Entry<String, String> entry : savedProps.entrySet()) {
                if (entry.getValue() == null) {
                    System.clearProperty(entry.getKey());
                } else {
                    System.setProperty(entry.getKey(), entry.getValue());
                }
            }
        }

        check(adapter17 != null && !adapter17.isInstalled(), "MinecraftAdapter17 uninstalled on Boot.shutdown");
        check(rt != null && rt.isShutdown(), "HostCoreRuntime shut down on Boot.shutdown");
        check(MarrowBridge.dispatcher == null, "MarrowBridge.dispatcher cleared on shutdown");
        check(MarrowBridge.hooks17 == null, "MarrowBridge.hooks17 cleared on shutdown");
        check(MarrowBridge.errorSink == null, "MarrowBridge.errorSink cleared on shutdown");
        check(HostCoreAgent.Boot.activeRuntime() == null, "activeRuntime cleared on shutdown");
        check(HostCoreAgent.Boot.activeAdapter() == null, "activeAdapter cleared on shutdown");
        check(HostCoreAgent.Boot.activeTransformer() == null, "activeTransformer cleared on shutdown");
        check(HostCoreAgent.Boot.activeAdapterTransformer() == null, "activeAdapterTransformer cleared on shutdown");
        check(removed.contains(adapterTx) && removed.contains(coreTx), "transformers removed on shutdown");
        HostCoreAgent.Boot.shutdown();
    }

    /** Synthetic {@code DefaultAttributes} holder with a {@code static final} immutable map. */
    public static final class FakeEagerDefaultAttributes {
        public static final Map<Object, Object> SUPPLIERS =
            Collections.<Object, Object>singletonMap("vanilla:pig", "pig_attrs");
    }

    private static byte[] buildEmptyRcClass(String internalName, boolean withStaticEpochField) {
        ProxyBlockFactory.ClassWriter8 cw = new ProxyBlockFactory.ClassWriter8(
            internalName, "java/lang/Object", null, 0x0021
        );
        if (withStaticEpochField) {
            cw.addField(0x0009, "marrow$rendererEpoch", "I");
        }
        new ProxyBlockFactory.CodeBuilder8(cw, 0x0001, "<init>", "()V")
            .aload(0)
            .invokespecial("java/lang/Object", "<init>", "()V")
            .vreturn()
            .finish();
        return cw.toByteArray();
    }

    private static byte[] buildRcDispatcherClass(
        String internalName, String argInternal, String typeInternal, String retInternal
    ) throws IOException {
        ProxyBlockFactory.ClassWriter8 cw = new ProxyBlockFactory.ClassWriter8(
            internalName, "java/lang/Object", null, 0x0021
        );
        cw.addField(0x0002, "renderers", "Ljava/util/Map;");
        int mf = cw.cpMemberRef(9, internalName, "renderers", "Ljava/util/Map;");
        int getTypeMr = cw.cpMemberRef(10, argInternal, "getType", "()L" + typeInternal + ";");
        int mapGetImr = cw.cpMemberRef(11, "java/util/Map", "get", "(Ljava/lang/Object;)Ljava/lang/Object;");
        int retCls = cw.cpClass(retInternal);
        int nameIdx = cw.cpUtf8("getRenderer");
        int descIdx = cw.cpUtf8("(L" + argInternal + ";)L" + retInternal + ";");
        int codeAttrIdx = cw.cpUtf8("Code");
        new ProxyBlockFactory.CodeBuilder8(cw, 0x0001, "<init>", "(Ljava/util/Map;)V")
            .aload(0)
            .invokespecial("java/lang/Object", "<init>", "()V")
            .aload(0)
            .aload(1)
            .putfield(internalName, "renderers", "Ljava/util/Map;")
            .vreturn()
            .finish();
        // aload_0; getfield mf; aload_1; invokevirtual getType; invokeinterface Map.get 2 0; checkcast ret; areturn
        byte[] code = new byte[] {
            0x2A,
            (byte) 0xB4, (byte) (mf >>> 8), (byte) mf,
            0x2B,
            (byte) 0xB6, (byte) (getTypeMr >>> 8), (byte) getTypeMr,
            (byte) 0xB9, (byte) (mapGetImr >>> 8), (byte) mapGetImr, 2, 0,
            (byte) 0xC0, (byte) (retCls >>> 8), (byte) retCls,
            (byte) 0xB0
        };
        ByteArrayOutputStream rec = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(rec);
        d.writeShort(0x0001);
        d.writeShort(nameIdx);
        d.writeShort(descIdx);
        d.writeShort(1);
        d.writeShort(codeAttrIdx);
        d.writeInt(12 + code.length);
        d.writeShort(2);
        d.writeShort(2);
        d.writeInt(code.length);
        d.write(code);
        d.writeShort(0);
        d.writeShort(0);
        d.flush();
        cw.finishMethod(rec.toByteArray());
        return cw.toByteArray();
    }

    private static byte[] readOwnClassBytes(Class<?> cls) throws IOException {
        String resource = cls.getName().replace('.', '/') + ".class";
        InputStream in = cls.getClassLoader().getResourceAsStream(resource);
        if (in == null) {
            throw new IOException("Missing class resource: " + resource);
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static Instrumentation recordingInstrumentation(
        final List<ClassFileTransformer> added,
        final List<ClassFileTransformer> removed,
        final int failAtAddIndex
    ) {
        return (Instrumentation) Proxy.newProxyInstance(
            Instrumentation.class.getClassLoader(),
            new Class<?>[] { Instrumentation.class },
            new InvocationHandler() {
                @Override
                public Object invoke(Object proxy, Method method, Object[] args) {
                    String name = method.getName();
                    if ("addTransformer".equals(name) && args != null && args.length >= 1) {
                        if (failAtAddIndex >= 0 && added.size() == failAtAddIndex) {
                            throw new IllegalStateException("injected addTransformer failure at " + failAtAddIndex);
                        }
                        added.add((ClassFileTransformer) args[0]);
                        return null;
                    }
                    if ("removeTransformer".equals(name) && args != null && args.length == 1) {
                        removed.add((ClassFileTransformer) args[0]);
                        return Boolean.TRUE;
                    }
                    Class<?> ret = method.getReturnType();
                    if (ret == boolean.class) {
                        return Boolean.FALSE;
                    }
                    if (ret == int.class) {
                        return Integer.valueOf(0);
                    }
                    if (ret == long.class) {
                        return Long.valueOf(0L);
                    }
                    return null;
                }
            }
        );
    }

    private static void testAgentBootDefaultAttributesTransformer(Path tmp) throws Exception {
        ClassLoader parent = HostCoreIntegrationTest.class.getClassLoader();
        String fakeInternal = FakeEagerDefaultAttributes.class.getName().replace('.', '/');
        String fakeBinary = FakeEagerDefaultAttributes.class.getName();
        byte[] fakeRaw = readOwnClassBytes(FakeEagerDefaultAttributes.class);

        Path empty21Map = tmp.resolve("da-empty-21.mvmap");
        Files.write(empty21Map, buildMvmapWithFields(
            HostAbi.MC_1_21_1, new String[0][], new String[0][], new String[0][]
        ));
        Path classOnly21Map = tmp.resolve("da-class-only-21.mvmap");
        Files.write(classOnly21Map, buildMvmapWithFields(
            HostAbi.MC_1_21_1,
            new String[][] { { ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, fakeInternal } },
            new String[0][],
            new String[0][]
        ));
        Path mapped21Map = tmp.resolve("da-mapped-21.mvmap");
        Files.write(mapped21Map, buildMvmapWithFields(
            HostAbi.MC_1_21_1,
            new String[][] { { ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, fakeInternal } },
            new String[][] { { ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS", "SUPPLIERS", "Ljava/util/Map;" } },
            new String[0][]
        ));
        Path mapped26Map = tmp.resolve("da-mapped-26.mvmap");
        Files.write(mapped26Map, buildMvmapWithFields(
            HostAbi.MC_26_1_2,
            new String[][] { { ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, fakeInternal } },
            new String[][] { { ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS", "SUPPLIERS", "Ljava/util/Map;" } },
            new String[0][]
        ));
        Path mapped17Map = tmp.resolve("da-mapped-17.mvmap");
        Files.write(mapped17Map, buildMvmapWithFields(
            HostAbi.MC_1_7_10,
            new String[][] { { ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, fakeInternal } },
            new String[][] { { ProxyEntityFactory.MOJANG_DEFAULT_ATTRIBUTES, "SUPPLIERS", "SUPPLIERS", "Ljava/util/Map;" } },
            new String[0][]
        ));

        String[] managedProps = {
            "marrow.mc", "marrow.headless", "marrow.server", "marrow.agent",
            "marrow.dll", "marrow.clot", "marrow.mvmap", "marrow.mcpt", "marrow.cache_dir"
        };
        Map<String, String> savedProps = new LinkedHashMap<String, String>();
        for (int i = 0; i < managedProps.length; i++) {
            String key = managedProps[i];
            savedProps.put(key, System.getProperty(key));
            System.clearProperty(key);
        }
        MarrowBridge.DefaultAttributesWrapper savedWrapper = MarrowBridge.defaultAttributesWrapper;
        final MarrowBridge.DefaultAttributesWrapper sentinelWrapper = new MarrowBridge.DefaultAttributesWrapper() {
            @Override
            public Map<?, ?> wrap(Map<?, ?> vanillaSuppliers) {
                return vanillaSuppliers;
            }
        };

        try {
            // 1. 1.21.1 without DefaultAttributes mapped skips transformer installation.
            HostCoreAgent.Boot.shutdown();
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(null);
            Path gameDir = tmp.resolve("da-game");
            Files.createDirectories(gameDir);
            List<ClassFileTransformer> added = new ArrayList<ClassFileTransformer>();
            List<ClassFileTransformer> removed = new ArrayList<ClassFileTransformer>();
            System.setProperty("marrow.mvmap", empty21Map.toAbsolutePath().toString());
            HostCoreAgent.Boot.install(recordingInstrumentation(added, removed, -1), "mc=1.21.1,headless=true", null, gameDir);
            check(HostCoreAgent.Boot.activeDefaultAttributesTransformer() == null,
                "1.21.1 unmapped skips eager DefaultAttributes transformer");
            check(MarrowBridge.defaultAttributesWrapper == null,
                "1.21.1 unmapped leaves defaultAttributesWrapper null");
            HostCoreAgent.Boot.shutdown();
            check(removed.equals(added), "1.21.1 unmapped removes all transformers on shutdown");

            // 2. 1.21.1 with class mapped but SUPPLIERS field absent skips transformer installation.
            added.clear();
            removed.clear();
            System.setProperty("marrow.mvmap", classOnly21Map.toAbsolutePath().toString());
            HostCoreAgent.Boot.install(recordingInstrumentation(added, removed, -1), "mc=1.21.1,headless=true", null, gameDir);
            check(HostCoreAgent.Boot.activeDefaultAttributesTransformer() == null,
                "1.21.1 missing SUPPLIERS field skips eager DefaultAttributes transformer");
            HostCoreAgent.Boot.shutdown();
            check(removed.equals(added), "1.21.1 class-only removes all transformers on shutdown");

            // 3. 1.21.1 with DefaultAttributes and SUPPLIERS mapped installs eagerly and wraps before registerEntitiesModern.
            added.clear();
            removed.clear();
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(null);
            System.setProperty("marrow.mvmap", mapped21Map.toAbsolutePath().toString());
            HostCoreAgent.Boot.install(recordingInstrumentation(added, removed, -1), "mc=1.21.1,headless=true", null, gameDir);
            ClassFileTransformer daTx21 = HostCoreAgent.Boot.activeDefaultAttributesTransformer();
            check(daTx21 != null, "1.21.1 mapped installs eager DefaultAttributes transformer");
            check(added.contains(daTx21), "1.21.1 eager DefaultAttributes transformer registered on Instrumentation");
            checkEq(2, added.size(), "1.21.1 mapped registers core and DefaultAttributes transformers");
            check(added.get(1) == daTx21, "1.21.1 registers DefaultAttributes transformer after core transformer");
            check(MarrowBridge.defaultAttributesWrapper != null, "1.21.1 installs bridge DefaultAttributes wrapper");
            byte[] patched21 = daTx21.transform(parent, fakeInternal, null, null, fakeRaw);
            check(patched21 != null, "1.21.1 eager transformer patches DefaultAttributes before registerEntitiesModern");
            ProxyEntityFactory.stageDefaultAttributes(
                Collections.<Object, Object>singletonMap("mod:slime_21", "slime_21_attrs")
            );
            Class<?> loaded21 = new ByteArrayClassLoader(parent).define(fakeBinary, patched21);
            Map<?, ?> suppliers21 = (Map<?, ?>) loaded21.getField("SUPPLIERS").get(null);
            checkEq("pig_attrs", suppliers21.get("vanilla:pig"), "1.21.1 wrapped SUPPLIERS keeps vanilla entry");
            checkEq("slime_21_attrs", suppliers21.get("mod:slime_21"), "1.21.1 wrapped SUPPLIERS exposes staged entry");
            HostCoreAgent.Boot.shutdown();
            check(HostCoreAgent.Boot.activeDefaultAttributesTransformer() == null,
                "1.21.1 clears activeDefaultAttributesTransformer on shutdown");
            check(removed.equals(added), "1.21.1 mapped removes every transformer on shutdown (zero leaks)");
            check(MarrowBridge.defaultAttributesWrapper == null,
                "1.21.1 restores defaultAttributesWrapper to null on shutdown");

            // 4. 26.1.2 default identity SymbolTable installs eager transformer and removes it on shutdown.
            added.clear();
            removed.clear();
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(null);
            System.clearProperty("marrow.mvmap");
            HostCoreAgent.Boot.install(recordingInstrumentation(added, removed, -1), "mc=26.1.2,headless=true", null, gameDir);
            ClassFileTransformer daTx26Id = HostCoreAgent.Boot.activeDefaultAttributesTransformer();
            check(daTx26Id != null, "26.1.2 identity SymbolTable installs eager DefaultAttributes transformer");
            checkEq(3, added.size(), "26.1.2 identity registers adapter, core, and DefaultAttributes transformers");
            check(added.get(2) == daTx26Id, "26.1.2 registers DefaultAttributes transformer after core transformer");
            HostCoreAgent.Boot.shutdown();
            check(HostCoreAgent.Boot.activeDefaultAttributesTransformer() == null,
                "26.1.2 identity clears activeDefaultAttributesTransformer on shutdown");
            check(removed.equals(added), "26.1.2 identity removes every transformer on shutdown (zero leaks)");
            check(MarrowBridge.defaultAttributesWrapper == null,
                "26.1.2 identity restores defaultAttributesWrapper to null on shutdown");

            // 5. 26.1.2 explicit MVMAP patches DefaultAttributes eagerly before registerEntitiesModern.
            added.clear();
            removed.clear();
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(null);
            System.setProperty("marrow.mvmap", mapped26Map.toAbsolutePath().toString());
            HostCoreAgent.Boot.install(recordingInstrumentation(added, removed, -1), "mc=26.1.2,headless=true", null, gameDir);
            ClassFileTransformer daTx26 = HostCoreAgent.Boot.activeDefaultAttributesTransformer();
            check(daTx26 != null, "26.1.2 mapped installs eager DefaultAttributes transformer");
            byte[] patched26 = daTx26.transform(parent, fakeInternal, null, null, fakeRaw);
            check(patched26 != null, "26.1.2 eager transformer patches DefaultAttributes before registerEntitiesModern");
            ProxyEntityFactory.stageDefaultAttributes(
                Collections.<Object, Object>singletonMap("mod:slime_26", "slime_26_attrs")
            );
            Class<?> loaded26 = new ByteArrayClassLoader(parent).define(fakeBinary, patched26);
            Map<?, ?> suppliers26 = (Map<?, ?>) loaded26.getField("SUPPLIERS").get(null);
            checkEq("pig_attrs", suppliers26.get("vanilla:pig"), "26.1.2 wrapped SUPPLIERS keeps vanilla entry");
            checkEq("slime_26_attrs", suppliers26.get("mod:slime_26"), "26.1.2 wrapped SUPPLIERS exposes staged entry");
            HostCoreAgent.Boot.shutdown();
            check(removed.equals(added), "26.1.2 mapped removes every transformer on shutdown (zero leaks)");

            // 6. 1.21.1 install failure after registering DefaultAttributes transformer removes it and restores sentinel.
            added.clear();
            removed.clear();
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(sentinelWrapper);
            System.setProperty("marrow.mvmap", mapped21Map.toAbsolutePath().toString());
            MockBackend failingBackend = new MockBackend() {
                @Override
                public synchronized OffHeapRegion allocAligned(long bytes, long align) {
                    if (bytes == PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES) {
                        throw new IllegalStateException("injected adapter21 install failure");
                    }
                    return super.allocAligned(bytes, align);
                }
            };
            boolean failed21 = false;
            try {
                HostCoreAgent.Boot.install(
                    recordingInstrumentation(added, removed, -1),
                    "mc=1.21.1,headless=true",
                    null,
                    gameDir,
                    failingBackend
                );
            } catch (IllegalStateException expected) {
                failed21 = true;
            }
            check(failed21, "1.21.1 propagates adapter install failure");
            checkEq(2, added.size(), "1.21.1 registered core and DefaultAttributes transformers before failure");
            check(removed.equals(added), "1.21.1 install failure removes core and DefaultAttributes transformers");
            check(HostCoreAgent.Boot.activeDefaultAttributesTransformer() == null,
                "1.21.1 install failure leaves activeDefaultAttributesTransformer null");
            check(HostCoreAgent.Boot.activeRuntime() == null, "1.21.1 install failure leaves activeRuntime null");
            check(MarrowBridge.defaultAttributesWrapper == sentinelWrapper,
                "1.21.1 install failure restores prior defaultAttributesWrapper");

            // 7. 26.1.2 install failure when addTransformer rejects the DefaultAttributes transformer cleans up prior ones.
            added.clear();
            removed.clear();
            MarrowBridge.setDefaultAttributesWrapper(sentinelWrapper);
            System.clearProperty("marrow.mvmap");
            boolean failed26 = false;
            try {
                HostCoreAgent.Boot.install(
                    recordingInstrumentation(added, removed, 2),
                    "mc=26.1.2,headless=true",
                    null,
                    gameDir
                );
            } catch (IllegalStateException expected) {
                failed26 = true;
            }
            check(failed26, "26.1.2 propagates DefaultAttributes addTransformer failure");
            checkEq(2, added.size(), "26.1.2 registered adapter and core transformers before 3rd add failure");
            check(removed.equals(added), "26.1.2 addTransformer failure removes adapter and core transformers");
            check(HostCoreAgent.Boot.activeDefaultAttributesTransformer() == null,
                "26.1.2 addTransformer failure leaves activeDefaultAttributesTransformer null");
            check(MarrowBridge.defaultAttributesWrapper == sentinelWrapper,
                "26.1.2 addTransformer failure restores prior defaultAttributesWrapper");

            // 8. 1.7.10 skips eager DefaultAttributes transformer even when explicitly mapped in MVMAP.
            added.clear();
            removed.clear();
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(null);
            System.setProperty("marrow.mvmap", mapped17Map.toAbsolutePath().toString());
            HostCoreAgent.Boot.install(recordingInstrumentation(added, removed, -1), "mc=1.7.10,headless=true", null, gameDir);
            check(HostCoreAgent.Boot.activeDefaultAttributesTransformer() == null,
                "1.7.10 never installs eager DefaultAttributes transformer");
            check(MarrowBridge.defaultAttributesWrapper == null,
                "1.7.10 leaves defaultAttributesWrapper null");
            checkEq(1, added.size(), "1.7.10 registers only core transformer when no 1.7.10 hook classes are mapped");
            HostCoreAgent.Boot.shutdown();
            check(removed.equals(added), "1.7.10 removes all transformers on shutdown");
        } finally {
            HostCoreAgent.Boot.shutdown();
            ProxyEntityFactory.resetForTest();
            MarrowBridge.setDefaultAttributesWrapper(savedWrapper);
            for (Map.Entry<String, String> entry : savedProps.entrySet()) {
                if (entry.getValue() == null) {
                    System.clearProperty(entry.getKey());
                } else {
                    System.setProperty(entry.getKey(), entry.getValue());
                }
            }
        }
    }

    private static void testCoreClassTransformerLoaderIsolation(Path tmp) throws Exception {
        String betInt = "fake/rc/BlockEntityType";
        String beInt = "fake/rc/BlockEntity";
        String berInt = "fake/rc/BlockEntityRenderer";
        String berdInt = "fake/rc/BlockEntityRenderDispatcher";
        byte[] betRaw = buildEmptyRcClass(betInt, false);
        byte[] betStaticEpochRaw = buildEmptyRcClass(betInt, true);
        byte[] berdRaw = buildRcDispatcherClass(berdInt, beInt, betInt, berInt);
        String vesselRt = "com/marrow/bridge/VesselRuntime";

        SymbolTable sym = SymbolTable.parse(buildMvmapWithFields(
            HostAbi.MC_1_21_1,
            new String[][] {
                { "net/minecraft/world/level/block/entity/BlockEntity", beInt },
                { "net/minecraft/world/level/block/entity/BlockEntityType", betInt },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderer", berInt },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", berdInt }
            },
            new String[][] {
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "renderers", "renderers", "Ljava/util/Map;" }
            },
            new String[][] {
                { "net/minecraft/world/level/block/entity/BlockEntity", "getType",
                  "()Lnet/minecraft/world/level/block/entity/BlockEntityType;", "getType", "()L" + betInt + ";" },
                { "net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                  "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                  "getRenderer", "(L" + beInt + ";)L" + berInt + ";" }
            }
        ));
        McptPatchReader.PatchTable patches = McptPatchReader.read(buildMcpt(Arrays.asList(
            new McptSpec("net/minecraft/client/renderer/blockentity/BlockEntityRenderDispatcher", "getRenderer",
                "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/client/renderer/blockentity/BlockEntityRenderer;",
                vesselRt, "getBlockEntityRendererCached", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                HostAbi.MC_1_21_1, HostAbi.MC_26_1_2, (short) 100,
                McptPatchReader.FLAG_CLIENT_ONLY | McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                McptPatchReader.PatchKind.REPLACE_FIELD_TABLE),
            new McptSpec("net/minecraft/world/level/block/entity/BlockEntityType", "marrow$cachedRenderer", "Ljava/lang/Object;",
                vesselRt, "resolveBlockEntityRenderer", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;",
                HostAbi.MC_1_21_1, HostAbi.MC_26_1_2, (short) 100,
                McptPatchReader.FLAG_CLIENT_ONLY, McptPatchReader.PatchKind.INJECT_CACHED_FIELD)
        )));

        Path cacheDir = tmp.resolve("coretx-loader-scope");
        byte[] agentHash = Blake3.hash("loader-scope".getBytes(StandardCharsets.UTF_8));
        TransformCache cache = new TransformCache(cacheDir, agentHash, sym.imageHash(), new HostDiagRing());
        HostCoreAgent.CoreClassTransformer tx = new HostCoreAgent.CoreClassTransformer(
            HostAbi.MC_1_21_1, false, false, sym, patches, cache, new HostDiagRing()
        );

        ClassLoader parent = HostCoreIntegrationTest.class.getClassLoader();
        ClassLoader clGood = new ClassLoader(parent) {};
        ClassLoader clUnverified = new ClassLoader(parent) {};
        ClassLoader clCachedGood = new ClassLoader(parent) {};

        ClassLoader clConflict = new ClassLoader(parent) {};
        check(tx.transform(clGood, betInt, null, null, betRaw) != null,
            "clGood transforms renderer type on shared CoreClassTransformer");
        check(tx.transform(clConflict, betInt, null, null, betStaticEpochRaw) == null,
            "clConflict rejects conflicting static-epoch renderer type");
        check(!tx.cacheKey(clGood, berdInt).equals(tx.cacheKey(clUnverified, berdInt)),
            "CoreClassTransformer.cacheKey isolates verified and unverified ClassLoaders");
        byte[] goodBerd = tx.transform(clGood, berdInt, null, null, berdRaw);
        check(goodBerd != null, "clGood receives inline dispatcher transform despite clConflict");
        check(tx.transform(clConflict, berdInt, null, null, berdRaw) == null,
            "clConflict does not hit clGood cached inline dispatcher");
        check(tx.transform(clUnverified, berdInt, null, null, berdRaw) == null,
            "unverified ClassLoader does not hit clGood cached inline dispatcher");

        // Warm-cache hit on a fresh ClassLoader records renderer verification for that loader only.
        check(tx.transform(clCachedGood, betInt, null, null, betRaw) != null,
            "clCachedGood hits cached renderer type");
        checkEq(tx.cacheKey(clGood, berdInt), tx.cacheKey(clCachedGood, berdInt),
            "cached renderer type hit unlocks verified cacheKey for clCachedGood");
        check(tx.transform(clCachedGood, berdInt, null, null, berdRaw) != null,
            "clCachedGood receives cached inline dispatcher after verified cache hit");
        check(tx.transform(clUnverified, berdInt, null, null, berdRaw) == null,
            "clUnverified remains isolated after clCachedGood cache hit");
        check(!tx.lowerer().isRendererTypeVerified(null, betInt),
            "loader-scoped verification never leaks into the null-loader scope");
        check(tx.transform(null, berdInt, null, null, berdRaw) == null,
            "null-loader scope stays isolated from verified non-null loaders");

        // Concurrent renderer type verification between snapshot/cache-key and transform must
        // neither emit inline bytecode under the unverified key nor poison another unverified loader.
        final ClassLoader clRace = new ClassLoader(parent) {};
        final ClassLoader clVictim = new ClassLoader(parent) {};
        final String unverifiedKey = tx.cacheKey(clRace, berdInt);
        final AtomicBoolean raceHookFired = new AtomicBoolean(false);
        final AtomicBoolean raceBetPatched = new AtomicBoolean(false);
        final AtomicReference<Throwable> raceErr = new AtomicReference<Throwable>();
        final CountDownLatch raceDone = new CountDownLatch(1);
        final HostCoreAgent.CoreClassTransformer raceTx = tx;
        final String raceBetInt = betInt;
        final byte[] raceBetRaw = betRaw;
        tx.afterCacheKeyHookForTest = new Runnable() {
            @Override
            public void run() {
                if (!raceHookFired.compareAndSet(false, true)) {
                    return;
                }
                Thread worker = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            byte[] res = raceTx.transform(clRace, raceBetInt, null, null, raceBetRaw);
                            raceBetPatched.set(res != null);
                        } catch (Throwable t) {
                            if (t instanceof VirtualMachineError) {
                                raceErr.set(t);
                                throw (VirtualMachineError) t;
                            }
                            raceErr.set(t);
                        } finally {
                            raceDone.countDown();
                        }
                    }
                }, "coretx-snap-race");
                worker.start();
                try {
                    if (!raceDone.await(5L, TimeUnit.SECONDS)) {
                        raceErr.set(new AssertionError("timed out waiting for concurrent renderer type transform"));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    raceErr.set(e);
                }
            }
        };
        try {
            check(tx.transform(clRace, berdInt, null, null, berdRaw) == null,
                "dispatcher transform stays bound to pre-race unverified RendererVerdictSnapshot");
        } finally {
            tx.afterCacheKeyHookForTest = null;
        }
        check(raceHookFired.get(), "snapshot race hook fired");
        check(raceErr.get() == null, "no error during concurrent renderer type transform: " + raceErr.get());
        check(raceBetPatched.get(), "concurrent renderer type transform succeeded on clRace");
        check(cache.get(unverifiedKey, berdRaw) == null,
            "unverified TransformCache key was not poisoned by concurrent renderer type load");
        check(tx.transform(clVictim, berdInt, null, null, berdRaw) == null,
            "fresh unverified loader remains isolated after snapshot race");
        check(tx.transform(clRace, berdInt, null, null, berdRaw) != null,
            "subsequent transform on clRace observes verified renderer type");
    }

    private static void testClientTickPollControlGating(Path tmp) throws InterruptedException {
        // 1.7.10 client: polls pre-HUD, then skips permanently once onHud2d dispatches HOOK_HUD_2D.
        MockBackend b17 = new MockBackend();
        b17.hooksMask = HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_HUD_2D;
        HostCoreRuntime rt17 = new HostCoreRuntime(b17, tmp.resolve("pc-17"), HostAbi.MC_1_7_10, true, true, false);
        rt17.init();
        check(!rt17.isHudActive(), "1.7.10 hudActive false before onHud2d");
        rt17.onClientTick();
        checkEq(1, b17.pollControlCalls.get(), "1.7.10 pre-HUD tick polls control");
        rt17.onHud2d(0.5f);
        check(rt17.isHudActive(), "1.7.10 hudActive true after onHud2d");
        for (int i = 0; i < 10; i++) {
            rt17.onClientTick();
        }
        checkEq(1, b17.pollControlCalls.get(), "1.7.10 skips pollControl on tick once hudActive");

        // 1.21.1 client: polls pre-HUD, skips immediately after onHud2d, falls back after 500 ms.
        MockBackend b21 = new MockBackend();
        b21.hooksMask = HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_HUD_2D;
        HostCoreRuntime rt21 = new HostCoreRuntime(b21, tmp.resolve("pc-21"), HostAbi.MC_1_21_1, true, true, false);
        rt21.init();
        rt21.onClientTick();
        checkEq(1, b21.pollControlCalls.get(), "1.21.1 pre-HUD tick polls control");
        rt21.onHud2d(0.5f);
        rt21.onClientTick();
        checkEq(1, b21.pollControlCalls.get(), "1.21.1 skips pollControl right after onHud2d");

        long waitStart = System.nanoTime();
        while (System.nanoTime() - waitStart <= HostCoreRuntime.HUD_POLL_FALLBACK_NANOS + 25_000_000L) {
            Thread.sleep(25L);
        }
        rt21.onClientTick();
        checkEq(2, b21.pollControlCalls.get(), "1.21.1 falls back to pollControl after 500 ms HUD silence");
        rt17.onClientTick();
        checkEq(1, b17.pollControlCalls.get(), "1.7.10 still skips pollControl after 500 ms once hudActive");

        // 1.7.10 client without HOOK_HUD_2D in mask keeps polling on tick.
        MockBackend bNoHud = new MockBackend();
        bNoHud.hooksMask = HostAbi.HOOK_CLIENT_TICK;
        HostCoreRuntime rtNoHud = new HostCoreRuntime(bNoHud, tmp.resolve("pc-nohud"), HostAbi.MC_1_7_10, true, true, false);
        rtNoHud.init();
        rtNoHud.onHud2d(0.5f);
        check(!rtNoHud.isHudActive(), "hudActive stays false when HOOK_HUD_2D is inactive");
        rtNoHud.onClientTick();
        checkEq(1, bNoHud.pollControlCalls.get(), "tick still polls control when HOOK_HUD_2D is inactive");

        // Dedicated server always allows pollControl on tick.
        MockBackend bSrv = new MockBackend();
        bSrv.hooksMask = HostAbi.HOOK_CLIENT_TICK | HostAbi.HOOK_HUD_2D;
        HostCoreRuntime rtSrv = new HostCoreRuntime(bSrv, tmp.resolve("pc-srv"), HostAbi.MC_1_7_10, true, true, true);
        rtSrv.init();
        rtSrv.onHud2d(0.5f);
        rtSrv.onClientTick();
        checkEq(1, bSrv.pollControlCalls.get(), "dedicated server still polls control after onHud2d");

        rt17.shutdown();
        check(!rt17.isHudActive(), "shutdown clears hudActive");
        rt21.shutdown();
        rtNoHud.shutdown();
        rtSrv.shutdown();
    }

    private static void testEnsureServerInitializedAndContentLoaded(Path tmp) throws Exception {
        // 1. Unbound backend returns false.
        MockBackend unbound = new MockBackend();
        unbound.bound = false;
        HostCoreRuntime rtUnbound = new HostCoreRuntime(unbound, tmp.resolve("srv-unbound"), HostAbi.MC_1_21_1, true, false, true);
        check(!rtUnbound.ensureServerInitialized(), "ensureServerInitialized returns false when unbound");
        checkEq(0, unbound.initCalls.get(), "unbound backend init not called");
        rtUnbound.shutdown();

        // 2. Concurrent ensureServerInitialized is thread-safe and idempotent.
        MockBackend bConc = new MockBackend();
        bConc.hooksMask = HostAbi.HOOK_SERVER_TICK | HostAbi.HOOK_WORLD_LOAD;
        bConc.lastGlLoader = -1L;
        final HostCoreRuntime rtConc = new HostCoreRuntime(bConc, tmp.resolve("srv-conc"), HostAbi.MC_1_21_1, true, false, true);
        int threads = 12;
        final CountDownLatch start = new CountDownLatch(1);
        final CountDownLatch done = new CountDownLatch(threads);
        final AtomicInteger okCount = new AtomicInteger();
        final AtomicReference<Throwable> err = new AtomicReference<Throwable>();
        for (int i = 0; i < threads; i++) {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        start.await();
                        if (rtConc.ensureServerInitialized()) {
                            okCount.incrementAndGet();
                        }
                    } catch (Throwable t) {
                        err.compareAndSet(null, t);
                    } finally {
                        done.countDown();
                    }
                }
            }).start();
        }
        start.countDown();
        check(done.await(5, TimeUnit.SECONDS), "concurrent ensureServerInitialized finished");
        if (err.get() != null) {
            throw new AssertionError("ensureServerInitialized threw", err.get());
        }
        checkEq(threads, okCount.get(), "all callers saw true");
        checkEq(1, bConc.initCalls.get(), "backend.init invoked exactly once");
        checkEq(0L, bConc.lastGlLoader, "server init passes glLoaderAddr=0");
        checkEq(bConc.hooksMask, rtConc.activeHooksMask(), "activeHooksMask synced after server init");
        check(rtConc.ensureServerInitialized(), "repeat ensureServerInitialized returns true");
        checkEq(1, bConc.initCalls.get(), "repeat ensureServerInitialized does not re-init");
        rtConc.shutdown();
        check(!rtConc.ensureServerInitialized(), "ensureServerInitialized returns false after shutdown");

        // 3. Dedicated server auto-initializes before first onServerTick.
        MockBackend bTick = new MockBackend();
        bTick.hooksMask = HostAbi.HOOK_SERVER_TICK;
        final AtomicInteger tickDispatches = new AtomicInteger();
        bTick.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_SERVER_TICK) {
                    tickDispatches.incrementAndGet();
                }
                return 0;
            }
        };
        HostCoreRuntime rtTick = new HostCoreRuntime(bTick, tmp.resolve("srv-tick"), HostAbi.MC_26_1_2, true, false, true);
        check(!rtTick.isInitialized(), "dedicated server starts uninitialized");
        rtTick.onServerTick();
        check(rtTick.isInitialized(), "onServerTick initialized dedicated server");
        checkEq(1, tickDispatches.get(), "first server tick dispatched after auto-init");
        rtTick.shutdown();

        // 4. ensureContentLoaded parses mounted .clot MCNT before init() while activeHooksMask == 0.
        Path contentDir = tmp.resolve("srv-content");
        Files.createDirectories(contentDir);
        byte[] mcnt = buildSingleItemMcnt("marrow:test_ingot", 32);
        Path clotFile = contentDir.resolve("content.clot");
        Files.write(clotFile, buildClotWithMcnt(null, null, mcnt));

        MockBackend bEmpty = new MockBackend();
        HostCoreRuntime rtEmpty = new HostCoreRuntime(bEmpty, tmp.resolve("srv-empty"), HostAbi.MC_26_1_2, true, false, false);
        check(!rtEmpty.ensureContentLoaded(), "ensureContentLoaded returns false without mounted clots");
        rtEmpty.shutdown();

        MockBackend bContent = new MockBackend();
        bContent.hooksMask = 0L;
        HostCoreRuntime rtContent = new HostCoreRuntime(bContent, contentDir, HostAbi.MC_26_1_2, true, false, false);
        checkEq(1, rtContent.mountClots(clotFile.toString()), "mounted content clot");
        check(!rtContent.isInitialized(), "runtime not initialized yet");
        checkEq(0L, rtContent.activeHooksMask(), "activeHooksMask still 0");
        // Calling dispatchIfActive(HOOK_REGISTER_CONTENT) before init still loads MCNT.
        rtContent.dispatchIfActive(HostAbi.HOOK_REGISTER_CONTENT);
        check(rtContent.isContentLoaded() && rtContent.hasContentDefs(), "MCNT loaded before init with mask 0");
        ItemDef88[] defs = rtContent.itemDefs();
        checkEq(1, defs.length, "1 item def parsed from MCNT");
        checkEq("marrow:test_ingot", defs[0].id, "parsed item id");
        checkEq(32, defs[0].maxStack, "parsed item maxStack");
        check(rtContent.ensureContentLoaded(), "ensureContentLoaded stays true idempotently");
        rtContent.shutdown();
    }

    private static void testHostFlagsAndCapsComposition(Path tmp) {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("flags"), HostAbi.MC_26_1_2, true, true, false);
        OffHeapRegion frame = rt.hostFrame();
        frame.putInt(HostAbi.HF_HOST_FLAGS, frame.getInt(HostAbi.HF_HOST_FLAGS) | HostAbi.HOST_FLAG_CORE_GL);
        frame.putLong(
            HostAbi.HF_HOST_CAPS_MASK,
            frame.getLong(HostAbi.HF_HOST_CAPS_MASK) | HostAbi.HCAP_TERRAIN_HOOK | HostAbi.HCAP_MULTIPLAYER
        );

        check(rt.init(0x1234L), "init succeeded");
        int expectedFlags = HostAbi.HOST_FLAG_CORE_GL | HostAbi.HOST_FLAG_HEADLESS | HostAbi.HOST_FLAG_AGENT;
        checkEq(expectedFlags, backend.initFlagsObserved & expectedFlags, "adapter flags preserved on init");
        long expectedCaps = HostAbi.HCAP_TERRAIN_HOOK | HostAbi.HCAP_MULTIPLAYER
            | HostAbi.HCAP_JNI_8 | HostAbi.HCAP_PLAYER_INV | HostAbi.HCAP_SOUND_OPENAL;
        checkEq(expectedCaps, backend.initCapsObserved & expectedCaps, "adapter caps preserved on init");

        // Loading and clearing MCPT1 preserves adapter caps while toggling HCAP_AOT_PATCHES.
        byte[] mcpt = buildMcpt(Collections.singletonList(
            new McptSpec("net/minecraft/test/Sample", "compute", "(I)I",
                "com/marrow/hostcore/HostCoreIntegrationTest$HookSink", "onHead", "(Ljava/lang/Object;I)V",
                HostAbi.MC_26_1_2, HostAbi.MC_26_1_2, (short) 1,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                McptPatchReader.PatchKind.HEAD_HOOK)
        ));
        rt.loadMcptPatches(mcpt);
        long capsWithMcpt = frame.getLong(HostAbi.HF_HOST_CAPS_MASK);
        checkEq(expectedCaps | HostAbi.HCAP_AOT_PATCHES, capsWithMcpt & (expectedCaps | HostAbi.HCAP_AOT_PATCHES),
            "loadMcptPatches keeps adapter caps and sets HCAP_AOT_PATCHES");

        rt.loadMcptPatches(null);
        long capsCleared = frame.getLong(HostAbi.HF_HOST_CAPS_MASK);
        checkEq(expectedCaps, capsCleared & expectedCaps, "clearing MCPT1 preserves adapter caps");
        checkEq(0L, capsCleared & HostAbi.HCAP_AOT_PATCHES, "clearing MCPT1 clears HCAP_AOT_PATCHES");
        rt.shutdown();
    }

    private static void testTransformCacheKeySeparation(Path tmp) throws IOException {
        Path cacheDir = tmp.resolve("shared-cache");
        byte[] agentHash = Blake3.hash("agent-sep".getBytes(StandardCharsets.UTF_8));
        byte[] mvmap = buildMvmap(HostAbi.MC_1_7_10,
            new String[][] {
                { Mc17PatchPlan.MC_MINECRAFT, "net/minecraft/client/Minecraft" }
            },
            new String[][] {
                { Mc17PatchPlan.MC_MINECRAFT, "startGame", "()V", "startGame", "()V" }
            }
        );

        String[] stages = {
            HostCoreRuntime.CACHE_STAGE_MC17,
            HostCoreRuntime.CACHE_STAGE_MC21,
            HostCoreRuntime.CACHE_STAGE_MC26,
            HostCoreRuntime.CACHE_STAGE_MCPT
        };
        List<byte[]> digests = new ArrayList<byte[]>();
        List<String> keys = new ArrayList<String>();
        for (int mode = 0; mode < 4; mode++) {
            boolean headless = (mode & 1) != 0;
            boolean server = (mode & 2) != 0;
            MockBackend b = new MockBackend();
            HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("tc-m" + mode), HostAbi.MC_1_7_10, headless, false, server);
            rt.loadMappings(mvmap);
            for (int s = 0; s < stages.length; s++) {
                byte[] d = rt.computeMappingsDigest(stages[s]);
                for (int prev = 0; prev < digests.size(); prev++) {
                    check(!Arrays.equals(digests.get(prev), d),
                        "distinct mappings digest for mode=" + mode + " stage=" + stages[s] + " vs #" + prev);
                }
                digests.add(d);

                String k = HostCoreRuntime.cacheKey(stages[s], headless, server, "net/minecraft/client/Minecraft");
                check(!keys.contains(k), "distinct cacheKey for mode=" + mode + " stage=" + stages[s]);
                keys.add(k);
            }
            rt.shutdown();
        }
        // Length-prefixing stage prevents delimiter-injection collisions.
        check(
            !HostCoreRuntime.cacheKey("a|h=1", false, false, "X")
                .equals(HostCoreRuntime.cacheKey("a", true, false, "X")),
            "length-prefixed stage blocks delimiter collision"
        );

        // Shared raw TransformCache passed to windowed vs headless Mc17PatchPlan transformers.
        HostDiagRing diag = new HostDiagRing();
        SymbolTable sym = SymbolTable.parse(mvmap);
        TransformCache shared = new TransformCache(cacheDir, agentHash, sym.imageHash(), diag);
        Mc17PatchPlan windowedPlan = Mc17PatchPlan.resolve(sym, false, false, diag);
        Mc17PatchPlan headlessPlan = Mc17PatchPlan.resolve(sym, true, false, diag);
        Mc17PatchPlan.PlanTransformer windowedTx = windowedPlan.createTransformer(shared);
        Mc17PatchPlan.PlanTransformer headlessTx = headlessPlan.createTransformer(shared);
        byte[] rawMc = buildVoidMethodCallingDisplayCreate("net/minecraft/client/Minecraft", "startGame");

        byte[] w1 = windowedTx.transform(null, "net/minecraft/client/Minecraft", null, null, rawMc);
        check(w1 != null && !Arrays.equals(rawMc, w1), "windowed 1.7.10 class patched");
        checkEq(1L, shared.missCount(), "windowed cold miss");
        byte[] h1 = headlessTx.transform(null, "net/minecraft/client/Minecraft", null, null, rawMc);
        check(h1 != null && !Arrays.equals(rawMc, h1), "headless 1.7.10 class patched");
        checkEq(2L, shared.missCount(), "headless misses instead of reusing windowed entry");
        check(!Arrays.equals(w1, h1), "headless and windowed patched bytecode differ");
        byte[] h2 = headlessTx.transform(null, "net/minecraft/client/Minecraft", null, null, rawMc);
        check(Arrays.equals(h1, h2), "headless repeat hits headless cache entry");
        checkEq(1L, shared.hitCount(), "headless warm hit");
        byte[] w2 = windowedTx.transform(null, "net/minecraft/client/Minecraft", null, null, rawMc);
        check(Arrays.equals(w1, w2), "windowed repeat hits windowed cache entry");
        checkEq(2L, shared.hitCount(), "windowed warm hit");
    }

    private static void testBlockEventDimensionIsolation(Path tmp) throws Exception {
        MockBackend backend = new MockBackend();
        backend.hooksMask = HostAbi.HOOK_BLOCK_INTERACT | HostAbi.HOOK_CLIENT_TICK;
        final HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("dim"), HostAbi.MC_1_21_1, true, false, false);
        rt.init();
        rt.setClientDimension(0);
        checkEq(0, rt.clientDimension(), "client dim starts at 0");
        checkEq(0, rt.hostFrame().getInt(HostAbi.HF_DIMENSION_ID), "HF_DIMENSION_ID starts at 0");

        final CountDownLatch blockEntered = new CountDownLatch(1);
        final CountDownLatch allowBlockExit = new CountDownLatch(1);
        final CountDownLatch clientDone = new CountDownLatch(1);
        final AtomicInteger blockDimStart = new AtomicInteger(999);
        final AtomicInteger blockDimEnd = new AtomicInteger(999);
        final AtomicInteger clientTickDim = new AtomicInteger(999);
        final AtomicBoolean clientUpdatedWhileInside = new AtomicBoolean();
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();

        backend.onDispatch = new MockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_BLOCK_INTERACT) {
                    blockDimStart.set(frame.getInt(HostAbi.HF_DIMENSION_ID));
                    blockEntered.countDown();
                    try {
                        allowBlockExit.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        failure.compareAndSet(null, ie);
                    }
                    blockDimEnd.set(frame.getInt(HostAbi.HF_DIMENSION_ID));
                    return 0;
                }
                if (hookBit == HostAbi.HOOK_CLIENT_TICK) {
                    clientTickDim.set(frame.getInt(HostAbi.HF_DIMENSION_ID));
                }
                return 0;
            }
        };

        Thread serverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    rt.onBlockEvent(
                        false, false, WorldEventGate.EV_BLOCK_INTERACT, 1L, -1,
                        WorldEventGate.packBlockPos(10, 64, 10), 1, 5, 0, 0, false, null
                    );
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            }
        }, "test-server-dim");

        Thread clientThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (!blockEntered.await(5, TimeUnit.SECONDS)) {
                        failure.compareAndSet(null, new AssertionError("timed out waiting for block dispatch"));
                        return;
                    }
                    rt.setClientDimension(1);
                    clientUpdatedWhileInside.set(allowBlockExit.getCount() > 0L);
                    rt.onClientTick();
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                } finally {
                    clientDone.countDown();
                }
            }
        }, "test-client-dim");

        serverThread.start();
        clientThread.start();
        check(blockEntered.await(5, TimeUnit.SECONDS), "server entered block dispatch");
        // Wait briefly so clientThread reaches setClientDimension and blocks on eventContextLock.
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200);
        while (clientThread.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) {
            Thread.yield();
        }
        checkEq(-1, rt.hostFrame().getInt(HostAbi.HF_DIMENSION_ID), "HF_DIMENSION_ID stays -1 during block dispatch");
        allowBlockExit.countDown();

        serverThread.join(5000L);
        check(clientDone.await(5, TimeUnit.SECONDS), "client thread completed after release");
        if (failure.get() != null) {
            throw new AssertionError("dimension isolation thread failed", failure.get());
        }
        check(!clientUpdatedWhileInside.get(), "client setClientDimension blocked until block dispatch exited");
        checkEq(-1, blockDimStart.get(), "block dispatch entered with dim -1");
        checkEq(-1, blockDimEnd.get(), "block dispatch exited with dim -1");
        checkEq(1, clientTickDim.get(), "client tick observed dim 1");
        checkEq(1, rt.clientDimension(), "clientDimension tracked as 1");
        checkEq(-1, rt.serverDimension(), "serverDimension tracked as -1");
        checkEq(1, rt.hostFrame().getInt(HostAbi.HF_DIMENSION_ID), "HF_DIMENSION_ID settled at client dim 1");
        rt.shutdown();

        // Dedicated server updates HF_DIMENSION_ID directly via setServerDimension and block events.
        MockBackend bSrv = new MockBackend();
        bSrv.hooksMask = HostAbi.HOOK_BLOCK_INTERACT;
        HostCoreRuntime rtSrv = new HostCoreRuntime(bSrv, tmp.resolve("dim-srv"), HostAbi.MC_1_21_1, true, false, true);
        rtSrv.init();
        rtSrv.setServerDimension(1);
        checkEq(1, rtSrv.hostFrame().getInt(HostAbi.HF_DIMENSION_ID), "dedicated server publishes server dim");
        rtSrv.onBlockEvent(
            false, false, WorldEventGate.EV_BLOCK_INTERACT, 2L, -1,
            WorldEventGate.packBlockPos(1, 64, 1), 0, 5, 0, 0, false, null
        );
        checkEq(-1, rtSrv.serverDimension(), "dedicated server updates serverDimension on block event");
        checkEq(-1, rtSrv.hostFrame().getInt(HostAbi.HF_DIMENSION_ID), "dedicated server keeps block event dim");
        rtSrv.shutdown();
    }

    private static void testCmdOpenScreenRoutingAndValidation(Path tmp) {
        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("screen"), HostAbi.MC_26_1_2, true, false, false);
        try {
            check(!rt.isActiveScreenOpen(), "initial activeScreenOpen false");
            checkEq(0, rt.activeScreenPlayer(), "initial activeScreenPlayer 0");
            checkEq(0, rt.activeScreenId(), "initial activeScreenId 0");
            checkEq(0, rt.activeScreenDim(), "initial activeScreenDim 0");
            checkEq(0L, rt.activeScreenPos64(), "initial activeScreenPos64 0");

            final List<String> events = new ArrayList<String>();
            final AtomicInteger legacyCalls = new AtomicInteger();
            rt.setClientCommandListener(new HostCoreRuntime.ClientCommandListener() {
                @Override
                public void onOpenScreen(int player, int screenId, int dim, long pos64, boolean open) {
                    events.add(player + ":" + screenId + ":" + dim + ":" + pos64 + ":" + open);
                }

                @Override
                public boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                    if (opcode == HostAbi.CMD_OPEN_SCREEN) {
                        legacyCalls.incrementAndGet();
                    }
                    return false;
                }
            });

            // 1. Open screen with flags bit 0 = 1.
            long pos1 = WorldEventGate.packBlockPos(-100, 64, 512);
            byte[] open1 = HostCoreRuntime.encodeOpenScreenPayload(42, 0x1234, -1, pos1);
            check(rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_OPEN_SCREEN, HostCoreRuntime.OPEN_SCREEN_FLAG_OPEN, open1, 0, open1.length)),
                "push open screen 1");
            checkEq(1, rt.drainClientCommands(), "drained 1 open screen cmd");
            check(rt.isActiveScreenOpen(), "activeScreenOpen true after open");
            checkEq(42, rt.activeScreenPlayer(), "activeScreenPlayer == 42");
            checkEq(0x1234, rt.activeScreenId(), "activeScreenId == 0x1234");
            checkEq(-1, rt.activeScreenDim(), "activeScreenDim == -1");
            checkEq(pos1, rt.activeScreenPos64(), "activeScreenPos64 matches");
            checkEq(1, events.size(), "onOpenScreen fired once");
            checkEq("42:4660:-1:" + pos1 + ":true", events.get(0), "onOpenScreen open payload matches");
            checkEq(1, legacyCalls.get(), "legacy onClientCommand still forwarded");
            check(!hasDiagCode(rt.diagnostics(), "CMD_CLIENT_UNHANDLED"),
                "CMD_OPEN_SCREEN does not emit CMD_CLIENT_UNHANDLED");

            // 2. Unsigned u16 high bits + extra flag bits (bit 0 still 1 -> open).
            long pos2 = 0xCAFEBABE12345678L;
            byte[] open2 = HostCoreRuntime.encodeOpenScreenPayload(0xFFFF, 0xBEEF, 1, pos2);
            check(rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_OPEN_SCREEN, 0x0003, open2, 0, open2.length)), "push open screen u16 max");
            checkEq(1, rt.drainClientCommands(), "drained u16 max open");
            check(rt.isActiveScreenOpen(), "still open");
            checkEq(65535, rt.activeScreenPlayer(), "player decoded unsigned u16");
            checkEq(48879, rt.activeScreenId(), "screen decoded unsigned u16");
            checkEq(1, rt.activeScreenDim(), "dim == 1");
            checkEq(pos2, rt.activeScreenPos64(), "pos64 full 64-bit preserved");
            checkEq("65535:48879:1:" + pos2 + ":true", events.get(1), "onOpenScreen u16 max event");

            // 3. Malformed short payloads (< 16 B) and declared-length overrun are rejected without mutating state.
            int[] badLens = { 0, 1, 4, 15 };
            for (int i = 0; i < badLens.length; i++) {
                byte[] shortPayload = new byte[badLens[i]];
                check(rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
                    HostAbi.CMD_OPEN_SCREEN, 0, shortPayload, 0, shortPayload.length)),
                    "push short len=" + badLens[i]);
            }
            byte[] truncated = HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_OPEN_SCREEN, 0, new byte[16], 0, 16);
            byte[] truncatedSlice = Arrays.copyOf(truncated, 16); // header declares 16, only 8 follow
            check(rt.rings().clientCmd.tryPush(truncatedSlice), "push declared overrun");
            checkEq(5, rt.drainClientCommands(), "drained 5 malformed records");
            checkEq(2, events.size(), "malformed records did not fire onOpenScreen");
            check(rt.isActiveScreenOpen(), "malformed records did not close active screen");
            checkEq(48879, rt.activeScreenId(), "malformed records kept activeScreenId");
            check(hasDiagCode(rt.diagnostics(), "CMD_SHORT_PAYLOAD"), "diag CMD_SHORT_PAYLOAD recorded");
            check(hasDiagCode(rt.diagnostics(), "CMD_BAD_LENGTH"), "diag CMD_BAD_LENGTH recorded");

            // 4. Close screen with flags = 0.
            byte[] close1 = HostCoreRuntime.encodeOpenScreenPayload(42, 0, 0, 0L);
            check(rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_OPEN_SCREEN, 0, close1, 0, close1.length)), "push close screen");
            checkEq(1, rt.drainClientCommands(), "drained close screen");
            check(!rt.isActiveScreenOpen(), "activeScreenOpen false after close");
            checkEq(0, rt.activeScreenPlayer(), "activeScreenPlayer cleared on close");
            checkEq(0, rt.activeScreenId(), "activeScreenId cleared on close");
            checkEq(0, rt.activeScreenDim(), "activeScreenDim cleared on close");
            checkEq(0L, rt.activeScreenPos64(), "activeScreenPos64 cleared on close");
            checkEq("42:0:0:0:false", events.get(2), "onOpenScreen close event");

            // 5. Close with non-zero higher flag bits (bit 0 = 0 -> close).
            check(rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_OPEN_SCREEN, 1, open1, 0, open1.length)), "re-open screen");
            check(rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_OPEN_SCREEN, 0x0002, open1, 0, open1.length)), "close with flag bit 1 only");
            checkEq(2, rt.drainClientCommands(), "drained reopen + close");
            check(!rt.isActiveScreenOpen(), "bit 0 = 0 closes even when bit 1 set");
            checkEq("42:4660:-1:" + pos1 + ":false", events.get(4), "close preserves decoded wire args for listener");

            // 6. Works with null listener and clears state on shutdown.
            rt.setClientCommandListener(null);
            check(rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_OPEN_SCREEN, 1, open1, 0, open1.length)), "open without listener");
            checkEq(1, rt.drainClientCommands(), "drained open without listener");
            check(rt.isActiveScreenOpen() && rt.activeScreenId() == 0x1234, "state updated with null listener");
        } finally {
            rt.shutdown();
        }
        check(!rt.isActiveScreenOpen() && rt.activeScreenId() == 0, "shutdown resets active screen state");
    }

    // Fake Minecraft 1.21.1 / 26.1.2 Creative tab hierarchy (mapped via SymbolTable, zero hardcoded obfuscated names).
    public static final class FakeCreativeModern {
        public interface FakeItemLike {}
        public static class FakeItem implements FakeItemLike {
            public final String name;
            public final int marrowDefId;
            public FakeItem(String name, int defId) { this.name = name; this.marrowDefId = defId; }
            public FakeStack defaultStack() { return new FakeStack(this); }
        }
        public static final class FakeBlockItem extends FakeItem {
            public FakeBlockItem(String name, int defId) { super(name, defId); }
        }
        public static final class FakeStack {
            public static final FakeStack EMPTY = new FakeStack(null);
            public final FakeItem item;
            public FakeStack(FakeItem item) { this.item = item; }
            public FakeItem itemOf() { return item; }
            public boolean empty() { return item == null; }
        }
        public static final class FakeId {
            public final String value;
            public FakeId(String value) { this.value = value; }
            @Override public String toString() { return value; }
        }
        public static final class FakeResourceKey {
            public final FakeId id;
            public FakeResourceKey(String id) { this.id = new FakeId(id); }
            public FakeId loc() { return id; }
        }
        public static final class FakeRegistry implements Iterable<FakeTab> {
            private final FakeResourceKey key;
            private final LinkedHashMap<String, FakeTab> entries = new LinkedHashMap<String, FakeTab>();
            private final java.util.IdentityHashMap<Object, FakeId> reverse =
                new java.util.IdentityHashMap<Object, FakeId>();
            public FakeRegistry(String key) { this.key = new FakeResourceKey(key); }
            public void put(String id, FakeTab tab) {
                entries.put(id, tab);
                reverse.put(tab, new FakeId(id));
            }
            public FakeResourceKey regKey() { return key; }
            public FakeId keyOf(Object value) { return reverse.get(value); }
            @Override public java.util.Iterator<FakeTab> iterator() { return entries.values().iterator(); }
        }
        public enum FakeVis { PARENT_AND_SEARCH_TABS, PARENT_TAB_ONLY, SEARCH_TAB_ONLY }
        public static final class FakeParams {}
        public interface FakeOutput {
            void emit(FakeStack stack, FakeVis vis);
        }
        public interface FakeGenerator {
            void generate(FakeParams params, FakeOutput output);
        }
        public static final class FakeBuilder implements FakeOutput {
            public final Collection<FakeStack> tabContents = new ArrayList<FakeStack>();
            public final java.util.Set<FakeStack> searchContents = new java.util.LinkedHashSet<FakeStack>();
            @Override
            public void emit(FakeStack stack, FakeVis vis) {
                for (FakeStack existing : tabContents) {
                    if (existing.item == stack.item) {
                        throw new IllegalStateException("Duplicate stack in tab: " + stack.item.name);
                    }
                }
                tabContents.add(stack);
                if (vis != FakeVis.PARENT_TAB_ONLY) {
                    searchContents.add(stack);
                }
            }
        }
        public static final class FakeTab {
            public Collection<FakeStack> items = new ArrayList<FakeStack>();
            public java.util.Set<FakeStack> searchItems = new java.util.LinkedHashSet<FakeStack>();
            private final FakeGenerator generator;
            public FakeTab(FakeGenerator generator) { this.generator = generator; }
            public FakeGenerator generator() { return generator; }
            public void rebuild(FakeParams params) {
                FakeBuilder b = new FakeBuilder();
                generator.generate(params, b);
                this.items = b.tabContents;
                this.searchItems = b.searchContents;
            }
        }
        public static final class FakeBuiltIn {
            public static FakeRegistry OTHER = new FakeRegistry("minecraft:sound_event");
            public static FakeRegistry TABS;
        }
        public static final class FakeTabs {
            public static FakeParams CACHED;
            public static FakeTab SEARCH;
            public static FakeTab getSearch() { return SEARCH; }
        }
        public static final class FakeHolders {}
        public static final class FakeSearchTrees {
            public int tooltipUpdates;
            public int tagUpdates;
            public List<?> lastTooltipList;
            public List<?> lastTagList;
            public void updateTags(List<FakeStack> list) { tagUpdates++; lastTagList = list; }
            public void updateTooltips(FakeHolders holders, List<FakeStack> list) { tooltipUpdates++; lastTooltipList = list; }
        }
        public static final class FakeConn {
            public final FakeHolders holders = new FakeHolders();
            public final FakeSearchTrees trees = new FakeSearchTrees();
            public FakeHolders holders() { return holders; }
        }
        public static final class FakeMinecraft {
            public static FakeMinecraft INSTANCE;
            public FakeConn conn;
            public static FakeMinecraft get() { return INSTANCE; }
            public FakeConn connection() { return conn; }
        }
    }

    // Fake Minecraft 1.7.10 CreativeTabs hierarchy.
    public static final class FakeCreativeLegacy {
        public static final class FakeTabs17 {
            public static final FakeTabs17 BLOCKS = new FakeTabs17("buildingBlocks");
            public static final FakeTabs17 MISC = new FakeTabs17("misc");
            public final String label;
            private FakeTabs17(String label) { this.label = label; }
        }
        public static class FakeItem17 {
            public final int marrowDefId;
            public FakeTabs17 tab;
            public FakeItem17(int defId) { this.marrowDefId = defId; }
            public FakeItem17 assignTab(FakeTabs17 t) { this.tab = t; return this; }
            public FakeTabs17 currentTab() { return this.tab; }
        }
        public static final class FakeItemBlock17 extends FakeItem17 {
            public FakeItemBlock17(int defId) { super(defId); }
        }
        public static final class FakeBlock17 {
            public FakeTabs17 tab;
            public FakeBlock17 assignTab(FakeTabs17 t) { this.tab = t; return this; }
            public FakeTabs17 currentTab() { return this.tab; }
        }
    }

    private static boolean containsFakeItem(Collection<FakeCreativeModern.FakeStack> col, FakeCreativeModern.FakeItem target) {
        int hits = 0;
        for (FakeCreativeModern.FakeStack s : col) {
            if (s != null && s.item == target) {
                hits++;
            }
        }
        return hits == 1;
    }

    private static void testCreativeTabBridgeAbsentAndInsertion(Path tmp) {
        // 1. Graceful failure when classes, symbols, or items are absent.
        HostDiagRing d26 = new HostDiagRing();
        checkEq(0, CreativeTabBridge.populateCreativeTabs(
            HostAbi.MC_26_1_2, SymbolTable.identity(HostAbi.MC_26_1_2),
            Collections.<Object>singletonList("stub"), d26), "absent 26.1.2 classes returns 0");
        check(hasDiagCode(d26, CreativeTabBridge.DIAG_REGISTRY_MISSING), "26.1.2 logs CREATIVE_TAB_REGISTRY_MISSING");

        HostDiagRing d21 = new HostDiagRing();
        SymbolTable empty21 = SymbolTable.parse(buildMvmapWithFields(HostAbi.MC_1_21_1, new String[0][], new String[0][], new String[0][]));
        checkEq(0, CreativeTabBridge.populateCreativeTabs(
            HostAbi.MC_1_21_1, empty21, Collections.<Object>singletonList("stub"), d21), "absent 1.21.1 returns 0");
        check(hasDiagCode(d21, CreativeTabBridge.DIAG_REGISTRY_MISSING), "1.21.1 logs CREATIVE_TAB_REGISTRY_MISSING");

        HostDiagRing d17 = new HostDiagRing();
        SymbolTable empty17 = SymbolTable.parse(buildMvmapWithFields(HostAbi.MC_1_7_10, new String[0][], new String[0][], new String[0][]));
        checkEq(0, CreativeTabBridge.populateCreativeTabs(
            HostAbi.MC_1_7_10, empty17, Collections.<Object>singletonList("stub"), d17), "absent 1.7.10 returns 0");
        check(hasDiagCode(d17, CreativeTabBridge.DIAG_CLASS_MISSING), "1.7.10 logs CREATIVE_TAB_CLASS_MISSING");

        HostDiagRing dNull = new HostDiagRing();
        checkEq(0, CreativeTabBridge.populateCreativeTabs(
            HostAbi.MC_26_1_2, null, Collections.<Object>singletonList("stub"), dNull), "null syms returns 0");
        check(hasDiagCode(dNull, CreativeTabBridge.DIAG_CLASS_MISSING), "null syms logs CREATIVE_TAB_CLASS_MISSING");
        checkEq(0, CreativeTabBridge.populateCreativeTabs(
            HostAbi.MC_26_1_2, SymbolTable.identity(HostAbi.MC_26_1_2), Collections.<Object>emptyList(), dNull),
            "empty items returns 0");
        checkEq(0, CreativeTabBridge.populateCreativeTabs(
            HostAbi.MC_26_1_2, SymbolTable.identity(HostAbi.MC_26_1_2), null, dNull), "null items returns 0");

        // 2. Modern (1.21.1-style obfuscated) tab insertion with structural CREATIVE_MODE_TAB & SessionSearchTrees discovery.
        ProxyItemFactory.resetRuntimeStateForTest();
        try {
            final FakeCreativeModern.FakeItem vanilla = new FakeCreativeModern.FakeItem("minecraft:chest", 0);
            final FakeCreativeModern.FakeBlockItem conduit = new FakeCreativeModern.FakeBlockItem("enderio:item_conduit", 101);
            final FakeCreativeModern.FakeItem alloy = new FakeCreativeModern.FakeItem("enderio:dark_steel_ingot", 102);
            final FakeCreativeModern.FakeItem wrench = new FakeCreativeModern.FakeItem("laserio:laser_wrench", 103);
            final FakeCreativeModern.FakeItem sword = new FakeCreativeModern.FakeItem("mekanism:meka_tool", 104);
            final FakeCreativeModern.FakeBlockItem importer = new FakeCreativeModern.FakeBlockItem("refinedstorage:importer", 105);

            ProxyItemFactory.registerItemDef(new ItemDef88(
                103, "laserio:laser_wrench", Xxh64.hash("laserio:laser_wrench"), 0, 0,
                1, 0, 0, ItemDef88.RARITY_COMMON, ItemDef88.ITEM_TOOL,
                0, ItemDef88.ARMOR_NONE, 1f, 1f, 1f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0));
            ProxyItemFactory.registerItemDef(new ItemDef88(
                104, "mekanism:meka_tool", Xxh64.hash("mekanism:meka_tool"), 0, 0,
                1, 0, 0, ItemDef88.RARITY_RARE, ItemDef88.ITEM_WEAPON,
                0, ItemDef88.ARMOR_NONE, 10f, 1f, 1f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0));

            FakeCreativeModern.FakeTab tabFunc = new FakeCreativeModern.FakeTab(new FakeCreativeModern.FakeGenerator() {
                @Override
                public void generate(FakeCreativeModern.FakeParams p, FakeCreativeModern.FakeOutput out) {
                    out.emit(new FakeCreativeModern.FakeStack(vanilla), FakeCreativeModern.FakeVis.PARENT_AND_SEARCH_TABS);
                }
            });
            FakeCreativeModern.FakeTab tabTools = new FakeCreativeModern.FakeTab(new FakeCreativeModern.FakeGenerator() {
                @Override public void generate(FakeCreativeModern.FakeParams p, FakeCreativeModern.FakeOutput out) {}
            });
            // Exercise immutable displayItems replacement path on ingredients tab.
            FakeCreativeModern.FakeTab tabIng = new FakeCreativeModern.FakeTab(new FakeCreativeModern.FakeGenerator() {
                @Override public void generate(FakeCreativeModern.FakeParams p, FakeCreativeModern.FakeOutput out) {}
            });
            tabIng.items = Collections.<FakeCreativeModern.FakeStack>emptyList();
            FakeCreativeModern.FakeTab tabCombat = new FakeCreativeModern.FakeTab(new FakeCreativeModern.FakeGenerator() {
                @Override public void generate(FakeCreativeModern.FakeParams p, FakeCreativeModern.FakeOutput out) {}
            });
            FakeCreativeModern.FakeTab tabSearch = new FakeCreativeModern.FakeTab(new FakeCreativeModern.FakeGenerator() {
                @Override public void generate(FakeCreativeModern.FakeParams p, FakeCreativeModern.FakeOutput out) {}
            });

            FakeCreativeModern.FakeParams params = new FakeCreativeModern.FakeParams();
            tabFunc.rebuild(params);
            tabSearch.items.add(new FakeCreativeModern.FakeStack(vanilla));

            FakeCreativeModern.FakeRegistry reg = new FakeCreativeModern.FakeRegistry("minecraft:creative_mode_tab");
            reg.put("minecraft:functional_blocks", tabFunc);
            reg.put("minecraft:tools_and_utilities", tabTools);
            reg.put("minecraft:ingredients", tabIng);
            reg.put("minecraft:combat", tabCombat);
            reg.put("minecraft:search", tabSearch);
            FakeCreativeModern.FakeBuiltIn.TABS = reg;
            FakeCreativeModern.FakeTabs.CACHED = params;
            FakeCreativeModern.FakeTabs.SEARCH = tabSearch;
            FakeCreativeModern.FakeConn conn = new FakeCreativeModern.FakeConn();
            FakeCreativeModern.FakeMinecraft mc = new FakeCreativeModern.FakeMinecraft();
            mc.conn = conn;
            FakeCreativeModern.FakeMinecraft.INSTANCE = mc;

            String base = "com/marrow/hostcore/HostCoreIntegrationTest$FakeCreativeModern$";
            byte[] map21 = buildMvmapWithFields(
                HostAbi.MC_1_21_1,
                new String[][] {
                    { "net/minecraft/core/registries/BuiltInRegistries", base + "FakeBuiltIn" },
                    { "net/minecraft/core/Registry", base + "FakeRegistry" },
                    { "net/minecraft/resources/ResourceKey", base + "FakeResourceKey" },
                    { "net/minecraft/resources/ResourceLocation", base + "FakeId" },
                    { "net/minecraft/world/item/CreativeModeTabs", base + "FakeTabs" },
                    { "net/minecraft/world/item/Item", base + "FakeItem" },
                    { "net/minecraft/world/item/BlockItem", base + "FakeBlockItem" },
                    { "net/minecraft/world/level/ItemLike", base + "FakeItemLike" },
                    { "net/minecraft/world/item/ItemStack", base + "FakeStack" },
                    { "net/minecraft/client/Minecraft", base + "FakeMinecraft" },
                    { "net/minecraft/client/multiplayer/ClientPacketListener", base + "FakeConn" }
                },
                new String[][] {
                    { "net/minecraft/world/item/ItemStack", "EMPTY", "EMPTY", "L" + base + "FakeStack;" }
                },
                new String[][] {
                    { "net/minecraft/resources/ResourceKey", "location", "()Lnet/minecraft/resources/ResourceLocation;",
                        "loc", "()L" + base + "FakeId;" },
                    { "net/minecraft/core/Registry", "getKey", "(Ljava/lang/Object;)Lnet/minecraft/resources/ResourceLocation;",
                        "keyOf", "(Ljava/lang/Object;)L" + base + "FakeId;" },
                    { "net/minecraft/world/item/Item", "getDefaultInstance", "()Lnet/minecraft/world/item/ItemStack;",
                        "defaultStack", "()L" + base + "FakeStack;" },
                    { "net/minecraft/world/item/ItemStack", "getItem", "()Lnet/minecraft/world/item/Item;",
                        "itemOf", "()L" + base + "FakeItem;" },
                    { "net/minecraft/world/item/ItemStack", "isEmpty", "()Z", "empty", "()Z" },
                    { "net/minecraft/client/Minecraft", "getInstance", "()Lnet/minecraft/client/Minecraft;",
                        "get", "()L" + base + "FakeMinecraft;" },
                    { "net/minecraft/client/Minecraft", "getConnection", "()Lnet/minecraft/client/multiplayer/ClientPacketListener;",
                        "connection", "()L" + base + "FakeConn;" }
                }
            );
            SymbolTable sym21 = SymbolTable.parse(map21);
            HostDiagRing diag = new HostDiagRing();

            int added1 = CreativeTabBridge.populateCreativeTabs(
                HostAbi.MC_1_21_1, sym21,
                Arrays.<Object>asList(conduit, alloy, wrench, sword, conduit, null), diag);
            checkEq(4, added1, "4 unique custom items added across tabs");
            check(hasDiagCode(diag, CreativeTabBridge.DIAG_POPULATED), "diag CREATIVE_TAB_POPULATED emitted");
            checkEq(2, tabFunc.items.size(), "functional_blocks has vanilla + conduit");
            check(containsFakeItem(tabFunc.items, vanilla), "functional_blocks keeps vanilla chest");
            check(containsFakeItem(tabFunc.items, conduit), "functional_blocks has conduit");
            check(containsFakeItem(tabFunc.searchItems, conduit), "functional_blocks searchItems has conduit");
            checkEq(1, tabIng.items.size(), "ingredients (immutable copy) has alloy");
            check(containsFakeItem(tabIng.items, alloy), "ingredients has alloy");
            checkEq(1, tabTools.items.size(), "tools_and_utilities has wrench");
            check(containsFakeItem(tabTools.items, wrench), "tools_and_utilities has wrench");
            checkEq(1, tabCombat.items.size(), "combat has sword");
            check(containsFakeItem(tabCombat.items, sword), "combat has sword");
            checkEq(5, tabSearch.items.size(), "search tab has vanilla + all 4 custom items");
            check(FakeCreativeModern.FakeTabs.CACHED == null, "CACHED_PARAMETERS cleared when items added");
            checkEq(1, conn.trees.tooltipUpdates, "searchTrees.updateCreativeTooltips invoked once");
            checkEq(1, conn.trees.tagUpdates, "searchTrees.updateCreativeTags invoked once");
            checkEq(5, conn.trees.lastTooltipList.size(), "searchTrees tooltips indexed all 5 items");
            checkEq(5, conn.trees.lastTagList.size(), "searchTrees tags indexed all 5 items");

            FakeCreativeModern.FakeGenerator wrappedGen = tabFunc.generator();
            check(Proxy.isProxyClass(wrappedGen.getClass()), "displayItemsGenerator wrapped via Proxy");

            // Idempotent repeat call: 0 added, no double-wrap, no duplicate searchTrees rebuild.
            FakeCreativeModern.FakeTabs.CACHED = params;
            int added2 = CreativeTabBridge.populateCreativeTabs(
                HostAbi.MC_1_21_1, sym21, Arrays.<Object>asList(conduit, alloy, wrench, sword), diag);
            checkEq(0, added2, "repeat call returns 0 (idempotent)");
            check(tabFunc.generator() == wrappedGen, "generator not double-wrapped");
            checkEq(2, tabFunc.items.size(), "functional_blocks size unchanged");
            checkEq(5, tabSearch.items.size(), "search tab size unchanged");
            check(FakeCreativeModern.FakeTabs.CACHED == params, "CACHED_PARAMETERS untouched when 0 added");
            checkEq(1, conn.trees.tooltipUpdates, "searchTrees tooltips not redundantly rebuilt");

            // Triggering buildContents preserves both vanilla + custom items.
            tabFunc.rebuild(params);
            checkEq(2, tabFunc.items.size(), "rebuild keeps vanilla + conduit");
            check(containsFakeItem(tabFunc.items, vanilla), "rebuild kept vanilla");
            check(containsFakeItem(tabFunc.items, conduit), "rebuild kept conduit");
            check(containsFakeItem(tabFunc.searchItems, conduit), "rebuild kept conduit in searchItems");

            // Incremental addition of a 5th item.
            int added3 = CreativeTabBridge.populateCreativeTabs(
                HostAbi.MC_1_21_1, sym21, Arrays.<Object>asList(conduit, importer), diag);
            checkEq(1, added3, "incremental call adds only importer");
            checkEq(3, tabFunc.items.size(), "functional_blocks now has 3 items");
            check(containsFakeItem(tabFunc.items, importer), "functional_blocks has importer");
            checkEq(6, tabSearch.items.size(), "search tab now has 6 items");
            checkEq(2, conn.trees.tooltipUpdates, "searchTrees refreshed on new item");
            tabFunc.rebuild(params);
            checkEq(3, tabFunc.items.size(), "rebuild after incremental add keeps all 3");

            // 3. Legacy 1.7.10 tab assignment + idempotency.
            String b17 = "com/marrow/hostcore/HostCoreIntegrationTest$FakeCreativeLegacy$";
            byte[] map17 = buildMvmapWithFields(
                HostAbi.MC_1_7_10,
                new String[][] {
                    { "net/minecraft/creativetab/CreativeTabs", b17 + "FakeTabs17" },
                    { "net/minecraft/item/Item", b17 + "FakeItem17" },
                    { "net/minecraft/item/ItemBlock", b17 + "FakeItemBlock17" },
                    { "net/minecraft/block/Block", b17 + "FakeBlock17" }
                },
                new String[][] {
                    { "net/minecraft/creativetab/CreativeTabs", "tabBlock", "BLOCKS", "L" + b17 + "FakeTabs17;" },
                    { "net/minecraft/creativetab/CreativeTabs", "tabMisc", "MISC", "L" + b17 + "FakeTabs17;" }
                },
                new String[][] {
                    { "net/minecraft/item/Item", "setCreativeTab",
                        "(Lnet/minecraft/creativetab/CreativeTabs;)Lnet/minecraft/item/Item;",
                        "assignTab", "(L" + b17 + "FakeTabs17;)L" + b17 + "FakeItem17;" },
                    { "net/minecraft/block/Block", "setCreativeTab",
                        "(Lnet/minecraft/creativetab/CreativeTabs;)Lnet/minecraft/block/Block;",
                        "assignTab", "(L" + b17 + "FakeTabs17;)L" + b17 + "FakeBlock17;" }
                }
            );
            SymbolTable sym17 = SymbolTable.parse(map17);
            FakeCreativeLegacy.FakeItemBlock17 ib17 = new FakeCreativeLegacy.FakeItemBlock17(0);
            FakeCreativeLegacy.FakeBlock17 blk17 = new FakeCreativeLegacy.FakeBlock17();
            FakeCreativeLegacy.FakeItem17 it17 = new FakeCreativeLegacy.FakeItem17(0);
            int leg1 = CreativeTabBridge.populateCreativeTabs(
                HostAbi.MC_1_7_10, sym17, Arrays.<Object>asList(ib17, blk17, it17, ib17), diag);
            checkEq(3, leg1, "1.7.10 assigned 3 entries");
            check(ib17.tab == FakeCreativeLegacy.FakeTabs17.BLOCKS, "1.7.10 ItemBlock -> tabBlock");
            check(blk17.tab == FakeCreativeLegacy.FakeTabs17.BLOCKS, "1.7.10 Block -> tabBlock");
            check(it17.tab == FakeCreativeLegacy.FakeTabs17.MISC, "1.7.10 Item -> tabMisc");
            int leg2 = CreativeTabBridge.populateCreativeTabs(
                HostAbi.MC_1_7_10, sym17, Arrays.<Object>asList(ib17, blk17, it17), diag);
            checkEq(0, leg2, "1.7.10 repeat call returns 0 (idempotent)");
        } finally {
            FakeCreativeModern.FakeBuiltIn.TABS = null;
            FakeCreativeModern.FakeTabs.CACHED = null;
            FakeCreativeModern.FakeTabs.SEARCH = null;
            FakeCreativeModern.FakeMinecraft.INSTANCE = null;
            ProxyItemFactory.resetRuntimeStateForTest();
        }
    }

    private static void testSoundPlayerDefaultFallback(Path tmp) {
        MockBackend b1 = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b1, tmp.resolve("snd-api"), HostAbi.MC_26_1_2, true, false, false);
        try {
            check(rt.soundPlayer() == null, "initial soundPlayer is null");
            check(!rt.setDefaultSoundPlayerIfUnset(null), "null default rejected");
            final AtomicInteger p1Calls = new AtomicInteger();
            final AtomicInteger p2Calls = new AtomicInteger();
            SoundCommandQueue.SoundPlayer p1 = new SoundCommandQueue.SoundPlayer() {
                @Override public void play(SoundCommandQueue.SoundCommand cmd) { p1Calls.incrementAndGet(); }
            };
            SoundCommandQueue.SoundPlayer p2 = new SoundCommandQueue.SoundPlayer() {
                @Override public void play(SoundCommandQueue.SoundCommand cmd) { p2Calls.incrementAndGet(); }
            };
            check(rt.setDefaultSoundPlayerIfUnset(p1), "setDefaultSoundPlayerIfUnset succeeds when unset");
            check(rt.soundPlayer() == p1, "soundPlayer is p1");
            check(!rt.setDefaultSoundPlayerIfUnset(p2), "setDefaultSoundPlayerIfUnset does not overwrite p1");
            check(rt.soundPlayer() == p1, "soundPlayer remains p1");

            rt.setSoundPlayer(p2);
            check(rt.soundPlayer() == p2, "setSoundPlayer overwrites p1 with p2");
            check(!rt.setDefaultSoundPlayerIfUnset(p1), "setDefaultSoundPlayerIfUnset does not overwrite adapter p2");

            byte[] snd = new byte[SoundCommandQueue.CMD_SOUND_BYTES];
            SoundCommandQueue.encodePayload(Xxh64.hash("minecraft:ui.button.click"), 0L, 0f, 0f, 0f, 1f, 1f, snd, 0);
            check(rt.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_SOUND, SoundCommandQueue.SOUND_UI_2D, snd, 0, snd.length)), "push sound for p2");
            rt.onClientTick();
            checkEq(0, p1Calls.get(), "p1 not invoked when p2 active");
            checkEq(1, p2Calls.get(), "p2 invoked on client tick");

            rt.setSoundPlayer(null);
            check(rt.soundPlayer() == null, "setSoundPlayer(null) clears player");
            check(rt.setDefaultSoundPlayerIfUnset(p1), "setDefaultSoundPlayerIfUnset succeeds after clear");
        } finally {
            rt.shutdown();
        }

        // Fresh client runtime without an adapter sound player lazily binds MinecraftSoundDispatcher.
        MockBackend b2 = new MockBackend();
        HostCoreRuntime rtAuto = new HostCoreRuntime(b2, tmp.resolve("snd-auto"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rtAuto.onClientTick();
            check(rtAuto.soundPlayer() == null, "empty soundQueue does not eagerly bind fallback dispatcher");
            byte[] snd = new byte[SoundCommandQueue.CMD_SOUND_BYTES];
            SoundCommandQueue.encodePayload(Xxh64.hash("gui.button.press"), 0L, 0f, 0f, 0f, 1f, 1f, snd, 0);
            check(rtAuto.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_SOUND, SoundCommandQueue.SOUND_UI_2D, snd, 0, snd.length)), "push sound for fallback");
            rtAuto.onClientTick();
            check(rtAuto.soundPlayer() instanceof SoundCommandQueue.MinecraftSoundDispatcher,
                "fallback binds MinecraftSoundDispatcher when unset");
            check(rtAuto.soundQueue().getDispatcher() == rtAuto.soundPlayer(),
                "SoundCommandQueue wired to fallback MinecraftSoundDispatcher");
            check(rtAuto.soundQueue().isEmpty(), "fallback drained queued sound cleanly");
            check(rtAuto.soundQueue().getDroppedNoContextCount() >= 1L,
                "fallback records droppedNoContext without live audio context");
        } finally {
            rtAuto.shutdown();
        }

        // Dedicated server never auto-binds a client MinecraftSoundDispatcher.
        MockBackend b3 = new MockBackend();
        HostCoreRuntime rtSrv = new HostCoreRuntime(b3, tmp.resolve("snd-srv"), HostAbi.MC_26_1_2, true, false, true);
        try {
            byte[] snd = new byte[SoundCommandQueue.CMD_SOUND_BYTES];
            SoundCommandQueue.encodePayload(Xxh64.hash("minecraft:ui.button.click"), 0L, 0f, 0f, 0f, 1f, 1f, snd, 0);
            check(rtSrv.rings().clientCmd.tryPush(HostCoreRuntime.encodeCommandRecord(
                HostAbi.CMD_SOUND, 0, snd, 0, snd.length)), "push sound on server runtime");
            rtSrv.onClientTick();
            check(rtSrv.soundPlayer() == null, "dedicated server does not auto-bind MinecraftSoundDispatcher");
        } finally {
            rtSrv.shutdown();
        }
    }

    private static void testAgentTransformerCacheKeyUniqueness(Path tmp) throws IOException {
        Path cacheDir = tmp.resolve("agent-cache-keys");
        byte[] agentHash = Blake3.hash("agent-keys".getBytes(StandardCharsets.UTF_8));
        byte[] mvmap = buildMvmap(HostAbi.MC_1_21_1,
            new String[][] { { "net/minecraft/test/Sample", "obf/S" } },
            new String[][] { { "net/minecraft/test/Sample", "compute", "(I)I", "a", "(I)I" } }
        );
        SymbolTable sym21 = SymbolTable.parse(mvmap);
        SymbolTable sym26 = SymbolTable.identity(HostAbi.MC_26_1_2);
        byte[] mcpt = buildMcpt(Collections.singletonList(
            new McptSpec("net/minecraft/test/Sample", "compute", "(I)I",
                "com/marrow/hostcore/HostCoreIntegrationTest$HookSink", "onHead", "(Ljava/lang/Object;I)V",
                HostAbi.MC_1_21_1, HostAbi.MC_26_1_2, (short) 1,
                McptPatchReader.FLAG_PASS_THIS | McptPatchReader.FLAG_PASS_ARGS,
                McptPatchReader.PatchKind.HEAD_HOOK)
        ));
        McptPatchReader.PatchTable patches = McptPatchReader.read(mcpt);
        HostDiagRing diag = new HostDiagRing();
        TransformCache shared = new TransformCache(cacheDir, agentHash, sym21.imageHash(), diag);

        // 1. CoreClassTransformer delegates to McptLowerer.cacheKey and separates (headless, server, mcVersion).
        java.util.Set<String> allKeys = new java.util.HashSet<String>();
        for (int mode = 0; mode < 4; mode++) {
            boolean headless = (mode & 1) != 0;
            boolean server = (mode & 2) != 0;
            HostCoreAgent.CoreClassTransformer tx21 = new HostCoreAgent.CoreClassTransformer(
                HostAbi.MC_1_21_1, headless, server, sym21, patches, shared, diag);
            checkEq(headless, tx21.isHeadless(), "coreTx21 isHeadless mode=" + mode);
            checkEq(server, tx21.isDedicatedServer(), "coreTx21 isDedicatedServer mode=" + mode);
            String k21 = tx21.cacheKey("obf/S");
            checkEq(tx21.lowerer().cacheKey("obf/S", headless), k21, "coreTx21 uses McptLowerer.cacheKey");
            check(allKeys.add(k21), "unique mcpt 1.21.1 key mode=" + mode);

            HostCoreAgent.CoreClassTransformer tx26 = new HostCoreAgent.CoreClassTransformer(
                HostAbi.MC_26_1_2, headless, server, sym26, patches, shared, diag);
            String k26 = tx26.cacheKey("obf/S");
            checkEq(tx26.lowerer().cacheKey("obf/S", headless), k26, "coreTx26 uses McptLowerer.cacheKey");
            check(allKeys.add(k26), "unique mcpt 26.1.2 key mode=" + mode);

            HostCoreAgent.Mc26PlanTransformer p26 = new HostCoreAgent.Mc26PlanTransformer(
                server, headless, shared, diag);
            checkEq(headless, p26.isHeadless(), "mc26Tx isHeadless mode=" + mode);
            checkEq(server, p26.isDedicatedServer(), "mc26Tx isDedicatedServer mode=" + mode);
            String pk26 = p26.cacheKey("obf/S");
            checkEq(Mc26PatchPlan.cacheKey("obf/S", server, headless), pk26, "mc26Tx uses Mc26PatchPlan.cacheKey");
            check(allKeys.add(pk26), "unique mc26 key mode=" + mode);

            String pk17 = HostCoreRuntime.cacheKey(HostCoreRuntime.CACHE_STAGE_MC17, headless, server, "obf/S");
            check(allKeys.add(pk17), "unique mc17 key mode=" + mode);
        }

        // 2. Shared TransformCache separates windowed vs headless CoreClassTransformer entries.
        HostCoreAgent.CoreClassTransformer winCore = new HostCoreAgent.CoreClassTransformer(
            HostAbi.MC_1_21_1, false, false, sym21, patches, shared, diag);
        HostCoreAgent.CoreClassTransformer hlCore = new HostCoreAgent.CoreClassTransformer(
            HostAbi.MC_1_21_1, true, false, sym21, patches, shared, diag);
        byte[] sample = buildSampleClassBytes("obf/S", "a");
        byte[] wOut = winCore.transform(null, "obf/S", null, null, sample);
        check(wOut != null, "windowed core transform produced bytes");
        checkEq(1L, shared.missCount(), "windowed core cold miss");
        byte[] hOut = hlCore.transform(null, "obf/S", null, null, sample);
        check(hOut != null, "headless core transform produced bytes");
        checkEq(2L, shared.missCount(), "headless core misses instead of reusing windowed entry");
        checkEq(0L, shared.hitCount(), "no false cache hit across headless toggle");
        check(Arrays.equals(wOut, winCore.transform(null, "obf/S", null, null, sample)), "windowed repeat hits");
        check(Arrays.equals(hOut, hlCore.transform(null, "obf/S", null, null, sample)), "headless repeat hits");
        checkEq(2L, shared.hitCount(), "two warm hits after separate puts");

        // 3. Shared TransformCache separates windowed vs headless Mc26PlanTransformer Window bytecode.
        TransformCache shared26 = new TransformCache(tmp.resolve("mc26-win-cache"), agentHash, sym26.imageHash(), diag);
        HostCoreAgent.Mc26PlanTransformer win26 = new HostCoreAgent.Mc26PlanTransformer(false, false, shared26, diag);
        HostCoreAgent.Mc26PlanTransformer hl26 = new HostCoreAgent.Mc26PlanTransformer(false, true, shared26, diag);
        byte[] rawWin = buildMc26WindowClassBytes();
        byte[] winPatched = win26.transform(null, Mc26PatchPlan.CLS_WINDOW, null, null, rawWin);
        check(winPatched != null, "windowed mc26 Window patched");
        byte[] hlPatched = hl26.transform(null, Mc26PatchPlan.CLS_WINDOW, null, null, rawWin);
        check(hlPatched != null, "headless mc26 Window patched");
        check(!Arrays.equals(winPatched, hlPatched), "headless mc26 Window differs from windowed (GLFW_VISIBLE=0)");
        checkEq(2L, shared26.missCount(), "mc26 windowed and headless do not collide in shared cache");
        check(Arrays.equals(hlPatched, hl26.transform(null, Mc26PatchPlan.CLS_WINDOW, null, null, rawWin)),
            "mc26 headless hits its own cache entry");
        check(Arrays.equals(winPatched, win26.transform(null, Mc26PatchPlan.CLS_WINDOW, null, null, rawWin)),
            "mc26 windowed hits its own cache entry");
        checkEq(2L, shared26.hitCount(), "mc26 two distinct warm hits");

        // 4. Shared TransformCache separates direct vs bootstrap-bridge (useBootstrapBridge) Mc26PlanTransformer.
        HostCoreAgent.Mc26PlanTransformer br26 = new HostCoreAgent.Mc26PlanTransformer(false, false, true, shared26, diag);
        check(!win26.usesBootstrapBridge() && br26.usesBootstrapBridge(), "usesBootstrapBridge flag matches constructor");
        check(!win26.cacheKey(Mc26PatchPlan.CLS_WINDOW).equals(br26.cacheKey(Mc26PatchPlan.CLS_WINDOW)),
            "mc26 direct and bridge26 cache keys differ");
        byte[] brPatched = br26.transform(null, Mc26PatchPlan.CLS_WINDOW, null, null, rawWin);
        check(brPatched != null && !Arrays.equals(winPatched, brPatched),
            "mc26 bridge26 Window bytecode differs from direct adapter bytecode");
        checkEq(3L, shared26.missCount(), "mc26 bridge26 does not collide with direct cache entry");
        check(Arrays.equals(brPatched, br26.transform(null, Mc26PatchPlan.CLS_WINDOW, null, null, rawWin)),
            "mc26 bridge26 hits its own cache entry");
    }


    public static final class FakeFontId {
        public final String full;
        private FakeFontId(String full) { this.full = full; }
        public static FakeFontId fromNamespaceAndPath(String ns, String path) { return new FakeFontId(ns + ":" + path); }
    }

    public static final class FakeFontResource {
        private final byte[] data;
        public FakeFontResource(byte[] data) { this.data = data; }
        public java.io.InputStream open() { return new java.io.ByteArrayInputStream(data); }
    }

    public static final class FakeFontResourceManager {
        public final Map<String, byte[]> entries = new LinkedHashMap<String, byte[]>();
        public java.util.Optional<FakeFontResource> getResource(FakeFontId id) {
            byte[] d = id == null ? null : entries.get(id.full);
            return d == null ? java.util.Optional.<FakeFontResource>empty() : java.util.Optional.of(new FakeFontResource(d));
        }
    }

    public static final class FakeMinecraftClientForFonts {
        private final FakeFontResourceManager rm;
        public FakeMinecraftClientForFonts(FakeFontResourceManager rm) { this.rm = rm; }
        public FakeFontResourceManager getResourceManager() { return rm; }
    }

    private static void testInventoryMirrorNoPreCommitOnReject(Path tmp) {
        MockBackend backend = new MockBackend();
        final HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("inv-reject"), HostAbi.MC_26_1_2, true, false, false);
        rt.init();
        final long pid = 77L;
        final long stoneHash = Xxh64.hash("minecraft:stone");
        final long dirtHash = Xxh64.hash("minecraft:dirt");
        final long unknownHash = Xxh64.hash("mod:missing_item");
        check(rt.playerInvSync().registerPlayer(pid), "register player for mirror reject test");
        rt.playerInvSync().syncSlot(pid, 1, stoneHash, 10, 64, 0);
        rt.playerInvSync().syncSlot(pid, PlayerInvSync.PLAYER_CARRIED_SLOT, stoneHash, 4, 64, 0);

        // 1. Listener returning false leaves mirror untouched (never pre-committed).
        final AtomicBoolean sawOldInside = new AtomicBoolean();
        rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
            @Override
            public boolean onApplyInventoryCommand(PlayerInvSync.ValidatedCommand command) {
                sawOldInside.set(rt.playerInvSync().getSlot(pid, command.slot()).itemHash() == stoneHash);
                return false;
            }
        });
        byte[] badSlot = PlayerInvSync.encodeSetPlayerSlotCmd(1, 5, unknownHash, pid, 0);
        rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, badSlot, 0, badSlot.length));
        rt.drainServerCommands();
        check(sawOldInside.get(), "listener observed pre-mutation mirror slot inside callback");
        checkEq(stoneHash, rt.playerInvSync().getSlot(pid, 1).itemHash(), "rejected CMD_SET_PLAYER_SLOT left mirror untouched");
        checkEq(10, rt.playerInvSync().getSlot(pid, 1).count(), "rejected CMD_SET_PLAYER_SLOT kept prior count");

        byte[] badCarried = PlayerInvSync.encodeSetCarriedCmd(2, 0, unknownHash, pid);
        rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_CARRIED, 0, badCarried, 0, badCarried.length));
        rt.drainServerCommands();
        checkEq(stoneHash, rt.playerInvSync().getCarried(pid).itemHash(), "rejected CMD_SET_CARRIED left mirror untouched");

        // 2. Listener throwing RuntimeException leaves mirror untouched.
        rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
            @Override
            public boolean onApplyInventoryCommand(PlayerInvSync.ValidatedCommand command) {
                throw new IllegalStateException("simulated host failure");
            }
        });
        byte[] goodSlot = PlayerInvSync.encodeSetPlayerSlotCmd(1, 3, dirtHash, pid, 0);
        rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, goodSlot, 0, goodSlot.length));
        rt.drainServerCommands();
        checkEq(stoneHash, rt.playerInvSync().getSlot(pid, 1).itemHash(), "throwing listener left mirror untouched");

        // 3. Legacy void onValidatedInventoryCommand listener returning early (e.g. missing player) leaves mirror untouched.
        final AtomicInteger legacyCalls = new AtomicInteger();
        rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
            @Override
            public void onValidatedInventoryCommand(PlayerInvSync.ValidatedCommand command) {
                legacyCalls.incrementAndGet();
            }
        });
        rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, goodSlot, 0, goodSlot.length));
        rt.drainServerCommands();
        checkEq(1, legacyCalls.get(), "legacy listener invoked");
        checkEq(stoneHash, rt.playerInvSync().getSlot(pid, 1).itemHash(), "legacy void listener did not force mirror commit");

        // 4. Listener returning true commits mirror AFTER callback returns (not before).
        sawOldInside.set(false);
        rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
            @Override
            public boolean onApplyInventoryCommand(PlayerInvSync.ValidatedCommand command) {
                sawOldInside.set(rt.playerInvSync().getSlot(pid, 1).itemHash() == stoneHash);
                return true;
            }
        });
        rt.rings().serverCmd.tryPush(HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, goodSlot, 0, goodSlot.length));
        rt.drainServerCommands();
        check(sawOldInside.get(), "accepted listener still observed old mirror before returning true");
        checkEq(dirtHash, rt.playerInvSync().getSlot(pid, 1).itemHash(), "accepted CMD_SET_PLAYER_SLOT committed after return");
        checkEq(3, rt.playerInvSync().getSlot(pid, 1).count(), "accepted CMD_SET_PLAYER_SLOT updated count");
        rt.shutdown();
    }

    private static void testStreamMinecraftFontsAndResourcePackOverride(Path tmp) throws Exception {
        byte[] asciiBytes = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x01, 0x02, 0x03, 0x04 };
        byte[] nonlatinBytes = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x0A, 0x0B, 0x0C, 0x0D };
        byte[] jsonBytes = "{\"providers\":[]}".getBytes(StandardCharsets.UTF_8);
        byte[] overrideAscii = new byte[] { (byte) 0x89, 0x50, 0x4E, 0x47, 0x7F, 0x55, 0x22, 0x11 };

        Path jarPath = tmp.resolve("minecraft-test-font.jar");
        try (java.util.jar.JarOutputStream jos = new java.util.jar.JarOutputStream(Files.newOutputStream(jarPath))) {
            jos.putNextEntry(new java.util.jar.JarEntry("assets/minecraft/textures/font/ascii.png"));
            jos.write(asciiBytes);
            jos.closeEntry();
            jos.putNextEntry(new java.util.jar.JarEntry("assets/minecraft/textures/font/nonlatin_european.png"));
            jos.write(nonlatinBytes);
            jos.closeEntry();
            jos.putNextEntry(new java.util.jar.JarEntry("assets/minecraft/font/default.json"));
            jos.write(jsonBytes);
            jos.closeEntry();
        }

        // Bind SymbolTable mapping Identifier & Resource to our fake resource-pack test classes.
        byte[] mvmap = buildMvmap(HostAbi.MC_26_1_2,
            new String[][] {
                { "net/minecraft/resources/Identifier", FakeFontId.class.getName().replace('.', '/') },
                { "net/minecraft/server/packs/resources/Resource", FakeFontResource.class.getName().replace('.', '/') },
                { "net/minecraft/server/packs/resources/ResourceManager", FakeFontResourceManager.class.getName().replace('.', '/') }
            },
            new String[0][]
        );

        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("font-game"), HostAbi.MC_26_1_2, true, false, false);
        rt.loadMappings(mvmap);
        rt.init(0x9999L);
        check(hasDiagCode(rt.diagnostics(), "MC_FONT_MISSING"), "missing ascii.png on non-dedicated glLoader!=0 logs MC_FONT_MISSING");

        try (java.net.URLClassLoader ucl = new java.net.URLClassLoader(new java.net.URL[] { jarPath.toUri().toURL() }, null)) {
            Path discovered = rt.discoverMcJarPath(ucl, null);
            check(jarPath.toAbsolutePath().equals(discovered), "discoverMcJarPath locates jar from URLClassLoader");

            int first = rt.streamMinecraftFonts(ucl, null, null);
            checkEq(4, first, "streamMinecraftFonts uploaded ascii + nonlatin + default.json + jar path");
            checkEq("89504e4701020304", backend.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX), "ascii hex uploaded");
            checkEq("89504e470a0b0c0d", backend.configs.get(HostCoreRuntime.CFG_MC_FONT_NONLATIN_HEX), "nonlatin hex uploaded");
            checkEq(Blake3.toHex(jsonBytes), backend.configs.get(HostCoreRuntime.CFG_MC_FONT_DEFAULT_JSON_HEX), "default.json hex uploaded");
            checkEq(jarPath.toAbsolutePath().toString(), backend.configs.get(HostCoreRuntime.CFG_MC_JAR_PATH), "ui.mc_jar_path uploaded");

            // Repeat call deduplicates all 4 entries.
            checkEq(0, rt.streamMinecraftFonts(ucl, null, jarPath), "repeat streamMinecraftFonts deduplicated to 0");

            // ResourceManager override replaces ascii.png while keeping nonlatin & default.json from JAR.
            FakeFontResourceManager rm = new FakeFontResourceManager();
            rm.entries.put("minecraft:textures/font/ascii.png", overrideAscii);
            int updated = rt.streamMinecraftFonts(HostCoreIntegrationTest.class.getClassLoader(), rm, jarPath);
            checkEq(1, updated, "resource-pack override re-uploaded only ascii.png");
            checkEq("89504e477f552211", backend.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX), "override ascii hex uploaded");
            checkEq(0, rt.streamMinecraftFonts(HostCoreIntegrationTest.class.getClassLoader(), rm, jarPath), "repeat override deduplicated");

            // setClientInstance + endResourceReload re-streams updated resource-pack ascii.png automatically.
            FakeMinecraftClientForFonts mc = new FakeMinecraftClientForFonts(rm);
            rt.setClientInstance(mc);
            rm.entries.put("minecraft:textures/font/ascii.png", new byte[] { 0x12, 0x34, 0x56 });
            rt.endResourceReload();
            checkEq("123456", backend.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX), "endResourceReload pushed swapped ascii.png");
        } finally {
            rt.shutdown();
        }

        // Verify against real minecraft-1.21.1-client.jar when present on this machine.
        String prismEnv = System.getenv("MARROW_PRISM_DIR");
        String appData = System.getenv("APPDATA");
        Path prismRoot = prismEnv != null && !prismEnv.isEmpty()
            ? java.nio.file.Paths.get(prismEnv)
            : (appData != null && !appData.isEmpty() ? java.nio.file.Paths.get(appData, "PrismLauncher") : null);
        Path realJar = prismRoot != null
            ? prismRoot.resolve("libraries").resolve("com").resolve("mojang").resolve("minecraft")
                .resolve("1.21.1").resolve("minecraft-1.21.1-client.jar")
            : null;
        if (realJar != null && Files.isRegularFile(realJar)) {
            MockBackend bReal = new MockBackend();
            HostCoreRuntime rtReal = new HostCoreRuntime(bReal, tmp.resolve("font-real21"), HostAbi.MC_1_21_1, true, false, false);
            rtReal.init(0L);
            try {
                int n = rtReal.streamMinecraftFonts(null, null, realJar);
                checkEq(4, n, "real 1.21.1 client JAR streamed ascii + nonlatin + default.json + jar path");
                String aHex = bReal.configs.get(HostCoreRuntime.CFG_MC_FONT_ASCII_HEX);
                check(aHex != null && aHex.startsWith("89504e470d0a1a0a"), "real 1.21.1 ascii.png has PNG signature");
                checkEq(0, rtReal.streamMinecraftFonts(null, null, realJar), "real 1.21.1 repeat stream deduplicated");
            } finally {
                rtReal.shutdown();
            }
        }
    }

    private static byte[] buildMc26WindowClassBytes() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(bos);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(52); // Java 8 classfile
        d.writeShort(19); // 18 CP entries (1..18)
        d.writeByte(1); d.writeUTF(Mc26PatchPlan.CLS_WINDOW);                         // 1
        d.writeByte(7); d.writeShort(1);                                               // 2
        d.writeByte(1); d.writeUTF("java/lang/Object");                                // 3
        d.writeByte(7); d.writeShort(3);                                               // 4
        d.writeByte(1); d.writeUTF("onFocus");                                         // 5
        d.writeByte(1); d.writeUTF("(JZ)V");                                           // 6
        d.writeByte(1); d.writeUTF("Code");                                            // 7
        d.writeByte(1); d.writeUTF("createGlfwWindow");                                // 8
        d.writeByte(1); d.writeUTF(Mc26PatchPlan.DESC_WINDOW_CREATE_GLFW);             // 9
        d.writeByte(1); d.writeUTF(Mc26PatchPlan.GLFW_CLASS);                          // 10
        d.writeByte(7); d.writeShort(10);                                              // 11
        d.writeByte(1); d.writeUTF("glfwCreateWindow");                                // 12
        d.writeByte(1); d.writeUTF("(IILjava/lang/CharSequence;JJ)J");                 // 13
        d.writeByte(12); d.writeShort(12); d.writeShort(13);                           // 14
        d.writeByte(10); d.writeShort(11); d.writeShort(14);                           // 15
        d.writeByte(1); d.writeUTF("<init>");                                          // 16
        d.writeByte(1); d.writeUTF("()V");                                             // 17
        d.writeByte(12); d.writeShort(16); d.writeShort(17);                           // 18

        d.writeShort(0x0021); // public super
        d.writeShort(2);
        d.writeShort(4);
        d.writeShort(0); // interfaces
        d.writeShort(0); // fields
        d.writeShort(2); // methods

        // public void onFocus(long handle, boolean focused) { return; }
        d.writeShort(0x0001);
        d.writeShort(5);
        d.writeShort(6);
        d.writeShort(1);
        d.writeShort(7);
        d.writeInt(13);
        d.writeShort(0); // max_stack
        d.writeShort(4); // max_locals (this + long + boolean)
        d.writeInt(1);   // code_length
        d.writeByte(0xB1); // return
        d.writeShort(0); // exception_table
        d.writeShort(0); // attrs

        // public long createGlfwWindow(int w, int h, String title, long mon, GpuBackend b)
        //   { return GLFW.glfwCreateWindow(w, h, title, mon, 0L); }
        d.writeShort(0x0001);
        d.writeShort(8);
        d.writeShort(9);
        d.writeShort(1);
        d.writeShort(7);
        d.writeInt(22);
        d.writeShort(7); // max_stack (i, i, ref, long, long)
        d.writeShort(7); // max_locals (this=0, w=1, h=2, title=3, mon=4..5, backend=6)
        d.writeInt(10);  // code_length
        d.writeByte(0x1B); // iload_1
        d.writeByte(0x1C); // iload_2
        d.writeByte(0x2D); // aload_3
        d.writeByte(0x16); d.writeByte(4); // lload 4
        d.writeByte(0x09); // lconst_0
        d.writeByte(0xB8); d.writeShort(15); // invokestatic glfwCreateWindow
        d.writeByte(0xAD); // lreturn
        d.writeShort(0); // exception_table
        d.writeShort(0); // attrs

        d.writeShort(0); // class attrs
        d.flush();
        byte[] raw = bos.toByteArray();
        return raw;
    }
    // --- Binary fixture builders matching Blood pack/mappings/patch specs ---

    private static byte[] buildMvmap(int mcCode, String[][] classes, String[][] methods) {
        return buildMvmapWithFields(mcCode, classes, new String[0][], methods);
    }

    private static byte[] buildMvmapWithFields(int mcCode, String[][] classes, String[][] fields, String[][] methods) {
        final class Rec {
            final long hash;
            final byte[] key;
            final byte[] name;
            final byte[] desc;
            final int flags;
            Rec(long hash, byte[] key, byte[] name, byte[] desc, int flags) {
                this.hash = hash;
                this.key = key;
                this.name = name;
                this.desc = desc;
                this.flags = flags;
            }
        }
        List<Rec> recs = new ArrayList<Rec>();
        for (int i = 0; i < classes.length; i++) {
            byte[] k = ("C\t" + classes[i][0]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k, classes[i][1].getBytes(StandardCharsets.UTF_8), new byte[0], SymbolTable.KIND_CLASS));
        }
        for (int i = 0; i < fields.length; i++) {
            byte[] k = ("F\t" + fields[i][0] + "\t" + fields[i][1]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k,
                fields[i][2].getBytes(StandardCharsets.UTF_8),
                fields[i][3].getBytes(StandardCharsets.UTF_8),
                SymbolTable.KIND_FIELD));
        }
        for (int i = 0; i < methods.length; i++) {
            byte[] k = ("M\t" + methods[i][0] + "\t" + methods[i][1] + "\t" + methods[i][2]).getBytes(StandardCharsets.UTF_8);
            recs.add(new Rec(Xxh64.hash(k, 0L), k,
                methods[i][3].getBytes(StandardCharsets.UTF_8),
                methods[i][4].getBytes(StandardCharsets.UTF_8),
                SymbolTable.KIND_METHOD));
        }
        Collections.sort(recs, new Comparator<Rec>() {
            @Override
            public int compare(Rec a, Rec b) {
                int c = Long.compareUnsigned(a.hash, b.hash);
                if (c != 0) {
                    return c;
                }
                int min = Math.min(a.key.length, b.key.length);
                for (int i = 0; i < min; i++) {
                    int d = (a.key[i] & 0xFF) - (b.key[i] & 0xFF);
                    if (d != 0) {
                        return d;
                    }
                }
                return Integer.compare(a.key.length, b.key.length);
            }
        });
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = recs.size();
        byte[] out = new byte[SymbolTable.HEADER_BYTES + n * SymbolTable.ENTRY_BYTES];
        byte[] magic = { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 };
        System.arraycopy(magic, 0, out, 0, 8);
        Xxh64.putLe32(out, 8, mcCode);
        Xxh64.putLe32(out, 12, classes.length);
        Xxh64.putLe32(out, 16, fields.length);
        Xxh64.putLe32(out, 20, methods.length);
        for (int i = 0; i < n; i++) {
            Rec r = recs.get(i);
            int ko = pool.size();
            pool.write(r.key, 0, r.key.length);
            int no = pool.size();
            pool.write(r.name, 0, r.name.length);
            int dOff = pool.size();
            pool.write(r.desc, 0, r.desc.length);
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
        byte[] digest = Blake3.hash(full, 0, out.length + poolBytes.length);
        System.arraycopy(digest, 0, full, out.length + poolBytes.length, SymbolTable.CHECKSUM_BYTES);
        return full;
    }

    private static final class McptSpec {
        final String owner, member, desc, hc, hm, hd;
        final int mcMin, mcMax, flags;
        final short priority;
        final McptPatchReader.PatchKind kind;
        McptSpec(String owner, String member, String desc, String hc, String hm, String hd,
                 int mcMin, int mcMax, short priority, int flags, McptPatchReader.PatchKind kind) {
            this.owner = owner; this.member = member; this.desc = desc;
            this.hc = hc; this.hm = hm; this.hd = hd;
            this.mcMin = mcMin; this.mcMax = mcMax; this.priority = priority;
            this.flags = flags; this.kind = kind;
        }
    }

    private static byte[] buildMcpt(List<McptSpec> specs) {
        ByteArrayOutputStream pool = new ByteArrayOutputStream();
        int n = specs.size();
        byte[] hdrAndEntries = new byte[McptPatchReader.HEADER_BYTES + n * McptPatchReader.ENTRY_BYTES];
        Xxh64.putLe32(hdrAndEntries, 0, McptPatchReader.MAGIC);
        Xxh64.putLe32(hdrAndEntries, 4, McptPatchReader.VERSION);
        Xxh64.putLe32(hdrAndEntries, 8, n);
        for (int i = 0; i < n; i++) {
            McptSpec s = specs.get(i);
            int off = McptPatchReader.HEADER_BYTES + i * McptPatchReader.ENTRY_BYTES;
            putSpan(hdrAndEntries, off + 0, pool, s.owner);
            putSpan(hdrAndEntries, off + 8, pool, s.member);
            putSpan(hdrAndEntries, off + 16, pool, s.desc);
            putSpan(hdrAndEntries, off + 24, pool, s.hc);
            putSpan(hdrAndEntries, off + 32, pool, s.hm);
            putSpan(hdrAndEntries, off + 40, pool, s.hd);
            Xxh64.putLe32(hdrAndEntries, off + 48, s.mcMin);
            Xxh64.putLe32(hdrAndEntries, off + 52, s.mcMax);
            HostCoreRuntime.putU16Le(hdrAndEntries, off + 56, s.priority);
            HostCoreRuntime.putU16Le(hdrAndEntries, off + 58, s.flags);
            hdrAndEntries[off + 60] = (byte) s.kind.tag;
        }
        byte[] poolBytes = pool.toByteArray();
        Xxh64.putLe32(hdrAndEntries, 12, poolBytes.length);
        byte[] full = new byte[hdrAndEntries.length + poolBytes.length];
        System.arraycopy(hdrAndEntries, 0, full, 0, hdrAndEntries.length);
        System.arraycopy(poolBytes, 0, full, hdrAndEntries.length, poolBytes.length);
        CRC32 crc = new CRC32();
        crc.update(full, 0, 20);
        crc.update(full, 24, full.length - 24);
        Xxh64.putLe32(full, 20, (int) crc.getValue());
        return full;
    }

    private static void putSpan(byte[] dst, int off, ByteArrayOutputStream pool, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length == 0) {
            Xxh64.putLe32(dst, off, 0);
            Xxh64.putLe32(dst, off + 4, 0);
            return;
        }
        Xxh64.putLe32(dst, off, pool.size());
        Xxh64.putLe32(dst, off + 4, b.length);
        pool.write(b, 0, b.length);
    }

    private static byte[] buildClot(byte[] mvmap, byte[] mcpt) {
        return buildClotWithMcnt(mvmap, mcpt, null);
    }

    private static byte[] buildSingleItemMcnt(String id, int maxStack) {
        byte[] idBytes = id.getBytes(StandardCharsets.UTF_8);
        int poolOff = ItemDef88.MCNT_HEADER_AND_DIR_BYTES;
        int itemOff = poolOff + idBytes.length;
        int total = itemOff + ItemDef88.STRIDE;
        byte[] raw = new byte[total];
        Xxh64.putLe32(raw, 0, ItemDef88.MCNT_MAGIC);
        Xxh64.putLe32(raw, 4, ItemDef88.MCNT_VERSION);
        Xxh64.putLe32(raw, 12, ItemDef88.MCNT_TABLE_COUNT);
        HostCoreRuntime.putLe64(raw, 16, total);
        Xxh64.putLe32(raw, 24, poolOff);
        Xxh64.putLe32(raw, 28, idBytes.length);
        int dirBase = ItemDef88.MCNT_HEADER_BYTES + ItemDef88.TBL_ITEM * ItemDef88.MCNT_DIR_ENTRY_BYTES;
        Xxh64.putLe32(raw, dirBase, itemOff);
        Xxh64.putLe32(raw, dirBase + 4, 1);
        Xxh64.putLe32(raw, dirBase + 8, ItemDef88.STRIDE);
        System.arraycopy(idBytes, 0, raw, poolOff, idBytes.length);
        ItemDef88 def = new ItemDef88(
            0, id, Xxh64.hash(id), 0, idBytes.length,
            maxStack, 0, 0, ItemDef88.RARITY_COMMON, ItemDef88.ITEM_PLAIN,
            0, ItemDef88.ARMOR_NONE, 0f, 0f, 0f, 0f, 0f, 0f, 0, 0, 0f, 0, 0L, 0, 0, 0, 0
        );
        def.encodeRecord(raw, itemOff);
        return raw;
    }

    private static byte[] buildVoidMethodCallingDisplayCreate(String internalName, String methodName) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(bos);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(50); // Java 6 classfile (1.7.10)
        d.writeShort(16); // 15 CP entries (1..15)
        // 1: Utf8 internalName
        d.writeByte(1); d.writeUTF(internalName);
        // 2: Class #1
        d.writeByte(7); d.writeShort(1);
        // 3: Utf8 java/lang/Object
        d.writeByte(1); d.writeUTF("java/lang/Object");
        // 4: Class #3
        d.writeByte(7); d.writeShort(3);
        // 5: Utf8 <init>
        d.writeByte(1); d.writeUTF("<init>");
        // 6: Utf8 ()V
        d.writeByte(1); d.writeUTF("()V");
        // 7: NameAndType #5 #6
        d.writeByte(12); d.writeShort(5); d.writeShort(6);
        // 8: Methodref #4 #7
        d.writeByte(10); d.writeShort(4); d.writeShort(7);
        // 9: Utf8 methodName
        d.writeByte(1); d.writeUTF(methodName);
        // 10: Utf8 Code
        d.writeByte(1); d.writeUTF("Code");
        // 11: Utf8 org/lwjgl/opengl/Display
        d.writeByte(1); d.writeUTF("org/lwjgl/opengl/Display");
        // 12: Class #11
        d.writeByte(7); d.writeShort(11);
        // 13: Utf8 create
        d.writeByte(1); d.writeUTF("create");
        // 14: NameAndType #13 #6
        d.writeByte(12); d.writeShort(13); d.writeShort(6);
        // 15: Methodref #12 #14
        d.writeByte(10); d.writeShort(12); d.writeShort(14);

        d.writeShort(0x0021); // public super
        d.writeShort(2);
        d.writeShort(4);
        d.writeShort(0); // interfaces
        d.writeShort(0); // fields
        d.writeShort(2); // methods

        // <init>()V
        d.writeShort(0x0001);
        d.writeShort(5);
        d.writeShort(6);
        d.writeShort(1);
        d.writeShort(10);
        d.writeInt(17);
        d.writeShort(1);
        d.writeShort(1);
        d.writeInt(5);
        d.writeByte(0x2A);
        d.writeByte(0xB7); d.writeShort(8);
        d.writeByte(0xB1);
        d.writeShort(0);
        d.writeShort(0);

        // methodName()V: invokestatic Display.create()V; return
        d.writeShort(0x0001);
        d.writeShort(9);
        d.writeShort(6);
        d.writeShort(1);
        d.writeShort(10);
        d.writeInt(16);
        d.writeShort(0);
        d.writeShort(1);
        d.writeInt(4);
        d.writeByte(0xB8); d.writeShort(15);
        d.writeByte(0xB1);
        d.writeShort(0);
        d.writeShort(0);

        d.writeShort(0); // class attributes
        d.flush();
        return bos.toByteArray();
    }

    private static byte[] buildClotWithMcnt(byte[] mvmap, byte[] mcpt, byte[] mcnt) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] header = new byte[HostCoreRuntime.CLOT_HEADER_AND_DIR_BYTES];
        out.write(header, 0, header.length);
        int[] offGran = new int[16];
        int[] elems = new int[16];
        long[] lens = new long[16];

        if (mvmap != null) {
            byte[] bin = new byte[32 + mvmap.length];
            Xxh64.putLe32(bin, 0, 1);
            Xxh64.putLe32(bin, 16, HostCoreRuntime.FOURCC_MMAP);
            Xxh64.putLe32(bin, 20, 32);
            Xxh64.putLe32(bin, 24, mvmap.length);
            System.arraycopy(mvmap, 0, bin, 32, mvmap.length);
            pad64(out);
            offGran[HostCoreRuntime.SECT_BIN_TABLES] = out.size() >>> 6;
            elems[HostCoreRuntime.SECT_BIN_TABLES] = bin.length;
            lens[HostCoreRuntime.SECT_BIN_TABLES] = bin.length;
            out.write(bin, 0, bin.length);
        }
        if (mcpt != null) {
            byte[] patchSec = new byte[28];
            HostCoreRuntime.putLe64(patchSec, 0, Xxh64.hash(HostCoreRuntime.MCPT1_PATCH_ENTRY_NAME, 0L));
            HostCoreRuntime.putLe64(patchSec, 8, 0L);
            HostCoreRuntime.putLe64(patchSec, 16, Xxh64.hash(mcpt, 0L));
            Xxh64.putLe32(patchSec, 24, mcpt.length);
            pad64(out);
            offGran[HostCoreRuntime.SECT_CLASS_PATCHES] = out.size() >>> 6;
            elems[HostCoreRuntime.SECT_CLASS_PATCHES] = 1;
            lens[HostCoreRuntime.SECT_CLASS_PATCHES] = patchSec.length;
            out.write(patchSec, 0, patchSec.length);

            pad64(out);
            offGran[HostCoreRuntime.SECT_DATA_ARENA] = out.size() >>> 6;
            elems[HostCoreRuntime.SECT_DATA_ARENA] = mcpt.length;
            lens[HostCoreRuntime.SECT_DATA_ARENA] = mcpt.length;
            out.write(mcpt, 0, mcpt.length);
        }
        if (mcnt != null) {
            pad64(out);
            offGran[HostCoreRuntime.SECT_CONTENT_DEFS] = out.size() >>> 6;
            elems[HostCoreRuntime.SECT_CONTENT_DEFS] = 1;
            lens[HostCoreRuntime.SECT_CONTENT_DEFS] = mcnt.length;
            out.write(mcnt, 0, mcnt.length);
        }
        pad64(out);
        byte[] img = out.toByteArray();
        byte[] magic = "CLOTIMG1".getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(magic, 0, img, 0, 8);
        Xxh64.putLe32(img, 8, 1);
        Xxh64.putLe32(img, 12, 1);
        HostCoreRuntime.putLe64(img, 16, img.length);
        Xxh64.putLe32(img, 24, 0);
        int sectCount = mcnt != null ? (HostCoreRuntime.SECT_CONTENT_DEFS + 1) : HostCoreRuntime.CLOT_MIN_SECTIONS;
        Xxh64.putLe32(img, 28, sectCount);
        for (int i = 0; i < 16; i++) {
            int base = HostCoreRuntime.CLOT_HEADER_BYTES + i * 16;
            Xxh64.putLe32(img, base, offGran[i]);
            Xxh64.putLe32(img, base + 4, elems[i]);
            HostCoreRuntime.putLe64(img, base + 8, lens[i]);
        }
        Blake3.Hasher h = new Blake3.Hasher();
        h.update(img, 0, 32);
        h.update(img, HostCoreRuntime.CLOT_HEADER_BYTES, img.length - HostCoreRuntime.CLOT_HEADER_BYTES);
        byte[] digest = h.digest();
        System.arraycopy(digest, 0, img, 32, 32);
        return img;
    }

    private static void pad64(ByteArrayOutputStream out) {
        int rem = out.size() & 63;
        if (rem != 0) {
            byte[] zeros = new byte[64 - rem];
            out.write(zeros, 0, zeros.length);
        }
    }

    /** Emits a minimal valid Java 8 class {@code public class <internalName> { public <init>(); public int <method>(int x) { return x + 10; } }}. */
    private static byte[] buildSampleClassBytes(String internalName, String methodName) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(bos);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(52); // Java 8
        d.writeShort(13); // 12 CP entries (1..12)
        // 1: Utf8 internalName
        d.writeByte(1); d.writeUTF(internalName);
        // 2: Class #1
        d.writeByte(7); d.writeShort(1);
        // 3: Utf8 java/lang/Object
        d.writeByte(1); d.writeUTF("java/lang/Object");
        // 4: Class #3
        d.writeByte(7); d.writeShort(3);
        // 5: Utf8 <init>
        d.writeByte(1); d.writeUTF("<init>");
        // 6: Utf8 ()V
        d.writeByte(1); d.writeUTF("()V");
        // 7: NameAndType #5:#6
        d.writeByte(12); d.writeShort(5); d.writeShort(6);
        // 8: Methodref #4.#7
        d.writeByte(10); d.writeShort(4); d.writeShort(7);
        // 9: Utf8 methodName
        d.writeByte(1); d.writeUTF(methodName);
        // 10: Utf8 (I)I
        d.writeByte(1); d.writeUTF("(I)I");
        // 11: Utf8 Code
        d.writeByte(1); d.writeUTF("Code");
        // 12: Utf8 StackMapTable (unused placeholder)
        d.writeByte(1); d.writeUTF("SourceFile");

        d.writeShort(0x0021); // public super
        d.writeShort(2); // this
        d.writeShort(4); // super
        d.writeShort(0); // interfaces
        d.writeShort(0); // fields
        d.writeShort(2); // methods

        // Method 1: public <init>()V -> aload_0; invokespecial #8; return
        d.writeShort(0x0001); d.writeShort(5); d.writeShort(6); d.writeShort(1);
        d.writeShort(11); d.writeInt(17);
        d.writeShort(1); d.writeShort(1); d.writeInt(5);
        d.writeByte(0x2A); d.writeByte(0xB7); d.writeShort(8); d.writeByte(0xB1);
        d.writeShort(0); d.writeShort(0);

        // Method 2: public int a(int) -> iload_1; bipush 10; iadd; ireturn
        d.writeShort(0x0001); d.writeShort(9); d.writeShort(10); d.writeShort(1);
        d.writeShort(11); d.writeInt(17);
        d.writeShort(2); d.writeShort(2); d.writeInt(5);
        d.writeByte(0x1B); d.writeByte(0x10); d.writeByte(10); d.writeByte(0x60); d.writeByte(0xAC);
        d.writeShort(0); d.writeShort(0);

        d.writeShort(0); // class attributes
        d.flush();
        return bos.toByteArray();
    }

    private static final class ByteArrayClassLoader extends ClassLoader {
        ByteArrayClassLoader(ClassLoader parent) {
            super(parent);
        }
        Class<?> define(String binaryName, byte[] bytes) {
            return defineClass(binaryName, bytes, 0, bytes.length);
        }
    }

    // --- Mock NativeBackend & OffHeapRegion ---

    private static final class HeapRegion implements OffHeapRegion {
        private final long addr;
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

    private static class MockBackend implements NativeBackend {
        interface DispatchCallback {
            int onDispatch(OffHeapRegion frame, long hookBit);
        }

        private long nextAddr = 0x10000000L;
        private final Map<Long, HeapRegion> regions = new LinkedHashMap<Long, HeapRegion>();
        final Map<String, String> configs = Collections.synchronizedMap(new LinkedHashMap<String, String>());
        final List<String> mountedClots = new CopyOnWriteArrayList<String>();
        final AtomicInteger initCalls = new AtomicInteger();
        final AtomicInteger pollControlCalls = new AtomicInteger();
        final AtomicInteger shutdownCalls = new AtomicInteger();
        volatile int initFlagsObserved;
        volatile long initCapsObserved;

        boolean bound = true;
        int abiVer = HostAbi.ABI_VERSION;
        boolean reportSchemaHash = true;
        long schemaHash = HostAbi.ABI_SCHEMA_HASH;
        long hooksMask;
        int nextOutFlags;
        long lastGlLoader;
        DispatchCallback onDispatch;

        @Override public String backendName() { return "mock"; }
        @Override public long hostCapBit() { return HostAbi.HCAP_JNI_8; }
        @Override public boolean bind(String absDllPath) { bound = true; return true; }
        @Override public boolean isBound() { return bound; }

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

        private synchronized HeapRegion findRegion(long addr) {
            return regions.get(Long.valueOf(addr));
        }

        @Override public int abiVersion() { return abiVer; }

        @Override
        public int init(long frameAddr, long glLoaderAddr) {
            initCalls.incrementAndGet();
            this.lastGlLoader = glLoaderAddr;
            HeapRegion frame = findRegion(frameAddr);
            if (frame == null) {
                return -1;
            }
            this.initFlagsObserved = frame.getInt(HostAbi.HF_HOST_FLAGS);
            this.initCapsObserved = frame.getLong(HostAbi.HF_HOST_CAPS_MASK);
            frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, hooksMask);
            return 0;
        }

        @Override public void shutdown() { shutdownCalls.incrementAndGet(); }

        @Override
        public int dispatch(long frameAddr, long hookBit) {
            HeapRegion frame = findRegion(frameAddr);
            if (onDispatch != null && frame != null) {
                return onDispatch.onDispatch(frame, hookBit);
            }
            return nextOutFlags;
        }

        @Override public int pollControl(long frameAddr) { pollControlCalls.incrementAndGet(); return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}

        @Override
        public long mmapClot(long slot, String clotPath) {
            mountedClots.add(clotPath);
            return 4096L;
        }

        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }

        @Override
        public int setConfig(long flags, String key, String val) {
            configs.put(key, val);
            return 0;
        }

        @Override
        public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH) {
                if (!reportSchemaHash) {
                    return -1L;
                }
                if (outAddr != 0L && outCap >= 8L) {
                    HeapRegion dst = findRegion(outAddr);
                    if (dst != null) {
                        dst.putLong(0L, schemaHash);
                    }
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
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private static boolean hasDiagCode(HostDiagRing ring, String code) {
        return findDiag(ring, code) != null;
    }

    private static HostDiagRing.Entry findDiag(HostDiagRing ring, String code) {
        List<HostDiagRing.Entry> entries = ring.snapshot();
        for (int i = 0; i < entries.size(); i++) {
            if (code.equals(entries.get(i).code())) {
                return entries.get(i);
            }
        }
        return null;
    }

    private static void expectThrows(Class<? extends Throwable> expected, String label, ThrowingRunnable r) {
        messageOf(expected, label, r);
    }

    private static String messageOf(Class<? extends Throwable> expected, String label, ThrowingRunnable r) {
        checks++;
        try {
            r.run();
        } catch (Throwable t) {
            if (expected.isInstance(t)) {
                return String.valueOf(t.getMessage());
            }
            throw new AssertionError(label + ": expected " + expected.getName() + ", got " + t, t);
        }
        throw new AssertionError(label + ": expected " + expected.getName() + " but nothing was thrown");
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        checks++;
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkEq(double expected, double actual, String msg) {
        checks++;
        if (Double.compare(expected, actual) != 0) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        checks++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void testAgentPathTraversalAndTransformCacheAbi(Path tmp) {
        // Valid paths (including literal ".." inside a file/dir name, not as a traversal segment).
        Path okAbs = HostCoreAgent.resolveSafePath(tmp.resolve("foo..bar").resolve("marrow.dll").toString(), "marrow.dll");
        check(okAbs.isAbsolute() && okAbs.toString().contains("foo..bar"), "valid path with embedded dots accepted");
        Path okRel = HostCoreAgent.resolveSafePath("dist/marrow.dll", "marrow.dll");
        check(okRel.isAbsolute(), "valid relative path resolved");

        String[] badPaths = new String[] {
            "", "   ", "../secret.dll", "..\\secret.dll", "a/../../etc/passwd", "a\\..\\b", "marrow.dll\0.txt"
        };
        for (int i = 0; i < badPaths.length; i++) {
            final String bp = badPaths[i];
            expectThrows(IllegalArgumentException.class, "reject bad path: " + bp, new ThrowingRunnable() {
                @Override public void run() { HostCoreAgent.resolveSafePath(bp, "marrow.dll"); }
            });
        }
        final String badClot = tmp.resolve("ok.clot").toString() + File.pathSeparator + "../evil.clot";
        expectThrows(IllegalArgumentException.class, "reject clot traversal segment", new ThrowingRunnable() {
            @Override public void run() { HostCoreAgent.validateClotPaths(badClot); }
        });
        expectThrows(IllegalArgumentException.class, "reject parseMcVersion overflow", new ThrowingRunnable() {
            @Override public void run() { HostCoreAgent.parseMcVersion("300000.0.0"); }
        });

        MockBackend backend = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(backend, tmp.resolve("abi-cache-game"), HostAbi.MC_26_1_2, true, false, false);
        try {
            TransformCache cache = rt.openTransformCache(tmp.resolve("abi-cache"), Blake3.hash(new byte[0]));
            checkEq(HostAbi.ABI_SCHEMA_HASH, cache.abiSchemaHash(), "TransformCache folds ABI_SCHEMA_HASH");
        } finally {
            rt.shutdown();
        }
    }

    private static void testWorldIdMapCorruptFilePreservation(Path tmp) throws IOException {
        Path worldDir = tmp.resolve("corrupt-world");
        Path remapDir = worldDir.resolve("data").resolve("marrow");
        Files.createDirectories(remapDir);
        final Path remapFile = remapDir.resolve(WorldIdMap17.REMAP_FILE_NAME);

        // 1. Valid save then corrupt CRC, truncated header, and garbage payloads.
        WorldIdMap17 valid = new WorldIdMap17();
        valid.reconcileBlocks("marrow:alpha");
        valid.writeFile(remapFile);
        byte[] badCrc = Files.readAllBytes(remapFile);
        badCrc[badCrc.length - 1] ^= 0x01;
        byte[][] corruptSamples = new byte[][] {
            badCrc,
            new byte[] { 'M', 'T', 'L', 'V' },
            new byte[] { 0x01, 0x02, 0x03, 0x04, 0x05 }
        };
        for (int i = 0; i < corruptSamples.length; i++) {
            byte[] sample = corruptSamples[i];
            Files.write(remapFile, sample);
            expectThrows(IllegalArgumentException.class, "readFile rejects corrupt sample " + i, new ThrowingRunnable() {
                @Override public void run() throws Exception { WorldIdMap17.readFile(remapFile); }
            });
            check(Arrays.equals(sample, Files.readAllBytes(remapFile)), "readFile did not alter corrupt file " + i);

            expectThrows(IOException.class, "empty writeFile refuses to overwrite corrupt sample " + i, new ThrowingRunnable() {
                @Override public void run() throws Exception { new WorldIdMap17().writeFile(remapFile); }
            });
            check(Arrays.equals(sample, Files.readAllBytes(remapFile)), "empty writeFile preserved corrupt file " + i);
            checkEq(1, remapDir.toFile().list().length, "no leftover temp file after refused write " + i);
        }

        // 2. HostCoreRuntime.onWorldLoad + onWorldSave must not clobber the corrupt file with an empty map.
        Files.write(remapFile, badCrc);
        MockBackend b = new MockBackend();
        HostCoreRuntime rt = new HostCoreRuntime(b, tmp.resolve("g17-corrupt"), HostAbi.MC_1_7_10, true, false, false);
        try {
            rt.init();
            rt.onWorldLoad(worldDir);
            check(hasDiagCode(rt.diagnostics(), "WORLD_ID_MAP_LOAD_FAIL"), "diag WORLD_ID_MAP_LOAD_FAIL");
            rt.onWorldSave(worldDir);
            check(hasDiagCode(rt.diagnostics(), "WORLD_ID_MAP_SAVE_SKIPPED"), "diag WORLD_ID_MAP_SAVE_SKIPPED");
            check(Arrays.equals(badCrc, Files.readAllBytes(remapFile)), "onWorldSave preserved corrupt file");
        } finally {
            rt.shutdown();
        }

        // 3. Valid write over valid file succeeds atomically with zero leftover temp files.
        Path okFile = tmp.resolve("ok-world").resolve("data").resolve("marrow").resolve(WorldIdMap17.REMAP_FILE_NAME);
        valid.writeFile(okFile);
        valid.reconcileBlocks("marrow:alpha", "marrow:beta");
        valid.writeFile(okFile);
        checkEq(1, okFile.getParent().toFile().list().length, "no leftover temp file after atomic replace");
        checkEq(valid.blockId("marrow:beta"), WorldIdMap17.readFile(okFile).blockId("marrow:beta"), "beta persisted");

        // 4. Root path rejected cleanly with IAE.
        final Path root = tmp.toAbsolutePath().getRoot();
        if (root != null) {
            expectThrows(IllegalArgumentException.class, "writeFile rejects root path", new ThrowingRunnable() {
                @Override public void run() throws Exception { valid.writeFile(root); }
            });
        }
    }

    private static void testPlayerInvHighBitMetaIdAndPortListener() {
        checkEq(1008, PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES, "42 * 24 == 1008");
        PlayerInvSync sync = new PlayerInvSync();
        check(sync.registerPlayer(42L), "register player 42");
        int highMeta = 0x80000001;
        check(sync.syncSlot(42L, 41, 0x1122334455667788L, 12, 64, highMeta), "sync carried high-bit meta");
        byte[] snap = new byte[PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES];
        checkEq(1008, sync.encodeInventorySnapshot(42L, snap, 0), "encodeInventorySnapshot 1008 B");
        PlayerInvSync.MirrorStack decoded = PlayerInvSync.decodeStackLe(snap, 41 * PlayerInvSync.PLAYER_SLOT_BYTES);
        checkEq(Integer.toUnsignedLong(highMeta), Integer.toUnsignedLong(decoded.metaId()), "high-bit meta_id preserved");
        checkEq(12, decoded.count(), "count preserved");
        // Negative count and zero itemHash normalize to empty with metaId == 0.
        check(sync.syncSlot(42L, 41, 0x1122334455667788L, -5, 64, highMeta), "negative count clears slot");
        PlayerInvSync.MirrorStack cleared = sync.getCarried(42L);
        check(cleared.isEmpty() && cleared.metaId() == 0 && cleared.count() == 0 && cleared.itemHash() == 0L,
            "negative count normalized to empty");

        PortMirrorContainer.Store store = new PortMirrorContainer.Store();
        final AtomicInteger changes = new AtomicInteger();
        PortMirrorContainer c1 = store.setPort(0, 1, 2, 3, PortMirrorContainer.FACE_UP, 7, new PortMirrorContainer.Slot[] { PortMirrorContainer.Slot.EMPTY });
        store.setChangeListener(new PortMirrorContainer.ChangeListener() {
            @Override public void onSlotChanged(PortMirrorContainer container, int localIdx, PortMirrorContainer.Slot slot) {
                changes.incrementAndGet();
            }
            @Override public void onPortReplaced(PortMirrorContainer container) {
                changes.incrementAndGet();
            }
        });
        PortMirrorContainer c2 = store.setPort(0, 4, 5, 6, PortMirrorContainer.FACE_DOWN, 7, new PortMirrorContainer.Slot[] { PortMirrorContainer.Slot.EMPTY });
        c1.setSlot(0, PortMirrorContainer.Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 99L, 1L, 64L, 0));
        c2.setSlot(0, PortMirrorContainer.Slot.item(0, PortMirrorContainer.PORT_DIR_BOTH, 99L, 1L, 64L, 0));
        checkEq(2, changes.get(), "listener fires for existing and newly created ports");
    }

    private static class NoOpBridgeDispatcher implements MarrowBridge.Dispatcher {
        @Override public int onHook(long hookBit) { return 0; }
        @Override public void onInit(Object mc, int versionTag) {}
        @Override public void onTick(Object mc, int versionTag) {}
        @Override public void onShutdown(Object mc) {}
        @Override public void onResize(Object target, int w, int h) {}
        @Override public void onFrameBegin(Object mc) {}
        @Override public void onFrameEnd(Object mc) {}
        @Override public void onWorldPost(Object target, Object mv, Object proj, int versionTag) {}
        @Override public void onHud(Object target, float partialTick, int versionTag) {}
        @Override public void onServerTick(Object server) {}
        @Override public void onPlayerJoin(Object player) {}
        @Override public void onPlayerLeave(Object player) {}
        @Override public void onNetC2S(Object packet) {}
    }

    private static void testMarrowBridgeAdditiveTrampolines() {
        final long prevMask = MarrowBridge.activeHooksMask;
        final MarrowBridge.Dispatcher prevDispatcher = MarrowBridge.dispatcher;
        final MarrowBridge.ErrorSink prevErrorSink = MarrowBridge.errorSink;
        final boolean prevDisableOldLighting = MarrowBridge.isShaderDisableOldLighting();

        final Object src = new Object();
        final Object victim = new Object();
        final Object level = new Object();
        final Object dmgSrc = new Object();
        final Object handler = new Object();
        final Object pkt = new Object();

        try {
            MarrowBridge.resetErrorsForTest();

            // 1. Canonical hook bit parity with HostAbi.
            checkEq(HostAbi.HOOK_COMBAT_DAMAGE, MarrowBridge.HOOK_COMBAT_DAMAGE_BIT,
                "HOOK_COMBAT_DAMAGE_BIT matches HostAbi");
            checkEq(1L << 34, MarrowBridge.HOOK_COMBAT_DAMAGE_BIT,
                "HOOK_COMBAT_DAMAGE_BIT equals bit 34");
            checkEq(HostAbi.HOOK_COMMAND_EXEC, MarrowBridge.HOOK_COMMAND_EXEC_BIT,
                "HOOK_COMMAND_EXEC_BIT matches HostAbi");
            checkEq(1L << 39, MarrowBridge.HOOK_COMMAND_EXEC_BIT,
                "HOOK_COMMAND_EXEC_BIT equals bit 39");

            // 2. Null-dispatcher fast path with bits set.
            MarrowBridge.dispatcher = null;
            MarrowBridge.activeHooksMask = MarrowBridge.HOOK_COMMAND_EXEC_BIT
                | MarrowBridge.HOOK_COMBAT_DAMAGE_BIT
                | HostAbi.HOOK_NET_C2S
                | HostAbi.HOOK_NET_S2C;
            check(!MarrowBridge.onCommandExecVeto(src, "/ping"), "null dispatcher onCommandExecVeto -> false");
            check(!MarrowBridge.onCombatDamage(victim, dmgSrc, 4.0f), "null dispatcher onCombatDamage -> false");
            check(!MarrowBridge.onCombatDamageServer(victim, level, dmgSrc, 6.0f),
                "null dispatcher onCombatDamageServer -> false");
            MarrowBridge.onCustomPayloadC2sWithHandler(handler, pkt);
            MarrowBridge.onCustomPayloadS2c17(handler, pkt);
            checkEq(0L, MarrowBridge.errorCount(), "null dispatcher trampolines emit zero errors");

            // 3. Mask gating for command-exec (bit 39) and combat-damage (bit 34).
            final AtomicInteger cmdCalls = new AtomicInteger();
            final AtomicInteger dmgCalls = new AtomicInteger();
            final AtomicInteger dmgSrvCalls = new AtomicInteger();
            MarrowBridge.dispatcher = new NoOpBridgeDispatcher() {
                @Override public boolean onCommandExecVeto(Object s, String c) {
                    cmdCalls.incrementAndGet();
                    return true;
                }
                @Override public boolean onCombatDamage(Object v, Object ds, float amt) {
                    dmgCalls.incrementAndGet();
                    return true;
                }
                @Override public boolean onCombatDamageServer(Object v, Object lvl, Object ds, float amt) {
                    dmgSrvCalls.incrementAndGet();
                    return true;
                }
            };
            MarrowBridge.activeHooksMask = 0L;
            check(!MarrowBridge.onCommandExecVeto(src, "/ping"), "mask 0 skips onCommandExecVeto");
            check(!MarrowBridge.onCombatDamage(victim, dmgSrc, 1.0f), "mask 0 skips onCombatDamage");
            check(!MarrowBridge.onCombatDamageServer(victim, level, dmgSrc, 2.0f),
                "mask 0 skips onCombatDamageServer");
            MarrowBridge.activeHooksMask = ~MarrowBridge.HOOK_COMMAND_EXEC_BIT;
            check(!MarrowBridge.onCommandExecVeto(src, "/ping"), "only bit 39 enables onCommandExecVeto");
            MarrowBridge.activeHooksMask = ~MarrowBridge.HOOK_COMBAT_DAMAGE_BIT;
            check(!MarrowBridge.onCombatDamage(victim, dmgSrc, 1.0f), "only bit 34 enables onCombatDamage");
            check(!MarrowBridge.onCombatDamageServer(victim, level, dmgSrc, 2.0f),
                "only bit 34 enables onCombatDamageServer");
            checkEq(0, cmdCalls.get(), "gated onCommandExecVeto never called dispatcher");
            checkEq(0, dmgCalls.get(), "gated onCombatDamage never called dispatcher");
            checkEq(0, dmgSrvCalls.get(), "gated onCombatDamageServer never called dispatcher");

            // 4. Default and veto returns for onCommandExecVeto.
            final AtomicReference<Object> seenCmdSrc = new AtomicReference<Object>();
            final AtomicReference<String> seenCmd = new AtomicReference<String>();
            final AtomicInteger seenCmdTag = new AtomicInteger(-1);
            MarrowBridge.dispatcher = new NoOpBridgeDispatcher() {
                @Override public void onCommandExec(Object s, String c, int tag) {
                    seenCmdSrc.set(s);
                    seenCmd.set(c);
                    seenCmdTag.set(tag);
                }
            };
            MarrowBridge.activeHooksMask = MarrowBridge.HOOK_COMMAND_EXEC_BIT;
            check(!MarrowBridge.onCommandExecVeto(src, "/marrow status"),
                "default onCommandExecVeto returns false");
            check(seenCmdSrc.get() == src, "default onCommandExecVeto forwarded source");
            checkEq("/marrow status", seenCmd.get(), "default onCommandExecVeto forwarded command");
            checkEq(0, seenCmdTag.get(), "default onCommandExecVeto forwarded tag 0");
            MarrowBridge.onCommandExec(src, "/marrow ping", HostAbi.MC_1_21_1);
            checkEq(HostAbi.MC_1_21_1, seenCmdTag.get(), "existing onCommandExec signature preserved");

            seenCmdSrc.set(null);
            seenCmd.set(null);
            MarrowBridge.dispatcher = new NoOpBridgeDispatcher() {
                @Override public boolean onCommandExecVeto(Object s, String c) {
                    seenCmdSrc.set(s);
                    seenCmd.set(c);
                    return true;
                }
            };
            check(MarrowBridge.onCommandExecVeto(src, "/marrow veto"),
                "overridden onCommandExecVeto returns true");
            check(seenCmdSrc.get() == src, "overridden onCommandExecVeto received source");
            checkEq("/marrow veto", seenCmd.get(), "overridden onCommandExecVeto received command");

            // 5. Default delegation and override for onCombatDamage / onCombatDamageServer.
            MarrowBridge.dispatcher = new NoOpBridgeDispatcher();
            MarrowBridge.activeHooksMask = MarrowBridge.HOOK_COMBAT_DAMAGE_BIT;
            check(!MarrowBridge.onCombatDamage(victim, dmgSrc, 2.0f), "default onCombatDamage returns false");
            check(!MarrowBridge.onCombatDamageServer(victim, level, dmgSrc, 3.0f),
                "default onCombatDamageServer returns false");

            final AtomicReference<Object> seenVictim = new AtomicReference<Object>();
            final AtomicReference<Object> seenLevel = new AtomicReference<Object>();
            final AtomicReference<Object> seenDmgSrc = new AtomicReference<Object>();
            final float[] seenAmt = new float[1];
            MarrowBridge.dispatcher = new NoOpBridgeDispatcher() {
                @Override public boolean onCombatDamage(Object v, Object ds, float amt) {
                    seenVictim.set(v);
                    seenDmgSrc.set(ds);
                    seenAmt[0] = amt;
                    return true;
                }
            };
            check(MarrowBridge.onCombatDamage(victim, dmgSrc, 3.5f), "onCombatDamage returns true");
            check(seenVictim.get() == victim && seenDmgSrc.get() == dmgSrc, "onCombatDamage forwarded args");
            checkEq(3.5d, seenAmt[0], "onCombatDamage forwarded amount");
            seenVictim.set(null);
            seenDmgSrc.set(null);
            seenAmt[0] = 0.0f;
            check(MarrowBridge.onCombatDamageServer(victim, level, dmgSrc, 7.25f),
                "default onCombatDamageServer delegates to onCombatDamage");
            check(seenVictim.get() == victim && seenDmgSrc.get() == dmgSrc,
                "default onCombatDamageServer forwarded victim and source");
            checkEq(7.25d, seenAmt[0], "default onCombatDamageServer forwarded amount");

            seenVictim.set(null);
            seenLevel.set(null);
            seenDmgSrc.set(null);
            seenAmt[0] = 0.0f;
            MarrowBridge.dispatcher = new NoOpBridgeDispatcher() {
                @Override public boolean onCombatDamageServer(Object v, Object lvl, Object ds, float amt) {
                    seenVictim.set(v);
                    seenLevel.set(lvl);
                    seenDmgSrc.set(ds);
                    seenAmt[0] = amt;
                    return true;
                }
            };
            check(!MarrowBridge.onCombatDamage(victim, dmgSrc, 1.5f),
                "onCombatDamage stays false when only server overload overridden");
            check(MarrowBridge.onCombatDamageServer(victim, level, dmgSrc, 9.0f),
                "overridden onCombatDamageServer returns true");
            check(seenVictim.get() == victim && seenLevel.get() == level && seenDmgSrc.get() == dmgSrc,
                "overridden onCombatDamageServer forwarded all refs");
            checkEq(9.0d, seenAmt[0], "overridden onCombatDamageServer forwarded amount");

            // 6. Custom payload forwarding (1.7.10 C17 handler-preserving and S3F client payload).
            final AtomicInteger legacyNetCalls = new AtomicInteger();
            final AtomicReference<Object> seenNetPkt = new AtomicReference<Object>();
            final AtomicReference<Object> seenC2sHandler = new AtomicReference<Object>();
            final AtomicReference<Object> seenC2sPkt = new AtomicReference<Object>();
            final AtomicReference<Object> seenS2cHandler = new AtomicReference<Object>();
            final AtomicReference<Object> seenS2cPkt = new AtomicReference<Object>();
            MarrowBridge.activeHooksMask = 0L;
            MarrowBridge.dispatcher = new NoOpBridgeDispatcher() {
                @Override public void onNetC2S(Object packet) {
                    legacyNetCalls.incrementAndGet();
                    seenNetPkt.set(packet);
                }
            };
            MarrowBridge.onCustomPayloadC2sWithHandler(handler, pkt);
            checkEq(1, legacyNetCalls.get(), "default onCustomPayloadC2sWithHandler forwards to onNetC2S");
            check(seenNetPkt.get() == pkt, "default onCustomPayloadC2sWithHandler forwards exact packet");
            MarrowBridge.onCustomPayloadS2c17(handler, pkt);
            checkEq(0L, MarrowBridge.errorCount(), "default onCustomPayloadS2c17 is a clean no-op");

            legacyNetCalls.set(0);
            MarrowBridge.dispatcher = new NoOpBridgeDispatcher() {
                @Override public void onNetC2S(Object packet) {
                    legacyNetCalls.incrementAndGet();
                }
                @Override public void onCustomPayloadC2sWithHandler(Object h, Object p) {
                    seenC2sHandler.set(h);
                    seenC2sPkt.set(p);
                }
                @Override public void onCustomPayloadS2c17(Object h, Object p) {
                    seenS2cHandler.set(h);
                    seenS2cPkt.set(p);
                }
            };
            MarrowBridge.onCustomPayloadC2sWithHandler(handler, pkt);
            MarrowBridge.onCustomPayloadS2c17(handler, pkt);
            checkEq(0, legacyNetCalls.get(), "overridden onCustomPayloadC2sWithHandler skips 1-arg onNetC2S");
            check(seenC2sHandler.get() == handler && seenC2sPkt.get() == pkt,
                "overridden onCustomPayloadC2sWithHandler forwarded handler and packet");
            check(seenS2cHandler.get() == handler && seenS2cPkt.get() == pkt,
                "overridden onCustomPayloadS2c17 forwarded handler and packet");

            // 7. Non-fatal error routing plus VirtualMachineError and ThreadDeath propagation.
            final List<String> errHooks = new ArrayList<String>();
            final Throwable[] toThrow = new Throwable[1];
            MarrowBridge.errorSink = new MarrowBridge.ErrorSink() {
                @Override public void onHookError(String hook, Throwable error) {
                    errHooks.add(hook);
                }
            };
            MarrowBridge.activeHooksMask = MarrowBridge.HOOK_COMMAND_EXEC_BIT
                | MarrowBridge.HOOK_COMBAT_DAMAGE_BIT;
            MarrowBridge.dispatcher = new NoOpBridgeDispatcher() {
                private void failNow() {
                    Throwable t = toThrow[0];
                    if (t instanceof RuntimeException) {
                        throw (RuntimeException) t;
                    }
                    throw (Error) t;
                }
                @Override public boolean onCommandExecVeto(Object s, String c) { failNow(); return true; }
                @Override public boolean onCombatDamage(Object v, Object ds, float amt) { failNow(); return true; }
                @Override public boolean onCombatDamageServer(Object v, Object lvl, Object ds, float amt) {
                    failNow();
                    return true;
                }
                @Override public void onCustomPayloadC2sWithHandler(Object h, Object p) { failNow(); }
                @Override public void onCustomPayloadS2c17(Object h, Object p) { failNow(); }
            };

            final RuntimeException boomRt = new IllegalStateException("synthetic-hook-failure");
            toThrow[0] = boomRt;
            check(!MarrowBridge.onCommandExecVeto(src, "/boom"), "onCommandExecVeto returns false on error");
            check(!MarrowBridge.onCombatDamage(victim, dmgSrc, 1.0f), "onCombatDamage returns false on error");
            check(!MarrowBridge.onCombatDamageServer(victim, level, dmgSrc, 1.0f),
                "onCombatDamageServer returns false on error");
            MarrowBridge.onCustomPayloadC2sWithHandler(handler, pkt);
            MarrowBridge.onCustomPayloadS2c17(handler, pkt);
            checkEq(5L, MarrowBridge.errorCount(), "5 non-fatal errors counted");
            checkEq(Arrays.asList(
                "onCommandExecVeto",
                "onCombatDamage",
                "onCombatDamageServer",
                "onCustomPayloadC2sWithHandler",
                "onCustomPayloadS2c17"
            ), errHooks, "all 5 hook names routed to errorSink");
            check(MarrowBridge.lastError() == boomRt, "lastError captured latest RuntimeException");

            final Throwable[] fatalErrors = new Throwable[] {
                new InternalError("synthetic-vme"),
                new ThreadDeath()
            };
            for (int f = 0; f < fatalErrors.length; f++) {
                final Throwable fatal = fatalErrors[f];
                toThrow[0] = fatal;
                for (int i = 0; i < 5; i++) {
                    Throwable caught = null;
                    try {
                        switch (i) {
                            case 0: MarrowBridge.onCommandExecVeto(src, "/fatal"); break;
                            case 1: MarrowBridge.onCombatDamage(victim, dmgSrc, 1.0f); break;
                            case 2: MarrowBridge.onCombatDamageServer(victim, level, dmgSrc, 1.0f); break;
                            case 3: MarrowBridge.onCustomPayloadC2sWithHandler(handler, pkt); break;
                            default: MarrowBridge.onCustomPayloadS2c17(handler, pkt); break;
                        }
                    } catch (Throwable t) {
                        caught = t;
                    }
                    check(caught == fatal,
                        "trampoline " + i + " rethrew exact " + fatal.getClass().getSimpleName());
                }
            }
            checkEq(15L, MarrowBridge.errorCount(), "fatal errors reported to errorSink before rethrow");

            // 8. oldLighting bypass fast-path flag toggle and reset.
            check(!prevDisableOldLighting, "shaderDisableOldLighting defaults to false");
            MarrowBridge.setShaderDisableOldLighting(true);
            check(MarrowBridge.isShaderDisableOldLighting(), "shaderDisableOldLighting toggled true");
            MarrowBridge.setShaderDisableOldLighting(false);
            check(!MarrowBridge.isShaderDisableOldLighting(), "shaderDisableOldLighting toggled false");
            MarrowBridge.setShaderDisableOldLighting(true);
        } finally {
            MarrowBridge.activeHooksMask = prevMask;
            MarrowBridge.dispatcher = prevDispatcher;
            MarrowBridge.errorSink = prevErrorSink;
            MarrowBridge.setShaderDisableOldLighting(prevDisableOldLighting);
            MarrowBridge.resetErrorsForTest();
        }
        check(!MarrowBridge.isShaderDisableOldLighting(),
            "shaderDisableOldLighting restored to false in finally");
    }

    private static final String[] MC_1710_VERIFY_LIBS = {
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

    private static void testMc17AndMc26CommandCombatPayloadHooks() throws Exception {
        // 1. Mc17PatchPlan hook contracts, auxHooks() isolation, and executable bytecode semantics.
        final String synthInternal = "com/marrow/hostcore/SynthMc17HookTarget";
        final String synthBinary = synthInternal.replace('/', '.');
        String[][] baseClasses = new String[][] {
            { Mc17PatchPlan.MC_COMMAND_HANDLER, synthInternal },
            { Mc17PatchPlan.MC_ENTITY_LIVING_BASE, synthInternal },
            { Mc17PatchPlan.MC_NET_HANDLER_PLAY_SERVER, synthInternal }
        };
        String[][] baseMethods = new String[][] {
            {
                Mc17PatchPlan.MC_COMMAND_HANDLER, "executeCommand",
                "(Lnet/minecraft/command/ICommandSender;Ljava/lang/String;)I",
                "execCmd", "(Ljava/lang/Object;Ljava/lang/String;)I"
            },
            {
                Mc17PatchPlan.MC_ENTITY_LIVING_BASE, "attackEntityFrom",
                "(Lnet/minecraft/util/DamageSource;F)Z",
                "hurt17", "(Ljava/lang/Object;F)Z"
            },
            {
                Mc17PatchPlan.MC_NET_HANDLER_PLAY_SERVER, "processVanilla250Packet",
                "(Lnet/minecraft/network/play/client/C17PacketCustomPayload;)V",
                "recvC2s", "(Ljava/lang/Object;)V"
            }
        };
        SymbolTable baseSym17 = SymbolTable.parse(buildMvmap(HostAbi.MC_1_7_10, baseClasses, baseMethods));
        HostDiagRing diag17 = new HostDiagRing();
        Mc17PatchPlan basePlan17 = Mc17PatchPlan.resolve(baseSym17, false, false, diag17);
        check(!basePlan17.resolvedClasses().containsKey(Mc17PatchPlan.MC_ENTITY_LIVING_BASE),
            "Mc17PatchPlan keeps EntityLivingBase outside tracked resolvedClasses()");
        check(!basePlan17.resolvedClasses().containsKey(Mc17PatchPlan.MC_NET_HANDLER_PLAY_CLIENT),
            "Mc17PatchPlan keeps NetHandlerPlayClient outside tracked resolvedClasses()");
        checkEq(1, basePlan17.auxHooks().size(), "client Mc17PatchPlan exposes 1 auxHooks() entry");
        check(!basePlan17.auxHooks().get(0).isResolved(),
            "S3F aux hook stays unresolved when NetHandlerPlayClient is absent");
        check(hasDiagCode(diag17, "MC17_HOOK_AUX_UNMAPPED"),
            "unresolved S3F aux hook records MC17_HOOK_AUX_UNMAPPED diagnostic");
        for (Mc17PatchPlan.HookSpec u : basePlan17.optionalUnresolved()) {
            check(!"net.handleCustomPayload".equals(u.id),
                "S3F aux hook does not enter optionalUnresolved()");
        }
        Mc17PatchPlan serverBasePlan17 = Mc17PatchPlan.resolve(baseSym17, false, true, new HostDiagRing());
        checkEq(0, serverBasePlan17.auxHooks().size(),
            "dedicated-server Mc17PatchPlan omits client-only auxHooks()");

        Mc17PatchPlan.HookSpec cmdSpec17 = findMc17Spec(basePlan17.allSpecs(), "cmd.executeCommand");
        check(cmdSpec17 != null && cmdSpec17.isResolved() && !cmdSpec17.clientOnly && !cmdSpec17.optional,
            "cmd.executeCommand resolved as required shared hook");
        MethodHook cmdHook17 = cmdSpec17.methodHook;
        check(cmdHook17.point == Point.HEAD_VETO && cmdHook17.vetoReturnTrue && !cmdHook17.invertVeto,
            "cmd.executeCommand is HEAD_VETO with returnTrueOnVeto=true");
        checkEq(Mc17PatchPlan.BRIDGE_CLASS, cmdHook17.targetOwner, "cmd.executeCommand targets MarrowBridge");
        checkEq("onCommandExecVeto", cmdHook17.targetName, "cmd.executeCommand calls onCommandExecVeto");
        checkEq("(Ljava/lang/Object;Ljava/lang/String;)Z", cmdHook17.targetDesc,
            "cmd.executeCommand descriptor matches onCommandExecVeto");
        checkEq(2, cmdHook17.args.length, "cmd.executeCommand passes 2 args");
        check(cmdHook17.args[0] == Arg.ALOAD_1 && cmdHook17.args[1] == Arg.ALOAD_2,
            "cmd.executeCommand passes ALOAD_1, ALOAD_2");

        Mc17PatchPlan.HookSpec dmgSpec17 = findMc17Spec(basePlan17.allSpecs(), "entity.living.attackEntityFrom");
        check(dmgSpec17 != null && dmgSpec17.isResolved() && !dmgSpec17.clientOnly && !dmgSpec17.optional,
            "entity.living.attackEntityFrom resolved as required shared hook");
        MethodHook dmgHook17 = dmgSpec17.methodHook;
        check(dmgHook17.point == Point.HEAD_VETO && !dmgHook17.vetoReturnTrue && !dmgHook17.invertVeto,
            "entity.living.attackEntityFrom is HEAD_VETO returning false on veto");
        checkEq(Mc17PatchPlan.BRIDGE_CLASS, dmgHook17.targetOwner, "attackEntityFrom targets MarrowBridge");
        checkEq("onCombatDamage", dmgHook17.targetName, "attackEntityFrom calls onCombatDamage");
        checkEq("(Ljava/lang/Object;Ljava/lang/Object;F)Z", dmgHook17.targetDesc,
            "attackEntityFrom descriptor matches onCombatDamage");
        checkEq(3, dmgHook17.args.length, "attackEntityFrom passes 3 args");
        check(dmgHook17.args[0] == Arg.ALOAD_0
                && dmgHook17.args[1] == Arg.ALOAD_1
                && dmgHook17.args[2] == Arg.FLOAD_2,
            "attackEntityFrom passes ALOAD_0, ALOAD_1, FLOAD_2");

        Mc17PatchPlan.HookSpec c2sSpec17 = findMc17Spec(basePlan17.allSpecs(), "net.processVanilla250Packet");
        check(c2sSpec17 != null && c2sSpec17.isResolved() && !c2sSpec17.clientOnly && c2sSpec17.optional,
            "net.processVanilla250Packet resolved as optional shared hook");
        MethodHook c2sHook17 = c2sSpec17.methodHook;
        check(c2sHook17.point == Point.HEAD, "net.processVanilla250Packet is HEAD");
        checkEq(Mc17PatchPlan.BRIDGE_CLASS, c2sHook17.targetOwner, "processVanilla250Packet targets MarrowBridge");
        checkEq("onCustomPayloadC2sWithHandler", c2sHook17.targetName,
            "processVanilla250Packet calls onCustomPayloadC2sWithHandler");
        checkEq("(Ljava/lang/Object;Ljava/lang/Object;)V", c2sHook17.targetDesc,
            "processVanilla250Packet descriptor matches onCustomPayloadC2sWithHandler");
        checkEq(2, c2sHook17.args.length, "processVanilla250Packet passes 2 args");
        check(c2sHook17.args[0] == Arg.ALOAD_0 && c2sHook17.args[1] == Arg.ALOAD_1,
            "processVanilla250Packet passes ALOAD_0, ALOAD_1");

        // Extended 1.7.10 MVMAP with NetHandlerPlayClient.handleCustomPayload activates auxHooks().
        String[][] extClasses = new String[][] {
            { Mc17PatchPlan.MC_COMMAND_HANDLER, synthInternal },
            { Mc17PatchPlan.MC_ENTITY_LIVING_BASE, synthInternal },
            { Mc17PatchPlan.MC_NET_HANDLER_PLAY_SERVER, synthInternal },
            { Mc17PatchPlan.MC_NET_HANDLER_PLAY_CLIENT, synthInternal }
        };
        String[][] extMethods = new String[][] {
            baseMethods[0],
            baseMethods[1],
            baseMethods[2],
            {
                Mc17PatchPlan.MC_NET_HANDLER_PLAY_CLIENT, "handleCustomPayload",
                "(Lnet/minecraft/network/play/server/S3FPacketCustomPayload;)V",
                "recvS2c", "(Ljava/lang/Object;)V"
            }
        };
        SymbolTable extSym17 = SymbolTable.parse(buildMvmap(HostAbi.MC_1_7_10, extClasses, extMethods));
        Mc17PatchPlan extPlan17 = Mc17PatchPlan.resolve(extSym17, false, false, new HostDiagRing());
        checkEq(basePlan17.allSpecs().size(), extPlan17.allSpecs().size(),
            "resolved aux hook does not alter allSpecs() size");
        checkEq(basePlan17.totalResolvedHooks() + 1, extPlan17.totalResolvedHooks(),
            "resolved aux hook increments totalResolvedHooks() by 1");
        Mc17PatchPlan.HookSpec s3fSpec = extPlan17.auxHooks().get(0);
        check(s3fSpec.isResolved() && "net.handleCustomPayload".equals(s3fSpec.id),
            "S3F aux hook resolves when NetHandlerPlayClient is mapped");
        check(s3fSpec.methodHook.point == Point.HEAD
                && "onCustomPayloadS2c17".equals(s3fSpec.methodHook.targetName)
                && "(Ljava/lang/Object;Ljava/lang/Object;)V".equals(s3fSpec.methodHook.targetDesc)
                && s3fSpec.methodHook.args.length == 2
                && s3fSpec.methodHook.args[0] == Arg.ALOAD_0
                && s3fSpec.methodHook.args[1] == Arg.ALOAD_1,
            "S3F aux hook targets MarrowBridge.onCustomPayloadS2c17(ALOAD_0, ALOAD_1)");

        // Execute patched synthetic 1.7.10 class to confirm veto return values and handler forwarding.
        byte[] rawSynth17 = buildSynthMc17HookTarget(synthInternal);
        byte[] patchedSynth17 = extPlan17.patchClass(synthInternal, rawSynth17);
        check(patchedSynth17 != null && patchedSynth17.length > rawSynth17.length,
            "patched synthetic 1.7.10 hook target class");
        final long prevMask = MarrowBridge.activeHooksMask;
        final MarrowBridge.Dispatcher prevDispatcher = MarrowBridge.dispatcher;
        try {
            final AtomicBoolean vetoCmd = new AtomicBoolean(false);
            final AtomicBoolean vetoDmg = new AtomicBoolean(false);
            final AtomicReference<Object> seenCmdSrc = new AtomicReference<Object>();
            final AtomicReference<String> seenCmd = new AtomicReference<String>();
            final AtomicReference<Object> seenVictim = new AtomicReference<Object>();
            final AtomicReference<Object> seenDmgSrc = new AtomicReference<Object>();
            final float[] seenAmt = new float[1];
            final AtomicReference<Object> seenC2sHandler = new AtomicReference<Object>();
            final AtomicReference<Object> seenC2sPkt = new AtomicReference<Object>();
            final AtomicReference<Object> seenS2cHandler = new AtomicReference<Object>();
            final AtomicReference<Object> seenS2cPkt = new AtomicReference<Object>();
            MarrowBridge.activeHooksMask = MarrowBridge.HOOK_COMMAND_EXEC_BIT | MarrowBridge.HOOK_COMBAT_DAMAGE_BIT;
            MarrowBridge.dispatcher = new NoOpBridgeDispatcher() {
                @Override
                public boolean onCommandExecVeto(Object source, String command) {
                    seenCmdSrc.set(source);
                    seenCmd.set(command);
                    return vetoCmd.get();
                }

                @Override
                public boolean onCombatDamage(Object victim, Object damageSource, float amount) {
                    seenVictim.set(victim);
                    seenDmgSrc.set(damageSource);
                    seenAmt[0] = amount;
                    return vetoDmg.get();
                }

                @Override
                public void onCustomPayloadC2sWithHandler(Object handler, Object packet) {
                    seenC2sHandler.set(handler);
                    seenC2sPkt.set(packet);
                }

                @Override
                public void onCustomPayloadS2c17(Object handler, Object packet) {
                    seenS2cHandler.set(handler);
                    seenS2cPkt.set(packet);
                }
            };
            Class<?> synthCls = defineOneClass(synthBinary, patchedSynth17);
            Object inst = synthCls.getConstructor().newInstance();
            Method mExec = synthCls.getMethod("execCmd", Object.class, String.class);
            Method mHurt = synthCls.getMethod("hurt17", Object.class, float.class);
            Method mC2s = synthCls.getMethod("recvC2s", Object.class);
            Method mS2c = synthCls.getMethod("recvS2c", Object.class);

            Object sender = new Object();
            Object dmgSrc = new Object();
            Object pktC2s = new Object();
            Object pktS2c = new Object();

            checkEq(42, ((Integer) mExec.invoke(inst, sender, "/vanilla")).intValue(),
                "unvetoed executeCommand falls through to body (42)");
            check(seenCmdSrc.get() == sender && "/vanilla".equals(seenCmd.get()),
                "executeCommand forwarded sender and command");
            vetoCmd.set(true);
            checkEq(1, ((Integer) mExec.invoke(inst, sender, "/modcmd")).intValue(),
                "vetoed executeCommand returns 1 (iconst_1; ireturn)");

            check(Boolean.TRUE.equals(mHurt.invoke(inst, dmgSrc, Float.valueOf(6.5f))),
                "unvetoed attackEntityFrom falls through to body (true)");
            check(seenVictim.get() == inst && seenDmgSrc.get() == dmgSrc,
                "attackEntityFrom forwarded victim and damageSource");
            checkEq(6.5d, seenAmt[0], "attackEntityFrom forwarded float amount");
            vetoDmg.set(true);
            check(Boolean.FALSE.equals(mHurt.invoke(inst, dmgSrc, Float.valueOf(6.5f))),
                "vetoed attackEntityFrom returns false");

            mC2s.invoke(inst, pktC2s);
            check(seenC2sHandler.get() == inst && seenC2sPkt.get() == pktC2s,
                "processVanilla250Packet forwarded handler (this) and packet");
            mS2c.invoke(inst, pktS2c);
            check(seenS2cHandler.get() == inst && seenS2cPkt.get() == pktS2c,
                "handleCustomPayload aux hook forwarded handler (this) and packet");
        } finally {
            MarrowBridge.activeHooksMask = prevMask;
            MarrowBridge.dispatcher = prevDispatcher;
        }

        // 2. Mc26PatchPlan command-veto and combat-damage hook contracts (outside ALL_SPECS).
        checkEq(54, Mc26PatchPlan.allSpecs().size(), "Mc26PatchPlan ALL_SPECS count stays 54");
        MethodHook legacyCmd26 = Mc26PatchPlan.commandsHook();
        check(legacyCmd26.point == Point.HEAD
                && "performPrefixedCommand".equals(legacyCmd26.methodName)
                && "onCommandExec".equals(legacyCmd26.targetName),
            "Mc26PatchPlan.commandsHook() preserves legacy performPrefixedCommand descriptor");

        MethodHook cmdVeto26 = Mc26PatchPlan.commandVetoHook();
        check(cmdVeto26.point == Point.HEAD_VETO && !cmdVeto26.vetoReturnTrue && !cmdVeto26.invertVeto,
            "Mc26PatchPlan.commandVetoHook() is HEAD_VETO");
        checkEq("performCommand", cmdVeto26.methodName, "commandVetoHook targets performCommand");
        checkEq(Mc26PatchPlan.DESC_PERFORM_COMMAND, cmdVeto26.methodDesc, "commandVetoHook descriptor");
        checkEq(Mc26PatchPlan.BRIDGE_OWNER, cmdVeto26.targetOwner, "commandVetoHook targets MarrowBridge");
        checkEq("onCommandExecVeto", cmdVeto26.targetName, "commandVetoHook calls onCommandExecVeto");
        checkEq("(Ljava/lang/Object;Ljava/lang/String;)Z", cmdVeto26.targetDesc, "commandVetoHook targetDesc");
        check(cmdVeto26.args.length == 2
                && cmdVeto26.args[0] == Arg.ALOAD_1
                && cmdVeto26.args[1] == Arg.ALOAD_2,
            "commandVetoHook passes ALOAD_1, ALOAD_2");

        MethodHook dmg26 = Mc26PatchPlan.combatDamageHook();
        check(dmg26.point == Point.HEAD_VETO && !dmg26.vetoReturnTrue && !dmg26.invertVeto,
            "Mc26PatchPlan.combatDamageHook() is HEAD_VETO returning false on veto");
        checkEq("hurtServer", dmg26.methodName, "combatDamageHook targets hurtServer");
        checkEq(Mc26PatchPlan.DESC_HURT_SERVER, dmg26.methodDesc, "combatDamageHook descriptor");
        checkEq(Mc26PatchPlan.BRIDGE_OWNER, dmg26.targetOwner, "combatDamageHook targets MarrowBridge");
        checkEq("onCombatDamageServer", dmg26.targetName, "combatDamageHook calls onCombatDamageServer");
        checkEq("(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;F)Z", dmg26.targetDesc,
            "combatDamageHook targetDesc");
        check(dmg26.args.length == 4
                && dmg26.args[0] == Arg.ALOAD_0
                && dmg26.args[1] == Arg.ALOAD_1
                && dmg26.args[2] == Arg.ALOAD_2
                && dmg26.args[3] == Arg.FLOAD_3,
            "combatDamageHook passes ALOAD_0, ALOAD_1, ALOAD_2, FLOAD_3");

        List<MethodHook> combo26 = Mc26PatchPlan.combatAndCommandHooks();
        checkEq(2, combo26.size(), "combatAndCommandHooks() returns 2 hooks");
        check(Mc26PatchPlan.isCombatOrCommandHook(cmdVeto26), "isCombatOrCommandHook matches commandVetoHook");
        check(Mc26PatchPlan.isCombatOrCommandHook(dmg26), "isCombatOrCommandHook matches combatDamageHook");
        check(!Mc26PatchPlan.isCombatOrCommandHook(null), "isCombatOrCommandHook rejects null");
        check(!Mc26PatchPlan.isCombatOrCommandHook(legacyCmd26), "isCombatOrCommandHook rejects legacy HEAD hook");

        boolean[] bools = new boolean[] { false, true };
        for (int di = 0; di < bools.length; di++) {
            for (int hi = 0; hi < bools.length; hi++) {
                for (int bi = 0; bi < bools.length; bi++) {
                    List<MethodHook> hs = Mc26PatchPlan.hooksFor(
                        Mc26PatchPlan.CLS_COMMANDS, bools[di], bools[hi], bools[bi]);
                    checkEq(1, hs.size(),
                        "Commands has 1 active hook (no performPrefixedCommand double-fire)");
                    check(hs.get(0) == cmdVeto26,
                        "Commands active hook is commandVetoHook in all modes");
                }
            }
        }
        check(Mc26PatchPlan.isTargetClass(Mc26PatchPlan.CLS_COMMANDS, false)
                && Mc26PatchPlan.isTargetClass(Mc26PatchPlan.CLS_COMMANDS, true),
            "Commands targeted in both client and dedicated-server modes");

        // 3. Real PrismLauncher JAR patching + JDK 24+ ClassFile.of().verify() (0 VerifyErrors).
        Path prism = discoverPrismLauncherRoot();
        if (prism == null || !Files.isDirectory(prism)) {
            System.out.println("[HostCoreIntegrationTest] note: PrismLauncher dir not found; skipping real-JAR hook verify");
            return;
        }
        Path libsDir = prism.resolve("libraries");
        Path jar17 = libsDir.resolve("com/mojang/minecraft/1.7.10/minecraft-1.7.10-client.jar");
        if (Files.isRegularFile(jar17)) {
            SymbolTable real17 = loadBuiltin17SymbolTable();
            if (real17 != null) {
                Mc17PatchPlan plan17 = Mc17PatchPlan.resolve(real17, false, false, new HostDiagRing());
                plan17.assertRequiredResolved();
                checkEq(16, plan17.resolvedClasses().size(),
                    "real 1.7.10 plan keeps exactly 16 tracked classes");

                String[] mojangTargets = new String[] {
                    Mc17PatchPlan.MC_COMMAND_HANDLER,
                    Mc17PatchPlan.MC_NET_HANDLER_PLAY_SERVER,
                    Mc17PatchPlan.MC_ENTITY_LIVING_BASE
                };
                String[] expectedRefs = new String[] {
                    Mc17PatchPlan.BRIDGE_CLASS + ".onCommandExecVeto(Ljava/lang/Object;Ljava/lang/String;)Z",
                    Mc17PatchPlan.BRIDGE_CLASS + ".onCustomPayloadC2sWithHandler(Ljava/lang/Object;Ljava/lang/Object;)V",
                    Mc17PatchPlan.BRIDGE_CLASS + ".onCombatDamage(Ljava/lang/Object;Ljava/lang/Object;F)Z"
                };

                List<URL> urls17 = new ArrayList<URL>();
                urls17.add(jar17.toUri().toURL());
                if (Files.isDirectory(libsDir)) {
                    for (int i = 0; i < MC_1710_VERIFY_LIBS.length; i++) {
                        Path dep = libsDir.resolve(MC_1710_VERIFY_LIBS[i]);
                        if (Files.isRegularFile(dep)) {
                            urls17.add(dep.toUri().toURL());
                        }
                    }
                }
                try (JarFile jf17 = new JarFile(jar17.toFile());
                     URLClassLoader ucl17 = new URLClassLoader(
                         urls17.toArray(new URL[0]), HostCoreIntegrationTest.class.getClassLoader())) {
                    ClassFileVerifier ver17 = ClassFileVerifier.create(ucl17, false);
                    for (int i = 0; i < mojangTargets.length; i++) {
                        String mojang = mojangTargets[i];
                        String runtime = real17.findClass(mojang);
                        check(runtime != null && !runtime.isEmpty(), "real 1.7.10 maps " + mojang);
                        byte[] orig = readJarEntryBytes(jf17, runtime + ".class");
                        check(orig != null, "real 1.7.10 JAR contains " + mojang);
                        byte[] patched = plan17.patchClass(runtime, orig);
                        check(patched != null && patched.length > orig.length,
                            "real 1.7.10 patched " + mojang);
                        Set<String> refs = readMethodRefs(patched);
                        check(refs.contains(expectedRefs[i]),
                            "real 1.7.10 " + mojang + " references " + expectedRefs[i]);
                        if (ver17 != null) {
                            List<VerifyError> errs = ver17.verify(patched);
                            check(errs.isEmpty(),
                                "ClassFile.verify(1.7.10 " + mojang + ") 0 errors" + formatFirstVerifyError(errs));
                        }
                    }
                }
            }
        }

        Path jar26 = libsDir.resolve("com/mojang/minecraft/26.1.2/minecraft-26.1.2-client.jar");
        if (Files.isRegularFile(jar26)) {
            List<URL> urls26 = new ArrayList<URL>();
            urls26.add(jar26.toUri().toURL());
            if (Files.isDirectory(libsDir)) {
                final List<Path> extra = new ArrayList<Path>();
                try (Stream<Path> walk = Files.walk(libsDir)) {
                    walk.forEach(new java.util.function.Consumer<Path>() {
                        @Override
                        public void accept(Path p) {
                            if (!Files.isRegularFile(p)) {
                                return;
                            }
                            String rel = libsDir.relativize(p).toString().replace('\\', '/');
                            if (rel.endsWith(".jar")
                                && !rel.contains("-natives-")
                                && !rel.startsWith("com/mojang/minecraft/")
                                && !rel.startsWith("net/minecraftforge/")
                                && !rel.startsWith("net/fabricmc/")
                                && !rel.startsWith("org/lwjgl/lwjgl/")) {
                                extra.add(p);
                            }
                        }
                    });
                }
                Collections.sort(extra, Collections.reverseOrder());
                for (int i = 0; i < extra.size(); i++) {
                    urls26.add(extra.get(i).toUri().toURL());
                }
            }
            try (JarFile jf26 = new JarFile(jar26.toFile());
                 URLClassLoader ucl26 = new URLClassLoader(
                     urls26.toArray(new URL[0]), HostCoreIntegrationTest.class.getClassLoader())) {
                ClassFileVerifier ver26 = ClassFileVerifier.create(ucl26, true);

                byte[] cmdOrig = readJarEntryBytes(jf26, Mc26PatchPlan.CLS_COMMANDS + ".class");
                check(cmdOrig != null, "real 26.1.2 JAR contains Commands");
                byte[] cmdPatched = Mc26PatchPlan.patchClass(Mc26PatchPlan.CLS_COMMANDS, cmdOrig, false, false, false);
                byte[] cmdBridge = Mc26PatchPlan.patchClass(Mc26PatchPlan.CLS_COMMANDS, cmdOrig, true, false, true);
                check(cmdPatched != null && cmdBridge != null, "real 26.1.2 Commands patched in direct and bridge modes");
                String cmdRef = Mc26PatchPlan.BRIDGE_OWNER + ".onCommandExecVeto(Ljava/lang/Object;Ljava/lang/String;)Z";
                check(readMethodRefs(cmdPatched).contains(cmdRef), "26.1.2 Commands direct references onCommandExecVeto");
                check(readMethodRefs(cmdBridge).contains(cmdRef), "26.1.2 Commands bridge references onCommandExecVeto");
                if (ver26 != null) {
                    List<VerifyError> errs = ver26.verify(cmdPatched);
                    check(errs.isEmpty(), "ClassFile.verify(26.1.2 Commands) 0 errors" + formatFirstVerifyError(errs));
                    List<VerifyError> bErrs = ver26.verify(cmdBridge);
                    check(bErrs.isEmpty(), "ClassFile.verify(26.1.2 Commands bridge) 0 errors" + formatFirstVerifyError(bErrs));
                }

                byte[] livOrig = readJarEntryBytes(jf26, Mc26PatchPlan.CLS_LIVING_ENTITY + ".class");
                check(livOrig != null, "real 26.1.2 JAR contains LivingEntity");
                byte[] livPatched = ClassFilePatcherV2.patch(
                    livOrig, Collections.singletonList(Mc26PatchPlan.combatDamageHook()));
                check(livPatched != null && livPatched.length > livOrig.length,
                    "real 26.1.2 LivingEntity patched with combatDamageHook");
                String livRef = Mc26PatchPlan.BRIDGE_OWNER
                    + ".onCombatDamageServer(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;F)Z";
                check(readMethodRefs(livPatched).contains(livRef),
                    "26.1.2 LivingEntity references onCombatDamageServer");
                if (ver26 != null) {
                    List<VerifyError> errs = ver26.verify(livPatched);
                    check(errs.isEmpty(),
                        "ClassFile.verify(26.1.2 LivingEntity) 0 errors" + formatFirstVerifyError(errs));
                }
            }
        }
    }

    private static Mc17PatchPlan.HookSpec findMc17Spec(List<Mc17PatchPlan.HookSpec> specs, String id) {
        for (int i = 0; i < specs.size(); i++) {
            Mc17PatchPlan.HookSpec s = specs.get(i);
            if (id.equals(s.id)) {
                return s;
            }
        }
        return null;
    }

    private static Class<?> defineOneClass(final String binaryName, final byte[] bytes) throws ClassNotFoundException {
        ClassLoader cl = new ClassLoader(HostCoreIntegrationTest.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (binaryName.equals(name)) {
                    return defineClass(name, bytes, 0, bytes.length);
                }
                return super.findClass(name);
            }
        };
        return cl.loadClass(binaryName);
    }

    private static byte[] buildSynthMc17HookTarget(String internalName) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(bos);
        d.writeInt(0xCAFEBABE);
        d.writeShort(0);
        d.writeShort(52);
        d.writeShort(19);
        d.writeByte(1); d.writeUTF(internalName);                                       // 1
        d.writeByte(7); d.writeShort(1);                                                // 2
        d.writeByte(1); d.writeUTF("java/lang/Object");                                 // 3
        d.writeByte(7); d.writeShort(3);                                                // 4
        d.writeByte(1); d.writeUTF("<init>");                                           // 5
        d.writeByte(1); d.writeUTF("()V");                                              // 6
        d.writeByte(12); d.writeShort(5); d.writeShort(6);                              // 7
        d.writeByte(10); d.writeShort(4); d.writeShort(7);                              // 8
        d.writeByte(1); d.writeUTF("Code");                                             // 9
        d.writeByte(1); d.writeUTF("execCmd");                                          // 10
        d.writeByte(1); d.writeUTF("(Ljava/lang/Object;Ljava/lang/String;)I");          // 11
        d.writeByte(1); d.writeUTF("hurt17");                                           // 12
        d.writeByte(1); d.writeUTF("(Ljava/lang/Object;F)Z");                           // 13
        d.writeByte(1); d.writeUTF("recvC2s");                                          // 14
        d.writeByte(1); d.writeUTF("(Ljava/lang/Object;)V");                            // 15
        d.writeByte(1); d.writeUTF("recvS2c");                                          // 16
        d.writeByte(1); d.writeUTF("unused");                                           // 17
        d.writeByte(1); d.writeUTF("unused2");                                          // 18
        d.writeShort(0x0021); // public super
        d.writeShort(2);
        d.writeShort(4);
        d.writeShort(0); // interfaces
        d.writeShort(0); // fields
        d.writeShort(5); // methods
        writeSimpleMethod(d, 0x0001, 5, 6, 9, 1, 1, new byte[] { 0x2A, (byte) 0xB7, 0x00, 0x08, (byte) 0xB1 });
        writeSimpleMethod(d, 0x0001, 10, 11, 9, 1, 3, new byte[] { 0x10, 42, (byte) 0xAC });
        writeSimpleMethod(d, 0x0001, 12, 13, 9, 1, 3, new byte[] { 0x04, (byte) 0xAC });
        writeSimpleMethod(d, 0x0001, 14, 15, 9, 0, 2, new byte[] { (byte) 0xB1 });
        writeSimpleMethod(d, 0x0001, 16, 15, 9, 0, 2, new byte[] { (byte) 0xB1 });
        d.writeShort(0); // attrs
        d.flush();
        return bos.toByteArray();
    }

    private static void writeSimpleMethod(
        DataOutputStream d,
        int access,
        int nameIdx,
        int descIdx,
        int codeAttrIdx,
        int maxStack,
        int maxLocals,
        byte[] code
    ) throws IOException {
        d.writeShort(access);
        d.writeShort(nameIdx);
        d.writeShort(descIdx);
        d.writeShort(1);
        d.writeShort(codeAttrIdx);
        d.writeInt(12 + code.length);
        d.writeShort(maxStack);
        d.writeShort(maxLocals);
        d.writeInt(code.length);
        d.write(code);
        d.writeShort(0);
        d.writeShort(0);
    }

    private static Path discoverPrismLauncherRoot() {
        String env = System.getenv("MARROW_PRISM_DIR");
        if (env != null && !env.trim().isEmpty()) {
            return Paths.get(env.trim());
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.trim().isEmpty()) {
                return Paths.get(appData.trim(), "PrismLauncher");
            }
        } else {
            String home = System.getenv("HOME");
            if (home == null || home.trim().isEmpty()) {
                home = System.getProperty("user.home", "");
            }
            if (!home.trim().isEmpty()) {
                return os.contains("mac")
                    ? Paths.get(home.trim(), "Library", "Application Support", "PrismLauncher")
                    : Paths.get(home.trim(), ".local", "share", "PrismLauncher");
            }
        }
        return null;
    }

    private static SymbolTable loadBuiltin17SymbolTable() throws IOException {
        String prop = System.getProperty("marrow.mvmap.1710");
        if (prop == null || prop.trim().isEmpty()) {
            prop = System.getenv("MARROW_MVMAP_1710");
        }
        if (prop != null && !prop.trim().isEmpty()) {
            Path p = Paths.get(prop.trim());
            if (Files.isRegularFile(p)) {
                return SymbolTable.parse(Files.readAllBytes(p));
            }
        }
        Path cur = Paths.get("").toAbsolutePath().normalize();
        Path builtin = null;
        for (int depth = 0; depth < 6 && cur != null; depth++) {
            Path cand = cur.resolve("packages").resolve("core").resolve("mappings").resolve("builtin.blood");
            if (Files.isRegularFile(cand)) {
                builtin = cand;
                break;
            }
            cur = cur.getParent();
        }
        if (builtin == null) {
            return null;
        }
        List<String[]> classes = new ArrayList<String[]>();
        List<String[]> fields = new ArrayList<String[]>();
        List<String[]> methods = new ArrayList<String[]>();
        boolean in17 = false;
        List<String> lines = Files.readAllLines(builtin, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (!in17) {
                if (line.startsWith("pub fn builtin_builder_1_7_10(")) {
                    in17 = true;
                }
                continue;
            }
            if ("}".equals(line)) {
                break;
            }
            if (line.startsWith("rc(mut b,")) {
                String[] parts = extractBloodStrings(line);
                if (parts.length == 2) {
                    classes.add(parts);
                }
            } else if (line.startsWith("rf(mut b,")) {
                String[] parts = extractBloodStrings(line);
                if (parts.length == 4) {
                    fields.add(parts);
                }
            } else if (line.startsWith("rm(mut b,")) {
                String[] parts = extractBloodStrings(line);
                if (parts.length == 5) {
                    methods.add(parts);
                }
            }
        }
        return SymbolTable.parse(buildMvmapWithFields(
            HostAbi.MC_1_7_10,
            classes.toArray(new String[0][]),
            fields.toArray(new String[0][]),
            methods.toArray(new String[0][])
        ));
    }

    private static String[] extractBloodStrings(String line) {
        List<String> out = new ArrayList<String>(6);
        int n = line.length();
        int i = 0;
        while (i < n) {
            if (line.charAt(i) != '"') {
                i++;
                continue;
            }
            i++;
            StringBuilder sb = new StringBuilder();
            while (i < n && line.charAt(i) != '"') {
                char c = line.charAt(i);
                if (c == '\\' && i + 1 < n) {
                    sb.append(line.charAt(i + 1));
                    i += 2;
                } else {
                    sb.append(c);
                    i++;
                }
            }
            if (i < n && line.charAt(i) == '"') {
                i++;
                out.add(sb.toString().replace("$$", "$"));
            }
        }
        return out.toArray(new String[0]);
    }

    private static byte[] readJarEntryBytes(JarFile jf, String entryName) throws IOException {
        JarEntry je = jf.getJarEntry(entryName);
        if (je == null) {
            return null;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, (int) je.getSize()));
        byte[] buf = new byte[8192];
        try (InputStream in = jf.getInputStream(je)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    private static Set<String> readMethodRefs(byte[] cf) {
        int cpCount = ((cf[8] & 0xFF) << 8) | (cf[9] & 0xFF);
        String[] utf8 = new String[cpCount];
        int[] clsNameIdx = new int[cpCount];
        int[] natNameIdx = new int[cpCount];
        int[] natDescIdx = new int[cpCount];
        int[] refClsIdx = new int[cpCount];
        int[] refNatIdx = new int[cpCount];
        int pos = 10;
        for (int i = 1; i < cpCount; i++) {
            int tag = cf[pos++] & 0xFF;
            switch (tag) {
                case 1: {
                    int len = ((cf[pos] & 0xFF) << 8) | (cf[pos + 1] & 0xFF);
                    pos += 2;
                    utf8[i] = new String(cf, pos, len, StandardCharsets.UTF_8);
                    pos += len;
                    break;
                }
                case 3:
                case 4:
                case 17:
                case 18:
                    pos += 4;
                    break;
                case 5:
                case 6:
                    pos += 8;
                    i++;
                    break;
                case 7:
                    clsNameIdx[i] = ((cf[pos] & 0xFF) << 8) | (cf[pos + 1] & 0xFF);
                    pos += 2;
                    break;
                case 8:
                case 16:
                case 19:
                case 20:
                    pos += 2;
                    break;
                case 9:
                case 11:
                    pos += 4;
                    break;
                case 10:
                    refClsIdx[i] = ((cf[pos] & 0xFF) << 8) | (cf[pos + 1] & 0xFF);
                    refNatIdx[i] = ((cf[pos + 2] & 0xFF) << 8) | (cf[pos + 3] & 0xFF);
                    pos += 4;
                    break;
                case 12:
                    natNameIdx[i] = ((cf[pos] & 0xFF) << 8) | (cf[pos + 1] & 0xFF);
                    natDescIdx[i] = ((cf[pos + 2] & 0xFF) << 8) | (cf[pos + 3] & 0xFF);
                    pos += 4;
                    break;
                case 15:
                    pos += 3;
                    break;
                default:
                    throw new IllegalArgumentException("Unexpected constant pool tag " + tag + " at index " + i);
            }
        }
        Set<String> refs = new HashSet<String>();
        for (int i = 1; i < cpCount; i++) {
            if (refClsIdx[i] != 0 && refNatIdx[i] != 0) {
                String owner = utf8[clsNameIdx[refClsIdx[i]]];
                String name = utf8[natNameIdx[refNatIdx[i]]];
                String desc = utf8[natDescIdx[refNatIdx[i]]];
                if (owner != null && name != null && desc != null) {
                    refs.add(owner + "." + name + desc);
                }
            }
        }
        return refs;
    }

    private static String formatFirstVerifyError(List<VerifyError> errs) {
        if (errs == null || errs.isEmpty()) {
            return "";
        }
        return ": " + errs.get(0);
    }

    private static final class ClassFileVerifier {
        private final Object classFile;
        private final Method verifyMethod;

        private ClassFileVerifier(Object classFile, Method verifyMethod) {
            this.classFile = classFile;
            this.verifyMethod = verifyMethod;
        }

        static ClassFileVerifier create(ClassLoader resolverLoader, boolean fallbackToObject) throws Exception {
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
            Class<?> optCls = Class.forName("java.lang.classfile.ClassFile$Option");
            Class<?> chrOptCls = Class.forName("java.lang.classfile.ClassFile$ClassHierarchyResolverOption");
            Object resLoader = chrCls.getMethod("ofResourceParsing", ClassLoader.class).invoke(null, resolverLoader);
            Object defRes = chrCls.getMethod("defaultResolver").invoke(null);
            Object combined = chrCls.getMethod("orElse", chrCls).invoke(resLoader, defRes);
            if (fallbackToObject) {
                Class<?> cdCls = Class.forName("java.lang.constant.ClassDesc");
                Class<?> chiCls = Class.forName("java.lang.classfile.ClassHierarchyResolver$ClassHierarchyInfo");
                Object cdObject = cdCls.getMethod("of", String.class).invoke(null, "java.lang.Object");
                final Object objInfo = chiCls.getMethod("ofClass", cdCls).invoke(null, cdObject);
                Object fallback = Proxy.newProxyInstance(
                    chrCls.getClassLoader(),
                    new Class<?>[] { chrCls },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("getClassInfo".equals(method.getName())) {
                                return objInfo;
                            }
                            return null;
                        }
                    });
                combined = chrCls.getMethod("orElse", chrCls).invoke(combined, fallback);
            }
            Object opt = chrOptCls.getMethod("of", chrCls).invoke(null, combined);
            Object optArr = Array.newInstance(optCls, 1);
            Array.set(optArr, 0, opt);
            Object cf = cfCls.getMethod("of", optArr.getClass()).invoke(null, optArr);
            Method vm = cfCls.getMethod("verify", byte[].class);
            return new ClassFileVerifier(cf, vm);
        }

        @SuppressWarnings("unchecked")
        List<VerifyError> verify(byte[] bytes) throws Exception {
            return (List<VerifyError>) verifyMethod.invoke(classFile, new Object[] { bytes });
        }
    }

    private static void deleteRecursive(Path root) throws IOException {
        if (root == null || !Files.exists(root)) {
            return;
        }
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