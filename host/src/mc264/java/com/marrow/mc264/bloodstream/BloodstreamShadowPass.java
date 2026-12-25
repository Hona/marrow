package com.marrow.mc264.bloodstream;

import com.marrow.hostcore.BloodstreamStatePacket;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSectionBufferSlice;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SectionUpdateRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FrostedIceBlock;
import net.minecraft.world.level.block.HoneyBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.SlimeBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TintedGlassBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.joml.Matrix4f;

/**
 * Texel-snapped, reversed-Z cascaded shadow map renderer (1, 2, or 4 cascades packed into a single
 * {@code D32_FLOAT} atlas rendered in ONE {@link RenderPass}), optional {@code shadow_cache} for
 * cascades {@code c >= 1}, entity/block-entity shadow replay on cascades 0..1, optional
 * {@code 1024x1024} colored translucent shadow map, and bounded behind-camera section compilation.
 */
final class BloodstreamShadowPass {
    static final int MAX_CASCADES = 4;
    // O(palette) check via LevelChunkSection.maybeHas so water-only sections skip the colorShadow pass.
    private static final Predicate<BlockState> IS_COLOR_SHADOW_CASTER = st -> {
        Block b = st.getBlock();
        return b instanceof StainedGlassBlock
            || b instanceof StainedGlassPaneBlock
            || b instanceof TintedGlassBlock
            || b instanceof IceBlock
            || b instanceof FrostedIceBlock
            || b instanceof SlimeBlock
            || b instanceof HoneyBlock
            || b instanceof NetherPortalBlock;
    };
    static final float COLOR_SHADOW_RADIUS = 56.0f;
    private static final float SECTION_BOUND_RADIUS = 14.2f; // sqrt(3) * 8 + small margin
    private static final double SUN_DIR_CACHE_EPS_SQ = 0.0005 * 0.0005;
    private static final double Z_SNAP_METERS = 4.0;
    private static final int MAX_BEHIND_CAM_COMPILES_PER_FRAME = 6;
    private static final long FNV_OFFSET = 0xCBF2_9CE4_8422_2325L;
    private static final long FNV_PRIME = 0x100_0000_01B3L;
    private static final int VERIFY_SETTLE_FRAMES = 4;
    private static final int VERIFY_PERIOD_MASK = 15; // safety-net hash check every 16 frames

    // Profile table matching CONTRACT.md Section 2.
    private static final int[] ATLAS_W = { 1024, 2048, 2048, 4096, 4096 };
    private static final int[] ATLAS_H = { 1024, 2048, 2048, 2048, 4096 };
    private static final int[] CASCADE_COUNT = { 1, 1, 4, 2, 4 };
    private static final float[][] SPLITS = {
        { 96.0f, 96.0f, 96.0f, 96.0f },
        { 128.0f, 128.0f, 128.0f, 128.0f },
        { 20.0f, 52.0f, 112.0f, 192.0f },
        { 38.0f, 192.0f, 192.0f, 192.0f },
        { 24.0f, 64.0f, 144.0f, 288.0f },
    };

    // Outputs consumed by BsFrameUbo.
    final Matrix4f[] shadowViewProj = new Matrix4f[MAX_CASCADES];
    final float[] atlasRect = new float[MAX_CASCADES * 4]; // (uMin, vMin, uScale, vScale)
    final float[] splits = new float[MAX_CASCADES];
    final Matrix4f colorShadowViewProj = new Matrix4f();
    int atlasW = 2048;
    int atlasH = 2048;
    int cascadeCount;
    float shadowMaxDist;
    boolean hasColorShadow;
    int lastShadowSections;
    int lastShadowDraws;

    // Per-cascade viewport pixels & caching state.
    private final int[] vpX = new int[MAX_CASCADES];
    private final int[] vpY = new int[MAX_CASCADES];
    private final int[] vpSize = new int[MAX_CASCADES];
    private final float[] zHalf = new float[MAX_CASCADES];
    private final boolean[] cascadeDirty = new boolean[MAX_CASCADES];
    private final boolean[] cacheValid = new boolean[MAX_CASCADES];
    private final long[] cachedSnapX = new long[MAX_CASCADES];
    private final long[] cachedSnapY = new long[MAX_CASCADES];
    private final long[] cachedSnapZ = new long[MAX_CASCADES];
    private final double[][] cachedBasis = new double[MAX_CASCADES][9];
    // Exact build-time camera & sub-texel offsets so hash verification uses identical IEEE-754 bounds.
    private final double[] cachedBuildCamX = new double[MAX_CASCADES];
    private final double[] cachedBuildCamY = new double[MAX_CASCADES];
    private final double[] cachedBuildCamZ = new double[MAX_CASCADES];
    private final float[] cachedBuildOffX = new float[MAX_CASCADES];
    private final float[] cachedBuildOffY = new float[MAX_CASCADES];
    private final float[] cachedBuildOffZ = new float[MAX_CASCADES];
    private final long[] cachedSectionHash = new long[MAX_CASCADES];
    private final long[] curSectionHash = new long[MAX_CASCADES];
    private final long[] curSnapX = new long[MAX_CASCADES];
    private final long[] curSnapY = new long[MAX_CASCADES];
    private final long[] curSnapZ = new long[MAX_CASCADES];
    private final float[] curOffX = new float[MAX_CASCADES];
    private final float[] curOffY = new float[MAX_CASCADES];
    private final float[] curOffZ = new float[MAX_CASCADES];
    private final long[] cachedEpoch = new long[MAX_CASCADES];
    private int cachedProfile = -1;
    private final AtomicLong dirtyEpoch = new AtomicLong();
    private int maxObservedFreeBuffers;
    private int verifyCountdown;
    private int frameCounter;

    // Current-frame light basis (double precision for jitter-free snapping at large coords).
    private double bxX, bxY, bxZ;
    private double byX, byY, byZ;
    private double bzX, bzY, bzZ;
    private float colorOffX, colorOffY, colorOffZ;
    private boolean hasLightBasis;
    private float lastMaxRadius;

    // Per-cascade terrain batches + colored translucent batch.
    private final BloodstreamTerrainBatch[] solidBatches = new BloodstreamTerrainBatch[MAX_CASCADES];
    private final BloodstreamTerrainBatch[] cutoutBatches = new BloodstreamTerrainBatch[MAX_CASCADES];
    private final BloodstreamTerrainBatch colorBatch = new BloodstreamTerrainBatch();

