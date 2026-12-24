import java.io.*;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.CodeSource;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.*;
import static java.lang.foreign.ValueLayout.*;

/**
 * Real native cross-package FFI integration test for Marrow on Java 25 FFM.
 *
 * Binds `marrow.dll` (or `libmarrow.dylib` / `libmarrow.so`) in `Arena.global()`
 * so the native library is never unloaded on Windows (avoiding the `FlsAlloc`
 * TLS teardown crash). Verifies the 17-function `marrow_*` C ABI, `.clot`
 * mounting, `EventRing` / `CmdRing` / `PacketArena` round-trips, live
 * `--cdylib --rt-prefix bmod` hot-reload state preservation (`v1` -> `v2`),
 * 3-in-60 trap firewall quarantine (`crashy`), and the live `packages/agent/agent`
 * loopback HTTP/1.1 firewall & endpoints.
 *
 * If `marrow.dll` is not built yet, reports `status: "pending_runtime"` and
 * exits 0 unless an earlier ABI check failed (exits 1) or `--require-runtime`
 * is passed (exits 2).
 */
public final class NativeE2eTest {
    private static final Arena GLOBAL = Arena.global();

    private static final int MAGIC = 0x4D525731;
    private static final int ABI_VERSION = 1;
    private static final long ALIGNMENT = 128L;
    private static final long HOST_FRAME_BYTES = 4096L;
    private static final long EVENT_RING_BYTES = 65536L;
    private static final long CMD_RING_BYTES = 65536L;
    private static final long PACKET_ARENA_BYTES = 262144L;
    private static final long PACKET_HALF_BYTES = 131072L;

    private static final int MC_26_1_2 = 260102;
    private static final int HOST_HEADLESS = 1;
    private static final int HOST_AGENT = 2;

    private static final long OFF_MAGIC = 0x000L;
    private static final long OFF_ABI_VERSION = 0x004L;
    private static final long OFF_MC_VERSION_ID = 0x008L;
    private static final long OFF_HOST_FLAGS = 0x00CL;
    private static final long OFF_ACTIVE_HOOKS_MASK = 0x010L;
    private static final long OFF_TRAP_COUNT = 0x01CL;
    private static final long OFF_FRAME_INDEX = 0x020L;
    private static final long OFF_SERVER_TICK = 0x028L;
    private static final long OFF_WALL_TIME_NS = 0x030L;
    private static final long OFF_FB_WIDTH = 0x040L;
    private static final long OFF_FB_HEIGHT = 0x044L;
    private static final long OFF_WIN_WIDTH = 0x048L;
    private static final long OFF_WIN_HEIGHT = 0x04CL;
    private static final long OFF_FOV_DEG = 0x054L;
    private static final long OFF_EVENT_RING_ADDR = 0x068L;
    private static final long OFF_CMD_RING_ADDR = 0x070L;
    private static final long OFF_PACKET_ARENA_ADDR = 0x078L;
    private static final long OFF_OUT_FOV_SCALE = 0x360L;
    private static final long HF_OUT_FOG_RGBA = 0x3C8L;
    private static final long OFF_BOOT_US = 0x400L;
    private static final long OFF_MOD_COUNT = 0x420L;
    private static final long OFF_QUARANTINED_COUNT = 0x424L;
    private static final long OFF_STATUS_LEN = 0xD00L;
    private static final long OFF_STATUS_BUF = 0xD04L;

    private static final long RING_WRITE_OFF = 0L;
    private static final long RING_READ_OFF = 128L;
    private static final long RING_DATA_OFF = 256L;
    private static final long EVENT_CAP = 4080L;
    private static final long EVENT_STRIDE = 16L;
    private static final long CMD_DATA_BYTES = 65280L;
    private static final long PACKET_DATA_BYTES = 130816L;

    private static final int OUT_UNGRAB_CURSOR = 1 << 2;
    private static final int OUT_QUIT = 1 << 5;
    private static final int OUT_SET_ANGLES = 1 << 10;

    private static final int EV_KEY = 1;
    private static final int CMD_CHAT = 2;
    private static final int CMD_SELECT_HOTBAR = 25;
    private static final int CMD_WRAP = 0xFFFF;

    private static final long QUERY_BOOT_US = 1L;
    private static final long QUERY_MOD_LIST_JSON = 3L;
    private static final long QUERY_ASSET_BYTES = 5L;
    private static final long QUERY_UI_TREE_JSON = 6L;
    private static final long QUERY_ASSET_LIST = 9L;
    private static final long QUERY_MODEL_QUADS = 10L;

    private static final long HOOK_CLIENT_TICK = 1L << 2;
    private static final long HOOK_SERVER_TICK = 1L << 3;
    private static final long HOOK_WORLD_POST = 1L << 5;
    private static final long HOOK_HUD_2D = 1L << 6;
    private static final long HOOK_INPUT = 1L << 8;
    private static final long HOOK_WORLD_RENDER_INSTANCED = 1L << 27;

    private static final long MAX_CLOT_SLOTS = 16L;

    private static final List<String> EXPECTED_MARROW_SYMBOLS = List.of(
        "marrow_abi_version",
        "marrow_init",
        "marrow_shutdown",
        "marrow_dispatch",
        "marrow_on_resize",
        "marrow_poll_control",
        "marrow_reload_mod",
        "marrow_mmap_clot",
        "marrow_query",
        "marrow_set_config",
        "marrow_move_new",
        "marrow_move_free",
        "marrow_move_shape",
        "marrow_move_section",
        "marrow_move_block",
        "marrow_move_drop",
        "marrow_move"
    );

    private static final ValueLayout.OfShort SHORT_LE = ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt INT_LE = ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LONG_LE = ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat FLOAT_LE = ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    private record Check(String name, String status, long elapsedMs, String detail) {}

    private static final class Abi {
        final SymbolLookup lib;
        final MethodHandle abiVersion, init, shutdown, dispatch, onResize, pollControl, reloadMod, mmapClot, query, setConfig;

