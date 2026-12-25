package com.marrow.bridge;

/**
 * Bootstrap-visible, zero-reflection list-truncation interface injected onto Minecraft's
 * {@code DataComponentInitializers} at initial class load. Uses {@code java.base} types only.
 */
public interface MarrowListReset {
    /** Returns the current backing list size. */
    int marrow$size();

    /** Truncates the backing list in place to {@code keepCount} elements. */
    void marrow$truncate(int keepCount);
}