    // Scratch (zero per-frame heap allocation).
    private final Matrix4f viewScratch = new Matrix4f();
    private final Matrix4f orthoScratch = new Matrix4f();
    private final Matrix4f entityProjScratch = new Matrix4f();
    private final float[] mat16Scratch = new float[16];
    private final double[] basisScratch = new double[9];
    private final float[] ryRangeScratch = new float[2];
    private final GpuBufferSlice[] entityProjSlices = new GpuBufferSlice[2];
    private final ByteBuffer pcScratch = ByteBuffer.allocateDirect(BloodstreamPipelines.SHADOW_PC_BYTES)
        .order(ByteOrder.LITTLE_ENDIAN);
    private int maxSeqIndices;
    private boolean renderEntityShadows;
    private boolean renderColorShadow;
    private boolean shadowsActive;

    // Rotating cursor for behind-camera uncompiled section scanning.
    private int scanCursor;

    BloodstreamShadowPass() {
        for (int i = 0; i < MAX_CASCADES; i++) {
            shadowViewProj[i] = new Matrix4f();
            solidBatches[i] = new BloodstreamTerrainBatch();
            cutoutBatches[i] = new BloodstreamTerrainBatch();
        }
    }

    static int profileAtlasW(int profile) { return ATLAS_W[clampProfile(profile)]; }
    static int profileAtlasH(int profile) { return ATLAS_H[clampProfile(profile)]; }

    void invalidateCache() {
        for (int i = 0; i < MAX_CASCADES; i++) {
            cacheValid[i] = false;
        }
        maxObservedFreeBuffers = 0;
        verifyCountdown = VERIFY_SETTLE_FRAMES;
        dirtyEpoch.incrementAndGet();
    }

    void bumpDirtyEpoch() {
        dirtyEpoch.incrementAndGet();
    }

