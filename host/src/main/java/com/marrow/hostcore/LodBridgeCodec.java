package com.marrow.hostcore;

/**
 * Pure-{@code java.base} little-endian codec and budget helpers for the off-heap distant-terrain
 * LOD command ring ({@code MLD1}, Blood to Java, {@code marrow.lod_cmd_ring}) and GPU metadata
 * mirror ring ({@code MGM1}, Java to Blood, {@code marrow.gpu_meta_ring}).
 *
 * <p>Matches {@code packages/sdk/lod.blood} and {@code packages/runtime/lod_bridge.blood}
 * byte-for-byte without changing {@link HostAbi#ABI_SCHEMA_HASH}.
 */
public final class LodBridgeCodec {
    /** Four-byte little-endian magic {@code "MLD1"} ({@code 0x31444C4D}). */
    public static final int MLD1_MAGIC = 0x3144_4C4D;
    /** Four-byte little-endian magic {@code "MGM1"} ({@code 0x314D474D}). */
    public static final int MGM1_MAGIC = 0x314D_474D;

    /** {@code MLD1} opcode: insert or replace one LOD region ({@code 96 + vertBytes} bytes). */
    public static final int OP_UPSERT = 1;
    /** {@code MLD1} opcode: remove one LOD region ({@code 24} bytes). */
    public static final int OP_REMOVE = 2;
    /** {@code MLD1} opcode: update visibility and fade ({@code 32} bytes). */
    public static final int OP_SET_VISIBLE = 3;
    /** {@code MLD1} opcode: remove all LOD regions owned by {@code modSlot} ({@code 16} bytes). */
    public static final int OP_CLEAR_MOD = 4;
    /** {@code MLD1} opcode: remove all LOD regions across all mods ({@code 16} bytes). */
    public static final int OP_CLEAR_ALL = 5;

    /** {@code MGM1} opcode: GPU memory and LOD renderer telemetry snapshot ({@code 100} bytes). */
    public static final int MGM1_OP_MEM_INFO = 1;

    /** Sentinel {@code modSlot} carried by {@link #OP_CLEAR_ALL}. */
    public static final int ALL_SLOTS = 0xFFFF_FFFF;
    /** Maximum mod slot count (matches {@code MAX_MOD_SLOTS}). */
    public static final int MAX_MOD_SLOTS = 256;

    /** Opaque LOD render pass. */
    public static final int PASS_OPAQUE = 0;
    /** Translucent LOD render pass. */
    public static final int PASS_TRANSLUCENT = 1;

    /** Unindexed 16-byte quad vertex stream (4 vertices / 64 bytes per quad). */
    public static final int FMT_QUAD_V16 = 0;
    /** Unindexed 16-byte triangle vertex stream (3 vertices / 48 bytes per triangle). */
    public static final int FMT_TRI_V16 = 1;

    /** Region flag: keep resident without drawing. */
    public static final int FLAG_HIDDEN = 1;
    /** Region flag: opt into automatic vanilla-chunk seam masking when active. */
    public static final int FLAG_AUTO_SEAM_MASK = 2;
    /** Region flag: disable backface culling. */
    public static final int FLAG_DOUBLE_SIDED = 4;
    /** Bitmask of all recognized {@code LodRegionDesc.flags} bits. */
    public static final int FLAG_VALID_MASK = FLAG_HIDDEN | FLAG_AUTO_SEAM_MASK | FLAG_DOUBLE_SIDED;

    /** {@code Gpu.lod_upsert} status codes. */
    public static final int STATUS_OK = 0;
    public static final int STATUS_BUSY = 1;
    public static final int STATUS_OVER_BUDGET = 2;
    public static final int STATUS_BAD_ARG = 3;
    public static final int STATUS_DENIED = 4;

    /** {@code GpuMemoryInfo.flags}: device budget/usage comes from an OS budget query. */
    public static final int GPU_MEM_FLAG_OS_BUDGET = 1;
    /** {@code GpuMemoryInfo.flags}: GPU shares unified memory with the CPU. */
    public static final int GPU_MEM_FLAG_UNIFIED = 2;

    /** Byte size of one packed {@code LodVertex16}. */
    public static final int VERTEX_BYTES = 16;
    /** Byte size of one {@link #FMT_QUAD_V16} quad. */
    public static final int QUAD_BYTES = 64;
    /** Byte size of one {@link #FMT_TRI_V16} triangle. */
    public static final int TRI_BYTES = 48;

