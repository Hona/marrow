package com.marrow.hostcore;

/**
 * Shared wire constants and {@code host_sync_call} opcodes ({@code 300..313}, reserved {@code 300..399}) for Pillar H PR 2:
 * retained 3D bone-attached worn accessories, cosmetic equipment overrides, vanilla screen return,
 * mount inventory screen lookup, live {@code AttributeInstance} modifiers, retained wearable
 * gameplay traits, {@code LivingEntity} equipment writes, custom {@code CriterionTrigger} firing,
 * and {@code .Dispense} result writeback.
 */
public final class WearablesCodec {
    private WearablesCodec() {}

    /** Inclusive start of {@link WearablesCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int WEARABLES_SYNC_OP_BASE = 300;
    /** Inclusive end of {@link WearablesCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int WEARABLES_SYNC_OP_END = 399;

    // --- Client-only sync ops (300..304) ---
    public static final int SYNC_OP_CLIENT_BASE = 300;
    public static final int SYNC_OP_ATTACHMENTS_SET = 300;
    public static final int SYNC_OP_EQUIP_OVERRIDE = 301;
    public static final int SYNC_OP_ATTACHMENTS_CLEAR = 302;
    public static final int SYNC_OP_WEARABLES_CLEAR_SLOT = 303;
    public static final int SYNC_OP_MENU_MOUNT_ENTITY = 304;
    public static final int SYNC_OP_CLIENT_END = 304;

    // --- Server / common sync ops (305..313) ---
    public static final int SYNC_OP_ATTR_BASE = 305;
    public static final int SYNC_OP_ATTR_MOD_SET = 305;
    public static final int SYNC_OP_ATTR_MOD_REMOVE = 306;
    public static final int SYNC_OP_ATTR_VALUE = 307;
    public static final int SYNC_OP_ENTITY_TRAITS_SET = 308;
    public static final int SYNC_OP_ENTITY_EQUIP_SET = 309;
    public static final int SYNC_OP_ENTITY_EQUIP_MASK = 310;
    public static final int SYNC_OP_TRIGGER_CRITERION = 311;
    public static final int SYNC_OP_ATTRS_CLEAR_SLOT = 312;
    public static final int SYNC_OP_DISPENSE_SET_RESULT = 313;
    public static final int SYNC_OP_ENTITY_TRAIT_SCALAR_SET = 314;
    public static final int SYNC_OP_ATTR_END = 314;

    // --- Client-only held-item tint sync op (315) ---
    /** Client-only: set or clear one mod slot's multiplicative held-item tint ({@code Gpu.held_item_tint_set}). */
    public static final int SYNC_OP_HELD_ITEM_TINT_SET = 315;

    // --- Server / common attribute base-value read (316) ---
    /** Read-only (server/common): read an entity's unmodified {@code AttributeMap.getBaseValue} ({@code WorldRead.entity_attr_base_value}). */
    public static final int SYNC_OP_ATTR_BASE_VALUE = 316;

    /** Reserved S2C-only host channel replicating merged entity traits and movement/use scalars to remote clients. */
    public static final String CHANNEL_TRAITS = "marrow:traits";
    /** {@code xxh64("marrow:traits", 0)} used to block spoofed mod frames. */
    public static final long CHANNEL_TRAITS_HASH = Xxh64.hash(CHANNEL_TRAITS);
    /** Little-endian {@code "MTR1"} magic for {@link #CHANNEL_TRAITS} S2C packets. */
    public static final int MTR1_MAGIC = 0x3152_544D;
    public static final int MTR1_VERSION = 1;
    public static final int MTR1_FLAG_CLEAR = 1;
    public static final int MTR1_FLAG_BREAK_POS = 1 << 1;
    public static final int MTR1_CLEAR_BYTES = 12;
    public static final int MTR1_BREAK_POS_BYTES = 36;
    /** Prior {@code MTR1} set-frame length (before trailing {@code breakSpeedMult} float at +40). */
    public static final int MTR1_SET_BYTES_V1 = 40;
    /** Prior {@code MTR1} set-frame length (with {@code breakSpeedMult} at +40, before +44..+56). */
    public static final int MTR1_SET_BYTES_V2 = 44;
    public static final int MTR1_SET_BYTES = 56;

