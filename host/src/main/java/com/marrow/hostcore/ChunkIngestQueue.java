package com.marrow.hostcore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;

/**
 * Thread-safe, bounded, deduplicating coordinate queue for streaming chunk sections and column
 * unloads into {@link ChunkIngestBridge}'s SPSC {@code ChunkIngestRing}.
 *
 * <p>Entries store coordinates rather than copied voxel snapshots, so repeated block, light, or
 * biome updates inside the same section coalesce into a single live read during {@link #drain}.
 * Unloads always drain ahead of section loads so a reloaded column never races behind its own
 * {@code OP_UNLOAD_COLUMN}. When the ring lacks space, draining stops cleanly and keeps the
 * unwritten entry at the head of the queue for the next tick.
 */
public final class ChunkIngestQueue {

    /**
     * Default cap on queued section coordinates (priority + bulk combined). Covers a full vanilla
     * render distance 32 burst ({@code 65 * 65 * 24 = 101,400} Overworld sections) plus headroom.
     */
    public static final int DEFAULT_MAX_PENDING_SECTIONS = 131_072;

    /** Default cap on queued column-unload coordinates. */
    public static final int DEFAULT_MAX_PENDING_UNLOADS = 16_384;

    /** JVM system property overriding the resident chunk-mirror section budget. */
    public static final String PROP_MAX_MIRROR_SECTIONS = "marrow.chunk_mirror.max_sections";

    /** Diagnostic code emitted when the chunk mirror enters or recovers from a full-budget episode. */
    public static final String DIAG_CHUNK_MIRROR_FULL = "CHUNK_MIRROR_FULL";

    /**
     * Default resident section budget for clients and singleplayer, matching native
     * {@code world_mirror.MAX_SECTIONS}. Columns beyond this budget are evicted farthest from any
     * player (force-loaded columns last) and kept in a deferred set so they are re-sent
     * automatically when room opens or a player returns.
     */
    public static final int DEFAULT_MAX_MIRROR_SECTIONS = 131_072;

    /**
     * Default resident section budget for dedicated servers, matching native
     * {@code world_mirror.DEFAULT_SERVER_MAX_SECTIONS} (roughly 49 spread-out Overworld players at
     * view distance 10). Native storage starts at 64 slots and grows on demand.
     */
    public static final int DEFAULT_SERVER_MAX_MIRROR_SECTIONS = 524_288;

    /**
     * Minimum section budget accepted by {@link #PROP_MAX_MIRROR_SECTIONS}, matching native
     * {@code world_mirror.MIN_CONFIGURABLE_SECTIONS}.
     */
    public static final int MIN_CONFIGURABLE_MIRROR_SECTIONS = 1_024;

    /**
     * Maximum section budget accepted by {@link #PROP_MAX_MIRROR_SECTIONS}, matching native
     * {@code world_mirror.MAX_CONFIGURABLE_SECTIONS}.
     */
    public static final int MAX_CONFIGURABLE_MIRROR_SECTIONS = 2_097_152;

    /** Default maximum section records encoded and pushed per tick drain. */
    public static final int DEFAULT_MAX_SECTIONS_PER_DRAIN = 512;

    /** Default maximum 32-byte column-unload records pushed per tick drain. */
    public static final int DEFAULT_MAX_UNLOADS_PER_DRAIN = 4_096;

    /** Maximum same-tick load+unload columns preserved or flushed per drain cycle when {@code CAP_WORLD_READ} is active. */
    public static final int DEFAULT_MAX_TRANSIENT_COLUMNS = 64;

    /** Default cap on extra queued priority (block-edit) sections flushed alongside a block event's target section. */
    public static final int DEFAULT_MAX_PRIORITY_FLUSH_PER_EVENT = 64;

    private static final int[] ADJ_DX = { 0, 0, -1, 1, 0, 0 };
    private static final int[] ADJ_DY = { 1, -1, 0, 0, 0, 0 };
    private static final int[] ADJ_DZ = { 0, 0, 0, 0, -1, 1 };

    /** Section enqueue reason: initial column load or block-state edit (dominates light/biome). */
    public static final int REASON_BLOCKS = 1;
    /** Section enqueue reason: sky or block light update only. */
    public static final int REASON_LIGHT = 2;
    /** Section enqueue reason: biome update only. */
    public static final int REASON_BIOME = 4;

    private static final long MAX_SAFE_CHUNK_DELTA = 2_000_000_000L;
    private static final int[] EMPTY_INTS = new int[0];

    /** Dimension-qualified chunk column coordinate. */
    public record ColumnKey(int dim, int cx, int cz) {}

    /** Dimension-qualified 16x16x16 chunk section coordinate. */
    public record SectionKey(int dim, int sx, int sy, int sz) {}

    /** Active player chunk-column anchor used for farthest-first mirror eviction. */
    public record Anchor(int dim, int cx, int cz) {}

    /** Outcome returned by {@link SectionWriter#write}. */
    public enum WriteOutcome {
        /** The section record was written into the ring. */
        WRITTEN,
        /** The section is no longer loaded or out of bounds; discard without retrying. */
        SKIP,
        /** The ring lacked contiguous space; keep the section queued and stop draining. */
        RING_FULL
    }

    /** Callback that reads a live section on the owning thread and writes it into {@code ring}. */
    @FunctionalInterface
    public interface SectionWriter {
        WriteOutcome write(OffHeapRegion ring, int dim, int sx, int sy, int sz, int generation, boolean playerEdit);
    }

    /**
     * Callback that reads a live section on the owning thread and writes it into {@code ring} with
     * {@link ChunkIngestBridge#FLAG_META_MASK} metadata bits (reason and {@code FLAG_COLUMN_END}).
     */
    @FunctionalInterface
    public interface FlaggedSectionWriter {
        WriteOutcome write(
            OffHeapRegion ring, int dim, int sx, int sy, int sz,
            int generation, boolean playerEdit, int extraFlags
        );
    }

    /** Predicate checking whether column {@code (cx, cz)} is still loaded in a dimension. */
    @FunctionalInterface
    public interface ColumnPredicate {
        boolean isLoaded(int cx, int cz);
    }

    @FunctionalInterface
    public interface ForcedColumnPredicate {
        boolean isForced(int dim, int cx, int cz);
    }

    private final int maxPendingSections;
    private final int maxPendingUnloads;
    private volatile int maxMirrorSections;
    private final Object drainLock = new Object();

    // Guarded by `this`.
    private final HashMap<ColumnKey, Long> loadedColumns = new HashMap<>();
    private final HashMap<ColumnKey, Integer> emittedColumns = new HashMap<>();
    private final LinkedHashSet<ColumnKey> deferredColumns = new LinkedHashSet<>();
    private final LinkedHashSet<ColumnKey> pendingUnloads = new LinkedHashSet<>();
    private final LinkedHashSet<SectionKey> pendingPriority = new LinkedHashSet<>();
    private final LinkedHashSet<SectionKey> pendingLoads = new LinkedHashSet<>();
    // Absent entry means REASON_BLOCKS for any queued SectionKey.
    private final HashMap<SectionKey, Integer> sectionReasons = new HashMap<>();
    private final HashMap<ColumnKey, Integer> pendingPerColumn = new HashMap<>();
    // Columns unloaded before their pending load drained, kept within bound when preserveTransient is requested.
    private final HashMap<ColumnKey, Long> transientColumns = new HashMap<>();
    private int transientFlushedThisCycle;
    private long loadedSections;
    private int emittedSections;
    private int nextGeneration = 1;
    private long epoch;
    private long overflowedSections;
    private long overflowedUnloads;
    private long evictedColumns;
    private long deferredEvents;

    /** Creates a queue with default bounds. */
    public ChunkIngestQueue() {
        this(DEFAULT_MAX_PENDING_SECTIONS, DEFAULT_MAX_PENDING_UNLOADS, DEFAULT_MAX_MIRROR_SECTIONS);
    }

    /** Creates a queue with explicit positive pending bounds and the default mirror section budget. */
    public ChunkIngestQueue(int maxPendingSections, int maxPendingUnloads) {
        this(maxPendingSections, maxPendingUnloads, DEFAULT_MAX_MIRROR_SECTIONS);
    }

    /** Creates a queue with explicit positive pending bounds and resident mirror section budget. */
    public ChunkIngestQueue(int maxPendingSections, int maxPendingUnloads, int maxMirrorSections) {
        if (maxPendingSections <= 0) {
            throw new IllegalArgumentException("maxPendingSections must be > 0: " + maxPendingSections);
        }
        if (maxPendingUnloads <= 0) {
            throw new IllegalArgumentException("maxPendingUnloads must be > 0: " + maxPendingUnloads);
        }
        if (maxMirrorSections <= 0) {
            throw new IllegalArgumentException("maxMirrorSections must be > 0: " + maxMirrorSections);
        }
        this.maxPendingSections = maxPendingSections;
        this.maxPendingUnloads = maxPendingUnloads;
        this.maxMirrorSections = maxMirrorSections;
    }

