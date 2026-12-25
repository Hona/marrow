package com.marrow.mc264;

import net.minecraft.world.SimpleContainer;

/**
 * Zero-reflection accessor interface woven onto
 * {@code net.minecraft.world.entity.animal.equine.AbstractHorse} by {@code Mc264Hooks} to read
 * its protected {@code inventory} field. Common (safe on dedicated servers).
 */
public interface HorseInventoryAccess {
    /** Reads protected {@code AbstractHorse.inventory}. */
    SimpleContainer marrow$getInventory();
}