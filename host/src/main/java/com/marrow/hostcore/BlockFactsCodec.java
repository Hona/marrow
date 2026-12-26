package com.marrow.hostcore;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic little-endian encoders for {@code MBF1} v1 block-state registry
 * snapshots and {@code MTL1} v1 registered item {@code DataComponents.TOOL} rule
 * tables consumed by {@code packages/engine/world_mirror/block_facts.blood}.
 */
public final class BlockFactsCodec {
    /** Little-endian magic tag for {@code MBF1} v1 ({@code "MBF1"}). */
    public static final int MBF1_MAGIC = 0x3146_424D;
    /** {@code MBF1} format version ({@code 1}). */
    public static final int MBF1_VERSION = 1;
    /** Fixed byte length of the {@code MBF1} v1 header ({@code 48}). */
    public static final int MBF1_HEADER_BYTES = 48;
    /** Maximum allowed {@code MBF1} payload size ({@code 32 MiB}). */
    public static final int MBF1_MAX_BYTES = 32 * 1024 * 1024;
    /** Maximum allowed {@code state_count} in {@code MBF1}. */
    public static final int MBF1_MAX_STATES = 1_048_576;
    /** Maximum allowed {@code index_cap} in {@code MBF1}. */
    public static final int MBF1_MAX_INDEX_CAP = 4_194_304;
    /** Bit 31 tag in {@code MBF1} {@code name_index} selecting a {@code default_entries} slot. */
    public static final int MBF1_INDEX_DEFAULT_BIT = 0x8000_0000;
    /** Empty slot sentinel in {@code MBF1} {@code name_index}. */
    public static final int MBF1_INDEX_EMPTY = 0xFFFF_FFFF;
    /**
     * {@code MBF1} header {@code flags} (offset 40) bit 0: a per-state
     * {@code (outline_first_box: u32, outline_box_count: u32)} table ({@code 8 * state_count}
     * bytes) sits immediately after {@code name_index} and before {@code names}, indexing the
     * same deduplicated {@code 6 * f32} box pool as collision boxes.
     */
    public static final int MBF1_FLAG_HAS_OUTLINES = 1;

