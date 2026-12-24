package com.marrow.hostcore;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Pure-Java pagination and control-geometry math for the Minecraft {@code 26.4.1} Creative
 * inventory screen.
 *
 * <p>Page {@code 0} holds the vanilla left-aligned {@code CATEGORY} tabs in their exact vanilla
 * order, rows, and columns. Pages {@code 1..N-1} pack non-vanilla left-aligned {@code CATEGORY}
 * tabs in chunks of {@link #TABS_PER_PAGE} ({@code 5} top + {@code 5} bottom, columns
 * {@code 0..4}). Pinned tabs (right-aligned or non-{@code CATEGORY}: hotbar, search, operator
 * blocks, survival inventory) remain visible on every page.
 */
public final class CreativeTabPageLayout {

    /** Number of paged category tab columns per row ({@code 0..4}). */
    public static final int COLS_PER_ROW = 5;
    /** Number of paged category tabs per mod page ({@code 5} top + {@code 5} bottom). */
    public static final int TABS_PER_PAGE = COLS_PER_ROW * 2;
    /** Row index representing {@code CreativeModeTab.Row.TOP}. */
    public static final int ROW_TOP = 0;
    /** Row index representing {@code CreativeModeTab.Row.BOTTOM}. */
    public static final int ROW_BOTTOM = 1;
    /** Width and height in GUI pixels of the vanilla {@code <} and {@code >} page buttons. */
    public static final int BUTTON_SIZE = 20;
    /** Vertical offset of vanilla {@code tabBarTop} above {@code topPos} ({@code 32 - 4}). */
    public static final int TOP_TAB_BAR_OFFSET = 28;
    /** Vertical gap in GUI pixels between the page buttons and {@code tabBarTop}. */
    public static final int BUTTON_GAP = 2;
    /** Minimum top Y coordinate in GUI pixels for the page buttons on short viewports. */
    public static final int MIN_BUTTON_Y = 2;
    /** Vertical offset in GUI pixels from button top to centered {@code "1 / N"} label baseline. */
    public static final int LABEL_Y_OFFSET = 6;

    private CreativeTabPageLayout() {}

    /** Display slot assigned to a paged mod creative tab. */
    public record Slot(int page, int row, int column) {}

    /** Immutable partitioned tab plan for one {@code CreativeModeTabs.tabs()} snapshot. */
    public static final class Plan<T> {
        private final List<T> pageZero;
        private final List<T> pinned;
        private final List<T> modTabs;
        private final IdentityHashMap<T, Integer> pageByTab;
        private final IdentityHashMap<T, Slot> modSlots;
        private final int pageCount;

        private Plan(
            List<T> pageZero,
            List<T> pinned,
            List<T> modTabs,
            IdentityHashMap<T, Integer> pageByTab,
            IdentityHashMap<T, Slot> modSlots
        ) {
            this.pageZero = List.copyOf(pageZero);
            this.pinned = List.copyOf(pinned);
            this.modTabs = List.copyOf(modTabs);
            this.pageByTab = pageByTab;
            this.modSlots = modSlots;
            this.pageCount = CreativeTabPageLayout.pageCount(this.modTabs.size());
        }

        /** Total number of pages ({@code >= 1}; {@code 1} when there are zero mod tabs). */
        public int pageCount() {
            return pageCount;
        }

        /** Number of non-vanilla, non-pinned category tabs. */
        public int modTabCount() {
            return modTabs.size();
        }

        /**
         * Returns the zero-based page index containing {@code tab}, or {@code -1} when {@code tab}
         * is pinned, {@code null}, or absent from this snapshot.
         */
        public int pageOf(T tab) {
            if (tab == null) {
                return -1;
            }
            Integer p = pageByTab.get(tab);
            return p != null ? p.intValue() : -1;
        }

        /**
         * Returns the display {@link Slot} for a paged mod tab, or {@code null} for vanilla,
         * pinned, or unknown tabs (which keep their registered row and column).
         */
        public Slot modSlot(T tab) {
            return tab == null ? null : modSlots.get(tab);
        }

