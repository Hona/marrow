package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySelector;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.ai.goal.AvoidEntityGoal;
import net.minecraft.world.entity.animal.feline.CatSoundVariant;
import net.minecraft.world.entity.animal.feline.CatSoundVariants;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.EntityCollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Dedicated-server-safe handler for extended wearable {@code TRAIT_*} bits ({@code 8..18}),
 * per-entity {@code TRAIT_STAT_*} scalars ({@code 1..11}, merged per {@code (entity, modSlot, stat)}),
 * {@code marrow:traits} ({@code MTR1}) S2C replication for remote clients,
 * indestructible-at-1-durability clamping, and post-mitigation {@code .LivingDamaged} dispatch.
 *
 * <p>All hot-path hooks gate on a single volatile count check so worlds with no active traits or
 * scalars pay near-zero overhead and allocate nothing.
 */
public final class Mc264EntityTraits {
    /** Immutable merged scalar snapshot for one entity. */
    record MergedScalars(
        float swimSpeedMult,
        float iceSlipResistance,
        float eatingSpeedMult,
        float drinkingSpeedMult,
        float bonusInvulnTicks,
        float villagerReputation,
        float fishingLuck,
        float fishingLure,
        float xpDropMult,
        int baseHarvestTier,
        float nightVisionScale,
        float mobDetectRangeMult,
        float breakSpeedMult,
        float useItemSpeedMult,
        float bouncy,
        int jumpCount,
        float protectionCapBonus,
        float criticalDamageMult,
        float knockbackMult,
        float goodEffectDurationMult,
        float badEffectDurationMult
    ) {
        static final MergedScalars DEFAULT = new MergedScalars(
            1.0f, 0.0f, 1.0f, 1.0f, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f, 0, 0.0f, 1.0f, 1.0f,
            1.0f, 0.0f, 0, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f);

        boolean isDefault() {
            return swimSpeedMult == 1.0f
                && iceSlipResistance == 0.0f
                && eatingSpeedMult == 1.0f
                && drinkingSpeedMult == 1.0f
                && bonusInvulnTicks == 0.0f
                && villagerReputation == 0.0f
                && fishingLuck == 0.0f
                && fishingLure == 0.0f
                && xpDropMult == 1.0f
                && baseHarvestTier == 0
                && nightVisionScale == 0.0f
                && mobDetectRangeMult == 1.0f
                && breakSpeedMult == 1.0f
                && useItemSpeedMult == 1.0f
                && bouncy == 0.0f
                && jumpCount == 0
                && protectionCapBonus == 0.0f
                && criticalDamageMult == 1.0f
                && knockbackMult == 1.0f
                && goodEffectDurationMult == 1.0f
                && badEffectDurationMult == 1.0f;
        }
    }

    /** Remote-client replicated snapshot received over {@code marrow:traits} ({@code MTR1}). */
    record RemoteSnapshot(int traitMask, MergedScalars scalars) {}

    private static final class EntityScalarState {
        // modSlot -> float[TRAIT_STAT_MAX + 1] (NaN means unset for that modSlot)
        final HashMap<Integer, float[]> byMod = new HashMap<>();
        volatile MergedScalars merged = MergedScalars.DEFAULT;

