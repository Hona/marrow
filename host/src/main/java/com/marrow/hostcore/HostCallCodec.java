package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared binary codecs and constants for {@code MBX1} v1 extended block metadata,
 * the 16-byte {@code EventHit} mailbox, the 16 KiB {@code MLM1} v1
 * {@code HOOK_LOOT_MODIFY} mailbox, {@code CMD_DROP_BLOCK_LOOT}, and synchronous
 * FFM {@code host_call} opcodes.
 */
public final class HostCallCodec {
    private HostCallCodec() {}

    // --- Canonical CFG_HOST_SYNC_CALL (marrow.host_sync_call) reserved opcode ranges ---
    // Internal runtime (marrow.dll) <-> host (marrow-agent-core.jar) IDs, NOT mod-facing OP_*.
    // Enforced across Java and Blood by SyncOpRegistryTest; keep ranges strictly disjoint:
    //   1..49    PlayerOpsCodec     (1..2 player ops, 3..6 XP orb/entity data, 7..12 entity inspect, 13..19 bee/nav/anger, 20..30 world/SNBT/item/shape/menu/container/team ops, 31 open menu, 32 spawn entity NBT, 33 player set game mode, 34 entity eye height, 35 player use block, 36 player respawn, 37 villager info, 38 villager restock, 39 entity effects ex, 40 entity drop timer, 41 entity block state, 42 zombie villager converting, 43 zombie villager conversion ticks, 44 entity pose info, 45 copper golem weather state, 46 copper golem is waxed; 47..49 reserved)
    //   50..99   PublishedSlotTable (50..54 published container slots; 55..99 reserved)
    //   100..199 HostCallCodec      (101..103 block ops, 104..113 port/BE ops, 114..119 craft/block extras, 120..122 RWE1 redstone wire, 123..129 BE NBT/builder ops/enchant filter, 130..133 collision policy/blast res/slot clear, 134..142 server automation/fluids, 143..144 comparator/block flag override, 145..150 crop/item-query/stonecutting ops, 151 dynamic block shape, 152..154 custom features, 155..163 telemetry/inspect/fluid info, 164 entity carrier, 165..168 animal breeding/explosion detonate, 169 chunk block entities, 170 entity bind home, 171 block type collision policy, 172 entity set age, 173 chunk ticket, 174 entity play ambient sound, 175 container name, 176 entity panic, 177 block lid set, 178 campfire info, 179 block destroy info, 180 sign is waxed, 181 trial spawner cooldown ticks; 182..199 reserved)
    //   200..299 DebugScreenCodec   (200..210 client-only F3 debug screen & options, 211..212 clipboard, 213..214 chat input; 215..299 reserved)
    //   300..399 WearablesCodec     (300..304 client wearables/mount, 305..314 attrs/traits/equip/trigger/dispense/trait-scalar, 315 client held-item tint, 316 attr base value; 317..399 reserved)
    //   400..499 ClientVfxCodec     (400..409 client particles/filter/tint/events/weather/wind, 410..413 heightmap/climate/visual/item-attr, 414..418 client world-block/block-scene, 419 client particle wind field, 420 client weather lean, 421 block tint batch, 422 world entity draw, 423 entity glow overrides, 424 client entity events, 425 client sound events, 426 entity age ticks, 427 entity hidden overrides, 428 sky override; 429..499 reserved)
    //   500..599 CombatEntityCodec  (500..510 cooking/default-snbt/explode/projectiles/attack-strength/start-use/anvil/use-state/potions, 511..516 entity-save-nbt/tick-be/entity-flags/entity-target/air-supply/break-speed-mult, 517 entity-set-size, 518..527 xp-reward/brewing/potion-effects/biome-mobs/fireworks/shear/roll-loot/enchant-random/destroy-progress/spin-attack; 528..599 reserved for entity/combat/projectile/brewing ops)
    //   600..699 ClientMediaCodec   (600..611 client media/capture/canvas/potion tint/narrate/drop-held; 650..651 lectern get/set; rest reserved)
    //   700..799 WorldGenCodec      (700..706 staged chunk-gen, column sampling, structure refs, world spawn, staged reads/loot/spawner, 707 set biome, 708 set sign text, 709 structures at; 710..799 reserved)
    //   800..899 Command ops        (CommandResults 800..804 exec_cmd_req reserve/release/take/clear-slot/clear-all, CommandSuggestions 805..808 set/clear-slot/clear-all/clear-server; 809..899 reserved)
    //   900+     Unassigned (allocate a new 100-wide block here before adding constants)
    public static final int HC_BLOCK_OPS_BASE = 100;
    public static final int HC_BLOCK_OPS_END = 199;
    public static final int HC_BLOCK_PLACEMENT_STATE = 101;
    public static final int HC_PLACE_BLOCK_AS = 102;
    public static final int HC_BLOCK_TOOL_CHECK = 103;
    public static final int HC_PORT_INFO = 104;
    public static final int HC_CONTAINER_INFO = 105;
    public static final int HC_CONTAINER_SLOT_GET = 106;
    public static final int HC_CONTAINER_SLOT_NAME = 107;
    public static final int HC_BLOCK_ENTITY_INFO = 108;
    public static final int HC_BEACON_LEVEL = 109;
    public static final int HC_REDSTONE_SIGNAL = 110;
    public static final int HC_STORAGE_TRANSFER_EX = 111;
    public static final int HC_REDSTONE_SET_SIDED = 112;
    public static final int HC_MOD_ITEM_PORT_MARK = 113;
    public static final int HC_MATCH_CRAFTING = 114;
    public static final int HC_APPLY_BONEMEAL = 115;
    public static final int HC_SET_BLOCK_MINING = 116;
    public static final int HC_SET_BLOCK_FLAGS = 117;
    public static final int HC_LEVEL_EVENT = 118;
    public static final int HC_SET_BLOCK_IMITATE = 119;
    public static final int HC_REDSTONE_WIRE_PROBE_BOX = 120;
    public static final int HC_REDSTONE_WIRE_PROBE_BATCH = 121;
    public static final int HC_REDSTONE_WIRE_SET_MODE = 122;
    public static final int HC_BLOCK_ENTITY_NBT_GET = 123;
    public static final int HC_BLOCK_ENTITY_NBT_SET = 124;
    public static final int HC_BLOCK_CAN_SURVIVE = 125;
    public static final int HC_BLOCK_STATE_TRANSFORM = 126;
    public static final int HC_BLOCK_UPDATE_SHAPE = 127;
    public static final int HC_ROLL_BLOCK_LOOT = 128;
    public static final int HC_ITEM_SET_ENCHANT_FILTER = 129;
    public static final int HC_SET_COLLISION_POLICY = 130;
    public static final int HC_SET_BLOCK_COLLISION_POLICY = 131;
    public static final int HC_SET_BLOCK_BLAST_RESISTANCE = 132;
    public static final int HC_BLOCK_POLICY_CLEAR_SLOT = 133;
    public static final int HC_BLOCK_TOOL_CHECK_FOR = 134;
    public static final int HC_FLUID_TO_BLOCK = 135;
    public static final int HC_SYNTHETIC_PLAYER_ACT = 136;
    public static final int HC_APPLY_DAMAGE_EX = 137;
    public static final int HC_PLAYER_ENDER_CHEST_TRANSFER = 138;
    public static final int HC_BLOCK_SPAWN_AFTER_BREAK = 139;
    public static final int HC_ENTITY_TELEPORT = 140;
    public static final int HC_FLUID_PICKUP_BLOCK = 141;
    public static final int HC_FLUID_PLACE_BLOCK = 142;
    public static final int HC_COMPARATOR_SIGNAL = 143;
    public static final int HC_SET_BLOCK_FLAG_OVERRIDE = 144;
    public static final int HC_ITEM_FUEL_INFO = 145;
    public static final int HC_ENCHANTMENT_CHECK = 146;
    public static final int HC_ITEM_CRAFT_PROPS = 147;
    public static final int HC_MATCH_STONECUTTING = 148;
    public static final int HC_RANDOM_TICK_BLOCK = 149;
    public static final int HC_APPLY_BONEMEAL_EX = 150;
    public static final int HC_SET_BLOCK_SHAPE = 151;
    public static final int HC_FEATURE_GET_BLOCK = 152;
    public static final int HC_FEATURE_SET_BLOCK = 153;
    public static final int HC_PLACE_FEATURE = 154;

    // --- Per-position dynamic multi-AABB block shapes (HC_SET_BLOCK_SHAPE / MBS1_BLOCK_SHAPE_SET) ---
    public static final int BLOCK_SHAPE_CH_OUTLINE = 1 << 0;
    public static final int BLOCK_SHAPE_CH_COLLISION = 1 << 1;
    public static final int BLOCK_SHAPE_CH_RAYCAST = 1 << 2;
    public static final int BLOCK_SHAPE_CH_ALL =
        BLOCK_SHAPE_CH_OUTLINE | BLOCK_SHAPE_CH_COLLISION | BLOCK_SHAPE_CH_RAYCAST;
    public static final int BLOCK_SHAPE_CH_MASK = BLOCK_SHAPE_CH_ALL;
    public static final int BLOCK_SHAPE_BOX_BYTES = 12;
    public static final int BLOCK_SHAPE_MAX_BOXES = 32;
    public static final int BLOCK_SHAPE_MIN_COORD = -32;
    public static final int BLOCK_SHAPE_MAX_COORD = 96;
    public static final int BLOCK_SHAPE_MAX_ENTRIES = 65_536;

    public static final int HC_ANIMAL_CAN_BREED_WITH = 165;
    public static final int HC_ANIMAL_SET_IN_LOVE = 166;
    public static final int HC_EXPLOSION_TARGETS = 167;
    public static final int HC_EXPLOSION_REMOVE = 168;

    // --- .ExplosionDetonate constants ---
    public static final int EXPLOSION_TARGET_BLOCKS = 0;
    public static final int EXPLOSION_TARGET_ENTITIES = 1;
    public static final int EXPLOSION_MAX_BLOCKS = 4096;
    public static final int EXPLOSION_MAX_ENTITIES = 512;
    public static final int EXPLOSION_TARGETS_PAGE_MAX = 256;
    public static final int EXPLOSION_REMOVE_BATCH_MAX = 512;

