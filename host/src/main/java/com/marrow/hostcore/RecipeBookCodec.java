package com.marrow.hostcore;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;

/**
 * Pure {@code java.base} wire codec for the retained off-heap {@code MRB1} v1 client recipe book
 * snapshot (host-to-native), published via {@link HostCoreRuntime#CFG_CLIENT_RECIPES_REGION}.
 *
 * <p>All multi-byte fields are little-endian. Using a retained sideband region keeps
 * {@link HostAbi#ABI_SCHEMA_HASH} unchanged.
 *
 * <p>Layout:
 * <ul>
 *   <li>Header ({@code 24 B}): {@code magic: u32, version: u32, recipe_count: u32,
 *       ingredient_count: u32, item_count: u32, reserved: u32 (0)}.</li>
 *   <li>Section 1 ({@code recipe_count * 32 B}): exact {@code marrow.RecipeInfo} wire records,
 *       sorted strictly ascending by unsigned {@code id}.</li>
 *   <li>Section 2 ({@code recipe_count * 4 B}): {@code ing_start: u32} into Section 3.</li>
 *   <li>Section 3 ({@code ingredient_count * 8 B}): {@code item_start: u32, item_len: u32} into
 *       Section 4. Identical deduplicated item-hash lists are interned and share one slice.</li>
 *   <li>Section 4 ({@code item_count * 8 B}): pooled {@code xxh64("ns:path")} {@code u64} hashes.</li>
 * </ul>
 */
public final class RecipeBookCodec {
    /** Little-endian magic {@code "MRB1"} ({@code 0x3142524D}). */
    public static final int MRB1_MAGIC = 0x3142_524D;
    /** Current {@code MRB1} format version. */
    public static final int MRB1_VERSION = 1;
    /** Fixed byte size of the {@code MRB1} v1 header. */
    public static final int MRB1_HEADER_BYTES = 24;
    /** Fixed byte size of one encoded {@code marrow.RecipeInfo} record. */
    public static final int RECIPE_INFO_BYTES = 32;

    /** {@code RecipeInfo.kind}: shaped crafting recipe ({@code width * height} row-major cells). */
    public static final int KIND_SHAPED = 0;
    /** {@code RecipeInfo.kind}: shapeless crafting recipe. */
    public static final int KIND_SHAPELESS = 1;
    /** {@code RecipeInfo.kind}: cooking recipe (furnace, blast furnace, smoker, campfire). */
    public static final int KIND_FURNACE = 2;
    /** {@code RecipeInfo.kind}: stonecutter recipe. */
    public static final int KIND_STONECUTTER = 3;
    /** {@code RecipeInfo.kind}: smithing recipe (template, base, addition). */
    public static final int KIND_SMITHING = 4;
    /** Total number of valid {@code KIND_*} discriminants. */
    public static final int KIND_COUNT = 5;

    /** Maximum recipes encoded in one {@code MRB1} v1 snapshot. */
    public static final int MAX_RECIPES = 32_768;
    /** Maximum ingredient slots per recipe. */
    public static final int MAX_INGREDIENTS_PER_RECIPE = 64;
    /** Maximum deduplicated matching item hashes per ingredient slot. */
    public static final int MAX_ITEMS_PER_INGREDIENT = 16_384;
    /** Maximum total ingredient slot descriptors in one {@code MRB1} v1 snapshot. */
    public static final int MAX_TOTAL_INGREDIENTS = 262_144;
    /** Maximum total pooled {@code u64} item hashes in one {@code MRB1} v1 snapshot. */
    public static final int MAX_TOTAL_ITEMS = 1_048_576;
    /** Maximum total byte size of one {@code MRB1} v1 snapshot ({@code 16 MiB}). */
    public static final int MRB1_MAX_BYTES = 16 * 1024 * 1024;

    private static final long[] EMPTY_LONGS = new long[0];

    private RecipeBookCodec() {}