        @SuppressWarnings("restricted")
        Abi(Path dll) {
            lib = SymbolLookup.libraryLookup(dll.toAbsolutePath(), GLOBAL);
            Linker lk = Linker.nativeLinker();
            abiVersion = lk.downcallHandle(lib.findOrThrow("marrow_abi_version"), FunctionDescriptor.of(JAVA_INT));
            init = lk.downcallHandle(lib.findOrThrow("marrow_init"), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG));
            shutdown = lk.downcallHandle(lib.findOrThrow("marrow_shutdown"), FunctionDescriptor.ofVoid());
            dispatch = lk.downcallHandle(lib.findOrThrow("marrow_dispatch"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG), Linker.Option.critical(false));
            onResize = lk.downcallHandle(lib.findOrThrow("marrow_on_resize"), FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, JAVA_INT));
            pollControl = lk.downcallHandle(lib.findOrThrow("marrow_poll_control"), FunctionDescriptor.of(JAVA_INT, ADDRESS));
            reloadMod = lk.downcallHandle(lib.findOrThrow("marrow_reload_mod"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG));
            mmapClot = lk.downcallHandle(lib.findOrThrow("marrow_mmap_clot"),
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG));
            query = lk.downcallHandle(lib.findOrThrow("marrow_query"),
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG));
            setConfig = lk.downcallHandle(lib.findOrThrow("marrow_set_config"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG));
        }

        int callSetConfig(long flags, String k, String v) throws Throwable {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment ks = utf8(a, k), vs = utf8(a, v);
                return (int) setConfig.invokeExact(flags, ks, ks.byteSize(), vs, vs.byteSize());
            }
        }

        int callReloadMod(long slot, Path dll, Path shadowDir) throws Throwable {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment ds = utf8(a, dll.toAbsolutePath().toString());
                MemorySegment ss = utf8(a, shadowDir.toAbsolutePath().toString());
                return (int) reloadMod.invokeExact(slot, ds, ds.byteSize(), ss, ss.byteSize());
            }
        }

        long callMmapClot(long slot, Path clot) throws Throwable {
            try (Arena a = Arena.ofConfined()) {
                MemorySegment ps = utf8(a, clot.toAbsolutePath().toString());
                return (long) mmapClot.invokeExact(slot, ps, ps.byteSize());
            }
        }

        byte[] callQuery(long kind, long arg) throws Throwable {
            long need = (long) query.invokeExact(kind, arg, MemorySegment.NULL, 0L);
            if (need <= 0L) return new byte[0];
            if (need > 64L * 1024L * 1024L) throw new IllegalStateException("query size too large: " + need);
            try (Arena a = Arena.ofConfined()) {
                MemorySegment buf = a.allocate(need, 1L);
                long got = (long) query.invokeExact(kind, arg, buf, need);
                if (got != need) throw new IllegalStateException("query short read: need=" + need + " got=" + got);
                return buf.toArray(JAVA_BYTE);
            }
        }

        private static MemorySegment utf8(Arena a, String s) {
            byte[] b = s.getBytes(StandardCharsets.UTF_8);
            return b.length == 0 ? a.allocate(0L) : a.allocateFrom(JAVA_BYTE, b);
        }
    }

    public static void main(String[] args) throws Exception {
        System.exit(runMain(args));
    }

    private static int runMain(String[] args) throws Exception {
        Path dll = null, clot = null, marrowExe = null, bloodExe = null, stdStore = null, modsDir = null, jsonOut = null;
        String tmpBase = System.getenv("TEMP");
        if (tmpBase == null || tmpBase.isEmpty()) tmpBase = System.getenv("TMP");
        if (tmpBase == null || tmpBase.isEmpty()) tmpBase = System.getenv("TMPDIR");
        if (tmpBase == null || tmpBase.isEmpty()) tmpBase = System.getProperty("java.io.tmpdir");
        Path workRoot = Path.of(tmpBase, "opencode", "marrow-native-e2e");
        boolean requireRuntime = false;
        boolean compileModsOnly = false;
        boolean keepWorkDir = false;
        boolean asJson = false;
        Path workerRunDir = null;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--dll" -> dll = Path.of(args[++i]);
                case "--clot" -> clot = Path.of(args[++i]);
                case "--marrow-exe" -> marrowExe = Path.of(args[++i]);
                case "--blood" -> bloodExe = Path.of(args[++i]);
                case "--std-store" -> stdStore = Path.of(args[++i]);
                case "--mods-dir" -> modsDir = Path.of(args[++i]);
                case "--work-dir" -> workRoot = Path.of(args[++i]);
                case "--worker-run-dir" -> {
                    if (i + 1 >= args.length) {
                        System.err.println("Missing value for --worker-run-dir");
                        return 2;
                    }
                    workerRunDir = Path.of(args[++i]);
                }
                case "--json-out" -> jsonOut = Path.of(args[++i]);
                case "--require-runtime" -> requireRuntime = true;
                case "--compile-mods-only" -> compileModsOnly = true;
                case "--keep-work-dir" -> keepWorkDir = true;
                case "--json" -> asJson = true;
                default -> {
                    System.err.println("Unknown arg: " + args[i]);
                    return 2;
                }
            }
        }

        // On Windows, retired shadow cdylibs stay mapped until JVM exit (BLD-001).
        // When cleanup is enabled, run the DLL-loading work in a child JVM so this
        // parent process can remove the run directory after the child exits.
        if (isWin() && !compileModsOnly && !keepWorkDir && workerRunDir == null
                && dll != null && Files.isRegularFile(dll)) {
            return runInWindowsWorker(args, workRoot);
        }

        List<Check> checks = new ArrayList<>();
        checks.add(crossCheckHostAbi());
        checks.add(crossCheckWireAbi(dll));

        if (compileModsOnly) {
            if (bloodExe == null || !Files.isRegularFile(bloodExe)) {
                checks.add(new Check("compile_child_mods", "fail", 0, "--blood is required for --compile-mods-only"));
                emit(checks, "fail", null, asJson, jsonOut);
                return 1;
            }
            boolean ownsWorkDir = workerRunDir == null;
            Path workDir = ownsWorkDir ? createRunDir(workRoot) : workerRunDir.toAbsolutePath().normalize();
            if (!ownsWorkDir) {
                Files.createDirectories(workDir);
            }
            try {
                Path modsWork = workDir.resolve("child-mods");
                long t0 = System.nanoTime();
                try {
                    ChildMods cm = buildChildMods(bloodExe, stdStore, modsWork);
                    checks.add(new Check("compile_child_mods", "pass", msSince(t0),
                        "built " + cm.v1.getFileName() + " (" + Files.size(cm.v1) + " B), "
                            + cm.v2.getFileName() + " (" + Files.size(cm.v2) + " B), "
                            + cm.crashy.getFileName() + " (" + Files.size(cm.crashy) + " B)"));
                    boolean failed = hasFailure(checks);
                    emit(checks, failed ? "fail" : "pass", null, asJson, jsonOut);
                    return failed ? 1 : 0;
                } catch (Throwable t) {
                    checks.add(new Check("compile_child_mods", "fail", msSince(t0), t.toString()));
                    emit(checks, "fail", null, asJson, jsonOut);
                    return 1;
                }
            } finally {
                if (ownsWorkDir && !keepWorkDir) {
                    deleteTree(workDir);
                }
            }
        }

        if (dll == null || !Files.isRegularFile(dll)) {
            boolean priorFailed = hasFailure(checks);
            String msg = "native runtime not built yet (" + (dll == null ? libFileName() : dll) + ")";
            checks.add(new Check("load_runtime", requireRuntime ? "fail" : "pending_runtime", 0, msg));
            String overall = (priorFailed || requireRuntime) ? "fail" : "pending_runtime";
            emit(checks, overall, dll == null ? null : dll.toString(), asJson, jsonOut);
            return priorFailed ? 1 : (requireRuntime ? 2 : 0);
        }

        boolean ownsWorkDir = workerRunDir == null;
        Path workDir = ownsWorkDir ? createRunDir(workRoot) : workerRunDir.toAbsolutePath().normalize();
        if (!ownsWorkDir) {
            Files.createDirectories(workDir);
        }
        try {
            return runWithRuntime(checks, dll, clot, marrowExe, bloodExe, stdStore, modsDir, workDir, asJson, jsonOut);
        } finally {
            if (ownsWorkDir && !keepWorkDir) {
                deleteTree(workDir);
            }
        }
    }

    private static final Set<String> JVM_OPTION_ENV_VARS = Set.of(
        "JAVA_TOOL_OPTIONS",
        "JDK_JAVA_OPTIONS",
        "_JAVA_OPTIONS",
        "IBM_JAVA_OPTIONS",
        "OPENJ9_JAVA_OPTIONS"
    );

    // Strip JVM option env vars after copying filtered effective JVM arguments so
    // the worker does not reload filtered flags such as JDWP server bindings.
    private static void clearJvmOptionEnv(Map<String, String> env) {
        env.keySet().removeIf(name -> JVM_OPTION_ENV_VARS.contains(name.toUpperCase(Locale.ROOT)));
    }

    private static int runInWindowsWorker(String[] args, Path workRoot) throws Exception {
        Path workDir = createRunDir(workRoot);
        Process child = null;
        Thread shutdownHook = null;
        boolean interrupted = false;
        try {
            List<String> cmd = buildWorkerCommand(args, workDir);
            ProcessBuilder pb = new ProcessBuilder(cmd).inheritIO();
            clearJvmOptionEnv(pb.environment());
            child = pb.start();
            Process started = child;
            shutdownHook = new Thread(() -> {
                if (started.isAlive()) {
                    terminateAndReap(started);
                }
                deleteTreeWithRetry(workDir);
            }, "native-e2e-cleanup");
            Runtime.getRuntime().addShutdownHook(shutdownHook);
            return child.waitFor();
        } catch (InterruptedException ie) {
            interrupted = true;
            return 130;
        } finally {
            try {
                if (child != null && child.isAlive()) {
                    terminateAndReap(child);
                }
                // Clear any interrupt status before retry sleep, then restore after cleanup.
                interrupted |= Thread.interrupted();
                deleteTreeWithRetry(workDir);
                interrupted |= Thread.interrupted();
                if (shutdownHook != null) {
                    try {
                        Runtime.getRuntime().removeShutdownHook(shutdownHook);
                    } catch (IllegalStateException ignored) {
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static List<String> buildWorkerCommand(String[] args, Path workDir) throws IOException {
        Path javaExe = ProcessHandle.current().info().command()
            .map(Path::of)
            .filter(Files::isRegularFile)
            .orElseGet(() -> {
                String home = System.getProperty("java.home");
                return home == null ? null : Path.of(home, "bin", isWin() ? "java.exe" : "java");
            });
        if (javaExe == null || !Files.isRegularFile(javaExe)) {
            throw new IOException("Unable to locate java executable for worker cleanup process");
        }
        List<String> cmd = new ArrayList<>();
        cmd.add(javaExe.toAbsolutePath().toString());
        for (String jvmArg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (!jvmArg.startsWith("-agentlib:jdwp") && !jvmArg.startsWith("-Xrunjdwp")) {
                cmd.add(jvmArg);
            }
        }
        String cp = System.getProperty("java.class.path");
        if (cp != null && !cp.isEmpty()) {
            cmd.add("-cp");
            cmd.add(cp);
        }
        Path sourceFile = resolveSourceLaunchFile();
        if (sourceFile != null) {
            cmd.add(sourceFile.toAbsolutePath().toString());
        } else {
            cmd.add(NativeE2eTest.class.getName());
        }
        Collections.addAll(cmd, args);
        cmd.add("--worker-run-dir");
        cmd.add(workDir.toAbsolutePath().toString());
        return cmd;
    }

    private static Path resolveSourceLaunchFile() {
        String javaCmd = System.getProperty("sun.java.command", "");
        boolean isSourceLauncher = javaCmd.startsWith("jdk.compiler/com.sun.tools.javac.launcher.");
        CodeSource cs = NativeE2eTest.class.getProtectionDomain().getCodeSource();
        if (cs != null && cs.getLocation() != null) {
            URL loc = cs.getLocation();
            if ("file".equalsIgnoreCase(loc.getProtocol())) {
                try {
                    Path p = Path.of(loc.toURI());
                    if (Files.isRegularFile(p)
                            && (isSourceLauncher || p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".java"))) {
                        return p;
                    }
                } catch (URISyntaxException | IllegalArgumentException | FileSystemNotFoundException ignored) {
                }
            }
        }
        return null;
    }

    private static int runWithRuntime(
        List<Check> checks,
        Path dll,
        Path clot,
        Path marrowExe,
        Path bloodExe,
        Path stdStore,
        Path modsDir,
        Path workDir,
        boolean asJson,
        Path jsonOut
    ) throws Exception {
        Path gameDir = workDir.resolve("game");
        Path shadowDir = workDir.resolve("shadow");
        Files.createDirectories(gameDir);
        Files.createDirectories(shadowDir);

        Abi abi;
        try {
            abi = new Abi(dll);
            checks.add(new Check("load_runtime", "pass", 0, "bound 10 FFM symbols via Arena.global() from " + dll.toAbsolutePath()));
        } catch (Throwable t) {
            checks.add(new Check("load_runtime", "fail", 0, "FFM bind failed: " + t));
            emit(checks, "fail", dll.toString(), asJson, jsonOut);
            return 1;
        }

        checks.add(checkAbiSymbols(dll, abi.lib));

        MemorySegment frame = GLOBAL.allocate(HOST_FRAME_BYTES, ALIGNMENT);
        MemorySegment eventRing = GLOBAL.allocate(EVENT_RING_BYTES, ALIGNMENT);
        MemorySegment cmdRing = GLOBAL.allocate(CMD_RING_BYTES, ALIGNMENT);
        MemorySegment packetArena = GLOBAL.allocate(PACKET_ARENA_BYTES, ALIGNMENT);
        frame.fill((byte) 0);
        eventRing.fill((byte) 0);
        cmdRing.fill((byte) 0);
        packetArena.fill((byte) 0);

        frame.set(INT_LE, OFF_MAGIC, MAGIC);
        frame.set(INT_LE, OFF_ABI_VERSION, ABI_VERSION);
        frame.set(INT_LE, OFF_MC_VERSION_ID, MC_26_1_2);
        frame.set(INT_LE, OFF_HOST_FLAGS, HOST_HEADLESS | HOST_AGENT);
        frame.set(INT_LE, OFF_FB_WIDTH, 1280);
        frame.set(INT_LE, OFF_FB_HEIGHT, 720);
        frame.set(INT_LE, OFF_WIN_WIDTH, 1280);
        frame.set(INT_LE, OFF_WIN_HEIGHT, 720);
        frame.set(FLOAT_LE, OFF_FOV_DEG, 70.0f);
        frame.set(FLOAT_LE, OFF_OUT_FOV_SCALE, 1.0f);
        frame.set(LONG_LE, OFF_EVENT_RING_ADDR, eventRing.address());
        frame.set(LONG_LE, OFF_CMD_RING_ADDR, cmdRing.address());
        frame.set(LONG_LE, OFF_PACKET_ARENA_ADDR, packetArena.address());

        boolean initialized = false;
        try {
            checks.add(runCheck("abi_version", () -> {
                int v = (int) abi.abiVersion.invokeExact();
                req(v == ABI_VERSION, "expected ABI version " + ABI_VERSION + ", got " + v);
                return "marrow_abi_version() == " + v;
            }));

            checks.add(runCheck("set_config_game_dir", () -> {
                int rc = abi.callSetConfig(HOST_HEADLESS | HOST_AGENT, "game_dir", gameDir.toAbsolutePath().toString());
                req(rc == 0, "marrow_set_config(game_dir) returned " + rc);
                return "game_dir=" + gameDir;
            }));

            Path resolvedClot = clot;
            if (resolvedClot == null && marrowExe != null && Files.isRegularFile(marrowExe)) {
                Path outClot = workDir.resolve("pack.clot");
                Path srcMods = modsDir;
                if (srcMods == null || !Files.isDirectory(srcMods)) {
                    srcMods = workDir.resolve("sample-mods");
                    Path m = srcMods.resolve("e2e_stub");
                    Files.createDirectories(m);
                    Files.writeString(m.resolve("marrow.blood"),
                        "Mod {\n    id: \"e2e_stub\"\n    name: \"E2E Stub\"\n    version: \"0.1.0\"\n    side: .Both\n    mc: [\"1.7.10\", \"1.21.1\", \"26.1.2\"]\n    caps: [.Hud]\n    hooks: [.ClientTick]\n    deps: []\n}\n");
                }
                Path fSrc = srcMods, fMarrow = marrowExe, fWork = workDir;
                checks.add(runCheck("fuse_clot", () -> {
                    exec(List.of(fMarrow.toString(), "fuse", fSrc.toString(), "-o", outClot.toString()), fWork, Map.of());
                    req(Files.isRegularFile(outClot), "fused pack.clot missing");
                    return "fused " + outClot.getFileName() + " (" + Files.size(outClot) + " B)";
                }));
                if (Files.isRegularFile(outClot)) resolvedClot = outClot;
            }

            if (resolvedClot != null && Files.isRegularFile(resolvedClot)) {
                Path fc = resolvedClot;
                checks.add(runCheck("mmap_clot", () -> {
                    abi.callSetConfig(0L, "clot_path", fc.toAbsolutePath().toString());
                    long sz = abi.callMmapClot(0L, fc);
                    req(sz > 0L, "marrow_mmap_clot returned " + sz);
                    return "mounted " + sz + " bytes from " + fc.getFileName();
                }));
            } else {
                checks.add(new Check("mmap_clot", "skipped", 0, "no --clot or --marrow-exe provided"));
            }

            // A reload replaces a running module, so an idle one has to be there from the start.
            ChildMods[] holder = new ChildMods[1];
            if (bloodExe != null && Files.isRegularFile(bloodExe)) {
                checks.add(runCheck("compile_child_mods", () -> {
                    holder[0] = buildChildMods(bloodExe, stdStore, workDir.resolve("child-mods"));
                    Path modsFolder = Files.createDirectories(gameDir.resolve("mods"));
                    Files.copy(holder[0].idle, modsFolder.resolve("child.bmod." + libExt()));
                    return "compiled idle, v1, v2, crashy";
                }));
            } else {
                checks.add(new Check("compile_child_mods", "skipped", 0, "--blood not provided"));
            }

            Check initCheck = runCheck("marrow_init", () -> {
                int rc = (int) abi.init.invokeExact(frame, 0L);
                req(rc == 0, "marrow_init returned " + rc);
                return "initialized (boot_us=" + frame.get(LONG_LE, OFF_BOOT_US) + ")";
            });
            checks.add(initCheck);
            initialized = "pass".equals(initCheck.status);

            if (initialized) {
                checks.add(runCheck("query_mod_list_json", () -> {
                    byte[] raw = abi.callQuery(QUERY_MOD_LIST_JSON, 0L);
                    String s = new String(raw, StandardCharsets.UTF_8).trim();
                    req(!s.isEmpty() && (s.startsWith("[") || s.startsWith("{")), "invalid mod list JSON: " + s);
                    return "len=" + s.length() + " preview=" + s.substring(0, Math.min(80, s.length()));
                }));

                checks.add(runCheck("query_boot_us", () -> {
                    byte[] raw = abi.callQuery(QUERY_BOOT_US, 0L);
                    long qVal = parseBootUs(raw);
                    long fVal = frame.get(LONG_LE, OFF_BOOT_US);
                    req(qVal >= 0L && (qVal > 0L || fVal > 0L), "expected positive boot_us, got query=" + qVal + " frame=" + fVal);
                    return "query_boot_us=" + qVal + " frame_boot_us=" + fVal;
                }));

                checks.add(runCheck("dispatch_hooks", () -> {
                    long faddr = frame.address();
                    frame.set(LONG_LE, OFF_FRAME_INDEX, 1L);
                    frame.set(LONG_LE, OFF_SERVER_TICK, 1L);
                    frame.set(LONG_LE, OFF_WALL_TIME_NS, System.nanoTime());
                    int r1 = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                    int r2 = (int) abi.dispatch.invokeExact(faddr, HOOK_SERVER_TICK);
                    int r3 = (int) abi.dispatch.invokeExact(faddr, HOOK_HUD_2D);
                    abi.onResize.invokeExact(frame, 1280, 720);
                    return "CLIENT_TICK=" + r1 + " SERVER_TICK=" + r2 + " HUD_2D=" + r3;
                }));

                checks.add(runCheck("dispatch_world_render_instanced", () -> {
                    int trapsBefore = frame.get(INT_LE, OFF_TRAP_COUNT);
                    int qBefore = frame.get(INT_LE, OFF_QUARANTINED_COUNT);
                    long faddr = frame.address();
                    tickFrame(frame);
                    int r1 = (int) abi.dispatch.invokeExact(faddr, HOOK_WORLD_RENDER_INSTANCED);
                    tickFrame(frame);
                    int r2 = (int) abi.dispatch.invokeExact(faddr, HOOK_WORLD_RENDER_INSTANCED);
                    int trapsAfter = frame.get(INT_LE, OFF_TRAP_COUNT);
                    int qAfter = frame.get(INT_LE, OFF_QUARANTINED_COUNT);
                    req(r1 == 0 && r2 == 0, "expected out_flags 0 in headless mode, got r1=" + r1 + " r2=" + r2);
                    req(trapsAfter == trapsBefore, "unexpected trap during HOOK_WORLD_RENDER_INSTANCED: " + trapsBefore + "->" + trapsAfter);
                    req(qAfter == qBefore, "unexpected quarantine during HOOK_WORLD_RENDER_INSTANCED: " + qBefore + "->" + qAfter);
                    return "bit=1<<27 headless out=" + r1 + "," + r2 + " traps=" + trapsAfter;
                }));

                final boolean hasBootClot = resolvedClot != null;
                checks.add(runCheck("shader_host_config_toggle", () -> {
                    int trapsBefore = frame.get(INT_LE, OFF_TRAP_COUNT);
                    int qBefore = frame.get(INT_LE, OFF_QUARANTINED_COUNT);
                    if (!hasBootClot) {
                        String modJson = new String(abi.callQuery(QUERY_MOD_LIST_JSON, 0L), StandardCharsets.UTF_8).trim();
                        int expected = holder[0] != null ? 1 : 0;
                        req(frame.get(INT_LE, OFF_MOD_COUNT) == expected,
                            "expected " + expected + " mods without a pack, got: " + modJson);
                    }

                    int badRc = abi.callSetConfig(0L, "bloodstream.enabled", "maybe");
                    req(badRc == -2, "expected -2 for invalid bloodstream.enabled value, got " + badRc);

                    try {
                        int offRc = abi.callSetConfig(0L, "bloodstream.enabled", "0");
                        req(offRc == 0, "marrow_set_config(bloodstream.enabled=0) returned " + offRc);
                        if (!hasBootClot) {
                            req((frame.get(LONG_LE, OFF_ACTIVE_HOOKS_MASK) & HOOK_WORLD_POST) == 0L,
                                "expected HOOK_WORLD_POST cleared when bloodstream.enabled=0");
                        }

                        int onRc = abi.callSetConfig(0L, "bloodstream.enabled", "1");
                        req(onRc == 0, "marrow_set_config(bloodstream.enabled=1) returned " + onRc);
                        req((frame.get(LONG_LE, OFF_ACTIVE_HOOKS_MASK) & HOOK_WORLD_POST) != 0L,
                            "expected HOOK_WORLD_POST set when bloodstream.enabled=1");

                        long faddr = frame.address();
                        tickFrame(frame);
                        frame.set(LONG_LE, OFF_SERVER_TICK, frame.get(LONG_LE, OFF_SERVER_TICK) + 1L);
                        int c1 = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                        int s1 = (int) abi.dispatch.invokeExact(faddr, HOOK_SERVER_TICK);
                        int h1 = (int) abi.dispatch.invokeExact(faddr, HOOK_HUD_2D);
                        req(((c1 | s1 | h1) & OUT_QUIT) == 0, "unexpected OUT_QUIT while shader_host enabled");
                        req(frame.get(INT_LE, OFF_TRAP_COUNT) == trapsBefore,
                            "frame trap count changed while shader_host enabled");
                        req(frame.get(INT_LE, OFF_QUARANTINED_COUNT) == qBefore,
                            "frame quarantine count changed while shader_host enabled");
                        return "BUILTIN_MOD_COUNT=0 shader_host off->on(CLIENT_TICK/SERVER_TICK/HUD_2D) traps=0";
                    } finally {
                        abi.callSetConfig(0L, "bloodstream.enabled", "1");
                    }
                }));

                runWave12To17ConfigChecks(checks, abi, frame);

                runAssetAndModelQueryChecks(checks, abi, workDir, resolvedClot);

                // Exercise the v1, v2, crashy child --cdylib --rt-prefix bmod modules
                ChildMods cm = holder[0];
                if (cm != null) {
                        // game/mods loads after the packs, so its only module has the last slot.
                        long childSlot = frame.get(INT_LE, OFF_MOD_COUNT) - 1L;
                        checks.add(runCheck("reload_refuses_empty_slot", () -> {
                            int rc = abi.callReloadMod(childSlot + 1L, cm.v1, shadowDir);
                            req(rc < 0, "marrow_reload_mod filled an empty slot: " + rc);
                            return "rc=" + rc;
                        }));

                        checks.add(runCheck("rings_and_packet_arena", () -> {
                            int rc = abi.callReloadMod(childSlot, cm.v1, shadowDir);
                            req(rc == 0, "marrow_reload_mod(v1) returned " + rc);

                            pushEvent(eventRing, EV_KEY, 0, 'B', 1, 0);
                            long evWrite = eventRing.get(LONG_LE, RING_WRITE_OFF);
                            byte[] ping = "ping-c2s".getBytes(StandardCharsets.UTF_8);
                            long chan = 0x123456789ABCDEF0L;
                            pushPacketC2S(packetArena, chan, 42, ping);

                            tickFrame(frame);
                            long faddr = frame.address();
                            int ignored1 = (int) abi.dispatch.invokeExact(faddr, HOOK_INPUT);
                            int ignored2 = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);

                            long evRead = eventRing.get(LONG_LE, RING_READ_OFF);
                            req(evRead >= evWrite, "EventRing not drained: read=" + evRead + " write=" + evWrite);

                            String chat = popFirstCmdChat(cmdRing);
                            req("hello-from-blood".equals(chat), "CmdRing expected 'hello-from-blood', got '" + chat + "'");

                            Packet echoed = popPacketS2C(packetArena);
                            req(echoed != null, "PacketArena s2c empty");
                            req(echoed.channel == chan && echoed.sender == 42
                                && Arrays.equals(echoed.payload, ping),
                                "PacketArena mismatch: ch=" + Long.toHexString(echoed.channel) + " sender=" + echoed.sender);

                            return "EventRing drained (" + evRead + "), CmdRing='" + chat + "', PacketArena echoed " + ping.length + " B";
                        }));

                        checks.add(runCheck("hot_reload_v1_to_v2", () -> {
                            long faddr = frame.address();
                            // 1 tick already happened in rings_and_packet_arena; run 2 more -> counter == 3
                            for (int i = 0; i < 2; i++) {
                                tickFrame(frame);
                                int ignored = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                            }
                            String s1 = readStatus(frame);
                            req("v1:3".equals(s1), "expected v1 status 'v1:3', got '" + s1 + "'");

                            int rc = abi.callReloadMod(childSlot, cm.v2, shadowDir);
                            req(rc == 0, "marrow_reload_mod(v2) returned " + rc);

                            tickFrame(frame);
                            int ignored = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                            String s2 = readStatus(frame);
                            req("v2:1003".equals(s2), "expected v2 status 'v2:1003', got '" + s2 + "'");
                            return s1 + " -> " + s2 + " (state preserved across hot-reload)";
                        }));

                        checks.add(runCheck("trap_firewall_quarantine", () -> {
                            int rc = abi.callReloadMod(childSlot, cm.crashy, shadowDir);
                            req(rc == 0, "marrow_reload_mod(crashy) returned " + rc);

                            int trapsBefore = frame.get(INT_LE, OFF_TRAP_COUNT);
                            int qBefore = frame.get(INT_LE, OFF_QUARANTINED_COUNT);
                            long faddr = frame.address();
                            for (int i = 0; i < 4; i++) {
                                tickFrame(frame);
                                int ignored = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                            }
                            int trapsAfter4 = frame.get(INT_LE, OFF_TRAP_COUNT);
                            int qAfter4 = frame.get(INT_LE, OFF_QUARANTINED_COUNT);
                            req(trapsAfter4 >= trapsBefore + 3,
                                "expected >= 3 traps, before=" + trapsBefore + " after=" + trapsAfter4);
                            req(qAfter4 >= qBefore + 1,
                                "expected quarantine increment, before=" + qBefore + " after=" + qAfter4);

                            tickFrame(frame);
                            int ignored = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                            int trapsAfter5 = frame.get(INT_LE, OFF_TRAP_COUNT);
                            req(trapsAfter5 == trapsAfter4,
                                "quarantined mod should stop trapping: after4=" + trapsAfter4 + " after5=" + trapsAfter5);
                            return "traps " + trapsBefore + "->" + trapsAfter4 + ", quarantined " + qBefore + "->" + qAfter4 + " (JVM intact)";
                        }));

                        checks.add(runCheck("reload_leaves_quarantine", () -> {
                            int trapsBefore = frame.get(INT_LE, OFF_TRAP_COUNT);
                            int rc = abi.callReloadMod(childSlot, cm.v2, shadowDir);
                            req(rc == 0, "marrow_reload_mod(v2) on a quarantined slot returned " + rc);
                            tickFrame(frame);
                            int ignored = (int) abi.dispatch.invokeExact(frame.address(), HOOK_CLIENT_TICK);
                            String s = readStatus(frame);
                            req("v2:1000".equals(s), "expected a clean start 'v2:1000', got '" + s + "'");
                            req(frame.get(INT_LE, OFF_TRAP_COUNT) == trapsBefore, "traps after reload");
                            req(frame.get(INT_LE, OFF_QUARANTINED_COUNT) == 0, "slot still counted as quarantined");
                            return s;
                        }));
                }

                // Live marrow/agent loopback HTTP/1.1 firewall & endpoints
                checks.add(runAgentHttpCheck(abi, frame, gameDir));
            }
        } finally {
            if (initialized) {
                checks.add(runCheck("marrow_shutdown", () -> {
                    abi.shutdown.invokeExact();
                    return "shutdown returned cleanly";
                }));
            }
        }

        boolean failed = hasFailure(checks);
        emit(checks, failed ? "fail" : "pass", dll.toString(), asJson, jsonOut);
        return failed ? 1 : 0;
    }

    private static Check runAgentHttpCheck(Abi abi, MemorySegment frame, Path gameDir) {
        long t0 = System.nanoTime();
        AtomicBoolean polling = new AtomicBoolean(true);
        ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
            Thread th = new Thread(r, "agent-http-client");
            th.setDaemon(true);
            return th;
        });

        try {
            Future<String> fut = exec.submit(() -> {
                Path ctrl = gameDir.resolve(".marrow").resolve("control.json");
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!Files.isRegularFile(ctrl) && System.nanoTime() < deadline) {
                    Thread.sleep(20);
                }
                req(Files.isRegularFile(ctrl), "control.json not created at " + ctrl);
                String raw = Files.readString(ctrl, StandardCharsets.UTF_8);
                int port = parseJsonInt(raw, "port");
                String token = parseJsonString(raw, "token");
                req(port > 0 && port <= 65535, "invalid control.json port: " + port);
                req(token != null && token.length() >= 16, "invalid control.json token");

                HttpResp badTok = http(port, "GET", "/state", Map.of("Authorization", "Bearer wrong-token"), null);
                req(badTok.status == 401, "expected 401 on bad token, got " + badTok.status);

                HttpResp evilOrigin = http(port, "GET", "/state", Map.of(
                    "Authorization", "Bearer " + token,
                    "Origin", "https://evil.example"
                ), null);
                req(evilOrigin.status == 403, "expected 403 on Origin header, got " + evilOrigin.status);

                Map<String, String> auth = Map.of("Authorization", "Bearer " + token);
                HttpResp st = http(port, "GET", "/state", auth, null);
                req(st.status == 200 && isJson(st.body), "GET /state -> " + st.status + " " + st.body);

                HttpResp tr = http(port, "GET", "/tree", auth, null);
                req(tr.status == 200 && isJson(tr.body), "GET /tree -> " + tr.status + " " + tr.body);

                HttpResp act = http(port, "POST", "/act", auth, "{\"type\":\"key\",\"key\":\"KeyB\",\"action\":\"tap\"}");
                req(act.status == 200, "POST /act -> " + act.status + " " + act.body);

                HttpResp wait = http(port, "POST", "/wait", auth, "{\"frames\":1}");
                req(wait.status == 200, "POST /wait -> " + wait.status + " " + wait.body);

                HttpResp logs = http(port, "GET", "/logs", auth, null);
                req(logs.status == 200 && isJson(logs.body), "GET /logs -> " + logs.status + " " + logs.body);

                HttpResp bench = http(port, "GET", "/bench", auth, null);
                req(bench.status == 200 && isJson(bench.body), "GET /bench -> " + bench.status + " " + bench.body);

                return "port=" + port + " (401/403/state/tree/act/wait/logs/bench all OK)";
            });

            long hardDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            while (!fut.isDone() && System.nanoTime() < hardDeadline) {
                tickFrame(frame);
                try {
                    int ignored = (int) abi.pollControl.invokeExact(frame);
                } catch (Throwable ignored) {}
                Thread.sleep(5);
            }
            polling.set(false);
            if (!fut.isDone()) {
                fut.cancel(true);
                return new Check("agent_http_endpoints", "fail", msSince(t0), "timed out waiting for agent HTTP checks");
            }
            String summary = fut.get(1, TimeUnit.SECONDS);
            return new Check("agent_http_endpoints", "pass", msSince(t0), summary);
        } catch (ExecutionException e) {
            return new Check("agent_http_endpoints", "fail", msSince(t0), String.valueOf(e.getCause()));
        } catch (Throwable t) {
            return new Check("agent_http_endpoints", "fail", msSince(t0), String.valueOf(t));
        } finally {
            polling.set(false);
            exec.shutdownNow();
        }
    }

    private record HttpResp(int status, String body) {}

    private static HttpResp http(int port, String method, String path, Map<String, String> headers, String body) throws IOException {
        try (Socket sock = new Socket()) {
            sock.connect(new InetSocketAddress("127.0.0.1", port), 2000);
            sock.setSoTimeout(4000);
            byte[] bodyBytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            StringBuilder sb = new StringBuilder();
            sb.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            sb.append("Host: 127.0.0.1:").append(port).append("\r\n");
            sb.append("Connection: close\r\n");
            if (body != null) {
                sb.append("Content-Type: application/json\r\n");
                sb.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
            }
            for (var e : headers.entrySet()) {
                sb.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            }
            sb.append("\r\n");
            OutputStream out = sock.getOutputStream();
            out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (bodyBytes.length > 0) out.write(bodyBytes);
            out.flush();

            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = sock.getInputStream().read(buf)) != -1) raw.write(buf, 0, n);
            byte[] all = raw.toByteArray();
            int sep = indexOf(all, new byte[]{'\r', '\n', '\r', '\n'});
            if (sep < 0) return new HttpResp(0, new String(all, StandardCharsets.UTF_8));
            String head = new String(all, 0, sep, StandardCharsets.ISO_8859_1);
            String[] lines = head.split("\r\n");
            int status = 0;
            if (lines.length > 0) {
                String[] parts = lines[0].split(" ");
                if (parts.length >= 2) status = Integer.parseInt(parts[1]);
            }
            String respBody = new String(all, sep + 4, all.length - sep - 4, StandardCharsets.UTF_8).trim();
            return new HttpResp(status, respBody);
        }
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i <= hay.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static boolean isJson(String s) {
        String t = s.trim();
        return t.startsWith("{") || t.startsWith("[");
    }

    private static int parseJsonInt(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? Integer.parseInt(m.group(1)) : -1;
    }

    private static String parseJsonString(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        return m.find() ? m.group(1) : null;
    }

    private record ChildMods(Path idle, Path v1, Path v2, Path crashy) {}

    private static final String HELPER_C = """
        #include <stdint.h>
        #include <string.h>
        static int64_t g_counter = 0;
        static int32_t g_did_cmd = 0;
        /* BmodHeader: "MVT1" v1, 88 bytes, no services, one shared mod id, dispatch through bmod_entry. */
        int64_t e2e_write_header(uint64_t dst, uint64_t hooks) {
            const uint64_t h[11] = { 0x000000014D565431ull, 88u, hooks, 0u, 0xE2Eu, 0u, 1u, 0u, 0u, 0u, 0u };
            memcpy((void *)(uintptr_t)dst, h, sizeof(h));
            return (int64_t)sizeof(h);
        }
        int64_t e2e_counter_get(void) { return g_counter; }
        void e2e_counter_set(int64_t v) { g_counter = v; }
        int32_t e2e_take_cmd_once(void) { int32_t r = g_did_cmd; g_did_cmd = 1; return r == 0 ? 1 : 0; }
        uint64_t e2e_read_u64(uint64_t addr) { uint64_t v = 0; if (addr) memcpy(&v, (const void *)(uintptr_t)addr, 8); return v; }
        void e2e_write_u64(uint64_t addr, uint64_t v) { if (addr) memcpy((void *)(uintptr_t)addr, &v, 8); }
        uint32_t e2e_read_u32(uint64_t addr) { uint32_t v = 0; if (addr) memcpy(&v, (const void *)(uintptr_t)addr, 4); return v; }
        void e2e_write_u32(uint64_t addr, uint32_t v) { if (addr) memcpy((void *)(uintptr_t)addr, &v, 4); }
        void e2e_write_u16(uint64_t addr, uint16_t v) { if (addr) memcpy((void *)(uintptr_t)addr, &v, 2); }
        void e2e_copy_bytes(uint64_t dst, uint64_t src, uint64_t len) { if (dst && src && len) memcpy((void *)(uintptr_t)dst, (const void *)(uintptr_t)src, (size_t)len); }
        void e2e_write_slice(uint64_t dst, const uint8_t *src, size_t len) { if (dst && src && len) memcpy((void *)(uintptr_t)dst, src, len); }
        """;

    private static ChildMods buildChildMods(Path bloodExe, Path stdStore, Path dir) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("workspace.blood"),
            "Workspace {\n    members: [\"mod_idle\", \"mod_v1\", \"mod_v2\", \"mod_crashy\"]\n}\n");

        writeHelperMod(dir.resolve("mod_v1"), "mod_v1", """
            namespace mod_v1

            pub shareable extern service HelperC {
                fn e2e_write_header(dst: u64, hooks: u64) -> i64 = "e2e_write_header"
                fn e2e_counter_get() -> i64 = "e2e_counter_get"
                fn e2e_counter_set(v: i64) = "e2e_counter_set"
                fn e2e_take_cmd_once() -> i32 = "e2e_take_cmd_once"
                fn e2e_read_u64(addr: u64) -> u64 = "e2e_read_u64"
                fn e2e_write_u64(addr: u64, v: u64) = "e2e_write_u64"
                fn e2e_read_u32(addr: u64) -> u32 = "e2e_read_u32"
                fn e2e_write_u32(addr: u64, v: u32) = "e2e_write_u32"
                fn e2e_write_u16(addr: u64, v: u16) = "e2e_write_u16"
                fn e2e_copy_bytes(dst: u64, src: u64, len: u64) = "e2e_copy_bytes"
                fn e2e_write_slice(dst: u64, src: [u8]) = "e2e_write_slice"
            }

            priv fn write_status(frame: u64, msg: str) needs { HelperC } {
                let raw: [u8] = msg
                HelperC.e2e_write_u32(frame + 0xD00u64, raw.len().to_u32())
                HelperC.e2e_write_slice(frame + 0xD04u64, raw)
            }

            priv fn format_v1(val: i64) -> str {
                let b: std.bytes.Bytes = std.bytes.Bytes.new()
                b.push_str("v1:")
                b.push_u64(val.to_u64())
                try { b.to_str()? } catch { std.Malformed { .. } => "v1:0" }
            }

            priv fn handle_dispatch(frame: u64, hook: u64) -> i64 needs { HelperC } {
                // Drain EventRing if anything is pending
                let ev: u64 = HelperC.e2e_read_u64(frame + 0x068u64)
                if ev != 0u64 {
                    let w: u64 = HelperC.e2e_read_u64(ev)
                    let r: u64 = HelperC.e2e_read_u64(ev + 128u64)
                    if w > r {
                        HelperC.e2e_write_u64(ev + 128u64, w)
                    }
                }
                if hook != 4u64 {
                    return 0i64
                }
                let next: i64 = HelperC.e2e_counter_get() + 1i64
                HelperC.e2e_counter_set(next)
                write_status(frame, format_v1(next))

                // Emit one CMD_CHAT command on first client tick
                if HelperC.e2e_take_cmd_once() == 1i32 {
                    let cmd: u64 = HelperC.e2e_read_u64(frame + 0x070u64)
                    if cmd != 0u64 {
                        let woff: u64 = HelperC.e2e_read_u64(cmd)
                        let payload: [u8] = "hello-from-blood"
                        let plen: u64 = payload.len()
                        let base: u64 = cmd + 256u64 + woff
                        HelperC.e2e_write_u16(base, 2u16)
                        HelperC.e2e_write_u16(base + 2u64, 0u16)
                        HelperC.e2e_write_u32(base + 4u64, plen.to_u32())
                        HelperC.e2e_write_slice(base + 8u64, payload)
                        let step: u64 = 8u64 + ((plen + 7u64) & 0xFFFF_FFFF_FFFF_FFF8u64)
                        HelperC.e2e_write_u64(cmd, woff + step)
                    }
                }

                // Echo one PacketArena c2s packet into s2c
                let pkt: u64 = HelperC.e2e_read_u64(frame + 0x078u64)
                if pkt != 0u64 {
                    let c2s_w: u64 = HelperC.e2e_read_u64(pkt)
                    let c2s_r: u64 = HelperC.e2e_read_u64(pkt + 128u64)
                    if c2s_r != c2s_w && c2s_r + 16u64 <= 130816u64 {
                        let src: u64 = pkt + 256u64 + c2s_r
                        let ch: u64 = HelperC.e2e_read_u64(src)
                        let sender: u32 = HelperC.e2e_read_u32(src + 8u64)
                        let plen: u64 = HelperC.e2e_read_u32(src + 12u64).to_u64()
                        if plen != 0xFFFF_FFFFu64 && c2s_r + 16u64 + plen <= 130816u64 {
                            let s2c: u64 = pkt + 131072u64
                            let s2c_w: u64 = HelperC.e2e_read_u64(s2c)
                            let dst: u64 = s2c + 256u64 + s2c_w
                            HelperC.e2e_write_u64(dst, ch)
                            HelperC.e2e_write_u32(dst + 8u64, sender)
                            HelperC.e2e_write_u32(dst + 12u64, plen.to_u32())
                            HelperC.e2e_copy_bytes(dst + 16u64, src + 16u64, plen)
                            let step: u64 = 16u64 + ((plen + 7u64) & 0xFFFF_FFFF_FFFF_FFF8u64)
                            HelperC.e2e_write_u64(s2c, s2c_w + step)
                            HelperC.e2e_write_u64(pkt + 128u64, c2s_r + step)
                        }
                    }
                }
                0i64
            }

            /// Child hot-reload entrypoint for test module v1.
            @export("bmod_entry")
            pub fn bmod_entry(op: u64, a0: u64, a1: u64) -> i64 {
                provide { HelperC } {
                    if op == 0u64 {
                        1i64
                    } else if op == 1u64 || op == 2u64 {
                        0i64
                    } else if op == 3u64 {
                        handle_dispatch(a0, a1)
                    } else if op == 4u64 {
                        if a1 >= 8u64 && a0 != 0u64 {
                            HelperC.e2e_write_u64(a0, HelperC.e2e_counter_get().to_u64())
                            8i64
                        } else {
                            0i64
                        }
                    } else if op == 5u64 {
                        if a1 >= 8u64 && a0 != 0u64 {
                            HelperC.e2e_counter_set(HelperC.e2e_read_u64(a0).to_i64())
                        }
                        0i64
                    } else if op == 7u64 {
                        HelperC.e2e_write_header(a0, 0x14Cu64)
                    } else {
                        0i64
                    }
                }
            }
            """);

        writeHelperMod(dir.resolve("mod_v2"), "mod_v2", """
            namespace mod_v2

            pub shareable extern service HelperC {
                fn e2e_write_header(dst: u64, hooks: u64) -> i64 = "e2e_write_header"
                fn e2e_counter_get() -> i64 = "e2e_counter_get"
                fn e2e_counter_set(v: i64) = "e2e_counter_set"
                fn e2e_read_u64(addr: u64) -> u64 = "e2e_read_u64"
                fn e2e_write_u64(addr: u64, v: u64) = "e2e_write_u64"
                fn e2e_write_u32(addr: u64, v: u32) = "e2e_write_u32"
                fn e2e_write_slice(dst: u64, src: [u8]) = "e2e_write_slice"
            }

            priv fn format_v2(val: i64) -> str {
                let b: std.bytes.Bytes = std.bytes.Bytes.new()
                b.push_str("v2:")
                b.push_u64(val.to_u64())
                try { b.to_str()? } catch { std.Malformed { .. } => "v2:0" }
            }

            /// Child hot-reload entrypoint for test module v2 (reports counter + 1000).
            @export("bmod_entry")
            pub fn bmod_entry(op: u64, a0: u64, a1: u64) -> i64 {
                provide { HelperC } {
                    if op == 0u64 {
                        1i64
                    } else if op == 1u64 || op == 2u64 {
                        0i64
                    } else if op == 3u64 {
                        if a1 == 4u64 && a0 != 0u64 {
                            let val: i64 = HelperC.e2e_counter_get() + 1000i64
                            let msg: str = format_v2(val)
                            let raw: [u8] = msg
                            HelperC.e2e_write_u32(a0 + 0xD00u64, raw.len().to_u32())
                            HelperC.e2e_write_slice(a0 + 0xD04u64, raw)
                        }
                        0i64
                    } else if op == 4u64 {
                        if a1 >= 8u64 && a0 != 0u64 {
                            HelperC.e2e_write_u64(a0, HelperC.e2e_counter_get().to_u64())
                            8i64
                        } else {
                            0i64
                        }
                    } else if op == 5u64 {
                        if a1 >= 8u64 && a0 != 0u64 {
                            HelperC.e2e_counter_set(HelperC.e2e_read_u64(a0).to_i64())
                        }
                        0i64
                    } else if op == 7u64 {
                        HelperC.e2e_write_header(a0, 0x4u64)
                    } else {
                        0i64
                    }
                }
            }
            """);

        writeHelperMod(dir.resolve("mod_idle"), "mod_idle", """
            namespace mod_idle

            pub shareable extern service HelperC {
                fn e2e_write_header(dst: u64, hooks: u64) -> i64 = "e2e_write_header"
            }

            /// Module without hooks that only holds the slot until the first reload.
            @export("bmod_entry")
            pub fn bmod_entry(op: u64, a0: u64, _a1: u64) -> i64 {
                provide { HelperC } {
                    if op == 0u64 {
                        1i64
                    } else if op == 7u64 {
                        HelperC.e2e_write_header(a0, 0u64)
                    } else {
                        0i64
                    }
                }
            }
            """);

        writeHelperMod(dir.resolve("mod_crashy"), "mod_crashy", """
            namespace mod_crashy

            pub shareable extern service HelperC {
                fn e2e_write_header(dst: u64, hooks: u64) -> i64 = "e2e_write_header"
            }

            priv fn trigger_oob(idx: u64) -> u8 {
                let arr: [u8; 2] = [1u8, 2u8]
                arr[idx]
            }

            /// Child hot-reload entrypoint that deliberately panics out of bounds on dispatch.
            @export("bmod_entry")
            pub fn bmod_entry(op: u64, a0: u64, a1: u64) -> i64 {
                provide { HelperC } {
                    if op == 0u64 {
                        1i64
                    } else if op == 3u64 && a1 == 4u64 {
                        trigger_oob(a1 + 99u64).to_i64()
                    } else if op == 7u64 {
                        HelperC.e2e_write_header(a0, 0x4u64)
                    } else {
                        0i64
                    }
                }
            }
            """);

        String ext = libExt();
        Path idleOut = dir.resolve("mod_idle." + ext);
        Path v1Out = dir.resolve("mod_v1." + ext);
        Path v2Out = dir.resolve("mod_v2." + ext);
        Path crOut = dir.resolve("mod_crashy." + ext);
        Map<String, String> env = stdStore != null ? Map.of("BLOOD_STD_STORE", stdStore.toString()) : Map.of();

        exec(List.of(bloodExe.toString(), "--db", dir.resolve("db-idle").toString(),
            "build", "mod_idle.bmod_entry", "--dev", "--cdylib", "--rt-prefix", "bmod", "-o", idleOut.toString()), dir, env);
        exec(List.of(bloodExe.toString(), "--db", dir.resolve("db-v1").toString(),
            "build", "mod_v1.bmod_entry", "--dev", "--cdylib", "--rt-prefix", "bmod", "-o", v1Out.toString()), dir, env);
        exec(List.of(bloodExe.toString(), "--db", dir.resolve("db-v2").toString(),
            "build", "mod_v2.bmod_entry", "--dev", "--cdylib", "--rt-prefix", "bmod", "-o", v2Out.toString()), dir, env);
        exec(List.of(bloodExe.toString(), "--db", dir.resolve("db-cr").toString(),
            "build", "mod_crashy.bmod_entry", "--dev", "--cdylib", "--rt-prefix", "bmod", "-o", crOut.toString()), dir, env);

        return new ChildMods(idleOut, v1Out, v2Out, crOut);
    }

    private static void writeHelperMod(Path modDir, String name, String libSrc) throws IOException {
        Files.createDirectories(modDir);
        Files.writeString(modDir.resolve("helper.c"), HELPER_C);
        Files.writeString(modDir.resolve("package.blood"), """
            Package {
                name: "%s"
                caps: []
                ffi: Ffi {
                    symbols: ["bmod_entry", "e2e_*"]
                    common: Link { c_sources: ["helper.c"] }
                    windows: Link { c_flags: ["-std=c11", "-O2"] }
                    macos: Link { c_flags: ["-std=c11", "-O2"] }
                    linux: Link { c_flags: ["-std=c11", "-O2"] }
                }
            }
            """.formatted(name));
        Files.writeString(modDir.resolve("lib.blood"), libSrc);
    }

    private static void exec(List<String> cmd, Path cwd, Map<String, String> env) throws Exception {
        exec(cmd, cwd, env, 120_000L);
    }

    private static void exec(List<String> cmd, Path cwd, Map<String, String> env, long timeoutMs) throws Exception {
        Path outFile = Files.createTempFile("marrow-native-e2e-exec-", ".log");
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(cwd.toFile());
            pb.redirectErrorStream(true);
            pb.redirectOutput(ProcessBuilder.Redirect.to(outFile.toFile()));
            pb.environment().putAll(env);
            Process p = pb.start();
            boolean done;
            try {
                done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                terminateAndReap(p);
                Thread.currentThread().interrupt();
                throw ie;
            }
            if (!done) {
                terminateAndReap(p);
                String out = readOutputQuietly(outFile);
                String suffix = out.isEmpty() ? "" : "\n" + out;
                throw new RuntimeException("command timed out: " + cmd + suffix);
            }
            String out = readOutputQuietly(outFile);
            if (p.exitValue() != 0) {
                throw new RuntimeException("command failed (" + p.exitValue() + "): " + String.join(" ", cmd) + "\n" + out);
            }
        } finally {
            try {
                Files.deleteIfExists(outFile);
            } catch (IOException ignored) {
            }
        }
    }

    private static void terminateAndReap(Process p) {
        try {
            p.descendants().forEach(ProcessHandle::destroyForcibly);
        } catch (UnsupportedOperationException ignored) {
        }
        p.destroyForcibly();
        boolean interrupted = false;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (p.isAlive()) {
            long rem = deadline - System.nanoTime();
            if (rem <= 0L) {
                break;
            }
            try {
                if (p.waitFor(rem, TimeUnit.NANOSECONDS)) {
                    break;
                }
            } catch (InterruptedException ie) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static String readOutputQuietly(Path outFile) {
        try {
            return new String(Files.readAllBytes(outFile), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "<failed to read output: " + e.getMessage() + ">";
        }
    }

    private static void tickFrame(MemorySegment frame) {
        long cur = frame.get(LONG_LE, OFF_FRAME_INDEX);
        frame.set(LONG_LE, OFF_FRAME_INDEX, cur + 1L);
        frame.set(LONG_LE, OFF_WALL_TIME_NS, System.nanoTime());
    }

    private static String readStatus(MemorySegment frame) {
        int len = frame.get(INT_LE, OFF_STATUS_LEN);
        if (len <= 0 || len > 764) return "";
        byte[] b = frame.asSlice(OFF_STATUS_BUF, len).toArray(JAVA_BYTE);
        return new String(b, StandardCharsets.UTF_8);
    }

    private static void pushEvent(MemorySegment ring, int kind, int mods, int a, int b, int c) {
        long w = ring.get(LONG_LE, RING_WRITE_OFF);
        long off = RING_DATA_OFF + Math.floorMod(w, EVENT_CAP) * EVENT_STRIDE;
        ring.set(SHORT_LE, off, (short) kind);
        ring.set(SHORT_LE, off + 2L, (short) mods);
        ring.set(INT_LE, off + 4L, a);
        ring.set(INT_LE, off + 8L, b);
        ring.set(INT_LE, off + 12L, c);
        ring.set(LONG_LE, RING_WRITE_OFF, w + 1L);
    }

    private static String popFirstCmdChat(MemorySegment ring) {
        long r = ring.get(LONG_LE, RING_READ_OFF);
        long w = ring.get(LONG_LE, RING_WRITE_OFF);
        String found = null;
        for (int g = 0; Long.compareUnsigned(w, r) > 0 && (r & 7L) == 0L && (w & 7L) == 0L && g < 256; g++) {
            long avail = w - r;
            if (Long.compareUnsigned(avail, CMD_DATA_BYTES) > 0 || avail < 8L) break;
            long rPos = Long.remainderUnsigned(r, CMD_DATA_BYTES);
            long off = RING_DATA_OFF + rPos;
            int op = Short.toUnsignedInt(ring.get(SHORT_LE, off));
            long lenU = Integer.toUnsignedLong(ring.get(INT_LE, off + 4L));
            if (op == CMD_WRAP || lenU > CMD_DATA_BYTES - 8L) break;
            long step = 8L + ((lenU + 7L) & ~7L);
            if (step > avail) break;
            if (op == CMD_CHAT && found == null) {
                int len = (int) lenU;
                byte[] buf = new byte[len];
                if (len > 0) {
                    long pPos = (rPos + 8L == CMD_DATA_BYTES) ? 0L : (rPos + 8L);
                    int first = (int) Math.min(lenU, CMD_DATA_BYTES - pPos);
                    MemorySegment.copy(ring, JAVA_BYTE, RING_DATA_OFF + pPos, buf, 0, first);
                    if (len > first) {
                        MemorySegment.copy(ring, JAVA_BYTE, RING_DATA_OFF, buf, first, len - first);
                    }
                }
                found = new String(buf, StandardCharsets.UTF_8);
            }
            r += step;
        }
        ring.set(LONG_LE, RING_READ_OFF, r);
        return found;
    }

    private record Packet(long channel, int sender, byte[] payload) {}

    private static void pushPacketC2S(MemorySegment arena, long channel, int sender, byte[] payload) {
        long w = arena.get(LONG_LE, RING_WRITE_OFF);
        long r = arena.get(LONG_LE, RING_READ_OFF);
        long step = 16L + ((payload.length + 7L) & ~7L);
        long used = w - r;
        req((w & 7L) == 0L && (r & 7L) == 0L && Long.compareUnsigned(w, r) >= 0, "PacketArena C2S corrupt cursors");
        req(Long.compareUnsigned(used, PACKET_DATA_BYTES) <= 0 && PACKET_DATA_BYTES - used >= step, "PacketArena C2S full");
        req(Long.compareUnsigned(step, -1L - w) <= 0, "PacketArena C2S cursor overflow");
        long wPos = Long.remainderUnsigned(w, PACKET_DATA_BYTES);
        long secondOff = (wPos + 8L == PACKET_DATA_BYTES) ? 0L : (wPos + 8L);
        arena.set(LONG_LE, RING_DATA_OFF + wPos, channel);
        arena.set(INT_LE, RING_DATA_OFF + secondOff, sender);
        arena.set(INT_LE, RING_DATA_OFF + secondOff + 4L, payload.length);
        if (payload.length > 0) {
            long pPos = (secondOff + 8L == PACKET_DATA_BYTES) ? 0L : (secondOff + 8L);
            int first = (int) Math.min((long) payload.length, PACKET_DATA_BYTES - pPos);
            MemorySegment.copy(payload, 0, arena, JAVA_BYTE, RING_DATA_OFF + pPos, first);
            if (payload.length > first) {
                MemorySegment.copy(payload, first, arena, JAVA_BYTE, RING_DATA_OFF, payload.length - first);
            }
        }
        arena.set(LONG_LE, RING_WRITE_OFF, w + step);
    }

    private static Packet popPacketS2C(MemorySegment arena) {
        MemorySegment half = arena.asSlice(PACKET_HALF_BYTES, PACKET_HALF_BYTES);
        long r = half.get(LONG_LE, RING_READ_OFF);
        long w = half.get(LONG_LE, RING_WRITE_OFF);
        if ((r & 7L) != 0L || (w & 7L) != 0L || Long.compareUnsigned(w, r) <= 0) return null;
        long avail = w - r;
        if (Long.compareUnsigned(avail, PACKET_DATA_BYTES) > 0 || avail < 16L) return null;
        long rPos = Long.remainderUnsigned(r, PACKET_DATA_BYTES);
        long secondOff = (rPos + 8L == PACKET_DATA_BYTES) ? 0L : (rPos + 8L);
        long ch = half.get(LONG_LE, RING_DATA_OFF + rPos);
        int sender = half.get(INT_LE, RING_DATA_OFF + secondOff);
        long lenU = Integer.toUnsignedLong(half.get(INT_LE, RING_DATA_OFF + secondOff + 4L));
        if (lenU > PACKET_DATA_BYTES - 16L) return null;
        long step = 16L + ((lenU + 7L) & ~7L);
        if (step > avail) return null;
        int len = (int) lenU;
        byte[] data = new byte[len];
        if (len > 0) {
            long pPos = (secondOff + 8L == PACKET_DATA_BYTES) ? 0L : (secondOff + 8L);
            int first = (int) Math.min(lenU, PACKET_DATA_BYTES - pPos);
            MemorySegment.copy(half, JAVA_BYTE, RING_DATA_OFF + pPos, data, 0, first);
            if (len > first) {
                MemorySegment.copy(half, JAVA_BYTE, RING_DATA_OFF, data, first, len - first);
            }
        }
        half.set(LONG_LE, RING_READ_OFF, r + step);
        return new Packet(ch, sender, data);
    }

    private static long parseBootUs(byte[] raw) {
        if (raw.length == 8) {
            long v = 0L;
            for (int i = 0; i < 8; i++) v |= ((long) (raw[i] & 0xFF)) << (i * 8);
            if (v >= 0L && v < 1_000_000_000_000L) return v;
        }
        if (raw.length > 0) {
            String s = new String(raw, StandardCharsets.UTF_8).trim();
            try { return Long.parseLong(s); } catch (NumberFormatException ignored) {}
        }
        return 0L;
    }

    private static Check crossCheckHostAbi() {
        try {
            Class<?> cls = Class.forName("com.marrow.hostcore.HostAbi");
            req(cls.getField("MAGIC").getInt(null) == MAGIC, "MAGIC mismatch");
            req(cls.getField("ABI_VERSION").getInt(null) == ABI_VERSION, "ABI_VERSION mismatch");
            req(cls.getField("HOST_FRAME_BYTES").getLong(null) == HOST_FRAME_BYTES, "HOST_FRAME_BYTES mismatch");
            req(cls.getField("HF_ACTIVE_HOOKS_MASK").getLong(null) == OFF_ACTIVE_HOOKS_MASK,
                "HF_ACTIVE_HOOKS_MASK mismatch");
            req(cls.getField("HF_EVENT_RING_ADDR").getLong(null) == OFF_EVENT_RING_ADDR, "HF_EVENT_RING_ADDR mismatch");
            req(cls.getField("HF_CMD_RING_ADDR").getLong(null) == OFF_CMD_RING_ADDR, "HF_CMD_RING_ADDR mismatch");
            req(cls.getField("HF_PACKET_ARENA_ADDR").getLong(null) == OFF_PACKET_ARENA_ADDR, "HF_PACKET_ARENA_ADDR mismatch");
            req(cls.getField("HF_OUT_FOG_RGBA").getLong(null) == HF_OUT_FOG_RGBA, "HF_OUT_FOG_RGBA mismatch");
            req(cls.getField("HF_STATUS_LEN").getLong(null) == OFF_STATUS_LEN, "HF_STATUS_LEN mismatch");
            req(cls.getField("HF_QUARANTINED_COUNT").getLong(null) == OFF_QUARANTINED_COUNT, "HF_QUARANTINED_COUNT mismatch");
            req(cls.getField("OUT_UNGRAB_CURSOR").getInt(null) == OUT_UNGRAB_CURSOR, "OUT_UNGRAB_CURSOR mismatch");
            req(cls.getField("OUT_QUIT").getInt(null) == OUT_QUIT, "OUT_QUIT mismatch");
            req(cls.getField("OUT_SET_ANGLES").getInt(null) == OUT_SET_ANGLES, "OUT_SET_ANGLES mismatch");
            req(cls.getField("CMD_SELECT_HOTBAR").getInt(null) == CMD_SELECT_HOTBAR, "CMD_SELECT_HOTBAR mismatch");
            req(cls.getField("QUERY_ASSET_BYTES").getLong(null) == QUERY_ASSET_BYTES, "QUERY_ASSET_BYTES mismatch");
            req(cls.getField("QUERY_UI_TREE_JSON").getLong(null) == QUERY_UI_TREE_JSON, "QUERY_UI_TREE_JSON mismatch");
            req(cls.getField("QUERY_ASSET_LIST").getLong(null) == QUERY_ASSET_LIST, "QUERY_ASSET_LIST mismatch");
            req(cls.getField("QUERY_MODEL_QUADS").getLong(null) == QUERY_MODEL_QUADS, "QUERY_MODEL_QUADS mismatch");
            req(cls.getField("HOOK_WORLD_RENDER_INSTANCED").getLong(null) == HOOK_WORLD_RENDER_INSTANCED,
                "HOOK_WORLD_RENDER_INSTANCED mismatch");
            return new Check("host_abi_parity", "pass", 0, "matched com.marrow.hostcore.HostAbi constants");
        } catch (ClassNotFoundException e) {
            return new Check("host_abi_parity", "skipped", 0, "marrow-agent-core.jar not on classpath");
        } catch (Throwable t) {
            return new Check("host_abi_parity", "fail", 0, String.valueOf(t));
        }
    }

    private static Check crossCheckWireAbi(Path dll) {
        return runCheck("wire_abi_parity", () -> {
            Path wire = locateWireLib(dll);
            req(wire != null, "packages/core/wire/lib.blood not found");
            String src = Files.readString(wire, StandardCharsets.UTF_8);
            long hfActiveMask = parseWireConst(src, "HF_ACTIVE_HOOKS_MASK");
            long hfFogRgba = parseWireConst(src, "HF_OUT_FOG_RGBA");
            long cmdHotbar = parseWireConst(src, "CMD_SELECT_HOTBAR");
            long outUngrab = parseWireConst(src, "OUT_UNGRAB_CURSOR");
            long outQuit = parseWireConst(src, "OUT_QUIT");
            long outAngles = parseWireConst(src, "OUT_SET_ANGLES");
            long qAssetBytes = parseWireConst(src, "QUERY_ASSET_BYTES");
            long qUiTree = parseWireConst(src, "QUERY_UI_TREE_JSON");
            long qAssets = parseWireConst(src, "QUERY_ASSET_LIST");
            long qModels = parseWireConst(src, "QUERY_MODEL_QUADS");
            long hookInst = parseWireConst(src, "HOOK_WORLD_RENDER_INSTANCED");
            req(hfActiveMask == OFF_ACTIVE_HOOKS_MASK,
                "HF_ACTIVE_HOOKS_MASK mismatch: wire=" + hfActiveMask + " java=" + OFF_ACTIVE_HOOKS_MASK);
            req(hfFogRgba == HF_OUT_FOG_RGBA,
                "HF_OUT_FOG_RGBA mismatch: wire=" + hfFogRgba + " java=" + HF_OUT_FOG_RGBA);
            req(cmdHotbar == CMD_SELECT_HOTBAR, "CMD_SELECT_HOTBAR mismatch: wire=" + cmdHotbar + " java=" + CMD_SELECT_HOTBAR);
            req(outUngrab == OUT_UNGRAB_CURSOR, "OUT_UNGRAB_CURSOR mismatch: wire=" + outUngrab + " java=" + OUT_UNGRAB_CURSOR);
            req(outQuit == OUT_QUIT, "OUT_QUIT mismatch: wire=" + outQuit + " java=" + OUT_QUIT);
            req(outAngles == OUT_SET_ANGLES, "OUT_SET_ANGLES mismatch: wire=" + outAngles + " java=" + OUT_SET_ANGLES);
            req(qAssetBytes == QUERY_ASSET_BYTES, "QUERY_ASSET_BYTES mismatch: wire=" + qAssetBytes + " java=" + QUERY_ASSET_BYTES);
            req(qUiTree == QUERY_UI_TREE_JSON, "QUERY_UI_TREE_JSON mismatch: wire=" + qUiTree + " java=" + QUERY_UI_TREE_JSON);
            req(qAssets == QUERY_ASSET_LIST, "QUERY_ASSET_LIST mismatch: wire=" + qAssets + " java=" + QUERY_ASSET_LIST);
            req(qModels == QUERY_MODEL_QUADS, "QUERY_MODEL_QUADS mismatch: wire=" + qModels + " java=" + QUERY_MODEL_QUADS);
            req(hookInst == HOOK_WORLD_RENDER_INSTANCED,
                "HOOK_WORLD_RENDER_INSTANCED mismatch: wire=" + hookInst + " java=" + HOOK_WORLD_RENDER_INSTANCED);
            return "HF_OUT_FOG_RGBA=0x3C8 HF_ACTIVE_HOOKS_MASK=0x10 CMD_SELECT_HOTBAR=25 OUT_SET_ANGLES=1<<10 "
                + "QUERY_ASSET_BYTES=5 QUERY_UI_TREE_JSON=6 QUERY_ASSET_LIST=9 QUERY_MODEL_QUADS=10 "
                + "HOOK_WORLD_RENDER_INSTANCED=1<<27 (" + wire + ")";
        });
    }

    private static Path locateWireLib(Path dll) {
        List<Path> roots = new ArrayList<>();
        String cwd = System.getProperty("user.dir");
        if (cwd != null && !cwd.isEmpty()) roots.add(Path.of(cwd).toAbsolutePath().normalize());
        if (dll != null) {
            Path parent = dll.toAbsolutePath().normalize().getParent();
            if (parent != null) roots.add(parent);
        }
        Path rel = Path.of("packages", "core", "wire", "lib.blood");
        for (Path start : roots) {
            Path cur = start;
            for (int depth = 0; cur != null && depth < 8; depth++) {
                Path candidate = cur.resolve(rel);
                if (Files.isRegularFile(candidate)) return candidate;
                cur = cur.getParent();
            }
        }
        return null;
    }

    private static long parseWireConst(String src, String name) {
        Pattern p = Pattern.compile("(?m)^pub\\s+const\\s+" + Pattern.quote(name) + "\\s*:\\s*\\w+\\s*=\\s*([^/\\r\\n]+)");
        Matcher m = p.matcher(src);
        req(m.find(), "constant " + name + " not found in wire/lib.blood");
        String expr = m.group(1).trim();
        int shift = expr.indexOf("<<");
        if (shift >= 0) {
            long lhs = parseBloodInt(expr.substring(0, shift).trim());
            long rhs = parseBloodInt(expr.substring(shift + 2).trim());
            return lhs << rhs;
        }
        return parseBloodInt(expr);
    }

    private static long parseBloodInt(String tok) {
        String s = tok.replace("_", "").replaceFirst("[ui](8|16|32|64)$", "");
        if (s.startsWith("0x") || s.startsWith("0X")) {
            return Long.parseUnsignedLong(s.substring(2), 16);
        }
        return Long.parseUnsignedLong(s);
    }

    private static Check checkAbiSymbols(Path dll, SymbolLookup lib) {
        return runCheck("abi_symbol_surface", () -> {
            req(EXPECTED_MARROW_SYMBOLS.size() == 17, "expected symbol table must contain 17 entries");
            Set<Long> addrs = new HashSet<>();
            for (String sym : EXPECTED_MARROW_SYMBOLS) {
                Optional<MemorySegment> seg = lib.find(sym);
                req(seg.isPresent(), "missing required symbol: " + sym);
                long addr = seg.get().address();
                req(addr != 0L, "zero address for symbol: " + sym);
                req(addrs.add(addr), "duplicate address for symbol: " + sym);
            }
            req(lib.find("marrow_nonexistent_probe").isEmpty(), "unexpected hit for marrow_nonexistent_probe");

            Set<String> peExports = readPeMarrowExports(dll);
            if (peExports != null) {
                Set<String> expected = new TreeSet<>(EXPECTED_MARROW_SYMBOLS);
                Set<String> extra = new TreeSet<>(peExports);
                extra.removeAll(expected);
                Set<String> missing = new TreeSet<>(expected);
                missing.removeAll(peExports);
                req(extra.isEmpty() && missing.isEmpty() && peExports.size() == expected.size(),
                    "PE marrow_* export mismatch: count=" + peExports.size() + " extra=" + extra + " missing=" + missing);
                return "verified exact 17 marrow_* exports via Arena.global() and PE export table";
            }
            return "verified 17 distinct marrow_* symbols via Arena.global() (non-PE binary)";
        });
    }

    private static Set<String> readPeMarrowExports(Path path) throws IOException {
        byte[] b = Files.readAllBytes(path);
        if (b.length < 0x40 || b[0] != 'M' || b[1] != 'Z') return null;
        int peOff = le32(b, 0x3C);
        if (peOff < 0 || peOff + 24 > b.length) return null;
        if (b[peOff] != 'P' || b[peOff + 1] != 'E' || b[peOff + 2] != 0 || b[peOff + 3] != 0) return null;
        int numSec = le16(b, peOff + 6);
        int optSize = le16(b, peOff + 20);
        int optOff = peOff + 24;
        if (optOff + 2 > b.length || optOff + optSize + numSec * 40 > b.length) return null;
        int magic = le16(b, optOff);
        int ddOff = optOff + (magic == 0x20B ? 112 : 96);
        if (ddOff + 4 > b.length) return null;
        long expRva = le32(b, ddOff) & 0xFFFFFFFFL;
        if (expRva == 0L) return Set.of();

        int secOff = optOff + optSize;
        long[] va = new long[numSec], span = new long[numSec], raw = new long[numSec];
        for (int i = 0; i < numSec; i++) {
            int o = secOff + i * 40;
            long vsize = le32(b, o + 8) & 0xFFFFFFFFL;
            va[i] = le32(b, o + 12) & 0xFFFFFFFFL;
            long rsize = le32(b, o + 16) & 0xFFFFFFFFL;
            raw[i] = le32(b, o + 20) & 0xFFFFFFFFL;
            span[i] = Math.max(vsize, rsize);
        }
        int eo = rvaToOffset(expRva, va, span, raw, b.length);
        req(eo >= 0 && eo + 36 <= b.length, "invalid PE export directory");
        int numNames = le32(b, eo + 24);
        long namesRva = le32(b, eo + 32) & 0xFFFFFFFFL;
        int namesOff = rvaToOffset(namesRva, va, span, raw, b.length);
        req(numNames >= 0 && namesOff >= 0 && namesOff + (long) numNames * 4L <= b.length, "invalid PE export name table");

        Set<String> out = new TreeSet<>();
        for (int i = 0; i < numNames; i++) {
            long nrva = le32(b, namesOff + i * 4) & 0xFFFFFFFFL;
            int no = rvaToOffset(nrva, va, span, raw, b.length);
            req(no >= 0 && no < b.length, "invalid PE export name RVA");
            int end = no;
            while (end < b.length && b[end] != 0) end++;
            String name = new String(b, no, end - no, StandardCharsets.US_ASCII);
            if (name.startsWith("marrow_")) out.add(name);
        }
        return out;
    }

    private static int rvaToOffset(long rva, long[] va, long[] span, long[] raw, int fileLen) {
        for (int i = 0; i < va.length; i++) {
            if (rva >= va[i] && rva - va[i] < span[i]) {
                long off = raw[i] + (rva - va[i]);
                return off >= 0L && off < fileLen ? (int) off : -1;
            }
        }
        return -1;
    }

    private static String findModSlotJson(byte[] modListRaw, int slot) {
        String json = new String(modListRaw, StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("\\{[^}]*\"slot\"\\s*:\\s*" + slot + "\\b[^}]*\\}").matcher(json);
        return m.find() ? m.group() : null;
    }

    private static boolean parseJsonBool(String json, String key) {
        Matcher m = Pattern.compile("\"" + key + "\"\\s*:\\s*(true|false)").matcher(json);
        req(m.find(), "boolean key '" + key + "' missing in " + json);
        return Boolean.parseBoolean(m.group(1));
    }

    private static void runWave12To17ConfigChecks(List<Check> checks, Abi abi, MemorySegment frame) {
        checks.add(runCheck("fog_rgba_config", () -> {
            int trapsBefore = frame.get(INT_LE, OFF_TRAP_COUNT);
            int qBefore = frame.get(INT_LE, OFF_QUARANTINED_COUNT);
            int initial = frame.get(INT_LE, HF_OUT_FOG_RGBA);
            req(initial == 0, "expected initial HF_OUT_FOG_RGBA == 0, got " + hex32(initial));

            req(abi.callSetConfig(0L, "fog.rgba", "not-hex") == -2, "expected -2 for invalid fog.rgba 'not-hex'");
            req(abi.callSetConfig(0L, "fog.rgba", "0x123") == -2, "expected -2 for short fog.rgba '0x123'");
            req(frame.get(INT_LE, HF_OUT_FOG_RGBA) == 0, "invalid fog.rgba modified HF_OUT_FOG_RGBA");

            long faddr = frame.address();
            try {
                int setRc = abi.callSetConfig(0L, "fog.rgba", "0x8F2D1AFF");
                req(setRc == 0, "marrow_set_config(fog.rgba=0x8F2D1AFF) returned " + setRc);
                int gotImmediate = frame.get(INT_LE, HF_OUT_FOG_RGBA);
                req(gotImmediate == 0x8F2D1AFF,
                    "expected immediate HF_OUT_FOG_RGBA=0x8F2D1AFF, got " + hex32(gotImmediate));

                tickFrame(frame);
                int tickFlags = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                req((tickFlags & OUT_QUIT) == 0, "unexpected OUT_QUIT after fog.rgba write");
                int gotAfterTick = frame.get(INT_LE, HF_OUT_FOG_RGBA);
                req(gotAfterTick == 0x8F2D1AFF,
                    "expected post-tick HF_OUT_FOG_RGBA=0x8F2D1AFF, got " + hex32(gotAfterTick));

                int resetRc = abi.callSetConfig(0L, "fog.rgba", "0");
                req(resetRc == 0, "marrow_set_config(fog.rgba=0) returned " + resetRc);
                int gotReset = frame.get(INT_LE, HF_OUT_FOG_RGBA);
                req(gotReset == 0, "expected reset HF_OUT_FOG_RGBA=0, got " + hex32(gotReset));

                tickFrame(frame);
                int resetFlags = (int) abi.dispatch.invokeExact(faddr, HOOK_CLIENT_TICK);
                req((resetFlags & OUT_QUIT) == 0, "unexpected OUT_QUIT after fog.rgba reset");
                req(frame.get(INT_LE, HF_OUT_FOG_RGBA) == 0,
                    "HF_OUT_FOG_RGBA non-zero after reset tick: " + hex32(frame.get(INT_LE, HF_OUT_FOG_RGBA)));
                req(frame.get(INT_LE, OFF_TRAP_COUNT) == trapsBefore, "fog.rgba changed trap count");
                req(frame.get(INT_LE, OFF_QUARANTINED_COUNT) == qBefore, "fog.rgba changed quarantine count");
                return "0x00000000 -> 0x8F2D1AFF (immediate + post-tick) -> 0x00000000 traps=" + trapsBefore;
            } finally {
                abi.callSetConfig(0L, "fog.rgba", "0");
            }
        }));

        checks.add(runCheck("legacy_demo_hud_rejected", () -> {
            int trapsBefore = frame.get(INT_LE, OFF_TRAP_COUNT);
            int qBefore = frame.get(INT_LE, OFF_QUARANTINED_COUNT);
            req(abi.callSetConfig(0L, "demo.hud", "no_such_overlay") == -2,
                "expected -2 for removed legacy demo.hud key");
            req(abi.callSetConfig(0L, "demo.hud", "shield_50") == -2,
                "expected -2 for removed legacy demo.hud=shield_50");
            req(abi.callSetConfig(0L, "demo.hud", "none") == -2,
                "expected -2 for removed legacy demo.hud=none");
            req(frame.get(INT_LE, OFF_TRAP_COUNT) == trapsBefore, "trap after demo.hud rejection");
            req(frame.get(INT_LE, OFF_QUARANTINED_COUNT) == qBefore, "quarantine after demo.hud rejection");
            return "removed legacy demo.hud rejected cleanly (-2), traps=" + trapsBefore;
        }));
    }

    private static String hex32(int v) {
        return String.format(Locale.ROOT, "0x%08X", v);
    }

    private static void runAssetAndModelQueryChecks(List<Check> checks, Abi abi, Path workDir, Path prevClot) {
        final byte canary = (byte) 0xA5;
        final long[] preAssetLen = new long[1];
        final long[] preModelLen = new long[1];
        final long modelKey = (7L << 16) | 2L;
        final byte[] expectedQuad = new byte[32];
        for (int i = 0; i < expectedQuad.length; i++) expectedQuad[i] = (byte) (0x10 + i);

        String preErr = null;
        try {
            preAssetLen[0] = probeQueryBounds(abi, QUERY_ASSET_LIST, 0L, canary);
            preModelLen[0] = probeQueryBounds(abi, QUERY_MODEL_QUADS, 0L, canary);
            long preKeyLen = probeQueryBounds(abi, QUERY_MODEL_QUADS, modelKey, canary);
            if (prevClot == null) {
                req(preKeyLen == 0L, "expected no model quads before mounting fixture, got " + preKeyLen);
            }
            if (preAssetLen[0] > 0L) {
                byte[] preBytes = abi.callQuery(QUERY_ASSET_LIST, 0L);
                verifySortedNulPaths(preBytes);
            }
        } catch (Throwable t) {
            preErr = t.getMessage() != null ? t.getMessage() : t.toString();
        }
        final String preFailure = preErr;

        Path fixtureClot = workDir.resolve("wave8-fixture.clot");
        long mountedBytes = 0L;
        String mountErr = null;
        try {
            byte[] img = buildFixtureClot(
                List.of(
                    new FixtureAsset("marrow:zeta.txt", "z".getBytes(StandardCharsets.UTF_8)),
                    new FixtureAsset("ember:beta.txt", "bb".getBytes(StandardCharsets.UTF_8)),
                    new FixtureAsset("marrow:alpha.txt", "aaa".getBytes(StandardCharsets.UTF_8))
                ),
                modelKey,
                expectedQuad
            );
            Files.write(fixtureClot, img);
            mountedBytes = abi.callMmapClot(0L, fixtureClot);
            req(mountedBytes == img.length, "marrow_mmap_clot(fixture) returned " + mountedBytes + " expected " + img.length);
        } catch (Throwable t) {
            mountErr = t.getMessage() != null ? t.getMessage() : t.toString();
        }
        final String mountFailure = mountErr;
        final long fixtureSize = mountedBytes;

        try {
            checks.add(runCheck("query_asset_list", () -> {
                if (preFailure != null) throw new AssertionError("pre-mount probe failed: " + preFailure);
                if (mountFailure != null) throw new AssertionError("fixture mount failed: " + mountFailure);

                byte[] expected = "ember:beta.txt\0marrow:alpha.txt\0marrow:zeta.txt".getBytes(StandardCharsets.UTF_8);
                long need = expected.length;
                req(probeQueryBounds(abi, QUERY_ASSET_LIST, 0L, canary) == need, "asset list probe mismatch");

                try (Arena a = Arena.ofConfined()) {
                    MemorySegment small = a.allocate(16L, 1L);
                    small.fill(canary);
                    long gotSmall = (long) abi.query.invokeExact(QUERY_ASSET_LIST, 0L, small, 5L);
                    req(gotSmall == need, "small buffer expected required size " + need + ", got " + gotSmall);
                    req(Arrays.equals(small.asSlice(0L, 5L).toArray(JAVA_BYTE), Arrays.copyOf(expected, 5)),
                        "small buffer prefix mismatch");
                    req(small.get(JAVA_BYTE, 5L) == canary, "small buffer overflowed past out_len");

                    MemorySegment exact = a.allocate(need + 16L, 1L);
                    exact.fill(canary);
                    long gotExact = (long) abi.query.invokeExact(QUERY_ASSET_LIST, 0L, exact, need);
                    req(gotExact == need, "exact buffer expected " + need + ", got " + gotExact);
                    byte[] actual = exact.asSlice(0L, need).toArray(JAVA_BYTE);
                    req(Arrays.equals(actual, expected), "unexpected asset list payload");
                    req(exact.get(JAVA_BYTE, need) == canary, "exact buffer overwrote canary");
                    List<String> paths = verifySortedNulPaths(actual);
                    req(paths.equals(List.of("ember:beta.txt", "marrow:alpha.txt", "marrow:zeta.txt")),
                        "unexpected sorted paths: " + paths);

                    exact.fill(canary);
                    long gotOver = (long) abi.query.invokeExact(QUERY_ASSET_LIST, 0L, exact, need + 16L);
                    req(gotOver == need, "oversized buffer expected " + need + ", got " + gotOver);
                    req(exact.get(JAVA_BYTE, need) == canary, "oversized buffer wrote past payload");
                }

                byte[] marrowOnly = abi.callQuery(QUERY_ASSET_LIST, xxh64("marrow"));
                req(Arrays.equals(marrowOnly, "marrow:alpha.txt\0marrow:zeta.txt".getBytes(StandardCharsets.UTF_8)),
                    "namespace filter 'marrow' mismatch");
                byte[] emberOnly = abi.callQuery(QUERY_ASSET_LIST, xxh64("ember"));
                req(Arrays.equals(emberOnly, "ember:beta.txt".getBytes(StandardCharsets.UTF_8)),
                    "namespace filter 'ember' mismatch");
                long missing = (long) abi.query.invokeExact(QUERY_ASSET_LIST, xxh64("no_such_ns"), MemorySegment.NULL, 0L);
                req(missing == 0L, "expected 0 for missing namespace, got " + missing);

                return "pre=" + preAssetLen[0] + " B, fixture=" + fixtureSize + " B, 3 sorted NUL-delimited paths + ns filter OK";
            }));

            checks.add(runCheck("query_model_quads", () -> {
                if (preFailure != null) throw new AssertionError("pre-mount probe failed: " + preFailure);
                if (mountFailure != null) throw new AssertionError("fixture mount failed: " + mountFailure);

                long missKey = (99L << 16) | 1L;
                req(probeQueryBounds(abi, QUERY_MODEL_QUADS, missKey, canary) == 0L, "expected 0 for missing model key");

                long need = expectedQuad.length;
                req(probeQueryBounds(abi, QUERY_MODEL_QUADS, modelKey, canary) == need, "model quad probe mismatch");

                try (Arena a = Arena.ofConfined()) {
                    MemorySegment small = a.allocate(16L, 1L);
                    small.fill(canary);
                    long gotSmall = (long) abi.query.invokeExact(QUERY_MODEL_QUADS, modelKey, small, 10L);
                    req(gotSmall == need, "small model quad buffer expected " + need + ", got " + gotSmall);
                    req(Arrays.equals(small.asSlice(0L, 10L).toArray(JAVA_BYTE), Arrays.copyOf(expectedQuad, 10)),
                        "small model quad prefix mismatch");
                    req(small.get(JAVA_BYTE, 10L) == canary, "small model quad buffer overflowed past out_len");

                    MemorySegment over = a.allocate(need + 32L, 1L);
                    over.fill(canary);
                    long gotOver = (long) abi.query.invokeExact(QUERY_MODEL_QUADS, modelKey, over, need + 32L);
                    req(gotOver == need, "oversized model quad buffer expected " + need + ", got " + gotOver);
                    req(Arrays.equals(over.asSlice(0L, need).toArray(JAVA_BYTE), expectedQuad),
                        "model quad payload mismatch");
                    req(over.get(JAVA_BYTE, need) == canary, "model quad buffer overwrote canary");
                }

                return "pre=" + preModelLen[0] + " B, key=0x" + Long.toHexString(modelKey) + " (" + need + " B) bounds/payload OK";
            }));

            checks.add(runCheck("multi_slot_clot_merge_and_precedence", () -> {
                if (preFailure != null) throw new AssertionError("pre-mount probe failed: " + preFailure);
                if (mountFailure != null) throw new AssertionError("fixture mount failed: " + mountFailure);

                byte[] slot1Quad = new byte[32];
                for (int i = 0; i < slot1Quad.length; i++) slot1Quad[i] = (byte) (0x80 + i);
                byte[] slot1Img = buildFixtureClot(
                    List.of(
                        new FixtureAsset("marrow:alpha.txt", "slot1-override".getBytes(StandardCharsets.UTF_8)),
                        new FixtureAsset("alpha:first.txt", "from-slot1-a".getBytes(StandardCharsets.UTF_8)),
                        new FixtureAsset("extra:omega.txt", "from-slot1-z".getBytes(StandardCharsets.UTF_8))
                    ),
                    modelKey,
                    slot1Quad
                );
                Path secondClot = workDir.resolve("wave12-slot1.clot");
                Files.write(secondClot, slot1Img);

                long modelKey15 = (8L << 16) | 1L;
                byte[] slot15Quad = new byte[32];
                for (int i = 0; i < slot15Quad.length; i++) slot15Quad[i] = (byte) (0xC0 + i);
                byte[] slot15Img = buildFixtureClot(
                    List.of(
                        new FixtureAsset("marrow:alpha.txt", "slot15-override".getBytes(StandardCharsets.UTF_8)),
                        new FixtureAsset("zeta:slot15.txt", "from-slot15".getBytes(StandardCharsets.UTF_8))
                    ),
                    modelKey15,
                    slot15Quad
                );
                Path slot15Clot = workDir.resolve("wave12-slot15.clot");
                Files.write(slot15Clot, slot15Img);

                try {
                    long badSlotRc = abi.callMmapClot(MAX_CLOT_SLOTS, secondClot);
                    req(badSlotRc == -1L, "expected -1 for out-of-range clot slot 16, got " + badSlotRc);
                    int badCfgRc = abi.callSetConfig(0L, "clot_path.16", "");
                    req(badCfgRc == -2, "expected -2 for out-of-range clot_path.16, got " + badCfgRc);

                    long mounted1 = abi.callMmapClot(1L, secondClot);
                    req(mounted1 == slot1Img.length,
                        "marrow_mmap_clot(1, second_clot) returned " + mounted1 + " expected " + slot1Img.length);

                    List<String> merged = verifySortedNulPaths(abi.callQuery(QUERY_ASSET_LIST, 0L));
                    req(merged.equals(List.of(
                            "alpha:first.txt",
                            "ember:beta.txt",
                            "extra:omega.txt",
                            "marrow:alpha.txt",
                            "marrow:zeta.txt"
                        )),
                        "unexpected merged slot 0+1 asset list: " + merged);

                    List<String> marrowNs = verifySortedNulPaths(abi.callQuery(QUERY_ASSET_LIST, xxh64("marrow")));
                    req(marrowNs.equals(List.of("marrow:alpha.txt", "marrow:zeta.txt")),
                        "unexpected deduplicated 'marrow' namespace list: " + marrowNs);
                    List<String> extraNs = verifySortedNulPaths(abi.callQuery(QUERY_ASSET_LIST, xxh64("extra")));
                    req(extraNs.equals(List.of("extra:omega.txt")),
                        "unexpected 'extra' namespace list: " + extraNs);

                    byte[] alphaBytes = abi.callQuery(QUERY_ASSET_BYTES, xxh64("marrow:alpha.txt"));
                    req("aaa".equals(new String(alphaBytes, StandardCharsets.UTF_8)),
                        "slot 0 must override slot 1 for marrow:alpha.txt, got '"
                            + new String(alphaBytes, StandardCharsets.UTF_8) + "'");
                    byte[] firstBytes = abi.callQuery(QUERY_ASSET_BYTES, xxh64("alpha:first.txt"));
                    req("from-slot1-a".equals(new String(firstBytes, StandardCharsets.UTF_8)),
                        "slot 1 asset alpha:first.txt mismatch");
                    byte[] omegaBytes = abi.callQuery(QUERY_ASSET_BYTES, xxh64("extra:omega.txt"));
                    req("from-slot1-z".equals(new String(omegaBytes, StandardCharsets.UTF_8)),
                        "slot 1 asset extra:omega.txt mismatch");
                    byte[] quadBytes = abi.callQuery(QUERY_MODEL_QUADS, modelKey);
                    req(Arrays.equals(quadBytes, expectedQuad),
                        "slot 0 must override slot 1 for colliding model key");

                    long mounted15 = abi.callMmapClot(MAX_CLOT_SLOTS - 1L, slot15Clot);
                    req(mounted15 == slot15Img.length,
                        "marrow_mmap_clot(15, slot15_clot) returned " + mounted15 + " expected " + slot15Img.length);
                    List<String> merged15 = verifySortedNulPaths(abi.callQuery(QUERY_ASSET_LIST, 0L));
                    req(merged15.equals(List.of(
                            "alpha:first.txt",
                            "ember:beta.txt",
                            "extra:omega.txt",
                            "marrow:alpha.txt",
                            "marrow:zeta.txt",
                            "zeta:slot15.txt"
                        )),
                        "unexpected merged slot 0+1+15 asset list: " + merged15);
                    req("aaa".equals(new String(abi.callQuery(QUERY_ASSET_BYTES, xxh64("marrow:alpha.txt")), StandardCharsets.UTF_8)),
                        "slot 0 must override slot 15 for marrow:alpha.txt");
                    req("from-slot15".equals(new String(abi.callQuery(QUERY_ASSET_BYTES, xxh64("zeta:slot15.txt")), StandardCharsets.UTF_8)),
                        "slot 15 asset zeta:slot15.txt mismatch");
                    req(Arrays.equals(abi.callQuery(QUERY_MODEL_QUADS, modelKey15), slot15Quad),
                        "slot 15 model quad fallback mismatch");

                    req(abi.callSetConfig(0L, "clot_path.1", "") == 0, "failed to clear clot slot 1");
                    req(abi.callSetConfig(0L, "clot_path.15", "") == 0, "failed to clear clot slot 15");
                    List<String> restored = verifySortedNulPaths(abi.callQuery(QUERY_ASSET_LIST, 0L));
                    req(restored.equals(List.of("ember:beta.txt", "marrow:alpha.txt", "marrow:zeta.txt")),
                        "unexpected asset list after unmounting slots 1 and 15: " + restored);
                    req(probeQueryBounds(abi, QUERY_ASSET_BYTES, xxh64("extra:omega.txt"), canary) == 0L,
                        "extra:omega.txt remained visible after unmounting slot 1");
                    req(probeQueryBounds(abi, QUERY_ASSET_BYTES, xxh64("zeta:slot15.txt"), canary) == 0L,
                        "zeta:slot15.txt remained visible after unmounting slot 15");
                    req(probeQueryBounds(abi, QUERY_MODEL_QUADS, modelKey15, canary) == 0L,
                        "slot 15 model remained visible after unmounting slot 15");

                    return "slots 0+1+15 merged (6 unique), slot 0 override OK, slot 16 rejected, unmount OK";
                } finally {
                    abi.callSetConfig(0L, "clot_path.1", "");
                    abi.callSetConfig(0L, "clot_path.15", "");
                }
            }));
        } finally {
            if (prevClot != null && Files.isRegularFile(prevClot)) {
                try {
                    long restored = abi.callMmapClot(0L, prevClot);
                    if (restored <= 0L) {
                        checks.add(new Check("restore_clot", "fail", 0, "failed to restore " + prevClot + ": " + restored));
                    }
                } catch (Throwable t) {
                    checks.add(new Check("restore_clot", "fail", 0, String.valueOf(t)));
                }
            }
        }
    }

    private static long probeQueryBounds(Abi abi, long kind, long arg, byte canary) throws Throwable {
        long n0 = (long) abi.query.invokeExact(kind, arg, MemorySegment.NULL, 0L);
        req(n0 >= 0L, "query(" + kind + ") (NULL, 0) returned " + n0);
        long n1 = (long) abi.query.invokeExact(kind, arg, MemorySegment.NULL, 64L);
        req(n1 == n0, "query(" + kind + ") (NULL, 64) returned " + n1 + " expected " + n0);
        try (Arena a = Arena.ofConfined()) {
            MemorySegment buf = a.allocate(64L, 1L);
            buf.fill(canary);
            long n2 = (long) abi.query.invokeExact(kind, arg, buf, 0L);
            req(n2 == n0, "query(" + kind + ") (buf, 0) returned " + n2 + " expected " + n0);
            req(buf.get(JAVA_BYTE, 0L) == canary, "query(" + kind + ") wrote into zero-length buffer");
            if (n0 == 0L) {
                long n3 = (long) abi.query.invokeExact(kind, arg, buf, 64L);
                req(n3 == 0L, "query(" + kind + ") empty (buf, 64) returned " + n3);
                req(buf.get(JAVA_BYTE, 0L) == canary, "query(" + kind + ") empty wrote into buffer");
            }
        }
        return n0;
    }

    private static List<String> verifySortedNulPaths(byte[] raw) {
        req(raw.length > 0, "expected non-empty asset list");
        req(raw[0] != 0 && raw[raw.length - 1] != 0, "unexpected leading or trailing NUL in asset list");
        List<String> paths = new ArrayList<>();
        int start = 0, prevStart = -1, prevEnd = -1;
        for (int i = 0; i <= raw.length; i++) {
            if (i == raw.length || raw[i] == 0) {
                req(i > start, "empty path segment in asset list");
                String p = new String(raw, start, i - start, StandardCharsets.UTF_8);
                if (prevStart >= 0) {
                    req(Arrays.compareUnsigned(raw, prevStart, prevEnd, raw, start, i) <= 0,
                        "asset list not sorted: '" + paths.get(paths.size() - 1) + "' > '" + p + "'");
                }
                paths.add(p);
                prevStart = start;
                prevEnd = i;
                start = i + 1;
            }
        }
        return paths;
    }

    private record FixtureAsset(String path, byte[] data) {}

    private static byte[] buildFixtureClot(List<FixtureAsset> assets, long modelKey, byte[] quad32) {
        record PlacedAsset(long hash, int pathOff, int pathLen, int dataOff, int dataLen) {}
        ByteArrayOutputStream arena = new ByteArrayOutputStream();
        List<PlacedAsset> placed = new ArrayList<>();
        for (FixtureAsset fa : assets) {
            byte[] pb = fa.path.getBytes(StandardCharsets.UTF_8);
            int pOff = arena.size();
            arena.writeBytes(pb);
            int dOff = arena.size();
            arena.writeBytes(fa.data);
            placed.add(new PlacedAsset(xxh64(fa.path), pOff, pb.length, dOff, fa.data.length));
        }
        placed.sort((a, b) -> Long.compareUnsigned(a.hash, b.hash));

        int n = placed.size();
        byte[] assetSec = new byte[n * 32];
        for (int i = 0; i < n; i++) putLe64(assetSec, i * 8, placed.get(i).hash);
        for (int i = 0; i < n; i++) putLe32(assetSec, 8 * n + i * 4, placed.get(i).pathOff);
        for (int i = 0; i < n; i++) putLe32(assetSec, 12 * n + i * 4, placed.get(i).pathLen);
        for (int i = 0; i < n; i++) putLe64(assetSec, 16 * n + i * 8, placed.get(i).dataOff);
        for (int i = 0; i < n; i++) putLe32(assetSec, 24 * n + i * 4, placed.get(i).dataLen);

        int arenaPad = align64(arena.size());
        byte[] arenaSec = Arrays.copyOf(arena.toByteArray(), arenaPad);

        byte[] modelSec = new byte[16 + 24 + quad32.length];
        putLe32(modelSec, 0, 0x4C444D4D); // "MMDL"
        putLe32(modelSec, 4, 1);
        putLe32(modelSec, 8, 1);
        putLe32(modelSec, 12, 0);
        putLe64(modelSec, 16, modelKey);
        putLe32(modelSec, 24, 0);
        putLe16(modelSec, 32, 1);
        System.arraycopy(quad32, 0, modelSec, 40, quad32.length);

        int assetOff = 320;
        int arenaOff = assetOff + align64(assetSec.length);
        int modelOff = arenaOff + align64(arenaSec.length);
        int total = modelOff + align64(modelSec.length);

        byte[] out = new byte[total];
        System.arraycopy("CLOTIMG1".getBytes(StandardCharsets.US_ASCII), 0, out, 0, 8);
        putLe32(out, 8, 1);
        putLe32(out, 12, 1);
        putLe64(out, 16, total);
        putLe32(out, 24, 0);
        putLe32(out, 28, 13);

        putDirEntry(out, 4, assetOff, n, assetSec.length);
        putDirEntry(out, 9, arenaOff, arenaSec.length, arenaSec.length);
        putDirEntry(out, 12, modelOff, 1, modelSec.length);

        System.arraycopy(assetSec, 0, out, assetOff, assetSec.length);
        System.arraycopy(arenaSec, 0, out, arenaOff, arenaSec.length);
        System.arraycopy(modelSec, 0, out, modelOff, modelSec.length);

        byte[] digestInput = new byte[32 + (total - 64)];
        System.arraycopy(out, 0, digestInput, 0, 32);
        System.arraycopy(out, 64, digestInput, 32, total - 64);
        byte[] digest = blake3SingleChunk(digestInput);
        System.arraycopy(digest, 0, out, 32, 32);
        return out;
    }

    private static void putDirEntry(byte[] out, int slot, int off, int elemCount, long byteLen) {
        int base = 64 + slot * 16;
        putLe32(out, base, off >>> 6);
        putLe32(out, base + 4, elemCount);
        putLe64(out, base + 8, byteLen);
    }

    private static int align64(int n) { return (n + 63) & ~63; }

    private static int le16(byte[] b, int o) { return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8); }

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }

    private static long le64(byte[] b, int o) {
        return (le32(b, o) & 0xFFFFFFFFL) | ((le32(b, o + 4) & 0xFFFFFFFFL) << 32);
    }

    private static void putLe16(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >>> 8);
    }

    private static void putLe32(byte[] b, int o, int v) {
        b[o] = (byte) v;
        b[o + 1] = (byte) (v >>> 8);
        b[o + 2] = (byte) (v >>> 16);
        b[o + 3] = (byte) (v >>> 24);
    }

    private static void putLe64(byte[] b, int o, long v) {
        putLe32(b, o, (int) v);
        putLe32(b, o + 4, (int) (v >>> 32));
    }

    private static final long XXP1 = 0x9E3779B185EBCA87L;
    private static final long XXP2 = 0xC2B2AE3D27D4EB4FL;
    private static final long XXP3 = 0x165667B19E3779F9L;
    private static final long XXP4 = 0x85EBCA77C2B2AE63L;
    private static final long XXP5 = 0x27D4EB2F165667C5L;

    private static long xxh64(String s) {
        byte[] d = s.getBytes(StandardCharsets.UTF_8);
        int len = d.length, i = 0;
        long h;
        if (len >= 32) {
            long v1 = XXP1 + XXP2, v2 = XXP2, v3 = 0L, v4 = -XXP1;
            int lim = len - 32;
            do {
                v1 = xxRound(v1, le64(d, i)); v2 = xxRound(v2, le64(d, i + 8));
                v3 = xxRound(v3, le64(d, i + 16)); v4 = xxRound(v4, le64(d, i + 24));
                i += 32;
            } while (i <= lim);
            h = Long.rotateLeft(v1, 1) + Long.rotateLeft(v2, 7) + Long.rotateLeft(v3, 12) + Long.rotateLeft(v4, 18);
            h = xxMerge(xxMerge(xxMerge(xxMerge(h, v1), v2), v3), v4);
        } else {
            h = XXP5;
        }
        h += len;
        while (i + 8 <= len) { h = Long.rotateLeft(h ^ xxRound(0L, le64(d, i)), 27) * XXP1 + XXP4; i += 8; }
        while (i + 4 <= len) { h = Long.rotateLeft(h ^ ((le32(d, i) & 0xFFFFFFFFL) * XXP1), 23) * XXP2 + XXP3; i += 4; }
        while (i < len) { h = Long.rotateLeft(h ^ ((d[i++] & 0xFFL) * XXP5), 11) * XXP1; }
        h = (h ^ (h >>> 33)) * XXP2;
        h = (h ^ (h >>> 29)) * XXP3;
        return h ^ (h >>> 32);
    }

    private static long xxRound(long acc, long in) { return Long.rotateLeft(acc + in * XXP2, 31) * XXP1; }
    private static long xxMerge(long acc, long val) { return (acc ^ xxRound(0L, val)) * XXP1 + XXP4; }

    private static final int[] B3_IV = {
        0x6A09E667, 0xBB67AE85, 0x3C6EF372, 0xA54FF53A,
        0x510E527F, 0x9B05688C, 0x1F83D9AB, 0x5BE0CD19
    };
    private static final int[] B3_PERM = {2, 6, 3, 10, 7, 0, 4, 13, 1, 11, 12, 5, 9, 14, 15, 8};

    private static byte[] blake3SingleChunk(byte[] msg) {
        req(msg.length <= 1024, "fixture digest input exceeds single BLAKE3 chunk: " + msg.length);
        int[] cv = B3_IV.clone();
        int blocks = msg.length == 0 ? 1 : (msg.length + 63) / 64;
        for (int bi = 0; bi < blocks; bi++) {
            int off = bi * 64;
            int blen = Math.min(64, Math.max(0, msg.length - off));
            byte[] blk = new byte[64];
            if (blen > 0) System.arraycopy(msg, off, blk, 0, blen);
            int[] m = new int[16];
            for (int i = 0; i < 16; i++) m[i] = le32(blk, i * 4);
            int flags = (bi == 0 ? 1 : 0) | (bi == blocks - 1 ? (2 | 8) : 0);
            int[] s = {
                cv[0], cv[1], cv[2], cv[3], cv[4], cv[5], cv[6], cv[7],
                B3_IV[0], B3_IV[1], B3_IV[2], B3_IV[3], 0, 0, blen, flags
            };
            for (int r = 0; r < 7; r++) {
                b3G(s, 0, 4, 8, 12, m[0], m[1]);
                b3G(s, 1, 5, 9, 13, m[2], m[3]);
                b3G(s, 2, 6, 10, 14, m[4], m[5]);
                b3G(s, 3, 7, 11, 15, m[6], m[7]);
                b3G(s, 0, 5, 10, 15, m[8], m[9]);
                b3G(s, 1, 6, 11, 12, m[10], m[11]);
                b3G(s, 2, 7, 8, 13, m[12], m[13]);
                b3G(s, 3, 4, 9, 14, m[14], m[15]);
                if (r < 6) {
                    int[] next = new int[16];
                    for (int i = 0; i < 16; i++) next[i] = m[B3_PERM[i]];
                    m = next;
                }
            }
            for (int i = 0; i < 8; i++) cv[i] = s[i] ^ s[i + 8];
        }
        byte[] out = new byte[32];
        for (int i = 0; i < 8; i++) putLe32(out, i * 4, cv[i]);
        return out;
    }

    private static void b3G(int[] s, int a, int b, int c, int d, int mx, int my) {
        s[a] = s[a] + s[b] + mx; s[d] = Integer.rotateRight(s[d] ^ s[a], 16);
        s[c] = s[c] + s[d];      s[b] = Integer.rotateRight(s[b] ^ s[c], 12);
        s[a] = s[a] + s[b] + my; s[d] = Integer.rotateRight(s[d] ^ s[a], 8);
        s[c] = s[c] + s[d];      s[b] = Integer.rotateRight(s[b] ^ s[c], 7);
    }

    @FunctionalInterface
    private interface CheckBody { String run() throws Throwable; }

    private static Check runCheck(String name, CheckBody body) {
        long t0 = System.nanoTime();
        try {
            String detail = body.run();
            return new Check(name, "pass", msSince(t0), detail);
        } catch (Throwable t) {
            return new Check(name, "fail", msSince(t0), t.getMessage() != null ? t.getMessage() : t.toString());
        }
    }

    private static void req(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static long msSince(long t0) { return (System.nanoTime() - t0) / 1_000_000L; }

    private static boolean isWin() { return System.getProperty("os.name", "").toLowerCase().contains("win"); }
    private static String libExt() {
        String os = System.getProperty("os.name", "").toLowerCase();
        return os.contains("win") ? "dll" : os.contains("mac") ? "dylib" : "so";
    }
    private static String libFileName() {
        String os = System.getProperty("os.name", "").toLowerCase();
        return os.contains("win") ? "marrow.dll" : os.contains("mac") ? "libmarrow.dylib" : "libmarrow.so";
    }

    private static boolean hasFailure(List<Check> checks) {
        return checks.stream().anyMatch(c -> "fail".equals(c.status));
    }

    private static Path createRunDir(Path workRoot) throws IOException {
        Path base = workRoot.toAbsolutePath().normalize();
        Files.createDirectories(base);
        return Files.createTempDirectory(base, "run-");
    }

    private static void deleteTreeWithRetry(Path dir) {
        if (dir == null) return;
        boolean interrupted = Thread.interrupted();
        try {
            for (int attempt = 0; attempt < 40; attempt++) {
                deleteTree(dir);
                if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return;
                if (attempt + 1 == 40) return;
                try {
                    Thread.sleep(25L);
                } catch (InterruptedException ie) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void deleteTree(Path dir) {
        if (dir == null || !Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            try { Files.deleteIfExists(dir); } catch (IOException ignored) {}
            return;
        }
        try (var s = Files.walk(dir)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }

    private static void emit(List<Check> checks, String status, String dll, boolean asJson, Path jsonOut) throws IOException {
        String effectiveStatus = hasFailure(checks) ? "fail" : status;
        boolean ok = !"fail".equals(effectiveStatus);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"status\":\"").append(esc(effectiveStatus)).append("\",\"ok\":").append(ok);
        sb.append(",\"dll\":").append(dll == null ? "null" : "\"" + esc(dll) + "\"");
        sb.append(",\"checks\":[");
        for (int i = 0; i < checks.size(); i++) {
            Check c = checks.get(i);
            if (i > 0) sb.append(',');
            sb.append("{\"name\":\"").append(esc(c.name))
              .append("\",\"status\":\"").append(esc(c.status))
              .append("\",\"elapsedMs\":").append(c.elapsedMs)
              .append(",\"detail\":\"").append(esc(c.detail)).append("\"}");
        }
        sb.append("]}");
        String json = sb.toString();
        if (jsonOut != null) {
            Files.createDirectories(jsonOut.toAbsolutePath().getParent());
            Files.writeString(jsonOut, json, StandardCharsets.UTF_8);
        }
        if (asJson) {
            System.out.println(json);
        } else {
            System.out.println("[native-e2e] status=" + effectiveStatus + " dll=" + (dll == null ? "none" : dll));
            for (Check c : checks) {
                System.out.printf("  [%-15s] %-26s (%d ms) - %s%n", c.status.toUpperCase(), c.name, c.elapsedMs, c.detail);
            }
        }
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
}