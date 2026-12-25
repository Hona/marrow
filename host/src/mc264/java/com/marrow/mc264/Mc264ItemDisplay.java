package com.marrow.mc264;

import com.marrow.hostcore.ItemDef88;
import com.marrow.hostcore.ItemDisplay;
import com.marrow.hostcore.Xxh64;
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
import net.minecraft.world.item.component.CustomData;

/**
 * Runtime helpers for {@code MITD} v1 custom item fill bars, dynamic {@code isFoil},
 * {@link ItemDef88#ITEM_NO_ANVIL} vetoing, and anchored multi-tab creative-tab placement.
 */
public final class Mc264ItemDisplay {
    private static final int MAX_BAR_WIDTH = Item.MAX_BAR_WIDTH;

    private Mc264ItemDisplay() {}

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
    private static Long readNumeric(CompoundTag tag, String key) {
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
