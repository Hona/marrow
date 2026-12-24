package com.marrow.hostcore;

import java.util.Arrays;
import java.util.Objects;

/**
 * Canonical little-endian {@code MCS1} v1 chunk-column snapshot encoder and strict validator,
 * matching {@code packages/core/wire/mcs1.blood} and {@code packages/sdk/mcs1.blood}
 * ({@code Mcs1Reader}) byte-for-byte.
 *
 * <p>Shared by loaded-chunk snapshot tests and Wave 3 saved-chunk / terrain-preview producers
 * ({@code #363}, {@code #364}). Supports full unsigned 32-bit block-state IDs across all five
 * section modes ({@code UNIFORM}, {@code PAL4}, {@code PAL8}, {@code PAL16}, {@code RAW_U32}).
 */
public final class ChunkSnapshotCodec {

    /** Little-endian FourCC magic ({@code "MCS1"}). */
    public static final int MAGIC = 0x3153_434D;
    /** Current {@code MCS1} format version. */
    public static final int VERSION = 1;
    /** Fixed column header length in bytes. */
    public static final int HEADER_BYTES = 32;
    /** Fixed per-section header length in bytes. */
    public static final int SECTION_HEADER_BYTES = 8;
    /** Maximum sections permitted in one {@code MCS1} column snapshot. */
    public static final int MAX_SECTIONS = 256;
    /** Voxels per {@code 16x16x16} section. */
    public static final int SECTION_VOLUME = 4096;
    /** Byte length of a {@code PAL4} nibble-packed state array. */
    public static final int PAL4_STATE_BYTES = 2048;
    /** Byte length of a {@code PAL8} byte state array. */
    public static final int PAL8_STATE_BYTES = 4096;
    /** Byte length of a {@code PAL16} {@code u16} LE state array. */
    public static final int PAL16_STATE_BYTES = 8192;
    /** Byte length of a {@code RAW_U32} {@code u32} LE state array. */
    public static final int RAW_U32_STATE_BYTES = 16384;
    /** Byte length of one nibble-packed sky or block light array. */
    public static final int LIGHT_BYTES = 2048;
    /** Quart-biome count per section ({@code 4x4x4}). */
    public static final int BIOME_COUNT = 64;
    /** Byte length of a full {@code 64 x u32} biome array. */
    public static final int BIOME_BYTES = 256;
    /** Byte length of a uniform {@code 1 x u32} biome entry. */
    public static final int UNIFORM_BIOME_BYTES = 4;
    /** Maximum valid light fill nibble. */
    public static final int MAX_LIGHT_FILL = 15;
    /** Maximum palette entries for {@link #MODE_PAL16}. */
    public static final int PAL16_MAX_LEN = 4096;
    /** Largest {@link #MODE_PAL16} palette strictly smaller than {@link #MODE_RAW_U32}. */
    public static final int PAL16_AUTO_MAX_LEN = 2047;
    /** Hard upper bound on a single {@code MCS1} snapshot payload (8 MiB). */
    public static final int MAX_SNAPSHOT_BYTES = 8 * 1024 * 1024;

    // Header flags (u16).
    public static final int FLAG_UNLOADING = 1;
    public static final int FLAG_LIGHT_CORRECT = 2;
    public static final int FLAG_UPGRADED_DFU = 4;
    public static final int FLAG_PREVIEW_ONLY = 8;
    public static final int FLAG_HAS_MOD_PREVIEW = 16;
    public static final int FLAG_UNPREVIEWED_GEN_MOD = 32;
    public static final int FLAG_PREVIEW_PARTIAL = 64;
    public static final int FLAG_FROM_LOADED = 128;
    public static final int FLAG_VALID_MASK = 0x00FF;

    // Accuracy (u8).
    public static final int ACCURACY_EXACT_LOADED = 0;
    public static final int ACCURACY_BASE_NOISE = 1;
    public static final int ACCURACY_TERRAIN_NO_FEATURES = 2;
    public static final int ACCURACY_SAVED_DISK = 3;

    /** Minecraft 26.4.1 {@code ChunkStatus.FULL.getIndex()}. */
    public static final int STATUS_FULL = 10;

