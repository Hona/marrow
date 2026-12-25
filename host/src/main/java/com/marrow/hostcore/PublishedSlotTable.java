package com.marrow.hostcore;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/**
 * Thread-safe, host-authoritative table of mod-published block container slots exposed to vanilla
 * hoppers and droppers, paired with ordered, sequenced delta queues and a flat little-endian wire
 * codec for {@link HostCoreRuntime#CFG_HOST_SYNC_CALL}.
 *
 * <p>Between mod server hooks, this table is the single source of truth for every active published
 * slot. Every vanilla-side mutation increments the monotonic {@code seq} and appends an exact
 * single-item {@link Delta} to the owning mod's FIFO queue. Mod-side {@link #publishSlot} calls
 * reject while any delta for {@code (ownerKey, pos, slot)} remains undrained
 * ({@link #STATUS_PENDING_DELTAS}) or when {@code expectedSeq} does not match the active slot's
 * current {@code seq} ({@link #STATUS_STALE_SEQ}), so a stale write can never clobber or duplicate
 * an in-flight hopper move.
 *
 * <p>Unpublishing, block removal, chunk unload, and mod unload remove active slot bindings
 * immediately (stopping further hopper I/O) while retaining all undrained deltas until the owning
 * mod drains them or the world resets via {@link #clearAll()}.
 */
public final class PublishedSlotTable {
    /** Inclusive start of {@link PublishedSlotTable}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int CONTAINER_SYNC_OP_BASE = 50;
    /** Inclusive end of {@link PublishedSlotTable}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int CONTAINER_SYNC_OP_END = 99;

    /** Synchronous host upcall opcode: publish or CAS-update one slot. */
    public static final int SYNC_OP_PUBLISH_SLOT = 50;
    /** Synchronous host upcall opcode: unpublish one slot or an entire position. */
    public static final int SYNC_OP_UNPUBLISH = 51;
    /** Synchronous host upcall opcode: drain ordered pending deltas for one owner. */
    public static final int SYNC_OP_DRAIN_DELTAS = 52;
    /** Synchronous host upcall opcode: suspend/remove active slots for one unloaded owner. */
    public static final int SYNC_OP_UNLOAD_OWNER = 53;
    /** Synchronous host upcall opcode: suspend/remove all active slots while keeping deltas. */
    public static final int SYNC_OP_UNLOAD_ALL = 54;

    /** Maximum distinct active {@code (dim, x, y, z)} positions. */
    public static final int MAX_POSITIONS = 16_384;
    /** Maximum slot index count per position ({@code 0..MAX_SLOTS_PER_POS - 1}). */
    public static final int MAX_SLOTS_PER_POS = 128;
    /** Maximum total active published slots across all positions. */
    public static final int MAX_TOTAL_SLOTS = 65_536;
    /** Maximum slot count and limit (matches vanilla {@code Item.ABSOLUTE_MAX_STACK_SIZE}). */
    public static final int MAX_SLOT_LIMIT = 99;
    /** Soft global cap on queued undrained deltas; new hopper moves pause once reached. */
    public static final int MAX_PENDING_DELTAS_SOFT = 16_384;
    /** Soft per-owner cap on queued undrained deltas so one stalled mod cannot starve others. */
    public static final int MAX_PENDING_DELTAS_PER_OWNER = 8_192;
    /** Maximum deltas returned by one {@link #SYNC_OP_DRAIN_DELTAS} call (fits in 4 KiB scratch). */
    public static final int MAX_DRAIN_PER_CALL = 64;

    /** Sentinel slot index passed to {@link #unpublish} to remove every slot at a position. */
    public static final int SLOT_ALL = 0xFFFF;
    /** Bitmask covering all 6 canonical cube faces ({@code DOWN..EAST = 0..5}). */
    public static final int FACE_MASK_ALL = 0x3F;
    /** Sentinel face for {@code Container.canPlaceItem} / {@code canTakeItem} (any enabled face). */
    public static final int FACE_ANY = -1;
    /** Sentinel face for unsided {@code dir == null} access (requires {@link #FACE_MASK_ALL}). */
    public static final int FACE_UNSIDED = -2;
    /** Number of canonical cube faces. */
    public static final int FACE_COUNT = 6;

    /** Slot flag: restrict inserts to {@code filterItemHash} (reject all inserts when hash is 0). */
    public static final int FLAG_FILTERED = 1;
    /** Slot flag: allow non-plain stacks carrying interned {@code MCP1} {@code metaId != 0}. */
    public static final int FLAG_ALLOW_COMPONENTS = 1 << 1;
    /** Slot flag: when paired with {@link #FLAG_FILTERED}, also require {@code metaId == filterMetaId}. */
    public static final int FLAG_FILTER_MATCH_META = 1 << 2;
    /** Bitmask of all valid {@link SlotSpec#flags()} bits. */
    public static final int FLAGS_VALID = FLAG_FILTERED | FLAG_ALLOW_COMPONENTS | FLAG_FILTER_MATCH_META;

    /** Reserved invalid {@code meta_id} sentinel matching {@link ComponentInternBridge#META_ID_INVALID}. */
    public static final int META_ID_INVALID = ComponentInternBridge.META_ID_INVALID;
    /** Empty/plain {@code meta_id} matching {@link ComponentInternBridge#META_ID_EMPTY}. */
    public static final int META_ID_EMPTY = ComponentInternBridge.META_ID_EMPTY;

    /** Publish status: slot created or updated. */
    public static final int STATUS_OK = 0;
    /** Publish status: {@code expectedSeq} did not match the slot's current {@code seq} (or 0 if inactive). */
    public static final int STATUS_STALE_SEQ = 1;
    /** Publish status: slot has undrained vanilla deltas that must be drained first. */
    public static final int STATUS_PENDING_DELTAS = 2;
    /** Publish status: position is currently owned by a different mod. */
    public static final int STATUS_NOT_OWNER = 3;
    /** Publish status: position or total-slot capacity limit reached. */
    public static final int STATUS_FULL = 4;
    /** Publish status: invalid slot spec, item, component handle, unloaded chunk, or non-Marrow block. */
    public static final int STATUS_INVALID = 5;
    /** Publish status: host sync bridge unavailable, wrong thread, or non-live mode. */
    public static final int STATUS_UNAVAILABLE = 6;

