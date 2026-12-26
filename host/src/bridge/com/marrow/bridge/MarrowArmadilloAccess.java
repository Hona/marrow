package com.marrow.bridge;

/**
 * Zero-reflection accessor interface injected onto
 * {@code net.minecraft.world.entity.animal.armadillo.Armadillo} at class-load time by
 * {@code ClassFileHooker} to read {@code scuteTime} without mutating state.
 */
public interface MarrowArmadilloAccess {
    /** Reads private {@code Armadillo.scuteTime} (raw remaining ticks until next scute shed). */
    int marrow$getScuteTime();
}