    /** Common {@code MLD1} header size ({@code magic, op, mod_slot, arg0}). */
    public static final int MLD1_HEADER_BYTES = 16;
    /** Wire byte size of {@code LodRegionDesc}. */
    public static final int DESC_BYTES = 80;
    /** Total header byte size of {@link #OP_UPSERT} ({@code 16 + 80}). */
    public static final int UPSERT_HEADER_BYTES = MLD1_HEADER_BYTES + DESC_BYTES;
    /** Exact byte size of {@link #OP_REMOVE}. */
    public static final int REMOVE_BYTES = 24;
    /** Exact byte size of {@link #OP_SET_VISIBLE}. */
    public static final int SET_VISIBLE_BYTES = 32;
    /** Exact byte size of {@link #OP_CLEAR_MOD} and {@link #OP_CLEAR_ALL}. */
    public static final int CLEAR_BYTES = 16;

    /** Maximum total live LOD regions across all mods. */
    public static final int MAX_REGIONS = 65_536;
    /** Maximum raw vertex payload per {@link #OP_UPSERT} ({@code 16 MiB}). */
    public static final int MAX_UPSERT_BYTES = 16 * 1024 * 1024;
    /** Maximum byte size of a single {@code MLD1} record. */
    public static final int MAX_MLD1_RECORD_BYTES = UPSERT_HEADER_BYTES + MAX_UPSERT_BYTES;

    /** Common {@code MGM1} header size ({@code magic, op}). */
    public static final int MGM1_HEADER_BYTES = 8;
    /** Wire byte size of {@code GpuMemoryInfo}. */
    public static final int MEM_INFO_WIRE_BYTES = 84;
    /** Exact byte size of {@link #MGM1_OP_MEM_INFO} ({@code 8 + 4 epoch + 4 pad + 84}). */
    public static final int MGM1_MEM_INFO_BYTES = 100;

    /** Default per-frame LOD vertex upload budget ({@code 16 MiB}). */
    public static final int DEFAULT_UPLOAD_BUDGET_BYTES = 16 * 1024 * 1024;
    /** Fallback LOD VRAM budget when {@code deviceBudgetBytes == 0} ({@code 512 MiB}). */
    public static final long DEFAULT_FALLBACK_BUDGET_BYTES = 512L * 1024L * 1024L;
    /** Default upper cap on automatic LOD VRAM budget ({@code 2 GiB}). */
    public static final long DEFAULT_MAX_BUDGET_BYTES = 2L * 1024L * 1024L * 1024L;

    /** JVM system property overriding the per-frame LOD upload budget in MiB ({@code 1..1024}). */
    public static final String PROP_UPLOAD_BUDGET_MB = "marrow.lod.upload_budget_mb";
    /** JVM system property overriding the maximum LOD VRAM budget in MiB ({@code 16..65536}). */
    public static final String PROP_MAX_VRAM_MB = "marrow.lod.max_vram_mb";

    private static final long MIB = 1024L * 1024L;
    private static final long MIN_OVERRIDE_VRAM_MB = 16L;
    private static final long MAX_OVERRIDE_VRAM_MB = 65_536L;
    private static final long MIN_UPLOAD_MB = 1L;
    private static final long MAX_UPLOAD_MB = 1024L;

    private LodBridgeCodec() {}

    /** Decoded 80-byte {@code LodRegionDesc}. */
    public record RegionDesc(
        long id,
        int dim,
        int pass,
        int format,
        int lodLevel,
        int flags,
        double originX,
        double originY,
        double originZ,
        float scaleXz,
        float scaleY,
        float minX,
        float minY,
        float minZ,
        float maxX,
        float maxY,
        float maxZ,
        float minDist,
        float maxDist
    ) {}

    /** Decoded {@link #MGM1_OP_MEM_INFO} snapshot (including {@code worldEpoch}). */
    public record MemInfo(
        int worldEpoch,
        long deviceBudgetBytes,
        long deviceUsedBytes,
        long lodBudgetBytes,
        long lodUsedBytes,
        long modUsedBytes,
        long marrowUsedBytes,
        long uploadPendingBytes,
        int uploadBudgetPerFrame,
        int lodRegionsLive,
        int lodRegionsDrawn,
        long lodTrisDrawn,
        int flags,
        int reserved
    ) {}

