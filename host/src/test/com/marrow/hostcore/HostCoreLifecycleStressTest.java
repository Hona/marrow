package com.marrow.hostcore;

import com.marrow.bridge.MarrowBridge;
import com.marrow.bridge.VesselRuntime;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.zip.CRC32;

/**
 * Deterministic multithreaded concurrency and lifecycle stress test for
 * {@link HostCoreRuntime}, {@link DualSpscRing}, {@link PlayerInvSync},
 * {@link ComponentInternBridge}, {@link SoundCommandQueue},
 * {@link ChunkIngestBridge}, {@link VesselRuntime}, and {@link HostDiagRing}.
 *
 * <p>Pure Java 8 with zero external dependencies. Exercises the real
 * {@link NativeBackend#create()} off-heap regions on JDK 25 ({@code ffm-25}),
 * JDK 25 forced JNI ({@code jni-8}), and JRE 8 ({@code jni-8}).
 */
public final class HostCoreLifecycleStressTest {
    private static final long DEFAULT_SEED = 0x5EEDC0DE4A7719F1L;
    /** Longest time a phase may go without one completed step, and longest wait for its threads to start. */
    private static final long PHASE_TIMEOUT_MS = 15_000L;
    /**
     * Longest time the whole run may take, about 200 times what it needs.
     *
     * <p>{@link #PHASE_TIMEOUT_MS} finds a deadlock within seconds on a machine of any speed, but every finished step
     * restarts it, so a run in which each step has become very slow would never end. Only this limit stops that.
     */
    private static final long RUN_TIMEOUT_MS = 300_000L;

    private static final int WORKER_THREADS = 8;
    private static final int DIM_EVENTS = 50_000;
    private static final int DFU_RACE_ROUNDS = 25_000;
    private static final int ENSURE_INIT_ROUNDS = 16;

    private static final int P6_CLIENT_TICKS = 8_000;
    private static final int P6_MIN_RENDER_FRAMES = 2_000;
    private static final int P6_MIN_SERVER_TICKS = 2_000;
    private static final int P6_CHUNK_SECTIONS = 800;
    private static final int P6_NATIVE_DIAGS = 2_400;
    private static final int P6_CLIENT_CMDS = 8_000;
    private static final int P6_DIRECT_SOUNDS = 3_000;
    private static final int P6_BLOCK_EVENTS = 50_000;
    private static final int P6_BLOOD_META_COUNT = 128;
    private static final int P6_JVM_META_COUNT = 256;
    private static final int P6_SERVER_CMDS = 6_000;
    private static final int P6_RELOAD_CYCLES = 400;

    private static final int CLIENT_DIM_BASE = 1_000;
    private static final int CLIENT_DIM_SPAN = 500;
    private static final int SERVER_DIM_BASE = -1_999;
    private static final int SERVER_DIM_SPAN = 500;

    private static final int CLIENT_EV_MAGIC = 0x4D52_4345;
    private static final int CHAT_CMD_MAGIC = 0x4D52_4348;
    private static final int EXEC_CMD_MAGIC = 0x4D52_4558;
    private static final long SOUND_HASH_SALT = 0x6A09E667F3BCC909L;

    private static final int[][] QUAD_TEMPLATES = buildQuadTemplates(64);

    private static final Set<String> FORBIDDEN_DIAG_CODES = Collections.unmodifiableSet(
        new HashSet<String>(Arrays.asList(
            "NATIVE_DIAG",
            "CMD_TRUNCATED",
            "CMD_BAD_LENGTH",
            "CMD_SHORT_PAYLOAD",
            "CMD_UNKNOWN_OPCODE",
            "CMD_SERVER_ERROR",
            "CMD_CLIENT_ERROR",
            "CMD_COMPONENT_HASH_MISMATCH",
            "CMD_COMPONENT_INTERN_REJECTED",
            "CMD_INV_REJECTED",
            "CMD_WRONG_DOMAIN",
            "CMD_SOUND_REJECTED",
            "SOUND_CMD_REJECTED",
            "SOUND_PLAYER_ERROR",
            "NATIVE_INIT_FAILED",
            "ABI_VERSION_MISMATCH",
            "ABI_SCHEMA_MISMATCH",
            "SHUTDOWN_HOOK_FAIL",
            "BACKEND_SHUTDOWN_FAIL"
        ))
    );

    private static final AtomicLong CHECKS = new AtomicLong();

    private HostCoreLifecycleStressTest() {}

    public static void main(String[] args) throws Exception {
        long seed = parseSeed(args);
        long t0 = System.nanoTime();
        startWatchdog();

        int feature = NativeBackend.javaFeatureVersion();
        String forced = System.getProperty(NativeBackend.BACKEND_PROPERTY, "").trim();
        NativeBackend realBackend = NativeBackend.create();
        OffHeapRegion probe = realBackend.allocAligned(128L, HostAbi.ALIGNMENT);
        checkEq(0L, probe.address() & (HostAbi.ALIGNMENT - 1L), "probe region 128-byte aligned");
        verifyBackendSelection(feature, forced, realBackend);

        System.out.println(
            "[HostCoreLifecycleStressTest] start java=" + feature
                + " forced='" + forced + "'"
                + " backend=" + realBackend.backendName()
                + " hasNativeAddr=" + (probe.address() != 0L)
                + " unsafe=" + JniNativeBackend.isUnsafeAvailable()
                + " seed=0x" + Long.toHexString(seed)
        );

        Path tmpRoot = Files.createTempDirectory("marrow-hc-stress-");
        boolean failed = false;
        try {
            runPhase("1:cacheKey", new PhaseAction() {
                @Override
                public void run() {
                    phase1CacheKeyUniqueness();
                }
            });
            runPhase("1b:chunkUnpackVis", new PhaseAction() {
                @Override
                public void run() {
                    phase1bChunkIngestUnpackVisibilityAndUnload(realBackend);
                }
            });
            runPhase("2:ensureServerInit", new PhaseAction() {
                @Override
                public void run() throws Exception {
                    phase2EnsureServerInitializedRace(realBackend, tmpRoot);
                }
            });
            runPhase("3:dimLock50k", new PhaseAction() {
                @Override
                public void run() throws Exception {
                    phase3DimensionIsolation50k(realBackend, tmpRoot, seed ^ 0x1111L);
                }
            });
            runPhase("4:vesselDfuAndReload", new PhaseAction() {
                @Override
                public void run() throws Exception {
                    phase4VesselDfuAndReload(seed ^ 0x2222L);
                }
            });
            runPhase("5:playerInv256AndMetaIntern", new PhaseAction() {
                @Override
                public void run() throws Exception {
                    phase5PlayerInvAndMetaIntern(seed ^ 0x3333L);
                }
            });
            runPhase("6:eightThreadLifecycle", new PhaseAction() {
                @Override
                public void run() throws Exception {
                    phase6EightThreadLifecycle(realBackend, tmpRoot, seed ^ 0x4444L);
                }
            });
            runPhase("7:fiveRingWrapAndDiagEvict", new PhaseAction() {
                @Override
                public void run() throws Exception {
                    phase7FiveRingWrapAndDiagEvict(realBackend, seed ^ 0x5555L);
                }
            });
            runPhase("8:auditOrderingAndAgent", new PhaseAction() {
                @Override
                public void run() throws Exception {
                    phase8AuditOrderingAndAgent(realBackend, tmpRoot);
                }
            });
        } catch (Throwable failure) {
            // Printed before the cleanup, which may need the very lock that made the phase fail.
            failure.printStackTrace();
            failed = true;
        }
        runPhase("cleanup", new PhaseAction() {
            @Override
            public void run() throws Exception {
                VesselRuntime.endReload();
                VesselRuntime.resetLazyDataFixerForTest();
                realBackend.shutdown();
                deleteRecursive(tmpRoot);
            }
        });
        if (failed) {
            System.exit(1);
        }

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        System.out.println(
            "[HostCoreLifecycleStressTest] ALL PASS backend=" + realBackend.backendName()
                + " checks=" + CHECKS.get()
                + " elapsedMs=" + elapsedMs
        );
    }