    // Section modes (u8).
    public static final int MODE_UNIFORM = 0;
    public static final int MODE_PAL4 = 1;
    public static final int MODE_PAL8 = 2;
    public static final int MODE_PAL16 = 3;
    public static final int MODE_RAW_U32 = 4;

    // Section flags (u8).
    public static final int SEC_HAS_SKY = 1;
    public static final int SEC_HAS_BLOCK = 2;
    public static final int SEC_HAS_BIOMES = 4;
    public static final int SEC_UNIFORM_BIOME = 8;
    public static final int SEC_FLAG_VALID_MASK = 0x0F;

    /** Parsed 32-byte {@code MCS1} column header. */
    public record Header(
        int version,
        int flags,
        int dim,
        int cx,
        int cz,
        short minSectionY,
        int sectionCount,
        int status,
        int accuracy,
        int generation
    ) {}

    /** Input data for encoding one {@code 16x16x16} section into {@code MCS1}. */
    public record SectionData(
        short sy,
        int[] states4096,
        int uniformState,
        int skyFill,
        byte[] skyLight2048,
        int blockFill,
        byte[] blockLight2048,
        int[] biomes64
    ) {
        /** Creates a uniform-state section input. */
        public static SectionData uniform(
            short sy, int stateId, int skyFill, byte[] skyLight2048,
            int blockFill, byte[] blockLight2048, int[] biomes64
        ) {
            return new SectionData(sy, null, stateId, skyFill, skyLight2048, blockFill, blockLight2048, biomes64);
        }

        /** Creates a dense {@code 4,096}-voxel YZX section input (auto-paletted on encode). */
        public static SectionData ofStates(
            short sy, int[] states4096, int skyFill, byte[] skyLight2048,
            int blockFill, byte[] blockLight2048, int[] biomes64
        ) {
            return new SectionData(sy, states4096, 0, skyFill, skyLight2048, blockFill, blockLight2048, biomes64);
        }
    }

    private ChunkSnapshotCodec() {}

    /** Returns the flat YZX voxel index {@code (ly * 16 + lz) * 16 + lx}. */
    public static int voxelIndex(int lx, int ly, int lz) {
        return ((ly & 15) << 8) | ((lz & 15) << 4) | (lx & 15);
    }

    /** Returns the flat YZX quart-biome index {@code (qy * 4 + qz) * 4 + qx}. */
    public static int biomeIndex(int qx, int qy, int qz) {
        return ((qy & 3) << 4) | ((qz & 3) << 2) | (qx & 3);
    }

    /** Returns the packed state-array byte length for {@code mode}, or {@code -1} if invalid. */
    public static int modeStatesBytes(int mode) {
        return switch (mode) {
            case MODE_UNIFORM -> 0;
            case MODE_PAL4 -> PAL4_STATE_BYTES;
            case MODE_PAL8 -> PAL8_STATE_BYTES;
            case MODE_PAL16 -> PAL16_STATE_BYTES;
            case MODE_RAW_U32 -> RAW_U32_STATE_BYTES;
            default -> -1;
        };
    }

    /** Returns {@code true} when {@code paletteLen} is valid for {@code mode}. */
    public static boolean isValidPaletteLen(int mode, int paletteLen) {
        return switch (mode) {
            case MODE_UNIFORM -> paletteLen == 1;
            case MODE_PAL4 -> paletteLen >= 1 && paletteLen <= 16;
            case MODE_PAL8 -> paletteLen >= 1 && paletteLen <= 256;
            case MODE_PAL16 -> paletteLen >= 1 && paletteLen <= PAL16_MAX_LEN;
            case MODE_RAW_U32 -> paletteLen == 0;
            default -> false;
        };
    }

