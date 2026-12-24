package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Does the acts of the SDK's {@code WorldWrite.act} ({@link HostAbi#CMD_ACT}) for any player of this
 * server. Server thread only.
 *
 * <p>A mod says what it wants; this keeps it within limits, leaves alone what the player may not
 * touch, and tells how it went. Digs are spread over ticks by {@link Digging}.
 */
final class WorldActs {
    private static final int HIT = 0;
    private static final int FRONT = 1;
    private static final int DONE = 2;
    private static final int TAKEN = 3;
    private static final int BLINKED = 4;
    private static final int GUARDED = 5;
    private static final int REFUSED = 6;

    /** The SDK's {@code Refusal}. */
    private enum No { NONE, DEAD, TOO_FAR, PROTECTED, BUSY, NOT_ALONE, MISSING, NO_ROOM }

    /** Time that all digs together may take in one tick. */
    private static final long DIG_NANOS = 9_000_000L;
    private static final int MOST_DIGS = 12;
    private static final int MOST_STRIKES = 64;
    private static final int MOST_ACTS_PER_TICK = 256;
    private static final double REACH = 256.0;
    private static final int WARN_TICKS = 1200;

    /** One act with its numbers, as the SDK encodes it after the player's ID. */
    record Act(int kind, int id, Vec3 at, Vec3 to, float[] num, int[] ints) {
        static Act read(ByteBuffer in) {
            int kind = in.getInt();
            int id = in.getInt();
            Vec3 at = new Vec3(in.getDouble(), in.getDouble(), in.getDouble());
            Vec3 to = new Vec3(in.getFloat(), in.getFloat(), in.getFloat());
            float[] num = new float[8];
            for (int i = 0; i < num.length; i++) {
                num[i] = in.getFloat();
            }
            return new Act(kind, id, at, to, num, new int[] {in.getInt(), in.getInt(), in.getInt(), in.getInt()});
        }
    }

    private record Waiting(int player, Act act) {}

    /** What acts have left on a player. */
    private static final class Caster {
        int number;
        float guard;
        int guardTicks;
        /** The hit that the guard took last, while its damage cooldown runs. */
        float kept;
        int softTicks;
        int softGround;
    }

    private final HostCoreRuntime runtime;
    private final SenseFeed feed = new SenseFeed();
    private final Map<UUID, Caster> casters = new HashMap<>();
    private final List<Striking> strikes = new ArrayList<>();
    private final Deque<Digging> digs = new ArrayDeque<>();
    private final Deque<Waiting> waiting = new ArrayDeque<>();
    private final int[] warnedAt = new int[No.values().length];
    /** A strike can make mods act again, by their damage hook: that waits until this is false. */
    private boolean working;
    private int actsThisTick;
    private int ticks;
    private float restoreRate;
    private int slowNumber;

    WorldActs(HostCoreRuntime runtime) {
        this.runtime = runtime;
        java.util.Arrays.fill(warnedAt, -WARN_TICKS);
    }

    /** Takes one {@link HostAbi#CMD_ACT} and begins it at once. */
    boolean accept(MinecraftServer server, byte[] payload, int offset, int length) {
        if (length != HostAbi.CMD_ACT_BYTES) {
            return false;
        }
        ByteBuffer in = ByteBuffer.wrap(payload, offset, length).order(ByteOrder.LITTLE_ENDIAN);
        int player = in.getInt();
        Act act = Act.read(in);
        if (working) {
            if (waiting.size() < MOST_ACTS_PER_TICK) {
                waiting.add(new Waiting(player, act));
            } else {
                warn(No.BUSY, "more than " + MOST_ACTS_PER_TICK + " acts were asked for during another act");
            }
        } else {
            work(server, player, act);
        }
        return true;
    }

