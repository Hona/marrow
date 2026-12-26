package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Client-only Minecraft {@code 26.4.1} handler for {@code Gpu.spawn_client_particle},
 * zero-tax per-mod {@code Gpu.set_particle_filter} / {@code poll_intercepted_particles},
 * {@code WorldRead.block_tint_at}, and client block/damage event ring reads.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES} so dedicated servers never
 * load {@code net.minecraft.client.*} classes.
 */
public final class Mc264ClientParticles {
    private static final int MAX_MOD_SLOTS = 1024;

    private static final class SlotFilter {
        final int slot;
        final int mode;
        final int scopeFlags;
        final long sourceTypeHash;
        final long[] sortedHashes;
        final ArrayDeque<byte[]> queue = new ArrayDeque<>();

        SlotFilter(int slot, int mode, int scopeFlags, long sourceTypeHash, long[] sortedHashes) {
            this.slot = slot;
            this.mode = mode;
            this.scopeFlags = scopeFlags;
            this.sourceTypeHash = sourceTypeHash;
            this.sortedHashes = sortedHashes;
        }

        boolean matchesHash(long h) {
            return Arrays.binarySearch(sortedHashes, h) >= 0;
        }

        boolean matchesContext(boolean inAnimateTick, boolean inEntityTick, long curSourceTypeHash) {
            if (scopeFlags != ClientVfxCodec.FILTER_SCOPE_ALL) {
                boolean ok = false;
                if ((scopeFlags & ClientVfxCodec.FILTER_SCOPE_ANIMATE_TICK) != 0 && inAnimateTick) {
                    ok = true;
                }
                if ((scopeFlags & ClientVfxCodec.FILTER_SCOPE_ENTITY_TICK) != 0 && inEntityTick) {
                    ok = true;
                }
                if (!ok) {
                    return false;
                }
            }
            return sourceTypeHash == 0L || (inEntityTick && curSourceTypeHash == sourceTypeHash);
        }
    }

    private static final Object FILTER_LOCK = new Object();
    private static final HashMap<Integer, SlotFilter> FILTERS = new HashMap<>();
    private static volatile SlotFilter[] filterSnapshot = new SlotFilter[0];
    private static volatile boolean hasAnyFilter;
    private static long interceptNextSeq = 1L;

    // Client-thread-only tracking state (guarded by hasAnyFilter for zero tax when unused).
    private static boolean spawningFromMod;
    private static int animateTickDepth;
    private static Entity tickingEntity;
    private static final ArrayDeque<Entity> TICKING_STACK = new ArrayDeque<>();
    private static int tickingDepth;
    private static int spawnedThisTick;

    // Cached particle registry hash maps (invalidated when registry size changes).
    private static final ConcurrentHashMap<ParticleType<?>, Long> HASH_BY_TYPE = new ConcurrentHashMap<>();
    private static Map<Long, ParticleType<?>> typeByHash;
    private static int cachedRegistrySize = -1;
    private static long cachedPackEpoch = -1L;

    private Mc264ClientParticles() {}