    /** Delta kind: vanilla inserted items ({@code delta > 0}). */
    public static final int DELTA_INSERT = 1;
    /** Delta kind: vanilla extracted items ({@code delta < 0}). */
    public static final int DELTA_EXTRACT = 2;

    /** Wire byte size of one serialized {@link SlotSpec}. */
    public static final int SPEC_WIRE_BYTES = 48;
    /** Wire byte size of {@link #SYNC_OP_PUBLISH_SLOT} request ({@code owner + pos + spec}). */
    public static final int SYNC_PUBLISH_REQ_BYTES = 24 + SPEC_WIRE_BYTES;
    /** Wire byte size of one serialized {@link PublishResult}. */
    public static final int RESULT_WIRE_BYTES = 40;
    /** Wire byte size of {@link #SYNC_OP_UNPUBLISH} request. */
    public static final int SYNC_UNPUBLISH_REQ_BYTES = 28;
    /** Wire byte size of {@link #SYNC_OP_DRAIN_DELTAS} request. */
    public static final int SYNC_DRAIN_REQ_BYTES = 12;
    /** Wire byte size of {@link #SYNC_OP_DRAIN_DELTAS} response header ({@code written, remaining}). */
    public static final int DRAIN_RESP_HEADER_BYTES = 8;
    /** Wire byte size of one serialized {@link Delta}. */
    public static final int DELTA_WIRE_BYTES = 56;
    /** Wire byte size of {@link #SYNC_OP_UNLOAD_OWNER} request. */
    public static final int SYNC_UNLOAD_OWNER_REQ_BYTES = 8;

    /** Shared empty slot-index array. */
    public static final int[] EMPTY_SLOTS = new int[0];

    /** Block-position key {@code (dim, x, y, z)}. */
    public record PosKey(int dim, int x, int y, int z) {}

    /** Chunk-column key {@code (dim, cx, cz)}. */
    public record ChunkKey(int dim, int cx, int cz) {}

    private record OwnerSlotKey(long ownerKey, int dim, int x, int y, int z, int slot) {}

    /** Mod-supplied specification for publishing or CAS-updating one exposed slot. */
    public record SlotSpec(
        int slot,
        int insertMask,
        int extractMask,
        int flags,
        int count,
        int limit,
        long itemHash,
        int metaId,
        long filterItemHash,
        int filterMetaId,
        long expectedSeq
    ) {}

    /** Authoritative outcome returned by {@link #publishSlot}. */
    public record PublishResult(
        int status,
        long seq,
        long epoch,
        long itemHash,
        int metaId,
        int count,
        int pendingDeltas
    ) {
        /** Returns {@code true} when {@link #status()} equals {@link #STATUS_OK}. */
        public boolean ok() {
            return status == STATUS_OK;
        }

        /** Creates a result carrying only a failure status and zeroed slot fields. */
        public static PublishResult ofStatus(int status) {
            return new PublishResult(status, 0L, 0L, 0L, 0, 0, 0);
        }
    }

    /** Immutable snapshot of one active published slot. */
    public record SlotSnapshot(
        long ownerKey,
        int slot,
        long seq,
        long epoch,
        long itemHash,
        int metaId,
        int count,
        int limit,
        int insertMask,
        int extractMask,
        int flags,
        long filterItemHash,
        int filterMetaId
    ) {}

    /** One ordered, single-item vanilla-side mutation queued for its owning mod. */
    public record Delta(
        long seq,
        long epoch,
        long itemHash,
        int dim,
        int x,
        int y,
        int z,
        int metaId,
        int delta,
        int newCount,
        int slot,
        int kind,
        int flags
    ) {}

    /** Result of {@link #applyHostExtract}. */
    public record Extracted(long itemHash, int metaId, int count, long seq, long epoch) {
        /** Empty extraction result. */
        public static final Extracted EMPTY = new Extracted(0L, 0, 0, 0L, 0L);
    }

    private static final class SlotEntry {
        final int slot;
        long seq;
        final long epoch;
        long itemHash;
        int metaId;
        int count;
        int limit;
        int insertMask;
        int extractMask;
        int flags;
        long filterItemHash;
        int filterMetaId;

        SlotEntry(int slot, long seq, long epoch) {
            this.slot = slot;
            this.seq = seq;
            this.epoch = epoch;
        }

        SlotSnapshot snapshot(long ownerKey) {
            return new SlotSnapshot(
                ownerKey, slot, seq, epoch, itemHash, metaId, count, limit,
                insertMask, extractMask, flags, filterItemHash, filterMetaId
            );
        }
    }

    private static final class PosEntry {
        final long ownerKey;
        final int blockDefId;
        SlotEntry[] slots;
        int activeCount;
        int containerSize;
        final int[][] faceSlots = new int[FACE_COUNT][];

        PosEntry(long ownerKey, int blockDefId, int initialSlot) {
            this.ownerKey = ownerKey;
            this.blockDefId = blockDefId;
            int cap = Math.min(MAX_SLOTS_PER_POS, Math.max(4, Integer.highestOneBit(initialSlot) << 1));
            this.slots = new SlotEntry[cap];
            Arrays.fill(this.faceSlots, EMPTY_SLOTS);
        }

        SlotEntry get(int slot) {
            return (slot >= 0 && slot < slots.length) ? slots[slot] : null;
        }

        void ensureCap(int slot) {
            if (slot < slots.length) {
                return;
            }
            int next = slots.length;
            while (next <= slot && next < MAX_SLOTS_PER_POS) {
                next = Math.min(MAX_SLOTS_PER_POS, next << 1);
            }
            slots = Arrays.copyOf(slots, next);
        }

        void rebuildLayout() {
            int maxIdx = -1;
            int[] counts = new int[FACE_COUNT];
            for (int i = 0; i < slots.length; i++) {
                SlotEntry s = slots[i];
                if (s == null) {
                    continue;
                }
                maxIdx = i;
                int mask = s.insertMask | s.extractMask;
                for (int f = 0; f < FACE_COUNT; f++) {
                    if ((mask & (1 << f)) != 0) {
                        counts[f]++;
                    }
                }
            }
            this.containerSize = maxIdx + 1;
            int[] cursors = new int[FACE_COUNT];
            for (int f = 0; f < FACE_COUNT; f++) {
                faceSlots[f] = counts[f] == 0 ? EMPTY_SLOTS : new int[counts[f]];
            }
            for (int i = 0; i <= maxIdx; i++) {
                SlotEntry s = slots[i];
                if (s == null) {
                    continue;
                }
                int mask = s.insertMask | s.extractMask;
                for (int f = 0; f < FACE_COUNT; f++) {
                    if ((mask & (1 << f)) != 0) {
                        faceSlots[f][cursors[f]++] = i;
                    }
                }
            }
        }
    }