    public static boolean isClientSyncOp(int op) {
        return (op >= SYNC_OP_CLIENT_BASE && op <= SYNC_OP_CLIENT_END)
            || op == SYNC_OP_HELD_ITEM_TINT_SET;
    }

    public static boolean isAttrSyncOp(int op) {
        return (op >= SYNC_OP_ATTR_BASE && op <= SYNC_OP_ATTR_END)
            || op == SYNC_OP_ATTR_BASE_VALUE;
    }

    // --- EntityAttachment wire layout (56 bytes LE) ---
    public static final int ATTACHMENT_BYTES = 56;
    public static final int MAX_ATTACHMENTS_PER_ENTITY_MOD = 32;
    public static final int MAX_TRACKED_ENTITIES = 4096;

    public static final int BONE_ROOT = 0;
    public static final int BONE_HEAD = 1;
    public static final int BONE_BODY = 2;
    public static final int BONE_RIGHT_ARM = 3;
    public static final int BONE_LEFT_ARM = 4;
    public static final int BONE_RIGHT_LEG = 5;
    public static final int BONE_LEFT_LEG = 6;
    public static final int BONE_MAX = 6;

    public static final int ATTACH_KIND_ITEM = 0;
    public static final int ATTACH_KIND_WINGS = 2;
    public static final int ATTACH_KIND_HEAD_BANNER = 3;

    public static final int ATTACH_FLAG_FIRST_PERSON_ARM = 1 << 0;
    public static final int ATTACH_FLAG_HIDE_CAPE = 1 << 1;
    public static final int ATTACH_FLAG_FULLBRIGHT = 1 << 2;
    public static final int ATTACH_FLAG_SLIM_ONLY = 1 << 3;
    public static final int ATTACH_FLAG_WIDE_ONLY = 1 << 4;
    public static final int ATTACH_FLAG_HURT_OVERLAY = 1 << 5;
    public static final int ATTACH_FLAG_MASK = 0x3F;

    public static final int DISPLAY_CTX_MAX = 9;

    // --- Cosmetic equipment override modes (slots match ENTITY_ARMOR_FEET..ENTITY_SADDLE = 2..7) ---
    public static final int EQUIP_OVERRIDE_CLEAR = 0;
    public static final int EQUIP_OVERRIDE_HIDE = 1;
    public static final int EQUIP_OVERRIDE_REPLACE = 2;

    public static final int EQUIP_SLOT_MAINHAND = 0;
    public static final int EQUIP_SLOT_OFFHAND = 1;
    public static final int EQUIP_SLOT_FEET = 2;
    public static final int EQUIP_SLOT_LEGS = 3;
    public static final int EQUIP_SLOT_CHEST = 4;
    public static final int EQUIP_SLOT_HEAD = 5;
    public static final int EQUIP_SLOT_BODY = 6;
    public static final int EQUIP_SLOT_SADDLE = 7;
    public static final int EQUIP_SLOT_COUNT = 8;

