package com.marrow.hostcore;

/**
 * Lifecycle of a version-specific Minecraft adapter, called without reflection: looking a method up by name resolves
 * the signature of every public method, and an adapter's hooks name client classes that a dedicated server lacks.
 */
public interface HostAdapter {
    /** Registers the adapter's listeners with its runtime. */
    void install();

    /** Undoes {@link #install()} and frees what the adapter holds. */
    void uninstall();
}
