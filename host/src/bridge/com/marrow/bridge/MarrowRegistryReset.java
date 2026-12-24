package com.marrow.bridge;

import java.util.Set;

/**
 * Bootstrap-visible, zero-reflection reset interface injected onto Minecraft's
 * {@code MappedRegistry} at initial class load. Uses {@code java.base} types only.
 */
public interface MarrowRegistryReset {
    /**
     * Returns {@code true} when {@code unregisteredIntrusiveHolders} is currently non-null.
     * Must be queried before the registry's first {@code freeze()}.
     */
    boolean marrow$isIntrusive();

    /** Returns {@code true} when the registry is currently frozen. */
    boolean marrow$isFrozen();

    /** Returns the current {@code registryLifecycle} object as an opaque reference. */
    Object marrow$lifecycle();

    /** Returns an immutable identity-based snapshot of the current {@code frozenTags} keys. */
    Set<?> marrow$frozenTagKeys();

    /**
     * Returns the current {@code allTags} object when bound, or {@code null} when unbound.
     * Used to preserve live tag sets across an append-only unfreeze and freeze cycle.
     */
    Object marrow$captureBoundTags();

    /**
     * Restores a previously captured bound {@code allTags} object and refreshes per-holder
     * tag sets. Does nothing when {@code savedTagSet} is {@code null}.
     */
    void marrow$restoreBoundTags(Object savedTagSet);

    /**
     * Binds only currently unbound {@code frozenTags} entries to empty lists so already-bound
     * live tag contents are preserved across an append-only {@code freeze()}.
     */
    void marrow$bindUnboundFrozenTagsToEmpty();

    /** Rebuilds {@code componentLookup} from the current {@code byId} list. */
    void marrow$rebuildComponentLookup();

    /**
     * Unfreezes the registry, clears {@code componentLookup}, resets {@code allTags} to unbound,
     * restores {@code registryLifecycle} (when non-null) and {@code unregisteredIntrusiveHolders}
     * (fresh {@code IdentityHashMap} when {@code intrusive}, otherwise {@code null}), truncates
     * entries with numeric ID {@code >= keepCount} across all backing collections, removes stray
     * unbound {@code byKey} entries absent from {@code byLocation}, and retains only
     * {@code keepFrozenTags} in {@code frozenTags} (when non-null).
     */
    void marrow$revertAndUnfreeze(int keepCount, boolean intrusive, Object lifecycle, Set<?> keepFrozenTags);
}
