package com.marrow.mc264;

import com.marrow.bridge.MarrowCreativeReset;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.MenuScreenCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ScreenMetaCodec;
import com.marrow.hostcore.Xxh64;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.components.tabs.TabNavigationBar;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractRecipeBookScreen;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.SessionSearchTrees;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffectUtil;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.StonecutterMenu;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.SelectableRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;

/**
 * Client-only helpers for recipe-viewer and inventory-overlay primitives:
 * <ul>
 *   <li>{@code RecipeBookComponent} visibility flag, exclusion rects, and cancellable
 *       {@link ScreenMetaCodec#EVENT_RECIPE_BOOK_TOGGLE} hook.</li>
 *   <li>{@code EffectsInInventory} visibility flag and exclusion rect (matching vanilla 26.4.1
 *       layout; omitted when {@link HudPhaseCodec#SUPPRESS_INVENTORY_EFFECTS} is active).</li>
 *   <li>Client-side {@code VCAT} build after {@link CreativeModeTabs#tryRebuildTabContents}.</li>
 *   <li>{@link HostQueryCodec#OP_CREATIVE_TAB_STACKS} ordered creative-tab snapshot with lazy
 *       client-side {@code meta_id} interning (including {@link Mc264CreativeVariants}).</li>
 *   <li>{@link HostQueryCodec#OP_COMPONENT_INTERN_SNBT_CLIENT} bounded client-side SNBT
 *       {@link DataComponentPatch} interning.</li>
 *   <li>{@link HostQueryCodec#OP_MENU_SELECTABLE_RECIPES} ordered
 *       {@link StonecutterMenu#getVisibleRecipes()} output snapshot.</li>
 * </ul>
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}; never referenced on
 * dedicated servers and uses zero reflection.
 */
public final class Mc264EmiMenu {
    /** Sentinel returned in the 4-byte response header when a query has no level or unknown tab. */
    static final int TAB_ABSENT = -1;

    private static final int EFFECTS_MIN_SPACE = 32;
    private static final int EFFECTS_FULL_SPACE = 120;
    private static final int EFFECTS_TEXT_X_OFFSET = 32;
    private static final int EFFECTS_SPACING = 7;
    private static final int EFFECTS_CARD_HEIGHT = 32;
    private static final int EFFECTS_DEFAULT_STEP = 33;
    private static final int EFFECTS_MAX_UNCOMPRESSED = 5;
    private static final int EFFECTS_COMPRESSED_SPAN = 132;

    private static final class SnapshotEntry {
        final long itemHash;
        final long tabHash;
        final DataComponentPatch patch;
        int cachedMetaId;

        SnapshotEntry(long itemHash, long tabHash, DataComponentPatch patch) {
            this.itemHash = itemHash;
            this.tabHash = tabHash;
            this.patch = patch;
            this.cachedMetaId = ComponentInternBridge.META_ID_EMPTY;
        }
    }

    private static final class TabSnapshotCache {
        final FeatureFlagSet features;
        final WeakReference<HolderLookup.Provider> holders;
        final long resetEpoch;
        final long overrideEpoch;
        final boolean hasOp;
        final Map<Long, List<SnapshotEntry>> byTabHash = new HashMap<>();

        TabSnapshotCache(
            FeatureFlagSet features,
            HolderLookup.Provider holders,
            long resetEpoch,
            long overrideEpoch,
            boolean hasOp
        ) {
            this.features = features;
            this.holders = new WeakReference<>(holders);
            this.resetEpoch = resetEpoch;
            this.overrideEpoch = overrideEpoch;
            this.hasOp = hasOp;
        }

        boolean matches(
            FeatureFlagSet f,
            HolderLookup.Provider h,
            long rEpoch,
            long oEpoch,
            boolean op
        ) {
            return this.resetEpoch == rEpoch
                && this.overrideEpoch == oEpoch
                && this.hasOp == op
                && this.holders.get() == h
                && Objects.equals(this.features, f);
        }
    }

    private static final class SearchSyncKey {
        final WeakReference<SessionSearchTrees> trees;
        final FeatureFlagSet features;
        final WeakReference<HolderLookup.Provider> holders;
        final long resetEpoch;
        final long overrideEpoch;
        final boolean hasOp;

