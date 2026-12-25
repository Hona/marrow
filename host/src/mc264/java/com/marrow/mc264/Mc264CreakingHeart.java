package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.TrailParticleOption;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.util.RandomSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.creaking.Creaking;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Common, dedicated-server-safe home-block binding proxy letting vanilla {@link Creaking} mobs stay
 * heart-bound to {@link MarrowBlock}s carrying {@link McntDefs#MBLX_HI_CREAKING_HEART} without a
 * {@code CreakingHeartBlockEntity} subclass.
 *
 * <p>Owned per mod slot, bounded to {@link HostCallCodec#ENTITY_HOME_BIND_MAX_ENTRIES}
 * ({@code 4096}), and cleared automatically on disable, quarantine, trap, unload
 * ({@link HostCallCodec#HC_BLOCK_POLICY_CLEAR_SLOT}), and server stop ({@link #reset()}).
 */
public final class Mc264CreakingHeart {
    /** Vanilla {@code CreakingHeartBlockEntity} trail particle color (creaking to heart). */
    static final int TRAIL_COLOR_TO_HEART = 0x5F5F5F;
    /** Vanilla {@code CreakingHeartBlockEntity} reverse trail particle color (heart to creaking). */
    static final int TRAIL_COLOR_FROM_HEART = 0xFC7812;
    private static final long TRAIL_COOLDOWN_TICKS = 20L;

    /** Stored per-entity home-block binding. */
    record HomeBinding(int ownerSlot, int dim, int x, int y, int z, long lastTrailTick) {}

    private static final Set<Block> HEART_BLOCKS = ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<UUID, HomeBinding> BINDINGS = new ConcurrentHashMap<>();
    private static volatile int heartBlockCount;
    private static volatile int bindingCount;

    private Mc264CreakingHeart() {}

    /** Updates the fast-path {@link McntDefs#MBLX_HI_CREAKING_HEART} block set on registration. */
    static void registerBlockFlags(Block blk, McntDefs.BlockExtras ex) {
        if (blk == null || ex == null) return;
        if (ex.hasFlagHi(McntDefs.MBLX_HI_CREAKING_HEART)) {
            HEART_BLOCKS.add(blk);
        } else {
            HEART_BLOCKS.remove(blk);
        }
        heartBlockCount = HEART_BLOCKS.size();
    }

    /** Returns {@code true} when {@code blk} is registered with {@link McntDefs#MBLX_HI_CREAKING_HEART}. */
    static boolean isHeartBlock(Block blk) {
        return heartBlockCount > 0 && blk != null && HEART_BLOCKS.contains(blk);
    }

    /** Clears all active entity-to-heart bindings on server stop or world unload. */
    public static void reset() {
        BINDINGS.clear();
        bindingCount = 0;
    }

    /** Thread-safely removes all bindings owned by {@code slot}. */
    public static boolean clearSlot(int slot) {
        if (slot < 0 || bindingCount == 0) return false;
        boolean removed = BINDINGS.entrySet().removeIf(e -> e.getValue().ownerSlot() == slot);
        if (removed) {
            bindingCount = BINDINGS.size();
        }
        return removed;
    }

    /** Returns the number of active bindings (for tests). */
    public static int bindingCount() {
        return bindingCount;
    }

    /** Stores a raw binding directly for compile-only-CP unit tests. */
    static boolean putBindingForTest(UUID uuid, int slot, int dim, int x, int y, int z) {
        if (uuid == null || slot < 0) return false;
        HomeBinding prev = BINDINGS.get(uuid);
        if (prev == null && BINDINGS.size() >= HostCallCodec.ENTITY_HOME_BIND_MAX_ENTRIES) {
            return false;
        }
        if (prev != null && prev.ownerSlot() != slot) {
            return false;
        }
        BINDINGS.put(uuid, new HomeBinding(slot, dim, x, y, z, Long.MIN_VALUE));
        bindingCount = BINDINGS.size();
        return true;
    }

    /** Returns the binding for {@code uuid}, or {@code null} (for tests). */
    static HomeBinding bindingOf(UUID uuid) {
        return uuid != null ? BINDINGS.get(uuid) : null;
    }

    /**
     * Handles {@link HostCallCodec#HC_ENTITY_BIND_HOME} (32 B request -> 1 B bool):
     * {@code slot:u32@0, entity:u64@4, dim:i32@12, x:i32@16, y:i32@20, z:i32@24, bind:u8@28, pad[3]@29}.
     */
    static int hcEntityBindHome(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 32) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        int slot = HostCallCodec.getLe32(in, 0);
        long rawId = HostCallCodec.getLe64(in, 4);
        int dim = HostCallCodec.getLe32(in, 12);
        int x = HostCallCodec.getLe32(in, 16);
        int y = HostCallCodec.getLe32(in, 20);
        int z = HostCallCodec.getLe32(in, 24);
        int bindByte = in[28] & 0xFF;
        if (slot < 0 || rawId == 0L || bindByte > 1 || in[29] != 0 || in[30] != 0 || in[31] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) {
            return 1;
        }
        Entity entity = ad.resolveTargetEntity(srv, rawId, (int) rawId);
        if (!(entity instanceof Creaking creaking)) {
            return 1;
        }
        UUID uuid = creaking.getUUID();
        BlockPos pos = new BlockPos(x, y, z);
        if (bindByte == 0) {
            HomeBinding cur = BINDINGS.get(uuid);
            if (cur == null || cur.ownerSlot() != slot
                || cur.dim() != dim || cur.x() != x || cur.y() != y || cur.z() != z) {
                return 1;
            }
            if (BINDINGS.remove(uuid, cur)) {
                bindingCount = BINDINGS.size();
                if (creaking.isAlive() && pos.equals(creaking.getHomePos())) {
                    HostCoreRuntime rt = ad.runtime();
                    if (rt != null && (rt.isInHostCall() || rt.isInNativeDispatch())) {
                        // Defer tearDown so EXT_HOOK_ENTITY_TRACK is not skipped as re-entrant.
                        rt.deferPostDispatch(() -> {
                            if (creaking.isAlive() && pos.equals(creaking.getHomePos())) {
                                creaking.tearDown();
                            }
                        });
                    } else {
                        creaking.tearDown();
                    }
                }
                out[0] = 1;
            }
            return 1;
        }
        if (!creaking.isAlive()) {
            return 1;
        }
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null || creaking.level() != sl || !sl.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return 1;
        }
        BlockState state = sl.getBlockState(pos);
        if (!(state.getBlock() instanceof MarrowBlock) || !isHeartBlock(state.getBlock())) {
            return 1;
        }
        HomeBinding prev = BINDINGS.get(uuid);
        if (prev != null && prev.ownerSlot() != slot) {
            return 1;
        }
        if (prev == null && BINDINGS.size() >= HostCallCodec.ENTITY_HOME_BIND_MAX_ENTRIES) {
            return 1;
        }
        BINDINGS.put(uuid, new HomeBinding(slot, dim, x, y, z, Long.MIN_VALUE));
        bindingCount = BINDINGS.size();
        creaking.setTransient(pos);
        out[0] = 1;
        return 1;
    }

    /**
     * {@code REDIRECT_INVOKE} on {@code Creaking.setHealth(F)V} inside {@link Creaking#tick()}.
     * Keeps a {@link Creaking} alive while its {@code homePos} holds a bound
     * {@link McntDefs#MBLX_HI_CREAKING_HEART} {@link MarrowBlock}.
     */
    public static void onTickSetHealth(Creaking creaking, float health) {
        if (creaking == null) return;
        if (bindingCount > 0 && health == 0.0f) {
            BlockPos home = creaking.getHomePos();
            if (home != null && isProtected(creaking, home, true)) {
                return;
            }
        }
        creaking.setHealth(health);
    }

    /**
     * {@code AFTER_INVOKE} on {@code Creaking.gameEvent(Holder)V} inside
     * {@link Creaking#hurtServer(ServerLevel, DamageSource, float)}. Plays the hurt sound, emits
     * {@link TrailParticleOption} particles on player hits, and dispatches
     * {@link HostCallCodec#BEV_CREAKING_HURT}.
     */
    public static void onHurtServer(
        Creaking creaking,
        ServerLevel level,
        DamageSource source,
        BlockPos homePos,
        Player blamedPlayer
    ) {
        if (bindingCount == 0 || creaking == null || level == null || homePos == null) {
            return;
        }
        if (!isProtected(creaking, homePos, false)) {
            return;
        }
        if (source != null && creaking instanceof LivingEntitySoundAccess acc) {
            SoundEvent hurt = acc.marrow$getHurtSound(source);
            if (hurt != null) {
                creaking.playSound(hurt);
            }
        }
        if (blamedPlayer != null) {
            maybeEmitTrailParticles(level, creaking, homePos);
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks()) return;
        BlockState state = level.getBlockState(homePos);
        if (!(state.getBlock() instanceof MarrowBlock mb)) return;

        int dim = Mc264Adapter.dimensionId(level);
        int hx = homePos.getX();
        int hy = homePos.getY();
        int hz = homePos.getZ();
        int cx = creaking.getBlockX();
        int cy = creaking.getBlockY();
        int cz = creaking.getBlockZ();
        int defId = mb.defId();
        int stateId = Block.getId(state);
        long blockHash = mb.blockHash();
        long creakingId = Mc264Adapter.liveEntityId(creaking.getId());
        int aux = blamedPlayer != null ? 1 : 0;
        long attackerId = blamedPlayer != null ? Mc264Adapter.liveEntityId(blamedPlayer.getId()) : 0L;
        int attackerCount = blamedPlayer != null ? 1 : 0;
        int flags = Mc264CraftBlockOps.entityFlags(blamedPlayer != null ? blamedPlayer : creaking);

        if (rt.isInHostCall() || rt.isInNativeDispatch()) {
            rt.deferPostDispatch(() -> rt.invokeBlockEvent(
                HostCallCodec.BEV_CREAKING_HURT, 255, 0, aux, flags,
                dim, hx, hy, hz, cx, cy, cz,
                defId, stateId, blockHash, creakingId, attackerId, attackerCount, 0
            ));
            return;
        }
        rt.invokeBlockEvent(
            HostCallCodec.BEV_CREAKING_HURT, 255, 0, aux, flags,
            dim, hx, hy, hz, cx, cy, cz,
            defId, stateId, blockHash, creakingId, attackerId, attackerCount, 0
        );
    }

    private static boolean isProtected(Creaking creaking, BlockPos home, boolean pruneStale) {
        UUID uuid = creaking.getUUID();
        HomeBinding b = BINDINGS.get(uuid);
        if (b == null) return false;
        Level lvl = creaking.level();
        if (!(lvl instanceof ServerLevel sl)) return false;
        if (b.dim() != Mc264Adapter.dimensionId(sl)
            || b.x() != home.getX() || b.y() != home.getY() || b.z() != home.getZ()) {
            if (pruneStale && BINDINGS.remove(uuid, b)) {
                bindingCount = BINDINGS.size();
            }
            return false;
        }
        if (!sl.hasChunk(home.getX() >> 4, home.getZ() >> 4)) {
            // Do not kill the Creaking just because its heart chunk is temporarily unloaded.
            return true;
        }
        BlockState state = sl.getBlockState(home);
        if (state.getBlock() instanceof MarrowBlock && isHeartBlock(state.getBlock())) {
            return true;
        }
        if (pruneStale && BINDINGS.remove(uuid, b)) {
            bindingCount = BINDINGS.size();
        }
        return false;
    }

    private static void maybeEmitTrailParticles(ServerLevel level, Creaking creaking, BlockPos homePos) {
        UUID uuid = creaking.getUUID();
        HomeBinding cur = BINDINGS.get(uuid);
        if (cur == null) return;
        long now = level.getGameTime();
        if (cur.lastTrailTick() != Long.MIN_VALUE && now - cur.lastTrailTick() < TRAIL_COOLDOWN_TICKS) {
            return;
        }
        BINDINGS.replace(uuid, cur, new HomeBinding(cur.ownerSlot(), cur.dim(), cur.x(), cur.y(), cur.z(), now));
        RandomSource rng = level.getRandom();
        AABB box = creaking.getBoundingBox();
        Vec3 heartCenter = Vec3.atCenterOf(homePos);
        emitBurst(level, rng, box, heartCenter, 20, TRAIL_COLOR_TO_HEART, false);
        emitBurst(level, rng, box, heartCenter, 10, TRAIL_COLOR_FROM_HEART, true);
    }

    private static void emitBurst(
        ServerLevel level,
        RandomSource rng,
        AABB box,
        Vec3 heartCenter,
        int count,
        int color,
        boolean reverse
    ) {
        for (int i = 0; i < count; i++) {
            Vec3 mobPt = new Vec3(
                box.minX + rng.nextDouble() * box.getXsize(),
                box.minY + rng.nextDouble() * box.getYsize(),
                box.minZ + rng.nextDouble() * box.getZsize()
            );
            Vec3 heartPt = heartCenter.add(
                (rng.nextDouble() - 0.5) * 0.6,
                (rng.nextDouble() - 0.5) * 0.6,
                (rng.nextDouble() - 0.5) * 0.6
            );
            Vec3 from = reverse ? heartPt : mobPt;
            Vec3 to = reverse ? mobPt : heartPt;
            int duration = Math.max(10, (int) Math.round(from.distanceTo(to) * 4.0) + rng.nextInt(10));
            level.sendParticles(
                new TrailParticleOption(to, color, duration),
                from.x, from.y, from.z, 1, 0.0, 0.0, 0.0, 0.0
            );
        }
    }
}