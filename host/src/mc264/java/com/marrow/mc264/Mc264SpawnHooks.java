package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.util.Iterator;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.entity.SpawnGroupData;
import net.minecraft.world.entity.SpawnPlacements;
import net.minecraft.world.entity.monster.PatrollingMonster;
import net.minecraft.world.level.BaseSpawner;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

/**
 * Zero-tax, zero-reflection Minecraft {@code 26.4.1} hook targets for
 * {@link HostAbi#HOOK_ENTITY_SPAWN} and {@link HostQueryCodec#OP_ENTITY_TYPE_CATEGORIES}.
 *
 * <p>Every spawn hook checks vanilla rules first and gates on a single
 * {@code (activeHooksMask & HOOK_ENTITY_SPAWN) != 0L} test before reading or hashing anything.
 * {@link EntityType} hashes are cached in a flat {@code long[]} indexed by raw registry ID.
 * Chunk-generation spawns on {@code Worker-Main-*} threads use a per-thread 60-byte scratch buffer
 * and serialize through {@link HostCoreRuntime#dispatchServerEvent}.
 */
public final class Mc264SpawnHooks {
    public static final int ENT_CAT_ORDINAL_MASK = 0x0F;
    public static final int ENT_CAT_FLAG_FRIENDLY = 1 << 4;
    public static final int ENT_CAT_FLAG_PERSISTENT = 1 << 5;
    public static final int ENT_CAT_FLAG_CAN_SUMMON = 1 << 6;
    public static final int ENT_CAT_FLAG_FIRE_IMMUNE = 1 << 7;

    private static final ThreadLocal<byte[]> SCRATCH =
        ThreadLocal.withInitial(() -> new byte[ServerEventCodec.ENTITY_SPAWN_EVENT_WITH_SOURCE_BYTES]);
    private static final ThreadLocal<Mob> ACTIVE_FINALIZING_MOB = new ThreadLocal<>();
    private static final ThreadLocal<BaseSpawner> ACTIVE_BLOCK_SPAWNER = new ThreadLocal<>();
    private static final ThreadLocal<BlockPos> ACTIVE_BLOCK_SPAWNER_POS = new ThreadLocal<>();
    private static volatile long[] cachedTypeHashes = new long[0];

    private Mc264SpawnHooks() {}

    /** Clears the raw-ID-indexed {@link EntityType} hash cache on registry rebuild/swap. */
    static void resetCache() {
        cachedTypeHashes = new long[0];
    }

    /** O(1) zero-allocation lookup of {@code xxh64("ns:path", 0)} for {@code type} after warmup. */
    static long entityTypeHash(EntityType<?> type) {
        if (type == null) {
            return 0L;
        }
        int id = BuiltInRegistries.ENTITY_TYPE.getId(type);
        if (id >= 0) {
            long[] table = cachedTypeHashes;
            if (id < table.length) {
                long h = table[id];
                if (h != 0L) {
                    return h;
                }
            }
            Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            long h = key != null ? Xxh64.hash(key.toString()) : 0L;
            int need = Math.max(BuiltInRegistries.ENTITY_TYPE.size(), id + 1);
            if (id >= table.length) {
                long[] grown = java.util.Arrays.copyOf(table, need);
                grown[id] = h;
                cachedTypeHashes = grown;
            } else {
                table[id] = h;
            }
            return h;
        }
        Identifier key = EntityType.getKey(type);
        return key != null ? Xxh64.hash(key.toString()) : 0L;
    }

    /** Packs one {@link EntityType}'s {@link MobCategory} and boolean flags into a single byte. */
    static byte packEntityTypeCategory(EntityType<?> type) {
        if (type == null) {
            return (byte) (MobCategory.MISC.ordinal() & ENT_CAT_ORDINAL_MASK);
        }
        MobCategory cat = type.getCategory();
        int b = (cat != null ? cat.ordinal() : MobCategory.MISC.ordinal()) & ENT_CAT_ORDINAL_MASK;
        if (cat != null && cat.isFriendly()) {
            b |= ENT_CAT_FLAG_FRIENDLY;
        }
        if (cat != null && cat.isPersistent()) {
            b |= ENT_CAT_FLAG_PERSISTENT;
        }
        if (type.canSummon()) {
            b |= ENT_CAT_FLAG_CAN_SUMMON;
        }
        if (type.fireImmune()) {
            b |= ENT_CAT_FLAG_FIRE_IMMUNE;
        }
        return (byte) b;
    }