        SearchSyncKey(
            SessionSearchTrees trees,
            FeatureFlagSet features,
            HolderLookup.Provider holders,
            long resetEpoch,
            long overrideEpoch,
            boolean hasOp
        ) {
            this.trees = new WeakReference<>(trees);
            this.features = features;
            this.holders = new WeakReference<>(holders);
            this.resetEpoch = resetEpoch;
            this.overrideEpoch = overrideEpoch;
            this.hasOp = hasOp;
        }

        boolean matches(
            SessionSearchTrees t,
            FeatureFlagSet f,
            HolderLookup.Provider h,
            long rEpoch,
            long oEpoch,
            boolean op
        ) {
            return this.resetEpoch == rEpoch
                && this.overrideEpoch == oEpoch
                && this.hasOp == op
                && this.trees.get() == t
                && this.holders.get() == h
                && Objects.equals(this.features, f);
        }
    }

    private static TabSnapshotCache cachedTabs;
    private static SearchSyncKey lastSyncedSearch;

    private Mc264EmiMenu() {}

    /** Clears cached creative-tab snapshots and search-tree sync state on disconnect, reload, or pack swap. */
    static void reset() {
        cachedTabs = null;
        lastSyncedSearch = null;
    }

    /** Clears the deduplication key so the next creative-tab rebuild refreshes {@link SessionSearchTrees}. */
    static void invalidateSearchTreeSync() {
        lastSyncedSearch = null;
    }

    /**
     * {@code HEAD_VETO} on {@code RecipeBookComponent.toggleVisibility()}.
     * Dispatches {@link ScreenMetaCodec#EVENT_RECIPE_BOOK_TOGGLE} on
     * {@link HostAbi#HOOK_SCREEN_LIFECYCLE}. If cancelled, closes an already-visible recipe book,
     * updates {@link AbstractRecipeBookScreen#updateScreenPositions()}, and returns {@code true}
     * to skip vanilla's toggle.
     */
    public static boolean onRecipeBookToggle(RecipeBookComponent<?> component) {
        if (component == null) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.runtimeInstance();
        if (rt == null || !rt.isInitialized() || (rt.activeHooksMask() & HostAbi.HOOK_SCREEN_LIFECYCLE) == 0L) {
            return false;
        }
        Minecraft mc = ad.clientInstance();
        if (mc == null || !mc.isSameThread()) {
            return false;
        }
        Screen screen = mc.gui != null ? mc.gui.screen() : null;
        boolean inWorld = mc.level != null;
        boolean wasOpen = component.isVisible();
        int flags = (inWorld ? ScreenMetaCodec.EV_IN_WORLD : 0)
            | (screen != null && screen.isPauseScreen() ? ScreenMetaCodec.EV_PAUSES : 0)
            | (wasOpen ? ScreenMetaCodec.EV_RECIPE_BOOK_OPEN : 0);
        int w = screen != null ? screen.width : 0;
        int h = screen != null ? screen.height : 0;
        long classHash = screen != null ? Xxh64.hash(screen.getClass().getName()) : 0L;
        ScreenMetaCodec.LifecycleResult res = rt.dispatchScreenLifecycle(
            ScreenMetaCodec.EVENT_RECIPE_BOOK_TOGGLE,
            ScreenMetaCodec.KIND_OTHER,
            flags,
            w,
            h,
            classHash,
            0L,
            0L
        );
        if ((res.outFlags() & HostAbi.OUT_CANCEL_EVENT) == 0) {
            return false;
        }
        if (component.isVisible()) {
            component.setVisible(false);
            if (screen instanceof AbstractRecipeBookScreen<?> arbs) {
                arbs.updateScreenPositions();
            }
        }
        return true;
    }

    /** Finds the {@link RecipeBookComponent} registered on an {@link AbstractRecipeBookScreen}. */
    static RecipeBookComponent<?> findRecipeBook(AbstractContainerScreen<?> screen) {
        if (!(screen instanceof AbstractRecipeBookScreen<?>)) {
            return null;
        }
        for (GuiEventListener child : screen.children()) {
            if (child instanceof RecipeBookComponent<?> rb) {
                return rb;
            }
        }
        return null;
    }

