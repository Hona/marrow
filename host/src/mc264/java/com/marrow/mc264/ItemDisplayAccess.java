package com.marrow.mc264;

import net.minecraft.world.item.ItemStack;

/**
 * Zero-reflection accessor interface woven onto
 * {@code net.minecraft.world.entity.Display$ItemDisplay} by {@code Mc264Hooks} to invoke its
 * private {@code getItemStack()} method directly. Common (safe on dedicated servers; zero client
 * imports).
 */
public interface ItemDisplayAccess {
    /** Invokes private {@code Display.ItemDisplay.getItemStack()}. */
    ItemStack marrow$getItemStack();
}
