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
    /** Spawn a custom {@code MENB} projectile from a 128-byte {@code ProjectileSpawnSpec}. */
    public static final int SYNC_OP_SPAWN_PROJECTILE_EX = 503;
    /** Update a live Marrow projectile's state ({@code PROJ_STATE_*}, 48 B). */
    public static final int SYNC_OP_PROJECTILE_SET_STATE = 504;
    /** Query {@code Player.getAttackStrengthScale(adjustTicks)} (8 B -> 4 B float). */
    public static final int SYNC_OP_PLAYER_ATTACK_STRENGTH = 505;
    /** Call {@code Player.startUsingItem(hand)} or {@code stopUsingItem()} (8 B -> 1 B bool). */
    public static final int SYNC_OP_PLAYER_START_USING_ITEM = 506;
    /** Set the custom output stack/costs (or all-zero veto) for the active {@code .AnvilEval} dispatch (24 B -> 1 B bool). */
    public static final int SYNC_OP_ANVIL_SET_RESULT = 507;
    /** Client-only: read the local player's interpolated item-use state (4 B -> 20 B). */
    public static final int SYNC_OP_LOCAL_PLAYER_USE_STATE = 508;
    /** Common: list {@code BuiltInRegistries.POTION} summary records (8 B -> 4 + 32*N B). */
    public static final int SYNC_OP_POTION_LIST = 509;
    /** Common: resolve a potion {@code xxh64} hash to its {@code "ns:path"} ID (8 B -> 4 + len B). */
    public static final int SYNC_OP_POTION_ID = 510;
    /** Server-only: serialize a non-player saveable entity to bounded UTF-8 SNBT (16 B -> 8 + len B). */
    public static final int SYNC_OP_ENTITY_SAVE_NBT = 511;
    /** Server-only: execute bounded extra {@code BlockEntityTicker} ticks (20 B -> 2 B u16). */
    public static final int SYNC_OP_TICK_BLOCK_ENTITY = 512;
    /** Server-only: set/clear per-slot {@code ENT_CTRL_*} entity control flags (20 B -> 1 B bool). */
    public static final int SYNC_OP_ENTITY_SET_FLAGS = 513;
    /** Server-only: set/clear a {@code Mob}'s target and optional timed ignore veto (32 B -> 1 B bool). */
    public static final int SYNC_OP_ENTITY_SET_TARGET = 514;
    /** Server-only: set an entity's air supply clamped to {@code [0, maxAir]} (12 B -> 1 B bool). */
    public static final int SYNC_OP_ENTITY_SET_AIR_SUPPLY = 515;
    /** Server-only: set/clear a per-player, per-position break-speed multiplier (32 B -> 1 B bool). */
    public static final int SYNC_OP_PLAYER_SET_BREAK_SPEED_MULT = 516;
    /** Mutating server-only sync op: {@code WorldWrite.entity_set_size} ({@code 16 B -> 1 B}). */
    public static final int SYNC_OP_ENTITY_SET_SIZE = 517;
    /** Server-only: query {@code LivingEntity.getExperienceReward} (12 B -> 4 B i32). */
    public static final int SYNC_OP_ENTITY_XP_REWARD = 518;
    /** Server-only: match a {@code RecipeType.BREWING} recipe (36 B -> 16 B stack). */
    public static final int SYNC_OP_MATCH_BREWING = 519;
    /** Common: read resolved {@code PotionContents.getAllEffects()} (16 B -> 4 + 20*N B). */
    public static final int SYNC_OP_ITEM_POTION_EFFECTS = 520;
    /** Server-only: query {@code ChunkGenerator.getMobsAt} weighted spawn list (24 B -> 4 + 16*N B). */
    public static final int SYNC_OP_BIOME_MOBS_AT = 521;
    /** Common: read {@code DataComponents.FIREWORKS} summary (12 B -> 12 B). */
    public static final int SYNC_OP_ITEM_FIREWORKS_INFO = 522;
    /** Server-only: invoke {@code Shearable.shear} with optional drop capture (28 B -> 4 + 16*N B). */
    public static final int SYNC_OP_ENTITY_SHEAR = 523;
    /** Server-only: roll a {@code LootTable} ({@code CHEST}/{@code FISHING}/{@code ENTITY}/{@code GIFT}) (72 B -> 4 + 16*N B). */
    public static final int SYNC_OP_ROLL_LOOT_TABLE = 524;
    /** Server-only: roll {@code EnchantmentHelper.enchantItem} (40 B -> 16 B stack). */
    public static final int SYNC_OP_ENCHANT_ITEM_RANDOM = 525;
    /** Server-only: call {@code ServerLevel.destroyBlockProgress} (24 B -> 1 B bool). */
    public static final int SYNC_OP_SET_BLOCK_DESTROY_PROGRESS = 526;
    /** Server-only: call {@code Player.startAutoSpinAttack} (12 B -> 1 B bool). */
    public static final int SYNC_OP_PLAYER_SPIN_ATTACK = 527;

    // --- WorldWrite.roll_loot_table param sets & flags ---
    public static final int LOOT_SET_CHEST = 0;
    public static final int LOOT_SET_FISHING = 1;
    public static final int LOOT_SET_ENTITY = 2;
    public static final int LOOT_SET_GIFT = 3;
    public static final int LOOT_SET_MAX = 3;
    public static final int LOOT_ROLL_AS_PLAYER = 1 << 0;
    public static final int LOOT_ROLL_FLAGS_MASK = LOOT_ROLL_AS_PLAYER;

    // --- WorldRead.biome_mobs_at categories & wire bounds ---
    public static final int MOB_CAT_MONSTER = 0;
    public static final int MOB_CAT_CREATURE = 1;
    public static final int MOB_CAT_AMBIENT = 2;
    public static final int MOB_CAT_AXOLOTLS = 3;
    public static final int MOB_CAT_UNDERGROUND_WATER_CREATURE = 4;
    public static final int MOB_CAT_WATER_CREATURE = 5;
    public static final int MOB_CAT_WATER_AMBIENT = 6;
    public static final int MOB_CAT_MISC = 7;
    public static final int MOB_CAT_MAX = 7;
    public static final int MOB_SPAWN_ENTRY_BYTES = 16;
    public static final int BIOME_MOBS_MAX_OUT = 128;

    // --- Fireworks, enchanting & spin-attack bounds ---
    public static final int FIREWORKS_INFO_BYTES = 12;
    public static final int ENCHANT_LEVEL_MAX = 255;
    public static final int SPIN_ATTACK_MAX_TICKS = 200;
    public static final float SPIN_ATTACK_MAX_DAMAGE = 1024.0f;

    // --- WorldRead.entity_save_nbt flags & bounds ---
    public static final int ENTITY_SAVE_STRIP_UUID = 1 << 0;
    public static final int ENTITY_SAVE_STRIP_POS = 1 << 1;
    public static final int ENTITY_SAVE_STRIP_PASSENGERS = 1 << 2;
    public static final int ENTITY_SAVE_STRIP_INVENTORY = 1 << 3;
    public static final int ENTITY_SAVE_STRIP_EFFECTS = 1 << 4;
    public static final int ENTITY_SAVE_FLAGS_MASK = (1 << 5) - 1;
    public static final int ENTITY_SAVE_SNBT_MAX_BYTES = 65_536;

    // --- WorldWrite.tick_block_entity bounds ---
    public static final int TICK_BE_MAX_PER_CALL = 256;
    public static final int TICK_BE_MAX_PER_SERVER_TICK = 8_192;

    // --- WorldWrite.entity_set_flags bits ---
    public static final int ENT_CTRL_NO_AI = 1 << 0;
    public static final int ENT_CTRL_NO_GRAVITY = 1 << 1;
    public static final int ENT_CTRL_SILENT = 1 << 2;
    public static final int ENT_CTRL_HIDE_BOSS_BAR = 1 << 3;
    public static final int ENT_CTRL_INVISIBLE = 1 << 4;
    public static final int ENT_CTRL_FLAGS_MASK = (1 << 5) - 1;

    // --- WorldWrite.entity_set_target & player_set_break_speed_mult bounds ---
    public static final int ENTITY_TARGET_IGNORE_MAX_TICKS = 72_000;
    public static final int ENTITY_TARGET_IGNORE_MAX_ENTRIES = 16_384;
    public static final float BREAK_SPEED_MULT_MAX = 100_000.0f;

    public static final int PICKUP_KIND_ITEM_ENTITY = 0;
    public static final int PICKUP_KIND_ARROW = 1;
    public static final int ANVIL_SET_RESULT_REQ_BYTES = 24;
    public static final int PLAYER_USE_STATE_BYTES = 20;
    public static final int POTION_INFO_BYTES = 32;
    public static final int POTION_LIST_MAX_BATCH = 128;
    public static final int POTION_ID_MAX_BYTES = 256;
    public static final int POTION_FLAG_HAS_EFFECTS = 1 << 0;
    public static final int POTION_FLAG_HARMFUL = 1 << 1;
    public static final int POTION_FLAG_BENEFICIAL = 1 << 2;
    public static final int POTION_FLAG_INSTANT = 1 << 3;

    public static final int PROJ_SPAWN_SPEC_BYTES = 128;
    public static final int PROJ_SET_STATE_BYTES = 48;
    public static final int SET_INVULN_CMD_BYTES = 20;

    public static final int PROJ_EV_HIT_ENTITY = 0;
    public static final int PROJ_EV_HIT_BLOCK = 1;
    public static final int PROJ_EV_POST_HURT = 2;
    public static final int PROJ_EV_TICK = 3;
    public static final int PROJ_EV_FUSE_EXPIRED = 4;
    public static final int PROJ_EV_RETURNED = 5;

    public static final int PROJ_EV_FLAG_IN_GROUND = 1 << 0;
    public static final int PROJ_EV_FLAG_IN_WATER = 1 << 1;
    public static final int PROJ_EV_FLAG_CRIT = 1 << 2;
    public static final int PROJ_EV_FLAG_RETURNING = 1 << 3;
    public static final int PROJ_EV_FLAG_ON_FIRE = 1 << 4;

    public static final int PROJ_SPAWN_CRIT = 1 << 0;
    public static final int PROJ_SPAWN_NO_PHYSICS = 1 << 1;
    public static final int PROJ_SPAWN_NO_GRAVITY = 1 << 2;
    public static final int PROJ_SPAWN_RETURNING = 1 << 3;
    public static final int PROJ_SPAWN_USE_DEF_DAMAGE = 1 << 4;
    public static final int PROJ_SPAWN_TICK_HOOK = 1 << 5;
    public static final int PROJ_SPAWN_FLAGS_MASK = 0x3F;

    public static final int PROJ_STATE_NO_PHYSICS = 1 << 0;
    public static final int PROJ_STATE_RETURNING = 1 << 1;
    public static final int PROJ_STATE_VELOCITY = 1 << 2;
    public static final int PROJ_STATE_DISCARD = 1 << 3;
    public static final int PROJ_STATE_BOUNCE = 1 << 4;
    public static final int PROJ_STATE_CARRY_ENTITY = 1 << 5;
    public static final int PROJ_STATE_NO_GRAVITY = 1 << 6;
    public static final int PROJ_STATE_CRIT = 1 << 7;
    public static final int PROJ_STATE_IN_GROUND = 1 << 8;
    public static final int PROJ_STATE_MASK = (1 << 9) - 1;

    public static final int USE_HAND_MAIN = 0;
    public static final int USE_HAND_OFF = 1;
    public static final int USE_HAND_STOP = 255;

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
