package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.RecipeBookCodec;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;
import net.minecraft.client.ClientRecipeBook;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.recipebook.RecipeCollection;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.display.FurnaceRecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.RecipeDisplayEntry;
import net.minecraft.world.item.crafting.display.RecipeDisplayId;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.item.crafting.display.SmithingRecipeDisplay;
import net.minecraft.world.item.crafting.display.StonecutterRecipeDisplay;

/**
 * Client-only snapshot publisher for the local player's unlocked {@link ClientRecipeBook}.
 *
 * <p>Publishes {@code MRB1} v1 snapshots only while {@link HostCoreRuntime#isHudMirrorActive()}
 * is {@code true} and only when the recipe book, its collections, the client level, or bound tags
 * change. Never exposes recipes outside the local player's own {@link ClientRecipeBook}, and uses
 * zero reflection.
 */
final class Mc264ClientRecipes {
    private static final int MAX_SCAN_ENTRIES = RecipeBookCodec.MAX_RECIPES * 2;
    private static final int MAX_DISPLAY_DEPTH = 16;
    private static final int MAX_DISPLAY_NODES = 4_096;
    private static final int MAX_STREAM_RESOLVE = RecipeBookCodec.MAX_ITEMS_PER_INGREDIENT * 2;
    private static final int MAX_TAG_CACHE = 4_096;
    private static final long[] EMPTY_LONGS = new long[0];

    private volatile boolean dirty = true;
    private ClientRecipeBook lastBook;
    private List<RecipeCollection> lastCollections;
    private ClientLevel lastLevel;
    private boolean lastPublished;
    private int lastSnapLen;
    private long lastSnapHash;
    private boolean warnedOverflow;

    void markDirty() {
        this.dirty = true;
    }

    void resetLocal() {
        this.dirty = true;
        this.lastBook = null;
        this.lastCollections = null;
        this.lastLevel = null;
        this.lastPublished = false;
        this.lastSnapLen = 0;
        this.lastSnapHash = 0L;
        this.warnedOverflow = false;
    }

    void clear(HostCoreRuntime runtime) {
        boolean hadRegion = this.lastPublished || (runtime != null && runtime.hasClientRecipesRegion());
        resetLocal();
        if (hadRegion && runtime != null) {
            runtime.clearClientRecipesRegion();
        }
    }

