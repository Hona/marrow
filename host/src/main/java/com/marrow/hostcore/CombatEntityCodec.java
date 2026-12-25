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
    /** Server-only validated Minecraft explosion ({@code WorldWrite.explode}). */
    public static final int SYNC_OP_EXPLODE = 502;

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

    // --- WorldWrite.explode (SYNC_OP_EXPLODE = 502) ---
    /** Exact little-endian request length: dim(i32) + x/y/z(f64*3) + power(f32) + flags(u32) + by(u64). */
    public static final int EXPLODE_REQ_BYTES = 44;
    /** Exact little-endian response length: accepted(u8). */
    public static final int EXPLODE_RESP_BYTES = 1;
    /** Flag bit 0: break blocks by blast resistance (respecting {@code mob_griefing} for mob sources). */
    public static final int EXPLODE_BLOCKS = 1 << 0;
    /** Flag bit 1: ignite fires on exposed exploded blocks (suppressed for mob sources when {@code !mob_griefing}). */
    public static final int EXPLODE_FIRE = 1 << 1;
    /** Flag bit 2: when {@link #EXPLODE_BLOCKS} is set, drop broken-block loot without explosion drop decay. */
    public static final int EXPLODE_DROPS = 1 << 2;
    /** Bitmask of all valid {@code EXPLODE_*} flags. */
    public static final int EXPLODE_FLAGS_MASK = EXPLODE_BLOCKS | EXPLODE_FIRE | EXPLODE_DROPS;
    /** Maximum allowed explosion power ({@code 0.0 < power <= EXPLODE_MAX_POWER}). */
    public static final float EXPLODE_MAX_POWER = 32.0f;
    /** Exclusive upper / inclusive negative horizontal world bound (matches {@code Level.MAX_LEVEL_SIZE}). */
    public static final double EXPLODE_MAX_XZ = 30_000_000.0d;
    /** Inclusive vertical magnitude bound (matches {@code Level.MIN_ENTITY_SPAWN_Y}/{@code MAX_ENTITY_SPAWN_Y}). */
    public static final double EXPLODE_MAX_Y = 20_000_000.0d;

    /** Returns {@code true} when {@code (x, y, z, power, flags)} satisfy {@code WorldWrite.explode} bounds. */
    public static boolean isValidExplodeArgs(double x, double y, double z, float power, int flags) {
        return Double.isFinite(x)
            && Double.isFinite(y)
            && Double.isFinite(z)
            && x >= -EXPLODE_MAX_XZ
            && x < EXPLODE_MAX_XZ
            && z >= -EXPLODE_MAX_XZ
            && z < EXPLODE_MAX_XZ
            && y >= -EXPLODE_MAX_Y
            && y <= EXPLODE_MAX_Y
            && Float.isFinite(power)
            && power > 0.0f
            && power <= EXPLODE_MAX_POWER
            && (flags & ~EXPLODE_FLAGS_MASK) == 0;
    }
}
