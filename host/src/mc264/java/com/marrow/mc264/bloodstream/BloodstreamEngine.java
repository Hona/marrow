package com.marrow.mc264.bloodstream;

import com.marrow.hostcore.BloodstreamStatePacket;
import com.marrow.hostcore.BszpBundle;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.mc264.MarrowBlock;
import com.marrow.mc264.Mc264WeatherControl;
import com.marrow.mc264.RenderpearlWorldBridge;
import com.marrow.mc264.TerrainShaderHooks;
import com.marrow.mc264.bloodstream.zip.BloodstreamZipRunner;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.function.Predicate;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSectionBufferSlice;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.EasingType;
import net.minecraft.util.Util;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.BeaconBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TripWireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.level.material.WaterFluid;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3fc;
import org.joml.Vector4f;

/**
 * Bloodstream v2 native Renderpearl deferred + forward-HDR shader engine for Minecraft
 * {@code 26.4.1} (Vulkan + Metal 3, zero reflection, zero OpenGL, zero other mod loaders).
 */
public final class BloodstreamEngine implements AutoCloseable {
    /** Config key advertised on client init so the Blood runtime emits {@code BSV2} packets. */
    public static final String CFG_V2_HOST = "bloodstream.v2_host";
    /** Ephemeral config key reporting external {@code .zip} shaderpack status. */
    public static final String CFG_ZIP_STATUS = "bloodstream.zip_status";
    /** Ephemeral config key reporting the latest external {@code .zip} shaderpack error. */
    public static final String CFG_ZIP_ERROR = "bloodstream.zip_error";

    private static final int FRAME_UBO_BYTES = 1792;
    /** Host-only {@code BsFrame.ctrl.x} bit: {@code voxelLight} is valid and has at least one emitter. */
    private static final int HOST_FLAG_HAS_EMITTERS = 1 << 28;
    /** Host-only {@code BsFrame.ctrl.x} bit: {@code giDepthView[curr]} holds valid half-res linear depth. */
    private static final int HOST_FLAG_HAS_HALF_DEPTH = 1 << 29;
    /** Host-only {@code BsFrame.ctrl.x} bit mirroring {@link com.marrow.mc264.TerrainShaderAccel#compactQuadActive}. */
    private static final int HOST_FLAG_COMPACT_QUAD = 1 << 30;
    private static final int HOST_FLAG_MASK =
        HOST_FLAG_HAS_EMITTERS | HOST_FLAG_HAS_HALF_DEPTH | HOST_FLAG_COMPACT_QUAD;
    /** Throttle idle {@code mainColor -> prevFinalTex} snapshots to ~30 Hz when the drawer is closed. */
    private static final long PREV_FINAL_IDLE_INTERVAL_NS = 33_000_000L;
    private static final float Z_NEAR = 0.05f;
    private static final float TWO_PI = (float) (Math.PI * 2.0);
    private static final float SUN_TILT_COS = (float) Math.cos(Math.toRadians(22.0));
    private static final float SUN_TILT_SIN = (float) Math.sin(Math.toRadians(22.0));
    private static final double TELEPORT_DIST_SQ = 16.0 * 16.0;
    private static final float SKY_LUT_EPS = 1.0e-4f;
    private static final boolean DEBUG_CPU = Boolean.getBoolean("bs.debug.cpu");
    // Exact MC 26.4.1 Overworld day timeline easing (data/minecraft/timeline/day.json, Timelines.OVERWORLD_DAY).
    private static final EasingType SUN_ANGLE_EASING = EasingType.symmetricCubicBezier(0.362f, 0.241f);

    // Quality profile lookup tables (GI slice/step counts tuned for temporal accumulation;
    // shadow/cloud/vol/SSR/atlas parameters remain at full CONTRACT.md Section 2 quality).
    private static final float[] Q_SHADOW_TAPS = { 4f, 8f, 12f, 16f, 24f };
    private static final float[] Q_USE_PCSS = { 0f, 0f, 0f, 1f, 1f };
    private static final float[] Q_GI_SLICES = { 0f, 1f, 2f, 2f, 3f };
    private static final float[] Q_GI_STEPS = { 0f, 4f, 4f, 6f, 8f };
    private static final float[] Q_CLOUD_STEPS = { 6f, 10f, 14f, 20f, 28f };
    private static final float[] Q_VOL_STEPS = { 0f, 8f, 12f, 16f, 24f };
    private static final float[] Q_SSR_STEPS = { 0f, 12f, 16f, 24f, 32f };
    private static final float[] Q_CONTACT_SHADOW = { 0f, 0f, 1f, 1f, 1f };

    // Precomputed 8-phase Halton(2, 3) offsets centered on [-0.5, +0.5].
    private static final float[] HALTON_X = new float[8];
    private static final float[] HALTON_Y = new float[8];

    static {
        for (int i = 0; i < 8; i++) {
            HALTON_X[i] = halton(i + 1, 2) - 0.5f;
            HALTON_Y[i] = halton(i + 1, 3) - 0.5f;
        }
    }

    private final Object stateLock = new Object();
    private final BloodstreamStatePacket incomingState = new BloodstreamStatePacket();
    private final BloodstreamStatePacket frameState = new BloodstreamStatePacket();
    private volatile boolean active;
    private volatile boolean stateDirty;
    private volatile long pendingSwapStartNs;
    private int lastIncomingPackChangeSeq = -1;
    private volatile int lastRenderedPackChangeSeq = -1;

    private final BloodstreamNoise noise = new BloodstreamNoise();
    private final BloodstreamMaterialAtlas materialAtlas = new BloodstreamMaterialAtlas();
    private final BloodstreamVoxelLight voxelLight = new BloodstreamVoxelLight();
    private final BloodstreamTargets targets = new BloodstreamTargets();
    private final BloodstreamPipelines pipelines = new BloodstreamPipelines();
    private final BloodstreamShadowPass shadowPass = new BloodstreamShadowPass();
    private final BloodstreamProfiler profiler = new BloodstreamProfiler();
    private final BloodstreamZipRunner zipRunner = new BloodstreamZipRunner();
    private volatile HostCoreRuntime lastRuntime;
    private volatile boolean zipWanted;
    private volatile boolean zipReady;
    private volatile BszpBundle.BsznPacket pendingBszn;
    private int lastQueuedBsznSeq;
    private volatile int loadedZipPackNum;
    private boolean zipRenderFailed;

    // O(palette) predicates via LevelChunkSection.maybeHas so the split water/glass translucent
    // pass only runs when both water and non-water translucent terrain are visible in the frame.
    private static final Predicate<BlockState> IS_WATER_TRANSLUCENT = st ->
        st.getFluidState().getType() instanceof WaterFluid || st.getBlock() == Blocks.WATER_CAULDRON;
    private static final Predicate<BlockState> IS_NON_WATER_TRANSLUCENT = st -> {
        Block b = st.getBlock();
        return b instanceof HalfTransparentBlock
            || b == Blocks.GLASS_PANE
            || b instanceof StainedGlassPaneBlock
            || b instanceof NetherPortalBlock
            || b instanceof BeaconBlock
            || b instanceof TripWireBlock
            || b == Blocks.REDSTONE_WIRE
            || b == Blocks.BRITTLE_ICE
            || b instanceof MarrowBlock;
    };

    // Reusable zero-alloc main-camera terrain batches.
    private final BloodstreamTerrainBatch gbufSolidBatch = new BloodstreamTerrainBatch();
    private final BloodstreamTerrainBatch gbufCutoutBatch = new BloodstreamTerrainBatch();
    private final BloodstreamTerrainBatch transBatch = new BloodstreamTerrainBatch();
    private boolean transHasWater;
    private boolean transHasNonWater;

    // Render-thread matrix & push-constant scratch.
    private final Matrix4f unjitteredProj = new Matrix4f();
    private final Matrix4f jitteredProj = new Matrix4f();
    private final Matrix4f viewMat = new Matrix4f();
    private final Matrix4f invViewMat = new Matrix4f();
    private final Matrix4f invProjMat = new Matrix4f();
    private final Matrix4f viewProj = new Matrix4f();
    private final Matrix4f invViewProj = new Matrix4f();
    private final Matrix4f unjitteredViewProj = new Matrix4f();
    private final Matrix4f prevViewProj = new Matrix4f();
    private final Matrix4f viewToPrevClip = new Matrix4f();
    private final float[] mat16 = new float[16];
    private final ByteBuffer bloomDownPc = ByteBuffer.allocateDirect(BloodstreamPipelines.BLOOM_DOWN_PC_BYTES)
        .order(ByteOrder.LITTLE_ENDIAN);
    private final ByteBuffer bloomUpPc = ByteBuffer.allocateDirect(BloodstreamPipelines.BLOOM_UP_PC_BYTES)
        .order(ByteOrder.LITTLE_ENDIAN);
    private final ByteBuffer waterPc = ByteBuffer.allocateDirect(BloodstreamPipelines.WATER_PC_BYTES)
        .order(ByteOrder.LITTLE_ENDIAN);
    private final BlockPos.MutableBlockPos eyePosScratch = new BlockPos.MutableBlockPos();

    // Temporal / smoothing state.
    private boolean hasCapturedProj;
    private float jitterNdcX;
    private float jitterNdcY;
    private float prevJitterNdcX;
    private float prevJitterNdcY;
    private float prevSplitPos = -1.0f;
    private int frameIndex;
    private int pingPong;
    private boolean historyReady;
    private boolean prevHdrValid;
    private boolean prevHdrFromFallback;
    private boolean prevRunGi;
    private boolean prevRunVol;
    private double prevCamX;
    private double prevCamY;
    private double prevCamZ;
    private int prevDimension = Integer.MIN_VALUE;
    private ClientLevel prevLevel;
    private long lastFrameNs;
    private long lastPrevFinalNs;
    private double accumTimeSec;
    private float wetnessSmooth;
    private float eyeSkySmooth = 1.0f;
    private volatile float lightningFlash;
    private volatile boolean unsupportedDepthFormat;
    private boolean loggedDepthFormatMismatch;
    private boolean loggedRuntimeError;

    // Cached skyLut inputs (skip Pass 2 when unchanged).
    private float skySunX, skySunY, skySunZ;
    private float skyMoonX, skyMoonY, skyMoonZ, skyMoonBright;
    private float skyRain, skyThunder, skyFlash, skyEndFlash;
    private float skyFogR, skyFogG, skyFogB;
    private double skyCamY;
    private int skyDim = Integer.MIN_VALUE;
    private int skyPack = -1;
    private int skyStateSeq = -1;

    // Optional 1 Hz CPU probe (enabled only via -Dbs.debug.cpu=true).
    private long dbgLastPrintNs;
    private long dbgFrames;
    private long dbgTotalNs, dbgShadowNs, dbgTerrainNs, dbgRecordNs;

    /** Fast volatile check used by render hooks (zero lock, zero allocation). */
    public boolean isActive() {
        return !unsupportedDepthFormat && ((active && !pipelines.isCompileFailed()) || (zipWanted && zipReady));
    }

    /** Returns {@code true} when native Bloodstream v2 (not an external {@code BSZP} pack) is active. */
    public boolean isNativeActive() {
        return !unsupportedDepthFormat && active && !pipelines.isCompileFailed() && !zipWanted;
    }

    /** Returns {@code true} when an external {@code BSZP} {@code .zip} shaderpack is active and ready. */
    public boolean isZipActive() {
        return !unsupportedDepthFormat && zipWanted && zipReady;
    }

    /** Returns {@code true} when vanilla OIT should be bypassed (Bloodstream active). */
    public boolean shouldSkipVanillaOit() {
        return isActive();
    }

    /** Returns {@code true} when vanilla sky/cloud passes should be skipped (Bloodstream active). */
    public boolean shouldSkipVanillaSkyOrClouds() {
        return isActive();
    }

