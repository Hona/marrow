package com.marrow.hostcore;

/**
 * Pure-JDK little-endian encoder for bounded {@code EEX1} v1 entity-extras batch frames
 * published on {@link HostCoreRuntime#CFG_ENTITY_MIRROR_RING} and consumed by
 * {@code world_mirror} ({@code WorldRead.entity_uuid}, {@code entity_custom_name},
 * {@code entity_item}, {@code entity_item_details}, and server-only {@code entity_target}).
 *
 * <p>Unnamed, empty-handed, unarmored entities encode in 28 bytes (12-byte record header plus
 * 16-byte UUID). Held, dropped, or worn item stacks and custom names are omitted when absent.
 */
public final class EntityExtrasCodec {
    /** Four-byte little-endian magic {@code "EEX1"} ({@code 0x31584545}). */
    public static final int EEX1_MAGIC = 0x3158_4545;
    /** Supported {@code EEX1} wire format version ({@code 1}). */
    public static final byte EEX1_VERSION = 1;
    /** Fixed byte length of an {@code EEX1} batch header ({@code 16}). */
    public static final int HEADER_BYTES = 16;
    /** Fixed byte length of each {@code EEX1} record header ({@code 12}). */
    public static final int RECORD_HEADER_BYTES = 12;
    /** Byte length of an encoded {@code (uuid_hi, uuid_lo)} pair ({@code 16}). */
    public static final int UUID_BYTES = 16;
    /** Byte length of one encoded item entry ({@code 24} B stack + {@code 36} B summary = {@code 60}). */
    public static final int ITEM_BYTES = PlayerInvSync.PLAYER_SLOT_BYTES + ItemDetailsCodec.SUMMARY_BYTES;
    /** Maximum retained plain UTF-8 bytes for one entity custom name ({@code 512}). */
    public static final int MAX_CUSTOM_NAME_BYTES = 512;
    /** Byte length of an encoded server-side attack target entity ID ({@code 8}). */
    public static final int TARGET_BYTES = 8;
    /** Number of hand item slots ({@code 0} = main hand, dropped, framed, or displayed item; {@code 1} = off hand). */
    public static final int HAND_SLOTS = 2;
    /** Total item slots ({@code 0..1} hands, {@code 2..7} feet/legs/chest/head/body/saddle). */
    public static final int ITEM_SLOTS = 8;
    /** Hard upper bound on one {@code EEX1} record ({@code 1029} bytes). */
    public static final int MAX_RECORD_BYTES =
        RECORD_HEADER_BYTES + UUID_BYTES + ITEM_BYTES * ITEM_SLOTS + MAX_CUSTOM_NAME_BYTES + TARGET_BYTES + 1;
    /** Maximum records allowed in a single {@code EEX1} batch ({@code 4096}). */
    public static final int MAX_RECORDS_PER_BATCH = 4096;
    /** Target maximum byte size of one {@code EEX1} batch frame ({@code 61,440} bytes, matching {@code MEM1}). */
    public static final int TARGET_BATCH_BYTES = 61_440;

    /** Batch header flag bit 0: clear all stored entity extras before applying records. */
    public static final int FLAG_CLEAR_ALL = 1;
    /** Bitmask of all defined {@code FLAG_*} bits. */
    public static final int FLAG_MASK = 1;

    /** Record opcode: remove the stored extras entry for {@code entity_id}. */
    public static final byte OP_REMOVE = 0;
    /** Record opcode: insert or replace the stored extras entry for {@code entity_id}. */
    public static final byte OP_SET = 1;

    /** {@link #OP_SET} mask bit 0: 16-byte {@code (mostSigBits, leastSigBits)} UUID present. */
    public static final int HAS_UUID = 1;
    /** {@link #OP_SET} mask bit 1: {@code name_len} UTF-8 custom name bytes present. */
    public static final int HAS_CUSTOM_NAME = 2;
    /** {@link #OP_SET} mask bit 2: main-hand (or dropped-item) 60-byte stack and summary present. */
    public static final int HAS_MAIN_ITEM = 4;
    /** {@link #OP_SET} mask bit 3: off-hand 60-byte stack and summary present. */
    public static final int HAS_OFF_ITEM = 8;
    /** {@link #OP_SET} mask bit 4: trailing non-zero 8-byte server-side attack target entity ID present. */
    public static final int HAS_TARGET = 16;
    /**
     * {@link #OP_SET} mask bit 5: trailing worn items present, encoded as a non-zero 1-byte slot
     * bitmap (bits {@code 2..7}, bits {@code 0..1} zero) followed by one 60-byte stack and summary
     * per set bit in ascending slot order.
     */
    public static final int HAS_WORN_ITEMS = 32;

