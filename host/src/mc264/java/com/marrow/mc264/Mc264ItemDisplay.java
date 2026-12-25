package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDisplay;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import java.util.concurrent.ConcurrentHashMap;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.Container;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.util.StringUtil;
import net.minecraft.world.inventory.AnvilMenu;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.CustomData;

/**
 * Runtime helpers for {@code MITD} v1 custom item fill bars, dynamic {@code isFoil},
 * {@link ItemDef88#ITEM_NO_ANVIL} vetoing, and anchored multi-tab creative-tab placement.
 */
public final class Mc264ItemDisplay {
    private static final int MAX_BAR_WIDTH = Item.MAX_BAR_WIDTH;
    /** Vanilla {@code AnvilMenu.MAX_NAME_LENGTH} ({@code 50}). */
    public static final int DEFAULT_ANVIL_NAME_LEN = AnvilMenu.MAX_NAME_LENGTH;

    private static final ConcurrentHashMap<Item, Integer> ANVIL_NAME_LEN_BY_ITEM = new ConcurrentHashMap<>();
    private static volatile boolean hasAnyAnvilNameLen;
    private static final ConcurrentHashMap<Item, ItemDisplay.BarDef> SECONDARY_BAR_BY_ITEM = new ConcurrentHashMap<>();
    private static volatile boolean hasAnySecondaryBar;

    /** Registers a {@code MITD} v2 secondary stacked fill bar for {@code item}. */
    static void registerSecondaryBar(Item item, ItemDisplay.BarDef bar) {
        if (item == null || bar == null) return;
        SECONDARY_BAR_BY_ITEM.put(item, bar);
        hasAnySecondaryBar = true;
    }

    static boolean hasAnySecondaryBar() {
        return hasAnySecondaryBar;
    }

    static ItemDisplay.BarDef secondaryBarOf(Item item) {
        return (hasAnySecondaryBar && item != null) ? SECONDARY_BAR_BY_ITEM.get(item) : null;
    }

    // Per-mod-slot base PotionContents ARGB color overrides (client-only hook, common-safe class).
    private static final Object POTION_LOCK = new Object();
    private static final LinkedHashMap<Integer, LinkedHashMap<Long, Integer>> POTION_COLORS_BY_SLOT =
        new LinkedHashMap<>();
    private static volatile Map<Long, Integer> effectivePotionColors = Map.of();
    private static volatile boolean hasAnyPotionColorOverrides;

    private Mc264ItemDisplay() {}

    /** Registers a {@code MIT2} {@code max_anvil_name_len} ({@code 50..=200}) for {@code item}. */
    public static void registerMaxAnvilNameLen(Item item, int maxLen) {
        if (item == null || maxLen < McntExtDir.MIT2_MIN_ANVIL_NAME_LEN || maxLen > McntExtDir.MIT2_MAX_ANVIL_NAME_LEN) {
            return;
        }
        ANVIL_NAME_LEN_BY_ITEM.put(item, Integer.valueOf(maxLen));
        hasAnyAnvilNameLen = true;
    }

    /** Clears registered {@code max_anvil_name_len} entries (for tests). */
    static void clearMaxAnvilNameLenForTest() {
        ANVIL_NAME_LEN_BY_ITEM.clear();
        hasAnyAnvilNameLen = false;
    }

    /** Returns the effective anvil rename limit for {@code stack} ({@code 50} default, up to {@code 200}). */
    public static int maxAnvilNameLen(ItemStack stack) {
        if (!hasAnyAnvilNameLen || stack == null || stack.isEmpty()) {
            return DEFAULT_ANVIL_NAME_LEN;
        }
        Integer v = ANVIL_NAME_LEN_BY_ITEM.get(stack.getItem());
        return v != null ? v.intValue() : DEFAULT_ANVIL_NAME_LEN;
    }