    // --- Crop growth, item craft-property, enchantment, and stonecutting constants ---
    public static final int BONEMEAL_FORCE_SUCCESS = 1 << 0;
    public static final int BONEMEAL_GROW_TREE = 1 << 1;
    public static final int BONEMEAL_ALLOW_MARROW = 1 << 2;
    public static final int BONEMEAL_FLAGS_MASK =
        BONEMEAL_FORCE_SUCCESS | BONEMEAL_GROW_TREE | BONEMEAL_ALLOW_MARROW;
    public static final int ITEM_CRAFT_PROPS_HDR_BYTES = 48;
    public static final int ITEM_CRAFT_PROPS_MAX_REPAIR = 256;
    public static final int MATCH_STONECUTTING_MAX_OUT = 128;
    /** Maximum active {@code marrow:custom_crafting} recipe hashes returned by {@link #HC_MATCH_CRAFTING}. */
    public static final int MATCH_CRAFTING_MAX_CUSTOM_RECIPES = RecipeBookCodec.MAX_RECIPES;
    /** Header size in bytes for an unmatched {@link #HC_MATCH_CRAFTING} response. */
    public static final int MATCH_CRAFTING_UNMATCHED_HDR_BYTES = 16;
    /** {@link #HC_MATCH_CRAFTING} request flag ({@code in[6]}): skip scanning custom recipe hashes on vanilla miss. */
    public static final int MATCH_CRAFTING_REQ_VANILLA_ONLY = 1 << 0;
    /** {@link #HC_MATCH_CRAFTING} request flag ({@code in[6]}): skip vanilla match and return active custom hashes only. */
    public static final int MATCH_CRAFTING_REQ_CUSTOM_ONLY = 1 << 1;
    /** {@link #HC_MATCH_CRAFTING} request flag ({@code in[6]}): caller retries with a larger buffer below the hard cap. */
    public static final int MATCH_CRAFTING_REQ_WILL_GROW = 1 << 2;
    /** Bitmask of valid {@link #HC_MATCH_CRAFTING} request flags in {@code in[6]}. */
    public static final int MATCH_CRAFTING_REQ_FLAGS_MASK =
        MATCH_CRAFTING_REQ_VANILLA_ONLY | MATCH_CRAFTING_REQ_CUSTOM_ONLY | MATCH_CRAFTING_REQ_WILL_GROW;
    /** {@link #HC_MATCH_CRAFTING} unmatched response flag ({@code out[1]}): {@code total_active > written}. */
    public static final int MATCH_CRAFTING_RESP_TRUNCATED = 1 << 0;
    /** {@link #HC_MATCH_CRAFTING} unmatched response flag ({@code out[1]}): {@code total_active > MATCH_CRAFTING_MAX_CUSTOM_RECIPES}. */
    public static final int MATCH_CRAFTING_RESP_CAP_EXCEEDED = 1 << 1;
    /** Bitmask of valid {@link #HC_MATCH_CRAFTING} unmatched response flags in {@code out[1]}. */
    public static final int MATCH_CRAFTING_RESP_FLAGS_MASK =
        MATCH_CRAFTING_RESP_TRUNCATED | MATCH_CRAFTING_RESP_CAP_EXCEEDED;
    public static final int RANDOM_TICK_MAX_PER_SLOT = 512;
    public static final int RANDOM_TICK_MAX_PER_TICK = 2048;
    public static final int DEFERRED_CROP_OP_MAX = 1024;
    public static final int HC_ENTITY_SOUNDS = 155;
    public static final int HC_ENTITY_CONTAINER_SLOTS = 156;
    public static final int HC_WORLD_TELEMETRY = 157;
    public static final int HC_ITEM_META_EX = 158;
    public static final int HC_ITEM_DESTROY_SPEED = 159;
    public static final int HC_ITEM_COMPONENTS_SNBT = 160;
    public static final int HC_ITEM_TOOLTIP_LINES_SERVER = 161;
    public static final int HC_BLOCK_POSSIBLE_PROPS = 162;
    public static final int HC_FLUID_INFO = 163;
    public static final int HC_ENTITY_SET_CARRIER = 164;
    public static final int HC_BLOCK_ENTITIES = 169;
    /** Bind or unbind a vanilla {@code Creaking} to an {@code MBLX_HI_CREAKING_HEART} {@code MarrowBlock}. */
    public static final int HC_ENTITY_BIND_HOME = 170;
    /** Bind, replace, or clear a per-block-type default selective collision policy. */
    public static final int HC_SET_BLOCK_TYPE_COLLISION_POLICY = 171;
    /** Set a live {@code AgeableMob}'s growing or breeding age in ticks ({@code 12 B -> 1 B}). */
    public static final int HC_ENTITY_SET_AGE = 172;
    /** Acquire, extend, or release a temporary non-persistent chunk loading ticket ({@code 24 B -> 1 B}). */
    public static final int HC_CHUNK_TICKET = 173;
    /** Play a live {@code Mob}'s own ambient sound via {@code Mob.playAmbientSound()} ({@code 8 B -> 1 B}). */
    public static final int HC_ENTITY_PLAY_AMBIENT_SOUND = 174;
    /** Read the plain-text custom name of a loaded vanilla container ({@code 16 B -> 1 B | 5 + len B}). */
    public static final int HC_CONTAINER_NAME = 175;
    /** Exact request byte length for {@link #HC_CONTAINER_NAME} ({@code dim, x, y, z: i32}). */
    public static final int CONTAINER_NAME_REQ_WIRE_BYTES = 16;
    /** Maximum retained UTF-8 byte length for {@link #HC_CONTAINER_NAME} (truncated on a code-point boundary). */
    public static final int CONTAINER_NAME_MAX_BYTES = 512;
    /** Start or refresh vanilla panic AI on a live {@code PathfinderMob} without damage ({@code 20 B -> 1 B}). */
    public static final int HC_ENTITY_PANIC = 176;
    /** Exact request byte length for {@link #HC_ENTITY_PANIC} ({@code entity:u64, attacker:u64, ticks:i32}). */
    public static final int ENTITY_PANIC_REQ_WIRE_BYTES = 20;
    /** Maximum panic duration in server ticks accepted by {@link #HC_ENTITY_PANIC} ({@code 1..=1200}). */
    public static final int ENTITY_PANIC_MAX_TICKS = 1_200;
    /** Maximum concurrently tracked active {@link #HC_ENTITY_PANIC} entities on a server. */
    public static final int ENTITY_PANIC_MAX_TRACKED = 4_096;

    /** Returns {@code true} when {@code ticks} satisfies {@link #HC_ENTITY_PANIC} bounds ({@code 1..=1200}). */
    public static boolean isValidEntityPanicTicks(int ticks) {
        return ticks >= 1 && ticks <= ENTITY_PANIC_MAX_TICKS;
    }
    /** Open or close the animated lid of a loaded chest, shulker box, or ender chest ({@code 17 B -> 1 B}). */
    public static final int HC_BLOCK_LID_SET = 177;
    /** Exact request byte length for {@link #HC_BLOCK_LID_SET} ({@code dim, x, y, z: i32}, {@code open: u8}). */
    public static final int BLOCK_LID_SET_REQ_WIRE_BYTES = 17;
    /** Read a loaded normal or soul campfire's 4 slots and cooking timers ({@code 16 B -> 1 B | 129 B}). */
    public static final int HC_CAMPFIRE_INFO = 178;
    /** Number of item slots on a vanilla {@code CampfireBlockEntity}. */
    public static final int CAMPFIRE_SLOTS = 4;
    /** Exact request byte length for {@link #HC_CAMPFIRE_INFO} ({@code dim, x, y, z: i32}). */
    public static final int CAMPFIRE_INFO_REQ_WIRE_BYTES = 16;
    /** Exact wire byte length of one {@link #HC_CAMPFIRE_INFO} slot ({@code StackHandle} 24 B + 2 x {@code i32}). */
    public static final int CAMPFIRE_SLOT_WIRE_BYTES = 32;
    /** Exact present response byte length for {@link #HC_CAMPFIRE_INFO} ({@code 1 + 4 * 32}). */
    public static final int CAMPFIRE_INFO_RESP_WIRE_BYTES = 1 + CAMPFIRE_SLOTS * CAMPFIRE_SLOT_WIRE_BYTES;
    /**
     * Common (server and client thread), read-only: evaluate vanilla
     * {@code Player.blockActionRestricted(level, pos, gameType)} and
     * {@code BlockState.getDestroyProgress(player, level, pos)} for a loaded block without
     * loading chunks, exposing NBT, or mutating world state ({@code 20 B -> 1 B | 10 B}).
     */
    public static final int HC_BLOCK_DESTROY_INFO = 179;
    /** Exact request byte length for {@link #HC_BLOCK_DESTROY_INFO} ({@code player_id: u32, dim/x/y/z: i32}). */
    public static final int BLOCK_DESTROY_INFO_REQ_WIRE_BYTES = 20;
    /**
     * Exact present response byte length for {@link #HC_BLOCK_DESTROY_INFO}
     * ({@code present: u8 = 1, flags: u8, state_id: u32, destroy_progress: f32} LE).
     */
    public static final int BLOCK_DESTROY_INFO_RESP_WIRE_BYTES = 10;
    /** {@link #HC_BLOCK_DESTROY_INFO} flag bit 0: {@code Player.blockActionRestricted} is {@code true}. */
    public static final int BLOCK_DESTROY_FLAG_RESTRICTED = 1 << 0;
    /** {@link #HC_BLOCK_DESTROY_INFO} flag bit 1: {@code BlockState.getDestroyProgress} is {@code <= 0} or {@code NaN}. */
    public static final int BLOCK_DESTROY_FLAG_NONPOSITIVE = 1 << 1;
    /** Common (server and client thread), read-only: read {@code SignBlockEntity.isWaxed()} (including hanging signs) ({@code 16 B -> 1 B | 2 B}). */
    public static final int HC_SIGN_IS_WAXED = 180;
    /** Exact request byte length for {@link #HC_SIGN_IS_WAXED} ({@code dim, x, y, z: i32}). */
    public static final int SIGN_IS_WAXED_REQ_WIRE_BYTES = 16;
    /** Exact present response byte length for {@link #HC_SIGN_IS_WAXED} ({@code present:u8=1, waxed:u8=0|1}). */
    public static final int SIGN_IS_WAXED_RESP_WIRE_BYTES = 2;
    /** Read a loaded trial spawner's remaining cooldown ticks ({@code 16 B -> 1 B | 5 B}). */
    public static final int HC_TRIAL_SPAWNER_COOLDOWN_TICKS = 181;
    /** Exact request byte length for {@link #HC_TRIAL_SPAWNER_COOLDOWN_TICKS} ({@code dim, x, y, z: i32}). */
    public static final int TRIAL_SPAWNER_COOLDOWN_TICKS_REQ_WIRE_BYTES = 16;
    /** Exact present response byte length for {@link #HC_TRIAL_SPAWNER_COOLDOWN_TICKS} ({@code 1: u8, ticks: i32} LE). */
    public static final int TRIAL_SPAWNER_COOLDOWN_TICKS_RESP_WIRE_BYTES = 5;