    /**
     * Computes cascade matrices, culls only dirty cascades (skipping cached {@code c >= 1}
     * completely on steady frames), uploads transient instance/indirect buffers, and prepares
     * {@code shadowViewProj[]} / {@code colorShadowViewProj} / {@code hasColorShadow} BEFORE
     * {@code BsFrameUbo} is written and BEFORE any render pass opens.
     */
    void prepare(
        GpuDevice device,
        CommandEncoder encoder,
        BloodstreamTargets targets,
        ClientLevel level,
        LevelRenderer levelRenderer,
        BloodstreamStatePacket state,
        int dimension,
        boolean hasSectionUpdates,
        double camX,
        double camY,
        double camZ,
        float lightDirX,
        float lightDirY,
        float lightDirZ,
        Matrix4f invViewMat,
        long uboAlign
    ) {
        frameCounter++;
        int profile = clampProfile(state.profile());
        atlasW = ATLAS_W[profile];
        atlasH = ATLAS_H[profile];
        boolean atlasRealloc = targets.ensureShadowAtlas(device, encoder, atlasW, atlasH);
        if (atlasRealloc || cachedProfile != profile) {
            invalidateCache();
            cachedProfile = profile;
        }

        for (int c = 0; c < MAX_CASCADES; c++) {
            solidBatches[c].reset();
            cutoutBatches[c].reset();
            curSectionHash[c] = FNV_OFFSET;
            cascadeDirty[c] = false;
        }
        colorBatch.reset();
        entityProjSlices[0] = null;
        entityProjSlices[1] = null;
        maxSeqIndices = 0;
        hasColorShadow = false;
        lastShadowSections = 0;
        lastShadowDraws = 0;

        // Nether has a bedrock ceiling and no directional sun/moon shadow caster.
        shadowsActive = state.fxShadows() && dimension != 1;
        if (!shadowsActive) {
            cascadeCount = 0;
            shadowMaxDist = 0.0f;
            hasLightBasis = false;
            for (int c = 0; c < MAX_CASCADES; c++) {
                shadowViewProj[c].identity();
                splits[c] = 0.0f;
                int ro = c << 2;
                atlasRect[ro] = 0.0f;
                atlasRect[ro + 1] = 0.0f;
                atlasRect[ro + 2] = 1.0f;
                atlasRect[ro + 3] = 1.0f;
            }
            colorShadowViewProj.identity();
            if (!targets.shadowAtlasCleared) {
                encoder.clearDepthTexture(targets.shadowAtlasTex, 0.0);
                targets.shadowAtlasCleared = true;
                invalidateCache();
            }
            return;
        }

        cascadeCount = CASCADE_COUNT[profile];
        float[] profSplits = SPLITS[profile];
        for (int c = 0; c < MAX_CASCADES; c++) {
            splits[c] = profSplits[c];
        }
        shadowMaxDist = profSplits[cascadeCount - 1];
        lastMaxRadius = shadowMaxDist;
        renderEntityShadows = profile >= BloodstreamStatePacket.PROFILE_ARTERY;
        renderColorShadow = profile >= BloodstreamStatePacket.PROFILE_CRIMSON;
        boolean useCache = state.fxShadowCache() && cascadeCount > 1;

        // Configure atlas tile rectangles (unflipped Vulkan/Renderpearl viewport matches UV directly).
        int cols = cascadeCount == 1 ? 1 : 2;
        int rows = cascadeCount == 4 ? 2 : 1;
        int tileW = atlasW / cols;
        int tileH = atlasH / rows;
        for (int c = 0; c < MAX_CASCADES; c++) {
            int ro = c << 2;
            if (c < cascadeCount) {
                int tx = c % cols;
                int ty = c / cols;
                vpX[c] = tx * tileW;
                vpY[c] = ty * tileH;
                vpSize[c] = tileW;
                atlasRect[ro] = (float) vpX[c] / atlasW;
                atlasRect[ro + 1] = (float) vpY[c] / atlasH;
                atlasRect[ro + 2] = (float) tileW / atlasW;
                atlasRect[ro + 3] = (float) tileH / atlasH;
                zHalf[c] = Math.max(256.0f, splits[c] + 128.0f);
            } else {
                vpX[c] = 0; vpY[c] = 0; vpSize[c] = tileW;
                atlasRect[ro] = 0.0f; atlasRect[ro + 1] = 0.0f;
                atlasRect[ro + 2] = 0.0f; atlasRect[ro + 3] = 0.0f;
                zHalf[c] = 256.0f;
                shadowViewProj[c].identity();
            }
        }

        // Track async section-compile activity so steady frames skip scanning cached far cascades.
        ViewArea viewArea = levelRenderer.viewArea();
        SectionRenderDispatcher dispatcher = levelRenderer.sectionRenderDispatcher();
        RotatingSectionStorage<RenderSection> storage = viewArea != null ? viewArea.getSections() : null;
        if (dispatcher != null) {
            int freeBufs = dispatcher.getFreeBufferCount();
            if (freeBufs > maxObservedFreeBuffers) {
                maxObservedFreeBuffers = freeBufs;
            }
            if (hasSectionUpdates || !dispatcher.isQueueEmpty() || freeBufs < maxObservedFreeBuffers) {
                verifyCountdown = VERIFY_SETTLE_FRAMES;
            } else if (verifyCountdown > 0) {
                verifyCountdown--;
            }
        }
        boolean periodicVerify = (frameCounter & VERIFY_PERIOD_MASK) == 0;

        // Build orthonormal right-handed light basis with +Z pointing toward the sun/moon.
        computeBasis(lightDirX, lightDirY, lightDirZ);
        hasLightBasis = true;
        final double lx = bzX, ly = bzY, lz = bzZ;
        final long epochNow = dirtyEpoch.get();

        double camLx = camX * bxX + camY * bxY + camZ * bxZ;
        double camLy = camX * byX + camY * byY + camZ * byZ;
        double camLz = camX * bzX + camY * bzY + camZ * bzZ;

        // Decide which cascades are dirty before scanning ViewArea.
        int buildMask = 0;
        for (int c = 0; c < cascadeCount; c++) {
            float r = splits[c];
            double texel = (2.0 * r) / vpSize[c];
            boolean reused = false;
            if (useCache && c >= 1 && cacheValid[c]) {
                double[] cb = cachedBasis[c];
                double dlx = lx - cb[6];
                double dly = ly - cb[7];
                double dlz = lz - cb[8];
                if (dlx * dlx + dly * dly + dlz * dlz < SUN_DIR_CACHE_EPS_SQ) {
                    double ccx = camX * cb[0] + camY * cb[1] + camZ * cb[2];
                    double ccy = camX * cb[3] + camY * cb[4] + camZ * cb[5];
                    double ccz = camX * cb[6] + camY * cb[7] + camZ * cb[8];
                    long six = Math.round(ccx / texel);
                    long siy = Math.round(ccy / texel);
                    long siz = Math.round(ccz / Z_SNAP_METERS);
                    if (six == cachedSnapX[c] && siy == cachedSnapY[c] && siz == cachedSnapZ[c]) {
                        boolean needVerify = verifyCountdown > 0 || cachedEpoch[c] != epochNow || periodicVerify;
                        if (!needVerify || storage == null || computeCascadeHash(storage, c) == cachedSectionHash[c]) {
                            reused = true;
                            cachedEpoch[c] = epochNow;
                            float ox = (float) (ccx - six * texel);
                            float oy = (float) (ccy - siy * texel);
                            float oz = (float) (ccz - siz * Z_SNAP_METERS);
                            buildOrthoMatrix(
                                cb[0], cb[1], cb[2], cb[3], cb[4], cb[5], cb[6], cb[7], cb[8],
                                ox, oy, oz, r, zHalf[c], shadowViewProj[c]);
                        }
                    }
                }
            }
            if (!reused) {
                cascadeDirty[c] = true;
                buildMask |= 1 << c;
                long six = Math.round(camLx / texel);
                long siy = Math.round(camLy / texel);
                long siz = Math.round(camLz / Z_SNAP_METERS);
                curSnapX[c] = six;
                curSnapY[c] = siy;
                curSnapZ[c] = siz;
                curOffX[c] = (float) (camLx - six * texel);
                curOffY[c] = (float) (camLy - siy * texel);
                curOffZ[c] = (float) (camLz - siz * Z_SNAP_METERS);
                buildOrthoMatrix(
                    bxX, bxY, bxZ, byX, byY, byZ, bzX, bzY, bzZ,
                    curOffX[c], curOffY[c], curOffZ[c], r, zHalf[c], shadowViewProj[c]);
            }
        }

        // Colored translucent shadow matrix (1024x1024, texel-snapped).
        if (renderColorShadow) {
            double cTexel = (2.0 * COLOR_SHADOW_RADIUS) / BloodstreamTargets.COLOR_SHADOW_SIZE;
            long csx = Math.round(camLx / cTexel);
            long csy = Math.round(camLy / cTexel);
            long csz = Math.round(camLz / Z_SNAP_METERS);
            colorOffX = (float) (camLx - csx * cTexel);
            colorOffY = (float) (camLy - csy * cTexel);
            colorOffZ = (float) (camLz - csz * Z_SNAP_METERS);
            buildOrthoMatrix(
                bxX, bxY, bxZ, byX, byY, byZ, bzX, bzY, bzZ,
                colorOffX, colorOffY, colorOffZ, COLOR_SHADOW_RADIUS, 256.0f, colorShadowViewProj);
        } else {
            colorShadowViewProj.identity();
        }

        // Cull ONLY the dirty cascades (plus optional colored translucent shadow frustum).
        if (storage != null && dispatcher != null && (buildMask != 0 || renderColorShadow)) {
            cullDirtySections(level, storage, dispatcher, buildMask, camX, camY, camZ);
        }

        // Commit cache metadata for every newly built cascade c >= 1.
        for (int c = 1; c < cascadeCount; c++) {
            if ((buildMask & (1 << c)) == 0) {
                continue;
            }
            cachedSnapX[c] = curSnapX[c];
            cachedSnapY[c] = curSnapY[c];
            cachedSnapZ[c] = curSnapZ[c];
            double[] cb = cachedBasis[c];
            cb[0] = bxX; cb[1] = bxY; cb[2] = bxZ;
            cb[3] = byX; cb[4] = byY; cb[5] = byZ;
            cb[6] = bzX; cb[7] = bzY; cb[8] = bzZ;
            cachedBuildCamX[c] = camX;
            cachedBuildCamY[c] = camY;
            cachedBuildCamZ[c] = camZ;
            cachedBuildOffX[c] = curOffX[c];
            cachedBuildOffY[c] = curOffY[c];
            cachedBuildOffZ[c] = curOffZ[c];
            cachedSectionHash[c] = curSectionHash[c];
            cachedEpoch[c] = epochNow;
            cacheValid[c] = true;
        }

        // Upload dirty batches into TransientMemory and track max sequential index count.
        DeviceFeatures features = device.getDeviceInfo().features();
        boolean useMdi = features.drawIndirect() && features.multiDrawIndirect() && features.nonZeroFirstInstance();
        TransientMemory tm = encoder.transientMemory();

        for (int c = 0; c < cascadeCount; c++) {
            if (!cascadeDirty[c]) {
                continue;
            }
            solidBatches[c].upload(tm, useMdi);
            cutoutBatches[c].upload(tm, useMdi);
            maxSeqIndices = Math.max(maxSeqIndices, solidBatches[c].maxSequentialIndexCount());
            maxSeqIndices = Math.max(maxSeqIndices, cutoutBatches[c].maxSequentialIndexCount());
            lastShadowSections += solidBatches[c].sectionCount() + cutoutBatches[c].sectionCount();
        }

        if (renderColorShadow && !colorBatch.isEmpty()) {
            targets.ensureColorShadow(device);
            colorBatch.upload(tm, useMdi);
            maxSeqIndices = Math.max(maxSeqIndices, colorBatch.maxSequentialIndexCount());
            hasColorShadow = true;
        }

        // Upload entity shadow Projection UBOs: shadowViewProj[c] * inv(cameraViewRot).
        if (renderEntityShadows) {
            int entCascades = Math.min(2, cascadeCount);
            for (int c = 0; c < entCascades; c++) {
                if (!cascadeDirty[c]) {
                    continue;
                }
                entityProjScratch.set(shadowViewProj[c]).mul(invViewMat);
                entityProjScratch.get(mat16Scratch);
                try (GpuBufferSlice.MappedView mv = tm.allocateGpuMapped(64L, uboAlign, GpuBuffer.USAGE_UNIFORM)) {
                    ByteBuffer bb = mv.data().order(ByteOrder.LITTLE_ENDIAN);
                    for (int i = 0; i < 16; i++) {
                        bb.putFloat(i << 2, mat16Scratch[i]);
                    }
                    entityProjSlices[c] = mv.slice();
                }
            }
        }
    }

