package com.marrow.hostcore;

import java.util.List;
import java.util.Objects;

/**
 * Mod-agnostic, mass-conserving server-side container slot transfer contract.
 *
 * <p>Replaces the JEI-specific host bridge with a single atomic dry-run/commit primitive that any
 * recipe viewer, crafting terminal, or automation mod can invoke over {@link #CHANNEL}.
 */
public final class ContainerTransfer {

    /** Canonical custom-payload channel for generic container slot transfers. */
    public static final String CHANNEL = "marrow:container_transfer";

    private ContainerTransfer() {}

    /** One requested slot move from a source slot index into a destination slot index. */
    public record Move(int srcSlot, int dstSlot, int count) {
        public Move {
            if (srcSlot < 0 || dstSlot < 0) {
                throw new IllegalArgumentException("Negative slot index: src=" + srcSlot + " dst=" + dstSlot);
            }
            if (count <= 0) {
                throw new IllegalArgumentException("Move count must be positive: " + count);
            }
        }
    }

    /** Outcome of a dry-run or committed transfer batch. */
    public enum Status {
        OK,
        EMPTY,
        OUT_OF_RANGE,
        INSUFFICIENT_SOURCE,
        DESTINATION_BLOCKED,
        SAME_SLOT
    }

    /** Result of {@link #execute(SlotView, List, boolean)}. */
    public record Result(Status status, int failedIndex, int totalMoved) {
        public boolean ok() {
            return status == Status.OK;
        }
    }

    /** Minimal typed view over a server-side container menu's slots. */
    public interface SlotView {
        int slotCount();
        long itemKey(int slot);
        int count(int slot);
        int maxStack(int slot, long itemKey);
        boolean canExtract(int slot);
        boolean canInsert(int slot, long itemKey);
        void set(int slot, long itemKey, int count);
    }

    /**
     * Validates and optionally commits {@code moves} atomically against {@code view}.
     *
     * <p>All moves are simulated on a snapshot first. If any move fails, {@code view} is never
     * mutated and the failing move index is returned.
     */
    public static Result execute(SlotView view, List<Move> moves, boolean simulate) {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(moves, "moves");
        if (moves.isEmpty()) {
            return new Result(Status.EMPTY, -1, 0);
        }
        int n = view.slotCount();
        long[] keys = new long[n];
        int[] counts = new int[n];
        for (int i = 0; i < n; i++) {
            keys[i] = view.itemKey(i);
            counts[i] = view.count(i);
        }
        int moved = 0;
        for (int i = 0; i < moves.size(); i++) {
            Move m = moves.get(i);
            if (m.srcSlot() >= n || m.dstSlot() >= n) {
                return new Result(Status.OUT_OF_RANGE, i, 0);
            }
            if (m.srcSlot() == m.dstSlot()) {
                return new Result(Status.SAME_SLOT, i, 0);
            }
            long srcKey = keys[m.srcSlot()];
            if (srcKey == 0L || counts[m.srcSlot()] < m.count() || !view.canExtract(m.srcSlot())) {
                return new Result(Status.INSUFFICIENT_SOURCE, i, 0);
            }
            if (!view.canInsert(m.dstSlot(), srcKey)) {
                return new Result(Status.DESTINATION_BLOCKED, i, 0);
            }
            long dstKey = keys[m.dstSlot()];
            int dstCount = counts[m.dstSlot()];
            if (dstCount > 0 && dstKey != srcKey) {
                return new Result(Status.DESTINATION_BLOCKED, i, 0);
            }
            int cap = view.maxStack(m.dstSlot(), srcKey);
            if (m.count() > cap - dstCount) {
                return new Result(Status.DESTINATION_BLOCKED, i, 0);
            }
            counts[m.srcSlot()] -= m.count();
            if (counts[m.srcSlot()] == 0) {
                keys[m.srcSlot()] = 0L;
            }
            keys[m.dstSlot()] = srcKey;
            counts[m.dstSlot()] = dstCount + m.count();
            moved += m.count();
        }
        if (!simulate) {
            for (int i = 0; i < n; i++) {
                if (keys[i] != view.itemKey(i) || counts[i] != view.count(i)) {
                    view.set(i, keys[i], counts[i]);
                }
            }
        }
        return new Result(Status.OK, -1, moved);
    }

