package com.marrow.hostcore;

/**
 * Shared wire constants and {@code CFG_HOST_SYNC_CALL} opcodes ({@code 500..599}) for entity,
 * combat, cooking, projectile, and brewing operations.
 */
public final class CombatEntityCodec {
    private CombatEntityCodec() {}

    /** Inclusive start of {@link CombatEntityCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int COMBAT_ENTITY_SYNC_OP_BASE = 500;
    /** Inclusive end of {@link CombatEntityCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int COMBAT_ENTITY_SYNC_OP_END = 599;

    /** Server-side single-item cooking recipe lookup ({@code WorldRead.match_cooking}). */
    public static final int SYNC_OP_MATCH_COOKING = 500;
    /** Merge or restore a bounded SNBT {@code DataComponentPatch} on an item's default components. */
    public static final int SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS_SNBT = 501;

    /** Returns {@code true} when {@code op} belongs to {@link CombatEntityCodec}'s server/common range. */
    public static boolean isCombatEntitySyncOp(int op) {
        return op >= COMBAT_ENTITY_SYNC_OP_BASE && op <= COMBAT_ENTITY_SYNC_OP_END;
    }

    // --- WorldRead.match_cooking kinds ---
    public static final int COOKING_SMELTING = 0;
    public static final int COOKING_BLASTING = 1;
    public static final int COOKING_SMOKING = 2;
    public static final int COOKING_CAMPFIRE = 3;
    public static final int COOKING_KIND_MAX = 3;
    public static final int MATCH_COOKING_REQ_BYTES = 20;
    public static final int MATCH_COOKING_RESP_BYTES = 25;

    // --- CMD_EFFECT_SYNC flags (byte +7) ---
    public static final int EFFECT_FLAG_AMBIENT = 1 << 0;
    public static final int EFFECT_FLAG_SHOW_PARTICLES = 1 << 1;
    public static final int EFFECT_FLAG_SHOW_ICON = 1 << 2;
    public static final int EFFECT_FLAG_REPLACE_SHORTER = 1 << 3;
    public static final int EFFECT_FLAG_BYPASS_HURT_TIME = 1 << 4;
    /** When set, {@link #EFFECT_FLAG_SHOW_ICON} is explicit instead of mirroring {@link #EFFECT_FLAG_SHOW_PARTICLES}. */
    public static final int EFFECT_FLAG_EXPLICIT_ICON = 1 << 7;

    // --- Bounds for queued CMD_PLAYER_OP sub-ops 24..27 ---
    public static final int LOOT_TABLE_ID_MAX_BYTES = 256;
    public static final int SET_CONTAINER_LOOT_TABLE_HDR_BYTES = 36;
    public static final int EMIT_GAME_EVENT_BYTES = 52;
    public static final int ENTITY_SET_AABB_BYTES = 64;
    public static final int ENTITY_SET_PICK_ITEM_BYTES = 28;
    public static final double ENTITY_AABB_MAX_EXTENT = 4.0d;
}
