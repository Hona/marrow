package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto
 * {@code net.minecraft.world.level.chunk.PalettedContainer} at class-load time by
 * {@code Mc264Hooks}.
 */
public interface MarrowPalettedContainerAccess {
    /**
     * Reads the volatile {@code PalettedContainer.data} record once and stores its
     * {@code Palette} at {@code out[0]} and its {@code BitStorage} at {@code out[1]} so callers
     * observe a matched pair without allocating.
     */
    void marrow$snapshotData(Object[] out);
}