        /**
         * Resolves the page to build in {@code CreativeModeInventoryScreen.init()} without
         * re-entering {@code Screen.init} before {@code Screen.initialized} becomes {@code true}.
         *
         * <p>When {@code pageFlipPending} is {@code true}, {@code currentPage} is preserved
         * (clamped). Otherwise {@code selectedTab} is used when non-null and
         * {@code selectedDisplayable}, falling back to {@code defaultTab} (matching vanilla's
         * {@code init()} fallback). If that effective tab is not pinned, the returned page is its
         * page in this plan (or {@code 0} if absent); if it is pinned, {@code currentPage} is kept
         * (clamped).
         */
        public int resolvePage(
            int currentPage,
            boolean pageFlipPending,
            T selectedTab,
            boolean selectedDisplayable,
            T defaultTab,
            Predicate<T> isPinned
        ) {
            Objects.requireNonNull(isPinned, "isPinned");
            int next = currentPage;
            if (!pageFlipPending) {
                T effective = (selectedTab != null && selectedDisplayable) ? selectedTab : defaultTab;
                if (effective != null && !isPinned.test(effective)) {
                    next = Math.max(0, pageOf(effective));
                }
            }
            return clampPage(next, pageCount);
        }

        /** Returns the visible tabs for {@code requestedPage} (clamped to {@code [0, pageCount - 1]}). */
        public List<T> visibleForPage(int requestedPage) {
            int page = clampPage(requestedPage, pageCount);
            if (page == 0) {
                return pageZero;
            }
            int start = (page - 1) * TABS_PER_PAGE;
            int end = Math.min(modTabs.size(), start + TABS_PER_PAGE);
            ArrayList<T> out = new ArrayList<>((end - start) + pinned.size());
            for (int i = start; i < end; i++) {
                out.add(modTabs.get(i));
            }
            out.addAll(pinned);
            return List.copyOf(out);
        }
    }

    /** Returns total page count ({@code 1} for vanilla-only, plus {@code ceil(modTabCount / 10)}). */
    public static int pageCount(int modTabCount) {
        if (modTabCount <= 0) {
            return 1;
        }
        return 1 + (modTabCount - 1) / TABS_PER_PAGE + 1;
    }

    /** Clamps {@code page} into {@code [0, Math.max(0, pageCount - 1)]}. */
    public static int clampPage(int page, int pageCount) {
        int max = Math.max(0, pageCount - 1);
        return Math.clamp(page, 0, max);
    }

    /** Returns the zero-based page index ({@code >= 1}) for a zero-based mod tab index. */
    public static int modTabPage(int modIndex) {
        if (modIndex < 0) {
            throw new IllegalArgumentException("modIndex must be non-negative: " + modIndex);
        }
        return 1 + (modIndex / TABS_PER_PAGE);
    }

    /** Returns {@link #ROW_TOP} for slots {@code 0..4} and {@link #ROW_BOTTOM} for slots {@code 5..9}. */
    public static int modTabRow(int modIndex) {
        if (modIndex < 0) {
            throw new IllegalArgumentException("modIndex must be non-negative: " + modIndex);
        }
        return (modIndex % TABS_PER_PAGE) < COLS_PER_ROW ? ROW_TOP : ROW_BOTTOM;
    }

    /** Returns the display column ({@code 0..4}) for a zero-based mod tab index. */
    public static int modTabColumn(int modIndex) {
        if (modIndex < 0) {
            throw new IllegalArgumentException("modIndex must be non-negative: " + modIndex);
        }
        return (modIndex % TABS_PER_PAGE) % COLS_PER_ROW;
    }

    /**
     * Returns the Y coordinate of the {@code <}/{@code >} buttons above {@code tabBarTop}:
     * {@code Math.max(2, topPos - 50)}.
     */
    public static int buttonY(int topPos) {
        return Math.max(MIN_BUTTON_Y, topPos - (TOP_TAB_BAR_OFFSET + BUTTON_GAP + BUTTON_SIZE));
    }

    /** Returns the X coordinate of the {@code <} button (flush with {@code leftPos}). */
    public static int prevButtonX(int leftPos) {
        return leftPos;
    }

    /** Returns the X coordinate of the {@code >} button (flush with {@code leftPos + imageWidth}). */
    public static int nextButtonX(int leftPos, int imageWidth) {
        return leftPos + imageWidth - BUTTON_SIZE;
    }

    /** Returns the horizontal center X coordinate for the {@code "1 / N"} page label. */
    public static int labelCenterX(int leftPos, int imageWidth) {
        return leftPos + imageWidth / 2;
    }

    /** Formats the 1-based page indicator string, such as {@code "1 / 2"}. */
    public static String pageLabel(int page, int pageCount) {
        int total = Math.max(1, pageCount);
        int clamped = clampPage(page, total);
        return (clamped + 1) + " / " + total;
    }