    private static long parseSeed(String[] args) {
        if (args == null) {
            return DEFAULT_SEED;
        }
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a != null && a.startsWith("--seed=")) {
                String raw = a.substring("--seed=".length()).trim();
                if (raw.startsWith("0x") || raw.startsWith("0X")) {
                    return Long.parseUnsignedLong(raw.substring(2), 16);
                }
                return Long.parseLong(raw);
            }
        }
        return DEFAULT_SEED;
    }

    private static void verifyBackendSelection(int feature, String forced, NativeBackend backend) {
        String norm = forced.toLowerCase(Locale.ROOT);
        if ("jni".equals(norm)) {
            checkEq("jni-8", backend.backendName(), "forced jni backendName");
            checkEq(HostAbi.HCAP_JNI_8, backend.hostCapBit(), "forced jni hostCapBit");
        } else if ("ffm".equals(norm)) {
            checkEq("ffm-25", backend.backendName(), "forced ffm backendName");
            checkEq(HostAbi.HCAP_FFM_25, backend.hostCapBit(), "forced ffm hostCapBit");
        } else if (feature < NativeBackend.FFM_MIN_JAVA_FEATURE) {
            checkEq("jni-8", backend.backendName(), "java8 backendName");
        }
    }

    // -------------------------------------------------------------------------
    // Phase 1: HostCoreRuntime.cacheKey uniqueness across all combinations
    // -------------------------------------------------------------------------

    private static void phase1CacheKeyUniqueness() {
        String[] stages = new String[] {
            "",
            HostCoreRuntime.CACHE_STAGE_DEFAULT,
            HostCoreRuntime.CACHE_STAGE_MC17,
            HostCoreRuntime.CACHE_STAGE_MC21,
            HostCoreRuntime.CACHE_STAGE_MC26,
            HostCoreRuntime.CACHE_STAGE_MCPT,
            "a",
            "a|h=1",
            "a|h=1|s=0",
            "a|h=1|s=1",
            "a|h=0|s=1|",
            "mc17:extra|h=0|s=0|",
            "1:a",
            "2:a|"
        };
        String[] names = new String[] {
            "",
            "net/minecraft/client/Minecraft",
            "net/minecraft/server/MinecraftServer",
            "X",
            "|X",
            "h=1|s=0|X",
            "|h=1|s=0|X",
            "0:|h=0|s=0|X",
            "com/example/Foo$Bar"
        };

        Set<String> seen = new HashSet<String>(stages.length * 4 * names.length * 2);
        for (int si = 0; si < stages.length; si++) {
            String stage = stages[si];
            for (int mode = 0; mode < 4; mode++) {
                boolean headless = (mode & 1) != 0;
                boolean dedicated = (mode & 2) != 0;
                for (int ni = 0; ni < names.length; ni++) {
                    String name = names[ni];
                    String key = HostCoreRuntime.cacheKey(stage, headless, dedicated, name);
                    check(key != null && !key.isEmpty(), "cacheKey non-empty");
                    check(
                        seen.add(key),
                        "cacheKey collision for stage='" + stage + "' h=" + headless
                            + " s=" + dedicated + " name='" + name + "' -> '" + key + "'"
                    );
                    checkEq(
                        key,
                        HostCoreRuntime.cacheKey(stage, headless, dedicated, name),
                        "cacheKey deterministic"
                    );
                }
            }
        }
        checkEq(stages.length * 4 * names.length, seen.size(), "all cacheKey tuples unique");

        // Null stage and null internalName normalize cleanly to empty strings.
        for (int mode = 0; mode < 4; mode++) {
            boolean headless = (mode & 1) != 0;
            boolean dedicated = (mode & 2) != 0;
            checkEq(
                HostCoreRuntime.cacheKey("", headless, dedicated, "X"),
                HostCoreRuntime.cacheKey(null, headless, dedicated, "X"),
                "null stage normalizes to empty"
            );
            checkEq(
                HostCoreRuntime.cacheKey("mc26", headless, dedicated, ""),
                HostCoreRuntime.cacheKey("mc26", headless, dedicated, null),
                "null internalName normalizes to empty"
            );
            checkEq(
                HostCoreRuntime.cacheKey("", headless, dedicated, ""),
                HostCoreRuntime.cacheKey(null, headless, dedicated, null),
                "both null normalize to empty"
            );
        }

        // Targeted delimiter-injection resistance checks.
        check(
            !HostCoreRuntime.cacheKey("a|h=1|s=0", false, false, "X")
                .equals(HostCoreRuntime.cacheKey("a", true, false, "X")),
            "stage cannot spoof headless flag"
        );
        check(
            !HostCoreRuntime.cacheKey("a|h=0|s=1", false, false, "X")
                .equals(HostCoreRuntime.cacheKey("a", false, true, "X")),
            "stage cannot spoof dedicatedServer flag"
        );
        check(
            !HostCoreRuntime.cacheKey("a:b", false, false, "c")
                .equals(HostCoreRuntime.cacheKey("a", false, false, "b:c")),
            "colon in stage cannot shift into internalName"
        );
    }

    // -------------------------------------------------------------------------
    // Phase 2: ensureServerInitialized() 8-thread race across 16 rounds
    // -------------------------------------------------------------------------

    private static void phase2EnsureServerInitializedRace(NativeBackend realBackend, Path tmpRoot) throws Exception {

        long mask = HostAbi.HOOK_SERVER_TICK | HostAbi.HOOK_WORLD_LOAD | HostAbi.HOOK_BLOCK_INTERACT;

        // Unbound backend race: all 8 threads observe false and initCalls stays 0.
        DelegatingMockBackend unbound = new DelegatingMockBackend(realBackend);
        unbound.bound = false;
        final HostCoreRuntime rtUnbound = new HostCoreRuntime(
            unbound, tmpRoot.resolve("p2-unbound"), HostAbi.MC_1_21_1, true, false, true,
            1024L, 1024L, 1024L, new HostDiagRing(64, 0L)
        );
        int unboundTrue = runEightThreadEnsureInit(rtUnbound, "p2-unbound");
        checkEq(0, unboundTrue, "unbound ensureServerInitialized returns 0 trues");
        checkEq(0, unbound.initCalls.get(), "unbound backend.init never called");
        rtUnbound.shutdown();

        // Bound backend races: backend.init called strictly once per round.
        for (int round = 0; round < ENSURE_INIT_ROUNDS; round++) {
            DelegatingMockBackend mock = new DelegatingMockBackend(realBackend);
            mock.hooksMask = mask;
            mock.lastGlLoader = -1L;
            mock.initSpinNanos = 200_000L;
            HostCoreRuntime rt = new HostCoreRuntime(
                mock, tmpRoot.resolve("p2-r" + round), HostAbi.MC_26_1_2, true, false, true,
                1024L, 1024L, 1024L, new HostDiagRing(64, 0L)
            );
            int trueCount = runEightThreadEnsureInit(rt, "p2-r" + round);
            checkEq(WORKER_THREADS, trueCount, "round " + round + " all 8 threads saw true");
            checkEq(1, mock.initCalls.get(), "round " + round + " backend.init called exactly once");
            checkEq(0L, mock.lastGlLoader, "round " + round + " glLoaderAddr is 0");
            check(rt.isInitialized(), "round " + round + " runtime initialized");
            check(rt.isSchemaHashVerified(), "round " + round + " schema hash verified");
            checkEq(mask, rt.activeHooksMask(), "round " + round + " activeHooksMask synced");

            // Second wave after init stays idempotent.
            int repeatTrue = runEightThreadEnsureInit(rt, "p2-rep-" + round);
            checkEq(WORKER_THREADS, repeatTrue, "round " + round + " repeat wave all true");
            checkEq(1, mock.initCalls.get(), "round " + round + " repeat wave init still 1");

            // Concurrent idempotent shutdown (first 4 rounds) then post-shutdown race.
            if (round < 4) {
                runEightThreadShutdown(rt, "p2-sd-" + round);
            } else {
                rt.shutdown();
                rt.shutdown();
            }
            check(rt.isShutdown(), "round " + round + " shutdown flag set");
            checkEq(1, mock.shutdownCalls.get(), "round " + round + " backend.shutdown called once");

            int afterShutdownTrue = runEightThreadEnsureInit(rt, "p2-post-" + round);
            checkEq(0, afterShutdownTrue, "round " + round + " post-shutdown returns false");
            checkEq(1, mock.initCalls.get(), "round " + round + " post-shutdown init still 1");
        }
    }

    private static int runEightThreadEnsureInit(
        final HostCoreRuntime rt, final String prefix
    ) throws Exception {
        final CyclicBarrier start = new CyclicBarrier(WORKER_THREADS);
        final CountDownLatch done = new CountDownLatch(WORKER_THREADS);
        final AtomicInteger okCount = new AtomicInteger();
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        Thread[] threads = new Thread[WORKER_THREADS];
        for (int i = 0; i < WORKER_THREADS; i++) {
            final int id = i;
            threads[i] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                        if (rt.ensureServerInitialized()) {
                            okCount.incrementAndGet();
                        }
                    } catch (Throwable t) {
                        recordFailure(failure, t);
                    } finally {
                        done.countDown();
                    }
                }
            }, prefix + "-t" + id);
            threads[i].setDaemon(true);
            threads[i].start();
        }
        awaitLatchOrFail(done, prefix, threads, failure);
        return okCount.get();
    }

    private static void runEightThreadShutdown(
        final HostCoreRuntime rt, final String prefix
    ) throws Exception {
        final CyclicBarrier start = new CyclicBarrier(WORKER_THREADS);
        final CountDownLatch done = new CountDownLatch(WORKER_THREADS);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        Thread[] threads = new Thread[WORKER_THREADS];
        for (int i = 0; i < WORKER_THREADS; i++) {
            final int id = i;
            threads[i] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                        rt.shutdown();
                    } catch (Throwable t) {
                        recordFailure(failure, t);
                    } finally {
                        done.countDown();
                    }
                }
            }, prefix + "-t" + id);
            threads[i].setDaemon(true);
            threads[i].start();
        }
        awaitLatchOrFail(done, prefix, threads, failure);
    }

    // -------------------------------------------------------------------------
    // Phase 3: 50,000-event eventContextLock HF_DIMENSION_ID zero-bleed test
    // -------------------------------------------------------------------------

    private static void phase3DimensionIsolation50k(
        NativeBackend realBackend, Path tmpRoot, final long seed
    ) throws Exception {

        final DelegatingMockBackend mock = new DelegatingMockBackend(realBackend);
        mock.hooksMask = HostAbi.HOOK_CLIENT_TICK
            | HostAbi.HOOK_FRAME_BEGIN
            | HostAbi.HOOK_WORLD_POST
            | HostAbi.HOOK_HUD_2D
            | HostAbi.HOOK_BLOCK_PLACE
            | HostAbi.HOOK_BLOCK_BREAK
            | HostAbi.HOOK_BLOCK_INTERACT;

        final HostCoreRuntime rt = new HostCoreRuntime(
            mock, tmpRoot.resolve("p3-dim"), HostAbi.MC_1_21_1, true, false, false,
            16_384L, 16_384L, 4_096L, new HostDiagRing(256, 50L)
        );
        check(rt.init(), "p3 init");
        final AtomicInteger expectedClientDim = new AtomicInteger(CLIENT_DIM_BASE);
        final AtomicInteger expectedServerDim = new AtomicInteger(SERVER_DIM_BASE);
        final AtomicInteger expectedFace = new AtomicInteger(0);
        final AtomicInteger expectedInteractFlags = new AtomicInteger(0);
        rt.setClientDimension(CLIENT_DIM_BASE);

        final AtomicInteger clientDispatches = new AtomicInteger();
        final AtomicInteger serverDispatches = new AtomicInteger();
        final AtomicInteger dimBleeds = new AtomicInteger();
        final AtomicInteger midDispatchChanges = new AtomicInteger();
        final AtomicInteger expectedMismatches = new AtomicInteger();
        final AtomicInteger interactMismatches = new AtomicInteger();
        final AtomicReference<String> firstBleedDetail = new AtomicReference<String>();

        mock.onDispatch = new DelegatingMockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_CLIENT_TICK
                    || hookBit == HostAbi.HOOK_FRAME_BEGIN
                    || hookBit == HostAbi.HOOK_WORLD_POST
                    || hookBit == HostAbi.HOOK_HUD_2D) {
                    int d1 = frame.getInt(HostAbi.HF_DIMENSION_ID);
                    int exp = expectedClientDim.get();
                    int d2 = frame.getInt(HostAbi.HF_DIMENSION_ID);
                    if (d1 != d2) {
                        midDispatchChanges.incrementAndGet();
                        firstBleedDetail.compareAndSet(null, "client mid-dispatch change " + d1 + " -> " + d2);
                    }
                    if (!isClientDim(d1)) {
                        dimBleeds.incrementAndGet();
                        firstBleedDetail.compareAndSet(null, "client saw non-client dim=" + d1 + " hook=0x" + Long.toHexString(hookBit));
                    }
                    if (d1 != exp) {
                        expectedMismatches.incrementAndGet();
                        firstBleedDetail.compareAndSet(null, "client dim mismatch exp=" + exp + " got=" + d1);
                    }
                    clientDispatches.incrementAndGet();
                } else if (hookBit == HostAbi.HOOK_BLOCK_PLACE
                    || hookBit == HostAbi.HOOK_BLOCK_BREAK
                    || hookBit == HostAbi.HOOK_BLOCK_INTERACT) {
                    int d1 = frame.getInt(HostAbi.HF_DIMENSION_ID);
                    int face = frame.getInt(HostAbi.HF_CLICKED_FACE);
                    int flags = frame.getInt(HostAbi.HF_INTERACT_FLAGS);
                    int expDim = expectedServerDim.get();
                    int expFace = expectedFace.get();
                    int expFlags = expectedInteractFlags.get();
                    int d2 = frame.getInt(HostAbi.HF_DIMENSION_ID);
                    if (d1 != d2) {
                        midDispatchChanges.incrementAndGet();
                        firstBleedDetail.compareAndSet(null, "server mid-dispatch change " + d1 + " -> " + d2);
                    }
                    if (!isServerDim(d1)) {
                        dimBleeds.incrementAndGet();
                        firstBleedDetail.compareAndSet(null, "server saw non-server dim=" + d1 + " hook=0x" + Long.toHexString(hookBit));
                    }
                    if (d1 != expDim) {
                        expectedMismatches.incrementAndGet();
                        firstBleedDetail.compareAndSet(null, "server dim mismatch exp=" + expDim + " got=" + d1);
                    }
                    if (face != expFace || flags != expFlags) {
                        interactMismatches.incrementAndGet();
                        firstBleedDetail.compareAndSet(
                            null,
                            "interact mismatch face=" + face + "/" + expFace + " flags=" + flags + "/" + expFlags
                        );
                    }
                    serverDispatches.incrementAndGet();
                }
                return 0;
            }
        };

        final CyclicBarrier start = new CyclicBarrier(3);
        final CountDownLatch done = new CountDownLatch(3);
        final AtomicBoolean serverDone = new AtomicBoolean();
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final AtomicInteger poppedEvents = new AtomicInteger();

        Thread serverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    Xorshift64 rng = new Xorshift64(seed ^ 0xA1L);
                    final long needed = HostAbi.EVENT_RECORD_BYTES + DualSpscRing.RECORD_PREFIX_BYTES;
                    for (int i = 0; i < DIM_EVENTS; i++) {
                        while (rt.rings().serverEvent.freeBytes() < needed) {
                            ensureNotAborted(failure, "p3-server wait serverEvent");
                            Thread.yield();
                        }
                        int kind = blockEventKindFor(i);
                        int dim = SERVER_DIM_BASE + rng.nextInt(SERVER_DIM_SPAN);
                        int face = i % 6;
                        int hand = (i >>> 1) & 1;
                        boolean sneaking = (i & 4) != 0;
                        int defId = 1 + (i & 0x3FF);
                        int meta = (i >>> 4) & 0xFF;
                        long pos = uniqueBlockPos(i);

                        expectedServerDim.set(dim);
                        expectedFace.set(face);
                        expectedInteractFlags.set((sneaking ? 1 : 0) | (hand << 1));

                        rt.onBlockEvent(
                            false, false, kind, 1L + (i & 255), dim,
                            pos, face, defId, meta, hand, sneaking, null
                        );
                        step("p3 events sent");
                        // Interleave rejected client-side and duplicate events every 16th step.
                        if ((i & 15) == 0) {
                            rt.onBlockEvent(
                                true, false, kind, 1L + (i & 255), dim,
                                pos, face, defId, meta, hand, sneaking, null
                            );
                            rt.onBlockEvent(
                                false, false, kind, 1L + (i & 255), dim,
                                pos, face, defId, meta, hand, sneaking, null
                            );
                        }
                    }
                } catch (Throwable t) {
                    recordFailure(failure, t);
                } finally {
                    serverDone.set(true);
                    done.countDown();
                }
            }
        }, "p3-server-dim");

        Thread clientThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    Xorshift64 rng = new Xorshift64(seed ^ 0xB2L);
                    int iter = 0;
                    while (!serverDone.get() || clientDispatches.get() < 4_000) {
                        ensureNotAborted(failure, "p3-client loop");
                        int cDim = CLIENT_DIM_BASE + rng.nextInt(CLIENT_DIM_SPAN);
                        expectedClientDim.set(cDim);
                        rt.setClientDimension(cDim);
                        switch (iter & 3) {
                            case 0:
                                rt.onClientTick();
                                break;
                            case 1:
                                rt.onFrameBegin();
                                break;
                            case 2:
                                rt.onWorldPost();
                                break;
                            default:
                                rt.onHud2d((iter & 15) * 0.0625f);
                                break;
                        }
                        iter++;
                    }
                } catch (Throwable t) {
                    recordFailure(failure, t);
                } finally {
                    done.countDown();
                }
            }
        }, "p3-client-dim");

        Thread consumerThread = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    byte[] buf = new byte[32];
                    int seq = 0;
                    while (seq < DIM_EVENTS) {
                        int len = rt.rings().serverEvent.tryPop(buf, 0, buf.length);
                        if (len < 0) {
                            if (serverDone.get() && rt.rings().serverEvent.isEmpty()) {
                                break;
                            }
                            ensureNotAborted(failure, "p3-consumer drain");
                            Thread.yield();
                            continue;
                        }
                        checkEq(HostAbi.EVENT_RECORD_BYTES, len, "p3 serverEvent record length");
                        int kind = HostCoreRuntime.readU16Le(buf, 0);
                        int mods = HostCoreRuntime.readU16Le(buf, 2);
                        int lo = ComponentInternBridge.getI32Le(buf, 4);
                        int hi = ComponentInternBridge.getI32Le(buf, 8);
                        int payload = ComponentInternBridge.getI32Le(buf, 12);
                        long pos = (lo & 0xFFFFFFFFL) | ((long) hi << 32);

                        int expKind = blockEventKindFor(seq);
                        int expMods = WorldEventGate.packInteractMods(seq % 6, (seq >>> 1) & 1, (seq & 4) != 0);
                        long expPos = uniqueBlockPos(seq);
                        int expPayload = WorldEventGate.packStatePayload(1 + (seq & 0x3FF), (seq >>> 4) & 0xFF);
                        checkEq(expKind, kind, "p3 serverEvent kind seq=" + seq);
                        checkEq(expMods, mods, "p3 serverEvent mods seq=" + seq);
                        checkEq(expPos, pos, "p3 serverEvent pos seq=" + seq);
                        checkEq(expPayload, payload, "p3 serverEvent payload seq=" + seq);
                        seq++;
                        step("p3 events received");
                    }
                    poppedEvents.set(seq);
                } catch (Throwable t) {
                    recordFailure(failure, t);
                } finally {
                    done.countDown();
                }
            }
        }, "p3-server-event-consumer");

        Thread[] threads = new Thread[] { serverThread, clientThread, consumerThread };
        for (int i = 0; i < threads.length; i++) {
            threads[i].setDaemon(true);
            threads[i].start();
        }
        awaitLatchOrFail(done, "p3-dim50k", threads, failure);

        checkEq(DIM_EVENTS, serverDispatches.get(), "p3 all 50,000 server block events dispatched");
        check(clientDispatches.get() >= 4_000, "p3 client dispatches ran concurrently");
        checkEq(DIM_EVENTS, poppedEvents.get(), "p3 all 50,000 server events verified");
        checkEq(0L, rt.rings().serverEvent.dropped(), "p3 serverEvent ring zero drops");
        checkEq(0, dimBleeds.get(), "p3 zero HF_DIMENSION_ID cross-thread bleed (" + firstBleedDetail.get() + ")");
        checkEq(0, midDispatchChanges.get(), "p3 zero mid-dispatch dim change (" + firstBleedDetail.get() + ")");
        checkEq(0, expectedMismatches.get(), "p3 zero expected dim mismatch (" + firstBleedDetail.get() + ")");
        checkEq(0, interactMismatches.get(), "p3 zero interact field mismatch (" + firstBleedDetail.get() + ")");
        check(rt.worldEventGate().droppedClientCount() > 0L, "p3 client-side events gated");
        check(rt.worldEventGate().droppedDedupCount() > 0L, "p3 duplicate events gated");
        checkEq(expectedClientDim.get(), rt.clientDimension(), "p3 clientDimension matches final");
        checkEq(expectedServerDim.get(), rt.serverDimension(), "p3 serverDimension matches final");
        checkEq(expectedClientDim.get(), rt.hostFrame().getInt(HostAbi.HF_DIMENSION_ID), "p3 HF_DIMENSION_ID restored to client dim");
        System.out.println(
            "  [p3] serverEvents=" + serverDispatches.get()
                + " clientDispatches=" + clientDispatches.get()
                + " bleeds=" + dimBleeds.get()
        );
        rt.shutdown();
    }

    // -------------------------------------------------------------------------
    // Phase 4: VesselRuntime LOW #21 DFU race & reload pool lifecycle
    // -------------------------------------------------------------------------

    private static void phase4VesselDfuAndReload(final long seed) throws Exception {

        VesselRuntime.endReload();
        VesselRuntime.resetDedupCounters();
        VesselRuntime.resetLazyDataFixerForTest();
        VesselRuntime.resetErrorsForTest();
        assertVesselPoolsNull("p4-initial");

        // Sub-phase 4a: Tight 1-producer vs 3-consumer race for LOW #21 (zero lost deferred DFU sets).
        final int consumers = 3;
        final AtomicInteger activeRound = new AtomicInteger(-1);
        final AtomicInteger roundDone = new AtomicInteger(0);
        final AtomicIntegerArray roundGrabCount = new AtomicIntegerArray(DFU_RACE_ROUNDS);
        final AtomicReferenceArray<Set<Object>> roundGrabbed = new AtomicReferenceArray<Set<Object>>(DFU_RACE_ROUNDS);
        final AtomicBoolean stop = new AtomicBoolean();
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final CountDownLatch consumersDone = new CountDownLatch(consumers);
        Thread[] consumerThreads = new Thread[consumers];

        for (int c = 0; c < consumers; c++) {
            final int cid = c;
            consumerThreads[c] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        int lastSeen = -1;
                        while (!stop.get()) {
                            int r = activeRound.get();
                            if (r == lastSeen) {
                                ensureNotAborted(failure, "p4a consumer spin");
                                Thread.yield();
                                continue;
                            }
                            lastSeen = r;
                            if (r < 0) {
                                continue;
                            }
                            Set<Object> got = VesselRuntime.consumePendingOptimizeTypes();
                            if (got != null && !got.isEmpty()) {
                                verifyUnmodifiable(got, "p4a round " + r);
                                roundGrabbed.set(r, got);
                                roundGrabCount.incrementAndGet(r);
                            }
                            roundDone.incrementAndGet();
                        }
                    } catch (Throwable t) {
                        recordFailure(failure, t);
                    } finally {
                        consumersDone.countDown();
                    }
                }
            }, "p4a-dfu-consumer-" + cid);
            consumerThreads[c].setDaemon(true);
            consumerThreads[c].start();
        }

        try {
            for (int r = 0; r < DFU_RACE_ROUNDS; r++) {
                String tagA = "dfu_type_" + r;
                String tagB = "dfu_extra_" + (r & 15);
                Set<String> mutable = new LinkedHashSet<String>();
                mutable.add(tagA);
                if ((r & 3) == 0) {
                    mutable.add(tagB);
                }
                Set<Object> expected = new HashSet<Object>(mutable);

                roundDone.set(0);
                activeRound.set(r);

                CompletableFuture<Void> fut;
                if ((r & 1) == 0) {
                    fut = VesselRuntime.deferDataFixerOptimize(mutable);
                } else {
                    fut = VesselRuntime.deferDataFixerOptimize(null, mutable, null);
                }
                // Mutate caller's set immediately to verify defensive snapshot isolation.
                mutable.add("mutated_after_defer");
                check(fut != null && fut.isDone() && !fut.isCompletedExceptionally(), "p4a future completed r=" + r);

                while (roundDone.get() < consumers) {
                    ensureNotAborted(failure, "p4a wait consumers r=" + r);
                    Thread.yield();
                }

                // If all 3 consumers ran strictly before deferDataFixerOptimize acquired DFU_LOCK,
                // one post-round drain must recover the exact pending set.
                Set<Object> leftover = VesselRuntime.consumePendingOptimizeTypes();
                if (leftover != null && !leftover.isEmpty()) {
                    verifyUnmodifiable(leftover, "p4a leftover r=" + r);
                    roundGrabbed.set(r, leftover);
                    roundGrabCount.incrementAndGet(r);
                }
                int grabs = roundGrabCount.get(r);
                checkEq(1, grabs, "p4a LOW #21 DFU set lost or duplicated at round=" + r);
                checkEq(expected, roundGrabbed.get(r), "p4a DFU set contents round=" + r);
                check(VesselRuntime.pendingOptimizeTypes().isEmpty(), "p4a pending empty after round=" + r);
                step("p4a rounds");
            }
        } finally {
            stop.set(true);
            activeRound.set(-2);
        }
        awaitLatchOrFail(consumersDone, "p4a-dfu-consumers", consumerThreads, failure);
        checkEq((long) DFU_RACE_ROUNDS, VesselRuntime.deferredOptimizeCount(), "p4a deferredOptimizeCount exact");

        // Sub-phase 4b: Concurrent multi-producer deferDataFixerOptimize + consumer (valid unmodifiable snapshots).
        VesselRuntime.resetLazyDataFixerForTest();
        final int prodThreads = 4;
        final int perProd = 1_000;
        final CyclicBarrier b4 = new CyclicBarrier(prodThreads + 1);
        final CountDownLatch d4 = new CountDownLatch(prodThreads + 1);
        final AtomicInteger prodsLeft = new AtomicInteger(prodThreads);
        final AtomicReference<Throwable> fail4b = new AtomicReference<Throwable>();
        final AtomicInteger validSnapshots = new AtomicInteger();
        Thread[] t4b = new Thread[prodThreads + 1];
        for (int p = 0; p < prodThreads; p++) {
            final int pid = p;
            t4b[p] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        b4.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                        for (int i = 0; i < perProd; i++) {
                            Set<String> s = new LinkedHashSet<String>();
                            s.add("p" + pid + ":a:" + i);
                            s.add("p" + pid + ":b:" + i);
                            VesselRuntime.deferDataFixerOptimize(s);
                            s.clear();
                        }
                    } catch (Throwable t) {
                        recordFailure(fail4b, t);
                    } finally {
                        prodsLeft.decrementAndGet();
                        d4.countDown();
                    }
                }
            }, "p4b-dfu-prod-" + pid);
        }
        t4b[prodThreads] = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    b4.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    while (prodsLeft.get() > 0 || !VesselRuntime.pendingOptimizeTypes().isEmpty()) {
                        Set<Object> got = VesselRuntime.consumePendingOptimizeTypes();
                        if (!got.isEmpty()) {
                            verifyUnmodifiable(got, "p4b");
                            checkEq(2, got.size(), "p4b snapshot size never torn");
                            String prefix = null;
                            for (Object elem : got) {
                                String str = (String) elem;
                                int colon = str.indexOf(':');
                                String pfx = str.substring(0, colon);
                                if (prefix == null) {
                                    prefix = pfx;
                                } else {
                                    checkEq(prefix, pfx, "p4b snapshot never mixes two producers");
                                }
                            }
                            validSnapshots.incrementAndGet();
                            step("p4b sets received");
                        } else {
                            ensureNotAborted(fail4b, "p4b consumer");
                            Thread.yield();
                        }
                    }
                } catch (Throwable t) {
                    recordFailure(fail4b, t);
                } finally {
                    d4.countDown();
                }
            }
        }, "p4b-dfu-consumer");
        for (int i = 0; i < t4b.length; i++) {
            t4b[i].setDaemon(true);
            t4b[i].start();
        }
        awaitLatchOrFail(d4, "p4b-dfu", t4b, fail4b);
        checkEq((long) prodThreads * perProd, VesselRuntime.deferredOptimizeCount(), "p4b total deferred count");
        check(validSnapshots.get() > 0, "p4b observed valid snapshots");

        // Sub-phase 4c: dedupQuad / dedupShape canonicalization during active reload and cleanup after endReload.
        VesselRuntime.beginReload();
        check(VesselRuntime.isReloadActive(), "p4c reload active");
        check(VesselRuntime.hasRetainedPools(), "p4c hasRetainedPools true");
        int[] q1 = QUAD_TEMPLATES[7].clone();
        int[] q2 = QUAD_TEMPLATES[7].clone();
        int[] qc1 = VesselRuntime.dedupQuad(q1);
        int[] qc2 = VesselRuntime.dedupQuad(q2);
        check(qc1 == qc2, "p4c dedupQuad returns identical canonical reference");
        TestShape s1 = new TestShape(7, 42);
        TestShape s2 = new TestShape(7, 42);
        Object sc1 = VesselRuntime.dedupShape(s1);
        Object sc2 = VesselRuntime.dedupShape(s2);
        check(sc1 == sc2, "p4c dedupShape returns identical canonical reference");
        check(VesselRuntime.dedupHits() >= 2L, "p4c dedupHits incremented");
        check(VesselRuntime.bytesSaved() > 0L, "p4c bytesSaved > 0");
        VesselRuntime.endReload();
        VesselRuntime.endReload();
        assertVesselPoolsNull("p4c-after-endReload");

        int[] qOutside = QUAD_TEMPLATES[3].clone();
        check(VesselRuntime.dedupQuad(qOutside) == qOutside, "p4c dedupQuad passthrough outside reload");
        checkEq(0L, VesselRuntime.errorCount(), "p4 zero VesselRuntime errors");
        VesselRuntime.resetLazyDataFixerForTest();
        // Silence unused seed parameter via deterministic epoch check.
        check((seed ^ 1L) != seed, "p4 seed sanity");
    }

    // -------------------------------------------------------------------------
    // Phase 5: PlayerInvSync (256 players x 42 slots) + concurrent meta_id interning
    // -------------------------------------------------------------------------

    private static void phase5PlayerInvAndMetaIntern(final long seed) throws Exception {

        final int patchCount = 512;
        final int bloodCount = 256;
        final byte[][] jvmPatches = new byte[patchCount][];
        for (int i = 0; i < patchCount; i++) {
            jvmPatches[i] = encodeDamagePatch(i + 1);
        }
        final byte[][] bloodPatches = new byte[bloodCount][];
        for (int i = 0; i < bloodCount; i++) {
            bloodPatches[i] = encodeEnergyPatch(100_000 + i);
        }

        final ComponentInternBridge bridge = new ComponentInternBridge();
        final AtomicIntegerArray canonicalJvmIds = new AtomicIntegerArray(patchCount);
        final CyclicBarrier start = new CyclicBarrier(WORKER_THREADS);
        final CountDownLatch done = new CountDownLatch(WORKER_THREADS);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        Thread[] threads = new Thread[WORKER_THREADS];

        for (int t = 0; t < WORKER_THREADS; t++) {
            final int tid = t;
            threads[t] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                        Xorshift64 rng = new Xorshift64(seed ^ (tid * 0x9E3779B97F4A7C15L));
                        // Intern every JVM patch in a per-thread shuffled order.
                        int[] order = new int[patchCount];
                        for (int i = 0; i < patchCount; i++) {
                            order[i] = i;
                        }
                        for (int i = patchCount - 1; i > 0; i--) {
                            int j = rng.nextInt(i + 1);
                            int tmp = order[i];
                            order[i] = order[j];
                            order[j] = tmp;
                        }
                        for (int i = 0; i < patchCount; i++) {
                            int idx = order[i];
                            int id = bridge.internCanonical(jvmPatches[idx]);
                            check(ComponentInternBridge.isJvmMetaId(id), "p5 jvm meta_id in range: " + id);
                            int prev = canonicalJvmIds.get(idx);
                            if (prev == 0) {
                                if (!canonicalJvmIds.compareAndSet(idx, 0, id)) {
                                    checkEq(canonicalJvmIds.get(idx), id, "p5 concurrent meta_id match idx=" + idx);
                                }
                            } else {
                                checkEq(prev, id, "p5 meta_id consistent idx=" + idx);
                            }
                            byte[] raw = bridge.lookupBytes(id);
                            check(Arrays.equals(jvmPatches[idx], raw), "p5 lookupBytes matches idx=" + idx);
                            step("p5 patches interned");
                        }
                        // Exercise concurrent insertWithId on disjoint Blood-side IDs.
                        for (int i = 0; i < bloodCount; i++) {
                            int bloodId = ComponentInternBridge.BLOOD_META_ID_MIN + 1 + i;
                            check(
                                bridge.insertWithId(bloodId, bloodPatches[i], 0, bloodPatches[i].length),
                                "p5 concurrent insertWithId bloodId=" + Integer.toHexString(bloodId)
                            );
                        }
                        // Retain + release pairs on a few entries.
                        for (int i = 0; i < 64; i++) {
                            int id = canonicalJvmIds.get(rng.nextInt(patchCount));
                            check(bridge.retain(id), "p5 retain");
                            check(bridge.release(id), "p5 release");
                        }
                    } catch (Throwable ex) {
                        recordFailure(failure, ex);
                    } finally {
                        done.countDown();
                    }
                }
            }, "p5-meta-" + tid);
            threads[t].setDaemon(true);
            threads[t].start();
        }
        awaitLatchOrFail(done, "p5-meta-intern", threads, failure);

        // Verify exact refcounts and uniqueness of all assigned JVM meta_ids.
        Set<Integer> distinctJvmIds = new HashSet<Integer>(patchCount * 2);
        for (int i = 0; i < patchCount; i++) {
            int id = canonicalJvmIds.get(i);
            check(id > 0, "p5 jvm id assigned idx=" + i);
            check(distinctJvmIds.add(Integer.valueOf(id)), "p5 distinct jvm id idx=" + i);
            checkEq(WORKER_THREADS, bridge.refCount(id), "p5 exact refCount idx=" + i);
            checkEq(id, bridge.lookupIdByBytes(jvmPatches[i], 0, jvmPatches[i].length), "p5 reverse lookup idx=" + i);
        }
        checkEq(patchCount + bloodCount, bridge.size(), "p5 total interned entries");

        // Populate all 256 players x 42 slots in PlayerInvSync.
        PlayerInvSync inv = new PlayerInvSync();
        check(!inv.registerPlayer(0L), "p5 entityId 0 rejected");
        for (int p = 1; p <= PlayerInvSync.MAX_PLAYERS; p++) {
            check(
                inv.upsertPlayer(p, p * 17L, p * 31L, "player_" + p, (p % 3) - 1, p * 1.5, 64.0, -p * 0.5, 45.0f, -10.0f, p % 9, p & 3),
                "p5 upsert player " + p
            );
        }
        checkEq(PlayerInvSync.MAX_PLAYERS, inv.playerCount(), "p5 256 players tracked");
        check(!inv.registerPlayer(257L), "p5 257th player rejected");

        for (int p = 1; p <= PlayerInvSync.MAX_PLAYERS; p++) {
            final int pid = p;
            boolean changed = inv.syncInventory(pid, new PlayerInvSync.SlotReader() {
                @Override
                public void read(int slot, PlayerInvSync.MutableSlot out) {
                    int k = (pid * 43 + slot) % (patchCount + bloodCount + 1);
                    if (k == 0) {
                        out.clear();
                    } else if (k <= patchCount) {
                        out.set(1_000L + k, 1 + (slot % 64), 64, canonicalJvmIds.get(k - 1));
                    } else {
                        int bIdx = k - patchCount - 1;
                        out.set(2_000L + bIdx, 1 + (slot % 16), 16, ComponentInternBridge.BLOOD_META_ID_MIN + 1 + bIdx);
                    }
                }
            });
            check(changed, "p5 initial syncInventory changed p=" + p);
            int gen1 = inv.getInvGen(pid);
            // Repeat identical sync must not bump invGen.
            boolean again = inv.syncInventory(pid, new PlayerInvSync.SlotReader() {
                @Override
                public void read(int slot, PlayerInvSync.MutableSlot out) {
                    PlayerInvSync.MirrorStack cur = inv.getSlot(pid, slot);
                    out.set(cur.itemHash(), cur.count(), cur.maxStack(), cur.metaId());
                }
            });
            check(!again, "p5 no-op syncInventory false p=" + p);
            checkEq(gen1, inv.getInvGen(pid), "p5 invGen unchanged on no-op p=" + p);
        }

        // Full 256 x 42 snapshot encode/decode round-trip.
        PlayerInvSync mirror = new PlayerInvSync();
        byte[] snap = new byte[PlayerInvSync.PLAYER_SNAPSHOT_FULL_BYTES];
        for (int p = 1; p <= PlayerInvSync.MAX_PLAYERS; p++) {
            int written = inv.encodePlayerSnapshot(p, true, snap, 0);
            checkEq(PlayerInvSync.PLAYER_SNAPSHOT_FULL_BYTES, written, "p5 snap len p=" + p);
            check(mirror.decodePlayerSnapshot(snap, 0, written), "p5 decode snap p=" + p);
            checkEq(inv.getPlayerHeader(p).name(), mirror.getPlayerHeader(p).name(), "p5 name round-trip p=" + p);
            checkEq(inv.getInvGen(p), mirror.getInvGen(p), "p5 invGen round-trip p=" + p);
            for (int s = 0; s < PlayerInvSync.PLAYER_TOTAL_SLOTS; s++) {
                checkEq(inv.getSlot(p, s), mirror.getSlot(p, s), "p5 slot round-trip p=" + p + " s=" + s);
            }
        }

        // Command validation fail-closed checks.
        int validMeta = canonicalJvmIds.get(5);
        byte[] goodSlot = PlayerInvSync.encodeSetPlayerSlotCmd(10, 99, 555L, 42L, validMeta);
        PlayerInvSync.ValidatedCommand vGood = inv.validateCommandForTrackedPlayer(
            HostAbi.CMD_SET_PLAYER_SLOT, 42L, goodSlot, 0, goodSlot.length, bridge, null
        );
        check(vGood.isAccepted(), "p5 valid slot cmd accepted");
        checkEq(PlayerInvSync.DEFAULT_MAX_STACK, vGood.count(), "p5 count clamped to 64");

        byte[] badMeta = PlayerInvSync.encodeSetPlayerSlotCmd(10, 1, 555L, 42L, 0x7FFF9999);
        PlayerInvSync.ValidatedCommand vBadMeta = inv.validateCommandForTrackedPlayer(
            HostAbi.CMD_SET_PLAYER_SLOT, 42L, badMeta, 0, badMeta.length, bridge, null
        );
        check(!vBadMeta.isAccepted() && vBadMeta.rejectReason() == PlayerInvSync.RejectReason.UNKNOWN_META_ID, "p5 unknown meta rejected");

        byte[] badSlot = PlayerInvSync.encodeSetPlayerSlotCmd(41, 1, 555L, 42L, validMeta);
        PlayerInvSync.ValidatedCommand vBadSlot = inv.validateCommandForTrackedPlayer(
            HostAbi.CMD_SET_PLAYER_SLOT, 42L, badSlot, 0, badSlot.length, bridge, null
        );
        check(!vBadSlot.isAccepted() && vBadSlot.rejectReason() == PlayerInvSync.RejectReason.INVALID_SLOT, "p5 slot 41 rejected on SET_PLAYER_SLOT");

        byte[] carried = PlayerInvSync.encodeSetCarriedCmd(7, validMeta, 555L, 42L);
        PlayerInvSync.ValidatedCommand vCarried = inv.validateCommandForTrackedPlayer(
            HostAbi.CMD_SET_CARRIED, 42L, carried, 0, carried.length, bridge, null
        );
        check(vCarried.isAccepted() && vCarried.slot() == PlayerInvSync.PLAYER_CARRIED_SLOT, "p5 carried accepted");

        // Bounded ComponentInternBridge concurrent LRU eviction stress.
        final ComponentInternBridge small = new ComponentInternBridge(32, 4_096L);
        final CyclicBarrier eb = new CyclicBarrier(4);
        final CountDownLatch ed = new CountDownLatch(4);
        final AtomicReference<Throwable> efail = new AtomicReference<Throwable>();
        Thread[] ethreads = new Thread[4];
        for (int t = 0; t < 4; t++) {
            final int tid = t;
            ethreads[t] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        eb.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                        for (int i = 0; i < 400; i++) {
                            byte[] patch = encodeDamagePatch(tid * 1_000 + i + 1);
                            int id = small.internCanonical(patch);
                            if (id != ComponentInternBridge.META_ID_INVALID) {
                                small.release(id);
                            }
                            step("p5 patches released");
                            if ((i & 15) == 0) {
                                small.evictUnreferenced();
                            }
                        }
                    } catch (Throwable ex) {
                        recordFailure(efail, ex);
                    } finally {
                        ed.countDown();
                    }
                }
            }, "p5-evict-" + tid);
            ethreads[t].setDaemon(true);
            ethreads[t].start();
        }
        awaitLatchOrFail(ed, "p5-evict", ethreads, efail);
        small.evictUnreferenced();
        check(small.size() <= 32, "p5 bounded size <= 32");
        check(small.liveBytes() <= 4_096L, "p5 bounded liveBytes <= 4096");
        check(small.evictedCount() > 0L, "p5 evictions occurred");
    }

    // -------------------------------------------------------------------------
    // Phase 6: 8-concurrent-thread HostCoreRuntime lifecycle stress test
    // -------------------------------------------------------------------------

    private static void phase6EightThreadLifecycle(
        NativeBackend realBackend, Path tmpRoot, final long seed
    ) throws Exception {

        VesselRuntime.endReload();
        VesselRuntime.resetDedupCounters();
        VesselRuntime.resetLazyDataFixerForTest();
        VesselRuntime.resetErrorsForTest();

        final DelegatingMockBackend mock = new DelegatingMockBackend(realBackend);
        mock.hooksMask = HostAbi.HOOK_CLIENT_TICK
            | HostAbi.HOOK_SERVER_TICK
            | HostAbi.HOOK_FRAME_BEGIN
            | HostAbi.HOOK_WORLD_POST
            | HostAbi.HOOK_HUD_2D
            | HostAbi.HOOK_FRAME_END
            | HostAbi.HOOK_BLOCK_PLACE
            | HostAbi.HOOK_BLOCK_BREAK
            | HostAbi.HOOK_BLOCK_INTERACT
            | HostAbi.HOOK_SHUTDOWN;

        final HostDiagRing diag = new HostDiagRing(8_192, 50L);
        final HostCoreRuntime rt = new HostCoreRuntime(
            mock, tmpRoot.resolve("p6-rt"), HostAbi.MC_26_1_2, true, true, false,
            16_384L, 32_768L, 8_192L, diag
        );
        // 64 KiB ChunkIngestRing forces frequent WRAP_MARKER wrap-arounds.
        final OffHeapRegion chunkRing = rt.initChunkIngestRing(65_536L);
        check(rt.init(), "p6 init");
        check(rt.isSchemaHashVerified(), "p6 schema hash verified");
        checkEq(chunkRing.address(), rt.hostFrame().getLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "p6 chunk ring addr published");

        // Pre-register all 256 players.
        for (int p = 1; p <= PlayerInvSync.MAX_PLAYERS; p++) {
            check(rt.playerInvSync().registerPlayer(p), "p6 register player " + p);
        }
        checkEq(PlayerInvSync.MAX_PLAYERS, rt.playerInvSync().playerCount(), "p6 256 players registered");

        // Disjoint JVM and Blood component patches.
        final byte[][] jvmPatches = new byte[P6_JVM_META_COUNT][];
        final AtomicIntegerArray jvmMetaIds = new AtomicIntegerArray(P6_JVM_META_COUNT);
        for (int i = 0; i < P6_JVM_META_COUNT; i++) {
            jvmPatches[i] = encodeDamagePatch(10_000 + i);
        }
        final byte[][] bloodPatches = new byte[P6_BLOOD_META_COUNT][];
        for (int i = 0; i < P6_BLOOD_META_COUNT; i++) {
            bloodPatches[i] = encodeEnergyPatch(500_000 + i);
        }

        // Dimension tracking across eventContextLock.
        final AtomicInteger expectedServerDim = new AtomicInteger(SERVER_DIM_BASE);
        final AtomicInteger dimBleeds = new AtomicInteger();
        final AtomicInteger midChanges = new AtomicInteger();
        final AtomicReference<String> firstBleed = new AtomicReference<String>();
        rt.setClientDimension(CLIENT_DIM_BASE);

        mock.onDispatch = new DelegatingMockBackend.DispatchCallback() {
            @Override
            public int onDispatch(OffHeapRegion frame, long hookBit) {
                if (hookBit == HostAbi.HOOK_CLIENT_TICK
                    || hookBit == HostAbi.HOOK_FRAME_BEGIN
                    || hookBit == HostAbi.HOOK_WORLD_POST
                    || hookBit == HostAbi.HOOK_HUD_2D) {
                    int d1 = frame.getInt(HostAbi.HF_DIMENSION_ID);
                    int tracked = rt.clientDimension();
                    int d2 = frame.getInt(HostAbi.HF_DIMENSION_ID);
                    if (d1 != d2) {
                        midChanges.incrementAndGet();
                        firstBleed.compareAndSet(null, "p6 client mid change " + d1 + " -> " + d2);
                    }
                    if (!isClientDim(d1) || d1 != tracked) {
                        dimBleeds.incrementAndGet();
                        firstBleed.compareAndSet(null, "p6 client bleed d=" + d1 + " tracked=" + tracked);
                    }
                } else if (hookBit == HostAbi.HOOK_BLOCK_PLACE
                    || hookBit == HostAbi.HOOK_BLOCK_BREAK
                    || hookBit == HostAbi.HOOK_BLOCK_INTERACT) {
                    int d1 = frame.getInt(HostAbi.HF_DIMENSION_ID);
                    int exp = expectedServerDim.get();
                    int d2 = frame.getInt(HostAbi.HF_DIMENSION_ID);
                    if (d1 != d2) {
                        midChanges.incrementAndGet();
                        firstBleed.compareAndSet(null, "p6 server mid change " + d1 + " -> " + d2);
                    }
                    if (!isServerDim(d1) || d1 != exp) {
                        dimBleeds.incrementAndGet();
                        firstBleed.compareAndSet(null, "p6 server bleed d=" + d1 + " exp=" + exp);
                    }
                }
                return 0;
            }
        };

        // Listeners for clientCmd, serverCmd, and soundQueue.
        final AtomicInteger chatSeqExpected = new AtomicInteger();
        final AtomicInteger chatReceived = new AtomicInteger();
        final AtomicInteger execSeqExpected = new AtomicInteger();
        final AtomicInteger execReceived = new AtomicInteger();
        final AtomicInteger invCmdsAccepted = new AtomicInteger();
        final AtomicLong soundsPlayed = new AtomicLong();
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();

        rt.setClientCommandListener(new HostCoreRuntime.ClientCommandListener() {
            @Override
            public boolean onClientCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                if (opcode != HostAbi.CMD_CHAT) {
                    recordFailure(failure, new AssertionError("p6 unexpected client opcode=" + opcode));
                    return false;
                }
                checkEq(16, length, "p6 chat payload len");
                int magic = ComponentInternBridge.getI32Le(payload, offset);
                int seq = ComponentInternBridge.getI32Le(payload, offset + 4);
                int tag = ComponentInternBridge.getI32Le(payload, offset + 8);
                int sum = ComponentInternBridge.getI32Le(payload, offset + 12);
                int expSeq = chatSeqExpected.getAndIncrement();
                checkEq(CHAT_CMD_MAGIC, magic, "p6 chat magic");
                checkEq(expSeq, seq, "p6 chat FIFO seq");
                checkEq(mix32(magic, seq, tag), sum, "p6 chat checksum");
                chatReceived.incrementAndGet();
                return true;
            }
        });

        rt.setServerCommandListener(new HostCoreRuntime.ServerCommandListener() {
            @Override
            public void onValidatedInventoryCommand(PlayerInvSync.ValidatedCommand command) {
                check(command.isAccepted(), "p6 listener only sees accepted inv cmds");
                check(command.playerEntityId() >= 1L && command.playerEntityId() <= PlayerInvSync.MAX_PLAYERS, "p6 inv player range");
                if (command.metaId() != ComponentInternBridge.META_ID_EMPTY) {
                    check(rt.componentBridge().contains(command.metaId()), "p6 inv metaId exists");
                }
                invCmdsAccepted.incrementAndGet();
            }

            @Override
            public boolean onServerCommand(int opcode, int flags, byte[] payload, int offset, int length) {
                if (opcode != HostAbi.CMD_EXEC) {
                    recordFailure(failure, new AssertionError("p6 unexpected server opcode=" + opcode));
                    return false;
                }
                checkEq(16, length, "p6 exec payload len");
                int magic = ComponentInternBridge.getI32Le(payload, offset);
                int seq = ComponentInternBridge.getI32Le(payload, offset + 4);
                int tag = ComponentInternBridge.getI32Le(payload, offset + 8);
                int sum = ComponentInternBridge.getI32Le(payload, offset + 12);
                int expSeq = execSeqExpected.getAndIncrement();
                checkEq(EXEC_CMD_MAGIC, magic, "p6 exec magic");
                checkEq(expSeq, seq, "p6 exec FIFO seq");
                checkEq(mix32(magic, seq, tag), sum, "p6 exec checksum");
                execReceived.incrementAndGet();
                return true;
            }
        });

        final SoundCommandQueue.SoundDispatcher soundDispatcher = new SoundCommandQueue.SoundDispatcher() {
            @Override
            public SoundCommandQueue.DispatchResult dispatch(SoundCommandQueue.SoundCommand cmd) {
                long expHash = SOUND_HASH_SALT ^ (cmd.voiceId * 0x9E3779B97F4A7C15L);
                checkEq(expHash, cmd.soundHash, "p6 sound hash matches voiceId=" + cmd.voiceId);
                check(Float.isFinite(cmd.x) && Float.isFinite(cmd.y) && Float.isFinite(cmd.z), "p6 sound finite coords");
                check(cmd.category >= SoundCommandQueue.MIN_CATEGORY && cmd.category <= SoundCommandQueue.MAX_CATEGORY, "p6 sound category");
                check(cmd.volume >= SoundCommandQueue.MIN_VOLUME && cmd.volume <= SoundCommandQueue.MAX_VOLUME, "p6 sound volume");
                check(cmd.pitch >= SoundCommandQueue.MIN_PITCH && cmd.pitch <= SoundCommandQueue.MAX_PITCH, "p6 sound pitch");
                soundsPlayed.incrementAndGet();
                return SoundCommandQueue.DispatchResult.DISPATCHED;
            }
        };
        rt.setSoundPlayer(soundDispatcher);

        // Shared synchronization and completion state across the 8 threads.
        // serverDomainLock models the single authoritative server thread for non-thread-safe
        // WorldEventGate / PlayerInvSync / serverCmd scratch buffers (lock order:
        // serverDomainLock -> eventContextLock; client threads never touch serverDomainLock).
        final Object serverDomainLock = new Object();
        final CyclicBarrier start = new CyclicBarrier(WORKER_THREADS);
        final CountDownLatch done = new CountDownLatch(WORKER_THREADS);

        final AtomicBoolean clientTickDone = new AtomicBoolean();
        final AtomicBoolean clientTickExited = new AtomicBoolean();
        final AtomicBoolean renderDone = new AtomicBoolean();
        final AtomicBoolean serverTickDone = new AtomicBoolean();
        final AtomicBoolean chunkWorkerDone = new AtomicBoolean();
        final AtomicBoolean clientCmdProducerDone = new AtomicBoolean();
        final AtomicBoolean blockProducerDone = new AtomicBoolean();
        final AtomicBoolean reloaderDone = new AtomicBoolean();

        final AtomicInteger clientEventsPopped = new AtomicInteger();
        final AtomicInteger serverEventsPopped = new AtomicInteger();
        final AtomicInteger chunkSectionsRead = new AtomicInteger();
        final AtomicInteger expectedChatSent = new AtomicInteger();
        final AtomicInteger expectedRingSoundsSent = new AtomicInteger();
        final AtomicInteger expectedExecSent = new AtomicInteger();
        final AtomicInteger expectedInvSent = new AtomicInteger();
        final AtomicInteger directSoundsEnqueued = new AtomicInteger();
        final AtomicInteger diagSnapshotsChecked = new AtomicInteger();
        final AtomicInteger dfuConsumedCount = new AtomicInteger();
        final AtomicIntegerArray dfuSeenFlags = new AtomicIntegerArray(P6_RELOAD_CYCLES);

        // T1: client-tick (SOLE producer of rings.clientEvent, SOLE consumer of rings.clientCmd)
        Thread t1ClientTick = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    Xorshift64 rng = new Xorshift64(seed ^ 0x101L);
                    for (int i = 0; i < P6_CLIENT_TICKS; i++) {
                        int cDim = CLIENT_DIM_BASE + rng.nextInt(CLIENT_DIM_SPAN);
                        rt.setClientDimension(cDim);
                        int mods = i & 0x3F;
                        int sum = mix32(CLIENT_EV_MAGIC, i, mods);
                        while (rt.rings().clientEvent.freeBytes() < HostAbi.EVENT_RECORD_BYTES + DualSpscRing.RECORD_PREFIX_BYTES) {
                            ensureNotAborted(failure, "t1 wait clientEvent");
                            rt.drainClientCommands();
                            Thread.yield();
                        }
                        check(rt.pushClientEvent(HostAbi.EV_KEY, mods, i, CLIENT_EV_MAGIC, sum), "t1 pushClientEvent");
                        step("t1 client events sent");
                        rt.onClientTick();
                        if ((i & 3) == 0) {
                            rt.onFrameBegin();
                            rt.onWorldPost();
                        }
                    }
                    clientTickDone.set(true);
                    while (!clientCmdProducerDone.get() || !rt.rings().clientCmd.isEmpty()) {
                        ensureNotAborted(failure, "t1 drain clientCmd tail");
                        int n = rt.drainClientCommands();
                        if (n == 0) {
                            Thread.yield();
                        }
                    }
                } catch (Throwable t) {
                    recordFailure(failure, t);
                } finally {
                    clientTickDone.set(true);
                    clientTickExited.set(true);
                    done.countDown();
                }
            }
        }, "stress-client-tick");

        // T2: render (SOLE consumer of rings.clientEvent and ChunkIngestRing, onHud2d/onFrameEnd/onResize, dedup)
        Thread t2Render = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    byte[] evBuf = new byte[32];
                    int evSeq = 0;
                    int chunkSeq = 0;
                    ChunkIngestBridge.SectionRecord rec = ChunkIngestBridge.SectionRecord.preallocated();
                    int frames = 0;
                    while (!clientTickDone.get()
                        || !chunkWorkerDone.get()
                        || evSeq < P6_CLIENT_TICKS
                        || chunkSeq < P6_CHUNK_SECTIONS
                        || frames < P6_MIN_RENDER_FRAMES) {
                        ensureNotAborted(failure, "t2 render loop");
                        rt.onHud2d((frames & 15) * 0.0625f);
                        rt.onFrameEnd(null);
                        if ((frames & 63) == 0) {
                            rt.onResize(null, 800 + (frames & 255), 600 + ((frames >>> 2) & 127));
                        }
                        for (int k = 0; k < 64 && evSeq < P6_CLIENT_TICKS; k++) {
                            int len = rt.rings().clientEvent.tryPop(evBuf, 0, evBuf.length);
                            if (len < 0) {
                                break;
                            }
                            checkEq(HostAbi.EVENT_RECORD_BYTES, len, "t2 clientEvent len");
                            int kind = HostCoreRuntime.readU16Le(evBuf, 0);
                            int mods = HostCoreRuntime.readU16Le(evBuf, 2);
                            int seq = ComponentInternBridge.getI32Le(evBuf, 4);
                            int magic = ComponentInternBridge.getI32Le(evBuf, 8);
                            int sum = ComponentInternBridge.getI32Le(evBuf, 12);
                            checkEq(HostAbi.EV_KEY, kind, "t2 clientEvent kind");
                            checkEq(evSeq, seq, "t2 clientEvent FIFO seq");
                            checkEq(evSeq & 0x3F, mods, "t2 clientEvent mods");
                            checkEq(CLIENT_EV_MAGIC, magic, "t2 clientEvent magic");
                            checkEq(mix32(magic, seq, mods), sum, "t2 clientEvent checksum");
                            evSeq++;
                            step("t2 client events received");
                        }
                        for (int k = 0; k < 8 && chunkSeq < P6_CHUNK_SECTIONS; k++) {
                            if (!rt.readChunkSection(rec)) {
                                break;
                            }
                            verifyChunkSection(rec, chunkSeq);
                            chunkSeq++;
                            step("t2 chunk sections read");
                        }
                        // Concurrent VesselRuntime dedup against reloader.
                        int tpl = frames & 63;
                        int[] qOut = VesselRuntime.dedupQuad(QUAD_TEMPLATES[tpl].clone());
                        check(Arrays.equals(QUAD_TEMPLATES[tpl], qOut), "t2 dedupQuad contents");
                        TestShape sIn = new TestShape(tpl, tpl * 13);
                        Object sOut = VesselRuntime.dedupShape(sIn);
                        check(sOut instanceof TestShape && sIn.equals(sOut), "t2 dedupShape contents");
                        // Later frames only wait for other threads, so they are not progress.
                        if (frames++ < P6_MIN_RENDER_FRAMES) {
                            step("t2 frames");
                        }
                        if (clientTickDone.get() && chunkWorkerDone.get() && frames >= P6_MIN_RENDER_FRAMES) {
                            Thread.yield();
                        }
                    }
                    clientEventsPopped.set(evSeq);
                    chunkSectionsRead.set(chunkSeq);
                } catch (Throwable t) {
                    recordFailure(failure, t);
                } finally {
                    renderDone.set(true);
                    done.countDown();
                }
            }
        }, "stress-render");

        // T3: server-tick (onServerTick, PlayerInvSync 256x42, SOLE consumer of rings.serverEvent, DFU consumer)
        Thread t3ServerTick = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    Xorshift64 rng = new Xorshift64(seed ^ 0x303L);
                    byte[] evBuf = new byte[32];
                    byte[] invSnap = new byte[PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES];
                    int evSeq = 0;
                    int ticks = 0;
                    while (!blockProducerDone.get()
                        || !reloaderDone.get()
                        || evSeq < P6_BLOCK_EVENTS
                        || !rt.rings().serverCmd.isEmpty()
                        || !VesselRuntime.pendingOptimizeTypes().isEmpty()
                        || ticks < P6_MIN_SERVER_TICKS) {
                        ensureNotAborted(failure, "t3 server-tick loop");

                        // Drain serverEvent without holding serverDomainLock.
                        for (int k = 0; k < 64 && evSeq < P6_BLOCK_EVENTS; k++) {
                            int len = rt.rings().serverEvent.tryPop(evBuf, 0, evBuf.length);
                            if (len < 0) {
                                break;
                            }
                            checkEq(HostAbi.EVENT_RECORD_BYTES, len, "t3 serverEvent len");
                            int kind = HostCoreRuntime.readU16Le(evBuf, 0);
                            int mods = HostCoreRuntime.readU16Le(evBuf, 2);
                            int lo = ComponentInternBridge.getI32Le(evBuf, 4);
                            int hi = ComponentInternBridge.getI32Le(evBuf, 8);
                            int payload = ComponentInternBridge.getI32Le(evBuf, 12);
                            long pos = (lo & 0xFFFFFFFFL) | ((long) hi << 32);
                            checkEq(blockEventKindFor(evSeq), kind, "t3 serverEvent kind seq=" + evSeq);
                            checkEq(WorldEventGate.packInteractMods(evSeq % 6, (evSeq >>> 1) & 1, (evSeq & 4) != 0), mods, "t3 mods");
                            checkEq(uniqueBlockPos(evSeq), pos, "t3 pos seq=" + evSeq);
                            checkEq(WorldEventGate.packStatePayload(1 + (evSeq & 0x3FF), (evSeq >>> 4) & 0xFF), payload, "t3 payload");
                            evSeq++;
                            step("t3 server events received");
                        }

                        // Consume any deferred DFU set posted by T7.
                        Set<Object> dfu = VesselRuntime.consumePendingOptimizeTypes();
                        if (!dfu.isEmpty()) {
                            verifyUnmodifiable(dfu, "t3 dfu");
                            checkEq(1, dfu.size(), "t3 dfu singleton");
                            String label = (String) dfu.iterator().next();
                            check(label.startsWith("reload_dfu_"), "t3 dfu prefix: " + label);
                            int cycle = Integer.parseInt(label.substring("reload_dfu_".length()));
                            check(cycle >= 0 && cycle < P6_RELOAD_CYCLES, "t3 dfu cycle range: " + cycle);
                            checkEq(1, dfuSeenFlags.incrementAndGet(cycle), "t3 dfu cycle seen once: " + cycle);
                            dfuConsumedCount.incrementAndGet();
                        }

                        // Intern a JVM patch concurrently outside serverDomainLock.
                        int pIdx = rng.nextInt(P6_JVM_META_COUNT);
                        int metaId = internAndVerifyJvm(rt.componentBridge(), jvmPatches, jvmMetaIds, pIdx);

                        final int curTicks = ticks;
                        final int curMeta = metaId;
                        final int curPIdx = pIdx;
                        synchronized (serverDomainLock) {
                            rt.onServerTick();
                            int pid = 1 + (curTicks & 255);
                            int slot = ((curTicks >>> 8) + curTicks) % PlayerInvSync.PLAYER_TOTAL_SLOTS;
                            rt.playerInvSync().syncSlot(pid, slot, 5_000L + curPIdx, 1 + (curTicks & 63), 64, curMeta);
                            if ((curTicks & 7) == 0) {
                                rt.playerInvSync().syncInventory(pid, new PlayerInvSync.SlotReader() {
                                    @Override
                                    public void read(int s, PlayerInvSync.MutableSlot out) {
                                        if (((s + curTicks) & 3) == 0) {
                                            out.clear();
                                        } else {
                                            out.set(5_000L + ((curPIdx + s) & 255), 1 + (s % 64), 64, curMeta);
                                        }
                                    }
                                });
                            }
                            if ((curTicks & 31) == 0) {
                                int enc = rt.playerInvSync().encodeInventorySnapshot(pid, invSnap, 0);
                                checkEq(PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES, enc, "t3 inv snap bytes");
                            }
                        }
                        if (ticks++ < P6_MIN_SERVER_TICKS) {
                            step("t3 server ticks");
                        }
                        if ((ticks & 15) == 0) {
                            Thread.yield();
                        }
                    }
                    serverEventsPopped.set(evSeq);
                } catch (Throwable t) {
                    recordFailure(failure, t);
                } finally {
                    serverTickDone.set(true);
                    done.countDown();
                }
            }
        }, "stress-server-tick");

        // T4: chunk-worker (SOLE producer of ChunkIngestRing and rings.diag, concurrent dedup & intern)
        Thread t4ChunkWorker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    Xorshift64 rng = new Xorshift64(seed ^ 0x404L);
                    ChunkScratch scratch = new ChunkScratch();
                    int diagSent = 0;
                    for (int seq = 0; seq < P6_CHUNK_SECTIONS; seq++) {
                        prepareChunkSection(scratch, seq);
                        while (!writePreparedChunkSection(chunkRing, scratch, seq)) {
                            ensureNotAborted(failure, "t4 writeChunkSection seq=" + seq);
                            Thread.yield();
                        }
                        // Push 3 structured diag records per section.
                        for (int d = 0; d < 3 && diagSent < P6_NATIVE_DIAGS; d++) {
                            HostDiagRing.Severity sev = (diagSent & 7) == 0
                                ? HostDiagRing.Severity.WARN
                                : HostDiagRing.Severity.INFO;
                            byte[] rawDiag = HostCoreRuntime.encodeNativeDiagRecord(
                                sev, diagSent & 15, "CHUNK_OK_" + (diagSent & 31), "m=" + diagSent
                            );
                            while (!rt.rings().diag.tryPush(rawDiag)) {
                                ensureNotAborted(failure, "t4 push diag " + diagSent);
                                Thread.yield();
                            }
                            diagSent++;
                            step("t4 diagnostics sent");
                        }
                        if ((seq & 3) == 0) {
                            internAndVerifyJvm(rt.componentBridge(), jvmPatches, jvmMetaIds, rng.nextInt(P6_JVM_META_COUNT));
                            int tpl = seq & 63;
                            int[] qOut = VesselRuntime.dedupQuad(QUAD_TEMPLATES[tpl].clone());
                            check(Arrays.equals(QUAD_TEMPLATES[tpl], qOut), "t4 dedupQuad contents");
                        }
                    }
                    while (diagSent < P6_NATIVE_DIAGS) {
                        byte[] rawDiag = HostCoreRuntime.encodeNativeDiagRecord(
                            HostDiagRing.Severity.INFO, diagSent & 15, "CHUNK_TAIL", "m=" + diagSent
                        );
                        while (!rt.rings().diag.tryPush(rawDiag)) {
                            ensureNotAborted(failure, "t4 push diag tail " + diagSent);
                            Thread.yield();
                        }
                        diagSent++;
                        step("t4 diagnostics sent");
                    }
                } catch (Throwable t) {
                    recordFailure(failure, t);
                } finally {
                    chunkWorkerDone.set(true);
                    done.countDown();
                }
            }
        }, "stress-chunk-worker");

        // T5: sound (SOLE producer of rings.clientCmd + concurrent direct SoundCommandQueue enqueue/drain)
        Thread t5Sound = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    Xorshift64 rng = new Xorshift64(seed ^ 0x505L);
                    byte[] soundPayload = new byte[SoundCommandQueue.CMD_SOUND_BYTES];
                    byte[] chatPayload = new byte[16];
                    int chatSeq = 0;
                    int ringSounds = 0;
                    int directDone = 0;
                    for (int i = 0; i < P6_CLIENT_CMDS; i++) {
                        byte[] rec;
                        if ((i & 3) == 0) {
                            int tag = rng.nextInt(100_000);
                            ComponentInternBridge.putI32Le(chatPayload, 0, CHAT_CMD_MAGIC);
                            ComponentInternBridge.putI32Le(chatPayload, 4, chatSeq);
                            ComponentInternBridge.putI32Le(chatPayload, 8, tag);
                            ComponentInternBridge.putI32Le(chatPayload, 12, mix32(CHAT_CMD_MAGIC, chatSeq, tag));
                            rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_CHAT, 0, chatPayload, 0, 16);
                            chatSeq++;
                        } else {
                            long voiceId = 1_000_000L + i;
                            long hash = SOUND_HASH_SALT ^ (voiceId * 0x9E3779B97F4A7C15L);
                            int opcode = (i & 1) == 0 ? HostAbi.CMD_SOUND : HostAbi.CMD_PLAY_SOUND_OGG;
                            int flags = SoundCommandQueue.packFlags(
                                (i & 8) != 0, (i & 16) != 0, false, (i & 32) != 0, i % 10
                            );
                            SoundCommandQueue.encodePayload(
                                hash, voiceId, (i % 100) * 0.5f, 64.0f, -(i % 100) * 0.25f, 1.0f, 1.0f,
                                soundPayload, 0
                            );
                            rec = HostCoreRuntime.encodeCommandRecord(opcode, flags, soundPayload, 0, soundPayload.length);
                            ringSounds++;
                        }
                        while (!rt.rings().clientCmd.tryPush(rec)) {
                            ensureNotAborted(failure, "t5 push clientCmd " + i);
                            rt.soundQueue().drain(soundDispatcher, 16);
                            Thread.yield();
                        }
                        step("t5 client commands sent");
                        if (directDone < P6_DIRECT_SOUNDS && (i & 1) == 0) {
                            long voiceId = 9_000_000L + directDone;
                            long hash = SOUND_HASH_SALT ^ (voiceId * 0x9E3779B97F4A7C15L);
                            int flags = SoundCommandQueue.packFlags(false, false, false, true, directDone % 10);
                            SoundCommandQueue.encodePayload(hash, voiceId, 0.0f, 0.0f, 0.0f, 0.75f, 1.25f, soundPayload, 0);
                            if (rt.soundQueue().enqueue(SoundCommandQueue.CMD_SOUND, flags, soundPayload, 0, soundPayload.length)) {
                                directSoundsEnqueued.incrementAndGet();
                            }
                            directDone++;
                        }
                        if (rt.soundQueue().size() > 64) {
                            rt.soundQueue().drain(soundDispatcher, 32);
                        }
                        if ((i & 31) == 0) {
                            internAndVerifyJvm(rt.componentBridge(), jvmPatches, jvmMetaIds, rng.nextInt(P6_JVM_META_COUNT));
                        }
                    }
                    expectedChatSent.set(chatSeq);
                    expectedRingSoundsSent.set(ringSounds);
                    rt.soundQueue().drain(soundDispatcher, SoundCommandQueue.CAPACITY);
                } catch (Throwable t) {
                    recordFailure(failure, t);
                } finally {
                    clientCmdProducerDone.set(true);
                    done.countDown();
                }
            }
        }, "stress-sound");

        // T6: block-event-producer (SOLE producer of rings.serverEvent and rings.serverCmd)
        Thread t6BlockProducer = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    Xorshift64 rng = new Xorshift64(seed ^ 0x606L);
                    final long evNeed = HostAbi.EVENT_RECORD_BYTES + DualSpscRing.RECORD_PREFIX_BYTES;

                    // First push all 128 Blood-side CMD_COMPONENT_INTERN records (FIFO before inv cmds).
                    for (int i = 0; i < P6_BLOOD_META_COUNT; i++) {
                        int bloodId = ComponentInternBridge.BLOOD_META_ID_MIN + 1 + i;
                        byte[] payload = HostCoreRuntime.encodeComponentInternPayload(bloodId, 0, bloodPatches[i]);
                        byte[] rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_COMPONENT_INTERN, 0, payload, 0, payload.length);
                        while (!rt.rings().serverCmd.tryPush(rec)) {
                            ensureNotAborted(failure, "t6 push blood intern " + i);
                            Thread.yield();
                        }
                    }

                    byte[] execPayload = new byte[16];
                    int execSeq = 0;
                    int invSent = 0;
                    int srvCmdSent = 0;

                    for (int i = 0; i < P6_BLOCK_EVENTS; i++) {
                        while (rt.rings().serverEvent.freeBytes() < evNeed) {
                            ensureNotAborted(failure, "t6 wait serverEvent " + i);
                            Thread.yield();
                        }
                        int kind = blockEventKindFor(i);
                        int dim = SERVER_DIM_BASE + rng.nextInt(SERVER_DIM_SPAN);
                        int face = i % 6;
                        int hand = (i >>> 1) & 1;
                        boolean sneaking = (i & 4) != 0;
                        int defId = 1 + (i & 0x3FF);
                        int meta = (i >>> 4) & 0xFF;
                        long pos = uniqueBlockPos(i);
                        synchronized (serverDomainLock) {
                            expectedServerDim.set(dim);
                            rt.onBlockEvent(
                                false, false, kind, 1L + (i & 255), dim,
                                pos, face, defId, meta, hand, sneaking, null
                            );
                        }

                        if (srvCmdSent < P6_SERVER_CMDS && (i & 3) == 0) {
                            byte[] rec;
                            int mod = srvCmdSent & 3;
                            long pid = 1L + rng.nextInt(PlayerInvSync.MAX_PLAYERS);
                            int bloodMeta = (srvCmdSent & 4) == 0
                                ? ComponentInternBridge.META_ID_EMPTY
                                : (ComponentInternBridge.BLOOD_META_ID_MIN + 1 + rng.nextInt(P6_BLOOD_META_COUNT));
                            if (mod == 0) {
                                int tag = rng.nextInt(100_000);
                                ComponentInternBridge.putI32Le(execPayload, 0, EXEC_CMD_MAGIC);
                                ComponentInternBridge.putI32Le(execPayload, 4, execSeq);
                                ComponentInternBridge.putI32Le(execPayload, 8, tag);
                                ComponentInternBridge.putI32Le(execPayload, 12, mix32(EXEC_CMD_MAGIC, execSeq, tag));
                                rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_EXEC, 0, execPayload, 0, 16);
                                execSeq++;
                            } else if (mod == 1) {
                                byte[] p = PlayerInvSync.encodeSetPlayerSlotCmd(
                                    rng.nextInt(PlayerInvSync.PLAYER_INV_SLOTS), 1 + rng.nextInt(64),
                                    7_000L + (srvCmdSent & 63), pid, bloodMeta
                                );
                                rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_PLAYER_SLOT, 0, p, 0, p.length);
                                invSent++;
                            } else if (mod == 2) {
                                byte[] p = PlayerInvSync.encodeSetCarriedCmd(
                                    1 + rng.nextInt(64), bloodMeta, 7_100L + (srvCmdSent & 63), pid
                                );
                                rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_SET_CARRIED, 0, p, 0, p.length);
                                invSent++;
                            } else {
                                byte[] p = PlayerInvSync.encodeDropItemCmd(
                                    1 + rng.nextInt(16), bloodMeta, 7_200L + (srvCmdSent & 63), pid
                                );
                                rec = HostCoreRuntime.encodeCommandRecord(HostAbi.CMD_DROP_ITEM, 0, p, 0, p.length);
                                invSent++;
                            }
                            while (!rt.rings().serverCmd.tryPush(rec)) {
                                ensureNotAborted(failure, "t6 push serverCmd " + srvCmdSent);
                                Thread.yield();
                            }
                            srvCmdSent++;
                        }
                        step("t6 block events sent");
                        if ((i & 63) == 0) {
                            internAndVerifyJvm(rt.componentBridge(), jvmPatches, jvmMetaIds, rng.nextInt(P6_JVM_META_COUNT));
                        }
                    }
                    expectedExecSent.set(execSeq);
                    expectedInvSent.set(invSent);
                } catch (Throwable t) {
                    recordFailure(failure, t);
                } finally {
                    blockProducerDone.set(true);
                    done.countDown();
                }
            }
        }, "stress-block-event-producer");

        // T7: resource-reloader (beginResourceReload / endResourceReload, dedup, bumpRendererEpoch, DFU defer)
        Thread t7Reloader = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    Xorshift64 rng = new Xorshift64(seed ^ 0x707L);
                    for (int cycle = 0; cycle < P6_RELOAD_CYCLES; cycle++) {
                        rt.beginResourceReload();
                        for (int k = 0; k < 16; k++) {
                            int tpl = (cycle + k) & 63;
                            int[] q = VesselRuntime.dedupQuad(QUAD_TEMPLATES[tpl].clone());
                            check(Arrays.equals(QUAD_TEMPLATES[tpl], q), "t7 dedupQuad");
                            TestShape s = new TestShape(tpl, tpl * 13);
                            Object so = VesselRuntime.dedupShape(s);
                            check(so instanceof TestShape && s.equals(so), "t7 dedupShape");
                        }
                        VesselRuntime.bumpRendererEpoch();
                        CompletableFuture<Void> fut = VesselRuntime.deferDataFixerOptimize(
                            Collections.singleton("reload_dfu_" + cycle)
                        );
                        check(fut != null && fut.isDone(), "t7 defer DFU completed future");
                        while (dfuConsumedCount.get() < cycle + 1) {
                            ensureNotAborted(failure, "t7 wait DFU consumed cycle=" + cycle);
                            Thread.yield();
                        }
                        rt.endResourceReload();
                        step("t7 reload cycles");
                        internAndVerifyJvm(rt.componentBridge(), jvmPatches, jvmMetaIds, rng.nextInt(P6_JVM_META_COUNT));
                    }
                } catch (Throwable t) {
                    recordFailure(failure, t);
                } finally {
                    rt.endResourceReload();
                    reloaderDone.set(true);
                    done.countDown();
                }
            }
        }, "stress-resource-reloader");

        // T8: diagnostic-reader (drainNativeDiag, HostDiagRing snapshot/snapshotSince/toJson, toStatusJson)
        Thread t8DiagReader = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    long sinceSeq = 1L;
                    int iter = 0;
                    int heartbeats = 0;
                    while (!(clientTickExited.get()
                        && renderDone.get()
                        && serverTickDone.get()
                        && chunkWorkerDone.get()
                        && clientCmdProducerDone.get()
                        && blockProducerDone.get()
                        && reloaderDone.get()
                        && rt.rings().diag.isEmpty())) {
                        ensureNotAborted(failure, "t8 diag reader loop");
                        rt.drainNativeDiag();
                        List<HostDiagRing.Entry> delta = diag.snapshotSince(sinceSeq);
                        long prevSeq = sinceSeq - 1L;
                        for (int i = 0; i < delta.size(); i++) {
                            HostDiagRing.Entry e = delta.get(i);
                            check(e.seq() > prevSeq, "t8 diag seq strictly increasing");
                            check(e.severity() != null && e.code() != null && e.message() != null, "t8 diag fields non-null");
                            check(!FORBIDDEN_DIAG_CODES.contains(e.code()), "t8 forbidden diag code: " + e);
                            prevSeq = e.seq();
                        }
                        sinceSeq = prevSeq + 1L;
                        check(diag.size() <= diag.capacity(), "t8 diag size <= capacity");
                        if ((iter & 31) == 0) {
                            String dj = diag.toJsonSince(Math.max(1L, sinceSeq - 8L));
                            check(dj.startsWith("{\"capacity\":") && dj.endsWith("]}"), "t8 diag json framing");
                            String sj = rt.toStatusJson();
                            check(sj.startsWith("{\"ok\":true") && sj.endsWith("}"), "t8 status json framing");
                            diagSnapshotsChecked.incrementAndGet();
                        }
                        if ((iter & 63) == 0 && heartbeats < 256) {
                            diag.info("READER_HB", "hb=" + heartbeats);
                            heartbeats++;
                        }
                        iter++;
                        Thread.yield();
                    }
                } catch (Throwable t) {
                    recordFailure(failure, t);
                } finally {
                    done.countDown();
                }
            }
        }, "stress-diagnostic-reader");

        Thread[] all = new Thread[] {
            t1ClientTick, t2Render, t3ServerTick, t4ChunkWorker,
            t5Sound, t6BlockProducer, t7Reloader, t8DiagReader
        };
        for (int i = 0; i < all.length; i++) {
            all[i].setDaemon(true);
            all[i].start();
        }
        awaitLatchOrFail(done, "p6-8thread", all, failure);

        // Final reload close and drain.
        rt.endResourceReload();
        assertVesselPoolsNull("p6-after-endReload");

        rt.drainClientCommands();
        rt.drainServerCommands();
        rt.drainNativeDiag();
        while (!rt.soundQueue().isEmpty()) {
            rt.soundQueue().drain(soundDispatcher, SoundCommandQueue.CAPACITY);
        }

        // Verify all 5 rings, ChunkIngestRing, dimension isolation, DFU, sounds, players, and diagnostics.
        checkEq(P6_CLIENT_TICKS, clientEventsPopped.get(), "p6 all client events popped");
        checkEq(P6_BLOCK_EVENTS, serverEventsPopped.get(), "p6 all server events popped");
        checkEq(0L, rt.rings().clientEvent.dropped(), "p6 clientEvent zero drops");
        checkEq(0L, rt.rings().serverEvent.dropped(), "p6 serverEvent zero drops");
        check(rt.rings().clientEvent.isEmpty(), "p6 clientEvent empty");
        check(rt.rings().serverEvent.isEmpty(), "p6 serverEvent empty");
        check(rt.rings().clientCmd.isEmpty(), "p6 clientCmd empty");
        check(rt.rings().serverCmd.isEmpty(), "p6 serverCmd empty");
        check(rt.rings().diag.isEmpty(), "p6 diag ring empty");
        check(ChunkIngestBridge.isEmpty(chunkRing), "p6 chunkIngestRing empty");

        checkEq(P6_CHUNK_SECTIONS, chunkSectionsRead.get(), "p6 all chunk sections verified");
        check(ChunkIngestBridge.head(chunkRing) > 65_536L * 10L, "p6 chunkIngestRing wrapped >= 10 times");
        checkEq(expectedChatSent.get(), chatReceived.get(), "p6 all CMD_CHAT received");
        checkEq(expectedExecSent.get(), execReceived.get(), "p6 all CMD_EXEC received");
        checkEq(expectedInvSent.get(), invCmdsAccepted.get(), "p6 all inventory cmds accepted");

        long totalSoundAttempted = (long) expectedRingSoundsSent.get() + P6_DIRECT_SOUNDS;
        SoundCommandQueue sq = rt.soundQueue();
        checkEq(0L, sq.getRejectedCount(), "p6 sound rejected == 0");
        checkEq(0L, sq.getFailedCount(), "p6 sound failed == 0");
        checkEq(0L, sq.getDroppedNoContextCount(), "p6 sound droppedNoContext == 0");
        checkEq(soundsPlayed.get(), sq.getDispatchedCount(), "p6 sound dispatched matches callback");
        checkEq(totalSoundAttempted, sq.getDispatchedCount() + sq.getDroppedCount(), "p6 sound conservation");
        check(sq.getDispatchedCount() > 0L, "p6 sounds actually dispatched");
        check(directSoundsEnqueued.get() > 0, "p6 direct sounds enqueued");

        checkEq(P6_RELOAD_CYCLES, dfuConsumedCount.get(), "p6 all deferred DFU sets consumed");
        checkEq((long) P6_RELOAD_CYCLES, VesselRuntime.deferredOptimizeCount(), "p6 DFU deferred count");
        check(VesselRuntime.pendingOptimizeTypes().isEmpty(), "p6 DFU pending empty");
        for (int c = 0; c < P6_RELOAD_CYCLES; c++) {
            checkEq(1, dfuSeenFlags.get(c), "p6 DFU cycle exactly once: " + c);
        }

        checkEq(0, dimBleeds.get(), "p6 zero HF_DIMENSION_ID bleed (" + firstBleed.get() + ")");
        checkEq(0, midChanges.get(), "p6 zero mid-dispatch dim change (" + firstBleed.get() + ")");
        checkEq(rt.clientDimension(), rt.hostFrame().getInt(HostAbi.HF_DIMENSION_ID), "p6 final HF_DIMENSION_ID == clientDim");
        checkEq(0L, VesselRuntime.errorCount(), "p6 zero VesselRuntime errors");
        check(VesselRuntime.dedupHits() > 0L, "p6 VesselRuntime had dedup hits");

        // Verify all 256 players & 42 slots remain valid with valid meta_ids.
        checkEq(PlayerInvSync.MAX_PLAYERS, rt.playerInvSync().playerCount(), "p6 256 players intact");
        for (int p = 1; p <= PlayerInvSync.MAX_PLAYERS; p++) {
            check(rt.playerInvSync().hasPlayer(p), "p6 player exists " + p);
            for (int s = 0; s < PlayerInvSync.PLAYER_TOTAL_SLOTS; s++) {
                PlayerInvSync.MirrorStack st = rt.playerInvSync().getSlot(p, s);
                check(st != null, "p6 slot non-null");
                if (!st.isEmpty()) {
                    check(st.count() > 0 && st.count() <= st.maxStack(), "p6 valid slot count p=" + p + " s=" + s);
                    if (st.metaId() != ComponentInternBridge.META_ID_EMPTY) {
                        check(rt.componentBridge().contains(st.metaId()), "p6 slot metaId valid p=" + p + " s=" + s);
                    }
                }
            }
        }
        // Verify all 128 Blood meta_ids were inserted via CMD_COMPONENT_INTERN.
        for (int i = 0; i < P6_BLOOD_META_COUNT; i++) {
            int bloodId = ComponentInternBridge.BLOOD_META_ID_MIN + 1 + i;
            check(Arrays.equals(bloodPatches[i], rt.componentBridge().lookupBytes(bloodId)), "p6 blood meta intact " + i);
        }

        // Verify full diagnostic ring snapshot.
        List<HostDiagRing.Entry> allDiags = diag.snapshot();
        check(allDiags.size() >= P6_NATIVE_DIAGS, "p6 all native diag records present: " + allDiags.size());
        long prevSeq = 0L;
        for (int i = 0; i < allDiags.size(); i++) {
            HostDiagRing.Entry e = allDiags.get(i);
            check(e.seq() > prevSeq, "p6 final diag seq monotonic");
            check(!FORBIDDEN_DIAG_CODES.contains(e.code()), "p6 final forbidden diag code: " + e);
            prevSeq = e.seq();
        }
        String fullJson = diag.toJson();
        check(fullJson.startsWith("{\"capacity\":") && fullJson.endsWith("]}"), "p6 full diag json valid");
        check(diagSnapshotsChecked.get() > 0, "p6 reader verified live snapshots");
        checkEq(0L, diag.totalDropped(), "p6 audit diag ring had zero evictions");
        System.out.println(
            "  [p6] blockEvents=" + serverEventsPopped.get()
                + " clientEvents=" + clientEventsPopped.get()
                + " chunks=" + chunkSectionsRead.get()
                + " chunkWraps=" + (ChunkIngestBridge.head(chunkRing) / 65_536L)
                + " soundsPlayed=" + sq.getDispatchedCount()
                + " soundsDropped=" + sq.getDroppedCount()
                + " invCmds=" + invCmdsAccepted.get()
                + " dfuConsumed=" + dfuConsumedCount.get()
                + " diags=" + allDiags.size()
                + " bleeds=" + dimBleeds.get()
        );

        // Open a reload window right before shutdown to verify shutdown closes it cleanly.
        rt.beginResourceReload();
        check(VesselRuntime.isReloadActive(), "p6 reload active before shutdown");
        runEightThreadShutdown(rt, "p6-shutdown");
        rt.shutdown();
        check(rt.isShutdown(), "p6 isShutdown true");
        check(!rt.isInitialized(), "p6 isInitialized false");
        checkEq(1, mock.shutdownCalls.get(), "p6 backend.shutdown called once");
        checkEq(0L, rt.activeHooksMask(), "p6 activeHooksMask cleared");
        check(rt.chunkIngestRingIfAllocated() == null, "p6 chunkIngestRing cleared");
        checkEq(0L, rt.hostFrame().getLong(HostAbi.HF_MAIN_CHUNK_BUF_ADDR), "p6 HF_MAIN_CHUNK_BUF_ADDR cleared");
        check(!rt.ensureServerInitialized(), "p6 ensureServerInitialized false after shutdown");
        assertVesselPoolsNull("p6-after-shutdown");
        boolean threwAfterShutdown = false;
        try {
            rt.initChunkIngestRing(4_096L);
        } catch (IllegalStateException expected) {
            threwAfterShutdown = true;
        }
        check(threwAfterShutdown, "p6 initChunkIngestRing rejected after shutdown");
    }

    // -------------------------------------------------------------------------
    // Phase 7: Raw DualDomainRings (all 5) tiny wrap + overflow & HostDiagRing eviction
    // -------------------------------------------------------------------------

    private static void phase7FiveRingWrapAndDiagEvict(NativeBackend realBackend, final long seed) throws Exception {

        DualSpscRing.DualDomainRings rings = DualSpscRing.DualDomainRings.allocate(realBackend, 256L, 256L, 128L);
        final DualSpscRing[] arr = new DualSpscRing[] {
            rings.clientEvent, rings.serverEvent, rings.clientCmd, rings.serverCmd, rings.diag
        };
        final int recordsPerRing = 20_000;
        final CyclicBarrier start = new CyclicBarrier(arr.length * 2);
        final CountDownLatch done = new CountDownLatch(arr.length * 2);
        final AtomicReference<Throwable> failure = new AtomicReference<Throwable>();
        final AtomicIntegerArray pushed = new AtomicIntegerArray(arr.length);
        final AtomicIntegerArray dropped = new AtomicIntegerArray(arr.length);
        final AtomicIntegerArray popped = new AtomicIntegerArray(arr.length);
        final AtomicBoolean[] prodDone = new AtomicBoolean[arr.length];
        Thread[] threads = new Thread[arr.length * 2];

        for (int r = 0; r < arr.length; r++) {
            final int idx = r;
            final String poppedStep = "p7 records popped from ring " + idx;
            final DualSpscRing ring = arr[r];
            prodDone[r] = new AtomicBoolean();
            final AtomicBoolean pd = prodDone[r];
            threads[r * 2] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                        Xorshift64 rng = new Xorshift64(seed ^ ((idx + 1L) * 0xBF58476D1CE4E5B9L));
                        byte[] buf = new byte[64];
                        int ok = 0;
                        int drop = 0;
                        for (int i = 0; i < recordsPerRing; i++) {
                            int len = rng.nextInt(57);
                            if (len >= 8) {
                                ComponentInternBridge.putI32Le(buf, 0, i);
                                for (int b = 4; b < len - 4; b++) {
                                    buf[b] = (byte) (i * 31 + b + idx * 17);
                                }
                                ComponentInternBridge.putI32Le(buf, len - 4, mix32(idx, i, len));
                            } else {
                                for (int b = 0; b < len; b++) {
                                    buf[b] = (byte) (0xA5 ^ (idx + b));
                                }
                            }
                            if (ring.tryPush(buf, 0, len)) {
                                ok++;
                            } else {
                                drop++;
                            }
                        }
                        pushed.set(idx, ok);
                        dropped.set(idx, drop);
                    } catch (Throwable t) {
                        recordFailure(failure, t);
                    } finally {
                        pd.set(true);
                        done.countDown();
                    }
                }
            }, "p7-prod-" + idx);

            threads[r * 2 + 1] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        start.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                        byte[] buf = new byte[64];
                        int gotCount = 0;
                        int lastSeq = -1;
                        while (!pd.get() || !ring.isEmpty()) {
                            int len = ring.tryPop(buf, 0, buf.length);
                            if (len < 0) {
                                ensureNotAborted(failure, "p7-cons-" + idx);
                                Thread.yield();
                                continue;
                            }
                            check(len >= 0 && len <= 56, "p7 len range ring=" + idx + " len=" + len);
                            if (len >= 8) {
                                int seq = ComponentInternBridge.getI32Le(buf, 0);
                                check(seq > lastSeq, "p7 monotonic seq ring=" + idx + " seq=" + seq + " last=" + lastSeq);
                                int sum = ComponentInternBridge.getI32Le(buf, len - 4);
                                checkEq(mix32(idx, seq, len), sum, "p7 checksum ring=" + idx + " seq=" + seq);
                                for (int b = 4; b < len - 4; b++) {
                                    checkEq((byte) (seq * 31 + b + idx * 17), buf[b], "p7 byte ring=" + idx);
                                }
                                lastSeq = seq;
                            } else {
                                for (int b = 0; b < len; b++) {
                                    checkEq((byte) (0xA5 ^ (idx + b)), buf[b], "p7 short byte ring=" + idx);
                                }
                            }
                            gotCount++;
                            step(poppedStep);
                        }
                        popped.set(idx, gotCount);
                    } catch (Throwable t) {
                        recordFailure(failure, t);
                    } finally {
                        done.countDown();
                    }
                }
            }, "p7-cons-" + idx);
        }
        for (int i = 0; i < threads.length; i++) {
            threads[i].setDaemon(true);
            threads[i].start();
        }
        awaitLatchOrFail(done, "p7-5rings", threads, failure);

        for (int r = 0; r < arr.length; r++) {
            checkEq(recordsPerRing, pushed.get(r) + dropped.get(r), "p7 total ring=" + r);
            checkEq((long) dropped.get(r), arr[r].dropped(), "p7 dropped counter ring=" + r);
            checkEq(pushed.get(r), popped.get(r), "p7 popped == pushed ring=" + r);
            check(arr[r].isEmpty(), "p7 ring empty ring=" + r);
        }

        // Tiny HostDiagRing (capacity 32) wrap-around eviction under 4 concurrent threads.
        final HostDiagRing tinyDiag = new HostDiagRing(32, 0L);
        final CyclicBarrier db = new CyclicBarrier(4);
        final CountDownLatch dd = new CountDownLatch(4);
        final AtomicReference<Throwable> dfail = new AtomicReference<Throwable>();
        Thread[] dt = new Thread[4];
        for (int t = 0; t < 4; t++) {
            final int tid = t;
            dt[t] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        db.await(PHASE_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                        for (int i = 0; i < 500; i++) {
                            tinyDiag.info("T" + tid, tid, "msg-" + i);
                            step("p7 diagnostics recorded");
                            if ((i & 7) == 0) {
                                List<HostDiagRing.Entry> snap = tinyDiag.snapshot();
                                check(snap.size() <= 32, "p7 tinyDiag size <= 32");
                                long prev = 0L;
                                for (int k = 0; k < snap.size(); k++) {
                                    long s = snap.get(k).seq();
                                    check(s > prev, "p7 tinyDiag seq strictly increasing");
                                    prev = s;
                                }
                            }
                        }
                    } catch (Throwable ex) {
                        recordFailure(dfail, ex);
                    } finally {
                        dd.countDown();
                    }
                }
            }, "p7-diag-" + tid);
            dt[t].setDaemon(true);
            dt[t].start();
        }
        awaitLatchOrFail(dd, "p7-diag", dt, dfail);
        checkEq(2_000L, tinyDiag.totalRecorded(), "p7 tinyDiag totalRecorded");
        checkEq(32, tinyDiag.size(), "p7 tinyDiag retained size");
        checkEq(2_000L - 32L, tinyDiag.totalDropped(), "p7 tinyDiag evicted count");
    }

    // -------------------------------------------------------------------------
    // Chunk section deterministic generator & verifier
    // -------------------------------------------------------------------------

    private static final class ChunkScratch {
        final short[] pal4 = new short[16];
        final long[] longs4 = new long[ChunkIngestBridge.requiredLongCount(4)];
        final long[] longs12 = new long[ChunkIngestBridge.requiredLongCount(12)];
        final long[] longs15 = new long[ChunkIngestBridge.requiredLongCount(15)];
        final byte[] lsb = new byte[ChunkIngestBridge.LEGACY_LSB_BYTES];
        final byte[] msb = new byte[ChunkIngestBridge.LEGACY_MSB_BYTES];
        final byte[] meta = new byte[ChunkIngestBridge.LEGACY_META_BYTES];
        final byte[] sky = new byte[ChunkIngestBridge.LIGHT_ARRAY_BYTES];
        final byte[] block = new byte[ChunkIngestBridge.LIGHT_ARRAY_BYTES];
        final int[] biomes = new int[ChunkIngestBridge.BIOME_COUNT];
    }

    private static void prepareChunkSection(ChunkScratch s, int seq) {
        int variant = seq & 7;
        boolean hasSky = variant < 6 && (seq & 8) != 0;
        boolean hasBlock = variant < 6 && (seq & 16) != 0;
        boolean hasBiomes = variant < 6 && (seq & 32) != 0;
        if (hasSky) {
            for (int i = 0; i < s.sky.length; i++) {
                s.sky[i] = (byte) (seq * 7 + i);
            }
        }
        if (hasBlock) {
            for (int i = 0; i < s.block.length; i++) {
                s.block[i] = (byte) (seq * 13 + i * 3);
            }
        }
        if (hasBiomes) {
            for (int i = 0; i < s.biomes.length; i++) {
                s.biomes[i] = (seq << 8) ^ (i * 19);
            }
        }
        if (variant == 1) {
            int palLen = 1 + (seq % 16);
            for (int i = 0; i < palLen; i++) {
                s.pal4[i] = (short) (seq * 17 + i * 5 + 1);
            }
            for (int i = 0; i < s.longs4.length; i++) {
                s.longs4[i] = ((long) seq << 32) ^ (i * 0x1111_1111_1111_1111L);
            }
        } else if (variant == 2) {
            for (int i = 0; i < s.longs12.length; i++) {
                s.longs12[i] = ((long) seq << 40) ^ (i * 0x0F0F_0F0F_00FF_00FFL) ^ 12L;
            }
        } else if (variant == 3) {
            for (int i = 0; i < s.longs15.length; i++) {
                s.longs15[i] = ((long) seq << 40) ^ (i * 0x7FFF_0001_7FFF_0001L) ^ 15L;
            }
        } else if (variant == 4 || variant == 5) {
            for (int i = 0; i < s.lsb.length; i++) {
                s.lsb[i] = (byte) (seq * 11 + i);
            }
            for (int i = 0; i < s.meta.length; i++) {
                s.meta[i] = (byte) (seq * 23 + i * 5);
            }
            if (variant == 5) {
                for (int i = 0; i < s.msb.length; i++) {
                    s.msb[i] = (byte) (seq * 29 + i * 7);
                }
            }
        }
    }

    private static boolean writePreparedChunkSection(OffHeapRegion ring, ChunkScratch s, int seq) {
        int variant = seq & 7;
        int dim = (seq % 3) - 1;
        int sx = (seq % 31) - 15;
        int sy = (seq % 24) - 4;
        int sz = ((seq * 7) % 31) - 15;
        boolean edit = (seq & 1) != 0;
        byte[] sky = (variant < 6 && (seq & 8) != 0) ? s.sky : null;
        byte[] block = (variant < 6 && (seq & 16) != 0) ? s.block : null;
        int[] biomes = (variant < 6 && (seq & 32) != 0) ? s.biomes : null;
        int skyFill = seq & 15;
        int blockFill = (seq >>> 2) & 15;
        int flags = ChunkIngestBridge.packFlags(edit, sky != null, block != null, skyFill, blockFill, biomes != null);
        switch (variant) {
            case 0:
                return ChunkIngestBridge.writeUniform(
                    ring, dim, sx, sy, sz, seq, edit, (seq * 37) & 0xFFFF, skyFill, blockFill, sky, block, biomes
                );
            case 1:
                return ChunkIngestBridge.writeSection(
                    ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, 4, flags, dim, sx, sy, sz, seq,
                    s.pal4, 1 + (seq % 16), s.longs4, s.longs4.length, sky, block, biomes
                );
            case 2:
                return ChunkIngestBridge.writeSection(
                    ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, 12, flags, dim, sx, sy, sz, seq,
                    null, 0, s.longs12, s.longs12.length, sky, block, biomes
                );
            case 3:
                return ChunkIngestBridge.writeSection(
                    ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, 15, flags, dim, sx, sy, sz, seq,
                    null, 0, s.longs15, s.longs15.length, sky, block, biomes
                );
            case 4:
                return ChunkIngestBridge.writeLegacy1710Section(
                    ring, dim, sx, sy, sz, seq, edit, s.lsb, null, s.meta, skyFill, blockFill, sky, block, biomes
                );
            case 5:
                return ChunkIngestBridge.writeLegacy1710Section(
                    ring, dim, sx, sy, sz, seq, edit, s.lsb, s.msb, s.meta, skyFill, blockFill, sky, block, biomes
                );
            case 6:
                return ChunkIngestBridge.writeUnloadSection(ring, dim, sx, sy, sz, seq);
            default:
                return ChunkIngestBridge.writeUnloadColumn(ring, dim, sx, sz, seq);
        }
    }

    private static void verifyChunkSection(ChunkIngestBridge.SectionRecord rec, int seq) {
        int variant = seq & 7;
        int dim = (seq % 3) - 1;
        int sx = (seq % 31) - 15;
        int sy = variant == 7 ? 0 : ((seq % 24) - 4);
        int sz = ((seq * 7) % 31) - 15;
        boolean hasSky = variant < 6 && (seq & 8) != 0;
        boolean hasBlock = variant < 6 && (seq & 16) != 0;
        boolean hasBiomes = variant < 6 && (seq & 32) != 0;

        checkEq(0, rec.totalBytes & 7, "chunk totalBytes 8-byte aligned seq=" + seq);
        checkEq(seq, rec.generation, "chunk generation FIFO");
        checkEq(dim, rec.dim, "chunk dim seq=" + seq);
        if (variant < 6) {
            checkEq((seq & 1) != 0, rec.isPlayerEdit(), "chunk playerEdit seq=" + seq);
            checkEq(seq & 15, rec.skyFill(), "chunk skyFill seq=" + seq);
            checkEq((seq >>> 2) & 15, rec.blockFill(), "chunk blockFill seq=" + seq);
        }
        checkEq(sx, rec.sx, "chunk sx seq=" + seq);
        checkEq(sy, rec.sy, "chunk sy seq=" + seq);
        checkEq(sz, rec.sz, "chunk sz seq=" + seq);
        checkEq(hasSky, rec.hasSkyArray(), "chunk hasSky seq=" + seq);
        checkEq(hasBlock, rec.hasBlockArray(), "chunk hasBlock seq=" + seq);
        checkEq(hasBiomes, rec.hasBiomes64(), "chunk hasBiomes seq=" + seq);

        switch (variant) {
            case 0:
                checkEq(ChunkIngestBridge.OP_UNIFORM, rec.opMode, "chunk uniform op");
                checkEq(0, rec.bpe, "chunk bpe 0");
                checkEq(1, rec.paletteLen, "chunk uniform palLen");
                checkEq(0, rec.longCount, "chunk uniform longCount");
                checkEq((short) ((seq * 37) & 0xFFFF), rec.palette[0], "chunk uniform state");
                break;
            case 1:
                checkEq(ChunkIngestBridge.OP_INDIRECT_PALETTED, rec.opMode, "chunk bpe4 op");
                checkEq(4, rec.bpe, "chunk bpe 4");
                int palLen = 1 + (seq % 16);
                checkEq(palLen, rec.paletteLen, "chunk bpe4 palLen");
                checkEq(256, rec.longCount, "chunk bpe4 longCount");
                for (int i = 0; i < palLen; i++) {
                    checkEq((short) (seq * 17 + i * 5 + 1), rec.palette[i], "chunk bpe4 pal");
                }
                checkEq(((long) seq << 32), rec.longs[0], "chunk bpe4 long0");
                checkEq(((long) seq << 32) ^ (255L * 0x1111_1111_1111_1111L), rec.longs[255], "chunk bpe4 longLast");
                break;
            case 2:
                checkEq(ChunkIngestBridge.OP_DIRECT_GLOBAL, rec.opMode, "chunk bpe12 op");
                checkEq(12, rec.bpe, "chunk bpe 12");
                checkEq(0, rec.paletteLen, "chunk bpe12 palLen");
                checkEq(820, rec.longCount, "chunk bpe12 longCount");
                checkEq(((long) seq << 40) ^ 12L, rec.longs[0], "chunk bpe12 long0");
                checkEq(((long) seq << 40) ^ (819L * 0x0F0F_0F0F_00FF_00FFL) ^ 12L, rec.longs[819], "chunk bpe12 longLast");
                break;
            case 3:
                checkEq(ChunkIngestBridge.OP_DIRECT_GLOBAL, rec.opMode, "chunk bpe15 op");
                checkEq(15, rec.bpe, "chunk bpe 15");
                checkEq(0, rec.paletteLen, "chunk bpe15 palLen");
                checkEq(1024, rec.longCount, "chunk bpe15 longCount");
                checkEq(((long) seq << 40) ^ 15L, rec.longs[0], "chunk bpe15 long0");
                checkEq(((long) seq << 40) ^ (1023L * 0x7FFF_0001_7FFF_0001L) ^ 15L, rec.longs[1023], "chunk bpe15 longLast");
                break;
            case 4:
            case 5:
                checkEq(ChunkIngestBridge.OP_LEGACY_1710_SPLIT, rec.opMode, "chunk legacy op");
                checkEq(0, rec.bpe, "chunk legacy bpe");
                checkEq(variant == 5, rec.hasLegacyMsb(), "chunk legacy hasMsb");
                for (int i = 0; i < ChunkIngestBridge.LEGACY_LSB_BYTES; i += 257) {
                    checkEq((byte) (seq * 11 + i), rec.legacyLsb[i], "chunk legacy lsb");
                }
                checkEq((byte) (seq * 11 + 4095), rec.legacyLsb[4095], "chunk legacy lsb last");
                for (int i = 0; i < ChunkIngestBridge.LEGACY_META_BYTES; i += 127) {
                    checkEq((byte) (seq * 23 + i * 5), rec.legacyMeta[i], "chunk legacy meta");
                }
                if (variant == 5) {
                    for (int i = 0; i < ChunkIngestBridge.LEGACY_MSB_BYTES; i += 127) {
                        checkEq((byte) (seq * 29 + i * 7), rec.legacyMsb[i], "chunk legacy msb");
                    }
                }
                break;
            case 6:
                checkEq(ChunkIngestBridge.OP_UNLOAD_SECTION, rec.opMode, "chunk unload section op");
                break;
            default:
                checkEq(ChunkIngestBridge.OP_UNLOAD_COLUMN, rec.opMode, "chunk unload column op");
                break;
        }
        if (hasSky) {
            checkEq((byte) (seq * 7), rec.skyLight[0], "chunk sky0");
            checkEq((byte) (seq * 7 + 2047), rec.skyLight[2047], "chunk skyLast");
        }
        if (hasBlock) {
            checkEq((byte) (seq * 13), rec.blockLight[0], "chunk block0");
            checkEq((byte) (seq * 13 + 2047 * 3), rec.blockLight[2047], "chunk blockLast");
        }
        if (hasBiomes) {
            checkEq(seq << 8, rec.biomes[0], "chunk biome0");
            checkEq((seq << 8) ^ (63 * 19), rec.biomes[63], "chunk biomeLast");
        }
    }

    // -------------------------------------------------------------------------
    // Shared helpers
    // -------------------------------------------------------------------------

    private static int internAndVerifyJvm(
        ComponentInternBridge bridge, byte[][] patches, AtomicIntegerArray knownIds, int idx
    ) {
        int id = bridge.internCanonical(patches[idx]);
        check(ComponentInternBridge.isJvmMetaId(id), "jvm meta_id valid: " + id);
        int prev = knownIds.get(idx);
        if (prev == 0) {
            if (!knownIds.compareAndSet(idx, 0, id)) {
                checkEq(knownIds.get(idx), id, "jvm meta_id race consistency idx=" + idx);
            }
        } else {
            checkEq(prev, id, "jvm meta_id consistency idx=" + idx);
        }
        return id;
    }

    private static byte[] encodeDamagePatch(int damage) {
        return ComponentInternBridge.encodePatchChecked(Collections.singletonList(
            ComponentInternBridge.ComponentEntry.present(
                ComponentInternBridge.KEY_DAMAGE,
                ComponentInternBridge.encodeI32Payload(damage)
            )
        ));
    }

    private static byte[] encodeEnergyPatch(int energy) {
        return ComponentInternBridge.encodePatchChecked(Collections.singletonList(
            ComponentInternBridge.ComponentEntry.present(
                ComponentInternBridge.KEY_ENERGY,
                ComponentInternBridge.encodeI32Payload(energy)
            )
        ));
    }

    private static int blockEventKindFor(int seq) {
        int m = seq % 3;
        if (m == 0) {
            return WorldEventGate.EV_BLOCK_PLACE;
        }
        if (m == 1) {
            return WorldEventGate.EV_BLOCK_BREAK;
        }
        return WorldEventGate.EV_BLOCK_INTERACT;
    }

    private static long uniqueBlockPos(int seq) {
        int x = (seq & 0xFFFF) - 32_768;
        int y = ((seq >>> 16) & 0xFF) - 64;
        int z = ((seq * 31) & 0xFFFF) - 32_768;
        return WorldEventGate.packBlockPos(x, y, z);
    }

    private static boolean isClientDim(int dim) {
        return dim >= CLIENT_DIM_BASE && dim < CLIENT_DIM_BASE + CLIENT_DIM_SPAN;
    }

    private static boolean isServerDim(int dim) {
        return dim >= SERVER_DIM_BASE && dim < SERVER_DIM_BASE + SERVER_DIM_SPAN;
    }

    private static int mix32(int a, int b, int c) {
        int h = a * 0x9E3779B1;
        h ^= b + 0x85EBCA77 + (h << 6) + (h >>> 2);
        h ^= c + 0xC2B2AE3D + (h << 6) + (h >>> 2);
        h ^= (h >>> 16);
        return h;
    }

    private static int[][] buildQuadTemplates(int count) {
        int[][] out = new int[count][32];
        for (int i = 0; i < count; i++) {
            for (int j = 0; j < 32; j++) {
                out[i][j] = i * 97 + j * 13 + 1;
            }
        }
        return out;
    }

    private static final class TestShape {
        final int id;
        final int boxHash;

        TestShape(int id, int boxHash) {
            this.id = id;
            this.boxHash = boxHash;
        }

        @Override
        public int hashCode() {
            return 31 * id + boxHash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof TestShape)) {
                return false;
            }
            TestShape other = (TestShape) o;
            return id == other.id && boxHash == other.boxHash;
        }
    }

    private static final class Xorshift64 {
        private long state;

        Xorshift64(long seed) {
            this.state = seed == 0L ? 0x9E3779B97F4A7C15L : seed;
        }

        long nextLong() {
            long x = state;
            x ^= x >>> 12;
            x ^= x << 25;
            x ^= x >>> 27;
            state = x;
            return x * 0x2545F4914F6CDD1DL;
        }

        int nextInt(int bound) {
            return (int) (Long.remainderUnsigned(nextLong(), bound));
        }
    }

    private interface PhaseAction {
        void run() throws Exception;
    }

    /** Units of work finished in the running phase, by name, each with the time of the last one. */
    private static final ConcurrentHashMap<String, Step> STEPS = new ConcurrentHashMap<String, Step>();
    private static volatile long lastStepNs = System.nanoTime();
    private static volatile String phaseName = "setup";

    private static final class Step {
        final AtomicLong count = new AtomicLong();
        volatile long lastNs;
    }

    /** Records progress. Loops that only wait for another thread must not call this. */
    private static void step(String unit) {
        Step step = STEPS.get(unit);
        if (step == null) {
            STEPS.putIfAbsent(unit, new Step());
            step = STEPS.get(unit);
        }
        step.count.incrementAndGet();
        step.lastNs = System.nanoTime();
        lastStepNs = step.lastNs;
    }

    private static boolean hasStalledFor(long limitMs) {
        return System.nanoTime() - lastStepNs > TimeUnit.MILLISECONDS.toNanos(limitMs);
    }

    private static String stallReport(String where) {
        return "Phase " + phaseName + " made no progress for " + PHASE_TIMEOUT_MS + " ms at " + where + stepsDone();
    }

    private static String stepsDone() {
        StringBuilder report = new StringBuilder("; steps done:");
        long now = System.nanoTime();
        for (Map.Entry<String, Step> e : new TreeMap<String, Step>(STEPS).entrySet()) {
            report.append("\n  ").append(e.getKey()).append(": ").append(e.getValue().count.get()).append(", last ")
                .append(TimeUnit.NANOSECONDS.toMillis(now - e.getValue().lastNs)).append(" ms ago");
        }
        return report.toString();
    }

    /**
     * Ends the process with a report when a hang or a crawl reaches the main thread, which then cannot report it.
     * Stays armed until the process ends, because cleanup and exit can hang too.
     */
    private static void startWatchdog() {
        final long startNs = System.nanoTime();
        Thread watchdog = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String problem = null;
                    while (problem == null) {
                        Thread.sleep(100L);
                        if (hasStalledFor(PHASE_TIMEOUT_MS + 2_000L)) {
                            problem = stallReport("the main thread");
                        } else if (System.nanoTime() - startNs > TimeUnit.MILLISECONDS.toNanos(RUN_TIMEOUT_MS)) {
                            problem = "Phase " + phaseName + " still makes progress, but the run took longer than "
                                + RUN_TIMEOUT_MS + " ms" + stepsDone();
                        }
                    }
                    System.err.println("HARD WATCHDOG: " + problem);
                    Thread[] all = Thread.getAllStackTraces().keySet().toArray(new Thread[0]);
                    System.err.println(formatThreadDump(phaseName, all));
                } catch (InterruptedException e) {
                    System.err.println("HARD WATCHDOG: interrupted");
                } finally {
                    Runtime.getRuntime().halt(2);
                }
            }
        }, "watchdog");
        watchdog.setDaemon(true);
        watchdog.start();
    }

    private static void runPhase(String name, PhaseAction action) throws Exception {
        long t0 = System.nanoTime();
        STEPS.clear();
        lastStepNs = t0;
        phaseName = name;
        action.run();
        long ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        System.out.println("[HostCoreLifecycleStressTest] phase " + name + " OK (" + ms + " ms)");
    }

    private static void verifyUnmodifiable(Set<Object> set, String label) {
        boolean threw = false;
        try {
            set.add("illegal");
        } catch (UnsupportedOperationException expected) {
            threw = true;
        }
        check(threw, label + ": deferred DFU set must be unmodifiable");
    }

    private static void assertVesselPoolsNull(String label) throws Exception {
        check(!VesselRuntime.isReloadActive(), label + ": isReloadActive false");
        check(!VesselRuntime.hasRetainedPools(), label + ": hasRetainedPools false");
        checkEq(0L, VesselRuntime.retainedEntryCount(), label + ": retainedEntryCount 0");
        String[] fields = new String[] { "QUAD_POOL", "BAKED_QUAD_POOL", "SHAPE_POOL" };
        for (int i = 0; i < fields.length; i++) {
            Field f = VesselRuntime.class.getDeclaredField(fields[i]);
            f.setAccessible(true);
            check(f.get(null) == null, label + ": " + fields[i] + " == null");
        }
    }

    private static void recordFailure(AtomicReference<Throwable> slot, Throwable t) {
        slot.compareAndSet(null, t);
        if (t instanceof VirtualMachineError) {
            throw (VirtualMachineError) t;
        }
    }

    private static void ensureNotAborted(AtomicReference<Throwable> failure, String where) {
        Throwable prev = failure.get();
        if (prev != null) {
            throw new AbortSignal("Peer thread failed during " + where, prev);
        }
        if (hasStalledFor(PHASE_TIMEOUT_MS)) {
            throw new AssertionError(stallReport(where));
        }
    }

    private static final class AbortSignal extends RuntimeException {
        private static final long serialVersionUID = 1L;

        AbortSignal(String msg, Throwable cause) {
            super(msg, cause);
        }
    }

    private static void awaitLatchOrFail(
        CountDownLatch latch,

        String label,
        Thread[] threads,
        AtomicReference<Throwable> failure
    ) throws InterruptedException {
        boolean finished = latch.await(100L, TimeUnit.MILLISECONDS);
        // Spinning threads report a stall themselves with a better location, so give them a moment to do it first.
        while (!finished && !hasStalledFor(PHASE_TIMEOUT_MS + 1_000L)) {
            finished = latch.await(100L, TimeUnit.MILLISECONDS);
        }
        if (!finished) {
            String dump = formatThreadDump(label, threads);
            for (int i = 0; i < threads.length; i++) {
                if (threads[i] != null) {
                    threads[i].interrupt();
                }
            }
            Throwable f = failure.get();
            throw new AssertionError(stallReport(label) + "\n" + dump, f);
        }
        step("thread groups finished");
        Throwable f = failure.get();
        if (f != null) {
            throw new AssertionError("Phase " + label + " failed: " + f, f);
        }
    }

    private static String formatThreadDump(String label, Thread[] threads) {
        StringBuilder sb = new StringBuilder(1024);
        sb.append("=== Thread dump (").append(label).append(") ===\n");
        ThreadMXBean mx = ManagementFactory.getThreadMXBean();
        long[] dead = mx.findDeadlockedThreads();
        if (dead != null && dead.length > 0) {
            sb.append("DEADLOCK DETECTED: ").append(Arrays.toString(dead)).append('\n');
            ThreadInfo[] infos = mx.getThreadInfo(dead, true, true);
            for (int i = 0; i < infos.length; i++) {
                if (infos[i] != null) {
                    sb.append(infos[i].toString());
                }
            }
        }
        Map<Thread, StackTraceElement[]> all = Thread.getAllStackTraces();
        for (int i = 0; i < threads.length; i++) {
            Thread t = threads[i];
            if (t == null) {
                continue;
            }
            sb.append(t.getName()).append(" state=").append(t.getState()).append('\n');
            StackTraceElement[] st = all.get(t);
            if (st != null) {
                for (int k = 0; k < Math.min(st.length, 16); k++) {
                    sb.append("    at ").append(st[k]).append('\n');
                }
            }
        }
        return sb.toString();
    }

    // -------------------------------------------------------------------------
    // Delegating mock NativeBackend backed by real FFM-25 or JNI-8 OffHeapRegions
    // -------------------------------------------------------------------------

    private static final class AliasedOffHeapRegion implements OffHeapRegion {
        private final OffHeapRegion delegate;
        private final long syntheticAddr;

        AliasedOffHeapRegion(OffHeapRegion delegate, long syntheticAddr) {
            this.delegate = delegate;
            this.syntheticAddr = syntheticAddr;
        }

        @Override public long address() { return syntheticAddr; }
        @Override public long byteSize() { return delegate.byteSize(); }
        @Override public byte getByte(long o) { return delegate.getByte(o); }
        @Override public short getShort(long o) { return delegate.getShort(o); }
        @Override public int getInt(long o) { return delegate.getInt(o); }
        @Override public long getLong(long o) { return delegate.getLong(o); }
        @Override public float getFloat(long o) { return delegate.getFloat(o); }
        @Override public double getDouble(long o) { return delegate.getDouble(o); }
        @Override public void putByte(long o, byte v) { delegate.putByte(o, v); }
        @Override public void putShort(long o, short v) { delegate.putShort(o, v); }
        @Override public void putInt(long o, int v) { delegate.putInt(o, v); }
        @Override public void putLong(long o, long v) { delegate.putLong(o, v); }
        @Override public void putFloat(long o, float v) { delegate.putFloat(o, v); }
        @Override public void putDouble(long o, double v) { delegate.putDouble(o, v); }
        @Override public void getBytes(long o, byte[] dst, int dOff, int len) { delegate.getBytes(o, dst, dOff, len); }
        @Override public void putBytes(long o, byte[] src, int sOff, int len) { delegate.putBytes(o, src, sOff, len); }
        @Override public long loadLongAcquire(long o) { return delegate.loadLongAcquire(o); }
        @Override public void storeLongRelease(long o, long v) { delegate.storeLongRelease(o, v); }
        @Override public void fillZero(long o, long len) { delegate.fillZero(o, len); }
    }

    private static final class DelegatingMockBackend implements NativeBackend {
        interface DispatchCallback {
            int onDispatch(OffHeapRegion frame, long hookBit);
        }

        private static final AtomicLong NEXT_SYNTHETIC_ADDR = new AtomicLong(0x4000_0000L);

        private final NativeBackend real;
        private final ConcurrentHashMap<Long, OffHeapRegion> regions = new ConcurrentHashMap<Long, OffHeapRegion>();
        final AtomicInteger initCalls = new AtomicInteger();
        final AtomicInteger shutdownCalls = new AtomicInteger();
        final AtomicInteger pollControlCalls = new AtomicInteger();
        volatile boolean bound = true;
        volatile long hooksMask;
        volatile long lastGlLoader;
        volatile long initSpinNanos;
        volatile DispatchCallback onDispatch;

        DelegatingMockBackend(NativeBackend real) {
            this.real = real;
        }

        @Override public String backendName() { return real.backendName(); }
        @Override public long hostCapBit() { return real.hostCapBit(); }
        @Override public boolean bind(String absDllPath) { bound = true; return true; }
        @Override public boolean isBound() { return bound; }

        @Override
        public OffHeapRegion allocAligned(long bytes, long align) {
            OffHeapRegion raw = real.allocAligned(bytes, align);
            long addr = raw.address();
            OffHeapRegion exposed = raw;
            if (addr == 0L) {
                long step = ((bytes + align - 1L) / align) * align;
                long base = NEXT_SYNTHETIC_ADDR.getAndAdd(Math.max(step, align) + align);
                long rem = base % align;
                addr = rem == 0L ? base : (base + align - rem);
                exposed = new AliasedOffHeapRegion(raw, addr);
            }
            regions.put(Long.valueOf(addr), exposed);
            return exposed;
        }

        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }

        @Override
        public int init(long frameAddr, long glLoaderAddr) {
            initCalls.incrementAndGet();
            lastGlLoader = glLoaderAddr;
            long spin = initSpinNanos;
            if (spin > 0L) {
                long until = System.nanoTime() + spin;
                while (System.nanoTime() < until) {
                    Thread.yield();
                }
            }
            OffHeapRegion frame = regions.get(Long.valueOf(frameAddr));
            if (frame == null) {
                return -1;
            }
            frame.putLong(HostAbi.HF_ACTIVE_HOOKS_MASK, hooksMask);
            return 0;
        }

        @Override
        public void shutdown() {
            shutdownCalls.incrementAndGet();
        }

        @Override
        public int dispatch(long frameAddr, long hookBit) {
            DispatchCallback cb = onDispatch;
            if (cb != null) {
                OffHeapRegion frame = regions.get(Long.valueOf(frameAddr));
                if (frame != null) {
                    return cb.onDispatch(frame, hookBit);
                }
            }
            return 0;
        }

        @Override
        public int pollControl(long frameAddr) {
            pollControlCalls.incrementAndGet();
            return 0;
        }

        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 4096L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) { return 0; }

        @Override
        public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                OffHeapRegion dst = regions.get(Long.valueOf(outAddr));
                if (dst != null) {
                    dst.putLong(0L, HostAbi.ABI_SCHEMA_HASH);
                    return 8L;
                }
            }
            return -1L;
        }

        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() { real.releaseFence(); }
        @Override public void acquireFence() { real.acquireFence(); }
        @Override public long loadLongAcquire(long addr) { return real.loadLongAcquire(addr); }
        @Override public void storeLongRelease(long addr, long value) { real.storeLongRelease(addr, value); }
    }

    private static void check(boolean cond, String msg) {
        CHECKS.incrementAndGet();
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        CHECKS.incrementAndGet();
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkEq(boolean expected, boolean actual, String msg) {
        CHECKS.incrementAndGet();
        if (expected != actual) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        CHECKS.incrementAndGet();
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static void phase1bChunkIngestUnpackVisibilityAndUnload(NativeBackend backend) {
        OffHeapRegion ring = ChunkIngestBridge.allocateRing(backend, 65_536L);
        check(ChunkIngestBridge.readSection(ring) == null, "empty ring readSection returns null");

        // Zero-alloc writeUniform round-trip across u16 range, and writeSection still validates null palette.
        ChunkIngestBridge.SectionRecord rec = ChunkIngestBridge.SectionRecord.preallocated();
        short[] states = new short[ChunkIngestBridge.SECTION_VOLUME];
        int[] uniformVals = { 0, 1, 42, 0xFFFF };
        for (int i = 0; i < uniformVals.length; i++) {
            int st = uniformVals[i];
            check(ChunkIngestBridge.writeUniform(ring, 0, i, 2, -3, i + 1, false, st, 15, 0, null, null, null),
                "writeUniform st=" + st);
            check(ChunkIngestBridge.readSection(ring, rec), "readUniform st=" + st);
            int nonAir = ChunkIngestBridge.unpackStates(rec, states);
            checkEq(st == 0 ? 0 : ChunkIngestBridge.SECTION_VOLUME, nonAir, "uniform nonAir st=" + st);
            checkEq(st, states[0] & 0xFFFF, "uniform first st=" + st);
            checkEq(st, states[4095] & 0xFFFF, "uniform last st=" + st);
        }
        boolean threwNullPal = false;
        try {
            ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_UNIFORM, 0, 0, 0, 0, 0, 0, 1,
                null, 1, null, 0, null, null, null);
        } catch (IllegalArgumentException e) {
            threwNullPal = true;
        }
        check(threwNullPal, "writeSection OP_UNIFORM rejects null palette");

        // Indirect paletted unpacking across all bpe = 1..8 (including non-dividing 3, 5, 6, 7 and OOB palette idx).
        for (int bpe = 1; bpe <= ChunkIngestBridge.MAX_INDIRECT_BPE; bpe++) {
            int maxEntries = 1 << bpe;
            int palLen = maxEntries > 2 ? maxEntries - 1 : maxEntries;
            short[] pal = new short[palLen];
            for (int p = 0; p < palLen; p++) {
                pal[p] = (short) ((p * 37 + bpe) & 0xFFFF);
            }
            int lc = ChunkIngestBridge.requiredLongCount(bpe);
            long[] words = new long[lc];
            int epl = 64 / bpe;
            long mask = (1L << bpe) - 1L;
            short[] expected = new short[ChunkIngestBridge.SECTION_VOLUME];
            int expNonAir = 0;
            for (int idx = 0; idx < ChunkIngestBridge.SECTION_VOLUME; idx++) {
                int pi = (idx * 13 + bpe) & (int) mask;
                words[idx / epl] |= ((long) pi) << ((idx % epl) * bpe);
                short exp = pi < palLen ? pal[pi] : (short) 0;
                expected[idx] = exp;
                if (exp != 0) {
                    expNonAir++;
                }
            }
            check(ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_INDIRECT_PALETTED, bpe, 0,
                0, 1, bpe, 2, 100 + bpe, pal, palLen, words, lc, null, null, null), "write indirect bpe=" + bpe);
            check(ChunkIngestBridge.readSection(ring, rec), "read indirect bpe=" + bpe);
            checkEq(expNonAir, ChunkIngestBridge.unpackStates(rec, states), "indirect nonAir bpe=" + bpe);
            check(Arrays.equals(expected, states), "indirect unpack exact bpe=" + bpe);
        }

        // Direct global unpacking across all bpe = 9..16 (including 15 and 16).
        for (int bpe = ChunkIngestBridge.MIN_DIRECT_BPE; bpe <= ChunkIngestBridge.MAX_DIRECT_BPE; bpe++) {
            int lc = ChunkIngestBridge.requiredLongCount(bpe);
            long[] words = new long[lc];
            int epl = 64 / bpe;
            long mask = (1L << bpe) - 1L;
            short[] expected = new short[ChunkIngestBridge.SECTION_VOLUME];
            int expNonAir = 0;
            for (int idx = 0; idx < ChunkIngestBridge.SECTION_VOLUME; idx++) {
                int st = (idx * 257 + bpe * 17) & (int) mask;
                words[idx / epl] |= ((long) st) << ((idx % epl) * bpe);
                expected[idx] = (short) st;
                if (st != 0) {
                    expNonAir++;
                }
            }
            check(ChunkIngestBridge.writeSection(ring, ChunkIngestBridge.OP_DIRECT_GLOBAL, bpe, 0,
                0, 2, bpe, 3, 200 + bpe, null, 0, words, lc, null, null, null), "write direct bpe=" + bpe);
            check(ChunkIngestBridge.readSection(ring, rec), "read direct bpe=" + bpe);
            checkEq(expNonAir, ChunkIngestBridge.unpackStates(rec, states), "direct nonAir bpe=" + bpe);
            check(Arrays.equals(expected, states), "direct unpack exact bpe=" + bpe);
        }

        // Legacy 1.7.10 unpacking (with and without MSB, plus stale MSB clearing on reuse).
        byte[] lsb = new byte[ChunkIngestBridge.LEGACY_LSB_BYTES];
        byte[] msb = new byte[ChunkIngestBridge.LEGACY_MSB_BYTES];
        byte[] meta = new byte[ChunkIngestBridge.LEGACY_META_BYTES];
        byte[] sky = new byte[ChunkIngestBridge.LIGHT_ARRAY_BYTES];
        byte[] blk = new byte[ChunkIngestBridge.LIGHT_ARRAY_BYTES];
        int[] bio = new int[ChunkIngestBridge.BIOME_COUNT];
        Arrays.fill(sky, (byte) 0x5A);
        Arrays.fill(blk, (byte) 0xA5);
        Arrays.fill(bio, 77);
        int iEven = ChunkIngestBridge.voxelIndex(4, 3, 9);
        int iOdd = ChunkIngestBridge.voxelIndex(5, 3, 9);
        lsb[iEven] = (byte) 0x34;
        lsb[iOdd] = (byte) 0xBC;
        msb[iEven >>> 1] = (byte) 0xA1;
        meta[iEven >>> 1] = (byte) 0xD2;
        check(ChunkIngestBridge.writeLegacy1710Section(ring, 0, 0, 0, 0, 300, true, lsb, msb, meta, 0, 0, sky, blk, bio),
            "write legacy with MSB");
        check(ChunkIngestBridge.readSection(ring, rec), "read legacy with MSB");
        checkEq(2, ChunkIngestBridge.unpackStates(rec, states), "legacy MSB nonAir");
        checkEq(0x1342, states[iEven] & 0xFFFF, "legacy even voxel (msb<<12)|(lsb<<4)|meta");
        checkEq(0xABCD, states[iOdd] & 0xFFFF, "legacy odd voxel (msb<<12)|(lsb<<4)|meta");

        check(ChunkIngestBridge.writeLegacy1710Section(ring, 0, 0, 0, 0, 301, false, lsb, null, meta, 15, 0, null, null, null),
            "write legacy no MSB");
        check(ChunkIngestBridge.readSection(ring, rec), "read legacy no MSB");
        checkEq(2, ChunkIngestBridge.unpackStates(rec, states), "legacy no MSB nonAir");
        checkEq(0x0342, states[iEven] & 0xFFFF, "legacy no MSB even voxel");
        checkEq(0x0BCD, states[iOdd] & 0xFFFF, "legacy no MSB odd voxel");
        checkEq(0, rec.legacyMsb[iEven >>> 1] & 0xFF, "stale legacyMsb cleared on reuse without MSB");

        // Unload clears all retained backing arrays while keeping array references for zero-alloc reuse.
        short[] palRef = rec.palette;
        long[] lngRef = rec.longs;
        byte[] skyRef = rec.skyLight;
        byte[] blkRef = rec.blockLight;
        int[] bioRef = rec.biomes;
        check(ChunkIngestBridge.writeUnloadSection(ring, 0, 0, 0, 0, 302), "write unload section");
        check(ChunkIngestBridge.readSection(ring, rec), "read unload section");
        check(rec.isUnload(), "rec.isUnload true");
        check(rec.palette == palRef && rec.longs == lngRef && rec.skyLight == skyRef
            && rec.blockLight == blkRef && rec.biomes == bioRef, "unload keeps preallocated array refs");
        checkEq(0, rec.palette[0], "unload zeroes palette");
        checkEq(0L, rec.longs[0], "unload zeroes longs");
        checkEq(0, rec.legacyLsb[iEven], "unload zeroes legacyLsb");
        checkEq(0, rec.skyLight[0], "unload zeroes skyLight");
        checkEq(0, rec.blockLight[0], "unload zeroes blockLight");
        checkEq(0, rec.biomes[0], "unload zeroes biomes");
        checkEq(0, ChunkIngestBridge.unpackStates(rec, states), "unload unpacks to 0 nonAir");
        checkEq(0, states[iEven], "unload zeroes unpacked states");

        // 6x6 symmetric 36-bit cave-visibility bitmask + 21-bit SectionVisMatrix round-trip.
        ChunkIngestBridge.VisibilityScratch scratch = new ChunkIngestBridge.VisibilityScratch();
        long[] opaque = new long[ChunkIngestBridge.OPAQUE_WORDS];
        checkEq(ChunkIngestBridge.VIS_MASK_ALL,
            ChunkIngestBridge.computeCaveVisibilityMask(opaque, scratch), "empty section VIS_MASK_ALL");
        for (int i = 0; i < 255; i++) {
            opaque[i >>> 6] |= 1L << (i & 63);
        }
        checkEq(ChunkIngestBridge.VIS_MASK_ALL,
            ChunkIngestBridge.computeCaveVisibilityMask(opaque, scratch), "255 opaque (<256 min cut) VIS_MASK_ALL");
        Arrays.fill(opaque, -1L);
        checkEq(ChunkIngestBridge.VIS_MASK_NONE,
            ChunkIngestBridge.computeCaveVisibilityMask(opaque, scratch), "solid section VIS_MASK_NONE");
        checkEq(0, ChunkIngestBridge.packSectionVisMatrix21(ChunkIngestBridge.VIS_MASK_NONE), "pack21 none");
        checkEq(ChunkIngestBridge.VIS_MATRIX21_ALL,
            ChunkIngestBridge.packSectionVisMatrix21(ChunkIngestBridge.VIS_MASK_ALL), "pack21 all");
        checkEq(ChunkIngestBridge.VIS_MASK_ALL,
            ChunkIngestBridge.unpackSectionVisMatrix21(ChunkIngestBridge.VIS_MATRIX21_ALL), "unpack21 all");

        // Hollow 1-block shell -> 0 (no boundary faces open).
        for (int y = 1; y < 15; y++) {
            for (int z = 1; z < 15; z++) {
                for (int x = 1; x < 15; x++) {
                    int idx = ChunkIngestBridge.voxelIndex(x, y, z);
                    opaque[idx >>> 6] &= ~(1L << (idx & 63));
                }
            }
        }
        checkEq(ChunkIngestBridge.VIS_MASK_NONE,
            ChunkIngestBridge.computeCaveVisibilityMask(opaque, scratch), "sealed hollow shell VIS_MASK_NONE");

        // Single straight tunnel along Z at (8, 8, 0..15) -> only NORTH <-> SOUTH open and connected.
        Arrays.fill(opaque, -1L);
        for (int z = 0; z < 16; z++) {
            int idx = ChunkIngestBridge.voxelIndex(8, 8, z);
            opaque[idx >>> 6] &= ~(1L << (idx & 63));
        }
        long tunnel = ChunkIngestBridge.computeCaveVisibilityMask(opaque, scratch);
        check(ChunkIngestBridge.canSeeThrough(tunnel, ChunkIngestBridge.FACE_NORTH, ChunkIngestBridge.FACE_SOUTH),
            "tunnel N->S");
        check(ChunkIngestBridge.canSeeThrough(tunnel, ChunkIngestBridge.FACE_SOUTH, ChunkIngestBridge.FACE_NORTH),
            "tunnel S->N");
        check(!ChunkIngestBridge.canSeeThrough(tunnel, ChunkIngestBridge.FACE_DOWN, ChunkIngestBridge.FACE_UP),
            "tunnel D!->U");
        checkEq(4, Long.bitCount(tunnel), "tunnel has exactly 4 set bits (NN, NS, SN, SS)");
        checkEq(tunnel, ChunkIngestBridge.unpackSectionVisMatrix21(ChunkIngestBridge.packSectionVisMatrix21(tunnel)),
            "tunnel 21-bit round-trip");

        // Single open corner voxel (0, 0, 0) connects DOWN, NORTH, WEST symmetrically (9 bits).
        Arrays.fill(opaque, -1L);
        opaque[0] &= ~1L;
        long corner = ChunkIngestBridge.computeCaveVisibilityMask(opaque, scratch);
        checkEq(9, Long.bitCount(corner), "corner has 3x3 = 9 set bits");
        for (int a = 0; a < ChunkIngestBridge.FACE_COUNT; a++) {
            for (int b = 0; b < ChunkIngestBridge.FACE_COUNT; b++) {
                checkEq(ChunkIngestBridge.canSeeThrough(corner, a, b),
                    ChunkIngestBridge.canSeeThrough(corner, b, a), "corner symmetry " + a + "," + b);
            }
        }
        check(ChunkIngestBridge.canSeeThrough(corner, ChunkIngestBridge.FACE_DOWN, ChunkIngestBridge.FACE_WEST),
            "corner D<->W");
        check(!ChunkIngestBridge.canSeeThrough(corner, ChunkIngestBridge.FACE_UP, ChunkIngestBridge.FACE_UP),
            "corner UP closed");
        checkEq(corner, ChunkIngestBridge.unpackSectionVisMatrix21(ChunkIngestBridge.packSectionVisMatrix21(corner)),
            "corner 21-bit round-trip");

        // buildOpaqueBits helper + dividing wall at z = 8 disconnects N<->S when side faces are sealed.
        Arrays.fill(states, (short) 0);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                states[ChunkIngestBridge.voxelIndex(x, y, 8)] = (short) 1;
            }
        }
        boolean[] isOpaque = new boolean[] { false, true };
        checkEq(256, ChunkIngestBridge.buildOpaqueBits(states, isOpaque, opaque), "buildOpaqueBits wall count");
        long wallVis = ChunkIngestBridge.computeCaveVisibilityMask(opaque, scratch);
        check(!ChunkIngestBridge.canSeeThrough(wallVis, ChunkIngestBridge.FACE_NORTH, ChunkIngestBridge.FACE_SOUTH),
            "wall disconnects N<->S");
        check(ChunkIngestBridge.canSeeThrough(wallVis, ChunkIngestBridge.FACE_DOWN, ChunkIngestBridge.FACE_UP),
            "wall keeps D<->U");

        // Saturating u64::MAX drop counter + corrupt unaligned empty ring rejection.
        OffHeapRegion tiny = ChunkIngestBridge.allocateRing(backend, 64L);
        tiny.putLong(ChunkIngestBridge.RING_OFF_DROPPED, -1L);
        check(ChunkIngestBridge.writeUniform(tiny, 0, 0, 0, 0, 1, false, 1, 0, 0, null, null, null), "fill tiny");
        check(!ChunkIngestBridge.writeUniform(tiny, 0, 0, 0, 0, 2, false, 1, 0, 0, null, null, null), "overflow tiny");
        checkEq(-1L, ChunkIngestBridge.dropped(tiny), "dropped saturates at u64::MAX");
        ChunkIngestBridge.resetRing(tiny);
        tiny.storeLongRelease(ChunkIngestBridge.RING_OFF_HEAD, 3L);
        tiny.storeLongRelease(ChunkIngestBridge.RING_OFF_TAIL, 3L);
        boolean threwUnaligned = false;
        try {
            ChunkIngestBridge.readSection(tiny);
        } catch (IllegalStateException e) {
            threwUnaligned = true;
        }
        check(threwUnaligned, "unaligned empty ring still throws");
    }

    private static final class RecordingOffHeapRegion implements OffHeapRegion {
        private final OffHeapRegion delegate;
        final List<Long> releaseStores = new ArrayList<Long>();
        final List<Long> acquireLoads = new ArrayList<Long>();
        final List<Long> plainStores = new ArrayList<Long>();
        final List<Long> plainLoads = new ArrayList<Long>();

        RecordingOffHeapRegion(OffHeapRegion delegate) {
            this.delegate = delegate;
        }

        void clearLog() {
            releaseStores.clear();
            acquireLoads.clear();
            plainStores.clear();
            plainLoads.clear();
        }

        @Override public long address() { return delegate.address(); }
        @Override public long byteSize() { return delegate.byteSize(); }
        @Override public byte getByte(long o) { return delegate.getByte(o); }
        @Override public short getShort(long o) { return delegate.getShort(o); }
        @Override public int getInt(long o) { return delegate.getInt(o); }
        @Override public long getLong(long o) { plainLoads.add(Long.valueOf(o)); return delegate.getLong(o); }
        @Override public float getFloat(long o) { return delegate.getFloat(o); }
        @Override public double getDouble(long o) { return delegate.getDouble(o); }
        @Override public void putByte(long o, byte v) { delegate.putByte(o, v); }
        @Override public void putShort(long o, short v) { delegate.putShort(o, v); }
        @Override public void putInt(long o, int v) { delegate.putInt(o, v); }
        @Override public void putLong(long o, long v) { plainStores.add(Long.valueOf(o)); delegate.putLong(o, v); }
        @Override public void putFloat(long o, float v) { delegate.putFloat(o, v); }
        @Override public void putDouble(long o, double v) { delegate.putDouble(o, v); }
        @Override public void getBytes(long o, byte[] d, int off, int len) { delegate.getBytes(o, d, off, len); }
        @Override public void putBytes(long o, byte[] s, int off, int len) { delegate.putBytes(o, s, off, len); }
        @Override public long loadLongAcquire(long o) { acquireLoads.add(Long.valueOf(o)); return delegate.loadLongAcquire(o); }
        @Override public void storeLongRelease(long o, long v) { releaseStores.add(Long.valueOf(o)); delegate.storeLongRelease(o, v); }
        @Override public void fillZero(long o, long len) { delegate.fillZero(o, len); }
    }

    private static SymbolTable emptyMvmapForMc(int mcCode) {
        byte[] raw = new byte[SymbolTable.MIN_BYTES];
        byte[] magic = new byte[] { 'M', 'V', 'M', 'A', 'P', 0, 0, 1 };
        System.arraycopy(magic, 0, raw, 0, magic.length);
        Xxh64.putLe32(raw, 8, mcCode);
        byte[] digest = Blake3.hash(raw, 0, SymbolTable.HEADER_BYTES);
        System.arraycopy(digest, 0, raw, SymbolTable.HEADER_BYTES, SymbolTable.CHECKSUM_BYTES);
        return SymbolTable.parse(raw);
    }

    private static byte[] buildSingleRedirectMcpt(String owner, String member, String desc) {
        byte[] o = owner.getBytes(StandardCharsets.UTF_8);
        byte[] m = member.getBytes(StandardCharsets.UTF_8);
        byte[] d = desc.getBytes(StandardCharsets.UTF_8);
        byte[] hc = "com/marrow/bridge/MarrowBridge".getBytes(StandardCharsets.UTF_8);
        byte[] hm = "onHook".getBytes(StandardCharsets.UTF_8);
        byte[] hd = "()V".getBytes(StandardCharsets.UTF_8);
        int poolLen = o.length + m.length + d.length + hc.length + hm.length + hd.length;
        int poolStart = McptPatchReader.HEADER_BYTES + McptPatchReader.ENTRY_BYTES;
        byte[] raw = new byte[poolStart + poolLen];
        Xxh64.putLe32(raw, 0, McptPatchReader.MAGIC);
        Xxh64.putLe32(raw, 4, McptPatchReader.VERSION);
        Xxh64.putLe32(raw, 8, 1);
        Xxh64.putLe32(raw, 12, poolLen);
        int p = 0;
        int oOff = p; System.arraycopy(o, 0, raw, poolStart + p, o.length); p += o.length;
        int mOff = p; System.arraycopy(m, 0, raw, poolStart + p, m.length); p += m.length;
        int dOff = p; System.arraycopy(d, 0, raw, poolStart + p, d.length); p += d.length;
        int hcOff = p; System.arraycopy(hc, 0, raw, poolStart + p, hc.length); p += hc.length;
        int hmOff = p; System.arraycopy(hm, 0, raw, poolStart + p, hm.length); p += hm.length;
        int hdOff = p; System.arraycopy(hd, 0, raw, poolStart + p, hd.length);
        int e = McptPatchReader.HEADER_BYTES;
        Xxh64.putLe32(raw, e + 0, oOff); Xxh64.putLe32(raw, e + 4, o.length);
        Xxh64.putLe32(raw, e + 8, mOff); Xxh64.putLe32(raw, e + 12, m.length);
        Xxh64.putLe32(raw, e + 16, dOff); Xxh64.putLe32(raw, e + 20, d.length);
        Xxh64.putLe32(raw, e + 24, hcOff); Xxh64.putLe32(raw, e + 28, hc.length);
        Xxh64.putLe32(raw, e + 32, hmOff); Xxh64.putLe32(raw, e + 36, hm.length);
        Xxh64.putLe32(raw, e + 40, hdOff); Xxh64.putLe32(raw, e + 44, hd.length);
        Xxh64.putLe32(raw, e + 48, 0);
        Xxh64.putLe32(raw, e + 52, 0x7FFFFFFF);
        raw[e + 60] = (byte) McptPatchReader.PatchKind.REDIRECT_INVOKE.tag;
        CRC32 crc = new CRC32();
        crc.update(raw, 0, 20);
        crc.update(raw, 24, raw.length - 24);
        Xxh64.putLe32(raw, 20, (int) crc.getValue());
        return raw;
    }

    private static void phase8AuditOrderingAndAgent(NativeBackend backend, Path tmpRoot) throws Exception {
        // 1. HostCoreAgent must allow GlStateManager on 1.21.1 and 26.1.2 while excluding JDK/Marrow internals.
        check(!HostCoreAgent.isExcludedClass("com/mojang/blaze3d/platform/GlStateManager"),
                "1.21.1 GlStateManager allowed");
        check(!HostCoreAgent.isExcludedClass("com/mojang/blaze3d/opengl/GlStateManager"),
                "26.1.2 GlStateManager allowed");
        check(!HostCoreAgent.isExcludedClass("net/minecraft/client/Minecraft"), "Minecraft allowed");
        check(HostCoreAgent.isExcludedClass("java/lang/Object"), "java/ excluded");
        check(HostCoreAgent.isExcludedClass("com/marrow/hostcore/HostCoreAgent"), "com/marrow/ excluded");
        check(HostCoreAgent.isExcludedClass(null) && HostCoreAgent.isExcludedClass(""), "null/empty excluded");

        HostDiagRing diag = new HostDiagRing(64, 0L);
        McptPatchReader.PatchTable redirects = McptPatchReader.read(
                buildSingleRedirectMcpt("net/minecraft/foo/Bar", "baz", "()V"));
        HostCoreAgent.CoreClassTransformer tx = new HostCoreAgent.CoreClassTransformer(
                HostAbi.MC_26_1_2, true, false, emptyMvmapForMc(HostAbi.MC_26_1_2), redirects, null, diag);
        check(!tx.mayTransformClass("java/lang/Object"), "mayTransformClass honors java/ exclusion");
        check(!tx.mayTransformClass("com/marrow/hostcore/HostCoreAgent"), "mayTransformClass honors com/marrow/ exclusion");
        check(tx.mayTransformClass("com/mojang/blaze3d/platform/GlStateManager"),
                "mayTransformClass allows 1.21.1 GlStateManager");
        check(tx.mayTransformClass("com/mojang/blaze3d/opengl/GlStateManager"),
                "mayTransformClass allows 26.1.2 GlStateManager");

        // 2. Boot.install cleans up transformers if adding the second transformer throws.
        final List<ClassFileTransformer> addedTx = new ArrayList<ClassFileTransformer>();
        final List<ClassFileTransformer> removedTx = new ArrayList<ClassFileTransformer>();
        Instrumentation failingInst = (Instrumentation) Proxy.newProxyInstance(
                HostCoreLifecycleStressTest.class.getClassLoader(),
                new Class<?>[] { Instrumentation.class },
                new InvocationHandler() {
                    @Override
                    public Object invoke(Object proxy, Method method, Object[] args) {
                        String name = method.getName();
                        if ("addTransformer".equals(name)) {
                            ClassFileTransformer t = (ClassFileTransformer) args[0];
                            if (addedTx.size() == 1) {
                                throw new IllegalStateException("injected addTransformer failure");
                            }
                            addedTx.add(t);
                            return null;
                        }
                        if ("removeTransformer".equals(name)) {
                            removedTx.add((ClassFileTransformer) args[0]);
                            return Boolean.TRUE;
                        }
                        return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                    }
                });
        HostCoreAgent.Boot.shutdown();
        Path failGameDir = tmpRoot.resolve("agent-fail-cleanup");
        Files.createDirectories(failGameDir);
        boolean installThrew = false;
        try {
            HostCoreAgent.Boot.install(failingInst, "mc=26.1.2,headless=true", null, failGameDir);
        } catch (IllegalStateException expected) {
            installThrew = true;
        }
        check(installThrew, "Boot.install propagated injected addTransformer failure");
        checkEq(1, addedTx.size(), "first transformer registered before failure");
        check(removedTx.equals(addedTx), "failed Boot.install removed registered transformer");
        check(HostCoreAgent.Boot.activeRuntime() == null, "failed Boot.install left no activeRuntime");
        check(MarrowBridge.dispatcher == null, "failed Boot.install cleared MarrowBridge.dispatcher");
        check(MarrowBridge.extraDispatcher == null, "failed Boot.install cleared MarrowBridge.extraDispatcher");
        check(MarrowBridge.bridge26 == null, "failed Boot.install cleared MarrowBridge.bridge26");
        check(MarrowBridge.hooks17 == null, "failed Boot.install cleared MarrowBridge.hooks17");
        check(MarrowBridge.errorSink == null, "failed Boot.install cleared MarrowBridge.errorSink");
        check(MinecraftAdapter26.active() == null, "failed Boot.install left no active MinecraftAdapter26");
        check(readStaticField(ProxyBlockFactory.class, "posResolver") == null,
                "failed Boot.install cleared ProxyBlockFactory.posResolver");
        check(readStaticField(ProxyBlockFactory.class, "stackCodec") == null,
                "failed Boot.install cleared ProxyBlockFactory.stackCodec");

        // 2b. Boot.install cleans up partial adapter installs when player inventory allocation throws
        // on both 1.21.1 and 26.1.2, without clearing unrelated callbacks when install fails earlier.
        String[] partialVersions = new String[] { "1.21.1", "26.1.2" };
        for (int vi = 0; vi < partialVersions.length; vi++) {
            final String ver = partialVersions[vi];
            final List<ClassFileTransformer> pvAdded = new ArrayList<ClassFileTransformer>();
            final List<ClassFileTransformer> pvRemoved = new ArrayList<ClassFileTransformer>();
            Instrumentation okInst = (Instrumentation) Proxy.newProxyInstance(
                    HostCoreLifecycleStressTest.class.getClassLoader(),
                    new Class<?>[] { Instrumentation.class },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            String name = method.getName();
                            if ("addTransformer".equals(name)) {
                                pvAdded.add((ClassFileTransformer) args[0]);
                                return null;
                            }
                            if ("removeTransformer".equals(name)) {
                                pvRemoved.add((ClassFileTransformer) args[0]);
                                return Boolean.TRUE;
                            }
                            return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                        }
                    });
            final NativeBackend fresh = NativeBackend.create();
            NativeBackend failInvBackend = (NativeBackend) Proxy.newProxyInstance(
                    HostCoreLifecycleStressTest.class.getClassLoader(),
                    new Class<?>[] { NativeBackend.class },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                            if ("allocAligned".equals(method.getName()) && args != null && args.length == 2
                                    && ((Long) args[0]).longValue() == PlayerInvSync.PLAYER_INV_SNAPSHOT_BYTES) {
                                throw new IllegalStateException("injected player inv alloc failure for " + ver);
                            }
                            try {
                                return method.invoke(fresh, args);
                            } catch (InvocationTargetException e) {
                                throw e.getTargetException();
                            }
                        }
                    });
            boolean partialThrew = false;
            try {
                HostCoreAgent.Boot.install(okInst, "mc=" + ver + ",headless=true", null, failGameDir, failInvBackend);
            } catch (IllegalStateException expected) {
                partialThrew = true;
            } finally {
                fresh.shutdown();
            }
            check(partialThrew, "Boot.install(" + ver + ") propagated player inv allocation failure");
            check(pvRemoved.equals(pvAdded), "Boot.install(" + ver + ") removed all registered transformers");
            check(HostCoreAgent.Boot.activeRuntime() == null, "Boot.install(" + ver + ") left no activeRuntime");
            check(MarrowBridge.dispatcher == null, "Boot.install(" + ver + ") cleared MarrowBridge.dispatcher");
            check(MarrowBridge.extraDispatcher == null, "Boot.install(" + ver + ") cleared MarrowBridge.extraDispatcher");
            check(MarrowBridge.bridge26 == null, "Boot.install(" + ver + ") cleared MarrowBridge.bridge26");
            check(MarrowBridge.hooks17 == null, "Boot.install(" + ver + ") cleared MarrowBridge.hooks17");
            check(MarrowBridge.errorSink == null, "Boot.install(" + ver + ") cleared MarrowBridge.errorSink");
            check(readStaticField(ProxyBlockFactory.class, "posResolver") == null,
                    "Boot.install(" + ver + ") cleared ProxyBlockFactory.posResolver on partial install");
            check(readStaticField(ProxyBlockFactory.class, "stackCodec") == null,
                    "Boot.install(" + ver + ") cleared ProxyBlockFactory.stackCodec on partial install");
        }

        // 2c. Pre-existing unrelated ProxyBlockFactory callbacks remain intact if Boot.install fails before install().
        final ProxyBlockFactory.PosResolver sentinelPos = new ProxyBlockFactory.PosResolver() {
            @Override
            public int[] resolve(Object level, Object posOrTile, int versionTag) {
                return null;
            }
        };
        final ProxyBlockFactory.StackCodec sentinelCodec = new ProxyBlockFactory.StackCodec() {
            @Override public Object emptyStack(int versionTag) { return null; }
            @Override public Object toStack(PortMirrorContainer.Slot slot, int versionTag) { return null; }
            @Override public long[] fromStack(Object stack, int versionTag) { return null; }
        };
        ProxyBlockFactory.setPosResolver(sentinelPos);
        ProxyBlockFactory.setStackCodec(sentinelCodec);
        try {
            Instrumentation throwFirstInst = (Instrumentation) Proxy.newProxyInstance(
                    HostCoreLifecycleStressTest.class.getClassLoader(),
                    new Class<?>[] { Instrumentation.class },
                    new InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, Method method, Object[] args) {
                            if ("addTransformer".equals(method.getName())) {
                                throw new IllegalStateException("injected first addTransformer failure");
                            }
                            return method.getReturnType() == boolean.class ? Boolean.FALSE : null;
                        }
                    });
            boolean earlyThrew = false;
            try {
                HostCoreAgent.Boot.install(throwFirstInst, "mc=1.21.1,headless=true", null, failGameDir);
            } catch (IllegalStateException expected) {
                earlyThrew = true;
            }
            check(earlyThrew, "early addTransformer failure propagated");
            check(readStaticField(ProxyBlockFactory.class, "posResolver") == sentinelPos,
                    "early failure preserved unrelated ProxyBlockFactory.posResolver");
            check(readStaticField(ProxyBlockFactory.class, "stackCodec") == sentinelCodec,
                    "early failure preserved unrelated ProxyBlockFactory.stackCodec");
        } finally {
            ProxyBlockFactory.setPosResolver(null);
            ProxyBlockFactory.setStackCodec(null);
        }

        // 3. DualSpscRing and ChunkIngestBridge reject non-8-byte-aligned non-zero base addresses.
        OffHeapRegion raw = backend.allocAligned(DualSpscRing.HEADER_BYTES + 256L, HostAbi.ALIGNMENT);
        DualSpscRing.initialize(raw, 256L);
        AliasedOffHeapRegion unaligned = new AliasedOffHeapRegion(raw, 0x1001L);
        boolean threwDualInit = false;
        try { DualSpscRing.initialize(unaligned, 256L); } catch (IllegalArgumentException e) { threwDualInit = true; }
        check(threwDualInit, "DualSpscRing.initialize rejects misaligned base address");
        boolean threwDualAttach = false;
        try { DualSpscRing.attach(unaligned); } catch (IllegalArgumentException e) { threwDualAttach = true; }
        check(threwDualAttach, "DualSpscRing.attach rejects misaligned base address");
        boolean threwChunkInit = false;
        try { ChunkIngestBridge.initRing(unaligned, 256L); } catch (IllegalArgumentException e) { threwChunkInit = true; }
        check(threwChunkInit, "ChunkIngestBridge.initRing rejects misaligned base address");
        boolean threwChunkCap = false;
        try { ChunkIngestBridge.capacity(unaligned); } catch (IllegalArgumentException e) { threwChunkCap = true; }
        check(threwChunkCap, "ChunkIngestBridge.capacity rejects misaligned base address");

        // 4. ARM64 acquire/release ordering for CAP and DROPPED on DualSpscRing and ChunkIngestBridge.
        RecordingOffHeapRegion rec = new RecordingOffHeapRegion(raw);
        DualSpscRing dual = DualSpscRing.initialize(rec, 128L);
        check(!rec.plainStores.contains(Long.valueOf(DualSpscRing.RING_OFF_CAP)),
                "DualSpscRing.initialize does not plain-store CAP");
        check(!rec.plainStores.contains(Long.valueOf(DualSpscRing.RING_OFF_DROPPED)),
                "DualSpscRing.initialize does not plain-store DROPPED");
        check(rec.releaseStores.size() >= 4
                && rec.releaseStores.get(rec.releaseStores.size() - 1).longValue() == DualSpscRing.RING_OFF_CAP,
                "DualSpscRing.initialize release-stores CAP last");
        rec.clearLog();
        dual.reset();
        check(rec.releaseStores.contains(Long.valueOf(DualSpscRing.RING_OFF_DROPPED)),
                "DualSpscRing.reset release-stores DROPPED");

        rec.clearLog();
        ChunkIngestBridge.initRing(rec, 64L);
        check(!rec.plainStores.contains(Long.valueOf(ChunkIngestBridge.RING_OFF_CAP)),
                "ChunkIngestBridge.initRing does not plain-store CAP");
        check(!rec.plainStores.contains(Long.valueOf(ChunkIngestBridge.RING_OFF_DROPPED)),
                "ChunkIngestBridge.initRing does not plain-store DROPPED");
        check(rec.releaseStores.size() >= 4
                && rec.releaseStores.get(rec.releaseStores.size() - 1).longValue() == ChunkIngestBridge.RING_OFF_CAP,
                "ChunkIngestBridge.initRing release-stores CAP last");
        rec.clearLog();
        checkEq(64L, ChunkIngestBridge.capacity(rec), "ChunkIngestBridge.capacity == 64");
        check(rec.acquireLoads.contains(Long.valueOf(ChunkIngestBridge.RING_OFF_CAP)),
                "ChunkIngestBridge.capacity acquire-loads CAP");
        rec.clearLog();
        check(ChunkIngestBridge.writeUniform(rec, 0, 0, 0, 0, 1, false, 1, 0, 0, null, null, null), "chunk fill");
        check(!ChunkIngestBridge.writeUniform(rec, 0, 0, 0, 0, 2, false, 1, 0, 0, null, null, null), "chunk overflow");
        check(rec.releaseStores.contains(Long.valueOf(ChunkIngestBridge.RING_OFF_DROPPED)),
                "ChunkIngestBridge overflow release-stores DROPPED");
        rec.clearLog();
        checkEq(1L, ChunkIngestBridge.dropped(rec), "ChunkIngestBridge.dropped == 1");
        check(rec.acquireLoads.contains(Long.valueOf(ChunkIngestBridge.RING_OFF_DROPPED)),
                "ChunkIngestBridge.dropped acquire-loads DROPPED");
        rec.clearLog();
        ChunkIngestBridge.resetRing(rec);
        check(rec.releaseStores.contains(Long.valueOf(ChunkIngestBridge.RING_OFF_DROPPED)),
                "ChunkIngestBridge.resetRing release-stores DROPPED");
    }

    private static Object readStaticField(Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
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
