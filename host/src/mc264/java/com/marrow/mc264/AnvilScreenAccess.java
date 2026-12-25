package com.marrow.mc264;

import net.minecraft.client.gui.components.EditBox;

/**
 * Zero-reflection field-accessor interface woven onto
 * {@code net.minecraft.client.gui.screens.inventory.AnvilScreen} by {@code Mc264Hooks}.
 * Client-only.
 */
public interface AnvilScreenAccess {
    /** Reads private {@code AnvilScreen.name}. */
    EditBox marrow$getNameBox();
}
