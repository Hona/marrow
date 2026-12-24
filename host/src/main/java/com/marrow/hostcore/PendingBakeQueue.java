package com.marrow.hostcore;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded, thread-safe, slot-coalescing FIFO queue of pending item-icon GPU bake requests.
 *
 * <p>Re-enqueueing a {@code slot} that is already queued replaces its pending {@code itemKey} in
 * place while preserving FIFO order, so rapid scrolling never wastes GPU bakes on overwritten atlas
 * slots and queue depth never exceeds {@code maxSlots}.
 */
public final class PendingBakeQueue {
    /** One pending {@code (slot, itemKey)} icon bake request. */
    public record BakeReq(int slot, long itemKey) {}

    private final int maxSlots;
    private final LinkedHashMap<Integer, Long> entries = new LinkedHashMap<>();
    private volatile int size;

    /** Creates a queue accepting slot indices in {@code [0, maxSlots)}. */
    public PendingBakeQueue(int maxSlots) {
        if (maxSlots <= 0) {
            throw new IllegalArgumentException("maxSlots must be positive: " + maxSlots);
        }
        this.maxSlots = maxSlots;
    }

    /** Returns the exclusive upper bound on valid slot indices and maximum queue depth. */
    public int maxSlots() {
        return maxSlots;
    }

    /**
     * Enqueues {@code (slot, itemKey)}, overwriting any stale pending request for the same
     * {@code slot} in place while preserving FIFO order.
     *
     * @return {@code true} if accepted, or {@code false} if {@code slot} is out of range or
     *     {@code itemKey == 0L}.
     */
    public synchronized boolean enqueue(int slot, long itemKey) {
        if (slot < 0 || slot >= maxSlots || itemKey == 0L) {
            return false;
        }
        entries.put(slot, itemKey);
        size = entries.size();
        return true;
    }

    /** Removes and returns the oldest pending request, or {@code null} when empty. */
    public synchronized BakeReq poll() {
        Map.Entry<Integer, Long> first = entries.pollFirstEntry();
        if (first == null) {
            return null;
        }
        size = entries.size();
        return new BakeReq(first.getKey(), first.getValue());
    }

    /** Returns {@code true} when no bake requests are queued. */
    public boolean isEmpty() {
        return size == 0;
    }

    /** Returns the current number of distinct queued slots ({@code 0..maxSlots}). */
    public int size() {
        return size;
    }

    /**
     * Removes any pending bake request for {@code slot}.
     *
     * @return {@code true} if a pending request was removed.
     */
    public synchronized boolean remove(int slot) {
        if (slot < 0 || slot >= maxSlots) {
            return false;
        }
        boolean removed = entries.remove(slot) != null;
        if (removed) {
            size = entries.size();
        }
        return removed;
    }

    /** Discards all queued bake requests. */
    public synchronized void clear() {
        entries.clear();
        size = 0;
    }
}
