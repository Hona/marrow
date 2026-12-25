package com.marrow.hostcore;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntPredicate;

/**
 * Pure-JDK little-endian encoder and bounded delta tracker for {@code MEM1} transient-to-live
 * entity alias frames ({@link #MEM1_FLAG_HAS_ENTITY_ALIASES}) published on
 * {@link HostCoreRuntime#CFG_ENTITY_MIRROR_RING}.
 *
 * <p>Maps server-spawned transient handles ({@code 0x8000_0000_xxxxxxxx}) returned by
 * {@code WorldWrite.spawn_entity} and {@code WorldWrite.drop_item} to canonical live entity IDs
 * ({@code (1L << 32) | Integer.toUnsignedLong(mcId)}) so mirror-backed runtime reads and writes
 * accept the returned handle once the host drains the spawn command and mirrors the entity.
 */
public final class EntityAliasCodec {
    /** Four-byte little-endian magic {@code "MEM1"} ({@code 0x314D454D}). */
    public static final int MEM1_MAGIC = 0x314D_454D;
    /** Fixed byte length of a {@code MEM1} batch header ({@code 16}). */
    public static final int MEM1_HEADER_BYTES = 16;
    /** {@code MEM1} header flag bit 11: trailing entity-alias section present. */
    public static final int MEM1_FLAG_HAS_ENTITY_ALIASES = 1 << 11;
    /** Byte length of the alias section header ({@code count: u16, alias_flags: u16}). */
    public static final int SECTION_HEADER_BYTES = 4;
    /** Combined byte length of a standalone alias-only {@code MEM1} frame header ({@code 20}). */
    public static final int BATCH_HEADER_BYTES = MEM1_HEADER_BYTES + SECTION_HEADER_BYTES;
    /** Byte length of one {@code (transient_id: u64, live_id: u64)} record ({@code 16}). */
    public static final int RECORD_BYTES = 16;

    /** Alias section flag bit 0: clear all stored aliases before applying records. */
    public static final int FLAG_CLEAR_ALL = 1;
    /** Bitmask of all defined alias section flag bits. */
    public static final int FLAG_MASK = FLAG_CLEAR_ALL;

    /** High 32-bit generation tag for transient spawn handles ({@code 0x8000_0000}). */
    public static final long TRANSIENT_ENTITY_GEN = 0x8000_0000L;
    /** Hard upper bound on active alias bindings (matches {@code world_mirror.MAX_ENTITY_ALIASES}). */
    public static final int MAX_ALIASES = 16_384;
    /** Maximum alias records allowed in one {@code MEM1} frame ({@code (65536 - 20) / 16}). */
    public static final int MAX_RECORDS_PER_BATCH = 4_094;
    /** Target maximum byte size of one {@code MEM1} alias batch ({@code 61,440} bytes). */
    public static final int TARGET_BATCH_BYTES = 61_440;
    /** Maximum alias batches pushed in a single {@link Tracker#flush} call. */
    public static final int MAX_BATCHES_PER_FLUSH = 4;

    /**
     * {@link HostAbi#CMD_DROP_ITEMS} command flag bit 0: an 8-byte little-endian transient
     * {@code entity_id: u64} trails the {@code count * 16} resource-stack entries and binds to
     * the first spawned {@code ItemEntity} when {@code count == 1}.
     */
    public static final int CMD_DROP_FLAG_HAS_TRANSIENT_ID = 1;

    private EntityAliasCodec() {}

    /** Sink used to publish one encoded {@code MEM1} batch; returns {@code false} when full. */
    @FunctionalInterface
    public interface BatchSink {
        /** Publishes {@code buf[off..off+len)} and returns {@code true} if accepted. */
        boolean publish(byte[] buf, int off, int len);
    }

    /** Returns {@code true} when {@code id} has generation {@code 0x8000_0000} and non-zero low 32 bits. */
    public static boolean isTransientId(long id) {
        return (id >>> 32) == TRANSIENT_ENTITY_GEN && (int) id != 0;
    }

    /** Returns {@code true} when {@code liveId} is non-transient and has non-zero low 32 bits. */
    public static boolean isValidLiveId(long liveId) {
        return (liveId >>> 32) != TRANSIENT_ENTITY_GEN && (int) liveId != 0;
    }

    /** Packs a non-zero Minecraft entity ID into a canonical generation-1 live entity ID. */
    public static long liveEntityId(int mcId) {
        return (1L << 32) | Integer.toUnsignedLong(mcId);
    }