    /**
     * One candidate unlocked recipe to encode into an {@code MRB1} v1 snapshot.
     *
     * @param id raw 32-bit {@code RecipeDisplayId.index()} (ordered as unsigned {@code u32})
     * @param kind one of {@code KIND_*}
     * @param width shaped grid width ({@code 0..255}); ignored and zeroed for non-shaped kinds
     * @param height shaped grid height ({@code 0..255}); ignored and zeroed for non-shaped kinds
     * @param resultHash {@code xxh64("ns:path")} of the first resolved result item, or {@code 0L}
     * @param resultCount stack count of the first resolved result item (clamped to {@code >= 0})
     * @param stationHash {@code xxh64("ns:path")} of the crafting station item, or {@code 0L}
     * @param ingredients per-slot matching item {@code xxh64("ns:path")} hashes (may contain empty arrays)
     */
    public record RecipeEntry(
        int id,
        int kind,
        int width,
        int height,
        long resultHash,
        int resultCount,
        long stationHash,
        long[][] ingredients
    ) {}

    /** Returns {@code true} when {@code kind} is in {@code 0..KIND_COUNT - 1}. */
    public static boolean isValidKind(int kind) {
        return kind >= 0 && kind < KIND_COUNT;
    }

    /**
     * Checks that {@code bytes} has a well-formed {@code MRB1} v1 header whose declared section
     * counts are within bounds and match {@code bytes.length} exactly.
     */
    public static boolean hasValidHeader(byte[] bytes) {
        if (bytes == null || bytes.length < MRB1_HEADER_BYTES || bytes.length > MRB1_MAX_BYTES) {
            return false;
        }
        if (getLe32(bytes, 0) != MRB1_MAGIC || getLe32(bytes, 4) != MRB1_VERSION || getLe32(bytes, 20) != 0) {
            return false;
        }
        int rc = getLe32(bytes, 8);
        int ic = getLe32(bytes, 12);
        int kc = getLe32(bytes, 16);
        if (rc < 0 || rc > MAX_RECIPES || ic < 0 || ic > MAX_TOTAL_INGREDIENTS || kc < 0 || kc > MAX_TOTAL_ITEMS) {
            return false;
        }
        long expected = (long) MRB1_HEADER_BYTES
            + (long) rc * (RECIPE_INFO_BYTES + 4L)
            + (long) ic * 8L
            + (long) kc * 8L;
        return expected <= MRB1_MAX_BYTES && expected == bytes.length;
    }

    /**
     * Deduplicates non-zero {@code u64} item hashes in first-seen order, capping at
     * {@link #MAX_ITEMS_PER_INGREDIENT}. Uses a linear scan for small inputs and a zero-boxing
     * open-addressing table for larger inputs.
     */
    public static long[] dedupHashes(long[] raw) {
        if (raw == null || raw.length == 0) {
            return EMPTY_LONGS;
        }
        if (raw.length <= 32) {
            long[] tmp = new long[raw.length];
            int n = 0;
            for (long h : raw) {
                if (h == 0L) {
                    continue;
                }
                boolean dup = false;
                for (int j = 0; j < n; j++) {
                    if (tmp[j] == h) {
                        dup = true;
                        break;
                    }
                }
                if (!dup) {
                    tmp[n++] = h;
                }
            }
            if (n == 0) {
                return EMPTY_LONGS;
            }
            return n == tmp.length ? tmp : Arrays.copyOf(tmp, n);
        }
        int cap = Math.min(raw.length, MAX_ITEMS_PER_INGREDIENT);
        int tableSize = Integer.highestOneBit(Math.max(64, cap * 2 - 1)) << 1;
        long[] table = new long[tableSize];
        int mask = tableSize - 1;
        long[] out = new long[cap];
        int n = 0;
        for (long h : raw) {
            if (h == 0L) {
                continue;
            }
            int slot = mix64To32(h) & mask;
            boolean dup = false;
            while (true) {
                long cur = table[slot];
                if (cur == 0L) {
                    table[slot] = h;
                    break;
                }
                if (cur == h) {
                    dup = true;
                    break;
                }
                slot = (slot + 1) & mask;
            }
            if (!dup) {
                out[n++] = h;
                if (n >= MAX_ITEMS_PER_INGREDIENT) {
                    break;
                }
            }
        }
        if (n == 0) {
            return EMPTY_LONGS;
        }
        return n == out.length ? out : Arrays.copyOf(out, n);
    }

