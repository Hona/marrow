package com.marrow.hostcore;

import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Pure {@code java.base} wire codec and bounded, chunk-indexed sign sync tracker for the off-heap
 * {@code MWM1} (world metadata and sign text mirror, host-to-native) {@link DualSpscRing} sideband
 * channel ({@link HostCoreRuntime#CFG_WORLD_META_RING}).
 *
 * <p>All multi-byte fields are little-endian. Using a sideband ring preserves
 * {@link HostAbi#ABI_SCHEMA_HASH} and avoids per-call JVM crossings on {@code WorldRead.world_info}
 * and {@code WorldRead.sign_text}.
 */
public final class WorldMetaCodec {
    /** Little-endian magic {@code "MWM1"} ({@code 0x314D574D}). */
    public static final int MWM1_MAGIC = 0x314D_574D;
    /** Common {@code MWM1} header size ({@code magic: u32, op: u32}). */
    public static final int MWM1_HEADER_BYTES = 8;

    /** {@code MWM1} opcode: clear all mirrored {@code WorldInfo} entries, signs, block acks, world identity, and dimension names ({@code 8 B}). */
    public static final int OP_CLEAR_ALL = 0;
    /** {@code MWM1} opcode: insert or replace one dimension's {@code WorldInfo} ({@code 48 B}). */
    public static final int OP_WORLD_INFO_SET = 1;
    /** {@code MWM1} opcode: remove one dimension's {@code WorldInfo} ({@code 12 B}). */
    public static final int OP_WORLD_INFO_REMOVE = 2;
    /** {@code MWM1} opcode: insert or replace one sign's 8 UTF-8 lines ({@code 40 + sum(lens) B}). */
    public static final int OP_SIGN_SET = 3;
    /** {@code MWM1} opcode: remove one sign at {@code (dim, x, y, z)} ({@code 24 B}). */
    public static final int OP_SIGN_REMOVE = 4;
    /** {@code MWM1} opcode: remove all mirrored signs in chunk {@code (dim, cx, cz)} ({@code 20 B}). */
    public static final int OP_SIGN_CLEAR_CHUNK = 5;
    /** {@code MWM1} opcode: remove all mirrored signs while keeping {@code WorldInfo} ({@code 8 B}). */
    public static final int OP_SIGN_CLEAR_ALL = 6;
    /** {@code MWM1} opcode: replace the client's {@code (sent, confirmed)} block-action ack pair ({@code 16 B}). */
    public static final int OP_BLOCK_ACKS_SET = 7;
    /** {@code MWM1} opcode: replace the active 56-byte {@code WorldIdentity} snapshot ({@code 64 B}). */
    public static final int OP_WORLD_IDENTITY_SET = 8;
    /** {@code MWM1} opcode: insert or replace one dimension's canonical UTF-8 name ({@code 16 + len B}). */
    public static final int OP_DIM_NAME_SET = 9;
    /** {@code MWM1} opcode: clear all mirrored dimension names while keeping other metadata ({@code 8 B}). */
    public static final int OP_DIM_NAME_CLEAR = 10;
    /** {@code MWM1} opcode: insert or replace a batch of {@code GameRule} entries for one dimension ({@code 16 + count * 16 B}). */
    public static final int OP_GAME_RULES_SET = 11;
    /** {@code MWM1} opcode: remove all mirrored {@code GameRule} entries for one dimension ({@code 12 B}). */
    public static final int OP_GAME_RULES_REMOVE = 12;
    /** {@code MWM1} opcode: insert or replace one dimension's world border and spawn-protection bounds ({@code 72 B}). */
    public static final int OP_DIM_BOUNDS_SET = 13;
    /** {@code MWM1} opcode: set ({@code rev >= 1}) or remove ({@code rev == 0}) a player's Ender Chest revision ({@code 24 B}). */
    public static final int OP_ENDER_CHEST_REV = 14;

    /** Fixed header byte size of {@link #OP_GAME_RULES_SET}. */
    public static final int GAME_RULES_SET_HEADER_BYTES = 16;
    /** Byte stride of one {@code GameRule} entry inside {@link #OP_GAME_RULES_SET}. */
    public static final int GAME_RULE_ENTRY_BYTES = 16;
    /** Maximum {@code GameRule} entries per {@link #OP_GAME_RULES_SET} record. */
    public static final int GAME_RULES_MAX_BATCH = 250;
    /** {@link #OP_GAME_RULES_SET} flag bit 0: replace existing entries for {@code dim}. */
    public static final int GAME_RULES_FLAG_REPLACE = 1;
    /** {@code GameRule} entry kind: boolean. */
    public static final int GAME_RULE_KIND_BOOL = 1;
    /** {@code GameRule} entry kind: signed 32-bit integer. */
    public static final int GAME_RULE_KIND_INT = 2;
    /** Exact byte size of {@link #OP_GAME_RULES_REMOVE}. */
    public static final int GAME_RULES_REMOVE_BYTES = 12;
    /** Exact byte size of {@link #OP_DIM_BOUNDS_SET}. */
    public static final int DIM_BOUNDS_SET_BYTES = 72;
    /** {@link #OP_DIM_BOUNDS_SET} flag bit 0: dedicated-server spawn protection is active. */
    public static final int DIM_BOUNDS_FLAG_SPAWN_PROT_ACTIVE = 1;
    /** Exact byte size of {@link #OP_ENDER_CHEST_REV}. */
    public static final int ENDER_CHEST_REV_BYTES = 24;
    /** {@code MWM1} opcode: replace the local client's active block-mining progress ({@code 28 B}). */
    public static final int OP_BREAK_PROGRESS_SET = 15;
    /** Exact byte size of one {@link #OP_BREAK_PROGRESS_SET} record ({@code 8 + 4 + 12 + 4}). */
    public static final int BREAK_PROGRESS_SET_BYTES = 28;

    /** Fixed wire size of one {@code WorldInfo} payload ({@code 36 B}). */
    public static final int WORLD_INFO_WIRE_BYTES = 36;
    /** Exact byte size of one {@link #OP_WORLD_INFO_SET} record ({@code 8 + 4 + 36}). */
    public static final int WORLD_INFO_SET_BYTES = 48;
    /** Exact byte size of one {@link #OP_WORLD_INFO_REMOVE} record ({@code 8 + 4}). */
    public static final int WORLD_INFO_REMOVE_BYTES = 12;
    /** Fixed header byte size of one {@link #OP_SIGN_SET} record ({@code 8 + 16 + 8 * 2}). */
    public static final int SIGN_SET_HEADER_BYTES = 40;
    /** Exact byte size of one {@link #OP_SIGN_REMOVE} record ({@code 8 + 16}). */
    public static final int SIGN_REMOVE_BYTES = 24;
    /** Exact byte size of one {@link #OP_SIGN_CLEAR_CHUNK} record ({@code 8 + 12}). */
    public static final int SIGN_CLEAR_CHUNK_BYTES = 20;
    /** Exact byte size of one {@link #OP_BLOCK_ACKS_SET} record ({@code 8 + 4 + 4}). */
    public static final int BLOCK_ACKS_SET_BYTES = 16;
    /** Fixed wire size of one {@code WorldIdentity} payload ({@code 56 B}). */
    public static final int WORLD_IDENTITY_WIRE_BYTES = 56;
    /** Exact byte size of one {@link #OP_WORLD_IDENTITY_SET} record ({@code 8 + 56}). */
    public static final int WORLD_IDENTITY_SET_BYTES = MWM1_HEADER_BYTES + WORLD_IDENTITY_WIRE_BYTES;
    /** Fixed header byte size of one {@link #OP_DIM_NAME_SET} record ({@code 8 + dim:i32 + len:u32}). */
    public static final int DIM_NAME_SET_HEADER_BYTES = 16;
    /** Maximum UTF-8 byte length of a canonical dimension name in {@link #OP_DIM_NAME_SET}. */
    public static final int DIM_NAME_MAX_BYTES = 512;

    /** {@code WorldInfo.difficulty}: Peaceful ({@code 0}). */
    public static final int DIFFICULTY_PEACEFUL = 0;
    /** {@code WorldInfo.difficulty}: Easy ({@code 1}). */
    public static final int DIFFICULTY_EASY = 1;
    /** {@code WorldInfo.difficulty}: Normal ({@code 2}). */
    public static final int DIFFICULTY_NORMAL = 2;
    /** {@code WorldInfo.difficulty}: Hard ({@code 3}). */
    public static final int DIFFICULTY_HARD = 3;
    /** Total number of valid {@code DIFFICULTY_*} values ({@code 0..3}). */
    public static final int DIFFICULTY_COUNT = 4;

    /** Number of lines per sign face. */
    public static final int SIGN_LINES = 4;
    /** Total number of lines per sign (4 front + 4 back). */
    public static final int SIGN_TOTAL_LINES = 8;
    /** Maximum plain UTF-8 bytes retained per sign line (clamped on a UTF-8 boundary). */
    public static final int SIGN_LINE_MAX_BYTES = 512;
    /** Maximum number of signs retained simultaneously in the sign mirror. */
    public static final int SIGN_MIRROR_MAX_SIGNS = 16_384;
    /** Maximum total UTF-8 text bytes retained across all mirrored signs ({@code 4 MiB}). */
    public static final int SIGN_MIRROR_MAX_BYTES = 4 * 1024 * 1024;
    /** Maximum byte size of any {@code MWM1} record ({@code 40 + 8 * 512 = 4136 B}). */
    public static final int MAX_RECORD_BYTES = SIGN_SET_HEADER_BYTES + SIGN_TOTAL_LINES * SIGN_LINE_MAX_BYTES;
    /** Maximum distinct dimensions retained in the native {@code WorldInfo} table. */
    public static final int WORLD_INFO_MAX_DIMS = 256;
    /** Ring headroom reserved so sign bursts cannot starve {@code WorldInfo} updates ({@code 16 KiB}). */
    public static final long SIGN_RING_RESERVE_BYTES = 16L * 1024L;

    private static final byte[] EMPTY_BYTES = new byte[0];

    private WorldMetaCodec() {}

    /** Sanitizes a weather level into {@code [0.0f, 1.0f]}, mapping non-finite values to {@code 0.0f}. */
    public static float clampWeather(float v) {
        if (!Float.isFinite(v) || v <= 0.0f) {
            return 0.0f;
        }
        return v >= 1.0f ? 1.0f : v;
    }

    /** Clamps a Minecraft {@code Difficulty.getId()} into {@code 0..3}. */
    public static int clampDifficulty(int id) {
        if (id <= DIFFICULTY_PEACEFUL) {
            return DIFFICULTY_PEACEFUL;
        }
        return Math.min(id, DIFFICULTY_HARD);
    }

    /** Encodes an 8-byte {@link #OP_CLEAR_ALL} record into {@code dst} at {@code off}. */
    public static int encodeClearAll(byte[] dst, int off) {
        return encodeHeaderOnly(dst, off, OP_CLEAR_ALL);
    }

    /** Encodes an 8-byte {@link #OP_SIGN_CLEAR_ALL} record into {@code dst} at {@code off}. */
    public static int encodeSignClearAll(byte[] dst, int off) {
        return encodeHeaderOnly(dst, off, OP_SIGN_CLEAR_ALL);
    }

    private static int encodeHeaderOnly(byte[] dst, int off, int op) {
        if (dst == null || off < 0 || dst.length - off < MWM1_HEADER_BYTES) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, op);
        return MWM1_HEADER_BYTES;
    }

    /**
     * Encodes a 48-byte {@link #OP_WORLD_INFO_SET} record into {@code dst} at {@code off}.
     * Non-finite {@code rain}/{@code thunder} become {@code 0.0f}; values are clamped to
     * {@code [0.0f, 1.0f]}; {@code difficulty} is clamped to {@code 0..3}; negative {@code height}
     * is rejected ({@code 0}).
     */
    public static int encodeWorldInfoSet(
        byte[] dst,
        int off,
        int dim,
        long gameTime,
        long dayTime,
        float rain,
        float thunder,
        int difficulty,
        boolean hardcore,
        int minY,
        int height
    ) {
        if (dst == null || off < 0 || height < 0 || dst.length - off < WORLD_INFO_SET_BYTES) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_WORLD_INFO_SET);
        putLe32(dst, off + 8, dim);
        putLe64(dst, off + 12, gameTime);
        putLe64(dst, off + 20, dayTime);
        putLe32(dst, off + 28, Float.floatToRawIntBits(clampWeather(rain)));
        putLe32(dst, off + 32, Float.floatToRawIntBits(clampWeather(thunder)));
        putLe32(dst, off + 36, minY);
        putLe32(dst, off + 40, height);
        dst[off + 44] = (byte) clampDifficulty(difficulty);
        dst[off + 45] = (byte) (hardcore ? 1 : 0);
        dst[off + 46] = 0;
        dst[off + 47] = 0;
        return WORLD_INFO_SET_BYTES;
    }

    /** Encodes a 12-byte {@link #OP_WORLD_INFO_REMOVE} record into {@code dst} at {@code off}. */
    public static int encodeWorldInfoRemove(byte[] dst, int off, int dim) {
        if (dst == null || off < 0 || dst.length - off < WORLD_INFO_REMOVE_BYTES) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_WORLD_INFO_REMOVE);
        putLe32(dst, off + 8, dim);
        return WORLD_INFO_REMOVE_BYTES;
    }

    /**
     * Encodes a 16-byte {@link #OP_BLOCK_ACKS_SET} record ({@code sent: u32, confirmed: u32}) into
     * {@code dst} at {@code off}. Negative sequence numbers are clamped to {@code 0} to match
     * vanilla's non-negative block-prediction sequence contract. Returns {@code 0} when {@code dst}
     * is {@code null}, {@code off < 0}, or fewer than {@link #BLOCK_ACKS_SET_BYTES} bytes remain.
     */
    public static int encodeBlockAcksSet(byte[] dst, int off, int sent, int confirmed) {
        if (dst == null || off < 0 || dst.length - off < BLOCK_ACKS_SET_BYTES) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_BLOCK_ACKS_SET);
        putLe32(dst, off + 8, Math.max(0, sent));
        putLe32(dst, off + 12, Math.max(0, confirmed));
        return BLOCK_ACKS_SET_BYTES;
    }

    /**
     * Encodes a 28-byte {@link #OP_BREAK_PROGRESS_SET} record into {@code dst} at {@code off}.
     * Clears active mining progress when {@code !active} or {@code progress} is not finite and positive.
     */
    public static int encodeBreakProgressSet(byte[] dst, int off, boolean active, int x, int y, int z, float progress) {
        if (dst == null || off < 0 || dst.length - off < BREAK_PROGRESS_SET_BYTES) {
            return 0;
        }
        boolean on = active && Float.isFinite(progress) && progress > 0.0f;
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_BREAK_PROGRESS_SET);
        putLe32(dst, off + 8, on ? 1 : 0);
        putLe32(dst, off + 12, on ? x : 0);
        putLe32(dst, off + 16, on ? y : 0);
        putLe32(dst, off + 20, on ? z : 0);
        putLe32(dst, off + 24, on ? Float.floatToRawIntBits(Math.clamp(progress, 0.0f, 1.0f)) : 0);
        return BREAK_PROGRESS_SET_BYTES;
    }

    /**
     * Returns {@code true} when {@code name} is a non-empty UTF-8 string of at most
     * {@link #DIM_NAME_MAX_BYTES} bytes containing no ASCII or C1 control characters.
     */
    public static boolean isValidDimName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < 0x20 || (c >= 0x7F && c <= 0x9F)) {
                return false;
            }
        }
        byte[] raw = name.getBytes(StandardCharsets.UTF_8);
        return raw.length > 0 && raw.length <= DIM_NAME_MAX_BYTES;
    }

    /**
     * Encodes a 64-byte {@link #OP_WORLD_IDENTITY_SET} record ({@code 8 B} header plus {@code 56 B}
     * {@code WorldIdentity}) into {@code dst} at {@code off}. Returns {@code 0} when arguments are
     * out of bounds or {@code source}/{@code confidence}/{@code flags} are outside defined ranges.
     */
    public static int encodeWorldIdentitySet(
        byte[] dst,
        int off,
        byte[] worldId,
        long dimKeyHash,
        long dimTypeHash,
        long worldEpoch,
        long dimEpoch,
        int dim,
        int source,
        int confidence,
        int flags
    ) {
        if (dst == null || off < 0 || dst.length - off < WORLD_IDENTITY_SET_BYTES) {
            return 0;
        }
        if (worldId == null || worldId.length != WorldIdentity.WORLD_ID_BYTES) {
            return 0;
        }
        if (source < 0 || source >= WorldIdentity.SOURCE_COUNT
            || confidence < 0 || confidence >= WorldIdentity.CONFIDENCE_COUNT
            || (flags & ~WorldIdentity.FLAG_MASK) != 0) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_WORLD_IDENTITY_SET);
        System.arraycopy(worldId, 0, dst, off + 8, WorldIdentity.WORLD_ID_BYTES);
        putLe64(dst, off + 24, dimKeyHash);
        putLe64(dst, off + 32, dimTypeHash);
        putLe64(dst, off + 40, worldEpoch);
        putLe64(dst, off + 48, dimEpoch);
        putLe32(dst, off + 56, dim);
        dst[off + 60] = (byte) source;
        dst[off + 61] = (byte) confidence;
        putLe16(dst, off + 62, flags);
        return WORLD_IDENTITY_SET_BYTES;
    }

    /**
     * Encodes an {@link #OP_DIM_NAME_SET} record ({@code 16 + utf8Len} bytes) into {@code dst} at
     * {@code off}. Returns {@code 0} when {@code name} is invalid or {@code dst} is too small.
     */
    public static int encodeDimNameSet(byte[] dst, int off, int dim, String name) {
        if (dst == null || off < 0 || !isValidDimName(name)) {
            return 0;
        }
        byte[] raw = name.getBytes(StandardCharsets.UTF_8);
        int total = DIM_NAME_SET_HEADER_BYTES + raw.length;
        if (dst.length - off < total) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_DIM_NAME_SET);
        putLe32(dst, off + 8, dim);
        putLe32(dst, off + 12, raw.length);
        System.arraycopy(raw, 0, dst, off + DIM_NAME_SET_HEADER_BYTES, raw.length);
        return total;
    }

    /** Encodes an 8-byte {@link #OP_DIM_NAME_CLEAR} record into {@code dst} at {@code off}. */
    public static int encodeDimNameClear(byte[] dst, int off) {
        return encodeHeaderOnly(dst, off, OP_DIM_NAME_CLEAR);
    }

    /** Encodes the 16-byte header of an {@link #OP_GAME_RULES_SET} record. */
    public static int encodeGameRulesHeader(byte[] dst, int off, int dim, int count, int flags) {
        if (dst == null || off < 0 || count < 0 || count > GAME_RULES_MAX_BATCH
            || dst.length - off < GAME_RULES_SET_HEADER_BYTES + count * GAME_RULE_ENTRY_BYTES) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_GAME_RULES_SET);
        putLe32(dst, off + 8, dim);
        putLe16(dst, off + 12, count);
        putLe16(dst, off + 14, flags & GAME_RULES_FLAG_REPLACE);
        return GAME_RULES_SET_HEADER_BYTES;
    }

    /** Encodes one 16-byte {@code GameRule} entry inside {@link #OP_GAME_RULES_SET}. */
    public static int encodeGameRuleEntry(byte[] dst, int off, long ruleHash, int value, int kind) {
        if (dst == null || off < 0 || dst.length - off < GAME_RULE_ENTRY_BYTES
            || (kind != GAME_RULE_KIND_BOOL && kind != GAME_RULE_KIND_INT)) {
            return 0;
        }
        putLe64(dst, off, ruleHash);
        putLe32(dst, off + 8, kind == GAME_RULE_KIND_BOOL ? (value != 0 ? 1 : 0) : value);
        dst[off + 12] = (byte) kind;
        dst[off + 13] = 0;
        putLe16(dst, off + 14, 0);
        return GAME_RULE_ENTRY_BYTES;
    }

    /** Encodes a 12-byte {@link #OP_GAME_RULES_REMOVE} record. */
    public static int encodeGameRulesRemove(byte[] dst, int off, int dim) {
        if (dst == null || off < 0 || dst.length - off < GAME_RULES_REMOVE_BYTES) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_GAME_RULES_REMOVE);
        putLe32(dst, off + 8, dim);
        return GAME_RULES_REMOVE_BYTES;
    }

    /** Encodes a 72-byte {@link #OP_DIM_BOUNDS_SET} record. */
    public static int encodeDimBoundsSet(
        byte[] dst,
        int off,
        int dim,
        int flags,
        double minX,
        double minZ,
        double maxX,
        double maxZ,
        int minY,
        int height,
        int spawnX,
        int spawnZ,
        int spawnRadius
    ) {
        if (dst == null || off < 0 || dst.length - off < DIM_BOUNDS_SET_BYTES
            || !Double.isFinite(minX) || !Double.isFinite(minZ)
            || !Double.isFinite(maxX) || !Double.isFinite(maxZ)
            || height < 0 || spawnRadius < 0) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_DIM_BOUNDS_SET);
        putLe32(dst, off + 8, dim);
        putLe32(dst, off + 12, flags & DIM_BOUNDS_FLAG_SPAWN_PROT_ACTIVE);
        putLe64(dst, off + 16, Double.doubleToRawLongBits(minX));
        putLe64(dst, off + 24, Double.doubleToRawLongBits(minZ));
        putLe64(dst, off + 32, Double.doubleToRawLongBits(maxX));
        putLe64(dst, off + 40, Double.doubleToRawLongBits(maxZ));
        putLe32(dst, off + 48, minY);
        putLe32(dst, off + 52, height);
        putLe32(dst, off + 56, spawnX);
        putLe32(dst, off + 60, spawnZ);
        putLe32(dst, off + 64, spawnRadius);
        putLe32(dst, off + 68, 0);
        return DIM_BOUNDS_SET_BYTES;
    }

    /** Encodes a 24-byte {@link #OP_ENDER_CHEST_REV} record ({@code rev == 0} removes). */
    public static int encodeEnderChestRev(byte[] dst, int off, long entityId, long rev) {
        if (dst == null || off < 0 || dst.length - off < ENDER_CHEST_REV_BYTES || entityId == 0L) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_ENDER_CHEST_REV);
        putLe64(dst, off + 8, entityId);
        putLe64(dst, off + 16, rev);
        return ENDER_CHEST_REV_BYTES;
    }

    /**
     * Encodes one {@link #OP_SIGN_SET} record (8 lines: {@code 0..3} front, {@code 4..7} back)
     * into {@code dst} at {@code off}, clamping each line to {@link #SIGN_LINE_MAX_BYTES} on a
     * UTF-8 boundary. Returns total bytes written ({@code 40 + textBytes}), or {@code 0} if
     * {@code dst} is too small.
     */
    public static int encodeSignSet(
        byte[] dst,
        int off,
        int dim,
        int x,
        int y,
        int z,
        String[] lines8
    ) {
        if (dst == null || off < 0 || dst.length - off < SIGN_SET_HEADER_BYTES) {
            return 0;
        }
        int pos = off + SIGN_SET_HEADER_BYTES;
        for (int i = 0; i < SIGN_TOTAL_LINES; i++) {
            String s = (lines8 != null && i < lines8.length) ? lines8[i] : null;
            byte[] raw = EMPTY_BYTES;
            int len = 0;
            if (s != null && !s.isEmpty()) {
                if (Character.isHighSurrogate(s.charAt(s.length() - 1))) {
                    s = s.substring(0, s.length() - 1);
                }
                if (!s.isEmpty()) {
                    raw = s.getBytes(StandardCharsets.UTF_8);
                    len = HudBridgeCodec.utf8TruncateLen(raw, SIGN_LINE_MAX_BYTES);
                }
            }
            if (dst.length - pos < len) {
                return 0;
            }
            putLe16(dst, off + 24 + i * 2, len);
            if (len > 0) {
                System.arraycopy(raw, 0, dst, pos, len);
                pos += len;
            }
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_SIGN_SET);
        putLe32(dst, off + 8, dim);
        putLe32(dst, off + 12, x);
        putLe32(dst, off + 16, y);
        putLe32(dst, off + 20, z);
        return pos - off;
    }

    /** Encodes a 24-byte {@link #OP_SIGN_REMOVE} record into {@code dst} at {@code off}. */
    public static int encodeSignRemove(byte[] dst, int off, int dim, int x, int y, int z) {
        if (dst == null || off < 0 || dst.length - off < SIGN_REMOVE_BYTES) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_SIGN_REMOVE);
        putLe32(dst, off + 8, dim);
        putLe32(dst, off + 12, x);
        putLe32(dst, off + 16, y);
        putLe32(dst, off + 20, z);
        return SIGN_REMOVE_BYTES;
    }

    /** Encodes a 20-byte {@link #OP_SIGN_CLEAR_CHUNK} record into {@code dst} at {@code off}. */
    public static int encodeSignClearChunk(byte[] dst, int off, int dim, int cx, int cz) {
        if (dst == null || off < 0 || dst.length - off < SIGN_CLEAR_CHUNK_BYTES) {
            return 0;
        }
        putLe32(dst, off, MWM1_MAGIC);
        putLe32(dst, off + 4, OP_SIGN_CLEAR_CHUNK);
        putLe32(dst, off + 8, dim);
        putLe32(dst, off + 12, cx);
        putLe32(dst, off + 16, cz);
        return SIGN_CLEAR_CHUNK_BYTES;
    }

    private static void putLe16(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
    }

    private static void putLe32(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
        dst[off + 2] = (byte) (v >>> 16);
        dst[off + 3] = (byte) (v >>> 24);
    }

    private static void putLe64(byte[] dst, int off, long v) {
        putLe32(dst, off, (int) v);
        putLe32(dst, off + 4, (int) (v >>> 32));
    }

    /**
     * Thread-safe, bounded, chunk-indexed dirty and removal tracker for live sign mirroring without
     * per-tick world scanning.
     *
     * <p>Tracks loaded chunk coordinates so enabling a {@code .WorldRead} mod triggers a single
     * scan of already-loaded chunks. Enforces {@link #SIGN_MIRROR_MAX_SIGNS} and
     * {@link #SIGN_MIRROR_MAX_BYTES} against hostile servers, and evicts unloaded chunks in
     * O(signs in chunk) via {@link #OP_SIGN_CLEAR_CHUNK}.
     */
    public static final class SignSyncTracker {
        /** Maximum queued dirty sign positions before setting the overflow rescan flag. */
        public static final int MAX_DIRTY = 16_384;
        /** Maximum tracked loaded chunk coordinates. */
        public static final int MAX_LOADED_CHUNKS = 65_536;

        /** Result of {@link #updateActive(boolean)}. */
        public enum ActiveTransition {
            /** No scan or clear needed. */
            NONE,
            /** Caller should perform a one-time scan of currently loaded chunks. */
            SCAN,
            /** Capability turned off (or stale state was cleared); caller should clear native mirror. */
            DEACTIVATED
        }

        /** Dimension-scoped block coordinate key (full 32-bit coordinates). */
        public record BlockKey(int dim, int x, int y, int z) {}

        /** Dimension-scoped chunk coordinate key. */
        public record ChunkKey(int dim, int cx, int cz) {}

        private final HashSet<ChunkKey> loadedChunks = new HashSet<>();
        private final LinkedHashSet<BlockKey> dirty = new LinkedHashSet<>();
        private final HashMap<ChunkKey, HashSet<BlockKey>> dirtyByChunk = new HashMap<>();
        private final LinkedHashSet<ChunkKey> pendingChunkClears = new LinkedHashSet<>();
        private final LinkedHashSet<BlockKey> pendingRemovals = new LinkedHashSet<>();
        private final HashMap<BlockKey, Integer> publishedBytes = new HashMap<>();
        private final HashMap<BlockKey, Long> publishedHashes = new HashMap<>();
        private final HashMap<ChunkKey, HashSet<BlockKey>> publishedByChunk = new HashMap<>();
        private long publishedTotalBytes;
        private boolean wasActive;
        private boolean needsFullScan;
        private boolean overflowed;
        private volatile boolean hasPending;
        private volatile boolean hasPublished;

        private static ChunkKey chunkOf(BlockKey bk) {
            return new ChunkKey(bk.dim(), bk.x() >> 4, bk.z() >> 4);
        }

        private void updateFlagsLocked() {
            this.hasPending = !dirty.isEmpty() || !pendingRemovals.isEmpty() || !pendingChunkClears.isEmpty();
            this.hasPublished = !publishedBytes.isEmpty();
        }

        private void removeDirtyLocked(BlockKey bk) {
            if (!dirty.remove(bk)) {
                return;
            }
            ChunkKey ck = chunkOf(bk);
            HashSet<BlockKey> set = dirtyByChunk.get(ck);
            if (set != null) {
                set.remove(bk);
                if (set.isEmpty()) {
                    dirtyByChunk.remove(ck);
                }
            }
        }

        private void clearChunkLocked(ChunkKey ck) {
            HashSet<BlockKey> dirtyInChunk = dirtyByChunk.remove(ck);
            if (dirtyInChunk != null) {
                for (BlockKey bk : dirtyInChunk) {
                    dirty.remove(bk);
                }
            }
            HashSet<BlockKey> pubInChunk = publishedByChunk.remove(ck);
            if (pubInChunk != null && !pubInChunk.isEmpty()) {
                for (BlockKey bk : pubInChunk) {
                    Integer prev = publishedBytes.remove(bk);
                    if (prev != null) {
                        publishedTotalBytes = Math.max(0L, publishedTotalBytes - prev.intValue());
                    }
                    publishedHashes.remove(bk);
                    pendingRemovals.remove(bk);
                }
                pendingChunkClears.add(ck);
            }
            updateFlagsLocked();
        }

        private void clearTrackedSignsLocked() {
            dirty.clear();
            dirtyByChunk.clear();
            pendingChunkClears.clear();
            pendingRemovals.clear();
            publishedBytes.clear();
            publishedHashes.clear();
            publishedByChunk.clear();
            publishedTotalBytes = 0L;
            updateFlagsLocked();
        }

        /** Lock-free check whether any dirty sign, removal, or chunk clear awaits draining. */
        public boolean hasPending() {
            return hasPending;
        }

        /** Lock-free check whether at least one sign is currently published. */
        public boolean hasPublished() {
            return hasPublished;
        }

        /** Returns {@code true} when the tracker last observed active {@code CAP_WORLD_READ}. */
        public synchronized boolean isActive() {
            return wasActive;
        }

        /** Returns the number of tracked loaded chunks. */
        public synchronized int loadedChunkCount() {
            return loadedChunks.size();
        }

        /** Returns the number of queued dirty sign positions. */
        public synchronized int dirtyCount() {
            return dirty.size();
        }

        /** Returns the number of queued single-sign removals. */
        public synchronized int pendingRemovalCount() {
            return pendingRemovals.size();
        }

        /** Returns the number of queued chunk-clear records. */
        public synchronized int pendingChunkClearCount() {
            return pendingChunkClears.size();
        }

        /** Returns the number of currently published signs. */
        public synchronized int publishedCount() {
            return publishedBytes.size();
        }

        /** Returns the total UTF-8 text bytes across all currently published signs. */
        public synchronized long publishedTotalBytes() {
            return publishedTotalBytes;
        }

        /** Returns {@code true} when {@code (dim, cx, cz)} is tracked as loaded. */
        public synchronized boolean isChunkLoaded(int dim, int cx, int cz) {
            return loadedChunks.contains(new ChunkKey(dim, cx, cz));
        }

        /** Returns {@code true} when a sign at {@code (dim, x, y, z)} is currently published. */
        public synchronized boolean isPublished(int dim, int x, int y, int z) {
            return publishedBytes.containsKey(new BlockKey(dim, x, y, z));
        }

        /** Records a loaded chunk coordinate for one-time rescan when {@code CAP_WORLD_READ} turns on. */
        public synchronized void onChunkLoaded(int dim, int cx, int cz) {
            if (loadedChunks.size() < MAX_LOADED_CHUNKS) {
                loadedChunks.add(new ChunkKey(dim, cx, cz));
            }
        }

        /** Removes an unloaded chunk coordinate and queues a chunk-clear if it held published signs. */
        public synchronized void onChunkUnloaded(int dim, int cx, int cz) {
            ChunkKey ck = new ChunkKey(dim, cx, cz);
            loadedChunks.remove(ck);
            clearChunkLocked(ck);
        }

        /**
         * Drops queued dirty signs and queues a chunk-clear for {@code (dim, cx, cz)} when
         * {@code LevelChunk.clearAllBlockEntities()} runs, keeping the chunk in {@code loadedChunks}.
         */
        public synchronized void onChunkBlockEntitiesCleared(int dim, int cx, int cz) {
            clearChunkLocked(new ChunkKey(dim, cx, cz));
        }

        /** Returns a snapshot of tracked loaded chunk coordinates for a one-time scan. */
        public synchronized List<ChunkKey> snapshotLoadedChunks() {
            if (loadedChunks.isEmpty()) {
                return List.of();
            }
            return new ArrayList<>(loadedChunks);
        }

        /** Updates active capability state and reports whether to scan or clear. */
        public synchronized ActiveTransition updateActive(boolean active) {
            if (active) {
                boolean scan = !wasActive || needsFullScan || (overflowed && dirty.isEmpty());
                wasActive = true;
                if (scan) {
                    needsFullScan = false;
                    overflowed = false;
                    return ActiveTransition.SCAN;
                }
                return ActiveTransition.NONE;
            }
            if (wasActive || hasPending || hasPublished) {
                wasActive = false;
                needsFullScan = false;
                overflowed = false;
                clearTrackedSignsLocked();
                return ActiveTransition.DEACTIVATED;
            }
            return ActiveTransition.NONE;
        }

        /**
         * Resets published/pending bookkeeping after {@code HOOK_WORLD_LOAD} clears the native
         * mirror, retaining {@code loadedChunks} and scheduling a one-time scan.
         */
        public synchronized void requestFullScanAfterWorldLoad() {
            clearTrackedSignsLocked();
            overflowed = false;
            needsFullScan = true;
        }

        /** Marks every currently published sign dirty (for example when text filtering toggles). */
        public synchronized void markAllPublishedDirty() {
            if (publishedBytes.isEmpty()) {
                return;
            }
            for (BlockKey bk : publishedBytes.keySet()) {
                if (dirty.contains(bk)) {
                    continue;
                }
                if (dirty.size() >= MAX_DIRTY) {
                    overflowed = true;
                    break;
                }
                dirty.add(bk);
                dirtyByChunk.computeIfAbsent(chunkOf(bk), k -> new HashSet<>()).add(bk);
            }
            updateFlagsLocked();
        }

        /**
         * Queues {@code (dim, x, y, z)} for re-encoding. Returns {@code false} when the dirty queue
         * is at {@link #MAX_DIRTY} (setting the overflow flag for a later rescan once drained).
         */
        public synchronized boolean markDirty(int dim, int x, int y, int z) {
            BlockKey bk = new BlockKey(dim, x, y, z);
            pendingRemovals.remove(bk);
            if (dirty.contains(bk)) {
                return true;
            }
            if (dirty.size() >= MAX_DIRTY) {
                overflowed = true;
                return false;
            }
            dirty.add(bk);
            dirtyByChunk.computeIfAbsent(chunkOf(bk), k -> new HashSet<>()).add(bk);
            updateFlagsLocked();
            return true;
        }

        /** Cancels any queued dirty update at {@code (dim, x, y, z)} and queues a removal if published. */
        public synchronized void markRemoved(int dim, int x, int y, int z) {
            BlockKey bk = new BlockKey(dim, x, y, z);
            removeDirtyLocked(bk);
            if (publishedBytes.containsKey(bk)) {
                pendingRemovals.add(bk);
            }
            updateFlagsLocked();
        }

        /** Polls the next queued chunk clear, or {@code null} when empty. */
        public synchronized ChunkKey pollChunkClear() {
            Iterator<ChunkKey> it = pendingChunkClears.iterator();
            if (!it.hasNext()) {
                return null;
            }
            ChunkKey ck = it.next();
            it.remove();
            updateFlagsLocked();
            return ck;
        }

        /** Re-queues a chunk clear that could not be pushed due to ring backpressure. */
        public synchronized void requeueChunkClear(ChunkKey ck) {
            if (ck == null) {
                return;
            }
            pendingChunkClears.add(ck);
            updateFlagsLocked();
        }

        /** Polls the next queued single-sign removal, or {@code null} when empty. */
        public synchronized BlockKey pollRemoval() {
            Iterator<BlockKey> it = pendingRemovals.iterator();
            if (!it.hasNext()) {
                return null;
            }
            BlockKey bk = it.next();
            it.remove();
            updateFlagsLocked();
            return bk;
        }

        /** Re-queues a single-sign removal that could not be pushed due to ring backpressure. */
        public synchronized void requeueRemoval(BlockKey bk) {
            if (bk == null || !publishedBytes.containsKey(bk) || dirty.contains(bk)) {
                return;
            }
            pendingRemovals.add(bk);
            updateFlagsLocked();
        }

        /** Polls the next queued dirty sign position, or {@code null} when empty. */
        public synchronized BlockKey pollDirty() {
            Iterator<BlockKey> it = dirty.iterator();
            if (!it.hasNext()) {
                return null;
            }
            BlockKey bk = it.next();
            it.remove();
            ChunkKey ck = chunkOf(bk);
            HashSet<BlockKey> set = dirtyByChunk.get(ck);
            if (set != null) {
                set.remove(bk);
                if (set.isEmpty()) {
                    dirtyByChunk.remove(ck);
                }
            }
            updateFlagsLocked();
            return bk;
        }

        /** Re-queues a dirty sign position on ring backpressure or deferred chunk visibility. */
        public synchronized void requeueDirty(BlockKey bk) {
            if (bk == null || pendingRemovals.contains(bk) || dirty.contains(bk)) {
                return;
            }
            if (dirty.size() >= MAX_DIRTY) {
                overflowed = true;
                return;
            }
            dirty.add(bk);
            dirtyByChunk.computeIfAbsent(chunkOf(bk), k -> new HashSet<>()).add(bk);
            updateFlagsLocked();
        }

        /** Returns {@code true} when {@code bk} is already published with identical length and hash. */
        public synchronized boolean matchesPublished(BlockKey bk, int textBytes, long contentHash) {
            Integer prevLen = publishedBytes.get(bk);
            if (prevLen == null || prevLen.intValue() != textBytes) {
                return false;
            }
            Long prevHash = publishedHashes.get(bk);
            return prevHash != null && prevHash.longValue() == contentHash;
        }

        /**
         * Returns {@code true} when publishing {@code bk} with {@code textBytes} UTF-8 bytes fits
         * within {@link #SIGN_MIRROR_MAX_SIGNS} and {@link #SIGN_MIRROR_MAX_BYTES}.
         */
        public synchronized boolean canFit(BlockKey bk, int textBytes) {
            if (textBytes < 0 || textBytes > SIGN_TOTAL_LINES * SIGN_LINE_MAX_BYTES) {
                return false;
            }
            Integer prev = publishedBytes.get(bk);
            if (prev != null) {
                long base = Math.max(0L, publishedTotalBytes - prev.intValue());
                return base + textBytes <= SIGN_MIRROR_MAX_BYTES;
            }
            return publishedBytes.size() < SIGN_MIRROR_MAX_SIGNS
                && publishedTotalBytes + textBytes <= SIGN_MIRROR_MAX_BYTES;
        }

        /** Records that {@code bk} was successfully pushed to the {@code MWM1} ring. */
        public synchronized void recordPublished(BlockKey bk, int textBytes, long contentHash) {
            Integer prev = publishedBytes.put(bk, Integer.valueOf(textBytes));
            publishedHashes.put(bk, Long.valueOf(contentHash));
            if (prev != null) {
                publishedTotalBytes = Math.max(0L, publishedTotalBytes - prev.intValue()) + textBytes;
            } else {
                publishedTotalBytes += textBytes;
                publishedByChunk.computeIfAbsent(chunkOf(bk), k -> new HashSet<>()).add(bk);
            }
            updateFlagsLocked();
        }

        /** Records that {@code bk}'s removal was successfully pushed to the {@code MWM1} ring. */
        public synchronized void recordRemoved(BlockKey bk) {
            Integer prev = publishedBytes.remove(bk);
            publishedHashes.remove(bk);
            if (prev != null) {
                publishedTotalBytes = Math.max(0L, publishedTotalBytes - prev.intValue());
                ChunkKey ck = chunkOf(bk);
                HashSet<BlockKey> set = publishedByChunk.get(ck);
                if (set != null) {
                    set.remove(bk);
                    if (set.isEmpty()) {
                        publishedByChunk.remove(ck);
                    }
                }
            }
            updateFlagsLocked();
        }

        /** Clears all tracked chunks, pending queues, published state, and active flags. */
        public synchronized void reset() {
            loadedChunks.clear();
            wasActive = false;
            needsFullScan = false;
            overflowed = false;
            clearTrackedSignsLocked();
        }
    }

    /**
     * Thread-safe, zero-idle-allocation tracker for the active client level's
     * {@code (sent, confirmed)} block-action prediction sequence numbers.
     *
     * <p>Holds the active level and prediction handler via {@link WeakReference} so unloaded
     * {@code ClientLevel} instances are never retained. Resets {@code (sent, confirmed)} to
     * {@code (0, 0)} whenever the level identity changes or becomes {@code null}, clamps negative
     * values to {@code 0}, and clamps {@code confirmed} to {@code <= sent} so a stale ack from a
     * previous dimension cannot mark future actions in a new level as confirmed.
     */
    public static final class BlockAckTracker {
        private WeakReference<Object> levelRef;
        private WeakReference<Object> handlerRef;
        private int sent;
        private int confirmed;
        private int publishedSent;
        private int publishedConfirmed;

        /** Creates an empty tracker at {@code (0, 0)} with nothing pending to publish. */
        public BlockAckTracker() {}

        private Object currentLevelLocked() {
            return levelRef != null ? levelRef.get() : null;
        }

        private Object currentHandlerLocked() {
            return handlerRef != null ? handlerRef.get() : null;
        }

        private boolean observeLevelLocked(Object level) {
            if (level == null) {
                boolean changed = levelRef != null || handlerRef != null || sent != 0 || confirmed != 0;
                levelRef = null;
                handlerRef = null;
                sent = 0;
                confirmed = 0;
                return changed;
            }
            if (currentLevelLocked() == level) {
                return false;
            }
            levelRef = new WeakReference<>(level);
            handlerRef = null;
            sent = 0;
            confirmed = 0;
            return true;
        }

        /**
         * Binds the tracker to {@code level}, resetting {@code (sent, confirmed)} to {@code (0, 0)}
         * when the level identity changes or becomes {@code null}. Returns {@code true} if changed.
         */
        public synchronized boolean observeLevel(Object level) {
            return observeLevelLocked(level);
        }

        /** Weakly associates {@code handler} with {@code level}, resetting if {@code level} changed. */
        public synchronized void bindHandler(Object level, Object handler) {
            if (level == null || handler == null) {
                return;
            }
            observeLevelLocked(level);
            if (currentHandlerLocked() != handler) {
                handlerRef = new WeakReference<>(handler);
            }
        }

        /** Returns the weakly bound handler for {@code level}, or {@code null} if absent or mismatched. */
        public synchronized Object handlerFor(Object level) {
            if (level == null || currentLevelLocked() != level) {
                return null;
            }
            return currentHandlerLocked();
        }

        /** Advances {@code sent} for {@code level} (clamping negative values to {@code 0}). */
        public synchronized void updateSent(Object level, int currentSent) {
            observeLevelLocked(level);
            if (level == null) {
                return;
            }
            int s = Math.max(0, currentSent);
            if (s > sent) {
                sent = s;
            }
        }

        /**
         * Records a server confirmation for {@code level} after prediction cleanup has finished.
         * Advances {@code sent} to at least {@code max(0, currentSent)} and advances
         * {@code confirmed} monotonically, clamped to {@code [0, sent]}.
         */
        public synchronized void recordAck(Object level, Object handler, int currentSent, int ackSequence) {
            if (level == null) {
                return;
            }
            observeLevelLocked(level);
            if (handler != null && currentHandlerLocked() != handler) {
                handlerRef = new WeakReference<>(handler);
            }
            int s = Math.max(0, currentSent);
            if (s > sent) {
                sent = s;
            }
            int ack = Math.min(Math.max(0, ackSequence), sent);
            if (ack > confirmed) {
                confirmed = ack;
            }
        }

        /** Returns the latest observed {@code sent} sequence for the active level. */
        public synchronized int sent() {
            return sent;
        }

        /** Returns the highest confirmed sequence for the active level. */
        public synchronized int confirmed() {
            return confirmed;
        }

        /** Returns the last published {@code sent} sequence. */
        public synchronized int publishedSent() {
            return publishedSent;
        }

        /** Returns the last published {@code confirmed} sequence. */
        public synchronized int publishedConfirmed() {
            return publishedConfirmed;
        }

        /** Returns {@code (sent, confirmed)} packed as {@code ((long) sent << 32) | (confirmed & 0xFFFFFFFFL)}. */
        public synchronized long snapshot() {
            return (((long) sent) << 32) | (confirmed & 0xFFFF_FFFFL);
        }

        /** Returns {@code true} when {@code (sent, confirmed)} differs from the last published pair. */
        public synchronized boolean needsPublish() {
            return sent != publishedSent || confirmed != publishedConfirmed;
        }

        /** Returns {@code true} when the last published pair is not {@code (0, 0)}. */
        public synchronized boolean hasPublishedNonZero() {
            return publishedSent != 0 || publishedConfirmed != 0;
        }

        /** Records that {@code (s, c)} was accepted into the {@code MWM1} ring. */
        public synchronized void markPublished(int s, int c) {
            publishedSent = Math.max(0, s);
            publishedConfirmed = Math.max(0, c);
        }

        /**
         * Resets the last published pair to {@code (0, 0)} after native {@code MWM1} state was
         * cleared, so a non-zero active pair is republished on the next sync.
         */
        public synchronized void markUnpublished() {
            publishedSent = 0;
            publishedConfirmed = 0;
        }

        /** Clears weak references and resets {@code (sent, confirmed)} to {@code (0, 0)}, keeping published state. */
        public synchronized void reset() {
            levelRef = null;
            handlerRef = null;
            sent = 0;
            confirmed = 0;
        }

        /** Clears weak references, active counters, and published counters to {@code (0, 0)}. */
        public synchronized void resetAll() {
            reset();
            publishedSent = 0;
            publishedConfirmed = 0;
        }
    }
}