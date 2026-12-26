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
    /** {@code MSE1} payload kind: {@code EntitySpawnEvent} ({@code 48 B}, or {@code 60 B} with spawner block source). */
    public static final int KIND_ENTITY_SPAWN = 4;

    /** Exact wire size of one {@code EntitySpawnEvent} payload ({@code 48 B}). */
    public static final int ENTITY_SPAWN_EVENT_BYTES = 48;
    /** Exact wire size of the optional trailing spawner block position ({@code src_x, src_y, src_z: i32 LE}, {@code 12 B}). */
    public static final int ENTITY_SPAWN_SOURCE_BYTES = 12;
    /** Exact {@code MSE1} payload size of an {@code EntitySpawnEvent} plus trailing spawner block position ({@code 60 B}). */
    public static final int ENTITY_SPAWN_EVENT_WITH_SOURCE_BYTES = ENTITY_SPAWN_EVENT_BYTES + ENTITY_SPAWN_SOURCE_BYTES;
    /** {@code EntitySpawnEvent.kind}: standard spawn check. */
    public static final int SPAWN_KIND_CHECK = 0;
    /** {@code EntitySpawnEvent.kind}: insomnia phantom spawn check. */
    public static final int SPAWN_KIND_PHANTOM = 1;
    /** {@code EntitySpawnEvent.kind}: pillager patrol member spawn check. */
    public static final int SPAWN_KIND_PATROL = 2;
    /** {@code EntitySpawnEvent.kind}: zombie village siege setup check. */
    public static final int SPAWN_KIND_VILLAGE_SIEGE = 3;
    /** {@code EntitySpawnEvent.kind}: post-{@code Mob.finalizeSpawn} notification (non-cancellable). */
    public static final int SPAWN_KIND_FINALIZE = 4;
    public static final int SPAWN_KIND_MAX = 4;
    public static final int SPAWN_REASON_MAX = 18;
    public static final int MOB_CAT_MAX = 7;

    public static final int SPAWN_FLAG_PATROL_LEADER = 1 << 0;
    public static final int SPAWN_FLAG_ALLOWED = 1 << 1;
    public static final int SPAWN_FLAG_CANCELLED = 1 << 2;
    public static final int SPAWN_FLAG_FRIENDLY = 1 << 3;
    public static final int SPAWN_FLAG_PERSISTENT = 1 << 4;
    public static final int SPAWN_FLAG_CHUNK_GEN = 1 << 5;
    public static final int SPAWN_FLAG_HARD = 1 << 6;
    public static final int SPAWN_FLAG_BABY = 1 << 7;
    public static final int SPAWN_FLAGS_MASK = 0xFF;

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
        return encodeEntitySpawnEvent(dst, off, kind, reason, category, flags, dim, playerId, 0, entityTypeHash, x, y, z);
    }

    /** Encodes a 48-byte {@code EntitySpawnEvent} with an explicit {@code padWord} (used for {@link #SPAWN_KIND_FINALIZE}). */
    public static int encodeEntitySpawnEvent(
        byte[] dst,
        int off,
        int kind,
        int reason,
        int category,
        int flags,
        int dim,
        int playerId,
        int padWord,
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
        PlayerOpsCodec.putLe32(dst, off + 12, kind == SPAWN_KIND_FINALIZE ? padWord : 0);
        PlayerOpsCodec.putLe64(dst, off + 16, entityTypeHash);
        PlayerOpsCodec.putLe64(dst, off + 24, Double.doubleToRawLongBits(Double.isFinite(x) ? x : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 32, Double.doubleToRawLongBits(Double.isFinite(y) ? y : 0.0));
        PlayerOpsCodec.putLe64(dst, off + 40, Double.doubleToRawLongBits(Double.isFinite(z) ? z : 0.0));
        return ENTITY_SPAWN_EVENT_BYTES;
    }

    /**
     * Encodes a 48-byte {@code EntitySpawnEvent} followed by a 12-byte little-endian spawner block
     * position ({@code srcX, srcY, srcZ}) into {@code dst} at {@code off}, returning {@code 60} (or
     * {@code 0} when arguments are invalid or {@code dst} is too small). Keeps the 48-byte
     * {@code EntitySpawnEvent} prefix unchanged.
     */
    public static int encodeEntitySpawnEventWithSource(
        byte[] dst,
        int off,
        int kind,
        int reason,
        int category,
        int flags,
        int dim,
        int playerId,
        int padWord,
        long entityTypeHash,
        double x,
        double y,
        double z,
        int srcX,
        int srcY,
        int srcZ
    ) {
        if (dst == null || off < 0 || dst.length - off < ENTITY_SPAWN_EVENT_WITH_SOURCE_BYTES) {
            return 0;
        }
        if (encodeEntitySpawnEvent(
            dst, off, kind, reason, category, flags, dim, playerId, padWord, entityTypeHash, x, y, z) == 0) {
            return 0;
        }
        PlayerOpsCodec.putLe32(dst, off + ENTITY_SPAWN_EVENT_BYTES, srcX);
        PlayerOpsCodec.putLe32(dst, off + ENTITY_SPAWN_EVENT_BYTES + 4, srcY);
        PlayerOpsCodec.putLe32(dst, off + ENTITY_SPAWN_EVENT_BYTES + 8, srcZ);
        return ENTITY_SPAWN_EVENT_WITH_SOURCE_BYTES;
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
    /** Extended {@code EntityDetails} v2 wire size (v1 72 B + {@code type_hash} 8 B + {@code pos} 24 B). */
    public static final int ENTITY_DETAILS_V2_BYTES = 104;
    /** Vanilla {@code ItemEntity.LIFETIME} in ticks ({@code 6000}, 5 minutes at 20 TPS). */
    public static final int ITEM_ENTITY_LIFETIME_TICKS = 6000;
    /** Vanilla {@code ItemEntity.INFINITE_LIFETIME} sentinel ({@code -32768}; never despawns from age). */
    public static final int ITEM_ENTITY_INFINITE_LIFETIME = -32768;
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
    public static final int ED_FLAG_PICKUP_DELAY = 1 << 12;
    public static final int ED_FLAG_IS_PASSENGER = 1 << 13;
    public static final int ED_FLAG_PISTON_IGNORE = 1 << 14;
    public static final int ED_FLAG_USING_ITEM = 1 << 15;
    public static final int ED_FLAG_IN_WATER_OR_RAIN = 1 << 16;
    public static final int ED_FLAG_SHEARABLE = 1 << 17;
    public static final int ED_FLAG_IS_ANIMAL = 1 << 18;
    public static final int ED_FLAG_IS_MINECART = 1 << 19;
    public static final int ED_FLAG_NO_AI = 1 << 20;
    public static final int ED_FLAG_NO_GRAVITY = 1 << 21;
    public static final int ED_FLAG_SILENT = 1 << 22;
    public static final int ED_FLAG_LEASHED = 1 << 23;
    public static final int ED_FLAG_SITTING = 1 << 24;
    public static final int ED_FLAG_AGE_LOCKED = 1 << 25;
    public static final int ED_FLAG_IN_LOVE = 1 << 26;

    /** Exact wire size of one {@code EntityEffect} entry ({@code 20 B}). */
    public static final int ENTITY_EFFECT_BYTES = 20;
    /** Exact wire size of one {@code EntityEffectEx} entry ({@code 40 B}). */
    public static final int ENTITY_EFFECT_EX_BYTES = 40;
    /** Maximum active effects returned by {@code WorldRead.entity_effects} and {@code WorldRead.entity_effects_ex}. */
    public static final int ENTITY_MAX_EFFECTS = 64;
    /** Vanilla {@code MobEffectInstance.INFINITE_DURATION} sentinel ({@code -1}). */
    public static final int ENTITY_EFFECT_INFINITE_DURATION = -1;
    /** Unsigned {@code u64.MAX} sentinel for an unknown {@code EntityEffectEx} elapsed-millisecond value. */
    public static final long ENTITY_EFFECT_ELAPSED_UNKNOWN = -1L;
    public static final int ENTITY_EFFECT_FLAG_BENEFICIAL = 1;
    public static final int ENTITY_EFFECT_FLAG_AMBIENT = 1 << 1;
    public static final int ENTITY_EFFECT_FLAG_VISIBLE = 1 << 2;
    public static final int ENTITY_EFFECT_FLAG_SHOW_ICON = 1 << 3;
    public static final int ENTITY_EFFECT_FLAG_HARMFUL = 1 << 4;
    public static final int ENTITY_EFFECT_FLAG_NEUTRAL = 1 << 5;
    public static final int ENTITY_EFFECT_FLAG_HAS_APPLIED_TIME = 1 << 6;
    public static final int ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME = 1 << 7;
    /** Bitmask of the three mutually exclusive {@code ENTITY_EFFECT_FLAG_*} category bits. */
    public static final int ENTITY_EFFECT_FLAG_CATEGORY_MASK =
        ENTITY_EFFECT_FLAG_BENEFICIAL | ENTITY_EFFECT_FLAG_HARMFUL | ENTITY_EFFECT_FLAG_NEUTRAL;
    /** Bitmask of all valid {@code EntityEffectEx.flags} bits ({@code 0..7}). */
    public static final int ENTITY_EFFECT_EX_FLAG_MASK =
        ENTITY_EFFECT_FLAG_CATEGORY_MASK
            | ENTITY_EFFECT_FLAG_AMBIENT
            | ENTITY_EFFECT_FLAG_VISIBLE
            | ENTITY_EFFECT_FLAG_SHOW_ICON
            | ENTITY_EFFECT_FLAG_HAS_APPLIED_TIME
            | ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME;

    /** Exact wire size of one {@code BlockSounds} payload ({@code 48 B}). */
    public static final int BLOCK_SOUNDS_BYTES = 48;
    /** Maximum UTF-8 bytes returned by {@code WorldRead.entity_display_name}. */
    public static final int ENTITY_DISPLAY_NAME_MAX_BYTES = 512;
    /** Maximum UTF-8 bytes returned by {@code WorldRead.username_for_uuid}. */
    public static final int USERNAME_MAX_BYTES = 64;

    /** Maximum UTF-8 byte length of a {@code WorldRead.block_state_prop} property name. */
    public static final int BLOCK_STATE_PROP_NAME_MAX_BYTES = 64;
    /** Maximum UTF-8 byte length of a {@code WorldRead.block_state_prop} property value. */
    public static final int BLOCK_STATE_PROP_VALUE_MAX_BYTES = 128;

    /** Exact wire size of one {@code BeehiveInfo} payload ({@code 4 B}). */
    public static final int BEEHIVE_INFO_BYTES = 4;
    /** {@code BeehiveInfo} wire flag bit 0: {@code BeehiveBlockEntity.isSedated()}. */
    public static final int BEEHIVE_FLAG_SEDATED = 1;

    /** Exact wire size of one {@code AngerInfo} payload ({@code 16 B}). */
    public static final int ANGER_INFO_BYTES = 16;
    /** {@code AngerInfo} wire flag bit 0: {@code NeutralMob.isAngry()}. */
    public static final int ANGER_FLAG_IS_ANGRY = 1;

    /** Exact wire size of one {@code BeeInfo} payload ({@code 28 B}). */
    public static final int BEE_INFO_BYTES = 28;
    /** {@code BeeInfo} wire flag bit 0: {@code Bee.hasNectar()}. */
    public static final int BEE_FLAG_HAS_NECTAR = 1;
    /** {@code BeeInfo} wire flag bit 1: {@code Bee.hasStung()}. */
    public static final int BEE_FLAG_HAS_STUNG = 1 << 1;
    /** {@code BeeInfo} wire flag bit 2: {@code Bee.getHivePos()} is present. */
    public static final int BEE_FLAG_HAS_HIVE = 1 << 2;
    /** {@code BeeInfo} wire flag bit 3: {@code Bee.getSavedFlowerPos()} is present. */
    public static final int BEE_FLAG_HAS_FLOWER = 1 << 3;

    /** Maximum navigation speed modifier for {@code WorldWrite.entity_move_to}. */
    public static final float ENTITY_NAV_MAX_SPEED = 4.0f;
    /** Maximum {@code WorldWrite.entity_move_to} pathfinding calls accepted per server tick. */
    public static final int ENTITY_NAV_MAX_PATHS_PER_TICK = 24;
    /** Maximum absolute X/Z coordinate accepted by mob navigation and look ops. */
    public static final double ENTITY_NAV_MAX_XZ = 30_000_000.0;
    /** Maximum absolute Y coordinate accepted by mob navigation and look ops. */
    public static final double ENTITY_NAV_MAX_Y = 20_000_000.0;
    /** Maximum persistent anger duration in ticks for {@code WorldWrite.entity_set_anger} (1 hour at 20 TPS). */
    public static final int ENTITY_ANGER_MAX_TICKS = 72_000;

    /** Maximum particle count per {@code WorldWrite.spawn_particle} call. */
    public static final int PARTICLE_MAX_COUNT = 1024;
    /** {@code spawn_particle} flag bit 0: emit {@code ItemParticleOption} using {@code extra} as {@code item_hash}. */
    public static final int PARTICLE_FLAG_ITEM = 1;
    /** {@code spawn_particle} flag bit 1: set {@code overrideLimiter} and {@code alwaysShow}. */
    public static final int PARTICLE_FLAG_FORCE = 1 << 1;
    /** {@code spawn_particle} flag bit 2: emit {@code BlockParticleOption(ParticleTypes.BLOCK, state)} with {@code extra = state_id}. */
    public static final int PARTICLE_FLAG_BLOCK = 1 << 2;
    /** Bitmask of all valid {@code PARTICLE_FLAG_*} bits. */
    public static final int PARTICLE_FLAG_MASK = PARTICLE_FLAG_ITEM | PARTICLE_FLAG_FORCE | PARTICLE_FLAG_BLOCK;
    /** Minimum {@code minecraft:dust} scale (matches vanilla {@code ScalableParticleOptionsBase.MIN_SCALE}). */
    public static final float DUST_PARTICLE_MIN_SCALE = 0.01f;
    /** Maximum {@code minecraft:dust} scale (matches vanilla {@code ScalableParticleOptionsBase.MAX_SCALE}). */
    public static final float DUST_PARTICLE_MAX_SCALE = 4.0f;

    /**
     * Decodes the optional {@code minecraft:dust} scale from raw IEEE-754 {@code f32} bits packed
     * into the high 32 bits of {@code extra}. Zero, non-finite, and non-positive values (including
     * {@code -0.0f}) return {@code 1.0f}; positive finite values are clamped to
     * {@code [DUST_PARTICLE_MIN_SCALE, DUST_PARTICLE_MAX_SCALE]}.
     */
    public static float decodeDustScaleBits(int scaleBits) {
        if (scaleBits == 0) {
            return 1.0f;
        }
        float s = Float.intBitsToFloat(scaleBits);
        if (!Float.isFinite(s) || s <= 0.0f) {
            return 1.0f;
        }
        return Math.clamp(s, DUST_PARTICLE_MIN_SCALE, DUST_PARTICLE_MAX_SCALE);
    }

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

    /** Returns {@code true} when {@code (x, y, z)} are finite and within bounded world coordinates. */
    public static boolean isValidNavPos(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
            && Math.abs(x) <= ENTITY_NAV_MAX_XZ
            && Math.abs(z) <= ENTITY_NAV_MAX_XZ
            && Math.abs(y) <= ENTITY_NAV_MAX_Y;
    }

    /** Clamps a finite navigation speed modifier to {@code [0.0f, ENTITY_NAV_MAX_SPEED]}. */
    public static float clampNavSpeed(float speed) {
        if (!Float.isFinite(speed) || speed <= 0.0f) {
            return 0.0f;
        }
        return Math.min(speed, ENTITY_NAV_MAX_SPEED);
    }

    /** Clamps a positive anger duration in ticks to {@code [0, ENTITY_ANGER_MAX_TICKS]}. */
    public static int clampAngerTicks(int ticks) {
        if (ticks <= 0) {
            return 0;
        }
        return Math.min(ticks, ENTITY_ANGER_MAX_TICKS);
    }

    /**
     * Computes remaining {@code NeutralMob} anger ticks from {@code endTime} and {@code gameTime}
     * without signed overflow, matching Minecraft {@code 26.4.1} {@code NeutralMob.isAngry()}.
     */
    public static int remainingAngerTicks(long endTime, long gameTime) {
        if (endTime <= 0L || endTime <= gameTime) {
            return 0;
        }
        long diff = endTime - gameTime;
        return (diff < 0L || diff > Integer.MAX_VALUE) ? Integer.MAX_VALUE : (int) diff;
    }

    /**
     * Maps a {@link HostQueryCodec} {@code EFFECT_CAT_*} code ({@code 0..2}) to its matching
     * {@code ENTITY_EFFECT_FLAG_*} category bit, or {@code 0} when {@code category} is invalid.
     */
    public static int entityEffectCategoryFlag(int category) {
        return switch (category) {
            case HostQueryCodec.EFFECT_CAT_BENEFICIAL -> ENTITY_EFFECT_FLAG_BENEFICIAL;
            case HostQueryCodec.EFFECT_CAT_HARMFUL -> ENTITY_EFFECT_FLAG_HARMFUL;
            case HostQueryCodec.EFFECT_CAT_NEUTRAL -> ENTITY_EFFECT_FLAG_NEUTRAL;
            default -> 0;
        };
    }

    /**
     * Encodes one 40-byte little-endian {@code EntityEffectEx} entry into {@code dst[off..off+40)}:
     * {@code effect_hash:u64 @ 0, amplifier:i32 @ 8, duration_ticks:i32 @ 12, flags:u32 @ 16,
     * category:u8 @ 20, pad:u8[3]=0 @ 21..23, applied_elapsed_ms:u64 @ 24, updated_elapsed_ms:u64 @ 32}.
     *
     * <p>Rejects invalid bounds, unknown flag bits, invalid {@code category}, mismatched category
     * flag bits, or mismatched {@code HAS_*_TIME} vs {@link #ENTITY_EFFECT_ELAPSED_UNKNOWN} by
     * returning {@code -1} without mutating {@code dst}.
     */
    public static int encodeEntityEffectEx(
        byte[] dst,
        int off,
        int cap,
        long effectHash,
        int amplifier,
        int durationTicks,
        int flags,
        byte category,
        long appliedElapsedMs,
        long updatedElapsedMs
    ) {
        if (dst == null || off < 0 || cap < ENTITY_EFFECT_EX_BYTES || off > dst.length - cap) {
            return -1;
        }
        int catFlag = entityEffectCategoryFlag(category & 0xFF);
        if (catFlag == 0
            || (flags & ~ENTITY_EFFECT_EX_FLAG_MASK) != 0
            || (flags & ENTITY_EFFECT_FLAG_CATEGORY_MASK) != catFlag) {
            return -1;
        }
        boolean hasApplied = (flags & ENTITY_EFFECT_FLAG_HAS_APPLIED_TIME) != 0;
        boolean hasUpdated = (flags & ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME) != 0;
        if (hasApplied != (appliedElapsedMs != ENTITY_EFFECT_ELAPSED_UNKNOWN)
            || hasUpdated != (updatedElapsedMs != ENTITY_EFFECT_ELAPSED_UNKNOWN)) {
            return -1;
        }
        PlayerOpsCodec.putLe64(dst, off, effectHash);
        PlayerOpsCodec.putLe32(dst, off + 8, amplifier);
        PlayerOpsCodec.putLe32(dst, off + 12, durationTicks);
        PlayerOpsCodec.putLe32(dst, off + 16, flags);
        dst[off + 20] = category;
        dst[off + 21] = 0;
        dst[off + 22] = 0;
        dst[off + 23] = 0;
        PlayerOpsCodec.putLe64(dst, off + 24, appliedElapsedMs);
        PlayerOpsCodec.putLe64(dst, off + 32, updatedElapsedMs);
        return ENTITY_EFFECT_EX_BYTES;
    }

    /** Encodes a 4-byte little-endian {@code BeehiveInfo} into {@code dst} at {@code off}. */
    public static int encodeBeehiveInfo(byte[] dst, int off, int occupantCount, int honeyLevel, boolean sedated) {
        if (dst == null || off < 0 || dst.length - off < BEEHIVE_INFO_BYTES) {
            return 0;
        }
        dst[off] = (byte) Math.max(0, Math.min(255, occupantCount));
        dst[off + 1] = (byte) Math.max(0, Math.min(255, honeyLevel));
        dst[off + 2] = (byte) (sedated ? BEEHIVE_FLAG_SEDATED : 0);
        dst[off + 3] = 0;
        return BEEHIVE_INFO_BYTES;
    }

    /** Encodes a 16-byte little-endian {@code AngerInfo} into {@code dst} at {@code off}. */
    public static int encodeAngerInfo(byte[] dst, int off, boolean angry, int remainingTicks, long targetBits) {
        if (dst == null || off < 0 || dst.length - off < ANGER_INFO_BYTES) {
            return 0;
        }
        PlayerOpsCodec.putLe32(dst, off, angry ? ANGER_FLAG_IS_ANGRY : 0);
        PlayerOpsCodec.putLe32(dst, off + 4, Math.max(0, remainingTicks));
        PlayerOpsCodec.putLe64(dst, off + 8, targetBits);
        return ANGER_INFO_BYTES;
    }

    /** Encodes a 28-byte little-endian {@code BeeInfo} into {@code dst} at {@code off}. */
    public static int encodeBeeInfo(
        byte[] dst,
        int off,
        boolean hasNectar,
        boolean hasStung,
        boolean hasHive,
        int hiveX,
        int hiveY,
        int hiveZ,
        boolean hasFlower,
        int flowerX,
        int flowerY,
        int flowerZ
    ) {
        if (dst == null || off < 0 || dst.length - off < BEE_INFO_BYTES) {
            return 0;
        }
        int flags = 0;
        if (hasNectar) flags |= BEE_FLAG_HAS_NECTAR;
        if (hasStung) flags |= BEE_FLAG_HAS_STUNG;
        if (hasHive) flags |= BEE_FLAG_HAS_HIVE;
        if (hasFlower) flags |= BEE_FLAG_HAS_FLOWER;
        PlayerOpsCodec.putLe32(dst, off, flags);
        PlayerOpsCodec.putLe32(dst, off + 4, hasHive ? hiveX : 0);
        PlayerOpsCodec.putLe32(dst, off + 8, hasHive ? hiveY : 0);
        PlayerOpsCodec.putLe32(dst, off + 12, hasHive ? hiveZ : 0);
        PlayerOpsCodec.putLe32(dst, off + 16, hasFlower ? flowerX : 0);
        PlayerOpsCodec.putLe32(dst, off + 20, hasFlower ? flowerY : 0);
        PlayerOpsCodec.putLe32(dst, off + 24, hasFlower ? flowerZ : 0);
        return BEE_INFO_BYTES;
    }
}
