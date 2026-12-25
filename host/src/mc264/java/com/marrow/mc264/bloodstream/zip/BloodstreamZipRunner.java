package com.marrow.mc264.bloodstream.zip;

import com.marrow.hostcore.BszpBundle;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.mc264.RenderpearlTerrainAccel;
import com.marrow.mc264.RenderpearlWorldBridge;
import com.marrow.mc264.TerrainShaderAccel;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline.CreateInfo;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.util.ShaderCompileException;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.RotatingSectionStorage;
import net.minecraft.client.renderer.BindGroupLayouts;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSectionBufferSlice;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import net.minecraft.world.level.MoonPhase;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.PointerBuffer;
import org.lwjgl.util.spvc.Spvc;

/**
 * Standalone Minecraft {@code 26.4.1} Renderpearl executor for {@code BSZP} v1 external
 * OptiFine/Iris {@code .zip} shaderpack bundles (Vulkan and native Metal 3).
 *
 * <p>Uses {@link BloodstreamShaderc} for parallel GLSL 450 to SPIR-V compilation with SHA-256 disk
 * caching, {@link BloodstreamZipTargets} for ping-pong {@code colortex0..15} and hazard-free
 * scratch mipmap generation, and {@link BloodstreamZipUniforms} for zero-allocation {@code std140}
 * uniform uploads, {@code BSUV} v1 consumption, and custom-uniform expression evaluation.
 */
public final class BloodstreamZipRunner implements AutoCloseable {
    public static final int MAX_MRT = RenderPassLayout.MAX_COLOR_ATTACHMENTS;
    public static final int FALLBACK_VB_STRIDE = 128;
    private static final int FALLBACK_VB_INSTANCES = 256;
    private static final int FALLBACK_OFF_ZERO_F = 0;
    private static final int FALLBACK_OFF_ONE_F = 16;
    private static final int FALLBACK_OFF_UP_F = 32;
    private static final int FALLBACK_OFF_NEG1_F = 48;
    private static final int FALLBACK_OFF_TANGENT_F = 64;
    private static final int FALLBACK_OFF_ZERO_I = 80;
    private static final int FALLBACK_OFF_LIGHT_I = 96;
    private static final int FALLBACK_OFF_ZERO_U = 112;

    private static final float SECTION_BOUND_RADIUS = 14.2f;
    private static final float CUTOUT_ALPHA_REF = 0.1f;
    private static final int METAL_MAX_BINDINGS = 16;

    private static final String U_NAME_UBO = "bsz_ubo";
    private static final String U_NAME_DRAW = "bsz_draw";
    private static final String U_NAME_TVB = "bsz_tvb";
    private static final String U_NAME_BLUT = "bsz_blut";
    private static final String U_NAME_VANILLA_ALBEDO = "Sampler0";

    private static final Identifier SUN_SPRITE = Identifier.withDefaultNamespace("sun");
    private static final Identifier[] MOON_SPRITES = buildMoonSprites();