    /**
     * Encodes a present 10-byte {@link #HC_BLOCK_DESTROY_INFO} response into
     * {@code dst[off..off+cap)}. Positive finite values and {@link Float#POSITIVE_INFINITY}
     * (zero-hardness blocks with positive mining speed) are preserved; {@code NaN}, {@code -0.0f},
     * and negative values are folded to {@code +0.0f} with {@link #BLOCK_DESTROY_FLAG_NONPOSITIVE}
     * set. Reserved flag bits {@code 2..7} are written as {@code 0}.
     */
    public static int encodeBlockDestroyInfo(
        byte[] dst, int off, int cap, int stateId, float rawProgress, boolean restricted
    ) {
        if (dst == null || off < 0 || cap < 0 || off > dst.length - cap) {
            return HC_ERR_BAD_ARG;
        }
        if (cap < BLOCK_DESTROY_INFO_RESP_WIRE_BYTES) {
            return HC_ERR_TOO_SMALL;
        }
        boolean positive = !Float.isNaN(rawProgress) && rawProgress > 0.0f;
        int progressBits = positive ? Float.floatToRawIntBits(rawProgress) : 0;
        int flags = (restricted ? BLOCK_DESTROY_FLAG_RESTRICTED : 0)
            | (positive ? 0 : BLOCK_DESTROY_FLAG_NONPOSITIVE);
        dst[off] = 1;
        dst[off + 1] = (byte) flags;
        putLe32(dst, off + 2, stateId);
        putLe32(dst, off + 6, progressBits);
        return BLOCK_DESTROY_INFO_RESP_WIRE_BYTES;
    }
    /** Exact request byte length for {@link #HC_CHUNK_TICKET} ({@code slot: u32} + 20 B SDK payload). */
    public static final int CHUNK_TICKET_REQ_WIRE_BYTES = 24;
    /** Maximum Chebyshev chunk radius accepted by {@link #HC_CHUNK_TICKET} ({@code 0..=4}). */
    public static final int CHUNK_TICKET_MAX_RADIUS = 4;
    /** Maximum lifetime in server ticks accepted by {@link #HC_CHUNK_TICKET} ({@code 0} releases, {@code 1..=1200} holds). */
    public static final int CHUNK_TICKET_MAX_TICKS = 1_200;
    /** Maximum absolute chunk coordinate accepted by {@link #HC_CHUNK_TICKET} ({@code 30_000_000 >> 4}). */
    public static final int CHUNK_TICKET_MAX_COORD = 1_875_000;
    /** Maximum concurrent active temporary chunk tickets owned by one mod slot. */
    public static final int CHUNK_TICKET_MAX_PER_SLOT = 64;
    /** Maximum concurrent active temporary chunk tickets across all mod slots. */
    public static final int CHUNK_TICKET_MAX_GLOBAL = 256;
    /** Exclusive upper bound on valid owning mod slot indices for {@link #HC_CHUNK_TICKET}. */
    public static final int CHUNK_TICKET_MAX_SLOTS = 1_024;

    /**
     * Returns {@code true} when {@code (cx, cz, radius, ticks)} satisfies {@link #HC_CHUNK_TICKET}
     * bounds (overflow-safe for {@link Integer#MIN_VALUE} and unsigned 32-bit {@code ticks}).
     */
    public static boolean isValidChunkTicketArgs(int cx, int cz, int radius, long ticks) {
        return cx >= -CHUNK_TICKET_MAX_COORD && cx <= CHUNK_TICKET_MAX_COORD
            && cz >= -CHUNK_TICKET_MAX_COORD && cz <= CHUNK_TICKET_MAX_COORD
            && radius >= 0 && radius <= CHUNK_TICKET_MAX_RADIUS
            && ticks >= 0L && ticks <= CHUNK_TICKET_MAX_TICKS;
    }

    /** Maximum total active {@link #HC_ENTITY_BIND_HOME} bindings across all mod slots. */
    public static final int ENTITY_HOME_BIND_MAX_ENTRIES = 4096;
    public static final int ENTITY_CONTAINER_MAX_PAGE = 64;
    public static final int WORLD_TELEMETRY_NAME_MAX_BYTES = 256;
    public static final int ITEM_COMPONENTS_SNBT_MAX_BYTES = 65_536;
    public static final int ITEM_TOOLTIP_SERVER_MAX_BYTES = 4_096;
    public static final int BLOCK_POSSIBLE_PROPS_MAX_BYTES = 8_192;
    public static final int BLOCK_ENTITY_POS_WIRE_BYTES = 16;
    public static final int BLOCK_ENTITIES_REQ_WIRE_BYTES = 20;
    public static final int BLOCK_ENTITIES_MAX_BATCH = 16_384;
    public static final int BLOCK_ENTITIES_SORT_INDEX_LIMIT = 0x0100_0000;

    /**
     * Packs an in-chunk block position and 24-bit entry index into a signed {@code long}
     * whose natural order matches ascending {@code (y, z, x)} within chunk {@code (x >> 4, z >> 4)}.
     */
    public static long packChunkBlockEntitySortKey(int x, int y, int z, int index) {
        return (((long) y) << 32)
            | (((long) (z & 15)) << 28)
            | (((long) (x & 15)) << 24)
            | (index & 0x00FF_FFFFL);
    }

    /**
     * Sorts {@code sortKeys[0..count)} (produced by {@link #packChunkBlockEntitySortKey} for
     * entries inside chunk {@code (cx, cz)}) by ascending {@code (y, z, x)} and encodes one
     * {@code HC_BLOCK_ENTITIES} response page starting at unsigned {@code offset}.
     *
     * <p>Returns bytes written ({@code 4 + n * 16}), or {@link #HC_ERR_TOO_SMALL} when
     * {@code outCap < 4}.
     */
    public static int encodeChunkBlockEntitiesPage(
        int cx,
        int cz,
        long[] sortKeys,
        int[] stateIds,
        int count,
        long offset,
        int maxOut,
        byte[] out,
        int outCap
    ) {
        if (out == null || outCap < 4 || out.length < outCap) {
            return HC_ERR_TOO_SMALL;
        }
        putLe32(out, 0, 0);
        int fit = (outCap - 4) / BLOCK_ENTITY_POS_WIRE_BYTES;
        int limit = Math.min(Math.max(0, maxOut), Math.min(BLOCK_ENTITIES_MAX_BATCH, fit));
        if (limit == 0 || count <= 0 || offset < 0L || offset >= count
            || sortKeys == null || stateIds == null
            || count > sortKeys.length || count > stateIds.length) {
            return 4;
        }
        if (count > 1) {
            java.util.Arrays.sort(sortKeys, 0, count);
        }
        int start = (int) offset;
        int n = Math.min(limit, count - start);
        int baseX = cx << 4;
        int baseZ = cz << 4;
        putLe32(out, 0, n);
        int pos = 4;
        for (int i = 0; i < n; i++) {
            long key = sortKeys[start + i];
            int y = (int) (key >> 32);
            int lz = (int) ((key >>> 28) & 0xFL);
            int lx = (int) ((key >>> 24) & 0xFL);
            int idx = (int) (key & 0x00FF_FFFFL);
            putLe32(out, pos, baseX | lx);
            putLe32(out, pos + 4, y);
            putLe32(out, pos + 8, baseZ | lz);
            putLe32(out, pos + 12, stateIds[idx]);
            pos += BLOCK_ENTITY_POS_WIRE_BYTES;
        }
        return pos;
    }

    // --- Server automation & fluid world-op constants ---
    public static final int SYNTH_ACT_USE_ON_BLOCK = 1;
    public static final int SYNTH_ACT_USE_ITEM = 2;
    public static final int SYNTH_ACT_INTERACT_ENTITY = 3;
    public static final int SYNTH_ACT_ATTACK_ENTITY = 4;
    public static final int SYNTH_FLAG_FALLBACK_USE_ITEM = 1 << 0;
    public static final int SYNTH_FLAG_BLOCK_ITEM_ONLY = 1 << 1;
    public static final int SYNTH_FLAG_FULL_COOLDOWN = 1 << 2;
    public static final int SYNTH_FLAG_SNEAKING = 1 << 3;
    public static final int SYNTH_FLAG_HIT_MISS = 1 << 4;
    public static final int SYNTH_FLAG_HIT_INSIDE = 1 << 5;
    public static final int SYNTH_FLAGS_MASK = 0x3F;
    public static final int SYNTH_STATUS_PASS = 0;
    public static final int SYNTH_STATUS_CONSUMED = 1;
    public static final int SYNTH_STATUS_DENIED = 2;
    public static final int SYNTH_STATUS_THREW = 3;
    public static final int SYNTH_STATUS_INVALID = 4;
    public static final int SYNTH_ACT_REQ_BYTES = 128;
    public static final int SYNTH_MAX_OVERFLOW = 40;
    public static final int DMG_EX_AS_PLAYER = 1 << 0;
    public static final int DMG_EX_SUPPRESS_DROPS = 1 << 1;
    public static final int DMG_EX_FLAGS_MASK = DMG_EX_AS_PLAYER | DMG_EX_SUPPRESS_DROPS;
    public static final int DMG_EX_MAX_LOOTING = 10;
    public static final int ENTITY_TP_KEEP_VELOCITY = 1 << 0;
    public static final int ENTITY_TP_FLAGS_MASK = ENTITY_TP_KEEP_VELOCITY;
    public static final int CARRIER_FLAG_RELATIVE = 1 << 0;
    public static final int CARRIER_FLAGS_MASK = CARRIER_FLAG_RELATIVE;
    public static final int CARRIER_MAX_DURATION_TICKS = 72_000;
    public static final long CARRIER_MAX_START_DELAY_TICKS = 1_200L;
    public static final double CARRIER_MAX_STEP_PER_TICK = 16.0;
    public static final double CARRIER_MAX_XZ = 30_000_000.0;
    public static final double CARRIER_MAX_Y = 20_000_000.0;
    public static final int CARRIER_MAX_ACTIVE = 4096;
    public static final int CARRIER_REQ_BYTES = 76;
    public static final int CARRIER_HOST_REQ_BYTES = 80;
    public static final int FLUID_PLACE_FORCE_REPLACE = 1 << 0;
    public static final int FLUID_PLACE_SIMULATE = 1 << 1;
    public static final int FLUID_PLACE_DROP_REPLACED = 1 << 2;
    public static final int FLUID_PLACE_FLAGS_MASK =
        FLUID_PLACE_FORCE_REPLACE | FLUID_PLACE_SIMULATE | FLUID_PLACE_DROP_REPLACED;
    public static final int FLUID_PLACE_FAILED = 0;
    public static final int FLUID_PLACE_PLACED = 1;
    public static final int FLUID_PLACE_WATERLOGGED = 2;
    public static final int FLUID_PLACE_EVAPORATED = 3;

