package com.marrow.hostcore;

import java.io.File;

/**
 * Synthetic access interface injected onto {@code net.minecraft.client.Options} by
 * {@link Mc264Hooks} so {@code Mc264Keybinds} can append Marrow {@code TBL_KEYBIND}
 * {@code KeyMapping} instances and locate {@code options.txt} with zero reflection.
 */
public interface OptionsAccess {
    /** Replaces {@code Options.keyMappings} (argument must be a {@code KeyMapping[]}). */
    void marrow$setKeyMappings(Object keyMappings);

    /** Returns {@code Options.optionsFile} ({@code <gameDir>/options.txt}). */
    File marrow$optionsFile();
}