    /** Returns {@code true} when {@code (px, py)} lies inside {@code [x, x + width) x [y, y + height)}. */
    public static boolean containsPoint(int x, int y, int width, int height, double px, double py) {
        return width > 0 && height > 0 && px >= x && px < x + width && py >= y && py < y + height;
    }

    /**
     * Appends the {@code client.creative} telemetry JSON object to {@code sb}.
     *
     * <p>Emits {@code tab_count}, {@code selected_tab} (escaped JSON string, or {@code null} when
     * {@code null} or empty), {@code selected_tab_items} (non-negative count, or {@code null} when
     * negative), {@code page} (zero-based, clamped to {@code [0, page_count - 1]}),
     * {@code page_count} ({@code >= 1}), {@code prev_button}, and {@code next_button}
     * ({@code [x,y,w,h]} in logical GUI coordinates, or {@code null} when absent or not length 4).
     */
    public static void appendCreativeJson(
        StringBuilder sb,
        int tabCount,
        String selectedTabId,
        int selectedTabItems,
        int page,
        int pageCount,
        int[] prevBounds,
        int[] nextBounds
    ) {
        Objects.requireNonNull(sb, "sb");
        int safePageCount = Math.max(1, pageCount);
        int safePage = clampPage(page, safePageCount);
        sb.append("{\"tab_count\":").append(Math.max(0, tabCount));
        sb.append(",\"selected_tab\":");
        if (selectedTabId != null && !selectedTabId.isEmpty()) {
            HostCoreRuntime.appendJsonString(sb, selectedTabId);
        } else {
            sb.append("null");
        }
        sb.append(",\"selected_tab_items\":");
        if (selectedTabItems >= 0) {
            sb.append(selectedTabItems);
        } else {
            sb.append("null");
        }
        sb.append(",\"page\":").append(safePage);
        sb.append(",\"page_count\":").append(safePageCount);
        sb.append(",\"prev_button\":");
        appendBoundsJson(sb, prevBounds);
        sb.append(",\"next_button\":");
        appendBoundsJson(sb, nextBounds);
        sb.append('}');
    }

    private static void appendBoundsJson(StringBuilder sb, int[] bounds) {
        if (bounds == null || bounds.length != 4) {
            sb.append("null");
            return;
        }
        sb.append('[')
            .append(bounds[0]).append(',')
            .append(bounds[1]).append(',')
            .append(bounds[2]).append(',')
            .append(bounds[3])
            .append(']');
    }

    /**
     * Partitions {@code allTabs} into page {@code 0} (vanilla + pinned in exact input order),
     * pinned tabs, and deterministically ordered mod tabs (10 per page on pages {@code 1..N-1}).
     *
     * @param modOrder optional comparator applied to non-vanilla, non-pinned tabs; {@code null}
     *                 keeps input order.
     */
    public static <T> Plan<T> partition(
        List<T> allTabs,
        Predicate<T> isPinned,
        Predicate<T> isVanilla,
        Comparator<T> modOrder
    ) {
        Objects.requireNonNull(allTabs, "allTabs");
        Objects.requireNonNull(isPinned, "isPinned");
        Objects.requireNonNull(isVanilla, "isVanilla");
        ArrayList<T> pageZero = new ArrayList<>();
        ArrayList<T> pinned = new ArrayList<>();
        ArrayList<T> modTabs = new ArrayList<>();
        IdentityHashMap<T, Integer> pageByTab = new IdentityHashMap<>(allTabs.size());
        for (T tab : allTabs) {
            if (tab == null) {
                continue;
            }
            if (isPinned.test(tab)) {
                pinned.add(tab);
                pageZero.add(tab);
            } else if (isVanilla.test(tab)) {
                pageZero.add(tab);
                pageByTab.put(tab, Integer.valueOf(0));
            } else {
                modTabs.add(tab);
            }
        }
        if (modOrder != null && modTabs.size() > 1) {
            modTabs.sort(modOrder);
        }
        IdentityHashMap<T, Slot> modSlots = new IdentityHashMap<>(modTabs.size());
        for (int i = 0; i < modTabs.size(); i++) {
            T tab = modTabs.get(i);
            Slot slot = new Slot(modTabPage(i), modTabRow(i), modTabColumn(i));
            modSlots.put(tab, slot);
            pageByTab.put(tab, Integer.valueOf(slot.page()));
        }
        return new Plan<>(pageZero, pinned, modTabs, pageByTab, modSlots);
    }
}