    // --- Selective collision policy, blast resistance, and marrow:block_sync (MBS1) constants ---
    public static final int COLL_MATCH_ALL = 0;
    public static final int COLL_MATCH_HOSTILE = 1;
    public static final int COLL_MATCH_PASSIVE = 2;
    public static final int COLL_MATCH_PLAYER = 3;
    public static final int COLL_MATCH_PLAYER_NAME_HASH = 4;
    public static final int COLL_MATCH_PLAYER_UUID = 5;
    public static final int COLL_MATCH_ITEM_ENTITY = 6;
    public static final int COLL_MATCH_NON_LIVING = 7;
    public static final int COLL_MATCH_PROJECTILE = 8;
    public static final int COLL_MATCH_ENTITY_TAG = 9;
    public static final int COLL_MATCH_ITEM_TAG = 10;
    public static final int COLL_MATCH_MAX = 10;
    public static final int COLL_POLICY_DEFAULT_SOLID = 1 << 0;
    public static final int COLL_POLICY_INSET_CONTACT = 1 << 1;
    public static final int COLL_POLICY_FLAGS_MASK = COLL_POLICY_DEFAULT_SOLID | COLL_POLICY_INSET_CONTACT;
    public static final int COLL_RULE_BYTES = 24;
    public static final int COLL_POLICY_MAX_RULES = 32;
    public static final int COLL_POLICY_MAX_PER_SLOT = 4096;
    public static final int COLL_POLICY_BATCH_MAX = 4096;
    public static final int COLL_POLICY_MAX_BLOCKS = 65_536;
    public static final int COLL_POLICY_MAX_BLOCK_TYPES_PER_SLOT = 4096;
    public static final int BLAST_FLAG_NO_ENTITY_DESTROY = 1 << 0;
    public static final int BLAST_FLAGS_MASK = BLAST_FLAG_NO_ENTITY_DESTROY;
    public static final float BLAST_RESISTANCE_MAX = 3_600_000.0f;
    public static final int BLAST_RESISTANCE_MAX_ENTRIES = 65_536;
    public static final int BLOCK_FLAG_OVERRIDE_MASK = McntDefs.MBLX_CLIMBABLE_PLAYER_DRY;
    public static final int BLOCK_FLAG_OVERRIDE_MAX_ENTRIES = 4096;
    public static final int VIRTUAL_REDSTONE_MAX_ENTRIES = 4096;

    /** Reserved S2C-only host channel syncing block imitates and selective collision policies. */
    public static final String CHANNEL_BLOCK_SYNC = "marrow:block_sync";
    /** {@code xxh64("marrow:block_sync", 0)}. */
    public static final long CHANNEL_BLOCK_SYNC_HASH = Xxh64.hash(CHANNEL_BLOCK_SYNC);
    /** Little-endian {@code "MBS1"} magic for {@link #CHANNEL_BLOCK_SYNC} S2C frames. */
    public static final int MBS1_MAGIC = 0x3153_424D;
    public static final int MBS1_VERSION = 1;
    public static final int MBS1_IMITATE_SET = 1;
    public static final int MBS1_POLICY_SET = 2;
    public static final int MBS1_BLOCK_POLICY_SET = 3;
    public static final int MBS1_CLEAR_SLOT = 4;
    public static final int MBS1_RESET_ALL = 5;
    public static final int MBS1_BLOCK_FLAG_SET = 6;
    public static final int MBS1_BLOCK_SHAPE_SET = 7;
    public static final int MBS1_CARRIER_SET = 8;
    public static final int MBS1_CARRIER_FRAME_BYTES = 84;
    public static final int MBS1_BLOCK_TYPE_POLICY_SET = 9;

    /** Returns {@code true} when {@code channel} is the reserved {@link #CHANNEL_BLOCK_SYNC} channel. */
    public static boolean isReservedChannel(String channel) {
        return CHANNEL_BLOCK_SYNC.equals(channel);
    }

    /** Returns {@code true} when {@code chanHash} matches {@link #CHANNEL_BLOCK_SYNC_HASH}. */
    public static boolean isReservedChannelHash(long chanHash) {
        return chanHash == CHANNEL_BLOCK_SYNC_HASH;
    }

    // --- BE NBT, block-state queries, roll_block_loot, and enchant-filter constants ---
    public static final int BE_NBT_MAX_BYTES = 2_097_152;
    public static final int BE_NBT_INCLUDE_COMPONENTS = 1 << 0;
    public static final int BE_NBT_ALLOW_OPERATOR = 1 << 1;
    public static final int BE_NBT_FLAGS_MASK = BE_NBT_INCLUDE_COMPONENTS | BE_NBT_ALLOW_OPERATOR;
    public static final long BE_NBT_ERR_UNAVAILABLE = -1L;
    public static final long BE_NBT_ERR_TOO_LARGE = -2L;
    public static final long BE_NBT_ERR_CHANGED = -3L;
    public static final int BLOCK_CHECK_IN_BOUNDS = 1 << 0;
    public static final int BLOCK_CHECK_LOADED = 1 << 1;
    public static final int BLOCK_CHECK_CAN_SURVIVE = 1 << 2;
    public static final int BLOCK_CHECK_WATER_EVAPORATES = 1 << 3;
    public static final int ROLL_LOOT_INCLUDE_BE = 1 << 0;
    public static final int ROLL_LOOT_FORCE_SILK_TOUCH = 1 << 1;
    public static final int ROLL_LOOT_IGNORE_GAMERULE = 1 << 2;
    public static final int ROLL_LOOT_FLAGS_MASK = ROLL_LOOT_INCLUDE_BE | ROLL_LOOT_FORCE_SILK_TOUCH | ROLL_LOOT_IGNORE_GAMERULE;
    public static final int ENCH_DENY_PRIMARY = 1 << 0;
    public static final int ENCH_DENY_SUPPORTED = 1 << 1;
    public static final int ENCH_DENY_FLAGS_MASK = ENCH_DENY_PRIMARY | ENCH_DENY_SUPPORTED;
    public static final int ENCH_FILTER_MAX_HASHES = 64;

    // --- RWE1 v1 shared 256 KiB off-heap buffer (.RedstoneWire, EXT_HOOK_ID_REDSTONE_WIRE = 10) ---
    /** Little-endian {@code "RWE1"} magic for the shared 256 KiB redstone wire buffer. */
    public static final int RWE_MAGIC = 0x3145_5752;
    public static final short RWE_VERSION = 1;
    public static final int RWE_REGION_BYTES = 262_144;
    public static final int RWE_HEADER_BYTES = 64;
    public static final long RWE_PREFETCH_OFF = 0x0040L;
    public static final int RWE_PREFETCH_SIDE = 5;
    public static final int RWE_PREFETCH_CELLS = 125;
    public static final long RWE_PROBE_OFF = 0x0800L;
    public static final long RWE_PROBE_BATCH_OUT_OFF = 0x8800L;
    public static final long RWE_OPS_OFF = 0x10800L;
    public static final int RWE_CELL_BYTES = 8;
    public static final int RWE_OP_BYTES = 24;
    public static final int RWE_PROBE_BOX_MAX_CELLS = 8192;
    public static final int RWE_PROBE_BATCH_MAX_CELLS = 4096;
    public static final int RWE_MAX_OPS_PER_BATCH = 4096;
    public static final long RWE_HDR_OUT_FLAGS_OFF = 44L;
    public static final long RWE_HDR_OUT_OP_COUNT_OFF = 48L;
    public static final int RWE_MODE_ENABLED = 1 << 0;
    public static final int RWE_MODE_DETERMINISTIC_ORIENTATION = 1 << 1;
    public static final int RWE_MODE_MASK = RWE_MODE_ENABLED | RWE_MODE_DETERMINISTIC_ORIENTATION;
    public static final int RWE_EV_ADDED = 1;
    public static final int RWE_EV_REMOVED = 2;
    public static final int RWE_EV_UPDATED = 3;
    public static final int RWE_EV_RESUME = 4;
    public static final int RWE_EV_ABORT = 5;
    public static final int RWE_EV_FLAG_NESTED = 1 << 0;
    public static final int RWE_EV_FLAG_SET_NOOP = 1 << 1;
    public static final int RWE_EV_FLAG_HAS_ORIENT = 1 << 2;
    public static final int RWE_STOP_NONE = 0;
    public static final int RWE_STOP_HAS_MORE = 1;
    public static final int RWE_STOP_SET_NOOP = 2;
    public static final int RWE_STOP_NESTED = 3;
    public static final int RWE_STOP_THROWABLE = 4;
    public static final int RWE_SUBMIT_HANDLED = 1 << 0;
    public static final int RWE_SUBMIT_HAS_MORE = 1 << 1;
    public static final int RWE_OUT_FLAG_RESET = 0x8000_0000;
    public static final int RWE_CELL_WIRE = 1 << 0;
    public static final int RWE_CELL_AIR = 1 << 1;
    public static final int RWE_CELL_CONDUCTOR = 1 << 2;
    public static final int RWE_CELL_SIGNAL_SOURCE = 1 << 3;
    public static final int RWE_CELL_CAN_SURVIVE = 1 << 4;
    public static final int RWE_CELL_IN_BOUNDS = 1 << 5;
    public static final int RWE_CELL_UNLOADED = 1 << 6;
    public static final int RWE_OP_SET_POWER = 1;
    public static final int RWE_OP_BREAK_WIRE = 2;
    public static final int RWE_OP_SHAPE_UPDATE = 3;
    public static final int RWE_OP_NEIGHBOR_CHANGED = 4;
    public static final int RWE_OP_FLAG_ADDED = 1 << 0;
    public static final int RWE_OP_FLAG_STOP_ON_NOOP = 1 << 1;