    /**
     * Computes the effective LOD VRAM budget in bytes: {@code marrow.lod.max_vram_mb} (clamped to
     * {@code 16..65536} MiB) when set to a valid positive integer, otherwise
     * {@code min(deviceBudgetBytes / 2, 2 GiB)}, falling back to {@code 512 MiB} when
     * {@code deviceBudgetBytes == 0}.
     */
    public static long computeLodBudgetBytes(long deviceBudgetBytes, String overrideMbProp) {
        long parsed = parsePositiveLong(overrideMbProp);
        if (parsed > 0L) {
            long clamped = Math.max(MIN_OVERRIDE_VRAM_MB, Math.min(MAX_OVERRIDE_VRAM_MB, parsed));
            return clamped * MIB;
        }
        if (deviceBudgetBytes == 0L) {
            return DEFAULT_FALLBACK_BUDGET_BYTES;
        }
        long half = Long.divideUnsigned(deviceBudgetBytes, 2L);
        return Long.compareUnsigned(half, DEFAULT_MAX_BUDGET_BYTES) < 0 ? half : DEFAULT_MAX_BUDGET_BYTES;
    }

    /**
     * Parses {@code marrow.lod.upload_budget_mb} (clamped to {@code 1..1024} MiB), returning
     * {@link #DEFAULT_UPLOAD_BUDGET_BYTES} ({@code 16 MiB}) when unset or invalid.
     */
    public static int parseUploadBudgetBytes(String prop) {
        long parsed = parsePositiveLong(prop);
        if (parsed <= 0L) {
            return DEFAULT_UPLOAD_BUDGET_BYTES;
        }
        long clamped = Math.max(MIN_UPLOAD_MB, Math.min(MAX_UPLOAD_MB, parsed));
        return (int) (clamped * MIB);
    }

