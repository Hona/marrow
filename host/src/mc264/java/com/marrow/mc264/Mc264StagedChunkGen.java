package com.marrow.mc264;

import com.marrow.hostcore.ChunkIngestQueue;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WorldGenCodec;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.storage.loot.LootTable;

/**
 * Staged {@code HOOK_CHUNK_DECORATE} ({@code RAW_GENERATION} and {@code TOP_LAYER_MODIFICATION}),
 * batched {@link LevelChunkSection} writer, deferred {@link Heightmap#primeHeightmaps},
 * server-thread {@code PoiManager} consistency sync, unloaded-chunk column sampling,
 * and {@link ChunkAccess#getAllReferences()} structure-reference queries.
 */
public final class Mc264StagedChunkGen {
    private static final int MAX_PENDING_POI_COLUMNS = 8192;

    /** Per-thread active {@code HOOK_CHUNK_DECORATE} context. */
    static final class ActiveStage {
        final ServerLevel level;
        final int dim;
        final WorldGenRegion region;
        final ChunkAccess center;
        final int stage;
        final Set<ChunkAccess> modified = Collections.newSetFromMap(new IdentityHashMap<>());

        ActiveStage(ServerLevel level, int dim, WorldGenRegion region, ChunkAccess center, int stage) {
            this.level = level;
            this.dim = dim;
            this.region = region;
            this.center = center;
            this.stage = stage;
        }
    }

    private static final ThreadLocal<ActiveStage> ACTIVE_STAGE = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> FULL_CHUNK_MODIFIED = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ConcurrentHashMap<ChunkIngestQueue.ColumnKey, Set<Integer>> PENDING_POI =
        new ConcurrentHashMap<>();

    static final int MAX_PENDING_BIOME_CHUNKS = 8192;
    static final int MAX_BIOME_RESEND_BATCH_CHUNKS = 64;
    static final int MAX_BIOME_RESEND_BATCH_BYTES = 1_048_576;

    private static final Object BIOME_RESEND_LOCK = new Object();
    private static final LinkedHashMap<Integer, LongLinkedOpenHashSet> PENDING_BIOME_RESEND =
        new LinkedHashMap<>();
    private static int pendingBiomeResendTotal;
    private static volatile boolean hasPendingBiomeResend;
    private static volatile BiomeHashIndex biomeHashCache;

    private record BiomeHashIndex(
        WeakReference<Registry<Biome>> registry,
        int size,
        Long2ObjectOpenHashMap<Holder.Reference<Biome>> byHash
    ) {}

    private Mc264StagedChunkGen() {}

    /** Returns the calling thread's active {@code HOOK_CHUNK_DECORATE} context, or {@code null}. */
    static ActiveStage active() {
        return ACTIVE_STAGE.get();
    }

    /** Returns {@code true} when the calling thread is inside {@code HOOK_CHUNK_DECORATE} or {@code HOOK_CHUNK_GEN}. */
    static boolean isInChunkGen(Mc264Adapter ad) {
        return ACTIVE_STAGE.get() != null || (ad != null && ad.activeChunkGenTarget() != null);
    }

