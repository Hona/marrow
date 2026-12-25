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
        testPublishedSlotTableValidationAndCodec();
        testPublishedSlotRandomizedConservation();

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
    private static void testPublishedSlotTableValidationAndCodec() {
        // 0. SYNC_OP_* disjointness against PlayerOpsCodec (1..49) and HostCallCodec (100..199).
        check(PublishedSlotTable.SYNC_OP_PUBLISH_SLOT > PlayerOpsCodec.PLAYER_SYNC_OP_END, "SYNC_OP disjoint from PlayerOpsCodec");
        check(!PublishedSlotTable.isContainerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_DATA_SET), "op 6 not container sync op");
        check(!PublishedSlotTable.isContainerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_DETAILS), "op 7 not container sync op");
        check(!PublishedSlotTable.isContainerSyncOp(PlayerOpsCodec.SYNC_OP_ENTITY_ITEM_TAKE), "op 12 not container sync op");
        check(PublishedSlotTable.isContainerSyncOp(PublishedSlotTable.SYNC_OP_PUBLISH_SLOT), "op 50 is container sync op");
        check(PublishedSlotTable.isContainerSyncOp(PublishedSlotTable.SYNC_OP_UNLOAD_ALL), "op 54 is container sync op");
        check(!PublishedSlotTable.isContainerSyncOp(PublishedSlotTable.SYNC_OP_UNLOAD_ALL + 1), "op 55 not container sync op");
        check(PublishedSlotTable.SYNC_OP_UNLOAD_ALL < HostCallCodec.HC_BLOCK_OPS_BASE, "SYNC_OP disjoint from HostCallCodec");

        // 1. Wire codec round-trips.
        PublishedSlotTable.SlotSpec spec = new PublishedSlotTable.SlotSpec(
            127, 0x15, 0x2A,
            PublishedSlotTable.FLAG_FILTERED | PublishedSlotTable.FLAG_ALLOW_COMPONENTS | PublishedSlotTable.FLAG_FILTER_MATCH_META,
            12, 64, 0x1122_3344_5566_7788L, 0x8000_0007, 0xAABB_CCDD_EEFF_0011L, 0x0000_002A, 9876543210L
        );
        byte[] sb = new byte[PublishedSlotTable.SPEC_WIRE_BYTES];
        PublishedSlotTable.encodeSpec(sb, 0, spec);
        check(spec.equals(PublishedSlotTable.decodeSpec(sb, 0, sb.length)), "spec codec round-trip");
        check(PublishedSlotTable.decodeSpec(sb, 0, sb.length - 1) == null, "spec short rejected");
        sb[46] = 1;
        check(PublishedSlotTable.decodeSpec(sb, 0, sb.length) == null, "spec non-zero pad rejected");

        PublishedSlotTable.PublishResult pr = new PublishedSlotTable.PublishResult(
            PublishedSlotTable.STATUS_PENDING_DELTAS, 42L, 7L, 0xDEAD_BEEFL, 19, 5, 3
        );
        byte[] rb = new byte[PublishedSlotTable.RESULT_WIRE_BYTES];
        check(PublishedSlotTable.encodeResult(rb, 0, pr) == 40, "result wire len");
        check(pr.equals(PublishedSlotTable.decodeResult(rb, 0)), "result codec round-trip");

        PublishedSlotTable.Delta dl = new PublishedSlotTable.Delta(
            100L, 9L, 0xCAFE_BABEL, -1, -17, 64, 300, 55, -4, 11, 3, PublishedSlotTable.DELTA_EXTRACT, 0
        );
        byte[] db = new byte[PublishedSlotTable.DELTA_WIRE_BYTES];
        check(PublishedSlotTable.encodeDelta(db, 0, dl) == 56, "delta wire len");
        check(dl.equals(PublishedSlotTable.decodeDelta(db, 0)), "delta codec round-trip");

        // 2. Spec validation.
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(128, 1, 1, 0, 0, 64, 0L, 0, 0L, 0, 0L)), "slot >= 128 invalid");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 0x40, 0, 0, 0, 64, 0L, 0, 0L, 0, 0L)), "insertMask > 0x3F invalid");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 0, 0x80, 0, 0, 64, 0L, 0, 0L, 0, 0L)), "extractMask > 0x3F invalid");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 1, 1, 8, 0, 64, 0L, 0, 0L, 0, 0L)), "unknown flag invalid");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 1, 1, 0, 100, 64, 1L, 0, 0L, 0, 0L)), "count > 99 invalid");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 1, 1, 0, 0, 100, 0L, 0, 0L, 0, 0L)), "limit > 99 invalid");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 1, 1, 0, 0, 64, 1L, 0, 0L, 0, 0L)), "empty with itemHash invalid");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 1, 1, 2, 0, 64, 0L, 5, 0L, 0, 0L)), "empty with metaId invalid");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 1, 1, 0, 1, 64, 0L, 0, 0L, 0, 0L)), "non-empty with hash 0 invalid");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 1, 1, 0, 1, 64, 1L, 5, 0L, 0, 0L)), "metaId without ALLOW_COMPONENTS invalid");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 1, 1, 2, 1, 64, 1L, PublishedSlotTable.META_ID_INVALID, 0L, 0, 0L)), "META_ID_INVALID rejected");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 1, 1, PublishedSlotTable.FLAG_FILTER_MATCH_META, 0, 64, 0L, 0, 1L, 0, 0L)), "MATCH_META without FILTERED invalid");
        check(!PublishedSlotTable.isValidSpec(new PublishedSlotTable.SlotSpec(0, 1, 1, PublishedSlotTable.FLAG_FILTERED | PublishedSlotTable.FLAG_FILTER_MATCH_META, 0, 64, 0L, 0, 1L, 9, 0L)), "non-zero filterMeta without ALLOW_COMPONENTS invalid");

        // 3. Plain-only vs ALLOW_COMPONENTS, filters, ownership, and cross-owner re-place after eviction.
        PublishedSlotTable t = new PublishedSlotTable();
        long ownerA = 0xA1L;
        long ownerB = 0xB2L;
        PublishedSlotTable.PublishResult r0 = t.publishSlot(
            ownerA, 0, -1, 64, -1, 10,
            new PublishedSlotTable.SlotSpec(0, 0x02, 0x01, 0, 0, 16, 0L, 0, 0L, 0, 0L)
        );
        check(r0.ok() && r0.seq() == 1L && r0.epoch() == 1L, "initial publish ok");
        check(t.blockDefIdAt(0, -1, 64, -1) == 10, "blockDefId recorded");
        // Plain-only rejects non-plain stack and META_ID_INVALID; accepts plain on UP (1), rejects DOWN (0).
        check(!t.canPlace(0, -1, 64, -1, 0, 1, 50L, 7, 1, 64), "plain-only rejects metaId != 0");
        check(t.applyHostInsert(0, -1, 64, -1, 0, 1, 50L, 7, 1, 64) == 0, "plain-only insert rejects metaId != 0");
        check(t.applyHostInsert(0, -1, 64, -1, 0, 1, 50L, PublishedSlotTable.META_ID_INVALID, 1, 64) == 0, "META_ID_INVALID insert rejected");
        check(!t.canPlace(0, -1, 64, -1, 0, 0, 50L, 0, 1, 64), "wrong face rejected");
        check(!t.canPlace(0, -1, 64, -1, 0, PublishedSlotTable.FACE_UNSIDED, 50L, 0, 1, 64), "unsided rejected on sided slot");
        check(!t.canPlace(0, -1, 64, -1, 0, 1, 50L, 0, 17, 64), "empty canPlace rejects count > limit");
        check(t.canPlace(0, -1, 64, -1, 0, 1, 50L, 0, 16, 64), "empty canPlace allows count == limit");
        check(t.applyHostInsert(0, -1, 64, -1, 0, 1, 50L, 0, 12, 64) == 12, "insert 12 ok");
        // Merge guard: vanilla tryMoveInItem would move 5 (12+5=17 > limit 16), so canPlace rejects 5 and allows 4.
        check(!t.canPlace(0, -1, 64, -1, 0, 1, 50L, 0, 5, 64), "merge canPlace guards per-slot limit");
        check(t.canPlace(0, -1, 64, -1, 0, 1, 50L, 0, 4, 64), "merge canPlace allows up to limit");

        // Sparse slot 5 with FILTERED + ALLOW_COMPONENTS + FILTER_MATCH_META.
        PublishedSlotTable.PublishResult r5 = t.publishSlot(
            ownerA, 0, -1, 64, -1, 10,
            new PublishedSlotTable.SlotSpec(
                5, PublishedSlotTable.FACE_MASK_ALL, PublishedSlotTable.FACE_MASK_ALL,
                PublishedSlotTable.FLAG_FILTERED | PublishedSlotTable.FLAG_ALLOW_COMPONENTS | PublishedSlotTable.FLAG_FILTER_MATCH_META,
                0, 64, 0L, 0, 77L, 42, 0L
            )
        );
        check(r5.ok() && t.containerSize(0, -1, 64, -1) == 6, "sparse containerSize == 6");
        check(t.slotsForFace(0, -1, 64, -1, 1).length == 2, "UP exposes slots 0 and 5");
        check(t.slotsForFace(0, -1, 64, -1, 2).length == 1 && t.slotsForFace(0, -1, 64, -1, 2)[0] == 5, "NORTH exposes only slot 5");
        check(t.applyHostInsert(0, -1, 64, -1, 5, 2, 77L, 43, 1, 64) == 0, "filter rejects wrong metaId");
        check(t.applyHostInsert(0, -1, 64, -1, 5, 2, 78L, 42, 1, 64) == 0, "filter rejects wrong itemHash");
        check(t.applyHostInsert(0, -1, 64, -1, 5, 2, 77L, 42, 3, 64) == 3, "filter accepts matching item+meta");

        // Filter with filterItemHash == 0 blocks all inserts.
        check(t.publishSlot(ownerA, 0, -1, 64, -1, 10,
            new PublishedSlotTable.SlotSpec(2, 0x3F, 0x3F, PublishedSlotTable.FLAG_FILTERED, 0, 64, 0L, 0, 0L, 0, 0L)).ok(), "blocked filter slot");
        check(t.applyHostInsert(0, -1, 64, -1, 2, 1, 50L, 0, 1, 64) == 0, "zero filter hash blocks insert");

        // Cross-mod ownership rejection.
        check(t.publishSlot(ownerB, 0, -1, 64, -1, 11,
            new PublishedSlotTable.SlotSpec(1, 0x3F, 0x3F, 0, 0, 64, 0L, 0, 0L, 0, 0L)).status()
            == PublishedSlotTable.STATUS_NOT_OWNER, "other owner rejected");
        check(!t.unpublish(ownerB, 0, -1, 64, -1, PublishedSlotTable.SLOT_ALL), "other owner cannot unpublish");

        // Pending delta blocks ownerA overwrite even before/after chunk eviction (negative chunk -1, -1).
        check(t.publishSlot(ownerA, 0, -1, 64, -1, 10,
            new PublishedSlotTable.SlotSpec(0, 0x02, 0x01, 0, 0, 16, 0L, 0, 0L, 0, r0.seq())).status()
            == PublishedSlotTable.STATUS_PENDING_DELTAS, "pending delta blocks active overwrite");
        check(t.evictChunk(0, -1, -1) == 1, "negative-coord chunk eviction removes position");
        check(!t.hasAnyActive() && t.activeSlotCount() == 0, "evicted chunk clears active slots");
        check(t.pendingDeltasForOwner(ownerA) == 2, "evicted chunk retains ownerA pending deltas");
        check(t.publishSlot(ownerA, 0, -1, 64, -1, 10,
            new PublishedSlotTable.SlotSpec(0, 0x02, 0x01, 0, 0, 16, 0L, 0, 0L, 0, 0L)).status()
            == PublishedSlotTable.STATUS_PENDING_DELTAS, "pending delta blocks re-bind after eviction");

        // Owner B may publish at the now-evicted position without colliding with owner A's pending deltas.
        PublishedSlotTable.PublishResult rb0 = t.publishSlot(ownerB, 0, -1, 64, -1, 11,
            new PublishedSlotTable.SlotSpec(0, 0x3F, 0x3F, 0, 2, 64, 99L, 0, 0L, 0, 0L));
        check(rb0.ok() && rb0.epoch() > r5.epoch(), "ownerB binds evicted pos with fresh epoch");

        // reconcileHostSlot: zero-diff no-op, stale epoch null, item swap emits EXTRACT then INSERT.
        check(t.reconcileHostSlot(0, -1, 64, -1, 0, r0.epoch(), 99L, 0, 2) == null, "stale epoch rejected");
        PublishedSlotTable.SlotSnapshot same = t.reconcileHostSlot(0, -1, 64, -1, 0, rb0.epoch(), 99L, 0, 2);
        check(same != null && same.seq() == rb0.seq() && t.pendingDeltasForOwner(ownerB) == 0, "zero-diff reconcile emits 0 deltas");
        PublishedSlotTable.SlotSnapshot swapped = t.reconcileHostSlot(0, -1, 64, -1, 0, rb0.epoch(), 100L, 0, 5);
        check(swapped != null && swapped.itemHash() == 100L && swapped.count() == 5, "swap updates slot");
        java.util.ArrayList<PublishedSlotTable.Delta> bDeltas = new java.util.ArrayList<>();
        check(t.drainDeltas(ownerB, 10, bDeltas) == 0 && bDeltas.size() == 2, "swap emits 2 ordered deltas");
        check(bDeltas.get(0).kind() == PublishedSlotTable.DELTA_EXTRACT && bDeltas.get(0).itemHash() == 99L && bDeltas.get(0).delta() == -2, "swap delta 0 extract");
        check(bDeltas.get(1).kind() == PublishedSlotTable.DELTA_INSERT && bDeltas.get(1).itemHash() == 100L && bDeltas.get(1).delta() == 5, "swap delta 1 insert");
        check(bDeltas.get(0).seq() < bDeltas.get(1).seq() && bDeltas.get(1).seq() == swapped.seq(), "swap seq strictly ordered");

        // Encoded drain respects buffer cap without losing remaining delta.
        byte[] drainBuf = new byte[PublishedSlotTable.DRAIN_RESP_HEADER_BYTES + PublishedSlotTable.DELTA_WIRE_BYTES];
        int nBytes = t.drainDeltasEncoded(ownerA, 10, drainBuf, drainBuf.length);
        check(nBytes == drainBuf.length, "encoded drain fits 1 delta");
        check(PublishedSlotTable.getLe32(drainBuf, 0) == 1 && PublishedSlotTable.getLe32(drainBuf, 4) == 1, "encoded drain written=1 rem=1");
        PublishedSlotTable.Delta a0 = PublishedSlotTable.decodeDelta(drainBuf, 8);
        check(a0.slot() == 0 && a0.itemHash() == 50L && a0.delta() == 12, "encoded delta 0 exact");
        nBytes = t.drainDeltasEncoded(ownerA, 10, drainBuf, drainBuf.length);
        check(PublishedSlotTable.getLe32(drainBuf, 0) == 1 && PublishedSlotTable.getLe32(drainBuf, 4) == 0, "encoded drain second delta");
        PublishedSlotTable.Delta a1 = PublishedSlotTable.decodeDelta(drainBuf, 8);
        check(a1.slot() == 5 && a1.itemHash() == 77L && a1.metaId() == 42 && a1.delta() == 3, "encoded delta 1 preserves metaId");

        // 4. Compact bounds and per-owner delta fairness.
        PublishedSlotTable small = new PublishedSlotTable(2, 3, 4, 2);
        check(small.publishSlot(ownerA, 0, 0, 64, 0, 1, new PublishedSlotTable.SlotSpec(0, 0x3F, 0x3F, 0, 0, 64, 0L, 0, 0L, 0, 0L)).ok(), "small p0 s0");
        check(small.publishSlot(ownerA, 0, 0, 64, 0, 1, new PublishedSlotTable.SlotSpec(1, 0x3F, 0x3F, 0, 0, 64, 0L, 0, 0L, 0, 0L)).ok(), "small p0 s1");
        check(small.publishSlot(ownerB, 0, 1, 64, 0, 1, new PublishedSlotTable.SlotSpec(0, 0x3F, 0x3F, 0, 0, 64, 0L, 0, 0L, 0, 0L)).ok(), "small p1 s0");
        check(small.publishSlot(ownerB, 0, 2, 64, 0, 1, new PublishedSlotTable.SlotSpec(0, 0x3F, 0x3F, 0, 0, 64, 0L, 0, 0L, 0, 0L)).status()
            == PublishedSlotTable.STATUS_FULL, "maxPositions enforced");
        check(small.publishSlot(ownerB, 0, 1, 64, 0, 1, new PublishedSlotTable.SlotSpec(1, 0x3F, 0x3F, 0, 0, 64, 0L, 0, 0L, 0, 0L)).status()
            == PublishedSlotTable.STATUS_FULL, "maxTotalSlots enforced");
        check(small.applyHostInsert(0, 0, 64, 0, 0, 1, 10L, 0, 1, 64) == 1, "ownerA delta 1");
        check(small.applyHostInsert(0, 0, 64, 0, 0, 1, 10L, 0, 1, 64) == 1, "ownerA delta 2");
        check(small.applyHostInsert(0, 0, 64, 0, 0, 1, 10L, 0, 1, 64) == 0, "ownerA paused at per-owner cap");
        check(small.applyHostInsert(0, 1, 64, 0, 0, 1, 10L, 0, 1, 64) == 1, "ownerB not starved by ownerA");
        check(small.applyHostInsert(0, 1, 64, 0, 0, 1, 10L, 0, 1, 64) == 1, "ownerB delta 2");
        check(small.applyHostInsert(0, 1, 64, 0, 0, 1, 10L, 0, 1, 64) == 0, "global soft cap pauses moves");
        small.clearAll();
        check(!small.hasAnyActive() && small.totalPendingDeltas() == 0, "clearAll wipes active and pending");
    }

    private static int findItemKind(long[] hashes, int[] metas, long h, int m) {
        for (int i = 0; i < hashes.length; i++) {
            if (hashes[i] == h && metas[i] == m) {
                return i;
            }
        }
        return -1;
    }

    private static void testPublishedSlotRandomizedConservation() {
        final long[] seeds = { 0x6D61_7272_6F77_0481L, 0x2026_1225_CAFE_BABEL };
        final int stepsPerSeed = 10_000;
        final long[] itemHashes = { 0x1001L, 0x1002L, 0x1003L, 0x1001L, 0x1004L };
        final int[] itemMetas = { 0, 0, 0, 42, 99 };
        final int[] itemMaxStack = { 64, 16, 1, 16, 1 };
        final int kinds = itemHashes.length;
        final int[] posX = { 0, 1, -20 };
        final int[] posZ = { 0, 0, -5 };
        final int numPos = posX.length;
        final int numSlots = 4;
        final int[] limits = { 1, 4, 16, 64 };
        final long owner = 0x0481_ABCD_1234L;

        int totalInserts = 0;
        int totalExtracts = 0;
        int totalProduces = 0;
        int totalConsumes = 0;
        int totalStaleRejected = 0;
        int totalPendingRejected = 0;
        int totalUnloads = 0;
        int totalReloads = 0;
        int totalEvictions = 0;
        int totalSwaps = 0;

        for (long seed : seeds) {
            java.util.SplittableRandom rng = new java.util.SplittableRandom(seed);
            PublishedSlotTable table = new PublishedSlotTable();

            long[] hopperPool = new long[kinds];
            long[] modReserve = new long[kinds];
            long[] initialTotal = new long[kinds];
            for (int k = 0; k < kinds; k++) {
                hopperPool[k] = 500;
                modReserve[k] = 500;
                initialTotal[k] = 1_000;
            }

            // Mod-owned inventory view (persisted across unload/reload; seq is NOT persisted on reload).
            int[][] modKind = new int[numPos][numSlots];
            int[][] modCount = new int[numPos][numSlots];
            long[][] modSeq = new long[numPos][numSlots];
            int[][] slotLimit = new int[numPos][numSlots];
            int[][] slotInsMask = new int[numPos][numSlots];
            int[][] slotExtMask = new int[numPos][numSlots];
            int[][] slotFlags = new int[numPos][numSlots];
            long[][] slotFilterHash = new long[numPos][numSlots];
            int[][] slotFilterMeta = new int[numPos][numSlots];

            for (int p = 0; p < numPos; p++) {
                for (int s = 0; s < numSlots; s++) {
                    modKind[p][s] = -1;
                    slotLimit[p][s] = limits[(p + s) % limits.length];
                    slotInsMask[p][s] = (s == 0) ? 0x02 : (s == 1 ? 0x3C : (s == 2 ? 0x3F : 0x00));
                    slotExtMask[p][s] = (s == 0) ? 0x01 : (s == 1 ? 0x01 : (s == 2 ? 0x3F : 0x3F));
                    slotFlags[p][s] = (s == 2) ? PublishedSlotTable.FLAG_ALLOW_COMPONENTS
                        : (s == 1 ? PublishedSlotTable.FLAG_FILTERED : 0);
                    slotFilterHash[p][s] = (s == 1) ? itemHashes[0] : 0L;
                    slotFilterMeta[p][s] = 0;
                    // Seed some slots initially.
                    if (s == 3) {
                        modKind[p][s] = 0;
                        modCount[p][s] = 8;
                        modReserve[0] -= 8;
                    }
                    PublishedSlotTable.PublishResult pr = table.publishSlot(
                        owner, 0, posX[p], 64, posZ[p], 1,
                        new PublishedSlotTable.SlotSpec(
                            s, slotInsMask[p][s], slotExtMask[p][s], slotFlags[p][s],
                            modCount[p][s], slotLimit[p][s],
                            modKind[p][s] < 0 ? 0L : itemHashes[modKind[p][s]],
                            modKind[p][s] < 0 ? 0 : itemMetas[modKind[p][s]],
                            slotFilterHash[p][s], slotFilterMeta[p][s], 0L
                        )
                    );
                    check(pr.ok(), "seed publish ok");
                    modSeq[p][s] = pr.seq();
                }
            }

            boolean modLoaded = true;
            long lastDrainedSeq = 0L;
            java.util.ArrayList<PublishedSlotTable.Delta> drainBuf = new java.util.ArrayList<>();

            for (int step = 0; step < stepsPerSeed; step++) {
                int p = rng.nextInt(numPos);
                int s = rng.nextInt(numSlots);
                int x = posX[p];
                int z = posZ[p];
                int face = rng.nextInt(6);
                int action = rng.nextInt(100);
                // When unloaded, keep testing rejected hopper ops ~80% of the time and reload ~20% so
                // the mod spends most of the run actively moving items across dozens of reload cycles.
                if (!modLoaded && rng.nextInt(5) == 0) {
                    action = 99;
                }

                if (action < 22) {
                    // Hopper/dropper insert (1 item via canPlace + reconcileHostSlot, simulating tryMoveInItem).
                    PublishedSlotTable.SlotSnapshot curSnap = table.snapshotSlot(0, x, 64, z, s);
                    if (curSnap != null && curSnap.insertMask() != 0 && rng.nextInt(10) < 7) {
                        face = Integer.numberOfTrailingZeros(curSnap.insertMask());
                    }
                    int k = rng.nextInt(kinds);
                    if (curSnap != null && rng.nextInt(10) < 7) {
                        if (curSnap.count() > 0) {
                            k = findItemKind(itemHashes, itemMetas, curSnap.itemHash(), curSnap.metaId());
                        } else if ((curSnap.flags() & PublishedSlotTable.FLAG_FILTERED) != 0) {
                            k = 0;
                        } else if ((curSnap.flags() & PublishedSlotTable.FLAG_ALLOW_COMPONENTS) == 0) {
                            k = rng.nextInt(3);
                        }
                    }
                    int want = (action < 14) ? 1 : (1 + rng.nextInt(8));
                    if (hopperPool[k] >= want) {
                        boolean ok = table.canPlace(0, x, 64, z, s, face, itemHashes[k], itemMetas[k], want, itemMaxStack[k]);
                        if (!modLoaded) {
                            check(!ok, "hopper insert rejected while mod unloaded");
                        }
                        if (ok) {
                            PublishedSlotTable.SlotSnapshot snap = table.snapshotSlot(0, x, 64, z, s);
                            int move = snap.count() == 0
                                ? want
                                : Math.min(want, itemMaxStack[k] - snap.count());
                            check(move > 0 && snap.count() + move <= Math.min(snap.limit(), itemMaxStack[k]),
                                "canPlace respects effective limit");
                            PublishedSlotTable.SlotSnapshot upd = table.reconcileHostSlot(
                                0, x, 64, z, s, snap.epoch(), itemHashes[k], itemMetas[k], snap.count() + move
                            );
                            check(upd != null, "reconcile insert succeeds");
                            hopperPool[k] -= move;
                            totalInserts++;
                        }
                    }
                } else if (action < 34) {
                    // Multi-item partial hopper insert via applyHostInsert (plus occasional invalid meta probe).
                    if (rng.nextInt(10) == 0) {
                        check(table.applyHostInsert(0, x, 64, z, s, face, itemHashes[0], PublishedSlotTable.META_ID_INVALID, 1, 64) == 0,
                            "invalid meta always rejected");
                    } else {
                        PublishedSlotTable.SlotSnapshot curSnap = table.snapshotSlot(0, x, 64, z, s);
                        if (curSnap != null && curSnap.insertMask() != 0 && rng.nextInt(10) < 7) {
                            face = Integer.numberOfTrailingZeros(curSnap.insertMask());
                        }
                        int k = rng.nextInt(kinds);
                        if (curSnap != null && rng.nextInt(10) < 7) {
                            if (curSnap.count() > 0) {
                                k = findItemKind(itemHashes, itemMetas, curSnap.itemHash(), curSnap.metaId());
                            } else if ((curSnap.flags() & PublishedSlotTable.FLAG_FILTERED) != 0) {
                                k = 0;
                            } else if ((curSnap.flags() & PublishedSlotTable.FLAG_ALLOW_COMPONENTS) == 0) {
                                k = rng.nextInt(3);
                            }
                        }
                        int avail = (int) Math.min(hopperPool[k], 1 + rng.nextInt(12));
                        if (avail > 0) {
                            int moved = table.applyHostInsert(0, x, 64, z, s, face, itemHashes[k], itemMetas[k], avail, itemMaxStack[k]);
                            if (!modLoaded) {
                                check(moved == 0, "applyHostInsert rejected while mod unloaded");
                            }
                            if (itemMetas[k] != 0 && (slotFlags[p][s] & PublishedSlotTable.FLAG_ALLOW_COMPONENTS) == 0) {
                                check(moved == 0, "component item never accepted by plain-only slot");
                            }
                            hopperPool[k] -= moved;
                            if (moved > 0) {
                                totalInserts++;
                            }
                        }
                    }
                } else if (action < 52) {
                    // Hopper extract (including simulated full-hopper rollback).
                    if (rng.nextInt(4) == 0) {
                        PublishedSlotTable.SlotSnapshot snap = table.snapshotSlot(0, x, 64, z, s);
                        if (snap != null && snap.count() > 0 && table.canTake(0, x, 64, z, s, face, snap.itemHash(), snap.metaId())) {
                            int beforePend = table.totalPendingDeltas();
                            PublishedSlotTable.SlotSnapshot rb = table.reconcileHostSlot(
                                0, x, 64, z, s, snap.epoch(), snap.itemHash(), snap.metaId(), snap.count()
                            );
                            check(rb != null && rb.seq() == snap.seq() && table.totalPendingDeltas() == beforePend,
                                "full-hopper rollback emits zero deltas");
                        }
                    } else {
                        PublishedSlotTable.SlotSnapshot curSnap = table.snapshotSlot(0, x, 64, z, s);
                        if (curSnap != null && curSnap.extractMask() != 0 && rng.nextInt(10) < 7) {
                            face = Integer.numberOfTrailingZeros(curSnap.extractMask());
                        }
                        int want = rng.nextBoolean() ? 1 : (1 + rng.nextInt(6));
                        PublishedSlotTable.Extracted ex = table.applyHostExtract(0, x, 64, z, s, face, want);
                        if (!modLoaded) {
                            check(ex.count() == 0, "extract rejected while mod unloaded");
                        }
                        if (ex.count() > 0) {
                            int k = findItemKind(itemHashes, itemMetas, ex.itemHash(), ex.metaId());
                            check(k >= 0, "extracted item kind known");
                            hopperPool[k] += ex.count();
                            totalExtracts++;
                        }
                    }
                } else if (action < 56) {
                    // Direct setItem swap on an active slot (plain item only on plain slots).
                    PublishedSlotTable.SlotSnapshot snap = table.snapshotSlot(0, x, 64, z, s);
                    if (snap != null && table.canAcceptDeltaAt(0, x, 64, z, 2)) {
                        boolean allowComp = (snap.flags() & PublishedSlotTable.FLAG_ALLOW_COMPONENTS) != 0;
                        int k = allowComp ? rng.nextInt(kinds) : rng.nextInt(3);
                        int put = (int) Math.min(hopperPool[k], Math.min(itemMaxStack[k], rng.nextInt(4)));
                        if (snap.count() > 0) {
                            int oldK = findItemKind(itemHashes, itemMetas, snap.itemHash(), snap.metaId());
                            hopperPool[oldK] += snap.count();
                        }
                        long nh = put == 0 ? 0L : itemHashes[k];
                        int nm = put == 0 ? 0 : itemMetas[k];
                        PublishedSlotTable.SlotSnapshot upd = table.reconcileHostSlot(0, x, 64, z, s, snap.epoch(), nh, nm, put);
                        check(upd != null, "direct setItem reconcile ok");
                        hopperPool[k] -= put;
                        totalSwaps++;
                    }
                } else if (action < 66) {
                    // Mod drain (partial or full) when loaded.
                    if (modLoaded) {
                        int batch = rng.nextBoolean() ? (1 + rng.nextInt(4)) : 64;
                        drainBuf.clear();
                        table.drainDeltas(owner, batch, drainBuf);
                        for (PublishedSlotTable.Delta d : drainBuf) {
                            check(d.seq() > lastDrainedSeq, "drained seq strictly monotonic");
                            lastDrainedSeq = d.seq();
                            int dp = -1;
                            for (int i = 0; i < numPos; i++) {
                                if (posX[i] == d.x() && posZ[i] == d.z()) {
                                    dp = i;
                                    break;
                                }
                            }
                            check(dp >= 0, "delta pos valid");
                            int ds = d.slot();
                            int dk = findItemKind(itemHashes, itemMetas, d.itemHash(), d.metaId());
                            check(dk >= 0, "delta item kind valid");
                            if (d.delta() > 0) {
                                check(modCount[dp][ds] == 0 || modKind[dp][ds] == dk, "insert delta matches mod slot item");
                                modKind[dp][ds] = dk;
                                modCount[dp][ds] += d.delta();
                            } else {
                                check(modKind[dp][ds] == dk && modCount[dp][ds] + d.delta() >= 0, "extract delta valid on mod slot");
                                modCount[dp][ds] += d.delta();
                                if (modCount[dp][ds] == 0) {
                                    modKind[dp][ds] = -1;
                                }
                            }
                            check(modCount[dp][ds] == d.newCount(), "delta newCount matches replayed mod slot");
                            if (table.snapshotSlot(0, posX[dp], 64, posZ[dp], ds) != null) {
                                modSeq[dp][ds] = d.seq();
                            } else {
                                modSeq[dp][ds] = 0L;
                            }
                        }
                        // Re-bind any inactive slot that is now fully drained (simulating mod tick after reload/chunk-load).
                        if (rng.nextInt(3) == 0) {
                            for (int i = 0; i < numPos; i++) {
                                for (int j = 0; j < numSlots; j++) {
                                    if (table.snapshotSlot(0, posX[i], 64, posZ[i], j) == null) {
                                        int mk = modKind[i][j];
                                        PublishedSlotTable.PublishResult pr = table.publishSlot(
                                            owner, 0, posX[i], 64, posZ[i], 1,
                                            new PublishedSlotTable.SlotSpec(
                                                j, slotInsMask[i][j], slotExtMask[i][j], slotFlags[i][j],
                                                modCount[i][j], slotLimit[i][j],
                                                mk < 0 ? 0L : itemHashes[mk], mk < 0 ? 0 : itemMetas[mk],
                                                slotFilterHash[i][j], slotFilterMeta[i][j], 0L
                                            )
                                        );
                                        if (pr.ok()) {
                                            modSeq[i][j] = pr.seq();
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else if (action < 75) {
                    // Mod produce (move from modReserve into slot via CAS publishSlot).
                    if (modLoaded) {
                        boolean allowComp = (slotFlags[p][s] & PublishedSlotTable.FLAG_ALLOW_COMPONENTS) != 0;
                        int k = modCount[p][s] > 0 ? modKind[p][s] : (allowComp ? rng.nextInt(kinds) : rng.nextInt(3));
                        int add = 1 + rng.nextInt(5);
                        if (modReserve[k] >= add && modCount[p][s] + add <= PublishedSlotTable.MAX_SLOT_LIMIT
                            && (allowComp || itemMetas[k] == 0)) {
                            int newCount = modCount[p][s] + add;
                            PublishedSlotTable.PublishResult pr = table.publishSlot(
                                owner, 0, x, 64, z, 1,
                                new PublishedSlotTable.SlotSpec(
                                    s, slotInsMask[p][s], slotExtMask[p][s], slotFlags[p][s],
                                    newCount, slotLimit[p][s], itemHashes[k], itemMetas[k],
                                    slotFilterHash[p][s], slotFilterMeta[p][s], modSeq[p][s]
                                )
                            );
                            if (pr.ok()) {
                                modReserve[k] -= add;
                                modKind[p][s] = k;
                                modCount[p][s] = newCount;
                                modSeq[p][s] = pr.seq();
                                totalProduces++;
                            } else if (pr.status() == PublishedSlotTable.STATUS_PENDING_DELTAS) {
                                totalPendingRejected++;
                            } else if (pr.status() == PublishedSlotTable.STATUS_STALE_SEQ) {
                                if (pr.seq() == 0L) {
                                    modSeq[p][s] = 0L;
                                }
                                totalStaleRejected++;
                            }
                        }
                    }
                } else if (action < 84) {
                    // Mod consume (move from slot into modReserve via CAS publishSlot).
                    if (modLoaded && modCount[p][s] > 0) {
                        int k = modKind[p][s];
                        int take = 1 + rng.nextInt(modCount[p][s]);
                        int newCount = modCount[p][s] - take;
                        long nh = newCount == 0 ? 0L : itemHashes[k];
                        int nm = newCount == 0 ? 0 : itemMetas[k];
                        PublishedSlotTable.PublishResult pr = table.publishSlot(
                            owner, 0, x, 64, z, 1,
                            new PublishedSlotTable.SlotSpec(
                                s, slotInsMask[p][s], slotExtMask[p][s], slotFlags[p][s],
                                newCount, slotLimit[p][s], nh, nm,
                                slotFilterHash[p][s], slotFilterMeta[p][s], modSeq[p][s]
                            )
                        );
                        if (pr.ok()) {
                            modReserve[k] += take;
                            modCount[p][s] = newCount;
                            if (newCount == 0) {
                                modKind[p][s] = -1;
                            }
                            modSeq[p][s] = pr.seq();
                            totalConsumes++;
                        } else if (pr.status() == PublishedSlotTable.STATUS_PENDING_DELTAS) {
                            totalPendingRejected++;
                        } else if (pr.status() == PublishedSlotTable.STATUS_STALE_SEQ) {
                            if (pr.seq() == 0L) {
                                modSeq[p][s] = 0L;
                            }
                            totalStaleRejected++;
                        }
                    }
                } else if (action < 90) {
                    // Mod stale-seq bogus overwrite attempt: MUST be rejected and never alter items.
                    if (modLoaded) {
                        PublishedSlotTable.SlotSnapshot snap = table.snapshotSlot(0, x, 64, z, s);
                        long bogusSeq = (snap == null)
                            ? (1L + rng.nextInt(50))
                            : (rng.nextBoolean() ? 0L : (snap.seq() - 1L));
                        if (snap == null || bogusSeq != snap.seq()) {
                            PublishedSlotTable.PublishResult pr = table.publishSlot(
                                owner, 0, x, 64, z, 1,
                                new PublishedSlotTable.SlotSpec(
                                    s, 0x3F, 0x3F, 0, 64, 64, itemHashes[0], 0, 0L, 0, bogusSeq
                                )
                            );
                            check(!pr.ok(), "stale seq overwrite MUST fail");
                            check(pr.status() == PublishedSlotTable.STATUS_STALE_SEQ
                                || pr.status() == PublishedSlotTable.STATUS_PENDING_DELTAS,
                                "stale seq returns STALE_SEQ or PENDING_DELTAS");
                            totalStaleRejected++;
                        }
                    }
                } else if (action < 94) {
                    // Mod re-publish (bind inactive slot or rotate limit/masks without changing count).
                    if (modLoaded) {
                        int k = modKind[p][s];
                        int newLim = limits[rng.nextInt(limits.length)];
                        int newIns = rng.nextInt(64);
                        int newExt = rng.nextInt(64);
                        PublishedSlotTable.PublishResult pr = table.publishSlot(
                            owner, 0, x, 64, z, 1,
                            new PublishedSlotTable.SlotSpec(
                                s, newIns, newExt, slotFlags[p][s],
                                modCount[p][s], newLim,
                                k < 0 ? 0L : itemHashes[k], k < 0 ? 0 : itemMetas[k],
                                slotFilterHash[p][s], slotFilterMeta[p][s], modSeq[p][s]
                            )
                        );
                        if (pr.ok()) {
                            slotLimit[p][s] = newLim;
                            slotInsMask[p][s] = newIns;
                            slotExtMask[p][s] = newExt;
                            modSeq[p][s] = pr.seq();
                        } else if (pr.status() == PublishedSlotTable.STATUS_STALE_SEQ && pr.seq() == 0L) {
                            modSeq[p][s] = 0L;
                        }
                    }
                } else if (action < 97) {
                    // Unpublish, block break/replace eviction, or chunk unload eviction.
                    int sub = rng.nextInt(3);
                    if (sub == 0 && modLoaded) {
                        int target = rng.nextBoolean() ? s : PublishedSlotTable.SLOT_ALL;
                        if (table.unpublish(owner, 0, x, 64, z, target)) {
                            if (target == PublishedSlotTable.SLOT_ALL) {
                                java.util.Arrays.fill(modSeq[p], 0L);
                            } else {
                                modSeq[p][s] = 0L;
                            }
                            totalEvictions++;
                        }
                    } else if (sub == 1) {
                        if (table.evictPosition(0, x, 64, z)) {
                            totalEvictions++;
                        }
                    } else {
                        if (table.evictChunk(0, x >> 4, z >> 4) > 0) {
                            totalEvictions++;
                        }
                    }
                } else {
                    // Mod unload / reload (forgetting seq on reload, proving PENDING_DELTAS protects in-flight items).
                    if (modLoaded) {
                        table.unloadOwner(owner);
                        modLoaded = false;
                        check(!table.hasAnyActive(), "unloadOwner removes all active slots");
                        totalUnloads++;
                    } else {
                        modLoaded = true;
                        for (int i = 0; i < numPos; i++) {
                            java.util.Arrays.fill(modSeq[i], 0L);
                        }
                        // Attempt premature publish before draining (only succeeds for slots with 0 pending deltas).
                        for (int i = 0; i < numPos; i++) {
                            for (int j = 0; j < numSlots; j++) {
                                int k = modKind[i][j];
                                PublishedSlotTable.PublishResult pr = table.publishSlot(
                                    owner, 0, posX[i], 64, posZ[i], 1,
                                    new PublishedSlotTable.SlotSpec(
                                        j, slotInsMask[i][j], slotExtMask[i][j], slotFlags[i][j],
                                        modCount[i][j], slotLimit[i][j],
                                        k < 0 ? 0L : itemHashes[k], k < 0 ? 0 : itemMetas[k],
                                        slotFilterHash[i][j], slotFilterMeta[i][j], 0L
                                    )
                                );
                                if (pr.ok()) {
                                    modSeq[i][j] = pr.seq();
                                } else {
                                    check(pr.status() == PublishedSlotTable.STATUS_PENDING_DELTAS,
                                        "reload publish only blocked by PENDING_DELTAS");
                                    totalPendingRejected++;
                                }
                            }
                        }
                        totalReloads++;
                    }
                }

                // Per-step exact conservation invariant across EVERY (itemHash, metaId) kind.
                long[] seen = new long[kinds];
                for (int k = 0; k < kinds; k++) {
                    seen[k] = hopperPool[k] + modReserve[k];
                }
                for (int i = 0; i < numPos; i++) {
                    for (int j = 0; j < numSlots; j++) {
                        if (modCount[i][j] > 0) {
                            seen[modKind[i][j]] += modCount[i][j];
                        }
                    }
                }
                List<PublishedSlotTable.Delta> pending = table.peekPendingDeltasForTest(owner);
                for (PublishedSlotTable.Delta d : pending) {
                    int dk = findItemKind(itemHashes, itemMetas, d.itemHash(), d.metaId());
                    seen[dk] += d.delta();
                }
                for (int k = 0; k < kinds; k++) {
                    if (seen[k] != initialTotal[k]) {
                        throw new AssertionError(
                            "FAIL: conservation broken seed=" + seed + " step=" + step
                                + " kind=" + k + " got=" + seen[k] + " want=" + initialTotal[k]
                        );
                    }
                }
                checks++;
            }

            // Final reload + full drain: verify 0 pending deltas and exact host/mod/world equality.
            drainBuf.clear();
            while (true) {
                int rem = table.drainDeltas(owner, 64, drainBuf);
                if (rem == 0) {
                    break;
                }
            }
            for (PublishedSlotTable.Delta d : drainBuf) {
                check(d.seq() > lastDrainedSeq, "final drain seq monotonic");
                lastDrainedSeq = d.seq();
                int dp = -1;
                for (int i = 0; i < numPos; i++) {
                    if (posX[i] == d.x() && posZ[i] == d.z()) {
                        dp = i;
                        break;
                    }
                }
                int ds = d.slot();
                int dk = findItemKind(itemHashes, itemMetas, d.itemHash(), d.metaId());
                if (d.delta() > 0) {
                    modKind[dp][ds] = dk;
                    modCount[dp][ds] += d.delta();
                } else {
                    modCount[dp][ds] += d.delta();
                    if (modCount[dp][ds] == 0) {
                        modKind[dp][ds] = -1;
                    }
                }
                check(modCount[dp][ds] == d.newCount(), "final delta newCount exact");
            }
            check(table.totalPendingDeltas() == 0, "final pending deltas == 0");
            long[] endTotal = new long[kinds];
            for (int k = 0; k < kinds; k++) {
                endTotal[k] = hopperPool[k] + modReserve[k];
            }
            for (int i = 0; i < numPos; i++) {
                for (int j = 0; j < numSlots; j++) {
                    if (modCount[i][j] > 0) {
                        endTotal[modKind[i][j]] += modCount[i][j];
                    }
                    PublishedSlotTable.SlotSnapshot snap = table.snapshotSlot(0, posX[i], 64, posZ[i], j);
                    if (snap != null) {
                        check(snap.count() == modCount[i][j], "final active slot count matches mod");
                        long wantH = modCount[i][j] == 0 ? 0L : itemHashes[modKind[i][j]];
                        int wantM = modCount[i][j] == 0 ? 0 : itemMetas[modKind[i][j]];
                        check(snap.itemHash() == wantH && snap.metaId() == wantM, "final active slot item+meta matches mod");
                    }
                }
            }
            for (int k = 0; k < kinds; k++) {
                check(endTotal[k] == initialTotal[k], "final total conserved for kind " + k);
            }
        }

        check(totalInserts > 500, "coverage inserts=" + totalInserts);
        check(totalExtracts > 200, "coverage extracts=" + totalExtracts);
        check(totalProduces > 100, "coverage produces=" + totalProduces);
        check(totalConsumes > 50, "coverage consumes=" + totalConsumes);
        check(totalStaleRejected > 100, "coverage staleRejected=" + totalStaleRejected);
        check(totalPendingRejected > 50, "coverage pendingRejected=" + totalPendingRejected);
        check(totalUnloads > 20 && totalReloads > 20, "coverage unloads=" + totalUnloads + " reloads=" + totalReloads);
        check(totalEvictions > 50, "coverage evictions=" + totalEvictions);
        check(totalSwaps > 50, "coverage swaps=" + totalSwaps);
        check(totalInserts + totalExtracts + totalProduces + totalConsumes + totalSwaps >= 5_000,
            "coverage total committed moves >= 5000, got "
                + (totalInserts + totalExtracts + totalProduces + totalConsumes + totalSwaps));
        System.out.println(
            "[ContainerTransferTest] conservation 20000 steps OK (ins=" + totalInserts
                + " ext=" + totalExtracts + " prod=" + totalProduces + " cons=" + totalConsumes
                + " swap=" + totalSwaps + " staleRej=" + totalStaleRejected
                + " pendRej=" + totalPendingRejected + " unload=" + totalUnloads
                + " reload=" + totalReloads + " evict=" + totalEvictions + ")"
        );
    }
}
