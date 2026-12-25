package com.marrow.hostcore;

import java.util.Arrays;
import java.util.Objects;

/**
 * Zero-allocation, lock-free SPSC serializer and round-trip verifier for the
 * canonical 8 MiB off-heap {@code ChunkIngestRing}, matching
 * {@code packages/engine/chunk/ingest.blood} byte-for-byte.
 *
 * <p>Uses the 192-byte cache-line-isolated {@code wire.DualRingHeader}:
 * {@code HEAD = 0x00}, {@code TAIL = 0x40}, {@code CAP = 0x80},
 * {@code DROPPED = 0x88}, followed by a power-of-two circular byte buffer
 * starting at {@code 0xC0}. Every record is 8-byte aligned and stored
 * contiguously without splitting across the ring end; when remaining tail
 * bytes are smaller than {@code total_bytes}, the producer writes the
 * {@code 0xFFFFFFFF} wrap marker at offset {@code 0x00} of the tail and places
 * the record at data offset {@code 0}.
 *
 * <p>Canonical 32-byte little-endian {@code ChunkIngestRecord} header:
 * <ul>
 *   <li>{@code 0x00 total_bytes: u32 LE} ({@code 0xFFFFFFFF} wrap marker)</li>
 *   <li>{@code 0x04 op_mode: u8} ({@code 0=UNIFORM, 1=INDIRECT_PALETTED,
 *       2=DIRECT_GLOBAL, 3=LEGACY_1710_SPLIT, 4=UNIFORM_U32, 5=INDIRECT_PALETTED_U32,
 *       0xFE=UNLOAD_COLUMN, 0xFF=UNLOAD_SECTION})</li>
 *   <li>{@code 0x05 bpe: u8}</li>
 *   <li>{@code 0x06 flags: u16 LE} (bit 0 {@code PLAYER_EDIT}, bit 1 {@code HAS_SKY_ARRAY},
 *       bit 2 {@code HAS_BLOCK_ARRAY}, bit 3 {@code LEGACY_HAS_MSB}, bits 4..7 sky fill,
 *       bits 8..11 block fill, bit 12 {@code HAS_BIOMES_64})</li>
 *   <li>{@code 0x08 dim: i32 LE}</li>
 *   <li>{@code 0x0C sx: i32 LE}</li>
 *   <li>{@code 0x10 sy: i32 LE}</li>
 *   <li>{@code 0x14 sz: i32 LE}</li>
 *   <li>{@code 0x18 palette_len: u16 LE}</li>
 *   <li>{@code 0x1A long_count: u16 LE}</li>
 *   <li>{@code 0x1C generation: u32 LE}</li>
 * </ul>
 *
 * <p>Payload starting at {@code 0x20} (all sections little-endian):
 * for {@code OP_UNIFORM} / {@code OP_INDIRECT_PALETTED}, {@code u16[palette_len]} (zero-padded
 * to an 8-byte boundary); for {@code OP_UNIFORM_U32} / {@code OP_INDIRECT_PALETTED_U32},
 * {@code u32[palette_len]} (zero-padded to an 8-byte boundary); followed by
 * {@code u64[long_count]} (with {@code OP_DIRECT_GLOBAL} using {@code palette_len = 0} and
 * {@code bpe = 9..32}); for {@code OP_LEGACY_1710_SPLIT}, {@code 4096 B} LSB,
 * optional {@code 2048 B} MSB (when {@code FLAG_LEGACY_HAS_MSB} is set), and {@code 2048 B}
 * metadata nibbles. All data modes are followed by an optional {@code 2048 B} sky light nibble
 * array, optional {@code 2048 B} block light nibble array, and optional {@code 64 x u32}
 * ({@code 256 B}) biome ID array.
 */
public final class ChunkIngestBridge {
    // wire.DualRingHeader offsets (192 B, matching HostAbi and DualSpscRing).
    public static final long RING_OFF_HEAD = HostAbi.RING_OFF_HEAD;
    public static final long RING_OFF_TAIL = HostAbi.RING_OFF_TAIL;
    public static final long RING_OFF_CAP = HostAbi.RING_OFF_CAP;
    public static final long RING_OFF_DROPPED = HostAbi.RING_OFF_DROPPED;
    public static final long RING_HEADER_BYTES = HostAbi.RING_HEADER_BYTES;

    /** Default circular data capacity of {@code ChunkIngestRing} (8 MiB, power of two). */
    public static final long DEFAULT_RING_CAPACITY = 8L * 1024L * 1024L;

    /** Total off-heap byte size for the default 8 MiB ring ({@code 192 + 8,388,608}). */
    public static final long DEFAULT_RING_TOTAL_BYTES = RING_HEADER_BYTES + DEFAULT_RING_CAPACITY;

    /** Minimum power-of-two data capacity in bytes. */
    public static final long MIN_RING_CAPACITY = 64L;

    /** Maximum power-of-two data capacity in bytes (1 GiB). */
    public static final long MAX_RING_CAPACITY = 1L << 30;

    /** Fixed byte size of the {@code ChunkIngestRecord} header. */
    public static final int RECORD_HEADER_BYTES = 32;

    /** Required byte alignment of every record and payload sub-section. */
    public static final int RECORD_ALIGN_BYTES = 8;

    /** Sentinel written to {@code total_bytes} ({@code 0x00}) when wrapping to offset {@code 0}. */
    public static final int WRAP_MARKER = 0xFFFFFFFF;

    // ChunkIngestRecord header field offsets.
    public static final int REC_OFF_TOTAL_BYTES = 0x00;
    public static final int REC_OFF_OP_MODE = 0x04;
    public static final int REC_OFF_BPE = 0x05;
    public static final int REC_OFF_FLAGS = 0x06;
    public static final int REC_OFF_DIM = 0x08;
    public static final int REC_OFF_SX = 0x0C;
    public static final int REC_OFF_SY = 0x10;
    public static final int REC_OFF_SZ = 0x14;
    public static final int REC_OFF_PALETTE_LEN = 0x18;
    public static final int REC_OFF_LONG_COUNT = 0x1A;
    public static final int REC_OFF_GENERATION = 0x1C;
    public static final int REC_OFF_PAYLOAD = 0x20;

    // ChunkIngestRecord op_mode values (u8).
    public static final int OP_UNIFORM = 0;
    public static final int OP_INDIRECT_PALETTED = 1;
    public static final int OP_DIRECT_GLOBAL = 2;
    public static final int OP_LEGACY_1710_SPLIT = 3;
    public static final int OP_UNIFORM_U32 = 4;
    public static final int OP_INDIRECT_PALETTED_U32 = 5;
    public static final int OP_UNLOAD_COLUMN = 0xFE;
    public static final int OP_UNLOAD_SECTION = 0xFF;

    // ChunkIngestRecord flags bitmask (u16 LE).
    public static final int FLAG_PLAYER_EDIT = 1 << 0;
    public static final int FLAG_HAS_SKY_ARRAY = 1 << 1;
    public static final int FLAG_HAS_BLOCK_ARRAY = 1 << 2;
    public static final int FLAG_LEGACY_HAS_MSB = 0x0008;
    public static final int FLAG_SKY_FILL_SHIFT = 4;
    public static final int FLAG_SKY_FILL_MASK = 0x0F << FLAG_SKY_FILL_SHIFT;
    public static final int FLAG_BLOCK_FILL_SHIFT = 8;
    public static final int FLAG_BLOCK_FILL_MASK = 0x0F << FLAG_BLOCK_FILL_SHIFT;
    public static final int FLAG_HAS_BIOMES_64 = 1 << 12;
    /** Data record was queued for a light-only section update (no block edit). */
    public static final int FLAG_REASON_LIGHT_ONLY = 1 << 13;
    /** Data record was queued for a biome-only section update (no block edit). */
    public static final int FLAG_REASON_BIOME_ONLY = 1 << 14;
    /** Data record is the last currently queued section of its chunk column. */
    public static final int FLAG_COLUMN_END = 1 << 15;
    /** Bitmask of data-record metadata flags (bits 13..15, forbidden on unload records). */
    public static final int FLAG_META_MASK =
        FLAG_REASON_LIGHT_ONLY | FLAG_REASON_BIOME_ONLY | FLAG_COLUMN_END;

    /** Bitmask of all defined {@code flags} bits accepted by canonical records ({@code 0xFFFF}). */
    public static final int VALID_FLAGS_MASK =
        FLAG_PLAYER_EDIT
            | FLAG_HAS_SKY_ARRAY
            | FLAG_HAS_BLOCK_ARRAY
            | FLAG_LEGACY_HAS_MSB
            | FLAG_SKY_FILL_MASK
            | FLAG_BLOCK_FILL_MASK
            | FLAG_HAS_BIOMES_64
            | FLAG_META_MASK;

    private static final int OPTIONAL_ARRAYS_MASK =
        FLAG_HAS_SKY_ARRAY | FLAG_HAS_BLOCK_ARRAY | FLAG_LEGACY_HAS_MSB | FLAG_HAS_BIOMES_64;
    private static final int UNLOAD_FORBIDDEN_FLAGS_MASK =
        OPTIONAL_ARRAYS_MASK | FLAG_META_MASK;

    // Section geometry and packing constants.
    public static final int SECTION_VOLUME = 4096;
    public static final int LEGACY_LSB_BYTES = 4096;
    public static final int LEGACY_MSB_BYTES = 2048;
    public static final int LEGACY_META_BYTES = 2048;
    public static final int LEGACY_BODY_BYTES = LEGACY_LSB_BYTES + LEGACY_META_BYTES;
    public static final int LEGACY_BODY_WITH_MSB_BYTES =
        LEGACY_LSB_BYTES + LEGACY_MSB_BYTES + LEGACY_META_BYTES;
    public static final int LIGHT_ARRAY_BYTES = 2048;
    public static final int BIOME_COUNT = 64;
    public static final int BIOME_ARRAY_BYTES = BIOME_COUNT * 4;
    public static final int MAX_INDIRECT_BPE = 8;
    public static final int MIN_DIRECT_BPE = 9;
    public static final int MAX_DIRECT_BPE = 32;
    public static final int DIRECT_BPE_15 = 15;
    public static final int DIRECT_BPE_16 = 16;
    public static final int DIRECT_BPE_32 = 32;
    public static final int DIRECT_LONG_COUNT = 1024;
    /** Maximum {@code SimpleBitStorage} {@code long[]} length for 4,096 voxels ({@code bpe = 22..32}). */
    public static final int MAX_DIRECT_LONG_COUNT = 2048;
    /** Maximum canonical {@code ChunkIngestRecord} byte length ({@code 20,768 B}). */
    public static final int MAX_RECORD_BYTES =
        RECORD_HEADER_BYTES + (MAX_DIRECT_LONG_COUNT * 8) + (LIGHT_ARRAY_BYTES * 2) + BIOME_ARRAY_BYTES;
    public static final int MAX_INDIRECT_PALETTE_LEN = 256;
    public static final int MAX_U16 = 0xFFFF;
    public static final int MAX_LIGHT_FILL = 15;

    // Canonical Face6 ordinals and 6x6 symmetric 36-bit cave-visibility bitmask constants
    // matching prim.Face6 and perf_terrain/occlusion.blood in MarrowMC/vessel.
    public static final int FACE_DOWN = 0;
    public static final int FACE_UP = 1;
    public static final int FACE_NORTH = 2;
    public static final int FACE_SOUTH = 3;
    public static final int FACE_WEST = 4;
    public static final int FACE_EAST = 5;
    public static final int FACE_COUNT = 6;
    public static final int OPAQUE_WORDS = SECTION_VOLUME / 64;
    /** Minimum opaque full cubes required to disconnect any pair of faces in a 16x16x16 section. */
    public static final int MIN_CUT_OPAQUE = 256;
    /** Packed 36-bit visibility mask for a completely opaque section (no open faces). */
    public static final long VIS_MASK_NONE = 0L;
    /** Packed 36-bit visibility mask when all 6 faces are open and mutually visible. */
    public static final long VIS_MASK_ALL = 0xFFFFFFFFFL;
    /** Compact 21-bit SectionVisMatrix mask matching perf_terrain.VIS_ALL. */
    public static final int VIS_MATRIX21_ALL = 0x003F7FFF;
    private static final int VIS_MATRIX21_DIAG_SHIFT = 16;
    private static final int VIS_ALL_FACES = 0x3F;
    private static final int[] VIS_PAIR_ROW_OFF = new int[] { 0, 5, 9, 12, 14, 15 };

    private static final short[] EMPTY_SHORTS = new short[0];
    private static final int[] EMPTY_INTS = new int[0];
    private static final long[] EMPTY_LONGS = new long[0];

    private ChunkIngestBridge() {}

    /**
     * Reusable mutable container holding one decoded {@code ChunkIngestRecord}.
     *
     * <p>Use {@link #preallocated()} for steady-state zero-allocation reads with
     * {@link #readSection(OffHeapRegion, SectionRecord)}. When a section omits sky light,
     * block light, or biomes, the corresponding {@code has*()} accessor returns {@code false};
     * backing arrays are retained for reuse rather than cleared to {@code null}.
     */
    public static final class SectionRecord {
        public int totalBytes;
        public int opMode;
        public int bpe;
        public int flags;
        public int dim;
        public int sx;
        public int sy;
        public int sz;
        public int paletteLen;
        public int longCount;
        public int generation;
        public short[] palette = EMPTY_SHORTS;
        /** Unsigned 32-bit palette entries populated by {@link #readSection} for all uniform and indirect modes. */
        public int[] paletteU32 = EMPTY_INTS;
        public long[] longs = EMPTY_LONGS;
        public byte[] legacyLsb;
        public byte[] legacyMsb;
        public byte[] legacyMeta;
        public byte[] skyLight;
        public byte[] blockLight;
        public int[] biomes;

        /** Creates an empty record whose backing arrays grow lazily on demand. */
        public SectionRecord() {}

        /** Creates a record pre-sized for full indirect, direct (up to 32 bpe), and legacy 1.7.10 sections plus light and biomes. */
        public static SectionRecord preallocated() {
            SectionRecord rec = new SectionRecord();
            rec.palette = new short[MAX_INDIRECT_PALETTE_LEN];
            rec.paletteU32 = new int[MAX_INDIRECT_PALETTE_LEN];
            rec.longs = new long[MAX_DIRECT_LONG_COUNT];
            rec.legacyLsb = new byte[LEGACY_LSB_BYTES];
            rec.legacyMsb = new byte[LEGACY_MSB_BYTES];
            rec.legacyMeta = new byte[LEGACY_META_BYTES];
            rec.skyLight = new byte[LIGHT_ARRAY_BYTES];
            rec.blockLight = new byte[LIGHT_ARRAY_BYTES];
            rec.biomes = new int[BIOME_COUNT];
            return rec;
        }

        /** Returns {@code true} if {@link #FLAG_PLAYER_EDIT} is set. */
        public boolean isPlayerEdit() {
            return (flags & FLAG_PLAYER_EDIT) != 0;
        }

        /** Returns {@code true} if a 2,048-byte sky light nibble array was decoded into {@link #skyLight}. */
        public boolean hasSkyArray() {
            return (flags & FLAG_HAS_SKY_ARRAY) != 0;
        }

        /** Returns {@code true} if a 2,048-byte block light nibble array was decoded into {@link #blockLight}. */
        public boolean hasBlockArray() {
            return (flags & FLAG_HAS_BLOCK_ARRAY) != 0;
        }

        /** Returns {@code true} if a 2,048-byte legacy 1.7.10 MSB nibble array was decoded into {@link #legacyMsb}. */
        public boolean hasLegacyMsb() {
            return (flags & FLAG_LEGACY_HAS_MSB) != 0;
        }

        /** Returns {@code true} if a 64-entry {@code u32} biome array was decoded into {@link #biomes}. */
        public boolean hasBiomes64() {
            return (flags & FLAG_HAS_BIOMES_64) != 0;
        }