    /**
     * Encodes a standalone 20-byte alias-only {@code MEM1} frame header at {@code dst[off..off+20)}.
     *
     * @return {@link #BATCH_HEADER_BYTES} ({@code 20}), or {@code 0} when arguments are invalid
     */
    public static int encodeBatchHeader(byte[] dst, int off, int aliasFlags, int count, int tick) {
        if (dst == null || off < 0 || dst.length - off < BATCH_HEADER_BYTES
            || (aliasFlags & ~FLAG_MASK) != 0
            || count < 0 || count > MAX_RECORDS_PER_BATCH) {
            return 0;
        }
        putLe32(dst, off, MEM1_MAGIC);
        putLe16(dst, off + 4, MEM1_FLAG_HAS_ENTITY_ALIASES);
        putLe16(dst, off + 6, 0);
        putLe32(dst, off + 8, 0);
        putLe32(dst, off + 12, tick);
        putLe16(dst, off + 16, count);
        putLe16(dst, off + 18, aliasFlags);
        return BATCH_HEADER_BYTES;
    }

    /**
     * Encodes one 16-byte alias record at {@code dst[off..off+16)}. Pass {@code liveId == 0L} to
     * encode a removal.
     *
     * @return {@link #RECORD_BYTES} ({@code 16}), or {@code 0} when arguments are invalid
     */
    public static int encodeRecord(byte[] dst, int off, long transientId, long liveId) {
        if (dst == null || off < 0 || dst.length - off < RECORD_BYTES
            || !isTransientId(transientId)
            || (liveId != 0L && !isValidLiveId(liveId))) {
            return 0;
        }
        putLe64(dst, off, transientId);
        putLe64(dst, off + 8, liveId);
        return RECORD_BYTES;
    }

    private static void putLe16(byte[] b, int i, int v) {
        b[i] = (byte) v;
        b[i + 1] = (byte) (v >>> 8);
    }

    private static void putLe32(byte[] b, int i, int v) {
        b[i] = (byte) v;
        b[i + 1] = (byte) (v >>> 8);
        b[i + 2] = (byte) (v >>> 16);
        b[i + 3] = (byte) (v >>> 24);
    }

    private static void putLe64(byte[] b, int i, long v) {
        putLe32(b, i, (int) v);
        putLe32(b, i + 4, (int) (v >>> 32));
    }

    private static long getLe64(byte[] b, int i) {
        long lo = Integer.toUnsignedLong(Xxh64.le32(b, i));
        long hi = Integer.toUnsignedLong(Xxh64.le32(b, i + 4));
        return lo | (hi << 32);
    }

    /**
     * Bounded, thread-safe 1:1 tracker of {@code transientId <-> mcId} bindings with delta
     * queueing and ring-full retry.
     *
     * <p>{@link #getMcId(long)} and {@link #isEmpty()} are lock-free. Mutations are guarded by
     * {@code this}; {@link #flush} and {@link #onInactive} release the lock while invoking the
     * {@link BatchSink} and retain unsent deltas whenever the sink returns {@code false}.
     *
     * <p>Unpublished bindings that are unbound before flushing are cancelled in place without
     * queueing a removal record, so {@code pending} stays bounded by {@code 2 * maxEntries}.
     */
    public static final class Tracker {
        private final int maxEntries;
        private final ConcurrentHashMap<Long, Integer> byTransient = new ConcurrentHashMap<>();
        private final HashMap<Integer, Long> byMcId = new HashMap<>();
        private final HashSet<Long> published = new HashSet<>();
        private final LinkedHashMap<Long, Long> pending = new LinkedHashMap<>();
        private boolean pendingClearAll;
        private boolean lastClearNotified;
        private long epoch;
        private volatile boolean hasPending;

        /** Creates a tracker bounded to {@link #MAX_ALIASES}. */
        public Tracker() {
            this(MAX_ALIASES);
        }

        /** Creates a tracker bounded to {@code maxEntries} (clamped to {@code 1..MAX_ALIASES}). */
        public Tracker(int maxEntries) {
            this.maxEntries = Math.max(1, Math.min(maxEntries, MAX_ALIASES));
        }

        /** Returns the bound Minecraft entity ID for {@code transientId}, or {@code 0} if absent. */
        public int getMcId(long transientId) {
            if (!isTransientId(transientId) || byTransient.isEmpty()) {
                return 0;
            }
            Integer v = byTransient.get(transientId);
            return v != null ? v.intValue() : 0;
        }

        /** Returns {@code true} when no active bindings are stored. */
        public boolean isEmpty() {
            return byTransient.isEmpty();
        }

        /** Returns the number of active bindings. */
        public int size() {
            return byTransient.size();
        }

        /** Returns {@code true} when a clear-all or delta record is waiting to be flushed. */
        public boolean hasPending() {
            return hasPending;
        }