    /**
     * Parses and stores a 512-byte {@code BSV2} state packet intercepted by
     * {@link RenderpearlWorldBridge}.
     */
    public boolean applyStatePacket(ByteBuffer packet) {
        long now = System.nanoTime();
        synchronized (stateLock) {
            if (!incomingState.parse(packet)) {
                return false;
            }
            int pcs = incomingState.packChangeSeq();
            boolean wantNative = incomingState.shouldRender();
            boolean wantZip = incomingState.shouldRenderZip();
            if (pcs != lastIncomingPackChangeSeq) {
                lastIncomingPackChangeSeq = pcs;
                // Only time live in-world swaps after the first rendered frame (avoids title-screen boot delay).
                if (lastRenderedPackChangeSeq >= 0 && (wantNative || wantZip)) {
                    pendingSwapStartNs = now;
                } else {
                    pendingSwapStartNs = 0L;
                }
            } else if (!wantNative && !wantZip) {
                pendingSwapStartNs = 0L;
            }
            stateDirty = true;
            active = wantNative && !unsupportedDepthFormat && !pipelines.isCompileFailed();
            zipWanted = wantZip && !unsupportedDepthFormat;
            if (wantZip && loadedZipPackNum != 0
                && incomingState.activePack() >= BloodstreamStatePacket.ZIP_PACK_ID_BASE) {
                if (incomingState.activePack() != loadedZipPackNum) {
                    zipReady = false;
                } else if (pendingBszn == null && !zipRenderFailed && !unsupportedDepthFormat && zipRunner.isLoaded()) {
                    zipReady = true;
                }
            }
            return true;
        }
    }

    /** Attaches the host runtime so render-thread {@code BSZN} loads can report status and diagnostics. */
    public void setRuntime(HostCoreRuntime runtime) {
        this.lastRuntime = runtime;
    }

    /**
     * Parses and queues an inline {@code BSZN} v1 {@code .bszp} bundle notification packet
     * intercepted by {@link RenderpearlWorldBridge} ({@code subop = 21}). Actual file reading,
     * SPIR-V compilation, and GPU unload execute on the render thread.
     */
    public boolean applyZipPacket(ByteBuffer packet) {
        final BszpBundle.BsznPacket pkt;
        try {
            pkt = BszpBundle.parseBszn(packet);
        } catch (IllegalArgumentException | NullPointerException ex) {
            String msg = "Rejected malformed BSZN packet: " + ex.getMessage();
            System.err.println("[bloodstream-zip] WARN: " + msg);
            HostCoreRuntime rt = this.lastRuntime;
            if (rt != null) {
                rt.diagnostics().warn("BSZ_BAD_BSZN", msg);
            }
            return false;
        }
        long now = System.nanoTime();
        synchronized (stateLock) {
            if (pkt.seq() != 0 && pkt.seq() == lastQueuedBsznSeq) {
                return true;
            }
            lastQueuedBsznSeq = pkt.seq();
            pendingBszn = pkt;
            if (pkt.isClear()) {
                zipReady = false;
            } else if (lastRenderedPackChangeSeq >= 0) {
                pendingSwapStartNs = now;
            } else {
                pendingSwapStartNs = 0L;
            }
        }
        return true;
    }

    /** Forwards a validated {@code BSUV} v1 custom-uniform frame packet to the {@code .zip} runner. */
    public int applyBsuvPacket(ByteBuffer packet) {
        return zipRunner.applyBsuv(packet);
    }

    private void applyPendingBszn(Minecraft mc, GpuDevice device, HostCoreRuntime runtime) {
        BszpBundle.BsznPacket pkt;
        synchronized (stateLock) {
            pkt = this.pendingBszn;
            if (pkt == null) {
                return;
            }
            this.pendingBszn = null;
        }
        if (pkt.isClear()) {
            zipRunner.unload();
            loadedZipPackNum = 0;
            zipRenderFailed = false;
            zipReady = false;
            return;
        }
        if (mc == null || mc.gameDirectory == null || device == null) {
            failZipLoad(runtime, "missing gameDirectory or GpuDevice for BSZP load");
            return;
        }
        Path gameDir = mc.gameDirectory.toPath();
        Path cacheDir = gameDir.resolve(".marrow").resolve("shader-cache");
        final byte[] bytes;
        try {
            bytes = BszpBundle.readCachedBundle(gameDir, pkt.path());
        } catch (IOException | IllegalArgumentException ex) {
            failZipLoad(runtime, "failed to read cached BSZP bundle: " + ex.getMessage());
            return;
        }
        boolean ok = zipRunner.loadBundle(device, cacheDir, bytes, runtime);
        if (!ok) {
            String detail = zipRunner.lastError();
            failZipLoad(runtime, detail != null && !detail.isBlank() ? detail : "loadBundle returned false");
            return;
        }
        synchronized (stateLock) {
            loadedZipPackNum = pkt.packIdNum();
            zipRenderFailed = false;
            zipReady = !unsupportedDepthFormat
                && pendingBszn == null
                && incomingState.activePack() == pkt.packIdNum();
        }
        profiler.recordSwapUs(Math.round(zipRunner.lastLoadMs() * 1000.0));
        System.out.printf(java.util.Locale.ROOT,
            "[bloodstream-zip] Loaded '%s' (pack=%d, profile='%s', passes=%d, skipped=%d, hits=%d, misses=%d, compactQuad=%s, %.1f ms)%n",
            zipRunner.loadedPackId(), pkt.packIdNum(), zipRunner.loadedProfileName(),
            zipRunner.lastCompiledPassCount(), zipRunner.lastSkippedPassCount(),
            zipRunner.lastCacheHits(), zipRunner.lastCacheMisses(),
            zipRunner.isCompiledCompactQuad(), zipRunner.lastLoadMs());
        publishZipStatus(runtime, "loaded", "");
    }

    private void failZipLoad(HostCoreRuntime runtime, String reason) {
        zipRunner.unload();
        loadedZipPackNum = 0;
        zipRenderFailed = true;
        zipReady = false;
        String clean = sanitizeZipStatus(reason);
        System.err.println("[bloodstream-zip] ERROR: " + clean + " (falling back to vanilla)");
        if (runtime != null) {
            runtime.diagnostics().error("BSZ_LOAD_FAIL", clean);
        }
        publishZipStatus(runtime, "error", clean);
        profiler.publishError(runtime);
    }

    private static void publishZipStatus(HostCoreRuntime runtime, String status, String err) {
        if (runtime == null) {
            return;
        }
        runtime.setConfig(CFG_ZIP_STATUS, status);
        runtime.setConfig(CFG_ZIP_ERROR, sanitizeZipStatus(err));
    }