    private void work(MinecraftServer server, int id, Act act) {
        ServerPlayer player = null;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.getId() == id) {
                player = p;
                break;
            }
        }
        if (player == null) {
            warn(No.NONE, "no player has the entity ID " + id);
            return;
        }
        working = true;
        try {
            No no = ++actsThisTick > MOST_ACTS_PER_TICK ? No.BUSY : begin(act, player, server);
            if (no != No.NONE) {
                refuse(act, player, no);
            }
        } finally {
            working = false;
        }
    }

    private void refuse(Act a, ServerPlayer player, No no) {
        if (a.id == 0) {
            warn(no, "act kind " + a.kind + " of " + player.getScoreboardName() + " was refused: " + no);
        } else {
            tell(player, a.id, REFUSED, no, 0, 0, 0.0f, a.at);
        }
    }

    private void warn(No no, String what) {
        if (ticks - warnedAt[no.ordinal()] >= WARN_TICKS) {
            warnedAt[no.ordinal()] = ticks;
            runtime.diagnostics().warn("ACT_REFUSED", "WorldWrite.act: " + what);
        }
    }

    private Caster caster(ServerPlayer player) {
        return casters.computeIfAbsent(player.getUUID(), u -> {
            feed.news(Mc264Adapter.liveEntityId(player.getId()), 0, 0, SenseFeed.KIND_RESET, 0, 0, 0, 0.0f, Vec3.ZERO, 0.0f);
            return new Caster();
        });
    }

    private void tell(ServerPlayer player, int id, int kind, No no, int hits, int kills, float amount, Vec3 at) {
        if (id == 0 && kind != GUARDED) {
            return;
        }
        Caster c = caster(player);
        feed.news(Mc264Adapter.liveEntityId(player.getId()), ++c.number, id, kind, no.ordinal(), hits, kills, amount, at, c.guard);
    }

    /** Goes on with what runs, and tells the runtime. Call it once each tick, before mods run. */
    void tick(MinecraftServer server) {
        ticks++;
        actsThisTick = 0;
        for (int i = waiting.size(); i > 0; i--) {
            Waiting w = waiting.poll();
            work(server, w.player, w.act);
        }
        if (!strikes.isEmpty() || !digs.isEmpty()) {
            working = true;
            try {
                strikes.removeIf(Striking::tick);
                dig();
            } finally {
                working = false;
            }
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Caster c = caster(player);
            if (c.guardTicks > 0 && --c.guardTicks == 0) {
                c.guard = 0.0f;
            }
            if (player.damageCooldownTime <= 10) {
                c.kept = 0.0f;
            }
            if (c.softTicks > 0) {
                soften(player, c);
            }
            feed.around(Mc264Adapter.liveEntityId(player.getId()), player, c.guard);
        }
        feed.publish(runtime);
    }

    void leave(ServerPlayer player) {
        casters.remove(player.getUUID());
    }

    void stop() {
        waiting.clear();
        strikes.clear();
        digs.clear();
        casters.clear();
        feed.clear();
        restoreRate = 0.0f;
        slowNumber++;
    }

    private void dig() {
        long end = System.nanoTime() + DIG_NANOS;
        // The one that waited longest goes first; each gets at least a little done.
        for (int i = digs.size(); i > 0; i--) {
            Digging d = digs.pollFirst();
            if (d.player.hasDisconnected()) {
                continue;
            }
            boolean done = d.tick(end);
            tell(d.player, d.id, done ? DONE : FRONT, No.NONE, d.gone(), 0, d.front(), d.middle());
            if (!done) {
                digs.addLast(d);
            }
        }
    }

    private No begin(Act a, ServerPlayer player, MinecraftServer server) {
        ServerLevel level = player.level();
        if (player.isDeadOrDying() || player.isSpectator()) {
            return No.DEAD;
        }
        boolean placed = a.kind == 1 || a.kind == 2 || a.kind == 3 || a.kind == 6;
        if (placed && (a.at.distanceToSqr(player.position()) > REACH * REACH || !level.getWorldBorder().isWithinBounds(a.at))) {
            return No.TOO_FAR;
        }
        switch (a.kind) {
            case 1 -> {
                if (strikes.size() >= MOST_STRIKES) {
                    return No.BUSY;
                }
                Striking s = new Striking(a, player, level);
                if (!s.tick()) {
                    strikes.add(s);
                }
            }
            case 2 -> {
                if (!player.mayBuild()) {
                    return No.PROTECTED;
                }
                if (digs.size() >= MOST_DIGS) {
                    return No.BUSY;
                }
                digs.addLast(new Digging(a, player, level));
            }
            case 3 -> {
                LightningBolt bolt = EntityTypes.LIGHTNING_BOLT.create(level, EntitySpawnReason.TRIGGERED);
                if (bolt != null) {
                    bolt.setVisualOnly(true);
                    bolt.setPos(a.at);
                    level.addFreshEntity(bolt);
                }
            }
            case 4 -> {
                Caster c = caster(player);
                c.guard = Math.clamp(a.num[0], 0.0f, 1000.0f);
                c.guardTicks = Math.clamp((int) (a.num[1] * 20.0f), 1, 6000);
            }
            case 5 -> nudge(a, player);
            case 6 -> {
                return blink(a, player, level);
            }
            case 7 -> {
                return take(a, player);
            }
            case 8 -> {
                return slow(a, server);
            }
            default -> throw new IllegalArgumentException("act kind " + a.kind);
        }
        return No.NONE;
    }

    private static Vec3 atMost(Vec3 v, double most) {
        double len = v.length();
        return len > most ? v.scale(most / len) : v;
    }

    private void nudge(Act a, ServerPlayer player) {
        // The client moves the player, so the server's own idea of the speed is of no use here.
        Vec3 v = player.getKnownMovement().scale(Math.clamp(a.num[0], 0.0f, 2.0f)).add(atMost(a.to, 100.0).scale(0.05));
        player.setDeltaMovement(v);
        player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), v));
        if (a.ints[0] != 0) {
            Caster c = caster(player);
            c.softTicks = 1200;
            c.softGround = 0;
            player.resetFallDistance();
        }
    }

    private static void soften(ServerPlayer player, Caster c) {
        c.softTicks--;
        player.resetFallDistance();
        c.softGround = player.onGround() || player.isInWater() ? c.softGround + 1 : 0;
        if (c.softGround > 6) {
            c.softTicks = 0;
        }
    }

    private No slow(Act a, MinecraftServer server) {
        if (server.getPlayerCount() != 1) {
            return No.NOT_ALONE;
        }
        if (restoreRate <= 0.0f) {
            restoreRate = server.tickRateManager().tickrate();
        }
        server.tickRateManager().setTickRate(Math.clamp(a.num[0], 2.0f, 20.0f));
        int number = ++slowNumber;
        long millis = (long) (Math.clamp(a.num[1], 0.05f, 3.0f) * 1000.0f);
        // Ticks are long now: do not wait for one.
        CompletableFuture.delayedExecutor(millis, TimeUnit.MILLISECONDS, server).execute(() -> {
            if (number == slowNumber && restoreRate > 0.0f) {
                server.tickRateManager().setTickRate(restoreRate);
                restoreRate = 0.0f;
            }
        });
        return No.NONE;
    }

    /** Whether a guard or a soft landing keeps this damage off. */
    boolean keepsOff(LivingEntity victim, DamageSource source, float amount) {
        if (!(victim instanceof ServerPlayer player) || source == null || source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            return false;
        }
        Caster c = casters.get(player.getUUID());
        if (c == null) {
            return false;
        }
        if (c.softTicks > 0 && source.is(DamageTypeTags.IS_FALL)) {
            return true;
        }
        if (amount <= 0.0f || player.isDeadOrDying() || player.getAbilities().invulnerable || player.isTemporarilyInvulnerable()) {
            return false;
        }
        // As in vanilla, a hit within the cooldown of the last one only counts for what it has more.
        if (player.damageCooldownTime > 10 && !source.is(DamageTypeTags.BYPASSES_COOLDOWN)) {
            if (c.kept <= 0.0f) {
                return false;
            }
            if (amount <= c.kept) {
                return true;
            }
        } else {
            c.kept = 0.0f;
        }
        float left = c.guard;
        if (left <= 0.0f) {
            return false;
        }
        float whole = amount;
        amount -= c.kept;
        boolean breaks = amount >= left;
        c.guard = breaks ? 0.0f : left - amount;
        if (c.kept <= 0.0f) {
            player.damageCooldownTime = 20;
        }
        c.kept = whole;
        Entity from = source.getDirectEntity();
        tell(player, 0, GUARDED, No.NONE, 1, breaks ? 1 : 0, Math.min(amount, left), from != null ? from.position() : player.position());
        return true;
    }

    private No blink(Act a, ServerPlayer player, ServerLevel level) {
        Vec3 from = player.position();
        Vec3 way = a.at.subtract(from);
        double len = way.length();
        AABB box = player.getBoundingBox().move(from.scale(-1.0));
        for (double s = len; s > 1.0; s -= 0.5) {
            for (int up = 0; up < 3; up++) {
                Vec3 to = from.add(way.scale(s / len)).add(0.0, up * 0.5, 0.0);
                BlockPos feet = BlockPos.containing(to);
                if (feet.getY() >= level.getMinY() && level.getWorldBorder().isWithinBounds(to)
                    && level.getChunkSource().getChunkNow(feet.getX() >> 4, feet.getZ() >> 4) != null && level.noCollision(player, box.move(to))) {
                    player.teleportTo(to.x, to.y, to.z);
                    player.resetFallDistance();
                    tell(player, a.id, BLINKED, No.NONE, 1, 0, (float) s, to);
                    return No.NONE;
                }
            }
        }
        return No.NO_ROOM;
    }

    private No take(Act a, ServerPlayer player) {
        long want = Integer.toUnsignedLong(a.ints[0]) | (long) a.ints[1] << 32;
        int count = Math.clamp(a.ints[2], 1, 64);
        for (ItemStack stack : List.of(player.getMainHandItem(), player.getOffhandItem())) {
            if (!stack.isEmpty() && stack.getCount() >= count && Xxh64.hash(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()) == want) {
                if (!player.getAbilities().instabuild) {
                    stack.shrink(count);
                }
                tell(player, a.id, TAKEN, No.NONE, 1, 0, count, player.position());
                return No.NONE;
            }
        }
        return No.MISSING;
    }

    /** One strike whose front runs through its area. */
    private final class Striking {
        private final Act a;
        private final ServerPlayer player;
        private final ServerLevel level;
        private final IntOpenHashSet done = new IntOpenHashSet();
        private final int shape;
        private final int flags;
        private final float radius;
        private final float hurt;
        private final float push;
        private final float lift;
        private final float heal;
        private final float extent;
        private final Vec3 dir;
        private final AABB area;
        private float front;

        Striking(Act a, ServerPlayer player, ServerLevel level) {
            this.a = a;
            this.player = player;
            this.level = level;
            shape = a.ints[0];
            flags = a.ints[1];
            radius = Math.clamp(a.num[0], 0.0f, 128.0f);
            hurt = Math.clamp(a.num[1], 0.0f, 1000.0f);
            push = Math.clamp(a.num[2], -100.0f, 100.0f);
            lift = Math.clamp(a.num[3], -100.0f, 100.0f);
            heal = Math.clamp(a.num[4], 0.0f, 1000.0f);
            float len = (float) a.to.length();
            extent = shape == 0 ? radius : Math.min(len, shape == 1 ? 256.0f : 128.0f);
            dir = len > 1.0e-4f ? a.to.scale(1.0 / len) : new Vec3(0.0, 1.0, 0.0);
            area = shape == 1 ? new AABB(a.at, a.at.add(dir.scale(extent))).inflate(radius + 1.0) : new AABB(a.at, a.at).inflate(extent + 1.0);
        }

        /** Moves the front on. Returns {@code true} when it is through. */
        boolean tick() {
            if (player.hasDisconnected()) {
                return true;
            }
            float pace = a.num[5];
            front = pace <= 0.0f ? extent : Math.min(front + Math.max(pace, 0.25f), extent);
            int hits = 0;
            int kills = 0;
            float amount = 0.0f;
            Vec3 where = a.at;
            for (Entity e : level.getEntities((flags & 1) != 0 ? null : player, area, Entity::isAlive)) {
                if (done.contains(e.getId())) {
                    continue;
                }
                Vec3 mid = e.getBoundingBox().getCenter();
                Vec3 off = mid.subtract(a.at);
                double wide = e.getBbWidth() * 0.5;
                double s;
                Vec3 away;
                if (shape == 1) {
                    s = off.dot(dir);
                    Vec3 side = off.subtract(dir.scale(s));
                    double reach = radius + Math.max(wide, e.getBbHeight() * 0.35);
                    if (s < -wide || s > extent + wide || side.lengthSqr() > reach * reach) {
                        continue;
                    }
                    away = dir;
                } else {
                    double d = off.length();
                    s = Math.max(d - wide, 0.0);
                    if (s > extent) {
                        continue;
                    }
                    away = d > 0.05 ? off.scale(1.0 / d) : new Vec3(0.0, 1.0, 0.0);
                    if (shape == 2 && d > 1.5 && Math.acos(Math.clamp(away.dot(dir), -1.0, 1.0)) > radius) {
                        continue;
                    }
                }
                if (s > front) {
                    continue;
                }
                done.add(e.getId());
                LivingEntity body = e instanceof LivingEntity l ? l : null;
                if (body != null ? !wanted(body) : (flags & 8) == 0 || !(e instanceof ItemEntity || e instanceof ExperienceOrb)) {
                    continue;
                }
                float fall = shape == 1 ? 1.0f : 1.0f - 0.5f * (float) (s / Math.max(extent, 0.01f));
                move(e, away, off.length(), fall);
                if (body != null) {
                    float before = body.getHealth();
                    if (strike(body, fall)) {
                        hits++;
                        amount += Math.max(before - body.getHealth(), 0.0f);
                        where = mid;
                        if (body.isDeadOrDying()) {
                            kills++;
                        }
                    }
                }
            }
            if (hits > 0) {
                tell(player, a.id, HIT, No.NONE, hits, kills, amount, where);
            }
            return front >= extent;
        }

        private boolean wanted(LivingEntity e) {
            if ((flags & 32) != 0) {
                return false;
            }
            if (e == player) {
                return true;
            }
            if (heal > 0.0f && hurt <= 0.0f) {
                return !(e instanceof Enemy);
            }
            // Other players only where they may be hurt: the pvp rule and teams.
            if (e instanceof Player other && (other.isSpectator() || other.getAbilities().invulnerable || !player.canHarmPlayer(other))) {
                return false;
            }
            if (e instanceof OwnableEntity pet && pet.getOwner() == player || e.isAlliedTo(player)) {
                return false;
            }
            return (flags & 2) == 0 || e instanceof Enemy;
        }

        private boolean strike(LivingEntity e, float fall) {
            if (heal > 0.0f) {
                e.heal(heal);
            }
            if (a.num[6] > 0.0f && e != player) {
                e.igniteForTicks((int) (Math.min(a.num[6], 60.0f) * 20.0f));
            }
            if (a.num[7] > 0.0f && e != player) {
                e.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, (int) (Math.min(a.num[7], 30.0f) * 20.0f), 6, false, false), player);
            }
            if (hurt <= 0.0f || e == player) {
                return false;
            }
            if ((flags & 4) != 0) {
                e.damageCooldownTime = 0;
            }
            return e.hurtServer(level, level.damageSources().indirectMagic(player, player), hurt * fall);
        }

        private void move(Entity e, Vec3 away, double dist, float fall) {
            if (push == 0.0f && lift == 0.0f) {
                return;
            }
            double takes = e instanceof LivingEntity body ? 1.0 - Math.min(body.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE), 1.0) : 1.0;
            // A pull ends in the middle and does not throw past it.
            double speed = push < 0.0f ? -Math.min(-push * 0.05, dist * 0.35) : push * 0.05 * fall;
            Vec3 v = away.scale(speed).add(0.0, lift * 0.05 * fall, 0.0).scale(takes);
            Vec3 now = e instanceof ServerPlayer p ? p.getKnownMovement() : e.getDeltaMovement();
            e.setDeltaMovement((flags & 16) != 0 ? now.scale(1.0 - takes).add(v) : now.add(v));
            e.needsSync = true;
            e.syncVelocity = true;
        }
    }
}
