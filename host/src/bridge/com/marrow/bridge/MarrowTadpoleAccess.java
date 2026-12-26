package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto
 * {@code net.minecraft.world.entity.animal.frog.Tadpole} at class-load time by
 * {@code ClassFileHooker}.
 */
public interface MarrowTadpoleAccess {
    /** Invokes {@code Tadpole.getTicksLeftUntilAdult()} ({@code Math.max(0, ticksToBeFrog - age)}). */
    int marrow$getTicksLeftUntilAdult();
}