    /** Little-endian {@code "CRF1"} magic for the 512-byte {@code .CraftEval} off-heap mailbox. */
    public static final int CRAFT_EVAL_MAILBOX_MAGIC = 0x3146_5243;
    public static final int CRAFT_EVAL_MAILBOX_VERSION = 1;
    public static final int CRAFT_EVAL_MAILBOX_BYTES = 512;
    public static final int CRAFT_STATUS_NO_MATCH = 0;
    public static final int CRAFT_STATUS_MATCHED = 1;
    public static final int CRAFT_GRID_MAX_SLOTS = 9;
    public static final int CRAFT_STACK_BYTES = 16;
    public static final int CRAFT_IN_SLOTS_OFF = 24;
    public static final int CRAFT_OUT_RESULT_OFF = 168;
    public static final int CRAFT_OUT_REM_OFF = 184;
    /** Trailing {@code CRF1} offset (past 184 + 9*16 = 328) storing acting {@code player_id} for {@link #CRAFT_KIND_BREW_TAKE}. */
    public static final int CRAFT_PLAYER_ID_OFF = 328;
    public static final int CRAFT_KIND_CRAFTING = 0;
    public static final int CRAFT_KIND_BREWING = 1;
    public static final int CRAFT_KIND_BREW_TAKE = 2;
    public static final int CRAFT_KIND_SMITHING = 3;
    public static final int CRAFT_KIND_FUEL_CONSUME = 4;
    public static final long CRAFT_BREW_TAKE_HASH = Xxh64.hash("marrow:brew_take");

    /** Little-endian {@code "BEV1"} magic for the 256-byte {@code .BlockEvent} off-heap mailbox. */
    public static final int BLOCK_EVENT_MAILBOX_MAGIC = 0x3156_4542;
    public static final int BLOCK_EVENT_MAILBOX_VERSION = 1;
    public static final int BLOCK_EVENT_MAILBOX_BYTES = 256;
    public static final int BEV_RANDOM_TICK = 1;
    public static final int BEV_STEP_ON = 2;
    public static final int BEV_BONEMEAL_CHECK = 3;
    public static final int BEV_BONEMEAL_APPLY = 4;
    public static final int BEV_PLACE_CHECK = 5;
    public static final int BEV_DISPENSE = 6;
    public static final int BEV_ENTITY_INSIDE = 7;
    public static final int BEV_PROJECTILE_HIT = 8;
    public static final int BEV_NEIGHBOR_CHANGED = 9;
    public static final int BEV_NOTE_BLOCK_PLAY = 10;
    public static final int BEV_FALL_ON = 11;
    public static final int BEV_CREAKING_HURT = 12;
    public static final int BEV_START_SLEEP = 13;
    public static final int BEV_OPEN_CHANGED = 14;
    public static final int OPEN_CAUSE_REDSTONE = 0;
    public static final int OPEN_CAUSE_ENTITY = 1;
    public static final int OPEN_CAUSE_EXPLOSION = 2;
    public static final int BEV_FLAG_SNEAKING = 1 << 0;
    public static final int BEV_FLAG_FIRE_IMMUNE = 1 << 1;
    public static final int BEV_FLAG_LIVING = 1 << 2;
    public static final int BEV_FLAG_PLAYER = 1 << 3;
    public static final int BEV_FLAG_STEPPING_CAREFULLY = 1 << 4;
    public static final int BEV_FLAG_FROST_WALKER = 1 << 5;
    public static final int BEV_FLAG_ON_FIRE = 1 << 6;
    public static final int BEV_FLAG_OPEN = 1 << 7;
    public static final int BEV_REPLY_PASS = 0;
    public static final int BEV_REPLY_CANCEL = 1 << 0;
    public static final int BEV_REPLY_SILENT = 1 << 1;
    public static final int BEV_REPLY_SET_FALL_DIST = 1 << 2;
    public static final int BEV_REPLY_FLAGS_MASK = BEV_REPLY_CANCEL | BEV_REPLY_SILENT | BEV_REPLY_SET_FALL_DIST;

    /** {@code HC_SET_BLOCK_MINING} constants matching {@code packages/sdk/craft_block_ops.blood}. */
    public static final int MINING_KIND_BLOCK = 0;
    public static final int MINING_KIND_POS = 1;
    public static final int MINING_FLAG_CLEAR = 1 << 0;
    public static final int MINING_FLAG_SET_TIER = 1 << 1;
    public static final int MINING_FLAG_SET_PERM = 1 << 2;
    public static final int MINING_FLAG_CREATIVE_MINE_FRONT = 1 << 3;
    public static final int MINING_FLAG_CREATIVE_MINE_SIDE = 1 << 4;
    public static final int MINING_FLAG_CREATIVE_NO_BREAK_FRONT = 1 << 5;
    public static final int MINING_FLAG_CREATIVE_NO_BREAK_SIDE = 1 << 6;
    public static final int MINING_FLAG_KEEP_HARDNESS = 1 << 7;
    public static final int MINING_FLAG_BLOCK_ONLY_MASK =
        MINING_FLAG_CREATIVE_MINE_FRONT | MINING_FLAG_CREATIVE_MINE_SIDE
        | MINING_FLAG_CREATIVE_NO_BREAK_FRONT | MINING_FLAG_CREATIVE_NO_BREAK_SIDE
        | MINING_FLAG_KEEP_HARDNESS;
    public static final int MINING_FLAGS_MASK =
        MINING_FLAG_CLEAR | MINING_FLAG_SET_TIER | MINING_FLAG_SET_PERM | MINING_FLAG_BLOCK_ONLY_MASK;
    /** Canonical {@code BlockMiningOverride.min_tool_tier} values (mirrors {@link McntDefs#TOOL_TIER_HAND}..{@link McntDefs#TOOL_TIER_MAX}). */
    public static final int TOOL_TIER_HAND = McntDefs.TOOL_TIER_HAND;
    public static final int TOOL_TIER_WOOD = McntDefs.TOOL_TIER_WOOD;
    public static final int TOOL_TIER_STONE = McntDefs.TOOL_TIER_STONE;
    public static final int TOOL_TIER_IRON = McntDefs.TOOL_TIER_IRON;
    public static final int TOOL_TIER_DIAMOND = McntDefs.TOOL_TIER_DIAMOND;
    public static final int TOOL_TIER_NETHERITE = McntDefs.TOOL_TIER_NETHERITE;
    public static final int TOOL_TIER_MAX = McntDefs.TOOL_TIER_MAX;

    /** Returns {@code true} when {@code op} falls in the {@code 100..199} {@link HostCallCodec} range. */
    public static boolean isHostCallOp(int op) {
        return op >= HC_BLOCK_OPS_BASE && op <= HC_BLOCK_OPS_END;
    }

    // --- ContainerInfo flags & storage_transfer_ex sentinel ---
    public static final int CONTAINER_FLAG_HAS_LOOT_TABLE = 1 << 0;
    public static final int CONTAINER_FLAG_LOCKED = 1 << 1;
    public static final int CONTAINER_FLAG_CAN_OPEN = 1 << 2;
    public static final int CONTAINER_FLAG_IS_DOUBLE = 1 << 3;
    public static final int CONTAINER_FLAG_IS_SIDED = 1 << 4;
    public static final int CONTAINER_FLAG_IN_USE = 1 << 5;
    public static final int STORAGE_SLOT_ANY = 0xFFFF;

    // --- BlockEntityInfo kinds & flags ---
    public static final int BE_KIND_OTHER = 0;
    public static final int BE_KIND_BREWING_STAND = 1;
    public static final int BE_KIND_FURNACE = 2;
    public static final int BE_KIND_SPAWNER = 3;
    public static final int BE_KIND_SKULL = 4;
    public static final int BE_KIND_BEEHIVE = 5;
    public static final int BE_KIND_JUKEBOX = 6;
    public static final int BE_KIND_BEACON = 7;
    public static final int BE_FLAG_HAS_DETAIL = 1 << 0;
    public static final int BE_FLAG_ACTIVE = 1 << 1;
    public static final int BE_FLAG_HAS_TICKER = 1 << 2;

    // --- PIO1 v1 off-heap mailbox (Java -> Blood PortBus / .PortIo bridge, 4 KiB) ---
    public static final int PORT_IO_MAILBOX_MAGIC = 0x314F4950; // "PIO1"
    public static final int PORT_IO_MAILBOX_VERSION = 1;
    public static final int PORT_IO_MAILBOX_BYTES = 4096;
    public static final int PORT_IO_MAX_SLOTS = 64;
    public static final int PORT_IO_SLOT_BYTES = 32;
    public static final int PORT_IO_SLOTS_OFF = 72;
    public static final int PORT_IO_OP_QUERY = 1;
    public static final int PORT_IO_OP_INSERT = 2;
    public static final int PORT_IO_OP_EXTRACT = 3;
    public static final int PORT_IO_STATUS_NO_PORT = 0;
    public static final int PORT_IO_STATUS_OK = 1;
    public static final int PORT_IO_STATUS_ERR = 2;
    public static final int PORT_IO_SLOT_ANY = 0xFFFF_FFFF;
    public static final int PORT_ACCESS_INSERT = 1;
    public static final int PORT_ACCESS_EXTRACT = 2;

