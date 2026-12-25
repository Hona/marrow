package com.marrow.mc264;

import com.marrow.hostcore.CreativeTabPageLayout;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.client.gui.render.DynamicAtlasAllocator;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;

/**
 * Client-only, zero-reflection pagination controller for vanilla Minecraft {@code 26.4.1}'s
 * {@link CreativeModeInventoryScreen}.
 *
 * <p>Mod tabs stay registered at unique {@code (row, column >= 7)} slots so
 * {@link CreativeModeTabs#validate()} succeeds untouched. When building the screen's two
 * {@link TabNavigationBar}s, hooks in {@code Mc264Hooks} redirect {@code CreativeModeTabs.tabs()},
 * {@code CreativeModeTab.row()}, and {@code CreativeModeTab.column()} through this class so page
 * {@code 0} renders vanilla tabs verbatim and pages {@code 1..N-1} render up to 10 mod tabs per
 * page ({@code 5} top + {@code 5} bottom, columns {@code 0..4}) with pinned tabs on every page.
 *
 * <p>When {@code pageCount > 1}, two native vanilla 9-sliced {@link Button}s ({@code <} and
 * {@code >}) and a centered Mojangles {@code "1 / N"} label sit directly above {@code tabBarTop}
 * strictly inside {@code [leftPos, leftPos + imageWidth]}. When {@code pageCount <= 1}, no extra
 * controls are created or drawn.
 */
public final class CreativeTabPages {

    private static final String VANILLA_NAMESPACE = "minecraft";
    private static final int LABEL_COLOR = 0xFFFFFFFF;

    private static volatile int currentPage;
    private static volatile int pageCount = 1;
    private static volatile String selectedTabId = "";

    private static CreativeTabPageLayout.Plan<CreativeModeTab> activePlan;
    private static volatile CreativeModeTab lastSelectedTab;
    private static volatile CreativeModeInventoryScreen activeScreen;
    private static volatile Button prevButton;
    private static volatile Button nextButton;
    private static int barLeftPos;
    private static int barImageWidth;
    private static int barButtonY;
    private static boolean pageFlipPending;
    private static boolean selectFirstOnFlip;
    private static boolean deferSelectionToCaller;
    private static boolean rebuilding;

    private CreativeTabPages() {}

    /** Returns the active zero-based creative tab page index. */
    public static int currentPage() {
        return currentPage;
    }

    /** Returns the current total creative tab page count ({@code >= 1}). */
    public static int pageCount() {
        return pageCount;
    }

    /** Returns the registry ID of the most recently shown creative tab, or {@code ""} if none. */
    public static String selectedTabId() {
        return selectedTabId;
    }

    /**
     * Returns the display item count of the most recently shown creative tab, or {@code -1} when
     * no tab is selected.
     */
    public static int selectedTabItemCount() {
        CreativeModeTab tab = lastSelectedTab;
        if (tab == null) {
            return -1;
        }
        Collection<?> items = tab.getDisplayItems();
        return items != null ? items.size() : 0;
    }

    /**
     * Returns {@code [x, y, width, height]} of the {@code <} page button in logical GUI
     * coordinates while a multi-page creative screen is active, or {@code null} otherwise.
     * Intended to be read on the render thread.
     */
    public static int[] prevButtonBounds() {
        return buttonBounds(prevButton);
    }

    /**
     * Returns {@code [x, y, width, height]} of the {@code >} page button in logical GUI
     * coordinates while a multi-page creative screen is active, or {@code null} otherwise.
     * Intended to be read on the render thread.
     */
    public static int[] nextButtonBounds() {
        return buttonBounds(nextButton);
    }

    /**
     * Redirect target for {@code CreativeModeTabs.tabs()} inside
     * {@code CreativeModeInventoryScreen.init()}, receiving vanilla's {@code private static}
     * {@code selectedTab} so the correct page is chosen on the very first {@code init()} pass
     * (before {@code Screen.initialized} is set).
     */
    public static List<CreativeModeTab> visibleTabs(CreativeModeTab selectedTab) {
        CreativeTabPageLayout.Plan<CreativeModeTab> plan = buildPlan(CreativeModeTabs.tabs());
        activePlan = plan;
        pageCount = plan.pageCount();
        boolean displayable = selectedTab != null && selectedTab.shouldDisplay();
        CreativeModeTab fallback = (!pageFlipPending && !displayable) ? CreativeModeTabs.getDefaultTab() : null;
        int resolved = plan.resolvePage(
            currentPage,
            pageFlipPending,
            selectedTab,
            displayable,
            fallback,
            CreativeTabPages::isPinned
        );
        currentPage = resolved;
        return plan.visibleForPage(resolved);
    }