    // --- Held-item tint overrides (Gpu.held_item_tint_set, SYNC_OP_HELD_ITEM_TINT_SET = 315) ---
    /** Maximum valid mod slot count matching {@code BMOD_MAX_MOD_SLOTS}. */
    public static final int MAX_MOD_SLOTS = 1024;
    /** Exact LE byte size of {@link #SYNC_OP_HELD_ITEM_TINT_SET}: {@code modSlot(4) + entity(8) + hand(1) + pad(3) + rgba(4)}. */
    public static final int HELD_ITEM_TINT_REQ_BYTES = 20;
    /** Hand discriminant for main hand ({@code HAND_MAIN}). */
    public static final int HELD_ITEM_TINT_HAND_MAIN = 0;
    /** Hand discriminant for off hand ({@code HAND_OFF}). */
    public static final int HELD_ITEM_TINT_HAND_OFF = 1;
    /** Clear sentinel ({@code 0}, matching {@code Gpu.set_block_tint_batch}). */
    public static final int HELD_ITEM_TINT_CLEAR = 0;
    /** Opaque white multiplicative identity ({@code 0xFFFFFFFF}, also clears the calling slot's tint). */
    public static final int HELD_ITEM_TINT_IDENTITY = 0xFFFF_FFFF;
    /** Maximum active {@code (entity, hand)} held-item tint entries per mod slot. */
    public static final int HELD_ITEM_TINT_MAX_PER_SLOT = 512;
    /** Maximum active {@code (modSlot, entity, hand)} held-item tint entries across all mod slots. */
    public static final int HELD_ITEM_TINT_MAX_GLOBAL = 4096;

    /** Returns {@code true} when {@code rgba} clears the calling slot's held-item tint ({@code 0} or {@code 0xFFFFFFFF}). */
    public static boolean isHeldItemTintClear(int rgba) {
        return rgba == HELD_ITEM_TINT_CLEAR || rgba == HELD_ITEM_TINT_IDENTITY;
    }

    // --- AttributeModifier operations ---
    public static final int ATTR_OP_ADD_VALUE = 0;
    public static final int ATTR_OP_ADD_MULTIPLIED_BASE = 1;
    public static final int ATTR_OP_ADD_MULTIPLIED_TOTAL = 2;
    public static final int ATTR_OP_MAX = 2;
    public static final int MAX_ID_BYTES = 256;
    public static final int MAX_TAG_BYTES = 256;
    public static final int MAX_MODIFIERS_PER_SLOT = 4096;

    // --- Retained wearable entity trait bits ---
    public static final int TRAIT_PIGLIN_SAFE = 1 << 0;
    public static final int TRAIT_DENY_PIGLIN = 1 << 1;
    public static final int TRAIT_WALK_ON_SNOW = 1 << 2;
    public static final int TRAIT_DENY_SNOW = 1 << 3;
    public static final int TRAIT_NO_FREEZE = 1 << 4;
    public static final int TRAIT_FORCE_FREEZE = 1 << 5;
    public static final int TRAIT_GAZE_DISGUISED = 1 << 6;
    public static final int TRAIT_CAN_GLIDE = 1 << 7;
    public static final int TRAIT_WALK_ON_WATER = 1 << 8;
    public static final int TRAIT_WALK_ON_LAVA = 1 << 9;
    public static final int TRAIT_WALK_ON_ALL_FLUIDS = 1 << 10;
    public static final int TRAIT_SWIM_IN_AIR = 1 << 11;
    public static final int TRAIT_SINK_IN_WATER = 1 << 12;
    public static final int TRAIT_NO_RAIN = 1 << 13;
    public static final int TRAIT_ALLOW_FLOATING = 1 << 14;
    public static final int TRAIT_HIDE_EFFECT_PARTICLES = 1 << 15;
    public static final int TRAIT_REPEL_CREEPERS = 1 << 16;
    public static final int TRAIT_REPEL_PHANTOMS = 1 << 17;
    public static final int TRAIT_NO_WATER_MINE_PENALTY = 1 << 18;
    public static final int TRAIT_PHASE_WALLS = 1 << 19;
    public static final int TRAIT_NO_AIR_MINE_PENALTY = 1 << 20;
    public static final int TRAIT_FLUID_WALK_MASK =
        TRAIT_WALK_ON_WATER | TRAIT_WALK_ON_LAVA | TRAIT_WALK_ON_ALL_FLUIDS;
    public static final int TRAIT_MASK = (1 << 21) - 1;