    /** Snapshot of one {@code PortSlotView} returned in a {@code PIO1} query. */
    public record PortSlotSnapshot(long resourceHash, long amount, long capacity, int metaId, int flags) {}
    /** Empty reusable {@link PortSlotSnapshot} array. */
    public static final PortSlotSnapshot[] EMPTY_PORT_SLOTS = new PortSlotSnapshot[0];
    /** Decoded {@code PIO1} query response. */
    public record PortIoQueryResult(int status, int access, int totalSlots, PortSlotSnapshot[] slots) {}

    public static final int HC_ERR_UNBOUND = -1;
    public static final int HC_ERR_BAD_ARG = -2;
    public static final int HC_ERR_UNKNOWN_OP = -3;
    public static final int HC_ERR_TOO_SMALL = -4;
    public static final int HC_ERR_EXCEPTION = -5;

    // --- CMD_DROP_BLOCK_LOOT flags & tool_slot sentinels ---
    public static final int DROP_LOOT_INCLUDE_BE = 1 << 0;
    public static final int DROP_LOOT_SUBTRACT_CLONE = 1 << 1;
    public static final int DROP_LOOT_SPAWN_AFTER_BREAK = 1 << 2;
    public static final int DROP_LOOT_DROP_XP = 1 << 3;
    public static final int DROP_LOOT_CHECK_MAY_INTERACT = 1 << 4;
    public static final int DROP_LOOT_TO_PLAYER_INV = 1 << 5;
    public static final int DROP_LOOT_FLAGS_MASK = 0x3F;

    public static final int TOOL_SLOT_OFFHAND = 0xFFFD;
    public static final int TOOL_SLOT_MAINHAND = 0xFFFE;
    public static final int TOOL_SLOT_NONE = 0xFFFF;

    // --- WorldRead.block_tool_check flags ---
    public static final int TOOL_CHECK_KNOWN = 1;
    public static final int TOOL_CHECK_CAN_HARVEST = 2;
    public static final int TOOL_CHECK_ITEM_CORRECT = 4;
    public static final int TOOL_CHECK_NEEDS_TOOL = 8;
    public static final int TOOL_CHECK_FAST_TOOL = 16;
    public static final int TOOL_CHECK_DAMAGE_SHIFT = 8;
    public static final int TOOL_CHECK_DAMAGE_MASK = 0xFF00;

    // --- EventHit mailbox (16 B) ---
    public static final int EVENT_HIT_MAILBOX_BYTES = 16;

    // --- MLM1 v1 HOOK_LOOT_MODIFY mailbox (16 KiB) ---
    public static final int MLM1_MAGIC = 0x314D_4C4D;
    public static final int MLM1_VERSION = 1;
    public static final int LOOT_MAILBOX_BYTES = 16_384;
    public static final int LOOT_MAX_STACKS = 256;
    public static final int LOOT_MAX_EDITS = 256;
    public static final int MLM1_INFO_OFF = 8;
    public static final int MLM1_EDIT_COUNT_OFF = 88;
    public static final int MLM1_OUT_FLAGS_OFF = 92;
    public static final int MLM1_STACKS_OFF = 96;
    public static final int MLM1_EDITS_OFF = 4192;
    /** Trailing {@code MLM1} offset (past 256 * 32 B edits) for {@code LootContextParams.THIS_ENTITY} ID. */
    public static final int MLM1_THIS_ENTITY_OFF = 12_384;
    /** Trailing {@code MLM1} offset for {@code ATTACKING_ENTITY} (or {@code LAST_DAMAGE_PLAYER}) ID. */
    public static final int MLM1_ATTACKER_ENTITY_OFF = 12_392;

    public static final int LOOT_FLAG_ENTITY_ON_FIRE = 1 << 0;
    public static final int LOOT_FLAG_KILLER_IS_PLAYER = 1 << 1;
    public static final int LOOT_FLAG_HAS_BLOCK = 1 << 2;
    public static final int LOOT_FLAG_HAS_ENTITY = 1 << 3;
    public static final int LOOT_FLAG_HAS_TOOL = 1 << 4;
    public static final int LOOT_FLAG_HAS_ORIGIN = 1 << 5;
    public static final int LOOT_FLAG_SILK_TOUCH = 1 << 6;

    public static final int LOOT_EDIT_ADD = 1;
    public static final int LOOT_EDIT_ADD_TABLE = 2;
    public static final int LOOT_EDIT_REPLACE = 3;
    public static final int LOOT_EDIT_REMOVE = 4;
    public static final int LOOT_EDIT_CLEAR = 5;

    /** One rolled loot stack staged into an {@code MLM1} mailbox. */
    public record LootStackEntry(long itemHash, int count, int metaId) {}

    /** One queued {@code LootEdit} read back from an {@code MLM1} mailbox. */
    public record LootEditEntry(int op, int count, int metaId, int flags, long aHash, long bHash) {}

    /** Context header for one {@code HOOK_LOOT_MODIFY} dispatch. */
    public record LootContextHeader(
        long tableHash,
        long entityTypeHash,
        long toolHash,
        long blockHash,
        int blockStateId,
        int flags,
        int toolFortune,
        int toolLooting,
        int toolSilkTouch,
        int dim,
        float luck,
        double originX,
        double originY,
        double originZ
    ) {}

    /** Writes an {@code MLM1} v1 input payload into {@code region} and resets {@code out_edit_count} to {@code 0}. */
    public static void writeLootMailbox(OffHeapRegion region, LootContextHeader hdr, List<LootStackEntry> stacks) {
        writeLootMailbox(region, hdr, stacks, 0L, 0L);
    }

    /** Writes an {@code MLM1} v1 input payload plus optional actor entity IDs into {@code region}. */
    public static void writeLootMailbox(
        OffHeapRegion region,
        LootContextHeader hdr,
        List<LootStackEntry> stacks,
        long thisEntityId,
        long attackerEntityId
    ) {
        int stackCount = stacks == null ? 0 : Math.min(stacks.size(), LOOT_MAX_STACKS);
        region.putInt(0L, MLM1_MAGIC);
        region.putInt(4L, MLM1_VERSION);
        region.putLong(8L, hdr.tableHash());
        region.putLong(16L, hdr.entityTypeHash());
        region.putLong(24L, hdr.toolHash());
        region.putLong(32L, hdr.blockHash());
        region.putInt(40L, hdr.blockStateId());
        region.putInt(44L, hdr.flags());
        region.putShort(48L, (short) Math.clamp(hdr.toolFortune(), 0, 0xFFFF));
        region.putShort(50L, (short) Math.clamp(hdr.toolLooting(), 0, 0xFFFF));
        region.putShort(52L, (short) Math.clamp(hdr.toolSilkTouch(), 0, 0xFFFF));
        region.putShort(54L, (short) stackCount);
        region.putInt(56L, hdr.dim());
        region.putFloat(60L, Float.isFinite(hdr.luck()) ? hdr.luck() : 0.0f);
        region.putDouble(64L, Double.isFinite(hdr.originX()) ? hdr.originX() : 0.0d);
        region.putDouble(72L, Double.isFinite(hdr.originY()) ? hdr.originY() : 0.0d);
        region.putDouble(80L, Double.isFinite(hdr.originZ()) ? hdr.originZ() : 0.0d);
        region.putInt(MLM1_EDIT_COUNT_OFF, 0);
        region.putInt(MLM1_OUT_FLAGS_OFF, 0);
        region.putLong(MLM1_THIS_ENTITY_OFF, thisEntityId);
        region.putLong(MLM1_ATTACKER_ENTITY_OFF, attackerEntityId);
        for (int i = 0; i < stackCount; i++) {
            LootStackEntry s = stacks.get(i);
            long off = MLM1_STACKS_OFF + (long) i * 16L;
            region.putLong(off, s.itemHash());
            region.putInt(off + 8L, Math.max(0, s.count()));
            region.putInt(off + 12L, s.metaId());
        }
    }