    /**
     * Redirect target for {@code CreativeModeTab.row()} inside
     * {@code CreativeModeInventoryScreen.init()} and {@code extractBackground()}.
     */
    public static CreativeModeTab.Row displayRow(CreativeModeTab tab) {
        CreativeTabPageLayout.Plan<CreativeModeTab> plan = activePlan;
        CreativeTabPageLayout.Slot slot = plan != null ? plan.modSlot(tab) : null;
        if (slot != null) {
            return slot.row() == CreativeTabPageLayout.ROW_TOP
                ? CreativeModeTab.Row.TOP
                : CreativeModeTab.Row.BOTTOM;
        }
        return tab.row();
    }

    /**
     * Redirect target for {@code CreativeModeTab.column()} inside
     * {@code CreativeModeInventoryScreen.init()}, mapping mod tabs to {@code 0..4} so vanilla
     * selects the matching {@code tab_*_{1..5}} corner/middle sprite.
     */
    public static int displayColumn(CreativeModeTab tab) {
        CreativeTabPageLayout.Plan<CreativeModeTab> plan = activePlan;
        CreativeTabPageLayout.Slot slot = plan != null ? plan.modSlot(tab) : null;
        return slot != null ? slot.column() : tab.column();
    }

    /** Head hook on {@code CreativeModeInventoryScreen.showTab(CreativeModeTab)}. */
    public static void onShowTab(CreativeModeTab tab) {
        lastSelectedTab = tab;
        if (tab == null) {
            selectedTabId = "";
            return;
        }
        Identifier key = BuiltInRegistries.CREATIVE_MODE_TAB.getKey(tab);
        selectedTabId = key != null ? key.toString() : "";
    }

    /**
     * Head hook on {@code CreativeModeInventoryScreen.selectTab(CreativeModeTab)}. When a caller
     * outside a page flip selects a paged tab on another page (for example
     * {@code tryRefreshInvalidatedTabs} falling back to {@code getDefaultTab()}), switches to that
     * page and rebuilds the tab bars before vanilla's {@code selectTab} loop scans them.
     */
    public static void onSelectTab(CreativeModeInventoryScreen screen, CreativeModeTab tab) {
        // Never re-enter screen.init() before onAfterInit records screen as activeScreen:
        // Screen.init(w, h) skips clearWidgets() while Screen.initialized is still false, which
        // would leave invisible ghost tab bars in Screen.children.
        if (rebuilding || pageFlipPending || screen == null || screen != activeScreen || tab == null || isPinned(tab)) {
            return;
        }
        CreativeTabPageLayout.Plan<CreativeModeTab> plan = activePlan;
        int targetPage = plan != null ? plan.pageOf(tab) : -1;
        if (targetPage < 0) {
            plan = buildPlan(CreativeModeTabs.tabs());
            activePlan = plan;
            pageCount = plan.pageCount();
            targetPage = plan.pageOf(tab);
        }
        if (targetPage >= 0 && targetPage != currentPage) {
            currentPage = targetPage;
            pageFlipPending = true;
            selectFirstOnFlip = false;
            deferSelectionToCaller = true;
            rebuilding = true;
            try {
                screen.init(screen.width, screen.height);
            } finally {
                rebuilding = false;
                deferSelectionToCaller = false;
                pageFlipPending = false;
                selectFirstOnFlip = false;
            }
        }
    }

    /**
     * Rebuilds an already-open {@link CreativeModeInventoryScreen} in place on the current page
     * so cached {@code ItemTabButton.icon} snapshots pick up dynamic {@link Mc264CreativeVariants}
     * icon overrides (and reverts on clear) without switching tabs or pages.
     */
    static void rebuildForVariantChange(CreativeModeInventoryScreen screen) {
        if (screen == null || rebuilding) {
            return;
        }
        pageFlipPending = true;
        selectFirstOnFlip = false;
        deferSelectionToCaller = false;
        rebuilding = true;
        try {
            screen.init(screen.width, screen.height);
        } finally {
            rebuilding = false;
            pageFlipPending = false;
            selectFirstOnFlip = false;
        }
    }

