package com.marrow.bridge;

/**
 * Bootstrap-visible, zero-reflection holder for static creative-tab cache reset callbacks
 * registered from patched {@code CreativeModeTabs.<clinit>} and (client-only)
 * {@code CreativeModeInventoryScreen.<clinit>}. Uses {@code java.base} types only.
 */
public final class MarrowCreativeReset {
    private static volatile Runnable tabsResetter;
    private static volatile Runnable screenResetter;
    private static final java.util.concurrent.atomic.AtomicLong tabsEpoch = new java.util.concurrent.atomic.AtomicLong();

    private MarrowCreativeReset() {}

    /** Registers the callback that clears {@code CreativeModeTabs.CACHED_PARAMETERS}. */
    public static void registerTabsResetter(Runnable resetter) {
        tabsResetter = resetter;
    }

    /**
     * Registers the client-only callback that resets {@code CreativeModeInventoryScreen.selectedTab}
     * to the default tab and clears {@code CONTAINER}.
     */
    public static void registerScreenResetter(Runnable resetter) {
        screenResetter = resetter;
    }

    /** Returns {@code true} once {@code CreativeModeTabs} has registered its reset callback. */
    public static boolean hasTabsResetter() {
        return tabsResetter != null;
    }

    /** Returns {@code true} once {@code CreativeModeInventoryScreen} has registered its reset callback. */
    public static boolean hasScreenResetter() {
        return screenResetter != null;
    }

    /** Returns the monotonic count of {@link #resetTabsCache()} calls for downstream caches. */
    public static long tabsResetEpoch() {
        return tabsEpoch.get();
    }

    /**
     * Clears {@code CreativeModeTabs.CACHED_PARAMETERS} if {@code CreativeModeTabs} is initialized.
     *
     * @return {@code true} when a registered callback ran.
     */
    public static boolean resetTabsCache() {
        tabsEpoch.incrementAndGet();
        Runnable r = tabsResetter;
        if (r == null) {
            return false;
        }
        r.run();
        return true;
    }

    /**
     * Resets {@code CreativeModeInventoryScreen.selectedTab} and clears {@code CONTAINER} if
     * {@code CreativeModeInventoryScreen} is initialized.
     *
     * @return {@code true} when a registered callback ran.
     */
    public static boolean resetScreenState() {
        Runnable r = screenResetter;
        if (r == null) {
            return false;
        }
        r.run();
        return true;
    }
}
