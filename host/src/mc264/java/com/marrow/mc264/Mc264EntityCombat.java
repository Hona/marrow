package com.marrow.mc264;

import com.marrow.hostcore.ChunkIngestQueue;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.objects.Reference2IntOpenHashMap;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.ExplosionParticleInfo;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.util.random.WeightedList;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.gameevent.vibrations.VibrationSystem;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe Minecraft {@code 26.4.1} helpers for {@link CombatEntityCodec} sync ops,
 * extended {@code CMD_EFFECT_SYNC}, custom {@code MGEV} {@link GameEvent} registration/emission,
 * {@link RandomizableContainer} loot-table assignment (including during {@code HOOK_CHUNK_GEN}),
 * and {@link MarrowPlainEntity} damage/AABB/pick-item operations.
 */
final class Mc264EntityCombat {
    private static final int MAX_DEFERRED_LOOT_TABLES = 4096;

    private record DeferredLootTable(int x, int y, int z, ResourceKey<LootTable> key, long seed) {}

    private static final ConcurrentHashMap<Long, Holder.Reference<GameEvent>> GAME_EVENTS_BY_HASH =
        new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ResourceKey<GameEvent>, Integer> REGISTERED_VIBRATION_KEYS =
        new ConcurrentHashMap<>();
    private static volatile int cachedGameEventRegistrySize = -1;

    private static final HashMap<ChunkIngestQueue.ColumnKey, ArrayDeque<DeferredLootTable>> DEFERRED_LOOT =
        new HashMap<>();
    private static int deferredLootCount;

    private Mc264EntityCombat() {}