    /** {@code BlockFacts.flags} bit 0: state exists in the block-state registry. */
    public static final int BLOCK_KNOWN = 1;
    /** {@code BlockFacts.flags} bit 1: state contains water. */
    public static final int BLOCK_FLUID_WATER = 2;
    /** {@code BlockFacts.flags} bit 2: state contains lava. */
    public static final int BLOCK_FLUID_LAVA = 4;
    /** {@code BlockFacts.flags} bit 3: state's fluid is a source block. */
    public static final int BLOCK_FLUID_SOURCE = 8;
    /** {@code BlockFacts.flags} bit 4: state can be replaced by block placement. */
    public static final int BLOCK_REPLACEABLE = 16;
    /** {@code BlockFacts.flags} bit 5: block is a {@code FallingBlock}. */
    public static final int BLOCK_FALLS = 32;
    /** {@code BlockFacts.flags} bit 6: state has a block entity. */
    public static final int BLOCK_ENTITY = 64;
    /** {@code BlockFacts.flags} bit 7: state requires a matching tool for drops. */
    public static final int BLOCK_NEEDS_TOOL = 128;
    /** {@code BlockFacts.flags} bit 8: collision or outline shape varies by position, neighbors, or context. */
    public static final int BLOCK_SHAPE_VARIES = 256;
    /** {@code BlockFacts.flags} bit 9: state contains any non-empty fluid (including modded fluids). */
    public static final int BLOCK_FLUID_ANY = 512;
    /** {@code BlockFacts.flags} bit 10: block is an {@code InfestedBlock}. */
    public static final int BLOCK_INFESTED = 1024;
    /** {@code BlockFacts.flags} bit 11: block is a {@code CropBlock}. */
    public static final int BLOCK_CROP = 2048;
    /** {@code BlockFacts.flags} bit 12: block implements {@code BonemealableBlock}. */
    public static final int BLOCK_BONEMEALABLE = 4096;
    /** {@code BlockFacts.flags} bit 13: state occludes adjacent faces ({@code BlockState.canOcclude()}). */
    public static final int BLOCK_OCCLUDES = 8192;
    /** {@code BlockFacts.flags} bit 14: state's outline shape is a full {@code 1x1x1} cube ({@code Block.isShapeFullBlock}). */
    public static final int BLOCK_FULL_CUBE = 16384;
    /** {@code BlockFacts.flags} bit 15: {@code DOWN} face is sturdy ({@code SupportType.FULL}). */
    public static final int BLOCK_STURDY_DOWN = 1 << 15;
    /** {@code BlockFacts.flags} bit 16: {@code UP} face is sturdy ({@code SupportType.FULL}). */
    public static final int BLOCK_STURDY_UP = 1 << 16;
    /** {@code BlockFacts.flags} bit 17: {@code NORTH} face is sturdy ({@code SupportType.FULL}). */
    public static final int BLOCK_STURDY_NORTH = 1 << 17;
    /** {@code BlockFacts.flags} bit 18: {@code SOUTH} face is sturdy ({@code SupportType.FULL}). */
    public static final int BLOCK_STURDY_SOUTH = 1 << 18;
    /** {@code BlockFacts.flags} bit 19: {@code WEST} face is sturdy ({@code SupportType.FULL}). */
    public static final int BLOCK_STURDY_WEST = 1 << 19;
    /** {@code BlockFacts.flags} bit 20: {@code EAST} face is sturdy ({@code SupportType.FULL}). */
    public static final int BLOCK_STURDY_EAST = 1 << 20;
    /** {@code BlockFacts.flags} bit 21: {@code DOWN} face supports center ({@code SupportType.CENTER}). */
    public static final int BLOCK_SUPPORT_CENTER_DOWN = 1 << 21;
    /** {@code BlockFacts.flags} bit 22: {@code UP} face supports center ({@code SupportType.CENTER}). */
    public static final int BLOCK_SUPPORT_CENTER_UP = 1 << 22;
    /** {@code BlockFacts.flags} bit 23: {@code Block.isExceptionForConnection(state)} is {@code true}. */
    public static final int BLOCK_CONNECT_EXCEPTION = 1 << 23;
    /** {@code BlockFacts.flags} bit 24: {@code BlockState.isSolidRender()} is {@code true}. */
    public static final int BLOCK_SOLID_RENDER = 1 << 24;
    /** {@code BlockFacts.flags} bit 25: {@code BlockState.isAir()} is {@code true}. */
    public static final int BLOCK_AIR = 1 << 25;
    /** {@code BlockFacts.flags} bit 26: {@code BlockState.getVisualShape} is empty (glass, panes, iron bars, powder snow). */
    public static final int BLOCK_VISUAL_EMPTY = 1 << 26;
    /** {@code BlockFacts.flags} bit 27: {@code BlockState.getVisualShape} is non-empty, differs from collision, and matches outline shape. */
    public static final int BLOCK_VISUAL_OUTLINE = 1 << 27;
    /** {@code BlockFacts.flags} bit 28: door, trapdoor, or fence gate that opens by hand ({@code BlockSetType.canOpenByHand()} for doors/trapdoors, or any {@code FenceGateBlock}). */
    public static final int BLOCK_OPENS_BY_HAND = 1 << 28;
    /** Sentinel block-state ID for unloaded sections or coordinates outside build height. */
    public static final int BLOCK_UNLOADED = 0xFFFF_FFFF;

    /** Little-endian magic tag for {@code MTL1} v1 ({@code "MTL1"}). */
    public static final int MTL1_MAGIC = 0x314C_544D;
    /** {@code MTL1} format version ({@code 1}). */
    public static final int MTL1_VERSION = 1;
    /** Fixed byte length of the {@code MTL1} v1 header ({@code 32}). */
    public static final int MTL1_HEADER_BYTES = 32;
    /** Maximum allowed {@code MTL1} payload size ({@code 16 MiB}). */
    public static final int MTL1_MAX_BYTES = 16 * 1024 * 1024;

    /** {@code MTL1} rule flag bit 0: rule specifies a mining speed override. */
    public static final int MTL1_RULE_HAS_SPEED = 1;
    /** {@code MTL1} rule flag bit 1: rule specifies a {@code correctForDrops} override. */
    public static final int MTL1_RULE_HAS_CORRECT = 2;
    /** {@code MTL1} rule flag bit 2: {@code correctForDrops} value when bit 1 is set. */
    public static final int MTL1_RULE_CORRECT_FOR_DROPS = 4;