    /** Writes a 32-byte {@code MCS1} v1 header at {@code dst[off..off+32]}. */
    public static void writeHeader(
        byte[] dst,
        int off,
        int flags,
        int dim,
        int cx,
        int cz,
        short minSectionY,
        int sectionCount,
        int status,
        int accuracy,
        int generation
    ) {
        Objects.requireNonNull(dst, "dst");
        if (off < 0 || dst.length - off < HEADER_BYTES) {
            throw new IllegalArgumentException("dst buffer too small for MCS1 header");
        }
        if ((flags & ~FLAG_VALID_MASK) != 0) {
            throw new IllegalArgumentException("Invalid MCS1 flags: 0x" + Integer.toHexString(flags));
        }
        if (sectionCount < 0 || sectionCount > MAX_SECTIONS) {
            throw new IllegalArgumentException("Invalid MCS1 sectionCount: " + sectionCount);
        }
        if (status < 0 || status > 0xFF) {
            throw new IllegalArgumentException("Invalid MCS1 status: " + status);
        }
        if (accuracy < 0 || accuracy > ACCURACY_SAVED_DISK) {
            throw new IllegalArgumentException("Invalid MCS1 accuracy: " + accuracy);
        }
        putI32(dst, off, MAGIC);
        putU16(dst, off + 4, VERSION);
        putU16(dst, off + 6, flags);
        putI32(dst, off + 8, dim);
        putI32(dst, off + 12, cx);
        putI32(dst, off + 16, cz);
        putU16(dst, off + 20, minSectionY & 0xFFFF);
        putU16(dst, off + 22, sectionCount);
        dst[off + 24] = (byte) status;
        dst[off + 25] = (byte) accuracy;
        putU16(dst, off + 26, 0);
        putI32(dst, off + 28, generation);
    }

    /**
     * Reusable encoder that builds canonical {@code MCS1} v1 snapshots with minimal allocations.
     * Not thread-safe; keep one instance per worker thread.
     */
    public static final class Encoder {
        private static final int HT_SIZE = 4096;
        private static final int HT_MASK = HT_SIZE - 1;

        private final int[] htKeys = new int[HT_SIZE];
        private final int[] htVals = new int[HT_SIZE];
        private final int[] palette = new int[PAL16_AUTO_MAX_LEN];
        private final short[] indices = new short[SECTION_VOLUME];
        private byte[] buf = new byte[4096];
        private int pos;

        /** Creates a reusable {@code MCS1} encoder. */
        public Encoder() {}

        private void ensure(int extra) {
            int need = pos + extra;
            if (need < 0 || need > MAX_SNAPSHOT_BYTES) {
                throw new IllegalArgumentException("MCS1 snapshot exceeds MAX_SNAPSHOT_BYTES");
            }
            if (need > buf.length) {
                int next = buf.length;
                while (next < need) {
                    next = Math.min(MAX_SNAPSHOT_BYTES, next << 1);
                }
                buf = Arrays.copyOf(buf, next);
            }
        }

        /**
         * Encodes a complete {@code MCS1} v1 column snapshot and returns an exact-sized byte array.
         * {@code sections} must have strictly ascending {@code sy >= minSectionY}.
         */
        public byte[] encodeColumn(
            int flags,
            int dim,
            int cx,
            int cz,
            short minSectionY,
            int status,
            int accuracy,
            int generation,
            SectionData[] sections
        ) {
            Objects.requireNonNull(sections, "sections");
            if (sections.length > MAX_SECTIONS) {
                throw new IllegalArgumentException("Too many sections: " + sections.length);
            }
            pos = 0;
            ensure(HEADER_BYTES);
            writeHeader(buf, 0, flags, dim, cx, cz, minSectionY, sections.length, status, accuracy, generation);
            pos = HEADER_BYTES;
            short prevSy = 0;
            for (int i = 0; i < sections.length; i++) {
                SectionData sec = Objects.requireNonNull(sections[i], "section");
                if (i == 0 ? sec.sy() < minSectionY : sec.sy() <= prevSy) {
                    throw new IllegalArgumentException("Sections must be strictly ascending >= minSectionY");
                }
                prevSy = sec.sy();
                appendSection(sec);
            }
            return Arrays.copyOf(buf, pos);
        }