    /** Reads back up to {@link #LOOT_MAX_EDITS} queued {@link LootEditEntry} records from {@code region}. */
    public static List<LootEditEntry> readLootEdits(OffHeapRegion region) {
        int rawCount = region.getInt(MLM1_EDIT_COUNT_OFF);
        if (rawCount <= 0) {
            return List.of();
        }
        int count = Math.min(rawCount, LOOT_MAX_EDITS);
        ArrayList<LootEditEntry> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            long off = MLM1_EDITS_OFF + (long) i * 32L;
            out.add(new LootEditEntry(
                region.getInt(off),
                region.getInt(off + 4L),
                region.getInt(off + 8L),
                region.getInt(off + 12L),
                region.getLong(off + 16L),
                region.getLong(off + 24L)
            ));
        }
        return out;
    }

    // --- MBX1 v1 extended block metadata snapshot ---
    public static final int MBX1_MAGIC = 0x3158_424D;
    public static final int MBX1_VERSION = 1;
    public static final int MBX1_HEADER_BYTES = 40;
    public static final int MBX1_MAX_BYTES = 32 * 1024 * 1024;
    public static final int MBX1_MAX_STATES = 1_048_576;
    public static final int MBX1_MAX_BLOCKS = 262_144;
    public static final int MBX1_MAX_FLUIDS = 65_535;
    public static final int MBX1_HOST_SELF = 0xFFFF_FFFF;

    public static final int MBX1_STATE_KNOWN = 1;
    public static final int MBX1_STATE_HAS_FLUID = 2;
    public static final int MBX1_STATE_FLUID_SOURCE = 4;

    public static final int BLOCK_META_INFESTED = 1;
    public static final int BLOCK_META_PLANT = 2;
    public static final int BLOCK_META_BONEMEALABLE = 4;

    public static final int PLANT_NONE = 0;
    public static final int PLANT_CROP = 1;
    public static final int PLANT_COCOA = 2;
    public static final int PLANT_NETHER_WART = 3;
    public static final int PLANT_SUGAR_CANE = 4;
    public static final int PLANT_CACTUS = 5;
    public static final int PLANT_BERRY_BUSH = 6;
    public static final int PLANT_OTHER_AGED = 7;

    public static final int MBX1_PLANT_MATURE = 1;
    public static final int MBX1_PLANT_BONEMEALABLE = 2;

    /** Per-block metadata entry for {@link #encodeMbx1}. */
    public record MbxBlockEntry(
        long blockHash,
        long blockItemHash,
        long cloneItemHash,
        int hostStateId,
        String className,
        int metaFlags,
        int mapColorId
    ) {
        /** Convenience constructor defaulting {@code mapColorId} to {@code 0} ({@code MapColor.NONE}). */
        public MbxBlockEntry(
            long blockHash,
            long blockItemHash,
            long cloneItemHash,
            int hostStateId,
            String className,
            int metaFlags
        ) {
            this(blockHash, blockItemHash, cloneItemHash, hostStateId, className, metaFlags, 0);
        }
    }

    /** Per-state compact entry for {@link #encodeMbx1}. */
    public record MbxStateEntry(int blockId, int lightEmission, int stateFlags, int fluidIndex1Based) {}

    /** Fluid entry for {@link #encodeMbx1}. */
    public record MbxFluidEntry(long fluidHash, long bucketItemHash) {}

    /** Sparse crop/plant state entry for {@link #encodeMbx1}. */
    public record MbxPlantEntry(int stateId, int replantStateId, int age, int maxAge, int kind, int flags) {}

    /** {@code BlockItem} hash -> default block-state ID entry for {@link #encodeMbx1}. */
    public record MbxItemMapEntry(long itemHash, int defaultStateId) {}

    /** Returns {@code true} when {@code raw} starts with a valid {@code MBX1} v1 header. */
    public static boolean hasValidMbx1Header(byte[] raw) {
        if (raw == null || raw.length < MBX1_HEADER_BYTES || raw.length > MBX1_MAX_BYTES) {
            return false;
        }
        return getLe32(raw, 0) == MBX1_MAGIC && getLe32(raw, 4) == MBX1_VERSION;
    }

    /** Encodes a deterministic {@code MBX1} v1 snapshot matching {@code world_mirror/block_extra.blood}. */
    public static byte[] encodeMbx1(
        List<MbxBlockEntry> blocks,
        List<MbxStateEntry> states,
        List<MbxFluidEntry> fluids,
        List<MbxPlantEntry> plants,
        List<MbxItemMapEntry> itemMap
    ) {
        int bc = blocks.size();
        int sc = states.size();
        int fc = fluids.size();
        if (sc > MBX1_MAX_STATES || bc > MBX1_MAX_BLOCKS || fc > MBX1_MAX_FLUIDS) {
            throw new IllegalArgumentException("MBX1 table exceeds max bounds");
        }
        ArrayList<MbxPlantEntry> sortedPlants = new ArrayList<>(plants);
        sortedPlants.sort(Comparator.comparingInt(MbxPlantEntry::stateId));
        ArrayList<MbxItemMapEntry> sortedItems = new ArrayList<>(itemMap.size());
        for (MbxItemMapEntry e : itemMap) {
            if (e != null && e.itemHash() != 0L && e.defaultStateId() >= 0 && e.defaultStateId() < sc) {
                sortedItems.add(e);
            }
        }
        sortedItems.sort((a, b) -> Long.compareUnsigned(a.itemHash(), b.itemHash()));
        ArrayList<MbxItemMapEntry> dedupItems = new ArrayList<>(sortedItems.size());
        for (MbxItemMapEntry e : sortedItems) {
            if (dedupItems.isEmpty() || dedupItems.get(dedupItems.size() - 1).itemHash() != e.itemHash()) {
                dedupItems.add(e);
            }
        }

        ByteArrayOutputStream pool = new ByteArrayOutputStream(2048);
        Map<String, int[]> classSpans = new HashMap<>();
        int[] blockClassOff = new int[bc];
        int[] blockClassLen = new int[bc];
        for (int i = 0; i < bc; i++) {
            String cn = blocks.get(i).className();
            if (cn == null || cn.isEmpty()) {
                continue;
            }
            int[] span = classSpans.get(cn);
            if (span == null) {
                byte[] utf8 = cn.getBytes(StandardCharsets.UTF_8);
                span = new int[] { pool.size(), utf8.length };
                pool.write(utf8, 0, utf8.length);
                classSpans.put(cn, span);
            }
            blockClassOff[i] = span[0];
            blockClassLen[i] = span[1];
        }
        byte[] poolBytes = pool.toByteArray();
        int pc = sortedPlants.size();
        int ic = dedupItems.size();
        long totalLong = (long) MBX1_HEADER_BYTES
            + (long) bc * 40L
            + (long) sc * 8L
            + (long) fc * 16L
            + (long) pc * 16L
            + (long) ic * 16L
            + (long) poolBytes.length;
        if (totalLong > MBX1_MAX_BYTES) {
            throw new IllegalArgumentException("MBX1 payload too large: " + totalLong);
        }
        byte[] out = new byte[(int) totalLong];
        int p = 0;
        putLe32(out, p, MBX1_MAGIC); p += 4;
        putLe32(out, p, MBX1_VERSION); p += 4;
        putLe32(out, p, sc); p += 4;
        putLe32(out, p, bc); p += 4;
        putLe32(out, p, fc); p += 4;
        putLe32(out, p, pc); p += 4;
        putLe32(out, p, ic); p += 4;
        putLe32(out, p, poolBytes.length); p += 4;
        putLe32(out, p, 0); p += 4;
        putLe32(out, p, 0); p += 4;

        for (int i = 0; i < bc; i++) {
            MbxBlockEntry b = blocks.get(i);
            int host = (b.hostStateId() >= 0 && b.hostStateId() < sc) ? b.hostStateId() : MBX1_HOST_SELF;
            putLe64(out, p, b.blockHash()); p += 8;
            putLe64(out, p, b.blockItemHash()); p += 8;
            putLe64(out, p, b.cloneItemHash()); p += 8;
            putLe32(out, p, host); p += 4;
            putLe32(out, p, blockClassOff[i]); p += 4;
            putLe32(out, p, blockClassLen[i]); p += 4;
            putLe32(out, p, (b.metaFlags() & 0x07) | ((b.mapColorId() & 0x3F) << 8)); p += 4;
        }
        for (int i = 0; i < sc; i++) {
            MbxStateEntry s = states.get(i);
            if (s == null || (s.stateFlags() & MBX1_STATE_KNOWN) == 0) {
                p += 8;
                continue;
            }
            putLe32(out, p, s.blockId());
            out[p + 4] = (byte) Math.clamp(s.lightEmission(), 0, 15);
            out[p + 5] = (byte) (s.stateFlags() & 0x07);
            putLe16(out, p + 6, s.fluidIndex1Based());
            p += 8;
        }
        for (int i = 0; i < fc; i++) {
            MbxFluidEntry f = fluids.get(i);
            putLe64(out, p, f.fluidHash()); p += 8;
            putLe64(out, p, f.bucketItemHash()); p += 8;
        }
        for (int i = 0; i < pc; i++) {
            MbxPlantEntry pl = sortedPlants.get(i);
            putLe32(out, p, pl.stateId());
            putLe32(out, p + 4, (pl.replantStateId() >= 0 && pl.replantStateId() < sc) ? pl.replantStateId() : 0);
            putLe16(out, p + 8, Math.clamp(pl.age(), 0, 0xFFFF));
            putLe16(out, p + 10, Math.clamp(pl.maxAge(), 0, 0xFFFF));
            out[p + 12] = (byte) pl.kind();
            out[p + 13] = (byte) (pl.flags() & 0x03);
            putLe16(out, p + 14, 0);
            p += 16;
        }
        for (int i = 0; i < ic; i++) {
            MbxItemMapEntry im = dedupItems.get(i);
            putLe64(out, p, im.itemHash());
            putLe32(out, p + 8, im.defaultStateId());
            putLe32(out, p + 12, 0);
            p += 16;
        }
        System.arraycopy(poolBytes, 0, out, p, poolBytes.length);
        return out;
    }

    public static int getLe16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    public static int getLe32(byte[] b, int off) {
        return (b[off] & 0xFF)
            | ((b[off + 1] & 0xFF) << 8)
            | ((b[off + 2] & 0xFF) << 16)
            | ((b[off + 3] & 0xFF) << 24);
    }

    public static long getLe64(byte[] b, int off) {
        return Integer.toUnsignedLong(getLe32(b, off))
            | (Integer.toUnsignedLong(getLe32(b, off + 4)) << 32);
    }

    public static void putLe16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >>> 8);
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

    /** Writes a {@code PIO1} v1 request header into {@code reg} (4 KiB). */
    public static void writePortIoRequest(
        OffHeapRegion reg, int op, int dim, int x, int y, int z, int face,
        int slotStart, int maxSlots, long resourceHash, int metaId, long amount, boolean simulate
    ) {
        reg.putIntLE(0L, PORT_IO_MAILBOX_MAGIC);
        reg.putShortLE(4L, (short) PORT_IO_MAILBOX_VERSION);
        reg.putByte(6L, (byte) op);
        reg.putByte(7L, (byte) face);
        reg.putByte(8L, simulate ? (byte) 1 : (byte) 0);
        reg.putByte(9L, (byte) PORT_IO_STATUS_ERR);
        reg.putByte(10L, (byte) 0);
        reg.putByte(11L, (byte) 0);
        reg.putIntLE(12L, dim);
        reg.putIntLE(16L, x);
        reg.putIntLE(20L, y);
        reg.putIntLE(24L, z);
        reg.putIntLE(28L, slotStart);
        reg.putLongLE(32L, resourceHash);
        reg.putIntLE(40L, metaId);
        reg.putIntLE(44L, Math.max(0, Math.min(PORT_IO_MAX_SLOTS, maxSlots)));
        reg.putLongLE(48L, amount);
        reg.putLongLE(56L, 0L);
        reg.putIntLE(64L, 0);
        reg.putIntLE(68L, 0);
    }

    /** Reads a {@code PIO1} v1 query response from {@code reg}. */
    public static PortIoQueryResult readPortIoQuery(OffHeapRegion reg) {
        if (reg.getIntLE(0L) != PORT_IO_MAILBOX_MAGIC) {
            return new PortIoQueryResult(PORT_IO_STATUS_ERR, 0, 0, EMPTY_PORT_SLOTS);
        }
        int status = reg.getByte(9L) & 0xFF;
        int access = reg.getByte(10L) & 0xFF;
        if (status != PORT_IO_STATUS_OK) {
            return new PortIoQueryResult(status, 0, 0, EMPTY_PORT_SLOTS);
        }
        int returned = reg.getIntLE(64L);
        int total = Math.max(0, reg.getIntLE(68L));
        if (returned <= 0 || returned > PORT_IO_MAX_SLOTS) {
            return new PortIoQueryResult(status, access, total, EMPTY_PORT_SLOTS);
        }
        PortSlotSnapshot[] slots = new PortSlotSnapshot[returned];
        for (int i = 0; i < returned; i++) {
            long base = PORT_IO_SLOTS_OFF + (long) i * PORT_IO_SLOT_BYTES;
            slots[i] = new PortSlotSnapshot(
                reg.getLongLE(base),
                reg.getLongLE(base + 8L),
                reg.getLongLE(base + 16L),
                reg.getIntLE(base + 24L),
                reg.getIntLE(base + 28L)
            );
        }
        return new PortIoQueryResult(status, access, total, slots);
    }

    /** Packs 6 outward-face weak and 6 strong redstone levels ({@code 0..15}) into 48 bits. */
    public static long packRedstoneSided(byte[] weak, int wOff, byte[] strong, int sOff) {
        long packed = 0L;
        for (int f = 0; f < 6; f++) {
            long w = Math.min(15, weak[wOff + f] & 0xFF);
            long st = Math.min(15, strong[sOff + f] & 0xFF);
            packed |= (w << (f * 4));
            packed |= (st << (24 + f * 4));
        }
        return packed;
    }

    /** Packs an omnidirectional {@code 0..15} power into all 6 weak and 6 strong nibbles. */
    public static long packRedstoneOmni(int power) {
        long p = power <= 0 ? 0L : Math.min(15, power);
        if (p == 0L) return 0L;
        return p * 0x0000_1111_1111_1111L;
    }

    /** Extracts the weak signal ({@code 0..15}) for outward face {@code 0..5}. */
    public static int unpackRedstoneWeak(long packed, int face) {
        if (face < 0 || face > 5) return 0;
        return (int) ((packed >>> (face * 4)) & 0xFL);
    }

    /** Extracts the strong (direct) signal ({@code 0..15}) for outward face {@code 0..5}. */
    public static int unpackRedstoneStrong(long packed, int face) {
        if (face < 0 || face > 5) return 0;
        return (int) ((packed >>> (24 + face * 4)) & 0xFL);
    }

    /** Returns the maximum weak or strong nibble ({@code 0..15}) in a packed 48-bit word. */
    public static int maxRedstoneNibble(long packed) {
        int m = 0;
        for (int i = 0; i < 12; i++) {
            int v = (int) ((packed >>> (i * 4)) & 0xFL);
            if (v > m) m = v;
        }
        return m;
    }

    /** Compact {@code (itemHash, count, metaId)} stack carried across {@code CRF1} and {@code HC_MATCH_CRAFTING}. */
    public record CraftStack(long itemHash, int count, int metaId) {
        public static final CraftStack EMPTY = new CraftStack(0L, 0, 0);
        public boolean isEmpty() { return itemHash == 0L || count <= 0; }
    }

    /** Result of a synchronous {@code .CraftEval} ({@code CRF1}) mailbox dispatch. */
    public record CraftEvalResult(boolean matched, boolean hasRemainders, CraftStack result, CraftStack[] remainders) {
        public static final CraftEvalResult NO_MATCH = new CraftEvalResult(false, false, CraftStack.EMPTY, new CraftStack[0]);
    }

    /** Reply from a synchronous {@code .BlockEvent} ({@code BEV1}) mailbox dispatch. */
    public record BlockEventReply(int flags, int damage, int shrink) {
        public static final BlockEventReply PASS = new BlockEventReply(0, 0, 0);
        public boolean cancelled() { return (flags & BEV_REPLY_CANCEL) != 0; }
        public boolean silent() { return (flags & BEV_REPLY_SILENT) != 0; }
        public boolean hasFallDist() { return (flags & BEV_REPLY_SET_FALL_DIST) != 0; }
    }

    /** Writes a {@code CRF1} v1 request into {@code reg}. */
    public static void writeCraftEvalRequest(
        OffHeapRegion reg, long recipeHash, int width, int height, CraftStack[] slots
    ) {
        writeCraftEvalRequest(reg, recipeHash, width, height, slots, CRAFT_KIND_CRAFTING, 0);
    }

    /** Writes a {@code CRF1} v1 request with an explicit {@code CRAFT_KIND_*} and optional {@code playerId}. */
    public static void writeCraftEvalRequest(
        OffHeapRegion reg, long recipeHash, int width, int height, CraftStack[] slots, int kind, int playerId
    ) {
        reg.putIntLE(0L, CRAFT_EVAL_MAILBOX_MAGIC);
        reg.putIntLE(4L, CRAFT_EVAL_MAILBOX_VERSION);
        reg.putByte(8L, (byte) width);
        reg.putByte(9L, (byte) height);
        reg.putByte(10L, (byte) CRAFT_STATUS_NO_MATCH);
        reg.putByte(11L, (byte) 0);
        reg.putIntLE(12L, kind);
        reg.putLongLE(16L, recipeHash);
        reg.putIntLE(CRAFT_PLAYER_ID_OFF, playerId);
        int n = Math.min(CRAFT_GRID_MAX_SLOTS, Math.max(0, width * height));
        for (int i = 0; i < CRAFT_GRID_MAX_SLOTS; i++) {
            long off = CRAFT_IN_SLOTS_OFF + (long) i * CRAFT_STACK_BYTES;
            CraftStack cs = (slots != null && i < n && i < slots.length && slots[i] != null) ? slots[i] : CraftStack.EMPTY;
            if (cs.isEmpty()) {
                reg.putLongLE(off, 0L);
                reg.putIntLE(off + 8L, 0);
                reg.putIntLE(off + 12L, 0);
            } else {
                reg.putLongLE(off, cs.itemHash());
                reg.putIntLE(off + 8L, cs.count());
                reg.putIntLE(off + 12L, cs.metaId());
            }
        }
    }

    /** Reads a {@code CRF1} v1 reply from {@code reg} for a {@code width * height} grid. */
    public static CraftEvalResult readCraftEvalResult(OffHeapRegion reg, int slotCount) {
        if (reg.getIntLE(0L) != CRAFT_EVAL_MAILBOX_MAGIC || (reg.getByte(10L) & 0xFF) != CRAFT_STATUS_MATCHED) {
            return CraftEvalResult.NO_MATCH;
        }
        long rh = reg.getLongLE(CRAFT_OUT_RESULT_OFF);
        int rc = reg.getIntLE(CRAFT_OUT_RESULT_OFF + 8L);
        int rm = reg.getIntLE(CRAFT_OUT_RESULT_OFF + 12L);
        if (rh == 0L || rc <= 0 || rm == ComponentInternBridge.META_ID_INVALID) {
            return CraftEvalResult.NO_MATCH;
        }
        boolean hasRem = (reg.getByte(11L) & 0xFF) != 0;
        int n = Math.min(CRAFT_GRID_MAX_SLOTS, Math.max(0, slotCount));
        CraftStack[] rems = hasRem ? new CraftStack[n] : new CraftStack[0];
        if (hasRem) {
            for (int i = 0; i < n; i++) {
                long off = CRAFT_OUT_REM_OFF + (long) i * CRAFT_STACK_BYTES;
                long h = reg.getLongLE(off);
                int c = reg.getIntLE(off + 8L);
                int m = reg.getIntLE(off + 12L);
                if (h == 0L || c <= 0) {
                    rems[i] = CraftStack.EMPTY;
                } else if (m == ComponentInternBridge.META_ID_INVALID) {
                    return CraftEvalResult.NO_MATCH;
                } else {
                    rems[i] = new CraftStack(h, c, m);
                }
            }
        }
        return new CraftEvalResult(true, hasRem, new CraftStack(rh, rc, rm), rems);
    }

    /** Writes a {@code BEV1} v1 request into {@code reg} and clears the reply header. */
    public static void writeBlockEventRequest(
        OffHeapRegion reg, int kind, int face, int slot, int aux, int flags,
        int dim, int x, int y, int z, int srcX, int srcY, int srcZ,
        int defId, int stateId, long blockHash, long entityId,
        long itemHash, int itemCount, int itemMeta
    ) {
        reg.putIntLE(0L, BLOCK_EVENT_MAILBOX_MAGIC);
        reg.putIntLE(4L, BLOCK_EVENT_MAILBOX_VERSION);
        long b = 8L;
        reg.putByte(b, (byte) kind);
        reg.putByte(b + 1L, (byte) face);
        reg.putByte(b + 2L, (byte) slot);
        reg.putByte(b + 3L, (byte) aux);
        reg.putIntLE(b + 4L, flags);
        reg.putIntLE(b + 8L, dim);
        reg.putIntLE(b + 12L, x);
        reg.putIntLE(b + 16L, y);
        reg.putIntLE(b + 20L, z);
        reg.putIntLE(b + 24L, srcX);
        reg.putIntLE(b + 28L, srcY);
        reg.putIntLE(b + 32L, srcZ);
        reg.putIntLE(b + 36L, defId);
        reg.putIntLE(b + 40L, stateId);
        reg.putIntLE(b + 44L, 0);
        reg.putLongLE(b + 48L, blockHash);
        reg.putLongLE(b + 56L, entityId);
        reg.putLongLE(b + 64L, itemHash);
        reg.putIntLE(b + 72L, Math.max(0, itemCount));
        reg.putIntLE(b + 76L, itemMeta);
        reg.putLongLE(b + 80L, 0L);
        reg.putLongLE(b + 88L, 0L);
        reg.putIntLE(104L, 0);
        reg.putIntLE(108L, 0);
        reg.putIntLE(112L, 0);
        reg.putIntLE(116L, 0);
    }

    /** Reads a {@code BEV1} v1 reply from {@code reg}. */
    public static BlockEventReply readBlockEventReply(OffHeapRegion reg) {
        if (reg.getIntLE(0L) != BLOCK_EVENT_MAILBOX_MAGIC || reg.getIntLE(116L) == 0) {
            return BlockEventReply.PASS;
        }
        int flags = reg.getIntLE(104L) & BEV_REPLY_FLAGS_MASK;
        int dmg = Math.max(0, reg.getIntLE(108L));
        int shr = Math.max(0, reg.getIntLE(112L));
        return new BlockEventReply(flags, dmg, shr);
    }
}