    private static final int MBF1_FACT_BYTES = 16;
    private static final int MBF1_BOX_BYTES = 24;
    private static final int MBF1_SPAN_BYTES = 8;
    private static final int MBF1_DEFAULT_BYTES = 12;
    private static final int MBF1_MOD_MAP_BYTES = 8;
    private static final int MTL1_ITEM_BYTES = 24;
    private static final int MTL1_RULE_BYTES = 12;
    private static final float[] EMPTY_FLOATS = new float[0];

    private BlockFactsCodec() {}

    /**
     * One sampled block-state entry at its global {@code Block.BLOCK_STATE_REGISTRY} index.
     *
     * @param flags {@code BLOCK_*} bitmask ({@code 0} for an unknown/null slot)
     * @param hardness vanilla destroy speed (negative when unbreakable)
     * @param blockId dense {@code BuiltInRegistries.BLOCK} index, or {@code -1} when unknown
     * @param boxes flat {@code 6 * k} collision-box floats ({@code minX, minY, minZ, maxX, maxY, maxZ})
     * @param outlineBoxes flat {@code 6 * k} outline-box floats ({@code minX, minY, minZ, maxX, maxY, maxZ})
     * @param name canonical UTF-8 state name ({@code ns:path} or sorted {@code ns:path[k=v,...]})
     * @param isDefault {@code true} when this state is its block's {@code defaultBlockState()}
     */
    public record StateEntry(
        int flags,
        float hardness,
        int blockId,
        float[] boxes,
        float[] outlineBoxes,
        String name,
        boolean isDefault
    ) {
        /**
         * Creates a state entry whose outline shape equals its collision {@code boxes}.
         *
         * @param flags {@code BLOCK_*} bitmask ({@code 0} for an unknown/null slot)
         * @param hardness vanilla destroy speed (negative when unbreakable)
         * @param blockId dense {@code BuiltInRegistries.BLOCK} index, or {@code -1} when unknown
         * @param boxes flat {@code 6 * k} collision and outline floats
         * @param name canonical UTF-8 state name ({@code ns:path} or sorted {@code ns:path[k=v,...]})
         * @param isDefault {@code true} when this state is its block's {@code defaultBlockState()}
         */
        public StateEntry(
            int flags,
            float hardness,
            int blockId,
            float[] boxes,
            String name,
            boolean isDefault
        ) {
            this(flags, hardness, blockId, boxes, boxes, name, isDefault);
        }
    }

    /**
     * One {@code DataComponents.TOOL} rule against a dense {@code blockId} bitset.
     *
     * @param blockBits bitset of length {@code (blockCount + 63) / 64}
     * @param hasSpeed whether {@code speed} is present
     * @param speed mining speed override when {@code hasSpeed} is {@code true}
     * @param hasCorrect whether {@code correctForDrops} is present
     * @param correctForDrops drop-eligibility override when {@code hasCorrect} is {@code true}
     */
    public record ToolRuleEntry(
        long[] blockBits,
        boolean hasSpeed,
        float speed,
        boolean hasCorrect,
        boolean correctForDrops
    ) {}

    /**
     * One registered item's default {@code DataComponents.TOOL} definition.
     *
     * @param itemHash {@code Xxh64.hash("ns:path")} of the item (non-zero)
     * @param defaultMiningSpeed fallback mining speed when no speed rule matches
     * @param canDestroyInCreative {@code Tool.canDestroyBlocksInCreative()}
     * @param rules ordered {@code Tool.Rule} list
     */
    public record ToolItemEntry(
        long itemHash,
        float defaultMiningSpeed,
        boolean canDestroyInCreative,
        List<ToolRuleEntry> rules
    ) {}

    private static final class BoxSliceKey {
        final int[] bits;
        final int hash;

        BoxSliceKey(int[] bits) {
            this.bits = bits;
            this.hash = Arrays.hashCode(bits);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof BoxSliceKey other && Arrays.equals(this.bits, other.bits);
        }
    }

    private static final class BitsetKey {
        final long[] words;
        final int hash;

        BitsetKey(long[] words) {
            this.words = words;
            this.hash = Arrays.hashCode(words);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            return obj instanceof BitsetKey other && Arrays.equals(this.words, other.words);
        }
    }

    private static final class BoxPool {
        static final int NON_FINITE = -1;
        static final int OVERFLOW = -2;

        private final Map<BoxSliceKey, Integer> dedup = new HashMap<>();
        int[] bits = new int[256 * 6];
        int totalBoxes;

