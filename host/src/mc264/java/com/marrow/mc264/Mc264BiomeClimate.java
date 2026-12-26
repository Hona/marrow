package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.EntityAliasCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.MapCodec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.cubemob.AbstractCubeMob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Dedicated-server-safe Minecraft {@code 26.4.1} helper for {@link ClientVfxCodec} common queries
 * ({@code heightmap_y}, {@code biome_climate_at}, {@code entity_visual_meta},
 * {@code item_attribute_modifier}), bounded client damage and block event rings,
 * {@link MarrowBlockParticleType}, and {@code PART_FLAG_CONFIG_GATED} {@code .bcfg} gating.
 *
 * <p>Never imports {@code net.minecraft.client.*}; client-side level/entity/tint access is injected
 * by {@link Mc264ClientParticles#install()} only on non-dedicated hosts.
 */
public final class Mc264BiomeClimate {
    private static final long MAX_BCFG_BYTES = 65_536L;
    private static final double LEAF_DECAY_MAX_DIST_SQ = 64.0 * 64.0;
    private static final long ATTACK_DAMAGE_HASH = Xxh64.hash("minecraft:attack_damage");

    /** Client-side lookup bridge installed only on non-dedicated hosts. */
    interface ClientLookup {
        boolean isClientThread();
        Level clientLevelForDim(int dim);
        Entity clientEntityById(int mcId);
        /** Returns {@code {waterRgb, foliageRgb, grassRgb, dryFoliageRgb}} blended via {@code BiomeColors}, or {@code null}. */
        int[] sampleBlendedBiomeColors(int dim, BlockPos pos);
        /** Returns {@code true} when {@code (dim, x, y, z)} matches the active client level and is within {@code maxDistSq} of the local player. */
        boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq);
    }

    /** Dedicated-server-safe {@link ParticleType} for {@code TBL_PARTICLE} entries with {@code PART_FLAG_BLOCK_STATE}. */
    static final class MarrowBlockParticleType extends ParticleType<BlockParticleOption> {
        private final MapCodec<BlockParticleOption> codec;
        private final StreamCodec<? super RegistryFriendlyByteBuf, BlockParticleOption> streamCodec;

        MarrowBlockParticleType(boolean overrideLimiter) {
            super(overrideLimiter);
            this.codec = BlockParticleOption.codec(this);
            this.streamCodec = BlockParticleOption.streamCodec(this);
        }

        @Override
        public MapCodec<BlockParticleOption> codec() {
            return this.codec;
        }

        @Override
        public StreamCodec<? super RegistryFriendlyByteBuf, BlockParticleOption> streamCodec() {
            return this.streamCodec;
        }
    }

    /** Dedicated-server-safe {@link ParticleType} for {@code TBL_PARTICLE} entries with {@code PART_FLAG_COLORED}. */
    static final class MarrowColorParticleType extends ParticleType<net.minecraft.core.particles.ColorParticleOption> {
        private final MapCodec<net.minecraft.core.particles.ColorParticleOption> codec;
        private final StreamCodec<? super RegistryFriendlyByteBuf, net.minecraft.core.particles.ColorParticleOption> streamCodec;

        MarrowColorParticleType(boolean overrideLimiter) {
            super(overrideLimiter);
            this.codec = net.minecraft.core.particles.ColorParticleOption.codec(this);
            this.streamCodec = net.minecraft.core.particles.ColorParticleOption.streamCodec(this);
        }

        @Override
        public MapCodec<net.minecraft.core.particles.ColorParticleOption> codec() {
            return this.codec;
        }

        @Override
        public StreamCodec<? super RegistryFriendlyByteBuf, net.minecraft.core.particles.ColorParticleOption> streamCodec() {
            return this.streamCodec;
        }
    }

    private static volatile ClientLookup clientLookup;

    // ---- Bounded cursor-based ClientDamageEvent ring (128 entries x 104 B) ----

    private static final Object DMG_LOCK = new Object();
    private static final byte[][] DMG_RING = new byte[ClientVfxCodec.CLIENT_DMG_RING_CAP][];
    private static final long[] DMG_SEQ = new long[ClientVfxCodec.CLIENT_DMG_RING_CAP];
    private static int dmgHead;
    private static int dmgCount;
    private static long dmgNextSeq = 1L;

    // ---- Bounded cursor-based ClientBlockEvent ring (256 entries x 32 B) ----

    private static final Object BLK_LOCK = new Object();
    private static final byte[][] BLK_RING = new byte[ClientVfxCodec.CLIENT_BLK_RING_CAP][];
    private static final long[] BLK_SEQ = new long[ClientVfxCodec.CLIENT_BLK_RING_CAP];
    private static int blkHead;
    private static int blkCount;
    private static long blkNextSeq = 1L;

    // ---- Bounded demand-activated ClientEntityEvent ring (256 entries x 24 B, flat/lazy) ----

    private static final Object ENT_LOCK = new Object();
    private static byte[] entRing;
    private static long[] entSeq;
    private static int entHead;
    private static int entCount;
    private static long entNextSeq = 1L;
    private static volatile int entArmedTicks;

    // ---- Bounded demand-activated ClientSoundEvent ring (256 entries x 56 B, flat/lazy) ----

    private static final Object SND_LOCK = new Object();
    private static byte[] sndRing;
    private static long[] sndSeq;
    private static int sndHead;
    private static int sndCount;
    private static long sndNextSeq = 1L;
    private static volatile int sndArmedTicks;

    private Mc264BiomeClimate() {}

    static void setClientLookup(ClientLookup lookup) {
        clientLookup = lookup;
    }

    /** Returns the client-level entity with {@code mcId} only when called on the client thread. */
    static Entity clientEntityOnClientThread(int mcId) {
        ClientLookup cl = clientLookup;
        if (cl == null || !cl.isClientThread()) {
            return null;
        }
        return cl.clientEntityById(mcId);
    }

    /** Returns the active client level matching {@code dim} only when called on the client thread. */
    static Level clientLevelOnClientThread(int dim) {
        ClientLookup cl = clientLookup;
        if (cl == null || !cl.isClientThread()) {
            return null;
        }
        return cl.clientLevelForDim(dim);
    }

    /** Clears all bounded client event rings while keeping sequence numbers strictly monotonic. */
    static void clearRings() {
        synchronized (DMG_LOCK) {
            for (int i = 0; i < DMG_RING.length; i++) {
                DMG_RING[i] = null;
                DMG_SEQ[i] = 0L;
            }
            dmgHead = 0;
            dmgCount = 0;
        }
        synchronized (BLK_LOCK) {
            for (int i = 0; i < BLK_RING.length; i++) {
                BLK_RING[i] = null;
                BLK_SEQ[i] = 0L;
            }
            blkHead = 0;
            blkCount = 0;
        }
        synchronized (ENT_LOCK) {
            if (entSeq != null) {
                for (int i = 0; i < entSeq.length; i++) {
                    entSeq[i] = 0L;
                }
            }
            entHead = 0;
            entCount = 0;
        }
        synchronized (SND_LOCK) {
            if (sndSeq != null) {
                for (int i = 0; i < sndSeq.length; i++) {
                    sndSeq[i] = 0L;
                }
            }
            sndHead = 0;
            sndCount = 0;
        }
    }

    /** Disarms demand-activated client event rings (called on disconnect or shutdown). */
    static void disarmClientEventRings() {
        synchronized (ENT_LOCK) {
            entArmedTicks = 0;
        }
        synchronized (SND_LOCK) {
            sndArmedTicks = 0;
        }
    }

    /** Steps down demand-activated client event ring TTLs once per client tick. */
    static void tickClientEventRings() {
        if (entArmedTicks > 0) {
            synchronized (ENT_LOCK) {
                if (entArmedTicks > 0) {
                    entArmedTicks--;
                }
            }
        }
        if (sndArmedTicks > 0) {
            synchronized (SND_LOCK) {
                if (sndArmedTicks > 0) {
                    sndArmedTicks--;
                }
            }
        }
    }

    /** Returns {@code true} when a client mod recently read {@code WorldRead.client_entity_events}. */
    static boolean isEntityEventsArmed() {
        return entArmedTicks > 0;
    }

    /** Returns {@code true} when a client mod recently read {@code WorldRead.client_sound_events}. */
    static boolean isSoundEventsArmed() {
        return sndArmedTicks > 0;
    }

    // ---- PART_FLAG_CONFIG_GATED (.bcfg pre-freeze opt-out) ----

    /**
     * Returns {@code true} when {@code <gameDir>/config/<namespace>.bcfg} explicitly sets
     * {@code registerParticles = false} or {@code register_particles = false}.
     */
    static boolean isParticleRegistrationDisabled(Path gameDir, String namespace) {
        if (gameDir == null || namespace == null || namespace.isEmpty() || namespace.length() > 64) {
            return false;
        }
        for (int i = 0; i < namespace.length(); i++) {
            char c = namespace.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
            if (!ok) {
                return false;
            }
        }
        if (".".equals(namespace) || "..".equals(namespace)) {
            return false;
        }
        Path cfg = gameDir.resolve("config").resolve(namespace + ".bcfg");
        try {
            if (!Files.isRegularFile(cfg) || Files.size(cfg) > MAX_BCFG_BYTES) {
                return false;
            }
            String text = Files.readString(cfg, StandardCharsets.UTF_8);
            return bcfgDisablesParticles(text);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    static boolean bcfgDisablesParticles(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        int len = text.length();
        int i = 0;
        boolean disabled = false;
        while (i < len) {
            int nl = text.indexOf('\n', i);
            int end = nl < 0 ? len : nl;
            String line = text.substring(i, end).trim();
            i = nl < 0 ? len : nl + 1;
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//") || line.startsWith(";")) {
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).trim();
            if (!"registerParticles".equals(key) && !"register_particles".equals(key)) {
                continue;
            }
            String val = line.substring(eq + 1).trim();
            int hash = val.indexOf('#');
            if (hash >= 0) {
                val = val.substring(0, hash).trim();
            }
            if (val.length() >= 2 && val.charAt(0) == '"' && val.charAt(val.length() - 1) == '"') {
                val = val.substring(1, val.length() - 1).trim();
            }
            if ("false".equalsIgnoreCase(val)) {
                disabled = true;
            } else if ("true".equalsIgnoreCase(val)) {
                disabled = false;
            }
        }
        return disabled;
    }

    // ---- Common sync-op dispatcher (410..413) ----

    static int handleSyncCall(
        MinecraftServer srv, Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap
    ) {
        return switch (op) {
            case ClientVfxCodec.SYNC_OP_HEIGHTMAP_Y -> syncHeightmapY(srv, ad, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BIOME_CLIMATE_AT -> syncBiomeClimateAt(srv, ad, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_ENTITY_VISUAL_META -> syncEntityVisualMeta(srv, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_ITEM_ATTRIBUTE_MODIFIER -> syncItemAttributeModifier(ad, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_ENTITY_AGE_TICKS -> syncEntityAgeTicks(srv, ad, in, inLen, out, outCap);
            default -> -1;
        };
    }

    /**
     * Returns {@code true} only when chunk {@code (cx, cz)} is genuinely loaded at {@code FULL}
     * status without triggering generation. (In Minecraft {@code 26.4.1},
     * {@code ClientLevel.hasChunk} unconditionally returns {@code true}.)
     */
    static boolean isChunkLoaded(Level lvl, int cx, int cz) {
        if (lvl == null) {
            return false;
        }
        LevelChunk chunk = lvl.getChunkSource().getChunkNow(cx, cz);
        return chunk != null && !chunk.isEmpty();
    }

    /**
     * Resolves an already-loaded, non-empty {@link LevelChunk} on the owning thread without
     * triggering synchronous chunk loading or generation. On the server thread during
     * {@code HOOK_CHUNK_GEN}, returns {@link Mc264Adapter#activeChunkGenTarget()} when
     * {@code (lvl, cx, cz)} matches it (before {@code ChunkStatusTasks.full} publishes it to
     * {@code getChunkNow}).
     */
    static LevelChunk resolveLoadedChunkForRead(Mc264Adapter ad, Level lvl, boolean isClient, int cx, int cz) {
        if (lvl == null) {
            return null;
        }
        if (!isClient && ad != null && lvl instanceof ServerLevel) {
            LevelChunk target = ad.activeChunkGenTarget();
            if (target != null && !target.isEmpty() && target.getLevel() == lvl) {
                ChunkPos tp = target.getPos();
                if (tp.x() == cx && tp.z() == cz) {
                    return target;
                }
            }
        }
        LevelChunk chunk = lvl.getChunkSource().getChunkNow(cx, cz);
        return (chunk != null && !chunk.isEmpty()) ? chunk : null;
    }

    /**
     * Matches {@link Level#getHeight(Heightmap.Types, int, int)} for an already-resolved
     * {@link LevelChunk} without calling {@code hasChunk} or {@code getChunk} (which deadlocks on
     * an in-flight {@code ChunkStatusTasks.full} chunk). {@code ChunkAccess.getHeight} returns
     * {@code getFirstAvailable - 1}, so add {@code 1} to match {@code Level.getHeight}.
     */
    private static int readChunkHeight(
        Level lvl, LevelChunk chunk, boolean isActiveChunkGen, Heightmap.Types type, int x, int z
    ) {
        if (x < -Level.MAX_LEVEL_SIZE || z < -Level.MAX_LEVEL_SIZE
            || x >= Level.MAX_LEVEL_SIZE || z >= Level.MAX_LEVEL_SIZE) {
            return lvl.getSeaLevel() + 1;
        }
        if (isActiveChunkGen && lvl instanceof ServerLevel sl) {
            // Flush any deferred heightmap priming queued by write_chunk_section in this HOOK_CHUNK_GEN.
            Mc264StagedChunkGen.finishFullChunkGen(sl, chunk);
        }
        return chunk.getHeight(type, x & 15, z & 15) + 1;
    }

    private static Level resolveLevelForCaller(MinecraftServer srv, Mc264Adapter ad, int dim, boolean[] isClientOut) {
        if (srv != null && srv.isSameThread() && ad != null) {
            isClientOut[0] = false;
            return ad.levelForDim(dim);
        }
        ClientLookup cl = clientLookup;
        if (cl != null && cl.isClientThread()) {
            isClientOut[0] = true;
            return cl.clientLevelForDim(dim);
        }
        return null;
    }

    private static int syncHeightmapY(
        MinecraftServer srv, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != 16 || out == null || outCap < 5) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int z = PlayerOpsCodec.le32(in, 8);
        int kind = in[12] & 0xFF;
        if (in[13] != 0 || in[14] != 0 || in[15] != 0) {
            out[0] = 0;
            PlayerOpsCodec.putLe32(out, 1, 0);
            return 5;
        }
        Heightmap.Types type = switch (kind) {
            case ClientVfxCodec.HEIGHTMAP_WORLD_SURFACE -> Heightmap.Types.WORLD_SURFACE;
            case ClientVfxCodec.HEIGHTMAP_OCEAN_FLOOR -> Heightmap.Types.OCEAN_FLOOR;
            case ClientVfxCodec.HEIGHTMAP_MOTION_BLOCKING -> Heightmap.Types.MOTION_BLOCKING;
            case ClientVfxCodec.HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES -> Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
            default -> null;
        };
        if (type == null) {
            out[0] = 0;
            PlayerOpsCodec.putLe32(out, 1, 0);
            return 5;
        }
        boolean[] isClient = new boolean[1];
        Level lvl = resolveLevelForCaller(srv, ad, dim, isClient);
        LevelChunk chunk = resolveLoadedChunkForRead(ad, lvl, isClient[0], x >> 4, z >> 4);
        if (chunk == null) {
            out[0] = 0;
            PlayerOpsCodec.putLe32(out, 1, 0);
            return 5;
        }
        boolean isActiveTarget = !isClient[0] && ad != null && chunk == ad.activeChunkGenTarget();
        int y = readChunkHeight(lvl, chunk, isActiveTarget, type, x, z);
        out[0] = 1;
        PlayerOpsCodec.putLe32(out, 1, y);
        return 5;
    }

    private static int syncBiomeClimateAt(
        MinecraftServer srv, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != 16 || out == null || outCap < 1 + ClientVfxCodec.BIOME_CLIMATE_BYTES) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        boolean[] isClient = new boolean[1];
        Level lvl = resolveLevelForCaller(srv, ad, dim, isClient);
        LevelChunk chunk = resolveLoadedChunkForRead(ad, lvl, isClient[0], x >> 4, z >> 4);
        if (chunk == null) {
            out[0] = 0;
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        // In 26.4.1, LevelReader.getBiome delegates straight to ChunkAccess.getBiome(x, y, z)
        // (per-block section palette, no neighbor reads). Read chunk directly so HOOK_CHUNK_GEN
        // never routes through Level.getChunk.
        Holder<Biome> holder = chunk.getBiome(x, y, z);
        if (holder == null || !holder.isBound()) {
            out[0] = 0;
            return 1;
        }
        Biome biome = holder.value();
        int seaLevel = lvl.getSeaLevel();
        Biome.Precipitation p = biome.getPrecipitationAt(pos, seaLevel);
        int precip = switch (p) {
            case RAIN -> ClientVfxCodec.PRECIP_RAIN;
            case SNOW -> ClientVfxCodec.PRECIP_SNOW;
            default -> ClientVfxCodec.PRECIP_NONE;
        };
        int flags = 0;
        if (biome.warmEnoughToRain(pos, seaLevel)) {
            flags |= ClientVfxCodec.CLIMATE_FLAG_WARM_ENOUGH_TO_RAIN;
        }
        if (biome.hasPrecipitation()) {
            flags |= ClientVfxCodec.CLIMATE_FLAG_HAS_PRECIPITATION;
        }
        // Matches Level.isRainingAt(pos) (precipitationAt == RAIN) without calling
        // Level.getHeightmapPos or Level.getBiome, which would deadlock on a promoting chunk.
        boolean isActiveTarget = !isClient[0] && ad != null && chunk == ad.activeChunkGenTarget();
        if (p == Biome.Precipitation.RAIN
            && lvl.isRaining()
            && lvl.canSeeSky(pos)
            && readChunkHeight(lvl, chunk, isActiveTarget, Heightmap.Types.MOTION_BLOCKING, x, z) <= y) {
            flags |= ClientVfxCodec.CLIMATE_FLAG_IS_RAINING_AT;
        }
        if (lvl.canHaveWeather()) {
            flags |= ClientVfxCodec.CLIMATE_FLAG_CAN_HAVE_WEATHER;
        }
        int waterRgb;
        int foliageRgb;
        int grassRgb;
        int dryFoliageRgb;
        int[] blended = null;
        if (isClient[0]) {
            ClientLookup cl = clientLookup;
            if (cl != null) {
                blended = cl.sampleBlendedBiomeColors(dim, pos);
            }
        }
        if (blended != null && blended.length == 4) {
            waterRgb = blended[0];
            foliageRgb = blended[1];
            grassRgb = blended[2];
            dryFoliageRgb = blended[3];
            flags |= ClientVfxCodec.CLIMATE_FLAG_BLENDED_TINTS;
        } else {
            waterRgb = biome.getWaterColor();
            foliageRgb = biome.getFoliageColor();
            grassRgb = biome.getGrassColor(x, z);
            dryFoliageRgb = biome.getDryFoliageColor();
        }
        long biomeHash = holderKeyHash(holder);
        out[0] = 1;
        ClientVfxCodec.encodeBiomeClimate(
            out, 1, precip, flags, biome.getBaseTemperature(), seaLevel,
            waterRgb, foliageRgb, grassRgb, dryFoliageRgb, biomeHash
        );
        return 1 + ClientVfxCodec.BIOME_CLIMATE_BYTES;
    }

    private static int syncEntityVisualMeta(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 8 || out == null || outCap < 1 + ClientVfxCodec.ENTITY_VISUAL_META_BYTES) {
            return -1;
        }
        long eidBits = PlayerOpsCodec.le64(in, 0);
        if (eidBits == 0L) {
            out[0] = 0;
            return 1;
        }
        int mcId = (int) eidBits;
        Entity e = null;
        if (srv != null && srv.isSameThread()) {
            for (ServerLevel sl : srv.getAllLevels()) {
                Entity cand = sl.getEntity(mcId);
                if (cand != null) {
                    e = cand;
                    break;
                }
            }
        } else {
            ClientLookup cl = clientLookup;
            if (cl != null && cl.isClientThread()) {
                e = cl.clientEntityById(mcId);
            }
        }
        if (e == null) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        PlayerOpsCodec.putLe64(out, 1, entityVariantHash(e));
        PlayerOpsCodec.putLe32(out, 9, entityVisualSize(e));
        PlayerOpsCodec.putLe32(out, 13, Mc264EntityInspect.extraEntityFlags(e));
        return 1 + ClientVfxCodec.ENTITY_VISUAL_META_BYTES;
    }

    /**
     * Handles {@link ClientVfxCodec#SYNC_OP_ENTITY_AGE_TICKS} on the owning server or client thread.
     * Note: vanilla {@code 26.4.1} does not sync {@code ItemEntity.age} to the client (only
     * {@code DATA_ITEM} is in {@code SynchedEntityData}), so client reads reflect local
     * {@code ClientLevel} ticks since spawn while server reads are exact.
     */
    static int syncEntityAgeTicks(
        MinecraftServer srv, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != 8 || in.length < 8 || out == null || outCap < 5 || out.length < 5) {
            return -1;
        }
        long eidBits = PlayerOpsCodec.le64(in, 0);
        long gen = eidBits >>> 32;
        int mcId = (int) eidBits;
        if (eidBits == 0L || gen == 0L || mcId == 0) {
            out[0] = 0;
            return 1;
        }
        Entity e = null;
        if (srv != null && srv.isSameThread()) {
            if (ad != null && (gen == 1L || gen == EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
                e = ad.resolveTargetEntity(srv, eidBits, mcId);
            } else if (ad == null && gen == 1L) {
                for (ServerLevel sl : srv.getAllLevels()) {
                    Entity cand = sl.getEntity(mcId);
                    if (cand != null) {
                        e = cand;
                        break;
                    }
                }
            }
        } else if (gen == 1L) {
            if (ad == null || ad.hostRuntime() == null || !ad.hostRuntime().isDedicatedServer()) {
                e = clientEntityOnClientThread(mcId);
            }
        } else if (gen == EntityAliasCodec.TRANSIENT_ENTITY_GEN && ad != null) {
            HostCoreRuntime rt = ad.hostRuntime();
            ClientLookup cl = clientLookup;
            if (rt != null && !rt.isDedicatedServer() && cl != null && cl.isClientThread()) {
                e = ad.resolveClientEntityForGlow(eidBits);
            }
        }
        return encodeEntityAgeTicks(e, out);
    }

    /** Encodes {@code ItemEntity.getAge()} as {@code [1, i32 LE]}, or {@code [0]} when absent/non-item/removed. */
    static int encodeEntityAgeTicks(Entity e, byte[] out) {
        if (!(e instanceof ItemEntity ie) || ie.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        PlayerOpsCodec.putLe32(out, 1, ie.getAge());
        return 5;
    }

    private static int syncItemAttributeModifier(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 24 || out == null || outCap < 9) {
            return -1;
        }
        long itemHash = PlayerOpsCodec.le64(in, 0);
        int metaId = PlayerOpsCodec.le32(in, 8);
        int slot = in[12] & 0xFF;
        long attrHash = PlayerOpsCodec.le64(in, 16);
        if (in[13] != 0 || in[14] != 0 || in[15] != 0
            || ad == null || itemHash == 0L || attrHash == 0L
            || metaId == ComponentInternBridge.META_ID_INVALID
            || (slot >= WearablesCodec.EQUIP_SLOT_COUNT && slot != ClientVfxCodec.ITEM_ATTR_SLOT_ANY)) {
            out[0] = 0;
            return 1;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            out[0] = 0;
            return 1;
        }
        ItemStack stack = ad.buildItemStack(item, itemHash, 1, metaId, "ITEM_ATTR_MOD_META");
        if (stack == null || stack.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        double val = computeItemAttributeModifier(stack, attrHash, slot);
        if (!Double.isFinite(val)) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        PlayerOpsCodec.putLe64(out, 1, Double.doubleToRawLongBits(val));
        return 9;
    }

    // ---- Entity variant, cube-mob size & item attribute helpers ----

    static long holderKeyHash(Holder<?> holder) {
        if (holder == null) {
            return 0L;
        }
        Optional<? extends ResourceKey<?>> key = holder.unwrapKey();
        if (key.isEmpty()) {
            return 0L;
        }
        return Xxh64.hash(key.get().identifier().toString());
    }

    private static long holderComponentHash(Entity e, DataComponentType<? extends Holder<?>> type) {
        Holder<?> h = e.get(type);
        return h != null ? holderKeyHash(h) : 0L;
    }

    private static long enumComponentHash(Entity e, DataComponentType<? extends StringRepresentable> type) {
        StringRepresentable sr = e.get(type);
        if (sr == null) {
            return 0L;
        }
        String name = sr.getSerializedName();
        if (name == null || name.isEmpty()) {
            return 0L;
        }
        return Xxh64.hash(name.indexOf(':') >= 0 ? name : "minecraft:" + name);
    }

    /** Returns {@code xxh64("ns:path", 0)} of {@code e}'s primary synced variant, or {@code 0L}. */
    static long entityVariantHash(Entity e) {
        if (e == null) {
            return 0L;
        }
        long h;
        if ((h = holderComponentHash(e, DataComponents.CHICKEN_VARIANT)) != 0L) return h;
        if ((h = holderComponentHash(e, DataComponents.COW_VARIANT)) != 0L) return h;
        if ((h = holderComponentHash(e, DataComponents.PIG_VARIANT)) != 0L) return h;
        if ((h = holderComponentHash(e, DataComponents.FROG_VARIANT)) != 0L) return h;
        if ((h = holderComponentHash(e, DataComponents.WOLF_VARIANT)) != 0L) return h;
        if ((h = holderComponentHash(e, DataComponents.CAT_VARIANT)) != 0L) return h;
        if ((h = holderComponentHash(e, DataComponents.PAINTING_VARIANT)) != 0L) return h;
        if ((h = holderComponentHash(e, DataComponents.VILLAGER_VARIANT)) != 0L) return h;
        if ((h = holderComponentHash(e, DataComponents.ZOMBIE_NAUTILUS_VARIANT)) != 0L) return h;
        if ((h = enumComponentHash(e, DataComponents.FOX_VARIANT)) != 0L) return h;
        if ((h = enumComponentHash(e, DataComponents.PARROT_VARIANT)) != 0L) return h;
        if ((h = enumComponentHash(e, DataComponents.MOOSHROOM_VARIANT)) != 0L) return h;
        if ((h = enumComponentHash(e, DataComponents.RABBIT_VARIANT)) != 0L) return h;
        if ((h = enumComponentHash(e, DataComponents.HORSE_VARIANT)) != 0L) return h;
        if ((h = enumComponentHash(e, DataComponents.LLAMA_VARIANT)) != 0L) return h;
        if ((h = enumComponentHash(e, DataComponents.AXOLOTL_VARIANT)) != 0L) return h;
        if ((h = enumComponentHash(e, DataComponents.SALMON_SIZE)) != 0L) return h;
        return 0L;
    }

    /** Returns {@link AbstractCubeMob#getSize()} for slimes and magma cubes, else {@code 0}. */
    static int entityVisualSize(Entity e) {
        return e instanceof AbstractCubeMob cm ? cm.getSize() : 0;
    }

    static EquipmentSlot toEquipmentSlot(int slot) {
        return switch (slot) {
            case WearablesCodec.EQUIP_SLOT_MAINHAND -> EquipmentSlot.MAINHAND;
            case WearablesCodec.EQUIP_SLOT_OFFHAND -> EquipmentSlot.OFFHAND;
            case WearablesCodec.EQUIP_SLOT_FEET -> EquipmentSlot.FEET;
            case WearablesCodec.EQUIP_SLOT_LEGS -> EquipmentSlot.LEGS;
            case WearablesCodec.EQUIP_SLOT_CHEST -> EquipmentSlot.CHEST;
            case WearablesCodec.EQUIP_SLOT_HEAD -> EquipmentSlot.HEAD;
            case WearablesCodec.EQUIP_SLOT_BODY -> EquipmentSlot.BODY;
            case WearablesCodec.EQUIP_SLOT_SADDLE -> EquipmentSlot.SADDLE;
            default -> null;
        };
    }

    /**
     * Computes the effective {@code DataComponents.ATTRIBUTE_MODIFIERS} delta (from base {@code 0.0})
     * for {@code attrHash} and {@code slot} ({@code 0..=7} or {@link ClientVfxCodec#ITEM_ATTR_SLOT_ANY}),
     * returning {@link Double#NaN} when no matching entry exists.
     */
    static double computeItemAttributeModifier(ItemStack stack, long attrHash, int slot) {
        if (stack == null || stack.isEmpty() || attrHash == 0L) {
            return Double.NaN;
        }
        ItemAttributeModifiers mods = stack.get(DataComponents.ATTRIBUTE_MODIFIERS);
        if (mods == null || mods.modifiers().isEmpty()) {
            return Double.NaN;
        }
        EquipmentSlot eqSlot = slot == ClientVfxCodec.ITEM_ATTR_SLOT_ANY ? null : toEquipmentSlot(slot);
        if (slot != ClientVfxCodec.ITEM_ATTR_SLOT_ANY && eqSlot == null) {
            return Double.NaN;
        }
        boolean matched = false;
        double addVal = 0.0;
        double multBase = 0.0;
        double multTotal = 1.0;
        Holder<Attribute> matchedHolder = null;
        for (ItemAttributeModifiers.Entry entry : mods.modifiers()) {
            Holder<Attribute> ah = entry.attribute();
            if (holderKeyHash(ah) != attrHash) {
                continue;
            }
            if (eqSlot != null && !entry.slot().test(eqSlot)) {
                continue;
            }
            matched = true;
            matchedHolder = ah;
            AttributeModifier m = entry.modifier();
            switch (m.operation()) {
                case ADD_VALUE -> addVal += m.amount();
                case ADD_MULTIPLIED_BASE -> multBase += m.amount();
                case ADD_MULTIPLIED_TOTAL -> multTotal *= (1.0 + m.amount());
            }
        }
        if (!matched) {
            return Double.NaN;
        }
        if (eqSlot != null && matchedHolder != null) {
            return mods.compute(matchedHolder, 0.0, eqSlot);
        }
        return (addVal + addVal * multBase) * multTotal;
    }

    // ---- Client-side entity damage event hooks (COMMON_HOOKS, dedicated-server safe) ----

    /** Head hook on {@code Entity.hurtClient(DamageSource)}. */
    public static void onEntityHurtClient(Entity target, DamageSource source) {
        recordClientDamage(ClientVfxCodec.CLIENT_DMG_KIND_HURT_CLIENT, target, source);
    }

    /** Head hook on {@code LivingEntity.handleDamageEvent(DamageSource)}. */
    public static void onLivingHandleDamageEvent(LivingEntity target, DamageSource source) {
        recordClientDamage(ClientVfxCodec.CLIENT_DMG_KIND_DAMAGE_EVENT, target, source);
    }

    private static void recordClientDamage(int kind, Entity target, DamageSource source) {
        if (target == null || source == null) {
            return;
        }
        Level lvl = target.level();
        if (lvl == null || !lvl.isClientSide()) {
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
        Entity attacker = source.getEntity();
        Entity direct = source.getDirectEntity();
        int flags = 0;
        if (target instanceof LivingEntity) flags |= ClientVfxCodec.CLIENT_DMG_FLAG_TARGET_LIVING;
        if (target.isAlive()) flags |= ClientVfxCodec.CLIENT_DMG_FLAG_TARGET_ALIVE;
        if (attacker instanceof LivingEntity) flags |= ClientVfxCodec.CLIENT_DMG_FLAG_ATTACKER_LIVING;
        if (source.isDirect()) flags |= ClientVfxCodec.CLIENT_DMG_FLAG_DIRECT;
        if (source.is(DamageTypeTags.IS_PROJECTILE)) flags |= ClientVfxCodec.CLIENT_DMG_FLAG_PROJECTILE;

        ItemStack weapon = source.getWeaponItem();
        if ((weapon == null || weapon.isEmpty()) && attacker instanceof LivingEntity ale) {
            weapon = ale.getMainHandItem();
        }
        long weaponHash = 0L;
        float weaponDmg = 0.0f;
        if (weapon != null && !weapon.isEmpty()) {
            Identifier wid = BuiltInRegistries.ITEM.getKey(weapon.getItem());
            if (wid != null) {
                weaponHash = Xxh64.hash(wid.toString());
            }
            double dmg = computeItemAttributeModifier(weapon, ATTACK_DAMAGE_HASH, WearablesCodec.EQUIP_SLOT_MAINHAND);
            if (!Double.isFinite(dmg)) {
                ItemAttributeModifiers mods = weapon.get(DataComponents.ATTRIBUTE_MODIFIERS);
                if (mods != null) {
                    for (ItemAttributeModifiers.Entry e : mods.modifiers()) {
                        if (e.attribute().equals(Attributes.ATTACK_DAMAGE)) {
                            dmg = e.modifier().amount();
                        }
                    }
                }
            }
            if (Double.isFinite(dmg)) {
                weaponDmg = (float) dmg;
                flags |= ClientVfxCodec.CLIENT_DMG_FLAG_HAS_WEAPON_DMG;
            }
        }
        long targetId = Mc264Adapter.liveEntityId(target.getId());
        long targetTypeHash = ad.entityTypeHash(target.getType());
        long targetVariantHash = entityVariantHash(target);
        long attackerId = attacker != null ? Mc264Adapter.liveEntityId(attacker.getId()) : 0L;
        long directId = direct != null ? Mc264Adapter.liveEntityId(direct.getId()) : 0L;
        long dmgTypeHash = holderKeyHash(source.typeHolder());
        float bbH = target.getBbHeight();
        pushDamageEvent(
            kind, flags, targetId, targetTypeHash, targetVariantHash,
            target.getX(), target.getY(), target.getZ(),
            Float.isFinite(bbH) ? bbH : 0.0f, weaponDmg,
            attackerId, directId, dmgTypeHash, weaponHash
        );
    }

    static long pushDamageEvent(
        int kind,
        int flags,
        long targetId,
        long targetTypeHash,
        long targetVariantHash,
        double tx,
        double ty,
        double tz,
        float bbHeight,
        float weaponDmg,
        long attackerId,
        long directId,
        long dmgTypeHash,
        long weaponHash
    ) {
        byte[] rec = new byte[ClientVfxCodec.CLIENT_DMG_EVENT_BYTES];
        rec[8] = (byte) kind;
        PlayerOpsCodec.putLe32(rec, 12, flags);
        PlayerOpsCodec.putLe64(rec, 16, targetId);
        PlayerOpsCodec.putLe64(rec, 24, targetTypeHash);
        PlayerOpsCodec.putLe64(rec, 32, targetVariantHash);
        PlayerOpsCodec.putLe64(rec, 40, Double.doubleToRawLongBits(Double.isFinite(tx) ? tx : 0.0));
        PlayerOpsCodec.putLe64(rec, 48, Double.doubleToRawLongBits(Double.isFinite(ty) ? ty : 0.0));
        PlayerOpsCodec.putLe64(rec, 56, Double.doubleToRawLongBits(Double.isFinite(tz) ? tz : 0.0));
        PlayerOpsCodec.putLe32(rec, 64, Float.floatToRawIntBits(Float.isFinite(bbHeight) ? bbHeight : 0.0f));
        PlayerOpsCodec.putLe32(rec, 68, Float.floatToRawIntBits(Float.isFinite(weaponDmg) ? weaponDmg : 0.0f));
        PlayerOpsCodec.putLe64(rec, 72, attackerId);
        PlayerOpsCodec.putLe64(rec, 80, directId);
        PlayerOpsCodec.putLe64(rec, 88, dmgTypeHash);
        PlayerOpsCodec.putLe64(rec, 96, weaponHash);
        synchronized (DMG_LOCK) {
            long seq = dmgNextSeq++;
            PlayerOpsCodec.putLe64(rec, 0, seq);
            DMG_RING[dmgHead] = rec;
            DMG_SEQ[dmgHead] = seq;
            dmgHead = (dmgHead + 1) % DMG_RING.length;
            if (dmgCount < DMG_RING.length) {
                dmgCount++;
            }
            return seq;
        }
    }

    static int readDamageEvents(long afterSeq, int maxCount, byte[] out, int outCap) {
        if (out == null || outCap < 4) {
            return -1;
        }
        int cap = Math.min(Math.max(0, maxCount), ClientVfxCodec.CLIENT_DMG_POLL_MAX);
        cap = Math.min(cap, (outCap - 4) / ClientVfxCodec.CLIENT_DMG_EVENT_BYTES);
        int copied = 0;
        synchronized (DMG_LOCK) {
            int start = (dmgHead - dmgCount + DMG_RING.length) % DMG_RING.length;
            for (int i = 0; i < dmgCount && copied < cap; i++) {
                int idx = (start + i) % DMG_RING.length;
                if (Long.compareUnsigned(DMG_SEQ[idx], afterSeq) > 0 && DMG_RING[idx] != null) {
                    System.arraycopy(DMG_RING[idx], 0, out, 4 + copied * ClientVfxCodec.CLIENT_DMG_EVENT_BYTES,
                        ClientVfxCodec.CLIENT_DMG_EVENT_BYTES);
                    copied++;
                }
            }
        }
        PlayerOpsCodec.putLe32(out, 0, copied);
        return 4 + copied * ClientVfxCodec.CLIENT_DMG_EVENT_BYTES;
    }

    // ---- Client-side block event ring (256 entries x 32 B) ----

    /**
     * Called from {@code LeavesBlock.randomTick} right before {@code ServerLevel.removeBlock} on
     * non-dedicated hosts (integrated server). Filters to the active client dimension and within
     * 64 blocks of the local player.
     */
    static void onLeafDecayBeforeRemove(BlockState state, ServerLevel level, BlockPos pos) {
        if (state == null || state.isAir() || level == null || pos == null) {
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
        ClientLookup cl = clientLookup;
        if (cl == null) {
            return;
        }
        int dim = Mc264Adapter.dimensionId(level);
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        if (!cl.isNearLocalPlayer(dim, x, y, z, LEAF_DECAY_MAX_DIST_SQ)) {
            return;
        }
        pushBlockEvent(dim, x, y, z, Block.getId(state), ClientVfxCodec.CLIENT_BLK_EV_LEAF_DECAY, 255, 0);
    }

    static long pushBlockEvent(int dim, int x, int y, int z, int stateId, int kind, int face, int flags) {
        byte[] rec = new byte[ClientVfxCodec.CLIENT_BLK_EVENT_BYTES];
        synchronized (BLK_LOCK) {
            long seq = blkNextSeq++;
            ClientVfxCodec.encodeClientBlockEvent(rec, 0, seq, dim, x, y, z, stateId, kind, face, flags);
            BLK_RING[blkHead] = rec;
            BLK_SEQ[blkHead] = seq;
            blkHead = (blkHead + 1) % BLK_RING.length;
            if (blkCount < BLK_RING.length) {
                blkCount++;
            }
            return seq;
        }
    }

    static int readBlockEvents(long afterSeq, int maxCount, byte[] out, int outCap) {
        if (out == null || outCap < 4) {
            return -1;
        }
        int cap = Math.min(Math.max(0, maxCount), ClientVfxCodec.CLIENT_BLK_POLL_MAX);
        cap = Math.min(cap, (outCap - 4) / ClientVfxCodec.CLIENT_BLK_EVENT_BYTES);
        int copied = 0;
        synchronized (BLK_LOCK) {
            int start = (blkHead - blkCount + BLK_RING.length) % BLK_RING.length;
            for (int i = 0; i < blkCount && copied < cap; i++) {
                int idx = (start + i) % BLK_RING.length;
                if (Long.compareUnsigned(BLK_SEQ[idx], afterSeq) > 0 && BLK_RING[idx] != null) {
                    System.arraycopy(BLK_RING[idx], 0, out, 4 + copied * ClientVfxCodec.CLIENT_BLK_EVENT_BYTES,
                        ClientVfxCodec.CLIENT_BLK_EVENT_BYTES);
                    copied++;
                }
            }
        }
        PlayerOpsCodec.putLe32(out, 0, copied);
        return 4 + copied * ClientVfxCodec.CLIENT_BLK_EVENT_BYTES;
    }

    // ---- Client-side entity status event ring (256 entries x 24 B) ----

    static long pushEntityEvent(long entityId, int eventId) {
        synchronized (ENT_LOCK) {
            if (entRing == null) {
                entRing = new byte[ClientVfxCodec.CLIENT_ENT_RING_CAP * ClientVfxCodec.CLIENT_ENT_EVENT_BYTES];
                entSeq = new long[ClientVfxCodec.CLIENT_ENT_RING_CAP];
            }
            long seq = entNextSeq++;
            int off = entHead * ClientVfxCodec.CLIENT_ENT_EVENT_BYTES;
            ClientVfxCodec.encodeClientEntityEvent(entRing, off, seq, entityId, eventId);
            entSeq[entHead] = seq;
            entHead = (entHead + 1) % ClientVfxCodec.CLIENT_ENT_RING_CAP;
            if (entCount < ClientVfxCodec.CLIENT_ENT_RING_CAP) {
                entCount++;
            }
            return seq;
        }
    }

    static int readEntityEvents(long afterSeq, int maxCount, byte[] out, int outCap) {
        if (out == null || outCap < 4) {
            return -1;
        }
        int cap = Math.min(Math.max(0, maxCount), ClientVfxCodec.CLIENT_ENT_POLL_MAX);
        cap = Math.min(cap, (outCap - 4) / ClientVfxCodec.CLIENT_ENT_EVENT_BYTES);
        int copied = 0;
        synchronized (ENT_LOCK) {
            entArmedTicks = ClientVfxCodec.CLIENT_EVENT_RING_ARM_TICKS;
            if (entRing != null && entCount > 0) {
                int ringCap = ClientVfxCodec.CLIENT_ENT_RING_CAP;
                int start = (entHead - entCount + ringCap) % ringCap;
                for (int i = 0; i < entCount && copied < cap; i++) {
                    int idx = (start + i) % ringCap;
                    if (Long.compareUnsigned(entSeq[idx], afterSeq) > 0) {
                        System.arraycopy(
                            entRing, idx * ClientVfxCodec.CLIENT_ENT_EVENT_BYTES,
                            out, 4 + copied * ClientVfxCodec.CLIENT_ENT_EVENT_BYTES,
                            ClientVfxCodec.CLIENT_ENT_EVENT_BYTES
                        );
                        copied++;
                    }
                }
            }
        }
        PlayerOpsCodec.putLe32(out, 0, copied);
        return 4 + copied * ClientVfxCodec.CLIENT_ENT_EVENT_BYTES;
    }

    // ---- Client-side server-sent sound event ring (256 entries x 56 B) ----

    static long pushSoundEvent(
        long soundHash, int category, double x, double y, double z, float volume, float pitch
    ) {
        synchronized (SND_LOCK) {
            if (sndRing == null) {
                sndRing = new byte[ClientVfxCodec.CLIENT_SND_RING_CAP * ClientVfxCodec.CLIENT_SND_EVENT_BYTES];
                sndSeq = new long[ClientVfxCodec.CLIENT_SND_RING_CAP];
            }
            long seq = sndNextSeq++;
            int off = sndHead * ClientVfxCodec.CLIENT_SND_EVENT_BYTES;
            ClientVfxCodec.encodeClientSoundEvent(sndRing, off, seq, soundHash, category, x, y, z, volume, pitch);
            sndSeq[sndHead] = seq;
            sndHead = (sndHead + 1) % ClientVfxCodec.CLIENT_SND_RING_CAP;
            if (sndCount < ClientVfxCodec.CLIENT_SND_RING_CAP) {
                sndCount++;
            }
            return seq;
        }
    }

    static int readSoundEvents(long afterSeq, int maxCount, byte[] out, int outCap) {
        if (out == null || outCap < 4) {
            return -1;
        }
        int cap = Math.min(Math.max(0, maxCount), ClientVfxCodec.CLIENT_SND_POLL_MAX);
        cap = Math.min(cap, (outCap - 4) / ClientVfxCodec.CLIENT_SND_EVENT_BYTES);
        int copied = 0;
        synchronized (SND_LOCK) {
            sndArmedTicks = ClientVfxCodec.CLIENT_EVENT_RING_ARM_TICKS;
            if (sndRing != null && sndCount > 0) {
                int ringCap = ClientVfxCodec.CLIENT_SND_RING_CAP;
                int start = (sndHead - sndCount + ringCap) % ringCap;
                for (int i = 0; i < sndCount && copied < cap; i++) {
                    int idx = (start + i) % ringCap;
                    if (Long.compareUnsigned(sndSeq[idx], afterSeq) > 0) {
                        System.arraycopy(
                            sndRing, idx * ClientVfxCodec.CLIENT_SND_EVENT_BYTES,
                            out, 4 + copied * ClientVfxCodec.CLIENT_SND_EVENT_BYTES,
                            ClientVfxCodec.CLIENT_SND_EVENT_BYTES
                        );
                        copied++;
                    }
                }
            }
        }
        PlayerOpsCodec.putLe32(out, 0, copied);
        return 4 + copied * ClientVfxCodec.CLIENT_SND_EVENT_BYTES;
    }
}