    /**
     * Computes {@link MenuScreenCodec#SCREEN_FLAG_RECIPE_BOOK_OPEN} and
     * {@link MenuScreenCodec#SCREEN_FLAG_EFFECTS_VISIBLE} for {@code screen}, and when
     * {@code exclOut} is non-null writes up to {@link MenuScreenCodec#MMX1_MAX_RECTS}
     * {@code (x, y, w, h)} float quads starting at {@code exclOut[0]} and returns the rect count
     * in {@code rectCountOut[0]}.
     */
    static int computeScreenFlagsAndExclusions(
        Minecraft mc,
        HostCoreRuntime runtime,
        AbstractContainerScreen<?> screen,
        int leftPos,
        int topPos,
        int imageWidth,
        float[] exclOut,
        int[] rectCountOut
    ) {
        int flags = 0;
        int count = 0;
        RecipeBookComponent<?> rb = findRecipeBook(screen);
        if (rb != null && rb.isVisible()) {
            flags |= MenuScreenCodec.SCREEN_FLAG_RECIPE_BOOK_OPEN;
            if (exclOut != null) {
                int rw = rb.getWidth();
                int rh = rb.getHeight();
                if (rw > 0 && rh > 0) {
                    count = pushRect(exclOut, count, rb.getX(), rb.getY(), rw, rh);
                }
                for (GuiEventListener child : rb.children()) {
                    if (child instanceof TabNavigationBar tb && tb.isVisible()) {
                        int tw = tb.getWidth();
                        int th = tb.getHeight();
                        if (tw > 0 && th > 0) {
                            count = pushRect(exclOut, count, tb.getX(), tb.getY(), tw, th);
                        }
                        break;
                    }
                }
            }
        }

        boolean suppressed = runtime != null
            && (runtime.hudSuppressMask() & HudPhaseCodec.SUPPRESS_INVENTORY_EFFECTS) != 0;
        if (!suppressed && mc != null && mc.player != null && screen.showsActiveEffects()) {
            Collection<MobEffectInstance> effects = mc.player.getActiveEffects();
            int x = leftPos + imageWidth + 2;
            int avail = screen.width - x;
            if (effects != null && !effects.isEmpty() && avail >= EFFECTS_MIN_SPACE) {
                flags |= MenuScreenCodec.SCREEN_FLAG_EFFECTS_VISIBLE;
                if (exclOut != null) {
                    int[] rect = computeEffectsRect(mc, screen.getFont(), effects, x, topPos, avail);
                    if (rect != null) {
                        count = pushRect(exclOut, count, rect[0], rect[1], rect[2], rect[3]);
                    }
                }
            }
        }
        if (rectCountOut != null && rectCountOut.length > 0) {
            rectCountOut[0] = count;
        }
        return flags;
    }

    /**
     * Computes the exact bounding {@code [x, y, w, h]} of vanilla {@code EffectsInInventory}
     * cards for {@code avail >= 32} and non-empty {@code effects}.
     */
    static int[] computeEffectsRect(
        Minecraft mc,
        Font font,
        Collection<MobEffectInstance> effects,
        int x,
        int topPos,
        int avail
    ) {
        if (effects == null || effects.isEmpty() || avail < EFFECTS_MIN_SPACE) {
            return null;
        }
        int maxW = avail >= EFFECTS_FULL_SPACE ? avail - EFFECTS_SPACING : EFFECTS_MIN_SPACE;
        int n = effects.size();
        int step = n > EFFECTS_MAX_UNCOMPRESSED ? EFFECTS_COMPRESSED_SPAN / (n - 1) : EFFECTS_DEFAULT_STEP;
        int totalH = (n - 1) * step + EFFECTS_CARD_HEIGHT;
        int width = EFFECTS_MIN_SPACE;
        if (maxW > EFFECTS_MIN_SPACE && font != null) {
            float tickRate = (mc != null && mc.level != null) ? mc.level.tickRateManager().tickrate() : 20.0f;
            for (MobEffectInstance inst : effects) {
                if (inst == null) {
                    continue;
                }
                Component name = formatEffectName(inst);
                Component dur = MobEffectUtil.formatDuration(inst, 1.0f, tickRate);
                int nw = EFFECTS_TEXT_X_OFFSET + font.width(name) + EFFECTS_SPACING;
                int dw = EFFECTS_TEXT_X_OFFSET + font.width(dur) + EFFECTS_SPACING;
                int cw = Math.min(maxW, Math.max(nw, dw));
                if (cw > width) {
                    width = cw;
                }
            }
        }
        return new int[] { x, topPos, width, totalH };
    }

