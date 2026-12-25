package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.OffHeapRegion;
import java.util.WeakHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.redstone.InstantNeighborUpdater;
import net.minecraft.world.level.redstone.Orientation;

/**
 * Server-side {@code RWE1} v1 batched vanilla {@link RedstoneWireBlock} evaluator bridge
 * ({@link HostCoreRuntime#EXT_HOOK_ID_REDSTONE_WIRE}).
 *
 * <p>Common/dedicated-server safe: imports zero {@code net.minecraft.client.*} classes.
 * When no mod owns the handler ({@code activeModeFlags == 0}), every hook returns after a
 * single volatile load with zero FFM crossings and zero allocations.
 *
 * <p>Batched 24-byte {@code WireOp} streams drain in a Java-side pump loop <em>after</em>
 * {@code marrow_dispatch} returns ({@code nativeDispatchDepth == 0}), so synchronous nested
 * {@link RedstoneWireBlock} events (pistons, BUDs, breaking dust, instant wire) and other
 * mods' hooks execute without triggering {@code HOOK_REENTRY_SKIPPED}.
 */
public final class Mc264RedstoneWire {
    private static final int MAX_PUMP_ROUNDS = 65_536;
    private static final int WORLD_HORIZ_LIMIT = 30_000_000;
    private static final int NO_OWNER = -1;

    private static final byte LUT_AIR = 1;
    private static final byte LUT_WIRE = 2;
    private static final byte LUT_SIGNAL_SOURCE = 4;
    private static final byte LUT_HOPPER = 8;

    /** Mirrored exclusive handler mode flags ({@code RWE_MODE_*}); {@code 0} means vanilla fast path. */
    private static volatile int activeModeFlags;
    /** Mirrored exclusive owning mod slot, or {@link #NO_OWNER}. */
    private static volatile int activeOwnerSlot = NO_OWNER;
    /** Thread whose immediately following {@code RedstoneWireBlock.updatePowerStrength} call should be skipped. */
    private static volatile Thread skipUpdateThread;
    /** Lazily populated static-flags LUT indexed by {@code Block.getId(state)}. */
    private static volatile byte[] staticFlagsLut;

    /** Per-level pump state (accessed strictly on the server thread). */
    private static final WeakHashMap<ServerLevel, PumpState> PUMPS = new WeakHashMap<>();
    /** Currently draining pump on the server thread, or {@code null}. */
    private static PumpState activePump;

    /**
     * Lazy holder so {@link #reset()} and {@code <clinit>} never trigger {@code Direction.<clinit>}
     * (which pulls in {@code ExtraCodecs} / {@code commons-lang3}) before Minecraft bootstraps.
     */
    private static final class McHolder {
        static final Direction[] DIRS = {
            Direction.DOWN,
            Direction.UP,
            Direction.NORTH,
            Direction.SOUTH,
            Direction.WEST,
            Direction.EAST,
        };
        static final ProbeCursor SERVER_CURSOR = new ProbeCursor();
    }

    private Mc264RedstoneWire() {}

    private static final class PumpState {
        final ServerLevel level;
        final InstantNeighborUpdater updater;
        boolean active;
        boolean batchInterrupted;
        int currentOpIdx;
        long lastWirePos64;
        BlockState lastWireState;

        PumpState(ServerLevel level) {
            this.level = level;
            this.updater = new InstantNeighborUpdater(level);
        }

        void clearRun() {
            this.active = false;
            this.batchInterrupted = false;
            this.currentOpIdx = 0;
            this.lastWirePos64 = 0L;
            this.lastWireState = null;
        }
    }

    private static final class ProbeCursor {
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        final BlockPos.MutableBlockPos below = new BlockPos.MutableBlockPos();
        boolean hasChunk;
        int lastCx;
        int lastCz;
        ChunkAccess lastChunk;
        int lastSecIdx = Integer.MIN_VALUE;
        LevelChunkSection lastSec;

        void reset() {
            this.hasChunk = false;
            this.lastChunk = null;
            this.lastSecIdx = Integer.MIN_VALUE;
            this.lastSec = null;
        }

        ChunkAccess chunkAt(ServerLevel level, ServerChunkCache src, int cx, int cz) {
            if (hasChunk && cx == lastCx && cz == lastCz) {
                return lastChunk;
            }
            LevelChunk now = src.getChunkNow(cx, cz);
            ChunkAccess ch = now != null ? now : level.getChunk(cx, cz, ChunkStatus.FULL, false);
            this.hasChunk = true;
            this.lastCx = cx;
            this.lastCz = cz;
            this.lastChunk = ch;
            this.lastSecIdx = Integer.MIN_VALUE;
            this.lastSec = null;
            return ch;
        }

