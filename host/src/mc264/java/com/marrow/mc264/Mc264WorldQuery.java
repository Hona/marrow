package com.marrow.mc264;

import com.marrow.hostcore.ChunkIngestBridge;
import com.marrow.hostcore.ChunkSnapshotCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.WorldQueryCodec;
import com.marrow.hostcore.WorldQueryCodec.DataVersionAction;
import com.marrow.hostcore.WorldQueryCodec.Policy;
import com.marrow.hostcore.WorldQueryCodec.QueryQueue;
import com.marrow.hostcore.WorldQueryCodec.QueuedTask;
import com.marrow.hostcore.WorldQueryCodec.RegionCoord;
import com.marrow.hostcore.WorldQueryCodec.RegionMaskResult;
import com.marrow.hostcore.WorldQueryCodec.Request;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.GenerationChunkHolder;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.StaticCache2D;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeResolver;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.NoiseBiomeChunk;
import net.minecraft.world.level.biome.NoiseBiomeResolver;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.chunk.status.ChunkPyramid;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.status.ChunkStep;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import net.minecraft.world.level.levelgen.DebugLevelSource;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseColumn;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.blending.Blender;
import net.minecraft.world.level.levelgen.densityfunction.DensityBufferPool;
import net.minecraft.world.level.levelgen.densityfunction.DensityVolume;
import net.minecraft.world.level.levelgen.densityfunction.SamplerContext;
import net.minecraft.world.level.levelgen.material.MaterialRuleContext;
import net.minecraft.world.level.levelgen.material.rule.RuleEvaluator;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.storage.LevelStorageSource;

/**
 * Server-safe, zero-reflection Minecraft {@code 26.4.1} executor for {@code MWQ1} async world
 * queries (#363 read-only unloaded saved chunks and region discovery, #364 ephemeral ungenerated
 * terrain sampling).
 *
 * <p>Never imports any client-only class so it loads cleanly on dedicated servers. Never calls
 * {@code SimpleRegionStorage.write}, never calls {@code SerializableChunkData.read} (which touches
 * {@code PoiManager}), and never inserts preview {@link ProtoChunk}s into {@link ChunkMap}.
 */
public final class Mc264WorldQuery {

    private static final int MAX_REQ_DRAIN_PER_TICK = 512;
    private static final int MAX_LOADED_ENCODES_PER_TICK = 32;
    private static final int MAX_RESP_FLUSH_PER_TICK = 256;
    private static final long PENDING_RESP_PAUSE_BYTES = 32L * 1024L * 1024L;
    private static final long PENDING_RESP_HARD_BYTES = 128L * 1024L * 1024L;
    private static final long WORKER_WAIT_MS = 50L;
    private static final long SHUTDOWN_JOIN_MS = 200L;
    private static final long STAGE_POLL_MS = 25L;
    private static final int MIN_REGION_COORD_FOR_CHUNK = Integer.MIN_VALUE >> 5;
    private static final int MAX_REGION_COORD_FOR_CHUNK = Integer.MAX_VALUE >> 5;
    private static final AtomicInteger THREAD_SEQ = new AtomicInteger();

    /**
     * Dimension {@code region/} paths captured from {@code ChunkMap.<init>} tail hook.
     * Weakly keyed by {@link ServerLevel} so unloaded levels are never retained.
     */
    private static final Map<ServerLevel, Path> REGION_DIRS =
        Collections.synchronizedMap(new WeakHashMap<>());

    private final HostCoreRuntime runtime;
    private final QueryQueue<WorkItem> queue = new QueryQueue<>();
    private final ConcurrentLinkedQueue<ReadyTag> readyTags = new ConcurrentLinkedQueue<>();
    private final ArrayDeque<Request> deferredLoaded = new ArrayDeque<>();
    private final Object respLock = new Object();
    private final ArrayDeque<PendingResp> pendingResponses = new ArrayDeque<>();
    private final Map<Integer, Long> pendingRespBytesByMod = new HashMap<>();
    private final AtomicLong pendingRespBytes = new AtomicLong();
    private final Semaphore readSemaphore = new Semaphore(WorldQueryCodec.MAX_CONCURRENT_READS);
    private final AtomicLong epoch = new AtomicLong(1L);
    private final Object workerLock = new Object();
    private final List<Thread> workers = new ArrayList<>();
    private final ChunkSnapshotCodec.Encoder serverEncoder = new ChunkSnapshotCodec.Encoder();

    private volatile boolean workersStopped;
    private volatile double currentMspt;
    private volatile Policy activePolicy;
    private volatile Semaphore terrainSemaphore;
    private volatile int terrainSemaphorePermits;
    private long lastResetEpoch;

    private record WorkItem(
        Request req,
        long epoch,
        ServerLevel level,
        Path regionDir,
        byte[] loadedMask128,
        Registry<Biome> biomeReg,
        int currentDataVersion,
        CompoundTag dataFixContext
    ) {}

    private record ReadyTag(
        QueuedTask<WorkItem> task,
        CompoundTag tag,
        Throwable error
    ) {}

    private record PendingResp(long id, int modSlot, long epoch, boolean hasPayload, byte[] record) {}

    /** Minimal isolated {@link GenerationChunkHolder} wrapping a throwaway {@link ProtoChunk}. */
    private static final class IsolatedChunkHolder extends GenerationChunkHolder {
        private final ChunkAccess chunk;
        private final ChunkStatus availableStatus;

        IsolatedChunkHolder(ChunkPos pos, ChunkAccess chunk, ChunkStatus availableStatus) {
            super(pos);
            this.chunk = chunk;
            this.availableStatus = availableStatus;
        }

        @Override
        protected void addSaveDependency(CompletableFuture<?> future) {
            // Ephemeral preview chunk; never saved.
        }

        @Override
        public int getTicketLevel() {
            return 33;
        }

        @Override
        public int getQueueLevel() {
            return 33;
        }

        @Override
        public ChunkAccess getChunkIfPresentUnchecked(ChunkStatus status) {
            return (status != null && status.isOrBefore(availableStatus)) ? chunk : null;
        }

        @Override
        public ChunkAccess getChunkIfPresent(ChunkStatus status) {
            return getChunkIfPresentUnchecked(status);
        }

        @Override
        public ChunkAccess getLatestChunk() {
            return chunk;
        }

        @Override
        public ChunkStatus getPersistedStatus() {
            return availableStatus;
        }

        @Override
        public ChunkStatus getLatestStatus() {
            return availableStatus;
        }
    }

    /** Creates a new server-side world-query executor bound to {@code runtime}. */
    public Mc264WorldQuery(HostCoreRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        Policy pol = runtime.worldQueryPolicy();
        this.activePolicy = pol;
        this.terrainSemaphorePermits = pol.maxConcurrent();
        this.terrainSemaphore = new Semaphore(pol.maxConcurrent());
        this.lastResetEpoch = runtime.worldQueryResetEpoch();
    }

    /**
     * Tail hook target on {@code ChunkMap.<init>} capturing the dimension's {@code region/} path
     * with zero reflection. Null-safe for dedicated-server linkage probes.
     */
    public static void onChunkMapInit(
        ServerLevel level,
        LevelStorageSource.LevelStorageAccess storageAccess
    ) {
        if (level == null || storageAccess == null) {
            return;
        }
        try {
            Path dimPath = storageAccess.getDimensionPath(level.dimension());
            if (dimPath != null) {
                REGION_DIRS.put(level, dimPath.resolve("region"));
            }
        } catch (RuntimeException e) {
            // Ignore malformed storage access during teardown; queries will see no region dir.
            REGION_DIRS.remove(level);
        }
    }

    /** Returns the captured {@code region/} directory for {@code level}, or {@code null}. */
    public static Path regionDirFor(ServerLevel level) {
        return level == null ? null : REGION_DIRS.get(level);
    }

