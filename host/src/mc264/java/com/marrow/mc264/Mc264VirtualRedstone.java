package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.PortMirrorContainer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Bounded, per-mod-slot virtual redstone emission for arbitrary non-{@link MarrowBlock} positions
 * and synchronous server-side comparator analog-output reads ({@code WorldRead.comparator_signal}).
 *
 * <p>Uses only common {@code net.minecraft.*} types so it is safe to load on a dedicated server.
 * When no virtual redstone entry is active, {@link #filterGetSignal} and
 * {@link #filterGetDirectSignal} return after a single {@code volatile boolean} load.
 */
public final class Mc264VirtualRedstone {
    /** Maximum total active virtual redstone {@code (dim, pos)} entries across all mod slots. */
    public static final int MAX_ENTRIES = HostCallCodec.VIRTUAL_REDSTONE_MAX_ENTRIES;
    private static final int MAX_SLOT_ENTRIES = MAX_ENTRIES * 4;
    private static final long PACKED_MASK = 0x0000_FFFF_FFFF_FFFFL;

    record DimPos(int dim, long posLong) {}
    private record ClearedPos(int dim, long posLong, long prevPacked, long nextPacked) {}

    private static final Object WRITE_LOCK = new Object();
    private static final HashMap<DimPos, HashMap<Integer, Long>> BY_POS = new HashMap<>();
    private static int totalSlotEntries;
    private static final ConcurrentHashMap<DimPos, Long> MERGED = new ConcurrentHashMap<>();
    private static volatile boolean hasVirtualRedstone;

    private Mc264VirtualRedstone() {}

    /** Returns {@code true} when at least one non-{@link MarrowBlock} virtual redstone entry is active. */
    public static boolean hasAny() {
        return hasVirtualRedstone;
    }

    /** Returns the current count of distinct active virtual redstone positions. */
    static int activeCount() {
        return MERGED.size();
    }

    /** Returns the merged 48-bit packed weak/strong virtual redstone word at {@code (dim, x, y, z)}. */
    static long getMergedPacked(int dim, int x, int y, int z) {
        if (!hasVirtualRedstone) return 0L;
        Long v = MERGED.get(new DimPos(dim, BlockPos.asLong(x, y, z)));
        return v != null ? v.longValue() : 0L;
    }

    /** Clears all virtual redstone entries (called on server stop, detach, and shutdown). */
    public static void reset() {
        synchronized (WRITE_LOCK) {
            BY_POS.clear();
            totalSlotEntries = 0;
            MERGED.clear();
            hasVirtualRedstone = false;
        }
    }

    /**
     * Sets or clears ({@code packed == 0}) a slot-owned virtual redstone entry at a
     * non-{@link MarrowBlock} position and emits neighbor updates when the merged 48-bit word
     * changes. Returns {@code false} when {@link #MAX_ENTRIES} would be exceeded or {@code slot < 0}.
     */
    static boolean setSided(ServerLevel sl, int dim, BlockPos pos, BlockState state, int ownerSlot, long packed) {
        if (ownerSlot < 0 || pos == null) return false;
        long clean = packed & PACKED_MASK;
        long posLong = pos.asLong();
        DimPos dp = new DimPos(dim, posLong);
        Integer slotKey = Integer.valueOf(ownerSlot);
        long prevMerged;
        long nextMerged;
        synchronized (WRITE_LOCK) {
            Long cur = MERGED.get(dp);
            prevMerged = cur != null ? cur.longValue() : 0L;
            HashMap<Integer, Long> slots = BY_POS.get(dp);
            if (clean == 0L) {
                if (slots == null || slots.remove(slotKey) == null) {
                    return true;
                }
                totalSlotEntries--;
                if (slots.isEmpty()) {
                    BY_POS.remove(dp);
                    nextMerged = 0L;
                } else {
                    nextMerged = mergeSlots(slots);
                }
            } else {
                if (slots == null) {
                    if (BY_POS.size() >= MAX_ENTRIES || totalSlotEntries >= MAX_SLOT_ENTRIES) {
                        return false;
                    }
                    slots = new HashMap<>(2);
                    BY_POS.put(dp, slots);
                } else if (!slots.containsKey(slotKey) && totalSlotEntries >= MAX_SLOT_ENTRIES) {
                    return false;
                }
                if (slots.put(slotKey, Long.valueOf(clean)) == null) {
                    totalSlotEntries++;
                }
                nextMerged = slots.size() == 1 ? clean : mergeSlots(slots);
            }
            if (nextMerged == 0L) {
                MERGED.remove(dp);
            } else {
                MERGED.put(dp, Long.valueOf(nextMerged));
            }
            hasVirtualRedstone = !MERGED.isEmpty();
        }
        if (sl != null && prevMerged != nextMerged) {
            Block srcBlock = state != null ? state.getBlock() : sl.getBlockState(pos).getBlock();
            notifyNeighbors(sl, pos, srcBlock, prevMerged, nextMerged);
        }
        return true;
    }

    /** Removes any stale virtual redstone entry owned by {@code ownerSlot} at {@code (dim, x, y, z)} without updates. */
    static void clearEntryQuiet(int dim, int x, int y, int z, int ownerSlot) {
        if (!hasVirtualRedstone || ownerSlot < 0) return;
        DimPos dp = new DimPos(dim, BlockPos.asLong(x, y, z));
        synchronized (WRITE_LOCK) {
            HashMap<Integer, Long> slots = BY_POS.get(dp);
            if (slots == null || slots.remove(Integer.valueOf(ownerSlot)) == null) {
                return;
            }
            totalSlotEntries--;
            if (slots.isEmpty()) {
                BY_POS.remove(dp);
                MERGED.remove(dp);
            } else {
                long next = mergeSlots(slots);
                if (next == 0L) MERGED.remove(dp);
                else MERGED.put(dp, Long.valueOf(next));
            }
            hasVirtualRedstone = !MERGED.isEmpty();
        }
    }

    /**
     * Thread-safely clears all virtual redstone entries owned by {@code slot} and notifies loaded
     * neighbors on the server thread (for mod disable, quarantine, trap, or unload).
     */
    public static int clearSlot(Mc264Adapter ad, int slot) {
        if (!hasVirtualRedstone || slot < 0) return 0;
        Integer slotKey = Integer.valueOf(slot);
        ArrayList<ClearedPos> changed = null;
        int removed = 0;
        synchronized (WRITE_LOCK) {
            if (BY_POS.isEmpty()) return 0;
            Iterator<Map.Entry<DimPos, HashMap<Integer, Long>>> it = BY_POS.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<DimPos, HashMap<Integer, Long>> e = it.next();
                HashMap<Integer, Long> slots = e.getValue();
                if (slots.remove(slotKey) == null) continue;
                removed++;
                totalSlotEntries--;
                DimPos dp = e.getKey();
                Long prevObj = MERGED.get(dp);
                long prev = prevObj != null ? prevObj.longValue() : 0L;
                long next;
                if (slots.isEmpty()) {
                    it.remove();
                    MERGED.remove(dp);
                    next = 0L;
                } else {
                    next = mergeSlots(slots);
                    if (next == 0L) MERGED.remove(dp);
                    else MERGED.put(dp, Long.valueOf(next));
                }
                if (prev != next) {
                    if (changed == null) changed = new ArrayList<>();
                    changed.add(new ClearedPos(dp.dim(), dp.posLong(), prev, next));
                }
            }
            hasVirtualRedstone = !MERGED.isEmpty();
        }
        if (changed != null && ad != null) {
            MinecraftServer srv = ad.server();
            if (srv != null) {
                final List<ClearedPos> batch = changed;
                if (srv.isSameThread()) {
                    notifyCleared(ad, batch);
                } else {
                    srv.execute(() -> notifyCleared(ad, batch));
                }
            }
        }
        return removed;
    }

    private static void notifyCleared(Mc264Adapter ad, List<ClearedPos> batch) {
        for (int i = 0; i < batch.size(); i++) {
            ClearedPos cp = batch.get(i);
            ServerLevel sl = ad.levelForDim(cp.dim());
            if (sl == null) continue;
            BlockPos pos = BlockPos.of(cp.posLong());
            if (!sl.isInWorldBounds(pos) || !sl.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) continue;
            Block srcBlock = sl.getBlockState(pos).getBlock();
            notifyNeighbors(sl, pos, srcBlock, cp.prevPacked(), cp.nextPacked());
        }
    }

    private static void notifyNeighbors(ServerLevel sl, BlockPos pos, Block srcBlock, long prev, long next) {
        sl.updateNeighborsAt(pos, srcBlock, null);
        for (Direction dir : Direction.values()) {
            int f = dir.get3DDataValue();
            if (HostCallCodec.unpackRedstoneStrong(prev, f) != HostCallCodec.unpackRedstoneStrong(next, f)) {
                BlockPos nb = pos.relative(dir);
                if (sl.isInWorldBounds(nb) && sl.hasChunk(nb.getX() >> 4, nb.getZ() >> 4)) {
                    sl.updateNeighborsAt(nb, srcBlock, null);
                }
            }
        }
    }

    private static long mergeSlots(HashMap<Integer, Long> slots) {
        long acc = 0L;
        for (Long v : slots.values()) {
            acc = maxPackedNibbles(acc, v.longValue());
        }
        return acc;
    }

    static long maxPackedNibbles(long a, long b) {
        if (a == 0L) return b & PACKED_MASK;
        if (b == 0L) return a & PACKED_MASK;
        long out = 0L;
        for (int shift = 0; shift < 48; shift += 4) {
            long na = (a >>> shift) & 0xFL;
            long nb = (b >>> shift) & 0xFL;
            out |= (na >= nb ? na : nb) << shift;
        }
        return out;
    }

    /** {@code tailFilterReturn} on {@code BlockBehaviour$BlockStateBase.getSignal}. */
    public static int filterGetSignal(int orig, BlockGetter level, BlockPos pos, Direction dir) {
        if (!hasVirtualRedstone || orig >= 15 || !(level instanceof ServerLevel sl) || pos == null || dir == null) {
            return orig;
        }
        Long packedObj = MERGED.get(new DimPos(Mc264Adapter.dimensionId(sl), pos.asLong()));
        if (packedObj == null) return orig;
        int outFace = dir.getOpposite().get3DDataValue();
        int virt = HostCallCodec.unpackRedstoneWeak(packedObj.longValue(), outFace);
        return virt > orig ? virt : orig;
    }

    /** {@code tailFilterReturn} on {@code BlockBehaviour$BlockStateBase.getDirectSignal}. */
    public static int filterGetDirectSignal(int orig, BlockGetter level, BlockPos pos, Direction dir) {
        if (!hasVirtualRedstone || orig >= 15 || !(level instanceof ServerLevel sl) || pos == null || dir == null) {
            return orig;
        }
        Long packedObj = MERGED.get(new DimPos(Mc264Adapter.dimensionId(sl), pos.asLong()));
        if (packedObj == null) return orig;
        int outFace = dir.getOpposite().get3DDataValue();
        int virt = HostCallCodec.unpackRedstoneStrong(packedObj.longValue(), outFace);
        return virt > orig ? virt : orig;
    }

    /**
     * Handles {@link HostCallCodec#HC_COMPARATOR_SIGNAL}:
     * {@code in: dim:i32, x:i32, y:i32, z:i32, face:u8 (17 B) -> out: signal:u8 (1 B)}.
     */
    static int hcComparatorSignal(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 17) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int face = in[16] & 0xFF;
        if (!PortMirrorContainer.isValidSide(face)) {
            return 1;
        }
        ServerLevel sl = Mc264PortBeOps.serverLevelOnThread(ad, dim);
        if (sl == null) {
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInWorldBounds(pos) || !sl.hasChunk(x >> 4, z >> 4)) {
            return 1;
        }
        BlockState state = sl.getBlockState(pos);
        if (!state.hasAnalogOutputSignal()) {
            return 1;
        }
        int sig = 0;
        if (face == PortMirrorContainer.FACE_NONE) {
            for (Direction d : Direction.values()) {
                sig = Math.max(sig, state.getAnalogOutputSignal(sl, pos, d));
                if (sig >= 15) break;
            }
        } else {
            sig = state.getAnalogOutputSignal(sl, pos, Direction.from3DDataValue(face));
        }
        out[0] = (byte) Math.clamp(sig, 0, 15);
        return 1;
    }
}