        void rebuild() {
            float swim = 1.0f;
            float ice = 0.0f;
            float eat = 1.0f;
            float drink = 1.0f;
            float inv = 0.0f;
            float rep = 0.0f;
            float luck = 0.0f;
            float lure = 0.0f;
            float xp = 1.0f;
            int tier = 0;
            float nv = 0.0f;
            float detect = 1.0f;
            float brk = 1.0f;
            float useSpd = 1.0f;
            float bouncy = 0.0f;
            float jumps = 0.0f;
            float protCap = 0.0f;
            float crit = 1.0f;
            float kb = 1.0f;
            float goodEff = 1.0f;
            float badEff = 1.0f;
            for (float[] arr : byMod.values()) {
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_SWIM_SPEED_MULT])) {
                    swim *= arr[WearablesCodec.TRAIT_STAT_SWIM_SPEED_MULT];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_ICE_SLIP_RESISTANCE])) {
                    ice += arr[WearablesCodec.TRAIT_STAT_ICE_SLIP_RESISTANCE];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_EATING_SPEED_MULT])) {
                    eat *= arr[WearablesCodec.TRAIT_STAT_EATING_SPEED_MULT];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_DRINKING_SPEED_MULT])) {
                    drink *= arr[WearablesCodec.TRAIT_STAT_DRINKING_SPEED_MULT];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_BONUS_INVULN_TICKS])) {
                    inv += arr[WearablesCodec.TRAIT_STAT_BONUS_INVULN_TICKS];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_VILLAGER_REPUTATION])) {
                    rep += arr[WearablesCodec.TRAIT_STAT_VILLAGER_REPUTATION];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_FISHING_LUCK])) {
                    luck += arr[WearablesCodec.TRAIT_STAT_FISHING_LUCK];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_FISHING_LURE])) {
                    lure += arr[WearablesCodec.TRAIT_STAT_FISHING_LURE];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_XP_DROP_MULT])) {
                    xp *= arr[WearablesCodec.TRAIT_STAT_XP_DROP_MULT];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_BASE_HARVEST_TIER])) {
                    int t = Math.clamp(Math.round(arr[WearablesCodec.TRAIT_STAT_BASE_HARVEST_TIER]), 0, 5);
                    if (t > tier) tier = t;
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_NIGHT_VISION_SCALE])) {
                    float v = arr[WearablesCodec.TRAIT_STAT_NIGHT_VISION_SCALE];
                    if (v > nv) nv = v;
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_MOB_DETECT_RANGE_MULT])) {
                    detect *= arr[WearablesCodec.TRAIT_STAT_MOB_DETECT_RANGE_MULT];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_BREAK_SPEED_MULT])) {
                    brk *= arr[WearablesCodec.TRAIT_STAT_BREAK_SPEED_MULT];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_USE_ITEM_SPEED_MULT])) {
                    useSpd *= arr[WearablesCodec.TRAIT_STAT_USE_ITEM_SPEED_MULT];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_BOUNCY])) {
                    float v = arr[WearablesCodec.TRAIT_STAT_BOUNCY];
                    if (v > bouncy) bouncy = v;
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_JUMP_COUNT])) {
                    jumps += arr[WearablesCodec.TRAIT_STAT_JUMP_COUNT];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_PROTECTION_CAP])) {
                    protCap += arr[WearablesCodec.TRAIT_STAT_PROTECTION_CAP];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_CRITICAL_DAMAGE_MULT])) {
                    crit *= arr[WearablesCodec.TRAIT_STAT_CRITICAL_DAMAGE_MULT];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_KNOCKBACK_MULT])) {
                    kb *= arr[WearablesCodec.TRAIT_STAT_KNOCKBACK_MULT];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_GOOD_EFFECT_DURATION_MULT])) {
                    goodEff *= arr[WearablesCodec.TRAIT_STAT_GOOD_EFFECT_DURATION_MULT];
                }
                if (!Float.isNaN(arr[WearablesCodec.TRAIT_STAT_BAD_EFFECT_DURATION_MULT])) {
                    badEff *= arr[WearablesCodec.TRAIT_STAT_BAD_EFFECT_DURATION_MULT];
                }
            }
            this.merged = new MergedScalars(
                clampFinite(swim, 0.0f, 16.0f, 1.0f),
                clampFinite(ice, 0.0f, 1.0f, 0.0f),
                clampFinite(eat, 0.05f, 64.0f, 1.0f),
                clampFinite(drink, 0.05f, 64.0f, 1.0f),
                clampFinite(inv, -20.0f, 200.0f, 0.0f),
                clampFinite(rep, -1000.0f, 1000.0f, 0.0f),
                clampFinite(luck, -100.0f, 100.0f, 0.0f),
                clampFinite(lure, 0.0f, 20.0f, 0.0f),
                clampFinite(xp, 0.0f, 64.0f, 1.0f),
                tier,
                clampFinite(nv, 0.0f, 1.0f, 0.0f),
                clampFinite(detect, 0.0f, 1.0f, 1.0f),
                clampFinite(brk, 0.0f, com.marrow.hostcore.CombatEntityCodec.BREAK_SPEED_MULT_MAX, 1.0f),
                clampFinite(useSpd, 0.0f, 5.0f, 1.0f),
                clampFinite(bouncy, 0.0f, 2.0f, 0.0f),
                Math.clamp(Math.round(clampFinite(jumps, 0.0f, 16.0f, 0.0f)), 0, 16),
                clampFinite(protCap, -20.0f, 4.75f, 0.0f),
                clampFinite(crit, 0.0f, 16.0f, 1.0f),
                clampFinite(kb, 0.0f, 16.0f, 1.0f),
                clampFinite(goodEff, 0.0f, 16.0f, 1.0f),
                clampFinite(badEff, 0.0f, 16.0f, 1.0f)
            );
        }

        private static boolean isAllUnset(float[] arr) {
            for (int i = 1; i < arr.length; i++) {
                if (!Float.isNaN(arr[i])) return false;
            }
            return true;
        }
    }

    private static final ConcurrentHashMap<Integer, EntityScalarState> SCALARS = new ConcurrentHashMap<>();
    private static volatile int activeScalarCount;

    private static final ConcurrentHashMap<Integer, RemoteSnapshot> REMOTE_CLIENT = new ConcurrentHashMap<>();
    private static volatile int activeRemoteCount;
    private static volatile int activeRemotePhaseCount;
    private static volatile TagKey<Block> tagMarrowPhaseDeny;
    private static volatile TagKey<Block> tagCommonPhaseDeny;

    private static volatile int indestructibleItemCount;
    private static final VarHandle CLIENT_IS_FLOATING = initClientIsFloating();

    private Mc264EntityTraits() {}

    private static VarHandle initClientIsFloating() {
        try {
            MethodHandles.Lookup l = MethodHandles.privateLookupIn(
                ServerGamePacketListenerImpl.class, MethodHandles.lookup());
            return l.findVarHandle(ServerGamePacketListenerImpl.class, "clientIsFloating", boolean.class);
        } catch (ReflectiveOperationException ex) {
            return null;
        }
    }

    private static float clampFinite(float v, float lo, float hi, float fallback) {
        return Float.isFinite(v) ? Math.clamp(v, lo, hi) : fallback;
    }

    static void noteIndestructibleItemRegistered() {
        indestructibleItemCount++;
    }

    static int activeScalarCount() {
        return activeScalarCount;
    }

    static int activeRemoteCount() {
        return activeRemoteCount;
    }

    static int activeRemotePhaseCount() {
        return activeRemotePhaseCount;
    }

    static boolean hasAnyPhasingEntity() {
        return Mc264Attributes.activePhaseCount() != 0 || activeRemotePhaseCount != 0;
    }

    private static void recountRemote() {
        activeRemoteCount = REMOTE_CLIENT.size();
        int p = 0;
        for (RemoteSnapshot rs : REMOTE_CLIENT.values()) {
            if ((rs.traitMask() & WearablesCodec.TRAIT_PHASE_WALLS) != 0) p++;
        }
        activeRemotePhaseCount = p;
    }

    static float remoteBreakSpeedMultForTest(int entityId) {
        RemoteSnapshot rs = REMOTE_CLIENT.get(Integer.valueOf(entityId));
        return rs != null ? rs.scalars().breakSpeedMult() : 1.0f;
    }

    static void resetServer() {
        SCALARS.clear();
        activeScalarCount = 0;
    }

    static void resetRemoteClient() {
        REMOTE_CLIENT.clear();
        activeRemoteCount = 0;
        activeRemotePhaseCount = 0;
        Mc264EntityControl.resetRemoteClient();
    }

    /** Sets or clears (when equal to default) one mod slot's scalar on {@code entityId}. */
    static boolean setScalar(int modSlot, int entityId, int stat, float value) {
        if (entityId == 0 || stat < 1 || stat > WearablesCodec.TRAIT_STAT_MAX || !Float.isFinite(value)) {
            return false;
        }
        float clamped = switch (stat) {
            case WearablesCodec.TRAIT_STAT_SWIM_SPEED_MULT -> Math.clamp(value, 0.0f, 16.0f);
            case WearablesCodec.TRAIT_STAT_ICE_SLIP_RESISTANCE -> Math.clamp(value, 0.0f, 1.0f);
            case WearablesCodec.TRAIT_STAT_EATING_SPEED_MULT,
                 WearablesCodec.TRAIT_STAT_DRINKING_SPEED_MULT -> Math.clamp(value, 0.05f, 64.0f);
            case WearablesCodec.TRAIT_STAT_BONUS_INVULN_TICKS -> Math.clamp(value, -20.0f, 200.0f);
            case WearablesCodec.TRAIT_STAT_VILLAGER_REPUTATION -> Math.clamp(value, -1000.0f, 1000.0f);
            case WearablesCodec.TRAIT_STAT_FISHING_LUCK -> Math.clamp(value, -100.0f, 100.0f);
            case WearablesCodec.TRAIT_STAT_FISHING_LURE -> Math.clamp(value, 0.0f, 20.0f);
            case WearablesCodec.TRAIT_STAT_XP_DROP_MULT -> Math.clamp(value, 0.0f, 64.0f);
            case WearablesCodec.TRAIT_STAT_BASE_HARVEST_TIER -> Math.clamp(Math.round(value), 0, 5);
            case WearablesCodec.TRAIT_STAT_NIGHT_VISION_SCALE -> Math.clamp(value, 0.0f, 1.0f);
            case WearablesCodec.TRAIT_STAT_MOB_DETECT_RANGE_MULT -> Math.clamp(value, 0.0f, 1.0f);
            case WearablesCodec.TRAIT_STAT_BREAK_SPEED_MULT ->
                Math.clamp(value, 0.0f, com.marrow.hostcore.CombatEntityCodec.BREAK_SPEED_MULT_MAX);
            case WearablesCodec.TRAIT_STAT_USE_ITEM_SPEED_MULT -> Math.clamp(value, 0.0f, 5.0f);
            case WearablesCodec.TRAIT_STAT_BOUNCY -> Math.clamp(value, 0.0f, 2.0f);
            case WearablesCodec.TRAIT_STAT_JUMP_COUNT -> Math.clamp(Math.round(value), 0, 16);
            case WearablesCodec.TRAIT_STAT_PROTECTION_CAP -> Math.clamp(value, -20.0f, 4.75f);
            case WearablesCodec.TRAIT_STAT_CRITICAL_DAMAGE_MULT,
                 WearablesCodec.TRAIT_STAT_KNOCKBACK_MULT,
                 WearablesCodec.TRAIT_STAT_GOOD_EFFECT_DURATION_MULT,
                 WearablesCodec.TRAIT_STAT_BAD_EFFECT_DURATION_MULT -> Math.clamp(value, 0.0f, 16.0f);
            default -> value;
        };
        boolean isDefault = clamped == WearablesCodec.traitStatDefault(stat);
        Integer eKey = Integer.valueOf(entityId);
        Integer mKey = Integer.valueOf(modSlot);
        EntityScalarState st = isDefault
            ? SCALARS.get(eKey)
            : SCALARS.computeIfAbsent(eKey, k -> new EntityScalarState());
        if (st == null) {
            return true;
        }
        synchronized (st) {
            float[] arr = st.byMod.get(mKey);
            if (isDefault) {
                if (arr == null) return true;
                arr[stat] = Float.NaN;
                if (EntityScalarState.isAllUnset(arr)) {
                    st.byMod.remove(mKey);
                }
            } else {
                if (arr == null) {
                    if (SCALARS.size() > WearablesCodec.MAX_TRACKED_ENTITIES && st.byMod.isEmpty()) {
                        SCALARS.remove(eKey, st);
                        return false;
                    }
                    arr = new float[WearablesCodec.TRAIT_STAT_MAX + 1];
                    java.util.Arrays.fill(arr, Float.NaN);
                    st.byMod.put(mKey, arr);
                }
                arr[stat] = clamped;
            }
            st.rebuild();
            if (st.byMod.isEmpty()) {
                SCALARS.remove(eKey, st);
            }
        }
        activeScalarCount = SCALARS.size();
        return true;
    }

    /** Clears all scalars owned by {@code modSlot}, returning the affected entity IDs for S2C sync. */
    static List<Integer> clearScalarsForSlot(int modSlot) {
        if (activeScalarCount == 0) return List.of();
        Integer mKey = Integer.valueOf(modSlot);
        ArrayList<Integer> touched = new ArrayList<>();
        for (Map.Entry<Integer, EntityScalarState> e : SCALARS.entrySet()) {
            EntityScalarState st = e.getValue();
            synchronized (st) {
                if (st.byMod.remove(mKey) != null) {
                    st.rebuild();
                    touched.add(e.getKey());
                    if (st.byMod.isEmpty()) {
                        SCALARS.remove(e.getKey(), st);
                    }
                }
            }
        }
        activeScalarCount = SCALARS.size();
        return touched;
    }

    static void removeEntity(int entityId) {
        if (activeScalarCount != 0 && SCALARS.remove(Integer.valueOf(entityId)) != null) {
            activeScalarCount = SCALARS.size();
        }
    }

    static MergedScalars serverScalarsOf(int entityId) {
        if (activeScalarCount == 0) return MergedScalars.DEFAULT;
        EntityScalarState st = SCALARS.get(Integer.valueOf(entityId));
        return st != null ? st.merged : MergedScalars.DEFAULT;
    }

    static int remoteTraitMaskOf(int entityId) {
        if (activeRemoteCount == 0) return 0;
        RemoteSnapshot rs = REMOTE_CLIENT.get(Integer.valueOf(entityId));
        return rs != null ? rs.traitMask() : 0;
    }

    static int traitMaskOf(Entity entity) {
        if (entity == null) return 0;
        int m = Mc264Attributes.traitMaskOfId(entity.getId());
        if (m != 0) return m;
        if (activeRemoteCount != 0 && entity.level() != null && entity.level().isClientSide()) {
            RemoteSnapshot rs = REMOTE_CLIENT.get(Integer.valueOf(entity.getId()));
            return rs != null ? rs.traitMask() : 0;
        }
        return 0;
    }

    static MergedScalars scalarsOf(Entity entity) {
        if (entity == null || (activeScalarCount == 0 && activeRemoteCount == 0)) {
            return null;
        }
        if (activeScalarCount != 0) {
            EntityScalarState st = SCALARS.get(Integer.valueOf(entity.getId()));
            if (st != null) return st.merged;
        }
        if (activeRemoteCount != 0 && entity.level() != null && entity.level().isClientSide()) {
            RemoteSnapshot rs = REMOTE_CLIENT.get(Integer.valueOf(entity.getId()));
            if (rs != null) return rs.scalars();
        }
        return null;
    }

    static boolean hasTrait(Entity entity, int bit) {
        if (Mc264Attributes.activeTraitCount() == 0 && activeRemoteCount == 0) return false;
        return (traitMaskOf(entity) & bit) != 0;
    }

    /** Fast check used by {@link EntityMoves} to bypass the {@code ClassValue} fluid-walk cache. */
    static boolean hasFluidWalkTrait(Entity entity) {
        if (Mc264Attributes.activeTraitCount() == 0 && activeRemoteCount == 0) return false;
        return (traitMaskOf(entity) & WearablesCodec.TRAIT_FLUID_WALK_MASK) != 0;
    }

    /** Fast check used by {@link EntityMoves} and phasing hooks. */
    static boolean hasPhaseWallsTrait(Entity entity) {
        if (Mc264Attributes.activePhaseCount() == 0 && activeRemotePhaseCount == 0) return false;
        return (traitMaskOf(entity) & WearablesCodec.TRAIT_PHASE_WALLS) != 0;
    }

    // -----------------------------------------------------------------------
    // S2C replication (marrow:traits, MTR1) for dedicated / remote servers
    // -----------------------------------------------------------------------

    static byte[] encodeMtr1(int entityId, int traitMask, MergedScalars sc) {
        boolean empty = traitMask == 0 && (sc == null || sc.isDefault());
        if (empty) {
            byte[] b = new byte[WearablesCodec.MTR1_CLEAR_BYTES];
            WearablesCodec.putLe32(b, 0, WearablesCodec.MTR1_MAGIC);
            b[4] = (byte) WearablesCodec.MTR1_VERSION;
            b[6] = (byte) WearablesCodec.MTR1_FLAG_CLEAR;
            WearablesCodec.putLe32(b, 8, entityId);
            return b;
        }
        MergedScalars s = sc != null ? sc : MergedScalars.DEFAULT;
        byte[] b = new byte[WearablesCodec.MTR1_SET_BYTES];
        WearablesCodec.putLe32(b, 0, WearablesCodec.MTR1_MAGIC);
        b[4] = (byte) WearablesCodec.MTR1_VERSION;
        WearablesCodec.putLe32(b, 8, entityId);
        WearablesCodec.putLe32(b, 12, traitMask & WearablesCodec.TRAIT_MASK);
        WearablesCodec.putLe32(b, 16, Float.floatToRawIntBits(s.swimSpeedMult()));
        WearablesCodec.putLe32(b, 20, Float.floatToRawIntBits(s.iceSlipResistance()));
        WearablesCodec.putLe32(b, 24, Float.floatToRawIntBits(s.eatingSpeedMult()));
        WearablesCodec.putLe32(b, 28, Float.floatToRawIntBits(s.drinkingSpeedMult()));
        WearablesCodec.putLe32(b, 32, Float.floatToRawIntBits(s.nightVisionScale()));
        WearablesCodec.putLe32(b, 36, Float.floatToRawIntBits(s.baseHarvestTier()));
        WearablesCodec.putLe32(b, 40, Float.floatToRawIntBits(s.breakSpeedMult()));
        WearablesCodec.putLe32(b, 44, Float.floatToRawIntBits(s.useItemSpeedMult()));
        WearablesCodec.putLe32(b, 48, Float.floatToRawIntBits(s.bouncy()));
        WearablesCodec.putLe32(b, 52, Float.floatToRawIntBits(s.jumpCount()));
        return b;
    }

    /** Applies an inbound S2C {@code MTR1} payload on a remote client. Returns {@code true} if valid. */
    static boolean onClientTraitsPayload(byte[] data) {
        if (data == null || data.length < WearablesCodec.MTR1_CLEAR_BYTES) {
            return false;
        }
        if (WearablesCodec.le32(data, 0) != WearablesCodec.MTR1_MAGIC
            || WearablesCodec.le16u(data, 4) != WearablesCodec.MTR1_VERSION) {
            return false;
        }
        int flags = WearablesCodec.le16u(data, 6);
        int entityId = WearablesCodec.le32(data, 8);
        if (entityId == 0) return false;
        if (flags == WearablesCodec.MTR1_FLAG_BREAK_POS) {
            return Mc264EntityControl.onClientBreakPosPayload(data);
        }
        if ((flags & WearablesCodec.MTR1_FLAG_CLEAR) != 0) {
            if (flags != WearablesCodec.MTR1_FLAG_CLEAR || data.length != WearablesCodec.MTR1_CLEAR_BYTES) {
                return false;
            }
            REMOTE_CLIENT.remove(Integer.valueOf(entityId));
            recountRemote();
            return true;
        }
        if (flags != 0 || (data.length != WearablesCodec.MTR1_SET_BYTES
            && data.length != WearablesCodec.MTR1_SET_BYTES_V2
            && data.length != WearablesCodec.MTR1_SET_BYTES_V1)) {
            return false;
        }
        int mask = WearablesCodec.le32(data, 12) & WearablesCodec.TRAIT_MASK;
        float swim = clampFinite(Float.intBitsToFloat(WearablesCodec.le32(data, 16)), 0.0f, 16.0f, 1.0f);
        float ice = clampFinite(Float.intBitsToFloat(WearablesCodec.le32(data, 20)), 0.0f, 1.0f, 0.0f);
        float eat = clampFinite(Float.intBitsToFloat(WearablesCodec.le32(data, 24)), 0.05f, 64.0f, 1.0f);
        float drink = clampFinite(Float.intBitsToFloat(WearablesCodec.le32(data, 28)), 0.05f, 64.0f, 1.0f);
        float nv = clampFinite(Float.intBitsToFloat(WearablesCodec.le32(data, 32)), 0.0f, 1.0f, 0.0f);
        int tier = Math.clamp(Math.round(clampFinite(Float.intBitsToFloat(WearablesCodec.le32(data, 36)), 0.0f, 5.0f, 0.0f)), 0, 5);
        float brk = data.length >= WearablesCodec.MTR1_SET_BYTES_V2
            ? clampFinite(Float.intBitsToFloat(WearablesCodec.le32(data, 40)), 0.0f,
                com.marrow.hostcore.CombatEntityCodec.BREAK_SPEED_MULT_MAX, 1.0f)
            : 1.0f;
        float useSpd = data.length >= WearablesCodec.MTR1_SET_BYTES
            ? clampFinite(Float.intBitsToFloat(WearablesCodec.le32(data, 44)), 0.0f, 5.0f, 1.0f) : 1.0f;
        float bouncy = data.length >= WearablesCodec.MTR1_SET_BYTES
            ? clampFinite(Float.intBitsToFloat(WearablesCodec.le32(data, 48)), 0.0f, 2.0f, 0.0f) : 0.0f;
        int jumps = data.length >= WearablesCodec.MTR1_SET_BYTES
            ? Math.clamp(Math.round(clampFinite(Float.intBitsToFloat(WearablesCodec.le32(data, 52)), 0.0f, 16.0f, 0.0f)), 0, 16) : 0;
        MergedScalars sc = new MergedScalars(
            swim, ice, eat, drink, 0.0f, 0.0f, 0.0f, 0.0f, 1.0f, tier, nv, 1.0f, brk,
            useSpd, bouncy, jumps, 0.0f, 1.0f, 1.0f, 1.0f, 1.0f);
        if (mask == 0 && sc.isDefault()) {
            REMOTE_CLIENT.remove(Integer.valueOf(entityId));
        } else {
            if (!REMOTE_CLIENT.containsKey(Integer.valueOf(entityId))
                && REMOTE_CLIENT.size() >= WearablesCodec.MAX_TRACKED_ENTITIES) {
                return false;
            }
            REMOTE_CLIENT.put(Integer.valueOf(entityId), new RemoteSnapshot(mask, sc));
        }
        recountRemote();
        return true;
    }

    /** Replicates {@code entityId}'s merged traits/scalars to its owning and tracking remote players. */
    static void syncEntityToTrackers(MinecraftServer srv, Mc264Adapter adapter, int entityId) {
        if (srv == null || adapter == null || entityId == 0) return;
        boolean integrated = !adapter.runtime().isDedicatedServer();
        Entity e = adapter.resolveTargetEntity(srv, Mc264Adapter.liveEntityId(entityId), entityId);
        if (e == null || !(e.level() instanceof ServerLevel sl)) return;
        int mask = Mc264Attributes.traitMaskOfId(entityId);
        MergedScalars sc = serverScalarsOf(entityId);
        ClientboundCustomPayloadPacket pkt = null;
        if (e instanceof ServerPlayer owner && owner.connection != null
            && !(integrated && srv.isSingleplayerOwner(owner.nameAndId()))) {
            pkt = makePacket(entityId, mask, sc);
            owner.connection.send(pkt);
        }
        List<ServerPlayer> trackers = sl.getChunkSource().chunkMap.getPlayers(e.chunkPosition(), false);
        if (trackers != null) {
            for (int i = 0; i < trackers.size(); i++) {
                ServerPlayer sp = trackers.get(i);
                if (sp == null || sp == e || sp.connection == null) continue;
                if (integrated && srv.isSingleplayerOwner(sp.nameAndId())) continue;
                if (pkt == null) pkt = makePacket(entityId, mask, sc);
                sp.connection.send(pkt);
            }
        }
    }

    /** Sends active traits/scalars of {@code entity} to a newly pairing remote {@code watcher}. */
    static void syncEntityToWatcher(Mc264Adapter adapter, Entity entity, ServerPlayer watcher) {
        if (adapter == null || entity == null || watcher == null || watcher.connection == null) return;
        if (Mc264Attributes.activeTraitCount() == 0 && activeScalarCount == 0) return;
        MinecraftServer srv = watcher.level().getServer();
        if (!adapter.runtime().isDedicatedServer() && srv != null && srv.isSingleplayerOwner(watcher.nameAndId())) {
            return;
        }
        int eid = entity.getId();
        int mask = Mc264Attributes.traitMaskOfId(eid);
        MergedScalars sc = serverScalarsOf(eid);
        if (mask == 0 && sc.isDefault()) return;
        watcher.connection.send(makePacket(eid, mask, sc));
    }

    private static ClientboundCustomPayloadPacket makePacket(int entityId, int mask, MergedScalars sc) {
        return new ClientboundCustomPayloadPacket(
            new MarrowPayload(MarrowPayload.typeFor(WearablesCodec.CHANNEL_TRAITS), encodeMtr1(entityId, mask, sc)));
    }

    // -----------------------------------------------------------------------
    // Zero-tax ClassFileHooker callbacks (common: server + client)
    // -----------------------------------------------------------------------

    /** {@code LivingEntity.canStandOnFluid(FluidState)} tailFilterReturn. */
    @SuppressWarnings("deprecation")
    public static boolean filterCanStandOnFluid(boolean orig, LivingEntity entity, FluidState fluid) {
        if (orig || fluid == null || fluid.isEmpty()) return orig;
        if (Mc264Attributes.activeTraitCount() == 0 && activeRemoteCount == 0) return false;
        int m = traitMaskOf(entity);
        if ((m & WearablesCodec.TRAIT_WALK_ON_ALL_FLUIDS) != 0) return true;
        if ((m & WearablesCodec.TRAIT_WALK_ON_WATER) != 0 && fluid.is(FluidTags.WATER)) return true;
        if ((m & WearablesCodec.TRAIT_WALK_ON_LAVA) != 0 && fluid.is(FluidTags.LAVA)) return true;
        return false;
    }

    /**
     * {@code LivingEntity.getLiquidCollisionShape()} tailFilterReturn.
     * In 26.4.1, {@code LiquidBlock.getCollisionShape} maps colliding {@code LivingEntity} instances
     * through {@code getLiquidCollisionShape()} (which defaults to {@code Shapes.empty()}), then
     * checks {@code isAbove} and {@code canStandOnFluid}. Returning {@code Shapes.block()} lets
     * fluid-walking wearers stand cleanly on the surface without dipping into lava.
     */
    public static VoxelShape filterLiquidCollisionShape(VoxelShape orig, LivingEntity entity) {
        if (orig != null && !orig.isEmpty()) return orig;
        if (hasFluidWalkTrait(entity)) {
            return Shapes.block();
        }
        return orig;
    }

    /**
     * {@code LivingEntity.shouldTravelInFluid(FluidState)} tailFilterReturn.
     * Disables water travel for {@code TRAIT_SINK_IN_WATER}, and preserves normal swimming when a
     * fluid-walking wearer is already submerged inside a liquid (since {@code Shapes.block()} keeps
     * surface walkers out of the fluid box).
     */
    public static boolean filterShouldTravelInFluid(boolean orig, LivingEntity entity, FluidState fluid) {
        if (entity == null || (Mc264Attributes.activeTraitCount() == 0 && activeRemoteCount == 0)) return orig;
        int m = traitMaskOf(entity);
        if (orig) {
            if (entity.isInWater() && !entity.isInLava() && (m & WearablesCodec.TRAIT_SINK_IN_WATER) != 0) {
                return false;
            }
            return true;
        }
        if ((m & WearablesCodec.TRAIT_FLUID_WALK_MASK) != 0
            && (m & WearablesCodec.TRAIT_SINK_IN_WATER) == 0
            && entity.isInLiquid()
            && entity.isAffectedByFluids()) {
            return true;
        }
        return false;
    }

    /** {@code LivingEntity.travel(Vec3)} headVeto for {@code TRAIT_SWIM_IN_AIR}. */
    public static boolean onLivingTravelAirSwim(LivingEntity entity, Vec3 travelVec) {
        if (Mc264Attributes.activeTraitCount() == 0 && activeRemoteCount == 0) return false;
        if (entity == null || travelVec == null || entity.isInWater() || entity.isInLava()
            || entity.isPassenger() || entity.isFallFlying() || !entity.isSwimming()) {
            return false;
        }
        if (entity instanceof Player p && (p.getAbilities().flying || p.isSpectator())) {
            return false;
        }
        if ((traitMaskOf(entity) & WearablesCodec.TRAIT_SWIM_IN_AIR) == 0) {
            return false;
        }
        MergedScalars sc = scalarsOf(entity);
        float mult = sc != null ? sc.swimSpeedMult() : 1.0f;
        float speed = 0.04f * mult;
        entity.moveRelative(speed, travelVec);
        Vec3 look = entity.getLookAngle();
        Vec3 vel = entity.getDeltaMovement();
        double dy = vel.y;
        if (travelVec.z > 0.0d) {
            dy += (look.y * 0.25d * mult - dy) * 0.2d;
        }
        entity.setDeltaMovement(vel.x, dy, vel.z);
        entity.move(MoverType.SELF, entity.getDeltaMovement());
        Vec3 after = entity.getDeltaMovement();
        entity.setDeltaMovement(after.x * 0.9d, after.y * 0.85d, after.z * 0.9d);
        entity.resetFallDistance();
        entity.calculateEntityAnimation(false);
        return true;
    }

    /** {@code Player.updateSwimming()} tail hook for {@code TRAIT_SINK_IN_WATER} / {@code TRAIT_SWIM_IN_AIR}. */
    public static void onPlayerUpdateSwimming(Player player) {
        if ((Mc264Attributes.activeTraitCount() == 0 && activeRemoteCount == 0) || player == null) return;
        int m = traitMaskOf(player);
        if ((m & WearablesCodec.TRAIT_SINK_IN_WATER) != 0 && player.isInWater()) {
            player.setSwimming(false);
        } else if ((m & WearablesCodec.TRAIT_SWIM_IN_AIR) != 0
            && !player.getAbilities().flying && !player.isPassenger() && !player.isSpectator()) {
            player.setSwimming(true);
        }
    }

    /** {@code LivingEntity.travelInAir} redirectInvoke on {@code Block.getFriction()}. */
    public static float getBlockFriction(Block block, LivingEntity entity) {
        float base = block.getFriction();
        if (activeScalarCount == 0 && activeRemoteCount == 0) return base;
        MergedScalars sc = scalarsOf(entity);
        if (sc == null || sc.iceSlipResistance() <= 0.0f) return base;
        if (block.defaultBlockState().is(BlockTags.ICE)) {
            return base + (0.6f - base) * sc.iceSlipResistance();
        }
        return base;
    }

    /** {@code LivingEntity.travelInWater} redirectInvoke on {@code LivingEntity.moveRelative(float, Vec3)}. */
    public static void onWaterMoveRelative(LivingEntity entity, float speed, Vec3 rel) {
        if (activeScalarCount != 0 || activeRemoteCount != 0) {
            MergedScalars sc = scalarsOf(entity);
            if (sc != null && sc.swimSpeedMult() != 1.0f) {
                speed *= sc.swimSpeedMult();
            }
        }
        entity.moveRelative(speed, rel);
    }

    /** {@code LivingEntity.jumpInLiquid} redirectInvoke on {@code LivingEntity.addDeltaMovement(double, double, double)}. */
    public static void onJumpInLiquid(LivingEntity entity, double dx, double dy, double dz) {
        if (activeScalarCount != 0 || activeRemoteCount != 0) {
            MergedScalars sc = scalarsOf(entity);
            if (sc != null && sc.swimSpeedMult() != 1.0f) {
                dy *= sc.swimSpeedMult();
            }
        }
        entity.addDeltaMovement(dx, dy, dz);
    }

    /** {@code LivingEntity.dropExperience} redirectInvoke on {@code ExperienceOrb.award(ServerLevel, Vec3, int)}. */
    public static void onDropExperienceAward(
        ServerLevel level, Vec3 pos, int amount, LivingEntity victim, Entity killer
    ) {
        if (activeScalarCount != 0 && amount > 0 && !(victim instanceof Player) && killer != null) {
            MergedScalars sc = scalarsOf(killer);
            if (sc != null && sc.xpDropMult() != 1.0f) {
                amount = Math.max(0, Math.round(amount * sc.xpDropMult()));
            }
        }
        if (amount > 0) {
            ExperienceOrb.award(level, pos, amount);
        }
    }

    /** {@code LivingEntity.tickEffects} redirectInvoke on {@code Level.addParticle}. */
    public static void onEffectAddParticle(
        Level level, ParticleOptions opts, double x, double y, double z, double vx, double vy, double vz,
        LivingEntity entity
    ) {
        if (hasTrait(entity, WearablesCodec.TRAIT_HIDE_EFFECT_PARTICLES)) {
            return;
        }
        level.addParticle(opts, x, y, z, vx, vy, vz);
    }

    /** {@code LivingEntity.hurtServer} tailFilterReturn applying {@code TRAIT_STAT_BONUS_INVULN_TICKS}. */
    public static boolean onAfterHurtServer(boolean hurt, LivingEntity entity) {
        if (entity != null) Mc264Projectiles.clearArmorPierce(entity.getId());
        if (hurt && activeScalarCount != 0 && entity != null && entity.damageCooldownTime == 20) {
            applyBonusInvulnTicks(entity);
        }
        return hurt;
    }

    /** {@code LivingEntity.handleDamageEvent} tail hook applying {@code TRAIT_STAT_BONUS_INVULN_TICKS}. */
    public static void onAfterHandleDamageEvent(LivingEntity entity) {
        if ((activeScalarCount != 0 || activeRemoteCount != 0) && entity != null && entity.damageCooldownTime == 20) {
            applyBonusInvulnTicks(entity);
        }
    }

    private static void applyBonusInvulnTicks(LivingEntity entity) {
        MergedScalars sc = scalarsOf(entity);
        if (sc == null || sc.bonusInvulnTicks() == 0.0f) return;
        int bonus = Math.round(sc.bonusInvulnTicks());
        entity.damageCooldownTime = Math.max(0, entity.damageCooldownTime + bonus);
    }

    /** {@code Entity.isInRain()} tailFilterReturn ({@code TRAIT_NO_RAIN}). */
    public static boolean filterIsInRain(boolean orig, Entity entity) {
        return orig && !hasTrait(entity, WearablesCodec.TRAIT_NO_RAIN);
    }

    /** {@code Player.getDestroySpeed} redirectInvoke on {@code Player.isEyeInFluid(TagKey)}. */
    public static boolean filterDestroySpeedEyeInFluid(Player player, TagKey<Fluid> tag) {
        if (!player.isEyeInFluid(tag)) return false;
        if (Mc264Attributes.activeTraitCount() == 0 && activeRemoteCount == 0) return true;
        int m = traitMaskOf(player);
        return (m & (WearablesCodec.TRAIT_SINK_IN_WATER | WearablesCodec.TRAIT_NO_WATER_MINE_PENALTY)) == 0;
    }

    /** {@code Player.getDestroySpeed} redirectInvoke on {@code Player.onGround()} ({@code TRAIT_NO_AIR_MINE_PENALTY}). */
    public static boolean filterDestroySpeedOnGround(Player player) {
        if (player.onGround()) return true;
        return hasTrait(player, WearablesCodec.TRAIT_NO_AIR_MINE_PENALTY);
    }

    /** {@code Player.getDestroySpeed} tailFilterReturn ({@code TRAIT_STAT_BREAK_SPEED_MULT}). */
    public static float filterDestroySpeed(float orig, Player player) {
        if (orig <= 0.0f || (activeScalarCount == 0 && activeRemoteCount == 0)) return orig;
        MergedScalars sc = scalarsOf(player);
        if (sc == null || sc.breakSpeedMult() == 1.0f) return orig;
        float scaled = orig * sc.breakSpeedMult();
        return Float.isFinite(scaled) ? Math.max(0.0f, scaled) : com.marrow.hostcore.CombatEntityCodec.BREAK_SPEED_MULT_MAX;
    }

    /** {@code Entity.isInWall()} HEAD veto returning {@code false} when {@code TRAIT_PHASE_WALLS} is active. */
    public static boolean shouldSkipInWall(Entity entity) {
        return hasPhaseWallsTrait(entity);
    }

    /** Pure floor-retention predicate for {@code TRAIT_PHASE_WALLS} (package-private for tests). */
    static boolean isPhaseFloorShape(double shapeMaxY, double queryBoxMinY, double entityMinY) {
        return Math.abs(shapeMaxY - queryBoxMinY) < 0.75 || shapeMaxY <= entityMinY + 1.0e-4;
    }

    private static boolean isPhaseDeniedBlock(BlockState state, CollisionGetter getter, BlockPos pos) {
        if (state.getDestroySpeed(getter, pos) < 0.0f) return true;
        TagKey<Block> tm = tagMarrowPhaseDeny;
        if (tm == null) {
            tm = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("marrow", "phase_deny"));
            tagMarrowPhaseDeny = tm;
        }
        if (state.is(tm)) return true;
        TagKey<Block> tc = tagCommonPhaseDeny;
        if (tc == null) {
            tc = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "phase_deny"));
            tagCommonPhaseDeny = tc;
        }
        return state.is(tc);
    }

    /**
     * {@code BlockCollisions.computeNext} redirectInvoke on {@code CollisionContext.getCollisionShape}.
     * Handles {@code getBlockCollisions}, {@code getPreMoveCollisions}, and {@code collidesWithSuffocatingBlock}
     * for {@code TRAIT_PHASE_WALLS} with a single volatile fast-path when no entity is phasing.
     */
    public static VoxelShape filterPhaseCollisionShape(
        CollisionContext ctx,
        BlockState state,
        CollisionGetter getter,
        BlockPos pos,
        AABB box,
        boolean onlySuffocating
    ) {
        if (Mc264Attributes.activePhaseCount() == 0 && activeRemotePhaseCount == 0) {
            return ctx.getCollisionShape(state, getter, pos);
        }
        if (!(ctx instanceof EntityCollisionContext ecc)) {
            return ctx.getCollisionShape(state, getter, pos);
        }
        Entity entity = ecc.getEntity();
        if (!hasPhaseWallsTrait(entity)) {
            return ctx.getCollisionShape(state, getter, pos);
        }
        if (onlySuffocating) {
            return Shapes.empty();
        }
        VoxelShape shape = ctx.getCollisionShape(state, getter, pos);
        if (shape == null || shape.isEmpty()) {
            return shape;
        }
        if (isPhaseDeniedBlock(state, getter, pos)) {
            return shape;
        }
        double shapeMaxY = (double) pos.getY() + shape.max(Direction.Axis.Y);
        double boxMinY = box != null ? box.minY : entity.getBoundingBox().minY;
        if (isPhaseFloorShape(shapeMaxY, boxMinY, entity.getBoundingBox().minY)) {
            return shape;
        }
        return Shapes.empty();
    }

    /** {@code Player.hasCorrectToolForDrops(BlockState)} tailFilterReturn ({@code TRAIT_STAT_BASE_HARVEST_TIER}). */
    public static boolean filterHasCorrectToolForDrops(boolean orig, Player player, BlockState state) {
        if (orig || state == null || (activeScalarCount == 0 && activeRemoteCount == 0)) return orig;
        MergedScalars sc = scalarsOf(player);
        if (sc == null || sc.baseHarvestTier() <= 0) return false;
        if (!state.is(BlockTags.MINEABLE_WITH_PICKAXE)
            && !state.is(BlockTags.MINEABLE_WITH_SHOVEL)
            && !state.is(BlockTags.MINEABLE_WITH_AXE)
            && !state.is(BlockTags.MINEABLE_WITH_HOE)) {
            return false;
        }
        TagKey<Block> incorrect = switch (sc.baseHarvestTier()) {
            case 1 -> BlockTags.INCORRECT_FOR_WOODEN_TOOL;
            case 2 -> BlockTags.INCORRECT_FOR_STONE_TOOL;
            case 3 -> BlockTags.INCORRECT_FOR_IRON_TOOL;
            case 4 -> BlockTags.INCORRECT_FOR_DIAMOND_TOOL;
            default -> BlockTags.INCORRECT_FOR_NETHERITE_TOOL;
        };
        return !state.is(incorrect);
    }

    /** {@code ItemStack.getUseDuration(LivingEntity)} tailFilterReturn for eating/drinking speed multipliers. */
    public static int filterUseDuration(int orig, ItemStack stack, LivingEntity entity) {
        if (orig <= 1 || stack == null || (activeScalarCount == 0 && activeRemoteCount == 0)) return orig;
        MergedScalars sc = scalarsOf(entity);
        if (sc == null) return orig;
        ItemUseAnimation anim = stack.getUseAnimation();
        float mult = 1.0f;
        if (anim == ItemUseAnimation.EAT) {
            mult = sc.eatingSpeedMult();
        } else if (anim == ItemUseAnimation.DRINK) {
            mult = sc.drinkingSpeedMult();
        }
        if (mult == 1.0f || mult <= 0.0f) return orig;
        return Math.max(1, Math.round(orig / mult));
    }

    /** {@code ItemStack.processDurabilityChange} tailFilterReturn clamping indestructible items at 1 HP remaining. */
    public static int filterDurabilityChange(int amount, ItemStack stack) {
        if (amount <= 0 || indestructibleItemCount == 0 || stack == null || stack.isEmpty()) {
            return amount;
        }
        if (!isIndestructibleAtOne(stack.getItem())) {
            return amount;
        }
        int maxDmg = stack.getMaxDamage();
        if (maxDmg <= 0) return amount;
        int allowed = Math.max(0, (maxDmg - 1) - stack.getDamageValue());
        return Math.min(amount, allowed);
    }

    static boolean isIndestructibleAtOne(Item item) {
        if (item instanceof MarrowItem mi) return mi.isIndestructibleAtOne();
        if (item instanceof MarrowBlockItem mbi) return mbi.isIndestructibleAtOne();
        return false;
    }

    /** {@code EnchantmentHelper.getFishingLuckBonus} tailFilterReturn. */
    public static int filterFishingLuck(int orig, Entity entity) {
        if (activeScalarCount == 0 || entity == null) return orig;
        MergedScalars sc = scalarsOf(entity);
        return sc == null ? orig : orig + Math.round(sc.fishingLuck());
    }

    /** {@code EnchantmentHelper.getFishingTimeReduction} tailFilterReturn (caps at {@code 25.0f} unless already higher). */
    public static float filterFishingTimeReduction(float orig, Entity entity) {
        if (activeScalarCount == 0 || entity == null) return orig;
        MergedScalars sc = scalarsOf(entity);
        if (sc == null || sc.fishingLure() <= 0.0f) return orig;
        return applyFishingLure(orig, sc.fishingLure());
    }

    static float applyFishingLure(float orig, float lureBonus) {
        if (lureBonus <= 0.0f) return orig;
        float next = orig + 5.0f * lureBonus;
        return orig > 25.0f ? next : Math.min(25.0f, next);
    }

    /** {@code Villager.updateSpecialPrices} redirectInvoke on {@code Villager.getPlayerReputation(Player)}. */
    public static int getVillagerReputation(Villager villager, Player player) {
        int base = villager.getPlayerReputation(player);
        if (activeScalarCount == 0 || player == null) return base;
        MergedScalars sc = scalarsOf(player);
        return sc == null ? base : base + Math.round(sc.villagerReputation());
    }

    /** {@code ServerGamePacketListenerImpl.handleMovePlayer} tail hook clearing {@code clientIsFloating}. */
    public static void onAfterHandleMovePlayer(ServerGamePacketListenerImpl listener) {
        if ((Mc264Attributes.activeTraitCount() == 0 && activeScalarCount == 0)
            || listener == null || CLIENT_IS_FLOATING == null) return;
        ServerPlayer sp = listener.player;
        if (sp == null) return;
        int m = Mc264Attributes.traitMaskOfId(sp.getId());
        if ((m & (WearablesCodec.TRAIT_ALLOW_FLOATING | WearablesCodec.TRAIT_SWIM_IN_AIR)) != 0) {
            CLIENT_IS_FLOATING.set(listener, Boolean.FALSE);
            return;
        }
        MergedScalars sc = serverScalarsOf(sp.getId());
        if (sc != null && (sc.jumpCount() > 0 || sc.bouncy() > 0.0f)) {
            CLIENT_IS_FLOATING.set(listener, Boolean.FALSE);
        }
    }

    /** {@code LivingEntity.getEntityBounciness()} tailFilterReturn ({@code TRAIT_STAT_BOUNCY}). */
    public static double filterEntityBounciness(double orig, LivingEntity entity) {
        if (activeScalarCount == 0 && activeRemoteCount == 0) return orig;
        MergedScalars sc = scalarsOf(entity);
        return (sc != null && sc.bouncy() > orig) ? sc.bouncy() : orig;
    }

    /** {@code LivingEntity.causeFallDamage} headVeto suppressing fall damage when bouncy and not sneaking. */
    public static boolean shouldCancelBouncyFallDamage(LivingEntity entity) {
        if ((activeScalarCount == 0 && activeRemoteCount == 0) || entity == null || entity.isSuppressingBounce()) {
            return false;
        }
        MergedScalars sc = scalarsOf(entity);
        return sc != null && sc.bouncy() > 0.0f;
    }

    /** Replaces {@code CombatRules.getDamageAfterMagicAbsorb(FF)F} in {@code LivingEntity.getDamageAfterMagicAbsorb}. */
    public static float applyMagicAbsorb(float damage, float epf, LivingEntity entity) {
        float cap = 20.0f;
        if (activeScalarCount != 0 && entity != null) {
            MergedScalars sc = scalarsOf(entity);
            if (sc != null && sc.protectionCapBonus() != 0.0f) {
                cap = Math.clamp(20.0f + sc.protectionCapBonus(), 0.0f, 24.75f);
            }
        }
        float clamped = Math.clamp(epf, 0.0f, cap);
        return damage * (1.0f - clamped / 25.0f);
    }

    /** Scales vanilla's {@code 1.5f} critical-hit multiplier in {@code Player.attack} ({@code TRAIT_STAT_CRITICAL_DAMAGE_MULT}). */
    public static float scaleCriticalFactor(float baseFactor, Player player) {
        if (activeScalarCount == 0 || player == null) return baseFactor;
        MergedScalars sc = scalarsOf(player);
        return sc != null ? baseFactor * sc.criticalDamageMult() : baseFactor;
    }

    /** Scales incoming knockback strength in {@code LivingEntity.knockback} ({@code TRAIT_STAT_KNOCKBACK_MULT}). */
    public static double scaleKnockback(double strength, LivingEntity entity) {
        if (activeScalarCount == 0 || entity == null) return strength;
        MergedScalars sc = scalarsOf(entity);
        return sc != null ? strength * sc.knockbackMult() : strength;
    }

    /**
     * Head filter on {@code LivingEntity.addEffect(MobEffectInstance, Entity)}.
     * Applies {@code TRAIT_STAT_GOOD_EFFECT_DURATION_MULT} / {@code BAD_EFFECT_DURATION_MULT} and
     * dispatches {@code .EffectApply} ({@code EXT_HOOK_ID_EFFECT_APPLY = 18}) on the server.
     * Returns {@code null} to cancel applying the effect.
     */
    public static net.minecraft.world.effect.MobEffectInstance filterAddEffect(
        LivingEntity entity, net.minecraft.world.effect.MobEffectInstance inst, Entity source
    ) {
        if (entity == null || inst == null || entity.level().isClientSide()) {
            return inst;
        }
        net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> holder = inst.getEffect();
        net.minecraft.world.effect.MobEffect eff = holder != null ? holder.value() : null;
        if (eff == null) return inst;
        net.minecraft.world.effect.MobEffectCategory cat = eff.getCategory();
        net.minecraft.world.effect.MobEffectInstance cur = inst;

        if (activeScalarCount != 0 && !cur.isInfiniteDuration() && !eff.isInstantaneous()) {
            MergedScalars sc = scalarsOf(entity);
            if (sc != null) {
                float mult = cat == net.minecraft.world.effect.MobEffectCategory.BENEFICIAL
                    ? sc.goodEffectDurationMult()
                    : (cat == net.minecraft.world.effect.MobEffectCategory.HARMFUL ? sc.badEffectDurationMult() : 1.0f);
                if (mult != 1.0f) {
                    int scaled = Math.round(cur.getDuration() * mult);
                    if (scaled <= 0) return null;
                    cur = new net.minecraft.world.effect.MobEffectInstance(
                        holder, scaled, cur.getAmplifier(), cur.isAmbient(), cur.isVisible(), cur.showIcon());
                }
            }
        }

        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        com.marrow.hostcore.HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null || !rt.hasActiveExtHooks()) {
            return cur;
        }
        net.minecraft.resources.Identifier effKey = holder.unwrapKey()
            .map(net.minecraft.resources.ResourceKey::identifier)
            .orElseGet(() -> net.minecraft.core.registries.BuiltInRegistries.MOB_EFFECT.getKey(eff));
        if (effKey == null) return cur;
        int catCode = switch (cat) {
            case BENEFICIAL -> 0;
            case HARMFUL -> 1;
            case NEUTRAL -> 2;
        };
        int flags = (cur.isAmbient() ? 1 : 0)
            | (cur.isVisible() ? 2 : 0)
            | (cur.showIcon() ? 4 : 0)
            | (entity instanceof ServerPlayer ? 8 : 0);
        int pid = entity instanceof ServerPlayer sp ? sp.getId() : 0;
        long srcId = source != null ? Mc264Adapter.liveEntityId(source.getId()) : 0L;
        int dim = Mc264Adapter.dimensionId(entity.level());
        var outcome = rt.dispatchEffectApply(
            catCode, flags, dim, pid, Mc264Adapter.liveEntityId(entity.getId()), srcId,
            com.marrow.hostcore.Xxh64.hash(effKey.toString()), cur.getDuration(), cur.getAmplifier()
        );
        if (outcome.cancel()) return null;
        if (outcome.modified()) {
            if (outcome.durationTicks() == 0 && !eff.isInstantaneous()) return null;
            return new net.minecraft.world.effect.MobEffectInstance(
                holder, outcome.durationTicks(), outcome.amplifier(),
                cur.isAmbient(), cur.isVisible(), cur.showIcon());
        }
        return cur;
    }

    /** Predicate for {@code TRAIT_REPEL_CREEPERS}. */
    public static boolean repelsCreepers(LivingEntity entity) {
        return hasTrait(entity, WearablesCodec.TRAIT_REPEL_CREEPERS);
    }

    /** {@code Creeper.registerGoals()} tail hook injecting a priority-3 {@link AvoidEntityGoal}. */
    public static void onCreeperRegisterGoals(Creeper creeper) {
        if (creeper == null) return;
        creeper.getGoalSelector().addGoal(
            3,
            new AvoidEntityGoal<>(
                creeper,
                Player.class,
                Mc264EntityTraits::repelsCreepers,
                6.0f,
                1.0d,
                1.3d,
                EntitySelector.NO_CREATIVE_OR_SPECTATOR::test
            )
        );
    }

    /** {@code NearestAttackableTargetGoal.canUse()} tailFilterReturn vetoing creeper targeting of repelling wearers. */
    public static boolean filterCreeperNearestTarget(boolean orig, Mob mob, LivingEntity target) {
        if (!orig || Mc264Attributes.activeTraitCount() == 0) return orig;
        return !(mob instanceof Creeper && repelsCreepers(target));
    }

    /** {@code HurtByTargetGoal.canUse()} tailFilterReturn vetoing creeper retaliation against repelling wearers. */
    public static boolean filterCreeperHurtByTarget(boolean orig, Mob mob) {
        if (!orig || Mc264Attributes.activeTraitCount() == 0) return orig;
        return !(mob instanceof Creeper && repelsCreepers(mob.getLastHurtByMob()));
    }

    /** {@code Phantom$PhantomSweepAttackGoal.canContinueToUse()} tailFilterReturn for {@code TRAIT_REPEL_PHANTOMS}. */
    public static boolean filterPhantomSweep(boolean orig, Phantom phantom) {
        if (!orig || Mc264Attributes.activeTraitCount() == 0 || phantom == null) return orig;
        LivingEntity target = phantom.getTarget();
        if (target == null || !hasTrait(target, WearablesCodec.TRAIT_REPEL_PHANTOMS)) {
            return true;
        }
        if (phantom.distanceToSqr(target) > 256.0d) {
            return true;
        }
        CatSoundVariant classic = SoundEvents.CAT_SOUNDS.get(CatSoundVariants.SoundSet.CLASSIC);
        if (classic != null) {
            Optional<Holder<SoundEvent>> hiss = classic.adultSounds().hissSound();
            if (hiss.isPresent()) {
                target.level().playSound(
                    null, target.getX(), target.getY(), target.getZ(),
                    hiss.get().value(), SoundSource.PLAYERS, 1.0f, 1.0f);
            }
        }
        return false;
    }

    /**
     * {@code beforeInvoke} hook on {@code setHealth(float)} inside {@code LivingEntity.actuallyHurt}
     * and {@code Player.actuallyHurt}: dispatches non-cancellable {@code .LivingDamaged} ({@code MLD1}).
     */
    public static void onLivingActuallyHurt(
        LivingEntity victim, ServerLevel level, DamageSource source, float postMitigation
    ) {
        if (victim == null || level == null || !Float.isFinite(postMitigation) || postMitigation <= 0.0f) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (!rt.hasActiveExtHooks()) return;
        float healthBefore = Math.max(0.0f, victim.getHealth());
        float actual = healthBefore - Math.max(0.0f, healthBefore - postMitigation);
        Entity attacker = source != null ? source.getEntity() : null;
        Entity direct = source != null ? source.getDirectEntity() : null;
        long dtHash = 0L;
        long weaponHash = 0L;
        int flags = 0;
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
            flags = Mc264Adapter.combatFlagsFor(source, attacker);
        }
        rt.dispatchLivingDamaged(
            Mc264Adapter.dimensionId(level),
            Mc264Adapter.liveEntityId(victim.getId()),
            attacker != null ? Mc264Adapter.liveEntityId(attacker.getId()) : 0L,
            direct != null ? Mc264Adapter.liveEntityId(direct.getId()) : 0L,
            dtHash,
            weaponHash,
            actual,
            postMitigation,
            healthBefore,
            flags
        );
    }
}