    // --- Retained per-entity wearable stat scalars (WorldWrite.entity_set_trait_scalar) ---
    public static final int TRAIT_STAT_SWIM_SPEED_MULT = 1;
    public static final int TRAIT_STAT_ICE_SLIP_RESISTANCE = 2;
    public static final int TRAIT_STAT_EATING_SPEED_MULT = 3;
    public static final int TRAIT_STAT_DRINKING_SPEED_MULT = 4;
    public static final int TRAIT_STAT_BONUS_INVULN_TICKS = 5;
    public static final int TRAIT_STAT_VILLAGER_REPUTATION = 6;
    public static final int TRAIT_STAT_FISHING_LUCK = 7;
    public static final int TRAIT_STAT_FISHING_LURE = 8;
    public static final int TRAIT_STAT_XP_DROP_MULT = 9;
    public static final int TRAIT_STAT_BASE_HARVEST_TIER = 10;
    public static final int TRAIT_STAT_NIGHT_VISION_SCALE = 11;
    public static final int TRAIT_STAT_MOB_DETECT_RANGE_MULT = 12;
    public static final int TRAIT_STAT_BREAK_SPEED_MULT = 13;
    public static final int TRAIT_STAT_USE_ITEM_SPEED_MULT = 14;
    public static final int TRAIT_STAT_BOUNCY = 15;
    public static final int TRAIT_STAT_JUMP_COUNT = 16;
    public static final int TRAIT_STAT_PROTECTION_CAP = 17;
    public static final int TRAIT_STAT_CRITICAL_DAMAGE_MULT = 18;
    public static final int TRAIT_STAT_KNOCKBACK_MULT = 19;
    public static final int TRAIT_STAT_GOOD_EFFECT_DURATION_MULT = 20;
    public static final int TRAIT_STAT_BAD_EFFECT_DURATION_MULT = 21;
    public static final int TRAIT_STAT_MAX = 21;

    /** Returns the neutral default value for {@code stat} ({@code 1.0f} for multiplicative stats, {@code 0.0f} otherwise). */
    public static float traitStatDefault(int stat) {
        return switch (stat) {
            case TRAIT_STAT_SWIM_SPEED_MULT,
                 TRAIT_STAT_EATING_SPEED_MULT,
                 TRAIT_STAT_DRINKING_SPEED_MULT,
                 TRAIT_STAT_XP_DROP_MULT,
                 TRAIT_STAT_MOB_DETECT_RANGE_MULT,
                 TRAIT_STAT_BREAK_SPEED_MULT,
                 TRAIT_STAT_USE_ITEM_SPEED_MULT,
                 TRAIT_STAT_CRITICAL_DAMAGE_MULT,
                 TRAIT_STAT_KNOCKBACK_MULT,
                 TRAIT_STAT_GOOD_EFFECT_DURATION_MULT,
                 TRAIT_STAT_BAD_EFFECT_DURATION_MULT -> 1.0f;
            default -> 0.0f;
        };
    }

    /** Returns {@code true} when {@code channel} is the reserved {@link #CHANNEL_TRAITS} channel. */
    public static boolean isReservedChannel(String channel) {
        return CHANNEL_TRAITS.equals(channel);
    }

    /** Returns {@code true} when {@code chanHash} matches {@link #CHANNEL_TRAITS_HASH}. */
    public static boolean isReservedChannelHash(long chanHash) {
        return chanHash == CHANNEL_TRAITS_HASH;
    }

    public static int le16u(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    public static short le16s(byte[] b, int off) {
        return (short) le16u(b, off);
    }

    public static int le32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    public static long le64(byte[] b, int off) {
        return Integer.toUnsignedLong(le32(b, off)) | (Integer.toUnsignedLong(le32(b, off + 4)) << 32);
    }

    public static void putLe32(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16);
        b[off + 3] = (byte) (v >>> 24);
    }

    public static void putLe64(byte[] b, int off, long v) {
        putLe32(b, off, (int) v);
        putLe32(b, off + 4, (int) (v >>> 32));
    }
}