    /** Computes the vanilla {@code EffectsInInventory} vertical bounding height (for unit tests). */
    static int computeEffectsHeight(int effectCount) {
        if (effectCount <= 0) {
            return 0;
        }
        int step = effectCount > EFFECTS_MAX_UNCOMPRESSED
            ? EFFECTS_COMPRESSED_SPAN / (effectCount - 1)
            : EFFECTS_DEFAULT_STEP;
        return (effectCount - 1) * step + EFFECTS_CARD_HEIGHT;
    }

    private static Component formatEffectName(MobEffectInstance inst) {
        MutableComponent name = inst.getEffect().value().getDisplayName().copy();
        int amp = inst.getAmplifier();
        if (amp >= 1 && amp <= 9) {
            name.append(CommonComponents.SPACE)
                .append(Component.translatable("enchantment.level." + (amp + 1)));
        }
        return name;
    }

    private static int pushRect(float[] out, int count, int x, int y, int w, int h) {
        if (count >= MenuScreenCodec.MMX1_MAX_RECTS || w <= 0 || h <= 0) {
            return count;
        }
        int base = count * 4;
        out[base] = x;
        out[base + 1] = y;
        out[base + 2] = w;
        out[base + 3] = h;
        return count + 1;
    }

    private static boolean playerHasOperatorTab(Minecraft mc) {
        return mc != null
            && mc.player != null
            && mc.player.canUseGameMasterBlocks()
            && mc.options != null
            && Boolean.TRUE.equals(mc.options.operatorItemsTab().get());
    }

    /** Returns the active connection's {@link SessionSearchTrees}, or {@code null} if unavailable. */
    static SessionSearchTrees searchTreesOf(Minecraft mc) {
        if (mc == null) {
            return null;
        }
        ClientPacketListener conn = mc.getConnection();
        return conn != null ? conn.searchTrees() : null;
    }

    /**
     * Updates {@code searchTrees} (both tooltip/name and tag trees) from the current
     * {@link CreativeModeTabs#searchTab()} display items, mirroring vanilla
     * {@code CreativeModeInventoryScreen.tryRebuildTabContents}.
     */
    static boolean syncCreativeSearchTrees(SessionSearchTrees searchTrees, HolderLookup.Provider holders) {
        if (searchTrees == null || holders == null) {
            return false;
        }
        CreativeModeTab search = CreativeModeTabs.searchTab();
        if (search == null) {
            return false;
        }
        Collection<ItemStack> display = search.getDisplayItems();
        List<ItemStack> items = display != null ? List.copyOf(display) : List.of();
        searchTrees.updateCreativeTooltips(holders, items);
        searchTrees.updateCreativeTags(items);
        return true;
    }

    /**
     * Completes a render-thread {@link CreativeModeTabs#tryRebuildTabContents} call that requested
     * {@code hasPermissions = true}: restores {@code hasPermissions = false} when {@code !hasOp},
     * and keeps the active connection's {@link SessionSearchTrees} aligned with
     * {@code CreativeModeTabs.CACHED_PARAMETERS}.
     *
     * <p>Vanilla {@code CreativeModeInventoryScreen.tryRebuildTabContents} only updates
     * {@link SessionSearchTrees} when {@code CreativeModeTabs.tryRebuildTabContents} returns
     * {@code true}. Warming {@code CACHED_PARAMETERS} here without syncing {@code searchTrees}
     * leaves both creative search trees at {@code SearchTree.empty()}. When no
     * {@link SessionSearchTrees} is available yet or a rebuild or sync throws, this clears
     * {@code CACHED_PARAMETERS} via {@link MarrowCreativeReset#resetTabsCache()} so the next
     * creative inventory open rebuilds and populates the trees.
     */
    static void finishCreativeTabRebuild(
        SessionSearchTrees searchTrees,
        FeatureFlagSet features,
        boolean hasOp,
        HolderLookup.Provider holders,
        boolean rebuilt,
        boolean rebuildFailed,
        long resetEpochBefore
    ) {
        if (rebuildFailed) {
            // CreativeModeTabs.tryRebuildTabContents assigns CACHED_PARAMETERS before
            // buildAllTabContents runs, so clear it after a failed rebuild.
            lastSyncedSearch = null;
            MarrowCreativeReset.resetTabsCache();
            return;
        }
        if (rebuilt && !hasOp) {
            try {
                CreativeModeTabs.tryRebuildTabContents(features, false, holders);
            } catch (RuntimeException ignored) {
                lastSyncedSearch = null;
                MarrowCreativeReset.resetTabsCache();
                return;
            }
        }
        // When !rebuilt && !hasOp, CACHED_PARAMETERS still holds hasPermissions = true. Leave it
        // for CreativeModeInventoryScreen to rebuild with false instead of indexing operator-only
        // items into a non-operator session's search tree.
        if (!rebuilt && !hasOp) {
            return;
        }
        long resetEpoch = MarrowCreativeReset.tabsResetEpoch();
        long overrideEpoch = Mc264CreativeVariants.overrideEpoch();
        boolean cacheStable = resetEpoch == resetEpochBefore;
        SearchSyncKey prev = lastSyncedSearch;
        if (cacheStable && searchTrees != null && prev != null
            && prev.matches(searchTrees, features, holders, resetEpoch, overrideEpoch, hasOp)) {
            return;
        }
        try {
            if (syncCreativeSearchTrees(searchTrees, holders)) {
                lastSyncedSearch = cacheStable
                    ? new SearchSyncKey(searchTrees, features, holders, resetEpoch, overrideEpoch, hasOp)
                    : null;
            } else if (rebuilt) {
                lastSyncedSearch = null;
                MarrowCreativeReset.resetTabsCache();
            }
        } catch (RuntimeException ignored) {
            lastSyncedSearch = null;
            MarrowCreativeReset.resetTabsCache();
        }
    }

