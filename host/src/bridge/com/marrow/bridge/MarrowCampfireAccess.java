package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto
 * {@code net.minecraft.world.level.block.entity.CampfireBlockEntity} at class-load time by
 * {@code ClassFileHooker}. Callers must treat the returned arrays as strictly read-only.
 */
public interface MarrowCampfireAccess {
    /** Reads {@code CampfireBlockEntity.cookingProgress} (length 4; do not mutate). */
    int[] marrow$getCookingProgress();

    /** Reads {@code CampfireBlockEntity.cookingTime} (length 4; do not mutate). */
    int[] marrow$getCookingTime();
}