        int intern(float[] bx, int boxCount) {
            int[] keyBits = new int[boxCount * 6];
            for (int k = 0; k < keyBits.length; k++) {
                if (!Float.isFinite(bx[k])) {
                    return NON_FINITE;
                }
                keyBits[k] = canonicalFloatBits(bx[k]);
            }
            BoxSliceKey bk = new BoxSliceKey(keyBits);
            Integer existing = dedup.get(bk);
            if (existing != null) {
                return existing.intValue();
            }
            long needInts = ((long) totalBoxes + boxCount) * 6L;
            if (needInts * 4L > MBF1_MAX_BYTES) {
                return OVERFLOW;
            }
            if (needInts > bits.length) {
                int nextCap = Math.max((int) needInts, bits.length * 2);
                bits = Arrays.copyOf(bits, nextCap);
            }
            System.arraycopy(keyBits, 0, bits, totalBoxes * 6, keyBits.length);
            int first = totalBoxes;
            dedup.put(bk, Integer.valueOf(first));
            totalBoxes += boxCount;
            return first;
        }
    }

    private static int canonicalFloatBits(float v) {
        if (!Float.isFinite(v) || v == 0.0f) {
            return 0;
        }
        return Float.floatToRawIntBits(v);
    }

    private static int nextPow2AtLeast(long minVal) {
        long p = 1L;
        while (p < minVal && p <= MBF1_MAX_INDEX_CAP) {
            p <<= 1;
        }
        return p > MBF1_MAX_INDEX_CAP ? -1 : (int) p;
    }