    private static final DepthStencilState DS_NONE = new DepthStencilState(CompareOp.ALWAYS_PASS, false);
    private static final DepthStencilState DS_DISCARD = new DepthStencilState(CompareOp.NEVER_PASS, false);
    private static final DepthStencilState DS_FORWARD_OPAQUE = new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, true);
    private static final DepthStencilState DS_FORWARD_NO_WRITE = new DepthStencilState(CompareOp.LESS_THAN_OR_EQUAL, false);

    private static final List<CreateInfo.VertexBuffer> CHUNK_VBS = List.of(
        new CreateInfo.VertexBuffer(0, TerrainBatch.INSTANCE_STRIDE, 1));
    private static final List<CreateInfo.AttribBinding> CHUNK_ATTRIBS = List.of(
        new CreateInfo.AttribBinding(0, 0, 0, GpuFormat.RGB32_SINT),
        new CreateInfo.AttribBinding(0, 1, 12, GpuFormat.R32_FLOAT),
        new CreateInfo.AttribBinding(0, 2, 16, GpuFormat.RG32_SINT));

    private static final String DISCARD_VERT = """
        #version 450
        void main() {
            gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        }
        """;
    private static final String DISCARD_FRAG = """
        #version 450
        void main() {
            discard;
        }
        """;

    /** Active sampler binding retained after {@link SpvModule#reflect()} filtering. */
    public record BoundSampler(String glslName, String uniformName, int binding, int kind, boolean isShadow) {}

    /** Result of {@link #buildPassCreateInfo} (shared between live compilation and offline validation). */
    public record BuiltPipelineSpec(
        CreateInfo createInfo,
        int[] drawBuffers,
        boolean hasUbo,
        boolean hasDrawUbo,
        boolean hasTerrainVbuf,
        boolean hasBlockIdLut,
        int pushConstantsSize,
        int fallbackVbSlot,
        List<BoundSampler> activeSamplers
    ) {
        public BuiltPipelineSpec {
            drawBuffers = drawBuffers.clone();
            activeSamplers = List.copyOf(activeSamplers);
        }
    }

    private enum RedirectRole { SOLID, TRANSLUCENT, WEATHER, WORLD_BORDER }

    private static final class LoadedPass {
        final BszpBundle.Pass spec;
        final byte[] vsSpv;
        final byte[] fsSpv;
        byte[] fsCutoutSpv;
        Map<Long, byte[]> vsByMissingMask;
        final int[] drawBuffers;
        final int drawBufferMask;
        final int sampledColortexMask;
        final int sampledShadowcolorMask;
        final int sampledDepthMask;
        final int sampledShadowMask;
        int mipNeededMask;
        final RenderPassLayout layout;
        final BloodstreamZipUniforms.CompiledBlock uboBlock;
        final BloodstreamZipUniforms.CompiledBlock drawBlock;

        // Primary compiled pipeline (for fullscreen, terrain, shadow, skybasic, skytextured, final).
        CompiledRenderPipeline pipeline;
        BuiltPipelineSpec pipeSpec;
        // Optional cutout (alpha-discard) variant for terrain & shadow.
        CompiledRenderPipeline cutoutPipeline;
        BuiltPipelineSpec cutoutSpec;

        // Per-frame transient slices (populated before opening a RenderPass).
        GpuBufferSlice frameUboSlice;
        GpuBufferSlice frameDrawSlice;
        final ByteBuffer pcScratch = ByteBuffer.allocateDirect(BszpBundle.MAX_PUSH_CONSTANT_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN);
        int pcValidBytes;

        LoadedPass(
            BszpBundle.Pass spec, byte[] vsSpv, byte[] fsSpv, int[] drawBuffers,
            IntOpenHashSet activeBindings,
            int mipmappedCtMask,
            RenderPassLayout layout,
            BloodstreamZipUniforms.CompiledBlock uboBlock,
            BloodstreamZipUniforms.CompiledBlock drawBlock
        ) {
            this.spec = spec;
            this.vsSpv = vsSpv;
            this.fsSpv = fsSpv;
            this.drawBuffers = drawBuffers;
            int dm = 0;
            for (int db : drawBuffers) {
                if (db >= 0 && db < 16) dm |= 1 << db;
            }
            this.drawBufferMask = dm;
            int cm = 0;
            int sm = 0;
            int depM = 0;
            int shM = 0;
            for (BszpBundle.Sampler s : spec.samplers()) {
                if (activeBindings != null && !activeBindings.contains(s.binding())) {
                    continue;
                }
                String sn = s.name();
                int ci = BloodstreamZipTargets.canonicalColortexIndex(sn);
                if (ci >= 0) cm |= 1 << ci;
                int si = BloodstreamZipTargets.canonicalShadowcolorIndex(sn);
                if (si >= 0) sm |= 1 << si;
                switch (sn) {
                    case "depthtex0" -> depM |= 1;
                    case "depthtex1" -> depM |= 2;
                    case "depthtex2" -> depM |= 4;
                    case "shadowtex0", "shadow", "watershadow" -> shM |= 1;
                    case "shadowtex1" -> shM |= 2;
                    default -> { /* not a depth/shadow sampler */ }
                }
            }
            this.sampledColortexMask = cm;
            this.sampledShadowcolorMask = sm;
            this.sampledDepthMask = depM;
            this.sampledShadowMask = shM;
            this.mipNeededMask = computeMipNeededMask(spec.vsGlsl(), spec.fsGlsl(), cm, mipmappedCtMask);
            this.layout = layout;
            this.uboBlock = uboBlock;
            this.drawBlock = drawBlock;
        }

        boolean isBlended(BlendFunction defaultBlend) {
            if (spec.blendState() == BszpBundle.BLEND_OFF) return false;
            if (spec.blendState() == BszpBundle.BLEND_ENABLED) return true;
            return defaultBlend != null;
        }

        void close() {
            pipeline = closePipe(pipeline);
            cutoutPipeline = closePipe(cutoutPipeline);
            vsByMissingMask = null;
            frameUboSlice = null;
            frameDrawSlice = null;
        }
    }

    private static final class RedirectGroup {
        final RedirectRole role;
        final int[] drawBuffers;
        final int drawBufferMask;
        final RenderPassLayout layout;
        final RenderPassLayout.Subpass subpass;
        final List<LoadedPass> members = new ArrayList<>();
        final IdentityHashMap<RenderPipeline, CompiledRenderPipeline> cache = new IdentityHashMap<>();
        final EnumMap<PrimitiveTopology, CompiledRenderPipeline> discardByTopo = new EnumMap<>(PrimitiveTopology.class);
        int sampledColortexMask;
        int sampledShadowcolorMask;
        int sampledDepthMask;
        int sampledShadowMask;
        int mipNeededMask;

        RedirectGroup(RedirectRole role, int[] drawBuffers, RenderPassLayout layout) {
            this.role = role;
            this.drawBuffers = drawBuffers;
            int m = 0;
            for (int db : drawBuffers) {
                if (db >= 0 && db < 16) m |= 1 << db;
            }
            this.drawBufferMask = m;
            this.layout = layout;
            this.subpass = layout.subpass(0);
        }

        void addMember(LoadedPass lp) {
            if (lp != null && !members.contains(lp)) {
                members.add(lp);
                sampledColortexMask |= lp.sampledColortexMask;
                sampledShadowcolorMask |= lp.sampledShadowcolorMask;
                sampledDepthMask |= lp.sampledDepthMask;
                sampledShadowMask |= lp.sampledShadowMask;
                mipNeededMask |= lp.mipNeededMask;
            }
        }
    }

    private record RedirectMeta(LoadedPass pass, BuiltPipelineSpec spec, boolean isDiscard, int renderStage, float alphaRef) {}

    /** Reusable snapshot of uploaded UBO/draw/push-constant bindings for merged render passes. */
    private static final class SavedPassBlocks {
        GpuBufferSlice ubo;
        GpuBufferSlice draw;
        final ByteBuffer pc = ByteBuffer.allocateDirect(BszpBundle.MAX_PUSH_CONSTANT_BYTES)
            .order(ByteOrder.LITTLE_ENDIAN);
        int pcValid;

        void capture(LoadedPass lp) {
            this.ubo = lp.frameUboSlice;
            this.draw = lp.frameDrawSlice;
            int n = lp.pcValidBytes;
            this.pcValid = n;
            for (int i = 0; i < n; i++) {
                this.pc.put(i, lp.pcScratch.get(i));
            }
        }

        void clear() {
            this.ubo = null;
            this.draw = null;
            this.pcValid = 0;
        }
    }

    private static final int OPAQUE_KIND_SKY_BASIC = 0;
    private static final int OPAQUE_KIND_CELESTIAL = 1;
    private static final int OPAQUE_KIND_TERRAIN_SOLID = 2;
    private static final int OPAQUE_KIND_TERRAIN_CUTOUT = 3;
    private static final float[] SKY_BASIC_VERTS = {
        0.0f, 0.0f, -0.9999f, 0.0f, 0.0f,
        2.0f, 0.0f, -0.9999f, 2.0f, 0.0f,
        0.0f, 2.0f, -0.9999f, 0.0f, 2.0f,
    };

    private final BloodstreamZipTargets targets = new BloodstreamZipTargets();
    private final BloodstreamZipUniforms uniforms = new BloodstreamZipUniforms();
    private final BloodstreamZipUniforms.DrawContext drawCtx = new BloodstreamZipUniforms.DrawContext();
    private final BloodstreamZipUniforms.DrawContext altDrawCtx = new BloodstreamZipUniforms.DrawContext();
    private final RedirectingRenderPass redirectPassWrapper = new RedirectingRenderPass();

    // Reusable terrain batches.
    private final TerrainBatch shadowSolidBatch = new TerrainBatch();
    private final TerrainBatch shadowCutoutBatch = new TerrainBatch();
    private final TerrainBatch shadowTransBatch = new TerrainBatch();
    private final TerrainBatch gbufSolidBatch = new TerrainBatch();
    private final TerrainBatch gbufCutoutBatch = new TerrainBatch();
    private final TerrainBatch gbufTransBatch = new TerrainBatch();

    // Loaded pack state.
    private volatile boolean loaded;
    private BszpBundle bundle;
    private String loadedPackId = "";
    private String loadedProfileName = "";
    private double lastLoadMs;
    private int lastCacheHits;
    private int lastCacheMisses;
    private int lastCompiledPassCount;
    private int lastSkippedPassCount;
    private String lastError;
    private BloodstreamZipUniforms.CustomUniformReport lastCustomReport =
        new BloodstreamZipUniforms.CustomUniformReport(0, 0, 0, List.of());
    private boolean setupDirty = true;
    private boolean loggedRuntimeError;
    private boolean isMetalBackend;
    private GpuDevice activeDevice;
    private HostCoreRuntime activeRuntime;
    private Path activeCacheDir;
    private BloodstreamShaderc.TargetEnv activeEnv = BloodstreamShaderc.TargetEnv.VULKAN_1_0;
    private GpuFormat compiledFinalFormat;
    private boolean compiledCompactQuad;
    private boolean usesDepth1;
    private boolean usesDepth2;
    private boolean usesShadow1;
    private String lastPrepareError;
    private int lastShadowSections;
    private int lastShadowDraws;

    // Stage-bucketed passes in canonical order.
    private final List<LoadedPass> allPasses = new ArrayList<>();
    private final Map<String, LoadedPass> passByName = new HashMap<>();
    private final List<LoadedPass> setupPasses = new ArrayList<>();
    private final List<LoadedPass> beginPasses = new ArrayList<>();
    private final List<LoadedPass> shadowCompPasses = new ArrayList<>();
    private final List<LoadedPass> preparePasses = new ArrayList<>();
    private final List<LoadedPass> deferredPasses = new ArrayList<>();
    private final List<LoadedPass> compositePasses = new ArrayList<>();
    private LoadedPass shadowPass, shadowSolidPass, shadowCutoutPass, shadowWaterPass;
    private LoadedPass skyBasicPass, skyTexturedPass;
    private LoadedPass terrainPass, terrainCutoutPass, waterPass;
    private LoadedPass entitiesPass, entitiesTransPass, blockPass, blockTransPass;
    private LoadedPass texturedPass, basicPass, weatherPass;
    private LoadedPass beaconPass, spiderEyesPass, glintPass, lightningPass;
    private LoadedPass finalPass;

    // Redirect groups & caches.
    private final List<RedirectGroup> solidGroups = new ArrayList<>();
    private final List<RedirectGroup> transGroups = new ArrayList<>();
    private RedirectGroup weatherGroup;
    private RedirectGroup borderGroup;
    private final IdentityHashMap<CompiledRenderPipeline, RedirectMeta> redirectMeta = new IdentityHashMap<>();
    private final List<CompiledRenderPipeline> ownedRedirects = new ArrayList<>();
    private final Set<String> loggedWarnings = new HashSet<>();
    private volatile RenderPassLayout.Subpass activeRedirectSubpass;
    private RedirectGroup activeRedirectGroup;
    private byte[] discardVertSpv;
    private byte[] discardFragSpv;
    private GpuBuffer fallbackVb;

    // Active render-pass attachment tracking (for strict same-texture hazard avoidance).
    private int curAttachedCtMask;
    private final int[] curAttachedCtSide = new int[BloodstreamZipTargets.COLORTEX_COUNT];
    private final int[] curSampleCtSide = new int[BloodstreamZipTargets.COLORTEX_COUNT];
    private int curAttachedScMask;
    private final int[] curAttachedScSide = new int[BloodstreamZipTargets.SHADOWCOLOR_COUNT];
    private boolean curAttachedDepth0;
    private boolean curAttachedShadow0;

    // Per-frame live external textures.
    private GpuTextureView frameAtlasView;
    private GpuSampler frameAtlasSampler;
    private GpuTextureView frameBlockIdLutView;
    private GpuTextureView frameLightmapView;
    private final Matrix4f vanillaMvScratch = new Matrix4f();
    private final ByteBuffer pcUploadScratch = ByteBuffer.allocateDirect(BszpBundle.MAX_PUSH_CONSTANT_BYTES)
        .order(ByteOrder.LITTLE_ENDIAN);
    private final SavedPassBlocks[] savedBlocks = {
        new SavedPassBlocks(), new SavedPassBlocks(), new SavedPassBlocks(),
        new SavedPassBlocks(), new SavedPassBlocks(),
    };
    private final int[] opaqueKind = new int[5];
    private final LoadedPass[] opaqueLp = new LoadedPass[5];
    private final CompiledRenderPipeline[] opaquePipe = new CompiledRenderPipeline[5];
    private final BuiltPipelineSpec[] opaqueSpec = new BuiltPipelineSpec[5];
    private final GpuBufferSlice[] opaqueVb = new GpuBufferSlice[5];
    private final GpuTextureView[] opaqueTex = new GpuTextureView[5];
    private final float[] celestialVertScratch = new float[30];

    // Cached shadow-pass section list (invalidated by RenderpearlTerrainAccel.meshUploadEpoch or frustum change).
    private boolean shadowCacheValid;
    private long shadowCacheMeshEpoch;
    private SectionRenderDispatcher shadowCacheDispatcher;
    private RotatingSectionStorage<RenderSection> shadowCacheStorage;
    private int shadowCacheMinY, shadowCacheMaxY;
    private int shadowCacheCenterX, shadowCacheCenterY, shadowCacheCenterZ, shadowCacheRad;
    private boolean shadowCacheCompactQuad;
    private double shadowCacheCamX, shadowCacheCamY, shadowCacheCamZ;
    private double shadowCacheBxX, shadowCacheBxY, shadowCacheBxZ;
    private double shadowCacheByX, shadowCacheByY, shadowCacheByZ;
    private double shadowCacheBzX, shadowCacheBzY, shadowCacheBzZ;
    private float shadowCacheOffX, shadowCacheOffY, shadowCacheOffZ;
    private float shadowCacheR, shadowCacheZHalf;

    // -------------------------------------------------------------------------
    // Public API
    // -------------------------------------------------------------------------

    /** Loads, compiles, and validates a {@code BSZP} v1 bundle for {@link BloodstreamShaderc.TargetEnv#VULKAN_1_0}. */
    public boolean loadBundle(GpuDevice device, Path cacheDir, byte[] bszpBytes) {
        return loadBundle(device, cacheDir, bszpBytes, BloodstreamShaderc.TargetEnv.VULKAN_1_0, null);
    }

    /** Loads, compiles, and validates a {@code BSZP} v1 bundle with optional runtime diagnostics. */
    public boolean loadBundle(GpuDevice device, Path cacheDir, byte[] bszpBytes, HostCoreRuntime runtime) {
        return loadBundle(device, cacheDir, bszpBytes, BloodstreamShaderc.TargetEnv.VULKAN_1_0, runtime);
    }

    /**
     * Parses, compiles (in parallel via {@link BloodstreamShaderc} with SHA-256 disk caching), and
     * builds Renderpearl pipelines for a {@code BSZP} v1 shaderpack bundle.
     */
    public boolean loadBundle(
        GpuDevice device,
        Path cacheDir,
        byte[] bszpBytes,
        BloodstreamShaderc.TargetEnv env,
        HostCoreRuntime runtime
    ) {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(bszpBytes, "bszpBytes");
        Objects.requireNonNull(env, "env");
        long t0 = System.nanoTime();
        unloadPack();
        this.activeDevice = device;
        this.activeRuntime = runtime;
        this.activeCacheDir = cacheDir;
        this.activeEnv = env;
        this.lastError = null;
        this.loggedRuntimeError = false;

        String backend = device.getDeviceInfo() != null ? device.getDeviceInfo().backendName() : "";
        this.isMetalBackend = backend != null && backend.toLowerCase(Locale.ROOT).contains("metal");

        try {
            BszpBundle parsed = BszpBundle.parse(bszpBytes);
            this.bundle = parsed;
            this.lastCustomReport = uniforms.configure(parsed);
            if (!lastCustomReport.errors().isEmpty()) {
                for (String err : lastCustomReport.errors()) {
                    warnOnce("cunif:" + err, "custom uniform skipped: " + err);
                }
            }

            boolean compactQuad = TerrainShaderAccel.compactQuadActive;
            this.compiledCompactQuad = compactQuad;
            BloodstreamShaderc.BatchResult batch = BloodstreamShaderc.compileAll(parsed, cacheDir, env, compactQuad);
            this.lastCacheHits = batch.cacheHits();
            this.lastCacheMisses = batch.cacheMisses();
            for (String err : batch.errors()) {
                warnOnce("spv:" + err, "shader compile failed: " + err);
            }

            ensureFallbackVertexBuffer(device);

            BszpBundle.Header hdr = parsed.header();
            int usedCtMask = 1; // always keep colortex0
            int gbufCtMask = 0;
            int compiled = 0;
            int skipped = 0;
            String firstCoreError = null;
            boolean anyDepth1 = false;
            boolean anyDepth2 = false;
            boolean anyShadow1 = false;

            List<BszpBundle.Pass> specs = parsed.passes();
            for (int i = 0; i < specs.size(); i++) {
                BszpBundle.Pass ps = specs.get(i);
                BloodstreamShaderc.CompiledPass cp = batch.passes().get(i);
                if (!cp.ok()) {
                    skipped++;
                    if (firstCoreError == null && isCorePass(ps.name())) {
                        firstCoreError = "core pass '" + ps.name() + "' failed to compile: " + cp.error();
                    }
                    continue;
                }
                this.lastPrepareError = null;
                LoadedPass lp = prepareLoadedPass(device, hdr, ps, cp.vsSpv(), cp.fsSpv(), GpuFormat.RGBA8_UNORM);
                if (lp == null) {
                    skipped++;
                    if (firstCoreError == null && isCorePass(ps.name())) {
                        String detail = this.lastPrepareError != null ? this.lastPrepareError : "pipeline creation failed";
                        firstCoreError = "core pass '" + ps.name() + "' failed to build pipeline: " + detail;
                    }
                    continue;
                }
                allPasses.add(lp);
                passByName.put(ps.name(), lp);
                usedCtMask |= lp.sampledColortexMask;
                if ((lp.sampledDepthMask & 2) != 0
                    || (ps.kind() == BszpBundle.KIND_GBUFFER && (lp.sampledDepthMask & 1) != 0)) {
                    anyDepth1 = true;
                }
                if ((lp.sampledDepthMask & 4) != 0) anyDepth2 = true;
                if ((lp.sampledShadowMask & 2) != 0
                    || (ps.kind() == BszpBundle.KIND_SHADOW && (lp.sampledShadowMask & 1) != 0)) {
                    anyShadow1 = true;
                }
                if (ps.kind() != BszpBundle.KIND_SHADOW
                    && ps.kind() != BszpBundle.KIND_SHADOW_COMP
                    && ps.kind() != BszpBundle.KIND_FINAL) {
                    usedCtMask |= lp.drawBufferMask;
                    if (ps.kind() == BszpBundle.KIND_GBUFFER) {
                        gbufCtMask |= lp.drawBufferMask;
                    }
                }
                compiled++;
            }

            if (firstCoreError != null) {
                throw new IllegalStateException(firstCoreError);
            }
            if (compiled == 0) {
                throw new IllegalStateException("No shaderpack passes compiled successfully");
            }

            this.usesDepth1 = anyDepth1;
            this.usesDepth2 = anyDepth2;
            this.usesShadow1 = anyShadow1;
            applyMipmapFallback(hdr);
            bucketPasses();
            if (terrainPass == null) {
                throw new IllegalStateException("bundle is missing required core pass 'gbuffers_terrain'");
            }
            buildRedirectGroups();
            targets.configureBundle(parsed, usedCtMask, gbufCtMask, cacheDir, env);

            this.compiledFinalFormat = GpuFormat.RGBA8_UNORM;
            this.lastCompiledPassCount = compiled;
            this.lastSkippedPassCount = skipped;
            this.loadedPackId = hdr.packId();
            this.loadedProfileName = hdr.profileName();
            this.setupDirty = true;
            this.lastLoadMs = (System.nanoTime() - t0) * 1.0e-6;
            this.loaded = true;
            return true;
        } catch (RuntimeException ex) {
            this.lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
            this.lastLoadMs = (System.nanoTime() - t0) * 1.0e-6;
            System.err.println("[bloodstream-zip] ERROR loading BSZP bundle: " + lastError);
            if (runtime != null) {
                runtime.diagnostics().error("BSZ_LOAD_FAIL", lastError);
            }
            unloadPack();
            return false;
        }
    }

    /** Hooked on {@code TextureAtlas.upload} (tail) to rebuild {@code marrow_BlockIdLut}. */
    public void onBlockAtlasUpload(TextureAtlas atlas, SpriteLoader.Preparations prep) {
        targets.onBlockAtlasUpload(atlas, prep);
    }

    /** Clears cached redirected vanilla pipelines (call on {@code F3+T} reload). */
    public void onPipelineCacheChanged() {
        clearRedirectCaches();
        if (loaded && activeDevice != null && TerrainShaderAccel.compactQuadActive != compiledCompactQuad) {
            try {
                recompileTerrainPasses(activeDevice, TerrainShaderAccel.compactQuadActive);
            } catch (RuntimeException ex) {
                this.lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                System.err.println("[bloodstream-zip] ERROR recompiling terrain passes on reload: " + lastError);
                if (activeRuntime != null) {
                    activeRuntime.diagnostics().error("BSZ_RECOMPILE_FAIL", lastError);
                }
                unloadPack();
            }
        }
    }

    /** Unloads the active shaderpack while preserving cached block-atlas sprite metadata. */
    public void unload() {
        unloadPack();
    }

    /** Feeds a forward-Z {@code [0, 1]} center-depth sample into {@code centerDepthSmooth}. */
    public void setCenterDepthSample(float depth01) {
        uniforms.setCenterDepthSample(depth01);
    }

    /** Resets temporal history and marks {@code setup*} passes to re-run (call on world/dimension change). */
    public void onLevelChanged() {
        uniforms.resetHistory();
        invalidateShadowBatchCache();
        setupDirty = true;
    }

    /** Applies a {@code BSUV} v1 custom-uniform frame packet (zero allocation). */
    public int applyBsuv(ByteBuffer bsuvPacket) {
        return uniforms.applyBsuv(bsuvPacket);
    }

    public boolean isLoaded() { return loaded; }
    public String loadedPackId() { return loadedPackId; }
    public String loadedProfileName() { return loadedProfileName; }
    public double lastLoadMs() { return lastLoadMs; }
    public int lastCacheHits() { return lastCacheHits; }
    public int lastCacheMisses() { return lastCacheMisses; }
    public int lastCompiledPassCount() { return lastCompiledPassCount; }
    public int lastSkippedPassCount() { return lastSkippedPassCount; }
    public String lastError() { return lastError; }
    public BloodstreamZipUniforms.CustomUniformReport lastCustomUniformReport() { return lastCustomReport; }
    public boolean isCompiledCompactQuad() { return compiledCompactQuad; }
    public boolean isCloudsOff() { return bundle != null && bundle.header().hasFlag(BszpBundle.FLAG_CLOUDS_OFF); }
    public int lastShadowSections() { return lastShadowSections; }
    public int lastShadowDraws() { return lastShadowDraws; }

    /**
     * Redirects a vanilla {@link RenderPipeline} while {@link #renderFrame} is executing a
     * {@code PreparedFrame}, {@code WeatherEffectRenderer}, or {@code WorldBorderRenderer} pass.
     * Returns {@code null} in all other cases (single volatile reference check on the fast path).
     */
    public CompiledRenderPipeline redirectPipeline(RenderPipeline pipeline, RenderPassLayout.Subpass subpass) {
        if (subpass == null || subpass != activeRedirectSubpass || !loaded || pipeline == null) {
            return null;
        }
        RedirectGroup grp = activeRedirectGroup;
        if (grp == null || activeDevice == null) {
            return null;
        }
        CompiledRenderPipeline cached = grp.cache.get(pipeline);
        if (cached != null) {
            return cached;
        }
        CompiledRenderPipeline built = buildRedirectPipeline(grp, pipeline);
        if (built != null) {
            grp.cache.put(pipeline, built);
        }
        return built;
    }

    /**
     * Executes the loaded {@code BSZP} v1 shaderpack for the current frame in canonical
     * OptiFine/Iris order without issuing any mid-frame {@code encoder.submit()}.
     *
     * @return {@code true} if the frame was rendered into {@code mainTarget}; {@code false} to
     *     fall back to vanilla rendering.
     */
    public boolean renderFrame(
        Minecraft mc,
        HostCoreRuntime runtime,
        LevelRenderer levelRenderer,
        LevelRenderState lrs,
        RenderTarget mainTarget,
        FeatureRenderDispatcher.PreparedFrame preparedFrame,
        GpuBufferSlice fogBuffer,
        Matrix4fc capturedProjectionOrNull
    ) {
        if (!loaded || bundle == null || mc == null || mc.level == null || mc.gameRenderer == null
            || levelRenderer == null || lrs == null || mainTarget == null) {
            return false;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        GpuTextureView mainColorView = mainTarget.getColorTextureView();
        GpuTextureView mainDepthView = mainTarget.getDepthTextureView();
        int w = mainTarget.width;
        int h = mainTarget.height;
        if (device == null || mainColorView == null || mainDepthView == null || w <= 0 || h <= 0) {
            return false;
        }
        if (mainDepthView.texture().getFormat() != GpuFormat.D32_FLOAT) {
            warnOnce("depth_fmt", "Expected D32_FLOAT mainDepth, got " + mainDepthView.texture().getFormat());
            return false;
        }
        TextureHandle atlasHandle = BloodstreamZipTargets.lookupBlockAtlas(mc);
        GpuTextureView atlasView = atlasHandle != null ? atlasHandle.textureView() : null;
        if (atlasView == null) {
            return false;
        }
        this.activeDevice = device;
        this.activeRuntime = runtime;

        try {
            executeFrame(
                mc, device, levelRenderer, lrs,
                mainColorView, mainDepthView, w, h,
                preparedFrame, fogBuffer, capturedProjectionOrNull,
                atlasHandle, atlasView);
            return true;
        } catch (RuntimeException ex) {
            if (!loggedRuntimeError) {
                loggedRuntimeError = true;
                lastError = ex.getClass().getSimpleName() + ": " + ex.getMessage();
                System.err.println("[bloodstream-zip] ERROR in renderFrame (" + loadedPackId + "): " + lastError);
                ex.printStackTrace(System.err);
                if (runtime != null) {
                    runtime.diagnostics().error("BSZ_RENDER_FAIL", lastError);
                }
            }
            activeRedirectSubpass = null;
            activeRedirectGroup = null;
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // Public static CreateInfo builder (shared with offline PipelineValidator gate)
    // -------------------------------------------------------------------------

    /**
     * Resolves the effective {@code draw_buffers} array for {@code pass} (clamped to {@link #MAX_MRT}),
     * applying OptiFine/Iris defaults when {@code draw_buffer_count == 0}.
     */
    public static int[] resolveDrawBuffers(BszpBundle.Pass pass, SpvModule.Reflection fsRefl) {
        if (pass.kind() == BszpBundle.KIND_FINAL) {
            return new int[] { 0 };
        }
        int declared = pass.drawBufferCount();
        if (declared > 0) {
            int n = Math.min(declared, MAX_MRT);
            int[] out = new int[n];
            for (int i = 0; i < n; i++) {
                out[i] = pass.drawBuffer(i);
            }
            return out;
        }
        int maxLoc = -1;
        if (fsRefl != null) {
            List<SpvModule.Reflection.InterfaceVariable> outs = fsRefl.outputs();
            for (int i = 0; i < outs.size(); i++) {
                int loc = outs.get(i).location();
                if (loc > maxLoc) maxLoc = loc;
            }
        }
        if (pass.kind() == BszpBundle.KIND_SHADOW) {
            if (maxLoc < 0) return new int[0]; // depth-only shadow pass
            int n = Math.min(maxLoc + 1, BszpBundle.SHADOWCOLOR_COUNT);
            int[] out = new int[n];
            for (int i = 0; i < n; i++) out[i] = i;
            return out;
        }
        if (pass.kind() == BszpBundle.KIND_SHADOW_COMP) {
            int n = Math.max(1, Math.min(maxLoc + 1, BszpBundle.SHADOWCOLOR_COUNT));
            int[] out = new int[n];
            for (int i = 0; i < n; i++) out[i] = i;
            return out;
        }
        int n = Math.max(1, Math.min(maxLoc + 1, MAX_MRT));
        int[] out = new int[n];
        for (int i = 0; i < n; i++) out[i] = i;
        return out;
    }

    /** Resolves the list of color {@link GpuFormat}s for a pass's {@code drawBuffers}. */
    public static List<GpuFormat> resolveColorFormats(
        BszpBundle.Header header, int passKind, int[] drawBuffers, GpuFormat mainColorFormat
    ) {
        if (passKind == BszpBundle.KIND_FINAL) {
            return List.of(mainColorFormat != null ? mainColorFormat : GpuFormat.RGBA8_UNORM);
        }
        boolean isShadow = passKind == BszpBundle.KIND_SHADOW || passKind == BszpBundle.KIND_SHADOW_COMP;
        List<GpuFormat> out = new ArrayList<>(drawBuffers.length);
        for (int db : drawBuffers) {
            int idx = Math.max(0, db);
            if (isShadow) {
                out.add(BloodstreamZipTargets.mapGlFormat(header.shadowcolorFormat(Math.min(idx, 1))));
            } else {
                out.add(BloodstreamZipTargets.mapGlFormat(header.colortexFormat(Math.min(idx, 15))));
            }
        }
        return out;
    }

    /** Builds a {@link RenderPassLayout} for {@code pass} (usable offline without a {@link GpuDevice}). */
    public static RenderPassLayout buildPassLayout(
        BszpBundle.Header header, BszpBundle.Pass pass, int[] drawBuffers, GpuFormat mainColorFormat
    ) {
        List<GpuFormat> colors = resolveColorFormats(header, pass.kind(), drawBuffers, mainColorFormat);
        boolean withDepth = pass.kind() == BszpBundle.KIND_SHADOW || pass.kind() == BszpBundle.KIND_GBUFFER;
        return BloodstreamZipTargets.createLayout("bsz_" + pass.name(), colors, withDepth ? GpuFormat.D32_FLOAT : null);
    }

    /** Returns the default {@link BlendFunction} for a pass when {@code blend_state == BLEND_DEFAULT}. */
    public static BlendFunction defaultBlendForPass(BszpBundle.Pass pass) {
        if (pass.kind() != BszpBundle.KIND_GBUFFER) {
            return null;
        }
        return switch (pass.name()) {
            case "gbuffers_water", "gbuffers_hand_water", "gbuffers_weather",
                 "gbuffers_entities_translucent", "gbuffers_block_translucent",
                 "gbuffers_skybasic", "gbuffers_clouds", "gbuffers_beaconbeam",
                 "gbuffers_textured", "gbuffers_textured_lit" -> BlendFunction.TRANSLUCENT;
            case "gbuffers_skytextured", "gbuffers_spidereyes" -> BlendFunction.ADDITIVE;
            case "gbuffers_lightning" -> BlendFunction.LIGHTNING;
            case "gbuffers_armor_glint" -> BlendFunction.GLINT;
            default -> null;
        };
    }

    /**
     * Builds the exact {@link CreateInfo} (with {@link SpvModule#reflect()}-filtered uniforms,
     * attributes, vertex buffers, and push-constant size) used by {@link BloodstreamZipRunner}.
     */
    public static BuiltPipelineSpec buildPassCreateInfo(
        String pipelineName,
        BszpBundle.Header header,
        BszpBundle.Pass pass,
        SpvModule vs,
        SpvModule fs,
        RenderPassLayout.Subpass subpass,
        int[] targetDrawBuffers,
        int activeWriteCount,
        List<VertexFormat> vanillaFormats,
        boolean isRedirect,
        boolean cull,
        DepthStencilState depthStencil,
        PrimitiveTopology topology,
        BlendFunction defaultBlend
    ) throws ShaderCompileException {
        SpvModule.Reflection vsRefl = vs.reflect();
        SpvModule.Reflection fsRefl = fs.reflect();

        // 1. Collect active set=0 descriptor bindings from SPIR-V reflection.
        IntOpenHashSet activeBindings = new IntOpenHashSet();
        collectSet0Bindings(vsRefl, activeBindings);
        collectSet0Bindings(fsRefl, activeBindings);

        List<CreateInfo.Uniform> uniformsOut = new ArrayList<>(activeBindings.size());
        IntOpenHashSet emitted = new IntOpenHashSet(activeBindings.size());
        boolean hasUbo = false;
        boolean hasDrawUbo = false;
        boolean hasTvb = false;
        boolean hasBlut = false;

        if (pass.uboBinding() >= 0 && activeBindings.contains(pass.uboBinding())) {
            uniformsOut.add(new CreateInfo.Uniform(U_NAME_UBO, 0, pass.uboBinding(), UniformType.UNIFORM_BUFFER, null));
            emitted.add(pass.uboBinding());
            hasUbo = true;
        }
        if (pass.drawMode() == BszpBundle.DRAW_UBO && pass.drawBinding() >= 0
            && activeBindings.contains(pass.drawBinding()) && emitted.add(pass.drawBinding())) {
            uniformsOut.add(new CreateInfo.Uniform(U_NAME_DRAW, 0, pass.drawBinding(), UniformType.UNIFORM_BUFFER, null));
            hasDrawUbo = true;
        }
        if (pass.terrainVbufBinding() >= 0
            && activeBindings.contains(pass.terrainVbufBinding()) && emitted.add(pass.terrainVbufBinding())) {
            uniformsOut.add(new CreateInfo.Uniform(
                U_NAME_TVB, 0, pass.terrainVbufBinding(), UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_UINT));
            hasTvb = true;
        }
        if (pass.blockIdLutBinding() >= 0
            && activeBindings.contains(pass.blockIdLutBinding()) && emitted.add(pass.blockIdLutBinding())) {
            uniformsOut.add(new CreateInfo.Uniform(
                U_NAME_BLUT, 0, pass.blockIdLutBinding(), UniformType.COMBINED_IMAGE_SAMPLER, null));
            hasBlut = true;
        }

        List<BoundSampler> activeSamplers = new ArrayList<>(pass.samplers().size());
        boolean claimedSampler0 = false;
        for (BszpBundle.Sampler s : pass.samplers()) {
            int b = s.binding();
            if (!activeBindings.contains(b) || !emitted.add(b)) {
                continue;
            }
            String uName;
            if (isRedirect && !claimedSampler0 && isPrimaryAlbedoSampler(s.name())) {
                uName = U_NAME_VANILLA_ALBEDO;
                claimedSampler0 = true;
            } else {
                uName = "bsz_s" + b;
            }
            uniformsOut.add(new CreateInfo.Uniform(uName, 0, b, UniformType.COMBINED_IMAGE_SAMPLER, null));
            activeSamplers.add(new BoundSampler(s.name(), uName, b, s.kind(), s.isShadow()));
        }

        // 2. Push-constant size (0 if stripped by shaderc -O).
        int maxReflPc = Math.max(maxPushConstantSize(vsRefl), maxPushConstantSize(fsRefl));
        int pcSize = 0;
        if (maxReflPc > 0) {
            pcSize = pass.drawMode() == BszpBundle.DRAW_PUSH_CONSTANT
                ? Math.max(maxReflPc, pass.drawBytes())
                : maxReflPc;
        }

        // 3. Vertex buffers and attribute bindings.
        List<CreateInfo.VertexBuffer> vbs;
        List<CreateInfo.AttribBinding> attribs;
        int fallbackSlot = -1;

        if (pass.vertexMode() == BszpBundle.VERTEX_MODE_FULLSCREEN_QUAD) {
            vbs = List.of();
            attribs = List.of();
        } else if (pass.vertexMode() == BszpBundle.VERTEX_MODE_TERRAIN_PULL_264) {
            attribs = filterChunkAttribs(vsRefl);
            vbs = attribs.isEmpty() ? List.of() : CHUNK_VBS;
        } else {
            List<SpvModule.Reflection.InterfaceVariable> ins = vsRefl != null ? vsRefl.inputs() : List.of();
            if (ins.isEmpty()) {
                vbs = List.of();
                attribs = List.of();
            } else {
                Int2ObjectOpenHashMap<BszpBundle.VsInput> byLoc = new Int2ObjectOpenHashMap<>();
                for (BszpBundle.VsInput vi : pass.vsInputs()) {
                    byLoc.put(vi.location(), vi);
                }
                List<VertexFormat> fmts = vanillaFormats != null ? vanillaFormats : List.of();
                // RenderPipeline.getVertexFormatBindings() is fixed-length MAX_VERTEX_BUFFERS padded with nulls.
                int candidateFallbackSlot = -1;
                for (int s = 0; s < CreateInfo.MAX_VERTEX_BUFFERS; s++) {
                    if (s >= fmts.size() || fmts.get(s) == null) {
                        candidateFallbackSlot = s;
                        break;
                    }
                }
                attribs = new ArrayList<>(ins.size());
                int usedSlots = 0;
                boolean needFallback = false;

                for (int i = 0; i < ins.size(); i++) {
                    SpvModule.Reflection.InterfaceVariable iv = ins.get(i);
                    int loc = iv.location();
                    BszpBundle.VsInput meta = byLoc.get(loc);
                    String attrName = (meta != null && !meta.name().isEmpty()) ? meta.name() : iv.name();
                    int baseType = iv.type() != null ? iv.type().baseType() : Spvc.SPVC_BASETYPE_FP32;
                    int vecSize = iv.type() != null ? Math.max(1, iv.type().vectorSize()) : 1;
                    int wantKind = classifySpvcBaseType(baseType, meta != null ? meta.typeTag() : -1);

                    CreateInfo.AttribBinding mapped = matchVanillaAttrib(fmts, attrName, loc, wantKind, vecSize);
                    if (mapped != null) {
                        attribs.add(mapped);
                        usedSlots |= 1 << mapped.bufferSlot();
                    } else {
                        if (candidateFallbackSlot < 0) {
                            throw new ShaderCompileException("No free vertex buffer slot for fallback attributes in " + pipelineName);
                        }
                        attribs.add(fallbackAttrib(candidateFallbackSlot, loc, attrName, wantKind));
                        needFallback = true;
                    }
                }
                vbs = new ArrayList<>(Integer.bitCount(usedSlots) + (needFallback ? 1 : 0));
                for (int slot = 0; slot < fmts.size(); slot++) {
                    if ((usedSlots & (1 << slot)) != 0) {
                        VertexFormat vf = fmts.get(slot);
                        vbs.add(new CreateInfo.VertexBuffer(slot, vf.getVertexSize(), vf.getStepRate()));
                    }
                }
                if (needFallback) {
                    fallbackSlot = candidateFallbackSlot;
                    vbs.add(new CreateInfo.VertexBuffer(fallbackSlot, FALLBACK_VB_STRIDE, 1));
                }
            }
        }

        // 4. Color target states (PipelineValidator requires identical BlendFunction across all targets).
        List<GpuFormat> colorFmts = resolveColorFormats(
            header, pass.kind(), targetDrawBuffers,
            subpass.renderPassLayout().attachmentFormats().isEmpty()
                ? GpuFormat.RGBA8_UNORM
                : subpass.renderPassLayout().attachmentFormats().get(0));
        boolean anyInt = false;
        for (int i = 0; i < colorFmts.size(); i++) {
            if (BloodstreamZipTargets.isIntegerFormat(colorFmts.get(i))) {
                anyInt = true;
                break;
            }
        }
        Optional<BlendFunction> blend = Optional.empty();
        if (!anyInt) {
            if (pass.blendState() == BszpBundle.BLEND_ENABLED) {
                blend = Optional.of(new BlendFunction(
                    mapBlendFactor(pass.blendSrcRgb()),
                    mapBlendFactor(pass.blendDstRgb()),
                    mapBlendFactor(pass.blendSrcAlpha()),
                    mapBlendFactor(pass.blendDstAlpha())));
            } else if (pass.blendState() == BszpBundle.BLEND_DEFAULT && defaultBlend != null) {
                blend = Optional.of(defaultBlend);
            }
        }
        List<ColorTargetState> cts = new ArrayList<>(targetDrawBuffers.length);
        for (int i = 0; i < targetDrawBuffers.length; i++) {
            int mask = (i < activeWriteCount && targetDrawBuffers[i] >= 0)
                ? ColorTargetState.WRITE_ALL
                : ColorTargetState.WRITE_NONE;
            cts.add(new ColorTargetState(blend, mask));
        }

        CreateInfo ci = new CreateInfo(
            pipelineName, List.of(vs, fs), vbs, attribs, uniformsOut,
            pcSize, depthStencil, PolygonMode.FILL, cull, cts, topology, subpass);
        return new BuiltPipelineSpec(
            ci, targetDrawBuffers, hasUbo, hasDrawUbo, hasTvb, hasBlut, pcSize, fallbackSlot, activeSamplers);
    }

    /** Maps an OpenGL {@code BLEND_*} factor to Renderpearl {@link BlendFactor}. */
    public static BlendFactor mapBlendFactor(int glFactor) {
        return switch (glFactor) {
            case BszpBundle.GL_BLEND_ZERO -> BlendFactor.ZERO;
            case BszpBundle.GL_BLEND_ONE -> BlendFactor.ONE;
            case BszpBundle.GL_BLEND_SRC_COLOR -> BlendFactor.SRC_COLOR;
            case BszpBundle.GL_BLEND_ONE_MINUS_SRC_COLOR -> BlendFactor.ONE_MINUS_SRC_COLOR;
            case BszpBundle.GL_BLEND_SRC_ALPHA -> BlendFactor.SRC_ALPHA;
            case BszpBundle.GL_BLEND_ONE_MINUS_SRC_ALPHA -> BlendFactor.ONE_MINUS_SRC_ALPHA;
            case BszpBundle.GL_BLEND_DST_ALPHA -> BlendFactor.DST_ALPHA;
            case BszpBundle.GL_BLEND_ONE_MINUS_DST_ALPHA -> BlendFactor.ONE_MINUS_DST_ALPHA;
            case BszpBundle.GL_BLEND_DST_COLOR -> BlendFactor.DST_COLOR;
            case BszpBundle.GL_BLEND_ONE_MINUS_DST_COLOR -> BlendFactor.ONE_MINUS_DST_COLOR;
            case BszpBundle.GL_BLEND_SRC_ALPHA_SATURATE -> BlendFactor.SRC_ALPHA_SATURATE;
            case BszpBundle.GL_BLEND_CONSTANT_COLOR -> BlendFactor.CONSTANT_COLOR;
            case BszpBundle.GL_BLEND_ONE_MINUS_CONSTANT_COLOR -> BlendFactor.ONE_MINUS_CONSTANT_COLOR;
            case BszpBundle.GL_BLEND_CONSTANT_ALPHA -> BlendFactor.CONSTANT_ALPHA;
            case BszpBundle.GL_BLEND_ONE_MINUS_CONSTANT_ALPHA -> BlendFactor.ONE_MINUS_CONSTANT_ALPHA;
            default -> BlendFactor.ONE;
        };
    }

    /**
     * Wraps {@code void main()} of a fragment shader with an alpha-discard check on its
     * {@code location = 0} {@code vec4} output when the pack has no explicit alpha test.
     * Returns {@code null} if the shader already handles alpha testing or cannot be wrapped cleanly.
     */
    public static String injectCutoutAlphaTest(BszpBundle.Pass pass, float threshold) {
        if (pass.alphaTestFunc() != BszpBundle.ALPHA_OFF) return null;
        String fs = pass.fsGlsl();
        if (fs.contains("alphaTestRef") || fs.contains("marrow_alpha_test_main")) return null;
        String outName = findLoc0Vec4Out(fs);
        if (outName == null) return null;
        int mainIdx = findLastMainDecl(fs);
        if (mainIdx < 0) return null;
        int nameIdx = fs.indexOf("main", mainIdx);
        String ref = String.format(Locale.ROOT, "%.4f", threshold);
        return fs.substring(0, nameIdx)
            + "marrow_bsz_cutout_main"
            + fs.substring(nameIdx + 4)
            + "\nvoid main() {\n    marrow_bsz_cutout_main();\n    if ("
            + outName + ".a < " + ref + ") discard;\n}\n";
    }

    // -------------------------------------------------------------------------
    // Frame execution (exact OptiFine/Iris order, zero mid-frame submit)
    // -------------------------------------------------------------------------

    private void executeFrame(
        Minecraft mc,
        GpuDevice device,
        LevelRenderer levelRenderer,
        LevelRenderState lrs,
        GpuTextureView mainColorView,
        GpuTextureView mainDepthView,
        int w,
        int h,
        FeatureRenderDispatcher.PreparedFrame preparedFrame,
        GpuBufferSlice fogBuffer,
        Matrix4fc capturedProjOrNull,
        TextureHandle atlasHandle,
        GpuTextureView atlasView
    ) {
        if (fogBuffer != null) {
            RenderSystem.setShaderFog(fogBuffer);
        }
        CommandEncoder encoder = device.createCommandEncoder();
        boolean resized = targets.ensureReady(device, encoder, w, h);
        if (resized) {
            setupDirty = true;
        }

        this.frameAtlasView = atlasView;
        this.frameAtlasSampler = (atlasHandle.sampler() != null && !atlasHandle.sampler().isClosed())
            ? atlasHandle.sampler() : targets.nearestClamp;
        this.frameBlockIdLutView = targets.ensureBlockIdLut(device, encoder, atlasView);
        GpuTextureView lmView = mc.gameRenderer.levelLightmap();
        this.frameLightmapView = (lmView != null && !lmView.isClosed()) ? lmView : targets.whiteView;

        // Recompile TERRAIN_PULL_264 vertex shaders if Vessel toggled compact 64 B BakedQuad records.
        boolean wantCompactQuad = TerrainShaderAccel.compactQuadActive;
        if (wantCompactQuad != compiledCompactQuad) {
            recompileTerrainPasses(device, wantCompactQuad);
        }

        // Recompile final pass if swapchain/mainTarget color format changed.
        GpuFormat mainColorFmt = mainColorView.texture().getFormat();
        if (finalPass != null && compiledFinalFormat != mainColorFmt) {
            recompileFinalPass(device, mainColorFmt);
        }

        uniforms.updateFrame(
            mc, lrs, w, h, targets.atlasWidth(), targets.atlasHeight(),
            capturedProjOrNull, resized);

        long uboAlign = Math.max(256L, device.getDeviceInfo().limits().minUniformOffsetAlignment());
        DeviceFeatures features = device.getDeviceInfo().features();
        boolean useMdi = features.drawIndirect() && features.multiDrawIndirect() && features.nonZeroFirstInstance();
        int maxIndirect = device.getDeviceInfo().limits().maxDrawIndirectDrawCount();
        boolean nonZeroFirstInst = features.nonZeroFirstInstance();
        TransientMemory tm = encoder.transientMemory();

        Vec3 camPos = lrs.cameraRenderState.pos;
        boolean runShadows = targets.hasShadowTargets()
            && uniforms.dimension != 1
            && (shadowPass != null || shadowSolidPass != null || shadowCutoutPass != null || shadowWaterPass != null);

        // Prepare all terrain batches & sequential quad index buffer BEFORE opening render passes.
        this.lastShadowDraws = 0;
        if (runShadows) {
            prepareShadowTerrainBatches(levelRenderer, camPos.x, camPos.y, camPos.z, tm, useMdi);
            this.lastShadowSections = shadowSolidBatch.sectionCount()
                + shadowCutoutBatch.sectionCount() + shadowTransBatch.sectionCount();
        } else {
            invalidateShadowBatchCache();
            this.lastShadowSections = 0;
        }
        OptionsRenderState opts = mc.gameRenderer.gameRenderState().optionsRenderState;
        prepareMainTerrainBatches(levelRenderer, opts, tm, useMdi);

        int maxSeqIdx = Math.max(
            Math.max(shadowSolidBatch.maxSequentialIndexCount(),
                Math.max(shadowCutoutBatch.maxSequentialIndexCount(), shadowTransBatch.maxSequentialIndexCount())),
            Math.max(gbufSolidBatch.maxSequentialIndexCount(),
                Math.max(gbufCutoutBatch.maxSequentialIndexCount(), gbufTransBatch.maxSequentialIndexCount())));
        GpuBuffer seqIb = null;
        IndexType seqIt = null;
        if (maxSeqIdx > 0) {
            RenderSystem.AutoStorageIndexBuffer auto = RenderSystem.getSequentialBuffer(PrimitiveTopology.QUADS);
            seqIb = auto.getBuffer(maxSeqIdx);
            seqIt = auto.type();
        }

        // Arm lazy per-frame clears (folded into LoadOp.CLEAR, dropped on DontLoad/copy, flushed only if sampled).
        targets.beginFrameClears(usesDepth1, usesDepth2, usesShadow1);

        // 1. setup* (once per load/resize/level change) & begin*.
        if (setupDirty && !setupPasses.isEmpty()) {
            runFullscreenList(device, encoder, tm, uboAlign, setupPasses);
            setupDirty = false;
        }
        if (!beginPasses.isEmpty()) {
            runFullscreenList(device, encoder, tm, uboAlign, beginPasses);
        }

        // 2. shadow / shadow_solid / shadow_cutout -> copy shadowtex0->shadowtex1 -> shadow_water -> shadowcomp*.
        if (runShadows) {
            runShadowStage(encoder, tm, uboAlign, seqIb, seqIt, maxIndirect, nonZeroFirstInst);
        }
        if (!shadowCompPasses.isEmpty() && targets.hasShadowTargets()) {
            runShadowCompList(encoder, tm, uboAlign, shadowCompPasses);
        }

        // 3. prepare* (fullscreen, ping-pong colortex flips).
        if (!preparePasses.isEmpty()) {
            runFullscreenList(device, encoder, tm, uboAlign, preparePasses);
        }

        // 4. Opaque G-buffers: skybasic, skytextured, terrain (SOLID + CUTOUT), coalesced when compatible.
        runOpaqueSkyAndTerrain(mc, device, encoder, tm, uboAlign, seqIb, seqIt, maxIndirect, nonZeroFirstInst);

        vanillaMvScratch.set(RenderSystem.getModelViewMatrixCopy());
        if (preparedFrame != null && !solidGroups.isEmpty()) {
            for (int i = 0; i < solidGroups.size(); i++) {
                RedirectGroup grp = solidGroups.get(i);
                runRedirectGroup(device, encoder, tm, uboAlign, grp, () -> preparedFrame.executeSolid(redirectPassWrapper));
            }
        }

        // 5. Copy depthtex0 -> depthtex1 (pre-water opaque depth) only when sampled.
        if (usesDepth1) {
            targets.copyDepth0To(encoder, 1);
        }

        // 6. deferred* (fullscreen, ping-pong colortex flips).
        if (!deferredPasses.isEmpty()) {
            runFullscreenList(device, encoder, tm, uboAlign, deferredPasses);
        }

        // 7. Translucent G-buffers: gbuffers_water (back-to-front), translucent entities/textured, weather, border.
        if (!gbufTransBatch.isEmpty()) {
            LoadedPass wp = waterPass != null ? waterPass : terrainPass;
            if (wp != null && wp.pipeline != null) {
                runTerrainPass(
                    device, encoder, tm, uboAlign, wp, wp.pipeline, wp.pipeSpec,
                    gbufTransBatch, BloodstreamZipUniforms.STAGE_TERRAIN_TRANSLUCENT,
                    wp.spec.alphaTestFunc() != BszpBundle.ALPHA_OFF ? wp.spec.alphaTestRef() : 0.001f,
                    seqIb, seqIt, maxIndirect, nonZeroFirstInst);
            }
        }
        if (preparedFrame != null && !transGroups.isEmpty()) {
            for (int i = 0; i < transGroups.size(); i++) {
                RedirectGroup grp = transGroups.get(i);
                runRedirectGroup(device, encoder, tm, uboAlign, grp, () -> {
                    preparedFrame.executeTranslucent(redirectPassWrapper);
                    preparedFrame.executeTranslucentAfterTerrain(redirectPassWrapper);
                });
            }
        }
        if (weatherGroup != null && levelRenderer.weatherEffectRenderer() != null
            && lrs.weatherRenderState != null
            && (!lrs.weatherRenderState.rainColumns.isEmpty() || !lrs.weatherRenderState.snowColumns.isEmpty())) {
            runRedirectGroup(device, encoder, tm, uboAlign, weatherGroup,
                () -> levelRenderer.weatherEffectRenderer().render(lrs.weatherRenderState, redirectPassWrapper, null));
        }
        if (borderGroup != null && levelRenderer.worldBorderRenderer() != null
            && lrs.worldBorderRenderState != null && lrs.worldBorderRenderState.alpha > 0.0) {
            double renderDist = uniforms.far();
            runRedirectGroup(device, encoder, tm, uboAlign, borderGroup,
                () -> levelRenderer.worldBorderRenderer().render(
                    lrs.worldBorderRenderState, redirectPassWrapper, camPos, renderDist, null));
        }

        // 8. Copy depthtex0 -> depthtex2 (pre-hand depth) only when a pass actively samples depthtex2.
        if (usesDepth2) {
            targets.copyDepth0To(encoder, 2);
        }

        // 9. composite* (fullscreen, ping-pong colortex flips, per-pass mipmap regen).
        if (!compositePasses.isEmpty()) {
            runFullscreenList(device, encoder, tm, uboAlign, compositePasses);
        }

        // 10. final -> mainColor + convert depthtex0 (1.0 - d) -> mainDepth (reversed-Z).
        if (finalPass != null && finalPass.pipeline != null) {
            runFinalPass(device, encoder, tm, uboAlign, mainColorView);
        } else {
            targets.flushColortexClear(encoder, 0, targets.readIdx[0]);
            GpuTextureView src = targets.colortexSampleView(0, targets.readIdx[0]);
            targets.blitColor(device, encoder, src, mainColorView);
        }
        targets.writeInvertedDepth(device, encoder, mainDepthView);

        // Clear per-frame references and advance temporal history.
        for (int i = 0; i < allPasses.size(); i++) {
            LoadedPass lp = allPasses.get(i);
            lp.frameUboSlice = null;
            lp.frameDrawSlice = null;
        }
        shadowSolidBatch.clearUploaded();
        shadowCutoutBatch.clearUploaded();
        shadowTransBatch.clearUploaded();
        gbufSolidBatch.clearUploaded();
        gbufCutoutBatch.clearUploaded();
        gbufTransBatch.clearUploaded();
        frameAtlasView = null;
        frameAtlasSampler = null;
        frameBlockIdLutView = null;
        frameLightmapView = null;
        uniforms.endFrame();
    }

    private void runShadowStage(
        CommandEncoder encoder, TransientMemory tm, long uboAlign,
        GpuBuffer seqIb, IndexType seqIt, int maxIndirect, boolean nonZeroFirstInst
    ) {
        LoadedPass solidLp = shadowSolidPass != null ? shadowSolidPass : shadowPass;
        LoadedPass cutoutLp = shadowCutoutPass != null ? shadowCutoutPass : shadowPass;
        LoadedPass waterLp = shadowWaterPass != null ? shadowWaterPass : shadowPass;

        boolean hasSolid = !shadowSolidBatch.isEmpty() && solidLp != null && solidLp.pipeline != null;
        CompiledRenderPipeline cutPipe = null;
        BuiltPipelineSpec cutSpec = null;
        if (!shadowCutoutBatch.isEmpty() && cutoutLp != null) {
            cutPipe = cutoutLp.cutoutPipeline != null ? cutoutLp.cutoutPipeline : cutoutLp.pipeline;
            cutSpec = cutoutLp.cutoutPipeline != null ? cutoutLp.cutoutSpec : cutoutLp.pipeSpec;
        }
        boolean hasCutout = cutPipe != null;

        // Merge SOLID + CUTOUT into one 2048x2048 render pass when layout/attachments match and
        // neither pass samples a shadowcolor written by the other (avoids a TBDR tile store+load).
        boolean canMerge = hasSolid && hasCutout
            && solidLp.layout == cutoutLp.layout
            && Arrays.equals(solidLp.drawBuffers, cutoutLp.drawBuffers)
            && (cutoutLp.sampledShadowcolorMask & solidLp.drawBufferMask) == 0
            && (solidLp.sampledShadowcolorMask & cutoutLp.drawBufferMask) == 0;

        if (canMerge) {
            SavedPassBlocks sbSolid = savedBlocks[0];
            SavedPassBlocks sbCut = savedBlocks[1];
            try {
                drawCtx.setMatrices(uniforms.shadowModelView, uniforms.shadowProjection);
                drawCtx.resetDrawParams(BloodstreamZipUniforms.STAGE_TERRAIN_SOLID, BszpBundle.KIND_SHADOW, 0.0f);
                uploadPassBlocks(tm, uboAlign, solidLp, solidLp.pipeSpec, drawCtx);
                sbSolid.capture(solidLp);

                drawCtx.setMatrices(uniforms.shadowModelView, uniforms.shadowProjection);
                drawCtx.resetDrawParams(BloodstreamZipUniforms.STAGE_TERRAIN_CUTOUT, BszpBundle.KIND_SHADOW, CUTOUT_ALPHA_REF);
                uploadPassBlocks(tm, uboAlign, cutoutLp, cutSpec, drawCtx);
                sbCut.capture(cutoutLp);

                resetAttachmentState();
                curAttachedShadow0 = true;
                for (int db : solidLp.drawBuffers) {
                    int si = Math.max(0, Math.min(1, db));
                    curAttachedScMask |= 1 << si;
                    curAttachedScSide[si] = targets.scReadIdx[si];
                }
                flushSampledClears(
                    encoder,
                    solidLp.sampledColortexMask | cutoutLp.sampledColortexMask,
                    solidLp.sampledShadowcolorMask | cutoutLp.sampledShadowcolorMask,
                    solidLp.sampledDepthMask | cutoutLp.sampledDepthMask,
                    solidLp.sampledShadowMask | cutoutLp.sampledShadowMask,
                    solidLp == cutoutLp ? solidLp : null);

                RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "bsz:shadow_opaque", solidLp.layout);
                for (int db : solidLp.drawBuffers) {
                    int si = Math.max(0, Math.min(1, db));
                    targets.attachShadowcolor(b, si, curAttachedScSide[si], false);
                }
                targets.attachShadow0(b);

                try (RenderPass pass = encoder.createRenderPass(b.build())) {
                    BuiltPipelineSpec ss = solidLp.pipeSpec;
                    pass.setPipeline(solidLp.pipeline);
                    bindPassResources(pass, solidLp, ss, sbSolid.ubo, sbSolid.draw, sbSolid.pc, sbSolid.pcValid,
                        frameAtlasView, frameAtlasSampler);
                    lastShadowDraws += shadowSolidBatch.draw(
                        pass, ss.hasTerrainVbuf() ? U_NAME_TVB : null, seqIb, seqIt, maxIndirect, nonZeroFirstInst);

                    pass.setPipeline(cutPipe);
                    bindPassResources(pass, cutoutLp, cutSpec, sbCut.ubo, sbCut.draw, sbCut.pc, sbCut.pcValid,
                        frameAtlasView, frameAtlasSampler);
                    lastShadowDraws += shadowCutoutBatch.draw(
                        pass, cutSpec.hasTerrainVbuf() ? U_NAME_TVB : null, seqIb, seqIt, maxIndirect, nonZeroFirstInst);
                }
            } finally {
                sbSolid.clear();
                sbCut.clear();
            }
        } else {
            if (hasSolid) {
                runSingleShadowDraw(
                    encoder, tm, uboAlign, solidLp, solidLp.pipeline, solidLp.pipeSpec,
                    shadowSolidBatch, BloodstreamZipUniforms.STAGE_TERRAIN_SOLID, 0.0f,
                    seqIb, seqIt, maxIndirect, nonZeroFirstInst);
            }
            if (hasCutout) {
                runSingleShadowDraw(
                    encoder, tm, uboAlign, cutoutLp, cutPipe, cutSpec,
                    shadowCutoutBatch, BloodstreamZipUniforms.STAGE_TERRAIN_CUTOUT, CUTOUT_ALPHA_REF,
                    seqIb, seqIt, maxIndirect, nonZeroFirstInst);
            }
        }

        // Snapshot opaque-only shadow depth into shadowtex1 before translucent shadow casters.
        if (usesShadow1) {
            targets.copyShadow0To1(encoder);
        }

        if (!shadowTransBatch.isEmpty() && waterLp != null && waterLp.pipeline != null) {
            runSingleShadowDraw(
                encoder, tm, uboAlign, waterLp, waterLp.pipeline, waterLp.pipeSpec,
                shadowTransBatch, BloodstreamZipUniforms.STAGE_TERRAIN_TRANSLUCENT, 0.001f,
                seqIb, seqIt, maxIndirect, nonZeroFirstInst);
        }
    }

    private void runSingleShadowDraw(
        CommandEncoder encoder, TransientMemory tm, long uboAlign,
        LoadedPass lp, CompiledRenderPipeline pipe, BuiltPipelineSpec ps,
        TerrainBatch batch, int stage, float alphaRef,
        GpuBuffer seqIb, IndexType seqIt, int maxIndirect, boolean nonZeroFirstInst
    ) {
        drawCtx.setMatrices(uniforms.shadowModelView, uniforms.shadowProjection);
        drawCtx.resetDrawParams(stage, BszpBundle.KIND_SHADOW, alphaRef);
        uploadPassBlocks(tm, uboAlign, lp, ps, drawCtx);

        resetAttachmentState();
        curAttachedShadow0 = true;
        for (int db : lp.drawBuffers) {
            int si = Math.max(0, Math.min(1, db));
            curAttachedScMask |= 1 << si;
            curAttachedScSide[si] = targets.scReadIdx[si];
        }
        flushSampledClears(encoder, lp);

        RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "bsz:" + lp.spec.name(), lp.layout);
        for (int db : lp.drawBuffers) {
            int si = Math.max(0, Math.min(1, db));
            targets.attachShadowcolor(b, si, curAttachedScSide[si], false);
        }
        targets.attachShadow0(b);

        try (RenderPass pass = encoder.createRenderPass(b.build())) {
            pass.setPipeline(pipe);
            bindPassResources(pass, lp, ps, frameAtlasView, frameAtlasSampler);
            lastShadowDraws += batch.draw(pass, ps.hasTerrainVbuf() ? U_NAME_TVB : null, seqIb, seqIt, maxIndirect, nonZeroFirstInst);
        }
    }

    private void runShadowCompList(CommandEncoder encoder, TransientMemory tm, long uboAlign, List<LoadedPass> list) {
        for (int i = 0; i < list.size(); i++) {
            LoadedPass lp = list.get(i);
            if (lp.pipeline == null || hasDuplicateDrawBuffers(lp.drawBuffers)) continue;
            drawCtx.setMatrices(uniforms.identityMat, uniforms.fullscreenOrtho);
            drawCtx.resetDrawParams(BloodstreamZipUniforms.STAGE_NONE, BszpBundle.KIND_SHADOW_COMP, 0.0f);
            uploadPassBlocks(tm, uboAlign, lp, lp.pipeSpec, drawCtx);

            resetAttachmentState();
            boolean blended = lp.isBlended(null);
            int flipMask = lp.spec.flipMask();
            for (int db : lp.drawBuffers) {
                int si = Math.max(0, Math.min(1, db));
                boolean flip = (flipMask & (1 << si)) != 0 || (lp.sampledShadowcolorMask & (1 << si)) != 0;
                curAttachedScMask |= 1 << si;
                curAttachedScSide[si] = flip ? (targets.scReadIdx[si] ^ 1) : targets.scReadIdx[si];
            }
            flushSampledClears(encoder, lp);
            RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "bsz:" + lp.spec.name(), lp.layout);
            for (int db : lp.drawBuffers) {
                int si = Math.max(0, Math.min(1, db));
                targets.attachShadowcolor(b, si, curAttachedScSide[si], !blended);
            }
            try (RenderPass pass = encoder.createRenderPass(b.build())) {
                pass.setPipeline(lp.pipeline);
                bindPassResources(pass, lp, lp.pipeSpec, frameAtlasView, frameAtlasSampler);
                pass.draw(3, 1, 0, 0);
            }
            for (int si = 0; si < 2; si++) {
                if ((flipMask & (1 << si)) != 0 && (lp.drawBufferMask & (1 << si)) != 0) {
                    targets.scReadIdx[si] ^= 1;
                }
            }
        }
    }

    private void runFullscreenList(
        GpuDevice device, CommandEncoder encoder, TransientMemory tm, long uboAlign, List<LoadedPass> list
    ) {
        for (int i = 0; i < list.size(); i++) {
            LoadedPass lp = list.get(i);
            if (lp.pipeline == null || lp.drawBuffers.length == 0) continue;
            if (!checkSameColortexDims(lp.spec.name(), lp.drawBuffers)) continue;

            // Regenerate mipmaps only for dirty colortex chains requested by this pass.
            targets.ensureMipmaps(device, encoder, lp.mipNeededMask, null);

            drawCtx.setMatrices(uniforms.identityMat, uniforms.fullscreenOrtho);
            drawCtx.resetDrawParams(BloodstreamZipUniforms.STAGE_NONE, lp.spec.kind(), 0.0f);
            uploadPassBlocks(tm, uboAlign, lp, lp.pipeSpec, drawCtx);

            resetAttachmentState();
            int flipMask = lp.spec.flipMask();
            boolean blended = lp.isBlended(null);
            for (int db : lp.drawBuffers) {
                int c = Math.max(0, db);
                boolean useAlt = (flipMask & (1 << c)) != 0 || (lp.sampledColortexMask & (1 << c)) != 0;
                curAttachedCtMask |= 1 << c;
                curAttachedCtSide[c] = useAlt ? (targets.readIdx[c] ^ 1) : targets.readIdx[c];
            }
            flushSampledClears(encoder, lp);
            RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "bsz:" + lp.spec.name(), lp.layout);
            for (int db : lp.drawBuffers) {
                int c = Math.max(0, db);
                targets.attachColortex(b, c, curAttachedCtSide[c], !blended);
            }

            try (RenderPass pass = encoder.createRenderPass(b.build())) {
                pass.setPipeline(lp.pipeline);
                bindPassResources(pass, lp, lp.pipeSpec, frameAtlasView, frameAtlasSampler);
                pass.draw(3, 1, 0, 0);
            }

            for (int db : lp.drawBuffers) {
                if (db < 0) continue;
                targets.markColortexWritten(db, curAttachedCtSide[db]);
                if ((flipMask & (1 << db)) != 0) {
                    targets.readIdx[db] = curAttachedCtSide[db];
                }
            }
        }
    }

    private void runFinalPass(
        GpuDevice device, CommandEncoder encoder, TransientMemory tm, long uboAlign, GpuTextureView mainColorView
    ) {
        targets.ensureMipmaps(device, encoder, finalPass.mipNeededMask, null);
        drawCtx.setMatrices(uniforms.identityMat, uniforms.fullscreenOrtho);
        drawCtx.resetDrawParams(BloodstreamZipUniforms.STAGE_NONE, BszpBundle.KIND_FINAL, 0.0f);
        uploadPassBlocks(tm, uboAlign, finalPass, finalPass.pipeSpec, drawCtx);

        resetAttachmentState();
        flushSampledClears(encoder, finalPass);
        RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> "bsz:final", finalPass.layout);
        b.withAttachmentDontLoad(mainColorView);
        try (RenderPass pass = encoder.createRenderPass(b.build())) {
            pass.setPipeline(finalPass.pipeline);
            bindPassResources(pass, finalPass, finalPass.pipeSpec, frameAtlasView, frameAtlasSampler);
            pass.draw(3, 1, 0, 0);
        }
    }

    /**
     * Executes {@code gbuffers_skybasic}, {@code gbuffers_skytextured} (sun + moon), and opaque
     * terrain ({@code SOLID} + {@code CUTOUT}) in exact OptiFine/Iris order, coalescing contiguous
     * draws that share the same {@link RenderPassLayout} and {@code drawBuffers} with no
     * read-after-write {@code colortex} hazard into a single {@link RenderPass}.
     */
    private void runOpaqueSkyAndTerrain(
        Minecraft mc, GpuDevice device, CommandEncoder encoder, TransientMemory tm, long uboAlign,
        GpuBuffer seqIb, IndexType seqIt, int maxIndirect, boolean nonZeroFirstInst
    ) {
        int count = 0;
        try {
            if (skyBasicPass != null && skyBasicPass.pipeline != null
                && checkSameColortexDims(skyBasicPass.spec.name(), skyBasicPass.drawBuffers)) {
                LoadedPass lp = skyBasicPass;
                drawCtx.setMatrices(uniforms.identityMat, uniforms.fullscreenOrtho);
                drawCtx.resetDrawParams(BloodstreamZipUniforms.STAGE_SKY, BszpBundle.KIND_GBUFFER, lp.spec.alphaTestRef());
                uploadPassBlocks(tm, uboAlign, lp, lp.pipeSpec, drawCtx);
                int col = packRgba8(uniforms.skyR, uniforms.skyG, uniforms.skyB, 1.0f);
                GpuBufferSlice vb = uploadPosColorTexLm(tm, SKY_BASIC_VERTS, 3, col);
                count = pushOpaqueItem(count, OPAQUE_KIND_SKY_BASIC, lp, lp.pipeline, lp.pipeSpec, vb, targets.whiteView);
            }

            if (skyTexturedPass != null && skyTexturedPass.pipeline != null && uniforms.dimension == 0) {
                count = enqueueSkyTextured(mc, tm, uboAlign, count);
            }

            if (!gbufSolidBatch.isEmpty() && terrainPass != null && terrainPass.pipeline != null
                && checkSameColortexDims(terrainPass.spec.name(), terrainPass.drawBuffers)) {
                drawCtx.setMatrices(uniforms.gbufferModelView, uniforms.gbufferProjection);
                drawCtx.resetDrawParams(BloodstreamZipUniforms.STAGE_TERRAIN_SOLID, BszpBundle.KIND_GBUFFER, 0.0f);
                uploadPassBlocks(tm, uboAlign, terrainPass, terrainPass.pipeSpec, drawCtx);
                count = pushOpaqueItem(count, OPAQUE_KIND_TERRAIN_SOLID, terrainPass,
                    terrainPass.pipeline, terrainPass.pipeSpec, null, frameAtlasView);
            }

            if (!gbufCutoutBatch.isEmpty()) {
                LoadedPass clp = terrainCutoutPass != null ? terrainCutoutPass : terrainPass;
                if (clp != null && checkSameColortexDims(clp.spec.name(), clp.drawBuffers)) {
                    CompiledRenderPipeline cp = clp.cutoutPipeline != null ? clp.cutoutPipeline : clp.pipeline;
                    BuiltPipelineSpec cs = clp.cutoutPipeline != null ? clp.cutoutSpec : clp.pipeSpec;
                    if (cp != null) {
                        drawCtx.setMatrices(uniforms.gbufferModelView, uniforms.gbufferProjection);
                        drawCtx.resetDrawParams(BloodstreamZipUniforms.STAGE_TERRAIN_CUTOUT, BszpBundle.KIND_GBUFFER, CUTOUT_ALPHA_REF);
                        uploadPassBlocks(tm, uboAlign, clp, cs, drawCtx);
                        count = pushOpaqueItem(count, OPAQUE_KIND_TERRAIN_CUTOUT, clp, cp, cs, null, frameAtlasView);
                    }
                }
            }

            int start = 0;
            while (start < count) {
                LoadedPass head = opaqueLp[start];
                int end = start + 1;
                int sampledCt = head.sampledColortexMask;
                int mipMask = head.mipNeededMask;
                int sampledSc = head.sampledShadowcolorMask;
                int sampledDepth = head.sampledDepthMask;
                int sampledShadow = head.sampledShadowMask;
                boolean samePass = true;
                while (end < count) {
                    LoadedPass next = opaqueLp[end];
                    if (next.layout != head.layout
                        || !Arrays.equals(next.drawBuffers, head.drawBuffers)
                        || (next.sampledColortexMask & head.drawBufferMask) != 0) {
                        break;
                    }
                    sampledCt |= next.sampledColortexMask;
                    mipMask |= next.mipNeededMask;
                    sampledSc |= next.sampledShadowcolorMask;
                    sampledDepth |= next.sampledDepthMask;
                    sampledShadow |= next.sampledShadowMask;
                    if (next != head) samePass = false;
                    end++;
                }

                prepareGbufferAttachments(device, encoder, head.drawBuffers, sampledCt, mipMask);
                flushSampledClears(encoder, sampledCt, sampledSc, sampledDepth, sampledShadow, samePass ? head : null);

                String label = (end - start == 1) ? ("bsz:" + head.spec.name()) : "bsz:opaque_merged";
                RenderPassDescriptor.Builder b = buildGbufferDescriptor(label, head.layout, head.drawBuffers);
                try (RenderPass pass = encoder.createRenderPass(b.build())) {
                    for (int j = start; j < end; j++) {
                        int kind = opaqueKind[j];
                        LoadedPass lp = opaqueLp[j];
                        BuiltPipelineSpec ps = opaqueSpec[j];
                        SavedPassBlocks sb = savedBlocks[j];
                        pass.setPipeline(opaquePipe[j]);
                        if (kind == OPAQUE_KIND_SKY_BASIC || kind == OPAQUE_KIND_CELESTIAL) {
                            bindPassResources(pass, lp, ps, sb.ubo, sb.draw, sb.pc, sb.pcValid,
                                opaqueTex[j], targets.nearestClamp);
                            pass.setVertexBuffer(0, opaqueVb[j]);
                            if (ps.fallbackVbSlot() >= 0 && fallbackVb != null) {
                                pass.setVertexBuffer(ps.fallbackVbSlot(), fallbackVb.slice());
                            }
                            pass.draw(kind == OPAQUE_KIND_SKY_BASIC ? 3 : 6, 1, 0, 0);
                        } else {
                            bindPassResources(pass, lp, ps, sb.ubo, sb.draw, sb.pc, sb.pcValid,
                                frameAtlasView, frameAtlasSampler);
                            TerrainBatch batch = kind == OPAQUE_KIND_TERRAIN_SOLID ? gbufSolidBatch : gbufCutoutBatch;
                            batch.draw(pass, ps.hasTerrainVbuf() ? U_NAME_TVB : null,
                                seqIb, seqIt, maxIndirect, nonZeroFirstInst);
                        }
                    }
                }
                markGbufferWritten(head.drawBuffers);
                start = end;
            }
        } finally {
            for (int i = 0; i < count; i++) {
                opaqueLp[i] = null;
                opaquePipe[i] = null;
                opaqueSpec[i] = null;
                opaqueVb[i] = null;
                opaqueTex[i] = null;
                savedBlocks[i].clear();
            }
        }
    }

    private int pushOpaqueItem(
        int idx, int kind, LoadedPass lp, CompiledRenderPipeline pipe, BuiltPipelineSpec spec,
        GpuBufferSlice vb, GpuTextureView tex
    ) {
        opaqueKind[idx] = kind;
        opaqueLp[idx] = lp;
        opaquePipe[idx] = pipe;
        opaqueSpec[idx] = spec;
        opaqueVb[idx] = vb;
        opaqueTex[idx] = tex;
        savedBlocks[idx].capture(lp);
        return idx + 1;
    }

    private int enqueueSkyTextured(Minecraft mc, TransientMemory tm, long uboAlign, int count) {
        BszpBundle.Header hdr = bundle.header();
        boolean drawSun = !hdr.hasFlag(BszpBundle.FLAG_SUN_OFF);
        boolean drawMoon = !hdr.hasFlag(BszpBundle.FLAG_MOON_OFF);
        if (!drawSun && !drawMoon) return count;
        float alpha = Math.max(0.0f, 1.0f - uniforms.rainStrength());
        if (alpha <= 0.001f || mc.getAtlasManager() == null) return count;

        final TextureAtlas celestials;
        try {
            celestials = mc.getAtlasManager().getAtlasOrThrow(AtlasIds.CELESTIALS);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            warnOnce("celestials_atlas", "celestials atlas unavailable: " + ex.getMessage());
            return count;
        }
        TextureHandle atlasTex = celestials != null ? celestials.getTexture() : null;
        GpuTextureView celView = atlasTex != null ? atlasTex.textureView() : null;
        if (celView == null || celView.isClosed()) return count;
        TextureAtlasSprite sunSp = drawSun ? celestials.getSprite(SUN_SPRITE) : null;
        int phase = Math.floorMod(uniforms.moonPhase(), MOON_SPRITES.length);
        TextureAtlasSprite moonSp = (drawMoon && MOON_SPRITES[phase] != null)
            ? celestials.getSprite(MOON_SPRITES[phase]) : null;
        if (sunSp == null && moonSp == null) return count;

        LoadedPass lp = skyTexturedPass;
        if (!checkSameColortexDims(lp.spec.name(), lp.drawBuffers)) return count;
        int col = packRgba8(1.0f, 1.0f, 1.0f, alpha);
        if (sunSp != null) {
            GpuBufferSlice vb = buildCelestialQuadVb(tm, uniforms.sunWorldX, uniforms.sunWorldY, uniforms.sunWorldZ,
                30.0f, sunSp.getU0(), sunSp.getV0(), sunSp.getU1(), sunSp.getV1(), col);
            if (vb != null) {
                drawCtx.setMatrices(uniforms.gbufferModelView, uniforms.gbufferProjection);
                drawCtx.resetDrawParams(BloodstreamZipUniforms.STAGE_SUN, BszpBundle.KIND_GBUFFER, lp.spec.alphaTestRef());
                uploadPassBlocks(tm, uboAlign, lp, lp.pipeSpec, drawCtx);
                count = pushOpaqueItem(count, OPAQUE_KIND_CELESTIAL, lp, lp.pipeline, lp.pipeSpec, vb, celView);
            }
        }
        if (moonSp != null) {
            GpuBufferSlice vb = buildCelestialQuadVb(tm, uniforms.moonWorldX, uniforms.moonWorldY, uniforms.moonWorldZ,
                20.0f, moonSp.getU0(), moonSp.getV0(), moonSp.getU1(), moonSp.getV1(), col);
            if (vb != null) {
                drawCtx.setMatrices(uniforms.gbufferModelView, uniforms.gbufferProjection);
                drawCtx.resetDrawParams(BloodstreamZipUniforms.STAGE_MOON, BszpBundle.KIND_GBUFFER, lp.spec.alphaTestRef());
                uploadPassBlocks(tm, uboAlign, lp, lp.pipeSpec, drawCtx);
                count = pushOpaqueItem(count, OPAQUE_KIND_CELESTIAL, lp, lp.pipeline, lp.pipeSpec, vb, celView);
            }
        }
        return count;
    }

    private GpuBufferSlice buildCelestialQuadVb(
        TransientMemory tm, float dx, float dy, float dz, float halfSize,
        float u0, float v0, float u1, float v1, int rgba
    ) {
        // Build orthonormal tangent basis facing the origin from dir * 100.
        float ux = 0.0f, uy = Math.abs(dy) > 0.99f ? 0.0f : 1.0f, uz = Math.abs(dy) > 0.99f ? 1.0f : 0.0f;
        float rx = uy * dz - uz * dy, ry = uz * dx - ux * dz, rz = ux * dy - uy * dx;
        float rl = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
        if (rl < 1.0e-5f) return null;
        rx /= rl; ry /= rl; rz /= rl;
        float tx = dy * rz - dz * ry, ty = dz * rx - dx * rz, tz = dx * ry - dy * rx;
        float cx = dx * 100.0f, cy = dy * 100.0f, cz = dz * 100.0f;

        float x0 = cx - rx * halfSize - tx * halfSize, y0 = cy - ry * halfSize - ty * halfSize, z0 = cz - rz * halfSize - tz * halfSize;
        float x1 = cx + rx * halfSize - tx * halfSize, y1 = cy + ry * halfSize - ty * halfSize, z1 = cz + rz * halfSize - tz * halfSize;
        float x2 = cx + rx * halfSize + tx * halfSize, y2 = cy + ry * halfSize + ty * halfSize, z2 = cz + rz * halfSize + tz * halfSize;
        float x3 = cx - rx * halfSize + tx * halfSize, y3 = cy - ry * halfSize + ty * halfSize, z3 = cz - rz * halfSize + tz * halfSize;

        float[] v = celestialVertScratch;
        v[0] = x0;  v[1] = y0;  v[2] = z0;  v[3] = u0;  v[4] = v0;
        v[5] = x1;  v[6] = y1;  v[7] = z1;  v[8] = u1;  v[9] = v0;
        v[10] = x2; v[11] = y2; v[12] = z2; v[13] = u1; v[14] = v1;
        v[15] = x0; v[16] = y0; v[17] = z0; v[18] = u0; v[19] = v0;
        v[20] = x2; v[21] = y2; v[22] = z2; v[23] = u1; v[24] = v1;
        v[25] = x3; v[26] = y3; v[27] = z3; v[28] = u0; v[29] = v1;
        return uploadPosColorTexLm(tm, v, 6, rgba);
    }

    private void runTerrainPass(
        GpuDevice device, CommandEncoder encoder, TransientMemory tm, long uboAlign,
        LoadedPass lp, CompiledRenderPipeline pipe, BuiltPipelineSpec ps,
        TerrainBatch batch, int stage, float alphaRef,
        GpuBuffer seqIb, IndexType seqIt, int maxIndirect, boolean nonZeroFirstInst
    ) {
        if (!checkSameColortexDims(lp.spec.name(), lp.drawBuffers)) return;
        prepareGbufferAttachments(device, encoder, lp.drawBuffers, lp.sampledColortexMask, lp.mipNeededMask);
        flushSampledClears(encoder, lp);

        drawCtx.setMatrices(uniforms.gbufferModelView, uniforms.gbufferProjection);
        drawCtx.resetDrawParams(stage, BszpBundle.KIND_GBUFFER, alphaRef);
        uploadPassBlocks(tm, uboAlign, lp, ps, drawCtx);

        RenderPassDescriptor.Builder b = buildGbufferDescriptor("bsz:" + lp.spec.name(), lp.layout, lp.drawBuffers);
        try (RenderPass pass = encoder.createRenderPass(b.build())) {
            pass.setPipeline(pipe);
            bindPassResources(pass, lp, ps, frameAtlasView, frameAtlasSampler);
            batch.draw(pass, ps.hasTerrainVbuf() ? U_NAME_TVB : null, seqIb, seqIt, maxIndirect, nonZeroFirstInst);
        }
        markGbufferWritten(lp.drawBuffers);
    }

    private void runRedirectGroup(
        GpuDevice device, CommandEncoder encoder, TransientMemory tm, long uboAlign,
        RedirectGroup grp, Runnable body
    ) {
        if (!checkSameColortexDims("redir:" + grp.role, grp.drawBuffers)) return;
        prepareGbufferAttachments(device, encoder, grp.drawBuffers, grp.sampledColortexMask, grp.mipNeededMask);
        flushSampledClears(encoder, grp.sampledColortexMask, grp.sampledShadowcolorMask,
            grp.sampledDepthMask, grp.sampledShadowMask,
            grp.members.size() == 1 ? grp.members.get(0) : null);

        // Upload UBOs and draw blocks for every member pass before opening the RenderPass.
        for (int i = 0; i < grp.members.size(); i++) {
            LoadedPass lp = grp.members.get(i);
            int stage = defaultStageForPass(lp.spec.name(), grp.role);
            float alphaRef = lp.spec.alphaTestFunc() != BszpBundle.ALPHA_OFF ? lp.spec.alphaTestRef() : CUTOUT_ALPHA_REF;
            altDrawCtx.setMatrices(vanillaMvScratch, uniforms.gbufferProjection);
            altDrawCtx.resetDrawParams(stage, BszpBundle.KIND_GBUFFER, alphaRef);
            uploadPassBlocks(tm, uboAlign, lp, null, altDrawCtx);
        }

        RenderPassDescriptor.Builder b = buildGbufferDescriptor("bsz:redir_" + grp.role, grp.layout, grp.drawBuffers);
        activeRedirectGroup = grp;
        activeRedirectSubpass = grp.subpass;
        try (RenderPass pass = encoder.createRenderPass(b.build())) {
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform(U_NAME_VANILLA_ALBEDO, targets.whiteView, targets.nearestClamp);
            redirectPassWrapper.attach(pass);
            try {
                body.run();
            } finally {
                redirectPassWrapper.detach();
            }
        } finally {
            activeRedirectSubpass = null;
            activeRedirectGroup = null;
        }
        if (redirectPassWrapper.drawCount > 0) {
            markGbufferWritten(grp.drawBuffers);
        }
    }

    private void prepareGbufferAttachments(
        GpuDevice device, CommandEncoder encoder, int[] drawBuffers, int sampledMask, int mipMask
    ) {
        resetAttachmentState();
        curAttachedDepth0 = true;
        for (int db : drawBuffers) {
            int c = Math.max(0, db);
            int wSide = targets.readIdx[c];
            curAttachedCtMask |= 1 << c;
            curAttachedCtSide[c] = wSide;
            if ((sampledMask & (1 << c)) != 0) {
                // Copy active buffer to opposite side so read-while-write reads a distinct GpuTexture.
                int rSide = wSide ^ 1;
                targets.copyColortexMip0(encoder, c, wSide, rSide);
                curSampleCtSide[c] = rSide;
            }
        }
        targets.ensureMipmaps(device, encoder, mipMask, curSampleCtSide);
    }

    private void flushSampledClears(CommandEncoder encoder, LoadedPass lp) {
        flushSampledClears(encoder, lp.sampledColortexMask, lp.sampledShadowcolorMask,
            lp.sampledDepthMask, lp.sampledShadowMask, lp);
    }

    private void flushSampledClears(
        CommandEncoder encoder, int sampledCt, int sampledSc, int sampledDepth, int sampledShadow,
        LoadedPass singlePassOrNull
    ) {
        targets.flushSampledClears(
            encoder, sampledCt, curSampleCtSide, curAttachedCtMask, curAttachedCtSide,
            sampledSc, curAttachedScMask, curAttachedScSide,
            sampledDepth, curAttachedDepth0, sampledShadow, curAttachedShadow0,
            singlePassOrNull != null ? singlePassOrNull.spec.name() : null,
            singlePassOrNull != null ? singlePassOrNull.spec.kind() : 0);
    }

    private RenderPassDescriptor.Builder buildGbufferDescriptor(String label, RenderPassLayout layout, int[] drawBuffers) {
        RenderPassDescriptor.Builder b = RenderPassDescriptor.builder(() -> label, layout);
        for (int db : drawBuffers) {
            int c = Math.max(0, db);
            targets.attachColortex(b, c, curAttachedCtSide[c], false);
        }
        targets.attachDepth0(b);
        return b;
    }

    private void markGbufferWritten(int[] drawBuffers) {
        for (int db : drawBuffers) {
            if (db >= 0) {
                targets.markColortexWritten(db, curAttachedCtSide[db]);
            }
        }
    }

    private void resetAttachmentState() {
        curAttachedCtMask = 0;
        curAttachedScMask = 0;
        curAttachedDepth0 = false;
        curAttachedShadow0 = false;
        System.arraycopy(targets.readIdx, 0, curSampleCtSide, 0, BloodstreamZipTargets.COLORTEX_COUNT);
    }

    private void uploadPassBlocks(
        TransientMemory tm, long uboAlign, LoadedPass lp, BuiltPipelineSpec psOrNull,
        BloodstreamZipUniforms.DrawContext dc
    ) {
        boolean needUbo = lp.uboBlock != null && lp.uboBlock.byteSize() > 0
            && (psOrNull == null || psOrNull.hasUbo());
        if (needUbo) {
            try (GpuBufferSlice.MappedView mv = tm.allocateGpuMapped(lp.uboBlock.byteSize(), uboAlign, GpuBuffer.USAGE_UNIFORM)) {
                ByteBuffer bb = mv.data().order(ByteOrder.LITTLE_ENDIAN);
                uniforms.writeBlock(bb, 0, lp.uboBlock, dc);
                lp.frameUboSlice = mv.slice();
            }
        } else {
            lp.frameUboSlice = null;
        }

        lp.frameDrawSlice = null;
        lp.pcValidBytes = 0;
        if (lp.drawBlock != null && lp.drawBlock.byteSize() > 0) {
            if (lp.spec.drawMode() == BszpBundle.DRAW_UBO && (psOrNull == null || psOrNull.hasDrawUbo())) {
                try (GpuBufferSlice.MappedView mv = tm.allocateGpuMapped(lp.drawBlock.byteSize(), uboAlign, GpuBuffer.USAGE_UNIFORM)) {
                    ByteBuffer bb = mv.data().order(ByteOrder.LITTLE_ENDIAN);
                    uniforms.writeBlock(bb, 0, lp.drawBlock, dc);
                    lp.frameDrawSlice = mv.slice();
                }
            } else if (lp.spec.drawMode() == BszpBundle.DRAW_PUSH_CONSTANT
                && (psOrNull == null || psOrNull.pushConstantsSize() > 0)) {
                lp.pcScratch.clear();
                for (int i = 0; i < BszpBundle.MAX_PUSH_CONSTANT_BYTES; i += 8) {
                    lp.pcScratch.putLong(i, 0L);
                }
                uniforms.writeBlock(lp.pcScratch, 0, lp.drawBlock, dc);
                lp.pcValidBytes = lp.drawBlock.byteSize();
            }
        }
    }

    private void bindPassResources(
        RenderPass pass, LoadedPass lp, BuiltPipelineSpec ps,
        GpuTextureView albedoView, GpuSampler albedoSampler
    ) {
        bindPassResources(pass, lp, ps, lp.frameUboSlice, lp.frameDrawSlice,
            lp.pcScratch, lp.pcValidBytes, albedoView, albedoSampler);
    }

    private void bindPassResources(
        RenderPass pass, LoadedPass lp, BuiltPipelineSpec ps,
        GpuBufferSlice uboSlice, GpuBufferSlice drawSlice,
        ByteBuffer pcBuf, int pcValidBytes,
        GpuTextureView albedoView, GpuSampler albedoSampler
    ) {
        if (ps.hasUbo() && uboSlice != null) {
            pass.setUniform(U_NAME_UBO, uboSlice);
        }
        if (ps.hasDrawUbo() && drawSlice != null) {
            pass.setUniform(U_NAME_DRAW, drawSlice);
        }
        if (ps.hasBlockIdLut()) {
            pass.setUniform(U_NAME_BLUT, frameBlockIdLutView, targets.nearestClamp);
        }
        List<BoundSampler> samplers = ps.activeSamplers();
        for (int i = 0, n = samplers.size(); i < n; i++) {
            BoundSampler s = samplers.get(i);
            if (U_NAME_VANILLA_ALBEDO.equals(s.uniformName())) {
                continue; // bound by vanilla PreparedFrame (with white fallback pre-bound on pass)
            }
            bindOneSampler(pass, lp, s, albedoView, albedoSampler);
        }
        int pcSize = ps.pushConstantsSize();
        if (pcSize > 0) {
            pcUploadScratch.clear();
            int copy = Math.min(pcSize, pcValidBytes);
            for (int i = 0; i < copy; i++) {
                pcUploadScratch.put(i, pcBuf.get(i));
            }
            for (int i = copy; i < pcSize; i++) {
                pcUploadScratch.put(i, (byte) 0);
            }
            pcUploadScratch.position(0).limit(pcSize);
            pass.pushConstants(pcUploadScratch);
        }
    }

    private void bindOneSampler(
        RenderPass pass, LoadedPass lp, BoundSampler s,
        GpuTextureView albedoView, GpuSampler albedoSampler
    ) {
        String name = s.glslName();
        // 1. Pack-supplied custom PNG override (exact pass -> stage group -> global).
        BloodstreamZipTargets.CustomTexBinding ct = targets.resolveCustomTexture(lp.spec.name(), lp.spec.kind(), name);
        if (ct != null && s.kind() == BszpBundle.SAMPLER_2D) {
            pass.setUniform(s.uniformName(), ct.view(), ct.sampler());
            return;
        }
        // 2. Primary albedo, lightmap, PBR, noise.
        if (isPrimaryAlbedoSampler(name)) {
            pass.setUniform(s.uniformName(), albedoView != null ? albedoView : targets.whiteView,
                albedoSampler != null ? albedoSampler : targets.nearestClamp);
            return;
        }
        switch (name) {
            case "lightmap" -> {
                pass.setUniform(s.uniformName(), frameLightmapView, targets.linearClamp);
                return;
            }
            case "normals" -> {
                pass.setUniform(s.uniformName(), targets.flatNormalView, targets.nearestClamp);
                return;
            }
            case "specular" -> {
                pass.setUniform(s.uniformName(), targets.blackView, targets.nearestClamp);
                return;
            }
            case "noisetex" -> {
                pass.setUniform(s.uniformName(), targets.noiseView(), targets.noiseSampler());
                return;
            }
            case "depthtex0" -> {
                GpuTextureView dv = curAttachedDepth0 ? targets.depthView1 : targets.depthView0;
                pass.setUniform(s.uniformName(), dv, targets.nearestClamp);
                return;
            }
            case "depthtex1" -> {
                pass.setUniform(s.uniformName(), targets.depthView1, targets.nearestClamp);
                return;
            }
            case "depthtex2" -> {
                pass.setUniform(s.uniformName(), targets.depthView2, targets.nearestClamp);
                return;
            }
            case "shadowtex0", "shadow", "watershadow" -> {
                GpuTextureView sv = !targets.hasShadowTargets()
                    ? targets.depthOneView
                    : (curAttachedShadow0 ? targets.shadowView1 : targets.shadowView0);
                pass.setUniform(s.uniformName(), sv, targets.nearestClamp);
                return;
            }
            case "shadowtex1" -> {
                GpuTextureView sv = targets.hasShadowTargets() ? targets.shadowView1 : targets.depthOneView;
                pass.setUniform(s.uniformName(), sv, targets.nearestClamp);
                return;
            }
            default -> { /* fall through to colortex/shadowcolor */ }
        }

        // 3. colortex0..15 (and legacy aliases).
        int ci = BloodstreamZipTargets.canonicalColortexIndex(name);
        if (ci >= 0 && targets.isColortexAllocated(ci)) {
            int side = curSampleCtSide[ci];
            if ((curAttachedCtMask & (1 << ci)) != 0 && side == curAttachedCtSide[ci]) {
                side = curAttachedCtSide[ci] ^ 1;
            }
            // Bind mip-0-only view when this pass did not request mips so minifying texture() cannot read stale mips.
            GpuTextureView cv = (lp.mipNeededMask & (1 << ci)) != 0
                ? targets.colortexSampleView(ci, side)
                : targets.colortexAttachView(ci, side);
            pass.setUniform(s.uniformName(), cv, targets.samplerForColortex(ci));
            return;
        }

        // 4. shadowcolor0..1.
        int si = BloodstreamZipTargets.canonicalShadowcolorIndex(name);
        if (si >= 0 && targets.hasShadowTargets()) {
            int side = targets.scReadIdx[si];
            if ((curAttachedScMask & (1 << si)) != 0 && side == curAttachedScSide[si]) {
                int alt = side ^ 1;
                if (targets.shadowcolorTexture(si, alt) == targets.shadowcolorTexture(si, side)) {
                    pass.setUniform(s.uniformName(), dummyForKind(s.kind()), targets.nearestClamp);
                    return;
                }
                side = alt;
            }
            GpuSampler samp = BloodstreamZipTargets.isFilterable(targets.shadowcolorFormat(si))
                ? targets.linearClamp : targets.nearestClamp;
            pass.setUniform(s.uniformName(), targets.shadowcolorView(si, side), samp);
            return;
        }

        // 5. Type-matched sentinel dummy.
        pass.setUniform(s.uniformName(), dummyForKind(s.kind()), targets.nearestClamp);
    }

    private GpuTextureView dummyForKind(int samplerKind) {
        return switch (samplerKind) {
            case BszpBundle.SAMPLER_I2D -> targets.zeroSintView;
            case BszpBundle.SAMPLER_U2D -> targets.zeroUintView;
            default -> targets.blackView;
        };
    }

    // -------------------------------------------------------------------------
    // Pass loading, bucketing & vanilla pipeline redirection
    // -------------------------------------------------------------------------

    private LoadedPass prepareLoadedPass(
        GpuDevice device, BszpBundle.Header hdr, BszpBundle.Pass ps,
        byte[] vsSpv, byte[] fsSpv, GpuFormat mainColorFmt
    ) {
        LoadedPass lp = null;
        try (SpvModule vs = RenderpearlWorldBridge.createSpvModule(device, "bsz:" + ps.name() + ".vert", vsSpv, ShaderType.VERTEX, "main");
             SpvModule fs = RenderpearlWorldBridge.createSpvModule(device, "bsz:" + ps.name() + ".frag", fsSpv, ShaderType.FRAGMENT, "main")) {
            SpvModule.Reflection vsRefl = vs.reflect();
            SpvModule.Reflection fsRefl = fs.reflect();
            int[] dbs = resolveDrawBuffers(ps, fsRefl);
            if (hasDuplicateDrawBuffers(dbs)) {
                this.lastPrepareError = "duplicate draw_buffers";
                warnOnce("dupdb:" + ps.name(), "skipping pass with duplicate draw_buffers: " + ps.name());
                return null;
            }
            IntOpenHashSet activeBindings = new IntOpenHashSet();
            collectSet0Bindings(vsRefl, activeBindings);
            collectSet0Bindings(fsRefl, activeBindings);
            List<GpuFormat> cFmts = resolveColorFormats(hdr, ps.kind(), dbs, mainColorFmt);
            boolean withDepth = ps.kind() == BszpBundle.KIND_SHADOW || ps.kind() == BszpBundle.KIND_GBUFFER;
            RenderPassLayout layout = targets.getOrCreateLayout(cFmts, withDepth ? GpuFormat.D32_FLOAT : null);

            BloodstreamZipUniforms.CompiledBlock ubo = ps.uboBytes() > 0
                ? uniforms.compileBlock(ps.uniformFields(), ps.uboBytes()) : null;
            BloodstreamZipUniforms.CompiledBlock draw = ps.drawBytes() > 0
                ? uniforms.compileBlock(ps.drawFields(), ps.drawBytes()) : null;
            lp = new LoadedPass(ps, vsSpv, fsSpv, dbs, activeBindings, mipmappedColortexMask(hdr), layout, ubo, draw);

            boolean isFullscreen = ps.vertexMode() == BszpBundle.VERTEX_MODE_FULLSCREEN_QUAD;
            boolean isTerrain = ps.vertexMode() == BszpBundle.VERTEX_MODE_TERRAIN_PULL_264;
            boolean isSky = "gbuffers_skybasic".equals(ps.name()) || "gbuffers_skytextured".equals(ps.name());

            if (isFullscreen || isTerrain || isSky) {
                DepthStencilState ds = isFullscreen ? DS_NONE : (isSky ? DS_FORWARD_NO_WRITE : DS_FORWARD_OPAQUE);
                PrimitiveTopology topo = isTerrain ? PrimitiveTopology.QUADS : PrimitiveTopology.TRIANGLES;
                List<VertexFormat> vfs = isSky ? List.of(DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP) : List.of();
                // Vanilla MC 26.4.1 RenderPipelines.terrain culls back faces on SOLID, CUTOUT, and
                // TRANSLUCENT: FluidRenderer emits both +N and reversed -N quads at the same plane,
                // and cross/tinted_cross models emit both opposite faces.
                boolean cull = isTerrain;
                BlendFunction defBlend = defaultBlendForPass(ps);

                BuiltPipelineSpec spec = buildPassCreateInfo(
                    "bsz:" + ps.name(), hdr, ps, vs, fs, layout.subpass(0),
                    dbs, dbs.length, vfs, false, cull, ds, topo, defBlend);
                if (isMetalBackend && exceedsMetalBindings(spec.createInfo())) {
                    this.lastPrepareError = "binding slot >= 16 on Metal";
                    warnOnce("mtl16:" + ps.name(), "skipping " + ps.name() + " on Metal (binding slot >= 16)");
                    return null;
                }
                lp.pipeline = finishCompile(device, spec.createInfo());
                lp.pipeSpec = spec;

                // Build cutout (back-face culled + optional injected alpha discard) variant for terrain & shadow.
                if (isTerrain && ("gbuffers_terrain".equals(ps.name()) || "gbuffers_terrain_cutout".equals(ps.name())
                    || "shadow".equals(ps.name()) || "shadow_cutout".equals(ps.name()))) {
                    compileCutoutTerrainVariant(device, hdr, lp, vs, fs, layout.subpass(0), dbs, defBlend);
                }
            }
            return lp;
        } catch (ShaderCompileException | RuntimeException ex) {
            if (lp != null) {
                lp.close();
            }
            this.lastPrepareError = ex.getMessage();
            warnOnce("pipe:" + ps.name(), "failed to build pipeline " + ps.name() + ": " + ex.getMessage());
            return null;
        }
    }

    private void compileCutoutTerrainVariant(
        GpuDevice device, BszpBundle.Header hdr, LoadedPass lp,
        SpvModule vs, SpvModule origFs, RenderPassLayout.Subpass subpass,
        int[] dbs, BlendFunction defBlend
    ) {
        byte[] cutSpv = getOrCompileCutoutFs(lp);
        try {
            if (cutSpv != null) {
                try (SpvModule cfs = RenderpearlWorldBridge.createSpvModule(
                         device, "bsz:" + lp.spec.name() + "_cutout.frag", cutSpv, ShaderType.FRAGMENT, "main")) {
                    BuiltPipelineSpec cs = buildPassCreateInfo(
                        "bsz:" + lp.spec.name() + "_cutout", hdr, lp.spec, vs, cfs, subpass,
                        dbs, dbs.length, List.of(), false, true, DS_FORWARD_OPAQUE, PrimitiveTopology.QUADS, defBlend);
                    lp.cutoutPipeline = finishCompile(device, cs.createInfo());
                    lp.cutoutSpec = cs;
                    return;
                }
            }
            BuiltPipelineSpec cs = buildPassCreateInfo(
                "bsz:" + lp.spec.name() + "_cutout", hdr, lp.spec, vs, origFs, subpass,
                dbs, dbs.length, List.of(), false, true, DS_FORWARD_OPAQUE, PrimitiveTopology.QUADS, defBlend);
            lp.cutoutPipeline = finishCompile(device, cs.createInfo());
            lp.cutoutSpec = cs;
        } catch (ShaderCompileException | RuntimeException ex) {
            warnOnce("cutout:" + lp.spec.name(), "cutout variant fallback for " + lp.spec.name() + ": " + ex.getMessage());
        }
    }

    private byte[] getOrCompileCutoutFs(LoadedPass lp) {
        if (lp.fsCutoutSpv != null) return lp.fsCutoutSpv;
        String wrapped = injectCutoutAlphaTest(lp.spec, CUTOUT_ALPHA_REF);
        if (wrapped == null) return null;
        try {
            lp.fsCutoutSpv = BloodstreamShaderc.compileSingle(
                lp.spec.name() + "_cutout.frag", ShaderType.FRAGMENT, wrapped, activeCacheDir, activeEnv);
            return lp.fsCutoutSpv;
        } catch (ShaderCompileException ex) {
            warnOnce("cutspv:" + lp.spec.name(), "cutout GLSL wrap skipped for " + lp.spec.name() + ": " + ex.getMessage());
            return null;
        }
    }

    private void recompileTerrainPasses(GpuDevice device, boolean compactQuad) {
        if (bundle == null) return;
        BszpBundle.Header hdr = bundle.header();
        GpuFormat mainFmt = compiledFinalFormat != null ? compiledFinalFormat : GpuFormat.RGBA8_UNORM;
        for (int i = 0; i < allPasses.size(); i++) {
            LoadedPass old = allPasses.get(i);
            if (old.spec.vertexMode() != BszpBundle.VERTEX_MODE_TERRAIN_PULL_264) {
                continue;
            }
            final LoadedPass rebuilt;
            try {
                byte[] newVs = BloodstreamShaderc.compileSingle(
                    old.spec.name() + ".vert", ShaderType.VERTEX, old.spec.vsGlsl(),
                    activeCacheDir, activeEnv, compactQuad);
                this.lastPrepareError = null;
                rebuilt = prepareLoadedPass(device, hdr, old.spec, newVs, old.fsSpv, mainFmt);
            } catch (ShaderCompileException | RuntimeException ex) {
                String msg = "failed to recompile " + old.spec.name() + " for compactQuad=" + compactQuad + ": " + ex.getMessage();
                unloadPack();
                throw new IllegalStateException(msg, ex);
            }
            if (rebuilt == null) {
                String detail = this.lastPrepareError != null ? this.lastPrepareError : "pipeline creation failed";
                String msg = "failed to recompile " + old.spec.name() + " for compactQuad=" + compactQuad + ": " + detail;
                unloadPack();
                throw new IllegalStateException(msg);
            }
            old.close();
            allPasses.set(i, rebuilt);
            passByName.put(old.spec.name(), rebuilt);
        }
        shadowPass = passByName.get("shadow");
        shadowSolidPass = passByName.get("shadow_solid");
        shadowCutoutPass = passByName.get("shadow_cutout");
        shadowWaterPass = passByName.get("shadow_water");
        applyMipmapFallback(hdr);
        terrainPass = firstNonNull(passByName.get("gbuffers_terrain"), passByName.get("gbuffers_terrain_solid"));
        terrainCutoutPass = passByName.get("gbuffers_terrain_cutout");
        waterPass = passByName.get("gbuffers_water");
        this.compiledCompactQuad = compactQuad;
    }

    private void recompileFinalPass(GpuDevice device, GpuFormat mainColorFmt) {
        this.lastPrepareError = null;
        LoadedPass rebuilt = prepareLoadedPass(
            device, bundle.header(), finalPass.spec, finalPass.vsSpv, finalPass.fsSpv, mainColorFmt);
        if (rebuilt == null) {
            String detail = this.lastPrepareError != null ? this.lastPrepareError : "pipeline creation failed";
            String msg = "failed to recompile final pass for format " + mainColorFmt + ": " + detail;
            unloadPack();
            throw new IllegalStateException(msg);
        }
        finalPass.close();
        allPasses.remove(finalPass);
        allPasses.add(rebuilt);
        passByName.put("final", rebuilt);
        finalPass = rebuilt;
        compiledFinalFormat = mainColorFmt;
        applyMipmapFallback(bundle.header());
    }

    private void bucketPasses() {
        for (LoadedPass lp : allPasses) {
            switch (lp.spec.kind()) {
                case BszpBundle.KIND_SETUP -> setupPasses.add(lp);
                case BszpBundle.KIND_BEGIN -> beginPasses.add(lp);
                case BszpBundle.KIND_SHADOW_COMP -> shadowCompPasses.add(lp);
                case BszpBundle.KIND_PREPARE -> preparePasses.add(lp);
                case BszpBundle.KIND_DEFERRED -> deferredPasses.add(lp);
                case BszpBundle.KIND_COMPOSITE -> compositePasses.add(lp);
                case BszpBundle.KIND_FINAL -> finalPass = lp;
                default -> { /* named lookups below */ }
            }
        }
        shadowPass = passByName.get("shadow");
        shadowSolidPass = passByName.get("shadow_solid");
        shadowCutoutPass = passByName.get("shadow_cutout");
        shadowWaterPass = passByName.get("shadow_water");
        skyBasicPass = passByName.get("gbuffers_skybasic");
        skyTexturedPass = passByName.get("gbuffers_skytextured");
        terrainPass = firstNonNull(passByName.get("gbuffers_terrain"), passByName.get("gbuffers_terrain_solid"));
        terrainCutoutPass = passByName.get("gbuffers_terrain_cutout");
        waterPass = passByName.get("gbuffers_water");
        entitiesPass = passByName.get("gbuffers_entities");
        entitiesTransPass = passByName.get("gbuffers_entities_translucent");
        blockPass = passByName.get("gbuffers_block");
        blockTransPass = passByName.get("gbuffers_block_translucent");
        texturedPass = firstNonNull(passByName.get("gbuffers_textured_lit"), passByName.get("gbuffers_textured"));
        basicPass = passByName.get("gbuffers_basic");
        weatherPass = passByName.get("gbuffers_weather");
        beaconPass = passByName.get("gbuffers_beaconbeam");
        spiderEyesPass = passByName.get("gbuffers_spidereyes");
        glintPass = passByName.get("gbuffers_armor_glint");
        lightningPass = passByName.get("gbuffers_lightning");
    }

    private void buildRedirectGroups() {
        // Add widest draw_buffers first so narrower prefix-compatible passes share the same RenderPass.
        LoadedPass[] solidCandidates = { entitiesPass, blockPass, texturedPass, basicPass, spiderEyesPass, beaconPass, glintPass };
        addGrouped(solidGroups, RedirectRole.SOLID, solidCandidates);

        LoadedPass entT = firstNonNull(entitiesTransPass, entitiesPass);
        LoadedPass blkT = firstNonNull(blockTransPass, blockPass);
        LoadedPass[] transCandidates = { entT, blkT, texturedPass, basicPass, lightningPass, spiderEyesPass, beaconPass, glintPass };
        addGrouped(transGroups, RedirectRole.TRANSLUCENT, transCandidates);

        LoadedPass wp = firstNonNull(weatherPass, texturedPass, basicPass);
        if (wp != null) {
            weatherGroup = new RedirectGroup(RedirectRole.WEATHER, wp.drawBuffers, wp.layout);
            weatherGroup.addMember(wp);
        }
        LoadedPass bp = firstNonNull(texturedPass, basicPass, entitiesPass);
        if (bp != null) {
            borderGroup = new RedirectGroup(RedirectRole.WORLD_BORDER, bp.drawBuffers, bp.layout);
            borderGroup.addMember(bp);
        }
    }

    private static void addGrouped(List<RedirectGroup> out, RedirectRole role, LoadedPass[] candidates) {
        List<LoadedPass> uniq = new ArrayList<>();
        for (LoadedPass lp : candidates) {
            if (lp != null && lp.spec.vertexMode() == BszpBundle.VERTEX_MODE_STANDARD && !uniq.contains(lp)) {
                uniq.add(lp);
            }
        }
        uniq.sort((a, b) -> Integer.compare(b.drawBuffers.length, a.drawBuffers.length));
        for (LoadedPass lp : uniq) {
            RedirectGroup match = null;
            for (RedirectGroup g : out) {
                if (isPrefix(lp.drawBuffers, g.drawBuffers)) {
                    match = g;
                    break;
                }
            }
            if (match == null) {
                match = new RedirectGroup(role, lp.drawBuffers, lp.layout);
                out.add(match);
            }
            match.addMember(lp);
        }
    }

    private CompiledRenderPipeline buildRedirectPipeline(RedirectGroup grp, RenderPipeline orig) {
        String key = pipelineKey(orig);
        if (key.contains("entity_shadow") && targets.hasShadowTargets() && uniforms.dimension != 1) {
            return getOrCompileDiscard(grp, orig.getPrimitiveTopology());
        }
        LoadedPass chosen = chooseRedirectPass(grp.role, orig, key);
        if (chosen == null || !grp.members.contains(chosen)) {
            return getOrCompileDiscard(grp, orig.getPrimitiveTopology());
        }

        boolean cutout = hasDefine(orig, "ALPHA_CUTOUT") || key.contains("cutout") || key.contains("particles_opaque");
        byte[] fsBytes = cutout ? firstNonNull(getOrCompileCutoutFs(chosen), chosen.fsSpv) : chosen.fsSpv;
        DepthStencilState ds = flipDepthStateToForwardZ(orig.getDepthStencilState(), grp.role == RedirectRole.SOLID);
        BlendFunction defBlend = grp.role == RedirectRole.SOLID
            ? null
            : firstNonNull(extractVanillaBlend(orig), defaultBlendForPass(chosen.spec), BlendFunction.TRANSLUCENT);
        String name = "bsz:r:" + grp.role + ":" + chosen.spec.name() + ":" + orig.getLocation();
        List<VertexFormat> vfs = orig.getVertexFormatBindings();

        try (SpvModule baseVs = RenderpearlWorldBridge.createSpvModule(activeDevice, name + ".vert", chosen.vsSpv, ShaderType.VERTEX, "main");
             SpvModule fs = RenderpearlWorldBridge.createSpvModule(activeDevice, name + ".frag", fsBytes, ShaderType.FRAGMENT, "main")) {
            long missingMask = findMissingVertexInputMask(chosen.spec, baseVs.reflect(), vfs);
            SpvModule rewrittenVs = null;
            try {
                SpvModule useVs = baseVs;
                if (missingMask != 0L) {
                    byte[] rwSpv = getOrCompileRedirectVs(chosen, missingMask);
                    if (rwSpv != null) {
                        rewrittenVs = RenderpearlWorldBridge.createSpvModule(
                            activeDevice, name + ".m" + Long.toHexString(missingMask) + ".vert",
                            rwSpv, ShaderType.VERTEX, "main");
                        useVs = rewrittenVs;
                    }
                }
                BuiltPipelineSpec spec = buildPassCreateInfo(
                    name, bundle.header(), chosen.spec, useVs, fs, grp.subpass,
                    grp.drawBuffers, chosen.drawBuffers.length,
                    vfs, true,
                    orig.isCull(), ds, orig.getPrimitiveTopology(), defBlend);
                if (isMetalBackend && exceedsMetalBindings(spec.createInfo())) {
                    return getOrCompileDiscard(grp, orig.getPrimitiveTopology());
                }
                CompiledRenderPipeline p = finishCompile(activeDevice, spec.createInfo());
                ownedRedirects.add(p);
                int stage = defaultStageForPass(chosen.spec.name(), grp.role);
                float aRef = chosen.spec.alphaTestFunc() != BszpBundle.ALPHA_OFF ? chosen.spec.alphaTestRef() : (cutout ? CUTOUT_ALPHA_REF : 0.0f);
                redirectMeta.put(p, new RedirectMeta(chosen, spec, false, stage, aRef));
                return p;
            } finally {
                if (rewrittenVs != null) {
                    rewrittenVs.close();
                }
            }
        } catch (ShaderCompileException | RuntimeException ex) {
            warnOnce("redir:" + name, "redirect failed for " + name + ": " + ex.getMessage());
            return getOrCompileDiscard(grp, orig.getPrimitiveTopology());
        }
    }

    private LoadedPass chooseRedirectPass(RedirectRole role, RenderPipeline orig, String key) {
        if (role == RedirectRole.WEATHER) {
            return firstNonNull(weatherPass, texturedPass, basicPass);
        }
        if (role == RedirectRole.WORLD_BORDER) {
            return firstNonNull(texturedPass, basicPass, entitiesPass);
        }
        if (key.contains("rendertype_lines") || key.contains("debug") || key.contains("end_portal")
            || key.contains("crumbling") || key.contains("outline") || key.contains("water_mask")
            || key.contains("gui") || key.contains("sky") || key.contains("clouds")) {
            return null;
        }
        boolean hasOverlay = hasElement(orig, DefaultVertexFormat.UV1_SEMANTIC_NAME);
        if (role == RedirectRole.SOLID) {
            if (extractVanillaBlend(orig) != null || key.contains("lightning") || key.contains("additive_visual_effect")) {
                return null;
            }
            if (key.contains("eyes") || key.contains("emissive")) {
                return firstNonNull(spiderEyesPass, entitiesPass, texturedPass, basicPass);
            }
            if (key.contains("beacon")) {
                return firstNonNull(beaconPass, texturedPass, basicPass);
            }
            if (key.contains("glint")) {
                return firstNonNull(glintPass, texturedPass, basicPass);
            }
            if (hasOverlay || key.contains("entity")) {
                return firstNonNull(entitiesPass, texturedPass, basicPass);
            }
            if (key.contains("block") || key.contains("solid") || key.contains("cutout")
                || key.contains("chest") || key.contains("sign") || key.contains("banner")) {
                return firstNonNull(blockPass, entitiesPass, texturedPass, basicPass);
            }
            return firstNonNull(texturedPass, basicPass, entitiesPass);
        }
        // TRANSLUCENT
        if (key.contains("lightning")) {
            return firstNonNull(lightningPass, basicPass, texturedPass);
        }
        if (key.contains("glint")) {
            return firstNonNull(glintPass, texturedPass, basicPass);
        }
        if (key.contains("eyes")) {
            return firstNonNull(spiderEyesPass, entitiesTransPass, entitiesPass, texturedPass);
        }
        if (key.contains("beacon")) {
            return firstNonNull(beaconPass, texturedPass, basicPass);
        }
        if (key.contains("particle")) {
            return firstNonNull(texturedPass, entitiesTransPass, entitiesPass, basicPass);
        }
        if (hasOverlay || key.contains("entity")) {
            return firstNonNull(entitiesTransPass, entitiesPass, texturedPass, basicPass);
        }
        if (key.contains("block")) {
            return firstNonNull(blockTransPass, blockPass, texturedPass, basicPass);
        }
        return firstNonNull(texturedPass, entitiesTransPass, entitiesPass, basicPass);
    }

    private CompiledRenderPipeline getOrCompileDiscard(RedirectGroup grp, PrimitiveTopology topo) {
        CompiledRenderPipeline cached = grp.discardByTopo.get(topo);
        if (cached != null) return cached;
        try {
            if (discardVertSpv == null) {
                discardVertSpv = BloodstreamShaderc.compileSingle(
                    "bsz_discard.vert", ShaderType.VERTEX, DISCARD_VERT, activeCacheDir, activeEnv);
            }
            if (discardFragSpv == null) {
                discardFragSpv = BloodstreamShaderc.compileSingle(
                    "bsz_discard.frag", ShaderType.FRAGMENT, DISCARD_FRAG, activeCacheDir, activeEnv);
            }
            String name = "bsz:discard_" + grp.role + "_" + topo.name();
            try (SpvModule vs = RenderpearlWorldBridge.createSpvModule(activeDevice, name + ".vert", discardVertSpv, ShaderType.VERTEX, "main");
                 SpvModule fs = RenderpearlWorldBridge.createSpvModule(activeDevice, name + ".frag", discardFragSpv, ShaderType.FRAGMENT, "main")) {
                ColorTargetState none = new ColorTargetState(Optional.empty(), ColorTargetState.WRITE_NONE);
                List<ColorTargetState> cts = new ArrayList<>(grp.drawBuffers.length);
                for (int i = 0; i < grp.drawBuffers.length; i++) cts.add(none);
                CreateInfo ci = new CreateInfo(
                    name, List.of(vs, fs), List.of(), List.of(), List.of(),
                    0, DS_DISCARD, PolygonMode.FILL, false, cts, topo, grp.subpass);
                CompiledRenderPipeline p = finishCompile(activeDevice, ci);
                grp.discardByTopo.put(topo, p);
                ownedRedirects.add(p);
                redirectMeta.put(p, new RedirectMeta(null, null, true, 0, 0.0f));
                return p;
            }
        } catch (ShaderCompileException | RuntimeException ex) {
            warnOnce("discard:" + topo, "failed to compile discard pipeline: " + ex.getMessage());
            return null;
        }
    }

    /** Converts a vanilla reversed-Z {@link DepthStencilState} to forward-Z ({@code depthtex0}). */
    private static DepthStencilState flipDepthStateToForwardZ(DepthStencilState orig, boolean defaultWrite) {
        if (orig == null) {
            return defaultWrite ? DS_FORWARD_OPAQUE : DS_FORWARD_NO_WRITE;
        }
        CompareOp flipped = switch (orig.depthTest()) {
            case GREATER_THAN_OR_EQUAL -> CompareOp.LESS_THAN_OR_EQUAL;
            case GREATER_THAN -> CompareOp.LESS_THAN;
            case LESS_THAN_OR_EQUAL -> CompareOp.GREATER_THAN_OR_EQUAL;
            case LESS_THAN -> CompareOp.GREATER_THAN;
            default -> orig.depthTest();
        };
        return new DepthStencilState(
            flipped, orig.writeDepth(), -orig.depthBiasScaleFactor(), -orig.depthBiasConstant());
    }

    private static int defaultStageForPass(String name, RedirectRole role) {
        if (role == RedirectRole.WEATHER) return BloodstreamZipUniforms.STAGE_RAIN_SNOW;
        if (role == RedirectRole.WORLD_BORDER) return BloodstreamZipUniforms.STAGE_WORLD_BORDER;
        return switch (name) {
            case "gbuffers_block", "gbuffers_block_translucent" -> BloodstreamZipUniforms.STAGE_BLOCK_ENTITIES;
            case "gbuffers_textured", "gbuffers_textured_lit" ->
                role == RedirectRole.TRANSLUCENT ? BloodstreamZipUniforms.STAGE_PARTICLES : BloodstreamZipUniforms.STAGE_ENTITIES;
            default -> BloodstreamZipUniforms.STAGE_ENTITIES;
        };
    }

    // -------------------------------------------------------------------------
    // Terrain section culling & batching
    // -------------------------------------------------------------------------

    private void prepareMainTerrainBatches(
        LevelRenderer levelRenderer, OptionsRenderState opts, TransientMemory tm, boolean useMdi
    ) {
        gbufSolidBatch.reset();
        gbufCutoutBatch.reset();
        gbufTransBatch.reset();
        SectionRenderDispatcher dispatcher = levelRenderer.sectionRenderDispatcher();
        ObjectArrayList<RenderSection> visible = levelRenderer.visibleSections();
        if (dispatcher == null || visible == null || visible.isEmpty()) return;

        int texelBytes = BindGroupLayouts.TERRAIN_VERTEX_TEXEL_FORMAT.blockSize();
        int solidFace = ChunkSectionLayer.SOLID.vertexBufferFaceSize();
        int cutoutFace = ChunkSectionLayer.CUTOUT.vertexBufferFaceSize();
        int transFace = ChunkSectionLayer.TRANSLUCENT.vertexBufferFaceSize();
        long fadeMs = Util.toMillis(opts.chunkSectionFadeInTime);
        long nowMs = Util.getMillis();
        int count = visible.size();

        dispatcher.lock();
        try {
            for (int i = 0; i < count; i++) {
                RenderSection sec = visible.get(i);
                SectionMesh mesh = sec.getSectionMesh();
                if (mesh == CompiledSectionMesh.EMPTY || mesh == CompiledSectionMesh.UNCOMPILED
                    || !mesh.hasRenderableLayers()) {
                    continue;
                }
                BlockPos o = sec.getRenderOrigin();
                float vis = sec.getVisibility(nowMs, fadeMs);
                addOpaqueLayer(dispatcher, mesh, ChunkSectionLayer.SOLID, solidFace, texelBytes,
                    o.getX(), o.getY(), o.getZ(), vis, gbufSolidBatch);
                addOpaqueLayer(dispatcher, mesh, ChunkSectionLayer.CUTOUT, cutoutFace, texelBytes,
                    o.getX(), o.getY(), o.getZ(), vis, gbufCutoutBatch);
            }
            // Back-to-front for TRANSLUCENT (preserving sorted section order and custom index buffers).
            for (int i = count - 1; i >= 0; i--) {
                RenderSection sec = visible.get(i);
                SectionMesh mesh = sec.getSectionMesh();
                if (mesh == CompiledSectionMesh.EMPTY || mesh == CompiledSectionMesh.UNCOMPILED
                    || !mesh.hasTranslucentGeometry()) {
                    continue;
                }
                BlockPos o = sec.getRenderOrigin();
                addTranslucentLayer(dispatcher, mesh, transFace, texelBytes,
                    o.getX(), o.getY(), o.getZ(), sec.getVisibility(nowMs, fadeMs), gbufTransBatch, true);
            }
        } finally {
            dispatcher.unlock();
        }
        gbufSolidBatch.upload(tm, useMdi);
        gbufCutoutBatch.upload(tm, useMdi);
        gbufTransBatch.upload(tm, useMdi);
    }

    private void invalidateShadowBatchCache() {
        shadowCacheValid = false;
        shadowCacheDispatcher = null;
        shadowCacheStorage = null;
        shadowSolidBatch.reset();
        shadowCutoutBatch.reset();
        shadowTransBatch.reset();
    }

    private void prepareShadowTerrainBatches(
        LevelRenderer levelRenderer, double camX, double camY, double camZ, TransientMemory tm, boolean useMdi
    ) {
        ViewArea viewArea = levelRenderer.viewArea();
        SectionRenderDispatcher dispatcher = levelRenderer.sectionRenderDispatcher();
        if (viewArea == null || dispatcher == null) {
            invalidateShadowBatchCache();
            return;
        }
        RotatingSectionStorage<RenderSection> storage = viewArea.getSections();
        if (storage == null) {
            invalidateShadowBatchCache();
            return;
        }
        SectionPos center = storage.centerSectionPos();
        if (center == null) {
            invalidateShadowBatchCache();
            return;
        }

        float r = Math.max(16.0f, uniforms.shadowDistance());
        float zHalf = Math.max(256.0f, r + 128.0f);
        double bxX = uniforms.shadowBxX, bxY = uniforms.shadowBxY, bxZ = uniforms.shadowBxZ;
        double byX = uniforms.shadowByX, byY = uniforms.shadowByY, byZ = uniforms.shadowByZ;
        double bzX = uniforms.shadowBzX, bzY = uniforms.shadowBzY, bzZ = uniforms.shadowBzZ;
        float offX = uniforms.shadowSnapOffX, offY = uniforms.shadowSnapOffY, offZ = uniforms.shadowSnapOffZ;
        int rad = storage.radius();
        int stMinY = storage.minY();
        int stMaxY = storage.maxY();
        int cx = center.x(), cy = center.y(), cz = center.z();
        boolean compactQuad = compiledCompactQuad;
        long epochBefore = RenderpearlTerrainAccel.meshUploadEpoch;

        // Reuse the culled section list and UberGpuBuffer slices when neither meshes/allocations
        // nor the exact shadow frustum changed (UberGpuBuffer uses TLSF with no relocation).
        if (shadowCacheValid
            && shadowCacheMeshEpoch == epochBefore
            && shadowCacheDispatcher == dispatcher
            && shadowCacheStorage == storage
            && shadowCacheMinY == stMinY && shadowCacheMaxY == stMaxY
            && shadowCacheCenterX == cx && shadowCacheCenterY == cy && shadowCacheCenterZ == cz
            && shadowCacheRad == rad
            && shadowCacheCompactQuad == compactQuad
            && shadowCacheCamX == camX && shadowCacheCamY == camY && shadowCacheCamZ == camZ
            && shadowCacheBxX == bxX && shadowCacheBxY == bxY && shadowCacheBxZ == bxZ
            && shadowCacheByX == byX && shadowCacheByY == byY && shadowCacheByZ == byZ
            && shadowCacheBzX == bzX && shadowCacheBzY == bzY && shadowCacheBzZ == bzZ
            && shadowCacheOffX == offX && shadowCacheOffY == offY && shadowCacheOffZ == offZ
            && shadowCacheR == r && shadowCacheZHalf == zHalf
            && !shadowSolidBatch.hasClosedBuffer()
            && !shadowCutoutBatch.hasClosedBuffer()
            && !shadowTransBatch.hasClosedBuffer()) {
            shadowSolidBatch.upload(tm, useMdi);
            shadowCutoutBatch.upload(tm, useMdi);
            shadowTransBatch.upload(tm, useMdi);
            return;
        }

        invalidateShadowBatchCache();

        double extX = Math.abs(bxX) * r + Math.abs(byX) * r + Math.abs(bzX) * zHalf + 16.0;
        double extY = Math.abs(bxY) * r + Math.abs(byY) * r + Math.abs(bzY) * zHalf + 16.0;
        double extZ = Math.abs(bxZ) * r + Math.abs(byZ) * r + Math.abs(bzZ) * zHalf + 16.0;

        int minSx = Math.max(cx - rad, SectionPos.blockToSectionCoord(camX - extX));
        int maxSx = Math.min(cx + rad, SectionPos.blockToSectionCoord(camX + extX));
        int minSy = Math.max(stMinY, SectionPos.blockToSectionCoord(camY - extY));
        int maxSy = Math.min(stMaxY, SectionPos.blockToSectionCoord(camY + extY));
        int minSz = Math.max(cz - rad, SectionPos.blockToSectionCoord(camZ - extZ));
        int maxSz = Math.min(cz + rad, SectionPos.blockToSectionCoord(camZ + extZ));
        if (minSx > maxSx || minSy > maxSy || minSz > maxSz) return;

        int texelBytes = BindGroupLayouts.TERRAIN_VERTEX_TEXEL_FORMAT.blockSize();
        int solidFace = ChunkSectionLayer.SOLID.vertexBufferFaceSize();
        int cutoutFace = ChunkSectionLayer.CUTOUT.vertexBufferFaceSize();
        int transFace = ChunkSectionLayer.TRANSLUCENT.vertexBufferFaceSize();
        float lim = r + SECTION_BOUND_RADIUS;
        float zLim = zHalf + SECTION_BOUND_RADIUS;

        dispatcher.lock();
        try {
            for (int sx = minSx; sx <= maxSx; sx++) {
                float rx = (float) ((sx << 4) + 8.0 - camX);
                for (int sz = minSz; sz <= maxSz; sz++) {
                    float rz = (float) ((sz << 4) + 8.0 - camZ);
                    for (int sy = minSy; sy <= maxSy; sy++) {
                        RenderSection sec = storage.getValue(sx, sy, sz);
                        if (sec == null) continue;
                        SectionMesh mesh = sec.getSectionMesh();
                        if (mesh == CompiledSectionMesh.EMPTY || mesh == CompiledSectionMesh.UNCOMPILED
                            || !mesh.hasRenderableLayers()) {
                            continue;
                        }
                        float ry = (float) ((sy << 4) + 8.0 - camY);
                        float px = (float) (rx * bxX + ry * bxY + rz * bxZ) + offX;
                        float py = (float) (rx * byX + ry * byY + rz * byZ) + offY;
                        float pz = (float) (rx * bzX + ry * bzY + rz * bzZ) + offZ;
                        if (Math.abs(px) > lim || Math.abs(py) > lim || Math.abs(pz) > zLim) {
                            continue;
                        }
                        BlockPos o = sec.getRenderOrigin();
                        int ox = o.getX(), oy = o.getY(), oz = o.getZ();
                        addOpaqueLayer(dispatcher, mesh, ChunkSectionLayer.SOLID, solidFace, texelBytes,
                            ox, oy, oz, 1.0f, shadowSolidBatch);
                        addOpaqueLayer(dispatcher, mesh, ChunkSectionLayer.CUTOUT, cutoutFace, texelBytes,
                            ox, oy, oz, 1.0f, shadowCutoutBatch);
                        if (mesh.hasTranslucentGeometry()) {
                            addTranslucentLayer(dispatcher, mesh, transFace, texelBytes,
                                ox, oy, oz, 1.0f, shadowTransBatch, false);
                        }
                    }
                }
            }
        } finally {
            dispatcher.unlock();
        }
        // Only cache when no concurrent mesh/buffer mutation occurred during the scan.
        if (RenderpearlTerrainAccel.meshUploadEpoch == epochBefore) {
            shadowCacheMeshEpoch = epochBefore;
            shadowCacheDispatcher = dispatcher;
            shadowCacheStorage = storage;
            shadowCacheMinY = stMinY; shadowCacheMaxY = stMaxY;
            shadowCacheCenterX = cx; shadowCacheCenterY = cy; shadowCacheCenterZ = cz;
            shadowCacheRad = rad;
            shadowCacheCompactQuad = compactQuad;
            shadowCacheCamX = camX; shadowCacheCamY = camY; shadowCacheCamZ = camZ;
            shadowCacheBxX = bxX; shadowCacheBxY = bxY; shadowCacheBxZ = bxZ;
            shadowCacheByX = byX; shadowCacheByY = byY; shadowCacheByZ = byZ;
            shadowCacheBzX = bzX; shadowCacheBzY = bzY; shadowCacheBzZ = bzZ;
            shadowCacheOffX = offX; shadowCacheOffY = offY; shadowCacheOffZ = offZ;
            shadowCacheR = r; shadowCacheZHalf = zHalf;
            shadowCacheValid = true;
        }
        shadowSolidBatch.upload(tm, useMdi);
        shadowCutoutBatch.upload(tm, useMdi);
        shadowTransBatch.upload(tm, useMdi);
    }

    private static void addOpaqueLayer(
        SectionRenderDispatcher dispatcher, SectionMesh mesh, ChunkSectionLayer layer,
        int faceSize, int texelBytes, int ox, int oy, int oz, float vis, TerrainBatch out
    ) {
        SectionMesh.SectionDraw draw = mesh.getSectionDraw(layer);
        if (draw == null) return;
        RenderSectionBufferSlice slice = dispatcher.getRenderSectionSlice(mesh, layer);
        if (slice == null) return;
        long faces = Long.divideUnsigned(draw.indexCount(), 6L);
        long vOff = slice.vertexBufferOffset();
        int faceTex = (int) Long.divideUnsigned(vOff, texelBytes);
        int bakedTex = (int) Long.divideUnsigned(vOff + faces * faceSize, texelBytes);
        out.add(slice.vertexBuffer(), null, null, ox, oy, oz, vis, faceTex, bakedTex, draw.indexCount(), 0, false);
    }

    private static void addTranslucentLayer(
        SectionRenderDispatcher dispatcher, SectionMesh mesh,
        int faceSize, int texelBytes, int ox, int oy, int oz, float vis, TerrainBatch out, boolean preserveOrder
    ) {
        SectionMesh.SectionDraw draw = mesh.getSectionDraw(ChunkSectionLayer.TRANSLUCENT);
        if (draw == null) return;
        RenderSectionBufferSlice slice = dispatcher.getRenderSectionSlice(mesh, ChunkSectionLayer.TRANSLUCENT);
        if (slice == null || (draw.hasCustomIndexBuffer() && slice.indexBuffer() == null)) return;
        long faces = Long.divideUnsigned(draw.indexCount(), 6L);
        long vOff = slice.vertexBufferOffset();
        int faceTex = (int) Long.divideUnsigned(vOff, texelBytes);
        int bakedTex = (int) Long.divideUnsigned(vOff + faces * faceSize, texelBytes);
        GpuBuffer ib = null;
        IndexType it = null;
        int firstIdx = 0;
        if (draw.hasCustomIndexBuffer()) {
            ib = slice.indexBuffer();
            it = draw.indexType();
            firstIdx = (int) (slice.indexBufferOffset() / it.bytes);
        }
        out.add(slice.vertexBuffer(), ib, it, ox, oy, oz, vis, faceTex, bakedTex, draw.indexCount(), firstIdx, preserveOrder);
    }

    // -------------------------------------------------------------------------
    // Vertex buffer & reflection helpers
    // -------------------------------------------------------------------------

    private void ensureFallbackVertexBuffer(GpuDevice device) {
        if (fallbackVb != null && !fallbackVb.isClosed()) return;
        ByteBuffer buf = ByteBuffer.allocateDirect(FALLBACK_VB_STRIDE * FALLBACK_VB_INSTANCES)
            .order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < FALLBACK_VB_INSTANCES; i++) {
            int o = i * FALLBACK_VB_STRIDE;
            // @0: zero float (0,0,0,0)
            buf.putFloat(o + FALLBACK_OFF_ZERO_F, 0f).putFloat(o + 4, 0f).putFloat(o + 8, 0f).putFloat(o + 12, 0f);
            // @16: one float (1,1,1,1) for aColor
            buf.putFloat(o + FALLBACK_OFF_ONE_F, 1f).putFloat(o + 20, 1f).putFloat(o + 24, 1f).putFloat(o + 28, 1f);
            // @32: up float (0,1,0,0) for aNormal
            buf.putFloat(o + FALLBACK_OFF_UP_F, 0f).putFloat(o + 36, 1f).putFloat(o + 40, 0f).putFloat(o + 44, 0f);
            // @48: -1 float (-1,-1,-1,-1) for mc_Entity
            buf.putFloat(o + FALLBACK_OFF_NEG1_F, -1f).putFloat(o + 52, -1f).putFloat(o + 56, -1f).putFloat(o + 60, -1f);
            // @64: tangent (1,0,0,1) for at_tangent
            buf.putFloat(o + FALLBACK_OFF_TANGENT_F, 1f).putFloat(o + 68, 0f).putFloat(o + 72, 0f).putFloat(o + 76, 1f);
            // @80: zero sint (0,0,0,0)
            buf.putInt(o + FALLBACK_OFF_ZERO_I, 0).putInt(o + 84, 0).putInt(o + 88, 0).putInt(o + 92, 0);
            // @96: fullbright lightmap (240,240,0,0)
            buf.putInt(o + FALLBACK_OFF_LIGHT_I, 240).putInt(o + 100, 240).putInt(o + 104, 0).putInt(o + 108, 0);
            // @112: zero uint (0,0,0,0)
            buf.putInt(o + FALLBACK_OFF_ZERO_U, 0).putInt(o + 116, 0).putInt(o + 120, 0).putInt(o + 124, 0);
        }
        buf.position(0).limit(FALLBACK_VB_STRIDE * FALLBACK_VB_INSTANCES);
        fallbackVb = device.createBuffer(() -> "bsz_fallback_vb", GpuBuffer.USAGE_VERTEX, buf);
    }

    private static GpuBufferSlice uploadPosColorTexLm(TransientMemory tm, float[] xyzuv, int verts, int rgba) {
        VertexFormat vf = DefaultVertexFormat.POSITION_COLOR_TEX_LIGHTMAP;
        int stride = vf.getVertexSize();
        int pOff = vf.getElement(DefaultVertexFormat.POSITION_SEMANTIC_NAME).offset();
        int cOff = vf.getElement(DefaultVertexFormat.COLOR_SEMANTIC_NAME).offset();
        int uOff = vf.getElement(DefaultVertexFormat.UV0_SEMANTIC_NAME).offset();
        int lOff = vf.getElement(DefaultVertexFormat.UV2_SEMANTIC_NAME).offset();
        try (GpuBufferSlice.MappedView mv = tm.allocateGpuMapped((long) verts * stride, 16L, GpuBuffer.USAGE_VERTEX)) {
            ByteBuffer bb = mv.data().order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < verts; i++) {
                int o = i * stride;
                int s = i * 5;
                bb.putFloat(o + pOff, xyzuv[s]);
                bb.putFloat(o + pOff + 4, xyzuv[s + 1]);
                bb.putFloat(o + pOff + 8, xyzuv[s + 2]);
                bb.putInt(o + cOff, rgba);
                bb.putFloat(o + uOff, xyzuv[s + 3]);
                bb.putFloat(o + uOff + 4, xyzuv[s + 4]);
                bb.putShort(o + lOff, (short) 240);
                bb.putShort(o + lOff + 2, (short) 240);
            }
            return mv.slice();
        }
    }

    private static int packRgba8(float r, float g, float b, float a) {
        int ri = Math.max(0, Math.min(255, Math.round(r * 255.0f)));
        int gi = Math.max(0, Math.min(255, Math.round(g * 255.0f)));
        int bi = Math.max(0, Math.min(255, Math.round(b * 255.0f)));
        int ai = Math.max(0, Math.min(255, Math.round(a * 255.0f)));
        return ri | (gi << 8) | (bi << 16) | (ai << 24);
    }

    private static void collectSet0Bindings(SpvModule.Reflection refl, IntOpenHashSet out) {
        if (refl == null) return;
        List<SpvModule.Reflection.Descriptor> descs = refl.descriptors();
        for (int i = 0, n = descs.size(); i < n; i++) {
            SpvModule.Reflection.Descriptor d = descs.get(i);
            if (d.descriptorSetIndex() == 0) {
                out.add(d.binding());
            }
        }
    }

    private static int maxPushConstantSize(SpvModule.Reflection refl) {
        if (refl == null) return 0;
        int max = 0;
        List<SpvModule.Reflection.PushConstant> pcs = refl.pushConstants();
        for (int i = 0, n = pcs.size(); i < n; i++) {
            max = Math.max(max, pcs.get(i).size());
        }
        return max;
    }

    private static List<CreateInfo.AttribBinding> filterChunkAttribs(SpvModule.Reflection vsRefl) {
        if (vsRefl == null) return CHUNK_ATTRIBS;
        List<SpvModule.Reflection.InterfaceVariable> ins = vsRefl.inputs();
        if (ins.isEmpty()) return List.of();
        int mask = 0;
        for (int i = 0; i < ins.size(); i++) {
            int loc = ins.get(i).location();
            if (loc >= 0 && loc < 32) mask |= 1 << loc;
        }
        List<CreateInfo.AttribBinding> out = new ArrayList<>(3);
        for (CreateInfo.AttribBinding a : CHUNK_ATTRIBS) {
            if ((mask & (1 << a.location())) != 0) out.add(a);
        }
        return out;
    }

    // 0 = float, 1 = sint, 2 = uint
    private static int classifySpvcBaseType(int spvcBase, int fallbackTypeTag) {
        if (spvcBase == Spvc.SPVC_BASETYPE_INT8 || spvcBase == Spvc.SPVC_BASETYPE_INT16
            || spvcBase == Spvc.SPVC_BASETYPE_INT32 || spvcBase == Spvc.SPVC_BASETYPE_INT64) {
            return 1;
        }
        if (spvcBase == Spvc.SPVC_BASETYPE_UINT8 || spvcBase == Spvc.SPVC_BASETYPE_UINT16
            || spvcBase == Spvc.SPVC_BASETYPE_UINT32 || spvcBase == Spvc.SPVC_BASETYPE_UINT64) {
            return 2;
        }
        if (spvcBase == Spvc.SPVC_BASETYPE_FP16 || spvcBase == Spvc.SPVC_BASETYPE_FP32
            || spvcBase == Spvc.SPVC_BASETYPE_FP64) {
            return 0;
        }
        if (fallbackTypeTag >= BszpBundle.TYPE_INT && fallbackTypeTag <= BszpBundle.TYPE_IVEC4) return 1;
        if (fallbackTypeTag >= BszpBundle.TYPE_UINT && fallbackTypeTag <= BszpBundle.TYPE_UVEC4) return 2;
        return 0;
    }

    private static int classifyFormatKind(GpuFormat fmt) {
        return switch (fmt.componentType()) {
            case SINT_8, SINT_16, SINT_32 -> 1;
            case UINT_8, UINT_16, UINT_32 -> 2;
            default -> 0;
        };
    }

    private static String semanticForAttr(String name) {
        if (name == null) return null;
        return switch (name) {
            case "aPosition", "vaPosition", "Position", "marrow_Vertex" -> DefaultVertexFormat.POSITION_SEMANTIC_NAME;
            case "aColor", "vaColor", "Color", "marrow_Color" -> DefaultVertexFormat.COLOR_SEMANTIC_NAME;
            case "aUv", "vaUV0", "UV0", "marrow_MultiTexCoord0" -> DefaultVertexFormat.UV0_SEMANTIC_NAME;
            case "aOverlay", "vaUV1", "UV1" -> DefaultVertexFormat.UV1_SEMANTIC_NAME;
            case "aLightmap", "vaUV2", "UV2", "marrow_MultiTexCoord1" -> DefaultVertexFormat.UV2_SEMANTIC_NAME;
            case "aNormal", "vaNormal", "Normal", "marrow_Normal" -> DefaultVertexFormat.NORMAL_SEMANTIC_NAME;
            case "LineWidth", "aLineWidth" -> DefaultVertexFormat.LINE_WIDTH_SEMANTIC_NAME;
            default -> null;
        };
    }

    private static CreateInfo.AttribBinding matchVanillaAttrib(
        List<VertexFormat> fmts, String attrName, int loc, int wantKind, int wantVecSize
    ) {
        String sem = semanticForAttr(attrName);
        if (sem == null) return null;
        for (int slot = 0; slot < fmts.size(); slot++) {
            VertexFormat vf = fmts.get(slot);
            if (vf == null) continue;
            VertexFormatElement el = vf.getElement(sem);
            if (el == null) continue;
            GpuFormat gf = el.format();
            if (classifyFormatKind(gf) == wantKind && gf.componentCount() >= wantVecSize) {
                return new CreateInfo.AttribBinding(slot, loc, el.offset(), gf);
            }
        }
        return null;
    }

    private static CreateInfo.AttribBinding fallbackAttrib(int slot, int loc, String name, int wantKind) {
        if (wantKind == 1) {
            boolean isLm = "aLightmap".equals(name) || "vaUV2".equals(name) || "UV2".equals(name);
            return new CreateInfo.AttribBinding(slot, loc, isLm ? FALLBACK_OFF_LIGHT_I : FALLBACK_OFF_ZERO_I, GpuFormat.RGBA32_SINT);
        }
        if (wantKind == 2) {
            return new CreateInfo.AttribBinding(slot, loc, FALLBACK_OFF_ZERO_U, GpuFormat.RGBA32_UINT);
        }
        int off = switch (name != null ? name : "") {
            case "aColor", "vaColor", "Color", "marrow_Color" -> FALLBACK_OFF_ONE_F;
            case "aNormal", "vaNormal", "Normal", "marrow_Normal" -> FALLBACK_OFF_UP_F;
            case "mc_Entity" -> FALLBACK_OFF_NEG1_F;
            case "at_tangent" -> FALLBACK_OFF_TANGENT_F;
            default -> FALLBACK_OFF_ZERO_F;
        };
        return new CreateInfo.AttribBinding(slot, loc, off, GpuFormat.RGBA32_FLOAT);
    }

    /** Returns the bitmask of active vertex input locations absent from {@code vanillaFormats}. */
    public static long findMissingVertexInputMask(
        BszpBundle.Pass pass, SpvModule.Reflection vsRefl, List<VertexFormat> vanillaFormats
    ) {
        if (vsRefl == null || vsRefl.inputs().isEmpty()) return 0L;
        Int2ObjectOpenHashMap<BszpBundle.VsInput> byLoc = new Int2ObjectOpenHashMap<>();
        for (BszpBundle.VsInput vi : pass.vsInputs()) {
            byLoc.put(vi.location(), vi);
        }
        List<VertexFormat> fmts = vanillaFormats != null ? vanillaFormats : List.of();
        long mask = 0L;
        List<SpvModule.Reflection.InterfaceVariable> ins = vsRefl.inputs();
        for (int i = 0; i < ins.size(); i++) {
            SpvModule.Reflection.InterfaceVariable iv = ins.get(i);
            int loc = iv.location();
            if (loc < 0 || loc >= 64) continue;
            BszpBundle.VsInput meta = byLoc.get(loc);
            String attrName = (meta != null && !meta.name().isEmpty()) ? meta.name() : iv.name();
            int baseType = iv.type() != null ? iv.type().baseType() : Spvc.SPVC_BASETYPE_FP32;
            int vecSize = iv.type() != null ? Math.max(1, iv.type().vectorSize()) : 1;
            int wantKind = classifySpvcBaseType(baseType, meta != null ? meta.typeTag() : -1);
            if (matchVanillaAttrib(fmts, attrName, loc, wantKind, vecSize) == null) {
                mask |= 1L << loc;
            }
        }
        return mask;
    }

    private byte[] getOrCompileRedirectVs(LoadedPass lp, long missingMask) throws ShaderCompileException {
        if (lp.vsByMissingMask != null) {
            byte[] cached = lp.vsByMissingMask.get(missingMask);
            if (cached != null) return cached;
        }
        byte[] spv = BloodstreamShaderc.compileVertexWithMissingInputs(
            lp.spec.name() + ".m" + Long.toHexString(missingMask) + ".vert",
            lp.spec.vsGlsl(), missingMask, activeCacheDir, activeEnv);
        if (lp.vsByMissingMask == null) {
            lp.vsByMissingMask = new HashMap<>();
        }
        lp.vsByMissingMask.put(missingMask, spv);
        return spv;
    }

    private static final Pattern MIPMAP_ENABLED_PATTERN = Pattern.compile(
        "\\bconst\\s+bool\\s+([A-Za-z_][A-Za-z0-9_]*)MipmapEnabled\\s*=\\s*true\\b");
    private static final Pattern TEX_GRAD_PATTERN = Pattern.compile(
        "\\b(?:textureGrad|textureGradOffset|textureProjGrad|textureProjGradOffset)\\s*\\(\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*,");
    private static final Pattern TEX_LOD_PATTERN = Pattern.compile(
        "\\b(?:textureLod|textureLodOffset|textureProjLod|textureProjLodOffset|texelFetch|texelFetchOffset)\\s*\\(\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*,");
    private static final Pattern TEX_BIAS_PATTERN = Pattern.compile(
        "\\b(texture|textureOffset|textureProj|textureProjOffset)\\s*\\(\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*,");

    /**
     * Returns {@code true} for core shaderpack passes whose compile failure would render a broken
     * or black frame instead of falling back cleanly to another pass.
     */
    public static boolean isCorePass(String name) {
        if (name == null) return false;
        return "gbuffers_terrain".equals(name)
            || "final".equals(name)
            || name.startsWith("deferred")
            || name.startsWith("composite");
    }

    /**
     * Computes the {@code colortex0..15} bitmask whose mip chain a pass actually requests via
     * OptiFine/Iris {@code const bool <name>MipmapEnabled = true;}, gradient sampling, non-zero
     * explicit LOD sampling, or biased {@code texture*} calls. Calls through helper-function
     * sampler parameters conservatively include all mipmapped {@code colortex} slots sampled by
     * the pass.
     */
    static int computeMipNeededMask(String vsGlsl, String fsGlsl, int sampledColortexMask, int mipmappedColortexMask) {
        int eligible = sampledColortexMask & mipmappedColortexMask;
        if (eligible == 0) return 0;
        int mask = scanMipNeeded(vsGlsl, eligible) | scanMipNeeded(fsGlsl, eligible);
        return mask & eligible;
    }

    private static int scanMipNeeded(String src, int eligibleMask) {
        if (src == null || src.isEmpty()) return 0;
        int mask = 0;
        Matcher me = MIPMAP_ENABLED_PATTERN.matcher(src);
        while (me.find()) {
            int ci = BloodstreamZipTargets.canonicalColortexIndex(me.group(1));
            if (ci >= 0) mask |= 1 << ci;
        }
        Matcher mg = TEX_GRAD_PATTERN.matcher(src);
        while (mg.find()) {
            mask |= mipBitsForSamplerArg(mg.group(1), eligibleMask);
        }
        Matcher ml = TEX_LOD_PATTERN.matcher(src);
        while (ml.find()) {
            int bits = mipBitsForSamplerArg(ml.group(1), eligibleMask);
            if (bits == 0 || (mask & bits) == bits) continue;
            if (!isLiteralZeroThirdArg(src, ml.end())) {
                mask |= bits;
            }
        }
        Matcher mb = TEX_BIAS_PATTERN.matcher(src);
        while (mb.find()) {
            int bits = mipBitsForSamplerArg(mb.group(2), eligibleMask);
            if (bits == 0 || (mask & bits) == bits) continue;
            int minBiasArgs = mb.group(1).endsWith("Offset") ? 4 : 3;
            if (countCallArgsFromAfterFirstComma(src, mb.end()) >= minBiasArgs) {
                mask |= bits;
            }
        }
        return mask;
    }

    private static int mipBitsForSamplerArg(String name, int eligibleMask) {
        int ci = BloodstreamZipTargets.canonicalColortexIndex(name);
        if (ci >= 0) {
            return (1 << ci) & eligibleMask;
        }
        if (isKnownNonColortexSampler(name)) {
            return 0;
        }
        // Helper-function sampler parameter: conservatively cover all eligible colortex samplers.
        return eligibleMask;
    }

    private static boolean isKnownNonColortexSampler(String name) {
        if (isPrimaryAlbedoSampler(name) || BloodstreamZipTargets.canonicalShadowcolorIndex(name) >= 0) {
            return true;
        }
        return switch (name) {
            case "noisetex", "lightmap", "normals", "specular",
                 "depthtex0", "depthtex1", "depthtex2",
                 "shadowtex0", "shadowtex1", "shadow", "watershadow",
                 "marrow_BlockIdLut", "marrow_TerrainVertexBuffer", "marrow_texture" -> true;
            default -> false;
        };
    }

    private static int countCallArgsFromAfterFirstComma(String src, int afterFirstComma) {
        int n = src.length();
        int depth = 0;
        int args = 2;
        for (int p = afterFirstComma; p < n; p++) {
            char ch = src.charAt(p);
            if (ch == '(') depth++;
            else if (ch == ')') {
                if (depth == 0) return args;
                depth--;
            } else if (ch == ',' && depth == 0) {
                args++;
            }
        }
        return args;
    }

    private static int mipmappedColortexMask(BszpBundle.Header hdr) {
        int m = 0;
        for (int c = 0; c < BloodstreamZipTargets.COLORTEX_COUNT; c++) {
            if (hdr.isColortexMipmapped(c)) m |= 1 << c;
        }
        return m;
    }

    private static boolean isLiteralZeroThirdArg(String src, int afterFirstComma) {
        int n = src.length();
        int depth = 0;
        int p = afterFirstComma;
        while (p < n) {
            char ch = src.charAt(p++);
            if (ch == '(') depth++;
            else if (ch == ')') {
                if (depth == 0) return false;
                depth--;
            } else if (ch == ',' && depth == 0) {
                break;
            }
        }
        int start = p;
        while (p < n) {
            char ch = src.charAt(p);
            if (ch == '(') depth++;
            else if (ch == ')') {
                if (depth == 0) break;
                depth--;
            } else if (ch == ',' && depth == 0) {
                break;
            }
            p++;
        }
        String arg = src.substring(start, p).trim();
        return "0".equals(arg) || "0.0".equals(arg) || "0.".equals(arg)
            || "0.0f".equals(arg) || "0.0F".equals(arg) || "0.f".equals(arg);
    }

    private void applyMipmapFallback(BszpBundle.Header hdr) {
        int claimed = 0;
        for (int i = 0; i < allPasses.size(); i++) {
            claimed |= allPasses.get(i).mipNeededMask;
        }
        int unclaimed = 0;
        for (int c = 0; c < BloodstreamZipTargets.COLORTEX_COUNT; c++) {
            if (hdr.isColortexMipmapped(c) && (claimed & (1 << c)) == 0) {
                unclaimed |= 1 << c;
            }
        }
        if (unclaimed != 0) {
            for (int i = 0; i < allPasses.size(); i++) {
                LoadedPass lp = allPasses.get(i);
                lp.mipNeededMask |= (lp.sampledColortexMask & unclaimed);
            }
        }
    }

    private static Identifier[] buildMoonSprites() {
        MoonPhase[] phases = MoonPhase.values();
        Identifier[] out = new Identifier[phases.length];
        for (int i = 0; i < phases.length; i++) {
            out[phases[i].index()] = Identifier.withDefaultNamespace("moon/" + phases[i].getSerializedName());
        }
        return out;
    }

    private static boolean isPrimaryAlbedoSampler(String name) {
        return "gtexture".equals(name) || "tex".equals(name) || "texture".equals(name) || "Sampler0".equals(name);
    }

    private static String findLoc0Vec4Out(String fs) {
        String marker = "layout(location = 0) out vec4 ";
        int idx = fs.indexOf(marker);
        if (idx < 0) return null;
        int start = idx + marker.length();
        int end = start;
        while (end < fs.length()) {
            char c = fs.charAt(end);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_') {
                end++;
            } else {
                break;
            }
        }
        return end > start ? fs.substring(start, end) : null;
    }

    private static int findLastMainDecl(String fs) {
        int idx = fs.lastIndexOf("void main()");
        if (idx < 0) idx = fs.lastIndexOf("void main(void)");
        if (idx < 0) return -1;
        if (idx > 0) {
            char prev = fs.charAt(idx - 1);
            if (prev != '\n' && prev != '\r' && prev != ' ' && prev != '\t' && prev != '}') {
                return -1;
            }
        }
        return idx;
    }

    private boolean checkSameColortexDims(String label, int[] drawBuffers) {
        if (drawBuffers.length == 0 || hasDuplicateDrawBuffers(drawBuffers)) return false;
        int c0 = Math.max(0, drawBuffers[0]);
        if (!targets.isColortexAllocated(c0)) return false;
        int w0 = targets.colortexWidth(c0);
        int h0 = targets.colortexHeight(c0);
        for (int i = 1; i < drawBuffers.length; i++) {
            int c = Math.max(0, drawBuffers[i]);
            if (!targets.isColortexAllocated(c) || targets.colortexWidth(c) != w0 || targets.colortexHeight(c) != h0) {
                warnOnce("dims:" + label, "skipping " + label + ": mismatched colortex attachment sizes");
                return false;
            }
        }
        return true;
    }

    private static boolean exceedsMetalBindings(CreateInfo ci) {
        List<CreateInfo.Uniform> us = ci.uniforms();
        if (us.size() > METAL_MAX_BINDINGS) return true;
        for (int i = 0, n = us.size(); i < n; i++) {
            if (us.get(i).binding() >= METAL_MAX_BINDINGS) return true;
        }
        return false;
    }

    private static boolean hasDuplicateDrawBuffers(int[] dbs) {
        int seen = 0;
        for (int db : dbs) {
            int c = Math.max(0, db);
            int bit = 1 << c;
            if ((seen & bit) != 0) return true;
            seen |= bit;
        }
        return false;
    }

    private static boolean isPrefix(int[] sub, int[] full) {
        if (sub.length > full.length) return false;
        for (int i = 0; i < sub.length; i++) {
            if (sub[i] != full[i]) return false;
        }
        return true;
    }

    private static boolean hasElement(RenderPipeline p, String sem) {
        List<VertexFormat> vfs = p.getVertexFormatBindings();
        if (vfs == null) return false;
        for (int i = 0; i < vfs.size(); i++) {
            VertexFormat vf = vfs.get(i);
            if (vf != null && vf.getElement(sem) != null) return true;
        }
        return false;
    }

    private static boolean hasDefine(RenderPipeline p, String name) {
        ShaderDefines d = p.getShaderDefines();
        return d != null && (d.flags().contains(name) || d.values().containsKey(name));
    }

    private static BlendFunction extractVanillaBlend(RenderPipeline p) {
        List<ColorTargetState> states = p.getColorTargetStates();
        if (states == null) return null;
        for (int i = 0; i < states.size(); i++) {
            ColorTargetState s = states.get(i);
            if (s != null && s.blendFunction().isPresent()) {
                return s.blendFunction().get();
            }
        }
        return null;
    }

    private static String pipelineKey(RenderPipeline p) {
        Identifier loc = p.getLocation();
        Identifier vs = p.getShaders().get(ShaderType.VERTEX);
        return (loc != null ? loc.getPath() : "") + "|" + (vs != null ? vs.getPath() : "");
    }

    private static CompiledRenderPipeline finishCompile(GpuDevice device, CreateInfo ci) throws ShaderCompileException {
        CompiledRenderPipeline p = device.compilePipeline(ci).finishCompile();
        if (p == null) {
            throw new ShaderCompileException("finishCompile returned null for " + ci.name());
        }
        return p;
    }

    @SafeVarargs
    private static <T> T firstNonNull(T... items) {
        for (T it : items) {
            if (it != null) return it;
        }
        return null;
    }

    private void warnOnce(String key, String msg) {
        if (loggedWarnings.add(key)) {
            System.err.println("[bloodstream-zip] WARN: " + msg);
            if (activeRuntime != null) {
                activeRuntime.diagnostics().warn("BSZ_WARN", msg);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Cleanup
    // -------------------------------------------------------------------------

    private void clearRedirectCaches() {
        for (RedirectGroup g : solidGroups) { g.cache.clear(); g.discardByTopo.clear(); }
        for (RedirectGroup g : transGroups) { g.cache.clear(); g.discardByTopo.clear(); }
        if (weatherGroup != null) { weatherGroup.cache.clear(); weatherGroup.discardByTopo.clear(); }
        if (borderGroup != null) { borderGroup.cache.clear(); borderGroup.discardByTopo.clear(); }
        redirectMeta.clear();
        for (int i = 0; i < ownedRedirects.size(); i++) {
            closePipe(ownedRedirects.get(i));
        }
        ownedRedirects.clear();
    }

    private void unloadPack() {
        loaded = false;
        activeRedirectSubpass = null;
        activeRedirectGroup = null;
        clearRedirectCaches();
        solidGroups.clear();
        transGroups.clear();
        weatherGroup = null;
        borderGroup = null;
        for (LoadedPass lp : allPasses) lp.close();
        allPasses.clear();
        passByName.clear();
        setupPasses.clear();
        beginPasses.clear();
        shadowCompPasses.clear();
        preparePasses.clear();
        deferredPasses.clear();
        compositePasses.clear();
        shadowPass = shadowSolidPass = shadowCutoutPass = shadowWaterPass = null;
        skyBasicPass = skyTexturedPass = null;
        terrainPass = terrainCutoutPass = waterPass = null;
        entitiesPass = entitiesTransPass = blockPass = blockTransPass = null;
        texturedPass = basicPass = weatherPass = null;
        beaconPass = spiderEyesPass = glintPass = lightningPass = null;
        finalPass = null;
        bundle = null;
        loadedPackId = "";
        loadedProfileName = "";
        compiledFinalFormat = null;
        usesDepth1 = false;
        usesDepth2 = false;
        usesShadow1 = false;
        lastPrepareError = null;
        loggedWarnings.clear();
        invalidateShadowBatchCache();
        gbufSolidBatch.reset();
        gbufCutoutBatch.reset();
        gbufTransBatch.reset();
        // Release all GPU render targets, custom PNGs, and activeBundle while preserving atlasSnapshot.
        targets.close();
    }

    @Override
    public void close() {
        unloadPack();
        if (fallbackVb != null && !fallbackVb.isClosed()) {
            fallbackVb.close();
        }
        fallbackVb = null;
        targets.close();
        activeDevice = null;
        activeRuntime = null;
    }

    private static CompiledRenderPipeline closePipe(CompiledRenderPipeline p) {
        if (p != null && !p.isClosed()) p.close();
        return null;
    }

    // -------------------------------------------------------------------------
    // Zero-alloc RenderPass wrapper for redirected vanilla draws
    // -------------------------------------------------------------------------

    private final class RedirectingRenderPass implements RenderPass {
        private RenderPass delegate;
        private boolean skipDraws;
        int drawCount;

        void attach(RenderPass d) {
            this.delegate = d;
            this.skipDraws = false;
            this.drawCount = 0;
        }

        void detach() {
            this.delegate = null;
            this.skipDraws = false;
        }

        @Override public RenderPassLayout layout() { return delegate.layout(); }
        @Override public RenderPassLayout.Subpass activeSubpass() { return delegate.activeSubpass(); }
        @Override public void nextSubpass() { delegate.nextSubpass(); }
        @Override public void pushDebugGroup(Supplier<String> label) { delegate.pushDebugGroup(label); }
        @Override public void popDebugGroup() { delegate.popDebugGroup(); }
        @Override public void writeTimestamp(GpuQueryPool pool, int index) { delegate.writeTimestamp(pool, index); }

        @Override
        public void setPipeline(CompiledRenderPipeline pipeline) {
            RedirectMeta meta = redirectMeta.get(pipeline);
            if (meta != null && meta.isDiscard()) {
                skipDraws = true;
                delegate.setPipeline(pipeline);
                return;
            }
            skipDraws = false;
            delegate.setPipeline(pipeline);
            if (meta != null) {
                bindPassResources(delegate, meta.pass(), meta.spec(), targets.whiteView, targets.nearestClamp);
                int fbSlot = meta.spec().fallbackVbSlot();
                if (fbSlot >= 0 && fallbackVb != null) {
                    delegate.setVertexBuffer(fbSlot, fallbackVb.slice());
                }
            }
        }

        @Override public void setUniform(String name, GpuTextureView view) { delegate.setUniform(name, view); }
        @Override public void setUniform(String name, GpuTextureView view, GpuSampler sampler) {
            delegate.setUniform(name, view, sampler);
        }
        @Override public void setUniform(String name, GpuBuffer buffer) { delegate.setUniform(name, buffer); }
        @Override public void setUniform(String name, GpuBufferSlice slice) { delegate.setUniform(name, slice); }
        @Override public void pushConstants(ByteBuffer data) { delegate.pushConstants(data); }
        @Override public void setViewport(int x, int y, int w, int h) { delegate.setViewport(x, y, w, h); }
        @Override public void enableScissor(int x, int y, int w, int h) { delegate.enableScissor(x, y, w, h); }
        @Override public void disableScissor() { delegate.disableScissor(); }
        @Override public void setVertexBuffer(int slot, GpuBufferSlice slice) { delegate.setVertexBuffer(slot, slice); }
        @Override public void setIndexBuffer(GpuBuffer buffer, IndexType type) { delegate.setIndexBuffer(buffer, type); }

        @Override public void drawIndexed(int ic, int inst, int fi, int bv, int fInst) {
            if (!skipDraws) { drawCount++; delegate.drawIndexed(ic, inst, fi, bv, fInst); }
        }
        @Override public void multiDrawIndexed(IntBuffer cmds, int a, int b, int c) {
            if (!skipDraws) { drawCount++; delegate.multiDrawIndexed(cmds, a, b, c); }
        }
        @Override public void multiDrawIndexed(PointerBuffer a, IntBuffer b, IntBuffer c, int d) {
            if (!skipDraws) { drawCount++; delegate.multiDrawIndexed(a, b, c, d); }
        }
        @Override public void drawIndexedIndirect(GpuBufferSlice slice, int count) {
            if (!skipDraws) { drawCount++; delegate.drawIndexedIndirect(slice, count); }
        }
        @Override public <T> void drawMultipleIndexed(Collection<Draw<T>> draws, Collection<String> dynamicUniforms, T data) {
            if (!skipDraws && draws != null && !draws.isEmpty()) { drawCount++; delegate.drawMultipleIndexed(draws, dynamicUniforms, data); }
        }
        @Override public void draw(int vc, int inst, int fv, int fInst) {
            if (!skipDraws) { drawCount++; delegate.draw(vc, inst, fv, fInst); }
        }
        @Override public void multiDraw(IntBuffer cmds, int a, int b, int c) {
            if (!skipDraws) { drawCount++; delegate.multiDraw(cmds, a, b, c); }
        }
        @Override public void multiDraw(IntBuffer a, IntBuffer b, int c) {
            if (!skipDraws) { drawCount++; delegate.multiDraw(a, b, c); }
        }
        @Override public void drawIndirect(GpuBufferSlice slice, int count) {
            if (!skipDraws) { drawCount++; delegate.drawIndirect(slice, count); }
        }
        @Override public void close() { /* owned by enclosing try-with-resources */ }
    }

    // -------------------------------------------------------------------------
    // Self-contained zero-steady-state-alloc CHUNK_DATA_INSTANCED batcher
    // -------------------------------------------------------------------------

    private static final class TerrainBatch {
        static final int INSTANCE_STRIDE = 24;
        static final int INDIRECT_STRIDE = 20;

        private int entryCount;
        private int[] ox = new int[256], oy = new int[256], oz = new int[256];
        private float[] vis = new float[256];
        private int[] faceOff = new int[256], bakedOff = new int[256];
        private int[] indexCount = new int[256], firstIndex = new int[256], nextInGroup = new int[256];

        private int groupCount;
        private GpuBuffer[] grpVb = new GpuBuffer[8];
        private GpuBuffer[] grpIb = new GpuBuffer[8];
        private IndexType[] grpIdxType = new IndexType[8];
        private int[] grpHead = new int[8], grpTail = new int[8], grpCount = new int[8], grpCmdStart = new int[8];

        private int[] flatIndexCount = new int[256], flatFirstIndex = new int[256];
        private int maxSeqIndexCount;
        private GpuBufferSlice uploadedInstances;
        private GpuBufferSlice uploadedIndirect;
        private boolean uploadedWithMdi;

        void reset() {
            entryCount = 0;
            for (int i = 0; i < groupCount; i++) {
                grpVb[i] = null; grpIb[i] = null; grpIdxType[i] = null;
            }
            groupCount = 0;
            maxSeqIndexCount = 0;
            clearUploaded();
        }

        void clearUploaded() {
            uploadedInstances = null;
            uploadedIndirect = null;
            uploadedWithMdi = false;
        }

        boolean hasClosedBuffer() {
            for (int g = 0; g < groupCount; g++) {
                GpuBuffer vb = grpVb[g];
                if (vb == null || vb.isClosed()) return true;
                GpuBuffer ib = grpIb[g];
                if (ib != null && ib.isClosed()) return true;
            }
            return false;
        }

        boolean isEmpty() { return entryCount == 0; }
        int sectionCount() { return entryCount; }
        int maxSequentialIndexCount() { return maxSeqIndexCount; }

        void add(
            GpuBuffer vb, GpuBuffer ib, IndexType it,
            int x, int y, int z, float v, int fOff, int bOff,
            int idxCnt, int firstIdx, boolean preserveOrder
        ) {
            if (vb == null || idxCnt <= 0) return;
            int e = entryCount;
            if (e >= ox.length) {
                int cap = e << 1;
                ox = Arrays.copyOf(ox, cap); oy = Arrays.copyOf(oy, cap); oz = Arrays.copyOf(oz, cap);
                vis = Arrays.copyOf(vis, cap);
                faceOff = Arrays.copyOf(faceOff, cap); bakedOff = Arrays.copyOf(bakedOff, cap);
                indexCount = Arrays.copyOf(indexCount, cap); firstIndex = Arrays.copyOf(firstIndex, cap);
                nextInGroup = Arrays.copyOf(nextInGroup, cap);
            }
            ox[e] = x; oy[e] = y; oz[e] = z; vis[e] = v;
            faceOff[e] = fOff; bakedOff[e] = bOff;
            indexCount[e] = idxCnt; firstIndex[e] = firstIdx; nextInGroup[e] = -1;
            entryCount = e + 1;
            if (ib == null && idxCnt > maxSeqIndexCount) maxSeqIndexCount = idxCnt;

            int g = findGroup(vb, ib, it, preserveOrder);
            if (g < 0) {
                g = groupCount;
                if (g >= grpVb.length) {
                    int cap = g << 1;
                    grpVb = Arrays.copyOf(grpVb, cap); grpIb = Arrays.copyOf(grpIb, cap);
                    grpIdxType = Arrays.copyOf(grpIdxType, cap);
                    grpHead = Arrays.copyOf(grpHead, cap); grpTail = Arrays.copyOf(grpTail, cap);
                    grpCount = Arrays.copyOf(grpCount, cap); grpCmdStart = Arrays.copyOf(grpCmdStart, cap);
                }
                grpVb[g] = vb; grpIb[g] = ib; grpIdxType[g] = it;
                grpHead[g] = e; grpTail[g] = e; grpCount[g] = 1;
                groupCount = g + 1;
            } else {
                nextInGroup[grpTail[g]] = e;
                grpTail[g] = e;
                grpCount[g]++;
            }
        }

        void upload(TransientMemory tm, boolean useMdi) {
            if (entryCount == 0) {
                uploadedInstances = null; uploadedIndirect = null;
                return;
            }
            if (flatIndexCount.length < entryCount) {
                flatIndexCount = new int[entryCount];
                flatFirstIndex = new int[entryCount];
            }
            try (GpuBufferSlice.MappedView mv = tm.allocateGpuMapped(
                     (long) entryCount * INSTANCE_STRIDE, 16L, GpuBuffer.USAGE_VERTEX)) {
                ByteBuffer bb = mv.data().order(ByteOrder.LITTLE_ENDIAN);
                int cur = 0;
                for (int g = 0; g < groupCount; g++) {
                    grpCmdStart[g] = cur;
                    for (int e = grpHead[g]; e >= 0; e = nextInGroup[e]) {
                        int o = cur * INSTANCE_STRIDE;
                        bb.putInt(o, ox[e]);
                        bb.putInt(o + 4, oy[e]);
                        bb.putInt(o + 8, oz[e]);
                        bb.putFloat(o + 12, vis[e]);
                        bb.putInt(o + 16, faceOff[e]);
                        bb.putInt(o + 20, bakedOff[e]);
                        flatIndexCount[cur] = indexCount[e];
                        flatFirstIndex[cur] = firstIndex[e];
                        cur++;
                    }
                }
                uploadedInstances = mv.slice();
            }
            uploadedWithMdi = useMdi;
            if (useMdi) {
                try (GpuBufferSlice.MappedView mv = tm.allocateGpuMapped(
                         (long) entryCount * INDIRECT_STRIDE, 16L, GpuBuffer.USAGE_INDIRECT_PARAMETERS)) {
                    ByteBuffer cb = mv.data().order(ByteOrder.LITTLE_ENDIAN);
                    for (int i = 0; i < entryCount; i++) {
                        int o = i * INDIRECT_STRIDE;
                        cb.putInt(o, flatIndexCount[i]);
                        cb.putInt(o + 4, 1);
                        cb.putInt(o + 8, flatFirstIndex[i]);
                        cb.putInt(o + 12, 0);
                        cb.putInt(o + 16, i);
                    }
                    uploadedIndirect = mv.slice();
                }
            } else {
                uploadedIndirect = null;
            }
        }

        int draw(
            RenderPass pass, String tvbUniformName,
            GpuBuffer seqIb, IndexType seqIt, int maxIndirect, boolean nonZeroFirstInst
        ) {
            if (entryCount == 0 || uploadedInstances == null) return 0;
            int draws = 0;
            if (uploadedWithMdi || nonZeroFirstInst) {
                pass.setVertexBuffer(0, uploadedInstances);
            }
            int maxBatch = Math.max(1, maxIndirect);
            for (int g = 0; g < groupCount; g++) {
                int count = grpCount[g];
                GpuBuffer vb = grpVb[g];
                if (count <= 0 || vb == null || vb.isClosed()) continue;
                GpuBuffer ib = grpIb[g] != null ? grpIb[g] : seqIb;
                IndexType it = grpIdxType[g] != null ? grpIdxType[g] : seqIt;
                if (ib == null || it == null || ib.isClosed()) continue;
                if (tvbUniformName != null) {
                    pass.setUniform(tvbUniformName, vb.slice());
                }
                pass.setIndexBuffer(ib, it);
                int start = grpCmdStart[g];
                if (uploadedWithMdi && uploadedIndirect != null) {
                    long relOff = (long) start * INDIRECT_STRIDE;
                    int rem = count;
                    while (rem > 0) {
                        int chunk = Math.min(rem, maxBatch);
                        long len = (long) chunk * INDIRECT_STRIDE;
                        pass.drawIndexedIndirect(uploadedIndirect.slice(relOff, len), chunk);
                        draws++;
                        rem -= chunk;
                        relOff += len;
                    }
                } else if (nonZeroFirstInst) {
                    for (int i = 0; i < count; i++) {
                        int idx = start + i;
                        pass.drawIndexed(flatIndexCount[idx], 1, flatFirstIndex[idx], 0, idx);
                        draws++;
                    }
                } else {
                    for (int i = 0; i < count; i++) {
                        int idx = start + i;
                        pass.setVertexBuffer(0, uploadedInstances.slice((long) idx * INSTANCE_STRIDE, INSTANCE_STRIDE));
                        pass.drawIndexed(flatIndexCount[idx], 1, flatFirstIndex[idx], 0, 0);
                        draws++;
                    }
                }
            }
            return draws;
        }

        private int findGroup(GpuBuffer vb, GpuBuffer ib, IndexType it, boolean preserveOrder) {
            if (groupCount == 0) return -1;
            if (preserveOrder) {
                int last = groupCount - 1;
                return (grpVb[last] == vb && grpIb[last] == ib && grpIdxType[last] == it) ? last : -1;
            }
            for (int i = 0; i < groupCount; i++) {
                if (grpVb[i] == vb && grpIb[i] == ib && grpIdxType[i] == it) return i;
            }
            return -1;
        }
    }
}