        /** Returns {@code true} if {@link #FLAG_REASON_LIGHT_ONLY} is set. */
        public boolean isReasonLightOnly() {
            return (flags & FLAG_REASON_LIGHT_ONLY) != 0;
        }

        /** Returns {@code true} if {@link #FLAG_REASON_BIOME_ONLY} is set. */
        public boolean isReasonBiomeOnly() {
            return (flags & FLAG_REASON_BIOME_ONLY) != 0;
        }

        /** Returns {@code true} if {@link #FLAG_COLUMN_END} is set. */
        public boolean isColumnEnd() {
            return (flags & FLAG_COLUMN_END) != 0;
        }

        /** Returns the uniform sky-light fill nibble ({@code 0..15}) from {@code flags} bits 4..7. */
        public int skyFill() {
            return ChunkIngestBridge.skyFill(flags);
        }

        /** Returns the uniform block-light fill nibble ({@code 0..15}) from {@code flags} bits 8..11. */
        public int blockFill() {
            return ChunkIngestBridge.blockFill(flags);
        }

        /** Returns {@code true} if this record is {@link #OP_UNLOAD_SECTION} or {@link #OP_UNLOAD_COLUMN}. */
        public boolean isUnload() {
            return opMode == OP_UNLOAD_SECTION || opMode == OP_UNLOAD_COLUMN;
        }

        /** Returns {@code true} if this record is {@link #OP_UNIFORM} or {@link #OP_UNIFORM_U32}. */
        public boolean isUniform() {
            return opMode == OP_UNIFORM || opMode == OP_UNIFORM_U32;
        }

        /** Returns {@code true} if this record carries a {@code u32} palette ({@link #OP_UNIFORM_U32} or {@link #OP_INDIRECT_PALETTED_U32}). */
        public boolean hasU32Palette() {
            return isU32PaletteOp(opMode);
        }

        /**
         * Zeroes any already-allocated payload backing arrays without releasing them so
         * reused records never leak stale voxel, light, or biome bytes across unloads.
         */
        public void clearPayloads() {
            if (palette != null && palette.length > 0) {
                Arrays.fill(palette, (short) 0);
            }
            if (paletteU32 != null && paletteU32.length > 0) {
                Arrays.fill(paletteU32, 0);
            }
            if (longs != null && longs.length > 0) {
                Arrays.fill(longs, 0L);
            }
            if (legacyLsb != null && legacyLsb.length > 0) {
                Arrays.fill(legacyLsb, (byte) 0);
            }
            if (legacyMsb != null && legacyMsb.length > 0) {
                Arrays.fill(legacyMsb, (byte) 0);
            }
            if (legacyMeta != null && legacyMeta.length > 0) {
                Arrays.fill(legacyMeta, (byte) 0);
            }
            if (skyLight != null && skyLight.length > 0) {
                Arrays.fill(skyLight, (byte) 0);
            }
            if (blockLight != null && blockLight.length > 0) {
                Arrays.fill(blockLight, (byte) 0);
            }
            if (biomes != null && biomes.length > 0) {
                Arrays.fill(biomes, 0);
            }
        }

        /** Resets all scalar fields and zeroes retained payload backing arrays. */
        public void reset() {
            totalBytes = 0;
            opMode = 0;
            bpe = 0;
            flags = 0;
            dim = 0;
            sx = 0;
            sy = 0;
            sz = 0;
            paletteLen = 0;
            longCount = 0;
            generation = 0;
            clearPayloads();
        }

        void ensurePalette(int len) {
            if (palette == null || palette.length < len) {
                palette = len == 0 ? EMPTY_SHORTS : new short[len];
            }
        }

        void ensurePaletteU32(int len) {
            if (paletteU32 == null || paletteU32.length < len) {
                paletteU32 = len == 0 ? EMPTY_INTS : new int[len];
            }
        }

        void ensureLongs(int len) {
            if (longs == null || longs.length < len) {
                longs = len == 0 ? EMPTY_LONGS : new long[len];
            }
        }

        void ensureLegacyLsb() {
            if (legacyLsb == null || legacyLsb.length < LEGACY_LSB_BYTES) {
                legacyLsb = new byte[LEGACY_LSB_BYTES];
            }
        }

        void ensureLegacyMsb() {
            if (legacyMsb == null || legacyMsb.length < LEGACY_MSB_BYTES) {
                legacyMsb = new byte[LEGACY_MSB_BYTES];
            }
        }

        void ensureLegacyMeta() {
            if (legacyMeta == null || legacyMeta.length < LEGACY_META_BYTES) {
                legacyMeta = new byte[LEGACY_META_BYTES];
            }
        }

        void ensureSkyLight() {
            if (skyLight == null || skyLight.length < LIGHT_ARRAY_BYTES) {
                skyLight = new byte[LIGHT_ARRAY_BYTES];
            }
        }

        void ensureBlockLight() {
            if (blockLight == null || blockLight.length < LIGHT_ARRAY_BYTES) {
                blockLight = new byte[LIGHT_ARRAY_BYTES];
            }
        }

        void ensureBiomes() {
            if (biomes == null || biomes.length < BIOME_COUNT) {
                biomes = new int[BIOME_COUNT];
            }
        }
    }

    /**
     * Reusable caller-owned BFS scratch storage for zero-allocation cave-visibility computation
     * via {@link #computeCaveVisibilityMask(long[], VisibilityScratch)}. Not thread-safe.
     */
    public static final class VisibilityScratch {
        final short[] queue = new short[SECTION_VOLUME];
        final long[] visited = new long[OPAQUE_WORDS];

        /** Creates a preallocated reusable scratch buffer. */
        public VisibilityScratch() {}

        /** Clears the visited bitset and BFS queue buffer. */
        public void clear() {
            Arrays.fill(visited, 0L);
            Arrays.fill(queue, (short) 0);
        }
    }

    /** Returns {@code true} if {@code capacity} is a supported power-of-two ring data capacity. */
    public static boolean isValidCapacity(long capacity) {
        return capacity >= MIN_RING_CAPACITY
            && capacity <= MAX_RING_CAPACITY
            && (capacity & (capacity - 1L)) == 0L;
    }

    /** Returns {@code 192 + dataCapacity} after validating {@code dataCapacity}. */
    public static long totalBytesForCapacity(long dataCapacity) {
        validateCapacity(dataCapacity);
        return RING_HEADER_BYTES + dataCapacity;
    }

    /** Allocates and initializes a 128-byte-aligned 8 MiB {@code ChunkIngestRing}. */
    public static OffHeapRegion allocateRing(NativeBackend backend) {
        return allocateRing(backend, DEFAULT_RING_CAPACITY);
    }

    /** Allocates and initializes a 128-byte-aligned {@code ChunkIngestRing} with {@code dataCapacity}. */
    public static OffHeapRegion allocateRing(NativeBackend backend, long dataCapacity) {
        Objects.requireNonNull(backend, "backend");
        validateCapacity(dataCapacity);
        OffHeapRegion region = backend.allocAligned(RING_HEADER_BYTES + dataCapacity, HostAbi.ALIGNMENT);
        return initRing(region, dataCapacity);
    }

    /** Initializes {@code region} with a 192-byte {@code wire.DualRingHeader} for {@code dataCapacity}. */
    public static OffHeapRegion initRing(OffHeapRegion region, long dataCapacity) {
        Objects.requireNonNull(region, "region");
        validateAlignment(region);
        validateCapacity(dataCapacity);
        long required = RING_HEADER_BYTES + dataCapacity;
        if (region.byteSize() < required) {
            throw new IllegalArgumentException(
                "Region too small for ChunkIngestRing: need " + required + " B, got " + region.byteSize() + " B"
            );
        }
        region.fillZero(0L, RING_HEADER_BYTES);
        region.storeLongRelease(RING_OFF_DROPPED, 0L);
        region.storeLongRelease(RING_OFF_TAIL, 0L);
        region.storeLongRelease(RING_OFF_HEAD, 0L);
        // Publish capacity last with release ordering so peer readers acquire-loading CAP observe zeroed header fields.
        region.storeLongRelease(RING_OFF_CAP, dataCapacity);
        return region;
    }

    /** Resets cursors and overflow drop count while preserving capacity (single-threaded only). */
    public static void resetRing(OffHeapRegion ring) {
        readValidatedCapacity(ring);
        ring.storeLongRelease(RING_OFF_DROPPED, 0L);
        ring.storeLongRelease(RING_OFF_TAIL, 0L);
        ring.storeLongRelease(RING_OFF_HEAD, 0L);
    }

    /** Returns the validated circular data capacity in bytes. */
    public static long capacity(OffHeapRegion ring) {
        return readValidatedCapacity(ring);
    }

    /** Returns the producer head cursor with acquire ordering. */
    public static long head(OffHeapRegion ring) {
        Objects.requireNonNull(ring, "ring");
        return ring.loadLongAcquire(RING_OFF_HEAD);
    }

    /** Returns the consumer tail cursor with acquire ordering. */
    public static long tail(OffHeapRegion ring) {
        Objects.requireNonNull(ring, "ring");
        return ring.loadLongAcquire(RING_OFF_TAIL);
    }

    /** Returns the monotonic overflow drop count with acquire ordering. */
    public static long dropped(OffHeapRegion ring) {
        Objects.requireNonNull(ring, "ring");
        return ring.loadLongAcquire(RING_OFF_DROPPED);
    }

    /** Returns currently queued bytes (including any active wrap padding). */
    public static long usedBytes(OffHeapRegion ring) {
        Objects.requireNonNull(ring, "ring");
        for (;;) {
            long tailBefore = ring.loadLongAcquire(RING_OFF_TAIL);
            long head = ring.loadLongAcquire(RING_OFF_HEAD);
            long tailAfter = ring.loadLongAcquire(RING_OFF_TAIL);
            if (tailBefore == tailAfter) {
                return head - tailBefore;
            }
        }
    }

    /** Returns approximate free bytes remaining in the circular buffer. */
    public static long freeBytes(OffHeapRegion ring) {
        long cap = readValidatedCapacity(ring);
        long tail = ring.loadLongAcquire(RING_OFF_TAIL);
        long head = ring.loadLongAcquire(RING_OFF_HEAD);
        long used = head - tail;
        return Long.compareUnsigned(used, cap) >= 0 ? 0L : (cap - used);
    }

    /** Returns {@code true} when {@code head == tail}. */
    public static boolean isEmpty(OffHeapRegion ring) {
        Objects.requireNonNull(ring, "ring");
        return ring.loadLongAcquire(RING_OFF_HEAD) == ring.loadLongAcquire(RING_OFF_TAIL);
    }

    /**
     * Returns {@code true} when the producer can currently append a contiguous 8-byte-aligned
     * record of {@code totalBytes} (including any required wrap marker padding) without overflowing
     * {@code ring}. Does not mutate cursors or increment {@link #RING_OFF_DROPPED}.
     */
    public static boolean hasSpace(OffHeapRegion ring, int totalBytes) {
        long cap = readValidatedCapacity(ring);
        if (totalBytes <= 0 || totalBytes > cap) {
            return false;
        }
        long head = ring.getLong(RING_OFF_HEAD);
        long tail = ring.loadLongAcquire(RING_OFF_TAIL);
        if ((head & 7L) != 0L || (tail & 7L) != 0L) {
            return false;
        }
        long used = head - tail;
        if (Long.compareUnsigned(used, cap) > 0) {
            return false;
        }
        long free = cap - used;
        long wPos = head & (cap - 1L);
        long tailRem = cap - wPos;
        long advance = totalBytes > tailRem ? (tailRem + totalBytes) : totalBytes;
        return Long.compareUnsigned(advance, free) <= 0;
    }

    /**
     * Returns the repeated 4-bit nibble ({@code 0..15}) when every byte in {@code data[0..length)}
     * has both nibbles equal to that value, or {@code -1} when {@code data} is non-uniform or empty.
     */
    public static int uniformNibble(byte[] data, int length) {
        if (data == null || length <= 0 || length > data.length) {
            return -1;
        }
        byte first = data[0];
        int lo = first & 0x0F;
        if (lo != ((first >>> 4) & 0x0F)) {
            return -1;
        }
        for (int i = 1; i < length; i++) {
            if (data[i] != first) {
                return -1;
            }
        }
        return lo;
    }

    /** Rounds a non-negative byte count up to the next multiple of 8. */
    public static int align8(int bytes) {
        if (bytes < 0 || bytes > Integer.MAX_VALUE - 7) {
            throw new IllegalArgumentException("Invalid byte length for 8-byte alignment: " + bytes);
        }
        return (bytes + 7) & ~7;
    }

    /** Returns {@code true} if {@code opMode} is a defined {@code OP_*} constant. */
    public static boolean isValidOpMode(int opMode) {
        return opMode == OP_UNIFORM
            || opMode == OP_INDIRECT_PALETTED
            || opMode == OP_DIRECT_GLOBAL
            || opMode == OP_LEGACY_1710_SPLIT
            || opMode == OP_UNIFORM_U32
            || opMode == OP_INDIRECT_PALETTED_U32
            || opMode == OP_UNLOAD_COLUMN
            || opMode == OP_UNLOAD_SECTION;
    }

    /** Returns {@code true} if {@code opMode} encodes {@code u32} LE palette entries. */
    public static boolean isU32PaletteOp(int opMode) {
        return opMode == OP_UNIFORM_U32 || opMode == OP_INDIRECT_PALETTED_U32;
    }

    /**
     * Returns the exact {@code SimpleBitStorage} non-spanning {@code long[]} length for a
     * 4,096-voxel section at {@code bpe} ({@code 0..32}), matching
     * {@code packages/engine/chunk/ingest.blood}.
     */
    public static int requiredLongCount(int bpe) {
        if (bpe == 0) {
            return 0;
        }
        if (bpe >= 1 && bpe <= MAX_DIRECT_BPE) {
            int entriesPerLong = 64 / bpe;
            return (SECTION_VOLUME + entriesPerLong - 1) / entriesPerLong;
        }
        throw new IllegalArgumentException("Unsupported bitsPerEntry: " + bpe);
    }

    /** Returns the canonical compact {@code op_mode} for {@code bpe} ({@code 0}, {@code 1..8}, or {@code 9..32}). */
    public static int opModeForBpe(int bpe) {
        if (bpe == 0) {
            return OP_UNIFORM;
        }
        if (bpe >= 1 && bpe <= MAX_INDIRECT_BPE) {
            return OP_INDIRECT_PALETTED;
        }
        if (bpe >= MIN_DIRECT_BPE && bpe <= MAX_DIRECT_BPE) {
            return OP_DIRECT_GLOBAL;
        }
        throw new IllegalArgumentException("Unsupported bitsPerEntry: " + bpe);
    }

    /** Returns the 8-byte-padded byte length of {@code u16[paletteLen]}. */
    public static int palettePaddedBytes(int paletteLen) {
        if (paletteLen < 0 || paletteLen > MAX_U16) {
            throw new IllegalArgumentException("paletteLen out of u16 range: " + paletteLen);
        }
        return align8(paletteLen * 2);
    }

    /** Returns the 8-byte-padded byte length of {@code u32[paletteLen]}. */
    public static int palettePaddedBytesU32(int paletteLen) {
        if (paletteLen < 0 || paletteLen > MAX_U16) {
            throw new IllegalArgumentException("paletteLen out of u16 range: " + paletteLen);
        }
        return align8(paletteLen * 4);
    }

