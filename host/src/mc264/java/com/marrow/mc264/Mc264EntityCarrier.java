package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.phys.Vec3;

/**
 * Server-authoritative linear moving-platform rider carrier ({@code WorldWrite.entity_set_carrier},
 * {@link HostCallCodec#HC_ENTITY_SET_CARRIER}) synced to remote {@link ServerPlayer} clients over
 * {@code marrow:block_sync} ({@link HostCallCodec#MBS1_CARRIER_SET}).
 *
 * <p>Common/server-safe: holds zero references to {@code net.minecraft.client.*} and uses zero
 * reflection. Gravity is suppressed via a {@code headVeto} hook on {@code Entity.getGravity()} so
 * {@code DATA_NO_GRAVITY} and saved {@code NoGravity} NBT are never mutated.
 */
public final class Mc264EntityCarrier {
    private static final int MBS1_HEADER_BYTES = 8;
    private static final double MIN_DRIFT_TOLERANCE = 8.0;
    private static final double DRIFT_TOLERANCE_TICKS = 20.0;
    private static final long CORRECT_COOLDOWN_TICKS = 20L;
    private static final double FINISH_RESYNC_DIST_SQ = 16.0;

    /** Immutable linear carrier trajectory shared lock-free with the integrated client thread. */
    public record CarrierSpec(
        int ownerSlot,
        int entityId,
        int dim,
        int flags,
        double startX,
        double startY,
        double startZ,
        double endX,
        double endY,
        double endZ,
        long startTick,
        int durationTicks
    ) {
        /** Exclusive end tick ({@code startTick + durationTicks}) in {@code Level.getGameTime()}. */
        public long endTick() {
            return startTick + Integer.toUnsignedLong(durationTicks);
        }

        /** Returns {@code true} when {@link HostCallCodec#CARRIER_FLAG_RELATIVE} is set. */
        public boolean isRelative() {
            return (flags & HostCallCodec.CARRIER_FLAG_RELATIVE) != 0;
        }

        /** Maximum per-axis displacement in blocks per tick. */
        public double maxAxisStepPerTick() {
            if (durationTicks <= 0) return 0.0;
            double d = durationTicks;
            double ax = Math.abs(endX - startX);
            double ay = Math.abs(endY - startY);
            double az = Math.abs(endZ - startZ);
            return Math.max(ax, Math.max(ay, az)) / d;
        }
    }

    private static final class ServerEntry {
        final CarrierSpec spec;
        final UUID playerUuid;
        double appliedT;
        boolean hasClientReport;
        double lastClientDistSq;
        long lastCorrectTick = Long.MIN_VALUE / 2L;

        ServerEntry(CarrierSpec spec, UUID playerUuid) {
            this.spec = spec;
            this.playerUuid = playerUuid;
        }
    }

    private static final Object MUT_LOCK = new Object();
    private static final ConcurrentHashMap<Integer, ServerEntry> SERVER_CARRIERS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, CarrierSpec> REMOTE_CARRIERS = new ConcurrentHashMap<>();
    private static final AtomicLong CLEAR_SEQ = new AtomicLong();
    private static volatile int serverCount;
    private static volatile int remoteCount;

    private Mc264EntityCarrier() {}

    /** Returns {@code true} when any server or remote-client carrier is active. */
    public static boolean hasAny() {
        return serverCount != 0 || remoteCount != 0;
    }

    /** Monotonic counter incremented on explicit clears, slot clears, and aborts (not natural expiry). */
    public static long clearSeq() {
        return CLEAR_SEQ.get();
    }

    static int serverCount() {
        return serverCount;
    }

    static int remoteCount() {
        return remoteCount;
    }

    /** Returns the active carrier spec for a client-side entity (remote mirror, else integrated server). */
    public static CarrierSpec clientSpecFor(int entityId) {
        if (remoteCount != 0) {
            CarrierSpec remote = REMOTE_CARRIERS.get(entityId);
            if (remote != null) return remote;
        }
        if (serverCount != 0) {
            ServerEntry se = SERVER_CARRIERS.get(entityId);
            return se != null ? se.spec : null;
        }
        return null;
    }