    int maxSequentialIndexCount() {
        return maxSeqIndices;
    }

    /** Executes Pass 0 (single-pass shadow atlas) and optional Pass 0b (colored translucent shadow). */
    void render(
        GpuDevice device,
        CommandEncoder encoder,
        BloodstreamTargets targets,
        BloodstreamPipelines pipelines,
        GpuBufferSlice frameUbo,
        GpuTextureView matLutView,
        GpuTextureView blockAtlasView,
        GpuSampler atlasSampler,
        GpuTextureView whiteDummy,
        FeatureRenderDispatcher.PreparedFrame preparedFrame,
        com.marrow.mc264.RenderpearlWorldBridge terrainBindingsBridge
    ) {
        if (!shadowsActive || cascadeCount <= 0) {
            return;
        }

        boolean allDirty = true;
        boolean anyDirty = false;
        for (int c = 0; c < cascadeCount; c++) {
            if (cascadeDirty[c]) {
                anyDirty = true;
            } else {
                allDirty = false;
            }
        }

        DeviceFeatures features = device.getDeviceInfo().features();
        int maxIndirect = device.getDeviceInfo().limits().maxDrawIndirectDrawCount();
        boolean nonZeroFirstInst = features.nonZeroFirstInstance();

        GpuBuffer seqIb = null;
        IndexType seqIt = null;
        if (maxSeqIndices > 0) {
            RenderSystem.AutoStorageIndexBuffer auto = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            seqIb = auto.getBuffer(maxSeqIndices);
            seqIt = auto.type();
        }

        if (anyDirty) {
            try (RenderPass pass = encoder.createRenderPass(allDirty ? targets.shadowClearDesc : targets.shadowLoadDesc)) {
                pass.setUniform("u0", frameUbo);
                pass.setUniform("u2", matLutView, targets.nearestClamp);
                pass.setUniform("u3", blockAtlasView, atlasSampler);
                pass.setUniform("Sampler0", whiteDummy, targets.nearestClamp);
                if (terrainBindingsBridge != null) {
                    terrainBindingsBridge.bindTerrainUniforms(pass, pipelines.activeTerrainHookPlan());
                }

                for (int c = 0; c < cascadeCount; c++) {
                    if (!cascadeDirty[c]) {
                        continue;
                    }
                    int x = vpX[c];
                    int y = vpY[c];
                    int sz = vpSize[c];
                    pass.setViewport(x, y, sz, sz);
                    pass.enableScissor(x, y, sz, sz);

                    if (!allDirty) {
                        pass.setPipeline(pipelines.depthClear);
                        pass.draw(3, 1, 0, 0);
                        lastShadowDraws++;
                    }

                    if (!solidBatches[c].isEmpty()) {
                        pass.setPipeline(pipelines.shadowTerrainSolid);
                        pushShadowPc(pass, c, 0, 0.0f);
                        lastShadowDraws += solidBatches[c].draw(pass, "u1", seqIb, seqIt, maxIndirect, nonZeroFirstInst);
                    }
                    if (!cutoutBatches[c].isEmpty()) {
                        pass.setPipeline(pipelines.shadowTerrainCutout);
                        pushShadowPc(pass, c, 0, 0.5f);
                        lastShadowDraws += cutoutBatches[c].draw(pass, "u1", seqIb, seqIt, maxIndirect, nonZeroFirstInst);
                    }
                    if (renderEntityShadows && c < 2 && entityProjSlices[c] != null && preparedFrame != null) {
                        RenderSystem.backupProjectionMatrix();
                        try {
                            RenderSystem.setProjectionMatrix(entityProjSlices[c], ProjectionType.ORTHOGRAPHIC);
                            pass.setUniform("Projection", entityProjSlices[c]);
                            preparedFrame.executeSolid(pass);
                        } finally {
                            RenderSystem.restoreProjectionMatrix();
                        }
                        // Restore viewport/scissor in case a feature renderer changed scissor state.
                        pass.setViewport(x, y, sz, sz);
                        pass.enableScissor(x, y, sz, sz);
                    }
                }
                pass.disableScissor();
            }
            targets.shadowAtlasCleared = false;
        }

        if (hasColorShadow && targets.colorShadowDesc != null) {
            try (RenderPass pass = encoder.createRenderPass(targets.colorShadowDesc)) {
                pass.setPipeline(pipelines.shadowColor);
                pass.setUniform("u0", frameUbo);
                pass.setUniform("u2", matLutView, targets.nearestClamp);
                pass.setUniform("u3", blockAtlasView, atlasSampler);
                pushShadowPc(pass, 0, 1, 0.05f);
                lastShadowDraws += colorBatch.draw(pass, "u1", seqIb, seqIt, maxIndirect, nonZeroFirstInst);
            }
        }
    }