    /**
     * Encodes {@code states} and {@code modDefToStateId} into a deterministic {@code MBF1} v1
     * byte array with {@link #MBF1_FLAG_HAS_OUTLINES} set, deduplicating identical collision-box
     * and outline-box slices in one shared box pool and sharing bare {@code ns:path} default-name
     * prefixes inside the UTF-8 string pool.
     *
     * @return encoded {@code MBF1} bytes, or {@code null} if limits are exceeded
     */
    public static byte[] encodeMbf1(
        int blockCount,
        List<StateEntry> states,
        Map<Integer, Integer> modDefToStateId
    ) {
        int stateCount = states != null ? states.size() : 0;
        if (blockCount < 0 || stateCount > MBF1_MAX_STATES) {
            return null;
        }
        int[] outFlags = new int[stateCount];
        int[] outHardBits = new int[stateCount];
        int[] outFirstBox = new int[stateCount];
        int[] outBoxCount = new int[stateCount];
        int[] outOutlineFirstBox = new int[stateCount];
        int[] outOutlineBoxCount = new int[stateCount];
        int[] outBlockId = new int[stateCount];
        int[] nameOff = new int[stateCount];
        int[] nameLen = new int[stateCount];
        byte[][] nameSlices = new byte[stateCount][];

        BoxPool boxPool = new BoxPool();

        List<int[]> defaults = new ArrayList<>();
        Map<String, Integer> seenDefaults = new HashMap<>();
        long totalNameBytes = 0L;
        int indexedCount = 0;

        for (int i = 0; i < stateCount; i++) {
            StateEntry e = states.get(i);
            if (e == null || (e.flags() & BLOCK_KNOWN) == 0) {
                outBlockId[i] = -1;
                continue;
            }
            outFlags[i] = e.flags();
            float h = Float.isFinite(e.hardness()) ? e.hardness() : -1.0f;
            outHardBits[i] = Float.floatToRawIntBits(h == 0.0f ? 0.0f : h);
            outBlockId[i] = (e.blockId() >= 0 && e.blockId() < blockCount) ? e.blockId() : -1;

            float[] bx = e.boxes() != null ? e.boxes() : EMPTY_FLOATS;
            int bc = bx.length / 6;
            if (bc > 0) {
                int first = boxPool.intern(bx, bc);
                if (first == BoxPool.OVERFLOW) {
                    return null;
                }
                if (first == BoxPool.NON_FINITE) {
                    outFlags[i] |= BLOCK_SHAPE_VARIES;
                } else {
                    outFirstBox[i] = first;
                    outBoxCount[i] = bc;
                }
            }

            float[] obx = e.outlineBoxes() != null ? e.outlineBoxes() : EMPTY_FLOATS;
            if (obx == bx) {
                outOutlineFirstBox[i] = outFirstBox[i];
                outOutlineBoxCount[i] = outBoxCount[i];
            } else {
                int obc = obx.length / 6;
                if (obc > 0) {
                    int first = boxPool.intern(obx, obc);
                    if (first == BoxPool.OVERFLOW) {
                        return null;
                    }
                    if (first == BoxPool.NON_FINITE) {
                        outFlags[i] |= BLOCK_SHAPE_VARIES;
                    } else {
                        outOutlineFirstBox[i] = first;
                        outOutlineBoxCount[i] = obc;
                    }
                }
            }

            String nm = e.name();
            if (nm != null && !nm.isEmpty()) {
                byte[] nb = nm.getBytes(StandardCharsets.UTF_8);
                if (totalNameBytes + nb.length > MBF1_MAX_BYTES) {
                    return null;
                }
                int off = (int) totalNameBytes;
                nameOff[i] = off;
                nameLen[i] = nb.length;
                nameSlices[i] = nb;
                totalNameBytes += nb.length;
                indexedCount++;

                if (e.isDefault()) {
                    int lb = nm.indexOf('[');
                    if (lb > 0) {
                        String base = nm.substring(0, lb);
                        if (!seenDefaults.containsKey(base)) {
                            int baseByteLen = -1;
                            for (int bi = 0; bi < nb.length; bi++) {
                                if (nb[bi] == (byte) '[') {
                                    baseByteLen = bi;
                                    break;
                                }
                            }
                            if (baseByteLen > 0) {
                                seenDefaults.put(base, Integer.valueOf(i));
                                defaults.add(new int[] { off, baseByteLen, i });
                                indexedCount++;
                            }
                        }
                    }
                }
            }
        }

        List<int[]> modPairs = new ArrayList<>();
        if (modDefToStateId != null && !modDefToStateId.isEmpty()) {
            for (Map.Entry<Integer, Integer> me : modDefToStateId.entrySet()) {
                if (me.getKey() == null || me.getValue() == null) {
                    continue;
                }
                int defIdx = me.getKey().intValue();
                int sid = me.getValue().intValue();
                if (defIdx < 0 || defIdx > HostCoreRuntime.MOD_BLOCK_STATE_MASK) {
                    continue;
                }
                if (sid < 0 || sid >= stateCount) {
                    continue;
                }
                modPairs.add(new int[] { defIdx, sid });
            }
            modPairs.sort(Comparator.comparingInt(a -> a[0]));
        }

        int defaultCount = defaults.size();
        int modCount = modPairs.size();
        if (defaultCount > MBF1_MAX_STATES) {
            return null;
        }
        int indexCap = 0;
        if (indexedCount > 0) {
            indexCap = nextPow2AtLeast(Math.max(4L, (long) indexedCount * 2L));
            if (indexCap < 0) {
                return null;
            }
        }

        int totalBoxes = boxPool.totalBoxes;
        int[] boxPoolBits = boxPool.bits;
        long total = MBF1_HEADER_BYTES
            + (long) stateCount * MBF1_FACT_BYTES
            + (long) stateCount * 4L
            + (long) totalBoxes * MBF1_BOX_BYTES
            + (long) stateCount * MBF1_SPAN_BYTES
            + (long) defaultCount * MBF1_DEFAULT_BYTES
            + (long) modCount * MBF1_MOD_MAP_BYTES
            + (long) indexCap * 4L
            + (long) stateCount * MBF1_SPAN_BYTES
            + totalNameBytes;
        if (total > MBF1_MAX_BYTES) {
            return null;
        }

        int totalLen = (int) total;
        byte[] out = new byte[totalLen];
        Xxh64.putLe32(out, 0, MBF1_MAGIC);
        Xxh64.putLe32(out, 4, MBF1_VERSION);
        Xxh64.putLe32(out, 8, totalLen);
        Xxh64.putLe32(out, 12, stateCount);
        Xxh64.putLe32(out, 16, blockCount);
        Xxh64.putLe32(out, 20, totalBoxes);
        Xxh64.putLe32(out, 24, defaultCount);
        Xxh64.putLe32(out, 28, modCount);
        Xxh64.putLe32(out, 32, (int) totalNameBytes);
        Xxh64.putLe32(out, 36, indexCap);
        Xxh64.putLe32(out, 40, MBF1_FLAG_HAS_OUTLINES);
        Xxh64.putLe32(out, 44, 0);

        int p = MBF1_HEADER_BYTES;
        for (int i = 0; i < stateCount; i++) {
            Xxh64.putLe32(out, p, outFlags[i]);
            Xxh64.putLe32(out, p + 4, outHardBits[i]);
            Xxh64.putLe32(out, p + 8, outFirstBox[i]);
            Xxh64.putLe32(out, p + 12, outBoxCount[i]);
            p += MBF1_FACT_BYTES;
        }
        for (int i = 0; i < stateCount; i++) {
            Xxh64.putLe32(out, p, outBlockId[i]);
            p += 4;
        }
        int totalBoxInts = totalBoxes * 6;
        for (int i = 0; i < totalBoxInts; i++) {
            Xxh64.putLe32(out, p, boxPoolBits[i]);
            p += 4;
        }
        for (int i = 0; i < stateCount; i++) {
            Xxh64.putLe32(out, p, nameOff[i]);
            Xxh64.putLe32(out, p + 4, nameLen[i]);
            p += MBF1_SPAN_BYTES;
        }
        for (int d = 0; d < defaultCount; d++) {
            int[] de = defaults.get(d);
            Xxh64.putLe32(out, p, de[0]);
            Xxh64.putLe32(out, p + 4, de[1]);
            Xxh64.putLe32(out, p + 8, de[2]);
            p += MBF1_DEFAULT_BYTES;
        }
        for (int m = 0; m < modCount; m++) {
            int[] mp = modPairs.get(m);
            Xxh64.putLe32(out, p, mp[0]);
            Xxh64.putLe32(out, p + 4, mp[1]);
            p += MBF1_MOD_MAP_BYTES;
        }

        int indexOff = p;
        int outlinesOff = indexOff + indexCap * 4;
        int op = outlinesOff;
        for (int i = 0; i < stateCount; i++) {
            Xxh64.putLe32(out, op, outOutlineFirstBox[i]);
            Xxh64.putLe32(out, op + 4, outOutlineBoxCount[i]);
            op += MBF1_SPAN_BYTES;
        }
        int namesOff = op;
        for (int i = 0; i < stateCount; i++) {
            byte[] nb = nameSlices[i];
            if (nb != null) {
                System.arraycopy(nb, 0, out, namesOff + nameOff[i], nb.length);
            }
        }

        if (indexCap > 0) {
            int[] idxTable = new int[indexCap];
            Arrays.fill(idxTable, MBF1_INDEX_EMPTY);
            int mask = indexCap - 1;
            for (int i = 0; i < stateCount; i++) {
                int len = nameLen[i];
                if (len == 0) {
                    continue;
                }
                long h = Xxh64.hash(out, namesOff + nameOff[i], len, 0L);
                int slot = (int) (h & mask);
                while (idxTable[slot] != MBF1_INDEX_EMPTY) {
                    slot = (slot + 1) & mask;
                }
                idxTable[slot] = i;
            }
            for (int d = 0; d < defaultCount; d++) {
                int[] de = defaults.get(d);
                long h = Xxh64.hash(out, namesOff + de[0], de[1], 0L);
                int slot = (int) (h & mask);
                while (idxTable[slot] != MBF1_INDEX_EMPTY) {
                    slot = (slot + 1) & mask;
                }
                idxTable[slot] = MBF1_INDEX_DEFAULT_BIT | d;
            }
            for (int i = 0; i < indexCap; i++) {
                Xxh64.putLe32(out, indexOff + i * 4, idxTable[i]);
            }
        }
        return out;
    }

