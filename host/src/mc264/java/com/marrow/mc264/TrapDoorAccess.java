package com.marrow.mc264;

import net.minecraft.world.level.block.state.properties.BlockSetType;

/**
 * Zero-reflection accessor interface woven onto
 * {@code net.minecraft.world.level.block.TrapDoorBlock} by {@code Mc264Hooks} to invoke its
 * protected {@code getType()} method. Common (safe on dedicated servers).
 */
public interface TrapDoorAccess {
    /** Invokes protected {@code TrapDoorBlock.getType()} (virtual dispatch to subclasses). */
    BlockSetType marrow$getType();
}