    /**
     * Bounded behind-camera shadow-section compilation invoked from {@code LevelExtractor.extract}
     * tail hook (at most {@link #MAX_BEHIND_CAM_COMPILES_PER_FRAME} sections per frame).
     */
    void enqueueBehindCameraSections(Minecraft mc, double camX, double camY, double camZ) {
        if (!hasLightBasis || mc == null || mc.level == null || mc.levelRenderer == null || mc.gameRenderer == null) {
            return;
        }
        ClientLevel level = mc.level;
        ViewArea viewArea = mc.levelRenderer.viewArea();
        SectionRenderDispatcher dispatcher = mc.levelRenderer.sectionRenderDispatcher();
        if (viewArea == null || dispatcher == null || dispatcher.getCompileQueueSize() > 24) {
            return;
        }
        RotatingSectionStorage<RenderSection> storage = viewArea.getSections();
        if (storage == null) {
            return;
        }
        SectionPos center = storage.centerSectionPos();
        if (center == null) {
            return;
        }
        LevelRenderState lrs = mc.gameRenderer.gameRenderState().levelRenderState;
        if (lrs == null || lrs.cameraRenderState == null || lrs.cameraRenderState.pos == null) {
            return;
        }
        // LevelExtractor.extract runs before LevelRenderer.render repositions ViewArea to
        // SectionPos.of(cameraRenderState.pos). Skip enqueueing on any frame where the camera
        // crossed into a new section (or teleported), otherwise compileSections() calls
        // viewArea.getRenderSection(node) after eviction and throws NullPointerException.
        int camSx = SectionPos.blockToSectionCoord(camX);
        int camSz = SectionPos.blockToSectionCoord(camZ);
        int lrsSx = SectionPos.blockToSectionCoord(lrs.cameraRenderState.pos.x);
        int lrsSz = SectionPos.blockToSectionCoord(lrs.cameraRenderState.pos.z);
        if (center.x() != camSx || center.z() != camSz || center.x() != lrsSx || center.z() != lrsSz) {
            return;
        }
        List<SectionUpdateRenderState> updates = lrs.sectionUpdateRenderStates;

        int maxR = Math.min(storage.radius(), Math.max(2, (int) Math.ceil(Math.min(lastMaxRadius, 128.0f) / 16.0f)));
        int minSx = center.x() - maxR;
        int maxSx = center.x() + maxR;
        int minSz = center.z() - maxR;
        int maxSz = center.z() + maxR;
        int minSy = Math.max(storage.minY(), SectionPos.blockToSectionCoord(camY - 48.0));
        int maxSy = Math.min(storage.maxY(), SectionPos.blockToSectionCoord(camY + 80.0));
        if (minSy > maxSy) {
            return;
        }

        int spanX = maxSx - minSx + 1;
        int spanZ = maxSz - minSz + 1;
        int spanY = maxSy - minSy + 1;
        int total = spanX * spanZ * spanY;
        if (total <= 0) {
            return;
        }
        int probeBudget = Math.min(total, 512);
        float limit = Math.min(lastMaxRadius, 128.0f) + SECTION_BOUND_RADIUS;
        ClientChunkCache chunkSource = level.getChunkSource();
        RenderRegionCache regionCache = null;
        int added = 0;

        for (int i = 0; i < probeBudget && added < MAX_BEHIND_CAM_COMPILES_PER_FRAME; i++) {
            int idx = (scanCursor + i) % total;
            int sy = minSy + (idx % spanY);
            int rem = idx / spanY;
            int sx = minSx + (rem % spanX);
            int sz = minSz + (rem / spanX);

            RenderSection sec = storage.getValue(sx, sy, sz);
            if (sec == null || sec.getSectionMesh() != CompiledSectionMesh.UNCOMPILED || sec.hasCompileTaskScheduled()) {
                continue;
            }
            float rx = (float) ((sx << 4) + 8.0 - camX);
            float ry = (float) ((sy << 4) + 8.0 - camY);
            float rz = (float) ((sz << 4) + 8.0 - camZ);
            float px = (float) (rx * bxX + ry * bxY + rz * bxZ);
            float py = (float) (rx * byX + ry * byY + rz * byZ);
            if (Math.abs(px) > limit || Math.abs(py) > limit) {
                continue;
            }
            if (!hasAllNeighborChunks(chunkSource, sx, sz)) {
                continue;
            }
            long node = sec.getSectionNode();
            if (node != SectionPos.asLong(sx, sy, sz) || storage.getValue(node) != sec || containsNode(updates, node)) {
                continue;
            }
            if (regionCache == null) {
                regionCache = new RenderRegionCache();
            }
            updates.add(new SectionUpdateRenderState(node, false, regionCache.createRegion(level, node)));
            added++;
        }
        scanCursor = (scanCursor + probeBudget) % total;
    }

