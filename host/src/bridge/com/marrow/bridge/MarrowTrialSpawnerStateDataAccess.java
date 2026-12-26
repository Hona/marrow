package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto
 * {@code net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerStateData} at class-load
 * time by {@code ClassFileHooker}.
 */
public interface MarrowTrialSpawnerStateDataAccess {
    /** Reads {@code TrialSpawnerStateData.cooldownEndsAt} (game-time tick when cooldown ends). */
    long marrow$getCooldownEndsAt();
}
