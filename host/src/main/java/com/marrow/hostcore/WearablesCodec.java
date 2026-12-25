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
    public static final int SYNC_OP_ATTR_END = 313;

    public static boolean isClientSyncOp(int op) {
        return op >= SYNC_OP_CLIENT_BASE && op <= SYNC_OP_CLIENT_END;
    }

    public static boolean isAttrSyncOp(int op) {
        return op >= SYNC_OP_ATTR_BASE && op <= SYNC_OP_ATTR_END;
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
    public static final int TRAIT_MASK = 0xFF;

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