    /**
     * Lock-free hash-only verification of a cached cascade using its exact build-time basis,
     * camera position, and sub-texel offset (zero {@code getRenderSectionSlice} or batch writes;
     * {@code RenderSection.sectionMesh} is swapped atomically only after GPU upload completes).
     */
    private long computeCascadeHash(RotatingSectionStorage<RenderSection> storage, int c) {
        SectionPos center = storage.centerSectionPos();
        if (center == null) {
            return FNV_OFFSET;
        }
        double[] cb = cachedBasis[c];
        final float fbxX = (float) cb[0], fbxY = (float) cb[1], fbxZ = (float) cb[2];
        final float fbyX = (float) cb[3], fbyY = (float) cb[4], fbyZ = (float) cb[5];
        final float fbzX = (float) cb[6], fbzY = (float) cb[7], fbzZ = (float) cb[8];
        final double camX = cachedBuildCamX[c], camY = cachedBuildCamY[c], camZ = cachedBuildCamZ[c];
        final float offX = cachedBuildOffX[c], offY = cachedBuildOffY[c], offZ = cachedBuildOffZ[c];
        final float r = splits[c];
        final float zh = zHalf[c];
        final float lim = r + SECTION_BOUND_RADIUS;
        final float zLim = zh + SECTION_BOUND_RADIUS;

        double extX = Math.abs(cb[0]) * r + Math.abs(cb[3]) * r + Math.abs(cb[6]) * zh + 16.0;
        double extY = Math.abs(cb[1]) * r + Math.abs(cb[4]) * r + Math.abs(cb[7]) * zh + 16.0;
        double extZ = Math.abs(cb[2]) * r + Math.abs(cb[5]) * r + Math.abs(cb[8]) * zh + 16.0;

        int rad = storage.radius();
        int minSx = Math.max(center.x() - rad, SectionPos.blockToSectionCoord(camX - extX));
        int maxSx = Math.min(center.x() + rad, SectionPos.blockToSectionCoord(camX + extX));
        int minSy = Math.max(storage.minY(), SectionPos.blockToSectionCoord(camY - extY));
        int maxSy = Math.min(storage.maxY(), SectionPos.blockToSectionCoord(camY + extY));
        int minSz = Math.max(center.z() - rad, SectionPos.blockToSectionCoord(camZ - extZ));
        int maxSz = Math.min(center.z() + rad, SectionPos.blockToSectionCoord(camZ + extZ));
        if (minSx > maxSx || minSy > maxSy || minSz > maxSz) {
            return FNV_OFFSET;
        }

        final float ryMinAll = (float) ((minSy << 4) + 8.0 - camY);
        final float ryMaxAll = (float) ((maxSy << 4) + 8.0 - camY);
        long hash = FNV_OFFSET;

        for (int sx = minSx; sx <= maxSx; sx++) {
            float rx = (float) ((sx << 4) + 8.0 - camX);
            float rxX = rx * fbxX, rxY = rx * fbyX, rxZ = rx * fbzX;
            for (int sz = minSz; sz <= maxSz; sz++) {
                float rz = (float) ((sz << 4) + 8.0 - camZ);
                float px0 = rxX + rz * fbxZ;
                float py0 = rxY + rz * fbyZ;
                float pz0 = rxZ + rz * fbzZ;
                if (!clipColumnRy(px0 + offX, fbxY, lim + 1.0f,
                    py0 + offY, fbyY, lim + 1.0f,
                    pz0 + offZ, fbzY, zLim + 1.0f,
                    ryMinAll, ryMaxAll, ryRangeScratch)) {
                    continue;
                }
                int syLo = Math.max(minSy, SectionPos.blockToSectionCoord(camY + ryRangeScratch[0]) - 1);
                int syHi = Math.min(maxSy, SectionPos.blockToSectionCoord(camY + ryRangeScratch[1]) + 1);
                for (int sy = syLo; sy <= syHi; sy++) {
                    RenderSection sec = storage.getValue(sx, sy, sz);
                    if (sec == null) {
                        continue;
                    }
                    SectionMesh mesh = sec.getSectionMesh();
                    if (mesh == CompiledSectionMesh.EMPTY || mesh == CompiledSectionMesh.UNCOMPILED
                        || !mesh.hasRenderableLayers()) {
                        continue;
                    }
                    float ry = (float) ((sy << 4) + 8.0 - camY);
                    if (Math.abs(px0 + ry * fbxY + offX) <= lim
                        && Math.abs(py0 + ry * fbyY + offY) <= lim
                        && Math.abs(pz0 + ry * fbzY + offZ) <= zLim) {
                        long meshId = System.identityHashCode(mesh) * 0x9E37_79B9_7F4A_7C15L ^ sec.getSectionNode();
                        hash = (hash ^ meshId) * FNV_PRIME;
                    }
                }
            }
        }
        return hash;
    }