    /**
     * Handles {@link HostQueryCodec#OP_ENTITY_TYPE_CATEGORIES}: writes {@code total: u32 LE}
     * followed by up to {@code min(total, out.length - 4)} packed bytes aligned 1:1 with
     * {@link Mc264RegistryIds}'s {@code BuiltInRegistries.ENTITY_TYPE.listElements()} order.
     */
    static long handleEntityTypeCategoriesQuery(byte[] in, byte[] out) {
        if (out == null || out.length < 4) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        int size = BuiltInRegistries.ENTITY_TYPE.size();
        if (size < 0 || size > HostQueryCodec.MAX_ENTITY_TYPE_CATEGORIES) {
            return HostQueryCodec.ERR_OVERSIZED;
        }
        int maxCopy = out.length - 4;
        int total = 0;
        int copied = 0;
        Iterator<Holder.Reference<EntityType<?>>> it = BuiltInRegistries.ENTITY_TYPE.listElements().iterator();
        while (it.hasNext()) {
            Holder.Reference<EntityType<?>> ref = it.next();
            if (ref == null) {
                continue;
            }
            Optional<ResourceKey<EntityType<?>>> keyOpt = ref.unwrapKey();
            if (keyOpt.isEmpty() || !ref.isBound()) {
                return HostQueryCodec.ERR_NOT_FOUND;
            }
            if (copied < maxCopy) {
                out[4 + copied] = packEntityTypeCategory(ref.value());
                copied++;
            }
            total++;
            if (total > HostQueryCodec.MAX_ENTITY_TYPE_CATEGORIES) {
                return HostQueryCodec.ERR_OVERSIZED;
            }
        }
        out[0] = (byte) (total & 0xFF);
        out[1] = (byte) ((total >>> 8) & 0xFF);
        out[2] = (byte) ((total >>> 16) & 0xFF);
        out[3] = (byte) ((total >>> 24) & 0xFF);
        return 4L + copied;
    }

    /** Redirect target for {@code Mob.checkSpawnRules} in {@code NaturalSpawner.isValidPositionForMob} and {@code SpawnUtil.trySpawnMob}. */
    public static boolean onMobCheckSpawnRules(Mob mob, LevelAccessor level, EntitySpawnReason reason) {
        if (mob == null || !mob.checkSpawnRules(level, reason)) {
            return false;
        }
        ServerLevel sl = resolveServerLevel(level);
        if (sl == null) {
            return true;
        }
        return !isVetoed(ServerEventCodec.SPAWN_KIND_CHECK, reason, mob.getType(), 0,
            sl, 0, mob.getX(), mob.getY(), mob.getZ());
    }

    /** Redirect target for {@code Mob.checkSpawnRules} in {@code NaturalSpawner.spawnMobsForChunkGeneration}. */
    public static boolean onChunkGenCheckSpawnRules(Mob mob, LevelAccessor level, EntitySpawnReason reason) {
        if (mob == null || !mob.checkSpawnRules(level, reason)) {
            return false;
        }
        ServerLevel sl = resolveServerLevel(level);
        if (sl == null) {
            return true;
        }
        return !isVetoed(ServerEventCodec.SPAWN_KIND_CHECK, reason, mob.getType(),
            ServerEventCodec.SPAWN_FLAG_CHUNK_GEN, sl, 0, mob.getX(), mob.getY(), mob.getZ());
    }

