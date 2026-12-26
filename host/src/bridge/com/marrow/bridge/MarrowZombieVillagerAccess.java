package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto
 * {@code net.minecraft.world.entity.monster.zombie.ZombieVillager} at class-load time by
 * {@code ClassFileHooker} to read remaining conversion ticks without mutating state or exposing
 * {@code conversionStarter}.
 */
public interface MarrowZombieVillagerAccess {
    /** Reads private {@code ZombieVillager.villagerConversionTime}. */
    int marrow$getVillagerConversionTime();
}
