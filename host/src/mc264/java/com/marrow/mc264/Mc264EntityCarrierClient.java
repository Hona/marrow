package com.marrow.mc264;

import com.marrow.mc264.Mc264EntityCarrier.CarrierSpec;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Client-only {@link LocalPlayer} interpolation for {@link Mc264EntityCarrier}.
 *
 * <p>Locked carriers ({@code flags == 0}) snap {@code LocalPlayer} and its previous-tick position
 * ({@code xo/yo/zo}, {@code xOld/yOld/zOld}, preserving {@code yRotO/xRotO}) to
 * {@code lerp(start, end, t)} at {@code partialTick} before {@code GameRenderer.extract}, and align
 * the tick pose before {@code LocalPlayer.sendChanges}. Relative carriers apply the per-tick
 * platform delta via {@link MoverType#SHULKER_BOX} before {@code sendChanges} so players walk
 * freely and vanilla interpolates both walk and platform motion at {@code partialTick}.
 */
public final class Mc264EntityCarrierClient {
    private static final long NATURAL_FINISH_GRACE_TICKS = 2L;

    private static CarrierSpec activeSpec;
    private static int activeEntityId;
    private static long activeClearSeq;
    private static double appliedT;

    private Mc264EntityCarrierClient() {}

    /** Clears client-thread tracking state on disconnect or level swap. */
    public static void reset() {
        activeSpec = null;
        activeEntityId = 0;
        activeClearSeq = 0L;
        appliedT = 0.0;
    }

    /** {@code head} hook on {@code LocalPlayer.sendChanges()V} (runs after tick, before {@code sendPosition}). */
    public static void onBeforeSendChanges(LocalPlayer player) {
        if (player == null || (!Mc264EntityCarrier.hasAny() && activeSpec == null)) return;
        Level level = player.level();
        int id = player.getId();
        if (level == null || player.isRemoved() || !player.isAlive() || player.isPassenger()) {
            Mc264EntityCarrier.removeRemote(id);
            reset();
            return;
        }
        int dim = Mc264WorldIdentity.dimensionId(level);
        long gameTime = Math.max(0L, level.getGameTime());
        // ClientLevel.tick() increments gameTime right after LocalPlayer.sendChanges() when running normally.
        boolean runsNormally = level.tickRateManager().runsNormally();
        long effTick = (runsNormally && gameTime < Long.MAX_VALUE) ? gameTime + 1L : gameTime;

        CarrierSpec spec = Mc264EntityCarrier.clientSpecFor(id);
        if (spec == null) {
            maybeSnapNaturalFinish(player, level, dim, effTick);
            reset();
            return;
        }
        if (spec.dim() != dim) {
            Mc264EntityCarrier.removeRemote(id);
            reset();
            return;
        }
        if (spec != activeSpec || id != activeEntityId) {
            activeSpec = spec;
            activeEntityId = id;
            activeClearSeq = Mc264EntityCarrier.clearSeq();
            appliedT = 0.0;
        }
        if (effTick < spec.startTick()) {
            return;
        }
        double t = Mc264EntityCarrier.progress(spec.startTick(), spec.durationTicks(), effTick, 0.0);
        if (spec.isRelative()) {
            double dt = t - appliedT;
            if (dt > 0.0) {
                double dx = (spec.endX() - spec.startX()) * dt;
                double dy = (spec.endY() - spec.startY()) * dt;
                double dz = (spec.endZ() - spec.startZ()) * dt;
                double nx = player.getX() + dx;
                double ny = player.getY() + dy;
                double nz = player.getZ() + dz;
                if (!Mc264EntityCarrier.isValidCoord(nx, ny, nz)
                    || !level.getWorldBorder().isWithinBounds(nx, nz)) {
                    Mc264EntityCarrier.removeRemote(id);
                    reset();
                    return;
                }
                player.move(MoverType.SHULKER_BOX, new Vec3(dx, dy, dz));
                appliedT = t;
            }
            Vec3 dm = player.getDeltaMovement();
            if (dm.y != 0.0) {
                player.setDeltaMovement(dm.x, 0.0, dm.z);
            }
            if (!player.onGround()) {
                player.setOnGround(true);
            }
            player.resetFallDistance();
        } else {
            double tx = Mc264EntityCarrier.lerp(spec.startX(), spec.endX(), t);
            double ty = Mc264EntityCarrier.lerp(spec.startY(), spec.endY(), t);
            double tz = Mc264EntityCarrier.lerp(spec.startZ(), spec.endZ(), t);
            if (!Mc264EntityCarrier.isValidCoord(tx, ty, tz)
                || !level.getWorldBorder().isWithinBounds(tx, tz)) {
                Mc264EntityCarrier.removeRemote(id);
                reset();
                return;
            }
            applyLocked(player, tx, ty, tz);
            appliedT = t;
        }
        if (effTick >= spec.endTick()) {
            Mc264EntityCarrier.removeRemote(id);
            reset();
        }
    }

    /** {@code head} hook on {@code GameRenderer.extract(DeltaTracker, boolean)V}. */
    public static void onBeforeExtract(DeltaTracker deltaTracker, boolean renderLevel) {
        if (!renderLevel || deltaTracker == null || (!Mc264EntityCarrier.hasAny() && activeSpec == null)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || player.isRemoved() || !player.isAlive() || player.isPassenger()) {
            if (player != null) {
                Mc264EntityCarrier.removeRemote(player.getId());
            }
            reset();
            return;
        }
        int id = player.getId();
        int dim = Mc264WorldIdentity.dimensionId(level);
        long gameTime = Math.max(0L, level.getGameTime());
        CarrierSpec spec = Mc264EntityCarrier.clientSpecFor(id);
        if (spec == null) {
            maybeSnapNaturalFinish(player, level, dim, gameTime);
            reset();
            return;
        }
        if (spec.dim() != dim) {
            Mc264EntityCarrier.removeRemote(id);
            reset();
            return;
        }
        if (spec != activeSpec || id != activeEntityId) {
            activeSpec = spec;
            activeEntityId = id;
            activeClearSeq = Mc264EntityCarrier.clearSeq();
            appliedT = 0.0;
        }
        if (spec.isRelative() || gameTime < spec.startTick()) {
            return;
        }
        float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);
        double t = Mc264EntityCarrier.progress(spec.startTick(), spec.durationTicks(), gameTime, partialTick);
        double ix = Mc264EntityCarrier.lerp(spec.startX(), spec.endX(), t);
        double iy = Mc264EntityCarrier.lerp(spec.startY(), spec.endY(), t);
        double iz = Mc264EntityCarrier.lerp(spec.startZ(), spec.endZ(), t);
        if (!Mc264EntityCarrier.isValidCoord(ix, iy, iz)
            || !level.getWorldBorder().isWithinBounds(ix, iz)) {
            Mc264EntityCarrier.removeRemote(id);
            reset();
            return;
        }
        applyLocked(player, ix, iy, iz);
        if (gameTime >= spec.endTick()) {
            Mc264EntityCarrier.removeRemote(id);
            reset();
        }
    }

    private static void maybeSnapNaturalFinish(LocalPlayer player, Level level, int dim, long gameTime) {
        CarrierSpec prev = activeSpec;
        if (prev == null || prev.isRelative() || activeEntityId != player.getId() || prev.dim() != dim) {
            return;
        }
        if (Mc264EntityCarrier.clearSeq() != activeClearSeq) {
            return;
        }
        long endTick = prev.endTick();
        if (gameTime <= Long.MAX_VALUE - NATURAL_FINISH_GRACE_TICKS
            && gameTime + NATURAL_FINISH_GRACE_TICKS < endTick) {
            return;
        }
        if (Mc264EntityCarrier.isValidCoord(prev.endX(), prev.endY(), prev.endZ())
            && level.getWorldBorder().isWithinBounds(prev.endX(), prev.endZ())) {
            applyLocked(player, prev.endX(), prev.endY(), prev.endZ());
        }
    }

    private static void applyLocked(LocalPlayer player, double x, double y, double z) {
        float yRotO = player.yRotO;
        float xRotO = player.xRotO;
        player.setPos(x, y, z);
        player.setOldPosAndRot(player.position(), yRotO, xRotO);
        player.setDeltaMovement(Vec3.ZERO);
        if (!player.onGround()) {
            player.setOnGround(true);
        }
        player.resetFallDistance();
    }
}