        private void appendSection(SectionData sec) {
            int skyFill = sec.skyFill();
            int blockFill = sec.blockFill();
            if (skyFill < 0 || skyFill > MAX_LIGHT_FILL || blockFill < 0 || blockFill > MAX_LIGHT_FILL) {
                throw new IllegalArgumentException("Light fill out of range [0, 15]");
            }
            byte[] skyArr = sec.skyLight2048();
            if (skyArr != null) {
                if (skyArr.length < LIGHT_BYTES) {
                    throw new IllegalArgumentException("skyLight2048 shorter than 2048 bytes");
                }
                int uni = ChunkIngestBridge.uniformNibble(skyArr, LIGHT_BYTES);
                if (uni >= 0) {
                    skyFill = uni;
                    skyArr = null;
                }
            }
            byte[] blkArr = sec.blockLight2048();
            if (blkArr != null) {
                if (blkArr.length < LIGHT_BYTES) {
                    throw new IllegalArgumentException("blockLight2048 shorter than 2048 bytes");
                }
                int uni = ChunkIngestBridge.uniformNibble(blkArr, LIGHT_BYTES);
                if (uni >= 0) {
                    blockFill = uni;
                    blkArr = null;
                }
            }
            int[] biomes = sec.biomes64();
            boolean hasBiomes = biomes != null;
            boolean uniBiome = false;
            int firstBiome = 0;
            if (hasBiomes) {
                if (biomes.length < BIOME_COUNT) {
                    throw new IllegalArgumentException("biomes64 shorter than 64 ints");
                }
                firstBiome = biomes[0];
                uniBiome = true;
                for (int i = 1; i < BIOME_COUNT; i++) {
                    if (biomes[i] != firstBiome) {
                        uniBiome = false;
                        break;
                    }
                }
            }

            int mode;
            int palLen;
            int[] states = sec.states4096();
            if (states == null) {
                mode = MODE_UNIFORM;
                palLen = 1;
                palette[0] = sec.uniformState();
            } else {
                if (states.length < SECTION_VOLUME) {
                    throw new IllegalArgumentException("states4096 shorter than 4096 ints");
                }
                Arrays.fill(htVals, -1);
                palLen = 0;
                boolean raw = false;
                boolean hasLast = false;
                int lastState = 0;
                int lastIdx = 0;
                for (int i = 0; i < SECTION_VOLUME; i++) {
                    int st = states[i];
                    if (hasLast && st == lastState) {
                        indices[i] = (short) lastIdx;
                        continue;
                    }
                    int slot = (st * 0x9E3779B1) >>> 20;
                    int found = -1;
                    for (;;) {
                        int v = htVals[slot];
                        if (v < 0) {
                            break;
                        }
                        if (htKeys[slot] == st) {
                            found = v;
                            break;
                        }
                        slot = (slot + 1) & HT_MASK;
                    }
                    if (found < 0) {
                        if (palLen >= PAL16_AUTO_MAX_LEN) {
                            raw = true;
                            break;
                        }
                        found = palLen++;
                        palette[found] = st;
                        htKeys[slot] = st;
                        htVals[slot] = found;
                    }
                    indices[i] = (short) found;
                    hasLast = true;
                    lastState = st;
                    lastIdx = found;
                }
                if (raw) {
                    mode = MODE_RAW_U32;
                    palLen = 0;
                } else if (palLen == 1) {
                    mode = MODE_UNIFORM;
                } else if (palLen <= 16) {
                    mode = MODE_PAL4;
                } else if (palLen <= 256) {
                    mode = MODE_PAL8;
                } else {
                    mode = MODE_PAL16;
                }
            }

            int secFlags = 0;
            if (skyArr != null) secFlags |= SEC_HAS_SKY;
            if (blkArr != null) secFlags |= SEC_HAS_BLOCK;
            if (hasBiomes) {
                secFlags |= SEC_HAS_BIOMES;
                if (uniBiome) secFlags |= SEC_UNIFORM_BIOME;
            }
            int stBytes = modeStatesBytes(mode);
            int bioBytes = !hasBiomes ? 0 : (uniBiome ? UNIFORM_BIOME_BYTES : BIOME_BYTES);
            int total = SECTION_HEADER_BYTES + palLen * 4 + stBytes
                + (skyArr != null ? LIGHT_BYTES : 0)
                + (blkArr != null ? LIGHT_BYTES : 0)
                + bioBytes;
            ensure(total);

            putU16(buf, pos, sec.sy() & 0xFFFF);
            buf[pos + 2] = (byte) mode;
            buf[pos + 3] = (byte) secFlags;
            buf[pos + 4] = (byte) skyFill;
            buf[pos + 5] = (byte) blockFill;
            putU16(buf, pos + 6, palLen);
            pos += SECTION_HEADER_BYTES;

            for (int i = 0; i < palLen; i++) {
                putI32(buf, pos, palette[i]);
                pos += 4;
            }
            if (mode == MODE_PAL4) {
                for (int i = 0; i < PAL4_STATE_BYTES; i++) {
                    int lo = indices[i << 1] & 0x0F;
                    int hi = indices[(i << 1) + 1] & 0x0F;
                    buf[pos++] = (byte) (lo | (hi << 4));
                }
            } else if (mode == MODE_PAL8) {
                for (int i = 0; i < SECTION_VOLUME; i++) {
                    buf[pos++] = (byte) (indices[i] & 0xFF);
                }
            } else if (mode == MODE_PAL16) {
                for (int i = 0; i < SECTION_VOLUME; i++) {
                    putU16(buf, pos, indices[i] & 0xFFFF);
                    pos += 2;
                }
            } else if (mode == MODE_RAW_U32) {
                for (int i = 0; i < SECTION_VOLUME; i++) {
                    putI32(buf, pos, states[i]);
                    pos += 4;
                }
            }
            if (skyArr != null) {
                System.arraycopy(skyArr, 0, buf, pos, LIGHT_BYTES);
                pos += LIGHT_BYTES;
            }
            if (blkArr != null) {
                System.arraycopy(blkArr, 0, buf, pos, LIGHT_BYTES);
                pos += LIGHT_BYTES;
            }
            if (hasBiomes) {
                if (uniBiome) {
                    putI32(buf, pos, firstBiome);
                    pos += 4;
                } else {
                    for (int i = 0; i < BIOME_COUNT; i++) {
                        putI32(buf, pos, biomes[i]);
                        pos += 4;
                    }
                }
            }
        }
    }