    private EntityExtrasCodec() {}

    /**
     * Encodes {@code plain} as UTF-8 truncated on a valid code-point boundary to at most
     * {@link #MAX_CUSTOM_NAME_BYTES} bytes. Returns {@code null} when {@code plain} is {@code null}.
     */
    public static byte[] encodeCustomName(String plain) {
        if (plain == null) {
            return null;
        }
        return ItemDetailsCodec.encodeBoundedUtf8(plain, MAX_CUSTOM_NAME_BYTES);
    }

    /**
     * Returns the exact encoded byte length of an {@link #OP_SET} record, where
     * {@code nameLen < 0} means no custom name is present.
     */
    public static int setRecordSize(boolean hasUuid, int nameLen, boolean hasMain, boolean hasOff) {
        return setRecordSize(hasUuid, nameLen, hasMain, hasOff, false);
    }

    /**
     * Returns the exact encoded byte length of an {@link #OP_SET} record, including an optional
     * trailing 8-byte attack target entity ID. {@code nameLen < 0} means no custom name is present.
     */
    public static int setRecordSize(
        boolean hasUuid, int nameLen, boolean hasMain, boolean hasOff, boolean hasTarget
    ) {
        int n = RECORD_HEADER_BYTES;
        if (hasUuid) {
            n += UUID_BYTES;
        }
        if (hasMain) {
            n += ITEM_BYTES;
        }
        if (hasOff) {
            n += ITEM_BYTES;
        }
        if (nameLen > 0) {
            n += Math.min(nameLen, MAX_CUSTOM_NAME_BYTES);
        }
        if (hasTarget) {
            n += TARGET_BYTES;
        }
        return n;
    }

    /**
     * Returns the exact encoded byte length of an {@link #OP_SET} record carrying up to
     * {@link #ITEM_SLOTS} encoded 24-byte stacks, or {@code 0} when {@code stacks24} is
     * {@code null} or does not have length {@link #ITEM_SLOTS}. {@code nameLen < 0} means no
     * custom name is present.
     */
    public static int setRecordSize(boolean hasUuid, int nameLen, byte[][] stacks24, boolean hasTarget) {
        if (stacks24 == null || stacks24.length != ITEM_SLOTS) {
            return 0;
        }
        int n = setRecordSize(
            hasUuid, nameLen, isEncodedStackNonEmpty(stacks24[0]), isEncodedStackNonEmpty(stacks24[1]), hasTarget
        );
        int worn = Integer.bitCount(wornSlots(stacks24));
        return worn == 0 ? n : n + 1 + worn * ITEM_BYTES;
    }

    private static int wornSlots(byte[][] stacks24) {
        int slots = 0;
        for (int slot = HAND_SLOTS; slot < ITEM_SLOTS; slot++) {
            if (isEncodedStackNonEmpty(stacks24[slot])) {
                slots |= 1 << slot;
            }
        }
        return slots;
    }

    /**
     * Encodes a 16-byte {@code EEX1} batch header at {@code dst[off..off+16]}.
     *
     * @return {@link #HEADER_BYTES} ({@code 16}), or {@code 0} when arguments are invalid
     */
    public static int encodeHeader(byte[] dst, int off, int flags, int recordCount, int tick) {
        if (dst == null || off < 0 || dst.length - off < HEADER_BYTES
            || (flags & ~FLAG_MASK) != 0
            || recordCount < 0 || recordCount > MAX_RECORDS_PER_BATCH) {
            return 0;
        }
        ComponentInternBridge.putI32Le(dst, off, EEX1_MAGIC);
        dst[off + 4] = EEX1_VERSION;
        dst[off + 5] = (byte) flags;
        ComponentInternBridge.putU16Le(dst, off + 6, 0);
        ComponentInternBridge.putI32Le(dst, off + 8, recordCount);
        ComponentInternBridge.putI32Le(dst, off + 12, tick);
        return HEADER_BYTES;
    }