        LevelChunkSection sectionAt(ChunkAccess ch, int secIdx) {
            if (secIdx == lastSecIdx) {
                return lastSec;
            }
            LevelChunkSection[] secs = ch.getSections();
            LevelChunkSection sec = (secIdx >= 0 && secIdx < secs.length) ? secs[secIdx] : null;
            this.lastSecIdx = secIdx;
            this.lastSec = sec;
            return sec;
        }
    }

    /** Returns the currently mirrored {@code RWE_MODE_*} flags (for tests and diagnostics). */
    public static int activeModeFlags() {
        return activeModeFlags;
    }

    /** Returns the currently mirrored owning mod slot, or {@code -1} when unclaimed. */
    public static int activeOwnerSlot() {
        return activeOwnerSlot;
    }

    /** Immediately resets the handler to vanilla (thread-safe). */
    public static void reset() {
        activeModeFlags = 0;
        activeOwnerSlot = NO_OWNER;
        skipUpdateThread = null;
        synchronized (PUMPS) {
            PUMPS.clear();
        }
    }

    /** Package-private test hook to set mode flags directly without a live native backend. */
    static void setModeForTest(int ownerSlot, int flags) {
        activeOwnerSlot = flags == 0 ? NO_OWNER : ownerSlot;
        activeModeFlags = flags & HostCallCodec.RWE_MODE_MASK;
    }

    /** Package-private test hook to arm {@link #consumeSkipUpdatePowerStrength} on the current thread. */
    static void armSkipForTest() {
        skipUpdateThread = Thread.currentThread();
    }

