package com.marrow.bridge;

/**
 * Bootstrap-visible, zero-reflection pruning interface injected onto Minecraft's
 * {@code StatType} at initial class load. Uses {@code java.base} types only.
 */
public interface MarrowStatTypeReset {
    /**
     * Removes cached stat entries whose key is no longer registered in this {@code StatType}'s
     * backing registry, and returns the number of removed entries.
     */
    int marrow$pruneUnregistered();
}