    /**
     * Builds the client {@code VCAT} snapshot after ensuring {@link CreativeModeTabs} contents are
     * populated for the loaded {@code mc.level}, restoring the player's operator-tab setting and
     * syncing {@link SessionSearchTrees} when rebuilt. Returns {@code null} when components or tags
     * are not yet bound so the caller retries.
     */
    static Mc264VanillaCatalog.VcatBuild buildClientVcat(Minecraft mc) {
        if (mc == null || !mc.isSameThread() || mc.level == null) {
            return null;
        }
        FeatureFlagSet features = mc.level.enabledFeatures();
        HolderLookup.Provider holders = mc.level.registryAccess();
        boolean hasOp = playerHasOperatorTab(mc);
        long resetEpochBefore = MarrowCreativeReset.tabsResetEpoch();
        boolean rebuilt = false;
        boolean rebuildFailed = false;
        try {
            try {
                rebuilt = CreativeModeTabs.tryRebuildTabContents(features, true, holders);
            } catch (RuntimeException ex) {
                rebuildFailed = true;
                throw ex;
            }
            return Mc264VanillaCatalog.buildVcatWithSnapshot();
        } catch (RuntimeException ex) {
            String msg = ex.getMessage();
            if (msg != null && (msg.contains("Components not bound") || msg.contains("Unbound"))) {
                return null;
            }
            return Mc264VanillaCatalog.buildVcatWithSnapshot();
        } finally {
            finishCreativeTabRebuild(
                searchTreesOf(mc), features, hasOp, holders, rebuilt, rebuildFailed, resetEpochBefore);
        }
    }