    private final int maxPositions;
    private final int maxTotalSlots;
    private final int maxPendingSoft;
    private final int maxPendingPerOwner;

    private final HashMap<PosKey, PosEntry> positions = new HashMap<>();
    private final HashMap<ChunkKey, HashSet<PosKey>> chunkIndex = new HashMap<>();
    private final HashMap<Long, HashSet<PosKey>> ownerIndex = new HashMap<>();
    private final HashMap<Long, ArrayDeque<Delta>> ownerDeltas = new HashMap<>();
    private final HashMap<OwnerSlotKey, Integer> pendingByOwnerSlot = new HashMap<>();
    private final HashMap<OwnerSlotKey, Long> lastPendingSeqByOwnerSlot = new HashMap<>();

    private int totalSlots;
    private int totalPendingDeltas;
    private long nextSeq;
    private long nextEpoch;
    private volatile boolean anyActive;

    /** Creates a table with the canonical production bounds. */
    public PublishedSlotTable() {
        this(MAX_POSITIONS, MAX_TOTAL_SLOTS, MAX_PENDING_DELTAS_SOFT, MAX_PENDING_DELTAS_PER_OWNER);
    }

    /** Package-private constructor allowing compact-cap boundary tests. */
    PublishedSlotTable(int maxPositions, int maxTotalSlots, int maxPendingSoft, int maxPendingPerOwner) {
        this.maxPositions = Math.max(1, maxPositions);
        this.maxTotalSlots = Math.max(1, maxTotalSlots);
        this.maxPendingSoft = Math.max(1, maxPendingSoft);
        this.maxPendingPerOwner = Math.max(1, maxPendingPerOwner);
    }

    /** Returns {@code true} when {@code op} is one of the {@code SYNC_OP_*} container opcodes. */
    public static boolean isContainerSyncOp(int op) {
        return op >= SYNC_OP_PUBLISH_SLOT && op <= SYNC_OP_UNLOAD_ALL;
    }

    /** Validates {@code spec} invariants independent of live table or registry state. */
    public static boolean isValidSpec(SlotSpec spec) {
        if (spec == null) {
            return false;
        }
        if (spec.slot < 0 || spec.slot >= MAX_SLOTS_PER_POS) {
            return false;
        }
        if ((spec.flags & ~FLAGS_VALID) != 0) {
            return false;
        }
        if ((spec.insertMask & ~FACE_MASK_ALL) != 0 || (spec.extractMask & ~FACE_MASK_ALL) != 0) {
            return false;
        }
        if (spec.count < 0 || spec.count > MAX_SLOT_LIMIT || spec.limit < 0 || spec.limit > MAX_SLOT_LIMIT) {
            return false;
        }
        if (spec.metaId == META_ID_INVALID || spec.filterMetaId == META_ID_INVALID) {
            return false;
        }
        if (spec.count == 0) {
            if (spec.itemHash != 0L || spec.metaId != META_ID_EMPTY) {
                return false;
            }
        } else if (spec.itemHash == 0L) {
            return false;
        }
        boolean filtered = (spec.flags & FLAG_FILTERED) != 0;
        boolean allowComp = (spec.flags & FLAG_ALLOW_COMPONENTS) != 0;
        boolean matchMeta = (spec.flags & FLAG_FILTER_MATCH_META) != 0;
        if (matchMeta && !filtered) {
            return false;
        }
        if (!allowComp && spec.metaId != META_ID_EMPTY) {
            return false;
        }
        if (!allowComp && matchMeta && spec.filterMetaId != META_ID_EMPTY) {
            return false;
        }
        return true;
    }

    /** Lock-free fast-path check returning {@code true} when at least one position is active. */
    public boolean hasAnyActive() {
        return anyActive;
    }

    /** Returns {@code true} when {@code (dim, x, y, z)} currently has at least one active slot. */
    public synchronized boolean isActive(int dim, int x, int y, int z) {
        return anyActive && positions.containsKey(new PosKey(dim, x, y, z));
    }

    /** Returns the recorded {@code MarrowBlock.defId()} at {@code (dim, x, y, z)}, or {@code -1}. */
    public synchronized int blockDefIdAt(int dim, int x, int y, int z) {
        if (!anyActive) {
            return -1;
        }
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        return e != null ? e.blockDefId : -1;
    }

    /** Returns the number of active published positions. */
    public synchronized int activePositionCount() {
        return positions.size();
    }

    /** Returns the total number of active published slots across all positions. */
    public synchronized int activeSlotCount() {
        return totalSlots;
    }

    /** Returns the total number of queued undrained deltas across all owners. */
    public synchronized int totalPendingDeltas() {
        return totalPendingDeltas;
    }

    /** Returns the number of queued undrained deltas for {@code ownerKey}. */
    public synchronized int pendingDeltasForOwner(long ownerKey) {
        ArrayDeque<Delta> q = ownerDeltas.get(Long.valueOf(ownerKey));
        return q != null ? q.size() : 0;
    }