    /**
     * Head hook on {@code MinecraftServer.prepareLevels()}: publishes block facts, registries,
     * world seed, and per-dimension {@code WorldInfo} on the server thread before worker threads
     * begin {@code ChunkStatusTasks.generateFeatures}.
     */
    public static void onBeforePrepareLevels(MinecraftServer srv) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || srv == null || !srv.isSameThread()) return;
        ad.ensureWorldGenMetaPublished(srv, srv.overworld());
    }

    /**
     * Redirect hook on {@code ChunkGenerator.applyBiomeDecoration} inside
     * {@code ChunkStatusTasks.generateFeatures}: dispatches {@code CHUNK_STAGE_RAW_GEN} before
     * vanilla decoration and {@code CHUNK_STAGE_TOP_LAYER} immediately after (before
     * {@code Blender.generateBorderTicks}, lighting, and initial mob spawns).
     */
    public static void onGenerateFeaturesApplyBiomeDecoration(
        ChunkGenerator generator,
        WorldGenLevel worldGenLevel,
        ChunkAccess chunk,
        StructureManager structureManager
    ) {
        dispatchStage(worldGenLevel, chunk, WorldGenCodec.CHUNK_STAGE_RAW_GEN);
        generator.applyBiomeDecoration(worldGenLevel, chunk, structureManager);
        dispatchStage(worldGenLevel, chunk, WorldGenCodec.CHUNK_STAGE_TOP_LAYER);
    }

    private static void dispatchStage(WorldGenLevel worldGenLevel, ChunkAccess chunk, int stage) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || worldGenLevel == null || chunk == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isShutdown() || !rt.isInitialized()) return;
        if ((rt.activeHooksMask() & HostAbi.HOOK_CHUNK_DECORATE) == 0L) return;
        ChunkPos pos = chunk.getPos();
        if (SharedConstants.debugVoidTerrain(pos)) return;
        if (ACTIVE_STAGE.get() != null) return;

        ServerLevel sl = worldGenLevel.getLevel();
        if (sl == null) return;
        WorldGenRegion region = worldGenLevel instanceof WorldGenRegion wgr ? wgr : null;
        int dim = Mc264Adapter.dimensionId(sl);
        MinecraftServer srv = sl.getServer();
        boolean onServerThread = srv != null && srv.isSameThread();
        if (onServerThread) {
            ad.ensureWorldGenMetaPublished(srv, sl);
        }

        ActiveStage ctx = new ActiveStage(sl, dim, region, chunk, stage);
        ACTIVE_STAGE.set(ctx);
        try {
            rt.dispatchChunkDecorate(dim, pos.x(), pos.z(), stage, onServerThread);
        } finally {
            ACTIVE_STAGE.remove();
            for (ChunkAccess mod : ctx.modified) {
                primeHeightmapsFor(mod, stage);
            }
        }
    }

    /** Called in {@code Mc264Adapter.runChunkGen}'s {@code finally} block to prime heightmaps once. */
    static void finishFullChunkGen(ServerLevel sl, LevelChunk chunk) {
        if (Boolean.TRUE.equals(FULL_CHUNK_MODIFIED.get())) {
            FULL_CHUNK_MODIFIED.set(Boolean.FALSE);
            if (chunk != null && !chunk.isEmpty()) {
                primeHeightmapsFor(chunk, WorldGenCodec.CHUNK_STAGE_FULL);
            }
        }
    }

    static void primeHeightmapsFor(ChunkAccess chunk, int stage) {
        if (chunk == null) return;
        EnumSet<Heightmap.Types> types = EnumSet.noneOf(Heightmap.Types.class);
        ChunkStatus status = chunk.getPersistedStatus();
        if (status != null) {
            types.addAll(status.heightmapsAfter());
        }
        for (Map.Entry<Heightmap.Types, Heightmap> e : chunk.getHeightmaps()) {
            types.add(e.getKey());
        }
        if (stage == WorldGenCodec.CHUNK_STAGE_RAW_GEN || stage == WorldGenCodec.CHUNK_STAGE_TOP_LAYER) {
            types.add(Heightmap.Types.WORLD_SURFACE_WG);
            types.add(Heightmap.Types.OCEAN_FLOOR_WG);
            types.add(Heightmap.Types.WORLD_SURFACE);
            types.add(Heightmap.Types.OCEAN_FLOOR);
            types.add(Heightmap.Types.MOTION_BLOCKING);
            types.add(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES);
        } else if (types.isEmpty()) {
            types.add(Heightmap.Types.WORLD_SURFACE);
            types.add(Heightmap.Types.OCEAN_FLOOR);
            types.add(Heightmap.Types.MOTION_BLOCKING);
            types.add(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES);
        }
        Heightmap.primeHeightmaps(chunk, types);
    }

    /** Dispatches {@link WorldGenCodec} synchronous host calls ({@code 700..799}). */
    static int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter ad,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        return switch (op) {
            case WorldGenCodec.SYNC_OP_WRITE_CHUNK_SECTION -> syncWriteChunkSection(ad, in, inLen, out, outCap);
            case WorldGenCodec.SYNC_OP_SAMPLE_GEN_COLUMNS -> syncSampleGenColumns(ad, in, inLen, out, outCap);
            case WorldGenCodec.SYNC_OP_CHUNK_STRUCTURE_REFS -> syncChunkStructureRefs(ad, in, inLen, out, outCap);
            case WorldGenCodec.SYNC_OP_SET_WORLD_SPAWN -> Mc264WorldSpawn.syncSetWorldSpawn(srv, ad, in, inLen, out, outCap);
            case WorldGenCodec.SYNC_OP_READ_STAGED_BLOCKS -> syncReadStagedBlocks(in, inLen, out, outCap);
            case WorldGenCodec.SYNC_OP_STAGED_SET_LOOT_TABLE -> syncStagedSetLootTable(ad, in, inLen, out, outCap);
            case WorldGenCodec.SYNC_OP_SET_SPAWNER_ENTITY -> Mc264SpawnerOps.syncSetSpawnerEntity(ad, in, inLen, out, outCap);
            case WorldGenCodec.SYNC_OP_SET_BIOME -> syncSetBiome(srv, ad, in, inLen, out, outCap);
            case WorldGenCodec.SYNC_OP_SET_SIGN_TEXT -> Mc264SignOps.syncSetSignText(srv, ad, in, inLen, out, outCap);
            case WorldGenCodec.SYNC_OP_STRUCTURES_AT -> syncStructuresAt(srv, ad, in, inLen, out, outCap);
            default -> -1;
        };
    }

    static ServerLevel resolveLevel(Mc264Adapter ad, int dim) {
        ActiveStage st = ACTIVE_STAGE.get();
        if (st != null && st.dim == dim) return st.level;
        return ad != null ? ad.levelForDim(dim) : null;
    }

    /** Resolves a chunk for non-blocking read (active stage/region, active {@code HOOK_CHUNK_GEN}, or loaded). */
    static ChunkAccess resolveReadableChunk(Mc264Adapter ad, ServerLevel lvl, int cx, int cz) {
        if (lvl == null) return null;
        ActiveStage st = ACTIVE_STAGE.get();
        if (st != null) {
            if (st.level != lvl) return null;
            ChunkPos cp = st.center.getPos();
            if (cp.x() == cx && cp.z() == cz) return st.center;
            if (st.region != null && st.region.hasChunk(cx, cz)) {
                return st.region.getChunk(cx, cz);
            }
            return null;
        }
        MinecraftServer srv = lvl.getServer();
        if (srv == null || !srv.isSameThread()) return null;
        if (ad != null) {
            LevelChunk target = ad.activeChunkGenTarget();
            if (target != null && target.getLevel() == lvl) {
                ChunkPos tp = target.getPos();
                if (tp.x() == cx && tp.z() == cz) return target;
            }
        }
        LevelChunk loaded = lvl.getChunkSource().getChunkNow(cx, cz);
        return (loaded != null && !loaded.isEmpty()) ? loaded : null;
    }

    /** Resolves a chunk allowed for direct chunk-gen writes (center chunk or writable {@code WorldGenRegion} neighbor). */
    static ChunkAccess resolveWritableChunk(Mc264Adapter ad, ServerLevel lvl, int cx, int cz) {
        if (lvl == null) return null;
        ActiveStage st = ACTIVE_STAGE.get();
        if (st != null) {
            if (st.level != lvl) return null;
            ChunkPos cp = st.center.getPos();
            if (cp.x() == cx && cp.z() == cz) return st.center;
            if (st.region != null && st.region.hasChunk(cx, cz)
                && Math.abs(cx - cp.x()) <= 1 && Math.abs(cz - cp.z()) <= 1
                && st.region.ensureCanWrite(new BlockPos(cx << 4, lvl.getMinY(), cz << 4))) {
                return st.region.getChunk(cx, cz);
            }
            return null;
        }
        if (ad == null) return null;
        MinecraftServer srv = lvl.getServer();
        if (srv == null || !srv.isSameThread()) return null;
        LevelChunk target = ad.activeChunkGenTarget();
        if (target != null && target.getLevel() == lvl) {
            ChunkPos tp = target.getPos();
            if (tp.x() == cx && tp.z() == cz) return target;
        }
        return null;
    }

    /** Returns the {@link BlockEntity} at {@code pos}, creating it immediately for {@link EntityBlock} states on {@code ProtoChunk}. */
    static BlockEntity getOrCreateBlockEntity(ChunkAccess chunk, BlockPos pos) {
        if (chunk == null || pos == null) return null;
        if (chunk instanceof LevelChunk lc) {
            return lc.getBlockEntity(pos, LevelChunk.EntityCreationType.IMMEDIATE);
        }
        BlockEntity be = chunk.getBlockEntity(pos);
        if (be != null && !be.isRemoved()) return be;
        BlockState state = chunk.getBlockState(pos);
        if (state.hasBlockEntity() && state.getBlock() instanceof EntityBlock eb) {
            BlockEntity created = eb.newBlockEntity(pos, state);
            if (created != null) {
                chunk.setBlockEntity(created);
                return created;
            }
        }
        return null;
    }

    /** Maps {@link WorldGenCodec}{@code .HEIGHTMAP_*} ordinal to {@link Heightmap.Types}, or {@code null}. */
    static Heightmap.Types heightmapType(int kind) {
        return switch (kind) {
            case WorldGenCodec.HEIGHTMAP_WORLD_SURFACE -> Heightmap.Types.WORLD_SURFACE;
            case WorldGenCodec.HEIGHTMAP_OCEAN_FLOOR -> Heightmap.Types.OCEAN_FLOOR;
            case WorldGenCodec.HEIGHTMAP_MOTION_BLOCKING -> Heightmap.Types.MOTION_BLOCKING;
            case WorldGenCodec.HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES -> Heightmap.Types.MOTION_BLOCKING_NO_LEAVES;
            case WorldGenCodec.HEIGHTMAP_WORLD_SURFACE_WG -> Heightmap.Types.WORLD_SURFACE_WG;
            case WorldGenCodec.HEIGHTMAP_OCEAN_FLOOR_WG -> Heightmap.Types.OCEAN_FLOOR_WG;
            default -> null;
        };
    }

    private static int syncWriteChunkSection(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1) return -1;
        out[0] = 0;
        int minLen = WorldGenCodec.WRITE_CHUNK_SECTION_HDR_BYTES + WorldGenCodec.WRITE_CHUNK_SECTION_INDICES_BYTES;
        if (ad == null || in == null || inLen < minLen) return -1;
        int dim = PlayerOpsCodec.le32(in, 0);
        int cx = PlayerOpsCodec.le32(in, 4);
        int cz = PlayerOpsCodec.le32(in, 8);
        int secY = PlayerOpsCodec.le32(in, 12);
        int flags = PlayerOpsCodec.le32(in, 16);
        int palLen = PlayerOpsCodec.le32(in, 20);
        if ((flags & ~WorldGenCodec.SEC_FLAGS_MASK) != 0
            || palLen < 0 || palLen > WorldGenCodec.CHUNK_SECTION_MAX_PALETTE
            || minLen + palLen * 4 != inLen) {
            return -1;
        }
        ServerLevel lvl = resolveLevel(ad, dim);
        if (lvl == null) return 1;
        ChunkAccess chunk = resolveWritableChunk(ad, lvl, cx, cz);
        if (chunk == null) return 1;
        int secIdx = chunk.getSectionIndexFromSectionY(secY);
        LevelChunkSection[] sections = chunk.getSections();
        if (secIdx < 0 || secIdx >= sections.length) return 1;
        LevelChunkSection section = sections[secIdx];
        if (section == null) return 1;

        // Resolve the entire palette upfront so invalid state IDs fail closed without partial writes.
        BlockState[] palette = new BlockState[palLen];
        for (int p = 0; p < palLen; p++) {
            int sid = PlayerOpsCodec.le32(in, WorldGenCodec.WRITE_CHUNK_SECTION_HDR_BYTES + p * 4);
            BlockState bs = ad.resolveBlockState(sid, "write_chunk_sections");
            if (bs == null) return 1;
            palette[p] = bs;
        }
        int idxBase = WorldGenCodec.WRITE_CHUNK_SECTION_HDR_BYTES + palLen * 4;
        for (int i = 0; i < WorldGenCodec.CHUNK_SECTION_VOL; i++) {
            int at = idxBase + (i << 1);
            int idx = (in[at] & 0xFF) | ((in[at + 1] & 0xFF) << 8);
            if (idx != WorldGenCodec.CHUNK_SECTION_UNCHANGED && idx >= palLen) {
                return -1;
            }
        }

        int baseX = cx << 4;
        int baseY = secY << 4;
        int baseZ = cz << 4;
        ActiveStage st = ACTIVE_STAGE.get();
        boolean notifyClients = st == null && chunk instanceof LevelChunk && ad.activeChunkGenNotifyClients();
        boolean changedAny = false;
        BlockPos.MutableBlockPos mpos = null;

        for (int i = 0; i < WorldGenCodec.CHUNK_SECTION_VOL; i++) {
            int at = idxBase + (i << 1);
            int idx = (in[at] & 0xFF) | ((in[at + 1] & 0xFF) << 8);
            if (idx == WorldGenCodec.CHUNK_SECTION_UNCHANGED) continue;
            BlockState next = palette[idx];
            int lx = i & 15;
            int lz = (i >>> 4) & 15;
            int ly = i >>> 8;
            BlockState prev = section.setBlockState(lx, ly, lz, next, false);
            if (prev == next) continue;
            changedAny = true;
            if (prev.hasBlockEntity() || next.hasBlockEntity()) {
                BlockPos pos = new BlockPos(baseX + lx, baseY + ly, baseZ + lz);
                updateBlockEntity(chunk, pos, prev, next);
            }
            if (notifyClients) {
                if (mpos == null) mpos = new BlockPos.MutableBlockPos();
                mpos.set(baseX + lx, baseY + ly, baseZ + lz);
                lvl.getChunkSource().blockChanged(mpos);
            }
        }

        if (changedAny) {
            chunk.markUnsaved();
            int stage = st != null ? st.stage : WorldGenCodec.CHUNK_STAGE_FULL;
            if ((flags & WorldGenCodec.SEC_FLAG_PRIME_HEIGHTMAPS_NOW) != 0) {
                primeHeightmapsFor(chunk, stage);
                if (st != null) st.modified.remove(chunk);
            } else if (st != null) {
                st.modified.add(chunk);
            } else {
                FULL_CHUNK_MODIFIED.set(Boolean.TRUE);
            }
        }

        if ((flags & WorldGenCodec.SEC_FLAG_SYNC_POI) != 0) {
            MinecraftServer srv = lvl.getServer();
            if (st == null && chunk instanceof LevelChunk && srv != null && srv.isSameThread()) {
                lvl.getPoiManager().checkConsistencyWithBlocks(SectionPos.of(cx, secY, cz), section);
            } else {
                enqueuePendingPoi(ad, Mc264Adapter.dimensionId(lvl), cx, cz, secY);
            }
        }

        out[0] = 1;
        return 1;
    }

    @SuppressWarnings("deprecation") // BlockEntity.setBlockState is Mojang's internal hook for chunk-section writers.
    private static void updateBlockEntity(ChunkAccess chunk, BlockPos pos, BlockState prev, BlockState next) {
        if (prev.hasBlockEntity() && (!next.hasBlockEntity() || !prev.is(next.getBlock()))) {
            chunk.removeBlockEntity(pos);
        }
        if (next.hasBlockEntity() && next.getBlock() instanceof EntityBlock eb) {
            BlockEntity existing = chunk instanceof LevelChunk lc
                ? lc.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK)
                : chunk.getBlockEntity(pos);
            if (existing != null && !existing.isRemoved() && existing.getType().isValid(next)) {
                existing.setBlockState(next);
            } else {
                if (existing != null) chunk.removeBlockEntity(pos);
                BlockEntity created = eb.newBlockEntity(pos, next);
                if (created != null) {
                    chunk.setBlockEntity(created);
                }
            }
        }
    }

    private static int syncSampleGenColumns(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (ad == null || in == null || inLen < WorldGenCodec.GEN_SAMPLE_REQ_HDR_BYTES) return -1;
        int dim = PlayerOpsCodec.le32(in, 0);
        int kind = in[4] & 0xFF;
        int flags = in[5] & 0xFF;
        int count = (in[6] & 0xFF) | ((in[7] & 0xFF) << 8);
        Heightmap.Types hmType = heightmapType(kind);
        if (hmType == null || (flags & ~WorldGenCodec.GEN_SAMPLE_FLAGS_MASK) != 0
            || count > WorldGenCodec.GEN_SAMPLE_MAX_COLUMNS
            || WorldGenCodec.GEN_SAMPLE_REQ_HDR_BYTES + count * 8 != inLen) {
            return -1;
        }
        if (count == 0) return 0;
        int needOut = count * WorldGenCodec.GEN_COLUMN_SAMPLE_BYTES;
        if (out == null || outCap < needOut) return -1;
        ServerLevel lvl = resolveLevel(ad, dim);
        if (lvl == null) return 0;
        ServerChunkCache cs = lvl.getChunkSource();
        ChunkGenerator gen = cs.getGenerator();
        RandomState rs = cs.randomState();
        int seaLevel = gen.getSeaLevel();
        boolean skipHeight = (flags & WorldGenCodec.GEN_SAMPLE_FLAG_SKIP_HEIGHT) != 0;
        boolean skipBiome = (flags & WorldGenCodec.GEN_SAMPLE_FLAG_SKIP_BIOME) != 0;
        boolean occupied = (flags & WorldGenCodec.GEN_SAMPLE_FLAG_OCCUPIED) != 0;
        NoiseBiomeResolver resolver = skipBiome ? null : gen.getBiomeSource().createCachingResolver(rs);
        Registry<Biome> biomeReg = skipBiome ? null : lvl.registryAccess().lookup(Registries.BIOME).orElse(null);

        for (int i = 0; i < count; i++) {
            int inAt = WorldGenCodec.GEN_SAMPLE_REQ_HDR_BYTES + i * 8;
            int x = PlayerOpsCodec.le32(in, inAt);
            int z = PlayerOpsCodec.le32(in, inAt + 4);
            int h;
            if (skipHeight) {
                h = seaLevel;
            } else if (occupied) {
                h = gen.getFirstOccupiedHeight(x, z, hmType, lvl, rs);
            } else {
                h = gen.getFirstFreeHeight(x, z, hmType, lvl, rs);
            }
            long biomeHash = 0L;
            if (resolver != null) {
                Holder<Biome> holder = resolver.getNoiseBiome(x >> 2, h >> 2, z >> 2);
                if (holder != null) {
                    Optional<ResourceKey<Biome>> keyOpt = holder.unwrapKey();
                    if (keyOpt.isPresent()) {
                        biomeHash = Xxh64.hash(keyOpt.get().identifier().toString());
                    } else if (biomeReg != null) {
                        Identifier id = biomeReg.getKey(holder.value());
                        if (id != null) biomeHash = Xxh64.hash(id.toString());
                    }
                }
            }
            int outAt = i * WorldGenCodec.GEN_COLUMN_SAMPLE_BYTES;
            PlayerOpsCodec.putLe32(out, outAt, h);
            PlayerOpsCodec.putLe32(out, outAt + 4, seaLevel);
            PlayerOpsCodec.putLe64(out, outAt + 8, biomeHash);
        }
        return needOut;
    }

    private static int syncChunkStructureRefs(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (ad == null || in == null || inLen != WorldGenCodec.CHUNK_STRUCTURE_REFS_REQ_BYTES
            || out == null || outCap < 4) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int cx = PlayerOpsCodec.le32(in, 4);
        int cz = PlayerOpsCodec.le32(in, 8);
        int reqMax = PlayerOpsCodec.le32(in, 12);
        int fit = (outCap - 4) / 8;
        int maxOut = Math.min(Math.min(Math.max(0, reqMax), WorldGenCodec.CHUNK_STRUCTURE_REFS_MAX), fit);
        if (maxOut == 0) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        ServerLevel lvl = resolveLevel(ad, dim);
        ChunkAccess chunk = resolveReadableChunk(ad, lvl, cx, cz);
        if (chunk == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        Map<Structure, LongSet> refs = chunk.getAllReferences();
        if (refs == null || refs.isEmpty()) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        Registry<Structure> reg = lvl.registryAccess().lookup(Registries.STRUCTURE).orElse(null);
        if (reg == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        long[] hashes = new long[refs.size()];
        int n = 0;
        for (Map.Entry<Structure, LongSet> e : refs.entrySet()) {
            LongSet set = e.getValue();
            if (set == null || set.isEmpty()) continue;
            Identifier id = reg.getKey(e.getKey());
            if (id != null) {
                hashes[n++] = Xxh64.hash(id.toString());
            }
        }
        if (n == 0) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        for (int i = 0; i < n; i++) hashes[i] ^= Long.MIN_VALUE;
        Arrays.sort(hashes, 0, n);
        for (int i = 0; i < n; i++) hashes[i] ^= Long.MIN_VALUE;
        int written = 0;
        for (int i = 0; i < n && written < maxOut; i++) {
            if (i > 0 && hashes[i] == hashes[i - 1]) continue;
            PlayerOpsCodec.putLe64(out, 4 + written * 8, hashes[i]);
            written++;
        }
        PlayerOpsCodec.putLe32(out, 0, written);
        return 4 + written * 8;
    }

    private record StructureHit(
        long idHash,
        int minX,
        int minY,
        int minZ,
        int maxX,
        int maxY,
        int maxZ
    ) {
        int compareTo(long oHash, int oMinX, int oMinY, int oMinZ, int oMaxX, int oMaxY, int oMaxZ) {
            int c = Long.compareUnsigned(idHash, oHash);
            if (c != 0) return c;
            c = Integer.compare(minX, oMinX);
            if (c != 0) return c;
            c = Integer.compare(minY, oMinY);
            if (c != 0) return c;
            c = Integer.compare(minZ, oMinZ);
            if (c != 0) return c;
            c = Integer.compare(maxX, oMaxX);
            if (c != 0) return c;
            c = Integer.compare(maxY, oMaxY);
            if (c != 0) return c;
            return Integer.compare(maxZ, oMaxZ);
        }
    }

    /**
     * Resolves a referenced {@link StructureStart} chunk without blocking, adding tickets, or
     * scheduling chunk generation. Returns {@code null} when the chunk is not already present at
     * {@link ChunkStatus#STRUCTURE_STARTS} or later.
     */
    static ChunkAccess resolveStructureStartChunk(Mc264Adapter ad, ServerLevel lvl, int cx, int cz) {
        if (lvl == null || cx == Integer.MIN_VALUE || cz == Integer.MIN_VALUE || !ChunkPos.isValid(cx, cz)) {
            return null;
        }
        ActiveStage st = ACTIVE_STAGE.get();
        if (st != null) {
            if (st.level != lvl) return null;
            ChunkPos cp = st.center.getPos();
            ChunkAccess ca = null;
            if (cp.x() == cx && cp.z() == cz) {
                ca = st.center;
            } else if (st.region != null && st.region.hasChunk(cx, cz)) {
                ca = st.region.getChunk(cx, cz);
            }
            if (ca == null) return null;
            ChunkStatus status = ca.getPersistedStatus();
            return (status != null && status.isOrAfter(ChunkStatus.STRUCTURE_STARTS)) ? ca : null;
        }
        MinecraftServer srv = lvl.getServer();
        if (srv == null || !srv.isSameThread()) return null;
        if (ad != null) {
            LevelChunk target = ad.activeChunkGenTarget();
            if (target != null && !target.isEmpty() && target.getLevel() == lvl) {
                ChunkPos tp = target.getPos();
                if (tp.x() == cx && tp.z() == cz) return target;
            }
        }
        ServerChunkCache cs = lvl.getChunkSource();
        if (cs == null) return null;
        LevelChunk loaded = cs.getChunkNow(cx, cz);
        if (loaded != null && !loaded.isEmpty()) return loaded;
        if (cs.chunkMap != null) {
            ChunkHolder holder = cs.chunkMap.getUpdatingChunkIfPresent(ChunkPos.pack(cx, cz));
            if (holder != null) {
                ChunkAccess partial = holder.getChunkIfPresent(ChunkStatus.STRUCTURE_STARTS);
                if (partial instanceof LevelChunk lc && lc.isEmpty()) return null;
                return partial;
            }
        }
        return null;
    }

    /**
     * Mirrors {@link StructureManager#structureHasPieceAt(int, int, int, StructureStart)} without
     * requiring a {@link StructureManager} instance or allocating a {@link BlockPos}.
     */
    static boolean structureHasPieceAt(List<StructurePiece> pieces, int x, int y, int z) {
        if (pieces == null || pieces.isEmpty()) return false;
        for (int i = 0, n = pieces.size(); i < n; i++) {
            StructurePiece piece = pieces.get(i);
            if (piece == null) continue;
            BoundingBox pbb = piece.getBoundingBox();
            if (pbb != null && pbb.isInside(x, y, z)) return true;
        }
        return false;
    }

    /**
     * Inserts a candidate hit into the sorted, deduplicated top-{@code maxOut} slice {@code hits[0..len)}.
     * Returns the updated length.
     */
    private static int insertSortedStructureHit(
        StructureHit[] hits,
        int len,
        int maxOut,
        long idHash,
        BoundingBox bb
    ) {
        int minX = bb.minX();
        int minY = bb.minY();
        int minZ = bb.minZ();
        int maxX = bb.maxX();
        int maxY = bb.maxY();
        int maxZ = bb.maxZ();
        int lo = 0;
        int hi = len;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            int cmp = hits[mid].compareTo(idHash, minX, minY, minZ, maxX, maxY, maxZ);
            if (cmp == 0) return len;
            if (cmp < 0) {
                lo = mid + 1;
            } else {
                hi = mid;
            }
        }
        if (lo >= maxOut) return len;
        int newLen = Math.min(len + 1, maxOut);
        if (newLen - 1 > lo) {
            System.arraycopy(hits, lo, hits, lo + 1, newLen - 1 - lo);
        }
        hits[lo] = new StructureHit(idHash, minX, minY, minZ, maxX, maxY, maxZ);
        return newLen;
    }

    /**
     * Handles {@link WorldGenCodec#SYNC_OP_STRUCTURES_AT} ({@code WorldRead.structures_at}).
     * Server-only, read-only, and strictly non-blocking: never calls
     * {@link StructureManager#fillStartsForStructure} or {@code getChunk(..., STRUCTURE_STARTS)}.
     */
    private static int syncStructuresAt(
        MinecraftServer srv,
        Mc264Adapter ad,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != WorldGenCodec.STRUCTURES_AT_REQ_BYTES || in.length < inLen
            || out == null || outCap < 4 || out.length < 4) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        int flags = PlayerOpsCodec.le32(in, 16);
        long reqMax = Integer.toUnsignedLong(PlayerOpsCodec.le32(in, 20));
        if ((flags & ~WorldGenCodec.STRUCTURES_AT_FLAGS_MASK) != 0) {
            return -1;
        }
        PlayerOpsCodec.putLe32(out, 0, 0);
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return 4;
        }
        ActiveStage st = ACTIVE_STAGE.get();
        if (st == null && (srv == null || !srv.isSameThread())) {
            return 4;
        }
        int effOutCap = Math.min(outCap, out.length);
        int fit = (effOutCap - 4) / WorldGenCodec.STRUCTURE_AT_BYTES;
        int maxOut = (int) Math.min(Math.min(reqMax, WorldGenCodec.STRUCTURES_AT_MAX), fit);
        if (maxOut == 0) {
            return 4;
        }
        int cx = SectionPos.blockToSectionCoord(x);
        int cz = SectionPos.blockToSectionCoord(z);
        if (!ChunkPos.isValid(cx, cz)) {
            return 4;
        }
        ServerLevel lvl = resolveLevel(ad, dim);
        if (lvl == null) {
            return 4;
        }
        if (st != null) {
            if (st.level != lvl) return 4;
        } else {
            MinecraftServer lvlSrv = lvl.getServer();
            if (lvlSrv == null || !lvlSrv.isSameThread() || lvl.getChunkSource() == null) {
                return 4;
            }
        }
        ChunkAccess chunk = resolveReadableChunk(ad, lvl, cx, cz);
        if (chunk == null) {
            return 4;
        }
        ChunkStatus qStatus = chunk.getPersistedStatus();
        if (qStatus == null || !qStatus.isOrAfter(ChunkStatus.STRUCTURE_REFERENCES)) {
            return 4;
        }
        Map<Structure, LongSet> refs = chunk.getAllReferences();
        if (refs == null || refs.isEmpty()) {
            return 4;
        }
        RegistryAccess ra = lvl.registryAccess();
        Registry<Structure> reg = ra != null ? ra.lookup(Registries.STRUCTURE).orElse(null) : null;
        if (reg == null) {
            return 4;
        }
        boolean piecesOnly = (flags & WorldGenCodec.STRUCTURES_AT_FLAG_PIECES) != 0;
        StructureHit[] hits = null;
        int hitCount = 0;
        for (Map.Entry<Structure, LongSet> e : refs.entrySet()) {
            Structure structure = e.getKey();
            LongSet set = e.getValue();
            if (structure == null || set == null || set.isEmpty()) continue;
            Identifier id = reg.getKey(structure);
            if (id == null) continue;
            boolean hashed = false;
            long idHash = 0L;
            LongIterator it = set.iterator();
            while (it.hasNext()) {
                long packed = it.nextLong();
                int scx = ChunkPos.getX(packed);
                int scz = ChunkPos.getZ(packed);
                ChunkAccess startChunk = (scx == cx && scz == cz)
                    ? chunk
                    : resolveStructureStartChunk(ad, lvl, scx, scz);
                if (startChunk == null) continue;
                StructureStart start = startChunk.getStartForStructure(structure);
                if (start == null) continue;
                List<StructurePiece> startPieces = start.getPieces();
                if (startPieces == null || startPieces.isEmpty()) continue;
                if (piecesOnly && !structureHasPieceAt(startPieces, x, y, z)) continue;
                BoundingBox bb = start.getBoundingBox();
                if (bb == null) continue;
                if (!piecesOnly && !bb.isInside(x, y, z)) continue;
                if (!hashed) {
                    idHash = Xxh64.hash(id.toString());
                    hashed = true;
                }
                if (hits == null) {
                    hits = new StructureHit[maxOut];
                }
                hitCount = insertSortedStructureHit(hits, hitCount, maxOut, idHash, bb);
            }
        }
        if (hitCount == 0) {
            return 4;
        }
        for (int i = 0; i < hitCount; i++) {
            StructureHit h = hits[i];
            int at = 4 + i * WorldGenCodec.STRUCTURE_AT_BYTES;
            PlayerOpsCodec.putLe64(out, at, h.idHash());
            PlayerOpsCodec.putLe32(out, at + 8, h.minX());
            PlayerOpsCodec.putLe32(out, at + 12, h.minY());
            PlayerOpsCodec.putLe32(out, at + 16, h.minZ());
            PlayerOpsCodec.putLe32(out, at + 20, h.maxX());
            PlayerOpsCodec.putLe32(out, at + 24, h.maxY());
            PlayerOpsCodec.putLe32(out, at + 28, h.maxZ());
        }
        PlayerOpsCodec.putLe32(out, 0, hitCount);
        return 4 + hitCount * WorldGenCodec.STRUCTURE_AT_BYTES;
    }

    private static int syncReadStagedBlocks(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WorldGenCodec.READ_STAGED_BLOCKS_REQ_BYTES || out == null) return -1;
        int dim = PlayerOpsCodec.le32(in, 0);
        int x0 = PlayerOpsCodec.le32(in, 4);
        int y0 = PlayerOpsCodec.le32(in, 8);
        int z0 = PlayerOpsCodec.le32(in, 12);
        long sx = Integer.toUnsignedLong(PlayerOpsCodec.le32(in, 16));
        long sy = Integer.toUnsignedLong(PlayerOpsCodec.le32(in, 20));
        long sz = Integer.toUnsignedLong(PlayerOpsCodec.le32(in, 24));
        if (sx == 0L || sy == 0L || sz == 0L) return 0;
        long xz = sx * sz;
        if (xz > WorldGenCodec.STAGED_READ_MAX_CELLS / sy) return -1;
        int vol = (int) (xz * sy);
        int need = vol * 4;
        if (outCap < need) return -1;

        ActiveStage st = ACTIVE_STAGE.get();
        if (st == null || st.dim != dim) {
            Arrays.fill(out, 0, need, (byte) 0xFF);
            return need;
        }
        int minY = st.level.getMinY();
        int maxYExcl = minY + st.level.getHeight();
        ChunkPos centerPos = st.center.getPos();
        int isx = (int) sx;
        int isy = (int) sy;
        int isz = (int) sz;

        // Fast path: single-chunk box (the common 16x16x16 section read).
        int cx0 = x0 >> 4;
        int cz0 = z0 >> 4;
        if (((x0 + isx - 1) >> 4) == cx0 && ((z0 + isz - 1) >> 4) == cz0) {
            ChunkAccess chunk = lookupStageChunk(st, centerPos, cx0, cz0);
            if (chunk == null) {
                Arrays.fill(out, 0, need, (byte) 0xFF);
                return need;
            }
            LevelChunkSection[] secs = chunk.getSections();
            int outAt = 0;
            int lastSecY = Integer.MIN_VALUE;
            LevelChunkSection sec = null;
            for (int dy = 0; dy < isy; dy++) {
                int wy = y0 + dy;
                if (wy < minY || wy >= maxYExcl) {
                    int rowBytes = isx * isz * 4;
                    Arrays.fill(out, outAt, outAt + rowBytes, (byte) 0xFF);
                    outAt += rowBytes;
                    continue;
                }
                int secY = wy >> 4;
                if (secY != lastSecY) {
                    lastSecY = secY;
                    int si = chunk.getSectionIndexFromSectionY(secY);
                    sec = (si >= 0 && si < secs.length) ? secs[si] : null;
                }
                if (sec == null) {
                    int rowBytes = isx * isz * 4;
                    Arrays.fill(out, outAt, outAt + rowBytes, (byte) 0xFF);
                    outAt += rowBytes;
                    continue;
                }
                if (sec.hasOnlyAir()) {
                    int rowBytes = isx * isz * 4;
                    Arrays.fill(out, outAt, outAt + rowBytes, (byte) 0);
                    outAt += rowBytes;
                    continue;
                }
                int ly = wy & 15;
                for (int dz = 0; dz < isz; dz++) {
                    int lz = (z0 + dz) & 15;
                    for (int dx = 0; dx < isx; dx++) {
                        int lx = (x0 + dx) & 15;
                        int sid = Block.getId(sec.getBlockState(lx, ly, lz));
                        PlayerOpsCodec.putLe32(out, outAt, sid);
                        outAt += 4;
                    }
                }
            }
            return need;
        }

        // General multi-chunk box spanning the WorldGenRegion halo.
        int outAt = 0;
        int cachedCx = Integer.MIN_VALUE;
        int cachedCz = Integer.MIN_VALUE;
        ChunkAccess cachedChunk = null;
        for (int dy = 0; dy < isy; dy++) {
            int wy = y0 + dy;
            boolean yOk = wy >= minY && wy < maxYExcl;
            for (int dz = 0; dz < isz; dz++) {
                int wz = z0 + dz;
                int cz = wz >> 4;
                for (int dx = 0; dx < isx; dx++) {
                    if (!yOk) {
                        PlayerOpsCodec.putLe32(out, outAt, WorldGenCodec.BLOCK_UNLOADED);
                        outAt += 4;
                        continue;
                    }
                    int wx = x0 + dx;
                    int cx = wx >> 4;
                    if (cx != cachedCx || cz != cachedCz) {
                        cachedCx = cx;
                        cachedCz = cz;
                        cachedChunk = lookupStageChunk(st, centerPos, cx, cz);
                    }
                    if (cachedChunk == null) {
                        PlayerOpsCodec.putLe32(out, outAt, WorldGenCodec.BLOCK_UNLOADED);
                    } else {
                        int si = cachedChunk.getSectionIndexFromSectionY(wy >> 4);
                        LevelChunkSection[] secs = cachedChunk.getSections();
                        LevelChunkSection sec = (si >= 0 && si < secs.length) ? secs[si] : null;
                        int sid = sec == null ? WorldGenCodec.BLOCK_UNLOADED
                            : Block.getId(sec.getBlockState(wx & 15, wy & 15, wz & 15));
                        PlayerOpsCodec.putLe32(out, outAt, sid);
                    }
                    outAt += 4;
                }
            }
        }
        return need;
    }

    private static ChunkAccess lookupStageChunk(ActiveStage st, ChunkPos centerPos, int cx, int cz) {
        if (cx == centerPos.x() && cz == centerPos.z()) return st.center;
        if (st.region != null && st.region.hasChunk(cx, cz)) return st.region.getChunk(cx, cz);
        return null;
    }

    private static int syncStagedSetLootTable(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1) return -1;
        out[0] = 0;
        if (ad == null || in == null || inLen < CombatEntityCodec.SET_CONTAINER_LOOT_TABLE_HDR_BYTES) return -1;
        int dim = PlayerOpsCodec.le32(in, 8);
        int x = PlayerOpsCodec.le32(in, 12);
        int y = PlayerOpsCodec.le32(in, 16);
        int z = PlayerOpsCodec.le32(in, 20);
        long seed = PlayerOpsCodec.le64(in, 24);
        int slen = PlayerOpsCodec.le32(in, 32);
        if (slen < 0 || slen > CombatEntityCodec.LOOT_TABLE_ID_MAX_BYTES
            || CombatEntityCodec.SET_CONTAINER_LOOT_TABLE_HDR_BYTES + slen != inLen) {
            return -1;
        }
        ResourceKey<LootTable> key = null;
        if (slen > 0) {
            String raw = new String(in, 36, slen, StandardCharsets.UTF_8);
            Identifier id = Identifier.tryParse(raw);
            if (id == null) return 1;
            key = ResourceKey.create(Registries.LOOT_TABLE, id);
        }
        ServerLevel lvl = resolveLevel(ad, dim);
        if (lvl == null) return 1;
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) return 1;
        ChunkAccess chunk = resolveWritableChunk(ad, lvl, x >> 4, z >> 4);
        if (chunk == null) return 1;
        BlockEntity be = getOrCreateBlockEntity(chunk, pos);
        if (!(be instanceof RandomizableContainer rc)) {
            // Non-container target is a handled no-op.
            out[0] = 1;
            return 1;
        }
        if (key == null) {
            rc.setLootTable(null, 0L);
        } else if (seed == 0L) {
            rc.setLootTable(key, RandomSource.create().nextLong());
        } else {
            rc.setLootTable(key, seed);
        }
        chunk.markUnsaved();
        out[0] = 1;
        return 1;
    }

    private static void enqueuePendingPoi(Mc264Adapter ad, int dim, int cx, int cz, int secY) {
        ChunkIngestQueue.ColumnKey ck = new ChunkIngestQueue.ColumnKey(dim, cx, cz);
        if (!PENDING_POI.containsKey(ck) && PENDING_POI.size() >= MAX_PENDING_POI_COLUMNS) {
            return;
        }
        PENDING_POI.computeIfAbsent(ck, k -> ConcurrentHashMap.newKeySet()).add(Integer.valueOf(secY));
        if (ad != null) ad.markDeferredChunkGenTracked();
    }

    static boolean hasPendingPoi() {
        return !PENDING_POI.isEmpty();
    }

    /** Flushes pending {@code SEC_FLAG_SYNC_POI} sections for {@code chunk} on the server thread. */
    static void flushPendingPoiForChunk(ServerLevel sl, LevelChunk chunk) {
        if (PENDING_POI.isEmpty() || sl == null || chunk == null || chunk.isEmpty()) return;
        ChunkPos cp = chunk.getPos();
        ChunkIngestQueue.ColumnKey ck = new ChunkIngestQueue.ColumnKey(Mc264Adapter.dimensionId(sl), cp.x(), cp.z());
        Set<Integer> secYs = PENDING_POI.remove(ck);
        if (secYs == null || secYs.isEmpty()) return;
        LevelChunkSection[] secs = chunk.getSections();
        for (Integer syObj : secYs) {
            int sy = syObj.intValue();
            int si = chunk.getSectionIndexFromSectionY(sy);
            if (si >= 0 && si < secs.length && secs[si] != null) {
                sl.getPoiManager().checkConsistencyWithBlocks(SectionPos.of(cp.x(), sy, cp.z()), secs[si]);
            }
        }
    }

    /** Drains pending {@code SEC_FLAG_SYNC_POI} sections whose target chunks are now loaded. */
    static void drainPendingPoi(Mc264Adapter ad) {
        if (PENDING_POI.isEmpty() || ad == null) return;
        ArrayList<ChunkIngestQueue.ColumnKey> keys = new ArrayList<>(PENDING_POI.keySet());
        for (ChunkIngestQueue.ColumnKey ck : keys) {
            ServerLevel lvl = ad.levelForDim(ck.dim());
            if (lvl == null) continue;
            LevelChunk chunk = lvl.getChunkSource().getChunkNow(ck.cx(), ck.cz());
            if (chunk == null || chunk.isEmpty()) continue;
            flushPendingPoiForChunk(lvl, chunk);
        }
    }

    /**
     * Resolves {@code biomeHash} ({@code xxh64("ns:path", 0)}) against {@code biomeReg},
     * failing closed ({@code null}) on {@code 0}, missing registry, unknown ID, or unbound holder.
     */
    static Holder.Reference<Biome> resolveBiomeByHash(Registry<Biome> biomeReg, long biomeHash) {
        if (biomeReg == null || biomeHash == 0L) {
            return null;
        }
        int size = biomeReg.size();
        BiomeHashIndex idx = biomeHashCache;
        if (idx == null || idx.registry().get() != biomeReg || idx.size() != size) {
            Long2ObjectOpenHashMap<Holder.Reference<Biome>> map = new Long2ObjectOpenHashMap<>(Math.max(16, size * 2));
            for (Identifier id : biomeReg.keySet()) {
                if (id == null) continue;
                Optional<Holder.Reference<Biome>> refOpt = biomeReg.get(id);
                if (refOpt.isEmpty()) continue;
                Holder.Reference<Biome> ref = refOpt.get();
                if (!ref.isBound()) continue;
                long h = Xxh64.hash(id.toString());
                if (h != 0L) {
                    map.putIfAbsent(h, ref);
                }
            }
            idx = new BiomeHashIndex(new WeakReference<>(biomeReg), size, map);
            biomeHashCache = idx;
        }
        Holder.Reference<Biome> holder = idx.byHash().get(biomeHash);
        return (holder != null && holder.isBound()) ? holder : null;
    }

    /**
     * Sets the single per-block biome at section-relative {@code (lx, ly, lz)} ({@code 0..15}) in
     * {@code section} (Minecraft {@code 26.4.1} stores {@code 16x16x16} biomes per section via
     * {@code Strategy.createForBiomes}, {@code bitsPerAxis = 4}). Returns {@code true} only when
     * the stored holder changed.
     */
    static boolean setSectionBiome(LevelChunkSection section, int lx, int ly, int lz, Holder.Reference<Biome> target) {
        PalettedContainerRO<Holder<Biome>> biomes = section.getBiomes();
        if (biomes == null || target == null) {
            return false;
        }
        Holder<Biome> cur = biomes.get(lx, ly, lz);
        if (cur != null && (cur == target || cur.is(target.key()))) {
            return false;
        }
        if (biomes instanceof PalettedContainer<Holder<Biome>> mutable) {
            mutable.set(lx, ly, lz, target);
        } else {
            section.fillBiome(new BiomeResolver() {
                @Override
                public Holder<Biome> getBiome(int bx, int by, int bz) {
                    return (bx == lx && by == ly && bz == lz) ? target : biomes.get(bx, by, bz);
                }

                @Override
                public PalettedContainer<Holder<Biome>> fillSection(
                    PalettedContainerRO<Holder<Biome>> existing, int originX, int originY, int originZ
                ) {
                    PalettedContainer<Holder<Biome>> copy = existing.copy();
                    copy.set(lx, ly, lz, target);
                    return copy;
                }
            }, 0, 0, 0);
        }
        return true;
    }

    /**
     * Handles {@link WorldGenCodec#SYNC_OP_SET_BIOME} ({@code WorldWrite.set_biome}).
     * Server-thread only, never triggers synchronous chunk loading, safe on
     * {@link Mc264Adapter#activeChunkGenTarget()} without sending packets mid-generation, and
     * coalesces dirty chunks for end-of-tick {@link #flushPendingBiomeResends}.
     */
    static int syncSetBiome(
        MinecraftServer srv,
        Mc264Adapter ad,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != WorldGenCodec.SET_BIOME_REQ_BYTES || in.length < inLen
            || out == null || outCap < WorldGenCodec.SET_BIOME_RESP_BYTES
            || out.length < WorldGenCodec.SET_BIOME_RESP_BYTES) {
            return -1;
        }
        out[0] = 0;
        PlayerOpsCodec.putLe32(out, 1, 0);
        if (srv == null || ad == null || !srv.isSameThread()) {
            return WorldGenCodec.SET_BIOME_RESP_BYTES;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        long biomeHash = PlayerOpsCodec.le64(in, 16);
        if (biomeHash == 0L
            || x < -Level.MAX_LEVEL_SIZE || x >= Level.MAX_LEVEL_SIZE
            || z < -Level.MAX_LEVEL_SIZE || z >= Level.MAX_LEVEL_SIZE) {
            return WorldGenCodec.SET_BIOME_RESP_BYTES;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null || !lvl.isInsideBuildHeight(y)) {
            return WorldGenCodec.SET_BIOME_RESP_BYTES;
        }
        int cx = x >> 4;
        int cz = z >> 4;
        if (!ChunkPos.isValid(cx, cz)) {
            return WorldGenCodec.SET_BIOME_RESP_BYTES;
        }
        LevelChunk chunk = null;
        boolean isActiveTarget = false;
        LevelChunk activeTarget = ad.activeChunkGenTarget();
        if (activeTarget != null && !activeTarget.isEmpty() && activeTarget.getLevel() == lvl) {
            ChunkPos tp = activeTarget.getPos();
            if (tp.x() == cx && tp.z() == cz) {
                chunk = activeTarget;
                isActiveTarget = true;
            }
        }
        if (chunk == null) {
            ServerChunkCache cs = lvl.getChunkSource();
            if (cs == null) {
                return WorldGenCodec.SET_BIOME_RESP_BYTES;
            }
            LevelChunk loaded = cs.getChunkNow(cx, cz);
            if (loaded == null || loaded.isEmpty()) {
                return WorldGenCodec.SET_BIOME_RESP_BYTES;
            }
            chunk = loaded;
        }
        RegistryAccess regAccess = lvl.registryAccess();
        if (regAccess == null) {
            return WorldGenCodec.SET_BIOME_RESP_BYTES;
        }
        Registry<Biome> biomeReg = regAccess.lookup(Registries.BIOME).orElse(null);
        Holder.Reference<Biome> holder = resolveBiomeByHash(biomeReg, biomeHash);
        if (holder == null) {
            return WorldGenCodec.SET_BIOME_RESP_BYTES;
        }
        int rawId = biomeReg.getId(holder.value());
        if (rawId < 0) {
            return WorldGenCodec.SET_BIOME_RESP_BYTES;
        }
        int secIdx = chunk.getSectionIndex(y);
        LevelChunkSection[] sections = chunk.getSections();
        if (secIdx < 0 || secIdx >= sections.length) {
            return WorldGenCodec.SET_BIOME_RESP_BYTES;
        }
        LevelChunkSection section = sections[secIdx];
        if (section == null || section.getBiomes() == null) {
            return WorldGenCodec.SET_BIOME_RESP_BYTES;
        }
        int lx = SectionPos.sectionRelative(x);
        int ly = SectionPos.sectionRelative(y);
        int lz = SectionPos.sectionRelative(z);
        if (setSectionBiome(section, lx, ly, lz, holder)) {
            chunk.markUnsaved();
            if (!isActiveTarget || ad.activeChunkGenNotifyClients()) {
                enqueuePendingBiomeResend(ad, srv, dim, cx, cz);
            }
        }
        out[0] = 1;
        PlayerOpsCodec.putLe32(out, 1, rawId);
        return WorldGenCodec.SET_BIOME_RESP_BYTES;
    }

    private static void enqueuePendingBiomeResend(Mc264Adapter ad, MinecraftServer srv, int dim, int cx, int cz) {
        long packed = ChunkPos.pack(cx, cz);
        Integer dimKey = Integer.valueOf(dim);
        synchronized (BIOME_RESEND_LOCK) {
            LongLinkedOpenHashSet set = PENDING_BIOME_RESEND.get(dimKey);
            if (set != null && set.contains(packed)) {
                return;
            }
            if (pendingBiomeResendTotal < MAX_PENDING_BIOME_CHUNKS) {
                if (set == null) {
                    set = new LongLinkedOpenHashSet();
                    PENDING_BIOME_RESEND.put(dimKey, set);
                }
                if (set.add(packed)) {
                    pendingBiomeResendTotal++;
                    hasPendingBiomeResend = true;
                }
                return;
            }
            if (ad == null || ad.activeChunkGenTarget() != null) {
                return;
            }
        }
        // Outside HOOK_CHUNK_GEN, flush the full batch before adding so no client update is dropped.
        flushPendingBiomeResends(ad, srv);
        synchronized (BIOME_RESEND_LOCK) {
            if (pendingBiomeResendTotal >= MAX_PENDING_BIOME_CHUNKS) {
                return;
            }
            LongLinkedOpenHashSet set = PENDING_BIOME_RESEND.computeIfAbsent(
                dimKey, ignored -> new LongLinkedOpenHashSet());
            if (set.add(packed)) {
                pendingBiomeResendTotal++;
                hasPendingBiomeResend = true;
            }
        }
    }

    private static long estimateChunkBiomeBytes(LevelChunk chunk) {
        long total = 16L;
        for (LevelChunkSection sec : chunk.getSections()) {
            if (sec == null) continue;
            PalettedContainerRO<Holder<Biome>> biomes = sec.getBiomes();
            if (biomes != null) {
                total += biomes.getSerializedSize();
            }
        }
        return total;
    }

    /** Returns the number of distinct dirty chunk columns awaiting biome resend. */
    static int pendingBiomeResendCount() {
        synchronized (BIOME_RESEND_LOCK) {
            return pendingBiomeResendTotal;
        }
    }

    /**
     * Flushes coalesced dirty biome chunks per dimension via {@code ChunkMap.resendBiomesForChunks}
     * on the server thread (never mid-{@code HOOK_CHUNK_GEN}, never loading unloaded chunks).
     * Splits batches at {@link #MAX_BIOME_RESEND_BATCH_CHUNKS} and {@link #MAX_BIOME_RESEND_BATCH_BYTES}
     * to stay well below the {@code ClientboundChunksBiomesPacket} wire size limit.
     */
    static void flushPendingBiomeResends(Mc264Adapter ad, MinecraftServer srv) {
        if (!hasPendingBiomeResend || ad == null || srv == null || !srv.isSameThread()) {
            return;
        }
        if (ad.activeChunkGenTarget() != null) {
            return;
        }
        LinkedHashMap<Integer, long[]> snapshot;
        synchronized (BIOME_RESEND_LOCK) {
            if (PENDING_BIOME_RESEND.isEmpty()) {
                pendingBiomeResendTotal = 0;
                hasPendingBiomeResend = false;
                return;
            }
            snapshot = new LinkedHashMap<>(PENDING_BIOME_RESEND.size());
            for (Map.Entry<Integer, LongLinkedOpenHashSet> e : PENDING_BIOME_RESEND.entrySet()) {
                snapshot.put(e.getKey(), e.getValue().toLongArray());
            }
            PENDING_BIOME_RESEND.clear();
            pendingBiomeResendTotal = 0;
            hasPendingBiomeResend = false;
        }
        for (Map.Entry<Integer, long[]> e : snapshot.entrySet()) {
            ServerLevel lvl = ad.levelForDim(e.getKey().intValue());
            if (lvl == null) continue;
            ServerChunkCache cs = lvl.getChunkSource();
            if (cs == null || cs.chunkMap == null) continue;
            long[] coords = e.getValue();
            int initCap = Math.min(coords.length, MAX_BIOME_RESEND_BATCH_CHUNKS);
            ArrayList<ChunkAccess> batch = new ArrayList<>(initCap);
            long batchBytes = 0L;
            for (long packed : coords) {
                LevelChunk chunk = cs.getChunkNow(ChunkPos.getX(packed), ChunkPos.getZ(packed));
                if (chunk == null || chunk.isEmpty()) continue;
                long chunkBytes = estimateChunkBiomeBytes(chunk);
                if (!batch.isEmpty()
                    && (batch.size() >= MAX_BIOME_RESEND_BATCH_CHUNKS
                        || batchBytes + chunkBytes > MAX_BIOME_RESEND_BATCH_BYTES)) {
                    cs.chunkMap.resendBiomesForChunks(batch);
                    batch = new ArrayList<>(initCap);
                    batchBytes = 0L;
                }
                batch.add(chunk);
                batchBytes += chunkBytes;
            }
            if (!batch.isEmpty()) {
                cs.chunkMap.resendBiomesForChunks(batch);
            }
        }
    }

    static void reset() {
        PENDING_POI.clear();
        FULL_CHUNK_MODIFIED.set(Boolean.FALSE);
        synchronized (BIOME_RESEND_LOCK) {
            PENDING_BIOME_RESEND.clear();
            pendingBiomeResendTotal = 0;
            hasPendingBiomeResend = false;
        }
        biomeHashCache = null;
    }
}