    /**
     * Handles {@code HC_REDSTONE_WIRE_*} synchronous FFM calls ({@code 120..122}).
     */
    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_REDSTONE_WIRE_PROBE_BOX -> hcProbeBox(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_REDSTONE_WIRE_PROBE_BATCH -> hcProbeBatch(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_REDSTONE_WIRE_SET_MODE -> hcSetMode(ad, in, inLen, out, outCap);
            default -> Mc264BlockEntityNbt.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    private static int hcSetMode(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 16) return HostCallCodec.HC_ERR_TOO_SMALL;
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int flags = HostCallCodec.getLe32(in, 4);
        if ((flags & ~HostCallCodec.RWE_MODE_MASK) != 0) {
            HostCallCodec.putLe32(out, 0, 0);
            HostCallCodec.putLe32(out, 4, 0);
            HostCallCodec.putLe64(out, 8, 0L);
            return 16;
        }
        if (flags == 0) {
            activeModeFlags = 0;
            activeOwnerSlot = NO_OWNER;
            HostCallCodec.putLe32(out, 0, 1);
            HostCallCodec.putLe32(out, 4, 0);
            HostCallCodec.putLe64(out, 8, 0L);
            return 16;
        }
        long addr = 0L;
        if (ad != null) {
            HostCoreRuntime rt = ad.runtime();
            if (rt != null) {
                OffHeapRegion reg = rt.ensureRedstoneWireRegion(false);
                if (reg == null) {
                    HostCallCodec.putLe32(out, 0, 0);
                    HostCallCodec.putLe32(out, 4, 0);
                    HostCallCodec.putLe64(out, 8, 0L);
                    return 16;
                }
                addr = reg.address();
            }
        }
        activeOwnerSlot = ownerSlot;
        activeModeFlags = flags;
        HostCallCodec.putLe32(out, 0, 1);
        HostCallCodec.putLe32(out, 4, 0);
        HostCallCodec.putLe64(out, 8, addr);
        return 16;
    }

    private static int hcProbeBox(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 24) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 16) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe64(out, 0, -1L);
        HostCallCodec.putLe64(out, 8, 0L);
        if (ad == null) return 16;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return 16;
        int dim = HostCallCodec.getLe32(in, 0);
        int minX = HostCallCodec.getLe32(in, 4);
        int minY = HostCallCodec.getLe32(in, 8);
        int minZ = HostCallCodec.getLe32(in, 12);
        int sx = (in[16] & 0xFF) | ((in[17] & 0xFF) << 8);
        int sy = (in[18] & 0xFF) | ((in[19] & 0xFF) << 8);
        int sz = (in[20] & 0xFF) | ((in[21] & 0xFF) << 8);
        long count = (long) sx * (long) sy * (long) sz;
        if (count > HostCallCodec.RWE_PROBE_BOX_MAX_CELLS) return 16;
        ServerLevel level = ad.levelForDim(dim);
        if (level == null) return 16;
        OffHeapRegion reg = ad.runtime().ensureRedstoneWireRegion(false);
        if (reg == null) return 16;
        HostCallCodec.putLe64(out, 8, reg.address());
        if (count > 0L) {
            fillProbeBox(level, reg, HostCallCodec.RWE_PROBE_OFF, minX, minY, minZ, sx, sy, sz);
        }
        HostCallCodec.putLe64(out, 0, count);
        return 16;
    }

    private static int hcProbeBatch(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 16) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe64(out, 0, -1L);
        HostCallCodec.putLe64(out, 8, 0L);
        if (ad == null) return 16;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return 16;
        int dim = HostCallCodec.getLe32(in, 0);
        int count = HostCallCodec.getLe32(in, 4);
        if (count < 0 || count > HostCallCodec.RWE_PROBE_BATCH_MAX_CELLS) return 16;
        OffHeapRegion reg = ad.runtime().ensureRedstoneWireRegion(false);
        if (reg == null) return 16;
        HostCallCodec.putLe64(out, 8, reg.address());
        if (count == 0) {
            HostCallCodec.putLe64(out, 0, 0L);
            return 16;
        }
        ServerLevel level = ad.levelForDim(dim);
        if (level == null) return 16;
        byte[] lut = ensureStaticFlagsLut();
        ServerChunkCache src = level.getChunkSource();
        int lvlMinY = level.getMinY();
        int lvlMaxY = level.getMaxY();
        ProbeCursor cur = McHolder.SERVER_CURSOR;
        cur.reset();
        try {
            for (int i = 0; i < count; i++) {
                long key = reg.getLongLE(HostCallCodec.RWE_PROBE_OFF + ((long) i << 3));
                int x = BlockPos.getX(key);
                int y = BlockPos.getY(key);
                int z = BlockPos.getZ(key);
                long packed = sampleCell(level, src, cur, lut, lvlMinY, lvlMaxY, x, y, z);
                reg.putLongLE(HostCallCodec.RWE_PROBE_BATCH_OUT_OFF + ((long) i << 3), packed);
            }
        } finally {
            cur.reset();
        }
        HostCallCodec.putLe64(out, 0, count);
        return 16;
    }

    // -------------------------------------------------------------------------
    // Mc264Hooks entrypoints (1 volatile load, 0 FFM crossings when disabled)
    // -------------------------------------------------------------------------

    /** Hook target right before {@code updatePowerStrength} in {@code RedstoneWireBlock.onPlace}. */
    public static void onWireAdded(Level level, BlockPos pos, BlockState state) {
        if ((activeModeFlags & HostCallCodec.RWE_MODE_ENABLED) == 0) return;
        if (!(level instanceof ServerLevel sl)) return;
        if (handleWireEvent(sl, HostCallCodec.RWE_EV_ADDED, pos, state, null)) {
            skipUpdateThread = Thread.currentThread();
        }
    }

    /** Hook target right before {@code updatePowerStrength} in {@code RedstoneWireBlock.affectNeighborsAfterRemoval}. */
    public static void onWireRemoved(ServerLevel level, BlockPos pos, BlockState state) {
        if ((activeModeFlags & HostCallCodec.RWE_MODE_ENABLED) == 0) return;
        if (level == null) return;
        if (handleWireEvent(level, HostCallCodec.RWE_EV_REMOVED, pos, state, null)) {
            skipUpdateThread = Thread.currentThread();
        }
    }

    /** {@code HEAD_VETO} on {@code RedstoneWireBlock.updatePowerStrength}. */
    public static boolean consumeSkipUpdatePowerStrength(Level level) {
        Thread t = skipUpdateThread;
        if (t == null || t != Thread.currentThread()) return false;
        skipUpdateThread = null;
        return true;
    }

    /** {@code HEAD_VETO} on {@code RedstoneWireBlock.neighborChanged} (before {@code canSurvive}/{@code dropResources}). */
    public static boolean onWireUpdated(Level level, BlockPos pos, BlockState state, Orientation orientation) {
        if ((activeModeFlags & HostCallCodec.RWE_MODE_ENABLED) == 0) return false;
        if (!(level instanceof ServerLevel sl)) return false;
        return handleWireEvent(sl, HostCallCodec.RWE_EV_UPDATED, pos, state, orientation);
    }

    /** {@code TAIL_FILTER_RETURN} on {@code ExperimentalRedstoneUtils.initialOrientation}. */
    public static Orientation filterInitialOrientation(Orientation ret, Level level, Direction front) {
        if (ret != null && front == null
            && (activeModeFlags & HostCallCodec.RWE_MODE_DETERMINISTIC_ORIENTATION) != 0
            && (level == null || !level.isClientSide())) {
            return ret.withFront(Direction.WEST);
        }
        return ret;
    }

    // -------------------------------------------------------------------------
    // Non-reentrant RWE1 dispatch & Java-side WireOp pump
    // -------------------------------------------------------------------------

    private static PumpState pumpFor(ServerLevel level) {
        synchronized (PUMPS) {
            PumpState ps = PUMPS.get(level);
            if (ps == null) {
                ps = new PumpState(level);
                PUMPS.put(level, ps);
            }
            return ps;
        }
    }

    private static boolean handleWireEvent(
        ServerLevel level,
        int evKind,
        BlockPos pos,
        BlockState state,
        Orientation orientation
    ) {
        MinecraftServer srv = level.getServer();
        if (srv == null || !srv.isSameThread() || pos == null || state == null) return false;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return false;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return false;
        }
        PumpState curActive = activePump;
        if (curActive != null && curActive.level != level) {
            // Cross-dimension nested update during an active pump: leave vanilla to run so RWE1 is not clobbered.
            return false;
        }
        OffHeapRegion reg = rt.ensureRedstoneWireRegion(true);
        if (reg == null) return false;

        int dim = Mc264Adapter.dimensionId(level);
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        int minY = level.getMinY();
        int maxY = level.getMaxY();
        int wirePower = state.is(Blocks.REDSTONE_WIRE) ? state.getValue(RedstoneWireBlock.POWER) : 0;
        boolean canSurvive = wireCanSurvive(level, x, y, z, minY);
        int stateId = Block.getId(state);
        int evFlags = 0;
        int oFront = 255;
        int oUp = 255;
        if (orientation != null) {
            evFlags |= HostCallCodec.RWE_EV_FLAG_HAS_ORIENT;
            oFront = orientation.getFront().get3DDataValue();
            oUp = orientation.getUp().get3DDataValue();
        }

        // Synchronous nested event fired while draining ops[currentOpIdx] on the same ServerLevel.
        if (curActive != null && curActive.active) {
            evFlags |= HostCallCodec.RWE_EV_FLAG_NESTED;
            fillProbeBox(level, reg, HostCallCodec.RWE_PREFETCH_OFF, x - 2, y - 2, z - 2,
                HostCallCodec.RWE_PREFETCH_SIDE, HostCallCodec.RWE_PREFETCH_SIDE, HostCallCodec.RWE_PREFETCH_SIDE);
            writeHeader(reg, evKind, evFlags, dim, x, y, z, wirePower, canSurvive, oFront, oUp,
                stateId, curActive.currentOpIdx, HostCallCodec.RWE_STOP_NONE,
                HostCallCodec.RWE_PREFETCH_CELLS, minY, maxY);
            long packed = rt.dispatchRedstoneWire(reg);
            int outFlags = (int) packed;
            if ((outFlags & HostCallCodec.RWE_OUT_FLAG_RESET) != 0) {
                activeModeFlags = 0;
                activeOwnerSlot = NO_OWNER;
                curActive.batchInterrupted = true;
                return false;
            }
            if ((outFlags & HostCallCodec.RWE_SUBMIT_HANDLED) != 0) {
                curActive.batchInterrupted = true;
                return true;
            }
            return false;
        }

        // Top-level event.
        fillProbeBox(level, reg, HostCallCodec.RWE_PREFETCH_OFF, x - 2, y - 2, z - 2,
            HostCallCodec.RWE_PREFETCH_SIDE, HostCallCodec.RWE_PREFETCH_SIDE, HostCallCodec.RWE_PREFETCH_SIDE);
        writeHeader(reg, evKind, evFlags, dim, x, y, z, wirePower, canSurvive, oFront, oUp,
            stateId, 0, HostCallCodec.RWE_STOP_NONE, HostCallCodec.RWE_PREFETCH_CELLS, minY, maxY);
        long packed = rt.dispatchRedstoneWire(reg);
        int outFlags = (int) packed;
        int outOpCount = (int) (packed >>> 32);
        if ((outFlags & HostCallCodec.RWE_OUT_FLAG_RESET) != 0) {
            activeModeFlags = 0;
            activeOwnerSlot = NO_OWNER;
            return false;
        }
        if ((outFlags & HostCallCodec.RWE_SUBMIT_HANDLED) == 0) {
            return false;
        }
        if (outOpCount <= 0 && (outFlags & HostCallCodec.RWE_SUBMIT_HAS_MORE) == 0) {
            rt.drainRedstoneWireServerCommands();
            return true;
        }

        PumpState pump = pumpFor(level);
        pump.clearRun();
        pump.active = true;
        activePump = pump;
        try {
            runPumpLoop(rt, reg, pump, dim, minY, maxY, outFlags, outOpCount);
        } finally {
            pump.clearRun();
            activePump = null;
        }
        rt.drainRedstoneWireServerCommands();
        return true;
    }

    private static void runPumpLoop(
        HostCoreRuntime rt,
        OffHeapRegion reg,
        PumpState pump,
        int dim,
        int minY,
        int maxY,
        int initialFlags,
        int initialCount
    ) {
        int outFlags = initialFlags;
        int opCount = initialCount;
        for (int round = 0; round < MAX_PUMP_ROUNDS; round++) {
            if (opCount < 0 || opCount > HostCallCodec.RWE_MAX_OPS_PER_BATCH) {
                rt.diagnostics().warn("REDSTONE_WIRE_BAD_BATCH", "Invalid RWE1 op count=" + opCount);
                dispatchAbort(rt, reg, dim, minY, maxY, 0);
                return;
            }
            boolean hasMore = (outFlags & HostCallCodec.RWE_SUBMIT_HAS_MORE) != 0;
            if (opCount == 0) {
                if (hasMore) {
                    rt.diagnostics().warn("REDSTONE_WIRE_EMPTY_HAS_MORE",
                        "RWE1 handler returned HAS_MORE with 0 ops; aborting batch");
                    dispatchAbort(rt, reg, dim, minY, maxY, 0);
                }
                return;
            }
            pump.batchInterrupted = false;
            boolean setNoop = false;
            int stopIdx = opCount;
            int stopReason = HostCallCodec.RWE_STOP_NONE;
            for (int i = 0; i < opCount; i++) {
                pump.currentOpIdx = i;
                long base = HostCallCodec.RWE_OPS_OFF + (long) i * HostCallCodec.RWE_OP_BYTES;
                int kind = reg.getByte(base) & 0xFF;
                int flags = reg.getByte(base + 1L) & 0xFF;
                int power = reg.getByte(base + 2L) & 0x0F;
                int dir = reg.getByte(base + 3L) & 0xFF;
                int wireStateId = reg.getIntLE(base + 4L);
                long pos64 = reg.getLongLE(base + 8L);
                long wirePos64 = reg.getLongLE(base + 16L);
                boolean ok;
                try {
                    ok = executeOp(pump, kind, flags, power, dir, wireStateId, pos64, wirePos64);
                } catch (Throwable t) {
                    dispatchAbort(rt, reg, dim, minY, maxY, i);
                    throw t;
                }
                if (!ok && (flags & HostCallCodec.RWE_OP_FLAG_STOP_ON_NOOP) != 0) {
                    setNoop = true;
                    stopIdx = i;
                    stopReason = HostCallCodec.RWE_STOP_SET_NOOP;
                    break;
                }
                if (pump.batchInterrupted) {
                    stopIdx = i;
                    stopReason = HostCallCodec.RWE_STOP_NESTED;
                    break;
                }
            }
            if ((activeModeFlags & HostCallCodec.RWE_MODE_ENABLED) == 0) {
                return;
            }
            if (!setNoop && !pump.batchInterrupted) {
                if (!hasMore) {
                    // Zero trailing FFM call: mod lazily commits the finished batch on its next event.
                    return;
                }
                stopIdx = opCount;
                stopReason = HostCallCodec.RWE_STOP_HAS_MORE;
            }
            int resumeFlags = setNoop ? HostCallCodec.RWE_EV_FLAG_SET_NOOP : 0;
            writeHeader(reg, HostCallCodec.RWE_EV_RESUME, resumeFlags, dim, 0, 0, 0,
                0, false, 255, 255, 0, stopIdx, stopReason, 0, minY, maxY);
            long packed = rt.dispatchRedstoneWire(reg);
            outFlags = (int) packed;
            opCount = (int) (packed >>> 32);
            if ((outFlags & HostCallCodec.RWE_OUT_FLAG_RESET) != 0) {
                activeModeFlags = 0;
                activeOwnerSlot = NO_OWNER;
                return;
            }
            if ((outFlags & HostCallCodec.RWE_SUBMIT_HANDLED) == 0) {
                return;
            }
        }
        rt.diagnostics().warn("REDSTONE_WIRE_PUMP_LIMIT",
            "RWE1 pump exceeded " + MAX_PUMP_ROUNDS + " rounds; aborting");
        dispatchAbort(rt, reg, dim, minY, maxY, pump.currentOpIdx);
    }

    private static void dispatchAbort(HostCoreRuntime rt, OffHeapRegion reg, int dim, int minY, int maxY, int opIdx) {
        if ((activeModeFlags & HostCallCodec.RWE_MODE_ENABLED) == 0) return;
        try {
            writeHeader(reg, HostCallCodec.RWE_EV_ABORT, 0, dim, 0, 0, 0,
                0, false, 255, 255, 0, opIdx, HostCallCodec.RWE_STOP_THROWABLE, 0, minY, maxY);
            long packed = rt.dispatchRedstoneWire(reg);
            if (((int) packed & HostCallCodec.RWE_OUT_FLAG_RESET) != 0) {
                activeModeFlags = 0;
                activeOwnerSlot = NO_OWNER;
            }
        } catch (Throwable abortErr) {
            rt.diagnostics().warn("REDSTONE_WIRE_ABORT_FAIL", "Failed delivering RWE_EV_ABORT: " + abortErr);
        }
    }

    private static boolean executeOp(
        PumpState pump,
        int kind,
        int flags,
        int power,
        int dir,
        int wireStateId,
        long pos64,
        long wirePos64
    ) {
        ServerLevel level = pump.level;
        BlockPos pos = BlockPos.of(pos64);
        return switch (kind) {
            case HostCallCodec.RWE_OP_SET_POWER -> execSetPower(
                pump, level, pos, pos64, power, (flags & HostCallCodec.RWE_OP_FLAG_ADDED) != 0);
            case HostCallCodec.RWE_OP_BREAK_WIRE -> execBreakWire(pump, level, pos, pos64);
            case HostCallCodec.RWE_OP_SHAPE_UPDATE -> {
                if (dir < 0 || dir >= 6) {
                    yield false;
                }
                BlockState wireState = resolveWireState(pump, wireStateId, wirePos64, power);
                BlockPos wirePos = BlockPos.of(wirePos64);
                pump.updater.shapeUpdate(McHolder.DIRS[dir], wireState, pos, wirePos, Block.UPDATE_CLIENTS, 512);
                yield true;
            }
            case HostCallCodec.RWE_OP_NEIGHBOR_CHANGED -> {
                pump.updater.neighborChanged(pos, Blocks.REDSTONE_WIRE, null);
                yield true;
            }
            default -> false;
        };
    }

    private static boolean execSetPower(
        PumpState pump,
        ServerLevel level,
        BlockPos pos,
        long pos64,
        int power,
        boolean added
    ) {
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        if (y < level.getMinY() || y > level.getMaxY() || !inHorizBounds(x, z)) return false;
        ServerChunkCache src = level.getChunkSource();
        int cx = x >> 4;
        int cz = z >> 4;
        LevelChunk now = src.getChunkNow(cx, cz);
        ChunkAccess chunk = now != null ? now : level.getChunk(cx, cz, ChunkStatus.FULL, false);
        if (chunk == null) return false;
        int secIdx = level.getSectionIndex(y);
        LevelChunkSection[] secs = chunk.getSections();
        if (secIdx < 0 || secIdx >= secs.length) return false;
        LevelChunkSection sec = secs[secIdx];
        if (sec == null) return false;
        int lx = x & 15;
        int ly = y & 15;
        int lz = z & 15;
        BlockState cur = sec.getBlockState(lx, ly, lz);
        if (!cur.is(Blocks.REDSTONE_WIRE)) return false;
        if (cur.getValue(RedstoneWireBlock.POWER) == power) return false;
        BlockState next = cur.setValue(RedstoneWireBlock.POWER, power);
        BlockState prev = sec.setBlockState(lx, ly, lz, next);
        if (prev == next) return false;
        pump.lastWirePos64 = pos64;
        pump.lastWireState = next;
        src.blockChanged(pos);
        chunk.markUnsaved();
        if (added) {
            prev.updateIndirectNeighbourShapes(level, pos, Block.UPDATE_CLIENTS);
            next.updateNeighbourShapes(level, pos, Block.UPDATE_CLIENTS);
            next.updateIndirectNeighbourShapes(level, pos, Block.UPDATE_CLIENTS);
        }
        return true;
    }

    private static boolean execBreakWire(PumpState pump, ServerLevel level, BlockPos pos, long pos64) {
        if (!level.isInValidBounds(pos) || !level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        BlockState cur = level.getBlockState(pos);
        if (!cur.is(Blocks.REDSTONE_WIRE)) return false;
        pump.lastWirePos64 = pos64;
        pump.lastWireState = cur;
        Block.dropResources(cur, level, pos);
        return level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
    }

    private static BlockState resolveWireState(PumpState pump, int wireStateId, long wirePos64, int power) {
        if (wireStateId != 0) {
            BlockState s = Block.stateById(wireStateId);
            if (s != null && s.is(Blocks.REDSTONE_WIRE)) {
                return s;
            }
        }
        if (pump.lastWireState != null && pump.lastWirePos64 == wirePos64) {
            return pump.lastWireState;
        }
        return Blocks.REDSTONE_WIRE.defaultBlockState().setValue(RedstoneWireBlock.POWER, power & 0x0F);
    }

    // -------------------------------------------------------------------------
    // Header & 8-byte RedstoneCell encoding
    // -------------------------------------------------------------------------

    private static void writeHeader(
        OffHeapRegion reg,
        int evKind,
        int evFlags,
        int dim,
        int x,
        int y,
        int z,
        int wirePower,
        boolean canSurvive,
        int orientFront,
        int orientUp,
        int wireStateId,
        int appliedOpIdx,
        int stopReason,
        int prefetchCount,
        int minY,
        int maxY
    ) {
        reg.putIntLE(0L, HostCallCodec.RWE_MAGIC);
        reg.putShortLE(4L, HostCallCodec.RWE_VERSION);
        reg.putByte(6L, (byte) evKind);
        reg.putByte(7L, (byte) evFlags);
        reg.putIntLE(8L, dim);
        reg.putIntLE(12L, x);
        reg.putIntLE(16L, y);
        reg.putIntLE(20L, z);
        reg.putByte(24L, (byte) (wirePower & 0x0F));
        reg.putByte(25L, (byte) (canSurvive ? 1 : 0));
        reg.putByte(26L, (byte) orientFront);
        reg.putByte(27L, (byte) orientUp);
        reg.putIntLE(28L, wireStateId);
        reg.putIntLE(32L, appliedOpIdx);
        reg.putIntLE(36L, stopReason);
        reg.putIntLE(40L, prefetchCount);
        reg.putIntLE(HostCallCodec.RWE_HDR_OUT_FLAGS_OFF, 0);
        reg.putIntLE(HostCallCodec.RWE_HDR_OUT_OP_COUNT_OFF, 0);
        reg.putIntLE(52L, minY);
        reg.putIntLE(56L, maxY);
        reg.putIntLE(60L, 0);
    }

    private static void fillProbeBox(
        ServerLevel level,
        OffHeapRegion reg,
        long dstOff,
        int minX,
        int minY,
        int minZ,
        int sx,
        int sy,
        int sz
    ) {
        byte[] lut = ensureStaticFlagsLut();
        ServerChunkCache src = level.getChunkSource();
        int lvlMinY = level.getMinY();
        int lvlMaxY = level.getMaxY();
        ProbeCursor cur = McHolder.SERVER_CURSOR;
        cur.reset();
        long off = dstOff;
        try {
            for (int dy = 0; dy < sy; dy++) {
                int y = minY + dy;
                for (int dz = 0; dz < sz; dz++) {
                    int z = minZ + dz;
                    for (int dx = 0; dx < sx; dx++) {
                        int x = minX + dx;
                        reg.putLongLE(off, sampleCell(level, src, cur, lut, lvlMinY, lvlMaxY, x, y, z));
                        off += HostCallCodec.RWE_CELL_BYTES;
                    }
                }
            }
        } finally {
            cur.reset();
        }
    }

    private static boolean inHorizBounds(int x, int z) {
        return x >= -WORLD_HORIZ_LIMIT && x < WORLD_HORIZ_LIMIT
            && z >= -WORLD_HORIZ_LIMIT && z < WORLD_HORIZ_LIMIT;
    }

    private static boolean wireCanSurvive(ServerLevel level, int x, int y, int z, int lvlMinY) {
        int by = y - 1;
        if (by < lvlMinY || !inHorizBounds(x, z)) return false;
        ServerChunkCache src = level.getChunkSource();
        LevelChunk now = src.getChunkNow(x >> 4, z >> 4);
        ChunkAccess ch = now != null ? now : level.getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false);
        if (ch == null) return false;
        int secIdx = level.getSectionIndex(by);
        LevelChunkSection[] secs = ch.getSections();
        if (secIdx < 0 || secIdx >= secs.length || secs[secIdx] == null) return false;
        BlockState below = secs[secIdx].getBlockState(x & 15, by & 15, z & 15);
        if (below.is(Blocks.HOPPER)) return true;
        return below.isFaceSturdy(level, new BlockPos(x, by, z), Direction.UP);
    }

    private static long sampleCell(
        ServerLevel level,
        ServerChunkCache src,
        ProbeCursor cur,
        byte[] lut,
        int lvlMinY,
        int lvlMaxY,
        int x,
        int y,
        int z
    ) {
        if (y < lvlMinY || y > lvlMaxY || !inHorizBounds(x, z)) {
            return packCell(HostCallCodec.RWE_CELL_AIR, 0, 0, 0);
        }
        ChunkAccess ch = cur.chunkAt(level, src, x >> 4, z >> 4);
        if (ch == null) {
            return packCell(
                HostCallCodec.RWE_CELL_AIR | HostCallCodec.RWE_CELL_IN_BOUNDS | HostCallCodec.RWE_CELL_UNLOADED,
                0, 0, 0);
        }
        LevelChunkSection sec = cur.sectionAt(ch, level.getSectionIndex(y));
        if (sec == null) {
            return packCell(HostCallCodec.RWE_CELL_AIR | HostCallCodec.RWE_CELL_IN_BOUNDS, 0, 0, 0);
        }
        BlockState state = sec.getBlockState(x & 15, y & 15, z & 15);
        byte sf = staticFlagsOf(lut, state);
        if ((sf & LUT_AIR) != 0) {
            return packCell(HostCallCodec.RWE_CELL_AIR | HostCallCodec.RWE_CELL_IN_BOUNDS, 0, 0, 0);
        }
        if ((sf & LUT_WIRE) != 0) {
            int flags = HostCallCodec.RWE_CELL_WIRE | HostCallCodec.RWE_CELL_IN_BOUNDS;
            int by = y - 1;
            if (by >= lvlMinY) {
                LevelChunkSection bsec = cur.sectionAt(ch, level.getSectionIndex(by));
                if (bsec != null) {
                    BlockState below = bsec.getBlockState(x & 15, by & 15, z & 15);
                    byte bsf = staticFlagsOf(lut, below);
                    if ((bsf & LUT_HOPPER) != 0) {
                        flags |= HostCallCodec.RWE_CELL_CAN_SURVIVE;
                    } else if ((bsf & LUT_AIR) == 0) {
                        cur.below.set(x, by, z);
                        if (below.isFaceSturdy(level, cur.below, Direction.UP)) {
                            flags |= HostCallCodec.RWE_CELL_CAN_SURVIVE;
                        }
                    }
                }
            }
            int power = state.getValue(RedstoneWireBlock.POWER);
            return packCell(flags, power, 0, 0);
        }
        int flags = HostCallCodec.RWE_CELL_IN_BOUNDS;
        cur.pos.set(x, y, z);
        if (state.isRedstoneConductor(level, cur.pos)) {
            flags |= HostCallCodec.RWE_CELL_CONDUCTOR;
        }
        int weak = 0;
        int strong = 0;
        if ((sf & LUT_SIGNAL_SOURCE) != 0) {
            flags |= HostCallCodec.RWE_CELL_SIGNAL_SOURCE;
            for (int f = 0; f < 6; f++) {
                Direction d = McHolder.DIRS[f];
                int shift = f << 2;
                weak |= (state.getSignal(level, cur.pos, d) & 0x0F) << shift;
                strong |= (state.getDirectSignal(level, cur.pos, d) & 0x0F) << shift;
            }
        }
        return packCell(flags, 0, weak, strong);
    }

    /** Packs one 8-byte little-endian {@code RedstoneCell} into a {@code long}. */
    static long packCell(int flags, int power, int weak24, int strong24) {
        return (flags & 0xFFL)
            | ((power & 0x0FL) << 8)
            | ((weak24 & 0x00FF_FFFFL) << 16)
            | ((strong24 & 0x00FF_FFFFL) << 40);
    }

    private static byte staticFlagsOf(byte[] lut, BlockState state) {
        int id = Block.getId(state);
        if (id >= 0 && id < lut.length) {
            return lut[id];
        }
        return computeStaticFlags(state);
    }

    private static byte computeStaticFlags(BlockState state) {
        if (state == null || state.isAir()) return LUT_AIR;
        if (state.is(Blocks.REDSTONE_WIRE)) return LUT_WIRE;
        byte f = 0;
        if (state.isSignalSource()) f |= LUT_SIGNAL_SOURCE;
        if (state.is(Blocks.HOPPER)) f |= LUT_HOPPER;
        return f;
    }

    private static byte[] ensureStaticFlagsLut() {
        int size = Block.BLOCK_STATE_REGISTRY.size();
        byte[] cur = staticFlagsLut;
        if (cur != null && cur.length == size) {
            return cur;
        }
        byte[] built = new byte[size];
        for (int i = 0; i < size; i++) {
            built[i] = computeStaticFlags(Block.BLOCK_STATE_REGISTRY.byId(i));
        }
        staticFlagsLut = built;
        return built;
    }
}