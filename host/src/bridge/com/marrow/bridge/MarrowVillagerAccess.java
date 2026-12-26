package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto
 * {@code net.minecraft.world.entity.npc.villager.Villager} at class-load time by
 * {@code ClassFileHooker} to read restock counters without mutating state.
 */
public interface MarrowVillagerAccess {
    /** Reads private {@code Villager.numberOfRestocksToday}. */
    int marrow$getNumberOfRestocksToday();

    /** Reads private {@code Villager.lastRestockGameTime} ({@code Level.getGameTime()} ticks). */
    long marrow$getLastRestockGameTime();
}
