package com.marrow.mc264;

/**
 * Zero-reflection accessor/invoker interface woven onto
 * {@code net.minecraft.world.level.block.entity.LecternBlockEntity} by {@code Mc264Hooks}.
 * Common (safe on dedicated servers; zero client imports).
 */
public interface LecternAccess {
    /** Invokes private {@code LecternBlockEntity.setPage(int)} (clamps, marks dirty, pulses redstone). */
    void marrow$setPage(int page);

    /** Reads private {@code LecternBlockEntity.pageCount}. */
    int marrow$getPageCount();
}