    /**
     * Computes the exact 8-byte-aligned {@code total_bytes} of one {@code ChunkIngestRecord},
     * including the fixed {@code 6,144 B} or {@code 8,192 B} split body for
     * {@link #OP_LEGACY_1710_SPLIT}.
     */
    public static int computeRecordBytes(int opMode, int paletteLen, int longCount, int flags) {
        if (!isValidOpMode(opMode)) {
            throw new IllegalArgumentException("Unsupported opMode: " + opMode);
        }
        if ((flags & ~VALID_FLAGS_MASK) != 0) {
            throw new IllegalArgumentException("Unsupported flags bits set: 0x" + Integer.toHexString(flags));
        }
        if (paletteLen < 0 || paletteLen > MAX_U16) {
            throw new IllegalArgumentException("paletteLen out of u16 range: " + paletteLen);
        }
        if (longCount < 0 || longCount > MAX_U16) {
            throw new IllegalArgumentException("longCount out of u16 range: " + longCount);
        }
        if (opMode == OP_UNLOAD_SECTION || opMode == OP_UNLOAD_COLUMN) {
            if (paletteLen != 0 || longCount != 0 || (flags & UNLOAD_FORBIDDEN_FLAGS_MASK) != 0) {
                throw new IllegalArgumentException("Unload records must have zero payload and no array or meta flags");
            }
            return RECORD_HEADER_BYTES;
        }
        int body;
        if (opMode == OP_LEGACY_1710_SPLIT) {
            if (paletteLen != 0 || longCount != 0) {
                throw new IllegalArgumentException("OP_LEGACY_1710_SPLIT requires paletteLen=0 and longCount=0");
            }
            body = (flags & FLAG_LEGACY_HAS_MSB) != 0 ? LEGACY_BODY_WITH_MSB_BYTES : LEGACY_BODY_BYTES;
        } else {
            if ((flags & FLAG_LEGACY_HAS_MSB) != 0) {
                throw new IllegalArgumentException("FLAG_LEGACY_HAS_MSB is only valid for OP_LEGACY_1710_SPLIT");
            }
            int palBytes = isU32PaletteOp(opMode)
                ? palettePaddedBytesU32(paletteLen)
                : palettePaddedBytes(paletteLen);
            body = palBytes + (longCount * 8);
        }
        return RECORD_HEADER_BYTES + body + optionalTailBytes(flags);
    }

    /**
     * Computes the exact 8-byte-aligned {@code total_bytes} of one compact {@code u16}-palette
     * or direct {@code ChunkIngestRecord}. For {@link #OP_LEGACY_1710_SPLIT},
     * {@link #OP_UNIFORM_U32}, or {@link #OP_INDIRECT_PALETTED_U32}, call
     * {@link #computeRecordBytes(int, int, int, int)}.
     */
    public static int computeRecordBytes(int paletteLen, int longCount, int flags) {
        if (paletteLen < 0 || paletteLen > MAX_U16) {
            throw new IllegalArgumentException("paletteLen out of u16 range: " + paletteLen);
        }
        if (longCount < 0 || longCount > MAX_U16) {
            throw new IllegalArgumentException("longCount out of u16 range: " + longCount);
        }
        return RECORD_HEADER_BYTES + palettePaddedBytes(paletteLen) + (longCount * 8) + optionalTailBytes(flags);
    }

    private static int optionalTailBytes(int flags) {
        int extra = 0;
        if ((flags & FLAG_HAS_SKY_ARRAY) != 0) {
            extra += LIGHT_ARRAY_BYTES;
        }
        if ((flags & FLAG_HAS_BLOCK_ARRAY) != 0) {
            extra += LIGHT_ARRAY_BYTES;
        }
        if ((flags & FLAG_HAS_BIOMES_64) != 0) {
            extra += BIOME_ARRAY_BYTES;
        }
        return extra;
    }

    /** Packs the canonical 16-bit {@code ChunkIngestRecord.flags} word. */
    public static int packFlags(
        boolean playerEdit,
        boolean hasSkyArray,
        boolean hasBlockArray,
        int skyFill,
        int blockFill,
        boolean hasBiomes64
    ) {
        return packFlags(playerEdit, hasSkyArray, hasBlockArray, skyFill, blockFill, hasBiomes64, 0);
    }

    /**
     * Packs the canonical 16-bit {@code ChunkIngestRecord.flags} word including optional
     * {@link #FLAG_META_MASK} bits (13..15).
     */
    public static int packFlags(
        boolean playerEdit,
        boolean hasSkyArray,
        boolean hasBlockArray,
        int skyFill,
        int blockFill,
        boolean hasBiomes64,
        int extraFlags
    ) {
        if ((extraFlags & ~FLAG_META_MASK) != 0) {
            throw new IllegalArgumentException("extraFlags outside FLAG_META_MASK: 0x" + Integer.toHexString(extraFlags));
        }
        if (skyFill < 0 || skyFill > MAX_LIGHT_FILL) {
            throw new IllegalArgumentException("skyFill out of range [0, 15]: " + skyFill);
        }
        if (blockFill < 0 || blockFill > MAX_LIGHT_FILL) {
            throw new IllegalArgumentException("blockFill out of range [0, 15]: " + blockFill);
        }
        int flags = 0;
        if (playerEdit) {
            flags |= FLAG_PLAYER_EDIT;
        }
        if (hasSkyArray) {
            flags |= FLAG_HAS_SKY_ARRAY;
        }
        if (hasBlockArray) {
            flags |= FLAG_HAS_BLOCK_ARRAY;
        }
        flags |= (skyFill << FLAG_SKY_FILL_SHIFT);
        flags |= (blockFill << FLAG_BLOCK_FILL_SHIFT);
        if (hasBiomes64) {
            flags |= FLAG_HAS_BIOMES_64;
        }
        return flags | extraFlags;
    }

    /** Extracts the sky-light fill nibble ({@code 0..15}) from {@code flags}. */
    public static int skyFill(int flags) {
        return (flags >>> FLAG_SKY_FILL_SHIFT) & 0x0F;
    }

    /** Extracts the block-light fill nibble ({@code 0..15}) from {@code flags}. */
    public static int blockFill(int flags) {
        return (flags >>> FLAG_BLOCK_FILL_SHIFT) & 0x0F;
    }

    /** Convenience overload writing the full lengths of {@code palette} and {@code longs}. */
    public static boolean writeSection(
        OffHeapRegion ring,
        int opMode,
        int bpe,
        int flags,
        int dim,
        int sx,
        int sy,
        int sz,
        int generation,
        short[] palette,
        long[] longs,
        byte[] skyLight2048,
        byte[] blockLight2048,
        int[] biomes64
    ) {
        int palLen = palette != null ? palette.length : 0;
        int lngLen = longs != null ? longs.length : 0;
        return writeSection(
            ring, opMode, bpe, flags, dim, sx, sy, sz, generation,
            palette, palLen, longs, lngLen, skyLight2048, blockLight2048, biomes64
        );
    }

    /** Convenience overload writing the full lengths of a {@code u32} {@code palette} and {@code longs}. */
    public static boolean writeSectionU32(
        OffHeapRegion ring,
        int opMode,
        int bpe,
        int flags,
        int dim,
        int sx,
        int sy,
        int sz,
        int generation,
        int[] palette,
        long[] longs,
        byte[] skyLight2048,
        byte[] blockLight2048,
        int[] biomes64
    ) {
        int palLen = palette != null ? palette.length : 0;
        int lngLen = longs != null ? longs.length : 0;
        return writeSectionU32(
            ring, opMode, bpe, flags, dim, sx, sy, sz, generation,
            palette, palLen, longs, lngLen, skyLight2048, blockLight2048, biomes64
        );
    }

    /**
     * Convenience helper for a single-valued section with an unsigned 32-bit {@code stateId}.
     * Emits compact {@link #OP_UNIFORM} when {@code stateId} fits in {@code 0..65535}, or
     * {@link #OP_UNIFORM_U32} when above {@code 65535} (both occupy an 8-byte aligned body).
     */
    public static boolean writeUniform(
        OffHeapRegion ring,
        int dim,
        int sx,
        int sy,
        int sz,
        int generation,
        boolean playerEdit,
        int stateId,
        int skyFill,
        int blockFill,
        byte[] skyLight2048,
        byte[] blockLight2048,
        int[] biomes64
    ) {
        return writeUniform(
            ring, dim, sx, sy, sz, generation, playerEdit, stateId,
            skyFill, blockFill, skyLight2048, blockLight2048, biomes64, 0
        );
    }

    /**
     * Enqueues a single-valued section record ({@link #OP_UNIFORM} for {@code 0..65535},
     * {@link #OP_UNIFORM_U32} for unsigned {@code stateId > 65535}) with optional
     * {@link #FLAG_META_MASK} bits.
     */
    public static boolean writeUniform(
        OffHeapRegion ring,
        int dim,
        int sx,
        int sy,
        int sz,
        int generation,
        boolean playerEdit,
        int stateId,
        int skyFill,
        int blockFill,
        byte[] skyLight2048,
        byte[] blockLight2048,
        int[] biomes64,
        int extraFlags
    ) {
        int opMode = (stateId & ~MAX_U16) == 0 ? OP_UNIFORM : OP_UNIFORM_U32;
        int flags = packFlags(
            playerEdit,
            skyLight2048 != null,
            blockLight2048 != null,
            skyFill,
            blockFill,
            biomes64 != null,
            extraFlags
        );
        return writeRecord(
            ring, opMode, 0, flags, dim, sx, sy, sz, generation,
            null, null, 1, true, stateId, null, 0, null, null, null,
            skyLight2048, blockLight2048, biomes64
        );
    }

    /** Enqueues a 32-byte {@link #OP_UNLOAD_SECTION} record. */
    public static boolean writeUnloadSection(OffHeapRegion ring, int dim, int sx, int sy, int sz, int generation) {
        return writeSection(
            ring, OP_UNLOAD_SECTION, 0, 0, dim, sx, sy, sz, generation,
            null, 0, null, 0, null, null, null
        );
    }

    /** Enqueues a 32-byte {@link #OP_UNLOAD_COLUMN} record ({@code sy = 0}). */
    public static boolean writeUnloadColumn(OffHeapRegion ring, int dim, int sx, int sz, int generation) {
        return writeSection(
            ring, OP_UNLOAD_COLUMN, 0, 0, dim, sx, 0, sz, generation,
            null, 0, null, 0, null, null, null
        );
    }

    /**
     * Enqueues a 32-byte {@link #OP_UNLOAD_COLUMN} record if contiguous space is available,
     * returning {@code false} without incrementing {@link #RING_OFF_DROPPED} when full.
     */
    public static boolean writeUnloadColumnIfFits(OffHeapRegion ring, int dim, int sx, int sz, int generation) {
        if (!hasSpace(ring, RECORD_HEADER_BYTES)) {
            return false;
        }
        return writeUnloadColumn(ring, dim, sx, sz, generation);
    }

    /**
     * Reusable, zero-allocation section encoder that packs 4,096 unsigned 16-bit or 32-bit
     * block-state IDs (in canonical {@code YZX} order) into compact {@link #OP_UNIFORM},
     * {@link #OP_INDIRECT_PALETTED} ({@code bpe = 1..8}), or {@link #OP_DIRECT_GLOBAL}
     * ({@code bpe = 16}) when every state fits in {@code 0..65535}, and widens automatically to
     * {@link #OP_UNIFORM_U32}, {@link #OP_INDIRECT_PALETTED_U32}, or {@link #OP_DIRECT_GLOBAL}
     * ({@code bpe = 17..32}) when any state exceeds {@code 65535}. Writes the record only when
     * {@link #hasSpace(OffHeapRegion, int)} succeeds. Not thread-safe; callers must serialize
     * access to both the encoder and the single-producer ring.
     */
    public static final class SectionEncoder {
        /** Return code from {@link #encodePalettedAndWriteIfFits}: record written to {@code ring}. */
        public static final int ENCODE_WRITTEN = 1;
        /** Return code from {@link #encodePalettedAndWriteIfFits}: {@code ring} lacked contiguous space. */
        public static final int ENCODE_RING_FULL = 0;
        /** Return code from {@link #encodePalettedAndWriteIfFits}: a packed index was {@code >= srcPaletteLen}. */
        public static final int ENCODE_PALETTE_MISS = -1;

        private static final int HASH_SIZE = 512;
        private static final int HASH_MASK = HASH_SIZE - 1;

        private final short[] palette = new short[MAX_INDIRECT_PALETTE_LEN];
        private final int[] paletteU32 = new int[MAX_INDIRECT_PALETTE_LEN];
        private final int[] srcRemap = new int[MAX_INDIRECT_PALETTE_LEN];
        private final int[] hashTable = new int[HASH_SIZE];
        private final byte[] indices = new byte[SECTION_VOLUME];
        private final long[] longs = new long[MAX_DIRECT_LONG_COUNT];
        private int scanOrAll;
        private int scanSeenSrc;
        private boolean scanIdentity;

        /** Creates a preallocated reusable section encoder. */
        public SectionEncoder() {}

        /**
         * Writes a uniform section record ({@link #OP_UNIFORM} or {@link #OP_UNIFORM_U32}) if
         * {@code ring} currently has contiguous space for it, without incrementing
         * {@link #RING_OFF_DROPPED} when full.
         */
        public boolean writeUniformIfFits(
            OffHeapRegion ring,
            int dim,
            int sx,
            int sy,
            int sz,
            int generation,
            boolean playerEdit,
            int stateId,
            int skyFill,
            int blockFill,
            byte[] skyLight2048,
            byte[] blockLight2048,
            int[] biomes64
        ) {
            return writeUniformIfFits(
                ring, dim, sx, sy, sz, generation, playerEdit, stateId,
                skyFill, blockFill, skyLight2048, blockLight2048, biomes64, 0
            );
        }

        /**
         * Writes a uniform section record ({@link #OP_UNIFORM} or {@link #OP_UNIFORM_U32}) with
         * optional {@link #FLAG_META_MASK} bits if {@code ring} currently has contiguous space.
         */
        public boolean writeUniformIfFits(
            OffHeapRegion ring,
            int dim,
            int sx,
            int sy,
            int sz,
            int generation,
            boolean playerEdit,
            int stateId,
            int skyFill,
            int blockFill,
            byte[] skyLight2048,
            byte[] blockLight2048,
            int[] biomes64,
            int extraFlags
        ) {
            int opMode = (stateId & ~MAX_U16) == 0 ? OP_UNIFORM : OP_UNIFORM_U32;
            int flags = packFlags(
                playerEdit,
                skyLight2048 != null,
                blockLight2048 != null,
                skyFill,
                blockFill,
                biomes64 != null,
                extraFlags
            );
            int totalBytes = computeRecordBytes(opMode, 1, 0, flags);
            if (!hasSpace(ring, totalBytes)) {
                return false;
            }
            return writeUniform(
                ring, dim, sx, sy, sz, generation, playerEdit, stateId,
                skyFill, blockFill, skyLight2048, blockLight2048, biomes64, extraFlags
            );
        }

        /**
         * Encodes {@code states4096} (4,096 unsigned {@code u16} state IDs ordered by
         * {@code (y << 8) | (z << 4) | x}) and writes the canonical record into {@code ring} if
         * contiguous space is available. Returns {@code false} without incrementing
         * {@link #RING_OFF_DROPPED} when {@code ring} is full.
         */
        public boolean encodeAndWriteIfFits(
            OffHeapRegion ring,
            int dim,
            int sx,
            int sy,
            int sz,
            int generation,
            boolean playerEdit,
            short[] states4096,
            int skyFill,
            int blockFill,
            byte[] skyLight2048,
            byte[] blockLight2048,
            int[] biomes64
        ) {
            return encodeAndWriteIfFits(
                ring, dim, sx, sy, sz, generation, playerEdit, states4096,
                skyFill, blockFill, skyLight2048, blockLight2048, biomes64, 0
            );
        }