    /**
     * Strictly validates {@code buf[off..off+len]} as a complete {@code MCS1} v1 snapshot and
     * returns its parsed {@link Header}. Throws {@link IllegalArgumentException} on any defect.
     */
    public static Header validate(byte[] buf, int off, int len) {
        Objects.requireNonNull(buf, "buf");
        if (off < 0 || len < HEADER_BYTES || buf.length - off < len) {
            throw new IllegalArgumentException("Truncated MCS1 buffer");
        }
        int end = off + len;
        if (getI32(buf, off) != MAGIC) {
            throw new IllegalArgumentException("Bad MCS1 magic");
        }
        int version = getU16(buf, off + 4);
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported MCS1 version: " + version);
        }
        int flags = getU16(buf, off + 6);
        if ((flags & ~FLAG_VALID_MASK) != 0) {
            throw new IllegalArgumentException("Invalid MCS1 flags: 0x" + Integer.toHexString(flags));
        }
        int dim = getI32(buf, off + 8);
        int cx = getI32(buf, off + 12);
        int cz = getI32(buf, off + 16);
        short minSy = (short) getU16(buf, off + 20);
        int secCount = getU16(buf, off + 22);
        if (secCount > MAX_SECTIONS) {
            throw new IllegalArgumentException("Too many MCS1 sections: " + secCount);
        }
        int status = buf[off + 24] & 0xFF;
        int accuracy = buf[off + 25] & 0xFF;
        if (accuracy > ACCURACY_SAVED_DISK) {
            throw new IllegalArgumentException("Invalid MCS1 accuracy: " + accuracy);
        }
        if (getU16(buf, off + 26) != 0) {
            throw new IllegalArgumentException("Non-zero MCS1 reserved field");
        }
        int generation = getI32(buf, off + 28);