        /** Returns the number of queued delta records (excluding the clear-all flag). */
        public synchronized int pendingCount() {
            return pending.size();
        }

        /** Returns {@code true} when a {@link #FLAG_CLEAR_ALL} header is queued. */
        public synchronized boolean isPendingClearAll() {
            return pendingClearAll;
        }

        /** Returns the number of bindings believed to be resident in the native runtime. */
        public synchronized int publishedCount() {
            return published.size();
        }

        /**
         * Binds {@code transientId} to {@code mcId} (strictly 1:1) and queues a delta.
         *
         * @return {@code false} when arguments are invalid or the tracker is full for a new key
         */
        public synchronized boolean bind(long transientId, int mcId) {
            if (!isTransientId(transientId) || mcId == 0) {
                return false;
            }
            Integer prevMc = byTransient.get(transientId);
            if (prevMc != null && prevMc.intValue() == mcId) {
                return true;
            }
            Long prevT = byMcId.get(mcId);
            if (prevMc == null && prevT == null && byTransient.size() >= maxEntries) {
                return false;
            }
            if (prevT != null && prevT.longValue() != transientId) {
                unbindLocked(prevT.longValue());
            }
            if (prevMc != null) {
                byMcId.remove(prevMc, transientId);
            }
            byTransient.put(transientId, mcId);
            byMcId.put(mcId, transientId);
            // Re-insert so a rebind follows any earlier removal in FIFO order.
            pending.remove(transientId);
            pending.put(transientId, liveEntityId(mcId));
            hasPending = true;
            return true;
        }

        /** Removes the binding for {@code transientId} and queues a removal if published. */
        public synchronized boolean unbind(long transientId) {
            if (!isTransientId(transientId)) {
                return false;
            }
            return unbindLocked(transientId);
        }

        /** Removes {@code transientId} only when it is still bound to {@code expectedMcId}. */
        public synchronized boolean unbindIfMatches(long transientId, int expectedMcId) {
            if (!isTransientId(transientId) || expectedMcId == 0) {
                return false;
            }
            Integer cur = byTransient.get(transientId);
            if (cur == null || cur.intValue() != expectedMcId) {
                return false;
            }
            return unbindLocked(transientId);
        }

        /** Removes any binding targeting {@code mcId} and queues a removal if published. */
        public synchronized boolean unbindByMcId(int mcId) {
            if (mcId == 0) {
                return false;
            }
            Long tid = byMcId.get(mcId);
            return tid != null && unbindLocked(tid.longValue());
        }

        /**
         * Removes every binding whose {@code mcId} fails {@code isAlive}, queueing removals for
         * previously published entries.
         *
         * @return number of bindings removed
         */
        public synchronized int prune(IntPredicate isAlive) {
            if (isAlive == null || byTransient.isEmpty()) {
                return 0;
            }
            int removed = 0;
            Iterator<Map.Entry<Long, Integer>> it = byTransient.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Long, Integer> e = it.next();
                int mcId = e.getValue().intValue();
                if (!isAlive.test(mcId)) {
                    long tid = e.getKey().longValue();
                    it.remove();
                    byMcId.remove(mcId, tid);
                    queueRemovalLocked(tid);
                    removed++;
                }
            }
            if (removed > 0) {
                hasPending = pendingClearAll || !pending.isEmpty();
            }
            return removed;
        }

        /**
         * Drops all local bindings and queued deltas. When {@code notifyRuntime} is {@code true}
         * and any binding was published (or a clear was already pending), schedules a
         * {@link #FLAG_CLEAR_ALL} frame for the next {@link #flush}.
         */
        public synchronized void clear(boolean notifyRuntime) {
            boolean needClear = notifyRuntime && (!published.isEmpty() || pendingClearAll);
            byTransient.clear();
            byMcId.clear();
            published.clear();
            pending.clear();
            pendingClearAll = needClear;
            lastClearNotified = notifyRuntime;
            epoch++;
            hasPending = needClear;
        }

