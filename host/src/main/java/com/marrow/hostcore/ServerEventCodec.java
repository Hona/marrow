package com.marrow.hostcore;

/**
 * Pure {@code java.base} wire codec for the reusable 256-byte {@code MSE1} off-heap server-event
 * mailbox ({@link HostCoreRuntime#CFG_SERVER_EVENT_REGION}) shared across serialized server-thread
 * hooks ({@code HOOK_XP_ORB}, and future {@code HOOK_LIVING_DEATH} / {@code HOOK_ENTITY_INTERACT}).
 */
public final class ServerEventCodec {
    private ServerEventCodec() {}

    /** Little-endian magic {@code "MSE1"} ({@code 0x3145534D}). */
    public static final int MSE1_MAGIC = 0x3145_534D;
    /** Header size in bytes ({@code magic: u32, kind: u32, len: u32, pad: u32}). */
    public static final int MSE1_HEADER_BYTES = 16;
    /** Total reusable mailbox size in bytes ({@code 256}). */
    public static final int MSE1_MAILBOX_BYTES = 256;
    /** Maximum payload size inside {@code MSE1} ({@code 240}). */
    public static final int MSE1_MAX_PAYLOAD_BYTES = MSE1_MAILBOX_BYTES - MSE1_HEADER_BYTES;

    /** {@code MSE1} payload kind: {@code XpOrbEvent} ({@code 88 B}). */
    public static final int KIND_XP_ORB = 1;

    /** Exact wire size of one {@code XpOrbEvent} payload ({@code 88 B}). */
    public static final int XP_ORB_EVENT_BYTES = 88;
    /** {@code XpOrbEvent.kind}: {@code ExperienceOrb.tryMergeToExisting}. */
    public static final int XP_ORB_EV_TRY_MERGE_SPAWN = 1;
    /** {@code XpOrbEvent.kind}: {@code ExperienceOrb.merge}. */
    public static final int XP_ORB_EV_MERGE = 2;
    /** {@code XpOrbEvent.kind}: {@code ExperienceOrb.playerTouch}. */
    public static final int XP_ORB_EV_PICKUP = 3;
    /** {@code XpOrbEvent.kind}: {@code ServerLevel$EntityCallbacks.onTrackingStart}. */
    public static final int XP_ORB_EV_TRACK_START = 4;
    /** {@code XpOrbEvent.kind}: {@code ServerLevel$EntityCallbacks.onTrackingEnd}. */
    public static final int XP_ORB_EV_TRACK_END = 5;

    /** {@code XpOrbEvent.flags} bit 0: vanilla {@code canMerge} would accept this pair. */
    public static final int XP_ORB_FLAG_VANILLA_CAN_MERGE = 1;
    /** {@code XpOrbEvent.flags} bit 1: touching player is alive. */
    public static final int XP_ORB_FLAG_PLAYER_ALIVE = 1 << 1;
    /** {@code XpOrbEvent.flags} bit 2: touching player is in spectator mode. */
    public static final int XP_ORB_FLAG_PLAYER_SPECTATOR = 1 << 2;
    /** {@code XpOrbEvent.flags} bit 3: primary orb carries {@code marrow:mods} in {@code CUSTOM_DATA}. */
    public static final int XP_ORB_FLAG_HAS_ENTITY_DATA = 1 << 3;
    /** Bitmask of all defined {@code XP_ORB_FLAG_*} bits. */
    public static final int XP_ORB_FLAG_MASK = 0x0F;

    /** {@code RemovalReason} code for unknown/absent reason. */
    public static final int REMOVAL_UNKNOWN = 255;

    /** {@code xp_orb_set} mask bit 0: set {@code DATA_VALUE}. */
    public static final int XP_ORB_SET_VALUE = 1;
    /** {@code xp_orb_set} mask bit 1: set {@code count}. */
    public static final int XP_ORB_SET_COUNT = 1 << 1;
    /** {@code xp_orb_set} mask bit 2: set {@code age}. */
    public static final int XP_ORB_SET_AGE = 1 << 2;
    /** Bitmask of all valid {@code XP_ORB_SET_*} bits. */
    public static final int XP_ORB_SET_MASK = XP_ORB_SET_VALUE | XP_ORB_SET_COUNT | XP_ORB_SET_AGE;

    /** Maximum buckets per {@code player_absorb_xp_batch} call. */
    public static final int XP_ABSORB_MAX_BUCKETS = 4096;
    /** Maximum per-entity, per-mod persistent data blob size in bytes ({@code 60 KiB}). */
    public static final int ENTITY_DATA_MAX_BYTES = 61440;
    /** Maximum UTF-8 byte length of a mod ID key inside {@code marrow:mods}. */
    public static final int MOD_ID_MAX_BYTES = 128;

    /** Encodes an 88-byte {@code XpOrbEvent} into {@code dst} at {@code off}. */
    public static int encodeXpOrbEvent(
        byte[] dst,
        int off,
        int kind,
        int removalReason,
        int flags,
        int dim,
        int playerId,
        long orbId,
        long otherOrbId,
        double x,
        double y,
        double z,
        int orbValue,
        int orbCount,
        int orbAge,
        int otherValue,
        int otherCount,
        int otherAge,
        int playerXpDelay,
        int orbHealth
    ) {
        if (dst == null || off < 0 || dst.length - off < XP_ORB_EVENT_BYTES
            || kind < XP_ORB_EV_TRY_MERGE_SPAWN || kind > XP_ORB_EV_TRACK_END) {
            return 0;
        }
        dst[off] = (byte) kind;
        dst[off + 1] = (byte) (removalReason & 0xFF);
        PlayerOpsCodec.putLe16(dst, off + 2, 0);
        PlayerOpsCodec.putLe32(dst, off + 4, flags & XP_ORB_FLAG_MASK);
        PlayerOpsCodec.putLe32(dst, off + 8, dim);
        PlayerOpsCodec.putLe32(dst, off + 12, playerId);
        PlayerOpsCodec.putLe64(dst, off + 16, orbId);
        PlayerOpsCodec.putLe64(dst, off + 24, otherOrbId);
        PlayerOpsCodec.putLe64(dst, off + 32, Double.doubleToRawLongBits(Double.isFinite(x) ? x : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 40, Double.doubleToRawLongBits(Double.isFinite(y) ? y : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 48, Double.doubleToRawLongBits(Double.isFinite(z) ? z : 0.0));
        PlayerOpsCodec.putLe32(dst, off + 56, orbValue);
        PlayerOpsCodec.putLe32(dst, off + 60, orbCount);
        PlayerOpsCodec.putLe32(dst, off + 64, orbAge);
        PlayerOpsCodec.putLe32(dst, off + 68, otherValue);
        PlayerOpsCodec.putLe32(dst, off + 72, otherCount);
        PlayerOpsCodec.putLe32(dst, off + 76, otherAge);
        PlayerOpsCodec.putLe32(dst, off + 80, playerXpDelay);
        PlayerOpsCodec.putLe32(dst, off + 84, orbHealth);
        return XP_ORB_EVENT_BYTES;
    }
}
