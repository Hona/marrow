package com.marrow.hostcore;

/**
 * Zero-reflection bridge interface implemented on Minecraft {@code 26.4.1}
 * {@code net.minecraft.client.gui.screens.inventory.AbstractMountInventoryScreen} by
 * {@link Mc264Hooks} via {@code java.lang.classfile}.
 */
public interface MountScreenAccess {
    /** Returns {@code AbstractMountInventoryScreen.mount} ({@code LivingEntity} or {@code null}). */
    Object marrow$mount();
}