    private static long parsePositiveLong(String raw) {
        if (raw == null) {
            return -1L;
        }
        String s = raw.trim();
        if (s.isEmpty() || s.length() > 12) {
            return -1L;
        }
        long acc = 0L;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return -1L;
            }
            acc = acc * 10L + (c - '0');
        }
        return acc > 0L ? acc : -1L;
    }

    /** Returns {@code true} when {@code d} and {@code vertBytes} satisfy all upsert invariants. */
    public static boolean isValidUpsert(RegionDesc d, int vertBytes) {
        if (d == null) {
            return false;
        }
        if (d.pass < PASS_OPAQUE || d.pass > PASS_TRANSLUCENT) {
            return false;
        }
        if (d.format < FMT_QUAD_V16 || d.format > FMT_TRI_V16) {
            return false;
        }
        if (d.lodLevel < 0 || d.lodLevel > 255) {
            return false;
        }
        if ((d.flags & ~FLAG_VALID_MASK) != 0) {
            return false;
        }
        if (!Double.isFinite(d.originX) || !Double.isFinite(d.originY) || !Double.isFinite(d.originZ)) {
            return false;
        }
        if (!Float.isFinite(d.scaleXz) || d.scaleXz <= 0.0f || !Float.isFinite(d.scaleY) || d.scaleY <= 0.0f) {
            return false;
        }
        if (!Float.isFinite(d.minX) || !Float.isFinite(d.maxX) || d.minX > d.maxX
            || !Float.isFinite(d.minY) || !Float.isFinite(d.maxY) || d.minY > d.maxY
            || !Float.isFinite(d.minZ) || !Float.isFinite(d.maxZ) || d.minZ > d.maxZ) {
            return false;
        }
        if (!Float.isFinite(d.minDist) || d.minDist < 0.0f || !Float.isFinite(d.maxDist) || d.maxDist < 0.0f) {
            return false;
        }
        if (d.maxDist > 0.0f && d.minDist > d.maxDist) {
            return false;
        }
        if (vertBytes <= 0 || vertBytes > MAX_UPSERT_BYTES) {
            return false;
        }
        int stride = d.format == FMT_QUAD_V16 ? QUAD_BYTES : TRI_BYTES;
        return (vertBytes % stride) == 0;
    }

    /** Returns {@code true} when {@code buf[off .. off + len)} starts with a valid {@code MLD1} header. */
    public static boolean hasValidMld1Header(byte[] buf, int off, int len) {
        return buf != null && off >= 0 && len >= MLD1_HEADER_BYTES
            && off <= buf.length - len && getIntLE(buf, off) == MLD1_MAGIC;
    }

    /** Encodes an 80-byte {@code LodRegionDesc} into {@code dst[off .. off + 80)}. */
    public static boolean encodeDesc(byte[] dst, int off, RegionDesc d) {
        if (dst == null || d == null || off < 0 || off > dst.length - DESC_BYTES) {
            return false;
        }
        putLongLE(dst, off, d.id);
        putIntLE(dst, off + 8, d.dim);
        dst[off + 12] = (byte) d.pass;
        dst[off + 13] = (byte) d.format;
        dst[off + 14] = (byte) d.lodLevel;
        dst[off + 15] = (byte) d.flags;
        putLongLE(dst, off + 16, Double.doubleToRawLongBits(d.originX));
        putLongLE(dst, off + 24, Double.doubleToRawLongBits(d.originY));
        putLongLE(dst, off + 32, Double.doubleToRawLongBits(d.originZ));
        putIntLE(dst, off + 40, Float.floatToRawIntBits(d.scaleXz));
        putIntLE(dst, off + 44, Float.floatToRawIntBits(d.scaleY));
        putIntLE(dst, off + 48, Float.floatToRawIntBits(d.minX));
        putIntLE(dst, off + 52, Float.floatToRawIntBits(d.minY));
        putIntLE(dst, off + 56, Float.floatToRawIntBits(d.minZ));
        putIntLE(dst, off + 60, Float.floatToRawIntBits(d.maxX));
        putIntLE(dst, off + 64, Float.floatToRawIntBits(d.maxY));
        putIntLE(dst, off + 68, Float.floatToRawIntBits(d.maxZ));
        putIntLE(dst, off + 72, Float.floatToRawIntBits(d.minDist));
        putIntLE(dst, off + 76, Float.floatToRawIntBits(d.maxDist));
        return true;
    }

    /** Decodes an 80-byte {@code LodRegionDesc} from {@code src[off .. off + 80)}. */
    public static RegionDesc decodeDesc(byte[] src, int off) {
        if (src == null || off < 0 || off > src.length - DESC_BYTES) {
            return null;
        }
        return new RegionDesc(
            getLongLE(src, off),
            getIntLE(src, off + 8),
            src[off + 12] & 0xFF,
            src[off + 13] & 0xFF,
            src[off + 14] & 0xFF,
            src[off + 15] & 0xFF,
            Double.longBitsToDouble(getLongLE(src, off + 16)),
            Double.longBitsToDouble(getLongLE(src, off + 24)),
            Double.longBitsToDouble(getLongLE(src, off + 32)),
            Float.intBitsToFloat(getIntLE(src, off + 40)),
            Float.intBitsToFloat(getIntLE(src, off + 44)),
            Float.intBitsToFloat(getIntLE(src, off + 48)),
            Float.intBitsToFloat(getIntLE(src, off + 52)),
            Float.intBitsToFloat(getIntLE(src, off + 56)),
            Float.intBitsToFloat(getIntLE(src, off + 60)),
            Float.intBitsToFloat(getIntLE(src, off + 64)),
            Float.intBitsToFloat(getIntLE(src, off + 68)),
            Float.intBitsToFloat(getIntLE(src, off + 72)),
            Float.intBitsToFloat(getIntLE(src, off + 76))
        );
    }

    /** Encodes a full {@link #OP_UPSERT} record, returning total bytes written or {@code -1}. */
    public static int encodeUpsert(
        byte[] dst, int off, int modSlot, RegionDesc desc, byte[] verts, int vOff, int vLen
    ) {
        if (dst == null || desc == null || verts == null || off < 0 || vOff < 0 || vLen < 0
            || vOff > verts.length - vLen || vLen > MAX_UPSERT_BYTES) {
            return -1;
        }
        int total = UPSERT_HEADER_BYTES + vLen;
        if (off > dst.length - total) {
            return -1;
        }
        putIntLE(dst, off, MLD1_MAGIC);
        putIntLE(dst, off + 4, OP_UPSERT);
        putIntLE(dst, off + 8, modSlot);
        putIntLE(dst, off + 12, vLen);
        encodeDesc(dst, off + MLD1_HEADER_BYTES, desc);
        System.arraycopy(verts, vOff, dst, off + UPSERT_HEADER_BYTES, vLen);
        return total;
    }

    /** Encodes a 24-byte {@link #OP_REMOVE} record, returning {@code 24} or {@code -1}. */
    public static int encodeRemove(byte[] dst, int off, int modSlot, long id) {
        if (dst == null || off < 0 || off > dst.length - REMOVE_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MLD1_MAGIC);
        putIntLE(dst, off + 4, OP_REMOVE);
        putIntLE(dst, off + 8, modSlot);
        putIntLE(dst, off + 12, 0);
        putLongLE(dst, off + 16, id);
        return REMOVE_BYTES;
    }

    /** Encodes a 32-byte {@link #OP_SET_VISIBLE} record, returning {@code 32} or {@code -1}. */
    public static int encodeSetVisible(byte[] dst, int off, int modSlot, long id, boolean visible, float fade) {
        if (dst == null || off < 0 || off > dst.length - SET_VISIBLE_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MLD1_MAGIC);
        putIntLE(dst, off + 4, OP_SET_VISIBLE);
        putIntLE(dst, off + 8, modSlot);
        putIntLE(dst, off + 12, visible ? 1 : 0);
        putLongLE(dst, off + 16, id);
        putIntLE(dst, off + 24, Float.floatToRawIntBits(fade));
        putIntLE(dst, off + 28, 0);
        return SET_VISIBLE_BYTES;
    }

    /** Encodes a 16-byte {@link #OP_CLEAR_MOD} record, returning {@code 16} or {@code -1}. */
    public static int encodeClearMod(byte[] dst, int off, int modSlot) {
        if (dst == null || off < 0 || off > dst.length - CLEAR_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MLD1_MAGIC);
        putIntLE(dst, off + 4, OP_CLEAR_MOD);
        putIntLE(dst, off + 8, modSlot);
        putIntLE(dst, off + 12, 0);
        return CLEAR_BYTES;
    }

    /** Encodes a 16-byte {@link #OP_CLEAR_ALL} record, returning {@code 16} or {@code -1}. */
    public static int encodeClearAll(byte[] dst, int off) {
        if (dst == null || off < 0 || off > dst.length - CLEAR_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MLD1_MAGIC);
        putIntLE(dst, off + 4, OP_CLEAR_ALL);
        putIntLE(dst, off + 8, ALL_SLOTS);
        putIntLE(dst, off + 12, 0);
        return CLEAR_BYTES;
    }

    /** Encodes a 100-byte {@link #MGM1_OP_MEM_INFO} record, returning {@code 100} or {@code -1}. */
    public static int encodeMemInfo(
        byte[] dst,
        int off,
        int worldEpoch,
        long deviceBudgetBytes,
        long deviceUsedBytes,
        long lodBudgetBytes,
        long lodUsedBytes,
        long modUsedBytes,
        long marrowUsedBytes,
        long uploadPendingBytes,
        int uploadBudgetPerFrame,
        int lodRegionsLive,
        int lodRegionsDrawn,
        long lodTrisDrawn,
        int flags
    ) {
        if (dst == null || off < 0 || off > dst.length - MGM1_MEM_INFO_BYTES) {
            return -1;
        }
        putIntLE(dst, off, MGM1_MAGIC);
        putIntLE(dst, off + 4, MGM1_OP_MEM_INFO);
        putIntLE(dst, off + 8, worldEpoch);
        putIntLE(dst, off + 12, 0);
        int p = off + 16;
        putLongLE(dst, p, deviceBudgetBytes);
        putLongLE(dst, p + 8, deviceUsedBytes);
        putLongLE(dst, p + 16, lodBudgetBytes);
        putLongLE(dst, p + 24, lodUsedBytes);
        putLongLE(dst, p + 32, modUsedBytes);
        putLongLE(dst, p + 40, marrowUsedBytes);
        putLongLE(dst, p + 48, uploadPendingBytes);
        putIntLE(dst, p + 56, uploadBudgetPerFrame);
        putIntLE(dst, p + 60, lodRegionsLive);
        putIntLE(dst, p + 64, lodRegionsDrawn);
        putLongLE(dst, p + 68, lodTrisDrawn);
        putIntLE(dst, p + 76, flags);
        putIntLE(dst, p + 80, 0);
        return MGM1_MEM_INFO_BYTES;
    }

    /** Decodes a 100-byte {@link #MGM1_OP_MEM_INFO} record, or returns {@code null} if invalid. */
    public static MemInfo decodeMemInfo(byte[] src, int off, int len) {
        if (src == null || off < 0 || len != MGM1_MEM_INFO_BYTES || off > src.length - len) {
            return null;
        }
        if (getIntLE(src, off) != MGM1_MAGIC || getIntLE(src, off + 4) != MGM1_OP_MEM_INFO) {
            return null;
        }
        int epoch = getIntLE(src, off + 8);
        int p = off + 16;
        return new MemInfo(
            epoch,
            getLongLE(src, p),
            getLongLE(src, p + 8),
            getLongLE(src, p + 16),
            getLongLE(src, p + 24),
            getLongLE(src, p + 32),
            getLongLE(src, p + 40),
            getLongLE(src, p + 48),
            getIntLE(src, p + 56),
            getIntLE(src, p + 60),
            getIntLE(src, p + 64),
            getLongLE(src, p + 68),
            getIntLE(src, p + 76),
            getIntLE(src, p + 80)
        );
    }

    public static int getIntLE(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    public static long getLongLE(byte[] b, int off) {
        return (getIntLE(b, off) & 0xFFFF_FFFFL) | ((long) getIntLE(b, off + 4) << 32);
    }

    public static void putIntLE(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    public static void putLongLE(byte[] b, int off, long v) {
        putIntLE(b, off, (int) v);
        putIntLE(b, off + 4, (int) (v >>> 32));
    }
}