    void sync(Minecraft mc, HostCoreRuntime runtime, ToLongFunction<Item> itemHasher) {
        if (runtime == null || !runtime.isInitialized() || !runtime.isHudMirrorActive()) {
            clear(runtime);
            return;
        }
        ClientLevel level = mc != null ? mc.level : null;
        LocalPlayer player = mc != null ? mc.player : null;
        ClientRecipeBook book = player != null ? player.getRecipeBook() : null;
        if (level == null || book == null) {
            clear(runtime);
            return;
        }
        List<RecipeCollection> collections = book.getCollections();
        boolean regionLost = this.lastPublished && !runtime.hasClientRecipesRegion();
        if (!this.dirty
            && !regionLost
            && book == this.lastBook
            && collections == this.lastCollections
            && level == this.lastLevel) {
            return;
        }

        // Clear dirty before snapshotting; restore it if publishing fails so the next tick retries,
        // while preserving any concurrent markDirty() triggered during resolution.
        this.dirty = false;

        ArrayList<RecipeDisplayEntry> raw = new ArrayList<>();
        boolean truncated = false;
        if (collections != null) {
            outer:
            for (RecipeCollection col : collections) {
                if (col == null) {
                    continue;
                }
                List<RecipeDisplayEntry> list = col.getRecipes();
                if (list == null) {
                    continue;
                }
                for (RecipeDisplayEntry entry : list) {
                    if (entry == null || entry.id() == null || entry.display() == null) {
                        continue;
                    }
                    if (raw.size() >= MAX_SCAN_ENTRIES) {
                        truncated = true;
                        break outer;
                    }
                    raw.add(entry);
                }
            }
        }
        if (truncated && !this.warnedOverflow) {
            this.warnedOverflow = true;
            runtime.diagnostics().warn(
                "CLIENT_RECIPES_CAP",
                "ClientRecipeBook exceeded scan cap " + MAX_SCAN_ENTRIES + "; truncating snapshot"
            );
        }

        raw.sort((a, b) -> Integer.compareUnsigned(a.id().index(), b.id().index()));

        ContextMap ctx = SlotDisplayContext.fromLevel(level);
        IdentityHashMap<HolderSet<Item>, long[]> tagCache = new IdentityHashMap<>();
        HashAccumulator acc = new HashAccumulator();
        FirstStack first = new FirstStack();
        ArrayList<RecipeBookCodec.RecipeEntry> encoded = new ArrayList<>(Math.min(raw.size(), RecipeBookCodec.MAX_RECIPES));

        boolean hasPrev = false;
        int prevId = 0;
        for (RecipeDisplayEntry entry : raw) {
            RecipeDisplayId rid = entry.id();
            int id = rid.index();
            if (hasPrev && id == prevId) {
                continue;
            }
            if (encoded.size() >= RecipeBookCodec.MAX_RECIPES) {
                break;
            }
            RecipeDisplay display = entry.display();
            int kind;
            int width = 0;
            int height = 0;
            long[][] ings;
            if (display instanceof ShapedCraftingRecipeDisplay shaped) {
                int w = shaped.width();
                int h = shaped.height();
                if (w < 0 || h < 0 || w > 255 || h > 255
                    || (long) w * (long) h > RecipeBookCodec.MAX_INGREDIENTS_PER_RECIPE) {
                    continue;
                }
                int cells = w * h;
                kind = RecipeBookCodec.KIND_SHAPED;
                width = w;
                height = h;
                ings = new long[cells][];
                List<SlotDisplay> src = shaped.ingredients();
                int srcSize = src != null ? src.size() : 0;
                for (int c = 0; c < cells; c++) {
                    ings[c] = c < srcSize
                        ? resolveIngredient(src.get(c), ctx, itemHasher, tagCache, acc)
                        : EMPTY_LONGS;
                }
            } else if (display instanceof ShapelessCraftingRecipeDisplay shapeless) {
                List<SlotDisplay> src = shapeless.ingredients();
                int n = src != null ? src.size() : 0;
                if (n > RecipeBookCodec.MAX_INGREDIENTS_PER_RECIPE) {
                    continue;
                }
                kind = RecipeBookCodec.KIND_SHAPELESS;
                ings = new long[n][];
                for (int c = 0; c < n; c++) {
                    ings[c] = resolveIngredient(src.get(c), ctx, itemHasher, tagCache, acc);
                }
            } else if (display instanceof FurnaceRecipeDisplay furnace) {
                kind = RecipeBookCodec.KIND_FURNACE;
                ings = new long[][] {
                    resolveIngredient(furnace.ingredient(), ctx, itemHasher, tagCache, acc)
                };
            } else if (display instanceof StonecutterRecipeDisplay stonecutter) {
                kind = RecipeBookCodec.KIND_STONECUTTER;
                ings = new long[][] {
                    resolveIngredient(stonecutter.input(), ctx, itemHasher, tagCache, acc)
                };
            } else if (display instanceof SmithingRecipeDisplay smithing) {
                kind = RecipeBookCodec.KIND_SMITHING;
                ings = new long[][] {
                    resolveIngredient(smithing.template(), ctx, itemHasher, tagCache, acc),
                    resolveIngredient(smithing.base(), ctx, itemHasher, tagCache, acc),
                    resolveIngredient(smithing.addition(), ctx, itemHasher, tagCache, acc)
                };
            } else {
                continue;
            }

            first.reset();
            resolveFirst(display.result(), ctx, itemHasher, first, 0);
            long resultHash = first.hash;
            int resultCount = first.count;

            first.reset();
            resolveFirst(display.craftingStation(), ctx, itemHasher, first, 0);
            long stationHash = first.hash;

            encoded.add(new RecipeBookCodec.RecipeEntry(
                id, kind, width, height, resultHash, resultCount, stationHash, ings
            ));
            prevId = id;
            hasPrev = true;
        }

        if (encoded.isEmpty()) {
            if (this.lastPublished || runtime.hasClientRecipesRegion()) {
                runtime.clearClientRecipesRegion();
            }
            this.lastPublished = false;
            this.lastSnapLen = 0;
            this.lastSnapHash = 0L;
            this.lastBook = book;
            this.lastCollections = collections;
            this.lastLevel = level;
            return;
        }

        byte[] mrb1 = RecipeBookCodec.encode(encoded);
        long snapHash = Xxh64.hash(mrb1, 0, mrb1.length, 0L);
        if (this.lastPublished && !regionLost && mrb1.length == this.lastSnapLen && snapHash == this.lastSnapHash) {
            this.lastBook = book;
            this.lastCollections = collections;
            this.lastLevel = level;
            return;
        }
        if (runtime.publishClientRecipesRegion(mrb1)) {
            this.lastPublished = true;
            this.lastSnapLen = mrb1.length;
            this.lastSnapHash = snapHash;
            this.lastBook = book;
            this.lastCollections = collections;
            this.lastLevel = level;
        } else {
            this.dirty = true;
        }
    }