    /**
     * Encodes a 12-byte {@link #OP_REMOVE} record at {@code dst[off..off+12]}.
     *
     * @return {@link #RECORD_HEADER_BYTES} ({@code 12}), or {@code 0} when arguments are invalid
     */
    public static int encodeRemove(byte[] dst, int off, long entityId) {
        if (dst == null || entityId == 0L || off < 0 || dst.length - off < RECORD_HEADER_BYTES) {
            return 0;
        }
        ComponentInternBridge.putI64Le(dst, off, entityId);
        dst[off + 8] = OP_REMOVE;
        dst[off + 9] = 0;
        ComponentInternBridge.putU16Le(dst, off + 10, 0);
        return RECORD_HEADER_BYTES;
    }

    /** Returns {@code true} when a 24-byte {@link PlayerInvSync#encodeStackLe} buffer is non-empty. */
    public static boolean isEncodedStackNonEmpty(byte[] stack24) {
        if (stack24 == null || stack24.length < PlayerInvSync.PLAYER_SLOT_BYTES) {
            return false;
        }
        int lo = Xxh64.le32(stack24, 0);
        int hi = Xxh64.le32(stack24, 4);
        int count = Xxh64.le32(stack24, 8);
        return (lo != 0 || hi != 0) && count > 0;
    }

    /**
     * Encodes one {@link #OP_SET} record at {@code dst[off..]}.
     *
     * <p>Pass {@code customNameUtf8 == null} when the entity has no custom name, or a zero-length
     * array for an explicit empty custom name. Names longer than {@link #MAX_CUSTOM_NAME_BYTES} are
     * clamped on a valid UTF-8 code-point boundary. Pass {@code null} (or an empty encoded stack)
     * for absent hands; when a non-empty stack is passed, its matching 36-byte summary is required.
     *
     * @return exact number of bytes written, or {@code 0} when arguments are invalid or {@code dst}
     *     is too small
     */
    public static int encodeSet(
        byte[] dst,
        int off,
        long entityId,
        boolean hasUuid,
        long uuidHi,
        long uuidLo,
        byte[] customNameUtf8,
        byte[] mainStack24,
        byte[] mainSummary36,
        byte[] offStack24,
        byte[] offSummary36
    ) {
        return encodeSet(
            dst, off, entityId, hasUuid, uuidHi, uuidLo, customNameUtf8,
            mainStack24, mainSummary36, offStack24, offSummary36, 0L
        );
    }

    /**
     * Encodes one {@link #OP_SET} record at {@code dst[off..]}, including an optional trailing
     * server-side attack target entity ID ({@code 0L} omits {@link #HAS_TARGET}).
     *
     * @return exact number of bytes written, or {@code 0} when arguments are invalid or {@code dst}
     *     is too small
     */
    public static int encodeSet(
        byte[] dst,
        int off,
        long entityId,
        boolean hasUuid,
        long uuidHi,
        long uuidLo,
        byte[] customNameUtf8,
        byte[] mainStack24,
        byte[] mainSummary36,
        byte[] offStack24,
        byte[] offSummary36,
        long targetEntityId
    ) {
        byte[][] stacks24 = new byte[ITEM_SLOTS][];
        byte[][] summaries36 = new byte[ITEM_SLOTS][];
        stacks24[0] = mainStack24;
        summaries36[0] = mainSummary36;
        stacks24[1] = offStack24;
        summaries36[1] = offSummary36;
        return encodeSet(
            dst, off, entityId, hasUuid, uuidHi, uuidLo, customNameUtf8, stacks24, summaries36, targetEntityId
        );
    }

