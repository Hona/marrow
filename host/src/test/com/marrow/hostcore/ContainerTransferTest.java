package com.marrow.hostcore;

import com.marrow.hostcore.ContainerTransfer.Move;
import com.marrow.hostcore.ContainerTransfer.Result;
import com.marrow.hostcore.ContainerTransfer.SlotView;
import com.marrow.hostcore.ContainerTransfer.Status;
import java.util.List;

/** Unit tests for {@link ContainerTransfer} atomicity and mass conservation. */
public final class ContainerTransferTest {
    private static int checks;

    private ContainerTransferTest() {}

    private static final class ArraySlots implements SlotView {
        final long[] keys;
        final int[] counts;
        final int maxStack;
        int lockedInsert = -1;

        ArraySlots(long[] keys, int[] counts, int maxStack) {
            this.keys = keys;
            this.counts = counts;
            this.maxStack = maxStack;
        }

        @Override public int slotCount() { return keys.length; }
        @Override public long itemKey(int slot) { return keys[slot]; }
        @Override public int count(int slot) { return counts[slot]; }
        @Override public int maxStack(int slot, long itemKey) { return maxStack; }
        @Override public boolean canExtract(int slot) { return true; }
        @Override public boolean canInsert(int slot, long itemKey) { return slot != lockedInsert; }
        @Override public void set(int slot, long itemKey, int count) {
            keys[slot] = itemKey;
            counts[slot] = count;
        }
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        ArraySlots s = new ArraySlots(new long[] { 10L, 20L, 0L, 10L }, new int[] { 5, 3, 0, 2 }, 64);

        // Empty batch.
        check(ContainerTransfer.execute(s, List.of(), false).status() == Status.EMPTY, "empty batch");

        // Dry run does not mutate.
        Result dry = ContainerTransfer.execute(s, List.of(new Move(0, 2, 2), new Move(0, 3, 3)), true);
        check(dry.ok() && dry.totalMoved() == 5, "dry run succeeds");
        check(s.counts[0] == 5 && s.counts[2] == 0 && s.counts[3] == 2, "dry run leaves slots unchanged");

        // Failing second move rolls back (never mutates first move).
        Result fail = ContainerTransfer.execute(s, List.of(new Move(0, 2, 2), new Move(1, 3, 1)), false);
        check(fail.status() == Status.DESTINATION_BLOCKED && fail.failedIndex() == 1, "mismatch blocked at index 1");
        check(s.counts[0] == 5 && s.counts[2] == 0 && s.counts[3] == 2, "atomic rollback preserves slot 0/2/3");

        // Commit applies all moves and clears emptied slot key.
        Result ok = ContainerTransfer.execute(s, List.of(new Move(0, 2, 2), new Move(0, 3, 3)), false);
        check(ok.ok() && ok.totalMoved() == 5, "commit succeeds");
        check(s.keys[0] == 0L && s.counts[0] == 0, "emptied slot cleared");
        check(s.keys[2] == 10L && s.counts[2] == 2, "slot 2 received 2");
        check(s.keys[3] == 10L && s.counts[3] == 5, "slot 3 merged to 5");

        // Out of range, same slot, insufficient, locked insert.
        check(ContainerTransfer.execute(s, List.of(new Move(1, 9, 1)), false).status() == Status.OUT_OF_RANGE, "oob");
        check(ContainerTransfer.execute(s, List.of(new Move(1, 1, 1)), false).status() == Status.SAME_SLOT, "same slot");
        check(ContainerTransfer.execute(s, List.of(new Move(1, 0, 99)), false).status() == Status.INSUFFICIENT_SOURCE, "insufficient");
        s.lockedInsert = 0;
        check(ContainerTransfer.execute(s, List.of(new Move(1, 0, 1)), false).status() == Status.DESTINATION_BLOCKED, "locked insert");

        testApplyDelta();

        System.out.println("[ContainerTransferTest] PASS (" + checks + " checks)");
    }

    private static final class ExternalArraySlots implements ContainerTransfer.ExternalSlotView {
        final long templateKey;
        final long[] keys;
        final int[] counts;
        final int maxStack;
        int blockedInsert = -1;
        int blockedExtract = -1;
        int changedCalls;

        ExternalArraySlots(long templateKey, long[] keys, int[] counts, int maxStack) {
            this.templateKey = templateKey;
            this.keys = keys;
            this.counts = counts;
            this.maxStack = maxStack;
        }

