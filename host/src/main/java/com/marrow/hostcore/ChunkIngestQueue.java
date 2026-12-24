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

    /**
     * Default resident section budget matching native {@code world_mirror.MAX_SECTIONS}. Columns
     * beyond this budget are evicted farthest-from-player and kept in a deferred set so they are
     * re-sent automatically when room opens or a player returns.
     */
    public static final int DEFAULT_MAX_MIRROR_SECTIONS = 131_072;

    /** Default maximum section records encoded and pushed per tick drain. */
    public static final int DEFAULT_MAX_SECTIONS_PER_DRAIN = 512;

    /** Default maximum 32-byte column-unload records pushed per tick drain. */
    public static final int DEFAULT_MAX_UNLOADS_PER_DRAIN = 4_096;

    private static final long MAX_SAFE_CHUNK_DELTA = 2_000_000_000L;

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

    /** Predicate checking whether column {@code (cx, cz)} is still loaded in a dimension. */
    @FunctionalInterface
    public interface ColumnPredicate {
        boolean isLoaded(int cx, int cz);
    }

    private final int maxPendingSections;
    private final int maxPendingUnloads;
    private final int maxMirrorSections;
    private final Object drainLock = new Object();

    // Guarded by `this`.
    private final HashMap<ColumnKey, Long> loadedColumns = new HashMap<>();
    private final HashMap<ColumnKey, Integer> emittedColumns = new HashMap<>();
    private final LinkedHashSet<ColumnKey> deferredColumns = new LinkedHashSet<>();
    private final LinkedHashSet<ColumnKey> pendingUnloads = new LinkedHashSet<>();
    private final LinkedHashSet<SectionKey> pendingPriority = new LinkedHashSet<>();
    private final LinkedHashSet<SectionKey> pendingLoads = new LinkedHashSet<>();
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

    private static long columnDistanceSq(ColumnKey col, List<Anchor> anchors) {
        long best = Long.MAX_VALUE;
        for (int i = 0, n = anchors.size(); i < n; i++) {
            Anchor a = anchors.get(i);
            if (a.dim() != col.dim()) {
                continue;
            }
            long dx = (long) col.cx() - a.cx();
            long dz = (long) col.cz() - a.cz();
            long adx = dx < 0L ? -dx : dx;
            long adz = dz < 0L ? -dz : dz;
            long d = (adx > MAX_SAFE_CHUNK_DELTA || adz > MAX_SAFE_CHUNK_DELTA)
                ? (Long.MAX_VALUE - 1L)
                : (adx * adx + adz * adz);
            if (d < best) {
                best = d;
            }
        }
        return best;
    }

    private void cancelPendingSectionsLocked(ColumnKey col, long range) {
        int minSy = unpackMinSy(range);
        int maxSy = unpackMaxSy(range);
        for (int sy = minSy; sy <= maxSy; sy++) {
            SectionKey key = new SectionKey(col.dim(), col.cx(), sy, col.cz());
            pendingPriority.remove(key);
            pendingLoads.remove(key);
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
            if (!pendingPriority.contains(key)) {
                pendingLoads.add(key);
            }
        }
    }

    private List<ColumnKey> selectVictimsLocked(int neededSecs, long incomingDist, List<Anchor> anchors) {
        if (anchors.isEmpty() || incomingDist == Long.MAX_VALUE || emittedColumns.isEmpty()) {
            return null;
        }
        List<ColumnKey> victims = new ArrayList<>(2);
        long freed = 0L;
        while (freed < neededSecs) {
            ColumnKey best = null;
            long bestDist = incomingDist;
            for (ColumnKey cand : emittedColumns.keySet()) {
                if (victims.contains(cand)) {
                    continue;
                }
                long d = columnDistanceSq(cand, anchors);
                if (d > bestDist) {
                    bestDist = d;
                    best = cand;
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

    private void reconcileDeferredLocked(List<Anchor> anchors, int maxSections) {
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
            long bestDist = Long.MAX_VALUE;
            if (anchors.isEmpty()) {
                best = deferredColumns.getFirst();
            } else {
                for (ColumnKey cand : deferredColumns) {
                    long d = columnDistanceSq(cand, anchors);
                    if (best == null || d < bestDist) {
                        best = cand;
                        bestDist = d;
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
            } else if (priorInFlight == 0L && !anchors.isEmpty() && bestDist < Long.MAX_VALUE) {
                long needLong = projected - maxMirrorSections;
                if (needLong > Integer.MAX_VALUE) {
                    break;
                }
                List<ColumnKey> victims = selectVictimsLocked((int) needLong, bestDist, anchors);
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

    private void requeueHeadLocked(SectionKey key, ColumnKey col, boolean playerEdit, long startEpoch) {
        if (this.epoch == startEpoch && loadedColumns.containsKey(col) && !deferredColumns.contains(col)) {
            if (playerEdit) {
                pendingLoads.remove(key);
                pendingPriority.addFirst(key);
            } else if (!pendingPriority.contains(key)) {
                pendingLoads.addFirst(key);
            }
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
                continue;
            }
            if (pendingPriority.size() + pendingLoads.size() >= maxPendingSections) {
                overflowedSections++;
                allQueued = false;
                continue;
            }
            pendingLoads.add(key);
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
     * Queues a single dirty section for a currently loaded column. Sections outside the column's
     * recorded {@code [minSy, maxSy]} range (such as light-engine padding sections) and sections
     * belonging to unloaded columns are ignored.
     *
     * <p>When {@code playerEdit} is {@code true}, the section is promoted to the priority queue so
     * block edits drain ahead of bulk initial loads.
     */
    public synchronized boolean enqueueSection(int dim, int sx, int sy, int sz, boolean playerEdit) {
        ColumnKey col = new ColumnKey(dim, sx, sz);
        Long range = loadedColumns.get(col);
        if (range == null || sy < unpackMinSy(range) || sy > unpackMaxSy(range)) {
            return false;
        }
        if (deferredColumns.contains(col)) {
            return true;
        }
        SectionKey key = new SectionKey(dim, sx, sy, sz);
        if (playerEdit) {
            if (pendingPriority.contains(key)) {
                return true;
            }
            if (pendingLoads.remove(key)) {
                pendingPriority.add(key);
                return true;
            }
            if (pendingPriority.size() + pendingLoads.size() >= maxPendingSections) {
                overflowedSections++;
                return false;
            }
            pendingPriority.add(key);
            return true;
        }
        if (pendingPriority.contains(key) || pendingLoads.contains(key)) {
            return true;
        }
        if (pendingPriority.size() + pendingLoads.size() >= maxPendingSections) {
            overflowedSections++;
            return false;
        }
        pendingLoads.add(key);
        return true;
    }

    /**
     * Marks column {@code (dim, cx, cz)} unloaded, cancels any queued sections for it, and queues
     * an {@code OP_UNLOAD_COLUMN} record if at least one section of the column was already emitted.
     */
    public synchronized void enqueueColumnUnload(int dim, int cx, int cz) {
        ColumnKey col = new ColumnKey(dim, cx, cz);
        Long range = loadedColumns.remove(col);
        deferredColumns.remove(col);
        if (range != null) {
            loadedSections -= sectionCount(range);
            cancelPendingSectionsLocked(col, range);
        }
        Integer prevEmitted = emittedColumns.remove(col);
        if (prevEmitted != null) {
            emittedSections -= prevEmitted;
            addPendingUnloadLocked(col);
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
                WriteOutcome outcome = writer.write(ring, dim, cx, sy, cz, gen, false);
                synchronized (this) {
                    if (outcome == WriteOutcome.RING_FULL) {
                        return false;
                    }
                    if (this.epoch == startEpoch) {
                        SectionKey key = new SectionKey(dim, cx, sy, cz);
                        pendingPriority.remove(key);
                        pendingLoads.remove(key);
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
        Objects.requireNonNull(ring, "ring");
        Objects.requireNonNull(anchors, "anchors");
        Objects.requireNonNull(writer, "writer");
        synchronized (drainLock) {
            if (maxSections > 0) {
                synchronized (this) {
                    if (!deferredColumns.isEmpty()) {
                        reconcileDeferredLocked(anchors, maxSections);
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
            boolean hasRejectedFloor = false;
            long rejectedDistFloor = Long.MAX_VALUE;
            int rejectedColSecs = 0;
            while (sectionsWritten < maxSections) {
                SectionKey key;
                ColumnKey col;
                boolean playerEdit;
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
                    Long range = loadedColumns.get(col);
                    if (range == null || deferredColumns.contains(col)) {
                        continue;
                    }
                    int colSecs = sectionCount(range);
                    if (!emittedColumns.containsKey(col) && (long) emittedSections + colSecs > maxMirrorSections) {
                        if (colSecs > maxMirrorSections || anchors.isEmpty()) {
                            deferColumnLocked(col, range);
                            continue;
                        }
                        long incDist = columnDistanceSq(col, anchors);
                        if (incDist == Long.MAX_VALUE
                            || (hasRejectedFloor && incDist >= rejectedDistFloor && colSecs >= rejectedColSecs)) {
                            deferColumnLocked(col, range);
                            continue;
                        }
                        int need = (int) ((long) emittedSections + colSecs - maxMirrorSections);
                        victims = selectVictimsLocked(need, incDist, anchors);
                        if (victims == null) {
                            if (!hasRejectedFloor || incDist < rejectedDistFloor || colSecs < rejectedColSecs) {
                                hasRejectedFloor = true;
                                rejectedDistFloor = incDist;
                                rejectedColSecs = colSecs;
                            }
                            deferColumnLocked(col, range);
                            continue;
                        }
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
                            requeueHeadLocked(key, col, playerEdit, startEpoch);
                        }
                        break;
                    }
                }

                WriteOutcome outcome = writer.write(ring, key.dim(), key.sx(), key.sy(), key.sz(), gen, playerEdit);
                synchronized (this) {
                    if (outcome == WriteOutcome.WRITTEN) {
                        Long curRange = this.epoch == startEpoch ? loadedColumns.get(col) : null;
                        if (curRange != null) {
                            int curSecs = sectionCount(curRange);
                            Integer prev = emittedColumns.put(col, curSecs);
                            emittedSections += prev == null ? curSecs : (curSecs - prev);
                            deferredColumns.remove(col);
                        } else {
                            // Column was unloaded or cleared while this section was being written.
                            addPendingUnloadLocked(col);
                        }
                        sectionsWritten++;
                        written++;
                    } else if (outcome == WriteOutcome.RING_FULL) {
                        requeueHeadLocked(key, col, playerEdit, startEpoch);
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

    /** Returns {@code true} when there are no pending unloads and no pending sections. */
    public synchronized boolean isIdle() {
        return pendingUnloads.isEmpty() && pendingPriority.isEmpty() && pendingLoads.isEmpty();
    }
}
