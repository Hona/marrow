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
    /** {@code MSE1} payload kind: {@code LivingDeathEvent} ({@code 88 B}). */
    public static final int KIND_LIVING_DEATH = 2;
    /** {@code MSE1} payload kind: {@code EntityInteractEvent} ({@code 72 B}). */
    public static final int KIND_ENTITY_INTERACT = 3;
    /** {@code MSE1} payload kind: {@code EntitySpawnEvent} ({@code 48 B}). */
    public static final int KIND_ENTITY_SPAWN = 4;

    /** Exact wire size of one {@code EntitySpawnEvent} payload ({@code 48 B}). */
    public static final int ENTITY_SPAWN_EVENT_BYTES = 48;
    /** {@code EntitySpawnEvent.kind}: standard spawn check. */
    public static final int SPAWN_KIND_CHECK = 0;
    /** {@code EntitySpawnEvent.kind}: insomnia phantom spawn check. */
    public static final int SPAWN_KIND_PHANTOM = 1;
    /** {@code EntitySpawnEvent.kind}: pillager patrol member spawn check. */
    public static final int SPAWN_KIND_PATROL = 2;
    /** {@code EntitySpawnEvent.kind}: zombie village siege setup check. */
    public static final int SPAWN_KIND_VILLAGE_SIEGE = 3;
    public static final int SPAWN_KIND_MAX = 3;
    public static final int SPAWN_REASON_MAX = 18;
    public static final int MOB_CAT_MAX = 7;

    public static final int SPAWN_FLAG_PATROL_LEADER = 1 << 0;
    public static final int SPAWN_FLAG_ALLOWED = 1 << 1;
    public static final int SPAWN_FLAG_CANCELLED = 1 << 2;
    public static final int SPAWN_FLAG_FRIENDLY = 1 << 3;
    public static final int SPAWN_FLAG_PERSISTENT = 1 << 4;
    public static final int SPAWN_FLAG_CHUNK_GEN = 1 << 5;
    public static final int SPAWN_FLAGS_MASK = 0x3F;

    /** Encodes a 48-byte {@code EntitySpawnEvent} into {@code dst} at {@code off}. */
    public static int encodeEntitySpawnEvent(
        byte[] dst,
        int off,
        int kind,
        int reason,
        int category,
        int flags,
        int dim,
        int playerId,
        long entityTypeHash,
        double x,
        double y,
        double z
    ) {
        if (dst == null || off < 0 || dst.length - off < ENTITY_SPAWN_EVENT_BYTES
            || kind < 0 || kind > SPAWN_KIND_MAX
            || reason < 0 || reason > SPAWN_REASON_MAX
            || category < 0 || category > MOB_CAT_MAX) {
            return 0;
        }
        dst[off] = (byte) kind;
        dst[off + 1] = (byte) reason;
        dst[off + 2] = (byte) category;
        dst[off + 3] = (byte) (flags & SPAWN_FLAGS_MASK);
        PlayerOpsCodec.putLe32(dst, off + 4, dim);
        PlayerOpsCodec.putLe32(dst, off + 8, playerId);
        PlayerOpsCodec.putLe32(dst, off + 12, 0);
        PlayerOpsCodec.putLe64(dst, off + 16, entityTypeHash);
        PlayerOpsCodec.putLe64(dst, off + 24, Double.doubleToRawLongBits(Double.isFinite(x) ? x : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 32, Double.doubleToRawLongBits(Double.isFinite(y) ? y : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 40, Double.doubleToRawLongBits(Double.isFinite(z) ? z : 0.0));
        return ENTITY_SPAWN_EVENT_BYTES;
    }

    /** Exact wire size of one {@code LivingDeathEvent} payload ({@code 88 B}). */
    public static final int LIVING_DEATH_EVENT_BYTES = 88;
    /** {@code LivingDeathEvent.kind}: {@code LivingEntity.checkTotemDeathProtection} (cancel to save). */
    public static final int LIVING_DEATH_EV_TOTEM_CHECK = 1;
    /** {@code LivingDeathEvent.kind}: {@code LivingEntity.die} / {@code ServerPlayer.die}. */
    public static final int LIVING_DEATH_EV_DEATH = 2;
    /** {@code LivingDeathEvent.kind}: {@code PlayerList.respawn}. */
    public static final int LIVING_DEATH_EV_RESPAWN = 3;

    public static final int LIVING_DEATH_FLAG_IS_PLAYER = 1;
    public static final int LIVING_DEATH_FLAG_DIRECT = 1 << 1;
    public static final int LIVING_DEATH_FLAG_PROJECTILE = 1 << 2;
    public static final int LIVING_DEATH_FLAG_BYPASSES_INVULN = 1 << 3;
    public static final int LIVING_DEATH_FLAG_BYPASSES_ARMOR = 1 << 4;
    public static final int LIVING_DEATH_FLAG_IS_FIRE = 1 << 5;
    public static final int LIVING_DEATH_FLAG_IS_FALL = 1 << 6;
    public static final int LIVING_DEATH_FLAG_IS_EXPLOSION = 1 << 7;
    public static final int LIVING_DEATH_FLAG_KEEP_INVENTORY = 1 << 8;
    public static final int LIVING_DEATH_FLAG_RESPAWN_ALIVE = 1 << 9;
    public static final int LIVING_DEATH_FLAG_MASK = (1 << 10) - 1;

    /** Exact wire size of one {@code EntityInteractEvent} payload ({@code 72 B}). */
    public static final int ENTITY_INTERACT_EVENT_BYTES = 72;
    /** {@code EntityInteractEvent.kind}: {@code Player.interactOn} (cancel -> {@code InteractionResult.SUCCESS}). */
    public static final int ENTITY_INTERACT_EV_INTERACT_ON = 1;
    /** {@code EntityInteractEvent.kind}: {@code MarrowItem.interactLivingEntity} (cancel -> {@code SUCCESS}). */
    public static final int ENTITY_INTERACT_EV_ITEM_LIVING = 2;

    public static final int ENTITY_INTERACT_FLAG_SNEAKING = 1;
    public static final int ENTITY_INTERACT_FLAG_CREATIVE = 1 << 1;
    public static final int ENTITY_INTERACT_FLAG_TARGET_PLAYER = 1 << 2;
    public static final int ENTITY_INTERACT_FLAG_TARGET_LIVING = 1 << 3;
    public static final int ENTITY_INTERACT_FLAG_TARGET_TAMED = 1 << 4;
    public static final int ENTITY_INTERACT_FLAG_HAS_HIT_POS = 1 << 5;
    public static final int ENTITY_INTERACT_FLAG_MASK = (1 << 6) - 1;

    /** Exact wire size of one {@code EntityDetails} payload ({@code 72 B}). */
    public static final int ENTITY_DETAILS_BYTES = 72;
    public static final int ED_FLAG_LIVING = 1;
    public static final int ED_FLAG_MOB = 1 << 1;
    public static final int ED_FLAG_TAMABLE = 1 << 2;
    public static final int ED_FLAG_TAMED = 1 << 3;
    public static final int ED_FLAG_AGEABLE = 1 << 4;
    public static final int ED_FLAG_BABY = 1 << 5;
    public static final int ED_FLAG_HAS_OWNER = 1 << 6;
    public static final int ED_FLAG_HAS_HORSE_STATS = 1 << 7;
    public static final int ED_FLAG_IS_ITEM_FRAME = 1 << 8;
    public static final int ED_FLAG_HAS_COLLAR = 1 << 9;
    public static final int ED_FLAG_IS_PLAYER = 1 << 10;
    public static final int ED_FLAG_SPECTATOR = 1 << 11;

    /** Exact wire size of one {@code EntityEffect} entry ({@code 20 B}). */
    public static final int ENTITY_EFFECT_BYTES = 20;
    /** Maximum active effects returned by {@code WorldRead.entity_effects}. */
    public static final int ENTITY_MAX_EFFECTS = 64;
    public static final int ENTITY_EFFECT_FLAG_BENEFICIAL = 1;
    public static final int ENTITY_EFFECT_FLAG_AMBIENT = 1 << 1;
    public static final int ENTITY_EFFECT_FLAG_VISIBLE = 1 << 2;
    public static final int ENTITY_EFFECT_FLAG_SHOW_ICON = 1 << 3;

    /** Exact wire size of one {@code BlockSounds} payload ({@code 48 B}). */
    public static final int BLOCK_SOUNDS_BYTES = 48;
    /** Maximum UTF-8 bytes returned by {@code WorldRead.entity_display_name}. */
    public static final int ENTITY_DISPLAY_NAME_MAX_BYTES = 512;
    /** Maximum UTF-8 bytes returned by {@code WorldRead.username_for_uuid}. */
    public static final int USERNAME_MAX_BYTES = 64;

    /** Maximum particle count per {@code WorldWrite.spawn_particle} call. */
    public static final int PARTICLE_MAX_COUNT = 1024;
    /** {@code spawn_particle} flag bit 0: emit {@code ItemParticleOption} using {@code extra} as {@code item_hash}. */
    public static final int PARTICLE_FLAG_ITEM = 1;
    /** {@code spawn_particle} flag bit 1: set {@code overrideLimiter} and {@code alwaysShow}. */
    public static final int PARTICLE_FLAG_FORCE = 1 << 1;
    /** Bitmask of all valid {@code PARTICLE_FLAG_*} bits. */
    public static final int PARTICLE_FLAG_MASK = PARTICLE_FLAG_ITEM | PARTICLE_FLAG_FORCE;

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

    /** Encodes an 88-byte {@code LivingDeathEvent} into {@code dst} at {@code off}. */
    public static int encodeLivingDeathEvent(
        byte[] dst,
        int off,
        int kind,
        int flags,
        int dim,
        int fromDim,
        int playerId,
        int oldPlayerId,
        long entityId,
        long attackerId,
        long directId,
        long damageTypeHash,
        long entityTypeHash,
        double x,
        double y,
        double z
    ) {
        if (dst == null || off < 0 || dst.length - off < LIVING_DEATH_EVENT_BYTES
            || kind < LIVING_DEATH_EV_TOTEM_CHECK || kind > LIVING_DEATH_EV_RESPAWN) {
            return 0;
        }
        dst[off] = (byte) kind;
        dst[off + 1] = 0;
        PlayerOpsCodec.putLe16(dst, off + 2, 0);
        PlayerOpsCodec.putLe32(dst, off + 4, flags & LIVING_DEATH_FLAG_MASK);
        PlayerOpsCodec.putLe32(dst, off + 8, dim);
        PlayerOpsCodec.putLe32(dst, off + 12, fromDim);
        PlayerOpsCodec.putLe32(dst, off + 16, playerId);
        PlayerOpsCodec.putLe32(dst, off + 20, oldPlayerId);
        PlayerOpsCodec.putLe64(dst, off + 24, entityId);
        PlayerOpsCodec.putLe64(dst, off + 32, attackerId);
        PlayerOpsCodec.putLe64(dst, off + 40, directId);
        PlayerOpsCodec.putLe64(dst, off + 48, damageTypeHash);
        PlayerOpsCodec.putLe64(dst, off + 56, entityTypeHash);
        PlayerOpsCodec.putLe64(dst, off + 64, Double.doubleToRawLongBits(Double.isFinite(x) ? x : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 72, Double.doubleToRawLongBits(Double.isFinite(y) ? y : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 80, Double.doubleToRawLongBits(Double.isFinite(z) ? z : 0.0));
        return LIVING_DEATH_EVENT_BYTES;
    }

    /** Encodes a 72-byte {@code EntityInteractEvent} into {@code dst} at {@code off}. */
    public static int encodeEntityInteractEvent(
        byte[] dst,
        int off,
        int kind,
        int hand,
        int flags,
        int dim,
        int playerId,
        long targetId,
        long targetTypeHash,
        long itemHash,
        int itemMetaId,
        int itemCount,
        double hitX,
        double hitY,
        double hitZ
    ) {
        if (dst == null || off < 0 || dst.length - off < ENTITY_INTERACT_EVENT_BYTES
            || kind < ENTITY_INTERACT_EV_INTERACT_ON || kind > ENTITY_INTERACT_EV_ITEM_LIVING) {
            return 0;
        }
        dst[off] = (byte) kind;
        dst[off + 1] = (byte) (hand == 1 ? 1 : 0);
        PlayerOpsCodec.putLe16(dst, off + 2, 0);
        PlayerOpsCodec.putLe32(dst, off + 4, flags & ENTITY_INTERACT_FLAG_MASK);
        PlayerOpsCodec.putLe32(dst, off + 8, dim);
        PlayerOpsCodec.putLe32(dst, off + 12, playerId);
        PlayerOpsCodec.putLe64(dst, off + 16, targetId);
        PlayerOpsCodec.putLe64(dst, off + 24, targetTypeHash);
        PlayerOpsCodec.putLe64(dst, off + 32, itemHash);
        PlayerOpsCodec.putLe32(dst, off + 40, itemMetaId);
        PlayerOpsCodec.putLe32(dst, off + 44, itemCount);
        PlayerOpsCodec.putLe64(dst, off + 48, Double.doubleToRawLongBits(Double.isFinite(hitX) ? hitX : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 56, Double.doubleToRawLongBits(Double.isFinite(hitY) ? hitY : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 64, Double.doubleToRawLongBits(Double.isFinite(hitZ) ? hitZ : 0.0));
        return ENTITY_INTERACT_EVENT_BYTES;
    }
}