    private static long[] resolveIngredient(
        SlotDisplay display,
        ContextMap ctx,
        ToLongFunction<Item> itemHasher,
        IdentityHashMap<HolderSet<Item>, long[]> tagCache,
        HashAccumulator acc
    ) {
        if (display == null || display instanceof SlotDisplay.Empty) {
            return EMPTY_LONGS;
        }
        if (display instanceof SlotDisplay.ItemSlotDisplay isd) {
            long h = holderItemHash(isd.item(), itemHasher);
            return h != 0L ? new long[] { h } : EMPTY_LONGS;
        }
        if (display instanceof SlotDisplay.ItemStackSlotDisplay ssd) {
            ItemStackTemplate tmpl = ssd.stack();
            if (tmpl == null || tmpl.count() <= 0) {
                return EMPTY_LONGS;
            }
            long h = holderItemHash(tmpl.item(), itemHasher);
            return h != 0L ? new long[] { h } : EMPTY_LONGS;
        }
        if (display instanceof SlotDisplay.TagSlotDisplay tsd) {
            return resolveTag(tsd.tag(), itemHasher, tagCache, acc);
        }
        acc.reset();
        collectIngredient(display, ctx, itemHasher, tagCache, acc, 0);
        return acc.toArray();
    }

    private static long[] resolveTag(
        HolderSet<Item> hs,
        ToLongFunction<Item> itemHasher,
        IdentityHashMap<HolderSet<Item>, long[]> tagCache,
        HashAccumulator acc
    ) {
        if (hs == null) {
            return EMPTY_LONGS;
        }
        long[] cached = tagCache.get(hs);
        if (cached != null) {
            return cached;
        }
        if (hs instanceof HolderSet.Named<?> named && !named.isBound()) {
            return EMPTY_LONGS;
        }
        acc.reset();
        try {
            int size = hs.size();
            for (int i = 0; i < size && acc.size < RecipeBookCodec.MAX_ITEMS_PER_INGREDIENT; i++) {
                long h = holderItemHash(hs.get(i), itemHasher);
                if (h != 0L) {
                    acc.add(h);
                }
            }
        } catch (IllegalStateException unbound) {
            return EMPTY_LONGS;
        }
        long[] res = acc.toArray();
        if (tagCache.size() < MAX_TAG_CACHE) {
            tagCache.put(hs, res);
        }
        return res;
    }