    /**
     * {@code afterInvoke} hook on {@code selectTab} at the end of
     * {@code CreativeModeInventoryScreen.init()} (skipping the early return when the player lacks
     * infinite materials).
     */
    public static void onAfterInit(
        CreativeModeInventoryScreen screen,
        int leftPos,
        int topPos,
        int imageWidth,
        TabNavigationBar tabBarTop,
        TabNavigationBar tabBarBottom
    ) {
        activeScreen = screen;
        barLeftPos = leftPos;
        barImageWidth = imageWidth;
        barButtonY = CreativeTabPageLayout.buttonY(topPos);

        int pages = pageCount;
        int page = CreativeTabPageLayout.clampPage(currentPage, pages);
        currentPage = page;
        if (pages > 1) {
            int size = CreativeTabPageLayout.BUTTON_SIZE;
            Button prev = Button.builder(Component.literal("<"), b -> flipPage(screen, currentPage - 1))
                .bounds(CreativeTabPageLayout.prevButtonX(leftPos), barButtonY, size, size)
                .build();
            Button next = Button.builder(Component.literal(">"), b -> flipPage(screen, currentPage + 1))
                .bounds(CreativeTabPageLayout.nextButtonX(leftPos, imageWidth), barButtonY, size, size)
                .build();
            prev.active = page > 0;
            next.active = page + 1 < pages;
            prevButton = prev;
            nextButton = next;
        } else {
            prevButton = null;
            nextButton = null;
        }

        boolean shouldSelectFirst = selectFirstOnFlip;
        pageFlipPending = false;
        selectFirstOnFlip = false;
        if (tabBarTop != null && !tabBarTop.getTabs().isEmpty()) {
            boolean hasSelected = tabBarTop.currentTabButton() != null
                || (tabBarBottom != null && tabBarBottom.currentTabButton() != null);
            if (shouldSelectFirst || (!deferSelectionToCaller && !hasSelected)) {
                tabBarTop.selectTab(0, false);
            }
        }
    }

    /**
     * Head hook on {@code CreativeModeInventoryScreen.extractRenderState(GuiGraphicsExtractor)}.
     * Runs in the widget stratum (after {@code extractBackground} and before
     * {@code extractCarriedItem} and deferred tooltips).
     */
    public static void onExtractRenderState(CreativeModeInventoryScreen screen, GuiGraphicsExtractor gfx) {
        if (screen == null || gfx == null || screen != activeScreen || pageCount <= 1) {
            return;
        }
        Button prev = prevButton;
        Button next = nextButton;
        if (prev == null || next == null) {
            return;
        }
        prev.extractRenderState(gfx);
        next.extractRenderState(gfx);
        gfx.centeredText(
            screen.getFont(),
            CreativeTabPageLayout.pageLabel(currentPage, pageCount),
            CreativeTabPageLayout.labelCenterX(barLeftPos, barImageWidth),
            barButtonY + CreativeTabPageLayout.LABEL_Y_OFFSET,
            LABEL_COLOR
        );
    }

    /**
     * {@code headVeto} hook on {@code CreativeModeInventoryScreen.mouseClicked(MouseButtonEvent, boolean)}
     * (with {@code vetoReturnTrue = true}). Forwards clicks to {@code <} and {@code >} when
     * pagination is visible, and consumes clicks on disabled page buttons so they do not drop
     * carried items or blur the search box.
     */
    public static boolean onMouseClicked(
        CreativeModeInventoryScreen screen,
        MouseButtonEvent event,
        boolean doubleClick
    ) {
        if (screen == null || event == null || screen != activeScreen || pageCount <= 1) {
            return false;
        }
        Button prev = prevButton;
        Button next = nextButton;
        if (prev != null && prev.mouseClicked(event, doubleClick)) {
            return true;
        }
        if (next != null && next.mouseClicked(event, doubleClick)) {
            return true;
        }
        return isOverButton(prev, event.x(), event.y()) || isOverButton(next, event.x(), event.y());
    }

    /**
     * Redirect target for the first {@code TabNavigationBar.isMouseOver(double, double)} call in
     * {@code CreativeModeInventoryScreen.hasClickedOutside(double, double)}. Treating the
     * {@code <}/{@code >} buttons as inside also clears vanilla's {@code hasClickedOutside} field
     * so carried items are never dropped and the search box stays focused on mouse release.
     */
    public static boolean isTabBarOrPageButtonOver(
        TabNavigationBar bar,
        double mouseX,
        double mouseY,
        CreativeModeInventoryScreen screen
    ) {
        if (bar != null && bar.isMouseOver(mouseX, mouseY)) {
            return true;
        }
        return isOverPageButtons(screen, mouseX, mouseY);
    }