    static CarrierSpec serverSpecFor(int entityId) {
        if (serverCount == 0) return null;
        ServerEntry se = SERVER_CARRIERS.get(entityId);
        return se != null ? se.spec : null;
    }

    /** Returns {@code true} when {@code (x, y, z)} is finite and within Minecraft's world bounds. */
    public static boolean isValidCoord(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
            && Math.abs(x) <= HostCallCodec.CARRIER_MAX_XZ
            && Math.abs(z) <= HostCallCodec.CARRIER_MAX_XZ
            && Math.abs(y) <= HostCallCodec.CARRIER_MAX_Y;
    }

    /** Validates {@code entity_set_carrier} arguments against finite, flag, TTL, and per-tick step bounds. */
    public static boolean isValidArgs(
        long entityBits,
        double sx, double sy, double sz,
        double ex, double ey, double ez,
        long startTick,
        int durationTicks,
        int flags
    ) {
        if (entityBits == 0L) return false;
        if ((flags & ~HostCallCodec.CARRIER_FLAGS_MASK) != 0) return false;
        if (!isValidCoord(sx, sy, sz) || !isValidCoord(ex, ey, ez)) return false;
        if (startTick < 0L) return false;
        if (durationTicks == 0) return true;
        if (durationTicks < 0 || durationTicks > HostCallCodec.CARRIER_MAX_DURATION_TICKS) return false;
        if (startTick > Long.MAX_VALUE - durationTicks) return false;
        double maxSpan = HostCallCodec.CARRIER_MAX_STEP_PER_TICK * (double) durationTicks;
        return Math.abs(ex - sx) <= maxSpan
            && Math.abs(ey - sy) <= maxSpan
            && Math.abs(ez - sz) <= maxSpan;
    }

    /** Computes clamped linear progress in {@code [0.0, 1.0]} at {@code gameTime + partialTick}. */
    public static double progress(long startTick, int durationTicks, long gameTime, double partialTick) {
        if (durationTicks <= 0) return 1.0;
        if (gameTime < startTick) return 0.0;
        long elapsed = gameTime - startTick;
        if (elapsed >= durationTicks) return 1.0;
        double pt = Double.isFinite(partialTick) ? Math.clamp(partialTick, 0.0, 1.0) : 0.0;
        return Math.clamp(((double) elapsed + pt) / (double) durationTicks, 0.0, 1.0);
    }

    /** Linearly interpolates between {@code a} and {@code b}, returning exact endpoints at 0 and 1. */
    public static double lerp(double a, double b, double t) {
        if (t <= 0.0) return a;
        if (t >= 1.0) return b;
        return a + (b - a) * t;
    }

    /**
     * {@code headVeto} hook on {@code Entity.getGravity()D}. Returns {@code true} (forcing gravity
     * {@code 0.0}) while {@code entity} has an active carrier in its current dimension.
     */
    public static boolean isCarried(Entity entity) {
        if ((serverCount == 0 && remoteCount == 0) || entity == null) return false;
        Level lvl = entity.level();
        if (lvl == null) return false;
        CarrierSpec spec = lvl.isClientSide() ? clientSpecFor(entity.getId()) : serverSpecFor(entity.getId());
        if (spec == null) return false;
        if (entity.isRemoved() || !entity.isAlive() || entity.isPassenger()) return false;
        if (Mc264WorldIdentity.dimensionId(lvl) != spec.dim()) return false;
        long gt = Math.max(0L, lvl.getGameTime());
        return gt >= spec.startTick() && gt < spec.endTick();
    }