    private static void collectIngredient(
        SlotDisplay display,
        ContextMap ctx,
        ToLongFunction<Item> itemHasher,
        IdentityHashMap<HolderSet<Item>, long[]> tagCache,
        HashAccumulator acc,
        int depth
    ) {
        if (display == null
            || display instanceof SlotDisplay.Empty
            || depth > MAX_DISPLAY_DEPTH
            || acc.nodes >= MAX_DISPLAY_NODES
            || acc.size >= RecipeBookCodec.MAX_ITEMS_PER_INGREDIENT) {
            return;
        }
        acc.nodes++;
        if (display instanceof SlotDisplay.ItemSlotDisplay isd) {
            long h = holderItemHash(isd.item(), itemHasher);
            if (h != 0L) {
                acc.add(h);
            }
            return;
        }
        if (display instanceof SlotDisplay.ItemStackSlotDisplay ssd) {
            ItemStackTemplate tmpl = ssd.stack();
            if (tmpl != null && tmpl.count() > 0) {
                long h = holderItemHash(tmpl.item(), itemHasher);
                if (h != 0L) {
                    acc.add(h);
                }
            }
            return;
        }
        if (display instanceof SlotDisplay.TagSlotDisplay tsd) {
            HolderSet<Item> hs = tsd.tag();
            if (hs == null || (hs instanceof HolderSet.Named<?> named && !named.isBound())) {
                return;
            }
            long[] cached = tagCache.get(hs);
            if (cached != null) {
                for (long h : cached) {
                    if (acc.size >= RecipeBookCodec.MAX_ITEMS_PER_INGREDIENT) {
                        break;
                    }
                    acc.add(h);
                }
                return;
            }
            try {
                int size = hs.size();
                for (int i = 0; i < size && acc.size < RecipeBookCodec.MAX_ITEMS_PER_INGREDIENT; i++) {
                    long h = holderItemHash(hs.get(i), itemHasher);
                    if (h != 0L) {
                        acc.add(h);
                    }
                }
            } catch (IllegalStateException unbound) {
                // Tag not yet bound; handleUpdateTags will mark dirty and re-snapshot.
            }
            return;
        }
        if (display instanceof SlotDisplay.WithRemainder wr) {
            collectIngredient(wr.input(), ctx, itemHasher, tagCache, acc, depth + 1);
            return;
        }
        if (display instanceof SlotDisplay.Composite comp) {
            List<SlotDisplay> children = comp.contents();
            if (children == null) {
                return;
            }
            for (SlotDisplay child : children) {
                if (acc.nodes >= MAX_DISPLAY_NODES || acc.size >= RecipeBookCodec.MAX_ITEMS_PER_INGREDIENT) {
                    break;
                }
                collectIngredient(child, ctx, itemHasher, tagCache, acc, depth + 1);
            }
            return;
        }
        try (Stream<ItemStack> stream = display.resolve(ctx, SlotDisplay.ItemStackContentsFactory.INSTANCE)) {
            Iterator<ItemStack> it = stream.limit(MAX_STREAM_RESOLVE).iterator();
            while (it.hasNext() && acc.size < RecipeBookCodec.MAX_ITEMS_PER_INGREDIENT) {
                ItemStack stack = it.next();
                if (stack != null && !stack.isEmpty()) {
                    long h = itemHashNonAir(stack.getItem(), itemHasher);
                    if (h != 0L) {
                        acc.add(h);
                    }
                }
            }
        } catch (IllegalStateException unbound) {
            // Unbound tag or holder before ClientboundUpdateTagsPacket arrives; re-snapshot on tag update.
        }
    }