        /**
         * Called when entity mirroring becomes inactive. Clears published aliases in the runtime
         * (when {@code sink} is non-null) while keeping live local bindings queued to republish if
         * mirroring turns back on.
         *
         * @return {@code true} if a clear-all frame was published
         */
        public boolean onInactive(BatchSink sink, byte[] buf, int tick) {
            final long snapEpoch;
            synchronized (this) {
                if (published.isEmpty() && !pendingClearAll) {
                    return false;
                }
                if (!published.isEmpty()) {
                    published.clear();
                    pending.clear();
                    for (Map.Entry<Long, Integer> e : byTransient.entrySet()) {
                        pending.put(e.getKey(), liveEntityId(e.getValue().intValue()));
                    }
                    epoch++;
                    lastClearNotified = true;
                }
                if (sink == null) {
                    pendingClearAll = false;
                    hasPending = !pending.isEmpty();
                    return false;
                }
                pendingClearAll = true;
                hasPending = true;
                snapEpoch = this.epoch;
            }
            if (buf == null || encodeBatchHeader(buf, 0, FLAG_CLEAR_ALL, 0, tick) == 0) {
                return false;
            }
            if (!sink.publish(buf, 0, BATCH_HEADER_BYTES)) {
                return false;
            }
            synchronized (this) {
                if (this.epoch == snapEpoch) {
                    this.pendingClearAll = false;
                    this.hasPending = !this.pending.isEmpty();
                }
            }
            return true;
        }

        /**
         * Encodes and publishes up to {@link #MAX_BATCHES_PER_FLUSH} pending alias batches using
         * caller-owned scratch buffer {@code buf}. Stops immediately when {@code sink} returns
         * {@code false}, leaving unsent deltas queued for retry.
         *
         * @return number of batches accepted by {@code sink}
         */
        public int flush(BatchSink sink, byte[] buf, int tick) {
            if (!hasPending || sink == null || buf == null || buf.length < BATCH_HEADER_BYTES) {
                return 0;
            }
            int capBytes = Math.min(buf.length, TARGET_BATCH_BYTES);
            int maxPerBatch = Math.min(MAX_RECORDS_PER_BATCH, (capBytes - BATCH_HEADER_BYTES) / RECORD_BYTES);
            int batchesSent = 0;
            while (batchesSent < MAX_BATCHES_PER_FLUSH) {
                final long snapEpoch;
                final boolean batchClear;
                final int n;
                final int totalLen;
                synchronized (this) {
                    if (!pendingClearAll && pending.isEmpty()) {
                        hasPending = false;
                        break;
                    }
                    if (!pendingClearAll && maxPerBatch == 0) {
                        break;
                    }
                    snapEpoch = this.epoch;
                    batchClear = this.pendingClearAll;
                    int pos = BATCH_HEADER_BYTES;
                    int written = 0;
                    if (maxPerBatch > 0) {
                        for (Map.Entry<Long, Long> e : pending.entrySet()) {
                            if (written >= maxPerBatch) {
                                break;
                            }
                            putLe64(buf, pos, e.getKey().longValue());
                            putLe64(buf, pos + 8, e.getValue().longValue());
                            pos += RECORD_BYTES;
                            written++;
                        }
                    }
                    n = written;
                    if (encodeBatchHeader(buf, 0, batchClear ? FLAG_CLEAR_ALL : 0, n, tick) == 0) {
                        break;
                    }
                    totalLen = pos;
                }
                if (!sink.publish(buf, 0, totalLen)) {
                    break;
                }
                synchronized (this) {
                    if (this.epoch == snapEpoch) {
                        if (batchClear) {
                            this.pendingClearAll = false;
                            this.published.clear();
                        }
                        int pos = BATCH_HEADER_BYTES;
                        for (int i = 0; i < n; i++) {
                            long tid = getLe64(buf, pos);
                            long lid = getLe64(buf, pos + 8);
                            pos += RECORD_BYTES;
                            Long cur = this.pending.get(tid);
                            if (lid == 0L) {
                                this.published.remove(tid);
                                if (cur != null && cur.longValue() == 0L) {
                                    this.pending.remove(tid);
                                }
                            } else {
                                this.published.add(tid);
                                if (cur != null && cur.longValue() == lid) {
                                    this.pending.remove(tid);
                                } else if (cur == null && !this.byTransient.containsKey(tid)) {
                                    // Unbound concurrently while this bind was in flight.
                                    this.pending.put(tid, 0L);
                                }
                            }
                        }
                        this.hasPending = this.pendingClearAll || !this.pending.isEmpty();
                    } else if (this.lastClearNotified && n > 0) {
                        this.pendingClearAll = true;
                        this.hasPending = true;
                    }
                }
                batchesSent++;
            }
            return batchesSent;
        }

        private boolean unbindLocked(long transientId) {
            Integer prevMc = byTransient.remove(transientId);
            if (prevMc == null) {
                return false;
            }
            byMcId.remove(prevMc, transientId);
            queueRemovalLocked(transientId);
            hasPending = pendingClearAll || !pending.isEmpty();
            return true;
        }

        private void queueRemovalLocked(long transientId) {
            pending.remove(transientId);
            if (published.contains(transientId) && !pendingClearAll) {
                pending.put(transientId, 0L);
            }
        }
    }
}