    private static String sanitizeZipStatus(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        final int maxUtf8Bytes = 480;
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxUtf8Bytes));
        int utf8Bytes = 0;
        int len = raw.length();
        for (int i = 0; i < len; ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (cp < 0x20 || cp == 0x7F || (cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE)) {
                cp = ' ';
            }
            int add = cp <= 0x7F ? 1 : (cp <= 0x7FF ? 2 : (cp <= 0xFFFF ? 3 : 4));
            if (utf8Bytes + add > maxUtf8Bytes) {
                break;
            }
            sb.appendCodePoint(cp);
            utf8Bytes += add;
        }
        return sb.toString().trim();
    }

    /** Hooked on {@code TextureAtlas.upload} (tail). */
    public void onTextureAtlasUpload(TextureAtlas atlas, SpriteLoader.Preparations prep) {
        materialAtlas.onAtlasUpload(atlas, prep);
        zipRunner.onBlockAtlasUpload(atlas, prep);
    }

    /** Hooked on {@code RenderSystem.setCurrentPipelineCache} (head) for {@code F3+T} reloads. */
    public void onPipelineCacheChanged() {
        pipelines.clearRedirectCaches();
        zipRunner.onPipelineCacheChanged();
    }

    /** Hooked on {@code RenderSystem.getCompiledPipelineNullable} (head, return-if-non-null). */
    public CompiledRenderPipeline redirectPipeline(RenderPipeline pipeline, RenderPassLayout.Subpass subpass) {
        CompiledRenderPipeline zip = zipRunner.redirectPipeline(pipeline, subpass);
        return zip != null ? zip : pipelines.redirectPipeline(pipeline, subpass);
    }

    /** Hooked on {@code ClientLevel.setSkyFlashTime(int)} (head). */
    public void onSkyFlash(int ticks) {
        if (ticks > 0) {
            float v = Math.min(1.0f, ticks * 0.5f);
            if (v > lightningFlash) {
                lightningFlash = v;
            }
        }
    }

    /** Notifies the voxel light and shadow cache that a client chunk loaded or unloaded. */
    public void onChunkDirty(int cx, int cz) {
        voxelLight.markChunkDirty(cx, cz);
        shadowPass.bumpDirtyEpoch();
    }

    /** Notifies the voxel light and shadow cache that a client block changed. */
    public void onBlockDirty(int bx, int by, int bz) {
        voxelLight.markBlockDirty(bx, by, bz);
        shadowPass.bumpDirtyEpoch();
    }

    /** Notifies the engine of a client level / dimension change or disconnect. */
    public void onLevelChanged() {
        voxelLight.markAllDirty();
        shadowPass.invalidateCache();
        zipRunner.onLevelChanged();
        historyReady = false;
        prevHdrValid = false;
        prevHdrFromFallback = false;
        prevRunGi = false;
        prevRunVol = false;
        targets.hasPrevFinal = false;
        targets.skyLutValid = false;
        lastRenderedPackChangeSeq = -1;
        pendingSwapStartNs = 0L;
        prevLevel = null;
        prevDimension = Integer.MIN_VALUE;
        lightningFlash = 0.0f;
    }

    /** Hooked on {@code LevelExtractor.extract} (tail) for bounded behind-camera shadow compilation. */
    public void onLevelExtractTail(Minecraft mc, Camera camera) {
        if (!isActive() || camera == null) {
            return;
        }
        syncFrameState();
        if (!frameState.shouldRender() || !frameState.fxShadows()) {
            return;
        }
        Vec3 pos = camera.position();
        shadowPass.enqueueBehindCameraSections(mc, pos.x, pos.y, pos.z);
    }

    /**
     * Redirects {@code ProjectionMatrixBuffer.getBuffer(Matrix4f)} inside
     * {@code GameRenderer.renderLevel} to capture the exact bobbed projection and apply 8-phase
     * Halton(2, 3) TAA jitter when active.
     */
    public GpuBufferSlice onProjectionMatrix(Minecraft mc, ProjectionMatrixBuffer buf, Matrix4f proj) {
        if (pendingBszn != null && mc != null) {
            GpuDevice dev = RenderSystem.tryGetDevice();
            if (dev != null) {
                applyPendingBszn(mc, dev, lastRuntime);
            }
        }
        if ((!isActive() && !zipWanted) || mc == null || proj == null) {
            hasCapturedProj = false;
            jitterNdcX = 0.0f;
            jitterNdcY = 0.0f;
            return buf.getBuffer(proj);
        }
        syncFrameState();
        if (frameState.wantsZipPack()) {
            // External .zip shaderpacks manage their own TAA jitter; capture unjittered projection only.
            if (frameState.shouldRenderZip()) {
                unjitteredProj.set(proj);
                jitteredProj.set(proj);
                hasCapturedProj = true;
            } else {
                hasCapturedProj = false;
            }
            jitterNdcX = 0.0f;
            jitterNdcY = 0.0f;
            return buf.getBuffer(proj);
        }
        if (!frameState.shouldRender()) {
            hasCapturedProj = false;
            jitterNdcX = 0.0f;
            jitterNdcY = 0.0f;
            return buf.getBuffer(proj);
        }

        unjitteredProj.set(proj);
        jitteredProj.set(proj);
        hasCapturedProj = true;

        RenderTarget main = mc.gameRenderer != null ? mc.gameRenderer.mainRenderTarget() : null;
        int w = main != null ? main.width : 0;
        int h = main != null ? main.height : 0;
        if (frameState.fxTaa() && frameState.profile() > 0 && w > 0 && h > 0) {
            int phase = frameIndex & 7;
            jitterNdcX = HALTON_X[phase] * (2.0f / w);
            jitterNdcY = HALTON_Y[phase] * (2.0f / h);
            // Left-multiply clip-space translation: ndc' = ndc + jitterNdc (exact even with view bobbing;
            // equals m20 -= jitterNdcX, m21 -= jitterNdcY for pure right-handed perspective).
            jitteredProj.translateLocal(jitterNdcX, jitterNdcY, 0.0f);
            return buf.getBuffer(jitteredProj);
        }
        jitterNdcX = 0.0f;
        jitterNdcY = 0.0f;
        return buf.getBuffer(proj);
    }

    /**
     * Executes the complete Bloodstream v2 frame in place of vanilla's main solid/sky/translucent
     * pass inside {@code LevelRenderer.lambda$addMainPass$0}.
     *
     * <p>Vanilla has already executed {@code setShaderFog}, {@code prepareTranslucents},
     * {@code lighting().setupFor(LEVEL)}, and {@code executeWaterMask}; when this method returns
     * {@code true}, vanilla jumps straight to {@code executeOutline}, {@code executeSeeThrough},
     * and {@code executeAlwaysOnTop}. Returning {@code false} falls through to vanilla rendering.
     */
    public boolean renderMainPass(
        Minecraft mc,
        HostCoreRuntime runtime,
        RenderpearlWorldBridge worldBridge,
        LevelRenderer levelRenderer,
        LevelRenderState levelRenderState,
        LevelTargetBundle targetBundle,
        RenderTarget mainTarget,
        FeatureRenderDispatcher.PreparedFrame preparedFrame,
        ChunkSectionsToRender vanillaSections,
        GpuBufferSlice fogBuffer,
        boolean hasWaterMask,
        com.marrow.mc264.Mc264LodRenderer lodRenderer
    ) {
        if (runtime != null) {
            this.lastRuntime = runtime;
        }
        if (mc == null || mc.level == null || mc.gameRenderer == null
            || levelRenderer == null || levelRenderState == null || mainTarget == null) {
            return false;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        if (pendingBszn != null && device != null) {
            applyPendingBszn(mc, device, runtime);
        }
        if (!isActive() && !zipWanted) {
            return false;
        }
        syncFrameState();
        if (frameState.wantsZipPack()) {
            // Fail closed to vanilla while peeking, loading, mismatched, or after an error;
            // never fall through to a native Bloodstream v2 preset.
            if (!frameState.shouldRenderZip() || unsupportedDepthFormat || device == null || !zipReady || zipRenderFailed
                || !zipRunner.isLoaded()
                || (loadedZipPackNum != 0 && frameState.activePack() >= BloodstreamStatePacket.ZIP_PACK_ID_BASE
                    && loadedZipPackNum != frameState.activePack())) {
                hasCapturedProj = false;
                return false;
            }
            GpuTextureView zipDepthView = mainTarget != null ? mainTarget.getDepthTextureView() : null;
            if (zipDepthView != null && zipDepthView.texture().getFormat() != GpuFormat.D32_FLOAT) {
                String msg = "Expected D32_FLOAT mainDepth, got " + zipDepthView.texture().getFormat() + "; falling back to vanilla";
                if (!loggedDepthFormatMismatch) {
                    loggedDepthFormatMismatch = true;
                    System.err.println("[bloodstream-zip] ERROR: " + msg);
                    if (runtime != null) {
                        runtime.diagnostics().error("BS_DEPTH_FORMAT", msg);
                    }
                }
                unsupportedDepthFormat = true;
                zipWanted = false;
                zipReady = false;
                hasCapturedProj = false;
                publishZipStatus(runtime, "error", msg);
                profiler.publishError(runtime);
                return false;
            }
            Matrix4f capProj = hasCapturedProj ? unjitteredProj : null;
            hasCapturedProj = false;
            boolean packChanged = frameState.packChangeSeq() != lastRenderedPackChangeSeq;
            CommandEncoder enc = device.createCommandEncoder();
            profiler.beginFrame(device, enc);
            boolean ok = false;
            try {
                ok = zipRunner.renderFrame(
                    mc, runtime, levelRenderer, levelRenderState, mainTarget,
                    preparedFrame, fogBuffer, capProj);
            } finally {
                if (ok) {
                    if (packChanged) {
                        lastRenderedPackChangeSeq = frameState.packChangeSeq();
                    }
                    long swapStart = pendingSwapStartNs;
                    if (swapStart != 0L) {
                        pendingSwapStartNs = 0L;
                        profiler.recordSwapUs((System.nanoTime() - swapStart) / 1000L);
                    }
                    profiler.endZipFrame(
                        enc, runtime, zipRunner.lastShadowSections(), zipRunner.lastShadowDraws(), packChanged);
                } else {
                    profiler.endZipFrame(enc, null, 0, 0, false);
                }
            }
            if (!ok) {
                String err = zipRunner.lastError();
                if (err != null && !err.isBlank()) {
                    zipRenderFailed = true;
                    zipReady = false;
                    publishZipStatus(runtime, "error", err);
                    profiler.publishError(runtime);
                }
                return false;
            }
            return true;
        }
        if (!frameState.shouldRender() || pipelines.isCompileFailed()) {
            return false;
        }
        GpuTextureView mainColorView = mainTarget.getColorTextureView();
        GpuTextureView mainDepthView = mainTarget.getDepthTextureView();
        int w = mainTarget.width;
        int h = mainTarget.height;
        if (device == null || mainColorView == null || mainDepthView == null || w <= 0 || h <= 0) {
            return false;
        }
        GpuFormat mainColorFmt = mainColorView.texture().getFormat();
        GpuFormat mainDepthFmt = mainDepthView.texture().getFormat();
        if (mainDepthFmt != GpuFormat.D32_FLOAT) {
            if (!loggedDepthFormatMismatch) {
                loggedDepthFormatMismatch = true;
                String msg = "Expected D32_FLOAT mainDepth, got " + mainDepthFmt + "; falling back to vanilla";
                System.err.println("[bloodstream] ERROR: " + msg);
                if (runtime != null) {
                    runtime.diagnostics().error("BS_DEPTH_FORMAT", msg);
                }
            }
            unsupportedDepthFormat = true;
            active = false;
            historyReady = false;
            prevRunGi = false;
            prevRunVol = false;
            return false;
        }

        TextureHandle atlasHandle = BloodstreamMaterialAtlas.lookupBlockAtlas(mc);
        GpuTextureView blockAtlasView = atlasHandle != null ? atlasHandle.textureView() : null;
        if (blockAtlasView == null) {
            return false;
        }

        if (!pipelines.ensureCompiled(device, targets, mainColorFmt, runtime, worldBridge != null)) {
            active = false;
            profiler.publishError(runtime);
            return false;
        }

        try {
            executeFrame(
                mc, runtime, worldBridge, device, levelRenderer, levelRenderState,
                targetBundle, mainColorView, mainDepthView, mainColorFmt, w, h,
                preparedFrame, fogBuffer, hasWaterMask, atlasHandle, blockAtlasView, lodRenderer);
            if (worldBridge != null) {
                worldBridge.setBorrowedOpaqueDepthView(targets.opaqueDepthView);
            }
            return true;
        } catch (RuntimeException ex) {
            if (!loggedRuntimeError) {
                loggedRuntimeError = true;
                String msg = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                System.err.println("[bloodstream] ERROR during renderMainPass; falling back to vanilla: " + msg);
                ex.printStackTrace(System.err);
                if (runtime != null) {
                    runtime.diagnostics().error("BS_RENDER_FAIL", msg);
                }
            }
            active = false;
            historyReady = false;
            prevRunGi = false;
            prevRunVol = false;
            profiler.publishError(runtime);
            return false;
        }
    }

    private void executeFrame(
        Minecraft mc,
        HostCoreRuntime runtime,
        RenderpearlWorldBridge worldBridge,
        GpuDevice device,
        LevelRenderer levelRenderer,
        LevelRenderState lrs,
        LevelTargetBundle targetBundle,
        GpuTextureView mainColorView,
        GpuTextureView mainDepthView,
        GpuFormat mainColorFmt,
        int w,
        int h,
        FeatureRenderDispatcher.PreparedFrame preparedFrame,
        GpuBufferSlice fogBuffer,
        boolean hasWaterMask,
        TextureHandle atlasHandle,
        GpuTextureView blockAtlasView,
        com.marrow.mc264.Mc264LodRenderer lodRenderer
    ) {
        final long cpuStartNs = DEBUG_CPU ? System.nanoTime() : 0L;
        final CommandEncoder encoder = device.createCommandEncoder();
        final ClientLevel level = mc.level;
        final LocalPlayer player = mc.player;
        final GameRenderState grs = mc.gameRenderer.gameRenderState();
        final OptionsRenderState opts = grs.optionsRenderState;
        final LightmapRenderState lm = grs.lightmapRenderState;
        final CameraRenderState cam = lrs.cameraRenderState;
        final SkyRenderState sky = lrs.skyRenderState;
        final BloodstreamStatePacket st = this.frameState;
        final int profile = st.profile();

        if (fogBuffer != null) {
            RenderSystem.setShaderFog(fogBuffer);
        }

        // Ensure static noise/dummies, viewport targets, and material LUT.
        noise.ensureInitialized(device, encoder);
        boolean resized = targets.ensureViewport(device, encoder, w, h);
        GpuTextureView matLutView = materialAtlas.ensureUploaded(device, encoder, blockAtlasView);
        GpuSampler atlasSampler = BloodstreamMaterialAtlas.resolveAtlasSampler(atlasHandle, targets.nearestClamp);

        // Timing.
        long nowNs = System.nanoTime();
        float dtSec = (lastFrameNs != 0L && nowNs > lastFrameNs)
            ? Math.min(0.25f, (float) ((nowNs - lastFrameNs) * 1.0e-9))
            : (1.0f / 60.0f);
        lastFrameNs = nowNs;
        accumTimeSec = (accumTimeSec + dtSec) % 3600.0;
        float timeSec = (float) accumTimeSec;

        // Decay lightning flash smoothly (~0.35 s tail).
        float flash = this.lightningFlash;
        if (flash > 0.0f) {
            this.lightningFlash = Math.max(0.0f, flash - dtSec * 3.0f);
        }

        // Camera & dimension.
        Vec3 camPos = cam.pos;
        double camX = camPos.x;
        double camY = camPos.y;
        double camZ = camPos.z;
        int dimension = classifyDimension(level);

        boolean packChanged = st.packChangeSeq() != lastRenderedPackChangeSeq;
        if (packChanged) {
            lastRenderedPackChangeSeq = st.packChangeSeq();
        }

        double dcx = camX - prevCamX;
        double dcy = camY - prevCamY;
        double dcz = camZ - prevCamZ;
        boolean teleported = !historyReady || (dcx * dcx + dcy * dcy + dcz * dcz) > TELEPORT_DIST_SQ;
        boolean worldChanged = level != prevLevel || dimension != prevDimension;
        if (worldChanged) {
            shadowPass.invalidateCache();
            targets.hasPrevFinal = false;
            targets.skyLutValid = false;
        }
        boolean wantsPrevHdr = (st.fxTaa() && profile > 0)
            || (st.fxGi() && profile > 0)
            || (st.fxSsr() && Q_SSR_STEPS[profile] >= 12.0f);
        boolean historyValid = historyReady && !resized && !worldChanged && !teleported && !packChanged
            && (!wantsPrevHdr || prevHdrValid);
        if (!historyValid) {
            dcx = 0.0;
            dcy = 0.0;
            dcz = 0.0;
            prevRunGi = false;
            prevRunVol = false;
        }

        // Matrices (camera-relative).
        viewMat.set(cam.viewRotationMatrix);
        invViewMat.set(viewMat).invert();
        if (!hasCapturedProj) {
            unjitteredProj.set(cam.projectionMatrix);
            jitteredProj.set(cam.projectionMatrix);
            jitterNdcX = 0.0f;
            jitterNdcY = 0.0f;
        }
        hasCapturedProj = false;
        invProjMat.set(jitteredProj).invert();
        viewProj.set(jitteredProj).mul(viewMat);
        invViewProj.set(viewProj).invert();
        unjitteredViewProj.set(unjitteredProj).mul(viewMat);
        if (!historyValid) {
            prevViewProj.set(unjitteredViewProj);
        }

        // Sun / moon angles & directions (RotX(+22 deg) per CONTRACT.md Section 9).
        // When time_override >= 0, match MC 26.4.1's exact OVERWORLD_DAY SUN_ANGLE cubic-bezier curve
        // (6000 = noon 0 deg, 12000 = 77.6 deg sunset, 12500 = 85.5 deg golden hour, ~12786 = horizon).
        float sunAngle;
        float moonAngle;
        float dayTime01;
        boolean hasTimeOverride = st.timeOverride() >= 0.0f;
        if (hasTimeOverride) {
            float t = posMod(st.timeOverride(), 24000.0);
            dayTime01 = t / 24000.0f;
            float d = posMod(dayTime01 - 0.25, 1.0);
            sunAngle = SUN_ANGLE_EASING.apply(d) * TWO_PI;
            moonAngle = sunAngle + (float) Math.PI;
        } else {
            sunAngle = Float.isFinite(sky.sunAngle) ? sky.sunAngle : 0.0f;
            moonAngle = Float.isFinite(sky.moonAngle) ? sky.moonAngle : (sunAngle + (float) Math.PI);
            long ticks = Math.floorMod(Mc264WeatherControl.effectiveDayTime(level), 24000L);
            float wpt = Mc264WeatherControl.hasSkyDayTimeOverride() ? 0.0f : lrs.worldPartialTicks;
            dayTime01 = ((ticks + wpt) % 24000.0f) / 24000.0f;
        }
        float sunX = -(float) Math.sin(sunAngle);
        float sunY0 = (float) Math.cos(sunAngle);
        float sunY = sunY0 * SUN_TILT_COS;
        float sunZ = sunY0 * SUN_TILT_SIN;
        float sunInv = invLen(sunX, sunY, sunZ);
        sunX *= sunInv; sunY *= sunInv; sunZ *= sunInv;

        float moonX = -(float) Math.sin(moonAngle);
        float moonY0 = (float) Math.cos(moonAngle);
        float moonY = moonY0 * SUN_TILT_COS;
        float moonZ = moonY0 * SUN_TILT_SIN;
        float moonInv = invLen(moonX, moonY, moonZ);
        moonX *= moonInv; moonY *= moonInv; moonZ *= moonInv;

        boolean isDay = sunY > -0.02f;
        float slX = isDay ? sunX : moonX;
        float slY = isDay ? sunY : moonY;
        float slZ = isDay ? sunZ : moonZ;
        if (dimension == 2) {
            // Fixed dramatic elevated key direction in the End.
            isDay = true;
            slX = 0.35f; slY = 0.85f; slZ = -0.39f;
        }
        float slLenSq = slX * slX + slY * slY + slZ * slZ;
        if (!Float.isFinite(slLenSq) || slLenSq <= 1.0e-10f) {
            slX = 0.0f; slY = 1.0f; slZ = 0.0f;
        } else {
            float slInv = (float) (1.0 / Math.sqrt(slLenSq));
            slX *= slInv; slY *= slInv; slZ *= slInv;
        }
        float shadowFade = dimension == 1 ? 0.0f : (dimension == 2 ? 0.65f : smoothstep(-0.02f, 0.08f, slY));

        // Weather & environment.
        float pt = lrs.worldPartialTicks;
        float rain = st.weatherOverride() >= 0.0f
            ? st.weatherOverride()
            : clamp01(Mc264WeatherControl.onRenderRainLevel(level, pt));
        float thunder = st.weatherOverride() >= 0.0f
            ? clamp01((st.weatherOverride() - 0.65f) / 0.35f)
            : clamp01(Mc264WeatherControl.onRenderThunderLevel(level, pt));
        float wetTarget = st.wetnessOverride() >= 0.0f ? clamp01(st.wetnessOverride()) : rain;
        if (st.wetnessOverride() >= 0.0f || st.weatherOverride() >= 0.0f || !historyReady || worldChanged) {
            wetnessSmooth = wetTarget;
        } else {
            float rate = wetTarget > wetnessSmooth ? 0.15f : 0.03f;
            wetnessSmooth += (wetTarget - wetnessSmooth) * (1.0f - (float) Math.exp(-rate * dtSec));
        }

        int camBx = (int) Math.floor(camX);
        int camBy = (int) Math.floor(camY);
        int camBz = (int) Math.floor(camZ);
        eyePosScratch.set(camBx, camBy, camBz);
        float eyeBlockLight = clamp01(level.getBrightness(LightLayer.BLOCK, eyePosScratch) / 15.0f);
        float eyeSkyLight = clamp01(level.getBrightness(LightLayer.SKY, eyePosScratch) / 15.0f);
        if (!historyReady || worldChanged || teleported) {
            eyeSkySmooth = eyeSkyLight;
        } else {
            eyeSkySmooth += (eyeSkyLight - eyeSkySmooth) * (1.0f - (float) Math.exp(-2.5f * dtSec));
        }

        float nightVision = lm != null ? clamp01(lm.nightVisionEffectIntensity) : 0.0f;
        float darkness = lm != null ? clamp01(lm.darknessEffectScale) : 0.0f;
        float blindness = 0.0f;
        float waterVision = 0.0f;
        if (player != null) {
            MobEffectInstance blind = player.getEffect(MobEffects.BLINDNESS);
            if (blind != null) {
                blindness = blind.isInfiniteDuration() ? 1.0f : clamp01(blind.getDuration() / 20.0f);
            }
            waterVision = clamp01(player.getWaterVision());
        }
        int fluidInCam = mapFogType(cam.fogType);

        Holder<Biome> biomeHolder = level.getBiome(camBx, camBy, camBz);
        Biome biome = biomeHolder != null ? biomeHolder.value() : null;
        float biomeTemp = biome != null ? biome.getBaseTemperature() : 0.8f;
        float isSnowy = (biome != null && biome.coldEnoughToSnow(eyePosScratch, level.getSeaLevel())) ? 1.0f : 0.0f;
        int waterRgb = biome != null ? biome.getWaterColor() : 0x3F76E4;
        float renderDistBlocks = opts.renderDistance * 16.0f;

        int moonPhaseIdx = sky.moonPhase != null ? sky.moonPhase.index() : 0;
        float moonBrightness = (moonPhaseIdx >= 0 && moonPhaseIdx < DimensionType.MOON_BRIGHTNESS_PER_PHASE.length)
            ? DimensionType.MOON_BRIGHTNESS_PER_PHASE[moonPhaseIdx]
            : 0.5f;
        if (hasTimeOverride) {
            moonBrightness = Math.max(0.35f, moonBrightness);
        }
        float starBrightness = hasTimeOverride
            ? 0.5f * (1.0f - smoothstep(-0.08f, 0.18f, sunY))
            : clamp01(sky.starBrightness);
        float endFlash = Math.max(0.0f, sky.endFlashIntensity);

        Vector3fc skyCol = sky.skyColor;
        float skyR = skyCol != null ? srgbToLinear(skyCol.x()) : 0.25f;
        float skyG = skyCol != null ? srgbToLinear(skyCol.y()) : 0.45f;
        float skyB = skyCol != null ? srgbToLinear(skyCol.z()) : 0.85f;
        Vector4f fogCol = cam.fogData != null ? cam.fogData.color : null;
        float fogR = fogCol != null ? srgbToLinear(fogCol.x) : skyR;
        float fogG = fogCol != null ? srgbToLinear(fogCol.y) : skyG;
        float fogB = fogCol != null ? srgbToLinear(fogCol.z) : skyB;

        CardinalLighting card = level.cardinalLighting();
        float cardDown = card != null ? card.down() : (dimension == 1 ? 0.9f : 0.5f);
        float cardUp = card != null ? card.up() : (dimension == 1 ? 0.9f : 1.0f);
        float cardNs = card != null ? card.north() : 0.8f;
        float cardEw = card != null ? card.east() : 0.6f;

        Camera mainCam = mc.gameRenderer.mainCamera();
        float fovRad = (float) Math.toRadians(mainCam != null ? mainCam.getFov() : opts.fov);

        // Update colored blocklight voxel volume (0 GPU work when clean).
        GpuTextureView voxelView = voxelLight.update(
            device, encoder, level, player, camX, camY, camZ,
            st.fxColoredLight(), noise.blackRgba8());

        // Prepare shadow cascades & main-camera terrain batches BEFORE opening any render pass.
        long uboAlign = Math.max(256L, device.getDeviceInfo().limits().minUniformOffsetAlignment());
        final long tSh0 = DEBUG_CPU ? System.nanoTime() : 0L;
        shadowPass.prepare(
            device, encoder, targets, level, levelRenderer, st, dimension,
            !lrs.sectionUpdateRenderStates.isEmpty(),
            camX, camY, camZ, slX, slY, slZ, invViewMat, uboAlign);
        final long tSh1 = DEBUG_CPU ? System.nanoTime() : 0L;

        DeviceFeatures features = device.getDeviceInfo().features();
        boolean nonZeroFirstInst = features.nonZeroFirstInstance();
        boolean useMdi = features.drawIndirect() && features.multiDrawIndirect() && nonZeroFirstInst;
        int maxIndirect = device.getDeviceInfo().limits().maxDrawIndirectDrawCount();
        TransientMemory tm = encoder.transientMemory();

        prepareMainTerrainBatches(level, levelRenderer, opts, tm, useMdi);
        final long tTer1 = DEBUG_CPU ? System.nanoTime() : 0L;

        // Ensure sequential quad index buffer is large enough for ALL passes before opening any pass.
        int maxSeqIdx = Math.max(
            shadowPass.maxSequentialIndexCount(),
            Math.max(gbufSolidBatch.maxSequentialIndexCount(),
                Math.max(gbufCutoutBatch.maxSequentialIndexCount(), transBatch.maxSequentialIndexCount())));
        GpuBuffer seqIb = null;
        IndexType seqIt = null;
        if (maxSeqIdx > 0) {
            RenderSystem.AutoStorageIndexBuffer auto = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            seqIb = auto.getBuffer(maxSeqIdx);
            seqIt = auto.type();
        }

        final boolean runGi = st.fxGi() && profile > 0;
        viewToPrevClip.set(prevViewProj).mul(invViewMat);
        final float fdcx = (float) dcx;
        final float fdcy = (float) dcy;
        final float fdcz = (float) dcz;
        final float cdcX = prevViewProj.m00() * fdcx + prevViewProj.m10() * fdcy + prevViewProj.m20() * fdcz;
        final float cdcY = prevViewProj.m01() * fdcx + prevViewProj.m11() * fdcy + prevViewProj.m21() * fdcz;
        final float cdcZ = prevViewProj.m02() * fdcx + prevViewProj.m12() * fdcy + prevViewProj.m22() * fdcz;
        final float cdcW = prevViewProj.m03() * fdcx + prevViewProj.m13() * fdcy + prevViewProj.m23() * fdcz;

        // Upload BsFrameUbo (1,792 B) and BsLightsUbo (1,024 B) in TransientMemory (256 B aligned).
        GpuBufferSlice frameUbo;
        try (GpuBufferSlice.MappedView mv = tm.allocateGpuMapped(FRAME_UBO_BYTES, uboAlign, GpuBuffer.USAGE_UNIFORM)) {
            ByteBuffer bb = mv.data().order(ByteOrder.LITTLE_ENDIAN);
            putMat4(bb, 0, viewMat);
            putMat4(bb, 64, invViewMat);
            putMat4(bb, 128, jitteredProj);
            putMat4(bb, 192, invProjMat);
            putMat4(bb, 256, viewProj);
            putMat4(bb, 320, invViewProj);
            putMat4(bb, 384, unjitteredViewProj);
            putMat4(bb, 448, prevViewProj);
            for (int c = 0; c < 4; c++) {
                putMat4(bb, 512 + c * 64, shadowPass.shadowViewProj[c]);
                int ro = c << 2;
                putVec4(bb, 768 + c * 16,
                    shadowPass.atlasRect[ro], shadowPass.atlasRect[ro + 1],
                    shadowPass.atlasRect[ro + 2], shadowPass.atlasRect[ro + 3]);
            }
            putVec4(bb, 832, shadowPass.splits[0], shadowPass.splits[1], shadowPass.splits[2], shadowPass.splits[3]);
            putVec4(bb, 848, shadowPass.atlasW, shadowPass.atlasH, shadowPass.cascadeCount, shadowPass.shadowMaxDist);
            putIVec4(bb, 864, camBx, camBy, camBz, frameIndex);
            putVec4(bb, 880, (float) -(camX - camBx), (float) -(camY - camBy), (float) -(camZ - camBz), timeSec);
            putVec4(bb, 896, (float) dcx, (float) dcy, (float) dcz, dtSec);
            putVec4(bb, 912, posMod(camX, 4096.0), (float) camY, posMod(camZ, 4096.0), fovRad);
            putVec4(bb, 928, w, h, 1.0f / w, 1.0f / h);
            putVec4(bb, 944, jitterNdcX, jitterNdcY, Z_NEAR, Math.max(16.0f, cam.depthFar));
            putVec4(bb, 960, sunX, sunY, sunZ, sunAngle);
            putVec4(bb, 976, moonX, moonY, moonZ, moonBrightness);
            putVec4(bb, 992, slX, slY, slZ, isDay ? 1.0f : 0.0f);
            putVec4(bb, 1008, rain, thunder, wetnessSmooth, flash);
            putVec4(bb, 1024, eyeBlockLight, eyeSkyLight, eyeSkySmooth, shadowFade);
            putVec4(bb, 1040, nightVision, blindness, darkness, fluidInCam);
            float fogRenderDistBlocks = (cam.fogData != null
                && Float.isFinite(cam.fogData.renderDistanceEnd)
                && cam.fogData.renderDistanceEnd > 0.0f)
                ? cam.fogData.renderDistanceEnd : renderDistBlocks;
            putVec4(bb, 1056, dimension, biomeTemp, isSnowy, fogRenderDistBlocks);
            putVec4(bb, 1072, moonPhaseIdx, dayTime01, lrs.cloudHeight, waterVision);
            putVec4(bb, 1088, skyR, skyG, skyB, starBrightness);
            putVec4(bb, 1104, fogR, fogG, fogB, shadowPass.hasColorShadow ? 1.0f : 0.0f);
            putVec4(bb, 1120, voxelLight.heldR(), voxelLight.heldG(), voxelLight.heldB(), voxelLight.heldIntensity());
            int aw = Math.max(1, materialAtlas.atlasWidth());
            int ah = Math.max(1, materialAtlas.atlasHeight());
            putVec4(bb, 1136, aw, ah, 1.0f / aw, 1.0f / ah);
            putVec4(bb, 1152,
                (float) (voxelLight.originX() - camX),
                (float) (voxelLight.originY() - camY),
                (float) (voxelLight.originZ() - camZ),
                voxelLight.isValid() ? 1.0f : 0.0f);
            int ctrlFlags = st.flags() & ~HOST_FLAG_MASK;
            if (voxelLight.isValid() && voxelLight.emitterCount() > 0) {
                ctrlFlags |= HOST_FLAG_HAS_EMITTERS;
            }
            if (runGi) {
                ctrlFlags |= HOST_FLAG_HAS_HALF_DEPTH;
            }
            if (com.marrow.mc264.TerrainShaderAccel.compactQuadActive) {
                ctrlFlags |= HOST_FLAG_COMPACT_QUAD;
            }
            putIVec4(bb, 1168, ctrlFlags, profile, st.transMode(), historyValid ? 1 : 0);
            putVec4(bb, 1184, st.transProgress(), st.splitPos(), st.activePack(),
                BloodstreamShadowPass.COLOR_SHADOW_RADIUS);
            st.copyParamsInto(bb, BloodstreamStatePacket.UBO_PARAMS_OFFSET);
            putMat4(bb, 1568, shadowPass.colorShadowViewProj);
            putVec4(bb, 1632, Q_SHADOW_TAPS[profile], Q_USE_PCSS[profile], Q_GI_SLICES[profile], Q_GI_STEPS[profile]);
            putVec4(bb, 1648, Q_CLOUD_STEPS[profile], Q_VOL_STEPS[profile], Q_SSR_STEPS[profile], Q_CONTACT_SHADOW[profile]);
            putVec4(bb, 1664, cardDown, cardUp, cardNs, cardEw);
            putVec4(bb, 1680,
                srgbToLinear(((waterRgb >>> 16) & 0xFF) / 255.0f),
                srgbToLinear(((waterRgb >>> 8) & 0xFF) / 255.0f),
                srgbToLinear((waterRgb & 0xFF) / 255.0f),
                endFlash);
            putVec4(bb, 1696, prevJitterNdcX, prevJitterNdcY, prevSplitPos, targets.hasPrevFinal ? 1.0f : 0.0f);
            // _reserved[0..3] (1712..1775) = prevViewProj * invViewMat; _reserved[4] (1776..1791) = prevViewProj * (camDelta, 0).
            putMat4(bb, 1712, viewToPrevClip);
            putVec4(bb, 1776, cdcX, cdcY, cdcZ, cdcW);
            frameUbo = mv.slice();
        }

        float[] modScratch = voxelLight.modLightsScratch();
        int modLightCount = worldBridge != null ? worldBridge.copyModLights(camX, camY, camZ, modScratch) : 0;
        GpuBufferSlice lightsUbo;
        try (GpuBufferSlice.MappedView mv = tm.allocateGpuMapped(
                 BloodstreamVoxelLight.LIGHTS_UBO_BYTES, uboAlign, GpuBuffer.USAGE_UNIFORM)) {
            ByteBuffer bb = mv.data().order(ByteOrder.LITTLE_ENDIAN);
            voxelLight.writeLightsUbo(bb, camX, camY, camZ, modLightCount, modScratch, st.fxColoredLight());
            lightsUbo = mv.slice();
        }

        // Resolve water mask view (vanilla R32_FLOAT boat mask or 1x1 -1.0 dummy).
        GpuTextureView waterMaskView = noise.waterMaskDummy();
        if (hasWaterMask && targetBundle != null && targetBundle.waterMask != null) {
            RenderTarget wmRt = targetBundle.waterMask.get();
            if (wmRt != null && wmRt.getColorTextureView() != null) {
                waterMaskView = wmRt.getColorTextureView();
            }
        }

        final int curr = pingPong;
        final int prev = pingPong ^ 1;
        final GpuTextureView prevHdrView = !historyValid
            ? noise.blackRgba16f()
            : (prevHdrFromFallback && targets.prevHdrFallbackView != null
                ? targets.prevHdrFallbackView : targets.taaView[prev]);
        pipelines.setSuppressEntityShadow(
            st.fxShadows() && dimension != 1 && profile >= BloodstreamStatePacket.PROFILE_ARTERY);

        final long tRec0 = DEBUG_CPU ? System.nanoTime() : 0L;
        profiler.beginFrame(device, encoder);

        final TerrainShaderHooks.Plan thPlan = pipelines.activeTerrainHookPlan();
        final boolean bindTerrainHooks = worldBridge != null && !thPlan.bindings().isEmpty();
        if (bindTerrainHooks) {
            worldBridge.ensureTerrainDummies(device, encoder, thPlan);
        }

        // Pass 0 (+ 0b): Shadow atlas + optional colored translucent shadow.
        shadowPass.render(
            device, encoder, targets, pipelines, frameUbo,
            matLutView, blockAtlasView, atlasSampler, noise.whiteRgba8(), preparedFrame,
            bindTerrainHooks ? worldBridge : null);
        profiler.mark(encoder, BloodstreamProfiler.TS_AFTER_SHADOW);

        // Pass 1: Full-res 4-MRT G-Buffer + opaqueDepth.
        try (RenderPass pass = encoder.createRenderPass(targets.gbufferDesc)) {
            pass.setUniform("u0", frameUbo);
            pass.setUniform("u2", matLutView, targets.nearestClamp);
            pass.setUniform("u3", blockAtlasView, atlasSampler);
            if (bindTerrainHooks) {
                worldBridge.bindTerrainUniforms(pass, thPlan);
            }
            if (!gbufSolidBatch.isEmpty()) {
                pass.setPipeline(pipelines.terrainGbufSolid);
                gbufSolidBatch.draw(pass, "u1", seqIb, seqIt, maxIndirect, nonZeroFirstInst);
            }
            if (!gbufCutoutBatch.isEmpty()) {
                pass.setPipeline(pipelines.terrainGbufCutout);
                gbufCutoutBatch.draw(pass, "u1", seqIb, seqIt, maxIndirect, nonZeroFirstInst);
            }
            if (preparedFrame != null) {
                RenderSystem.bindDefaultUniforms(pass);
                pass.setUniform("BsFrame", frameUbo);
                pass.setUniform("Sampler0", noise.whiteRgba8(), targets.nearestClamp);
                pass.setUniform("Sampler1", noise.whiteRgba8(), targets.nearestClamp);
                preparedFrame.executeSolid(pass);
            }
            if (lodRenderer != null) {
                lodRenderer.renderBloodstreamGbuffer(pass, frameUbo);
            }
        }
        profiler.mark(encoder, BloodstreamProfiler.TS_AFTER_GBUF);

        // Pass 2: Sky LUT (192x108 RGBA16_FLOAT), skipped when all atmospheric inputs are unchanged.
        if (isSkyLutDirty(sunX, sunY, sunZ, moonX, moonY, moonZ, moonBrightness,
                rain, thunder, flash, endFlash, fogR, fogG, fogB, camY,
                dimension, st.activePack(), st.seq())) {
            try (RenderPass pass = encoder.createRenderPass(targets.skyLutDesc)) {
                pass.setPipeline(pipelines.skyLut);
                pass.setUniform("u0", frameUbo);
                pass.setUniform("u1", noise.noise(), targets.linearRepeat);
                pass.draw(3, 1, 0, 0);
            }
            skySunX = sunX; skySunY = sunY; skySunZ = sunZ;
            skyMoonX = moonX; skyMoonY = moonY; skyMoonZ = moonZ; skyMoonBright = moonBrightness;
            skyRain = rain; skyThunder = thunder; skyFlash = flash; skyEndFlash = endFlash;
            skyFogR = fogR; skyFogG = fogG; skyFogB = fogB;
            skyCamY = camY;
            skyDim = dimension;
            skyPack = st.activePack();
            skyStateSeq = st.seq();
            targets.skyLutValid = true;
        }
        profiler.mark(encoder, BloodstreamProfiler.TS_AFTER_SKY);

        // Pass 3: Half-res GI / GTAO (2-MRT).
        GpuTextureView giCurrView = noise.giDummy();
        if (runGi) {
            try (RenderPass pass = encoder.createRenderPass(targets.giDesc[curr])) {
                pass.setPipeline(pipelines.gi);
                pass.setUniform("u0", frameUbo);
                pass.setUniform("u1", targets.opaqueDepthView, targets.nearestClamp);
                pass.setUniform("u2", targets.gbuf1View, targets.nearestClamp);
                pass.setUniform("u3", targets.gbuf0View, targets.nearestClamp);
                pass.setUniform("u4", targets.gbuf2View, targets.nearestClamp);
                pass.setUniform("u5", prevHdrView, targets.linearClamp);
                boolean giHistValid = historyValid && prevRunGi;
                pass.setUniform("u6", giHistValid ? targets.giView[prev] : noise.giDummy(), targets.linearClamp);
                pass.setUniform("u7", giHistValid ? targets.giDepthView[prev] : noise.depthDummy(), targets.nearestClamp);
                pass.setUniform("u8", noise.noise(), targets.nearestRepeat);
                pass.draw(3, 1, 0, 0);
            }
            giCurrView = targets.giView[curr];
        }
        profiler.mark(encoder, BloodstreamProfiler.TS_AFTER_GI);

        // Pass 4: Half-res volumetrics (clouds + volumetric fog/godrays, 2-MRT).
        // Always runs in Overworld when fxClouds && cloudMode != 0 (including Flash);
        // skips godray-only dispatch when volSteps == 0 (Flash uses analytic fog).
        boolean runVol = (st.fxGodrays() && Q_VOL_STEPS[profile] > 0.5f)
            || (st.fxClouds() && st.cloudMode() != 0 && dimension == 0);
        GpuTextureView cloudCurrView = noise.cloudDummy();
        GpuTextureView volFogCurrView = noise.cloudDummy();
        if (runVol) {
            try (RenderPass pass = encoder.createRenderPass(targets.volDesc[curr])) {
                pass.setPipeline(pipelines.volumetrics);
                pass.setUniform("u0", frameUbo);
                pass.setUniform("u1", targets.opaqueDepthView, targets.nearestClamp);
                pass.setUniform("u2", targets.skyLutView, targets.linearClamp);
                pass.setUniform("u3", targets.shadowAtlasView, targets.nearestClamp);
                pass.setUniform("u4", noise.noise(), targets.linearRepeat);
                pass.setUniform("u5", voxelView, targets.linearClamp);
                boolean volHistValid = historyValid && prevRunVol;
                pass.setUniform("u6", volHistValid ? targets.cloudView[prev] : noise.cloudDummy(), targets.linearClamp);
                pass.setUniform("u7", volHistValid ? targets.volFogView[prev] : noise.cloudDummy(), targets.linearClamp);
                pass.setUniform("u8", (runGi && historyValid && prevRunGi) ? targets.giDepthView[prev] : noise.depthDummy(), targets.nearestClamp);
                pass.draw(3, 1, 0, 0);
            }
            cloudCurrView = targets.cloudView[curr];
            volFogCurrView = targets.volFogView[curr];
        }
        profiler.mark(encoder, BloodstreamProfiler.TS_AFTER_VOL);

        // Pass 5: Full-res deferred lighting (RG11B10_FLOAT).
        // When no translucent terrain is visible, render straight into hdrScene and skip the copy + barrier.
        final boolean hasTransTerrain = !transBatch.isEmpty();
        {
            GpuTextureView colorShadowView = shadowPass.hasColorShadow
                ? targets.colorShadowView : noise.colorShadowDummy();
            try (RenderPass pass = encoder.createRenderPass(
                     hasTransTerrain ? targets.deferredOpaqueDesc : targets.deferredDirectDesc)) {
                pass.setPipeline(pipelines.deferred);
                pass.setUniform("u0", frameUbo);
                pass.setUniform("u1", lightsUbo);
                pass.setUniform("u2", targets.gbuf0View, targets.nearestClamp);
                pass.setUniform("u3", targets.gbuf1View, targets.nearestClamp);
                pass.setUniform("u4", targets.gbuf2View, targets.nearestClamp);
                pass.setUniform("u5", targets.gbuf3View, targets.nearestClamp);
                pass.setUniform("u6", targets.opaqueDepthView, targets.nearestClamp);
                pass.setUniform("u7", targets.shadowAtlasView, targets.nearestClamp);
                pass.setUniform("u8", colorShadowView, targets.nearestClamp);
                pass.setUniform("u9", prevHdrView, targets.linearClamp);
                pass.setUniform("u10", targets.skyLutView, targets.linearClamp);
                pass.setUniform("u11", giCurrView, targets.linearClamp);
                pass.setUniform("u12", cloudCurrView, targets.linearClamp);
                pass.setUniform("u13", volFogCurrView, targets.linearClamp);
                pass.setUniform("u14", voxelView, targets.linearClamp);
                pass.setUniform("u15", noise.noise(), targets.linearRepeat);
                pass.draw(3, 1, 0, 0);
            }
        }
        profiler.mark(encoder, BloodstreamProfiler.TS_AFTER_DEFERRED);

        // Copy hdrOpaque -> hdrScene (only when water/glass needs refraction/SSR from hdrOpaque)
        // and opaqueDepth -> mainDepth before forward HDR translucents.
        if (hasTransTerrain) {
            encoder.copyTextureToTexture(targets.hdrOpaqueTex, targets.hdrSceneTex, 0, 0, 0, 0, 0, w, h);
        }
        encoder.copyTextureToTexture(targets.opaqueDepthTex, mainDepthView.texture(), 0, 0, 0, 0, 0, w, h);

        // Pass 6: Forward HDR Translucent -> hdrScene + mainDepth.
        // In MC 26.4.1, clear glass (force_translucent), stained/tinted glass, ice, slime/honey,
        // and portals share TRANSLUCENT with water. When both water and non-water translucents are
        // visible, split into (water depth -> behind-water non-water -> water -> front non-water)
        // and refresh hdrOpaque between layers so glass behind water is refracted (with its true
        // depth for Beer-Lambert absorption) and stained/tinted glass in front of water tints the
        // rendered water instead of overwriting it from the opaque-only snapshot.
        final RenderPassDescriptor transDesc = targets.hdrTranslucentDesc(mainDepthView);
        final GpuTextureView halfDepthView = runGi ? targets.giDepthView[curr] : noise.depthDummy();
        final boolean splitTrans = hasTransTerrain && transHasWater && transHasNonWater;
        if (splitTrans) {
            GpuTextureView waterDepthView = targets.ensureWaterDepth(device);
            GpuTexture mainDepthTex = mainDepthView.texture();
            encoder.copyTextureToTexture(targets.opaqueDepthTex, targets.waterDepthTex, 0, 0, 0, 0, 0, w, h);

            // 6a-depth: frontmost visible water depth into waterDepthTex (respects waterMask).
            // Uses depth-only water_depth.frag (no color attachment); bind only its declared uniforms.
            try (RenderPass pass = encoder.createRenderPass(targets.waterDepthDesc)) {
                pass.setPipeline(pipelines.waterDepthOnly);
                pass.setUniform("u0", frameUbo);
                pass.setUniform("u3", matLutView, targets.nearestClamp);
                pass.setUniform("u13", waterMaskView, targets.nearestClamp);
                pushWaterPc(pass, BloodstreamPipelines.TRANS_PASS_WATER_DEPTH);
                transBatch.draw(pass, "u2", seqIb, seqIt, maxIndirect, nonZeroFirstInst);
            }

            // 6a-behind: distant LOD translucents + non-water translucents strictly behind water.
            try (RenderPass pass = encoder.createRenderPass(transDesc)) {
                if (lodRenderer != null) {
                    lodRenderer.renderBloodstreamTranslucent(mc, pass);
                }
                drawTransTerrain(
                    pass, pipelines.water, BloodstreamPipelines.TRANS_PASS_BEHIND_WATER,
                    frameUbo, lightsUbo, matLutView, blockAtlasView, atlasSampler,
                    targets.opaqueDepthView, cloudCurrView, volFogCurrView, voxelView,
                    waterDepthView, halfDepthView, seqIb, seqIt, maxIndirect, nonZeroFirstInst);
            }

            // Snapshot opaque + behind-water translucents (color and depth) for water refraction.
            encoder.copyTextureToTexture(targets.hdrSceneTex, targets.hdrOpaqueTex, 0, 0, 0, 0, 0, w, h);
            encoder.copyTextureToTexture(mainDepthTex, targets.waterDepthTex, 0, 0, 0, 0, 0, w, h);

            // 6b: full HDR water shading (opaqueDepth stays untouched for TAA and final.frag).
            try (RenderPass pass = encoder.createRenderPass(transDesc)) {
                drawTransTerrain(
                    pass, pipelines.water, BloodstreamPipelines.TRANS_PASS_WATER,
                    frameUbo, lightsUbo, matLutView, blockAtlasView, atlasSampler,
                    waterDepthView, cloudCurrView, volFogCurrView, voxelView,
                    waterMaskView, halfDepthView, seqIb, seqIt, maxIndirect, nonZeroFirstInst);
            }

            // Snapshot rendered water so front stained/tinted/clear glass refracts and tints it.
            encoder.copyTextureToTexture(targets.hdrSceneTex, targets.hdrOpaqueTex, 0, 0, 0, 0, 0, w, h);
        }

        try (RenderPass pass = encoder.createRenderPass(transDesc)) {
            if (!splitTrans && lodRenderer != null) {
                lodRenderer.renderBloodstreamTranslucent(mc, pass);
            }
            if (hasTransTerrain) {
                int mode = splitTrans
                    ? BloodstreamPipelines.TRANS_PASS_FRONT_OTHER
                    : BloodstreamPipelines.TRANS_PASS_ALL;
                drawTransTerrain(
                    pass, pipelines.water, mode,
                    frameUbo, lightsUbo, matLutView, blockAtlasView, atlasSampler,
                    targets.opaqueDepthView, cloudCurrView, volFogCurrView, voxelView,
                    waterMaskView, halfDepthView, seqIb, seqIt, maxIndirect, nonZeroFirstInst);
            }
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("WaterMaskSampler", waterMaskView, targets.nearestClamp);
            if (preparedFrame != null) {
                preparedFrame.executeTranslucent(pass);
                preparedFrame.executeTranslucentAfterTerrain(pass);
            }
            levelRenderer.weatherEffectRenderer().render(lrs.weatherRenderState, pass, null);
            levelRenderer.worldBorderRenderer().render(
                lrs.worldBorderRenderState, pass, camPos, renderDistBlocks, null);
        }
        profiler.mark(encoder, BloodstreamProfiler.TS_AFTER_TRANS);

        // Pass 7: TAA (RGBA16_FLOAT). When TAA is off, only copy hdrScene for prevHdr if GI or
        // deferred wet-SSR (ssrSteps >= 12) actually reads it (skipped completely on Flash!).
        boolean runTaa = st.fxTaa() && profile > 0;
        GpuTextureView postTaaView;
        if (runTaa) {
            try (RenderPass pass = encoder.createRenderPass(targets.taaDesc[curr])) {
                pass.setPipeline(pipelines.taa);
                pass.setUniform("u0", frameUbo);
                pass.setUniform("u1", targets.hdrSceneView, targets.linearClamp);
                pass.setUniform("u2", prevHdrView, targets.linearClamp);
                pass.setUniform("u3", mainDepthView, targets.nearestClamp);
                pass.setUniform("u4", targets.opaqueDepthView, targets.nearestClamp);
                pass.setUniform("u5", targets.gbuf1View, targets.nearestClamp);
                pass.draw(3, 1, 0, 0);
            }
            postTaaView = targets.taaView[curr];
            prevHdrFromFallback = false;
            prevHdrValid = true;
        } else {
            boolean needPrevHdr = runGi || (st.fxSsr() && Q_SSR_STEPS[profile] >= 12.0f);
            if (needPrevHdr) {
                GpuTexture fb = targets.ensurePrevHdrFallback(device);
                encoder.copyTextureToTexture(targets.hdrSceneTex, fb, 0, 0, 0, 0, 0, w, h);
                prevHdrFromFallback = true;
                prevHdrValid = true;
            } else {
                prevHdrFromFallback = false;
                prevHdrValid = false;
            }
            postTaaView = targets.hdrSceneView;
        }
        profiler.mark(encoder, BloodstreamProfiler.TS_AFTER_TAA);

        // Pass 8: Bloom pyramid (5 separate RG11B10_FLOAT textures) + 1x1 auto-exposure.
        boolean runBloom = st.fxBloom() && st.bloomStrength() > 0.001f;
        GpuTextureView bloom0View = noise.bloomDummy();
        GpuTextureView bloom2View = noise.bloomDummy();
        if (runBloom) {
            int levels = profile == 0 ? 2 : BloodstreamTargets.BLOOM_LEVELS;
            float threshold = Math.max(0.0f, st.bloomThreshold());
            float knee = Math.max(0.1f, threshold * 0.5f);
            float anamorphic = st.anamorphicBloom();

            GpuTextureView srcView = postTaaView;
            int srcW = w;
            int srcH = h;
            for (int i = 0; i < levels; i++) {
                try (RenderPass pass = encoder.createRenderPass(targets.bloomDownDesc[i])) {
                    pass.setPipeline(pipelines.bloomDown);
                    pass.setUniform("u0", srcView, targets.linearClamp);
                    bloomDownPc.clear();
                    bloomDownPc.putFloat(1.0f / srcW).putFloat(1.0f / srcH)
                        .putFloat(threshold).putFloat(i == 0 ? 1.0f : 0.0f)
                        .putFloat(anamorphic).putFloat(knee).putFloat(0.0f).putFloat(0.0f);
                    bloomDownPc.flip();
                    pass.pushConstants(bloomDownPc);
                    pass.draw(3, 1, 0, 0);
                }
                srcView = targets.bloomView[i];
                srcW = targets.bloomW[i];
                srcH = targets.bloomH[i];
            }
            for (int i = levels - 2; i >= 0; i--) {
                int upSrcW = targets.bloomW[i + 1];
                int upSrcH = targets.bloomH[i + 1];
                try (RenderPass pass = encoder.createRenderPass(targets.bloomUpDesc[i])) {
                    pass.setPipeline(pipelines.bloomUp);
                    pass.setUniform("u0", targets.bloomView[i + 1], targets.linearClamp);
                    bloomUpPc.clear();
                    bloomUpPc.putFloat(1.0f / upSrcW).putFloat(1.0f / upSrcH)
                        .putFloat(0.65f).putFloat(0.0f);
                    bloomUpPc.flip();
                    pass.pushConstants(bloomUpPc);
                    pass.draw(3, 1, 0, 0);
                }
            }
            bloom0View = targets.bloomView[0];
            bloom2View = targets.bloomView[Math.min(2, levels - 1)];
        }

        GpuTextureView exposureCurrView = noise.exposureDummy();
        if (st.fxAutoExposure()) {
            try (RenderPass pass = encoder.createRenderPass(targets.exposureDesc[curr])) {
                pass.setPipeline(pipelines.exposure);
                pass.setUniform("u0", frameUbo);
                pass.setUniform("u1", postTaaView, targets.linearClamp);
                pass.setUniform("u2", targets.exposureView[prev], targets.nearestClamp);
                pass.draw(3, 1, 0, 0);
            }
            exposureCurrView = targets.exposureView[curr];
        }
        profiler.mark(encoder, BloodstreamProfiler.TS_AFTER_BLOOM);

        // Pass 9: Optional stylized post pass (Kuwahara / tilt-shift / DoF / heat haze / motion blur).
        GpuTextureView finalSrcView = postTaaView;
        if (st.needsStylePass()) {
            GpuTextureView styleView = targets.ensureStyleTex(device);
            try (RenderPass pass = encoder.createRenderPass(targets.styleDesc)) {
                pass.setPipeline(pipelines.stylePost);
                pass.setUniform("u0", frameUbo);
                pass.setUniform("u1", postTaaView, targets.linearClamp);
                pass.setUniform("u2", mainDepthView, targets.nearestClamp);
                pass.setUniform("u3", targets.gbuf1View, targets.nearestClamp);
                pass.setUniform("u4", noise.noise(), targets.linearRepeat);
                pass.draw(3, 1, 0, 0);
            }
            finalSrcView = styleView;
        }
        profiler.mark(encoder, BloodstreamProfiler.TS_AFTER_STYLE);

        // Pass 10: Final tonemap / grade / outlines / split-screen / transition -> mainColor (color-only!).
        {
            GpuTextureView prevFinalView = (targets.hasPrevFinal && targets.prevFinalView != null)
                ? targets.prevFinalView : noise.blackRgba8();
            try (RenderPass pass = encoder.createRenderPass(targets.finalDesc(mainColorView, mainColorFmt))) {
                pass.setPipeline(pipelines.finalPass);
                pass.setUniform("u0", frameUbo);
                pass.setUniform("u1", finalSrcView, targets.linearClamp);
                pass.setUniform("u2", bloom0View, targets.linearClamp);
                pass.setUniform("u3", exposureCurrView, targets.nearestClamp);
                pass.setUniform("u4", mainDepthView, targets.nearestClamp);
                pass.setUniform("u5", targets.gbuf0View, targets.nearestClamp);
                pass.setUniform("u6", targets.gbuf1View, targets.nearestClamp);
                pass.setUniform("u7", targets.gbuf2View, targets.nearestClamp);
                pass.setUniform("u8", targets.gbuf3View, targets.nearestClamp);
                pass.setUniform("u9", prevFinalView, targets.linearClamp);
                pass.setUniform("u10", noise.noise(), targets.linearRepeat);
                pass.setUniform("u11", bloom2View, targets.linearClamp);
                pass.setUniform("u12", targets.opaqueDepthView, targets.nearestClamp);
                pass.draw(3, 1, 0, 0);
            }
        }
        profiler.mark(encoder, BloodstreamProfiler.TS_AFTER_FINAL);

        // Snapshot mainColor -> prevFinalTex when transitions are enabled and no sweep is active
        // (keeps prevFinalTex frozen for the duration of an active transition sweep).
        if (st.transMode() != 0 && !st.transActive()
            && (!targets.hasPrevFinal || !historyValid || st.drawerOpen() || (nowNs - lastPrevFinalNs) >= PREV_FINAL_IDLE_INTERVAL_NS)) {
            GpuTexture dst = targets.ensurePrevFinalTex(device, mainColorFmt);
            encoder.copyTextureToTexture(mainColorView.texture(), dst, 0, 0, 0, 0, 0, w, h);
            targets.hasPrevFinal = true;
            lastPrevFinalNs = nowNs;
        }

        // Record CPU swap latency if a pack/look/profile change just completed its first frame.
        long swapStart = pendingSwapStartNs;
        if (swapStart != 0L && packChanged) {
            pendingSwapStartNs = 0L;
            profiler.recordSwapUs((System.nanoTime() - swapStart) / 1000L);
        }

        profiler.endFrame(
            encoder, runtime,
            shadowPass.lastShadowSections, shadowPass.lastShadowDraws, voxelLight.emitterCount());

        // Advance temporal history.
        prevViewProj.set(unjitteredViewProj);
        prevCamX = camX;
        prevCamY = camY;
        prevCamZ = camZ;
        prevJitterNdcX = jitterNdcX;
        prevJitterNdcY = jitterNdcY;
        prevSplitPos = st.splitPos();
        prevDimension = dimension;
        prevLevel = level;
        prevRunGi = runGi;
        prevRunVol = runVol;
        historyReady = true;
        pingPong = prev;
        frameIndex++;

        if (DEBUG_CPU) {
            long endNs = System.nanoTime();
            dbgFrames++;
            dbgTotalNs += endNs - cpuStartNs;
            dbgShadowNs += tSh1 - tSh0;
            dbgTerrainNs += tTer1 - tSh1;
            dbgRecordNs += endNs - tRec0;
            if (endNs - dbgLastPrintNs >= 1_000_000_000L) {
                long n = Math.max(1L, dbgFrames);
                System.out.println("[bloodstream-cpu] frames=" + n
                    + " total_us=" + (dbgTotalNs / (n * 1000L))
                    + " shadow_prep_us=" + (dbgShadowNs / (n * 1000L))
                    + " terrain_prep_us=" + (dbgTerrainNs / (n * 1000L))
                    + " record_us=" + (dbgRecordNs / (n * 1000L))
                    + " sh_sec=" + shadowPass.lastShadowSections
                    + " sh_draws=" + shadowPass.lastShadowDraws);
                dbgLastPrintNs = endNs;
                dbgFrames = 0L;
                dbgTotalNs = dbgShadowNs = dbgTerrainNs = dbgRecordNs = 0L;
            }
        }
    }

    private boolean isSkyLutDirty(
        float sunX, float sunY, float sunZ,
        float moonX, float moonY, float moonZ, float moonBright,
        float rain, float thunder, float flash, float endFlash,
        float fogR, float fogG, float fogB, double camY,
        int dimension, int activePack, int stateSeq
    ) {
        if (!targets.skyLutValid || dimension != skyDim || activePack != skyPack || stateSeq != skyStateSeq) {
            return true;
        }
        if (dimension == 1) {
            return Math.abs(fogR - skyFogR) > SKY_LUT_EPS
                || Math.abs(fogG - skyFogG) > SKY_LUT_EPS
                || Math.abs(fogB - skyFogB) > SKY_LUT_EPS;
        }
        if (dimension == 2) {
            return Math.abs(endFlash - skyEndFlash) > SKY_LUT_EPS;
        }
        return Math.abs(sunX - skySunX) > SKY_LUT_EPS
            || Math.abs(sunY - skySunY) > SKY_LUT_EPS
            || Math.abs(sunZ - skySunZ) > SKY_LUT_EPS
            || Math.abs(moonX - skyMoonX) > SKY_LUT_EPS
            || Math.abs(moonY - skyMoonY) > SKY_LUT_EPS
            || Math.abs(moonZ - skyMoonZ) > SKY_LUT_EPS
            || Math.abs(moonBright - skyMoonBright) > SKY_LUT_EPS
            || Math.abs(rain - skyRain) > SKY_LUT_EPS
            || Math.abs(thunder - skyThunder) > SKY_LUT_EPS
            || Math.abs(flash - skyFlash) > SKY_LUT_EPS
            || Math.abs(camY - skyCamY) > 1.0;
    }

    private void drawTransTerrain(
        RenderPass pass,
        CompiledRenderPipeline pipeline,
        int passMode,
        GpuBufferSlice frameUbo,
        GpuBufferSlice lightsUbo,
        GpuTextureView matLutView,
        GpuTextureView blockAtlasView,
        GpuSampler atlasSampler,
        GpuTextureView depthView,
        GpuTextureView cloudCurrView,
        GpuTextureView volFogCurrView,
        GpuTextureView voxelView,
        GpuTextureView maskOrWaterDepthView,
        GpuTextureView halfDepthView,
        GpuBuffer seqIb,
        IndexType seqIt,
        int maxIndirect,
        boolean nonZeroFirstInst
    ) {
        pass.setPipeline(pipeline);
        pass.setUniform("u0", frameUbo);
        pass.setUniform("u1", lightsUbo);
        pass.setUniform("u3", matLutView, targets.nearestClamp);
        pass.setUniform("u4", blockAtlasView, atlasSampler);
        pass.setUniform("u5", targets.hdrOpaqueView, targets.linearClamp);
        pass.setUniform("u6", depthView, targets.nearestClamp);
        pass.setUniform("u7", targets.shadowAtlasView, targets.nearestClamp);
        pass.setUniform("u8", targets.skyLutView, targets.linearClamp);
        pass.setUniform("u9", cloudCurrView, targets.linearClamp);
        pass.setUniform("u10", volFogCurrView, targets.linearClamp);
        pass.setUniform("u11", voxelView, targets.linearClamp);
        pass.setUniform("u12", noise.noise(), targets.linearRepeat);
        pass.setUniform("u13", maskOrWaterDepthView, targets.nearestClamp);
        pass.setUniform("u14", halfDepthView, targets.nearestClamp);
        pushWaterPc(pass, passMode);
        transBatch.draw(pass, "u2", seqIb, seqIt, maxIndirect, nonZeroFirstInst);
    }

    private void pushWaterPc(RenderPass pass, int passMode) {
        waterPc.clear();
        waterPc.putInt(passMode).putInt(0).putInt(0).putInt(0);
        waterPc.flip();
        pass.pushConstants(waterPc);
    }

    private void prepareMainTerrainBatches(
        ClientLevel level,
        LevelRenderer levelRenderer,
        OptionsRenderState opts,
        TransientMemory tm,
        boolean useMdi
    ) {
        gbufSolidBatch.reset();
        gbufCutoutBatch.reset();
        transBatch.reset();
        transHasWater = false;
        transHasNonWater = false;

        SectionRenderDispatcher dispatcher = levelRenderer.sectionRenderDispatcher();
        ObjectArrayList<RenderSection> visible = levelRenderer.visibleSections();
        if (dispatcher == null || visible == null || visible.isEmpty()) {
            return;
        }

        final int texelBytes = BindGroupLayouts.TERRAIN_VERTEX_TEXEL_FORMAT.blockSize();
        final int solidFaceSize = ChunkSectionLayer.SOLID.vertexBufferFaceSize();
        final int cutoutFaceSize = ChunkSectionLayer.CUTOUT.vertexBufferFaceSize();
        final int transFaceSize = ChunkSectionLayer.TRANSLUCENT.vertexBufferFaceSize();
        final long fadeMs = Util.toMillis(opts.chunkSectionFadeInTime);
        final long nowMs = Util.getMillis();
        final int count = visible.size();

        dispatcher.lock();
        try {
            // Front-to-back for SOLID and CUTOUT (maximizes Early-Z rejection).
            for (int i = 0; i < count; i++) {
                RenderSection sec = visible.get(i);
                SectionMesh mesh = sec.getSectionMesh();
                if (mesh == CompiledSectionMesh.EMPTY || mesh == CompiledSectionMesh.UNCOMPILED
                    || !mesh.hasRenderableLayers()) {
                    continue;
                }
                BlockPos origin = sec.getRenderOrigin();
                int ox = origin.getX(), oy = origin.getY(), oz = origin.getZ();
                float vis = sec.getVisibility(nowMs, fadeMs);

                addOpaqueLayer(dispatcher, mesh, ChunkSectionLayer.SOLID, solidFaceSize, texelBytes,
                    ox, oy, oz, vis, gbufSolidBatch);
                addOpaqueLayer(dispatcher, mesh, ChunkSectionLayer.CUTOUT, cutoutFaceSize, texelBytes,
                    ox, oy, oz, vis, gbufCutoutBatch);
            }

            // Back-to-front for TRANSLUCENT (preserving sorted section order and custom index buffers).
            final ClientChunkCache chunkSource = level != null ? level.getChunkSource() : null;
            int cachedCx = Integer.MIN_VALUE;
            int cachedCz = Integer.MIN_VALUE;
            boolean hasCachedChunk = false;
            LevelChunk cachedChunk = null;
            for (int i = count - 1; i >= 0; i--) {
                RenderSection sec = visible.get(i);
                SectionMesh mesh = sec.getSectionMesh();
                if (mesh == CompiledSectionMesh.EMPTY || mesh == CompiledSectionMesh.UNCOMPILED
                    || !mesh.hasTranslucentGeometry()) {
                    continue;
                }
                SectionMesh.SectionDraw draw = mesh.getSectionDraw(ChunkSectionLayer.TRANSLUCENT);
                if (draw == null) {
                    continue;
                }
                RenderSectionBufferSlice slice = dispatcher.getRenderSectionSlice(mesh, ChunkSectionLayer.TRANSLUCENT);
                if (slice == null || (draw.hasCustomIndexBuffer() && slice.indexBuffer() == null)) {
                    continue;
                }
                long faces = Long.divideUnsigned(draw.indexCount(), 6L);
                long vOff = slice.vertexBufferOffset();
                int faceTex = (int) Long.divideUnsigned(vOff, texelBytes);
                int bakedTex = (int) Long.divideUnsigned(vOff + faces * transFaceSize, texelBytes);
                GpuBuffer ib = null;
                IndexType it = null;
                int firstIdx = 0;
                if (draw.hasCustomIndexBuffer()) {
                    ib = slice.indexBuffer();
                    it = draw.indexType();
                    firstIdx = (int) (slice.indexBufferOffset() / it.bytes);
                }
                BlockPos origin = sec.getRenderOrigin();
                int ox = origin.getX();
                int oy = origin.getY();
                int oz = origin.getZ();
                transBatch.add(
                    slice.vertexBuffer(), ib, it,
                    ox, oy, oz,
                    sec.getVisibility(nowMs, fadeMs),
                    faceTex, bakedTex, draw.indexCount(), firstIdx, true);

                if (!transHasWater || !transHasNonWater) {
                    if (chunkSource == null) {
                        transHasWater = true;
                        transHasNonWater = true;
                    } else {
                        int sx = ox >> 4;
                        int sy = oy >> 4;
                        int sz = oz >> 4;
                        if (!hasCachedChunk || sx != cachedCx || sz != cachedCz) {
                            cachedChunk = chunkSource.getChunk(sx, sz, ChunkStatus.FULL, false);
                            cachedCx = sx;
                            cachedCz = sz;
                            hasCachedChunk = true;
                        }
                        LevelChunkSection lcs = null;
                        if (cachedChunk != null) {
                            int secIdx = level.getSectionIndexFromSectionY(sy);
                            if (secIdx >= 0 && secIdx < cachedChunk.getSectionsCount()) {
                                lcs = cachedChunk.getSection(secIdx);
                            }
                        }
                        if (lcs == null || lcs.hasOnlyAir()) {
                            // Section mesh can briefly lag the chunk snapshot; stay conservative.
                            transHasWater = true;
                            transHasNonWater = true;
                        } else if (lcs.maybeHas(IS_WATER_TRANSLUCENT)) {
                            transHasWater = true;
                            if (!transHasNonWater && lcs.maybeHas(IS_NON_WATER_TRANSLUCENT)) {
                                transHasNonWater = true;
                            }
                        } else {
                            // Section has translucent geometry and no water, so it must be non-water.
                            transHasNonWater = true;
                        }
                    }
                }
            }
        } finally {
            dispatcher.unlock();
        }

        gbufSolidBatch.upload(tm, useMdi);
        gbufCutoutBatch.upload(tm, useMdi);
        transBatch.upload(tm, useMdi);
    }

    private static void addOpaqueLayer(
        SectionRenderDispatcher dispatcher,
        SectionMesh mesh,
        ChunkSectionLayer layer,
        int faceSize,
        int texelBytes,
        int ox, int oy, int oz,
        float vis,
        BloodstreamTerrainBatch out
    ) {
        SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
        if (draw == null) {
            return;
        }
        RenderSectionBufferSlice slice = dispatcher.getRenderSectionSlice(mesh, layer);
        if (slice == null) {
            return;
        }
        long faces = Long.divideUnsigned(draw.indexCount(), 6L);
        long vOff = slice.vertexBufferOffset();
        int faceTex = (int) Long.divideUnsigned(vOff, texelBytes);
        int bakedTex = (int) Long.divideUnsigned(vOff + faces * faceSize, texelBytes);
        out.add(slice.vertexBuffer(), null, null, ox, oy, oz, vis, faceTex, bakedTex, draw.indexCount(), 0, false);
    }

    private void syncFrameState() {
        if (!stateDirty) {
            return;
        }
        synchronized (stateLock) {
            frameState.copyFrom(incomingState);
            stateDirty = false;
        }
    }

    private void putMat4(ByteBuffer bb, int offset, Matrix4f m) {
        m.get(mat16);
        for (int i = 0; i < 16; i++) {
            float v = mat16[i];
            bb.putFloat(offset + (i << 2), Float.isFinite(v) ? v : 0.0f);
        }
    }

    private static void putVec4(ByteBuffer bb, int offset, float x, float y, float z, float w) {
        bb.putFloat(offset, Float.isFinite(x) ? x : 0.0f);
        bb.putFloat(offset + 4, Float.isFinite(y) ? y : 0.0f);
        bb.putFloat(offset + 8, Float.isFinite(z) ? z : 0.0f);
        bb.putFloat(offset + 12, Float.isFinite(w) ? w : 0.0f);
    }

    private static void putIVec4(ByteBuffer bb, int offset, int x, int y, int z, int w) {
        bb.putInt(offset, x);
        bb.putInt(offset + 4, y);
        bb.putInt(offset + 8, z);
        bb.putInt(offset + 12, w);
    }

    private static int classifyDimension(ClientLevel level) {
        ResourceKey<Level> key = level.dimension();
        if (Level.NETHER.equals(key)) {
            return 1;
        }
        if (Level.END.equals(key)) {
            return 2;
        }
        if (Level.OVERWORLD.equals(key)) {
            return 0;
        }
        DimensionType dt = level.dimensionType();
        if (dt.hasCeiling() && !dt.hasSkyLight()) {
            return 1;
        }
        if (!dt.hasSkyLight()) {
            return 2;
        }
        return 0;
    }

    private static int mapFogType(FogType type) {
        if (type == FogType.WATER) return 1;
        if (type == FogType.LAVA) return 2;
        if (type == FogType.POWDER_SNOW) return 3;
        return 0;
    }

    private static float srgbToLinear(float c) {
        float x = clamp01(c);
        return x <= 0.04045f ? x / 12.92f : (float) Math.pow((x + 0.055) / 1.055, 2.4);
    }

    private static float posMod(double v, double period) {
        double r = v % period;
        if (r < 0.0) {
            r += period;
        }
        return (float) r;
    }

    private static float invLen(float x, float y, float z) {
        float l2 = x * x + y * y + z * z;
        return l2 > 1.0e-10f ? (float) (1.0 / Math.sqrt(l2)) : 1.0f;
    }

    private static float smoothstep(float e0, float e1, float x) {
        float t = clamp01((x - e0) / (e1 - e0));
        return t * t * (3.0f - 2.0f * t);
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v) || v <= 0.0f) return 0.0f;
        return Math.min(v, 1.0f);
    }

    private static float halton(int index, int base) {
        float f = 1.0f;
        float r = 0.0f;
        int i = index;
        while (i > 0) {
            f /= base;
            r += f * (i % base);
            i /= base;
        }
        return r;
    }

    @Override
    public void close() {
        active = false;
        zipWanted = false;
        zipReady = false;
        synchronized (stateLock) {
            incomingState.reset();
            frameState.reset();
            stateDirty = false;
            pendingBszn = null;
            lastQueuedBsznSeq = 0;
        }
        loadedZipPackNum = 0;
        zipRenderFailed = false;
        zipRunner.close();
        lastRuntime = null;
        gbufSolidBatch.reset();
        gbufCutoutBatch.reset();
        transBatch.reset();
        transHasWater = false;
        transHasNonWater = false;
        shadowPass.invalidateCache();
        profiler.close();
        pipelines.close();
        targets.close();
        voxelLight.close();
        materialAtlas.close();
        noise.close();
        historyReady = false;
        prevHdrValid = false;
        prevHdrFromFallback = false;
        prevRunGi = false;
        prevRunVol = false;
        hasCapturedProj = false;
        prevLevel = null;
        prevDimension = Integer.MIN_VALUE;
        skyDim = Integer.MIN_VALUE;
        skyPack = -1;
        skyStateSeq = -1;
        lastFrameNs = 0L;
        lastPrevFinalNs = 0L;
        lastIncomingPackChangeSeq = -1;
        lastRenderedPackChangeSeq = -1;
        pendingSwapStartNs = 0L;
        unsupportedDepthFormat = false;
        loggedDepthFormatMismatch = false;
        loggedRuntimeError = false;
    }
}