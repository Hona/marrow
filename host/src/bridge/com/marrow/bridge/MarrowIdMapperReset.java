package com.marrow.bridge;

/**
 * Bootstrap-visible, zero-reflection truncation interface injected onto Minecraft's
 * {@code IdMapper} at initial class load. Uses {@code java.base} types only.
 */
public interface MarrowIdMapperReset {
    /** Returns the current {@code idToT} backing-list size. */
    int marrow$backingSize();

    /**
     * Truncates {@code idToT} to {@code keepCount}, removes every dropped non-null entry from
     * {@code tToId}, and resets {@code nextId} to {@code keepCount}.
     */
    void marrow$truncate(int keepCount);
}
