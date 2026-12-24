package com.marrow.hostcore;

/**
 * Zero-reflection bridge interface implemented on Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen} by
 * {@link Mc264Hooks} via {@code java.lang.classfile}.
 */
public interface CreativeScreenAccess {
    /** Returns {@code CreativeModeInventoryScreen.destroyItemSlot} ({@code Slot} or {@code null}). */
    Object marrow$destroyItemSlot();
}