    /**
     * Encodes one {@link #OP_SET} record at {@code dst[off..]} carrying held, dropped, and worn
     * item slots ({@code stacks24} and {@code summaries36} of length {@link #ITEM_SLOTS}) plus an
     * optional server-side attack target entity ID ({@code 0L} omits {@link #HAS_TARGET}).
     *
     * <p>Worn slots ({@code 2..7}) are written after the optional target entity ID as a 1-byte
     * slot bitmap followed by one 60-byte entry per set bit in ascending order, and omitted when
     * every worn slot is empty.
     *
     * @return exact number of bytes written, or {@code 0} when arguments are invalid or {@code dst}
     *     is too small
     */
    public static int encodeSet(
        byte[] dst,
        int off,
        long entityId,
        boolean hasUuid,
        long uuidHi,
        long uuidLo,
        byte[] customNameUtf8,
        byte[][] stacks24,
        byte[][] summaries36,
        long targetEntityId
    ) {
        if (dst == null || entityId == 0L || off < 0 || off > dst.length
            || stacks24 == null || summaries36 == null
            || stacks24.length != ITEM_SLOTS || summaries36.length != ITEM_SLOTS) {
            return 0;
        }
        for (int slot = 0; slot < ITEM_SLOTS; slot++) {
            if (isEncodedStackNonEmpty(stacks24[slot])
                && (summaries36[slot] == null || summaries36[slot].length < ItemDetailsCodec.SUMMARY_BYTES)) {
                return 0;
            }
        }
        boolean hasName = customNameUtf8 != null;
        int nameLen = 0;
        if (hasName && customNameUtf8.length > 0) {
            nameLen = ItemDetailsCodec.utf8FloorBoundary(
                customNameUtf8, customNameUtf8.length, MAX_CUSTOM_NAME_BYTES
            );
        }
        boolean hasTarget = targetEntityId != 0L;
        int need = setRecordSize(hasUuid, hasName ? nameLen : -1, stacks24, hasTarget);
        if (need == 0 || dst.length - off < need) {
            return 0;
        }
        int worn = wornSlots(stacks24);
        int mask = (hasUuid ? HAS_UUID : 0)
            | (hasName ? HAS_CUSTOM_NAME : 0)
            | (isEncodedStackNonEmpty(stacks24[0]) ? HAS_MAIN_ITEM : 0)
            | (isEncodedStackNonEmpty(stacks24[1]) ? HAS_OFF_ITEM : 0)
            | (hasTarget ? HAS_TARGET : 0)
            | (worn != 0 ? HAS_WORN_ITEMS : 0);
        ComponentInternBridge.putI64Le(dst, off, entityId);
        dst[off + 8] = OP_SET;
        dst[off + 9] = (byte) mask;
        ComponentInternBridge.putU16Le(dst, off + 10, nameLen);
        int cur = off + RECORD_HEADER_BYTES;
        if (hasUuid) {
            ComponentInternBridge.putI64Le(dst, cur, uuidHi);
            ComponentInternBridge.putI64Le(dst, cur + 8, uuidLo);
            cur += UUID_BYTES;
        }
        cur = putItems(dst, cur, 0, HAND_SLOTS, stacks24, summaries36);
        if (nameLen > 0) {
            System.arraycopy(customNameUtf8, 0, dst, cur, nameLen);
            cur += nameLen;
        }
        if (hasTarget) {
            ComponentInternBridge.putI64Le(dst, cur, targetEntityId);
            cur += TARGET_BYTES;
        }
        if (worn != 0) {
            dst[cur] = (byte) worn;
            cur = putItems(dst, cur + 1, HAND_SLOTS, ITEM_SLOTS, stacks24, summaries36);
        }
        return cur - off;
    }

    private static int putItems(byte[] dst, int cur, int from, int to, byte[][] stacks24, byte[][] summaries36) {
        for (int slot = from; slot < to; slot++) {
            if (isEncodedStackNonEmpty(stacks24[slot])) {
                System.arraycopy(stacks24[slot], 0, dst, cur, PlayerInvSync.PLAYER_SLOT_BYTES);
                System.arraycopy(
                    summaries36[slot], 0, dst, cur + PlayerInvSync.PLAYER_SLOT_BYTES, ItemDetailsCodec.SUMMARY_BYTES
                );
                cur += ITEM_BYTES;
            }
        }
        return cur;
    }
}