        int totalOfTemplate() {
            int sum = 0;
            for (int i = 0; i < keys.length; i++) {
                if (keys[i] == templateKey) {
                    sum += counts[i];
                }
            }
            return sum;
        }

        @Override public boolean isEmpty(int slot) { return counts[slot] == 0; }
        @Override public boolean matchesTemplate(int slot) { return keys[slot] == templateKey && counts[slot] > 0; }
        @Override public int count(int slot) { return counts[slot]; }
        @Override public int maxStack(int slot) { return maxStack; }
        @Override public boolean canInsert(int slot) { return slot != blockedInsert; }
        @Override public boolean canExtract(int slot) { return slot != blockedExtract; }
        @Override public void grow(int slot, int amount) { counts[slot] += amount; }
        @Override public void setTemplate(int slot, int amount) {
            keys[slot] = templateKey;
            counts[slot] = amount;
        }
        @Override public int remove(int slot, int amount) {
            int take = Math.min(amount, counts[slot]);
            counts[slot] -= take;
            if (counts[slot] == 0) {
                keys[slot] = 0L;
            }
            return take;
        }
        @Override public void markChanged() { changedCalls++; }
    }

    private static void testApplyDelta() {
        // Slot 0 empty, slot 1 different item, slot 2 partial template (10/16), slot 3 empty.
        ExternalArraySlots ext = new ExternalArraySlots(
            42L, new long[] { 0L, 99L, 42L, 0L }, new int[] { 0, 5, 10, 0 }, 16);
        int[] all = new int[] { 0, 1, 2, 3 };

        // Zero delta and empty slots are no-ops.
        check(ContainerTransfer.applyDelta(ext, all, 0L, false) == 0L, "delta 0");
        check(ContainerTransfer.applyDelta(ext, new int[0], 5L, false) == 0L, "empty slot list");
        check(ext.changedCalls == 0, "no markChanged on no-op");

        // Simulate insert does not mutate and reports exact fit (6 into slot 2 + 16 + 16 = 38).
        check(ContainerTransfer.applyDelta(ext, all, 100L, true) == 38L, "sim insert cap");
        check(ext.totalOfTemplate() == 10 && ext.changedCalls == 0, "sim insert untouched");

        // Insert 10 merges into slot 2 (10 -> 16) before filling empty slot 0 (0 -> 4).
        long ins = ContainerTransfer.applyDelta(ext, all, 10L, false);
        check(ins == 10L, "insert 10 moved");
        check(ext.counts[2] == 16 && ext.counts[0] == 4 && ext.counts[3] == 0, "merge-first insert");
        check(ext.counts[1] == 5 && ext.keys[1] == 99L, "other item untouched");
        check(ext.totalOfTemplate() == 20 && ext.changedCalls == 1, "mass conserved on insert");

        // Sided insert respects face slot subset and blockedInsert.
        ext.blockedInsert = 0;
        long sidedIns = ContainerTransfer.applyDelta(ext, new int[] { 0, 3 }, 50L, false);
        check(sidedIns == 16L && ext.counts[0] == 4 && ext.counts[3] == 16, "sided partial insert");
        check(ext.totalOfTemplate() == 36 && ext.changedCalls == 2, "mass conserved on partial insert");

        // Simulate extract with Long.MIN_VALUE does not overflow or mutate.
        ext.blockedExtract = 2;
        long simExt = ContainerTransfer.applyDelta(ext, all, Long.MIN_VALUE, true);
        check(simExt == -20L && ext.totalOfTemplate() == 36 && ext.changedCalls == 2, "sim extract MIN_VALUE");

        // Real extract skips blocked slot 2 and other-item slot 1, returning exact moved count.
        long out = ContainerTransfer.applyDelta(ext, all, -10L, false);
        check(out == -10L && ext.counts[0] == 0 && ext.keys[0] == 0L && ext.counts[3] == 10, "extract 10");
        check(ext.counts[2] == 16 && ext.totalOfTemplate() == 26 && ext.changedCalls == 3, "mass conserved on extract");

        // Partial extract drains remaining extractable items only.
        long out2 = ContainerTransfer.applyDelta(ext, all, -99L, false);
        check(out2 == -10L && ext.counts[3] == 0 && ext.totalOfTemplate() == 16 && ext.changedCalls == 4, "partial extract");
    }
}
