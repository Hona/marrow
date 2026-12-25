package com.marrow.hostcore;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.ref.Reference;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * Java 25 multi-release {@link NativeBackend} using the Foreign Function & Memory API.
 *
 * <p>Package-private so {@code META-INF/versions/25/com/marrow/hostcore/FfmNativeBackend.class}
 * passes {@code jar --validate} without adding a new public entry outside the base release.
 * Instantiated by {@link NativeBackend#create()} on Java 22+.
 *
 * <p>All native library mappings and long-lived off-heap allocations live in {@link Arena#global()}
 * so the runtime library is never unloaded during JVM teardown (preserving {@code BLD-001}
 * safety). Short-lived string marshaling reuses an 8 KiB per-thread direct scratch segment with a
 * zero-allocation ASCII fast path and spills to a temporary {@link Arena#ofConfined()} only when
 * the encoded payload exceeds {@value #SCRATCH_BYTES} bytes or a call re-enters on the same thread.
 * Atomic 64-bit cursor loads/stores use a 64-bit-aligned little-endian {@link VarHandle} with
 * {@code getAcquire} and {@code setRelease} (emitting {@code ldar}/{@code stlr} on ARM64).
 */
final class FfmNativeBackend implements NativeBackend {
    static final int SCRATCH_BYTES = 8 * 1024;
    private static final byte[] EMPTY_BYTES = new byte[0];

    private static final ValueLayout.OfShort SHORT_LE =
        ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfInt INT_LE =
        ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LONG_LE =
        ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat FLOAT_LE =
        ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfDouble DOUBLE_LE =
        ValueLayout.JAVA_DOUBLE_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    // 8-byte aligned layout required by VarHandle getAcquire/setRelease atomic access modes.
    private static final VarHandle VH_LONG_ALIGNED_LE =
        ValueLayout.JAVA_LONG.withOrder(ByteOrder.LITTLE_ENDIAN).varHandle();

    // Thread-local 8 KiB scratch buffer reclaimed automatically when the owning thread exits.
    // Covers hot config payloads such as "hud.hidden" and "shader.msfu_hex" (15 + 1,984 B)
    // with zero per-call heap allocation or Arena.ofConfined() churn.
    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    private static final class Scratch {
        final MemorySegment seg = Arena.ofAuto().allocate(SCRATCH_BYTES, 8L);
        boolean inUse;
    }

    // Lazy holder so the single restricted reinterpret(Long.MAX_VALUE) call runs at most once
    // and only when raw-address cursor access is invoked, avoiding per-call segment allocation.
    private static final int SYNC_SCRATCH_BYTES = 4096;
    private static final int SYNC_MAX_BYTES = 1024 * 1024;
    private static final ThreadLocal<SyncScratch> SYNC_SCRATCH = ThreadLocal.withInitial(SyncScratch::new);
    private volatile HostSyncCallHandler syncCallHandler;
    private volatile MemorySegment syncCallStub;

    private static final class SyncScratch {
        final byte[] in = new byte[SYNC_SCRATCH_BYTES];
        final byte[] out = new byte[SYNC_SCRATCH_BYTES];
        boolean inUse;
    }

    @Override
    @SuppressWarnings("restricted")
    public synchronized long bindHostSyncCall(HostSyncCallHandler handler) {
        this.syncCallHandler = handler;
        if (handler == null) {
            return 0L;
        }
        MemorySegment stub = this.syncCallStub;
        if (stub == null) {
            try {
                MethodHandle mh = MethodHandles.lookup().findVirtual(
                    FfmNativeBackend.class,
                    "invokeHostSyncCall",
                    MethodType.methodType(int.class, int.class, long.class, int.class, long.class, int.class)
                ).bindTo(this);
                FunctionDescriptor fd = FunctionDescriptor.of(
                    JAVA_INT, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT
                );
                stub = Linker.nativeLinker().upcallStub(mh, fd, Arena.global());
                this.syncCallStub = stub;
            } catch (ReflectiveOperationException e) {
                this.syncCallHandler = null;
                throw new IllegalStateException("Failed to bind FFM host sync upcall stub", e);
            }
        }
        return stub.address();
    }

    private int invokeHostSyncCall(int op, long inAddr, int inLen, long outAddr, int outCap) {
        HostSyncCallHandler handler = this.syncCallHandler;
        if (handler == null || inLen < 0 || outCap < 0 || inLen > SYNC_MAX_BYTES || outCap > SYNC_MAX_BYTES) {
            return -1;
        }
        if ((inLen > 0 && inAddr == 0L) || (outCap > 0 && outAddr == 0L)) {
            return -1;
        }
        SyncScratch sc = SYNC_SCRATCH.get();
        if (sc.inUse) {
            return -1;
        }
        sc.inUse = true;
        try {
            byte[] inBuf = inLen == 0 ? EMPTY_BYTES : (inLen <= SYNC_SCRATCH_BYTES ? sc.in : new byte[inLen]);
            byte[] outBuf = outCap == 0 ? EMPTY_BYTES : (outCap <= SYNC_SCRATCH_BYTES ? sc.out : new byte[outCap]);
            if (inLen > 0) {
                MemorySegment.copy(AllMemory.SEGMENT, JAVA_BYTE, inAddr, inBuf, 0, inLen);
            }
            int written = handler.onHostSyncCall(op, inBuf, inLen, outBuf, outCap);
            if (written < 0 || written > outCap) {
                return -1;
            }
            if (written > 0) {
                MemorySegment.copy(outBuf, 0, AllMemory.SEGMENT, JAVA_BYTE, outAddr, written);
            }
            return written;
        } catch (Throwable t) {
            System.err.println("[Marrow] WARN: HOST_SYNC_CALL_ERROR op=" + op + ": " + t);
            return -1;
        } finally {
            sc.inUse = false;
        }
    }

    private static final class AllMemory {
        @SuppressWarnings("restricted")
        static final MemorySegment SEGMENT = MemorySegment.NULL.reinterpret(Long.MAX_VALUE);

        private AllMemory() {}
    }

    // Immutable handle bundle published once per bind() so hot downcalls perform a single volatile
    // read and never observe partially initialized handles during bind() failure or shutdown().
    private record Handles(
        MethodHandle abi,
        MethodHandle init,
        MethodHandle shutdown,
        MethodHandle dispatch,
        MethodHandle resize,
        MethodHandle poll,
        MethodHandle reload,
        MethodHandle mmap,
        MethodHandle query,
        MethodHandle setCfg,
        MethodHandle threadEnter,
        MethodHandle threadLeave,
        MethodHandle lastTrap
    ) {}

    // Bound together or not at all, so a runtime without them reads as "no move worlds".
    private record MoveHandles(
        MethodHandle create,
        MethodHandle free,
        MethodHandle shape,
        MethodHandle section,
        MethodHandle block,
        MethodHandle drop,
        MethodHandle move
    ) {}

    private static final class SlotViewScope {
        final Arena arena = Arena.ofShared();
        final AtomicBoolean closed = new AtomicBoolean();

        void close() {
            if (closed.compareAndSet(false, true)) {
                arena.close();
            }
        }
    }

    private final AtomicBoolean bound = new AtomicBoolean();
    private final AtomicBoolean warnedMissingTls = new AtomicBoolean();
    // Lock order: always `this` before `clotViewLock`; never acquire `this` while holding `clotViewLock`.
    private final Object clotViewLock = new Object();
    private final SlotViewScope[] clotViews = new SlotViewScope[HostCoreRuntime.MAX_CLOT_SLOTS];
    private volatile Handles handles;
    private volatile MoveHandles moves;

    FfmNativeBackend() {}

    static FfmNativeBackend forTest(
        MethodHandle abi,
        MethodHandle shutdown,
        MethodHandle dispatch,
        MethodHandle poll,
        MethodHandle mmap,
        MethodHandle reload,
        MethodHandle query,
        MethodHandle setCfg,
        MethodHandle lastTrap
    ) {
        FfmNativeBackend backend = new FfmNativeBackend();
        backend.handles = new Handles(
            abi, null, shutdown, dispatch, null, poll, reload, mmap, query, setCfg, null, null, lastTrap
        );
        backend.bound.set(true);
        return backend;
    }

    static byte[] copyNativeForTest(long addr, int len) {
        if (len == 0) {
            return EMPTY_BYTES;
        }
        if (addr <= 0L || len < 0 || addr > Long.MAX_VALUE - len) {
            throw new IllegalArgumentException(
                "Invalid native test slice: addr=0x" + Long.toHexString(addr) + " len=" + len
            );
        }
        byte[] out = new byte[len];
        MemorySegment.copy(AllMemory.SEGMENT, JAVA_BYTE, addr, out, 0, len);
        return out;
    }

    @Override
    public String backendName() {
        return "ffm-25";
    }

    @Override
    public long hostCapBit() {
        return HostAbi.HCAP_FFM_25;
    }

    @Override
    @SuppressWarnings("restricted")
    public synchronized boolean bind(String absDllPath) {
        if (bound.get()) {
            return true;
        }
        if (absDllPath == null || absDllPath.isEmpty()) {
            System.err.println("[Marrow] FFM bind skipped: native library path is empty");
            return false;
        }
        try {
            Path path = Path.of(absDllPath).toAbsolutePath();
            SymbolLookup lib = SymbolLookup.libraryLookup(path, Arena.global());
            Linker linker = Linker.nativeLinker();

            // critical(false) is applied strictly to short, lock-free leaf calls with no I/O or
            // upcalls: marrow_abi_version here, plus marrow_move and marrow_move_block in bindMoves.
            // marrow_dispatch and all other marrow_* downcalls intentionally stay non-critical:
            // marrow_dispatch acquires runtime reentrancy/state locks, invokes OpenGL drivers,
            // performs filesystem or clock calls, and executes mod/shader hooks that can run longer
            // than a microsecond leaf call and must allow JVM GC safepoints without stalling threads.
            MethodHandle fnAbi = linker.downcallHandle(
                lib.findOrThrow("marrow_abi_version"),
                FunctionDescriptor.of(JAVA_INT),
                Linker.Option.critical(false)
            );
            MethodHandle fnInit = linker.downcallHandle(
                lib.findOrThrow("marrow_init"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG)
            );
            MethodHandle fnShutdown = linker.downcallHandle(
                lib.findOrThrow("marrow_shutdown"),
                FunctionDescriptor.ofVoid()
            );
            MethodHandle fnDispatch = linker.downcallHandle(
                lib.findOrThrow("marrow_dispatch"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG)
            );
            MethodHandle fnResize = linker.downcallHandle(
                lib.findOrThrow("marrow_on_resize"),
                FunctionDescriptor.ofVoid(JAVA_LONG, JAVA_INT, JAVA_INT)
            );
            MethodHandle fnPoll = linker.downcallHandle(
                lib.findOrThrow("marrow_poll_control"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG)
            );
            MethodHandle fnReload = linker.downcallHandle(
                lib.findOrThrow("marrow_reload_mod"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG)
            );
            MethodHandle fnMmap = linker.downcallHandle(
                lib.findOrThrow("marrow_mmap_clot"),
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG)
            );
            MethodHandle fnQuery = linker.downcallHandle(
                lib.findOrThrow("marrow_query"),
                FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG)
            );
            MethodHandle fnSetCfg = linker.downcallHandle(
                lib.findOrThrow("marrow_set_config"),
                FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG)
            );

            // Optional Blood runtime TLS/trap hooks stay non-critical to remain safepoint-safe.
            MethodHandle fnThreadEnter = bindOptional(
                linker, lib.find("blood_thread_enter"), FunctionDescriptor.of(JAVA_INT)
            );
            MethodHandle fnThreadLeave = bindOptional(
                linker, lib.find("blood_thread_leave"), FunctionDescriptor.ofVoid()
            );
            Optional<MemorySegment> trapSym = lib.find("blood_cdylib_last_trap")
                .or(() -> lib.find("blood_take_last_trap"));
            MethodHandle fnLastTrap = bindOptional(linker, trapSym, FunctionDescriptor.of(JAVA_INT));
            if ((fnThreadEnter == null || fnThreadLeave == null || fnLastTrap == null)
                && warnedMissingTls.compareAndSet(false, true)) {
                System.err.println(
                    "[Marrow] FFM note: optional Blood TLS/trap symbols missing from " + path.getFileName()
                );
            }

            MoveHandles fnMoves = bindMoves(linker, lib);
            this.handles = new Handles(
                fnAbi, fnInit, fnShutdown, fnDispatch, fnResize, fnPoll,
                fnReload, fnMmap, fnQuery, fnSetCfg, fnThreadEnter, fnThreadLeave, fnLastTrap
            );
            this.moves = fnMoves;
            this.bound.set(true);
            return true;
        } catch (Throwable t) {
            handleError("bind(" + absDllPath + ")", t);
            return false;
        }
    }

    @SuppressWarnings("restricted")
    private static MethodHandle bindOptional(
        Linker linker, Optional<MemorySegment> sym, FunctionDescriptor desc
    ) {
        return sym.map(s -> linker.downcallHandle(s, desc)).orElse(null);
    }

    @SuppressWarnings("restricted")
    private static MoveHandles bindMoves(Linker linker, SymbolLookup lib) {
        if (lib.find("marrow_move").isEmpty()) {
            return null;
        }
        // One move, or one block, is a short leaf call: no locks, I/O or upcalls. Those two run many
        // thousands of times a tick, so they skip the thread state change. The others may allocate.
        Linker.Option leaf = Linker.Option.critical(false);
        return new MoveHandles(
            linker.downcallHandle(lib.findOrThrow("marrow_move_new"), FunctionDescriptor.of(JAVA_LONG)),
            linker.downcallHandle(lib.findOrThrow("marrow_move_free"), FunctionDescriptor.ofVoid(JAVA_LONG)),
            linker.downcallHandle(lib.findOrThrow("marrow_move_shape"), FunctionDescriptor.of(
                JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG,
                JAVA_LONG, JAVA_LONG)),
            linker.downcallHandle(lib.findOrThrow("marrow_move_section"), FunctionDescriptor.of(
                JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG, JAVA_LONG)),
            linker.downcallHandle(lib.findOrThrow("marrow_move_block"), FunctionDescriptor.ofVoid(
                JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT), leaf),
            linker.downcallHandle(lib.findOrThrow("marrow_move_drop"), FunctionDescriptor.ofVoid(
                JAVA_LONG, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT)),
            linker.downcallHandle(lib.findOrThrow("marrow_move"), FunctionDescriptor.of(
                JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG), leaf)
        );
    }

    @Override
    public long moveNew() {
        MoveHandles h = this.moves;
        if (h == null) {
            return 0L;
        }
        try {
            return (long) h.create.invokeExact();
        } catch (Throwable t) {
            handleError("moveNew", t);
            return 0L;
        }
    }

    @Override
    public void moveFree(long world) {
        MoveHandles h = this.moves;
        if (h == null) {
            return;
        }
        try {
            h.free.invokeExact(world);
        } catch (Throwable t) {
            handleError("moveFree", t);
        }
    }

    @Override
    public int moveShape(long world, long cutsAddr, int nx, int ny, int nz, long cellsAddr, int cells) {
        MoveHandles h = this.moves;
        if (h == null || world == 0L || cutsAddr == 0L || cellsAddr == 0L
            || nx < 2 || ny < 2 || nz < 2 || cells <= 0) {
            return -1;
        }
        long ys = cutsAddr + 8L * nx;
        long zs = ys + 8L * ny;
        try {
            int rc = (int) h.shape.invokeExact(
                world, cutsAddr, (long) nx, ys, (long) ny, zs, (long) nz, cellsAddr, (long) cells);
            return rc >= 2 ? rc : -1;
        } catch (Throwable t) {
            handleError("moveShape", t);
            return -1;
        }
    }

    @Override
    public boolean moveSection(long world, int dim, int x, int y, int z, long idsAddr, int count) {
        MoveHandles h = this.moves;
        if (h == null || world == 0L || count < 0 || (count > 0 && idsAddr == 0L)) {
            return false;
        }
        try {
            return (int) h.section.invokeExact(
                world, (long) dim, (long) x, (long) y, (long) z, idsAddr, (long) count) == 1;
        } catch (Throwable t) {
            handleError("moveSection", t);
            return false;
        }
    }

    @Override
    public void moveBlock(long world, int dim, int x, int y, int z, int shape) {
        MoveHandles h = this.moves;
        if (h == null) {
            return;
        }
        try {
            h.block.invokeExact(world, dim, x, y, z, shape);
        } catch (Throwable t) {
            handleError("moveBlock", t);
        }
    }

    @Override
    public void moveDrop(long world, int dim, int x, int z, int minY, int maxY) {
        MoveHandles h = this.moves;
        if (h == null) {
            return;
        }
        try {
            h.drop.invokeExact(world, dim, x, z, minY, maxY);
        } catch (Throwable t) {
            handleError("moveDrop", t);
        }
    }

    @Override
    public int move(long world, long addr) {
        MoveHandles h = this.moves;
        if (h == null || world == 0L || addr == 0L) {
            return 0;
        }
        try {
            return (int) h.move.invokeExact(world, addr, 15L);
        } catch (Throwable t) {
            handleError("move", t);
            return 0;
        }
    }

    @Override
    public boolean isBound() {
        return bound.get();
    }

    @Override
    public OffHeapRegion allocAligned(long bytes, long align) {
        if (bytes <= 0L) {
            throw new IllegalArgumentException("bytes must be > 0, got " + bytes);
        }
        if (align <= 0L || (align & (align - 1L)) != 0L) {
            throw new IllegalArgumentException("align must be a positive power of two, got " + align);
        }
        // Arena.global().allocate(long, long) is specified to return zero-initialized native memory
        // and never closes, matching BLD-001 teardown safety.
        MemorySegment seg = Arena.global().allocate(bytes, align);
        return new FfmOffHeapRegion(seg);
    }

    @Override
    public int abiVersion() {
        Handles h = this.handles;
        if (h == null) {
            return -1;
        }
        try {
            return (int) h.abi.invokeExact();
        } catch (Throwable t) {
            handleError("abiVersion", t);
            return -1;
        }
    }

    @Override
    public int init(long frameAddr, long glLoaderAddr) {
        Handles h = this.handles;
        if (h == null) {
            return -1;
        }
        try {
            return (int) h.init.invokeExact(frameAddr, glLoaderAddr);
        } catch (Throwable t) {
            handleError("init", t);
            return -1;
        }
    }

    @Override
    public synchronized void shutdown() {
        if (!bound.compareAndSet(true, false)) {
            return;
        }
        Handles h = this.handles;
        this.handles = null;
        this.moves = null;
        // Close every shared view Arena (JVM handshake) before rt_shutdown() unmaps .clot slots.
        closeAllClotViews();
        if (h == null || h.shutdown == null) {
            return;
        }
        try {
            h.shutdown.invokeExact();
        } catch (Throwable t) {
            handleError("shutdown", t);
        }
    }

    @Override
    public int dispatch(long frameAddr, long hookBit) {
        Handles h = this.handles;
        if (h == null) {
            return 0;
        }
        try {
            return (int) h.dispatch.invokeExact(frameAddr, hookBit);
        } catch (Throwable t) {
            handleError("dispatch", t);
            return 0;
        }
    }

    @Override
    public int pollControl(long frameAddr) {
        Handles h = this.handles;
        if (h == null) {
            return -1;
        }
        try {
            return (int) h.poll.invokeExact(frameAddr);
        } catch (Throwable t) {
            handleError("pollControl", t);
            return -1;
        }
    }

    @Override
    public void onResize(long frameAddr, int width, int height) {
        Handles h = this.handles;
        if (h == null) {
            return;
        }
        try {
            h.resize.invokeExact(frameAddr, width, height);
        } catch (Throwable t) {
            handleError("onResize", t);
        }
    }

    @Override
    public boolean verifiesClotDigest() {
        return true;
    }

    @Override
    public long mmapClot(long slot, String clotPath) {
        Handles h = this.handles;
        if (h == null || slot < 0L || clotPath == null || clotPath.isEmpty()) {
            return -1L;
        }
        synchronized (clotViewLock) {
            if (slot < clotViews.length) {
                closeClotViewLocked((int) slot);
            }
            if (this.handles != h) {
                return -1L;
            }
            try {
                if (clotPath.length() <= SCRATCH_BYTES) {
                    Scratch buf = SCRATCH.get();
                    if (!buf.inUse) {
                        buf.inUse = true;
                        MemorySegment seg = buf.seg;
                        try {
                            int len = tryWriteAscii(clotPath, seg, 0L);
                            if (len >= 0) {
                                return (long) h.mmap.invokeExact(slot, seg.address(), (long) len);
                            }
                            byte[] utf8 = clotPath.getBytes(StandardCharsets.UTF_8);
                            if (utf8.length <= SCRATCH_BYTES) {
                                MemorySegment.copy(utf8, 0, seg, JAVA_BYTE, 0L, utf8.length);
                                return (long) h.mmap.invokeExact(slot, seg.address(), (long) utf8.length);
                            }
                            return invokeOneUtf8Spill(h.mmap, slot, utf8);
                        } finally {
                            buf.inUse = false;
                            Reference.reachabilityFence(seg);
                        }
                    }
                }
                return invokeOneUtf8Spill(h.mmap, slot, clotPath.getBytes(StandardCharsets.UTF_8));
            } catch (Throwable t) {
                handleError("mmapClot", t);
                return -1L;
            }
        }
    }

    @Override
    public ClotSlotView openClotSlotView(int slot) {
        if (slot < 0 || slot >= clotViews.length) {
            throw new IllegalArgumentException("Clot slot out of range: " + slot);
        }
        synchronized (clotViewLock) {
            Handles h = this.handles;
            if (h == null || h.query == null) {
                return null;
            }
            closeClotViewLocked(slot);
            final int want = HostCoreRuntime.CLOT_SLOT_SPANS_BYTES;
            long gen;
            long vfsAddr;
            long vfsLen;
            long vfsElems;
            long arenaAddr;
            long arenaLen;
            long mcntAddr;
            long mcntLen;
            byte[] digest = new byte[Blake3.DIGEST_LEN];
            long got;
            Scratch scratch = SCRATCH.get();
            if (!scratch.inUse && want <= SCRATCH_BYTES) {
                scratch.inUse = true;
                MemorySegment seg = scratch.seg;
                try {
                    got = invokeClotSpansQuery(h.query, slot, seg.address(), want);
                    if (got <= 0L) {
                        return null;
                    }
                    if (got != want) {
                        throw new IllegalArgumentException("Unexpected QUERY_CLOT_SLOT_SPANS length: " + got);
                    }
                    gen = seg.get(LONG_LE, 0L);
                    vfsAddr = seg.get(LONG_LE, 8L);
                    vfsLen = seg.get(LONG_LE, 16L);
                    vfsElems = seg.get(LONG_LE, 24L);
                    arenaAddr = seg.get(LONG_LE, 32L);
                    arenaLen = seg.get(LONG_LE, 40L);
                    mcntAddr = seg.get(LONG_LE, 48L);
                    mcntLen = seg.get(LONG_LE, 56L);
                    MemorySegment.copy(seg, JAVA_BYTE, 64L, digest, 0, Blake3.DIGEST_LEN);
                } finally {
                    scratch.inUse = false;
                    Reference.reachabilityFence(seg);
                }
            } else {
                try (Arena tmp = Arena.ofConfined()) {
                    MemorySegment seg = tmp.allocate(want, 8L);
                    got = invokeClotSpansQuery(h.query, slot, seg.address(), want);
                    if (got <= 0L) {
                        return null;
                    }
                    if (got != want) {
                        throw new IllegalArgumentException("Unexpected QUERY_CLOT_SLOT_SPANS length: " + got);
                    }
                    gen = seg.get(LONG_LE, 0L);
                    vfsAddr = seg.get(LONG_LE, 8L);
                    vfsLen = seg.get(LONG_LE, 16L);
                    vfsElems = seg.get(LONG_LE, 24L);
                    arenaAddr = seg.get(LONG_LE, 32L);
                    arenaLen = seg.get(LONG_LE, 40L);
                    mcntAddr = seg.get(LONG_LE, 48L);
                    mcntLen = seg.get(LONG_LE, 56L);
                    MemorySegment.copy(seg, JAVA_BYTE, 64L, digest, 0, Blake3.DIGEST_LEN);
                }
            }
            if (gen == 0L) {
                throw new IllegalArgumentException("QUERY_CLOT_SLOT_SPANS returned zero generation for slot " + slot);
            }
            validateNativeSpan("SECT_ASSET_VFS", vfsAddr, vfsLen, VirtualPackV2.MAX_SECTION_BYTES);
            if (vfsLen == 0L) {
                if (vfsElems != 0L) {
                    throw new IllegalArgumentException("Empty SECT_ASSET_VFS has non-zero elemCount: " + vfsElems);
                }
            } else {
                if (vfsElems <= 0L
                    || vfsElems > VirtualPackV2.MAX_SECTION_BYTES / VirtualPackV2.ASSET_ENTRY_STRIDE
                    || vfsElems * VirtualPackV2.ASSET_ENTRY_STRIDE != vfsLen) {
                    throw new IllegalArgumentException(
                        "Malformed SECT_ASSET_VFS: elemCount=" + vfsElems + " byteLen=" + vfsLen
                    );
                }
                if (arenaLen == 0L) {
                    throw new IllegalArgumentException("Non-empty SECT_ASSET_VFS requires SECT_DATA_ARENA");
                }
                validateNativeSpan("SECT_DATA_ARENA", arenaAddr, arenaLen, VirtualPackV2.MAX_ARENA_LOAD_BYTES);
            }
            boolean wrapMcnt = false;
            if (mcntLen != 0L) {
                validateNativeSpan("SECT_CONTENT_DEFS", mcntAddr, mcntLen, Long.MAX_VALUE);
                wrapMcnt = mcntLen >= ItemDef88.MCNT_HEADER_AND_DIR_BYTES
                    && mcntLen <= VirtualPackV2.MAX_SECTION_BYTES;
            } else if (mcntAddr != 0L) {
                throw new IllegalArgumentException("Empty SECT_CONTENT_DEFS has non-zero address");
            }
            if (vfsLen == 0L && !wrapMcnt) {
                return new ClotSlotView(gen, null, 0L, null, null, digest, null);
            }
            SlotViewScope scope = new SlotViewScope();
            OffHeapRegion vfsReg = null;
            OffHeapRegion arenaReg = null;
            OffHeapRegion mcntReg = null;
            try {
                if (vfsLen > 0L) {
                    vfsReg = wrapReadOnly(vfsAddr, vfsLen, scope.arena);
                    arenaReg = wrapReadOnly(arenaAddr, arenaLen, scope.arena);
                }
                if (wrapMcnt) {
                    mcntReg = wrapReadOnly(mcntAddr, mcntLen, scope.arena);
                }
            } catch (RuntimeException ex) {
                scope.close();
                throw ex;
            }
            clotViews[slot] = scope;
            return new ClotSlotView(
                gen,
                vfsReg,
                vfsElems,
                arenaReg,
                mcntReg,
                digest,
                () -> releaseClotView(slot, scope)
            );
        }
    }

    private static long invokeClotSpansQuery(MethodHandle fnQuery, int slot, long outAddr, int outCap) {
        try {
            return (long) fnQuery.invokeExact(
                HostCoreRuntime.QUERY_CLOT_SLOT_SPANS, (long) slot, outAddr, (long) outCap
            );
        } catch (Throwable t) {
            handleError("openClotSlotView", t);
            return -1L;
        }
    }

    private static void validateNativeSpan(String name, long addr, long len, long maxLen) {
        if (len == 0L) {
            if (addr != 0L) {
                throw new IllegalArgumentException("Empty " + name + " has non-zero address");
            }
            return;
        }
        if (addr == 0L) {
            throw new IllegalArgumentException(name + " has null address with len=" + len);
        }
        if (len < 0L || len > maxLen) {
            throw new IllegalArgumentException(name + " length out of range (max " + maxLen + "): " + len);
        }
        if (Long.compareUnsigned(len - 1L, -1L - addr) > 0) {
            throw new IllegalArgumentException(name + " address range overflows 64 bits");
        }
    }

    @SuppressWarnings("restricted")
    static OffHeapRegion wrapReadOnly(long addr, long len, Arena scope) {
        MemorySegment seg = MemorySegment.ofAddress(addr).reinterpret(len, scope, null).asReadOnly();
        return new FfmOffHeapRegion(seg);
    }

    private void releaseClotView(int slot, SlotViewScope expected) {
        synchronized (clotViewLock) {
            if (clotViews[slot] == expected) {
                clotViews[slot] = null;
            }
            // Close inside clotViewLock so shutdown()/mmapClot() cannot unmap before the handshake completes.
            expected.close();
        }
    }

    private void closeClotViewLocked(int slot) {
        SlotViewScope prev = clotViews[slot];
        if (prev != null) {
            clotViews[slot] = null;
            prev.close();
        }
    }

    private void closeAllClotViews() {
        RuntimeException first = null;
        synchronized (clotViewLock) {
            for (int i = 0; i < clotViews.length; i++) {
                SlotViewScope prev = clotViews[i];
                if (prev != null) {
                    clotViews[i] = null;
                    try {
                        prev.close();
                    } catch (RuntimeException ex) {
                        if (first == null) {
                            first = ex;
                        }
                    }
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }

    private static long invokeOneUtf8Spill(MethodHandle fn, long slot, byte[] utf8) throws Throwable {
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment seg = tmp.allocateFrom(JAVA_BYTE, utf8);
            return (long) fn.invokeExact(slot, seg.address(), (long) utf8.length);
        }
    }

    @Override
    public int reloadMod(long slot, String dllPath, String shadowDir) {
        Handles h = this.handles;
        if (h == null || slot < 0L || dllPath == null || dllPath.isEmpty()) {
            return -1;
        }
        return invokeTwoUtf8("reloadMod", h.reload, slot, dllPath, shadowDir);
    }

    @Override
    public int setConfig(long flags, String key, String val) {
        Handles h = this.handles;
        if (h == null || key == null || key.isEmpty()) {
            return -1;
        }
        int clotSlot = HostCoreRuntime.parseClotPathConfigSlot(key);
        if (clotSlot >= 0) {
            synchronized (clotViewLock) {
                closeClotViewLocked(clotSlot);
                if (this.handles != h) {
                    return -1;
                }
                return invokeTwoUtf8("setConfig", h.setCfg, flags, key, val);
            }
        }
        return invokeTwoUtf8("setConfig", h.setCfg, flags, key, val);
    }

    private volatile HostQueryCodec.Handler hostQueryHandler;
    private volatile long hostQueryStubAddr;
    private final Object hostQueryStubLock = new Object();

    @Override
    @SuppressWarnings("restricted")
    public long installHostQueryHandler(HostQueryCodec.Handler handler) {
        this.hostQueryHandler = handler;
        if (handler == null) {
            return 0L;
        }
        long existing = this.hostQueryStubAddr;
        if (existing != 0L) {
            return existing;
        }
        synchronized (hostQueryStubLock) {
            if (this.hostQueryStubAddr != 0L) {
                return this.hostQueryStubAddr;
            }
            try {
                MethodHandle mh = java.lang.invoke.MethodHandles.lookup().bind(
                    this,
                    "invokeHostQueryUpcall",
                    java.lang.invoke.MethodType.methodType(
                        long.class, int.class, long.class, int.class, long.class, int.class)
                );
                FunctionDescriptor desc = FunctionDescriptor.of(
                    JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT);
                // Bound in Arena.global() so the stub remains valid for the lifetime of the
                // never-unloaded Blood cdylib (BLD-001).
                MemorySegment stub = Linker.nativeLinker().upcallStub(mh, desc, Arena.global());
                this.hostQueryStubAddr = stub.address();
                return this.hostQueryStubAddr;
            } catch (Throwable t) {
                handleError("installHostQueryHandler", t);
                return 0L;
            }
        }
    }

    @SuppressWarnings({"unused", "restricted"})
    private long invokeHostQueryUpcall(int op, long inPtr, int inLen, long outPtr, int outCap) {
        try {
            HostQueryCodec.Handler handler = this.hostQueryHandler;
            if (handler == null) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            if (inLen < 0 || inLen > HostQueryCodec.MAX_BUFFER_BYTES
                || outCap < 0 || outCap > HostQueryCodec.MAX_BUFFER_BYTES
                || (inLen > 0 && inPtr == 0L)
                || (outCap > 0 && outPtr == 0L)) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            byte[] in = inLen == 0 ? EMPTY_BYTES : new byte[inLen];
            if (inLen > 0) {
                MemorySegment inSeg = MemorySegment.ofAddress(inPtr).reinterpret(inLen);
                MemorySegment.copy(inSeg, JAVA_BYTE, 0L, in, 0, inLen);
            }
            byte[] out = outCap == 0 ? EMPTY_BYTES : new byte[outCap];
            long rc = handler.handle(op, in, out);
            if (rc > 0L) {
                if (rc > outCap) {
                    return HostQueryCodec.ERR_NOT_FOUND;
                }
                int n = (int) rc;
                MemorySegment outSeg = MemorySegment.ofAddress(outPtr).reinterpret(n);
                MemorySegment.copy(out, 0, outSeg, JAVA_BYTE, 0L, n);
            }
            return rc;
        } catch (Throwable t) {
            // Never let an exception unwind across a JDK FFM upcall (would terminate the JVM).
            handleError("hostQueryUpcall(op=" + op + ")", t);
            return HostQueryCodec.ERR_NOT_FOUND;
        }
    }

    @Override
    public int setConfigBytes(long flags, String key, byte[] val) {
        Handles h = this.handles;
        if (h == null || key == null || key.isEmpty()) {
            return -1;
        }
        int clotSlot = HostCoreRuntime.parseClotPathConfigSlot(key);
        if (clotSlot >= 0) {
            synchronized (clotViewLock) {
                closeClotViewLocked(clotSlot);
                if (this.handles != h) {
                    return -1;
                }
                return setConfigBytesInner(h, flags, key, val);
            }
        }
        return setConfigBytesInner(h, flags, key, val);
    }

    private static int setConfigBytesInner(Handles h, long flags, String key, byte[] val) {
        byte[] b2 = (val == null || val.length == 0) ? EMPTY_BYTES : val;
        try {
            if ((long) key.length() + (long) b2.length <= SCRATCH_BYTES) {
                Scratch buf = SCRATCH.get();
                if (!buf.inUse) {
                    buf.inUse = true;
                    MemorySegment seg = buf.seg;
                    try {
                        int len1 = tryWriteAscii(key, seg, 0L);
                        if (len1 >= 0) {
                            long base = seg.address();
                            long p1 = len1 == 0 ? 0L : base;
                            long p2 = b2.length == 0 ? 0L : base + len1;
                            if (b2.length > 0) {
                                MemorySegment.copy(b2, 0, seg, JAVA_BYTE, len1, b2.length);
                            }
                            return (int) h.setCfg.invokeExact(flags, p1, (long) len1, p2, (long) b2.length);
                        }
                        byte[] b1 = key.getBytes(StandardCharsets.UTF_8);
                        if ((long) b1.length + (long) b2.length <= SCRATCH_BYTES) {
                            long base = seg.address();
                            long p1 = b1.length == 0 ? 0L : base;
                            long p2 = b2.length == 0 ? 0L : base + b1.length;
                            if (b1.length > 0) {
                                MemorySegment.copy(b1, 0, seg, JAVA_BYTE, 0L, b1.length);
                            }
                            if (b2.length > 0) {
                                MemorySegment.copy(b2, 0, seg, JAVA_BYTE, b1.length, b2.length);
                            }
                            return (int) h.setCfg.invokeExact(flags, p1, (long) b1.length, p2, (long) b2.length);
                        }
                        return invokeTwoUtf8Spill(h.setCfg, flags, b1, b2);
                    } finally {
                        buf.inUse = false;
                        Reference.reachabilityFence(seg);
                    }
                }
            }
            return invokeTwoUtf8Spill(h.setCfg, flags, key.getBytes(StandardCharsets.UTF_8), b2);
        } catch (Throwable t) {
            handleError("setConfigBytes", t);
            return -1;
        }
    }

    private static int invokeTwoUtf8(String op, MethodHandle fn, long first, String s1, String s2) {
        int n1 = s1.length();
        int n2 = (s2 == null) ? 0 : s2.length();
        try {
            if ((long) n1 + (long) n2 <= SCRATCH_BYTES) {
                Scratch buf = SCRATCH.get();
                if (!buf.inUse) {
                    buf.inUse = true;
                    MemorySegment seg = buf.seg;
                    try {
                        int len1 = tryWriteAscii(s1, seg, 0L);
                        if (len1 >= 0) {
                            int len2 = (n2 == 0) ? 0 : tryWriteAscii(s2, seg, len1);
                            if (len2 >= 0) {
                                long base = seg.address();
                                long p1 = len1 == 0 ? 0L : base;
                                long p2 = len2 == 0 ? 0L : base + len1;
                                return (int) fn.invokeExact(first, p1, (long) len1, p2, (long) len2);
                            }
                        }
                        byte[] b1 = s1.getBytes(StandardCharsets.UTF_8);
                        byte[] b2 = (n2 == 0) ? EMPTY_BYTES : s2.getBytes(StandardCharsets.UTF_8);
                        long need = (long) b1.length + (long) b2.length;
                        if (need <= SCRATCH_BYTES) {
                            long base = seg.address();
                            long p1 = b1.length == 0 ? 0L : base;
                            long p2 = b2.length == 0 ? 0L : base + b1.length;
                            if (b1.length > 0) {
                                MemorySegment.copy(b1, 0, seg, JAVA_BYTE, 0L, b1.length);
                            }
                            if (b2.length > 0) {
                                MemorySegment.copy(b2, 0, seg, JAVA_BYTE, b1.length, b2.length);
                            }
                            return (int) fn.invokeExact(first, p1, (long) b1.length, p2, (long) b2.length);
                        }
                        return invokeTwoUtf8Spill(fn, first, b1, b2);
                    } finally {
                        buf.inUse = false;
                        Reference.reachabilityFence(seg);
                    }
                }
            }
            byte[] b1 = s1.getBytes(StandardCharsets.UTF_8);
            byte[] b2 = (n2 == 0) ? EMPTY_BYTES : s2.getBytes(StandardCharsets.UTF_8);
            return invokeTwoUtf8Spill(fn, first, b1, b2);
        } catch (Throwable t) {
            handleError(op, t);
            return -1;
        }
    }

    private static int invokeTwoUtf8Spill(MethodHandle fn, long first, byte[] b1, byte[] b2) throws Throwable {
        try (Arena tmp = Arena.ofConfined()) {
            MemorySegment m1 = b1.length == 0 ? MemorySegment.NULL : tmp.allocateFrom(JAVA_BYTE, b1);
            MemorySegment m2 = b2.length == 0 ? MemorySegment.NULL : tmp.allocateFrom(JAVA_BYTE, b2);
            return (int) fn.invokeExact(first, m1.address(), (long) b1.length, m2.address(), (long) b2.length);
        }
    }

    // Writes 7-bit ASCII characters directly into dst with zero allocation, or returns -1 on any
    // non-ASCII code unit so callers fall back to StandardCharsets.UTF_8 (preserving surrogate rules).
    private static int tryWriteAscii(String s, MemorySegment dst, long offset) {
        int n = s.length();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c > 0x7F) {
                return -1;
            }
            dst.set(JAVA_BYTE, offset + i, (byte) c);
        }
        return n;
    }

    @Override
    public long query(long kind, long arg, long outAddr, long outCap) {
        Handles h = this.handles;
        if (h == null) {
            return -1L;
        }
        try {
            return (long) h.query.invokeExact(kind, arg, outAddr, outCap);
        } catch (Throwable t) {
            handleError("query", t);
            return -1L;
        }
    }

    @Override
    public int threadEnter() {
        Handles h = this.handles;
        if (h == null || h.threadEnter == null) {
            return 0;
        }
        try {
            return (int) h.threadEnter.invokeExact();
        } catch (Throwable t) {
            handleError("threadEnter", t);
            return -1;
        }
    }

    @Override
    public void threadLeave() {
        Handles h = this.handles;
        if (h == null || h.threadLeave == null) {
            return;
        }
        try {
            h.threadLeave.invokeExact();
        } catch (Throwable t) {
            handleError("threadLeave", t);
        }
    }

    @Override
    public int lastTrap() {
        Handles h = this.handles;
        if (h == null || h.lastTrap == null) {
            return 0;
        }
        try {
            return (int) h.lastTrap.invokeExact();
        } catch (Throwable t) {
            handleError("lastTrap", t);
            return -1;
        }
    }

    @Override
    public void releaseFence() {
        VarHandle.releaseFence();
    }

    @Override
    public void acquireFence() {
        VarHandle.acquireFence();
    }

    @Override
    public long loadLongAcquire(long addr) {
        checkAlignedNativeAddr(addr);
        return (long) VH_LONG_ALIGNED_LE.getAcquire(AllMemory.SEGMENT, addr);
    }

    @Override
    public void storeLongRelease(long addr, long value) {
        checkAlignedNativeAddr(addr);
        VH_LONG_ALIGNED_LE.setRelease(AllMemory.SEGMENT, addr, value);
    }

    private static void checkAlignedNativeAddr(long addr) {
        if (addr <= 0L || addr > Long.MAX_VALUE - Long.BYTES || (addr & 7L) != 0L) {
            throw new IllegalArgumentException(
                "Native cursor address must be in (0, Long.MAX_VALUE - 8] and 8-byte aligned: 0x"
                    + Long.toHexString(addr)
            );
        }
    }

    private static void handleError(String op, Throwable t) {
        if (t instanceof VirtualMachineError err) {
            throw err;
        }
        System.err.println("[Marrow] FFM " + op + " failed: " + t);
    }

    private static final class FfmOffHeapRegion implements OffHeapRegion {
        private final MemorySegment seg;

        FfmOffHeapRegion(MemorySegment seg) {
            this.seg = seg;
        }

        private void checkBounds(long offset, long len) {
            long size = seg.byteSize();
            if (offset < 0L || len < 0L || offset > size || len > (size - offset)) {
                throw new IndexOutOfBoundsException(
                    "OffHeapRegion bounds exceeded: offset=" + offset + " len=" + len + " size=" + size
                );
            }
        }

        private static void checkArrayBounds(byte[] arr, int off, int len) {
            if (arr == null || off < 0 || len < 0 || off > arr.length - len) {
                throw new IndexOutOfBoundsException("Byte array bounds exceeded: off=" + off + " len=" + len);
            }
        }

        @Override
        public long address() {
            return seg.address();
        }

        @Override
        public long byteSize() {
            return seg.byteSize();
        }

        @Override
        public boolean isClosed() {
            return !seg.scope().isAlive();
        }

        @Override
        public byte getByte(long offset) {
            return seg.get(JAVA_BYTE, offset);
        }

        @Override
        public short getShort(long offset) {
            return seg.get(SHORT_LE, offset);
        }

        @Override
        public int getInt(long offset) {
            return seg.get(INT_LE, offset);
        }

        @Override
        public long getLong(long offset) {
            return seg.get(LONG_LE, offset);
        }

        @Override
        public float getFloat(long offset) {
            return seg.get(FLOAT_LE, offset);
        }

        @Override
        public double getDouble(long offset) {
            return seg.get(DOUBLE_LE, offset);
        }

        @Override
        public void putByte(long offset, byte value) {
            seg.set(JAVA_BYTE, offset, value);
        }

        @Override
        public void putShort(long offset, short value) {
            seg.set(SHORT_LE, offset, value);
        }

        @Override
        public void putInt(long offset, int value) {
            seg.set(INT_LE, offset, value);
        }

        @Override
        public void putLong(long offset, long value) {
            seg.set(LONG_LE, offset, value);
        }

        @Override
        public void putFloat(long offset, float value) {
            seg.set(FLOAT_LE, offset, value);
        }

        @Override
        public void putDouble(long offset, double value) {
            seg.set(DOUBLE_LE, offset, value);
        }

        @Override
        public void getBytes(long offset, byte[] dst, int dstOff, int len) {
            checkArrayBounds(dst, dstOff, len);
            checkBounds(offset, len);
            if (len > 0) {
                MemorySegment.copy(seg, JAVA_BYTE, offset, dst, dstOff, len);
            }
        }

        @Override
        public void putBytes(long offset, byte[] src, int srcOff, int len) {
            checkArrayBounds(src, srcOff, len);
            checkBounds(offset, len);
            if (len > 0) {
                MemorySegment.copy(src, srcOff, seg, JAVA_BYTE, offset, len);
            }
        }

        @Override
        public long loadLongAcquire(long offset) {
            checkBounds(offset, Long.BYTES);
            if ((offset & 7L) != 0L) {
                throw new IllegalArgumentException("loadLongAcquire offset must be 8-byte aligned: " + offset);
            }
            return (long) VH_LONG_ALIGNED_LE.getAcquire(seg, offset);
        }

        @Override
        public void storeLongRelease(long offset, long value) {
            checkBounds(offset, Long.BYTES);
            if ((offset & 7L) != 0L) {
                throw new IllegalArgumentException("storeLongRelease offset must be 8-byte aligned: " + offset);
            }
            VH_LONG_ALIGNED_LE.setRelease(seg, offset, value);
        }

        @Override
        public void fillZero(long offset, long len) {
            checkBounds(offset, len);
            if (len == 0L) {
                return;
            }
            if (offset == 0L && len == seg.byteSize()) {
                seg.fill((byte) 0);
            } else {
                seg.asSlice(offset, len).fill((byte) 0);
            }
        }
    }
}
