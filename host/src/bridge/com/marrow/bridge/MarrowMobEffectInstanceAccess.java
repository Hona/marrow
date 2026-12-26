package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto
 * {@code net.minecraft.world.effect.MobEffectInstance} at class-load time by
 * {@code Mc264Hooks} to store monotonic {@link System#nanoTime()} application and
 * latest-accepted-update stamps ({@code 0L} means unknown, such as effects loaded
 * from save data).
 */
public interface MarrowMobEffectInstanceAccess {
    /** Returns the monotonic {@code System.nanoTime()} stamp when applied, or {@code 0L} if unknown. */
    long marrow$getAppliedNanos();

    /** Sets the monotonic {@code System.nanoTime()} stamp when applied ({@code 0L} if unknown). */
    void marrow$setAppliedNanos(long nanos);

    /** Returns the monotonic {@code System.nanoTime()} stamp of the latest accepted update, or {@code 0L} if unknown. */
    long marrow$getUpdatedNanos();

    /** Sets the monotonic {@code System.nanoTime()} stamp of the latest accepted update ({@code 0L} if unknown). */
    void marrow$setUpdatedNanos(long nanos);
}