    /**
     * Publishes a new slot ({@code expectedSeq == 0}) or CAS-updates an active slot
     * ({@code expectedSeq == currentSeq}) owned by {@code ownerKey}.
     */
    public synchronized PublishResult publishSlot(
        long ownerKey, int dim, int x, int y, int z, int blockDefId, SlotSpec spec
    ) {
        if (ownerKey == 0L || !isValidSpec(spec)) {
            return PublishResult.ofStatus(STATUS_INVALID);
        }
        PosKey pk = new PosKey(dim, x, y, z);
        PosEntry entry = positions.get(pk);
        if (entry != null && entry.ownerKey != ownerKey) {
            return PublishResult.ofStatus(STATUS_NOT_OWNER);
        }
        SlotEntry cur = entry != null ? entry.get(spec.slot) : null;
        OwnerSlotKey osk = new OwnerSlotKey(ownerKey, dim, x, y, z, spec.slot);
        Integer pendObj = pendingByOwnerSlot.get(osk);
        int pending = pendObj != null ? pendObj.intValue() : 0;
        if (pending > 0) {
            if (cur != null) {
                return new PublishResult(
                    STATUS_PENDING_DELTAS, cur.seq, cur.epoch, cur.itemHash, cur.metaId, cur.count, pending
                );
            }
            Long lastSeq = lastPendingSeqByOwnerSlot.get(osk);
            return new PublishResult(
                STATUS_PENDING_DELTAS, lastSeq != null ? lastSeq.longValue() : 0L, 0L, 0L, 0, 0, pending
            );
        }
        if (cur != null) {
            if (spec.expectedSeq != cur.seq) {
                return new PublishResult(
                    STATUS_STALE_SEQ, cur.seq, cur.epoch, cur.itemHash, cur.metaId, cur.count, 0
                );
            }
            boolean masksChanged = cur.insertMask != spec.insertMask || cur.extractMask != spec.extractMask;
            cur.seq = ++nextSeq;
            cur.itemHash = spec.itemHash;
            cur.metaId = spec.metaId;
            cur.count = spec.count;
            cur.limit = spec.limit;
            cur.insertMask = spec.insertMask;
            cur.extractMask = spec.extractMask;
            cur.flags = spec.flags;
            cur.filterItemHash = spec.filterItemHash;
            cur.filterMetaId = spec.filterMetaId;
            if (masksChanged) {
                entry.rebuildLayout();
            }
            return new PublishResult(STATUS_OK, cur.seq, cur.epoch, cur.itemHash, cur.metaId, cur.count, 0);
        }
        if (spec.expectedSeq != 0L) {
            return PublishResult.ofStatus(STATUS_STALE_SEQ);
        }
        if (entry == null && positions.size() >= maxPositions) {
            return PublishResult.ofStatus(STATUS_FULL);
        }
        if (totalSlots >= maxTotalSlots) {
            return PublishResult.ofStatus(STATUS_FULL);
        }
        if (entry == null) {
            entry = new PosEntry(ownerKey, blockDefId, spec.slot);
            positions.put(pk, entry);
            ChunkKey ck = new ChunkKey(dim, x >> 4, z >> 4);
            chunkIndex.computeIfAbsent(ck, _ -> new HashSet<>()).add(pk);
            ownerIndex.computeIfAbsent(Long.valueOf(ownerKey), _ -> new HashSet<>()).add(pk);
            anyActive = true;
        }
        entry.ensureCap(spec.slot);
        SlotEntry created = new SlotEntry(spec.slot, ++nextSeq, ++nextEpoch);
        created.itemHash = spec.itemHash;
        created.metaId = spec.metaId;
        created.count = spec.count;
        created.limit = spec.limit;
        created.insertMask = spec.insertMask;
        created.extractMask = spec.extractMask;
        created.flags = spec.flags;
        created.filterItemHash = spec.filterItemHash;
        created.filterMetaId = spec.filterMetaId;
        entry.slots[spec.slot] = created;
        entry.activeCount++;
        totalSlots++;
        entry.rebuildLayout();
        return new PublishResult(
            STATUS_OK, created.seq, created.epoch, created.itemHash, created.metaId, created.count, 0
        );
    }

    /**
     * Unpublishes one slot ({@code 0..MAX_SLOTS_PER_POS - 1}) or the entire position
     * ({@link #SLOT_ALL}) when owned by {@code ownerKey}. Retains all undrained deltas.
     */
    public synchronized boolean unpublish(long ownerKey, int dim, int x, int y, int z, int slot) {
        if (ownerKey == 0L || (slot != SLOT_ALL && (slot < 0 || slot >= MAX_SLOTS_PER_POS))) {
            return false;
        }
        PosKey pk = new PosKey(dim, x, y, z);
        PosEntry entry = positions.get(pk);
        if (entry == null || entry.ownerKey != ownerKey) {
            return false;
        }
        if (slot == SLOT_ALL) {
            removePosLocked(pk, entry);
            return true;
        }
        SlotEntry cur = entry.get(slot);
        if (cur == null) {
            return false;
        }
        entry.slots[slot] = null;
        entry.activeCount--;
        totalSlots--;
        if (entry.activeCount <= 0) {
            removePosLocked(pk, entry);
        } else {
            entry.rebuildLayout();
        }
        return true;
    }

    /** Removes all active slots at {@code (dim, x, y, z)} while retaining undrained deltas. */
    public synchronized boolean evictPosition(int dim, int x, int y, int z) {
        if (!anyActive) {
            return false;
        }
        PosKey pk = new PosKey(dim, x, y, z);
        PosEntry entry = positions.get(pk);
        if (entry == null) {
            return false;
        }
        removePosLocked(pk, entry);
        return true;
    }