    /**
     * Redirect target replacing {@code AnvilMenu.validateName(String)} inside
     * {@code AnvilMenu.setItemName(String)}. Applies {@link StringUtil#filterText} and enforces
     * {@link #maxAnvilNameLen} for input slot {@code 0}.
     */
    public static String validateAnvilName(String raw, AnvilMenu menu) {
        if (raw == null) {
            return null;
        }
        String filtered = StringUtil.filterText(raw);
        int limit = DEFAULT_ANVIL_NAME_LEN;
        if (hasAnyAnvilNameLen && menu != null && !menu.slots.isEmpty()) {
            limit = maxAnvilNameLen(menu.getSlot(0).getItem());
        }
        return filtered.length() <= limit ? filtered : null;
    }

    /** Handles {@link ClientMediaCodec#SYNC_OP_SET_POTION_COLOR_OVERRIDE}. */
    static int handleSyncSetPotionColorOverride(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.POTION_COLOR_SYNC_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        int argb = PlayerOpsCodec.le32(in, 4);
        long potionHash = PlayerOpsCodec.le64(in, 8);
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS || (potionHash == 0L && argb != 0)) {
            return -1;
        }
        out[0] = setPotionColorOverride(modSlot, potionHash, argb) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Sets, clears ({@code argb == 0}), or clears all ({@code potionHash == 0 && argb == 0})
     * base {@link PotionContents} ARGB color overrides owned by {@code modSlot} (max 64/slot).
     */
    static boolean setPotionColorOverride(int modSlot, long potionHash, int argb) {
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS || (potionHash == 0L && argb != 0)) {
            return false;
        }
        Integer slotKey = Integer.valueOf(modSlot);
        synchronized (POTION_LOCK) {
            if (potionHash == 0L) {
                if (POTION_COLORS_BY_SLOT.remove(slotKey) != null) {
                    recomputePotionColorsLocked();
                }
                return true;
            }
            Long pk = Long.valueOf(potionHash);
            if (argb == 0) {
                LinkedHashMap<Long, Integer> m = POTION_COLORS_BY_SLOT.get(slotKey);
                if (m != null && m.remove(pk) != null) {
                    if (m.isEmpty()) {
                        POTION_COLORS_BY_SLOT.remove(slotKey);
                    }
                    recomputePotionColorsLocked();
                }
                return true;
            }
            LinkedHashMap<Long, Integer> m = POTION_COLORS_BY_SLOT.get(slotKey);
            if (m == null) {
                m = new LinkedHashMap<>();
                POTION_COLORS_BY_SLOT.put(slotKey, m);
            } else if (!m.containsKey(pk) && m.size() >= ClientMediaCodec.POTION_COLOR_MAX_PER_SLOT) {
                return false;
            } else {
                POTION_COLORS_BY_SLOT.remove(slotKey);
                POTION_COLORS_BY_SLOT.put(slotKey, m);
            }
            m.put(pk, Integer.valueOf(argb));
            recomputePotionColorsLocked();
            return true;
        }
    }

    /** Returns the active override ARGB for {@code potionHash}, or {@code 0} when unset. */
    static int lookupPotionColorOverride(long potionHash) {
        if (!hasAnyPotionColorOverrides) {
            return 0;
        }
        Integer v = effectivePotionColors.get(Long.valueOf(potionHash));
        return v != null ? v.intValue() : 0;
    }

    /** Thread-safely clears all base-potion color overrides owned by {@code modSlot}. */
    static void clearPotionColorsForSlot(int modSlot) {
        if (!hasAnyPotionColorOverrides || modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS) {
            return;
        }
        synchronized (POTION_LOCK) {
            if (POTION_COLORS_BY_SLOT.remove(Integer.valueOf(modSlot)) != null) {
                recomputePotionColorsLocked();
            }
        }
    }

    /** Thread-safely clears all base-potion color overrides across all slots. */
    static void resetPotionColors() {
        synchronized (POTION_LOCK) {
            POTION_COLORS_BY_SLOT.clear();
            effectivePotionColors = Map.of();
            hasAnyPotionColorOverrides = false;
        }
    }

    private static void recomputePotionColorsLocked() {
        if (POTION_COLORS_BY_SLOT.isEmpty()) {
            effectivePotionColors = Map.of();
            hasAnyPotionColorOverrides = false;
            return;
        }
        HashMap<Long, Integer> flat = new HashMap<>();
        for (LinkedHashMap<Long, Integer> m : POTION_COLORS_BY_SLOT.values()) {
            flat.putAll(m);
        }
        effectivePotionColors = flat;
        hasAnyPotionColorOverrides = !flat.isEmpty();
    }

    /**
     * Client-only {@code TAIL_FILTER_RETURN} hook on {@code PotionContents.getColorOr(int)}.
     * Applies a bound override only when {@code customColor} and {@code customEffects} are empty.
     */
    public static int filterPotionColor(int orig, PotionContents self) {
        if (!hasAnyPotionColorOverrides || self == null) {
            return orig;
        }
        if (self.customColor().isPresent() || !self.customEffects().isEmpty()) {
            return orig;
        }
        var holderOpt = self.potion();
        if (holderOpt.isEmpty()) {
            return orig;
        }
        var keyOpt = holderOpt.get().unwrapKey();
        if (keyOpt.isEmpty()) {
            return orig;
        }
        Identifier id = keyOpt.get().identifier();
        Integer ov = effectivePotionColors.get(Long.valueOf(Xxh64.hash(id.toString())));
        return ov != null ? ov.intValue() : orig;
    }

    /** Resolved creative-tab placement entry keyed by target tab {@link Identifier}. */
    public record PlacedItem(Item item, Identifier afterItem, int flags) {
        boolean inParentTab() { return (flags & ItemDisplay.TAB_PLACE_SEARCH_ONLY) == 0; }
        boolean inSearchTab() { return (flags & ItemDisplay.TAB_PLACE_PARENT_ONLY) == 0; }
    }

    /** Returns {@code true} when {@code stack}'s item declares {@link ItemDef88#ITEM_NO_ANVIL}. */
    public static boolean isNoAnvil(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        Item item = stack.getItem();
        if (item instanceof MarrowItem mi) {
            return (mi.itemFlags() & ItemDef88.ITEM_NO_ANVIL) != 0;
        }
        if (item instanceof MarrowBlockItem mbi) {
            return (mbi.itemFlags() & ItemDef88.ITEM_NO_ANVIL) != 0;
        }
        return false;
    }

    /**
     * Head hook target on {@code AnvilMenu.createResult}: returns {@code true} when either anvil
     * input slot ({@code 0} or {@code 1}) holds an item flagged with {@link ItemDef88#ITEM_NO_ANVIL}.
     */
    public static boolean shouldVetoAnvil(Container inputSlots) {
        if (inputSlots == null) {
            return false;
        }
        int size = inputSlots.getContainerSize();
        return (size > 0 && isNoAnvil(inputSlots.getItem(0)))
            || (size > 1 && isNoAnvil(inputSlots.getItem(1)));
    }

    /** Evaluates {@code Item.isBarVisible} for a non-{@code BAR_VIS_NONE} {@link ItemDisplay.BarDef}. */
    static boolean isBarVisible(ItemStack stack, ItemDisplay.BarDef bar) {
        if (bar == null || stack == null || stack.isEmpty()) {
            return false;
        }
        if (bar.visMode() == ItemDisplay.BAR_VIS_ALWAYS) {
            return true;
        }
        CompoundTag tag = readCustomTag(stack, bar);
        long max = resolveMax(stack, bar, tag);
        long val = resolveValue(stack, bar, tag, max);
        return switch (bar.visMode()) {
            case ItemDisplay.BAR_VIS_NON_EMPTY -> val > 0L;
            case ItemDisplay.BAR_VIS_PARTIAL -> val > 0L && val < max;
            case ItemDisplay.BAR_VIS_NOT_FULL -> max > 0L && val < max;
            default -> false;
        };
    }

    /** Evaluates {@code Item.getBarWidth} ({@code 0..13}) for a {@link ItemDisplay.BarDef}. */
    static int getBarWidth(ItemStack stack, ItemDisplay.BarDef bar) {
        if (bar == null || stack == null || stack.isEmpty()) {
            return 0;
        }
        CompoundTag tag = readCustomTag(stack, bar);
        long max = resolveMax(stack, bar, tag);
        long val = resolveValue(stack, bar, tag, max);
        return computeBarWidth(val, max, bar.roundWidth());
    }

    /** Pure overflow-safe width computation in {@code 0..13}. */
    static int computeBarWidth(long val, long max, boolean round) {
        if (max <= 0L || val <= 0L) {
            return 0;
        }
        if (val >= max) {
            return MAX_BAR_WIDTH;
        }
        if (val <= Long.MAX_VALUE / MAX_BAR_WIDTH && (!round || val * MAX_BAR_WIDTH <= Long.MAX_VALUE - max / 2L)) {
            long num = val * MAX_BAR_WIDTH + (round ? max / 2L : 0L);
            return (int) Math.clamp(num / max, 0L, (long) MAX_BAR_WIDTH);
        }
        double scaled = ((double) val / (double) max) * MAX_BAR_WIDTH;
        long w = round ? Math.round(scaled) : (long) Math.floor(scaled);
        return (int) Math.clamp(w, 0L, (long) MAX_BAR_WIDTH);
    }

    /** Evaluates {@code Item.getBarColor} (24-bit RGB) for a {@link ItemDisplay.BarDef}. */
    static int getBarColor(ItemStack stack, ItemDisplay.BarDef bar) {
        if (bar == null || stack == null || stack.isEmpty()) {
            return 0;
        }
        if (bar.colorMode() == ItemDisplay.BAR_COLOR_FIXED_RGB) {
            return bar.fixedRgb();
        }
        CompoundTag tag = readCustomTag(stack, bar);
        if (bar.colorMode() == ItemDisplay.BAR_COLOR_FROM_CUSTOM_DATA) {
            if (!bar.colorKey().isEmpty()) {
                Long rgb = readNumeric(tag, bar.colorKey());
                if (rgb != null) {
                    return (int) (rgb.longValue() & 0x00FF_FFFFL);
                }
            }
            return bar.fixedRgb();
        }
        long max = resolveMax(stack, bar, tag);
        long val = resolveValue(stack, bar, tag, max);
        float f = max <= 0L ? 0.0f : (float) Math.clamp((double) val / (double) max, 0.0, 1.0);
        return Mth.hsvToRgb(f / 3.0f, 1.0f, 1.0f);
    }

    /** Evaluates dynamic {@code Item.isFoil} when {@link ItemDisplay#BAR_FLAG_FOIL_WHEN_POSITIVE} is set. */
    static boolean isFoil(ItemStack stack, ItemDisplay.BarDef bar) {
        if (bar == null || !bar.foilWhenPositive() || stack == null || stack.isEmpty()) {
            return false;
        }
        CompoundTag tag = readCustomTag(stack, bar);
        long max = bar.useDamageRemaining() ? resolveMax(stack, bar, tag) : 0L;
        return resolveValue(stack, bar, tag, max) > 0L;
    }

    private static CompoundTag readCustomTag(ItemStack stack, ItemDisplay.BarDef bar) {
        if (bar.valueKey().isEmpty() && bar.maxKey().isEmpty() && bar.colorKey().isEmpty()) {
            return null;
        }
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        if (cd == null || cd.isEmpty()) {
            return null;
        }
        return cd.copyTag();
    }

    private static long resolveMax(ItemStack stack, ItemDisplay.BarDef bar, CompoundTag tag) {
        if (!bar.maxKey().isEmpty()) {
            Long v = readNumeric(tag, bar.maxKey());
            if (v != null && v.longValue() > 0L) {
                return v.longValue();
            }
        }
        long def = bar.defaultMaxSigned();
        if (def > 0L) {
            return def;
        }
        return bar.useDamageRemaining() ? Math.max(0L, (long) stack.getMaxDamage()) : 0L;
    }

    private static long resolveValue(ItemStack stack, ItemDisplay.BarDef bar, CompoundTag tag, long max) {
        if (bar.useDamageRemaining()) {
            return Math.max(0L, max - Math.max(0L, (long) stack.getDamageValue()));
        }
        if (bar.valueKey().isEmpty()) {
            return 0L;
        }
        Long v = readNumeric(tag, bar.valueKey());
        return v != null && v.longValue() > 0L ? v.longValue() : 0L;
    }

    /**
     * Reads a numeric key from {@code custom_data} directly (matching {@code /give} and
     * {@code minecraft:custom_data}), falling back to a 4- or 8-byte little-endian entry in
     * {@code custom_data["marrow:mcp1"]}.
     */
    static Long readNumeric(CompoundTag tag, String key) {
        if (tag == null || key == null || key.isEmpty()) {
            return null;
        }
        Tag direct = tag.get(key);
        if (direct instanceof NumericTag nt) {
            return Long.valueOf(nt.longValue());
        }
        Optional<byte[]> rawOpt = tag.getByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG);
        if (rawOpt.isEmpty()) {
            return null;
        }
        byte[] raw = rawOpt.get();
        int[] span = Mc264ItemComponents.findCanonicalEntrySpan(raw, Xxh64.hash(key));
        if (span == null) {
            return null;
        }
        return decodeNumericPayload(raw, span[0], span[1]);
    }

    /**
     * Decodes a 4-byte {@code i32}, 8-byte {@code i64}, or canonical 9-byte tagged
     * {@code marrow:energy} ({@code [nbt_tag: u8, val: i64 LE]}, {@code TAG_BYTE=1..TAG_LONG=4})
     * {@code MCP1} payload, matching {@code component.decode_energy_i64}.
     */
    static Long decodeNumericPayload(byte[] raw, int off, int len) {
        if (raw == null || off < 0 || len < 0 || len > raw.length - off) {
            return null;
        }
        if (len == 4) {
            return Long.valueOf(le32(raw, off));
        }
        if (len == 8) {
            long lo = le32(raw, off) & 0xFFFF_FFFFL;
            long hi = le32(raw, off + 4) & 0xFFFF_FFFFL;
            return Long.valueOf(lo | (hi << 32));
        }
        if (len == 9) {
            int nbtTag = raw[off] & 0xFF;
            if (nbtTag >= 1 && nbtTag <= 4) {
                long lo = le32(raw, off + 1) & 0xFFFF_FFFFL;
                long hi = le32(raw, off + 5) & 0xFFFF_FFFFL;
                return Long.valueOf(lo | (hi << 32));
            }
        }
        return null;
    }

    private static int le32(byte[] d, int i) {
        return (d[i] & 0xFF)
            | ((d[i + 1] & 0xFF) << 8)
            | ((d[i + 2] & 0xFF) << 16)
            | ((d[i + 3] & 0xFF) << 24);
    }

    /** Merges {@code extra} placements onto {@code prev}, deduplicating by {@link Item} (latest wins). */
    static List<PlacedItem> mergePlacements(List<PlacedItem> prev, List<PlacedItem> extra) {
        LinkedHashMap<Item, PlacedItem> merged = new LinkedHashMap<>();
        if (prev != null) {
            for (PlacedItem p : prev) {
                if (p != null && p.item() != null && p.item() != Items.AIR) {
                    merged.put(p.item(), p);
                }
            }
        }
        if (extra != null) {
            for (PlacedItem p : extra) {
                if (p != null && p.item() != null && p.item() != Items.AIR) {
                    merged.put(p.item(), p);
                }
            }
        }
        return merged.isEmpty() ? List.of() : List.copyOf(merged.values());
    }

    /**
     * Applies {@code placements} to a freshly built {@code CreativeModeTab}'s {@code display} and
     * {@code search} {@code ItemStackLinkedSet} collections, rebuilding insertion order once when
     * any placement specifies an {@code afterItem} anchor and appending when an anchor is absent.
     */
    static void applyTabPlacements(
        Collection<ItemStack> display,
        Collection<ItemStack> search,
        List<PlacedItem> placements,
        FeatureFlagSet enabledFeatures
    ) {
        if (placements == null || placements.isEmpty()) {
            return;
        }
        if (display != null) {
            applyToCollection(display, placements, enabledFeatures, true);
        }
        if (search != null) {
            applyToCollection(search, placements, enabledFeatures, false);
        }
    }

    private static void applyToCollection(
        Collection<ItemStack> target,
        List<PlacedItem> placements,
        FeatureFlagSet enabledFeatures,
        boolean parent
    ) {
        Map<Item, List<Item>> afterMap = null;
        Set<Item> anchoredItems = null;
        List<Item> appends = null;
        for (PlacedItem p : placements) {
            if (p == null || p.item() == null || p.item() == Items.AIR) {
                continue;
            }
            if (parent ? !p.inParentTab() : !p.inSearchTab()) {
                continue;
            }
            if (enabledFeatures != null && !p.item().isEnabled(enabledFeatures)) {
                continue;
            }
            Item anchor = null;
            if (p.afterItem() != null && BuiltInRegistries.ITEM.containsKey(p.afterItem())) {
                Item resolved = BuiltInRegistries.ITEM.getValue(p.afterItem());
                if (resolved != null && resolved != Items.AIR && resolved != p.item()) {
                    anchor = resolved;
                }
            }
            if (anchor != null) {
                if (afterMap == null) {
                    afterMap = new HashMap<>();
                    anchoredItems = new HashSet<>();
                }
                afterMap.computeIfAbsent(anchor, k -> new ArrayList<>()).add(p.item());
                anchoredItems.add(p.item());
            } else {
                if (appends == null) {
                    appends = new ArrayList<>();
                }
                appends.add(p.item());
            }
        }
        if (afterMap != null) {
            ArrayList<ItemStack> snapshot = new ArrayList<>(target);
            Set<Item> inserted = new HashSet<>();
            ArrayList<ItemStack> rebuilt = new ArrayList<>(snapshot.size() + anchoredItems.size()
                + (appends != null ? appends.size() : 0));
            for (ItemStack existing : snapshot) {
                if (existing == null || existing.isEmpty()) {
                    continue;
                }
                // Drop a default stack of an anchored item so it moves cleanly to its anchor.
                if (anchoredItems.contains(existing.getItem())
                    && ItemStack.isSameItemSameComponents(existing, new ItemStack(existing.getItem()))) {
                    continue;
                }
                rebuilt.add(existing);
                appendFollowers(existing.getItem(), afterMap, inserted, rebuilt);
            }
            // Append any anchored item whose anchor was absent from this tab (preserving chains).
            for (PlacedItem p : placements) {
                if (p != null && anchoredItems.contains(p.item()) && inserted.add(p.item())) {
                    rebuilt.add(new ItemStack(p.item()));
                    appendFollowers(p.item(), afterMap, inserted, rebuilt);
                }
            }
            if (appends != null) {
                for (Item a : appends) {
                    rebuilt.add(new ItemStack(a));
                }
            }
            target.clear();
            target.addAll(rebuilt);
            return;
        }
        if (appends != null) {
            for (Item a : appends) {
                target.add(new ItemStack(a));
            }
        }
    }

    private static void appendFollowers(
        Item anchor,
        Map<Item, List<Item>> afterMap,
        Set<Item> inserted,
        List<ItemStack> rebuilt
    ) {
        List<Item> followers = afterMap.get(anchor);
        if (followers == null) {
            return;
        }
        for (Item f : followers) {
            if (inserted.add(f)) {
                rebuilt.add(new ItemStack(f));
                appendFollowers(f, afterMap, inserted, rebuilt);
            }
        }
    }
}