        /**
         * Encodes {@code states4096} with optional {@link #FLAG_META_MASK} bits and writes the
         * canonical record into {@code ring} if contiguous space is available.
         */
        public boolean encodeAndWriteIfFits(
            OffHeapRegion ring,
            int dim,
            int sx,
            int sy,
            int sz,
            int generation,
            boolean playerEdit,
            short[] states4096,
            int skyFill,
            int blockFill,
            byte[] skyLight2048,
            byte[] blockLight2048,
            int[] biomes64,
            int extraFlags
        ) {
            if (states4096 == null || states4096.length < SECTION_VOLUME) {
                throw new IllegalArgumentException("states4096 must have length >= " + SECTION_VOLUME);
            }
            int flags = packFlags(
                playerEdit,
                skyLight2048 != null,
                blockLight2048 != null,
                skyFill,
                blockFill,
                biomes64 != null,
                extraFlags
            );

            int[] ht = this.hashTable;
            short[] pal = this.palette;
            byte[] idxBuf = this.indices;
            Arrays.fill(ht, -1);

            int palLen = 0;
            int lastState = -1;
            int lastPalIdx = 0;
            boolean direct = false;
            for (int i = 0; i < SECTION_VOLUME; i++) {
                int st = states4096[i] & MAX_U16;
                if (st == lastState) {
                    idxBuf[i] = (byte) lastPalIdx;
                    continue;
                }
                int slot = (st * 0x9E3779B1) >>> 23;
                int found = -1;
                for (;;) {
                    int entry = ht[slot];
                    if (entry < 0) {
                        break;
                    }
                    if ((entry >>> 8) == st) {
                        found = entry & 0xFF;
                        break;
                    }
                    slot = (slot + 1) & HASH_MASK;
                }
                if (found < 0) {
                    if (palLen >= MAX_INDIRECT_PALETTE_LEN) {
                        direct = true;
                        break;
                    }
                    found = palLen++;
                    pal[found] = (short) st;
                    ht[slot] = (st << 8) | found;
                }
                idxBuf[i] = (byte) found;
                lastState = st;
                lastPalIdx = found;
            }

            if (!direct && palLen == 1) {
                int totalBytes = computeRecordBytes(OP_UNIFORM, 1, 0, flags);
                if (!hasSpace(ring, totalBytes)) {
                    return false;
                }
                return writeUniform(
                    ring, dim, sx, sy, sz, generation, playerEdit, pal[0] & MAX_U16,
                    skyFill, blockFill, skyLight2048, blockLight2048, biomes64, extraFlags
                );
            }

            long[] words = this.longs;
            if (!direct) {
                int bpe = 32 - Integer.numberOfLeadingZeros(palLen - 1);
                int longCount = requiredLongCount(bpe);
                int totalBytes = computeRecordBytes(OP_INDIRECT_PALETTED, palLen, longCount, flags);
                if (!hasSpace(ring, totalBytes)) {
                    return false;
                }
                packIndices(idxBuf, bpe, words, longCount);
                return writeSection(
                    ring, OP_INDIRECT_PALETTED, bpe, flags, dim, sx, sy, sz, generation,
                    pal, palLen, words, longCount, skyLight2048, blockLight2048, biomes64
                );
            }

            int totalBytes = computeRecordBytes(OP_DIRECT_GLOBAL, 0, DIRECT_LONG_COUNT, flags);
            if (!hasSpace(ring, totalBytes)) {
                return false;
            }
            int idx = 0;
            for (int wi = 0; wi < DIRECT_LONG_COUNT; wi++) {
                long s0 = states4096[idx] & 0xFFFFL;
                long s1 = states4096[idx + 1] & 0xFFFFL;
                long s2 = states4096[idx + 2] & 0xFFFFL;
                long s3 = states4096[idx + 3] & 0xFFFFL;
                words[wi] = s0 | (s1 << 16) | (s2 << 32) | (s3 << 48);
                idx += 4;
            }
            return writeSection(
                ring, OP_DIRECT_GLOBAL, DIRECT_BPE_16, flags, dim, sx, sy, sz, generation,
                null, 0, words, DIRECT_LONG_COUNT, skyLight2048, blockLight2048, biomes64
            );
        }

        /**
         * Encodes {@code states4096} (4,096 unsigned {@code u32} state IDs ordered by
         * {@code (y << 8) | (z << 4) | x}) and writes the canonical record into {@code ring} if
         * contiguous space is available. Keeps the compact {@code u16} wire modes when every state
         * is {@code <= 65535}, and widens losslessly for states above {@code 65535}. Returns
         * {@code false} without incrementing {@link #RING_OFF_DROPPED} when {@code ring} is full.
         */
        public boolean encodeAndWriteIfFits(
            OffHeapRegion ring,
            int dim,
            int sx,
            int sy,
            int sz,
            int generation,
            boolean playerEdit,
            int[] states4096,
            int skyFill,
            int blockFill,
            byte[] skyLight2048,
            byte[] blockLight2048,
            int[] biomes64
        ) {
            return encodeAndWriteIfFits(
                ring, dim, sx, sy, sz, generation, playerEdit, states4096,
                skyFill, blockFill, skyLight2048, blockLight2048, biomes64, 0
            );
        }

        /**
         * Encodes 4,096 unsigned {@code u32} state IDs with optional {@link #FLAG_META_MASK} bits
         * and writes the canonical record into {@code ring} if contiguous space is available.
         */
        public boolean encodeAndWriteIfFits(
            OffHeapRegion ring,
            int dim,
            int sx,
            int sy,
            int sz,
            int generation,
            boolean playerEdit,
            int[] states4096,
            int skyFill,
            int blockFill,
            byte[] skyLight2048,
            byte[] blockLight2048,
            int[] biomes64,
            int extraFlags
        ) {
            if (states4096 == null || states4096.length < SECTION_VOLUME) {
                throw new IllegalArgumentException("states4096 must have length >= " + SECTION_VOLUME);
            }
            int flags = packFlags(
                playerEdit,
                skyLight2048 != null,
                blockLight2048 != null,
                skyFill,
                blockFill,
                biomes64 != null,
                extraFlags
            );

            int[] ht = this.hashTable;
            int[] pal = this.paletteU32;
            byte[] idxBuf = this.indices;
            Arrays.fill(ht, -1);

            int palLen = 0;
            int orAll = 0;
            boolean hasLast = false;
            int lastState = 0;
            int lastPalIdx = 0;
            int directAt = -1;
            for (int i = 0; i < SECTION_VOLUME; i++) {
                int st = states4096[i];
                if (hasLast && st == lastState) {
                    idxBuf[i] = (byte) lastPalIdx;
                    continue;
                }
                orAll |= st;
                int slot = (st * 0x9E3779B1) >>> 23;
                int found = -1;
                for (;;) {
                    int entry = ht[slot];
                    if (entry < 0) {
                        break;
                    }
                    if (pal[entry] == st) {
                        found = entry;
                        break;
                    }
                    slot = (slot + 1) & HASH_MASK;
                }
                if (found < 0) {
                    if (palLen >= MAX_INDIRECT_PALETTE_LEN) {
                        directAt = i + 1;
                        break;
                    }
                    found = palLen++;
                    pal[found] = st;
                    ht[slot] = found;
                }
                idxBuf[i] = (byte) found;
                hasLast = true;
                lastState = st;
                lastPalIdx = found;
            }

            if (directAt < 0 && palLen == 1) {
                int st0 = pal[0];
                int opMode = (st0 & ~MAX_U16) == 0 ? OP_UNIFORM : OP_UNIFORM_U32;
                int totalBytes = computeRecordBytes(opMode, 1, 0, flags);
                if (!hasSpace(ring, totalBytes)) {
                    return false;
                }
                return writeUniform(
                    ring, dim, sx, sy, sz, generation, playerEdit, st0,
                    skyFill, blockFill, skyLight2048, blockLight2048, biomes64, extraFlags
                );
            }

            long[] words = this.longs;
            if (directAt < 0) {
                int bpe = 32 - Integer.numberOfLeadingZeros(palLen - 1);
                int longCount = requiredLongCount(bpe);
                int opMode = (orAll & ~MAX_U16) == 0 ? OP_INDIRECT_PALETTED : OP_INDIRECT_PALETTED_U32;
                int totalBytes = computeRecordBytes(opMode, palLen, longCount, flags);
                if (!hasSpace(ring, totalBytes)) {
                    return false;
                }
                packIndices(idxBuf, bpe, words, longCount);
                return writeSectionU32(
                    ring, opMode, bpe, flags, dim, sx, sy, sz, generation,
                    pal, palLen, words, longCount, skyLight2048, blockLight2048, biomes64
                );
            }

            for (int i = directAt; i < SECTION_VOLUME; i++) {
                orAll |= states4096[i];
            }
            if ((orAll & ~MAX_U16) == 0) {
                int totalBytes = computeRecordBytes(OP_DIRECT_GLOBAL, 0, DIRECT_LONG_COUNT, flags);
                if (!hasSpace(ring, totalBytes)) {
                    return false;
                }
                int idx = 0;
                for (int wi = 0; wi < DIRECT_LONG_COUNT; wi++) {
                    long s0 = states4096[idx] & 0xFFFFL;
                    long s1 = states4096[idx + 1] & 0xFFFFL;
                    long s2 = states4096[idx + 2] & 0xFFFFL;
                    long s3 = states4096[idx + 3] & 0xFFFFL;
                    words[wi] = s0 | (s1 << 16) | (s2 << 32) | (s3 << 48);
                    idx += 4;
                }
                return writeSection(
                    ring, OP_DIRECT_GLOBAL, DIRECT_BPE_16, flags, dim, sx, sy, sz, generation,
                    null, 0, words, DIRECT_LONG_COUNT, skyLight2048, blockLight2048, biomes64
                );
            }

            int bpe = 32 - Integer.numberOfLeadingZeros(orAll);
            int longCount = requiredLongCount(bpe);
            int totalBytes = computeRecordBytes(OP_DIRECT_GLOBAL, 0, longCount, flags);
            if (!hasSpace(ring, totalBytes)) {
                return false;
            }
            int epl = 64 / bpe;
            int idx = 0;
            for (int wi = 0; wi < longCount; wi++) {
                long word = 0L;
                int shift = 0;
                for (int lane = 0; lane < epl && idx < SECTION_VOLUME; lane++) {
                    word |= (states4096[idx++] & 0xFFFF_FFFFL) << shift;
                    shift += bpe;
                }
                words[wi] = word;
            }
            return writeSection(
                ring, OP_DIRECT_GLOBAL, bpe, flags, dim, sx, sy, sz, generation,
                null, 0, words, longCount, skyLight2048, blockLight2048, biomes64
            );
        }

        /**
         * Encodes a 4,096-voxel section directly from a non-spanning {@code SimpleBitStorage}-packed
         * {@code long[]} ({@code srcBits} in {@code 1..8}, canonical {@code YZX} order) and its
         * pre-resolved unsigned {@code u32} source palette {@code srcPalette[0..srcPaletteLen)}.
         *
         * <p>Produces output byte-identical to unpacking all 4,096 entries into {@code int[4096]}
         * and calling {@link #encodeAndWriteIfFits(OffHeapRegion, int, int, int, int, int, boolean,
         * int[], int, int, byte[], byte[], int[], int)}: unused source palette entries are dropped,
         * duplicate mapped state IDs merge at their first-seen {@code YZX} position, single-state
         * sections emit {@link #OP_UNIFORM} or {@link #OP_UNIFORM_U32}, {@code u32} widening checks
         * only used states, and {@code bpe} is minimized for the distinct used count.
         *
         * @return {@link #ENCODE_WRITTEN}, {@link #ENCODE_RING_FULL} (without incrementing
         *     {@link #RING_OFF_DROPPED}), or {@link #ENCODE_PALETTE_MISS} when any packed index is
         *     {@code >= srcPaletteLen} (nothing is written to {@code ring}).
         */
        public int encodePalettedAndWriteIfFits(
            OffHeapRegion ring,
            int dim,
            int sx,
            int sy,
            int sz,
            int generation,
            boolean playerEdit,
            int[] srcPalette,
            int srcPaletteLen,
            long[] rawLongs,
            int srcBits,
            int skyFill,
            int blockFill,
            byte[] skyLight2048,
            byte[] blockLight2048,
            int[] biomes64,
            int extraFlags
        ) {
            if (srcBits < 1 || srcBits > MAX_INDIRECT_BPE) {
                throw new IllegalArgumentException("srcBits must be in 1.." + MAX_INDIRECT_BPE + ": " + srcBits);
            }
            int srcCap = 1 << srcBits;
            if (srcPalette == null || srcPaletteLen < 0 || srcPaletteLen > srcCap || srcPalette.length < srcPaletteLen) {
                throw new IllegalArgumentException(
                    "Invalid srcPalette/srcPaletteLen: len=" + srcPaletteLen + " cap=" + srcCap);
            }
            int srcLongCount = requiredLongCount(srcBits);
            if (rawLongs == null || rawLongs.length < srcLongCount) {
                throw new IllegalArgumentException("rawLongs must have length >= " + srcLongCount);
            }
            int flags = packFlags(
                playerEdit,
                skyLight2048 != null,
                blockLight2048 != null,
                skyFill,
                blockFill,
                biomes64 != null,
                extraFlags
            );
            if (srcPaletteLen == 0) {
                return ENCODE_PALETTE_MISS;
            }

            int[] remap = this.srcRemap;
            Arrays.fill(remap, 0, srcCap, -1);
            int[] pal = this.paletteU32;
            byte[] idxBuf = this.indices;
            long[] words = this.longs;

            int srcEpl = 64 / srcBits;
            int fullWords = SECTION_VOLUME / srcEpl;
            int tailLanes = SECTION_VOLUME - fullWords * srcEpl;
            int mask = srcCap - 1;
            int validBits = srcEpl * srcBits;
            long fullWordMask = validBits == 64 ? -1L : ((1L << validBits) - 1L);

            this.scanOrAll = 0;
            this.scanSeenSrc = 0;
            this.scanIdentity = true;
            int palLen = 0;
            boolean identity = true;
            int idx = 0;
            // Keep the per-lane unpack loop branchless and call-free so C2 treats it as an
            // innermost loop; only words introducing a previously unseen source index (at most
            // srcPaletteLen words per section) call remapWordSlow on the same loaded long.
            if (srcBits == 4) {
                for (int wi = 0; wi < 256; wi++) {
                    long w = rawLongs[wi];
                    if (identity) {
                        words[wi] = w;
                    }
                    long t = w;
                    int neg = 0;
                    for (int lane = 0; lane < 16; lane++) {
                        int dp = remap[(int) t & 0xF];
                        neg |= dp;
                        idxBuf[idx + lane] = (byte) dp;
                        t >>>= 4;
                    }
                    if (neg < 0) {
                        palLen = remapWordSlow(w, 16, 4, 0xF, srcPalette, srcPaletteLen, idx, palLen);
                        if (palLen < 0) {
                            return ENCODE_PALETTE_MISS;
                        }
                        identity = this.scanIdentity;
                        if (identity && this.scanSeenSrc == 16) {
                            int rem = 255 - wi;
                            if (rem > 0) {
                                System.arraycopy(rawLongs, wi + 1, words, wi + 1, rem);
                            }
                            break;
                        }
                    }
                    idx += 16;
                }
            } else {
                boolean copiedIdentityTail = false;
                for (int wi = 0; wi < fullWords; wi++) {
                    long w = rawLongs[wi];
                    if (identity) {
                        words[wi] = w & fullWordMask;
                    }
                    long t = w;
                    int neg = 0;
                    for (int lane = 0; lane < srcEpl; lane++) {
                        int dp = remap[(int) t & mask];
                        neg |= dp;
                        idxBuf[idx + lane] = (byte) dp;
                        t >>>= srcBits;
                    }
                    if (neg < 0) {
                        palLen = remapWordSlow(w, srcEpl, srcBits, mask, srcPalette, srcPaletteLen, idx, palLen);
                        if (palLen < 0) {
                            return ENCODE_PALETTE_MISS;
                        }
                        identity = this.scanIdentity;
                        if (identity && this.scanSeenSrc == srcCap) {
                            for (int r = wi + 1; r < fullWords; r++) {
                                words[r] = rawLongs[r] & fullWordMask;
                            }
                            if (tailLanes > 0) {
                                words[fullWords] = rawLongs[fullWords] & ((1L << (tailLanes * srcBits)) - 1L);
                            }
                            copiedIdentityTail = true;
                            break;
                        }
                    }
                    idx += srcEpl;
                }
                if (tailLanes > 0 && !copiedIdentityTail) {
                    long w = rawLongs[fullWords];
                    if (identity) {
                        words[fullWords] = w & ((1L << (tailLanes * srcBits)) - 1L);
                    }
                    palLen = remapWordSlow(w, tailLanes, srcBits, mask, srcPalette, srcPaletteLen, idx, palLen);
                    if (palLen < 0) {
                        return ENCODE_PALETTE_MISS;
                    }
                    identity = this.scanIdentity;
                }
            }
            int orAll = this.scanOrAll;

            if (palLen == 1) {
                int st0 = pal[0];
                int opMode = (st0 & ~MAX_U16) == 0 ? OP_UNIFORM : OP_UNIFORM_U32;
                int totalBytes = computeRecordBytes(opMode, 1, 0, flags);
                if (!hasSpace(ring, totalBytes)) {
                    return ENCODE_RING_FULL;
                }
                return writeUniform(
                    ring, dim, sx, sy, sz, generation, playerEdit, st0,
                    skyFill, blockFill, skyLight2048, blockLight2048, biomes64, extraFlags
                ) ? ENCODE_WRITTEN : ENCODE_RING_FULL;
            }

            int bpe = 32 - Integer.numberOfLeadingZeros(palLen - 1);
            int longCount = requiredLongCount(bpe);
            int opMode = (orAll & ~MAX_U16) == 0 ? OP_INDIRECT_PALETTED : OP_INDIRECT_PALETTED_U32;
            int totalBytes = computeRecordBytes(opMode, palLen, longCount, flags);
            if (!hasSpace(ring, totalBytes)) {
                return ENCODE_RING_FULL;
            }
            if (!(identity && bpe == srcBits)) {
                packIndices(idxBuf, bpe, words, longCount);
            }
            return writeSectionU32(
                ring, opMode, bpe, flags, dim, sx, sy, sz, generation,
                pal, palLen, words, longCount, skyLight2048, blockLight2048, biomes64
            ) ? ENCODE_WRITTEN : ENCODE_RING_FULL;
        }