        int cur = off + HEADER_BYTES;
        short prevSy = 0;
        for (int i = 0; i < secCount; i++) {
            if (end - cur < SECTION_HEADER_BYTES) {
                throw new IllegalArgumentException("Truncated MCS1 section header at " + i);
            }
            short sy = (short) getU16(buf, cur);
            int mode = buf[cur + 2] & 0xFF;
            int sf = buf[cur + 3] & 0xFF;
            int skyFill = buf[cur + 4] & 0xFF;
            int blkFill = buf[cur + 5] & 0xFF;
            int palLen = getU16(buf, cur + 6);
            int stBytes = modeStatesBytes(mode);
            if (stBytes < 0) {
                throw new IllegalArgumentException("Invalid MCS1 section mode: " + mode);
            }
            if ((sf & ~SEC_FLAG_VALID_MASK) != 0
                || ((sf & SEC_UNIFORM_BIOME) != 0 && (sf & SEC_HAS_BIOMES) == 0)) {
                throw new IllegalArgumentException("Invalid MCS1 section flags: 0x" + Integer.toHexString(sf));
            }
            if (skyFill > MAX_LIGHT_FILL || blkFill > MAX_LIGHT_FILL) {
                throw new IllegalArgumentException("Invalid MCS1 light fill");
            }
            if (!isValidPaletteLen(mode, palLen)) {
                throw new IllegalArgumentException("Invalid MCS1 paletteLen=" + palLen + " for mode=" + mode);
            }
            if (i == 0 ? sy < minSy : sy <= prevSy) {
                throw new IllegalArgumentException("Invalid MCS1 section order at sy=" + sy);
            }
            prevSy = sy;
            int palBytes = palLen * 4;
            int skyBytes = (sf & SEC_HAS_SKY) != 0 ? LIGHT_BYTES : 0;
            int blkBytes = (sf & SEC_HAS_BLOCK) != 0 ? LIGHT_BYTES : 0;
            int bioBytes = (sf & SEC_HAS_BIOMES) == 0 ? 0
                : ((sf & SEC_UNIFORM_BIOME) != 0 ? UNIFORM_BIOME_BYTES : BIOME_BYTES);
            int payload = palBytes + stBytes + skyBytes + blkBytes + bioBytes;
            int bodyOff = cur + SECTION_HEADER_BYTES;
            if (end - bodyOff < payload) {
                throw new IllegalArgumentException("Truncated MCS1 section payload at " + i);
            }
            int stOff = bodyOff + palBytes;
            if (mode == MODE_PAL4 && palLen < 16) {
                for (int k = 0; k < PAL4_STATE_BYTES; k++) {
                    int b = buf[stOff + k] & 0xFF;
                    if ((b & 0x0F) >= palLen || (b >>> 4) >= palLen) {
                        throw new IllegalArgumentException("PAL4 palette index out of range");
                    }
                }
            } else if (mode == MODE_PAL8 && palLen < 256) {
                for (int k = 0; k < PAL8_STATE_BYTES; k++) {
                    if ((buf[stOff + k] & 0xFF) >= palLen) {
                        throw new IllegalArgumentException("PAL8 palette index out of range");
                    }
                }
            } else if (mode == MODE_PAL16) {
                for (int k = 0; k < SECTION_VOLUME; k++) {
                    if (getU16(buf, stOff + (k << 1)) >= palLen) {
                        throw new IllegalArgumentException("PAL16 palette index out of range");
                    }
                }
            }
            cur = bodyOff + payload;
        }
        if (cur != end) {
            throw new IllegalArgumentException("Trailing bytes after MCS1 snapshot: " + (end - cur));
        }
        return new Header(version, flags, dim, cx, cz, minSy, secCount, status, accuracy, generation);
    }

    private static void putU16(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
    }

    private static void putI32(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
        dst[off + 2] = (byte) (v >>> 16);
        dst[off + 3] = (byte) (v >>> 24);
    }

    private static int getU16(byte[] src, int off) {
        return (src[off] & 0xFF) | ((src[off + 1] & 0xFF) << 8);
    }

    private static int getI32(byte[] src, int off) {
        return (src[off] & 0xFF)
            | ((src[off + 1] & 0xFF) << 8)
            | ((src[off + 2] & 0xFF) << 16)
            | ((src[off + 3] & 0xFF) << 24);
    }
}