    /** Dispatches {@link CombatEntityCodec} ({@code 500..599}) synchronous host calls. */
    static int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (op == CombatEntityCodec.SYNC_OP_MATCH_COOKING) {
            return syncMatchCooking(srv, adapter, in, inLen, out, outCap);
        }
        if (op == CombatEntityCodec.SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS_SNBT) {
            return Mc264WorldOps.syncItemSetDefaultComponentsSnbt(srv, adapter, in, inLen, out, outCap);
        }
        if (op == CombatEntityCodec.SYNC_OP_EXPLODE) {
            return syncExplode(srv, adapter, in, inLen, out, outCap);
        }
        if (op == CombatEntityCodec.SYNC_OP_SPAWN_PROJECTILE_EX) {
            return Mc264Projectiles.syncSpawnProjectileEx(srv, adapter, in, inLen, out, outCap);
        }
        if (op == CombatEntityCodec.SYNC_OP_PROJECTILE_SET_STATE) {
            return Mc264Projectiles.syncProjectileSetState(srv, adapter, in, inLen, out, outCap);
        }
        if (op == CombatEntityCodec.SYNC_OP_PLAYER_ATTACK_STRENGTH) {
            return Mc264Projectiles.syncPlayerAttackStrength(srv, in, inLen, out, outCap);
        }
        if (op == CombatEntityCodec.SYNC_OP_PLAYER_START_USING_ITEM) {
            return Mc264Projectiles.syncPlayerStartUsingItem(srv, in, inLen, out, outCap);
        }
        if (op == CombatEntityCodec.SYNC_OP_ANVIL_SET_RESULT) {
            return Mc264PickupAnvil.syncAnvilSetResult(in, inLen, out, outCap);
        }
        if (op == CombatEntityCodec.SYNC_OP_POTION_LIST) {
            return Mc264PickupAnvil.syncPotionList(in, inLen, out, outCap);
        }
        if (op == CombatEntityCodec.SYNC_OP_POTION_ID) {
            return Mc264PickupAnvil.syncPotionId(in, inLen, out, outCap);
        }
        if (op >= CombatEntityCodec.SYNC_OP_ENTITY_SAVE_NBT
            && op <= CombatEntityCodec.SYNC_OP_PLAYER_SET_BREAK_SPEED_MULT) {
            return Mc264EntityControl.handleSyncCall(srv, adapter, op, in, inLen, out, outCap);
        }
        if (op == CombatEntityCodec.SYNC_OP_ENTITY_SET_SIZE) {
            return Mc264EntityBases.syncEntitySetSize(srv, adapter, in, inLen, out, outCap);
        }
        if (op >= CombatEntityCodec.SYNC_OP_ENTITY_XP_REWARD
            && op <= CombatEntityCodec.SYNC_OP_PLAYER_SPIN_ATTACK) {
            return Mc264IndustryOps.handleSyncCall(srv, adapter, op, in, inLen, out, outCap);
        }
        return -3;
    }

    /** Lazily initialized mirror of {@code Level.DEFAULT_EXPLOSION_BLOCK_PARTICLES} (avoids Bootstrap in clinit). */
    private static volatile WeightedList<ExplosionParticleInfo> defaultExplosionBlockParticles;

    private static WeightedList<ExplosionParticleInfo> defaultExplosionBlockParticles() {
        WeightedList<ExplosionParticleInfo> cached = defaultExplosionBlockParticles;
        if (cached == null) {
            cached = WeightedList.<ExplosionParticleInfo>builder()
                .add(new ExplosionParticleInfo(ParticleTypes.POOF, 0.5f, 1.0f))
                .add(new ExplosionParticleInfo(ParticleTypes.SMOKE, 1.0f, 1.0f))
                .build();
            defaultExplosionBlockParticles = cached;
        }
        return cached;
    }

    /** Returns {@code true} when {@code source} is a {@link Mob} or indirectly attributed to a {@link Mob}. */
    static boolean isMobAttributed(Entity source) {
        if (source == null) {
            return false;
        }
        if (source instanceof Mob) {
            return true;
        }
        return Explosion.getIndirectSourceEntity(source) instanceof Mob;
    }

    /** Pure mapping target for {@link Level.ExplosionInteraction} (testable on compile-only {@code MARROW_MC264_CP}). */
    enum ExplosionMode {
        NONE,
        BLOCK,
        MOB,
        TNT;

        Level.ExplosionInteraction toVanilla() {
            return switch (this) {
                case NONE -> Level.ExplosionInteraction.NONE;
                case BLOCK -> Level.ExplosionInteraction.BLOCK;
                case MOB -> Level.ExplosionInteraction.MOB;
                case TNT -> Level.ExplosionInteraction.TNT;
            };
        }
    }

    /**
     * Maps {@code WorldWrite.explode} flags and source attribution to {@link ExplosionMode}
     * (1:1 with {@link Level.ExplosionInteraction}). When {@code mobSource && !mobGriefing},
     * returns {@link ExplosionMode#MOB} so {@code ServerLevel.explode} keeps blocks intact.
     */
    static ExplosionMode resolveExplosionMode(
        int flags,
        boolean mobSource,
        boolean mobGriefing
    ) {
        if ((flags & CombatEntityCodec.EXPLODE_BLOCKS) == 0) {
            return ExplosionMode.NONE;
        }
        if (mobSource && !mobGriefing) {
            return ExplosionMode.MOB;
        }
        if ((flags & CombatEntityCodec.EXPLODE_DROPS) != 0) {
            return ExplosionMode.TNT;
        }
        return mobSource ? ExplosionMode.MOB : ExplosionMode.BLOCK;
    }

    /** Returns {@code true} when an explosion should ignite fires (suppressed for mob sources when {@code !mobGriefing}). */
    static boolean resolveExplosionFire(int flags, boolean mobSource, boolean mobGriefing) {
        return (flags & CombatEntityCodec.EXPLODE_FIRE) != 0 && (!mobSource || mobGriefing);
    }

    /**
     * Returns {@code true} when {@link CombatEntityCodec#EXPLODE_DROPS} must bypass
     * {@code GameRules.TNT_EXPLOSION_DROP_DECAY == true} via {@link Explosion.BlockInteraction#DESTROY}.
     */
    static boolean requiresDirectDestroy(
        int flags,
        boolean mobSource,
        boolean mobGriefing,
        boolean tntDropDecay
    ) {
        return (flags & CombatEntityCodec.EXPLODE_BLOCKS) != 0
            && (flags & CombatEntityCodec.EXPLODE_DROPS) != 0
            && (!mobSource || mobGriefing)
            && tntDropDecay;
    }

    private static int syncExplode(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || out == null
            || inLen != CombatEntityCodec.EXPLODE_REQ_BYTES
            || in.length < CombatEntityCodec.EXPLODE_REQ_BYTES
            || outCap < CombatEntityCodec.EXPLODE_RESP_BYTES
            || out.length < CombatEntityCodec.EXPLODE_RESP_BYTES) {
            return -2;
        }
        out[0] = 0;
        if (srv == null || adapter == null || !srv.isSameThread()) {
            return CombatEntityCodec.EXPLODE_RESP_BYTES;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 4));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 12));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 20));
        float power = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 28));
        int flags = PlayerOpsCodec.le32(in, 32);
        long byBits = PlayerOpsCodec.le64(in, 36);
        if (!CombatEntityCodec.isValidExplodeArgs(x, y, z, power, flags)) {
            return CombatEntityCodec.EXPLODE_RESP_BYTES;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            return CombatEntityCodec.EXPLODE_RESP_BYTES;
        }
        int cx = Mth.floor(x) >> 4;
        int cz = Mth.floor(z) >> 4;
        if (!lvl.hasChunk(cx, cz)) {
            return CombatEntityCodec.EXPLODE_RESP_BYTES;
        }
        // Capture an existing source now (so a same-hook entity_despawn keeps attribution);
        // if null and byBits is non-zero, re-resolve at drain time for same-hook transient spawns.
        Entity resolvedAtCall = byBits != 0L ? adapter.resolveTargetEntity(srv, byBits, (int) byBits) : null;
        if (resolvedAtCall != null && resolvedAtCall.isRemoved()) {
            resolvedAtCall = null;
        }
        final Entity capturedSource = resolvedAtCall;
        HostCoreRuntime rt = adapter.runtime();
        if (rt != null && rt.isInNativeDispatch()) {
            boolean queued = rt.enqueueServerDrainAction(() -> {
                if (adapter.server() != srv || !srv.isSameThread()) {
                    return;
                }
                ServerLevel cur = adapter.levelForDim(dim);
                if (cur == null || !cur.hasChunk(cx, cz)) {
                    return;
                }
                Entity src = capturedSource;
                if (src == null && byBits != 0L) {
                    Entity late = adapter.resolveTargetEntity(srv, byBits, (int) byBits);
                    if (late != null && !late.isRemoved()) {
                        src = late;
                    }
                }
                executeExplosion(cur, src, x, y, z, power, flags);
            });
            out[0] = (byte) (queued ? 1 : 0);
            return CombatEntityCodec.EXPLODE_RESP_BYTES;
        }
        executeExplosion(lvl, capturedSource, x, y, z, power, flags);
        out[0] = 1;
        return CombatEntityCodec.EXPLODE_RESP_BYTES;
    }

    static void executeExplosion(
        ServerLevel lvl,
        Entity source,
        double x,
        double y,
        double z,
        float power,
        int flags
    ) {
        boolean mobSource = isMobAttributed(source);
        boolean mobGriefing = !mobSource || Boolean.TRUE.equals(lvl.getGameRules().get(GameRules.MOB_GRIEFING));
        boolean fire = resolveExplosionFire(flags, mobSource, mobGriefing);
        ExplosionMode mode = resolveExplosionMode(flags, mobSource, mobGriefing);
        boolean tntDropDecay = mode == ExplosionMode.TNT
            && Boolean.TRUE.equals(lvl.getGameRules().get(GameRules.TNT_EXPLOSION_DROP_DECAY));
        if (requiresDirectDestroy(flags, mobSource, mobGriefing, tntDropDecay)) {
            detonateWithoutDecay(lvl, source, x, y, z, power, fire);
            return;
        }
        lvl.explode(source, x, y, z, power, fire, mode.toVanilla());
    }

    /** Mirrors {@code ServerLevel.explode} with {@link Explosion.BlockInteraction#DESTROY} when {@code tnt_explosion_drop_decay} is true. */
    private static void detonateWithoutDecay(
        ServerLevel lvl,
        Entity source,
        double x,
        double y,
        double z,
        float power,
        boolean fire
    ) {
        Vec3 center = new Vec3(x, y, z);
        DamageSource dmg = Explosion.getDefaultDamageSource(lvl, source);
        ServerExplosion explosion = new ServerExplosion(
            lvl, source, dmg, null, center, power, fire, Explosion.BlockInteraction.DESTROY
        );
        int blockCount = explosion.explode();
        Optional<ParticleOptions> particle = Optional.ofNullable(
            explosion.isSmall() ? ParticleTypes.EXPLOSION : ParticleTypes.EXPLOSION_EMITTER
        );
        Optional<Holder<SoundEvent>> sound = (source != null && source.isSilent())
            ? Optional.empty()
            : Optional.ofNullable(SoundEvents.GENERIC_EXPLODE);
        WeightedList<ExplosionParticleInfo> blockParticles = defaultExplosionBlockParticles();
        for (ServerPlayer player : lvl.players()) {
            if (player.distanceToSqr(center) < 4096.0d) {
                player.connection.send(new ClientboundExplodePacket(
                    center, power, blockCount, particle, sound, blockParticles
                ));
            }
        }
    }

    private static int syncMatchCooking(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || out == null || inLen != CombatEntityCodec.MATCH_COOKING_REQ_BYTES
            || outCap < CombatEntityCodec.MATCH_COOKING_RESP_BYTES) {
            return -2;
        }
        if (srv == null || adapter == null) {
            out[0] = 0;
            return 1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int kind = in[4] & 0xFF;
        long itemHash = PlayerOpsCodec.le64(in, 8);
        int metaId = PlayerOpsCodec.le32(in, 16);
        if (kind > CombatEntityCodec.COOKING_KIND_MAX || itemHash == 0L) {
            out[0] = 0;
            return 1;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            lvl = srv.overworld();
        }
        if (lvl == null) {
            out[0] = 0;
            return 1;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            out[0] = 0;
            return 1;
        }
        ItemStack inputStack = metaId != ComponentInternBridge.META_ID_EMPTY
            ? adapter.buildItemStack(item, itemHash, 1, metaId, "MATCH_COOKING_META")
            : new ItemStack(item, 1);
        if (inputStack == null || inputStack.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        SingleRecipeInput input = new SingleRecipeInput(inputStack);
        Optional<? extends RecipeHolder<? extends AbstractCookingRecipe>> found = switch (kind) {
            case CombatEntityCodec.COOKING_SMELTING ->
                lvl.recipeAccess().getRecipeFor(RecipeType.SMELTING, input, lvl);
            case CombatEntityCodec.COOKING_BLASTING ->
                lvl.recipeAccess().getRecipeFor(RecipeType.BLASTING, input, lvl);
            case CombatEntityCodec.COOKING_SMOKING ->
                lvl.recipeAccess().getRecipeFor(RecipeType.SMOKING, input, lvl);
            case CombatEntityCodec.COOKING_CAMPFIRE ->
                lvl.recipeAccess().getRecipeFor(RecipeType.CAMPFIRE_COOKING, input, lvl);
            default -> Optional.empty();
        };
        if (found.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        AbstractCookingRecipe recipe = found.get().value();
        ItemStack result = recipe.assemble(input);
        if (result == null || result.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        Identifier rk = BuiltInRegistries.ITEM.getKey(result.getItem());
        if (rk == null) {
            out[0] = 0;
            return 1;
        }
        long resHash = Xxh64.hash(rk.toString());
        int resMeta = result.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : adapter.internItemStackMeta(result);
        float xp = recipe.experience();
        if (!Float.isFinite(xp) || xp < 0.0f) {
            xp = 0.0f;
        }
        int cookTime = Math.max(0, recipe.cookingTime());
        out[0] = 1;
        PlayerOpsCodec.putLe64(out, 1, resHash);
        PlayerOpsCodec.putLe32(out, 9, result.getCount());
        PlayerOpsCodec.putLe32(out, 13, resMeta);
        PlayerOpsCodec.putLe32(out, 17, Float.floatToRawIntBits(xp));
        PlayerOpsCodec.putLe32(out, 21, cookTime);
        return CombatEntityCodec.MATCH_COOKING_RESP_BYTES;
    }

    /**
     * Applies or removes a {@link MobEffect} for {@link HostAbi#CMD_EFFECT_SYNC}, honoring
     * independent {@code showIcon}, {@code REPLACE_SHORTER}, and {@code BYPASS_HURT_TIME}.
     */
    static void applyEffectSync(
        LivingEntity living,
        Holder<MobEffect> holder,
        int duration,
        int amplifier,
        int effFlags
    ) {
        if (duration <= 0) {
            living.removeEffect(holder);
            return;
        }
        boolean ambient = (effFlags & CombatEntityCodec.EFFECT_FLAG_AMBIENT) != 0;
        boolean showParticles = (effFlags & CombatEntityCodec.EFFECT_FLAG_SHOW_PARTICLES) != 0;
        boolean showIcon = (effFlags & CombatEntityCodec.EFFECT_FLAG_EXPLICIT_ICON) != 0
            ? (effFlags & CombatEntityCodec.EFFECT_FLAG_SHOW_ICON) != 0
            : showParticles;
        boolean replaceShorter = (effFlags & CombatEntityCodec.EFFECT_FLAG_REPLACE_SHORTER) != 0;
        boolean bypassHurtTime = (effFlags & CombatEntityCodec.EFFECT_FLAG_BYPASS_HURT_TIME) != 0;

        if (bypassHurtTime && holder.value().isInstantaneous() && living.level() instanceof ServerLevel sl) {
            int prevInv = living.getInvulnerableTime();
            int prevCd = living.damageCooldownTime;
            living.setInvulnerableTime(0);
            living.damageCooldownTime = 0;
            try {
                holder.value().applyInstantaneousEffect(sl, null, null, living, amplifier, 1.0d);
            } finally {
                if (living.getInvulnerableTime() < prevInv) {
                    living.setInvulnerableTime(prevInv);
                }
                if (living.damageCooldownTime < prevCd) {
                    living.damageCooldownTime = prevCd;
                }
            }
            return;
        }
        if (replaceShorter) {
            MobEffectInstance existing = living.getEffect(holder);
            if (existing != null && (existing.isInfiniteDuration() || existing.getDuration() > duration)) {
                living.removeEffect(holder);
            }
        }
        living.addEffect(new MobEffectInstance(holder, duration, amplifier, ambient, showParticles, showIcon));
    }

    /** Registers {@code MEXT}/{@code MGEV} custom {@link GameEvent}s and optional sculk vibration frequencies. */
    @SuppressWarnings("unchecked")
    static int registerGameEvents(McntExtDir.GameEventDef[] defs, HostDiagRing diag) {
        if (defs == null || defs.length == 0) {
            return 0;
        }
        Reference2IntOpenHashMap<ResourceKey<GameEvent>> freqMap =
            VibrationSystem.VIBRATION_FREQUENCY_FOR_EVENT instanceof Reference2IntOpenHashMap<?> raw
                ? (Reference2IntOpenHashMap<ResourceKey<GameEvent>>) raw
                : null;
        int count = 0;
        for (McntExtDir.GameEventDef gd : defs) {
            if (gd == null) continue;
            Identifier parsed = Identifier.tryParse(gd.id());
            if (parsed == null) {
                if (diag != null) diag.warn("MGEV_ID", "Skipping invalid game event ID: " + gd.id());
                continue;
            }
            ResourceKey<GameEvent> key = ResourceKey.create(Registries.GAME_EVENT, parsed);
            Holder.Reference<GameEvent> ref;
            if (BuiltInRegistries.GAME_EVENT.containsKey(parsed)) {
                ref = BuiltInRegistries.GAME_EVENT.get(key).orElse(null);
            } else {
                int radius = Math.clamp(gd.radius(), 1, McntExtDir.GAME_EVENT_MAX_RADIUS);
                ref = Registry.registerForHolder(BuiltInRegistries.GAME_EVENT, key, new GameEvent(radius));
                count++;
            }
            if (ref != null) {
                long h = gd.idHash() != 0L ? gd.idHash() : Xxh64.hash(parsed.toString());
                GAME_EVENTS_BY_HASH.put(Long.valueOf(h), ref);
                GAME_EVENTS_BY_HASH.put(Long.valueOf(Xxh64.hash(parsed.toString())), ref);
            }
            if (gd.vibrationFreq() >= 1 && gd.vibrationFreq() <= McntExtDir.GAME_EVENT_MAX_FREQ) {
                if (freqMap != null) {
                    freqMap.put(key, gd.vibrationFreq());
                    REGISTERED_VIBRATION_KEYS.put(key, Integer.valueOf(gd.vibrationFreq()));
                } else if (diag != null) {
                    diag.warn("MGEV_FREQ", "VibrationSystem frequency map is not mutable for " + gd.id());
                }
            }
        }
        cachedGameEventRegistrySize = -1;
        return count;
    }

    /** Clears cached {@link GameEvent} hash lookups (for example on registry reset/tests). */
    @SuppressWarnings("unchecked")
    static void resetGameEventCache() {
        GAME_EVENTS_BY_HASH.clear();
        cachedGameEventRegistrySize = -1;
        if (!REGISTERED_VIBRATION_KEYS.isEmpty()
            && VibrationSystem.VIBRATION_FREQUENCY_FOR_EVENT instanceof Reference2IntOpenHashMap<?> raw) {
            Reference2IntOpenHashMap<ResourceKey<GameEvent>> freqMap =
                (Reference2IntOpenHashMap<ResourceKey<GameEvent>>) raw;
            for (ResourceKey<GameEvent> k : REGISTERED_VIBRATION_KEYS.keySet()) {
                freqMap.removeInt(k);
            }
        }
        REGISTERED_VIBRATION_KEYS.clear();
    }

    private static Holder.Reference<GameEvent> resolveGameEvent(long hash) {
        if (hash == 0L) return null;
        Holder.Reference<GameEvent> hit = GAME_EVENTS_BY_HASH.get(Long.valueOf(hash));
        if (hit != null) return hit;
        int sz = BuiltInRegistries.GAME_EVENT.size();
        if (cachedGameEventRegistrySize != sz) {
            BuiltInRegistries.GAME_EVENT.listElements().forEach(ref -> {
                Identifier id = ref.key().identifier();
                GAME_EVENTS_BY_HASH.putIfAbsent(Long.valueOf(Xxh64.hash(id.toString())), ref);
            });
            cachedGameEventRegistrySize = sz;
            return GAME_EVENTS_BY_HASH.get(Long.valueOf(hash));
        }
        return null;
    }

    /** Handles queued {@link PlayerOpsCodec#SUB_EMIT_GAME_EVENT}. */
    static boolean handleEmitGameEvent(MinecraftServer srv, Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (length != CombatEntityCodec.EMIT_GAME_EVENT_BYTES) {
            return false;
        }
        int dim = PlayerOpsCodec.le32(payload, offset + 8);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 12));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 20));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 28));
        long eventHash = PlayerOpsCodec.le64(payload, offset + 36);
        long sourceBits = PlayerOpsCodec.le64(payload, offset + 44);
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || eventHash == 0L) {
            return false;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            return false;
        }
        Holder.Reference<GameEvent> holder = resolveGameEvent(eventHash);
        if (holder == null) {
            return false;
        }
        Entity src = sourceBits != 0L ? adapter.resolveTargetEntity(srv, sourceBits, (int) sourceBits) : null;
        lvl.gameEvent(holder, new Vec3(x, y, z), GameEvent.Context.of(src));
        return true;
    }

    /** Handles queued {@link PlayerOpsCodec#SUB_SET_CONTAINER_LOOT_TABLE} (safe during {@code HOOK_CHUNK_GEN}). */
    static boolean handleSetContainerLootTable(Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (payload == null || offset < 0
            || length < CombatEntityCodec.SET_CONTAINER_LOOT_TABLE_HDR_BYTES
            || offset > payload.length - length) {
            return false;
        }
        int dim = PlayerOpsCodec.le32(payload, offset + 8);
        int x = PlayerOpsCodec.le32(payload, offset + 12);
        int y = PlayerOpsCodec.le32(payload, offset + 16);
        int z = PlayerOpsCodec.le32(payload, offset + 20);
        long seed = PlayerOpsCodec.le64(payload, offset + 24);
        int slen = PlayerOpsCodec.le32(payload, offset + 32);
        if (slen < 0 || slen > CombatEntityCodec.LOOT_TABLE_ID_MAX_BYTES
            || CombatEntityCodec.SET_CONTAINER_LOOT_TABLE_HDR_BYTES + slen != length) {
            return false;
        }
        ResourceKey<LootTable> key = null;
        if (slen > 0) {
            String raw = new String(payload, offset + 36, slen, StandardCharsets.UTF_8);
            Identifier id = Identifier.tryParse(raw);
            if (id == null) {
                return false;
            }
            key = ResourceKey.create(Registries.LOOT_TABLE, id);
        }
        if (adapter == null) {
            return false;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            return false;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) {
            return false;
        }
        int cx = x >> 4;
        int cz = z >> 4;
        LevelChunk target = adapter.activeChunkGenTarget();
        if (target != null) {
            if (lvl == target.getLevel()) {
                ChunkPos tp = target.getPos();
                if (cx == tp.x() && cz == tp.z()) {
                    applyLootTableToChunk(lvl, target, pos, key, seed, false);
                    return true;
                }
            }
            LevelChunk loaded = lvl.getChunkSource().getChunkNow(cx, cz);
            if (loaded != null && !loaded.isEmpty()) {
                // Skip BlockEntity.setChanged() while HOOK_CHUNK_GEN is active so comparator
                // neighbor updates cannot read across a chunk border into target or unloaded chunks.
                applyLootTableToChunk(lvl, loaded, pos, key, seed, false);
                return true;
            }
            enqueueDeferredLootTable(Mc264Adapter.dimensionId(lvl), cx, cz, new DeferredLootTable(x, y, z, key, seed));
            adapter.markDeferredChunkGenTracked();
            return true;
        }
        LevelChunk loaded = lvl.getChunkSource().getChunkNow(cx, cz);
        if (loaded == null || loaded.isEmpty()) {
            // Target chunk unloaded before the queued command drained; treat as consumed.
            return true;
        }
        applyLootTableToChunk(lvl, loaded, pos, key, seed, true);
        return true;
    }

    private static void applyLootTableToChunk(
        ServerLevel lvl,
        LevelChunk chunk,
        BlockPos pos,
        ResourceKey<LootTable> key,
        long seed,
        boolean notifyLevel
    ) {
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.IMMEDIATE);
        if (!(be instanceof RandomizableContainer rc)) {
            // Target block is absent or no longer a RandomizableContainer; treat as consumed.
            return;
        }
        if (key == null) {
            rc.setLootTable(null, 0L);
        } else if (seed == 0L) {
            BlockGetter getter = chunk;
            RandomizableContainer.setBlockEntityLootTable(getter, lvl.getRandom(), pos, key);
        } else {
            rc.setLootTable(key, seed);
        }
        if (notifyLevel) {
            be.setChanged();
        } else {
            // BlockEntity.setChanged() calls Level.blockEntityChanged (getChunkAt, which deadlocks
            // on an in-flight ChunkStatusTasks.full chunk) and updateNeighbourForOutputSignal
            // (which reads horizontal neighbors up to 2 blocks away). Mark the chunk dirty directly
            // and notify Marrow's non-blocking mirror hook.
            chunk.markUnsaved();
            Mc264Adapter.onBlockEntityChanged(lvl, pos, be.getBlockState());
        }
    }

    private static void enqueueDeferredLootTable(int dim, int cx, int cz, DeferredLootTable entry) {
        if (deferredLootCount >= MAX_DEFERRED_LOOT_TABLES) {
            return;
        }
        ChunkIngestQueue.ColumnKey ck = new ChunkIngestQueue.ColumnKey(dim, cx, cz);
        DEFERRED_LOOT.computeIfAbsent(ck, k -> new ArrayDeque<>()).addLast(entry);
        deferredLootCount++;
    }

    /** Returns {@code true} when deferred {@code HOOK_CHUNK_GEN} loot-table writes are queued. */
    static boolean hasDeferredLootTables() {
        return deferredLootCount > 0;
    }

    /** Flushes any deferred {@code HOOK_CHUNK_GEN} loot-table writes for {@code chunk}. */
    static void flushDeferredLootTablesForChunk(ServerLevel sl, LevelChunk chunk) {
        if (deferredLootCount == 0 || sl == null || chunk == null || chunk.isEmpty()) {
            return;
        }
        ChunkPos cp = chunk.getPos();
        ChunkIngestQueue.ColumnKey ck = new ChunkIngestQueue.ColumnKey(Mc264Adapter.dimensionId(sl), cp.x(), cp.z());
        ArrayDeque<DeferredLootTable> q = DEFERRED_LOOT.remove(ck);
        if (q == null) return;
        deferredLootCount -= q.size();
        while (!q.isEmpty()) {
            DeferredLootTable d = q.pollFirst();
            applyLootTableToChunk(sl, chunk, new BlockPos(d.x(), d.y(), d.z()), d.key(), d.seed(), false);
        }
    }

    /** Drains deferred loot-table writes whose target chunks are now loaded. */
    static void drainDeferredLootTables(Mc264Adapter adapter) {
        if (deferredLootCount == 0 || DEFERRED_LOOT.isEmpty() || adapter == null) {
            return;
        }
        ArrayList<Map.Entry<ChunkIngestQueue.ColumnKey, ArrayDeque<DeferredLootTable>>> snap =
            new ArrayList<>(DEFERRED_LOOT.entrySet());
        for (Map.Entry<ChunkIngestQueue.ColumnKey, ArrayDeque<DeferredLootTable>> e : snap) {
            ChunkIngestQueue.ColumnKey ck = e.getKey();
            ServerLevel lvl = adapter.levelForDim(ck.dim());
            if (lvl == null) continue;
            LevelChunk chunk = lvl.getChunkSource().getChunkNow(ck.cx(), ck.cz());
            if (chunk == null || chunk.isEmpty()) continue;
            flushDeferredLootTablesForChunk(lvl, chunk);
        }
    }

    /** Clears deferred {@code HOOK_CHUNK_GEN} loot-table writes on server stop/reset. */
    static void resetDeferredLootTables() {
        DEFERRED_LOOT.clear();
        deferredLootCount = 0;
    }

    /** Handles queued {@link PlayerOpsCodec#SUB_ENTITY_SET_AABB}. */
    static boolean handleEntitySetAabb(MinecraftServer srv, Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (length != CombatEntityCodec.ENTITY_SET_AABB_BYTES) {
            return false;
        }
        long entityBits = PlayerOpsCodec.le64(payload, offset + 8);
        double minX = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 16));
        double minY = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 24));
        double minZ = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 32));
        double maxX = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 40));
        double maxY = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 48));
        double maxZ = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 56));
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof MarrowPlainEntity plain)) {
            return false;
        }
        return plain.setCustomAabb(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** Handles queued {@link PlayerOpsCodec#SUB_ENTITY_SET_PICK_ITEM}. */
    static boolean handleEntitySetPickItem(MinecraftServer srv, Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (length != CombatEntityCodec.ENTITY_SET_PICK_ITEM_BYTES) {
            return false;
        }
        long entityBits = PlayerOpsCodec.le64(payload, offset + 8);
        long itemHash = PlayerOpsCodec.le64(payload, offset + 16);
        int metaId = PlayerOpsCodec.le32(payload, offset + 24);
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof MarrowPlainEntity plain)) {
            return false;
        }
        if (itemHash == 0L) {
            plain.setPickItem(ItemStack.EMPTY);
            return true;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            return false;
        }
        ItemStack stack = metaId != ComponentInternBridge.META_ID_EMPTY
            ? adapter.buildItemStack(item, itemHash, 1, metaId, "PLAIN_PICK_ITEM_META")
            : new ItemStack(item, 1);
        if (stack == null) {
            return false;
        }
        plain.setPickItem(stack);
        return true;
    }

    /** Forwards {@link MarrowPlainEntity#hurtServer} to {@link HostAbi#HOOK_COMBAT_DAMAGE}. */
    static float onPlainEntityHurt(MarrowPlainEntity victim, ServerLevel level, DamageSource source, float amount) {
        float safeAmount = Float.isFinite(amount) && amount > 0.0f ? amount : 0.0f;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || victim == null || level == null) {
            return safeAmount;
        }
        HostCoreRuntime rt = ad.runtime();
        if ((rt.activeHooksMask() & HostAbi.HOOK_COMBAT_DAMAGE) == 0L) {
            return safeAmount;
        }
        Entity attacker = source != null ? source.getEntity() : null;
        long dtHash = 0L;
        long weaponHash = 0L;
        int flags = HostCoreRuntime.COMBAT_FLAG_PLAIN_ENTITY;
        if (source != null) {
            Optional<ResourceKey<DamageType>> dtKey = source.typeHolder().unwrapKey();
            if (dtKey.isPresent()) {
                dtHash = Xxh64.hash(dtKey.get().identifier().toString());
            }
            ItemStack weapon = source.getWeaponItem();
            if (weapon != null && !weapon.isEmpty()) {
                Identifier wid = BuiltInRegistries.ITEM.getKey(weapon.getItem());
                if (wid != null) weaponHash = Xxh64.hash(wid.toString());
            }
            flags |= Mc264Adapter.combatFlagsFor(source, attacker);
        }
        BlockPos bp = victim.blockPosition();
        return rt.dispatchPlainEntityHurt(
            attacker != null ? Mc264Adapter.liveEntityId(attacker.getId()) : 0L,
            Mc264Adapter.liveEntityId(victim.getId()),
            dtHash,
            weaponHash,
            Mc264Adapter.dimensionId(level),
            bp.getX(), bp.getY(), bp.getZ(),
            safeAmount,
            flags
        );
    }
}