    /**
     * Redirect target for {@code BaseSpawner.serverTick} inside {@code SpawnerBlockEntity.serverTick}.
     * Vanilla {@code BaseSpawner} has no owner getter, so scoping strictly at the block-entity tick
     * excludes {@code MinecartSpawner} (even at the same {@link BlockPos} or nested inside a block
     * spawner tick) and preserves the position if a mod removes the spawner block mid-tick.
     */
    public static void onSpawnerBlockEntityServerTick(BaseSpawner spawner, ServerLevel level, BlockPos pos) {
        if (spawner == null) {
            return;
        }
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            spawner.serverTick(level, pos);
            return;
        }
        runWithBlockSpawner(spawner, level, pos);
    }

    /** Runs {@code spawner.serverTick(level, pos)} with {@code (spawner, pos)} saved and restored on a stack. */
    static void runWithBlockSpawner(BaseSpawner spawner, ServerLevel level, BlockPos pos) {
        if (spawner == null) {
            return;
        }
        BaseSpawner prevSpawner = ACTIVE_BLOCK_SPAWNER.get();
        BlockPos prevPos = ACTIVE_BLOCK_SPAWNER_POS.get();
        ACTIVE_BLOCK_SPAWNER.set(spawner);
        if (pos != null) {
            ACTIVE_BLOCK_SPAWNER_POS.set(pos.immutable());
        } else {
            ACTIVE_BLOCK_SPAWNER_POS.remove();
        }
        try {
            spawner.serverTick(level, pos);
        } finally {
            if (prevSpawner != null) {
                ACTIVE_BLOCK_SPAWNER.set(prevSpawner);
            } else {
                ACTIVE_BLOCK_SPAWNER.remove();
            }
            if (prevPos != null) {
                ACTIVE_BLOCK_SPAWNER_POS.set(prevPos);
            } else {
                ACTIVE_BLOCK_SPAWNER_POS.remove();
            }
        }
    }

    /**
     * Returns the active {@code SpawnerBlockEntity} block position when {@code spawner} is the
     * innermost block-entity {@link BaseSpawner} currently ticking on this thread, or {@code null}
     * for {@code MinecartSpawner} and calls outside {@code SpawnerBlockEntity.serverTick}.
     */
    static BlockPos resolveBaseSpawnerSource(BaseSpawner spawner, BlockPos spawnerPos) {
        if (spawner == null || spawnerPos == null || ACTIVE_BLOCK_SPAWNER.get() != spawner) {
            return null;
        }
        return ACTIVE_BLOCK_SPAWNER_POS.get();
    }

    /**
     * Redirect target for {@code Mob.checkSpawnObstruction} in {@code BaseSpawner.serverTick}.
     * Covers both default-rule and {@code customSpawnRules} spawners before {@code finalizeSpawn}.
     */
    public static boolean onBaseSpawnerCheckObstruction(
        Mob mob,
        LevelReader level,
        BaseSpawner spawner,
        BlockPos spawnerPos
    ) {
        if (mob == null || !mob.checkSpawnObstruction(level)) {
            return false;
        }
        if (!(level instanceof ServerLevel sl)) {
            return true;
        }
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            return true;
        }
        return !isVetoed(rt, ServerEventCodec.SPAWN_KIND_CHECK, EntitySpawnReason.SPAWNER, mob.getType(),
            0, sl, 0, mob.getX(), mob.getY(), mob.getZ(), resolveBaseSpawnerSource(spawner, spawnerPos));
    }

    /** Redirect target for {@code SpawnPlacements.checkSpawnRules} in {@code Zombie.hurtServer}. */
    public static <T extends Entity> boolean onSpawnPlacementsCheck(
        EntityType<T> type,
        ServerLevelAccessor level,
        EntitySpawnReason reason,
        BlockPos pos,
        RandomSource random
    ) {
        return onTrialSpawnerCheckRules(type, level, reason, pos, random, null);
    }

    /** Redirect target for {@code SpawnPlacements.checkSpawnRules} in {@code TrialSpawner.spawnMob}. */
    public static <T extends Entity> boolean onTrialSpawnerCheckRules(
        EntityType<T> type,
        ServerLevelAccessor level,
        EntitySpawnReason reason,
        BlockPos pos,
        RandomSource random,
        BlockPos spawnerPos
    ) {
        if (!SpawnPlacements.checkSpawnRules(type, level, reason, pos, random)) {
            return false;
        }
        ServerLevel sl = level != null ? level.getLevel() : null;
        if (sl == null || pos == null) {
            return true;
        }
        return !isVetoed(ServerEventCodec.SPAWN_KIND_CHECK, reason, type, 0,
            sl, 0, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, spawnerPos);
    }

    /** Head-veto target for {@code EntityType.spawn(ServerLevel, PostSpawnProcessor, BlockPos, EntitySpawnReason, boolean, boolean)}. */
    public static boolean shouldVetoEntityTypeSpawn(
        EntityType<?> type,
        ServerLevel level,
        BlockPos pos,
        EntitySpawnReason reason
    ) {
        if (type == null || level == null || pos == null) {
            return false;
        }
        return isVetoed(ServerEventCodec.SPAWN_KIND_CHECK, reason, type, 0,
            level, 0, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
    }

    /** Redirect target for {@code NaturalSpawner.isValidEmptySpawnBlock} in {@code PhantomSpawner.tick}. */
    public static boolean onPhantomCheckBlock(
        BlockGetter level,
        BlockPos pos,
        BlockState state,
        FluidState fluid,
        EntityType<?> type,
        ServerPlayer player
    ) {
        if (!NaturalSpawner.isValidEmptySpawnBlock(level, pos, state, fluid, type)) {
            return false;
        }
        if (!(level instanceof ServerLevel sl) || pos == null) {
            return true;
        }
        int pid = player != null ? player.getId() : 0;
        return !isVetoed(ServerEventCodec.SPAWN_KIND_PHANTOM, EntitySpawnReason.NATURAL,
            type != null ? type : EntityTypes.PHANTOM, 0,
            sl, pid, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
    }

    /** Redirect target for {@code PatrollingMonster.checkPatrollingMonsterSpawnRules} in {@code PatrolSpawner.spawnPatrolMember}. */
    @SuppressWarnings("unchecked")
    public static boolean onPatrolCheckRules(
        EntityType<?> type,
        LevelAccessor level,
        EntitySpawnReason reason,
        BlockPos pos,
        RandomSource random,
        boolean leader
    ) {
        if (!PatrollingMonster.checkPatrollingMonsterSpawnRules(
            (EntityType<? extends PatrollingMonster>) type, level, reason, pos, random)) {
            return false;
        }
        ServerLevel sl = resolveServerLevel(level);
        if (sl == null || pos == null) {
            return true;
        }
        int flags = leader ? ServerEventCodec.SPAWN_FLAG_PATROL_LEADER : 0;
        return !isVetoed(ServerEventCodec.SPAWN_KIND_PATROL,
            reason != null ? reason : EntitySpawnReason.PATROL,
            type, flags, sl, 0, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
    }

    /** Post-invoke filter on {@code VillageSiege.findRandomSpawnPos} inside {@code tryToSetupSiege}. */
    public static Vec3 filterVillageSiegePos(Vec3 candidate, ServerLevel level) {
        if (candidate == null || level == null) {
            return candidate;
        }
        boolean veto = isVetoed(ServerEventCodec.SPAWN_KIND_VILLAGE_SIEGE, EntitySpawnReason.EVENT,
            EntityTypes.ZOMBIE, 0, level, 0, candidate.x, candidate.y, candidate.z);
        return veto ? null : candidate;
    }

    /** Returns the currently finalizing {@link Mob} when its ID matches {@code mcId} (before {@code addFreshEntity}). */
    static Mob findActiveFinalizingMob(int mcId) {
        Mob m = ACTIVE_FINALIZING_MOB.get();
        return (m != null && m.getId() == mcId) ? m : null;
    }

    /**
     * Redirect target for {@code Mob.finalizeSpawn} call sites: invokes the subclass
     * {@code finalizeSpawn} first (so default equipment and {@code isBaby} are populated), then
     * emits non-cancellable {@link ServerEventCodec#SPAWN_KIND_FINALIZE} on {@link HostAbi#HOOK_ENTITY_SPAWN}.
     */
    public static SpawnGroupData onMobFinalizeSpawn(
        Mob mob,
        ServerLevelAccessor level,
        DifficultyInstance difficulty,
        EntitySpawnReason reason,
        SpawnGroupData groupData
    ) {
        return finalizeSpawnAndDispatch(mob, level, difficulty, reason, groupData, null, null, false);
    }

    /** Redirect target for {@code Mob.finalizeSpawn} in {@code BaseSpawner.serverTick}. */
    public static SpawnGroupData onBaseSpawnerFinalizeSpawn(
        Mob mob,
        ServerLevelAccessor level,
        DifficultyInstance difficulty,
        EntitySpawnReason reason,
        SpawnGroupData groupData,
        BaseSpawner spawner,
        BlockPos spawnerPos
    ) {
        return finalizeSpawnAndDispatch(mob, level, difficulty, reason, groupData, spawner, spawnerPos, true);
    }

    /** Redirect target for {@code Mob.finalizeSpawn} in {@code TrialSpawner.spawnMob}. */
    public static SpawnGroupData onTrialSpawnerFinalizeSpawn(
        Mob mob,
        ServerLevelAccessor level,
        DifficultyInstance difficulty,
        EntitySpawnReason reason,
        SpawnGroupData groupData,
        BlockPos spawnerPos
    ) {
        return finalizeSpawnAndDispatch(mob, level, difficulty, reason, groupData, null, spawnerPos, false);
    }

    private static SpawnGroupData finalizeSpawnAndDispatch(
        Mob mob,
        ServerLevelAccessor level,
        DifficultyInstance difficulty,
        EntitySpawnReason reason,
        SpawnGroupData groupData,
        BaseSpawner spawner,
        BlockPos spawnerPos,
        boolean fromBaseSpawner
    ) {
        SpawnGroupData res = mob.finalizeSpawn(level, difficulty, reason, groupData);
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            return res;
        }
        ServerLevel sl = resolveServerLevel(level);
        if (sl == null) {
            return res;
        }
        EntityType<?> type = mob.getType();
        MobCategory cat = type != null ? type.getCategory() : MobCategory.MISC;
        int flags = 0;
        if (cat != null && cat.isFriendly()) flags |= ServerEventCodec.SPAWN_FLAG_FRIENDLY;
        if (cat != null && cat.isPersistent()) flags |= ServerEventCodec.SPAWN_FLAG_PERSISTENT;
        boolean onServerThread = sl.getServer() != null && sl.getServer().isSameThread();
        if (!(level instanceof ServerLevel) || reason == EntitySpawnReason.CHUNK_GENERATION || !onServerThread) {
            flags |= ServerEventCodec.SPAWN_FLAG_CHUNK_GEN;
        }
        if (difficulty != null && difficulty.getDifficulty() == net.minecraft.world.Difficulty.HARD) {
            flags |= ServerEventCodec.SPAWN_FLAG_HARD;
        }
        if (mob.isBaby()) flags |= ServerEventCodec.SPAWN_FLAG_BABY;
        float mult = difficulty != null ? difficulty.getSpecialMultiplier() : 0.0f;
        if (!Float.isFinite(mult) || mult < 0.0f) mult = 0.0f;
        else if (mult > 1.0f) mult = 1.0f;
        int dim = Mc264Adapter.dimensionId(sl);
        int reasonOrd = reason != null ? reason.ordinal() : EntitySpawnReason.NATURAL.ordinal();
        int catOrd = cat != null ? cat.ordinal() : MobCategory.MISC.ordinal();
        double x = mob.getX();
        double y = mob.getY();
        double z = mob.getZ();
        BlockPos sourcePos = fromBaseSpawner ? resolveBaseSpawnerSource(spawner, spawnerPos) : spawnerPos;
        byte[] buf = SCRATCH.get();
        int len = encodeSpawnPayload(
            buf, ServerEventCodec.SPAWN_KIND_FINALIZE, reasonOrd, catOrd, flags,
            dim, mob.getId(), Float.floatToRawIntBits(mult), entityTypeHash(type), x, y, z, sourcePos);
        if (len == 0) {
            return res;
        }
        Mob prev = ACTIVE_FINALIZING_MOB.get();
        ACTIVE_FINALIZING_MOB.set(mob);
        try {
            rt.dispatchServerEvent(
                HostAbi.HOOK_ENTITY_SPAWN, ServerEventCodec.KIND_ENTITY_SPAWN, buf, len, dim,
                net.minecraft.util.Mth.floor(x), net.minecraft.util.Mth.floor(y), net.minecraft.util.Mth.floor(z));
            if (onServerThread) {
                rt.drainServerCommands();
            }
        } finally {
            if (prev != null) {
                ACTIVE_FINALIZING_MOB.set(prev);
            } else {
                ACTIVE_FINALIZING_MOB.remove();
            }
        }
        return res;
    }

    private static ServerLevel resolveServerLevel(LevelAccessor level) {
        if (level instanceof ServerLevel sl) {
            return sl;
        }
        if (level instanceof ServerLevelAccessor sla) {
            return sla.getLevel();
        }
        return null;
    }

    /** Encodes a 48-byte {@code EntitySpawnEvent}, or 60 bytes when {@code sourcePos} is non-null. */
    static int encodeSpawnPayload(
        byte[] buf,
        int kind,
        int reasonOrd,
        int catOrd,
        int flags,
        int dim,
        int playerId,
        int padWord,
        long typeHash,
        double x,
        double y,
        double z,
        BlockPos sourcePos
    ) {
        if (sourcePos != null) {
            return ServerEventCodec.encodeEntitySpawnEventWithSource(
                buf, 0, kind, reasonOrd, catOrd, flags, dim, playerId, padWord, typeHash, x, y, z,
                sourcePos.getX(), sourcePos.getY(), sourcePos.getZ());
        }
        return ServerEventCodec.encodeEntitySpawnEvent(
            buf, 0, kind, reasonOrd, catOrd, flags, dim, playerId, padWord, typeHash, x, y, z);
    }

    private static boolean isVetoed(
        int kind,
        EntitySpawnReason reason,
        EntityType<?> type,
        int extraFlags,
        ServerLevel level,
        int playerId,
        double x,
        double y,
        double z
    ) {
        return isVetoed(kind, reason, type, extraFlags, level, playerId, x, y, z, null);
    }

    private static boolean isVetoed(
        int kind,
        EntitySpawnReason reason,
        EntityType<?> type,
        int extraFlags,
        ServerLevel level,
        int playerId,
        double x,
        double y,
        double z,
        BlockPos sourcePos
    ) {
        HostCoreRuntime rt = Mc264Adapter.activeRuntime();
        if (rt == null || (rt.activeHooksMask() & HostAbi.HOOK_ENTITY_SPAWN) == 0L) {
            return false;
        }
        return isVetoed(rt, kind, reason, type, extraFlags, level, playerId, x, y, z, sourcePos);
    }

    private static boolean isVetoed(
        HostCoreRuntime rt,
        int kind,
        EntitySpawnReason reason,
        EntityType<?> type,
        int extraFlags,
        ServerLevel level,
        int playerId,
        double x,
        double y,
        double z,
        BlockPos sourcePos
    ) {
        MobCategory cat = type != null ? type.getCategory() : MobCategory.MISC;
        int flags = extraFlags;
        if (cat != null && cat.isFriendly()) {
            flags |= ServerEventCodec.SPAWN_FLAG_FRIENDLY;
        }
        if (cat != null && cat.isPersistent()) {
            flags |= ServerEventCodec.SPAWN_FLAG_PERSISTENT;
        }
        int dim = Mc264Adapter.dimensionId(level);
        int reasonOrd = reason != null ? reason.ordinal() : EntitySpawnReason.NATURAL.ordinal();
        int catOrd = cat != null ? cat.ordinal() : MobCategory.MISC.ordinal();
        long typeHash = entityTypeHash(type);
        byte[] buf = SCRATCH.get();
        int len = encodeSpawnPayload(
            buf, kind, reasonOrd, catOrd, flags, dim, playerId, 0, typeHash, x, y, z, sourcePos);
        if (len == 0) {
            return false;
        }
        int out = rt.dispatchServerEvent(
            HostAbi.HOOK_ENTITY_SPAWN, ServerEventCodec.KIND_ENTITY_SPAWN, buf, len, dim,
            net.minecraft.util.Mth.floor(x), net.minecraft.util.Mth.floor(y), net.minecraft.util.Mth.floor(z));
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }
}
