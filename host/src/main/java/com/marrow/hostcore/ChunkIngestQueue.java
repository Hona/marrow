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

    /** Default cap on queued section coordinates (priority + bulk combined). */
    public static final int DEFAULT_MAX_PENDING_SECTIONS = 65_536;

    /** Default cap on queued column-unload coordinates. */
    public static final int DEFAULT_MAX_PENDING_UNLOADS = 16_384;

    /** Default maximum section records encoded and pushed per tick drain. */
    public static final int DEFAULT_MAX_SECTIONS_PER_DRAIN = 512;

    /** Default maximum 32-byte column-unload records pushed per tick drain. */
    public static final int DEFAULT_MAX_UNLOADS_PER_DRAIN = 4_096;

    /** Dimension-qualified chunk column coordinate. */
    public record ColumnKey(int dim, int cx, int cz) {}

    /** Dimension-qualified 16x16x16 chunk section coordinate. */
    public record SectionKey(int dim, int sx, int sy, int sz) {}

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
    private final Object drainLock = new Object();

    // Guarded by `this`.
    private final HashMap<ColumnKey, Long> loadedColumns = new HashMap<>();
    private final HashSet<ColumnKey> emittedColumns = new HashSet<>();
    private final LinkedHashSet<ColumnKey> pendingUnloads = new LinkedHashSet<>();
    private final LinkedHashSet<SectionKey> pendingPriority = new LinkedHashSet<>();
    private final LinkedHashSet<SectionKey> pendingLoads = new LinkedHashSet<>();
    private int nextGeneration = 1;
    private long epoch;
    private long overflowedSections;
    private long overflowedUnloads;

    /** Creates a queue with default bounds. */
    public ChunkIngestQueue() {
        this(DEFAULT_MAX_PENDING_SECTIONS, DEFAULT_MAX_PENDING_UNLOADS);
    }

    /** Creates a queue with explicit positive bounds. */
    public ChunkIngestQueue(int maxPendingSections, int maxPendingUnloads) {
        if (maxPendingSections <= 0) {
            throw new IllegalArgumentException("maxPendingSections must be > 0: " + maxPendingSections);
        }
        if (maxPendingUnloads <= 0) {
            throw new IllegalArgumentException("maxPendingUnloads must be > 0: " + maxPendingUnloads);
        }
        this.maxPendingSections = maxPendingSections;
        this.maxPendingUnloads = maxPendingUnloads;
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
        loadedColumns.put(col, packRange(minSy, maxSy));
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
        Long range = loadedColumns.get(new ColumnKey(dim, sx, sz));
        if (range == null || sy < unpackMinSy(range) || sy > unpackMaxSy(range)) {
            return false;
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
        if (range != null) {
            int minSy = unpackMinSy(range);
            int maxSy = unpackMaxSy(range);
            for (int sy = minSy; sy <= maxSy; sy++) {
                SectionKey key = new SectionKey(dim, cx, sy, cz);
                pendingPriority.remove(key);
                pendingLoads.remove(key);
            }
        }
        if (emittedColumns.remove(col)) {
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
        pendingPriority.clear();
        pendingLoads.clear();
        for (ColumnKey col : emittedColumns) {
            addPendingUnloadLocked(col);
        }
        emittedColumns.clear();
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
        pendingUnloads.clear();
        pendingPriority.clear();
        pendingLoads.clear();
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
        Objects.requireNonNull(ring, "ring");
        Objects.requireNonNull(writer, "writer");
        synchronized (drainLock) {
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
            while (sectionsWritten < maxSections) {
                SectionKey key;
                boolean playerEdit;
                int gen;
                long startEpoch;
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
                    gen = allocGenerationLocked();
                    startEpoch = this.epoch;
                }

                WriteOutcome outcome = writer.write(ring, key.dim(), key.sx(), key.sy(), key.sz(), gen, playerEdit);
                ColumnKey col = new ColumnKey(key.dim(), key.sx(), key.sz());
                synchronized (this) {
                    if (outcome == WriteOutcome.WRITTEN) {
                        if (this.epoch == startEpoch && loadedColumns.containsKey(col)) {
                            emittedColumns.add(col);
                        } else {
                            // Column was unloaded or cleared while this section was being written.
                            addPendingUnloadLocked(col);
                        }
                        sectionsWritten++;
                        written++;
                    } else if (outcome == WriteOutcome.RING_FULL) {
                        if (this.epoch == startEpoch && loadedColumns.containsKey(col)) {
                            if (playerEdit) {
                                pendingLoads.remove(key);
                                pendingPriority.addFirst(key);
                            } else if (!pendingPriority.contains(key)) {
                                pendingLoads.addFirst(key);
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

    /** Returns {@code true} when there are no pending unloads and no pending sections. */
    public synchronized boolean isIdle() {
        return pendingUnloads.isEmpty() && pendingPriority.isEmpty() && pendingLoads.isEmpty();
    }
}
