package com.marrow.mc264;

import net.minecraft.world.level.block.state.BlockState;

/**
 * Zero-reflection accessor interface woven onto
 * {@code net.minecraft.world.entity.Display$BlockDisplay} by {@code Mc264Hooks} to invoke its
 * private {@code getBlockState()} method directly. Common (safe on dedicated servers; zero client
 * imports).
 */
public interface BlockDisplayAccess {
    /** Invokes private {@code Display.BlockDisplay.getBlockState()}. */
    BlockState marrow$getBlockState();
}