    /**
     * {@code headVeto} hook on {@code ServerGamePacketListenerImpl.noBlocksAround(Entity)Z}.
     * Returns {@code true} (forcing {@code noBlocksAround} to return {@code false}) so carried
     * players are not flagged as floating while riding a moving platform.
     */
    public static boolean isCarriedServer(Entity entity) {
        if (serverCount == 0 || entity == null) return false;
        Level lvl = entity.level();
        if (lvl == null || lvl.isClientSide()) return false;
        CarrierSpec spec = serverSpecFor(entity.getId());
        if (spec == null) return false;
        if (entity.isRemoved() || !entity.isAlive() || entity.isPassenger()) return false;
        if (Mc264WorldIdentity.dimensionId(lvl) != spec.dim()) return false;
        long gt = Math.max(0L, lvl.getGameTime());
        return gt >= spec.startTick() && gt <= spec.endTick();
    }

    /**
     * {@code headVeto} hook on {@code ServerGamePacketListenerImpl.handlePlayerPositionChange}.
     * For locked carriers ({@code flags == 0}), accepts only the client's look rotation and keeps
     * the player's position strictly server-authoritative without spurious {@code moved wrongly},
     * {@code moved too quickly}, or anti-fly kicks. Relative carriers return {@code false} so
     * vanilla validates the player's walking movement.
     */
    public static boolean onPlayerPositionChange(
        ServerGamePacketListenerImpl listener,
        double x, double y, double z,
        float yRot, float xRot
    ) {
        if (serverCount == 0 || listener == null) return false;
        ServerPlayer sp = listener.player;
        if (sp == null || sp.isRemoved() || !sp.isAlive() || sp.isPassenger() || sp.isSleeping()) {
            return false;
        }
        ServerEntry entry = SERVER_CARRIERS.get(sp.getId());
        if (entry == null) return false;
        CarrierSpec spec = entry.spec;
        if (spec.isRelative()) return false;
        ServerLevel level = sp.level();
        if (level == null || Mc264WorldIdentity.dimensionId(level) != spec.dim()) return false;
        long now = Math.max(0L, level.getGameTime());
        if (now < spec.startTick() || now > spec.endTick()) return false;

        float yaw = Mth.wrapDegrees(yRot);
        float pitch = Mth.wrapDegrees(xRot);
        sp.absSnapTo(sp.getX(), sp.getY(), sp.getZ(), yaw, pitch);
        level.getChunkSource().move(sp);
        sp.setOnGround(true);
        sp.resetFallDistance();
        listener.resetPosition();
        listener.resetFlyingTicks();

        double dx = x - sp.getX();
        double dy = y - sp.getY();
        double dz = z - sp.getZ();
        double distSq = dx * dx + dy * dy + dz * dz;
        entry.hasClientReport = true;
        entry.lastClientDistSq = distSq;
        double tol = Math.max(MIN_DRIFT_TOLERANCE, spec.maxAxisStepPerTick() * DRIFT_TOLERANCE_TICKS);
        if (distSq > tol * tol && now - entry.lastCorrectTick >= CORRECT_COOLDOWN_TICKS) {
            entry.lastCorrectTick = now;
            listener.teleport(
                new PositionMoveRotation(sp.position(), Vec3.ZERO, 0.0f, 0.0f),
                Relative.ROTATION);
        }
        return true;
    }

