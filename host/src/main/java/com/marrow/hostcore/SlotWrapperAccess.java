package com.marrow.hostcore;

/**
 * Zero-reflection bridge interface implemented on Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen$SlotWrapper}
 * by {@link Mc264Hooks} via {@code java.lang.classfile}.
 */
public interface SlotWrapperAccess {
    /** Returns {@code SlotWrapper.target} ({@code net.minecraft.world.inventory.Slot}). */
    Object marrow$targetSlot();
}