    private void cullDirtySections(
        ClientLevel level,
        RotatingSectionStorage<RenderSection> storage,
        SectionRenderDispatcher dispatcher,
        int buildMask,
        double camX,
        double camY,
        double camZ
    ) {
        SectionPos center = storage.centerSectionPos();
        if (center == null) {
            return;
        }

        // Size the scan AABB strictly to the largest DIRTY cascade (or colorShadow when active).
        float outerR = renderColorShadow ? COLOR_SHADOW_RADIUS : 0.0f;
        float outerZ = renderColorShadow ? 256.0f : 0.0f;
        for (int c = 0; c < cascadeCount; c++) {
            if ((buildMask & (1 << c)) != 0) {
                if (splits[c] > outerR) outerR = splits[c];
                if (zHalf[c] > outerZ) outerZ = zHalf[c];
            }
        }
        if (outerR <= 0.0f) {
            return;
        }

        // World-space AABB enclosing the largest dirty light-space ortho box.
        double extX = Math.abs(bxX) * outerR + Math.abs(byX) * outerR + Math.abs(bzX) * outerZ + 16.0;
        double extY = Math.abs(bxY) * outerR + Math.abs(byY) * outerR + Math.abs(bzY) * outerZ + 16.0;
        double extZ = Math.abs(bxZ) * outerR + Math.abs(byZ) * outerR + Math.abs(bzZ) * outerZ + 16.0;

        int rad = storage.radius();
        int minSx = Math.max(center.x() - rad, SectionPos.blockToSectionCoord(camX - extX));
        int maxSx = Math.min(center.x() + rad, SectionPos.blockToSectionCoord(camX + extX));
        int minSy = Math.max(storage.minY(), SectionPos.blockToSectionCoord(camY - extY));
        int maxSy = Math.min(storage.maxY(), SectionPos.blockToSectionCoord(camY + extY));
        int minSz = Math.max(center.z() - rad, SectionPos.blockToSectionCoord(camZ - extZ));
        int maxSz = Math.min(center.z() + rad, SectionPos.blockToSectionCoord(camZ + extZ));
        if (minSx > maxSx || minSy > maxSy || minSz > maxSz) {
            return;
        }

        final int texelBytes = BindGroupLayouts.TERRAIN_VERTEX_TEXEL_FORMAT.blockSize();
        final int solidFaceSize = ChunkSectionLayer.SOLID.vertexBufferFaceSize();
        final int cutoutFaceSize = ChunkSectionLayer.CUTOUT.vertexBufferFaceSize();
        final int transFaceSize = ChunkSectionLayer.TRANSLUCENT.vertexBufferFaceSize();
        final float fbxX = (float) bxX, fbxY = (float) bxY, fbxZ = (float) bxZ;
        final float fbyX = (float) byX, fbyY = (float) byY, fbyZ = (float) byZ;
        final float fbzX = (float) bzX, fbzY = (float) bzY, fbzZ = (float) bzZ;
        final float colorLim = COLOR_SHADOW_RADIUS + SECTION_BOUND_RADIUS;
        final float colorZLim = 256.0f + SECTION_BOUND_RADIUS;
        // Include max sub-texel/Z-snap offset (<= 2.5 m) so column clipping is strictly conservative.
        final float slabRLim = outerR + SECTION_BOUND_RADIUS + 2.0f;
        final float slabZLim = outerZ + SECTION_BOUND_RADIUS + (float) Z_SNAP_METERS;
        final float ryMinAll = (float) ((minSy << 4) + 8.0 - camY);
        final float ryMaxAll = (float) ((maxSy << 4) + 8.0 - camY);
        final ClientChunkCache chunkSource = (renderColorShadow && level != null) ? level.getChunkSource() : null;

        dispatcher.lock();
        try {
            for (int sx = minSx; sx <= maxSx; sx++) {
                float rx = (float) ((sx << 4) + 8.0 - camX);
                float rxX = rx * fbxX, rxY = rx * fbyX, rxZ = rx * fbzX;
                for (int sz = minSz; sz <= maxSz; sz++) {
                    float rz = (float) ((sz << 4) + 8.0 - camZ);
                    float px0 = rxX + rz * fbxZ;
                    float py0 = rxY + rz * fbyZ;
                    float pz0 = rxZ + rz * fbzZ;
                    if (!clipColumnRy(px0, fbxY, slabRLim, py0, fbyY, slabRLim, pz0, fbzY, slabZLim,
                        ryMinAll, ryMaxAll, ryRangeScratch)) {
                        continue;
                    }
                    int syLo = Math.max(minSy, SectionPos.blockToSectionCoord(camY + ryRangeScratch[0]) - 1);
                    int syHi = Math.min(maxSy, SectionPos.blockToSectionCoord(camY + ryRangeScratch[1]) + 1);
                    LevelChunk colChunk = null;
                    boolean colChunkFetched = false;

                    for (int sy = syLo; sy <= syHi; sy++) {
                        RenderSection sec = storage.getValue(sx, sy, sz);
                        if (sec == null) {
                            continue;
                        }
                        SectionMesh mesh = sec.getSectionMesh();
                        if (mesh == CompiledSectionMesh.EMPTY || mesh == CompiledSectionMesh.UNCOMPILED
                            || !mesh.hasRenderableLayers()) {
                            continue;
                        }
                        float ry = (float) ((sy << 4) + 8.0 - camY);
                        float px = px0 + ry * fbxY;
                        float py = py0 + ry * fbyY;
                        float pz = pz0 + ry * fbzY;

                        int mask = 0;
                        for (int c = 0; c < cascadeCount; c++) {
                            if ((buildMask & (1 << c)) == 0) {
                                continue;
                            }
                            float lim = splits[c] + SECTION_BOUND_RADIUS;
                            if (Math.abs(px + curOffX[c]) <= lim
                                && Math.abs(py + curOffY[c]) <= lim
                                && Math.abs(pz + curOffZ[c]) <= zHalf[c] + SECTION_BOUND_RADIUS) {
                                mask |= 1 << c;
                            }
                        }
                        boolean inColor = renderColorShadow
                            && mesh.hasTranslucentGeometry()
                            && Math.abs(px + colorOffX) <= colorLim
                            && Math.abs(py + colorOffY) <= colorLim
                            && Math.abs(pz + colorOffZ) <= colorZLim;
                        if (inColor && chunkSource != null) {
                            if (!colChunkFetched) {
                                colChunk = chunkSource.getChunk(sx, sz, ChunkStatus.FULL, false);
                                colChunkFetched = true;
                            }
                            if (colChunk != null) {
                                int secIdx = level.getSectionIndexFromSectionY(sy);
                                if (secIdx >= 0 && secIdx < colChunk.getSectionsCount()) {
                                    LevelChunkSection lcs = colChunk.getSection(secIdx);
                                    if (lcs == null || lcs.hasOnlyAir() || !lcs.maybeHas(IS_COLOR_SHADOW_CASTER)) {
                                        inColor = false;
                                    }
                                } else {
                                    inColor = false;
                                }
                            }
                        }
                        if (mask == 0 && !inColor) {
                            continue;
                        }

                        BlockPos origin = sec.getRenderOrigin();
                        int ox = origin.getX();
                        int oy = origin.getY();
                        int oz = origin.getZ();

                        if (mask != 0) {
                            // Hash matches computeCascadeHash() identically for cascades c >= 1.
                            if ((mask & ~1) != 0) {
                                long meshId = System.identityHashCode(mesh) * 0x9E37_79B9_7F4A_7C15L ^ sec.getSectionNode();
                                for (int c = 1; c < cascadeCount; c++) {
                                    if ((mask & (1 << c)) != 0) {
                                        curSectionHash[c] = (curSectionHash[c] ^ meshId) * FNV_PRIME;
                                    }
                                }
                            }

                            SectionMesh.SectionDraw sDraw = mesh.getSectionDraw(ChunkSectionLayer.SOLID);
                            RenderSectionBufferSlice sSlice = sDraw != null
                                ? dispatcher.getRenderSectionSlice(mesh, ChunkSectionLayer.SOLID) : null;
                            int sFace = 0, sBaked = 0;
                            if (sDraw != null && sSlice != null) {
                                long faces = Long.divideUnsigned(sDraw.indexCount(), 6L);
                                long vOff = sSlice.vertexBufferOffset();
                                sFace = (int) Long.divideUnsigned(vOff, texelBytes);
                                sBaked = (int) Long.divideUnsigned(vOff + faces * solidFaceSize, texelBytes);
                            } else {
                                sDraw = null;
                            }

                            SectionMesh.SectionDraw cDraw = mesh.getSectionDraw(ChunkSectionLayer.CUTOUT);
                            RenderSectionBufferSlice cSlice = cDraw != null
                                ? dispatcher.getRenderSectionSlice(mesh, ChunkSectionLayer.CUTOUT) : null;
                            int cFace = 0, cBaked = 0;
                            if (cDraw != null && cSlice != null) {
                                long faces = Long.divideUnsigned(cDraw.indexCount(), 6L);
                                long vOff = cSlice.vertexBufferOffset();
                                cFace = (int) Long.divideUnsigned(vOff, texelBytes);
                                cBaked = (int) Long.divideUnsigned(vOff + faces * cutoutFaceSize, texelBytes);
                            } else {
                                cDraw = null;
                            }

                            if (sDraw != null || cDraw != null) {
                                for (int c = 0; c < cascadeCount; c++) {
                                    if ((mask & (1 << c)) == 0) {
                                        continue;
                                    }
                                    if (sDraw != null) {
                                        solidBatches[c].add(
                                            sSlice.vertexBuffer(), null, null,
                                            ox, oy, oz, 1.0f, sFace, sBaked, sDraw.indexCount(), 0, false);
                                    }
                                    if (cDraw != null) {
                                        cutoutBatches[c].add(
                                            cSlice.vertexBuffer(), null, null,
                                            ox, oy, oz, 1.0f, cFace, cBaked, cDraw.indexCount(), 0, false);
                                    }
                                }
                            }
                        }

                        if (inColor) {
                            SectionMesh.SectionDraw tDraw = mesh.getSectionDraw(ChunkSectionLayer.TRANSLUCENT);
                            if (tDraw != null) {
                                RenderSectionBufferSlice tSlice = dispatcher.getRenderSectionSlice(mesh, ChunkSectionLayer.TRANSLUCENT);
                                if (tSlice != null && (!tDraw.hasCustomIndexBuffer() || tSlice.indexBuffer() != null)) {
                                    long faces = Long.divideUnsigned(tDraw.indexCount(), 6L);
                                    long vOff = tSlice.vertexBufferOffset();
                                    int tFace = (int) Long.divideUnsigned(vOff, texelBytes);
                                    int tBaked = (int) Long.divideUnsigned(vOff + faces * transFaceSize, texelBytes);
                                    GpuBuffer ib = null;
                                    IndexType it = null;
                                    int firstIdx = 0;
                                    if (tDraw.hasCustomIndexBuffer()) {
                                        ib = tSlice.indexBuffer();
                                        it = tDraw.indexType();
                                        firstIdx = (int) (tSlice.indexBufferOffset() / it.bytes);
                                    }
                                    colorBatch.add(
                                        tSlice.vertexBuffer(), ib, it,
                                        ox, oy, oz, 1.0f, tFace, tBaked, tDraw.indexCount(), firstIdx, false);
                                }
                            }
                        }
                    }
                }
            }
        } finally {
            dispatcher.unlock();
        }
    }

