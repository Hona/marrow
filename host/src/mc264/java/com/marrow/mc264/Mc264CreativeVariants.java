package com.marrow.mc264;

import com.marrow.bridge.MarrowCreativeReset;
import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.LongFunction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Per-mod-slot component-bearing {@link ItemStack} variant overrides and dynamic icons for
 * Marrow-registered {@link CreativeModeTab}s ({@code Ui.creative_tab_set_stacks}).
 *
 * <p>Dedicated-server-safe: imports zero {@code net.minecraft.client.*} classes because
 * {@link CreativeModeTab} is patched in {@code Mc264Hooks.COMMON_HOOKS}. On dedicated servers,
 * {@link #hasAnyOverrides} stays {@code false} and every hook returns in one volatile read.
 *
 * <p>Each entry snapshots its decoded {@link ItemStack} (and raw canonical {@code MCP1} bytes when
 * registered before item holder components are bound or a {@code StackSerializer} is attached) so
 * later LRU eviction of a transient {@code meta_id} never invalidates a creative-tab entry or icon.
 */
public final class Mc264CreativeVariants {
    private static final String DIAG_CODE = "CREATIVE_TAB_META";
    private static final int MAX_OVERRIDES_TOTAL = 256;

    /** One pinned creative-tab entry or icon snapshot. */
    static final class StackEntry {
        final Item item;
        final long itemHash;
        final int metaId;
        final byte[] mcp1Snapshot;
        final int flags;
        volatile ItemStack cached;

        StackEntry(Item item, long itemHash, int metaId, byte[] mcp1Snapshot, int flags, ItemStack cached) {
            this.item = item;
            this.itemHash = itemHash;
            this.metaId = metaId;
            this.mcp1Snapshot = mcp1Snapshot;
            this.flags = flags;
            this.cached = cached;
        }

        ItemStack resolve(Mc264Adapter ad) {
            ItemStack cur = this.cached;
            if (cur != null) {
                return cur;
            }
            if (!areItemComponentsBound(item)) {
                return null;
            }
            if (mcp1Snapshot == null || mcp1Snapshot.length == 0) {
                ItemStack bare = new ItemStack(item, 1);
                this.cached = bare;
                return bare;
            }
            if (ad == null) {
                return null;
            }
            HostCoreRuntime rt = ad.hostRuntime();
            ComponentInternBridge.StackSerializer<?> ser = rt != null ? rt.componentSerializer() : null;
            if (ser == null) {
                return null;
            }
            Object decoded = ser instanceof Mc264StackSerializer mc264Ser
                ? mc264Ser.decodeStack(item, 1, metaId, mcp1Snapshot)
                : ser.decodeStack(itemHash, 1, metaId, mcp1Snapshot);
            if (decoded instanceof ItemStack st && !st.isEmpty()) {
                st.setCount(1);
                this.cached = st;
                return st;
            }
            return null;
        }
    }

    /** Immutable override snapshot for one Marrow-registered {@link CreativeModeTab}. */
    static final class TabOverride {
        final int ownerSlot;
        final long tabHash;
        final boolean replaceBase;
        final StackEntry icon;
        final List<StackEntry> stacks;

        TabOverride(int ownerSlot, long tabHash, boolean replaceBase, StackEntry icon, List<StackEntry> stacks) {
            this.ownerSlot = ownerSlot;
            this.tabHash = tabHash;
            this.replaceBase = replaceBase;
            this.icon = icon;
            this.stacks = stacks;
        }
    }

    private static final Object LOCK = new Object();
    private static final ConcurrentHashMap<CreativeModeTab, TabOverride> BY_TAB = new ConcurrentHashMap<>();
    private static volatile boolean hasAnyOverrides;
    private static final java.util.concurrent.atomic.AtomicLong OVERRIDE_EPOCH = new java.util.concurrent.atomic.AtomicLong();

    private Mc264CreativeVariants() {}

    /**
     * {@code HEAD_OVERRIDE_REF} hook on {@link CreativeModeTab#getIconItem()}.
     * Returns the overridden icon {@link ItemStack}, or {@code null} to keep vanilla behavior.
     */
    public static ItemStack overrideIconItem(CreativeModeTab tab) {
        if (!hasAnyOverrides || tab == null) {
            return null;
        }
        TabOverride ov = BY_TAB.get(tab);
        if (ov == null || ov.icon == null) {
            return null;
        }
        ItemStack icon = ov.icon.resolve(Mc264Adapter.activeAdapter());
        return (icon != null && !icon.isEmpty()) ? icon : null;
    }

    /** Returns {@code true} when {@code tab} currently has a variant override. */
    static boolean hasOverride(CreativeModeTab tab) {
        return hasAnyOverrides && tab != null && BY_TAB.containsKey(tab);
    }

    /** Returns {@code true} when {@code tab}'s override skips bare {@code MCNT} items. */
    static boolean shouldReplaceBase(CreativeModeTab tab) {
        if (!hasAnyOverrides || tab == null) {
            return false;
        }
        TabOverride ov = BY_TAB.get(tab);
        return ov != null && ov.replaceBase;
    }

    /**
     * Appends {@code tab}'s overridden variant stacks in exact caller order into {@code display}
     * and {@code search} (both are {@code ItemStackLinkedSet} instances created by vanilla
     * {@code CreativeModeTab.ItemDisplayBuilder}, preserving order and deduplicating by item and
     * components).
     */
    static void applyToTab(
        Mc264Adapter ad,
        CreativeModeTab tab,
        CreativeModeTab.ItemDisplayParameters params,
        Collection<ItemStack> display,
        Collection<ItemStack> search
    ) {
        if (!hasAnyOverrides || tab == null || params == null) {
            return;
        }
        TabOverride ov = BY_TAB.get(tab);
        if (ov == null || ov.stacks.isEmpty()) {
            return;
        }
        FeatureFlagSet features = params.enabledFeatures();
        boolean skippedUnbound = false;
        for (int i = 0, n = ov.stacks.size(); i < n; i++) {
            StackEntry entry = ov.stacks.get(i);
            if (entry.item == null || entry.item == Items.AIR || !entry.item.isEnabled(features)) {
                continue;
            }
            if (entry.cached == null && !areItemComponentsBound(entry.item)) {
                skippedUnbound = true;
                continue;
            }
            ItemStack resolved = entry.resolve(ad);
            if (resolved == null || resolved.isEmpty()) {
                continue;
            }
            boolean parentOnly = (entry.flags & ClientMediaCodec.CREATIVE_TAB_STACK_PARENT_ONLY) != 0;
            boolean searchOnly = (entry.flags & ClientMediaCodec.CREATIVE_TAB_STACK_SEARCH_ONLY) != 0;
            if (!searchOnly && display != null) {
                ItemStack copy = resolved.copy();
                copy.setCount(1);
                display.add(copy);
            }
            if (!parentOnly && search != null) {
                ItemStack copy = resolved.copy();
                copy.setCount(1);
                search.add(copy);
            }
        }
        if (skippedUnbound) {
            MarrowCreativeReset.resetTabsCache();
        }
    }

    /** Returns {@code true} when {@code namespace} may be modified by a mod with {@code allowed}. */
    static boolean isNamespaceAllowed(String namespace, Set<String> allowed) {
        if (namespace == null || namespace.isEmpty() || allowed == null || allowed.isEmpty()) {
            return false;
        }
        if ("minecraft".equals(namespace) || "marrow".equals(namespace)) {
            return false;
        }
        return allowed.contains(namespace);
    }

    /** Parses NUL-separated UTF-8 namespace strings from {@code buf[off .. off + len)}. */
    static Set<String> parseNamespaces(byte[] buf, int off, int len) {
        if (len <= 0) {
            return Collections.emptySet();
        }
        HashSet<String> out = new HashSet<>();
        int start = off;
        int end = off + len;
        for (int i = off; i <= end; i++) {
            if (i == end || buf[i] == 0) {
                if (i > start) {
                    String ns = new String(buf, start, i - start, StandardCharsets.UTF_8);
                    if (!ns.isEmpty() && !"minecraft".equals(ns) && !"marrow".equals(ns)) {
                        out.add(ns);
                    }
                }
                start = i + 1;
            }
        }
        return out;
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_CREATIVE_TAB_SET_STACKS}. */
    static int handleSyncSetStacks(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        return handleSyncSetStacks(
            ad, in, inLen, out, outCap,
            ad != null ? ad::registeredTabByHash : null,
            Mc264CreativeVariants::lookupTabKey
        );
    }

    private static Identifier lookupTabKey(CreativeModeTab tab) {
        return BuiltInRegistries.CREATIVE_MODE_TAB.getKey(tab);
    }

    static int handleSyncSetStacks(
        Mc264Adapter ad,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap,
        LongFunction<CreativeModeTab> tabLookup,
        Function<CreativeModeTab, Identifier> tabKeyLookup
    ) {
        if (in == null || inLen < ClientMediaCodec.CREATIVE_TAB_SYNC_HDR_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long tabHash = PlayerOpsCodec.le64(in, 4);
        long iconItemHash = PlayerOpsCodec.le64(in, 12);
        int iconMetaId = PlayerOpsCodec.le32(in, 20);
        int flags = PlayerOpsCodec.le32(in, 24);
        int stackCount = PlayerOpsCodec.le32(in, 28);
        int nsLen = PlayerOpsCodec.le32(in, 32);
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || (flags & ~ClientMediaCodec.CREATIVE_TAB_FLAG_MASK) != 0
            || stackCount < 0 || stackCount > ClientMediaCodec.MAX_CREATIVE_TAB_STACKS
            || nsLen < 0 || nsLen > ClientMediaCodec.MAX_CREATIVE_TAB_NS_BYTES) {
            return -1;
        }
        int expected = ClientMediaCodec.CREATIVE_TAB_SYNC_HDR_BYTES
            + nsLen
            + stackCount * ClientMediaCodec.CREATIVE_TAB_STACK_BYTES;
        if (inLen != expected) {
            return -1;
        }
        boolean clear = (flags & ClientMediaCodec.CREATIVE_TAB_FLAG_CLEAR) != 0;
        if (clear && tabHash == 0L) {
            clearSlot(modSlot);
            out[0] = 1;
            return 1;
        }
        if (tabHash == 0L || ad == null) {
            out[0] = 0;
            return 1;
        }
        CreativeModeTab tab = tabLookup != null ? tabLookup.apply(tabHash) : null;
        if (tab == null) {
            out[0] = 0;
            return 1;
        }
        Identifier tabKey = tabKeyLookup != null ? tabKeyLookup.apply(tab) : null;
        Set<String> allowedNs = parseNamespaces(in, ClientMediaCodec.CREATIVE_TAB_SYNC_HDR_BYTES, nsLen);
        if (tabKey == null || !isNamespaceAllowed(tabKey.getNamespace(), allowedNs)) {
            out[0] = 0;
            return 1;
        }
        if (clear) {
            boolean removed;
            synchronized (LOCK) {
                TabOverride prev = BY_TAB.get(tab);
                if (prev != null && prev.ownerSlot != modSlot) {
                    out[0] = 0;
                    return 1;
                }
                removed = BY_TAB.remove(tab) != null;
                hasAnyOverrides = !BY_TAB.isEmpty();
            }
            if (removed) {
                OVERRIDE_EPOCH.incrementAndGet();
                MarrowCreativeReset.resetTabsCache();
            }
            out[0] = 1;
            return 1;
        }
        if (iconItemHash != 0L && iconMetaId == ComponentInternBridge.META_ID_INVALID) {
            return -1;
        }
        int stacksOff = ClientMediaCodec.CREATIVE_TAB_SYNC_HDR_BYTES + nsLen;
        for (int i = 0; i < stackCount; i++) {
            int off = stacksOff + i * ClientMediaCodec.CREATIVE_TAB_STACK_BYTES;
            long ih = PlayerOpsCodec.le64(in, off);
            int mid = PlayerOpsCodec.le32(in, off + 8);
            int sf = PlayerOpsCodec.le32(in, off + 12);
            if (ih == 0L || mid == ComponentInternBridge.META_ID_INVALID || !ClientMediaCodec.isValidStackFlags(sf)) {
                return -1;
            }
        }
        StackEntry iconEntry = null;
        if (iconItemHash != 0L) {
            iconEntry = snapshotEntry(ad, iconItemHash, iconMetaId, 0);
        }
        ArrayList<StackEntry> entries = new ArrayList<>(stackCount);
        for (int i = 0; i < stackCount; i++) {
            int off = stacksOff + i * ClientMediaCodec.CREATIVE_TAB_STACK_BYTES;
            long ih = PlayerOpsCodec.le64(in, off);
            int mid = PlayerOpsCodec.le32(in, off + 8);
            int sf = PlayerOpsCodec.le32(in, off + 12);
            StackEntry entry = snapshotEntry(ad, ih, mid, sf);
            if (entry != null) {
                entries.add(entry);
            }
        }
        boolean replace = (flags & ClientMediaCodec.CREATIVE_TAB_FLAG_REPLACE) != 0;
        boolean ok = installOverride(tab, new TabOverride(modSlot, tabHash, replace, iconEntry, List.copyOf(entries)));
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    static boolean installOverride(CreativeModeTab tab, TabOverride ov) {
        if (tab == null || ov == null) {
            return false;
        }
        synchronized (LOCK) {
            TabOverride prev = BY_TAB.get(tab);
            if (prev != null && prev.ownerSlot != ov.ownerSlot) {
                return false;
            }
            if (prev == null && BY_TAB.size() >= MAX_OVERRIDES_TOTAL) {
                return false;
            }
            BY_TAB.put(tab, ov);
            hasAnyOverrides = true;
        }
        OVERRIDE_EPOCH.incrementAndGet();
        MarrowCreativeReset.resetTabsCache();
        return true;
    }

    /**
     * Returns {@code true} when {@code item}'s built-in registry holder is bound and has its
     * {@code DataComponentMap} attached. In Minecraft 26.4.1, {@code new ItemStack(item, count)}
     * calls {@code Holder.Reference.components()}, which throws
     * {@code NullPointerException: Components not bound yet} until
     * {@code DataComponentInitializers.PendingComponents.apply()} runs.
     */
    @SuppressWarnings("deprecation")
    static boolean areItemComponentsBound(Item item) {
        if (item == null || item == Items.AIR) {
            return false;
        }
        Holder.Reference<Item> ref = item.builtInRegistryHolder();
        return ref != null && ref.isBound() && ref.areComponentsBound();
    }

    static StackEntry snapshotEntry(Mc264Adapter ad, long itemHash, int metaId, int flags) {
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            return null;
        }
        boolean componentsBound = areItemComponentsBound(item);
        if (metaId == ComponentInternBridge.META_ID_EMPTY) {
            return new StackEntry(item, itemHash, metaId, null, flags,
                componentsBound ? new ItemStack(item, 1) : null);
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null) {
            return null;
        }
        byte[] raw = rt.componentBridge().lookupBytes(metaId);
        if (raw == null) {
            rt.diagnostics().warn(DIAG_CODE, "Skipping unknown interned metaId=0x" + Integer.toHexString(metaId));
            return null;
        }
        if (Arrays.equals(raw, ComponentInternBridge.emptyPatchBytes())) {
            return new StackEntry(item, itemHash, ComponentInternBridge.META_ID_EMPTY, null, flags,
                componentsBound ? new ItemStack(item, 1) : null);
        }
        byte[] snap = raw.clone();
        if (!componentsBound || rt.componentSerializer() == null) {
            // Early boot before item holder components bind or a serializer attaches: decode lazily on tab build.
            return new StackEntry(item, itemHash, metaId, snap, flags, null);
        }
        ItemStack built = ad.buildItemStack(item, itemHash, 1, metaId, DIAG_CODE);
        if (built == null || built.isEmpty()) {
            return null;
        }
        built.setCount(1);
        return new StackEntry(item, itemHash, metaId, snap, flags, built);
    }

    /** Thread-safely removes all overrides owned by {@code modSlot}. */
    static void clearSlot(int modSlot) {
        if (!hasAnyOverrides) {
            return;
        }
        boolean removed = false;
        synchronized (LOCK) {
            var it = BY_TAB.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<CreativeModeTab, TabOverride> e = it.next();
                if (e.getValue().ownerSlot == modSlot) {
                    it.remove();
                    removed = true;
                }
            }
            hasAnyOverrides = !BY_TAB.isEmpty();
        }
        if (removed) {
            OVERRIDE_EPOCH.incrementAndGet();
            MarrowCreativeReset.resetTabsCache();
        }
    }

    /** Thread-safely removes all overrides (disconnect, registry reset, or shutdown). */
    static void reset() {
        if (!hasAnyOverrides) {
            return;
        }
        boolean removed;
        synchronized (LOCK) {
            removed = !BY_TAB.isEmpty();
            BY_TAB.clear();
            hasAnyOverrides = false;
        }
        if (removed) {
            OVERRIDE_EPOCH.incrementAndGet();
            MarrowCreativeReset.resetTabsCache();
        }
    }

    /** Monotonic counter bumped whenever any override is installed, cleared, or reset. */
    static long overrideEpoch() {
        return OVERRIDE_EPOCH.get();
    }

    /** Returns the current number of overridden tabs (for tests). */
    static int overrideCount() {
        return BY_TAB.size();
    }
}