    /**
     * Encodes {@code entries} into a validated, deterministic {@code MRB1} v1 snapshot sorted
     * strictly ascending by unsigned {@code id}.
     *
     * <p>Invalid entries (unknown kind, oversized ingredient list, or shaped grid mismatch) and
     * duplicate IDs (keeping the first after sorting) are skipped. Encoding stops cleanly before
     * any recipe that would exceed {@link #MAX_RECIPES}, {@link #MAX_TOTAL_INGREDIENTS},
     * {@link #MAX_TOTAL_ITEMS}, or {@link #MRB1_MAX_BYTES}, so no partial recipe is emitted.
     */
    public static byte[] encode(List<RecipeEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            byte[] empty = new byte[MRB1_HEADER_BYTES];
            putLe32(empty, 0, MRB1_MAGIC);
            putLe32(empty, 4, MRB1_VERSION);
            return empty;
        }
        ArrayList<RecipeEntry> sorted = new ArrayList<>(entries.size());
        for (RecipeEntry e : entries) {
            if (e != null && isValidKind(e.kind)) {
                sorted.add(e);
            }
        }
        sorted.sort((a, b) -> Integer.compareUnsigned(a.id, b.id));

        int estRecipes = Math.min(sorted.size(), MAX_RECIPES);
        ArrayList<RecipeEntry> kept = new ArrayList<>(estRecipes);
        int[] recIngStarts = new int[Math.max(16, estRecipes)];
        int[] ingStarts = new int[Math.max(64, Math.min(MAX_TOTAL_INGREDIENTS, estRecipes * 4))];
        int[] ingLens = new int[ingStarts.length];
        int ingCount = 0;

        long[] itemPool = new long[Math.max(64, Math.min(MAX_TOTAL_ITEMS, estRecipes * 4))];
        int itemCount = 0;
        HashMap<LongSliceKey, Integer> intern = new HashMap<>();

        boolean hasPrev = false;
        int prevId = 0;
        ArrayList<LongSliceKey> newlyInterned = new ArrayList<>(16);

        for (RecipeEntry e : sorted) {
            if (hasPrev && e.id == prevId) {
                continue;
            }
            if (kept.size() >= MAX_RECIPES) {
                break;
            }
            long[][] rawIngs = e.ingredients;
            int slotCount = rawIngs != null ? rawIngs.length : 0;
            if (slotCount > MAX_INGREDIENTS_PER_RECIPE) {
                continue;
            }
            if (e.kind == KIND_SHAPED) {
                if (e.width < 0 || e.width > 255 || e.height < 0 || e.height > 255) {
                    continue;
                }
                if (e.width * e.height != slotCount) {
                    continue;
                }
            }
            if (ingCount > MAX_TOTAL_INGREDIENTS - slotCount) {
                break;
            }

            int savedIngCount = ingCount;
            int savedItemCount = itemCount;
            newlyInterned.clear();
            boolean overflow = false;

            if (ingCount + slotCount > ingStarts.length) {
                int nextCap = Math.min(MAX_TOTAL_INGREDIENTS, Math.max(ingStarts.length * 2, ingCount + slotCount));
                ingStarts = Arrays.copyOf(ingStarts, nextCap);
                ingLens = Arrays.copyOf(ingLens, nextCap);
            }

            for (int s = 0; s < slotCount; s++) {
                long[] dedup = dedupHashes(rawIngs[s]);
                if (dedup.length == 0) {
                    ingStarts[ingCount] = 0;
                    ingLens[ingCount] = 0;
                    ingCount++;
                    continue;
                }
                LongSliceKey key = new LongSliceKey(dedup);
                Integer existing = intern.get(key);
                if (existing != null) {
                    ingStarts[ingCount] = existing.intValue();
                    ingLens[ingCount] = dedup.length;
                    ingCount++;
                    continue;
                }
                if (itemCount > MAX_TOTAL_ITEMS - dedup.length) {
                    overflow = true;
                    break;
                }
                if (itemCount + dedup.length > itemPool.length) {
                    int nextCap = Math.min(MAX_TOTAL_ITEMS, Math.max(itemPool.length * 2, itemCount + dedup.length));
                    itemPool = Arrays.copyOf(itemPool, nextCap);
                }
                int start = itemCount;
                System.arraycopy(dedup, 0, itemPool, start, dedup.length);
                itemCount += dedup.length;
                intern.put(key, Integer.valueOf(start));
                newlyInterned.add(key);
                ingStarts[ingCount] = start;
                ingLens[ingCount] = dedup.length;
                ingCount++;
            }

            long nextBytes = (long) MRB1_HEADER_BYTES
                + (long) (kept.size() + 1) * (RECIPE_INFO_BYTES + 4L)
                + (long) ingCount * 8L
                + (long) itemCount * 8L;
            if (overflow || nextBytes > MRB1_MAX_BYTES) {
                ingCount = savedIngCount;
                itemCount = savedItemCount;
                for (LongSliceKey k : newlyInterned) {
                    intern.remove(k);
                }
                break;
            }

            if (kept.size() >= recIngStarts.length) {
                recIngStarts = Arrays.copyOf(recIngStarts, Math.min(MAX_RECIPES, recIngStarts.length * 2));
            }
            recIngStarts[kept.size()] = savedIngCount;
            kept.add(e);
            prevId = e.id;
            hasPrev = true;
        }