    /**
     * Minimal typed view over a single-item external insert/extract target (such as a vanilla
     * {@code Container} or {@code WorldlyContainer} accessed through one face) for
     * {@link HostAbi#CMD_STORAGE_TRANSFER}.
     */
    public interface ExternalSlotView {
        boolean isEmpty(int slot);
        boolean matchesTemplate(int slot);
        int count(int slot);
        int maxStack(int slot);
        boolean canInsert(int slot);
        boolean canExtract(int slot);
        void grow(int slot, int amount);
        void setTemplate(int slot, int amount);
        /** Removes up to {@code amount} items from {@code slot} and returns the actual count removed. */
        int remove(int slot, int amount);
        void markChanged();
    }

    /**
     * Inserts ({@code signedDelta > 0}) or extracts ({@code signedDelta < 0}) a single item
     * template across {@code slots}, returning the exact signed count moved.
     *
     * <p>Insertion merges into matching non-empty stacks before filling empty slots. Extraction
     * sums the actual count returned by {@link ExternalSlotView#remove(int, int)}. When
     * {@code simulate} is {@code true}, {@code view} is never mutated.
     */
    public static long applyDelta(ExternalSlotView view, int[] slots, long signedDelta, boolean simulate) {
        return applyDelta(view, slots, signedDelta, 0, simulate);
    }

    /**
     * Like {@link #applyDelta(ExternalSlotView, int[], long, boolean)}, keeping at least
     * {@code keepPerSlot} items in every matching slot during extraction ({@code signedDelta < 0}).
     */
    public static long applyDelta(ExternalSlotView view, int[] slots, long signedDelta, int keepPerSlot, boolean simulate) {
        Objects.requireNonNull(view, "view");
        Objects.requireNonNull(slots, "slots");
        if (signedDelta == 0L || slots.length == 0) {
            return 0L;
        }
        if (signedDelta > 0L) {
            long want = signedDelta;
            long moved = 0L;
            // Pass 1: merge into existing matching stacks.
            for (int slot : slots) {
                if (moved >= want) {
                    break;
                }
                if (view.isEmpty(slot) || !view.matchesTemplate(slot) || !view.canInsert(slot)) {
                    continue;
                }
                int room = view.maxStack(slot) - view.count(slot);
                if (room <= 0) {
                    continue;
                }
                int take = (int) Math.min(want - moved, room);
                if (!simulate) {
                    view.grow(slot, take);
                }
                moved += take;
            }
            // Pass 2: fill empty slots.
            for (int slot : slots) {
                if (moved >= want) {
                    break;
                }
                if (!view.isEmpty(slot) || !view.canInsert(slot)) {
                    continue;
                }
                int cap = view.maxStack(slot);
                if (cap <= 0) {
                    continue;
                }
                int take = (int) Math.min(want - moved, cap);
                if (!simulate) {
                    view.setTemplate(slot, take);
                }
                moved += take;
            }
            if (!simulate && moved > 0L) {
                view.markChanged();
            }
            return moved;
        }
        long want = signedDelta == Long.MIN_VALUE ? Long.MAX_VALUE : -signedDelta;
        long moved = 0L;
        for (int slot : slots) {
            if (moved >= want) {
                break;
            }
            if (view.isEmpty(slot) || !view.matchesTemplate(slot) || !view.canExtract(slot)) {
                continue;
            }
            int keep = Math.max(0, keepPerSlot);
            int have = view.count(slot) - keep;
            if (have <= 0) {
                continue;
            }
            int take = (int) Math.min(want - moved, have);
            if (!simulate) {
                int removed = view.remove(slot, take);
                if (removed > 0) {
                    moved += removed;
                }
            } else {
                moved += take;
            }
        }
        if (!simulate && moved > 0L) {
            view.markChanged();
        }
        return -moved;
    }
}