    /**
     * Encodes registered item {@code DataComponents.TOOL} rules into a deterministic
     * {@code MTL1} v1 byte array sorted by unsigned {@code itemHash}, deduplicating
     * identical block bitsets.
     *
     * @return encoded {@code MTL1} bytes, or {@code null} if limits are exceeded
     */
    public static byte[] encodeMtl1(int blockCount, List<ToolItemEntry> items) {
        if (blockCount < 0) {
            return null;
        }
        int words = (int) (((long) blockCount + 63L) / 64L);
        List<ToolItemEntry> sorted = new ArrayList<>();
        if (items != null) {
            for (ToolItemEntry it : items) {
                if (it == null || it.itemHash() == 0L) {
                    continue;
                }
                if (!Float.isFinite(it.defaultMiningSpeed()) || it.defaultMiningSpeed() < 0.0f) {
                    continue;
                }
                sorted.add(it);
            }
        }
        sorted.sort((a, b) -> Long.compareUnsigned(a.itemHash(), b.itemHash()));
        // Deduplicate any duplicate itemHash, keeping the first occurrence.
        List<ToolItemEntry> unique = new ArrayList<>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            ToolItemEntry cur = sorted.get(i);
            if (i > 0 && cur.itemHash() == sorted.get(i - 1).itemHash()) {
                continue;
            }
            unique.add(cur);
        }