    /**
     * Handles {@link HostQueryCodec#OP_CREATIVE_TAB_STACKS}.
     * Request (16 B LE): {@code (tab_hash: u64, offset: u32, max_count: u32)}.
     * Response: 4-byte LE {@code total: i32} ({@code -1} if unavailable or unknown tab) followed by
     * {@code n} 20-byte LE {@code (item_hash: u64, meta_id: u32, tab_hash: u64)} records.
     */
    static long handleCreativeTabStacks(byte[] in, byte[] out) {
        if (in == null || in.length != 16 || out == null || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        Minecraft mc = Minecraft.getInstance();
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (mc == null || !mc.isSameThread() || mc.level == null || ad == null) {
            PlayerOpsCodec.putLe32(out, 0, TAB_ABSENT);
            return 4L;
        }
        long tabHash = PlayerOpsCodec.le64(in, 0);
        long offset = Integer.toUnsignedLong(PlayerOpsCodec.le32(in, 8));
        int wantRaw = PlayerOpsCodec.le32(in, 12);
        if (wantRaw < 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        List<SnapshotEntry> entries = getOrBuildTabSnapshot(mc, tabHash);
        if (entries == null) {
            PlayerOpsCodec.putLe32(out, 0, TAB_ABSENT);
            return 4L;
        }
        int total = entries.size();
        PlayerOpsCodec.putLe32(out, 0, total);
        if (offset >= total || wantRaw == 0) {
            return 4L;
        }
        int fit = (out.length - 4) / HostQueryCodec.CREATIVE_TAB_ENTRY_BYTES;
        int cap = Math.min(wantRaw, Math.min(fit, HostQueryCodec.CREATIVE_TAB_STACKS_MAX_PAGE));
        int start = (int) offset;
        int n = Math.min(total - start, cap);
        if (n <= 0) {
            return 4L;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        ComponentInternBridge bridge = rt != null ? rt.componentBridge() : null;
        Mc264ItemComponents ic = ad.itemComponents();
        Mc264StackSerializer ser = ad.stackSerializer();
        for (int i = 0; i < n; i++) {
            SnapshotEntry e = entries.get(start + i);
            int metaId = resolveEntryMetaId(e, bridge, ic, ser);
            int off = 4 + i * HostQueryCodec.CREATIVE_TAB_ENTRY_BYTES;
            PlayerOpsCodec.putLe64(out, off, e.itemHash);
            PlayerOpsCodec.putLe32(out, off + 8, metaId);
            PlayerOpsCodec.putLe64(out, off + 12, e.tabHash);
        }
        return 4L + (long) n * HostQueryCodec.CREATIVE_TAB_ENTRY_BYTES;
    }

    private static int resolveEntryMetaId(
        SnapshotEntry e,
        ComponentInternBridge bridge,
        Mc264ItemComponents ic,
        Mc264StackSerializer ser
    ) {
        if (e.patch == null || e.patch.isEmpty() || bridge == null || ic == null || ser == null) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        int cur = e.cachedMetaId;
        if (cur != ComponentInternBridge.META_ID_EMPTY
            && cur != ComponentInternBridge.META_ID_INVALID
            && bridge.lookupBytes(cur) != null) {
            return cur;
        }
        try {
            byte[] mcp1 = ser.encodePatch(e.patch);
            int id = ic.internClientPatch(mcp1);
            if (id == ComponentInternBridge.META_ID_INVALID) {
                return ComponentInternBridge.META_ID_EMPTY;
            }
            e.cachedMetaId = id;
            return id;
        } catch (RuntimeException ex) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
    }

    private static List<SnapshotEntry> getOrBuildTabSnapshot(Minecraft mc, long tabHash) {
        FeatureFlagSet features = mc.level.enabledFeatures();
        HolderLookup.Provider holders = mc.level.registryAccess();
        long resetEpoch = MarrowCreativeReset.tabsResetEpoch();
        long overrideEpoch = Mc264CreativeVariants.overrideEpoch();
        boolean hasOp = playerHasOperatorTab(mc);
        TabSnapshotCache cache = cachedTabs;
        if (cache == null || !cache.matches(features, holders, resetEpoch, overrideEpoch, hasOp)) {
            cache = new TabSnapshotCache(features, holders, resetEpoch, overrideEpoch, hasOp);
            cachedTabs = cache;
        }
        Long key = Long.valueOf(tabHash);
        List<SnapshotEntry> hit = cache.byTabHash.get(key);
        if (hit != null) {
            return hit;
        }
        boolean rebuilt = false;
        boolean rebuildFailed = false;
        try {
            try {
                rebuilt = CreativeModeTabs.tryRebuildTabContents(features, true, holders);
            } catch (RuntimeException ex) {
                rebuildFailed = true;
                throw ex;
            }
            List<SnapshotEntry> built = buildTabEntries(tabHash);
            if (built != null) {
                cache.byTabHash.put(key, built);
            }
            return built;
        } catch (RuntimeException ex) {
            return null;
        } finally {
            finishCreativeTabRebuild(
                searchTreesOf(mc), features, hasOp, holders, rebuilt, rebuildFailed, resetEpoch);
        }
    }

    private static List<SnapshotEntry> buildTabEntries(long tabHash) {
        if (tabHash == 0L) {
            CreativeModeTab search = CreativeModeTabs.searchTab();
            if (search == null) {
                return null;
            }
            Identifier searchId = BuiltInRegistries.CREATIVE_MODE_TAB.getKey(search);
            long searchHash = searchId != null ? Xxh64.hash(searchId.toString()) : 0L;
            Map<Mc264ServerMenu.StackKey, Long> ownerExact = new HashMap<>(2048);
            IdentityHashMap<Item, Long> ownerByItem = new IdentityHashMap<>(2048);
            for (CreativeModeTab tab : CreativeModeTabs.allTabs()) {
                if (tab == null || tab == search) {
                    continue;
                }
                Identifier tid = BuiltInRegistries.CREATIVE_MODE_TAB.getKey(tab);
                if (tid == null || "search".equals(tid.getPath())) {
                    continue;
                }
                Collection<ItemStack> shown = tab.getDisplayItems();
                if (shown == null || shown.isEmpty()) {
                    continue;
                }
                Long th = Long.valueOf(Xxh64.hash(tid.toString()));
                for (ItemStack st : shown) {
                    if (st == null || st.isEmpty()) {
                        continue;
                    }
                    ownerExact.putIfAbsent(new Mc264ServerMenu.StackKey(st.copyWithCount(1)), th);
                    ownerByItem.putIfAbsent(st.getItem(), th);
                }
            }
            Collection<ItemStack> items = search.getDisplayItems();
            if (items == null || items.isEmpty()) {
                items = search.getSearchTabDisplayItems();
            }
            return collectEntries(items, searchHash, ownerExact, ownerByItem);
        }

        CreativeModeTab target = null;
        for (CreativeModeTab tab : CreativeModeTabs.allTabs()) {
            if (tab == null) {
                continue;
            }
            Identifier tid = BuiltInRegistries.CREATIVE_MODE_TAB.getKey(tab);
            if (tid != null && Xxh64.hash(tid.toString()) == tabHash) {
                target = tab;
                break;
            }
        }
        if (target == null) {
            return null;
        }
        return collectEntries(target.getDisplayItems(), tabHash, null, null);
    }

    private static List<SnapshotEntry> collectEntries(
        Collection<ItemStack> items,
        long defaultTabHash,
        Map<Mc264ServerMenu.StackKey, Long> ownerExact,
        IdentityHashMap<Item, Long> ownerByItem
    ) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        ArrayList<SnapshotEntry> out = new ArrayList<>(items.size());
        for (ItemStack st : items) {
            if (st == null || st.isEmpty() || st.getItem() == Items.AIR) {
                continue;
            }
            Identifier iid = BuiltInRegistries.ITEM.getKey(st.getItem());
            if (iid == null) {
                continue;
            }
            long itemHash = Xxh64.hash(iid.toString());
            long owner = defaultTabHash;
            if (ownerExact != null) {
                Long hit = ownerExact.get(new Mc264ServerMenu.StackKey(st));
                if (hit == null && ownerByItem != null) {
                    hit = ownerByItem.get(st.getItem());
                }
                if (hit != null) {
                    owner = hit.longValue();
                }
            }
            DataComponentPatch patch = st.getComponentsPatch();
            out.add(new SnapshotEntry(itemHash, owner, patch.isEmpty() ? null : patch));
        }
        return out;
    }

    /**
     * Handles {@link HostQueryCodec#OP_COMPONENT_INTERN_SNBT_CLIENT}.
     * Request (12 + snbtLen B LE): {@code (base_meta_id: u32, kind: u8, pad: [u8; 3], snbt_len: u32, snbt)}.
     * Response (4 B LE): interned {@code meta_id} or {@link ComponentInternBridge#META_ID_INVALID}.
     */
    static long handleComponentInternSnbtClient(byte[] in, byte[] out) {
        if (in == null || in.length < 12 || out == null || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int baseMetaId = PlayerOpsCodec.le32(in, 0);
        int kind = in[4] & 0xFF;
        int snbtLen = PlayerOpsCodec.le32(in, 8);
        if (in[5] != 0 || in[6] != 0 || in[7] != 0
            || baseMetaId == ComponentInternBridge.META_ID_INVALID
            || (kind != PlayerOpsCodec.SNBT_ITEM_CUSTOM_DATA && kind != PlayerOpsCodec.SNBT_ITEM_COMPONENTS)
            || snbtLen < 0 || snbtLen > PlayerOpsCodec.SNBT_MAX_BYTES
            || 12 + snbtLen != in.length) {
            PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
            return 4L;
        }
        Minecraft mc = Minecraft.getInstance();
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (mc == null || !mc.isSameThread() || mc.level == null || ad == null) {
            PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
            return 4L;
        }
        int id = internSnbtClient(mc.level.registryAccess(), ad.stackSerializer(), ad.itemComponents(),
            baseMetaId, kind, in, 12, snbtLen);
        PlayerOpsCodec.putLe32(out, 0, id);
        return 4L;
    }

    /** Package-private for deterministic unit tests without a live {@link Minecraft} window. */
    static int internSnbtClient(
        HolderLookup.Provider registries,
        Mc264StackSerializer serializer,
        Mc264ItemComponents itemComponents,
        int baseMetaId,
        int kind,
        byte[] buf,
        int off,
        int len
    ) {
        if (registries == null || serializer == null || itemComponents == null
            || baseMetaId == ComponentInternBridge.META_ID_INVALID) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        DataComponentPatch patch = Mc264WorldOps.parseComponentPatchSnbt(registries, kind, buf, off, len);
        if (patch == null) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (patch.isEmpty()) {
            return baseMetaId;
        }
        byte[] overlay;
        try {
            overlay = serializer.encodePatch(patch);
        } catch (RuntimeException ex) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (overlay == null || overlay.length > HostQueryCodec.CLIENT_INTERN_MAX_BYTES) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        return itemComponents.mergeAndInternClient(baseMetaId, overlay);
    }

    /**
     * Handles {@link HostQueryCodec#OP_MENU_SELECTABLE_RECIPES}.
     * Request (4 B LE): {@code max_count: u32}.
     * Response: 4-byte LE {@code total: u32} followed by {@code n} 16-byte LE
     * {@code (result_hash: u64, result_count: u32, flags: u32)} records.
     */
    static long handleMenuSelectableRecipes(byte[] in, byte[] out) {
        if (in == null || in.length != 4 || out == null || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int wantRaw = PlayerOpsCodec.le32(in, 0);
        if (wantRaw < 0) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || !mc.isSameThread() || mc.level == null || mc.gui == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4L;
        }
        Screen s = mc.gui.screen();
        if (!(s instanceof AbstractContainerScreen<?> acs)) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4L;
        }
        AbstractContainerMenu menu = acs.getMenu();
        if (!(menu instanceof StonecutterMenu scm)) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4L;
        }
        SelectableRecipe.SingleInputSet<StonecutterRecipe> visible = scm.getVisibleRecipes();
        List<SelectableRecipe.SingleInputEntry<StonecutterRecipe>> entries =
            visible != null ? visible.entries() : List.of();
        int total = Math.min(entries.size(), HostQueryCodec.SELECTABLE_RECIPES_MAX);
        PlayerOpsCodec.putLe32(out, 0, total);
        int fit = (out.length - 4) / HostQueryCodec.SELECTABLE_RECIPE_BYTES;
        int n = Math.min(total, Math.min(wantRaw, fit));
        if (n <= 0) {
            return 4L;
        }
        int selected = scm.getSelectedRecipeIndex();
        ContextMap ctx = SlotDisplayContext.fromLevel(mc.level);
        for (int i = 0; i < n; i++) {
            SelectableRecipe.SingleInputEntry<StonecutterRecipe> entry = entries.get(i);
            ItemStack res = ItemStack.EMPTY;
            if (entry != null && entry.recipe() != null && entry.recipe().optionDisplay() != null) {
                try {
                    ItemStack resolved = entry.recipe().optionDisplay().resolveForFirstStack(ctx);
                    if (resolved != null) {
                        res = resolved;
                    }
                } catch (RuntimeException ignored) {
                    res = ItemStack.EMPTY;
                }
            }
            long resultHash = 0L;
            int resultCount = 0;
            if (!res.isEmpty() && res.getItem() != Items.AIR) {
                Identifier id = BuiltInRegistries.ITEM.getKey(res.getItem());
                if (id != null) {
                    resultHash = Xxh64.hash(id.toString());
                    resultCount = res.getCount();
                }
            }
            int flags = (i == selected) ? HostQueryCodec.SELECTABLE_RECIPE_FLAG_SELECTED : 0;
            int off = 4 + i * HostQueryCodec.SELECTABLE_RECIPE_BYTES;
            PlayerOpsCodec.putLe64(out, off, resultHash);
            PlayerOpsCodec.putLe32(out, off + 8, resultCount);
            PlayerOpsCodec.putLe32(out, off + 12, flags);
        }
        return 4L + (long) n * HostQueryCodec.SELECTABLE_RECIPE_BYTES;
    }
}
