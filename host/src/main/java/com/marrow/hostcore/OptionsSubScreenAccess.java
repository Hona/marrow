package com.marrow.hostcore;

/**
 * Zero-reflection accessor injected onto
 * {@code net.minecraft.client.gui.screens.options.OptionsSubScreen} by {@link Mc264Hooks}
 * to read {@code protected final Screen lastScreen} when replacing a vanilla sub-screen.
 */
public interface OptionsSubScreenAccess {
    /** Returns {@code OptionsSubScreen.lastScreen} (may be {@code null}). */
    Object marrow$getLastScreen();
}