    /**
     * Creates a queue sized for {@code maxMirrorSections}, scaling pending load and unload caps so
     * larger dedicated-server budgets do not spuriously overflow on initial backfill or full unload.
     */
    public static ChunkIngestQueue forMirrorBudget(int maxMirrorSections) {
        if (maxMirrorSections <= 0) {
            throw new IllegalArgumentException("maxMirrorSections must be > 0: " + maxMirrorSections);
        }
        int pendingSections = Math.max(DEFAULT_MAX_PENDING_SECTIONS, maxMirrorSections);
        int pendingUnloads = Math.max(DEFAULT_MAX_PENDING_UNLOADS, maxMirrorSections / 8);
        return new ChunkIngestQueue(pendingSections, pendingUnloads, maxMirrorSections);
    }

    /** Returns the default resident section budget for a dedicated server or client/singleplayer host. */
    public static int defaultMaxMirrorSections(boolean dedicatedServer) {
        return dedicatedServer ? DEFAULT_SERVER_MAX_MIRROR_SECTIONS : DEFAULT_MAX_MIRROR_SECTIONS;
    }

    /**
     * Parses a strict unsigned decimal {@link #PROP_MAX_MIRROR_SECTIONS} value in
     * {@code [MIN_CONFIGURABLE_MIRROR_SECTIONS, MAX_CONFIGURABLE_MIRROR_SECTIONS]}, returning
     * {@code -1} when {@code raw} is null, malformed, or out of range.
     */
    public static int parseMaxMirrorSections(String raw) {
        if (raw == null) {
            return -1;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return -1;
        }
        int value = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1;
            }
            int digit = c - '0';
            if (value > (MAX_CONFIGURABLE_MIRROR_SECTIONS - digit) / 10) {
                return -1;
            }
            value = value * 10 + digit;
        }
        return value < MIN_CONFIGURABLE_MIRROR_SECTIONS ? -1 : value;
    }

    /**
     * Edge-triggered reporter for {@link #DIAG_CHUNK_MIRROR_FULL} budget pressure episodes.
     *
     * <p>Emits one {@code WARN} diagnostic when eviction or deferral begins, stays silent across
     * repeated evictions and deferrals while pressure remains active (new events or deferred
     * columns still waiting), and emits one recovery summary once all deferred columns clear with
     * no new eviction or deferral.
     */
    public static final class OverflowTracker {
        private volatile boolean overflowing;
        private long lastEvicted;
        private long lastDeferredEvents;
        private long episodeStartEvicted;
        private long episodeStartDeferredEvents;
        private int peakDeferredColumns;
        private long overflowDrains;

        /** Creates an idle overflow tracker. */
        public OverflowTracker() {}

        /**
         * Observes {@code queue}'s current budget snapshot and emits an edge-triggered
         * {@link #DIAG_CHUNK_MIRROR_FULL} {@code WARN} diagnostic to {@code diag} (when non-null)
         * on episode start or recovery.
         *
         * @return {@code true} while an overflow episode is active after this observation.
         */
        public boolean observe(ChunkIngestQueue queue, HostDiagRing diag) {
            Objects.requireNonNull(queue, "queue");
            int budget;
            int resident;
            int deferredCols;
            long evicted;
            long deferredEv;
            synchronized (queue) {
                budget = queue.maxMirrorSections;
                resident = queue.emittedSections;
                deferredCols = queue.deferredColumns.size();
                evicted = queue.evictedColumns;
                deferredEv = queue.deferredEvents;
            }
            return observe(budget, resident, deferredCols, evicted, deferredEv, diag);
        }

        /**
         * Observes an explicit budget snapshot and emits an edge-triggered
         * {@link #DIAG_CHUNK_MIRROR_FULL} {@code WARN} diagnostic on episode start or recovery.
         *
         * @return {@code true} while an overflow episode is active after this observation.
         */
        public synchronized boolean observe(
            int budget,
            int residentSections,
            int deferredColumns,
            long evictedTotal,
            long deferredEventsTotal,
            HostDiagRing diag
        ) {
            long ev = Math.max(0L, evictedTotal);
            long defEv = Math.max(0L, deferredEventsTotal);
            int defCols = Math.max(0, deferredColumns);
            if (ev < lastEvicted || defEv < lastDeferredEvents) {
                reset();
            }
            boolean newPressure = ev > lastEvicted || defEv > lastDeferredEvents;
            if (!overflowing) {
                if (!newPressure) {
                    return false;
                }
                overflowing = true;
                episodeStartEvicted = lastEvicted;
                episodeStartDeferredEvents = lastDeferredEvents;
                lastEvicted = ev;
                lastDeferredEvents = defEv;
                peakDeferredColumns = defCols;
                overflowDrains = 1L;
                if (diag != null) {
                    diag.warn(
                        DIAG_CHUNK_MIRROR_FULL,
                        "Chunk mirror reached its " + budget
                            + "-section budget (resident=" + residentSections
                            + ", evictedColumns=" + ev
                            + ", deferredColumns=" + defCols
                            + "); farthest columns are held (force-loaded last) and re-sent when room opens"
                            + " or a player returns (raise with -D" + PROP_MAX_MIRROR_SECTIONS + "=<N>)"
                    );
                }
                return true;
            }
            if (newPressure || defCols > 0) {
                lastEvicted = ev;
                lastDeferredEvents = defEv;
                if (defCols > peakDeferredColumns) {
                    peakDeferredColumns = defCols;
                }
                if (overflowDrains < Long.MAX_VALUE) {
                    overflowDrains++;
                }
                return true;
            }
            long epEvicted = ev - episodeStartEvicted;
            long epDeferred = defEv - episodeStartDeferredEvents;
            int peak = peakDeferredColumns;
            long drains = overflowDrains;
            overflowing = false;
            peakDeferredColumns = 0;
            overflowDrains = 0L;
            if (diag != null) {
                diag.warn(
                    DIAG_CHUNK_MIRROR_FULL,
                    "Chunk mirror recovered: " + residentSections + "/" + budget
                        + " sections resident (episodeEvictedColumns=" + epEvicted
                        + ", episodeDeferredColumns=" + epDeferred
                        + ", peakDeferredColumns=" + peak
                        + ", overflowDrains=" + drains
                        + ", totalEvictedColumns=" + ev + ")"
                );
            }
            return false;
        }

        /** Returns {@code true} while an overflow episode is active. */
        public boolean isOverflowing() {
            return overflowing;
        }

        /** Returns the peak deferred column count during the active episode, or {@code 0} when idle. */
        public synchronized int peakDeferredColumns() {
            return peakDeferredColumns;
        }

        /** Returns the number of overflowing observations during the active episode, or {@code 0} when idle. */
        public synchronized long overflowDrains() {
            return overflowDrains;
        }

        /**
         * Clears an active episode without emitting a recovery diagnostic while preserving
         * {@code queue}'s cumulative counters as the new baseline (for disconnect or server stop
         * after {@link ChunkIngestQueue#unloadAllTracked()}).
         */
        public void resetEpisode(ChunkIngestQueue queue) {
            Objects.requireNonNull(queue, "queue");
            long ev;
            long defEv;
            synchronized (queue) {
                ev = queue.evictedColumns;
                defEv = queue.deferredEvents;
            }
            synchronized (this) {
                overflowing = false;
                lastEvicted = ev;
                lastDeferredEvents = defEv;
                episodeStartEvicted = ev;
                episodeStartDeferredEvents = defEv;
                peakDeferredColumns = 0;
                overflowDrains = 0L;
            }
        }

        /** Clears active episode state and counter baselines without emitting a recovery diagnostic. */
        public synchronized void reset() {
            overflowing = false;
            lastEvicted = 0L;
            lastDeferredEvents = 0L;
            episodeStartEvicted = 0L;
            episodeStartDeferredEvents = 0L;
            peakDeferredColumns = 0;
            overflowDrains = 0L;
        }
    }

    private static long packRange(int minSy, int maxSy) {
        return (((long) minSy) << 32) | (maxSy & 0xFFFF_FFFFL);
    }

    private static int unpackMinSy(long packed) {
        return (int) (packed >> 32);
    }

    private static int unpackMaxSy(long packed) {
        return (int) packed;
    }

    private static int sectionCount(long packed) {
        long count = (long) unpackMaxSy(packed) - unpackMinSy(packed) + 1L;
        if (count <= 0L) {
            return 0;
        }
        return count > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) count;
    }

    private static boolean isForcedColumn(ForcedColumnPredicate forced, ColumnKey col) {
        return forced != null && forced.isForced(col.dim(), col.cx(), col.cz());
    }

    private static long columnDistanceSq(ColumnKey col, int[] anchorDim, int[] anchorX, int[] anchorZ) {
        int n = anchorDim.length;
        if (n == 0) {
            return Long.MAX_VALUE;
        }
        int dim = col.dim();
        int cx = col.cx();
        int cz = col.cz();
        long best = Long.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            if (anchorDim[i] != dim) {
                continue;
            }
            long dx = (long) cx - anchorX[i];
            long dz = (long) cz - anchorZ[i];
            long adx = dx < 0L ? -dx : dx;
            long adz = dz < 0L ? -dz : dz;
            long d = (adx > MAX_SAFE_CHUNK_DELTA || adz > MAX_SAFE_CHUNK_DELTA)
                ? (Long.MAX_VALUE - 1L)
                : (adx * adx + adz * adz);
            if (d < best) {
                best = d;
                if (best == 0L) {
                    return 0L;
                }
            }
        }
        return best;
    }

    private static long columnDistanceSqIfGreater(
        ColumnKey col, int[] anchorDim, int[] anchorX, int[] anchorZ, long minExclusive
    ) {
        if (minExclusive == Long.MAX_VALUE) {
            return -1L;
        }
        int n = anchorDim.length;
        if (n == 0) {
            return Long.MAX_VALUE;
        }
        int dim = col.dim();
        int cx = col.cx();
        int cz = col.cz();
        long best = Long.MAX_VALUE;
        for (int i = 0; i < n; i++) {
            if (anchorDim[i] != dim) {
                continue;
            }
            long dx = (long) cx - anchorX[i];
            long dz = (long) cz - anchorZ[i];
            long adx = dx < 0L ? -dx : dx;
            long adz = dz < 0L ? -dz : dz;
            long d = (adx > MAX_SAFE_CHUNK_DELTA || adz > MAX_SAFE_CHUNK_DELTA)
                ? (Long.MAX_VALUE - 1L)
                : (adx * adx + adz * adz);
            if (d <= minExclusive) {
                return -1L;
            }
            if (d < best) {
                best = d;
            }
        }
        return best > minExclusive ? best : -1L;
    }

    private void incPendingColLocked(ColumnKey col) {
        Integer cur = pendingPerColumn.get(col);
        pendingPerColumn.put(col, cur == null ? 1 : cur + 1);
    }

    private int decPendingColLocked(ColumnKey col) {
        Integer cur = pendingPerColumn.get(col);
        if (cur == null || cur <= 1) {
            pendingPerColumn.remove(col);
            return 0;
        }
        int next = cur - 1;
        pendingPerColumn.put(col, next);
        return next;
    }

    private void mergeReasonLocked(SectionKey key, int reason, boolean newlyAdded) {
        if ((reason & REASON_BLOCKS) != 0) {
            sectionReasons.remove(key);
            return;
        }
        int masked = reason & (REASON_LIGHT | REASON_BIOME);
        if (masked == 0) {
            sectionReasons.remove(key);
            return;
        }
        if (newlyAdded) {
            sectionReasons.put(key, masked);
        } else {
            Integer prev = sectionReasons.get(key);
            if (prev != null) {
                sectionReasons.put(key, prev | masked);
            }
        }
    }

    private static int reasonToExtraFlags(int reason, boolean columnEnd) {
        int flags = columnEnd ? ChunkIngestBridge.FLAG_COLUMN_END : 0;
        if ((reason & REASON_BLOCKS) == 0) {
            if ((reason & REASON_LIGHT) != 0) {
                flags |= ChunkIngestBridge.FLAG_REASON_LIGHT_ONLY;
            }
            if ((reason & REASON_BIOME) != 0) {
                flags |= ChunkIngestBridge.FLAG_REASON_BIOME_ONLY;
            }
        }
        return flags;
    }

    private void cancelPendingSectionsLocked(ColumnKey col, long range) {
        int minSy = unpackMinSy(range);
        int maxSy = unpackMaxSy(range);
        for (int sy = minSy; sy <= maxSy; sy++) {
            SectionKey key = new SectionKey(col.dim(), col.cx(), sy, col.cz());
            boolean removed = pendingPriority.remove(key);
            removed |= pendingLoads.remove(key);
            if (removed) {
                sectionReasons.remove(key);
                decPendingColLocked(col);
            }
        }
    }

    private void deferColumnLocked(ColumnKey col, long range) {
        cancelPendingSectionsLocked(col, range);
        if (deferredColumns.add(col)) {
            deferredEvents++;
        }
    }

    private void queueColumnSectionsLocked(ColumnKey col, long range) {
        int minSy = unpackMinSy(range);
        int maxSy = unpackMaxSy(range);
        for (int sy = minSy; sy <= maxSy; sy++) {
            SectionKey key = new SectionKey(col.dim(), col.cx(), sy, col.cz());
            sectionReasons.remove(key);
            if (!pendingPriority.contains(key) && pendingLoads.add(key)) {
                incPendingColLocked(col);
            }
        }
    }

    private List<ColumnKey> selectVictimsLocked(
        int neededSecs,
        boolean incomingForced,
        long incomingDist,
        int[] anchorDim,
        int[] anchorX,
        int[] anchorZ,
        ForcedColumnPredicate forced
    ) {
        if (emittedColumns.isEmpty()) {
            return null;
        }
        if (!incomingForced && (anchorDim.length == 0 || incomingDist == Long.MAX_VALUE)) {
            return null;
        }
        List<ColumnKey> victims = new ArrayList<>(2);
        long freed = 0L;
        while (freed < neededSecs) {
            ColumnKey best = null;
            boolean bestIsNonForced = false;
            long bestDist = incomingForced ? -1L : incomingDist;
            for (ColumnKey cand : emittedColumns.keySet()) {
                if (victims.contains(cand)) {
                    continue;
                }
                boolean candForced = isForcedColumn(forced, cand);
                if (!incomingForced) {
                    if (candForced) {
                        continue;
                    }
                    long d = columnDistanceSqIfGreater(cand, anchorDim, anchorX, anchorZ, bestDist);
                    if (d >= 0L) {
                        bestDist = d;
                        best = cand;
                        if (bestDist == Long.MAX_VALUE) {
                            break;
                        }
                    }
                } else if (!candForced) {
                    if (anchorDim.length == 0) {
                        best = cand;
                        bestIsNonForced = true;
                        bestDist = Long.MAX_VALUE;
                        break;
                    }
                    long threshold = bestIsNonForced ? bestDist : -1L;
                    long d = columnDistanceSqIfGreater(cand, anchorDim, anchorX, anchorZ, threshold);
                    if (d >= 0L) {
                        best = cand;
                        bestIsNonForced = true;
                        bestDist = d;
                        if (bestDist == Long.MAX_VALUE) {
                            break;
                        }
                    }
                } else {
                    if (bestIsNonForced || anchorDim.length == 0 || incomingDist == Long.MAX_VALUE) {
                        continue;
                    }
                    long threshold = best == null ? incomingDist : bestDist;
                    long d = columnDistanceSqIfGreater(cand, anchorDim, anchorX, anchorZ, threshold);
                    if (d >= 0L) {
                        best = cand;
                        bestDist = d;
                    }
                }
            }
            if (best == null) {
                return null;
            }
            victims.add(best);
            freed += emittedColumns.get(best);
        }
        return victims;
    }

    private void reconcileDeferredLocked(
        int[] anchorDim,
        int[] anchorX,
        int[] anchorZ,
        ForcedColumnPredicate forced,
        int maxSections
    ) {
        if (deferredColumns.isEmpty()
            || pendingLoads.size() >= maxSections
            || pendingPriority.size() >= maxSections) {
            return;
        }
        HashSet<ColumnKey> seenNew = new HashSet<>();
        long inFlightNewSecs = 0L;
        for (SectionKey sk : pendingPriority) {
            ColumnKey ck = new ColumnKey(sk.dim(), sk.sx(), sk.sz());
            if (!emittedColumns.containsKey(ck) && seenNew.add(ck)) {
                Long r = loadedColumns.get(ck);
                if (r != null) {
                    inFlightNewSecs += sectionCount(r);
                }
            }
        }
        for (SectionKey sk : pendingLoads) {
            ColumnKey ck = new ColumnKey(sk.dim(), sk.sx(), sk.sz());
            if (!emittedColumns.containsKey(ck) && seenNew.add(ck)) {
                Long r = loadedColumns.get(ck);
                if (r != null) {
                    inFlightNewSecs += sectionCount(r);
                }
            }
        }
        final long priorInFlight = inFlightNewSecs;
        int admittedSecs = 0;
        while (!deferredColumns.isEmpty() && admittedSecs < maxSections) {
            ColumnKey best = null;
            boolean bestForced = false;
            long bestDist = Long.MAX_VALUE;
            if (anchorDim.length == 0 && forced == null) {
                best = deferredColumns.getFirst();
            } else {
                for (ColumnKey cand : deferredColumns) {
                    boolean candForced = isForcedColumn(forced, cand);
                    if (bestForced && !candForced) {
                        continue;
                    }
                    if (candForced && !bestForced) {
                        best = cand;
                        bestForced = true;
                        bestDist = columnDistanceSq(cand, anchorDim, anchorX, anchorZ);
                        if (anchorDim.length == 0 || bestDist == 0L) {
                            break;
                        }
                        continue;
                    }
                    if (anchorDim.length == 0) {
                        if (best == null) {
                            best = cand;
                        }
                        continue;
                    }
                    long d = columnDistanceSq(cand, anchorDim, anchorX, anchorZ);
                    if (best == null || d < bestDist) {
                        best = cand;
                        bestDist = d;
                        if (bestForced && bestDist == 0L) {
                            break;
                        }
                    }
                }
            }
            if (best == null) {
                break;
            }
            Long range = loadedColumns.get(best);
            if (range == null) {
                deferredColumns.remove(best);
                continue;
            }
            int dSecs = sectionCount(range);
            if (dSecs > maxMirrorSections
                || (long) pendingPriority.size() + pendingLoads.size() + dSecs > maxPendingSections) {
                break;
            }
            long projected = (long) emittedSections + inFlightNewSecs + dSecs;
            if (projected <= maxMirrorSections) {
                deferredColumns.remove(best);
                queueColumnSectionsLocked(best, range);
                inFlightNewSecs += dSecs;
                admittedSecs += dSecs;
            } else if (priorInFlight == 0L && (bestForced || (anchorDim.length > 0 && bestDist < Long.MAX_VALUE))) {
                long needLong = projected - maxMirrorSections;
                if (needLong > Integer.MAX_VALUE) {
                    break;
                }
                List<ColumnKey> victims = selectVictimsLocked(
                    (int) needLong, bestForced, bestDist, anchorDim, anchorX, anchorZ, forced
                );
                if (victims == null || (long) pendingUnloads.size() + victims.size() > maxPendingUnloads) {
                    break;
                }
                for (ColumnKey v : victims) {
                    Integer vSecs = emittedColumns.remove(v);
                    if (vSecs != null) {
                        emittedSections -= vSecs;
                        Long vRange = loadedColumns.get(v);
                        if (vRange != null) {
                            cancelPendingSectionsLocked(v, vRange);
                            deferredColumns.add(v);
                        }
                        pendingUnloads.add(v);
                        evictedColumns++;
                    }
                }
                deferredColumns.remove(best);
                queueColumnSectionsLocked(best, range);
                inFlightNewSecs += dSecs;
                admittedSecs += dSecs;
            } else {
                break;
            }
        }
    }

    private void requeueHeadLocked(SectionKey key, ColumnKey col, boolean playerEdit, int reason, long startEpoch) {
        if (this.epoch == startEpoch
            && (loadedColumns.containsKey(col) || transientColumns.containsKey(col))
            && !deferredColumns.contains(col)) {
            boolean wasQueued = pendingPriority.contains(key) || pendingLoads.contains(key);
            if (playerEdit) {
                pendingLoads.remove(key);
                pendingPriority.addFirst(key);
            } else if (!pendingPriority.contains(key)) {
                pendingLoads.addFirst(key);
            }
            if (!wasQueued) {
                incPendingColLocked(col);
            }
            mergeReasonLocked(key, playerEdit ? REASON_BLOCKS : reason, !wasQueued);
        }
    }

    private int allocGenerationLocked() {
        int g = this.nextGeneration;
        int next = g + 1;
        this.nextGeneration = next == 0 ? 1 : next;
        return g;
    }

    private void addPendingUnloadLocked(ColumnKey col) {
        if (pendingUnloads.contains(col)) {
            return;
        }
        if (pendingUnloads.size() >= maxPendingUnloads) {
            overflowedUnloads++;
            return;
        }
        pendingUnloads.add(col);
    }

    /**
     * Marks column {@code (dim, cx, cz)} loaded and queues every section in
     * {@code [minSy, maxSy]} for streaming. Any already-queued unload for the same column stays
     * ahead of the new sections so the mirror clears stale data before reloading.
     *
     * @return {@code true} if every section was queued (or already queued), {@code false} if the
     *     pending-section bound was reached for at least one section.
     */
    public synchronized boolean enqueueColumnLoad(int dim, int cx, int cz, int minSy, int maxSy) {
        if (maxSy < minSy) {
            return true;
        }
        ColumnKey col = new ColumnKey(dim, cx, cz);
        transientColumns.remove(col);
        long range = packRange(minSy, maxSy);
        int newSecs = sectionCount(range);
        Long prevRange = loadedColumns.put(col, range);
        loadedSections += newSecs - (prevRange != null ? sectionCount(prevRange) : 0);
        Integer prevEmitted = emittedColumns.get(col);
        if (prevEmitted != null && prevEmitted != newSecs) {
            emittedColumns.put(col, newSecs);
            emittedSections += newSecs - prevEmitted;
        }
        if (deferredColumns.contains(col)) {
            return true;
        }
        boolean allQueued = true;
        for (int sy = minSy; sy <= maxSy; sy++) {
            SectionKey key = new SectionKey(dim, cx, sy, cz);
            if (pendingPriority.contains(key) || pendingLoads.contains(key)) {
                sectionReasons.remove(key);
                continue;
            }
            if (pendingPriority.size() + pendingLoads.size() >= maxPendingSections) {
                overflowedSections++;
                allQueued = false;
                continue;
            }
            pendingLoads.add(key);
            sectionReasons.remove(key);
            incPendingColLocked(col);
        }
        if (!allQueued && !emittedColumns.containsKey(col)
            && newSecs <= maxPendingSections && newSecs <= maxMirrorSections) {
            // Keep overflowed new columns in the deferred set so they are re-queued once the burst
            // drains (for example when teleporting at RD 32 before the prior view finishes).
            deferredColumns.add(col);
        }
        return allQueued;
    }

    /**
     * Queues every section in {@code [minSy, maxSy]} of an already-loaded column as a biome-only
     * update ({@link #REASON_BIOME}). Sections belonging to unloaded columns are ignored.
     */
    public synchronized boolean enqueueColumnBiomes(int dim, int cx, int cz, int minSy, int maxSy) {
        if (maxSy < minSy) {
            return true;
        }
        ColumnKey col = new ColumnKey(dim, cx, cz);
        Long range = loadedColumns.get(col);
        if (range == null) {
            return false;
        }
        int lo = Math.max(minSy, unpackMinSy(range));
        int hi = Math.min(maxSy, unpackMaxSy(range));
        boolean allQueued = true;
        for (int sy = lo; sy <= hi; sy++) {
            if (!enqueueSection(dim, cx, sy, cz, false, REASON_BIOME)) {
                allQueued = false;
            }
        }
        return allQueued;
    }

    /**
     * Queues a single dirty section for a currently loaded column. Sections outside the column's
     * recorded {@code [minSy, maxSy]} range (such as light-engine padding sections) and sections
     * belonging to unloaded columns are ignored.
     *
     * <p>When {@code playerEdit} is {@code true}, the section is promoted to the priority queue so
     * block edits drain ahead of bulk initial loads.
     */
    public synchronized boolean enqueueSection(int dim, int sx, int sy, int sz, boolean playerEdit) {
        return enqueueSection(dim, sx, sy, sz, playerEdit, REASON_BLOCKS);
    }

    /**
     * Queues a single dirty section for a currently loaded column with an explicit {@code REASON_*}
     * bitmask ({@link #REASON_BLOCKS}, {@link #REASON_LIGHT}, {@link #REASON_BIOME}).
     */
    public synchronized boolean enqueueSection(int dim, int sx, int sy, int sz, boolean playerEdit, int reason) {
        ColumnKey col = new ColumnKey(dim, sx, sz);
        Long range = loadedColumns.get(col);
        if (range == null || sy < unpackMinSy(range) || sy > unpackMaxSy(range)) {
            return false;
        }
        if (deferredColumns.contains(col)) {
            return true;
        }
        int effReason = playerEdit ? REASON_BLOCKS : reason;
        SectionKey key = new SectionKey(dim, sx, sy, sz);
        if (playerEdit) {
            if (pendingPriority.contains(key)) {
                sectionReasons.remove(key);
                return true;
            }
            if (pendingLoads.remove(key)) {
                pendingPriority.add(key);
                sectionReasons.remove(key);
                return true;
            }
            if (pendingPriority.size() + pendingLoads.size() >= maxPendingSections) {
                overflowedSections++;
                return false;
            }
            pendingPriority.add(key);
            sectionReasons.remove(key);
            incPendingColLocked(col);
            return true;
        }
        if (pendingPriority.contains(key) || pendingLoads.contains(key)) {
            mergeReasonLocked(key, effReason, false);
            return true;
        }
        if (pendingPriority.size() + pendingLoads.size() >= maxPendingSections) {
            overflowedSections++;
            return false;
        }
        pendingLoads.add(key);
        mergeReasonLocked(key, effReason, true);
        incPendingColLocked(col);
        return true;
    }

    /**
     * Marks column {@code (dim, cx, cz)} unloaded, cancels any queued sections for it, and queues
     * an {@code OP_UNLOAD_COLUMN} record if at least one section of the column was already emitted.
     */
    public synchronized void enqueueColumnUnload(int dim, int cx, int cz) {
        enqueueColumnUnload(dim, cx, cz, false);
    }

    /**
     * Marks column {@code (dim, cx, cz)} unloaded. When {@code preserveTransient} is {@code true}
     * (used when {@code CAP_WORLD_READ} is active) and the column still has queued sections that
     * have not yet been drained, those queued sections stay scheduled (within
     * {@link #DEFAULT_MAX_TRANSIENT_COLUMNS} and {@code maxPendingUnloads}) and
     * {@code OP_UNLOAD_COLUMN} is emitted once the last queued section drains or is skipped.
     */
    public synchronized void enqueueColumnUnload(int dim, int cx, int cz, boolean preserveTransient) {
        ColumnKey col = new ColumnKey(dim, cx, cz);
        Long range = loadedColumns.remove(col);
        boolean wasDeferred = deferredColumns.remove(col);
        if (range != null) {
            loadedSections -= sectionCount(range);
            Integer pend = pendingPerColumn.get(col);
            if (preserveTransient
                && !wasDeferred
                && pend != null && pend > 0
                && !emittedColumns.containsKey(col)
                && transientColumns.size() < DEFAULT_MAX_TRANSIENT_COLUMNS
                && (long) pendingUnloads.size() + transientColumns.size() < maxPendingUnloads) {
                transientColumns.put(col, range);
                return;
            }
            cancelPendingSectionsLocked(col, range);
        }
        Long tr = transientColumns.remove(col);
        if (tr != null) {
            cancelPendingSectionsLocked(col, tr);
        }
        Integer prevEmitted = emittedColumns.remove(col);
        if (prevEmitted != null) {
            emittedSections -= prevEmitted;
            addPendingUnloadLocked(col);
        }
    }

    /** Returns {@code true} when column {@code (dim, cx, cz)} has at least one queued section. */
    public synchronized boolean hasPendingColumnSections(int dim, int cx, int cz) {
        Integer n = pendingPerColumn.get(new ColumnKey(dim, cx, cz));
        return n != null && n > 0;
    }

    /** Returns {@code true} when column {@code (dim, cx, cz)} is currently tracked as loaded. */
    public synchronized boolean isColumnLoaded(int dim, int cx, int cz) {
        return loadedColumns.containsKey(new ColumnKey(dim, cx, cz));
    }

    /**
     * Returns {@code true} when {@code (dim, sx, sy, sz)} is queued (priority or bulk load) or any
     * priority (block-edit) section is currently queued.
     */
    public synchronized boolean hasPendingSectionOrPriority(int dim, int sx, int sy, int sz) {
        return !pendingPriority.isEmpty() || pendingLoads.contains(new SectionKey(dim, sx, sy, sz));
    }

    /**
     * Synchronously flushes any still-queued sections of an unloading column directly into
     * {@code ring} while the caller still holds the live chunk object, then writes (or queues)
     * {@code OP_UNLOAD_COLUMN}. Bounded to {@link #DEFAULT_MAX_TRANSIENT_COLUMNS} flushes per
     * {@link #drain} cycle and {@code maxPendingUnloads}; stops cleanly on ring-full without
     * leaving an un-unloaded ghost column in the native mirror.
     *
     * @return {@code true} if the column's pending sections were flushed before unloading.
     */
    public boolean flushAndUnloadColumn(
        OffHeapRegion ring,
        int dim,
        int cx,
        int cz,
        int minSy,
        int maxSy,
        FlaggedSectionWriter writer
    ) {
        Objects.requireNonNull(ring, "ring");
        Objects.requireNonNull(writer, "writer");
        ColumnKey col = new ColumnKey(dim, cx, cz);
        synchronized (drainLock) {
            boolean needUnloadDrain;
            boolean shouldFlush;
            synchronized (this) {
                Long range = loadedColumns.get(col);
                Integer pend = pendingPerColumn.get(col);
                shouldFlush = range != null
                    && !deferredColumns.contains(col)
                    && pend != null && pend > 0
                    && maxSy >= minSy
                    && transientFlushedThisCycle < DEFAULT_MAX_TRANSIENT_COLUMNS
                    && pendingUnloads.size() < maxPendingUnloads
                    && (emittedColumns.containsKey(col)
                        || (long) emittedSections + sectionCount(range) <= maxMirrorSections);
                needUnloadDrain = shouldFlush && pendingUnloads.contains(col);
            }
            if (!shouldFlush) {
                enqueueColumnUnload(dim, cx, cz, false);
                return false;
            }
            if (needUnloadDrain) {
                drainUnloadsLocked(ring, DEFAULT_MAX_UNLOADS_PER_DRAIN);
                synchronized (this) {
                    if (pendingUnloads.contains(col)) {
                        enqueueColumnUnload(dim, cx, cz, false);
                        return false;
                    }
                }
            }
            int[] toWrite;
            int[] reasons;
            boolean[] edits;
            int count = 0;
            long startEpoch;
            synchronized (this) {
                Long range = loadedColumns.get(col);
                if (range == null || deferredColumns.contains(col)) {
                    enqueueColumnUnload(dim, cx, cz, false);
                    return false;
                }
                int lo = Math.max(minSy, unpackMinSy(range));
                int hi = Math.min(maxSy, unpackMaxSy(range));
                int span = hi >= lo ? (hi - lo + 1) : 0;
                toWrite = new int[span];
                reasons = new int[span];
                edits = new boolean[span];
                for (int sy = lo; sy <= hi; sy++) {
                    SectionKey key = new SectionKey(dim, cx, sy, cz);
                    boolean isPri = pendingPriority.contains(key);
                    if (isPri || pendingLoads.contains(key)) {
                        toWrite[count] = sy;
                        Integer r = sectionReasons.get(key);
                        reasons[count] = isPri ? REASON_BLOCKS : (r != null ? r : REASON_BLOCKS);
                        edits[count] = isPri;
                        count++;
                    }
                }
                if (count == 0) {
                    enqueueColumnUnload(dim, cx, cz, false);
                    return false;
                }
                transientFlushedThisCycle++;
                startEpoch = this.epoch;
            }
            boolean anyWritten = false;
            boolean allDone = true;
            for (int i = 0; i < count; i++) {
                int gen;
                synchronized (this) {
                    if (this.epoch != startEpoch) {
                        return false;
                    }
                    gen = allocGenerationLocked();
                }
                int extra = reasonToExtraFlags(reasons[i], i == count - 1);
                WriteOutcome outcome = writer.write(ring, dim, cx, toWrite[i], cz, gen, edits[i], extra);
                if (outcome == WriteOutcome.RING_FULL) {
                    allDone = false;
                    break;
                }
                if (outcome == WriteOutcome.WRITTEN) {
                    anyWritten = true;
                }
            }
            boolean needUnload;
            int unloadGen = 0;
            synchronized (this) {
                if (this.epoch != startEpoch) {
                    return false;
                }
                Long range = loadedColumns.remove(col);
                deferredColumns.remove(col);
                transientColumns.remove(col);
                if (range != null) {
                    loadedSections -= sectionCount(range);
                    cancelPendingSectionsLocked(col, range);
                }
                Integer prevEmitted = emittedColumns.remove(col);
                if (prevEmitted != null) {
                    emittedSections -= prevEmitted;
                }
                needUnload = anyWritten || prevEmitted != null;
                if (needUnload) {
                    unloadGen = allocGenerationLocked();
                }
            }
            if (needUnload) {
                if (!allDone || !ChunkIngestBridge.writeUnloadColumnIfFits(ring, dim, cx, cz, unloadGen)) {
                    synchronized (this) {
                        if (this.epoch == startEpoch) {
                            addPendingUnloadLocked(col);
                        }
                    }
                }
            }
            return allDone && anyWritten;
        }
    }

    /**
     * Unloads every tracked column in {@code dim} for which {@code predicate.isLoaded(cx, cz)}
     * returns {@code false}. Used when the client shrinks its view radius without firing per-chunk
     * unload callbacks.
     */
    public int pruneColumns(int dim, ColumnPredicate predicate) {
        Objects.requireNonNull(predicate, "predicate");
        List<ColumnKey> candidates = new ArrayList<>();
        synchronized (this) {
            for (ColumnKey col : loadedColumns.keySet()) {
                if (col.dim() == dim) {
                    candidates.add(col);
                }
            }
        }
        int pruned = 0;
        for (ColumnKey col : candidates) {
            if (!predicate.isLoaded(col.cx(), col.cz())) {
                enqueueColumnUnload(col.dim(), col.cx(), col.cz());
                pruned++;
            }
        }
        return pruned;
    }

    /**
     * Drops all pending section loads and queues {@code OP_UNLOAD_COLUMN} for every column that
     * has been emitted to the ring, preserving any already-queued unloads.
     */
    public synchronized void unloadAllTracked() {
        epoch++;
        loadedColumns.clear();
        deferredColumns.clear();
        loadedSections = 0L;
        pendingPriority.clear();
        pendingLoads.clear();
        sectionReasons.clear();
        pendingPerColumn.clear();
        transientColumns.clear();
        transientFlushedThisCycle = 0;
        for (ColumnKey col : emittedColumns.keySet()) {
            addPendingUnloadLocked(col);
        }
        emittedColumns.clear();
        emittedSections = 0;
    }

    /**
     * Clears all tracked columns, pending unloads, and pending sections without queueing unload
     * records. Use only when the native mirror is being reset directly (for example before a new
     * server {@code loadLevel} followed by {@code HOOK_WORLD_LOAD}).
     */
    public synchronized void reset() {
        epoch++;
        loadedColumns.clear();
        emittedColumns.clear();
        deferredColumns.clear();
        pendingUnloads.clear();
        pendingPriority.clear();
        pendingLoads.clear();
        sectionReasons.clear();
        pendingPerColumn.clear();
        transientColumns.clear();
        transientFlushedThisCycle = 0;
        loadedSections = 0L;
        emittedSections = 0;
        evictedColumns = 0L;
        deferredEvents = 0L;
    }

    /**
     * Synchronously writes every section of column {@code (dim, cx, cz)} in {@code [minSy, maxSy]}
     * directly into {@code ring} under {@code drainLock}, draining pending column unloads first so
     * a stale {@code OP_UNLOAD_COLUMN} for the same column cannot overtake the new sections.
     *
     * <p>Sections written or skipped here are removed from the pending load and priority queues so
     * the next {@link #drain} does not re-encode them. If {@code ring} lacks space for a pending
     * unload of this column or for any section in {@code [minSy, maxSy]}, writing stops immediately
     * and returns {@code false} so the caller can defer dispatch until the ring has room.
     *
     * @return {@code true} if every section in {@code [minSy, maxSy]} was written or skipped,
     *     {@code false} if the ring was full.
     */
    public boolean writeColumnNow(
        OffHeapRegion ring,
        int dim,
        int cx,
        int cz,
        int minSy,
        int maxSy,
        SectionWriter writer
    ) {
        Objects.requireNonNull(writer, "writer");
        return writeColumnNowFlagged(
            ring, dim, cx, cz, minSy, maxSy,
            (r, d, sx, sy, sz, gen, pe, extra) -> writer.write(r, d, sx, sy, sz, gen, pe)
        );
    }

    /**
     * Same as {@link #writeColumnNow}, passing {@link ChunkIngestBridge#FLAG_COLUMN_END} on
     * {@code sy == maxSy} to {@code writer}.
     */
    public boolean writeColumnNowFlagged(
        OffHeapRegion ring,
        int dim,
        int cx,
        int cz,
        int minSy,
        int maxSy,
        FlaggedSectionWriter writer
    ) {
        Objects.requireNonNull(ring, "ring");
        Objects.requireNonNull(writer, "writer");
        if (maxSy < minSy) {
            return true;
        }
        ColumnKey col = new ColumnKey(dim, cx, cz);
        long range = packRange(minSy, maxSy);
        int colSecs = sectionCount(range);
        synchronized (drainLock) {
            boolean needUnloadDrain;
            synchronized (this) {
                needUnloadDrain = pendingUnloads.contains(col);
            }
            if (needUnloadDrain) {
                drainUnloadsLocked(ring, DEFAULT_MAX_UNLOADS_PER_DRAIN);
                synchronized (this) {
                    if (pendingUnloads.contains(col)) {
                        return false;
                    }
                }
            }
            synchronized (this) {
                Long prevRange = loadedColumns.putIfAbsent(col, range);
                if (prevRange == null) {
                    loadedSections += colSecs;
                }
            }
            for (int sy = minSy; sy <= maxSy; sy++) {
                int gen;
                long startEpoch;
                synchronized (this) {
                    gen = allocGenerationLocked();
                    startEpoch = this.epoch;
                }
                int extra = sy == maxSy ? ChunkIngestBridge.FLAG_COLUMN_END : 0;
                WriteOutcome outcome = writer.write(ring, dim, cx, sy, cz, gen, false, extra);
                synchronized (this) {
                    if (outcome == WriteOutcome.RING_FULL) {
                        return false;
                    }
                    if (this.epoch == startEpoch) {
                        SectionKey key = new SectionKey(dim, cx, sy, cz);
                        boolean removed = pendingPriority.remove(key);
                        removed |= pendingLoads.remove(key);
                        if (removed) {
                            sectionReasons.remove(key);
                            decPendingColLocked(col);
                        }
                    }
                    if (outcome == WriteOutcome.WRITTEN) {
                        Long curRange = this.epoch == startEpoch ? loadedColumns.get(col) : null;
                        if (curRange != null) {
                            int curSecs = sectionCount(curRange);
                            Integer prev = emittedColumns.put(col, curSecs);
                            emittedSections += prev == null ? curSecs : (curSecs - prev);
                            deferredColumns.remove(col);
                        } else {
                            addPendingUnloadLocked(col);
                        }
                    }
                }
            }
            return true;
        }
    }

    /**
     * Synchronously writes {@code (dim, sx, sy, sz)} (when queued in the priority or bulk-load
     * queue) and up to {@code maxExtraPriority} additional queued priority (block-edit) sections
     * directly into {@code ring} under {@code drainLock}.
     *
     * <p>Pending column unloads drain first so a stale {@code OP_UNLOAD_COLUMN} cannot overtake a
     * freshly written section. The target section runs first, followed by any queued face-adjacent
     * priority sections (covering companion halves and neighbor updates across section boundaries),
     * then remaining priority sections in FIFO order, so a large same-tick edit burst cannot starve
     * the active block event.
     *
     * <p>Deferred columns, transient unloading columns, and un-emitted columns that would exceed
     * {@link #maxMirrorSections()} are left queued without premature deferral so the next tick's
     * {@link #drainFlagged} can apply anchor-based eviction. On {@link WriteOutcome#RING_FULL}, the
     * unwritten section is returned to the head of its queue and flushing stops immediately.
     *
     * @return number of section records written into {@code ring}.
     */
    public int flushSectionAndPriorityNow(
        OffHeapRegion ring,
        int dim,
        int sx,
        int sy,
        int sz,
        int maxExtraPriority,
        FlaggedSectionWriter writer
    ) {
        Objects.requireNonNull(ring, "ring");
        Objects.requireNonNull(writer, "writer");
        int extraCap = Math.max(0, maxExtraPriority);
        synchronized (drainLock) {
            boolean needUnloadDrain;
            synchronized (this) {
                needUnloadDrain = !pendingUnloads.isEmpty();
            }
            if (needUnloadDrain) {
                drainUnloadsLocked(ring, DEFAULT_MAX_UNLOADS_PER_DRAIN);
            }
            int written = 0;
            WriteOutcome targetOut = writeQueuedSectionUnderDrainLock(
                ring, new SectionKey(dim, sx, sy, sz), true, writer
            );
            if (targetOut == WriteOutcome.RING_FULL) {
                return 0;
            }
            if (targetOut == WriteOutcome.WRITTEN) {
                written++;
            }
            if (extraCap == 0) {
                return written;
            }
            int extraWritten = 0;
            for (int i = 0; i < ADJ_DX.length && extraWritten < extraCap; i++) {
                int dx = ADJ_DX[i];
                int dy = ADJ_DY[i];
                int dz = ADJ_DZ[i];
                if ((dx < 0 && sx == Integer.MIN_VALUE) || (dx > 0 && sx == Integer.MAX_VALUE)
                    || (dy < 0 && sy == Integer.MIN_VALUE) || (dy > 0 && sy == Integer.MAX_VALUE)
                    || (dz < 0 && sz == Integer.MIN_VALUE) || (dz > 0 && sz == Integer.MAX_VALUE)) {
                    continue;
                }
                WriteOutcome adjOut = writeQueuedSectionUnderDrainLock(
                    ring, new SectionKey(dim, sx + dx, sy + dy, sz + dz), false, writer
                );
                if (adjOut == WriteOutcome.RING_FULL) {
                    return written;
                }
                if (adjOut == WriteOutcome.WRITTEN) {
                    written++;
                    extraWritten++;
                }
            }
            while (extraWritten < extraCap) {
                SectionKey next = pickEligiblePriorityKey(extraCap);
                if (next == null) {
                    break;
                }
                WriteOutcome out = writeQueuedSectionUnderDrainLock(ring, next, false, writer);
                if (out == WriteOutcome.RING_FULL) {
                    break;
                }
                if (out == WriteOutcome.WRITTEN) {
                    written++;
                    extraWritten++;
                }
            }
            return written;
        }
    }

    private boolean isEligibleForImmediateFlushLocked(ColumnKey col) {
        if (pendingUnloads.contains(col) || deferredColumns.contains(col)) {
            return false;
        }
        Long range = loadedColumns.get(col);
        if (range == null) {
            return false;
        }
        return emittedColumns.containsKey(col)
            || (long) emittedSections + sectionCount(range) <= maxMirrorSections;
    }

    private synchronized SectionKey pickEligiblePriorityKey(int scanLimit) {
        if (!pendingUnloads.isEmpty() || pendingPriority.isEmpty()) {
            return null;
        }
        int scanned = 0;
        for (SectionKey cand : pendingPriority) {
            if (isEligibleForImmediateFlushLocked(new ColumnKey(cand.dim(), cand.sx(), cand.sz()))) {
                return cand;
            }
            if (++scanned >= scanLimit) {
                break;
            }
        }
        return null;
    }

    private WriteOutcome writeQueuedSectionUnderDrainLock(
        OffHeapRegion ring,
        SectionKey key,
        boolean allowBulkLoad,
        FlaggedSectionWriter writer
    ) {
        ColumnKey col = new ColumnKey(key.dim(), key.sx(), key.sz());
        boolean playerEdit;
        int reason;
        int extraFlags;
        int gen;
        long startEpoch;
        synchronized (this) {
            boolean isPri = pendingPriority.contains(key);
            boolean isLoad = !isPri && allowBulkLoad && pendingLoads.contains(key);
            if ((!isPri && !isLoad) || !isEligibleForImmediateFlushLocked(col)) {
                return WriteOutcome.SKIP;
            }
            if (isPri) {
                pendingPriority.remove(key);
            } else {
                pendingLoads.remove(key);
            }
            playerEdit = isPri;
            Integer rObj = sectionReasons.remove(key);
            reason = playerEdit ? REASON_BLOCKS : (rObj != null ? rObj : REASON_BLOCKS);
            int remInCol = decPendingColLocked(col);
            extraFlags = reasonToExtraFlags(reason, remInCol == 0);
            gen = allocGenerationLocked();
            startEpoch = this.epoch;
        }
        WriteOutcome outcome = writer.write(
            ring, key.dim(), key.sx(), key.sy(), key.sz(), gen, playerEdit, extraFlags
        );
        synchronized (this) {
            if (outcome == WriteOutcome.WRITTEN) {
                Long curRange = this.epoch == startEpoch ? loadedColumns.get(col) : null;
                if (curRange != null) {
                    int curSecs = sectionCount(curRange);
                    Integer prev = emittedColumns.put(col, curSecs);
                    emittedSections += prev == null ? curSecs : (curSecs - prev);
                    deferredColumns.remove(col);
                } else {
                    addPendingUnloadLocked(col);
                }
            } else if (outcome == WriteOutcome.RING_FULL) {
                requeueHeadLocked(key, col, playerEdit, reason, startEpoch);
            }
        }
        return outcome;
    }

    /** Drains up to {@code maxUnloads} pending {@code OP_UNLOAD_COLUMN} records into {@code ring}. */
    public int drainUnloadsOnly(OffHeapRegion ring, int maxUnloads) {
        Objects.requireNonNull(ring, "ring");
        if (maxUnloads <= 0) {
            return 0;
        }
        synchronized (drainLock) {
            return drainUnloadsLocked(ring, maxUnloads);
        }
    }

    /**
     * Drains pending column unloads first, then priority (block-edit) sections, then bulk load
     * sections into {@code ring}. Stops immediately on ring-full without dropping the entry.
     *
     * @return total number of records (unloads + sections) written into {@code ring}.
     */
    public int drain(OffHeapRegion ring, int maxUnloads, int maxSections, SectionWriter writer) {
        return drain(ring, maxUnloads, maxSections, List.of(), writer);
    }

    /**
     * Drains pending column unloads first, then priority (block-edit) sections, then bulk load
     * sections into {@code ring}, keeping emitted columns within the configured mirror section
     * budget.
     *
     * <p>When emitting a new column would exceed the budget, columns farthest from {@code anchors}
     * (preferring dimensions with no anchor) are unloaded ahead of the new section and moved to the
     * deferred set. Columns that are not strictly closer than the emitted set are deferred without
     * evicting. Deferred columns are automatically re-queued when room opens or an anchor moves
     * closer, even if no block inside them changed.
     *
     * @return total number of records (unloads + sections) written into {@code ring}.
     */
    public int drain(
        OffHeapRegion ring,
        int maxUnloads,
        int maxSections,
        List<Anchor> anchors,
        SectionWriter writer
    ) {
        return drain(ring, maxUnloads, maxSections, anchors, null, writer);
    }

    public int drain(
        OffHeapRegion ring,
        int maxUnloads,
        int maxSections,
        List<Anchor> anchors,
        ForcedColumnPredicate forced,
        SectionWriter writer
    ) {
        Objects.requireNonNull(writer, "writer");
        return drainFlagged(
            ring, maxUnloads, maxSections, anchors, forced,
            (r, d, sx, sy, sz, gen, pe, extra) -> writer.write(r, d, sx, sy, sz, gen, pe)
        );
    }

    /**
     * Same as {@link #drain(OffHeapRegion, int, int, List, SectionWriter)}, supplying per-section
     * {@link ChunkIngestBridge#FLAG_META_MASK} bits ({@code REASON_LIGHT_ONLY},
     * {@code REASON_BIOME_ONLY}, {@code COLUMN_END}) to {@code writer}.
     */
    public int drainFlagged(
        OffHeapRegion ring,
        int maxUnloads,
        int maxSections,
        List<Anchor> anchors,
        FlaggedSectionWriter writer
    ) {
        return drainFlagged(ring, maxUnloads, maxSections, anchors, null, writer);
    }

    public int drainFlagged(
        OffHeapRegion ring,
        int maxUnloads,
        int maxSections,
        List<Anchor> anchors,
        ForcedColumnPredicate forced,
        FlaggedSectionWriter writer
    ) {
        Objects.requireNonNull(ring, "ring");
        Objects.requireNonNull(anchors, "anchors");
        Objects.requireNonNull(writer, "writer");
        int anchorCount = anchors.size();
        int[] anchorDim = anchorCount == 0 ? EMPTY_INTS : new int[anchorCount];
        int[] anchorX = anchorCount == 0 ? EMPTY_INTS : new int[anchorCount];
        int[] anchorZ = anchorCount == 0 ? EMPTY_INTS : new int[anchorCount];
        for (int i = 0; i < anchorCount; i++) {
            Anchor a = anchors.get(i);
            anchorDim[i] = a.dim();
            anchorX[i] = a.cx();
            anchorZ[i] = a.cz();
        }
        synchronized (drainLock) {
            synchronized (this) {
                transientFlushedThisCycle = 0;
            }
            if (maxSections > 0) {
                synchronized (this) {
                    if (!deferredColumns.isEmpty()) {
                        reconcileDeferredLocked(anchorDim, anchorX, anchorZ, forced, maxSections);
                    }
                }
            }
            int written = 0;
            if (maxUnloads > 0) {
                written += drainUnloadsLocked(ring, maxUnloads);
            }
            synchronized (this) {
                if (!pendingUnloads.isEmpty()) {
                    return written;
                }
            }
            int sectionsWritten = 0;
            boolean hasRejectedNonForced = false;
            long rejectedNonForcedDist = Long.MAX_VALUE;
            int rejectedNonForcedSecs = 0;
            boolean hasRejectedForced = false;
            long rejectedForcedDist = Long.MAX_VALUE;
            int rejectedForcedSecs = 0;
            while (sectionsWritten < maxSections) {
                SectionKey key;
                ColumnKey col;
                boolean playerEdit;
                int reason;
                int extraFlags;
                boolean isTransient;
                int gen;
                long startEpoch;
                List<ColumnKey> victims = null;
                int[] victimGens = null;
                synchronized (this) {
                    if (!pendingUnloads.isEmpty()) {
                        break;
                    }
                    if (!pendingPriority.isEmpty()) {
                        key = pendingPriority.removeFirst();
                        playerEdit = true;
                    } else if (!pendingLoads.isEmpty()) {
                        key = pendingLoads.removeFirst();
                        playerEdit = false;
                    } else {
                        break;
                    }
                    col = new ColumnKey(key.dim(), key.sx(), key.sz());
                    Integer rObj = sectionReasons.remove(key);
                    reason = playerEdit ? REASON_BLOCKS : (rObj != null ? rObj : REASON_BLOCKS);
                    int remInCol = decPendingColLocked(col);
                    extraFlags = reasonToExtraFlags(reason, remInCol == 0);
                    Long range = loadedColumns.get(col);
                    isTransient = false;
                    if (range == null) {
                        range = transientColumns.get(col);
                        isTransient = range != null;
                    }
                    if (range == null || deferredColumns.contains(col)) {
                        continue;
                    }
                    int colSecs = sectionCount(range);
                    if (!emittedColumns.containsKey(col) && (long) emittedSections + colSecs > maxMirrorSections) {
                        if (isTransient) {
                            transientColumns.remove(col);
                            cancelPendingSectionsLocked(col, range);
                            continue;
                        }
                        boolean colForced = isForcedColumn(forced, col);
                        if (colSecs > maxMirrorSections || (!colForced && anchorDim.length == 0)) {
                            deferColumnLocked(col, range);
                            continue;
                        }
                        long incDist = columnDistanceSq(col, anchorDim, anchorX, anchorZ);
                        if ((!colForced && incDist == Long.MAX_VALUE)
                            || (!colForced && hasRejectedNonForced && incDist >= rejectedNonForcedDist && colSecs >= rejectedNonForcedSecs)
                            || (colForced && hasRejectedForced && incDist >= rejectedForcedDist && colSecs >= rejectedForcedSecs)) {
                            deferColumnLocked(col, range);
                            continue;
                        }
                        int need = (int) ((long) emittedSections + colSecs - maxMirrorSections);
                        victims = selectVictimsLocked(need, colForced, incDist, anchorDim, anchorX, anchorZ, forced);
                        if (victims == null) {
                            if (colForced) {
                                if (!hasRejectedForced || incDist < rejectedForcedDist || colSecs < rejectedForcedSecs) {
                                    hasRejectedForced = true;
                                    rejectedForcedDist = incDist;
                                    rejectedForcedSecs = colSecs;
                                }
                            } else {
                                if (!hasRejectedNonForced || incDist < rejectedNonForcedDist || colSecs < rejectedNonForcedSecs) {
                                    hasRejectedNonForced = true;
                                    rejectedNonForcedDist = incDist;
                                    rejectedNonForcedSecs = colSecs;
                                }
                            }
                            deferColumnLocked(col, range);
                            continue;
                        }
                        hasRejectedNonForced = false;
                        hasRejectedForced = false;
                        victimGens = new int[victims.size()];
                        for (int i = 0; i < victims.size(); i++) {
                            victimGens[i] = allocGenerationLocked();
                        }
                    }
                    gen = allocGenerationLocked();
                    startEpoch = this.epoch;
                }

                if (victims != null) {
                    boolean ringFull = false;
                    for (int i = 0; i < victims.size(); i++) {
                        ColumnKey v = victims.get(i);
                        if (!ChunkIngestBridge.writeUnloadColumnIfFits(ring, v.dim(), v.cx(), v.cz(), victimGens[i])) {
                            ringFull = true;
                            break;
                        }
                        written++;
                        synchronized (this) {
                            if (this.epoch == startEpoch) {
                                Integer vSecs = emittedColumns.remove(v);
                                if (vSecs != null) {
                                    emittedSections -= vSecs;
                                    Long vRange = loadedColumns.get(v);
                                    if (vRange != null) {
                                        cancelPendingSectionsLocked(v, vRange);
                                        deferredColumns.add(v);
                                    }
                                    evictedColumns++;
                                }
                            }
                        }
                    }
                    if (ringFull) {
                        synchronized (this) {
                            requeueHeadLocked(key, col, playerEdit, reason, startEpoch);
                        }
                        break;
                    }
                }

                WriteOutcome outcome = writer.write(ring, key.dim(), key.sx(), key.sy(), key.sz(), gen, playerEdit, extraFlags);
                boolean emitTransientUnload = false;
                int transientUnloadGen = 0;
                synchronized (this) {
                    if (outcome == WriteOutcome.WRITTEN) {
                        Long curRange = this.epoch == startEpoch ? loadedColumns.get(col) : null;
                        Long trRange = (curRange == null && this.epoch == startEpoch) ? transientColumns.get(col) : null;
                        if (curRange != null) {
                            int curSecs = sectionCount(curRange);
                            Integer prev = emittedColumns.put(col, curSecs);
                            emittedSections += prev == null ? curSecs : (curSecs - prev);
                            deferredColumns.remove(col);
                        } else if (trRange != null) {
                            int curSecs = sectionCount(trRange);
                            Integer prev = emittedColumns.put(col, curSecs);
                            emittedSections += prev == null ? curSecs : (curSecs - prev);
                            if (!pendingPerColumn.containsKey(col)) {
                                transientColumns.remove(col);
                                Integer removedEm = emittedColumns.remove(col);
                                if (removedEm != null) {
                                    emittedSections -= removedEm;
                                }
                                emitTransientUnload = true;
                                transientUnloadGen = allocGenerationLocked();
                            }
                        } else {
                            // Column was unloaded or cleared while this section was being written.
                            addPendingUnloadLocked(col);
                        }
                        sectionsWritten++;
                        written++;
                    } else if (outcome == WriteOutcome.RING_FULL) {
                        requeueHeadLocked(key, col, playerEdit, reason, startEpoch);
                        break;
                    } else if (this.epoch == startEpoch
                        && transientColumns.containsKey(col)
                        && !pendingPerColumn.containsKey(col)) {
                        transientColumns.remove(col);
                        Integer removedEm = emittedColumns.remove(col);
                        if (removedEm != null) {
                            emittedSections -= removedEm;
                            emitTransientUnload = true;
                            transientUnloadGen = allocGenerationLocked();
                        }
                    }
                }
                if (emitTransientUnload) {
                    if (ChunkIngestBridge.writeUnloadColumnIfFits(ring, col.dim(), col.cx(), col.cz(), transientUnloadGen)) {
                        written++;
                    } else {
                        synchronized (this) {
                            if (this.epoch == startEpoch) {
                                addPendingUnloadLocked(col);
                            }
                        }
                        break;
                    }
                }
            }
            return written;
        }
    }

    private int drainUnloadsLocked(OffHeapRegion ring, int maxUnloads) {
        int written = 0;
        while (written < maxUnloads) {
            ColumnKey col;
            int gen;
            synchronized (this) {
                if (pendingUnloads.isEmpty()) {
                    break;
                }
                col = pendingUnloads.getFirst();
                gen = allocGenerationLocked();
            }
            if (!ChunkIngestBridge.writeUnloadColumnIfFits(ring, col.dim(), col.cx(), col.cz(), gen)) {
                break;
            }
            synchronized (this) {
                pendingUnloads.remove(col);
            }
            written++;
        }
        return written;
    }

    /** Returns the number of queued section coordinates (priority + bulk). */
    public synchronized int pendingSectionCount() {
        return pendingPriority.size() + pendingLoads.size();
    }

    /** Returns the number of queued column-unload coordinates. */
    public synchronized int pendingUnloadCount() {
        return pendingUnloads.size();
    }

    /** Returns the number of currently loaded columns tracked by this queue. */
    public synchronized int loadedColumnCount() {
        return loadedColumns.size();
    }

    /** Returns the number of columns with at least one emitted, not-yet-unloaded section. */
    public synchronized int emittedColumnCount() {
        return emittedColumns.size();
    }

    /** Returns the cumulative count of section enqueues rejected because the queue was full. */
    public synchronized long overflowedSections() {
        return overflowedSections;
    }

    /** Returns the cumulative count of unload enqueues rejected because the queue was full. */
    public synchronized long overflowedUnloads() {
        return overflowedUnloads;
    }

    /** Returns the configured resident mirror section budget. */
    public int maxMirrorSections() {
        return maxMirrorSections;
    }

    /**
     * Updates the resident mirror section budget without dropping already-emitted columns.
     *
     * <p>Raising the budget lets subsequent drains re-admit deferred columns; lowering it stops
     * admitting new columns until unloads or evictions bring resident sections within budget.
     */
    public synchronized void setMaxMirrorSections(int maxMirrorSections) {
        if (maxMirrorSections <= 0) {
            throw new IllegalArgumentException("maxMirrorSections must be > 0: " + maxMirrorSections);
        }
        this.maxMirrorSections = maxMirrorSections;
    }

    /** Returns the total section count reserved by currently emitted columns. */
    public synchronized int emittedSectionCount() {
        return emittedSections;
    }

    /** Returns the number of loaded columns currently deferred because the mirror budget was full. */
    public synchronized int deferredColumnCount() {
        return deferredColumns.size();
    }

    /** Returns the cumulative count of columns evicted to stay within the mirror section budget. */
    public synchronized long evictedColumns() {
        return evictedColumns;
    }

    /** Returns the cumulative count of incoming columns deferred because the mirror budget was full. */
    public synchronized long deferredEvents() {
        return deferredEvents;
    }

    /**
     * Returns {@code true} when the next {@link #drain} may need active player {@link Anchor}s to
     * evict, defer, or re-admit columns against the mirror section budget.
     */
    public synchronized boolean needsAnchors() {
        return !deferredColumns.isEmpty() || loadedSections > maxMirrorSections;
    }

    /** Returns the number of same-tick load+unload columns currently preserved awaiting drain. */
    public synchronized int transientColumnCount() {
        return transientColumns.size();
    }

    /** Returns {@code true} when there are no pending unloads and no pending sections. */
    public synchronized boolean isIdle() {
        return pendingUnloads.isEmpty() && pendingPriority.isEmpty() && pendingLoads.isEmpty();
    }
}