    /** Tail hook on {@code CreativeModeInventoryScreen.removed()} to release screen references. */
    public static void onRemoved(CreativeModeInventoryScreen screen) {
        if (screen == activeScreen) {
            activeScreen = null;
            prevButton = null;
            nextButton = null;
        }
    }

    /**
     * {@code tailFilterReturn} hook on {@code DynamicAtlasAllocator.reclaimSpaceFor(Set)}.
     *
     * <p>Vanilla {@code 26.4.1} forgets to subtract already-free slots when checking whether
     * eviction succeeded, logging a false-positive "Too many items in UI" warning even when all
     * requested items fit inside the atlas.
     */
    public static <K> boolean filterReclaimSpaceFor(
        boolean ok,
        DynamicAtlasAllocator<K> allocator,
        Set<K> needed
    ) {
        return ok || (allocator != null && needed != null && allocator.hasSpaceForAll(needed));
    }

    /** Clears all cached screen, button, and tab-plan references on disconnect or uninstall. */
    public static void reset() {
        activeScreen = null;
        prevButton = null;
        nextButton = null;
        activePlan = null;
        lastSelectedTab = null;
        selectedTabId = "";
        currentPage = 0;
        pageCount = 1;
        barLeftPos = 0;
        barImageWidth = 0;
        barButtonY = 0;
        pageFlipPending = false;
        selectFirstOnFlip = false;
        deferSelectionToCaller = false;
        rebuilding = false;
    }

    private static void flipPage(CreativeModeInventoryScreen screen, int requestedPage) {
        if (screen == null || rebuilding) {
            return;
        }
        int target = CreativeTabPageLayout.clampPage(requestedPage, pageCount);
        if (target == currentPage) {
            return;
        }
        CreativeModeTab last = lastSelectedTab;
        boolean keepPinned = last != null && isPinned(last);
        currentPage = target;
        pageFlipPending = true;
        selectFirstOnFlip = !keepPinned;
        rebuilding = true;
        try {
            if (keepPinned) {
                // Preserve search query and scroll row when flipping pages on a pinned tab.
                screen.resize(screen.width, screen.height);
            } else {
                screen.init(screen.width, screen.height);
            }
        } finally {
            rebuilding = false;
            pageFlipPending = false;
            selectFirstOnFlip = false;
        }
    }

    private static int[] buttonBounds(Button button) {
        if (activeScreen == null || pageCount <= 1 || button == null) {
            return null;
        }
        return new int[] { button.getX(), button.getY(), button.getWidth(), button.getHeight() };
    }

    private static boolean isOverPageButtons(CreativeModeInventoryScreen screen, double mouseX, double mouseY) {
        if (screen == null || screen != activeScreen || pageCount <= 1) {
            return false;
        }
        return isOverButton(prevButton, mouseX, mouseY) || isOverButton(nextButton, mouseX, mouseY);
    }

    private static boolean isOverButton(Button button, double mouseX, double mouseY) {
        if (button == null) {
            return false;
        }
        return CreativeTabPageLayout.containsPoint(
            button.getX(), button.getY(), button.getWidth(), button.getHeight(), mouseX, mouseY);
    }

    private static boolean isPinned(CreativeModeTab tab) {
        return tab.isAlignedRight() || tab.getType() != CreativeModeTab.Type.CATEGORY;
    }

    private static boolean isVanilla(CreativeModeTab tab) {
        Identifier key = BuiltInRegistries.CREATIVE_MODE_TAB.getKey(tab);
        return key != null && VANILLA_NAMESPACE.equals(key.getNamespace());
    }

    private static CreativeTabPageLayout.Plan<CreativeModeTab> buildPlan(List<CreativeModeTab> allTabs) {
        Registry<CreativeModeTab> reg = BuiltInRegistries.CREATIVE_MODE_TAB;
        // Mc264Adapter registers mod tabs in (namespace, sortOrder, id) order (with fallback
        // marrow:mods last); sorting by registry integer ID preserves that order deterministically.
        Comparator<CreativeModeTab> modOrder = Comparator
            .comparingInt((CreativeModeTab t) -> {
                int id = reg.getId(t);
                return id >= 0 ? id : Integer.MAX_VALUE;
            })
            .thenComparing(t -> {
                Identifier key = reg.getKey(t);
                return key != null ? key.toString() : "";
            });
        return CreativeTabPageLayout.partition(allTabs, CreativeTabPages::isPinned, CreativeTabPages::isVanilla, modOrder);
    }
}