    /**
     * Intersects a vertical section column {@code ry in [lo, hi]} with the three light-space slabs
     * {@code |p0 + ry * dy| <= lim}. Returns {@code false} when the entire column misses the box.
     */
    private static boolean clipColumnRy(
        float px0, float dx, float limX,
        float py0, float dy, float limY,
        float pz0, float dz, float limZ,
        float lo, float hi,
        float[] out
    ) {
        if (Math.abs(dx) < 1.0e-5f) {
            if (Math.abs(px0) > limX) return false;
        } else {
            float inv = 1.0f / dx;
            float a = (-limX - px0) * inv;
            float b = (limX - px0) * inv;
            if (a > b) { float t = a; a = b; b = t; }
            if (a > lo) lo = a;
            if (b < hi) hi = b;
            if (lo > hi) return false;
        }
        if (Math.abs(dy) < 1.0e-5f) {
            if (Math.abs(py0) > limY) return false;
        } else {
            float inv = 1.0f / dy;
            float a = (-limY - py0) * inv;
            float b = (limY - py0) * inv;
            if (a > b) { float t = a; a = b; b = t; }
            if (a > lo) lo = a;
            if (b < hi) hi = b;
            if (lo > hi) return false;
        }
        if (Math.abs(dz) < 1.0e-5f) {
            if (Math.abs(pz0) > limZ) return false;
        } else {
            float inv = 1.0f / dz;
            float a = (-limZ - pz0) * inv;
            float b = (limZ - pz0) * inv;
            if (a > b) { float t = a; a = b; b = t; }
            if (a > lo) lo = a;
            if (b < hi) hi = b;
            if (lo > hi) return false;
        }
        out[0] = lo;
        out[1] = hi;
        return true;
    }

    private static boolean hasAllNeighborChunks(ClientChunkCache cache, int sx, int sz) {
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                if (cache.getChunk(sx + dx, sz + dz, ChunkStatus.FULL, false) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean containsNode(List<SectionUpdateRenderState> list, long node) {
        for (int i = 0, n = list.size(); i < n; i++) {
            if (list.get(i).sectionNode() == node) {
                return true;
            }
        }
        return false;
    }

    private void pushShadowPc(RenderPass pass, int cascadeIdx, int isColorPass, float alphaCutoff) {
        pcScratch.clear();
        pcScratch.putInt(cascadeIdx);
        pcScratch.putInt(isColorPass);
        pcScratch.putFloat(alphaCutoff);
        pcScratch.putFloat(0.0f);
        pcScratch.flip();
        pass.pushConstants(pcScratch);
    }

    private void computeBasis(double lx, double ly, double lz) {
        double[] b = basisFor(lx, ly, lz);
        bxX = b[0]; bxY = b[1]; bxZ = b[2];
        byX = b[3]; byY = b[4]; byZ = b[5];
        bzX = b[6]; bzY = b[7]; bzZ = b[8];
    }

    private double[] basisFor(double lx, double ly, double lz) {
        double len = Math.sqrt(lx * lx + ly * ly + lz * lz);
        double zx, zy, zz;
        if (len < 1.0e-8) {
            zx = 0.0; zy = 1.0; zz = 0.0;
        } else {
            zx = lx / len; zy = ly / len; zz = lz / len;
        }
        double ux = 0.0, uy = Math.abs(zy) > 0.99 ? 0.0 : 1.0, uz = Math.abs(zy) > 0.99 ? 1.0 : 0.0;
        // xAxis = normalize(cross(up, zAxis))
        double xx = uy * zz - uz * zy;
        double xy = uz * zx - ux * zz;
        double xz = ux * zy - uy * zx;
        double xLen = Math.sqrt(xx * xx + xy * xy + xz * xz);
        xx /= xLen; xy /= xLen; xz /= xLen;
        // yAxis = cross(zAxis, xAxis)
        double yx = zy * xz - zz * xy;
        double yy = zz * xx - zx * xz;
        double yz = zx * xy - zy * xx;

        basisScratch[0] = xx; basisScratch[1] = xy; basisScratch[2] = xz;
        basisScratch[3] = yx; basisScratch[4] = yy; basisScratch[5] = yz;
        basisScratch[6] = zx; basisScratch[7] = zy; basisScratch[8] = zz;
        return basisScratch;
    }

    private void buildOrthoMatrix(
        double xx, double xy, double xz,
        double yx, double yy, double yz,
        double zx, double zy, double zz,
        float offX, float offY, float offZ,
        float radius, float zHalfExtent,
        Matrix4f out
    ) {
        // Column-major JOML Matrix4f: rows are xAxis, yAxis, zAxis; translation is (offX, offY, offZ).
        viewScratch.set(
            (float) xx, (float) yx, (float) zx, 0.0f,
            (float) xy, (float) yy, (float) zy, 0.0f,
            (float) xz, (float) yz, (float) zz, 0.0f,
            offX, offY, offZ, 1.0f);
        // Reversed-Z [1..0]: z_view = +zHalfExtent (closest to sun) -> 1.0, -zHalfExtent -> 0.0.
        orthoScratch.setOrtho(-radius, radius, -radius, radius, zHalfExtent, -zHalfExtent, true);
        out.set(orthoScratch).mul(viewScratch);
    }

    private static int clampProfile(int p) {
        return p < 0 ? 0 : Math.min(p, 4);
    }
}