    /** Handles {@link HostCallCodec#HC_ENTITY_SET_CARRIER} (80 B request -> 1 B bool). */
    static int hcEntitySetCarrier(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != HostCallCodec.CARRIER_HOST_REQ_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return replyBool(out, false);

        int slot = HostCallCodec.getLe32(in, 0);
        long entityBits = HostCallCodec.getLe64(in, 4);
        int dim = HostCallCodec.getLe32(in, 12);
        int flags = HostCallCodec.getLe32(in, 16);
        double sx = Double.longBitsToDouble(HostCallCodec.getLe64(in, 20));
        double sy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 28));
        double sz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 36));
        double ex = Double.longBitsToDouble(HostCallCodec.getLe64(in, 44));
        double ey = Double.longBitsToDouble(HostCallCodec.getLe64(in, 52));
        double ez = Double.longBitsToDouble(HostCallCodec.getLe64(in, 60));
        long startTick = HostCallCodec.getLe64(in, 68);
        int durationTicks = HostCallCodec.getLe32(in, 76);

        if (slot < 0 || !isValidArgs(entityBits, sx, sy, sz, ex, ey, ez, startTick, durationTicks, flags)) {
            return replyBool(out, false);
        }

        Entity entity = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (durationTicks == 0) {
            int mcId = entity != null ? entity.getId() : (int) entityBits;
            ServerEntry prev = removeServer(mcId, true);
            if (prev != null) {
                ServerPlayer sp = entity instanceof ServerPlayer p ? p : findPlayer(srv, prev);
                if (sp != null) {
                    sendClearToRemote(ad, srv, sp, prev.spec.ownerSlot(), mcId, prev.spec.dim());
                }
            }
            return replyBool(out, true);
        }

        if (entity == null || entity.isRemoved() || !entity.isAlive() || entity.isPassenger()) {
            return replyBool(out, false);
        }
        ServerLevel level = ad.levelForDim(dim);
        if (level == null || entity.level() != level) {
            return replyBool(out, false);
        }
        WorldBorder wb = level.getWorldBorder();
        if (!wb.isWithinBounds(sx, sz) || !wb.isWithinBounds(ex, ez)) {
            return replyBool(out, false);
        }

        long now = Math.max(0L, level.getGameTime());
        long effStart = startTick == 0L ? now : startTick;
        if (effStart - now > HostCallCodec.CARRIER_MAX_START_DELAY_TICKS) {
            return replyBool(out, false);
        }
        if (effStart > Long.MAX_VALUE - durationTicks) {
            return replyBool(out, false);
        }
        long endTick = effStart + durationTicks;
        if (now >= endTick) {
            return replyBool(out, false);
        }

        double effSx = sx;
        double effSy = sy;
        double effSz = sz;
        int effDur = durationTicks;
        boolean relative = (flags & HostCallCodec.CARRIER_FLAG_RELATIVE) != 0;
        if (relative && now > effStart) {
            double t0 = progress(effStart, effDur, now, 0.0);
            effSx = lerp(sx, ex, t0);
            effSy = lerp(sy, ey, t0);
            effSz = lerp(sz, ez, t0);
            effDur = (int) (endTick - now);
            effStart = now;
            if (effDur <= 0 || !isValidCoord(effSx, effSy, effSz)) {
                return replyBool(out, false);
            }
            // Guard against 1-ULP rounding exceeding maxSpan when a remote client validates decodeMbs1.
            double maxRem = HostCallCodec.CARRIER_MAX_STEP_PER_TICK * (double) effDur;
            if (Math.abs(ex - effSx) > maxRem) effSx = ex - Math.copySign(maxRem, ex - effSx);
            if (Math.abs(ey - effSy) > maxRem) effSy = ey - Math.copySign(maxRem, ey - effSy);
            if (Math.abs(ez - effSz) > maxRem) effSz = ez - Math.copySign(maxRem, ez - effSz);
        }
        if (relative && !wb.isWithinBounds(entity.getX(), entity.getZ())) {
            return replyBool(out, false);
        }

        int mcId = entity.getId();
        CarrierSpec spec = new CarrierSpec(
            slot, mcId, dim, flags, effSx, effSy, effSz, ex, ey, ez, effStart, effDur);
        UUID playerUuid = entity instanceof ServerPlayer sp ? sp.getUUID() : null;
        if (!putServer(mcId, new ServerEntry(spec, playerUuid))) {
            return replyBool(out, false);
        }
        if (entity instanceof ServerPlayer sp) {
            sendToRemote(ad, srv, sp, encodeMbs1(spec));
        }
        return replyBool(out, true);
    }

    /** Advances all active server-side carriers once per server tick and clears finished/invalid ones. */
    static void onServerTick(Mc264Adapter ad, MinecraftServer srv) {
        if (serverCount == 0 || ad == null || srv == null) return;
        for (Map.Entry<Integer, ServerEntry> me : SERVER_CARRIERS.entrySet()) {
            int mcId = me.getKey();
            ServerEntry entry = me.getValue();
            CarrierSpec spec = entry.spec;
            ServerLevel level = ad.levelForDim(spec.dim());
            if (level == null) {
                abortServerEntry(ad, srv, mcId, entry, null);
                continue;
            }
            Entity entity = level.getEntity(mcId);
            if (entity == null || entity.isRemoved() || !entity.isAlive()
                || entity.isPassenger() || entity.level() != level) {
                abortServerEntry(ad, srv, mcId, entry, entity instanceof ServerPlayer sp ? sp : null);
                continue;
            }
            long now = Math.max(0L, level.getGameTime());
            if (now < spec.startTick()) {
                continue;
            }
            double t = progress(spec.startTick(), spec.durationTicks(), now, 0.0);
            boolean finished = now >= spec.endTick();
            WorldBorder wb = level.getWorldBorder();
            if (spec.isRelative()) {
                double dt = t - entry.appliedT;
                if (dt > 0.0) {
                    double dx = (spec.endX() - spec.startX()) * dt;
                    double dy = (spec.endY() - spec.startY()) * dt;
                    double dz = (spec.endZ() - spec.startZ()) * dt;
                    double nx = entity.getX() + dx;
                    double ny = entity.getY() + dy;
                    double nz = entity.getZ() + dz;
                    if (!isValidCoord(nx, ny, nz) || !wb.isWithinBounds(nx, nz)) {
                        abortServerEntry(ad, srv, mcId, entry, entity instanceof ServerPlayer sp ? sp : null);
                        continue;
                    }
                    entity.move(MoverType.SHULKER_BOX, new Vec3(dx, dy, dz));
                    entry.appliedT = t;
                }
                Vec3 dm = entity.getDeltaMovement();
                if (dm.y != 0.0) {
                    entity.setDeltaMovement(dm.x, 0.0, dm.z);
                }
            } else {
                double tx = lerp(spec.startX(), spec.endX(), t);
                double ty = lerp(spec.startY(), spec.endY(), t);
                double tz = lerp(spec.startZ(), spec.endZ(), t);
                if (!isValidCoord(tx, ty, tz) || !wb.isWithinBounds(tx, tz)) {
                    abortServerEntry(ad, srv, mcId, entry, entity instanceof ServerPlayer sp ? sp : null);
                    continue;
                }
                entity.setPos(tx, ty, tz);
                entity.setDeltaMovement(Vec3.ZERO);
                entry.appliedT = t;
            }
            entity.setOnGround(true);
            entity.resetFallDistance();
            if (entity instanceof ServerPlayer sp) {
                level.getChunkSource().move(sp);
                sp.applyPostImpulseGraceTime(2);
                if (sp.connection != null) {
                    sp.connection.resetPosition();
                    sp.connection.resetFlyingTicks();
                    if (finished && !spec.isRelative()
                        && entry.hasClientReport && entry.lastClientDistSq > FINISH_RESYNC_DIST_SQ) {
                        sp.connection.teleport(
                            new PositionMoveRotation(
                                new Vec3(spec.endX(), spec.endY(), spec.endZ()), Vec3.ZERO, 0.0f, 0.0f),
                            Relative.ROTATION);
                    }
                }
            } else {
                entity.needsSync = true;
            }
            List<Entity> passengers = entity.getPassengers();
            for (int i = 0; i < passengers.size(); i++) {
                entity.positionRider(passengers.get(i));
            }
            if (finished) {
                removeServerExact(mcId, entry, false);
            }
        }
    }

    /** Clears any active server carrier when a player disconnects. */
    static void onPlayerLeave(ServerPlayer player) {
        if (player == null || serverCount == 0) return;
        removeServer(player.getId(), true);
    }

    /** Clears any active server carrier across player death respawn or End return. */
    static void onPlayerRespawn(Mc264Adapter ad, ServerPlayer newPlayer, ServerPlayer oldPlayer) {
        if (serverCount == 0) return;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (oldPlayer != null) {
            ServerEntry prev = removeServer(oldPlayer.getId(), true);
            if (prev != null && newPlayer != null && srv != null) {
                sendClearToRemote(ad, srv, newPlayer, prev.spec.ownerSlot(), oldPlayer.getId(), prev.spec.dim());
            }
        }
        if (newPlayer != null && (oldPlayer == null || newPlayer.getId() != oldPlayer.getId())) {
            ServerEntry prev = removeServer(newPlayer.getId(), true);
            if (prev != null && srv != null) {
                sendClearToRemote(ad, srv, newPlayer, prev.spec.ownerSlot(), newPlayer.getId(), prev.spec.dim());
            }
        }
    }

    /** Thread-safely removes all server carriers owned by {@code slot}. Returns {@code true} if any were removed. */
    static boolean clearSlot(int slot) {
        if (slot < 0 || serverCount == 0) return false;
        synchronized (MUT_LOCK) {
            boolean removed = SERVER_CARRIERS.entrySet().removeIf(e -> e.getValue().spec.ownerSlot() == slot);
            if (removed) {
                serverCount = SERVER_CARRIERS.size();
                CLEAR_SEQ.incrementAndGet();
            }
            return removed;
        }
    }

    /** Removes all remote-client mirrored carriers owned by {@code slot}. */
    static void clearRemoteBySlot(int slot) {
        if (slot < 0 || remoteCount == 0) return;
        synchronized (MUT_LOCK) {
            if (REMOTE_CARRIERS.entrySet().removeIf(e -> e.getValue().ownerSlot() == slot)) {
                remoteCount = REMOTE_CARRIERS.size();
                CLEAR_SEQ.incrementAndGet();
            }
        }
    }

    /** Removes remote-client mirrored carriers belonging to any dimension other than {@code dim}. */
    static void clearRemoteExceptDim(int dim) {
        if (remoteCount == 0) return;
        synchronized (MUT_LOCK) {
            if (REMOTE_CARRIERS.entrySet().removeIf(e -> e.getValue().dim() != dim)) {
                remoteCount = REMOTE_CARRIERS.size();
                CLEAR_SEQ.incrementAndGet();
            }
        }
    }

    /** Removes a single remote-client mirrored carrier without touching integrated-server state. */
    public static void removeRemote(int entityId) {
        if (remoteCount == 0) return;
        synchronized (MUT_LOCK) {
            if (REMOTE_CARRIERS.remove(entityId) != null) {
                remoteCount = REMOTE_CARRIERS.size();
            }
        }
    }

    /** Clears all server and remote-client carriers (server stop / test reset). */
    public static void reset() {
        synchronized (MUT_LOCK) {
            boolean any = !SERVER_CARRIERS.isEmpty() || !REMOTE_CARRIERS.isEmpty();
            SERVER_CARRIERS.clear();
            REMOTE_CARRIERS.clear();
            serverCount = 0;
            remoteCount = 0;
            if (any) {
                CLEAR_SEQ.incrementAndGet();
            }
        }
    }

    /** Clears only remote-client mirrored carriers (disconnect / {@code MBS1_RESET_ALL}). */
    public static void resetRemoteClient() {
        synchronized (MUT_LOCK) {
            if (!REMOTE_CARRIERS.isEmpty()) {
                REMOTE_CARRIERS.clear();
                remoteCount = 0;
                CLEAR_SEQ.incrementAndGet();
            }
        }
    }

    /** Package-private helper for unit tests validating slot cleanup and capacity bounds. */
    static boolean putServerForTest(CarrierSpec spec) {
        if (spec == null || spec.ownerSlot() < 0 || spec.durationTicks() <= 0) return false;
        if (!isValidArgs(Integer.toUnsignedLong(spec.entityId()),
            spec.startX(), spec.startY(), spec.startZ(),
            spec.endX(), spec.endY(), spec.endZ(),
            spec.startTick(), spec.durationTicks(), spec.flags())) {
            return false;
        }
        return putServer(spec.entityId(), new ServerEntry(spec, null));
    }

    /** Encodes an 84-byte {@link HostCallCodec#MBS1_CARRIER_SET} S2C frame (set or clear when duration is 0). */
    static byte[] encodeMbs1(CarrierSpec spec) {
        byte[] b = new byte[HostCallCodec.MBS1_CARRIER_FRAME_BYTES];
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        b[4] = (byte) (HostCallCodec.MBS1_VERSION & 0xFF);
        b[5] = (byte) ((HostCallCodec.MBS1_VERSION >>> 8) & 0xFF);
        b[6] = (byte) (HostCallCodec.MBS1_CARRIER_SET & 0xFF);
        b[7] = (byte) ((HostCallCodec.MBS1_CARRIER_SET >>> 8) & 0xFF);
        HostCallCodec.putLe32(b, MBS1_HEADER_BYTES, spec.ownerSlot());
        HostCallCodec.putLe32(b, 12, spec.entityId());
        HostCallCodec.putLe32(b, 16, spec.dim());
        HostCallCodec.putLe32(b, 20, spec.flags());
        HostCallCodec.putLe64(b, 24, Double.doubleToRawLongBits(spec.startX()));
        HostCallCodec.putLe64(b, 32, Double.doubleToRawLongBits(spec.startY()));
        HostCallCodec.putLe64(b, 40, Double.doubleToRawLongBits(spec.startZ()));
        HostCallCodec.putLe64(b, 48, Double.doubleToRawLongBits(spec.endX()));
        HostCallCodec.putLe64(b, 56, Double.doubleToRawLongBits(spec.endY()));
        HostCallCodec.putLe64(b, 64, Double.doubleToRawLongBits(spec.endZ()));
        HostCallCodec.putLe64(b, 72, spec.startTick());
        HostCallCodec.putLe32(b, 80, spec.durationTicks());
        return b;
    }

    /** Decodes and validates an 84-byte {@link HostCallCodec#MBS1_CARRIER_SET} S2C frame, or returns {@code null}. */
    static CarrierSpec decodeMbs1(byte[] data) {
        if (data == null || data.length != HostCallCodec.MBS1_CARRIER_FRAME_BYTES) return null;
        if (HostCallCodec.getLe32(data, 0) != HostCallCodec.MBS1_MAGIC
            || HostCallCodec.getLe16(data, 4) != HostCallCodec.MBS1_VERSION
            || HostCallCodec.getLe16(data, 6) != HostCallCodec.MBS1_CARRIER_SET) {
            return null;
        }
        int slot = HostCallCodec.getLe32(data, 8);
        int entityId = HostCallCodec.getLe32(data, 12);
        int dim = HostCallCodec.getLe32(data, 16);
        int flags = HostCallCodec.getLe32(data, 20);
        double sx = Double.longBitsToDouble(HostCallCodec.getLe64(data, 24));
        double sy = Double.longBitsToDouble(HostCallCodec.getLe64(data, 32));
        double sz = Double.longBitsToDouble(HostCallCodec.getLe64(data, 40));
        double ex = Double.longBitsToDouble(HostCallCodec.getLe64(data, 48));
        double ey = Double.longBitsToDouble(HostCallCodec.getLe64(data, 56));
        double ez = Double.longBitsToDouble(HostCallCodec.getLe64(data, 64));
        long startTick = HostCallCodec.getLe64(data, 72);
        int durationTicks = HostCallCodec.getLe32(data, 80);
        if (slot < 0 || !isValidArgs(Integer.toUnsignedLong(entityId), sx, sy, sz, ex, ey, ez,
            startTick, durationTicks, flags)) {
            return null;
        }
        return new CarrierSpec(slot, entityId, dim, flags, sx, sy, sz, ex, ey, ez, startTick, durationTicks);
    }

    /** Applies an inbound {@link HostCallCodec#MBS1_CARRIER_SET} frame on a remote client. */
    static boolean applyRemotePayload(byte[] data) {
        CarrierSpec spec = decodeMbs1(data);
        if (spec == null) return false;
        synchronized (MUT_LOCK) {
            if (spec.durationTicks() == 0) {
                if (REMOTE_CARRIERS.remove(spec.entityId()) != null) {
                    remoteCount = REMOTE_CARRIERS.size();
                    CLEAR_SEQ.incrementAndGet();
                }
                return true;
            }
            if (!REMOTE_CARRIERS.containsKey(spec.entityId())
                && REMOTE_CARRIERS.size() >= HostCallCodec.CARRIER_MAX_ACTIVE) {
                return false;
            }
            REMOTE_CARRIERS.put(spec.entityId(), spec);
            remoteCount = REMOTE_CARRIERS.size();
            return true;
        }
    }

    private static boolean putServer(int mcId, ServerEntry entry) {
        synchronized (MUT_LOCK) {
            if (!SERVER_CARRIERS.containsKey(mcId)
                && SERVER_CARRIERS.size() >= HostCallCodec.CARRIER_MAX_ACTIVE) {
                return false;
            }
            SERVER_CARRIERS.put(mcId, entry);
            serverCount = SERVER_CARRIERS.size();
            return true;
        }
    }

    private static ServerEntry removeServer(int mcId, boolean explicit) {
        synchronized (MUT_LOCK) {
            ServerEntry prev = SERVER_CARRIERS.remove(mcId);
            if (prev != null) {
                serverCount = SERVER_CARRIERS.size();
                if (explicit) {
                    CLEAR_SEQ.incrementAndGet();
                }
            }
            return prev;
        }
    }

    private static boolean removeServerExact(int mcId, ServerEntry expected, boolean explicit) {
        synchronized (MUT_LOCK) {
            if (SERVER_CARRIERS.remove(mcId, expected)) {
                serverCount = SERVER_CARRIERS.size();
                if (explicit) {
                    CLEAR_SEQ.incrementAndGet();
                }
                return true;
            }
            return false;
        }
    }

    private static void abortServerEntry(
        Mc264Adapter ad,
        MinecraftServer srv,
        int mcId,
        ServerEntry entry,
        ServerPlayer knownPlayer
    ) {
        if (!removeServerExact(mcId, entry, true)) return;
        ServerPlayer sp = knownPlayer != null ? knownPlayer : findPlayer(srv, entry);
        if (sp != null) {
            sendClearToRemote(ad, srv, sp, entry.spec.ownerSlot(), mcId, entry.spec.dim());
        }
    }

    private static ServerPlayer findPlayer(MinecraftServer srv, ServerEntry entry) {
        if (srv == null || entry == null || entry.playerUuid == null || srv.getPlayerList() == null) {
            return null;
        }
        List<ServerPlayer> players = srv.getPlayerList().getPlayers();
        for (int i = 0; i < players.size(); i++) {
            ServerPlayer sp = players.get(i);
            if (sp != null && entry.playerUuid.equals(sp.getUUID())) {
                return sp;
            }
        }
        return null;
    }

    private static void sendClearToRemote(
        Mc264Adapter ad, MinecraftServer srv, ServerPlayer sp, int slot, int mcId, int dim
    ) {
        CarrierSpec clear = new CarrierSpec(slot, mcId, dim, 0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0L, 0);
        sendToRemote(ad, srv, sp, encodeMbs1(clear));
    }

    private static void sendToRemote(Mc264Adapter ad, MinecraftServer srv, ServerPlayer sp, byte[] frame) {
        if (ad == null || srv == null || sp == null || sp.connection == null || frame == null) return;
        if (!ad.runtime().isDedicatedServer() && srv.isSingleplayerOwner(sp.nameAndId())) {
            return;
        }
        Mc264CollisionPolicy.sendOne(sp, frame);
    }

    private static int replyBool(byte[] out, boolean ok) {
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }
}