    /** Returns the active worker thread count (for diagnostics and tests). */
    public int activeWorkerCount() {
        synchronized (workerLock) {
            return workers.size();
        }
    }

    /** Returns the current queued task count (for diagnostics and tests). */
    public int queuedCount() {
        return queue.queuedSize();
    }

    /** Maps a {@link BlockState} to its canonical unsigned-32-bit Marrow state ID (all air -> 0). */
    static int encodeBlockStateId(BlockState state) {
        if (state == null || state.isAir()) {
            return 0;
        }
        int id = Block.getId(state);
        return id > 0 ? id : 0;
    }

    /** Maps a {@link Biome} holder to its numeric {@code minecraft:worldgen/biome} registry ID. */
    static int encodeBiomeId(Registry<Biome> biomeReg, Holder<Biome> holder) {
        if (biomeReg == null || holder == null || !holder.isBound()) {
            return 0;
        }
        int id = biomeReg.getId(holder.value());
        return id >= 0 ? id : 0;
    }

    /** Called on the server thread when {@code MinecraftServer.loadLevel} finishes. */
    void onServerLoadLevel(MinecraftServer srv) {
        if (srv == null || !runtime.isInitialized()) {
            return;
        }
        syncPolicyAndEpoch();
        if (runtime.isWorldReadActive()) {
            runtime.ensureWorldQueryRings();
        }
    }

    /** Called on the server thread immediately before dispatching {@code HOOK_SERVER_TICK}. */
    void onServerTickBefore(MinecraftServer srv) {
        if (srv == null || !runtime.isInitialized()) {
            return;
        }
        boolean wrActive = runtime.isWorldReadActive();
        if (!wrActive && !runtime.isWorldQueryAllocated()) {
            return;
        }
        syncPolicyAndEpoch();
        updateMspt(srv);
        if (wrActive) {
            runtime.ensureWorldQueryRings();
        }
        if (runtime.isWorldQueryAllocated()) {
            flushResponses();
            processDeferredLoaded(srv);
            drainReqRing(srv);
            flushResponses();
        }
    }

    /** Called on the server thread immediately after dispatching {@code HOOK_SERVER_TICK}. */
    void onServerTickAfter(MinecraftServer srv) {
        if (srv == null || !runtime.isInitialized() || !runtime.isWorldQueryAllocated()) {
            return;
        }
        syncPolicyAndEpoch();
        updateMspt(srv);
        drainReqRing(srv);
        flushResponses();
    }

    /** Cancels all active queries and stops worker threads without blocking server shutdown. */
    void onServerStop() {
        stopAndClear(true);
    }

    /** Cancels all active queries, stops worker threads, and clears captured region paths. */
    public void shutdown() {
        stopAndClear(true);
    }

    private void stopAndClear(boolean clearRegionDirs) {
        epoch.incrementAndGet();
        workersStopped = true;
        queue.cancelAll();
        readyTags.clear();
        deferredLoaded.clear();
        clearPendingResponses();
        if (clearRegionDirs) {
            REGION_DIRS.clear();
        }
        List<Thread> toJoin;
        synchronized (workerLock) {
            toJoin = new ArrayList<>(workers);
            workers.clear();
        }
        queue.signal();
        for (Thread t : toJoin) {
            t.interrupt();
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(SHUTDOWN_JOIN_MS);
        for (Thread t : toJoin) {
            long remMs = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remMs <= 0L) {
                break;
            }
            try {
                t.join(remMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void syncPolicyAndEpoch() {
        Policy pol = runtime.worldQueryPolicy();
        if (!pol.equals(activePolicy)) {
            activePolicy = pol;
            if (pol.maxConcurrent() != terrainSemaphorePermits) {
                terrainSemaphorePermits = pol.maxConcurrent();
                terrainSemaphore = new Semaphore(pol.maxConcurrent());
            }
            queue.signal();
        }
        long re = runtime.worldQueryResetEpoch();
        if (re != lastResetEpoch) {
            lastResetEpoch = re;
            epoch.incrementAndGet();
            queue.cancelAll();
            readyTags.clear();
            deferredLoaded.clear();
            clearPendingResponses();
        }
    }

    private void updateMspt(MinecraftServer srv) {
        double prev = this.currentMspt;
        double next = srv.getCurrentSmoothedTickTime();
        this.currentMspt = next;
        Policy pol = this.activePolicy;
        if (WorldQueryCodec.shouldPauseTerrain(prev, pol) && !WorldQueryCodec.shouldPauseTerrain(next, pol)) {
            queue.signal();
        }
    }

    private void ensureWorkersStarted() {
        synchronized (workerLock) {
            if (!workers.isEmpty() && !workersStopped) {
                return;
            }
            workersStopped = false;
            int count = WorldQueryCodec.defaultMaxConcurrent(Runtime.getRuntime().availableProcessors());
            for (int i = 0; i < count; i++) {
                Thread t = new Thread(this::workerLoop, "marrow-world-query-" + THREAD_SEQ.getAndIncrement());
                t.setDaemon(true);
                t.setPriority(Thread.MIN_PRIORITY + 1);
                workers.add(t);
                t.start();
            }
        }
    }

    private static ServerLevel resolveLevel(MinecraftServer srv, int dimId) {
        if (dimId == 0) {
            return srv.overworld();
        }
        if (dimId == -1) {
            return srv.getLevel(Level.NETHER);
        }
        if (dimId == 1) {
            return srv.getLevel(Level.END);
        }
        for (ServerLevel lvl : srv.getAllLevels()) {
            if (Mc264Adapter.dimensionId(lvl) == dimId) {
                return lvl;
            }
        }
        return null;
    }

    private void processDeferredLoaded(MinecraftServer srv) {
        int encoded = 0;
        long ep = epoch.get();
        while (encoded < MAX_LOADED_ENCODES_PER_TICK && !deferredLoaded.isEmpty()) {
            Request req = deferredLoaded.pollFirst();
            if (req == null) {
                break;
            }
            if (handleSavedChunkOnServer(srv, req, ep, true)) {
                encoded++;
            }
        }
    }

    private void drainReqRing(MinecraftServer srv) {
        long ep = epoch.get();
        int loadedEncoded = 0;
        for (int i = 0; i < MAX_REQ_DRAIN_PER_TICK; i++) {
            byte[] raw = runtime.pollWorldQueryReq();
            if (raw == null) {
                break;
            }
            Request req = WorldQueryCodec.decodeRequest(raw);
            if (req == null) {
                continue;
            }
            switch (req.op()) {
                case WorldQueryCodec.REQ_CANCEL_ALL -> {
                    ep = epoch.incrementAndGet();
                    queue.cancelAll();
                    readyTags.clear();
                    deferredLoaded.clear();
                    clearPendingResponses();
                }
                case WorldQueryCodec.REQ_CANCEL -> {
                    if (req.id() == 0L) {
                        queue.cancelMod(req.modSlot());
                        deferredLoaded.removeIf(r -> r.modSlot() == req.modSlot());
                        dropPendingResponsesForMod(req.modSlot());
                    } else {
                        queue.cancel(req.id(), req.modSlot());
                        deferredLoaded.removeIf(r -> r.id() == req.id() && r.modSlot() == req.modSlot());
                        dropPendingResponse(req.id(), req.modSlot());
                    }
                }
                case WorldQueryCodec.REQ_REGIONS -> handleRegionsOnServer(srv, req, ep);
                case WorldQueryCodec.REQ_REGION_MASK -> handleRegionMaskOnServer(srv, req, ep);
                case WorldQueryCodec.REQ_SAVED_CHUNK -> {
                    boolean canEncodeNow = loadedEncoded < MAX_LOADED_ENCODES_PER_TICK;
                    if (handleSavedChunkOnServer(srv, req, ep, canEncodeNow)) {
                        loadedEncoded++;
                    }
                }
                case WorldQueryCodec.REQ_TERRAIN_SAMPLE -> handleTerrainSampleOnServer(srv, req, ep);
                default -> {
                    // Already rejected by decodeRequest.
                }
            }
        }
    }

    private void handleRegionsOnServer(MinecraftServer srv, Request req, long ep) {
        ServerLevel level = resolveLevel(srv, req.dim());
        if (level == null) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_REGIONS,
                WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
            return;
        }
        Path regionDir = REGION_DIRS.get(level);
        if (regionDir == null) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_REGIONS,
                WorldQueryCodec.STATUS_OK, 0, 0, 0, 0, req.dim());
            return;
        }
        WorkItem item = new WorkItem(req, ep, level, regionDir, null, null, 0, null);
        offerOrError(item, WorldQueryCodec.KIND_REGIONS, 0);
    }

    private void handleRegionMaskOnServer(MinecraftServer srv, Request req, long ep) {
        ServerLevel level = resolveLevel(srv, req.dim());
        if (level == null) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_REGION_MASK,
                WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
            return;
        }
        byte[] loadedMask = snapshotLoadedRegionMask(level, req.x(), req.z());
        Path regionDir = REGION_DIRS.get(level);
        WorkItem item = new WorkItem(req, ep, level, regionDir, loadedMask, null, 0, null);
        offerOrError(item, WorldQueryCodec.KIND_REGION_MASK, 0);
    }