        Map<BitsetKey, Integer> setDedup = new HashMap<>();
        List<long[]> sets = new ArrayList<>();
        List<int[]> encRules = new ArrayList<>();
        int[] firstRule = new int[unique.size()];
        int[] ruleCount = new int[unique.size()];

        for (int i = 0; i < unique.size(); i++) {
            ToolItemEntry it = unique.get(i);
            firstRule[i] = encRules.size();
            List<ToolRuleEntry> rs = it.rules();
            if (rs == null || rs.isEmpty()) {
                continue;
            }
            int added = 0;
            for (ToolRuleEntry r : rs) {
                if (r == null) {
                    continue;
                }
                int rfl = 0;
                int spdBits = 0;
                if (r.hasSpeed() && Float.isFinite(r.speed()) && r.speed() >= 0.0f) {
                    rfl |= MTL1_RULE_HAS_SPEED;
                    spdBits = canonicalFloatBits(r.speed());
                }
                if (r.hasCorrect()) {
                    rfl |= MTL1_RULE_HAS_CORRECT;
                    if (r.correctForDrops()) {
                        rfl |= MTL1_RULE_CORRECT_FOR_DROPS;
                    }
                }
                if (rfl == 0) {
                    continue;
                }
                long[] norm = new long[words];
                if (r.blockBits() != null) {
                    System.arraycopy(r.blockBits(), 0, norm, 0, Math.min(words, r.blockBits().length));
                }
                int remBits = blockCount & 63;
                if (remBits != 0 && words > 0) {
                    norm[words - 1] &= (1L << remBits) - 1L;
                }
                BitsetKey bk = new BitsetKey(norm);
                Integer sidx = setDedup.get(bk);
                if (sidx == null) {
                    sidx = Integer.valueOf(sets.size());
                    sets.add(norm);
                    setDedup.put(bk, sidx);
                }
                encRules.add(new int[] { sidx.intValue(), rfl, spdBits });
                added++;
            }
            ruleCount[i] = added;
        }

        long total = MTL1_HEADER_BYTES
            + (long) unique.size() * MTL1_ITEM_BYTES
            + (long) encRules.size() * MTL1_RULE_BYTES
            + (long) sets.size() * (long) words * 8L;
        if (total > MTL1_MAX_BYTES) {
            return null;
        }

        int totalLen = (int) total;
        byte[] out = new byte[totalLen];
        Xxh64.putLe32(out, 0, MTL1_MAGIC);
        Xxh64.putLe32(out, 4, MTL1_VERSION);
        Xxh64.putLe32(out, 8, totalLen);
        Xxh64.putLe32(out, 12, blockCount);
        Xxh64.putLe32(out, 16, words);
        Xxh64.putLe32(out, 20, unique.size());
        Xxh64.putLe32(out, 24, encRules.size());
        Xxh64.putLe32(out, 28, sets.size());

        int p = MTL1_HEADER_BYTES;
        for (int i = 0; i < unique.size(); i++) {
            ToolItemEntry it = unique.get(i);
            ComponentInternBridge.putI64Le(out, p, it.itemHash());
            Xxh64.putLe32(out, p + 8, canonicalFloatBits(it.defaultMiningSpeed()));
            Xxh64.putLe32(out, p + 12, firstRule[i]);
            Xxh64.putLe32(out, p + 16, ruleCount[i]);
            Xxh64.putLe32(out, p + 20, it.canDestroyInCreative() ? 1 : 0);
            p += MTL1_ITEM_BYTES;
        }
        for (int[] er : encRules) {
            Xxh64.putLe32(out, p, er[0]);
            Xxh64.putLe32(out, p + 4, er[1]);
            Xxh64.putLe32(out, p + 8, er[2]);
            p += MTL1_RULE_BYTES;
        }
        for (long[] ws : sets) {
            for (int w = 0; w < words; w++) {
                ComponentInternBridge.putI64Le(out, p, ws[w]);
                p += 8;
            }
        }
        return out;
    }
}