    private static boolean resolveFirst(
        SlotDisplay display,
        ContextMap ctx,
        ToLongFunction<Item> itemHasher,
        FirstStack out,
        int depth
    ) {
        if (display == null
            || display instanceof SlotDisplay.Empty
            || depth > MAX_DISPLAY_DEPTH
            || out.nodes >= MAX_DISPLAY_NODES) {
            return false;
        }
        out.nodes++;
        if (display instanceof SlotDisplay.ItemSlotDisplay isd) {
            long h = holderItemHash(isd.item(), itemHasher);
            if (h == 0L) {
                return false;
            }
            out.hash = h;
            out.count = 1;
            return true;
        }
        if (display instanceof SlotDisplay.ItemStackSlotDisplay ssd) {
            ItemStackTemplate tmpl = ssd.stack();
            if (tmpl == null || tmpl.count() <= 0) {
                return false;
            }
            long h = holderItemHash(tmpl.item(), itemHasher);
            if (h == 0L) {
                return false;
            }
            out.hash = h;
            out.count = tmpl.count();
            return true;
        }
        if (display instanceof SlotDisplay.TagSlotDisplay tsd) {
            HolderSet<Item> hs = tsd.tag();
            if (hs == null || (hs instanceof HolderSet.Named<?> named && !named.isBound())) {
                return false;
            }
            try {
                int size = hs.size();
                for (int i = 0; i < size; i++) {
                    long h = holderItemHash(hs.get(i), itemHasher);
                    if (h != 0L) {
                        out.hash = h;
                        out.count = 1;
                        return true;
                    }
                }
            } catch (IllegalStateException unbound) {
                return false;
            }
            return false;
        }
        if (display instanceof SlotDisplay.WithRemainder wr) {
            return resolveFirst(wr.input(), ctx, itemHasher, out, depth + 1);
        }
        if (display instanceof SlotDisplay.Composite comp) {
            List<SlotDisplay> children = comp.contents();
            if (children == null) {
                return false;
            }
            for (SlotDisplay child : children) {
                if (out.nodes >= MAX_DISPLAY_NODES) {
                    return false;
                }
                if (resolveFirst(child, ctx, itemHasher, out, depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        try {
            ItemStack stack = display.resolveForFirstStack(ctx);
            if (stack == null || stack.isEmpty()) {
                return false;
            }
            long h = itemHashNonAir(stack.getItem(), itemHasher);
            if (h == 0L) {
                return false;
            }
            out.hash = h;
            out.count = stack.getCount();
            return true;
        } catch (IllegalStateException unbound) {
            return false;
        }
    }

    private static long holderItemHash(Holder<Item> holder, ToLongFunction<Item> itemHasher) {
        if (holder == null || !holder.isBound()) {
            return 0L;
        }
        return itemHashNonAir(holder.value(), itemHasher);
    }

    private static long itemHashNonAir(Item item, ToLongFunction<Item> itemHasher) {
        if (item == null || item == Items.AIR) {
            return 0L;
        }
        return itemHasher.applyAsLong(item);
    }

    private static final class FirstStack {
        long hash;
        int count;
        int nodes;

        void reset() {
            this.hash = 0L;
            this.count = 0;
            this.nodes = 0;
        }
    }

    private static final class HashAccumulator {
        private long[] values = new long[32];
        private long[] table;
        int size;
        int nodes;

        void reset() {
            this.size = 0;
            this.nodes = 0;
            this.table = null;
        }

        void add(long h) {
            if (h == 0L || size >= RecipeBookCodec.MAX_ITEMS_PER_INGREDIENT) {
                return;
            }
            if (table == null) {
                for (int i = 0; i < size; i++) {
                    if (values[i] == h) {
                        return;
                    }
                }
                if (size == 32) {
                    rebuildTable(128);
                    insertTable(h);
                }
            } else {
                if ((size + 1) * 2 > table.length) {
                    rebuildTable(table.length * 2);
                }
                if (!insertTable(h)) {
                    return;
                }
            }
            if (size == values.length) {
                values = Arrays.copyOf(values, Math.min(RecipeBookCodec.MAX_ITEMS_PER_INGREDIENT, values.length * 2));
            }
            values[size++] = h;
        }

        long[] toArray() {
            return size == 0 ? EMPTY_LONGS : Arrays.copyOf(values, size);
        }

        private void rebuildTable(int cap) {
            long[] next = new long[cap];
            int mask = cap - 1;
            for (int i = 0; i < size; i++) {
                long v = values[i];
                int slot = mix(v) & mask;
                while (next[slot] != 0L) {
                    slot = (slot + 1) & mask;
                }
                next[slot] = v;
            }
            this.table = next;
        }

        private boolean insertTable(long h) {
            int mask = table.length - 1;
            int slot = mix(h) & mask;
            while (true) {
                long cur = table[slot];
                if (cur == 0L) {
                    table[slot] = h;
                    return true;
                }
                if (cur == h) {
                    return false;
                }
                slot = (slot + 1) & mask;
            }
        }

        private static int mix(long v) {
            long x = v ^ (v >>> 33);
            x *= 0xff51afd7ed558ccdL;
            x ^= x >>> 33;
            return (int) (x ^ (x >>> 32));
        }
    }
}