    private static byte[] snapshotLoadedRegionMask(ServerLevel level, int rx, int rz) {
        if (rx < MIN_REGION_COORD_FOR_CHUNK || rx > MAX_REGION_COORD_FOR_CHUNK
            || rz < MIN_REGION_COORD_FOR_CHUNK || rz > MAX_REGION_COORD_FOR_CHUNK) {
            return null;
        }
        ServerChunkCache cache = level.getChunkSource();
        if (cache.chunkMap.size() == 0) {
            return null;
        }
        int baseX = rx << 5;
        int baseZ = rz << 5;
        byte[] mask = null;
        for (int lz = 0; lz < 32; lz++) {
            int cz = baseZ + lz;
            for (int lx = 0; lx < 32; lx++) {
                if (cache.getChunkNow(baseX + lx, cz) != null) {
                    if (mask == null) {
                        mask = new byte[WorldQueryCodec.REGION_MASK_BYTES];
                    }
                    WorldQueryCodec.setRegionMaskBit(mask, lx, lz);
                }
            }
        }
        return mask;
    }

    /** Returns {@code true} when a loaded chunk was encoded directly on the server thread. */
    private boolean handleSavedChunkOnServer(MinecraftServer srv, Request req, long ep, boolean allowEncodeNow) {
        ServerLevel level = resolveLevel(srv, req.dim());
        if (level == null) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_SAVED_CHUNK,
                WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
            return false;
        }
        ServerChunkCache cache = level.getChunkSource();
        LevelChunk loaded = cache.getChunkNow(req.x(), req.z());
        if (loaded != null) {
            int statusIdx = loaded.getPersistedStatus().getIndex();
            if (statusIdx < req.param0()) {
                enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_BELOW_MIN, statusIdx, 0, 0, 0, req.dim());
                return false;
            }
            if (!allowEncodeNow) {
                deferredLoaded.addLast(req);
                return false;
            }
            boolean noLight = (req.flags() & WorldQueryCodec.SAVED_FLAG_NO_LIGHT) != 0;
            boolean noBiomes = (req.flags() & WorldQueryCodec.SAVED_FLAG_NO_BIOMES) != 0;
            int mcsFlags = ChunkSnapshotCodec.FLAG_FROM_LOADED;
            if (!noLight && loaded.isLightCorrect()) {
                mcsFlags |= ChunkSnapshotCodec.FLAG_LIGHT_CORRECT;
            }
            try {
                Registry<Biome> biomeReg = noBiomes
                    ? null
                    : level.registryAccess().lookup(Registries.BIOME).orElse(null);
                byte[] mcs1 = encodeLoadedChunk(
                    serverEncoder, level, loaded, req.dim(), req.x(), req.z(),
                    mcsFlags, statusIdx, ChunkSnapshotCodec.ACCURACY_EXACT_LOADED,
                    noLight, noBiomes, biomeReg
                );
                enqueueDone(
                    req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_OK, statusIdx, ChunkSnapshotCodec.ACCURACY_EXACT_LOADED,
                    0, mcsFlags, req.dim(), (short) 0, (short) 0, 0L, mcs1
                );
            } catch (RuntimeException e) {
                enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_ERR, statusIdx, 0, 0, 0, req.dim());
            }
            return true;
        }
        boolean noBiomes = (req.flags() & WorldQueryCodec.SAVED_FLAG_NO_BIOMES) != 0;
        Registry<Biome> biomeReg = noBiomes
            ? null
            : level.registryAccess().lookup(Registries.BIOME).orElse(null);
        int curDv = SharedConstants.getCurrentVersion().dataVersion().version();
        CompoundTag dfuCtx = null;
        if ((req.flags() & WorldQueryCodec.SAVED_FLAG_ALLOW_UPGRADE) != 0) {
            dfuCtx = ChunkMap.getChunkDataFixContextTag(
                level.dimension(),
                cache.getGenerator().getTypeNameForDataFixer()
            );
        }
        WorkItem item = new WorkItem(req, ep, level, null, null, biomeReg, curDv, dfuCtx);
        offerOrError(item, WorldQueryCodec.KIND_SAVED_CHUNK, req.priority());
        return false;
    }

    private void handleTerrainSampleOnServer(MinecraftServer srv, Request req, long ep) {
        if (!activePolicy.enabled()
            || !WorldQueryCodec.isValidTerrainSampleReq(
                req.x(), req.z(), req.param0(), req.step(), req.countX(), req.countZ(), req.flags())) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            return;
        }
        ServerLevel level = resolveLevel(srv, req.dim());
        if (level == null) {
            enqueueStatus(req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
            return;
        }
        if ((req.flags() & WorldQueryCodec.TERRAIN_FLAG_SKIP_VANILLA) != 0) {
            ChunkGenerator generator = level.getChunkSource().getGenerator();
            short sea16 = WorldQueryCodec.clampI16(generator.getSeaLevel());
            short minY16 = WorldQueryCodec.clampI16(level.getMinY());
            boolean isTerrain = req.param0() == WorldQueryCodec.DETAIL_TERRAIN;
            int statusIdx = isTerrain ? ChunkStatus.TERRAIN.getIndex() : 0;
            int accuracy = isTerrain
                ? ChunkSnapshotCodec.ACCURACY_TERRAIN_NO_FEATURES
                : WorldQueryCodec.MTS1_ACCURACY_BASE_NOISE;
            int flags = isTerrain
                ? ChunkSnapshotCodec.FLAG_PREVIEW_ONLY
                : WorldQueryCodec.MTS1_FLAG_PREVIEW_ONLY;
            enqueueDone(
                req.id(), req.modSlot(), ep, WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_OK, statusIdx, accuracy,
                0, flags, req.dim(), sea16, minY16, level.getSeed(), null
            );
            return;
        }
        Registry<Biome> biomeReg = level.registryAccess().lookup(Registries.BIOME).orElse(null);
        WorkItem item = new WorkItem(req, ep, level, null, null, biomeReg, 0, null);
        offerOrError(item, WorldQueryCodec.KIND_TERRAIN_SAMPLE, req.priority());
    }

    private void offerOrError(WorkItem item, int kind, int priority) {
        Request req = item.req();
        QueuedTask<WorkItem> task = queue.offer(req.id(), req.modSlot(), kind, priority, item);
        if (task == null) {
            enqueueStatus(req.id(), req.modSlot(), item.epoch(), kind,
                WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            return;
        }
        ensureWorkersStarted();
    }

    private boolean isStale(QueuedTask<WorkItem> task) {
        return workersStopped || task.isCancelled() || task.payload().epoch() != epoch.get();
    }

    private void workerLoop() {
        ChunkSnapshotCodec.Encoder encoder = new ChunkSnapshotCodec.Encoder();
        while (!workersStopped && !Thread.currentThread().isInterrupted()) {
            try {
                // 1. Drain completed async chunkMap.read() tags first so I/O pipelines cleanly.
                ReadyTag ready = readyTags.poll();
                if (ready != null) {
                    try {
                        processReadyTag(encoder, ready);
                    } finally {
                        queue.finish(ready.task());
                    }
                    continue;
                }

                // 2. Pop next highest-priority task (pausing terrain when MSPT > maxMspt).
                QueuedTask<WorkItem> task = queue.awaitNext(
                    WORKER_WAIT_MS,
                    () -> WorldQueryCodec.shouldPauseTerrain(currentMspt, activePolicy),
                    () -> pendingRespBytes.get() >= PENDING_RESP_PAUSE_BYTES,
                    () -> workersStopped || !readyTags.isEmpty()
                );
                if (task == null) {
                    continue;
                }
                if (isStale(task)) {
                    queue.finish(task);
                    continue;
                }
                boolean asyncOwned = false;
                try {
                    switch (task.kind()) {
                        case WorldQueryCodec.KIND_REGIONS -> runRegions(task);
                        case WorldQueryCodec.KIND_REGION_MASK -> runRegionMask(task);
                        case WorldQueryCodec.KIND_SAVED_CHUNK -> asyncOwned = startSavedChunkRead(task);
                        case WorldQueryCodec.KIND_TERRAIN_SAMPLE -> runTerrainSample(encoder, task);
                        default -> {
                            // Unreachable.
                        }
                    }
                } finally {
                    if (!asyncOwned) {
                        queue.finish(task);
                    }
                }
            } catch (InterruptedException e) {
                if (workersStopped) {
                    break;
                }
            } catch (Throwable t) {
                if (t instanceof Error err && !(t instanceof AssertionError)) {
                    throw err;
                }
                runtime.diagnostics().warn("WORLD_QUERY_WORKER_ERR", "World query worker error: " + t.getMessage());
            }
        }
    }

    private void runRegions(QueuedTask<WorkItem> task) {
        WorkItem item = task.payload();
        Request req = item.req();
        try {
            List<RegionCoord> regions = WorldQueryCodec.listRegionFiles(item.regionDir());
            if (isStale(task)) {
                return;
            }
            byte[] encoded = WorldQueryCodec.encodeRegionList(regions);
            if (encoded == null) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGIONS,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
                return;
            }
            enqueueDone(
                req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGIONS,
                WorldQueryCodec.STATUS_OK, 0, 0, regions.size(), 0,
                req.dim(), (short) 0, (short) 0, 0L, encoded
            );
        } catch (Exception e) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGIONS,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
        }
    }

    private void runRegionMask(QueuedTask<WorkItem> task) {
        WorkItem item = task.payload();
        Request req = item.req();
        try {
            RegionMaskResult res = WorldQueryCodec.readRegionMask(
                item.regionDir(), req.x(), req.z(), item.loadedMask128()
            );
            if (isStale(task)) {
                return;
            }
            if (!res.exists()) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGION_MASK,
                    WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
                return;
            }
            enqueueDone(
                req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGION_MASK,
                WorldQueryCodec.STATUS_OK, 0, 0, res.presentCount(), 0,
                req.dim(), (short) 0, (short) 0, 0L, res.mask128()
            );
        } catch (Exception e) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_REGION_MASK,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
        }
    }

    /**
     * Issues a non-blocking {@code SimpleRegionStorage.read(ChunkPos)} bounded to
     * {@link WorldQueryCodec#MAX_CONCURRENT_READS} ({@code 8}) concurrent calls.
     * Returns {@code true} when {@code queue.finish(task)} is transferred to {@link #readyTags}.
     */
    private boolean startSavedChunkRead(QueuedTask<WorkItem> task) throws InterruptedException {
        while (!readSemaphore.tryAcquire(STAGE_POLL_MS, TimeUnit.MILLISECONDS)) {
            if (isStale(task)) {
                return false;
            }
            ReadyTag ready = readyTags.poll();
            if (ready != null) {
                ChunkSnapshotCodec.Encoder tmp = new ChunkSnapshotCodec.Encoder();
                try {
                    processReadyTag(tmp, ready);
                } finally {
                    queue.finish(ready.task());
                }
            }
        }
        if (isStale(task)) {
            readSemaphore.release();
            return false;
        }
        WorkItem item = task.payload();
        Request req = item.req();
        ChunkMap chunkMap = item.level().getChunkSource().chunkMap;
        CompletableFuture<Optional<CompoundTag>> fut;
        try {
            fut = chunkMap.read(new ChunkPos(req.x(), req.z()));
        } catch (RuntimeException e) {
            readSemaphore.release();
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
            return false;
        }
        AtomicBoolean released = new AtomicBoolean();
        task.setOnCancel(() -> fut.cancel(false));
        fut.whenComplete((opt, err) -> {
            if (released.compareAndSet(false, true)) {
                readSemaphore.release();
            }
            if (isStale(task)) {
                queue.finish(task);
                return;
            }
            CompoundTag tag = (err == null && opt != null) ? opt.orElse(null) : null;
            readyTags.add(new ReadyTag(task, tag, err));
            queue.signal();
        });
        return true;
    }

    private void processReadyTag(ChunkSnapshotCodec.Encoder encoder, ReadyTag ready) {
        QueuedTask<WorkItem> task = ready.task();
        if (isStale(task)) {
            return;
        }
        WorkItem item = task.payload();
        Request req = item.req();
        if (ready.error() != null) {
            enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            return;
        }
        CompoundTag tag = ready.tag();
        if (tag == null) {
            enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                WorldQueryCodec.STATUS_MISSING, 0, 0, 0, 0, req.dim());
            return;
        }
        try {
            int rawDv = NbtUtils.getDataVersion(tag, -1);
            int curDv = item.currentDataVersion();
            DataVersionAction action = WorldQueryCodec.classifyDataVersion(rawDv, curDv, req.flags());
            int mcsFlags = 0;
            switch (action) {
                case NEWER_VERSION -> {
                    enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                        WorldQueryCodec.STATUS_NEWER_VERSION, 0, 0,
                        WorldQueryCodec.sanitizeDataVersionAux(rawDv), 0, req.dim());
                    return;
                }
                case OLD_VERSION -> {
                    enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                        WorldQueryCodec.STATUS_OLD_VERSION, 0, 0,
                        WorldQueryCodec.sanitizeDataVersionAux(rawDv), 0, req.dim());
                    return;
                }
                case UPGRADE -> {
                    // In-memory DFU only (SimpleRegionStorage.upgradeChunkTag injects and removes
                    // the datafixing context tag). NEVER call write().
                    ChunkMap chunkMap = item.level().getChunkSource().chunkMap;
                    CompoundTag ctxCopy = item.dataFixContext() != null ? item.dataFixContext().copy() : null;
                    tag = chunkMap.upgradeChunkTag(tag, -1, ctxCopy, curDv);
                    mcsFlags |= ChunkSnapshotCodec.FLAG_UPGRADED_DFU;
                }
                case CURRENT -> {
                    // Parse directly.
                }
            }
            if (isStale(task)) {
                return;
            }
            ChunkStatus preStatus = SerializableChunkData.getChunkStatusFromTag(tag);
            if (preStatus != null && preStatus.getIndex() < req.param0()) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_BELOW_MIN, preStatus.getIndex(), 0, 0, 0, req.dim());
                return;
            }
            ServerLevel level = item.level();
            // NEVER call SerializableChunkData.read(...) because it mutates PoiManager.
            SerializableChunkData parsed = SerializableChunkData.parse(
                level, level.palettedContainerFactory(), tag
            );
            if (parsed == null) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
                return;
            }
            int statusIdx = parsed.chunkStatus().getIndex();
            if (statusIdx < req.param0()) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_BELOW_MIN, statusIdx, 0, 0, 0, req.dim());
                return;
            }
            if (isStale(task)) {
                return;
            }
            boolean noLight = (req.flags() & WorldQueryCodec.SAVED_FLAG_NO_LIGHT) != 0;
            boolean noBiomes = (req.flags() & WorldQueryCodec.SAVED_FLAG_NO_BIOMES) != 0;
            if (!noLight && parsed.lightCorrect()) {
                mcsFlags |= ChunkSnapshotCodec.FLAG_LIGHT_CORRECT;
            }
            byte[] mcs1 = encodeParsedChunk(
                encoder, level, parsed, req.dim(), req.x(), req.z(),
                mcsFlags, statusIdx, noLight, noBiomes, item.biomeReg()
            );
            if (isStale(task)) {
                return;
            }
            enqueueDone(
                req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                WorldQueryCodec.STATUS_OK, statusIdx, ChunkSnapshotCodec.ACCURACY_SAVED_DISK,
                0, mcsFlags, req.dim(), (short) 0, (short) 0, 0L, mcs1
            );
        } catch (RuntimeException e) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_SAVED_CHUNK,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
        }
    }

    private void runTerrainSample(ChunkSnapshotCodec.Encoder encoder, QueuedTask<WorkItem> task)
        throws InterruptedException {
        WorkItem item = task.payload();
        Request req = item.req();
        if (req.param0() == WorldQueryCodec.DETAIL_FAST_GRID) {
            runFastGrid(task);
        } else if (req.param0() == WorldQueryCodec.DETAIL_TERRAIN) {
            runDetailTerrain(encoder, task);
        } else {
            enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
        }
    }

    private void runFastGrid(QueuedTask<WorkItem> task) {
        WorkItem item = task.payload();
        Request req = item.req();
        ServerLevel level = item.level();
        ServerChunkCache cache = level.getChunkSource();
        ChunkGenerator generator = cache.getGenerator();
        RandomState randomState = cache.randomState();
        Registry<Biome> biomeReg = item.biomeReg();

        int originX = req.x();
        int originZ = req.z();
        int step = req.step();
        int countX = req.countX();
        int countZ = req.countZ();
        int minY = level.getMinY();
        int seaLevel = generator.getSeaLevel();
        short minY16 = WorldQueryCodec.clampI16(minY);
        short sea16 = WorldQueryCodec.clampI16(seaLevel);
        int emptyY = minY - 1;

        byte[] out = new byte[WorldQueryCodec.MTS1_HEADER_BYTES
            + countX * countZ * WorldQueryCodec.MTS1_RECORD_BYTES];
        WorldQueryCodec.writeMts1Header(
            out, 0,
            WorldQueryCodec.MTS1_FLAG_PREVIEW_ONLY,
            req.dim(), originX, originZ, step, countX, countZ,
            WorldQueryCodec.MTS1_ACCURACY_BASE_NOISE,
            sea16, minY16
        );

        DensityBufferPool pool = null;
        try {
            pool = randomState.acquireDensityBufferPool();
            SamplerContext samplerCtx = SamplerContext.builder()
                .enableCaches()
                .useBufferArena(pool)
                .build();
            Climate.Sampler climateSampler = randomState.createClimateSampler(samplerCtx);
            NoiseBiomeResolver biomeResolver = generator.getBiomeSource().createResolver(climateSampler);

            // In MC 26.4.1 NoiseColumn.SOLID is null and surface blocks come from MaterialRule
            // (or FlatLevelGeneratorSettings.getLayers() for flat worlds). Compile the real rule
            // once over the strided 2D sample grid (<= 1024 points); never fake a biome table.
            MaterialRuleContext ruleCtx = null;
            RuleEvaluator ruleEval = null;
            List<BlockState> flatLayers = null;
            if (generator instanceof NoiseBasedChunkGenerator nbcg) {
                NoiseGeneratorSettings settings = nbcg.generatorSettings().value();
                DensityVolume gridVol = new DensityVolume(
                    countX, 1, countZ, originX, minY, originZ, step, 1, step
                );
                BiomeResolver blockBiomeResolver =
                    (bx, by, bz) -> biomeResolver.getNoiseBiome(bx >> 2, by >> 2, bz >> 2);
                ruleCtx = new MaterialRuleContext(
                    randomState.materialSystem(),
                    randomState,
                    gridVol,
                    randomState.samplersWithContext(samplerCtx),
                    blockBiomeResolver,
                    nbcg.getBiomeSource().possibleBiomes()
                );
                ruleEval = settings.materialRule().value().compile(ruleCtx);
            } else if (generator instanceof FlatLevelSource flat) {
                flatLayers = flat.settings().getLayers();
            }

            for (int iz = 0; iz < countZ; iz++) {
                if (isStale(task)) {
                    return;
                }
                int wz = originZ + iz * step;
                for (int ix = 0; ix < countX; ix++) {
                    int wx = originX + ix * step;
                    NoiseColumn col = generator.getBaseColumn(wx, wz, level, randomState);
                    int surfaceY = emptyY;
                    int floorY = emptyY;
                    int floorIdx = -1;
                    BlockState floorBlock = null;
                    int fluidState = 0;
                    int waterHeight = Integer.MIN_VALUE;
                    boolean sawSurface = false;

                    int topIdx = col.topIndexY();
                    for (int yi = topIdx; yi >= 0; yi--) {
                        BlockState st = col.getBlockForIndex(yi);
                        if (st == NoiseColumn.AIR || (st != NoiseColumn.SOLID && st.isAir())) {
                            waterHeight = Integer.MIN_VALUE;
                            continue;
                        }
                        int by = col.blockY(yi);
                        if (!sawSurface) {
                            sawSurface = true;
                            surfaceY = by;
                            if (st != NoiseColumn.SOLID && !st.getFluidState().isEmpty()) {
                                fluidState = encodeBlockStateId(st);
                            }
                        }
                        if (st == NoiseColumn.SOLID || st.getFluidState().isEmpty()) {
                            floorY = by;
                            floorIdx = yi;
                            floorBlock = st;
                            break;
                        }
                        if (waterHeight == Integer.MIN_VALUE) {
                            waterHeight = by + 1;
                        }
                    }

                    int topState = 0;
                    if (floorIdx >= 0) {
                        if (floorBlock != NoiseColumn.SOLID) {
                            topState = encodeBlockStateId(floorBlock);
                        } else if (flatLayers != null) {
                            int li = floorY - minY;
                            if (li >= 0 && li < flatLayers.size()) {
                                topState = encodeBlockStateId(flatLayers.get(li));
                            }
                        } else if (ruleEval != null && ruleCtx != null) {
                            int ceilBelow = col.getCeilingBelowIndex(floorIdx);
                            int stoneDepthBelow = floorIdx - ceilBelow + 1;
                            ruleCtx.updateXZ(wx, wz, col.surfaceGradientX(), col.surfaceGradientZ());
                            ruleCtx.updateY(1, stoneDepthBelow, waterHeight, floorY);
                            topState = encodeBlockStateId(ruleEval.tryApply(wx, floorY, wz));
                        }
                    }

                    int sampleY = sawSurface ? Math.max(minY, surfaceY) : minY;
                    Holder<Biome> biome = biomeResolver.getNoiseBiome(wx >> 2, sampleY >> 2, wz >> 2);
                    int biomeId = encodeBiomeId(biomeReg, biome);

                    int recOff = WorldQueryCodec.MTS1_HEADER_BYTES
                        + (iz * countX + ix) * WorldQueryCodec.MTS1_RECORD_BYTES;
                    WorldQueryCodec.writeMts1Record(
                        out, recOff,
                        WorldQueryCodec.clampI16(surfaceY),
                        WorldQueryCodec.clampI16(floorY),
                        topState, fluidState, biomeId
                    );
                }
            }
            if (isStale(task)) {
                return;
            }
            enqueueDone(
                req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_OK, 0, WorldQueryCodec.MTS1_ACCURACY_BASE_NOISE,
                0, WorldQueryCodec.MTS1_FLAG_PREVIEW_ONLY,
                req.dim(), sea16, minY16, level.getSeed(), out
            );
        } catch (RuntimeException e) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
        } finally {
            if (pool != null) {
                randomState.releaseDensityBufferPool(pool);
            }
        }
    }

    private void runDetailTerrain(ChunkSnapshotCodec.Encoder encoder, QueuedTask<WorkItem> task)
        throws InterruptedException {
        Semaphore sem = this.terrainSemaphore;
        while (!sem.tryAcquire(STAGE_POLL_MS, TimeUnit.MILLISECONDS)) {
            if (isStale(task)) {
                return;
            }
        }
        AtomicBoolean permitHeld = new AtomicBoolean(true);
        AtomicBoolean permitDeferredToFuture = new AtomicBoolean(false);
        WorkItem item = task.payload();
        Request req = item.req();
        ServerLevel level = item.level();
        try {
            if (isStale(task)) {
                return;
            }
            int cx = req.x();
            int cz = req.z();
            ChunkPos pos = new ChunkPos(cx, cz);
            ServerChunkCache cache = level.getChunkSource();
            ChunkGenerator generator = cache.getGenerator();
            RandomState randomState = cache.randomState();
            PalettedContainerFactory factory = level.palettedContainerFactory();

            ProtoChunk proto = new ProtoChunk(pos, UpgradeData.EMPTY, level, factory, null);

            // Stage 1: NOISE_BIOMES (with Blender.empty(), zero neighbor chunk loads).
            ChunkAccess afterNoise = awaitStage(
                generator.createNoiseBiomes(randomState, Blender.empty(), proto, factory),
                task, sem, permitHeld, permitDeferredToFuture
            );
            if (afterNoise == null || isStale(task)) {
                return;
            }

            // Stage 2: BIOMES (CachedChunkBiomeResolver reads a 1-quart halo into adjacent chunks;
            // answer in-chunk quarts from proto's NoiseBiomeChunk and border quarts from BiomeSource).
            NoiseBiomeChunk nbc = proto.getNoiseBiomeChunk();
            NoiseBiomeResolver borderResolver = generator.getBiomeSource().createCachingResolver(randomState);
            NoiseBiomeResolver combinedResolver = (qx, qy, qz) ->
                (nbc != null && (qx >> 2) == cx && (qz >> 2) == cz)
                    ? nbc.getNoiseBiome(qx, qy, qz)
                    : borderResolver.getNoiseBiome(qx, qy, qz);
            ChunkAccess afterBiomes = awaitStage(
                generator.createBiomes(combinedResolver, randomState, proto),
                task, sem, permitHeld, permitDeferredToFuture
            );
            if (afterBiomes == null || isStale(task)) {
                return;
            }
            proto.setPersistedStatus(ChunkStatus.BIOMES);

            // Stage 3: TERRAIN.
            // NoiseBasedChunkGenerator.buildTerrain passes WorldGenRegion solely to
            // generateCarvingMask, which explicitly handles null by querying NoiseBiomeResolver
            // directly instead of requiring a 17x17 halo of neighbor chunks. StructureManager
            // receives an isolated 1x1 WorldGenRegion so Beardifier sees empty structure refs.
            ChunkStep terrainStep = ChunkPyramid.GENERATION_PYRAMID.getStepTo(ChunkStatus.TERRAIN);
            StaticCache2D<GenerationChunkHolder> centerCache = StaticCache2D.create(
                cx, cz, 0, (x, z) -> new IsolatedChunkHolder(pos, proto, ChunkStatus.BIOMES)
            );
            WorldGenRegion centerRegion = new WorldGenRegion(level, centerCache, terrainStep, proto);
            StructureManager structureManager = level.structureManager().forWorldGenRegion(centerRegion);

            WorldGenRegion buildRegion;
            if (generator instanceof NoiseBasedChunkGenerator) {
                buildRegion = null;
            } else if (generator instanceof FlatLevelSource || generator instanceof DebugLevelSource) {
                buildRegion = centerRegion;
            } else {
                int radius = terrainStep.directDependencies().getRadius();
                StaticCache2D<GenerationChunkHolder> haloCache = StaticCache2D.create(
                    cx, cz, radius, (x, z) -> {
                        if (x == cx && z == cz) {
                            return new IsolatedChunkHolder(pos, proto, ChunkStatus.BIOMES);
                        }
                        ChunkPos hp = new ChunkPos(x, z);
                        ProtoChunk empty = new ProtoChunk(hp, UpgradeData.EMPTY, level, factory, null);
                        empty.setPersistedStatus(ChunkStatus.STRUCTURE_STARTS);
                        return new IsolatedChunkHolder(hp, empty, ChunkStatus.STRUCTURE_STARTS);
                    }
                );
                buildRegion = new WorldGenRegion(level, haloCache, terrainStep, proto);
            }

            Set<Holder<Biome>> biomes = proto.collectBiomesInPalette(new HashSet<>());
            ChunkAccess built = awaitStage(
                generator.buildTerrain(proto, Blender.empty(), randomState, structureManager, buildRegion, biomes),
                task, sem, permitHeld, permitDeferredToFuture
            );
            if (built == null || isStale(task)) {
                return;
            }
            // Release Util.backgroundExecutor() concurrency permit before encoding MCS1.
            if (permitHeld.compareAndSet(true, false)) {
                sem.release();
            }

            proto.setPersistedStatus(ChunkStatus.TERRAIN);
            int statusIdx = ChunkStatus.TERRAIN.getIndex();
            int mcsFlags = ChunkSnapshotCodec.FLAG_PREVIEW_ONLY;
            byte[] mcs1 = encodeLoadedChunk(
                encoder, level, built, req.dim(), cx, cz,
                mcsFlags, statusIdx, ChunkSnapshotCodec.ACCURACY_TERRAIN_NO_FEATURES,
                true, false, item.biomeReg()
            );
            if (isStale(task)) {
                return;
            }
            enqueueDone(
                req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                WorldQueryCodec.STATUS_OK, statusIdx, ChunkSnapshotCodec.ACCURACY_TERRAIN_NO_FEATURES,
                0, mcsFlags, req.dim(),
                WorldQueryCodec.clampI16(generator.getSeaLevel()),
                WorldQueryCodec.clampI16(level.getMinY()),
                level.getSeed(),
                mcs1
            );
        } catch (RuntimeException | ExecutionException e) {
            if (!isStale(task)) {
                enqueueStatus(req.id(), req.modSlot(), item.epoch(), WorldQueryCodec.KIND_TERRAIN_SAMPLE,
                    WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, req.dim());
            }
        } finally {
            task.setOnCancel(null);
            if (!permitDeferredToFuture.get() && permitHeld.compareAndSet(true, false)) {
                sem.release();
            }
        }
    }

    private <V> V awaitStage(
        CompletableFuture<V> fut,
        QueuedTask<WorkItem> task,
        Semaphore sem,
        AtomicBoolean permitHeld,
        AtomicBoolean permitDeferredToFuture
    ) throws InterruptedException, ExecutionException {
        // Do not call fut.cancel(false) on already-submitted Util.backgroundExecutor() stages:
        // CompletableFuture.cancel marks the future done immediately while its body may still
        // run, which would release the semaphore early under a cancel storm. Instead return
        // promptly and release the permit from whenComplete once the stage truly finishes.
        while (true) {
            if (isStale(task)) {
                deferPermitRelease(fut, sem, permitHeld, permitDeferredToFuture);
                return null;
            }
            try {
                return fut.get(STAGE_POLL_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // Loop and re-check cancellation / shutdown.
            } catch (CancellationException e) {
                deferPermitRelease(fut, sem, permitHeld, permitDeferredToFuture);
                return null;
            } catch (InterruptedException e) {
                deferPermitRelease(fut, sem, permitHeld, permitDeferredToFuture);
                throw e;
            }
        }
    }

    private static void deferPermitRelease(
        CompletableFuture<?> fut,
        Semaphore sem,
        AtomicBoolean permitHeld,
        AtomicBoolean permitDeferredToFuture
    ) {
        if (!fut.isDone()) {
            permitDeferredToFuture.set(true);
            fut.whenComplete((v, err) -> {
                if (permitHeld.compareAndSet(true, false)) {
                    sem.release();
                }
            });
        }
    }

    // --- MCS1 encoding (reusing ChunkSnapshotCodec and Mc264Adapter state/biome/light rules) ---

    private static byte[] encodeLoadedChunk(
        ChunkSnapshotCodec.Encoder encoder,
        ServerLevel level,
        ChunkAccess chunk,
        int dim,
        int cx,
        int cz,
        int mcsFlags,
        int statusIdx,
        int accuracy,
        boolean noLight,
        boolean noBiomes,
        Registry<Biome> biomeReg
    ) {
        LevelChunkSection[] sections = chunk.getSections();
        int minSy = chunk.getMinSectionY();
        int count = Math.min(sections.length, ChunkSnapshotCodec.MAX_SECTIONS);
        boolean hasSky = !noLight && level.dimensionType().hasSkyLight();
        LevelLightEngine lightEngine = noLight ? null : level.getLightEngine();
        LayerLightEventListener skyListener = (hasSky && lightEngine != null)
            ? lightEngine.getLayerListener(LightLayer.SKY)
            : null;
        LayerLightEventListener blockListener = lightEngine != null
            ? lightEngine.getLayerListener(LightLayer.BLOCK)
            : null;
        int maxLightSy = lightEngine != null ? lightEngine.getMaxLightSection() : minSy;

        List<ChunkSnapshotCodec.SectionData> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            LevelChunkSection sec = sections[i];
            if (sec == null) {
                continue;
            }
            int sy = minSy + i;
            int skyFill = 0;
            byte[] skyArr = null;
            if (skyListener != null) {
                DataLayer skyLayer = skyListener.getDataLayerData(SectionPos.of(cx, sy, cz));
                if (skyLayer != null) {
                    if (skyLayer.isDefinitelyHomogenous()) {
                        skyFill = skyLayer.get(0, 0, 0) & 0x0F;
                    } else {
                        byte[] raw = skyLayer.getData();
                        int uni = ChunkIngestBridge.uniformNibble(raw, ChunkSnapshotCodec.LIGHT_BYTES);
                        if (uni >= 0) {
                            skyFill = uni;
                        } else {
                            skyArr = raw.clone();
                        }
                    }
                } else {
                    DataLayer above = null;
                    for (int uy = sy + 1; uy <= maxLightSy; uy++) {
                        DataLayer cand = skyListener.getDataLayerData(SectionPos.of(cx, uy, cz));
                        if (cand != null) {
                            above = cand;
                            break;
                        }
                    }
                    if (above == null) {
                        skyFill = 15;
                    } else if (above.isDefinitelyHomogenous()) {
                        skyFill = above.get(0, 0, 0) & 0x0F;
                    } else {
                        byte[] aboveRaw = above.getData();
                        int uni = ChunkIngestBridge.uniformNibble(aboveRaw, DataLayer.LAYER_SIZE);
                        if (uni >= 0) {
                            skyFill = uni;
                        } else {
                            skyArr = repeatBottomSlice(aboveRaw);
                        }
                    }
                }
            }
            int blockFill = 0;
            byte[] blockArr = null;
            if (blockListener != null) {
                DataLayer blockLayer = blockListener.getDataLayerData(SectionPos.of(cx, sy, cz));
                if (blockLayer != null) {
                    if (blockLayer.isDefinitelyHomogenous()) {
                        blockFill = blockLayer.get(0, 0, 0) & 0x0F;
                    } else {
                        byte[] raw = blockLayer.getData();
                        int uni = ChunkIngestBridge.uniformNibble(raw, ChunkSnapshotCodec.LIGHT_BYTES);
                        if (uni >= 0) {
                            blockFill = uni;
                        } else {
                            blockArr = raw.clone();
                        }
                    }
                }
            }
            int[] biomes = noBiomes ? null : extractBiomes(sec, biomeReg);
            out.add(toSectionData(WorldQueryCodec.clampI16(sy), sec, skyFill, skyArr, blockFill, blockArr, biomes));
        }
        return encoder.encodeColumn(
            mcsFlags, dim, cx, cz, WorldQueryCodec.clampI16(minSy),
            statusIdx, accuracy, 0,
            out.toArray(new ChunkSnapshotCodec.SectionData[0])
        );
    }

    private static byte[] encodeParsedChunk(
        ChunkSnapshotCodec.Encoder encoder,
        ServerLevel level,
        SerializableChunkData parsed,
        int dim,
        int cx,
        int cz,
        int mcsFlags,
        int statusIdx,
        boolean noLight,
        boolean noBiomes,
        Registry<Biome> biomeReg
    ) {
        int minSy = parsed.minSectionY();
        int maxSy = level.getMaxSectionY();
        boolean hasSky = !noLight && level.dimensionType().hasSkyLight();
        List<SerializableChunkData.SectionData> rawList = new ArrayList<>(parsed.sectionData());
        rawList.sort(Comparator.comparingInt(SerializableChunkData.SectionData::y));

        // Pre-index sky light DataLayers (including maxSy + 1) for SkyLightSectionStorage inheritance.
        Map<Integer, DataLayer> skyByY = null;
        int highestSkyY = Integer.MIN_VALUE;
        if (hasSky) {
            skyByY = new HashMap<>(rawList.size() * 2 + 1);
            for (SerializableChunkData.SectionData sd : rawList) {
                if (sd.skyLight() != null) {
                    skyByY.put(sd.y(), sd.skyLight());
                    if (sd.y() > highestSkyY) {
                        highestSkyY = sd.y();
                    }
                }
            }
        }

        List<ChunkSnapshotCodec.SectionData> out = new ArrayList<>(rawList.size());
        int prevSy = Integer.MIN_VALUE;
        for (SerializableChunkData.SectionData sd : rawList) {
            int sy = sd.y();
            if (sy < minSy || sy > maxSy || sy == prevSy) {
                continue;
            }
            if (out.size() >= ChunkSnapshotCodec.MAX_SECTIONS) {
                break;
            }
            LevelChunkSection sec = sd.chunkSection();
            if (sec == null && (noLight || (sd.skyLight() == null && sd.blockLight() == null))) {
                continue;
            }
            prevSy = sy;

            int skyFill = 0;
            byte[] skyArr = null;
            if (hasSky && skyByY != null) {
                DataLayer skyLayer = sd.skyLight();
                if (skyLayer != null) {
                    if (skyLayer.isDefinitelyHomogenous()) {
                        skyFill = skyLayer.get(0, 0, 0) & 0x0F;
                    } else {
                        byte[] raw = skyLayer.getData();
                        int uni = ChunkIngestBridge.uniformNibble(raw, ChunkSnapshotCodec.LIGHT_BYTES);
                        if (uni >= 0) {
                            skyFill = uni;
                        } else {
                            skyArr = raw;
                        }
                    }
                } else {
                    DataLayer above = null;
                    for (int uy = sy + 1; uy <= highestSkyY; uy++) {
                        DataLayer cand = skyByY.get(uy);
                        if (cand != null) {
                            above = cand;
                            break;
                        }
                    }
                    if (above == null) {
                        skyFill = 15;
                    } else if (above.isDefinitelyHomogenous()) {
                        skyFill = above.get(0, 0, 0) & 0x0F;
                    } else {
                        byte[] aboveRaw = above.getData();
                        int uni = ChunkIngestBridge.uniformNibble(aboveRaw, DataLayer.LAYER_SIZE);
                        if (uni >= 0) {
                            skyFill = uni;
                        } else {
                            skyArr = repeatBottomSlice(aboveRaw);
                        }
                    }
                }
            }

            int blockFill = 0;
            byte[] blockArr = null;
            if (!noLight && sd.blockLight() != null) {
                DataLayer blockLayer = sd.blockLight();
                if (blockLayer.isDefinitelyHomogenous()) {
                    blockFill = blockLayer.get(0, 0, 0) & 0x0F;
                } else {
                    byte[] raw = blockLayer.getData();
                    int uni = ChunkIngestBridge.uniformNibble(raw, ChunkSnapshotCodec.LIGHT_BYTES);
                    if (uni >= 0) {
                        blockFill = uni;
                    } else {
                        blockArr = raw;
                    }
                }
            }

            int[] biomes = (noBiomes || sec == null) ? null : extractBiomes(sec, biomeReg);
            out.add(toSectionData(WorldQueryCodec.clampI16(sy), sec, skyFill, skyArr, blockFill, blockArr, biomes));
        }

        return encoder.encodeColumn(
            mcsFlags, dim, cx, cz, WorldQueryCodec.clampI16(minSy),
            statusIdx, ChunkSnapshotCodec.ACCURACY_SAVED_DISK, 0,
            out.toArray(new ChunkSnapshotCodec.SectionData[0])
        );
    }

    private static byte[] repeatBottomSlice(byte[] aboveRaw) {
        byte[] dst = new byte[ChunkSnapshotCodec.LIGHT_BYTES];
        for (int y = 0; y < 16; y++) {
            System.arraycopy(aboveRaw, 0, dst, y * DataLayer.LAYER_SIZE, DataLayer.LAYER_SIZE);
        }
        return dst;
    }

    static int[] extractBiomes(LevelChunkSection sec, Registry<Biome> biomeReg) {
        if (biomeReg == null) {
            return null;
        }
        int[] biomes = new int[ChunkSnapshotCodec.BIOME_COUNT];
        int bi = 0;
        for (int by = 0; by < 4; by++) {
            for (int bz = 0; bz < 4; bz++) {
                for (int bx = 0; bx < 4; bx++) {
                    biomes[bi++] = encodeBiomeId(biomeReg, sec.getBiome(bx << 2, by << 2, bz << 2));
                }
            }
        }
        return biomes;
    }

    private static ChunkSnapshotCodec.SectionData toSectionData(
        short sy,
        LevelChunkSection sec,
        int skyFill,
        byte[] skyArr,
        int blockFill,
        byte[] blockArr,
        int[] biomes
    ) {
        if (sec == null || sec.hasOnlyAir()) {
            return ChunkSnapshotCodec.SectionData.uniform(sy, 0, skyFill, skyArr, blockFill, blockArr, biomes);
        }
        PalettedContainer<BlockState> states = sec.getStates();
        int[] dst = new int[ChunkSnapshotCodec.SECTION_VOLUME];
        BlockState lastState = null;
        int lastId = 0;
        int idx = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    BlockState st = states.get(x, y, z);
                    if (st != lastState) {
                        lastState = st;
                        lastId = encodeBlockStateId(st);
                    }
                    dst[idx++] = lastId;
                }
            }
        }
        return ChunkSnapshotCodec.SectionData.ofStates(sy, dst, skyFill, skyArr, blockFill, blockArr, biomes);
    }

    // --- Bounded response staging and ring flush ---

    private void enqueueStatus(
        long id, int modSlot, long ep, int kind, int status,
        int chunkStatus, int accuracy, int aux, int flags, int dim
    ) {
        enqueueDone(id, modSlot, ep, kind, status, chunkStatus, accuracy, aux, flags, dim,
            (short) 0, (short) 0, 0L, null);
    }

    private void enqueueDone(
        long id, int modSlot, long ep, int kind, int status,
        int chunkStatus, int accuracy, int aux, int flags,
        int dim, short seaLevel, short minY, long seed, byte[] payload
    ) {
        if (ep != epoch.get()) {
            return;
        }
        byte[] rec = WorldQueryCodec.encodeRespDone(
            id, kind, status, chunkStatus, accuracy, aux, flags, dim, seaLevel, minY, seed, payload
        );
        boolean hasPayload = rec.length > WorldQueryCodec.RESP_DONE_HDR_BYTES;
        synchronized (respLock) {
            if (ep != epoch.get()) {
                return;
            }
            if (hasPayload) {
                long modCur = pendingRespBytesByMod.getOrDefault(modSlot, 0L);
                long totalCur = pendingRespBytes.get();
                if (modCur + rec.length > WorldQueryCodec.MAX_UNCLAIMED_BYTES_PER_MOD
                    || totalCur + rec.length > PENDING_RESP_HARD_BYTES) {
                    rec = WorldQueryCodec.encodeRespDone(
                        id, kind, WorldQueryCodec.STATUS_ERR, 0, 0, 0, 0, dim,
                        (short) 0, (short) 0, 0L, null
                    );
                    hasPayload = false;
                }
            }
            pendingResponses.addLast(new PendingResp(id, modSlot, ep, hasPayload, rec));
            pendingRespBytes.addAndGet(rec.length);
            pendingRespBytesByMod.merge(modSlot, (long) rec.length, Long::sum);
        }
    }

    private void flushResponses() {
        long ep = epoch.get();
        boolean freed = false;
        for (int i = 0; i < MAX_RESP_FLUSH_PER_TICK; i++) {
            PendingResp head;
            synchronized (respLock) {
                head = pendingResponses.peekFirst();
                if (head == null) {
                    break;
                }
                if (head.epoch() != ep) {
                    pendingResponses.pollFirst();
                    subRespBytesLocked(head);
                    freed = true;
                    continue;
                }
            }
            if (!runtime.tryPushWorldQueryResp(head.record(), head.hasPayload())) {
                break;
            }
            synchronized (respLock) {
                if (pendingResponses.peekFirst() == head) {
                    pendingResponses.pollFirst();
                    subRespBytesLocked(head);
                    freed = true;
                }
            }
        }
        if (freed && pendingRespBytes.get() < PENDING_RESP_PAUSE_BYTES) {
            queue.signal();
        }
    }

    private void dropPendingResponse(long id, int modSlot) {
        synchronized (respLock) {
            pendingResponses.removeIf(p -> {
                if (p.id() == id && p.modSlot() == modSlot) {
                    subRespBytesLocked(p);
                    return true;
                }
                return false;
            });
        }
    }

    private void dropPendingResponsesForMod(int modSlot) {
        synchronized (respLock) {
            pendingResponses.removeIf(p -> {
                if (p.modSlot() == modSlot) {
                    subRespBytesLocked(p);
                    return true;
                }
                return false;
            });
        }
    }

    private void clearPendingResponses() {
        synchronized (respLock) {
            pendingResponses.clear();
            pendingRespBytesByMod.clear();
            pendingRespBytes.set(0L);
        }
    }

    private void subRespBytesLocked(PendingResp p) {
        long len = p.record().length;
        pendingRespBytes.updateAndGet(cur -> Math.max(0L, cur - len));
        Long cur = pendingRespBytesByMod.get(p.modSlot());
        if (cur == null || cur <= len) {
            pendingRespBytesByMod.remove(p.modSlot());
        } else {
            pendingRespBytesByMod.put(p.modSlot(), cur - len);
        }
    }
}