        /**
         * Cold path for a single {@code SimpleBitStorage} word containing at least one unseen
         * source palette index (or the final partial tail word). Assigns destination indices in
         * strict ascending lane ({@code YZX}) order and returns the updated {@code palLen}, or
         * {@code -1} if any lane holds an index {@code >= srcPaletteLen}.
         */
        private int remapWordSlow(
            long w,
            int lanes,
            int srcBits,
            int mask,
            int[] srcPalette,
            int srcPaletteLen,
            int baseIdx,
            int palLen
        ) {
            int[] remap = this.srcRemap;
            byte[] idxBuf = this.indices;
            for (int lane = 0; lane < lanes; lane++) {
                int sp = (int) w & mask;
                w >>>= srcBits;
                int dp = remap[sp];
                if (dp < 0) {
                    if (sp >= srcPaletteLen) {
                        return -1;
                    }
                    int st = srcPalette[sp];
                    dp = assignPaletteIndex(st, palLen);
                    if (dp == palLen) {
                        palLen++;
                        this.scanOrAll |= st;
                    }
                    remap[sp] = dp;
                    this.scanSeenSrc++;
                    if (dp != sp) {
                        this.scanIdentity = false;
                    }
                }
                idxBuf[baseIdx + lane] = (byte) dp;
            }
            return palLen;
        }

        /**
         * Finds or inserts {@code st} in {@link #paletteU32}{@code [0..palLen)}. Caller guarantees
         * {@code palLen < MAX_INDIRECT_PALETTE_LEN}. Uses a linear scan up to 16 entries so typical
         * sections avoid clearing {@link #hashTable}, and populates {@link #hashTable} lazily when
         * the 17th distinct entry is inserted.
         */
        private int assignPaletteIndex(int st, int palLen) {
            int[] pal = this.paletteU32;
            if (palLen <= 16) {
                for (int k = 0; k < palLen; k++) {
                    if (pal[k] == st) {
                        return k;
                    }
                }
                pal[palLen] = st;
                if (palLen == 16) {
                    int[] ht = this.hashTable;
                    Arrays.fill(ht, -1);
                    for (int k = 0; k <= 16; k++) {
                        int slot = (pal[k] * 0x9E3779B1) >>> 23;
                        while (ht[slot] >= 0) {
                            slot = (slot + 1) & HASH_MASK;
                        }
                        ht[slot] = k;
                    }
                }
                return palLen;
            }
            int[] ht = this.hashTable;
            int slot = (st * 0x9E3779B1) >>> 23;
            for (;;) {
                int entry = ht[slot];
                if (entry < 0) {
                    pal[palLen] = st;
                    ht[slot] = palLen;
                    return palLen;
                }
                if (pal[entry] == st) {
                    return entry;
                }
                slot = (slot + 1) & HASH_MASK;
            }
        }

        private static void packIndices(byte[] idxBuf, int bpe, long[] words, int longCount) {
            switch (bpe) {
                case 4 -> {
                    int idx = 0;
                    for (int wi = 0; wi < 256; wi++) {
                        long lo = (idxBuf[idx] & 0xFL)
                            | ((idxBuf[idx + 1] & 0xFL) << 4)
                            | ((idxBuf[idx + 2] & 0xFL) << 8)
                            | ((idxBuf[idx + 3] & 0xFL) << 12)
                            | ((idxBuf[idx + 4] & 0xFL) << 16)
                            | ((idxBuf[idx + 5] & 0xFL) << 20)
                            | ((idxBuf[idx + 6] & 0xFL) << 24)
                            | ((idxBuf[idx + 7] & 0xFL) << 28);
                        long hi = (idxBuf[idx + 8] & 0xFL)
                            | ((idxBuf[idx + 9] & 0xFL) << 4)
                            | ((idxBuf[idx + 10] & 0xFL) << 8)
                            | ((idxBuf[idx + 11] & 0xFL) << 12)
                            | ((idxBuf[idx + 12] & 0xFL) << 16)
                            | ((idxBuf[idx + 13] & 0xFL) << 20)
                            | ((idxBuf[idx + 14] & 0xFL) << 24)
                            | ((idxBuf[idx + 15] & 0xFL) << 28);
                        words[wi] = lo | (hi << 32);
                        idx += 16;
                    }
                }
                case 8 -> {
                    int idx = 0;
                    for (int wi = 0; wi < 512; wi++) {
                        words[wi] = (idxBuf[idx] & 0xFFL)
                            | ((idxBuf[idx + 1] & 0xFFL) << 8)
                            | ((idxBuf[idx + 2] & 0xFFL) << 16)
                            | ((idxBuf[idx + 3] & 0xFFL) << 24)
                            | ((idxBuf[idx + 4] & 0xFFL) << 32)
                            | ((idxBuf[idx + 5] & 0xFFL) << 40)
                            | ((idxBuf[idx + 6] & 0xFFL) << 48)
                            | ((idxBuf[idx + 7] & 0xFFL) << 56);
                        idx += 8;
                    }
                }
                default -> {
                    int epl = 64 / bpe;
                    int fullWords = SECTION_VOLUME / epl;
                    int idx = 0;
                    for (int wi = 0; wi < fullWords; wi++) {
                        long word = 0L;
                        int shift = 0;
                        for (int lane = 0; lane < epl; lane++) {
                            word |= (idxBuf[idx++] & 0xFFL) << shift;
                            shift += bpe;
                        }
                        words[wi] = word;
                    }
                    if (fullWords < longCount) {
                        long word = 0L;
                        int shift = 0;
                        while (idx < SECTION_VOLUME) {
                            word |= (idxBuf[idx++] & 0xFFL) << shift;
                            shift += bpe;
                        }
                        words[fullWords] = word;
                    }
                }
            }
        }
    }

    /**
     * Enqueues a canonical {@link #OP_LEGACY_1710_SPLIT} ({@code op_mode = 3}, {@code bpe = 0},
     * {@code palette_len = 0}, {@code long_count = 0}) section record directly into {@code ring}
     * without heap allocations. Sets {@link #FLAG_LEGACY_HAS_MSB} when {@code msb2048} is non-null.
     */
    public static boolean writeLegacy1710Section(
        OffHeapRegion ring,
        int dim,
        int sx,
        int sy,
        int sz,
        int generation,
        boolean playerEdit,
        byte[] lsb4096,
        byte[] msb2048,
        byte[] meta2048,
        int skyFill,
        int blockFill,
        byte[] skyLight2048,
        byte[] blockLight2048,
        int[] biomes64
    ) {
        if (lsb4096 == null || lsb4096.length < LEGACY_LSB_BYTES) {
            throw new IllegalArgumentException("lsb4096 is null or shorter than " + LEGACY_LSB_BYTES + " B");
        }
        if (msb2048 != null && msb2048.length < LEGACY_MSB_BYTES) {
            throw new IllegalArgumentException("msb2048 is shorter than " + LEGACY_MSB_BYTES + " B");
        }
        if (meta2048 == null || meta2048.length < LEGACY_META_BYTES) {
            throw new IllegalArgumentException("meta2048 is null or shorter than " + LEGACY_META_BYTES + " B");
        }
        int flags = packFlags(
            playerEdit,
            skyLight2048 != null,
            blockLight2048 != null,
            skyFill,
            blockFill,
            biomes64 != null
        );
        if (msb2048 != null) {
            flags |= FLAG_LEGACY_HAS_MSB;
        }
        return writeRecord(
            ring, OP_LEGACY_1710_SPLIT, 0, flags, dim, sx, sy, sz, generation,
            null, null, 0, false, 0, null, 0, lsb4096, msb2048, meta2048, skyLight2048, blockLight2048, biomes64
        );
    }

    /**
     * Serializes one {@code ChunkIngestRecord} directly into {@code ring} without intermediate
     * heap allocations (producer thread only).
     *
     * <p>For {@link #OP_UNIFORM_U32} and {@link #OP_INDIRECT_PALETTED_U32}, call
     * {@link #writeSectionU32} (or {@link #writeUniform}). For {@link #OP_LEGACY_1710_SPLIT},
     * requires {@code bpe = 0}, {@code paletteLen = 0}, and {@code longCount = 0}, emitting a
     * zero-filled {@code 6,144 B} (or {@code 8,192 B} when {@link #FLAG_LEGACY_HAS_MSB} is set)
     * split body; call {@link #writeLegacy1710Section} to populate actual LSB, MSB, and metadata
     * arrays.
     *
     * <p>Returns {@code true} on success after publishing the updated {@code head} cursor with
     * release ordering. Returns {@code false} and increments {@link #RING_OFF_DROPPED} without
     * mutating {@code head} or writing a wrap marker if the ring lacks contiguous space (or if
     * {@code total_bytes > cap}).
     *
     * @throws IllegalArgumentException if any header field or array slice violates the canonical contract.
     */
    public static boolean writeSection(
        OffHeapRegion ring,
        int opMode,
        int bpe,
        int flags,
        int dim,
        int sx,
        int sy,
        int sz,
        int generation,
        short[] palette,
        int paletteLen,
        long[] longs,
        int longCount,
        byte[] skyLight2048,
        byte[] blockLight2048,
        int[] biomes64
    ) {
        return writeRecord(
            ring, opMode, bpe, flags, dim, sx, sy, sz, generation,
            palette, null, paletteLen, false, 0, longs, longCount, null, null, null,
            skyLight2048, blockLight2048, biomes64
        );
    }

    /**
     * Serializes one {@code ChunkIngestRecord} using an unsigned 32-bit {@code int[]} palette
     * without intermediate heap allocations (producer thread only).
     *
     * <p>Supports {@link #OP_UNIFORM_U32} and {@link #OP_INDIRECT_PALETTED_U32} for full unsigned
     * 32-bit state IDs, as well as {@link #OP_UNIFORM} and {@link #OP_INDIRECT_PALETTED} (rejecting
     * any palette entry above {@code 65535} with {@link IllegalArgumentException}), plus
     * {@link #OP_DIRECT_GLOBAL} ({@code bpe = 9..32}, {@code paletteLen = 0}) and unload modes.
     */
    public static boolean writeSectionU32(
        OffHeapRegion ring,
        int opMode,
        int bpe,
        int flags,
        int dim,
        int sx,
        int sy,
        int sz,
        int generation,
        int[] palette,
        int paletteLen,
        long[] longs,
        int longCount,
        byte[] skyLight2048,
        byte[] blockLight2048,
        int[] biomes64
    ) {
        return writeRecord(
            ring, opMode, bpe, flags, dim, sx, sy, sz, generation,
            null, palette, paletteLen, false, 0, longs, longCount, null, null, null,
            skyLight2048, blockLight2048, biomes64
        );
    }