    /**
     * Removes all active positions in chunk {@code (dim, cx, cz)} while retaining undrained deltas.
     * Returns the number of evicted positions.
     */
    public synchronized int evictChunk(int dim, int cx, int cz) {
        if (!anyActive) {
            return 0;
        }
        HashSet<PosKey> set = chunkIndex.remove(new ChunkKey(dim, cx, cz));
        if (set == null || set.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (PosKey pk : set) {
            PosEntry entry = positions.remove(pk);
            if (entry != null) {
                totalSlots -= entry.activeCount;
                removeFromOwnerIndexLocked(entry.ownerKey, pk);
                removed++;
            }
        }
        anyActive = !positions.isEmpty();
        return removed;
    }

    /**
     * Suspends and removes all active positions owned by {@code ownerKey} while retaining its
     * undrained deltas for drain after reload. Returns the number of removed positions.
     */
    public synchronized int unloadOwner(long ownerKey) {
        if (!anyActive || ownerKey == 0L) {
            return 0;
        }
        HashSet<PosKey> set = ownerIndex.remove(Long.valueOf(ownerKey));
        if (set == null || set.isEmpty()) {
            return 0;
        }
        int removed = 0;
        for (PosKey pk : set) {
            PosEntry entry = positions.remove(pk);
            if (entry != null) {
                totalSlots -= entry.activeCount;
                removeFromChunkIndexLocked(pk);
                removed++;
            }
        }
        anyActive = !positions.isEmpty();
        return removed;
    }

    /**
     * Suspends and removes all active positions across every owner while retaining undrained
     * deltas (used across full pack reload). Returns the number of removed positions.
     */
    public synchronized int unloadAll() {
        int removed = positions.size();
        positions.clear();
        chunkIndex.clear();
        ownerIndex.clear();
        totalSlots = 0;
        anyActive = false;
        return removed;
    }

    /** Clears all active positions and all pending deltas (world reset, server stop, shutdown). */
    public synchronized void clearAll() {
        positions.clear();
        chunkIndex.clear();
        ownerIndex.clear();
        ownerDeltas.clear();
        pendingByOwnerSlot.clear();
        lastPendingSeqByOwnerSlot.clear();
        totalSlots = 0;
        totalPendingDeltas = 0;
        anyActive = false;
    }

    /** Returns a copy of active positions currently owned by {@code ownerKey}. */
    public synchronized List<PosKey> positionsForOwner(long ownerKey) {
        if (!anyActive || ownerKey == 0L) {
            return List.of();
        }
        HashSet<PosKey> set = ownerIndex.get(Long.valueOf(ownerKey));
        return (set == null || set.isEmpty()) ? List.of() : new ArrayList<>(set);
    }

    /** Returns a copy of active positions currently in chunk {@code (dim, cx, cz)}. */
    public synchronized List<PosKey> positionsInChunk(int dim, int cx, int cz) {
        if (!anyActive) {
            return List.of();
        }
        HashSet<PosKey> set = chunkIndex.get(new ChunkKey(dim, cx, cz));
        return (set == null || set.isEmpty()) ? List.of() : new ArrayList<>(set);
    }

    /** Returns {@code maxActiveSlot + 1} at {@code (dim, x, y, z)}, or {@code 0} when inactive. */
    public synchronized int containerSize(int dim, int x, int y, int z) {
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        return e != null ? e.containerSize : 0;
    }

    /** Returns {@code true} when every active slot at {@code (dim, x, y, z)} has {@code count == 0}. */
    public synchronized boolean isEmpty(int dim, int x, int y, int z) {
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        if (e == null) {
            return true;
        }
        for (int i = 0; i < e.containerSize; i++) {
            SlotEntry s = e.slots[i];
            if (s != null && s.count > 0) {
                return false;
            }
        }
        return true;
    }

    /** Returns a defensive copy of active slot indices accessible from {@code face} ({@code 0..5}). */
    public synchronized int[] slotsForFace(int dim, int x, int y, int z, int face) {
        if (face < 0 || face >= FACE_COUNT) {
            return EMPTY_SLOTS;
        }
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        if (e == null) {
            return EMPTY_SLOTS;
        }
        int[] arr = e.faceSlots[face];
        return arr.length == 0 ? EMPTY_SLOTS : arr.clone();
    }

    /** Returns an immutable snapshot of {@code slot} at {@code (dim, x, y, z)}, or {@code null}. */
    public synchronized SlotSnapshot snapshotSlot(int dim, int x, int y, int z, int slot) {
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        if (e == null) {
            return null;
        }
        SlotEntry s = e.get(slot);
        return s != null ? s.snapshot(e.ownerKey) : null;
    }

    /** Returns {@code true} when {@code slot} is active and sets {@link #FLAG_ALLOW_COMPONENTS}. */
    public synchronized boolean allowsComponents(int dim, int x, int y, int z, int slot) {
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        if (e == null) {
            return false;
        }
        SlotEntry s = e.get(slot);
        return s != null && (s.flags & FLAG_ALLOW_COMPONENTS) != 0;
    }

    /** Returns {@code true} when the owner of {@code (dim, x, y, z)} has delta-queue headroom. */
    public synchronized boolean canAcceptDeltaAt(int dim, int x, int y, int z, int needed) {
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        return e != null && canAcceptDeltaLocked(e.ownerKey, needed);
    }

    /**
     * Checks whether vanilla may place {@code incomingCount} of {@code (itemHash, metaId)} into
     * {@code slot} through {@code face} ({@code 0..5}, {@link #FACE_ANY}, or {@link #FACE_UNSIDED}).
     *
     * <p>Accounts for {@code HopperBlockEntity.tryMoveInItem} ignoring per-slot limits: when the
     * slot is empty, all of {@code incomingCount} must fit in {@code min(limit, itemMaxStack)};
     * when non-empty, {@code count + min(incomingCount, itemMaxStack - count)} must not exceed
     * {@code min(limit, itemMaxStack)}.
     */
    public synchronized boolean canPlace(
        int dim, int x, int y, int z, int slot, int face,
        long itemHash, int metaId, int incomingCount, int itemMaxStack
    ) {
        if (itemHash == 0L || metaId == META_ID_INVALID || incomingCount <= 0 || itemMaxStack <= 0) {
            return false;
        }
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        if (e == null) {
            return false;
        }
        SlotEntry s = e.get(slot);
        if (s == null || !faceAllowed(s.insertMask, face)) {
            return false;
        }
        if (!itemAllowedForInsert(s, itemHash, metaId) || !canAcceptDeltaLocked(e.ownerKey, 1)) {
            return false;
        }
        int clampedMax = Math.min(itemMaxStack, MAX_SLOT_LIMIT);
        int effLimit = Math.min(s.limit, clampedMax);
        if (effLimit <= 0) {
            return false;
        }
        if (s.count == 0) {
            return incomingCount <= effLimit;
        }
        if (s.itemHash != itemHash || s.metaId != metaId || s.count >= effLimit) {
            return false;
        }
        int vanillaMove = Math.min(incomingCount, Math.max(0, itemMaxStack - s.count));
        return vanillaMove > 0 && s.count + vanillaMove <= effLimit;
    }

    /**
     * Checks whether vanilla may extract {@code (itemHash, metaId)} (or any current item when
     * {@code itemHash == 0}) from {@code slot} through {@code face}.
     */
    public synchronized boolean canTake(
        int dim, int x, int y, int z, int slot, int face, long itemHash, int metaId
    ) {
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        if (e == null) {
            return false;
        }
        SlotEntry s = e.get(slot);
        if (s == null || s.count <= 0 || s.itemHash == 0L || s.metaId == META_ID_INVALID) {
            return false;
        }
        if (!faceAllowed(s.extractMask, face)) {
            return false;
        }
        if (itemHash != 0L && (s.itemHash != itemHash || s.metaId != metaId)) {
            return false;
        }
        return canAcceptDeltaLocked(e.ownerKey, 1);
    }

    /**
     * Inserts up to {@code amount} items (supporting partial fill up to {@code min(limit, itemMaxStack)})
     * through {@code face} and records an {@link #DELTA_INSERT} delta. Returns the count moved.
     */
    public synchronized int applyHostInsert(
        int dim, int x, int y, int z, int slot, int face,
        long itemHash, int metaId, int amount, int itemMaxStack
    ) {
        if (itemHash == 0L || metaId == META_ID_INVALID || amount <= 0 || itemMaxStack <= 0) {
            return 0;
        }
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        if (e == null) {
            return 0;
        }
        SlotEntry s = e.get(slot);
        if (s == null || !faceAllowed(s.insertMask, face)) {
            return 0;
        }
        if (!itemAllowedForInsert(s, itemHash, metaId) || !canAcceptDeltaLocked(e.ownerKey, 1)) {
            return 0;
        }
        if (s.count > 0 && (s.itemHash != itemHash || s.metaId != metaId)) {
            return 0;
        }
        int effLimit = Math.min(s.limit, Math.min(itemMaxStack, MAX_SLOT_LIMIT));
        int room = effLimit - s.count;
        if (room <= 0) {
            return 0;
        }
        int move = Math.min(amount, room);
        s.itemHash = itemHash;
        s.metaId = metaId;
        s.count += move;
        s.seq = ++nextSeq;
        enqueueDeltaLocked(e.ownerKey, dim, x, y, z, s.slot, s.seq, s.epoch, itemHash, metaId, move, s.count, DELTA_INSERT);
        return move;
    }

    /**
     * Extracts up to {@code maxAmount} items from {@code slot} through {@code face} and records
     * a {@link #DELTA_EXTRACT} delta. Returns {@link Extracted#EMPTY} when nothing can be taken.
     */
    public synchronized Extracted applyHostExtract(
        int dim, int x, int y, int z, int slot, int face, int maxAmount
    ) {
        if (maxAmount <= 0) {
            return Extracted.EMPTY;
        }
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        if (e == null) {
            return Extracted.EMPTY;
        }
        SlotEntry s = e.get(slot);
        if (s == null || s.count <= 0 || s.itemHash == 0L || s.metaId == META_ID_INVALID) {
            return Extracted.EMPTY;
        }
        if (!faceAllowed(s.extractMask, face) || !canAcceptDeltaLocked(e.ownerKey, 1)) {
            return Extracted.EMPTY;
        }
        int take = Math.min(maxAmount, s.count);
        long itemHash = s.itemHash;
        int metaId = s.metaId;
        s.count -= take;
        if (s.count == 0) {
            s.itemHash = 0L;
            s.metaId = META_ID_EMPTY;
        }
        s.seq = ++nextSeq;
        enqueueDeltaLocked(e.ownerKey, dim, x, y, z, s.slot, s.seq, s.epoch, itemHash, metaId, -take, s.count, DELTA_EXTRACT);
        return new Extracted(itemHash, metaId, take, s.seq, s.epoch);
    }

    /**
     * Reconciles an already-executed vanilla {@code WorldlyContainer} mutation (including in-place
     * {@code ItemStack.grow}, {@code split}, {@code setItem}, or rollback) against the active slot
     * with {@code expectedEpoch}. Never drops a delta for an already-applied mutation.
     *
     * @return the updated {@link SlotSnapshot}, or {@code null} when the slot is absent or its
     *     {@code epoch} changed.
     */
    public synchronized SlotSnapshot reconcileHostSlot(
        int dim, int x, int y, int z, int slot, long expectedEpoch,
        long newItemHash, int newMetaId, int newCount
    ) {
        PosEntry e = positions.get(new PosKey(dim, x, y, z));
        if (e == null) {
            return null;
        }
        SlotEntry s = e.get(slot);
        if (s == null || s.epoch != expectedEpoch) {
            return null;
        }
        long normItem = (newCount <= 0 || newItemHash == 0L) ? 0L : newItemHash;
        int normMeta = normItem == 0L ? META_ID_EMPTY : newMetaId;
        int normCount = normItem == 0L ? 0 : newCount;
        if (normMeta == META_ID_INVALID) {
            return null;
        }
        if (s.itemHash == normItem && s.metaId == normMeta && s.count == normCount) {
            return s.snapshot(e.ownerKey);
        }
        if (s.count == 0) {
            s.itemHash = normItem;
            s.metaId = normMeta;
            s.count = normCount;
            s.seq = ++nextSeq;
            enqueueDeltaLocked(
                e.ownerKey, dim, x, y, z, s.slot, s.seq, s.epoch,
                normItem, normMeta, normCount, normCount, DELTA_INSERT
            );
        } else if (normCount == 0) {
            long oldItem = s.itemHash;
            int oldMeta = s.metaId;
            int oldCount = s.count;
            s.itemHash = 0L;
            s.metaId = META_ID_EMPTY;
            s.count = 0;
            s.seq = ++nextSeq;
            enqueueDeltaLocked(
                e.ownerKey, dim, x, y, z, s.slot, s.seq, s.epoch,
                oldItem, oldMeta, -oldCount, 0, DELTA_EXTRACT
            );
        } else if (s.itemHash == normItem && s.metaId == normMeta) {
            int diff = normCount - s.count;
            s.count = normCount;
            s.seq = ++nextSeq;
            enqueueDeltaLocked(
                e.ownerKey, dim, x, y, z, s.slot, s.seq, s.epoch,
                normItem, normMeta, diff, normCount, diff > 0 ? DELTA_INSERT : DELTA_EXTRACT
            );
        } else {
            long oldItem = s.itemHash;
            int oldMeta = s.metaId;
            int oldCount = s.count;
            long seq1 = ++nextSeq;
            enqueueDeltaLocked(
                e.ownerKey, dim, x, y, z, s.slot, seq1, s.epoch,
                oldItem, oldMeta, -oldCount, 0, DELTA_EXTRACT
            );
            s.itemHash = normItem;
            s.metaId = normMeta;
            s.count = normCount;
            s.seq = ++nextSeq;
            enqueueDeltaLocked(
                e.ownerKey, dim, x, y, z, s.slot, s.seq, s.epoch,
                normItem, normMeta, normCount, normCount, DELTA_INSERT
            );
        }
        return s.snapshot(e.ownerKey);
    }

    /**
     * Drains up to {@code maxCount} oldest pending deltas for {@code ownerKey} in strict FIFO
     * {@code seq} order into {@code out}. Returns the number of remaining queued deltas for that
     * owner.
     */
    public synchronized int drainDeltas(long ownerKey, int maxCount, List<Delta> out) {
        if (ownerKey == 0L) {
            return 0;
        }
        Long ok = Long.valueOf(ownerKey);
        ArrayDeque<Delta> q = ownerDeltas.get(ok);
        if (q == null || q.isEmpty()) {
            return 0;
        }
        int limit = Math.max(0, maxCount);
        int taken = 0;
        while (taken < limit && !q.isEmpty()) {
            Delta d = q.pollFirst();
            totalPendingDeltas--;
            decrementPendingSlotLocked(ownerKey, d);
            out.add(d);
            taken++;
        }
        int rem = q.size();
        if (rem == 0) {
            ownerDeltas.remove(ok);
        }
        return rem;
    }

    /**
     * Drains up to {@code min(maxCount, MAX_DRAIN_PER_CALL)} oldest deltas for {@code ownerKey}
     * directly into {@code out[0..outCap)} as {@code written:u32, remaining:u32, deltas[]}.
     * Returns total bytes written, or {@code -1} when {@code outCap < DRAIN_RESP_HEADER_BYTES}.
     */
    public synchronized int drainDeltasEncoded(long ownerKey, int maxCount, byte[] out, int outCap) {
        if (out == null || outCap < DRAIN_RESP_HEADER_BYTES || out.length < outCap) {
            return -1;
        }
        int maxByBuf = (outCap - DRAIN_RESP_HEADER_BYTES) / DELTA_WIRE_BYTES;
        int want = Math.min(Math.max(0, maxCount), Math.min(MAX_DRAIN_PER_CALL, maxByBuf));
        Long ok = Long.valueOf(ownerKey);
        ArrayDeque<Delta> q = ownerKey == 0L ? null : ownerDeltas.get(ok);
        int written = 0;
        if (q != null && !q.isEmpty()) {
            while (written < want && !q.isEmpty()) {
                Delta d = q.pollFirst();
                totalPendingDeltas--;
                decrementPendingSlotLocked(ownerKey, d);
                encodeDelta(out, DRAIN_RESP_HEADER_BYTES + written * DELTA_WIRE_BYTES, d);
                written++;
            }
        }
        int rem = q != null ? q.size() : 0;
        if (q != null && rem == 0) {
            ownerDeltas.remove(ok);
        }
        putLe32(out, 0, written);
        putLe32(out, 4, rem);
        return DRAIN_RESP_HEADER_BYTES + written * DELTA_WIRE_BYTES;
    }

    /** Returns a non-destructive copy of {@code ownerKey}'s pending deltas for conservation tests. */
    synchronized List<Delta> peekPendingDeltasForTest(long ownerKey) {
        ArrayDeque<Delta> q = ownerDeltas.get(Long.valueOf(ownerKey));
        return q == null ? List.of() : new ArrayList<>(q);
    }

    private static boolean faceAllowed(int mask, int face) {
        if (face == FACE_ANY) {
            return mask != 0;
        }
        if (face == FACE_UNSIDED) {
            return mask == FACE_MASK_ALL;
        }
        return face >= 0 && face < FACE_COUNT && (mask & (1 << face)) != 0;
    }

    private static boolean itemAllowedForInsert(SlotEntry s, long itemHash, int metaId) {
        if (metaId != META_ID_EMPTY && (s.flags & FLAG_ALLOW_COMPONENTS) == 0) {
            return false;
        }
        if ((s.flags & FLAG_FILTERED) != 0) {
            if (s.filterItemHash == 0L || itemHash != s.filterItemHash) {
                return false;
            }
            if ((s.flags & FLAG_FILTER_MATCH_META) != 0 && metaId != s.filterMetaId) {
                return false;
            }
        }
        return true;
    }

    private boolean canAcceptDeltaLocked(long ownerKey, int needed) {
        if (totalPendingDeltas + needed > maxPendingSoft) {
            return false;
        }
        ArrayDeque<Delta> q = ownerDeltas.get(Long.valueOf(ownerKey));
        int cur = q != null ? q.size() : 0;
        return cur + needed <= maxPendingPerOwner;
    }

    private void enqueueDeltaLocked(
        long ownerKey, int dim, int x, int y, int z, int slot,
        long seq, long epoch, long itemHash, int metaId, int delta, int newCount, int kind
    ) {
        Delta d = new Delta(seq, epoch, itemHash, dim, x, y, z, metaId, delta, newCount, slot, kind, 0);
        ownerDeltas.computeIfAbsent(Long.valueOf(ownerKey), _ -> new ArrayDeque<>()).addLast(d);
        totalPendingDeltas++;
        OwnerSlotKey osk = new OwnerSlotKey(ownerKey, dim, x, y, z, slot);
        Integer prev = pendingByOwnerSlot.get(osk);
        pendingByOwnerSlot.put(osk, Integer.valueOf(prev != null ? prev.intValue() + 1 : 1));
        lastPendingSeqByOwnerSlot.put(osk, Long.valueOf(seq));
    }

    private void decrementPendingSlotLocked(long ownerKey, Delta d) {
        OwnerSlotKey osk = new OwnerSlotKey(ownerKey, d.dim, d.x, d.y, d.z, d.slot);
        Integer prev = pendingByOwnerSlot.get(osk);
        if (prev == null || prev.intValue() <= 1) {
            pendingByOwnerSlot.remove(osk);
            lastPendingSeqByOwnerSlot.remove(osk);
        } else {
            pendingByOwnerSlot.put(osk, Integer.valueOf(prev.intValue() - 1));
        }
    }

    private void removePosLocked(PosKey pk, PosEntry entry) {
        positions.remove(pk);
        totalSlots -= entry.activeCount;
        removeFromChunkIndexLocked(pk);
        removeFromOwnerIndexLocked(entry.ownerKey, pk);
        anyActive = !positions.isEmpty();
    }

    private void removeFromChunkIndexLocked(PosKey pk) {
        ChunkKey ck = new ChunkKey(pk.dim, pk.x >> 4, pk.z >> 4);
        HashSet<PosKey> set = chunkIndex.get(ck);
        if (set != null) {
            set.remove(pk);
            if (set.isEmpty()) {
                chunkIndex.remove(ck);
            }
        }
    }

    private void removeFromOwnerIndexLocked(long ownerKey, PosKey pk) {
        Long ok = Long.valueOf(ownerKey);
        HashSet<PosKey> set = ownerIndex.get(ok);
        if (set != null) {
            set.remove(pk);
            if (set.isEmpty()) {
                ownerIndex.remove(ok);
            }
        }
    }

    // -----------------------------------------------------------------------
    // Little-endian wire codec (matches packages/sdk/published_container.blood)
    // -----------------------------------------------------------------------

    /** Encodes a 48-byte {@link SlotSpec} into {@code dst} at {@code off}. */
    public static void encodeSpec(byte[] dst, int off, SlotSpec s) {
        putLe64(dst, off, s.itemHash);
        putLe64(dst, off + 8, s.filterItemHash);
        putLe64(dst, off + 16, s.expectedSeq);
        putLe32(dst, off + 24, s.metaId);
        putLe32(dst, off + 28, s.filterMetaId);
        putLe32(dst, off + 32, s.count);
        putLe32(dst, off + 36, s.limit);
        putLe16(dst, off + 40, s.slot);
        putLe16(dst, off + 42, s.flags);
        dst[off + 44] = (byte) s.insertMask;
        dst[off + 45] = (byte) s.extractMask;
        dst[off + 46] = 0;
        dst[off + 47] = 0;
    }

    /** Decodes a 48-byte {@link SlotSpec} from {@code src} at {@code off}, or {@code null} if short. */
    public static SlotSpec decodeSpec(byte[] src, int off, int len) {
        if (src == null || off < 0 || len < SPEC_WIRE_BYTES || off + SPEC_WIRE_BYTES > src.length) {
            return null;
        }
        if (src[off + 46] != 0 || src[off + 47] != 0) {
            return null;
        }
        return new SlotSpec(
            getLe16(src, off + 40),
            src[off + 44] & 0xFF,
            src[off + 45] & 0xFF,
            getLe16(src, off + 42),
            getLe32(src, off + 32),
            getLe32(src, off + 36),
            getLe64(src, off),
            getLe32(src, off + 24),
            getLe64(src, off + 8),
            getLe32(src, off + 28),
            getLe64(src, off + 16)
        );
    }

    /** Encodes a 40-byte {@link PublishResult} into {@code dst} at {@code off}. */
    public static int encodeResult(byte[] dst, int off, PublishResult r) {
        putLe64(dst, off, r.seq);
        putLe64(dst, off + 8, r.epoch);
        putLe64(dst, off + 16, r.itemHash);
        putLe32(dst, off + 24, r.metaId);
        putLe32(dst, off + 28, r.count);
        dst[off + 32] = (byte) r.status;
        dst[off + 33] = 0;
        dst[off + 34] = 0;
        dst[off + 35] = 0;
        putLe32(dst, off + 36, r.pendingDeltas);
        return RESULT_WIRE_BYTES;
    }

    /** Decodes a 40-byte {@link PublishResult} from {@code src} at {@code off}. */
    public static PublishResult decodeResult(byte[] src, int off) {
        return new PublishResult(
            src[off + 32] & 0xFF,
            getLe64(src, off),
            getLe64(src, off + 8),
            getLe64(src, off + 16),
            getLe32(src, off + 24),
            getLe32(src, off + 28),
            getLe32(src, off + 36)
        );
    }

    /** Encodes a 56-byte {@link Delta} into {@code dst} at {@code off}. */
    public static int encodeDelta(byte[] dst, int off, Delta d) {
        putLe64(dst, off, d.seq);
        putLe64(dst, off + 8, d.epoch);
        putLe64(dst, off + 16, d.itemHash);
        putLe32(dst, off + 24, d.dim);
        putLe32(dst, off + 28, d.x);
        putLe32(dst, off + 32, d.y);
        putLe32(dst, off + 36, d.z);
        putLe32(dst, off + 40, d.metaId);
        putLe32(dst, off + 44, d.delta);
        putLe32(dst, off + 48, d.newCount);
        putLe16(dst, off + 52, d.slot);
        dst[off + 54] = (byte) d.kind;
        dst[off + 55] = (byte) d.flags;
        return DELTA_WIRE_BYTES;
    }

    /** Decodes a 56-byte {@link Delta} from {@code src} at {@code off}. */
    public static Delta decodeDelta(byte[] src, int off) {
        return new Delta(
            getLe64(src, off),
            getLe64(src, off + 8),
            getLe64(src, off + 16),
            getLe32(src, off + 24),
            getLe32(src, off + 28),
            getLe32(src, off + 32),
            getLe32(src, off + 36),
            getLe32(src, off + 40),
            getLe32(src, off + 44),
            getLe32(src, off + 48),
            getLe16(src, off + 52),
            src[off + 54] & 0xFF,
            src[off + 55] & 0xFF
        );
    }

    /** Reads an unsigned 16-bit little-endian integer. */
    public static int getLe16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    /** Reads a 32-bit little-endian integer. */
    public static int getLe32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    /** Reads a 64-bit little-endian integer. */
    public static long getLe64(byte[] b, int off) {
        return (getLe32(b, off) & 0xFFFF_FFFFL) | ((getLe32(b, off + 4) & 0xFFFF_FFFFL) << 32);
    }

    /** Writes a 16-bit little-endian integer. */
    public static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
    }

    /** Writes a 32-bit little-endian integer. */
    public static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    /** Writes a 64-bit little-endian integer. */
    public static void putLe64(byte[] b, int off, long v) {
        putLe32(b, off, (int) v);
        putLe32(b, off + 4, (int) (v >>> 32));
    }
}
