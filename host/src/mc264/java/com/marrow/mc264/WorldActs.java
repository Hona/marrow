package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.gameevent.GameEvent;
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

    /** The SDK's {@code Refusal}. Keep ordinals aligned with {@code packages/sdk/act.blood}. */
    enum No { NONE, DEAD, TOO_FAR, PROTECTED, BUSY, NOT_ALONE, MISSING, NO_ROOM, UNKNOWN_TAG }

    /** {@code CmdHeader.flags} bit requesting cancellation of active acts for an owner (or all when owner is 0). */
    static final int FLAG_CANCEL = 0x8000;
    /** {@code CmdHeader.flags} mask holding {@code 0} (unscoped / all) or {@code mod_slot + 1} ({@code 1..1024}). */
    static final int FLAG_OWNER_MASK = 0x07FF;
    private static final int MAX_OWNER = HostCoreRuntime.MAX_CLOT_SLOTS;
    private static final int STRIKE_FLAGS_MASK = 0x3F;
    private static final int DIG_FLAGS_MASK = 0x0F;
    private static final int NOISE_LURE = 1;
    private static final int NOISE_SCARE = 2;

    /** Time that all digs together may take in one tick. */
    private static final long DIG_NANOS = 9_000_000L;
    private static final int MOST_DIGS = 12;
    private static final int MOST_STRIKES = 64;
    private static final int MOST_ACTS_PER_TICK = 256;
    private static final int MOST_CASTERS = 512;
    private static final int MOST_STRIKE_TARGETS = 4096;
    private static final double REACH = 256.0;
    private static final double NOISE_REACH = 64.0;
    /** Creatures that may look for a way in one tick, over all noises: a path costs up to a millisecond. */
    private static final int MOST_PATHS_PER_TICK = 24;
    /** Maximum velocity (blocks/tick) produced by {@code nudge} or {@code strike}. */
    private static final double MAX_SPEED_PER_TICK = 10.0;
    private static final int WARN_TICKS = 1200;

    /** One act with its numbers, as the SDK encodes it after the player's ID (92 B or 116 B for tagged digs). */
    record Act(int kind, int id, Vec3 at, Vec3 to, float[] num, int[] ints,
               long only, long never, long drops, boolean extended) {
        static final int TAG_TRAILER_BYTES = HostAbi.CMD_ACT_TAGGED_BYTES - HostAbi.CMD_ACT_BYTES;

        static Act read(ByteBuffer in) {
            int kind = in.getInt();
            int id = in.getInt();
            Vec3 at = new Vec3(in.getDouble(), in.getDouble(), in.getDouble());
            Vec3 to = new Vec3(in.getFloat(), in.getFloat(), in.getFloat());
            float[] num = new float[8];
            for (int i = 0; i < num.length; i++) {
                num[i] = in.getFloat();
            }
            int[] ints = new int[] {in.getInt(), in.getInt(), in.getInt(), in.getInt()};
            boolean extended = in.remaining() == TAG_TRAILER_BYTES;
            long only = extended ? in.getLong() : 0L;
            long never = extended ? in.getLong() : 0L;
            long drops = extended ? in.getLong() : 0L;
            return new Act(kind, id, at, to, num, ints, only, never, drops, extended);
        }

        boolean isValid() {
            if (kind < 1 || kind > 9) {
                return false;
            }
            if (kind != 2 && (extended || only != 0L || never != 0L || drops != 0L)) {
                return false;
            }
            if (!Double.isFinite(at.x) || !Double.isFinite(at.y) || !Double.isFinite(at.z)
                || !Double.isFinite(to.x) || !Double.isFinite(to.y) || !Double.isFinite(to.z)) {
                return false;
            }
            for (float v : num) {
                if (!Float.isFinite(v)) {
                    return false;
                }
            }
            if (kind == 1) {
                return ints[0] >= 0 && ints[0] <= 2 && (ints[1] & ~STRIKE_FLAGS_MASK) == 0;
            }
            if (kind == 2) {
                return ints[0] >= 0 && ints[0] <= 2 && (ints[1] & ~DIG_FLAGS_MASK) == 0 && ints[2] >= 0 && ints[2] <= 3;
            }
            if (kind == 7) {
                return ints[2] > 0;
            }
            if (kind == 9) {
                return (ints[2] & ~(NOISE_LURE | NOISE_SCARE)) == 0;
            }
            return true;
        }
    }

    private record Waiting(int player, int owner, Act act) {}

    /** What acts have left on a player. */
    private static final class Caster {
        ServerLevel level;
        int number;
        float guard;
        int guardTicks;
        int guardOwner = -1;
        /** The hit that the guard took last, while its damage cooldown runs. */
        float kept;
        int softTicks;
        int softGround;
        int softOwner = -1;

        void clearGuard() {
            guard = 0.0f;
            guardTicks = 0;
            guardOwner = -1;
            kept = 0.0f;
        }

        void clearSoft() {
            softTicks = 0;
            softGround = 0;
            softOwner = -1;
        }

        void clearEffects() {
            clearGuard();
            clearSoft();
        }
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
    private Striking currentStrike;
    private Digging currentDig;
    private int actsThisTick;
    private int pathsThisTick;
    private int ticks;
    private float restoreRate;
    private int slowNumber;
    private int slowOwner = -1;
    private UUID slowPlayer;
    private MinecraftServer slowServer;
    private long slowUntilNanos;

    WorldActs(HostCoreRuntime runtime) {
        this.runtime = runtime;
        java.util.Arrays.fill(warnedAt, -WARN_TICKS);
    }

    /** Returns {@code true} when {@code length} is valid for a {@link HostAbi#CMD_ACT} with {@code flags}. */
    static boolean isValidPayloadLength(int flags, int length) {
        if ((flags & FLAG_CANCEL) != 0) {
            return length == HostAbi.CMD_ACT_BYTES;
        }
        return length == HostAbi.CMD_ACT_BYTES || length == HostAbi.CMD_ACT_TAGGED_BYTES;
    }

    /** Takes one {@link HostAbi#CMD_ACT} (or its cancel control frame) and applies it at once. */
    boolean accept(MinecraftServer server, int flags, byte[] payload, int offset, int length) {
        if (server == null || payload == null || offset < 0
            || (length != HostAbi.CMD_ACT_BYTES && length != HostAbi.CMD_ACT_TAGGED_BYTES)
            || offset > payload.length - length) {
            return false;
        }
        int owner = flags & FLAG_OWNER_MASK;
        if ((flags & ~(FLAG_CANCEL | FLAG_OWNER_MASK)) != 0 || owner > MAX_OWNER) {
            warn(No.NONE, "dropped CMD_ACT with invalid flags=0x" + Integer.toHexString(flags));
            return true;
        }
        if ((flags & FLAG_CANCEL) != 0) {
            if (!isValidPayloadLength(flags, length)) {
                warn(No.NONE, "dropped CMD_ACT cancel frame with invalid length=" + length);
                return true;
            }
            if (owner == 0) {
                cancelAll(server);
            } else {
                cancelOwner(server, owner);
            }
            return true;
        }
        ByteBuffer in = ByteBuffer.wrap(payload, offset, length).order(ByteOrder.LITTLE_ENDIAN);
        int player = in.getInt();
        Act act = Act.read(in);
        if (player == 0 || !act.isValid()) {
            warn(No.NONE, "dropped malformed CMD_ACT kind=" + act.kind + " player=" + player);
            return true;
        }
        if (working) {
            if (waiting.size() < MOST_ACTS_PER_TICK) {
                waiting.add(new Waiting(player, owner, act));
            } else {
                warn(No.BUSY, "more than " + MOST_ACTS_PER_TICK + " acts were asked for during another act");
            }
        } else {
            work(server, player, owner, act);
        }
        return true;
    }

    private void work(MinecraftServer server, int id, int owner, Act act) {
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
            No no = ++actsThisTick > MOST_ACTS_PER_TICK ? No.BUSY : begin(act, owner, player, server);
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
        Caster c = casters.computeIfAbsent(player.getUUID(), u -> {
            feed.news(Mc264Adapter.liveEntityId(player.getId()), 0, 0, SenseFeed.KIND_RESET, 0, 0, 0, 0.0f, Vec3.ZERO, 0.0f);
            Caster created = new Caster();
            created.level = player.level();
            return created;
        });
        if (c.level != player.level()) {
            c.clearEffects();
            c.level = player.level();
        }
        return c;
    }

    private void tell(ServerPlayer player, int id, int kind, No no, int hits, int kills, float amount, Vec3 at) {
        if (id == 0 && kind != GUARDED) {
            return;
        }
        Caster c = caster(player);
        feed.news(Mc264Adapter.liveEntityId(player.getId()), ++c.number, id, kind, no.ordinal(), hits, kills, amount, at, c.guard);
    }

    /** Goes on with what runs, and tells the runtime. Call it once each tick, before mods run. */
    void tick(MinecraftServer server, boolean publishSenses) {
        if (server == null) {
            return;
        }
        ticks++;
        actsThisTick = 0;
        pathsThisTick = 0;
        if (restoreRate > 0.0f && (server.getPlayerCount() != 1 || System.nanoTime() >= slowUntilNanos)) {
            restoreSlow(server);
        }
        for (int i = waiting.size(); i > 0; i--) {
            Waiting w = waiting.poll();
            if (w != null) {
                work(server, w.player, w.owner, w.act);
            }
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
            Caster c = publishSenses ? caster(player) : casters.get(player.getUUID());
            if (c == null) {
                continue;
            }
            if (c.level != player.level()) {
                c.clearEffects();
                c.level = player.level();
            }
            if (c.guardTicks > 0 && --c.guardTicks == 0) {
                c.guard = 0.0f;
                c.guardOwner = -1;
            }
            if (player.damageCooldownTime <= 10) {
                c.kept = 0.0f;
            }
            if (c.softTicks > 0) {
                soften(player, c);
            }
            if (publishSenses) {
                feed.around(Mc264Adapter.liveEntityId(player.getId()), player, c.guard);
            }
        }
        if (casters.size() > MOST_CASTERS) {
            casters.keySet().removeIf(u -> server.getPlayerList().getPlayer(u) == null);
        }
        if (publishSenses) {
            feed.publish(runtime);
        } else {
            feed.clear();
        }
    }

    /** Restores the tick rate immediately if a second player joins while {@code Act.slow} is active. */
    void join(ServerPlayer player, MinecraftServer server) {
        if (restoreRate > 0.0f && (!player.getUUID().equals(slowPlayer)
            || (server != null && server.getPlayerCount() != 1))) {
            restoreSlow(server);
        }
    }

    /** Drops active acts, guard state, and any solo {@code Act.slow} owned by a leaving player. */
    void leave(ServerPlayer player, MinecraftServer server) {
        UUID uuid = player.getUUID();
        int id = player.getId();
        casters.remove(uuid);
        waiting.removeIf(w -> w.player == id);
        if (currentStrike != null && currentStrike.player.getUUID().equals(uuid)) {
            currentStrike.cancelled = true;
        }
        if (currentDig != null && currentDig.player.getUUID().equals(uuid)) {
            currentDig.cancelled = true;
        }
        if (working) {
            for (Striking s : strikes) {
                if (s.player.getUUID().equals(uuid)) {
                    s.cancelled = true;
                }
            }
            for (Digging d : digs) {
                if (d.player.getUUID().equals(uuid)) {
                    d.cancelled = true;
                }
            }
        } else {
            strikes.removeIf(s -> s.player.getUUID().equals(uuid));
            digs.removeIf(d -> d.player.getUUID().equals(uuid));
        }
        if (restoreRate > 0.0f && (uuid.equals(slowPlayer) || (server != null && server.getPlayerCount() <= 1))) {
            restoreSlow(server);
        }
        feed.news(Mc264Adapter.liveEntityId(id), 0, 0, SenseFeed.KIND_RESET, 0, 0, 0, 0.0f, Vec3.ZERO, 0.0f);
    }

    /** Cancels all active acts, guards, soft landings, and {@code Act.slow} started by {@code owner}. */
    void cancelOwner(MinecraftServer server, int owner) {
        waiting.removeIf(w -> w.owner == owner);
        if (currentStrike != null && currentStrike.owner == owner) {
            currentStrike.cancelled = true;
        }
        if (currentDig != null && currentDig.owner == owner) {
            currentDig.cancelled = true;
        }
        if (working) {
            for (Striking s : strikes) {
                if (s.owner == owner) {
                    s.cancelled = true;
                }
            }
            for (Digging d : digs) {
                if (d.owner == owner) {
                    d.cancelled = true;
                }
            }
        } else {
            strikes.removeIf(s -> s.owner == owner);
            digs.removeIf(d -> d.owner == owner);
        }
        for (Caster c : casters.values()) {
            if (c.guardOwner == owner) {
                c.clearGuard();
            }
            if (c.softOwner == owner) {
                c.clearSoft();
            }
        }
        if (restoreRate > 0.0f && slowOwner == owner) {
            restoreSlow(server);
        }
    }

    /** Cancels all active acts, guards, soft landings, and any active {@code Act.slow}. */
    void cancelAll(MinecraftServer server) {
        waiting.clear();
        if (currentStrike != null) {
            currentStrike.cancelled = true;
        }
        if (currentDig != null) {
            currentDig.cancelled = true;
        }
        if (working) {
            for (Striking s : strikes) {
                s.cancelled = true;
            }
            for (Digging d : digs) {
                d.cancelled = true;
            }
        } else {
            strikes.clear();
            digs.clear();
        }
        for (Caster c : casters.values()) {
            c.clearEffects();
        }
        restoreSlow(server);
    }

    /** Clears all state and restores the server tick rate on world reset, stop, or when inactive. */
    void stop(MinecraftServer server) {
        if (waiting.isEmpty() && strikes.isEmpty() && digs.isEmpty()
            && casters.isEmpty() && feed.isEmpty() && restoreRate <= 0.0f) {
            return;
        }
        cancelAll(server);
        casters.clear();
        feed.clear();
        actsThisTick = 0;
    }

    private void restoreSlow(MinecraftServer server) {
        float rate = restoreRate;
        if (rate <= 0.0f) {
            return;
        }
        restoreRate = 0.0f;
        slowOwner = -1;
        slowPlayer = null;
        slowUntilNanos = 0L;
        slowNumber++;
        MinecraftServer target = server != null ? server : slowServer;
        slowServer = null;
        if (target != null && !target.isStopped() && target.tickRateManager() != null && target.getPlayerList() != null) {
            target.tickRateManager().setTickRate(rate);
        }
    }

    private static boolean canKeepDigging(Digging d) {
        return !d.cancelled && !d.player.hasDisconnected() && !d.player.isRemoved()
            && d.player.level() == d.level && !d.player.isSpectator()
            && !d.player.isDeadOrDying() && d.player.mayBuild();
    }

    private void dig() {
        long end = System.nanoTime() + DIG_NANOS;
        boolean ranAny = false;
        // The one that waited longest goes first; stop once the shared tick budget runs out.
        for (int i = digs.size(); i > 0; i--) {
            if (ranAny && System.nanoTime() >= end) {
                break;
            }
            Digging d = digs.pollFirst();
            if (d == null || !canKeepDigging(d)) {
                continue;
            }
            ranAny = true;
            currentDig = d;
            boolean done;
            try {
                done = d.tick(end);
            } finally {
                currentDig = null;
            }
            if (d.cancelled) {
                continue;
            }
            tell(d.player, d.id, done ? DONE : FRONT, No.NONE, d.gone(), 0, d.front(), d.middle());
            if (!done) {
                digs.addLast(d);
            }
        }
    }

    private No begin(Act a, int owner, ServerPlayer player, MinecraftServer server) {
        ServerLevel level = player.level();
        if (player.isDeadOrDying() || player.isSpectator() || player.isRemoved()) {
            return No.DEAD;
        }
        boolean placed = a.kind == 1 || a.kind == 2 || a.kind == 3 || a.kind == 6 || a.kind == 9;
        if (placed) {
            double distSq = a.at.distanceToSqr(player.position());
            if (!Double.isFinite(distSq) || distSq > REACH * REACH || !level.getWorldBorder().isWithinBounds(a.at)) {
                return No.TOO_FAR;
            }
        }
        switch (a.kind) {
            case 1 -> {
                if (strikes.size() >= MOST_STRIKES) {
                    return No.BUSY;
                }
                Striking s = new Striking(a, owner, player, level);
                currentStrike = s;
                boolean done;
                try {
                    done = s.tick();
                } finally {
                    currentStrike = null;
                }
                if (!done && !s.cancelled) {
                    strikes.add(s);
                }
            }
            case 2 -> {
                if (!player.mayBuild()) {
                    return No.PROTECTED;
                }
                Digging.TagFilter filter = resolveDigTags(BuiltInRegistries.BLOCK, a.only, a.never, a.drops);
                if (filter == null) {
                    return No.UNKNOWN_TAG;
                }
                if (digs.size() >= MOST_DIGS) {
                    return No.BUSY;
                }
                digs.addLast(new Digging(a, owner, player, level, filter));
            }
            case 3 -> {
                if (level.getChunkSource().getChunkNow(Mth.floor(a.at.x) >> 4, Mth.floor(a.at.z) >> 4) == null) {
                    return No.TOO_FAR;
                }
                LightningBolt bolt = EntityTypes.LIGHTNING_BOLT.create(level, EntitySpawnReason.TRIGGERED);
                if (bolt != null) {
                    bolt.setVisualOnly(true);
                    bolt.setPos(a.at);
                    level.addFreshEntity(bolt);
                }
            }
            case 4 -> {
                Caster c = caster(player);
                float amount = Math.clamp(a.num[0], 0.0f, 1000.0f);
                float seconds = Math.clamp(a.num[1], 0.0f, 300.0f);
                if (amount <= 0.0f || seconds <= 0.0f) {
                    c.clearGuard();
                } else {
                    c.guard = amount;
                    c.guardTicks = Math.clamp((int) Math.ceil(seconds * 20.0f), 1, 6000);
                    c.guardOwner = owner;
                }
            }
            case 5 -> nudge(a, owner, player);
            case 6 -> {
                return blink(a, player, level);
            }
            case 7 -> {
                return take(a, player);
            }
            case 8 -> {
                return slow(a, owner, player, server);
            }
            case 9 -> {
                return noise(a, player, level);
            }
            default -> {
                return No.NONE;
            }
        }
        return No.NONE;
    }

    private static Vec3 atMost(Vec3 v, double most) {
        double len = v.length();
        if (!Double.isFinite(len)) {
            return Vec3.ZERO;
        }
        return len > most ? v.scale(most / len) : v;
    }

    private void nudge(Act a, int owner, ServerPlayer player) {
        // The client moves the player, so the server's own idea of the speed is of no use here.
        Vec3 v = atMost(
            player.getKnownMovement().scale(Math.clamp(a.num[0], 0.0f, 2.0f)).add(atMost(a.to, 100.0).scale(0.05)),
            MAX_SPEED_PER_TICK
        );
        player.setDeltaMovement(v);
        if (player.connection != null) {
            player.connection.send(new ClientboundSetEntityMotionPacket(player.getId(), v));
        }
        if (a.ints[0] != 0) {
            Caster c = caster(player);
            c.softTicks = 1200;
            c.softGround = 0;
            c.softOwner = owner;
            player.resetFallDistance();
        }
    }

    private static void soften(ServerPlayer player, Caster c) {
        c.softTicks--;
        player.resetFallDistance();
        c.softGround = player.onGround() || player.isInWater() ? c.softGround + 1 : 0;
        if (c.softGround > 6 || c.softTicks <= 0) {
            c.clearSoft();
        }
    }

    private No slow(Act a, int owner, ServerPlayer player, MinecraftServer server) {
        if (server.getPlayerCount() != 1) {
            return No.NOT_ALONE;
        }
        if (restoreRate <= 0.0f) {
            float prior = server.tickRateManager().tickrate();
            restoreRate = Float.isFinite(prior) && prior > 0.0f ? prior : 20.0f;
        }
        server.tickRateManager().setTickRate(Math.clamp(a.num[0], 2.0f, 20.0f));
        int number = ++slowNumber;
        long millis = (long) (Math.clamp(a.num[1], 0.05f, 3.0f) * 1000.0f);
        slowOwner = owner;
        slowPlayer = player.getUUID();
        slowServer = server;
        slowUntilNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        // Ticks are long now: do not wait for one.
        CompletableFuture.delayedExecutor(millis, TimeUnit.MILLISECONDS, server).execute(() -> {
            if (number == slowNumber && restoreRate > 0.0f && !server.isStopped()) {
                restoreSlow(server);
            }
        });
        return No.NONE;
    }

    private No noise(Act a, ServerPlayer player, ServerLevel level) {
        if (level.getChunkSource().getChunkNow(Mth.floor(a.at.x) >> 4, Mth.floor(a.at.z) >> 4) == null) {
            return No.TOO_FAR;
        }
        long event = (a.ints[0] & 0xFFFF_FFFFL) | ((long) a.ints[1] << 32);
        if (event != 0L) {
            Holder<GameEvent> holder = gameEvent(event);
            if (holder == null) {
                return No.MISSING;
            }
            level.gameEvent(holder, a.at, GameEvent.Context.of(player));
        }
        double reach = Math.clamp(a.num[0], 0.0, NOISE_REACH);
        int moved = 0;
        if (reach > 0.0 && a.ints[2] != 0) {
            boolean lure = (a.ints[2] & NOISE_LURE) != 0;
            boolean scare = (a.ints[2] & NOISE_SCARE) != 0;
            List<PathfinderMob> near = level.getEntitiesOfClass(
                PathfinderMob.class,
                AABB.ofSize(a.at, reach * 2.0, reach * 2.0, reach * 2.0),
                mob -> mob.distanceToSqr(a.at) <= reach * reach && (lure && comes(mob) || scare && runs(mob))
            );
            near.sort(Comparator.comparingDouble(mob -> mob.distanceToSqr(a.at)));
            for (PathfinderMob mob : near) {
                if (mob instanceof Enemy ? come(mob, a.at) : run(mob, a.at)) {
                    moved++;
                }
            }
        }
        tell(player, a.id, DONE, No.NONE, moved, 0, 0.0f, a.at);
        return No.NONE;
    }

    /**
     * Resolves optional {@code only}, {@code never}, and {@code drops} block-tag hashes against
     * {@code reg}'s currently bound tags using {@code Xxh64.hash("ns:path")} (no leading {@code #}),
     * matching {@link Mc264BlockOps#collectRegistryTags} and {@code prim.id_hash_full}.
     * Returns {@code null} (fail closed) if any non-zero hash is unknown or tags are unbound.
     */
    static Digging.TagFilter resolveDigTags(Registry<Block> reg, long onlyHash, long neverHash, long dropsHash) {
        if (onlyHash == 0L && neverHash == 0L && dropsHash == 0L) {
            return Digging.TagFilter.NONE;
        }
        if (reg == null) {
            return null;
        }
        Set<Block> only = null;
        Set<Block> never = null;
        Set<Block> drops = null;
        try (Stream<HolderSet.Named<Block>> stream = reg.getTags()) {
            Iterator<HolderSet.Named<Block>> it = stream.iterator();
            while (it.hasNext()) {
                HolderSet.Named<Block> named = it.next();
                if (named == null || !named.isBound()) {
                    continue;
                }
                long hash = Xxh64.hash(named.key().location().toString());
                if (hash == 0L) {
                    continue;
                }
                boolean matchOnly = onlyHash != 0L && only == null && hash == onlyHash;
                boolean matchNever = neverHash != 0L && never == null && hash == neverHash;
                boolean matchDrops = dropsHash != 0L && drops == null && hash == dropsHash;
                if (!matchOnly && !matchNever && !matchDrops) {
                    continue;
                }
                Set<Block> snap = snapshotBlockTag(named);
                if (matchOnly) {
                    only = snap;
                }
                if (matchNever) {
                    never = snap;
                }
                if (matchDrops) {
                    drops = snap;
                }
                if ((onlyHash == 0L || only != null)
                    && (neverHash == 0L || never != null)
                    && (dropsHash == 0L || drops != null)) {
                    break;
                }
            }
        } catch (IllegalStateException unbound) {
            // MappedRegistry throws when queried before tags are bound; fail closed.
            return null;
        }
        if ((onlyHash != 0L && only == null)
            || (neverHash != 0L && never == null)
            || (dropsHash != 0L && drops == null)) {
            return null;
        }
        return new Digging.TagFilter(only, never, drops);
    }

    private static Set<Block> snapshotBlockTag(HolderSet.Named<Block> named) {
        int sz = named.size();
        if (sz == 0) {
            return Collections.emptySet();
        }
        Set<Block> out = Collections.newSetFromMap(new IdentityHashMap<>(sz));
        for (int i = 0; i < sz; i++) {
            Holder<Block> h = named.get(i);
            if (h != null && h.isBound()) {
                out.add(h.value());
            }
        }
        return out;
    }

    private static Holder<GameEvent> gameEvent(long want) {
        for (GameEvent e : BuiltInRegistries.GAME_EVENT) {
            if (Xxh64.hash(BuiltInRegistries.GAME_EVENT.getKey(e).toString()) == want) {
                return BuiltInRegistries.GAME_EVENT.wrapAsHolder(e);
            }
        }
        return null;
    }

    private static boolean free(PathfinderMob mob) {
        return mob.isAlive() && !mob.isNoAi() && !mob.isPassenger() && !mob.isLeashed() && !mob.isSleeping()
            && !(mob instanceof OwnableEntity pet && pet.getOwnerReference() != null);
    }

    /** One that is after somebody already does not let a noise distract it. */
    private static boolean comes(PathfinderMob mob) {
        return mob instanceof Enemy && mob.getTarget() == null && free(mob);
    }

    private static boolean runs(PathfinderMob mob) {
        return mob instanceof Animal && !(mob instanceof Enemy) && mob.getTarget() == null && free(mob);
    }

    private boolean come(PathfinderMob mob, Vec3 at) {
        mob.getLookControl().setLookAt(at);
        PathNavigation nav = mob.getNavigation();
        BlockPos goal = nav.getTargetPos();
        // A sound that goes on for a while should not make everyone search again each time.
        if (mob.distanceToSqr(at) < 4.0 || !nav.isDone() && goal != null && goal.distToCenterSqr(at) < 9.0) {
            return true;
        }
        return pathsThisTick++ < MOST_PATHS_PER_TICK && nav.moveTo(at.x, at.y, at.z, 1.0);
    }

    private boolean run(PathfinderMob mob, Vec3 from) {
        PathNavigation nav = mob.getNavigation();
        BlockPos goal = nav.getTargetPos();
        if (!nav.isDone() && goal != null && goal.distToCenterSqr(from) > mob.distanceToSqr(from) + 9.0) {
            return true;
        }
        if (pathsThisTick++ >= MOST_PATHS_PER_TICK) {
            return false;
        }
        Vec3 to = DefaultRandomPos.getPosAway(mob, 16, 7, from);
        return to != null && nav.moveTo(to.x, to.y, to.z, 1.5);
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
        if (c.level != player.level()) {
            c.clearEffects();
            c.level = player.level();
            return false;
        }
        if (c.softTicks > 0 && source.is(DamageTypeTags.IS_FALL)) {
            return true;
        }
        if (!Float.isFinite(amount) || amount <= 0.0f || player.isDeadOrDying()
            || player.getAbilities().invulnerable || player.isTemporarilyInvulnerable()) {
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
        if (breaks) {
            c.guard = 0.0f;
            c.guardTicks = 0;
            c.guardOwner = -1;
        } else {
            c.guard = left - amount;
        }
        if (c.kept <= 0.0f) {
            player.damageCooldownTime = 20;
        }
        c.kept = whole;
        Entity from = source.getDirectEntity();
        tell(player, 0, GUARDED, No.NONE, 1, breaks ? 1 : 0, Math.min(amount, left), from != null ? from.position() : player.position());
        return true;
    }

    private static boolean chunksLoaded(ServerLevel level, AABB box) {
        int minCx = Mth.floor(box.minX) >> 4;
        int maxCx = Mth.floor(box.maxX) >> 4;
        int minCz = Mth.floor(box.minZ) >> 4;
        int maxCz = Mth.floor(box.maxZ) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (level.getChunkSource().getChunkNow(cx, cz) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    private No blink(Act a, ServerPlayer player, ServerLevel level) {
        if (player.connection == null) {
            return No.NO_ROOM;
        }
        Vec3 from = player.position();
        Vec3 way = a.at.subtract(from);
        double len = way.length();
        AABB box = player.getBoundingBox().move(from.scale(-1.0));
        for (double s = len; s > 1.0; s -= 0.5) {
            for (int up = 0; up < 3; up++) {
                Vec3 to = from.add(way.scale(s / len)).add(0.0, up * 0.5, 0.0);
                BlockPos feet = BlockPos.containing(to);
                AABB moved = box.move(to);
                if (feet.getY() >= level.getMinY() && level.getWorldBorder().isWithinBounds(moved)
                    && chunksLoaded(level, moved) && level.noCollision(player, moved)) {
                    if (player.isPassenger()) {
                        player.stopRiding();
                    }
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
        if (a.ints[2] <= 0) {
            return No.MISSING;
        }
        long want = Integer.toUnsignedLong(a.ints[0]) | (long) a.ints[1] << 32;
        int count = Math.clamp(a.ints[2], 1, 64);
        if (takeFrom(player, player.getMainHandItem(), want, count, a.id)
            || takeFrom(player, player.getOffhandItem(), want, count, a.id)) {
            return No.NONE;
        }
        return No.MISSING;
    }

    private boolean takeFrom(ServerPlayer player, ItemStack stack, long want, int count, int actId) {
        if (stack == null || stack.isEmpty() || stack.getCount() < count
            || Xxh64.hash(BuiltInRegistries.ITEM.getKey(stack.getItem()).toString()) != want) {
            return false;
        }
        if (!player.getAbilities().instabuild) {
            stack.shrink(count);
            player.getInventory().setChanged();
        }
        tell(player, actId, TAKEN, No.NONE, 1, 0, count, player.position());
        return true;
    }

    /** One strike whose front runs through its area. */
    private final class Striking {
        private final Act a;
        final int owner;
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
        boolean cancelled;

        Striking(Act a, int owner, ServerPlayer player, ServerLevel level) {
            this.a = a;
            this.owner = owner;
            this.player = player;
            this.level = level;
            shape = a.ints[0];
            flags = a.ints[1];
            radius = Math.clamp(a.num[0], 0.0f, 128.0f);
            hurt = Math.clamp(a.num[1], 0.0f, 1000.0f);
            push = Math.clamp(a.num[2], -100.0f, 100.0f);
            lift = Math.clamp(a.num[3], -100.0f, 100.0f);
            heal = Math.clamp(a.num[4], 0.0f, 1000.0f);
            double len = a.to.length();
            extent = shape == 0 ? radius : (float) Math.min(len, shape == 1 ? 256.0 : 128.0);
            dir = len > 1.0e-4 ? a.to.scale(1.0 / len) : new Vec3(0.0, 1.0, 0.0);
            area = shape == 1 ? new AABB(a.at, a.at.add(dir.scale(extent))).inflate(radius + 1.0) : new AABB(a.at, a.at).inflate(extent + 1.0);
        }

        /** Moves the front on. Returns {@code true} when it is through. */
        boolean tick() {
            if (cancelled || player.hasDisconnected() || player.isRemoved()
                || player.level() != level || player.isSpectator() || player.isDeadOrDying()) {
                return true;
            }
            float pace = a.num[5];
            front = pace <= 0.0f ? extent : Math.min(front + Math.max(pace, 0.25f), extent);
            int hits = 0;
            int kills = 0;
            float amount = 0.0f;
            Vec3 where = a.at;
            for (Entity e : level.getEntities((flags & 1) != 0 ? null : player, area, Entity::isAlive)) {
                if (cancelled || done.size() >= MOST_STRIKE_TARGETS) {
                    break;
                }
                if (done.contains(e.getId()) || !level.getWorldBorder().isWithinBounds(e.position())) {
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
            if (e instanceof Player other && other.isSpectator()) {
                return false;
            }
            boolean pureHeal = heal > 0.0f && hurt <= 0.0f && a.num[6] <= 0.0f && a.num[7] <= 0.0f
                && push == 0.0f && lift == 0.0f;
            if (pureHeal) {
                return !(e instanceof Enemy);
            }
            // Other players only where they may be hurt: the pvp rule and teams.
            if (e instanceof Player other && (other.getAbilities().invulnerable || !player.canHarmPlayer(other))) {
                return false;
            }
            if (e instanceof OwnableEntity pet) {
                EntityReference<LivingEntity> ownerRef = pet.getOwnerReference();
                if (ownerRef != null && player.getUUID().equals(ownerRef.getUUID())) {
                    return false;
                }
            }
            if (e.isAlliedTo(player)) {
                return false;
            }
            return (flags & 2) == 0 || e instanceof Enemy;
        }

        private boolean strike(LivingEntity e, float fall) {
            if (heal > 0.0f) {
                e.heal(heal);
            }
            if (a.num[6] > 0.0f && e != player) {
                int burnTicks = (int) (Math.min(a.num[6], 60.0f) * 20.0f);
                if (burnTicks > 0) {
                    e.igniteForTicks(burnTicks);
                }
            }
            if (a.num[7] > 0.0f && e != player) {
                int holdTicks = (int) (Math.min(a.num[7], 30.0f) * 20.0f);
                if (holdTicks > 0) {
                    e.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, holdTicks, 6, false, false), player);
                }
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
            double takes = e instanceof LivingEntity body ? 1.0 - Math.clamp(body.getAttributeValue(Attributes.KNOCKBACK_RESISTANCE), 0.0, 1.0) : 1.0;
            // A pull ends in the middle and does not throw past it.
            double speed = push < 0.0f ? -Math.min(-push * 0.05, dist * 0.35) : push * 0.05 * fall;
            Vec3 v = away.scale(speed).add(0.0, lift * 0.05 * fall, 0.0).scale(takes);
            Vec3 now = e instanceof ServerPlayer p ? p.getKnownMovement() : e.getDeltaMovement();
            Vec3 next = (flags & 16) != 0 ? now.scale(1.0 - takes).add(v) : now.add(v);
            e.setDeltaMovement(atMost(next, MAX_SPEED_PER_TICK));
            e.needsSync = true;
            e.syncVelocity = true;
        }
    }
}