    private static boolean writeRecord(
        OffHeapRegion ring,
        int opMode,
        int bpe,
        int flags,
        int dim,
        int sx,
        int sy,
        int sz,
        int generation,
        short[] palette,
        int[] paletteU32,
        int paletteLen,
        boolean useInlineUniform,
        int inlineUniformState,
        long[] longs,
        int longCount,
        byte[] legacyLsb,
        byte[] legacyMsb,
        byte[] legacyMeta,
        byte[] skyLight2048,
        byte[] blockLight2048,
        int[] biomes64
    ) {
        long cap = readValidatedCapacity(ring);
        validateWriteArgs(
            opMode, bpe, flags, palette, paletteU32, paletteLen, useInlineUniform, longs, longCount,
            skyLight2048, blockLight2048, biomes64
        );

        boolean hasSky = (flags & FLAG_HAS_SKY_ARRAY) != 0;
        boolean hasBlock = (flags & FLAG_HAS_BLOCK_ARRAY) != 0;
        boolean hasBiomes = (flags & FLAG_HAS_BIOMES_64) != 0;
        int totalBytes = computeRecordBytes(opMode, paletteLen, longCount, flags);

        if (totalBytes > cap) {
            incrementDropped(ring);
            return false;
        }

        long head = ring.getLong(RING_OFF_HEAD);
        long tail = ring.loadLongAcquire(RING_OFF_TAIL);
        if ((head & 7L) != 0L || (tail & 7L) != 0L) {
            throw new IllegalStateException("Corrupt unaligned ChunkIngestRing cursors: head=" + head + " tail=" + tail);
        }
        long used = head - tail;
        if (Long.compareUnsigned(used, cap) > 0) {
            throw new IllegalStateException(
                "Corrupt ChunkIngestRing cursors: head=" + head + " tail=" + tail + " cap=" + cap
            );
        }
        long free = cap - used;
        long mask = cap - 1L;
        long wPos = head & mask;
        long tailRem = cap - wPos;
        boolean needsWrap = totalBytes > tailRem;
        long advance = needsWrap ? (tailRem + totalBytes) : totalBytes;
        if (Long.compareUnsigned(advance, free) > 0) {
            incrementDropped(ring);
            return false;
        }

        long writePos = wPos;
        if (needsWrap) {
            long wrapOff = RING_HEADER_BYTES + wPos;
            ring.putInt(wrapOff, WRAP_MARKER);
            ring.putInt(wrapOff + 4L, 0);
            writePos = 0L;
        }

        long base = RING_HEADER_BYTES + writePos;
        ring.putInt(base + REC_OFF_TOTAL_BYTES, totalBytes);
        ring.putByte(base + REC_OFF_OP_MODE, (byte) opMode);
        ring.putByte(base + REC_OFF_BPE, (byte) bpe);
        ring.putShort(base + REC_OFF_FLAGS, (short) flags);
        ring.putInt(base + REC_OFF_DIM, dim);
        ring.putInt(base + REC_OFF_SX, sx);
        ring.putInt(base + REC_OFF_SY, sy);
        ring.putInt(base + REC_OFF_SZ, sz);
        ring.putShort(base + REC_OFF_PALETTE_LEN, (short) paletteLen);
        ring.putShort(base + REC_OFF_LONG_COUNT, (short) longCount);
        ring.putInt(base + REC_OFF_GENERATION, generation);

        long cursor = base + REC_OFF_PAYLOAD;
        if (opMode == OP_LEGACY_1710_SPLIT) {
            if (legacyLsb != null) {
                ring.putBytes(cursor, legacyLsb, 0, LEGACY_LSB_BYTES);
            } else {
                ring.fillZero(cursor, LEGACY_LSB_BYTES);
            }
            cursor += LEGACY_LSB_BYTES;
            if ((flags & FLAG_LEGACY_HAS_MSB) != 0) {
                if (legacyMsb != null) {
                    ring.putBytes(cursor, legacyMsb, 0, LEGACY_MSB_BYTES);
                } else {
                    ring.fillZero(cursor, LEGACY_MSB_BYTES);
                }
                cursor += LEGACY_MSB_BYTES;
            }
            if (legacyMeta != null) {
                ring.putBytes(cursor, legacyMeta, 0, LEGACY_META_BYTES);
            } else {
                ring.fillZero(cursor, LEGACY_META_BYTES);
            }
            cursor += LEGACY_META_BYTES;
        } else if (useInlineUniform) {
            if (opMode == OP_UNIFORM_U32) {
                ring.putInt(cursor, inlineUniformState);
            } else {
                ring.putShort(cursor, (short) inlineUniformState);
                ring.putShort(cursor + 2L, (short) 0);
            }
            ring.putInt(cursor + 4L, 0);
            cursor += 8L;
        } else {
            if (isU32PaletteOp(opMode)) {
                for (int i = 0; i < paletteLen; i++) {
                    ring.putInt(cursor, paletteU32[i]);
                    cursor += 4L;
                }
                if ((paletteLen & 1) != 0) {
                    ring.putInt(cursor, 0);
                    cursor += 4L;
                }
            } else {
                int palRawBytes = paletteLen * 2;
                int palPadBytes = align8(palRawBytes);
                if (paletteU32 != null) {
                    for (int i = 0; i < paletteLen; i++) {
                        ring.putShort(cursor, (short) paletteU32[i]);
                        cursor += 2L;
                    }
                } else {
                    for (int i = 0; i < paletteLen; i++) {
                        ring.putShort(cursor, palette[i]);
                        cursor += 2L;
                    }
                }
                int padZeroShorts = (palPadBytes - palRawBytes) >>> 1;
                for (int i = 0; i < padZeroShorts; i++) {
                    ring.putShort(cursor, (short) 0);
                    cursor += 2L;
                }
            }
            for (int i = 0; i < longCount; i++) {
                ring.putLong(cursor, longs[i]);
                cursor += 8L;
            }
        }
        if (hasSky) {
            ring.putBytes(cursor, skyLight2048, 0, LIGHT_ARRAY_BYTES);
            cursor += LIGHT_ARRAY_BYTES;
        }
        if (hasBlock) {
            ring.putBytes(cursor, blockLight2048, 0, LIGHT_ARRAY_BYTES);
            cursor += LIGHT_ARRAY_BYTES;
        }
        if (hasBiomes) {
            for (int i = 0; i < BIOME_COUNT; i++) {
                ring.putInt(cursor, biomes64[i]);
                cursor += 4L;
            }
        }

        ring.storeLongRelease(RING_OFF_HEAD, head + advance);
        return true;
    }

    /**
     * Reads and validates the next {@code ChunkIngestRecord} from {@code ring} into {@code out}
     * (consumer thread only).
     *
     * <p>Returns {@code false} if the ring is empty, or {@code true} after decoding the record
     * and publishing the updated {@code tail} cursor with release ordering. Throws
     * {@link IllegalStateException} without advancing {@code tail} if cursors, wrap marker, or
     * record framing are corrupt.
     */
    public static boolean readSection(OffHeapRegion ring, SectionRecord out) {
        Objects.requireNonNull(out, "out");
        long cap = readValidatedCapacity(ring);
        long mask = cap - 1L;
        long r0 = ring.getLong(RING_OFF_TAIL);
        long head = ring.loadLongAcquire(RING_OFF_HEAD);
        if ((r0 & 7L) != 0L || (head & 7L) != 0L) {
            throw new IllegalStateException("Corrupt unaligned ChunkIngestRing cursors: head=" + head + " tail=" + r0);
        }
        long used0 = head - r0;
        if (Long.compareUnsigned(used0, cap) > 0) {
            throw new IllegalStateException(
                "Corrupt ChunkIngestRing cursors: head=" + head + " tail=" + r0 + " cap=" + cap
            );
        }
        if (used0 == 0L) {
            return false;
        }

        long r = r0;
        long base = -1L;
        int totalBytes = 0;
        for (int step = 0; step < 2; step++) {
            long avail = head - r;
            if (avail == 0L) {
                throw new IllegalStateException("Corrupt ChunkIngestRing: dangling wrap marker at tail=" + r0);
            }
            if (Long.compareUnsigned(avail, 4L) < 0) {
                throw new IllegalStateException("Corrupt ChunkIngestRing: truncated record length avail=" + avail);
            }
            long rPos = r & mask;
            long tailRem = cap - rPos;
            long off = RING_HEADER_BYTES + rPos;
            int first = ring.getInt(off);
            if (first == WRAP_MARKER) {
                if (rPos == 0L || step > 0 || Long.compareUnsigned(avail, tailRem) < 0) {
                    throw new IllegalStateException(
                        "Corrupt ChunkIngestRing wrap marker: rPos=" + rPos + " avail=" + avail + " tailRem=" + tailRem
                    );
                }
                r += tailRem;
                continue;
            }
            if (tailRem < RECORD_HEADER_BYTES) {
                throw new IllegalStateException(
                    "Corrupt ChunkIngestRing: missing wrap marker with tailRem=" + tailRem
                );
            }
            if (Long.compareUnsigned(avail, RECORD_HEADER_BYTES) < 0) {
                throw new IllegalStateException("Corrupt ChunkIngestRing: truncated header avail=" + avail);
            }
            if (first < RECORD_HEADER_BYTES || (first & 7) != 0
                || first > tailRem
                || Long.compareUnsigned(first, avail) > 0) {
                throw new IllegalStateException(
                    "Corrupt ChunkIngestRing total_bytes=" + first + " avail=" + avail + " tailRem=" + tailRem
                );
            }
            base = off;
            totalBytes = first;
            break;
        }
        if (base < 0L) {
            throw new IllegalStateException("Corrupt ChunkIngestRing: repeated wrap marker");
        }

        int opMode = ring.getByte(base + REC_OFF_OP_MODE) & 0xFF;
        int bpe = ring.getByte(base + REC_OFF_BPE) & 0xFF;
        int flags = ring.getShort(base + REC_OFF_FLAGS) & 0xFFFF;
        int dim = ring.getInt(base + REC_OFF_DIM);
        int sx = ring.getInt(base + REC_OFF_SX);
        int sy = ring.getInt(base + REC_OFF_SY);
        int sz = ring.getInt(base + REC_OFF_SZ);
        int paletteLen = ring.getShort(base + REC_OFF_PALETTE_LEN) & 0xFFFF;
        int longCount = ring.getShort(base + REC_OFF_LONG_COUNT) & 0xFFFF;
        int generation = ring.getInt(base + REC_OFF_GENERATION);

        if (!isValidRecordHeader(opMode, bpe, flags, paletteLen, longCount)) {
            throw new IllegalStateException(
                "Corrupt ChunkIngestRecord header: opMode=" + opMode
                    + " bpe=" + bpe + " flags=0x" + Integer.toHexString(flags)
                    + " paletteLen=" + paletteLen + " longCount=" + longCount
            );
        }
        int expectedBytes = computeRecordBytes(opMode, paletteLen, longCount, flags);
        if (totalBytes != expectedBytes) {
            throw new IllegalStateException(
                "Corrupt ChunkIngestRecord total_bytes: header=" + totalBytes + " expected=" + expectedBytes
            );
        }

        boolean isU32Pal = isU32PaletteOp(opMode);
        if (!isU32Pal) {
            out.ensurePalette(paletteLen);
        }
        out.ensurePaletteU32(paletteLen);
        out.ensureLongs(longCount);
        boolean isLegacy = opMode == OP_LEGACY_1710_SPLIT;
        boolean hasLegacyMsb = (flags & FLAG_LEGACY_HAS_MSB) != 0;
        boolean hasSky = (flags & FLAG_HAS_SKY_ARRAY) != 0;
        boolean hasBlock = (flags & FLAG_HAS_BLOCK_ARRAY) != 0;
        boolean hasBiomes = (flags & FLAG_HAS_BIOMES_64) != 0;
        if (isLegacy) {
            out.ensureLegacyLsb();
            if (hasLegacyMsb) {
                out.ensureLegacyMsb();
            }
            out.ensureLegacyMeta();
        }
        if (hasSky) {
            out.ensureSkyLight();
        }
        if (hasBlock) {
            out.ensureBlockLight();
        }
        if (hasBiomes) {
            out.ensureBiomes();
        }

        long cursor = base + REC_OFF_PAYLOAD;
        if (isLegacy) {
            ring.getBytes(cursor, out.legacyLsb, 0, LEGACY_LSB_BYTES);
            cursor += LEGACY_LSB_BYTES;
            if (hasLegacyMsb) {
                ring.getBytes(cursor, out.legacyMsb, 0, LEGACY_MSB_BYTES);
                cursor += LEGACY_MSB_BYTES;
            }
            ring.getBytes(cursor, out.legacyMeta, 0, LEGACY_META_BYTES);
            cursor += LEGACY_META_BYTES;
        } else {
            int[] dstPal32 = out.paletteU32;
            if (isU32Pal) {
                for (int i = 0; i < paletteLen; i++) {
                    dstPal32[i] = ring.getInt(cursor);
                    cursor += 4L;
                }
                if (out.palette != null && out.palette.length > 0) {
                    Arrays.fill(out.palette, 0, Math.min(paletteLen, out.palette.length), (short) 0);
                }
                cursor = base + REC_OFF_PAYLOAD + palettePaddedBytesU32(paletteLen);
            } else {
                short[] dstPal = out.palette;
                for (int i = 0; i < paletteLen; i++) {
                    short v = ring.getShort(cursor);
                    dstPal[i] = v;
                    dstPal32[i] = v & MAX_U16;
                    cursor += 2L;
                }
                cursor = base + REC_OFF_PAYLOAD + palettePaddedBytes(paletteLen);
            }
            long[] dstLongs = out.longs;
            for (int i = 0; i < longCount; i++) {
                dstLongs[i] = ring.getLong(cursor);
                cursor += 8L;
            }
        }
        if (hasSky) {
            ring.getBytes(cursor, out.skyLight, 0, LIGHT_ARRAY_BYTES);
            cursor += LIGHT_ARRAY_BYTES;
        }
        if (hasBlock) {
            ring.getBytes(cursor, out.blockLight, 0, LIGHT_ARRAY_BYTES);
            cursor += LIGHT_ARRAY_BYTES;
        }
        if (hasBiomes) {
            int[] dstBiomes = out.biomes;
            for (int i = 0; i < BIOME_COUNT; i++) {
                dstBiomes[i] = ring.getInt(cursor);
                cursor += 4L;
            }
        }
        if (opMode == OP_UNLOAD_SECTION || opMode == OP_UNLOAD_COLUMN) {
            out.clearPayloads();
        } else if (isLegacy && !hasLegacyMsb && out.legacyMsb != null && out.legacyMsb.length > 0) {
            Arrays.fill(out.legacyMsb, (byte) 0);
        }

        out.totalBytes = totalBytes;
        out.opMode = opMode;
        out.bpe = bpe;
        out.flags = flags;
        out.dim = dim;
        out.sx = sx;
        out.sy = sy;
        out.sz = sz;
        out.paletteLen = paletteLen;
        out.longCount = longCount;
        out.generation = generation;

        ring.storeLongRelease(RING_OFF_TAIL, r + totalBytes);
        return true;
    }

    /**
     * Convenience overload allocating a fresh exact-sized {@link SectionRecord}, or returning
     * {@code null} when the ring is empty.
     */
    public static SectionRecord readSection(OffHeapRegion ring) {
        readValidatedCapacity(ring);
        long tail = ring.getLong(RING_OFF_TAIL);
        long head = ring.loadLongAcquire(RING_OFF_HEAD);
        if (head == tail && (head & 7L) == 0L) {
            return null;
        }
        SectionRecord out = new SectionRecord();
        return readSection(ring, out) ? out : null;
    }

    /**
     * Returns the canonical {@code YZX} voxel index {@code (y << 8) | (z << 4) | x} in
     * {@code [0, 4095]} matching Minecraft {@code PalettedContainer}, {@code 1.7.10}
     * {@code ExtendedBlockStorage}, and {@code chunk.section_idx}.
     */
    public static int voxelIndex(int x, int y, int z) {
        if ((x & ~15) != 0 || (y & ~15) != 0 || (z & ~15) != 0) {
            throw new IllegalArgumentException("Voxel coordinate out of [0, 15]: (" + x + ", " + y + ", " + z + ")");
        }
        return (y << 8) | (z << 4) | x;
    }