        int rc = kept.size();
        int startsOff = MRB1_HEADER_BYTES + rc * RECIPE_INFO_BYTES;
        int ingsOff = startsOff + rc * 4;
        int itemsOff = ingsOff + ingCount * 8;
        int totalBytes = itemsOff + itemCount * 8;
        byte[] out = new byte[totalBytes];

        putLe32(out, 0, MRB1_MAGIC);
        putLe32(out, 4, MRB1_VERSION);
        putLe32(out, 8, rc);
        putLe32(out, 12, ingCount);
        putLe32(out, 16, itemCount);
        putLe32(out, 20, 0);

        for (int i = 0; i < rc; i++) {
            RecipeEntry e = kept.get(i);
            int off = MRB1_HEADER_BYTES + i * RECIPE_INFO_BYTES;
            int slotCount = e.ingredients != null ? e.ingredients.length : 0;
            int w = e.kind == KIND_SHAPED ? e.width : 0;
            int h = e.kind == KIND_SHAPED ? e.height : 0;
            int rCount = Math.max(0, e.resultCount);
            putLe32(out, off, e.id);
            out[off + 4] = (byte) e.kind;
            out[off + 5] = (byte) w;
            out[off + 6] = (byte) h;
            out[off + 7] = 0;
            putLe64(out, off + 8, e.resultHash);
            putLe64(out, off + 16, e.stationHash);
            putLe32(out, off + 24, rCount);
            putLe32(out, off + 28, slotCount);
            putLe32(out, startsOff + i * 4, recIngStarts[i]);
        }

        for (int j = 0; j < ingCount; j++) {
            int off = ingsOff + j * 8;
            putLe32(out, off, ingStarts[j]);
            putLe32(out, off + 4, ingLens[j]);
        }

        for (int k = 0; k < itemCount; k++) {
            putLe64(out, itemsOff + k * 8, itemPool[k]);
        }
        return out;
    }

    private static int mix64To32(long v) {
        long x = v ^ (v >>> 33);
        x *= 0xff51afd7ed558ccdL;
        x ^= x >>> 33;
        return (int) (x ^ (x >>> 32));
    }

    private static int getLe32(byte[] buf, int off) {
        return (buf[off] & 0xFF)
            | ((buf[off + 1] & 0xFF) << 8)
            | ((buf[off + 2] & 0xFF) << 16)
            | ((buf[off + 3] & 0xFF) << 24);
    }

    private static void putLe32(byte[] buf, int off, int v) {
        buf[off] = (byte) v;
        buf[off + 1] = (byte) (v >>> 8);
        buf[off + 2] = (byte) (v >>> 16);
        buf[off + 3] = (byte) (v >>> 24);
    }

    private static void putLe64(byte[] buf, int off, long v) {
        putLe32(buf, off, (int) v);
        putLe32(buf, off + 4, (int) (v >>> 32));
    }

    private static final class LongSliceKey {
        private final long[] values;
        private final int hash;

        LongSliceKey(long[] values) {
            this.values = values;
            this.hash = Arrays.hashCode(values);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof LongSliceKey other && Arrays.equals(this.values, other.values);
        }
    }
}