    /** Installs the client-side {@link Mc264BiomeClimate.ClientLookup} bridge on non-dedicated hosts. */
    static void install() {
        Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
            @Override
            public boolean isClientThread() {
                Minecraft mc = Minecraft.getInstance();
                return mc != null && mc.isSameThread();
            }

            @Override
            public Level clientLevelForDim(int dim) {
                Minecraft mc = Minecraft.getInstance();
                ClientLevel lvl = mc != null ? mc.level : null;
                if (lvl == null || Mc264Adapter.dimensionId(lvl) != dim) {
                    return null;
                }
                return lvl;
            }

            @Override
            public Entity clientEntityById(int mcId) {
                Minecraft mc = Minecraft.getInstance();
                ClientLevel lvl = mc != null ? mc.level : null;
                return lvl != null ? lvl.getEntity(mcId) : null;
            }

            @Override
            public int[] sampleBlendedBiomeColors(int dim, BlockPos pos) {
                Minecraft mc = Minecraft.getInstance();
                ClientLevel lvl = mc != null ? mc.level : null;
                if (lvl == null || Mc264Adapter.dimensionId(lvl) != dim) {
                    return null;
                }
                return new int[] {
                    BiomeColors.getAverageWaterColor(lvl, pos),
                    BiomeColors.getAverageFoliageColor(lvl, pos),
                    BiomeColors.getAverageGrassColor(lvl, pos),
                    BiomeColors.getAverageDryFoliageColor(lvl, pos)
                };
            }

            @Override
            public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) {
                Minecraft mc = Minecraft.getInstance();
                if (mc == null) {
                    return false;
                }
                ClientLevel lvl = mc.level;
                LocalPlayer p = mc.player;
                if (lvl == null || p == null || Mc264Adapter.dimensionId(lvl) != dim) {
                    return false;
                }
                double dx = (x + 0.5) - p.getX();
                double dy = (y + 0.5) - p.getY();
                double dz = (z + 0.5) - p.getZ();
                return dx * dx + dy * dy + dz * dz <= maxDistSq;
            }
        });
    }

    /** Resets the per-tick {@code Gpu.spawn_client_particle} budget and steps wind-coupled particles. */
    static void onClientTick() {
        spawnedThisTick = 0;
        Mc264BiomeClimate.tickClientEventRings();
        Mc264WeatherControl.onClientTick();
    }

    /** Clears transient client event rings and queued intercepts on dimension swap, keeping active filters. */
    static void onWorldSwap() {
        spawnedThisTick = 0;
        animateTickDepth = 0;
        tickingEntity = null;
        TICKING_STACK.clear();
        tickingDepth = 0;
        synchronized (FILTER_LOCK) {
            for (SlotFilter sf : FILTERS.values()) {
                sf.queue.clear();
            }
        }
        Mc264BiomeClimate.clearRings();
        Mc264WeatherControl.onWorldSwap();
        Mc264EntityGlow.reset();
    }

    /** Clears all per-mod particle filters, queued intercepts, and client event rings (disconnect/shutdown). */
    static void reset() {
        synchronized (FILTER_LOCK) {
            FILTERS.clear();
            filterSnapshot = new SlotFilter[0];
            hasAnyFilter = false;
        }
        spawningFromMod = false;
        animateTickDepth = 0;
        tickingEntity = null;
        TICKING_STACK.clear();
        tickingDepth = 0;
        spawnedThisTick = 0;
        HASH_BY_TYPE.clear();
        Mc264EntityGlow.reset();
        typeByHash = null;
        cachedRegistrySize = -1;
        cachedPackEpoch = -1L;
        Mc264BiomeClimate.clearRings();
        Mc264BiomeClimate.disarmClientEventRings();
        Mc264WeatherControl.reset();
    }

    private static void clearFilterOnly(int slot) {
        synchronized (FILTER_LOCK) {
            if (FILTERS.remove(Integer.valueOf(slot)) != null) {
                rebuildSnapshotLocked();
            }
        }
    }

    /** Thread-safely removes one mod slot's particle filter, queued intercepts, and weather/tint/wind state. */
    static void clearSlot(int slot) {
        clearFilterOnly(slot);
        Mc264WeatherControl.clearSlot(slot);
        Mc264BlockScene.clearSlot(slot);
        Mc264MimicModels.clearTintsBySlot(slot);
        Mc264WorldItemText.clearWorldEntitiesBySlot(slot);
        Mc264EntityGlow.clearSlot(slot);
    }

    static boolean hasAnyFilter() {
        return hasAnyFilter;
    }

    private static void rebuildSnapshotLocked() {
        if (FILTERS.isEmpty()) {
            filterSnapshot = new SlotFilter[0];
            hasAnyFilter = false;
        } else {
            filterSnapshot = FILTERS.values().toArray(new SlotFilter[0]);
            hasAnyFilter = true;
        }
    }

    static boolean setFilter(int slot, int mode, int scopeFlags, long sourceTypeHash, long[] hashes) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return false;
        }
        if (mode < ClientVfxCodec.FILTER_MODE_OFF || mode > ClientVfxCodec.FILTER_MODE_INTERCEPT) {
            return false;
        }
        if ((scopeFlags & ~ClientVfxCodec.FILTER_SCOPE_MASK) != 0) {
            return false;
        }
        if (mode == ClientVfxCodec.FILTER_MODE_OFF || hashes == null || hashes.length == 0) {
            clearFilterOnly(slot);
            return true;
        }
        if (hashes.length > ClientVfxCodec.FILTER_MAX_HASHES) {
            return false;
        }
        long[] copy = new long[hashes.length];
        for (int i = 0; i < hashes.length; i++) {
            if (hashes[i] == 0L) {
                return false;
            }
            copy[i] = hashes[i];
        }
        Arrays.sort(copy);
        synchronized (FILTER_LOCK) {
            FILTERS.put(Integer.valueOf(slot), new SlotFilter(slot, mode, scopeFlags, sourceTypeHash, copy));
            rebuildSnapshotLocked();
        }
        return true;
    }

    // ---- Bytecode hooks (CLIENT_HOOKS only) ----

    /** Head hook on {@code ClientLevel.animateTick(int, int, int)}. */
    public static void onEnterAnimateTick() {
        if (hasAnyFilter || animateTickDepth > 0) {
            animateTickDepth++;
        }
    }

    /** Exit/finally hook on {@code ClientLevel.animateTick(int, int, int)}. */
    public static void onExitAnimateTick() {
        if (animateTickDepth > 0) {
            animateTickDepth--;
        }
    }

    /** Head hook on {@code ClientLevel.tickNonPassenger(Entity)}. */
    public static void onEnterEntityTick(Entity entity) {
        if (!hasAnyFilter && tickingDepth == 0) {
            return;
        }
        if (tickingDepth > 0 && tickingEntity != null) {
            TICKING_STACK.push(tickingEntity);
        }
        tickingEntity = entity;
        tickingDepth++;
    }

    /** Exit/finally hook on {@code ClientLevel.tickNonPassenger(Entity)}. */
    public static void onExitEntityTick() {
        if (tickingDepth <= 0) {
            return;
        }
        tickingDepth--;
        if (tickingDepth == 0) {
            tickingEntity = null;
            TICKING_STACK.clear();
        } else {
            tickingEntity = TICKING_STACK.isEmpty() ? null : TICKING_STACK.pop();
        }
    }

    /**
     * Head-veto hook on {@code ClientLevel.doAddParticle}. Zero-tax single volatile read when no
     * mod has registered a particle filter.
     */
    public static boolean onDoAddParticle(
        ParticleOptions opts, boolean overrideLimiter, boolean alwaysShow,
        double x, double y, double z, double xd, double yd, double zd
    ) {
        if (!hasAnyFilter || spawningFromMod || opts == null) {
            return false;
        }
        ParticleType<?> type = opts.getType();
        if (type == null) {
            return false;
        }
        long pHash = hashOfParticleType(type);
        if (pHash == 0L) {
            return false;
        }
        boolean inAnim = animateTickDepth > 0;
        Entity src = tickingDepth > 0 ? tickingEntity : null;
        boolean inEnt = src != null;
        long srcId = 0L;
        long srcTypeHash = 0L;
        int srcSize = 0;
        if (inEnt) {
            srcId = Mc264Adapter.liveEntityId(src.getId());
            Mc264Adapter ad = Mc264Adapter.activeAdapter();
            if (ad != null) {
                srcTypeHash = ad.entityTypeHash(src.getType());
            } else {
                Identifier eid = BuiltInRegistries.ENTITY_TYPE.getKey(src.getType());
                srcTypeHash = eid != null ? Xxh64.hash(eid.toString()) : 0L;
            }
            srcSize = Mc264BiomeClimate.entityVisualSize(src);
        }
        int blockStateId = opts instanceof BlockParticleOption bpo ? Block.getId(bpo.getState()) : 0;
        int tintRgba = 0;
        if (opts instanceof ColorParticleOption cpo) {
            int r = Math.clamp(Math.round(cpo.getRed() * 255.0f), 0, 255);
            int g = Math.clamp(Math.round(cpo.getGreen() * 255.0f), 0, 255);
            int b = Math.clamp(Math.round(cpo.getBlue() * 255.0f), 0, 255);
            int a = Math.clamp(Math.round(cpo.getAlpha() * 255.0f), 0, 255);
            tintRgba = (r << 24) | (g << 16) | (b << 8) | a;
        }
        int flags = (overrideLimiter ? ClientVfxCodec.PARTICLE_FLAG_OVERRIDE_LIMITER : 0)
            | (alwaysShow ? ClientVfxCodec.PARTICLE_FLAG_ALWAYS_SHOW : 0);
        return evaluateFilter(
            pHash, inAnim, inEnt, srcId, srcTypeHash, srcSize, blockStateId, tintRgba, flags, x, y, z, xd, yd, zd
        );
    }

    static boolean evaluateFilter(
        long pHash,
        boolean inAnim,
        boolean inEnt,
        long srcId,
        long srcTypeHash,
        int srcSize,
        int blockStateId,
        int tintRgba,
        int flags,
        double x,
        double y,
        double z,
        double xd,
        double yd,
        double zd
    ) {
        if (!hasAnyFilter || spawningFromMod) {
            return false;
        }
        SlotFilter[] snap = filterSnapshot;
        boolean suppress = false;
        int srcKind = inAnim
            ? ClientVfxCodec.PARTICLE_SRC_ANIMATE_TICK
            : (inEnt ? ClientVfxCodec.PARTICLE_SRC_ENTITY_TICK : ClientVfxCodec.PARTICLE_SRC_OTHER);
        for (SlotFilter sf : snap) {
            if (!sf.matchesHash(pHash) || !sf.matchesContext(inAnim, inEnt, srcTypeHash)) {
                continue;
            }
            suppress = true;
            if (sf.mode == ClientVfxCodec.FILTER_MODE_INTERCEPT) {
                byte[] rec = new byte[ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES];
                PlayerOpsCodec.putLe64(rec, 8, pHash);
                PlayerOpsCodec.putLe64(rec, 16, srcId);
                PlayerOpsCodec.putLe64(rec, 24, srcTypeHash);
                PlayerOpsCodec.putLe32(rec, 32, srcSize);
                PlayerOpsCodec.putLe32(rec, 36, blockStateId);
                PlayerOpsCodec.putLe32(rec, 40, tintRgba);
                rec[44] = (byte) srcKind;
                rec[45] = (byte) (flags & ClientVfxCodec.INTERCEPTED_PARTICLE_FLAG_MASK);
                PlayerOpsCodec.putLe64(rec, 48, Double.doubleToRawLongBits(Double.isFinite(x) ? x : 0.0));
                PlayerOpsCodec.putLe64(rec, 56, Double.doubleToRawLongBits(Double.isFinite(y) ? y : 0.0));
                PlayerOpsCodec.putLe64(rec, 64, Double.doubleToRawLongBits(Double.isFinite(z) ? z : 0.0));
                PlayerOpsCodec.putLe64(rec, 72, Double.doubleToRawLongBits(Double.isFinite(xd) ? xd : 0.0));
                PlayerOpsCodec.putLe64(rec, 80, Double.doubleToRawLongBits(Double.isFinite(yd) ? yd : 0.0));
                PlayerOpsCodec.putLe64(rec, 88, Double.doubleToRawLongBits(Double.isFinite(zd) ? zd : 0.0));
                synchronized (FILTER_LOCK) {
                    if (FILTERS.get(Integer.valueOf(sf.slot)) == sf) {
                        PlayerOpsCodec.putLe64(rec, 0, interceptNextSeq++);
                        while (sf.queue.size() >= ClientVfxCodec.INTERCEPT_RING_CAP) {
                            sf.queue.pollFirst();
                        }
                        sf.queue.addLast(rec);
                    }
                }
            }
        }
        return suppress;
    }

    static int pollIntercepted(int slot, int maxCount, byte[] out, int outCap) {
        if (out == null || outCap < 4) {
            return -1;
        }
        int cap = Math.min(Math.max(0, maxCount), ClientVfxCodec.INTERCEPT_POLL_MAX);
        cap = Math.min(cap, (outCap - 4) / ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES);
        int copied = 0;
        synchronized (FILTER_LOCK) {
            SlotFilter sf = FILTERS.get(Integer.valueOf(slot));
            if (sf != null) {
                while (copied < cap && !sf.queue.isEmpty()) {
                    byte[] rec = sf.queue.pollFirst();
                    System.arraycopy(rec, 0, out, 4 + copied * ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES,
                        ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES);
                    copied++;
                }
            }
        }
        PlayerOpsCodec.putLe32(out, 0, copied);
        return 4 + copied * ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES;
    }

    /** Head hook on {@code MultiPlayerGameMode.startDestroyBlock(BlockPos, Direction)}. */
    public static void onStartDestroyBlock(Minecraft mc, BlockPos pos, Direction face) {
        if (mc == null || pos == null) {
            return;
        }
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || player.isSpectator()) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer() || !rt.isWorldReadActive()) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (state == null || state.isAir()) {
            return;
        }
        int flags = (player.getAbilities().instabuild ? ClientVfxCodec.CLIENT_BLK_FLAG_CREATIVE : 0)
            | (player.isShiftKeyDown() ? ClientVfxCodec.CLIENT_BLK_FLAG_SNEAKING : 0);
        int faceOrd = face != null ? face.get3DDataValue() : 255;
        Mc264BiomeClimate.pushBlockEvent(
            Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
            Block.getId(state), ClientVfxCodec.CLIENT_BLK_EV_ATTACK_START, faceOrd, flags
        );
    }

    /** Before-invoke hook on {@code LeavesBlock.randomTick} -> {@code ServerLevel.removeBlock} (client builds only). */
    public static void onLeafDecay(BlockState state, ServerLevel level, BlockPos pos) {
        Mc264BiomeClimate.onLeafDecayBeforeRemove(state, level, pos);
    }

    /**
     * After-invoke hook on {@code ClientPacketListener.handleEntityEvent(ClientboundEntityEventPacket)}
     * immediately after {@code PacketUtils.ensureRunningOnSameThread}.
     */
    public static void onClientEntityEvent(ClientPacketListener listener, ClientboundEntityEventPacket packet) {
        if (!Mc264BiomeClimate.isEntityEventsArmed() || listener == null || packet == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer() || !rt.isWorldReadActive()) {
            return;
        }
        ClientLevel level = listener.getLevel();
        if (level == null) {
            return;
        }
        Entity entity = packet.getEntity(level);
        if (entity == null) {
            return;
        }
        Mc264BiomeClimate.pushEntityEvent(
            Mc264Adapter.liveEntityId(entity.getId()),
            packet.getEventId() & 0xFF
        );
    }

    /**
     * After-invoke hook on {@code ClientPacketListener.handleSoundEvent(ClientboundSoundPacket)}
     * immediately after {@code PacketUtils.ensureRunningOnSameThread}.
     */
    public static void onClientSoundEvent(ClientPacketListener listener, ClientboundSoundPacket packet) {
        if (!Mc264BiomeClimate.isSoundEventsArmed() || listener == null || packet == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer() || !rt.isWorldReadActive()) {
            return;
        }
        if (listener.getLevel() == null) {
            return;
        }
        recordClientSound(
            packet.getSound(), packet.getSource(),
            packet.getX(), packet.getY(), packet.getZ(),
            packet.getVolume(), packet.getPitch()
        );
    }

    /**
     * After-invoke hook on {@code ClientPacketListener.handleSoundEntityEvent(ClientboundSoundEntityPacket)}
     * immediately after {@code PacketUtils.ensureRunningOnSameThread}.
     */
    public static void onClientSoundEntityEvent(ClientPacketListener listener, ClientboundSoundEntityPacket packet) {
        if (!Mc264BiomeClimate.isSoundEventsArmed() || listener == null || packet == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer() || !rt.isWorldReadActive()) {
            return;
        }
        ClientLevel level = listener.getLevel();
        if (level == null) {
            return;
        }
        Entity entity = level.getEntity(packet.getId());
        if (entity == null) {
            return;
        }
        recordClientSound(
            packet.getSound(), packet.getSource(),
            entity.getX(), entity.getY(), entity.getZ(),
            packet.getVolume(), packet.getPitch()
        );
    }

    /**
     * Validates and appends one server-sent sound event. Drops null/out-of-range categories,
     * unresolved sound holders, and non-finite coordinates, volume, or pitch.
     */
    static boolean recordClientSound(
        Holder<SoundEvent> sound,
        SoundSource source,
        double x,
        double y,
        double z,
        float volume,
        float pitch
    ) {
        if (source == null
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Float.isFinite(volume) || !Float.isFinite(pitch)) {
            return false;
        }
        int cat = source.ordinal();
        if (cat < 0 || cat >= HudPhaseCodec.SOUND_SOURCE_COUNT) {
            return false;
        }
        long soundHash = hashSoundHolder(sound);
        if (soundHash == 0L) {
            return false;
        }
        Mc264BiomeClimate.pushSoundEvent(soundHash, cat, x, y, z, volume, pitch);
        return true;
    }

    /**
     * Returns {@code xxh64("ns:path", 0)} for a registered or direct {@link SoundEvent} holder,
     * matching {@code Mc264EntityInspect.soundHolderHash} without triggering its static init.
     */
    static long hashSoundHolder(Holder<SoundEvent> holder) {
        if (holder == null) {
            return 0L;
        }
        Optional<ResourceKey<SoundEvent>> key = holder.unwrapKey();
        if (key.isPresent()) {
            Identifier id = key.get().identifier();
            return id != null ? Xxh64.hash(id.toString()) : 0L;
        }
        if (!holder.isBound()) {
            return 0L;
        }
        SoundEvent ev = holder.value();
        return (ev != null && ev.location() != null) ? Xxh64.hash(ev.location().toString()) : 0L;
    }

    // ---- Client-only sync-op dispatcher (400..409, 414..420) ----

    /** Handles client-only {@link ClientVfxCodec} sync calls (no client types in signature). */
    static int handleSyncCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        if (op == ClientVfxCodec.SYNC_OP_PARTICLE_FILTER_CLEAR_SLOT) {
            if (in == null || inLen != 4 || out == null || outCap < 1) {
                return -1;
            }
            clearSlot(PlayerOpsCodec.le32(in, 0));
            out[0] = 1;
            return 1;
        }
        if (ad == null || ad.hostRuntime() == null || ad.hostRuntime().isDedicatedServer()) {
            return -1;
        }
        Minecraft mc = ad.clientInstance();
        return switch (op) {
            case ClientVfxCodec.SYNC_OP_SPAWN_CLIENT_PARTICLE -> syncSpawnClientParticle(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_PARTICLE_FILTER -> syncSetParticleFilter(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_POLL_INTERCEPTED_PARTICLES -> syncPollIntercepted(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_TINT_AT -> syncBlockTintAt(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_CLIENT_DAMAGE_EVENTS -> syncReadDamageEvents(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_CLIENT_BLOCK_EVENTS -> syncReadBlockEvents(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_CLIENT_ENTITY_EVENTS -> syncReadEntityEvents(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_CLIENT_SOUND_EVENTS -> syncReadSoundEvents(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_WEATHER_SUPPRESS -> Mc264WeatherControl.syncSetWeatherSuppress(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_PARTICLE_TINT_RULE -> Mc264WeatherControl.syncSetParticleTintRule(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_CLIENT_PARTICLE_WIND -> Mc264WeatherControl.syncSetClientParticleWind(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_CLIENT_PARTICLE_WIND_FIELD -> Mc264WeatherControl.syncSetClientParticleWindField(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_WORLD_BLOCK_DRAW,
                 ClientVfxCodec.SYNC_OP_BLOCK_SCENE_UPSERT,
                 ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW,
                 ClientVfxCodec.SYNC_OP_BLOCK_SCENE_FREE,
                 ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE -> Mc264BlockScene.handleSyncCall(mc, op, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_WEATHER_LEAN -> Mc264WeatherControl.syncSetWeatherLean(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_BLOCK_TINT_BATCH -> Mc264MimicModels.syncSetBlockTintBatch(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_WORLD_ENTITY_DRAW -> Mc264WorldItemText.syncWorldEntityDraw(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_ENTITY_GLOW_OVERRIDES -> Mc264EntityGlow.syncSetEntityGlowOverrides(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES -> Mc264EntityGlow.syncSetEntityHiddenOverrides(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_SKY_OVERRIDE -> Mc264WeatherControl.syncSetSkyOverride(mc, in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static int syncSpawnClientParticle(
        Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != ClientVfxCodec.SPAWN_CLIENT_PARTICLE_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        if (mc == null || !mc.isSameThread() || mc.level == null
            || spawnedThisTick >= ClientVfxCodec.CLIENT_PARTICLE_MAX_PER_TICK) {
            out[0] = 0;
            return 1;
        }
        long partHash = PlayerOpsCodec.le64(in, 0);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 8));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 16));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        double xd = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 32));
        double yd = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 40));
        double zd = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 48));
        long extra = PlayerOpsCodec.le64(in, 56);
        int flags = PlayerOpsCodec.le32(in, 64);
        int modSlot = PlayerOpsCodec.le32(in, 68);
        if (modSlot < 0 || modSlot >= MAX_MOD_SLOTS || !ClientVfxCodec.isValidClientParticleFlags(flags)
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Double.isFinite(xd) || !Double.isFinite(yd) || !Double.isFinite(zd)) {
            out[0] = 0;
            return 1;
        }
        ParticleOptions opts = resolveParticleOptions(ad, partHash, extra, flags);
        if (opts == null) {
            out[0] = 0;
            return 1;
        }
        boolean overrideLimiter = (flags & ClientVfxCodec.PARTICLE_FLAG_OVERRIDE_LIMITER) != 0;
        boolean alwaysShow = (flags & ClientVfxCodec.PARTICLE_FLAG_ALWAYS_SHOW) != 0;
        boolean windCoupled = (flags & ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED) != 0;
        boolean prev = spawningFromMod;
        spawningFromMod = true;
        if (windCoupled) {
            Mc264WeatherControl.beginWindSpawn(modSlot, ClientVfxCodec.decodeWindScale(extra, flags));
        }
        try {
            mc.level.addParticle(opts, overrideLimiter, alwaysShow, x, y, z, xd, yd, zd);
            spawnedThisTick++;
        } finally {
            if (windCoupled) {
                Mc264WeatherControl.endWindSpawn();
            }
            spawningFromMod = prev;
        }
        out[0] = 1;
        return 1;
    }

    @SuppressWarnings("unchecked")
    private static ParticleOptions resolveParticleOptions(Mc264Adapter ad, long partHash, long extra, int flags) {
        boolean wantItem = (flags & ClientVfxCodec.PARTICLE_FLAG_ITEM) != 0;
        boolean wantBlock = (flags & ClientVfxCodec.PARTICLE_FLAG_BLOCK) != 0;
        ParticleType<?> type = partHash != 0L ? resolveTypeByHash(ad, partHash) : null;
        if (wantItem) {
            if (partHash != 0L && type != ParticleTypes.ITEM) {
                return null;
            }
            Item item = ad.resolveItemByHash(extra);
            if (item == null || item == Items.AIR) {
                return null;
            }
            return new ItemParticleOption(ParticleTypes.ITEM, item);
        }
        if (wantBlock) {
            ParticleType<BlockParticleOption> bt;
            if (partHash == 0L) {
                bt = ParticleTypes.BLOCK;
            } else if (type == ParticleTypes.BLOCK
                || type == ParticleTypes.BLOCK_MARKER
                || type == ParticleTypes.FALLING_DUST
                || type == ParticleTypes.DUST_PILLAR
                || type == ParticleTypes.BLOCK_CRUMBLE
                || type instanceof Mc264BiomeClimate.MarrowBlockParticleType) {
                bt = (ParticleType<BlockParticleOption>) type;
            } else {
                return null;
            }
            BlockState bs = ad.resolveBlockState((int) extra, "spawn_client_particle_block");
            if (bs == null || bs.isAir()) {
                return null;
            }
            return new BlockParticleOption(bt, bs);
        }
        return resolveTypedParticleOptions(type, extra, flags);
    }

    /**
     * Resolves non-item, non-block client particle options. For {@code minecraft:dust}, the high
     * 32 bits of {@code extra} hold an optional raw {@code f32} scale only when
     * {@link ClientVfxCodec#PARTICLE_FLAG_WIND_COUPLED} is clear (otherwise {@code extra} carries
     * the wind scale and dust stays at {@code 1.0f}).
     */
    static ParticleOptions resolveTypedParticleOptions(ParticleType<?> type, long extra, int flags) {
        if (type == null) {
            return null;
        }
        boolean wantTint = (flags & ClientVfxCodec.PARTICLE_FLAG_TINT) != 0;
        boolean windCoupled = (flags & ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED) != 0;
        int dustScaleBits = windCoupled ? 0 : (int) (extra >>> 32);
        if (wantTint) {
            int rgba = (int) extra;
            int argb = ClientVfxCodec.rgbaToArgb(rgba);
            if (type instanceof Mc264BiomeClimate.MarrowColorParticleType ctype) {
                return ColorParticleOption.create(ctype, argb);
            }
            if (type == ParticleTypes.TINTED_LEAVES) {
                return ColorParticleOption.create(ParticleTypes.TINTED_LEAVES, argb);
            }
            if (type == ParticleTypes.ENTITY_EFFECT) {
                return ColorParticleOption.create(ParticleTypes.ENTITY_EFFECT, argb);
            }
            if (type == ParticleTypes.FLASH) {
                return ColorParticleOption.create(ParticleTypes.FLASH, argb);
            }
            if (type == ParticleTypes.DUST) {
                return Mc264Adapter.toParticleOptions(type, rgba, dustScaleBits);
            }
            return null;
        }
        if (type instanceof SimpleParticleType simple) {
            return simple;
        }
        return Mc264Adapter.toParticleOptions(type, (int) extra, dustScaleBits);
    }

    private static int syncSetParticleFilter(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 20 || out == null || outCap < 1) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int mode = in[4] & 0xFF;
        int scope = in[5] & 0xFF;
        int count = PlayerOpsCodec.le16(in, 6);
        int pad = PlayerOpsCodec.le32(in, 8);
        long srcType = PlayerOpsCodec.le64(in, 12);
        if (pad != 0 || count > ClientVfxCodec.FILTER_MAX_HASHES || 20 + count * 8 != inLen) {
            out[0] = 0;
            return 1;
        }
        long[] hashes = new long[count];
        for (int i = 0; i < count; i++) {
            hashes[i] = PlayerOpsCodec.le64(in, 20 + i * 8);
        }
        out[0] = (byte) (setFilter(slot, mode, scope, srcType, hashes) ? 1 : 0);
        return 1;
    }

    private static int syncPollIntercepted(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 8 || out == null || outCap < 4) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 4);
        return pollIntercepted(slot, maxCount, out, outCap);
    }

    private static int syncBlockTintAt(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 24 || out == null || outCap < 5) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int stateId = PlayerOpsCodec.le32(in, 4);
        int x = PlayerOpsCodec.le32(in, 8);
        int y = PlayerOpsCodec.le32(in, 12);
        int z = PlayerOpsCodec.le32(in, 16);
        int tintIdx = in[20] & 0xFF;
        if (in[21] != 0 || in[22] != 0 || in[23] != 0
            || mc == null || !mc.isSameThread() || mc.level == null
            || Mc264Adapter.dimensionId(mc.level) != dim
            || !Mc264BiomeClimate.isChunkLoaded(mc.level, x >> 4, z >> 4)
            || stateId <= 0) {
            out[0] = 0;
            PlayerOpsCodec.putLe32(out, 1, 0);
            return 5;
        }
        BlockState state = Block.stateById(stateId);
        if (state == null || state.isAir()) {
            out[0] = 0;
            PlayerOpsCodec.putLe32(out, 1, 0);
            return 5;
        }
        BlockColors colors = mc.getBlockColors();
        BlockTintSource src = colors != null ? colors.getTintSource(state, tintIdx) : null;
        if (src == null) {
            out[0] = 0;
            PlayerOpsCodec.putLe32(out, 1, 0);
            return 5;
        }
        int color = src.colorInWorld(state, mc.level, new BlockPos(x, y, z));
        out[0] = 1;
        PlayerOpsCodec.putLe32(out, 1, color);
        return 5;
    }

    private static int syncReadDamageEvents(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12 || out == null || outCap < 4) {
            return -1;
        }
        long afterSeq = PlayerOpsCodec.le64(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 8);
        return Mc264BiomeClimate.readDamageEvents(afterSeq, maxCount, out, outCap);
    }

    private static int syncReadBlockEvents(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12 || out == null || outCap < 4) {
            return -1;
        }
        long afterSeq = PlayerOpsCodec.le64(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 8);
        return Mc264BiomeClimate.readBlockEvents(afterSeq, maxCount, out, outCap);
    }

    private static int syncReadEntityEvents(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12 || out == null || outCap < 4) {
            return -1;
        }
        long afterSeq = PlayerOpsCodec.le64(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 8);
        return Mc264BiomeClimate.readEntityEvents(afterSeq, maxCount, out, outCap);
    }

    private static int syncReadSoundEvents(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12 || out == null || outCap < 4) {
            return -1;
        }
        long afterSeq = PlayerOpsCodec.le64(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 8);
        return Mc264BiomeClimate.readSoundEvents(afterSeq, maxCount, out, outCap);
    }

    static long hashOfParticleType(ParticleType<?> type) {
        Long cached = HASH_BY_TYPE.get(type);
        if (cached != null) {
            return cached.longValue();
        }
        Identifier key = BuiltInRegistries.PARTICLE_TYPE.getKey(type);
        if (key == null) {
            return 0L;
        }
        long h = Xxh64.hash(key.toString());
        HASH_BY_TYPE.put(type, Long.valueOf(h));
        return h;
    }

    private static ParticleType<?> resolveTypeByHash(Mc264Adapter ad, long hash) {
        int size = BuiltInRegistries.PARTICLE_TYPE.size();
        long epoch = ad.runtime().packEpoch();
        Map<Long, ParticleType<?>> map = typeByHash;
        if (map == null || cachedRegistrySize != size || cachedPackEpoch != epoch) {
            HashMap<Long, ParticleType<?>> built = new HashMap<>(Math.max(64, size * 2));
            for (ParticleType<?> pt : BuiltInRegistries.PARTICLE_TYPE) {
                Identifier key = BuiltInRegistries.PARTICLE_TYPE.getKey(pt);
                if (key != null) {
                    built.putIfAbsent(Long.valueOf(Xxh64.hash(key.toString())), pt);
                }
            }
            typeByHash = built;
            cachedRegistrySize = size;
            cachedPackEpoch = epoch;
            map = built;
        }
        return map.get(Long.valueOf(hash));
    }
}
