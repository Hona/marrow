package com.marrow.probe;

import java.io.*;
import java.lang.classfile.*;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.instruction.ConstantInstruction;
import java.lang.classfile.instruction.InvokeDynamicInstruction;
import java.lang.classfile.instruction.NewMultiArrayInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.NewPrimitiveArrayInstruction;
import java.lang.classfile.instruction.NewReferenceArrayInstruction;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.*;
import java.util.regex.*;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

public final class BenchProbeSelfTest {
    private static int passed;

    public static void main(String[] args) throws Throwable {
        Path buildDir = Paths.get(args.length > 0 ? args[0] : "host/build").toAbsolutePath();
        Path jarPath = buildDir.resolve("bench-probe.jar");
        Path offscreenJar = buildDir.resolve("offscreen-surface.jar");
        Path tmp = Files.createTempDirectory("marrow-probe-test-");
        try {
            testJarManifestAndJava8Classfile(jarPath);
            testBytecodePatchGuards();
            testZeroAllocHotPath();
            testWarmupCountAndJsonFormat(tmp);
            testMinMsJsonEmission(tmp);
            testNestedSwapGuard(tmp);
            testWorldWaitAndViewport(tmp);
            testSettleMsDelayAndClamping(tmp);
            testWaitWorldInspectionFailure(tmp);
            testViewportFailureAndStaleSizeCleared(tmp);
            testEarlyDisplayThreadIgnored(tmp);
            testHideHudAndHand(tmp);
            testHideHandEnforcement(tmp);
            testHideHudEnforcement(tmp);
            testQuitExitCodeOnRejection(jarPath, tmp);
            testCameraTimeRdParsingAndOverrides(tmp);
            testFabricIntermediaryHook(tmp);
            testSyntheticClassfilePatchAndVerify();
            testPngEncoderRoundTrip();
            testJsonEscape();
            testGlInfoAndVerifyPngEndToEnd(tmp);
            testMissingCompanionJarSkip(tmp);
            testRealPrismClasses();
            testHeadlessGlfwCreateWindowTransform(tmp);
            testRenderpearlAndSdlHeadlessTransform(jarPath, offscreenJar, tmp);
            testKind4LatchAndSdlSuppression(tmp);
            testRenderpearlVerifyPngFormatsAndLoaderOrder(tmp);
            testWaitChunksAndRequireSettled(jarPath, tmp);
            testCameraMotionParsingAndStep(tmp);
            testOffscreenSurfaceAgent(jarPath, offscreenJar, tmp);
            testV2Sdl3MetricsFlightAndFormats(tmp);
            testReviewFixesSpectatorGatingAndFlight(tmp);
            System.out.println("[BenchProbeSelfTest] ALL " + passed + " CHECKS PASSED");
        } finally {
            try (var s = Files.walk(tmp)) {
                s.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (IOException e) { System.err.println("[BenchProbeSelfTest] cleanup failed: " + p + ": " + e); }
                });
            }
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError("FAIL: " + msg);
        passed++;
    }

    private static void testJarManifestAndJava8Classfile(Path jarPath) throws Exception {
        check(Files.isRegularFile(jarPath), "bench-probe.jar exists: " + jarPath);
        try (JarFile jf = new JarFile(jarPath.toFile())) {
            java.util.jar.Attributes a = jf.getManifest().getMainAttributes();
            check("com.marrow.probe.BenchProbeAgent".equals(a.getValue("Premain-Class")), "Premain-Class set");
            check("com.marrow.probe.BenchProbeAgent".equals(a.getValue("Agent-Class")), "Agent-Class set");
            int classes = 0;
            Enumeration<JarEntry> en = jf.entries();
            while (en.hasMoreElements()) {
                JarEntry je = en.nextElement();
                if (!je.getName().endsWith(".class")) continue;
                classes++;
                byte[] bytes = jf.getInputStream(je).readAllBytes();
                ClassModel cm = ClassFile.of().parse(bytes);
                check(cm.majorVersion() == 52, je.getName() + " major version must be 52 (Java 8), got " + cm.majorVersion());
                var errs = ClassFile.of().verify(bytes);
                check(errs.isEmpty(), je.getName() + " verifies cleanly: " + errs);
                if (je.getName().endsWith("BenchProbeAgent$Hook.class")) {
                    Set<Integer> captureConsts = new HashSet<>();
                    for (MethodModel mm : cm.methods()) {
                        String mn = mm.methodName().stringValue();
                        if (mn.equals("recordFrame") || mn.equals("onGlfw") || mn.equals("onSdl") || mn.equals("onDisplay")
                            || mn.equals("onRenderpearl") || mn.equals("onRenderpearlBlit")
                            || mn.equals("stepFlight") || mn.equals("interpolateFlight")
                            || mn.equals("applyPose") || mn.equals("enqueueServerSync")) {
                            mm.code().ifPresent(code -> {
                                for (CodeElement ce : code) {
                                    boolean alloc = ce instanceof NewObjectInstruction
                                        || ce instanceof NewPrimitiveArrayInstruction
                                        || ce instanceof NewReferenceArrayInstruction
                                        || ce instanceof NewMultiArrayInstruction
                                        || ce instanceof InvokeDynamicInstruction;
                                    check(!alloc, "hot method " + mn + " must not allocate: " + ce);
                                }
                            });
                        } else if (mn.equals("captureVerifyPng")) {
                            mm.code().ifPresent(code -> {
                                for (CodeElement ce : code) {
                                    if (ce instanceof ConstantInstruction ci && ci.constantValue() instanceof Integer iv) {
                                        captureConsts.add(iv);
                                    }
                                }
                            });
                        }
                    }
                    check(captureConsts.contains(0x8CAA), "captureVerifyPng references GL_READ_FRAMEBUFFER_BINDING (0x8CAA)");
                    check(captureConsts.contains(0x8CA8), "captureVerifyPng references GL_READ_FRAMEBUFFER (0x8CA8)");
                    check(captureConsts.contains(0x88ED), "captureVerifyPng references GL_PIXEL_PACK_BUFFER_BINDING (0x88ED)");
                    check(captureConsts.contains(0x88EB), "captureVerifyPng references GL_PIXEL_PACK_BUFFER (0x88EB)");
                }
            }
            check(classes == 2, "expected exactly 2 classes in bench-probe.jar, got " + classes);
        }
    }

    private static void testBytecodePatchGuards() {
        check(BenchProbeAgent.patchStatic(null, "f", "()V", "onDisplay") == null, "null input");
        check(BenchProbeAgent.patchStatic(new byte[4], "f", "()V", "onDisplay") == null, "short input");
        check(BenchProbeAgent.patchStatic(new byte[64], "f", "()V", "onDisplay") == null, "bad magic");
        check(BenchProbeAgent.transformClass("java/lang/String", new byte[64]) == null, "unrelated class ignored");
        check(BenchProbeAgent.transformClass("net/minecraft/client/Minecraft", new byte[64]) == null, "Minecraft bytecode untouched");
        check(BenchProbeAgent.transformClass("net/minecraft/class_310", new byte[64]) == null, "Fabric Intermediary class_310 bytecode untouched");
        check(BenchProbeAgent.transformClass("fgo", new byte[64]) == null, "1.21.1 fgo bytecode untouched");
        check(BenchProbeAgent.transformClass("bao", new byte[64]) == null, "1.7.10 bao bytecode untouched");
        check(BenchProbeAgent.isMinecraftClass("net/minecraft/client/Minecraft"), "recognizes Mojang Minecraft");
        check(BenchProbeAgent.isMinecraftClass("net/minecraft/class_310"), "recognizes Fabric Intermediary class_310");
        check(BenchProbeAgent.isMinecraftClass("fgo"), "recognizes 1.21.1 obf fgo");
        check(BenchProbeAgent.isMinecraftClass("bao"), "recognizes 1.7.10 obf bao");
        check(!BenchProbeAgent.isMinecraftClass("net/minecraft/class_311"), "rejects unrelated intermediary class");
        check(!BenchProbeAgent.isMinecraftClass("java/lang/String"), "rejects java.lang.String");
        check(!BenchProbeAgent.isMinecraftClass(null) && !BenchProbeAgent.isMinecraftClass(""), "rejects null/empty");
    }

    private static void testZeroAllocHotPath() {
        System.setProperty("bench.probe.warmup", "0");
        System.setProperty("bench.probe.frames", "20000");
        System.setProperty("bench.probe.out", "");
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "");
        BenchProbeAgent.Hook.init();
        BenchProbeAgent.Hook.onGlfw(0L);
        check(BenchProbeAgent.Hook.state == 2, "state enters measuring GLFW (2)");
        for (int i = 0; i < 12000; i++) BenchProbeAgent.Hook.onGlfw(0L);

        var tmb = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().threadId();
        long before = tmb.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 5000; i++) BenchProbeAgent.Hook.onGlfw(0L);
        long after = tmb.getThreadAllocatedBytes(tid);
        check(after - before == 0L, "onGlfw/recordFrame allocated bytes: " + (after - before));
        check(BenchProbeAgent.Hook.count == 17000, "count matches 17000, got " + BenchProbeAgent.Hook.count);

        // Also verify ON_PRESENT / ON_BLIT Consumer fast path is zero-allocation (and onSdl is suppressed).
        check(BenchProbeAgent.Hook.ON_PRESENT != null && BenchProbeAgent.Hook.ON_BLIT != null
            && BenchProbeAgent.Hook.ON_SDL != null, "ON_PRESENT/ON_BLIT/ON_SDL non-null");
        Object surf = new Object(), view = new Object();
        BenchProbeAgent.Hook.init();
        BenchProbeAgent.Hook.markRenderpearlSeen();
        BenchProbeAgent.Hook.ON_BLIT.accept(view);
        BenchProbeAgent.Hook.ON_PRESENT.accept(surf);
        check(BenchProbeAgent.Hook.state == 6, "state enters measuring Renderpearl (6)");
        for (int i = 0; i < 12000; i++) {
            BenchProbeAgent.Hook.ON_BLIT.accept(view);
            BenchProbeAgent.Hook.ON_SDL.accept(99L);
            BenchProbeAgent.Hook.ON_PRESENT.accept(surf);
        }
        long b2 = tmb.getThreadAllocatedBytes(tid);
        for (int i = 0; i < 5000; i++) {
            BenchProbeAgent.Hook.ON_BLIT.accept(view);
            BenchProbeAgent.Hook.ON_SDL.accept(99L);
            BenchProbeAgent.Hook.ON_PRESENT.accept(surf);
        }
        long a2 = tmb.getThreadAllocatedBytes(tid);
        check(a2 - b2 == 0L, "ON_BLIT/ON_PRESENT/onSdl allocated bytes: " + (a2 - b2));
        check(BenchProbeAgent.Hook.count == 17000, "Renderpearl count matches 17000, got " + BenchProbeAgent.Hook.count);

        // Verify Hook.init() pre-interned Hook's CONSTANT_String pool to avoid C2 resolve_string_constants allocs.
        try {
            var fPinned = BenchProbeAgent.Hook.class.getDeclaredField("pinnedStrings");
            fPinned.setAccessible(true);
            String[] pinned = (String[]) fPinned.get(null);
            check(pinned != null && pinned.length > 100, "Hook.pinnedStrings populated: " + (pinned == null ? "null" : pinned.length));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void testWarmupCountAndJsonFormat(Path tmp) throws Exception {
        Path out = tmp.resolve("trial.json");
        System.setProperty("bench.probe.warmup", "5");
        System.setProperty("bench.probe.frames", "12");
        System.setProperty("bench.probe.width", "1920");
        System.setProperty("bench.probe.height", "1080");
        System.setProperty("bench.probe.out", out.toString());
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "");
        BenchProbeAgent.Hook.init();
        // 1 baseline + 5 warmup + 12 measured = 18 swaps
        for (int i = 0; i < 17; i++) {
            BenchProbeAgent.Hook.onGlfw(0L);
            check(!Files.exists(out), "must not finish early at swap " + i);
        }
        BenchProbeAgent.Hook.onGlfw(0L);
        check(Files.isRegularFile(out), "trial.json written on exact 18th swap");
        // Extra swaps are ignored
        BenchProbeAgent.Hook.onGlfw(0L);
        check(BenchProbeAgent.Hook.count == 12, "count locked at 12");

        String json = Files.readString(out, StandardCharsets.UTF_8);
        check(json.contains("\"gl_width\":null"), "gl_width null when viewport query fails: " + json);
        check(json.contains("\"gl_height\":null"), "gl_height null when viewport query fails: " + json);
        check(BenchProbeAgent.Hook.state == -1, "unverified viewport sets rejected state=-1");
        check(json.contains("\"gl_vendor\":null"), "gl_vendor null when GL11 absent: " + json);
        check(json.contains("\"gl_renderer\":null"), "gl_renderer null when GL11 absent: " + json);
        check(json.contains("\"gl_version\":null"), "gl_version null when GL11 absent: " + json);
        check(json.contains("\"verify_png_written\":false"), "verify_png_written false when unset: " + json);
        check(json.contains("\"verify_png_sha256\":null"), "verify_png_sha256 null when unset: " + json);
        check(Pattern.compile("\"cold_startup_ms\":[0-9]+\\.[0-9]{2}").matcher(json).find(), "cold_startup_ms numeric");
        check(Pattern.compile("\"world_join_ms\":[0-9]+\\.[0-9]{2}").matcher(json).find(), "world_join_ms numeric");
        check(json.contains("\"draw_calls_per_frame\":null"), "draw_calls_per_frame null");
        check(json.contains("\"warmup_frames\":5"), "warmup_frames=5");
        check(json.contains("\"measured_frames\":12"), "measured_frames=12");
        check(Pattern.compile("\"heap_used_mb\":[0-9]+\\.[0-9]").matcher(json).find(), "heap_used_mb numeric");
        check(Pattern.compile("\"heap_total_mb\":[0-9]+\\.[0-9]").matcher(json).find(), "heap_total_mb numeric");
        Matcher m = Pattern.compile("\"frame_ns\":\\[([0-9,]+)\\]").matcher(json);
        check(m.find(), "frame_ns array present");
        String[] parts = m.group(1).split(",");
        check(parts.length == 12, "frame_ns length == 12, got " + parts.length);
        long minNs = Long.MAX_VALUE;
        for (String p : parts) {
            long v = Long.parseLong(p);
            check(v > 0L, "frame_ns entry > 0: " + p);
            if (v < minNs) minNs = v;
        }
        String expMin = String.format(java.util.Locale.ROOT, "%.4f", Double.valueOf(minNs * 1e-6));
        check(json.contains("\"min_ms\":" + expMin + ","), "min_ms matches min(frame_ns): expected " + expMin + " in " + json);
    }

    private static void testMinMsJsonEmission(Path tmp) throws Exception {
        Class<?> hookCls = BenchProbeAgent.Hook.class;
        java.lang.reflect.Field fSamples = hookCls.getDeclaredField("samples");
        fSamples.setAccessible(true);
        Method mFinish = hookCls.getDeclaredMethod("finish");
        mFinish.setAccessible(true);

        // Deterministic positive samples: min(5_432_100, 1_234_567, 9_999_999) = 1.234567 ms -> 1.2346.
        Path outDet = tmp.resolve("min-ms-det.json");
        System.setProperty("bench.probe.warmup", "0");
        System.setProperty("bench.probe.frames", "3");
        System.setProperty("bench.probe.out", outDet.toString());
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "");
        BenchProbeAgent.Hook.init();
        long[] buf = (long[]) fSamples.get(null);
        buf[0] = 5_432_100L;
        buf[1] = 1_234_567L;
        buf[2] = 9_999_999L;
        BenchProbeAgent.Hook.count = 3;
        mFinish.invoke(null);
        String jDet = Files.readString(outDet, StandardCharsets.UTF_8);
        check(jDet.contains("\"min_ms\":1.2346,"), "deterministic min_ms=1.2346: " + jDet);

        // Zero measured frames: min_ms must emit JSON null.
        Path outZero = tmp.resolve("min-ms-zero.json");
        System.setProperty("bench.probe.out", outZero.toString());
        BenchProbeAgent.Hook.init();
        BenchProbeAgent.Hook.count = 0;
        mFinish.invoke(null);
        String jZero = Files.readString(outZero, StandardCharsets.UTF_8);
        check(jZero.contains("\"min_ms\":null,"), "zero-frame min_ms=null: " + jZero);
        for (String k : new String[] { "p50_ms", "p95_ms", "p99_ms", "p999_ms", "max_ms", "avg_fps", "med_fps", "p1_low_fps", "p01_low_fps", "first_frame_ms", "sampling_start_ms", "present_hook_kind" }) {
            check(jZero.contains("\"" + k + "\":null"), "zero-frame " + k + "=null: " + jZero);
        }
        check(jZero.contains("\"spikes_gt_16_7ms\":0,") && jZero.contains("\"spikes_gt_33_3ms\":0,") && jZero.contains("\"spikes_gt_100ms\":0,"),
            "zero-frame spikes=0: " + jZero);

        // Deterministic 10-frame summary metrics, spike thresholds, and unsorted frame_ns preservation.
        Path outSum = tmp.resolve("summary-det.json");
        System.setProperty("bench.probe.frames", "10");
        System.setProperty("bench.probe.out", outSum.toString());
        BenchProbeAgent.Hook.init();
        long[] sbuf = (long[]) fSamples.get(null);
        long[] vals = {
            10_000_000L, 120_000_000L, 5_000_000L, 16_700_000L, 16_700_001L,
            33_300_000L, 40_000_000L, 2_000_000L, 4_000_000L, 10_000_000L
        };
        System.arraycopy(vals, 0, sbuf, 0, vals.length);
        BenchProbeAgent.Hook.count = vals.length;
        mFinish.invoke(null);
        String jSum = Files.readString(outSum, StandardCharsets.UTF_8);
        // Sorted (ms): [2, 4, 5, 10, 10, 16.7, 16.700001, 33.3, 40, 120]
        // >16.7ms: 16.700001, 33.3, 40, 120 -> 4; >33.3ms: 40, 120 -> 2; >100ms: 120 -> 1
        // Nearest-rank (n=10): p50=idx 4 (10.0), p95=idx 9 (120.0), p99=idx 9 (120.0), p999=idx 9 (120.0)
        check(jSum.contains("\"spikes_gt_16_7ms\":4,"), "spikes_gt_16_7ms=4: " + jSum);
        check(jSum.contains("\"spikes_gt_33_3ms\":2,"), "spikes_gt_33_3ms=2: " + jSum);
        check(jSum.contains("\"spikes_gt_100ms\":1,"), "spikes_gt_100ms=1: " + jSum);
        check(jSum.contains("\"min_ms\":2.0000,"), "min_ms=2.0000: " + jSum);
        check(jSum.contains("\"p50_ms\":10.0000,"), "p50_ms=10.0000: " + jSum);
        check(jSum.contains("\"p95_ms\":120.0000,"), "p95_ms=120.0000: " + jSum);
        check(jSum.contains("\"p99_ms\":120.0000,"), "p99_ms=120.0000: " + jSum);
        check(jSum.contains("\"p999_ms\":120.0000,"), "p999_ms=120.0000: " + jSum);
        check(jSum.contains("\"max_ms\":120.0000,"), "max_ms=120.0000: " + jSum);
        check(jSum.contains("\"med_fps\":100.00,"), "med_fps=100.00: " + jSum);
        check(jSum.contains("\"p1_low_fps\":8.33,"), "p1_low_fps=8.33: " + jSum);
        check(jSum.contains("\"p01_low_fps\":8.33,"), "p01_low_fps=8.33: " + jSum);
        check(jSum.contains("\"avg_fps\":38.80,"), "avg_fps=38.80: " + jSum);
        check(jSum.contains("\"frame_ns\":[10000000,120000000,5000000,"), "frame_ns keeps chronological order: " + jSum);

        // Cross-platform RSS / peak RSS check on JDK 25 (with --enable-native-access=ALL-UNNAMED).
        Matcher mRss = Pattern.compile("\"rss_mb_steady\":([0-9]+\\.[0-9])").matcher(jSum);
        Matcher mPeak = Pattern.compile("\"rss_mb_peak\":([0-9]+\\.[0-9])").matcher(jSum);
        String osLow = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (osLow.contains("win") || osLow.contains("linux") || osLow.contains("mac")) {
            check(mRss.find(), "rss_mb_steady populated on " + osLow + ": " + jSum);
            check(mPeak.find(), "rss_mb_peak populated on " + osLow + ": " + jSum);
            double rss = Double.parseDouble(mRss.group(1)), peak = Double.parseDouble(mPeak.group(1));
            check(rss > 0.0 && peak >= rss, "rss_mb_peak >= rss_mb_steady > 0: " + rss + " / " + peak);
            if (osLow.contains("win")) {
                check(Pattern.compile("\"private_mb_steady\":[0-9]+\\.[0-9]").matcher(jSum).find(), "private_mb_steady on Windows: " + jSum);
            } else if (osLow.contains("mac")) {
                check(Pattern.compile("\"footprint_mb_peak\":[0-9]+\\.[0-9]").matcher(jSum).find(), "footprint_mb_peak on macOS: " + jSum);
            }
        }
        clearProbeProps();
    }

    private static void testNestedSwapGuard(Path tmp) throws Exception {
        Path out = tmp.resolve("nested.json");
        System.setProperty("bench.probe.warmup", "0");
        System.setProperty("bench.probe.frames", "4");
        System.setProperty("bench.probe.width", "800");
        System.setProperty("bench.probe.height", "600");
        System.setProperty("bench.probe.out", out.toString());
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "");
        BenchProbeAgent.Hook.init();
        // Simulate Display.swapBuffers calling SDL_GL_SwapWindow inside: first seen locks kind=2 (SDL)
        for (int i = 0; i < 5; i++) {
            BenchProbeAgent.Hook.onSdl(0L);
            BenchProbeAgent.Hook.onDisplay();
        }
        check(Files.isRegularFile(out), "nested swap wrote output once");
        check(BenchProbeAgent.Hook.count == 4, "no double-counting nested swaps");
    }

    public static final class FakeMc {
        public static FakeMc INST;
        public Object level;
        public Object screen;
        private Object overlay;
        public static FakeMc getInstance() { return INST; }
    }

    private static void testWorldWaitAndViewport(Path tmp) throws Exception {
        Path out = tmp.resolve("world.json");
        FakeMc mc = new FakeMc();
        mc.overlay = new Object();
        FakeMc.INST = mc;
        System.setProperty("bench.probe.warmup", "2");
        System.setProperty("bench.probe.frames", "3");
        System.setProperty("bench.probe.width", "1280");
        System.setProperty("bench.probe.height", "720");
        System.setProperty("bench.probe.settle", "2");
        System.setProperty("bench.probe.out", out.toString());
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "blood_bench");
        BenchProbeAgent.Hook.init();
        BenchProbeAgent.Hook.setMc(FakeMc.class.getName(), FakeMc.class.getClassLoader());
        // Splash screen active: must stay in state 0
        for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
        check(BenchProbeAgent.Hook.state == 0, "waits during splash overlay");
        // Title screen: splash done, still waiting for world
        mc.overlay = null; mc.screen = new Object();
        for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
        check(BenchProbeAgent.Hook.state == 0, "waits on title screen");
        // Loading terrain: level set, screen still non-null
        mc.level = new Object();
        for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
        check(BenchProbeAgent.Hook.state == 0, "waits while loading screen open");
        // In world: 2 settle + 2 warmup + 3 measured = 7 swaps
        mc.screen = null;
        for (int i = 0; i < 6; i++) {
            BenchProbeAgent.Hook.onGlfw(0L);
            check(!Files.exists(out), "world trial must not finish early at " + i);
        }
        BenchProbeAgent.Hook.onGlfw(0L);
        check(Files.isRegularFile(out), "world trial finished after settle+warmup+frames");
        BenchProbeAgent.Hook.setMc(null, null);
        clearProbeProps();
    }

    public static final class FakeMcMissingLevel {
        public static FakeMcMissingLevel INST = new FakeMcMissingLevel();
        public Object screen;
        public static FakeMcMissingLevel getInstance() { return INST; }
    }

    public static final class FakeMcMissingGetter {
        public Object level = new Object();
        public Object screen;
    }

    private static void setSwapLoaderRaw(ClassLoader cl) throws Exception {
        java.lang.reflect.Field f = BenchProbeAgent.Hook.class.getDeclaredField("swapCl");
        f.setAccessible(true);
        f.set(null, cl);
    }

    private static void testWaitWorldInspectionFailure(Path tmp) throws Exception {
        clearProbeProps();
        try {
            // 1. Missing level field fails on first swap when waitWorld=true (never falls back on swap 61).
            Path outNoLvl = tmp.resolve("wait-no-level.json");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.settle", "1");
            System.setProperty("bench.probe.world", "blood_bench");
            System.setProperty("bench.probe.out", outNoLvl.toString());
            System.setProperty("bench.probe.quit", "false");
            String errNoLvl = captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                BenchProbeAgent.Hook.setMc(FakeMcMissingLevel.class.getName(), FakeMcMissingLevel.class.getClassLoader());
                BenchProbeAgent.Hook.onGlfw(0L);
                check(BenchProbeAgent.Hook.state == -1, "missing level fails immediately with waitWorld=true");
                for (int i = 0; i < 100; i++) BenchProbeAgent.Hook.onGlfw(0L);
            });
            check(!Files.exists(outNoLvl), "missing level must not write trial.json");
            check(BenchProbeAgent.Hook.count == 0, "missing level must record zero frames");
            check(errNoLvl.contains("level field") && errNoLvl.contains("trial failed"), "stderr explains missing level: " + errNoLvl);

            // 2. Missing instance getter fails on first swap when waitWorld=true.
            Path outNoGet = tmp.resolve("wait-no-getter.json");
            System.setProperty("bench.probe.out", outNoGet.toString());
            String errNoGet = captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                BenchProbeAgent.Hook.setMc(FakeMcMissingGetter.class.getName(), FakeMcMissingGetter.class.getClassLoader());
                BenchProbeAgent.Hook.onGlfw(0L);
                check(BenchProbeAgent.Hook.state == -1, "missing getter fails immediately with waitWorld=true");
                for (int i = 0; i < 100; i++) BenchProbeAgent.Hook.onGlfw(0L);
            });
            check(!Files.exists(outNoGet), "missing getter must not write trial.json");
            check(errNoGet.contains("instance getter") && errNoGet.contains("trial failed"), "stderr explains missing getter: " + errNoGet);

            // 3. ClassNotFoundException stays pending for 59 swaps, then fails on retry 60.
            Path outCnf = tmp.resolve("wait-cnf.json");
            System.setProperty("bench.probe.out", outCnf.toString());
            String errCnf = captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                BenchProbeAgent.Hook.setMc("com.marrow.probe.DoesNotExistMc", FakeMc.class.getClassLoader());
                for (int i = 0; i < 59; i++) {
                    BenchProbeAgent.Hook.onGlfw(0L);
                    check(BenchProbeAgent.Hook.state == 0, "CNF remains pending at retry " + (i + 1));
                }
                BenchProbeAgent.Hook.onGlfw(0L);
                check(BenchProbeAgent.Hook.state == -1, "CNF fails terminally at retry 60");
                for (int i = 0; i < 40; i++) BenchProbeAgent.Hook.onGlfw(0L);
            });
            check(!Files.exists(outCnf), "CNF exhaustion must not write trial.json");
            check(errCnf.contains("trial failed"), "stderr explains CNF failure: " + errCnf);

            // 4. Explicit waitWorld=false keeps delay-only startup even when MC class lacks level field.
            Path outDelay = tmp.resolve("wait-false-delay.json");
            System.setProperty("bench.probe.waitWorld", "false");
            System.setProperty("bench.probe.delayFrames", "3");
            System.setProperty("bench.probe.warmup", "1");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.out", outDelay.toString());
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcMissingLevel.class.getName(), FakeMcMissingLevel.class.getClassLoader());
            for (int i = 0; i < 3; i++) {
                BenchProbeAgent.Hook.onGlfw(0L);
                check(BenchProbeAgent.Hook.state == 0, "waitWorld=false waits during delay swap " + i);
            }
            BenchProbeAgent.Hook.onGlfw(0L);
            check(BenchProbeAgent.Hook.state == 1, "waitWorld=false enters warmup after delay");
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            check(Files.isRegularFile(outDelay), "waitWorld=false completes after delay+warmup+frames");
            check(BenchProbeAgent.Hook.count == 2, "waitWorld=false records expected frame count");
        } finally {
            BenchProbeAgent.Hook.setMc(null, null);
            clearProbeProps();
        }
    }

    private static void testViewportFailureAndStaleSizeCleared(Path tmp) throws Exception {
        clearProbeProps();
        Path vpCls = compileSources(tmp.resolve("vp-src"), tmp.resolve("vp-cls"), Map.of(
            "org/lwjgl/glfw/GLFW.java", """
                package org.lwjgl.glfw;
                public final class GLFW {
                    public static int calls;
                    public static int[] widths = new int[0];
                    public static int[] heights = new int[0];
                    public static boolean[] fail = new boolean[0];
                    public static void reset() { calls = 0; widths = new int[0]; heights = new int[0]; fail = new boolean[0]; }
                    public static void glfwGetFramebufferSize(long win, int[] w, int[] h) {
                        int idx = calls++;
                        if (idx < fail.length && fail[idx]) throw new RuntimeException("glfw query failed");
                        if (idx < widths.length && idx < heights.length) { w[0] = widths[idx]; h[0] = heights[idx]; }
                    }
                }
                """,
            "org/lwjgl/opengl/Display.java", """
                package org.lwjgl.opengl;
                public final class Display {
                    public static int calls;
                    public static int width = 800;
                    public static int height = 600;
                    public static boolean failSecond;
                    public static void reset() { calls = 0; width = 800; height = 600; failSecond = false; }
                    public static float getPixelScaleFactor() { return 1.0f; }
                    public static int getWidth() {
                        if (++calls >= 2 && failSecond) throw new RuntimeException("display query failed");
                        return width;
                    }
                    public static int getHeight() { return height; }
                }
                """,
            "org/lwjgl/opengl/GL11.java", """
                package org.lwjgl.opengl;
                import java.nio.ByteBuffer;
                public final class GL11 {
                    public static int vpW;
                    public static int vpH;
                    public static boolean failVp;
                    public static int readCalls;
                    public static void reset() { vpW = 0; vpH = 0; failVp = false; readCalls = 0; }
                    public static String glGetString(int n) { return "mock"; }
                    public static int glGetInteger(int p) { return 0; }
                    public static void glPixelStorei(int p, int v) {}
                    public static int glGetError() { return 0; }
                    public static void glGetIntegerv(int pname, int[] out) {
                        if (pname == 0x0BA2) {
                            if (failVp) throw new RuntimeException("gl viewport failed");
                            out[0] = 0; out[1] = 0; out[2] = vpW; out[3] = vpH;
                        }
                    }
                    public static void glReadPixels(int x, int y, int w, int h, int f, int t, ByteBuffer b) { readCalls++; }
                }
                """
        ));
        try (var cl = new java.net.URLClassLoader(new java.net.URL[] { vpCls.toUri().toURL() }, null)) {
            Class<?> cGlfw = cl.loadClass("org.lwjgl.glfw.GLFW");
            Class<?> cDisp = cl.loadClass("org.lwjgl.opengl.Display");
            Class<?> cGl = cl.loadClass("org.lwjgl.opengl.GL11");
            Method rGlfw = cGlfw.getMethod("reset");
            Method rDisp = cDisp.getMethod("reset");
            Method rGl = cGl.getMethod("reset");
            setSwapLoaderRaw(cl);
            BenchProbeAgent.Hook.setGlLoader(cl);
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.width", "1920");
            System.setProperty("bench.probe.height", "1080");
            System.setProperty("bench.probe.world", "");
            System.setProperty("bench.probe.quit", "false");

            // 1. Both GLFW and GL11 fail: requested 1920x1080 must NOT be echoed; capture skipped.
            rGlfw.invoke(null); rGl.invoke(null);
            cGlfw.getField("fail").set(null, new boolean[] { true, true });
            cGl.getField("failVp").setBoolean(null, true);
            Path out1 = tmp.resolve("vp-both-fail.json");
            Path png1 = tmp.resolve("vp-both-fail.png");
            System.setProperty("bench.probe.out", out1.toString());
            System.setProperty("bench.probe.verifyPng", png1.toString());
            captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(77L);
            });
            String j1 = Files.readString(out1, StandardCharsets.UTF_8);
            check(j1.contains("\"gl_width\":null") && j1.contains("\"gl_height\":null"), "both-fail emits null dims: " + j1);
            check(j1.contains("\"verify_png_written\":false"), "both-fail skips verifyPng: " + j1);
            check(!Files.exists(png1) && cGl.getField("readCalls").getInt(null) == 0, "both-fail skips glReadPixels");
            check(BenchProbeAgent.Hook.state == -1, "both-fail sets state=-1");

            // 2. Initial query succeeds (1920x1080), final query fails after resize: stale size must be cleared.
            rGlfw.invoke(null); rGl.invoke(null);
            cGlfw.getField("widths").set(null, new int[] { 1920, 0 });
            cGlfw.getField("heights").set(null, new int[] { 1080, 0 });
            cGlfw.getField("fail").set(null, new boolean[] { false, true });
            cGl.getField("failVp").setBoolean(null, true);
            Path out2 = tmp.resolve("vp-stale.json");
            Path png2 = tmp.resolve("vp-stale.png");
            System.setProperty("bench.probe.out", out2.toString());
            System.setProperty("bench.probe.verifyPng", png2.toString());
            captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(77L);
            });
            String j2 = Files.readString(out2, StandardCharsets.UTF_8);
            check(j2.contains("\"gl_width\":null") && j2.contains("\"gl_height\":null"), "failed final query clears stale size: " + j2);
            check(!Files.exists(png2) && cGl.getField("readCalls").getInt(null) == 0, "failed final query skips glReadPixels");
            check(BenchProbeAgent.Hook.state == -1, "failed final query sets state=-1");

            // 3. Initial query succeeds (1920x1080), final GLFW query returns 0x0 (minimized) even with stale GL viewport.
            rGlfw.invoke(null); rGl.invoke(null);
            cGlfw.getField("widths").set(null, new int[] { 1920, 0 });
            cGlfw.getField("heights").set(null, new int[] { 1080, 0 });
            cGl.getField("vpW").setInt(null, 1920);
            cGl.getField("vpH").setInt(null, 1080);
            Path out3 = tmp.resolve("vp-zero.json");
            Path png3 = tmp.resolve("vp-zero.png");
            System.setProperty("bench.probe.out", out3.toString());
            System.setProperty("bench.probe.verifyPng", png3.toString());
            captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(77L);
            });
            String j3 = Files.readString(out3, StandardCharsets.UTF_8);
            check(j3.contains("\"gl_width\":null") && j3.contains("\"gl_height\":null"), "0x0 final GLFW query yields null: " + j3);
            check(!Files.exists(png3) && cGl.getField("readCalls").getInt(null) == 0, "0x0 final GLFW query skips glReadPixels");
            check(BenchProbeAgent.Hook.state == -1, "0x0 final GLFW query sets state=-1");

            // 4. Resize during sampling (1920x1080 -> 1280x720) invalidates the trial and skips verifyPng.
            rGlfw.invoke(null); rGl.invoke(null);
            cGlfw.getField("widths").set(null, new int[] { 1920, 1280 });
            cGlfw.getField("heights").set(null, new int[] { 1080, 720 });
            Path out4 = tmp.resolve("vp-resized.json");
            Path png4 = tmp.resolve("vp-resized.png");
            System.setProperty("bench.probe.out", out4.toString());
            System.setProperty("bench.probe.verifyPng", png4.toString());
            String err4 = captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(77L);
            });
            String j4 = Files.readString(out4, StandardCharsets.UTF_8);
            check(j4.contains("\"gl_width\":null") && j4.contains("\"gl_height\":null"), "resize during sampling emits null dims: " + j4);
            check(j4.contains("\"verify_png_written\":false"), "resize during sampling skips verifyPng: " + j4);
            check(!Files.exists(png4) && cGl.getField("readCalls").getInt(null) == 0, "resize during sampling skips glReadPixels");
            check(BenchProbeAgent.Hook.state == -1, "resize during sampling sets state=-1");
            check(err4.contains("1920x1080 -> 1280x720"), "resize warning reports both sizes: " + err4);

            // 4b. Resize from 1280x720 to requested 1920x1080 during sampling is also rejected.
            rGlfw.invoke(null); rGl.invoke(null);
            cGlfw.getField("widths").set(null, new int[] { 1280, 1920 });
            cGlfw.getField("heights").set(null, new int[] { 720, 1080 });
            Path out4b = tmp.resolve("vp-resized-to-req.json");
            Path png4b = tmp.resolve("vp-resized-to-req.png");
            System.setProperty("bench.probe.out", out4b.toString());
            System.setProperty("bench.probe.verifyPng", png4b.toString());
            String err4b = captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(77L);
            });
            String j4b = Files.readString(out4b, StandardCharsets.UTF_8);
            check(j4b.contains("\"gl_width\":null") && j4b.contains("\"gl_height\":null"), "late resize to requested size emits null dims: " + j4b);
            check(!Files.exists(png4b) && cGl.getField("readCalls").getInt(null) == 0, "late resize skips glReadPixels");
            check(BenchProbeAgent.Hook.state == -1, "late resize sets state=-1");
            check(err4b.contains("1280x720 -> 1920x1080"), "late resize warning reports start and end: " + err4b);

            // 4c. Unknown start size (0x0) followed by 1920x1080 at finish is rejected.
            rGlfw.invoke(null); rGl.invoke(null);
            cGlfw.getField("widths").set(null, new int[] { 0, 1920 });
            cGlfw.getField("heights").set(null, new int[] { 0, 1080 });
            Path out4c = tmp.resolve("vp-start-zero.json");
            Path png4c = tmp.resolve("vp-start-zero.png");
            System.setProperty("bench.probe.out", out4c.toString());
            System.setProperty("bench.probe.verifyPng", png4c.toString());
            String err4c = captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(77L);
            });
            String j4c = Files.readString(out4c, StandardCharsets.UTF_8);
            check(j4c.contains("\"gl_width\":null") && j4c.contains("\"gl_height\":null"), "0x0 start query emits null dims: " + j4c);
            check(!Files.exists(png4c) && cGl.getField("readCalls").getInt(null) == 0, "0x0 start query skips glReadPixels");
            check(BenchProbeAgent.Hook.state == -1, "0x0 start query sets state=-1");
            check(err4c.contains("start of sampling"), "0x0 start warning notes start of sampling: " + err4c);

            // 4d. Resize before sampling begins (during warmup) is accepted when steady during sampling.
            rGlfw.invoke(null); rGl.invoke(null);
            cGlfw.getField("widths").set(null, new int[] { 1280, 1280 });
            cGlfw.getField("heights").set(null, new int[] { 720, 720 });
            Path out4d = tmp.resolve("vp-warmup-resize.json");
            System.setProperty("bench.probe.warmup", "2");
            System.setProperty("bench.probe.out", out4d.toString());
            System.clearProperty("bench.probe.verifyPng");
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.onGlfw(77L); // ready -> warmup (2 left)
            BenchProbeAgent.Hook.onGlfw(77L); // warmup 1 left
            check(cGlfw.getField("calls").getInt(null) == 0, "viewport not queried before sampling starts");
            cGlfw.getField("widths").set(null, new int[] { 1920, 1920 });
            cGlfw.getField("heights").set(null, new int[] { 1080, 1080 });
            BenchProbeAgent.Hook.onGlfw(77L); // warmup done -> beginSampling queries 1920x1080
            check(cGlfw.getField("calls").getInt(null) == 1, "viewport queried once at start of sampling");
            BenchProbeAgent.Hook.onGlfw(77L); // frame 1
            BenchProbeAgent.Hook.onGlfw(77L); // frame 2 -> finish queries 1920x1080
            String j4d = Files.readString(out4d, StandardCharsets.UTF_8);
            check(j4d.contains("\"gl_width\":1920") && j4d.contains("\"gl_height\":1080"), "warmup resize reports steady 1920x1080: " + j4d);
            check(BenchProbeAgent.Hook.state == 5, "warmup resize sets state=5");
            check(cGlfw.getField("calls").getInt(null) == 2, "viewport queried twice total (start and end)");
            System.setProperty("bench.probe.warmup", "0");

            // 5. GLFW throws, GL11 returns actual 1280x720 instead of requested 1920x1080.
            rGlfw.invoke(null); rGl.invoke(null);
            cGlfw.getField("fail").set(null, new boolean[] { true, true });
            cGl.getField("vpW").setInt(null, 1280);
            cGl.getField("vpH").setInt(null, 720);
            Path out5 = tmp.resolve("vp-gl-fallback.json");
            System.setProperty("bench.probe.out", out5.toString());
            captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(77L);
            });
            String j5 = Files.readString(out5, StandardCharsets.UTF_8);
            check(j5.contains("\"gl_width\":1280") && j5.contains("\"gl_height\":720"), "GL viewport fallback reports 1280x720: " + j5);
            check(BenchProbeAgent.Hook.state == 5, "GL viewport fallback sets state=5");

            // 6. Display (LWJGL 2) fails on final query after succeeding initially: clears stale 800x600.
            rDisp.invoke(null); rGl.invoke(null);
            cDisp.getField("failSecond").setBoolean(null, true);
            cGl.getField("failVp").setBoolean(null, true);
            Path out6 = tmp.resolve("vp-disp-stale.json");
            System.setProperty("bench.probe.out", out6.toString());
            captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onDisplay();
            });
            String j6 = Files.readString(out6, StandardCharsets.UTF_8);
            check(j6.contains("\"gl_width\":null") && j6.contains("\"gl_height\":null"), "Display failed final query clears stale size: " + j6);
            check(BenchProbeAgent.Hook.state == -1, "Display failed final query sets state=-1");
        } finally {
            setSwapLoaderRaw(null);
            BenchProbeAgent.Hook.setGlLoader(null);
            clearProbeProps();
        }
    }

    public static final class FakeOptions {
        public boolean hideGui;
    }

    public static final class FakeGameRenderer {
        public boolean renderHand = true;
        public int setCalls;
        public void setRenderHand(boolean v) {
            setCalls++;
            renderHand = v;
        }
    }

    public static final class FakeMcWithHud {
        public static FakeMcWithHud INST;
        public Object level;
        public Object screen;
        private Object overlay;
        private Thread gameThread;
        public final FakeOptions options = new FakeOptions();
        public final FakeGameRenderer gameRenderer = new FakeGameRenderer();
        public static FakeMcWithHud getInstance() { return INST; }
    }

    public static final class FakeMcNoHandToggle {
        public static FakeMcNoHandToggle INST;
        public Object level;
        public Object screen;
        private Object overlay;
        public final FakeOptions options = new FakeOptions();
        public static FakeMcNoHandToggle getInstance() { return INST; }
    }

    private static void runOnNamedThread(String name, Runnable task) throws Throwable {
        final Throwable[] err = new Throwable[1];
        Thread t = new Thread(() -> {
            try {
                task.run();
            } catch (Throwable x) {
                err[0] = x;
            }
        }, name);
        t.start();
        t.join(10_000L);
        check(!t.isAlive(), "thread finished within timeout: " + name);
        if (err[0] != null) throw err[0];
    }

    private static void testEarlyDisplayThreadIgnored(Path tmp) throws Throwable {
        check(BenchProbeAgent.transformClass("net/neoforged/fml/earlydisplay/DisplayWindow", new byte[64]) == null,
            "earlydisplay DisplayWindow bytecode untouched");
        check(BenchProbeAgent.Hook.isIgnoredThread(null), "null thread ignored");
        for (String ignored : new String[] {
            "pool-2-thread-1", "pool-1-thread-4", "FML-early-worker", "fml-client-1",
            "earlydisplay-0", "EarlyWindowRender", "ForkJoinPool.commonPool-worker-1",
            "Worker-Main-1", "bootstrap-1"
        }) {
            check(BenchProbeAgent.Hook.isIgnoredThread(new Thread(() -> {}, ignored)),
                "thread must be ignored: " + ignored);
        }
        for (String allowed : new String[] { "Render thread", "Client thread", "main" }) {
            check(!BenchProbeAgent.Hook.isIgnoredThread(new Thread(() -> {}, allowed)),
                "thread must be allowed: " + allowed);
        }

        clearProbeProps();
        Path out = tmp.resolve("early-world.json");
        System.setProperty("bench.probe.warmup", "3");
        System.setProperty("bench.probe.frames", "5");
        System.setProperty("bench.probe.settle", "2");
        System.setProperty("bench.probe.width", "1920");
        System.setProperty("bench.probe.height", "1080");
        System.setProperty("bench.probe.out", out.toString());
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "blood_bench");
        BenchProbeAgent.Hook.setMc(null, null);
        PrintStream origOut = System.out;
        ByteArrayOutputStream cap = new ByteArrayOutputStream();
        System.setOut(new PrintStream(cap, true, StandardCharsets.UTF_8));
        try {
            BenchProbeAgent.Hook.init();
            // 1. Swaps on pool-2-thread-1 / FML / earlydisplay before Minecraft loads must do nothing
            for (String tn : new String[] { "pool-2-thread-1", "FML-early-worker", "earlydisplay-render" }) {
                runOnNamedThread(tn, () -> {
                    for (int i = 0; i < 40; i++) BenchProbeAgent.Hook.onGlfw(99L);
                });
            }
            check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                "earlydisplay thread must not emit splash_done");
            check(BenchProbeAgent.Hook.state == 0, "earlydisplay thread must keep state=0, got " + BenchProbeAgent.Hook.state);
            check(BenchProbeAgent.Hook.count == 0, "earlydisplay thread must keep count=0, got " + BenchProbeAgent.Hook.count);
            check(!Files.exists(out), "earlydisplay thread must not write trial.json");

            // 2. Swaps even on Render thread before Minecraft loads (waitWorld=true) must do nothing
            runOnNamedThread("Render thread", () -> {
                for (int i = 0; i < 20; i++) BenchProbeAgent.Hook.onGlfw(99L);
            });
            check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                "pre-Minecraft Render thread swap must not emit splash_done when waitWorld=true");
            check(BenchProbeAgent.Hook.state == 0 && BenchProbeAgent.Hook.count == 0,
                "pre-Minecraft swap must leave state=0, count=0");

            // 3. Minecraft class registered, but getInstance() is still null
            FakeMcWithHud.INST = null;
            BenchProbeAgent.Hook.setMc(FakeMcWithHud.class.getName(), FakeMcWithHud.class.getClassLoader());
            runOnNamedThread("Render thread", () -> {
                for (int i = 0; i < 10; i++) BenchProbeAgent.Hook.onGlfw(42L);
            });
            check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                "null Minecraft.getInstance() must not emit splash_done");

            // 4. Instance exists, gameThread null (mid-constructor) -> must still wait
            FakeMcWithHud mc = new FakeMcWithHud();
            mc.screen = new Object();
            FakeMcWithHud.INST = mc;
            runOnNamedThread("Render thread", () -> {
                for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(42L);
            });
            check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                "null gameThread (mid-init) must not emit splash_done");

            // 5. Run the real render lifecycle on a dedicated Render thread while hammering pool-2-thread-1
            runOnNamedThread("Render thread", () -> {
                mc.gameThread = Thread.currentThread();
                // Wrong non-pool thread must also be rejected via gameThread check
                try {
                    runOnNamedThread("Thread-99", () -> {
                        for (int i = 0; i < 15; i++) BenchProbeAgent.Hook.onGlfw(88L);
                    });
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
                check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                    "mismatched gameThread must not emit splash_done");

                // Overlay still active -> no splash_done
                mc.overlay = new Object();
                for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(42L);
                check(!cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                    "active overlay must block splash_done");

                // Overlay cleared on title screen -> splash_done emitted once
                mc.overlay = null;
                BenchProbeAgent.Hook.onGlfw(42L);
                check(cap.toString(StandardCharsets.UTF_8).contains("[BenchProbe] splash_done"),
                    "clearing overlay on title screen must emit splash_done");
                check(BenchProbeAgent.Hook.state == 0, "still waiting for world on title screen");

                try { Thread.sleep(3L); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }

                // Enter world: settle=2, warmup=3, frames=5 (10 real swaps total)
                mc.level = new Object();
                mc.screen = null;
                // 1st settle swap on Render thread, then hammer pool-2-thread-1
                BenchProbeAgent.Hook.onGlfw(42L);
                try {
                    runOnNamedThread("pool-2-thread-1", () -> {
                        for (int i = 0; i < 50; i++) BenchProbeAgent.Hook.onGlfw(42L);
                    });
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
                check(BenchProbeAgent.Hook.state == 0, "pool-2-thread-1 must not advance settle");

                // 2nd settle swap -> enters warmup (state=1)
                BenchProbeAgent.Hook.onGlfw(42L);
                check(BenchProbeAgent.Hook.state == 1, "entered warmup after 2 real settle swaps");
                // Hammer pool-2-thread-1 during warmup: must NOT decrement warmLeft
                try {
                    runOnNamedThread("pool-2-thread-1", () -> {
                        for (int i = 0; i < 50; i++) BenchProbeAgent.Hook.onGlfw(42L);
                    });
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
                check(BenchProbeAgent.Hook.state == 1 && BenchProbeAgent.Hook.count == 0,
                    "pool-2-thread-1 must not decrement warmup counter");

                // 2 of 3 real warmup swaps -> still in state 1
                BenchProbeAgent.Hook.onGlfw(42L);
                BenchProbeAgent.Hook.onGlfw(42L);
                check(BenchProbeAgent.Hook.state == 1, "still warming up after 2/3 real swaps");
                // 3rd real warmup swap -> enters measuring (state=2)
                BenchProbeAgent.Hook.onGlfw(42L);
                check(BenchProbeAgent.Hook.state == 2 && BenchProbeAgent.Hook.count == 0, "entered measuring state");

                // Record 2 real frames, then hammer pool-2-thread-1 during measurement
                BenchProbeAgent.Hook.onGlfw(42L);
                BenchProbeAgent.Hook.onGlfw(42L);
                check(BenchProbeAgent.Hook.count == 2, "2 real frames recorded");
                try {
                    runOnNamedThread("pool-2-thread-1", () -> {
                        for (int i = 0; i < 50; i++) BenchProbeAgent.Hook.onGlfw(42L);
                    });
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
                check(BenchProbeAgent.Hook.count == 2, "pool-2-thread-1 must not increment frame count");
                check(!Files.exists(out), "trial.json not written early");

                // Finish remaining 3 real frames
                BenchProbeAgent.Hook.onGlfw(42L);
                BenchProbeAgent.Hook.onGlfw(42L);
                check(!Files.exists(out), "trial.json not written before 5th real frame");
                BenchProbeAgent.Hook.onGlfw(42L);
            });

            check(Files.isRegularFile(out), "trial.json written after exact real-thread swaps");
            String json = Files.readString(out, StandardCharsets.UTF_8);
            Matcher jm = Pattern.compile("\"world_join_ms\":([0-9]+\\.[0-9]{2})").matcher(json);
            check(jm.find() && Double.parseDouble(jm.group(1)) > 0.0,
                "world_join_ms must be > 0 after real splash->world transition: " + json);

            // 6. waitWorld=false: pool-2-thread-1 must STILL be ignored; markEarlyDisplay blocks main until setMc
            cap.reset();
            Path out2 = tmp.resolve("early-noworld.json");
            clearProbeProps();
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.out", out2.toString());
            System.setProperty("bench.probe.quit", "false");
            BenchProbeAgent.Hook.setMc(null, null);
            BenchProbeAgent.Hook.init();
            runOnNamedThread("pool-2-thread-1", () -> {
                for (int i = 0; i < 20; i++) BenchProbeAgent.Hook.onGlfw(1L);
            });
            check(BenchProbeAgent.Hook.state == 0 && BenchProbeAgent.Hook.count == 0 && !Files.exists(out2),
                "waitWorld=false must still ignore pool-2-thread-1");
            BenchProbeAgent.Hook.markEarlyDisplay();
            for (int i = 0; i < 10; i++) BenchProbeAgent.Hook.onGlfw(1L);
            check(BenchProbeAgent.Hook.state == 0 && !Files.exists(out2),
                "markEarlyDisplay must gate swaps on main until setMc is called");
            BenchProbeAgent.Hook.setMc(FakeMc.class.getName(), FakeMc.class.getClassLoader());
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(1L);
            check(Files.isRegularFile(out2), "waitWorld=false completes after setMc is called");
        } finally {
            System.setOut(origOut);
            BenchProbeAgent.Hook.setMc(null, null);
            FakeMcWithHud.INST = null;
            clearProbeProps();
        }
    }

    private static void testHideHudAndHand(Path tmp) throws Throwable {
        clearProbeProps();
        try {
            // 1. Both hideHud and hideHand enabled
            runOnNamedThread("Render thread", () -> {
                try {
                    Path out = tmp.resolve("hud-both.json");
                    FakeMcWithHud mc = new FakeMcWithHud();
                    mc.gameThread = Thread.currentThread();
                    mc.level = new Object();
                    FakeMcWithHud.INST = mc;
                    System.setProperty("bench.probe.warmup", "1");
                    System.setProperty("bench.probe.frames", "2");
                    System.setProperty("bench.probe.settle", "1");
                    System.setProperty("bench.probe.world", "blood_bench");
                    System.setProperty("bench.probe.hideHud", "true");
                    System.setProperty("bench.probe.hideHand", "true");
                    System.setProperty("bench.probe.out", out.toString());
                    System.setProperty("bench.probe.quit", "false");
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMcWithHud.class.getName(), FakeMcWithHud.class.getClassLoader());
                    for (int i = 0; i < 4; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(mc.options.hideGui, "hideGui must be set true");
                    check(!mc.gameRenderer.renderHand, "renderHand must be set false");
                    check(mc.gameRenderer.setCalls == 1, "setRenderHand called once, got " + mc.gameRenderer.setCalls);
                    String j = Files.readString(out, StandardCharsets.UTF_8);
                    check(j.contains("\"hud_hidden\":true") && j.contains("\"hand_hidden\":true"),
                        "trial.json records hud_hidden/hand_hidden true: " + j);

                    // 2. hideHand only (hideHud=false)
                    Path outHand = tmp.resolve("hud-hand-only.json");
                    FakeMcWithHud mc2 = new FakeMcWithHud();
                    mc2.gameThread = Thread.currentThread();
                    mc2.level = new Object();
                    FakeMcWithHud.INST = mc2;
                    System.setProperty("bench.probe.hideHud", "false");
                    System.setProperty("bench.probe.hideHand", "true");
                    System.setProperty("bench.probe.out", outHand.toString());
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMcWithHud.class.getName(), FakeMcWithHud.class.getClassLoader());
                    for (int i = 0; i < 4; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(!mc2.options.hideGui, "hideGui stays false when hideHud=false");
                    check(!mc2.gameRenderer.renderHand, "renderHand becomes false when hideHand=true");
                    String j2 = Files.readString(outHand, StandardCharsets.UTF_8);
                    check(j2.contains("\"hud_hidden\":false") && j2.contains("\"hand_hidden\":true"),
                        "trial.json records hand-only hidden: " + j2);

                    // 3. Both false (default)
                    Path outNone = tmp.resolve("hud-none.json");
                    FakeMcWithHud mc3 = new FakeMcWithHud();
                    mc3.gameThread = Thread.currentThread();
                    mc3.level = new Object();
                    FakeMcWithHud.INST = mc3;
                    System.clearProperty("bench.probe.hideHud");
                    System.clearProperty("bench.probe.hideHand");
                    System.setProperty("bench.probe.out", outNone.toString());
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMcWithHud.class.getName(), FakeMcWithHud.class.getClassLoader());
                    for (int i = 0; i < 4; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(!mc3.options.hideGui && mc3.gameRenderer.renderHand && mc3.gameRenderer.setCalls == 0,
                        "default leaves HUD and hand untouched");
                    String j3 = Files.readString(outNone, StandardCharsets.UTF_8);
                    check(j3.contains("\"hud_hidden\":false") && j3.contains("\"hand_hidden\":false"),
                        "trial.json records hud_hidden/hand_hidden false: " + j3);

                    // 4. MC 26.1.2-style class without GameRenderer.setRenderHand: hideGui hides both
                    Path out26 = tmp.resolve("hud-no-toggle.json");
                    FakeMcNoHandToggle mc4 = new FakeMcNoHandToggle();
                    mc4.level = new Object();
                    FakeMcNoHandToggle.INST = mc4;
                    System.setProperty("bench.probe.hideHud", "true");
                    System.setProperty("bench.probe.hideHand", "true");
                    System.setProperty("bench.probe.out", out26.toString());
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMcNoHandToggle.class.getName(), FakeMcNoHandToggle.class.getClassLoader());
                    for (int i = 0; i < 4; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(mc4.options.hideGui, "hideGui set true when no separate hand toggle");
                    String j4 = Files.readString(out26, StandardCharsets.UTF_8);
                    check(j4.contains("\"hud_hidden\":true") && j4.contains("\"hand_hidden\":true"),
                        "hideGui counts for both hud_hidden and hand_hidden when setRenderHand absent: " + j4);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } finally {
            BenchProbeAgent.Hook.setMc(null, null);
            FakeMcWithHud.INST = null;
            FakeMcNoHandToggle.INST = null;
            clearProbeProps();
        }
    }

    private static void testHideHandEnforcement(Path tmp) throws Throwable {
        clearProbeProps();
        Path obf17Cls = compileSources(tmp.resolve("obf17-src"), tmp.resolve("obf17-cls"), Map.of(
            "bbj.java", "public final class bbj { public boolean av; }",
            "bao.java", """
                public final class bao {
                    public static bao INST;
                    public Object f;
                    public Object n;
                    public bbj u = new bbj();
                    public static bao B() { return INST; }
                }
                """
        ));
        try (var cl = new java.net.URLClassLoader(new java.net.URL[] { obf17Cls.toUri().toURL() }, null)) {
            Class<?> cBao = cl.loadClass("bao");
            Object bao = cBao.getDeclaredConstructor().newInstance();
            cBao.getField("INST").set(null, bao);
            cBao.getField("f").set(bao, new Object());
            Object opts = cBao.getField("u").get(bao);

            // 1. Obfuscated 1.7.10 (bao) with hideHand=true and hideHud=false must fail trial without writing trial.json.
            Path outFail = tmp.resolve("bao-hand-only.json");
            Path pngFail = tmp.resolve("bao-hand-only.png");
            System.setProperty("bench.probe.world", "blood_bench");
            System.setProperty("bench.probe.settle", "1");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.hideHud", "false");
            System.setProperty("bench.probe.hideHand", "true");
            System.setProperty("bench.probe.out", outFail.toString());
            System.setProperty("bench.probe.verifyPng", pngFail.toString());
            System.setProperty("bench.probe.quit", "false");
            String err = captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                BenchProbeAgent.Hook.setMc("bao", cl);
                for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onDisplay();
            });
            check(BenchProbeAgent.Hook.state == -1, "bao hand-only sets state=-1");
            check(BenchProbeAgent.Hook.count == 0, "bao hand-only records 0 frames");
            check(!Files.exists(outFail) && !Files.exists(pngFail), "bao hand-only writes neither trial.json nor verify.png");
            check(!opts.getClass().getField("av").getBoolean(opts), "bao hand-only leaves hideGUI false");
            check(err.contains("bao") && err.contains("hideHand"), "bao hand-only warns clearly: " + err);

            // 2. Obfuscated 1.7.10 (bao) with hideHud=true and hideHand=true succeeds (hideGUI hides both).
            Path outOk = tmp.resolve("bao-both.json");
            System.setProperty("bench.probe.hideHud", "true");
            System.setProperty("bench.probe.hideHand", "true");
            System.setProperty("bench.probe.out", outOk.toString());
            System.clearProperty("bench.probe.verifyPng");
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc("bao", cl);
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onDisplay();
            check(opts.getClass().getField("av").getBoolean(opts), "bao hideHud+hideHand sets av=true");
            check(Files.isRegularFile(outOk), "bao hideHud+hideHand writes trial.json");
            String jOk = Files.readString(outOk, StandardCharsets.UTF_8);
            check(jOk.contains("\"hud_hidden\":true") && jOk.contains("\"hand_hidden\":true"), "bao hideHud+hideHand records true/true: " + jOk);

            // 3. Client lacking separate hand toggle with hideHud=false and hideHand=true also fails.
            FakeMcNoHandToggle mc = new FakeMcNoHandToggle();
            mc.level = new Object();
            FakeMcNoHandToggle.INST = mc;
            Path outNoToggle = tmp.resolve("notoggle-hand-only.json");
            System.setProperty("bench.probe.hideHud", "false");
            System.setProperty("bench.probe.hideHand", "true");
            System.setProperty("bench.probe.out", outNoToggle.toString());
            captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                BenchProbeAgent.Hook.setMc(FakeMcNoHandToggle.class.getName(), FakeMcNoHandToggle.class.getClassLoader());
                for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
            });
            check(BenchProbeAgent.Hook.state == -1 && !Files.exists(outNoToggle), "no-toggle hand-only fails without trial.json");

            // 4. hideHand=true with no MC class loaded (waitWorld=false) fails instead of reporting hand_hidden=false.
            Path outNoMc = tmp.resolve("nomc-hand-only.json");
            System.setProperty("bench.probe.waitWorld", "false");
            System.setProperty("bench.probe.out", outNoMc.toString());
            captureStderr(() -> {
                BenchProbeAgent.Hook.setMc(null, null);
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
            });
            check(BenchProbeAgent.Hook.state == -1 && !Files.exists(outNoMc), "no-MC hand-only fails without trial.json");
        } finally {
            BenchProbeAgent.Hook.setMc(null, null);
            FakeMcNoHandToggle.INST = null;
            clearProbeProps();
        }
    }

    public static final class FakeOptionsNoHideGui {
        public int fov = 70;
    }

    public static final class FakeMcNoHideGui {
        public static FakeMcNoHideGui INST;
        public Object level;
        public Object screen;
        public FakeOptionsNoHideGui options = new FakeOptionsNoHideGui();
        public static FakeMcNoHideGui getInstance() { return INST; }
    }

    private static void testHideHudEnforcement(Path tmp) throws Throwable {
        clearProbeProps();
        try {
            // 1. hideHud=true alone on a client whose options lack hideGui fails without writing trial.json.
            FakeMcNoHideGui mc = new FakeMcNoHideGui();
            mc.level = new Object();
            FakeMcNoHideGui.INST = mc;
            Path outMiss = tmp.resolve("hud-missing-field.json");
            Path pngMiss = tmp.resolve("hud-missing-field.png");
            System.setProperty("bench.probe.world", "blood_bench");
            System.setProperty("bench.probe.settle", "1");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.hideHud", "true");
            System.setProperty("bench.probe.hideHand", "false");
            System.setProperty("bench.probe.out", outMiss.toString());
            System.setProperty("bench.probe.verifyPng", pngMiss.toString());
            System.setProperty("bench.probe.quit", "false");
            String errMiss = captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                BenchProbeAgent.Hook.setMc(FakeMcNoHideGui.class.getName(), FakeMcNoHideGui.class.getClassLoader());
                for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
            });
            check(BenchProbeAgent.Hook.state == -1, "missing hideGui sets state=-1");
            check(BenchProbeAgent.Hook.count == 0, "missing hideGui records 0 frames");
            check(!Files.exists(outMiss) && !Files.exists(pngMiss), "missing hideGui writes neither trial.json nor verify.png");
            check(errMiss.contains("hideHud") && errMiss.contains("hideGui"), "missing hideGui warns clearly: " + errMiss);

            // 2. hideHud=true alone with null options fails without writing trial.json.
            mc.options = null;
            Path outNullOpts = tmp.resolve("hud-null-opts.json");
            System.setProperty("bench.probe.out", outNullOpts.toString());
            System.clearProperty("bench.probe.verifyPng");
            captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                BenchProbeAgent.Hook.setMc(FakeMcNoHideGui.class.getName(), FakeMcNoHideGui.class.getClassLoader());
                for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
            });
            check(BenchProbeAgent.Hook.state == -1 && !Files.exists(outNullOpts), "null options fails hideHud without trial.json");

            // 3. hideHud=true with no MC class loaded (waitWorld=false) fails without writing trial.json.
            Path outNoMc = tmp.resolve("hud-nomc.json");
            System.setProperty("bench.probe.waitWorld", "false");
            System.setProperty("bench.probe.out", outNoMc.toString());
            captureStderr(() -> {
                BenchProbeAgent.Hook.setMc(null, null);
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
            });
            check(BenchProbeAgent.Hook.state == -1 && !Files.exists(outNoMc), "no-MC hideHud fails without trial.json");

            // 4. hideHud=true alone with valid hideGui succeeds and leaves hand untouched.
            runOnNamedThread("Render thread", () -> {
                try {
                    FakeMcWithHud okMc = new FakeMcWithHud();
                    okMc.gameThread = Thread.currentThread();
                    okMc.level = new Object();
                    FakeMcWithHud.INST = okMc;
                    Path outOk = tmp.resolve("hud-only-ok.json");
                    System.setProperty("bench.probe.waitWorld", "true");
                    System.setProperty("bench.probe.hideHud", "true");
                    System.setProperty("bench.probe.hideHand", "false");
                    System.setProperty("bench.probe.out", outOk.toString());
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMcWithHud.class.getName(), FakeMcWithHud.class.getClassLoader());
                    for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(okMc.options.hideGui, "hideHud=true sets hideGui");
                    check(okMc.gameRenderer.renderHand && okMc.gameRenderer.setCalls == 0, "hideHud-only leaves hand untouched");
                    String jOk = Files.readString(outOk, StandardCharsets.UTF_8);
                    check(jOk.contains("\"hud_hidden\":true") && jOk.contains("\"hand_hidden\":false"),
                        "hideHud-only records true/false: " + jOk);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } finally {
            BenchProbeAgent.Hook.setMc(null, null);
            FakeMcNoHideGui.INST = null;
            FakeMcWithHud.INST = null;
            clearProbeProps();
        }
    }

    private static void testQuitExitCodeOnRejection(Path jarPath, Path tmp) throws Exception {
        String javaBin = Paths.get(System.getProperty("java.home"), "bin",
            System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win") ? "java.exe" : "java").toString();

        // A. Missing viewport size -> exit 1, trial.json has null gl_width/gl_height, no verify.png.
        Path vpCls = compileSources(tmp.resolve("sub-vp-src"), tmp.resolve("sub-vp-cls"), Map.of(
            "org/lwjgl/glfw/GLFW.java", "package org.lwjgl.glfw; public final class GLFW { public static void glfwSwapBuffers(long w) {} }",
            "SubVp.java", """
                public final class SubVp {
                    public static void main(String[] args) {
                        for (int i = 0; i < 20; i++) org.lwjgl.glfw.GLFW.glfwSwapBuffers(1L);
                        System.exit(99);
                    }
                }
                """
        ));
        Path vpOut = tmp.resolve("sub-vp.json");
        Path vpPng = tmp.resolve("sub-vp.png");
        Process pVp = new ProcessBuilder(javaBin, "-javaagent:" + jarPath,
            "-Dbench.probe.warmup=0", "-Dbench.probe.frames=2",
            "-Dbench.probe.width=1920", "-Dbench.probe.height=1080",
            "-Dbench.probe.out=" + vpOut, "-Dbench.probe.verifyPng=" + vpPng,
            "-Dbench.probe.quit=true", "-cp", vpCls.toString(), "SubVp")
            .redirectErrorStream(true).start();
        String vpLog = new String(pVp.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rcVp = pVp.waitFor();
        check(rcVp == 1, "unverified viewport subprocess exits 1, got " + rcVp + " log=" + vpLog);
        check(Files.isRegularFile(vpOut), "unverified viewport subprocess writes diagnostic trial.json");
        String vpJson = Files.readString(vpOut, StandardCharsets.UTF_8);
        check(vpJson.contains("\"gl_width\":null") && vpJson.contains("\"gl_height\":null"), "subprocess emits null dims: " + vpJson);
        check(!Files.exists(vpPng), "subprocess skips verify.png without verified size");

        // B. waitWorld=true with broken bao (no level field) -> exit 1, no trial.json.
        Path brokenCls = compileSources(tmp.resolve("sub-brk-src"), tmp.resolve("sub-brk-cls"), Map.of(
            "org/lwjgl/opengl/Display.java", """
                package org.lwjgl.opengl;
                public final class Display {
                    public static void swapBuffers() {}
                    public static int getWidth() { return 1280; }
                    public static int getHeight() { return 720; }
                }
                """,
            "bao.java", "public final class bao { public static bao B() { return new bao(); } }",
            "SubBrk.java", """
                public final class SubBrk {
                    public static void main(String[] args) {
                        bao.B();
                        for (int i = 0; i < 80; i++) org.lwjgl.opengl.Display.swapBuffers();
                        System.exit(99);
                    }
                }
                """
        ));
        Path brkOut = tmp.resolve("sub-brk.json");
        Process pBrk = new ProcessBuilder(javaBin, "-javaagent:" + jarPath,
            "-Dbench.probe.world=blood_bench", "-Dbench.probe.warmup=0", "-Dbench.probe.frames=2",
            "-Dbench.probe.out=" + brkOut, "-Dbench.probe.quit=true",
            "-cp", brokenCls.toString(), "SubBrk")
            .redirectErrorStream(true).start();
        String brkLog = new String(pBrk.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rcBrk = pBrk.waitFor();
        check(rcBrk == 1, "broken bao waitWorld subprocess exits 1, got " + rcBrk + " log=" + brkLog);
        check(!Files.exists(brkOut), "broken bao waitWorld subprocess writes no trial.json");

        // C. bao with hideHand=true and hideHud=false -> exit 1, no trial.json.
        Path handCls = compileSources(tmp.resolve("sub-hand-src"), tmp.resolve("sub-hand-cls"), Map.of(
            "org/lwjgl/opengl/Display.java", """
                package org.lwjgl.opengl;
                public final class Display {
                    public static void swapBuffers() {}
                    public static int getWidth() { return 1280; }
                    public static int getHeight() { return 720; }
                }
                """,
            "bbj.java", "public final class bbj { public boolean av; }",
            "bao.java", """
                public final class bao {
                    public static final bao INST = new bao();
                    public Object f = new Object();
                    public Object n;
                    public bbj u = new bbj();
                    public static bao B() { return INST; }
                }
                """,
            "SubHand.java", """
                public final class SubHand {
                    public static void main(String[] args) {
                        bao.B();
                        for (int i = 0; i < 20; i++) org.lwjgl.opengl.Display.swapBuffers();
                        System.exit(99);
                    }
                }
                """
        ));
        Path handOut = tmp.resolve("sub-hand.json");
        Process pHand = new ProcessBuilder(javaBin, "-javaagent:" + jarPath,
            "-Dbench.probe.world=blood_bench", "-Dbench.probe.settle=1",
            "-Dbench.probe.warmup=0", "-Dbench.probe.frames=2",
            "-Dbench.probe.hideHand=true",
            "-Dbench.probe.out=" + handOut, "-Dbench.probe.quit=true",
            "-cp", handCls.toString(), "SubHand")
            .redirectErrorStream(true).start();
        String handLog = new String(pHand.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rcHand = pHand.waitFor();
        check(rcHand == 1, "bao hand-only subprocess exits 1, got " + rcHand + " log=" + handLog);
        check(!Files.exists(handOut), "bao hand-only subprocess writes no trial.json");

        // D. Missing hideGui with hideHud=true alone -> exit 1, no trial.json.
        Path hudCls = compileSources(tmp.resolve("sub-hud-src"), tmp.resolve("sub-hud-cls"), Map.of(
            "org/lwjgl/glfw/GLFW.java", """
                package org.lwjgl.glfw;
                public final class GLFW {
                    public static void glfwSwapBuffers(long w) {}
                    public static void glfwGetFramebufferSize(long w, int[] pw, int[] ph) { pw[0] = 1920; ph[0] = 1080; }
                }
                """,
            "net/minecraft/client/Options.java", "package net.minecraft.client; public final class Options { public int fov = 70; }",
            "net/minecraft/client/Minecraft.java", """
                package net.minecraft.client;
                public final class Minecraft {
                    public static final Minecraft INST = new Minecraft();
                    public Object level = new Object();
                    public Object screen;
                    public Options options = new Options();
                    public static Minecraft getInstance() { return INST; }
                }
                """,
            "SubHud.java", """
                public final class SubHud {
                    public static void main(String[] args) {
                        net.minecraft.client.Minecraft.getInstance();
                        for (int i = 0; i < 20; i++) org.lwjgl.glfw.GLFW.glfwSwapBuffers(1L);
                        System.exit(99);
                    }
                }
                """
        ));
        Path hudOut = tmp.resolve("sub-hud.json");
        Process pHud = new ProcessBuilder(javaBin, "-javaagent:" + jarPath,
            "-Dbench.probe.world=blood_bench", "-Dbench.probe.settle=1",
            "-Dbench.probe.warmup=0", "-Dbench.probe.frames=2",
            "-Dbench.probe.hideHud=true",
            "-Dbench.probe.out=" + hudOut, "-Dbench.probe.quit=true",
            "-cp", hudCls.toString(), "SubHud")
            .redirectErrorStream(true).start();
        String hudLog = new String(pHud.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rcHud = pHud.waitFor();
        check(rcHud == 1, "missing hideGui subprocess exits 1, got " + rcHud + " log=" + hudLog);
        check(!Files.exists(hudOut), "missing hideGui subprocess writes no trial.json");

        // E. Framebuffer resize during sampling (1280x720 -> 1920x1080) -> exit 1, null dims, no verify.png.
        Path rszCls = compileSources(tmp.resolve("sub-rsz-src"), tmp.resolve("sub-rsz-cls"), Map.of(
            "org/lwjgl/glfw/GLFW.java", """
                package org.lwjgl.glfw;
                public final class GLFW {
                    private static int calls;
                    public static void glfwSwapBuffers(long w) {}
                    public static void glfwGetFramebufferSize(long w, int[] pw, int[] ph) {
                        if (calls++ == 0) { pw[0] = 1280; ph[0] = 720; }
                        else { pw[0] = 1920; ph[0] = 1080; }
                    }
                }
                """,
            "SubRsz.java", """
                public final class SubRsz {
                    public static void main(String[] args) {
                        for (int i = 0; i < 20; i++) org.lwjgl.glfw.GLFW.glfwSwapBuffers(1L);
                        System.exit(99);
                    }
                }
                """
        ));
        Path rszOut = tmp.resolve("sub-rsz.json");
        Path rszPng = tmp.resolve("sub-rsz.png");
        Process pRsz = new ProcessBuilder(javaBin, "-javaagent:" + jarPath,
            "-Dbench.probe.warmup=0", "-Dbench.probe.frames=2",
            "-Dbench.probe.width=1920", "-Dbench.probe.height=1080",
            "-Dbench.probe.out=" + rszOut, "-Dbench.probe.verifyPng=" + rszPng,
            "-Dbench.probe.quit=true", "-cp", rszCls.toString(), "SubRsz")
            .redirectErrorStream(true).start();
        String rszLog = new String(pRsz.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rcRsz = pRsz.waitFor();
        check(rcRsz == 1, "resized framebuffer subprocess exits 1, got " + rcRsz + " log=" + rszLog);
        check(rszLog.contains("1280x720 -> 1920x1080"), "resized subprocess logs both sizes: " + rszLog);
        check(Files.isRegularFile(rszOut), "resized subprocess writes diagnostic trial.json");
        String rszJson = Files.readString(rszOut, StandardCharsets.UTF_8);
        check(rszJson.contains("\"gl_width\":null") && rszJson.contains("\"gl_height\":null"), "resized subprocess emits null dims: " + rszJson);
        check(!Files.exists(rszPng), "resized subprocess skips verify.png");
    }

    public static final class FakeOption<T> {
        private T value;
        public int setCalls;
        public FakeOption(T initial) { this.value = initial; }
        public T get() { return value; }
        public void set(T v) { setCalls++; this.value = v; }
    }

    public static final class FakeOptionsWithRd {
        public boolean hideGui;
        private final FakeOption<Integer> rd;
        public FakeOptionsWithRd(int initialRd) { this.rd = new FakeOption<>(initialRd); }
        public FakeOption<Integer> renderDistance() { return rd; }
    }

    public static final class FakeLevelWithTime {
        public long dayTime = -1L;
        public int setCalls;
        public void setDayTime(long t) { setCalls++; dayTime = t; }
    }

    public static final class FakePlayer {
        public double x, y, z;
        public float yaw, pitch, headYaw;
        public int snapCalls, headCalls;
        public void absSnapTo(double x, double y, double z, float yaw, float pitch) {
            snapCalls++; this.x = x; this.y = y; this.z = z; this.yaw = yaw; this.pitch = pitch;
        }
        public void setYHeadRot(float y) { headCalls++; this.headYaw = y; }
    }

    public static final class FakeMcFull {
        public static FakeMcFull INST;
        public FakeLevelWithTime level;
        public FakePlayer player;
        public Object screen;
        private Object overlay;
        private Thread gameThread;
        public FakeOptionsWithRd options;
        public static FakeMcFull getInstance() { return INST; }
    }

    private static String captureStderr(Runnable task) {
        PrintStream orig = System.err;
        ByteArrayOutputStream cap = new ByteArrayOutputStream();
        System.setErr(new PrintStream(cap, true, StandardCharsets.UTF_8));
        try {
            task.run();
        } finally {
            System.setErr(orig);
        }
        return cap.toString(StandardCharsets.UTF_8);
    }

    private static void testCameraTimeRdParsingAndOverrides(Path tmp) throws Throwable {
        clearProbeProps();
        try {
            // 1. Direct parser checks: unset values produce null/-1 with zero stderr warnings
            String unsetErr = captureStderr(() -> {
                check(BenchProbeAgent.Hook.parseCamera(null) == null, "parseCamera(null)");
                check(BenchProbeAgent.Hook.parseCamera("") == null, "parseCamera(empty)");
                check(BenchProbeAgent.Hook.parseCamera("   ") == null, "parseCamera(blank)");
                check(BenchProbeAgent.Hook.parseTime(null) == -1L, "parseTime(null)");
                check(BenchProbeAgent.Hook.parseTime("") == -1L, "parseTime(empty)");
                check(BenchProbeAgent.Hook.parseTime("  ") == -1L, "parseTime(blank)");
                check(BenchProbeAgent.Hook.parseRd(null) == -1, "parseRd(null)");
                check(BenchProbeAgent.Hook.parseRd("") == -1, "parseRd(empty)");
                check(BenchProbeAgent.Hook.parseRd("\t") == -1, "parseRd(blank)");
            });
            check(unsetErr.isEmpty(), "unset camera/time/rd must not warn, got: " + unsetErr);

            // 2. Valid camera, time, rd values
            String validErr = captureStderr(() -> {
                double[] c1 = BenchProbeAgent.Hook.parseCamera("16.5,84.0,-95.5,-88.0,5.0");
                check(c1 != null && c1.length == 5 && c1[0] == 16.5 && c1[1] == 84.0 && c1[2] == -95.5 && c1[3] == -88.0 && c1[4] == 5.0,
                    "parseCamera default protocol value");
                double[] c2 = BenchProbeAgent.Hook.parseCamera(" -0.0 , 0 , 12.25 , 360 , -90 ");
                check(c2 != null && Double.doubleToRawLongBits(c2[0]) == 0L && c2[2] == 12.25 && c2[3] == 360.0 && c2[4] == -90.0,
                    "parseCamera trims whitespace and normalizes -0.0");
                double[] c3 = BenchProbeAgent.Hook.parseCamera("-30000000,4096,30000000,-360,90");
                check(c3 != null && c3[0] == -30000000.0 && c3[1] == 4096.0, "parseCamera accepts world bounds");
                check(BenchProbeAgent.Hook.parseTime("0") == 0L, "parseTime(0)");
                check(BenchProbeAgent.Hook.parseTime("4500") == 4500L, "parseTime(4500)");
                check(BenchProbeAgent.Hook.parseTime(" 24000 ") == 24000L, "parseTime(24000)");
                check(BenchProbeAgent.Hook.parseTime("4294967295") == 4294967295L, "parseTime(u32 max)");
                check(BenchProbeAgent.Hook.parseRd("2") == 2, "parseRd(2)");
                check(BenchProbeAgent.Hook.parseRd(" 12 ") == 12, "parseRd(12)");
                check(BenchProbeAgent.Hook.parseRd("32") == 32, "parseRd(32)");
                check(BenchProbeAgent.Hook.parseRd("64") == 64, "parseRd(64)");
            });
            check(validErr.isEmpty(), "valid camera/time/rd must not warn, got: " + validErr);

            // 3. Invalid camera, time, rd values all rejected with stderr notice
            for (String bad : new String[] {
                "1,2,3,4", "1,2,3,4,5,6", "1,2,3,4,5,", "1,,3,4,5", "abc,0,0,0,0",
                "NaN,0,0,0,0", "0,Infinity,0,0,0", "0,-Infinity,0,0,0", "0x1.0p0,0,0,0,0", "1.0f,0,0,0,0",
                "30000001,0,0,0,0", "0,4097,0,0,0", "0,-4097,0,0,0", "0,0,-30000001,0,0",
                "0,0,0,360.1,0", "0,0,0,-361,0", "0,0,0,0,90.1", "0,0,0,0,-91"
            }) {
                String err = captureStderr(() -> check(BenchProbeAgent.Hook.parseCamera(bad) == null, "reject bad camera: " + bad));
                check(err.contains("[BenchProbe]"), "bad camera logs stderr notice for " + bad + ": " + err);
            }
            for (String bad : new String[] { "-1", "4294967296", "4500.5", "NaN", "Infinity", "noon", "99999999999999999999" }) {
                String err = captureStderr(() -> check(BenchProbeAgent.Hook.parseTime(bad) == -1L, "reject bad time: " + bad));
                check(err.contains("[BenchProbe]"), "bad time logs stderr notice for " + bad + ": " + err);
            }
            for (String bad : new String[] { "-4", "0", "1", "65", "12.5", "NaN", "far", "999999999999" }) {
                String err = captureStderr(() -> check(BenchProbeAgent.Hook.parseRd(bad) == -1, "reject bad rd: " + bad));
                check(err.contains("[BenchProbe]"), "bad rd logs stderr notice for " + bad + ": " + err);
            }

            // 4. End-to-end: unset properties record null/false in trial.json
            Path outUnset = tmp.resolve("ovr-unset.json");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.out", outUnset.toString());
            System.setProperty("bench.probe.quit", "false");
            BenchProbeAgent.Hook.setMc(null, null);
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            String ju = Files.readString(outUnset, StandardCharsets.UTF_8);
            check(ju.contains("\"camera\":null") && ju.contains("\"world_time_ticks\":null") && ju.contains("\"render_distance\":null"),
                "unset overrides are null in trial.json: " + ju);
            check(ju.contains("\"camera_applied\":false") && ju.contains("\"time_applied\":false") && ju.contains("\"render_distance_applied\":false"),
                "unset override applied flags are false: " + ju);

            // 5. End-to-end: malformed properties warn on stderr and record null/false without failing trial
            Path outBad = tmp.resolve("ovr-bad.json");
            System.setProperty("bench.probe.camera", "NaN,84,-95,-88,5");
            System.setProperty("bench.probe.time", "-50");
            System.setProperty("bench.probe.rd", "128");
            System.setProperty("bench.probe.out", outBad.toString());
            String badErr = captureStderr(() -> {
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            });
            check(badErr.contains("bench.probe.camera") && badErr.contains("bench.probe.time") && badErr.contains("bench.probe.rd"),
                "malformed props emit warnings: " + badErr);
            String jb = Files.readString(outBad, StandardCharsets.UTF_8);
            check(jb.contains("\"camera\":null") && jb.contains("\"world_time_ticks\":null") && jb.contains("\"render_distance\":null"),
                "malformed overrides become null in trial.json: " + jb);

            // 6. End-to-end: valid properties with FakeMcFull apply camera/time/rd and record metadata
            runOnNamedThread("Render thread", () -> {
                try {
                    Path outOk = tmp.resolve("ovr-ok.json");
                    FakeMcFull mc = new FakeMcFull();
                    mc.gameThread = Thread.currentThread();
                    mc.level = new FakeLevelWithTime();
                    mc.player = new FakePlayer();
                    mc.options = new FakeOptionsWithRd(8);
                    FakeMcFull.INST = mc;
                    System.setProperty("bench.probe.world", "blood_bench");
                    System.setProperty("bench.probe.settle", "1");
                    System.setProperty("bench.probe.warmup", "0");
                    System.setProperty("bench.probe.frames", "2");
                    System.setProperty("bench.probe.camera", "16.5,84.0,-95.5,-88.0,5.0");
                    System.setProperty("bench.probe.time", "4500");
                    System.setProperty("bench.probe.rd", "12");
                    System.setProperty("bench.probe.out", outOk.toString());
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMcFull.class.getName(), FakeMcFull.class.getClassLoader());
                    for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(mc.player.snapCalls == 1 && mc.player.x == 16.5 && mc.player.y == 84.0 && mc.player.z == -95.5
                        && mc.player.yaw == -88.0f && mc.player.pitch == 5.0f, "camera applied to player");
                    check(mc.player.headCalls == 1 && mc.player.headYaw == -88.0f, "head yaw synced with camera");
                    check(mc.level.setCalls == 1 && mc.level.dayTime == 4500L, "world time applied to level");
                    check(mc.options.renderDistance().setCalls == 1 && mc.options.renderDistance().get().intValue() == 12,
                        "render distance updated from 8 to 12");
                    String jo = Files.readString(outOk, StandardCharsets.UTF_8);
                    check(jo.contains("\"camera\":[16.5,84.0,-95.5,-88.0,5.0]"), "camera metadata written: " + jo);
                    check(jo.contains("\"world_time_ticks\":4500"), "world_time_ticks written: " + jo);
                    check(jo.contains("\"render_distance\":12"), "render_distance written: " + jo);
                    check(jo.contains("\"camera_applied\":true") && jo.contains("\"time_applied\":true") && jo.contains("\"render_distance_applied\":true"),
                        "override applied flags true: " + jo);

                    // 7. When renderDistance already matches 12, OptionInstance.set is skipped while render_distance_applied stays true
                    Path outSame = tmp.resolve("ovr-same-rd.json");
                    mc.options.renderDistance().setCalls = 0;
                    System.setProperty("bench.probe.out", outSame.toString());
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMcFull.class.getName(), FakeMcFull.class.getClassLoader());
                    for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(mc.options.renderDistance().setCalls == 0, "matching renderDistance skips redundant set()");
                    String js = Files.readString(outSame, StandardCharsets.UTF_8);
                    check(js.contains("\"render_distance_applied\":true"), "matching renderDistance reports applied=true: " + js);

                    // 8. When MC hooks are absent, metadata is still recorded and applied flags stay false
                    Path outNoHook = tmp.resolve("ovr-nohook.json");
                    FakeMc bare = new FakeMc();
                    bare.level = new Object();
                    FakeMc.INST = bare;
                    System.setProperty("bench.probe.out", outNoHook.toString());
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc(FakeMc.class.getName(), FakeMc.class.getClassLoader());
                    for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    String jn = Files.readString(outNoHook, StandardCharsets.UTF_8);
                    check(jn.contains("\"camera\":[16.5,84.0,-95.5,-88.0,5.0]") && jn.contains("\"world_time_ticks\":4500") && jn.contains("\"render_distance\":12"),
                        "metadata kept when hooks absent: " + jn);
                    check(jn.contains("\"camera_applied\":false") && jn.contains("\"time_applied\":false") && jn.contains("\"render_distance_applied\":false"),
                        "applied flags false when hooks absent: " + jn);
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        } finally {
            BenchProbeAgent.Hook.setMc(null, null);
            FakeMcFull.INST = null;
            FakeMc.INST = null;
            clearProbeProps();
        }
    }

    private static Path compileSources(Path srcRoot, Path clsDir, Map<String, String> relToCode) throws Exception {
        Files.createDirectories(clsDir);
        List<String> files = new ArrayList<>();
        for (Map.Entry<String, String> e : relToCode.entrySet()) {
            Path p = srcRoot.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue(), StandardCharsets.UTF_8);
            files.add(p.toString());
        }
        JavaCompiler jc = ToolProvider.getSystemJavaCompiler();
        check(jc != null, "System JavaCompiler available");
        List<String> args = new ArrayList<>(List.of("--release", "8", "-Xlint:-options", "-d", clsDir.toString()));
        args.addAll(files);
        int rc = jc.run(null, null, null, args.toArray(new String[0]));
        check(rc == 0, "compiled synthetic sources into " + clsDir);
        return clsDir;
    }

    private static void testFabricIntermediaryHook(Path tmp) throws Throwable {
        clearProbeProps();
        Path fabCls = compileSources(tmp.resolve("fab-src"), tmp.resolve("fab-cls"), Map.of(
            "net/minecraft/class_4071.java", "package net.minecraft; public final class class_4071 {}",
            "net/minecraft/class_437.java", "package net.minecraft; public final class class_437 {}",
            "net/minecraft/class_638.java", """
                package net.minecraft;
                public final class class_638 {
                    public long gameTime = -1L;
                    public long dayTime = -1L;
                    public void method_29089(long t) { gameTime = t; }
                    public void method_99435(long t) { dayTime = t; }
                }
                """,
            "net/minecraft/class_7172.java", """
                package net.minecraft;
                public final class class_7172<T> {
                    private T val;
                    public int setCalls;
                    public class_7172(T v) { val = v; }
                    public T method_41753() { return val; }
                    public void method_41748(T v) { setCalls++; val = v; }
                }
                """,
            "net/minecraft/class_315.java", """
                package net.minecraft;
                public final class class_315 {
                    public boolean field_1842;
                    public final class_7172<Integer> vd = new class_7172<Integer>(Integer.valueOf(8));
                    public class_7172<Integer> method_42503() { return vd; }
                }
                """,
            "net/minecraft/class_757.java", """
                package net.minecraft;
                public final class class_757 {
                    private boolean field_3992 = true;
                    public boolean isRenderHand() { return field_3992; }
                }
                """,
            "net/minecraft/class_746.java", """
                package net.minecraft;
                public final class class_746 {
                    public double x, y, z;
                    public float yaw, pitch;
                    public int moves;
                    public void method_5641(double x, double y, double z, float yaw, float pitch) {
                        moves++; this.x = x; this.y = y; this.z = z; this.yaw = yaw; this.pitch = pitch;
                    }
                }
                """,
            "net/minecraft/class_310.java", """
                package net.minecraft;
                public final class class_310 {
                    public static class_310 INST;
                    public class_638 field_1687;
                    public class_437 field_1755;
                    private class_4071 field_18175;
                    private Thread field_1696;
                    public final class_315 field_1690 = new class_315();
                    public final class_757 field_1773 = new class_757();
                    public class_746 field_1724;
                    public static class_310 method_1551() { return INST; }
                    public void setOverlay(class_4071 o) { field_18175 = o; }
                    public void setThread(Thread t) { field_1696 = t; }
                }
                """
        ));
        try (var fabCl = new java.net.URLClassLoader(new java.net.URL[] { fabCls.toUri().toURL() }, null)) {
            Class<?> cMc = fabCl.loadClass("net.minecraft.class_310");
            Class<?> cLvl = fabCl.loadClass("net.minecraft.class_638");
            Class<?> cScr = fabCl.loadClass("net.minecraft.class_437");
            Class<?> cOv = fabCl.loadClass("net.minecraft.class_4071");
            Class<?> cPl = fabCl.loadClass("net.minecraft.class_746");
            Object mc = cMc.getDeclaredConstructor().newInstance();
            Object ov = cOv.getDeclaredConstructor().newInstance();
            Object scr = cScr.getDeclaredConstructor().newInstance();
            Object lvl = cLvl.getDeclaredConstructor().newInstance();
            Object pl = cPl.getDeclaredConstructor().newInstance();
            cMc.getField("INST").set(null, mc);
            cMc.getMethod("setOverlay", cOv).invoke(mc, ov);
            cMc.getField("field_1755").set(mc, scr);

            Path out = tmp.resolve("fabric-trial.json");
            System.setProperty("bench.probe.world", "blood_bench");
            System.setProperty("bench.probe.settle", "2");
            System.setProperty("bench.probe.warmup", "1");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.hideHud", "true");
            System.setProperty("bench.probe.hideHand", "true");
            System.setProperty("bench.probe.camera", "16.5,84.0,-95.5,-88.0,5.0");
            System.setProperty("bench.probe.time", "4500");
            System.setProperty("bench.probe.rd", "16");
            System.setProperty("bench.probe.out", out.toString());
            System.setProperty("bench.probe.quit", "false");

            runOnNamedThread("Render thread", () -> {
                try {
                    cMc.getMethod("setThread", Thread.class).invoke(mc, Thread.currentThread());
                    BenchProbeAgent.Hook.init();
                    BenchProbeAgent.Hook.setMc("net.minecraft.class_310", fabCl);
                    // Active overlay blocks progress
                    for (int i = 0; i < 4; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(BenchProbeAgent.Hook.state == 0, "Fabric overlay keeps state=0");
                    // Clear overlay, still on title screen
                    cMc.getMethod("setOverlay", cOv).invoke(mc, new Object[] { null });
                    for (int i = 0; i < 4; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    check(BenchProbeAgent.Hook.state == 0, "Fabric title screen keeps state=0");
                    // Enter world: 2 settle + 1 warmup + 2 measured = 5 swaps
                    cMc.getField("field_1687").set(mc, lvl);
                    cMc.getField("field_1724").set(mc, pl);
                    cMc.getField("field_1755").set(mc, null);
                    for (int i = 0; i < 4; i++) {
                        BenchProbeAgent.Hook.onGlfw(0L);
                        check(!Files.exists(out), "Fabric trial must not finish early at " + i);
                    }
                    BenchProbeAgent.Hook.onGlfw(0L);
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
            check(Files.isRegularFile(out), "Fabric Intermediary trial.json written");
            Object opts = cMc.getField("field_1690").get(mc);
            check(opts.getClass().getField("field_1842").getBoolean(opts), "Fabric field_1842 (hudHidden) set true");
            Object gr = cMc.getField("field_1773").get(mc);
            check(!((Boolean) gr.getClass().getMethod("isRenderHand").invoke(gr)).booleanValue(), "Fabric field_3992 (renderHand) set false");
            Object vd = opts.getClass().getField("vd").get(opts);
            check(((Integer) vd.getClass().getMethod("method_41753").invoke(vd)).intValue() == 16, "Fabric viewDistance set to 16");
            check(cLvl.getField("gameTime").getLong(lvl) == -1L, "Fabric method_29089 (setTime) was NOT called");
            check(cLvl.getField("dayTime").getLong(lvl) == 4500L, "Fabric setTimeOfDay called with 4500");
            check(cPl.getField("moves").getInt(pl) == 1 && cPl.getField("x").getDouble(pl) == 16.5 && cPl.getField("yaw").getFloat(pl) == -88.0f,
                "Fabric method_5641 (camera) called on player");
            String jf = Files.readString(out, StandardCharsets.UTF_8);
            check(jf.contains("\"hud_hidden\":true") && jf.contains("\"hand_hidden\":true")
                && jf.contains("\"camera_applied\":true") && jf.contains("\"time_applied\":true")
                && jf.contains("\"render_distance_applied\":true"),
                "Fabric trial.json flags all true: " + jf);

            // Structural descriptor fallback when field/method IDs are shifted on class_310
            Path fabShiftCls = compileSources(tmp.resolve("fab-shift-src"), tmp.resolve("fab-shift-cls"), Map.of(
                "net/minecraft/class_638.java", "package net.minecraft; public final class class_638 {}",
                "net/minecraft/class_315.java", "package net.minecraft; public final class class_315 { public boolean field_1842; }",
                "net/minecraft/class_310.java", """
                    package net.minecraft;
                    public final class class_310 {
                        public static class_310 INST;
                        public class_638 field_90001;
                        private Thread field_90002;
                        public final class_315 field_90003 = new class_315();
                        public static class_310 method_99999() { return INST; }
                        public void setThread(Thread t) { field_90002 = t; }
                    }
                    """
            ));
            try (var shiftCl = new java.net.URLClassLoader(new java.net.URL[] { fabShiftCls.toUri().toURL() }, null)) {
                Class<?> sMcCls = shiftCl.loadClass("net.minecraft.class_310");
                Object sMc = sMcCls.getDeclaredConstructor().newInstance();
                sMcCls.getField("INST").set(null, sMc);
                sMcCls.getField("field_90001").set(sMc, shiftCl.loadClass("net.minecraft.class_638").getDeclaredConstructor().newInstance());
                Path outShift = tmp.resolve("fabric-shift.json");
                clearProbeProps();
                System.setProperty("bench.probe.world", "blood_bench");
                System.setProperty("bench.probe.settle", "1");
                System.setProperty("bench.probe.warmup", "0");
                System.setProperty("bench.probe.frames", "2");
                System.setProperty("bench.probe.hideHud", "true");
                System.setProperty("bench.probe.out", outShift.toString());
                System.setProperty("bench.probe.quit", "false");
                runOnNamedThread("Render thread", () -> {
                    try {
                        sMcCls.getMethod("setThread", Thread.class).invoke(sMc, Thread.currentThread());
                        BenchProbeAgent.Hook.init();
                        BenchProbeAgent.Hook.setMc("net.minecraft.class_310", shiftCl);
                        for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
                check(Files.isRegularFile(outShift), "Fabric structural fallback trial.json written");
                Object sOpts = sMcCls.getField("field_90003").get(sMc);
                check(sOpts.getClass().getField("field_1842").getBoolean(sOpts), "Fabric structural fallback hid HUD");
            }
        } finally {
            BenchProbeAgent.Hook.setMc(null, null);
            clearProbeProps();
        }
    }

    public static final class SyntheticTarget {
        public static int calls;
        public static boolean swapBool(long w) { calls++; return w != 0L; }
    }

    private static void testSyntheticClassfilePatchAndVerify() throws Exception {
        byte[] orig;
        try (InputStream in = SyntheticTarget.class.getResourceAsStream("BenchProbeSelfTest$SyntheticTarget.class")) {
            orig = in.readAllBytes();
        }
        byte[] patched = BenchProbeAgent.patchStatic(orig, "swapBool", "(J)Z", "onSdl");
        check(patched != null, "patched SyntheticTarget.swapBool");
        check(ClassFile.of().verify(patched).isEmpty(), "patched SyntheticTarget verifies");
        check(BenchProbeAgent.patchStatic(patched, "swapBool", "(J)Z", "onSdl") == null, "patchStatic is idempotent");

        ClassLoader cl = new ClassLoader(BenchProbeSelfTest.class.getClassLoader()) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals(SyntheticTarget.class.getName())) {
                    Class<?> c = defineClass(name, patched, 0, patched.length);
                    if (resolve) resolveClass(c);
                    return c;
                }
                return super.loadClass(name, resolve);
            }
        };
        Class<?> reloaded = cl.loadClass(SyntheticTarget.class.getName());
        Method m = reloaded.getMethod("swapBool", long.class);
        System.setProperty("bench.probe.warmup", "0");
        System.setProperty("bench.probe.frames", "2");
        System.setProperty("bench.probe.out", "");
        System.setProperty("bench.probe.quit", "false");
        System.setProperty("bench.probe.world", "");
        BenchProbeAgent.Hook.init();
        check(Boolean.FALSE.equals(m.invoke(null, 0L)), "return value false preserved");
        check(Boolean.TRUE.equals(m.invoke(null, 0L)) == false, "0L stays false");
        check(((Boolean) m.invoke(null, 99L)).booleanValue(), "return value true preserved");
        check(reloaded.getField("calls").getInt(null) == 3, "original method invoked 3 times");
        check(BenchProbeAgent.Hook.count == 2, "hook recorded 2 deltas");
    }

    private static Path prismRoot() {
        String env = System.getenv("MARROW_PRISM_DIR");
        if (env != null && !env.isBlank()) return Path.of(env);
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            if (appData != null && !appData.isBlank()) return Path.of(appData, "PrismLauncher");
            String userHome = System.getProperty("user.home", "");
            if (!userHome.isBlank()) return Path.of(userHome, "AppData", "Roaming", "PrismLauncher");
        } else {
            String home = System.getenv("HOME");
            if (home == null || home.isBlank()) home = System.getProperty("user.home", "");
            if (!home.isBlank()) {
                return os.contains("mac")
                    ? Path.of(home, "Library", "Application Support", "PrismLauncher")
                    : Path.of(home, ".local", "share", "PrismLauncher");
            }
        }
        return Path.of(System.getProperty("java.io.tmpdir", "."), "PrismLauncher");
    }

    private record PrismVerifyCase(
        Path jar,
        Path companion,
        String companionLabel,
        String entry,
        String transformName,
        String method,
        String desc,
        String hook,
        boolean strict
    ) {}

    private static Path resolveCompanionJar(Path libs, String... relCandidates) {
        for (String rel : relCandidates) {
            Path p = libs.resolve(rel);
            if (Files.isRegularFile(p)) return p;
        }
        return null;
    }

    private static int[] verifyPrismLibraries(Path libs, PrintStream log) throws Exception {
        Path lwjgl333 = resolveCompanionJar(libs, "org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3.jar");
        Path lwjgl341 = resolveCompanionJar(libs,
            "org/lwjgl/lwjgl/3.4.1/lwjgl-3.4.1.jar",
            "org/lwjgl/lwjgl/3.4.1-unsafe/lwjgl-3.4.1-unsafe.jar",
            "org/lwjgl/lwjgl/3.4.1/lwjgl-3.4.1-unsafe.jar");
        Path lwjgl343 = resolveCompanionJar(libs, "org/lwjgl/lwjgl/3.4.3/lwjgl-3.4.3.jar");
        Path lwjgl343m = resolveCompanionJar(libs, "org/lwjgl/lwjgl/3.4.3-mojang/lwjgl-3.4.3-mojang.jar");
        PrismVerifyCase[] cases = {
            new PrismVerifyCase(libs.resolve("org/lwjgl/lwjgl-glfw/3.3.3/lwjgl-glfw-3.3.3.jar"), lwjgl333, "lwjgl-3.3.3.jar",
                "org/lwjgl/glfw/GLFW.class", "org/lwjgl/glfw/GLFW", "glfwSwapBuffers", "(J)V", "onGlfw", true),
            new PrismVerifyCase(libs.resolve("org/lwjgl/lwjgl-glfw/3.4.1/lwjgl-glfw-3.4.1.jar"), lwjgl341, "lwjgl-3.4.1.jar",
                "org/lwjgl/glfw/GLFW.class", "org/lwjgl/glfw/GLFW", "glfwSwapBuffers", "(J)V", "onGlfw", true),
            new PrismVerifyCase(libs.resolve("org/lwjgl/lwjgl-sdl/3.4.3/lwjgl-sdl-3.4.3.jar"), lwjgl343, "lwjgl-3.4.3.jar",
                "org/lwjgl/sdl/SDLVideo.class", "org/lwjgl/sdl/SDLVideo", "SDL_GL_SwapWindow", "(J)Z", "onSdl", true),
            new PrismVerifyCase(libs.resolve("org/lwjgl/lwjgl-sdl/3.4.3-mojang/lwjgl-sdl-3.4.3-mojang.jar"), lwjgl343m, "lwjgl-3.4.3-mojang.jar",
                "org/lwjgl/sdl/SDLVideo.class", "org/lwjgl/sdl/SDLVideo", "SDL_GL_SwapWindow", "(J)Z", "onSdl", true),
            new PrismVerifyCase(libs.resolve("org/lwjgl/lwjgl/lwjgl/2.9.4-nightly-20150209/lwjgl-2.9.4-nightly-20150209.jar"), null, null,
                "org/lwjgl/opengl/Display.class", "org/lwjgl/opengl/Display", "swapBuffers", "()V", "onDisplay", false),
            new PrismVerifyCase(libs.resolve("com/mojang/minecraft/1.21.1/minecraft-1.21.1-client.jar"), lwjgl341, null,
                "com/mojang/blaze3d/systems/RenderSystem.class", null, "flipFrame", "(J)V", "onGlfw", false),
            new PrismVerifyCase(libs.resolve("com/mojang/minecraft/26.1.2/minecraft-26.1.2-client.jar"), lwjgl341, null,
                "com/mojang/blaze3d/systems/RenderSystem.class", null, "pollEvents", "()V", "onDisplay", false),
        };
        int verified = 0, skipped = 0;
        for (PrismVerifyCase c : cases) {
            Path p = c.jar();
            if (!Files.isRegularFile(p)) continue;
            List<java.net.URL> urls = new ArrayList<>();
            urls.add(p.toUri().toURL());
            if (c.companion() != null) urls.add(c.companion().toUri().toURL());
            try (var ucl = new java.net.URLClassLoader(urls.toArray(new java.net.URL[0]), BenchProbeSelfTest.class.getClassLoader());
                 JarFile jf = new JarFile(p.toFile())) {
                ClassHierarchyResolver chr = ClassHierarchyResolver.ofResourceParsing(ucl)
                    .orElse(ClassHierarchyResolver.defaultResolver())
                    .orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(java.lang.constant.ConstantDescs.CD_Object));
                ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr));
                JarEntry je = jf.getJarEntry(c.entry());
                check(je != null, "entry present: " + c.entry() + " in " + p.getFileName());
                byte[] orig = jf.getInputStream(je).readAllBytes();
                byte[] patched = c.transformName() != null
                    ? BenchProbeAgent.transformClass(c.transformName(), orig)
                    : BenchProbeAgent.patchStatic(orig, c.method(), c.desc(), c.hook());
                check(patched != null, "patched " + p.getFileName() + "!" + c.entry());
                // Confirm both renamed original and wrapper exist in patched ClassModel
                ClassModel pm = cf.parse(patched);
                boolean hasOrig = false, hasWrap = false;
                for (MethodModel mm : pm.methods()) {
                    String mn = mm.methodName().stringValue(), md = mm.methodType().stringValue();
                    if (md.equals(c.desc()) && mn.equals("$$probe$" + c.method())) hasOrig = true;
                    if (md.equals(c.desc()) && mn.equals(c.method())) hasWrap = true;
                }
                check(hasOrig && hasWrap, "wrapper + renamed original present in " + p.getFileName());
                if (c.strict() && c.companionLabel() != null && c.companion() == null) {
                    log.println("[BenchProbeSelfTest] [SKIP] ClassFile.verify for " + p.getFileName() + "!" + c.entry()
                        + " (missing companion " + c.companionLabel() + " in " + libs + ")");
                    skipped++;
                } else {
                    var patchedErrs = cf.verify(patched).stream().map(Throwable::getMessage).toList();
                    if (c.strict()) {
                        check(patchedErrs.isEmpty(), "ClassFile.verify failed for " + p.getFileName() + "!" + c.entry() + ": " + patchedErrs);
                    } else {
                        var origErrs = cf.verify(orig).stream().map(Throwable::getMessage).toList();
                        check(patchedErrs.equals(origErrs), "ClassFile.verify introduced errors in " + p.getFileName() + ": orig=" + origErrs + " patched=" + patchedErrs);
                        for (String e : patchedErrs) {
                            check(!e.contains(c.method()), "verify error mentions patched method " + c.method() + ": " + e);
                        }
                    }
                    verified++;
                }
                check(BenchProbeAgent.patchStatic(patched, c.method(), c.desc(), c.hook()) == null, "idempotent on " + p.getFileName());
            }
        }
        return new int[] { verified, skipped, cases.length };
    }

    private static void testMissingCompanionJarSkip(Path tmp) throws Exception {
        // 1. Missing companion lwjgl-3.4.1.jar triggers [SKIP] cleanly without failing ClassFile.verify
        Path stagedLibs = tmp.resolve("staged-missing-companion/libraries");
        Path dstGlfw = stagedLibs.resolve("org/lwjgl/lwjgl-glfw/3.4.1/lwjgl-glfw-3.4.1.jar");
        Files.createDirectories(dstGlfw.getParent());
        Path realLibs = prismRoot().resolve("libraries");
        Path realGlfw341 = realLibs.resolve("org/lwjgl/lwjgl-glfw/3.4.1/lwjgl-glfw-3.4.1.jar");
        if (Files.isRegularFile(realGlfw341)) {
            Files.copy(realGlfw341, dstGlfw);
        } else {
            // Synthetic GLFW.class so the skip path is verified even without local PrismLauncher JARs
            Path synCls = compileSources(tmp.resolve("syn-glfw-src"), tmp.resolve("syn-glfw-cls"), Map.of(
                "org/lwjgl/glfw/GLFW.java", "package org.lwjgl.glfw; public final class GLFW { public static void glfwSwapBuffers(long w) {} }"
            ));
            try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(dstGlfw))) {
                jos.putNextEntry(new JarEntry("org/lwjgl/glfw/GLFW.class"));
                jos.write(Files.readAllBytes(synCls.resolve("org/lwjgl/glfw/GLFW.class")));
                jos.closeEntry();
            }
        }
        ByteArrayOutputStream cap = new ByteArrayOutputStream();
        int[] counts = verifyPrismLibraries(stagedLibs, new PrintStream(cap, true, StandardCharsets.UTF_8));
        String out = cap.toString(StandardCharsets.UTF_8);
        check(counts[0] == 0 && counts[1] == 1, "missing companion gives verified=0 skipped=1, got " + Arrays.toString(counts) + " out=" + out);
        check(out.contains("[SKIP]") && out.contains("lwjgl-glfw-3.4.1.jar") && out.contains("lwjgl-3.4.1.jar"),
            "skip log names JAR and missing companion: " + out);

        // 2. When lwjgl-3.4.1-unsafe.jar is staged under 3.4.1/ (not 3.4.1-unsafe/), strict verification runs and passes
        Path realUnsafeAlt = resolveCompanionJar(realLibs,
            "org/lwjgl/lwjgl/3.4.1/lwjgl-3.4.1-unsafe.jar",
            "org/lwjgl/lwjgl/3.4.1-unsafe/lwjgl-3.4.1-unsafe.jar");
        if (Files.isRegularFile(realGlfw341) && realUnsafeAlt != null) {
            Path dstUnsafe = stagedLibs.resolve("org/lwjgl/lwjgl/3.4.1/lwjgl-3.4.1-unsafe.jar");
            Files.createDirectories(dstUnsafe.getParent());
            Files.copy(realUnsafeAlt, dstUnsafe);
            ByteArrayOutputStream cap2 = new ByteArrayOutputStream();
            int[] counts2 = verifyPrismLibraries(stagedLibs, new PrintStream(cap2, true, StandardCharsets.UTF_8));
            String out2 = cap2.toString(StandardCharsets.UTF_8);
            check(counts2[0] == 1 && counts2[1] == 0, "staged 3.4.1/lwjgl-3.4.1-unsafe.jar runs strict verify: " + Arrays.toString(counts2) + " out=" + out2);
            check(!out2.contains("[SKIP]"), "no skip when companion JAR is present: " + out2);
        }
    }

    private static void testRealPrismClasses() throws Exception {
        Path libs = prismRoot().resolve("libraries");
        int[] counts = verifyPrismLibraries(libs, System.out);
        String suffix = counts[1] > 0 ? " (skipped " + counts[1] + ")" : "";
        System.out.println("[BenchProbeSelfTest] verified " + counts[0] + "/" + counts[2] + " real PrismLauncher JAR classes" + suffix);
    }

    private static void clearProbeProps() {
        System.clearProperty("bench.probe.verifyPng");
        System.clearProperty("bench.probe.delayFrames");
        System.clearProperty("bench.probe.settle");
        System.clearProperty("bench.probe.settleMs");
        System.clearProperty("bench.probe.durationMs");
        System.clearProperty("bench.probe.waitChunks");
        System.clearProperty("bench.probe.waitChunksTimeoutMs");
        System.clearProperty("bench.probe.requireChunksSettled");
        System.clearProperty("bench.probe.minChunks");
        System.clearProperty("bench.probe.waitWorld");
        System.clearProperty("bench.probe.world");
        System.clearProperty("bench.probe.hideHud");
        System.clearProperty("bench.probe.hideHand");
        System.clearProperty("bench.probe.camera");
        System.clearProperty("bench.probe.time");
        System.clearProperty("bench.probe.rd");
        System.clearProperty("bench.probe.panDegPerSec");
        System.clearProperty("bench.probe.flyVel");
        System.clearProperty("bench.probe.freezeCamera");
        System.clearProperty("bench.probe.strictSize");
        System.clearProperty("bench.probe.warmupMs");
        System.clearProperty("bench.probe.recordT0");
        System.clearProperty("bench.probe.saveWorld");
        System.clearProperty("bench.probe.spectator");
        System.clearProperty("bench.probe.weather");
        System.clearProperty("bench.probe.cmds");
        System.clearProperty("bench.probe.flight");
        System.clearProperty("bench.probe.irisSwap");
        System.clearProperty("marrow.probe.terrainPending");
    }

    private static byte[] parseAndVerifyPng(byte[] png, int expW, int expH) throws Exception {
        byte[] sig = { (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n' };
        check(png != null && png.length >= sig.length + 25 + 12, "PNG minimum length");
        for (int i = 0; i < sig.length; i++) {
            check(png[i] == sig[i], "PNG signature byte " + i);
        }
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(png, sig.length, png.length - sig.length));
        int pos = sig.length;
        boolean sawIhdr = false, sawIend = false;
        ByteArrayOutputStream idatAll = new ByteArrayOutputStream();
        CRC32 crc = new CRC32();
        while (pos < png.length) {
            check(!sawIend, "no trailing chunks after IEND");
            int len = in.readInt();
            check(len >= 0 && pos + 12L + len <= png.length, "chunk length in bounds: " + len);
            byte[] type = new byte[4];
            in.readFully(type);
            byte[] data = new byte[len];
            if (len > 0) in.readFully(data);
            int storedCrc = in.readInt();
            pos += 12 + len;
            String tag = new String(type, StandardCharsets.ISO_8859_1);
            crc.reset();
            crc.update(type);
            if (len > 0) crc.update(data);
            check((int) crc.getValue() == storedCrc, "CRC-32 mismatch for chunk " + tag);
            if (!sawIhdr) {
                check("IHDR".equals(tag) && len == 13, "first chunk is 13-byte IHDR, got " + tag + " len=" + len);
                DataInputStream ih = new DataInputStream(new ByteArrayInputStream(data));
                check(ih.readInt() == expW, "IHDR width == " + expW);
                check(ih.readInt() == expH, "IHDR height == " + expH);
                check(ih.readUnsignedByte() == 8, "IHDR bitDepth == 8");
                check(ih.readUnsignedByte() == 6, "IHDR colorType == 6 (RGBA)");
                check(ih.readUnsignedByte() == 0, "IHDR compression == 0");
                check(ih.readUnsignedByte() == 0, "IHDR filter == 0");
                check(ih.readUnsignedByte() == 0, "IHDR interlace == 0");
                sawIhdr = true;
            } else if ("IDAT".equals(tag)) {
                idatAll.write(data);
            } else if ("IEND".equals(tag)) {
                check(len == 0, "IEND length == 0");
                check(storedCrc == 0xAE426082, "IEND CRC matches RFC 2083");
                sawIend = true;
            }
        }
        check(sawIhdr && sawIend && pos == png.length, "PNG ends cleanly at IEND");
        byte[] compressed = idatAll.toByteArray();
        check(compressed.length > 0, "IDAT payload non-empty");
        int rowBytes = expW * 4;
        byte[] inflated = new byte[(rowBytes + 1) * expH];
        Inflater inf = new Inflater();
        try {
            inf.setInput(compressed);
            int off = 0;
            while (!inf.finished() && off < inflated.length) {
                int n = inf.inflate(inflated, off, inflated.length - off);
                if (n == 0) {
                    check(!inf.needsDictionary() && !inf.needsInput(), "Inflater stalled before end of stream");
                    break;
                }
                off += n;
            }
            byte[] extra = new byte[1];
            int trailing = inf.inflate(extra);
            check(trailing == 0 && inf.finished(), "Inflater finished with no trailing uncompressed bytes");
            check(off == inflated.length, "inflated byte count == " + inflated.length + ", got " + off);
        } finally {
            inf.end();
        }
        byte[] topDown = new byte[rowBytes * expH];
        for (int y = 0; y < expH; y++) {
            int srcOff = y * (rowBytes + 1);
            check(inflated[srcOff] == 0, "scanline " + y + " filter byte == 0");
            System.arraycopy(inflated, srcOff + 1, topDown, y * rowBytes, rowBytes);
        }
        return topDown;
    }

    private static byte[] makePatternRgba(int w, int h) {
        byte[] out = new byte[w * h * 4];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y * w + x) * 4;
                out[i] = (byte) ((x * 53 + y * 17 + 129) & 0xFF);
                out[i + 1] = (byte) ((x * 29 + y * 97 + 11) & 0xFF);
                out[i + 2] = (byte) ((x * 71 + y * 41 + 200) & 0xFF);
                out[i + 3] = (byte) ((y == 0 && x == 0) ? 0 : (y == h - 1 && x == w - 1) ? 255 : 128 + x);
            }
        }
        return out;
    }

    private static void assertVerticallyFlipped(byte[] bottomUp, byte[] topDown, int w, int h) {
        int rowBytes = w * 4;
        for (int py = 0; py < h; py++) {
            int srcY = h - 1 - py;
            for (int bx = 0; bx < rowBytes; bx++) {
                byte exp = bottomUp[srcY * rowBytes + bx];
                byte got = topDown[py * rowBytes + bx];
                check(got == exp, "pixel mismatch at pngRow=" + py + " byte=" + bx + " exp=" + (exp & 0xFF) + " got=" + (got & 0xFF));
            }
        }
    }

    private static void testPngEncoderRoundTrip() throws Exception {
        int[][] sizes = { { 1, 1 }, { 5, 3 }, { 2, 4 } };
        for (int[] sz : sizes) {
            int w = sz[0], h = sz[1];
            byte[] bottomUp = makePatternRgba(w, h);
            byte[] png = BenchProbeAgent.Hook.encodeRgbaPng(bottomUp, w, h);
            byte[] topDown = parseAndVerifyPng(png, w, h);
            assertVerticallyFlipped(bottomUp, topDown, w, h);
        }
        // Direct ByteBuffer with non-zero starting position must be preserved and flipped identically
        int w = 5, h = 3;
        byte[] bottomUp = makePatternRgba(w, h);
        ByteBuffer direct = ByteBuffer.allocateDirect(bottomUp.length + 16);
        ((Buffer) direct).position(7);
        direct.put(bottomUp);
        ((Buffer) direct).position(7);
        byte[] directPng = BenchProbeAgent.Hook.encodeRgbaPng(direct, w, h);
        check(direct.position() == 7, "encodeRgbaPng preserves ByteBuffer position");
        assertVerticallyFlipped(bottomUp, parseAndVerifyPng(directPng, w, h), w, h);

        boolean threw = false;
        try { BenchProbeAgent.Hook.encodeRgbaPng((byte[]) null, 2, 2); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "encodeRgbaPng rejects null buffer");
        threw = false;
        try { BenchProbeAgent.Hook.encodeRgbaPng(new byte[16], 0, 2); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "encodeRgbaPng rejects zero width");
        threw = false;
        try { BenchProbeAgent.Hook.encodeRgbaPng(new byte[16], 2, -1); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "encodeRgbaPng rejects negative height");
        threw = false;
        try { BenchProbeAgent.Hook.encodeRgbaPng(new byte[15], 2, 2); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "encodeRgbaPng rejects truncated buffer");
    }

    private static void testJsonEscape() {
        check("null".equals(BenchProbeAgent.Hook.jsonEscape(null)), "jsonEscape(null)");
        check("\"\"".equals(BenchProbeAgent.Hook.jsonEscape("")), "jsonEscape empty");
        check("\"Apple M4\"".equals(BenchProbeAgent.Hook.jsonEscape("Apple M4")), "jsonEscape plain");
        check("\"4.6.0 / PCIe\"".equals(BenchProbeAgent.Hook.jsonEscape("4.6.0 / PCIe")), "jsonEscape slash");
        String raw = "NVIDIA \"RTX\" 3080\\PCIe\b\f\n\r\t\u0000\u0007\u001f";
        String exp = "\"NVIDIA \\\"RTX\\\" 3080\\\\PCIe\\b\\f\\n\\r\\t\\u0000\\u0007\\u001f\"";
        String got = BenchProbeAgent.Hook.jsonEscape(raw);
        check(exp.equals(got), "jsonEscape special chars: got=" + got);
    }

    private static String sha256Hex(byte[] data) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder sb = new StringBuilder(64);
        for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", Integer.valueOf(b & 0xFF)));
        return sb.toString();
    }

    private static Path compileMockGl11(Path tmp) throws Exception {
        String gl11Code = """
            package org.lwjgl.opengl;
            import java.nio.ByteBuffer;
            public final class GL11 {
                public static String vendor = "Acme \\"GPU\\"\\\\Lab";
                public static String renderer = "RTX 5070 Ti / \\"Test\\"\\nLine";
                public static String version = "4.6.0 \\"Core\\"\\\\1";
                public static int getStringCalls;
                public static boolean failGetStringOnce;
                public static int packAlign = 8;
                public static int packRowLen = 13;
                public static int packSkipRows = 2;
                public static int packSkipPix = 3;
                public static int readBuffer = 0x0405;
                public static int fboReadBuffer = 0x8CE0;
                public static int readFbo = 7;
                public static int pixelPackBuf = 11;
                public static int alignAtRead = -1;
                public static int rowLenAtRead = -1;
                public static int readBufAtRead = -1;
                public static int readFboAtRead = -1;
                public static int pboAtRead = -1;
                public static int readBufQueriedOnFbo = 0;
                public static int readBufChangedOnFbo = 0;
                public static int bindFboCalls = 0;
                public static int bindPboCalls = 0;
                public static boolean throwOnUnbindFbo;
                public static boolean throwOnUnbindPbo;
                public static boolean throwOnRestorePbo;
                public static boolean directAtRead;
                public static int readCalls;
                public static boolean throwOnRead;
                public static int errorAfterRead;
                public static int currentError;
                public static byte[] pixels = new byte[0];
                public static int viewportW = 0;
                public static int viewportH = 0;
                public static boolean throwOnViewport = false;
                public static void reset() {
                    getStringCalls = 0; failGetStringOnce = false;
                    packAlign = 8; packRowLen = 13; packSkipRows = 2; packSkipPix = 3;
                    readBuffer = 0x0405; fboReadBuffer = 0x8CE0; readFbo = 7; pixelPackBuf = 11;
                    alignAtRead = -1; rowLenAtRead = -1; readBufAtRead = -1; readFboAtRead = -1; pboAtRead = -1;
                    readBufQueriedOnFbo = 0; readBufChangedOnFbo = 0; bindFboCalls = 0; bindPboCalls = 0;
                    throwOnUnbindFbo = false; throwOnUnbindPbo = false; throwOnRestorePbo = false;
                    directAtRead = false; readCalls = 0; throwOnRead = false; errorAfterRead = 0; currentError = 0;
                    throwOnViewport = false;
                }
                public static void glGetIntegerv(int pname, int[] out) {
                    if (pname == 0x0BA2) {
                        if (throwOnViewport) throw new RuntimeException("simulated viewport failure");
                        if (out != null && out.length >= 4) {
                            out[0] = 0; out[1] = 0; out[2] = viewportW; out[3] = viewportH;
                        }
                    }
                }
                public static String glGetString(int name) {
                    getStringCalls++;
                    if (failGetStringOnce) {
                        failGetStringOnce = false;
                        throw new IllegalStateException("No OpenGL context current");
                    }
                    if (name == 0x1F00) return vendor;
                    if (name == 0x1F01) return renderer;
                    if (name == 0x1F02) return version;
                    return null;
                }
                public static int glGetInteger(int pname) {
                    if (pname == 0x0D05) return packAlign;
                    if (pname == 0x0D02) return packRowLen;
                    if (pname == 0x0D03) return packSkipRows;
                    if (pname == 0x0D04) return packSkipPix;
                    if (pname == 0x8CAA) return readFbo;
                    if (pname == 0x88ED) return pixelPackBuf;
                    if (pname == 0x0C02) {
                        if (readFbo != 0) readBufQueriedOnFbo = readFbo;
                        return readFbo == 0 ? readBuffer : fboReadBuffer;
                    }
                    return 0;
                }
                public static void glPixelStorei(int pname, int param) {
                    if (pname == 0x0D05) packAlign = param;
                    else if (pname == 0x0D02) packRowLen = param;
                    else if (pname == 0x0D03) packSkipRows = param;
                    else if (pname == 0x0D04) packSkipPix = param;
                }
                public static void glReadBuffer(int mode) {
                    if (readFbo != 0) readBufChangedOnFbo = readFbo;
                    if (readFbo == 0) readBuffer = mode;
                    else fboReadBuffer = mode;
                }
                public static int glGetError() { int e = currentError; currentError = 0; return e; }
                public static void glReadPixels(int x, int y, int w, int h, int fmt, int type, ByteBuffer buf) {
                    readCalls++;
                    alignAtRead = packAlign;
                    rowLenAtRead = packRowLen;
                    readBufAtRead = readBuffer;
                    readFboAtRead = readFbo;
                    pboAtRead = pixelPackBuf;
                    directAtRead = buf != null && buf.isDirect();
                    if (x != 0 || y != 0 || fmt != 0x1908 || type != 0x1401) throw new IllegalArgumentException("bad glReadPixels args");
                    if (throwOnRead) throw new RuntimeException("simulated read failure");
                    if (errorAfterRead != 0) { currentError = errorAfterRead; return; }
                    if (buf.remaining() < w * h * 4 || pixels.length < w * h * 4) throw new IllegalArgumentException("short pixel buffer");
                    ByteBuffer dup = buf.duplicate();
                    dup.put(pixels, 0, w * h * 4);
                }
            }
            """;
        String gl30Code = """
            package org.lwjgl.opengl;
            public final class GL30 {
                public static void glBindFramebuffer(int target, int fb) {
                    if (target != 0x8CA8) throw new IllegalArgumentException("expected GL_READ_FRAMEBUFFER (0x8CA8), got 0x" + Integer.toHexString(target));
                    GL11.bindFboCalls++;
                    if (fb == 0 && GL11.throwOnUnbindFbo) throw new RuntimeException("simulated FBO unbind failure");
                    GL11.readFbo = fb;
                }
            }
            """;
        String gl15Code = """
            package org.lwjgl.opengl;
            public final class GL15 {
                public static void glBindBuffer(int target, int buf) {
                    if (target != 0x88EB) throw new IllegalArgumentException("expected GL_PIXEL_PACK_BUFFER (0x88EB), got 0x" + Integer.toHexString(target));
                    GL11.bindPboCalls++;
                    if (buf == 0 && GL11.throwOnUnbindPbo) throw new RuntimeException("simulated PBO unbind failure");
                    if (buf != 0 && GL11.throwOnRestorePbo) throw new RuntimeException("simulated PBO restore failure");
                    GL11.pixelPackBuf = buf;
                }
            }
            """;
        compileSources(tmp.resolve("mock-gl-only11-src"), tmp.resolve("mock-gl-only11-cls"), Map.of(
            "org/lwjgl/opengl/GL11.java", gl11Code
        ));
        return compileSources(tmp.resolve("mock-gl-src"), tmp.resolve("mock-gl-cls"), Map.of(
            "org/lwjgl/opengl/GL11.java", gl11Code,
            "org/lwjgl/opengl/GL30.java", gl30Code,
            "org/lwjgl/opengl/GL15.java", gl15Code
        ));
    }

    private static void testGlInfoAndVerifyPngEndToEnd(Path tmp) throws Exception {
        check(BenchProbeAgent.transformClass("org/lwjgl/opengl/GL11", new byte[64]) == null, "GL11 bytecode untouched");
        Path clsDir = compileMockGl11(tmp);
        Path runDir = tmp.resolve("vpng-run");
        Files.createDirectories(runDir);
        int w = 5, h = 3;
        byte[] pattern = makePatternRgba(w, h);
        try (var mockCl = new java.net.URLClassLoader(new java.net.URL[] { clsDir.toUri().toURL() }, null)) {
            Class<?> gl = mockCl.loadClass("org.lwjgl.opengl.GL11");
            Method reset = gl.getMethod("reset");
            gl.getField("pixels").set(null, pattern);
            gl.getField("viewportW").setInt(null, w);
            gl.getField("viewportH").setInt(null, h);
            BenchProbeAgent.Hook.setGlLoader(mockCl);

            // 1. Happy path: first-frame GL info + final-frame verify.png + state restore
            reset.invoke(null);
            Path out = runDir.resolve("trial-ok.json");
            Path pngPath = runDir.resolve("verify..ok.png"); // double dot inside filename is allowed
            System.setProperty("bench.probe.warmup", "2");
            System.setProperty("bench.probe.frames", "4");
            System.setProperty("bench.probe.width", String.valueOf(w));
            System.setProperty("bench.probe.height", String.valueOf(h));
            System.setProperty("bench.probe.out", out.toString());
            System.setProperty("bench.probe.verifyPng", pngPath.toString());
            System.setProperty("bench.probe.quit", "false");
            System.setProperty("bench.probe.world", "");
            PrintStream origOut = System.out;
            ByteArrayOutputStream cap = new ByteArrayOutputStream();
            System.setOut(new PrintStream(cap, true, StandardCharsets.UTF_8));
            try {
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 6; i++) {
                    BenchProbeAgent.Hook.onGlfw(0L);
                    check(!Files.exists(pngPath), "verifyPng not written before final frame " + i);
                }
                BenchProbeAgent.Hook.onGlfw(0L);
            } finally {
                System.setOut(origOut);
            }
            String stdout = cap.toString(StandardCharsets.UTF_8);
            check(stdout.contains("[BenchProbe] gl_renderer=RTX 5070 Ti / \"Test\" Line"), "stdout prints sanitized gl_renderer: " + stdout);
            check(gl.getField("getStringCalls").getInt(null) == 3, "glGetString called once per enum (3 total)");
            check(gl.getField("readCalls").getInt(null) == 1, "glReadPixels called exactly once");
            check(gl.getField("directAtRead").getBoolean(null), "glReadPixels received direct ByteBuffer");
            check(gl.getField("alignAtRead").getInt(null) == 1, "GL_PACK_ALIGNMENT set to 1 during read");
            check(gl.getField("rowLenAtRead").getInt(null) == 0, "GL_PACK_ROW_LENGTH set to 0 during read");
            check(gl.getField("readBufAtRead").getInt(null) == 0x0404, "GL_READ_BUFFER switched to GL_FRONT post-swap");
            check(gl.getField("readFboAtRead").getInt(null) == 0, "GL_READ_FRAMEBUFFER bound to 0 during read");
            check(gl.getField("pboAtRead").getInt(null) == 0, "GL_PIXEL_PACK_BUFFER bound to 0 during read");
            check(gl.getField("readBufQueriedOnFbo").getInt(null) == 0, "GL_READ_BUFFER queried on default FBO 0");
            check(gl.getField("readBufChangedOnFbo").getInt(null) == 0, "GL_READ_BUFFER changed/restored on default FBO 0");
            check(gl.getField("bindFboCalls").getInt(null) == 2, "glBindFramebuffer called twice (bind 0 + restore 7)");
            check(gl.getField("bindPboCalls").getInt(null) == 2, "glBindBuffer called twice (bind 0 + restore 11)");
            check(gl.getField("packAlign").getInt(null) == 8, "GL_PACK_ALIGNMENT restored to 8");
            check(gl.getField("packRowLen").getInt(null) == 13, "GL_PACK_ROW_LENGTH restored to 13");
            check(gl.getField("packSkipRows").getInt(null) == 2, "GL_PACK_SKIP_ROWS restored to 2");
            check(gl.getField("packSkipPix").getInt(null) == 3, "GL_PACK_SKIP_PIXELS restored to 3");
            check(gl.getField("readBuffer").getInt(null) == 0x0405, "default FBO GL_READ_BUFFER restored to GL_BACK");
            check(gl.getField("fboReadBuffer").getInt(null) == 0x8CE0, "custom FBO GL_READ_BUFFER left untouched at COLOR_ATTACHMENT0");
            check(gl.getField("readFbo").getInt(null) == 7, "GL_READ_FRAMEBUFFER restored to 7");
            check(gl.getField("pixelPackBuf").getInt(null) == 11, "GL_PIXEL_PACK_BUFFER restored to 11");
            check(Files.isRegularFile(pngPath), "verifyPng written atomically");
            byte[] pngBytes = Files.readAllBytes(pngPath);
            byte[] expectedOpaque = pattern.clone();
            for (int i = 3; i < expectedOpaque.length; i += 4) expectedOpaque[i] = (byte) 0xFF;
            byte[] decoded = parseAndVerifyPng(pngBytes, w, h);
            assertVerticallyFlipped(expectedOpaque, decoded, w, h);
            for (int i = 3; i < decoded.length; i += 4) {
                check((decoded[i] & 0xFF) == 255, "verifyPng alpha byte at " + i + " must be 255, got " + (decoded[i] & 0xFF));
            }
            String expSha = sha256Hex(pngBytes);
            String json = Files.readString(out, StandardCharsets.UTF_8);
            check(json.contains("\"gl_vendor\":\"Acme \\\"GPU\\\"\\\\Lab\""), "gl_vendor escaped: " + json);
            check(json.contains("\"gl_renderer\":\"RTX 5070 Ti / \\\"Test\\\"\\nLine\""), "gl_renderer escaped: " + json);
            check(json.contains("\"gl_version\":\"4.6.0 \\\"Core\\\"\\\\1\""), "gl_version escaped: " + json);
            check(json.contains("\"verify_png_written\":true"), "verify_png_written=true: " + json);
            check(json.contains("\"verify_png_sha256\":\"" + expSha + "\""), "verify_png_sha256 matches file: " + json);
            try (var ls = Files.list(runDir)) {
                check(ls.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")), "no leftover .tmp files");
            }

            // 2. Reject traversal ('..'), missing parent dir, and directory target cleanly without touching GL
            String[] badPaths = {
                runDir.toString() + File.separator + ".." + File.separator + "escape.png",
                "sub/../escape.png",
                "sub\\..\\escape.png",
                runDir.resolve("missing-parent/verify.png").toString(),
                runDir.toString(),
                runDir.toString() + File.separator + "bad\0name.png"
            };
            for (int bi = 0; bi < badPaths.length; bi++) {
                reset.invoke(null);
                Path badOut = runDir.resolve("trial-bad-" + bi + ".json");
                System.setProperty("bench.probe.warmup", "0");
                System.setProperty("bench.probe.frames", "2");
                System.setProperty("bench.probe.out", badOut.toString());
                System.setProperty("bench.probe.verifyPng", badPaths[bi]);
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
                check(Files.isRegularFile(badOut), "trial.json still written for bad verifyPng " + bi);
                check(gl.getField("readCalls").getInt(null) == 0, "glReadPixels skipped for bad path " + bi);
                String bj = Files.readString(badOut, StandardCharsets.UTF_8);
                check(bj.contains("\"verify_png_written\":false"), "verify_png_written=false for bad path " + bi);
                check(bj.contains("\"verify_png_sha256\":null"), "verify_png_sha256=null for bad path " + bi);
            }
            check(!Files.exists(tmp.resolve("escape.png")), "traversal path did not create file");

            // 3. Exception during glReadPixels restores GL state and does not crash trial
            reset.invoke(null);
            gl.getField("throwOnRead").setBoolean(null, true);
            Path errPng = runDir.resolve("should-not-exist-throw.png");
            Path errOut = runDir.resolve("trial-throw.json");
            System.setProperty("bench.probe.out", errOut.toString());
            System.setProperty("bench.probe.verifyPng", errPng.toString());
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            check(gl.getField("packAlign").getInt(null) == 8, "GL_PACK_ALIGNMENT restored after exception");
            check(gl.getField("readBuffer").getInt(null) == 0x0405, "GL_READ_BUFFER restored after exception");
            check(gl.getField("readFbo").getInt(null) == 7, "GL_READ_FRAMEBUFFER restored after exception");
            check(gl.getField("pixelPackBuf").getInt(null) == 11, "GL_PIXEL_PACK_BUFFER restored after exception");
            check(!Files.exists(errPng), "no PNG written after exception");
            String ej = Files.readString(errOut, StandardCharsets.UTF_8);
            check(ej.contains("\"verify_png_written\":false") && ej.contains("\"verify_png_sha256\":null"), "throw trial JSON flags false/null");

            // 4. GL error during glReadPixels aborts write and restores GL state
            reset.invoke(null);
            gl.getField("errorAfterRead").setInt(null, 0x0502);
            Path glErrPng = runDir.resolve("should-not-exist-glerr.png");
            Path glErrOut = runDir.resolve("trial-glerr.json");
            System.setProperty("bench.probe.out", glErrOut.toString());
            System.setProperty("bench.probe.verifyPng", glErrPng.toString());
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            check(gl.getField("packAlign").getInt(null) == 8, "GL_PACK_ALIGNMENT restored after GL error");
            check(gl.getField("readFbo").getInt(null) == 7, "GL_READ_FRAMEBUFFER restored after GL error");
            check(gl.getField("pixelPackBuf").getInt(null) == 11, "GL_PIXEL_PACK_BUFFER restored after GL error");
            check(!Files.exists(glErrPng), "no PNG written after GL error");
            String gj = Files.readString(glErrOut, StandardCharsets.UTF_8);
            check(gj.contains("\"verify_png_written\":false") && gj.contains("\"verify_png_sha256\":null"), "GL error trial JSON flags false/null");

            // 5. Deferred GL context on frame 1 retries once in finish()
            reset.invoke(null);
            gl.getField("failGetStringOnce").setBoolean(null, true);
            Path defOut = runDir.resolve("trial-deferred.json");
            System.setProperty("bench.probe.out", defOut.toString());
            System.clearProperty("bench.probe.verifyPng");
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            String dj = Files.readString(defOut, StandardCharsets.UTF_8);
            check(dj.contains("\"gl_vendor\":\"Acme \\\"GPU\\\"\\\\Lab\""), "deferred GL info populated in finish(): " + dj);

            // 6. All-zero framebuffer alpha (vanilla 1.21.1 on Metal/GL) becomes opaque 255 in verify.png
            reset.invoke(null);
            byte[] zeroAlpha = pattern.clone();
            for (int i = 3; i < zeroAlpha.length; i += 4) zeroAlpha[i] = 0;
            gl.getField("pixels").set(null, zeroAlpha);
            Path zaPng = runDir.resolve("verify-zero-alpha.png");
            Path zaOut = runDir.resolve("trial-zero-alpha.json");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.out", zaOut.toString());
            System.setProperty("bench.probe.verifyPng", zaPng.toString());
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            byte[] zaDecoded = parseAndVerifyPng(Files.readAllBytes(zaPng), w, h);
            assertVerticallyFlipped(expectedOpaque, zaDecoded, w, h);

            // 7. Failure to unbind non-zero PBO aborts glReadPixels and still restores read FBO
            reset.invoke(null);
            gl.getField("throwOnUnbindPbo").setBoolean(null, true);
            Path pboFailPng = runDir.resolve("should-not-exist-pbo.png");
            Path pboFailOut = runDir.resolve("trial-pbo-fail.json");
            System.setProperty("bench.probe.out", pboFailOut.toString());
            System.setProperty("bench.probe.verifyPng", pboFailPng.toString());
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            check(gl.getField("readCalls").getInt(null) == 0, "glReadPixels skipped when PBO unbind fails");
            check(gl.getField("readFbo").getInt(null) == 7, "GL_READ_FRAMEBUFFER restored after PBO unbind failure");
            check(!Files.exists(pboFailPng), "no PNG written after PBO unbind failure");

            // 8. Failure to unbind non-zero FBO aborts glReadPixels cleanly
            reset.invoke(null);
            gl.getField("throwOnUnbindFbo").setBoolean(null, true);
            Path fboFailPng = runDir.resolve("should-not-exist-fbo.png");
            Path fboFailOut = runDir.resolve("trial-fbo-fail.json");
            System.setProperty("bench.probe.out", fboFailOut.toString());
            System.setProperty("bench.probe.verifyPng", fboFailPng.toString());
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            check(gl.getField("readCalls").getInt(null) == 0, "glReadPixels skipped when FBO unbind fails");
            check(!Files.exists(fboFailPng), "no PNG written after FBO unbind failure");

            // 9. Restore failure in GL15.glBindBuffer does not block restoring GL_READ_FRAMEBUFFER or GL_PACK_*
            reset.invoke(null);
            gl.getField("pixels").set(null, pattern);
            gl.getField("throwOnRestorePbo").setBoolean(null, true);
            Path isoPng = runDir.resolve("verify-restore-iso.png");
            Path isoOut = runDir.resolve("trial-restore-iso.json");
            System.setProperty("bench.probe.out", isoOut.toString());
            System.setProperty("bench.probe.verifyPng", isoPng.toString());
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            check(gl.getField("readFbo").getInt(null) == 7, "GL_READ_FRAMEBUFFER restored despite PBO restore exception");
            check(gl.getField("packAlign").getInt(null) == 8, "GL_PACK_ALIGNMENT restored despite PBO restore exception");
            check(gl.getField("readBuffer").getInt(null) == 0x0405, "GL_READ_BUFFER restored despite PBO restore exception");

            // 10. GL11-only classloader (no GL30/GL15): succeeds when FBO/PBO are 0, aborts when non-zero
            try (var gl11OnlyCl = new java.net.URLClassLoader(new java.net.URL[] { tmp.resolve("mock-gl-only11-cls").toUri().toURL() }, null)) {
                Class<?> glOnly = gl11OnlyCl.loadClass("org.lwjgl.opengl.GL11");
                Method resetOnly = glOnly.getMethod("reset");
                glOnly.getField("pixels").set(null, pattern);
                glOnly.getField("viewportW").setInt(null, w);
                glOnly.getField("viewportH").setInt(null, h);
                BenchProbeAgent.Hook.setGlLoader(gl11OnlyCl);

                resetOnly.invoke(null);
                glOnly.getField("readFbo").setInt(null, 0);
                glOnly.getField("pixelPackBuf").setInt(null, 0);
                Path ok11Png = runDir.resolve("verify-gl11-only.png");
                System.setProperty("bench.probe.out", runDir.resolve("trial-gl11-ok.json").toString());
                System.setProperty("bench.probe.verifyPng", ok11Png.toString());
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
                check(Files.isRegularFile(ok11Png), "GL11-only capture succeeds when FBO/PBO are 0");

                resetOnly.invoke(null);
                glOnly.getField("readFbo").setInt(null, 7);
                glOnly.getField("pixelPackBuf").setInt(null, 0);
                Path bad11Png = runDir.resolve("should-not-exist-gl11-fbo.png");
                System.setProperty("bench.probe.out", runDir.resolve("trial-gl11-fbo.json").toString());
                System.setProperty("bench.probe.verifyPng", bad11Png.toString());
                BenchProbeAgent.Hook.init();
                for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
                check(glOnly.getField("readCalls").getInt(null) == 0 && !Files.exists(bad11Png),
                    "GL11-only capture aborts safely when non-zero FBO is bound");
            }
            // 11. Viewport query failure skips glReadPixels and emits null dimensions even with width/height set
            BenchProbeAgent.Hook.setGlLoader(mockCl);
            reset.invoke(null);
            gl.getField("throwOnViewport").setBoolean(null, true);
            Path noVpPng = runDir.resolve("should-not-exist-novp.png");
            Path noVpOut = runDir.resolve("trial-novp.json");
            System.setProperty("bench.probe.out", noVpOut.toString());
            System.setProperty("bench.probe.verifyPng", noVpPng.toString());
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onGlfw(0L);
            check(gl.getField("readCalls").getInt(null) == 0 && !Files.exists(noVpPng),
                "viewport query failure skips glReadPixels and verifyPng");
            String nvj = Files.readString(noVpOut, StandardCharsets.UTF_8);
            check(nvj.contains("\"gl_width\":null") && nvj.contains("\"gl_height\":null")
                && nvj.contains("\"verify_png_written\":false"),
                "viewport query failure emits null dims: " + nvj);
        } finally {
            BenchProbeAgent.Hook.setGlLoader(null);
            clearProbeProps();
        }
    }

    private static void testSettleMsDelayAndClamping(Path tmp) throws Exception {
        clearProbeProps();
        try {
            // 1. waitWorld=true: settleMs delays post-join warmup without inflating world_join_ms.
            Path out = tmp.resolve("settle-world.json");
            FakeMc mc = new FakeMc();
            mc.overlay = null;
            mc.screen = new Object();
            FakeMc.INST = mc;
            System.setProperty("bench.probe.world", "blood_bench");
            System.setProperty("bench.probe.settle", "1");
            System.setProperty("bench.probe.settleMs", "80");
            System.setProperty("bench.probe.warmup", "2");
            System.setProperty("bench.probe.frames", "3");
            System.setProperty("bench.probe.width", "1280");
            System.setProperty("bench.probe.height", "720");
            System.setProperty("bench.probe.out", out.toString());
            System.setProperty("bench.probe.quit", "false");
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMc.class.getName(), FakeMc.class.getClassLoader());
            // Title screen emits splashDone while staying in state 0.
            BenchProbeAgent.Hook.onGlfw(0L);
            check(BenchProbeAgent.Hook.state == 0, "settleMs test waits on title screen");
            // Enter world: 1 settle frame enters state 1 and starts the 80 ms settle timer.
            mc.level = new Object();
            mc.screen = null;
            BenchProbeAgent.Hook.onGlfw(0L);
            check(BenchProbeAgent.Hook.state == 1, "enters state 1 with pending settleMs");
            // Rapid swaps before 80 ms must keep state 1 without decrementing warmup.
            for (int i = 0; i < 20; i++) {
                BenchProbeAgent.Hook.onGlfw(0L);
            }
            check(BenchProbeAgent.Hook.state == 1 && BenchProbeAgent.Hook.count == 0,
                "settleMs holds state 1 across early swaps");
            Thread.sleep(95L);
            // First swap after settleMs clears settlePending; 2 full warmup swaps remain.
            BenchProbeAgent.Hook.onGlfw(0L);
            check(BenchProbeAgent.Hook.state == 1, "warmup swap 1 still pending after settleMs");
            BenchProbeAgent.Hook.onGlfw(0L);
            check(BenchProbeAgent.Hook.state == 1, "warmup swap 2 still pending after settleMs");
            BenchProbeAgent.Hook.onGlfw(0L);
            check(BenchProbeAgent.Hook.state == 2 && BenchProbeAgent.Hook.count == 0,
                "enters measuring state 2 after settleMs + 2 warmup swaps");
            BenchProbeAgent.Hook.onGlfw(0L);
            BenchProbeAgent.Hook.onGlfw(0L);
            check(!Files.exists(out), "must not finish before 3rd measured swap");
            BenchProbeAgent.Hook.onGlfw(0L);
            check(Files.isRegularFile(out), "writes trial.json after settleMs + warmup + frames");
            String json = Files.readString(out, StandardCharsets.UTF_8);
            check(json.contains("\"settle_ms\":80"), "trial.json emits settle_ms=80: " + json);
            check(json.contains("\"warmup_frames\":2"), "trial.json emits warmup_frames=2: " + json);
            check(json.contains("\"measured_frames\":3"), "trial.json emits measured_frames=3: " + json);
            Matcher jm = Pattern.compile("\"world_join_ms\":([0-9]+\\.[0-9]{2})").matcher(json);
            check(jm.find(), "world_join_ms present in settleMs trial.json: " + json);
            double joinMs = Double.parseDouble(jm.group(1));
            check(joinMs < 60.0, "world_join_ms must exclude settleMs (got " + joinMs + ")");

            // 2. warmup=0 with settleMs=50 transitions directly from settleMs to measuring.
            clearProbeProps();
            BenchProbeAgent.Hook.setMc(null, null);
            Path out0 = tmp.resolve("settle-nowarm.json");
            System.setProperty("bench.probe.world", "");
            System.setProperty("bench.probe.settleMs", "50");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.out", out0.toString());
            System.setProperty("bench.probe.quit", "false");
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.onGlfw(0L);
            for (int i = 0; i < 5; i++) BenchProbeAgent.Hook.onGlfw(0L);
            check(BenchProbeAgent.Hook.state == 1 && BenchProbeAgent.Hook.count == 0,
                "warmup=0 still waits in state 1 during settleMs");
            Thread.sleep(65L);
            BenchProbeAgent.Hook.onGlfw(0L);
            check(BenchProbeAgent.Hook.state == 2, "warmup=0 enters state 2 right when settleMs ends");
            BenchProbeAgent.Hook.onGlfw(0L);
            BenchProbeAgent.Hook.onGlfw(0L);
            check(Files.isRegularFile(out0), "warmup=0 trial.json written after settleMs");
            String j0 = Files.readString(out0, StandardCharsets.UTF_8);
            check(j0.contains("\"settle_ms\":50"), "trial.json emits settle_ms=50: " + j0);

            // 3. Property parsing clamps negative, invalid, and oversized settleMs values.
            java.lang.reflect.Field fSettleMs = BenchProbeAgent.Hook.class.getDeclaredField("settleMsCfg");
            fSettleMs.setAccessible(true);
            clearProbeProps();
            BenchProbeAgent.Hook.init();
            check(fSettleMs.getLong(null) == 0L, "unset settleMs defaults to 0");
            System.setProperty("bench.probe.settleMs", "-25");
            BenchProbeAgent.Hook.init();
            check(fSettleMs.getLong(null) == 0L, "negative settleMs clamps to 0");
            System.setProperty("bench.probe.settleMs", "notanumber");
            BenchProbeAgent.Hook.init();
            check(fSettleMs.getLong(null) == 0L, "non-numeric settleMs defaults to 0");
            System.setProperty("bench.probe.settleMs", "9999999");
            BenchProbeAgent.Hook.init();
            check(fSettleMs.getLong(null) == 600_000L, "oversized settleMs clamps to 600000");
        } finally {
            BenchProbeAgent.Hook.setMc(null, null);
            clearProbeProps();
        }
    }

    private static void testHeadlessGlfwCreateWindowTransform(Path tmp) throws Throwable {
        String prevHl = System.getProperty("marrow.headless");
        String prevProbeHl = System.getProperty("marrow.probe.headless");
        try {
            Path srcDir = tmp.resolve("probe-hl-src/org/lwjgl/glfw");
            Path clsDir = tmp.resolve("probe-hl-cls");
            Files.createDirectories(srcDir);
            Files.createDirectories(clsDir);
            Path src = srcDir.resolve("GLFW.java");
            Files.writeString(src, "package org.lwjgl.glfw;\n"
                + "import java.nio.ByteBuffer;\n"
                + "import java.util.*;\n"
                + "public final class GLFW {\n"
                + "  public static final List<Integer> keys = new ArrayList<>();\n"
                + "  public static final List<Integer> vals = new ArrayList<>();\n"
                + "  public static void glfwWindowHint(int k, int v) { keys.add(k); vals.add(v); }\n"
                + "  public static long glfwCreateWindow(int w, int h, CharSequence t, long m, long s) { return 101L; }\n"
                + "  public static long glfwCreateWindow(int w, int h, ByteBuffer t, long m, long s) { return 202L; }\n"
                + "  public static void glfwSwapBuffers(long w) {}\n"
                + "}\n", StandardCharsets.UTF_8);
            JavaCompiler jc = ToolProvider.getSystemJavaCompiler();
            check(jc != null, "javac available for BenchProbe headless GLFW test");
            check(jc.run(null, null, null, "--release", "8", "-Xlint:-options", "-d", clsDir.toString(), src.toString()) == 0,
                "compile synthetic probe GLFW stub");
            byte[] orig = Files.readAllBytes(clsDir.resolve("org/lwjgl/glfw/GLFW.class"));

            if (!"1".equals(System.getenv("MARROW_HEADLESS"))) {
                System.clearProperty("marrow.headless");
                System.clearProperty("marrow.probe.headless");
                byte[] nonHl = BenchProbeAgent.transformClass("org/lwjgl/glfw/GLFW", orig);
                check(nonHl != null, "non-headless transform still patches glfwSwapBuffers");
                ClassModel nm = ClassFile.of().parse(nonHl);
                boolean hasCs = nm.methods().stream().anyMatch(m -> "$$probe$glfwCreateWindow$cs".equals(m.methodName().stringValue()));
                check(!hasCs, "non-headless transform leaves glfwCreateWindow untouched");
            }

            System.setProperty("marrow.headless", "true");
            byte[] hl = BenchProbeAgent.transformClass("org/lwjgl/glfw/GLFW", orig);
            check(hl != null, "headless transformClass patches GLFW");
            var errs = ClassFile.of().verify(hl);
            check(errs.isEmpty(), "headless synthetic GLFW verifies: " + errs);
            ClassModel hm = ClassFile.of().parse(hl);
            check(hm.methods().stream().anyMatch(m -> "$$probe$glfwCreateWindow$cs".equals(m.methodName().stringValue())),
                "headless GLFW wraps CharSequence overload");
            check(hm.methods().stream().anyMatch(m -> "$$probe$glfwCreateWindow$bb".equals(m.methodName().stringValue())),
                "headless GLFW wraps ByteBuffer overload");
            check(hm.methods().stream().anyMatch(m -> "$$probe$glfwSwapBuffers".equals(m.methodName().stringValue())),
                "headless GLFW preserves glfwSwapBuffers hook");
            check(BenchProbeAgent.transformClass("org/lwjgl/glfw/GLFW", hl) == null,
                "headless GLFW transform is idempotent");

            // Load and invoke the two wrapped glfwCreateWindow overloads.
            ClassLoader cl = new ClassLoader(BenchProbeSelfTest.class.getClassLoader()) {
                @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                    if ("org.lwjgl.glfw.GLFW".equals(name)) return defineClass(name, hl, 0, hl.length);
                    throw new ClassNotFoundException(name);
                }
            };
            Class<?> g = cl.loadClass("org.lwjgl.glfw.GLFW");
            long r1 = (Long) g.getMethod("glfwCreateWindow", int.class, int.class, CharSequence.class, long.class, long.class)
                .invoke(null, 640, 480, "t", 0L, 0L);
            check(r1 == 101L, "headless probe CharSequence overload returns 101");
            List<?> ks = (List<?>) g.getField("keys").get(null);
            List<?> vs = (List<?>) g.getField("vals").get(null);
            check(ks.equals(List.of(0x20004, 0x20001, 0x2000C, 0x20006)), "headless probe sets all 4 hint keys: " + ks);
            check(vs.equals(List.of(0, 0, 0, 0)), "headless probe sets all 4 hint values to 0: " + vs);
            ks.clear();
            vs.clear();
            long r2 = (Long) g.getMethod("glfwCreateWindow", int.class, int.class, ByteBuffer.class, long.class, long.class)
                .invoke(null, 640, 480, null, 0L, 0L);
            check(r2 == 202L, "headless probe ByteBuffer overload returns 202");
            check(ks.size() == 4 && vs.equals(List.of(0, 0, 0, 0)), "headless probe ByteBuffer overload sets all 4 hints");

            // Real lwjgl-glfw-3.3.3.jar check if present in PrismLauncher.
            Path libs = prismRoot().resolve("libraries");
            Path glfw333 = libs.resolve("org/lwjgl/lwjgl-glfw/3.3.3/lwjgl-glfw-3.3.3.jar");
            Path lwjgl333 = resolveCompanionJar(libs, "org/lwjgl/lwjgl/3.3.3/lwjgl-3.3.3.jar");
            if (Files.isRegularFile(glfw333) && lwjgl333 != null) {
                try (var ucl = new java.net.URLClassLoader(
                        new java.net.URL[] { glfw333.toUri().toURL(), lwjgl333.toUri().toURL() },
                        BenchProbeSelfTest.class.getClassLoader());
                     JarFile jf = new JarFile(glfw333.toFile())) {
                    ClassHierarchyResolver chr = ClassHierarchyResolver.ofResourceParsing(ucl)
                        .orElse(ClassHierarchyResolver.defaultResolver())
                        .orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(java.lang.constant.ConstantDescs.CD_Object));
                    ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr));
                    byte[] raw = jf.getInputStream(jf.getJarEntry("org/lwjgl/glfw/GLFW.class")).readAllBytes();
                    byte[] patched = BenchProbeAgent.transformClass("org/lwjgl/glfw/GLFW", raw);
                    check(patched != null, "headless probe transforms real GLFW 3.3.3");
                    var realErrs = cf.verify(patched);
                    check(realErrs.isEmpty(), "headless probe real GLFW 3.3.3 verifies: " + realErrs);
                    System.out.println("[BenchProbeSelfTest] OK headless GLFW 3.3.3 verified ("
                        + raw.length + " -> " + patched.length + " B)");
                }
            }
        } finally {
            if (prevHl == null) System.clearProperty("marrow.headless"); else System.setProperty("marrow.headless", prevHl);
            if (prevProbeHl == null) System.clearProperty("marrow.probe.headless"); else System.setProperty("marrow.probe.headless", prevProbeHl);
        }
    }

    private static String javaBinPath() {
        return Paths.get(System.getProperty("java.home"), "bin",
            System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win") ? "java.exe" : "java").toString();
    }

    private static Path compileSources25(Path srcRoot, Path clsDir, Map<String, String> relToCode) throws Exception {
        Files.createDirectories(clsDir);
        List<String> files = new ArrayList<>();
        for (Map.Entry<String, String> e : relToCode.entrySet()) {
            Path p = srcRoot.resolve(e.getKey());
            Files.createDirectories(p.getParent());
            Files.writeString(p, e.getValue(), StandardCharsets.UTF_8);
            files.add(p.toString());
        }
        JavaCompiler jc = ToolProvider.getSystemJavaCompiler();
        check(jc != null, "System JavaCompiler available");
        List<String> args = new ArrayList<>(List.of("--release", "25", "-d", clsDir.toString()));
        args.addAll(files);
        int rc = jc.run(null, null, null, args.toArray(new String[0]));
        check(rc == 0, "compiled synthetic Java 25 sources into " + clsDir);
        return clsDir;
    }

    private static Set<String> classPoolRefs(byte[] bytes) {
        Set<String> out = new HashSet<>();
        ClassModel cm = ClassFile.of().parse(bytes);
        for (PoolEntry pe : cm.constantPool()) {
            if (pe instanceof ClassEntry ce) out.add(ce.asInternalName());
        }
        return out;
    }

    private static void assertOnlyJavaClassRefsAdded(byte[] orig, byte[] patched, String label, Set<String> extraAllowed) {
        Set<String> before = classPoolRefs(orig);
        Set<String> after = classPoolRefs(patched);
        for (String ref : after) {
            if (!before.contains(ref) && !ref.startsWith("java/") && !extraAllowed.contains(ref)) {
                check(false, label + " introduced non-java.* CONSTANT_Class: " + ref);
            }
            check(!ref.startsWith("com/marrow/"), label + " must not have com/marrow/* CONSTANT_Class: " + ref);
        }
    }

    private static Path findRealMc264Jar() {
        String env = System.getenv("MARROW_MC_JAR");
        if (env != null && !env.isBlank()) {
            Path p = Path.of(env);
            if (Files.isRegularFile(p)) return p;
        }
        String tmpDir = System.getProperty("java.io.tmpdir");
        if (tmpDir != null && !tmpDir.isBlank()) {
            Path p = Path.of(tmpDir, "opencode", "mc-26.4.1", "client.jar");
            if (Files.isRegularFile(p)) return p;
        }
        Path prism = prismRoot().resolve("libraries/com/mojang/minecraft/26.4.1/minecraft-26.4.1-client.jar");
        if (Files.isRegularFile(prism)) return prism;
        return null;
    }

    private static void testRenderpearlAndSdlHeadlessTransform(Path jarPath, Path offscreenJar, Path tmp) throws Exception {
        String prevHl = System.getProperty("marrow.headless");
        String prevProbeHl = System.getProperty("marrow.probe.headless");
        try {
            // 1. Compile synthetic SDLVideo (parent/app loader) and FrontendGpuSurface + RenderSystem (isolated game loader).
            Path gameCls = compileSources25(tmp.resolve("rp-game-src"), tmp.resolve("rp-game-cls"), Map.of(
                "com/mojang/renderpearl/api/commands/CommandEncoder.java", """
                    package com.mojang.renderpearl.api.commands;
                    public interface CommandEncoder {}
                    """,
                "com/mojang/renderpearl/api/textures/GpuTextureView.java", """
                    package com.mojang.renderpearl.api.textures;
                    public interface GpuTextureView {}
                    """,
                "com/mojang/renderpearl/frontend/FrontendGpuSurface.java", """
                    package com.mojang.renderpearl.frontend;
                    import com.mojang.renderpearl.api.commands.CommandEncoder;
                    import com.mojang.renderpearl.api.textures.GpuTextureView;
                    import java.util.Optional;
                    public class FrontendGpuSurface {
                        public record Config(int width, int height) {}
                        public int presents, blits;
                        public int w = 1280, h = 720;
                        public Runnable onInnerPresent;
                        public Optional<Config> currentConfiguration() { return Optional.of(new Config(w, h)); }
                        public void blitFromTexture(CommandEncoder enc, GpuTextureView view) { blits++; }
                        public void present() {
                            presents++;
                            if (onInnerPresent != null) onInnerPresent.run();
                        }
                    }
                    """,
                "com/mojang/blaze3d/systems/RenderSystem.java", """
                    package com.mojang.blaze3d.systems;
                    public final class RenderSystem {
                        public record Info(String name, String vendorName, String backendName, String driverInfo) {}
                        public static final class Dev {
                            public Info getDeviceInfo() { return new Info("Apple M4", "Apple", "Metal", "3.2"); }
                        }
                        public static Dev tryGetDevice() { return new Dev(); }
                    }
                    """,
                "org/lwjgl/sdl/SDLVideo.java", """
                    package org.lwjgl.sdl;
                    public final class SDLVideo {
                        public static int swaps;
                        public static boolean SDL_GL_SwapWindow(long win) { swaps++; return (win & 1L) != 0L; }
                    }
                    """
            ));
            // App loader also carries an uninitialized RenderSystem (tryGetDevice() == null) and SDLVideo,
            // plus a Knot-like isolating ClassLoader that rejects ALL non-java.* parent classes.
            Path appCls = compileSources25(tmp.resolve("rp-app-src"), tmp.resolve("rp-app-cls"), Map.of(
                "org/lwjgl/sdl/SDLVideo.java", """
                    package org.lwjgl.sdl;
                    import java.nio.ByteBuffer;
                    public final class SDLVideo {
                        public static long lastFlags;
                        public static int showCalls;
                        public static boolean SDL_GL_SwapWindow(long win) { return true; }
                        public static long SDL_CreateWindow(CharSequence title, int w, int h, long flags) { lastFlags = flags; return 303L; }
                        public static long SDL_CreateWindow(ByteBuffer title, int w, int h, long flags) { lastFlags = flags; return 404L; }
                        public static boolean SDL_ShowWindow(long win) { showCalls++; return false; }
                    }
                    """,
                "com/mojang/blaze3d/systems/RenderSystem.java", """
                    package com.mojang.blaze3d.systems;
                    public final class RenderSystem {
                        public static Object tryGetDevice() { return null; }
                    }
                    """,
                "IsoRpMain.java", """
                    import java.lang.reflect.*;
                    import java.nio.file.*;
                    public final class IsoRpMain {
                        static final class IsolatingLoader extends ClassLoader {
                            private final Path root;
                            IsolatingLoader(Path root) { super(null); this.root = root; }
                            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                                synchronized (getClassLoadingLock(name)) {
                                    Class<?> c = findLoadedClass(name);
                                    if (c == null) {
                                        if (name.startsWith("java.")) {
                                            c = ClassLoader.getPlatformClassLoader().loadClass(name);
                                        } else {
                                            Path f = root.resolve(name.replace('.', '/') + ".class");
                                            if (!Files.isRegularFile(f)) {
                                                throw new ClassNotFoundException("isolated: " + name);
                                            }
                                            try {
                                                byte[] b = Files.readAllBytes(f);
                                                c = defineClass(name, b, 0, b.length);
                                            } catch (Exception e) {
                                                throw new ClassNotFoundException(name, e);
                                            }
                                        }
                                    }
                                    if (resolve) resolveClass(c);
                                    return c;
                                }
                            }
                        }
                        public static void main(String[] args) throws Exception {
                            IsolatingLoader iso = new IsolatingLoader(Path.of(args[0]));
                            // Prove isolation rejects BenchProbeAgent$Hook when requested through iso.
                            try {
                                iso.loadClass("com.marrow.probe.BenchProbeAgent$Hook");
                                throw new AssertionError("IsolatingLoader should reject Hook");
                            } catch (ClassNotFoundException expected) {}
                            Class<?> surfCls = iso.loadClass("com.mojang.renderpearl.frontend.FrontendGpuSurface");
                            Class<?> encCls = iso.loadClass("com.mojang.renderpearl.api.commands.CommandEncoder");
                            Class<?> viewCls = iso.loadClass("com.mojang.renderpearl.api.textures.GpuTextureView");
                            Object surf = surfCls.getDeclaredConstructor().newInstance();
                            // Also load SDLVideo directly inside the isolating loader (matches Fabric Knot OpenGL)
                            // and verify SDL_GL_SwapWindow runs without NoClassDefFoundError and preserves return values.
                            Class<?> isoSdl = iso.loadClass("org.lwjgl.sdl.SDLVideo");
                            Method mIsoSwap = isoSdl.getMethod("SDL_GL_SwapWindow", long.class);
                            if (!Boolean.TRUE.equals(mIsoSwap.invoke(null, 89L))) throw new AssertionError("iso swap odd");
                            if (!Boolean.FALSE.equals(mIsoSwap.invoke(null, 88L))) throw new AssertionError("iso swap even");
                            // Load SDLVideo AFTER FrontendGpuSurface (overwrites swapCl with AppClassLoader)
                            // and invoke SDL_GL_SwapWindow inside present() (simulating OpenGL GlSurface.present).
                            Runnable innerSwap = () -> {
                                try {
                                    if (!Boolean.TRUE.equals(mIsoSwap.invoke(null, 77L))) throw new AssertionError("iso inner");
                                } catch (ReflectiveOperationException e) { throw new RuntimeException(e); }
                                org.lwjgl.sdl.SDLVideo.SDL_GL_SwapWindow(77L);
                            };
                            surfCls.getField("onInnerPresent").set(surf, innerSwap);
                            Object view = Proxy.newProxyInstance(iso, new Class<?>[] { viewCls }, (p, m, a) -> null);
                            Method mBlit = surfCls.getMethod("blitFromTexture", encCls, viewCls);
                            Method mPresent = surfCls.getMethod("present");
                            for (int i = 0; i < 6; i++) {
                                mBlit.invoke(surf, null, view);
                                mPresent.invoke(surf);
                            }
                            int presents = (Integer) surfCls.getField("presents").get(surf);
                            int blits = (Integer) surfCls.getField("blits").get(surf);
                            if (presents != 6 || blits != 6) throw new AssertionError("counts=" + presents + "/" + blits);
                            Class<?> bootHook = Class.forName("com.marrow.probe.BenchProbeAgent$Hook", false, null);
                            Field fPin = bootHook.getDeclaredField("pinnedStrings");
                            fPin.setAccessible(true);
                            String[] pin = (String[]) fPin.get(null);
                            if (pin == null || pin.length <= 100) {
                                throw new AssertionError("bootstrap Hook.pinnedStrings missing: " + (pin == null ? "null" : pin.length));
                            }
                            System.out.println("ISO_RP_OK pinned=" + pin.length);
                        }
                    }
                    """
            ));

            byte[] sdlOrig = Files.readAllBytes(appCls.resolve("org/lwjgl/sdl/SDLVideo.class"));
            byte[] surfOrig = Files.readAllBytes(gameCls.resolve("com/mojang/renderpearl/frontend/FrontendGpuSurface.class"));

            // 2. Headless SDL3 transform verifies, is idempotent, applies SDL_WINDOW_HEADLESS_SET/CLEAR masks, and suppresses SDL_ShowWindow.
            System.setProperty("marrow.headless", "true");
            byte[] sdlHl = BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLVideo", sdlOrig);
            check(sdlHl != null, "headless transformClass patches SDLVideo");
            var sdlErrs = ClassFile.of().verify(sdlHl);
            check(sdlErrs.isEmpty(), "headless synthetic SDLVideo verifies: " + sdlErrs);
            check(BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLVideo", sdlHl) == null, "headless SDLVideo transform is idempotent");
            assertOnlyJavaClassRefsAdded(sdlOrig, sdlHl, "synthetic SDLVideo (BenchProbe headless)", Set.of());
            System.setProperty("marrow.headless", "false");
            byte[] sdlNonHl = BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLVideo", sdlOrig);
            check(sdlNonHl != null && ClassFile.of().verify(sdlNonHl).isEmpty(), "non-headless synthetic SDLVideo verifies");
            assertOnlyJavaClassRefsAdded(sdlOrig, sdlNonHl, "synthetic SDLVideo (BenchProbe non-headless)", Set.of());
            System.setProperty("marrow.headless", "true");

            // 3. FrontendGpuSurface present() + blitFromTexture() transform verifies, is idempotent, and adds only java.* ClassEntries.
            byte[] surfPatched = BenchProbeAgent.transformClass("com/mojang/renderpearl/frontend/FrontendGpuSurface", surfOrig);
            check(surfPatched != null, "transformClass patches FrontendGpuSurface");
            try (var ucl = new java.net.URLClassLoader(new java.net.URL[] { gameCls.toUri().toURL() }, null)) {
                ClassHierarchyResolver chr = ClassHierarchyResolver.ofResourceParsing(ucl)
                    .orElse(ClassHierarchyResolver.defaultResolver());
                var surfErrs = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr)).verify(surfPatched);
                check(surfErrs.isEmpty(), "synthetic FrontendGpuSurface verifies: " + surfErrs);
            }
            check(BenchProbeAgent.transformClass("com/mojang/renderpearl/frontend/FrontendGpuSurface", surfPatched) == null,
                "FrontendGpuSurface transform is idempotent");
            assertOnlyJavaClassRefsAdded(surfOrig, surfPatched, "synthetic FrontendGpuSurface (BenchProbe)", Set.of());

            ClassLoader sdlCl = new ClassLoader(BenchProbeSelfTest.class.getClassLoader()) {
                @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                    if ("org.lwjgl.sdl.SDLVideo".equals(name)) return defineClass(name, sdlHl, 0, sdlHl.length);
                    throw new ClassNotFoundException(name);
                }
            };
            Class<?> sdl = sdlCl.loadClass("org.lwjgl.sdl.SDLVideo");
            long w1 = (Long) sdl.getMethod("SDL_CreateWindow", CharSequence.class, int.class, int.class, long.class)
                .invoke(null, "mc", 1280, 720, 0x10000000L | 0x20L | 0x1L);
            check(w1 == 303L, "SDL_CreateWindow CharSequence returns 303");
            check(((Long) sdl.getField("lastFlags").get(null)).longValue() == (0x10000000L | BenchProbeAgent.SDL_WINDOW_HEADLESS_SET_MASK),
                "SDL_CreateWindow sets HIDDEN|BORDERLESS|NOT_FOCUSABLE and clears RESIZABLE|FULLSCREEN");
            long w2 = (Long) sdl.getMethod("SDL_CreateWindow", ByteBuffer.class, int.class, int.class, long.class)
                .invoke(null, null, 1280, 720, 2L | BenchProbeAgent.SDL_WINDOW_HEADLESS_CLEAR_MASK);
            check(w2 == 404L, "SDL_CreateWindow ByteBuffer returns 404");
            check(((Long) sdl.getField("lastFlags").get(null)).longValue() == (2L | BenchProbeAgent.SDL_WINDOW_HEADLESS_SET_MASK),
                "SDL_CreateWindow ByteBuffer sets HIDDEN|BORDERLESS|NOT_FOCUSABLE and clears intrusive flags");
            boolean shown = (Boolean) sdl.getMethod("SDL_ShowWindow", long.class).invoke(null, 303L);
            check(shown, "headless SDL_ShowWindow returns true");
            check(((Integer) sdl.getField("showCalls").get(null)).intValue() == 0, "headless SDL_ShowWindow does not invoke original");

            // 4. End-to-end live -javaagent test inside an isolating ClassLoader (simulating KnotClassLoader)
            //    with nested SDL_GL_SwapWindow and an uninitialized AppClassLoader RenderSystem.
            Path outJson = tmp.resolve("rp-iso-trial.json");
            Process proc = new ProcessBuilder(javaBinPath(), "--enable-native-access=ALL-UNNAMED",
                "-javaagent:" + jarPath,
                "-Dbench.probe.warmup=1", "-Dbench.probe.frames=3",
                "-Dbench.probe.durationMs=0", "-Dbench.probe.settleMs=0",
                "-Dbench.probe.waitChunks=false", "-Dbench.probe.waitWorld=false",
                "-Dbench.probe.width=1280", "-Dbench.probe.height=720",
                "-Dbench.probe.out=" + outJson, "-Dbench.probe.quit=false",
                "-cp", appCls.toString(), "IsoRpMain", gameCls.toString())
                .redirectErrorStream(true).start();
            String log = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int prc = proc.waitFor();
            check(prc == 0 && log.contains("ISO_RP_OK"), "isolating-loader Renderpearl subprocess OK (rc=" + prc + "): " + log);
            check(Files.isRegularFile(outJson), "isolating-loader Renderpearl wrote trial.json: " + log);
            String json = Files.readString(outJson, StandardCharsets.UTF_8);
            check(json.contains("\"gl_width\":1280") && json.contains("\"gl_height\":720"), "Renderpearl viewport read from currentConfiguration(): " + json);
            check(json.contains("\"gl_vendor\":\"Apple\"") && json.contains("\"gl_renderer\":\"Apple M4\"") && json.contains("\"gl_version\":\"Metal 3.2\""),
                "Renderpearl DeviceInfo captured from isolating loader (skipping null AppClassLoader dev): " + json);
            check(json.contains("\"present_hook_kind\":4"), "nested SDL swap still latches present_hook_kind=4: " + json);
            check(json.contains("\"measured_frames\":3"), "isolating-loader recorded 3 frames: " + json);
            check(Pattern.compile("\"first_frame_ms\":[0-9]+\\.[0-9]{2}").matcher(json).find(), "first_frame_ms emitted: " + json);
            check(Pattern.compile("\"sampling_start_ms\":[0-9]+\\.[0-9]{2}").matcher(json).find(), "sampling_start_ms emitted: " + json);

            // 5. Real Minecraft 26.4.1 client.jar FrontendGpuSurface.class verification when available
            //    (BenchProbe alone, OffscreenSurface alone, and BOTH agent orders).
            Path mcJar = findRealMc264Jar();
            if (mcJar != null) {
                try (var ucl = new java.net.URLClassLoader(
                        new java.net.URL[] { mcJar.toUri().toURL() },
                        BenchProbeSelfTest.class.getClassLoader());
                     JarFile jf = new JarFile(mcJar.toFile())) {
                    var entry = jf.getJarEntry("com/mojang/renderpearl/frontend/FrontendGpuSurface.class");
                    check(entry != null, "client.jar contains FrontendGpuSurface.class");
                    byte[] raw = jf.getInputStream(entry).readAllBytes();
                    ClassHierarchyResolver chr = ClassHierarchyResolver.ofResourceParsing(ucl)
                        .orElse(ClassHierarchyResolver.defaultResolver())
                        .orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(java.lang.constant.ConstantDescs.CD_Object));
                    ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr));
                    String target = "com/mojang/renderpearl/frontend/FrontendGpuSurface";
                    Set<String> backendRef = Set.of("com/mojang/renderpearl/backend/api/GpuSurfaceBackend");

                    byte[] bpOnly = BenchProbeAgent.transformClass(target, raw);
                    check(bpOnly != null, "BenchProbe transforms real 26.4.1 FrontendGpuSurface.class");
                    check(cf.verify(bpOnly).isEmpty(), "real FrontendGpuSurface (BenchProbe) verifies: " + cf.verify(bpOnly));
                    assertOnlyJavaClassRefsAdded(raw, bpOnly, "real FrontendGpuSurface (BenchProbe)", Set.of());

                    if (Files.isRegularFile(offscreenJar)) {
                        byte[] offOnly = OffscreenSurfaceAgent.transformClass(target, raw, ucl);
                        check(offOnly != null, "OffscreenSurface transforms real 26.4.1 FrontendGpuSurface.class");
                        check(cf.verify(offOnly).isEmpty(), "real FrontendGpuSurface (Offscreen) verifies: " + cf.verify(offOnly));
                        check(OffscreenSurfaceAgent.transformClass(target, offOnly, ucl) == null, "OffscreenSurface transform is idempotent");
                        assertOnlyJavaClassRefsAdded(raw, offOnly, "real FrontendGpuSurface (Offscreen)", backendRef);

                        byte[] bpThenOff = OffscreenSurfaceAgent.transformClass(target, bpOnly, ucl);
                        check(bpThenOff != null && cf.verify(bpThenOff).isEmpty(),
                            "real FrontendGpuSurface (BenchProbe->Offscreen) verifies");
                        assertOnlyJavaClassRefsAdded(raw, bpThenOff, "real FrontendGpuSurface (BP->Off)", backendRef);

                        byte[] offThenBp = BenchProbeAgent.transformClass(target, offOnly);
                        check(offThenBp != null && cf.verify(offThenBp).isEmpty(),
                            "real FrontendGpuSurface (Offscreen->BenchProbe) verifies");
                        assertOnlyJavaClassRefsAdded(raw, offThenBp, "real FrontendGpuSurface (Off->BP)", backendRef);

                        System.out.println("[BenchProbeSelfTest] OK real 26.4.1 FrontendGpuSurface verified (raw="
                            + raw.length + " bp=" + bpOnly.length + " off=" + offOnly.length
                            + " bp+off=" + bpThenOff.length + " off+bp=" + offThenBp.length + " B)");
                    } else {
                        System.out.println("[BenchProbeSelfTest] OK real 26.4.1 FrontendGpuSurface verified ("
                            + raw.length + " -> " + bpOnly.length + " B)");
                    }
                }
            }
            // 6. Real Minecraft 26.4.1 SDLVideo.class verification from MARROW_MC264_CP when available.
            verifyRealSdlVideoFromMc264Cp();
        } finally {
            if (prevHl == null) System.clearProperty("marrow.headless"); else System.setProperty("marrow.headless", prevHl);
            if (prevProbeHl == null) System.clearProperty("marrow.probe.headless"); else System.setProperty("marrow.probe.headless", prevProbeHl);
        }
    }

    private static void verifyRealSdlVideoFromMc264Cp() throws Exception {
        String cp = System.getenv("MARROW_MC264_CP");
        if (cp == null || cp.isBlank()) return;
        Path sdlJar = null;
        Path coreJar = null;
        for (String part : cp.split(Pattern.quote(File.pathSeparator))) {
            String trimmed = part.trim();
            if (trimmed.isEmpty() || !trimmed.endsWith(".jar")) continue;
            Path p = Path.of(trimmed);
            String fn = p.getFileName().toString();
            if (fn.contains("natives") || !Files.isRegularFile(p)) continue;
            if (fn.startsWith("lwjgl-sdl-")) sdlJar = p;
            else if (fn.matches("lwjgl-[0-9].*\\.jar")) coreJar = p;
        }
        if (sdlJar == null || coreJar == null) return;
        try (var ucl = new java.net.URLClassLoader(
                new java.net.URL[] { sdlJar.toUri().toURL(), coreJar.toUri().toURL() },
                BenchProbeSelfTest.class.getClassLoader());
             JarFile jf = new JarFile(sdlJar.toFile())) {
            JarEntry je = jf.getJarEntry("org/lwjgl/sdl/SDLVideo.class");
            check(je != null, sdlJar.getFileName() + " contains SDLVideo.class");
            byte[] raw = jf.getInputStream(je).readAllBytes();
            ClassHierarchyResolver chr = ClassHierarchyResolver.ofResourceParsing(ucl)
                .orElse(ClassHierarchyResolver.defaultResolver())
                .orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(java.lang.constant.ConstantDescs.CD_Object));
            ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr));

            System.setProperty("marrow.headless", "false");
            byte[] nonHl = BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLVideo", raw);
            check(nonHl != null, "BenchProbe transforms real 26.4.1 SDLVideo.class (non-headless)");
            var nonHlErrs = cf.verify(nonHl);
            check(nonHlErrs.isEmpty(), "real SDLVideo (non-headless) verifies: " + nonHlErrs);
            check(BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLVideo", nonHl) == null,
                "real SDLVideo (non-headless) transform is idempotent");
            assertOnlyJavaClassRefsAdded(raw, nonHl, "real SDLVideo (non-headless)", Set.of());

            System.setProperty("marrow.headless", "true");
            byte[] hl = BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLVideo", raw);
            check(hl != null, "BenchProbe transforms real 26.4.1 SDLVideo.class (headless)");
            var hlErrs = cf.verify(hl);
            check(hlErrs.isEmpty(), "real SDLVideo (headless) verifies: " + hlErrs);
            check(BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLVideo", hl) == null,
                "real SDLVideo (headless) transform is idempotent");
            assertOnlyJavaClassRefsAdded(raw, hl, "real SDLVideo (headless)", Set.of());

            System.out.println("[BenchProbeSelfTest] OK real 26.4.1 SDLVideo verified ("
                + sdlJar.getFileName() + ": raw=" + raw.length + " nonHl=" + nonHl.length + " hl=" + hl.length + " B)");
        }
    }

    public static final class FakeSurface {
        public record Cfg(int width, int height) {}
        public final int w, h;
        public FakeSurface(int w, int h) { this.w = w; this.h = h; }
        public Optional<Cfg> currentConfiguration() { return Optional.of(new Cfg(w, h)); }
    }

    private static void testKind4LatchAndSdlSuppression(Path tmp) throws Exception {
        clearProbeProps();
        try {
            // 1. With renderpearlSeen=true, onSdl firing before onRenderpearl must NOT double-increment
            //    delay/boot, must NOT latch kind=2, and must finish cleanly on exact frame with kind=4.
            Path out = tmp.resolve("kind4-latch.json");
            System.setProperty("bench.probe.delayFrames", "3");
            System.setProperty("bench.probe.warmup", "2");
            System.setProperty("bench.probe.frames", "4");
            System.setProperty("bench.probe.out", out.toString());
            System.setProperty("bench.probe.quit", "false");
            BenchProbeAgent.Hook.setMc(null, null);
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.markRenderpearlSeen();
            FakeSurface surf = new FakeSurface(640, 360);
            // Expected total frames: (3 delay + 1 ready) + 2 warmup + 4 measured = 10 frames.
            for (int i = 0; i < 9; i++) {
                BenchProbeAgent.Hook.onSdl(123L);
                BenchProbeAgent.Hook.onRenderpearl(surf);
                check(!Files.exists(out), "must not double-count onSdl at frame " + i);
            }
            BenchProbeAgent.Hook.onSdl(123L);
            check(!Files.exists(out), "onSdl alone must not trigger final frame");
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(Files.isRegularFile(out), "kind=4 trial finished on exact 10th Renderpearl frame");
            check(BenchProbeAgent.Hook.state == 5, "kind=4 state == 5, got " + BenchProbeAgent.Hook.state);
            String j = Files.readString(out, StandardCharsets.UTF_8);
            check(j.contains("\"present_hook_kind\":4"), "present_hook_kind=4: " + j);
            check(j.contains("\"gl_width\":640") && j.contains("\"gl_height\":360"), "viewport from FakeSurface: " + j);

            // 2. Without markRenderpearlSeen (reset by init()), onSdl still latches kind=2 normally.
            Path outSdl = tmp.resolve("kind2-sdl.json");
            System.setProperty("bench.probe.delayFrames", "0");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "2");
            System.setProperty("bench.probe.out", outSdl.toString());
            BenchProbeAgent.Hook.init();
            for (int i = 0; i < 3; i++) BenchProbeAgent.Hook.onSdl(0L);
            String js = Files.readString(outSdl, StandardCharsets.UTF_8);
            check(js.contains("\"present_hook_kind\":2"), "onSdl latches kind=2 when Renderpearl absent: " + js);
        } finally {
            clearProbeProps();
        }
    }

    private static void testRenderpearlVerifyPngFormatsAndLoaderOrder(Path tmp) throws Exception {
        clearProbeProps();
        Path rpCls = compileSources25(tmp.resolve("vpng-rp-src"), tmp.resolve("vpng-rp-cls"), Map.of(
            "com/mojang/renderpearl/api/GpuFormat.java", """
                package com.mojang.renderpearl.api;
                public enum GpuFormat { RGBA8_UNORM, BGRA8_UNORM, RGBA16_FLOAT, RG11B10_FLOAT }
                """,
            "com/mojang/renderpearl/api/textures/GpuTexture.java", """
                package com.mojang.renderpearl.api.textures;
                import com.mojang.renderpearl.api.GpuFormat;
                public interface GpuTexture {
                    int getWidth(int mip);
                    int getHeight(int mip);
                    GpuFormat getFormat();
                }
                """,
            "com/mojang/renderpearl/api/textures/GpuTextureView.java", """
                package com.mojang.renderpearl.api.textures;
                public interface GpuTextureView { GpuTexture texture(); }
                """,
            "com/mojang/renderpearl/api/buffers/GpuBufferSlice.java", """
                package com.mojang.renderpearl.api.buffers;
                import java.nio.ByteBuffer;
                public interface GpuBufferSlice {
                    interface MappedView extends AutoCloseable {
                        ByteBuffer data();
                        @Override void close();
                    }
                }
                """,
            "com/mojang/renderpearl/api/buffers/GpuBuffer.java", """
                package com.mojang.renderpearl.api.buffers;
                public interface GpuBuffer extends AutoCloseable {
                    GpuBufferSlice.MappedView map(boolean r, boolean w);
                    @Override void close();
                }
                """,
            "com/mojang/renderpearl/api/commands/GpuFence.java", """
                package com.mojang.renderpearl.api.commands;
                public interface GpuFence extends AutoCloseable {
                    boolean awaitCompletion(long timeoutNs);
                    @Override void close();
                }
                """,
            "com/mojang/renderpearl/api/commands/CommandEncoder.java", """
                package com.mojang.renderpearl.api.commands;
                import com.mojang.renderpearl.api.buffers.GpuBuffer;
                import com.mojang.renderpearl.api.textures.GpuTexture;
                public interface CommandEncoder {
                    void copyTextureToBuffer(GpuTexture tex, GpuBuffer buf, long off, int mip);
                    GpuFence createFence();
                    void submit();
                }
                """,
            "com/mojang/renderpearl/api/device/GpuDevice.java", """
                package com.mojang.renderpearl.api.device;
                import com.mojang.renderpearl.api.buffers.GpuBuffer;
                import com.mojang.renderpearl.api.commands.CommandEncoder;
                import java.util.function.Supplier;
                public interface GpuDevice {
                    GpuBuffer createBuffer(Supplier<String> label, int usage, long size);
                    CommandEncoder createCommandEncoder();
                }
                """,
            "com/mojang/blaze3d/systems/RenderSystem.java", """
                package com.mojang.blaze3d.systems;
                import com.mojang.renderpearl.api.GpuFormat;
                import com.mojang.renderpearl.api.buffers.*;
                import com.mojang.renderpearl.api.commands.*;
                import com.mojang.renderpearl.api.device.GpuDevice;
                import com.mojang.renderpearl.api.textures.*;
                import java.nio.ByteBuffer;
                import java.util.function.Supplier;
                public final class RenderSystem {
                    public static byte[] nextPixels = new byte[] { 10, 20, 30, 40 };
                    public static int bufferCreates;
                    public static GpuTextureView makeView(String fmtName) {
                        GpuFormat fmt = GpuFormat.valueOf(fmtName);
                        GpuTexture tex = new GpuTexture() {
                            public int getWidth(int mip) { return 1; }
                            public int getHeight(int mip) { return 1; }
                            public GpuFormat getFormat() { return fmt; }
                        };
                        return () -> tex;
                    }
                    public static GpuDevice tryGetDevice() {
                        return new GpuDevice() {
                            public GpuBuffer createBuffer(Supplier<String> label, int usage, long size) {
                                bufferCreates++;
                                ByteBuffer bb = ByteBuffer.allocate((int) size);
                                bb.put(nextPixels, 0, Math.min(nextPixels.length, (int) size));
                                bb.rewind();
                                return new GpuBuffer() {
                                    public GpuBufferSlice.MappedView map(boolean r, boolean w) {
                                        return new GpuBufferSlice.MappedView() {
                                            public ByteBuffer data() { return bb; }
                                            public void close() {}
                                        };
                                    }
                                    public void close() {}
                                };
                            }
                            public CommandEncoder createCommandEncoder() {
                                return new CommandEncoder() {
                                    public void copyTextureToBuffer(GpuTexture t, GpuBuffer b, long o, int m) {}
                                    public GpuFence createFence() {
                                        return new GpuFence() {
                                            public boolean awaitCompletion(long ns) { return true; }
                                            public void close() {}
                                        };
                                    }
                                    public void submit() {}
                                };
                            }
                        };
                    }
                }
                """
        ));
        Path decoyCls = compileSources25(tmp.resolve("vpng-decoy-src"), tmp.resolve("vpng-decoy-cls"), Map.of(
            "com/mojang/blaze3d/systems/RenderSystem.java",
            "package com.mojang.blaze3d.systems; public final class RenderSystem { public static Object tryGetDevice() { return null; } }"
        ));
        try (var rpCl = new java.net.URLClassLoader(new java.net.URL[] { rpCls.toUri().toURL() }, null);
             var decoyCl = new java.net.URLClassLoader(new java.net.URL[] { decoyCls.toUri().toURL() }, null)) {
            Class<?> rs = rpCl.loadClass("com.mojang.blaze3d.systems.RenderSystem");
            Method makeView = rs.getMethod("makeView", String.class);
            FakeSurface surf = new FakeSurface(1, 1);

            // 1. RGBA8_UNORM with decoy swapCl (null device) -> uses view's classloader, preserves R=10,G=20,B=30,A=255.
            Path pRgba = tmp.resolve("rp-rgba.png"), jRgba = tmp.resolve("rp-rgba.json");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "1");
            System.setProperty("bench.probe.quit", "false");
            System.setProperty("bench.probe.out", jRgba.toString());
            System.setProperty("bench.probe.verifyPng", pRgba.toString());
            BenchProbeAgent.Hook.init();
            setSwapLoaderRaw(decoyCl);
            BenchProbeAgent.Hook.onRenderpearlBlit(makeView.invoke(null, "RGBA8_UNORM"));
            BenchProbeAgent.Hook.onRenderpearl(surf);
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(Files.isRegularFile(pRgba), "RGBA8_UNORM verifyPng written despite decoy swapCl");
            byte[] dRgba = parseAndVerifyPng(Files.readAllBytes(pRgba), 1, 1);
            check((dRgba[0] & 0xFF) == 10 && (dRgba[1] & 0xFF) == 20 && (dRgba[2] & 0xFF) == 30 && (dRgba[3] & 0xFF) == 255,
                "RGBA8_UNORM pixels preserved: " + Arrays.toString(dRgba));

            // 2. BGRA8_UNORM -> swaps R and B (30, 20, 10, 255).
            Path pBgra = tmp.resolve("rp-bgra.png"), jBgra = tmp.resolve("rp-bgra.json");
            System.setProperty("bench.probe.out", jBgra.toString());
            System.setProperty("bench.probe.verifyPng", pBgra.toString());
            BenchProbeAgent.Hook.init();
            setSwapLoaderRaw(decoyCl);
            BenchProbeAgent.Hook.onRenderpearlBlit(makeView.invoke(null, "BGRA8_UNORM"));
            BenchProbeAgent.Hook.onRenderpearl(surf);
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(Files.isRegularFile(pBgra), "BGRA8_UNORM verifyPng written");
            byte[] dBgra = parseAndVerifyPng(Files.readAllBytes(pBgra), 1, 1);
            check((dBgra[0] & 0xFF) == 30 && (dBgra[1] & 0xFF) == 20 && (dBgra[2] & 0xFF) == 10 && (dBgra[3] & 0xFF) == 255,
                "BGRA8_UNORM swaps R/B: " + Arrays.toString(dBgra));

            // 3. RGBA16_FLOAT -> converted to clamped opaque RGBA8 (0.0, 0.5, 1.0, 0.25 -> 0, 128, 255, 255).
            rs.getField("nextPixels").set(null, new byte[] { 0x00, 0x00, 0x00, 0x38, 0x00, 0x3C, 0x00, 0x34 });
            Path pF16 = tmp.resolve("rp-f16.png"), jF16 = tmp.resolve("rp-f16.json");
            System.setProperty("bench.probe.out", jF16.toString());
            System.setProperty("bench.probe.verifyPng", pF16.toString());
            BenchProbeAgent.Hook.init();
            setSwapLoaderRaw(decoyCl);
            BenchProbeAgent.Hook.onRenderpearlBlit(makeView.invoke(null, "RGBA16_FLOAT"));
            BenchProbeAgent.Hook.onRenderpearl(surf);
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(Files.isRegularFile(pF16), "RGBA16_FLOAT verifyPng written");
            byte[] dF16 = parseAndVerifyPng(Files.readAllBytes(pF16), 1, 1);
            check((dF16[0] & 0xFF) == 0 && (dF16[1] & 0xFF) == 128 && (dF16[2] & 0xFF) == 255 && (dF16[3] & 0xFF) == 255,
                "RGBA16_FLOAT converted cleanly: " + Arrays.toString(dF16));
            rs.getField("nextPixels").set(null, new byte[] { 10, 20, 30, 40 });

            // 3b. RG11B10_FLOAT -> rejected cleanly before allocating readback buffer.
            int beforeCreates = (Integer) rs.getField("bufferCreates").get(null);
            Path pUnsup = tmp.resolve("rp-unsup.png"), jUnsup = tmp.resolve("rp-unsup.json");
            System.setProperty("bench.probe.out", jUnsup.toString());
            System.setProperty("bench.probe.verifyPng", pUnsup.toString());
            BenchProbeAgent.Hook.init();
            setSwapLoaderRaw(decoyCl);
            Object vUnsup = makeView.invoke(null, "RG11B10_FLOAT");
            String err = captureStderr(() -> {
                BenchProbeAgent.Hook.onRenderpearlBlit(vUnsup);
                BenchProbeAgent.Hook.onRenderpearl(surf);
                BenchProbeAgent.Hook.onRenderpearl(surf);
            });
            check(!Files.exists(pUnsup), "RG11B10_FLOAT verifyPng skipped");
            check(err.contains("RG11B10_FLOAT") && err.contains("unsupported"), "clear log for unsupported format: " + err);
            check(((Integer) rs.getField("bufferCreates").get(null)).intValue() == beforeCreates, "no readback buffer created for RG11B10_FLOAT");
            check(Files.readString(jUnsup).contains("\"verify_png_written\":false"), "verify_png_written=false for RG11B10_FLOAT");

            // 4. Defense-in-depth: even if kind != 4, lastBlitView != null routes captureVerifyPng to Renderpearl.
            Path pDef = tmp.resolve("rp-def.png");
            System.setProperty("bench.probe.verifyPng", pDef.toString());
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.onRenderpearlBlit(makeView.invoke(null, "RGBA8_UNORM"));
            var fKind = BenchProbeAgent.Hook.class.getDeclaredField("kind"); fKind.setAccessible(true); fKind.setInt(null, 2);
            var fW = BenchProbeAgent.Hook.class.getDeclaredField("glW"); fW.setAccessible(true); fW.setInt(null, 1);
            var fH = BenchProbeAgent.Hook.class.getDeclaredField("glH"); fH.setAccessible(true); fH.setInt(null, 1);
            var mCap = BenchProbeAgent.Hook.class.getDeclaredMethod("captureVerifyPng"); mCap.setAccessible(true);
            mCap.invoke(null);
            check(Files.isRegularFile(pDef), "captureVerifyPng uses Renderpearl when lastBlitView != null even if kind=2");
        } finally {
            setSwapLoaderRaw(null);
            clearProbeProps();
        }
    }

    public static final class FakeChunkSource {
        public volatile int loaded;
        public int getLoadedChunksCount() { return loaded; }
    }
    public static final class FakeChunkLevel {
        public final FakeChunkSource cs = new FakeChunkSource();
        public FakeChunkSource getChunkSource() { return cs; }
    }
    public static final class FakeLevelRenderer {
        public volatile boolean allRendered;
        public volatile int rendered = 42;
        public boolean hasRenderedAllSections() { return allRendered; }
        public int countRenderedSections() { return rendered; }
    }
    public static final class FakeLevelRenderer264 {
        public volatile boolean allRendered = true;
        public boolean hasRenderedAllSections() { return allRendered; }
    }
    public static final class FakeLevelExtractor264 {
        public volatile int rendered = 123;
        public int countRenderedSections() { return rendered; }
    }
    public static final class FakeMcChunks {
        public static FakeMcChunks INST;
        public FakeChunkLevel level = new FakeChunkLevel();
        public Object screen, overlay;
        public Object levelRenderer = new FakeLevelRenderer();
        public Object levelExtractor;
        public static FakeMcChunks getInstance() { return INST; }
    }

    private static void testWaitChunksAndRequireSettled(Path jarPath, Path tmp) throws Exception {
        clearProbeProps();
        try {
            // 1. parseMinChunks
            check(BenchProbeAgent.Hook.parseMinChunks(null, 12) == 0, "minChunks null -> 0");
            check(BenchProbeAgent.Hook.parseMinChunks("  ", 12) == 0, "minChunks blank -> 0");
            check(BenchProbeAgent.Hook.parseMinChunks("0", 12) == 0, "minChunks 0 -> 0");
            check(BenchProbeAgent.Hook.parseMinChunks("100", 12) == 100, "minChunks 100 -> 100");
            check(BenchProbeAgent.Hook.parseMinChunks("auto", 6) == 157, "minChunks auto rd=6 -> 157");
            check(BenchProbeAgent.Hook.parseMinChunks("auto", 8) == 257, "minChunks auto rd=8 -> 257");
            check(BenchProbeAgent.Hook.parseMinChunks("auto", 12) == 533, "minChunks auto rd=12 -> 533");
            check(BenchProbeAgent.Hook.parseMinChunks("auto", 16) == 921, "minChunks auto rd=16 -> 921");
            check(BenchProbeAgent.Hook.parseMinChunks("auto", 20) == 1405, "minChunks auto rd=20 -> 1405");
            check(BenchProbeAgent.Hook.parseMinChunks("auto", 24) == 1981, "minChunks auto rd=24 -> 1981");
            check(BenchProbeAgent.Hook.parseMinChunks("AUTO", 64) == 3461, "minChunks auto rd=64 capped at 32 -> 3461");
            captureStderr(() -> {
                check(BenchProbeAgent.Hook.parseMinChunks("auto", -1) == 0, "minChunks auto no rd -> 0");
                check(BenchProbeAgent.Hook.parseMinChunks("-5", 12) == 0, "minChunks -5 -> 0");
                check(BenchProbeAgent.Hook.parseMinChunks("abc", 12) == 0, "minChunks abc -> 0");
            });

            // 2. waitChunks=true happy path: respects hasRenderedAllSections, terrainPending, minChunks,
            //    and resets the 1.5 s quiet window when loaded_chunks changes.
            FakeMcChunks mc = new FakeMcChunks();
            FakeLevelRenderer lr = (FakeLevelRenderer) mc.levelRenderer;
            lr.allRendered = false;
            lr.rendered = 77;
            mc.level.cs.loaded = 10;
            FakeMcChunks.INST = mc;
            FakeSurface surf = new FakeSurface(320, 240);
            Path outOk = tmp.resolve("wc-ok.json");
            System.setProperty("bench.probe.world", "w");
            System.setProperty("bench.probe.settle", "1");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "1");
            System.setProperty("bench.probe.waitChunks", "true");
            System.setProperty("bench.probe.requireChunksSettled", "true");
            System.setProperty("bench.probe.minChunks", "20");
            System.setProperty("bench.probe.waitChunksTimeoutMs", "10000");
            System.setProperty("bench.probe.out", outOk.toString());
            System.setProperty("bench.probe.quit", "false");
            System.setProperty("marrow.probe.terrainPending", "3");
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcChunks.class.getName(), FakeMcChunks.class.getClassLoader());
            BenchProbeAgent.Hook.onRenderpearl(surf); // enters state=1, begins chunk wait
            check(BenchProbeAgent.Hook.state == 1, "enters chunk wait state=1");

            // Flip hasRenderedAll=true while terrainPending=3 and loaded=10 (< 20).
            lr.allRendered = true;
            Thread.sleep(60L);
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(BenchProbeAgent.Hook.state == 1, "waits while terrainPending > 0");

            System.setProperty("marrow.probe.terrainPending", "0");
            Thread.sleep(60L);
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(BenchProbeAgent.Hook.state == 1, "waits while loaded_chunks < minChunks");

            // Reach minChunks=25, wait 700ms, then bump to 30 to force a quiet-window reset.
            mc.level.cs.loaded = 25;
            Thread.sleep(60L);
            BenchProbeAgent.Hook.onRenderpearl(surf);
            Thread.sleep(700L);
            mc.level.cs.loaded = 30;
            BenchProbeAgent.Hook.onRenderpearl(surf);
            // 950ms after bump (1650ms after first 25, < 1500ms after 30): must STILL be waiting!
            Thread.sleep(950L);
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(BenchProbeAgent.Hook.state == 1, "quiet window reset when loaded_chunks changed 25->30");

            // Wait remaining time past 1500ms after bump -> settles and starts sampling.
            long deadline = System.nanoTime() + 3_000_000_000L;
            while (BenchProbeAgent.Hook.state == 1 && System.nanoTime() < deadline) {
                Thread.sleep(60L);
                BenchProbeAgent.Hook.onRenderpearl(surf);
            }
            check(BenchProbeAgent.Hook.state == 6, "settles into sampling state=6, got " + BenchProbeAgent.Hook.state);
            BenchProbeAgent.Hook.onRenderpearl(surf); // 1 measured frame -> finish
            check(Files.isRegularFile(outOk), "waitChunks happy path wrote JSON");
            String jOk = Files.readString(outOk, StandardCharsets.UTF_8);
            check(jOk.contains("\"chunks_settled\":true"), "chunks_settled=true: " + jOk);
            check(jOk.contains("\"loaded_chunks\":30"), "loaded_chunks=30: " + jOk);
            check(jOk.contains("\"rendered_sections\":77"), "rendered_sections=77: " + jOk);

            // 3. MC 26.4+ LevelExtractor.countRenderedSections() fallback when LevelRenderer lacks it.
            FakeMcChunks mc264 = new FakeMcChunks();
            mc264.levelRenderer = new FakeLevelRenderer264();
            mc264.levelExtractor = new FakeLevelExtractor264();
            mc264.level.cs.loaded = 55;
            FakeMcChunks.INST = mc264;
            Path out264 = tmp.resolve("wc-264.json");
            System.setProperty("bench.probe.waitChunks", "false");
            System.setProperty("bench.probe.out", out264.toString());
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcChunks.class.getName(), FakeMcChunks.class.getClassLoader());
            BenchProbeAgent.Hook.onRenderpearl(surf);
            BenchProbeAgent.Hook.onRenderpearl(surf);
            String j264 = Files.readString(out264, StandardCharsets.UTF_8);
            check(j264.contains("\"loaded_chunks\":55") && j264.contains("\"rendered_sections\":123"),
                "26.4+ LevelExtractor rendered_sections=123: " + j264);

            // 4. Timeout with requireChunksSettled=false proceeds with chunks_settled=false.
            FakeMcChunks.INST = mc;
            lr.allRendered = false;
            Path outTo = tmp.resolve("wc-timeout-ok.json");
            System.setProperty("bench.probe.waitChunks", "true");
            System.setProperty("bench.probe.requireChunksSettled", "false");
            System.setProperty("bench.probe.waitChunksTimeoutMs", "120");
            System.setProperty("bench.probe.out", outTo.toString());
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcChunks.class.getName(), FakeMcChunks.class.getClassLoader());
            captureStderr(() -> {
                BenchProbeAgent.Hook.onRenderpearl(surf);
                try { Thread.sleep(200L); } catch (InterruptedException ignored) {}
                BenchProbeAgent.Hook.onRenderpearl(surf);
                BenchProbeAgent.Hook.onRenderpearl(surf);
            });
            check(Files.isRegularFile(outTo) && Files.readString(outTo).contains("\"chunks_settled\":false"),
                "timeout with requireChunksSettled=false proceeds and writes chunks_settled=false");

            // 5. Timeout with requireChunksSettled=true rejects trial (state=-1, NO JSON).
            Path outRej = tmp.resolve("wc-timeout-rej.json");
            System.setProperty("bench.probe.requireChunksSettled", "true");
            System.setProperty("bench.probe.out", outRej.toString());
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcChunks.class.getName(), FakeMcChunks.class.getClassLoader());
            captureStderr(() -> {
                BenchProbeAgent.Hook.onRenderpearl(surf);
                try { Thread.sleep(200L); } catch (InterruptedException ignored) {}
                BenchProbeAgent.Hook.onRenderpearl(surf);
                BenchProbeAgent.Hook.onRenderpearl(surf);
            });
            check(BenchProbeAgent.Hook.state == -1, "timeout with requireChunksSettled=true sets state=-1");
            check(!Files.exists(outRej), "timeout with requireChunksSettled=true writes NO JSON");

            // 6. Unavailable hook with requireChunksSettled=true rejects trial (state=-1, NO JSON).
            mc.levelRenderer = new Object(); // lacks hasRenderedAllSections
            Path outUn = tmp.resolve("wc-unavail-rej.json");
            System.setProperty("bench.probe.out", outUn.toString());
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcChunks.class.getName(), FakeMcChunks.class.getClassLoader());
            captureStderr(() -> {
                BenchProbeAgent.Hook.onRenderpearl(surf);
                BenchProbeAgent.Hook.onRenderpearl(surf);
            });
            check(BenchProbeAgent.Hook.state == -1 && !Files.exists(outUn),
                "unavailable hook with requireChunksSettled=true rejects without JSON");

            // 7. Subprocess exit code != 0 on requireChunksSettled=true timeout.
            Path subCls = compileSources(tmp.resolve("sub-wc-src"), tmp.resolve("sub-wc-cls"), Map.of(
                "org/lwjgl/glfw/GLFW.java", """
                    package org.lwjgl.glfw;
                    public final class GLFW {
                        public static void glfwSwapBuffers(long w) {}
                        public static void glfwGetFramebufferSize(long w, int[] pw, int[] ph) { pw[0] = 640; ph[0] = 480; }
                    }
                    """,
                "net/minecraft/client/Minecraft.java", """
                    package net.minecraft.client;
                    public final class Minecraft {
                        public static final class LR { public boolean hasRenderedAllSections() { return false; } }
                        public static final Minecraft INST = new Minecraft();
                        public Object level = new Object();
                        public Object screen, overlay;
                        public LR levelRenderer = new LR();
                        public static Minecraft getInstance() { return INST; }
                    }
                    """,
                "SubWc.java", """
                    public final class SubWc {
                        public static void main(String[] args) throws Exception {
                            net.minecraft.client.Minecraft.getInstance();
                            for (int i = 0; i < 40; i++) {
                                org.lwjgl.glfw.GLFW.glfwSwapBuffers(1L);
                                Thread.sleep(20L);
                            }
                            System.exit(99);
                        }
                    }
                    """
            ));
            Path subOut = tmp.resolve("sub-wc.json");
            Process p = new ProcessBuilder(javaBinPath(), "--enable-native-access=ALL-UNNAMED",
                "-javaagent:" + jarPath,
                "-Dbench.probe.world=w", "-Dbench.probe.settle=1",
                "-Dbench.probe.waitChunks=true", "-Dbench.probe.requireChunksSettled=true",
                "-Dbench.probe.waitChunksTimeoutMs=100",
                "-Dbench.probe.warmup=0", "-Dbench.probe.frames=2",
                "-Dbench.probe.out=" + subOut, "-Dbench.probe.quit=true",
                "-cp", subCls.toString(), "SubWc")
                .redirectErrorStream(true).start();
            String subLog = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int subRc = p.waitFor();
            check(subRc == 1 && !Files.exists(subOut), "requireChunksSettled subprocess exits 1 without JSON (rc=" + subRc + "): " + subLog);
        } finally {
            FakeMcChunks.INST = null;
            BenchProbeAgent.Hook.setMc(null, null);
            clearProbeProps();
        }
    }

    public static final class FakeAbilities { public boolean mayfly, flying; }
    public static final class FakeConn {
        public int resets;
        public int aboveGroundTickCount = 50;
        public void resetPosition() { resets++; }
    }
    public static final class FakeSrvChunkCache {
        public int moves;
        public void move(FakeMotionPlayer sp) { moves++; }
    }
    public static final class FakeSrvLevel {
        public final FakeSrvChunkCache cs = new FakeSrvChunkCache();
        public FakeSrvChunkCache getChunkSource() { return cs; }
    }
    public static final class FakeMotionPlayer {
        public final UUID id = UUID.fromString("00000000-0000-0000-0000-000000000001");
        public final FakeAbilities abilities = new FakeAbilities();
        public final FakeConn connection = new FakeConn();
        public final FakeSrvLevel srvLevel = new FakeSrvLevel();
        public double x, y, z, xo, yo, zo, xOld, yOld, zOld, dx = 9, dy = 9, dz = 9;
        public float yRot, xRot, yRotO, xRotO, yHeadRot, yHeadRotO, yBodyRot, yBodyRotO;
        public boolean noPhysics, noGravity;
        public UUID getUUID() { return id; }
        public FakeAbilities getAbilities() { return abilities; }
        public FakeSrvLevel level() { return srvLevel; }
        public void setNoGravity(boolean v) { noGravity = v; }
        public void setYRot(float v) { yRot = v; }
        public void setXRot(float v) { xRot = v; }
        public void setYHeadRot(float v) { yHeadRot = v; }
        public void setYBodyRot(float v) { yBodyRot = v; }
        public void setDeltaMovement(double a, double b, double c) { dx = a; dy = b; dz = c; }
        public void absSnapTo(double x, double y, double z, float yaw, float pitch) {
            this.x = x; this.y = y; this.z = z; this.yRot = yaw % 360.0f; this.xRot = pitch;
        }
    }
    public static final class FakePlayerList {
        public final FakeMotionPlayer sp = new FakeMotionPlayer();
        public FakeMotionPlayer getPlayer(UUID u) { return sp.id.equals(u) ? sp : null; }
    }
    public static final class FakeServer implements java.util.concurrent.Executor {
        public final FakePlayerList pl = new FakePlayerList();
        public int executed;
        public FakePlayerList getPlayerList() { return pl; }
        @Override public void execute(Runnable r) { executed++; r.run(); }
    }
    public static final class FakeMcMotion {
        public static FakeMcMotion INST;
        public Object level = new Object(), screen, overlay;
        public FakeMotionPlayer player = new FakeMotionPlayer();
        public FakeServer server = new FakeServer();
        public static FakeMcMotion getInstance() { return INST; }
        public FakeServer getSingleplayerServer() { return server; }
    }

    private static void testCameraMotionParsingAndStep(Path tmp) throws Exception {
        clearProbeProps();
        try {
            check(BenchProbeAgent.Hook.parsePanDegPerSec(null) == 0.0, "pan null -> 0");
            check(BenchProbeAgent.Hook.parsePanDegPerSec("36.5") == 36.5, "pan 36.5");
            check(BenchProbeAgent.Hook.parsePanDegPerSec("-90") == -90.0, "pan -90");
            check(BenchProbeAgent.Hook.parseFlyVel(null) == null, "flyVel null");
            check(BenchProbeAgent.Hook.parseFlyVel("0,0,0") == null, "flyVel zero -> null");
            check(Arrays.equals(BenchProbeAgent.Hook.parseFlyVel("16, 0, -8.5"), new double[] { 16.0, 0.0, -8.5 }), "flyVel valid");
            captureStderr(() -> {
                check(BenchProbeAgent.Hook.parsePanDegPerSec("NaN") == 0.0, "pan NaN -> 0");
                check(BenchProbeAgent.Hook.parsePanDegPerSec("10f") == 0.0, "pan 10f -> 0");
                check(BenchProbeAgent.Hook.parsePanDegPerSec("99999") == 0.0, "pan OOB -> 0");
                check(BenchProbeAgent.Hook.parseFlyVel("1,2") == null, "flyVel 2 parts -> null");
                check(BenchProbeAgent.Hook.parseFlyVel("1,Infinity,0") == null, "flyVel Inf -> null");
                check(BenchProbeAgent.Hook.parseFlyVel("1,0x1p0,0") == null, "flyVel hex -> null");
            });

            var fActive = BenchProbeAgent.Hook.class.getDeclaredField("motionActive"); fActive.setAccessible(true);
            var fStart = BenchProbeAgent.Hook.class.getDeclaredField("sampleStartNs"); fStart.setAccessible(true);
            var mStep = BenchProbeAgent.Hook.class.getDeclaredMethod("stepCameraMotion", long.class); mStep.setAccessible(true);
            FakeSurface surf = new FakeSurface(320, 240);

            // 1. Default static & freezeCamera=true keep motionActive == false (zero per-frame overhead).
            FakeMcMotion mc = new FakeMcMotion();
            FakeMcMotion.INST = mc;
            System.setProperty("bench.probe.world", "w");
            System.setProperty("bench.probe.settle", "1");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "5");
            System.setProperty("bench.probe.camera", "10,70,-20,45,-10");
            System.setProperty("bench.probe.freezeCamera", "true");
            System.setProperty("bench.probe.out", "");
            System.setProperty("bench.probe.quit", "false");
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcMotion.class.getName(), FakeMcMotion.class.getClassLoader());
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(!fActive.getBoolean(null), "freezeCamera=true static keeps motionActive=false");
            check(mc.player.x == 10.0 && mc.player.y == 70.0 && mc.player.z == -20.0 && mc.player.dx == 0.0, "freezeCamera snaps & zeroes delta");
            check(mc.player.abilities.flying && mc.player.noGravity && !mc.player.noPhysics, "freezeCamera enables flying/noGravity without noPhysics");
            check(mc.server.executed == 1 && mc.server.pl.sp.connection.resets == 1, "freezeCamera syncs ServerPlayer once");

            // 2. Deterministic wall-clock pan + flight (exact same pose at t = 2.5 s regardless of frame count).
            mc = new FakeMcMotion();
            FakeMcMotion.INST = mc;
            System.setProperty("bench.probe.freezeCamera", "false");
            System.setProperty("bench.probe.panDegPerSec", "36");
            System.setProperty("bench.probe.flyVel", "10,2,-4");
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcMotion.class.getName(), FakeMcMotion.class.getClassLoader());
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(fActive.getBoolean(null), "pan+fly enables motionActive=true");
            check(mc.player.abilities.flying && mc.player.noPhysics, "flyVel sets flying + noPhysics");
            long t0 = fStart.getLong(null);
            mStep.invoke(null, Long.valueOf(t0 + 2_500_000_000L));
            check(Math.abs(mc.player.x - 35.0) < 1e-6 && Math.abs(mc.player.y - 75.0) < 1e-6 && Math.abs(mc.player.z - (-30.0)) < 1e-6,
                "flyVel pos at 2.5s: " + mc.player.x + "," + mc.player.y + "," + mc.player.z);
            check(mc.player.xo == mc.player.x && mc.player.yo == mc.player.y && mc.player.zo == mc.player.z, "xo/yo/zo match pos");
            check(mc.player.dx == 0.0 && mc.player.dy == 0.0 && mc.player.dz == 0.0, "deltaMovement zeroed");
            check(Math.abs(mc.player.yRot - 135.0f) < 1e-4f && mc.player.yRotO == mc.player.yRot
                && mc.player.yHeadRot == mc.player.yRot && mc.player.yHeadRotO == mc.player.yRot,
                "pan yaw=135 with matching yRotO/yHeadRot: " + mc.player.yRot);
            check(Math.abs(mc.server.pl.sp.x - 35.0) < 1e-6 && mc.server.pl.sp.srvLevel.cs.moves >= 2
                && mc.server.pl.sp.connection.aboveGroundTickCount == 0,
                "ServerPlayer synced and ServerChunkCache.move called");
        } finally {
            FakeMcMotion.INST = null;
            BenchProbeAgent.Hook.setMc(null, null);
            clearProbeProps();
        }
    }

    private static void testOffscreenSurfaceAgent(Path probeJar, Path offscreenJar, Path tmp) throws Exception {
        check(Files.isRegularFile(offscreenJar), "offscreen-surface.jar exists: " + offscreenJar);
        try (JarFile jf = new JarFile(offscreenJar.toFile())) {
            var a = jf.getManifest().getMainAttributes();
            check("com.marrow.probe.OffscreenSurfaceAgent".equals(a.getValue("Premain-Class")), "offscreen Premain-Class set");
            Enumeration<JarEntry> en = jf.entries();
            int clsCount = 0;
            while (en.hasMoreElements()) {
                JarEntry je = en.nextElement();
                if (!je.getName().endsWith(".class")) continue;
                clsCount++;
                byte[] b = jf.getInputStream(je).readAllBytes();
                check(ClassFile.of().verify(b).isEmpty(), je.getName() + " verifies cleanly");
                for (String ref : classPoolRefs(b)) {
                    check(!ref.startsWith("com/mojang/"), je.getName() + " must not statically reference " + ref);
                }
            }
            check(clsCount >= 1, "offscreen-surface.jar has classes");
        }

        // parseInFlight validation (default 2, requires >= 1).
        check(OffscreenSurfaceAgent.DEFAULT_IN_FLIGHT == 2, "default inFlight == 2");
        check(OffscreenSurfaceAgent.parseInFlight(null) == 2, "parseInFlight(null) == 2");
        check(OffscreenSurfaceAgent.parseInFlight("") == 2, "parseInFlight('') == 2");
        check(OffscreenSurfaceAgent.parseInFlight("1") == 1 && OffscreenSurfaceAgent.parseInFlight("3") == 3, "parseInFlight 1/3");
        for (String bad : new String[] { "0", "-1", "abc" }) {
            boolean threw = false;
            try { OffscreenSurfaceAgent.parseInFlight(bad); } catch (IllegalArgumentException expected) { threw = true; }
            check(threw, "parseInFlight rejects " + bad);
        }

        // Compile synthetic Renderpearl backend (with package-private GpuFence impl, like VulkanCommandEncoder$1).
        Path gameCls = compileSources25(tmp.resolve("off-game-src"), tmp.resolve("off-game-cls"), Map.of(
            "com/mojang/renderpearl/api/device/SurfaceException.java", """
                package com.mojang.renderpearl.api.device;
                public class SurfaceException extends Exception {
                    public SurfaceException(String msg) { super(msg); }
                }
                """,
            "com/mojang/renderpearl/api/commands/GpuFence.java", """
                package com.mojang.renderpearl.api.commands;
                public interface GpuFence extends AutoCloseable {
                    boolean awaitCompletion(long timeoutNs);
                    @Override void close();
                }
                """,
            "com/mojang/renderpearl/api/commands/CommandEncoder.java", """
                package com.mojang.renderpearl.api.commands;
                public interface CommandEncoder {}
                """,
            "com/mojang/renderpearl/api/textures/GpuTextureView.java", """
                package com.mojang.renderpearl.api.textures;
                public interface GpuTextureView {}
                """,
            "com/mojang/renderpearl/backend/api/CommandEncoderBackend.java", """
                package com.mojang.renderpearl.backend.api;
                import com.mojang.renderpearl.api.commands.GpuFence;
                public interface CommandEncoderBackend {
                    void submit();
                    GpuFence createFence();
                }
                """,
            "com/mojang/renderpearl/backend/api/GpuSurfaceBackend.java", """
                package com.mojang.renderpearl.backend.api;
                import com.mojang.renderpearl.api.device.SurfaceException;
                import com.mojang.renderpearl.api.textures.GpuTextureView;
                public interface GpuSurfaceBackend extends AutoCloseable {
                    boolean isDXGI();
                    void configure(String cfg) throws SurfaceException;
                    boolean isSuboptimal();
                    void acquireNextTexture() throws SurfaceException;
                    void blitFromTexture(CommandEncoderBackend enc, GpuTextureView view);
                    void present();
                    @Override void close();
                }
                """,
            "com/mojang/renderpearl/frontend/FrontendGpuSurface.java", """
                package com.mojang.renderpearl.frontend;
                import com.mojang.renderpearl.api.commands.CommandEncoder;
                import com.mojang.renderpearl.api.device.SurfaceException;
                import com.mojang.renderpearl.api.textures.GpuTextureView;
                import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
                import com.mojang.renderpearl.backend.api.GpuSurfaceBackend;
                import java.util.Optional;
                public class FrontendGpuSurface {
                    public record Config(int width, int height) {}
                    private final GpuSurfaceBackend backend;
                    public FrontendGpuSurface(GpuSurfaceBackend backend) { this.backend = backend; }
                    public GpuSurfaceBackend backendForTest() { return backend; }
                    public Optional<Config> currentConfiguration() { return Optional.of(new Config(640, 360)); }
                    public void acquireNextTexture() throws SurfaceException { backend.acquireNextTexture(); }
                    public void blitFromTexture(CommandEncoder enc, GpuTextureView view) {
                        backend.blitFromTexture((CommandEncoderBackend) enc, view);
                    }
                    public void present() { backend.present(); }
                    public void close() { backend.close(); }
                }
                """,
            "fake/FakeBackend.java", """
                package fake;
                import com.mojang.renderpearl.api.commands.*;
                import com.mojang.renderpearl.api.device.SurfaceException;
                import com.mojang.renderpearl.api.textures.GpuTextureView;
                import com.mojang.renderpearl.backend.api.*;
                import java.util.*;
                public final class FakeBackend implements GpuSurfaceBackend {
                    public int acquires, blits, presents, closes;
                    public boolean failConfigure;
                    public boolean isDXGI() { return true; }
                    public void configure(String cfg) throws SurfaceException {
                        if (failConfigure) throw new SurfaceException("boom:" + cfg);
                    }
                    public boolean isSuboptimal() { return true; }
                    public void acquireNextTexture() { acquires++; }
                    public void blitFromTexture(CommandEncoderBackend enc, GpuTextureView view) { blits++; }
                    public void present() { presents++; }
                    public void close() { closes++; }
                }
                """,
            "fake/FakeEncoder.java", """
                package fake;
                import com.mojang.renderpearl.api.commands.*;
                import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
                import java.util.*;
                public final class FakeEncoder implements CommandEncoderBackend, CommandEncoder {
                    public int submitCalls, nextId;
                    public int failFenceId = -1;
                    public final List<Integer> awaited = new ArrayList<>();
                    public final List<Integer> closed = new ArrayList<>();
                    public void submit() { submitCalls++; }
                    public GpuFence createFence() {
                        final int id = ++nextId;
                        // Package-private anonymous class mirrors VulkanCommandEncoder$1.
                        return new GpuFence() {
                            public boolean awaitCompletion(long timeoutNs) {
                                awaited.add(id);
                                return id != failFenceId;
                            }
                            public void close() { closed.add(id); }
                        };
                    }
                }
                """
        ));

        // (a) & (b): direct unit tests for inFlight = 1, 2, 3, no submit(), timeout, close drain, SurfaceException unwrap.
        try (var ucl = new java.net.URLClassLoader(new java.net.URL[] { gameCls.toUri().toURL() }, null)) {
            Class<?> cBe = ucl.loadClass("fake.FakeBackend");
            Class<?> cEnc = ucl.loadClass("fake.FakeEncoder");
            Class<?> cIface = ucl.loadClass("com.mojang.renderpearl.backend.api.GpuSurfaceBackend");
            Class<?> cEncIface = ucl.loadClass("com.mojang.renderpearl.backend.api.CommandEncoderBackend");
            Class<?> cViewIface = ucl.loadClass("com.mojang.renderpearl.api.textures.GpuTextureView");
            Class<?> cSurfEx = ucl.loadClass("com.mojang.renderpearl.api.device.SurfaceException");
            Method mAcq = cIface.getMethod("acquireNextTexture");
            Method mBlit = cIface.getMethod("blitFromTexture", cEncIface, cViewIface);
            Method mPres = cIface.getMethod("present");
            Method mClose = cIface.getMethod("close");
            Method mSub = cIface.getMethod("isSuboptimal");
            Method mDxgi = cIface.getMethod("isDXGI");
            Method mCfg = cIface.getMethod("configure", String.class);

            for (int inFlight : new int[] { 1, 2, 3 }) {
                Object inner = cBe.getDeclaredConstructor().newInstance();
                Object enc = cEnc.getDeclaredConstructor().newInstance();
                PrintStream origOut = System.out;
                ByteArrayOutputStream cap = new ByteArrayOutputStream();
                Object wrapped;
                System.setOut(new PrintStream(cap, true, StandardCharsets.UTF_8));
                try {
                    wrapped = OffscreenSurfaceAgent.wrap(inner, inFlight);
                } finally {
                    System.setOut(origOut);
                }
                check(cap.toString(StandardCharsets.UTF_8).contains("[OffscreenSurface] wrapped fake.FakeBackend inFlight=" + inFlight),
                    "logs wrap line for inFlight=" + inFlight);
                check(OffscreenSurfaceAgent.wrap(wrapped, inFlight) == wrapped, "wrap is idempotent");
                check(Boolean.FALSE.equals(mSub.invoke(wrapped)), "isSuboptimal -> false");
                check(Boolean.TRUE.equals(mDxgi.invoke(wrapped)), "isDXGI delegates -> true");

                @SuppressWarnings("unchecked")
                List<Integer> awaited = (List<Integer>) cEnc.getField("awaited").get(enc);
                @SuppressWarnings("unchecked")
                List<Integer> closed = (List<Integer>) cEnc.getField("closed").get(enc);
                List<Integer> expected = new ArrayList<>();
                for (int k = 1; k <= 5; k++) {
                    mAcq.invoke(wrapped);
                    mBlit.invoke(wrapped, enc, null);
                    mPres.invoke(wrapped);
                    int waitId = k - inFlight + 1;
                    if (waitId >= 1) expected.add(waitId);
                    check(awaited.equals(expected), "inFlight=" + inFlight + " frame " + k + " awaited=" + awaited + " exp=" + expected);
                    check(closed.equals(expected), "inFlight=" + inFlight + " frame " + k + " closed=" + closed + " exp=" + expected);
                }
                check(((Integer) cEnc.getField("submitCalls").get(enc)).intValue() == 0, "blitFromTexture MUST NOT call enc.submit()");
                check(((Integer) cBe.getField("acquires").get(inner)).intValue() == 0, "acquireNextTexture is no-op");
                check(((Integer) cBe.getField("blits").get(inner)).intValue() == 0, "inner.blitFromTexture skipped");
                check(((Integer) cBe.getField("presents").get(inner)).intValue() == 0, "inner.present skipped");

                // Add one unpresented pending fence (id=6), then close() -> drains remaining + pending + inner.close().
                mBlit.invoke(wrapped, enc, null);
                mClose.invoke(wrapped);
                check(awaited.equals(List.of(1, 2, 3, 4, 5, 6)) && closed.equals(List.of(1, 2, 3, 4, 5, 6)),
                    "close() drains all fences for inFlight=" + inFlight + ": " + awaited);
                check(((Integer) cBe.getField("closes").get(inner)).intValue() == 1, "close() calls inner.close()");
            }

            // Timeout throws IllegalStateException and still closes the timed-out fence.
            Object innerT = cBe.getDeclaredConstructor().newInstance();
            Object encT = cEnc.getDeclaredConstructor().newInstance();
            cEnc.getField("failFenceId").setInt(encT, 1);
            Object wrapT = OffscreenSurfaceAgent.wrap(innerT, 2);
            mBlit.invoke(wrapT, encT, null);
            mPres.invoke(wrapT); // f1 queued, no wait yet
            mBlit.invoke(wrapT, encT, null);
            Throwable timeoutCause = null;
            try { mPres.invoke(wrapT); } catch (java.lang.reflect.InvocationTargetException ite) { timeoutCause = ite.getCause(); }
            check(timeoutCause instanceof IllegalStateException && timeoutCause.getMessage().contains("OFFSCREEN_FENCE_NOT_SIGNALED"),
                "present() throws IllegalStateException on fence timeout, got " + timeoutCause);
            check(cEnc.getField("closed").get(encT).equals(List.of(1)), "timed-out fence is still closed");

            // Checked SurfaceException is unwrapped directly (not InvocationTargetException/UndeclaredThrowableException).
            cBe.getField("failConfigure").setBoolean(innerT, true);
            Throwable cfgCause = null;
            try { mCfg.invoke(wrapT, "1080p"); } catch (java.lang.reflect.InvocationTargetException ite) { cfgCause = ite.getCause(); }
            check(cSurfEx.isInstance(cfgCause) && "boom:1080p".equals(cfgCause.getMessage()),
                "SurfaceException unwrapped cleanly, got " + cfgCause);
        }

        // (c): Live -javaagent:offscreen-surface.jar + -javaagent:bench-probe.jar inside an isolating ClassLoader.
        Path appCls = compileSources25(tmp.resolve("off-app-src"), tmp.resolve("off-app-cls"), Map.of(
            "IsoOffMain.java", """
                import java.lang.reflect.*;
                import java.nio.file.*;
                import java.util.*;
                public final class IsoOffMain {
                    static final class IsolatingLoader extends ClassLoader {
                        private final Path root;
                        IsolatingLoader(Path root) { super(null); this.root = root; }
                        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                            synchronized (getClassLoadingLock(name)) {
                                Class<?> c = findLoadedClass(name);
                                if (c == null) {
                                    if (name.startsWith("java.")) {
                                        c = ClassLoader.getPlatformClassLoader().loadClass(name);
                                    } else {
                                        Path f = root.resolve(name.replace('.', '/') + ".class");
                                        if (!Files.isRegularFile(f)) throw new ClassNotFoundException("isolated: " + name);
                                        try {
                                            byte[] b = Files.readAllBytes(f);
                                            c = defineClass(name, b, 0, b.length);
                                        } catch (Exception e) {
                                            throw new ClassNotFoundException(name, e);
                                        }
                                    }
                                }
                                if (resolve) resolveClass(c);
                                return c;
                            }
                        }
                    }
                    public static void main(String[] args) throws Exception {
                        IsolatingLoader iso = new IsolatingLoader(Path.of(args[0]));
                        try {
                            iso.loadClass("com.marrow.probe.OffscreenSurfaceAgent");
                            throw new AssertionError("IsolatingLoader should reject OffscreenSurfaceAgent");
                        } catch (ClassNotFoundException expected) {}
                        Class<?> cBe = iso.loadClass("fake.FakeBackend");
                        Class<?> cEnc = iso.loadClass("fake.FakeEncoder");
                        Class<?> cBeIface = iso.loadClass("com.mojang.renderpearl.backend.api.GpuSurfaceBackend");
                        Class<?> cEncIface = iso.loadClass("com.mojang.renderpearl.api.commands.CommandEncoder");
                        Class<?> cViewIface = iso.loadClass("com.mojang.renderpearl.api.textures.GpuTextureView");
                        Class<?> cSurf = iso.loadClass("com.mojang.renderpearl.frontend.FrontendGpuSurface");
                        Object inner = cBe.getDeclaredConstructor().newInstance();
                        Object enc = cEnc.getDeclaredConstructor().newInstance();
                        Object surf = cSurf.getConstructor(cBeIface).newInstance(inner);
                        Object stored = cSurf.getMethod("backendForTest").invoke(surf);
                        if (stored == inner || !Proxy.isProxyClass(stored.getClass())) {
                            throw new AssertionError("backend was not wrapped by OffscreenSurfaceAgent");
                        }
                        Method mAcq = cSurf.getMethod("acquireNextTexture");
                        Method mBlit = cSurf.getMethod("blitFromTexture", cEncIface, cViewIface);
                        Method mPres = cSurf.getMethod("present");
                        for (int i = 0; i < 4; i++) {
                            mAcq.invoke(surf);
                            mBlit.invoke(surf, enc, null);
                            mPres.invoke(surf);
                        }
                        if (((Integer) cEnc.getField("submitCalls").get(enc)).intValue() != 0) {
                            throw new AssertionError("duplicate submit() called!");
                        }
                        // Default inFlight=2: after 4 frames, fences 1, 2, 3 awaited.
                        if (!cEnc.getField("awaited").get(enc).equals(List.of(1, 2, 3))) {
                            throw new AssertionError("unexpected awaited: " + cEnc.getField("awaited").get(enc));
                        }
                        cSurf.getMethod("close").invoke(surf);
                        if (!cEnc.getField("awaited").get(enc).equals(List.of(1, 2, 3, 4))) {
                            throw new AssertionError("close did not drain: " + cEnc.getField("awaited").get(enc));
                        }
                        System.out.println("ISO_OFF_OK");
                    }
                }
                """
        ));
        Path offOut = tmp.resolve("iso-off-trial.json");
        Process p = new ProcessBuilder(javaBinPath(), "--enable-native-access=ALL-UNNAMED",
            "-javaagent:" + probeJar, "-javaagent:" + offscreenJar,
            "-Dbench.probe.warmup=0", "-Dbench.probe.frames=2",
            "-Dbench.probe.out=" + offOut, "-Dbench.probe.quit=false",
            "-cp", appCls.toString(), "IsoOffMain", gameCls.toString())
            .redirectErrorStream(true).start();
        String log = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int rc = p.waitFor();
        check(rc == 0 && log.contains("ISO_OFF_OK") && log.contains("[OffscreenSurface] wrapped fake.FakeBackend inFlight=2"),
            "isolating-loader OffscreenSurface+BenchProbe subprocess OK (rc=" + rc + "): " + log);
        check(Files.isRegularFile(offOut) && Files.readString(offOut).contains("\"present_hook_kind\":4"),
            "combined OffscreenSurface+BenchProbe wrote kind=4 trial.json: " + log);
    }

    private static void testV2Sdl3MetricsFlightAndFormats(Path tmp) throws Exception {
        String prevHl = System.getProperty("marrow.headless");
        String prevStrict = System.getProperty("bench.probe.strictSize");
        String prevWarmMs = System.getProperty("bench.probe.warmupMs");
        String prevT0 = System.getProperty("bench.probe.recordT0");
        String prevWeather = System.getProperty("bench.probe.weather");
        String prevCmds = System.getProperty("bench.probe.cmds");
        String prevFlight = System.getProperty("bench.probe.flight");
        String prevSwap = System.getProperty("bench.probe.irisSwap");
        try {
            // 1. Parsers and flight interpolation (including shortest-angle yaw wrap across +/-180).
            check("clear".equals(BenchProbeAgent.Hook.parseWeather(" CLEAR ")), "parseWeather clear");
            check("rain".equals(BenchProbeAgent.Hook.parseWeather("rain")), "parseWeather rain");
            check("thunder".equals(BenchProbeAgent.Hook.parseWeather("Thunder")), "parseWeather thunder");
            check(BenchProbeAgent.Hook.parseWeather("snow") == null, "parseWeather rejects invalid");
            check(BenchProbeAgent.Hook.parseWeather("") == null, "parseWeather empty is null");

            String[] cmds = BenchProbeAgent.Hook.parseCmds(" gamerule advance_time false ; ; /time set 6000 ; ");
            check(cmds != null && cmds.length == 2 && "gamerule advance_time false".equals(cmds[0]) && "/time set 6000".equals(cmds[1]),
                "parseCmds trims and drops empty segments");
            check(BenchProbeAgent.Hook.parseCmds(" ; ; ") == null, "parseCmds blank is null");

            check(BenchProbeAgent.Hook.parseFlight("0,64,0,0,0") == null, "parseFlight rejects single waypoint");
            check(BenchProbeAgent.Hook.parseFlight("0,64,0,0,0;bad") == null, "parseFlight rejects bad waypoint");
            double[][] f2 = BenchProbeAgent.Hook.parseFlight("0,64,0,170,-10;32,80,16,-170,10");
            check(f2 != null && f2.length == 2, "parseFlight 2 waypoints");
            double[] pose = new double[5];
            BenchProbeAgent.Hook.interpolateFlight(f2, 0.5, pose);
            check(Math.abs(pose[0] - 16.0) < 1e-6 && Math.abs(pose[1] - 72.0) < 1e-6 && Math.abs(pose[2] - 8.0) < 1e-6,
                "linear flight midpoint xyz: " + Arrays.toString(pose));
            check(Math.abs(Math.abs(pose[3]) - 180.0) < 1e-6, "shortest-angle yaw 170->-170 crosses 180, got " + pose[3]);
            check(Math.abs(pose[4]) < 1e-6, "linear flight midpoint pitch");

            double[][] f3 = BenchProbeAgent.Hook.parseFlight("0,64,0,170,0;16,70,0,-175,85;32,64,0,-160,90");
            check(f3 != null && f3.length == 3, "parseFlight 3 waypoints");
            BenchProbeAgent.Hook.interpolateFlight(f3, 0.0, pose);
            check(Math.abs(pose[0]) < 1e-6 && Math.abs(pose[3] - 170.0) < 1e-6, "catmull-rom t=0");
            BenchProbeAgent.Hook.interpolateFlight(f3, 0.5, pose);
            check(Math.abs(pose[0] - 16.0) < 1e-6 && Math.abs(pose[3] - (-175.0)) < 1e-6, "catmull-rom t=0.5 hits middle wp");
            BenchProbeAgent.Hook.interpolateFlight(f3, 0.75, pose);
            check(pose[4] <= 90.0 && pose[4] >= -90.0, "catmull-rom clamps pitch: " + pose[4]);
            BenchProbeAgent.Hook.interpolateFlight(f3, 1.0, pose);
            check(Math.abs(pose[0] - 32.0) < 1e-6 && Math.abs(pose[3] - (-160.0)) < 1e-6, "catmull-rom t=1");

            // 2. Renderpearl pixel format conversion (RGBA8_UNORM, BGRA8_UNORM, RGBA16_FLOAT, unsupported).
            ByteBuffer rgba = ByteBuffer.wrap(new byte[] { 10, 20, 30, 0 });
            byte[] cRgba = BenchProbeAgent.Hook.convertRenderpearlPixels(rgba, 1, 1, "RGBA8_UNORM", false);
            check(Arrays.equals(cRgba, new byte[] { 10, 20, 30, (byte) 0xFF }), "RGBA8_UNORM forces opaque alpha");
            byte[] cBgra = BenchProbeAgent.Hook.convertRenderpearlPixels(rgba, 1, 1, "BGRA8_UNORM", false);
            check(Arrays.equals(cBgra, new byte[] { 30, 20, 10, (byte) 0xFF }), "BGRA8_UNORM swaps R and B");
            ByteBuffer fp16 = ByteBuffer.allocate(16).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            // Pixel 0: (0.0, 0.5=0x3800, 1.0=0x3C00, 0.25); Pixel 1: (-1.0=0xBC00, 2.0=0x4000, NaN=0x7E00, 1.0)
            fp16.putShort((short) 0x0000).putShort((short) 0x3800).putShort((short) 0x3C00).putShort((short) 0x3400);
            fp16.putShort((short) 0xBC00).putShort((short) 0x4000).putShort((short) 0x7E00).putShort((short) 0x3C00);
            ((Buffer) fp16).flip();
            byte[] cFp16 = BenchProbeAgent.Hook.convertRenderpearlPixels(fp16, 2, 1, "RGBA16_FLOAT", false);
            check(cFp16 != null && (cFp16[0] & 0xFF) == 0 && (cFp16[1] & 0xFF) == 128 && (cFp16[2] & 0xFF) == 255 && (cFp16[3] & 0xFF) == 255,
                "RGBA16_FLOAT pixel 0: " + Arrays.toString(cFp16));
            check((cFp16[4] & 0xFF) == 0 && (cFp16[5] & 0xFF) == 255 && (cFp16[6] & 0xFF) == 0 && (cFp16[7] & 0xFF) == 255,
                "RGBA16_FLOAT pixel 1 clamps neg/>1/NaN: " + Arrays.toString(cFp16));
            check(BenchProbeAgent.Hook.convertRenderpearlPixels(rgba, 1, 1, "RG11B10_FLOAT", false) == null,
                "unsupported format returns null");

            // 3. Full SDL3 headless suppression (SDLVideo + SDLProperties + SDLMouse + SDLMessageBox).
            Path srcDir = Files.createDirectories(tmp.resolve("v2-src"));
            Path clsDir = Files.createDirectories(tmp.resolve("v2-cls"));
            Path sdlPkg = Files.createDirectories(srcDir.resolve("org/lwjgl/sdl"));
            Path rpPkg = Files.createDirectories(srcDir.resolve("com/mojang/renderpearl/frontend"));
            Path rsPkg = Files.createDirectories(srcDir.resolve("com/mojang/blaze3d/systems"));
            Path irisPkg = Files.createDirectories(srcDir.resolve("net/irisshaders/iris"));
            Files.writeString(sdlPkg.resolve("SDL_DisplayMode.java"), "package org.lwjgl.sdl; public final class SDL_DisplayMode {}");
            Files.writeString(sdlPkg.resolve("SDL_MessageBoxData.java"), """
                package org.lwjgl.sdl;
                public final class SDL_MessageBoxData {
                    public String titleString() { return "T"; }
                    public String messageString() { return "M"; }
                }
                """);
            Files.writeString(sdlPkg.resolve("SDLProperties.java"), """
                package org.lwjgl.sdl;
                import java.util.*;
                public final class SDLProperties {
                    public static int calls;
                    public static final Map<String, Boolean> rec = new HashMap<>();
                    public static boolean SDL_SetBooleanProperty(int id, CharSequence k, boolean v) {
                        calls++; rec.put(k.toString(), Boolean.valueOf(v)); return true;
                    }
                }
                """);
            Files.writeString(sdlPkg.resolve("SDLVideo.java"), """
                package org.lwjgl.sdl;
                import java.nio.ByteBuffer;
                public final class SDLVideo {
                    public static long lastFlags;
                    public static int origCalls;
                    public static boolean SDL_GL_SwapWindow(long w) { return true; }
                    public static long SDL_CreateWindow(CharSequence t, int w, int h, long f) { lastFlags = f; return 1L; }
                    public static long SDL_CreateWindow(ByteBuffer t, int w, int h, long f) { lastFlags = f; return 2L; }
                    public static long nSDL_CreateWindow(long t, int w, int h, long f) { lastFlags = f; return 3L; }
                    public static long SDL_CreateWindowWithProperties(int p) { return 4L; }
                    public static boolean SDL_ShowWindow(long w) { origCalls++; return false; }
                    public static boolean SDL_RaiseWindow(long w) { origCalls++; return false; }
                    public static boolean SDL_RestoreWindow(long w) { origCalls++; return false; }
                    public static boolean SDL_MaximizeWindow(long w) { origCalls++; return false; }
                    public static boolean SDL_FlashWindow(long w, int op) { origCalls++; return false; }
                    public static boolean SDL_SetWindowMouseGrab(long w, boolean g) { origCalls++; return false; }
                    public static boolean SDL_SetWindowKeyboardGrab(long w, boolean g) { origCalls++; return false; }
                    public static boolean SDL_SetWindowFullscreen(long w, boolean f) { origCalls++; return false; }
                    public static boolean SDL_SetWindowFocusable(long w, boolean f) { origCalls++; return false; }
                    public static boolean SDL_SetWindowAlwaysOnTop(long w, boolean a) { origCalls++; return false; }
                    public static boolean SDL_SetWindowFullscreenMode(long w, SDL_DisplayMode m) { origCalls++; return false; }
                    public static boolean nSDL_SetWindowFullscreenMode(long w, long m) { origCalls++; return false; }
                    public static boolean SDL_ShowWindowSystemMenu(long w, int x, int y) { origCalls++; return false; }
                }
                """);
            Files.writeString(sdlPkg.resolve("SDLMouse.java"), """
                package org.lwjgl.sdl;
                public final class SDLMouse {
                    public static int origCalls;
                    public static void SDL_WarpMouseInWindow(long w, float x, float y) { origCalls++; }
                    public static boolean SDL_WarpMouseGlobal(float x, float y) { origCalls++; return false; }
                    public static boolean SDL_SetWindowRelativeMouseMode(long w, boolean e) { origCalls++; return false; }
                    public static boolean SDL_CaptureMouse(boolean e) { origCalls++; return false; }
                    public static boolean SDL_HideCursor() { origCalls++; return false; }
                    public static boolean SDL_ShowCursor() { origCalls++; return false; }
                    public static boolean SDL_SetCursor(long c) { origCalls++; return false; }
                }
                """);
            Files.writeString(sdlPkg.resolve("SDLMessageBox.java"), """
                package org.lwjgl.sdl;
                import java.nio.ByteBuffer;
                import java.nio.IntBuffer;
                public final class SDLMessageBox {
                    public static int origCalls;
                    public static boolean SDL_ShowSimpleMessageBox(int f, CharSequence t, CharSequence m, long w) { origCalls++; return true; }
                    public static boolean SDL_ShowSimpleMessageBox(int f, ByteBuffer t, ByteBuffer m, long w) { origCalls++; return true; }
                    public static boolean SDL_ShowMessageBox(SDL_MessageBoxData d, IntBuffer out) { origCalls++; return true; }
                    public static boolean nSDL_ShowSimpleMessageBox(int f, long t, long m, long w) { origCalls++; return true; }
                    public static boolean nSDL_ShowMessageBox(long d, long out) { origCalls++; return true; }
                }
                """);
            Files.writeString(rpPkg.resolve("FrontendGpuSurface.java"), """
                package com.mojang.renderpearl.frontend;
                import java.util.Optional;
                public final class FrontendGpuSurface {
                    public record Config(int width, int height) {}
                    public static int w = 3440, h = 1421;
                    public static boolean dxgi = false;
                    public boolean isDXGI() { return dxgi; }
                    public Optional<Config> currentConfiguration() { return Optional.of(new Config(w, h)); }
                    public void present() {}
                }
                """);
            Files.writeString(rsPkg.resolve("RenderSystem.java"), """
                package com.mojang.blaze3d.systems;
                public final class RenderSystem {
                    public static boolean returnNull;
                    public record Info(String name, String vendorName, String backendName, String driverInfo) {}
                    public static final class Dev {
                        public Info getDeviceInfo() { return new Info("RTX 5070 Ti", "NVIDIA", "Vulkan", "1.4"); }
                    }
                    public static Dev tryGetDevice() { return returnNull ? null : new Dev(); }
                }
                """);
            Files.writeString(irisPkg.resolve("Iris.java"), """
                package net.irisshaders.iris;
                import java.util.*;
                public final class Iris {
                    public static final List<String> history = new ArrayList<>();
                    public static final class Cfg {
                        String pending = "packA.zip", saved = "packA.zip";
                        boolean enabled = true;
                        public void setShaderPackName(String s) { pending = s; }
                        public void setShadersEnabled(boolean e) { enabled = e; }
                        public void save() { saved = pending; }
                    }
                    private static final Cfg CFG = new Cfg();
                    private static String current = "packA.zip";
                    public static Cfg getIrisConfig() { return CFG; }
                    public static String getCurrentPackName() { return current; }
                    public static boolean isFallback() { return false; }
                    public static Runnable onReload;
                    public static void reload() { current = CFG.saved; history.add(current); if (onReload != null) onReload.run(); }
                }
                """);
            JavaCompiler jc = ToolProvider.getSystemJavaCompiler();
            List<String> jargs = new ArrayList<>(List.of("--release", "25", "-d", clsDir.toString()));
            try (var ws = Files.walk(srcDir)) {
                ws.filter(p -> p.toString().endsWith(".java")).sorted().forEach(p -> jargs.add(p.toString()));
            }
            check(jc.run(null, null, null, jargs.toArray(new String[0])) == 0, "compile v2 synthetic stubs");

            System.setProperty("marrow.headless", "true");
            byte[] vPatched = BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLVideo", Files.readAllBytes(clsDir.resolve("org/lwjgl/sdl/SDLVideo.class")));
            byte[] mPatched = BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLMouse", Files.readAllBytes(clsDir.resolve("org/lwjgl/sdl/SDLMouse.class")));
            byte[] bPatched = BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLMessageBox", Files.readAllBytes(clsDir.resolve("org/lwjgl/sdl/SDLMessageBox.class")));
            byte[] sPatched = BenchProbeAgent.transformClass("com/mojang/renderpearl/frontend/FrontendGpuSurface",
                Files.readAllBytes(clsDir.resolve("com/mojang/renderpearl/frontend/FrontendGpuSurface.class")));
            check(vPatched != null && mPatched != null && bPatched != null && sPatched != null, "all v2 SDL3 + surface classes patched");
            ClassHierarchyResolver chr = ClassHierarchyResolver.defaultResolver()
                .orElse(cd -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(java.lang.constant.ConstantDescs.CD_Object));
            ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(chr));
            check(cf.verify(vPatched).isEmpty(), "v2 SDLVideo verifies: " + cf.verify(vPatched));
            check(cf.verify(mPatched).isEmpty(), "v2 SDLMouse verifies: " + cf.verify(mPatched));
            check(cf.verify(bPatched).isEmpty(), "v2 SDLMessageBox verifies: " + cf.verify(bPatched));
            check(cf.verify(sPatched).isEmpty(), "v2 FrontendGpuSurface verifies: " + cf.verify(sPatched));
            check(BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLVideo", vPatched) == null, "v2 SDLVideo idempotent");
            check(BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLMouse", mPatched) == null, "v2 SDLMouse idempotent");
            check(BenchProbeAgent.transformClass("org/lwjgl/sdl/SDLMessageBox", bPatched) == null, "v2 SDLMessageBox idempotent");

            Map<String, byte[]> map = new HashMap<>();
            try (var ws = Files.walk(clsDir)) {
                for (Path p : ws.filter(x -> x.toString().endsWith(".class")).toList()) {
                    String cn = clsDir.relativize(p).toString().replace('\\', '.').replace('/', '.');
                    cn = cn.substring(0, cn.length() - 6);
                    map.put(cn, Files.readAllBytes(p));
                }
            }
            map.put("org.lwjgl.sdl.SDLVideo", vPatched);
            map.put("org.lwjgl.sdl.SDLMouse", mPatched);
            map.put("org.lwjgl.sdl.SDLMessageBox", bPatched);
            map.put("com.mojang.renderpearl.frontend.FrontendGpuSurface", sPatched);
            ClassLoader knotLike = new ClassLoader(BenchProbeSelfTest.class.getClassLoader()) {
                @Override protected Class<?> findClass(String n) throws ClassNotFoundException {
                    byte[] bb = map.get(n);
                    if (bb != null) return defineClass(n, bb, 0, bb.length);
                    throw new ClassNotFoundException(n);
                }
            };
            // Separate app-like loader whose RenderSystem.tryGetDevice() returns null.
            ClassLoader appLike = new ClassLoader(BenchProbeSelfTest.class.getClassLoader()) {
                @Override protected Class<?> findClass(String n) throws ClassNotFoundException {
                    if (n.startsWith("com.mojang.blaze3d.systems.RenderSystem")) {
                        byte[] bb = map.get(n);
                        if (bb != null) return defineClass(n, bb, 0, bb.length);
                    }
                    throw new ClassNotFoundException(n);
                }
            };
            appLike.loadClass("com.mojang.blaze3d.systems.RenderSystem").getField("returnNull").setBoolean(null, true);

            Class<?> cv = knotLike.loadClass("org.lwjgl.sdl.SDLVideo");
            Class<?> cp = knotLike.loadClass("org.lwjgl.sdl.SDLProperties");
            Class<?> cm = knotLike.loadClass("org.lwjgl.sdl.SDLMouse");
            Class<?> cb = knotLike.loadClass("org.lwjgl.sdl.SDLMessageBox");
            Class<?> cdm = knotLike.loadClass("org.lwjgl.sdl.SDL_DisplayMode");
            Class<?> cmb = knotLike.loadClass("org.lwjgl.sdl.SDL_MessageBoxData");
            long inFlags = 0x10002000L | BenchProbeAgent.SDL_WINDOW_HEADLESS_CLEAR_MASK;
            long expFlags = 0x10002000L | BenchProbeAgent.SDL_WINDOW_HEADLESS_SET_MASK;
            cv.getMethod("nSDL_CreateWindow", long.class, int.class, int.class, long.class).invoke(null, 0L, 3440, 1440, inFlags);
            check(cv.getField("lastFlags").getLong(null) == expFlags, "nSDL_CreateWindow masks flags properly");
            cv.getMethod("SDL_CreateWindowWithProperties", int.class).invoke(null, 0);
            check(cp.getField("calls").getInt(null) == 0, "SDL_CreateWindowWithProperties(0) skips");
            cv.getMethod("SDL_CreateWindowWithProperties", int.class).invoke(null, 7);
            @SuppressWarnings("unchecked")
            Map<String, Boolean> rec = (Map<String, Boolean>) cp.getField("rec").get(null);
            check(Boolean.TRUE.equals(rec.get("SDL.window.create.hidden"))
                && Boolean.TRUE.equals(rec.get("SDL.window.create.borderless"))
                && Boolean.FALSE.equals(rec.get("SDL.window.create.resizable"))
                && Boolean.FALSE.equals(rec.get("SDL.window.create.focusable"))
                && Boolean.FALSE.equals(rec.get("SDL.window.create.always_on_top")),
                "SDL_CreateWindowWithProperties sets borderless/hidden and clears resizable/focusable: " + rec);
            for (String mn : List.of("SDL_ShowWindow", "SDL_RaiseWindow", "SDL_RestoreWindow", "SDL_MaximizeWindow")) {
                check(Boolean.TRUE.equals(cv.getMethod(mn, long.class).invoke(null, 1L)), mn + " returns true");
            }
            check(Boolean.TRUE.equals(cv.getMethod("SDL_FlashWindow", long.class, int.class).invoke(null, 1L, 1)), "SDL_FlashWindow");
            for (String mn : List.of("SDL_SetWindowMouseGrab", "SDL_SetWindowKeyboardGrab", "SDL_SetWindowFullscreen", "SDL_SetWindowFocusable", "SDL_SetWindowAlwaysOnTop")) {
                check(Boolean.TRUE.equals(cv.getMethod(mn, long.class, boolean.class).invoke(null, 1L, true)), mn + " returns true");
            }
            check(Boolean.TRUE.equals(cv.getMethod("SDL_SetWindowFullscreenMode", long.class, cdm).invoke(null, 1L, null)), "SDL_SetWindowFullscreenMode");
            check(Boolean.TRUE.equals(cv.getMethod("nSDL_SetWindowFullscreenMode", long.class, long.class).invoke(null, 1L, 0L)), "nSDL_SetWindowFullscreenMode");
            check(Boolean.TRUE.equals(cv.getMethod("SDL_ShowWindowSystemMenu", long.class, int.class, int.class).invoke(null, 1L, 0, 0)), "SDL_ShowWindowSystemMenu");
            check(cv.getField("origCalls").getInt(null) == 0, "no suppressed SDLVideo body ran");

            cm.getMethod("SDL_WarpMouseInWindow", long.class, float.class, float.class).invoke(null, 1L, 1f, 2f);
            check(Boolean.TRUE.equals(cm.getMethod("SDL_WarpMouseGlobal", float.class, float.class).invoke(null, 1f, 2f)), "SDL_WarpMouseGlobal");
            check(Boolean.TRUE.equals(cm.getMethod("SDL_SetWindowRelativeMouseMode", long.class, boolean.class).invoke(null, 1L, true)), "SDL_SetWindowRelativeMouseMode");
            check(Boolean.TRUE.equals(cm.getMethod("SDL_CaptureMouse", boolean.class).invoke(null, true)), "SDL_CaptureMouse");
            check(Boolean.TRUE.equals(cm.getMethod("SDL_HideCursor").invoke(null)), "SDL_HideCursor");
            check(Boolean.TRUE.equals(cm.getMethod("SDL_ShowCursor").invoke(null)), "SDL_ShowCursor");
            check(Boolean.TRUE.equals(cm.getMethod("SDL_SetCursor", long.class).invoke(null, 1L)), "SDL_SetCursor");
            check(cm.getField("origCalls").getInt(null) == 0, "no suppressed SDLMouse body ran");

            check(Boolean.FALSE.equals(cb.getMethod("SDL_ShowSimpleMessageBox", int.class, CharSequence.class, CharSequence.class, long.class).invoke(null, 0, "A", "B", 0L)), "msgbox cs false");
            check(Boolean.FALSE.equals(cb.getMethod("SDL_ShowSimpleMessageBox", int.class, ByteBuffer.class, ByteBuffer.class, long.class).invoke(null, 0, ByteBuffer.wrap("A\0".getBytes(StandardCharsets.UTF_8)), ByteBuffer.wrap("B\0".getBytes(StandardCharsets.UTF_8)), 0L)), "msgbox bb false");
            check(Boolean.FALSE.equals(cb.getMethod("SDL_ShowMessageBox", cmb, java.nio.IntBuffer.class).invoke(null, cmb.getDeclaredConstructor().newInstance(), null)), "msgbox data false");
            check(Boolean.FALSE.equals(cb.getMethod("nSDL_ShowSimpleMessageBox", int.class, long.class, long.class, long.class).invoke(null, 0, 0L, 0L, 0L)), "nmsgbox simple false");
            check(Boolean.FALSE.equals(cb.getMethod("nSDL_ShowMessageBox", long.class, long.class).invoke(null, 0L, 0L)), "nmsgbox false");
            check(cb.getField("origCalls").getInt(null) == 0, "no suppressed SDLMessageBox body ran");

            // 4. strictSize=true mismatch, KnotClassLoader fallback (swapCl=appLike null dev, mcCl=knotLike), warmupMs, recordT0, spike stats, irisSwap, flight.
            Path outStrict = tmp.resolve("v2-strict.json");
            System.setProperty("bench.probe.warmup", "1");
            System.setProperty("bench.probe.warmupMs", "80");
            System.setProperty("bench.probe.frames", "4");
            System.setProperty("bench.probe.durationMs", "0");
            System.setProperty("bench.probe.settleMs", "0");
            System.setProperty("bench.probe.waitChunks", "false");
            System.setProperty("bench.probe.waitWorld", "false");
            System.setProperty("bench.probe.delayFrames", "0");
            System.setProperty("bench.probe.width", "3440");
            System.setProperty("bench.probe.height", "1440");
            System.setProperty("bench.probe.strictSize", "true");
            System.setProperty("bench.probe.recordT0", "true");
            System.setProperty("bench.probe.flight", "0,70,0,0,0;64,70,0,0,0");
            System.setProperty("bench.probe.irisSwap", "packB.zip");
            System.setProperty("bench.probe.out", outStrict.toString());
            System.setProperty("bench.probe.verifyPng", "");
            System.setProperty("bench.probe.quit", "false");
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setSwapLoader(appLike);
            BenchProbeAgent.Hook.setMc(null, knotLike);
            Class<?> surfCls = knotLike.loadClass("com.mojang.renderpearl.frontend.FrontendGpuSurface");
            Object surf = surfCls.getDeclaredConstructor().newInstance();
            var mFinish = BenchProbeAgent.Hook.class.getDeclaredMethod("finish");
            mFinish.setAccessible(true);
            List<Integer> statesDuringReload = new ArrayList<>();
            knotLike.loadClass("net.irisshaders.iris.Iris").getField("onReload").set(null, (Runnable) () -> {
                statesDuringReload.add(Integer.valueOf(BenchProbeAgent.Hook.state));
                // Re-entrant present and direct finish() during invokeIrisReload() must both be no-ops.
                BenchProbeAgent.Hook.onRenderpearl(surf);
                try { mFinish.invoke(null); } catch (Exception ex) { throw new RuntimeException(ex); }
            });
            // Call Hook.onRenderpearl directly in-process; patched present() looks up bootstrap Hook.ON_PRESENT (tested via -javaagent).
            BenchProbeAgent.Hook.onRenderpearl(surf); // state 0 -> 1, starts warmupMs=80
            BenchProbeAgent.Hook.onRenderpearl(surf); // warmLeft 1 -> 0, but warmupMs not elapsed yet
            check(BenchProbeAgent.Hook.state == 1, "warmupMs holds state=1 even after warmup frames, got " + BenchProbeAgent.Hook.state);
            Thread.sleep(95L);
            BenchProbeAgent.Hook.onRenderpearl(surf); // enters sampling (state 6)
            check(BenchProbeAgent.Hook.state == 6, "enters sampling after warmupMs elapsed, got " + BenchProbeAgent.Hook.state);
            Thread.sleep(22L); BenchProbeAgent.Hook.onRenderpearl(surf); // >16.7ms spike
            BenchProbeAgent.Hook.onRenderpearl(surf);
            BenchProbeAgent.Hook.onRenderpearl(surf);
            BenchProbeAgent.Hook.onRenderpearl(surf); // 4th sample -> triggers irisSwap A->B (state 7)
            check(BenchProbeAgent.Hook.state == 7, "irisSwap enters state=7 after sampling, got " + BenchProbeAgent.Hook.state);
            BenchProbeAgent.Hook.onRenderpearl(surf); // completes A->B, triggers B->A
            BenchProbeAgent.Hook.onRenderpearl(surf); // completes B->A, finishes (state -1 due to strictSize 3440x1421 != 3440x1440)
            check(BenchProbeAgent.Hook.state == -1, "strictSize rejects 3440x1421 != 3440x1440, got " + BenchProbeAgent.Hook.state);
            String js = Files.readString(outStrict);
            check(js.contains("\"gl_width\":3440") && js.contains("\"gl_height\":1421"), "records actual 3440x1421: " + js);
            check(js.contains("\"requested_width\":3440") && js.contains("\"requested_height\":1440") && js.contains("\"size_mismatch\":true"),
                "records requested size and size_mismatch=true: " + js);
            check(js.contains("\"surface_is_dxgi\":false"), "records surface_is_dxgi: " + js);
            check(js.contains("\"gl_renderer\":\"RTX 5070 Ti\""), "KnotClassLoader fallback found device info: " + js);
            check(js.contains("\"sample_start_epoch_ms\":") && js.contains("\"sample_end_epoch_ms\":"), "epoch ms present");
            check(js.contains("\"max_ms\":") && js.contains("\"p999_ms\":") && js.contains("\"p01_low_fps\":"), "max/p999/p01 present");
            check(js.contains("\"spikes_gt_16_7_ms\":1") && js.contains("\"spikes_gt_100_ms\":0")
                && js.contains("\"spikes_gt_16_7ms\":1") && js.contains("\"spikes_gt_100ms\":0"), "both spike key variants present: " + js);
            // Verify zero duplicate JSON keys (strip nested iris_swap object first).
            String topOnly = js.replaceAll("\\\"iris_swap\\\":\\{[^}]*\\}", "\"iris_swap\":null");
            Matcher km = Pattern.compile("\"([a-z0-9_]+)\":").matcher(topOnly);
            Set<String> seenKeys = new HashSet<>();
            while (km.find()) check(seenKeys.add(km.group(1)), "duplicate JSON key: " + km.group(1));
            check(js.contains("\"pre_sample_frames\":2") && js.contains("\"pre_sample_spikes_gt_33_3_ms\":1") && js.contains("\"first_frame_to_sample_ms\":"),
                "recordT0 fields present: " + js);
            check(js.contains("\"chunks_crossed\":3"), "flight chunks_crossed tracked (0->48 across 3 steps): " + js);
            check(js.contains("\"iris_swap\":{\"pack_a\":\"packA.zip\",\"pack_b\":\"packB.zip\"") && js.contains("\"b_fallback\":false") && js.contains("\"a_fallback\":false"),
                "iris_swap A->B->A recorded: " + js);
            @SuppressWarnings("unchecked")
            List<String> hist = (List<String>) knotLike.loadClass("net.irisshaders.iris.Iris").getField("history").get(null);
            check(hist.equals(List.of("packB.zip", "packA.zip")), "Iris reload order A->B->A: " + hist);
            check(statesDuringReload.equals(List.of(8, 8)), "state is STATE_BUSY(8) during both Iris reloads: " + statesDuringReload);
            check(BenchProbeAgent.Hook.count == 4, "re-entrant present during Iris reload did not alter sample count");

            // 5. strictSize=true passes when actual == requested (3440x1440).
            surfCls.getField("h").setInt(null, 1440);
            System.setProperty("bench.probe.warmupMs", "0");
            System.setProperty("bench.probe.recordT0", "false");
            System.clearProperty("bench.probe.flight");
            System.clearProperty("bench.probe.irisSwap");
            Path outOk = tmp.resolve("v2-strict-ok.json");
            System.setProperty("bench.probe.out", outOk.toString());
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setSwapLoader(knotLike);
            for (int i = 0; i < 8; i++) BenchProbeAgent.Hook.onRenderpearl(surf);
            check(BenchProbeAgent.Hook.state == 5, "strictSize accepts exact 3440x1440, got " + BenchProbeAgent.Hook.state);
            String jok = Files.readString(outOk);
            check(jok.contains("\"size_mismatch\":false") && !jok.contains("\"pre_sample_frames\":"), "strictSize ok & recordT0 omitted when false");
            System.out.println("[BenchProbeSelfTest] OK v2 SDL3/metrics/flight/formats/irisSwap");
        } finally {
            restoreProp("marrow.headless", prevHl);
            restoreProp("bench.probe.strictSize", prevStrict);
            restoreProp("bench.probe.warmupMs", prevWarmMs);
            restoreProp("bench.probe.recordT0", prevT0);
            restoreProp("bench.probe.weather", prevWeather);
            restoreProp("bench.probe.cmds", prevCmds);
            restoreProp("bench.probe.flight", prevFlight);
            restoreProp("bench.probe.irisSwap", prevSwap);
            BenchProbeAgent.Hook.setMc(null, null);
        }
    }
    public static final class FakeCmdMgr {
        public final List<String> ran = new ArrayList<>();
        public void performPrefixedCommand(Object src, String cmd) { ran.add(cmd); }
    }
    public static final class FakeAsyncPlayerList {
        public final List<Object> players = new ArrayList<>();
        public List<Object> getPlayers() { return players; }
    }
    public static final class FakeAsyncServer implements java.util.concurrent.Executor {
        public final FakeCmdMgr cmds = new FakeCmdMgr();
        public final FakeAsyncPlayerList pl = new FakeAsyncPlayerList();
        public final List<Runnable> queue = new ArrayList<>();
        public boolean immediate;
        public boolean throwOnCmds;
        public FakeCmdMgr getCommands() {
            if (throwOnCmds) throw new IllegalStateException("boom");
            return cmds;
        }
        public Object createCommandSourceStack() { return new Object(); }
        public FakeAsyncPlayerList getPlayerList() { return pl; }
        @Override public void execute(Runnable r) {
            if (immediate) r.run(); else queue.add(r);
        }
    }
    public static final class FakeMcAsync {
        public static FakeMcAsync INST;
        public Object level = new Object(), screen, overlay;
        public FakeMotionPlayer player = new FakeMotionPlayer();
        public FakeAsyncServer server = new FakeAsyncServer();
        public static FakeMcAsync getInstance() { return INST; }
        public FakeAsyncServer getSingleplayerServer() { return server; }
    }

    private static void testReviewFixesSpectatorGatingAndFlight(Path tmp) throws Exception {
        clearProbeProps();
        try {
            FakeSurface surf = new FakeSurface(320, 240);
            var fPending = BenchProbeAgent.Hook.class.getDeclaredField("serverOverridesPending"); fPending.setAccessible(true);
            var fInFlight = BenchProbeAgent.Hook.class.getDeclaredField("serverOverridesInFlight"); fInFlight.setAccessible(true);
            var fDeadline = BenchProbeAgent.Hook.class.getDeclaredField("serverOverrideDeadlineNs"); fDeadline.setAccessible(true);
            var fChunkPending = BenchProbeAgent.Hook.class.getDeclaredField("chunkWaitPending"); fChunkPending.setAccessible(true);
            var fStart = BenchProbeAgent.Hook.class.getDeclaredField("sampleStartNs"); fStart.setAccessible(true);
            var mStepFlight = BenchProbeAgent.Hook.class.getDeclaredMethod("stepFlight", long.class); mStepFlight.setAccessible(true);

            // 1. Default spectator=false does NOT invoke gamemode spectator; async serverOverridesPending gates beginSampling().
            FakeMcAsync mc = new FakeMcAsync();
            mc.server.pl.players.add(new Object()); // no teleportTo -> uses performPrefixedCommand fallback
            FakeMcAsync.INST = mc;
            Path outDef = tmp.resolve("spec-default.json");
            System.setProperty("bench.probe.world", "w");
            System.setProperty("bench.probe.settle", "1");
            System.setProperty("bench.probe.settleMs", "0");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "1");
            System.setProperty("bench.probe.camera", "1,64,2,0,0");
            System.setProperty("bench.probe.out", outDef.toString());
            System.setProperty("bench.probe.quit", "false");
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcAsync.class.getName(), FakeMcAsync.class.getClassLoader());
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(BenchProbeAgent.Hook.state == 1 && fPending.getBoolean(null), "async serverOverridesPending holds state=1 (no early sampling)");
            check(mc.server.queue.size() == 1, "server override task queued once");
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(BenchProbeAgent.Hook.state == 1, "still gated in state=1 while server task in flight");
            mc.server.queue.remove(0).run();
            check(!fPending.getBoolean(null) && !fInFlight.getBoolean(null), "server task clears pending+inFlight in finally");
            check(mc.server.cmds.ran.stream().noneMatch(c -> c.contains("spectator")),
                "default spectator=false must not run gamemode spectator: " + mc.server.cmds.ran);
            check(mc.server.cmds.ran.stream().anyMatch(c -> c.startsWith("tp @a ")),
                "camera teleport command still ran: " + mc.server.cmds.ran);
            BenchProbeAgent.Hook.onRenderpearl(surf); // advances to sampling (state 6)
            check(BenchProbeAgent.Hook.state == 6, "advances to state=6 once server overrides finish, got " + BenchProbeAgent.Hook.state);
            BenchProbeAgent.Hook.onRenderpearl(surf); // records 1 frame & finishes
            String jDef = Files.readString(outDef);
            check(jDef.contains("\"spectator\":false") && jDef.contains("\"server_overrides_timed_out\":false"),
                "JSON reports spectator=false and server_overrides_timed_out=false: " + jDef);

            // 2. Opt-in spectator=true invokes gamemode spectator and gates beginChunkWait() until server task finishes.
            mc = new FakeMcAsync();
            mc.server.pl.players.add(new Object());
            FakeMcAsync.INST = mc;
            Path outSpec = tmp.resolve("spec-true.json");
            System.setProperty("bench.probe.spectator", "true");
            System.setProperty("bench.probe.waitChunks", "true");
            System.setProperty("bench.probe.out", outSpec.toString());
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcAsync.class.getName(), FakeMcAsync.class.getClassLoader());
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(BenchProbeAgent.Hook.state == 1 && !fChunkPending.getBoolean(null),
                "beginChunkWait does not start before async server overrides finish");
            Runnable specTask = mc.server.queue.remove(0);
            captureStderr(specTask::run);
            check(mc.server.cmds.ran.contains("gamemode spectator @a"),
                "opt-in spectator=true runs gamemode spectator: " + mc.server.cmds.ran);
            BenchProbeAgent.Hook.onRenderpearl(surf); // now starts chunkWait
            check(fChunkPending.getBoolean(null), "beginChunkWait starts after async server overrides complete");
            BenchProbeAgent.Hook.onRenderpearl(surf); // hasRenderedAllSections unavailable -> exits chunkWait -> state 6
            BenchProbeAgent.Hook.onRenderpearl(surf); // finishes
            String jSpec = Files.readString(outSpec);
            check(jSpec.contains("\"spectator\":true"), "JSON reports spectator=true: " + jSpec);

            // 3. Throwing server task still clears serverOverridesPending in finally.
            mc = new FakeMcAsync();
            mc.server.throwOnCmds = true;
            mc.server.immediate = true;
            FakeMcAsync.INST = mc;
            System.setProperty("bench.probe.waitChunks", "false");
            System.setProperty("bench.probe.spectator", "false");
            System.setProperty("bench.probe.out", "");
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcAsync.class.getName(), FakeMcAsync.class.getClassLoader());
            captureStderr(() -> BenchProbeAgent.Hook.onRenderpearl(surf));
            check(!fPending.getBoolean(null) && !fInFlight.getBoolean(null) && BenchProbeAgent.Hook.state == 6,
                "throwing server override clears pending in finally and advances");

            // 4. Stalled server task hits bounded timeout, logs warning, advances, and reports server_overrides_timed_out=true.
            mc = new FakeMcAsync();
            FakeMcAsync.INST = mc;
            Path outTo = tmp.resolve("spec-timeout.json");
            System.setProperty("bench.probe.out", outTo.toString());
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcAsync.class.getName(), FakeMcAsync.class.getClassLoader());
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(BenchProbeAgent.Hook.state == 1 && fPending.getBoolean(null), "stalled server initially held in state=1");
            fDeadline.setLong(null, System.nanoTime() - 1L);
            String toErr = captureStderr(() -> BenchProbeAgent.Hook.onRenderpearl(surf));
            check(toErr.contains("server overrides timed out"), "timeout logs warning: " + toErr);
            check(!fPending.getBoolean(null) && BenchProbeAgent.Hook.state == 6, "timeout unblocks into state=6");
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(Files.readString(outTo).contains("\"server_overrides_timed_out\":true"),
                "JSON reports server_overrides_timed_out=true");

            // 5. stepFlight() reuses MethodHandle applyPose() + pre-allocated SERVER_SYNC_TASK (and ignores LinkageError on Iris lookup).
            clearProbeProps();
            FakeMcMotion mm = new FakeMcMotion();
            FakeMcMotion.INST = mm;
            System.setProperty("bench.probe.world", "w");
            System.setProperty("bench.probe.settle", "1");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.durationMs", "1000");
            System.setProperty("bench.probe.flight", "0,70,0,0,0;100,80,40,90,10");
            System.setProperty("bench.probe.out", "");
            System.setProperty("bench.probe.quit", "false");
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(FakeMcMotion.class.getName(), FakeMcMotion.class.getClassLoader());
            BenchProbeAgent.Hook.onRenderpearl(surf);
            check(BenchProbeAgent.Hook.state == 6, "flight enters sampling state=6");
            long t0 = fStart.getLong(null);
            mStepFlight.invoke(null, Long.valueOf(t0 + 500_000_000L));
            check(Math.abs(mm.player.x - 50.0) < 1e-6 && Math.abs(mm.player.y - 75.0) < 1e-6 && Math.abs(mm.player.z - 20.0) < 1e-6,
                "stepFlight updates player via applyPose: " + mm.player.x + "," + mm.player.y + "," + mm.player.z);
            check(mm.player.xo == mm.player.x && mm.player.dx == 0.0 && Math.abs(mm.player.yHeadRot - 45.0f) < 1e-4f,
                "stepFlight sets xo/delta/yHeadRot via MethodHandles");
            check(Math.abs(mm.server.pl.sp.x - 50.0) < 1e-6 && mm.server.pl.sp.srvLevel.cs.moves >= 2,
                "stepFlight syncs ServerPlayer via SERVER_SYNC_TASK");

            // 6. irisSwap catches LinkageError/NoClassDefFoundError from Class.forName cleanly.
            clearProbeProps();
            Path outLink = tmp.resolve("iris-linkage.json");
            System.setProperty("bench.probe.warmup", "0");
            System.setProperty("bench.probe.frames", "1");
            System.setProperty("bench.probe.waitWorld", "false");
            System.setProperty("bench.probe.irisSwap", "packB.zip");
            System.setProperty("bench.probe.out", outLink.toString());
            System.setProperty("bench.probe.quit", "false");
            ClassLoader brokenCl = new ClassLoader(null) {
                @Override protected Class<?> findClass(String n) throws ClassNotFoundException {
                    if ("net.irisshaders.iris.Iris".equals(n)) throw new NoClassDefFoundError("simulated linkage error");
                    throw new ClassNotFoundException(n);
                }
            };
            BenchProbeAgent.Hook.init();
            BenchProbeAgent.Hook.setMc(null, brokenCl);
            setSwapLoaderRaw(null);
            String linkErr = captureStderr(() -> {
                BenchProbeAgent.Hook.onRenderpearl(surf);
                BenchProbeAgent.Hook.onRenderpearl(surf);
            });
            check(BenchProbeAgent.Hook.state == 5, "irisSwap survives NoClassDefFoundError, state=" + BenchProbeAgent.Hook.state);
            check(linkErr.contains("NoClassDefFoundError"), "irisSwap logs NoClassDefFoundError: " + linkErr);
            check(Files.readString(outLink).contains("\"error\":\"net.irisshaders.iris.Iris not found\""),
                "irisSwap records not-found error cleanly");
            System.out.println("[BenchProbeSelfTest] OK review fixes (spectator/gating/reentrancy/flight)");
        } finally {
            FakeMcAsync.INST = null;
            FakeMcMotion.INST = null;
            BenchProbeAgent.Hook.setMc(null, null);
            clearProbeProps();
        }
    }
    private static void restoreProp(String k, String v) {
        if (v == null) System.clearProperty(k); else System.setProperty(k, v);
    }
}
