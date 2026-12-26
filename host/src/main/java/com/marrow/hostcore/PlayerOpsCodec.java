package com.marrow.hostcore;

/**
 * Pure {@code java.base} wire constants and codecs for {@link HostAbi#CMD_PLAYER_OP} (opcode 45)
 * and synchronous server-thread host upcalls ({@link HostCoreRuntime#CFG_HOST_SYNC_CALL}).
 */
public final class PlayerOpsCodec {
    private PlayerOpsCodec() {}

    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code Player.causeFoodExhaustion} (12 B). */
    public static final int SUB_ADD_EXHAUSTION = 1;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: set or add {@code FoodData} fields (20 B). */
    public static final int SUB_SET_FOOD = 2;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code LivingEntity.heal} (12 B). */
    public static final int SUB_HEAL = 3;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code LivingEntity.setHealth} (12 B). */
    public static final int SUB_SET_HEALTH = 4;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code LivingEntity.removeAllEffects} (8 B). */
    public static final int SUB_CLEAR_EFFECTS = 5;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code Entity.clearFire} (8 B). */
    public static final int SUB_CLEAR_FIRE = 6;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: player arm swing animation (12 B). */
    public static final int SUB_SWING = 7;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code ServerPlayer.awardStat} (24 B). */
    public static final int SUB_AWARD_STAT = 8;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: per-player system or actionbar message (12 + len B). */
    public static final int SUB_MESSAGE = 9;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code PlayerAdvancements.award} (12 + adv + crit B). */
    public static final int SUB_GRANT_ADVANCEMENT = 10;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code LivingEntity.take(Entity, int)} pickup packet (20 B). */
    public static final int SUB_TAKE_ENTITY = 11;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: set {@code Player.takeXpDelay} (12 B). */
    public static final int SUB_SET_XP_DELAY = 12;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: batch Mending ({@code REPAIR_WITH_XP}) + XP grant (20 + 12*n B). */
    public static final int SUB_ABSORB_XP_BATCH = 13;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code ExperienceOrb.award(ServerLevel, Vec3, int)} (40 B). */
    public static final int SUB_SPAWN_XP_ORB = 14;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code ServerLevel.sendParticles} (88 B). */
    public static final int SUB_SPAWN_PARTICLE = 15;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: lossless full-hash + {@code meta_id} exact-velocity {@code ItemEntity} spawn (88 B). */
    public static final int SUB_DROP_ITEM_EX = 16;
    /** Exact byte length of {@link #SUB_DROP_ITEM_EX} (88 B). */
    public static final int DROP_ITEM_EX_CMD_BYTES = 88;
    /** Maximum {@code ItemEntity} stacks allowed per {@link #SUB_DROP_ITEM_EX} or {@link HostAbi#CMD_DROP_ITEMS} record. */
    public static final int DROP_ITEM_EX_MAX_ENTITIES = 256;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code LivingEntity.heal} (20 B). */
    public static final int SUB_ENTITY_HEAL = 17;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code Entity.setRemainingFireTicks} / {@code clearFire} (20 B). */
    public static final int SUB_ENTITY_SET_FIRE = 18;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: {@code LivingEntity.knockback} (36 B). */
    public static final int SUB_ENTITY_KNOCKBACK = 19;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: spawn and shoot an {@code ENT_BASE_THROWN_ITEM} projectile (60 B). */
    public static final int SUB_SPAWN_PROJECTILE = 20;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: append a runtime single-pool jigsaw entry (28 + pool + tmpl B). */
    public static final int SUB_JIGSAW_POOL_ADD = 21;
    /** Exact byte length of {@link #SUB_SPAWN_PROJECTILE} (60 B). */
    public static final int SPAWN_PROJECTILE_CMD_BYTES = 60;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: spawn an arbitrary summonable {@code EntityType} with bounded SNBT (56 + len B). */
    public static final int SUB_SPAWN_ENTITY_NBT = 22;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: set or clear a player's {@code ItemCooldowns} entry (20 B). */
    public static final int SUB_SET_ITEM_COOLDOWN = 23;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: set or clear a {@code RandomizableContainer} loot table (36 + len B). */
    public static final int SUB_SET_CONTAINER_LOOT_TABLE = 24;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: emit a {@code GameEvent} into a {@code ServerLevel} (52 B). */
    public static final int SUB_EMIT_GAME_EVENT = 25;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: set or clear a {@code MarrowPlainEntity} custom relative AABB (64 B). */
    public static final int SUB_ENTITY_SET_AABB = 26;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: set or clear a {@code MarrowPlainEntity} pick-result stack (28 B). */
    public static final int SUB_ENTITY_SET_PICK_ITEM = 27;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: set {@code invulnerableTime} and {@code damageCooldownTime} (20 B). */
    public static final int SUB_ENTITY_SET_INVULN_TIME = 28;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: call {@code Player.resetAttackStrengthTicker()} (8 B). */
    public static final int SUB_PLAYER_RESET_ATTACK_STRENGTH = 29;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: open (flag {@code 1}) or close a mod screen in the player's own game (32 B). */
    public static final int SUB_SCREEN = 30;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: least-privilege {@code SpawnerBlockEntity} entity type write (36 + slen B). */
    public static final int SUB_SET_SPAWNER_ENTITY = 31;
    /** {@link HostAbi#CMD_PLAYER_OP} sub-op: least-privilege plain-text {@code SignBlockEntity} line write (36 + slen B). */
    public static final int SUB_SET_SIGN_TEXT = 32;
    /** Exact byte length of {@link #SUB_SCREEN}: header, {@code screen:u16, pad:u16, dim:i32, pos64:u64, owner_mod_hash:u64}. */
    public static final int SCREEN_CMD_BYTES = 32;
    /** Fixed header byte length of {@link #SUB_JIGSAW_POOL_ADD} (28 B). */
    public static final int JIGSAW_POOL_ADD_HDR_BYTES = 28;
    /** Fixed header byte length of {@link #SUB_SPAWN_ENTITY_NBT} (56 B). */
    public static final int SPAWN_ENTITY_NBT_HDR_BYTES = 56;
    /** Exact byte length of {@link #SUB_SET_ITEM_COOLDOWN} (20 B). */
    public static final int SET_ITEM_COOLDOWN_CMD_BYTES = 20;

    /** {@link #SUB_SET_FOOD} flag bit 0: update food level. */
    public static final int FOOD_MASK_FOOD = 1;
    /** {@link #SUB_SET_FOOD} flag bit 1: update saturation level. */
    public static final int FOOD_MASK_SATURATION = 1 << 1;
    /** {@link #SUB_SET_FOOD} flag bit 2: update exhaustion level. */
    public static final int FOOD_MASK_EXHAUSTION = 1 << 2;
    /** {@link #SUB_SET_FOOD} flag bit 3: treat selected fields as signed deltas. */
    public static final int FOOD_MASK_ADD = 1 << 3;
    /** Bitmask of the three selectable {@code FoodData} fields. */
    public static final int FOOD_MASK_FIELDS = FOOD_MASK_FOOD | FOOD_MASK_SATURATION | FOOD_MASK_EXHAUSTION;
    /** Bitmask of all valid {@code FOOD_MASK_*} bits. */
    public static final int FOOD_MASK_ALL = FOOD_MASK_FIELDS | FOOD_MASK_ADD;

    /** Sentinel slot selecting the player's currently selected main-hand hotbar slot. */
    public static final int SLOT_MAIN_HAND = 0xFFFE;
    /** Sentinel slot selecting the player's offhand slot (40). */
    public static final int SLOT_OFF_HAND = 0xFFFD;

    /** Hand discriminant: main hand. */
    public static final int HAND_MAIN = 0;
    /** Hand discriminant: offhand. */
    public static final int HAND_OFF = 1;

    /** {@link #SUB_AWARD_STAT} stat type: {@code Stats.BLOCK_MINED}. */
    public static final int STAT_BLOCK_MINED = 0;
    /** {@link #SUB_AWARD_STAT} stat type: {@code Stats.ITEM_USED}. */
    public static final int STAT_ITEM_USED = 1;
    /** {@link #SUB_AWARD_STAT} stat type: {@code Stats.ITEM_CRAFTED}. */
    public static final int STAT_ITEM_CRAFTED = 2;
    /** {@link #SUB_AWARD_STAT} stat type: {@code Stats.ITEM_BROKEN}. */
    public static final int STAT_ITEM_BROKEN = 3;
    /** {@link #SUB_AWARD_STAT} stat type: {@code Stats.ITEM_PICKED_UP}. */
    public static final int STAT_ITEM_PICKED_UP = 4;
    /** {@link #SUB_AWARD_STAT} stat type: {@code Stats.ITEM_DROPPED}. */
    public static final int STAT_ITEM_DROPPED = 5;
    /** {@link #SUB_AWARD_STAT} stat type: {@code Stats.CUSTOM}. */
    public static final int STAT_CUSTOM = 6;

    /** {@link #SUB_MESSAGE} format: literal text (supports legacy section formatting codes). */
    public static final int MSG_FMT_LITERAL = 0;
    /** {@link #SUB_MESSAGE} format: JSON text component (click events rejected). */
    public static final int MSG_FMT_JSON = 1;
    /** {@link #SUB_MESSAGE} format: translation key ({@code Component.translatable}). */
    public static final int MSG_FMT_TRANSLATABLE = 2;
    /** Maximum UTF-8 byte length of a {@link #SUB_MESSAGE} payload. */
    public static final int MSG_MAX_BYTES = 4096;

    /** Maximum UTF-8 byte length of an advancement ID or criterion name. */
    public static final int ADVANCEMENT_STR_MAX_BYTES = 256;

    /** Inclusive start of {@link PlayerOpsCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int PLAYER_SYNC_OP_BASE = 1;
    /** Inclusive end of {@link PlayerOpsCodec}'s reserved {@code CFG_HOST_SYNC_CALL} range (see {@link HostCallCodec}). */
    public static final int PLAYER_SYNC_OP_END = 49;

    /** Synchronous host upcall opcode: {@code ItemStack.hurtAndBreak}. */
    public static final int SYNC_OP_DAMAGE_PLAYER_ITEM = 1;
    /** Synchronous host upcall opcode: read a player's 27-slot Ender Chest. */
    public static final int SYNC_OP_ENDER_CHEST_SLOTS = 2;
    /** Synchronous host upcall opcode: read {@code ExperienceOrb} {@code value/count/age/health}. */
    public static final int SYNC_OP_XP_ORB_GET = 3;
    /** Synchronous host upcall opcode: update {@code ExperienceOrb} {@code value/count/age}. */
    public static final int SYNC_OP_XP_ORB_SET = 4;
    /** Synchronous host upcall opcode: read mod-scoped entity {@code CUSTOM_DATA} byte array. */
    public static final int SYNC_OP_ENTITY_DATA_GET = 5;
    /** Synchronous host upcall opcode: write or delete mod-scoped entity {@code CUSTOM_DATA} byte array. */
    public static final int SYNC_OP_ENTITY_DATA_SET = 6;
    /** Synchronous host upcall opcode: read extended {@code EntityDetails}. */
    public static final int SYNC_OP_ENTITY_DETAILS = 7;
    /** Synchronous host upcall opcode: read active {@code LivingEntity} status effects. */
    public static final int SYNC_OP_ENTITY_EFFECTS = 8;
    /** Synchronous host upcall opcode: read plain UTF-8 {@code Entity.getName()}. */
    public static final int SYNC_OP_ENTITY_DISPLAY_NAME = 9;
    /** Synchronous host upcall opcode: resolve last-known player username for a UUID. */
    public static final int SYNC_OP_USERNAME_FOR_UUID = 10;
    /** Synchronous host upcall opcode: query {@code BlockSoundSet} for a block state ID. */
    public static final int SYNC_OP_BLOCK_SOUNDS = 11;
    /** Synchronous host upcall opcode: atomically split/take items from a live {@code ItemEntity}. */
    public static final int SYNC_OP_ENTITY_ITEM_TAKE = 12;
    /** Synchronous host upcall opcode: read loaded {@code BeehiveBlockEntity} state. */
    public static final int SYNC_OP_BEEHIVE_INFO = 13;
    /** Synchronous host upcall opcode: read {@code NeutralMob} persistent anger state. */
    public static final int SYNC_OP_ENTITY_ANGER = 14;
    /** Synchronous host upcall opcode: read vanilla {@code Bee} nectar, sting, hive, and flower state. */
    public static final int SYNC_OP_BEE_INFO = 15;
    /** Synchronous host upcall opcode: steer a live {@code Mob} via {@code PathNavigation.moveTo}. */
    public static final int SYNC_OP_ENTITY_MOVE_TO = 16;
    /** Synchronous host upcall opcode: stop a live {@code Mob}'s {@code PathNavigation}. */
    public static final int SYNC_OP_ENTITY_STOP_NAV = 17;
    /** Synchronous host upcall opcode: aim a live {@code Mob}'s {@code LookControl.setLookAt}. */
    public static final int SYNC_OP_ENTITY_LOOK_AT = 18;
    /** Synchronous host upcall opcode: set or clear {@code NeutralMob} persistent anger. */
    public static final int SYNC_OP_ENTITY_SET_ANGER = 19;
    /** Synchronous host upcall opcode: read active death-event text (plain, JSON, or {@code msgId}). */
    public static final int SYNC_OP_DEATH_EVENT_TEXT = 20;
    /** Synchronous host upcall opcode: read a dimension's {@code WorldBorder} snapshot (80 B). */
    public static final int SYNC_OP_WORLD_BORDER = 21;
    /** Synchronous host upcall opcode: read a player's remaining {@code ItemCooldowns} fraction. */
    public static final int SYNC_OP_PLAYER_ITEM_COOLDOWN = 22;
    /** Synchronous host upcall opcode: parse bounded SNBT into an interned {@code MCP1} component patch. */
    public static final int SYNC_OP_COMPONENT_INTERN_SNBT = 23;
    /** Synchronous host upcall opcode: set/reset runtime {@code useDuration} and {@code isEnabled} on a Marrow item. */
    public static final int SYNC_OP_ITEM_SET_RUNTIME_PROPS = 24;
    /** Synchronous host upcall opcode: stage a {@code meta_id} patch onto the active {@code onCraftedBy} stack. */
    public static final int SYNC_OP_ITEM_CRAFTED_SET_META = 25;
    /** Synchronous host upcall opcode: reversibly override default {@code MAX_STACK_SIZE} / {@code FOOD} on an item. */
    public static final int SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS = 26;
    /** Synchronous host upcall opcode: set or clear a runtime {@code VoxelShape} override on a Marrow block. */
    public static final int SYNC_OP_BLOCK_SET_SHAPE_OVERRIDE = 27;
    /** Open an owner-only vanilla server-side menu for a player (for example Ender Chest). */
    public static final int SYNC_OP_OPEN_VANILLA_MENU = 28;
    /** Write or clear {@code minecraft:container} while preserving sibling {@code MCP1} entries. */
    public static final int SYNC_OP_COMPONENT_SET_CONTAINER = 29;
    /** Query vanilla scoreboard {@code PlayerTeam} for an online player UUID (server + client). */
    public static final int SYNC_OP_PLAYER_TEAM = 30;
    /** Read-only query for a {@code ServerPlayer}'s active vanilla container menu and menu invalidation sequence. */
    public static final int SYNC_OP_PLAYER_OPEN_MENU = 31;
    /**
     * Server-only: synchronously spawn a summonable {@code EntityType} with bounded UTF-8 SNBT up to
     * {@link CombatEntityCodec#ENTITY_SAVE_SNBT_MAX_BYTES} (64 KiB). Request is {@code 40 + len} B;
     * response is 8 B live {@code EntityId} ({@code 0} on refusal).
     */
    public static final int SYNC_OP_SPAWN_ENTITY_NBT = 32;
    /**
     * Server-only: synchronously set a {@code ServerPlayer}'s game mode via
     * {@code ServerPlayer.setGameMode} (idempotent when already in that mode).
     * Request is 5 B ({@code mc_id:u32 @ 0, mode:u8 @ 4}); response is 1 B ({@code 1} ok, {@code 0} refused).
     */
    public static final int SYNC_OP_PLAYER_SET_GAME_MODE = 33;

    /** Exact request byte size of {@link #SYNC_OP_PLAYER_SET_GAME_MODE} ({@code mc_id:u32, mode:u8}). */
    public static final int PLAYER_SET_GAME_MODE_REQ_BYTES = 5;
    /** Exact response byte size of {@link #SYNC_OP_PLAYER_SET_GAME_MODE} ({@code ok:u8}). */
    public static final int PLAYER_SET_GAME_MODE_RESP_BYTES = 1;
    /**
     * Server-only: synchronously use a loaded block as a {@code ServerPlayer} via
     * {@code ServerPlayerGameMode.useItemOn} with {@code ItemStack.EMPTY} and {@code MAIN_HAND}.
     * Request is 21 B ({@code mc_id:u32 @ 0, dim:i32 @ 4, x:i32 @ 8, y:i32 @ 12, z:i32 @ 16, face:u8 @ 20});
     * response is 1 B ({@code 1} when {@code InteractionResult.consumesAction()}, {@code 0} otherwise).
     */
    public static final int SYNC_OP_PLAYER_USE_BLOCK = 35;

    /** Exact request byte size of {@link #SYNC_OP_PLAYER_USE_BLOCK} ({@code mc_id:u32, dim/x/y/z:i32, face:u8}). */
    public static final int PLAYER_USE_BLOCK_REQ_BYTES = 21;
    /** Exact response byte size of {@link #SYNC_OP_PLAYER_USE_BLOCK} ({@code ok:u8}). */
    public static final int PLAYER_USE_BLOCK_RESP_BYTES = 1;
    /** Maximum nested (and deferred block-event-chained) {@link #SYNC_OP_PLAYER_USE_BLOCK} depth per thread. */
    public static final int PLAYER_USE_BLOCK_MAX_DEPTH = 4;

    /**
     * Read-only query for {@code Entity.getEyeHeight()} on the server or client thread.
     * Request is 8 B ({@code entity_id: u64}); response is 1 B ({@code 0}) when absent or 5 B
     * ({@code 1}, {@code eye_height: f32} LE) when present.
     */
    public static final int SYNC_OP_ENTITY_EYE_HEIGHT = 34;

    /** Exact request byte size of {@link #SYNC_OP_ENTITY_EYE_HEIGHT} ({@code entity_id: u64}). */
    public static final int ENTITY_EYE_HEIGHT_REQ_BYTES = 8;
    /** Exact response byte size of {@link #SYNC_OP_ENTITY_EYE_HEIGHT} when present ({@code present: u8, eye_height: f32}). */
    public static final int ENTITY_EYE_HEIGHT_RESP_BYTES = 5;

    /**
     * Server-only, read-only: read a {@code ServerPlayer}'s stored respawn block configuration
     * ({@code ServerPlayer.getRespawnConfig()}) without loading chunks. Request is 4 B
     * ({@code mc_id:u32 @ 0}); response is 0 B when absent/refused, or 25 B when present
     * ({@code dim:i32, x:i32, y:i32, z:i32, yaw:f32, pitch:f32, forced:u8}).
     */
    public static final int SYNC_OP_PLAYER_RESPAWN = 36;

    /** Exact request byte size of {@link #SYNC_OP_PLAYER_RESPAWN} ({@code mc_id:u32}). */
    public static final int PLAYER_RESPAWN_REQ_BYTES = 4;
    /** Exact response byte size of {@link #SYNC_OP_PLAYER_RESPAWN} when present. */
    public static final int PLAYER_RESPAWN_RESP_BYTES = 25;

    /**
     * Common (server and client thread), read-only: read synced {@code VillagerData} for a
     * {@code VillagerDataHolder} ({@code Villager} or {@code ZombieVillager}) without loading
     * chunks or reading NBT. Request is 8 B ({@code entity_id:u64}); response is 1 B ({@code 0})
     * when absent, or {@code 29 + name_len + key_len} B when present.
     */
    public static final int SYNC_OP_VILLAGER_INFO = 37;

    /** Exact request byte size of {@link #SYNC_OP_VILLAGER_INFO} ({@code entity_id:u64}). */
    public static final int VILLAGER_INFO_REQ_BYTES = 8;
    /**
     * Fixed header byte size of a present {@link #SYNC_OP_VILLAGER_INFO} response
     * ({@code present:u8, profession_hash:u64, type_hash:u64, level:u32, flags:u32, name_len:u16, key_len:u16}).
     */
    public static final int VILLAGER_INFO_HDR_BYTES = 29;
    /** Maximum retained UTF-8 byte length of {@code profession_name} in {@link #SYNC_OP_VILLAGER_INFO}. */
    public static final int VILLAGER_INFO_MAX_NAME_BYTES = 256;
    /** Maximum retained UTF-8 byte length of {@code profession_key} in {@link #SYNC_OP_VILLAGER_INFO}. */
    public static final int VILLAGER_INFO_MAX_KEY_BYTES = 256;
    /** Maximum total response byte size of {@link #SYNC_OP_VILLAGER_INFO} ({@code 29 + 256 + 256}). */
    public static final int VILLAGER_INFO_MAX_RESP_BYTES = 541;
    /** {@link #SYNC_OP_VILLAGER_INFO} flag bit 0: {@code VillagerProfession.workSound()} is non-null. */
    public static final int VILLAGER_FLAG_HAS_WORK_SOUND = 1;
    /** Bitmask of all valid {@link #SYNC_OP_VILLAGER_INFO} flag bits. */
    public static final int VILLAGER_FLAG_MASK = VILLAGER_FLAG_HAS_WORK_SOUND;

    /**
     * Server-only, read-only: read an already loaded {@code Villager}'s restock state directly from
     * {@code AbstractVillager.offers}, {@code Villager.numberOfRestocksToday}, and
     * {@code Villager.lastRestockGameTime} without calling {@code getOffers()} or loading chunks.
     * Request is 8 B ({@code entity_id:u64}); response is 1 B ({@code 0}) when absent, or 22 B when
     * present ({@code present:u8, has_used_offer:u8, restocks_today:u32, last_restock_game_time:i64, game_time:i64}).
     */
    public static final int SYNC_OP_VILLAGER_RESTOCK = 38;

    /** Exact request byte size of {@link #SYNC_OP_VILLAGER_RESTOCK} ({@code entity_id:u64}). */
    public static final int VILLAGER_RESTOCK_REQ_BYTES = 8;
    /** Exact response byte size of {@link #SYNC_OP_VILLAGER_RESTOCK} when present. */
    public static final int VILLAGER_RESTOCK_RESP_BYTES = 22;

    /**
     * Server-only, read-only: read up to {@link ServerEventCodec#ENTITY_MAX_EFFECTS} ({@code 64})
     * active {@code LivingEntity} status effects with exact {@code MobEffectCategory} and monotonic
     * elapsed milliseconds since application and latest accepted update (no wall clock, no NBT, no
     * chunk loads). Request is 12 B ({@code entity_id:u64 @ 0, max_count:u32 @ 8}); response is
     * {@code 4 + count * 40} B (at most {@code 2564} B, fitting inside the 4096 B FFM sync scratch
     * buffer).
     */
    public static final int SYNC_OP_ENTITY_EFFECTS_EX = 39;

    /** Exact request byte size of {@link #SYNC_OP_ENTITY_EFFECTS_EX} ({@code entity_id:u64, max_count:u32}). */
    public static final int ENTITY_EFFECTS_EX_REQ_BYTES = 12;
    /** Maximum response byte size of {@link #SYNC_OP_ENTITY_EFFECTS_EX} ({@code 4 + 64 * 40 = 2564}). */
    public static final int ENTITY_EFFECTS_EX_MAX_RESP_BYTES =
        4 + ServerEventCodec.ENTITY_MAX_EFFECTS * ServerEventCodec.ENTITY_EFFECT_EX_BYTES;

    /**
     * Server-only, read-only: read an already loaded {@code Chicken}'s {@code eggTime},
     * {@code Armadillo}'s {@code scuteTime}, or {@code Sniffer}'s remaining
     * {@code MemoryModuleType.SNIFF_COOLDOWN} expiry ticks without reflection, chunk loads, writes,
     * or NBT. Request is 8 B ({@code entity_id:u64}); response is 1 B ({@code 0}) when absent, or
     * 10 B when present ({@code present:u8, kind:u8, ticks:i64}).
     */
    public static final int SYNC_OP_ENTITY_DROP_TIMER = 40;

    /** Exact request byte size of {@link #SYNC_OP_ENTITY_DROP_TIMER} ({@code entity_id:u64}). */
    public static final int ENTITY_DROP_TIMER_REQ_BYTES = 8;
    /** Exact response byte size of {@link #SYNC_OP_ENTITY_DROP_TIMER} when present. */
    public static final int ENTITY_DROP_TIMER_RESP_BYTES = 10;
    /** {@link #SYNC_OP_ENTITY_DROP_TIMER} kind: {@code Chicken.eggTime}. */
    public static final int ENTITY_DROP_TIMER_EGG = 1;
    /** {@link #SYNC_OP_ENTITY_DROP_TIMER} kind: {@code Armadillo.scuteTime}. */
    public static final int ENTITY_DROP_TIMER_SCUTE = 2;
    /** {@link #SYNC_OP_ENTITY_DROP_TIMER} kind: {@code Sniffer} {@code SNIFF_COOLDOWN} remaining TTL. */
    public static final int ENTITY_DROP_TIMER_SNIFF = 3;

    /**
     * Common (server and client thread), read-only: read {@code Block.getId(BlockState)} for a
     * loaded {@code Display.BlockDisplay} or {@code FallingBlockEntity} without loading chunks or
     * reading NBT. Request is 8 B ({@code entity_id:u64}); response is 1 B ({@code 0}) when absent
     * or 5 B ({@code 1}, {@code state_id:u32} LE, including {@code 0} for {@code minecraft:air})
     * when present.
     */
    public static final int SYNC_OP_ENTITY_BLOCK_STATE = 41;

    /** Exact request byte size of {@link #SYNC_OP_ENTITY_BLOCK_STATE} ({@code entity_id:u64}). */
    public static final int ENTITY_BLOCK_STATE_REQ_BYTES = 8;
    /** Exact response byte size of {@link #SYNC_OP_ENTITY_BLOCK_STATE} when present ({@code present:u8, state_id:u32}). */
    public static final int ENTITY_BLOCK_STATE_RESP_BYTES = 5;

    /**
     * Common (server and client thread), read-only: read synced {@code ZombieVillager.isConverting()}
     * ({@code DATA_CONVERTING_ID}) without loading chunks, reading NBT, or mutating state. Request
     * is 8 B ({@code entity_id:u64}); response is 1 B ({@code 0}) when absent, or 2 B
     * ({@code present:u8=1, converting:u8=0|1}) when present.
     */
    public static final int SYNC_OP_ZOMBIE_VILLAGER_CONVERTING = 42;

    /** Exact request byte size of {@link #SYNC_OP_ZOMBIE_VILLAGER_CONVERTING} ({@code entity_id:u64}). */
    public static final int ZOMBIE_VILLAGER_CONVERTING_REQ_BYTES = 8;
    /** Exact response byte size of {@link #SYNC_OP_ZOMBIE_VILLAGER_CONVERTING} when present. */
    public static final int ZOMBIE_VILLAGER_CONVERTING_RESP_BYTES = 2;

    /**
     * Server-only, read-only: read positive remaining {@code ZombieVillager.villagerConversionTime}
     * ticks while {@code ZombieVillager.isConverting()} is {@code true}, without loading chunks,
     * reading NBT, exposing {@code conversionStarter}, or mutating state. Request is 8 B
     * ({@code entity_id:u64}); response is 1 B ({@code 0}) when absent/not converting/{@code <= 0},
     * or 5 B ({@code present:u8=1, ticks:i32} LE, strictly positive) when present.
     */
    public static final int SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS = 43;

    /** Exact request byte size of {@link #SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS} ({@code entity_id:u64}). */
    public static final int ZOMBIE_VILLAGER_CONVERSION_TICKS_REQ_BYTES = 8;
    /** Exact response byte size of {@link #SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS} when present. */
    public static final int ZOMBIE_VILLAGER_CONVERSION_TICKS_RESP_BYTES = 5;

    /**
     * Common (server and client thread), read-only: read synced {@code Entity.getPose().id()} and
     * visible posture flags without loading chunks, reading AI orders or NBT, or mutating state.
     * Request is 8 B ({@code entity_id:u64}); response is 1 B ({@code 0}) when absent, or 6 B
     * ({@code present:u8=1, pose_id:u8, flags:u32} LE) when present.
     */
    public static final int SYNC_OP_ENTITY_POSE_INFO = 44;

    /** Exact request byte size of {@link #SYNC_OP_ENTITY_POSE_INFO} ({@code entity_id:u64}). */
    public static final int ENTITY_POSE_INFO_REQ_BYTES = 8;
    /** Exact response byte size of {@link #SYNC_OP_ENTITY_POSE_INFO} when present ({@code present:u8, pose_id:u8, flags:u32}). */
    public static final int ENTITY_POSE_INFO_RESP_BYTES = 6;

    /** {@link #SYNC_OP_ENTITY_POSE_INFO} flag bit 0: synced visible sitting posture ({@code TamableAnimal.isInSittingPose}, {@code Panda.isSitting}, {@code Camel.isCamelSitting}, {@code Fox.isSitting}). */
    public static final int ENTITY_POSTURE_SITTING = 1 << 0;
    /** {@link #SYNC_OP_ENTITY_POSE_INFO} flag bit 1: synced {@code LivingEntity.isSleeping()} (overridden by {@code Fox.isSleeping()}). */
    public static final int ENTITY_POSTURE_SLEEPING = 1 << 1;
    /** {@link #SYNC_OP_ENTITY_POSE_INFO} flag bit 2: synced {@code Axolotl.isPlayingDead()}. */
    public static final int ENTITY_POSTURE_PLAYING_DEAD = 1 << 2;
    /** {@link #SYNC_OP_ENTITY_POSE_INFO} flag bit 3: synced {@code Armadillo.getState() == ArmadilloState.ROLLING}. */
    public static final int ENTITY_POSTURE_ROLLING = 1 << 3;
    /**
     * Common (server and client thread), read-only: read synced {@code CopperGolem.getWeatherState()}
     * ({@code DATA_WEATHER_STATE}) without loading chunks, reading NBT, or mutating state. Request
     * is 8 B ({@code entity_id:u64}); response is 1 B ({@code 0}) when absent, or 2 B
     * ({@code present:u8=1, state:u8=0..=3}) when present.
     */
    public static final int SYNC_OP_COPPER_GOLEM_WEATHER_STATE = 45;

    /** Exact request byte size of {@link #SYNC_OP_COPPER_GOLEM_WEATHER_STATE} ({@code entity_id:u64}). */
    public static final int COPPER_GOLEM_WEATHER_STATE_REQ_BYTES = 8;
    /** Exact response byte size of {@link #SYNC_OP_COPPER_GOLEM_WEATHER_STATE} when present. */
    public static final int COPPER_GOLEM_WEATHER_STATE_RESP_BYTES = 2;
    /** {@code WeatheringCopper.WeatherState.UNAFFECTED} wire code. */
    public static final int COPPER_WEATHER_UNAFFECTED = 0;
    /** {@code WeatheringCopper.WeatherState.EXPOSED} wire code. */
    public static final int COPPER_WEATHER_EXPOSED = 1;
    /** {@code WeatheringCopper.WeatherState.WEATHERED} wire code. */
    public static final int COPPER_WEATHER_WEATHERED = 2;
    /** {@code WeatheringCopper.WeatherState.OXIDIZED} wire code. */
    public static final int COPPER_WEATHER_OXIDIZED = 3;

    /**
     * Server-only, read-only: read {@code CopperGolem.isWaxed()}
     * ({@code nextWeatheringTick == IGNORE_WEATHERING_TICK}) without loading chunks, reading NBT,
     * exposing {@code nextWeatheringTick}, or mutating state. Request is 8 B ({@code entity_id:u64});
     * response is 1 B ({@code 0}) when absent, or 2 B ({@code present:u8=1, waxed:u8=0|1}) when present.
     */
    public static final int SYNC_OP_COPPER_GOLEM_IS_WAXED = 46;

    /** Exact request byte size of {@link #SYNC_OP_COPPER_GOLEM_IS_WAXED} ({@code entity_id:u64}). */
    public static final int COPPER_GOLEM_IS_WAXED_REQ_BYTES = 8;
    /** Exact response byte size of {@link #SYNC_OP_COPPER_GOLEM_IS_WAXED} when present. */
    public static final int COPPER_GOLEM_IS_WAXED_RESP_BYTES = 2;


    /** Fixed header byte size of a {@link #SYNC_OP_SPAWN_ENTITY_NBT} request ({@code dim:i32, snbtLen:u32, x/y/z:f64, typeHash:u64}). */
    public static final int SYNC_SPAWN_ENTITY_NBT_HDR_BYTES = 40;
    /** Exact response byte size of a {@link #SYNC_OP_SPAWN_ENTITY_NBT} call (live {@code EntityId} bits or {@code 0}). */
    public static final int SYNC_SPAWN_ENTITY_NBT_RESP_BYTES = 8;

    /** Exact request byte size of {@link #SYNC_OP_PLAYER_OPEN_MENU} ({@code mc_id: u32}). */
    public static final int PLAYER_OPEN_MENU_REQ_BYTES = 4;
    /** Exact response byte size of {@link #SYNC_OP_PLAYER_OPEN_MENU} when the player is online. */
    public static final int PLAYER_OPEN_MENU_RESP_BYTES = 28;
    /** {@link #SYNC_OP_PLAYER_OPEN_MENU} flag bit 0: player has a non-inventory vanilla container menu open. */
    public static final int PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN = 1;
    /** {@link #SYNC_OP_PLAYER_OPEN_MENU} flag bit 1: {@code (dim, x, y, z)} carries a backing block position. */
    public static final int PLAYER_OPEN_MENU_FLAG_HAS_POS = 1 << 1;
    /** Bitmask of all valid {@link #SYNC_OP_PLAYER_OPEN_MENU} flag bits. */
    public static final int PLAYER_OPEN_MENU_FLAG_MASK =
        PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN | PLAYER_OPEN_MENU_FLAG_HAS_POS;
    /** Bit 2, added to the encoded {@link #SYNC_OP_PLAYER_OPEN_MENU} flags: the player's game can show mod screens. */
    public static final int PLAYER_OPEN_MENU_FLAG_SCREENS = 1 << 2;

    /** Fixed header byte size of a {@link #SYNC_OP_PLAYER_TEAM} response. */
    public static final int PLAYER_TEAM_HDR_BYTES = 24;
    /** Maximum total byte size of a {@link #SYNC_OP_PLAYER_TEAM} response. */
    public static final int PLAYER_TEAM_MAX_BYTES = 1024;
    /** Maximum UTF-8 byte length of {@code team_name} in {@link #SYNC_OP_PLAYER_TEAM}. */
    public static final int PLAYER_TEAM_MAX_NAME_BYTES = 128;
    /** Maximum UTF-8 byte length of {@code prefix} in {@link #SYNC_OP_PLAYER_TEAM}. */
    public static final int PLAYER_TEAM_MAX_PREFIX_BYTES = 256;
    /** Maximum UTF-8 byte length of {@code suffix} in {@link #SYNC_OP_PLAYER_TEAM}. */
    public static final int PLAYER_TEAM_MAX_SUFFIX_BYTES = 256;
    /** Maximum UTF-8 byte length of {@code formatted_name} in {@link #SYNC_OP_PLAYER_TEAM}. */
    public static final int PLAYER_TEAM_MAX_FORMATTED_BYTES = 360;
    /** {@link #SYNC_OP_PLAYER_TEAM} flag bit 0: player is online/known. */
    public static final int PLAYER_TEAM_FLAG_ONLINE = 1;
    /** {@link #SYNC_OP_PLAYER_TEAM} flag bit 1: player belongs to a {@code PlayerTeam}. */
    public static final int PLAYER_TEAM_FLAG_HAS_TEAM = 1 << 1;
    /** {@link #SYNC_OP_PLAYER_TEAM} flag bit 2: team has an explicit {@code TeamColor}. */
    public static final int PLAYER_TEAM_FLAG_HAS_COLOR = 1 << 2;
    /** {@link #SYNC_OP_PLAYER_TEAM} flag bit 3: {@code PlayerTeam.isAllowFriendlyFire()} is {@code true}. */
    public static final int PLAYER_TEAM_FLAG_ALLOW_FRIENDLY_FIRE = 1 << 3;
    /** Bitmask of all valid {@link #SYNC_OP_PLAYER_TEAM} flag bits. */
    public static final int PLAYER_TEAM_FLAG_MASK =
        PLAYER_TEAM_FLAG_ONLINE | PLAYER_TEAM_FLAG_HAS_TEAM
            | PLAYER_TEAM_FLAG_HAS_COLOR | PLAYER_TEAM_FLAG_ALLOW_FRIENDLY_FIRE;

    /** {@link #SYNC_OP_DEATH_EVENT_TEXT} kind: plain UTF-8 localized death message. */
    public static final int DEATH_TEXT_PLAIN = 0;
    /** {@link #SYNC_OP_DEATH_EVENT_TEXT} kind: JSON-serialized {@code Component} death message. */
    public static final int DEATH_TEXT_JSON = 1;
    /** {@link #SYNC_OP_DEATH_EVENT_TEXT} kind: {@code DamageSource.getMsgId()}. */
    public static final int DEATH_TEXT_MSG_ID = 2;
    /** Maximum UTF-8 bytes returned by {@link #SYNC_OP_DEATH_EVENT_TEXT}. */
    public static final int DEATH_TEXT_MAX_BYTES = 4096;
    /** Exact wire byte size of a {@code WorldBorderInfo} record. */
    public static final int WORLD_BORDER_WIRE_BYTES = 80;
    /**
     * Maximum UTF-8 byte length of SNBT accepted by queued {@link #SUB_SPAWN_ENTITY_NBT},
     * {@link #SYNC_OP_COMPONENT_INTERN_SNBT}, and client {@code HostQuery} callers.
     * {@link #SYNC_OP_SPAWN_ENTITY_NBT} accepts up to {@link CombatEntityCodec#ENTITY_SAVE_SNBT_MAX_BYTES}.
     */
    public static final int SNBT_MAX_BYTES = 16_384;
    /** Maximum container nesting depth of SNBT accepted by entity-spawn and component-intern SNBT ops. */
    public static final int SNBT_MAX_DEPTH = 32;
    /** Maximum total NBT tags accepted after parsing {@link #SNBT_MAX_BYTES}-bounded item/component SNBT. */
    public static final int SNBT_MAX_NODES = 2_048;
    /**
     * Maximum total NBT tags accepted after parsing entity-spawn SNBT (scaled 4x from
     * {@link #SNBT_MAX_NODES} to match {@link CombatEntityCodec#ENTITY_SAVE_SNBT_MAX_BYTES}).
     */
    public static final int ENTITY_SPAWN_SNBT_MAX_NODES = 8_192;
    /** Maximum total entities (root plus recursive {@code Passengers}) spawned by one entity-spawn SNBT call. */
    public static final int SNBT_MAX_PASSENGERS_TOTAL = 4;
    /** {@link #SYNC_OP_COMPONENT_INTERN_SNBT} kind: wrap compound in {@code minecraft:custom_data}. */
    public static final int SNBT_ITEM_CUSTOM_DATA = 0;
    /** {@link #SYNC_OP_COMPONENT_INTERN_SNBT} kind: parse compound as {@code DataComponentPatch}. */
    public static final int SNBT_ITEM_COMPONENTS = 1;
    /** Maximum cooldown duration (ticks) accepted by {@link #SUB_SET_ITEM_COOLDOWN}. */
    public static final int ITEM_COOLDOWN_MAX_TICKS = 1_000_000;
    /** Maximum runtime {@code useDuration} (ticks) accepted by {@link #SYNC_OP_ITEM_SET_RUNTIME_PROPS}. */
    public static final int ITEM_USE_DURATION_MAX_TICKS = 72_000;
    /** {@link #SYNC_OP_ITEM_SET_RUNTIME_PROPS} mask bit 0: update {@code useDuration}. */
    public static final int ITEM_RT_USE_DURATION = 1;
    /** {@link #SYNC_OP_ITEM_SET_RUNTIME_PROPS} mask bit 1: update {@code isEnabled}. */
    public static final int ITEM_RT_ENABLED = 1 << 1;
    /** Valid mask bits for {@link #SYNC_OP_ITEM_SET_RUNTIME_PROPS}. */
    public static final int ITEM_RT_ALLOW_CONTAINER_NEST = 1 << 2;
    public static final int ITEM_RT_DENY_CONTAINER_NEST = 1 << 3;
    public static final int ITEM_RT_RESET_CONTAINER_NEST = 1 << 4;
    public static final int ITEM_RT_CONTAINER_NEST_MASK =
        ITEM_RT_ALLOW_CONTAINER_NEST | ITEM_RT_DENY_CONTAINER_NEST | ITEM_RT_RESET_CONTAINER_NEST;
    /** Enable indestructible-at-1-durability clamping at runtime. */
    public static final int ITEM_RT_INDESTRUCTIBLE_ON = 1 << 5;
    /** Disable runtime indestructible-at-1-durability clamping. */
    public static final int ITEM_RT_INDESTRUCTIBLE_OFF = 1 << 6;
    public static final int ITEM_RT_MASK =
        ITEM_RT_USE_DURATION | ITEM_RT_ENABLED | ITEM_RT_CONTAINER_NEST_MASK
            | ITEM_RT_INDESTRUCTIBLE_ON | ITEM_RT_INDESTRUCTIBLE_OFF;
    /** {@link #SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS} mask bit 0: override {@code MAX_STACK_SIZE}. */
    public static final int ITEM_DEFAULT_MAX_STACK = 1;
    /** {@link #SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS} mask bit 1: override {@code FOOD}. */
    public static final int ITEM_DEFAULT_FOOD = 1 << 1;
    /** {@link #SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS} mask bit 2: remove default {@code EQUIPPABLE}. */
    public static final int ITEM_DEFAULT_CLEAR_EQUIPPABLE = 1 << 2;
    /** {@link #SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS} mask bit 3: restore original default {@code EQUIPPABLE}. */
    public static final int ITEM_DEFAULT_RESTORE_EQUIPPABLE = 1 << 3;
    /** {@link #SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS} mask bit 4: set default {@code DAMAGE_RESISTANT} to {@code #minecraft:is_fire}. */
    public static final int ITEM_DEFAULT_FIRE_IMMUNE = 1 << 4;
    /** {@link #SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS} mask bit 5: remove default {@code DAMAGE_RESISTANT}. */
    public static final int ITEM_DEFAULT_CLEAR_FIRE_IMMUNE = 1 << 5;
    /** Valid mask bits for {@link #SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS}. */
    public static final int ITEM_DEFAULT_MASK = ITEM_DEFAULT_MAX_STACK | ITEM_DEFAULT_FOOD
        | ITEM_DEFAULT_CLEAR_EQUIPPABLE | ITEM_DEFAULT_RESTORE_EQUIPPABLE
        | ITEM_DEFAULT_FIRE_IMMUNE | ITEM_DEFAULT_CLEAR_FIRE_IMMUNE;
    /** {@link #SYNC_OP_OPEN_VANILLA_MENU} kind: player's own 9x3 {@code PlayerEnderChestContainer}. */
    public static final int VANILLA_MENU_ENDER_CHEST = 0;
    /** {@link #SYNC_OP_OPEN_VANILLA_MENU} kind: portable 3x3 {@code CraftingMenu} ({@code container.crafting}). */
    public static final int VANILLA_MENU_CRAFTING = 1;
    /** Maximum slot count accepted by {@link #SYNC_OP_COMPONENT_SET_CONTAINER}. */
    public static final int CONTAINER_SET_MAX_SLOTS = 256;
    /** Maximum stack count per slot accepted by {@link #SYNC_OP_COMPONENT_SET_CONTAINER}. */
    public static final int CONTAINER_SET_MAX_COUNT = 99;
    /** Maximum {@code MAX_STACK_SIZE} accepted by {@link #SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS}. */
    public static final int ITEM_DEFAULT_MAX_STACK_CAP = 99;
    /** Maximum {@code FoodProperties.nutrition} accepted by {@link #SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS}. */
    public static final int ITEM_DEFAULT_MAX_NUTRITION = 100;
    /** Maximum {@code FoodProperties.saturation} accepted by {@link #SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS}. */
    public static final float ITEM_DEFAULT_MAX_SATURATION = 200.0f;
    /** Exact wire byte size of one {@code BlockShapeBox} (6 x {@code f32}). */
    public static final int BLOCK_SHAPE_BOX_BYTES = 24;
    /** Maximum {@code BlockShapeBox} entries accepted by {@link #SYNC_OP_BLOCK_SET_SHAPE_OVERRIDE}. */
    public static final int BLOCK_SHAPE_MAX_BOXES = 32;

    /**
     * Quote-aware lexical pre-scan for a trimmed SNBT compound string. Rejects non-compound roots,
     * unclosed quotes, unbalanced {@code {}}/ {@code []}, and nesting deeper than {@code maxDepth}
     * before invoking {@code TagParser.parseCompoundFully}.
     */
    public static boolean checkSnbtLexicalBounds(String trimmed, int maxDepth) {
        if (trimmed == null || trimmed.isEmpty() || maxDepth <= 0) {
            return false;
        }
        if (trimmed.charAt(0) != '{' || trimmed.charAt(trimmed.length() - 1) != '}') {
            return false;
        }
        int depth = 0;
        char quote = 0;
        boolean escape = false;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (quote != 0) {
                if (escape) {
                    escape = false;
                } else if (c == '\\') {
                    escape = true;
                } else if (c == quote) {
                    quote = 0;
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{' || c == '[') {
                depth++;
                if (depth > maxDepth) {
                    return false;
                }
            } else if (c == '}' || c == ']') {
                depth--;
                if (depth < 0) {
                    return false;
                }
            }
        }
        return quote == 0 && !escape && depth == 0;
    }

    /**
     * Validates framing, UTF-8 byte-length cap ({@link CombatEntityCodec#ENTITY_SAVE_SNBT_MAX_BYTES}),
     * non-zero {@code typeHash}, and finite {@code (x, y, z)} coordinates for a
     * {@link #SYNC_OP_SPAWN_ENTITY_NBT} request buffer.
     */
    public static boolean isValidSyncSpawnEntityNbtRequest(byte[] in, int inLen) {
        if (in == null || inLen < SYNC_SPAWN_ENTITY_NBT_HDR_BYTES || inLen > in.length) {
            return false;
        }
        int snbtLen = le32(in, 4);
        if (snbtLen < 0 || snbtLen > CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES
            || SYNC_SPAWN_ENTITY_NBT_HDR_BYTES + snbtLen != inLen) {
            return false;
        }
        double x = Double.longBitsToDouble(le64(in, 8));
        double y = Double.longBitsToDouble(le64(in, 16));
        double z = Double.longBitsToDouble(le64(in, 24));
        long typeHash = le64(in, 32);
        return typeHash != 0L && Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }

    /** Returns {@code true} when {@code mode} is in {@code GAME_MODE_SURVIVAL..=GAME_MODE_SPECTATOR} ({@code 0..3}). */
    public static boolean isValidGameMode(int mode) {
        return mode >= PlayerInvSync.GAME_MODE_SURVIVAL && mode <= PlayerInvSync.GAME_MODE_SPECTATOR;
    }

    /** Returns {@code true} when {@code face} is in {@code FACE_DOWN..=FACE_EAST} ({@code 0..5}). */
    public static boolean isValidBlockFace(int face) {
        return face >= 0 && face <= 5;
    }

    /** Returns {@code true} when {@code op} falls in {@link PlayerOpsCodec}'s reserved {@code 1..49} sync range. */
    public static boolean isPlayerSyncOp(int op) {
        return op >= PLAYER_SYNC_OP_BASE && op <= PLAYER_SYNC_OP_END;
    }

    /** Exact request byte size of {@link #SYNC_OP_DAMAGE_PLAYER_ITEM}. */
    public static final int SYNC_DAMAGE_REQ_BYTES = 12;
    /** Exact response byte size of {@link #SYNC_OP_DAMAGE_PLAYER_ITEM}. */
    public static final int SYNC_DAMAGE_RESP_BYTES = 36;
    /** Exact request byte size of {@link #SYNC_OP_ENDER_CHEST_SLOTS}. */
    public static final int SYNC_ENDER_REQ_BYTES = 8;
    /** Number of slots in a vanilla Ender Chest. */
    public static final int ENDER_CHEST_SLOTS = 27;
    /** Fixed byte size of one serialized {@code ContainerSlot} (32 B). */
    public static final int CONTAINER_SLOT_BYTES = 32;

    /** {@code ContainerSlot.flags} bit 0: enchantment glint ({@code ItemStack.hasFoil}). */
    public static final int CONTAINER_SLOT_FLAG_GLINT = 1;
    /** {@code ContainerSlot.flags} bit 1: {@code minecraft:unbreakable}. */
    public static final int CONTAINER_SLOT_FLAG_UNBREAKABLE = 1 << 1;
    /** {@code ContainerSlot.flags} bit 2: {@code minecraft:container}. */
    public static final int CONTAINER_SLOT_FLAG_HAS_CONTAINER = 1 << 2;
    /** {@code ContainerSlot.flags} bit 3: {@code minecraft:bundle_contents}. */
    public static final int CONTAINER_SLOT_FLAG_HAS_BUNDLE = 1 << 3;
    /** {@code ContainerSlot.flags} bit 4: {@code minecraft:container_loot}. */
    public static final int CONTAINER_SLOT_FLAG_HAS_LOOT_TABLE = 1 << 4;
    /** {@code ContainerSlot.flags} bit 5: {@code minecraft:tooltip_display} with {@code hideTooltip}. */
    public static final int CONTAINER_SLOT_FLAG_HIDE_TOOLTIP = 1 << 5;
    /** Bitmask of all defined {@code CONTAINER_SLOT_FLAG_*} bits. */
    public static final int CONTAINER_SLOT_FLAG_MASK = 0x003F;

    /** Maximum nesting depth allowed when validating JSON text components. */
    public static final int JSON_COMPONENT_MAX_DEPTH = 16;
    /** Maximum total JSON value nodes allowed when validating JSON text components. */
    public static final int JSON_COMPONENT_MAX_NODES = 256;

    /** Encodes one 32-byte little-endian {@code ContainerSlot} into {@code dst} at {@code off}. */
    public static int encodeContainerSlot(
        byte[] dst,
        int off,
        int slot,
        int flags,
        int count,
        long itemHash,
        int metaId,
        int damage,
        int maxDamage
    ) {
        if (dst == null || off < 0 || dst.length - off < CONTAINER_SLOT_BYTES) {
            return 0;
        }
        putLe16(dst, off, slot);
        if (count <= 0 || itemHash == 0L) {
            putLe16(dst, off + 2, 0);
            putLe32(dst, off + 4, 0);
            putLe64(dst, off + 8, 0L);
            putLe32(dst, off + 16, 0);
            putLe32(dst, off + 20, 0);
            putLe32(dst, off + 24, 0);
            putLe32(dst, off + 28, 0);
            return CONTAINER_SLOT_BYTES;
        }
        putLe16(dst, off + 2, flags & CONTAINER_SLOT_FLAG_MASK);
        putLe32(dst, off + 4, count);
        putLe64(dst, off + 8, itemHash);
        putLe32(dst, off + 16, metaId);
        putLe32(dst, off + 20, Math.max(0, damage));
        putLe32(dst, off + 24, Math.max(0, maxDamage));
        putLe32(dst, off + 28, 0);
        return CONTAINER_SLOT_BYTES;
    }

    /** Encodes one 36-byte {@link #SYNC_OP_DAMAGE_PLAYER_ITEM} response into {@code dst} at {@code off}. */
    public static int encodeDamageResponse(
        byte[] dst,
        int off,
        boolean applied,
        boolean broke,
        int resolvedSlot,
        int remaining,
        int maxDamage,
        long itemHash,
        int count,
        int maxStack,
        int metaId
    ) {
        if (dst == null || off < 0 || dst.length - off < SYNC_DAMAGE_RESP_BYTES) {
            return 0;
        }
        dst[off] = (byte) (applied ? 1 : 0);
        dst[off + 1] = (byte) (broke ? 1 : 0);
        putLe16(dst, off + 2, resolvedSlot);
        putLe32(dst, off + 4, Math.max(0, remaining));
        putLe32(dst, off + 8, Math.max(0, maxDamage));
        putLe64(dst, off + 12, itemHash);
        putLe32(dst, off + 20, Math.max(0, count));
        putLe32(dst, off + 24, Math.max(0, maxStack));
        putLe32(dst, off + 28, metaId);
        putLe32(dst, off + 32, 0);
        return SYNC_DAMAGE_RESP_BYTES;
    }

    /** Reads an unsigned 16-bit little-endian integer. */
    public static int le16(byte[] src, int off) {
        return (src[off] & 0xFF) | ((src[off + 1] & 0xFF) << 8);
    }

    /** Reads a 32-bit little-endian integer. */
    public static int le32(byte[] src, int off) {
        return (src[off] & 0xFF)
            | ((src[off + 1] & 0xFF) << 8)
            | ((src[off + 2] & 0xFF) << 16)
            | ((src[off + 3] & 0xFF) << 24);
    }

    /** Reads a 64-bit little-endian integer. */
    public static long le64(byte[] src, int off) {
        return (le32(src, off) & 0xFFFF_FFFFL) | ((le32(src, off + 4) & 0xFFFF_FFFFL) << 32);
    }

    /**
     * Encodes a {@link #SYNC_OP_PLAYER_TEAM} response (24-byte LE header + 4 UTF-8 slices, each
     * truncated cleanly on a UTF-8 codepoint boundary to its cap) into {@code dst[off..off+cap)}.
     * Returns the total encoded byte count ({@code 24..=1024}), or {@code -1} if {@code cap} is too
     * small or {@code flags} carries unknown bits.
     */
    public static int encodePlayerTeam(
        byte[] dst,
        int off,
        int cap,
        long teamNameHash,
        int colorRgb,
        int flags,
        String teamName,
        String prefix,
        String suffix,
        String formattedName
    ) {
        if (dst == null || off < 0 || cap < PLAYER_TEAM_HDR_BYTES || off > dst.length - cap
            || (flags & ~PLAYER_TEAM_FLAG_MASK) != 0) {
            return -1;
        }
        byte[] nb = utf8Bytes(teamName);
        byte[] pb = utf8Bytes(prefix);
        byte[] sb = utf8Bytes(suffix);
        byte[] fb = utf8Bytes(formattedName);
        int nlen = clampUtf8Len(nb, PLAYER_TEAM_MAX_NAME_BYTES);
        int plen = clampUtf8Len(pb, PLAYER_TEAM_MAX_PREFIX_BYTES);
        int slen = clampUtf8Len(sb, PLAYER_TEAM_MAX_SUFFIX_BYTES);
        int flen = clampUtf8Len(fb, PLAYER_TEAM_MAX_FORMATTED_BYTES);
        int total = PLAYER_TEAM_HDR_BYTES + nlen + plen + slen + flen;
        if (total > PLAYER_TEAM_MAX_BYTES || total > cap) {
            return -1;
        }
        long th = (flags & PLAYER_TEAM_FLAG_HAS_TEAM) != 0 ? teamNameHash : 0L;
        int rgb = (flags & PLAYER_TEAM_FLAG_HAS_COLOR) != 0 ? (colorRgb & 0x00FF_FFFF) : 0x00FF_FFFF;
        putLe64(dst, off, th);
        putLe32(dst, off + 8, rgb);
        putLe32(dst, off + 12, flags);
        putLe16(dst, off + 16, nlen);
        putLe16(dst, off + 18, plen);
        putLe16(dst, off + 20, slen);
        putLe16(dst, off + 22, flen);
        int p = off + PLAYER_TEAM_HDR_BYTES;
        if (nlen > 0) { System.arraycopy(nb, 0, dst, p, nlen); p += nlen; }
        if (plen > 0) { System.arraycopy(pb, 0, dst, p, plen); p += plen; }
        if (slen > 0) { System.arraycopy(sb, 0, dst, p, slen); p += slen; }
        if (flen > 0) { System.arraycopy(fb, 0, dst, p, flen); }
        return total;
    }

    /**
     * Encodes one 28-byte {@link #SYNC_OP_PLAYER_OPEN_MENU} response into {@code dst[off..off+cap)}.
     * Layout (little-endian): {@code flags:u16, container_id:u16, vanilla_gen:u32, menu_seq:u32,
     * dim:i32, x:i32, y:i32, z:i32}. Returns {@link #PLAYER_OPEN_MENU_RESP_BYTES}, or {@code -1}
     * if {@code dst}/{@code cap} is too small or {@code flags} contains unknown bits.
     */
    public static int encodePlayerOpenMenu(
        byte[] dst,
        int off,
        int cap,
        int flags,
        int containerId,
        int vanillaGen,
        int menuSeq,
        int dim,
        int x,
        int y,
        int z
    ) {
        if (dst == null || off < 0 || cap < PLAYER_OPEN_MENU_RESP_BYTES || off > dst.length - cap
            || (flags & ~PLAYER_OPEN_MENU_FLAG_MASK) != 0) {
            return -1;
        }
        boolean vanillaOpen = (flags & PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN) != 0;
        boolean hasPos = vanillaOpen && (flags & PLAYER_OPEN_MENU_FLAG_HAS_POS) != 0;
        int normFlags = (vanillaOpen ? PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN : 0)
            | (hasPos ? PLAYER_OPEN_MENU_FLAG_HAS_POS : 0);
        putLe16(dst, off, normFlags);
        putLe16(dst, off + 2, vanillaOpen ? (containerId & 0xFFFF) : 0);
        putLe32(dst, off + 4, vanillaOpen ? (vanillaGen & 0x7FFF_FFFF) : 0);
        putLe32(dst, off + 8, menuSeq);
        putLe32(dst, off + 12, vanillaOpen ? dim : 0);
        putLe32(dst, off + 16, hasPos ? x : 0);
        putLe32(dst, off + 20, hasPos ? y : 0);
        putLe32(dst, off + 24, hasPos ? z : 0);
        return PLAYER_OPEN_MENU_RESP_BYTES;
    }

    /**
     * Encodes one 25-byte {@link #SYNC_OP_PLAYER_RESPAWN} response into {@code dst[off..off+cap)}.
     * Layout (little-endian): {@code dim:i32 @ 0, x:i32 @ 4, y:i32 @ 8, z:i32 @ 12, yaw:f32 @ 16,
     * pitch:f32 @ 20, forced:u8 @ 24}. Returns {@link #PLAYER_RESPAWN_RESP_BYTES}, or {@code -1}
     * if {@code dst}/{@code cap} is invalid or {@code yaw}/{@code pitch} is non-finite.
     */
    public static int encodePlayerRespawn(
        byte[] dst,
        int off,
        int cap,
        int dim,
        int x,
        int y,
        int z,
        float yaw,
        float pitch,
        boolean forced
    ) {
        if (dst == null || off < 0 || cap < PLAYER_RESPAWN_RESP_BYTES || off > dst.length - cap
            || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return -1;
        }
        putLe32(dst, off, dim);
        putLe32(dst, off + 4, x);
        putLe32(dst, off + 8, y);
        putLe32(dst, off + 12, z);
        putLe32(dst, off + 16, Float.floatToRawIntBits(yaw));
        putLe32(dst, off + 20, Float.floatToRawIntBits(pitch));
        dst[off + 24] = (byte) (forced ? 1 : 0);
        return PLAYER_RESPAWN_RESP_BYTES;
    }

    /**
     * Encodes a present {@link #SYNC_OP_VILLAGER_INFO} response ({@code 29}-byte LE header +
     * {@code profession_name} and {@code profession_key} UTF-8 slices, each truncated on a UTF-8
     * code-point boundary to its cap) into {@code dst[off..off+cap)}. Negative {@code level} values
     * are clamped to {@code 0}. Returns the total encoded byte count ({@code 29..=541}), or
     * {@code -1} when {@code dst}/{@code off}/{@code cap} is invalid or {@code flags} has unknown bits.
     */
    public static int encodeVillagerInfo(
        byte[] dst,
        int off,
        int cap,
        long professionHash,
        long typeHash,
        int level,
        int flags,
        String professionName,
        String professionKey
    ) {
        if (dst == null || off < 0 || cap < VILLAGER_INFO_HDR_BYTES || off > dst.length - cap
            || (flags & ~VILLAGER_FLAG_MASK) != 0) {
            return -1;
        }
        byte[] nb = ItemDetailsCodec.encodeBoundedUtf8(professionName, VILLAGER_INFO_MAX_NAME_BYTES);
        byte[] kb = ItemDetailsCodec.encodeBoundedUtf8(professionKey, VILLAGER_INFO_MAX_KEY_BYTES);
        int total = VILLAGER_INFO_HDR_BYTES + nb.length + kb.length;
        if (total > VILLAGER_INFO_MAX_RESP_BYTES || total > cap) {
            return -1;
        }
        dst[off] = 1;
        putLe64(dst, off + 1, professionHash);
        putLe64(dst, off + 9, typeHash);
        putLe32(dst, off + 17, Math.max(0, level));
        putLe32(dst, off + 21, flags);
        putLe16(dst, off + 25, nb.length);
        putLe16(dst, off + 27, kb.length);
        int p = off + VILLAGER_INFO_HDR_BYTES;
        if (nb.length > 0) {
            System.arraycopy(nb, 0, dst, p, nb.length);
            p += nb.length;
        }
        if (kb.length > 0) {
            System.arraycopy(kb, 0, dst, p, kb.length);
        }
        return total;
    }

    /**
     * Encodes a present 22-byte {@link #SYNC_OP_VILLAGER_RESTOCK} response into
     * {@code dst[off..off+cap)}. Negative {@code restocksToday} values are clamped to {@code 0}.
     * Returns {@link #VILLAGER_RESTOCK_RESP_BYTES} ({@code 22}), or {@code -1} on invalid bounds.
     */
    public static int encodeVillagerRestock(
        byte[] dst,
        int off,
        int cap,
        boolean hasUsedOffer,
        int restocksToday,
        long lastRestockGameTime,
        long gameTime
    ) {
        if (dst == null || off < 0 || cap < VILLAGER_RESTOCK_RESP_BYTES || off > dst.length - cap) {
            return -1;
        }
        dst[off] = 1;
        dst[off + 1] = (byte) (hasUsedOffer ? 1 : 0);
        putLe32(dst, off + 2, Math.max(0, restocksToday));
        putLe64(dst, off + 6, lastRestockGameTime);
        putLe64(dst, off + 14, gameTime);
        return VILLAGER_RESTOCK_RESP_BYTES;
    }

    /**
     * Returns {@code true} when {@code kind} is a valid {@link #SYNC_OP_ENTITY_DROP_TIMER} timer
     * kind ({@link #ENTITY_DROP_TIMER_EGG}, {@link #ENTITY_DROP_TIMER_SCUTE}, or
     * {@link #ENTITY_DROP_TIMER_SNIFF}).
     */
    public static boolean isValidEntityDropTimerKind(int kind) {
        return kind == ENTITY_DROP_TIMER_EGG
            || kind == ENTITY_DROP_TIMER_SCUTE
            || kind == ENTITY_DROP_TIMER_SNIFF;
    }

    /**
     * Encodes a present 10-byte {@link #SYNC_OP_ENTITY_DROP_TIMER} response
     * ({@code present:u8 = 1, kind:u8, ticks:i64} LE) into {@code dst[off..off+cap)} without
     * narrowing or clamping {@code ticks}. Returns {@link #ENTITY_DROP_TIMER_RESP_BYTES}
     * ({@code 10}), or {@code -1} on invalid bounds or an unknown {@code kind}.
     */
    public static int encodeEntityDropTimer(byte[] dst, int off, int cap, int kind, long ticks) {
        if (dst == null || off < 0 || cap < ENTITY_DROP_TIMER_RESP_BYTES || off > dst.length - cap
            || !isValidEntityDropTimerKind(kind)) {
            return -1;
        }
        dst[off] = 1;
        dst[off + 1] = (byte) kind;
        putLe64(dst, off + 2, ticks);
        return ENTITY_DROP_TIMER_RESP_BYTES;
    }

    /**
     * Encodes a present 2-byte {@link #SYNC_OP_ZOMBIE_VILLAGER_CONVERTING} response into
     * {@code dst[off..off+cap)}. Returns {@link #ZOMBIE_VILLAGER_CONVERTING_RESP_BYTES} ({@code 2}),
     * or {@code -1} on invalid bounds.
     */
    public static int encodeZombieVillagerConverting(byte[] dst, int off, int cap, boolean converting) {
        if (dst == null || off < 0 || cap < ZOMBIE_VILLAGER_CONVERTING_RESP_BYTES || off > dst.length - cap) {
            return -1;
        }
        dst[off] = 1;
        dst[off + 1] = (byte) (converting ? 1 : 0);
        return ZOMBIE_VILLAGER_CONVERTING_RESP_BYTES;
    }

    /**
     * Encodes a present 5-byte {@link #SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS} response into
     * {@code dst[off..off+cap)}. Returns {@link #ZOMBIE_VILLAGER_CONVERSION_TICKS_RESP_BYTES}
     * ({@code 5}), or {@code -1} on invalid bounds or when {@code ticks <= 0}.
     */
    public static int encodeZombieVillagerConversionTicks(byte[] dst, int off, int cap, int ticks) {
        if (dst == null || off < 0 || cap < ZOMBIE_VILLAGER_CONVERSION_TICKS_RESP_BYTES
            || off > dst.length - cap || ticks <= 0) {
            return -1;
        }
        dst[off] = 1;
        putLe32(dst, off + 1, ticks);
        return ZOMBIE_VILLAGER_CONVERSION_TICKS_RESP_BYTES;
    }

    /**
     * Encodes a present 6-byte {@link #SYNC_OP_ENTITY_POSE_INFO} response into
     * {@code dst[off..off+cap)}. Returns {@link #ENTITY_POSE_INFO_RESP_BYTES} ({@code 6}), or
     * {@code -1} on invalid bounds or when {@code poseId} is outside {@code 0..255}. Preserves all
     * 32 {@code flags} bits for forward-compatible additive posture flags.
     */
    public static int encodeEntityPoseInfo(byte[] dst, int off, int cap, int poseId, int flags) {
        if (dst == null || off < 0 || cap < ENTITY_POSE_INFO_RESP_BYTES
            || off > dst.length - cap || poseId < 0 || poseId > 0xFF) {
            return -1;
        }
        dst[off] = 1;
        dst[off + 1] = (byte) poseId;
        putLe32(dst, off + 2, flags);
        return ENTITY_POSE_INFO_RESP_BYTES;
    }
    /**
     * Encodes a present 2-byte {@link #SYNC_OP_COPPER_GOLEM_WEATHER_STATE} response into
     * {@code dst[off..off+cap)}. Returns {@link #COPPER_GOLEM_WEATHER_STATE_RESP_BYTES} ({@code 2}),
     * or {@code -1} on invalid bounds or when {@code state} is outside {@code 0..=3}.
     */
    public static int encodeCopperGolemWeatherState(byte[] dst, int off, int cap, int state) {
        if (dst == null || off < 0 || cap < COPPER_GOLEM_WEATHER_STATE_RESP_BYTES
            || off > dst.length - cap
            || state < COPPER_WEATHER_UNAFFECTED || state > COPPER_WEATHER_OXIDIZED) {
            return -1;
        }
        dst[off] = 1;
        dst[off + 1] = (byte) state;
        return COPPER_GOLEM_WEATHER_STATE_RESP_BYTES;
    }

    /**
     * Encodes a present 2-byte {@link #SYNC_OP_COPPER_GOLEM_IS_WAXED} response into
     * {@code dst[off..off+cap)}. Returns {@link #COPPER_GOLEM_IS_WAXED_RESP_BYTES} ({@code 2}),
     * or {@code -1} on invalid bounds.
     */
    public static int encodeCopperGolemIsWaxed(byte[] dst, int off, int cap, boolean waxed) {
        if (dst == null || off < 0 || cap < COPPER_GOLEM_IS_WAXED_RESP_BYTES || off > dst.length - cap) {
            return -1;
        }
        dst[off] = 1;
        dst[off + 1] = (byte) (waxed ? 1 : 0);
        return COPPER_GOLEM_IS_WAXED_RESP_BYTES;
    }


    private static byte[] utf8Bytes(String s) {
        return (s == null || s.isEmpty()) ? new byte[0] : s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static int clampUtf8Len(byte[] raw, int max) {
        if (raw.length <= max) {
            return raw.length;
        }
        int n = max;
        while (n > 0 && (raw[n] & 0xC0) == 0x80) {
            n--;
        }
        return n;
    }

    /**
     * Returns {@code true} when {@code auxVal} encodes a valid 32-bit {@code meta_id}
     * ({@code 0..=0xFFFF_FFFE}), rejecting {@link ComponentInternBridge#META_ID_INVALID}
     * and any unsigned value above {@code 0xFFFF_FFFF}.
     */
    public static boolean isValidDropItemExMeta(long auxVal) {
        return (auxVal >>> 32) == 0L && (int) auxVal != ComponentInternBridge.META_ID_INVALID;
    }

    /**
     * Validates the framing and scalar fields of one 88-byte {@link #SUB_DROP_ITEM_EX}
     * {@link HostAbi#CMD_PLAYER_OP} payload (sub-op, zero sub-flags, finite position and
     * velocity, non-zero item key, positive {@code int}-bounded amount, and valid {@code meta_id}).
     */
    public static boolean isValidDropItemExPayload(byte[] payload, int offset, int length) {
        if (payload == null || offset < 0 || length != DROP_ITEM_EX_CMD_BYTES
            || offset > payload.length - DROP_ITEM_EX_CMD_BYTES) {
            return false;
        }
        if (le16(payload, offset) != SUB_DROP_ITEM_EX || le16(payload, offset + 2) != 0) {
            return false;
        }
        double x = Double.longBitsToDouble(le64(payload, offset + 16));
        double y = Double.longBitsToDouble(le64(payload, offset + 24));
        double z = Double.longBitsToDouble(le64(payload, offset + 32));
        double vx = Double.longBitsToDouble(le64(payload, offset + 40));
        double vy = Double.longBitsToDouble(le64(payload, offset + 48));
        double vz = Double.longBitsToDouble(le64(payload, offset + 56));
        long keyBits = le64(payload, offset + 64);
        long amount = le64(payload, offset + 72);
        long auxVal = le64(payload, offset + 80);
        return keyBits != 0L
            && amount > 0L
            && amount <= Integer.MAX_VALUE
            && isValidDropItemExMeta(auxVal)
            && Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
            && Double.isFinite(vx) && Double.isFinite(vy) && Double.isFinite(vz);
    }

    /**
     * Returns the number of {@code ItemEntity} stacks ({@code 1..=DROP_ITEM_EX_MAX_ENTITIES})
     * needed to split {@code amount} at {@code max(1, maxStackSize)}, or {@code -1} when
     * {@code amount} is out of range or splitting would exceed {@link #DROP_ITEM_EX_MAX_ENTITIES}.
     */
    public static int dropItemExEntityCount(long amount, int maxStackSize) {
        if (amount <= 0L || amount > Integer.MAX_VALUE) {
            return -1;
        }
        int maxStack = Math.max(1, maxStackSize);
        long needed = (amount + maxStack - 1L) / maxStack;
        return needed <= DROP_ITEM_EX_MAX_ENTITIES ? (int) needed : -1;
    }

    /** Writes a 16-bit little-endian integer. */
    public static void putLe16(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
    }

    /** Writes a 32-bit little-endian integer. */
    public static void putLe32(byte[] dst, int off, int v) {
        dst[off] = (byte) v;
        dst[off + 1] = (byte) (v >>> 8);
        dst[off + 2] = (byte) (v >>> 16);
        dst[off + 3] = (byte) (v >>> 24);
    }

    /** Writes a 64-bit little-endian integer. */
    public static void putLe64(byte[] dst, int off, long v) {
        putLe32(dst, off, (int) v);
        putLe32(dst, off + 4, (int) (v >>> 32));
    }
}