    /**
     * Unpacks all 4,096 voxels of {@code rec} into {@code outStates4096[0..4095]} in canonical
     * {@code YZX} order without heap allocations, matching {@code packages/engine/chunk/ingest.blood}.
     *
     * <p>Supports all canonical {@code OP_*} modes when every state ID fits in {@code 0..65535}.
     * Fails closed with {@link IllegalArgumentException} without mutating {@code outStates4096} if
     * a {@link #OP_UNIFORM_U32}, {@link #OP_INDIRECT_PALETTED_U32}, or {@link #OP_DIRECT_GLOBAL}
     * ({@code bpe > 16}) record contains a state ID above {@code 65535}; use
     * {@link #unpackStatesU32(SectionRecord, int[])} for lossless {@code u32} unpacking.
     *
     * @return count of non-zero (non-air) voxel entries ({@code 0..4096})
     */
    public static int unpackStates(SectionRecord rec, short[] outStates4096) {
        Objects.requireNonNull(rec, "rec");
        if (outStates4096 == null || outStates4096.length < SECTION_VOLUME) {
            throw new IllegalArgumentException("outStates4096 must have length >= " + SECTION_VOLUME);
        }
        if (!isValidRecordHeader(rec.opMode, rec.bpe, rec.flags, rec.paletteLen, rec.longCount)) {
            throw new IllegalArgumentException(
                "Invalid SectionRecord header: opMode=" + rec.opMode
                    + " bpe=" + rec.bpe + " flags=0x" + Integer.toHexString(rec.flags)
                    + " paletteLen=" + rec.paletteLen + " longCount=" + rec.longCount
            );
        }
        switch (rec.opMode) {
            case OP_UNLOAD_SECTION:
            case OP_UNLOAD_COLUMN:
                Arrays.fill(outStates4096, 0, SECTION_VOLUME, (short) 0);
                return 0;
            case OP_UNIFORM: {
                if (rec.palette == null || rec.palette.length < 1) {
                    throw new IllegalArgumentException("OP_UNIFORM palette array missing");
                }
                short st = rec.palette[0];
                Arrays.fill(outStates4096, 0, SECTION_VOLUME, st);
                return st == 0 ? 0 : SECTION_VOLUME;
            }
            case OP_UNIFORM_U32: {
                if (rec.paletteU32 == null || rec.paletteU32.length < 1) {
                    throw new IllegalArgumentException("OP_UNIFORM_U32 paletteU32 array missing");
                }
                int raw = rec.paletteU32[0];
                if ((raw & ~MAX_U16) != 0) {
                    throw new IllegalArgumentException(
                        "OP_UNIFORM_U32 state ID exceeds u16: " + Integer.toUnsignedString(raw)
                    );
                }
                short st = (short) raw;
                Arrays.fill(outStates4096, 0, SECTION_VOLUME, st);
                return st == 0 ? 0 : SECTION_VOLUME;
            }
            case OP_INDIRECT_PALETTED:
            case OP_INDIRECT_PALETTED_U32: {
                boolean wide = rec.opMode == OP_INDIRECT_PALETTED_U32;
                int palLen = rec.paletteLen;
                short[] pal = rec.palette;
                int[] pal32 = rec.paletteU32;
                if (wide) {
                    if (pal32 == null || pal32.length < palLen) {
                        throw new IllegalArgumentException("OP_INDIRECT_PALETTED_U32 paletteU32 shorter than paletteLen");
                    }
                    for (int i = 0; i < palLen; i++) {
                        if ((pal32[i] & ~MAX_U16) != 0) {
                            throw new IllegalArgumentException(
                                "OP_INDIRECT_PALETTED_U32 state ID exceeds u16: " + Integer.toUnsignedString(pal32[i])
                            );
                        }
                    }
                } else if (pal == null || pal.length < palLen) {
                    throw new IllegalArgumentException("OP_INDIRECT_PALETTED palette shorter than paletteLen");
                }
                if (rec.longs == null || rec.longs.length < rec.longCount) {
                    throw new IllegalArgumentException("Indirect paletted longs shorter than longCount");
                }
                int bpe = rec.bpe;
                int epl = 64 / bpe;
                long mask = (1L << bpe) - 1L;
                long[] words = rec.longs;
                int fullLongs = SECTION_VOLUME / epl;
                int rem = SECTION_VOLUME - fullLongs * epl;
                int idx = 0;
                int nonAir = 0;
                for (int wi = 0; wi < fullLongs; wi++) {
                    long word = words[wi];
                    for (int lane = 0; lane < epl; lane++) {
                        int pi = (int) (word & mask);
                        short st = pi < palLen ? (wide ? (short) pal32[pi] : pal[pi]) : (short) 0;
                        outStates4096[idx++] = st;
                        if (st != 0) {
                            nonAir++;
                        }
                        word >>>= bpe;
                    }
                }
                if (rem > 0) {
                    long tail = words[fullLongs];
                    for (int lane = 0; lane < rem; lane++) {
                        int pi = (int) (tail & mask);
                        short st = pi < palLen ? (wide ? (short) pal32[pi] : pal[pi]) : (short) 0;
                        outStates4096[idx++] = st;
                        if (st != 0) {
                            nonAir++;
                        }
                        tail >>>= bpe;
                    }
                }
                return nonAir;
            }
            case OP_DIRECT_GLOBAL: {
                if (rec.longs == null || rec.longs.length < rec.longCount) {
                    throw new IllegalArgumentException("OP_DIRECT_GLOBAL longs shorter than longCount");
                }
                int bpe = rec.bpe;
                int epl = 64 / bpe;
                long mask = (1L << bpe) - 1L;
                long[] words = rec.longs;
                int fullLongs = SECTION_VOLUME / epl;
                int rem = SECTION_VOLUME - fullLongs * epl;
                if (bpe > DIRECT_BPE_16) {
                    for (int wi = 0; wi < fullLongs; wi++) {
                        long word = words[wi];
                        for (int lane = 0; lane < epl; lane++) {
                            long v = word & mask;
                            if (v > MAX_U16) {
                                throw new IllegalArgumentException("OP_DIRECT_GLOBAL state ID exceeds u16: " + v);
                            }
                            word >>>= bpe;
                        }
                    }
                    if (rem > 0) {
                        long tail = words[fullLongs];
                        for (int lane = 0; lane < rem; lane++) {
                            long v = tail & mask;
                            if (v > MAX_U16) {
                                throw new IllegalArgumentException("OP_DIRECT_GLOBAL state ID exceeds u16: " + v);
                            }
                            tail >>>= bpe;
                        }
                    }
                }
                int idx = 0;
                int nonAir = 0;
                for (int wi = 0; wi < fullLongs; wi++) {
                    long word = words[wi];
                    for (int lane = 0; lane < epl; lane++) {
                        short st = (short) (word & mask);
                        outStates4096[idx++] = st;
                        if (st != 0) {
                            nonAir++;
                        }
                        word >>>= bpe;
                    }
                }
                if (rem > 0) {
                    long tail = words[fullLongs];
                    for (int lane = 0; lane < rem; lane++) {
                        short st = (short) (tail & mask);
                        outStates4096[idx++] = st;
                        if (st != 0) {
                            nonAir++;
                        }
                        tail >>>= bpe;
                    }
                }
                return nonAir;
            }
            case OP_LEGACY_1710_SPLIT: {
                boolean hasMsb = rec.hasLegacyMsb();
                if (rec.legacyLsb == null || rec.legacyLsb.length < LEGACY_LSB_BYTES) {
                    throw new IllegalArgumentException("OP_LEGACY_1710_SPLIT legacyLsb missing or short");
                }
                if (hasMsb && (rec.legacyMsb == null || rec.legacyMsb.length < LEGACY_MSB_BYTES)) {
                    throw new IllegalArgumentException("OP_LEGACY_1710_SPLIT legacyMsb missing or short");
                }
                if (rec.legacyMeta == null || rec.legacyMeta.length < LEGACY_META_BYTES) {
                    throw new IllegalArgumentException("OP_LEGACY_1710_SPLIT legacyMeta missing or short");
                }
                byte[] lsb = rec.legacyLsb;
                byte[] msb = hasMsb ? rec.legacyMsb : null;
                byte[] meta = rec.legacyMeta;
                int nonAir = 0;
                for (int pair = 0; pair < LEGACY_META_BYTES; pair++) {
                    int i0 = pair << 1;
                    int lsb0 = lsb[i0] & 0xFF;
                    int lsb1 = lsb[i0 + 1] & 0xFF;
                    int msbB = msb != null ? (msb[pair] & 0xFF) : 0;
                    int metaB = meta[pair] & 0xFF;
                    short s0 = (short) (((msbB & 0x0F) << 12) | (lsb0 << 4) | (metaB & 0x0F));
                    short s1 = (short) ((((msbB >>> 4) & 0x0F) << 12) | (lsb1 << 4) | ((metaB >>> 4) & 0x0F));
                    outStates4096[i0] = s0;
                    outStates4096[i0 + 1] = s1;
                    if (s0 != 0) {
                        nonAir++;
                    }
                    if (s1 != 0) {
                        nonAir++;
                    }
                }
                return nonAir;
            }
            default:
                throw new IllegalArgumentException("Unsupported opMode: " + rec.opMode);
        }
    }

    /**
     * Unpacks all 4,096 voxels of {@code rec} losslessly as unsigned 32-bit state IDs into
     * {@code outStates4096[0..4095]} in canonical {@code YZX} order without heap allocations,
     * matching {@code chunk.ingest_decode_into_u32}.
     *
     * @return count of non-zero (non-air) voxel entries ({@code 0..4096})
     */
    public static int unpackStatesU32(SectionRecord rec, int[] outStates4096) {
        Objects.requireNonNull(rec, "rec");
        if (outStates4096 == null || outStates4096.length < SECTION_VOLUME) {
            throw new IllegalArgumentException("outStates4096 must have length >= " + SECTION_VOLUME);
        }
        if (!isValidRecordHeader(rec.opMode, rec.bpe, rec.flags, rec.paletteLen, rec.longCount)) {
            throw new IllegalArgumentException(
                "Invalid SectionRecord header: opMode=" + rec.opMode
                    + " bpe=" + rec.bpe + " flags=0x" + Integer.toHexString(rec.flags)
                    + " paletteLen=" + rec.paletteLen + " longCount=" + rec.longCount
            );
        }
        switch (rec.opMode) {
            case OP_UNLOAD_SECTION:
            case OP_UNLOAD_COLUMN:
                Arrays.fill(outStates4096, 0, SECTION_VOLUME, 0);
                return 0;
            case OP_UNIFORM: {
                if (rec.palette == null || rec.palette.length < 1) {
                    throw new IllegalArgumentException("OP_UNIFORM palette array missing");
                }
                int st = rec.palette[0] & MAX_U16;
                Arrays.fill(outStates4096, 0, SECTION_VOLUME, st);
                return st == 0 ? 0 : SECTION_VOLUME;
            }
            case OP_UNIFORM_U32: {
                if (rec.paletteU32 == null || rec.paletteU32.length < 1) {
                    throw new IllegalArgumentException("OP_UNIFORM_U32 paletteU32 array missing");
                }
                int st = rec.paletteU32[0];
                Arrays.fill(outStates4096, 0, SECTION_VOLUME, st);
                return st == 0 ? 0 : SECTION_VOLUME;
            }
            case OP_INDIRECT_PALETTED:
            case OP_INDIRECT_PALETTED_U32: {
                boolean wide = rec.opMode == OP_INDIRECT_PALETTED_U32;
                int palLen = rec.paletteLen;
                short[] pal = rec.palette;
                int[] pal32 = rec.paletteU32;
                if (wide) {
                    if (pal32 == null || pal32.length < palLen) {
                        throw new IllegalArgumentException("OP_INDIRECT_PALETTED_U32 paletteU32 shorter than paletteLen");
                    }
                } else if (pal == null || pal.length < palLen) {
                    throw new IllegalArgumentException("OP_INDIRECT_PALETTED palette shorter than paletteLen");
                }
                if (rec.longs == null || rec.longs.length < rec.longCount) {
                    throw new IllegalArgumentException("Indirect paletted longs shorter than longCount");
                }
                int bpe = rec.bpe;
                int epl = 64 / bpe;
                long mask = (1L << bpe) - 1L;
                long[] words = rec.longs;
                int fullLongs = SECTION_VOLUME / epl;
                int rem = SECTION_VOLUME - fullLongs * epl;
                int idx = 0;
                int nonAir = 0;
                for (int wi = 0; wi < fullLongs; wi++) {
                    long word = words[wi];
                    for (int lane = 0; lane < epl; lane++) {
                        int pi = (int) (word & mask);
                        int st = pi < palLen ? (wide ? pal32[pi] : (pal[pi] & MAX_U16)) : 0;
                        outStates4096[idx++] = st;
                        if (st != 0) {
                            nonAir++;
                        }
                        word >>>= bpe;
                    }
                }
                if (rem > 0) {
                    long tail = words[fullLongs];
                    for (int lane = 0; lane < rem; lane++) {
                        int pi = (int) (tail & mask);
                        int st = pi < palLen ? (wide ? pal32[pi] : (pal[pi] & MAX_U16)) : 0;
                        outStates4096[idx++] = st;
                        if (st != 0) {
                            nonAir++;
                        }
                        tail >>>= bpe;
                    }
                }
                return nonAir;
            }
            case OP_DIRECT_GLOBAL: {
                if (rec.longs == null || rec.longs.length < rec.longCount) {
                    throw new IllegalArgumentException("OP_DIRECT_GLOBAL longs shorter than longCount");
                }
                int bpe = rec.bpe;
                int epl = 64 / bpe;
                long mask = (1L << bpe) - 1L;
                long[] words = rec.longs;
                int fullLongs = SECTION_VOLUME / epl;
                int rem = SECTION_VOLUME - fullLongs * epl;
                int idx = 0;
                int nonAir = 0;
                for (int wi = 0; wi < fullLongs; wi++) {
                    long word = words[wi];
                    for (int lane = 0; lane < epl; lane++) {
                        int st = (int) (word & mask);
                        outStates4096[idx++] = st;
                        if (st != 0) {
                            nonAir++;
                        }
                        word >>>= bpe;
                    }
                }
                if (rem > 0) {
                    long tail = words[fullLongs];
                    for (int lane = 0; lane < rem; lane++) {
                        int st = (int) (tail & mask);
                        outStates4096[idx++] = st;
                        if (st != 0) {
                            nonAir++;
                        }
                        tail >>>= bpe;
                    }
                }
                return nonAir;
            }
            case OP_LEGACY_1710_SPLIT: {
                boolean hasMsb = rec.hasLegacyMsb();
                if (rec.legacyLsb == null || rec.legacyLsb.length < LEGACY_LSB_BYTES) {
                    throw new IllegalArgumentException("OP_LEGACY_1710_SPLIT legacyLsb missing or short");
                }
                if (hasMsb && (rec.legacyMsb == null || rec.legacyMsb.length < LEGACY_MSB_BYTES)) {
                    throw new IllegalArgumentException("OP_LEGACY_1710_SPLIT legacyMsb missing or short");
                }
                if (rec.legacyMeta == null || rec.legacyMeta.length < LEGACY_META_BYTES) {
                    throw new IllegalArgumentException("OP_LEGACY_1710_SPLIT legacyMeta missing or short");
                }
                byte[] lsb = rec.legacyLsb;
                byte[] msb = hasMsb ? rec.legacyMsb : null;
                byte[] meta = rec.legacyMeta;
                int nonAir = 0;
                for (int pair = 0; pair < LEGACY_META_BYTES; pair++) {
                    int i0 = pair << 1;
                    int lsb0 = lsb[i0] & 0xFF;
                    int lsb1 = lsb[i0 + 1] & 0xFF;
                    int msbB = msb != null ? (msb[pair] & 0xFF) : 0;
                    int metaB = meta[pair] & 0xFF;
                    int s0 = ((msbB & 0x0F) << 12) | (lsb0 << 4) | (metaB & 0x0F);
                    int s1 = (((msbB >>> 4) & 0x0F) << 12) | (lsb1 << 4) | ((metaB >>> 4) & 0x0F);
                    outStates4096[i0] = s0;
                    outStates4096[i0 + 1] = s1;
                    if (s0 != 0) {
                        nonAir++;
                    }
                    if (s1 != 0) {
                        nonAir++;
                    }
                }
                return nonAir;
            }
            default:
                throw new IllegalArgumentException("Unsupported opMode: " + rec.opMode);
        }
    }

    /**
     * Populates a 64-word {@code u64} opaque bitset ({@code YZX} bit index) from unpacked states
     * without heap allocations, returning the total number of opaque voxels ({@code 0..4096}).
     */
    public static int buildOpaqueBits(short[] states4096, boolean[] opaqueByState, long[] outOpaqueBits64) {
        if (states4096 == null || states4096.length < SECTION_VOLUME) {
            throw new IllegalArgumentException("states4096 must have length >= " + SECTION_VOLUME);
        }
        Objects.requireNonNull(opaqueByState, "opaqueByState");
        if (outOpaqueBits64 == null || outOpaqueBits64.length < OPAQUE_WORDS) {
            throw new IllegalArgumentException("outOpaqueBits64 must have length >= " + OPAQUE_WORDS);
        }
        int tableLen = opaqueByState.length;
        int opaqueCount = 0;
        for (int w = 0; w < OPAQUE_WORDS; w++) {
            long word = 0L;
            int base = w << 6;
            for (int b = 0; b < 64; b++) {
                int st = states4096[base + b] & 0xFFFF;
                if (st < tableLen && opaqueByState[st]) {
                    word |= 1L << b;
                    opaqueCount++;
                }
            }
            outOpaqueBits64[w] = word;
        }
        return opaqueCount;
    }

    /** Returns the bit mask {@code 1L << (fromFace * 6 + toFace)}, or {@code 0L} if either face is invalid. */
    public static long visibilityBit(int fromFace, int toFace) {
        if (fromFace < 0 || fromFace >= FACE_COUNT || toFace < 0 || toFace >= FACE_COUNT) {
            return 0L;
        }
        return 1L << (fromFace * FACE_COUNT + toFace);
    }

    /** Returns {@code true} when {@code visMask36} connects {@code fromFace} and {@code toFace}. */
    public static boolean canSeeThrough(long visMask36, int fromFace, int toFace) {
        long bit = visibilityBit(fromFace, toFace);
        return bit != 0L && (visMask36 & bit) != 0L;
    }

    /**
     * Computes the symmetric 6x6 (36-bit) cave-visibility bitmask ({@code u64}) for a 16x16x16
     * section using a caller-owned {@link VisibilityScratch} (strictly zero heap allocations).
     *
     * <p>Bit {@code fromFace * 6 + toFace} is set when {@code fromFace} and {@code toFace}
     * share a 6-connected passable component (symmetric for all pairs); diagonal bit
     * {@code face * 6 + face} is set when {@code face} has at least one passable voxel.
     * Bit {@code idx} of {@code opaqueBits64} is {@code 1} for opaque full cubes in canonical
     * {@code YZX} order ({@code (y << 8) | (z << 4) | x}).
     */
    public static long computeCaveVisibilityMask(long[] opaqueBits64, VisibilityScratch scratch) {
        if (opaqueBits64 == null || opaqueBits64.length < OPAQUE_WORDS) {
            throw new IllegalArgumentException("opaqueBits64 must have length >= " + OPAQUE_WORDS);
        }
        Objects.requireNonNull(scratch, "scratch");
        long[] visited = scratch.visited;
        int opaqueCount = 0;
        for (int w = 0; w < OPAQUE_WORDS; w++) {
            long word = opaqueBits64[w];
            visited[w] = word;
            opaqueCount += Long.bitCount(word);
        }
        if (opaqueCount < MIN_CUT_OPAQUE) {
            return VIS_MASK_ALL;
        }
        if (opaqueCount >= SECTION_VOLUME) {
            return VIS_MASK_NONE;
        }
        short[] queue = scratch.queue;
        long vis = VIS_MASK_NONE;
        for (int z = 0; z < 16; z++) {
            int rowBase = z << 4;
            for (int x = 0; x < 16; x++) {
                int fmDown = floodComponent(rowBase | x, queue, visited);
                if (fmDown != 0) {
                    if (fmDown == VIS_ALL_FACES) {
                        return VIS_MASK_ALL;
                    }
                    vis = connectFaceMask(vis, fmDown);
                    if (vis == VIS_MASK_ALL) {
                        return VIS_MASK_ALL;
                    }
                }
                int fmUp = floodComponent((15 << 8) | rowBase | x, queue, visited);
                if (fmUp != 0) {
                    if (fmUp == VIS_ALL_FACES) {
                        return VIS_MASK_ALL;
                    }
                    vis = connectFaceMask(vis, fmUp);
                    if (vis == VIS_MASK_ALL) {
                        return VIS_MASK_ALL;
                    }
                }
            }
        }
        for (int y = 1; y < 15; y++) {
            int yBase = y << 8;
            for (int x = 0; x < 16; x++) {
                int fmNorth = floodComponent(yBase | x, queue, visited);
                if (fmNorth != 0) {
                    if (fmNorth == VIS_ALL_FACES) {
                        return VIS_MASK_ALL;
                    }
                    vis = connectFaceMask(vis, fmNorth);
                    if (vis == VIS_MASK_ALL) {
                        return VIS_MASK_ALL;
                    }
                }
                int fmSouth = floodComponent(yBase | (15 << 4) | x, queue, visited);
                if (fmSouth != 0) {
                    if (fmSouth == VIS_ALL_FACES) {
                        return VIS_MASK_ALL;
                    }
                    vis = connectFaceMask(vis, fmSouth);
                    if (vis == VIS_MASK_ALL) {
                        return VIS_MASK_ALL;
                    }
                }
            }
            for (int z = 1; z < 15; z++) {
                int yzBase = yBase | (z << 4);
                int fmWest = floodComponent(yzBase, queue, visited);
                if (fmWest != 0) {
                    if (fmWest == VIS_ALL_FACES) {
                        return VIS_MASK_ALL;
                    }
                    vis = connectFaceMask(vis, fmWest);
                    if (vis == VIS_MASK_ALL) {
                        return VIS_MASK_ALL;
                    }
                }
                int fmEast = floodComponent(yzBase | 15, queue, visited);
                if (fmEast != 0) {
                    if (fmEast == VIS_ALL_FACES) {
                        return VIS_MASK_ALL;
                    }
                    vis = connectFaceMask(vis, fmEast);
                    if (vis == VIS_MASK_ALL) {
                        return VIS_MASK_ALL;
                    }
                }
            }
        }
        return vis;
    }

    /** Convenience overload allocating a temporary {@link VisibilityScratch}. */
    public static long computeCaveVisibilityMask(long[] opaqueBits64) {
        return computeCaveVisibilityMask(opaqueBits64, new VisibilityScratch());
    }

    /**
     * Converts a symmetric 36-bit cave-visibility mask into the compact 21-bit
     * {@code perf_terrain.SectionVisMatrix} layout (bits {@code 0..14} unordered pairs,
     * bits {@code 16..21} open faces).
     */
    public static int packSectionVisMatrix21(long visMask36) {
        long m = visMask36 & VIS_MASK_ALL;
        int out = 0;
        for (int a = 0; a < FACE_COUNT; a++) {
            if ((m & (1L << (a * FACE_COUNT + a))) != 0L) {
                out |= 1 << (VIS_MATRIX21_DIAG_SHIFT + a);
            }
            for (int b = a + 1; b < FACE_COUNT; b++) {
                long ab = 1L << (a * FACE_COUNT + b);
                long ba = 1L << (b * FACE_COUNT + a);
                if ((m & (ab | ba)) != 0L) {
                    out |= 1 << (VIS_PAIR_ROW_OFF[a] + (b - a - 1));
                    out |= 1 << (VIS_MATRIX21_DIAG_SHIFT + a);
                    out |= 1 << (VIS_MATRIX21_DIAG_SHIFT + b);
                }
            }
        }
        return out;
    }

    /** Expands a compact 21-bit {@code perf_terrain.SectionVisMatrix} into a symmetric 36-bit mask. */
    public static long unpackSectionVisMatrix21(int bits21) {
        int b = bits21 & VIS_MATRIX21_ALL;
        long out = 0L;
        for (int f = 0; f < FACE_COUNT; f++) {
            if ((b & (1 << (VIS_MATRIX21_DIAG_SHIFT + f))) != 0) {
                out |= 1L << (f * FACE_COUNT + f);
            }
        }
        for (int a = 0; a < FACE_COUNT; a++) {
            for (int c = a + 1; c < FACE_COUNT; c++) {
                if ((b & (1 << (VIS_PAIR_ROW_OFF[a] + (c - a - 1)))) != 0) {
                    out |= (1L << (a * FACE_COUNT + c)) | (1L << (c * FACE_COUNT + a));
                }
            }
        }
        return out;
    }

    private static long connectFaceMask(long vis, int faceMask) {
        long row = faceMask & VIS_ALL_FACES;
        long acc = vis;
        for (int a = 0; a < FACE_COUNT; a++) {
            if ((faceMask & (1 << a)) != 0) {
                acc |= row << (a * FACE_COUNT);
            }
        }
        return acc;
    }

    private static int floodComponent(int startIdx, short[] queue, long[] visited) {
        int sw = startIdx >>> 6;
        long sb = 1L << (startIdx & 63);
        if ((visited[sw] & sb) != 0L) {
            return 0;
        }
        visited[sw] |= sb;
        queue[0] = (short) startIdx;
        int head = 0;
        int tail = 1;
        int faces = 0;
        while (head < tail) {
            int cur = queue[head++] & 0xFFFF;
            int x = cur & 15;
            int z = (cur >>> 4) & 15;
            int y = cur >>> 8;

            if (y == 0) {
                faces |= 1 << FACE_DOWN;
            } else {
                tail = tryEnqueue(cur - 256, queue, visited, tail);
            }
            if (y == 15) {
                faces |= 1 << FACE_UP;
            } else {
                tail = tryEnqueue(cur + 256, queue, visited, tail);
            }
            if (z == 0) {
                faces |= 1 << FACE_NORTH;
            } else {
                tail = tryEnqueue(cur - 16, queue, visited, tail);
            }
            if (z == 15) {
                faces |= 1 << FACE_SOUTH;
            } else {
                tail = tryEnqueue(cur + 16, queue, visited, tail);
            }
            if (x == 0) {
                faces |= 1 << FACE_WEST;
            } else {
                tail = tryEnqueue(cur - 1, queue, visited, tail);
            }
            if (x == 15) {
                faces |= 1 << FACE_EAST;
            } else {
                tail = tryEnqueue(cur + 1, queue, visited, tail);
            }
            if (faces == VIS_ALL_FACES) {
                return VIS_ALL_FACES;
            }
        }
        return faces;
    }

    private static int tryEnqueue(int nb, short[] queue, long[] visited, int tail) {
        int w = nb >>> 6;
        long bit = 1L << (nb & 63);
        if ((visited[w] & bit) == 0L) {
            visited[w] |= bit;
            queue[tail++] = (short) nb;
        }
        return tail;
    }

    private static void validateAlignment(OffHeapRegion region) {
        long addr = region.address();
        if (addr != 0L && (addr & 7L) != 0L) {
            throw new IllegalArgumentException(
                "ChunkIngestRing base address must be 8-byte aligned: 0x" + Long.toHexString(addr)
            );
        }
    }

    private static void validateCapacity(long capacity) {
        if (!isValidCapacity(capacity)) {
            throw new IllegalArgumentException(
                "ChunkIngestRing capacity must be a power of two in ["
                    + MIN_RING_CAPACITY + ", " + MAX_RING_CAPACITY + "], got " + capacity
            );
        }
    }

    private static long readValidatedCapacity(OffHeapRegion ring) {
        Objects.requireNonNull(ring, "ring");
        validateAlignment(ring);
        if (ring.byteSize() < RING_HEADER_BYTES + MIN_RING_CAPACITY) {
            throw new IllegalArgumentException("Region too small for ChunkIngestRing: " + ring.byteSize() + " B");
        }
        long cap = ring.loadLongAcquire(RING_OFF_CAP);
        validateCapacity(cap);
        if (ring.byteSize() < RING_HEADER_BYTES + cap) {
            throw new IllegalArgumentException(
                "Region size " + ring.byteSize() + " is smaller than header + cap " + (RING_HEADER_BYTES + cap)
            );
        }
        return cap;
    }

    private static void validateWriteArgs(
        int opMode,
        int bpe,
        int flags,
        short[] palette,
        int[] paletteU32,
        int paletteLen,
        boolean useInlineUniform,
        long[] longs,
        int longCount,
        byte[] skyLight2048,
        byte[] blockLight2048,
        int[] biomes64
    ) {
        if ((flags & ~VALID_FLAGS_MASK) != 0) {
            throw new IllegalArgumentException("Unsupported flags bits set: 0x" + Integer.toHexString(flags));
        }
        if (bpe < 0 || bpe > 0xFF) {
            throw new IllegalArgumentException("bpe out of u8 range: " + bpe);
        }
        if (paletteLen < 0 || paletteLen > MAX_U16) {
            throw new IllegalArgumentException("paletteLen out of u16 range: " + paletteLen);
        }
        if (longCount < 0 || longCount > MAX_U16) {
            throw new IllegalArgumentException("longCount out of u16 range: " + longCount);
        }
        if (!isValidRecordHeader(opMode, bpe, flags, paletteLen, longCount)) {
            throw new IllegalArgumentException(
                "Invalid ChunkIngestRecord header: opMode=" + opMode
                    + " bpe=" + bpe + " flags=0x" + Integer.toHexString(flags)
                    + " paletteLen=" + paletteLen + " longCount=" + longCount
            );
        }
        if (paletteLen > 0 && !useInlineUniform) {
            if (isU32PaletteOp(opMode)) {
                if (paletteU32 == null || paletteU32.length < paletteLen) {
                    throw new IllegalArgumentException(
                        "u32 palette array is null or shorter than paletteLen=" + paletteLen
                    );
                }
            } else if (paletteU32 != null) {
                if (paletteU32.length < paletteLen) {
                    throw new IllegalArgumentException("palette array is shorter than paletteLen=" + paletteLen);
                }
                for (int i = 0; i < paletteLen; i++) {
                    if ((paletteU32[i] & ~MAX_U16) != 0) {
                        throw new IllegalArgumentException(
                            "palette[" + i + "] exceeds u16 for opMode=" + opMode + ": "
                                + Integer.toUnsignedString(paletteU32[i])
                        );
                    }
                }
            } else if (palette == null || palette.length < paletteLen) {
                throw new IllegalArgumentException("palette array is null or shorter than paletteLen=" + paletteLen);
            }
        }
        if (longCount > 0 && (longs == null || longs.length < longCount)) {
            throw new IllegalArgumentException("longs array is null or shorter than longCount=" + longCount);
        }
        if ((flags & FLAG_HAS_SKY_ARRAY) != 0 && (skyLight2048 == null || skyLight2048.length < LIGHT_ARRAY_BYTES)) {
            throw new IllegalArgumentException("FLAG_HAS_SKY_ARRAY set but skyLight2048 is null or < 2048 B");
        }
        if ((flags & FLAG_HAS_BLOCK_ARRAY) != 0 && (blockLight2048 == null || blockLight2048.length < LIGHT_ARRAY_BYTES)) {
            throw new IllegalArgumentException("FLAG_HAS_BLOCK_ARRAY set but blockLight2048 is null or < 2048 B");
        }
        if ((flags & FLAG_HAS_BIOMES_64) != 0 && (biomes64 == null || biomes64.length < BIOME_COUNT)) {
            throw new IllegalArgumentException("FLAG_HAS_BIOMES_64 set but biomes64 is null or < 64 ints");
        }
    }

    private static boolean isValidRecordHeader(int opMode, int bpe, int flags, int paletteLen, int longCount) {
        if ((flags & ~VALID_FLAGS_MASK) != 0) {
            return false;
        }
        switch (opMode) {
            case OP_UNIFORM:
            case OP_UNIFORM_U32:
                return (flags & FLAG_LEGACY_HAS_MSB) == 0
                    && bpe == 0
                    && paletteLen == 1
                    && longCount == 0;
            case OP_INDIRECT_PALETTED:
            case OP_INDIRECT_PALETTED_U32:
                return (flags & FLAG_LEGACY_HAS_MSB) == 0
                    && bpe >= 1
                    && bpe <= MAX_INDIRECT_BPE
                    && paletteLen >= 1
                    && paletteLen <= (1 << bpe)
                    && paletteLen <= MAX_INDIRECT_PALETTE_LEN
                    && longCount == requiredLongCount(bpe);
            case OP_DIRECT_GLOBAL:
                return (flags & FLAG_LEGACY_HAS_MSB) == 0
                    && bpe >= MIN_DIRECT_BPE
                    && bpe <= MAX_DIRECT_BPE
                    && paletteLen == 0
                    && longCount == requiredLongCount(bpe);
            case OP_LEGACY_1710_SPLIT:
                return bpe == 0
                    && paletteLen == 0
                    && longCount == 0;
            case OP_UNLOAD_COLUMN:
            case OP_UNLOAD_SECTION:
                return bpe == 0
                    && paletteLen == 0
                    && longCount == 0
                    && (flags & UNLOAD_FORBIDDEN_FLAGS_MASK) == 0;
            default:
                return false;
        }
    }

    private static void incrementDropped(OffHeapRegion ring) {
        long cur = ring.getLong(RING_OFF_DROPPED);
        if (cur != -1L) {
            ring.storeLongRelease(RING_OFF_DROPPED, cur + 1L);
        }
    }
}
